package com.laplacereader.android.ui.statistics

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.android.designsystem.BookCoverThumbnail
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.android.ui.common.formatProgressPercent
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.DailyReadingPoint
import com.laplacereader.core.model.ReadingDashboardStats
import com.laplacereader.core.model.StatsTileKind
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

internal data class StatsBarDatum(
    val id: String,
    val axisLabel: String,
    val tooltipText: String,
    val seconds: Int,
    val isCurrentSlot: Boolean = false
)

internal enum class StatsSectionKind(
    val title: String,
    val tileKind: StatsTileKind
) {
    TIME("阅读时长", StatsTileKind.PERIOD_SUMMARY),
    SUMMARY("数据概览", StatsTileKind.READING_DAYS_TOTAL),
    HEATMAP("阅读日历", StatsTileKind.READING_DURATION_LAST_30),
    TOP_BOOKS("常读书籍", StatsTileKind.TOP_BOOK),
    STREAK("连续天数", StatsTileKind.READING_STREAK),
    COMPLETION("完读进度", StatsTileKind.COMPLETION_PROGRESS),
    RANDOM_HIGHLIGHT("随机书摘", StatsTileKind.RANDOM_HIGHLIGHT),
    CONTINUE_READING("继续阅读", StatsTileKind.CONTINUE_READING);

    companion object {
        val defaultSections: List<StatsSectionKind> = listOf(
            TIME,
            SUMMARY,
            HEATMAP,
            TOP_BOOKS
        )

        val defaultTiles: List<StatsTileKind> = defaultSections.map { it.tileKind }

        fun resolveEnabled(persistedTiles: List<StatsTileKind>): List<StatsSectionKind> {
            if (persistedTiles == StatsTileKind.defaultEnabled) {
                return defaultSections
            }
            return persistedTiles
                .mapNotNull { kind -> entries.firstOrNull { it.tileKind == kind } }
                .distinct()
        }
    }
}

/**
 * 极简圆角阅读时长柱状图（v2 原生 Canvas 实现）：
 * - 去除杂乱的 Y 轴数字网格刻度，仅保留一条安静的活跃均值虚线；
 * - 圆角柱体在默认态使用柔和主题色容器填充，当日/选中柱体高亮为主色调（墨水屏使用纯黑实心与描边区分）；
 * - 点击任意柱体即可高亮并在上方静默浮现数值胶囊。
 */
@Composable
internal fun ReadingBarChart(
    bars: List<StatsBarDatum>,
    selectedBarId: String?,
    onSelectBar: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val colorScheme = MaterialTheme.colorScheme

    val maxSeconds = remember(bars) {
        val rawMax = bars.maxOfOrNull { it.seconds } ?: 0
        if (rawMax <= 0) 60 else (rawMax * 1.08).roundToInt()
    }
    val averageSeconds = remember(bars) {
        val active = bars.filter { it.seconds > 0 }
        if (active.isEmpty()) 0 else active.sumOf { it.seconds } / active.size
    }
    val pickedIndex = remember(bars, selectedBarId) {
        if (selectedBarId == null) -1 else bars.indexOfFirst { it.id == selectedBarId }
    }

    val dashEffect = remember { PathEffect.dashPathEffect(floatArrayOf(8f, 8f), 0f) }

    val normalBarColor = if (tokens.isEInk) tokens.surfaceCanvas else tokens.accentContainer
    val activeBarColor = tokens.accent
    val zeroStubColor = if (tokens.isEInk) tokens.surfaceCanvas else colorScheme.surfaceContainerHighest
    val avgLineColor = if (tokens.isEInk) tokens.textPrimary else tokens.textTertiary.copy(alpha = 0.45f)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .height(166.dp)
        ) {
            val topBubbleClearance = 30.dp
            val plotHeight = 136.dp

            Canvas(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(plotHeight)
                    .pointerInput(bars) {
                        detectTapGestures { offset ->
                            if (bars.isEmpty()) return@detectTapGestures
                            val slotW = size.width.toFloat() / bars.size
                            val idx = (offset.x / slotW).toInt().coerceIn(0, bars.lastIndex)
                            onSelectBar(bars[idx].id)
                        }
                    }
            ) {
                if (bars.isEmpty()) return@Canvas
                val w = size.width
                val h = size.height

                // 安静的均值虚线
                if (averageSeconds > 0 && maxSeconds > 0) {
                    val avgY = (h - (averageSeconds.toFloat() / maxSeconds.toFloat()) * h)
                        .coerceIn(2.dp.toPx(), h - 4.dp.toPx())
                    drawLine(
                        color = avgLineColor,
                        start = Offset(0f, avgY),
                        end = Offset(w, avgY),
                        strokeWidth = 1.25.dp.toPx(),
                        pathEffect = dashEffect
                    )
                }

                val slotW = w / bars.size
                val barGapRatio = when {
                    bars.size >= 24 -> 0.72f
                    bars.size >= 10 -> 0.66f
                    else -> 0.56f
                }
                val barW = (slotW * barGapRatio).coerceIn(4.dp.toPx(), 32.dp.toPx())
                val topRadiusPx = when {
                    bars.size >= 24 -> 4.dp.toPx()
                    else -> 8.dp.toPx()
                }.coerceAtMost(barW / 2f)
                val bottomRadiusPx = (3.dp.toPx()).coerceAtMost(barW / 2f)
                val stubHeightPx = 3.dp.toPx()
                val eInkStrokePx = 1.25.dp.toPx()

                bars.forEachIndexed { idx, bar ->
                    val left = idx * slotW + (slotW - barW) / 2f
                    val isHighlighted = when {
                        pickedIndex >= 0 -> idx == pickedIndex
                        else -> bar.isCurrentSlot && bar.seconds > 0
                    }

                    if (bar.seconds > 0) {
                        val barH = ((bar.seconds.toFloat() / maxSeconds.toFloat()) * h)
                            .coerceIn(6.dp.toPx(), h)
                        val top = h - barH
                        val rectPath = Path().apply {
                            addRoundRect(
                                RoundRect(
                                    rect = Rect(left, top, left + barW, h),
                                    topLeft = CornerRadius(topRadiusPx, topRadiusPx),
                                    topRight = CornerRadius(topRadiusPx, topRadiusPx),
                                    bottomLeft = CornerRadius(bottomRadiusPx, bottomRadiusPx),
                                    bottomRight = CornerRadius(bottomRadiusPx, bottomRadiusPx)
                                )
                            )
                        }
                        drawPath(
                            path = rectPath,
                            color = if (isHighlighted) activeBarColor else normalBarColor
                        )
                        if (tokens.isEInk && !isHighlighted) {
                            drawPath(
                                path = rectPath,
                                color = tokens.textPrimary,
                                style = Stroke(width = eInkStrokePx)
                            )
                        }
                    } else {
                        val top = h - stubHeightPx
                        val stubCorner = CornerRadius(2.dp.toPx(), 2.dp.toPx())
                        drawRoundRect(
                            color = if (isHighlighted && !tokens.isEInk) activeBarColor.copy(alpha = 0.5f) else zeroStubColor,
                            topLeft = Offset(left, top),
                            size = Size(barW, stubHeightPx),
                            cornerRadius = stubCorner
                        )
                        if (tokens.isEInk) {
                            drawRoundRect(
                                color = tokens.textPrimary,
                                topLeft = Offset(left, top),
                                size = Size(barW, stubHeightPx),
                                cornerRadius = stubCorner,
                                style = Stroke(width = 1.dp.toPx())
                            )
                        }
                    }
                }
            }

            // 点击柱体上方浮现的静默数值胶囊（自动防裁切）
            if (pickedIndex in bars.indices) {
                val picked = bars[pickedIndex]
                val fractionX = (pickedIndex + 0.5f) / bars.size.coerceAtLeast(1)
                val barHeightFraction = if (picked.seconds > 0) {
                    (picked.seconds.toFloat() / maxSeconds.toFloat()).coerceIn(0.05f, 1f)
                } else {
                    0.04f
                }

                Layout(
                    content = {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (tokens.isEInk) tokens.surfaceCanvas else colorScheme.inverseSurface,
                            contentColor = if (tokens.isEInk) tokens.textPrimary else colorScheme.inverseOnSurface,
                            border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                            tonalElevation = 0.dp,
                            shadowElevation = 0.dp
                        ) {
                            Text(
                                text = picked.tooltipText,
                                style = MaterialTheme.typography.labelSmall.tabular().copy(fontSize = 12.sp),
                                maxLines = 1,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { measurables, constraints ->
                    val placeable = measurables.first().measure(
                        constraints.copy(minWidth = 0, minHeight = 0)
                    )
                    val totalW = constraints.maxWidth
                    val totalH = constraints.maxHeight
                    val plotPx = plotHeight.roundToPx()
                    val clearancePx = topBubbleClearance.roundToPx()
                    val gapPx = 6.dp.roundToPx()

                    val barTopY = clearancePx + plotPx - (barHeightFraction * plotPx).roundToInt()
                    val desiredY = (barTopY - placeable.height - gapPx).coerceIn(0, (totalH - placeable.height).coerceAtLeast(0))
                    val centerX = (totalW * fractionX).roundToInt()
                    val desiredX = (centerX - placeable.width / 2).coerceIn(0, (totalW - placeable.width).coerceAtLeast(0))

                    layout(totalW, totalH) {
                        placeable.placeRelative(desiredX, desiredY)
                    }
                }
            }
        }

        // X 轴标签行（精确居中定位，避免 30 天模式下双位日期折行）
        if (bars.isNotEmpty()) {
            val labeledEntries = remember(bars) {
                bars.mapIndexedNotNull { idx, bar ->
                    if (bar.axisLabel.isNotBlank()) idx to bar else null
                }
            }
            Layout(
                content = {
                    labeledEntries.forEach { (_, bar) ->
                        val isEmphasis = if (selectedBarId != null) {
                            bar.id == selectedBarId
                        } else {
                            bar.isCurrentSlot
                        }
                        Text(
                            text = bar.axisLabel,
                            style = MaterialTheme.typography.labelSmall.tabular().copy(
                                fontSize = 12.sp,
                                fontWeight = if (isEmphasis) FontWeight.SemiBold else FontWeight.Normal
                            ),
                            color = if (isEmphasis) tokens.textPrimary else tokens.textTertiary,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(18.dp)
            ) { measurables, constraints ->
                val childConstraints = constraints.copy(minWidth = 0, minHeight = 0)
                val placeables = measurables.map { it.measure(childConstraints) }
                val totalW = constraints.maxWidth
                val totalH = constraints.maxHeight
                val count = bars.size.coerceAtLeast(1)

                layout(totalW, totalH) {
                    placeables.forEachIndexed { i, placeable ->
                        val barIdx = labeledEntries[i].first
                        val centerX = ((barIdx + 0.5f) / count * totalW).roundToInt()
                        val x = (centerX - placeable.width / 2)
                            .coerceIn(0, (totalW - placeable.width).coerceAtLeast(0))
                        val y = ((totalH - placeable.height) / 2).coerceAtLeast(0)
                        placeable.placeRelative(x, y)
                    }
                }
            }
        }
    }
}

/**
 * 连续天数可选模块（静谧暖纸排版，无彩色边框）。
 */
@Composable
internal fun StreakEditorialSection(
    stats: ReadingDashboardStats,
    dailySecondsByDate: Map<String, Int>,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val colorScheme = MaterialTheme.colorScheme
    val today = remember { LocalDate.now() }
    val last7Points = remember(dailySecondsByDate, today) {
        buildTrailingDailyPoints(dailySecondsByDate, today, 7)
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "连续",
                style = MaterialTheme.typography.titleMedium,
                color = tokens.textPrimary
            )
            Text(
                text = "最长 ${stats.streak.longestStreakDays} 天",
                style = MaterialTheme.typography.bodySmall.tabular(),
                color = tokens.textTertiary
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = buildAnnotatedString {
                    withStyle(
                        SpanStyle(
                            fontSize = 32.sp,
                            fontWeight = FontWeight.Normal,
                            color = tokens.textPrimary
                        )
                    ) {
                        append(stats.streak.currentStreakDays.toString())
                    }
                    withStyle(
                        SpanStyle(
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Normal,
                            color = tokens.textSecondary
                        )
                    ) {
                        append(" 天")
                    }
                },
                style = MaterialTheme.typography.headlineLarge.tabular()
            )

            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                last7Points.forEachIndexed { idx, pt ->
                    val active = pt.seconds > 0
                    val isToday = idx == last7Points.lastIndex
                    Box(
                        modifier = Modifier
                            .size(12.dp)
                            .clip(CircleShape)
                            .background(
                                when {
                                    active -> tokens.accent
                                    tokens.isEInk -> tokens.surfaceCanvas
                                    else -> colorScheme.surfaceContainerHigh
                                }
                            )
                            .then(
                                when {
                                    tokens.isEInk && !active ->
                                        Modifier.border(1.25.dp, tokens.textPrimary, CircleShape)
                                    isToday && !active ->
                                        Modifier.border(1.5.dp, tokens.accent, CircleShape)
                                    else -> Modifier
                                }
                            )
                    )
                }
            }
        }
    }
}

/**
 * 完读进度可选模块（单主题色极简进度环）。
 */
@Composable
internal fun CompletionEditorialSection(
    stats: ReadingDashboardStats,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val colorScheme = MaterialTheme.colorScheme
    val ratio = if (stats.totalBooks > 0) {
        stats.finishedBooks.toFloat() / stats.totalBooks.toFloat()
    } else {
        0f
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "完读",
            style = MaterialTheme.typography.titleMedium,
            color = tokens.textPrimary
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            Box(
                modifier = Modifier.size(60.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.size(60.dp)) {
                    val strokePx = 6.dp.toPx()
                    val inset = strokePx / 2f
                    val arcSize = Size(size.width - strokePx, size.height - strokePx)
                    drawArc(
                        color = if (tokens.isEInk) tokens.hairline.copy(alpha = 0.25f) else colorScheme.surfaceContainerHigh,
                        startAngle = 0f,
                        sweepAngle = 360f,
                        useCenter = false,
                        topLeft = Offset(inset, inset),
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                    )
                    if (ratio > 0f) {
                        drawArc(
                            color = tokens.accent,
                            startAngle = -90f,
                            sweepAngle = 360f * ratio.coerceIn(0f, 1f),
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokePx, cap = StrokeCap.Round)
                        )
                    }
                }
                Text(
                    text = formatProgressPercent(ratio.toDouble()),
                    style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.Medium),
                    color = tokens.textPrimary
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "${stats.finishedBooks} / ${stats.totalBooks} 本",
                    style = MaterialTheme.typography.titleMedium.tabular(),
                    color = tokens.textPrimary
                )
                Text(
                    text = "在读 ${stats.readingBooks} 本",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = tokens.textSecondary
                )
            }
        }
    }
}

/**
 * 随机书摘可选模块（暖纸无边框衬线引用）。
 */
@Composable
internal fun RandomHighlightEditorialSection(
    pair: Pair<BookNote, Book>?,
    onRefresh: () -> Unit,
    onOpenBook: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 20.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "书摘",
                style = MaterialTheme.typography.titleMedium,
                color = tokens.textPrimary
            )
            IconButton(onClick = onRefresh) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "换一条",
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }

        if (pair == null) {
            Text(
                text = "暂无书摘",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textTertiary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
        } else {
            val (note, book) = pair
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenBook(book.id) }
                    .padding(horizontal = 20.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .padding(vertical = 4.dp)
                            .width(3.dp)
                            .fillMaxHeight()
                            .clip(RoundedCornerShape(2.dp))
                            .background(tokens.accent)
                    )
                    Text(
                        text = note.content,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontFamily = FontFamily.Serif,
                            lineHeight = 26.sp
                        ),
                        color = tokens.textPrimary,
                        maxLines = 4,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                }

                Text(
                    text = book.title,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 15.dp)
                )
            }
        }
    }
}

/**
 * 继续阅读可选模块（无边框单书行）。
 */
@Composable
internal fun ContinueReadingEditorialSection(
    book: Book?,
    storage: AppStoragePaths,
    onOpenBook: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text(
            text = "继续",
            style = MaterialTheme.typography.titleMedium,
            color = tokens.textPrimary,
            modifier = Modifier.padding(horizontal = 20.dp)
        )

        if (book == null) {
            Text(
                text = "暂无在读",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textTertiary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp)
            )
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 68.dp)
                    .clickable { onOpenBook(book.id) }
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                BookCoverThumbnail(
                    book = book,
                    storage = storage,
                    showTitleOnDefault = true,
                    showAuthorOnDefault = false,
                    showFormatBadge = false,
                    cornerRadius = 5.dp,
                    modifier = Modifier.width(36.dp)
                )
                Text(
                    text = book.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = formatProgressPercent(book.clampedReadingPercentage),
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    color = tokens.textSecondary,
                    maxLines = 1
                )
            }
        }
    }
}

/**
 * 统计卡片自定义底部面板（v2 极简原生 `LaPlaceModalSheet`）：
 * 仅展示简洁标题、上下排序控制与开关，零冗余解释副标题。
 */
@Composable
fun StatisticsTileCustomizationSheet(
    enabledTiles: List<StatsTileKind>,
    onUpdateTiles: (List<StatsTileKind>) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val colorScheme = MaterialTheme.colorScheme
    val enabledSections = remember(enabledTiles) {
        StatsSectionKind.resolveEnabled(enabledTiles)
    }
    val enabledSet = remember(enabledSections) { enabledSections.toSet() }
    val hiddenSections = remember(enabledSet) {
        StatsSectionKind.entries.filter { it !in enabledSet }
    }

    val switchColors = SwitchDefaults.colors(
        checkedThumbColor = tokens.onAccent,
        checkedTrackColor = tokens.accent,
        checkedBorderColor = tokens.accent,
        uncheckedThumbColor = if (tokens.isEInk) tokens.textPrimary else colorScheme.outline,
        uncheckedTrackColor = if (tokens.isEInk) tokens.surfaceCanvas else colorScheme.surfaceContainerHighest,
        uncheckedBorderColor = if (tokens.isEInk) tokens.hairline else colorScheme.outline
    )

    LaPlaceModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "卡片",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
                TextButton(
                    onClick = { onUpdateTiles(StatsSectionKind.defaultTiles) }
                ) {
                    Text(
                        text = "重置",
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.accent
                    )
                }
            }

            // 已启用模块（可开关 + 上下排序）
            enabledSections.forEachIndexed { idx, section ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .toggleable(
                            value = true,
                            role = Role.Switch,
                            onValueChange = { checked ->
                                if (!checked) {
                                    onUpdateTiles(
                                        enabledSections
                                            .filterNot { it == section }
                                            .map { it.tileKind }
                                    )
                                }
                            }
                        )
                        .padding(start = 12.dp, end = 20.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DragHandle,
                        contentDescription = null,
                        tint = tokens.textTertiary,
                        modifier = Modifier
                            .padding(horizontal = 8.dp)
                            .size(20.dp)
                    )

                    Text(
                        text = section.title,
                        style = MaterialTheme.typography.bodyLarge,
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    IconButton(
                        onClick = {
                            if (idx > 0) {
                                val next = enabledSections.toMutableList()
                                val moved = next.removeAt(idx)
                                next.add(idx - 1, moved)
                                onUpdateTiles(next.map { it.tileKind })
                            }
                        },
                        enabled = idx > 0,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowUp,
                            contentDescription = "上移",
                            tint = if (idx > 0) tokens.textSecondary else tokens.textTertiary.copy(alpha = 0.35f),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            if (idx < enabledSections.lastIndex) {
                                val next = enabledSections.toMutableList()
                                val moved = next.removeAt(idx)
                                next.add(idx + 1, moved)
                                onUpdateTiles(next.map { it.tileKind })
                            }
                        },
                        enabled = idx < enabledSections.lastIndex,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.KeyboardArrowDown,
                            contentDescription = "下移",
                            tint = if (idx < enabledSections.lastIndex) tokens.textSecondary else tokens.textTertiary.copy(alpha = 0.35f),
                            modifier = Modifier.size(20.dp)
                        )
                    }

                    Spacer(Modifier.width(4.dp))

                    Switch(
                        checked = true,
                        onCheckedChange = null,
                        thumbContent = null,
                        colors = switchColors
                    )
                }
            }

            // 未启用模块
            hiddenSections.forEach { section ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .toggleable(
                            value = false,
                            role = Role.Switch,
                            onValueChange = { checked ->
                                if (checked) {
                                    onUpdateTiles((enabledSections + section).map { it.tileKind })
                                }
                            }
                        )
                        .padding(start = 12.dp, end = 20.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DragHandle,
                        contentDescription = null,
                        tint = tokens.textTertiary.copy(alpha = 0.45f),
                        modifier = Modifier
                            .padding(horizontal = 8.dp)
                            .size(20.dp)
                    )

                    Text(
                        text = section.title,
                        style = MaterialTheme.typography.bodyLarge,
                        color = tokens.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    Switch(
                        checked = false,
                        onCheckedChange = null,
                        thumbContent = null,
                        colors = switchColors
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
        }
    }
}

private fun buildTrailingDailyPoints(
    dailySecondsByDate: Map<String, Int>,
    today: LocalDate,
    days: Int
): List<DailyReadingPoint> {
    val start = today.minusDays((days - 1).toLong())
    return List(days) { offset ->
        val dateStr = start.plusDays(offset.toLong()).format(DateTimeFormatter.ISO_LOCAL_DATE)
        DailyReadingPoint(dateString = dateStr, seconds = dailySecondsByDate[dateStr] ?: 0)
    }
}
