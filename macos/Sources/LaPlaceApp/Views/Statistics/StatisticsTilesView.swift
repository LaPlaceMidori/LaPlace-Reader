import Charts
import LaPlaceCore
import LaPlaceEngine
import LaPlaceUI
import SwiftUI

/// Snapshot of computed reading metrics feeding all 13 dashboard tiles and detail sheets.
public struct StatisticsMetricsSnapshot: Sendable {
    public var totalReadingSeconds: Int = 0
    public var currentPeriodSeconds: Int = 0
    public var previousPeriodSeconds: Int = 0
    public var streakInfo: ReadingStreakInfo = ReadingStreakInfo()
    public var totalNotesCount: Int = 0
    public var last7Days: [DailyReadingTotal] = []
    public var last30Days: [DailyReadingTotal] = []
    public var topBook: BookReadingSummary?
    public var continueReadingBook: Book?
    public var randomHighlight: (note: BookNote, book: Book)?
    public var finishedBooksCount: Int = 0
    public var readingBooksCount: Int = 0
    public var unreadBooksCount: Int = 0
    public var totalBooksCount: Int = 0
    public var averageProgress: Double = 0

    /// Safe percentage delta vs previous period (guards against 0 division!).
    public var periodChangePercentage: Double? {
        guard previousPeriodSeconds > 0 else { return nil }
        return (Double(currentPeriodSeconds - previousPeriodSeconds) / Double(previousPeriodSeconds)) * 100.0
    }

    /// Finished / total, 0 when the library is empty.
    var completionRatio: Double {
        totalBooksCount > 0 ? Double(finishedBooksCount) / Double(totalBooksCount) : 0
    }
}

public extension DashboardTileKind {
    var tileTitle: String {
        switch self {
        case .totalTime: return "累计阅读时长"
        case .libraryTotals: return "书库概览"
        case .periodSummary: return "周期对比"
        case .booksTotal: return "藏书总数"
        case .readingDaysTotal: return "阅读天数"
        case .notesTotal: return "笔记批注"
        case .readingStreak: return "连续阅读"
        case .randomHighlight: return "随机书摘"
        case .readingDurationLast7: return "近 7 天趋势"
        case .readingDurationLast30: return "近 30 天趋势"
        case .completionProgress: return "完读进度"
        case .topBook: return "阅读最久"
        case .continueReading: return "继续阅读"
        }
    }

    var systemImage: String {
        switch self {
        case .totalTime: return "clock"
        case .libraryTotals: return "books.vertical"
        case .periodSummary: return "chart.line.uptrend.xyaxis"
        case .booksTotal: return "book.closed"
        case .readingDaysTotal: return "calendar"
        case .notesTotal: return "highlighter"
        case .readingStreak: return "flame"
        case .randomHighlight: return "quote.bubble"
        case .readingDurationLast7: return "chart.bar"
        case .readingDurationLast30: return "chart.xyaxis.line"
        case .completionProgress: return "checkmark.circle"
        case .topBook: return "crown"
        case .continueReading: return "book"
        }
    }
}

// MARK: - Small shared pieces

/// 7-day activity dots (oldest → today).
private struct StatsStreakDots: View {
    let days: [DailyReadingTotal]
    let colors: [Color]
    @StatsThemed private var theme

    var body: some View {
        HStack(spacing: 5) {
            ForEach(Array(days.enumerated()), id: \.offset) { idx, day in
                let active = day.seconds > 0
                let isToday = idx == days.count - 1
                Circle()
                    .fill(active ? AnyShapeStyle(theme.gradient(colors, vertical: true)) : AnyShapeStyle(Color.primary.opacity(0.10)))
                    .frame(width: 11, height: 11)
                    .overlay {
                        if isToday && !active {
                            Circle().strokeBorder(Color.primary.opacity(0.4), lineWidth: 1)
                        }
                    }
            }
        }
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("近 7 天中有 \(days.filter { $0.seconds > 0 }.count) 天阅读")
    }
}

/// Proportional stacked capsule (在读 / 读完 / 未读).
private struct StatsStackedBar: View {
    struct Segment: Identifiable {
        let id: String
        let value: Int
        let color: Color
    }
    let segments: [Segment]

    var body: some View {
        GeometryReader { geo in
            let total = max(1, segments.reduce(0) { $0 + $1.value })
            let gap: CGFloat = 3
            let visible = segments.filter { $0.value > 0 }
            let usable = geo.size.width - gap * CGFloat(max(0, visible.count - 1))
            HStack(spacing: gap) {
                if visible.isEmpty {
                    Capsule(style: .continuous).fill(Color.primary.opacity(0.08))
                }
                ForEach(visible) { seg in
                    Capsule(style: .continuous)
                        .fill(seg.color)
                        .frame(width: max(8, usable * CGFloat(seg.value) / CGFloat(total)))
                }
            }
        }
        .frame(height: 8)
        .accessibilityHidden(true)
    }
}

private struct StatsLegendDot: View {
    let color: Color
    let label: String
    let value: Int

    var body: some View {
        HStack(spacing: 5) {
            Circle().fill(color).frame(width: 7, height: 7)
            Text(label)
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
            Text("\(value)")
                .font(statsRounded(12, .bold))
                .monospacedDigit()
        }
        .accessibilityElement(children: .combine)
    }
}

private struct WiggleModifier: ViewModifier {
    let active: Bool
    let seed: Double
    @State private var phase = false

    func body(content: Content) -> some View {
        content
            .rotationEffect(.degrees(active ? (phase ? 0.55 : 0) : 0))
            .animation(
                active ? .easeInOut(duration: 0.12 + seed * 0.03).repeatForever(autoreverses: true) : .smooth(duration: 0.2),
                value: phase
            )
            .onChange(of: active, initial: true) { _, isActive in phase = isActive }
    }
}

// MARK: - Tile card

/// Renders one of the 13 Statistics Dashboard tiles as a bento card.
public struct DashboardTileCardView: View {
    public let tile: DashboardTileKind
    public let metrics: StatisticsMetricsSnapshot
    public let storage: AppStoragePaths
    public let coverCacheBuster: Int
    public let eInkMode: Bool
    public let oledDark: Bool
    public let isEditing: Bool
    public let canMoveUp: Bool
    public let canMoveDown: Bool
    public let onMoveUp: () -> Void
    public let onMoveDown: () -> Void
    public let onRemove: () -> Void
    public let onRefreshHighlight: () -> Void
    public let onOpenBook: (Book, BookLocation?) -> Void
    public let onOpenDetail: () -> Void

    @StatsThemed private var theme
    @DSAmbient private var ambient
    @State private var hovering = false

    private var family: [Color] { theme.tint(for: tile.styleFamily) }
    private var tint: Color { family[0] }
    private var radius: CGFloat { Theme.Radius.card }

    public var body: some View {
        VStack(alignment: .leading, spacing: 10) {
            header
            tileBody
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .statsCard(
            radius: radius,
            padding: Theme.Space.l,
            hovering: hovering && !isEditing,
            tintWash: (tile == .randomHighlight || tile == .readingStreak) ? family[0] : nil
        )
        .overlay {
            if isEditing {
                RoundedRectangle(cornerRadius: radius, style: .continuous)
                    .strokeBorder(
                        ambient.eInk ? Color.primary : theme.ink[0].opacity(0.55),
                        style: StrokeStyle(lineWidth: 1.5, dash: [6, 4])
                    )
                    .allowsHitTesting(false)
            }
        }
        .overlay(alignment: .topLeading) {
            if isEditing {
                Button(action: onRemove) {
                    Image(systemName: "minus")
                        .font(.system(size: 11, weight: .heavy))
                        .foregroundStyle(ambient.eInk ? ambient.surface(.canvas) : (ambient.isDark ? Color.primary : ambient.surface(.raised)))
                        .frame(width: 22, height: 22)
                        .background(Circle().fill(ambient.eInk ? Color.primary : Theme.danger))
                        .overlay(Circle().strokeBorder(ambient.surface(.raised), lineWidth: 2))
                        .frame(width: 28, height: 28)
                        .contentShape(Circle())
                }
                .buttonStyle(.plain)
                .offset(x: -10, y: -10)
                .help("从看板移除「\(tile.tileTitle)」")
                .accessibilityLabel("移除「\(tile.tileTitle)」")
                .transition(.scale.combined(with: .opacity))
            }
        }
        .contentShape(RoundedRectangle(cornerRadius: radius, style: .continuous))
        .onHover { hovering = $0 }
        .modifier(WiggleModifier(active: isEditing && !theme.still, seed: Double(abs(tile.rawValue.hashValue % 5))))
        .onTapGesture {
            guard !isEditing else { return }
            if tile == .continueReading, let book = metrics.continueReadingBook {
                onOpenBook(book, BookLocation.decode(from: book.lastReadPosition))
            } else {
                onOpenDetail()
            }
        }
        .contextMenu {
            if isEditing {
                Button("前移", systemImage: "arrow.backward", action: onMoveUp).disabled(!canMoveUp)
                Button("后移", systemImage: "arrow.forward", action: onMoveDown).disabled(!canMoveDown)
                Divider()
                Button("移除", systemImage: "minus.circle", role: .destructive, action: onRemove)
            } else {
                Button("查看详情", systemImage: "chart.bar.doc.horizontal", action: onOpenDetail)
                if tile == .randomHighlight {
                    Button("换一条书摘", systemImage: "arrow.clockwise", action: onRefreshHighlight)
                }
            }
        }
        .accessibilityElement(children: .contain)
        .accessibilityLabel(tile.tileTitle)
        .accessibilityAddTraits(.isButton)
    }

    // MARK: Header

    private var header: some View {
        HStack(spacing: 6) {
            Image(systemName: tile.systemImage)
                .font(.system(size: 13, weight: .medium))
                .symbolRenderingMode(.hierarchical)
                .foregroundStyle(ambient.tint(tint))
            Text(tile.tileTitle)
                .font(.system(size: 12, weight: .semibold))
                .foregroundStyle(ambient.eInk ? Color.primary : tint)
                .lineLimit(1)
            Spacer(minLength: 4)

            if isEditing {
                HStack(spacing: 2) {
                    Button(action: onMoveUp) {
                        Image(systemName: "chevron.left")
                    }
                    .buttonStyle(.dsQuietIcon)
                    .disabled(!canMoveUp)
                    .help("前移「\(tile.tileTitle)」")
                    .accessibilityLabel("前移「\(tile.tileTitle)」")

                    Button(action: onMoveDown) {
                        Image(systemName: "chevron.right")
                    }
                    .buttonStyle(.dsQuietIcon)
                    .disabled(!canMoveDown)
                    .help("后移「\(tile.tileTitle)」")
                    .accessibilityLabel("后移「\(tile.tileTitle)」")
                }
                .padding(.vertical, -6)
            } else if tile == .randomHighlight {
                Button(action: onRefreshHighlight) {
                    Image(systemName: "arrow.clockwise")
                }
                .buttonStyle(.dsQuietIcon)
                .help("换一条书摘")
                .accessibilityLabel("换一条书摘")
                .padding(.vertical, -6)
            } else {
                Image(systemName: "chevron.right")
                    .font(.system(size: 11, weight: .bold))
                    .foregroundStyle(.tertiary)
                    .opacity(hovering ? 1 : 0)
                    .offset(x: hovering ? 0 : -3)
                    .animation(theme.snappy, value: hovering)
                    .accessibilityHidden(true)
            }
        }
        .frame(minHeight: 16)
    }

    // MARK: Number helpers

    private func bigNumber(_ value: Int, unit: String? = nil, size: CGFloat = 40) -> some View {
        let num = Text("\(value)")
            .font(statsRounded(size))
            .monospacedDigit()
            .foregroundStyle(valueStyle)
        let text: Text = unit.map {
            let suffix = Text(" \($0)")
                .font(.system(size: 13, weight: .semibold))
                .foregroundStyle(.secondary)
            return Text("\(num)\(suffix)")
        } ?? num
        return text
            .contentTransition(.numericText(value: Double(value)))
            .animation(theme.smooth, value: value)
            .lineLimit(1)
            .minimumScaleFactor(0.6)
    }

    private var valueStyle: AnyShapeStyle {
        ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(theme.gradient(family))
    }

    private func caption(_ text: String) -> some View {
        Text(text)
            .font(.system(size: 12))
            .foregroundStyle(.secondary)
            .lineLimit(1)
    }

    private func duration(_ seconds: Int, size: CGFloat) -> some View {
        statsDurationText(seconds, big: statsRounded(size), small: .system(size: 12), numberStyle: valueStyle)
            .contentTransition(.numericText(value: Double(seconds)))
            .animation(theme.smooth, value: seconds)
            .lineLimit(1)
            .minimumScaleFactor(0.6)
    }

    // MARK: Bodies

    @ViewBuilder
    private var tileBody: some View {
        switch tile {
        case .totalTime:
            VStack(alignment: .leading, spacing: 6) {
                duration(metrics.totalReadingSeconds, size: 32)
                let avgPerDay = metrics.streakInfo.totalReadingDays > 0
                    ? metrics.totalReadingSeconds / metrics.streakInfo.totalReadingDays
                    : 0
                Spacer(minLength: 0)
                caption("日均 \(UIFormatters.formatDuration(avgPerDay))")
            }

        case .libraryTotals:
            VStack(alignment: .leading, spacing: 10) {
                bigNumber(metrics.totalBooksCount, unit: "本藏书", size: 32)
                Spacer(minLength: 0)
                StatsStackedBar(segments: [
                    .init(id: "reading", value: metrics.readingBooksCount, color: ambient.accent),
                    .init(id: "finished", value: metrics.finishedBooksCount, color: ambient.tint(theme.ocean[0]).opacity(ambient.eInk ? 0.55 : 1)),
                    .init(id: "unread", value: metrics.unreadBooksCount, color: Color.primary.opacity(0.16))
                ])
                HStack(spacing: 14) {
                    StatsLegendDot(color: ambient.accent, label: "在读", value: metrics.readingBooksCount)
                    StatsLegendDot(color: ambient.tint(theme.ocean[0]).opacity(ambient.eInk ? 0.55 : 1), label: "读完", value: metrics.finishedBooksCount)
                    StatsLegendDot(color: Color.primary.opacity(0.3), label: "未读", value: metrics.unreadBooksCount)
                }
            }

        case .periodSummary:
            let cur = metrics.currentPeriodSeconds
            let prev = metrics.previousPeriodSeconds
            let peak = Double(max(1, cur, prev))
            HStack(alignment: .bottom, spacing: Theme.Space.l) {
                VStack(alignment: .leading, spacing: 6) {
                    duration(cur, size: 30)
                    Spacer(minLength: 0)
                    if let pct = metrics.periodChangePercentage {
                        StatsDeltaChip(percentage: pct)
                    } else if cur > 0 {
                        caption("上期无记录 · 新起点")
                    } else {
                        caption("本周期暂无阅读记录")
                    }
                }
                VStack(alignment: .leading, spacing: 10) {
                    compareRow(label: "本期", seconds: cur, ratio: Double(cur) / peak, colors: family)
                    compareRow(label: "上期", seconds: prev, ratio: Double(prev) / peak, colors: [Color.primary.opacity(0.3), Color.primary.opacity(0.3)])
                }
                .frame(maxWidth: 150)
            }

        case .booksTotal:
            VStack(alignment: .leading, spacing: 4) {
                bigNumber(metrics.totalBooksCount, unit: "本")
                Spacer(minLength: 0)
                caption("读完 \(metrics.finishedBooksCount) · 在读 \(metrics.readingBooksCount)")
            }

        case .readingDaysTotal:
            VStack(alignment: .leading, spacing: 4) {
                bigNumber(metrics.streakInfo.totalReadingDays, unit: "天")
                Spacer(minLength: 0)
                caption("最长连续 \(metrics.streakInfo.longestStreakDays) 天")
            }

        case .notesTotal:
            VStack(alignment: .leading, spacing: 4) {
                bigNumber(metrics.totalNotesCount, unit: "条")
                Spacer(minLength: 0)
                caption("高亮、下划线与想法")
            }

        case .readingStreak:
            let isBest = metrics.streakInfo.currentStreakDays > 0
                && metrics.streakInfo.currentStreakDays >= metrics.streakInfo.longestStreakDays
            VStack(alignment: .leading, spacing: 6) {
                HStack(alignment: .firstTextBaseline, spacing: 6) {
                    bigNumber(metrics.streakInfo.currentStreakDays, unit: "天")
                    if isBest {
                        TintedChip("新纪录", tint: family[0], compact: true)
                    }
                }
                Spacer(minLength: 0)
                StatsStreakDots(days: metrics.last7Days, colors: family)
                caption("历史最佳 \(metrics.streakInfo.longestStreakDays) 天")
            }

        case .randomHighlight:
            highlightBody

        case .readingDurationLast7:
            trendBody(points: metrics.last7Days, bars: true)

        case .readingDurationLast30:
            trendBody(points: metrics.last30Days, bars: false)

        case .completionProgress:
            VStack(alignment: .leading, spacing: 6) {
                ZStack {
                    StatsRing(progress: metrics.completionRatio, lineWidth: 9, colors: family)
                    Text(UIFormatters.formatPercentage(metrics.completionRatio))
                        .font(statsRounded(15))
                        .monospacedDigit()
                        .contentTransition(.numericText(value: metrics.completionRatio))
                }
                .frame(width: 68, height: 68)
                Spacer(minLength: 0)
                caption("\(metrics.finishedBooksCount) / \(metrics.totalBooksCount) 本读完")
            }

        case .topBook:
            topBookBody

        case .continueReading:
            continueBody
        }
    }

    private func compareRow(label: String, seconds: Int, ratio: Double, colors: [Color]) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            HStack {
                Text(label)
                    .font(.system(size: 11, weight: .medium))
                    .foregroundStyle(.secondary)
                Spacer()
                Text(UIFormatters.formatDuration(seconds))
                    .font(statsRounded(11, .semibold))
                    .monospacedDigit()
                    .foregroundStyle(.secondary)
            }
            GeometryReader { geo in
                ZStack(alignment: .leading) {
                    Capsule(style: .continuous).fill(Color.primary.opacity(0.07))
                    Capsule(style: .continuous)
                        .fill(ambient.eInk ? AnyShapeStyle(Color.primary.opacity(label == "本期" ? 1 : 0.4)) : AnyShapeStyle(theme.gradient(colors)))
                        .frame(width: seconds > 0 ? max(6, geo.size.width * ratio) : 0)
                }
            }
            .frame(height: 6)
            .animation(theme.smooth, value: ratio)
        }
        .accessibilityElement(children: .combine)
    }

    // MARK: Highlight

    @ViewBuilder
    private var highlightBody: some View {
        if let pair = metrics.randomHighlight {
            VStack(alignment: .leading, spacing: 12) {
                Image(systemName: "quote.opening")
                    .font(.system(size: 24, weight: .bold))
                    .foregroundStyle(valueStyle)
                    .accessibilityHidden(true)
                Text(pair.note.content)
                    .font(Theme.Typography.serif(16, weight: .regular))
                    .lineSpacing(6)
                    .foregroundStyle(.primary)
                    .lineLimit(7)
                    .multilineTextAlignment(.leading)
                    .frame(maxWidth: .infinity, alignment: .leading)
                Spacer(minLength: 0)
                HStack(spacing: 8) {
                    Capsule(style: .continuous)
                        .fill(ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(theme.gradient(family, vertical: true)))
                        .frame(width: 3, height: 28)
                    VStack(alignment: .leading, spacing: 1) {
                        Text("《\(pair.book.title)》")
                            .font(Theme.Typography.serif(13))
                            .lineLimit(1)
                        if !pair.note.chapter.isEmpty {
                            Text(pair.note.chapter)
                                .font(.system(size: 11))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                }
            }
        } else {
            StatsEmptyState(systemImage: "quote.bubble", title: "还没有书摘", message: "阅读时划选文字即可添加", compact: true)
        }
    }

    // MARK: Trend

    private func trendBody(points: [DailyReadingTotal], bars: Bool) -> some View {
        let totalSecs = points.reduce(0) { $0 + $1.seconds }
        let maxMinutes = max(1.0, Double(points.map(\.seconds).max() ?? 0) / 60.0)
        let upper = maxMinutes * 1.12
        return VStack(alignment: .leading, spacing: 8) {
            duration(totalSecs, size: 24)
            if bars {
                Chart(Array(points.enumerated()), id: \.element.dateString) { idx, item in
                    let minutes = Double(item.seconds) / 60.0
                    let isLatest = idx == points.count - 1
                    if item.seconds > 0 {
                        BarMark(
                            x: .value("日期", item.dateString),
                            y: .value("分钟", minutes),
                            width: .ratio(0.56)
                        )
                        .foregroundStyle(
                            ambient.eInk
                                ? AnyShapeStyle(Color.primary.opacity(isLatest ? 1 : 0.55))
                                : AnyShapeStyle(theme.gradient(family, vertical: true).opacity(isLatest ? 1 : 0.65))
                        )
                        .cornerRadius(5, style: .continuous)
                    } else {
                        BarMark(
                            x: .value("日期", item.dateString),
                            yStart: .value("起", 0),
                            yEnd: .value("止", upper * 0.08),
                            width: .ratio(0.56)
                        )
                        .foregroundStyle(Color.primary.opacity(0.10))
                        .cornerRadius(4, style: .continuous)
                    }
                }
                .chartYScale(domain: 0...upper)
                .chartXAxis(.hidden)
                .chartYAxis(.hidden)
                .frame(minHeight: 56, maxHeight: .infinity)
                .accessibilityHidden(true)
            } else {
                Chart(Array(points.enumerated()), id: \.offset) { idx, item in
                    let minutes = Double(item.seconds) / 60.0
                    AreaMark(x: .value("日期", idx), y: .value("分钟", minutes))
                        .foregroundStyle(
                            ambient.eInk
                                ? AnyShapeStyle(Color.primary.opacity(0.14))
                                : AnyShapeStyle(LinearGradient(colors: [family[0].opacity(0.34), family[0].opacity(0.02)], startPoint: .top, endPoint: .bottom))
                        )
                        .interpolationMethod(.catmullRom)
                    LineMark(x: .value("日期", idx), y: .value("分钟", minutes))
                        .foregroundStyle(ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(theme.gradient(family)))
                        .lineStyle(StrokeStyle(lineWidth: 2.5, lineCap: .round, lineJoin: .round))
                        .interpolationMethod(.catmullRom)
                }
                .chartYScale(domain: 0...upper)
                .chartXAxis(.hidden)
                .chartYAxis(.hidden)
                .frame(minHeight: 56, maxHeight: .infinity)
                .accessibilityHidden(true)
            }
        }
    }

    // MARK: Books

    @ViewBuilder
    private var topBookBody: some View {
        if let top = metrics.topBook {
            HStack(spacing: 14) {
                cover(for: top.book)
                VStack(alignment: .leading, spacing: 4) {
                    Text(top.book.title)
                        .font(Theme.Typography.serif(15))
                        .lineLimit(2)
                    if !top.book.author.isEmpty {
                        caption(top.book.author)
                    }
                    Spacer(minLength: 0)
                    duration(top.totalSeconds, size: 22)
                    if top.noteCount > 0 {
                        caption("\(top.noteCount) 条笔记")
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        } else {
            StatsEmptyState(systemImage: "crown", title: "暂无阅读记录", compact: true)
        }
    }

    @ViewBuilder
    private var continueBody: some View {
        if let book = metrics.continueReadingBook {
            HStack(spacing: 14) {
                cover(for: book)
                VStack(alignment: .leading, spacing: 6) {
                    Text(book.title)
                        .font(Theme.Typography.serif(15))
                        .lineLimit(2)
                    if !book.author.isEmpty {
                        caption(book.author)
                    }
                    Spacer(minLength: 0)
                    ProgressCapsule(progress: book.readingPercentage, height: 6, tint: ambient.tint(tint))
                    HStack {
                        Text("已读 \(UIFormatters.formatPercentage(book.readingPercentage))")
                            .font(statsRounded(12, .semibold))
                            .monospacedDigit()
                            .foregroundStyle(.secondary)
                        Spacer(minLength: 4)
                        Button {
                            onOpenBook(book, BookLocation.decode(from: book.lastReadPosition))
                        } label: {
                            Label("继续", systemImage: "play.fill")
                        }
                        .buttonStyle(.dsPrimary(compact: true))
                        .disabled(isEditing)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
        } else {
            StatsEmptyState(systemImage: "book", title: "导入一本书开始阅读", compact: true)
        }
    }

    private func cover(for book: Book) -> some View {
        BookCoverView(
            title: book.title,
            author: book.author,
            coverURL: book.resolvedCoverURL(storage: storage),
            showTitleOnDefault: true,
            showAuthorOnDefault: false,
            eInkMode: eInkMode,
            cornerRadius: Theme.Radius.cover,
            cacheBuster: coverCacheBuster
        )
        .frame(width: 64, height: 96)
        .dsShadow(Theme.Shadow.cover)
    }
}

// MARK: - Detail sheet

/// Detail sheet opened when tapping any of the 13 Statistics Dashboard tiles.
public struct DashboardTileDetailSheet: View {
    public let tile: DashboardTileKind
    public let metrics: StatisticsMetricsSnapshot
    public let storage: AppStoragePaths
    public let eInkMode: Bool
    public let onOpenBook: (Book, BookLocation?) -> Void

    @Environment(\.dismiss) private var dismiss
    @StatsThemed private var theme
    @DSAmbient private var ambient

    private var family: [Color] { theme.tint(for: tile.styleFamily) }
    private var valueStyle: AnyShapeStyle {
        ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(theme.gradient(family))
    }

    public var body: some View {
        VStack(spacing: 0) {
            HStack(spacing: Theme.Space.m) {
                IconTile(tile.systemImage, tint: family[0], size: 40)
                VStack(alignment: .leading, spacing: 2) {
                    Text(tile.tileTitle)
                        .dsTitle()
                    Text(subtitle)
                        .dsCaption()
                }
                Spacer()
                Button("完成") { dismiss() }
                    .buttonStyle(.dsPrimary)
                    .keyboardShortcut(.defaultAction)
            }
            .padding(.horizontal, Theme.Space.xl)
            .padding(.top, Theme.Space.xl)
            .padding(.bottom, Theme.Space.l)

            ScrollView {
                VStack(alignment: .leading, spacing: Theme.Space.l) {
                    detailContent
                }
                .padding(.horizontal, Theme.Space.xl)
                .padding(.bottom, Theme.Space.xl)
            }
            .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
        }
        .frame(width: 580, height: 520)
        .background(ambient.surface(.canvas))
        .onExitCommand { dismiss() }
    }

    private var subtitle: String {
        switch tile {
        case .readingDurationLast7: return "最近 7 天的每日阅读时长"
        case .readingDurationLast30: return "最近 30 天的每日阅读时长"
        case .randomHighlight: return "从你的笔记里随机挑选的一段"
        case .topBook: return "累计阅读时间最长的一本书"
        case .continueReading: return "上次读到的位置"
        default: return "阅读数据一览"
        }
    }

    // MARK: Content

    @ViewBuilder
    private var detailContent: some View {
        switch tile {
        case .readingDurationLast7, .readingDurationLast30:
            trendDetail

        case .randomHighlight:
            highlightDetail

        case .topBook:
            if let top = metrics.topBook {
                bookDetail(
                    book: top.book,
                    rows: [
                        ("累计阅读", UIFormatters.formatDuration(top.totalSeconds)),
                        ("阅读进度", UIFormatters.formatPercentage(top.book.readingPercentage)),
                        ("笔记", "\(top.noteCount) 条")
                    ],
                    buttonTitle: "打开书籍"
                )
            } else {
                emptyCard("crown", "暂无数据")
            }

        case .continueReading:
            if let book = metrics.continueReadingBook {
                bookDetail(
                    book: book,
                    rows: [("阅读进度", UIFormatters.formatPercentage(book.readingPercentage))],
                    buttonTitle: "继续阅读"
                )
            } else {
                emptyCard("book", "暂无在读书籍")
            }

        case .completionProgress:
            completionDetail
            summaryGrid

        case .readingStreak:
            streakDetail
            summaryGrid

        default:
            heroNumber
            summaryGrid
        }
    }

    // MARK: Hero numbers

    @ViewBuilder
    private var heroNumber: some View {
        VStack(alignment: .leading, spacing: 8) {
            switch tile {
            case .totalTime:
                heroDuration(metrics.totalReadingSeconds)
            case .periodSummary:
                heroDuration(metrics.currentPeriodSeconds)
                if let pct = metrics.periodChangePercentage {
                    StatsDeltaChip(percentage: pct)
                } else if metrics.currentPeriodSeconds > 0 {
                    Text("上期无记录 · 新起点").dsCaption()
                } else {
                    Text("本周期暂无阅读记录").dsCaption()
                }
            case .booksTotal, .libraryTotals:
                heroCount(metrics.totalBooksCount, unit: "本藏书")
                StatsStackedBar(segments: [
                    .init(id: "reading", value: metrics.readingBooksCount, color: ambient.accent),
                    .init(id: "finished", value: metrics.finishedBooksCount, color: ambient.tint(theme.ocean[0]).opacity(ambient.eInk ? 0.55 : 1)),
                    .init(id: "unread", value: metrics.unreadBooksCount, color: Color.primary.opacity(0.16))
                ])
                .padding(.top, 4)
            case .readingDaysTotal:
                heroCount(metrics.streakInfo.totalReadingDays, unit: "天")
            case .notesTotal:
                heroCount(metrics.totalNotesCount, unit: "条")
            default:
                EmptyView()
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statsCard(radius: Theme.Radius.hero, padding: Theme.Space.xl)
    }

    private func heroDuration(_ seconds: Int) -> some View {
        statsDurationText(seconds, big: statsRounded(56), small: .system(size: 18), numberStyle: valueStyle)
            .contentTransition(.numericText(value: Double(seconds)))
            .lineLimit(1)
            .minimumScaleFactor(0.6)
    }

    private func heroCount(_ value: Int, unit: String) -> some View {
        let num = Text("\(value)")
            .font(statsRounded(56))
            .monospacedDigit()
            .foregroundStyle(valueStyle)
        let suffix = Text(" \(unit)")
            .font(.system(size: 18, weight: .semibold))
            .foregroundStyle(.secondary)
        return Text("\(num)\(suffix)")
            .contentTransition(.numericText(value: Double(value)))
            .lineLimit(1)
            .minimumScaleFactor(0.6)
    }

    // MARK: Completion / streak

    private var completionDetail: some View {
        HStack(spacing: Theme.Space.xl) {
            ZStack {
                StatsRing(progress: metrics.completionRatio, lineWidth: 16, colors: family)
                VStack(spacing: 0) {
                    Text(UIFormatters.formatPercentage(metrics.completionRatio))
                        .font(statsRounded(30))
                        .monospacedDigit()
                        .foregroundStyle(valueStyle)
                    Text("已读完")
                        .dsCaption()
                }
            }
            .frame(width: 148, height: 148)

            VStack(alignment: .leading, spacing: Theme.Space.m) {
                Text("\(metrics.finishedBooksCount) / \(metrics.totalBooksCount) 本读完")
                    .font(statsRounded(20, .semibold))
                    .monospacedDigit()
                VStack(alignment: .leading, spacing: 6) {
                    HStack {
                        Text("平均进度").dsCaption()
                        Spacer()
                        Text(UIFormatters.formatPercentage(metrics.averageProgress))
                            .font(statsRounded(12, .semibold)).monospacedDigit()
                    }
                    ProgressCapsule(progress: metrics.averageProgress, height: 6, tint: ambient.tint(family[0]))
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .statsCard(radius: Theme.Radius.hero, padding: Theme.Space.xl)
    }

    private var streakDetail: some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            heroCount(metrics.streakInfo.currentStreakDays, unit: "天")
            StatsStreakDotsLarge(days: metrics.last7Days, colors: family)
            Text("历史最佳 \(metrics.streakInfo.longestStreakDays) 天")
                .dsCaption()
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statsCard(radius: Theme.Radius.hero, padding: Theme.Space.xl)
    }

    // MARK: Trend

    private var trendDetail: some View {
        let isWeek = tile == .readingDurationLast7
        let points = isWeek ? metrics.last7Days : metrics.last30Days
        let total = points.reduce(0) { $0 + $1.seconds }
        let avg = points.isEmpty ? 0 : total / points.count
        let peak = points.map(\.seconds).max() ?? 0
        return VStack(alignment: .leading, spacing: Theme.Space.l) {
            HStack(spacing: Theme.Space.m) {
                statCard("总计", UIFormatters.formatDuration(total))
                statCard("日均", UIFormatters.formatDuration(avg))
                statCard("单日最长", UIFormatters.formatDuration(peak))
            }
            StatsTrendDetailChart(points: points, bars: isWeek, colors: family)
                .padding(.top, 28)
                .frame(height: 240)
                .statsCard(radius: Theme.Radius.card, padding: Theme.Space.l)
        }
    }

    // MARK: Highlight / books

    @ViewBuilder
    private var highlightDetail: some View {
        if let pair = metrics.randomHighlight {
            VStack(alignment: .leading, spacing: Theme.Space.l) {
                VStack(alignment: .leading, spacing: Theme.Space.m) {
                    Image(systemName: "quote.opening")
                        .font(.system(size: 28, weight: .bold))
                        .foregroundStyle(valueStyle)
                    Text(pair.note.content)
                        .font(Theme.Typography.serif(20, weight: .regular))
                        .lineSpacing(8)
                        .textSelection(.enabled)
                    if let comment = pair.note.readerNote, !comment.isEmpty {
                        HStack(alignment: .top, spacing: 8) {
                            Image(systemName: "text.bubble")
                                .font(.system(size: 12, weight: .semibold))
                                .foregroundStyle(.secondary)
                            Text(comment)
                                .font(.system(size: 13))
                                .foregroundStyle(.secondary)
                        }
                        .padding(Theme.Space.m)
                        .frame(maxWidth: .infinity, alignment: .leading)
                        .background(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous).fill(ambient.surface(.inset)))
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                .statsCard(radius: Theme.Radius.hero, padding: Theme.Space.xl, tintWash: family[0])

                HStack {
                    VStack(alignment: .leading, spacing: 2) {
                        Text("《\(pair.book.title)》")
                            .font(Theme.Typography.serif(15))
                        if !pair.note.chapter.isEmpty {
                            Text(pair.note.chapter).dsCaption()
                        }
                    }
                    Spacer()
                    Button("在阅读器中打开") {
                        dismiss()
                        onOpenBook(pair.book, BookLocation.decode(from: pair.note.location))
                    }
                    .buttonStyle(.dsPrimary)
                }
            }
        } else {
            emptyCard("quote.bubble", "暂无书摘记录")
        }
    }

    private func bookDetail(book: Book, rows: [(String, String)], buttonTitle: String) -> some View {
        HStack(alignment: .top, spacing: Theme.Space.xl) {
            BookCoverView(
                title: book.title,
                author: book.author,
                coverURL: book.resolvedCoverURL(storage: storage),
                eInkMode: eInkMode,
                cornerRadius: Theme.Radius.cover
            )
            .frame(width: 120, height: 180)
            .dsShadow(Theme.Shadow.cover)

            VStack(alignment: .leading, spacing: Theme.Space.m) {
                VStack(alignment: .leading, spacing: 4) {
                    Text(book.title)
                        .font(Theme.Typography.serif(22, weight: .bold))
                        .lineLimit(3)
                    if !book.author.isEmpty {
                        Text(book.author).dsCaption()
                    }
                }
                HStack(spacing: Theme.Space.m) {
                    ForEach(Array(rows.enumerated()), id: \.offset) { _, row in
                        VStack(alignment: .leading, spacing: 2) {
                            Text(row.0).dsCaption()
                            Text(row.1)
                                .font(statsRounded(16, .bold))
                                .monospacedDigit()
                        }
                        .padding(.trailing, Theme.Space.s)
                    }
                }
                ProgressCapsule(progress: book.readingPercentage, height: 6, tint: ambient.tint(family[0]))
                Spacer(minLength: 0)
                Button(buttonTitle) {
                    dismiss()
                    onOpenBook(book, BookLocation.decode(from: book.lastReadPosition))
                }
                .buttonStyle(.dsPrimary)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
        .statsCard(radius: Theme.Radius.hero, padding: Theme.Space.xl)
    }

    // MARK: Summary grid

    private var summaryGrid: some View {
        LazyVGrid(columns: [GridItem(.flexible(), spacing: Theme.Space.m), GridItem(.flexible(), spacing: Theme.Space.m)], spacing: Theme.Space.m) {
            statCard("累计阅读时长", UIFormatters.formatDuration(metrics.totalReadingSeconds))
            statCard("本周期阅读时长", UIFormatters.formatDuration(metrics.currentPeriodSeconds))
            statCard("上周期阅读时长", UIFormatters.formatDuration(metrics.previousPeriodSeconds))
            statCard("藏书总数", "\(metrics.totalBooksCount)")
            statCard("已读完 / 在读 / 未开始", "\(metrics.finishedBooksCount) / \(metrics.readingBooksCount) / \(metrics.unreadBooksCount)")
            statCard("阅读天数", "\(metrics.streakInfo.totalReadingDays)")
            statCard("当前连续 / 最长连续", "\(metrics.streakInfo.currentStreakDays) / \(metrics.streakInfo.longestStreakDays)")
            statCard("笔记总数", "\(metrics.totalNotesCount)")
        }
    }

    private func statCard(_ label: String, _ value: String) -> some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label)
                .font(.system(size: 12))
                .foregroundStyle(.secondary)
                .lineLimit(1)
            Text(value)
                .font(statsRounded(18, .bold))
                .monospacedDigit()
                .lineLimit(1)
                .minimumScaleFactor(0.7)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statsCard(radius: Theme.Radius.control + 2, padding: Theme.Space.m + 2)
        .accessibilityElement(children: .combine)
    }

    private func emptyCard(_ icon: String, _ title: String) -> some View {
        StatsEmptyState(systemImage: icon, title: title)
            .padding(.vertical, Theme.Space.xl)
            .statsCard(radius: Theme.Radius.hero, padding: Theme.Space.l)
    }
}

// MARK: - Large streak dots (detail)

private struct StatsStreakDotsLarge: View {
    let days: [DailyReadingTotal]
    let colors: [Color]
    @StatsThemed private var theme
    @DSAmbient private var ambient

    var body: some View {
        HStack(spacing: 10) {
            ForEach(Array(days.enumerated()), id: \.offset) { _, day in
                let active = day.seconds > 0
                VStack(spacing: 6) {
                    Circle()
                        .fill(active ? AnyShapeStyle(theme.gradient(colors, vertical: true)) : AnyShapeStyle(Color.primary.opacity(0.10)))
                        .frame(width: 28, height: 28)
                        .overlay {
                            if active {
                                Image(systemName: "checkmark")
                                    .font(.system(size: 12, weight: .bold))
                                    .foregroundStyle(ambient.eInk ? ambient.surface(.canvas) : (ambient.isDark ? Color.primary : ambient.surface(.raised)))
                            }
                        }
                    Text(ReadingTime.parseDate(day.dateString).map { StatsDateText.weekday($0) } ?? "")
                        .font(.system(size: 11))
                        .foregroundStyle(.secondary)
                }
            }
        }
    }
}

// MARK: - Detail trend chart (hover rule + annotation)

private struct StatsTrendDetailChart: View {
    let points: [DailyReadingTotal]
    let bars: Bool
    let colors: [Color]

    @StatsThemed private var theme
    @DSAmbient private var ambient
    @State private var selection: Date?

    private struct P: Identifiable {
        let id: String
        let date: Date
        let seconds: Int
        var minutes: Double { Double(seconds) / 60 }
    }

    private var pts: [P] {
        points.compactMap { item in
            ReadingTime.parseDate(item.dateString).map { P(id: item.dateString, date: $0, seconds: item.seconds) }
        }
    }

    var body: some View {
        let data = pts
        let nice = StatsAxisFormat.niceScale(maxMinutes: data.map(\.minutes).max() ?? 0)
        let selected: P? = selection.flatMap { sel in
            data.min(by: { abs($0.date.timeIntervalSince(sel)) < abs($1.date.timeIntervalSince(sel)) })
        }
        Chart {
            if let selected {
                RuleMark(x: .value("日期", selected.date, unit: .day))
                    .foregroundStyle(Color.primary.opacity(0.14))
                    .annotation(position: .top, spacing: 4, overflowResolution: .init(x: .fit(to: .chart), y: .disabled)) {
                        StatsAnnotationCard(title: StatsDateText.monthDayWeekday(selected.id), seconds: selected.seconds)
                    }
            }
            ForEach(data) { p in
                if bars {
                    BarMark(x: .value("日期", p.date, unit: .day), y: .value("分钟", p.minutes), width: .ratio(0.6))
                        .foregroundStyle(
                            ambient.eInk
                                ? AnyShapeStyle(Color.primary)
                                : AnyShapeStyle(theme.gradient(colors, vertical: true))
                        )
                        .opacity(selected == nil || selected?.id == p.id ? 1 : 0.4)
                        .cornerRadius(6, style: .continuous)
                } else {
                    AreaMark(x: .value("日期", p.date, unit: .day), y: .value("分钟", p.minutes))
                        .foregroundStyle(
                            ambient.eInk
                                ? AnyShapeStyle(Color.primary.opacity(0.14))
                                : AnyShapeStyle(LinearGradient(colors: [colors[0].opacity(0.32), colors[0].opacity(0.02)], startPoint: .top, endPoint: .bottom))
                        )
                        .interpolationMethod(.catmullRom)
                    LineMark(x: .value("日期", p.date, unit: .day), y: .value("分钟", p.minutes))
                        .foregroundStyle(ambient.eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(theme.gradient(colors)))
                        .lineStyle(StrokeStyle(lineWidth: 2.5, lineCap: .round, lineJoin: .round))
                        .interpolationMethod(.catmullRom)
                }
            }
            if let selected, !bars {
                PointMark(x: .value("日期", selected.date, unit: .day), y: .value("分钟", selected.minutes))
                    .symbolSize(70)
                    .foregroundStyle(ambient.eInk ? Color.primary : colors[0])
            }
        }
        .chartYScale(domain: 0...nice.upper)
        .chartXAxis {
            AxisMarks(values: .stride(by: .day, count: bars ? 1 : 5)) { value in
                AxisValueLabel(centered: bars, verticalSpacing: 8) {
                    if let d = value.as(Date.self) {
                        Text(bars ? StatsDateText.weekday(d) : StatsDateText.monthDay(d))
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                }
            }
        }
        .chartYAxis {
            AxisMarks(position: .leading, values: nice.ticks) { value in
                AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [2, 4]))
                    .foregroundStyle(Color.primary.opacity(0.14))
                AxisValueLabel {
                    if let mins = value.as(Double.self) {
                        Text(StatsAxisFormat.minutes(mins))
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                }
            }
        }
        .chartOverlay { proxy in
            GeometryReader { geo in
                Color.clear
                    .contentShape(Rectangle())
                    .onContinuousHover { phase in
                        switch phase {
                        case .active(let location):
                            guard let plotFrame = proxy.plotFrame else { return }
                            let relX = location.x - geo[plotFrame].origin.x
                            if let d: Date = proxy.value(atX: relX) {
                                selection = d
                            }
                        case .ended:
                            selection = nil
                        }
                    }
            }
        }
        .animation(theme.snappy, value: selected?.id)
    }
}
