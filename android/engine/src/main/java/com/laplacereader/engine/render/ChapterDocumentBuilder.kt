package com.laplacereader.engine.render

import android.graphics.Typeface
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.AbsoluteSizeSpan
import android.text.style.AlignmentSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.SuperscriptSpan
import android.text.style.TypefaceSpan
import android.text.style.URLSpan
import android.text.style.UnderlineSpan
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.ChineseConversionMode
import com.laplacereader.core.model.CodeHighlightTheme
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.TextAlignmentOption
import com.laplacereader.core.model.TranslationDisplayMode
import com.laplacereader.engine.model.BlockTextAlignment
import com.laplacereader.engine.model.BlockVisualStyle
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.model.ContentBlock
import com.laplacereader.engine.model.TextRun
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

// MARK: - Pure-Kotlin Chapter Render Models

enum class ParagraphKind {
    HEADING,
    BODY,
    BLOCKQUOTE,
    CODE_BLOCK,
    IMAGE,
    IMAGE_CAPTION,
    LIST_ITEM,
    HORIZONTAL_RULE,
    TABLE_HEADER,
    TABLE_ROW,
    FOOTNOTE,
    TRANSLATION
}

enum class SemanticDecorationKind(val rawValue: String) {
    QUOTE("quote"),
    CODE("code"),
    TABLE("table"),
    TABLE_HEADER("table-header"),
    TRANSLATION_BAR("bar")
}

data class SemanticDecoration(
    val kind: SemanticDecorationKind,
    val fillColorHex: String? = null,
    val accentColorHex: String? = null,
    val label: String? = null,
    val borderColorHex: String? = null
)

/**
 * Resolved CSS block box geometry & theme-adapted colors.
 * Preserves per-side border styles (including `"double"` right borders on headings)
 * and applies balanced proportional padding caps.
 */
data class ResolvedBoxDecoration(
    val backgroundColorHex: String? = null,
    val borderLeftColorHex: String? = null,
    val borderLeftWidthDp: Double? = null,
    val borderLeftStyle: String? = null,
    val borderRightColorHex: String? = null,
    val borderRightWidthDp: Double? = null,
    val borderRightStyle: String? = null,
    val borderTopColorHex: String? = null,
    val borderTopWidthDp: Double? = null,
    val borderTopStyle: String? = null,
    val borderBottomColorHex: String? = null,
    val borderBottomWidthDp: Double? = null,
    val borderBottomStyle: String? = null,
    val uniformBorderColorHex: String? = null,
    val uniformBorderWidthDp: Double? = null,
    val uniformBorderStyle: String? = null,
    val paddingTopDp: Double = 0.0,
    val paddingBottomDp: Double = 0.0,
    val paddingLeftDp: Double = 0.0,
    val paddingRightDp: Double = 0.0,
    val marginTopDp: Double = 0.0,
    val marginBottomDp: Double = 0.0,
    val marginLeftDp: Double = 0.0,
    val marginRightDp: Double = 0.0
)

data class StyledTextRun(
    val text: String,
    val startInParagraph: Int,
    val endInParagraph: Int,
    val fontSizeSp: Double,
    val fontWeight: Int = 400,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val isUnderline: Boolean = false,
    val underlineColorHex: String? = null,
    val isStrikethrough: Boolean = false,
    val isCode: Boolean = false,
    val isMonospace: Boolean = false,
    val colorHex: String = "#2B2926",
    val backgroundColorHex: String? = null,
    val letterSpacingEm: Double = 0.0,
    val baselineShiftRatio: Double = 0.0,
    val linkHref: String? = null,
    val isExternalLink: Boolean = false,
    val rubyBase: String? = null,
    val rubyText: String? = null,
    val footnoteRef: String? = null,
    val footnoteText: String? = null,
    val anchorId: String? = null
)

data class RenderedNoteSpan(
    val noteId: Long,
    val type: NoteType,
    val colorHex: String,
    val startInParagraph: Int,
    val endInParagraph: Int,
    val startInChapter: Int,
    val endInChapter: Int
)

data class RenderedInlineImage(
    val index: Int,
    val blockIndex: Int,
    val data: ByteArray,
    val alt: String,
    val caption: String?,
    val charRange: IntRange
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RenderedInlineImage) return false
        return index == other.index &&
            blockIndex == other.blockIndex &&
            data.contentEquals(other.data) &&
            alt == other.alt &&
            caption == other.caption &&
            charRange == other.charRange
    }

    override fun hashCode(): Int {
        var result = index
        result = 31 * result + blockIndex
        result = 31 * result + data.contentHashCode()
        result = 31 * result + alt.hashCode()
        result = 31 * result + (caption?.hashCode() ?: 0)
        result = 31 * result + charRange.hashCode()
        return result
    }
}

data class RenderedParagraph(
    val blockIndex: Int,
    val charStart: Int,
    val charEnd: Int,
    val kind: ParagraphKind,
    val alignment: BlockTextAlignment,
    val lineHeightMultiple: Double,
    val paragraphSpacingPx: Double,
    val paragraphSpacingBeforePx: Double,
    val firstLineIndentPx: Double,
    val headIndentPx: Double,
    val tailIndentPx: Double,
    val fontSizeSp: Double,
    val fontWeight: Int,
    val isItalic: Boolean,
    val isMonospace: Boolean,
    val runs: List<StyledTextRun>,
    val boxDecoration: ResolvedBoxDecoration? = null,
    val semanticDecoration: SemanticDecoration? = null,
    val imageData: ByteArray? = null,
    val imageAlt: String = "",
    val imageCaption: String? = null,
    val footnoteId: String? = null,
    val footnoteText: String? = null,
    val anchorId: String? = null,
    val isTranslation: Boolean = false,
    val noteSpans: List<RenderedNoteSpan> = emptyList(),
    val pageBreakBefore: Boolean = false,
    val headingLevel: Int? = null,
    val letterSpacingEm: Double = 0.0,
    val textColorHex: String = "#2B2926",
    val listMarker: String? = null,
    val codeLanguage: String? = null,
    val tableCells: List<String>? = null,
    val layoutDensity: Float = 1f,
    val isDarkTheme: Boolean = false
) {
    val text: String
        get() = if (runs.size == 1) runs[0].text else buildString {
            for (r in runs) append(r.text)
        }

    val charRange: IntRange
        get() = charStart until charEnd

    val length: Int
        get() = (charEnd - charStart).coerceAtLeast(0)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RenderedParagraph) return false
        if (blockIndex != other.blockIndex) return false
        if (charStart != other.charStart) return false
        if (charEnd != other.charEnd) return false
        if (kind != other.kind) return false
        if (alignment != other.alignment) return false
        if (lineHeightMultiple != other.lineHeightMultiple) return false
        if (paragraphSpacingPx != other.paragraphSpacingPx) return false
        if (paragraphSpacingBeforePx != other.paragraphSpacingBeforePx) return false
        if (firstLineIndentPx != other.firstLineIndentPx) return false
        if (headIndentPx != other.headIndentPx) return false
        if (tailIndentPx != other.tailIndentPx) return false
        if (fontSizeSp != other.fontSizeSp) return false
        if (fontWeight != other.fontWeight) return false
        if (isItalic != other.isItalic) return false
        if (isMonospace != other.isMonospace) return false
        if (runs != other.runs) return false
        if (boxDecoration != other.boxDecoration) return false
        if (semanticDecoration != other.semanticDecoration) return false
        if (imageData != null) {
            if (other.imageData == null || !imageData.contentEquals(other.imageData)) return false
        } else if (other.imageData != null) {
            return false
        }
        if (imageAlt != other.imageAlt) return false
        if (imageCaption != other.imageCaption) return false
        if (footnoteId != other.footnoteId) return false
        if (footnoteText != other.footnoteText) return false
        if (anchorId != other.anchorId) return false
        if (isTranslation != other.isTranslation) return false
        if (noteSpans != other.noteSpans) return false
        if (pageBreakBefore != other.pageBreakBefore) return false
        if (headingLevel != other.headingLevel) return false
        if (letterSpacingEm != other.letterSpacingEm) return false
        if (textColorHex != other.textColorHex) return false
        if (listMarker != other.listMarker) return false
        if (codeLanguage != other.codeLanguage) return false
        if (tableCells != other.tableCells) return false
        if (layoutDensity != other.layoutDensity) return false
        if (isDarkTheme != other.isDarkTheme) return false
        return true
    }

    override fun hashCode(): Int {
        var result = blockIndex
        result = 31 * result + charStart
        result = 31 * result + charEnd
        result = 31 * result + kind.hashCode()
        result = 31 * result + alignment.hashCode()
        result = 31 * result + lineHeightMultiple.hashCode()
        result = 31 * result + paragraphSpacingPx.hashCode()
        result = 31 * result + paragraphSpacingBeforePx.hashCode()
        result = 31 * result + firstLineIndentPx.hashCode()
        result = 31 * result + headIndentPx.hashCode()
        result = 31 * result + tailIndentPx.hashCode()
        result = 31 * result + fontSizeSp.hashCode()
        result = 31 * result + fontWeight
        result = 31 * result + isItalic.hashCode()
        result = 31 * result + isMonospace.hashCode()
        result = 31 * result + runs.hashCode()
        result = 31 * result + (boxDecoration?.hashCode() ?: 0)
        result = 31 * result + (semanticDecoration?.hashCode() ?: 0)
        result = 31 * result + (imageData?.contentHashCode() ?: 0)
        result = 31 * result + imageAlt.hashCode()
        result = 31 * result + (imageCaption?.hashCode() ?: 0)
        result = 31 * result + (footnoteId?.hashCode() ?: 0)
        result = 31 * result + (footnoteText?.hashCode() ?: 0)
        result = 31 * result + (anchorId?.hashCode() ?: 0)
        result = 31 * result + isTranslation.hashCode()
        result = 31 * result + noteSpans.hashCode()
        result = 31 * result + pageBreakBefore.hashCode()
        result = 31 * result + (headingLevel ?: 0)
        result = 31 * result + letterSpacingEm.hashCode()
        result = 31 * result + textColorHex.hashCode()
        result = 31 * result + (listMarker?.hashCode() ?: 0)
        result = 31 * result + (codeLanguage?.hashCode() ?: 0)
        result = 31 * result + (tableCells?.hashCode() ?: 0)
        result = 31 * result + layoutDensity.hashCode()
        result = 31 * result + isDarkTheme.hashCode()
        return result
    }
}

data class ChapterRenderModel(
    val plainText: String,
    val paragraphs: List<RenderedParagraph>,
    val blockRanges: Map<Int, IntRange>,
    val inlineImages: List<RenderedInlineImage>,
    val footnotes: Map<String, String>,
    val noteRanges: Map<Long, IntRange>,
    val anchorRanges: Map<String, IntRange>,
    val resolvedAccentHex: String,
    val chapterIndex: Int = 0,
    val isCJK: Boolean = false,
    val isDarkTheme: Boolean = false,
    val isMonochromeTheme: Boolean = false,
    val backgroundColorHex: String = "#F8F5EE",
    val textColorHex: String = "#2B2926",
    val layoutDensity: Float = 1f
)

// MARK: - Lightweight Android Span Metadata Markers

data class LaPlaceLinkMarker(val href: String, val isExternal: Boolean)
data class LaPlaceNoteMarker(val noteId: Long, val type: NoteType, val colorHex: String)
data class LaPlaceFootnoteMarker(val footnoteId: String, val footnoteText: String?)
data class LaPlaceRubyMarker(val rubyBase: String?, val rubyText: String)

enum class ColorAdaptationRole {
    FOREGROUND,
    BACKGROUND,
    BORDER
}

// MARK: - Chapter Document Builder

/**
 * Pure-Kotlin typography & chapter document model builder ported faithfully from macOS
 * `AttributedChapterBuilder.swift`, plus Android `SpannableStringBuilder` bridge helpers.
 *
 * Typography guarantees:
 * 1. User `style.lineHeight`, explicit `style.textAlignment` (`AUTO` defaults to `JUSTIFY`
 *    on body prose while honoring CSS), `style.paragraphSpacing`, `style.indent`, and
 *    `style.letterSpacing` ALWAYS govern body prose (never crushed by book CSS such as
 *    EasyPub `p { line-height: 100%; }` or `p { margin: 1em 0; }`).
 * 2. Dark / OLED / E-Ink WCAG 2.1 contrast adaptation for EPUB CSS foreground, background,
 *    and border colors (`adaptColorForTheme`).
 * 3. Heading CSS box padding caps & double right-border preservation (`borderRightStyle`).
 * 4. Built-in neutral theme (`paperLight`, `charcoalDark`, `oledBlack`) accent inheritance.
 * 5. Full support for code syntax highlighting, tables, blockquotes, horizontal rules,
 *    footnotes, inline images, bilingual translation modes, Chinese S2T/T2S conversion, and notes.
 */
object ChapterDocumentBuilder {

    const val IMAGE_OBJECT_REPLACEMENT_CHAR: String = "\uFFFC"
    private const val BRAND_ACCENT_HEX: String = "5B5BD6"

    private val STOCK_NEUTRAL_ACCENTS: Set<String> = setOf(
        "",
        ReadTheme.paperLight.cleanAccentColorHex,
        ReadTheme.charcoalDark.cleanAccentColorHex,
        ReadTheme.oledBlack.cleanAccentColorHex,
        "0A84FF",
        "007AFF"
    )

    fun build(
        chapter: BookChapter,
        style: BookStyle = BookStyle(),
        theme: ReadTheme = ReadTheme.paperLight,
        notes: List<BookNote> = emptyList(),
        bilingualTranslations: Map<Int, String> = emptyMap(),
        translationMode: TranslationDisplayMode = TranslationDisplayMode.OFF,
        appAccentColorHex: String? = null,
        eInkMode: Boolean = false,
        density: Float = 1f
    ): ChapterRenderModel = build(
        blocks = chapter.blocks,
        chapterIndex = chapter.index,
        chapterFootnotes = chapter.footnotes,
        blockStyles = chapter.blockStyles,
        anchorBlockIndices = chapter.anchorBlockIndices,
        style = style,
        theme = theme,
        notes = notes,
        bilingualTranslations = bilingualTranslations,
        translationMode = translationMode,
        appAccentColorHex = appAccentColorHex,
        eInkMode = eInkMode,
        density = density
    )

    fun build(
        blocks: List<ContentBlock>,
        chapterIndex: Int = 0,
        chapterFootnotes: Map<String, String> = emptyMap(),
        blockStyles: Map<Int, BlockVisualStyle> = emptyMap(),
        anchorBlockIndices: Map<String, Int> = emptyMap(),
        style: BookStyle = BookStyle(),
        theme: ReadTheme = ReadTheme.paperLight,
        notes: List<BookNote> = emptyList(),
        bilingualTranslations: Map<Int, String> = emptyMap(),
        translationMode: TranslationDisplayMode = TranslationDisplayMode.OFF,
        appAccentColorHex: String? = null,
        eInkMode: Boolean = false,
        density: Float = 1f
    ): ChapterRenderModel {
        val safeDensity = density.coerceAtLeast(0.5f)
        val densityD = safeDensity.toDouble()
        val fontSize = style.fontSize.coerceIn(10.0, 64.0)
        val isCJK = detectCJK(blocks)

        val isThemeAlreadyMonochrome = isMonochromeTheme(theme, eInkMode = false)
        val isMonochrome = eInkMode || isThemeAlreadyMonochrome
        val effectiveTheme = if (eInkMode && !isThemeAlreadyMonochrome) {
            ReadTheme(
                id = theme.id,
                name = theme.name,
                backgroundColorHex = "FFFFFF",
                textColorHex = "000000",
                accentColorHex = "111111",
                isDark = false
            )
        } else {
            theme
        }

        val resolvedAccentHex = resolveThemeAccentHex(
            theme = effectiveTheme,
            appAccentColorHex = appAccentColorHex,
            eInkMode = eInkMode
        )

        val textColorArgb = CodeSyntaxHighlighter.parseColorArgb(effectiveTheme.textColorHex)
            ?: if (effectiveTheme.isDark) 0xFFFFFFFF.toInt() else 0xFF2B2926.toInt()
        val backgroundColorArgb = CodeSyntaxHighlighter.parseColorArgb(effectiveTheme.backgroundColorHex)
            ?: if (effectiveTheme.isDark) 0xFF000000.toInt() else 0xFFF8F5EE.toInt()
        val accentColorArgb = CodeSyntaxHighlighter.parseColorArgb(resolvedAccentHex)
            ?: 0xFF5B5BD6.toInt()

        val textColorHex = CodeSyntaxHighlighter.formatColorHex(textColorArgb)
        val backgroundColorHex = CodeSyntaxHighlighter.formatColorHex(backgroundColorArgb)
        val mutedColorArgb = withAlpha(textColorArgb, 0.68)
        val mutedColorHex = CodeSyntaxHighlighter.formatColorHex(mutedColorArgb)
        val codeBgInlineArgb = withAlpha(textColorArgb, if (effectiveTheme.isDark) 0.10 else 0.065)
        val codeBgInlineHex = CodeSyntaxHighlighter.formatColorHex(codeBgInlineArgb)

        val codePalette = CodeSyntaxHighlighter.palette(
            theme = style.codeHighlightTheme,
            isDarkTheme = effectiveTheme.isDark
        )
        val codeBlockBgHex = if (style.codeHighlightTheme == CodeHighlightTheme.AUTO) {
            CodeSyntaxHighlighter.formatColorHex(
                blendColors(textColorArgb, backgroundColorArgb, if (effectiveTheme.isDark) 0.075 else 0.055)
            )
        } else {
            codePalette.backgroundColorHex
        }

        val defaultAlignment = blockAlignmentFromOption(style.textAlignment)
        val lineHeightMultiple = style.lineHeight.coerceIn(1.0, 3.0)
        val paragraphSpacingDp = style.paragraphSpacing.coerceAtLeast(0.0)
        val userKernPt = style.letterSpacing
        val firstLineIndentDp = style.indent.coerceAtLeast(0.0) * fontSize

        fun convertText(raw: String): String =
            ChineseTextConverter.convert(raw, style.chineseConversion)

        fun resolvedLetterSpacingEm(alignment: BlockTextAlignment, blockStyle: BlockVisualStyle?): Double {
            if (userKernPt != 0.0) {
                return userKernPt / fontSize
            }
            if (style.useBookStyles) {
                val cssLS = blockStyle?.letterSpacingEm
                if (cssLS != null && abs(cssLS) > 0.001) {
                    return cssLS
                }
            }
            return if (isCJK && alignment != BlockTextAlignment.JUSTIFY) 0.025 else 0.0
        }

        val footnotes = LinkedHashMap<String, String>(chapterFootnotes)
        for (block in blocks) {
            if (block is ContentBlock.Footnote && !footnotes.containsKey(block.id)) {
                footnotes[block.id] = block.text
            }
        }

        val paragraphs = mutableListOf<RenderedParagraph>()
        val textBuilder = StringBuilder()
        val blockRanges = LinkedHashMap<Int, IntRange>()
        val inlineImages = mutableListOf<RenderedInlineImage>()
        val anchorRanges = LinkedHashMap<String, IntRange>()

        fun appendParagraph(
            blockIndex: Int,
            kind: ParagraphKind,
            alignment: BlockTextAlignment,
            lineHeight: Double,
            spacingAfterDp: Double,
            spacingBeforeDp: Double,
            firstLineIndentDpVal: Double,
            headIndentDpVal: Double,
            tailIndentDpVal: Double,
            fontSizeSp: Double,
            fontWeight: Int,
            isItalic: Boolean,
            isMonospace: Boolean,
            runs: List<StyledTextRun>,
            boxDecoration: ResolvedBoxDecoration? = null,
            semanticDecoration: SemanticDecoration? = null,
            imageData: ByteArray? = null,
            imageAlt: String = "",
            imageCaption: String? = null,
            footnoteId: String? = null,
            footnoteText: String? = null,
            anchorId: String? = null,
            isTranslation: Boolean = false,
            pageBreakBefore: Boolean = false,
            headingLevel: Int? = null,
            letterSpacingEm: Double = 0.0,
            paraTextColorHex: String = textColorHex,
            listMarker: String? = null,
            codeLanguage: String? = null,
            tableCells: List<String>? = null
        ): RenderedParagraph {
            if (textBuilder.isNotEmpty()) {
                textBuilder.append('\n')
            }
            val start = textBuilder.length
            for (run in runs) {
                textBuilder.append(run.text)
            }
            val end = textBuilder.length

            // Index run-level anchors
            for (run in runs) {
                val rAnchor = run.anchorId
                if (!rAnchor.isNullOrEmpty() && !anchorRanges.containsKey(rAnchor)) {
                    anchorRanges[rAnchor] = (start + run.startInParagraph) until (start + run.endInParagraph)
                }
            }
            if (!anchorId.isNullOrEmpty() && !anchorRanges.containsKey(anchorId)) {
                anchorRanges[anchorId] = start until end
            }

            val para = RenderedParagraph(
                blockIndex = blockIndex,
                charStart = start,
                charEnd = end,
                kind = kind,
                alignment = alignment,
                lineHeightMultiple = lineHeight,
                paragraphSpacingPx = spacingAfterDp * densityD,
                paragraphSpacingBeforePx = spacingBeforeDp * densityD,
                firstLineIndentPx = firstLineIndentDpVal * densityD,
                headIndentPx = headIndentDpVal * densityD,
                tailIndentPx = tailIndentDpVal * densityD,
                fontSizeSp = fontSizeSp,
                fontWeight = fontWeight,
                isItalic = isItalic,
                isMonospace = isMonospace,
                runs = runs,
                boxDecoration = boxDecoration,
                semanticDecoration = semanticDecoration,
                imageData = imageData,
                imageAlt = imageAlt,
                imageCaption = imageCaption,
                footnoteId = footnoteId,
                footnoteText = footnoteText,
                anchorId = anchorId,
                isTranslation = isTranslation,
                noteSpans = emptyList(),
                pageBreakBefore = pageBreakBefore,
                headingLevel = headingLevel,
                letterSpacingEm = letterSpacingEm,
                textColorHex = paraTextColorHex,
                listMarker = listMarker,
                codeLanguage = codeLanguage,
                tableCells = tableCells,
                layoutDensity = safeDensity,
                isDarkTheme = effectiveTheme.isDark
            )
            paragraphs.add(para)
            return para
        }

        var previousWasHeading = false

        for ((blockIdx, block) in blocks.withIndex()) {
            val blockStyle = blockStyles[blockIdx]
            val pageBreakBeforeBlock = blockIdx > 0 && style.useBookStyles && (blockStyle?.pageBreakBefore == true)
            val boxMetrics = resolveBoxMetrics(
                blockStyle = blockStyle,
                fontSize = fontSize,
                useBookStyles = style.useBookStyles,
                isDark = effectiveTheme.isDark,
                isMonochrome = isMonochrome,
                themeBgArgb = backgroundColorArgb,
                textColorArgb = textColorArgb
            )
            val effectiveBgArgb = boxMetrics?.adaptedBackgroundArgb ?: backgroundColorArgb

            val translation = bilingualTranslations[blockIdx]?.trim()
            val hasTranslation = !translation.isNullOrEmpty()
            val renderOriginal = (translationMode != TranslationDisplayMode.TRANSLATION_ONLY) ||
                !hasTranslation || !block.isTranslatable
            val renderTranslated = hasTranslation &&
                (translationMode == TranslationDisplayMode.BILINGUAL ||
                    translationMode == TranslationDisplayMode.TRANSLATION_ONLY) &&
                block.isTranslatable

            val blockStartParaIndex = paragraphs.size
            val fallbackBlockStartChar = if (textBuilder.isEmpty()) 0 else textBuilder.length + 1
            var thisIsHeading = false
            var pageBreakConsumed = false

            fun consumePageBreak(): Boolean {
                if (pageBreakBeforeBlock && !pageBreakConsumed) {
                    pageBreakConsumed = true
                    return true
                }
                return false
            }

            if (renderOriginal) {
                when (block) {
                    is ContentBlock.Heading -> {
                        thisIsHeading = true
                        val text = convertText(block.text)
                        val spec = headingSpec(block.level, style.headingScale)
                        var headingSize = fontSize * spec.scale
                        if (style.useBookStyles) {
                            blockStyle?.fontSizeScale?.let { scale ->
                                headingSize = (fontSize * scale).coerceIn(fontSize * 0.95, fontSize * 2.5)
                            }
                        }
                        val headingWeight = (if (style.useBookStyles) blockStyle?.fontWeight else null) ?: spec.weight
                        val headingItalic = style.useBookStyles && (blockStyle?.isItalic == true)

                        val align = if (blockStyle?.textAlign != null &&
                            (style.useBookStyles || blockStyle.textAlign == BlockTextAlignment.CENTER || blockStyle.textAlign == BlockTextAlignment.RIGHT)
                        ) {
                            blockStyle.textAlign
                        } else {
                            if (block.level == 1) BlockTextAlignment.LEFT
                            else if (defaultAlignment == BlockTextAlignment.JUSTIFY) BlockTextAlignment.LEFT
                            else defaultAlignment
                        }

                        val headingLineHeight = (if (style.useBookStyles) blockStyle?.lineHeight else null)
                            ?.coerceIn(1.0, 3.0) ?: spec.lineHeight

                        val geom = ParagraphGeometry(
                            spacingBeforeDp = if (blockIdx == 0) 8.0 else max(spec.before, fontSize * spec.beforeEm),
                            spacingAfterDp = max(max(spec.after, fontSize * 0.75), paragraphSpacingDp * 0.8),
                            firstLineIndentDp = 0.0,
                            headIndentDp = 0.0,
                            tailIndentDp = 0.0
                        )
                        val headingBottomBreathing = max(spec.after, fontSize * 0.75)
                        if (boxMetrics != null) {
                            applyBoxGeometry(boxMetrics.decoration, geom, keepFirstLineIndent = false, extraBottomGap = headingBottomBreathing)
                        } else if (style.useBookStyles) {
                            applyCSSMargins(blockStyle, fontSize, geom, isBodyParagraph = false, preserveBottomFloor = true)
                        }

                        var resolvedColorArgb = if (spec.muted) mutedColorArgb else textColorArgb
                        if (style.useBookStyles && blockStyle?.colorHex != null) {
                            CodeSyntaxHighlighter.parseColorArgb(blockStyle.colorHex)?.let { raw ->
                                resolvedColorArgb = adaptForegroundArgb(
                                    raw = raw,
                                    bg = effectiveBgArgb,
                                    fallback = resolvedColorArgb,
                                    isMonochrome = isMonochrome
                                )
                            }
                        }
                        val resolvedColorHex = CodeSyntaxHighlighter.formatColorHex(resolvedColorArgb)

                        val cssLetterEm = if (style.useBookStyles) blockStyle?.letterSpacingEm else null
                        val headingLetterEm = cssLetterEm ?: if (isCJK) {
                            spec.cjkTracking
                        } else {
                            spec.latinTracking + (userKernPt / headingSize)
                        }

                        val run = StyledTextRun(
                            text = text,
                            startInParagraph = 0,
                            endInParagraph = text.length,
                            fontSizeSp = headingSize,
                            fontWeight = headingWeight,
                            isBold = headingWeight >= 600,
                            isItalic = headingItalic,
                            colorHex = resolvedColorHex,
                            letterSpacingEm = headingLetterEm,
                            anchorId = blockStyle?.elementId?.takeIf { it.isNotEmpty() }
                        )

                        appendParagraph(
                            blockIndex = blockIdx,
                            kind = ParagraphKind.HEADING,
                            alignment = align,
                            lineHeight = headingLineHeight,
                            spacingAfterDp = geom.spacingAfterDp,
                            spacingBeforeDp = geom.spacingBeforeDp,
                            firstLineIndentDpVal = geom.firstLineIndentDp,
                            headIndentDpVal = geom.headIndentDp,
                            tailIndentDpVal = geom.tailIndentDp,
                            fontSizeSp = headingSize,
                            fontWeight = headingWeight,
                            isItalic = headingItalic,
                            isMonospace = false,
                            runs = listOf(run),
                            boxDecoration = boxMetrics?.decoration,
                            anchorId = blockStyle?.elementId?.takeIf { it.isNotEmpty() },
                            pageBreakBefore = consumePageBreak(),
                            headingLevel = block.level,
                            letterSpacingEm = headingLetterEm,
                            paraTextColorHex = resolvedColorHex
                        )
                    }

                    is ContentBlock.Paragraph -> {
                        val isLinkItem = blockStyle?.isLinkListItem == true
                        val align = when {
                            isLinkItem -> {
                                val cssAlign = blockStyle?.textAlign
                                if (cssAlign == BlockTextAlignment.CENTER || cssAlign == BlockTextAlignment.RIGHT) {
                                    cssAlign
                                } else {
                                    BlockTextAlignment.LEFT
                                }
                            }
                            style.textAlignment == TextAlignmentOption.AUTO -> {
                                val cssAlign = blockStyle?.textAlign
                                if (cssAlign != null && (style.useBookStyles || cssAlign == BlockTextAlignment.CENTER || cssAlign == BlockTextAlignment.RIGHT)) {
                                    cssAlign
                                } else {
                                    defaultAlignment // JUSTIFY
                                }
                            }
                            else -> {
                                // Explicit user alignment (.LEFT / .JUSTIFY / .CENTER / .RIGHT) ALWAYS wins on body prose.
                                defaultAlignment
                            }
                        }

                        // User `style.lineHeight` ALWAYS governs normal body prose (never crushed by EasyPub `line-height: 100%`).
                        val resolvedLineHeight = when {
                            isLinkItem -> {
                                val linkFloor = lineHeightMultiple.coerceIn(1.3, 1.55)
                                if (style.useBookStyles && blockStyle?.lineHeight != null) {
                                    blockStyle.lineHeight.coerceIn(1.3, 1.55)
                                } else {
                                    linkFloor
                                }
                            }
                            boxMetrics != null && style.useBookStyles && blockStyle?.lineHeight != null -> {
                                blockStyle.lineHeight.coerceIn(1.1, 2.4)
                            }
                            else -> lineHeightMultiple
                        }

                        val resolvedSpacing = if (isLinkItem) {
                            paragraphSpacingDp.coerceIn(5.0, 9.0)
                        } else {
                            paragraphSpacingDp
                        }

                        // Structural first-line indent: user `style.indent` ALWAYS governs normal body prose.
                        val resolvedIndent = when {
                            isLinkItem || align == BlockTextAlignment.CENTER || align == BlockTextAlignment.RIGHT -> 0.0
                            style.useBookStyles && blockStyle?.textIndentEm != null && blockStyle.textIndentEm <= 0.01 -> 0.0
                            boxMetrics != null && style.useBookStyles && blockStyle?.textIndentEm != null ->
                                blockStyle.textIndentEm.coerceIn(0.0, 6.0) * fontSize
                            else -> if (previousWasHeading && !isCJK) 0.0 else firstLineIndentDp
                        }

                        val geom = ParagraphGeometry(
                            spacingBeforeDp = 0.0,
                            spacingAfterDp = resolvedSpacing,
                            firstLineIndentDp = resolvedIndent,
                            headIndentDp = 0.0,
                            tailIndentDp = 0.0
                        )
                        if (boxMetrics != null) {
                            applyBoxGeometry(boxMetrics.decoration, geom, keepFirstLineIndent = resolvedIndent > 0.0)
                        } else if (style.useBookStyles) {
                            applyCSSMargins(blockStyle, fontSize, geom, isBodyParagraph = !isLinkItem)
                        }

                        val letterEm = resolvedLetterSpacingEm(align, blockStyle)
                        val styledRuns = buildStyledRuns(
                            runs = block.runs,
                            blockStyle = blockStyle,
                            baseFontSize = fontSize,
                            baseFontWeight = style.fontWeight,
                            textColorArgb = textColorArgb,
                            accentColorArgb = accentColorArgb,
                            backgroundColorArgb = effectiveBgArgb,
                            codeBackgroundHex = codeBgInlineHex,
                            letterSpacingEm = letterEm,
                            useBookStyles = style.useBookStyles,
                            isDark = effectiveTheme.isDark,
                            isMonochrome = isMonochrome,
                            footnotes = footnotes,
                            convert = ::convertText
                        )

                        if (styledRuns.isNotEmpty()) {
                            appendParagraph(
                                blockIndex = blockIdx,
                                kind = ParagraphKind.BODY,
                                alignment = align,
                                lineHeight = resolvedLineHeight,
                                spacingAfterDp = geom.spacingAfterDp,
                                spacingBeforeDp = geom.spacingBeforeDp,
                                firstLineIndentDpVal = geom.firstLineIndentDp,
                                headIndentDpVal = geom.headIndentDp,
                                tailIndentDpVal = geom.tailIndentDp,
                                fontSizeSp = fontSize,
                                fontWeight = style.fontWeight,
                                isItalic = style.useBookStyles && (blockStyle?.isItalic == true),
                                isMonospace = false,
                                runs = styledRuns,
                                boxDecoration = boxMetrics?.decoration,
                                anchorId = blockStyle?.elementId?.takeIf { it.isNotEmpty() },
                                pageBreakBefore = consumePageBreak(),
                                letterSpacingEm = letterEm,
                                paraTextColorHex = textColorHex
                            )
                        }
                    }

                    is ContentBlock.Blockquote -> {
                        val align = if (style.textAlignment == TextAlignmentOption.AUTO &&
                            blockStyle?.textAlign != null &&
                            (style.useBookStyles || blockStyle.textAlign == BlockTextAlignment.CENTER || blockStyle.textAlign == BlockTextAlignment.RIGHT)
                        ) {
                            blockStyle.textAlign
                        } else {
                            if (defaultAlignment == BlockTextAlignment.JUSTIFY) BlockTextAlignment.LEFT else defaultAlignment
                        }

                        val resolvedLineHeight = if (boxMetrics != null && style.useBookStyles && blockStyle?.lineHeight != null) {
                            blockStyle.lineHeight.coerceIn(1.1, 2.4)
                        } else {
                            lineHeightMultiple
                        }

                        val quoteColorArgb = withAlpha(textColorArgb, 0.82)
                        val quoteColorHex = CodeSyntaxHighlighter.formatColorHex(quoteColorArgb)
                        val letterEm = resolvedLetterSpacingEm(align, blockStyle)
                        val styledRuns = buildStyledRuns(
                            runs = block.runs,
                            blockStyle = blockStyle,
                            baseFontSize = fontSize,
                            baseFontWeight = style.fontWeight,
                            textColorArgb = quoteColorArgb,
                            accentColorArgb = accentColorArgb,
                            backgroundColorArgb = effectiveBgArgb,
                            codeBackgroundHex = codeBgInlineHex,
                            letterSpacingEm = letterEm,
                            useBookStyles = style.useBookStyles,
                            isDark = effectiveTheme.isDark,
                            isMonochrome = isMonochrome,
                            footnotes = footnotes,
                            convert = ::convertText,
                            quoteVoice = true
                        )

                        if (styledRuns.isNotEmpty()) {
                            val fillHex = boxMetrics?.decoration?.backgroundColorHex
                                ?: CodeSyntaxHighlighter.formatColorHex(
                                    withAlpha(accentColorArgb, if (effectiveTheme.isDark) 0.12 else 0.075)
                                )
                            val quoteAccentHex = boxMetrics?.decoration?.borderLeftColorHex
                                ?: CodeSyntaxHighlighter.formatColorHex(withAlpha(accentColorArgb, 0.85))
                            appendParagraph(
                                blockIndex = blockIdx,
                                kind = ParagraphKind.BLOCKQUOTE,
                                alignment = align,
                                lineHeight = resolvedLineHeight,
                                spacingAfterDp = paragraphSpacingDp + 8.0,
                                spacingBeforeDp = 10.0,
                                firstLineIndentDpVal = 26.0,
                                headIndentDpVal = 26.0,
                                tailIndentDpVal = 22.0,
                                fontSizeSp = fontSize,
                                fontWeight = style.fontWeight,
                                isItalic = true,
                                isMonospace = false,
                                runs = styledRuns,
                                boxDecoration = boxMetrics?.decoration,
                                semanticDecoration = SemanticDecoration(
                                    kind = SemanticDecorationKind.QUOTE,
                                    fillColorHex = fillHex,
                                    accentColorHex = quoteAccentHex
                                ),
                                anchorId = blockStyle?.elementId?.takeIf { it.isNotEmpty() },
                                pageBreakBefore = consumePageBreak(),
                                letterSpacingEm = letterEm,
                                paraTextColorHex = quoteColorHex
                            )
                        }
                    }

                    is ContentBlock.CodeBlock -> {
                        val codeFontSize = max(11.5, fontSize * 0.82)
                        val tokens = CodeSyntaxHighlighter.highlight(
                            code = block.code,
                            language = block.language,
                            palette = codePalette
                        )
                        val codeRuns = buildCodeRuns(
                            code = block.code,
                            tokens = tokens,
                            palette = codePalette,
                            fontSizeSp = codeFontSize
                        )
                        val labelText = codeLanguageLabel(block.language)
                        val headerHeightDp = 30.0
                        appendParagraph(
                            blockIndex = blockIdx,
                            kind = ParagraphKind.CODE_BLOCK,
                            alignment = BlockTextAlignment.LEFT,
                            lineHeight = 1.34,
                            spacingAfterDp = max(28.0, paragraphSpacingDp + 18.0),
                            spacingBeforeDp = headerHeightDp + 14.0,
                            firstLineIndentDpVal = 18.0,
                            headIndentDpVal = 18.0,
                            tailIndentDpVal = 18.0,
                            fontSizeSp = codeFontSize,
                            fontWeight = 400,
                            isItalic = false,
                            isMonospace = true,
                            runs = codeRuns,
                            boxDecoration = boxMetrics?.decoration,
                            semanticDecoration = SemanticDecoration(
                                kind = SemanticDecorationKind.CODE,
                                fillColorHex = codeBlockBgHex,
                                accentColorHex = mutedColorHex,
                                label = labelText,
                                borderColorHex = codePalette.borderColorHex
                            ),
                            anchorId = blockStyle?.elementId?.takeIf { it.isNotEmpty() },
                            pageBreakBefore = consumePageBreak(),
                            paraTextColorHex = codePalette.textColorHex,
                            codeLanguage = labelText
                        )
                    }

                    is ContentBlock.Image -> {
                        val imageIdx = inlineImages.count()
                        val hasCaption = !block.caption.isNullOrBlank()
                        if (block.data.isNotEmpty()) {
                            val imgRun = StyledTextRun(
                                text = IMAGE_OBJECT_REPLACEMENT_CHAR,
                                startInParagraph = 0,
                                endInParagraph = 1,
                                fontSizeSp = fontSize,
                                colorHex = textColorHex,
                                anchorId = blockStyle?.elementId?.takeIf { it.isNotEmpty() }
                            )
                            val imgPara = appendParagraph(
                                blockIndex = blockIdx,
                                kind = ParagraphKind.IMAGE,
                                alignment = BlockTextAlignment.CENTER,
                                lineHeight = 1.0,
                                spacingAfterDp = if (hasCaption) 6.0 else max(18.0, paragraphSpacingDp + 6.0),
                                spacingBeforeDp = 14.0,
                                firstLineIndentDpVal = 0.0,
                                headIndentDpVal = 0.0,
                                tailIndentDpVal = 0.0,
                                fontSizeSp = fontSize,
                                fontWeight = 400,
                                isItalic = false,
                                isMonospace = false,
                                runs = listOf(imgRun),
                                imageData = block.data,
                                imageAlt = block.alt,
                                imageCaption = block.caption,
                                anchorId = blockStyle?.elementId?.takeIf { it.isNotEmpty() },
                                pageBreakBefore = consumePageBreak(),
                                paraTextColorHex = textColorHex
                            )
                            inlineImages.add(
                                RenderedInlineImage(
                                    index = imageIdx,
                                    blockIndex = blockIdx,
                                    data = block.data,
                                    alt = block.alt,
                                    caption = block.caption,
                                    charRange = imgPara.charRange
                                )
                            )
                        } else if (block.alt.isNotEmpty()) {
                            val altText = "[${convertText(block.alt)}]"
                            val altRun = StyledTextRun(
                                text = altText,
                                startInParagraph = 0,
                                endInParagraph = altText.length,
                                fontSizeSp = fontSize,
                                isItalic = true,
                                colorHex = mutedColorHex
                            )
                            appendParagraph(
                                blockIndex = blockIdx,
                                kind = ParagraphKind.IMAGE,
                                alignment = BlockTextAlignment.CENTER,
                                lineHeight = 1.35,
                                spacingAfterDp = if (hasCaption) 6.0 else paragraphSpacingDp,
                                spacingBeforeDp = 8.0,
                                firstLineIndentDpVal = 0.0,
                                headIndentDpVal = 0.0,
                                tailIndentDpVal = 0.0,
                                fontSizeSp = fontSize,
                                fontWeight = 400,
                                isItalic = true,
                                isMonospace = false,
                                runs = listOf(altRun),
                                imageAlt = block.alt,
                                imageCaption = block.caption,
                                anchorId = blockStyle?.elementId?.takeIf { it.isNotEmpty() },
                                pageBreakBefore = consumePageBreak(),
                                paraTextColorHex = mutedColorHex
                            )
                        }

                        if (!block.caption.isNullOrBlank()) {
                            val capText = convertText(block.caption)
                            val capSize = max(12.0, fontSize * 0.8)
                            val capLetterEm = (if (isCJK) 0.6 else 0.1) / capSize
                            val capRun = StyledTextRun(
                                text = capText,
                                startInParagraph = 0,
                                endInParagraph = capText.length,
                                fontSizeSp = capSize,
                                isItalic = true,
                                colorHex = mutedColorHex,
                                letterSpacingEm = capLetterEm
                            )
                            appendParagraph(
                                blockIndex = blockIdx,
                                kind = ParagraphKind.IMAGE_CAPTION,
                                alignment = BlockTextAlignment.CENTER,
                                lineHeight = 1.35,
                                spacingAfterDp = max(18.0, paragraphSpacingDp + 6.0),
                                spacingBeforeDp = 0.0,
                                firstLineIndentDpVal = 24.0,
                                headIndentDpVal = 24.0,
                                tailIndentDpVal = 24.0,
                                fontSizeSp = capSize,
                                fontWeight = 400,
                                isItalic = true,
                                isMonospace = false,
                                runs = listOf(capRun),
                                imageAlt = block.alt,
                                imageCaption = capText,
                                pageBreakBefore = consumePageBreak(),
                                letterSpacingEm = capLetterEm,
                                paraTextColorHex = mutedColorHex
                            )
                        }
                    }

                    is ContentBlock.ListItem -> {
                        val suppressMarker = blockStyle?.suppressListMarker == true
                        val nestingLevel = (blockStyle?.listNestingLevel ?: 0).coerceIn(0, 6)
                        val nestingIndent = nestingLevel * max(18.0, fontSize * 1.15)
                        val align = if (style.textAlignment == TextAlignmentOption.AUTO &&
                            blockStyle?.textAlign != null &&
                            (style.useBookStyles || blockStyle.textAlign == BlockTextAlignment.CENTER || blockStyle.textAlign == BlockTextAlignment.RIGHT)
                        ) {
                            blockStyle.textAlign
                        } else {
                            if (defaultAlignment == BlockTextAlignment.JUSTIFY) BlockTextAlignment.LEFT else defaultAlignment
                        }

                        val resolvedLineHeight = if (boxMetrics != null && style.useBookStyles && blockStyle?.lineHeight != null) {
                            blockStyle.lineHeight.coerceIn(1.1, 2.4)
                        } else {
                            lineHeightMultiple
                        }

                        val firstIndent: Double
                        val headIndent: Double
                        if (suppressMarker) {
                            firstIndent = nestingIndent
                            headIndent = nestingIndent
                        } else {
                            val markerWidth = if (block.ordered) max(30.0, fontSize * 1.7) else 26.0
                            val baseLeft = 6.0 + nestingIndent
                            firstIndent = baseLeft
                            headIndent = baseLeft + markerWidth
                        }

                        val geom = ParagraphGeometry(
                            spacingBeforeDp = 0.0,
                            spacingAfterDp = max(4.0, paragraphSpacingDp * 0.5),
                            firstLineIndentDp = firstIndent,
                            headIndentDp = headIndent,
                            tailIndentDp = 0.0
                        )
                        if (boxMetrics != null) {
                            applyBoxGeometry(boxMetrics.decoration, geom, keepFirstLineIndent = !suppressMarker)
                        } else if (style.useBookStyles) {
                            applyCSSMargins(blockStyle, fontSize, geom)
                        }

                        val letterEm = resolvedLetterSpacingEm(align, blockStyle)
                        val combinedRuns = mutableListOf<StyledTextRun>()
                        var offsetCursor = 0
                        var markerString: String? = null
                        if (!suppressMarker) {
                            val marker = if (block.ordered) "${block.index}.\t" else "•\t"
                            markerString = marker.trimEnd('\t')
                            val markerSize = if (block.ordered) fontSize * 0.94 else fontSize * 1.05
                            val markerColor = CodeSyntaxHighlighter.formatColorHex(withAlpha(accentColorArgb, 0.90))
                            combinedRuns.add(
                                StyledTextRun(
                                    text = marker,
                                    startInParagraph = 0,
                                    endInParagraph = marker.length,
                                    fontSizeSp = markerSize,
                                    fontWeight = 700,
                                    isBold = true,
                                    colorHex = markerColor
                                )
                            )
                            offsetCursor = marker.length
                        }

                        val itemRuns = buildStyledRuns(
                            runs = block.runs,
                            blockStyle = blockStyle,
                            baseFontSize = fontSize,
                            baseFontWeight = style.fontWeight,
                            textColorArgb = textColorArgb,
                            accentColorArgb = accentColorArgb,
                            backgroundColorArgb = effectiveBgArgb,
                            codeBackgroundHex = codeBgInlineHex,
                            letterSpacingEm = letterEm,
                            useBookStyles = style.useBookStyles,
                            isDark = effectiveTheme.isDark,
                            isMonochrome = isMonochrome,
                            footnotes = footnotes,
                            convert = ::convertText,
                            initialOffset = offsetCursor
                        )
                        combinedRuns.addAll(itemRuns)

                        if (combinedRuns.isNotEmpty()) {
                            appendParagraph(
                                blockIndex = blockIdx,
                                kind = ParagraphKind.LIST_ITEM,
                                alignment = align,
                                lineHeight = resolvedLineHeight,
                                spacingAfterDp = geom.spacingAfterDp,
                                spacingBeforeDp = geom.spacingBeforeDp,
                                firstLineIndentDpVal = geom.firstLineIndentDp,
                                headIndentDpVal = geom.headIndentDp,
                                tailIndentDpVal = geom.tailIndentDp,
                                fontSizeSp = fontSize,
                                fontWeight = style.fontWeight,
                                isItalic = style.useBookStyles && (blockStyle?.isItalic == true),
                                isMonospace = false,
                                runs = combinedRuns,
                                boxDecoration = boxMetrics?.decoration,
                                anchorId = blockStyle?.elementId?.takeIf { it.isNotEmpty() },
                                pageBreakBefore = consumePageBreak(),
                                letterSpacingEm = letterEm,
                                paraTextColorHex = textColorHex,
                                listMarker = markerString
                            )
                        }
                    }

                    is ContentBlock.HorizontalRule -> {
                        val hrText = "•   •   •"
                        val hrSize = max(11.0, fontSize * 0.6)
                        val hrColorHex = CodeSyntaxHighlighter.formatColorHex(withAlpha(mutedColorArgb, 0.5))
                        val hrRun = StyledTextRun(
                            text = hrText,
                            startInParagraph = 0,
                            endInParagraph = hrText.length,
                            fontSizeSp = hrSize,
                            colorHex = hrColorHex
                        )
                        appendParagraph(
                            blockIndex = blockIdx,
                            kind = ParagraphKind.HORIZONTAL_RULE,
                            alignment = BlockTextAlignment.CENTER,
                            lineHeight = 1.2,
                            spacingAfterDp = max(20.0, paragraphSpacingDp + 8.0),
                            spacingBeforeDp = 16.0,
                            firstLineIndentDpVal = 0.0,
                            headIndentDpVal = 0.0,
                            tailIndentDpVal = 0.0,
                            fontSizeSp = hrSize,
                            fontWeight = 400,
                            isItalic = false,
                            isMonospace = false,
                            runs = listOf(hrRun),
                            pageBreakBefore = consumePageBreak(),
                            paraTextColorHex = hrColorHex
                        )
                    }

                    is ContentBlock.Table -> {
                        val tableSize = max(12.0, fontSize * 0.82)
                        val allRows = mutableListOf<List<String>>()
                        if (block.headers.isNotEmpty()) {
                            allRows.add(block.headers.map { convertText(it) })
                        }
                        for (row in block.rows) {
                            allRows.add(row.map { convertText(it) })
                        }
                        val tableFillHex = CodeSyntaxHighlighter.formatColorHex(
                            withAlpha(textColorArgb, if (effectiveTheme.isDark) 0.07 else 0.045)
                        )
                        val tableBorderHex = CodeSyntaxHighlighter.formatColorHex(withAlpha(textColorArgb, 0.30))
                        val rowTextHex = CodeSyntaxHighlighter.formatColorHex(withAlpha(textColorArgb, 0.92))

                        for ((rIdx, row) in allRows.withIndex()) {
                            val isHeader = rIdx == 0 && block.headers.isNotEmpty()
                            val isFirst = rIdx == 0
                            val isLast = rIdx == allRows.lastIndex
                            val lineText = row.joinToString("\t")
                            val cellColorHex = if (isHeader) textColorHex else rowTextHex
                            val rowRun = StyledTextRun(
                                text = lineText,
                                startInParagraph = 0,
                                endInParagraph = lineText.length,
                                fontSizeSp = tableSize,
                                fontWeight = if (isHeader) 700 else 400,
                                isBold = isHeader,
                                colorHex = cellColorHex
                            )
                            appendParagraph(
                                blockIndex = blockIdx,
                                kind = if (isHeader) ParagraphKind.TABLE_HEADER else ParagraphKind.TABLE_ROW,
                                alignment = BlockTextAlignment.LEFT,
                                lineHeight = 1.35,
                                spacingAfterDp = if (isLast) max(22.0, paragraphSpacingDp + 10.0) else 6.0,
                                spacingBeforeDp = if (isFirst) 16.0 else 6.0,
                                firstLineIndentDpVal = 16.0,
                                headIndentDpVal = 16.0,
                                tailIndentDpVal = 14.0,
                                fontSizeSp = tableSize,
                                fontWeight = if (isHeader) 700 else 400,
                                isItalic = false,
                                isMonospace = false,
                                runs = listOf(rowRun),
                                semanticDecoration = SemanticDecoration(
                                    kind = if (isHeader) SemanticDecorationKind.TABLE_HEADER else SemanticDecorationKind.TABLE,
                                    fillColorHex = tableFillHex,
                                    accentColorHex = tableBorderHex,
                                    borderColorHex = tableBorderHex
                                ),
                                anchorId = if (isFirst) blockStyle?.elementId?.takeIf { it.isNotEmpty() } else null,
                                pageBreakBefore = if (isFirst) consumePageBreak() else false,
                                paraTextColorHex = cellColorHex,
                                tableCells = row
                            )
                        }
                    }

                    is ContentBlock.Footnote -> {
                        val fnText = "[${block.id}] ${convertText(block.text)}"
                        val fnSize = max(12.0, fontSize * 0.84)
                        val fnRun = StyledTextRun(
                            text = fnText,
                            startInParagraph = 0,
                            endInParagraph = fnText.length,
                            fontSizeSp = fnSize,
                            colorHex = mutedColorHex,
                            footnoteRef = block.id,
                            footnoteText = block.text,
                            anchorId = block.id
                        )
                        appendParagraph(
                            blockIndex = blockIdx,
                            kind = ParagraphKind.FOOTNOTE,
                            alignment = BlockTextAlignment.LEFT,
                            lineHeight = max(1.3, lineHeightMultiple * 0.92),
                            spacingAfterDp = max(6.0, paragraphSpacingDp * 0.6),
                            spacingBeforeDp = 0.0,
                            firstLineIndentDpVal = 0.0,
                            headIndentDpVal = 22.0,
                            tailIndentDpVal = 0.0,
                            fontSizeSp = fnSize,
                            fontWeight = 400,
                            isItalic = false,
                            isMonospace = false,
                            runs = listOf(fnRun),
                            footnoteId = block.id,
                            footnoteText = block.text,
                            anchorId = block.id,
                            pageBreakBefore = consumePageBreak(),
                            paraTextColorHex = mutedColorHex
                        )
                    }
                }
            }

            // Append bilingual / translated paragraph when active
            if (renderTranslated) {
                val transText = translation ?: continue
                val isBilingual = translationMode == TranslationDisplayMode.BILINGUAL
                val transAlign = if (defaultAlignment == BlockTextAlignment.JUSTIFY) BlockTextAlignment.LEFT else defaultAlignment
                val transSize = if (isBilingual) max(12.0, fontSize * 0.93) else fontSize
                val transColorHex = if (isBilingual) mutedColorHex else textColorHex
                val convertedTrans = convertText(transText)
                val transRun = StyledTextRun(
                    text = convertedTrans,
                    startInParagraph = 0,
                    endInParagraph = convertedTrans.length,
                    fontSizeSp = transSize,
                    fontWeight = style.fontWeight,
                    colorHex = transColorHex
                )
                val decoration = if (isBilingual) {
                    SemanticDecoration(
                        kind = SemanticDecorationKind.TRANSLATION_BAR,
                        accentColorHex = CodeSyntaxHighlighter.formatColorHex(withAlpha(accentColorArgb, 0.55))
                    )
                } else {
                    null
                }
                appendParagraph(
                    blockIndex = blockIdx,
                    kind = ParagraphKind.TRANSLATION,
                    alignment = transAlign,
                    lineHeight = lineHeightMultiple,
                    spacingAfterDp = paragraphSpacingDp,
                    spacingBeforeDp = if (isBilingual) 2.0 else 0.0,
                    firstLineIndentDpVal = if (isBilingual) 16.0 else firstLineIndentDp,
                    headIndentDpVal = if (isBilingual) 16.0 else 0.0,
                    tailIndentDpVal = 0.0,
                    fontSizeSp = transSize,
                    fontWeight = style.fontWeight,
                    isItalic = false,
                    isMonospace = false,
                    runs = listOf(transRun),
                    semanticDecoration = decoration,
                    isTranslation = true,
                    pageBreakBefore = consumePageBreak(),
                    paraTextColorHex = transColorHex
                )
            }

            previousWasHeading = thisIsHeading

            val bRange = if (paragraphs.size > blockStartParaIndex) {
                paragraphs[blockStartParaIndex].charStart until paragraphs.last().charEnd
            } else {
                val safePos = min(fallbackBlockStartChar, textBuilder.length)
                safePos until safePos
            }
            blockRanges[blockIdx] = bRange
            val eid = blockStyle?.elementId
            if (!eid.isNullOrEmpty() && !anchorRanges.containsKey(eid)) {
                anchorRanges[eid] = bRange
            }
        }

        // Index chapter-level anchorBlockIndices into anchorRanges
        for ((aid, bIdx) in anchorBlockIndices) {
            if (!anchorRanges.containsKey(aid)) {
                blockRanges[bIdx]?.let { anchorRanges[aid] = it }
            }
        }

        val plainText = textBuilder.toString()

        // Apply notes (highlights, underlines, wavy underlines) across paragraphs
        val noteRanges = LinkedHashMap<Long, IntRange>()
        val perParaNotes = HashMap<Int, MutableList<RenderedNoteSpan>>()
        if (notes.isNotEmpty() && plainText.isNotEmpty()) {
            for (note in notes) {
                if (note.type == NoteType.BOOKMARK) continue
                val loc = BookLocation.decode(note.location)
                if (loc != null && loc.cfiFallback == null && loc.chapterIndex != chapterIndex) {
                    continue
                }
                val range = locateNoteRange(
                    note = note,
                    location = loc,
                    fullText = plainText,
                    chineseConversion = style.chineseConversion
                ) ?: continue
                if (range.isEmpty() || range.first < 0 || range.last >= plainText.length) continue

                val normHex = "#${note.normalizedColorHex}"
                noteRanges[note.id] = range

                val rangeStart = range.first
                val rangeEndExclusive = range.last + 1
                for ((pIdx, para) in paragraphs.withIndex()) {
                    if (para.charEnd <= rangeStart) continue
                    if (para.charStart >= rangeEndExclusive) break
                    val overlapStart = max(para.charStart, rangeStart)
                    val overlapEnd = min(para.charEnd, rangeEndExclusive)
                    if (overlapEnd > overlapStart) {
                        val span = RenderedNoteSpan(
                            noteId = note.id,
                            type = note.type,
                            colorHex = normHex,
                            startInParagraph = overlapStart - para.charStart,
                            endInParagraph = overlapEnd - para.charStart,
                            startInChapter = overlapStart,
                            endInChapter = overlapEnd
                        )
                        perParaNotes.getOrPut(pIdx) { mutableListOf() }.add(span)
                    }
                }
            }
        }

        val finalParagraphs = if (perParaNotes.isEmpty()) {
            paragraphs
        } else {
            paragraphs.mapIndexed { idx, para ->
                val spans = perParaNotes[idx]
                if (spans.isNullOrEmpty()) para else para.copy(noteSpans = spans)
            }
        }

        return ChapterRenderModel(
            plainText = plainText,
            paragraphs = finalParagraphs,
            blockRanges = blockRanges,
            inlineImages = inlineImages,
            footnotes = footnotes,
            noteRanges = noteRanges,
            anchorRanges = anchorRanges,
            resolvedAccentHex = resolvedAccentHex,
            chapterIndex = chapterIndex,
            isCJK = isCJK,
            isDarkTheme = effectiveTheme.isDark,
            isMonochromeTheme = isMonochrome,
            backgroundColorHex = backgroundColorHex,
            textColorHex = textColorHex,
            layoutDensity = safeDensity
        )
    }

    // MARK: - Android SpannableStringBuilder Helpers

    /**
     * Converts a single [RenderedParagraph] into a styled Android [SpannableStringBuilder].
     * Gracefully tolerates stubbed Android framework classes in non-Robolectric JVM unit tests.
     */
    fun buildSpannable(
        paragraph: RenderedParagraph,
        density: Float = 1f
    ): SpannableStringBuilder {
        val safeDensity = density.coerceAtLeast(0.5f)
        val indentScale = if (paragraph.layoutDensity > 0f) {
            safeDensity / paragraph.layoutDensity
        } else {
            safeDensity
        }
        val text = paragraph.text
        val ssb = runCatching { SpannableStringBuilder(text) }.getOrElse { return SpannableStringBuilder() }
        if (text.isEmpty()) return ssb

        applyParagraphSpans(
            ssb = ssb,
            paragraph = paragraph,
            baseOffset = 0,
            totalLimit = text.length,
            density = safeDensity,
            indentScale = indentScale
        )
        return ssb
    }

    /**
     * Converts an entire [ChapterRenderModel] into a single styled Android [SpannableStringBuilder],
     * joining paragraphs with `'\n'` so offsets match `model.plainText` 1:1.
     */
    fun buildFullSpannable(
        model: ChapterRenderModel,
        density: Float = 1f
    ): SpannableStringBuilder {
        val safeDensity = density.coerceAtLeast(0.5f)
        val ssb = runCatching { SpannableStringBuilder(model.plainText) }.getOrElse { return SpannableStringBuilder() }
        if (model.plainText.isEmpty() || model.paragraphs.isEmpty()) return ssb

        val totalLimit = model.plainText.length
        for (para in model.paragraphs) {
            val indentScale = if (para.layoutDensity > 0f) {
                safeDensity / para.layoutDensity
            } else {
                safeDensity
            }
            applyParagraphSpans(
                ssb = ssb,
                paragraph = para,
                baseOffset = para.charStart,
                totalLimit = totalLimit,
                density = safeDensity,
                indentScale = indentScale
            )
        }
        return ssb
    }

    private fun applyParagraphSpans(
        ssb: SpannableStringBuilder,
        paragraph: RenderedParagraph,
        baseOffset: Int,
        totalLimit: Int,
        density: Float,
        indentScale: Float
    ) {
        val paraLen = paragraph.text.length
        if (paraLen <= 0) return

        fun safeSetSpan(what: Any, start: Int, end: Int, flags: Int = Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) {
            if (start < 0 || end <= start || end > totalLimit) return
            runCatching { ssb.setSpan(what, start, end, flags) }
        }

        // Paragraph-level alignment & leading margin
        val paraStart = baseOffset
        val paraEnd = min(baseOffset + paraLen, totalLimit)
        val layoutAlign = when (paragraph.alignment) {
            BlockTextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            BlockTextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            BlockTextAlignment.LEFT, BlockTextAlignment.JUSTIFY -> Layout.Alignment.ALIGN_NORMAL
        }
        safeSetSpan(AlignmentSpan.Standard(layoutAlign), paraStart, paraEnd, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)

        val firstPx = (paragraph.firstLineIndentPx * indentScale).roundToInt().coerceAtLeast(0)
        val restPx = (paragraph.headIndentPx * indentScale).roundToInt().coerceAtLeast(0)
        if (firstPx > 0 || restPx > 0) {
            safeSetSpan(LeadingMarginSpan.Standard(firstPx, restPx), paraStart, paraEnd, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
        }

        // Inline run spans
        for (run in paragraph.runs) {
            val rStart = baseOffset + run.startInParagraph
            val rEnd = min(baseOffset + run.endInParagraph, totalLimit)
            if (rEnd <= rStart) continue

            CodeSyntaxHighlighter.parseColorArgb(run.colorHex)?.let { fg ->
                safeSetSpan(ForegroundColorSpan(fg), rStart, rEnd)
            }
            run.backgroundColorHex?.let { bgHex ->
                CodeSyntaxHighlighter.parseColorArgb(bgHex)?.let { bg ->
                    safeSetSpan(BackgroundColorSpan(bg), rStart, rEnd)
                }
            }
            val sizePx = (run.fontSizeSp * density).roundToInt().coerceAtLeast(1)
            safeSetSpan(AbsoluteSizeSpan(sizePx, false), rStart, rEnd)

            val bold = run.isBold || run.fontWeight >= 600
            val styleBits = when {
                bold && run.isItalic -> Typeface.BOLD_ITALIC
                bold -> Typeface.BOLD
                run.isItalic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            if (styleBits != Typeface.NORMAL) {
                safeSetSpan(StyleSpan(styleBits), rStart, rEnd)
            }
            if (run.isCode || run.isMonospace) {
                safeSetSpan(TypefaceSpan("monospace"), rStart, rEnd)
            }
            if (run.isUnderline) {
                safeSetSpan(UnderlineSpan(), rStart, rEnd)
            }
            if (run.isStrikethrough) {
                safeSetSpan(StrikethroughSpan(), rStart, rEnd)
            }
            if (run.baselineShiftRatio > 0.05) {
                safeSetSpan(SuperscriptSpan(), rStart, rEnd)
            }
            if (!run.linkHref.isNullOrEmpty()) {
                safeSetSpan(LaPlaceLinkMarker(run.linkHref, run.isExternalLink), rStart, rEnd)
                if (run.isExternalLink) {
                    safeSetSpan(URLSpan(run.linkHref), rStart, rEnd)
                }
            }
            if (!run.footnoteRef.isNullOrEmpty()) {
                safeSetSpan(LaPlaceFootnoteMarker(run.footnoteRef, run.footnoteText), rStart, rEnd)
            }
            if (!run.rubyText.isNullOrEmpty()) {
                safeSetSpan(LaPlaceRubyMarker(run.rubyBase, run.rubyText), rStart, rEnd)
            }
        }

        // Note spans (highlights, underlines, wavy underlines)
        for (note in paragraph.noteSpans) {
            val nStart = baseOffset + note.startInParagraph
            val nEnd = min(baseOffset + note.endInParagraph, totalLimit)
            if (nEnd <= nStart) continue

            val noteArgb = CodeSyntaxHighlighter.parseColorArgb(note.colorHex) ?: 0xFFFFD54F.toInt()
            safeSetSpan(LaPlaceNoteMarker(note.noteId, note.type, note.colorHex), nStart, nEnd)
            when (note.type) {
                NoteType.HIGHLIGHT -> {
                    val alpha = if (paragraph.isDarkTheme) 0.30 else 0.34
                    safeSetSpan(BackgroundColorSpan(withAlpha(noteArgb, alpha)), nStart, nEnd)
                }
                NoteType.UNDERLINE, NoteType.WAVE -> {
                    safeSetSpan(UnderlineSpan(), nStart, nEnd)
                }
                NoteType.BOOKMARK -> Unit
            }
        }
    }

    // MARK: - Built-in Neutral Theme Accent Inheritance

    /**
     * Resolves the effective reading accent hex (`#RRGGBB`).
     * Built-in neutral presets (`paperLight`, `charcoalDark`, `oledBlack`) inherit a custom
     * app accent color when their theme accent is still on a stock default, while tinted
     * presets (`sepiaWarm`, `mintEyeCare`) and custom themes preserve their own accent.
     */
    fun resolveThemeAccentHex(
        theme: ReadTheme,
        appAccentColorHex: String? = null,
        eInkMode: Boolean = false
    ): String {
        if (eInkMode || isMonochromeTheme(theme, eInkMode = false)) {
            val textClean = theme.cleanTextColorHex.ifEmpty { "000000" }
            return "#$textClean"
        }

        val themeAccent = theme.cleanAccentColorHex.ifEmpty { BRAND_ACCENT_HEX }
        val appAccent = normalizeAppAccentHex(appAccentColorHex)
        if (appAccent != null && appAccent != BRAND_ACCENT_HEX && isStockNeutralThemeAccent(theme)) {
            return "#$appAccent"
        }
        return "#$themeAccent"
    }

    private fun isStockNeutralThemeAccent(theme: ReadTheme): Boolean {
        val isNeutralPreset = theme.id == ReadTheme.paperLight.id ||
            theme.id == ReadTheme.charcoalDark.id ||
            theme.id == ReadTheme.oledBlack.id
        if (!isNeutralPreset) return false
        return theme.cleanAccentColorHex in STOCK_NEUTRAL_ACCENTS
    }

    private fun normalizeAppAccentHex(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = ReadTheme.cleanHex(raw)
        if (cleaned.isEmpty() || cleaned == "007AFF" || cleaned == "0A84FF") return BRAND_ACCENT_HEX
        return if (cleaned.length == 6 && cleaned.all { it in '0'..'9' || it in 'A'..'F' }) cleaned else null
    }

    private fun isMonochromeTheme(theme: ReadTheme, eInkMode: Boolean): Boolean {
        if (eInkMode) return true
        val bg = theme.cleanBackgroundColorHex
        val text = theme.cleanTextColorHex
        val accent = theme.cleanAccentColorHex
        return bg == "FFFFFF" && text == "000000" && (accent == "000000" || accent == "111111")
    }

    // MARK: - WCAG 2.1 Color Contrast Adaptation (Pure Kotlin)

    /**
     * Adapts an EPUB CSS color hex for Dark / OLED / E-Ink themes while keeping light themes
     * faithful and guaranteeing WCAG-readable foreground contrast (`>= 4.5`) and visible
     * backgrounds/borders.
     */
    fun adaptColorForTheme(
        rawHex: String,
        backgroundHex: String,
        fallbackHex: String,
        isDark: Boolean,
        isMonochrome: Boolean = false,
        role: ColorAdaptationRole = ColorAdaptationRole.FOREGROUND
    ): String {
        val raw = CodeSyntaxHighlighter.parseColorArgb(rawHex) ?: return fallbackHex
        val bg = CodeSyntaxHighlighter.parseColorArgb(backgroundHex)
            ?: if (isDark) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
        val fallback = CodeSyntaxHighlighter.parseColorArgb(fallbackHex)
            ?: if (isDark) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()

        val adapted = when (role) {
            ColorAdaptationRole.FOREGROUND -> adaptForegroundArgb(raw, bg, fallback, isMonochrome)
            ColorAdaptationRole.BACKGROUND -> adaptBackgroundArgb(raw, bg, isDark, isMonochrome)
            ColorAdaptationRole.BORDER -> adaptBorderArgb(raw, bg, isDark, isMonochrome)
        }
        return CodeSyntaxHighlighter.formatColorHex(adapted)
    }

    fun relativeLuminance(argb: Int): Double {
        fun lin(c: Double): Double = if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        val r = ((argb ushr 16) and 0xFF) / 255.0
        val g = ((argb ushr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        return 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
    }

    fun contrastRatio(argbA: Int, argbB: Int): Double {
        val la = relativeLuminance(argbA)
        val lb = relativeLuminance(argbB)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }

    fun blendColors(topArgb: Int, bottomArgb: Int, amount: Double): Int {
        val a = amount.coerceIn(0.0, 1.0)
        val tr = (topArgb ushr 16) and 0xFF
        val tg = (topArgb ushr 8) and 0xFF
        val tb = topArgb and 0xFF
        val br = (bottomArgb ushr 16) and 0xFF
        val bg = (bottomArgb ushr 8) and 0xFF
        val bb = bottomArgb and 0xFF
        val r = (tr * a + br * (1.0 - a)).roundToInt().coerceIn(0, 255)
        val g = (tg * a + bg * (1.0 - a)).roundToInt().coerceIn(0, 255)
        val b = (tb * a + bb * (1.0 - a)).roundToInt().coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun withAlpha(argb: Int, alphaFraction: Double): Int {
        val a = (alphaFraction.coerceIn(0.0, 1.0) * 255.0).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (argb and 0x00FFFFFF)
    }

    private fun isNearPureWhite(argb: Int): Boolean {
        val a = ((argb ushr 24) and 0xFF) / 255.0
        val r = ((argb ushr 16) and 0xFF) / 255.0
        val g = ((argb ushr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        return a >= 0.95 && r >= 0.97 && g >= 0.97 && b >= 0.97
    }

    private fun adaptForegroundArgb(
        raw: Int,
        bg: Int,
        fallback: Int,
        isMonochrome: Boolean
    ): Int {
        if (isMonochrome) return fallback
        if (contrastRatio(raw, bg) >= 4.0) return raw

        val hsb = argbToHsb(raw)
        val h = hsb[0]
        val s = hsb[1]
        val b = hsb[2]
        val alpha = (raw ushr 24) and 0xFF

        val bgLum = relativeLuminance(bg)
        val needLighter = bgLum < 0.35

        for (step in 1..12) {
            val t = step / 12.0
            val candidateB = if (needLighter) b + (0.96 - b) * t else b * (1.0 - t * 0.85)
            val candidateS = if (needLighter) min(s, 0.72 * (1.0 - t * 0.35)) else s
            val candidate = hsbToArgb(h, max(0.0, candidateS), candidateB.coerceIn(0.05, 0.98), alpha)
            if (contrastRatio(candidate, bg) >= 4.6) {
                return candidate
            }
        }
        return fallback
    }

    private fun adaptBackgroundArgb(
        raw: Int,
        themeBg: Int,
        isDark: Boolean,
        isMonochrome: Boolean
    ): Int {
        if (isMonochrome) return 0xFFF0F0F0.toInt()
        if (!isDark) return raw
        if (relativeLuminance(raw) <= 0.22) return raw

        val hsb = argbToHsb(raw)
        val alpha = (raw ushr 24) and 0xFF
        val darkSurface = hsbToArgb(
            h = hsb[0],
            s = min(hsb[1], 0.42),
            b = (hsb[2] * 0.32).coerceIn(0.16, 0.28),
            alpha = alpha
        )
        return blendColors(darkSurface, themeBg, 0.85)
    }

    private fun adaptBorderArgb(
        raw: Int,
        themeBg: Int,
        isDark: Boolean,
        isMonochrome: Boolean
    ): Int {
        if (isMonochrome) return 0xFF525252.toInt()
        if (contrastRatio(raw, themeBg) >= 1.75) return raw

        val hsb = argbToHsb(raw)
        val alpha = (raw ushr 24) and 0xFF
        val targetB = if (isDark) {
            (hsb[2] + 0.38).coerceIn(0.45, 0.75)
        } else {
            (hsb[2] - 0.32).coerceIn(0.22, 0.55)
        }
        return hsbToArgb(hsb[0], min(hsb[1], 0.5), targetB, alpha)
    }

    private fun argbToHsb(argb: Int): DoubleArray {
        val r = ((argb ushr 16) and 0xFF) / 255.0
        val g = ((argb ushr 8) and 0xFF) / 255.0
        val b = (argb and 0xFF) / 255.0
        val maxC = max(r, max(g, b))
        val minC = min(r, min(g, b))
        val delta = maxC - minC

        val hue = when {
            delta < 1e-6 -> 0.0
            maxC == r -> (((g - b) / delta) % 6.0 + 6.0) % 6.0 / 6.0
            maxC == g -> (((b - r) / delta) + 2.0) / 6.0
            else -> (((r - g) / delta) + 4.0) / 6.0
        }
        val sat = if (maxC < 1e-6) 0.0 else delta / maxC
        return doubleArrayOf(hue, sat, maxC)
    }

    private fun hsbToArgb(h: Double, s: Double, b: Double, alpha: Int = 255): Int {
        val hh = ((h % 1.0) + 1.0) % 1.0 * 6.0
        val i = hh.toInt() % 6
        val f = hh - hh.toInt()
        val p = b * (1.0 - s)
        val q = b * (1.0 - f * s)
        val t = b * (1.0 - (1.0 - f) * s)
        val (rf, gf, bf) = when (i) {
            0 -> Triple(b, t, p)
            1 -> Triple(q, b, p)
            2 -> Triple(p, b, t)
            3 -> Triple(p, q, b)
            4 -> Triple(t, p, b)
            else -> Triple(b, p, q)
        }
        val r = (rf * 255.0).roundToInt().coerceIn(0, 255)
        val g = (gf * 255.0).roundToInt().coerceIn(0, 255)
        val bl = (bf * 255.0).roundToInt().coerceIn(0, 255)
        return ((alpha and 0xFF) shl 24) or (r shl 16) or (g shl 8) or bl
    }

    // MARK: - CSS Box Metrics & Geometry Helpers

    private data class ResolvedBoxMetricsInternal(
        val decoration: ResolvedBoxDecoration,
        val adaptedBackgroundArgb: Int?
    )

    private data class ParagraphGeometry(
        var spacingBeforeDp: Double,
        var spacingAfterDp: Double,
        var firstLineIndentDp: Double,
        var headIndentDp: Double,
        var tailIndentDp: Double
    )

    private fun resolveBoxMetrics(
        blockStyle: BlockVisualStyle?,
        fontSize: Double,
        useBookStyles: Boolean,
        isDark: Boolean,
        isMonochrome: Boolean,
        themeBgArgb: Int,
        textColorArgb: Int
    ): ResolvedBoxMetricsInternal? {
        if (!useBookStyles || blockStyle == null || !blockStyle.hasBoxDecoration) return null

        fun normalizedStyle(sideStyle: String?, fallbackStyle: String?): String? {
            val raw = (sideStyle ?: fallbackStyle)?.trim()?.lowercase(Locale.ROOT)
            return raw?.takeIf { it.isNotEmpty() }
        }

        fun resolveBorder(
            hex: String?,
            width: Double?,
            styleStr: String?,
            defaultMaxW: Double
        ): Triple<String?, Double?, String?> {
            if (styleStr == "none" || styleStr == "hidden") return Triple(null, null, null)
            if (width == null || width <= 0.0) return Triple(null, null, null)
            val isDouble = styleStr == "double"
            val minW = if (isDouble) 3.0 else 0.75
            val maxW = if (isDouble) max(defaultMaxW, 12.0) else defaultMaxW
            val clamped = width.coerceIn(minW, maxW)
            val baseArgb = hex?.let { CodeSyntaxHighlighter.parseColorArgb(it) }
                ?: withAlpha(textColorArgb, 0.45)
            val adapted = adaptBorderArgb(baseArgb, themeBgArgb, isDark, isMonochrome)
            return Triple(CodeSyntaxHighlighter.formatColorHex(adapted), clamped, styleStr ?: "solid")
        }

        val leftStyle = normalizedStyle(blockStyle.borderLeftStyle, blockStyle.borderStyle)
        val rightStyle = normalizedStyle(blockStyle.borderRightStyle, blockStyle.borderStyle)
        val topStyle = normalizedStyle(blockStyle.borderTopStyle, blockStyle.borderStyle)
        val bottomStyle = normalizedStyle(blockStyle.borderBottomStyle, blockStyle.borderStyle)
        val uniStyle = normalizedStyle(blockStyle.borderStyle, null)

        val (leftHex, leftW, resolvedLeftStyle) = resolveBorder(
            blockStyle.borderLeftColorHex ?: blockStyle.borderColorHex,
            blockStyle.borderLeftWidth ?: blockStyle.borderWidth,
            leftStyle,
            defaultMaxW = 18.0
        )
        val (rightHex, rightW, resolvedRightStyle) = resolveBorder(
            blockStyle.borderRightColorHex ?: blockStyle.borderColorHex,
            blockStyle.borderRightWidth ?: blockStyle.borderWidth,
            rightStyle,
            defaultMaxW = 6.0
        )
        val (topHex, topW, resolvedTopStyle) = resolveBorder(
            blockStyle.borderTopColorHex ?: blockStyle.borderColorHex,
            blockStyle.borderTopWidth ?: blockStyle.borderWidth,
            topStyle,
            defaultMaxW = 8.0
        )
        val (bottomHex, bottomW, resolvedBottomStyle) = resolveBorder(
            blockStyle.borderBottomColorHex ?: blockStyle.borderColorHex,
            blockStyle.borderBottomWidth ?: blockStyle.borderWidth,
            bottomStyle,
            defaultMaxW = 8.0
        )
        val (uniHex, uniW, resolvedUniStyle) = resolveBorder(
            blockStyle.borderColorHex,
            blockStyle.borderWidth,
            uniStyle,
            defaultMaxW = 8.0
        )

        val hasAnyBorder = leftW != null || rightW != null || topW != null || bottomW != null || uniW != null

        var bgHex: String? = null
        var bgArgb: Int? = null
        if (blockStyle.backgroundColorHex != null) {
            CodeSyntaxHighlighter.parseColorArgb(blockStyle.backgroundColorHex)?.let { rawBg ->
                if (!isNearPureWhite(rawBg) || hasAnyBorder) {
                    val adapted = adaptBackgroundArgb(rawBg, themeBgArgb, isDark, isMonochrome)
                    bgArgb = adapted
                    bgHex = CodeSyntaxHighlighter.formatColorHex(adapted)
                }
            }
        }

        if (bgHex == null && !hasAnyBorder) return null

        var padTop = (blockStyle.paddingTop ?: 0.0).coerceIn(0.0, 3.5) * fontSize
        var padBottom = (blockStyle.paddingBottom ?: 0.0).coerceIn(0.0, 3.5) * fontSize
        var padLeft = (blockStyle.paddingLeft ?: 0.0).coerceIn(0.0, 3.0) * fontSize
        var padRight = (blockStyle.paddingRight ?: 0.0).coerceIn(0.0, 3.0) * fontSize

        // Cap excessive CSS box padding proportionally (e.g. EasyPub `padding: 45px 5px 5px 5px`)
        // so shaded heading banners stay crisp and balanced across single & dual columns.
        padTop = min(padTop, fontSize * 1.0)
        padBottom = min(padBottom, fontSize * 0.9)
        padLeft = min(padLeft, fontSize * 1.6)
        padRight = min(padRight, fontSize * 1.6)

        // Breathing room guarantees
        if (bgHex != null) {
            padTop = max(padTop, 10.0)
            padBottom = max(padBottom, 10.0)
            if (padTop > padBottom * 1.4) {
                padBottom = max(padBottom, min(fontSize * 0.9, padTop * 0.75))
            }
            padLeft = max(padLeft, 12.0)
            padRight = max(padRight, 12.0)
        }
        if (leftW != null && leftW > 0.0) {
            padLeft = max(padLeft, 12.0)
            padTop = max(padTop, 3.0)
            padBottom = max(padBottom, 3.0)
        }
        if (rightW != null && rightW > 0.0) {
            padRight = max(padRight, 12.0)
        }

        val mTop = (blockStyle.marginTop ?: 0.0).coerceIn(0.0, 3.0) * fontSize
        val mBottom = (blockStyle.marginBottom ?: 0.0).coerceIn(0.0, 3.0) * fontSize
        val mLeft = (blockStyle.marginLeft ?: 0.0).coerceIn(0.0, 4.0) * fontSize
        val mRight = (blockStyle.marginRight ?: 0.0).coerceIn(0.0, 4.0) * fontSize

        val decoration = ResolvedBoxDecoration(
            backgroundColorHex = bgHex,
            borderLeftColorHex = leftHex,
            borderLeftWidthDp = leftW,
            borderLeftStyle = resolvedLeftStyle,
            borderRightColorHex = rightHex,
            borderRightWidthDp = rightW,
            borderRightStyle = resolvedRightStyle,
            borderTopColorHex = topHex,
            borderTopWidthDp = topW,
            borderTopStyle = resolvedTopStyle,
            borderBottomColorHex = bottomHex,
            borderBottomWidthDp = bottomW,
            borderBottomStyle = resolvedBottomStyle,
            uniformBorderColorHex = uniHex,
            uniformBorderWidthDp = uniW,
            uniformBorderStyle = resolvedUniStyle,
            paddingTopDp = padTop,
            paddingBottomDp = padBottom,
            paddingLeftDp = padLeft,
            paddingRightDp = padRight,
            marginTopDp = mTop,
            marginBottomDp = mBottom,
            marginLeftDp = mLeft,
            marginRightDp = mRight
        )
        return ResolvedBoxMetricsInternal(decoration, bgArgb)
    }

    private fun applyBoxGeometry(
        box: ResolvedBoxDecoration,
        geom: ParagraphGeometry,
        keepFirstLineIndent: Boolean,
        extraBottomGap: Double = 4.0
    ) {
        val leftInset = box.marginLeftDp + (box.borderLeftWidthDp ?: 0.0) + box.paddingLeftDp
        val rightInset = box.marginRightDp + (box.borderRightWidthDp ?: 0.0) + box.paddingRightDp

        val existingIndent = if (keepFirstLineIndent) max(0.0, geom.firstLineIndentDp - geom.headIndentDp) else 0.0
        geom.headIndentDp = max(geom.headIndentDp, leftInset)
        geom.firstLineIndentDp = geom.headIndentDp + existingIndent
        if (rightInset > 0.0) {
            geom.tailIndentDp = rightInset
        }
        geom.spacingBeforeDp = max(geom.spacingBeforeDp, box.paddingTopDp + max(4.0, box.marginTopDp))
        geom.spacingAfterDp = max(geom.spacingAfterDp, box.paddingBottomDp + max(extraBottomGap, box.marginBottomDp))
    }

    private fun applyCSSMargins(
        blockStyle: BlockVisualStyle?,
        fontSize: Double,
        geom: ParagraphGeometry,
        isBodyParagraph: Boolean = false,
        preserveBottomFloor: Boolean = false
    ) {
        if (blockStyle == null) return
        if (isBodyParagraph) {
            // Normal body paragraphs: let user's `style.paragraphSpacing` control spacing cleanly (including 0dp).
            // Only honor substantial structural CSS vertical breaks (>= 1.6em, e.g. scene breaks / epigraphs).
            val mt = blockStyle.marginTop
            if (mt != null && mt >= 1.6) {
                geom.spacingBeforeDp = max(geom.spacingBeforeDp, min(3.0, mt) * fontSize)
            }
            val mb = blockStyle.marginBottom
            if (mb != null && mb >= 1.6) {
                geom.spacingAfterDp = max(geom.spacingAfterDp, min(3.0, mb) * fontSize)
            }
        } else {
            val mt = blockStyle.marginTop
            if (mt != null && mt > 0.0) {
                geom.spacingBeforeDp = max(geom.spacingBeforeDp, min(3.5, mt) * fontSize)
            }
            val mb = blockStyle.marginBottom
            if (mb != null && mb >= 0.0) {
                if (preserveBottomFloor) {
                    if (mb > 0.0) {
                        geom.spacingAfterDp = max(geom.spacingAfterDp, min(3.5, mb) * fontSize)
                    }
                } else {
                    geom.spacingAfterDp = max(min(3.5, mb) * fontSize, min(geom.spacingAfterDp, 4.0))
                }
            }
        }
        val ml = blockStyle.marginLeft
        if (ml != null && ml > 0.0) {
            val extra = min(5.0, ml) * fontSize
            val indentDiff = max(0.0, geom.firstLineIndentDp - geom.headIndentDp)
            geom.headIndentDp += extra
            geom.firstLineIndentDp = geom.headIndentDp + indentDiff
        }
        val mr = blockStyle.marginRight
        if (mr != null && mr > 0.0) {
            geom.tailIndentDp = min(5.0, mr) * fontSize
        }
    }

    // MARK: - Inline Run Builder

    private fun buildStyledRuns(
        runs: List<TextRun>,
        blockStyle: BlockVisualStyle?,
        baseFontSize: Double,
        baseFontWeight: Int,
        textColorArgb: Int,
        accentColorArgb: Int,
        backgroundColorArgb: Int,
        codeBackgroundHex: String,
        letterSpacingEm: Double,
        useBookStyles: Boolean,
        isDark: Boolean,
        isMonochrome: Boolean,
        footnotes: Map<String, String>,
        convert: (String) -> String,
        quoteVoice: Boolean = false,
        initialOffset: Int = 0
    ): List<StyledTextRun> {
        val result = ArrayList<StyledTextRun>(runs.size)
        val isLinkListItem = blockStyle?.isLinkListItem == true
        var cursor = initialOffset

        for (run in runs) {
            val displayText = convert(run.text)
            if (displayText.isEmpty()) continue

            val rawScale = run.fontSizeScale ?: blockStyle?.fontSizeScale
            val effectiveScale = if (useBookStyles && rawScale != null && abs(rawScale - 1.0) > 0.03) {
                rawScale.coerceIn(0.65, 2.4)
            } else {
                1.0
            }
            var runSizeSp = (baseFontSize * effectiveScale).coerceIn(10.0, 48.0)
            if (run.isCode) {
                runSizeSp = max(10.0, runSizeSp * 0.86)
            }
            var runWeight = if (useBookStyles) (run.fontWeight ?: blockStyle?.fontWeight ?: baseFontWeight) else baseFontWeight
            val runBold = run.isBold || (useBookStyles && runWeight >= 600)
            if (runBold && runWeight < 600) runWeight = 700
            val runItalic = run.isItalic || quoteVoice || (useBookStyles && (blockStyle?.isItalic == true))

            var resolvedArgb = textColorArgb
            var hasCSSColor = false
            if (useBookStyles) {
                val cssHex = run.colorHex ?: blockStyle?.colorHex
                if (cssHex != null) {
                    CodeSyntaxHighlighter.parseColorArgb(cssHex)?.let { customArgb ->
                        resolvedArgb = adaptForegroundArgb(
                            raw = customArgb,
                            bg = backgroundColorArgb,
                            fallback = textColorArgb,
                            isMonochrome = isMonochrome
                        )
                        hasCSSColor = true
                    }
                }
            }

            var resolvedBgHex: String? = null
            if (run.isCode) {
                resolvedBgHex = codeBackgroundHex
            } else if (useBookStyles && run.backgroundColorHex != null) {
                CodeSyntaxHighlighter.parseColorArgb(run.backgroundColorHex)?.let { rawInlineBg ->
                    if (!isNearPureWhite(rawInlineBg)) {
                        val adapted = adaptBackgroundArgb(rawInlineBg, backgroundColorArgb, isDark, isMonochrome)
                        resolvedBgHex = CodeSyntaxHighlighter.formatColorHex(adapted)
                    }
                }
            }

            var isUnderline = run.isUnderline && run.textDecorationNone != true
            var underlineColorHex: String? = null
            var isExternalLink = false
            val href = run.linkHref?.takeIf { it.isNotEmpty() }

            if (href != null) {
                val lower = href.lowercase(Locale.ROOT)
                isExternalLink = lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("mailto:")
                val suppressUnderline = (run.textDecorationNone == true) || (blockStyle?.textDecorationNone == true) || isLinkListItem

                if (!hasCSSColor) {
                    resolvedArgb = if (isMonochrome) {
                        textColorArgb
                    } else if (isLinkListItem) {
                        blendColors(accentColorArgb, textColorArgb, 0.22)
                    } else {
                        blendColors(accentColorArgb, textColorArgb, 0.72)
                    }
                }

                if (suppressUnderline && !run.isUnderline) {
                    isUnderline = false
                    underlineColorHex = null
                } else if (!suppressUnderline) {
                    isUnderline = true
                    underlineColorHex = CodeSyntaxHighlighter.formatColorHex(withAlpha(resolvedArgb, 0.40))
                }
            }

            var baselineShift = 0.0
            var resolvedLetterEm = if (run.isCode) 0.0 else letterSpacingEm
            val fnRef = run.footnoteRef?.takeIf { it.isNotEmpty() }
            var fnText: String? = null
            if (fnRef != null) {
                runSizeSp = max(10.0, baseFontSize * 0.64)
                runWeight = 600
                baselineShift = 0.40
                resolvedArgb = if (isMonochrome) textColorArgb else accentColorArgb
                resolvedLetterEm = 0.4 / runSizeSp
                isUnderline = false
                underlineColorHex = null
                fnText = footnotes[fnRef]
            }

            val convertedRuby = run.rubyText?.takeIf { it.isNotEmpty() }?.let(convert)
            val start = cursor
            val end = cursor + displayText.length
            cursor = end

            result.add(
                StyledTextRun(
                    text = displayText,
                    startInParagraph = start,
                    endInParagraph = end,
                    fontSizeSp = runSizeSp,
                    fontWeight = runWeight,
                    isBold = runBold || (fnRef != null),
                    isItalic = runItalic && (fnRef == null),
                    isUnderline = isUnderline,
                    underlineColorHex = underlineColorHex,
                    isStrikethrough = run.isStrikethrough,
                    isCode = run.isCode,
                    isMonospace = run.isCode,
                    colorHex = CodeSyntaxHighlighter.formatColorHex(resolvedArgb),
                    backgroundColorHex = resolvedBgHex,
                    letterSpacingEm = resolvedLetterEm,
                    baselineShiftRatio = baselineShift,
                    linkHref = href,
                    isExternalLink = isExternalLink,
                    rubyBase = run.rubyBase?.let(convert),
                    rubyText = convertedRuby,
                    footnoteRef = fnRef,
                    footnoteText = fnText,
                    anchorId = run.elementId?.takeIf { it.isNotEmpty() }
                )
            )
        }

        return result
    }

    private fun buildCodeRuns(
        code: String,
        tokens: List<SyntaxToken>,
        palette: CodeThemePalette,
        fontSizeSp: Double
    ): List<StyledTextRun> {
        if (code.isEmpty()) return emptyList()
        val runs = ArrayList<StyledTextRun>(tokens.size * 2 + 1)
        var cursor = 0
        for (token in tokens) {
            val start = token.start.coerceIn(cursor, code.length)
            val end = token.end.coerceIn(start, code.length)
            if (start > cursor) {
                runs.add(
                    StyledTextRun(
                        text = code.substring(cursor, start),
                        startInParagraph = cursor,
                        endInParagraph = start,
                        fontSizeSp = fontSizeSp,
                        fontWeight = 400,
                        isCode = true,
                        isMonospace = true,
                        colorHex = palette.textColorHex
                    )
                )
            }
            if (end > start) {
                runs.add(
                    StyledTextRun(
                        text = code.substring(start, end),
                        startInParagraph = start,
                        endInParagraph = end,
                        fontSizeSp = fontSizeSp,
                        fontWeight = if (token.isBold) 600 else 400,
                        isBold = token.isBold,
                        isItalic = token.isItalic,
                        isCode = true,
                        isMonospace = true,
                        colorHex = token.colorHex
                    )
                )
                cursor = end
            }
        }
        if (cursor < code.length) {
            runs.add(
                StyledTextRun(
                    text = code.substring(cursor),
                    startInParagraph = cursor,
                    endInParagraph = code.length,
                    fontSizeSp = fontSizeSp,
                    fontWeight = 400,
                    isCode = true,
                    isMonospace = true,
                    colorHex = palette.textColorHex
                )
            )
        }
        return runs
    }

    // MARK: - Note Range Locator

    private fun locateNoteRange(
        note: BookNote,
        location: BookLocation?,
        fullText: String,
        chineseConversion: ChineseConversionMode
    ): IntRange? {
        val totalLength = fullText.length
        val convertedNeedle = ChineseTextConverter.convert(note.content, chineseConversion).trim()

        // 1. Check exact character offset span if present
        if (location != null && location.cfiFallback == null) {
            val end = location.endCharacterOffset
            val start = location.characterOffset
            if (end != null && start >= 0 && end > start && end <= totalLength) {
                if (convertedNeedle.isEmpty()) {
                    return start until end
                }
                val slice = fullText.substring(start, end)
                if (slice == convertedNeedle || slice == note.content) {
                    return start until end
                }
            }

            // Search in a window around the recorded character offset first
            if (convertedNeedle.isNotEmpty()) {
                val windowStart = (start - 200).coerceIn(0, totalLength)
                val windowEnd = (start + convertedNeedle.length + 400).coerceIn(windowStart, totalLength)
                if (windowEnd > windowStart) {
                    val foundIdx = fullText.indexOf(
                        string = convertedNeedle,
                        startIndex = windowStart,
                        ignoreCase = true
                    )
                    if (foundIdx in windowStart until windowEnd && foundIdx + convertedNeedle.length <= windowEnd) {
                        return foundIdx until (foundIdx + convertedNeedle.length)
                    }
                }
            }
        }

        // 2. Fallback: search entire chapter string for note content
        if (convertedNeedle.isNotEmpty()) {
            val foundIdx = fullText.indexOf(convertedNeedle, startIndex = 0, ignoreCase = true)
            if (foundIdx >= 0) {
                return foundIdx until (foundIdx + convertedNeedle.length)
            }
        }
        if (note.content.isNotEmpty() && note.content != convertedNeedle) {
            val foundIdx = fullText.indexOf(note.content, startIndex = 0, ignoreCase = true)
            if (foundIdx >= 0) {
                return foundIdx until (foundIdx + note.content.length)
            }
        }

        // 3. Final fallback: trust offset span even if text shifted slightly
        if (location != null && location.cfiFallback == null) {
            val start = location.characterOffset
            val end = location.endCharacterOffset
            if (end != null && start >= 0 && end > start && end <= totalLength) {
                return start until end
            }
        }
        return null
    }

    // MARK: - Typography & Language Detection Helpers

    private data class HeadingSpec(
        val scale: Double,
        val weight: Int,
        val lineHeight: Double,
        val before: Double,
        val beforeEm: Double,
        val after: Double,
        val latinTracking: Double,
        val cjkTracking: Double,
        val muted: Boolean
    )

    private fun headingSpec(level: Int, baseScale: Double): HeadingSpec {
        val base = baseScale.coerceIn(1.1, 2.2)
        return when (level) {
            1 -> HeadingSpec(
                scale = base * 1.22, weight = 700, lineHeight = 1.22,
                before = 30.0, beforeEm = 1.6, after = 20.0,
                latinTracking = -0.012, cjkTracking = 0.05, muted = false
            )
            2 -> HeadingSpec(
                scale = base * 1.0, weight = 700, lineHeight = 1.28,
                before = 28.0, beforeEm = 1.4, after = 12.0,
                latinTracking = -0.008, cjkTracking = 0.04, muted = false
            )
            3 -> HeadingSpec(
                scale = max(1.14, base * 0.88), weight = 600, lineHeight = 1.32,
                before = 22.0, beforeEm = 1.1, after = 8.0,
                latinTracking = -0.004, cjkTracking = 0.03, muted = false
            )
            4 -> HeadingSpec(
                scale = max(1.08, base * 0.8), weight = 600, lineHeight = 1.36,
                before = 18.0, beforeEm = 0.9, after = 6.0,
                latinTracking = 0.0, cjkTracking = 0.02, muted = false
            )
            else -> HeadingSpec(
                scale = 1.02, weight = 600, lineHeight = 1.4,
                before = 16.0, beforeEm = 0.8, after = 4.0,
                latinTracking = 0.02, cjkTracking = 0.04, muted = true
            )
        }
    }

    private fun detectCJK(blocks: List<ContentBlock>): Boolean {
        var cjk = 0
        var letters = 0
        var sampled = 0
        outer@ for (block in blocks) {
            val text = when (block) {
                is ContentBlock.Paragraph -> block.runs.joinToString("") { it.text }
                is ContentBlock.Blockquote -> block.runs.joinToString("") { it.text }
                is ContentBlock.ListItem -> block.runs.joinToString("") { it.text }
                is ContentBlock.Heading -> block.text
                else -> continue
            }
            for (ch in text) {
                val code = ch.code
                if (code in 0x4E00..0x9FFF || code in 0x3400..0x4DBF ||
                    code in 0x3040..0x30FF || code in 0xAC00..0xD7AF
                ) {
                    cjk++
                    letters++
                } else if (Character.isLetter(ch)) {
                    letters++
                }
                sampled++
                if (sampled > 1_200) break@outer
            }
        }
        if (letters == 0) return false
        return cjk.toDouble() / letters.toDouble() > 0.22
    }

    private fun codeLanguageLabel(language: String?): String {
        val raw = (language ?: "")
            .replace("language-", "", ignoreCase = true)
            .replace("lang-", "", ignoreCase = true)
            .trim()
        if (raw.isEmpty()) return "代码"
        return raw.substringBefore(' ').uppercase(Locale.ROOT)
    }

    private fun blockAlignmentFromOption(option: TextAlignmentOption): BlockTextAlignment = when (option) {
        TextAlignmentOption.AUTO, TextAlignmentOption.JUSTIFY -> BlockTextAlignment.JUSTIFY
        TextAlignmentOption.LEFT -> BlockTextAlignment.LEFT
        TextAlignmentOption.CENTER -> BlockTextAlignment.CENTER
        TextAlignmentOption.RIGHT -> BlockTextAlignment.RIGHT
    }
}
