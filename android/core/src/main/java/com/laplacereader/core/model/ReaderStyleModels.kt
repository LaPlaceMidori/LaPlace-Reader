package com.laplacereader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
enum class WritingMode(val rawValue: String, val displayName: String) {
    @SerialName("auto")
    AUTO("auto", "自动"),

    @SerialName("horizontal")
    HORIZONTAL("horizontal", "横排"),

    @SerialName("verticalRL")
    VERTICAL_RL("verticalRL", "竖排（从右至左）");

    companion object {
        fun fromRawValue(raw: String): WritingMode =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: AUTO
    }
}

@Serializable
enum class PageTurnStyle(val rawValue: String, val displayName: String) {
    @SerialName("slide")
    SLIDE("slide", "滑动翻页"),

    @SerialName("none")
    NONE("none", "无动画翻页"),

    @SerialName("scroll")
    SCROLL("scroll", "上下滚动");

    companion object {
        fun fromRawValue(raw: String): PageTurnStyle =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: SLIDE
    }
}

@Serializable
enum class ColumnMode(val rawValue: String, val displayName: String) {
    @SerialName("auto")
    AUTO("auto", "自动"),

    @SerialName("single")
    SINGLE("single", "单栏"),

    @SerialName("double")
    DOUBLE("double", "双栏");

    companion object {
        fun fromRawValue(raw: String): ColumnMode =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: AUTO
    }
}

@Serializable
enum class TextAlignmentOption(val rawValue: String, val displayName: String) {
    @SerialName("auto")
    AUTO("auto", "自动"),

    @SerialName("left")
    LEFT("left", "左对齐"),

    @SerialName("justify")
    JUSTIFY("justify", "两端对齐"),

    @SerialName("center")
    CENTER("center", "居中对齐"),

    @SerialName("right")
    RIGHT("right", "右对齐");

    companion object {
        fun fromRawValue(raw: String): TextAlignmentOption =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: JUSTIFY
    }
}

@Serializable
enum class ChineseConversionMode(val rawValue: String, val displayName: String) {
    @SerialName("none")
    NONE("none", "不转换"),

    @SerialName("s2t")
    S2T("s2t", "简转繁"),

    @SerialName("t2s")
    T2S("t2s", "繁转简");

    companion object {
        fun fromRawValue(raw: String): ChineseConversionMode =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: NONE
    }
}

@Serializable
enum class BackgroundImageFit(val rawValue: String, val displayName: String) {
    @SerialName("cover")
    COVER("cover", "铺满"),

    @SerialName("stretch")
    STRETCH("stretch", "拉伸");

    companion object {
        fun fromRawValue(raw: String): BackgroundImageFit =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: COVER
    }
}

@Serializable
enum class CodeHighlightTheme(val rawValue: String, val displayName: String) {
    @SerialName("auto")
    AUTO("auto", "跟随主题"),

    @SerialName("githubLight")
    GITHUB_LIGHT("githubLight", "GitHub 浅色"),

    @SerialName("githubDark")
    GITHUB_DARK("githubDark", "GitHub 深色"),

    @SerialName("xcodeLight")
    XCODE_LIGHT("xcodeLight", "Xcode 浅色"),

    @SerialName("xcodeDark")
    XCODE_DARK("xcodeDark", "Xcode 深色"),

    @SerialName("oneLight")
    ONE_LIGHT("oneLight", "One 浅色"),

    @SerialName("oneDark")
    ONE_DARK("oneDark", "One 深色"),

    @SerialName("solarizedLight")
    SOLARIZED_LIGHT("solarizedLight", "Solarized 浅色"),

    @SerialName("solarizedDark")
    SOLARIZED_DARK("solarizedDark", "Solarized 深色"),

    @SerialName("dracula")
    DRACULA("dracula", "Dracula"),

    @SerialName("nord")
    NORD("nord", "Nord"),

    @SerialName("monokai")
    MONOKAI("monokai", "Monokai");

    companion object {
        fun fromRawValue(raw: String): CodeHighlightTheme =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: AUTO
    }
}

@Serializable
enum class ReadingInfoSlot(val rawValue: String, val displayName: String) {
    @SerialName("none")
    NONE("none", "无"),

    @SerialName("chapterTitle")
    CHAPTER_TITLE("chapterTitle", "章节标题"),

    @SerialName("chapterProgress")
    CHAPTER_PROGRESS("chapterProgress", "章节进度"),

    @SerialName("bookProgress")
    BOOK_PROGRESS("bookProgress", "全书进度"),

    @SerialName("bookTitle")
    BOOK_TITLE("bookTitle", "书名"),

    @SerialName("time")
    TIME("time", "当前时间"),

    @SerialName("battery")
    BATTERY("battery", "电池电量");

    companion object {
        fun fromRawValue(raw: String): ReadingInfoSlot =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: NONE
    }
}

@Serializable
enum class BookshelfFolderStyle(val rawValue: String, val displayName: String) {
    @SerialName("stacked")
    STACKED("stacked", "堆叠"),

    @SerialName("grid2x2")
    GRID_2X2("grid2x2", "四宫格");

    companion object {
        fun fromRawValue(raw: String): BookshelfFolderStyle =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: GRID_2X2
    }
}

@Serializable
enum class ExcerptShareTemplate(val rawValue: String, val displayName: String) {
    @SerialName("classic")
    CLASSIC("classic", "经典卡片"),

    @SerialName("minimalQuote")
    MINIMAL_QUOTE("minimalQuote", "简约引号"),

    @SerialName("elegantVerticalHeader")
    ELEGANT_VERTICAL_HEADER("elegantVerticalHeader", "雅致竖标"),

    @SerialName("fullVerticalCJK")
    FULL_VERTICAL_CJK("fullVerticalCJK", "全竖排");

    companion object {
        fun fromRawValue(raw: String): ExcerptShareTemplate =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: CLASSIC
    }
}

@Serializable
data class ReadTheme(
    val id: Long = 0L,
    val name: String,
    val backgroundColorHex: String,
    val textColorHex: String,
    val accentColorHex: String = "0A84FF",
    val backgroundImagePath: String = "",
    val isDark: Boolean = false
) {
    val cleanBackgroundColorHex: String
        get() = cleanHex(backgroundColorHex)

    val cleanTextColorHex: String
        get() = cleanHex(textColorHex)

    val cleanAccentColorHex: String
        get() = cleanHex(accentColorHex)

    companion object {
        fun cleanHex(hex: String): String {
            val trimmed = hex.trim().removePrefix("#")
            if (trimmed.length == 8) {
                return trimmed.takeLast(6).uppercase()
            }
            return trimmed.uppercase()
        }

        val paperLight = ReadTheme(
            id = 1L,
            name = "纸白",
            backgroundColorHex = "F8F5EE",
            textColorHex = "2B2926",
            accentColorHex = "5B5BD6",
            backgroundImagePath = "",
            isDark = false
        )

        val sepiaWarm = ReadTheme(
            id = 2L,
            name = "暖黄",
            backgroundColorHex = "F2E8D0",
            textColorHex = "3F3322",
            accentColorHex = "9A5F24",
            backgroundImagePath = "",
            isDark = false
        )

        val mintEyeCare = ReadTheme(
            id = 3L,
            name = "护眼绿",
            backgroundColorHex = "DFEBDD",
            textColorHex = "1F3326",
            accentColorHex = "2F7D4F",
            backgroundImagePath = "",
            isDark = false
        )

        val charcoalDark = ReadTheme(
            id = 4L,
            name = "深灰",
            backgroundColorHex = "1B1C20",
            textColorHex = "D6D7DC",
            accentColorHex = "8E8EF5",
            backgroundImagePath = "",
            isDark = true
        )

        val oledBlack = ReadTheme(
            id = 5L,
            name = "纯黑",
            backgroundColorHex = "000000",
            textColorHex = "CFD0D6",
            accentColorHex = "8E8EF5",
            backgroundImagePath = "",
            isDark = true
        )

        val defaultThemes: List<ReadTheme> = listOf(
            paperLight,
            sepiaWarm,
            mintEyeCare,
            charcoalDark,
            oledBlack
        )
    }
}

@Serializable
data class BookStyle(
    val fontSize: Double = 18.0,
    val lineHeight: Double = 1.68,
    val paragraphSpacing: Double = 8.0,
    val letterSpacing: Double = 0.0,
    val marginHorizontal: Double = 24.0,
    val marginVertical: Double = 20.0,
    val indent: Double = 2.0,
    val fontFamily: String = "System",
    val fontWeight: Int = 400,
    val headingScale: Double = 1.35,
    val textAlignment: TextAlignmentOption = TextAlignmentOption.JUSTIFY,
    val writingMode: WritingMode = WritingMode.AUTO,
    val pageTurnStyle: PageTurnStyle = PageTurnStyle.SLIDE,
    val columnMode: ColumnMode = ColumnMode.AUTO,
    val columnThreshold: Double = 720.0,
    val chineseConversion: ChineseConversionMode = ChineseConversionMode.NONE,
    val codeHighlightTheme: CodeHighlightTheme = CodeHighlightTheme.AUTO,
    val customCSS: String = "",
    val customCSSEnabled: Boolean = false,
    val useBookStyles: Boolean = true,
    val bgimgPath: String = "",
    val bgimgFit: BackgroundImageFit = BackgroundImageFit.COVER,
    val bgimgBlur: Double = 0.0,
    val bgimgOpacity: Double = 1.0
)

@Serializable
data class ReadingInfoConfig(
    val headerLeft: ReadingInfoSlot = ReadingInfoSlot.CHAPTER_TITLE,
    val headerCenter: ReadingInfoSlot = ReadingInfoSlot.NONE,
    val headerRight: ReadingInfoSlot = ReadingInfoSlot.TIME,
    val footerLeft: ReadingInfoSlot = ReadingInfoSlot.CHAPTER_PROGRESS,
    val footerCenter: ReadingInfoSlot = ReadingInfoSlot.NONE,
    val footerRight: ReadingInfoSlot = ReadingInfoSlot.BOOK_PROGRESS,
    val fontSize: Double = 11.0,
    val marginTop: Double = 10.0,
    val marginBottom: Double = 10.0,
    val marginHorizontal: Double = 24.0
)
