import AppKit
import LaPlaceCore
import LaPlaceServices
import LaPlaceUI
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Private building blocks (tokens from DESIGN.md / SettingsMetrics)

/// Footer text at the minimum secondary size (11pt) — `.footnote` is 10pt on macOS.
private func paneFooter(_ text: String) -> some View {
    SettingsSectionFooter(text)
}

/// Rounded inset container used for code-ish content (regex, logs, match lists).
private struct InsetSurface<Content: View>: View {
    var padding: CGFloat = 12
    @ViewBuilder var content: () -> Content
    @DSAmbient private var ambient

    var body: some View {
        let shape = RoundedRectangle(cornerRadius: SettingsMetrics.controlRadius, style: .continuous)
        content()
            .padding(padding)
            .frame(maxWidth: .infinity, alignment: .leading)
            .background(shape.fill(ambient.surface(.inset)))
            .overlay(shape.strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
    }
}

/// Icon-only borderless button with VoiceOver label, tooltip and a ≥28pt hit target.
private struct PaneIconButton: View {
    let title: String
    let systemImage: String
    var role: ButtonRole? = nil
    let action: () -> Void

    var body: some View {
        Button(role: role, action: action) {
            Image(systemName: systemImage)
                .font(.system(size: 13, weight: .medium))
                .frame(minWidth: 28, minHeight: 28)
                .contentShape(Rectangle())
        }
        .buttonStyle(.borderless)
        .help(title)
        .accessibilityLabel(title)
    }
}

/// Small leading glyph for list rows (unified monochrome/accent SF Symbol inside soft tile).
private struct RowGlyph: View {
    let systemImage: String
    var tint: Color? = nil
    @DSAmbient private var ambient

    var body: some View {
        IconTile(systemImage, tint: ambient.resolveTint(tint), size: 28)
    }
}

// MARK: - Pane 7: Storage

public struct StorageSettingsPane: View {
    @Bindable var appState: AppState
    @State private var breakdown: StorageBreakdown = StorageBreakdown()
    @State private var importedFonts: [URL] = []
    @DSAmbient private var ambient

    private struct Slice: Identifiable {
        let id: Int
        let title: String
        let systemImage: String
        let bytes: Int64
        let color: Color
    }

    private var eInk: Bool { appState.appearance.eInkMode }

    private var slices: [Slice] {
        let raw: [(String, String, Int64, Color)] = [
            ("SQLite 数据库", "cylinder.split.1x2", breakdown.databaseBytes, Theme.info),
            ("电子书文件", "books.vertical", breakdown.booksBytes, ambient.accent),
            ("封面图片", "photo", breakdown.coversBytes, Theme.warning),
            ("自定义字体", "f.cursive.circle", breakdown.fontsBytes, Theme.success),
            ("阅读背景图", "photo.artframe", breakdown.backgroundsBytes, Theme.chartPalette[5]),
            ("缓存目录", "internaldrive", breakdown.cacheBytes, .gray),
            ("运行日志", "doc.text", breakdown.logsBytes, Theme.chartPalette[3])
        ]
        return raw.enumerated().map { idx, item in
            // E-Ink: monochrome ramp instead of hues.
            let color = eInk ? Color.primary.opacity(max(0.18, 0.95 - Double(idx) * 0.13)) : item.3
            return Slice(id: idx, title: item.0, systemImage: item.1, bytes: item.2, color: color)
        }
    }

    public var body: some View {
        SettingsForm {
            Section {
                usageHero
                usageBar
                usageLegend
            } header: {
                Text("磁盘空间占用")
            }

            Section {
                HStack(spacing: 8) {
                    Button {
                        clearCache()
                    } label: {
                        Label("清理缓存", systemImage: "trash")
                    }
                    .buttonStyle(.dsSecondary(compact: true))
                    .help("清理缓存")

                    Button {
                        NSWorkspace.shared.open(appState.storage.baseDirectory)
                    } label: {
                        Label("在访达中打开数据目录", systemImage: "folder")
                    }
                    .buttonStyle(.dsSecondary(compact: true))
                    .help("在访达中显示数据目录")

                    Spacer(minLength: 0)

                    PaneIconButton(title: "重新计算占用空间", systemImage: "arrow.clockwise") {
                        reloadStorage()
                    }
                }
            }

            Section {
                LabeledContent("已导入字体") {
                    Text("\(importedFonts.count) 个")
                        .font(.system(.body, design: .rounded).monospacedDigit())
                        .foregroundStyle(.secondary)
                }

                if importedFonts.isEmpty {
                    HStack(spacing: 8) {
                        Image(systemName: "f.cursive.circle")
                            .font(.system(size: 14, weight: .medium))
                            .foregroundStyle(.tertiary)
                        Text("尚未导入自定义字体")
                            .foregroundStyle(.secondary)
                    }
                } else {
                    ForEach(importedFonts, id: \.path) { url in
                        HStack(spacing: 12) {
                            RowGlyph(systemImage: "f.cursive.circle")
                            Text(url.lastPathComponent)
                                .lineLimit(1)
                                .truncationMode(.middle)
                            Spacer(minLength: 8)
                            PaneIconButton(title: "删除字体 \(url.lastPathComponent)", systemImage: "trash", role: .destructive) {
                                try? FileManager.default.removeItem(at: url)
                                reloadStorage()
                            }
                        }
                    }
                }

                Button {
                    importCustomFonts()
                } label: {
                    Label("导入字体文件…", systemImage: "plus")
                }
                .buttonStyle(.dsSecondary(compact: true))
                .help("支持 .ttf、.otf、.ttc 字体文件")
            } header: {
                Text("自定义阅读字体")
            }
        }
        .onAppear { reloadStorage() }
    }

    // MARK: Usage visuals

    private var usageHero: some View {
        HStack(alignment: .firstTextBaseline) {
            Text("总计占用")
                .font(.headline)
            Spacer()
            Text(UIFormatters.formatByteCount(breakdown.totalBytes))
                .font(.system(size: 22, weight: .semibold, design: .rounded).monospacedDigit())
                .contentTransition(.numericText())
        }
        .accessibilityElement(children: .combine)
    }

    private var usageBar: some View {
        let total = max(breakdown.totalBytes, 1)
        let visible = slices.filter { $0.bytes > 0 }
        return GeometryReader { geo in
            let gap: CGFloat = 2
            let usable = max(0, geo.size.width - gap * CGFloat(max(visible.count - 1, 0)))
            HStack(spacing: gap) {
                ForEach(visible) { slice in
                    Rectangle()
                        .fill(slice.color)
                        .frame(width: max(3, usable * CGFloat(slice.bytes) / CGFloat(total)))
                }
                if visible.isEmpty { Spacer(minLength: 0) }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .clipShape(Capsule(style: .continuous))
        }
        .frame(height: 12)
        .background(Capsule(style: .continuous).fill(Color.primary.opacity(0.08)))
        .clipShape(Capsule(style: .continuous))
        .animation(eInk ? nil : .smooth, value: breakdown.totalBytes)
        .accessibilityElement()
        .accessibilityLabel("存储占用分布")
        .accessibilityValue(slices.map { "\($0.title) \(UIFormatters.formatByteCount($0.bytes))" }.joined(separator: "，"))
    }

    private var usageLegend: some View {
        let columns = [GridItem(.flexible(), spacing: 24), GridItem(.flexible())]
        let total = breakdown.totalBytes
        return LazyVGrid(columns: columns, alignment: .leading, spacing: 12) {
            ForEach(slices) { slice in
                HStack(spacing: 8) {
                    Circle().fill(slice.color).frame(width: 8, height: 8)
                    Text(slice.title)
                        .lineLimit(1)
                    Spacer(minLength: 4)
                    VStack(alignment: .trailing, spacing: 0) {
                        Text(UIFormatters.formatByteCount(slice.bytes))
                            .font(.system(.body, design: .rounded).monospacedDigit())
                        if total > 0 {
                            Text(String(format: "%.1f%%", Double(slice.bytes) / Double(total) * 100))
                                .font(.system(size: 11, design: .rounded).monospacedDigit())
                                .foregroundStyle(.secondary)
                        }
                    }
                }
                .accessibilityElement(children: .combine)
            }
        }
        .padding(.vertical, 4)
    }

    // MARK: Logic (unchanged)

    private func reloadStorage() {
        breakdown = appState.storage.calculateStorageBreakdown()
        importedFonts = appState.storage.listImportedFonts()
    }

    private func clearCache() {
        do {
            try appState.storage.clearCache()
            Task { await CoverImageCache.shared.clearAll() }
            reloadStorage()
            appState.showToast("缓存已清理", kind: .success)
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    private func importCustomFonts() {
        let panel = NSOpenPanel()
        panel.allowsMultipleSelection = true
        panel.message = "选择要导入的自定义字体文件"
        panel.allowedContentTypes = [
            UTType(filenameExtension: "ttf") ?? .font,
            UTType(filenameExtension: "otf") ?? .font,
            UTType(filenameExtension: "ttc") ?? .font
        ]
        guard panel.runModal() == .OK else { return }
        do {
            try appState.storage.ensureDirectoriesExist()
            var copied = 0
            for src in panel.urls {
                let dst = appState.storage.fontsDirectory.appendingPathComponent(src.lastPathComponent)
                if FileManager.default.fileExists(atPath: dst.path) {
                    try? FileManager.default.removeItem(at: dst)
                }
                try FileManager.default.copyItem(at: src, to: dst)
                copied += 1
            }
            reloadStorage()
            appState.showToast("已导入 \(copied) 个字体文件", kind: .success)
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }
}

// MARK: - Pane 8: Search & Import

public struct SearchAndImportSettingsPane: View {
    @Bindable var appState: AppState

    @State private var newEngineName: String = ""
    @State private var newEngineTemplate: String = "https://zh.wikipedia.org/wiki/Special:Search?search={query}"

    @State private var newRuleName: String = ""
    @State private var newRulePattern: String = #"^\s*第[一二三四五六七八九十零〇百千万两0-9]+回.*$"#
    @State private var newRuleCaseSensitive: Bool = false
    @State private var sampleTestText: String = "第一章 起始之地\n正文内容……\n第二章 新的发现\n更多正文内容。\n第3章 终章"

    private var monoBody: Font { .system(size: 12, design: .monospaced) }

    public var body: some View {
        SettingsForm {
            engineListSection
            addEngineSection
            chapterRuleSection
            addRuleSection
            testerSection
        }
    }

    // MARK: 划词搜索

    private var engineListSection: some View {
        Section {
            ForEach(appState.translationPrefs.allSearchEngines) { engine in
                engineRow(engine)
            }

            HStack {
                Text("搜索结果打开方式")
                Spacer()
                SettingsSegmented(
                    selection: Binding(
                        get: { appState.translationPrefs.searchDisplayMode },
                        set: { appState.translationPrefs.searchDisplayMode = $0 }
                    ),
                    options: [
                        .init(.popup, "应用内浮层"),
                        .init(.inAppBrowser, "应用内窗口"),
                        .init(.externalBrowser, "默认浏览器")
                    ],
                    fill: false
                )
            }
        } header: {
            Text("划词网页搜索引擎")
        }
    }

    private func engineRow(_ engine: SearchEngineConfig) -> some View {
        let isDefault = appState.translationPrefs.selectedSearchEngineId == engine.id
        return HStack(spacing: 8) {
            Button {
                appState.translationPrefs.selectedSearchEngineId = engine.id
            } label: {
                HStack(spacing: 12) {
                    RowGlyph(systemImage: engine.isBuiltin ? "magnifyingglass" : "globe")
                    VStack(alignment: .leading, spacing: 1) {
                        Text(engine.name)
                        Text(engine.urlTemplate)
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .truncationMode(.middle)
                    }
                    Spacer(minLength: 8)
                    if isDefault {
                        SettingsStatusPill(text: "默认", kind: .info, systemImage: "checkmark")
                    }
                }
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            .help("设为默认搜索引擎")
            .accessibilityLabel("\(engine.name)\(isDefault ? "，当前默认" : "")")
            .accessibilityHint("设为默认搜索引擎")
            .accessibilityAddTraits(isDefault ? .isSelected : [])

            if !engine.isBuiltin {
                PaneIconButton(title: "删除搜索引擎 \(engine.name)", systemImage: "trash", role: .destructive) {
                    if let updated = try? appState.searchEngineService.deleteCustomEngine(id: engine.id, from: appState.translationPrefs.customSearchEngines) {
                        appState.translationPrefs.customSearchEngines = updated
                    }
                }
            }
        }
    }

    private var addEngineSection: some View {
        Section {
            TextField("名称", text: $newEngineName, prompt: Text("例如 维基百科"))
            TextField("搜索模板 URL", text: $newEngineTemplate, prompt: Text("含 {query} 占位符"))
                .font(monoBody)
            HStack {
                Spacer()
                Button {
                    addEngine()
                } label: {
                    Label("添加引擎", systemImage: "plus")
                }
                .buttonStyle(.dsSecondary(compact: true))
                .disabled(newEngineName.trimmingCharacters(in: .whitespaces).isEmpty
                          || newEngineTemplate.trimmingCharacters(in: .whitespaces).isEmpty)
            }
        } header: {
            Text("添加自定义引擎")
        }
    }

    private func addEngine() {
        do {
            let res = try appState.searchEngineService.addCustomEngine(
                name: newEngineName,
                urlTemplate: newEngineTemplate,
                to: appState.translationPrefs.customSearchEngines
            )
            appState.translationPrefs.customSearchEngines = res.updatedCustomList
            newEngineName = ""
            appState.showToast("已添加搜索引擎", kind: .success)
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    // MARK: TXT 分章

    private var chapterRuleSection: some View {
        let activeRule = appState.reading.activeChapterSplitRule
        return Section {
            Picker("当前生效规则", selection: Binding(
                get: { appState.reading.selectedChapterSplitRuleId },
                set: { appState.reading.selectedChapterSplitRuleId = $0 }
            )) {
                ForEach(appState.reading.allChapterSplitRules) { rule in
                    Text(rule.name).tag(rule.id)
                }
            }

            InsetSurface(padding: 10) {
                Text(activeRule.pattern)
                    .font(monoBody)
                    .foregroundStyle(.secondary)
                    .textSelection(.enabled)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .accessibilityLabel("当前规则的正则表达式")

            ForEach(appState.reading.customChapterSplitRules) { rule in
                HStack(spacing: 12) {
                    RowGlyph(systemImage: "text.badge.checkmark")
                    VStack(alignment: .leading, spacing: 1) {
                        Text(rule.name)
                        Text(rule.pattern)
                            .font(.system(size: 11, design: .monospaced))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                            .truncationMode(.middle)
                    }
                    Spacer(minLength: 8)
                    PaneIconButton(title: "删除分章规则 \(rule.name)", systemImage: "trash", role: .destructive) {
                        appState.reading.customChapterSplitRules.removeAll { $0.id == rule.id }
                        if appState.reading.selectedChapterSplitRuleId == rule.id {
                            appState.reading.selectedChapterSplitRuleId = ChapterSplitRule.defaultRuleId
                        }
                    }
                }
            }
        } header: {
            Text("TXT 正则分章规则")
        }
    }

    private var addRuleSection: some View {
        Section {
            TextField("规则名称", text: $newRuleName, prompt: Text("例如 第 N 回"))
            TextField("正则表达式", text: $newRulePattern)
                .font(monoBody)
            Toggle("区分大小写", isOn: $newRuleCaseSensitive)
            HStack {
                Spacer()
                Button {
                    addRule()
                } label: {
                    Label("添加规则", systemImage: "plus")
                }
                .buttonStyle(.dsSecondary(compact: true))
                .disabled(newRuleName.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                          || newRulePattern.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
        } header: {
            Text("新增自定义分章规则")
        }
    }

    private func addRule() {
        let name = newRuleName.trimmingCharacters(in: .whitespacesAndNewlines)
        let pat = newRulePattern.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !name.isEmpty, !pat.isEmpty else { return }
        let candidate = ChapterSplitRule(name: name, pattern: pat, isBuiltin: false, caseSensitive: newRuleCaseSensitive)
        do {
            _ = try candidate.makeRegex()
            appState.reading.customChapterSplitRules.append(candidate)
            appState.reading.selectedChapterSplitRuleId = candidate.id
            newRuleName = ""
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }

    // MARK: 实时测试器

    private var testerSection: some View {
        let activeRule = appState.reading.activeChapterSplitRule
        let regexValid = (try? activeRule.makeRegex()) != nil
        let matchedLines = testMatches(for: activeRule)
        return Section {
            TextEditor(text: $sampleTestText)
                .font(monoBody)
                .scrollContentBackground(.hidden)
                .padding(8)
                .frame(height: 104)
                .background(
                    RoundedRectangle(cornerRadius: SettingsMetrics.controlRadius, style: .continuous)
                        .fill(Color.primary.opacity(0.045))
                )
                .overlay(
                    RoundedRectangle(cornerRadius: SettingsMetrics.controlRadius, style: .continuous)
                        .strokeBorder(Color(nsColor: .separatorColor).opacity(0.6), lineWidth: 0.5)
                )
                .accessibilityLabel("测试文本")

            SettingsResultCard(state: testerState(valid: regexValid, count: matchedLines.count))

            if !matchedLines.isEmpty {
                InsetSurface(padding: 10) {
                    VStack(alignment: .leading, spacing: 6) {
                        ForEach(Array(matchedLines.enumerated()), id: \.offset) { idx, line in
                            HStack(alignment: .firstTextBaseline, spacing: 8) {
                                Text("\(idx + 1)")
                                    .font(.system(size: 11, weight: .medium, design: .rounded).monospacedDigit())
                                    .foregroundStyle(.secondary)
                                    .frame(minWidth: 18, alignment: .trailing)
                                Text(line)
                                    .font(monoBody)
                                    .textSelection(.enabled)
                            }
                        }
                    }
                }
            }
        } header: {
            Text("实时分章测试器")
        }
    }

    private func testerState(valid: Bool, count: Int) -> SettingsResultState {
        if !valid { return .failure("当前规则的正则表达式无效") }
        if count == 0 { return .failure("未匹配到章节标题行") }
        return .success("匹配到 \(count) 个章节标题")
    }

    private func testMatches(for rule: ChapterSplitRule) -> [String] {
        guard let regex = try? rule.makeRegex() else { return [] }
        let nsText = sampleTestText as NSString
        let matches = regex.matches(in: sampleTestText, range: NSRange(location: 0, length: nsText.length))
        return matches.map { nsText.substring(with: $0.range).trimmingCharacters(in: .whitespacesAndNewlines) }
    }
}

// MARK: - Pane 9: Network & Security

public struct NetworkSecuritySettingsPane: View {
    @Bindable var appState: AppState

    @State private var isTestingProxy: Bool = false
    @State private var proxyTestResult: ProxyTestResult? = nil
    @State private var newAllowedHost: String = ""

    private var proxyResultState: SettingsResultState {
        if isTestingProxy { return .running("正在通过代理测试连接…") }
        guard let res = proxyTestResult else { return .idle }
        let text = "\(res.message)（\(res.latencyMs) 毫秒）"
        return res.success ? .success(text) : .failure(text)
    }

    public var body: some View {
        SettingsForm {
            proxySection
            proxyTestSection
            caToggleSection
            certificatesSection
            hostsSection
        }
    }

    // MARK: 代理

    private var proxySection: some View {
        Section {
            Toggle("启用全局 HTTP/HTTPS 代理", isOn: Binding(
                get: { appState.networkPrefs.proxyEnabled },
                set: {
                    appState.networkPrefs.proxyEnabled = $0
                    appState.applyNetworkConfig()
                }
            ))

            TextField("代理主机", text: Binding(
                get: { appState.networkPrefs.proxyHost },
                set: { appState.networkPrefs.proxyHost = $0; appState.applyNetworkConfig() }
            ), prompt: Text("例如 127.0.0.1"))
            .multilineTextAlignment(.trailing)

            TextField("端口", value: Binding(
                get: { appState.networkPrefs.proxyPort },
                set: { appState.networkPrefs.proxyPort = $0; appState.applyNetworkConfig() }
            ), format: .number.grouping(.never), prompt: Text("例如 7890"))
            .multilineTextAlignment(.trailing)
            .monospacedDigit()

            TextField("连通性测试 URL", text: Binding(
                get: { appState.networkPrefs.proxyTestURL },
                set: { appState.networkPrefs.proxyTestURL = $0 }
            ))
            .multilineTextAlignment(.trailing)
        } header: {
            Text("全局 HTTP 代理")
        }
    }

    private var proxyTestSection: some View {
        Section {
            HStack {
                Button {
                    Task { await runStrictProxyTest() }
                } label: {
                    Label("严格代理测试", systemImage: "network")
                }
                .buttonStyle(.dsPrimary(compact: true))
                .disabled(isTestingProxy)
                .help("严格代理测试")
                Spacer()
            }
            SettingsResultCard(state: proxyResultState, idleHint: "尚未测试")
        } header: {
            Text("连通性测试")
        }
    }

    // MARK: 自定义 CA

    private var caToggleSection: some View {
        Section {
            Toggle("仅对白名单主机信任已导入的 CA 证书", isOn: Binding(
                get: { appState.networkPrefs.customCAEnabled },
                set: { appState.networkPrefs.customCAEnabled = $0; appState.applyNetworkConfig() }
            ))
        } header: {
            Text("自定义 CA 证书信任")
        } footer: {
            paneFooter("仅对白名单域名生效")
        }
    }

    private var certificatesSection: some View {
        Section {
            if appState.networkPrefs.customCACertificateFileNames.isEmpty {
                HStack(spacing: 8) {
                    Image(systemName: "lock.doc").foregroundStyle(.tertiary)
                    Text("尚未导入证书").foregroundStyle(.secondary)
                }
            }
            ForEach(appState.networkPrefs.customCACertificateFileNames, id: \.self) { fileName in
                HStack(spacing: 12) {
                    RowGlyph(systemImage: "checkmark.seal.fill", tint: Theme.success)
                    Text(fileName)
                        .font(.system(size: 13, design: .monospaced))
                        .lineLimit(1)
                        .truncationMode(.middle)
                    Spacer(minLength: 8)
                    PaneIconButton(title: "移除证书 \(fileName)", systemImage: "trash", role: .destructive) {
                        let url = appState.storage.certificatesDirectory.appendingPathComponent(fileName)
                        try? FileManager.default.removeItem(at: url)
                        appState.networkPrefs.customCACertificateFileNames.removeAll { $0 == fileName }
                        appState.applyNetworkConfig()
                    }
                }
            }
            Button {
                importCACertificate()
            } label: {
                Label("导入证书…", systemImage: "plus")
            }
            .buttonStyle(.dsSecondary(compact: true))
            .help("支持 .pem、.cer、.crt、.der 证书文件")
        } header: {
            Text("已导入的 CA 证书")
        }
    }

    private var hostsSection: some View {
        let trimmedHost = newAllowedHost.trimmingCharacters(in: .whitespaces)
        return Section {
            if appState.networkPrefs.customCAAllowedHosts.isEmpty {
                HStack(spacing: 8) {
                    Image(systemName: "globe").foregroundStyle(.tertiary)
                    Text("白名单为空").foregroundStyle(.secondary)
                }
            }
            ForEach(appState.networkPrefs.customCAAllowedHosts, id: \.self) { host in
                HStack(spacing: 12) {
                    RowGlyph(systemImage: "globe")
                    Text(host)
                        .font(.system(size: 13, design: .monospaced))
                        .lineLimit(1)
                        .truncationMode(.middle)
                    Spacer(minLength: 8)
                    PaneIconButton(title: "移除主机 \(host)", systemImage: "minus.circle", role: .destructive) {
                        appState.networkPrefs.customCAAllowedHosts.removeAll { $0 == host }
                        appState.applyNetworkConfig()
                    }
                }
            }
            HStack {
                TextField("添加主机", text: $newAllowedHost, prompt: Text("例如 dav.home.local 或 *.lan"))
                    .onSubmit { addAllowedHost() }
                Button {
                    addAllowedHost()
                } label: {
                    Label("添加", systemImage: "plus")
                }
                .buttonStyle(.dsSecondary(compact: true))
                .disabled(trimmedHost.isEmpty)
            }
        } header: {
            Text("主机白名单")
        }
    }

    private func addAllowedHost() {
        let cleaned = newAllowedHost.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        guard !cleaned.isEmpty, !appState.networkPrefs.customCAAllowedHosts.contains(cleaned) else { return }
        appState.networkPrefs.customCAAllowedHosts.append(cleaned)
        appState.applyNetworkConfig()
        newAllowedHost = ""
    }

    // MARK: Logic (unchanged)

    private func runStrictProxyTest() async {
        isTestingProxy = true
        defer { isTestingProxy = false }
        proxyTestResult = await ProxyTester.testProxy(
            host: appState.networkPrefs.proxyHost,
            port: appState.networkPrefs.proxyPort,
            testURLString: appState.networkPrefs.proxyTestURL
        )
    }

    private func importCACertificate() {
        let panel = NSOpenPanel()
        panel.message = "选择自定义 CA 证书文件"
        panel.allowedContentTypes = [
            UTType(filenameExtension: "pem") ?? .data,
            UTType(filenameExtension: "cer") ?? .data,
            UTType(filenameExtension: "crt") ?? .data,
            UTType(filenameExtension: "der") ?? .data
        ]
        panel.allowsMultipleSelection = false
        guard panel.runModal() == .OK, let srcURL = panel.url else { return }

        do {
            let data = try Data(contentsOf: srcURL)
            let parsed = CustomCertificateLoader.parseCertificates(from: data)
            guard !parsed.isEmpty else {
                appState.showToast("文件不是有效的 X.509 PEM/DER 证书", kind: .error)
                return
            }
            try appState.storage.ensureDirectoriesExist()
            let fileName = srcURL.lastPathComponent
            let dst = appState.storage.certificatesDirectory.appendingPathComponent(fileName)
            try data.write(to: dst, options: .atomic)
            if !appState.networkPrefs.customCACertificateFileNames.contains(fileName) {
                appState.networkPrefs.customCACertificateFileNames.append(fileName)
            }
            appState.applyNetworkConfig()
            appState.showToast("已导入证书 \(fileName)（含 \(parsed.count) 张证书）", kind: .success)
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }
}

// MARK: - Pane 10: Diagnostics & About

public struct DiagnosticsAboutSettingsPane: View {
    @Bindable var appState: AppState

    @State private var logs: [LogEntry] = []
    @State private var minLevel: LogLevel = .debug
    @State private var logSearchQuery: String = ""

    @State private var isCalculatingMD5: Bool = false
    @State private var md5Done: Int = 0
    @State private var md5Total: Int = 0
    @State private var md5Result: BatchMD5Result? = nil

    private var eInk: Bool { appState.appearance.eInkMode }
    @DSAmbient private var ambient

    public var body: some View {
        SettingsForm {
            logFilterSection
            logViewerSection
            md5Section
            aboutSection
        }
        .task { await refreshLogs() }
        .onChange(of: minLevel) { _, _ in Task { await refreshLogs() } }
        .onChange(of: logSearchQuery) { _, _ in Task { await refreshLogs() } }
    }

    // MARK: 日志

    private var logFilterSection: some View {
        Section {
            HStack(spacing: 8) {
                ForEach(LogLevel.allCases, id: \.self) { lvl in
                    SettingsChip(
                        title: lvl.displayName,
                        dotColor: dotColor(lvl),
                        isSelected: minLevel == lvl,
                        tint: lvl == .debug ? ambient.accent : dotColor(lvl)
                    ) {
                        minLevel = lvl
                    }
                    .help("显示\(lvl.displayName)及以上级别的日志")
                }
                Spacer(minLength: 0)
            }

            TextField("搜索", text: $logSearchQuery, prompt: Text("搜索日志内容或模块…"))
        } header: {
            HStack {
                Text("运行日志")
                Spacer(minLength: 0)
                Text("\(logs.count) 条")
                    .font(LPTheme.Typography.micro.monospacedDigit())
                    .foregroundStyle(.secondary)
            }
        }
    }

    private var logViewerSection: some View {
        Section {
            logContainer

            HStack(spacing: 8) {
                Button {
                    copyLogs()
                } label: {
                    Label("拷贝", systemImage: "doc.on.doc")
                }
                .buttonStyle(.dsSecondary(compact: true))
                .disabled(logs.isEmpty)
                .help("将当前显示的日志拷贝到剪贴板")

                Button {
                    Task { await exportLogs() }
                } label: {
                    Label("导出 .txt", systemImage: "square.and.arrow.up")
                }
                .buttonStyle(.dsSecondary(compact: true))
                .help("导出完整日志为文本文件")

                Spacer(minLength: 0)

                PaneIconButton(title: "刷新日志", systemImage: "arrow.clockwise") {
                    Task { await refreshLogs() }
                }

                Button(role: .destructive) {
                    Task {
                        await AppLogger.shared.clearLogs()
                        await refreshLogs()
                    }
                } label: {
                    Label("清空", systemImage: "trash")
                }
                .buttonStyle(.dsSecondary(compact: true, destructive: true))
                .disabled(logs.isEmpty)
                .help("清空所有运行日志")
            }
        }
    }

    private var logContainer: some View {
        Group {
            if logs.isEmpty {
                VStack(spacing: 8) {
                    Image(systemName: "text.alignleft")
                        .font(.system(size: 22, weight: .medium))
                        .foregroundStyle(.tertiary)
                    Text("暂无匹配的日志条目")
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity)
                .frame(height: 200)
            } else {
                ScrollView {
                    LazyVStack(alignment: .leading, spacing: 6) {
                        ForEach(logs.reversed()) { entry in
                            logRow(entry)
                        }
                    }
                    .padding(12)
                }
                .frame(height: 240)
            }
        }
        .background(
            RoundedRectangle(cornerRadius: SettingsMetrics.controlRadius, style: .continuous)
                .fill(ambient.surface(.inset))
        )
        .overlay(
            RoundedRectangle(cornerRadius: SettingsMetrics.controlRadius, style: .continuous)
                .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
        )
        .clipShape(RoundedRectangle(cornerRadius: SettingsMetrics.controlRadius, style: .continuous))
    }

    private func logRow(_ entry: LogEntry) -> some View {
        let time = entry.timestamp.formatted(.dateTime.hour().minute().second())
        return HStack(alignment: .firstTextBaseline, spacing: 8) {
            Circle()
                .fill(dotColor(entry.level))
                .frame(width: 7, height: 7)
                .alignmentGuide(.firstTextBaseline) { d in d[.bottom] + 1 }
            Text(time)
                .font(.system(size: 11, design: .monospaced))
                .foregroundStyle(.secondary)
            Text(entry.category)
                .font(.system(size: 11, weight: .medium, design: .monospaced))
                .foregroundStyle(.secondary)
                .padding(.horizontal, 5)
                .background(
                    RoundedRectangle(cornerRadius: 4, style: .continuous)
                        .fill(Color.primary.opacity(0.07))
                )
            Text(entry.message)
                .font(.system(size: 12, design: .monospaced))
                .foregroundStyle(entry.level == .debug ? Color.secondary : Color.primary)
                .textSelection(.enabled)
                .frame(maxWidth: .infinity, alignment: .leading)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(entry.level.displayName)，\(time)，\(entry.category)，\(entry.message)")
    }

    private func dotColor(_ level: LogLevel) -> Color {
        if eInk {
            switch level {
            case .debug: return Color.primary.opacity(0.3)
            case .info: return Color.primary.opacity(0.55)
            case .warning: return Color.primary.opacity(0.8)
            case .error: return Color.primary
            }
        }
        switch level {
        case .debug: return .secondary
        case .info: return Theme.info
        case .warning: return Theme.warning
        case .error: return Theme.danger
        }
    }

    // MARK: MD5

    private var md5Section: some View {
        Section {
            HStack(spacing: 8) {
                Button {
                    Task { await runBatchMD5(recalculateAll: false) }
                } label: {
                    Label("补全缺失 MD5", systemImage: "number.square")
                }
                .buttonStyle(.dsSecondary(compact: true))
                .disabled(isCalculatingMD5)

                Button {
                    Task { await runBatchMD5(recalculateAll: true) }
                } label: {
                    Label("全部重算", systemImage: "arrow.triangle.2.circlepath")
                }
                .buttonStyle(.dsSecondary(compact: true))
                .disabled(isCalculatingMD5)

                Spacer(minLength: 0)
            }

            if isCalculatingMD5 {
                VStack(alignment: .leading, spacing: 6) {
                    ProgressView(value: Double(md5Done), total: Double(max(1, md5Total)))
                    Text("已处理 \(md5Done) / \(md5Total) 本")
                        .font(.system(size: 11, design: .rounded).monospacedDigit())
                        .foregroundStyle(.secondary)
                }
            } else if let res = md5Result {
                SettingsResultCard(state: .success(
                    "完成：更新 \(res.updatedCount) 本，已有跳过 \(res.skippedAlreadyHasMD5) 本，缺失文件 \(res.missingFileCount) 本，失败 \(res.failedCount) 本。"
                ))
            }
        } header: {
            Text("批量 MD5 校验")
        }
    }

    // MARK: 关于

    private var aboutSection: some View {
        let info = Bundle.main.infoDictionary
        let version = info?["CFBundleShortVersionString"] as? String ?? "1.0.0"
        let build = info?["CFBundleVersion"] as? String ?? "1"
        let year = Calendar.current.component(.year, from: Date())
        let copyright = info?["NSHumanReadableCopyright"] as? String ?? "© \(year) LaPlace Reader"

        return Section {
            VStack(spacing: 8) {
                Image(nsImage: NSApp.applicationIconImage)
                    .resizable()
                    .interpolation(.high)
                    .frame(width: 76, height: 76)
                    .dsShadow(Theme.Shadow.raised)
                    .accessibilityHidden(true)
                    .padding(.top, 8)

                Text("LaPlace Reader")
                    .font(Theme.Typography.title)
                    .tracking(-0.3)

                SettingsStatusPill(text: "版本 \(version)（\(build)）", kind: .info)
                    .padding(.top, 2)

                Text(copyright)
                    .font(.system(size: 11))
                    .foregroundStyle(.tertiary)
                    .padding(.top, 4)
                    .padding(.bottom, 4)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 14)
            .accessibilityElement(children: .combine)
            .listRowBackground(
                RoundedRectangle(cornerRadius: SettingsMetrics.cardRadius, style: .continuous)
                    .fill(
                        ambient.eInk
                            ? AnyShapeStyle(Color.clear)
                            : AnyShapeStyle(LinearGradient(
                                colors: [ambient.accent.opacity(0.14), ambient.accent.opacity(0.04)],
                                startPoint: .top, endPoint: .bottom
                            ))
                    )
                    .overlay {
                        if ambient.eInk {
                            RoundedRectangle(cornerRadius: SettingsMetrics.cardRadius, style: .continuous)
                                .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
                        }
                    }
            )
        } header: {
            Text("关于")
        }
    }

    // MARK: Logic (unchanged)

    private func copyLogs() {
        let text = logs.reversed().map(\.formattedLine).joined(separator: "\n")
        NSPasteboard.general.clearContents()
        NSPasteboard.general.setString(text, forType: .string)
        appState.showToast("已拷贝 \(logs.count) 条日志", kind: .success)
    }

    private func refreshLogs() async {
        logs = await AppLogger.shared.recentEntries(minimumLevel: minLevel, query: logSearchQuery)
    }

    private func exportLogs() async {
        let text = await AppLogger.shared.exportLogsText()
        let panel = NSSavePanel()
        panel.nameFieldStringValue = "LaPlace_Logs_\(UIFormatters.yyyyMMdd(Date())).txt"
        panel.allowedContentTypes = [.plainText]
        if panel.runModal() == .OK, let dest = panel.url {
            try? text.write(to: dest, atomically: true, encoding: .utf8)
            appState.showToast("已导出日志文件", kind: .success)
        }
    }

    private func runBatchMD5(recalculateAll: Bool) async {
        isCalculatingMD5 = true
        md5Done = 0
        md5Total = appState.books.count
        defer { isCalculatingMD5 = false }
        do {
            md5Result = try await appState.bookImportService.recalculateMissingMD5s(recalculateAll: recalculateAll) { done, total in
                Task { @MainActor in
                    self.md5Done = done
                    self.md5Total = total
                }
            }
            await appState.refreshBooks()
        } catch {
            appState.showToast(error.localizedDescription, kind: .error)
        }
    }
}
