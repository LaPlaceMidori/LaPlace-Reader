package com.laplacereader.android.ui.common

import androidx.compose.ui.graphics.Color
import com.laplace.ui.theme.colorFromRgbInt as sharedColorFromRgbInt
import com.laplace.ui.theme.normalizeHexColor as sharedNormalizeHexColor
import com.laplace.ui.theme.parseHexColor as sharedParseHexColor
import com.laplace.ui.theme.toHexString as sharedToHexString
import com.laplace.ui.theme.toRgbInt as sharedToRgbInt
import com.laplacereader.android.designsystem.LaPlacePalettes
import com.laplacereader.core.model.Book
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Shared formatting and color conversion utilities for LaPlace Reader Android (zh-CN).
 */

private val DefaultFallbackColor: Color
    get() = LaPlacePalettes.accentPresets.first().color

/**
 * Normalizes a hex string (`#RRGGBB`, `RRGGBB`, `#AARRGGBB`, `0xRRGGBB`, `#RGB`) into uppercase 6-char `RRGGBB`.
 */
fun normalizeHexColor(
    hex: String,
    fallbackHex: String = LaPlacePalettes.DEFAULT_ACCENT_HEX
): String = sharedNormalizeHexColor(hex = hex, fallbackHex = fallbackHex)

/**
 * Parses a hex string (`#RRGGBB`, `RRGGBB`, `#AARRGGBB`, `AARRGGBB`, `0xRRGGBB`, `#RGB`) into a Compose [Color].
 */
fun parseHexColor(hex: String, fallback: Color = DefaultFallbackColor): Color =
    sharedParseHexColor(hex = hex, fallback = fallback)

/**
 * Converts a 24-bit `0xRRGGBB` integer (e.g., [com.laplacereader.core.model.BookTag.sanitizedColorRGB]) into a [Color].
 */
fun colorFromRgbInt(rgb: Int): Color = sharedColorFromRgbInt(rgb)

/**
 * Converts a Compose [Color] into an uppercase `#RRGGBB` (or `RRGGBB`) hex string.
 */
fun Color.toHexString(includeHash: Boolean = true): String = sharedToHexString(includeHash = includeHash)

/**
 * Converts a Compose [Color] into a 24-bit `0xRRGGBB` integer.
 */
fun Color.toRgbInt(): Int = sharedToRgbInt()

/**
 * Formats an epoch timestamp into natural Simplified Chinese relative date text:
 * `刚刚`, `5 分钟前`, `3 小时前`, `昨天`, `前天`, `4 天前`, `3 月 12 日`, `2025 年 11 月 8 日`.
 */
fun formatRelativeDateZh(
    epochMillis: Long?,
    nowMillis: Long = System.currentTimeMillis(),
    zoneId: ZoneId = ZoneId.systemDefault(),
    emptyLabel: String = "从未阅读"
): String {
    if (epochMillis == null || epochMillis <= 0L) return emptyLabel

    val diffMillis = nowMillis - epochMillis
    val targetDateTime = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
    val nowDateTime = Instant.ofEpochMilli(nowMillis).atZone(zoneId)
    val targetDate = targetDateTime.toLocalDate()
    val today = nowDateTime.toLocalDate()

    if (diffMillis < 0L) {
        return formatLocalizedDate(targetDate, today)
    }

    val diffSeconds = diffMillis / 1000L
    if (diffSeconds < 60L) return "刚刚"

    val diffMinutes = diffSeconds / 60L
    if (diffMinutes < 60L) return "$diffMinutes 分钟前"

    val daysBetween = ChronoUnit.DAYS.between(targetDate, today)
    return when {
        daysBetween == 0L -> {
            val diffHours = (diffMinutes / 60L).coerceAtLeast(1L)
            "$diffHours 小时前"
        }
        daysBetween == 1L -> "昨天"
        daysBetween == 2L -> "前天"
        daysBetween in 3L..6L -> "$daysBetween 天前"
        else -> formatLocalizedDate(targetDate, today)
    }
}

private fun formatLocalizedDate(targetDate: LocalDate, today: LocalDate): String {
    return if (targetDate.year == today.year) {
        "${targetDate.monthValue} 月 ${targetDate.dayOfMonth} 日"
    } else {
        "${targetDate.year} 年 ${targetDate.monthValue} 月 ${targetDate.dayOfMonth} 日"
    }
}

/**
 * Formats an epoch timestamp as `2026 年 3 月 12 日`.
 */
fun formatDateZh(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
): String {
    if (epochMillis <= 0L) return "未知日期"
    val date = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
    return "${date.year} 年 ${date.monthValue} 月 ${date.dayOfMonth} 日"
}

/**
 * Formats an epoch timestamp as `3 月 12 日`.
 */
fun formatShortDateZh(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
): String {
    if (epochMillis <= 0L) return "--"
    val date = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
    return "${date.monthValue} 月 ${date.dayOfMonth} 日"
}

/**
 * Formats an epoch timestamp as `2026 年 3 月 12 日 14:30`.
 */
fun formatDateTimeZh(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
): String {
    if (epochMillis <= 0L) return "未知时间"
    val dt = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
    val hm = String.format(Locale.US, "%02d:%02d", dt.hour, dt.minute)
    return "${dt.year} 年 ${dt.monthValue} 月 ${dt.dayOfMonth} 日 $hm"
}

/**
 * Formats an epoch timestamp as `HH:mm`.
 */
fun formatTimeHm(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
): String {
    val dt = Instant.ofEpochMilli(epochMillis).atZone(zoneId)
    return String.format(Locale.US, "%02d:%02d", dt.hour, dt.minute)
}

/**
 * Formats reading duration in seconds into Simplified Chinese:
 * e.g. `0 分钟`, `不足 1 分钟`, `42 分钟`, `1 小时`, `1 小时 25 分`.
 */
fun formatReadingDurationZh(
    totalSeconds: Int,
    showSecondsWhenUnderMinute: Boolean = false
): String {
    val safe = totalSeconds.coerceAtLeast(0)
    if (safe == 0) return "0 分钟"
    if (safe < 60) {
        return if (showSecondsWhenUnderMinute) "$safe 秒" else "不足 1 分钟"
    }
    val totalMinutes = safe / 60
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return when {
        hours <= 0 -> "$minutes 分钟"
        minutes == 0 -> "$hours 小时"
        else -> "$hours 小时 $minutes 分"
    }
}

/**
 * Compact Simplified Chinese duration for tight chips and chart tooltips: `1时25分`, `42分`, `0分`.
 */
fun formatCompactDurationZh(totalSeconds: Int): String {
    val safe = totalSeconds.coerceAtLeast(0)
    if (safe == 0) return "0 分"
    if (safe < 60) return "<1 分"
    val totalMinutes = safe / 60
    val hours = totalMinutes / 60
    val minutes = totalMinutes % 60
    return when {
        hours <= 0 -> "$minutes 分"
        minutes == 0 -> "$hours 时"
        else -> "${hours}时${minutes}分"
    }
}

/**
 * Formats byte count into readable storage sizes: `0 B`, `512 B`, `18.6 KB`, `9.4 MB`, `1.24 GB`.
 */
fun formatFileSize(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    if (safe < 1024L) return "$safe B"
    val kb = safe / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.2f GB", gb)
}

/**
 * Formats a `0.0..1.0` progress ratio into percentage text (`0%`, `42%`, or `42.5%`).
 */
fun formatProgressPercent(progress: Double, decimals: Int = 0): String {
    val clamped = progress.coerceIn(0.0, 1.0) * 100.0
    return if (decimals <= 0) {
        "${clamped.roundToInt()}%"
    } else {
        String.format(Locale.US, "%.${decimals}f%%", clamped)
    }
}

/**
 * Returns a localized Simplified Chinese reading status badge label for a [Book].
 */
fun Book.readingStatusLabelZh(): String = when {
    isFinished -> "已读完"
    isUnread -> "未开始"
    else -> "阅读中"
}
