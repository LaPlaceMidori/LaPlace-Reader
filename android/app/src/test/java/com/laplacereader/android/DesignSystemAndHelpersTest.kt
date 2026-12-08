package com.laplacereader.android

import androidx.compose.ui.graphics.Color
import com.laplace.ui.patterns.LaPlaceInlineSpan
import com.laplace.ui.patterns.LaPlaceMarkdownBlock
import com.laplace.ui.patterns.parseLaPlaceMarkdown
import com.laplace.ui.patterns.toPlainText
import com.laplacereader.android.designsystem.LaPlacePalettes
import com.laplacereader.android.designsystem.buildLaPlaceColorScheme
import com.laplacereader.android.designsystem.buildLaPlaceTokens
import com.laplacereader.android.ui.common.colorFromRgbInt
import com.laplacereader.android.ui.common.formatCompactDurationZh
import com.laplacereader.android.ui.common.formatFileSize
import com.laplacereader.android.ui.common.formatProgressPercent
import com.laplacereader.android.ui.common.formatReadingDurationZh
import com.laplacereader.android.ui.common.formatRelativeDateZh
import com.laplacereader.android.ui.common.normalizeHexColor
import com.laplacereader.android.ui.common.parseHexColor
import com.laplacereader.android.ui.common.toHexString
import com.laplacereader.android.ui.common.toRgbInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class DesignSystemAndHelpersTest {

    @Test
    fun colorHexRoundTripAndNormalization() {
        assertEquals("5B5BD6", normalizeHexColor("#5b5bd6"))
        assertEquals("2E7D32", normalizeHexColor("0x2e7d32"))
        assertEquals("AABBCC", normalizeHexColor("#abc"))
        assertEquals("112233", normalizeHexColor("#FF112233"))

        val parsed = parseHexColor("#0D9488")
        assertEquals("#0D9488", parsed.toHexString(includeHash = true))
        assertEquals("0D9488", parsed.toHexString(includeHash = false))
        assertEquals(0x0D9488, parsed.toRgbInt())
        assertEquals(parsed, colorFromRgbInt(0x0D9488))
    }

    @Test
    fun chineseRelativeDatesFormatCorrectly() {
        val zone = ZoneId.of("Asia/Shanghai")
        val now = LocalDateTime.of(2026, 6, 15, 14, 30, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

        assertEquals("从未阅读", formatRelativeDateZh(null, nowMillis = now, zoneId = zone))
        assertEquals("刚刚", formatRelativeDateZh(now - 20_000L, nowMillis = now, zoneId = zone))
        assertEquals("5 分钟前", formatRelativeDateZh(now - 5 * 60_000L, nowMillis = now, zoneId = zone))
        assertEquals("3 小时前", formatRelativeDateZh(now - 3 * 3600_000L, nowMillis = now, zoneId = zone))

        val yesterday = LocalDateTime.of(2026, 6, 14, 20, 0, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals("昨天", formatRelativeDateZh(yesterday, nowMillis = now, zoneId = zone))

        val march12 = LocalDateTime.of(2026, 3, 12, 10, 0, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals("3 月 12 日", formatRelativeDateZh(march12, nowMillis = now, zoneId = zone))

        val prevYear = LocalDateTime.of(2025, 11, 8, 9, 0, 0).atZone(zone).toInstant().toEpochMilli()
        assertEquals("2025 年 11 月 8 日", formatRelativeDateZh(prevYear, nowMillis = now, zoneId = zone))
    }

    @Test
    fun durationFileSizeAndProgressFormatCorrectly() {
        assertEquals("0 分钟", formatReadingDurationZh(0))
        assertEquals("不足 1 分钟", formatReadingDurationZh(35))
        assertEquals("42 分钟", formatReadingDurationZh(42 * 60))
        assertEquals("1 小时", formatReadingDurationZh(3600))
        assertEquals("1 小时 25 分", formatReadingDurationZh(85 * 60))
        assertEquals("1时25分", formatCompactDurationZh(85 * 60))

        assertEquals("0 B", formatFileSize(0))
        assertEquals("512 B", formatFileSize(512))
        assertEquals("1.5 KB", formatFileSize(1536))
        assertEquals("9.4 MB", formatFileSize((9.4 * 1024 * 1024).toLong()))

        assertEquals("0%", formatProgressPercent(0.0))
        assertEquals("42%", formatProgressPercent(0.423))
        assertEquals("42.3%", formatProgressPercent(0.423, decimals = 1))
        assertEquals("100%", formatProgressPercent(1.5))
    }

    @Test
    fun dynamicThemeModesPropagateProperly() {
        assertEquals(8, LaPlacePalettes.accentPresets.size)
        assertEquals(5, LaPlacePalettes.highlightPresets.size)
        assertEquals(6, LaPlacePalettes.chartCategoricalColors.size)
        assertTrue(LaPlacePalettes.accentPresets.any { it.hex == "5B5BD6" && it.name == "墨韵靛" })
        assertTrue(LaPlacePalettes.accentPresets.any { it.hex == "2E9E83" && it.name == "翡翠绿" })
        assertEquals("2E9E83", LaPlacePalettes.resolveAccentKeyOrHex("emerald"))
        assertEquals("5B5BD6", LaPlacePalettes.resolveAccentKeyOrHex("007AFF", defaultHex = LaPlacePalettes.READER_DEFAULT_ACCENT_HEX))

        val lightGreen = buildLaPlaceTokens(
            accentColorHex = "2E9E83",
            isDark = false,
            eInkMode = false,
            oledTrueDark = false
        )
        val lightRed = buildLaPlaceTokens(
            accentColorHex = "E5484D",
            isDark = false,
            eInkMode = false,
            oledTrueDark = false
        )
        assertNotEquals(lightGreen.accent, lightRed.accent)
        assertFalse(lightGreen.isDark)
        assertFalse(lightGreen.isEInk)
        assertFalse(lightGreen.isOled)
        assertEquals(Color(0xFFF6F7F9), lightGreen.surfaceCanvas)
        assertEquals(Color(0xFFFFFFFF), lightGreen.surfaceCard)
        assertEquals(lightGreen.accent, buildLaPlaceColorScheme(lightGreen).primary)

        val oledTokens = buildLaPlaceTokens(
            accentColorHex = "0D9488",
            isDark = true,
            eInkMode = false,
            oledTrueDark = true
        )
        assertTrue(oledTokens.isDark)
        assertTrue(oledTokens.isOled)
        assertEquals(Color(0xFF000000), oledTokens.surfaceCanvas)
        assertEquals(Color(0xFF101216), oledTokens.surfaceCard)
        assertEquals(Color(0xFF000000), buildLaPlaceColorScheme(oledTokens).background)

        val eInkTokens = buildLaPlaceTokens(
            accentColorHex = "E5484D",
            isDark = true,
            eInkMode = true,
            oledTrueDark = true
        )
        assertTrue(eInkTokens.isEInk)
        assertTrue(eInkTokens.reduceMotion)
        assertFalse(eInkTokens.isDark)
        assertEquals(Color(0xFFFFFFFF), eInkTokens.surfaceCanvas)
        assertEquals(Color(0xFFFFFFFF), eInkTokens.surfaceCard)
        assertEquals(Color(0xFF111111), eInkTokens.accent)
        assertEquals(Color(0xFF111111), eInkTokens.hairline)
        assertEquals(Color(0xFF111111), eInkTokens.resolveTint(Color(0xFFE5484D)))
    }

    @Test
    fun sharedMarkdownParserHandlesReaderRegressions() {
        val md = """
            ##### 第五级小节
            ###### 第六级附注
            今天是 **12 月 6 日，星期日**。

            | 章节 | 要点 |
            |---|---|
            | 第一章 | **核心论点**与`引文` |
        """.trimIndent()

        val blocks = parseLaPlaceMarkdown(md)
        assertEquals(4, blocks.size)
        assertEquals(5, (blocks[0] as LaPlaceMarkdownBlock.Heading).level)
        assertEquals(6, (blocks[1] as LaPlaceMarkdownBlock.Heading).level)

        val para = blocks[2] as LaPlaceMarkdownBlock.Paragraph
        assertEquals("今天是 12 月 6 日，星期日。", para.spans.toPlainText())
        assertTrue(para.spans.any { it is LaPlaceInlineSpan.Bold })

        val table = blocks[3] as LaPlaceMarkdownBlock.Table
        assertEquals(listOf("章节", "要点"), table.headers)
        val cellSpans = table.rowSpans[0][1]
        assertEquals("核心论点与引文", cellSpans.toPlainText())
        assertTrue(cellSpans.any { it is LaPlaceInlineSpan.Bold })
        assertTrue(cellSpans.any { it is LaPlaceInlineSpan.Code })
    }
}
