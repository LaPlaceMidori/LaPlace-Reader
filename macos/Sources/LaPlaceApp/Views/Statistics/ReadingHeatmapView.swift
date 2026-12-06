import LaPlaceCore
import LaPlaceUI
import SwiftUI

/// Half-year reading activity heatmap with rounded cells, hover tooltips and a legend.
/// Clicking a day selects / deselects it to filter the books read on that day.
public struct ReadingHeatmapView: View {
    public let dailyTotals: [String: Int]
    public let selectedDateString: String?
    public let eInkMode: Bool
    public let onSelectDate: (String?) -> Void

    private let weeksCount: Int = 26
    private let spacing: CGFloat = 4
    private let labelColumnWidth: CGFloat = 32

    @StatsThemed private var theme
    @DSAmbient private var ambient
    @Environment(\.colorScheme) private var scheme
    @State private var availableWidth: CGFloat = 640
    @State private var hoveredId: String?

    public init(
        dailyTotals: [String: Int],
        selectedDateString: String?,
        eInkMode: Bool,
        onSelectDate: @escaping (String?) -> Void
    ) {
        self.dailyTotals = dailyTotals
        self.selectedDateString = selectedDateString
        self.eInkMode = eInkMode
        self.onSelectDate = onSelectDate
    }

    private struct DayCell: Identifiable {
        let id: String
        let date: Date
        let seconds: Int
        let isFuture: Bool
        let isToday: Bool
    }

    private var gridColumns: [[DayCell]] {
        let calendar = Calendar.current
        let today = calendar.startOfDay(for: Date())
        let weekday = calendar.component(.weekday, from: today) // 1 = Sun ... 7 = Sat
        let endSunday = calendar.date(byAdding: .day, value: 7 - weekday, to: today) ?? today
        let totalDays = weeksCount * 7
        let startDate = calendar.date(byAdding: .day, value: -(totalDays - 1), to: endSunday) ?? today

        var columns: [[DayCell]] = []
        columns.reserveCapacity(weeksCount)
        for week in 0..<weeksCount {
            var weekCells: [DayCell] = []
            weekCells.reserveCapacity(7)
            for day in 0..<7 {
                let date = calendar.date(byAdding: .day, value: week * 7 + day, to: startDate) ?? today
                let key = ReadingTime.dateString(for: date, calendar: calendar)
                weekCells.append(DayCell(
                    id: key,
                    date: date,
                    seconds: dailyTotals[key] ?? 0,
                    isFuture: date > today,
                    isToday: date == today
                ))
            }
            columns.append(weekCells)
        }
        return columns
    }

    private var maxSeconds: Int {
        max(1800, dailyTotals.values.max() ?? 1800)
    }

    private var cellSize: CGFloat {
        let usable = availableWidth - labelColumnWidth - spacing - spacing * CGFloat(weeksCount - 1)
        return min(26, max(12, (usable / CGFloat(weeksCount)).rounded(.down)))
    }

    public var body: some View {
        let columns = gridColumns
        let size = cellSize
        VStack(alignment: .leading, spacing: 14) {
            ScrollView(.horizontal, showsIndicators: false) {
                HStack(alignment: .top, spacing: spacing) {
                    VStack(alignment: .trailing, spacing: spacing) {
                        Color.clear.frame(width: labelColumnWidth, height: 16)
                        ForEach(0..<7, id: \.self) { idx in
                            Text(weekdayShortLabel(idx))
                                .font(.system(size: 11, weight: .medium))
                                .foregroundStyle(.tertiary)
                                .frame(width: labelColumnWidth, height: size, alignment: .trailing)
                        }
                    }

                    ForEach(Array(columns.enumerated()), id: \.offset) { colIdx, week in
                        let columnHovered = week.contains { $0.id == hoveredId }
                        VStack(alignment: .leading, spacing: spacing) {
                            Text(monthHeader(for: columns, columnIndex: colIdx))
                                .font(.system(size: 11, weight: .medium))
                                .foregroundStyle(.secondary)
                                .fixedSize()
                                .frame(width: size, height: 16, alignment: .leading)

                            ForEach(week) { cell in
                                cellView(cell, size: size, column: colIdx)
                                    .zIndex(hoveredId == cell.id ? 2 : 0)
                            }
                        }
                        .zIndex(columnHovered ? 3 : 0)
                    }
                }
                .padding(.top, 2)
                .padding(.bottom, 4)
            }
            .scrollClipDisabled()
            .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { availableWidth = $0 }

            legendRow
        }
    }

    // MARK: Cells

    @ViewBuilder
    private func cellView(_ cell: DayCell, size: CGFloat, column: Int) -> some View {
        let isSelected = selectedDateString == cell.id
        let radius = max(3, size * 0.28)
        let shape = RoundedRectangle(cornerRadius: radius, style: .continuous)
        shape
            .fill(cellColor(for: cell))
            .frame(width: size, height: size)
            .overlay {
                if isSelected {
                    shape.strokeBorder(Color.primary, lineWidth: 2)
                } else if cell.isToday {
                    shape.strokeBorder(ambient.accent.opacity(0.75), lineWidth: 1.25)
                } else if eInkMode && !cell.isFuture {
                    shape.strokeBorder(Color.primary.opacity(0.3), lineWidth: 0.5)
                }
            }
            .scaleEffect(hoveredId == cell.id && !eInkMode ? 1.18 : 1)
            .opacity(cell.isFuture ? 0.35 : 1)
            .animation(theme.snappy, value: hoveredId)
            .contentShape(Rectangle())
            .onHover { inside in
                guard !cell.isFuture else { return }
                if inside { hoveredId = cell.id } else if hoveredId == cell.id { hoveredId = nil }
            }
            .onTapGesture {
                guard !cell.isFuture else { return }
                onSelectDate(selectedDateString == cell.id ? nil : cell.id)
            }
            .overlay(alignment: tooltipAlignment(column)) {
                if hoveredId == cell.id {
                    tooltip(for: cell)
                        .fixedSize()
                        .offset(y: -(size + 14))
                        .allowsHitTesting(false)
                        .transition(.opacity)
                }
            }
            .accessibilityElement()
            .accessibilityLabel("\(StatsDateText.monthDayWeekday(cell.id))，\(cell.seconds > 0 ? UIFormatters.formatDuration(cell.seconds) : "未阅读")")
            .accessibilityAddTraits(.isButton)
    }

    private func tooltipAlignment(_ column: Int) -> Alignment {
        if column < 3 { return .topLeading }
        if column > weeksCount - 4 { return .topTrailing }
        return .top
    }

    private func tooltip(for cell: DayCell) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(StatsDateText.monthDayWeekday(cell.id))
                .font(.system(size: 11, weight: .medium))
                .foregroundStyle(.secondary)
            Text(cell.seconds > 0 ? UIFormatters.formatDuration(cell.seconds) : "未阅读")
                .font(statsRounded(14, .bold))
                .monospacedDigit()
                .foregroundStyle(eInkMode || cell.seconds == 0 ? AnyShapeStyle(Color.primary) : AnyShapeStyle(ambient.accentGradient))
        }
        .padding(.horizontal, 10)
        .padding(.vertical, 6)
        .dsGlassRounded(radius: Theme.Radius.chip + 2)
    }

    // MARK: Legend

    private var legendRow: some View {
        HStack(spacing: 6) {
            if let selected = selectedDateString {
                let secs = dailyTotals[selected] ?? 0
                HStack(spacing: 6) {
                    Image(systemName: "calendar")
                        .font(.system(size: 12, weight: .medium))
                        .foregroundStyle(ambient.accent)
                    Text("\(StatsDateText.monthDayWeekday(selected)) · \(secs > 0 ? UIFormatters.formatDuration(secs) : "未阅读")")
                        .font(.system(size: 12, weight: .semibold))
                        .monospacedDigit()
                    Button {
                        onSelectDate(nil)
                    } label: {
                        Image(systemName: "xmark")
                            .font(.system(size: 11, weight: .bold))
                    }
                    .buttonStyle(.dsQuietIcon)
                    .help("清除日期筛选")
                    .accessibilityLabel("清除日期筛选")
                }
            }

            Spacer(minLength: 12)

            LPHeatmapLegend()
                .transformEnvironment(\.lpAppearance) { if eInkMode { $0.eInk = true } }
        }
        .accessibilityElement(children: .contain)
    }

    // MARK: Helpers

    private func weekdayShortLabel(_ index: Int) -> String {
        switch index {
        case 1: return "周一"
        case 3: return "周三"
        case 5: return "周五"
        default: return ""
        }
    }

    private func monthHeader(for columns: [[DayCell]], columnIndex: Int) -> String {
        guard let firstDay = columns[columnIndex].first else { return "" }
        let calendar = Calendar.current
        let month = calendar.component(.month, from: firstDay.date)
        if columnIndex == 0 {
            // Avoid colliding with column 1 if column 1 already starts a new month
            if columns.count > 1, let nextFirst = columns[1].first,
               calendar.component(.month, from: nextFirst.date) != month {
                return ""
            }
            return "\(month)月"
        }
        if let prevFirst = columns[columnIndex - 1].first,
           calendar.component(.month, from: prevFirst.date) != month {
            return "\(month)月"
        }
        return ""
    }

    private func intensityLevel(for seconds: Int) -> Int {
        guard seconds > 0 else { return 0 }
        let ratio = Double(seconds) / Double(maxSeconds)
        if ratio < 0.25 { return 1 }
        if ratio < 0.50 { return 2 }
        if ratio < 0.75 { return 3 }
        return 4
    }

    private func cellColor(for cell: DayCell) -> Color {
        if cell.isFuture { return Color.primary.opacity(0.05) }
        return levelColor(intensityLevel(for: cell.seconds))
    }

    private func levelColor(_ level: Int) -> Color {
        LPHeatmapScale.color(
            level: level,
            accent: ambient.accent,
            isDark: scheme == .dark,
            eInk: eInkMode || ambient.eInk
        )
    }
}
