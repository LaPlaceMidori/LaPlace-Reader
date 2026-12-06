import Foundation

public enum WritingMode: String, Codable, CaseIterable, Hashable, Sendable {
    case auto
    case horizontal
    case verticalRL

    public var displayName: String {
        switch self {
        case .auto: return "自动"
        case .horizontal: return "横排"
        case .verticalRL: return "竖排（从右至左）"
        }
    }
}

public enum PageTurnStyle: String, Codable, CaseIterable, Hashable, Sendable {
    case slide
    case none
    case scroll

    public var displayName: String {
        switch self {
        case .slide: return "滑动翻页"
        case .none: return "无动画翻页"
        case .scroll: return "上下滚动"
        }
    }
}

public enum ColumnMode: String, Codable, CaseIterable, Hashable, Sendable {
    case auto
    case single
    case double

    public var displayName: String {
        switch self {
        case .auto: return "自动"
        case .single: return "单栏"
        case .double: return "双栏"
        }
    }
}

public enum TextAlignmentOption: String, Codable, CaseIterable, Hashable, Sendable {
    case auto
    case left
    case justify
    case center
    case right

    public var displayName: String {
        switch self {
        case .auto: return "自动"
        case .left: return "左对齐"
        case .justify: return "两端对齐"
        case .center: return "居中对齐"
        case .right: return "右对齐"
        }
    }
}

public enum ChineseConversionMode: String, Codable, CaseIterable, Hashable, Sendable {
    case none
    case s2t
    case t2s

    public var displayName: String {
        switch self {
        case .none: return "不转换"
        case .s2t: return "简转繁"
        case .t2s: return "繁转简"
        }
    }
}

public enum BackgroundImageFit: String, Codable, CaseIterable, Hashable, Sendable {
    case cover
    case stretch

    public var displayName: String {
        switch self {
        case .cover: return "铺满"
        case .stretch: return "拉伸"
        }
    }
}

public enum CodeHighlightTheme: String, Codable, CaseIterable, Hashable, Sendable {
    case auto
    case githubLight
    case githubDark
    case xcodeLight
    case xcodeDark
    case oneLight
    case oneDark
    case solarizedLight
    case solarizedDark
    case dracula
    case nord
    case monokai

    public var displayName: String {
        switch self {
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
}

public enum ReadingInfoSlot: String, Codable, CaseIterable, Hashable, Sendable {
    case none
    case chapterTitle
    case chapterProgress
    case bookProgress
    case bookTitle
    case time
    case battery

    public var displayName: String {
        switch self {
        case .none: return "无"
        case .chapterTitle: return "章节标题"
        case .chapterProgress: return "章节进度"
        case .bookProgress: return "全书进度"
        case .bookTitle: return "书名"
        case .time: return "当前时间"
        case .battery: return "电池电量"
        }
    }
}

public enum BookshelfFolderStyle: String, Codable, CaseIterable, Hashable, Sendable {
    case stacked
    case grid2x2

    public var displayName: String {
        switch self {
        case .stacked: return "堆叠"
        case .grid2x2: return "四宫格"
        }
    }
}

public enum ExcerptShareTemplate: String, Codable, CaseIterable, Hashable, Sendable {
    case classic
    case minimalQuote
    case elegantVerticalHeader
    case fullVerticalCJK

    public var displayName: String {
        switch self {
        case .classic: return "经典卡片"
        case .minimalQuote: return "简约引号"
        case .elegantVerticalHeader: return "雅致竖标"
        case .fullVerticalCJK: return "全竖排"
        }
    }
}

public struct ReadTheme: Identifiable, Codable, Hashable, Sendable {
    public var id: Int64
    public var name: String
    public var backgroundColorHex: String
    public var textColorHex: String
    public var accentColorHex: String
    public var backgroundImagePath: String
    public var isDark: Bool

    public init(
        id: Int64 = 0,
        name: String,
        backgroundColorHex: String,
        textColorHex: String,
        accentColorHex: String = "0A84FF",
        backgroundImagePath: String = "",
        isDark: Bool = false
    ) {
        self.id = id
        self.name = name
        self.backgroundColorHex = Self.cleanHex(backgroundColorHex)
        self.textColorHex = Self.cleanHex(textColorHex)
        self.accentColorHex = Self.cleanHex(accentColorHex)
        self.backgroundImagePath = backgroundImagePath
        self.isDark = isDark
    }

    private static func cleanHex(_ hex: String) -> String {
        let trimmed = hex.trimmingCharacters(in: .whitespacesAndNewlines)
            .replacingOccurrences(of: "#", with: "")
        if trimmed.count == 8 {
            return String(trimmed.suffix(6)).uppercased()
        }
        return trimmed.uppercased()
    }

    public static let paperLight = ReadTheme(
        id: 1,
        name: "纸白",
        backgroundColorHex: "F8F5EE",
        textColorHex: "2B2926",
        accentColorHex: "5B5BD6",
        backgroundImagePath: "",
        isDark: false
    )

    public static let sepiaWarm = ReadTheme(
        id: 2,
        name: "暖黄",
        backgroundColorHex: "F2E8D0",
        textColorHex: "3F3322",
        accentColorHex: "9A5F24",
        backgroundImagePath: "",
        isDark: false
    )

    public static let mintEyeCare = ReadTheme(
        id: 3,
        name: "护眼绿",
        backgroundColorHex: "DFEBDD",
        textColorHex: "1F3326",
        accentColorHex: "2F7D4F",
        backgroundImagePath: "",
        isDark: false
    )

    public static let charcoalDark = ReadTheme(
        id: 4,
        name: "深灰",
        backgroundColorHex: "1B1C20",
        textColorHex: "D6D7DC",
        accentColorHex: "8E8EF5",
        backgroundImagePath: "",
        isDark: true
    )

    public static let oledBlack = ReadTheme(
        id: 5,
        name: "纯黑",
        backgroundColorHex: "000000",
        textColorHex: "CFD0D6",
        accentColorHex: "8E8EF5",
        backgroundImagePath: "",
        isDark: true
    )

    public static let defaultThemes: [ReadTheme] = [
        paperLight, sepiaWarm, mintEyeCare, charcoalDark, oledBlack
    ]
}

public struct BookStyle: Codable, Hashable, Sendable {
    public var fontSize: Double
    public var lineHeight: Double
    public var paragraphSpacing: Double
    public var letterSpacing: Double
    public var marginHorizontal: Double
    public var marginVertical: Double
    public var indent: Double
    public var fontFamily: String
    public var fontWeight: Int
    public var headingScale: Double
    public var textAlignment: TextAlignmentOption
    public var writingMode: WritingMode
    public var pageTurnStyle: PageTurnStyle
    public var columnMode: ColumnMode
    public var columnThreshold: Double
    public var chineseConversion: ChineseConversionMode
    public var codeHighlightTheme: CodeHighlightTheme
    public var customCSS: String
    public var customCSSEnabled: Bool
    public var useBookStyles: Bool
    public var bgimgPath: String
    public var bgimgFit: BackgroundImageFit
    public var bgimgBlur: Double
    public var bgimgOpacity: Double

    public init(
        fontSize: Double = 18.0,
        lineHeight: Double = 1.68,
        paragraphSpacing: Double = 8.0,
        letterSpacing: Double = 0.0,
        marginHorizontal: Double = 52.0,
        marginVertical: Double = 32.0,
        indent: Double = 2.0,
        fontFamily: String = "System",
        fontWeight: Int = 400,
        headingScale: Double = 1.35,
        textAlignment: TextAlignmentOption = .justify,
        writingMode: WritingMode = .auto,
        pageTurnStyle: PageTurnStyle = .scroll,
        columnMode: ColumnMode = .auto,
        columnThreshold: Double = 860.0,
        chineseConversion: ChineseConversionMode = .none,
        codeHighlightTheme: CodeHighlightTheme = .auto,
        customCSS: String = "",
        customCSSEnabled: Bool = false,
        useBookStyles: Bool = true,
        bgimgPath: String = "",
        bgimgFit: BackgroundImageFit = .cover,
        bgimgBlur: Double = 0.0,
        bgimgOpacity: Double = 1.0
    ) {
        self.fontSize = fontSize
        self.lineHeight = lineHeight
        self.paragraphSpacing = paragraphSpacing
        self.letterSpacing = letterSpacing
        self.marginHorizontal = marginHorizontal
        self.marginVertical = marginVertical
        self.indent = indent
        self.fontFamily = fontFamily
        self.fontWeight = fontWeight
        self.headingScale = headingScale
        self.textAlignment = textAlignment
        self.writingMode = writingMode
        self.pageTurnStyle = pageTurnStyle
        self.columnMode = columnMode
        self.columnThreshold = columnThreshold
        self.chineseConversion = chineseConversion
        self.codeHighlightTheme = codeHighlightTheme
        self.customCSS = customCSS
        self.customCSSEnabled = customCSSEnabled
        self.useBookStyles = useBookStyles
        self.bgimgPath = bgimgPath
        self.bgimgFit = bgimgFit
        self.bgimgBlur = bgimgBlur
        self.bgimgOpacity = bgimgOpacity
    }
}

public struct ReadingInfoConfig: Codable, Hashable, Sendable {
    public var headerLeft: ReadingInfoSlot
    public var headerCenter: ReadingInfoSlot
    public var headerRight: ReadingInfoSlot
    public var footerLeft: ReadingInfoSlot
    public var footerCenter: ReadingInfoSlot
    public var footerRight: ReadingInfoSlot
    public var fontSize: Double
    public var marginTop: Double
    public var marginBottom: Double
    public var marginHorizontal: Double

    public init(
        headerLeft: ReadingInfoSlot = .chapterTitle,
        headerCenter: ReadingInfoSlot = .none,
        headerRight: ReadingInfoSlot = .time,
        footerLeft: ReadingInfoSlot = .chapterProgress,
        footerCenter: ReadingInfoSlot = .none,
        footerRight: ReadingInfoSlot = .bookProgress,
        fontSize: Double = 11.0,
        marginTop: Double = 10.0,
        marginBottom: Double = 10.0,
        marginHorizontal: Double = 24.0
    ) {
        self.headerLeft = headerLeft
        self.headerCenter = headerCenter
        self.headerRight = headerRight
        self.footerLeft = footerLeft
        self.footerCenter = footerCenter
        self.footerRight = footerRight
        self.fontSize = fontSize
        self.marginTop = marginTop
        self.marginBottom = marginBottom
        self.marginHorizontal = marginHorizontal
    }
}
