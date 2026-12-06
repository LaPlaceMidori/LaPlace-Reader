import LaPlaceCore
import LaPlaceUI
import SwiftUI

// MARK: - Pane 1: Appearance

public struct AppearanceSettingsPane: View {
    @Bindable var appState: AppState
    @LPAmbient private var ambient

    private var themeMode: Binding<AppThemeMode> {
        Binding(get: { appState.appearance.themeMode }, set: { appState.appearance.themeMode = $0 })
    }

    private func modeCard(_ title: String, _ mode: AppThemeMode, _ style: LPSettingsMiniWindowPreview.Style) -> some View {
        SettingsChoiceCard(title: title, isSelected: themeMode.wrappedValue == mode) {
            themeMode.wrappedValue = mode
        } preview: {
            LPSettingsMiniWindowPreview(style: style, accent: ambient.accent)
        }
    }

    public var body: some View {
        SettingsForm {
            Section {
                HStack(spacing: Theme.Space.m) {
                    modeCard("跟随系统", .system, .system)
                    modeCard("浅色", .light, .light)
                    modeCard("深色", .dark, .dark)
                }
                .padding(.vertical, 4)

                LPSettingsAccentPicker(
                    selectedHex: Binding(
                        get: { appState.appearance.accentColorHex },
                        set: { appState.appearance.accentColorHex = $0 }
                    )
                )
            } header: {
                Text("外观与强调色")
            }

            Section {
                HStack(spacing: Theme.Space.m) {
                    specialModeCard(
                        title: "OLED 纯黑",
                        style: .oled,
                        isOn: Binding(get: { appState.appearance.oledTrueDark }, set: { appState.appearance.oledTrueDark = $0 })
                    )
                    specialModeCard(
                        title: "墨水屏模式",
                        style: .eInk,
                        isOn: Binding(get: { appState.appearance.eInkMode }, set: { appState.appearance.eInkMode = $0 })
                    )
                }
                .padding(.vertical, 4)
            } header: {
                Text("显示模式")
            }

            Section {
                SettingsSliderRow(
                    title: "封面宽度",
                    value: Binding(get: { appState.appearance.bookCoverWidth }, set: { appState.appearance.bookCoverWidth = $0 }),
                    range: 100...240, step: 10,
                    format: { "\(Int($0)) pt" }
                )

                HStack {
                    Text("文件夹样式")
                    Spacer()
                    SettingsSegmented(
                        selection: Binding(
                            get: { appState.appearance.bookshelfFolderStyle },
                            set: { appState.appearance.bookshelfFolderStyle = $0 }
                        ),
                        options: [
                            .init(.grid2x2, "2×2 网格"),
                            .init(.stacked, "堆叠扇形")
                        ],
                        fill: false
                    )
                }

                HStack {
                    Text("默认视图")
                    Spacer()
                    SettingsSegmented(
                        selection: Binding(
                            get: { appState.appearance.bookshelfViewMode },
                            set: { appState.appearance.bookshelfViewMode = $0 }
                        ),
                        options: [
                            .init(.grid, "网格", systemImage: "square.grid.2x2"),
                            .init(.list, "列表", systemImage: "list.bullet")
                        ],
                        fill: false
                    )
                }

                Toggle("默认封面上显示书名", isOn: Binding(
                    get: { appState.appearance.showBookTitleOnDefaultCover },
                    set: { appState.appearance.showBookTitleOnDefaultCover = $0 }
                ))
                Toggle("默认封面上显示作者", isOn: Binding(
                    get: { appState.appearance.showAuthorOnDefaultCover },
                    set: { appState.appearance.showAuthorOnDefaultCover = $0 }
                ))
            } header: {
                Text("书架显示")
            }

            Section {
                Toggle(isOn: Binding(get: { appState.appearance.showNotesTab }, set: { appState.appearance.showNotesTab = $0 })) {
                    SettingsLabel(title: "笔记", systemImage: "highlighter")
                }
                Toggle(isOn: Binding(get: { appState.appearance.showStatisticsTab }, set: { appState.appearance.showStatisticsTab = $0 })) {
                    SettingsLabel(title: "统计", systemImage: "chart.bar.xaxis")
                }
                Toggle(isOn: Binding(get: { appState.appearance.showAITab }, set: { appState.appearance.showAITab = $0 })) {
                    SettingsLabel(title: "AI 助手", systemImage: "sparkles")
                }
            } header: {
                Text("侧边栏栏目")
            }
        }
    }

    private func specialModeCard(
        title: String,
        style: LPSettingsMiniWindowPreview.Style, isOn: Binding<Bool>
    ) -> some View {
        let shape = RoundedRectangle(cornerRadius: SettingsMetrics.controlRadius, style: .continuous)
        return VStack(alignment: .leading, spacing: 10) {
            LPSettingsMiniWindowPreview(style: style, accent: ambient.accent)
                .frame(height: 64)
                .clipShape(RoundedRectangle(cornerRadius: SettingsMetrics.chipRadius, style: .continuous))
                .overlay(
                    RoundedRectangle(cornerRadius: SettingsMetrics.chipRadius, style: .continuous)
                        .strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
                )
            HStack(alignment: .firstTextBaseline) {
                Text(title).font(.system(size: 13, weight: .semibold))
                Spacer()
                Toggle(title, isOn: isOn)
                    .labelsHidden()
                    .toggleStyle(.switch)
                    .controlSize(.small)
                    .accessibilityLabel("启用\(title)")
            }
        }
        .padding(10)
        .frame(maxWidth: .infinity, alignment: .topLeading)
        .background(
            shape.fill(
                isOn.wrappedValue
                    ? ambient.accentSelectionFill
                    : Color.primary.opacity(0.035)
            )
        )
        .overlay(
            shape.strokeBorder(
                isOn.wrappedValue
                    ? (ambient.eInk ? Color.primary : ambient.accent.opacity(0.45))
                    : (ambient.eInk ? ambient.hairline : Color.clear),
                lineWidth: isOn.wrappedValue ? 1.25 : ambient.hairlineWidth
            )
        )
        .animation(ambient.animation(Theme.Motion.snappy), value: isOn.wrappedValue)
    }
}

// MARK: - Pane 2: Reading Defaults

public struct ReadingDefaultsSettingsPane: View {
    @Bindable var appState: AppState
    @State private var importedFontNames: [String] = []
    @DSAmbient private var ambient

    private var builtinFontFamilies: [String] {
        [
            "System",
            "PingFang SC",
            "Songti SC",
            "Kaiti SC",
            "Hiragino Mincho ProN",
            "Georgia",
            "Baskerville",
            "Palatino",
            "Charter"
        ] + importedFontNames
    }

    private func fontDisplayName(_ family: String) -> String {
        switch family {
        case "System": return "自动（衬线）"
        case "PingFang SC": return "苹方-简"
        case "Songti SC": return "宋体-简"
        case "Kaiti SC": return "楷体-简"
        case "Hiragino Mincho ProN": return "冬青明朝"
        default: return family
        }
    }

    private var style: BookStyle { appState.reading.bookStyle }

    private func bs<T>(_ sub: WritableKeyPath<BookStyle, T>) -> Binding<T> {
        Binding(
            get: { appState.reading.bookStyle[keyPath: sub] },
            set: { appState.reading.bookStyle[keyPath: sub] = $0 }
        )
    }

    private func ri<T>(_ sub: WritableKeyPath<ReadingInfoConfig, T>) -> Binding<T> {
        Binding(
            get: { appState.reading.readingInfo[keyPath: sub] },
            set: { appState.reading.readingInfo[keyPath: sub] = $0 }
        )
    }

    private var previewFont: Font {
        let size = min(max(style.fontSize, 12), 26)
        let weight: Font.Weight = {
            switch style.fontWeight {
            case ..<350: return .light
            case ..<450: return .regular
            case ..<550: return .medium
            case ..<650: return .semibold
            default: return .bold
            }
        }()
        if style.fontFamily == "System" {
            return .system(size: size, weight: weight, design: .serif)
        }
        return .custom(style.fontFamily, size: size).weight(weight)
    }

    private var previewAlignment: TextAlignment {
        switch style.textAlignment {
        case .center: return .center
        case .right: return .trailing
        default: return .leading
        }
    }

    private var previewFrameAlignment: Alignment {
        switch style.textAlignment {
        case .center: return .center
        case .right: return .trailing
        default: return .leading
        }
    }

    private var previewCard: some View {
        let indentPrefix = style.indent > 0 ? String(repeating: "\u{3000}", count: Int(style.indent.rounded())) : ""
        let sample = "\(indentPrefix)纸上得来终觉浅，绝知此事要躬行。\n\(indentPrefix)书卷多情似故人，晨昏忧乐每相亲。"
        let shape = RoundedRectangle(cornerRadius: SettingsMetrics.controlRadius, style: .continuous)
        return Text(sample)
            .font(previewFont)
            .lineSpacing(max(0, (style.lineHeight - 1) * min(max(style.fontSize, 12), 26) * 0.65))
            .tracking(style.letterSpacing)
            .multilineTextAlignment(previewAlignment)
            .frame(maxWidth: .infinity, alignment: previewFrameAlignment)
            .padding(Theme.Space.l)
            .background(shape.fill(ambient.surface(.inset)))
            .overlay(shape.strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
            .accessibilityLabel("排版预览")
    }

    private func slotRow(_ title: String, _ left: Binding<ReadingInfoSlot>, _ center: Binding<ReadingInfoSlot>, _ right: Binding<ReadingInfoSlot>) -> some View {
        HStack {
            Text(title)
            Spacer()
            HStack(spacing: Theme.Space.s) {
                slotPicker("左", left)
                slotPicker("中", center)
                slotPicker("右", right)
            }
        }
    }

    private func slotPicker(_ label: String, _ selection: Binding<ReadingInfoSlot>) -> some View {
        Picker(label, selection: selection) {
            ForEach(ReadingInfoSlot.allCases, id: \.self) { slot in
                Text(slotDisplayName(slot)).tag(slot)
            }
        }
        .labelsHidden()
        .frame(width: 96)
        .help("\(label)侧槽位")
        .accessibilityLabel("\(label)侧槽位")
    }

    public var body: some View {
        SettingsForm {
            Section {
                previewCard
                Picker("正文字体", selection: bs(\.fontFamily)) {
                    ForEach(Array(Set(builtinFontFamilies)).sorted { lhs, rhs in
                        if lhs == "System" { return true }
                        if rhs == "System" { return false }
                        return lhs < rhs
                    }, id: \.self) { font in
                        Text(fontDisplayName(font)).tag(font)
                    }
                }
                SettingsSliderRow(title: "字号", value: bs(\.fontSize), range: 12...36, step: 1, format: { String(format: "%.0f pt", $0) })
                Picker("字重", selection: bs(\.fontWeight)) {
                    Text("细体").tag(300)
                    Text("常规").tag(400)
                    Text("中等").tag(500)
                    Text("半粗").tag(600)
                    Text("粗体").tag(700)
                }
                SettingsSliderRow(title: "行高", value: bs(\.lineHeight), range: 1.1...2.4, step: 0.05, format: { String(format: "%.2f", $0) })
                SettingsSliderRow(title: "段落间距", value: bs(\.paragraphSpacing), range: 0...32, step: 2, format: { String(format: "%.0f pt", $0) })
                SettingsSliderRow(title: "字间距", value: bs(\.letterSpacing), range: -1.0...4.0, step: 0.2, format: { String(format: "%.1f pt", $0) })
                SettingsSliderRow(title: "首行缩进", value: bs(\.indent), range: 0...4, step: 0.5, format: { String(format: "%.1f em", $0) })
                Picker("文本对齐", selection: bs(\.textAlignment)) {
                    ForEach(TextAlignmentOption.allCases, id: \.self) { opt in
                        Text(opt.displayName).tag(opt)
                    }
                }
            } header: {
                Text("字体与排版")
            }

            Section {
                SettingsSliderRow(title: "左右边距", value: bs(\.marginHorizontal), range: 16...160, step: 4, format: { String(format: "%.0f pt", $0) })
                SettingsSliderRow(title: "上下边距", value: bs(\.marginVertical), range: 12...100, step: 4, format: { String(format: "%.0f pt", $0) })
                HStack {
                    Text("分栏模式")
                    Spacer()
                    SettingsSegmented(
                        selection: bs(\.columnMode),
                        options: [
                            .init(.auto, "自动"),
                            .init(.single, "单栏"),
                            .init(.double, "双栏")
                        ],
                        fill: false
                    )
                }
                HStack {
                    Text("书写方向")
                    Spacer()
                    SettingsSegmented(
                        selection: bs(\.writingMode),
                        options: [
                            .init(.auto, "自动"),
                            .init(.horizontal, "横排"),
                            .init(.verticalRL, "竖排")
                        ],
                        fill: false
                    )
                }
                HStack {
                    Text("翻页方式")
                    Spacer()
                    SettingsSegmented(
                        selection: bs(\.pageTurnStyle),
                        options: [
                            .init(.scroll, "连续滚动"),
                            .init(.slide, "平滑翻页"),
                            .init(.none, "无动画")
                        ],
                        fill: false
                    )
                }
            } header: {
                Text("版面与分栏")
            }

            Section {
                Picker("中文简繁转换", selection: bs(\.chineseConversion)) {
                    Text("关闭").tag(ChineseConversionMode.none)
                    Text("简体 → 繁體").tag(ChineseConversionMode.s2t)
                    Text("繁體 → 简体").tag(ChineseConversionMode.t2s)
                }
                Picker("代码高亮主题", selection: bs(\.codeHighlightTheme)) {
                    ForEach(CodeHighlightTheme.allCases, id: \.self) { theme in
                        Text(theme.displayName).tag(theme)
                    }
                }
                Toggle("保留书籍内嵌排版样式", isOn: bs(\.useBookStyles))
                Toggle("启用自定义排版规则", isOn: bs(\.customCSSEnabled))
                if appState.reading.bookStyle.customCSSEnabled {
                    let shape = RoundedRectangle(cornerRadius: SettingsMetrics.controlRadius, style: .continuous)
                    TextEditor(text: bs(\.customCSS))
                        .font(.system(size: 12, design: .monospaced))
                        .scrollContentBackground(.hidden)
                        .padding(8)
                        .frame(height: 110)
                        .background(shape.fill(ambient.surface(.inset)))
                        .overlay(shape.strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth))
                        .accessibilityLabel("自定义 CSS 排版规则")
                }
            } header: {
                Text("简繁转换、代码与样式")
            }

            Section {
                slotRow("页眉", ri(\.headerLeft), ri(\.headerCenter), ri(\.headerRight))
                slotRow("页脚", ri(\.footerLeft), ri(\.footerCenter), ri(\.footerRight))
            } header: {
                Text("页眉与页脚")
            }

            Section {
                Toggle("方向键与空格键翻页", isOn: Binding(
                    get: { appState.reading.keyboardTurnPage },
                    set: { appState.reading.keyboardTurnPage = $0 }
                ))
                Toggle("划选文本后自动高亮", isOn: Binding(
                    get: { appState.reading.autoMarkSelection },
                    set: { appState.reading.autoMarkSelection = $0 }
                ))
                HStack {
                    Text("保持屏幕常亮")
                    Spacer()
                    Stepper(
                        value: Binding(
                            get: { appState.reading.keepScreenAwakeMinutes },
                            set: { appState.reading.keepScreenAwakeMinutes = $0 }
                        ),
                        in: 0...120, step: 5
                    ) {
                        Text(appState.reading.keepScreenAwakeMinutes == 0
                             ? "关闭" : "\(appState.reading.keepScreenAwakeMinutes) 分钟")
                            .font(Theme.Typography.numeric(13, weight: .regular))
                    }
                }
            } header: {
                Text("交互")
            }

            Section("快捷键") {
                shortcutRow("打开设置", ["⌘", ","])
                shortcutRow("导入书籍", ["⌘", "O"])
                shortcutRow("全局搜索", ["⌘", "K"])
                shortcutRow("立即同步", ["⌘", "R"])
                shortcutRow("切换侧边栏", ["⌘", "\\"])
                shortcutRow("切换栏目", ["⌘", "1–6"])
                shortcutRow("返回书架", ["⌘", "["])
                shortcutRow("切换 AI 助手面板", ["⌘", "L"])
                shortcutRow("放大 / 缩小 / 重置字号", ["⌘ +", "⌘ −", "⌘ 0"])
                shortcutRow("书内搜索", ["⌘", "F"])
                shortcutRow("添加书签", ["⌘", "B"])
                shortcutRow("显示或隐藏工具栏", ["点击书页中央", "⌘ ."])
                shortcutRow("翻页", ["点击左右边缘", "←", "→", "空格"])
                shortcutRow("关闭选区或工具栏", ["Esc"])
            }
        }
        .onAppear {
            importedFontNames = appState.storage.listImportedFonts().map {
                $0.deletingPathExtension().lastPathComponent
            }
        }
    }

    private func slotDisplayName(_ slot: ReadingInfoSlot) -> String {
        switch slot {
        case .none: return "无"
        case .chapterTitle: return "章节名"
        case .chapterProgress: return "本章进度"
        case .bookProgress: return "全书进度"
        case .bookTitle: return "书名"
        case .time: return "时钟"
        case .battery: return "电量"
        }
    }

    private func shortcutRow(_ title: String, _ keys: [String]) -> some View {
        HStack {
            Text(title)
            Spacer()
            HStack(spacing: 4) {
                ForEach(keys, id: \.self) { key in
                    KeyCap(key)
                }
            }
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(title)，快捷键 \(keys.joined(separator: " "))")
    }
}
