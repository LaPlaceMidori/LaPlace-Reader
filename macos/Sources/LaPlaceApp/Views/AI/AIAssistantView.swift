import AppKit
import LaPlaceCore
import LaPlaceEngine
import LaPlaceServices
import LaPlaceUI
import SwiftUI

// MARK: - Reading Context Passed from ReaderWindowView into AIAssistantView

public struct ReaderSessionContext: Sendable {
    public let book: Book
    public let parsedBook: ParsedBook
    public let currentChapterIndex: Int
    public let currentChapterTitle: String
    public let readingPercentage: Double
    public let pendingPromptId: UUID?
    public let pendingPromptText: String?

    public init(
        book: Book,
        parsedBook: ParsedBook,
        currentChapterIndex: Int,
        currentChapterTitle: String,
        readingPercentage: Double,
        pendingPromptId: UUID? = nil,
        pendingPromptText: String? = nil
    ) {
        self.book = book
        self.parsedBook = parsedBook
        self.currentChapterIndex = currentChapterIndex
        self.currentChapterTitle = currentChapterTitle
        self.readingPercentage = readingPercentage
        self.pendingPromptId = pendingPromptId
        self.pendingPromptText = pendingPromptText
    }
}


// MARK: - Top-Level Public AIAssistantView

/// Native macOS AI Reading Assistant working identically in:
/// 1. Main Window AI Tab (`readingContext: nil`)
/// 2. Reader Resizable Split Panel (Right or Bottom dock)
/// 3. Reader Floating Popover
public struct AIAssistantView: View {
    public let appState: AppState
    public let readingContext: ReaderSessionContext?
    public let showQuickPrompts: Bool

    @State private var conversations: [AIConversation] = []
    @State private var activeConversation: AIConversation
    @State private var inputText: String = ""
    @State private var isStreaming: Bool = false
    @State private var streamingMessage: AIMessage?
    @State private var errorMessage: String?
    @State private var streamTask: Task<Void, Never>?

    @State private var showHistoryPopover: Bool = false
    @State private var showModelPickerPopover: Bool = false
    @State private var showFontPopover: Bool = false
    @State private var fetchedModels: [String] = []
    @State private var modelFilterText: String = ""
    @State private var isFetchingModels: Bool = false
    @State private var modelFetchError: String?
    @State private var lastHandledPromptId: UUID?
    @State private var hoveredConversationId: String?
    @FocusState private var composerFocused: Bool

    @DSAmbient private var ambient

    public init(
        appState: AppState,
        readingContext: ReaderSessionContext? = nil,
        showQuickPrompts: Bool = true
    ) {
        self.appState = appState
        self.readingContext = readingContext
        self.showQuickPrompts = showQuickPrompts

        let provider = appState.aiPrefs.selectedProvider
        self._activeConversation = State(
            initialValue: AIConversation(
                title: "新建对话",
                bookId: readingContext?.book.id,
                providerId: provider?.id ?? "",
                model: provider?.model ?? ""
            )
        )
    }

    private var eInkMode: Bool {
        appState.appearance.eInkMode
    }

    private var chatFontSize: CGFloat {
        CGFloat(min(max(appState.aiPrefs.chatFontSize, 11), 24))
    }

    private var quickChips: [QuickPromptChip] {
        AIPromptBuilder.quickPromptChips(
            preferences: appState.aiPrefs,
            hasActiveBook: readingContext != nil
        )
    }

    private var displayedMessages: [AIMessage] {
        var list = activeConversation.messages
        if let streamingMessage {
            list.append(streamingMessage)
        }
        return list
    }

    private var canSend: Bool {
        !inputText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    public var body: some View {
        GeometryReader { geo in
            let isCompactWidth = geo.size.width < 480
            let isShortHeight = geo.size.height < 360

            VStack(spacing: 0) {
                topHeaderBar(isCompactWidth: isCompactWidth)
                Rectangle()
                    .fill(ambient.hairline)
                    .frame(height: ambient.hairlineWidth)
                messagesScrollArea(width: geo.size.width, isCompactWidth: isCompactWidth, isShortHeight: isShortHeight)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .clipped()
                bottomDock(isCompactWidth: isCompactWidth, isShortHeight: isShortHeight)
            }
        }
        .background {
            if readingContext == nil || eInkMode {
                ambient.surface(.canvas).ignoresSafeArea()
            }
        }
        .dsAppearance(eInk: eInkMode, oled: appState.appearance.oledTrueDark, accent: appState.accentColor)
        .task {
            await loadConversations()
            await syncReadingSnapshotIfPresent()
            consumePendingPromptIfNeeded()
        }
        .onChange(of: readingContext?.pendingPromptId) { _, _ in
            consumePendingPromptIfNeeded()
        }
        .onChange(of: readingContext?.currentChapterIndex) { _, _ in
            Task { await syncReadingSnapshotIfPresent() }
        }
        .onDisappear {
            streamTask?.cancel()
        }
    }

    // MARK: - Top Header Bar

    private func topHeaderBar(isCompactWidth: Bool) -> some View {
        HStack(spacing: Theme.Space.s) {
            Button {
                showHistoryPopover.toggle()
            } label: {
                Image(systemName: "clock.arrow.circlepath")
            }
            .buttonStyle(ANActionButtonStyle())
            .help("历史对话")
            .accessibilityLabel("历史对话")
            .popover(isPresented: $showHistoryPopover, arrowEdge: .bottom) {
                historyPopoverContent
                    .dsAppearance(eInk: eInkMode, oled: appState.appearance.oledTrueDark, accent: appState.accentColor)
            }

            VStack(alignment: .leading, spacing: 1) {
                Text(activeConversation.title.isEmpty ? "AI 阅读助手" : activeConversation.title)
                    .font(Theme.Typography.headline)
                    .lineLimit(1)
                if let ctx = readingContext {
                    Text("\(ctx.book.title) · \(ctx.currentChapterTitle.isEmpty ? "第 \(ctx.currentChapterIndex + 1) 章" : ctx.currentChapterTitle)")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                } else if let provider = appState.aiPrefs.selectedProvider {
                    Text("\(provider.title) · \(provider.model)")
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                }
            }

            Spacer(minLength: Theme.Space.s)

            Button {
                showFontPopover.toggle()
            } label: {
                Image(systemName: "textformat.size")
                    .font(.system(size: 13, weight: .medium))
                    .environment(\.locale, Locale(identifier: "en_US"))
            }
            .buttonStyle(ANActionButtonStyle())
            .help("对话字号")
            .accessibilityLabel("对话字号")
            .popover(isPresented: $showFontPopover, arrowEdge: .bottom) {
                fontSizePopover
                    .dsAppearance(eInk: eInkMode, oled: appState.appearance.oledTrueDark, accent: appState.accentColor)
            }

            Button {
                startNewConversation()
            } label: {
                Image(systemName: "square.and.pencil")
            }
            .buttonStyle(ANActionButtonStyle())
            .help("新建对话")
            .accessibilityLabel("新建对话")
        }
        .padding(.horizontal, isCompactWidth ? Theme.Space.m : Theme.Space.l)
        .padding(.vertical, Theme.Space.s)
        .frame(maxWidth: .infinity)
    }

    private var fontSizePopover: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            HStack {
                Text("对话字号")
                    .font(Theme.Typography.headline)
                Spacer()
                Text("\(Int(appState.aiPrefs.chatFontSize)) pt")
                    .font(Theme.Typography.numeric(13, weight: .medium))
                    .foregroundStyle(.secondary)
                    .contentTransition(.numericText())
            }
            HStack(spacing: Theme.Space.s) {
                Button {
                    appState.aiPrefs.chatFontSize = max(11, appState.aiPrefs.chatFontSize - 1)
                } label: {
                    Text("A").font(.system(size: 12, weight: .semibold))
                }
                .buttonStyle(ANActionButtonStyle())
                .help("减小字号")
                .accessibilityLabel("减小字号")

                DSSlider(
                    value: Binding(
                        get: { appState.aiPrefs.chatFontSize },
                        set: { appState.aiPrefs.chatFontSize = $0.rounded() }
                    ),
                    in: 11...24,
                    step: 1
                )

                Button {
                    appState.aiPrefs.chatFontSize = min(24, appState.aiPrefs.chatFontSize + 1)
                } label: {
                    Text("A").font(.system(size: 19, weight: .semibold))
                }
                .buttonStyle(ANActionButtonStyle())
                .help("增大字号")
                .accessibilityLabel("增大字号")
            }
            Text("阅读让思考更轻松。")
                .font(.system(size: chatFontSize))
                .foregroundStyle(.secondary)
                .padding(Theme.Space.m)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous).fill(Theme.Surface.hover))
        }
        .padding(Theme.Space.l)
        .frame(width: 280)
    }

    // MARK: - Conversation History Popover

    private var historyPopoverContent: some View {
        VStack(spacing: 0) {
            HStack(spacing: Theme.Space.s) {
                VStack(alignment: .leading, spacing: 1) {
                    Text("历史对话")
                        .font(Theme.Typography.headline)
                    if !conversations.isEmpty {
                        Text("共 \(conversations.count) 条对话")
                            .font(Theme.Typography.micro.monospacedDigit())
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Button {
                    startNewConversation()
                    showHistoryPopover = false
                } label: {
                    Label("新建对话", systemImage: "plus")
                        .labelStyle(.titleAndIcon)
                }
                .buttonStyle(ANChipStyle(isActive: true))

                if !conversations.isEmpty {
                    Button(role: .destructive) {
                        clearAllConversations()
                    } label: {
                        Image(systemName: "trash")
                    }
                    .buttonStyle(ANActionButtonStyle(tint: Theme.danger))
                    .help("清空全部")
                    .accessibilityLabel("清空全部历史对话")
                }
            }
            .padding(.horizontal, Theme.Space.l)
            .padding(.vertical, Theme.Space.m)

            if conversations.isEmpty {
                VStack(spacing: Theme.Space.m) {
                    Image(systemName: "bubble.left.and.bubble.right")
                        .font(.system(size: 28, weight: .medium))
                        .symbolRenderingMode(.hierarchical)
                        .foregroundStyle(.tertiary)
                    Text("暂无历史对话")
                        .font(Theme.Typography.calloutEmphasis)
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                .frame(height: 220)
            } else {
                ScrollView {
                    LazyVStack(spacing: 2) {
                        ForEach(conversations) { conv in
                            historyRow(conv)
                        }
                    }
                    .padding(.horizontal, Theme.Space.s)
                    .padding(.bottom, Theme.Space.s)
                }
            }
        }
        .frame(width: 348, height: 410)
    }

    private func historyRow(_ conv: AIConversation) -> some View {
        let isSelected = conv.id == activeConversation.id
        let isHovered = hoveredConversationId == conv.id
        return HStack(alignment: .center, spacing: Theme.Space.m) {
            Image(systemName: "bubble.left")
                .font(.system(size: 13, weight: isSelected ? .semibold : .medium))
                .foregroundStyle(isSelected ? ambient.accent : Color.secondary)
                .frame(width: 20)
            VStack(alignment: .leading, spacing: 2) {
                Text(conv.title.isEmpty ? "未命名对话" : conv.title)
                    .font(.system(size: 13, weight: isSelected ? .semibold : .regular))
                    .lineLimit(1)
                HStack(spacing: 6) {
                    if !conv.model.isEmpty {
                        Text(conv.model)
                            .lineLimit(1)
                            .truncationMode(.middle)
                        Text("·").foregroundStyle(.quaternary)
                    }
                    Text("\(conv.messages.count) 条")
                        .monospacedDigit()
                        .layoutPriority(1)
                    Text("·").foregroundStyle(.quaternary)
                    Text(UIFormatters.formatDate(conv.updateTime))
                        .monospacedDigit()
                        .layoutPriority(1)
                }
                .font(Theme.Typography.micro)
                .foregroundStyle(.secondary)
            }
            Spacer(minLength: 0)
            if isHovered {
                Button(role: .destructive) {
                    deleteConversation(conv)
                } label: {
                    Image(systemName: "xmark")
                }
                .buttonStyle(ANActionButtonStyle())
                .help("删除此对话")
                .accessibilityLabel("删除对话")
            }
        }
        .padding(.horizontal, Theme.Space.m)
        .padding(.vertical, Theme.Space.s)
        .background(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .fill(isSelected ? (ambient.eInk ? Color.clear : ambient.accentSelectionFill) : (isHovered ? Theme.Surface.hover : Color.clear))
        )
        .overlay {
            if ambient.eInk && isSelected {
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous).strokeBorder(Color.primary, lineWidth: 1)
            }
        }
        .contentShape(Rectangle())
        .onHover { hoveredConversationId = $0 ? conv.id : (hoveredConversationId == conv.id ? nil : hoveredConversationId) }
        .onTapGesture {
            selectConversation(conv)
            showHistoryPopover = false
        }
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(isSelected ? [.isSelected, .isButton] : .isButton)
    }

    // MARK: - Messages Scroll Area

    private func messagesScrollArea(width: CGFloat, isCompactWidth: Bool, isShortHeight: Bool) -> some View {
        let hPadding = isCompactWidth ? Theme.Space.m : Theme.Space.xl
        return ScrollViewReader { proxy in
            ScrollView {
                if displayedMessages.isEmpty {
                    emptyConversationHero(width: width, isCompactWidth: isCompactWidth, isShortHeight: isShortHeight)
                        .frame(maxWidth: Theme.Width.chat)
                        .padding(.horizontal, hPadding)
                        .padding(.top, isShortHeight ? Theme.Space.s : (isCompactWidth ? Theme.Space.l : Theme.Space.xxl))
                        .padding(.bottom, Theme.Space.l)
                        .frame(maxWidth: .infinity)
                } else {
                    LazyVStack(alignment: .leading, spacing: isCompactWidth ? Theme.Space.l : Theme.Space.xl) {
                        ForEach(displayedMessages) { message in
                            AIMessageView(
                                message: message,
                                fontSize: chatFontSize,
                                isStreamingThis: streamingMessage?.id == message.id && isStreaming,
                                database: appState.database,
                                onLibraryMutated: {
                                    await appState.refreshAll()
                                    appState.showToast("已按 AI 方案更新书架", kind: .success)
                                }
                            )
                            .id(message.id)
                        }
                        Color.clear
                            .frame(height: 1)
                            .id("ai-bottom-anchor")
                    }
                    .frame(maxWidth: Theme.Width.chat)
                    .padding(.horizontal, hPadding)
                    .padding(.top, Theme.Space.m)
                    .padding(.bottom, Theme.Space.xl)
                    .frame(maxWidth: .infinity)
                }
            }
            .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
            .onChange(of: displayedMessages.count) { _, _ in
                scrollToBottom(proxy)
            }
            .onChange(of: streamingMessage?.content.count ?? 0) { _, _ in
                scrollToBottom(proxy)
            }
            .onChange(of: streamingMessage?.toolSteps.count ?? 0) { _, _ in
                scrollToBottom(proxy)
            }
        }
    }

    private func scrollToBottom(_ proxy: ScrollViewProxy) {
        if ambient.still {
            proxy.scrollTo("ai-bottom-anchor", anchor: .bottom)
        } else {
            withAnimation(.easeOut(duration: 0.14)) {
                proxy.scrollTo("ai-bottom-anchor", anchor: .bottom)
            }
        }
    }

    // MARK: - Greeting Hero (empty state)

    private struct HeroSuggestion: Identifiable {
        let id: String
        let chip: QuickPromptChip
        let iconName: String?
    }

    private func heroSuggestions(from chips: [QuickPromptChip]) -> (featured: [HeroSuggestion], extras: [QuickPromptChip]) {
        var featured: [HeroSuggestion] = chips.prefix(4).map { chip in
            HeroSuggestion(id: chip.id, chip: chip, iconName: nil)
        }
        let extras = Array(chips.dropFirst(4))

        if featured.count < 4 {
            let fallbacks: [HeroSuggestion]
            if readingContext != nil {
                fallbacks = [
                    HeroSuggestion(
                        id: "hero_book_theme",
                        chip: QuickPromptChip(
                            id: "hero_book_theme",
                            title: "探讨核心主题",
                            promptText: "请结合当前章节内容，深入解析其中的核心主题、人物动机与关键隐喻。"
                        ),
                        iconName: "text.bubble"
                    )
                ]
            } else {
                fallbacks = [
                    HeroSuggestion(
                        id: "hero_lib_organize",
                        chip: QuickPromptChip(
                            id: "hero_lib_organize",
                            title: "整理书架分组",
                            promptText: "请查看我的书架藏书，为我规划一份清晰的书架分组整理方案。"
                        ),
                        iconName: "folder.badge.gearshape"
                    ),
                    HeroSuggestion(
                        id: "hero_lib_tags",
                        chip: QuickPromptChip(
                            id: "hero_lib_tags",
                            title: "智能推荐标签",
                            promptText: "请查看我的书架和现有标签，为书籍设计一套统一的标签分类方案。"
                        ),
                        iconName: "tag"
                    ),
                    HeroSuggestion(
                        id: "hero_lib_notes",
                        chip: QuickPromptChip(
                            id: "hero_lib_notes",
                            title: "回顾笔记与批注",
                            promptText: "请帮我检索最近的阅读笔记与高亮摘录，梳理核心思考与关联主题。"
                        ),
                        iconName: "highlighter"
                    )
                ]
            }
            for candidate in fallbacks where featured.count < 4 {
                if !featured.contains(where: { $0.chip.title == candidate.chip.title }) {
                    featured.append(candidate)
                }
            }
        }
        return (featured, extras)
    }

    @ViewBuilder
    private func emptyConversationHero(width: CGFloat, isCompactWidth: Bool, isShortHeight: Bool) -> some View {
        let chips = showQuickPrompts ? quickChips : []
        let suggestionSet = heroSuggestions(from: chips)
        let featured = suggestionSet.featured
        let extras = suggestionSet.extras

        if isShortHeight {
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                HStack(spacing: Theme.Space.m) {
                    ANSparkleBadge(size: 38)
                    Text(readingContext != nil ? "围绕本书提问" : "今天想读点什么？")
                        .font(Theme.Typography.title2)
                        .foregroundStyle(ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(ambient.accentGradient))
                    Spacer(minLength: 0)
                }

                if !featured.isEmpty {
                    ScrollView(.horizontal, showsIndicators: false) {
                        HStack(spacing: Theme.Space.s) {
                            ForEach(featured) { item in
                                AIQuickPromptChip(
                                    chip: item.chip,
                                    onInsert: {
                                        inputText = item.chip.promptText
                                        composerFocused = true
                                    },
                                    onSendImmediately: { sendMessage(promptOverride: item.chip.promptText) }
                                )
                            }
                        }
                    }
                    .scrollClipDisabled()
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        } else {
            let suggestionItems: [LPAISuggestionItem] = featured.map { item in
                LPAISuggestionItem(
                    id: item.id,
                    title: item.chip.title,
                    subtitle: nil,
                    prompt: item.chip.promptText,
                    systemImage: item.iconName ?? AIQuickPromptIcon.name(for: item.chip),
                    isHighlighted: item.chip.isUserPrompt
                )
            }
            let contextBadge: String? = readingContext.map { ctx in
                "\(ctx.book.title) · \(ctx.currentChapterTitle.isEmpty ? "第 \(ctx.currentChapterIndex + 1) 章" : ctx.currentChapterTitle)"
            }

            VStack(spacing: Theme.Space.m) {
                LPAIEmptyGreeting(
                    title: readingContext != nil ? "围绕本书提问" : "今天想读点什么？",
                    subtitle: nil,
                    contextBadge: contextBadge,
                    contextSymbol: "book.closed",
                    suggestions: suggestionItems,
                    compact: isCompactWidth || width < 390,
                    showsHint: false,
                    onSelectSuggestion: { item in
                        inputText = item.prompt
                        composerFocused = true
                    },
                    onSendSuggestion: { item in
                        sendMessage(promptOverride: item.prompt)
                    }
                )

                if !extras.isEmpty {
                    FlowLayout(spacing: Theme.Space.s, rowSpacing: Theme.Space.s) {
                        ForEach(extras) { chip in
                            AIQuickPromptChip(
                                chip: chip,
                                onInsert: {
                                    inputText = chip.promptText
                                    composerFocused = true
                                },
                                onSendImmediately: { sendMessage(promptOverride: chip.promptText) }
                            )
                        }
                    }
                    .frame(maxWidth: .infinity, alignment: .center)
                }
            }
            .frame(maxWidth: .infinity)
        }
    }

    // MARK: - Bottom dock (error · quick prompts · composer)

    private func bottomDock(isCompactWidth: Bool, isShortHeight: Bool) -> some View {
        VStack(spacing: Theme.Space.s) {
            if let errorMessage {
                errorBanner(errorMessage)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }

            if showQuickPrompts && !quickChips.isEmpty && !displayedMessages.isEmpty {
                quickPromptsStrip
            }

            composerBar(isCompactWidth: isCompactWidth, isShortHeight: isShortHeight)
        }
        .frame(maxWidth: Theme.Width.chat)
        .padding(.horizontal, isCompactWidth ? Theme.Space.m : Theme.Space.l)
        .padding(.top, Theme.Space.s)
        .padding(.bottom, isShortHeight ? Theme.Space.s : Theme.Space.m)
        .frame(maxWidth: .infinity)
        .animation(ambient.animation(Theme.Motion.snappy), value: errorMessage)
    }

    private var quickPromptsStrip: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: Theme.Space.s) {
                ForEach(quickChips) { chip in
                    AIQuickPromptChip(
                        chip: chip,
                        onInsert: {
                            inputText = chip.promptText
                            composerFocused = true
                        },
                        onSendImmediately: {
                            sendMessage(promptOverride: chip.promptText)
                        }
                    )
                }
            }
            .padding(.horizontal, Theme.Space.xs)
        }
        .scrollClipDisabled()
    }

    // MARK: - Error Banner

    private func errorBanner(_ text: String) -> some View {
        HStack(alignment: .top, spacing: Theme.Space.s + 2) {
            Image(systemName: "exclamationmark.triangle.fill")
                .font(.system(size: 13, weight: .medium))
                .foregroundStyle(ambient.tint(Theme.danger))
                .padding(.top, 1)
            Text(text)
                .font(Theme.Typography.caption)
                .foregroundStyle(.primary)
                .lineLimit(3)
                .frame(maxWidth: .infinity, alignment: .leading)
                .textSelection(.enabled)
            Button {
                errorMessage = nil
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 11, weight: .semibold))
            }
            .buttonStyle(ANActionButtonStyle())
            .help("关闭提示")
            .accessibilityLabel("关闭错误提示")
        }
        .padding(.leading, Theme.Space.m + 2)
        .padding(.trailing, Theme.Space.xs)
        .padding(.vertical, Theme.Space.s)
        .background(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .fill(ambient.eInk ? ambient.surface(.raised) : Theme.danger.opacity(0.12))
        )
        .overlay {
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .strokeBorder(ambient.eInk ? Color.primary : Theme.danger.opacity(0.18), lineWidth: ambient.eInk ? 1 : 0.5)
        }
    }

    // MARK: - Composer (floating glass capsule) + Provider & Model chips

    private func composerBar(isCompactWidth: Bool, isShortHeight: Bool) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.s) {
            TextField(
                readingContext != nil ? "围绕本书提问…" : "给 LaPlace 发消息…",
                text: $inputText,
                axis: .vertical
            )
            .textFieldStyle(.plain)
            .font(.system(size: chatFontSize))
            .lineLimit(1...(isShortHeight ? 3 : 6))
            .focused($composerFocused)
            .onSubmit {
                if !isStreaming { sendMessage() }
            }
            .padding(.horizontal, Theme.Space.xs)
            .padding(.top, Theme.Space.xs)

            HStack(spacing: isCompactWidth ? Theme.Space.xs + 2 : Theme.Space.s) {
                providerChip(isCompactWidth: isCompactWidth)
                modelChip(isCompactWidth: isCompactWidth)
                Spacer(minLength: Theme.Space.xs)
                sendButton
            }
        }
        .padding(.horizontal, isCompactWidth ? Theme.Space.m : Theme.Space.l)
        .padding(.top, isShortHeight ? Theme.Space.s : Theme.Space.m)
        .padding(.bottom, Theme.Space.s + 2)
        .dsGlassRounded(radius: 24)
        .contentShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
        .onTapGesture { composerFocused = true }
    }

    private func providerChip(isCompactWidth: Bool) -> some View {
        let enabledProviders = appState.aiPrefs.providers.filter(\.enabled)
        let providerList = enabledProviders.isEmpty ? appState.aiPrefs.providers : enabledProviders
        let selected = appState.aiPrefs.selectedProvider

        return Menu {
            ForEach(providerList) { p in
                Button {
                    appState.aiPrefs.selectedProviderId = p.id
                    fetchedModels = []
                } label: {
                    if p.id == selected?.id {
                        Label(p.title, systemImage: "checkmark")
                    } else {
                        Text(p.title)
                    }
                }
            }
        } label: {
            HStack(spacing: 5) {
                ANMonogram(text: selected?.title ?? "AI", size: 18)
                Text(selected?.title ?? "服务商")
                    .lineLimit(1)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.tertiary)
            }
            .font(Theme.Typography.captionEmphasis)
            .padding(.horizontal, isCompactWidth ? 8 : 10)
            .frame(minHeight: 28)
            .background(Capsule(style: .continuous).fill(ambient.eInk ? Color.clear : Color.primary.opacity(0.06)))
            .overlay { if ambient.eInk { Capsule(style: .continuous).strokeBorder(Color.primary.opacity(0.6), lineWidth: 1) } }
            .contentShape(Capsule(style: .continuous))
        }
        .menuStyle(.button)
        .buttonStyle(.plain)
        .menuIndicator(.hidden)
        .fixedSize(horizontal: !isCompactWidth, vertical: false)
        .help("切换 AI 服务商")
        .accessibilityLabel("AI 服务商：\(selected?.title ?? "未选择")")
    }

    @ViewBuilder
    private func modelChip(isCompactWidth: Bool) -> some View {
        if let selected = appState.aiPrefs.selectedProvider {
            Button {
                showModelPickerPopover.toggle()
            } label: {
                HStack(spacing: 5) {
                    Image(systemName: "cpu")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.secondary)
                    Text(selected.model.isEmpty ? "选择模型" : selected.model)
                        .lineLimit(1)
                        .truncationMode(.middle)
                    Image(systemName: "chevron.up.chevron.down")
                        .font(.system(size: 11, weight: .medium))
                        .foregroundStyle(.tertiary)
                }
            }
            .buttonStyle(ANChipStyle())
            .help("切换模型或获取模型")
            .accessibilityLabel("模型：\(selected.model.isEmpty ? "未选择" : selected.model)")
            .popover(isPresented: $showModelPickerPopover, arrowEdge: .top) {
                modelPickerPopover(for: selected)
                    .dsAppearance(eInk: eInkMode, oled: appState.appearance.oledTrueDark, accent: appState.accentColor)
            }
        }
    }

    private var sendButton: some View {
        let enabled = isStreaming || canSend
        let activeIconColor: Color = ambient.eInk
            ? ambient.surface(.canvas)
            : Color(nsColor: .alternateSelectedControlTextColor)
        let fillStyle: AnyShapeStyle = {
            if !enabled {
                return AnyShapeStyle(Color.primary.opacity(ambient.eInk ? 0.25 : 0.10))
            }
            if ambient.eInk {
                return AnyShapeStyle(Color.primary)
            }
            if isStreaming {
                return AnyShapeStyle(Theme.danger)
            }
            return AnyShapeStyle(ambient.accentGradient)
        }()

        return Button {
            if isStreaming {
                cancelStreaming()
            } else {
                sendMessage()
            }
        } label: {
            Image(systemName: isStreaming ? "stop.fill" : "arrow.up")
                .font(.system(size: isStreaming ? 12 : 14, weight: .bold))
                .foregroundStyle(enabled ? activeIconColor : Color.secondary)
                .contentTransition(.symbolEffect(.replace))
                .frame(width: 32, height: 32)
                .background { Circle().fill(fillStyle) }
                .shadow(
                    color: enabled && !ambient.flatDepth
                        ? (isStreaming ? Theme.danger : ambient.accent).opacity(0.28)
                        : .clear,
                    radius: 8,
                    y: 3
                )
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .keyboardShortcut(.return, modifiers: [.command])
        .disabled(!isStreaming && !canSend)
        .help(isStreaming ? "停止生成" : "发送消息（↩ 或 ⌘↩）")
        .accessibilityLabel(isStreaming ? "停止生成" : "发送消息")
        .animation(ambient.animation(Theme.Motion.snappy), value: enabled)
        .animation(ambient.animation(Theme.Motion.snappy), value: isStreaming)
    }

    // MARK: - Model Picker Popover with Live Fetch Models

    private func modelPickerPopover(for provider: AIProviderConfig) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            HStack(spacing: Theme.Space.s) {
                ANMonogram(text: provider.title, size: 22)
                Text("\(provider.title) 模型")
                    .font(Theme.Typography.headline)
                Spacer()
                Button {
                    fetchModels(for: provider)
                } label: {
                    HStack(spacing: 5) {
                        if isFetchingModels {
                            ProgressView().controlSize(.mini)
                        } else {
                            Image(systemName: "arrow.clockwise")
                        }
                        Text("获取模型")
                    }
                }
                .buttonStyle(ANChipStyle(isActive: true))
                .disabled(isFetchingModels)
            }

            // Direct manual model name entry
            HStack(spacing: Theme.Space.s) {
                Image(systemName: "pencil")
                    .font(.system(size: 12, weight: .medium))
                    .foregroundStyle(.tertiary)
                TextField("模型名称 / ID", text: Binding(
                    get: { provider.model },
                    set: { newModel in
                        updateSelectedProviderModel(providerId: provider.id, model: newModel)
                    }
                ))
                .textFieldStyle(.plain)
                .font(Theme.Typography.callout)
            }
            .padding(.horizontal, Theme.Space.m)
            .frame(height: 34)
            .background(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous).fill(ambient.surface(.inset)))

            if let err = modelFetchError {
                Label(err, systemImage: "exclamationmark.triangle.fill")
                    .font(Theme.Typography.caption)
                    .foregroundStyle(ambient.tint(Theme.danger))
                    .lineLimit(3)
            }

            if !fetchedModels.isEmpty {
                HStack(spacing: Theme.Space.s) {
                    Image(systemName: "magnifyingglass")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.tertiary)
                    TextField("筛选模型…", text: $modelFilterText)
                        .textFieldStyle(.plain)
                        .font(Theme.Typography.callout)
                }
                .padding(.horizontal, Theme.Space.m)
                .frame(height: 30)
                .background(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous).fill(ambient.surface(.inset)))

                let filtered = modelFilterText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                    ? fetchedModels
                    : fetchedModels.filter { $0.localizedCaseInsensitiveContains(modelFilterText) }

                ScrollView {
                    LazyVStack(spacing: 2) {
                        ForEach(filtered, id: \.self) { modelId in
                            ModelRow(modelId: modelId, isSelected: modelId == provider.model) {
                                updateSelectedProviderModel(providerId: provider.id, model: modelId)
                                showModelPickerPopover = false
                            }
                        }
                    }
                }
                .frame(height: 216)
            }
        }
        .padding(Theme.Space.l)
        .frame(width: 340)
    }

    private struct ModelRow: View {
        let modelId: String
        let isSelected: Bool
        let action: () -> Void
        @State private var hovering = false
        @DSAmbient private var ambient

        var body: some View {
            Button(action: action) {
                HStack {
                    Text(modelId)
                        .font(.system(size: 12, design: .monospaced))
                        .lineLimit(1)
                        .truncationMode(.middle)
                    Spacer(minLength: 0)
                    if isSelected {
                        Image(systemName: "checkmark")
                            .font(.system(size: 11, weight: .bold))
                            .foregroundStyle(ambient.accent)
                    }
                }
                .padding(.horizontal, Theme.Space.m)
                .frame(height: 30)
                .background(
                    RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                        .fill(isSelected ? (ambient.eInk ? Color.clear : ambient.accentSelectionFill) : (hovering ? Theme.Surface.hover : Color.clear))
                )
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .onHover { hovering = $0 }
        }
    }

    // MARK: - Actions & Streaming Execution

    private func updateSelectedProviderModel(providerId: String, model: String) {
        if let idx = appState.aiPrefs.providers.firstIndex(where: { $0.id == providerId }) {
            var copy = appState.aiPrefs.providers
            copy[idx].model = model
            appState.aiPrefs.providers = copy
        }
    }

    private func fetchModels(for provider: AIProviderConfig) {
        isFetchingModels = true
        modelFetchError = nil
        Task { @MainActor in
            defer { isFetchingModels = false }
            do {
                let models = try await appState.aiModelDiscovery.fetchModels(for: provider)
                fetchedModels = models
            } catch {
                modelFetchError = error.localizedDescription
            }
        }
    }

    @MainActor
    private func loadConversations() async {
        let fetched = (try? await appState.aiConversationRepo.fetchAll(bookId: readingContext?.book.id)) ?? []
        conversations = fetched
        if activeConversation.messages.isEmpty, let latest = fetched.first {
            activeConversation = latest
        }
    }

    @MainActor
    private func syncReadingSnapshotIfPresent() async {
        guard let ctx = readingContext else { return }
        await appState.aiAgentRunner.setActiveReadingSnapshot(
            AIActiveReadingSnapshot(
                book: ctx.book,
                parsedBook: ctx.parsedBook,
                currentChapterIndex: ctx.currentChapterIndex,
                readingPercentage: ctx.readingPercentage
            )
        )
    }

    private func consumePendingPromptIfNeeded() {
        guard let id = readingContext?.pendingPromptId,
              id != lastHandledPromptId,
              let text = readingContext?.pendingPromptText,
              !text.isEmpty
        else { return }
        lastHandledPromptId = id
        inputText = text
    }

    private func startNewConversation() {
        cancelStreaming()
        let provider = appState.aiPrefs.selectedProvider
        activeConversation = AIConversation(
            title: "新建对话",
            bookId: readingContext?.book.id,
            providerId: provider?.id ?? "",
            model: provider?.model ?? ""
        )
        errorMessage = nil
    }

    private func selectConversation(_ conversation: AIConversation) {
        cancelStreaming()
        activeConversation = conversation
        errorMessage = nil
    }

    private func deleteConversation(_ conversation: AIConversation) {
        Task { @MainActor in
            try? await appState.aiConversationRepo.delete(id: conversation.id)
            conversations.removeAll { $0.id == conversation.id }
            if activeConversation.id == conversation.id {
                if let next = conversations.first {
                    activeConversation = next
                } else {
                    startNewConversation()
                }
            }
        }
    }

    private func clearAllConversations() {
        Task { @MainActor in
            try? await appState.aiConversationRepo.deleteAll()
            conversations.removeAll()
            startNewConversation()
        }
    }

    private func cancelStreaming() {
        streamTask?.cancel()
        streamTask = nil
        if let partial = streamingMessage, !partial.content.isEmpty || !partial.toolSteps.isEmpty {
            activeConversation.messages.append(partial)
        }
        streamingMessage = nil
        isStreaming = false
    }

    private func sendMessage(promptOverride: String? = nil) {
        let prompt = (promptOverride ?? inputText).trimmingCharacters(in: .whitespacesAndNewlines)
        guard !prompt.isEmpty else { return }

        guard let provider = appState.aiPrefs.selectedProvider else {
            errorMessage = "尚未配置 AI 服务商。请前往“设置 → AI”配置服务商与 API Key。"
            return
        }

        if promptOverride == nil {
            inputText = ""
        }
        errorMessage = nil
        isStreaming = true

        // Snapshot conversation BEFORE appending user message (AIAgentRunner appends & persists it)
        let convSnapshot = activeConversation

        // Optimistically display user message immediately
        let userMsg = AIMessage(
            conversationId: activeConversation.id,
            role: .user,
            content: prompt,
            timestamp: Date()
        )
        if activeConversation.messages.isEmpty && (activeConversation.title == "新建对话" || activeConversation.title.isEmpty) {
            activeConversation.title = String(prompt.prefix(48))
        }
        activeConversation.providerId = provider.id
        activeConversation.model = provider.model
        activeConversation.messages.append(userMsg)

        let placeholderAssistant = AIMessage(
            conversationId: activeConversation.id,
            role: .assistant,
            content: "",
            reasoningContent: nil,
            toolSteps: [],
            timestamp: Date()
        )
        streamingMessage = placeholderAssistant

        streamTask?.cancel()
        streamTask = Task { @MainActor in
            defer {
                isStreaming = false
                streamTask = nil
            }

            await syncReadingSnapshotIfPresent()

            do {
                let stream = appState.aiAgentRunner.sendMessage(
                    userText: prompt,
                    conversation: convSnapshot,
                    provider: provider,
                    enabledToolIds: appState.aiPrefs.enabledToolIds,
                    rpmLimit: appState.aiPrefs.rpmLimit,
                    persistToDatabase: true
                )

                for try await event in stream {
                    try Task.checkCancellation()
                    switch event {
                    case .textDelta, .reasoningDelta, .toolStepUpdated:
                        break
                    case .messageUpdated(let updated):
                        streamingMessage = updated
                    case .completed(let finalMessage):
                        streamingMessage = nil
                        activeConversation.messages.append(finalMessage)
                        activeConversation.updateTime = Date()
                    }
                }

                await refreshConversationList()
            } catch is CancellationError {
                if let partial = streamingMessage, !partial.content.isEmpty || !partial.toolSteps.isEmpty {
                    activeConversation.messages.append(partial)
                }
                streamingMessage = nil
            } catch {
                streamingMessage = nil
                errorMessage = error.localizedDescription
            }
        }
    }

    @MainActor
    private func refreshConversationList() async {
        let fetched = (try? await appState.aiConversationRepo.fetchAll(bookId: readingContext?.book.id)) ?? []
        conversations = fetched
    }
}
