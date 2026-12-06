package com.laplacereader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class StatsTileKind(val rawValue: String, val displayName: String) {
    @SerialName("totalTime")
    TOTAL_TIME("totalTime", "累计阅读时长"),

    @SerialName("libraryTotals")
    LIBRARY_TOTALS("libraryTotals", "书库概览"),

    @SerialName("periodSummary")
    PERIOD_SUMMARY("periodSummary", "周期对比"),

    @SerialName("booksTotal")
    BOOKS_TOTAL("booksTotal", "藏书总数"),

    @SerialName("readingDaysTotal")
    READING_DAYS_TOTAL("readingDaysTotal", "阅读天数"),

    @SerialName("notesTotal")
    NOTES_TOTAL("notesTotal", "笔记批注"),

    @SerialName("readingStreak")
    READING_STREAK("readingStreak", "连续阅读"),

    @SerialName("randomHighlight")
    RANDOM_HIGHLIGHT("randomHighlight", "随机书摘"),

    @SerialName("readingDurationLast7")
    READING_DURATION_LAST_7("readingDurationLast7", "近 7 天趋势"),

    @SerialName("readingDurationLast30")
    READING_DURATION_LAST_30("readingDurationLast30", "近 30 天趋势"),

    @SerialName("completionProgress")
    COMPLETION_PROGRESS("completionProgress", "完读进度"),

    @SerialName("topBook")
    TOP_BOOK("topBook", "阅读最久"),

    @SerialName("continueReading")
    CONTINUE_READING("continueReading", "继续阅读");

    companion object {
        val defaultEnabled: List<StatsTileKind> = listOf(
            PERIOD_SUMMARY,
            BOOKS_TOTAL,
            READING_DAYS_TOTAL,
            READING_STREAK,
            RANDOM_HIGHLIGHT,
            READING_DURATION_LAST_7,
            READING_DURATION_LAST_30,
            COMPLETION_PROGRESS,
            TOP_BOOK
        )

        fun fromRawValue(raw: String): StatsTileKind? =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) }
    }
}

typealias DashboardTileKind = StatsTileKind

@Serializable
enum class StatsPeriod(val rawValue: String, val displayName: String) {
    @SerialName("week")
    WEEK("week", "周"),

    @SerialName("month")
    MONTH("month", "月"),

    @SerialName("year")
    YEAR("year", "年"),

    @SerialName("heatmap")
    HEATMAP("heatmap", "热力图");

    companion object {
        fun fromRawValue(raw: String): StatsPeriod =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: WEEK
    }
}

typealias ChartPeriodMode = StatsPeriod

@Serializable
data class ReadingStreakInfo(
    val currentStreakDays: Int = 0,
    val longestStreakDays: Int = 0,
    val totalReadingDays: Int = 0,
    val lastReadDateString: String? = null
)

@Serializable
data class StorageBreakdown(
    val databaseBytes: Long = 0L,
    val booksBytes: Long = 0L,
    val coversBytes: Long = 0L,
    val fontsBytes: Long = 0L,
    val backgroundsBytes: Long = 0L,
    val cacheBytes: Long = 0L,
    val logsBytes: Long = 0L
) {
    val totalBytes: Long
        get() = databaseBytes + booksBytes + coversBytes + fontsBytes + backgroundsBytes + cacheBytes + logsBytes
}

@Serializable
data class BookReadingRankItem(
    val book: Book,
    val totalSeconds: Int = 0,
    val noteCount: Int = 0
) {
    val id: Long
        get() = book.id
}

typealias BookReadingSummary = BookReadingRankItem

@Serializable
data class DailyReadingPoint(
    val dateString: String,
    val seconds: Int
) {
    val id: String
        get() = dateString
}

typealias DailyReadingTotal = DailyReadingPoint

@Serializable
data class HeatmapDayCell(
    val dateString: String,
    val seconds: Int,
    val intensityLevel: Int = computeIntensity(seconds)
) {
    companion object {
        fun computeIntensity(seconds: Int): Int = when {
            seconds <= 0 -> 0
            seconds < 15 * 60 -> 1
            seconds < 45 * 60 -> 2
            seconds < 90 * 60 -> 3
            else -> 4
        }
    }
}

@Serializable
data class ReadingDashboardStats(
    val totalSeconds: Int = 0,
    val todaySeconds: Int = 0,
    val thisWeekSeconds: Int = 0,
    val lastWeekSeconds: Int = 0,
    val thisMonthSeconds: Int = 0,
    val totalBooks: Int = 0,
    val finishedBooks: Int = 0,
    val readingBooks: Int = 0,
    val unreadBooks: Int = 0,
    val totalNotes: Int = 0,
    val streak: ReadingStreakInfo = ReadingStreakInfo(),
    val dailyPoints: List<DailyReadingPoint> = emptyList(),
    val heatmapCells: List<HeatmapDayCell> = emptyList(),
    val topBooks: List<BookReadingRankItem> = emptyList(),
    val randomHighlightNote: BookNote? = null,
    val randomHighlightBook: Book? = null,
    val continueReadingBook: Book? = null
)
