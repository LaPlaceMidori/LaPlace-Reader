import LaPlaceCore
import LaPlaceServices
import LaPlaceUI
import SwiftUI

// MARK: - Pane 5: Translation Settings

public struct TranslationSettingsPane: View {
    @Bindable var appState: AppState

    @State private var deeplKey: String = ""
    @State private var googleKey: String = ""
    @State private var azureKey: String = ""

    @State private var testInput: String = "阅读是一场跨越时空的对话。"
    @State private var testOutput: String = ""
    @State private var isTesting: Bool = false
    @State private var testError: String?

    @DSAmbient private var ambient

    public var body: some View {
        SettingsForm {
            selectionSection
            fullTextSection
            displayModeSection
            deeplSection
            googleSection
            azureSection
            testSection
        }
        .onAppear {
            deeplKey = (try? appState.keychain.getString(forKey: TranslationPreferences.apiKeyRef(for: .deepl))) ?? ""
            googleKey = (try? appState.keychain.getString(forKey: TranslationPreferences.apiKeyRef(for: .google))) ?? ""
            azureKey = (try? appState.keychain.getString(forKey: TranslationPreferences.apiKeyRef(for: .azure))) ?? ""
        }
    }

    // MARK: Sections

    private var selectionSection: some View {
        Section {
            providerRow(title: "翻译引擎", selection: Binding(
                get: { appState.translationPrefs.selectionProvider },
                set: { appState.translationPrefs.selectionProvider = $0 }
            ))

            languagePicker("源语言", allowAuto: true, selection: Binding(
                get: { appState.translationPrefs.selectionFromLanguage },
                set: { appState.translationPrefs.selectionFromLanguage = $0 }
            ))

            languagePicker("目标语言", allowAuto: false, selection: Binding(
                get: { appState.translationPrefs.selectionToLanguage },
                set: { appState.translationPrefs.selectionToLanguage = $0 }
            ))

            Toggle("划词菜单打开时自动翻译", isOn: Binding(
                get: { appState.translationPrefs.autoTranslateSelection },
                set: { appState.translationPrefs.autoTranslateSelection = $0 }
            ))
        } header: {
            Text("划词翻译")
        }
    }

    private var fullTextSection: some View {
        Section {
            providerRow(title: "全文翻译引擎", selection: Binding(
                get: { appState.translationPrefs.fullTextProvider },
                set: { appState.translationPrefs.fullTextProvider = $0 }
            ))

            languagePicker("源语言", allowAuto: true, selection: Binding(
                get: { appState.translationPrefs.fullTextFromLanguage },
                set: { appState.translationPrefs.fullTextFromLanguage = $0 }
            ))

            languagePicker("目标语言", allowAuto: false, selection: Binding(
                get: { appState.translationPrefs.fullTextToLanguage },
                set: { appState.translationPrefs.fullTextToLanguage = $0 }
            ))
        } header: {
            Text("全文对照翻译")
        }
    }

    private var displayModeSection: some View {
        let current = appState.translationPrefs.defaultDisplayMode
        return Section {
            HStack(spacing: 8) {
                ForEach(TranslationDisplayMode.allCases, id: \.self) { mode in
                    SettingsChoiceCard(
                        title: mode.displayName,
                        isSelected: current == mode,
                        action: { appState.translationPrefs.defaultDisplayMode = mode }
                    ) {
                        displayModePreview(mode)
                    }
                }
            }
            .listRowInsets(EdgeInsets(top: 12, leading: 12, bottom: 12, trailing: 12))
            .accessibilityElement(children: .contain)
            .accessibilityLabel("默认显示模式")
        } header: {
            Text("默认显示模式")
        }
    }

    private var deeplSection: some View {
        Section {
            LabeledContent("接口地址 (URL)") {
                TextField("", text: Binding(
                    get: { appState.translationPrefs.deeplEndpointURL },
                    set: { appState.translationPrefs.deeplEndpointURL = $0 }
                ), prompt: Text("https://api-free.deepl.com"))
                .labelsHidden()
                .multilineTextAlignment(.trailing)
                .textFieldStyle(.plain)
            }
            LabeledContent("认证密钥 (Key)") {
                SecureField("", text: $deeplKey, prompt: Text("粘贴密钥"))
                    .labelsHidden()
                    .multilineTextAlignment(.trailing)
                    .textFieldStyle(.plain)
                    .onChange(of: deeplKey) { _, val in storeKey(val, provider: .deepl) }
            }
        } header: {
            credentialHeader(provider: .deepl, isConfigured: !deeplKey.isEmpty)
        }
    }

    private var googleSection: some View {
        Section {
            LabeledContent("API Key") {
                SecureField("", text: $googleKey, prompt: Text("粘贴密钥"))
                    .labelsHidden()
                    .multilineTextAlignment(.trailing)
                    .textFieldStyle(.plain)
                    .onChange(of: googleKey) { _, val in storeKey(val, provider: .google) }
            }
        } header: {
            credentialHeader(provider: .google, isConfigured: !googleKey.isEmpty)
        }
    }

    private var azureSection: some View {
        Section {
            LabeledContent("服务区域") {
                TextField("", text: Binding(
                    get: { appState.translationPrefs.azureRegion },
                    set: { appState.translationPrefs.azureRegion = $0 }
                ), prompt: Text("global / eastasia"))
                .labelsHidden()
                .multilineTextAlignment(.trailing)
                .textFieldStyle(.plain)
            }
            LabeledContent("订阅密钥 (Key)") {
                SecureField("", text: $azureKey, prompt: Text("粘贴密钥"))
                    .labelsHidden()
                    .multilineTextAlignment(.trailing)
                    .textFieldStyle(.plain)
                    .onChange(of: azureKey) { _, val in storeKey(val, provider: .azure) }
            }
        } header: {
            credentialHeader(provider: .azure, isConfigured: !azureKey.isEmpty)
        }
    }

    private var testSection: some View {
        Section {
            LabeledContent("测试文本") {
                TextField("", text: $testInput, prompt: Text("输入要翻译的文字"))
                    .labelsHidden()
                    .multilineTextAlignment(.trailing)
                    .textFieldStyle(.plain)
            }

            HStack(spacing: 8) {
                Button {
                    Task { await runTranslationTest() }
                } label: {
                    if isTesting {
                        ProgressView().controlSize(.small)
                    } else {
                        Label("测试划词翻译", systemImage: "play.fill")
                    }
                }
                .buttonStyle(.dsPrimary(compact: true))
                .disabled(isTesting)

                Button {
                    Task {
                        await appState.translationService.cache.clear()
                        appState.showToast("已清空翻译缓存", kind: .info)
                    }
                } label: {
                    Label("清空翻译缓存", systemImage: "trash")
                }
                .buttonStyle(.dsSecondary(compact: true))

                Spacer(minLength: 0)
            }

            SettingsResultCard(state: testState, idleHint: "尚未测试")
                .listRowInsets(EdgeInsets(top: 8, leading: 12, bottom: 12, trailing: 12))
        } header: {
            Text("实时翻译测试")
        }
    }

    // MARK: Row builders

    private var testState: SettingsResultState {
        if isTesting { return .running("正在翻译…") }
        if let testError { return .failure(testError) }
        if !testOutput.isEmpty { return .success(testOutput) }
        return .idle
    }

    private func providerBrand(_ kind: TranslateProviderKind) -> (name: String, hex: String?) {
        switch kind {
        case .ai: return ("AI", nil)
        case .deepl: return ("DeepL", "0F2B46")
        case .google: return ("Google", "4285F4")
        case .azure: return ("Azure", "0078D4")
        case .appleNative: return ("系统", "8E8E93")
        }
    }

    @ViewBuilder
    private func providerAvatar(_ kind: TranslateProviderKind, size: CGFloat) -> some View {
        let brand = providerBrand(kind)
        if let hex = brand.hex {
            SettingsMonogramAvatar(name: brand.name, colorHex: hex, size: size)
        } else {
            IconTile("sparkles", tint: ambient.accent, size: size)
        }
    }

    private func providerStatus(_ kind: TranslateProviderKind) -> (text: String, kind: SettingsStatusKind, icon: String) {
        func keyed(_ present: Bool) -> (String, SettingsStatusKind, String) {
            present ? ("密钥已配置", .success, "checkmark.circle.fill")
                    : ("尚未配置密钥", .warning, "exclamationmark.triangle.fill")
        }
        switch kind {
        case .ai: return ("使用 AI 设置", .info, "sparkles")
        case .deepl: return keyed(!deeplKey.isEmpty)
        case .google: return keyed(!googleKey.isEmpty)
        case .azure: return keyed(!azureKey.isEmpty)
        case .appleNative: return ("无需密钥", .neutral, "checkmark")
        }
    }

    private func providerRow(title: String, selection: Binding<TranslateProviderKind>) -> some View {
        let status = providerStatus(selection.wrappedValue)
        return LabeledContent {
            Picker(title, selection: selection) {
                ForEach(TranslateProviderKind.allCases, id: \.self) { kind in
                    Text(kind.displayName).tag(kind)
                }
            }
            .labelsHidden()
            .fixedSize()
        } label: {
            HStack(alignment: .center, spacing: 12) {
                providerAvatar(selection.wrappedValue, size: 32)
                VStack(alignment: .leading, spacing: 4) {
                    Text(title)
                    SettingsStatusPill(text: status.text, kind: status.kind, systemImage: status.icon)
                }
            }
        }
        .padding(.vertical, 4)
    }

    private func languagePicker(
        _ title: String, allowAuto: Bool, selection: Binding<TranslationLanguage>
    ) -> some View {
        Picker(title, selection: selection) {
            ForEach(TranslationLanguage.allCases.filter { allowAuto || $0 != .auto }, id: \.self) { lang in
                Text(lang.displayName).tag(lang)
            }
        }
    }

    private func credentialHeader(provider: TranslateProviderKind, isConfigured: Bool) -> some View {
        HStack(spacing: 8) {
            providerAvatar(provider, size: 20)
            Text("\(provider.displayName) 凭据")
            Spacer(minLength: 0)
            SettingsStatusPill(
                text: isConfigured ? "已配置" : "未配置",
                kind: isConfigured ? .success : .neutral,
                systemImage: isConfigured ? "checkmark.circle.fill" : "circle.dashed"
            )
        }
    }

    private func bar(_ color: Color, _ width: CGFloat) -> some View {
        Capsule(style: .continuous).fill(color).frame(width: width, height: 4)
    }

    @ViewBuilder
    private func displayModePreview(_ mode: TranslationDisplayMode) -> some View {
        let original = Color.primary.opacity(ambient.eInk ? 0.45 : 0.28)
        let translated = ambient.accent.opacity(ambient.eInk ? 0.95 : 0.80)
        ZStack {
            ambient.surface(.inset)
            switch mode {
            case .off:
                Image(systemName: "text.badge.xmark")
                    .font(.system(size: 18, weight: .medium))
                    .foregroundStyle(.secondary)
            case .bilingual:
                VStack(alignment: .leading, spacing: 4) {
                    bar(original, 56); bar(translated, 44)
                    bar(original, 50); bar(translated, 38)
                }
            case .translationOnly:
                VStack(alignment: .leading, spacing: 4) {
                    bar(translated, 56); bar(translated, 44); bar(translated, 50)
                }
            case .originalOnly:
                VStack(alignment: .leading, spacing: 4) {
                    bar(original, 56); bar(original, 44); bar(original, 50)
                }
            }
        }
    }

    // MARK: Logic

    private func storeKey(_ value: String, provider: TranslateProviderKind) {
        let ref = TranslationPreferences.apiKeyRef(for: provider)
        if value.isEmpty {
            try? appState.keychain.delete(forKey: ref)
        } else {
            try? appState.keychain.setString(value, forKey: ref)
        }
    }

    private func runTranslationTest() async {
        isTesting = true
        testError = nil
        testOutput = ""
        defer { isTesting = false }

        let provider = appState.translationPrefs.selectionProvider
        var cfg = TranslationBackendConfig.defaultConfig(for: provider)
        if provider == .deepl { cfg.endpointURL = appState.translationPrefs.deeplEndpointURL }
        if provider == .azure { cfg.region = appState.translationPrefs.azureRegion }
        cfg.apiKeyRef = TranslationPreferences.apiKeyRef(for: provider)

        do {
            testOutput = try await appState.translationService.translate(
                text: testInput,
                from: appState.translationPrefs.selectionFromLanguage,
                to: appState.translationPrefs.selectionToLanguage,
                provider: provider,
                isFullText: false,
                backendConfig: cfg,
                aiProvider: appState.aiPrefs.selectedProvider,
                bypassCache: true
            )
        } catch {
            testError = error.localizedDescription
        }
    }
}

// MARK: - Pane 6: Narrate / TTS Settings

public struct TTSSettingsPane: View {
    @Bindable var appState: AppState

    @State private var primarySecret: String = ""
    @State private var secondarySecret: String = ""
    @State private var voiceFilterText: String = ""
    @State private var loadedVoices: [TTSVoiceInfo] = []
    @State private var isLoadingVoices: Bool = false
    @State private var sampleText: String = "欢迎使用 LaPlace Reader，这是一段语音朗读试听文本。"
    @State private var expandedGroups: Set<String> = []
    @State private var previewingVoiceId: String?

    @DSAmbient private var ambient

    private var selectedEngine: TTSEngineKind { appState.ttsPrefs.selectedEngine }
    private var isFiltering: Bool {
        !voiceFilterText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private func languageSortRank(_ code: String, activeCode: String?) -> Int {
        if let activeCode, code.caseInsensitiveCompare(activeCode) == .orderedSame { return 0 }
        let lower = code.lowercased()
        if lower == "zh-cn" || lower == "zh_cn" || lower == "zh-hans" { return 1 }
        if lower.hasPrefix("zh") { return 2 }
        if lower.hasPrefix("en") { return 3 }
        if lower.hasPrefix("ja") { return 4 }
        return 10
    }

    private var groupedVoices: [(language: String, voices: [TTSVoiceInfo])] {
        let q = voiceFilterText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let filtered = loadedVoices.filter { v in
            guard !q.isEmpty else { return true }
            return v.name.lowercased().contains(q)
                || v.languageCode.lowercased().contains(q)
                || languageTitle(v.languageCode).lowercased().contains(q)
                || v.id.lowercased().contains(q)
        }
        let activeCode = loadedVoices.first(where: { $0.id == currentVoiceId })?.languageCode
        let grouped = Dictionary(grouping: filtered) { $0.languageCode }
        return grouped.keys.sorted { lhs, rhs in
            let r1 = languageSortRank(lhs, activeCode: activeCode)
            let r2 = languageSortRank(rhs, activeCode: activeCode)
            if r1 != r2 { return r1 < r2 }
            return lhs < rhs
        }.map { lang in
            (language: lang, voices: grouped[lang] ?? [])
        }
    }

    public var body: some View {
        SettingsForm {
            engineSection
            parametersSection

            if selectedEngine != .system {
                cloudEngineConfigSection
            }

            previewSection
            voiceBrowserSection
        }
        .onAppear { loadSecretsAndVoices() }
        .onChange(of: loadedVoices) { _, _ in revealCurrentVoiceGroup() }
    }

    // MARK: Sections

    private func engineIcon(_ engine: TTSEngineKind) -> String {
        switch engine {
        case .system: return "macwindow"
        case .openai: return "sparkles"
        case .azure: return "cloud"
        case .aliyun: return "cloud.sun"
        }
    }

    private var engineSection: some View {
        Section {
            LabeledContent {
                Picker("朗读引擎", selection: Binding(
                    get: { appState.ttsPrefs.selectedEngine },
                    set: {
                        appState.ttsPrefs.selectedEngine = $0
                        appState.applyTTSPreferences()
                        loadSecretsAndVoices()
                    }
                )) {
                    ForEach(TTSEngineKind.allCases, id: \.self) { engine in
                        Text(engine.displayName).tag(engine)
                    }
                }
                .labelsHidden()
                .fixedSize()
            } label: {
                HStack(alignment: .center, spacing: 12) {
                    SettingsIconTile(systemImage: engineIcon(selectedEngine), size: 28)
                    Text(selectedEngine.displayName)
                        .font(.system(size: 13, weight: .semibold))
                }
            }
            .padding(.vertical, 2)
        } header: {
            Text("朗读引擎")
        }
    }

    private var parametersSection: some View {
        Section {
            DSSliderRow(
                title: "语速",
                value: Binding(
                    get: { appState.ttsPrefs.rate },
                    set: { appState.ttsPrefs.rate = $0; appState.ttsCoordinator.setRate($0) }
                ),
                in: 0.5...2.5,
                step: 0.05,
                valueText: String(format: "%.2f×", appState.ttsPrefs.rate)
            )

            DSSliderRow(
                title: "音调",
                value: Binding(
                    get: { appState.ttsPrefs.pitch },
                    set: { appState.ttsPrefs.pitch = $0; appState.ttsCoordinator.setPitch($0) }
                ),
                in: 0.5...2.0,
                step: 0.05,
                valueText: String(format: "%.2f", appState.ttsPrefs.pitch)
            )

            DSSliderRow(
                title: "音量",
                value: Binding(
                    get: { appState.ttsPrefs.volume },
                    set: { appState.ttsPrefs.volume = $0; appState.ttsCoordinator.setVolume($0) }
                ),
                in: 0.0...1.0,
                step: 0.05,
                valueText: "\(Int((appState.ttsPrefs.volume * 100).rounded()))%"
            )
        } header: {
            Text("朗读参数")
        }
    }

    @ViewBuilder
    private var cloudEngineConfigSection: some View {
        let cfg = appState.ttsPrefs.config(for: selectedEngine)
        Section {
            switch selectedEngine {
            case .openai:
                configField("接口地址 (URL)", prompt: "https://api.openai.com/v1", binding: configFieldBinding(\.endpointURL))
                configField("模型名称", prompt: "gpt-4o-mini-tts", binding: configFieldBinding(\.model))
                configField("音色 ID", prompt: "alloy", binding: configFieldBinding(\.voiceId))
                configField("朗读指令（可选）", prompt: "例如：语气沉稳、语速适中", binding: configFieldBinding(\.instructions))
                secretField("API Key", text: $primarySecret) { saveSecret($0, ref: cfg.apiKeyRef) }

            case .azure:
                configField("服务区域", prompt: "eastasia", binding: configFieldBinding(\.region))
                configField("音色简称", prompt: "zh-CN-XiaoxiaoNeural", binding: configFieldBinding(\.voiceId))
                secretField("语音密钥 (Key)", text: $primarySecret) { saveSecret($0, ref: cfg.apiKeyRef) }

            case .aliyun:
                configField("接口地址 (URL)", prompt: "", binding: configFieldBinding(\.endpointURL))
                configField("应用 AppKey", prompt: "", binding: configFieldBinding(\.appKey))
                configField("音色 ID", prompt: "xiaoyun", binding: configFieldBinding(\.voiceId))
                secretField("访问密钥 ID", text: $primarySecret) { saveSecret($0, ref: cfg.apiKeyRef) }
                secretField("访问密钥 Secret", text: $secondarySecret) { saveSecret($0, ref: cfg.secondarySecretRef) }

            case .system:
                EmptyView()
            }
        } header: {
            Text("\(selectedEngine.displayName) 参数")
        }
    }

    private func configField(_ title: String, prompt: String, binding: Binding<String>) -> some View {
        LabeledContent(title) {
            TextField("", text: binding, prompt: Text(prompt))
                .labelsHidden()
                .multilineTextAlignment(.trailing)
                .textFieldStyle(.plain)
        }
    }

    private func secretField(_ title: String, text: Binding<String>, onChange: @escaping (String) -> Void) -> some View {
        LabeledContent(title) {
            SecureField("", text: text, prompt: Text("粘贴密钥"))
                .labelsHidden()
                .multilineTextAlignment(.trailing)
                .textFieldStyle(.plain)
                .onChange(of: text.wrappedValue) { _, val in onChange(val) }
        }
    }

    private var previewSection: some View {
        Section {
            LabeledContent("试听文本") {
                TextField("", text: $sampleText, prompt: Text("输入一段用于试听的文字"))
                    .labelsHidden()
                    .multilineTextAlignment(.trailing)
                    .textFieldStyle(.plain)
            }

            HStack(spacing: 8) {
                Button {
                    Task { await previewCurrentVoice() }
                } label: {
                    Label(
                        appState.ttsCoordinator.isPreviewing ? "正在试听…" : "试听当前音色",
                        systemImage: "speaker.wave.2.fill"
                    )
                    .symbolEffect(.variableColor.iterative, isActive: appState.ttsCoordinator.isPreviewing && !appState.appearance.eInkMode)
                }
                .buttonStyle(.dsPrimary(compact: true))
                .disabled(appState.ttsCoordinator.isPreviewing)

                if appState.ttsCoordinator.isPreviewing {
                    Button {
                        appState.ttsCoordinator.stop()
                    } label: {
                        Label("停止", systemImage: "stop.fill")
                    }
                    .buttonStyle(.dsSecondary(compact: true, destructive: true))
                }

                Spacer(minLength: 0)

                HStack(spacing: 6) {
                    SettingsLevelMeter(level: Int((appState.ttsPrefs.volume * 5).rounded()))
                    Text("音量 \(Int((appState.ttsPrefs.volume * 100).rounded()))%")
                        .font(Theme.Typography.numeric(11, weight: .medium))
                        .foregroundStyle(.secondary)
                }
            }
        } header: {
            Text("试听")
        }
    }

    private var voiceBrowserSection: some View {
        let groups = groupedVoices
        return Section {
            HStack(spacing: 8) {
                Image(systemName: "magnifyingglass")
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
                TextField("", text: $voiceFilterText, prompt: Text("按语言或名称筛选音色"))
                    .labelsHidden()
                    .textFieldStyle(.plain)
                if isFiltering {
                    Button {
                        voiceFilterText = ""
                    } label: {
                        Image(systemName: "xmark.circle.fill")
                            .foregroundStyle(.secondary)
                            .frame(width: 28, height: 28)
                            .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .help("清除筛选")
                    .accessibilityLabel("清除筛选")
                }
                Button {
                    Task { await refreshVoices() }
                } label: {
                    Group {
                        if isLoadingVoices {
                            ProgressView().controlSize(.small)
                        } else {
                            Image(systemName: "arrow.clockwise")
                                .font(.system(size: 13, weight: .medium))
                        }
                    }
                    .frame(width: 28, height: 28)
                    .contentShape(Rectangle())
                }
                .buttonStyle(.borderless)
                .disabled(isLoadingVoices)
                .help("刷新音色列表")
                .accessibilityLabel("刷新音色列表")
            }

            if isLoadingVoices && loadedVoices.isEmpty {
                HStack(spacing: 8) {
                    ProgressView().controlSize(.small)
                    Text("正在加载音色…").foregroundStyle(.secondary)
                }
            } else if groups.isEmpty {
                voiceEmptyState
            } else {
                ForEach(groups, id: \.language) { group in
                    DisclosureGroup(isExpanded: expansionBinding(for: group.language)) {
                        ForEach(group.voices) { voice in
                            voiceRow(voice)
                        }
                    } label: {
                        HStack(spacing: 8) {
                            Text(languageTitle(group.language))
                                .fontWeight(.medium)
                            Text(group.language)
                                .font(.system(size: 11))
                                .foregroundStyle(.tertiary)
                            Spacer(minLength: 0)
                            Text("\(group.voices.count)")
                                .font(.system(size: 11, weight: .medium).monospacedDigit())
                                .foregroundStyle(.secondary)
                                .padding(.horizontal, 7)
                                .padding(.vertical, 2)
                                .background(Capsule(style: .continuous).fill(Color.primary.opacity(0.07)))
                                .accessibilityLabel("\(group.voices.count) 个音色")
                        }
                    }
                }
            }
        } header: {
            HStack {
                Text("音色")
                Spacer(minLength: 0)
                if !loadedVoices.isEmpty {
                    Text("共 \(loadedVoices.count) 个")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
            }
        }
    }

    private var voiceEmptyState: some View {
        VStack(spacing: 6) {
            Image(systemName: isFiltering ? "magnifyingglass" : "person.wave.2")
                .font(.system(size: 22, weight: .medium))
                .foregroundStyle(.secondary)
            Text(isFiltering ? "没有匹配的音色" : "暂无可用音色")
                .font(.callout.weight(.medium))
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 16)
        .accessibilityElement(children: .combine)
    }

    private func voiceRow(_ voice: TTSVoiceInfo) -> some View {
        let isCurrent = currentVoiceId == voice.id
        let isPlaying = previewingVoiceId == voice.id
        return HStack(spacing: 10) {
            Button {
                if isPlaying {
                    appState.ttsCoordinator.stop()
                } else {
                    Task { await previewVoice(voice) }
                }
            } label: {
                Image(systemName: isPlaying ? "stop.circle.fill" : "play.circle.fill")
                    .font(.system(size: 20, weight: .medium))
                    .symbolRenderingMode(.hierarchical)
                    .foregroundStyle(ambient.accent)
                    .frame(width: 28, height: 28)
                    .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .help(isPlaying ? "停止试听" : "试听此音色")
            .accessibilityLabel(isPlaying ? "停止试听 \(voice.name)" : "试听 \(voice.name)")

            Button {
                selectVoice(voice)
            } label: {
                HStack(spacing: 8) {
                    VStack(alignment: .leading, spacing: 2) {
                        Text(voice.name)
                            .fontWeight(isCurrent ? .semibold : .regular)
                        Text(voiceDetail(voice))
                            .font(.system(size: 11))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .truncationMode(.middle)
                    }
                    Spacer(minLength: 8)
                    if isPlaying {
                        SettingsLevelMeter(level: 4, bars: 4)
                    }
                    if isCurrent {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 16, weight: .medium))
                            .foregroundStyle(ambient.accent)
                            .accessibilityHidden(true)
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .help("选用此音色")
        }
        .padding(.vertical, 2)
        .padding(.horizontal, 6)
        .background(
            RoundedRectangle(cornerRadius: SettingsMetrics.chipRadius, style: .continuous)
                .fill(isCurrent ? ambient.accentSelectionFill : Color.clear)
        )
        .accessibilityElement(children: .contain)
        .accessibilityAddTraits(isCurrent ? .isSelected : [])
    }

    // MARK: View helpers

    private func expansionBinding(for language: String) -> Binding<Bool> {
        Binding(
            get: { isFiltering || expandedGroups.contains(language) },
            set: { open in
                if open { expandedGroups.insert(language) } else { expandedGroups.remove(language) }
            }
        )
    }

    private func revealCurrentVoiceGroup() {
        guard expandedGroups.isEmpty else { return }
        if let current = loadedVoices.first(where: { $0.id == currentVoiceId }) {
            expandedGroups.insert(current.languageCode)
        } else if let zh = loadedVoices.first(where: { $0.languageCode.lowercased().hasPrefix("zh") }) {
            expandedGroups.insert(zh.languageCode)
        }
    }

    private func languageTitle(_ code: String) -> String {
        let normalized = code.replacingOccurrences(of: "_", with: "-")
        return Locale(identifier: "zh-Hans").localizedString(forIdentifier: normalized) ?? code
    }

    private func voiceDetail(_ voice: TTSVoiceInfo) -> String {
        var parts: [String] = []
        if let gender = voice.gender?.lowercased() {
            if gender.hasPrefix("f") || gender.contains("女") { parts.append("女声") }
            else if gender.hasPrefix("m") || gender.contains("男") { parts.append("男声") }
        }
        if let quality = voice.quality, !quality.isEmpty { parts.append(quality) }
        parts.append(voice.id)
        return parts.joined(separator: " · ")
    }

    // MARK: Logic

    private var currentVoiceId: String {
        if selectedEngine == .system {
            return appState.ttsPrefs.systemVoiceId
        }
        return appState.ttsPrefs.config(for: selectedEngine).voiceId
    }

    private func configFieldBinding(_ keyPath: WritableKeyPath<TTSBackendConfig, String>) -> Binding<String> {
        Binding(
            get: { appState.ttsPrefs.config(for: selectedEngine)[keyPath: keyPath] },
            set: { newVal in
                var cfg = appState.ttsPrefs.config(for: selectedEngine)
                cfg[keyPath: keyPath] = newVal
                appState.ttsPrefs.setConfig(cfg)
                appState.applyTTSPreferences()
            }
        )
    }

    private func saveSecret(_ value: String, ref: String) {
        if value.isEmpty {
            try? appState.keychain.delete(forKey: ref)
        } else {
            try? appState.keychain.setString(value, forKey: ref)
        }
    }

    private func selectVoice(_ voice: TTSVoiceInfo) {
        if selectedEngine == .system {
            appState.ttsPrefs.systemVoiceId = voice.id
        } else {
            var cfg = appState.ttsPrefs.config(for: selectedEngine)
            cfg.voiceId = voice.id
            appState.ttsPrefs.setConfig(cfg)
        }
        appState.applyTTSPreferences()
    }

    private func loadSecretsAndVoices() {
        let cfg = appState.ttsPrefs.config(for: selectedEngine)
        primarySecret = (try? appState.keychain.getString(forKey: cfg.apiKeyRef)) ?? ""
        secondarySecret = (try? appState.keychain.getString(forKey: cfg.secondarySecretRef)) ?? ""
        Task { await refreshVoices() }
    }

    private func refreshVoices() async {
        isLoadingVoices = true
        defer { isLoadingVoices = false }
        appState.applyTTSPreferences()
        do {
            loadedVoices = try await appState.ttsCoordinator.availableVoices(for: selectedEngine)
        } catch {
            loadedVoices = []
            appState.showToast(error.localizedDescription, kind: .warning)
        }
    }

    private func previewCurrentVoice() async {
        appState.applyTTSPreferences()
        do {
            try await appState.ttsCoordinator.previewVoice(sampleText: sampleText, engine: selectedEngine)
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    /// Previews a specific voice without changing the saved selection.
    private func previewVoice(_ voice: TTSVoiceInfo) async {
        appState.applyTTSPreferences()
        var cfg = appState.ttsPrefs.config(for: selectedEngine)
        cfg.voiceId = voice.id
        previewingVoiceId = voice.id
        defer { previewingVoiceId = nil }
        do {
            try await appState.ttsCoordinator.previewVoice(
                sampleText: sampleText, engine: selectedEngine, configOverride: cfg
            )
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }
}
