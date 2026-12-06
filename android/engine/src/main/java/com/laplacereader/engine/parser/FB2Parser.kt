package com.laplacereader.engine.parser

import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookMetadata
import com.laplacereader.engine.model.BlockTextAlignment
import com.laplacereader.engine.model.BlockVisualStyle
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.BookEngineError
import com.laplacereader.engine.model.BookTOCItem
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.model.TextRun
import com.laplacereader.engine.zip.ZipArchiveHelper
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale
import javax.xml.parsers.SAXParserFactory

/**
 * Pure-Kotlin FictionBook 2 (`.fb2`, `.fb2.zip`, `.fbz`) parser.
 * Uses [XmlPullParser] (`XmlPullParserFactory.newInstance()`) with automatic JDK SAX fallback when
 * running against stubbed Android jars in pure-JVM unit tests.
 * Handles legacy XML encodings (`windows-1251`, `koi8-r`, `gb18030`, `utf-16`, `utf-8`),
 * `<description>` metadata, base64 `<binary>` cover & inline images, nested `<section>` TOC & chapters,
 * `<title>`, `<subtitle>`, `<epigraph>`, `<poem>/<stanza>/<v>`, `<cite>`, `<text-author>`,
 * `<table>`, and `<body name="notes">` footnotes.
 */
object FB2Parser {

    private val ENCODING_DECL_REGEX = Regex("""encoding\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE)
    private val REWRITE_ENCODING_REGEX = Regex("""(<\?xml[^>]*encoding\s*=\s*['"])[^'"]+(['"])""", RegexOption.IGNORE_CASE)
    private val DOCTYPE_REGEX = Regex("""<!DOCTYPE[^>]*>""", RegexOption.IGNORE_CASE)
    private val WHITESPACE_COLLAPSE_REGEX = Regex("""\s+""")
    private val INLINE_BREAK_REGEX = Regex("""[\r\n\t]+""")

    private val COMMON_HTML_ENTITIES: Map<String, Int> = mapOf(
        "nbsp" to 0x00A0,
        "iexcl" to 0x00A1,
        "cent" to 0x00A2,
        "pound" to 0x00A3,
        "curren" to 0x00A4,
        "yen" to 0x00A5,
        "brvbar" to 0x00A6,
        "sect" to 0x00A7,
        "uml" to 0x00A8,
        "copy" to 0x00A9,
        "ordf" to 0x00AA,
        "laquo" to 0x00AB,
        "not" to 0x00AC,
        "shy" to 0x00AD,
        "reg" to 0x00AE,
        "macr" to 0x00AF,
        "deg" to 0x00B0,
        "plusmn" to 0x00B1,
        "sup2" to 0x00B2,
        "sup3" to 0x00B3,
        "acute" to 0x00B4,
        "micro" to 0x00B5,
        "para" to 0x00B6,
        "middot" to 0x00B7,
        "cedil" to 0x00B8,
        "sup1" to 0x00B9,
        "ordm" to 0x00BA,
        "raquo" to 0x00BB,
        "frac14" to 0x00BC,
        "frac12" to 0x00BD,
        "frac34" to 0x00BE,
        "iquest" to 0x00BF,
        "times" to 0x00D7,
        "divide" to 0x00F7,
        "ndash" to 0x2013,
        "mdash" to 0x2014,
        "lsquo" to 0x2018,
        "rsquo" to 0x2019,
        "sbquo" to 0x201A,
        "ldquo" to 0x201C,
        "rdquo" to 0x201D,
        "bdquo" to 0x201E,
        "dagger" to 0x2020,
        "Dagger" to 0x2021,
        "bull" to 0x2022,
        "hellip" to 0x2026,
        "permil" to 0x2030,
        "prime" to 0x2032,
        "Prime" to 0x2033,
        "lsaquo" to 0x2039,
        "rsaquo" to 0x203A,
        "euro" to 0x20AC,
        "trade" to 0x2122,
        "larr" to 0x2190,
        "uarr" to 0x2191,
        "rarr" to 0x2192,
        "darr" to 0x2193,
        "harr" to 0x2194,
        "minus" to 0x2212,
        "ne" to 0x2260,
        "le" to 0x2264,
        "ge" to 0x2265
    )

    // MARK: - Public Entry Points

    fun extractMetadata(file: File): BookMetadata {
        return open(file).metadata
    }

    fun open(file: File): ParsedBook {
        if (!file.exists()) {
            throw BookEngineError.FileNotFound(file.absolutePath)
        }
        val rawXmlBytes = loadFB2XmlBytes(file)
        val utf8XmlBytes = normalizeFB2XmlBytesToUtf8(rawXmlBytes)

        val state = parseFB2Xml(utf8XmlBytes)

        val fallbackTitle = stripFb2Extensions(file.name)
        val title = state.bookTitle.trim()
        val author = state.authors.filter { it.isNotEmpty() }.joinToString(", ")
        val description = state.annotationLines.joinToString("\n").trim()

        // Resolve cover image from <coverpage><image l:href="#id"/>
        var coverBytes: ByteArray? = null
        val coverHref = state.coverImageHref
        if (!coverHref.isNullOrEmpty()) {
            val key = cleanBinaryKey(coverHref)
            coverBytes = state.binaries[key] ?: state.binaries[coverHref]
        }
        if (coverBytes == null) {
            coverBytes = state.binaries.values.firstOrNull { it.isNotEmpty() }
        }

        val metadata = BookMetadata(
            title = title.ifEmpty { fallbackTitle },
            author = author,
            description = description,
            language = state.language,
            format = BookFormat.FB2,
            coverImageBytes = coverBytes
        )

        val chapters = mutableListOf<BookChapter>()
        val toc = mutableListOf<BookTOCItem>()

        fun convertSection(sec: FB2StateMachine.ParsedSection, level: Int): BookTOCItem {
            val resolvedBlocks = mutableListOf<ContentBlock>()
            val resolvedStyles = LinkedHashMap<Int, BlockVisualStyle>()
            val resolvedAnchors = LinkedHashMap<String, Int>()

            for (item in sec.blocks) {
                when (item) {
                    is FB2StateMachine.SectionItem.ImagePlaceholder -> {
                        val key = cleanBinaryKey(item.href)
                        val data = state.binaries[key] ?: state.binaries[item.href]
                        if (data != null && data.isNotEmpty()) {
                            val idx = resolvedBlocks.size
                            resolvedBlocks.add(ContentBlock.Image(data = data, alt = key, caption = null))
                            if (!item.anchorId.isNullOrEmpty()) {
                                resolvedAnchors[item.anchorId] = idx
                            }
                        }
                    }
                    is FB2StateMachine.SectionItem.Content -> {
                        val idx = resolvedBlocks.size
                        resolvedBlocks.add(item.block)
                        if (item.visualStyle != null && !item.visualStyle.isEmpty) {
                            resolvedStyles[idx] = item.visualStyle
                        }
                        if (!item.anchorId.isNullOrEmpty()) {
                            resolvedAnchors[item.anchorId] = idx
                        }
                    }
                }
            }

            val chapterIndex: Int
            if (resolvedBlocks.isNotEmpty() || sec.children.isEmpty()) {
                chapterIndex = chapters.size
                val sectionTitle = sec.title.ifEmpty { "第 ${chapterIndex + 1} 节" }
                val finalBlocks = resolvedBlocks.toMutableList()
                var finalStyles: Map<Int, BlockVisualStyle> = resolvedStyles
                var finalAnchors: MutableMap<String, Int> = resolvedAnchors

                if (sec.title.isNotEmpty()) {
                    val alreadyStartsWithHeading = finalBlocks.firstOrNull() is ContentBlock.Heading
                    if (!alreadyStartsWithHeading) {
                        finalBlocks.add(0, ContentBlock.Heading(level = minOf(level + 1, 6), text = sectionTitle))
                        val shiftedStyles = LinkedHashMap<Int, BlockVisualStyle>(finalStyles.size)
                        for ((k, v) in finalStyles) shiftedStyles[k + 1] = v
                        finalStyles = shiftedStyles
                        val shiftedAnchors = LinkedHashMap<String, Int>(finalAnchors.size)
                        for ((k, v) in finalAnchors) shiftedAnchors[k] = v + 1
                        finalAnchors = shiftedAnchors
                    }
                }
                if (sec.id.isNotEmpty() && !finalAnchors.containsKey(sec.id)) {
                    finalAnchors[sec.id] = 0
                }

                chapters.add(
                    BookChapter.create(
                        id = sec.id.ifEmpty { "fb2-sec-$chapterIndex" },
                        index = chapterIndex,
                        title = sectionTitle,
                        href = "fb2:section:$chapterIndex",
                        blocks = finalBlocks,
                        footnotes = state.notesMap,
                        blockStyles = finalStyles,
                        anchorBlockIndices = finalAnchors
                    )
                )
            } else {
                chapterIndex = chapters.size
            }

            val childTocs = sec.children.map { convertSection(it, level + 1) }
            val safeChapterIdx = if (chapters.isEmpty()) 0 else minOf(chapterIndex, chapters.lastIndex)
            val tocTitle = sec.title.ifEmpty {
                chapters.getOrNull(safeChapterIdx)?.title ?: "章节"
            }

            return BookTOCItem(
                id = "fb2-toc-$chapterIndex-$level",
                title = tocTitle,
                href = "fb2:section:$safeChapterIdx",
                chapterIndex = safeChapterIdx,
                level = level,
                children = childTocs
            )
        }

        for (rootSec in state.rootSections) {
            toc.add(convertSection(rootSec, level = 0))
        }

        // Fallback if <body> had content directly outside <section>
        if (chapters.isEmpty() && state.orphanBlocks.isNotEmpty()) {
            val blocks = mutableListOf<ContentBlock>()
            val styles = LinkedHashMap<Int, BlockVisualStyle>()
            val anchors = LinkedHashMap<String, Int>()
            for (item in state.orphanBlocks) {
                when (item) {
                    is FB2StateMachine.SectionItem.Content -> {
                        val idx = blocks.size
                        blocks.add(item.block)
                        if (item.visualStyle != null && !item.visualStyle.isEmpty) {
                            styles[idx] = item.visualStyle
                        }
                        if (!item.anchorId.isNullOrEmpty()) {
                            anchors[item.anchorId] = idx
                        }
                    }
                    is FB2StateMachine.SectionItem.ImagePlaceholder -> {
                        val key = cleanBinaryKey(item.href)
                        val imgData = state.binaries[key] ?: state.binaries[item.href]
                        if (imgData != null && imgData.isNotEmpty()) {
                            val idx = blocks.size
                            blocks.add(ContentBlock.Image(data = imgData, alt = key, caption = null))
                            if (!item.anchorId.isNullOrEmpty()) {
                                anchors[item.anchorId] = idx
                            }
                        }
                    }
                }
            }
            val ch = BookChapter.create(
                index = 0,
                title = metadata.title,
                href = "fb2:section:0",
                blocks = blocks,
                footnotes = state.notesMap,
                blockStyles = styles,
                anchorBlockIndices = anchors
            )
            chapters.add(ch)
            toc.add(
                BookTOCItem(
                    id = "fb2-toc-0",
                    title = metadata.title,
                    href = ch.href,
                    chapterIndex = 0,
                    level = 0
                )
            )
        }

        return ParsedBook(
            sourceFile = file,
            metadata = metadata,
            toc = toc,
            chapters = chapters,
            resources = state.binaries
        )
    }

    // MARK: - XML Input Loading & Transcoding

    private fun loadFB2XmlBytes(file: File): ByteArray {
        val lowerName = file.name.lowercase(Locale.ROOT)
        val isZipMagic = runCatching {
            if (file.length() < 4L) {
                false
            } else {
                val magic = ByteArray(4)
                RandomAccessFile(file, "r").use { it.readFully(magic) }
                (magic[0].toInt() and 0xFF) == 0x50 &&
                    (magic[1].toInt() and 0xFF) == 0x4B &&
                    (magic[2].toInt() and 0xFF) == 0x03 &&
                    (magic[3].toInt() and 0xFF) == 0x04
            }
        }.getOrDefault(false)

        if (isZipMagic || lowerName.endsWith(".zip") || lowerName.endsWith(".fbz")) {
            return ZipArchiveHelper.open(file).use { archive ->
                val fb2Entry = archive.entries.firstOrNull {
                    !it.isDirectory && it.normalizedPath.lowercase(Locale.ROOT).endsWith(".fb2")
                } ?: archive.entries.firstOrNull { !it.isDirectory }
                    ?: throw BookEngineError.CorruptBook("压缩包内未找到 .fb2 文件")
                archive.readEntryOrThrow(fb2Entry.path)
            }
        }

        return try {
            file.readBytes()
        } catch (t: Throwable) {
            throw BookEngineError.CorruptBook("无法读取 FB2 文件：${file.name}", t)
        }
    }

    /**
     * Transcodes non-UTF-8 FB2 XML payloads (e.g. `windows-1251`, `koi8-r`, `gb18030`, `gbk`,
     * `iso-8859-1`, `utf-16`) cleanly into UTF-8 and rewrites the XML encoding declaration.
     */
    internal fun normalizeFB2XmlBytesToUtf8(raw: ByteArray): ByteArray {
        if (raw.isEmpty()) return raw

        // 1. UTF-8 BOM
        if (raw.size >= 3 &&
            (raw[0].toInt() and 0xFF) == 0xEF &&
            (raw[1].toInt() and 0xFF) == 0xBB &&
            (raw[2].toInt() and 0xFF) == 0xBF
        ) {
            return raw.copyOfRange(3, raw.size)
        }

        // 2. UTF-16LE / UTF-16BE BOM
        if (raw.size >= 2) {
            val b0 = raw[0].toInt() and 0xFF
            val b1 = raw[1].toInt() and 0xFF
            if ((b0 == 0xFF && b1 == 0xFE) || (b0 == 0xFE && b1 == 0xFF)) {
                val cs = if (b0 == 0xFF) StandardCharsets.UTF_16LE else StandardCharsets.UTF_16BE
                val decoded = String(raw, 2, raw.size - 2, cs)
                return rewriteXmlEncodingToUtf8(decoded).toByteArray(StandardCharsets.UTF_8)
            }
        }

        // 3. Inspect ASCII XML prolog for declared encoding="..."
        val prologLen = minOf(raw.size, 512)
        val prolog = String(raw, 0, prologLen, StandardCharsets.ISO_8859_1)
        val match = ENCODING_DECL_REGEX.find(prolog)
        if (match != null) {
            val declared = match.groupValues[1].trim()
            val lower = declared.lowercase(Locale.ROOT)
            if (lower != "utf-8" && lower != "utf8") {
                val charset = resolveCharset(declared)
                if (charset != null) {
                    val decoded = String(raw, charset)
                    return rewriteXmlEncodingToUtf8(decoded).toByteArray(StandardCharsets.UTF_8)
                }
            }
        }

        // 4. Already valid UTF-8
        if (isValidUtf8(raw)) {
            return raw
        }

        // 5. Fallback charsets for undeclared legacy Russian / Chinese / Western FB2 files
        val fallbackNames = listOf("windows-1251", "GB18030", "KOI8-R", "windows-1252")
        for (name in fallbackNames) {
            val cs = resolveCharset(name) ?: continue
            val strictDecoded = decodeStrictly(raw, cs)
            if (strictDecoded != null) {
                return rewriteXmlEncodingToUtf8(strictDecoded).toByteArray(StandardCharsets.UTF_8)
            }
        }

        // Lossy fallback to windows-1251 (most common legacy FB2 encoding) or UTF-8
        val win1251 = resolveCharset("windows-1251")
        if (win1251 != null) {
            val decoded = String(raw, win1251)
            return rewriteXmlEncodingToUtf8(decoded).toByteArray(StandardCharsets.UTF_8)
        }
        return raw
    }

    private fun resolveCharset(rawName: String): Charset? {
        val normalized = rawName.trim().lowercase(Locale.ROOT)
        val canonical = when (normalized) {
            "utf-8", "utf8" -> "UTF-8"
            "utf-16", "utf16" -> "UTF-16"
            "utf-16le" -> "UTF-16LE"
            "utf-16be" -> "UTF-16BE"
            "windows-1251", "cp1251", "win-1251" -> "windows-1251"
            "windows-1252", "cp1252", "win-1252" -> "windows-1252"
            "koi8-r", "koi8r" -> "KOI8-R"
            "koi8-u", "koi8u" -> "KOI8-U"
            "gb18030", "gbk", "gb2312", "gb_2312-80", "cp936", "x-gbk" -> "GB18030"
            "big5", "big5-hkscs", "cp950" -> "Big5"
            "shift_jis", "shift-jis", "sjis", "cp932", "ms932" -> "Shift_JIS"
            "euc-kr", "cp949", "ks_c_5601-1987" -> "EUC-KR"
            "iso-8859-1", "latin1", "latin-1" -> "ISO-8859-1"
            "iso-8859-2", "latin2", "latin-2" -> "ISO-8859-2"
            "iso-8859-5" -> "ISO-8859-5"
            else -> rawName.trim()
        }
        return runCatching { Charset.forName(canonical) }.getOrNull()
    }

    private fun isValidUtf8(bytes: ByteArray): Boolean = decodeStrictly(bytes, StandardCharsets.UTF_8) != null

    private fun decodeStrictly(bytes: ByteArray, charset: Charset): String? {
        return try {
            val decoder = charset.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            decoder.decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: Throwable) {
            null
        }
    }

    private fun rewriteXmlEncodingToUtf8(xml: String): String {
        return REWRITE_ENCODING_REGEX.replace(xml, "$1UTF-8$2")
    }

    // MARK: - XML Parsing (XmlPullParser primary + JDK SAX fallback + Entity Repair Retry)

    private fun parseFB2Xml(utf8Bytes: ByteArray): FB2StateMachine {
        val firstAttempt = runXmlParse(utf8Bytes)
        if (firstAttempt.isSuccess) {
            return firstAttempt.getOrThrow()
        }

        // Retry once after escaping bare `&` and HTML named entities common in legacy FB2 files
        val rawStr = String(utf8Bytes, StandardCharsets.UTF_8)
        val repairedBytes = sanitizeXmlForParser(rawStr).toByteArray(StandardCharsets.UTF_8)
        val retryAttempt = runXmlParse(repairedBytes)
        if (retryAttempt.isSuccess) {
            return retryAttempt.getOrThrow()
        }

        val err = firstAttempt.exceptionOrNull() ?: retryAttempt.exceptionOrNull()
        throw BookEngineError.CorruptBook("解析 FB2 XML 失败：${err?.message ?: "语法错误"}", err)
    }

    private fun runXmlParse(xmlBytes: ByteArray): Result<FB2StateMachine> {
        // 1. Primary driver: org.xmlpull.v1.XmlPullParser (native on Android & Robolectric)
        val pullResult = tryParseWithXmlPullParser(xmlBytes)
        if (pullResult != null) {
            return pullResult
        }

        // 2. Fallback driver: standard JDK SAXParserFactory (when android.jar stubs XmlPullParser in JVM tests)
        return parseWithSax(xmlBytes)
    }

    /**
     * Returns `null` ONLY if `XmlPullParser` itself is unavailable/stubbed in the current JVM environment.
     * Returns `Result.success` or `Result.failure` when `XmlPullParser` is operational.
     */
    private fun tryParseWithXmlPullParser(xmlBytes: ByteArray): Result<FB2StateMachine>? {
        val parser: XmlPullParser = try {
            val factory = XmlPullParserFactory.newInstance() ?: return null
            factory.isNamespaceAware = false
            factory.newPullParser() ?: return null
        } catch (_: Throwable) {
            // XmlPullParserFactory provider missing in plain JVM unit test environment
            return null
        }

        val state = FB2StateMachine()
        return try {
            parser.setInput(ByteArrayInputStream(xmlBytes), "UTF-8")
            var event = parser.eventType
            var sawAnyTag = false
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> {
                        sawAnyTag = true
                        val attrCount = parser.attributeCount
                        val attrs = if (attrCount > 0) {
                            LinkedHashMap<String, String>(attrCount).apply {
                                for (i in 0 until attrCount) {
                                    val k = parser.getAttributeName(i)
                                    val v = parser.getAttributeValue(i)
                                    if (k != null && v != null) put(k, v)
                                }
                            }
                        } else {
                            emptyMap()
                        }
                        parser.name?.let { state.onStartElement(it, attrs) }
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        parser.text?.let { state.onText(it) }
                    }
                    XmlPullParser.END_TAG -> {
                        sawAnyTag = true
                        parser.name?.let { state.onEndElement(it) }
                    }
                }
                val nextEvent = parser.next()
                // Guard against stubbed android.jar where next() returns default 0 (START_DOCUMENT) infinitely
                if (nextEvent == XmlPullParser.START_DOCUMENT && !sawAnyTag) {
                    return null
                }
                event = nextEvent
            }
            if (!sawAnyTag) return null
            Result.success(state)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun parseWithSax(xmlBytes: ByteArray): Result<FB2StateMachine> {
        val state = FB2StateMachine()
        return try {
            val spf = SAXParserFactory.newInstance()
            spf.isNamespaceAware = false
            runCatching { spf.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { spf.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { spf.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            val saxParser = spf.newSAXParser()
            saxParser.parse(
                ByteArrayInputStream(xmlBytes),
                object : DefaultHandler() {
                    override fun startElement(
                        uri: String?,
                        localName: String?,
                        qName: String?,
                        attributes: Attributes?
                    ) {
                        val name = qName ?: localName ?: return
                        val attrMap = if (attributes != null && attributes.length > 0) {
                            LinkedHashMap<String, String>(attributes.length).apply {
                                for (i in 0 until attributes.length) {
                                    val k = attributes.getQName(i).ifEmpty { attributes.getLocalName(i) }
                                    val v = attributes.getValue(i)
                                    if (k != null && v != null) put(k, v)
                                }
                            }
                        } else {
                            emptyMap()
                        }
                        state.onStartElement(name, attrMap)
                    }

                    override fun characters(ch: CharArray, start: Int, length: Int) {
                        if (length > 0) {
                            state.onText(String(ch, start, length))
                        }
                    }

                    override fun endElement(uri: String?, localName: String?, qName: String?) {
                        val name = qName ?: localName ?: return
                        state.onEndElement(name)
                    }
                }
            )
            Result.success(state)
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun sanitizeXmlForParser(xml: String): String {
        val s = DOCTYPE_REGEX.replace(xml, "")
        // Strip illegal XML 1.0 control characters and repair bare `&` / HTML named entities
        val sb = StringBuilder(s.length)
        val n = s.length
        var i = 0
        while (i < n) {
            val ch = s[i]
            if (ch == '&') {
                var j = i + 1
                val limit = minOf(n, i + 16)
                while (j < limit) {
                    val c = s[j]
                    if (c == ';' || c == '&' || c == ' ' || c == '<' || c == '\n' || c == '\r') break
                    j++
                }
                if (j < limit && s[j] == ';') {
                    val name = s.substring(i + 1, j)
                    if (name == "amp" || name == "lt" || name == "gt" || name == "quot" || name == "apos") {
                        sb.append('&').append(name).append(';')
                        i = j + 1
                        continue
                    } else if (name.startsWith("#") && isValidNumericEntity(name)) {
                        sb.append('&').append(name).append(';')
                        i = j + 1
                        continue
                    } else {
                        val codePoint = COMMON_HTML_ENTITIES[name]
                            ?: COMMON_HTML_ENTITIES[name.lowercase(Locale.ROOT)]
                        if (codePoint != null) {
                            sb.append("&#").append(codePoint).append(';')
                            i = j + 1
                            continue
                        }
                    }
                }
                sb.append("&amp;")
                i++
                continue
            }
            if (ch == '\t' || ch == '\n' || ch == '\r' || (ch.code >= 0x20 && ch != '\uFFFE' && ch != '\uFFFF')) {
                sb.append(ch)
            }
            i++
        }
        return sb.toString()
    }

    private fun isValidNumericEntity(name: String): Boolean {
        val code = if (name.startsWith("#x", ignoreCase = true)) {
            name.substring(2).toIntOrNull(16)
        } else if (name.startsWith("#")) {
            name.substring(1).toIntOrNull(10)
        } else {
            null
        } ?: return false
        return code == 0x09 || code == 0x0A || code == 0x0D ||
            (code in 0x20..0xD7FF) || (code in 0xE000..0xFFFD) || (code in 0x10000..0x10FFFF)
    }

    private fun cleanBinaryKey(href: String): String =
        if (href.startsWith("#")) href.substring(1) else href

    private fun stripFb2Extensions(fileName: String): String {
        val lower = fileName.lowercase(Locale.ROOT)
        return when {
            lower.endsWith(".fb2.zip") -> fileName.substring(0, fileName.length - ".fb2.zip".length)
            lower.endsWith(".fb2") -> fileName.substring(0, fileName.length - ".fb2".length)
            lower.endsWith(".fbz") -> fileName.substring(0, fileName.length - ".fbz".length)
            lower.endsWith(".zip") -> fileName.substring(0, fileName.length - ".zip".length)
            else -> fileName
        }
    }

    private fun decodeBase64Flexible(raw: String): ByteArray? {
        if (raw.isBlank()) return null
        // Primary: Java 8+ / Android API 26+ MIME Base64 decoder (ignores newlines & whitespace)
        runCatching {
            val decoded = Base64.getMimeDecoder().decode(raw)
            if (decoded.isNotEmpty()) return decoded
        }
        // Fallback: strip any non-base64 chars and normalize padding
        return runCatching {
            val cleaned = buildString(raw.length) {
                for (ch in raw) {
                    if (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '+' || ch == '/' || ch == '=') {
                        append(ch)
                    }
                }
            }
            if (cleaned.isEmpty()) return null
            val rem = cleaned.length % 4
            val padded = when (rem) {
                0 -> cleaned
                2 -> "$cleaned=="
                3 -> "$cleaned="
                else -> cleaned.dropLast(1)
            }
            Base64.getDecoder().decode(padded).takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    // MARK: - FB2 Document State Machine

    private class FB2StateMachine {
        sealed class SectionItem {
            data class Content(
                val block: ContentBlock,
                val visualStyle: BlockVisualStyle? = null,
                val anchorId: String? = null
            ) : SectionItem()

            data class ImagePlaceholder(
                val href: String,
                val anchorId: String? = null
            ) : SectionItem()
        }

        class ParsedSection {
            var id: String = ""
            var title: String = ""
            val blocks = mutableListOf<SectionItem>()
            val children = mutableListOf<ParsedSection>()
        }

        // Metadata
        var bookTitle: String = ""
        val authors = mutableListOf<String>()
        val annotationLines = mutableListOf<String>()
        var language: String? = null
        var coverImageHref: String? = null
        val binaries = LinkedHashMap<String, ByteArray>()

        // Sections & notes
        val rootSections = mutableListOf<ParsedSection>()
        val orphanBlocks = mutableListOf<SectionItem>()
        val notesMap = LinkedHashMap<String, String>()

        // Metadata parsing state
        private var inTitleInfo = false
        private var inAuthor = false
        private var inAnnotation = false
        private var inCoverpage = false
        private var authorFirst = ""
        private var authorMiddle = ""
        private var authorLast = ""
        private var authorNick = ""

        // Binary parsing state
        private var inBinary = false
        private var currentBinaryId = ""
        private val binaryBase64Buffer = StringBuilder()

        // Body & notes state
        private var inMainBody = false
        private var inNotesBody = false
        private var currentNoteId = ""
        private val currentNoteBuffer = StringBuilder()

        // Section & block state
        private val sectionStack = mutableListOf<ParsedSection>()
        private var inTitle = false
        private val titleLines = mutableListOf<String>()
        private var inEpigraph = false
        private var inCite = false
        private var inPoem = false
        private val poemRuns = mutableListOf<TextRun>()
        private var inVerse = false
        private val verseRuns = mutableListOf<TextRun>()
        private var inSubtitle = false
        private var inTextAuthor = false
        private var lastWasEmptyLine = false

        // Table state
        private var inTable = false
        private var tableHeaders = mutableListOf<String>()
        private val tableRows = mutableListOf<List<String>>()
        private var currentRow = mutableListOf<String>()
        private var currentRowIsHeader = false
        private var inTableCell = false
        private val cellBuffer = StringBuilder()

        // Inline text state
        private var inParagraph = false
        private var currentParagraphId: String? = null
        private val currentRuns = mutableListOf<TextRun>()
        private val simpleBuffer = StringBuilder()
        private var boldDepth = 0
        private var italicDepth = 0
        private var strikeDepth = 0
        private var codeDepth = 0
        private var activeLinkHref: String? = null
        private var activeFootnoteRef: String? = null

        private fun attr(attributes: Map<String, String>, name: String): String? {
            attributes[name]?.let { return it }
            return attributes.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value
        }

        private fun hrefAttr(attributes: Map<String, String>): String? {
            for ((k, v) in attributes) {
                val lk = k.lowercase(Locale.ROOT)
                if (lk == "href" || lk.endsWith(":href")) return v
            }
            return null
        }

        fun onStartElement(rawName: String, attributes: Map<String, String>) {
            val tag = rawName.substringAfterLast(':').lowercase(Locale.ROOT)

            if (tag != "empty-line" && inMainBody && !inNotesBody) {
                lastWasEmptyLine = false
            }

            when (tag) {
                "title-info" -> inTitleInfo = true
                "author" -> if (inTitleInfo) {
                    inAuthor = true
                    authorFirst = ""
                    authorMiddle = ""
                    authorLast = ""
                    authorNick = ""
                }
                "annotation" -> if (inTitleInfo) inAnnotation = true
                "coverpage" -> if (inTitleInfo) inCoverpage = true
                "binary" -> {
                    inBinary = true
                    currentBinaryId = attr(attributes, "id") ?: ""
                    binaryBase64Buffer.setLength(0)
                }
                "body" -> {
                    val name = (attr(attributes, "name") ?: "").lowercase(Locale.ROOT)
                    if (name == "notes" || name == "footnotes" || name == "comments") {
                        inNotesBody = true
                    } else if (!inMainBody) {
                        inMainBody = true
                    }
                }
                "section" -> {
                    if (inNotesBody) {
                        currentNoteId = attr(attributes, "id") ?: ""
                        currentNoteBuffer.setLength(0)
                    } else if (inMainBody) {
                        val sec = ParsedSection()
                        sec.id = attr(attributes, "id") ?: ""
                        val parent = sectionStack.lastOrNull()
                        if (parent != null) {
                            parent.children.add(sec)
                        } else {
                            rootSections.add(sec)
                        }
                        sectionStack.add(sec)
                    }
                }
                "title" -> {
                    if (inMainBody) {
                        inTitle = true
                        titleLines.clear()
                        simpleBuffer.setLength(0)
                    }
                }
                "subtitle" -> {
                    if (inMainBody && !inNotesBody) {
                        inSubtitle = true
                        simpleBuffer.setLength(0)
                    }
                }
                "epigraph" -> if (inMainBody) inEpigraph = true
                "cite" -> if (inMainBody) inCite = true
                "poem" -> if (inMainBody) {
                    inPoem = true
                    poemRuns.clear()
                }
                "stanza" -> if (inPoem && poemRuns.isNotEmpty()) {
                    poemRuns.add(TextRun(text = "\n"))
                }
                "v" -> if (inPoem) {
                    inVerse = true
                    verseRuns.clear()
                }
                "text-author" -> if (inMainBody) {
                    inTextAuthor = true
                    simpleBuffer.setLength(0)
                }
                "table" -> if (inMainBody && !inNotesBody) {
                    inTable = true
                    tableHeaders = mutableListOf()
                    tableRows.clear()
                }
                "tr" -> if (inTable) {
                    currentRow = mutableListOf()
                    currentRowIsHeader = false
                }
                "th" -> if (inTable) {
                    inTableCell = true
                    currentRowIsHeader = true
                    cellBuffer.setLength(0)
                }
                "td" -> if (inTable) {
                    inTableCell = true
                    cellBuffer.setLength(0)
                }
                "p" -> {
                    if (inAnnotation || inNotesBody || inTitle) {
                        simpleBuffer.setLength(0)
                    } else if (inMainBody && !inTableCell) {
                        inParagraph = true
                        currentParagraphId = attr(attributes, "id")
                        currentRuns.clear()
                    }
                }
                "empty-line" -> {
                    if (inMainBody && !inNotesBody && !lastWasEmptyLine) {
                        lastWasEmptyLine = true
                        appendBlock(SectionItem.Content(ContentBlock.HorizontalRule))
                    }
                }
                "image" -> {
                    val href = hrefAttr(attributes)
                    if (!href.isNullOrEmpty()) {
                        if (inCoverpage) {
                            coverImageHref = href
                        } else if (inMainBody) {
                            // Flush preceding text if image appears inline inside a <p>
                            if (inParagraph && currentRuns.isNotEmpty()) {
                                val nonEmpty = currentRuns.filter { it.text.isNotEmpty() }
                                if (nonEmpty.joinToString("") { it.text }.trim().isNotEmpty()) {
                                    val block = if (inEpigraph || inCite) {
                                        ContentBlock.Blockquote(nonEmpty)
                                    } else {
                                        ContentBlock.Paragraph(nonEmpty)
                                    }
                                    appendBlock(SectionItem.Content(block, null, currentParagraphId))
                                }
                                currentRuns.clear()
                                currentParagraphId = null
                            }
                            appendBlock(SectionItem.ImagePlaceholder(href = href, anchorId = attr(attributes, "id")))
                        }
                    }
                }
                "strong" -> boldDepth++
                "emphasis" -> italicDepth++
                "strikethrough" -> strikeDepth++
                "code" -> codeDepth++
                "a" -> {
                    val href = hrefAttr(attributes)
                    activeLinkHref = href
                    val linkType = (attr(attributes, "type") ?: "").lowercase(Locale.ROOT)
                    if (linkType == "note" || href?.startsWith("#") == true) {
                        activeFootnoteRef = href?.let { cleanBinaryKey(it) }
                    }
                }
                "book-title", "first-name", "middle-name", "last-name", "nickname", "lang" -> {
                    simpleBuffer.setLength(0)
                }
            }
        }

        fun onText(text: String) {
            if (inBinary) {
                binaryBase64Buffer.append(text)
                return
            }
            if (inNotesBody) {
                currentNoteBuffer.append(text)
                return
            }
            if (inTableCell) {
                cellBuffer.append(text)
                return
            }
            if (inVerse) {
                appendVerseRun(text)
                return
            }
            if (inParagraph) {
                appendRun(text)
                return
            }
            simpleBuffer.append(text)
        }

        fun onEndElement(rawName: String) {
            val tag = rawName.substringAfterLast(':').lowercase(Locale.ROOT)
            val trimmed = simpleBuffer.toString().trim()

            when (tag) {
                "book-title" -> if (inTitleInfo && bookTitle.isEmpty()) bookTitle = trimmed
                "first-name" -> if (inAuthor) authorFirst = trimmed
                "middle-name" -> if (inAuthor) authorMiddle = trimmed
                "last-name" -> if (inAuthor) authorLast = trimmed
                "nickname" -> if (inAuthor) authorNick = trimmed
                "lang" -> if (inTitleInfo && language == null && trimmed.isNotEmpty()) language = trimmed
                "author" -> if (inAuthor) {
                    val parts = listOf(authorFirst, authorMiddle, authorLast).filter { it.isNotEmpty() }
                    val full = if (parts.isEmpty()) authorNick else parts.joinToString(" ")
                    if (full.isNotEmpty()) authors.add(full)
                    inAuthor = false
                }
                "annotation" -> inAnnotation = false
                "coverpage" -> inCoverpage = false
                "title-info" -> inTitleInfo = false
                "binary" -> {
                    if (inBinary && currentBinaryId.isNotEmpty()) {
                        val decoded = decodeBase64Flexible(binaryBase64Buffer.toString())
                        if (decoded != null) {
                            binaries[currentBinaryId] = decoded
                        }
                    }
                    inBinary = false
                    currentBinaryId = ""
                    binaryBase64Buffer.setLength(0)
                }
                "body" -> {
                    if (inNotesBody) inNotesBody = false
                    else if (inMainBody) inMainBody = false
                }
                "section" -> {
                    if (inNotesBody) {
                        val noteText = WHITESPACE_COLLAPSE_REGEX.replace(currentNoteBuffer.toString(), " ").trim()
                        if (currentNoteId.isNotEmpty() && noteText.isNotEmpty()) {
                            notesMap[currentNoteId] = noteText
                        }
                        currentNoteId = ""
                        currentNoteBuffer.setLength(0)
                    } else if (sectionStack.isNotEmpty()) {
                        sectionStack.removeAt(sectionStack.lastIndex)
                    }
                }
                "title" -> if (inTitle) {
                    val combined = titleLines.filter { it.isNotEmpty() }.joinToString(" ").ifEmpty { trimmed }
                    if (inPoem) {
                        if (combined.isNotEmpty()) {
                            appendBlock(
                                SectionItem.Content(
                                    ContentBlock.Heading(level = 3, text = combined),
                                    BlockVisualStyle(textAlign = BlockTextAlignment.CENTER, textIndentEm = 0.0)
                                )
                            )
                        }
                    } else {
                        val current = sectionStack.lastOrNull()
                        if (current != null && current.title.isEmpty()) {
                            current.title = combined
                        }
                    }
                    inTitle = false
                    titleLines.clear()
                    simpleBuffer.setLength(0)
                }
                "subtitle" -> if (inSubtitle) {
                    if (trimmed.isNotEmpty()) {
                        appendBlock(
                            SectionItem.Content(
                                ContentBlock.Heading(level = 3, text = trimmed),
                                BlockVisualStyle(textAlign = BlockTextAlignment.CENTER, textIndentEm = 0.0)
                            )
                        )
                    }
                    inSubtitle = false
                    simpleBuffer.setLength(0)
                }
                "text-author" -> if (inTextAuthor) {
                    if (trimmed.isNotEmpty()) {
                        appendBlock(
                            SectionItem.Content(
                                ContentBlock.Paragraph(listOf(TextRun(text = "—— $trimmed", isItalic = true))),
                                BlockVisualStyle(
                                    textAlign = BlockTextAlignment.RIGHT,
                                    isItalic = true,
                                    textIndentEm = 0.0
                                )
                            )
                        )
                    }
                    inTextAuthor = false
                    simpleBuffer.setLength(0)
                }
                "epigraph" -> inEpigraph = false
                "cite" -> inCite = false
                "v" -> if (inVerse) {
                    val joined = verseRuns.joinToString("") { it.text }.trim()
                    if (joined.isNotEmpty()) {
                        if (poemRuns.isNotEmpty()) {
                            poemRuns.add(TextRun(text = "\n"))
                        }
                        poemRuns.addAll(verseRuns)
                    }
                    inVerse = false
                    verseRuns.clear()
                }
                "poem" -> if (inPoem) {
                    val combined = poemRuns.joinToString("") { it.text }.trim()
                    if (combined.isNotEmpty()) {
                        appendBlock(
                            SectionItem.Content(
                                ContentBlock.Blockquote(poemRuns.toList()),
                                BlockVisualStyle(isItalic = true, textIndentEm = 0.0)
                            )
                        )
                    }
                    inPoem = false
                    poemRuns.clear()
                }
                "th", "td" -> if (inTableCell) {
                    val cellText = WHITESPACE_COLLAPSE_REGEX.replace(cellBuffer.toString(), " ").trim()
                    currentRow.add(cellText)
                    inTableCell = false
                    cellBuffer.setLength(0)
                }
                "tr" -> if (inTable && currentRow.isNotEmpty()) {
                    if (currentRowIsHeader && tableHeaders.isEmpty()) {
                        tableHeaders = currentRow
                    } else {
                        tableRows.add(currentRow)
                    }
                    currentRow = mutableListOf()
                }
                "table" -> {
                    if (inTable && (tableHeaders.isNotEmpty() || tableRows.isNotEmpty())) {
                        appendBlock(
                            SectionItem.Content(
                                ContentBlock.Table(headers = tableHeaders.toList(), rows = tableRows.toList())
                            )
                        )
                    }
                    inTable = false
                    tableHeaders = mutableListOf()
                    tableRows.clear()
                }
                "p" -> {
                    if (inAnnotation) {
                        if (trimmed.isNotEmpty()) annotationLines.add(trimmed)
                        simpleBuffer.setLength(0)
                    } else if (inTitle) {
                        if (trimmed.isNotEmpty()) titleLines.add(trimmed)
                        simpleBuffer.setLength(0)
                    } else if (inNotesBody) {
                        currentNoteBuffer.append(' ')
                    } else if (inParagraph) {
                        val nonEmpty = currentRuns.filter { it.text.isNotEmpty() }
                        val combined = nonEmpty.joinToString("") { it.text }.trim()
                        if (combined.isNotEmpty()) {
                            if (inEpigraph || inCite) {
                                appendBlock(
                                    SectionItem.Content(
                                        ContentBlock.Blockquote(nonEmpty),
                                        BlockVisualStyle(
                                            isItalic = if (inEpigraph) true else null,
                                            textIndentEm = 0.0
                                        ),
                                        currentParagraphId
                                    )
                                )
                            } else {
                                appendBlock(
                                    SectionItem.Content(
                                        ContentBlock.Paragraph(nonEmpty),
                                        null,
                                        currentParagraphId
                                    )
                                )
                            }
                        }
                        inParagraph = false
                        currentParagraphId = null
                        currentRuns.clear()
                    }
                }
                "strong" -> boldDepth = maxOf(0, boldDepth - 1)
                "emphasis" -> italicDepth = maxOf(0, italicDepth - 1)
                "strikethrough" -> strikeDepth = maxOf(0, strikeDepth - 1)
                "code" -> codeDepth = maxOf(0, codeDepth - 1)
                "a" -> {
                    activeLinkHref = null
                    activeFootnoteRef = null
                }
            }
        }

        private fun appendRun(text: String) {
            val normalized = INLINE_BREAK_REGEX.replace(text, " ")
            if (normalized.isEmpty()) return
            currentRuns.add(
                TextRun(
                    text = normalized,
                    isBold = boldDepth > 0,
                    isItalic = italicDepth > 0 || inEpigraph,
                    isStrikethrough = strikeDepth > 0,
                    isCode = codeDepth > 0,
                    linkHref = activeLinkHref,
                    footnoteRef = activeFootnoteRef
                )
            )
        }

        private fun appendVerseRun(text: String) {
            val normalized = INLINE_BREAK_REGEX.replace(text, " ")
            if (normalized.isEmpty()) return
            verseRuns.add(
                TextRun(
                    text = normalized,
                    isBold = boldDepth > 0,
                    isItalic = true,
                    isStrikethrough = strikeDepth > 0,
                    isCode = codeDepth > 0,
                    linkHref = activeLinkHref,
                    footnoteRef = activeFootnoteRef
                )
            )
        }

        private fun appendBlock(item: SectionItem) {
            val current = sectionStack.lastOrNull()
            if (current != null) {
                current.blocks.add(item)
            } else {
                orphanBlocks.add(item)
            }
        }
    }
}
