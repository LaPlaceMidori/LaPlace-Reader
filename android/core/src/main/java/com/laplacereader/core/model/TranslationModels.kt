package com.laplacereader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.UUID

@Serializable
enum class TranslationServiceType(val rawValue: String, val displayName: String) {
    @SerialName("ai")
    AI("ai", "AI 翻译"),

    @SerialName("deepl")
    DEEPL("deepl", "DeepL"),

    @SerialName("google")
    GOOGLE("google", "谷歌翻译"),

    @SerialName("azure")
    AZURE("azure", "微软 Azure 翻译"),

    @SerialName("systemDictionary")
    SYSTEM_DICTIONARY("systemDictionary", "系统词典");

    companion object {
        fun fromRawValue(raw: String): TranslationServiceType {
            val normalized = raw.trim().lowercase()
            if (normalized == "applenative" || normalized == "systemdictionary") {
                return SYSTEM_DICTIONARY
            }
            return entries.firstOrNull { it.rawValue.equals(normalized, ignoreCase = true) } ?: AI
        }
    }
}

typealias TranslateProviderKind = TranslationServiceType

@Serializable
enum class TranslationDisplayMode(val rawValue: String, val displayName: String) {
    @SerialName("off")
    OFF("off", "关闭"),

    @SerialName("translationOnly")
    TRANSLATION_ONLY("translationOnly", "仅译文"),

    @SerialName("originalOnly")
    ORIGINAL_ONLY("originalOnly", "仅原文"),

    @SerialName("bilingual")
    BILINGUAL("bilingual", "双语对照");

    companion object {
        fun fromRawValue(raw: String): TranslationDisplayMode =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: OFF
    }
}

@Serializable
enum class TranslationLanguage(val code: String, val displayName: String) {
    @SerialName("auto")
    AUTO("auto", "自动检测"),

    @SerialName("en")
    ENGLISH("en", "英语"),

    @SerialName("zh-CN")
    SIMPLIFIED_CHINESE("zh-CN", "简体中文"),

    @SerialName("zh-TW")
    TRADITIONAL_CHINESE("zh-TW", "繁体中文"),

    @SerialName("ar")
    ARABIC("ar", "阿拉伯语"),

    @SerialName("bg")
    BULGARIAN("bg", "保加利亚语"),

    @SerialName("ca")
    CATALAN("ca", "加泰罗尼亚语"),

    @SerialName("crh-Latn")
    CRIMEAN_TATAR_LATIN("crh-Latn", "克里米亚鞑靼语（拉丁）"),

    @SerialName("crh")
    CRIMEAN_TATAR_CYRILLIC("crh", "克里米亚鞑靼语（西里尔）"),

    @SerialName("hr")
    CROATIAN("hr", "克罗地亚语"),

    @SerialName("cs")
    CZECH("cs", "捷克语"),

    @SerialName("da")
    DANISH("da", "丹麦语"),

    @SerialName("nl")
    DUTCH("nl", "荷兰语"),

    @SerialName("fi")
    FINNISH("fi", "芬兰语"),

    @SerialName("fr")
    FRENCH("fr", "法语"),

    @SerialName("de")
    GERMAN("de", "德语"),

    @SerialName("el")
    GREEK("el", "希腊语"),

    @SerialName("hi")
    HINDI("hi", "印地语"),

    @SerialName("hu")
    HUNGARIAN("hu", "匈牙利语"),

    @SerialName("id")
    INDONESIAN("id", "印度尼西亚语"),

    @SerialName("it")
    ITALIAN("it", "意大利语"),

    @SerialName("ja")
    JAPANESE("ja", "日语"),

    @SerialName("ko")
    KOREAN("ko", "韩语"),

    @SerialName("ms")
    MALAY("ms", "马来语"),

    @SerialName("mt")
    MALTESE("mt", "马耳他语"),

    @SerialName("nb")
    NORWEGIAN("nb", "挪威语"),

    @SerialName("pl")
    POLISH("pl", "波兰语"),

    @SerialName("pt")
    PORTUGUESE("pt", "葡萄牙语"),

    @SerialName("ro")
    ROMANIAN("ro", "罗马尼亚语"),

    @SerialName("ru")
    RUSSIAN("ru", "俄语"),

    @SerialName("sk")
    SLOVAK("sk", "斯洛伐克语"),

    @SerialName("sl")
    SLOVENIAN("sl", "斯洛文尼亚语"),

    @SerialName("es")
    SPANISH("es", "西班牙语"),

    @SerialName("sv")
    SWEDISH("sv", "瑞典语"),

    @SerialName("ta")
    TAMIL("ta", "泰米尔语"),

    @SerialName("te")
    TELUGU("te", "泰卢固语"),

    @SerialName("th")
    THAI("th", "泰语"),

    @SerialName("tr")
    TURKISH("tr", "土耳其语"),

    @SerialName("uk")
    UKRAINIAN("uk", "乌克兰语"),

    @SerialName("vi")
    VIETNAMESE("vi", "越南语");

    val nativeName: String
        get() = displayName

    companion object {
        fun fromCode(code: String): TranslationLanguage {
            val lower = code.trim().lowercase()
            if (lower == "auto") return AUTO
            return entries.firstOrNull { it.code.equals(lower, ignoreCase = true) } ?: ENGLISH
        }
    }
}

@Serializable
data class TranslationConfig(
    val selectionProvider: TranslationServiceType = TranslationServiceType.AI,
    val selectionFromLanguage: TranslationLanguage = TranslationLanguage.AUTO,
    val selectionToLanguage: TranslationLanguage = TranslationLanguage.SIMPLIFIED_CHINESE,
    val autoTranslateSelection: Boolean = false,
    val fullTextProvider: TranslationServiceType = TranslationServiceType.AI,
    val fullTextFromLanguage: TranslationLanguage = TranslationLanguage.AUTO,
    val fullTextToLanguage: TranslationLanguage = TranslationLanguage.SIMPLIFIED_CHINESE,
    val defaultDisplayMode: TranslationDisplayMode = TranslationDisplayMode.OFF,
    val bookDisplayModes: Map<String, TranslationDisplayMode> = emptyMap(),
    val deeplEndpointURL: String = "https://api-free.deepl.com/v2/translate",
    val azureRegion: String = "global"
) {
    fun displayModeForBook(bookId: Long): TranslationDisplayMode =
        bookDisplayModes[bookId.toString()] ?: defaultDisplayMode

    fun withBookDisplayMode(bookId: Long, mode: TranslationDisplayMode): TranslationConfig =
        copy(bookDisplayModes = bookDisplayModes + (bookId.toString() to mode))

    companion object {
        fun apiKeyRef(provider: TranslationServiceType): String =
            "translate.${provider.rawValue}.apiKey"
    }
}

@Serializable
enum class SearchDisplayMode(val rawValue: String, val displayName: String) {
    @SerialName("popup")
    POPUP("popup", "应用内弹窗"),

    @SerialName("inAppBrowser")
    IN_APP_BROWSER("inAppBrowser", "应用内浏览"),

    @SerialName("externalBrowser")
    EXTERNAL_BROWSER("externalBrowser", "外部浏览器");

    companion object {
        fun fromRawValue(raw: String): SearchDisplayMode =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: EXTERNAL_BROWSER
    }
}

@Serializable
data class SearchEngineConfig(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val urlTemplate: String,
    val isBuiltin: Boolean = false
) {
    fun buildUrlString(query: String): String? {
        val encoded = URLEncoder.encode(query, StandardCharsets.UTF_8.name()).replace("+", "%20")
        val finalUrl = urlTemplate.replace("{query}", encoded)
        return runCatching {
            val uri = URI(finalUrl)
            val scheme = uri.scheme?.lowercase()
            if (scheme == "http" || scheme == "https") finalUrl else null
        }.getOrNull()
    }

    companion object {
        val builtins: List<SearchEngineConfig> = listOf(
            SearchEngineConfig(
                id = "bing",
                name = "必应",
                urlTemplate = "https://www.bing.com/search?q={query}",
                isBuiltin = true
            ),
            SearchEngineConfig(
                id = "google",
                name = "谷歌",
                urlTemplate = "https://www.google.com/search?q={query}",
                isBuiltin = true
            ),
            SearchEngineConfig(
                id = "duckduckgo",
                name = "DuckDuckGo",
                urlTemplate = "https://duckduckgo.com/?q={query}",
                isBuiltin = true
            ),
            SearchEngineConfig(
                id = "baidu",
                name = "百度",
                urlTemplate = "https://www.baidu.com/s?wd={query}",
                isBuiltin = true
            )
        )
    }
}

@Serializable
data class ChapterSplitRule(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val pattern: String,
    val samples: List<String> = emptyList(),
    val isBuiltin: Boolean = false,
    val caseSensitive: Boolean = false,
    val multiLine: Boolean = true
) {
    fun compileRegex(): Regex {
        val options = buildSet {
            if (!caseSensitive) add(RegexOption.IGNORE_CASE)
            if (multiLine) add(RegexOption.MULTILINE)
        }
        return Regex(pattern, options)
    }

    companion object {
        const val DEFAULT_RULE_ID = "default_chapter_rule"
        const val VOLUME_COLON_RULE_ID = "volume_colon_chapter"

        val builtinPresets: List<ChapterSplitRule> = listOf(
            ChapterSplitRule(
                id = DEFAULT_RULE_ID,
                name = "默认（中英文混合）",
                pattern = """^(?:(.+[ 　]+)|())((?:第[一二三四五六七八九十零〇百千万两0123456789]+[章卷节回]|卷[一二三四五六七八九十零〇百千万两0123456789]+)(?:[ 　]+(?:\S.*)?)?|(?:chap(?:ter)?\.?|vol(?:ume)?\.?|book|bk)(?:[ 　]*\d+|[ 　]+\S)(?:.*)?)[ 　]*$""",
                samples = listOf(
                    "第一章 起始之地",
                    "第十二卷 风云再起",
                    "Chapter 12: The Journey",
                    "chap 3. another life",
                    "Book 1 - Dawn of Era",
                    "Vol.2 A new world"
                ),
                isBuiltin = true,
                caseSensitive = false,
                multiLine = true
            ),
            ChapterSplitRule(
                id = VOLUME_COLON_RULE_ID,
                name = "分卷冒号（卷名 : 章节名）",
                pattern = """^[^ \t\u3000\r\n：:][^：\r\n:]{0,36}[ \t\u3000]+[：:][ \t\u3000]+\S.*$""",
                samples = listOf(
                    "暖场 : 1.那个布里塔尼亚人",
                    "第一卷 : 第1章 起始",
                    "番外 : 游泳健身了解一下"
                ),
                isBuiltin = true,
                caseSensitive = false,
                multiLine = true
            ),
            ChapterSplitRule(
                id = "cn_only_numeric",
                name = "中文（第X章）",
                pattern = """^\s*第[一二三四五六七八九十零〇百千万两0123456789]+章(?:[ ：:.-].*)?$""",
                samples = listOf(
                    "第一章 少年出山",
                    "第二十章 ：终极之战",
                    "第3章- 遗失的记忆"
                ),
                isBuiltin = true,
                caseSensitive = false,
                multiLine = true
            ),
            ChapterSplitRule(
                id = "en_chapter_number",
                name = "英文（Chapter N）",
                pattern = """^\s*chapter\s+\d+(?:[ .:-].*)?$""",
                samples = listOf(
                    "Chapter 1: Beginning",
                    "chapter 23 - A twist",
                    "CHAPTER 99. Finale"
                ),
                isBuiltin = true,
                caseSensitive = false,
                multiLine = true
            ),
            ChapterSplitRule(
                id = "en_volume_number",
                name = "英文（Volume / Book）",
                pattern = """^\s*(volume|book)\s+\d+(?:[ .:-].*)?$""",
                samples = listOf(
                    "Volume 1: Arrival",
                    "Book 2 - Secrets",
                    "volume 03 introduction"
                ),
                isBuiltin = true,
                caseSensitive = false,
                multiLine = true
            )
        )

        val defaultRule: ChapterSplitRule
            get() = builtinPresets.first()
    }
}
