import AppKit
import LaPlaceCore
import LaPlaceEngine
import LaPlaceServices
import LaPlaceUI
import SwiftUI

/// Floating Liquid Glass selection bar (colours, annotation style, quick actions) with an inline
/// note editor and inline translation card, displayed near native AppKit/PDFKit text selections.
public struct SelectionContextPopover: View {
    public let selection: ReaderTextSelection
    public let readingPrefs: ReadingPreferences
    public let translationPrefs: TranslationPreferences
    public let aiPrefs: AIPreferences
    public let translationService: TranslationService
    public let eInkMode: Bool

    public let onSaveNote: (BookNoteType, String, String?) -> Void
    public let onDeleteNote: ((BookNote) -> Void)?
    public let onNarrateFromHere: () -> Void
    public let onAskAI: (String) -> Void
    public let onShareExcerpt: (String, String?) -> Void
    public let onDismiss: () -> Void

    @DSAmbient private var ambient

    @State private var appeared: Bool = false
    @State private var selectedStyle: BookNoteType
    @State private var selectedColorHex: String
    @State private var noteText: String
    @State private var showNoteEditor: Bool
    @State private var showTranslationPane: Bool = false
    @State private var copiedFeedback: Bool = false
    @State private var translationCopied: Bool = false

    // Inline translation state
    @State private var fromLang: TranslationLanguage
    @State private var toLang: TranslationLanguage
    @State private var translateProvider: TranslateProviderKind
    @State private var translatedText: String = ""
    @State private var translationError: String?
    @State private var isTranslating: Bool = false
    @State private var translationTask: Task<Void, Never>?

    public init(
        selection: ReaderTextSelection,
        readingPrefs: ReadingPreferences,
        translationPrefs: TranslationPreferences,
        aiPrefs: AIPreferences,
        translationService: TranslationService,
        eInkMode: Bool = false,
        onSaveNote: @escaping (BookNoteType, String, String?) -> Void,
        onDeleteNote: ((BookNote) -> Void)? = nil,
        onNarrateFromHere: @escaping () -> Void,
        onAskAI: @escaping (String) -> Void,
        onShareExcerpt: @escaping (String, String?) -> Void,
        onDismiss: @escaping () -> Void
    ) {
        self.selection = selection
        self.readingPrefs = readingPrefs
        self.translationPrefs = translationPrefs
        self.aiPrefs = aiPrefs
        self.translationService = translationService
        self.eInkMode = eInkMode
        self.onSaveNote = onSaveNote
        self.onDeleteNote = onDeleteNote
        self.onNarrateFromHere = onNarrateFromHere
        self.onAskAI = onAskAI
        self.onShareExcerpt = onShareExcerpt
        self.onDismiss = onDismiss

        let existing = selection.existingNote
        let initialType: BookNoteType = {
            if let t = existing?.type, t != .bookmark { return t }
            return readingPrefs.annotationType == .bookmark ? .highlight : readingPrefs.annotationType
        }()
        self._selectedStyle = State(initialValue: initialType)
        self._selectedColorHex = State(initialValue: existing?.colorHex ?? readingPrefs.annotationColorHex)
        self._noteText = State(initialValue: existing?.readerNote ?? "")
        self._showNoteEditor = State(initialValue: existing != nil)
        self._fromLang = State(initialValue: translationPrefs.selectionFromLanguage)
        self._toLang = State(initialValue: translationPrefs.selectionToLanguage)
        self._translateProvider = State(initialValue: translationPrefs.selectionProvider)
    }

    private var animated: Bool { !eInkMode && !ambient.still }
    private var hairline: Color { ambient.hairline }

    // MARK: Body

    public var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.s) {
            primaryRow

            Rectangle()
                .fill(hairline)
                .frame(height: 0.5)
                .padding(.horizontal, Theme.Space.xs)

            actionsRow

            if showNoteEditor {
                noteEditorCard
                    .transition(.opacity)
            }

            if showTranslationPane {
                inlineTranslationSection
                    .transition(.opacity)
            }
        }
        .padding(Theme.Space.m)
        .frame(minWidth: 440, maxWidth: 520)
        .readerGlass(in: RoundedRectangle(cornerRadius: 20, style: .continuous), eInk: eInkMode)
        .scaleEffect(appeared || !animated ? 1 : 0.92, anchor: .bottom)
        .opacity(appeared || !animated ? 1 : 0)
        .animation(animated ? .snappy : nil, value: showNoteEditor)
        .animation(animated ? .snappy : nil, value: showTranslationPane)
        .animation(animated ? .snappy : nil, value: translationError)
        .animation(animated ? .snappy : nil, value: translatedText.isEmpty)
        .onAppear {
            if animated {
                withAnimation(.snappy) { appeared = true }
            } else {
                appeared = true
            }
            if translationPrefs.autoTranslateSelection && selection.existingNote == nil {
                showTranslationPane = true
                runTranslation()
            }
        }
        .onDisappear {
            translationTask?.cancel()
        }
    }

    // MARK: Primary row (colours | styles | delete | close)

    private var primaryRow: some View {
        HStack(spacing: Theme.Space.s) {
            HStack(spacing: 2) {
                ForEach(LaPlacePalette.highlightHexPresets, id: \.hex) { preset in
                    colorDot(hex: preset.hex, name: preset.name)
                }
            }

            Rectangle()
                .fill(hairline)
                .frame(width: 0.5, height: 20)

            HStack(spacing: 2) {
                styleToggleButton(type: .highlight, icon: "highlighter", help: "高亮")
                styleToggleButton(type: .underline, icon: "underline", help: "下划线")
                styleToggleButton(type: .wave, icon: "scribble.variable", help: "波浪线")
            }

            Spacer(minLength: Theme.Space.xs)

            if let existing = selection.existingNote, let onDeleteNote {
                Button {
                    onDeleteNote(existing)
                    onDismiss()
                } label: {
                    Image(systemName: "trash")
                        .foregroundStyle(eInkMode ? Color.primary : Theme.danger)
                }
                .buttonStyle(ReaderIconButtonStyle(size: 28, eInk: eInkMode))
                .help("删除标注")
                .accessibilityLabel("删除标注")
            }

            Button {
                onDismiss()
            } label: {
                Image(systemName: "xmark")
                    .font(.system(size: 12, weight: .medium))
            }
            .buttonStyle(ReaderIconButtonStyle(size: 28, eInk: eInkMode))
            .help("关闭（Esc）")
            .accessibilityLabel("关闭")
        }
    }

    private func colorDot(hex: String, name: String) -> some View {
        let normalizedDot = hex.uppercased().replacingOccurrences(of: "#", with: "")
        let normalizedSelected = selectedColorHex.uppercased().replacingOccurrences(of: "#", with: "")
        let isSelected = normalizedSelected == normalizedDot
            || legacyColorAlias(normalizedSelected) == normalizedDot
        return Button {
            selectedColorHex = normalizedDot
            readingPrefs.annotationColorHex = normalizedDot
            onSaveNote(selectedStyle, normalizedDot, noteText.trimmedOrNil)
        } label: {
            SelectionColorDot(
                color: Color(laPlaceHex: hex),
                isSelected: isSelected,
                eInk: eInkMode
            )
        }
        .buttonStyle(.plain)
        .help("标注颜色：\(name)")
        .accessibilityLabel("标注颜色：\(name)")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private func legacyColorAlias(_ hex: String) -> String {
        switch hex {
        case "FFD54F": return "F5D547"
        case "81C784": return "6FCF97"
        case "64B5F6": return "6AA9F5"
        case "E57373": return "F28DB2"
        case "BA68C8": return "B794F4"
        default: return hex
        }
    }

    private func styleToggleButton(type: BookNoteType, icon: String, help: String) -> some View {
        let isSelected = selectedStyle == type
        return Button {
            selectedStyle = type
            readingPrefs.annotationType = type
            onSaveNote(type, selectedColorHex, noteText.trimmedOrNil)
        } label: {
            Image(systemName: icon)
        }
        .buttonStyle(ReaderIconButtonStyle(isActive: isSelected, size: 28, eInk: eInkMode))
        .help(help)
        .accessibilityLabel(help)
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    // MARK: Actions row

    private var actionsRow: some View {
        SelectionFlowLayout(spacing: Theme.Space.xs, lineSpacing: Theme.Space.xs) {
            actionButton(
                title: selection.existingNote == nil ? "写想法" : "编辑想法",
                icon: "square.and.pencil",
                help: "为这段文字写下想法",
                isActive: showNoteEditor
            ) {
                showNoteEditor.toggle()
            }

            actionButton(
                title: copiedFeedback ? "已复制" : "复制",
                icon: copiedFeedback ? "checkmark" : "doc.on.doc",
                help: "复制所选文字"
            ) {
                let pb = NSPasteboard.general
                pb.clearContents()
                pb.setString(selection.text, forType: .string)
                copiedFeedback = true
                Task { @MainActor in
                    try? await Task.sleep(for: .seconds(1.2))
                    copiedFeedback = false
                }
            }

            actionButton(
                title: "翻译",
                icon: "translate",
                help: "翻译所选文字",
                isActive: showTranslationPane
            ) {
                showTranslationPane.toggle()
                if showTranslationPane && translatedText.isEmpty && !isTranslating {
                    runTranslation()
                }
            }

            actionButton(title: "朗读", icon: "speaker.wave.2", help: "从这里开始朗读") {
                onNarrateFromHere()
                onDismiss()
            }

            actionButton(title: "问 AI", icon: "sparkles", help: "向 AI 询问所选文字") {
                onAskAI(selection.text)
                onDismiss()
            }

            Menu {
                ForEach(translationPrefs.allSearchEngines) { engine in
                    Button(engine.name) {
                        openWebSearch(using: engine)
                    }
                }
            } label: {
                SelectionActionLabel(title: "搜索", icon: "safari", showsChevron: true, eInk: eInkMode)
            } primaryAction: {
                openWebSearch(using: translationPrefs.activeSearchEngine)
            }
            .menuStyle(.borderlessButton)
            .menuIndicator(.hidden)
            .fixedSize()
            .help("网页搜索（\(translationPrefs.activeSearchEngine.name)）")
            .accessibilityLabel("网页搜索")

            actionButton(title: "分享卡片", icon: "photo.artframe", help: "生成摘录分享卡片") {
                onShareExcerpt(selection.text, noteText.trimmedOrNil)
                onDismiss()
            }
        }
    }

    private func actionButton(
        title: String,
        icon: String,
        help: String,
        isActive: Bool = false,
        action: @escaping () -> Void
    ) -> some View {
        Button(action: action) {
            SelectionActionLabel(title: title, icon: icon, isActive: isActive, eInk: eInkMode)
        }
        .buttonStyle(SelectionPressStyle(eInk: eInkMode))
        .help(help)
        .accessibilityLabel(title)
    }

    // MARK: Note editor

    private var noteEditorCard: some View {
        VStack(alignment: .leading, spacing: Theme.Space.s) {
            HStack(alignment: .top, spacing: Theme.Space.s) {
                RoundedRectangle(cornerRadius: 1.5, style: .continuous)
                    .fill(Color(laPlaceHex: selectedColorHex))
                    .frame(width: 3)
                Text("“\(selection.text.prefix(120))\(selection.text.count > 120 ? "…" : "")”")
                    .font(Theme.Typography.serif(13, weight: .regular))
                    .foregroundStyle(.secondary)
                    .lineLimit(3)
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            .fixedSize(horizontal: false, vertical: true)

            TextEditor(text: $noteText)
                .font(.system(size: 14))
                .scrollContentBackground(.hidden)
                .padding(Theme.Space.s)
                .frame(height: 88)
                .background(
                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                        .fill(Color(nsColor: .textBackgroundColor).opacity(eInkMode ? 1 : 0.85))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                        .strokeBorder(hairline, lineWidth: eInkMode ? 1 : 0.5)
                )
                .overlay(alignment: .topLeading) {
                    if noteText.isEmpty {
                        Text("写下你的想法…")
                            .font(.system(size: 14))
                            .foregroundStyle(.tertiary)
                            .padding(.leading, 13)
                            .padding(.top, 8)
                            .allowsHitTesting(false)
                    }
                }
                .accessibilityLabel("想法内容")

            HStack(spacing: Theme.Space.s) {
                Spacer()
                Button("取消") {
                    showNoteEditor = false
                }
                .buttonStyle(ReaderPillButtonStyle(eInk: eInkMode))

                Button("保存想法") {
                    onSaveNote(selectedStyle, selectedColorHex, noteText.trimmedOrNil)
                    onDismiss()
                }
                .buttonStyle(ReaderPillButtonStyle(isProminent: true, eInk: eInkMode))
                .keyboardShortcut(.return, modifiers: .command)
                .help("保存想法（⌘↩）")
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .readerCard(padding: Theme.Space.m, radius: Theme.Radius.control, eInk: eInkMode)
    }

    // MARK: Inline translation card

    private var inlineTranslationSection: some View {
        VStack(alignment: .leading, spacing: Theme.Space.s) {
            HStack(spacing: Theme.Space.xs) {
                Menu {
                    Picker("源语言", selection: $fromLang) {
                        ForEach(TranslationLanguage.allCases, id: \.self) { lang in
                            Text(lang.displayName).tag(lang)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } label: {
                    SelectionChip(text: fromLang.displayName, eInk: eInkMode)
                }
                .menuStyle(.borderlessButton)
                .menuIndicator(.hidden)
                .fixedSize()
                .help("源语言")
                .accessibilityLabel("源语言：\(fromLang.displayName)")

                Image(systemName: "arrow.right")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)

                Menu {
                    Picker("目标语言", selection: $toLang) {
                        ForEach(TranslationLanguage.allCases.filter { $0 != .auto }, id: \.self) { lang in
                            Text(lang.displayName).tag(lang)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } label: {
                    SelectionChip(text: toLang.displayName, eInk: eInkMode)
                }
                .menuStyle(.borderlessButton)
                .menuIndicator(.hidden)
                .fixedSize()
                .help("目标语言")
                .accessibilityLabel("目标语言：\(toLang.displayName)")

                Spacer(minLength: Theme.Space.s)

                Menu {
                    Picker("翻译引擎", selection: $translateProvider) {
                        ForEach(TranslateProviderKind.allCases, id: \.self) { kind in
                            Text(kind.displayName).tag(kind)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } label: {
                    SelectionChip(text: translateProvider.displayName, icon: "globe", eInk: eInkMode)
                }
                .menuStyle(.borderlessButton)
                .menuIndicator(.hidden)
                .fixedSize()
                .help("翻译引擎")
                .accessibilityLabel("翻译引擎：\(translateProvider.displayName)")

                Button {
                    runTranslation(bypassCache: true)
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .buttonStyle(ReaderIconButtonStyle(size: 28, eInk: eInkMode))
                .disabled(isTranslating)
                .help("重新翻译")
                .accessibilityLabel("重新翻译")
            }
            .onChange(of: fromLang) { _, newValue in
                translationPrefs.selectionFromLanguage = newValue
                runTranslation()
            }
            .onChange(of: toLang) { _, newValue in
                translationPrefs.selectionToLanguage = newValue
                runTranslation()
            }
            .onChange(of: translateProvider) { _, newValue in
                translationPrefs.selectionProvider = newValue
                runTranslation()
            }

            translationBody

            if translationError == nil && (isTranslating || !translatedText.isEmpty) {
                HStack(spacing: Theme.Space.s) {
                    if isTranslating {
                        ProgressView().controlSize(.small)
                        Text(translatedText.isEmpty ? "正在使用 \(translateProvider.displayName) 翻译…" : "正在翻译…")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                    }
                    Spacer(minLength: 0)
                    if !translatedText.isEmpty {
                        Button {
                            let pb = NSPasteboard.general
                            pb.clearContents()
                            pb.setString(translatedText, forType: .string)
                            translationCopied = true
                            Task { @MainActor in
                                try? await Task.sleep(for: .seconds(1.2))
                                translationCopied = false
                            }
                        } label: {
                            Label(
                                translationCopied ? "已复制" : "复制译文",
                                systemImage: translationCopied ? "checkmark" : "doc.on.doc"
                            )
                        }
                        .buttonStyle(ReaderPillButtonStyle(eInk: eInkMode))
                        .help("复制译文")
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .readerCard(padding: Theme.Space.m, radius: Theme.Radius.control, eInk: eInkMode)
    }

    @ViewBuilder
    private var translationBody: some View {
        if let error = translationError {
            HStack(alignment: .top, spacing: Theme.Space.s) {
                Image(systemName: "exclamationmark.triangle.fill")
                    .font(.system(size: 14, weight: .medium))
                    .foregroundStyle(eInkMode ? Color.primary : Theme.danger)
                    .symbolRenderingMode(.hierarchical)
                Text(error)
                    .font(.system(size: 13))
                    .foregroundStyle(.primary)
                    .textSelection(.enabled)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Button {
                    runTranslation(bypassCache: true)
                } label: {
                    Label("重试", systemImage: "arrow.clockwise")
                }
                .buttonStyle(ReaderPillButtonStyle(eInk: eInkMode))
                .help("重新翻译")
            }
            .padding(Theme.Space.m)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .fill(eInkMode ? Color.clear : Theme.danger.opacity(0.10))
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .strokeBorder(eInkMode ? Color.primary : Theme.danger.opacity(0.25), lineWidth: eInkMode ? 1 : 0.5)
            )
        } else if translatedText.isEmpty && isTranslating {
            SelectionTranslationSkeleton(animated: animated, eInk: eInkMode)
                .padding(Theme.Space.m)
                .frame(maxWidth: .infinity, alignment: .leading)
                .background(translationCardBackground)
        } else if !translatedText.isEmpty {
            ViewThatFits(in: .vertical) {
                translatedTextView
                ScrollView(.vertical, showsIndicators: true) {
                    translatedTextView
                }
            }
            .frame(maxHeight: translateProvider == .ai ? 240 : 176)
            .background(translationCardBackground)
            .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
        }
    }

    @ViewBuilder
    private var translatedTextView: some View {
        Group {
            if translateProvider == .ai {
                LPMarkdownView(markdown: translatedText, fontSize: 13.5, selectable: true)
            } else {
                Text(translatedText)
                    .font(.system(size: 14))
                    .lineSpacing(4)
                    .textSelection(.enabled)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .padding(Theme.Space.m)
    }

    private var translationCardBackground: some View {
        RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
            .fill(eInkMode ? Color.clear : ambient.accentTintFill)
            .overlay(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .strokeBorder(
                        eInkMode ? Color.primary.opacity(0.6) : ambient.accent.opacity(0.20),
                        lineWidth: eInkMode ? 1 : 0.5
                    )
            )
    }

    // MARK: Logic

    private func runTranslation(bypassCache: Bool = false) {
        translationTask?.cancel()
        translatedText = ""
        translationError = nil
        isTranslating = true

        let backendConfig = TranslationBackendConfig(
            provider: translateProvider,
            endpointURL: translateProvider == .deepl ? translationPrefs.deeplEndpointURL : "",
            region: translateProvider == .azure ? translationPrefs.azureRegion : "",
            apiKeyRef: TranslationPreferences.apiKeyRef(for: translateProvider)
        )
        let aiProvider = aiPrefs.selectedProvider
        let customPrompt = aiPrefs.promptText(for: .translate)

        translationTask = Task { @MainActor in
            defer { isTranslating = false }
            do {
                if bypassCache {
                    let result = try await translationService.translate(
                        text: selection.text,
                        from: fromLang,
                        to: toLang,
                        provider: translateProvider,
                        contextText: selection.contextText,
                        isFullText: false,
                        backendConfig: backendConfig,
                        aiProvider: aiProvider,
                        customPromptTemplate: customPrompt,
                        bypassCache: true
                    )
                    translatedText = result
                } else {
                    let stream = translationService.translateStream(
                        text: selection.text,
                        from: fromLang,
                        to: toLang,
                        provider: translateProvider,
                        contextText: selection.contextText,
                        isFullText: false,
                        backendConfig: backendConfig,
                        aiProvider: aiProvider,
                        customPromptTemplate: customPrompt
                    )
                    for try await partial in stream {
                        try Task.checkCancellation()
                        translatedText = partial
                    }
                }
            } catch is CancellationError {
                return
            } catch {
                translationError = error.localizedDescription
            }
        }
    }

    private func openWebSearch(using engine: SearchEngineConfig) {
        guard let url = engine.buildURL(for: selection.text) else { return }
        NSWorkspace.shared.open(url)
    }
}

// MARK: - Private views

/// 22pt highlight colour dot with inner highlight ring, selected check + outer ring, hover scale.
private struct SelectionColorDot: View {
    let color: Color
    let isSelected: Bool
    let eInk: Bool

    @State private var isHovering = false

    var body: some View {
        ZStack {
            Circle().fill(color)
            Circle().strokeBorder(Color.white.opacity(0.5), lineWidth: 0.5)
            if isSelected {
                Image(systemName: "checkmark")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundStyle(.white)
                    .shadow(color: .black.opacity(0.35), radius: 0.8, x: 0, y: 0.5)
            }
        }
        .frame(width: 22, height: 22)
        .overlay {
            if isSelected {
                Circle()
                    .strokeBorder(Color.primary.opacity(eInk ? 1 : 0.7), lineWidth: 2)
                    .padding(-4)
            }
        }
        .scaleEffect(isSelected ? 1.06 : (isHovering && !eInk ? 1.12 : 1))
        .animation(eInk ? nil : .snappy(duration: 0.18), value: isHovering)
        .animation(eInk ? nil : .snappy(duration: 0.18), value: isSelected)
        .frame(width: 30, height: 30)
        .contentShape(Circle())
        .onHover { isHovering = $0 }
    }
}

/// Quiet pill label (icon + 12pt text) with hover plate; used for buttons and the search menu.
private struct SelectionActionLabel: View {
    let title: String
    let icon: String
    var isActive: Bool = false
    var showsChevron: Bool = false
    let eInk: Bool

    @DSAmbient private var ambient
    @State private var isHovering = false

    private var flat: Bool { eInk || ambient.eInk }

    var body: some View {
        HStack(spacing: 4) {
            Image(systemName: icon)
                .font(.system(size: 12, weight: .medium))
                .contentTransition(.symbolEffect(.replace))
            Text(title)
                .font(.system(size: 12, weight: .medium))
                .lineLimit(1)
            if showsChevron {
                Image(systemName: "chevron.down")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.secondary)
            }
        }
        .foregroundStyle(isActive ? ambient.accent : Color.primary.opacity(0.88))
        .padding(.horizontal, Theme.Space.s)
        .frame(minHeight: 28)
        .background(Capsule(style: .continuous).fill(fill))
        .overlay {
            if flat {
                Capsule(style: .continuous)
                    .strokeBorder(Color.primary.opacity(isActive ? 1 : 0.6), lineWidth: isActive ? 1.5 : 1)
            }
        }
        .contentShape(Capsule(style: .continuous))
        .animation(flat || ambient.still ? nil : .smooth(duration: 0.16), value: isHovering)
        .onHover { isHovering = $0 }
    }

    private var fill: Color {
        if flat { return .clear }
        if isActive { return ambient.accentSelectionFill }
        return Color.primary.opacity(isHovering ? 0.12 : 0.06)
    }
}

private struct SelectionPressStyle: ButtonStyle {
    let eInk: Bool

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .scaleEffect(configuration.isPressed && !eInk ? 0.96 : 1)
            .opacity(configuration.isPressed && !eInk ? 0.85 : 1)
            .animation(eInk ? nil : .snappy(duration: 0.14), value: configuration.isPressed)
    }
}

/// Language / engine menu chip.
private struct SelectionChip: View {
    let text: String
    var icon: String?
    let eInk: Bool

    var body: some View {
        HStack(spacing: 4) {
            if let icon {
                Image(systemName: icon)
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.secondary)
            }
            Text(text)
                .font(.system(size: 12, weight: .medium))
                .lineLimit(1)
            Image(systemName: "chevron.up.chevron.down")
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(.secondary)
        }
        .foregroundStyle(Color.primary.opacity(0.88))
        .padding(.horizontal, Theme.Space.s + 2)
        .frame(minHeight: 28)
        .background(Capsule(style: .continuous).fill(eInk ? Color.clear : Color.primary.opacity(0.07)))
        .overlay {
            if eInk {
                Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: 1)
            }
        }
        .contentShape(Capsule(style: .continuous))
    }
}

/// Placeholder lines with a moving shimmer while the first translation chunk is pending.
private struct SelectionTranslationSkeleton: View {
    let animated: Bool
    let eInk: Bool

    @State private var phase: CGFloat = -0.4

    private var bars: some View {
        VStack(alignment: .leading, spacing: Theme.Space.s) {
            ForEach([1.0, 0.92, 0.55], id: \.self) { fraction in
                GeometryReader { proxy in
                    Capsule(style: .continuous)
                        .frame(width: proxy.size.width * fraction, height: 8)
                }
                .frame(height: 8)
            }
        }
    }

    var body: some View {
        bars
            .foregroundStyle(Color.primary.opacity(eInk ? 0.25 : 0.10))
            .overlay {
                if animated {
                    GeometryReader { proxy in
                        LinearGradient(
                            colors: [.clear, Color.white.opacity(0.55), .clear],
                            startPoint: .leading,
                            endPoint: .trailing
                        )
                        .frame(width: proxy.size.width * 0.4)
                        .offset(x: proxy.size.width * phase)
                    }
                    .mask(bars)
                    .allowsHitTesting(false)
                }
            }
            .clipped()
            .onAppear {
                guard animated else { return }
                withAnimation(.linear(duration: 1.3).repeatForever(autoreverses: false)) {
                    phase = 1.0
                }
            }
            .accessibilityHidden(true)
    }
}

/// Left-aligned wrapping layout so the action pills never clip.
private struct SelectionFlowLayout: Layout {
    var spacing: CGFloat = 4
    var lineSpacing: CGFloat = 4

    private func rows(for subviews: Subviews, maxWidth: CGFloat) -> [[Int]] {
        var rows: [[Int]] = [[]]
        var x: CGFloat = 0
        for index in subviews.indices {
            let width = subviews[index].sizeThatFits(.unspecified).width
            let needed = rows[rows.count - 1].isEmpty ? width : x + spacing + width
            if needed > maxWidth, !rows[rows.count - 1].isEmpty {
                rows.append([index])
                x = width
            } else {
                rows[rows.count - 1].append(index)
                x = needed
            }
        }
        return rows
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let maxWidth = proposal.width ?? .infinity
        let rowIndices = rows(for: subviews, maxWidth: maxWidth)
        var totalHeight: CGFloat = 0
        var widest: CGFloat = 0
        for (rowNumber, row) in rowIndices.enumerated() {
            var rowWidth: CGFloat = 0
            var rowHeight: CGFloat = 0
            for (i, index) in row.enumerated() {
                let size = subviews[index].sizeThatFits(.unspecified)
                rowWidth += size.width + (i > 0 ? spacing : 0)
                rowHeight = max(rowHeight, size.height)
            }
            widest = max(widest, rowWidth)
            totalHeight += rowHeight + (rowNumber > 0 ? lineSpacing : 0)
        }
        return CGSize(width: widest, height: totalHeight)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        var y = bounds.minY
        for row in rows(for: subviews, maxWidth: bounds.width) {
            var x = bounds.minX
            var rowHeight: CGFloat = 0
            for index in row {
                let size = subviews[index].sizeThatFits(.unspecified)
                subviews[index].place(at: CGPoint(x: x, y: y), anchor: .topLeading, proposal: ProposedViewSize(size))
                x += size.width + spacing
                rowHeight = max(rowHeight, size.height)
            }
            y += rowHeight + lineSpacing
        }
    }
}

private extension String {
    var trimmedOrNil: String? {
        let t = trimmingCharacters(in: .whitespacesAndNewlines)
        return t.isEmpty ? nil : t
    }
}
