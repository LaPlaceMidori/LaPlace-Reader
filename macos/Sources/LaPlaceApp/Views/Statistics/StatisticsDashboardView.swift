import Charts
import LaPlaceCore
import LaPlaceEngine
import LaPlaceUI
import SwiftUI

/// Native Swift Charts Reading Statistics Dashboard: hero card with period chart (周/月/年) or heatmap,
/// progress rings, period book breakdown (with delete & undo), and a customizable/reorderable
/// bento grid of 13 tile types.
public struct StatisticsDashboardView: View {
    @Bindable var appState: AppState
    let onOpenBook: ((Book, BookLocation?) -> Void)?

    public init(
        appState: AppState,
        onOpenBook: ((Book, BookLocation?) -> Void)? = nil
    ) {
        self.appState = appState
        self.onOpenBook = onOpenBook
    }

    @State private var anchorDate: Date = Date()
    @State private var allDailyTotalsMap: [String: Int] = [:]
    @State private var periodBars: [ChartBarPoint] = []
    @State private var selectedBarKey: String? = nil
    @State private var hoverLabel: String? = nil
    @State private var selectedHeatmapDate: String? = nil
    @State private var breakdownRecords: [ReadingBreakdownRow] = []
    @State private var metrics: StatisticsMetricsSnapshot = StatisticsMetricsSnapshot()
    @State private var isEditingTiles: Bool = false
    @State private var activeTileDetail: SelectedTileSheetItem? = nil
    @State private var deletedUndoEntry: ReadingBreakdownRow? = nil
    @State private var isLoading: Bool = false
    @State private var hasLoaded: Bool = false
    @State private var contentWidth: CGFloat = 900
    @State private var showAllBreakdown: Bool = false

    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @DSAmbient private var ambient

    private var theme: StatsTheme {
        StatsTheme(
            eInk: eInk,
            oled: oledDark,
            still: eInk || reduceMotion,
            isDark: ambient.isDark,
            accent: appState.accentColor
        )
    }

    private func openBook(_ book: Book, location: BookLocation?) {
        if let onOpenBook {
            onOpenBook(book, location)
        } else {
            appState.openBook(book.id, location: location)
        }
    }

    struct SelectedTileSheetItem: Identifiable {
        let tile: DashboardTileKind
        var id: DashboardTileKind { tile }
    }

    struct ChartBarPoint: Identifiable, Hashable {
        let id: String       // YYYY-MM-DD (week/month) or YYYY-MM (year)
        let label: String
        let seconds: Int
        let startDateStr: String
        let endDateStr: String
    }

    struct ReadingBreakdownRow: Identifiable, Hashable {
        let id: String
        let book: Book
        let dateString: String? // specific day if single-day filtered or individual record
        let seconds: Int
        let recordIds: [Int64]
    }

    private var eInk: Bool { appState.appearance.eInkMode }
    private var oledDark: Bool { appState.appearance.oledTrueDark }
    private var periodMode: ChartPeriodMode { appState.dashboardPrefs.chartPeriodMode }
    private var isWide: Bool { contentWidth >= 840 }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: Theme.Space.xl) {
                headerRow
                overviewSection
                periodBreakdownCard
                dashboardTilesSection
            }
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { contentWidth = $0 }
            .padding(.horizontal, contentWidth < 740 ? Theme.Space.l : Theme.Space.xxl)
            .padding(.top, Theme.Space.xl)
            .padding(.bottom, Theme.Space.xxl)
            .frame(maxWidth: 1184, alignment: .leading)
            .frame(maxWidth: .infinity)
        }
        .scrollEdgeEffectStyle(ambient.flatChrome ? .hard : .soft, for: .top)
        .dsCanvasBackground()
        .dsAppearance(eInk: eInk, oled: oledDark, accent: appState.accentColor)
        .task {
            await reloadStatistics()
        }
        .onChange(of: appState.dashboardPrefs.chartPeriodMode) { _, _ in
            selectedBarKey = nil
            hoverLabel = nil
            selectedHeatmapDate = nil
            Task { await reloadStatistics() }
        }
        .onChange(of: anchorDate) { _, _ in
            selectedBarKey = nil
            Task { await reloadStatistics() }
        }
        .onChange(of: appState.books.count) { _, _ in
            Task { await reloadStatistics() }
        }
        .sheet(item: $activeTileDetail) { item in
            DashboardTileDetailSheet(
                tile: item.tile,
                metrics: metrics,
                storage: appState.storage,
                eInkMode: eInk,
                onOpenBook: openBook
            )
            .dsAppearance(eInk: eInk, oled: oledDark, accent: appState.accentColor)
        }
    }

    // MARK: - Header

    private var periodBinding: Binding<ChartPeriodMode> {
        Binding(
            get: { appState.dashboardPrefs.chartPeriodMode },
            set: { appState.dashboardPrefs.chartPeriodMode = $0 }
        )
    }

    private var headerRow: some View {
        ViewThatFits(in: .horizontal) {
            HStack(alignment: .bottom, spacing: Theme.Space.l) {
                titleBlock
                    .fixedSize(horizontal: true, vertical: false)
                Spacer(minLength: Theme.Space.m)
                controls
                    .fixedSize(horizontal: true, vertical: false)
            }
            VStack(alignment: .leading, spacing: Theme.Space.m) {
                titleBlock
                controls
            }
        }
    }

    private var titleBlock: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text("统计")
                .dsLargeTitle()
            Text(periodRangeLabel)
                .font(.system(size: 14, weight: .medium))
                .foregroundStyle(.secondary)
                .contentTransition(.numericText())
                .animation(theme.smooth, value: periodRangeLabel)
        }
    }

    private var controls: some View {
        HStack(spacing: Theme.Space.m) {
            StatsSegmentedControl(
                options: [
                    .init(value: ChartPeriodMode.week, title: "周"),
                    .init(value: ChartPeriodMode.month, title: "月"),
                    .init(value: ChartPeriodMode.year, title: "年"),
                    .init(value: ChartPeriodMode.heatmap, title: "热力图")
                ],
                selection: periodBinding,
                accessibilityName: "统计周期"
            )

            if periodMode != .heatmap {
                HStack(spacing: 2) {
                    Button { shiftPeriod(by: -1) } label: {
                        Image(systemName: "chevron.left")
                    }
                    .buttonStyle(.dsQuietIcon)
                    .help("上一个周期")
                    .accessibilityLabel("上一个周期")

                    Button("今天") {
                        withAnimation(theme.smooth) { anchorDate = Date() }
                    }
                    .buttonStyle(.dsSecondary(compact: true))
                    .disabled(isCurrentPeriod)
                    .help("回到当前周期")

                    Button { shiftPeriod(by: 1) } label: {
                        Image(systemName: "chevron.right")
                    }
                    .buttonStyle(.dsQuietIcon)
                    .help("下一个周期")
                    .accessibilityLabel("下一个周期")
                }
                .transition(.opacity.combined(with: .scale(scale: 0.95)))
            }
        }
        .animation(theme.snappy, value: periodMode)
    }

    // MARK: - Overview (hero + rings)

    @ViewBuilder
    private var overviewSection: some View {
        if isWide {
            HStack(alignment: .top, spacing: Theme.Space.l) {
                heroCard
                    .frame(maxWidth: .infinity)
                ringsCard(compact: false)
                    .frame(width: 300)
            }
            .fixedSize(horizontal: false, vertical: true)
        } else {
            VStack(spacing: Theme.Space.l) {
                heroCard
                ringsCard(compact: true)
            }
        }
    }

    private var totalPeriodSeconds: Int {
        periodMode == .heatmap
            ? metrics.totalReadingSeconds
            : periodBars.reduce(0) { $0 + $1.seconds }
    }

    private var heroEyebrow: String {
        switch periodMode {
        case .week: return isCurrentPeriod ? "本周阅读" : "当周阅读"
        case .month: return isCurrentPeriod ? "本月阅读" : "当月阅读"
        case .year: return isCurrentPeriod ? "今年阅读" : "当年阅读"
        case .heatmap: return "累计阅读时长"
        }
    }

    private var deltaSuffix: String {
        switch periodMode {
        case .week: return "较上周"
        case .month: return "较上月"
        case .year: return "较去年"
        case .heatmap: return "较前 26 周"
        }
    }

    private var heroCard: some View {
        VStack(alignment: .leading, spacing: Theme.Space.l) {
            HStack(alignment: .top, spacing: Theme.Space.m) {
                VStack(alignment: .leading, spacing: 6) {
                    Label(heroEyebrow, systemImage: periodMode == .heatmap ? "calendar" : "clock")
                        .font(.system(size: 13, weight: .medium))
                        .foregroundStyle(.secondary)
                        .symbolRenderingMode(.hierarchical)

                    statsDurationText(
                        totalPeriodSeconds,
                        big: statsRounded(64),
                        small: .system(size: 20),
                        numberStyle: eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(theme.inkGradient)
                    )
                    .contentTransition(.numericText(value: Double(totalPeriodSeconds)))
                    .animation(theme.smooth, value: totalPeriodSeconds)
                    .lineLimit(1)
                    .minimumScaleFactor(0.5)
                    .accessibilityLabel("\(heroEyebrow)\(UIFormatters.formatDuration(totalPeriodSeconds))")

                    HStack(spacing: 8) {
                        if let pct = metrics.periodChangePercentage {
                            StatsDeltaChip(percentage: pct, suffix: deltaSuffix)
                        }
                        if periodMode == .heatmap {
                            Text("近 26 周 \(UIFormatters.formatDuration(metrics.currentPeriodSeconds))")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(.secondary)
                        } else if totalPeriodSeconds > 0 {
                            let activeSlots = periodBars.filter { $0.seconds > 0 }.count
                            let unitName = periodMode == .year ? "个月" : "天"
                            let avgSecs = activeSlots > 0 ? totalPeriodSeconds / activeSlots : 0
                            Text("活跃 \(activeSlots) \(unitName) · 均值 \(UIFormatters.formatDuration(avgSecs))")
                                .font(.system(size: 12, weight: .medium))
                                .foregroundStyle(.secondary)
                                .monospacedDigit()
                        }
                    }
                    .frame(minHeight: 24)
                }
                Spacer(minLength: Theme.Space.m)
                filterChip
            }

            if periodMode == .heatmap {
                ReadingHeatmapView(
                    dailyTotals: allDailyTotalsMap,
                    selectedDateString: selectedHeatmapDate,
                    eInkMode: eInk,
                    onSelectDate: { dateStr in
                        selectedHeatmapDate = dateStr
                        Task { await loadBreakdown() }
                    }
                )
            } else if !hasLoaded {
                SkeletonBlock(height: 236, radius: Theme.Radius.control)
            } else {
                interactiveBarChart
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .statsCard(radius: Theme.Radius.hero, padding: Theme.Space.xl, tintWash: theme.ink[0])
    }

    @ViewBuilder
    private var filterChip: some View {
        if let selectedBarKey, periodMode != .heatmap, let bar = periodBars.first(where: { $0.id == selectedBarKey }) {
            HStack(spacing: 2) {
                TintedChip("已筛选：\(barTitle(bar))", systemImage: "line.3.horizontal.decrease")
                Button {
                    self.selectedBarKey = nil
                    Task { await loadBreakdown() }
                } label: {
                    Image(systemName: "xmark")
                }
                .buttonStyle(.dsQuietIcon)
                .help("清除筛选")
                .accessibilityLabel("清除筛选")
            }
            .transition(.opacity.combined(with: .scale(scale: 0.96, anchor: .topTrailing)))
        }
    }

    // MARK: - Chart

    private func barTitle(_ bar: ChartBarPoint) -> String {
        switch periodMode {
        case .week, .month: return StatsDateText.monthDayWeekday(bar.id)
        case .year:
            let parts = bar.id.split(separator: "-")
            if parts.count == 2, let y = Int(parts[0]), let m = Int(parts[1]) { return "\(y)年\(m)月" }
            return bar.label
        case .heatmap: return bar.label
        }
    }

    private var xAxisLabels: [String] {
        guard periodMode == .month else { return periodBars.map(\.label) }
        return periodBars.map(\.label).filter { label in
            guard let d = Int(label) else { return false }
            return d == 1 || d % 5 == 0
        }
    }

    private var interactiveBarChart: some View {
        let maxMinutes = Double((periodBars.map(\.seconds).max() ?? 0)) / 60.0
        let nice = StatsAxisFormat.niceScale(maxMinutes: maxMinutes)
        let focusLabel = hoverLabel ?? periodBars.first(where: { $0.id == selectedBarKey })?.label
        let focus = periodBars.first(where: { $0.label == focusLabel })
        let widthRatio: Double = periodMode == .month ? 0.66 : (periodMode == .year ? 0.56 : 0.48)
        let radius: CGFloat = periodMode == .month ? 4 : 8
        let isEmptyPeriod = periodBars.allSatisfy { $0.seconds == 0 }

        return Chart {
            if let focus, !isEmptyPeriod {
                RuleMark(x: .value("周期", focus.label))
                    .foregroundStyle(Color.primary.opacity(0.14))
                    .lineStyle(StrokeStyle(lineWidth: 1, dash: [3, 3]))
                    .annotation(position: .top, spacing: 6, overflowResolution: .init(x: .fit(to: .chart), y: .disabled)) {
                        StatsAnnotationCard(title: barTitle(focus), seconds: focus.seconds)
                    }
            }
            ForEach(periodBars) { bar in
                let isActive = selectedBarKey == nil || selectedBarKey == bar.id
                let dim = hoverLabel != nil && hoverLabel != bar.label
                if bar.seconds > 0 {
                    BarMark(
                        x: .value("周期", bar.label),
                        y: .value("分钟", Double(bar.seconds) / 60.0),
                        width: .ratio(widthRatio)
                    )
                    .foregroundStyle(
                        eInk
                            ? AnyShapeStyle(Color.primary)
                            : AnyShapeStyle(theme.gradient(theme.ink, vertical: true))
                    )
                    .opacity(isActive ? (dim ? 0.52 : 1) : 0.28)
                    .cornerRadius(radius, style: .continuous)
                } else {
                    BarMark(
                        x: .value("周期", bar.label),
                        yStart: .value("起", 0),
                        yEnd: .value("止", nice.upper * 0.015),
                        width: .ratio(widthRatio)
                    )
                    .foregroundStyle(Color.primary.opacity(isActive ? 0.10 : 0.05))
                    .cornerRadius(radius, style: .continuous)
                }
            }
        }
        .chartYScale(domain: 0...nice.upper)
        .chartXAxis {
            AxisMarks(values: xAxisLabels) { value in
                AxisValueLabel(verticalSpacing: 8) {
                    if let s = value.as(String.self) {
                        Text(s)
                            .font(.system(size: 11, weight: .medium))
                            .foregroundStyle(.secondary)
                    }
                }
            }
        }
        .chartYAxis {
            AxisMarks(position: .leading, values: nice.ticks) { value in
                AxisGridLine(stroke: StrokeStyle(lineWidth: 0.5, dash: [2, 4]))
                    .foregroundStyle(Color.primary.opacity(isEmptyPeriod ? 0.08 : 0.14))
                AxisValueLabel(horizontalSpacing: 8) {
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
                        guard !isEmptyPeriod else {
                            hoverLabel = nil
                            return
                        }
                        switch phase {
                        case .active(let location):
                            guard let plotFrame = proxy.plotFrame else { return }
                            let relX = location.x - geo[plotFrame].origin.x
                            if let label: String = proxy.value(atX: relX) {
                                hoverLabel = label
                            } else {
                                hoverLabel = nil
                            }
                        case .ended:
                            hoverLabel = nil
                        }
                    }
                    .onTapGesture { location in
                        guard !isEmptyPeriod, let plotFrame = proxy.plotFrame else { return }
                        let relX = location.x - geo[plotFrame].origin.x
                        if let label: String = proxy.value(atX: relX),
                           let tapped = periodBars.first(where: { $0.label == label }) {
                            selectedBarKey = (selectedBarKey == tapped.id) ? nil : tapped.id
                            Task { await loadBreakdown() }
                        }
                    }
            }
        }
        .frame(height: 224)
        .padding(.top, 36)
        .overlay {
            if isEmptyPeriod {
                StatsEmptyState(
                    systemImage: "chart.bar.xaxis",
                    title: emptyChartTitle,
                    compact: true
                )
                .frame(maxWidth: 260)
                .statsCard(radius: Theme.Radius.card, padding: Theme.Space.m)
                .padding(.top, 20)
                .padding(.bottom, 22)
                .allowsHitTesting(false)
                .transition(.opacity)
            }
        }
        .animation(theme.snappy, value: selectedBarKey)
        .animation(theme.snappy, value: hoverLabel)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("阅读时长图表")
        .accessibilityValue(periodBars.map { "\($0.label) \(UIFormatters.formatDuration($0.seconds))" }.joined(separator: "，"))
    }

    private var emptyChartTitle: String {
        switch periodMode {
        case .week: return isCurrentPeriod ? "本周还没有阅读记录" : "这一周没有阅读记录"
        case .month: return isCurrentPeriod ? "本月还没有阅读记录" : "这个月没有阅读记录"
        case .year: return isCurrentPeriod ? "今年还没有阅读记录" : "这一年没有阅读记录"
        case .heatmap: return "暂无阅读记录"
        }
    }

    // MARK: - Rings

    private func ringsCard(compact: Bool) -> some View {
        let info = metrics.streakInfo
        let streakRatio = info.longestStreakDays > 0
            ? Double(info.currentStreakDays) / Double(info.longestStreakDays)
            : 0
        let rings: [(title: String, value: String, detail: String, progress: Double, colors: [Color])] = [
            ("连续阅读", "\(info.currentStreakDays) 天", "历史最佳 \(info.longestStreakDays) 天", streakRatio, theme.ink),
            ("完读进度", UIFormatters.formatPercentage(metrics.completionRatio), "\(metrics.finishedBooksCount) / \(metrics.totalBooksCount) 本读完", metrics.completionRatio, theme.ember),
            ("平均进度", UIFormatters.formatPercentage(metrics.averageProgress), "全部藏书的平均阅读进度", metrics.averageProgress, theme.ocean)
        ]
        let size: CGFloat = compact ? 132 : 172
        let line: CGFloat = compact ? 11 : 15
        let step = line + 5

        let ringStack = ZStack {
            ForEach(Array(rings.enumerated()), id: \.offset) { idx, ring in
                StatsRing(progress: ring.progress, lineWidth: line, colors: ring.colors)
                    .frame(width: size - CGFloat(idx) * step * 2, height: size - CGFloat(idx) * step * 2)
            }
        }
        .frame(width: size, height: size)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("阅读进度环")
        .accessibilityValue(rings.map { "\($0.title) \($0.value)" }.joined(separator: "，"))

        let legend = VStack(alignment: .leading, spacing: compact ? 12 : 14) {
            ForEach(Array(rings.enumerated()), id: \.offset) { _, ring in
                HStack(alignment: .center, spacing: 10) {
                    Circle()
                        .fill(eInk ? AnyShapeStyle(Color.primary) : AnyShapeStyle(theme.gradient(ring.colors)))
                        .frame(width: 10, height: 10)
                    VStack(alignment: .leading, spacing: 1) {
                        Text(ring.title)
                            .font(.system(size: 12, weight: .medium))
                            .foregroundStyle(.secondary)
                        Text(ring.value)
                            .font(statsRounded(18))
                            .monospacedDigit()
                            .contentTransition(.numericText())
                        if !compact {
                            Text(ring.detail)
                                .font(.system(size: 11))
                                .foregroundStyle(.tertiary)
                                .lineLimit(1)
                        }
                    }
                    Spacer(minLength: 0)
                }
                .accessibilityElement(children: .combine)
            }
        }

        return Group {
            if compact {
                HStack(spacing: Theme.Space.xl) {
                    ringStack
                    legend.frame(maxWidth: .infinity, alignment: .leading)
                }
            } else {
                VStack(alignment: .leading, spacing: Theme.Space.l) {
                    Label("阅读进度", systemImage: "target")
                        .font(.system(size: 13, weight: .semibold))
                        .foregroundStyle(.secondary)
                        .symbolRenderingMode(.hierarchical)
                    ringStack
                        .frame(maxWidth: .infinity)
                    legend
                }
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
        .statsCard(radius: Theme.Radius.hero, padding: Theme.Space.xl)
    }

    // MARK: - Breakdown

    private var breakdownTotalSeconds: Int {
        breakdownRecords.reduce(0) { $0 + $1.seconds }
    }

    private var periodBreakdownCard: some View {
        let maxSeconds = max(1, breakdownRecords.map(\.seconds).max() ?? 1)
        let total = max(1, breakdownTotalSeconds)
        let collapsedCount = 5
        let visible = showAllBreakdown ? breakdownRecords : Array(breakdownRecords.prefix(collapsedCount))

        return VStack(alignment: .leading, spacing: Theme.Space.m) {
            SectionHeader(
                "阅读明细",
                subtitle: breakdownRecords.isEmpty
                    ? breakdownScopeLabel
                    : "\(breakdownScopeLabel) · \(breakdownRecords.count) 本书 · 共 \(UIFormatters.formatDuration(breakdownTotalSeconds))",
                systemImage: "list.bullet.rectangle"
            ) {
                if let undo = deletedUndoEntry {
                    HStack(spacing: 8) {
                        Image(systemName: "trash")
                            .font(.system(size: 12, weight: .semibold))
                            .foregroundStyle(.secondary)
                        Text("已删除《\(undo.book.title)》记录")
                            .font(.system(size: 12))
                            .foregroundStyle(.secondary)
                            .lineLimit(1)
                        Button("撤销") {
                            Task { await undoDeleteRecord() }
                        }
                        .buttonStyle(.dsSecondary(compact: true))
                    }
                    .padding(.leading, 12)
                    .padding(.trailing, 4)
                    .padding(.vertical, 4)
                    .background(Capsule(style: .continuous).fill(Color.primary.opacity(0.06)))
                    .transition(.move(edge: .trailing).combined(with: .opacity))
                }
            }

            if breakdownRecords.isEmpty {
                StatsEmptyState(
                    systemImage: "books.vertical",
                    title: "当前筛选范围内暂无阅读记录",
                    message: "换一个时间段，或开始读一本书"
                )
                .padding(.vertical, Theme.Space.s)
            } else {
                VStack(spacing: 2) {
                    ForEach(visible) { row in
                        BreakdownRowView(
                            row: row,
                            ratio: Double(row.seconds) / Double(maxSeconds),
                            share: Double(row.seconds) / Double(total),
                            storage: appState.storage,
                            coverCacheBuster: appState.coverCacheBuster,
                            eInkMode: eInk,
                            onOpen: { openBook(row.book, location: BookLocation.decode(from: row.book.lastReadPosition)) },
                            onDelete: { Task { await deleteBreakdownRow(row) } }
                        )
                        .transition(.opacity.combined(with: .move(edge: .top)))
                    }
                }

                if breakdownRecords.count > collapsedCount {
                    Button(showAllBreakdown ? "收起" : "展开全部 \(breakdownRecords.count) 本") {
                        withAnimation(theme.smooth) { showAllBreakdown.toggle() }
                    }
                    .buttonStyle(.dsSecondary(compact: true))
                    .frame(maxWidth: .infinity)
                    .padding(.top, 4)
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statsCard(radius: Theme.Radius.hero, padding: Theme.Space.xl)
        .animation(theme.smooth, value: breakdownRecords)
        .animation(theme.smooth, value: deletedUndoEntry)
    }

    private var breakdownScopeLabel: String {
        if periodMode == .heatmap, let day = selectedHeatmapDate {
            return StatsDateText.monthDayWeekday(day)
        }
        if periodMode != .heatmap, let key = selectedBarKey, let bar = periodBars.first(where: { $0.id == key }) {
            return barTitle(bar)
        }
        return periodMode == .heatmap ? "过去 26 周" : periodRangeLabel
    }

    // MARK: - Tiles

    private var dashboardTilesSection: some View {
        let enabled = appState.dashboardPrefs.enabledTiles
        return VStack(alignment: .leading, spacing: Theme.Space.l) {
            SectionHeader(
                "看板",
                subtitle: isEditingTiles ? "拖动磁贴调整顺序，点击减号移除" : "点按磁贴查看详情",
                systemImage: "square.grid.2x2"
            ) {
                HStack(spacing: 8) {
                    if isEditingTiles {
                        Button("恢复默认") {
                            withAnimation(theme.smooth) {
                                appState.dashboardPrefs.enabledTiles = DashboardTileKind.defaultEnabled
                            }
                        }
                        .buttonStyle(.dsSecondary(compact: true))
                        .transition(.opacity.combined(with: .scale(scale: 0.95)))
                    }
                    if isEditingTiles {
                        Button("完成") {
                            withAnimation(theme.smooth) { isEditingTiles = false }
                        }
                        .buttonStyle(.dsPrimary(compact: true))
                    } else {
                        Button {
                            withAnimation(theme.smooth) { isEditingTiles = true }
                        } label: {
                            Label("编辑看板", systemImage: "slider.horizontal.3")
                        }
                        .buttonStyle(.dsSecondary(compact: true))
                    }
                }
            }

            if enabled.isEmpty {
                StatsEmptyState(
                    systemImage: "square.dashed",
                    title: "暂无磁贴"
                )
                .padding(.vertical, Theme.Space.xl)
                .statsCard(radius: Theme.Radius.card, padding: Theme.Space.l)
            } else {
                BentoLayout(gap: Theme.Space.l) {
                    ForEach(Array(enabled.enumerated()), id: \.element) { idx, tile in
                        DashboardTileCardView(
                            tile: tile,
                            metrics: metrics,
                            storage: appState.storage,
                            coverCacheBuster: appState.coverCacheBuster,
                            eInkMode: eInk,
                            oledDark: oledDark,
                            isEditing: isEditingTiles,
                            canMoveUp: idx > 0,
                            canMoveDown: idx < enabled.count - 1,
                            onMoveUp: { moveTile(at: idx, offset: -1) },
                            onMoveDown: { moveTile(at: idx, offset: 1) },
                            onRemove: { removeTile(tile) },
                            onRefreshHighlight: { Task { await refreshRandomHighlight() } },
                            onOpenBook: openBook,
                            onOpenDetail: { activeTileDetail = SelectedTileSheetItem(tile: tile) }
                        )
                        .modifier(TileReorderModifier(enabled: isEditingTiles, tile: tile) { dragged in
                            moveTile(dragged, before: tile)
                        })
                        .bentoSpan(tile.bentoSpan)
                        .transition(.scale(scale: 0.9).combined(with: .opacity))
                    }
                }
                .animation(theme.smooth, value: enabled)
            }

            if isEditingTiles {
                let hiddenTiles = DashboardTileKind.allCases.filter { !enabled.contains($0) }
                if !hiddenTiles.isEmpty {
                    addTray(hiddenTiles)
                        .transition(.move(edge: .bottom).combined(with: .opacity))
                }
            }
        }
        .animation(theme.smooth, value: isEditingTiles)
    }

    private func addTray(_ hiddenTiles: [DashboardTileKind]) -> some View {
        VStack(alignment: .leading, spacing: Theme.Space.m) {
            HStack {
                Label("可添加的磁贴", systemImage: "plus.square.on.square")
                    .font(.system(size: 13, weight: .semibold))
                    .foregroundStyle(.secondary)
                    .symbolRenderingMode(.hierarchical)
                Spacer()
                Text("\(hiddenTiles.count) 个")
                    .font(.system(size: 12))
                    .foregroundStyle(.tertiary)
            }
            LazyVGrid(columns: [GridItem(.adaptive(minimum: 200, maximum: 320), spacing: Theme.Space.m)], spacing: Theme.Space.m) {
                ForEach(hiddenTiles, id: \.self) { tile in
                    AddTileRow(tile: tile) {
                        withAnimation(theme.smooth) {
                            appState.dashboardPrefs.enabledTiles.append(tile)
                        }
                    }
                }
            }
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .statsCard(radius: Theme.Radius.card, padding: Theme.Space.l)
    }

    // MARK: - Tile Reordering

    private func moveTile(at index: Int, offset: Int) {
        var tiles = appState.dashboardPrefs.enabledTiles
        let target = index + offset
        guard tiles.indices.contains(index), tiles.indices.contains(target) else { return }
        withAnimation(theme.smooth) {
            tiles.swapAt(index, target)
            appState.dashboardPrefs.enabledTiles = tiles
        }
    }

    /// Drag-and-drop reorder: moves `dragged` to the slot currently held by `target`.
    private func moveTile(_ draggedRaw: String, before target: DashboardTileKind) {
        guard let dragged = DashboardTileKind(rawValue: draggedRaw), dragged != target else { return }
        var tiles = appState.dashboardPrefs.enabledTiles
        guard let from = tiles.firstIndex(of: dragged), let to = tiles.firstIndex(of: target) else { return }
        withAnimation(theme.smooth) {
            tiles.remove(at: from)
            tiles.insert(dragged, at: to)
            appState.dashboardPrefs.enabledTiles = tiles
        }
    }

    private func removeTile(_ tile: DashboardTileKind) {
        withAnimation(theme.smooth) {
            appState.dashboardPrefs.enabledTiles.removeAll { $0 == tile }
        }
    }

    // MARK: - Date Range Helpers

    private func shiftPeriod(by delta: Int) {
        let cal = Calendar.current
        withAnimation(theme.smooth) {
            switch periodMode {
            case .week:
                anchorDate = cal.date(byAdding: .day, value: delta * 7, to: anchorDate) ?? anchorDate
            case .month:
                anchorDate = cal.date(byAdding: .month, value: delta, to: anchorDate) ?? anchorDate
            case .year:
                anchorDate = cal.date(byAdding: .year, value: delta, to: anchorDate) ?? anchorDate
            case .heatmap:
                break
            }
        }
    }

    private var isCurrentPeriod: Bool {
        let b = currentPeriodBounds
        let today = Calendar.current.startOfDay(for: Date())
        return today >= b.start && today <= b.end
    }

    private var currentPeriodBounds: (start: Date, end: Date, prevStart: Date, prevEnd: Date) {
        let cal = Calendar.current
        let day = cal.startOfDay(for: anchorDate)
        switch periodMode {
        case .week:
            let weekday = cal.component(.weekday, from: day)
            let daysFromMonday = (weekday + 5) % 7
            let start = cal.date(byAdding: .day, value: -daysFromMonday, to: day) ?? day
            let end = cal.date(byAdding: .day, value: 6, to: start) ?? day
            let prevStart = cal.date(byAdding: .day, value: -7, to: start) ?? start
            let prevEnd = cal.date(byAdding: .day, value: -1, to: start) ?? start
            return (start, end, prevStart, prevEnd)
        case .month:
            let comps = cal.dateComponents([.year, .month], from: day)
            let start = cal.date(from: comps) ?? day
            let range = cal.range(of: .day, in: .month, for: start) ?? 1..<31
            let end = cal.date(byAdding: .day, value: range.count - 1, to: start) ?? day
            let prevStart = cal.date(byAdding: .month, value: -1, to: start) ?? start
            let prevEnd = cal.date(byAdding: .day, value: -1, to: start) ?? start
            return (start, end, prevStart, prevEnd)
        case .year:
            let year = cal.component(.year, from: day)
            let start = cal.date(from: DateComponents(year: year, month: 1, day: 1)) ?? day
            let end = cal.date(from: DateComponents(year: year, month: 12, day: 31)) ?? day
            let prevStart = cal.date(from: DateComponents(year: year - 1, month: 1, day: 1)) ?? start
            let prevEnd = cal.date(from: DateComponents(year: year - 1, month: 12, day: 31)) ?? start
            return (start, end, prevStart, prevEnd)
        case .heatmap:
            let start = cal.date(byAdding: .day, value: -181, to: day) ?? day
            let prevStart = cal.date(byAdding: .day, value: -363, to: day) ?? start
            let prevEnd = cal.date(byAdding: .day, value: -182, to: day) ?? start
            return (start, day, prevStart, prevEnd)
        }
    }

    private var periodRangeLabel: String {
        let cal = Calendar.current
        let bounds = currentPeriodBounds
        switch periodMode {
        case .week:
            let y1 = cal.component(.year, from: bounds.start)
            let y2 = cal.component(.year, from: bounds.end)
            let m1 = cal.component(.month, from: bounds.start)
            let d1 = cal.component(.day, from: bounds.start)
            let m2 = cal.component(.month, from: bounds.end)
            let d2 = cal.component(.day, from: bounds.end)
            let end = y1 == y2 ? "\(m2)月\(d2)日" : "\(y2)年\(m2)月\(d2)日"
            return "\(y1)年\(m1)月\(d1)日 – \(end)"
        case .month:
            let y = cal.component(.year, from: bounds.start)
            let m = cal.component(.month, from: bounds.start)
            return "\(y)年\(m)月"
        case .year:
            let y = cal.component(.year, from: bounds.start)
            return "\(y)年"
        case .heatmap:
            return "过去 26 周"
        }
    }

    // MARK: - Data Loading

    private func reloadStatistics() async {
        isLoading = true
        defer {
            isLoading = false
            hasLoaded = true
        }

        let cal = Calendar.current
        let bounds = currentPeriodBounds
        let allDaily = (try? await appState.readingTimeRepo.dailyTotals()) ?? []
        let dailyMap = Dictionary(uniqueKeysWithValues: allDaily.map { ($0.dateString, $0.seconds) })
        allDailyTotalsMap = dailyMap

        // Build period bars
        var bars: [ChartBarPoint] = []
        switch periodMode {
        case .week:
            let weekdayNames = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"]
            for i in 0..<7 {
                let d = cal.date(byAdding: .day, value: i, to: bounds.start) ?? bounds.start
                let key = ReadingTime.dateString(for: d)
                bars.append(ChartBarPoint(id: key, label: weekdayNames[i], seconds: dailyMap[key] ?? 0, startDateStr: key, endDateStr: key))
            }
        case .month:
            let range = cal.range(of: .day, in: .month, for: bounds.start) ?? 1..<31
            for dayNum in range {
                let d = cal.date(byAdding: .day, value: dayNum - 1, to: bounds.start) ?? bounds.start
                let key = ReadingTime.dateString(for: d)
                bars.append(ChartBarPoint(id: key, label: "\(dayNum)", seconds: dailyMap[key] ?? 0, startDateStr: key, endDateStr: key))
            }
        case .year:
            let year = cal.component(.year, from: bounds.start)
            for month in 1...12 {
                let prefix = String(format: "%04d-%02d", year, month)
                let startD = "\(prefix)-01"
                let endD = "\(prefix)-31"
                let sum = dailyMap.reduce(0) { acc, kv in
                    kv.key.hasPrefix(prefix) ? acc + kv.value : acc
                }
                let label = "\(month)月"
                bars.append(ChartBarPoint(id: prefix, label: label, seconds: sum, startDateStr: startD, endDateStr: endD))
            }
        case .heatmap:
            break
        }
        periodBars = bars

        // Compute all 13 tile metrics
        let totalSecs = (try? await appState.readingTimeRepo.totalSeconds()) ?? 0
        let streak = (try? await appState.readingTimeRepo.streakInfo()) ?? ReadingStreakInfo()
        let notesCount = (try? await appState.noteRepo.totalCount(includeBookmarks: false)) ?? 0
        let secsByBook = (try? await appState.readingTimeRepo.totalSecondsByBook()) ?? [:]
        let randomPair = try? await appState.noteRepo.randomHighlight()

        let startStr = ReadingTime.dateString(for: bounds.start)
        let endStr = ReadingTime.dateString(for: bounds.end)
        let prevStartStr = ReadingTime.dateString(for: bounds.prevStart)
        let prevEndStr = ReadingTime.dateString(for: bounds.prevEnd)

        let curPeriodSecs = dailyMap.reduce(0) { acc, kv in
            (kv.key >= startStr && kv.key <= endStr) ? acc + kv.value : acc
        }
        let prevPeriodSecs = dailyMap.reduce(0) { acc, kv in
            (kv.key >= prevStartStr && kv.key <= prevEndStr) ? acc + kv.value : acc
        }

        let today = cal.startOfDay(for: Date())
        let last7 = (0..<7).reversed().map { offset -> DailyReadingTotal in
            let d = cal.date(byAdding: .day, value: -offset, to: today) ?? today
            let k = ReadingTime.dateString(for: d)
            return DailyReadingTotal(dateString: k, seconds: dailyMap[k] ?? 0)
        }
        let last30 = (0..<30).reversed().map { offset -> DailyReadingTotal in
            let d = cal.date(byAdding: .day, value: -offset, to: today) ?? today
            let k = ReadingTime.dateString(for: d)
            return DailyReadingTotal(dateString: k, seconds: dailyMap[k] ?? 0)
        }

        let activeBooks = appState.books.filter { !$0.isDeleted }
        let finished = activeBooks.filter(\.isFinished).count
        let reading = activeBooks.filter(\.isReading).count
        let unread = activeBooks.filter(\.isUnread).count
        let avgProgress = activeBooks.isEmpty
            ? 0.0
            : activeBooks.reduce(0.0) { $0 + $1.readingPercentage } / Double(activeBooks.count)

        let topSummary: BookReadingSummary? = activeBooks
            .compactMap { book -> BookReadingSummary? in
                guard let secs = secsByBook[book.id], secs > 0 else { return nil }
                return BookReadingSummary(book: book, totalSeconds: secs, noteCount: appState.noteCountsByBook[book.id] ?? 0)
            }
            .max(by: { $0.totalSeconds < $1.totalSeconds })

        let continueBook: Book? = activeBooks
            .filter { !$0.isFinished }
            .sorted { ($0.lastReadTime ?? $0.updateTime) > ($1.lastReadTime ?? $1.updateTime) }
            .first ?? activeBooks.first

        metrics = StatisticsMetricsSnapshot(
            totalReadingSeconds: totalSecs,
            currentPeriodSeconds: curPeriodSecs,
            previousPeriodSeconds: prevPeriodSecs,
            streakInfo: streak,
            totalNotesCount: notesCount,
            last7Days: last7,
            last30Days: last30,
            topBook: topSummary,
            continueReadingBook: continueBook,
            randomHighlight: randomPair.map { (note: $0.0, book: $0.1) },
            finishedBooksCount: finished,
            readingBooksCount: reading,
            unreadBooksCount: unread,
            totalBooksCount: activeBooks.count,
            averageProgress: avgProgress
        )

        await loadBreakdown()
    }

    private func loadBreakdown() async {
        let filterStart: String
        let filterEnd: String
        if periodMode == .heatmap, let day = selectedHeatmapDate {
            filterStart = day
            filterEnd = day
        } else if let key = selectedBarKey, let bar = periodBars.first(where: { $0.id == key }) {
            filterStart = bar.startDateStr
            filterEnd = bar.endDateStr
        } else {
            let bounds = currentPeriodBounds
            filterStart = ReadingTime.dateString(for: bounds.start)
            filterEnd = ReadingTime.dateString(for: bounds.end)
        }

        let records = (try? await appState.readingTimeRepo.fetch(from: filterStart, to: filterEnd)) ?? []
        let bookLookup = Dictionary(uniqueKeysWithValues: appState.books.map { ($0.id, $0) })

        let groupedByBook = Dictionary(grouping: records, by: \.bookId)
        breakdownRecords = groupedByBook.compactMap { bookId, items -> ReadingBreakdownRow? in
            guard let book = bookLookup[bookId] else { return nil }
            let sum = items.reduce(0) { $0 + $1.seconds }
            guard sum > 0 else { return nil }
            let singleDate = (filterStart == filterEnd) ? filterStart : nil
            return ReadingBreakdownRow(
                id: "\(bookId)_\(filterStart)_\(filterEnd)",
                book: book,
                dateString: singleDate,
                seconds: sum,
                recordIds: items.map(\.id)
            )
        }
        .sorted { $0.seconds > $1.seconds }
    }

    private func deleteBreakdownRow(_ row: ReadingBreakdownRow) async {
        for recId in row.recordIds {
            try? await appState.readingTimeRepo.delete(id: recId)
        }
        deletedUndoEntry = row
        await appState.refreshNoteCountsAndReadingTimes()
        await reloadStatistics()
    }

    private func undoDeleteRecord() async {
        guard let undo = deletedUndoEntry else { return }
        let date = undo.dateString.flatMap { ReadingTime.parseDate($0) } ?? Date()
        try? await appState.readingTimeRepo.record(bookId: undo.book.id, seconds: undo.seconds, date: date)
        deletedUndoEntry = nil
        await appState.refreshNoteCountsAndReadingTimes()
        await reloadStatistics()
    }

    private func refreshRandomHighlight() async {
        if let pair = try? await appState.noteRepo.randomHighlight() {
            metrics.randomHighlight = (note: pair.0, book: pair.1)
        }
    }
}

// MARK: - Breakdown row

private struct BreakdownRowView: View {
    let row: StatisticsDashboardView.ReadingBreakdownRow
    let ratio: Double
    let share: Double
    let storage: AppStoragePaths
    let coverCacheBuster: Int
    let eInkMode: Bool
    let onOpen: () -> Void
    let onDelete: () -> Void

    @State private var hovering = false
    @StatsThemed private var theme
    @DSAmbient private var ambient

    var body: some View {
        HStack(spacing: Theme.Space.m) {
            HStack(spacing: 14) {
                BookCoverView(
                    title: row.book.title,
                    author: row.book.author,
                    coverURL: row.book.resolvedCoverURL(storage: storage),
                    showTitleOnDefault: true,
                    showAuthorOnDefault: false,
                    eInkMode: eInkMode,
                    cornerRadius: 5,
                    cacheBuster: coverCacheBuster
                )
                .frame(width: 40, height: 60)
                .dsShadow(Theme.Shadow.hairline)

                VStack(alignment: .leading, spacing: 6) {
                    HStack(alignment: .firstTextBaseline, spacing: 8) {
                        Text(row.book.title)
                            .font(Theme.Typography.serif(15))
                            .lineLimit(1)
                        if !row.book.author.isEmpty {
                            Text(row.book.author)
                                .font(.system(size: 12))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                    }
                    if let dateStr = row.dateString {
                        Text(StatsDateText.monthDayWeekday(dateStr))
                            .font(.system(size: 12))
                            .foregroundStyle(.tertiary)
                    }
                    ProgressCapsule(progress: ratio, height: 5, tint: ambient.tint(theme.ink[0]))
                }
                .frame(maxWidth: .infinity, alignment: .leading)
            }
            .contentShape(Rectangle())
            .onTapGesture(perform: onOpen)
            .accessibilityElement(children: .combine)
            .accessibilityAddTraits(.isButton)
            .accessibilityHint("打开这本书")

            VStack(alignment: .trailing, spacing: 2) {
                Text(UIFormatters.formatDuration(row.seconds))
                    .font(statsRounded(16))
                    .monospacedDigit()
                Text("\(Int((share * 100).rounded()))%")
                    .font(.system(size: 12))
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
            }
            .frame(minWidth: 84, alignment: .trailing)

            Button(role: .destructive, action: onDelete) {
                Image(systemName: "trash")
                    .foregroundStyle(hovering && !ambient.eInk ? Theme.danger : Color.secondary)
            }
            .buttonStyle(.dsQuietIcon)
            .opacity(hovering ? 1 : 0.35)
            .help("删除该段阅读记录")
            .accessibilityLabel("删除《\(row.book.title)》的阅读记录")
        }
        .padding(.horizontal, Theme.Space.m)
        .padding(.vertical, Theme.Space.s)
        .background(
            RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                .fill(hovering ? Theme.Surface.hover : Color.clear)
        )
        .contentShape(Rectangle())
        .onHover { hovering = $0 }
        .animation(theme.snappy, value: hovering)
        .contextMenu {
            Button("打开书籍", systemImage: "book", action: onOpen)
            Divider()
            Button("删除阅读记录", systemImage: "trash", role: .destructive, action: onDelete)
        }
    }
}

// MARK: - Add-tile row

private struct AddTileRow: View {
    let tile: DashboardTileKind
    let action: () -> Void
    @State private var hovering = false
    @StatsThemed private var theme
    @DSAmbient private var ambient

    var body: some View {
        Button(action: action) {
            HStack(spacing: 10) {
                IconTile(tile.systemImage, tint: theme.tint(for: tile.styleFamily)[0], size: 30)
                Text(tile.tileTitle)
                    .font(.system(size: 13, weight: .medium))
                    .foregroundStyle(.primary)
                    .lineLimit(1)
                Spacer(minLength: 4)
                Image(systemName: "plus.circle.fill")
                    .font(.system(size: 16, weight: .medium))
                    .symbolRenderingMode(.hierarchical)
                    .foregroundStyle(ambient.tint(theme.ink[0]))
            }
            .padding(.horizontal, 10)
            .frame(minHeight: 46)
            .background(
                RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                    .fill(hovering ? Theme.Surface.pressed : ambient.surface(.inset))
            )
            .overlay {
                if ambient.eInk {
                    RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous)
                        .strokeBorder(Color.primary, lineWidth: 0.75)
                }
            }
            .contentShape(RoundedRectangle(cornerRadius: Theme.Radius.control, style: .continuous))
        }
        .buttonStyle(.plain)
        .onHover { hovering = $0 }
        .animation(theme.snappy, value: hovering)
        .help("添加「\(tile.tileTitle)」到看板")
        .accessibilityLabel("添加「\(tile.tileTitle)」")
    }
}

// MARK: - Tile drag & drop

private struct TileReorderModifier: ViewModifier {
    let enabled: Bool
    let tile: DashboardTileKind
    let onDrop: (String) -> Void
    @State private var targeted = false
    @DSAmbient private var ambient

    func body(content: Content) -> some View {
        if enabled {
            content
                .draggable(tile.rawValue)
                .dropDestination(for: String.self) { items, _ in
                    guard let first = items.first else { return false }
                    onDrop(first)
                    return true
                } isTargeted: { targeted = $0 }
                .overlay {
                    if targeted {
                        RoundedRectangle(cornerRadius: Theme.Radius.card, style: .continuous)
                            .strokeBorder(ambient.accent, lineWidth: 2.5)
                            .allowsHitTesting(false)
                    }
                }
        } else {
            content
        }
    }
}
