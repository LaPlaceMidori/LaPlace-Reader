package com.laplacereader.engine.parser

import com.laplacereader.engine.model.BlockTextAlignment
import com.laplacereader.engine.model.BlockVisualStyle
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// MARK: - CSS Models

enum class CSSDisplay(val rawValue: String) {
    BLOCK("block"),
    INLINE("inline"),
    INLINE_BLOCK("inline-block"),
    LIST_ITEM("list-item"),
    TABLE("table"),
    TABLE_ROW("table-row"),
    TABLE_CELL("table-cell"),
    HIDDEN("none")
}

enum class CSSHorizontalAlign(val rawValue: String) {
    LEFT("left"),
    CENTER("center"),
    RIGHT("right"),
    JUSTIFY("justify")
}

enum class CSSTextDecoration(val rawValue: String) {
    PLAIN("none"),
    UNDERLINE("underline"),
    LINE_THROUGH("line-through"),
    UNDERLINE_AND_LINE_THROUGH("underline line-through")
}

data class CSSFontFaceRule(
    val fontFamily: String,
    val srcURL: String,
    val fontWeight: String? = null,
    val fontStyle: String? = null
)

data class CSSDOMNode(
    val tag: String,
    val id: String? = null,
    val classes: List<String> = emptyList(),
    val attributes: Map<String, String> = emptyMap(),
    val childIndex: Int = 0,
    val previousSiblingTag: String? = null,
    val previousSiblingClasses: List<String> = emptyList()
) {
    val normalizedTag: String = tag.lowercase(Locale.ROOT)
    val normalizedPrevSiblingTag: String? = previousSiblingTag?.lowercase(Locale.ROOT)
}

data class CSSComputedStyle(
    // Non-inherited box & layout properties
    var display: CSSDisplay? = null,
    var backgroundColorHex: String? = null,
    var borderLeftColorHex: String? = null,
    var borderLeftWidthPt: Double? = null,
    var borderLeftStyle: String? = null,
    var borderRightColorHex: String? = null,
    var borderRightWidthPt: Double? = null,
    var borderRightStyle: String? = null,
    var borderTopColorHex: String? = null,
    var borderTopWidthPt: Double? = null,
    var borderTopStyle: String? = null,
    var borderBottomColorHex: String? = null,
    var borderBottomWidthPt: Double? = null,
    var borderBottomStyle: String? = null,
    var marginTopEm: Double? = null,
    var marginBottomEm: Double? = null,
    var marginLeftEm: Double? = null,
    var marginRightEm: Double? = null,
    var paddingTopEm: Double? = null,
    var paddingBottomEm: Double? = null,
    var paddingLeftEm: Double? = null,
    var paddingRightEm: Double? = null,
    var pageBreakBefore: Boolean = false,

    // Inherited typography & text properties
    var visibilityHidden: Boolean = false,
    var colorHex: String? = null,
    var hasDirectColor: Boolean = false,
    var textAlign: CSSHorizontalAlign? = null,
    var fontSizeEm: Double = 1.0,
    var hasExplicitFontSize: Boolean = false,
    var fontWeight: Int? = null,
    var fontStyleItalic: Boolean? = null,
    var textDecoration: CSSTextDecoration? = null,
    var textIndentEm: Double? = null,
    var lineHeight: Double? = null,
    var letterSpacingEm: Double? = null,
    var writingMode: String? = null,
    var listStyleNone: Boolean? = null
) {
    val uniformBorderColorHex: String?
        get() {
            val l = borderLeftColorHex ?: return null
            if (l != borderRightColorHex || l != borderTopColorHex || l != borderBottomColorHex) return null
            val lw = borderLeftWidthPt ?: return null
            if (lw <= 0.0 || lw != borderRightWidthPt || lw != borderTopWidthPt || lw != borderBottomWidthPt) return null
            return l
        }

    val uniformBorderWidthPt: Double?
        get() = if (uniformBorderColorHex != null) borderLeftWidthPt else null

    val uniformBorderStyle: String?
        get() {
            if (uniformBorderColorHex == null) return null
            val ls = borderLeftStyle
            return if (ls != null && ls == borderRightStyle && ls == borderTopStyle && ls == borderBottomStyle) ls else null
        }

    val hasBoxDecoration: Boolean
        get() = backgroundColorHex != null ||
            (borderLeftWidthPt ?: 0.0) > 0.0 ||
            (borderRightWidthPt ?: 0.0) > 0.0 ||
            (borderTopWidthPt ?: 0.0) > 0.0 ||
            (borderBottomWidthPt ?: 0.0) > 0.0

    fun toBlockVisualStyle(
        isHeading: Boolean = false,
        isLinkListItem: Boolean = false,
        listNestingLevel: Int? = null,
        elementId: String? = null,
        includeBoxDecorations: Boolean = true
    ): BlockVisualStyle {
        val align = textAlign?.let {
            when (it) {
                CSSHorizontalAlign.LEFT -> BlockTextAlignment.LEFT
                CSSHorizontalAlign.CENTER -> BlockTextAlignment.CENTER
                CSSHorizontalAlign.RIGHT -> BlockTextAlignment.RIGHT
                CSSHorizontalAlign.JUSTIFY -> BlockTextAlignment.JUSTIFY
            }
        }

        val uniformHex = if (includeBoxDecorations) uniformBorderColorHex else null
        val uniformW = if (includeBoxDecorations) uniformBorderWidthPt else null
        val uniformSt = if (includeBoxDecorations) uniformBorderStyle else null

        val leftW = if (includeBoxDecorations) borderLeftWidthPt?.takeIf { it > 0.0 } else null
        val rightW = if (includeBoxDecorations) borderRightWidthPt?.takeIf { it > 0.0 } else null
        val topW = if (includeBoxDecorations) borderTopWidthPt?.takeIf { it > 0.0 } else null
        val bottomW = if (includeBoxDecorations) borderBottomWidthPt?.takeIf { it > 0.0 } else null

        val resolvedLeftHex = if (leftW != null) (borderLeftColorHex ?: colorHex) else null
        val resolvedRightHex = if (rightW != null) (borderRightColorHex ?: colorHex) else null
        val resolvedTopHex = if (topW != null) (borderTopColorHex ?: colorHex) else null
        val resolvedBottomHex = if (bottomW != null) (borderBottomColorHex ?: colorHex) else null

        val resolvedLeftSt = if (leftW != null) borderLeftStyle else null
        val resolvedRightSt = if (rightW != null) borderRightStyle else null
        val resolvedTopSt = if (topW != null) borderTopStyle else null
        val resolvedBottomSt = if (bottomW != null) borderBottomStyle else null

        val sizeScale = if (hasExplicitFontSize && abs(fontSizeEm - 1.0) > 0.02) fontSizeEm else null
        val decoNone = if (textDecoration == CSSTextDecoration.PLAIN) true else null

        return BlockVisualStyle(
            textAlign = align,
            colorHex = colorHex,
            backgroundColorHex = if (includeBoxDecorations) backgroundColorHex else null,
            borderLeftColorHex = resolvedLeftHex,
            borderLeftWidth = leftW,
            borderLeftStyle = resolvedLeftSt,
            borderRightColorHex = resolvedRightHex,
            borderRightWidth = rightW,
            borderRightStyle = resolvedRightSt,
            borderTopColorHex = resolvedTopHex,
            borderTopWidth = topW,
            borderTopStyle = resolvedTopSt,
            borderBottomColorHex = resolvedBottomHex,
            borderBottomWidth = bottomW,
            borderBottomStyle = resolvedBottomSt,
            borderColorHex = uniformHex,
            borderWidth = uniformW,
            borderStyle = uniformSt,
            fontSizeScale = sizeScale,
            fontWeight = fontWeight,
            isItalic = fontStyleItalic,
            textDecorationNone = decoNone,
            textIndentEm = textIndentEm,
            marginTop = marginTopEm,
            marginBottom = marginBottomEm,
            marginLeft = marginLeftEm,
            marginRight = marginRightEm,
            paddingTop = if (includeBoxDecorations) paddingTopEm else null,
            paddingBottom = if (includeBoxDecorations) paddingBottomEm else null,
            paddingLeft = if (includeBoxDecorations) paddingLeftEm else null,
            paddingRight = if (includeBoxDecorations) paddingRightEm else null,
            lineHeight = lineHeight,
            letterSpacingEm = letterSpacingEm,
            isLinkListItem = if (isLinkListItem) true else null,
            suppressListMarker = if (listStyleNone == true) true else null,
            listNestingLevel = listNestingLevel,
            pageBreakBefore = if (pageBreakBefore) true else null,
            elementId = elementId
        )
    }
}

// MARK: - Pure-Kotlin CSS Cascade & Style Engine

typealias CSSImportResolver = (href: String, basePath: String?) -> Pair<String, String>?

/**
 * Pure-Kotlin CSS parser, selector matcher, cascade resolver, and computed-style engine for EPUB & KF8/MOBI.
 * Zero WebView / JavaScript dependency — 100% deterministic native Kotlin.
 */
class CSSStyleEngine {

    private data class Specificity(val ids: Int, val classes: Int, val tags: Int) : Comparable<Specificity> {
        override fun compareTo(other: Specificity): Int {
            if (ids != other.ids) return ids.compareTo(other.ids)
            if (classes != other.classes) return classes.compareTo(other.classes)
            return tags.compareTo(other.tags)
        }
    }

    private enum class Combinator {
        DESCENDANT,
        CHILD,
        ADJACENT_SIBLING,
        GENERAL_SIBLING
    }

    private enum class AttributeOp {
        EXISTS,
        EQUALS,
        INCLUDES_WORD,
        DASH_MATCH,
        PREFIX,
        SUFFIX,
        SUBSTRING
    }

    private data class AttributeMatcher(
        val name: String,
        val op: AttributeOp,
        val value: String?
    )

    private data class CompoundSelector(
        var tag: String? = null,
        var id: String? = null,
        val classes: MutableList<String> = mutableListOf(),
        val attributes: MutableList<AttributeMatcher> = mutableListOf(),
        var requireFirstChild: Boolean = false,
        var isUnmatchable: Boolean = false
    )

    private data class SelectorSegment(
        val combinatorToPrevious: Combinator?,
        val compound: CompoundSelector
    )

    private data class Declaration(
        val property: String,
        val value: String,
        val important: Boolean
    )

    private data class Rule(
        val segments: List<SelectorSegment>,
        val specificity: Specificity,
        val order: Int,
        val declarations: List<Declaration>
    )

    private val rulesById = HashMap<String, MutableList<Rule>>()
    private val rulesByClass = HashMap<String, MutableList<Rule>>()
    private val rulesByTag = HashMap<String, MutableList<Rule>>()
    private val universalRules = mutableListOf<Rule>()
    private var nextOrder: Int = 0

    private val _fontFaces = mutableListOf<CSSFontFaceRule>()
    val fontFaces: List<CSSFontFaceRule> get() = _fontFaces
    val hasRules: Boolean get() = nextOrder > 0

    /** Parse and append a stylesheet into the engine, optionally resolving `@import` directives. */
    fun addStylesheet(
        css: String,
        basePath: String? = null,
        importResolver: CSSImportResolver? = null
    ) {
        val visited = HashSet<String>()
        if (basePath != null) visited.add(basePath.lowercase(Locale.ROOT))
        parseStylesheetInternal(css, basePath, importResolver, visited, 0)
    }

    private fun parseStylesheetInternal(
        rawCSS: String,
        basePath: String?,
        importResolver: CSSImportResolver?,
        visited: MutableSet<String>,
        depth: Int
    ) {
        if (depth > 6 || rawCSS.isEmpty()) return
        val css = stripComments(rawCSS)
        val n = css.length
        var i = 0

        fun skipWS() {
            while (i < n && (css[i] == ' ' || css[i] == '\t' || css[i] == '\n' || css[i] == '\r' || css[i] == '\uFEFF')) {
                i++
            }
        }

        fun readBalancedBlock(): String {
            if (i >= n || css[i] != '{') return ""
            i++
            val start = i
            var braceDepth = 1
            var inQuote: Char? = null
            while (i < n && braceDepth > 0) {
                val c = css[i]
                if (inQuote != null) {
                    if (c == '\\' && i + 1 < n) {
                        i += 2
                        continue
                    }
                    if (c == inQuote) inQuote = null
                } else {
                    when (c) {
                        '"', '\'' -> inQuote = c
                        '{' -> braceDepth++
                        '}' -> {
                            braceDepth--
                            if (braceDepth == 0) {
                                val body = css.substring(start, i)
                                i++
                                return body
                            }
                        }
                    }
                }
                i++
            }
            return css.substring(start, min(i, n))
        }

        fun readUntilSemicolonOrBrace(): Pair<String, Boolean> {
            val start = i
            var inQuote: Char? = null
            while (i < n) {
                val c = css[i]
                if (inQuote != null) {
                    if (c == '\\' && i + 1 < n) {
                        i += 2
                        continue
                    }
                    if (c == inQuote) inQuote = null
                } else {
                    when (c) {
                        '"', '\'' -> inQuote = c
                        ';' -> {
                            val txt = css.substring(start, i)
                            i++
                            return txt to false
                        }
                        '{' -> {
                            val txt = css.substring(start, i)
                            return txt to true
                        }
                        '}' -> {
                            val txt = css.substring(start, i)
                            i++
                            return txt to false
                        }
                    }
                }
                i++
            }
            return css.substring(start, n) to false
        }

        while (i < n) {
            skipWS()
            if (i >= n) break

            if (css[i] == '@') {
                val (prelude, hasBlock) = readUntilSemicolonOrBrace()
                val trimmedPrelude = prelude.trim()
                val lowerPrelude = trimmedPrelude.lowercase(Locale.ROOT)

                if (hasBlock) {
                    val blockBody = readBalancedBlock()
                    when {
                        lowerPrelude.startsWith("@media") -> {
                            val query = lowerPrelude.removePrefix("@media").trim()
                            val skipMedia = query.contains("print") || query.contains("speech") || query.contains("amzn-mobi")
                            if (!skipMedia) {
                                parseStylesheetInternal(blockBody, basePath, importResolver, visited, depth + 1)
                            }
                        }
                        lowerPrelude.startsWith("@supports") -> {
                            parseStylesheetInternal(blockBody, basePath, importResolver, visited, depth + 1)
                        }
                        lowerPrelude.startsWith("@font-face") -> {
                            parseFontFace(blockBody)
                        }
                    }
                } else if (lowerPrelude.startsWith("@import") && importResolver != null) {
                    val importHref = extractImportURL(trimmedPrelude)
                    if (importHref != null) {
                        val loaded = importResolver(importHref, basePath)
                        if (loaded != null) {
                            val (importedCss, resolvedPath) = loaded
                            val key = resolvedPath.lowercase(Locale.ROOT)
                            if (visited.add(key)) {
                                parseStylesheetInternal(importedCss, resolvedPath, importResolver, visited, depth + 1)
                            }
                        }
                    }
                }
                continue
            }

            val (selectorText, hasBlock) = readUntilSemicolonOrBrace()
            if (!hasBlock) continue
            val declBody = readBalancedBlock()

            val declarations = parseDeclarations(declBody)
            if (declarations.isEmpty()) continue

            val selectorStrings = splitSelectorList(selectorText)
            for (rawSel in selectorStrings) {
                val parsed = parseSelector(rawSel) ?: continue
                val order = nextOrder++
                val rule = Rule(parsed.first, parsed.second, order, declarations)
                indexRule(rule)
            }
        }
    }

    private fun indexRule(rule: Rule) {
        val last = rule.segments.lastOrNull()?.compound ?: return
        when {
            last.id != null -> rulesById.getOrPut(last.id!!) { mutableListOf() }.add(rule)
            last.classes.isNotEmpty() -> rulesByClass.getOrPut(last.classes.first()) { mutableListOf() }.add(rule)
            last.tag != null -> rulesByTag.getOrPut(last.tag!!) { mutableListOf() }.add(rule)
            else -> universalRules.add(rule)
        }
    }

    private fun parseFontFace(body: String) {
        val decls = parseDeclarations(body)
        var family: String? = null
        var srcURL: String? = null
        var weight: String? = null
        var style: String? = null
        for (d in decls) {
            when (d.property) {
                "font-family" -> family = d.value.trim('"', '\'', ' ')
                "src" -> extractFirstCSSURL(d.value)?.let { srcURL = it }
                "font-weight" -> weight = d.value
                "font-style" -> style = d.value
            }
        }
        if (!family.isNullOrEmpty() && !srcURL.isNullOrEmpty()) {
            _fontFaces.add(CSSFontFaceRule(family!!, srcURL!!, weight, style))
        }
    }

    // MARK: - Style Computation

    fun computeStyle(
        node: CSSDOMNode,
        ancestors: List<CSSDOMNode>,
        parentStyle: CSSComputedStyle?,
        inlineStyle: String? = null
    ): CSSComputedStyle {
        val result = CSSComputedStyle()

        // 1. Inherit inherited properties from parent
        if (parentStyle != null) {
            result.visibilityHidden = parentStyle.visibilityHidden
            result.colorHex = parentStyle.colorHex
            result.textAlign = parentStyle.textAlign
            result.fontSizeEm = parentStyle.fontSizeEm
            result.hasExplicitFontSize = parentStyle.hasExplicitFontSize
            result.fontWeight = parentStyle.fontWeight
            result.fontStyleItalic = parentStyle.fontStyleItalic
            result.textIndentEm = parentStyle.textIndentEm
            result.lineHeight = parentStyle.lineHeight
            result.letterSpacingEm = parentStyle.letterSpacingEm
            result.writingMode = parentStyle.writingMode
            result.listStyleNone = parentStyle.listStyleNone
            if (parentStyle.textDecoration == CSSTextDecoration.UNDERLINE ||
                parentStyle.textDecoration == CSSTextDecoration.LINE_THROUGH ||
                parentStyle.textDecoration == CSSTextDecoration.UNDERLINE_AND_LINE_THROUGH
            ) {
                result.textDecoration = parentStyle.textDecoration
            }
        }

        // 2. HTML legacy presentational attributes (lowest specificity)
        val presDecls = mutableListOf<Declaration>()
        node.attributes["align"]?.trim()?.takeIf { it.isNotEmpty() }?.let {
            presDecls.add(Declaration("text-align", it, false))
        }
        if (node.normalizedTag == "center") {
            presDecls.add(Declaration("text-align", "center", false))
        }
        if (node.normalizedTag == "font") {
            node.attributes["color"]?.takeIf { it.isNotEmpty() }?.let {
                presDecls.add(Declaration("color", it, false))
            }
        }
        node.attributes["bgcolor"]?.takeIf { it.isNotEmpty() }?.let {
            presDecls.add(Declaration("background-color", it, false))
        }

        // 3. Collect candidate matching rules from indexed buckets
        val matched = mutableListOf<Rule>()
        if (hasRules) {
            node.id?.let { id ->
                rulesById[id]?.forEach { rule ->
                    if (matches(rule, node, ancestors)) matched.add(rule)
                }
            }
            if (node.classes.isNotEmpty()) {
                val seenOrders = HashSet<Int>()
                for (cls in node.classes) {
                    rulesByClass[cls]?.forEach { rule ->
                        if (seenOrders.add(rule.order) && matches(rule, node, ancestors)) {
                            matched.add(rule)
                        }
                    }
                }
            }
            rulesByTag[node.normalizedTag]?.forEach { rule ->
                if (matches(rule, node, ancestors)) matched.add(rule)
            }
            for (rule in universalRules) {
                if (matches(rule, node, ancestors)) matched.add(rule)
            }
        }

        matched.sortWith(compareBy<Rule> { it.specificity }.thenBy { it.order })

        val inlineDecls = if (!inlineStyle.isNullOrEmpty()) parseDeclarations(inlineStyle) else emptyList()

        // 4. Cascade order: presentational -> normal stylesheet -> normal inline -> !important stylesheet -> !important inline
        val parentFontEm = parentStyle?.fontSizeEm ?: 1.0
        val borders = BorderAccumulator()

        for (d in presDecls) {
            applyDeclaration(d, result, borders, parentFontEm, parentStyle)
        }
        for (rule in matched) {
            for (d in rule.declarations) {
                if (!d.important) applyDeclaration(d, result, borders, parentFontEm, parentStyle)
            }
        }
        for (d in inlineDecls) {
            if (!d.important) applyDeclaration(d, result, borders, parentFontEm, parentStyle)
        }

        for (rule in matched) {
            for (d in rule.declarations) {
                if (d.important) applyDeclaration(d, result, borders, parentFontEm, parentStyle)
            }
        }
        for (d in inlineDecls) {
            if (d.important) applyDeclaration(d, result, borders, parentFontEm, parentStyle)
        }

        borders.finalizeInto(result)
        return result
    }

    // MARK: - Selector Matching

    private fun matches(rule: Rule, node: CSSDOMNode, ancestors: List<CSSDOMNode>): Boolean {
        val segs = rule.segments
        if (segs.isEmpty()) return false
        val lastIdx = segs.lastIndex
        if (!matchesCompound(segs[lastIdx].compound, node)) return false
        if (lastIdx == 0) return true
        return matchChain(
            segments = segs,
            segIndex = lastIdx - 1,
            combinator = segs[lastIdx].combinatorToPrevious,
            currentNode = node,
            ancestorIndex = ancestors.lastIndex,
            ancestors = ancestors
        )
    }

    private fun matchChain(
        segments: List<SelectorSegment>,
        segIndex: Int,
        combinator: Combinator?,
        currentNode: CSSDOMNode,
        ancestorIndex: Int,
        ancestors: List<CSSDOMNode>
    ): Boolean {
        val targetCompound = segments[segIndex].compound
        return when (combinator) {
            Combinator.CHILD -> {
                if (ancestorIndex < 0) return false
                val parent = ancestors[ancestorIndex]
                if (!matchesCompound(targetCompound, parent)) return false
                if (segIndex == 0) return true
                matchChain(segments, segIndex - 1, segments[segIndex].combinatorToPrevious, parent, ancestorIndex - 1, ancestors)
            }
            Combinator.DESCENDANT, null -> {
                var idx = ancestorIndex
                while (idx >= 0) {
                    val candidate = ancestors[idx]
                    if (matchesCompound(targetCompound, candidate)) {
                        if (segIndex == 0) return true
                        if (matchChain(segments, segIndex - 1, segments[segIndex].combinatorToPrevious, candidate, idx - 1, ancestors)) {
                            return true
                        }
                    }
                    idx--
                }
                false
            }
            Combinator.ADJACENT_SIBLING, Combinator.GENERAL_SIBLING -> {
                val prevTag = currentNode.normalizedPrevSiblingTag ?: return false
                val pseudoPrev = CSSDOMNode(tag = prevTag, classes = currentNode.previousSiblingClasses)
                if (!matchesCompound(targetCompound, pseudoPrev)) return false
                if (segIndex == 0) return true
                matchChain(segments, segIndex - 1, segments[segIndex].combinatorToPrevious, pseudoPrev, ancestorIndex, ancestors)
            }
        }
    }

    private fun matchesCompound(c: CompoundSelector, node: CSSDOMNode): Boolean {
        if (c.isUnmatchable) return false
        if (c.tag != null && c.tag != node.normalizedTag) return false
        if (c.id != null && c.id != node.id) return false
        for (cls in c.classes) {
            if (!node.classes.contains(cls)) return false
        }
        if (c.requireFirstChild && node.childIndex != 0) return false
        for (attr in c.attributes) {
            if (!matchesAttribute(attr, node)) return false
        }
        return true
    }

    private fun matchesAttribute(matcher: AttributeMatcher, node: CSSDOMNode): Boolean {
        val actual = node.attributes[matcher.name]
            ?: if (matcher.name.contains(':')) node.attributes[matcher.name.substringAfterLast(':')] else null
        if (actual == null) return false
        val target = matcher.value
        return when (matcher.op) {
            AttributeOp.EXISTS -> true
            AttributeOp.EQUALS -> actual == (target ?: "")
            AttributeOp.INCLUDES_WORD -> !target.isNullOrEmpty() && actual.split(Regex("\\s+")).contains(target)
            AttributeOp.DASH_MATCH -> target != null && (actual == target || actual.startsWith("$target-"))
            AttributeOp.PREFIX -> !target.isNullOrEmpty() && actual.startsWith(target)
            AttributeOp.SUFFIX -> !target.isNullOrEmpty() && actual.endsWith(target)
            AttributeOp.SUBSTRING -> !target.isNullOrEmpty() && actual.contains(target)
        }
    }

    // MARK: - Selector Parsing

    private fun splitSelectorList(raw: String): List<String> {
        val parts = mutableListOf<String>()
        val current = StringBuilder()
        var bracketDepth = 0
        var parenDepth = 0
        var inQuote: Char? = null

        for (ch in raw) {
            if (inQuote != null) {
                current.append(ch)
                if (ch == inQuote) inQuote = null
                continue
            }
            when {
                ch == '"' || ch == '\'' -> {
                    inQuote = ch
                    current.append(ch)
                }
                ch == '[' -> {
                    bracketDepth++
                    current.append(ch)
                }
                ch == ']' -> {
                    bracketDepth = max(0, bracketDepth - 1)
                    current.append(ch)
                }
                ch == '(' -> {
                    parenDepth++
                    current.append(ch)
                }
                ch == ')' -> {
                    parenDepth = max(0, parenDepth - 1)
                    current.append(ch)
                }
                ch == ',' && bracketDepth == 0 && parenDepth == 0 -> {
                    val trimmed = current.toString().trim()
                    if (trimmed.isNotEmpty()) parts.add(trimmed)
                    current.setLength(0)
                }
                else -> current.append(ch)
            }
        }
        val trimmed = current.toString().trim()
        if (trimmed.isNotEmpty()) parts.add(trimmed)
        return parts
    }

    private fun parseSelector(raw: String): Pair<List<SelectorSegment>, Specificity>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        val rawParts = mutableListOf<Pair<Combinator?, String>>()
        val n = trimmed.length
        var i = 0
        var pendingCombinator: Combinator? = null
        var sawWhitespace = false

        while (i < n) {
            val ch = trimmed[i]
            if (ch.isWhitespace()) {
                sawWhitespace = true
                i++
                continue
            }
            if (ch == '>' || ch == '+' || ch == '~') {
                pendingCombinator = when (ch) {
                    '>' -> Combinator.CHILD
                    '+' -> Combinator.ADJACENT_SIBLING
                    '~' -> Combinator.GENERAL_SIBLING
                    else -> null
                }
                sawWhitespace = false
                i++
                continue
            }

            val start = i
            var bracketDepth = 0
            var parenDepth = 0
            var inQuote: Char? = null
            while (i < n) {
                val c = trimmed[i]
                if (inQuote != null) {
                    if (c == inQuote) inQuote = null
                    i++
                    continue
                }
                when {
                    c == '"' || c == '\'' -> {
                        inQuote = c
                        i++
                    }
                    c == '[' -> {
                        bracketDepth++
                        i++
                    }
                    c == ']' -> {
                        bracketDepth = max(0, bracketDepth - 1)
                        i++
                    }
                    c == '(' -> {
                        parenDepth++
                        i++
                    }
                    c == ')' -> {
                        parenDepth = max(0, parenDepth - 1)
                        i++
                    }
                    bracketDepth == 0 && parenDepth == 0 && (c.isWhitespace() || c == '>' || c == '+' || c == '~') -> break
                    else -> i++
                }
            }

            val token = trimmed.substring(start, i)
            val comb = if (rawParts.isEmpty()) null else (pendingCombinator ?: if (sawWhitespace) Combinator.DESCENDANT else Combinator.DESCENDANT)
            rawParts.add(comb to token)
            pendingCombinator = null
            sawWhitespace = false
        }

        if (rawParts.isEmpty()) return null

        val segments = mutableListOf<SelectorSegment>()
        var ids = 0
        var classes = 0
        var tags = 0

        for ((comb, token) in rawParts) {
            val parsed = parseCompoundSelector(token) ?: return null
            val (compound, spec) = parsed
            if (compound.isUnmatchable) return null
            ids += spec.ids
            classes += spec.classes
            tags += spec.tags
            segments.add(SelectorSegment(comb, compound))
        }

        return segments to Specificity(ids, classes, tags)
    }

    private fun parseCompoundSelector(token: String): Pair<CompoundSelector, Specificity>? {
        val compound = CompoundSelector()
        var ids = 0
        var classes = 0
        var tags = 0
        val n = token.length
        var i = 0

        fun readIdent(): String {
            val start = i
            while (i < n) {
                val c = token[i]
                if (c == '.' || c == '#' || c == '[' || c == ':' || c == ']' || c == '(' || c == ')') break
                i++
            }
            return token.substring(start, i)
        }

        if (i < n && token[i] != '.' && token[i] != '#' && token[i] != '[' && token[i] != ':') {
            if (token[i] == '*') {
                i++
            } else {
                val rawTag = readIdent().lowercase(Locale.ROOT)
                if (rawTag.isNotEmpty()) {
                    val local = rawTag.substringAfterLast('|')
                    if (local != "*") {
                        compound.tag = local
                        tags++
                    }
                }
            }
        }

        while (i < n) {
            when (val ch = token[i]) {
                '#' -> {
                    i++
                    val id = readIdent()
                    if (id.isEmpty()) return null
                    compound.id = id
                    ids++
                }
                '.' -> {
                    i++
                    val cls = readIdent()
                    if (cls.isEmpty()) return null
                    compound.classes.add(cls)
                    classes++
                }
                '[' -> {
                    i++
                    val start = i
                    var inQuote: Char? = null
                    while (i < n) {
                        val c = token[i]
                        if (inQuote != null) {
                            if (c == inQuote) inQuote = null
                        } else if (c == '"' || c == '\'') {
                            inQuote = c
                        } else if (c == ']') {
                            break
                        }
                        i++
                    }
                    val inner = token.substring(start, i).trim()
                    if (i < n && token[i] == ']') i++
                    parseAttributeMatcher(inner)?.let {
                        compound.attributes.add(it)
                        classes++
                    }
                }
                ':' -> {
                    val isDoubleColon = (i + 1 < n && token[i + 1] == ':')
                    i += if (isDoubleColon) 2 else 1
                    val start = i
                    var parenDepth = 0
                    while (i < n) {
                        val c = token[i]
                        when {
                            c == '(' -> parenDepth++
                            c == ')' -> parenDepth = max(0, parenDepth - 1)
                            parenDepth == 0 && (c == '.' || c == '#' || c == '[' || c == ':') -> break
                        }
                        i++
                    }
                    val pseudo = token.substring(start, i).lowercase(Locale.ROOT)
                    if (isDoubleColon) {
                        compound.isUnmatchable = true
                        return compound to Specificity(ids, classes, tags)
                    }
                    when (pseudo) {
                        "link", "visited", "any-link" -> classes++
                        "first-child", "first-of-type" -> {
                            compound.requireFirstChild = true
                            classes++
                        }
                        "hover", "active", "focus", "focus-visible", "focus-within", "target",
                        "before", "after", "first-letter", "first-line", "checked", "disabled" -> {
                            compound.isUnmatchable = true
                            return compound to Specificity(ids, classes, tags)
                        }
                        else -> {
                            if (pseudo.startsWith("nth-") || pseudo.startsWith("lang(") || pseudo.startsWith("not(")) {
                                compound.isUnmatchable = true
                                return compound to Specificity(ids, classes, tags)
                            }
                            classes++
                        }
                    }
                }
                else -> i++
            }
        }

        return compound to Specificity(ids, classes, tags)
    }

    private fun parseAttributeMatcher(inner: String): AttributeMatcher? {
        if (inner.isEmpty()) return null
        val ops = listOf(
            "~=" to AttributeOp.INCLUDES_WORD,
            "|=" to AttributeOp.DASH_MATCH,
            "^=" to AttributeOp.PREFIX,
            "$=" to AttributeOp.SUFFIX,
            "*=" to AttributeOp.SUBSTRING,
            "=" to AttributeOp.EQUALS
        )
        for ((sym, op) in ops) {
            val idx = inner.indexOf(sym)
            if (idx >= 0) {
                val rawName = inner.substring(0, idx).trim().lowercase(Locale.ROOT).replace('|', ':')
                val rawVal = inner.substring(idx + sym.length).trim().trim('"', '\'')
                return AttributeMatcher(rawName, op, rawVal)
            }
        }
        val cleanName = inner.lowercase(Locale.ROOT).replace('|', ':')
        return AttributeMatcher(cleanName, AttributeOp.EXISTS, null)
    }

    // MARK: - Declaration Parsing

    private fun parseDeclarations(body: String): List<Declaration> {
        val results = mutableListOf<Declaration>()
        val n = body.length
        var i = 0

        while (i < n) {
            val start = i
            var inQuote: Char? = null
            var parenDepth = 0
            while (i < n) {
                val c = body[i]
                if (inQuote != null) {
                    if (c == '\\' && i + 1 < n) {
                        i += 2
                        continue
                    }
                    if (c == inQuote) inQuote = null
                } else {
                    when {
                        c == '"' || c == '\'' -> inQuote = c
                        c == '(' -> parenDepth++
                        c == ')' -> parenDepth = max(0, parenDepth - 1)
                        c == ';' && parenDepth == 0 -> break
                    }
                }
                i++
            }
            val chunk = body.substring(start, i).trim()
            if (i < n && body[i] == ';') i++
            if (chunk.isEmpty()) continue
            val colonIdx = chunk.indexOf(':')
            if (colonIdx < 0) continue

            val prop = chunk.substring(0, colonIdx).trim().lowercase(Locale.ROOT)
            var value = chunk.substring(colonIdx + 1).trim()
            if (prop.isEmpty() || value.isEmpty()) continue

            var important = false
            val lowerVal = value.lowercase(Locale.ROOT)
            if (lowerVal.endsWith("!important")) {
                important = true
                value = value.dropLast("!important".length).trim()
            } else {
                val m = IMPORTANT_SUFFIX_REGEX.find(lowerVal)
                if (m != null) {
                    important = true
                    value = value.substring(0, m.range.first).trim()
                }
            }
            if (value.isEmpty()) continue
            results.add(Declaration(prop, value, important))
        }
        return results
    }

    // MARK: - Property Application & Shorthand Expansion

    private data class BorderSideState(
        var widthPt: Double? = null,
        var style: String? = null,
        var colorHex: String? = null
    )

    private class BorderAccumulator {
        val top = BorderSideState()
        val right = BorderSideState()
        val bottom = BorderSideState()
        val left = BorderSideState()

        private fun resolve(side: BorderSideState): Triple<Double?, String?, String?> {
            val st = side.style
            if (st == "none" || st == "hidden") return Triple(null, null, null)
            val w = side.widthPt
            if (w != null) {
                if (w <= 0.0) return Triple(null, null, null)
                if (st == null && side.colorHex == null) return Triple(null, null, null)
                return Triple(w, side.colorHex, st ?: "solid")
            }
            if (st != null) {
                return Triple(2.5, side.colorHex, st)
            }
            return Triple(null, null, null)
        }

        fun finalizeInto(style: CSSComputedStyle) {
            val (lw, lc, ls) = resolve(left)
            style.borderLeftWidthPt = lw
            style.borderLeftColorHex = lc
            style.borderLeftStyle = ls

            val (rw, rc, rs) = resolve(right)
            style.borderRightWidthPt = rw
            style.borderRightColorHex = rc
            style.borderRightStyle = rs

            val (tw, tc, ts) = resolve(top)
            style.borderTopWidthPt = tw
            style.borderTopColorHex = tc
            style.borderTopStyle = ts

            val (bw, bc, bs) = resolve(bottom)
            style.borderBottomWidthPt = bw
            style.borderBottomColorHex = bc
            style.borderBottomStyle = bs
        }
    }

    private fun applyDeclaration(
        decl: Declaration,
        style: CSSComputedStyle,
        borders: BorderAccumulator,
        parentFontEm: Double,
        parentStyle: CSSComputedStyle?
    ) {
        val prop = decl.property
        val value = decl.value
        val lower = value.lowercase(Locale.ROOT)

        when (prop) {
            "display" -> when (lower) {
                "none" -> style.display = CSSDisplay.HIDDEN
                "block", "flex", "grid", "flow-root", "table-caption" -> style.display = CSSDisplay.BLOCK
                "inline", "inline-flex", "inline-grid" -> style.display = CSSDisplay.INLINE
                "inline-block" -> style.display = CSSDisplay.INLINE_BLOCK
                "list-item" -> style.display = CSSDisplay.LIST_ITEM
                "table", "inline-table" -> style.display = CSSDisplay.TABLE
                "table-row" -> style.display = CSSDisplay.TABLE_ROW
                "table-cell" -> style.display = CSSDisplay.TABLE_CELL
            }

            "visibility" -> when (lower) {
                "hidden", "collapse" -> style.visibilityHidden = true
                "visible" -> style.visibilityHidden = false
            }

            "color" -> {
                if (lower == "inherit") {
                    style.colorHex = parentStyle?.colorHex
                } else {
                    parseColorHex(value)?.let { hex ->
                        style.colorHex = hex
                        style.hasDirectColor = true
                    }
                }
            }

            "background-color" -> {
                when (lower) {
                    "transparent", "none" -> style.backgroundColorHex = null
                    "inherit" -> style.backgroundColorHex = parentStyle?.backgroundColorHex
                    else -> parseColorHex(value)?.let { style.backgroundColorHex = it }
                }
            }

            "background" -> {
                if (lower == "none" || lower == "transparent") {
                    style.backgroundColorHex = null
                } else {
                    for (tok in tokenizeCSSValues(value)) {
                        val tl = tok.lowercase(Locale.ROOT)
                        if (tl == "transparent") {
                            style.backgroundColorHex = null
                            break
                        }
                        val hex = parseColorHex(tok)
                        if (hex != null) {
                            style.backgroundColorHex = hex
                            break
                        }
                    }
                }
            }

            "text-align" -> when (lower) {
                "left", "start", "-webkit-left" -> style.textAlign = CSSHorizontalAlign.LEFT
                "center", "-webkit-center" -> style.textAlign = CSSHorizontalAlign.CENTER
                "right", "end", "-webkit-right" -> style.textAlign = CSSHorizontalAlign.RIGHT
                "justify" -> style.textAlign = CSSHorizontalAlign.JUSTIFY
                "inherit" -> style.textAlign = parentStyle?.textAlign
            }

            "font-size" -> {
                parseFontSizeEm(value, parentFontEm)?.let { computed ->
                    style.fontSizeEm = computed.coerceIn(0.55, 3.5)
                    style.hasExplicitFontSize = true
                }
            }

            "font-weight" -> {
                parseFontWeight(lower, parentStyle?.fontWeight)?.let { style.fontWeight = it }
            }

            "font-style" -> when (lower) {
                "italic", "oblique" -> style.fontStyleItalic = true
                "normal" -> style.fontStyleItalic = false
                "inherit" -> style.fontStyleItalic = parentStyle?.fontStyleItalic
            }

            "font" -> applyFontShorthand(value, style, parentFontEm, parentStyle)

            "text-decoration", "text-decoration-line" -> {
                if (lower == "none") {
                    style.textDecoration = CSSTextDecoration.PLAIN
                } else {
                    val hasU = lower.contains("underline")
                    val hasS = lower.contains("line-through")
                    style.textDecoration = when {
                        hasU && hasS -> CSSTextDecoration.UNDERLINE_AND_LINE_THROUGH
                        hasU -> CSSTextDecoration.UNDERLINE
                        hasS -> CSSTextDecoration.LINE_THROUGH
                        else -> style.textDecoration
                    }
                }
            }

            "text-indent" -> {
                if (lower == "inherit") {
                    style.textIndentEm = parentStyle?.textIndentEm
                } else {
                    parseLengthEm(value, style.fontSizeEm)?.let { em ->
                        style.textIndentEm = em.coerceIn(-4.0, 8.0)
                    }
                }
            }

            "line-height" -> when (lower) {
                "normal" -> style.lineHeight = null
                "inherit" -> style.lineHeight = parentStyle?.lineHeight
                else -> parseLineHeight(value, style.fontSizeEm)?.let { lh ->
                    style.lineHeight = lh.coerceIn(1.0, 3.0)
                }
            }

            "letter-spacing" -> {
                if (lower == "normal") {
                    style.letterSpacingEm = 0.0
                } else {
                    parseLengthEm(value, style.fontSizeEm)?.let { em ->
                        style.letterSpacingEm = em.coerceIn(-0.2, 1.5)
                    }
                }
            }

            "margin" -> {
                val vals = tokenizeCSSValues(value).map { parseLengthEm(it, style.fontSizeEm) }
                expandFourBoxValues(vals)?.let { (t, r, b, l) ->
                    t?.let { style.marginTopEm = it }
                    r?.let { style.marginRightEm = it }
                    b?.let { style.marginBottomEm = it }
                    l?.let { style.marginLeftEm = it }
                }
            }
            "margin-top" -> parseLengthEm(value, style.fontSizeEm)?.let { style.marginTopEm = it }
            "margin-bottom" -> parseLengthEm(value, style.fontSizeEm)?.let { style.marginBottomEm = it }
            "margin-left" -> parseLengthEm(value, style.fontSizeEm)?.let { style.marginLeftEm = it }
            "margin-right" -> parseLengthEm(value, style.fontSizeEm)?.let { style.marginRightEm = it }

            "padding" -> {
                val vals = tokenizeCSSValues(value).map { parseLengthEm(it, style.fontSizeEm) }
                expandFourBoxValues(vals)?.let { (t, r, b, l) ->
                    t?.let { style.paddingTopEm = max(0.0, it) }
                    r?.let { style.paddingRightEm = max(0.0, it) }
                    b?.let { style.paddingBottomEm = max(0.0, it) }
                    l?.let { style.paddingLeftEm = max(0.0, it) }
                }
            }
            "padding-top" -> parseLengthEm(value, style.fontSizeEm)?.let { style.paddingTopEm = max(0.0, it) }
            "padding-bottom" -> parseLengthEm(value, style.fontSizeEm)?.let { style.paddingBottomEm = max(0.0, it) }
            "padding-left" -> parseLengthEm(value, style.fontSizeEm)?.let { style.paddingLeftEm = max(0.0, it) }
            "padding-right" -> parseLengthEm(value, style.fontSizeEm)?.let { style.paddingRightEm = max(0.0, it) }

            "border" -> {
                val parsed = parseBorderShorthand(value, style.fontSizeEm)
                applyBorderSide(parsed, borders.top)
                applyBorderSide(parsed, borders.right)
                applyBorderSide(parsed, borders.bottom)
                applyBorderSide(parsed, borders.left)
            }
            "border-left" -> applyBorderSide(parseBorderShorthand(value, style.fontSizeEm), borders.left)
            "border-right" -> applyBorderSide(parseBorderShorthand(value, style.fontSizeEm), borders.right)
            "border-top" -> applyBorderSide(parseBorderShorthand(value, style.fontSizeEm), borders.top)
            "border-bottom" -> applyBorderSide(parseBorderShorthand(value, style.fontSizeEm), borders.bottom)

            "border-width" -> {
                val vals = tokenizeCSSValues(value).map { parseBorderWidthPt(it, style.fontSizeEm) }
                expandFourBoxValues(vals)?.let { (t, r, b, l) ->
                    t?.let { borders.top.widthPt = it }
                    r?.let { borders.right.widthPt = it }
                    b?.let { borders.bottom.widthPt = it }
                    l?.let { borders.left.widthPt = it }
                }
            }
            "border-left-width" -> parseBorderWidthPt(value, style.fontSizeEm)?.let { borders.left.widthPt = it }
            "border-right-width" -> parseBorderWidthPt(value, style.fontSizeEm)?.let { borders.right.widthPt = it }
            "border-top-width" -> parseBorderWidthPt(value, style.fontSizeEm)?.let { borders.top.widthPt = it }
            "border-bottom-width" -> parseBorderWidthPt(value, style.fontSizeEm)?.let { borders.bottom.widthPt = it }

            "border-style" -> {
                val vals = tokenizeCSSValues(value).map { it.lowercase(Locale.ROOT) }
                expandFourBoxValues(vals)?.let { (t, r, b, l) ->
                    t?.let { borders.top.style = it }
                    r?.let { borders.right.style = it }
                    b?.let { borders.bottom.style = it }
                    l?.let { borders.left.style = it }
                }
            }
            "border-left-style" -> borders.left.style = lower
            "border-right-style" -> borders.right.style = lower
            "border-top-style" -> borders.top.style = lower
            "border-bottom-style" -> borders.bottom.style = lower

            "border-color" -> {
                val vals = tokenizeCSSValues(value).map { parseColorHex(it) }
                expandFourBoxValues(vals)?.let { (t, r, b, l) ->
                    t?.let { borders.top.colorHex = it }
                    r?.let { borders.right.colorHex = it }
                    b?.let { borders.bottom.colorHex = it }
                    l?.let { borders.left.colorHex = it }
                }
            }
            "border-left-color" -> parseColorHex(value)?.let { borders.left.colorHex = it }
            "border-right-color" -> parseColorHex(value)?.let { borders.right.colorHex = it }
            "border-top-color" -> parseColorHex(value)?.let { borders.top.colorHex = it }
            "border-bottom-color" -> parseColorHex(value)?.let { borders.bottom.colorHex = it }

            "list-style", "list-style-type" -> {
                val tokens = tokenizeCSSValues(value).map { it.lowercase(Locale.ROOT) }
                if (tokens.contains("none")) {
                    style.listStyleNone = true
                } else if (tokens.isNotEmpty()) {
                    style.listStyleNone = false
                }
            }

            "writing-mode", "-epub-writing-mode", "-webkit-writing-mode" -> {
                if (lower.contains("vertical") || lower.contains("horizontal")) {
                    style.writingMode = lower
                }
            }

            "page-break-before", "break-before" -> {
                if (lower == "always" || lower == "page" || lower == "left" || lower == "right") {
                    style.pageBreakBefore = true
                }
            }
        }
    }

    private fun applyFontShorthand(
        value: String,
        style: CSSComputedStyle,
        parentFontEm: Double,
        parentStyle: CSSComputedStyle?
    ) {
        for (tok in tokenizeCSSValues(value)) {
            val tl = tok.lowercase(Locale.ROOT)
            when {
                tl == "italic" || tl == "oblique" -> style.fontStyleItalic = true
                tl == "bold" || tl == "bolder" || tl == "700" || tl == "800" || tl == "900" -> {
                    style.fontWeight = parseFontWeight(tl, parentStyle?.fontWeight)
                }
                tok.contains('/') -> {
                    val parts = tok.split('/', limit = 2)
                    parseFontSizeEm(parts[0], parentFontEm)?.let { sz ->
                        style.fontSizeEm = sz.coerceIn(0.55, 3.5)
                        style.hasExplicitFontSize = true
                    }
                    if (parts.size == 2) {
                        parseLineHeight(parts[1], style.fontSizeEm)?.let { lh ->
                            style.lineHeight = lh.coerceIn(1.0, 3.0)
                        }
                    }
                }
                else -> {
                    parseFontSizeEm(tok, parentFontEm)?.let { sz ->
                        style.fontSizeEm = sz.coerceIn(0.55, 3.5)
                        style.hasExplicitFontSize = true
                    }
                }
            }
        }
    }

    private fun parseBorderShorthand(value: String, currentFontEm: Double): BorderSideState {
        val lower = value.trim().lowercase(Locale.ROOT)
        if (lower == "none" || lower == "0" || lower == "hidden") {
            return BorderSideState(widthPt = 0.0, style = "none", colorHex = null)
        }
        val side = BorderSideState()
        for (tok in tokenizeCSSValues(value)) {
            val tl = tok.lowercase(Locale.ROOT)
            when {
                tl in BORDER_STYLES -> side.style = tl
                else -> {
                    val w = parseBorderWidthPt(tok, currentFontEm)
                    if (w != null) {
                        side.widthPt = w
                    } else {
                        parseColorHex(tok)?.let { side.colorHex = it }
                    }
                }
            }
        }
        return side
    }

    private fun applyBorderSide(parsed: BorderSideState, target: BorderSideState) {
        if (parsed.style == "none" || parsed.style == "hidden" || parsed.widthPt == 0.0) {
            target.widthPt = 0.0
            target.style = "none"
            target.colorHex = null
            return
        }
        parsed.widthPt?.let { target.widthPt = it }
        parsed.style?.let { target.style = it }
        parsed.colorHex?.let { target.colorHex = it }
    }

    private data class FourBox<T>(val top: T?, val right: T?, val bottom: T?, val left: T?)

    private fun <T> expandFourBoxValues(values: List<T?>): FourBox<T>? = when (values.size) {
        1 -> FourBox(values[0], values[0], values[0], values[0])
        2 -> FourBox(values[0], values[1], values[0], values[1])
        3 -> FourBox(values[0], values[1], values[2], values[1])
        in 4..Int.MAX_VALUE -> FourBox(values[0], values[1], values[2], values[3])
        else -> null
    }

    // MARK: - String Helpers

    private fun stripComments(css: String): String {
        if (!css.contains("/*")) return css
        val out = StringBuilder(css.length)
        val n = css.length
        var i = 0
        var inQuote: Char? = null
        while (i < n) {
            val c = css[i]
            if (inQuote != null) {
                out.append(c)
                if (c == '\\' && i + 1 < n) {
                    i++
                    out.append(css[i])
                } else if (c == inQuote) {
                    inQuote = null
                }
                i++
                continue
            }
            if (c == '"' || c == '\'') {
                inQuote = c
                out.append(c)
                i++
            } else if (c == '/' && i + 1 < n && css[i + 1] == '*') {
                i += 2
                while (i + 1 < n && !(css[i] == '*' && css[i + 1] == '/')) {
                    i++
                }
                i = min(n, i + 2)
                out.append(' ')
            } else {
                out.append(c)
                i++
            }
        }
        return out.toString()
    }

    private fun tokenizeCSSValues(raw: String): List<String> {
        val tokens = mutableListOf<String>()
        val current = StringBuilder()
        var parenDepth = 0
        var inQuote: Char? = null

        for (ch in raw) {
            if (inQuote != null) {
                current.append(ch)
                if (ch == inQuote) inQuote = null
                continue
            }
            when {
                ch == '"' || ch == '\'' -> {
                    inQuote = ch
                    current.append(ch)
                }
                ch == '(' -> {
                    parenDepth++
                    current.append(ch)
                }
                ch == ')' -> {
                    parenDepth = max(0, parenDepth - 1)
                    current.append(ch)
                }
                ch.isWhitespace() && parenDepth == 0 -> {
                    if (current.isNotEmpty()) {
                        tokens.add(current.toString())
                        current.setLength(0)
                    }
                }
                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) tokens.add(current.toString())
        return tokens
    }

    private fun extractImportURL(prelude: String): String? {
        extractFirstCSSURL(prelude)?.let { return it }
        val afterImport = prelude.drop("@import".length).trim()
        if (afterImport.isNotEmpty() && (afterImport[0] == '"' || afterImport[0] == '\'')) {
            val quote = afterImport[0]
            val end = afterImport.indexOf(quote, startIndex = 1)
            if (end > 1) return afterImport.substring(1, end)
        }
        return null
    }

    private fun extractFirstCSSURL(text: String): String? {
        val m = CSS_URL_REGEX.find(text) ?: return null
        return m.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }
    }

    companion object {
        private val IMPORTANT_SUFFIX_REGEX = Regex("""!\s*important\s*$""")
        private val CSS_URL_REGEX = Regex("""url\(\s*['"]?([^'")]+)['"]?\s*\)""", RegexOption.IGNORE_CASE)
        private val BORDER_STYLES = setOf(
            "none", "hidden", "solid", "dotted", "dashed", "double", "groove", "ridge", "inset", "outset"
        )

        fun parseFontSizeEm(raw: String, parentEm: Double = 1.0): Double? {
            val s = raw.trim().lowercase(Locale.ROOT)
            when (s) {
                "xx-small" -> return 0.6
                "x-small" -> return 0.75
                "small" -> return 0.89
                "medium" -> return 1.0
                "large" -> return 1.2
                "x-large" -> return 1.5
                "xx-large" -> return 2.0
                "xxx-large" -> return 2.5
                "smaller" -> return parentEm * 0.85
                "larger" -> return parentEm * 1.2
                "inherit" -> return parentEm
            }
            if (s.endsWith("%")) s.dropLast(1).toDoubleOrNull()?.let { return parentEm * (it / 100.0) }
            if (s.endsWith("rem")) s.dropLast(3).toDoubleOrNull()?.let { return it }
            if (s.endsWith("em")) s.dropLast(2).toDoubleOrNull()?.let { return parentEm * it }
            if (s.endsWith("px")) s.dropLast(2).toDoubleOrNull()?.let { return it / 16.0 }
            if (s.endsWith("pt")) s.dropLast(2).toDoubleOrNull()?.let { return it / 12.0 }
            return null
        }

        fun parseLengthEm(raw: String, currentFontEm: Double = 1.0): Double? {
            val s = raw.trim().lowercase(Locale.ROOT)
            if (s == "0" || s == "0px" || s == "0pt" || s == "0em" || s == "0rem" || s == "0%") return 0.0
            if (s == "auto" || s == "none") return null
            if (s.endsWith("rem")) s.dropLast(3).toDoubleOrNull()?.let { return it }
            if (s.endsWith("em")) s.dropLast(2).toDoubleOrNull()?.let { return it * max(0.5, currentFontEm) }
            if (s.endsWith("ex")) s.dropLast(2).toDoubleOrNull()?.let { return it * 0.5 * max(0.5, currentFontEm) }
            if (s.endsWith("ch")) s.dropLast(2).toDoubleOrNull()?.let { return it * 0.55 * max(0.5, currentFontEm) }
            if (s.endsWith("px")) s.dropLast(2).toDoubleOrNull()?.let { return it / 16.0 }
            if (s.endsWith("pt")) s.dropLast(2).toDoubleOrNull()?.let { return it / 12.0 }
            if (s.endsWith("cm")) s.dropLast(2).toDoubleOrNull()?.let { return it * 2.36 }
            if (s.endsWith("mm")) s.dropLast(2).toDoubleOrNull()?.let { return it * 0.236 }
            if (s.endsWith("in")) s.dropLast(2).toDoubleOrNull()?.let { return it * 6.0 }
            if (s.endsWith("%")) s.dropLast(1).toDoubleOrNull()?.let { return (it / 100.0) * 32.0 }
            return null
        }

        fun parseBorderWidthPt(raw: String, currentFontEm: Double = 1.0): Double? {
            val s = raw.trim().lowercase(Locale.ROOT)
            when (s) {
                "0", "0px", "0pt", "0em", "0rem", "none" -> return 0.0
                "thin" -> return 1.0
                "medium" -> return 2.5
                "thick" -> return 4.5
            }
            if (s.endsWith("px")) s.dropLast(2).toDoubleOrNull()?.let {
                return if (it <= 0.0) 0.0 else (it * 0.85).coerceIn(0.75, 36.0)
            }
            if (s.endsWith("pt")) s.dropLast(2).toDoubleOrNull()?.let {
                return if (it <= 0.0) 0.0 else it.coerceIn(0.75, 36.0)
            }
            if (s.endsWith("rem")) s.dropLast(3).toDoubleOrNull()?.let {
                return if (it <= 0.0) 0.0 else (it * 16.0).coerceIn(0.75, 36.0)
            }
            if (s.endsWith("em")) s.dropLast(2).toDoubleOrNull()?.let {
                return if (it <= 0.0) 0.0 else (it * 16.0 * max(0.6, currentFontEm)).coerceIn(0.75, 36.0)
            }
            if (s.endsWith("mm")) s.dropLast(2).toDoubleOrNull()?.let {
                return if (it <= 0.0) 0.0 else (it * 2.83).coerceIn(0.75, 36.0)
            }
            return null
        }

        fun parseFontWeight(lower: String, parentWeight: Int? = null): Int? = when (lower) {
            "normal" -> 400
            "bold" -> 700
            "bolder" -> min(900, (parentWeight ?: 400) + 200)
            "lighter" -> max(100, (parentWeight ?: 400) - 200)
            "inherit" -> parentWeight
            else -> lower.toIntOrNull()?.takeIf { it in 100..900 }
        }

        fun parseLineHeight(raw: String, currentFontEm: Double = 1.0): Double? {
            val s = raw.trim().lowercase(Locale.ROOT)
            s.toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it }
            if (s.endsWith("%")) s.dropLast(1).toDoubleOrNull()?.takeIf { it > 0.0 }?.let { return it / 100.0 }
            parseLengthEm(s, currentFontEm)?.takeIf { it > 0.0 }?.let { return it / max(0.5, currentFontEm) }
            return null
        }

        /**
         * Parses `#RGB`, `#RGBA`, `#RRGGBB`, `#RRGGBBAA`, `rgb()`, `rgba()`, `hsl()`, `hsla()`,
         * and CSS named colors into normalized `#RRGGBB` or `#RRGGBBAA`.
         */
        fun parseColorHex(raw: String): String? {
            val s = raw.trim().lowercase(Locale.ROOT)
            if (s.isEmpty() || s == "transparent" || s == "inherit" || s == "initial" || s == "unset" || s == "currentcolor") {
                return null
            }

            if (s.startsWith("#")) {
                val hex = s.substring(1)
                if (!hex.all { it in '0'..'9' || it in 'a'..'f' }) return null
                return when (hex.length) {
                    3 -> "#${hex[0]}${hex[0]}${hex[1]}${hex[1]}${hex[2]}${hex[2]}".uppercase(Locale.ROOT)
                    4 -> {
                        if (hex[3] == '0') return null
                        "#${hex[0]}${hex[0]}${hex[1]}${hex[1]}${hex[2]}${hex[2]}${hex[3]}${hex[3]}".uppercase(Locale.ROOT)
                    }
                    6 -> "#${hex.uppercase(Locale.ROOT)}"
                    8 -> {
                        if (hex.substring(6, 8) == "00") return null
                        "#${hex.uppercase(Locale.ROOT)}"
                    }
                    else -> null
                }
            }

            if ((s.startsWith("rgb(") || s.startsWith("rgba(")) && s.endsWith(")")) {
                val openIdx = s.indexOf('(')
                val inner = s.substring(openIdx + 1, s.length - 1)
                val parts = inner.replace('/', ' ').replace(',', ' ').trim().split(Regex("\\s+"))
                if (parts.size < 3) return null

                fun parseChannel(tok: String): Int? = when {
                    tok.endsWith("%") -> tok.dropLast(1).toDoubleOrNull()?.let { (it * 2.55).roundToInt().coerceIn(0, 255) }
                    else -> tok.toDoubleOrNull()?.roundToInt()?.coerceIn(0, 255)
                }

                val r = parseChannel(parts[0]) ?: return null
                val g = parseChannel(parts[1]) ?: return null
                val b = parseChannel(parts[2]) ?: return null

                if (parts.size >= 4) {
                    val aTok = parts[3]
                    val alpha = when {
                        aTok.endsWith("%") -> (aTok.dropLast(1).toDoubleOrNull() ?: 100.0).coerceIn(0.0, 100.0) / 100.0
                        else -> (aTok.toDoubleOrNull() ?: 1.0).coerceIn(0.0, 1.0)
                    }
                    if (alpha <= 0.01) return null
                    if (alpha < 0.995) {
                        val aByte = (alpha * 255.0).roundToInt().coerceIn(1, 255)
                        return String.format(Locale.ROOT, "#%02X%02X%02X%02X", r, g, b, aByte)
                    }
                }
                return String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b)
            }

            if ((s.startsWith("hsl(") || s.startsWith("hsla(")) && s.endsWith(")")) {
                val openIdx = s.indexOf('(')
                val inner = s.substring(openIdx + 1, s.length - 1)
                val parts = inner.replace('/', ' ').replace(',', ' ').trim().split(Regex("\\s+"))
                if (parts.size < 3) return null
                val hRaw = parts[0].replace("deg", "").toDoubleOrNull() ?: return null
                if (!parts[1].endsWith("%") || !parts[2].endsWith("%")) return null
                val sPct = parts[1].dropLast(1).toDoubleOrNull() ?: return null
                val lPct = parts[2].dropLast(1).toDoubleOrNull() ?: return null

                val h = (((hRaw % 360.0) + 360.0) % 360.0) / 360.0
                val sat = (sPct / 100.0).coerceIn(0.0, 1.0)
                val lig = (lPct / 100.0).coerceIn(0.0, 1.0)
                val (r, g, b) = hslToRgb(h, sat, lig)

                if (parts.size >= 4) {
                    val aTok = parts[3]
                    val alpha = if (aTok.endsWith("%")) {
                        (aTok.dropLast(1).toDoubleOrNull() ?: 100.0) / 100.0
                    } else {
                        aTok.toDoubleOrNull() ?: 1.0
                    }
                    if (alpha <= 0.01) return null
                    if (alpha < 0.995) {
                        val aByte = (alpha * 255.0).roundToInt().coerceIn(1, 255)
                        return String.format(Locale.ROOT, "#%02X%02X%02X%02X", r, g, b, aByte)
                    }
                }
                return String.format(Locale.ROOT, "#%02X%02X%02X", r, g, b)
            }

            return NAMED_COLORS[s]
        }

        private fun hslToRgb(h: Double, s: Double, l: Double): Triple<Int, Int, Int> {
            if (s == 0.0) {
                val v = (l * 255.0).roundToInt().coerceIn(0, 255)
                return Triple(v, v, v)
            }
            fun hue2rgb(p: Double, q: Double, tIn: Double): Double {
                var t = tIn
                if (t < 0.0) t += 1.0
                if (t > 1.0) t -= 1.0
                return when {
                    t < 1.0 / 6.0 -> p + (q - p) * 6.0 * t
                    t < 0.5 -> q
                    t < 2.0 / 3.0 -> p + (q - p) * (2.0 / 3.0 - t) * 6.0
                    else -> p
                }
            }
            val q = if (l < 0.5) l * (1.0 + s) else l + s - l * s
            val p = 2.0 * l - q
            val r = (hue2rgb(p, q, h + 1.0 / 3.0) * 255.0).roundToInt().coerceIn(0, 255)
            val g = (hue2rgb(p, q, h) * 255.0).roundToInt().coerceIn(0, 255)
            val b = (hue2rgb(p, q, h - 1.0 / 3.0) * 255.0).roundToInt().coerceIn(0, 255)
            return Triple(r, g, b)
        }

        private val NAMED_COLORS: Map<String, String> = mapOf(
            "aliceblue" to "#F0F8FF", "antiquewhite" to "#FAEBD7", "aqua" to "#00FFFF", "aquamarine" to "#7FFFD4",
            "azure" to "#F0FFFF", "beige" to "#F5F5DC", "bisque" to "#FFE4C4", "black" to "#000000",
            "blanchedalmond" to "#FFEBCD", "blue" to "#0000FF", "blueviolet" to "#8A2BE2", "brown" to "#A52A2A",
            "burlywood" to "#DEB887", "cadetblue" to "#5F9EA0", "chartreuse" to "#7FFF00", "chocolate" to "#D2691E",
            "coral" to "#FF7F50", "cornflowerblue" to "#6495ED", "cornsilk" to "#FFF8DC", "crimson" to "#DC143C",
            "cyan" to "#00FFFF", "darkblue" to "#00008B", "darkcyan" to "#008B8B", "darkgoldenrod" to "#B8860B",
            "darkgray" to "#A9A9A9", "darkgreen" to "#006400", "darkgrey" to "#A9A9A9", "darkkhaki" to "#BDB76B",
            "darkmagenta" to "#8B008B", "darkolivegreen" to "#556B2F", "darkorange" to "#FF8C00", "darkorchid" to "#9932CC",
            "darkred" to "#8B0000", "darksalmon" to "#E9967A", "darkseagreen" to "#8FBC8F", "darkslateblue" to "#483D8B",
            "darkslategray" to "#2F4F4F", "darkslategrey" to "#2F4F4F", "darkturquoise" to "#00CED1", "darkviolet" to "#9400D3",
            "deeppink" to "#FF1493", "deepskyblue" to "#00BFFF", "dimgray" to "#696969", "dimgrey" to "#696969",
            "dodgerblue" to "#1E90FF", "firebrick" to "#B22222", "floralwhite" to "#FFFAF0", "forestgreen" to "#228B22",
            "fuchsia" to "#FF00FF", "gainsboro" to "#DCDCDC", "ghostwhite" to "#F8F8FF", "gold" to "#FFD700",
            "goldenrod" to "#DAA520", "gray" to "#808080", "green" to "#008000", "greenyellow" to "#ADFF2F",
            "grey" to "#808080", "honeydew" to "#F0FFF0", "hotpink" to "#FF69B4", "indianred" to "#CD5C5C",
            "indigo" to "#4B0082", "ivory" to "#FFFFF0", "khaki" to "#F0E68C", "lavender" to "#E6E6FA",
            "lavenderblush" to "#FFF0F5", "lawngreen" to "#7CFC00", "lemonchiffon" to "#FFFACD", "lightblue" to "#ADD8E6",
            "lightcoral" to "#F08080", "lightcyan" to "#E0FFFF", "lightgoldenrodyellow" to "#FAFAD2", "lightgray" to "#D3D3D3",
            "lightgreen" to "#90EE90", "lightgrey" to "#D3D3D3", "lightpink" to "#FFB6C1", "lightsalmon" to "#FFA07A",
            "lightseagreen" to "#20B2AA", "lightskyblue" to "#87CEFA", "lightslategray" to "#778899", "lightslategrey" to "#778899",
            "lightsteelblue" to "#B0C4DE", "lightyellow" to "#FFFFE0", "lime" to "#00FF00", "limegreen" to "#32CD32",
            "linen" to "#FAF0E6", "magenta" to "#FF00FF", "maroon" to "#800000", "mediumaquamarine" to "#66CDAA",
            "mediumblue" to "#0000CD", "mediumorchid" to "#BA55D3", "mediumpurple" to "#9370DB", "mediumseagreen" to "#3CB371",
            "mediumslateblue" to "#7B68EE", "mediumspringgreen" to "#00FA9A", "mediumturquoise" to "#48D1CC", "mediumvioletred" to "#C71585",
            "midnightblue" to "#191970", "mintcream" to "#F5FFFA", "mistyrose" to "#FFE4E1", "moccasin" to "#FFE4B5",
            "navajowhite" to "#FFDEAD", "navy" to "#000080", "oldlace" to "#FDF5E6", "olive" to "#808000",
            "olivedrab" to "#6B8E23", "orange" to "#FFA500", "orangered" to "#FF4500", "orchid" to "#DA70D6",
            "palegoldenrod" to "#EEE8AA", "palegreen" to "#98FB98", "paleturquoise" to "#AFEEEE", "palevioletred" to "#DB7093",
            "papayawhip" to "#FFEFD5", "peachpuff" to "#FFDAB9", "peru" to "#CD853F", "pink" to "#FFC0CB",
            "plum" to "#DDA0DD", "powderblue" to "#B0E0E6", "purple" to "#800080", "rebeccapurple" to "#663399",
            "red" to "#FF0000", "rosybrown" to "#BC8F8F", "royalblue" to "#4169E1", "saddlebrown" to "#8B4513",
            "salmon" to "#FA8072", "sandybrown" to "#F4A460", "seagreen" to "#2E8B57", "seashell" to "#FFF5EE",
            "sienna" to "#A0522D", "silver" to "#C0C0C0", "skyblue" to "#87CEEB", "slateblue" to "#6A5ACD",
            "slategray" to "#708090", "slategrey" to "#708090", "snow" to "#FFFAFA", "springgreen" to "#00FF7F",
            "steelblue" to "#4682B4", "tan" to "#D2B48C", "teal" to "#008080", "thistle" to "#D8BFD8",
            "tomato" to "#FF6347", "turquoise" to "#40E0D0", "violet" to "#EE82EE", "wheat" to "#F5DEB3",
            "white" to "#FFFFFF", "whitesmoke" to "#F5F5F5", "yellow" to "#FFFF00", "yellowgreen" to "#9ACD32"
        )
    }
}
