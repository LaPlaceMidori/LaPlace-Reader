package com.laplacereader.android.ui.statistics

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.ChevronLeft
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.android.designsystem.BookCoverThumbnail
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceEmptyState
import com.laplacereader.android.designsystem.LaPlaceSegmentedRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.core.config.AppPreferences
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.database.BookRepository
import com.laplacereader.core.database.ReadingTimeRepository
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookReadingRankItem
import com.laplacereader.core.model.DailyReadingPoint
import com.laplacereader.core.model.ReadingDashboardStats
import com.laplacereader.core.model.StatsPeriod
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.TemporalAdjusters
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class StatsRangeOption(val label: String, val storedPeriod: StatsPeriod) {
    WEEK("周", StatsPeriod.WEEK),
    MONTH("月", StatsPeriod.MONTH),
    YEAR("年", StatsPeriod.YEAR);

    companion object {
        fun from(period: StatsPeriod): StatsRangeOption =
            entries.firstOrNull { it.storedPeriod == period } ?: WEEK
    }
}

private data class PeriodWindow(
    val start: LocalDate,
    val end: LocalDate,
    val prevStart: LocalDate,
    val prevEnd: LocalDate
)

private data class PeriodMetrics(
    val activeDays: Int = 0,
    val bookCount: Int = 0,
    val noteCount: Int = 0
)

/**
 * 阅读统计主页面（v2 极简暖纸排版风格）：
 * - 大标题「统计」与单一编辑图标，点击唤起卡片开关/排序底部面板；
 * - 周 / 月 / 年分段切换 + 静默 `< 日期区间 >` 翻页；
 * - 直接平铺于背景上的大号等宽总时长、极简圆角柱状图、3 列紧凑指标（天数 / 书籍 / 笔记）；
 * - 无教学提示栏的「日历」热力图与极简「常读」书籍列表，可选模块保持同样克制的暖纸视觉。
 */
@Composable
fun StatisticsScreen(
    readingTimeRepository: ReadingTimeRepository,
    bookRepository: BookRepository,
    noteRepository: BookNoteRepository,
    storage: AppStoragePaths,
    preferences: AppPreferences,
    onOpenBook: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()

    val dashboardPrefs by preferences.dashboard.collectAsState()
    val dbVersion by readingTimeRepository.dbHelper.changeVersion.collectAsState()

    val selectedRange = remember(dashboardPrefs.chartPeriodMode) {
        StatsRangeOption.from(dashboardPrefs.chartPeriodMode)
    }
    val enabledSections = remember(dashboardPrefs.enabledTiles) {
        StatsSectionKind.resolveEnabled(dashboardPrefs.enabledTiles)
    }

    var anchorDate by remember { mutableStateOf(LocalDate.now()) }
    var selectedBarId by remember { mutableStateOf<String?>(null) }
    var selectedHeatmapDate by remember { mutableStateOf<String?>(null) }
    var showAllTopBooks by remember { mutableStateOf(false) }
    var showCustomizeSheet by remember { mutableStateOf(false) }

    var stats by remember { mutableStateOf(ReadingDashboardStats()) }
    var allDailyPoints by remember { mutableStateOf<List<DailyReadingPoint>>(emptyList()) }
    var periodMetrics by remember { mutableStateOf(PeriodMetrics()) }
    var randomHighlightOverride by remember { mutableStateOf<Pair<BookNote, Book>?>(null) }

    val today = remember { LocalDate.now() }
    val window = remember(selectedRange, anchorDate) {
        computePeriodWindow(selectedRange, anchorDate)
    }

    LaunchedEffect(dbVersion, bookRepository, noteRepository) {
        val loaded = withContext(Dispatchers.IO) {
            val dashboard = readingTimeRepository.buildDashboardStats()
            val allDaily = readingTimeRepository.dailyTotals()
            dashboard to allDaily
        }
        stats = loaded.first
        allDailyPoints = loaded.second
        if (randomHighlightOverride == null) {
            val note = loaded.first.randomHighlightNote
            val book = loaded.first.randomHighlightBook
            if (note != null && book != null) {
                randomHighlightOverride = note to book
            }
        }
    }

    LaunchedEffect(dbVersion, window, bookRepository, noteRepository) {
        val computed = withContext(Dispatchers.IO) {
            val iso = DateTimeFormatter.ISO_LOCAL_DATE
            val startStr = window.start.format(iso)
            val endStr = window.end.format(iso)

            val dailyInRange = readingTimeRepository.dailyTotals(startDate = startStr, endDate = endStr)
            val activeDays = dailyInRange.count { it.seconds > 0 }

            val secondsByBook = readingTimeRepository.totalSecondsByBook(startDate = startStr, endDate = endStr)
            val bookCount = secondsByBook.count { (_, sec) -> sec > 0 }

            val zone = ZoneId.systemDefault()
            val startMillis = window.start.atStartOfDay(zone).toInstant().toEpochMilli()
            val endExclusiveMillis = window.end.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val activeBookIds = bookRepository.fetchAll(includeDeleted = false).mapTo(HashSet()) { it.id }
            val noteCount = noteRepository.fetchAll().count { note ->
                note.bookId in activeBookIds &&
                    note.createTime >= startMillis &&
                    note.createTime < endExclusiveMillis
            }

            PeriodMetrics(
                activeDays = activeDays,
                bookCount = bookCount,
                noteCount = noteCount
            )
        }
        periodMetrics = computed
    }

    val dailySecondsByDate = remember(allDailyPoints) {
        allDailyPoints.associate { it.dateString to it.seconds }
    }

    val isCurrentPeriod = remember(selectedRange, anchorDate, today) {
        when (selectedRange) {
            StatsRangeOption.WEEK -> {
                today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)) ==
                    anchorDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            }
            StatsRangeOption.MONTH -> YearMonth.from(anchorDate) == YearMonth.from(today)
            StatsRangeOption.YEAR -> anchorDate.year == today.year
        }
    }

    val dateRangeLabel = remember(selectedRange, window, today) {
        formatDateRangeLabel(selectedRange, window, today)
    }

    val chartBars = remember(selectedRange, anchorDate, dailySecondsByDate, allDailyPoints, today) {
        buildStatsBarData(selectedRange, anchorDate, dailySecondsByDate, allDailyPoints, today)
    }

    val periodTotalSeconds = remember(chartBars) {
        chartBars.sumOf { it.seconds }
    }

    val previousPeriodSeconds = remember(allDailyPoints, window) {
        val iso = DateTimeFormatter.ISO_LOCAL_DATE
        val prevStartStr = window.prevStart.format(iso)
        val prevEndStr = window.prevEnd.format(iso)
        allDailyPoints
            .filter { it.dateString >= prevStartStr && it.dateString <= prevEndStr }
            .sumOf { it.seconds }
    }

    val trendDeltaPercent: Int? = remember(periodTotalSeconds, previousPeriodSeconds) {
        if (previousPeriodSeconds > 0 && periodTotalSeconds > 0) {
            (((periodTotalSeconds - previousPeriodSeconds).toDouble() / previousPeriodSeconds.toDouble()) * 100.0)
                .roundToInt()
        } else {
            null
        }
    }

    val rankedBooks = remember(stats.topBooks) {
        stats.topBooks.filter { it.totalSeconds > 0 }
    }

    val listState = rememberLazyListState()
    val showCollapsedTitle by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 72
        }
    }
    val collapsedTitleAlpha by animateFloatAsState(
        targetValue = if (showCollapsedTitle) 1f else 0f,
        animationSpec = if (tokens.reduceMotion) snap() else tween(160),
        label = "statsCollapsedTitleAlpha"
    )

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 顶部折叠栏：仅标题 + 单一编辑图标
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 760.dp)
                .height(56.dp)
                .padding(start = 16.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "统计",
                style = MaterialTheme.typography.titleLarge,
                color = tokens.textPrimary,
                maxLines = 1,
                modifier = Modifier
                    .weight(1f)
                    .alpha(collapsedTitleAlpha)
            )
            IconButton(onClick = { showCustomizeSheet = true }) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "编辑卡片",
                    tint = tokens.textPrimary
                )
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(bottom = 24.dp)
        ) {
            // 大标题 + 周/月/年分段 + 静默日期区间翻页
            item(key = "stats_header_controls") {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Text(
                        text = "统计",
                        style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Medium),
                        color = tokens.textPrimary,
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 14.dp)
                    )

                    LaPlaceSegmentedRow(
                        options = StatsRangeOption.entries,
                        selected = selectedRange,
                        labelOf = { it.label },
                        onSelect = { next ->
                            selectedBarId = null
                            preferences.updateDashboard { it.copy(chartPeriodMode = next.storedPeriod) }
                        },
                        modifier = Modifier.padding(horizontal = 16.dp)
                    )

                    // 静默 < 日期区间 > 导航条
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 8.dp, end = 8.dp, top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        IconButton(
                            onClick = {
                                selectedBarId = null
                                anchorDate = shiftAnchorDate(anchorDate, selectedRange, -1)
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ChevronLeft,
                                contentDescription = "上一周期",
                                tint = tokens.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }

                        Text(
                            text = dateRangeLabel,
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = if (isCurrentPeriod) tokens.textSecondary else tokens.accent,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .then(
                                    if (!isCurrentPeriod) {
                                        Modifier.clickable {
                                            selectedBarId = null
                                            anchorDate = LocalDate.now()
                                        }
                                    } else {
                                        Modifier
                                    }
                                )
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )

                        IconButton(
                            onClick = {
                                selectedBarId = null
                                anchorDate = shiftAnchorDate(anchorDate, selectedRange, +1)
                            },
                            enabled = !isCurrentPeriod
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = "下一周期",
                                tint = if (isCurrentPeriod) tokens.textTertiary.copy(alpha = 0.35f) else tokens.textSecondary,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            if (enabledSections.isEmpty()) {
                item(key = "stats_empty_sections") {
                    LaPlaceEmptyState(
                        icon = Icons.Rounded.BarChart,
                        title = "暂无展示卡片",
                        actionLabel = "编辑",
                        onAction = { showCustomizeSheet = true }
                    )
                }
            } else {
                enabledSections.forEachIndexed { idx, section ->
                    val prevSection = enabledSections.getOrNull(idx - 1)
                    val needsGap = idx > 0 && !(prevSection == StatsSectionKind.TIME && section == StatsSectionKind.SUMMARY)

                    if (needsGap) {
                        item(key = "gap_${section.name}") {
                            StatsSectionGap()
                        }
                    }

                    when (section) {
                        StatsSectionKind.TIME -> {
                            item(key = "section_time") {
                                val caption = when (selectedRange) {
                                    StatsRangeOption.WEEK -> if (isCurrentPeriod) "本周" else "该周"
                                    StatsRangeOption.MONTH -> if (isCurrentPeriod) "本月" else "该月"
                                    StatsRangeOption.YEAR -> if (isCurrentPeriod) "今年" else "该年"
                                }
                                HeroDurationAndChartSection(
                                    caption = caption,
                                    totalSeconds = periodTotalSeconds,
                                    trendDeltaPercent = trendDeltaPercent,
                                    bars = chartBars,
                                    selectedBarId = selectedBarId,
                                    onSelectBar = { id ->
                                        selectedBarId = if (selectedBarId == id) null else id
                                    },
                                    modifier = Modifier.padding(top = 12.dp)
                                )
                            }
                        }

                        StatsSectionKind.SUMMARY -> {
                            item(key = "section_summary") {
                                PeriodTrioCounters(
                                    days = periodMetrics.activeDays,
                                    books = periodMetrics.bookCount,
                                    notes = periodMetrics.noteCount,
                                    modifier = Modifier.padding(top = 24.dp, bottom = 12.dp)
                                )
                            }
                        }

                        StatsSectionKind.HEATMAP -> {
                            item(key = "section_heatmap") {
                                ReadingHeatmapCanvas(
                                    dailySecondsByDate = dailySecondsByDate,
                                    selectedDateString = selectedHeatmapDate,
                                    onSelectDate = { selectedHeatmapDate = it },
                                    modifier = Modifier.padding(
                                        start = 20.dp,
                                        end = 20.dp,
                                        top = 20.dp,
                                        bottom = 12.dp
                                    )
                                )
                            }
                        }

                        StatsSectionKind.TOP_BOOKS -> {
                            item(key = "section_top_books") {
                                TopBooksEditorialSection(
                                    rankedBooks = rankedBooks,
                                    storage = storage,
                                    expanded = showAllTopBooks,
                                    onToggleExpanded = { showAllTopBooks = !showAllTopBooks },
                                    onOpenBook = onOpenBook,
                                    modifier = Modifier.padding(top = 20.dp, bottom = 8.dp)
                                )
                            }
                        }

                        StatsSectionKind.STREAK -> {
                            item(key = "section_streak") {
                                StreakEditorialSection(
                                    stats = stats,
                                    dailySecondsByDate = dailySecondsByDate,
                                    modifier = Modifier.padding(vertical = 20.dp)
                                )
                            }
                        }

                        StatsSectionKind.COMPLETION -> {
                            item(key = "section_completion") {
                                CompletionEditorialSection(
                                    stats = stats,
                                    modifier = Modifier.padding(vertical = 20.dp)
                                )
                            }
                        }

                        StatsSectionKind.RANDOM_HIGHLIGHT -> {
                            item(key = "section_random_highlight") {
                                val pair = randomHighlightOverride
                                    ?: stats.randomHighlightNote?.let { n ->
                                        stats.randomHighlightBook?.let { b -> n to b }
                                    }
                                RandomHighlightEditorialSection(
                                    pair = pair,
                                    onRefresh = {
                                        scope.launch {
                                            val next = withContext(Dispatchers.IO) {
                                                noteRepository.randomHighlight()
                                            }
                                            if (next != null) {
                                                randomHighlightOverride = next
                                            }
                                        }
                                    },
                                    onOpenBook = onOpenBook,
                                    modifier = Modifier.padding(top = 12.dp, bottom = 16.dp)
                                )
                            }
                        }

                        StatsSectionKind.CONTINUE_READING -> {
                            item(key = "section_continue_reading") {
                                ContinueReadingEditorialSection(
                                    book = stats.continueReadingBook,
                                    storage = storage,
                                    onOpenBook = onOpenBook,
                                    modifier = Modifier.padding(top = 20.dp, bottom = 12.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCustomizeSheet) {
        StatisticsTileCustomizationSheet(
            enabledTiles = dashboardPrefs.enabledTiles,
            onUpdateTiles = { nextTiles ->
                preferences.updateDashboard { it.copy(enabledTiles = nextTiles) }
            },
            onDismiss = { showCustomizeSheet = false }
        )
    }
}

@Composable
private fun HeroDurationAndChartSection(
    caption: String,
    totalSeconds: Int,
    trendDeltaPercent: Int?,
    bars: List<StatsBarDatum>,
    selectedBarId: String?,
    onSelectBar: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
    ) {
        // 安静的周期标题 + 可选柔和同比趋势
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = caption,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textSecondary
            )

            if (trendDeltaPercent != null && trendDeltaPercent != 0) {
                val isPositive = trendDeltaPercent > 0
                val deltaColor = if (isPositive) {
                    tokens.resolveTint(tokens.success)
                } else {
                    tokens.textSecondary
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Icon(
                        imageVector = if (isPositive) Icons.Rounded.ArrowUpward else Icons.Rounded.ArrowDownward,
                        contentDescription = null,
                        tint = deltaColor,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "${abs(trendDeltaPercent)}%",
                        style = MaterialTheme.typography.labelMedium.tabular().copy(fontWeight = FontWeight.Medium),
                        color = deltaColor
                    )
                }
            }
        }

        Spacer(Modifier.height(2.dp))

        // 大号等宽总时长（44sp 数字 + 20sp 单位）
        val durationAnnotated = remember(totalSeconds, tokens.textPrimary) {
            buildHeroDurationString(totalSeconds, tokens.textPrimary)
        }
        Text(
            text = durationAnnotated,
            style = MaterialTheme.typography.displaySmall.tabular().copy(
                lineHeight = 52.sp,
                letterSpacing = (-0.5).sp
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        Spacer(Modifier.height(10.dp))

        ReadingBarChart(
            bars = bars,
            selectedBarId = selectedBarId,
            onSelectBar = onSelectBar
        )
    }
}

@Composable
private fun PeriodTrioCounters(
    days: Int,
    books: Int,
    notes: Int,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.SpaceEvenly
    ) {
        TrioStatItem(value = days.toString(), label = "天数", modifier = Modifier.weight(1f))
        TrioStatItem(value = books.toString(), label = "书籍", modifier = Modifier.weight(1f))
        TrioStatItem(value = notes.toString(), label = "笔记", modifier = Modifier.weight(1f))
    }
}

@Composable
private fun TrioStatItem(
    value: String,
    label: String,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = value,
            style = MaterialTheme.typography.headlineMedium.tabular().copy(
                fontSize = 26.sp,
                lineHeight = 32.sp,
                fontWeight = FontWeight.Medium
            ),
            color = tokens.textPrimary,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 18.sp),
            color = tokens.textSecondary,
            textAlign = TextAlign.Center,
            maxLines = 1
        )
    }
}

@Composable
private fun TopBooksEditorialSection(
    rankedBooks: List<BookReadingRankItem>,
    storage: AppStoragePaths,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onOpenBook: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val collapsedLimit = 5
    val visibleItems = remember(rankedBooks, expanded) {
        if (expanded) rankedBooks else rankedBooks.take(collapsedLimit)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Text(
            text = "常读",
            style = MaterialTheme.typography.titleMedium,
            color = tokens.textPrimary,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 8.dp)
        )

        if (rankedBooks.isEmpty()) {
            Text(
                text = "暂无记录",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textTertiary,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 12.dp)
            )
        } else {
            visibleItems.forEach { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 68.dp)
                        .clickable { onOpenBook(item.book.id) }
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    BookCoverThumbnail(
                        book = item.book,
                        storage = storage,
                        showTitleOnDefault = true,
                        showAuthorOnDefault = false,
                        showFormatBadge = false,
                        cornerRadius = 5.dp,
                        modifier = Modifier.width(36.dp)
                    )

                    Text(
                        text = item.book.title,
                        style = MaterialTheme.typography.bodyLarge,
                        color = tokens.textPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    Text(
                        text = formatQuietDurationZh(item.totalSeconds),
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = tokens.textSecondary,
                        maxLines = 1
                    )
                }
            }

            if (rankedBooks.size > collapsedLimit) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    contentAlignment = Alignment.Center
                ) {
                    TextButton(onClick = onToggleExpanded) {
                        Text(
                            text = if (expanded) "收起" else "展开全部",
                            style = MaterialTheme.typography.labelLarge,
                            color = tokens.accent
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun StatsSectionGap() {
    val tokens = LocalLaPlaceTokens.current
    if (tokens.isEInk) {
        LaPlaceDivider(modifier = Modifier.padding(top = 12.dp))
    } else {
        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .height(8.dp)
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
        )
    }
}

private fun buildHeroDurationString(
    totalSeconds: Int,
    textColor: androidx.compose.ui.graphics.Color
) = buildAnnotatedString {
    val safe = totalSeconds.coerceAtLeast(0)
    val numStyle = SpanStyle(
        fontSize = 44.sp,
        fontWeight = FontWeight.Normal,
        color = textColor
    )
    val unitStyle = SpanStyle(
        fontSize = 20.sp,
        fontWeight = FontWeight.Normal,
        color = textColor
    )

    if (safe in 1..59) {
        withStyle(numStyle) { append("<1") }
        withStyle(unitStyle) { append("分") }
        return@buildAnnotatedString
    }

    val totalMinutes = safe / 60
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60

    if (hours > 0) {
        withStyle(numStyle) { append(hours.toString()) }
        withStyle(unitStyle) { append(if (minutes > 0) "小时 " else "小时") }
    }
    if (minutes > 0 || hours == 0) {
        withStyle(numStyle) { append(minutes.toString()) }
        withStyle(unitStyle) { append("分") }
    }
}

private fun formatQuietDurationZh(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    if (safe == 0) return "0分"
    if (safe < 60) return "<1分"
    val totalMinutes = safe / 60
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return when {
        hours <= 0 -> "${minutes}分"
        minutes == 0 -> "${hours}小时"
        else -> "${hours}小时${minutes}分"
    }
}

private fun computePeriodWindow(range: StatsRangeOption, anchorDate: LocalDate): PeriodWindow =
    when (range) {
        StatsRangeOption.WEEK -> {
            val start = anchorDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val end = start.plusDays(6)
            val prevStart = start.minusWeeks(1)
            val prevEnd = end.minusWeeks(1)
            PeriodWindow(start, end, prevStart, prevEnd)
        }
        StatsRangeOption.MONTH -> {
            val ym = YearMonth.from(anchorDate)
            val prevYm = ym.minusMonths(1)
            PeriodWindow(
                start = ym.atDay(1),
                end = ym.atEndOfMonth(),
                prevStart = prevYm.atDay(1),
                prevEnd = prevYm.atEndOfMonth()
            )
        }
        StatsRangeOption.YEAR -> {
            val y = anchorDate.year
            PeriodWindow(
                start = LocalDate.of(y, 1, 1),
                end = LocalDate.of(y, 12, 31),
                prevStart = LocalDate.of(y - 1, 1, 1),
                prevEnd = LocalDate.of(y - 1, 12, 31)
            )
        }
    }

private fun shiftAnchorDate(date: LocalDate, range: StatsRangeOption, delta: Long): LocalDate =
    when (range) {
        StatsRangeOption.WEEK -> date.plusWeeks(delta)
        StatsRangeOption.MONTH -> date.plusMonths(delta)
        StatsRangeOption.YEAR -> date.plusYears(delta)
    }

private fun formatDateRangeLabel(
    range: StatsRangeOption,
    window: PeriodWindow,
    today: LocalDate
): String = when (range) {
    StatsRangeOption.WEEK -> {
        val s = window.start
        val e = window.end
        if (s.year == today.year && e.year == today.year) {
            "${s.monthValue}月${s.dayOfMonth}日 – ${e.monthValue}月${e.dayOfMonth}日"
        } else {
            "${s.year}年${s.monthValue}月${s.dayOfMonth}日 – ${e.monthValue}月${e.dayOfMonth}日"
        }
    }
    StatsRangeOption.MONTH -> "${window.start.year}年${window.start.monthValue}月"
    StatsRangeOption.YEAR -> "${window.start.year}年"
}

private fun buildStatsBarData(
    range: StatsRangeOption,
    anchorDate: LocalDate,
    dailySecondsByDate: Map<String, Int>,
    allDailyPoints: List<DailyReadingPoint>,
    today: LocalDate
): List<StatsBarDatum> {
    val iso = DateTimeFormatter.ISO_LOCAL_DATE
    return when (range) {
        StatsRangeOption.WEEK -> {
            val monday = anchorDate.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
            val labels = listOf("一", "二", "三", "四", "五", "六", "日")
            List(7) { offset ->
                val d = monday.plusDays(offset.toLong())
                val key = d.format(iso)
                val secs = dailySecondsByDate[key] ?: 0
                StatsBarDatum(
                    id = key,
                    axisLabel = labels[offset],
                    tooltipText = formatQuietDurationZh(secs),
                    seconds = secs,
                    isCurrentSlot = d == today
                )
            }
        }

        StatsRangeOption.MONTH -> {
            val ym = YearMonth.from(anchorDate)
            val days = ym.lengthOfMonth()
            val labelDays = setOf(1, 7, 14, 21, 28)
            List(days) { idx ->
                val day = idx + 1
                val d = ym.atDay(day)
                val key = d.format(iso)
                val secs = dailySecondsByDate[key] ?: 0
                StatsBarDatum(
                    id = key,
                    axisLabel = if (day in labelDays) day.toString() else "",
                    tooltipText = "${day}日 · ${formatQuietDurationZh(secs)}",
                    seconds = secs,
                    isCurrentSlot = d == today
                )
            }
        }

        StatsRangeOption.YEAR -> {
            val year = anchorDate.year
            val monthTotals = IntArray(12)
            for (pt in allDailyPoints) {
                val parsed = runCatching { LocalDate.parse(pt.dateString, iso) }.getOrNull() ?: continue
                if (parsed.year == year) {
                    monthTotals[parsed.monthValue - 1] += pt.seconds
                }
            }
            List(12) { idx ->
                val m = idx + 1
                val secs = monthTotals[idx]
                StatsBarDatum(
                    id = String.format(Locale.US, "%04d-%02d", year, m),
                    axisLabel = m.toString(),
                    tooltipText = "${m}月 · ${formatQuietDurationZh(secs)}",
                    seconds = secs,
                    isCurrentSlot = year == today.year && m == today.monthValue
                )
            }
        }
    }
}
