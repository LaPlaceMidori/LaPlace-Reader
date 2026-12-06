package com.laplacereader.android.ui.statistics

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.core.model.HeatmapDayCell
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters

private data class HeatmapGridCell(
    val date: LocalDate,
    val dateString: String,
    val seconds: Int,
    val intensityLevel: Int,
    val isFuture: Boolean,
    val isToday: Boolean
)

/**
 * 原生 Compose 阅读日历热力图（v2 极简无边框版）：
 * - 顶部左侧展示简洁标题「日历」，点击任意日期格子后右上角静默更新当日日期与阅读时长；
 * - 无常驻教学提示条与关闭按钮，周一为首行，支持横向平滑回溯全年 52 周并默认定位在最近 ~22 周；
 * - 完整适配暖纸浅色、深墨深色、OLED 与黑白墨水屏模式。
 */
@Composable
fun ReadingHeatmapCanvas(
    dailySecondsByDate: Map<String, Int>,
    selectedDateString: String?,
    onSelectDate: (String?) -> Unit,
    modifier: Modifier = Modifier,
    weeksCount: Int = 52,
    visibleWeeksTarget: Int = 22,
    cellGap: Dp = 3.dp,
    showSectionHeader: Boolean = true
) {
    val tokens = LocalLaPlaceTokens.current
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val scrollState = rememberScrollState()
    val today = remember { LocalDate.now() }

    val columns: List<List<HeatmapGridCell>> = remember(dailySecondsByDate, weeksCount, today) {
        val endSunday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        val totalDays = weeksCount * 7
        val startMonday = endSunday.minusDays((totalDays - 1).toLong())
        val maxSeconds = maxOf(1800, dailySecondsByDate.values.maxOrNull() ?: 1800)

        List(weeksCount) { weekIndex ->
            List(7) { dayIndex ->
                val date = startMonday.plusDays((weekIndex * 7 + dayIndex).toLong())
                val key = date.format(DateTimeFormatter.ISO_LOCAL_DATE)
                val secs = dailySecondsByDate[key] ?: 0
                val isFuture = date.isAfter(today)
                val level = if (isFuture || secs <= 0) {
                    0
                } else {
                    val ratio = secs.toDouble() / maxSeconds.toDouble()
                    when {
                        ratio < 0.25 -> 1
                        ratio < 0.50 -> 2
                        ratio < 0.75 -> 3
                        else -> 4
                    }
                }
                HeatmapGridCell(
                    date = date,
                    dateString = key,
                    seconds = secs,
                    intensityLevel = level,
                    isFuture = isFuture,
                    isToday = date == today
                )
            }
        }
    }

    val monthLabels: List<String> = remember(columns) {
        var lastLabelCol = -10
        List(columns.size) { colIdx ->
            val firstDay = columns[colIdx].first().date
            val month = firstDay.monthValue
            val isMonthStart = if (colIdx == 0) {
                true
            } else {
                columns[colIdx - 1].first().date.monthValue != month
            }
            if (isMonthStart && colIdx - lastLabelCol >= 3) {
                lastLabelCol = colIdx
                "${month}月"
            } else {
                ""
            }
        }
    }

    val emptyCellColor = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        colorScheme.surfaceContainerHigh
    }

    fun colorForLevel(level: Int): Color {
        if (tokens.isEInk) {
            return when (level) {
                0 -> tokens.surfaceCanvas
                1 -> Color(0xFFD6D6D6)
                2 -> Color(0xFFA0A0A0)
                3 -> Color(0xFF5A5A5A)
                else -> tokens.textPrimary
            }
        }
        return when (level) {
            0 -> emptyCellColor
            1 -> tokens.accent.copy(alpha = if (tokens.isDark) 0.28f else 0.22f)
            2 -> tokens.accent.copy(alpha = if (tokens.isDark) 0.50f else 0.46f)
            3 -> tokens.accent.copy(alpha = if (tokens.isDark) 0.76f else 0.72f)
            else -> tokens.accent
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (showSectionHeader) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "日历",
                    style = MaterialTheme.typography.titleMedium,
                    color = tokens.textPrimary,
                    maxLines = 1
                )

                if (selectedDateString != null) {
                    val secs = dailySecondsByDate[selectedDateString] ?: 0
                    val conciseLabel = remember(selectedDateString, secs) {
                        "${formatHeatmapShortDateZh(selectedDateString)} · ${formatHeatmapDurationZh(secs)}"
                    }
                    Text(
                        text = conciseLabel,
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = tokens.textSecondary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val visibleCols = visibleWeeksTarget.coerceIn(14, weeksCount)
            val computedCellSize = ((maxWidth - cellGap * (visibleCols - 1)) / visibleCols)
                .coerceIn(11.dp, 18.dp)

            val cellSizePx = with(density) { computedCellSize.toPx() }
            val gapPx = with(density) { cellGap.toPx() }
            val stepPx = cellSizePx + gapPx
            val canvasWidthDp = computedCellSize * weeksCount + cellGap * (weeksCount - 1)
            val canvasHeightDp = computedCellSize * 7 + cellGap * 6
            val monthHeaderHeight = 18.dp

            LaunchedEffect(columns.size, maxWidth) {
                if (scrollState.maxValue > 0) {
                    scrollState.scrollTo(scrollState.maxValue)
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(scrollState),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                // 月份标签行
                Box(
                    modifier = Modifier
                        .width(canvasWidthDp)
                        .height(monthHeaderHeight)
                ) {
                    monthLabels.forEachIndexed { colIdx, label ->
                        if (label.isNotEmpty()) {
                            val offsetX = (computedCellSize + cellGap) * colIdx
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelSmall.tabular().copy(fontSize = 11.sp),
                                color = tokens.textTertiary,
                                maxLines = 1,
                                modifier = Modifier.padding(start = offsetX)
                            )
                        }
                    }
                }

                // 圆角热力格子画布
                Canvas(
                    modifier = Modifier
                        .width(canvasWidthDp)
                        .height(canvasHeightDp)
                        .pointerInput(columns, selectedDateString, stepPx) {
                            detectTapGestures { offset ->
                                val col = (offset.x / stepPx).toInt()
                                val row = (offset.y / stepPx).toInt()
                                if (col in columns.indices && row in 0 until 7) {
                                    val cell = columns[col][row]
                                    if (!cell.isFuture) {
                                        onSelectDate(
                                            if (selectedDateString == cell.dateString) null else cell.dateString
                                        )
                                    }
                                }
                            }
                        }
                ) {
                    val cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    val selectedStrokePx = 1.8.dp.toPx()
                    val eInkStrokePx = 1.dp.toPx()

                    columns.forEachIndexed { colIdx, week ->
                        val left = colIdx * stepPx
                        week.forEachIndexed { rowIdx, cell ->
                            if (cell.isFuture) return@forEachIndexed
                            val top = rowIdx * stepPx
                            val fill = colorForLevel(cell.intensityLevel)

                            drawRoundRect(
                                color = fill,
                                topLeft = Offset(left, top),
                                size = Size(cellSizePx, cellSizePx),
                                cornerRadius = cornerRadius
                            )

                            when {
                                selectedDateString == cell.dateString -> {
                                    drawRoundRect(
                                        color = tokens.textPrimary,
                                        topLeft = Offset(left, top),
                                        size = Size(cellSizePx, cellSizePx),
                                        cornerRadius = cornerRadius,
                                        style = Stroke(width = selectedStrokePx)
                                    )
                                }
                                tokens.isEInk -> {
                                    drawRoundRect(
                                        color = tokens.textPrimary,
                                        topLeft = Offset(left, top),
                                        size = Size(cellSizePx, cellSizePx),
                                        cornerRadius = cornerRadius,
                                        style = Stroke(width = eInkStrokePx)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

internal fun formatHeatmapShortDateZh(dateString: String): String {
    val date = runCatching { LocalDate.parse(dateString) }.getOrNull() ?: return dateString
    val today = LocalDate.now()
    return if (date.year == today.year) {
        "${date.monthValue}月${date.dayOfMonth}日"
    } else {
        "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
    }
}

private fun formatHeatmapDurationZh(seconds: Int): String {
    if (seconds <= 0) return "未阅读"
    val mins = seconds / 60
    if (mins <= 0) return "<1分"
    val h = mins / 60
    val m = mins % 60
    return when {
        h <= 0 -> "${m}分"
        m == 0 -> "${h}小时"
        else -> "${h}小时${m}分"
    }
}

internal fun formatHeatmapDateZh(dateString: String): String {
    val date = runCatching { LocalDate.parse(dateString) }.getOrNull() ?: return dateString
    val weekday = when (date.dayOfWeek) {
        DayOfWeek.MONDAY -> "周一"
        DayOfWeek.TUESDAY -> "周二"
        DayOfWeek.WEDNESDAY -> "周三"
        DayOfWeek.THURSDAY -> "周四"
        DayOfWeek.FRIDAY -> "周五"
        DayOfWeek.SATURDAY -> "周六"
        DayOfWeek.SUNDAY -> "周日"
    }
    return "${date.year}年${date.monthValue}月${date.dayOfMonth}日 $weekday"
}

@Suppress("unused")
internal fun heatmapCellsToMap(cells: List<HeatmapDayCell>): Map<String, Int> =
    cells.associate { it.dateString to it.seconds }
