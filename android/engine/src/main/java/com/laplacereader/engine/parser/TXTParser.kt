package com.laplacereader.engine.parser

import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.core.model.ChapterSplitRule
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.BookEngineError
import com.laplacereader.engine.model.BookTOCItem
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.model.TextRun
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin Smart TXT Book Parser — exact parity with perfected macOS `TXTParser.swift`:
 * - Strict-UTF-8-first multi-encoding detection (BOM UTF-8/16/32, BOM-less UTF-16 heuristic, strict UTF-8,
 *   scored GB18030/GBK, Big5, Shift-JIS, EUC-KR, Windows-1252, ISO-Latin-1).
 * - Filename-first metadata extraction (`《Title》`, `Title - Author`, `Title（作者：X）`, etc., stripping `_<timestamp>`)
 *   + strict pre-synopsis / pre-chapter header scanning (never scrapes `《...》` inside synopsis!).
 * - Smart 4-Tier Chapter Splitting (Tier A standard CN/EN headings, Tier B `Volume : Chapter`, Tier C standalone numbered
 *   with median gap >= 300 & monotonic check, Tier D 20,000-char line-safe chunking).
 * - Coalesces decorative divider lines into [ContentBlock.HorizontalRule] and strips leading `\u3000`/em spaces cleanly.
 */
object TXTParser {

    const val FALLBACK_CHUNK_TARGET_CHARS = 20_000

    data class DecodedTextResult(
        val text: String,
        val encodingName: String
    )

    // MARK: - Public Entry Points

    fun extractMetadata(file: File): BookMetadata {
        if (!file.exists()) {
            throw BookEngineError.FileNotFound(file.absolutePath)
        }
        val bytes = readFilePrefix(file, maxBytes = 65_536)
        val decoded = decodeText(bytes)
        val normalized = decoded.text.replace("\r\n", "\n").replace("\r", "\n")
        val (title, author, desc, lang) = extractMetadataFields(normalized, file)
        return BookMetadata(
            title = title,
            author = author,
            description = desc,
            language = lang,
            format = BookFormat.TXT,
            coverImageBytes = null
        )
    }

    fun open(file: File, chapterSplitRule: ChapterSplitRule? = null): ParsedBook {
        if (!file.exists()) {
            throw BookEngineError.FileNotFound(file.absolutePath)
        }
        val bytes = file.readBytes()
        val decoded = decodeText(bytes)
        return parse(decoded.text, sourceFile = file, chapterSplitRule = chapterSplitRule)
    }

    fun parse(
        rawText: String,
        sourceFile: File,
        chapterSplitRule: ChapterSplitRule? = null
    ): ParsedBook {
        val normalized = rawText.replace("\r\n", "\n").replace("\r", "\n")
        val (title, author, desc, lang) = extractMetadataFields(normalized, sourceFile)
        val metadata = BookMetadata(
            title = title,
            author = author,
            description = desc,
            language = lang,
            format = BookFormat.TXT,
            coverImageBytes = null
        )

        val rawSections = splitIntoSections(normalized, chapterSplitRule, fallbackTitle = title)
        val chapters = ArrayList<BookChapter>(rawSections.size)
        val toc = ArrayList<BookTOCItem>(rawSections.size)

        for ((idx, section) in rawSections.withIndex()) {
            val blocks = mutableListOf<ContentBlock>()
            val cleanTitle = trimParagraphLine(section.title)
            if (cleanTitle.isNotEmpty()) {
                blocks.add(ContentBlock.Heading(level = 1, text = cleanTitle))
            }
            for (line in section.body.split('\n')) {
                val trimmed = trimParagraphLine(line)
                if (trimmed.isNotEmpty()) {
                    if (isDecorativeDividerLine(trimmed)) {
                        if (blocks.lastOrNull() is ContentBlock.HorizontalRule) continue
                        blocks.add(ContentBlock.HorizontalRule)
                    } else {
                        blocks.add(ContentBlock.Paragraph(runs = listOf(TextRun(text = trimmed))))
                    }
                }
            }
            if (blocks.isEmpty()) {
                blocks.add(ContentBlock.Paragraph(runs = listOf(TextRun(text = cleanTitle.ifEmpty { section.title }))))
            }

            val href = "txt-chapter-$idx"
            val plain = blocks.map { it.plainText }.filter { it.isNotEmpty() }.joinToString("\n")
            chapters.add(
                BookChapter(
                    id = href,
                    index = idx,
                    title = section.title,
                    href = href,
                    plainText = plain,
                    blocks = blocks
                )
            )
            toc.add(
                BookTOCItem(
                    id = "toc-$idx",
                    title = section.title,
                    href = href,
                    chapterIndex = idx,
                    level = 0
                )
            )
        }

        return ParsedBook(
            sourceFile = sourceFile,
            metadata = metadata,
            toc = toc,
            chapters = chapters
        )
    }

    // MARK: - Smart Multi-Encoding Detection

    fun decodeText(bytes: ByteArray): DecodedTextResult {
        if (bytes.isEmpty()) {
            return DecodedTextResult(text = "", encodingName = "UTF-8")
        }

        val b0 = bytes[0].toInt() and 0xFF
        val b1 = if (bytes.size > 1) bytes[1].toInt() and 0xFF else -1
        val b2 = if (bytes.size > 2) bytes[2].toInt() and 0xFF else -1
        val b3 = if (bytes.size > 3) bytes[3].toInt() and 0xFF else -1

        // 1. BOM checks
        if (bytes.size >= 3 && b0 == 0xEF && b1 == 0xBB && b2 == 0xBF) {
            decodeStrict(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)?.let {
                return DecodedTextResult(it, "UTF-8-BOM")
            }
            return DecodedTextResult(String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8), "UTF-8-BOM")
        }
        if (bytes.size >= 4 && b0 == 0x00 && b1 == 0x00 && b2 == 0xFE && b3 == 0xFF) {
            runCatching { String(bytes, 4, bytes.size - 4, Charset.forName("UTF-32BE")) }.getOrNull()?.let {
                return DecodedTextResult(it, "UTF-32BE")
            }
        }
        if (bytes.size >= 4 && b0 == 0xFF && b1 == 0xFE && b2 == 0x00 && b3 == 0x00) {
            runCatching { String(bytes, 4, bytes.size - 4, Charset.forName("UTF-32LE")) }.getOrNull()?.let {
                return DecodedTextResult(it, "UTF-32LE")
            }
        }
        if (bytes.size >= 2 && b0 == 0xFF && b1 == 0xFE) {
            return DecodedTextResult(String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE), "UTF-16LE")
        }
        if (bytes.size >= 2 && b0 == 0xFE && b1 == 0xFF) {
            return DecodedTextResult(String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE), "UTF-16BE")
        }

        // 2. BOM-less UTF-16 heuristic
        detectBOMlessUTF16(bytes)?.let { return it }

        // 3. Strict UTF-8 FIRST! (Guaranteed valid for ASCII, European accented UTF-8, CJK UTF-8, Emoji)
        decodeStrict(bytes, 0, bytes.size, StandardCharsets.UTF_8)?.let {
            return DecodedTextResult(it, "UTF-8")
        }

        // 4. Legacy non-UTF-8 encodings scored on a line-aligned prefix (up to 64 KB)
        val candidates = buildList<Pair<String, Charset>> {
            runCatching { Charset.forName("GB18030") }.getOrNull()?.let { add("GB18030" to it) }
            runCatching { Charset.forName("Shift_JIS") }.getOrNull()?.let { add("Shift-JIS" to it) }
            runCatching { Charset.forName("Big5-HKSCS") }.getOrElse {
                runCatching { Charset.forName("Big5") }.getOrNull()
            }?.let { add("Big5" to it) }
            runCatching { Charset.forName("EUC-KR") }.getOrNull()?.let { add("EUC-KR" to it) }
            runCatching { Charset.forName("windows-1252") }.getOrNull()?.let { add("Windows-1252" to it) }
            add("ISO-Latin-1" to StandardCharsets.ISO_8859_1)
        }

        val sample = if (bytes.size > 65_536) trimToSafeLineBoundary(bytes.copyOfRange(0, 65_536)) else bytes
        var bestName: String? = null
        var bestCharset: Charset? = null
        var bestScore = Double.NEGATIVE_INFINITY

        for ((name, cs) in candidates) {
            val decodedSample = decodeSampleSafely(sample, cs) ?: continue
            val score = scoreDecodedText(decodedSample, name)
            if (bestCharset == null || score > bestScore) {
                bestName = name
                bestCharset = cs
                bestScore = score
            }
        }

        if (bestName != null && bestCharset != null) {
            return DecodedTextResult(String(bytes, bestCharset), bestName)
        }
        runCatching { Charset.forName("GB18030") }.getOrNull()?.let { gb ->
            return DecodedTextResult(String(bytes, gb), "GB18030")
        }
        return DecodedTextResult(String(bytes, StandardCharsets.ISO_8859_1), "ISO-Latin-1")
    }

    private fun decodeStrict(bytes: ByteArray, offset: Int, length: Int, charset: Charset): String? {
        return try {
            val decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes, offset, length)).toString()
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeSampleSafely(sample: ByteArray, charset: Charset): String? {
        decodeStrict(sample, 0, sample.size, charset)?.let { return it }
        val maxDrop = min(3, max(1, sample.size - 1))
        for (drop in 1..maxDrop) {
            decodeStrict(sample, 0, sample.size - drop, charset)?.let { return it }
        }
        return null
    }

    private fun detectBOMlessUTF16(bytes: ByteArray): DecodedTextResult? {
        val sampleCount = min(bytes.size, 512)
        if (sampleCount < 8) return null
        var evenNulls = 0
        var oddNulls = 0
        for (idx in 0 until sampleCount) {
            if (bytes[idx].toInt() == 0) {
                if (idx % 2 == 0) evenNulls++ else oddNulls++
            }
        }
        val threshold = sampleCount / 6
        if (oddNulls > threshold && evenNulls < oddNulls / 4) {
            return DecodedTextResult(String(bytes, StandardCharsets.UTF_16LE), "UTF-16LE")
        }
        if (evenNulls > threshold && oddNulls < evenNulls / 4) {
            return DecodedTextResult(String(bytes, StandardCharsets.UTF_16BE), "UTF-16BE")
        }
        return null
    }

    private val COMMON_SIMPLIFIED_CHINESE: Set<Char> =
        "的一是不了人我在有他这为之大来以个中上们到说国和地也子时道出而要于就下得可你年生自会那后能对着事其里所去行过家十用发天如然作方成者多日都三小军二无同么经法当起与好看学进种将还分此心前面又定见只主没公从知动现开长明已体情把高实向问力理正机手分给话回体章卷节回集诗古书名作者简介前言序目录春秋冬夏山水风花雪月草木城河鸟星海天云夜梦影声光色白黑红青金银玉龙凤剑道心意感时泪别恨惊深远近高低大小多少前后左右上下内外东西南北".toSet()

    private val COMMON_TRADITIONAL_CHINESE: Set<Char> =
        "這為國說時來會經發動對開長門問間關見點無從樣當實進還過後裡個們師記寫話語讀聽體機電氣車東風馬鳥魚龍華萬與專業義樂習變讓認識請謝歡愛夢畫歲歷史詩詞傳統總結線網絡編輯書學紅樓夢卷節章傳記觀點應應該際現實".toSet()

    private val COMMON_KOREAN_HANGUL: Set<Char> =
        "이가은는을를의에다하고지서로한수있것그사람들보되나도어기자리정일제장적으인대시전성중과와안못더만야요니까면데게때문생각알말없좋같크작많새우내너저하세입니안녕국테스시작끝".toSet()

    private val COMMON_JAPANESE_HIRAGANA: Set<Char> =
        "のはにをがでてとたしるいうんあえおかきくけこさすせそたちつてとなぬねまみむめもやゆよらりるれろわ".toSet()

    private val CJK_PUNCTUATION_SET: Set<Char> =
        "，。、；：？！《》“”‘’（）【】—…·「」『』〔〕".toSet()

    private fun scoreDecodedText(text: String, encodingName: String): Double {
        var commonCJK = 0
        var commonSimpHits = 0
        var commonTradHits = 0
        var hiragana = 0
        var commonHiraganaHits = 0
        var katakana = 0
        var halfwidthKatakana = 0
        var hangul = 0
        var commonHangulHits = 0
        var latinAccented = 0
        var cjkPunct = 0
        var weirdSymbols = 0
        var controlOrBad = 0
        var rareOrPrivate = 0
        var asciiSpaces = 0
        var totalNonASCII = 0

        for (ch in text) {
            if (ch == ' ') asciiSpaces++
            if (ch in CJK_PUNCTUATION_SET) cjkPunct++
            if (ch in COMMON_SIMPLIFIED_CHINESE) commonSimpHits++
            if (ch in COMMON_TRADITIONAL_CHINESE) commonTradHits++
            if (ch in COMMON_KOREAN_HANGUL) commonHangulHits++
            if (ch in COMMON_JAPANESE_HIRAGANA) commonHiraganaHits++

            val v = ch.code
            if (v >= 0x80) totalNonASCII++

            when {
                v == 0xFFFD -> controlOrBad += 8
                v < 0x20 && v != 0x09 && v != 0x0A && v != 0x0D -> controlOrBad += 4
                v in 0x4E00..0x9FFF -> commonCJK++
                v in 0x3400..0x4DBF -> rareOrPrivate += 2
                v in 0x3040..0x309F -> hiragana++
                v in 0x30A0..0x30FF -> katakana++
                v in 0xFF61..0xFF9F -> halfwidthKatakana++
                v in 0xAC00..0xD7AF -> hangul++
                v in 0x00C0..0x024F -> latinAccented++
                (v in 0xE000..0xF8FF) || (v in 0x0080..0x009F) || (v in 0xF900..0xFAFF) -> rareOrPrivate += 3
                (v in 0x2500..0x26FF) || (v in 0x0370..0x04FF) || (v in 0x2100..0x24FF) -> weirdSymbols++
            }
        }

        var score = when (encodingName) {
            "GB18030" -> commonCJK * 2.5 +
                commonSimpHits * 5.0 +
                cjkPunct * 6.0 -
                hangul * 4.0 -
                (hiragana + katakana) * 2.0 -
                halfwidthKatakana * 6.0 -
                weirdSymbols * 4.0

            "Big5" -> commonCJK * 2.3 +
                commonTradHits * 5.2 +
                cjkPunct * 6.0 -
                hangul * 4.0 -
                (hiragana + katakana) * 2.0 -
                halfwidthKatakana * 6.0 -
                weirdSymbols * 4.0

            "Shift-JIS" -> {
                val kanaTotal = hiragana + katakana
                var s = commonHiraganaHits * 6.5 +
                    hiragana * 3.0 +
                    katakana * 2.0 +
                    commonCJK * 1.4 +
                    cjkPunct * 4.0 -
                    halfwidthKatakana * 6.0 -
                    weirdSymbols * 4.0
                if (kanaTotal == 0 && commonCJK > 0) s -= commonCJK * 3.0
                s
            }

            "EUC-KR" -> {
                val commonHangulRatio = if (hangul > 0) commonHangulHits.toDouble() / hangul else 0.0
                val hanjaMixRatio = if (hangul + commonCJK > 0) commonCJK.toDouble() / (hangul + commonCJK) else 0.0
                var s = commonHangulHits * 6.5 +
                    hangul * (if (commonHangulRatio >= 0.25) 2.6 else 0.4) +
                    asciiSpaces * 0.6 -
                    commonCJK * (if (hanjaMixRatio > 0.20) 3.5 else 0.5) -
                    weirdSymbols * 4.0
                if (hangul > 4 && commonHangulHits == 0) s -= hangul * 3.0
                s
            }

            "Windows-1252" -> latinAccented * 2.5 - rareOrPrivate * 2.5 - weirdSymbols * 2.0
            "ISO-Latin-1" -> latinAccented * 2.0 - rareOrPrivate * 3.0 - weirdSymbols * 2.0
            else -> 0.0
        }

        score -= controlOrBad * 12.0
        score -= rareOrPrivate * 5.0

        if (encodingName == "GB18030" && totalNonASCII > 0 && commonCJK > 0 && hangul == 0 && hiragana == 0) {
            score += 0.5
        }
        return score
    }

    // MARK: - Decorative Divider Detection

    private val DECORATIVE_DIVIDER_CHARS: Set<Char> = "_=-*—–~·━─═―－＿＝＊～".toSet()
    private val DECORATIVE_DIVIDER_WS: Set<Char> = " \t\u3000\u2002\u2003\u00A0".toSet()

    internal fun isDecorativeDividerLine(trimmed: String): Boolean {
        if (trimmed.length < 4) return false
        var dividerCharCount = 0
        for (ch in trimmed) {
            when {
                ch in DECORATIVE_DIVIDER_CHARS -> dividerCharCount++
                ch in DECORATIVE_DIVIDER_WS -> continue
                else -> return false
            }
        }
        return dividerCharCount >= 4
    }

    // MARK: - Metadata Extraction (Filename + Strict Pre-Synopsis / Pre-Chapter Header Scan)

    private val LIBRARY_TIMESTAMP_SUFFIX_REGEX = Regex("""_\d{10,14}$""")
    private val FILENAME_BOOK_BRACKET_REGEX = Regex("""《([^》]+)》""")
    private val FILENAME_PAREN_AUTHOR_REGEX = Regex(
        """^(.+?)\s*[（(]\s*(?:作者|著|author|by)\s*[：:]?\s*([^）)]+?)\s*[）)]$""",
        RegexOption.IGNORE_CASE
    )
    private val FILENAME_TRAILING_AUTHOR_REGEX = Regex(
        """^(.+?)[_\s]+(?:作者|著|author)\s*[：:]\s*(.+)$""",
        RegexOption.IGNORE_CASE
    )
    private val FILENAME_BY_AUTHOR_REGEX = Regex("""^(.+?)\s+by\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val FILENAME_SPACED_DASH_REGEX = Regex("""[ \t\u3000]+[-—–][ \t\u3000]+""")
    private val FILENAME_NUMERIC_RANGE_REGEX = Regex("""^\d+(?:\s*[-~—–]\s*\d+)?$""")
    private val FILENAME_VOLUME_SUFFIX_REGEX = Regex(
        """^(?:第[一二三四五六七八九十零〇百千万两0-9]+[卷部册辑篇季章回]|(?:vol\.?|volume|part|book|season|ep\.?|episode)\s*\d+.*)$""",
        RegexOption.IGNORE_CASE
    )
    private val FILENAME_AFTER_BOOK_AUTHOR_LABEL_REGEX = Regex("""^(?:作者|著|author)\s*[：:]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val FILENAME_AFTER_BOOK_BY_REGEX = Regex("""^by\s+(.+)$""", RegexOption.IGNORE_CASE)
    private val FILENAME_AFTER_BOOK_DASH_REGEX = Regex("""^[-—–]\s*(.+)$""")

    private val SYNOPSIS_START_REGEX = Regex(
        """^(?:简介|簡介|内容简介|內容簡介|内容提要|作品简介|文案|description|summary)(?:\s*[：:]\s*(.*)|\s*)$""",
        RegexOption.IGNORE_CASE
    )
    private val EXPLICIT_TITLE_KEY_REGEX = Regex("""^(?:书名|書名|作品名|小说名|title)\s*[：:]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val EXPLICIT_AUTHOR_KEY_REGEX = Regex("""^(?:作者|著|author|by)\s*[：:]\s*(.+)$""", RegexOption.IGNORE_CASE)
    private val STANDALONE_BOOK_TITLE_REGEX = Regex("""^《([^》]{1,60})》$""")

    private val FILENAME_NON_AUTHOR_TAGS = setOf(
        "完结", "全本", "精校", "精校版", "校对", "校对版", "无删减", "未删节",
        "番外全", "全集", "合集", "修订版", "典藏版", "珍藏版", "完整版", "txt"
    )

    private val AD_BANNER_KEYWORDS = listOf(
        "整理", "下载", "群", "版权", "http://", "https://", "www.",
        "【", "】", "盗版", "正版", "私聊", "免费提取", "提醒您"
    )

    private data class MetadataFields(
        val title: String,
        val author: String,
        val description: String,
        val language: String?
    )

    private data class FilenameMetadata(
        val title: String,
        val author: String,
        val hasStructuredTitle: Boolean
    )

    private fun extractMetadataFields(text: String, file: File): MetadataFields {
        val rawStem = file.nameWithoutExtension.trim()
        val cleanedStem = stripLibraryTimestampSuffix(rawStem)

        val parsedFilename = parseFilenameMetadata(cleanedStem)
        var title = parsedFilename.title
        var author = parsedFilename.author
        val hasStructuredFilenameTitle = parsedFilename.hasStructuredTitle
        var description = ""

        val headerChunk = text.take(65_536)
        var nonEmptyCount = 0
        var inSynopsis = false
        val synopsisLines = mutableListOf<String>()
        var synopsisCharCount = 0
        var blanksAfterSynopsisStart = 0
        var previousCleanLine: String? = null
        var blanksSincePreviousLine = 0

        for (rawLine in headerChunk.split('\n')) {
            val trimmed = trimParagraphLine(rawLine)
            if (trimmed.isEmpty()) {
                if (inSynopsis) {
                    if (synopsisLines.isNotEmpty()) {
                        break
                    } else {
                        blanksAfterSynopsisStart++
                        if (blanksAfterSynopsisStart >= 2) break
                    }
                } else {
                    blanksSincePreviousLine++
                }
                continue
            }

            nonEmptyCount++
            if (nonEmptyCount > 50) break

            if (isHeaderStoppingChapterLine(trimmed, rawLine)) break

            if (inSynopsis) {
                if (isDecorativeDividerLine(trimmed)) break
                if (synopsisLines.size < 8 && synopsisCharCount < 400) {
                    val remaining = 400 - synopsisCharCount
                    val piece = if (trimmed.length > remaining) trimmed.take(remaining) else trimmed
                    if (piece.isNotEmpty()) {
                        synopsisLines.add(piece)
                        synopsisCharCount += piece.length + 1
                    }
                }
                if (synopsisLines.size >= 8 || synopsisCharCount >= 400) break
                continue
            }

            val synopsisRemainder = matchSynopsisStart(trimmed)
            if (synopsisRemainder != null) {
                inSynopsis = true
                if (synopsisRemainder.isNotEmpty()) {
                    val piece = synopsisRemainder.take(400)
                    synopsisLines.add(piece)
                    synopsisCharCount += piece.length + 1
                }
                previousCleanLine = null
                continue
            }

            var consumedAsMetadata = false

            firstMatchGroup(trimmed, EXPLICIT_TITLE_KEY_REGEX)?.let { explicitTitle ->
                consumedAsMetadata = true
                val cleaned = stripBookTitleBrackets(explicitTitle)
                if (cleaned.isNotEmpty() && cleaned.length <= 80 && !isLikelyAdOrGroupTag(cleaned)) {
                    if ((!hasStructuredFilenameTitle || isGenericOrNumericStem(cleanedStem)) && title.isEmpty()) {
                        title = cleaned
                    }
                }
            }

            firstMatchGroup(trimmed, EXPLICIT_AUTHOR_KEY_REGEX)?.let { explicitAuthor ->
                consumedAsMetadata = true
                val cleaned = cleanAuthorName(explicitAuthor)
                if (cleaned.isNotEmpty() && cleaned.length <= 60) {
                    if (author.isEmpty()) author = cleaned
                    if (!hasStructuredFilenameTitle && title.isEmpty() &&
                        blanksSincePreviousLine <= 1 &&
                        previousCleanLine != null &&
                        isValidTitleAboveAuthor(previousCleanLine)
                    ) {
                        title = stripBookTitleBrackets(previousCleanLine)
                    }
                }
            }

            if (!consumedAsMetadata && !hasStructuredFilenameTitle && title.isEmpty()) {
                firstMatchGroup(trimmed, STANDALONE_BOOK_TITLE_REGEX)?.let { standaloneTitle ->
                    val cleaned = standaloneTitle.trim()
                    if (cleaned.isNotEmpty() && !isLikelyAdOrGroupTag(cleaned)) {
                        title = cleaned
                        consumedAsMetadata = true
                    }
                }
            }

            previousCleanLine = if (consumedAsMetadata || isDecorativeDividerLine(trimmed) || isLikelyAdOrGroupBanner(trimmed)) {
                null
            } else {
                trimmed
            }
            blanksSincePreviousLine = 0
        }

        if (synopsisLines.isNotEmpty()) {
            description = synopsisLines.joinToString("\n")
        }

        if (title.isEmpty()) {
            title = cleanedStem.ifEmpty { rawStem }
        }

        val sample = text.take(1500)
        val cjkCount = sample.count { it.code in 0x4E00..0x9FFF }
        val language = if (cjkCount > 20) "zh" else "en"

        return MetadataFields(title, author, description, language)
    }

    private fun stripLibraryTimestampSuffix(stem: String): String {
        val m = LIBRARY_TIMESTAMP_SUFFIX_REGEX.find(stem) ?: return stem
        if (m.range.first <= 0) return stem
        val stripped = stem.substring(0, m.range.first).trim()
        return stripped.ifEmpty { stem }
    }

    private fun parseFilenameMetadata(stem: String): FilenameMetadata {
        val trimmed = stem.trim()
        if (trimmed.isEmpty()) return FilenameMetadata("", "", false)

        // 1. `《书名》` + optional author
        FILENAME_BOOK_BRACKET_REGEX.find(trimmed)?.let { m ->
            val bookTitle = m.groupValues[1].trim()
            if (bookTitle.isNotEmpty()) {
                val afterIdx = m.range.last + 1
                val afterRaw = if (afterIdx < trimmed.length) trimmed.substring(afterIdx).trim() else ""
                val parsedAuthor = parseAuthorFromFilenameRemainder(afterRaw)
                return FilenameMetadata(bookTitle, parsedAuthor, true)
            }
        }

        // 2. `书名（作者：X）` / `书名(作者:X)`
        FILENAME_PAREN_AUTHOR_REGEX.find(trimmed)?.let { m ->
            val left = stripBookTitleBrackets(m.groupValues[1])
            val right = cleanAuthorName(m.groupValues[2])
            if (left.isNotEmpty() && right.isNotEmpty() && right.length <= 60) {
                return FilenameMetadata(left, right, true)
            }
        }

        // 3. `书名 作者：X` / `书名_作者：X`
        FILENAME_TRAILING_AUTHOR_REGEX.find(trimmed)?.let { m ->
            val left = stripBookTitleBrackets(m.groupValues[1])
            val right = cleanAuthorName(m.groupValues[2])
            if (left.isNotEmpty() && right.isNotEmpty() && right.length <= 60) {
                return FilenameMetadata(left, right, true)
            }
        }

        // 4. `Title by Author`
        FILENAME_BY_AUTHOR_REGEX.find(trimmed)?.let { m ->
            val left = stripBookTitleBrackets(m.groupValues[1])
            val right = cleanAuthorName(m.groupValues[2])
            if (left.isNotEmpty() && right.isNotEmpty() && right.length <= 60 && !isNonAuthorFilenameSuffix(right)) {
                return FilenameMetadata(left, right, true)
            }
        }

        // 5. `书名 - 作者` / `书名 — 作者` / `书名 – 作者` (split on LAST spaced dash)
        val lastDash = FILENAME_SPACED_DASH_REGEX.findAll(trimmed).lastOrNull()
        if (lastDash != null) {
            val left = stripBookTitleBrackets(trimmed.substring(0, lastDash.range.first))
            val rightStart = lastDash.range.last + 1
            val right = if (rightStart < trimmed.length) cleanAuthorName(trimmed.substring(rightStart)) else ""
            if (left.isNotEmpty() && right.isNotEmpty() && right.length <= 60 && !isNonAuthorFilenameSuffix(right)) {
                return FilenameMetadata(left, right, true)
            }
        }

        return FilenameMetadata("", "", false)
    }

    private fun parseAuthorFromFilenameRemainder(remainder: String): String {
        if (remainder.isEmpty()) return ""
        val unwrapped = remainder.trim(' ', '\t', '\u3000', '_', '（', '）', '(', ')', '【', '】', '[', ']').trim()
        if (unwrapped.isEmpty()) return ""

        firstMatchGroup(unwrapped, FILENAME_AFTER_BOOK_AUTHOR_LABEL_REGEX)?.let { labeled ->
            val cleaned = cleanAuthorName(labeled)
            if (cleaned.isNotEmpty() && cleaned.length <= 60) return cleaned
        }
        firstMatchGroup(unwrapped, FILENAME_AFTER_BOOK_BY_REGEX)?.let { byAuthor ->
            val cleaned = cleanAuthorName(byAuthor)
            if (cleaned.isNotEmpty() && cleaned.length <= 60 && !isNonAuthorFilenameSuffix(cleaned)) return cleaned
        }
        firstMatchGroup(unwrapped, FILENAME_AFTER_BOOK_DASH_REGEX)?.let { dashed ->
            val cleaned = cleanAuthorName(dashed)
            if (cleaned.isNotEmpty() && cleaned.length <= 60 && !isNonAuthorFilenameSuffix(cleaned)) return cleaned
        }
        return ""
    }

    private fun isNonAuthorFilenameSuffix(text: String): Boolean {
        val lower = text.trim().lowercase(Locale.ROOT)
        if (lower.isEmpty()) return true
        if (lower in FILENAME_NON_AUTHOR_TAGS) return true
        if (FILENAME_NUMERIC_RANGE_REGEX.matches(text)) return true
        if (FILENAME_VOLUME_SUFFIX_REGEX.matches(text)) return true
        return false
    }

    private fun isGenericOrNumericStem(stem: String): Boolean {
        val trimmed = stem.trim()
        if (trimmed.isEmpty()) return true
        val lower = trimmed.lowercase(Locale.ROOT)
        if (trimmed.all { it.isDigit() || it == '_' || it == '-' }) return true
        val genericPrefixes = listOf("temp", "tmp", "book", "novel", "untitled", "download", "doc", "file", "new")
        return genericPrefixes.any { p -> lower == p || lower.startsWith("${p}_") || lower.startsWith("$p-") || lower.startsWith("$p ") }
    }

    private fun stripBookTitleBrackets(raw: String): String {
        var s = raw.trim()
        if (s.startsWith("《") && s.endsWith("》") && s.length >= 2) {
            s = s.substring(1, s.length - 1).trim()
        }
        return s
    }

    private fun cleanAuthorName(raw: String): String =
        raw.trim(' ', '\t', '\u3000', '/', '|', '[', ']', '【', '】', '（', '）', '(', ')').trim()

    private fun isLikelyAdOrGroupTag(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return lower.contains("整理") || lower.contains("下载") || lower.contains("群") ||
            lower.contains("版权") || lower.contains("http") || lower.contains("www.")
    }

    private fun isLikelyAdOrGroupBanner(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return AD_BANNER_KEYWORDS.any { lower.contains(it) }
    }

    private fun isValidTitleAboveAuthor(line: String): Boolean {
        val trimmed = line.trim()
        if (trimmed.isEmpty() || trimmed.length > 40) return false
        if (isLikelyAdOrGroupBanner(trimmed)) return false
        if (trimmed.endsWith("。") || trimmed.endsWith("；") || trimmed.contains('：') || trimmed.contains(':')) return false
        return true
    }

    private fun matchSynopsisStart(line: String): String? {
        val m = SYNOPSIS_START_REGEX.find(line) ?: return null
        return m.groups[1]?.value?.trim() ?: ""
    }

    private fun isHeaderStoppingChapterLine(trimmed: String, rawLine: String): Boolean =
        matchesTierAHeading(trimmed, rawLine) || parseTierBCandidate(trimmed, rawLine) != null

    private fun firstMatchGroup(text: String, regex: Regex): String? {
        val m = regex.find(text) ?: return null
        return m.groups[1]?.value?.trim()
    }

    // MARK: - Smart Multi-Tier Chapter Splitting & 20,000-Char Line-Safe Fallback

    private data class RawSection(val title: String, val body: String)

    private data class TierBCandidate(
        val lineIndex: Int,
        val charOffset: Int,
        val title: String,
        val volumePrefix: String,
        val chapterPart: String
    )

    private data class TierCCandidate(
        val lineIndex: Int,
        val charOffset: Int,
        val title: String,
        val number: Int
    )

    private val TIER_A_STANDARD_HEADING_REGEX = Regex(
        """^(?:(?:(?:第[一二三四五六七八九十零〇百千万两0-9]+[卷部篇册辑]|卷[一二三四五六七八九十零〇百千万两0-9]+|【[^】]{1,20}】|☆[、.\s]*|[^\s，。？！；、“”‘’"'：:]{1,16}[ \t\u3000]+)\s*)?第[一二三四五六七八九十零〇百千万两0-9]+[章回节卷部篇集幕话](?:$|[\s：:.\-—、（）()【】\[「『《].*)|卷[一二三四五六七八九十零〇百千万两0-9]+(?:$|[\s：:.\-—、（）()【】\[].*)|(?:序章|序言|序幕|序|楔子|引子|前言|尾声|终章|后记|番外(?:篇)?[0-9一二三四五六七八九十]*)(?:$|[\s：:.\-—、0-9一二三四五六七八九十].*)|(?i:chapter|chap\.?|vol\.?|volume|part|book|episode|stage|act)(?:\s*\d+|(?:\s+|(?<=\.))(?-i:[IVXLCDM]+)|\s+(?i:one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve))(?:$|[\s:：.\-—].*)|(?i:prologue|epilogue)(?:$|[\s:：.\-—].*))$"""
    )

    private val TIER_A_UNSPACED_ZHANG_HUI_REGEX = Regex(
        """^(?:(?:【[^】]{1,20}】|☆[、.\s]*)\s*)?第[一二三四五六七八九十零〇百千万两0-9]+[章回][^\s，。？！；：:.\-—、].*$"""
    )

    private val TIER_B_VOLUME_COLON_REGEX = Regex("""^([^\s：:][^：:]{0,42}?)\s+[：:]\s+(\S.{0,75})$""")

    private val TIER_B_RIGHT_MARKER_REGEX = Regex(
        """^(?:\d|第[一二三四五六七八九十零〇百千万两0-9]+[章回节卷部篇集幕话]|[一二三四五六七八九十零〇百千万两]+[\.、．\s：:]|(?:序[章言幕]?|楔子|引子|前言|尾声|终章|后记|番外)|(?i:chapter|chap\.?|part|vol\.?|volume|ep\.?|episode|prologue|epilogue)\b)"""
    )

    private val TIER_C_ARABIC_NUMBERED_REGEX = Regex("""^(\d{1,4})(?:[\.、．](?!\d)|[ \t\u3000]+)\s*(\S.*)$""")
    private val TIER_C_CHINESE_NUMBERED_REGEX = Regex("""^([一二三四五六七八九十零〇百千万两]{1,7})[\.、．：:]\s*(\S.*)$""")

    private val TIER_B_REJECTED_LEFT_PREFIXES = listOf(
        "作者", "简介", "簡介", "书名", "書名", "本书由", "本群", "http", "https", "www."
    )

    private val DIALOGUE_OPENING_CHARS: Set<Char> = "“\"「『‘'".toSet()

    private fun splitIntoSections(text: String, rule: ChapterSplitRule?, fallbackTitle: String): List<RawSection> {
        val lines = text.split('\n')
        var headingIndices: List<Pair<Int, String>> = emptyList()

        if (rule != null && rule.id != ChapterSplitRule.DEFAULT_RULE_ID) {
            val preserveLeading = rule.id == ChapterSplitRule.VOLUME_COLON_RULE_ID || rule.pattern.startsWith("^[^")
            runCatching { rule.compileRegex() }.getOrNull()?.let { regex ->
                headingIndices = findHeadingLines(lines, regex, preserveLeadingWhitespace = preserveLeading)
            }
        } else {
            val tierA = findTierAHeadings(lines)
            if (tierA.isNotEmpty() && !(text.length >= 30_000 && tierA.size < 3)) {
                headingIndices = tierA
            } else {
                val tierB = findTierBHeadings(lines, text.length)
                headingIndices = when {
                    tierB.isNotEmpty() && (tierA.isEmpty() || tierB.size > tierA.size) -> tierB
                    tierA.isNotEmpty() -> tierA
                    else -> findTierCHeadings(lines)
                }
            }
        }

        if (headingIndices.isNotEmpty()) {
            val sections = mutableListOf<RawSection>()
            val firstHeadingLine = headingIndices[0].first
            if (firstHeadingLine > 0) {
                val prefaceText = lines.subList(0, firstHeadingLine).joinToString("\n").trim()
                if (prefaceText.isNotEmpty()) {
                    sections.add(RawSection(fallbackTitle, prefaceText))
                }
            }
            for (i in headingIndices.indices) {
                val startLine = headingIndices[i].first
                val endLine = if (i + 1 < headingIndices.size) headingIndices[i + 1].first else lines.size
                val body = if (startLine + 1 < endLine) {
                    lines.subList(startLine + 1, endLine).joinToString("\n").trim()
                } else {
                    ""
                }
                sections.add(RawSection(headingIndices[i].second, body))
            }
            return sections
        }

        // Tier D Fallback: line-safe 20,000-char chunking
        if (text.length <= FALLBACK_CHUNK_TARGET_CHARS) {
            return listOf(RawSection(fallbackTitle, text))
        }
        return splitLineSafeChunks(lines, FALLBACK_CHUNK_TARGET_CHARS, fallbackTitle)
    }

    private fun isIndentedLine(rawLine: String): Boolean =
        rawLine.startsWith('\u3000') || rawLine.startsWith('\t') || rawLine.startsWith("  ")

    private fun isLikelyProseSentence(trimmed: String, rawLine: String): Boolean {
        if (trimmed.length > 70) return true
        if (trimmed.isNotEmpty() && trimmed[0] in DIALOGUE_OPENING_CHARS) return true

        val endsWithChinesePeriod = trimmed.endsWith("。") || trimmed.endsWith("。”") || trimmed.endsWith("。」")
        if (endsWithChinesePeriod && (trimmed.length > 35 || isIndentedLine(rawLine))) return true

        val periodIdx = trimmed.indexOf('。')
        if (periodIdx >= 0 && periodIdx + 1 < trimmed.length) {
            val afterPeriod = trimmed.substring(periodIdx + 1)
            if (afterPeriod.any { it !in DIALOGUE_OPENING_CHARS && it != '”' && it != '」' && it != '）' && it != ')' }) {
                return true
            }
        }
        return false
    }

    private fun matchesTierAHeading(trimmed: String, rawLine: String): Boolean {
        if (trimmed.isEmpty() || trimmed.length > 70) return false
        if (isLikelyProseSentence(trimmed, rawLine)) return false
        if (TIER_A_STANDARD_HEADING_REGEX.containsMatchIn(trimmed)) return true
        if (!isIndentedLine(rawLine) &&
            trimmed.length <= 30 &&
            !trimmed.contains('。') &&
            !trimmed.contains('，') &&
            !trimmed.contains('；') &&
            TIER_A_UNSPACED_ZHANG_HUI_REGEX.containsMatchIn(trimmed)
        ) {
            return true
        }
        return false
    }

    private fun findTierAHeadings(lines: List<String>): List<Pair<Int, String>> {
        val matches = mutableListOf<Pair<Int, String>>()
        for ((idx, line) in lines.withIndex()) {
            val trimmed = trimParagraphLine(line)
            if (trimmed.isEmpty() || trimmed.length > 70) continue
            if (matchesTierAHeading(trimmed, line)) {
                matches.add(idx to trimmed)
            }
        }
        return matches
    }

    private fun parseTierBCandidate(trimmed: String, rawLine: String): Pair<String, String>? {
        if (isIndentedLine(rawLine)) return null
        if (trimmed.isEmpty() || trimmed.length > 90) return null
        val m = TIER_B_VOLUME_COLON_REGEX.find(trimmed) ?: return null
        val left = m.groupValues[1].trim()
        val right = m.groupValues[2].trim()
        if (left.isEmpty() || right.isEmpty()) return null
        if (left.contains('。')) return null
        val first = left[0]
        if (first == '“' || first == '"' || first == '「' || first == '（' || first == '(') return null
        val leftLower = left.lowercase(Locale.ROOT)
        if (TIER_B_REJECTED_LEFT_PREFIXES.any { leftLower.startsWith(it) }) return null
        return left to right
    }

    private fun findTierBHeadings(lines: List<String>, totalTextLength: Int): List<Pair<Int, String>> {
        val candidates = mutableListOf<TierBCandidate>()
        var charOffset = 0

        for ((idx, line) in lines.withIndex()) {
            val currentOffset = charOffset
            charOffset += line.length + 1
            val trimmed = trimParagraphLine(line)
            val parsed = parseTierBCandidate(trimmed, line) ?: continue
            candidates.add(TierBCandidate(idx, currentOffset, trimmed, parsed.first, parsed.second))
        }

        if (candidates.size < 3) return emptyList()

        val volumeCounts = HashMap<String, Int>()
        var rightMarkerCount = 0
        for (cand in candidates) {
            volumeCounts[cand.volumePrefix] = (volumeCounts[cand.volumePrefix] ?: 0) + 1
            if (TIER_B_RIGHT_MARKER_REGEX.containsMatchIn(cand.chapterPart)) {
                rightMarkerCount++
            }
        }

        val hasRepeatingVolume = volumeCounts.values.any { it >= 2 }
        val rightMarkerRatio = rightMarkerCount.toDouble() / candidates.size
        if (!hasRepeatingVolume && rightMarkerRatio < 0.5) return emptyList()

        val totalSpan = candidates.last().charOffset - candidates.first().charOffset
        val avgDistance = totalSpan.toDouble() / (candidates.size - 1)

        if (avgDistance < 150.0) {
            if (totalTextLength >= 1_500 || avgDistance < 40.0) return emptyList()
            for (i in 0 until candidates.lastIndex) {
                val start = candidates[i].lineIndex + 1
                val end = candidates[i + 1].lineIndex
                val hasBody = start < end && (start until end).any { trimParagraphLine(lines[it]).isNotEmpty() }
                if (!hasBody) return emptyList()
            }
            if (rightMarkerRatio < 0.5 && candidates.any { it.chapterPart.endsWith("。") }) return emptyList()
        }

        return candidates.map { it.lineIndex to it.title }
    }

    private fun findTierCHeadings(lines: List<String>): List<Pair<Int, String>> {
        val candidates = mutableListOf<TierCCandidate>()
        var charOffset = 0

        for ((idx, line) in lines.withIndex()) {
            val currentOffset = charOffset
            charOffset += line.length + 1
            if (isIndentedLine(line)) continue
            val trimmed = trimParagraphLine(line)
            if (trimmed.isEmpty() || trimmed.length > 50) continue
            if (isDecorativeDividerLine(trimmed) || isLikelyAdOrGroupBanner(trimmed)) continue
            if (trimmed.length > 25 && (trimmed.endsWith("。") || trimmed.endsWith("。”") || trimmed.endsWith("。」"))) continue
            val periodIdx = trimmed.indexOf('。')
            if (periodIdx >= 0 && periodIdx + 1 < trimmed.length) continue

            val arabicMatch = TIER_C_ARABIC_NUMBERED_REGEX.find(trimmed)
            if (arabicMatch != null) {
                val num = arabicMatch.groupValues[1].toIntOrNull()
                val rest = arabicMatch.groupValues[2]
                if (num != null && rest.any { Character.isLetter(it) }) {
                    candidates.add(TierCCandidate(idx, currentOffset, trimmed, num))
                    continue
                }
            }

            val chineseMatch = TIER_C_CHINESE_NUMBERED_REGEX.find(trimmed)
            if (chineseMatch != null) {
                val num = parseChineseNumeral(chineseMatch.groupValues[1])
                val rest = chineseMatch.groupValues[2]
                if (num != null && rest.any { Character.isLetter(it) }) {
                    candidates.add(TierCCandidate(idx, currentOffset, trimmed, num))
                }
            }
        }

        if (candidates.size < 3) return emptyList()

        val gaps = IntArray(candidates.size - 1) { i -> candidates[i + 1].charOffset - candidates[i].charOffset }
        gaps.sort()
        val medianGap = gaps[gaps.size / 2]
        if (medianGap < 300) return emptyList()

        val totalTransitions = candidates.size - 1
        var increasingCount = 0
        var hasUnitStep = false
        for (i in 0 until totalTransitions) {
            val diff = candidates[i + 1].number - candidates[i].number
            if (diff > 0) {
                increasingCount++
                if (diff == 1) hasUnitStep = true
            }
        }
        val requiredIncreasing = ceil(totalTransitions * 0.7).toInt()
        if (increasingCount < requiredIncreasing) return emptyList()
        if ((candidates.firstOrNull()?.number ?: 999) > 10 && !hasUnitStep) return emptyList()

        return candidates.map { it.lineIndex to it.title }
    }

    private fun parseChineseNumeral(text: String): Int? {
        val digits = mapOf(
            '零' to 0, '〇' to 0, '一' to 1, '二' to 2, '两' to 2, '三' to 3, '四' to 4,
            '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9
        )
        val units = mapOf('十' to 10, '百' to 100, '千' to 1000, '万' to 10_000)

        var total = 0
        var section = 0
        var current = 0
        var seenDigitOrUnit = false

        for (ch in text) {
            val d = digits[ch]
            val u = units[ch]
            when {
                d != null -> {
                    current = d
                    seenDigitOrUnit = true
                }
                u != null -> {
                    seenDigitOrUnit = true
                    if (u == 10_000) {
                        section = (section + if (current == 0 && section == 0) 1 else current) * u
                        total += section
                        section = 0
                        current = 0
                    } else {
                        val factor = if (current == 0 && u == 10 && section == 0 && total == 0) 1 else current
                        section += factor * u
                        current = 0
                    }
                }
                else -> return null
            }
        }
        if (!seenDigitOrUnit) return null
        val result = total + section + current
        return if (result > 0) result else null
    }

    private fun isParagraphTrimChar(c: Char): Boolean =
        c == ' ' || c == '\t' || c == '\r' || c == '\n' ||
            c == '\u3000' || c == '\u2002' || c == '\u2003' || c == '\u00A0' || c == '\uFEFF' ||
            c.isWhitespace()

    private fun trimParagraphLine(line: String): String = line.trim(::isParagraphTrimChar)

    private fun findHeadingLines(
        lines: List<String>,
        regex: Regex,
        preserveLeadingWhitespace: Boolean = false
    ): List<Pair<Int, String>> {
        val matches = mutableListOf<Pair<Int, String>>()
        for ((idx, line) in lines.withIndex()) {
            val trimmed = trimParagraphLine(line)
            if (trimmed.isEmpty() || trimmed.length > 120) continue
            val target = if (preserveLeadingWhitespace) {
                var stripped = if (line.startsWith('\uFEFF')) line.substring(1) else line
                stripped = stripped.trimEnd(::isParagraphTrimChar)
                stripped
            } else {
                trimmed
            }
            if (regex.containsMatchIn(target)) {
                matches.add(idx to trimmed)
            }
        }
        return matches
    }

    private fun splitLineSafeChunks(lines: List<String>, targetChars: Int, baseTitle: String): List<RawSection> {
        val chunks = mutableListOf<RawSection>()
        val buffer = mutableListOf<String>()
        var currentCount = 0

        for (line in lines) {
            val lineLen = line.length + 1
            if (currentCount > 0 && currentCount + lineLen > targetChars) {
                val partNum = chunks.size + 1
                chunks.add(RawSection("$baseTitle ($partNum)", buffer.joinToString("\n")))
                buffer.clear()
                currentCount = 0
            }
            buffer.add(line)
            currentCount += lineLen
        }

        if (buffer.isNotEmpty()) {
            val partNum = chunks.size + 1
            val title = if (chunks.isEmpty()) baseTitle else "$baseTitle ($partNum)"
            chunks.add(RawSection(title, buffer.joinToString("\n")))
        }
        return chunks
    }

    private fun readFilePrefix(file: File, maxBytes: Int): ByteArray {
        RandomAccessFile(file, "r").use { raf ->
            val len = min(raf.length(), maxBytes.toLong()).toInt()
            val buf = ByteArray(len)
            raf.readFully(buf)
            return if (len >= maxBytes) trimToSafeLineBoundary(buf) else buf
        }
    }

    private fun trimToSafeLineBoundary(prefix: ByteArray): ByteArray {
        if (prefix.size <= 64) return prefix
        val searchStart = max(0, prefix.size - 2048)
        for (idx in prefix.lastIndex downTo searchStart) {
            if (prefix[idx] == 0x0A.toByte()) {
                return prefix.copyOfRange(0, idx + 1)
            }
        }
        return prefix
    }
}
