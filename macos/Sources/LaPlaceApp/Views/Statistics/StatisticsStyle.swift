import LaPlaceCore
import LaPlaceUI
import SwiftUI

// MARK: - Theme (palette on top of the DesignSystem; E-Ink / OLED / Dynamic Accent / Reduce Motion aware)

struct StatsTheme {
    var eInk: Bool
    var oled: Bool
    var still: Bool
    var isDark: Bool
    var accent: Color
    var accentPair: (Color, Color)

    init(ambient: DSAmbientValues) {
        self.eInk = ambient.eInk
        self.oled = ambient.oled
        self.still = ambient.still
        self.isDark = ambient.isDark
        self.accent = ambient.accent
        self.accentPair = ambient.accentPair
    }

    init(eInk: Bool, oled: Bool, still: Bool, isDark: Bool, accent: Color) {
        self.eInk = eInk
        self.oled = oled
        self.still = still
        self.isDark = isDark
        self.accent = eInk ? .primary : accent
        self.accentPair = eInk ? (.primary, .primary) : Theme.accentPair(for: accent, isDark: isDark)
    }

    /// Springs; collapse to `nil` for E-Ink / Reduce Motion (no animation at all).
    var smooth: Animation? { still ? nil : Theme.Motion.smooth }
    var snappy: Animation? { still ? nil : Theme.Motion.snappy }

    private func mono(_ colors: [Color]) -> [Color] {
        eInk ? [.primary, .primary.opacity(0.7)] : colors
    }

    // Dynamic accent & semantic gradient families (zero hardcoded indigo/violet leaks).
    var ink: [Color] {
        if eInk { return [.primary, .primary.opacity(0.7)] }
        return [accentPair.0, accentPair.1]
    }
    var ember: [Color] { mono([Theme.warning, Theme.danger]) }
    var meadow: [Color] { mono([Theme.success, Theme.Highlight.green.color]) }
    var ocean: [Color] { mono([Theme.info, Theme.Highlight.blue.color]) }
    var amber: [Color] { mono([Theme.warning, Theme.Highlight.yellow.color.mix(with: Theme.danger, by: 0.35)]) }
    var plum: [Color] { ink }

    func gradient(_ colors: [Color], vertical: Bool = false) -> LinearGradient {
        LinearGradient(
            colors: colors,
            startPoint: vertical ? .top : .topLeading,
            endPoint: vertical ? .bottom : .bottomTrailing
        )
    }

    var inkGradient: LinearGradient { gradient(ink) }

    func tint(for family: DashboardTileKindStyle) -> [Color] {
        switch family {
        case .ink: return ink
        case .ember: return ember
        case .meadow: return meadow
        case .ocean: return ocean
        case .amber: return amber
        case .plum: return plum
        }
    }
}

enum DashboardTileKindStyle { case ink, ember, meadow, ocean, amber, plum }

@propertyWrapper
struct StatsThemed: DynamicProperty {
    @DSAmbient private var ambient

    var wrappedValue: StatsTheme {
        StatsTheme(ambient: ambient)
    }
}

// MARK: - Card chrome

struct StatsCardModifier: ViewModifier {
    var radius: CGFloat
    var padding: CGFloat
    var hovering: Bool
    var tintWash: Color?

    @StatsThemed private var theme
    @DSAmbient private var ambient

    func body(content: Content) -> some View {
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        content
            .padding(padding)
            .background {
                ZStack {
                    shape.fill(ambient.surface(.raised))
                    if let tintWash, !ambient.eInk {
                        shape.fill(
                            LinearGradient(
                                colors: [tintWash.opacity(ambient.isDark ? 0.16 : 0.10), tintWash.opacity(0)],
                                startPoint: .topLeading,
                                endPoint: .bottomTrailing
                            )
                        )
                    }
                }
            }
            .overlay { shape.strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth) }
            .overlay {
                if ambient.isDark && !ambient.eInk {
                    shape.strokeBorder(
                        LinearGradient(colors: [Color.primary.opacity(0.08), .clear], startPoint: .top, endPoint: .center),
                        lineWidth: 0.5
                    )
                }
            }
            .dsShadow(hovering ? Theme.Shadow.raised : Theme.Shadow.card)
            .animation(theme.snappy, value: hovering)
    }
}

extension View {
    func statsCard(radius: CGFloat = Theme.Radius.card, padding: CGFloat = Theme.Space.l, hovering: Bool = false, tintWash: Color? = nil) -> some View {
        modifier(StatsCardModifier(radius: radius, padding: padding, hovering: hovering, tintWash: tintWash))
    }
}

// MARK: - Segmented control (sliding thumb, no divider lines)

struct StatsSegmentedControl<Value: Hashable>: View {
    struct Option: Identifiable {
        let value: Value
        let title: String
        var id: Value { value }
    }

    let options: [Option]
    @Binding var selection: Value
    var accessibilityName: String = ""

    @StatsThemed private var theme
    @DSAmbient private var ambient
    @Namespace private var thumbNS

    var body: some View {
        HStack(spacing: 2) {
            ForEach(options) { option in
                let selected = option.value == selection
                Button {
                    withAnimation(theme.snappy) { selection = option.value }
                } label: {
                    Text(option.title)
                        .font(.system(size: 13, weight: selected ? .semibold : .medium))
                        .foregroundStyle(selected ? selectedForeground : Color.secondary)
                        .lineLimit(1)
                        .fixedSize(horizontal: true, vertical: false)
                        .padding(.horizontal, 14)
                        .frame(minHeight: 28)
                        .background {
                            if selected {
                                Capsule(style: .continuous)
                                    .fill(thumbFill)
                                    .dsShadow(Theme.Shadow.hairline)
                                    .matchedGeometryEffect(id: "thumb", in: thumbNS)
                            }
                        }
                        .contentShape(Capsule(style: .continuous))
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .fixedSize(horizontal: true, vertical: false)
        .padding(3)
        .background(Capsule(style: .continuous).fill(ambient.surface(.inset)))
        .overlay {
            if theme.eInk {
                Capsule(style: .continuous).strokeBorder(ambient.hairline, lineWidth: ambient.hairlineWidth)
            }
        }
        .padding(1)
        .accessibilityElement(children: .contain)
        .accessibilityLabel(accessibilityName)
    }

    private var selectedForeground: Color {
        theme.eInk ? ambient.surface(.canvas) : ambient.accent
    }

    private var thumbFill: Color {
        if theme.eInk { return Color.primary }
        return ambient.accentSelectionFill
    }
}

// MARK: - Small building blocks

/// Builds a big-number + small-unit duration, e.g. "12 小时 34 分".
/// Applies `numberStyle` exclusively to the numerals so units stay calmly in `.secondary`.
func statsDurationText(
    _ seconds: Int,
    big: Font,
    small: Font,
    numberStyle: AnyShapeStyle = AnyShapeStyle(Color.primary)
) -> Text {
    let clamped = max(0, seconds)
    let h = clamped / 3600
    let m = (clamped % 3600) / 60
    let unit: (String) -> Text = {
        Text($0)
            .font(small)
            .fontWeight(.semibold)
            .foregroundStyle(.secondary)
    }
    let num: (Int) -> Text = {
        Text("\($0)")
            .font(big)
            .monospacedDigit()
            .foregroundStyle(numberStyle)
    }
    if h > 0 {
        return Text("\(num(h))\(unit(" 小时 "))\(num(m))\(unit(" 分"))")
    }
    if m > 0 || clamped == 0 {
        return Text("\(num(m))\(unit(" 分钟"))")
    }
    return Text("\(num(clamped))\(unit(" 秒"))")
}

func statsRounded(_ size: CGFloat, _ weight: Font.Weight = .bold) -> Font {
    .system(size: size, weight: weight, design: .rounded)
}

struct StatsDeltaChip: View {
    let percentage: Double
    var suffix: String = "较上期"
    @StatsThemed private var theme

    var body: some View {
        let positive = percentage >= 0
        let color: Color = theme.eInk ? .primary : (positive ? .green : .orange)
        HStack(spacing: 4) {
            Image(systemName: positive ? "arrow.up.right" : "arrow.down.right")
                .font(.system(size: 11, weight: .bold))
            Text(String(format: "%@%.0f%%", positive ? "+" : "−", abs(percentage)))
                .font(statsRounded(12, .bold))
                .monospacedDigit()
            Text(suffix)
                .font(.system(size: 12, weight: .medium))
                .foregroundStyle(.secondary)
        }
        .foregroundStyle(color)
        .padding(.horizontal, 10)
        .frame(minHeight: 24)
        .background(Capsule(style: .continuous).fill(color.opacity(theme.eInk ? 0 : 0.14)))
        .overlay {
            if theme.eInk { Capsule(style: .continuous).strokeBorder(Color.primary.opacity(0.6), lineWidth: 0.75) }
        }
        .accessibilityElement(children: .combine)
    }
}

struct StatsEmptyState: View {
    let systemImage: String
    let title: String
    var message: String? = nil
    var compact: Bool = false

    var body: some View {
        VStack(spacing: compact ? 6 : 10) {
            Image(systemName: systemImage)
                .font(.system(size: compact ? 20 : 28, weight: .medium))
                .foregroundStyle(.tertiary)
                .symbolRenderingMode(.hierarchical)
            Text(title)
                .font(.system(size: compact ? 12 : 14, weight: .semibold))
                .foregroundStyle(.secondary)
            if let message {
                Text(message)
                    .font(.system(size: 12))
                    .foregroundStyle(.tertiary)
                    .multilineTextAlignment(.center)
            }
        }
        .frame(maxWidth: .infinity)
        .padding(compact ? 8 : 20)
        .accessibilityElement(children: .combine)
    }
}

// MARK: - Progress rings

struct StatsRing: View {
    var progress: Double
    var lineWidth: CGFloat
    var colors: [Color]

    @StatsThemed private var theme
    @State private var shown: Double = 0

    var body: some View {
        let p = min(max(progress.isFinite ? progress : 0, 0), 1)
        ZStack {
            Circle().stroke(Color.primary.opacity(theme.eInk ? 0.12 : 0.08), lineWidth: lineWidth)
            if shown > 0.004 {
                Circle()
                    .trim(from: 0, to: shown)
                    .stroke(
                        AngularGradient(
                            gradient: Gradient(colors: colors),
                            center: .center,
                            startAngle: .degrees(0),
                            endAngle: .degrees(360 * max(shown, 0.05))
                        ),
                        style: StrokeStyle(lineWidth: lineWidth, lineCap: .round)
                    )
                    .rotationEffect(.degrees(-90))
            }
        }
        .onAppear { update(p) }
        .onChange(of: p) { _, new in update(new) }
    }

    private func update(_ p: Double) {
        if theme.still {
            shown = p
        } else {
            withAnimation(.smooth(duration: 0.9)) { shown = p }
        }
    }
}

// MARK: - Bento layout

struct BentoSpan: Equatable {
    var cols: Int
    var rows: Int
}

private struct BentoSpanKey: LayoutValueKey {
    static let defaultValue = BentoSpan(cols: 1, rows: 1)
}

extension View {
    func bentoSpan(_ span: BentoSpan) -> some View {
        layoutValue(key: BentoSpanKey.self, value: span)
    }
}

extension DashboardTileKind {
    var bentoSpan: BentoSpan {
        switch self {
        case .totalTime, .booksTotal, .readingDaysTotal, .notesTotal, .readingStreak, .completionProgress:
            return BentoSpan(cols: 1, rows: 1)
        case .libraryTotals, .periodSummary, .readingDurationLast7, .readingDurationLast30, .topBook, .continueReading:
            return BentoSpan(cols: 2, rows: 1)
        case .randomHighlight:
            return BentoSpan(cols: 2, rows: 2)
        }
    }

    var styleFamily: DashboardTileKindStyle {
        switch self {
        case .totalTime, .periodSummary, .readingDurationLast7, .readingDurationLast30, .continueReading, .randomHighlight, .completionProgress, .booksTotal, .libraryTotals:
            return .ink
        case .readingDaysTotal:
            return .ocean
        case .notesTotal, .topBook:
            return .amber
        case .readingStreak:
            return .ember
        }
    }
}

/// Dense-packing bento grid: 2 or 4 unit columns, tiles span 1×1 / 2×1 / 2×2.
/// Prefers even columns for 2-column tiles so 1×1 and 2×2 tiles pack without gaps.
struct BentoLayout: Layout {
    var gap: CGFloat = 16
    var minCell: CGFloat = 152

    private func columns(for width: CGFloat) -> Int {
        let raw = Int(((width + gap) / (minCell + gap)).rounded(.down))
        let even = raw - (raw % 2)
        return min(4, max(2, even))
    }

    private func arrange(width: CGFloat, subviews: Subviews) -> (frames: [CGRect], height: CGFloat) {
        let cols = columns(for: width)
        let cellW = (width - gap * CGFloat(cols - 1)) / CGFloat(cols)
        let cellH = min(180, max(142, cellW * 0.88))
        var occupied: [[Bool]] = []

        func isFree(_ r: Int, _ c: Int, _ span: BentoSpan) -> Bool {
            for rr in r..<(r + span.rows) {
                if rr >= occupied.count { continue }
                for cc in c..<(c + span.cols) where occupied[rr][cc] { return false }
            }
            return true
        }

        var frames: [CGRect] = []
        for sub in subviews {
            var span = sub[BentoSpanKey.self]
            span.cols = min(span.cols, cols)
            var placed = false
            var r = 0
            // Prefer even columns first for multi-column spans so 4-col layouts avoid split 1-col holes.
            let candidateCols: [Int] = {
                let all = Array(0...(cols - span.cols))
                guard span.cols >= 2 else { return all }
                return all.filter { $0 % 2 == 0 } + all.filter { $0 % 2 != 0 }
            }()
            while !placed {
                while occupied.count < r + span.rows { occupied.append(Array(repeating: false, count: cols)) }
                for c in candidateCols where isFree(r, c, span) {
                    for rr in r..<(r + span.rows) { for cc in c..<(c + span.cols) { occupied[rr][cc] = true } }
                    frames.append(CGRect(
                        x: CGFloat(c) * (cellW + gap),
                        y: CGFloat(r) * (cellH + gap),
                        width: CGFloat(span.cols) * cellW + CGFloat(span.cols - 1) * gap,
                        height: CGFloat(span.rows) * cellH + CGFloat(span.rows - 1) * gap
                    ))
                    placed = true
                    break
                }
                r += 1
            }
        }
        let usedRows = occupied.lastIndex(where: { $0.contains(true) }).map { $0 + 1 } ?? 0
        let height = usedRows == 0 ? 0 : CGFloat(usedRows) * cellH + CGFloat(usedRows - 1) * gap
        return (frames, height)
    }

    func sizeThatFits(proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) -> CGSize {
        let width = proposal.width ?? 640
        let result = arrange(width: width, subviews: subviews)
        return CGSize(width: width, height: result.height)
    }

    func placeSubviews(in bounds: CGRect, proposal: ProposedViewSize, subviews: Subviews, cache: inout ()) {
        let result = arrange(width: bounds.width, subviews: subviews)
        for (index, sub) in subviews.enumerated() where index < result.frames.count {
            let f = result.frames[index]
            sub.place(
                at: CGPoint(x: bounds.minX + f.minX, y: bounds.minY + f.minY),
                anchor: .topLeading,
                proposal: ProposedViewSize(width: f.width, height: f.height)
            )
        }
    }
}

// MARK: - Date helpers

enum StatsDateText {
    private static let weekdays = ["周日", "周一", "周二", "周三", "周四", "周五", "周六"]

    static func weekday(_ date: Date) -> String {
        weekdays[(Calendar.current.component(.weekday, from: date) + 6) % 7]
    }

    /// "12月3日 周三" from a `YYYY-MM-DD` string.
    static func monthDayWeekday(_ dateString: String) -> String {
        guard let d = ReadingTime.parseDate(dateString) else { return dateString }
        let c = Calendar.current
        return "\(c.component(.month, from: d))月\(c.component(.day, from: d))日 \(weekday(d))"
    }

    static func monthDay(_ date: Date) -> String {
        let c = Calendar.current
        return "\(c.component(.month, from: date))月\(c.component(.day, from: date))日"
    }

    static func monthDay(_ dateString: String) -> String {
        guard let d = ReadingTime.parseDate(dateString) else { return dateString }
        return monthDay(d)
    }
}

// MARK: - Chart helpers

enum StatsAxisFormat {
    static func minutes(_ mins: Double) -> String {
        if mins <= 0 { return "0" }
        if mins >= 60 {
            let hours = mins / 60
            let roundedHalf = (hours * 2).rounded() / 2
            if abs(hours - hours.rounded()) < 0.05 {
                return "\(Int(hours.rounded()))小时"
            }
            return String(format: "%.1f小时", roundedHalf)
        }
        return "\(Int(mins.rounded()))分"
    }

    /// Computes clean, human-readable Y-axis upper bound and tick positions (in minutes).
    static func niceScale(maxMinutes: Double) -> (upper: Double, ticks: [Double]) {
        let target = max(30.0, maxMinutes * 1.15)
        let steps: [Double] = [10, 15, 20, 30, 60, 90, 120, 180, 240, 300, 600, 900, 1200, 1800, 3600]
        let step = steps.first(where: { $0 * 4 >= target }) ?? ceil(target / 4.0 / 60.0) * 60.0
        let count = max(3, min(4, Int(ceil(target / step))))
        let upper = step * Double(count)
        let ticks = (0...count).map { Double($0) * step }
        return (upper, ticks)
    }
}

/// Floating Liquid Glass popover shown next to a chart rule mark.
struct StatsAnnotationCard: View {
    let title: String
    let seconds: Int
    @StatsThemed private var theme
    @DSAmbient private var ambient

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(title)
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(.secondary)
            statsDurationText(
                seconds,
                big: statsRounded(15),
                small: .system(size: 11),
                numberStyle: ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(theme.inkGradient)
            )
            .lineLimit(1)
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .dsGlassRounded(radius: Theme.Radius.chip + 2)
        .fixedSize()
    }
}
