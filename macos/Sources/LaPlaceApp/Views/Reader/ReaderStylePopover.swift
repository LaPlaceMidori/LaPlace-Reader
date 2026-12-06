import AppKit
import CoreText
import ImageIO
import LaPlaceCore
import LaPlaceUI
import SwiftUI
import UniformTypeIdentifiers

/// Reading style popover: live preview, theme, typography, page layout & advanced options.
/// Four icon sections (外观 / 排版 / 页面 / 高级) built from solid cards.
public struct ReaderStylePopover: View {
    public let readingPrefs: ReadingPreferences
    public let themes: [ReadTheme]
    public let storagePaths: AppStoragePaths
    public let onCreateTheme: (ReadTheme) -> Void
    public let onUpdateTheme: (ReadTheme) -> Void
    public let onDeleteTheme: (ReadTheme) -> Void

    private enum StyleTab: String, CaseIterable, Identifiable {
        case appearance
        case typography
        case page
        case advanced

        var id: String { rawValue }

        var title: String {
            switch self {
            case .appearance: return "外观"
            case .typography: return "排版"
            case .page: return "页面"
            case .advanced: return "高级"
            }
        }

        var icon: String {
            switch self {
            case .appearance: return "paintpalette"
            case .typography: return "textformat.size"
            case .page: return "book.pages"
            case .advanced: return "slider.horizontal.3"
            }
        }

        var help: String {
            switch self {
            case .appearance: return "字体、字号与阅读主题"
            case .typography: return "行距、间距与对齐"
            case .page: return "翻页、分栏、页边距与背景"
            case .advanced: return "代码高亮、自定义样式、页眉页脚"
            }
        }
    }

    @DSAmbient private var ambient

    @State private var selectedTab: StyleTab = .appearance
    @State private var importedFontNames: [String] = []
    @State private var customBackgroundFiles: [URL] = []
    @State private var confirmingReset: Bool = false

    // Theme editor inline state
    @State private var isEditingTheme: Bool = false
    @State private var editingThemeId: Int64?
    @State private var draftThemeName: String = "自定义主题"
    @State private var draftBgColor: Color = Color(laPlaceHex: ReadTheme.paperLight.backgroundColorHex)
    @State private var draftTextColor: Color = Color(laPlaceHex: ReadTheme.paperLight.textColorHex)
    @State private var draftAccentColor: Color = Color(laPlaceHex: ReadTheme.paperLight.accentColorHex)
    @State private var draftIsDark: Bool = false

    @Namespace private var tabNamespace

    public static let builtinBackgrounds: [(id: String, name: String)] = [
        ("", "无背景图"),
        ("builtin:warm_paper", "暖色纸纹"),
        ("builtin:linen_weave", "亚麻肌理"),
        ("builtin:parchment", "复古羊皮纸"),
        ("builtin:sage_mist", "青岚护眼"),
        ("builtin:night_grain", "静夜细纹"),
    ]

    private static let curatedSystemFonts: [String] = [
        "System",
        "New York",
        "Georgia",
        "Baskerville",
        "Palatino",
        "Charter",
        "Iowan Old Style",
        "PingFang SC",
        "Songti SC",
        "Kaiti SC",
        "Hiragino Mincho ProN",
        "Helvetica Neue",
        "Menlo",
    ]

    public init(
        readingPrefs: ReadingPreferences,
        themes: [ReadTheme],
        storagePaths: AppStoragePaths = .shared,
        onCreateTheme: @escaping (ReadTheme) -> Void,
        onUpdateTheme: @escaping (ReadTheme) -> Void,
        onDeleteTheme: @escaping (ReadTheme) -> Void
    ) {
        self.readingPrefs = readingPrefs
        self.themes = themes
        self.storagePaths = storagePaths
        self.onCreateTheme = onCreateTheme
        self.onUpdateTheme = onUpdateTheme
        self.onDeleteTheme = onDeleteTheme
    }

    private var styleBinding: Binding<BookStyle> {
        Binding(
            get: { readingPrefs.bookStyle },
            set: { readingPrefs.bookStyle = $0 }
        )
    }

    private var eInk: Bool { ambient.eInk }
    private var still: Bool { ambient.still }

    private func motion(_ animation: Animation) -> Animation? {
        ambient.animation(animation)
    }

    private var displayThemes: [ReadTheme] {
        themes.isEmpty ? ReadTheme.defaultThemes : themes
    }

    private var activeTheme: ReadTheme {
        if eInk {
            return ReadTheme(
                id: readingPrefs.activeThemeId,
                name: "墨水屏",
                backgroundColorHex: "FFFFFF",
                textColorHex: "111111",
                accentColorHex: "111111",
                isDark: false
            )
        }
        let base = displayThemes.first(where: { $0.id == readingPrefs.activeThemeId })
            ?? displayThemes.first
            ?? ReadTheme.paperLight
        if ambient.oled {
            if base.isDark {
                var copy = base
                copy.backgroundColorHex = "000000"
                return copy
            }
            return ReadTheme.oledBlack
        }
        return base
    }

    // MARK: - Body

    public var body: some View {
        VStack(spacing: 0) {
            sectionSwitcher
                .padding(.horizontal, Theme.Space.l)
                .padding(.top, Theme.Space.m)
                .padding(.bottom, Theme.Space.s)

            ScrollView {
                VStack(alignment: .leading, spacing: Theme.Space.m) {
                    switch selectedTab {
                    case .appearance: appearanceSection
                    case .typography: typographySection
                    case .page: pageSection
                    case .advanced: advancedSection
                    }
                }
                .padding(.horizontal, Theme.Space.l)
                .padding(.top, Theme.Space.xs)
                .padding(.bottom, Theme.Space.l)
                .frame(maxWidth: .infinity, alignment: .leading)
                .transition(.opacity)
                .id(selectedTab)
            }
            .scrollIndicators(.hidden)
            .scrollEdgeEffectStyle(.soft, for: .top)
        }
        .frame(width: 380, height: 560)
        .animation(motion(.smooth(duration: 0.3)), value: selectedTab)
        .animation(motion(.smooth(duration: 0.28)), value: isEditingTheme)
        .onAppear {
            refreshExternalAssets()
        }
    }

    // MARK: - Section switcher

    private var sectionSwitcher: some View {
        HStack(spacing: 2) {
            ForEach(StyleTab.allCases) { tab in
                let isSelected = tab == selectedTab
                Button {
                    selectedTab = tab
                } label: {
                    HStack(spacing: 5) {
                        Image(systemName: tab.icon)
                            .environment(\.locale, Locale(identifier: "en_US"))
                            .font(.system(size: 12, weight: .medium))
                            .symbolRenderingMode(.hierarchical)
                        Text(tab.title)
                            .font(.system(size: 12, weight: .medium))
                    }
                    .foregroundStyle(isSelected ? ambient.accent : Color.primary.opacity(0.72))
                    .frame(maxWidth: .infinity, minHeight: 30)
                    .background {
                        if isSelected {
                            Capsule(style: .continuous)
                                .fill(eInk ? Color.primary.opacity(0.06) : ambient.accentSelectionFill)
                                .overlay {
                                    if eInk {
                                        Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: 1)
                                    }
                                }
                                .matchedGeometryEffect(id: "styleTabSelection", in: tabNamespace)
                        }
                    }
                    .contentShape(Capsule(style: .continuous))
                }
                .buttonStyle(.plain)
                .help(tab.help)
                .accessibilityLabel(tab.title)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
        .padding(3)
        .background(Capsule(style: .continuous).fill(Color.primary.opacity(eInk ? 0 : 0.06)))
        .overlay(
            Capsule(style: .continuous)
                .strokeBorder(Color.primary.opacity(eInk ? 0.6 : 0.05), lineWidth: eInk ? 1 : 0.5)
        )
    }

    // MARK: - Card scaffolding

    @ViewBuilder
    private func card<Content: View>(
        _ title: String,
        systemImage: String? = nil,
        @ViewBuilder content: () -> Content
    ) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            ReaderSectionLabel(title, systemImage: systemImage)
            content()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .readerCard(padding: Theme.Space.m, radius: Theme.Radius.control, eInk: eInk)
    }

    // MARK: - 1. Appearance

    private var appearanceSection: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            previewCard
            sizeCard
            themeCard
            if isEditingTheme {
                themeEditorCard
                    .transition(.opacity.combined(with: .scale(scale: 0.98, anchor: .top)))
            }
            fontCard
        }
    }

    // Live preview

    private var previewCard: some View {
        let style = readingPrefs.bookStyle
        let theme = activeTheme
        let bg = Color(laPlaceHex: theme.backgroundColorHex)
        let fg = Color(laPlaceHex: theme.textColorHex)
        let previewSize = min(max(style.fontSize * 0.95, 14), 30)
        let lineGap = max(0, (style.lineHeight - 1.0) * previewSize)

        return VStack(alignment: .leading, spacing: Theme.Space.s) {
            Text("山有木兮木有枝，心悦君兮君不知。")
                .font(previewFont(size: previewSize))
                .tracking(style.letterSpacing)
                .lineSpacing(lineGap)
                .foregroundStyle(fg)
                .multilineTextAlignment(previewAlignment(style.textAlignment))
                .frame(maxWidth: .infinity, alignment: previewFrameAlignment(style.textAlignment))
                .fixedSize(horizontal: false, vertical: true)

            Text("\(fontDisplayName(style.fontFamily)) · \(Int(style.fontSize)) 磅 · \(weightName(style.fontWeight))")
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(fg.opacity(0.55))
                .lineLimit(1)
        }
        .padding(Theme.Space.l)
        .frame(maxWidth: .infinity, minHeight: 120, alignment: .leading)
        .background(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous).fill(bg)
        )
        .overlay(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .strokeBorder(Color.primary.opacity(eInk ? 0.6 : 0.10), lineWidth: eInk ? 1 : 0.5)
        )
        .animation(motion(.smooth(duration: 0.25)), value: style.fontSize)
        .animation(motion(.smooth(duration: 0.25)), value: style.lineHeight)
        .animation(motion(.smooth(duration: 0.25)), value: style.fontWeight)
        .animation(motion(.smooth(duration: 0.25)), value: theme.id)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("样式预览")
    }

    // Big A A size control

    private var sizeCard: some View {
        card("字号", systemImage: "textformat.size") {
            VStack(spacing: Theme.Space.s) {
                HStack(alignment: .firstTextBaseline, spacing: 4) {
                    Spacer(minLength: 0)
                    Text("\(Int(readingPrefs.bookStyle.fontSize))")
                        .font(.system(size: 28, weight: .semibold, design: .rounded).monospacedDigit())
                        .contentTransition(.numericText())
                    Text("磅")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(.secondary)
                    Spacer(minLength: 0)
                }
                .animation(motion(.smooth(duration: 0.2)), value: Int(readingPrefs.bookStyle.fontSize))

                HStack(spacing: Theme.Space.s) {
                    Button {
                        stepFontSize(-1)
                    } label: {
                        Text("A")
                            .font(.system(size: 14, weight: .semibold, design: .serif))
                            .frame(width: 32, height: 32)
                            .background(Circle().fill(Color.primary.opacity(eInk ? 0 : 0.06)))
                            .overlay(Circle().strokeBorder(Color.primary.opacity(eInk ? 0.85 : 0), lineWidth: 1))
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .disabled(readingPrefs.bookStyle.fontSize <= 12)
                    .help("减小字号")
                    .accessibilityLabel("减小字号")

                    DSSlider(value: styleBinding.fontSize, in: 12...36, step: 1)
                        .accessibilityLabel("字号")
                        .accessibilityValue("\(Int(readingPrefs.bookStyle.fontSize)) 磅")

                    Button {
                        stepFontSize(1)
                    } label: {
                        Text("A")
                            .font(.system(size: 24, weight: .semibold, design: .serif))
                            .frame(width: 32, height: 32)
                            .background(Circle().fill(Color.primary.opacity(eInk ? 0 : 0.06)))
                            .overlay(Circle().strokeBorder(Color.primary.opacity(eInk ? 0.85 : 0), lineWidth: 1))
                            .contentShape(Circle())
                    }
                    .buttonStyle(.plain)
                    .disabled(readingPrefs.bookStyle.fontSize >= 36)
                    .help("增大字号")
                    .accessibilityLabel("增大字号")
                }
            }
        }
    }

    private func stepFontSize(_ delta: Double) {
        let next = min(max(readingPrefs.bookStyle.fontSize + delta, 12), 36)
        readingPrefs.bookStyle.fontSize = next
    }

    // Theme swatches

    private var themeCard: some View {
        card("阅读主题", systemImage: "circle.lefthalf.filled") {
            LazyVGrid(
                columns: [GridItem(.adaptive(minimum: 60, maximum: 72), spacing: Theme.Space.s, alignment: .top)],
                alignment: .leading,
                spacing: Theme.Space.m
            ) {
                ForEach(displayThemes) { theme in
                    themeSwatch(theme)
                }
                newThemeSwatch
            }
        }
    }

    private func themeSwatch(_ theme: ReadTheme) -> some View {
        let isSelected = activeTheme.id == theme.id
        let bg = Color(laPlaceHex: theme.backgroundColorHex)
        let fg = Color(laPlaceHex: theme.textColorHex)
        let accent = ambient.accent

        return Button {
            UserDefaults.standard.set(!theme.isDark, forKey: "laplace.reader.explicitLightThemeInDark")
            readingPrefs.activeThemeId = theme.id
        } label: {
            VStack(spacing: 6) {
                ZStack(alignment: .bottomTrailing) {
                    Circle()
                        .fill(bg)
                        .frame(width: 40, height: 40)
                        .overlay(
                            Text("文")
                                .font(.system(size: 17, weight: .semibold, design: .serif))
                                .foregroundStyle(fg)
                        )
                        .overlay(
                            Circle().strokeBorder(Color.primary.opacity(eInk ? 0.7 : 0.16), lineWidth: 0.5)
                        )
                        .padding(4)
                        .overlay {
                            if isSelected {
                                Circle().strokeBorder(eInk ? Color.primary : accent, lineWidth: 2)
                            }
                        }

                    if isSelected {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 15))
                            .symbolRenderingMode(.palette)
                            .foregroundStyle(.white, eInk ? Color.primary : accent)
                            .background(Circle().fill(Color(nsColor: .windowBackgroundColor)).padding(2))
                            .transition(.scale.combined(with: .opacity))
                    }
                }
                .frame(width: 48, height: 48)

                Text(theme.name)
                    .font(.system(size: 11, weight: isSelected ? .semibold : .regular))
                    .foregroundStyle(isSelected ? Color.primary : Color.secondary)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .animation(motion(.snappy(duration: 0.22)), value: isSelected)
        .contextMenu {
            Button("编辑主题") { startEditingTheme(theme) }
            if displayThemes.count > 1 {
                Button("删除主题", role: .destructive) {
                    onDeleteTheme(theme)
                }
            }
        }
        .help("\(theme.name)（右键可编辑或删除）")
        .accessibilityLabel("主题：\(theme.name)")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    private var newThemeSwatch: some View {
        Button {
            startNewTheme()
        } label: {
            VStack(spacing: 6) {
                ZStack {
                    Circle()
                        .strokeBorder(
                            Color.secondary.opacity(0.55),
                            style: StrokeStyle(lineWidth: 1, dash: [3, 3])
                        )
                        .frame(width: 40, height: 40)
                    Image(systemName: "plus")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(.secondary)
                }
                .frame(width: 48, height: 48)

                Text("新建")
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
                    .frame(maxWidth: .infinity)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .help("新建自定义主题")
        .accessibilityLabel("新建主题")
    }

    // Theme editor

    private var themeEditorCard: some View {
        card(editingThemeId == nil ? "新建主题" : "编辑主题", systemImage: "eyedropper") {
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                TextField("主题名称", text: $draftThemeName)
                    .textFieldStyle(.plain)
                    .font(.system(size: 13))
                    .padding(.horizontal, Theme.Space.m)
                    .frame(height: 32)
                    .background(
                        RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                            .fill(Color.primary.opacity(eInk ? 0 : 0.06))
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                            .strokeBorder(Color.primary.opacity(eInk ? 0.6 : 0), lineWidth: 1)
                    )

                HStack(spacing: Theme.Space.m) {
                    colorWell("背景色", selection: $draftBgColor)
                    colorWell("文字色", selection: $draftTextColor)
                    colorWell("强调色", selection: $draftAccentColor)
                }

                // Mini preview of the draft
                HStack(spacing: Theme.Space.s) {
                    Text("文")
                        .font(.system(size: 15, weight: .semibold, design: .serif))
                        .foregroundStyle(draftTextColor)
                    Text("预览文字 Aa")
                        .font(.system(size: 12))
                        .foregroundStyle(draftTextColor.opacity(0.8))
                    Spacer(minLength: 0)
                    Capsule().fill(draftAccentColor).frame(width: 24, height: 6)
                }
                .padding(.horizontal, Theme.Space.m)
                .frame(height: 36)
                .background(
                    RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous).fill(draftBgColor)
                )
                .overlay(
                    RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                        .strokeBorder(Color.primary.opacity(0.12), lineWidth: 0.5)
                )

                Toggle(isOn: $draftIsDark) {
                    Text("深色主题")
                        .font(.system(size: 13, weight: .semibold))
                }
                .toggleStyle(.switch)
                .controlSize(.small)

                HStack(spacing: Theme.Space.s) {
                    Spacer()
                    Button("取消") { isEditingTheme = false }
                        .buttonStyle(ReaderPillButtonStyle(eInk: eInk))
                    Button("保存") { saveDraftTheme() }
                        .buttonStyle(ReaderPillButtonStyle(isProminent: true, eInk: eInk))
                        .keyboardShortcut(.defaultAction)
                }
            }
        }
    }

    private func colorWell(_ title: String, selection: Binding<Color>) -> some View {
        VStack(spacing: 4) {
            ColorPicker(title, selection: selection, supportsOpacity: false)
                .labelsHidden()
                .frame(minHeight: 28)
            Text(title)
                .font(.system(size: 11))
                .foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
        .accessibilityElement(children: .combine)
        .accessibilityLabel(title)
    }

    private func saveDraftTheme() {
        let trimmed = draftThemeName.trimmingCharacters(in: .whitespacesAndNewlines)
        let theme = ReadTheme(
            id: editingThemeId ?? 0,
            name: trimmed.isEmpty ? "自定义主题" : draftThemeName,
            backgroundColorHex: draftBgColor.laPlaceHexString,
            textColorHex: draftTextColor.laPlaceHexString,
            accentColorHex: draftAccentColor.laPlaceHexString,
            isDark: draftIsDark
        )
        if editingThemeId == nil {
            onCreateTheme(theme)
        } else {
            onUpdateTheme(theme)
        }
        isEditingTheme = false
    }

    // Font family

    private var allFonts: [String] {
        Self.curatedSystemFonts + importedFontNames.filter { !Self.curatedSystemFonts.contains($0) }
    }

    private var fontCard: some View {
        card("字体", systemImage: "character") {
            HStack(spacing: Theme.Space.s) {
                Menu {
                    Picker("字体", selection: styleBinding.fontFamily) {
                        ForEach(allFonts, id: \.self) { fontName in
                            Text(fontDisplayName(fontName)).tag(fontName)
                        }
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } label: {
                    HStack(spacing: Theme.Space.s) {
                        Text(fontDisplayName(readingPrefs.bookStyle.fontFamily))
                            .font(previewFont(size: 15, family: readingPrefs.bookStyle.fontFamily, weight: 400))
                            .lineLimit(1)
                        Spacer(minLength: 0)
                        Image(systemName: "chevron.up.chevron.down")
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, Theme.Space.m)
                    .frame(maxWidth: .infinity, minHeight: 32, alignment: .leading)
                    .background(
                        RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                            .fill(Color.primary.opacity(eInk ? 0 : 0.06))
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                            .strokeBorder(Color.primary.opacity(eInk ? 0.6 : 0), lineWidth: 1)
                    )
                    .contentShape(Rectangle())
                }
                .menuStyle(.button)
                .buttonStyle(.plain)
                .menuIndicator(.hidden)
                .help("选择正文字体")
                .accessibilityLabel("正文字体")

                Button {
                    importFontFile()
                } label: {
                    Label("导入字体", systemImage: "plus")
                }
                .buttonStyle(ReaderPillButtonStyle(eInk: eInk))
                .help("从文件导入字体（TTF / OTF / TTC）")
            }
        }
    }

    // MARK: - 2. Typography

    private var typographySection: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            card("间距", systemImage: "arrow.up.and.down.text.horizontal") {
                VStack(alignment: .leading, spacing: Theme.Space.l) {
                    sliderRow(
                        title: "行距",
                        valueText: String(format: "%.2f 倍", readingPrefs.bookStyle.lineHeight),
                        value: styleBinding.lineHeight,
                        range: 1.1...2.6,
                        step: 0.05
                    )
                    sliderRow(
                        title: "段间距",
                        valueText: "\(Int(readingPrefs.bookStyle.paragraphSpacing)) 磅",
                        value: styleBinding.paragraphSpacing,
                        range: 0...36,
                        step: 2
                    )
                    sliderRow(
                        title: "字间距",
                        valueText: String(format: "%.1f 磅", readingPrefs.bookStyle.letterSpacing),
                        value: styleBinding.letterSpacing,
                        range: -1.0...5.0,
                        step: 0.2
                    )
                    sliderRow(
                        title: "首行缩进",
                        valueText: String(format: "%.1f 字", readingPrefs.bookStyle.indent),
                        value: styleBinding.indent,
                        range: 0...4.0,
                        step: 0.5
                    )
                }
            }

            segmentedCard("字重", caption: "较粗的字重在深色背景下更易辨认。", selection: styleBinding.fontWeight, options: [
                (300, "细体"), (400, "常规"), (500, "中等"), (600, "半粗"), (700, "粗体"),
            ])

            segmentedCard("对齐方式", selection: styleBinding.textAlignment, options: [
                (TextAlignmentOption.auto, "自动"),
                (.left, "左对齐"),
                (.justify, "两端对齐"),
                (.center, "居中"),
                (.right, "右对齐"),
            ])

            segmentedCard("排版方向", caption: "竖排适用于中文古籍与诗词。", selection: styleBinding.writingMode, options: [
                (WritingMode.auto, "自动"),
                (.horizontal, "横排"),
                (.verticalRL, "竖排"),
            ])

            segmentedCard("简繁转换", caption: "仅转换显示文字，不修改书籍文件。", selection: styleBinding.chineseConversion, options: [
                (ChineseConversionMode.none, "保持原文"),
                (.s2t, "简体 → 繁体"),
                (.t2s, "繁体 → 简体"),
            ])
        }
    }

    // MARK: - 3. Page

    private var pageSection: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            segmentedCard("翻页方式", selection: styleBinding.pageTurnStyle, options: [
                (PageTurnStyle.scroll, "上下滚动"),
                (.slide, "滑动翻页"),
                (PageTurnStyle.none, "无动画"),
            ])

            card("分栏", systemImage: "rectangle.split.2x1") {
                VStack(alignment: .leading, spacing: Theme.Space.m) {
                    RSPSegmented(
                        options: [(ColumnMode.auto, "自动"), (.single, "单栏"), (.double, "双栏")],
                        selection: styleBinding.columnMode,
                        eInk: eInk,
                        still: still
                    )
                    .accessibilityLabel("分栏模式")

                    if readingPrefs.bookStyle.columnMode == .auto {
                        sliderRow(
                            title: "双栏阈值",
                            valueText: "\(Int(readingPrefs.bookStyle.columnThreshold)) 像素",
                            value: styleBinding.columnThreshold,
                            range: 640...1400,
                            step: 20
                        )
                        .help("窗口宽度超过该阈值时自动切换为双栏")
                        .transition(.opacity)
                    }
                }
                .animation(motion(.smooth(duration: 0.25)), value: readingPrefs.bookStyle.columnMode)
            }

            card("页边距", systemImage: "square.dashed") {
                VStack(alignment: .leading, spacing: Theme.Space.l) {
                    sliderRow(
                        title: "左右页边距",
                        valueText: "\(Int(readingPrefs.bookStyle.marginHorizontal)) 磅",
                        value: styleBinding.marginHorizontal,
                        range: 16...160,
                        step: 4
                    )
                    sliderRow(
                        title: "上下页边距",
                        valueText: "\(Int(readingPrefs.bookStyle.marginVertical)) 磅",
                        value: styleBinding.marginVertical,
                        range: 12...100,
                        step: 4
                    )
                }
            }

            backgroundCard
        }
    }

    private var backgroundCard: some View {
        card("背景图片", systemImage: "photo") {
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                ScrollView(.horizontal) {
                    HStack(alignment: .top, spacing: Theme.Space.s) {
                        ForEach(Self.builtinBackgrounds, id: \.id) { item in
                            backgroundThumb(id: item.id, name: item.id.isEmpty ? "无" : item.name)
                        }
                        ForEach(customBackgroundFiles, id: \.path) { url in
                            backgroundThumb(id: url.path, name: url.deletingPathExtension().lastPathComponent, imageURL: url)
                        }
                    }
                    .padding(.vertical, 6)
                    .padding(.horizontal, 6)
                }
                .scrollIndicators(.hidden)
                .padding(.horizontal, -6)

                HStack {
                    Spacer()
                    Button {
                        importBackgroundImage()
                    } label: {
                        Label("导入图片", systemImage: "photo.badge.plus")
                    }
                    .buttonStyle(ReaderPillButtonStyle(eInk: eInk))
                    .help("从文件导入背景图片（PNG / JPEG / WebP / HEIC）")
                }

                if !readingPrefs.bookStyle.bgimgPath.isEmpty {
                    VStack(alignment: .leading, spacing: Theme.Space.m) {
                        RSPSegmented(
                            options: [(BackgroundImageFit.cover, "铺满"), (.stretch, "拉伸")],
                            selection: styleBinding.bgimgFit,
                            eInk: eInk,
                            still: still
                        )
                        .accessibilityLabel("填充方式")

                        sliderRow(
                            title: "模糊",
                            valueText: String(format: "%.0f 像素", readingPrefs.bookStyle.bgimgBlur),
                            value: styleBinding.bgimgBlur,
                            range: 0...24,
                            step: 1
                        )
                        sliderRow(
                            title: "透明度",
                            valueText: "\(Int(readingPrefs.bookStyle.bgimgOpacity * 100))%",
                            value: styleBinding.bgimgOpacity,
                            range: 0.05...1.0,
                            step: 0.05
                        )
                    }
                    .transition(.opacity)
                }
            }
            .animation(motion(.smooth(duration: 0.28)), value: readingPrefs.bookStyle.bgimgPath.isEmpty)
        }
    }

    private func backgroundThumb(id: String, name: String, imageURL: URL? = nil) -> some View {
        let isSelected = readingPrefs.bookStyle.bgimgPath == id
        return Button {
            readingPrefs.bookStyle.bgimgPath = id
        } label: {
            VStack(spacing: 6) {
                ZStack(alignment: .bottomTrailing) {
                    RSPBackgroundThumb(id: id, imageURL: imageURL)
                        .frame(width: 56, height: 72)
                        .clipShape(RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous))
                        .overlay(
                            RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                                .strokeBorder(Color.primary.opacity(eInk ? 0.7 : 0.14), lineWidth: 0.5)
                        )
                        .padding(3)
                        .overlay {
                            if isSelected {
                                RoundedRectangle(cornerRadius: Theme.Radius.chip + 3, style: .continuous)
                                    .strokeBorder(ambient.accent, lineWidth: 2)
                            }
                        }
                    if isSelected {
                        Image(systemName: "checkmark.circle.fill")
                            .font(.system(size: 15))
                            .symbolRenderingMode(.palette)
                            .foregroundStyle(.white, ambient.accent)
                            .background(Circle().fill(Color(nsColor: .windowBackgroundColor)).padding(2))
                            .offset(x: 3, y: 3)
                    }
                }
                Text(name)
                    .font(.system(size: 11, weight: isSelected ? .semibold : .regular))
                    .foregroundStyle(isSelected ? Color.primary : Color.secondary)
                    .lineLimit(1)
                    .frame(width: 64)
            }
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .animation(motion(.snappy(duration: 0.22)), value: isSelected)
        .help(name)
        .accessibilityLabel("背景：\(name)")
        .accessibilityAddTraits(isSelected ? .isSelected : [])
    }

    // MARK: - 4. Advanced

    private var advancedSection: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            card("代码与书籍样式", systemImage: "curlybraces") {
                VStack(alignment: .leading, spacing: Theme.Space.m) {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("代码高亮主题")
                            .font(.system(size: 13, weight: .semibold))
                        RSPMenuField(
                            title: "代码高亮主题",
                            options: CodeHighlightTheme.allCases.map { ($0, codeThemeDisplayName($0)) },
                            selection: styleBinding.codeHighlightTheme,
                            eInk: eInk
                        )
                    }

                    toggleRow(
                        "使用书籍自带样式",
                        caption: "关闭后将忽略书籍内置的字体与颜色。",
                        isOn: styleBinding.useBookStyles
                    )
                }
            }

            card("自定义 CSS", systemImage: "chevron.left.forwardslash.chevron.right") {
                VStack(alignment: .leading, spacing: Theme.Space.m) {
                    toggleRow(
                        "启用自定义 CSS 样式规则",
                        caption: nil,
                        isOn: styleBinding.customCSSEnabled
                    )

                    if readingPrefs.bookStyle.customCSSEnabled {
                        VStack(alignment: .leading, spacing: 6) {
                            TextEditor(text: styleBinding.customCSS)
                                .font(.system(size: 12, design: .monospaced))
                                .scrollContentBackground(.hidden)
                                .scrollIndicators(.hidden)
                                .padding(Theme.Space.s)
                                .frame(height: 112)
                                .background(
                                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                                        .fill(Color.primary.opacity(eInk ? 0 : 0.06))
                                )
                                .overlay(
                                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                                        .strokeBorder(Color.primary.opacity(eInk ? 0.6 : 0.08), lineWidth: eInk ? 1 : 0.5)
                                )
                                .accessibilityLabel("自定义 CSS")

                            Text("支持原生样式规则覆盖，如 `p { text-indent: 2em; }` 或 `h1 { letter-spacing: 1px; }`。")
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)
                                .fixedSize(horizontal: false, vertical: true)
                        }
                        .transition(.opacity)
                    }
                }
                .animation(motion(.smooth(duration: 0.25)), value: readingPrefs.bookStyle.customCSSEnabled)
            }

            card("页眉与页脚", systemImage: "rectangle.topthird.inset.filled") {
                Grid(alignment: .leading, horizontalSpacing: Theme.Space.s, verticalSpacing: Theme.Space.m) {
                    GridRow {
                        slotCaption("页眉 · 左侧")
                        slotCaption("页脚 · 左侧")
                    }
                    GridRow {
                        slotMenu("页眉左侧", Binding(
                            get: { readingPrefs.readingInfo.headerLeft },
                            set: { readingPrefs.readingInfo.headerLeft = $0 }
                        ))
                        slotMenu("页脚左侧", Binding(
                            get: { readingPrefs.readingInfo.footerLeft },
                            set: { readingPrefs.readingInfo.footerLeft = $0 }
                        ))
                    }
                    GridRow {
                        slotCaption("页眉 · 居中")
                        slotCaption("页脚 · 居中")
                    }
                    GridRow {
                        slotMenu("页眉居中", Binding(
                            get: { readingPrefs.readingInfo.headerCenter },
                            set: { readingPrefs.readingInfo.headerCenter = $0 }
                        ))
                        slotMenu("页脚居中", Binding(
                            get: { readingPrefs.readingInfo.footerCenter },
                            set: { readingPrefs.readingInfo.footerCenter = $0 }
                        ))
                    }
                    GridRow {
                        slotCaption("页眉 · 右侧")
                        slotCaption("页脚 · 右侧")
                    }
                    GridRow {
                        slotMenu("页眉右侧", Binding(
                            get: { readingPrefs.readingInfo.headerRight },
                            set: { readingPrefs.readingInfo.headerRight = $0 }
                        ))
                        slotMenu("页脚右侧", Binding(
                            get: { readingPrefs.readingInfo.footerRight },
                            set: { readingPrefs.readingInfo.footerRight = $0 }
                        ))
                    }
                }
            }

            HStack {
                Spacer()
                Button {
                    if confirmingReset {
                        readingPrefs.bookStyle = BookStyle()
                        confirmingReset = false
                    } else {
                        confirmingReset = true
                        Task { @MainActor in
                            try? await Task.sleep(nanoseconds: 3_000_000_000)
                            confirmingReset = false
                        }
                    }
                } label: {
                    Label(
                        confirmingReset ? "再次点击以确认恢复" : "恢复默认样式",
                        systemImage: "arrow.counterclockwise"
                    )
                }
                .buttonStyle(RSPDestructivePillStyle(isArmed: confirmingReset, eInk: eInk))
                .help("将所有阅读样式恢复为默认值")
                Spacer()
            }
            .padding(.top, Theme.Space.xs)
            .animation(motion(.smooth(duration: 0.2)), value: confirmingReset)
        }
    }

    private func slotCaption(_ text: String) -> some View {
        Text(text)
            .font(.system(size: 11, weight: .medium))
            .foregroundStyle(.secondary)
            .frame(maxWidth: .infinity, alignment: .leading)
    }

    private func slotMenu(_ label: String, _ selection: Binding<ReadingInfoSlot>) -> some View {
        RSPMenuField(
            title: label,
            options: [
                (ReadingInfoSlot.none, "不显示"),
                (.chapterTitle, "章节标题"),
                (.chapterProgress, "章节进度"),
                (.bookProgress, "全书进度"),
                (.bookTitle, "书名"),
                (.time, "当前时间"),
                (.battery, "电池电量"),
            ],
            selection: selection,
            eInk: eInk
        )
    }

    // MARK: - Reusable rows

    private func sliderRow(
        title: String,
        valueText: String,
        value: Binding<Double>,
        range: ClosedRange<Double>,
        step: Double
    ) -> some View {
        DSSliderRow(
            title: title,
            value: value,
            in: range,
            step: step,
            valueText: valueText,
            labelWidth: 80,
            valueWidth: 62
        )
        .animation(motion(.smooth(duration: 0.2)), value: valueText)
    }

    private func segmentedCard<T: Hashable>(
        _ title: String,
        caption: String? = nil,
        selection: Binding<T>,
        options: [(T, String)]
    ) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.s) {
            Text(title)
                .font(.system(size: 13, weight: .semibold))
            RSPSegmented(options: options, selection: selection, eInk: eInk, still: still)
                .accessibilityLabel(title)
            if let caption {
                Text(caption)
                    .font(.system(size: 11))
                    .foregroundStyle(.secondary)
                    .fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .readerCard(padding: Theme.Space.m, radius: Theme.Radius.control, eInk: eInk)
    }

    private func toggleRow(_ title: String, caption: String?, isOn: Binding<Bool>) -> some View {
        HStack(alignment: .center, spacing: Theme.Space.m) {
            VStack(alignment: .leading, spacing: 2) {
                Text(title)
                    .font(.system(size: 13, weight: .semibold))
                if let caption {
                    Text(caption)
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
            }
            Spacer(minLength: 0)
            Toggle(title, isOn: isOn)
                .labelsHidden()
                .toggleStyle(.switch)
                .controlSize(.small)
        }
    }

    // MARK: - Preview font helpers

    private func previewFont(size: CGFloat) -> Font {
        previewFont(size: size, family: readingPrefs.bookStyle.fontFamily, weight: readingPrefs.bookStyle.fontWeight)
    }

    private func previewFont(size: CGFloat, family: String, weight: Int) -> Font {
        let w = fontWeightValue(weight)
        switch family {
        case "System", "", "New York":
            return .system(size: size, weight: w, design: .serif)
        default:
            return Font.custom(family, size: size).weight(w)
        }
    }

    private func fontWeightValue(_ weight: Int) -> Font.Weight {
        switch weight {
        case ..<350: return .light
        case ..<450: return .regular
        case ..<550: return .medium
        case ..<650: return .semibold
        default: return .bold
        }
    }

    private func weightName(_ weight: Int) -> String {
        switch weight {
        case ..<350: return "细体"
        case ..<450: return "常规"
        case ..<550: return "中等"
        case ..<650: return "半粗"
        default: return "粗体"
        }
    }

    private func previewAlignment(_ option: TextAlignmentOption) -> TextAlignment {
        switch option {
        case .center: return .center
        case .right: return .trailing
        default: return .leading
        }
    }

    private func previewFrameAlignment(_ option: TextAlignmentOption) -> Alignment {
        switch option {
        case .center: return .center
        case .right: return .trailing
        default: return .leading
        }
    }

    // MARK: - Helpers

    private func fontDisplayName(_ fontName: String) -> String {
        switch fontName {
        case "System": return "自动（衬线）"
        case "PingFang SC": return "苹方"
        case "Songti SC": return "宋体"
        case "Kaiti SC": return "楷体"
        case "Hiragino Mincho ProN": return "冬青明朝"
        default: return fontName
        }
    }

    private func codeThemeDisplayName(_ theme: CodeHighlightTheme) -> String {
        switch theme {
        case .auto: return "跟随主题"
        case .githubLight: return "GitHub 浅色"
        case .githubDark: return "GitHub 深色"
        case .xcodeLight: return "Xcode 浅色"
        case .xcodeDark: return "Xcode 深色"
        case .oneLight: return "One 浅色"
        case .oneDark: return "One 深色"
        case .solarizedLight: return "Solarized 浅色"
        case .solarizedDark: return "Solarized 深色"
        case .dracula: return "Dracula"
        case .nord: return "Nord"
        case .monokai: return "Monokai"
        }
    }

    private func startNewTheme() {
        editingThemeId = nil
        draftThemeName = "我的主题"
        draftBgColor = Color(laPlaceHex: ReadTheme.paperLight.backgroundColorHex)
        draftTextColor = Color(laPlaceHex: ReadTheme.paperLight.textColorHex)
        draftAccentColor = ambient.accent
        draftIsDark = false
        isEditingTheme = true
    }

    private func startEditingTheme(_ theme: ReadTheme) {
        editingThemeId = theme.id
        draftThemeName = theme.name
        draftBgColor = Color(laPlaceHex: theme.backgroundColorHex)
        draftTextColor = Color(laPlaceHex: theme.textColorHex)
        draftAccentColor = Color(laPlaceHex: theme.accentColorHex)
        draftIsDark = theme.isDark
        isEditingTheme = true
    }

    private func refreshExternalAssets() {
        customBackgroundFiles = storagePaths.listCustomBackgrounds()
        let fontURLs = storagePaths.listImportedFonts()
        var names: [String] = []
        for url in fontURLs {
            CTFontManagerRegisterFontsForURL(url as CFURL, .process, nil)
            if let descriptors = CTFontManagerCreateFontDescriptorsFromURL(url as CFURL) as? [CTFontDescriptor],
               let first = descriptors.first,
               let family = CTFontDescriptorCopyAttribute(first, kCTFontFamilyNameAttribute) as? String
            {
                if !names.contains(family) {
                    names.append(family)
                }
            } else {
                let fallback = url.deletingPathExtension().lastPathComponent
                if !names.contains(fallback) {
                    names.append(fallback)
                }
            }
        }
        importedFontNames = names
    }

    private func importFontFile() {
        let panel = NSOpenPanel()
        panel.title = "导入字体文件"
        panel.allowedContentTypes = [.font]
        panel.allowsMultipleSelection = true
        if panel.runModal() == .OK {
            try? storagePaths.ensureDirectoriesExist()
            for url in panel.urls {
                let dest = storagePaths.fontsDirectory.appendingPathComponent(url.lastPathComponent)
                try? FileManager.default.removeItem(at: dest)
                try? FileManager.default.copyItem(at: url, to: dest)
                CTFontManagerRegisterFontsForURL(dest as CFURL, .process, nil)
            }
            refreshExternalAssets()
            if let first = importedFontNames.last {
                readingPrefs.bookStyle.fontFamily = first
            }
        }
    }

    private func importBackgroundImage() {
        let panel = NSOpenPanel()
        panel.title = "导入背景图片"
        panel.allowedContentTypes = [.png, .jpeg, .webP, .heic]
        panel.allowsMultipleSelection = false
        if panel.runModal() == .OK, let url = panel.url {
            try? storagePaths.ensureDirectoriesExist()
            let dest = storagePaths.backgroundsDirectory.appendingPathComponent(url.lastPathComponent)
            try? FileManager.default.removeItem(at: dest)
            try? FileManager.default.copyItem(at: url, to: dest)
            refreshExternalAssets()
            readingPrefs.bookStyle.bgimgPath = dest.path
        }
    }
}

// MARK: - Private building blocks

/// Capsule-less segmented control with a sliding selection plate (no divider lines).
private struct RSPSegmented<T: Hashable>: View {
    let options: [(T, String)]
    @Binding var selection: T
    let eInk: Bool
    let still: Bool

    @DSAmbient private var ambient
    @Namespace private var ns

    var body: some View {
        HStack(spacing: 2) {
            ForEach(Array(options.enumerated()), id: \.offset) { _, option in
                let isSelected = option.0 == selection
                Button {
                    withAnimation(still ? nil : .snappy(duration: 0.25)) {
                        selection = option.0
                    }
                } label: {
                    Text(option.1)
                        .font(.system(size: 12, weight: .medium))
                        .lineLimit(1)
                        .minimumScaleFactor(0.92)
                        .foregroundStyle(isSelected ? ambient.accent : Color.primary.opacity(0.78))
                        .frame(maxWidth: .infinity, minHeight: 28)
                        .padding(.horizontal, 2)
                        .background {
                            if isSelected {
                                RoundedRectangle(cornerRadius: Theme.Radius.chip - 1, style: .continuous)
                                    .fill(eInk ? Color.primary.opacity(0.06) : ambient.accentSelectionFill)
                                    .overlay {
                                        if eInk {
                                            RoundedRectangle(cornerRadius: Theme.Radius.chip - 1, style: .continuous)
                                                .strokeBorder(Color.primary, lineWidth: 1)
                                        }
                                    }
                                    .matchedGeometryEffect(id: "sel", in: ns)
                            }
                        }
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(isSelected ? .isSelected : [])
            }
        }
        .padding(2)
        .background(
            RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                .fill(Color.primary.opacity(eInk ? 0 : 0.06))
        )
        .overlay(
            RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                .strokeBorder(Color.primary.opacity(eInk ? 0.6 : 0), lineWidth: 1)
        )
    }
}

/// Menu-styled field: rounded plate with current value and up/down chevrons.
private struct RSPMenuField<T: Hashable>: View {
    let title: String
    let options: [(T, String)]
    @Binding var selection: T
    let eInk: Bool

    private var currentName: String {
        options.first(where: { $0.0 == selection })?.1 ?? ""
    }

    var body: some View {
        Menu {
            Picker(title, selection: $selection) {
                ForEach(Array(options.enumerated()), id: \.offset) { _, option in
                    Text(option.1).tag(option.0)
                }
            }
            .pickerStyle(.inline)
            .labelsHidden()
        } label: {
            HStack(spacing: 6) {
                Text(currentName)
                    .font(.system(size: 12, weight: .medium))
                    .lineLimit(1)
                Spacer(minLength: 0)
                Image(systemName: "chevron.up.chevron.down")
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.secondary)
            }
            .padding(.horizontal, Theme.Space.m)
            .frame(maxWidth: .infinity, minHeight: 28, alignment: .leading)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                    .fill(Color.primary.opacity(eInk ? 0 : 0.06))
            )
            .overlay(
                RoundedRectangle(cornerRadius: Theme.Radius.chip, style: .continuous)
                    .strokeBorder(Color.primary.opacity(eInk ? 0.6 : 0), lineWidth: 1)
            )
            .contentShape(Rectangle())
        }
        .menuStyle(.button)
        .buttonStyle(.plain)
        .menuIndicator(.hidden)
        .accessibilityLabel(title)
        .accessibilityValue(currentName)
    }
}

/// Quiet destructive pill (red text on a faint red plate).
private struct RSPDestructivePillStyle: ButtonStyle {
    var isArmed: Bool
    var eInk: Bool

    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.system(size: 12, weight: .medium))
            .foregroundStyle(isArmed && !eInk ? Color.white : (eInk ? Color.primary : Theme.danger))
            .padding(.horizontal, Theme.Space.m)
            .frame(minHeight: 28)
            .background(
                Capsule(style: .continuous).fill(
                    eInk ? Color.clear
                        : (isArmed ? Theme.danger.opacity(configuration.isPressed ? 0.8 : 1)
                            : Theme.danger.opacity(configuration.isPressed ? 0.20 : 0.12))
                )
            )
            .overlay {
                if eInk { Capsule(style: .continuous).strokeBorder(Color.primary, lineWidth: 1) }
            }
            .contentShape(Capsule(style: .continuous))
    }
}

/// Small preview thumbnail for a background-image choice.
private struct RSPBackgroundThumb: View {
    let id: String
    let imageURL: URL?

    @State private var image: NSImage?

    var body: some View {
        ZStack {
            switch id {
            case "":
                Rectangle().fill(Color.primary.opacity(0.05))
                Image(systemName: "nosign")
                    .font(.system(size: 16, weight: .medium))
                    .foregroundStyle(.secondary)
            case "builtin:warm_paper":
                LinearGradient(
                    colors: [Color(laPlaceHex: "#FBF6EC"), Color(laPlaceHex: "#F0E5D1")],
                    startPoint: .topLeading, endPoint: .bottomTrailing
                )
            case "builtin:linen_weave":
                Color(laPlaceHex: "#F4EEE3")
                Canvas { ctx, size in
                    var primaryPath = Path()
                    var secondaryPath = Path()
                    var y: CGFloat = 2.0
                    while y < size.height {
                        let alignedY = floor(y) + 0.5
                        primaryPath.move(to: CGPoint(x: 0, y: alignedY))
                        primaryPath.addLine(to: CGPoint(x: size.width, y: alignedY))

                        let midY = alignedY + 2.0
                        if midY < size.height {
                            secondaryPath.move(to: CGPoint(x: 0, y: midY))
                            secondaryPath.addLine(to: CGPoint(x: size.width, y: midY))
                        }
                        y += 4.0
                    }

                    var warpPath = Path()
                    var x: CGFloat = 3.5
                    while x < size.width {
                        let alignedX = floor(x) + 0.5
                        warpPath.move(to: CGPoint(x: alignedX, y: 0))
                        warpPath.addLine(to: CGPoint(x: alignedX, y: size.height))
                        x += 6.0
                    }

                    ctx.stroke(warpPath, with: .color(Color(laPlaceHex: "#7A5B3E").opacity(0.05)), lineWidth: 0.5)
                    ctx.stroke(secondaryPath, with: .color(Color(laPlaceHex: "#9C7C5B").opacity(0.08)), lineWidth: 0.5)
                    ctx.stroke(primaryPath, with: .color(Color(laPlaceHex: "#7A5B3E").opacity(0.22)), lineWidth: 0.9)
                }
            case "builtin:parchment":
                RadialGradient(
                    colors: [Color(laPlaceHex: "#F6ECD5"), Color(laPlaceHex: "#E3D1AE")],
                    center: .center, startRadius: 4, endRadius: 56
                )
            case "builtin:sage_mist":
                LinearGradient(
                    colors: [Color(laPlaceHex: "#EAF3EC"), Color(laPlaceHex: "#D6E8DC")],
                    startPoint: .top, endPoint: .bottom
                )
            case "builtin:night_grain":
                LinearGradient(
                    colors: [Color(laPlaceHex: "#1A1D24"), Color(laPlaceHex: "#101218")],
                    startPoint: .topLeading, endPoint: .bottomTrailing
                )
            default:
                if let image {
                    Image(nsImage: image)
                        .resizable()
                        .scaledToFill()
                } else {
                    Rectangle().fill(Color.primary.opacity(0.06))
                    Image(systemName: "photo")
                        .font(.system(size: 14))
                        .foregroundStyle(.secondary)
                }
            }
        }
        .task(id: imageURL) {
            guard let imageURL else { return }
            image = await Self.loadThumbnail(imageURL)
        }
    }

    private static func loadThumbnail(_ url: URL) async -> NSImage? {
        await Task.detached(priority: .utility) {
            guard let source = CGImageSourceCreateWithURL(url as CFURL, nil) else { return nil }
            let options: [CFString: Any] = [
                kCGImageSourceCreateThumbnailFromImageAlways: true,
                kCGImageSourceCreateThumbnailWithTransform: true,
                kCGImageSourceThumbnailMaxPixelSize: 192,
            ]
            guard let cg = CGImageSourceCreateThumbnailAtIndex(source, 0, options as CFDictionary) else { return nil }
            return NSImage(cgImage: cg, size: NSSize(width: cg.width, height: cg.height))
        }.value
    }
}
