import AppKit
import LaPlaceCore
import LaPlaceServices
import LaPlaceUI
import SwiftUI

// MARK: - Pane 4: AI Configuration Center
//
// One grouped Form hosted in the Settings detail column. A single segmented picker at the top
// switches between 服务商 / 通用与显示 / 提示词 / 15 个 AI 工具 (no nested tab bars, no dividers).

public struct AIConfigSettingsPane: View {
    @Bindable var appState: AppState

    enum SubTab: String, CaseIterable, Identifiable {
        case providers
        case general
        case prompts
        case tools
        var id: String { rawValue }
    }

    @State private var selectedSubTab: SubTab = .providers
    @State private var selectedProviderId: String = ""
    @State private var fetchedModels: [String] = []
    @State private var isFetchingModels: Bool = false
    @State private var newKeyLabel: String = ""
    @State private var newKeySecret: String = ""
    @State private var isTestingStream: Bool = false
    @State private var testStreamOutput: String = ""
    @State private var testStreamTask: Task<Void, Never>? = nil

    // Prompt editing state
    @State private var selectedBuiltInPrompt: BuiltInPromptKind = .summaryTheChapter
    @State private var newPromptName: String = ""
    @State private var newPromptContent: String = ""

    private var eInk: Bool { appState.appearance.eInkMode }
    @DSAmbient private var ambient
    @State private var hoveredProviderId: String? = nil

    public var body: some View {
        VStack(spacing: 0) {
            VStack(spacing: 0) {
                SettingsSegmented(
                    selection: $selectedSubTab,
                    options: [
                        .init(.providers, "服务商", systemImage: "cpu"),
                        .init(.general, "通用与显示", systemImage: "slider.horizontal.3"),
                        .init(.prompts, "提示词", systemImage: "text.bubble"),
                        .init(.tools, "15 个 AI 工具", systemImage: "wrench.and.screwdriver")
                    ]
                )
                .padding(.horizontal, 20)
                .padding(.top, 12)
                .padding(.bottom, 10)
                .frame(maxWidth: SettingsMetrics.maxContentWidth)
            }
            .frame(maxWidth: .infinity)
            .overlay(alignment: .bottom) {
                Rectangle()
                    .fill(ambient.hairline)
                    .frame(height: ambient.hairlineWidth)
            }

            SettingsForm {
                switch selectedSubTab {
                case .providers:
                    providersSections
                case .general:
                    generalSections
                case .prompts:
                    promptsSections
                case .tools:
                    toolsSections
                }
            }
        }
        .transaction { transaction in
            if ambient.still { transaction.animation = nil }
        }
        .onAppear {
            if selectedProviderId.isEmpty {
                selectedProviderId = appState.aiPrefs.selectedProviderId
            }
        }
        .onDisappear {
            testStreamTask?.cancel()
        }
    }

    // MARK: - 1. Providers & Multi-Key

    private var selectedProviderIndex: Int? {
        appState.aiPrefs.providers.firstIndex { $0.id == selectedProviderId }
    }

    private static let brandHex: [String: String] = [
        "openai": "#10A37F",
        "claude": "#D97757",
        "gemini": "#4285F4",
        "deepseek": "#4D6BFE",
        "openrouter": "#6366F1",
        "requesty": "#8B5CF6",
        "dashscope": "#615CED",
        "ollama": "#3A3A3C"
    ]

    /// Brand colour for built-ins; stable hash-derived colour for custom providers.
    private func brandHex(for provider: AIProviderConfig) -> String {
        if let hex = Self.brandHex[provider.id] { return hex }
        var hash: UInt64 = 5381
        for byte in provider.id.utf8 { hash = (hash &* 33) &+ UInt64(byte) }
        let hue = CGFloat(hash % 360) / 360.0
        let ns = NSColor(hue: hue, saturation: 0.55, brightness: 0.78, alpha: 1)
            .usingColorSpace(.sRGB) ?? .systemIndigo
        let r = Int((ns.redComponent * 255).rounded())
        let g = Int((ns.greenComponent * 255).rounded())
        let b = Int((ns.blueComponent * 255).rounded())
        return String(format: "#%02X%02X%02X", r, g, b)
    }

    private func needsKey(_ provider: AIProviderConfig) -> Bool {
        if provider.id == "ollama" { return false }
        return !provider.keys.contains { $0.enabled }
    }

    @ViewBuilder
    private var providersSections: some View {
        Section {
            LazyVGrid(
                columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)],
                spacing: 12
            ) {
                ForEach(appState.aiPrefs.providers) { provider in
                    providerCard(provider)
                }
            }
            .padding(.vertical, 4)
            .animation(eInk ? nil : .smooth(duration: 0.2), value: selectedProviderId)
        } header: {
            HStack {
                Text("AI 服务商")
                Spacer()
                Button {
                    addCustomProvider()
                } label: {
                    Label("新增自定义", systemImage: "plus")
                        .font(.system(size: 12, weight: .medium))
                }
                .buttonStyle(.borderless)
                .help("新增自定义 AI 服务商")
            }
        }

        if let idx = selectedProviderIndex, idx < appState.aiPrefs.providers.count {
            providerDetailSections(index: idx)
        } else {
            Section {
                EmptyStateView(
                    systemImage: "sparkles",
                    title: "请选择服务商",
                    message: "在上方列表选择"
                )
                .frame(maxWidth: .infinity)
            }
        }
    }

    private func providerCard(_ provider: AIProviderConfig) -> some View {
        let isSelected = provider.id == selectedProviderId
        let isDefault = provider.id == appState.aiPrefs.selectedProviderId
        let isHovered = hoveredProviderId == provider.id
        let shape = RoundedRectangle(cornerRadius: SettingsMetrics.controlRadius, style: .continuous)

        return Button {
            selectedProviderId = provider.id
            fetchedModels = []
            testStreamOutput = ""
        } label: {
            HStack(alignment: .center, spacing: 10) {
                SettingsMonogramAvatar(name: provider.title, colorHex: brandHex(for: provider), size: 36)

                VStack(alignment: .leading, spacing: 3) {
                    HStack(spacing: 4) {
                        Text(provider.title)
                            .font(.system(size: 13, weight: .semibold))
                            .foregroundStyle(.primary)
                            .lineLimit(1)
                        if isDefault {
                            Image(systemName: "star.fill")
                                .font(.system(size: 11, weight: .medium))
                                .foregroundStyle(ambient.accent)
                        }
                        Spacer(minLength: 4)
                        providerStatusPill(provider, isDefault: isDefault)
                    }
                    Text(provider.model)
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .truncationMode(.middle)
                }
            }
            .padding(10)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(
                shape.fill(
                    isSelected
                        ? ambient.accentSelectionFill
                        : Color.primary.opacity(isHovered ? 0.065 : 0.035)
                )
            )
            .overlay(
                shape.strokeBorder(
                    isSelected
                        ? (ambient.eInk ? Color.primary : ambient.accent.opacity(0.45))
                        : (ambient.eInk ? ambient.hairline : Color.clear),
                    lineWidth: isSelected ? (ambient.eInk ? 1.5 : 1) : ambient.hairlineWidth
                )
            )
            .contentShape(shape)
        }
        .buttonStyle(.plain)
        .onHover { hovering in
            hoveredProviderId = hovering ? provider.id : (hoveredProviderId == provider.id ? nil : hoveredProviderId)
        }
        .animation(ambient.animation(Theme.Motion.hover), value: isHovered)
        .accessibilityLabel("\(provider.title)，模型 \(provider.model)，\(providerStatusText(provider, isDefault: isDefault))")
        .accessibilityAddTraits(isSelected ? [.isSelected, .isButton] : .isButton)
    }

    private func providerStatusText(_ provider: AIProviderConfig, isDefault: Bool) -> String {
        if !provider.enabled { return "已停用" }
        if needsKey(provider) { return "未配置密钥" }
        return isDefault ? "当前默认" : "已启用"
    }

    @ViewBuilder
    private func providerStatusPill(_ provider: AIProviderConfig, isDefault: Bool) -> some View {
        if !provider.enabled {
            SettingsStatusPill(text: "已停用", kind: .neutral)
        } else if needsKey(provider) {
            SettingsStatusPill(text: "未配置密钥", kind: .warning)
        } else if isDefault {
            SettingsStatusPill(text: "当前默认", kind: .info)
        } else {
            SettingsStatusPill(text: "已启用", kind: .success)
        }
    }

    @ViewBuilder
    private func providerDetailSections(index idx: Int) -> some View {
        let provider = appState.aiPrefs.providers[idx]
        let isDefault = appState.aiPrefs.selectedProviderId == provider.id

        Section {
            LabeledContent("显示名称") {
                TextField("显示名称", text: providerBinding(idx, \.title))
                    .labelsHidden()
                    .multilineTextAlignment(.trailing)
            }

            LabeledContent("API 协议") {
                Picker("API 协议", selection: providerBinding(idx, \.protocolType)) {
                    ForEach(AIProtocol.allCases, id: \.self) { proto in
                        Text(proto.displayName).tag(proto)
                    }
                }
                .labelsHidden()
                .fixedSize()
            }

            LabeledContent("接口地址") {
                TextField("接口地址 (URL)", text: providerBinding(idx, \.baseURL))
                    .labelsHidden()
                    .multilineTextAlignment(.trailing)
                    .textContentType(.URL)
            }

            LabeledContent("模型 ID") {
                HStack(spacing: 8) {
                    TextField("模型 ID", text: providerBinding(idx, \.model))
                        .labelsHidden()
                        .multilineTextAlignment(.trailing)
                    Button {
                        Task { await fetchModels(for: appState.aiPrefs.providers[idx]) }
                    } label: {
                        if isFetchingModels {
                            ProgressView().controlSize(.small)
                        } else {
                            Label("拉取模型", systemImage: "arrow.down.circle")
                        }
                    }
                    .buttonStyle(.dsSecondary(compact: true))
                    .disabled(isFetchingModels)
                    .help("从服务商拉取可用模型列表")
                }
            }

            if !fetchedModels.isEmpty {
                LabeledContent("已拉取模型") {
                    Picker("已拉取模型", selection: providerBinding(idx, \.model)) {
                        ForEach(fetchedModels, id: \.self) { modelId in
                            Text(modelId).tag(modelId)
                        }
                    }
                    .labelsHidden()
                    .fixedSize()
                }
            }

            HStack {
                Text("推理深度")
                Spacer()
                SettingsSegmented(
                    selection: providerBinding(idx, \.reasoningEffort),
                    options: AIReasoningEffort.allCases.map { .init($0, $0.displayName) },
                    fill: false
                )
            }
        } header: {
            Text("基本配置")
        }

        Section {
            Toggle("启用该服务商", isOn: providerBinding(idx, \.enabled))

            LabeledContent("默认服务商") {
                Button {
                    appState.aiPrefs.selectedProviderId = provider.id
                    for i in appState.aiPrefs.providers.indices {
                        appState.aiPrefs.providers[i].isDefault = (i == idx)
                    }
                } label: {
                    if isDefault {
                        Label("当前默认", systemImage: "checkmark.circle.fill")
                    } else {
                        Text("设为默认服务商")
                    }
                }
                .buttonStyle(.dsSecondary(compact: true))
                .disabled(isDefault)
            }
        } header: {
            Text("启用与默认")
        }

        Section {
            if provider.keys.isEmpty {
                HStack(spacing: 8) {
                    Image(systemName: "key")
                        .foregroundStyle(.secondary)
                    Text("未添加 API Key")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }
            } else {
                ForEach(Array(provider.keys.enumerated()), id: \.element.id) { kIdx, apiKey in
                    keyRow(providerIndex: idx, keyIndex: kIdx, apiKey: apiKey)
                }
            }

            HStack(spacing: 8) {
                TextField("备注名", text: $newKeyLabel)
                    .frame(width: 110)
                SecureField("粘贴 API Key…", text: $newKeySecret)
                Button("添加") {
                    addKey(toProviderAt: idx)
                }
                .buttonStyle(.dsSecondary(compact: true))
                .disabled(newKeySecret.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        } header: {
            Text("API Key 保险库")
        }

        Section {
            HStack(spacing: 12) {
                if isTestingStream {
                    Button {
                        testStreamTask?.cancel()
                        isTestingStream = false
                    } label: {
                        Label("停止测试", systemImage: "stop.circle.fill")
                    }
                    .buttonStyle(.dsSecondary(compact: true, destructive: true))
                } else {
                    Button {
                        runLiveTest(for: appState.aiPrefs.providers[idx])
                    } label: {
                        Label("流式测试连接", systemImage: "bolt.horizontal.circle")
                    }
                    .buttonStyle(.dsPrimary(compact: true))
                }

                Spacer()
            }

            SettingsResultCard(state: streamTestState, idleHint: "尚未测试")
        } header: {
            Text("流式连通性测试")
        }

        if !provider.isBuiltin {
            Section {
                Button(role: .destructive) {
                    removeProvider(at: idx)
                } label: {
                    Label("删除该自定义服务商", systemImage: "trash")
                }
            }
        }
    }

    private var streamTestState: SettingsResultState {
        if isTestingStream {
            return .running(testStreamOutput.isEmpty ? "正在连接…" : testStreamOutput)
        }
        if testStreamOutput.isEmpty { return .idle }
        if testStreamOutput.hasPrefix("错误：") { return .failure(testStreamOutput) }
        return .success(testStreamOutput)
    }

    private func maskedSecret(_ secret: String) -> String {
        if secret.isEmpty { return "（空）" }
        let suffix = String(secret.suffix(4))
        if secret.count > 12, secret.hasPrefix("sk-") {
            return "sk-••••\(suffix)"
        }
        return "••••\(suffix)"
    }

    private func keyRow(providerIndex idx: Int, keyIndex kIdx: Int, apiKey: AIApiKey) -> some View {
        let resolved = apiKey.resolvedSecret(using: appState.keychain) ?? ""
        return HStack(spacing: 10) {
            Image(systemName: "key.fill")
                .font(.system(size: 13, weight: .medium))
                .foregroundStyle(apiKey.enabled ? ambient.accent : Color.secondary)
                .frame(width: 20)
                .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 2) {
                Text(apiKey.label)
                    .font(.system(size: 13, weight: .medium))
                Text(maskedSecret(resolved))
                    .font(.system(size: 11, design: .monospaced))
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Toggle("启用密钥 \(apiKey.label)", isOn: Binding(
                get: {
                    guard idx < appState.aiPrefs.providers.count,
                          kIdx < appState.aiPrefs.providers[idx].keys.count else { return false }
                    return appState.aiPrefs.providers[idx].keys[kIdx].enabled
                },
                set: {
                    guard idx < appState.aiPrefs.providers.count,
                          kIdx < appState.aiPrefs.providers[idx].keys.count else { return }
                    appState.aiPrefs.providers[idx].keys[kIdx].enabled = $0
                }
            ))
            .labelsHidden()
            .toggleStyle(.switch)
            .controlSize(.small)
            .help("启用或停用该密钥")

            Button(role: .destructive) {
                let ref = apiKey.keyRef
                try? appState.keychain.delete(forKey: ref)
                appState.aiPrefs.providers[idx].keys.remove(at: kIdx)
            } label: {
                Image(systemName: "trash")
                    .font(.system(size: 13, weight: .medium))
                    .frame(width: 28, height: 28)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.borderless)
            .accessibilityLabel("删除密钥 \(apiKey.label)")
            .help("删除该密钥")
        }
        .padding(.vertical, 2)
    }

    // MARK: - 2. General & Display

    @ViewBuilder
    private var generalSections: some View {
        Section {
            LabeledContent("每分钟最大请求数 (RPM)") {
                Stepper(
                    value: Binding(
                        get: { appState.aiPrefs.rpmLimit },
                        set: {
                            appState.aiPrefs.rpmLimit = $0
                            appState.applyAIRateLimit()
                        }
                    ),
                    in: 0...120,
                    step: 5
                ) {
                    Text(appState.aiPrefs.rpmLimit == 0 ? "不限制" : "\(appState.aiPrefs.rpmLimit)")
                        .font(.system(size: 13).monospacedDigit())
                        .frame(minWidth: 44, alignment: .trailing)
                }
            }
        } header: {
            Text("速率限制")
        }

        Section {
            HStack {
                Text("显示模式")
                Spacer()
                SettingsSegmented(
                    selection: Binding(
                        get: { appState.aiPrefs.chatDisplayMode },
                        set: { appState.aiPrefs.chatDisplayMode = $0 }
                    ),
                    options: [
                        .init(.adaptive, "自适应"),
                        .init(.split, "分屏停靠"),
                        .init(.popover, "悬浮弹窗")
                    ],
                    fill: false
                )
            }

            HStack {
                Text("分屏停靠位置")
                Spacer()
                SettingsSegmented(
                    selection: Binding(
                        get: { appState.aiPrefs.panelPosition },
                        set: { appState.aiPrefs.panelPosition = $0 }
                    ),
                    options: [
                        .init(.right, "右侧"),
                        .init(.bottom, "底部")
                    ],
                    fill: false
                )
            }

            SettingsSliderRow(
                title: "对话字体大小",
                value: Binding(
                    get: { appState.aiPrefs.chatFontSize },
                    set: { appState.aiPrefs.chatFontSize = $0 }
                ),
                range: 11...22,
                step: 1,
                format: { "\(Int($0)) pt" }
            )
        } header: {
            Text("阅读器内 AI 界面")
        }

        Section {
            Toggle("重读久违书籍时自动总结前情", isOn: Binding(
                get: { appState.aiPrefs.autoSummaryPreviousContent },
                set: { appState.aiPrefs.autoSummaryPreviousContent = $0 }
            ))

            if appState.aiPrefs.autoSummaryPreviousContent {
                LabeledContent("触发间隔阈值") {
                    Stepper(
                        value: Binding(
                            get: { appState.aiPrefs.autoSummaryDelayHours },
                            set: { appState.aiPrefs.autoSummaryDelayHours = $0 }
                        ),
                        in: 1...168
                    ) {
                        Text("\(appState.aiPrefs.autoSummaryDelayHours) 小时")
                            .font(.system(size: 13).monospacedDigit())
                            .frame(minWidth: 60, alignment: .trailing)
                    }
                }
            }
        } header: {
            Text("自动总结")
        }
    }

    // MARK: - 3. Built-in Prompts + Custom User Prompts

    @ViewBuilder
    private var promptsSections: some View {
        Section {
            LabeledContent("选择内置提示词") {
                Picker("选择内置提示词", selection: $selectedBuiltInPrompt) {
                    ForEach(BuiltInPromptKind.allCases, id: \.self) { kind in
                        Text(builtInPromptLabel(kind)).tag(kind)
                    }
                }
                .labelsHidden()
                .fixedSize()
            }

            TextEditor(text: Binding(
                get: { appState.aiPrefs.promptText(for: selectedBuiltInPrompt) },
                set: { appState.aiPrefs.setPromptOverride($0, for: selectedBuiltInPrompt) }
            ))
            .font(.system(size: 12, design: .monospaced))
            .scrollContentBackground(.hidden)
            .padding(8)
            .frame(height: 140)
            .background(
                RoundedRectangle(cornerRadius: SettingsMetrics.chipRadius, style: .continuous)
                    .fill(Color.primary.opacity(0.05))
            )
            .accessibilityLabel("提示词正文")

            HStack {
                Spacer()
                Button("恢复该提示词默认内容") {
                    appState.aiPrefs.setPromptOverride(nil, for: selectedBuiltInPrompt)
                }
                .controlSize(.small)
            }
        } header: {
            Text("内置系统提示词")
        }

        Section {
            if appState.aiPrefs.userPrompts.isEmpty {
                HStack(spacing: 8) {
                    Image(systemName: "text.badge.plus")
                        .foregroundStyle(.secondary)
                    Text("暂无自定义提示词")
                        .font(.system(size: 13))
                        .foregroundStyle(.secondary)
                }
            }
            ForEach(Array(appState.aiPrefs.userPrompts.enumerated()), id: \.element.id) { idx, prompt in
                userPromptRow(index: idx, prompt: prompt)
            }
        } header: {
            Text("自定义快捷提示词")
        }

        Section {
            TextField("新自定义提示词标题…", text: $newPromptName)
            TextField("新提示词内容…", text: $newPromptContent, axis: .vertical)
                .lineLimit(2...4)
            HStack {
                Spacer()
                Button {
                    let name = newPromptName.trimmingCharacters(in: .whitespacesAndNewlines)
                    let body = newPromptContent.trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !name.isEmpty, !body.isEmpty else { return }
                    let item = UserPrompt(name: name, content: body, enabled: true, order: appState.aiPrefs.userPrompts.count)
                    appState.aiPrefs.userPrompts.append(item)
                    newPromptName = ""
                    newPromptContent = ""
                } label: {
                    Label("添加自定义提示词", systemImage: "plus.circle")
                }
                .controlSize(.small)
                .disabled(
                    newPromptName.trimmingCharacters(in: .whitespaces).isEmpty
                        || newPromptContent.trimmingCharacters(in: .whitespaces).isEmpty
                )
            }
        } header: {
            Text("新增自定义提示词")
        }
    }

    private func userPromptRow(index idx: Int, prompt: UserPrompt) -> some View {
        let count = appState.aiPrefs.userPrompts.count
        return VStack(alignment: .leading, spacing: 8) {
            HStack(spacing: 8) {
                Toggle("启用提示词 \(prompt.name)", isOn: Binding(
                    get: { idx < appState.aiPrefs.userPrompts.count && appState.aiPrefs.userPrompts[idx].enabled },
                    set: { if idx < appState.aiPrefs.userPrompts.count { appState.aiPrefs.userPrompts[idx].enabled = $0 } }
                ))
                .labelsHidden()
                .toggleStyle(.switch)
                .controlSize(.small)

                TextField("名称", text: Binding(
                    get: { idx < appState.aiPrefs.userPrompts.count ? appState.aiPrefs.userPrompts[idx].name : "" },
                    set: { if idx < appState.aiPrefs.userPrompts.count { appState.aiPrefs.userPrompts[idx].name = $0 } }
                ))
                .font(.system(size: 13, weight: .semibold))

                Spacer(minLength: 0)

                Button {
                    if idx > 0 { appState.aiPrefs.userPrompts.swapAt(idx, idx - 1) }
                } label: {
                    Image(systemName: "chevron.up").frame(width: 28, height: 28).contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .disabled(idx == 0)
                .accessibilityLabel("上移提示词")
                .help("上移")

                Button {
                    if idx + 1 < appState.aiPrefs.userPrompts.count { appState.aiPrefs.userPrompts.swapAt(idx, idx + 1) }
                } label: {
                    Image(systemName: "chevron.down").frame(width: 28, height: 28).contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .disabled(idx + 1 >= count)
                .accessibilityLabel("下移提示词")
                .help("下移")

                Button(role: .destructive) {
                    appState.aiPrefs.userPrompts.remove(at: idx)
                } label: {
                    Image(systemName: "trash").frame(width: 28, height: 28).contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .accessibilityLabel("删除提示词 \(prompt.name)")
                .help("删除")
            }

            TextField("提示词正文…", text: Binding(
                get: { idx < appState.aiPrefs.userPrompts.count ? appState.aiPrefs.userPrompts[idx].content : "" },
                set: { if idx < appState.aiPrefs.userPrompts.count { appState.aiPrefs.userPrompts[idx].content = $0 } }
            ), axis: .vertical)
            .lineLimit(2...4)
            .font(.system(size: 12))
            .foregroundStyle(.secondary)
        }
        .padding(.vertical, 4)
    }

    // MARK: - 4. All 15 AI Tools Toggles

    private func toolSymbol(_ id: String) -> String {
        switch id {
        case "calculator": return "function"
        case "current_time": return "clock"
        case "mindmap_draw": return "point.3.connected.trianglepath.dotted"
        case "book_content_search": return "text.magnifyingglass"
        case "bookshelf_lookup": return "books.vertical"
        case "bookshelf_organize": return "rectangle.3.group"
        case "notes_search": return "highlighter"
        case "reading_history": return "chart.bar.xaxis"
        case "current_reading_metadata": return "info.circle"
        case "current_book_toc": return "list.bullet.indent"
        case "current_chapter_content": return "doc.text"
        case "chapter_content_by_href": return "link"
        case "tags_list": return "tag"
        case "books_tags_list": return "tag.square"
        case "apply_book_tags": return "checkmark.seal"
        default: return "wrench.and.screwdriver"
        }
    }

    @ViewBuilder
    private var toolsSections: some View {
        Section {
            HStack(spacing: 8) {
                Text("已启用 \(appState.aiPrefs.enabledToolIds.count) / \(AIPreferences.allToolIds.count) 个内置工具")
                    .font(.system(size: 13, weight: .medium))
                    .monospacedDigit()
                Spacer()
                Button("全部启用") {
                    appState.aiPrefs.enabledToolIds = Set(AIPreferences.allToolIds)
                }
                .controlSize(.small)
                Button("全部禁用") {
                    appState.aiPrefs.enabledToolIds = []
                }
                .controlSize(.small)
            }
        }

        ForEach(Self.toolGroups) { group in
            Section {
                ForEach(group.ids, id: \.self) { toolId in
                    toolRow(toolId)
                }
            } header: {
                Text(group.title)
            }
        }
    }

    private struct ToolGroup: Identifiable {
        let title: String
        let ids: [String]
        var id: String { title }
    }

    private static let toolGroups: [ToolGroup] = [
        ToolGroup(
            title: "通用工具",
            ids: ["calculator", "current_time", "mindmap_draw"]
        ),
        ToolGroup(
            title: "书库工具",
            ids: ["book_content_search", "bookshelf_lookup", "bookshelf_organize", "notes_search", "reading_history"]
        ),
        ToolGroup(
            title: "当前阅读工具",
            ids: ["current_reading_metadata", "current_book_toc", "current_chapter_content", "chapter_content_by_href"]
        ),
        ToolGroup(
            title: "标签工具",
            ids: ["tags_list", "books_tags_list", "apply_book_tags"]
        )
    ]

    private func toolRow(_ toolId: String) -> some View {
        let tool = AIToolRegistry.shared.tools.first { $0.id == toolId }
        let symbol = toolSymbol(toolId)
        let title = tool?.displayName ?? toolId
        let isEnabled = appState.aiPrefs.enabledToolIds.contains(toolId)
        return Toggle(isOn: Binding(
            get: { appState.aiPrefs.enabledToolIds.contains(toolId) },
            set: { enabled in
                if enabled {
                    appState.aiPrefs.enabledToolIds.insert(toolId)
                } else {
                    appState.aiPrefs.enabledToolIds.remove(toolId)
                }
            }
        )) {
            HStack(spacing: 10) {
                DSNavIcon(symbol, isSelected: isEnabled, size: 14, frameWidth: 22)
                VStack(alignment: .leading, spacing: 2) {
                    Text(title)
                        .font(.system(size: 13, weight: .medium))
                    if let desc = tool?.description {
                        Text(desc)
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                            .lineLimit(2)
                            .fixedSize(horizontal: false, vertical: true)
                    }
                }
            }
        }
        .toggleStyle(.switch)
        .accessibilityLabel(title)
    }

    // MARK: - Helpers

    private func providerBinding<T>(_ idx: Int, _ keyPath: WritableKeyPath<AIProviderConfig, T>) -> Binding<T> {
        Binding(
            get: { appState.aiPrefs.providers[idx][keyPath: keyPath] },
            set: { appState.aiPrefs.providers[idx][keyPath: keyPath] = $0 }
        )
    }

    private func addCustomProvider() {
        let custom = AIProviderConfig(
            id: "custom_\(UUID().uuidString.prefix(8))",
            title: "自定义服务商",
            protocolType: .openai,
            baseURL: "https://api.openai.com/v1",
            model: "gpt-4o-mini",
            enabled: true,
            isBuiltin: false
        )
        appState.aiPrefs.providers.append(custom)
        selectedProviderId = custom.id
        fetchedModels = []
        testStreamOutput = ""
    }

    private func removeProvider(at idx: Int) {
        guard idx < appState.aiPrefs.providers.count else { return }
        let removedId = appState.aiPrefs.providers[idx].id
        appState.aiPrefs.providers.remove(at: idx)
        selectedProviderId = appState.aiPrefs.providers.first?.id ?? ""
        if appState.aiPrefs.selectedProviderId == removedId {
            appState.aiPrefs.selectedProviderId = selectedProviderId
        }
        fetchedModels = []
        testStreamOutput = ""
    }

    private func addKey(toProviderAt idx: Int) {
        let secret = newKeySecret.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !secret.isEmpty else { return }
        let label = newKeyLabel.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            ? "密钥 #\(appState.aiPrefs.providers[idx].keys.count + 1)"
            : newKeyLabel.trimmingCharacters(in: .whitespacesAndNewlines)
        let entry = AIApiKey(label: label, key: nil, enabled: true)
        do {
            try appState.keychain.setString(secret, forKey: entry.keyRef)
            appState.aiPrefs.providers[idx].keys.append(entry)
            newKeyLabel = ""
            newKeySecret = ""
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func fetchModels(for provider: AIProviderConfig) async {
        isFetchingModels = true
        defer { isFetchingModels = false }
        do {
            let models = try await appState.aiModelDiscovery.fetchModels(for: provider)
            fetchedModels = models
            appState.showToast(
                "已拉取 \(models.count) 个可用模型",
                kind: .success
            )
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func runLiveTest(for provider: AIProviderConfig) {
        testStreamTask?.cancel()
        testStreamOutput = ""
        isTestingStream = true
        testStreamTask = Task {
            do {
                let stream = appState.aiAgentRunner.testConnection(provider: provider, preferences: appState.aiPrefs)
                for try await accumulated in stream {
                    testStreamOutput = accumulated
                }
                isTestingStream = false
            } catch {
                if !Task.isCancelled {
                    testStreamOutput = "错误：\(error.localizedDescription)"
                }
                isTestingStream = false
            }
        }
    }

    private func builtInPromptLabel(_ kind: BuiltInPromptKind) -> String {
        switch kind {
        case .test: return "连接测试"
        case .summaryTheChapter: return "总结本章"
        case .summaryTheBook: return "总结全书"
        case .summaryThePreviousContent: return "前情回顾"
        case .translate: return "划词翻译"
        case .fullTextTranslate: return "全文对照翻译"
        case .mindmap: return "思维导图"
        }
    }
}
