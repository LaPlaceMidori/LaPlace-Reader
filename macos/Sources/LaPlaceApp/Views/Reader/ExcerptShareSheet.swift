import AppKit
import LaPlaceCore
import LaPlaceUI
import SwiftUI
import UniformTypeIdentifiers

// MARK: - Excerpt Share Templates, Themes & Backgrounds

extension ExcerptShareTemplate {
    public var displayTitle: String {
        switch self {
        case .classic: return "经典卡片"
        case .minimalQuote: return "简约引号"
        case .elegantVerticalHeader: return "雅致竖标"
        case .fullVerticalCJK: return "全竖排"
        }
    }

    public var systemImage: String {
        switch self {
        case .classic: return "doc.richtext"
        case .minimalQuote: return "quote.opening"
        case .elegantVerticalHeader: return "rectangle.split.2x1"
        case .fullVerticalCJK: return "text.alignright"
        }
    }
}

public struct ExcerptColorTheme: Identifiable, Hashable, Sendable {
    public let id: String
    public let name: String
    public let backgroundHex: String
    public let textHex: String
    public let secondaryHex: String
    public let accentHex: String

    public var backgroundColor: Color { Color(shareHex: backgroundHex) }
    public var textColor: Color { Color(shareHex: textHex) }
    public var secondaryColor: Color { Color(shareHex: secondaryHex) }
    public var accentColor: Color { Color(shareHex: accentHex) }

    public static let curated: [ExcerptColorTheme] = [
        ExcerptColorTheme(
            id: "warm_paper",
            name: "暖纸米黄",
            backgroundHex: "#FAF6EE",
            textHex: "#2C241E",
            secondaryHex: "#6E5D4F",
            accentHex: "#B56A3A"
        ),
        ExcerptColorTheme(
            id: "pure_minimal",
            name: "素白墨韵",
            backgroundHex: "#FFFFFF",
            textHex: "#1A1A1D",
            secondaryHex: "#63636B",
            accentHex: "#3A6EA5"
        ),
        ExcerptColorTheme(
            id: "celadon_jade",
            name: "青瓷护眼",
            backgroundHex: "#EBF2EC",
            textHex: "#1F3327",
            secondaryHex: "#4E6E5B",
            accentHex: "#2E7D5B"
        ),
        ExcerptColorTheme(
            id: "midnight_slate",
            name: "静谧午夜",
            backgroundHex: "#171B24",
            textHex: "#ECEFF4",
            secondaryHex: "#9DA8B8",
            accentHex: "#88C0D0"
        ),
        ExcerptColorTheme(
            id: "obsidian_gold",
            name: "玄墨鎏金",
            backgroundHex: "#151412",
            textHex: "#EFE7D6",
            secondaryHex: "#A89B82",
            accentHex: "#D4AF6A"
        ),
        ExcerptColorTheme(
            id: "rose_parchment",
            name: "绯霞暮色",
            backgroundHex: "#F7ECEC",
            textHex: "#382226",
            secondaryHex: "#7A545B",
            accentHex: "#B35264"
        ),
    ]
}

public enum ExcerptBackgroundStyle: String, CaseIterable, Identifiable, Sendable {
    case solid
    case linenPaper
    case morningMist
    case sunsetGlow
    case inkWash
    case botanicalGrid
    case starryNight

    public var id: String { rawValue }

    public var title: String {
        switch self {
        case .solid: return "纯色"
        case .linenPaper: return "纸纹肌理"
        case .morningMist: return "晨雾渐变"
        case .sunsetGlow: return "暖霞光晕"
        case .inkWash: return "水墨晕染"
        case .botanicalGrid: return "点阵方格"
        case .starryNight: return "星夜微光"
        }
    }
}

public struct ExcerptFontOption: Identifiable, Hashable, Sendable {
    public let id: String
    public let displayName: String
    public let postScriptName: String?
    public let design: Font.Design

    public static let presets: [ExcerptFontOption] = [
        ExcerptFontOption(id: "serif", displayName: "系统衬线", postScriptName: nil, design: .serif),
        ExcerptFontOption(id: "sans", displayName: "系统无衬线", postScriptName: nil, design: .default),
        ExcerptFontOption(id: "rounded", displayName: "系统圆体", postScriptName: nil, design: .rounded),
        ExcerptFontOption(id: "songti", displayName: "宋体", postScriptName: "STSongti-SC-Regular", design: .serif),
        ExcerptFontOption(id: "kaiti", displayName: "楷体", postScriptName: "STKaitiSC-Regular", design: .serif),
        ExcerptFontOption(id: "pingfang", displayName: "苹方", postScriptName: "PingFangSC-Regular", design: .default),
        ExcerptFontOption(id: "georgia", displayName: "Georgia", postScriptName: "Georgia", design: .serif),
        ExcerptFontOption(id: "baskerville", displayName: "Baskerville", postScriptName: "Baskerville", design: .serif),
    ]

    public func font(size: CGFloat, weight: Font.Weight = .regular) -> Font {
        if let postScriptName, NSFont(name: postScriptName, size: size) != nil {
            return .custom(postScriptName, size: size).weight(weight)
        }
        return .system(size: size, weight: weight, design: design)
    }
}

// MARK: - Deterministic helpers (no per-render flicker)

private struct ShareSeededRNG {
    var state: UInt64

    init(seed: UInt64) { state = seed &* 0x9E37_79B9_7F4A_7C15 &+ 0x1234_5678 }

    mutating func next() -> Double {
        state = state &+ 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        z ^= z >> 31
        return Double(z >> 11) / 9_007_199_254_740_992.0
    }
}

private extension ExcerptColorTheme {
    /// Perceived luminance of the card paper; used to flip highlights / vignette strength.
    var isDark: Bool {
        guard let c = NSColor(backgroundColor).usingColorSpace(.sRGB) else { return false }
        let lum = 0.2126 * c.redComponent + 0.7152 * c.greenComponent + 0.0722 * c.blueComponent
        return lum < 0.45
    }
}

// MARK: - Card artwork building blocks

/// Paper-grain speckle drawn with a seeded generator, so every render is identical.
private struct ExcerptPaperGrain: View {
    let color: Color
    var seed: UInt64 = 11
    var density: Double = 240   // pt² per speckle
    var strength: Double = 1

    var body: some View {
        Canvas { ctx, size in
            guard size.width > 0, size.height > 0 else { return }
            var rng = ShareSeededRNG(seed: seed)
            let count = min(5200, Int(size.width * size.height / density))
            var buckets = [Path(), Path(), Path()]
            for _ in 0..<count {
                let x = rng.next() * size.width
                let y = rng.next() * size.height
                let r = 0.35 + rng.next() * 0.55
                let b = min(2, Int(rng.next() * 3))
                buckets[b].addEllipse(in: CGRect(x: x, y: y, width: r * 1.6, height: r * 1.6))
            }
            let opacities = [0.030, 0.050, 0.075]
            for i in 0..<3 {
                ctx.fill(buckets[i], with: .color(color.opacity(opacities[i] * strength)))
            }
        }
        .allowsHitTesting(false)
    }
}

/// Theme paper + chosen background style + grain + vignette. Resolution independent.
private struct ExcerptCardBackground: View {
    let theme: ExcerptColorTheme
    let style: ExcerptBackgroundStyle

    var body: some View {
        ZStack {
            theme.backgroundColor

            // Soft tonal wash: lit from above, settling toward the bottom edge.
            LinearGradient(
                colors: [
                    Color.white.opacity(theme.isDark ? 0.045 : 0.38),
                    Color.clear,
                    theme.textColor.opacity(theme.isDark ? 0.0 : 0.035),
                ],
                startPoint: .top,
                endPoint: .bottom
            )

            styleLayer

            ExcerptPaperGrain(color: theme.isDark ? .white : theme.textColor, seed: 11, strength: theme.isDark ? 0.8 : 1)

            GeometryReader { geo in
                let m = max(geo.size.width, geo.size.height)
                RadialGradient(
                    colors: [
                        .clear,
                        (theme.isDark ? Color.black.opacity(0.30) : theme.textColor.opacity(0.075)),
                    ],
                    center: .center,
                    startRadius: m * 0.32,
                    endRadius: m * 0.82
                )
            }
            .allowsHitTesting(false)
        }
    }

    @ViewBuilder
    private var styleLayer: some View {
        switch style {
        case .solid:
            EmptyView()
        case .linenPaper:
            Canvas { ctx, size in
                let step: CGFloat = 5
                var rowPath = Path()
                var y: CGFloat = 0
                while y < size.height {
                    rowPath.move(to: CGPoint(x: 0, y: y))
                    rowPath.addLine(to: CGPoint(x: size.width, y: y))
                    y += step
                }
                ctx.stroke(rowPath, with: .color(theme.textColor.opacity(0.028)), lineWidth: 0.5)
                var colPath = Path()
                var x: CGFloat = 0
                while x < size.width {
                    colPath.move(to: CGPoint(x: x, y: 0))
                    colPath.addLine(to: CGPoint(x: x, y: size.height))
                    x += step * 1.6
                }
                ctx.stroke(colPath, with: .color(theme.textColor.opacity(0.02)), lineWidth: 0.5)
            }
        case .morningMist:
            ZStack {
                LinearGradient(
                    colors: [theme.accentColor.opacity(0.0), theme.accentColor.opacity(0.16)],
                    startPoint: .topLeading,
                    endPoint: .bottomTrailing
                )
                RadialGradient(
                    colors: [Color.white.opacity(theme.isDark ? 0.05 : 0.45), .clear],
                    center: .topLeading,
                    startRadius: 10,
                    endRadius: 360
                )
            }
        case .sunsetGlow:
            ZStack {
                RadialGradient(
                    colors: [theme.accentColor.opacity(0.28), theme.accentColor.opacity(0.0)],
                    center: .topTrailing,
                    startRadius: 10,
                    endRadius: 440
                )
                RadialGradient(
                    colors: [theme.accentColor.opacity(0.10), .clear],
                    center: .bottomLeading,
                    startRadius: 10,
                    endRadius: 300
                )
            }
        case .inkWash:
            ZStack {
                RadialGradient(
                    colors: [theme.textColor.opacity(0.11), .clear],
                    center: .bottomLeading,
                    startRadius: 8,
                    endRadius: 360
                )
                RadialGradient(
                    colors: [theme.accentColor.opacity(0.14), .clear],
                    center: .topTrailing,
                    startRadius: 8,
                    endRadius: 280
                )
                RadialGradient(
                    colors: [theme.textColor.opacity(0.05), .clear],
                    center: UnitPoint(x: 0.7, y: 0.85),
                    startRadius: 4,
                    endRadius: 140
                )
            }
        case .botanicalGrid:
            Canvas { ctx, size in
                let grid: CGFloat = 24
                var dots = Path()
                var x: CGFloat = grid
                while x < size.width {
                    var y: CGFloat = grid
                    while y < size.height {
                        dots.addEllipse(in: CGRect(x: x - 0.8, y: y - 0.8, width: 1.6, height: 1.6))
                        y += grid
                    }
                    x += grid
                }
                ctx.fill(dots, with: .color(theme.textColor.opacity(0.10)))
            }
        case .starryNight:
            ZStack {
                LinearGradient(
                    colors: [
                        theme.accentColor.opacity(0.0),
                        theme.accentColor.opacity(0.16),
                        theme.textColor.opacity(0.06),
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
                Canvas { ctx, size in
                    var rng = ShareSeededRNG(seed: 29)
                    var big = Path()
                    var small = Path()
                    for i in 0..<70 {
                        let x = rng.next() * size.width
                        let y = rng.next() * size.height * 0.85
                        let r = 0.5 + rng.next() * 0.9
                        let rect = CGRect(x: x, y: y, width: r * 2, height: r * 2)
                        if i % 7 == 0 { big.addEllipse(in: rect) } else { small.addEllipse(in: rect) }
                    }
                    ctx.fill(small, with: .color(theme.accentColor.opacity(0.45)))
                    ctx.fill(big, with: .color(theme.textColor.opacity(0.55)))
                }
            }
        }
    }
}

/// Large refined opening quotation mark.
private struct ExcerptQuoteGlyph: View {
    let size: CGFloat
    let color: Color

    var body: some View {
        Text("\u{201C}")
            .font(.system(size: size, weight: .semibold, design: .serif))
            .foregroundStyle(
                LinearGradient(
                    colors: [color.opacity(0.95), color.opacity(0.38)],
                    startPoint: .top,
                    endPoint: .bottom
                )
            )
            .fixedSize()
            .frame(height: size * 0.5, alignment: .top)
            .offset(y: -size * 0.09)
            .accessibilityHidden(true)
    }
}

/// Hairline that fades out at one or both ends.
private struct ExcerptHairline: View {
    let color: Color
    var fadeLeading: Bool = false
    var fadeTrailing: Bool = true
    var axis: Axis = .horizontal

    var body: some View {
        let stops: [Color] = [
            fadeLeading ? color.opacity(0) : color,
            color,
            fadeTrailing ? color.opacity(0) : color,
        ]
        let gradient = LinearGradient(
            colors: stops,
            startPoint: axis == .horizontal ? .leading : .top,
            endPoint: axis == .horizontal ? .trailing : .bottom
        )
        Rectangle()
            .fill(gradient)
            .frame(
                width: axis == .vertical ? 0.75 : nil,
                height: axis == .horizontal ? 0.75 : nil
            )
    }
}

/// Hairline – diamond – hairline divider.
private struct ExcerptOrnamentDivider: View {
    let line: Color
    let accent: Color
    var showsDiamond: Bool = true

    var body: some View {
        HStack(spacing: 10) {
            ExcerptHairline(color: line, fadeLeading: true, fadeTrailing: false)
            if showsDiamond {
                Rectangle()
                    .fill(accent)
                    .frame(width: 5, height: 5)
                    .rotationEffect(.degrees(45))
            }
            ExcerptHairline(color: line, fadeLeading: false, fadeTrailing: true)
        }
        .accessibilityHidden(true)
    }
}

/// Small vermilion seal (印章) with a deterministic worn-ink texture.
private struct ExcerptSeal: View {
    let text: String
    var size: CGFloat = 30
    var paper: Color = Color(shareHex: "#FBF4E6")

    private var vermilion: Color { Color(shareHex: "#B8312A") }

    var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.14, style: .continuous)
                .fill(vermilion.opacity(0.94))
            RoundedRectangle(cornerRadius: size * 0.10, style: .continuous)
                .strokeBorder(paper.opacity(0.55), lineWidth: 0.8)
                .padding(size * 0.07)
            Text(text)
                .font(.system(size: size * 0.54, weight: .bold, design: .serif))
                .foregroundStyle(paper.opacity(0.96))
            Canvas { ctx, sz in
                var rng = ShareSeededRNG(seed: 53)
                var specks = Path()
                for _ in 0..<26 {
                    let x = rng.next() * sz.width
                    let y = rng.next() * sz.height
                    let r = 0.3 + rng.next() * 0.7
                    specks.addEllipse(in: CGRect(x: x, y: y, width: r * 1.5, height: r * 1.5))
                }
                ctx.fill(specks, with: .color(paper.opacity(0.35)))
            }
            .clipShape(RoundedRectangle(cornerRadius: size * 0.14, style: .continuous))
        }
        .frame(width: size, height: size)
        .rotationEffect(.degrees(-3))
        .accessibilityHidden(true)
    }
}

// MARK: - Vertical CJK Layout (pure SwiftUI so ImageRenderer captures 3x cleanly)

private enum VerticalCJK {
    static let punctuationMap: [Character: Character] = [
        "「": "﹁", "」": "﹂",
        "『": "﹃", "』": "﹄",
        "\u{201C}": "﹁", "\u{201D}": "﹂",
        "\u{2018}": "﹃", "\u{2019}": "﹄",
        "（": "︵", "）": "︶",
        "(": "︵", ")": "︶",
        "《": "︽", "》": "︾",
        "〈": "︿", "〉": "﹀",
        "【": "︻", "】": "︼",
        "—": "︱", "─": "︱",
        "…": "⋮", "⋯": "⋮",
        "，": "︐", "、": "︑",
        "。": "︒", "：": "︓",
        "；": "︔", "！": "︕",
        "？": "︖",
    ]

    /// Closing marks that must never start a column (kinsoku).
    static let noLineStart: Set<Character> = [
        "，", "、", "。", "：", "；", "！", "？", "）", ")", "」", "』", "》", "〉", "】", "”", "’", "…", "⋯",
    ]

    static func paragraphs(_ text: String) -> [[Character]] {
        text.components(separatedBy: .newlines)
            .map { $0.trimmingCharacters(in: .whitespaces) }
            .filter { !$0.isEmpty }
            .map { Array($0) }
    }

    static func columns(for text: String, perColumn: Int) -> [[String]] {
        let per = max(2, perColumn)
        var result: [[String]] = []
        for paragraph in paragraphs(text) {
            var current: [String] = []
            for ch in paragraph {
                if current.count >= per && !noLineStart.contains(ch) {
                    result.append(current)
                    current = []
                }
                current.append(String(punctuationMap[ch] ?? ch))
            }
            if !current.isEmpty { result.append(current) }
        }
        return result.isEmpty ? [[""]] : result
    }

    static func columnCount(paragraphs: [[Character]], perColumn: Int) -> Int {
        paragraphs.reduce(0) { $0 + max(1, Int((Double($1.count) / Double(perColumn)).rounded(.up))) }
    }

    struct Plan {
        var size: CGFloat
        var perColumn: Int
    }

    /// Picks the biggest font size (stepping down) whose columns fit the available width.
    static func plan(text: String, availableWidth: CGFloat, startSize: CGFloat = 22, minPerColumn: Int = 13) -> Plan {
        let paras = paragraphs(text)
        let sizes = stride(from: startSize, through: 12, by: -1.5).map { $0 }
        for maxHeight in [600.0, 760.0, 1100.0] {
            for s in sizes {
                let pitchW = s * 1.7
                let maxCols = max(1, Int((availableWidth + s * 0.7) / pitchW))
                let maxPer = max(minPerColumn, Int(maxHeight / (s * 1.32)))
                for per in minPerColumn...maxPer where columnCount(paragraphs: paras, perColumn: per) <= maxCols {
                    return Plan(size: s, perColumn: per)
                }
            }
        }
        let s = sizes.last ?? 12
        let maxCols = max(1, Int((availableWidth + s * 0.7) / (s * 1.7)))
        let total = paras.reduce(0) { $0 + $1.count }
        return Plan(size: s, perColumn: max(minPerColumn, Int((Double(total) / Double(maxCols)).rounded(.up)) + 2))
    }
}

private struct VerticalCJKColumnView: View {
    let text: String
    let font: Font
    let color: Color
    let glyphSize: CGFloat
    var perColumn: Int = 16
    var pitch: CGFloat? = nil
    var columnSpacing: CGFloat = 10

    var body: some View {
        let cellHeight = pitch ?? glyphSize * 1.3
        let cols = VerticalCJK.columns(for: text, perColumn: perColumn)
        // Traditional CJK vertical reading flows right-to-left across columns.
        HStack(alignment: .top, spacing: columnSpacing) {
            ForEach(Array(cols.reversed().enumerated()), id: \.offset) { _, column in
                VStack(spacing: 0) {
                    ForEach(Array(column.enumerated()), id: \.offset) { _, glyph in
                        Text(glyph)
                            .font(font)
                            .foregroundStyle(color)
                            .fixedSize()
                            .frame(width: glyphSize * 1.15, height: cellHeight)
                    }
                }
            }
        }
        .accessibilityHidden(true)
    }
}

// MARK: - Renderable Card View

public struct ExcerptShareCardView: View {
    public let excerpt: String
    public let bookTitle: String
    public let author: String
    public let chapter: String
    public let readerNote: String?
    public let showReaderNote: Bool
    public let template: ExcerptShareTemplate
    public let theme: ExcerptColorTheme
    public let backgroundStyle: ExcerptBackgroundStyle
    public let fontOption: ExcerptFontOption
    /// Forces a fixed card height (used by thumbnails); `nil` lets the content decide.
    public var fixedHeight: CGFloat?

    private let cardWidth: CGFloat = 520
    private let cornerRadius: CGFloat = 22

    public init(
        excerpt: String,
        bookTitle: String,
        author: String,
        chapter: String,
        readerNote: String?,
        showReaderNote: Bool,
        template: ExcerptShareTemplate,
        theme: ExcerptColorTheme,
        backgroundStyle: ExcerptBackgroundStyle,
        fontOption: ExcerptFontOption,
        fixedHeight: CGFloat? = nil
    ) {
        self.excerpt = excerpt
        self.bookTitle = bookTitle
        self.author = author
        self.chapter = chapter
        self.readerNote = readerNote
        self.showReaderNote = showReaderNote
        self.template = template
        self.theme = theme
        self.backgroundStyle = backgroundStyle
        self.fontOption = fontOption
        self.fixedHeight = fixedHeight
    }

    public var body: some View {
        templateBody
            .frame(width: cardWidth)
            .frame(height: fixedHeight)
            .background {
                ExcerptCardBackground(theme: theme, style: backgroundStyle)
            }
            .clipShape(RoundedRectangle(cornerRadius: cornerRadius, style: .continuous))
            .overlay {
                // Inner highlight + hairline edge, so the paper reads as a physical object.
                RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
                    .strokeBorder(
                        LinearGradient(
                            colors: [
                                Color.white.opacity(theme.isDark ? 0.14 : 0.55),
                                theme.textColor.opacity(0.08),
                            ],
                            startPoint: .top,
                            endPoint: .bottom
                        ),
                        lineWidth: 0.75
                    )
            }
    }

    // MARK: Derived content

    private var cleanExcerpt: String {
        let t = excerpt.trimmingCharacters(in: .whitespacesAndNewlines)
        return t.isEmpty ? "……" : t
    }

    private var noteText: String? {
        guard showReaderNote,
              let note = readerNote?.trimmingCharacters(in: .whitespacesAndNewlines),
              !note.isEmpty
        else { return nil }
        return note
    }

    private var displayTitle: String { bookTitle.isEmpty ? "无题" : bookTitle }
    private var bracketedTitle: String { "《\(displayTitle)》" }

    private var byline: String {
        [author, chapter].filter { !$0.isEmpty }.joined(separator: " · ")
    }

    /// Latin characters occupy roughly half a CJK em, so they weigh less.
    private var weightedLength: Double {
        cleanExcerpt.reduce(0) { $0 + ($1.isASCII ? 0.55 : 1) }
    }

    private var lengthTier: Int {
        switch weightedLength {
        case ..<70: return 0
        case ..<130: return 1
        case ..<210: return 2
        case ..<320: return 3
        case ..<480: return 4
        case ..<700: return 5
        default: return 6
        }
    }

    /// Stepwise font reduction for long excerpts.
    private func bodySize(base: CGFloat) -> CGFloat {
        max(12, base - CGFloat(lengthTier) * 1.5)
    }

    private func noteSize(for body: CGFloat) -> CGFloat {
        max(12, min(14, body * 0.72))
    }

    private func serif(_ size: CGFloat, _ weight: Font.Weight = .regular) -> Font {
        .system(size: size, weight: weight, design: .serif)
    }

    // MARK: Template switch

    @ViewBuilder
    private var templateBody: some View {
        switch template {
        case .classic: classicTemplate
        case .minimalQuote: minimalQuoteTemplate
        case .elegantVerticalHeader: elegantVerticalHeaderTemplate
        case .fullVerticalCJK: fullVerticalCJKTemplate
        }
    }

    // MARK: Shared pieces

    private func bodyText(size: CGFloat, alignment: TextAlignment) -> some View {
        Text(cleanExcerpt)
            .font(fontOption.font(size: size))
            .tracking(size * 0.025)
            .lineSpacing(size * 0.68)
            .multilineTextAlignment(alignment)
            .foregroundStyle(theme.textColor)
            .fixedSize(horizontal: false, vertical: true)
            .frame(maxWidth: .infinity, alignment: alignment == .center ? .center : .leading)
    }

    private func noteCallout(_ note: String, size: CGFloat) -> some View {
        VStack(alignment: .leading, spacing: 7) {
            HStack(spacing: 6) {
                Image(systemName: "pencil.line")
                    .font(.system(size: 11, weight: .semibold))
                Text("阅读想法")
                    .font(.system(size: 11.5, weight: .semibold))
                    .tracking(1.2)
            }
            .foregroundStyle(theme.accentColor)

            Text(note)
                .font(fontOption.font(size: size))
                .tracking(size * 0.02)
                .lineSpacing(size * 0.6)
                .foregroundStyle(theme.secondaryColor)
                .fixedSize(horizontal: false, vertical: true)
        }
        .padding(.vertical, 13)
        .padding(.leading, 18)
        .padding(.trailing, 16)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(theme.accentColor.opacity(theme.isDark ? 0.12 : 0.085))
        .overlay(alignment: .leading) {
            Rectangle().fill(theme.accentColor.opacity(0.85)).frame(width: 3)
        }
        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
    }

    private var brandMark: some View {
        HStack(spacing: 5) {
            Image(systemName: "book.closed.fill")
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(theme.accentColor.opacity(0.9))
            Text("LaPlace Reader")
                .font(serif(11, .medium))
                .tracking(0.9)
                .foregroundStyle(theme.secondaryColor.opacity(0.9))
        }
    }

    // MARK: 1. Classic

    private var classicTemplate: some View {
        let size = bodySize(base: 21)
        return VStack(alignment: .leading, spacing: 0) {
            HStack(spacing: 14) {
                ExcerptQuoteGlyph(size: 66, color: theme.accentColor)
                ExcerptHairline(color: theme.accentColor.opacity(0.55))
                Text("摘 录")
                    .font(serif(11, .medium))
                    .tracking(3)
                    .foregroundStyle(theme.secondaryColor.opacity(0.85))
            }
            .padding(.bottom, 16)

            bodyText(size: size, alignment: .leading)

            if let note = noteText {
                noteCallout(note, size: noteSize(for: size))
                    .padding(.top, 26)
            }

            Spacer(minLength: 30)

            ExcerptOrnamentDivider(line: theme.textColor.opacity(0.22), accent: theme.accentColor.opacity(0.85))
                .padding(.bottom, 16)

            HStack(alignment: .bottom, spacing: 16) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(bracketedTitle)
                        .font(fontOption.font(size: 15.5, weight: .semibold))
                        .tracking(0.6)
                        .foregroundStyle(theme.textColor)
                        .lineLimit(2)
                    if !byline.isEmpty {
                        Text(byline)
                            .font(fontOption.font(size: 12.5))
                            .tracking(0.4)
                            .foregroundStyle(theme.secondaryColor)
                            .lineLimit(2)
                    }
                }
                Spacer(minLength: 8)
                brandMark
            }
        }
        .padding(.horizontal, 40)
        .padding(.top, 34)
        .padding(.bottom, 30)
    }

    // MARK: 2. Minimal quote

    private var minimalQuoteTemplate: some View {
        let size = bodySize(base: 22)
        return VStack(spacing: 0) {
            ExcerptQuoteGlyph(size: 104, color: theme.accentColor)
                .padding(.bottom, 8)

            bodyText(size: size, alignment: .center)

            if let note = noteText {
                VStack(spacing: 8) {
                    HStack(spacing: 10) {
                        ExcerptHairline(color: theme.accentColor.opacity(0.5), fadeLeading: true, fadeTrailing: false)
                            .frame(width: 34)
                        Text("阅读想法")
                            .font(.system(size: 11.5, weight: .semibold))
                            .tracking(1.6)
                            .foregroundStyle(theme.accentColor)
                        ExcerptHairline(color: theme.accentColor.opacity(0.5))
                            .frame(width: 34)
                    }
                    Text(note)
                        .font(fontOption.font(size: noteSize(for: size)))
                        .tracking(0.3)
                        .lineSpacing(noteSize(for: size) * 0.6)
                        .multilineTextAlignment(.center)
                        .foregroundStyle(theme.secondaryColor)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.top, 26)
                .padding(.horizontal, 6)
            }

            Spacer(minLength: 30)

            ExcerptOrnamentDivider(line: theme.textColor.opacity(0.25), accent: theme.accentColor.opacity(0.85))
                .frame(width: 120)
                .padding(.bottom, 16)

            VStack(spacing: 5) {
                Text(bracketedTitle)
                    .font(fontOption.font(size: 15, weight: .semibold))
                    .tracking(1)
                    .foregroundStyle(theme.textColor)
                    .multilineTextAlignment(.center)
                    .lineLimit(2)
                if !byline.isEmpty {
                    Text(byline)
                        .font(fontOption.font(size: 12.5))
                        .tracking(0.5)
                        .foregroundStyle(theme.secondaryColor)
                        .multilineTextAlignment(.center)
                        .lineLimit(2)
                }
            }

            brandMark
                .padding(.top, 24)
        }
        .padding(.horizontal, 52)
        .padding(.top, 42)
        .padding(.bottom, 30)
    }

    // MARK: 3. Elegant vertical header

    private var elegantVerticalHeaderTemplate: some View {
        let size = bodySize(base: 20)
        return HStack(alignment: .top, spacing: 0) {
            VStack(alignment: .leading, spacing: 0) {
                HStack(spacing: 10) {
                    Text(chapter.isEmpty ? "摘录" : chapter)
                        .font(serif(11.5, .medium))
                        .tracking(2)
                        .foregroundStyle(theme.secondaryColor)
                        .lineLimit(1)
                    ExcerptHairline(color: theme.accentColor.opacity(0.45))
                }
                .padding(.bottom, 20)

                ZStack(alignment: .topLeading) {
                    bodyText(size: size, alignment: .leading)
                        .padding(.top, 6)
                }

                if let note = noteText {
                    noteCallout(note, size: noteSize(for: size))
                        .padding(.top, 24)
                }

                Spacer(minLength: 28)

                HStack {
                    brandMark
                    Spacer(minLength: 0)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            .padding(.leading, 38)
            .padding(.trailing, 28)
            .padding(.vertical, 34)

            ExcerptHairline(color: theme.accentColor.opacity(0.4), fadeLeading: true, fadeTrailing: true, axis: .vertical)
                .padding(.vertical, 28)

            // Right-hand title strip: author column | title column, then seal.
            VStack(alignment: .center, spacing: 0) {
                HStack(alignment: .top, spacing: 12) {
                    if !author.isEmpty {
                        VerticalCJKColumnView(
                            text: author,
                            font: fontOption.font(size: 13),
                            color: theme.secondaryColor,
                            glyphSize: 13,
                            perColumn: 12,
                            pitch: 18,
                            columnSpacing: 2
                        )
                    }
                    VerticalCJKColumnView(
                        text: bracketedTitle,
                        font: fontOption.font(size: 19, weight: .semibold),
                        color: theme.textColor,
                        glyphSize: 19,
                        perColumn: 11,
                        pitch: 25,
                        columnSpacing: 2
                    )
                }
                Spacer(minLength: 22)
                ExcerptSeal(text: "阅", size: 30)
            }
            .padding(.horizontal, 22)
            .padding(.vertical, 34)
            .frame(minWidth: 96)
            .background(theme.accentColor.opacity(theme.isDark ? 0.08 : 0.055))
        }
    }

    // MARK: 4. Full vertical CJK (Chinese book page)

    private var fullVerticalCJKTemplate: some View {
        // Card 520 − outer 2×26 − frame padding 2×24 − title strip (~100) − gap
        let startSize: CGFloat = weightedLength < 40 ? 24 : 22
        let plan = VerticalCJK.plan(text: cleanExcerpt, availableWidth: 318, startSize: startSize)
        return VStack(spacing: 18) {
            HStack(alignment: .top, spacing: 0) {
                VerticalCJKColumnView(
                    text: cleanExcerpt,
                    font: fontOption.font(size: plan.size),
                    color: theme.textColor,
                    glyphSize: plan.size,
                    perColumn: plan.perColumn,
                    pitch: plan.size * 1.32,
                    columnSpacing: plan.size * 0.55
                )
                .frame(maxWidth: .infinity, alignment: .trailing)
                .padding(.trailing, 18)

                ExcerptHairline(color: theme.textColor.opacity(0.28), fadeLeading: false, fadeTrailing: false, axis: .vertical)

                VStack(alignment: .center, spacing: 0) {
                    HStack(alignment: .top, spacing: 10) {
                        if !author.isEmpty {
                            VerticalCJKColumnView(
                                text: author,
                                font: fontOption.font(size: 12.5),
                                color: theme.secondaryColor,
                                glyphSize: 12.5,
                                perColumn: 10,
                                pitch: 17,
                                columnSpacing: 2
                            )
                        }
                        VerticalCJKColumnView(
                            text: bracketedTitle,
                            font: fontOption.font(size: 17, weight: .semibold),
                            color: theme.textColor,
                            glyphSize: 17,
                            perColumn: 10,
                            pitch: 23,
                            columnSpacing: 2
                        )
                    }
                    Spacer(minLength: 20)
                    ExcerptSeal(text: "阅", size: 30)
                }
                .padding(.leading, 16)
                .frame(minWidth: 70)
            }
            .padding(.horizontal, 24)
            .padding(.vertical, 28)
            .frame(maxWidth: .infinity, minHeight: 300, alignment: .top)
            .overlay {
                // 版框: bold outer rule + fine inner rule, like a printed page.
                ZStack {
                    Rectangle()
                        .strokeBorder(theme.textColor.opacity(0.5), lineWidth: 1.3)
                    Rectangle()
                        .strokeBorder(theme.textColor.opacity(0.22), lineWidth: 0.5)
                        .padding(4)
                }
                .allowsHitTesting(false)
            }

            if let note = noteText {
                noteCallout(note, size: 13)
            }

            HStack(alignment: .center) {
                if !chapter.isEmpty {
                    Text(chapter)
                        .font(serif(12, .regular))
                        .tracking(1)
                        .foregroundStyle(theme.secondaryColor)
                        .lineLimit(1)
                }
                Spacer()
                brandMark
            }
            .padding(.horizontal, 2)
        }
        .padding(.horizontal, 26)
        .padding(.top, 26)
        .padding(.bottom, 22)
    }
}

// MARK: - Native macOS Share Picker Bridge

private final class SharePickerAnchorBox {
    weak var view: NSView?
}

private struct SharePickerAnchor: NSViewRepresentable {
    let box: SharePickerAnchorBox

    func makeNSView(context: Context) -> NSView {
        let v = NSView()
        box.view = v
        return v
    }

    func updateNSView(_ nsView: NSView, context: Context) {
        box.view = nsView
    }
}

// MARK: - Studio chrome helpers

private struct StudioHoverLift: ViewModifier {
    @State private var hovering = false
    @DSAmbient private var ambient

    func body(content: Content) -> some View {
        content
            .scaleEffect(hovering && !ambient.still ? 1.03 : 1)
            .animation(ambient.animation(Theme.Motion.snappy), value: hovering)
            .onHover { hovering = $0 }
    }
}

private struct StudioSection<Content: View>: View {
    let title: String
    let systemImage: String
    var detail: String? = nil
    @ViewBuilder var content: Content

    @DSAmbient private var ambient

    var body: some View {
        VStack(alignment: .leading, spacing: Theme.Space.s + 2) {
            HStack(spacing: 7) {
                Image(systemName: systemImage)
                    .font(.system(size: 12, weight: .medium))
                    .symbolRenderingMode(.hierarchical)
                    .foregroundStyle(.secondary)
                    .frame(width: 16)
                Text(title)
                    .font(Theme.Typography.calloutEmphasis)
                Spacer(minLength: Theme.Space.s)
                if let detail {
                    Text(detail)
                        .font(Theme.Typography.caption)
                        .foregroundStyle(.secondary)
                        .lineLimit(1)
                        .contentTransition(.opacity)
                }
            }
            .padding(.horizontal, Theme.Space.xs)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isHeader)

            content
                .padding(Theme.Space.m)
                .frame(maxWidth: .infinity, alignment: .leading)
                .dsSurface(.raised, radius: Theme.Radius.card, hairline: true)
        }
    }
}

private struct StudioSelectionMark: View {
    @DSAmbient private var ambient

    var body: some View {
        Image(systemName: "checkmark.circle.fill")
            .symbolRenderingMode(.palette)
            .foregroundStyle(ambient.eInk ? Color(nsColor: .windowBackgroundColor) : Color.white, ambient.accent)
            .font(.system(size: 17, weight: .medium))
            .background(Circle().fill(ambient.eInk ? Color(nsColor: .windowBackgroundColor) : Color.white).padding(3))
            .dsShadow(Theme.Shadow.hairline)
            .transition(ambient.still ? .identity : .scale(scale: 0.5).combined(with: .opacity))
            .accessibilityHidden(true)
    }
}

private struct StudioToast: View {
    let message: String
    let isError: Bool

    var body: some View {
        ToastCapsule(message, kind: isError ? .warning : .success)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.updatesFrequently)
    }
}

/// Scaled-down, real render of the card used by pickers.
private struct ExcerptMiniature: View {
    let template: ExcerptShareTemplate
    let theme: ExcerptColorTheme
    let background: ExcerptBackgroundStyle
    let font: ExcerptFontOption

    static let aspect: CGFloat = 136.0 / 120.0

    private static let sampleExcerpt = "人生如逆旅，我亦是行人。\n读书不觅传世之名，但求此心有所安。"

    var body: some View {
        GeometryReader { geo in
            let scale = geo.size.width / 520
            ExcerptShareCardView(
                excerpt: Self.sampleExcerpt,
                bookTitle: "书名",
                author: "作者",
                chapter: "第一章",
                readerNote: nil,
                showReaderNote: false,
                template: template,
                theme: theme,
                backgroundStyle: background,
                fontOption: font,
                fixedHeight: 520 / Self.aspect
            )
            .fixedSize()
            .scaleEffect(scale, anchor: .topLeading)
            .frame(width: geo.size.width, height: geo.size.height, alignment: .topLeading)
        }
        .aspectRatio(Self.aspect, contentMode: .fit)
        .accessibilityHidden(true)
    }
}

// MARK: - Public ExcerptShareSheet

public struct ExcerptShareSheet: View {
    public let excerpt: String
    public let bookTitle: String
    public let author: String
    public let chapter: String
    public let readerNote: String?

    @Environment(\.dismiss) private var dismiss
    @DSAmbient private var ambient

    @State private var selectedTemplate: ExcerptShareTemplate = .classic
    @State private var selectedTheme: ExcerptColorTheme = ExcerptColorTheme.curated[0]
    @State private var selectedBackground: ExcerptBackgroundStyle = .linenPaper
    @State private var selectedFont: ExcerptFontOption = ExcerptFontOption.presets[0]
    @State private var showReaderNote: Bool = true
    @State private var statusBanner: String?
    @State private var statusIsError = false
    @State private var cardSize = CGSize(width: 520, height: 420)
    @State private var shareAnchor = SharePickerAnchorBox()

    public init(
        excerpt: String,
        bookTitle: String,
        author: String,
        chapter: String,
        readerNote: String? = nil
    ) {
        self.excerpt = excerpt
        self.bookTitle = bookTitle
        self.author = author
        self.chapter = chapter
        self.readerNote = readerNote
    }

    private var hasReaderNote: Bool {
        guard let note = readerNote else { return false }
        return !note.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    private var cardView: ExcerptShareCardView {
        ExcerptShareCardView(
            excerpt: excerpt,
            bookTitle: bookTitle,
            author: author,
            chapter: chapter,
            readerNote: readerNote,
            showReaderNote: showReaderNote,
            template: selectedTemplate,
            theme: selectedTheme,
            backgroundStyle: selectedBackground,
            fontOption: selectedFont
        )
    }

    private var studioSpring: Animation? {
        ambient.animation(Theme.Motion.smooth)
    }

    public var body: some View {
        VStack(spacing: 0) {
            headerBar
            Rectangle().fill(ambient.hairline).frame(height: ambient.hairlineWidth)
            HStack(spacing: 0) {
                previewPane
                inspectorPane
            }
        }
        .frame(minWidth: 960, idealWidth: 1000, minHeight: 680, idealHeight: 720)
        .background(ambient.surface(.canvas))
    }

    // MARK: Header

    private var headerBar: some View {
        HStack(spacing: Theme.Space.m) {
            Image(systemName: "photo.artframe")
                .font(.system(size: 17, weight: .medium))
                .foregroundStyle(ambient.eInk ? Color.primary : Color.white)
                .frame(width: 36, height: 36)
                .background {
                    if ambient.eInk {
                        RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                            .strokeBorder(Color.primary, lineWidth: 1)
                    } else {
                        RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                            .fill(ambient.accentGradient)
                    }
                }
                .dsShadow(Theme.Shadow.card)
                .accessibilityHidden(true)

            VStack(alignment: .leading, spacing: 2) {
                Text("摘录分享卡片")
                    .font(Theme.Typography.title2)
                Text("挑选模板与配色，生成可分享的精美卡片")
                    .font(Theme.Typography.caption)
                    .foregroundStyle(.secondary)
            }

            Spacer()

            Button {
                dismiss()
            } label: {
                Text("完成")
                    .frame(minWidth: 44)
            }
            .buttonStyle(.dsSecondary(compact: true))
            .keyboardShortcut(.cancelAction)
            .help("关闭分享工作室")
        }
        .padding(.horizontal, Theme.Space.xl)
        .padding(.vertical, 14)
    }

    // MARK: Preview (hero)

    private var previewPane: some View {
        ZStack(alignment: .top) {
            canvasBackdrop

            VStack(spacing: Theme.Space.m) {
                heroCard
                HStack(spacing: 6) {
                    Image(systemName: "arrow.up.left.and.arrow.down.right")
                        .font(.system(size: 11, weight: .medium))
                    Text("导出 PNG · \(Int(cardSize.width * 3 + 144)) × \(Int(cardSize.height * 3 + 144)) 像素")
                        .font(Theme.Typography.numeric(12, weight: .medium))
                        .contentTransition(.numericText())
                }
                .foregroundStyle(.secondary)
                .accessibilityElement(children: .combine)
            }
            .padding(.horizontal, Theme.Space.xxl)
            .padding(.top, 28)
            .padding(.bottom, 92)

            if let statusBanner {
                StudioToast(message: statusBanner, isError: statusIsError)
                    .padding(.top, Theme.Space.l)
                    .transition(
                        ambient.still
                            ? .identity
                            : .move(edge: .top).combined(with: .opacity)
                    )
            }
        }
        .overlay(alignment: .bottom) {
            exportBar
                .padding(.bottom, 22)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .clipped()
    }

    private var canvasBackdrop: some View {
        ZStack {
            ambient.surface(.canvas)
            if !ambient.eInk {
                LinearGradient(
                    colors: [
                        Color.primary.opacity(ambient.isDark ? 0.02 : 0.015),
                        Color.primary.opacity(ambient.isDark ? 0.0 : 0.055),
                    ],
                    startPoint: .top,
                    endPoint: .bottom
                )
                RadialGradient(
                    colors: [selectedTheme.accentColor.opacity(ambient.isDark ? 0.16 : 0.13), .clear],
                    center: UnitPoint(x: 0.5, y: 0.38),
                    startRadius: 10,
                    endRadius: 460
                )
                RadialGradient(
                    colors: [.clear, Color.black.opacity(ambient.isDark ? 0.32 : 0.09)],
                    center: .center,
                    startRadius: 260,
                    endRadius: 640
                )
            }
        }
        .animation(studioSpring, value: selectedTheme)
        .ignoresSafeArea()
    }

    private var heroCard: some View {
        GeometryReader { geo in
            let natural = CGSize(width: max(cardSize.width, 1), height: max(cardSize.height, 1))
            let scale = min(1, geo.size.width / natural.width, geo.size.height / natural.height)
            ZStack {
                cardView
                    .id(selectedTemplate)
                    .fixedSize()
                    .onGeometryChange(for: CGSize.self) { $0.size } action: { cardSize = $0 }
                    .scaleEffect(scale)
                    .frame(width: natural.width * scale, height: natural.height * scale)
                    .dsShadow(Theme.Shadow.floating)
                    .transition(
                        ambient.still
                            ? .identity
                            : .asymmetric(
                                insertion: .opacity.combined(with: .scale(scale: 0.96)),
                                removal: .opacity.combined(with: .scale(scale: 1.03))
                            )
                    )
            }
            .frame(width: geo.size.width, height: geo.size.height)
            .animation(studioSpring, value: selectedTemplate)
            .animation(studioSpring, value: selectedTheme)
            .animation(studioSpring, value: selectedBackground)
            .animation(studioSpring, value: selectedFont)
            .animation(studioSpring, value: showReaderNote)
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("摘录卡片预览")
        .accessibilityValue(excerpt)
    }

    // MARK: Export bar (floating glass)

    private var exportBar: some View {
        HStack(spacing: Theme.Space.s) {
            Button {
                copyText()
            } label: {
                Label("复制文本", systemImage: "doc.on.doc")
            }
            .buttonStyle(.dsSecondary(compact: true))
            .help("将摘录文字复制到剪贴板")

            Button {
                copyImage()
            } label: {
                Label("复制图片", systemImage: "photo.on.rectangle")
            }
            .buttonStyle(.dsSecondary(compact: true))
            .keyboardShortcut("c", modifiers: [.command, .shift])
            .help("将高清卡片图片复制到剪贴板（⇧⌘C）")

            Button {
                presentSharePicker()
            } label: {
                Label("分享", systemImage: "square.and.arrow.up")
            }
            .buttonStyle(.dsSecondary(compact: true))
            .background(SharePickerAnchor(box: shareAnchor))
            .help("通过系统分享菜单发送卡片")

            Rectangle()
                .fill(ambient.hairline)
                .frame(width: ambient.hairlineWidth, height: 20)
                .padding(.horizontal, 2)
                .accessibilityHidden(true)

            Button {
                savePNG()
            } label: {
                Label("保存 PNG", systemImage: "square.and.arrow.down")
            }
            .buttonStyle(.dsPrimary(compact: true))
            .keyboardShortcut("s", modifiers: .command)
            .help("保存为 3 倍高清 PNG 图片（⌘S）")
        }
        .padding(.horizontal, Theme.Space.m)
        .padding(.vertical, Theme.Space.s)
        .dsGlassCapsule()
        .dsShadow(ambient.flatChrome ? Theme.Shadow.floating : Theme.Shadow.hairline)
    }

    // MARK: Inspector

    private var inspectorPane: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Theme.Space.l) {
                templateSection
                themeSection
                backgroundSection
                fontSection
                if hasReaderNote {
                    contentSection
                }
            }
            .padding(Theme.Space.l)
        }
        .scrollIndicators(.automatic)
        .frame(width: 340)
        .frame(maxHeight: .infinity)
        .background(
            ambient.surface(.inset)
                .overlay(alignment: .leading) {
                    Rectangle().fill(ambient.hairline).frame(width: ambient.hairlineWidth)
                }
        )
    }

    private var templateSection: some View {
        StudioSection(title: "卡片模板", systemImage: "rectangle.on.rectangle", detail: selectedTemplate.displayTitle) {
            LazyVGrid(columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible(), spacing: 12)], spacing: 14) {
                ForEach(ExcerptShareTemplate.allCases, id: \.self) { template in
                    let selected = selectedTemplate == template
                    Button {
                        selectedTemplate = template
                    } label: {
                        VStack(spacing: 7) {
                            ExcerptMiniature(
                                template: template,
                                theme: selectedTheme,
                                background: selectedBackground,
                                font: selectedFont
                            )
                            .clipShape(RoundedRectangle(cornerRadius: 9, style: .continuous))
                            .shadow(color: .black.opacity(0.14), radius: 5, y: 2)
                            .overlay {
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .strokeBorder(ambient.accent, lineWidth: selected ? 2.5 : 0)
                                    .padding(-4)
                            }
                            .overlay(alignment: .topTrailing) {
                                if selected {
                                    StudioSelectionMark().offset(x: 6, y: -6)
                                }
                            }

                            Text(template.displayTitle)
                                .font(.system(size: 12.5, weight: selected ? .semibold : .regular))
                                .foregroundStyle(selected ? ambient.accent : Color.primary)
                                .lineLimit(1)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .modifier(StudioHoverLift())
                    .accessibilityLabel("模板：\(template.displayTitle)")
                    .accessibilityAddTraits(selected ? .isSelected : [])
                    .help("使用「\(template.displayTitle)」模板")
                }
            }
            .padding(.vertical, 4)
            .animation(ambient.animation(Theme.Motion.snappy), value: selectedTemplate)
        }
    }

    private var themeSection: some View {
        StudioSection(title: "配色主题", systemImage: "paintpalette", detail: selectedTheme.name) {
            LazyVGrid(
                columns: Array(repeating: GridItem(.flexible(), spacing: 10), count: 3),
                spacing: 12
            ) {
                ForEach(ExcerptColorTheme.curated) { theme in
                    let selected = selectedTheme == theme
                    Button {
                        selectedTheme = theme
                    } label: {
                        VStack(spacing: 6) {
                            ZStack {
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .fill(theme.backgroundColor)
                                VStack(spacing: 5) {
                                    Text("Aa 阅")
                                        .font(.system(size: 14, weight: .semibold, design: .serif))
                                        .foregroundStyle(theme.textColor)
                                    HStack(spacing: 4) {
                                        Capsule().fill(theme.accentColor).frame(width: 16, height: 4)
                                        Capsule().fill(theme.secondaryColor.opacity(0.7)).frame(width: 10, height: 4)
                                    }
                                }
                            }
                            .frame(height: 56)
                            .overlay {
                                RoundedRectangle(cornerRadius: 12, style: .continuous)
                                    .strokeBorder(Color.primary.opacity(0.10), lineWidth: 0.5)
                            }
                            .shadow(color: .black.opacity(0.08), radius: 3, y: 1)
                            .overlay {
                                RoundedRectangle(cornerRadius: 15, style: .continuous)
                                    .strokeBorder(ambient.accent, lineWidth: selected ? 2.5 : 0)
                                    .padding(-3.5)
                            }
                            .overlay(alignment: .topTrailing) {
                                if selected {
                                    StudioSelectionMark().offset(x: 5, y: -5)
                                }
                            }

                            Text(theme.name)
                                .font(.system(size: 11.5, weight: selected ? .semibold : .regular))
                                .foregroundStyle(selected ? ambient.accent : Color.secondary)
                                .lineLimit(1)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .modifier(StudioHoverLift())
                    .accessibilityLabel("配色：\(theme.name)")
                    .accessibilityAddTraits(selected ? .isSelected : [])
                    .help("使用「\(theme.name)」配色")
                }
            }
            .padding(.vertical, 4)
            .animation(ambient.animation(Theme.Motion.snappy), value: selectedTheme)
        }
    }

    private var backgroundSection: some View {
        StudioSection(title: "背景质感", systemImage: "square.stack.3d.up", detail: selectedBackground.title) {
            LazyVGrid(
                columns: Array(repeating: GridItem(.flexible(), spacing: 8), count: 4),
                spacing: 12
            ) {
                ForEach(ExcerptBackgroundStyle.allCases) { style in
                    let selected = selectedBackground == style
                    Button {
                        selectedBackground = style
                    } label: {
                        VStack(spacing: 5) {
                            GeometryReader { geo in
                                ExcerptCardBackground(theme: selectedTheme, style: style)
                                    .frame(width: 240, height: 240)
                                    .scaleEffect(geo.size.width / 240, anchor: .topLeading)
                                    .frame(width: geo.size.width, height: geo.size.height, alignment: .topLeading)
                            }
                            .aspectRatio(1, contentMode: .fit)
                            .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                            .overlay {
                                RoundedRectangle(cornerRadius: 10, style: .continuous)
                                    .strokeBorder(Color.primary.opacity(0.10), lineWidth: 0.5)
                            }
                            .overlay {
                                RoundedRectangle(cornerRadius: 13, style: .continuous)
                                    .strokeBorder(ambient.accent, lineWidth: selected ? 2.5 : 0)
                                    .padding(-3.5)
                            }
                            .overlay(alignment: .topTrailing) {
                                if selected {
                                    StudioSelectionMark().offset(x: 5, y: -5)
                                }
                            }

                            Text(style.title)
                                .font(.system(size: 11, weight: selected ? .semibold : .regular))
                                .foregroundStyle(selected ? ambient.accent : Color.secondary)
                                .lineLimit(1)
                                .minimumScaleFactor(0.9)
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .modifier(StudioHoverLift())
                    .accessibilityLabel("背景：\(style.title)")
                    .accessibilityAddTraits(selected ? .isSelected : [])
                    .help("使用「\(style.title)」背景")
                }
            }
            .padding(.vertical, 4)
            .animation(ambient.animation(Theme.Motion.snappy), value: selectedBackground)
        }
    }

    private var fontSection: some View {
        StudioSection(title: "字体", systemImage: "character", detail: selectedFont.displayName) {
            LazyVGrid(
                columns: [GridItem(.flexible(), spacing: 8), GridItem(.flexible(), spacing: 8)],
                spacing: 8
            ) {
                ForEach(ExcerptFontOption.presets) { option in
                    let selected = selectedFont == option
                    Button {
                        selectedFont = option
                    } label: {
                        VStack(alignment: .leading, spacing: 3) {
                            Text("山水清音 Aa")
                                .font(option.font(size: 17))
                                .foregroundStyle(selected ? ambient.accent : Color.primary)
                                .lineLimit(1)
                                .minimumScaleFactor(0.8)
                            Text(option.displayName)
                                .font(.system(size: 11.5))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                        .padding(.horizontal, 10)
                        .padding(.vertical, 8)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(
                            RoundedRectangle(cornerRadius: 10, style: .continuous)
                                .fill(selected ? ambient.accentSelectionFill : Color.primary.opacity(0.045))
                        )
                        .overlay(alignment: .topTrailing) {
                            if selected {
                                Image(systemName: "checkmark")
                                    .font(.system(size: 11, weight: .medium))
                                    .foregroundStyle(ambient.accent)
                                    .padding(7)
                                    .transition(.opacity)
                            }
                        }
                        .contentShape(Rectangle())
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel("字体：\(option.displayName)")
                    .accessibilityAddTraits(selected ? .isSelected : [])
                    .help("使用「\(option.displayName)」字体")
                }
            }
            .animation(ambient.animation(Theme.Motion.snappy), value: selectedFont)
        }
    }

    private var contentSection: some View {
        StudioSection(title: "内容", systemImage: "text.bubble") {
            Toggle(isOn: $showReaderNote.animation(studioSpring)) {
                VStack(alignment: .leading, spacing: 2) {
                    Text("包含阅读想法")
                        .font(.system(size: 13))
                    Text("在卡片中附上你的批注")
                        .font(.system(size: 11.5))
                        .foregroundStyle(.secondary)
                }
            }
            .toggleStyle(.switch)
            .help("在卡片中显示你的阅读想法")
        }
    }

    // MARK: - Actions

    @MainActor
    private func renderCardImage(scale: CGFloat = 3.0) -> NSImage? {
        let shadowed = cardView
            .shadow(color: .black.opacity(0.10), radius: 3, x: 0, y: 1)
            .shadow(color: .black.opacity(0.22), radius: 24, x: 0, y: 14)
        let exportView = shadowed
            .padding(48)
            .background(Color.clear)
        let renderer = ImageRenderer(content: exportView)
        renderer.scale = scale
        return renderer.nsImage
    }

    @MainActor
    private func presentSharePicker() {
        guard let image = renderCardImage(scale: 3.0) else {
            showStatus("渲染卡片失败", isError: true)
            return
        }
        guard let anchor = shareAnchor.view else { return }
        let picker = NSSharingServicePicker(items: [image])
        picker.show(relativeTo: anchor.bounds, of: anchor, preferredEdge: .minY)
    }

    private func copyText() {
        var lines: [String] = ["“\(excerpt)”"]
        if showReaderNote, let note = readerNote?.trimmingCharacters(in: .whitespacesAndNewlines), !note.isEmpty {
            lines.append("想法：\(note)")
        }
        let attribution = [bookTitle, author, chapter].filter { !$0.isEmpty }.joined(separator: " · ")
        if !attribution.isEmpty {
            lines.append("—— \(attribution)")
        }
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.setString(lines.joined(separator: "\n\n"), forType: .string)
        showStatus("已复制文本到剪贴板")
    }

    @MainActor
    private func copyImage() {
        guard let image = renderCardImage(scale: 3.0) else {
            showStatus("渲染卡片失败", isError: true)
            return
        }
        let pb = NSPasteboard.general
        pb.clearContents()
        pb.writeObjects([image])
        showStatus("已复制高清图片到剪贴板")
    }

    @MainActor
    private func savePNG() {
        guard let image = renderCardImage(scale: 3.0),
              let tiff = image.tiffRepresentation,
              let bitmap = NSBitmapImageRep(data: tiff),
              let pngData = bitmap.representation(using: .png, properties: [:])
        else {
            showStatus("渲染 PNG 失败", isError: true)
            return
        }

        let panel = NSSavePanel()
        panel.title = "保存摘录分享卡片"
        panel.allowedContentTypes = [.png]
        let safeTitle = bookTitle
            .replacingOccurrences(of: "/", with: "-")
            .replacingOccurrences(of: ":", with: "-")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        panel.nameFieldStringValue = "\(safeTitle.isEmpty ? "摘录" : safeTitle)-摘录卡片.png"
        panel.canCreateDirectories = true

        if panel.runModal() == .OK, let url = panel.url {
            do {
                try pngData.write(to: url, options: .atomic)
                showStatus("已保存 \(url.lastPathComponent)")
            } catch {
                showStatus("保存失败：\(error.localizedDescription)", isError: true)
            }
        }
    }

    private func showStatus(_ message: String, isError: Bool = false) {
        statusIsError = isError
        withAnimation(ambient.animation(Theme.Motion.snappy)) { statusBanner = message }
        Task { @MainActor in
            try? await Task.sleep(for: .seconds(2.6))
            if statusBanner == message {
                withAnimation(ambient.animation(Theme.Motion.smooth)) { statusBanner = nil }
            }
        }
    }
}

// MARK: - Private Hex Color Helper

private extension Color {
    init(shareHex hex: String) {
        let cleaned = hex.trimmingCharacters(in: CharacterSet.alphanumerics.inverted)
        var value: UInt64 = 0
        Scanner(string: cleaned).scanHexInt64(&value)
        let r, g, b, a: Double
        switch cleaned.count {
        case 6:
            r = Double((value >> 16) & 0xFF) / 255.0
            g = Double((value >> 8) & 0xFF) / 255.0
            b = Double(value & 0xFF) / 255.0
            a = 1.0
        case 8:
            a = Double((value >> 24) & 0xFF) / 255.0
            r = Double((value >> 16) & 0xFF) / 255.0
            g = Double((value >> 8) & 0xFF) / 255.0
            b = Double(value & 0xFF) / 255.0
        default:
            r = 0.96; g = 0.94; b = 0.90; a = 1.0
        }
        self.init(.sRGB, red: r, green: g, blue: b, opacity: a)
    }
}
