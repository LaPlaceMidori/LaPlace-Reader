package com.laplacereader.engine.parser

import com.laplacereader.engine.model.BlockTextAlignment
import com.laplacereader.engine.model.BlockVisualStyle
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.TextRun
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.StringReader
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

// MARK: - Parsed HTML Chapter Result

data class ParsedHTMLDocument(
    val title: String?,
    val blocks: List<ContentBlock>,
    val footnotes: Map<String, String>,
    val plainText: String,
    val firstImageSource: String?,
    val blockStyles: Map<Int, BlockVisualStyle> = emptyMap(),
    val anchorBlockIndices: Map<String, Int> = emptyMap(),
    val fontFaces: List<CSSFontFaceRule> = emptyList()
)

typealias HTMLImageResolver = (src: String, attributes: Map<String, String>) -> ByteArray?
typealias HTMLStylesheetResolver = (href: String, basePath: String?) -> Pair<String, String>?

// MARK: - Secure Pure-Kotlin XHTML / HTML Parser

/**
 * Secure, 100% native XHTML/HTML parser backed by [CSSStyleEngine] that converts book chapters into
 * structured [ContentBlock]s + [BlockVisualStyle]s.
 * Uses [XmlPullParser] on sanitized XHTML with automatic fallback to a resilient pure-Kotlin HTML tokenizer
 * sharing the exact same [CSSStyleEngine] + [BlockAccumulator].
 * Zero WebView / zero JS execution — `<script>`, `<iframe>`, `<object>`, `<embed>`, and `javascript:` are stripped.
 */
object HTMLContentParser {

    private val IGNORED_SUBTREE_TAGS = setOf(
        "script", "style", "noscript", "iframe", "object", "embed", "applet", "template",
        "canvas", "audio", "video", "button", "select", "textarea", "option", "optgroup"
    )

    private val VOID_TAGS = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta",
        "param", "source", "track", "wbr", "mbp:pagebreak"
    )

    private val STANDARD_BLOCK_TAGS = setOf(
        "p", "div", "section", "article", "aside", "header", "footer", "main", "nav",
        "address", "center", "dl", "dt", "dd", "details", "summary",
        "h1", "h2", "h3", "h4", "h5", "h6",
        "blockquote", "pre", "ul", "ol", "li", "table", "figure", "figcaption",
        "hr", "hgroup", "fieldset", "legend", "search"
    )

    private val NON_INHERITABLE_BOX_WRAPPER_TAGS = setOf(
        "html", "body", "section", "article", "main", "nav", "ul", "ol", "dl", "table", "tbody", "thead", "tfoot"
    )

    // MARK: - Public Entry Points

    fun parse(
        bytes: ByteArray,
        charset: Charset = StandardCharsets.UTF_8,
        externalCSS: List<String> = emptyList(),
        stylesheetResolver: HTMLStylesheetResolver? = null,
        imageResolver: HTMLImageResolver? = null
    ): ParsedHTMLDocument {
        val html = decodeHTMLBytes(bytes, preferredCharset = charset)
        return parse(
            html = html,
            externalCSS = externalCSS,
            stylesheetResolver = stylesheetResolver,
            imageResolver = imageResolver
        )
    }

    fun parse(
        html: String,
        externalCSS: List<String> = emptyList(),
        stylesheetResolver: HTMLStylesheetResolver? = null,
        imageResolver: HTMLImageResolver? = null
    ): ParsedHTMLDocument {
        if (html.isEmpty()) {
            return ParsedHTMLDocument(
                title = null,
                blocks = emptyList(),
                footnotes = emptyMap(),
                plainText = "",
                firstImageSource = null
            )
        }

        // 1. Build CSSStyleEngine from externalCSS + document <link rel="stylesheet"> + inline <style> tags
        val cssEngine = buildCSSEngine(
            html = html,
            externalCSS = externalCSS,
            stylesheetResolver = stylesheetResolver
        )

        // 2. Try XmlPullParser on sanitized XHTML (entities & bare `&` normalized, scripts/styles/DOCTYPE stripped)
        val sanitizedXML = sanitizeXHTMLForXMLParser(html)
        parseWithXmlPullParser(sanitizedXML, cssEngine, imageResolver)?.let { doc ->
            if (doc.blocks.isNotEmpty() || doc.firstImageSource != null) {
                return doc
            }
        }

        // 3. Robust pure-Kotlin HTML tokenizer fallback sharing the EXACT same CSSStyleEngine + BlockAccumulator
        return parseWithHTMLTokenizer(html, cssEngine, imageResolver)
    }

    // MARK: - Encoding-Aware HTML Bytes Decoder

    fun decodeHTMLBytes(bytes: ByteArray, preferredCharset: Charset = StandardCharsets.UTF_8): String {
        if (bytes.isEmpty()) return ""

        // BOM checks
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            return String(bytes, 3, bytes.size - 3, StandardCharsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16LE)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) {
            return String(bytes, 2, bytes.size - 2, StandardCharsets.UTF_16BE)
        }

        // Inspect ASCII header for declared charset (`encoding="..."` or `charset=...`)
        val headLen = min(1024, bytes.size)
        val asciiHead = String(bytes, 0, headLen, StandardCharsets.ISO_8859_1)
        detectDeclaredCharset(asciiHead)?.let { declared ->
            runCatching { decodeStrictOrLenient(bytes, declared) }.getOrNull()?.let { return it }
        }

        // Try preferred charset strictly if UTF-8
        if (preferredCharset == StandardCharsets.UTF_8) {
            decodeStrictUtf8(bytes)?.let { return it }
        } else {
            runCatching { String(bytes, preferredCharset) }.getOrNull()?.let { return it }
        }

        // Strict UTF-8
        decodeStrictUtf8(bytes)?.let { return it }

        // GB18030 fallback for legacy Chinese HTML
        charsetForIANACharset("gb18030")?.let { gb ->
            runCatching { String(bytes, gb) }.getOrNull()?.let { return it }
        }

        return runCatching { String(bytes, Charset.forName("windows-1252")) }
            .getOrElse { String(bytes, StandardCharsets.ISO_8859_1) }
    }

    private fun decodeStrictUtf8(bytes: ByteArray): String? {
        return try {
            val decoder = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
                .onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT)
            decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString()
        } catch (_: Throwable) {
            null
        }
    }

    private fun decodeStrictOrLenient(bytes: ByteArray, charset: Charset): String {
        if (charset == StandardCharsets.UTF_8) {
            decodeStrictUtf8(bytes)?.let { return it }
        }
        return String(bytes, charset)
    }

    private fun detectDeclaredCharset(head: String): Charset? {
        for (regex in DECLARED_ENCODING_PATTERNS) {
            val match = regex.find(head)
            val name = match?.groupValues?.getOrNull(1)?.trim()?.lowercase(Locale.ROOT)
            if (!name.isNullOrEmpty()) {
                charsetForIANACharset(name)?.let { return it }
            }
        }
        return null
    }

    fun charsetForIANACharset(rawName: String): Charset? {
        val name = rawName.trim().lowercase(Locale.ROOT)
        val canonical = when (name) {
            "utf-8", "utf8" -> "UTF-8"
            "utf-16", "utf16" -> "UTF-16"
            "utf-16le" -> "UTF-16LE"
            "utf-16be" -> "UTF-16BE"
            "gb18030", "gbk", "gb2312", "gb_2312-80", "cp936", "x-gbk" -> "GB18030"
            "big5", "big5-hkscs", "cp950" -> "Big5"
            "shift_jis", "shift-jis", "sjis", "cp932", "ms932" -> "Shift_JIS"
            "euc-kr", "cp949", "ks_c_5601-1987" -> "EUC-KR"
            "windows-1251", "cp1251" -> "windows-1251"
            "windows-1252", "cp1252" -> "windows-1252"
            "koi8-r", "koi8r" -> "KOI8-R"
            "iso-8859-1", "latin1", "latin-1" -> "ISO-8859-1"
            "iso-8859-2", "latin2" -> "ISO-8859-2"
            else -> name
        }
        return runCatching { Charset.forName(canonical) }.getOrNull()
    }

    // MARK: - CSS Extraction (<link> + <style>)

    private fun buildCSSEngine(
        html: String,
        externalCSS: List<String>,
        stylesheetResolver: HTMLStylesheetResolver?
    ): CSSStyleEngine {
        val engine = CSSStyleEngine()
        for (css in externalCSS) {
            if (css.isNotEmpty()) {
                engine.addStylesheet(css, basePath = null, importResolver = stylesheetResolver)
            }
        }

        var scanSource = html
        if (scanSource.contains("<!--")) {
            scanSource = HTML_COMMENT_REGEX.replace(scanSource, "")
        }
        if (scanSource.contains("<script", ignoreCase = true)) {
            scanSource = SCRIPT_TAG_REGEX.replace(scanSource, "")
        }

        for (match in LINK_OR_STYLE_REGEX.findAll(scanSource)) {
            val linkAttrsGroup = match.groups[1]?.value
            val styleBodyGroup = match.groups[2]?.value

            if (linkAttrsGroup != null && stylesheetResolver != null) {
                val attrs = parseLightweightAttributes(linkAttrsGroup)
                val rel = (attrs["rel"] ?: "").lowercase(Locale.ROOT)
                val type = (attrs["type"] ?: "").lowercase(Locale.ROOT)
                val href = attrs["href"] ?: ""
                val isStylesheet = rel.contains("stylesheet") || type == "text/css" || href.lowercase(Locale.ROOT).endsWith(".css")
                if (isStylesheet && href.isNotEmpty()) {
                    val loaded = stylesheetResolver(href, null)
                    if (loaded != null) {
                        engine.addStylesheet(loaded.first, basePath = loaded.second, importResolver = stylesheetResolver)
                    }
                }
            } else if (styleBodyGroup != null) {
                val cssText = styleBodyGroup
                    .replace("<![CDATA[", "")
                    .replace("]]>", "")
                if (cssText.trim().isNotEmpty()) {
                    engine.addStylesheet(cssText, basePath = null, importResolver = stylesheetResolver)
                }
            }
        }
        return engine
    }

    private fun parseLightweightAttributes(raw: String): Map<String, String> {
        val result = HashMap<String, String>()
        for (m in LIGHTWEIGHT_ATTR_REGEX.findAll(raw)) {
            val key = m.groupValues[1].lowercase(Locale.ROOT)
            val value = m.groups[2]?.value ?: m.groups[3]?.value ?: m.groups[4]?.value ?: ""
            result[key] = decodeHTMLEntities(value)
        }
        return result
    }

    // MARK: - HTML Entity Decoder & XML Pre-Sanitizer

    fun decodeHTMLEntities(input: String): String {
        if (!input.contains('&')) return input
        val out = StringBuilder(input.length)
        val n = input.length
        var i = 0
        while (i < n) {
            if (input[i] == '&') {
                var semi = i + 1
                val maxSearch = min(n, i + 16)
                while (semi < maxSearch && input[semi] != ';' && input[semi] != '&' && input[semi] != ' ') {
                    semi++
                }
                if (semi < maxSearch && input[semi] == ';') {
                    val entityName = input.substring(i + 1, semi)
                    val decoded = decodeSingleEntity(entityName)
                    if (decoded != null) {
                        out.append(decoded)
                        i = semi + 1
                        continue
                    }
                }
            }
            out.append(input[i])
            i++
        }
        return out.toString()
    }

    private fun decodeSingleEntity(entity: String): String? {
        if (entity.startsWith("#x") || entity.startsWith("#X")) {
            val code = entity.substring(2).toIntOrNull(16) ?: return null
            return if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else null
        }
        if (entity.startsWith("#")) {
            val code = entity.substring(1).toIntOrNull(10) ?: return null
            return if (Character.isValidCodePoint(code)) String(Character.toChars(code)) else null
        }
        return NAMED_ENTITIES[entity] ?: NAMED_ENTITIES[entity.lowercase(Locale.ROOT)]
    }

    internal fun sanitizeXHTMLForXMLParser(html: String): String {
        var s = DOCTYPE_REGEX.replace(html, "")
        s = STRIP_SCRIPT_STYLE_NOSCRIPT_REGEX.replace(s, "")
        if (!s.contains('&')) return s

        val out = StringBuilder(s.length)
        val n = s.length
        var i = 0
        while (i < n) {
            if (s[i] == '&') {
                var j = i + 1
                val limit = min(n, i + 16)
                while (j < limit && s[j] != ';' && s[j] != '&' && s[j] != ' ' && s[j] != '<' && s[j] != '\n' && s[j] != '\r') {
                    j++
                }
                if (j < limit && s[j] == ';') {
                    val name = s.substring(i + 1, j)
                    when {
                        name == "amp" || name == "lt" || name == "gt" || name == "quot" || name == "apos" -> {
                            out.append('&').append(name).append(';')
                            i = j + 1
                            continue
                        }
                        name.startsWith("#") && isValidNumericEntity(name) -> {
                            out.append('&').append(name).append(';')
                            i = j + 1
                            continue
                        }
                        else -> {
                            val resolved = NAMED_ENTITIES[name] ?: NAMED_ENTITIES[name.lowercase(Locale.ROOT)]
                            if (resolved != null && resolved.isNotEmpty()) {
                                val cp = resolved.codePointAt(0)
                                out.append("&#").append(cp).append(';')
                                i = j + 1
                                continue
                            }
                        }
                    }
                }
                out.append("&amp;")
                i++
                continue
            }
            out.append(s[i])
            i++
        }
        return out.toString()
    }

    private fun isValidNumericEntity(name: String): Boolean {
        if (name.startsWith("#x") || name.startsWith("#X")) {
            val hex = name.substring(2)
            val cp = hex.toIntOrNull(16) ?: return false
            return isValidXmlChar(cp)
        }
        if (name.startsWith("#")) {
            val dec = name.substring(1)
            val cp = dec.toIntOrNull(10) ?: return false
            return isValidXmlChar(cp)
        }
        return false
    }

    private fun isValidXmlChar(cp: Int): Boolean =
        cp == 0x9 || cp == 0xA || cp == 0xD ||
            (cp in 0x20..0xD7FF) ||
            (cp in 0xE000..0xFFFD) ||
            (cp in 0x10000..0x10FFFF)

    private fun sanitizeHref(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (trimmed.isEmpty()) return null
        val cleaned = trimmed.filter { it != '\n' && it != '\r' && it != '\t' }
        val lower = cleaned.lowercase(Locale.ROOT)
        if (lower.startsWith("javascript:") || lower.startsWith("vbscript:") || lower.startsWith("data:text/html")) {
            return null
        }
        return cleaned
    }

    private fun extractCodeLanguage(attributes: Map<String, String>): String? {
        val direct = attributes["data-lang"] ?: attributes["data-language"] ?: attributes["lang"]
        if (!direct.isNullOrEmpty()) return direct
        val cls = attributes["class"] ?: return null
        for (token in cls.split(' ')) {
            val s = token.lowercase(Locale.ROOT)
            if (s.startsWith("language-")) return s.removePrefix("language-")
            if (s.startsWith("lang-")) return s.removePrefix("lang-")
            if (s.startsWith("brush:")) return s.removePrefix("brush:")
        }
        return null
    }

    private fun normalizeInlineWhitespace(text: String, preserveNewlines: Boolean = false): String {
        if (preserveNewlines) return text
        val out = StringBuilder(text.length)
        var lastWasSpace = false
        for (ch in text) {
            if (ch == '\n' || ch == '\r' || ch == '\t' || ch == ' ') {
                if (!lastWasSpace) {
                    out.append(' ')
                    lastWasSpace = true
                }
            } else {
                out.append(ch)
                lastWasSpace = false
            }
        }
        return out.toString()
    }

    // MARK: - XmlPullParser Path

    private fun parseWithXmlPullParser(
        sanitizedXML: String,
        cssEngine: CSSStyleEngine,
        imageResolver: HTMLImageResolver?
    ): ParsedHTMLDocument? {
        return try {
            val factory = XmlPullParserFactory.newInstance()
            factory.isNamespaceAware = false
            val parser = factory.newPullParser()
            runCatching { parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false) }
            parser.setInput(StringReader(sanitizedXML))

            val acc = BlockAccumulator(cssEngine, imageResolver)
            var eventType = parser.eventType
            while (eventType != XmlPullParser.END_DOCUMENT) {
                when (eventType) {
                    XmlPullParser.START_TAG -> {
                        val name = parser.name ?: ""
                        val attrCount = parser.attributeCount
                        val attrs = if (attrCount > 0) {
                            LinkedHashMap<String, String>(attrCount).also { map ->
                                for (idx in 0 until attrCount) {
                                    val attrName = parser.getAttributeName(idx) ?: continue
                                    val attrVal = parser.getAttributeValue(idx) ?: ""
                                    map[attrName] = attrVal
                                }
                            }
                        } else {
                            emptyMap()
                        }
                        acc.handleStartTag(name, attrs)
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> {
                        val text = parser.text
                        if (!text.isNullOrEmpty()) {
                            acc.handleText(text)
                        }
                    }
                    XmlPullParser.END_TAG -> {
                        val name = parser.name ?: ""
                        acc.handleEndTag(name)
                    }
                }
                eventType = parser.next()
            }
            acc.buildResult()
        } catch (_: Throwable) {
            null
        }
    }

    // MARK: - Shared CSS-Aware Block State Machine

    private class BlockAccumulator(
        val cssEngine: CSSStyleEngine,
        val imageResolver: HTMLImageResolver?
    ) {
        data class ElementFrame(
            val localTag: String,
            val domNode: CSSDOMNode,
            val style: CSSComputedStyle,
            var childElementCount: Int = 0,
            var lastChildTag: String? = null,
            var lastChildClasses: List<String> = emptyList(),
            val hiddenByCSS: Boolean,
            val isEffectiveBlock: Boolean,
            val elementId: String?,
            val openedHeading: Boolean,
            val openedPre: Boolean,
            val openedBlockquote: Boolean,
            val openedList: Boolean,
            val openedListItem: Boolean,
            val openedFootnote: Boolean,
            val openedTable: Boolean,
            val openedTableCell: Boolean,
            val openedFigure: Boolean,
            val openedFigCaption: Boolean,
            val openedSVG: Boolean,
            val openedRuby: Boolean,
            val prevLinkHref: String?,
            val prevFootnoteRef: String?,
            val boldInc: Boolean,
            val italicInc: Boolean,
            val underlineInc: Boolean,
            val strikeInc: Boolean,
            val codeInc: Boolean,
            val supInc: Boolean
        )

        data class ActiveList(
            val ordered: Boolean,
            var count: Int,
            val listStyleNone: Boolean
        )

        data class ActiveListItem(
            val ordered: Boolean,
            val index: Int,
            val nestingLevel: Int,
            val listStyleNone: Boolean,
            val frameStyle: CSSComputedStyle,
            val wrapperBoxStyle: CSSComputedStyle?,
            var childBoxStyle: CSSComputedStyle? = null,
            val elementId: String?,
            val runs: MutableList<TextRun> = mutableListOf(),
            var didFlushHeadingLine: Boolean = false
        )

        data class PendingFigureImage(
            val data: ByteArray,
            val alt: String,
            val elementId: String?
        )

        var title: String? = null
        val blocks = mutableListOf<ContentBlock>()
        val blockStyles = LinkedHashMap<Int, BlockVisualStyle>()
        val anchorBlockIndices = LinkedHashMap<String, Int>()
        val footnotes = LinkedHashMap<String, String>()
        var firstImageSource: String? = null

        private val elementStack = ArrayList<ElementFrame>()
        private var ignoredDepth = 0
        private var hiddenDepth = 0
        private var svgDepth = 0
        private var inHead = false
        private var inTitle = false
        private val titleBuffer = StringBuilder()

        // Active block contexts
        private var headingLevel: Int? = null
        private val headingBuffer = StringBuilder()
        private var headingStyle: CSSComputedStyle? = null
        private var headingWrapperBox: CSSComputedStyle? = null
        private var headingElementId: String? = null
        private var headingInnerColorHex: String? = null

        private var inPre = false
        private var preLanguage: String? = null
        private val preBuffer = StringBuilder()
        private var preElementId: String? = null

        private var inBlockquote = false
        private val blockquoteRuns = mutableListOf<TextRun>()
        private var blockquoteStyle: CSSComputedStyle? = null
        private var blockquoteElementId: String? = null

        private val listStack = mutableListOf<ActiveList>()
        private val listItemStack = mutableListOf<ActiveListItem>()

        private var inFootnote = false
        private var footnoteId = ""
        private val footnoteBuffer = StringBuilder()

        // Table state
        private var inTable = false
        private var tableHeaders = mutableListOf<String>()
        private val tableRows = mutableListOf<List<String>>()
        private var currentRow = mutableListOf<String>()
        private var currentCellIsHeader = false
        private var inTableCell = false
        private val cellBuffer = StringBuilder()
        private var tableElementId: String? = null

        // Figure caption state
        private var inFigure = false
        private var pendingFigureImage: PendingFigureImage? = null
        private var inFigCaption = false
        private val figCaptionBuffer = StringBuilder()

        // Inline style state
        private var boldDepth = 0
        private var italicDepth = 0
        private var underlineDepth = 0
        private var strikeDepth = 0
        private var codeDepth = 0
        private var supDepth = 0
        private var activeLinkHref: String? = null
        private var activeFootnoteRef: String? = null

        // Ruby state
        private var inRuby = false
        private var inRT = false
        private var inRP = false
        private val rubyBaseBuffer = StringBuilder()
        private val rubyTextBuffer = StringBuilder()

        // Current paragraph runs & owning block metadata
        private val currentRuns = mutableListOf<TextRun>()
        private var currentParagraphOwnerStyle: CSSComputedStyle? = null
        private var currentParagraphWrapperBox: CSSComputedStyle? = null
        private var currentParagraphOwnerTag: String? = null
        private var currentParagraphElementId: String? = null
        private var currentParagraphIsBlockLink = false

        private fun appendBlock(
            block: ContentBlock,
            visualStyle: BlockVisualStyle? = null,
            anchorIds: List<String> = emptyList()
        ) {
            val idx = blocks.size
            blocks.add(block)
            if (visualStyle != null && !visualStyle.isEmpty) {
                val resolved = if (visualStyle.elementId == null && anchorIds.isNotEmpty()) {
                    visualStyle.copy(elementId = anchorIds.first())
                } else {
                    visualStyle
                }
                blockStyles[idx] = resolved
            } else if (anchorIds.isNotEmpty()) {
                blockStyles[idx] = BlockVisualStyle(elementId = anchorIds.first())
            }
            for (aid in anchorIds) {
                if (aid.isNotEmpty() && !anchorBlockIndices.containsKey(aid)) {
                    anchorBlockIndices[aid] = idx
                }
            }
            val eid = visualStyle?.elementId
            if (!eid.isNullOrEmpty() && !anchorBlockIndices.containsKey(eid)) {
                anchorBlockIndices[eid] = idx
            }
        }

        private fun nearestBoxContainerStyle(excludingCurrent: Boolean = true): CSSComputedStyle? {
            val upperBound = if (excludingCurrent) max(0, elementStack.size - 1) else elementStack.size
            for (idx in (upperBound - 1) downTo 0) {
                val frame = elementStack[idx]
                if (frame.localTag in NON_INHERITABLE_BOX_WRAPPER_TAGS) {
                    return null
                }
                if (frame.style.hasBoxDecoration) {
                    return frame.style
                }
            }
            return null
        }

        private fun currentEffectiveStyle(): CSSComputedStyle =
            elementStack.lastOrNull()?.style ?: CSSComputedStyle()

        private fun currentAnchorIdForRun(): String? {
            for (idx in elementStack.lastIndex downTo 0) {
                val eid = elementStack[idx].elementId
                if (eid != null) return eid
                if (elementStack[idx].isEffectiveBlock) break
            }
            return null
        }

        // MARK: - Tag Start

        fun handleStartTag(rawName: String, rawAttrs: Map<String, String>) {
            val tag = rawName.lowercase(Locale.ROOT)
            val localTag = tag.substringAfterLast(':')

            if (ignoredDepth > 0) {
                if (localTag in IGNORED_SUBTREE_TAGS) ignoredDepth++
                return
            }
            if (localTag in IGNORED_SUBTREE_TAGS) {
                ignoredDepth = 1
                return
            }

            if (svgDepth > 0 && (localTag == "title" || localTag == "desc" || localTag == "defs" || localTag == "metadata")) {
                ignoredDepth = 1
                return
            }

            val attrs = LinkedHashMap<String, String>(rawAttrs.size)
            for ((k, v) in rawAttrs) {
                attrs[k.lowercase(Locale.ROOT)] = v
            }

            if (localTag == "head") {
                inHead = true
                return
            }
            if (localTag == "title" && inHead) {
                inTitle = true
                titleBuffer.setLength(0)
                return
            }
            if (inHead) return

            val idVal = (attrs["id"] ?: if (localTag == "a") attrs["name"] else null)?.trim()
            val cleanId = idVal?.takeIf { it.isNotEmpty() }
            val classes = (attrs["class"] ?: "").trim().split(Regex("\\s+")).filter { it.isNotEmpty() }

            val childIdx: Int
            val prevSibTag: String?
            val prevSibClasses: List<String>
            if (elementStack.isNotEmpty()) {
                val parent = elementStack.last()
                childIdx = parent.childElementCount
                prevSibTag = parent.lastChildTag
                prevSibClasses = parent.lastChildClasses
                parent.childElementCount++
                parent.lastChildTag = localTag
                parent.lastChildClasses = classes
            } else {
                childIdx = 0
                prevSibTag = null
                prevSibClasses = emptyList()
            }

            val domNode = CSSDOMNode(
                tag = localTag,
                id = cleanId,
                classes = classes,
                attributes = attrs,
                childIndex = childIdx,
                previousSiblingTag = prevSibTag,
                previousSiblingClasses = prevSibClasses
            )
            val ancestors = elementStack.map { it.domNode }
            val parentStyle = elementStack.lastOrNull()?.style
            val computed = cssEngine.computeStyle(
                node = domNode,
                ancestors = ancestors,
                parentStyle = parentStyle,
                inlineStyle = attrs["style"]
            )

            val isHidden = (computed.display == CSSDisplay.HIDDEN)
            if (hiddenDepth > 0 || isHidden) {
                if (isHidden) hiddenDepth++
                elementStack.add(
                    ElementFrame(
                        localTag = localTag, domNode = domNode, style = computed,
                        hiddenByCSS = isHidden, isEffectiveBlock = false, elementId = cleanId,
                        openedHeading = false, openedPre = false, openedBlockquote = false,
                        openedList = false, openedListItem = false, openedFootnote = false,
                        openedTable = false, openedTableCell = false, openedFigure = false,
                        openedFigCaption = false, openedSVG = false, openedRuby = false,
                        prevLinkHref = activeLinkHref, prevFootnoteRef = activeFootnoteRef,
                        boldInc = false, italicInc = false, underlineInc = false, strikeInc = false, codeInc = false, supInc = false
                    )
                )
                return
            }

            val isHTMLBlock = localTag in STANDARD_BLOCK_TAGS
            val isCSSBlock = computed.display == CSSDisplay.BLOCK || computed.display == CSSDisplay.LIST_ITEM || computed.display == CSSDisplay.TABLE
            val isEffectiveBlock = isCSSBlock || (isHTMLBlock && computed.display != CSSDisplay.INLINE)

            val prevLink = activeLinkHref
            val prevFn = activeFootnoteRef
            var openedHeading = false
            var openedPre = false
            var openedBlockquote = false
            var openedList = false
            var openedListItem = false
            var openedFootnote = false
            var openedTable = false
            var openedTableCell = false
            var openedFigure = false
            var openedFigCaption = false
            var openedSVG = false
            var openedRuby = false
            var boldInc = false
            var italicInc = false
            var underlineInc = false
            var strikeInc = false
            var codeInc = false
            var supInc = false

            val epubType = (attrs["epub:type"] ?: attrs["type"] ?: "").lowercase(Locale.ROOT)
            val className = (attrs["class"] ?: "").lowercase(Locale.ROOT)
            if (!inFootnote &&
                (localTag == "aside" || localTag == "div" || localTag == "section") &&
                (epubType.contains("footnote") || epubType.contains("endnote") || epubType.contains("rearnote") || className.contains("footnote"))
            ) {
                flushCurrentParagraph()
                inFootnote = true
                openedFootnote = true
                footnoteId = cleanId ?: "${footnotes.size + 1}"
                footnoteBuffer.setLength(0)
            } else {
                if (headingLevel != null && computed.hasDirectColor && computed.colorHex != null) {
                    headingInnerColorHex = computed.colorHex
                }

                when (localTag) {
                    "svg" -> {
                        svgDepth++
                        openedSVG = true
                    }

                    "h1", "h2", "h3", "h4", "h5", "h6" -> {
                        flushCurrentParagraph()
                        flushActiveListItemLeadIfNeeded()
                        headingLevel = localTag.last().digitToIntOrNull() ?: 1
                        headingBuffer.setLength(0)
                        headingStyle = computed
                        headingWrapperBox = if (computed.hasBoxDecoration) null else nearestBoxContainerStyle(excludingCurrent = false)
                        headingElementId = cleanId
                        headingInnerColorHex = null
                        openedHeading = true
                    }

                    "blockquote" -> {
                        flushCurrentParagraph()
                        flushActiveListItemLeadIfNeeded()
                        inBlockquote = true
                        openedBlockquote = true
                        blockquoteRuns.clear()
                        blockquoteStyle = computed
                        blockquoteElementId = cleanId
                    }

                    "pre" -> {
                        flushCurrentParagraph()
                        flushActiveListItemLeadIfNeeded()
                        inPre = true
                        openedPre = true
                        preLanguage = extractCodeLanguage(attrs)
                        preBuffer.setLength(0)
                        preElementId = cleanId
                    }

                    "code" -> {
                        if (inPre) {
                            if (preLanguage == null) preLanguage = extractCodeLanguage(attrs)
                        } else {
                            codeDepth++
                            codeInc = true
                        }
                    }

                    "ul", "ol" -> {
                        flushCurrentParagraph()
                        flushActiveListItemLeadIfNeeded()
                        val isOrdered = localTag == "ol"
                        val parentListNoMarker = listStack.lastOrNull()?.listStyleNone ?: false
                        val noMarker = computed.listStyleNone ?: parentListNoMarker
                        listStack.add(ActiveList(isOrdered, 0, noMarker))
                        openedList = true
                    }

                    "li" -> {
                        flushCurrentParagraph()
                        val ordered: Boolean
                        val itemIdx: Int
                        val nesting: Int
                        val listNoMarker: Boolean
                        if (listStack.isNotEmpty()) {
                            val top = listStack.last()
                            top.count++
                            ordered = top.ordered
                            itemIdx = top.count
                            nesting = max(0, listStack.size - 1)
                            listNoMarker = computed.listStyleNone ?: top.listStyleNone
                        } else {
                            ordered = false
                            itemIdx = 1
                            nesting = 0
                            listNoMarker = computed.listStyleNone ?: false
                        }
                        val wrapper = if (computed.hasBoxDecoration) null else nearestBoxContainerStyle(excludingCurrent = false)
                        listItemStack.add(
                            ActiveListItem(
                                ordered = ordered,
                                index = itemIdx,
                                nestingLevel = nesting,
                                listStyleNone = listNoMarker,
                                frameStyle = computed,
                                wrapperBoxStyle = wrapper,
                                elementId = cleanId
                            )
                        )
                        openedListItem = true
                    }

                    "hr" -> {
                        flushCurrentParagraph()
                        flushActiveListItemLeadIfNeeded()
                        appendBlock(ContentBlock.HorizontalRule, anchorIds = listOfNotNull(cleanId))
                    }

                    "br" -> {
                        when {
                            inPre -> preBuffer.append('\n')
                            inTableCell -> cellBuffer.append(' ')
                            inFootnote -> footnoteBuffer.append(' ')
                            headingLevel != null -> headingBuffer.append('\n')
                            else -> appendRunText("\n", preserveWhitespace = true)
                        }
                    }

                    "figure" -> {
                        flushCurrentParagraph()
                        inFigure = true
                        openedFigure = true
                        pendingFigureImage = null
                    }

                    "figcaption" -> {
                        if (inFigure) {
                            inFigCaption = true
                            openedFigCaption = true
                            figCaptionBuffer.setLength(0)
                        }
                    }

                    "img", "image" -> {
                        val src = attrs["src"]
                            ?: attrs["xlink:href"]
                            ?: attrs["href"]
                            ?: attrs["recindex"]?.let { "recindex:$it" }
                            ?: ""
                        val alt = attrs["alt"] ?: attrs["title"] ?: ""
                        if (firstImageSource == null && src.isNotEmpty()) {
                            firstImageSource = src
                        }
                        val imgData = imageResolver?.invoke(src, attrs)
                        if (imgData != null && imgData.isNotEmpty()) {
                            flushCurrentParagraph()
                            flushActiveListItemLeadIfNeeded()
                            if (inFigure) {
                                pendingFigureImage = PendingFigureImage(imgData, alt, cleanId)
                            } else {
                                appendBlock(
                                    ContentBlock.Image(data = imgData, alt = alt, caption = null),
                                    anchorIds = listOfNotNull(cleanId)
                                )
                            }
                        } else if (alt.isNotEmpty()) {
                            appendRunText("[$alt]")
                        }
                    }

                    "table" -> {
                        flushCurrentParagraph()
                        flushActiveListItemLeadIfNeeded()
                        inTable = true
                        openedTable = true
                        tableHeaders = mutableListOf()
                        tableRows.clear()
                        tableElementId = cleanId
                    }

                    "tr" -> {
                        if (inTable) {
                            currentRow = mutableListOf()
                            currentCellIsHeader = false
                        }
                    }

                    "th" -> {
                        if (inTable) {
                            inTableCell = true
                            openedTableCell = true
                            currentCellIsHeader = true
                            cellBuffer.setLength(0)
                        }
                    }

                    "td" -> {
                        if (inTable) {
                            inTableCell = true
                            openedTableCell = true
                            cellBuffer.setLength(0)
                        }
                    }

                    "b", "strong", "dt", "summary" -> {
                        if (isEffectiveBlock && !inTableCell && !inFootnote && !inBlockquote && listItemStack.isEmpty()) {
                            flushCurrentParagraph()
                            setParagraphOwner(localTag, computed, cleanId, isBlockLink = false)
                        }
                        boldDepth++
                        boldInc = true
                    }

                    "i", "em", "cite", "var" -> {
                        if (isEffectiveBlock && !inTableCell && !inFootnote && !inBlockquote && listItemStack.isEmpty()) {
                            flushCurrentParagraph()
                            setParagraphOwner(localTag, computed, cleanId, isBlockLink = false)
                        }
                        italicDepth++
                        italicInc = true
                    }

                    "u", "ins" -> {
                        underlineDepth++
                        underlineInc = true
                    }

                    "s", "del", "strike" -> {
                        strikeDepth++
                        strikeInc = true
                    }

                    "tt", "kbd", "samp" -> {
                        if (!inPre) {
                            codeDepth++
                            codeInc = true
                        }
                    }

                    "sup" -> {
                        supDepth++
                        supInc = true
                    }

                    "a" -> {
                        val safeHref = sanitizeHref(attrs["href"] ?: attrs["xlink:href"])
                        if (isEffectiveBlock && !inTableCell && !inFootnote && !inBlockquote && listItemStack.isEmpty() && headingLevel == null) {
                            flushCurrentParagraph()
                            setParagraphOwner("a", computed, cleanId, isBlockLink = safeHref != null)
                        } else if (listItemStack.isNotEmpty() && computed.hasBoxDecoration) {
                            val topItem = listItemStack.last()
                            if (!topItem.frameStyle.hasBoxDecoration && topItem.childBoxStyle == null) {
                                topItem.childBoxStyle = computed
                            }
                        }
                        if (safeHref != null) {
                            activeLinkHref = safeHref
                            if (epubType.contains("noteref") ||
                                className.contains("noteref") ||
                                className.contains("footnote") ||
                                (supDepth > 0 && safeHref.contains('#'))
                            ) {
                                val hashIdx = safeHref.indexOf('#')
                                activeFootnoteRef = if (hashIdx >= 0) safeHref.substring(hashIdx + 1) else safeHref
                            }
                        } else if (cleanId != null && currentParagraphElementId == null && currentRuns.isEmpty()) {
                            currentParagraphElementId = cleanId
                        }
                    }

                    "ruby" -> {
                        inRuby = true
                        openedRuby = true
                        rubyBaseBuffer.setLength(0)
                        rubyTextBuffer.setLength(0)
                    }

                    "rt" -> if (inRuby) inRT = true
                    "rp" -> if (inRuby) inRP = true

                    else -> {
                        if (isEffectiveBlock && !inTableCell && !inFootnote && !inBlockquote && listItemStack.isEmpty() && headingLevel == null) {
                            flushCurrentParagraph()
                            if (localTag != "html" && localTag != "body") {
                                setParagraphOwner(localTag, computed, cleanId, isBlockLink = false)
                            }
                        }
                    }
                }
            }

            elementStack.add(
                ElementFrame(
                    localTag = localTag,
                    domNode = domNode,
                    style = computed,
                    hiddenByCSS = false,
                    isEffectiveBlock = isEffectiveBlock,
                    elementId = cleanId,
                    openedHeading = openedHeading,
                    openedPre = openedPre,
                    openedBlockquote = openedBlockquote,
                    openedList = openedList,
                    openedListItem = openedListItem,
                    openedFootnote = openedFootnote,
                    openedTable = openedTable,
                    openedTableCell = openedTableCell,
                    openedFigure = openedFigure,
                    openedFigCaption = openedFigCaption,
                    openedSVG = openedSVG,
                    openedRuby = openedRuby,
                    prevLinkHref = prevLink,
                    prevFootnoteRef = prevFn,
                    boldInc = boldInc,
                    italicInc = italicInc,
                    underlineInc = underlineInc,
                    strikeInc = strikeInc,
                    codeInc = codeInc,
                    supInc = supInc
                )
            )
        }

        private fun setParagraphOwner(tag: String, style: CSSComputedStyle, elementId: String?, isBlockLink: Boolean) {
            currentParagraphOwnerTag = tag
            currentParagraphOwnerStyle = style
            currentParagraphWrapperBox = if (style.hasBoxDecoration) null else nearestBoxContainerStyle(excludingCurrent = false)
            currentParagraphElementId = elementId
            currentParagraphIsBlockLink = isBlockLink
        }

        private fun flushActiveListItemLeadIfNeeded() {
            if (listItemStack.isEmpty()) return
            val item = listItemStack.last()
            val trimmed = trimRuns(item.runs)
            if (trimmed.isEmpty()) return
            emitListItemBlock(item, trimmed)
            item.runs.clear()
            item.didFlushHeadingLine = true
        }

        private fun emitListItemBlock(item: ActiveListItem, runs: List<TextRun>) {
            val mergedStyle = mergeBoxFromWrapper(item.frameStyle, item.childBoxStyle ?: item.wrapperBoxStyle)
            val isPureInternalLink = isSingleInternalLinkRuns(runs)
            var vs = mergedStyle.toBlockVisualStyle(
                isLinkListItem = isPureInternalLink,
                listNestingLevel = if (item.nestingLevel > 0) item.nestingLevel else null,
                elementId = item.elementId,
                includeBoxDecorations = true
            )
            if (item.listStyleNone) {
                vs = vs.copy(suppressListMarker = true)
            }
            if (isPureInternalLink && vs.textIndentEm == null) {
                vs = vs.copy(textIndentEm = 0.0)
            }
            val anchors = buildList {
                item.elementId?.let { add(it) }
                runs.mapNotNullTo(this) { it.elementId }
            }
            appendBlock(
                ContentBlock.ListItem(ordered = item.ordered, index = item.index, runs = runs),
                visualStyle = vs,
                anchorIds = anchors
            )
        }

        // MARK: - Text Handling

        fun handleText(rawText: String) {
            if (ignoredDepth > 0 || hiddenDepth > 0) return
            if (inTitle) {
                titleBuffer.append(rawText)
                return
            }
            if (inHead) return

            if (inPre) {
                preBuffer.append(rawText)
                return
            }
            if (inRuby) {
                if (inRP) return
                if (inRT) rubyTextBuffer.append(rawText) else rubyBaseBuffer.append(rawText)
                return
            }
            if (inFigCaption) {
                figCaptionBuffer.append(rawText)
                return
            }
            if (inTableCell) {
                cellBuffer.append(rawText)
                return
            }
            if (inFootnote) {
                footnoteBuffer.append(rawText)
                return
            }
            if (headingLevel != null) {
                headingBuffer.append(rawText)
                return
            }

            if (currentRuns.isEmpty() && !inBlockquote && listItemStack.isEmpty() && currentParagraphOwnerStyle == null) {
                val owner = elementStack.lastOrNull { it.isEffectiveBlock && it.localTag != "html" && it.localTag != "body" }
                if (owner != null) {
                    currentParagraphOwnerTag = owner.localTag
                    currentParagraphOwnerStyle = owner.style
                    currentParagraphWrapperBox = if (owner.style.hasBoxDecoration) null else nearestBoxContainerStyle(excludingCurrent = true)
                    currentParagraphElementId = owner.elementId
                }
            }

            appendRunText(rawText)
        }

        // MARK: - Tag End

        fun handleEndTag(rawName: String) {
            val tag = rawName.lowercase(Locale.ROOT)
            val localTag = tag.substringAfterLast(':')

            if (ignoredDepth > 0) {
                if (localTag in IGNORED_SUBTREE_TAGS ||
                    (svgDepth > 0 && (localTag == "title" || localTag == "desc" || localTag == "defs" || localTag == "metadata"))
                ) {
                    ignoredDepth--
                }
                return
            }

            if (localTag == "title" && inTitle) {
                inTitle = false
                val cleaned = titleBuffer.toString().trim()
                if (cleaned.isNotEmpty()) title = cleaned
                return
            }
            if (localTag == "head") {
                inHead = false
                return
            }
            if (inHead) return

            if (localTag == "rt") {
                inRT = false
            } else if (localTag == "rp") {
                inRP = false
            }

            val matchIdx = findMatchingFrameIndex(localTag) ?: return
            while (elementStack.size > matchIdx) {
                val frame = elementStack.removeAt(elementStack.lastIndex)
                closeFrame(frame)
            }
        }

        private fun findMatchingFrameIndex(localTag: String): Int? {
            val lowerBound = max(0, elementStack.size - 8)
            for (idx in elementStack.lastIndex downTo lowerBound) {
                if (elementStack[idx].localTag == localTag) return idx
            }
            return null
        }

        private fun closeFrame(frame: ElementFrame) {
            if (frame.hiddenByCSS) {
                hiddenDepth = max(0, hiddenDepth - 1)
                return
            }
            if (hiddenDepth > 0) return

            if (frame.openedSVG) {
                svgDepth = max(0, svgDepth - 1)
            }

            if (frame.openedFootnote) {
                val text = normalizeInlineWhitespace(footnoteBuffer.toString()).trim()
                if (text.isNotEmpty()) {
                    footnotes[footnoteId] = text
                    appendBlock(ContentBlock.Footnote(id = footnoteId, text = text), anchorIds = listOf(footnoteId))
                }
                inFootnote = false
                footnoteId = ""
                footnoteBuffer.setLength(0)
                return
            }

            when {
                frame.openedHeading && headingLevel != null -> {
                    val level = headingLevel!!
                    val cleanedLines = headingBuffer.toString()
                        .split('\n')
                        .map { normalizeInlineWhitespace(it).trim() }
                        .filter { it.isNotEmpty() }
                    val text = cleanedLines.joinToString("\n")
                    if (text.isNotEmpty()) {
                        val merged = mergeBoxFromWrapper(headingStyle ?: frame.style, headingWrapperBox).copy()
                        if (!merged.hasDirectColor && headingInnerColorHex != null) {
                            merged.colorHex = headingInnerColorHex
                        }
                        val vs = merged.toBlockVisualStyle(
                            isHeading = true,
                            elementId = headingElementId,
                            includeBoxDecorations = true
                        )
                        appendBlock(
                            ContentBlock.Heading(level = level, text = text),
                            visualStyle = vs,
                            anchorIds = listOfNotNull(headingElementId)
                        )
                    }
                    headingLevel = null
                    headingBuffer.setLength(0)
                    headingStyle = null
                    headingWrapperBox = null
                    headingElementId = null
                    headingInnerColorHex = null
                }

                frame.openedBlockquote -> {
                    val trimmed = trimRuns(blockquoteRuns)
                    if (trimmed.isNotEmpty()) {
                        val st = blockquoteStyle ?: frame.style
                        val vs = st.toBlockVisualStyle(elementId = blockquoteElementId, includeBoxDecorations = true)
                        val anchors = buildList {
                            blockquoteElementId?.let { add(it) }
                            trimmed.mapNotNullTo(this) { it.elementId }
                        }
                        appendBlock(ContentBlock.Blockquote(runs = trimmed), visualStyle = vs, anchorIds = anchors)
                    }
                    inBlockquote = false
                    blockquoteRuns.clear()
                    blockquoteStyle = null
                    blockquoteElementId = null
                }

                frame.openedPre -> {
                    val code = preBuffer.toString().trim('\n', '\r')
                    if (code.isNotEmpty()) {
                        appendBlock(
                            ContentBlock.CodeBlock(language = preLanguage, code = code),
                            anchorIds = listOfNotNull(preElementId)
                        )
                    }
                    inPre = false
                    preLanguage = null
                    preBuffer.setLength(0)
                    preElementId = null
                }

                frame.openedList -> {
                    if (listStack.isNotEmpty()) listStack.removeAt(listStack.lastIndex)
                }

                frame.openedListItem -> {
                    if (listItemStack.isNotEmpty()) {
                        val item = listItemStack.removeAt(listItemStack.lastIndex)
                        val trimmed = trimRuns(item.runs)
                        if (trimmed.isNotEmpty()) {
                            emitListItemBlock(item, trimmed)
                        }
                    }
                }

                frame.openedFigCaption -> {
                    inFigCaption = false
                }

                frame.openedFigure -> {
                    pendingFigureImage?.let { img ->
                        val caption = normalizeInlineWhitespace(figCaptionBuffer.toString()).trim()
                        appendBlock(
                            ContentBlock.Image(data = img.data, alt = img.alt, caption = caption.ifEmpty { null }),
                            anchorIds = listOfNotNull(img.elementId)
                        )
                    }
                    inFigure = false
                    inFigCaption = false
                    pendingFigureImage = null
                    figCaptionBuffer.setLength(0)
                }

                frame.openedTableCell -> {
                    if (inTableCell) {
                        val text = normalizeInlineWhitespace(cellBuffer.toString()).trim()
                        currentRow.add(text)
                        inTableCell = false
                        cellBuffer.setLength(0)
                    }
                }

                frame.localTag == "tr" -> {
                    if (inTable && currentRow.isNotEmpty()) {
                        if (currentCellIsHeader && tableHeaders.isEmpty()) {
                            tableHeaders = currentRow.toMutableList()
                        } else {
                            tableRows.add(currentRow.toList())
                        }
                        currentRow = mutableListOf()
                    }
                }

                frame.openedTable -> {
                    if (inTable && (tableHeaders.isNotEmpty() || tableRows.isNotEmpty())) {
                        appendBlock(
                            ContentBlock.Table(headers = tableHeaders.toList(), rows = tableRows.toList()),
                            anchorIds = listOfNotNull(tableElementId)
                        )
                    }
                    inTable = false
                    tableHeaders = mutableListOf()
                    tableRows.clear()
                    tableElementId = null
                }

                frame.openedRuby -> {
                    val base = rubyBaseBuffer.toString().trim()
                    val rt = rubyTextBuffer.toString().trim()
                    if (base.isNotEmpty()) {
                        val st = frame.style
                        val run = TextRun(
                            text = base,
                            isBold = boldDepth > 0 || (st.fontWeight ?: 400) >= 600,
                            isItalic = italicDepth > 0 || st.fontStyleItalic == true,
                            isUnderline = underlineDepth > 0 || st.textDecoration == CSSTextDecoration.UNDERLINE || st.textDecoration == CSSTextDecoration.UNDERLINE_AND_LINE_THROUGH,
                            isStrikethrough = strikeDepth > 0 || st.textDecoration == CSSTextDecoration.LINE_THROUGH || st.textDecoration == CSSTextDecoration.UNDERLINE_AND_LINE_THROUGH,
                            isCode = codeDepth > 0,
                            linkHref = activeLinkHref,
                            rubyBase = base,
                            rubyText = rt.ifEmpty { null },
                            footnoteRef = activeFootnoteRef,
                            colorHex = st.colorHex,
                            textDecorationNone = if (st.textDecoration == CSSTextDecoration.PLAIN) true else null,
                            elementId = frame.elementId
                        )
                        appendRun(run)
                    }
                    inRuby = false
                    inRT = false
                    inRP = false
                    rubyBaseBuffer.setLength(0)
                    rubyTextBuffer.setLength(0)
                }

                frame.isEffectiveBlock -> {
                    if (!inTableCell && !inFootnote && !inBlockquote && listItemStack.isEmpty() && headingLevel == null) {
                        flushCurrentParagraph()
                    } else if (inBlockquote && (frame.localTag == "p" || frame.localTag == "div") && blockquoteRuns.isNotEmpty()) {
                        blockquoteRuns.add(TextRun(text = "\n"))
                    }
                }
            }

            if (frame.boldInc) boldDepth = max(0, boldDepth - 1)
            if (frame.italicInc) italicDepth = max(0, italicDepth - 1)
            if (frame.underlineInc) underlineDepth = max(0, underlineDepth - 1)
            if (frame.strikeInc) strikeDepth = max(0, strikeDepth - 1)
            if (frame.codeInc) codeDepth = max(0, codeDepth - 1)
            if (frame.supInc) supDepth = max(0, supDepth - 1)
            if (frame.localTag == "a") {
                activeLinkHref = frame.prevLinkHref
                activeFootnoteRef = frame.prevFootnoteRef
            }
        }

        // MARK: - Build Final Result

        fun buildResult(): ParsedHTMLDocument {
            flushCurrentParagraph()
            if (inBlockquote) {
                val trimmed = trimRuns(blockquoteRuns)
                if (trimmed.isNotEmpty()) {
                    val vs = blockquoteStyle?.toBlockVisualStyle(elementId = blockquoteElementId, includeBoxDecorations = true)
                    appendBlock(ContentBlock.Blockquote(runs = trimmed), visualStyle = vs)
                }
            }
            while (listItemStack.isNotEmpty()) {
                val item = listItemStack.removeAt(listItemStack.lastIndex)
                val trimmed = trimRuns(item.runs)
                if (trimmed.isNotEmpty()) {
                    emitListItemBlock(item, trimmed)
                }
            }
            headingLevel?.let { level ->
                val text = normalizeInlineWhitespace(headingBuffer.toString()).trim()
                if (text.isNotEmpty()) {
                    val vs = headingStyle?.toBlockVisualStyle(isHeading = true, elementId = headingElementId, includeBoxDecorations = true)
                    appendBlock(ContentBlock.Heading(level = level, text = text), visualStyle = vs)
                }
            }
            if (inPre) {
                val code = preBuffer.toString().trim('\n', '\r')
                if (code.isNotEmpty()) {
                    appendBlock(ContentBlock.CodeBlock(language = preLanguage, code = code))
                }
            }

            val plainText = blocks
                .map { it.plainText }
                .filter { it.trim().isNotEmpty() }
                .joinToString("\n")

            return ParsedHTMLDocument(
                title = title,
                blocks = blocks.toList(),
                footnotes = footnotes.toMap(),
                plainText = plainText,
                firstImageSource = firstImageSource,
                blockStyles = blockStyles.toMap(),
                anchorBlockIndices = anchorBlockIndices.toMap(),
                fontFaces = cssEngine.fontFaces
            )
        }

        // MARK: - Run Accumulation & Paragraph Flushing

        private fun appendRunText(text: String, preserveWhitespace: Boolean = false) {
            val normalized = normalizeInlineWhitespace(text, preserveNewlines = preserveWhitespace)
            if (normalized.isEmpty()) return

            val st = currentEffectiveStyle()
            val cssBold = (st.fontWeight ?: 400) >= 600
            val cssItalic = st.fontStyleItalic == true
            val cssUnderline = st.textDecoration == CSSTextDecoration.UNDERLINE || st.textDecoration == CSSTextDecoration.UNDERLINE_AND_LINE_THROUGH
            val cssStrike = st.textDecoration == CSSTextDecoration.LINE_THROUGH || st.textDecoration == CSSTextDecoration.UNDERLINE_AND_LINE_THROUGH
            val cssDecoNone = if (st.textDecoration == CSSTextDecoration.PLAIN) true else null
            val cssScale = if (st.hasExplicitFontSize && abs(st.fontSizeEm - 1.0) > 0.03) st.fontSizeEm else null
            val inlineBgHex = if (elementStack.lastOrNull()?.isEffectiveBlock == false) st.backgroundColorHex else null

            val run = TextRun(
                text = normalized,
                isBold = boldDepth > 0 || cssBold,
                isItalic = italicDepth > 0 || cssItalic,
                isUnderline = (underlineDepth > 0 || cssUnderline) && (cssDecoNone != true),
                isStrikethrough = strikeDepth > 0 || cssStrike,
                isCode = codeDepth > 0,
                linkHref = activeLinkHref,
                footnoteRef = activeFootnoteRef,
                colorHex = st.colorHex,
                textDecorationNone = cssDecoNone,
                fontSizeScale = cssScale,
                fontWeight = st.fontWeight,
                backgroundColorHex = inlineBgHex,
                elementId = currentAnchorIdForRun()
            )
            appendRun(run)
        }

        private fun appendRun(run: TextRun) {
            when {
                inBlockquote -> mergeOrAppend(run, blockquoteRuns)
                listItemStack.isNotEmpty() -> mergeOrAppend(run, listItemStack.last().runs)
                else -> mergeOrAppend(run, currentRuns)
            }
        }

        private fun mergeOrAppend(run: TextRun, target: MutableList<TextRun>) {
            val last = target.lastOrNull()
            if (last != null &&
                last.isBold == run.isBold &&
                last.isItalic == run.isItalic &&
                last.isUnderline == run.isUnderline &&
                last.isStrikethrough == run.isStrikethrough &&
                last.isCode == run.isCode &&
                last.linkHref == run.linkHref &&
                last.rubyBase == null && run.rubyBase == null &&
                last.footnoteRef == run.footnoteRef &&
                last.colorHex == run.colorHex &&
                last.textDecorationNone == run.textDecorationNone &&
                last.fontSizeScale == run.fontSizeScale &&
                last.fontWeight == run.fontWeight &&
                last.backgroundColorHex == run.backgroundColorHex &&
                last.elementId == run.elementId
            ) {
                target[target.lastIndex] = last.copy(text = last.text + run.text)
            } else {
                target.add(run)
            }
        }

        private fun flushCurrentParagraph() {
            val runsSnapshot = currentRuns.toList()
            val ownerStyleSnapshot = currentParagraphOwnerStyle
            val wrapperBoxSnapshot = currentParagraphWrapperBox
            val ownerTagSnapshot = currentParagraphOwnerTag
            val elementIdSnapshot = currentParagraphElementId
            val isBlockLinkSnapshot = currentParagraphIsBlockLink

            currentRuns.clear()
            currentParagraphOwnerStyle = null
            currentParagraphWrapperBox = null
            currentParagraphOwnerTag = null
            currentParagraphElementId = null
            currentParagraphIsBlockLink = false

            val hadLeadingManualIndent = hasLeadingIdeographicOrEmIndent(runsSnapshot)
            val trimmed = trimRuns(runsSnapshot)
            if (trimmed.isEmpty()) return

            val includeBox = ownerTagSnapshot != null && ownerTagSnapshot != "html" && ownerTagSnapshot != "body"
            val ownerStyle = mergeBoxFromWrapper(ownerStyleSnapshot ?: CSSComputedStyle(), wrapperBoxSnapshot)

            // Safety net for EPUB TOC / link-list blocks whose CSS didn't specify `display: block` on `<a>`
            if (!isBlockLinkSnapshot) {
                val splitItems = splitConsecutiveLinkListIfNeeded(trimmed)
                if (splitItems != null) {
                    splitItems.forEachIndexed { itemIdx, itemRun ->
                        var vs = ownerStyle.toBlockVisualStyle(
                            isLinkListItem = true,
                            elementId = itemRun.elementId ?: if (itemIdx == 0) elementIdSnapshot else null,
                            includeBoxDecorations = includeBox
                        )
                        if (vs.textIndentEm == null) vs = vs.copy(textIndentEm = 0.0)
                        val anchors = listOfNotNull(itemRun.elementId, if (itemIdx == 0) elementIdSnapshot else null)
                        appendBlock(ContentBlock.Paragraph(runs = listOf(itemRun)), visualStyle = vs, anchorIds = anchors)
                    }
                    return
                }
            }

            val isPureInternalLink = isBlockLinkSnapshot || isSingleInternalLinkRuns(trimmed)
            var vs = ownerStyle.toBlockVisualStyle(
                isLinkListItem = isPureInternalLink,
                elementId = elementIdSnapshot,
                includeBoxDecorations = includeBox
            )

            when (ownerTagSnapshot) {
                "dt", "summary" -> {
                    vs = vs.copy(
                        textIndentEm = vs.textIndentEm ?: 0.0,
                        marginBottom = vs.marginBottom ?: 0.25
                    )
                }
                "dd" -> {
                    vs = vs.copy(
                        textIndentEm = vs.textIndentEm ?: 0.0,
                        marginLeft = vs.marginLeft ?: 1.5
                    )
                }
                "center" -> {
                    vs = vs.copy(
                        textAlign = vs.textAlign ?: BlockTextAlignment.CENTER,
                        textIndentEm = vs.textIndentEm ?: 0.0
                    )
                }
            }
            if (isPureInternalLink && vs.textIndentEm == null) {
                vs = vs.copy(textIndentEm = 0.0)
            }

            // CRITICAL EasyPub Fix:
            // EasyPub & similar Chinese EPUBs indent body paragraphs via literal leading full-width
            // ideographic/em spaces (`\u3000\u3000...`) paired with `.a { text-indent: 0em; }`.
            // `trimRuns` strips those literal spaces (preventing double-indent and keeping copy/TTS/search clean),
            // so when a normal body paragraph had leading manual indent stripped while CSS specified `text-indent: 0`,
            // clear `vs.textIndentEm` so ChapterDocumentBuilder applies the reader's `style.indent` (default 2em).
            if (hadLeadingManualIndent &&
                !isPureInternalLink &&
                ownerTagSnapshot != "dt" &&
                ownerTagSnapshot != "dd" &&
                ownerTagSnapshot != "summary" &&
                ownerTagSnapshot != "center" &&
                vs.textAlign != BlockTextAlignment.CENTER &&
                vs.textAlign != BlockTextAlignment.RIGHT &&
                vs.textIndentEm != null &&
                abs(vs.textIndentEm!!) < 0.01
            ) {
                vs = vs.copy(textIndentEm = null)
            }

            val anchors = buildList {
                elementIdSnapshot?.let { add(it) }
                trimmed.mapNotNullTo(this) { it.elementId }
            }
            appendBlock(ContentBlock.Paragraph(runs = trimmed), visualStyle = vs, anchorIds = anchors)
        }

        private fun mergeBoxFromWrapper(base: CSSComputedStyle, wrapper: CSSComputedStyle?): CSSComputedStyle {
            if (wrapper == null || base.hasBoxDecoration || !wrapper.hasBoxDecoration) return base
            return base.copy(
                backgroundColorHex = wrapper.backgroundColorHex,
                borderLeftColorHex = wrapper.borderLeftColorHex,
                borderLeftWidthPt = wrapper.borderLeftWidthPt,
                borderLeftStyle = wrapper.borderLeftStyle,
                borderRightColorHex = wrapper.borderRightColorHex,
                borderRightWidthPt = wrapper.borderRightWidthPt,
                borderRightStyle = wrapper.borderRightStyle,
                borderTopColorHex = wrapper.borderTopColorHex,
                borderTopWidthPt = wrapper.borderTopWidthPt,
                borderTopStyle = wrapper.borderTopStyle,
                borderBottomColorHex = wrapper.borderBottomColorHex,
                borderBottomWidthPt = wrapper.borderBottomWidthPt,
                borderBottomStyle = wrapper.borderBottomStyle,
                paddingTopEm = base.paddingTopEm ?: wrapper.paddingTopEm,
                paddingBottomEm = base.paddingBottomEm ?: wrapper.paddingBottomEm,
                paddingLeftEm = base.paddingLeftEm ?: wrapper.paddingLeftEm,
                paddingRightEm = base.paddingRightEm ?: wrapper.paddingRightEm
            )
        }

        private fun isInternalChapterHref(href: String?): Boolean {
            if (href.isNullOrEmpty()) return false
            val lower = href.lowercase(Locale.ROOT)
            return !(lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:") || lower.startsWith("tel:"))
        }

        private fun isSingleInternalLinkRuns(runs: List<TextRun>): Boolean {
            var linkCount = 0
            val distinctHrefs = HashSet<String>()
            for (run in runs) {
                if (run.text.trim().isEmpty()) continue
                val href = run.linkHref
                if (run.footnoteRef != null || !isInternalChapterHref(href) || href == null) return false
                linkCount++
                distinctHrefs.add(href)
            }
            return linkCount >= 1 && distinctHrefs.size == 1
        }

        private fun splitConsecutiveLinkListIfNeeded(runs: List<TextRun>): List<TextRun>? {
            val linkRuns = mutableListOf<TextRun>()
            val distinctHrefs = HashSet<String>()
            for (run in runs) {
                val trimmedText = run.text.trim()
                if (trimmedText.isEmpty()) continue
                val href = run.linkHref
                if (run.footnoteRef == null && isInternalChapterHref(href) && href != null) {
                    linkRuns.add(run.copy(text = trimmedText))
                    distinctHrefs.add(href)
                } else {
                    return null
                }
            }
            return if (linkRuns.size >= 3 && distinctHrefs.size >= 2) linkRuns else null
        }

        private fun hasLeadingIdeographicOrEmIndent(runs: List<TextRun>): Boolean {
            var nbspCount = 0
            for (run in runs) {
                val text = run.text
                var idx = 0
                while (idx < text.length) {
                    val cp = text.codePointAt(idx)
                    when (cp) {
                        0x3000, 0x2003, 0x2002 -> return true
                        0x00A0 -> {
                            nbspCount++
                            if (nbspCount >= 2) return true
                        }
                        0x0020, 0x0009, 0x000A, 0x000D, 0xFEFF -> { /* continue */ }
                        else -> return false
                    }
                    idx += Character.charCount(cp)
                }
            }
            return false
        }

        private fun isTrimmableCodePoint(cp: Int): Boolean =
            Character.isWhitespace(cp) ||
                Character.isSpaceChar(cp) ||
                cp == 0x00A0 ||
                cp == 0xFEFF ||
                cp == 0x3000 ||
                cp == 0x2002 ||
                cp == 0x2003 ||
                cp == 0x2009

        private fun trimLeading(text: String): String {
            var idx = 0
            while (idx < text.length) {
                val cp = text.codePointAt(idx)
                if (!isTrimmableCodePoint(cp)) break
                idx += Character.charCount(cp)
            }
            return if (idx == 0) text else text.substring(idx)
        }

        private fun trimTrailing(text: String): String {
            var end = text.length
            while (end > 0) {
                val cp = text.codePointBefore(end)
                if (!isTrimmableCodePoint(cp)) break
                end -= Character.charCount(cp)
            }
            return if (end == text.length) text else text.substring(0, end)
        }

        private fun trimRuns(runs: List<TextRun>): List<TextRun> {
            val copy = runs.toMutableList()
            while (copy.isNotEmpty()) {
                val stripped = trimLeading(copy[0].text)
                if (stripped.isEmpty()) {
                    copy.removeAt(0)
                } else {
                    copy[0] = copy[0].copy(text = stripped)
                    break
                }
            }
            while (copy.isNotEmpty()) {
                val lastIdx = copy.lastIndex
                val stripped = trimTrailing(copy[lastIdx].text)
                if (stripped.isEmpty()) {
                    copy.removeAt(lastIdx)
                } else {
                    copy[lastIdx] = copy[lastIdx].copy(text = stripped)
                    break
                }
            }
            return copy
        }
    }

    // MARK: - Pure-Kotlin Fault-Tolerant HTML Tokenizer Fallback

    private fun parseWithHTMLTokenizer(
        rawHTML: String,
        cssEngine: CSSStyleEngine,
        imageResolver: HTMLImageResolver?
    ): ParsedHTMLDocument {
        var html = STRIP_SCRIPT_STYLE_NOSCRIPT_REGEX.replace(rawHTML, "")
        html = UNCLOSED_SCRIPT_STYLE_REGEX.replace(html, "")

        val acc = BlockAccumulator(cssEngine, imageResolver)
        val n = html.length
        var i = 0

        fun isTagStartChar(c: Char): Boolean =
            (c in 'A'..'Z') || (c in 'a'..'z') || c == '/' || c == '!' || c == '?'

        while (i < n) {
            if (html[i] == '<') {
                if (i + 1 >= n || !isTagStartChar(html[i + 1])) {
                    acc.handleText("<")
                    i++
                    continue
                }

                // Comment <!-- ... -->
                if (i + 3 < n && html[i + 1] == '!' && html[i + 2] == '-' && html[i + 3] == '-') {
                    i += 4
                    while (i + 2 < n && !(html[i] == '-' && html[i + 1] == '-' && html[i + 2] == '>')) i++
                    i = min(n, i + 3)
                    continue
                }
                // CDATA <![CDATA[ ... ]]>
                if (i + 8 < n && html.regionMatches(i, "<![CDATA[", 0, 9)) {
                    val start = i + 9
                    i = start
                    while (i + 2 < n && !(html[i] == ']' && html[i + 1] == ']' && html[i + 2] == '>')) i++
                    acc.handleText(html.substring(start, i))
                    i = min(n, i + 3)
                    continue
                }
                // Processing instruction or declaration <?...?> / <!DOCTYPE ...>
                if (html[i + 1] == '!' || html[i + 1] == '?') {
                    while (i < n && html[i] != '>') i++
                    i = min(n, i + 1)
                    continue
                }

                // Closing tag </tag>
                if (html[i + 1] == '/') {
                    i += 2
                    val nameStart = i
                    while (i < n && html[i] != '>' && html[i] != ' ' && html[i] != '\t' && html[i] != '\n' && html[i] != '\r') {
                        i++
                    }
                    val tagName = html.substring(nameStart, i)
                    while (i < n && html[i] != '>') i++
                    if (i < n) i++
                    if (tagName.isNotEmpty()) acc.handleEndTag(tagName)
                    continue
                }

                // Opening tag <tag attr="val" ...>
                i++
                val nameStart = i
                while (i < n && html[i] != '>' && html[i] != '/' && html[i] != ' ' && html[i] != '\t' && html[i] != '\n' && html[i] != '\r') {
                    i++
                }
                val tagName = html.substring(nameStart, i)
                val attrs = LinkedHashMap<String, String>()
                var selfClosing = false

                while (i < n && html[i] != '>') {
                    while (i < n && (html[i] == ' ' || html[i] == '\t' || html[i] == '\n' || html[i] == '\r')) i++
                    if (i >= n || html[i] == '>') break
                    if (html[i] == '/') {
                        selfClosing = true
                        i++
                        continue
                    }
                    val aStart = i
                    while (i < n && html[i] != '=' && html[i] != '>' && html[i] != '/' &&
                        html[i] != ' ' && html[i] != '\t' && html[i] != '\n' && html[i] != '\r'
                    ) {
                        i++
                    }
                    val attrName = html.substring(aStart, i).lowercase(Locale.ROOT)
                    while (i < n && (html[i] == ' ' || html[i] == '\t' || html[i] == '\n' || html[i] == '\r')) i++
                    var attrVal = ""
                    if (i < n && html[i] == '=') {
                        i++
                        while (i < n && (html[i] == ' ' || html[i] == '\t' || html[i] == '\n' || html[i] == '\r')) i++
                        if (i < n && (html[i] == '"' || html[i] == '\'')) {
                            val q = html[i]
                            i++
                            val vStart = i
                            while (i < n && html[i] != q) i++
                            attrVal = decodeHTMLEntities(html.substring(vStart, i))
                            if (i < n) i++
                        } else {
                            val vStart = i
                            while (i < n && html[i] != '>' && html[i] != ' ' && html[i] != '\t' && html[i] != '\n' && html[i] != '\r') {
                                i++
                            }
                            attrVal = decodeHTMLEntities(html.substring(vStart, i))
                        }
                    }
                    if (attrName.isNotEmpty()) {
                        attrs[attrName] = attrVal
                    }
                }
                if (i < n && html[i] == '>') i++

                if (tagName.isNotEmpty()) {
                    val lower = tagName.lowercase(Locale.ROOT)
                    acc.handleStartTag(lower, attrs)
                    if (selfClosing || lower in VOID_TAGS || lower == "image") {
                        acc.handleEndTag(lower)
                    }
                }
            } else {
                val textStart = i
                while (i < n && html[i] != '<') i++
                val raw = html.substring(textStart, i)
                acc.handleText(decodeHTMLEntities(raw))
            }
        }

        return acc.buildResult()
    }

    // MARK: - Regexes & Named Entities

    private val DECLARED_ENCODING_PATTERNS = listOf(
        Regex("""<\?xml[^>]*encoding\s*=\s*['"]([^'"]+)['"]""", RegexOption.IGNORE_CASE),
        Regex("""<meta[^>]*charset\s*=\s*['"]?\s*([A-Za-z0-9._-]+)""", RegexOption.IGNORE_CASE)
    )
    private val HTML_COMMENT_REGEX = Regex("""<!--[\s\S]*?-->""")
    private val SCRIPT_TAG_REGEX = Regex("""<script\b[^>]*>[\s\S]*?</script>""", RegexOption.IGNORE_CASE)
    private val LINK_OR_STYLE_REGEX = Regex("""<link\b([^>]*)/?>|<style\b[^>]*>([\s\S]*?)</style>""", RegexOption.IGNORE_CASE)
    private val LIGHTWEIGHT_ATTR_REGEX = Regex("""([A-Za-z0-9_:-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=<>`]+))""")
    private val DOCTYPE_REGEX = Regex("""<!DOCTYPE[^>]*>""", RegexOption.IGNORE_CASE)
    private val STRIP_SCRIPT_STYLE_NOSCRIPT_REGEX = Regex("""<(script|style|noscript)\b[^>]*>[\s\S]*?</\1>""", RegexOption.IGNORE_CASE)
    private val UNCLOSED_SCRIPT_STYLE_REGEX = Regex("""<(script|style)\b[^>]*>[\s\S]*$""", RegexOption.IGNORE_CASE)

    private val NAMED_ENTITIES: Map<String, String> = mapOf(
        "amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'",
        "nbsp" to "\u00A0", "ensp" to "\u2002", "emsp" to "\u2003", "thinsp" to "\u2009",
        "ndash" to "–", "mdash" to "—", "hellip" to "…", "bull" to "•", "middot" to "·",
        "lsquo" to "‘", "rsquo" to "’", "ldquo" to "“", "rdquo" to "”", "laquo" to "«", "raquo" to "»",
        "copy" to "©", "reg" to "®", "trade" to "™", "sect" to "§", "para" to "¶", "deg" to "°",
        "plusmn" to "±", "times" to "×", "divide" to "÷", "frac12" to "½", "frac14" to "¼", "frac34" to "¾",
        "euro" to "€", "pound" to "£", "yen" to "¥", "cent" to "¢",
        "larr" to "←", "uarr" to "↑", "rarr" to "→", "darr" to "↓", "harr" to "↔",
        "Agrave" to "À", "Aacute" to "Á", "Acirc" to "Â", "Atilde" to "Ã", "Auml" to "Ä", "Aring" to "Å", "AElig" to "Æ",
        "Ccedil" to "Ç", "Egrave" to "È", "Eacute" to "É", "Ecirc" to "Ê", "Euml" to "Ë",
        "Igrave" to "Ì", "Iacute" to "Í", "Icirc" to "Î", "Iuml" to "Ï", "Ntilde" to "Ñ",
        "Ograve" to "Ò", "Oacute" to "Ó", "Ocirc" to "Ô", "Otilde" to "Õ", "Ouml" to "Ö", "Oslash" to "Ø",
        "Ugrave" to "Ù", "Uacute" to "Ú", "Ucirc" to "Û", "Uuml" to "Ü", "szlig" to "ß",
        "agrave" to "à", "aacute" to "á", "acirc" to "â", "atilde" to "ã", "auml" to "ä", "aring" to "å", "aelig" to "æ",
        "ccedil" to "ç", "egrave" to "è", "eacute" to "é", "ecirc" to "ê", "euml" to "ë",
        "igrave" to "ì", "iacute" to "í", "icirc" to "î", "iuml" to "ï", "ntilde" to "ñ",
        "ograve" to "ò", "oacute" to "ó", "ocirc" to "ô", "otilde" to "õ", "ouml" to "ö", "oslash" to "ø",
        "ugrave" to "ù", "uacute" to "ú", "ucirc" to "û", "uuml" to "ü", "yuml" to "ÿ", "oelig" to "œ", "OElig" to "Œ"
    )
}
