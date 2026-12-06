package com.laplacereader.engine.render

import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.ColumnMode
import com.laplacereader.engine.model.BlockTextAlignment
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// MARK: - Pagination Models

/**
 * Exact slice of a chapter rendered on a single page column.
 *
 * Indexing invariants:
 * - [startParagraphIndex]..[endParagraphIndex] are inclusive indices into [ChapterRenderModel.paragraphs].
 * - [startCharOffset] is the inclusive char offset within `paragraphs[startParagraphIndex].text`.
 * - [endCharOffset] is the exclusive char offset within `paragraphs[endParagraphIndex].text`.
 * - [startOffsetInChapter]..<[endOffsetInChapter] partition `0..<model.plainText.length`
 *   with 100% contiguity (no gaps and no overlaps across pages).
 */
data class PageSlice(
    val chapterIndex: Int,
    val pageIndex: Int,
    val startParagraphIndex: Int,
    val endParagraphIndex: Int,
    val startCharOffset: Int,
    val endCharOffset: Int,
    val startOffsetInChapter: Int,
    val endOffsetInChapter: Int
) {
    val id: String
        get() = "$chapterIndex-$pageIndex"

    val chapterCharRange: IntRange
        get() = startOffsetInChapter until endOffsetInChapter

    val characterLength: Int
        get() = (endOffsetInChapter - startOffsetInChapter).coerceAtLeast(0)
}

data class ChapterPaginationResult(
    val chapterIndex: Int,
    val pages: List<PageSlice>,
    val columnsPerSpread: Int,
    val columnWidthPx: Float,
    val columnHeightPx: Float
) {
    val totalPages: Int
        get() = pages.size

    val totalSpreads: Int
        get() = max(1, ceil(pages.size.toDouble() / max(1, columnsPerSpread).toDouble()).toInt())
}

// MARK: - Book Pagination Engine

/**
 * Computes exact page slices for a [ChapterRenderModel], supporting single-column and
 * two-column spreads, book-wide progress & location mapping, a deterministic pure-JVM
 * line/metric paginator ([paginate]), and a pixel-accurate Android [StaticLayout]
 * paginator ([paginateWithLayout]) with automatic pure-JVM fallback.
 *
 * Ported faithfully from macOS `BookPaginationEngine.swift`.
 */
object BookPaginationEngine {

    const val DEFAULT_COLUMN_GAP_DP: Float = 60f
    private const val MAX_SAFETY_PAGES: Int = 5_000

    data class ColumnGeometry(
        val columns: Int,
        val columnWidthPx: Float,
        val columnHeightPx: Float
    )

    /**
     * Resolve effective column count (1 or 2) for a given viewport width (in dp) and [BookStyle].
     */
    fun effectiveColumnCount(viewportWidthDp: Double, style: BookStyle): Int = when (style.columnMode) {
        ColumnMode.SINGLE -> 1
        ColumnMode.DOUBLE -> if (viewportWidthDp >= 420.0) 2 else 1
        ColumnMode.AUTO -> if (viewportWidthDp >= style.columnThreshold) 2 else 1
    }

    /**
     * Compute the effective text column geometry inside a pixel viewport.
     */
    fun columnGeometry(
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        density: Float,
        style: BookStyle = BookStyle(),
        columnGapPx: Float = DEFAULT_COLUMN_GAP_DP * density.coerceAtLeast(0.5f)
    ): ColumnGeometry {
        val safeDensity = density.coerceAtLeast(0.5f)
        val safeViewW = viewportWidthPx.coerceAtLeast(1f)
        val safeViewH = viewportHeightPx.coerceAtLeast(1f)
        val viewportWidthDp = (safeViewW / safeDensity).toDouble()
        val cols = effectiveColumnCount(viewportWidthDp, style)

        val marginHPx = (max(8.0, style.marginHorizontal) * safeDensity).toFloat()
        val marginVPx = (max(8.0, style.marginVertical) * safeDensity).toFloat()

        val minUsableW = min(safeViewW, 160f * safeDensity)
        val minUsableH = min(safeViewH, 160f * safeDensity)
        val usableWidth = max(minUsableW, safeViewW - marginHPx * 2f)
        val usableHeight = max(minUsableH, safeViewH - marginVPx * 2f)

        val colWidth = if (cols == 2) {
            val minCol = min(usableWidth / 2f, 140f * safeDensity)
            max(minCol, floor((usableWidth - columnGapPx) / 2f))
        } else {
            floor(usableWidth)
        }
        return ColumnGeometry(
            columns = cols,
            columnWidthPx = colWidth.coerceAtLeast(1f),
            columnHeightPx = floor(usableHeight).coerceAtLeast(1f)
        )
    }

    // MARK: - Pure-JVM Deterministic Metric Paginator

    /**
     * Pure-JVM line/metric paginator guaranteeing 100% contiguous coverage of every
     * paragraph and character in [model] with zero Android framework dependency.
     */
    fun paginate(
        model: ChapterRenderModel,
        chapterIndex: Int,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        density: Float,
        style: BookStyle = BookStyle()
    ): ChapterPaginationResult {
        val safeDensity = density.coerceAtLeast(0.5f)
        val geom = columnGeometry(
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
            density = safeDensity,
            style = style
        )

        if (model.paragraphs.isEmpty()) {
            return emptyPaginationResult(chapterIndex, geom)
        }

        val paragraphBlocks = model.paragraphs.mapIndexed { pIdx, para ->
            measureParagraphPureJvm(
                paragraphIndex = pIdx,
                paragraph = para,
                columnWidthPx = geom.columnWidthPx,
                columnHeightPx = geom.columnHeightPx,
                density = safeDensity
            )
        }

        val pages = packMeasuredParagraphs(
            model = model,
            chapterIndex = chapterIndex,
            measured = paragraphBlocks,
            columnHeightPx = geom.columnHeightPx
        )

        return ChapterPaginationResult(
            chapterIndex = chapterIndex,
            pages = pages,
            columnsPerSpread = geom.columns,
            columnWidthPx = geom.columnWidthPx,
            columnHeightPx = geom.columnHeightPx
        )
    }

    // MARK: - Native Android StaticLayout Paginator (with Pure-JVM Fallback)

    /**
     * Pixel-accurate native Android [StaticLayout] paginator.
     * Automatically falls back to [paginate] when running in non-Robolectric JVM unit tests
     * where Android framework layout classes are stubbed.
     */
    fun paginateWithLayout(
        model: ChapterRenderModel,
        chapterIndex: Int,
        viewportWidthPx: Float,
        viewportHeightPx: Float,
        density: Float,
        style: BookStyle = BookStyle(),
        textPaintFactory: ((RenderedParagraph) -> TextPaint)? = null
    ): ChapterPaginationResult {
        val safeDensity = density.coerceAtLeast(0.5f)
        val geom = columnGeometry(
            viewportWidthPx = viewportWidthPx,
            viewportHeightPx = viewportHeightPx,
            density = safeDensity,
            style = style
        )

        if (model.paragraphs.isEmpty()) {
            return emptyPaginationResult(chapterIndex, geom)
        }

        if (!isStaticLayoutAvailable()) {
            return paginate(
                model = model,
                chapterIndex = chapterIndex,
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                density = safeDensity,
                style = style
            )
        }

        val paragraphBlocks = model.paragraphs.mapIndexed { pIdx, para ->
            measureParagraphWithStaticLayout(
                paragraphIndex = pIdx,
                paragraph = para,
                isCJK = model.isCJK,
                columnWidthPx = geom.columnWidthPx,
                columnHeightPx = geom.columnHeightPx,
                density = safeDensity,
                textPaintFactory = textPaintFactory
            )
        }

        val pages = packMeasuredParagraphs(
            model = model,
            chapterIndex = chapterIndex,
            measured = paragraphBlocks,
            columnHeightPx = geom.columnHeightPx
        )

        return ChapterPaginationResult(
            chapterIndex = chapterIndex,
            pages = pages,
            columnsPerSpread = geom.columns,
            columnWidthPx = geom.columnWidthPx,
            columnHeightPx = geom.columnHeightPx
        )
    }

    // MARK: - Page & Progress Mapping

    /** Find the page index containing [forCharacterOffset]. */
    fun pageIndex(forCharacterOffset: Int, pages: List<PageSlice>): Int {
        if (pages.isEmpty()) return 0
        val clamped = forCharacterOffset.coerceAtLeast(0)
        for (page in pages) {
            if (clamped >= page.startOffsetInChapter && clamped < page.endOffsetInChapter) {
                return page.pageIndex
            }
        }
        val last = pages.last()
        if (clamped >= last.endOffsetInChapter) {
            return last.pageIndex
        }
        var best = pages.first().pageIndex
        for (page in pages) {
            if (page.startOffsetInChapter <= clamped) {
                best = page.pageIndex
            } else {
                break
            }
        }
        return best
    }

    /** Find the page index containing [forCharacterOffset] within a [ChapterPaginationResult]. */
    fun pageIndex(forCharacterOffset: Int, pagination: ChapterPaginationResult): Int =
        pageIndex(forCharacterOffset, pagination.pages)

    /** Return the starting chapter character offset of [forPageIndex]. */
    fun characterOffset(forPageIndex: Int, pages: List<PageSlice>): Int {
        if (pages.isEmpty()) return 0
        val clamped = forPageIndex.coerceIn(0, pages.lastIndex)
        return pages[clamped].startOffsetInChapter
    }

    /** Return the starting chapter character offset of [forPageIndex] within [pagination]. */
    fun characterOffset(forPageIndex: Int, pagination: ChapterPaginationResult): Int =
        characterOffset(forPageIndex, pagination.pages)

    /** Compute overall book reading progress (`0.0..1.0`) from chapter index and character offset. */
    fun bookProgress(
        chapterIndex: Int,
        characterOffset: Int,
        chapterLengths: List<Int>
    ): Double {
        if (chapterLengths.isEmpty()) return 0.0
        val total = chapterLengths.sumOf { it.coerceAtLeast(0).toLong() }
        val clampedChapter = chapterIndex.coerceIn(0, chapterLengths.lastIndex)
        if (total <= 0L) {
            return (clampedChapter.toDouble() / max(1, chapterLengths.size).toDouble()).coerceIn(0.0, 1.0)
        }
        var priorChars = 0L
        for (i in 0 until clampedChapter) {
            priorChars += chapterLengths[i].coerceAtLeast(0).toLong()
        }
        val chapterLen = chapterLengths[clampedChapter].coerceAtLeast(0)
        val inChapter = characterOffset.coerceIn(0, chapterLen).toLong()
        return ((priorChars + inChapter).toDouble() / total.toDouble()).coerceIn(0.0, 1.0)
    }

    /** Restore a [BookLocation] from a book-wide progress fraction (`0.0..1.0`). */
    fun locationForBookProgress(
        progress: Double,
        chapterLengths: List<Int>
    ): BookLocation {
        if (chapterLengths.isEmpty()) {
            return BookLocation(chapterIndex = 0, characterOffset = 0)
        }
        val clampedProgress = progress.coerceIn(0.0, 1.0)
        val total = chapterLengths.sumOf { it.coerceAtLeast(0).toLong() }
        if (total <= 0L) {
            val idx = min(chapterLengths.lastIndex, floor(clampedProgress * chapterLengths.size).toInt())
            return BookLocation(chapterIndex = idx.coerceAtLeast(0), characterOffset = 0)
        }

        val targetChar = Math.round(clampedProgress * total.toDouble())
        var running = 0L
        for ((idx, rawLen) in chapterLengths.withIndex()) {
            val len = rawLen.coerceAtLeast(0).toLong()
            if (running + len >= targetChar || idx == chapterLengths.lastIndex) {
                val offset = (targetChar - running).coerceIn(0L, len).toInt()
                return BookLocation(chapterIndex = idx, characterOffset = offset)
            }
            running += len
        }
        return BookLocation(chapterIndex = chapterLengths.lastIndex, characterOffset = 0)
    }

    // MARK: - Internal Measured Lines & Shared Contiguous Page Packer

    private data class MeasuredLine(
        val localStart: Int,
        val localEnd: Int,
        val heightPx: Float
    )

    private data class MeasuredParagraph(
        val paragraphIndex: Int,
        val pageBreakBefore: Boolean,
        val spacingBeforePx: Float,
        val spacingAfterPx: Float,
        val lines: List<MeasuredLine>
    )

    private data class RawPageBuilder(
        val startParagraphIndex: Int,
        var endParagraphIndex: Int,
        val startCharOffset: Int,
        var endCharOffset: Int
    )

    private fun emptyPaginationResult(
        chapterIndex: Int,
        geom: ColumnGeometry
    ): ChapterPaginationResult {
        val emptySlice = PageSlice(
            chapterIndex = chapterIndex,
            pageIndex = 0,
            startParagraphIndex = 0,
            endParagraphIndex = 0,
            startCharOffset = 0,
            endCharOffset = 0,
            startOffsetInChapter = 0,
            endOffsetInChapter = 0
        )
        return ChapterPaginationResult(
            chapterIndex = chapterIndex,
            pages = listOf(emptySlice),
            columnsPerSpread = geom.columns,
            columnWidthPx = geom.columnWidthPx,
            columnHeightPx = geom.columnHeightPx
        )
    }

    private fun packMeasuredParagraphs(
        model: ChapterRenderModel,
        chapterIndex: Int,
        measured: List<MeasuredParagraph>,
        columnHeightPx: Float
    ): List<PageSlice> {
        val paragraphs = model.paragraphs
        if (paragraphs.isEmpty()) return emptyList()

        val rawPages = mutableListOf<RawPageBuilder>()
        var currentPage: RawPageBuilder? = null
        var currentY = 0f

        fun flushCurrentPage() {
            currentPage?.let { rawPages.add(it) }
            currentPage = null
            currentY = 0f
        }

        for (mp in measured) {
            if (mp.pageBreakBefore && currentPage != null && rawPages.size < MAX_SAFETY_PAGES - 1) {
                flushCurrentPage()
            }

            val lines = mp.lines
            for (lineIdx in lines.indices) {
                val line = lines[lineIdx]
                val isFirstLineOfPara = (lineIdx == 0)
                val isLastLineOfPara = (lineIdx == lines.lastIndex)

                val topSpacing = if (isFirstLineOfPara && currentPage != null) mp.spacingBeforePx else 0f
                val neededHeight = topSpacing + line.heightPx

                val hitSafetyCap = rawPages.size >= MAX_SAFETY_PAGES - 1
                if (currentPage != null && !hitSafetyCap && currentY + neededHeight > columnHeightPx) {
                    flushCurrentPage()
                }

                val effectiveTopSpacing = if (isFirstLineOfPara && currentPage != null) mp.spacingBeforePx else 0f
                val bottomSpacing = if (isLastLineOfPara) mp.spacingAfterPx else 0f

                val active = currentPage
                if (active == null) {
                    currentPage = RawPageBuilder(
                        startParagraphIndex = mp.paragraphIndex,
                        endParagraphIndex = mp.paragraphIndex,
                        startCharOffset = line.localStart,
                        endCharOffset = line.localEnd
                    )
                    currentY = line.heightPx + bottomSpacing
                } else {
                    active.endParagraphIndex = mp.paragraphIndex
                    active.endCharOffset = line.localEnd
                    currentY += effectiveTopSpacing + line.heightPx + bottomSpacing
                }
            }
        }
        flushCurrentPage()

        if (rawPages.isEmpty()) {
            val lastPara = paragraphs.last()
            return listOf(
                PageSlice(
                    chapterIndex = chapterIndex,
                    pageIndex = 0,
                    startParagraphIndex = 0,
                    endParagraphIndex = paragraphs.lastIndex,
                    startCharOffset = 0,
                    endCharOffset = lastPara.text.length,
                    startOffsetInChapter = 0,
                    endOffsetInChapter = model.plainText.length
                )
            )
        }

        // Compute strictly contiguous chapter offsets [0, model.plainText.length)
        val startOffsets = IntArray(rawPages.size) { idx ->
            val p = rawPages[idx]
            val para = paragraphs[p.startParagraphIndex]
            (para.charStart + p.startCharOffset).coerceIn(0, model.plainText.length)
        }
        if (startOffsets.isNotEmpty()) {
            startOffsets[0] = 0
        }

        val slices = ArrayList<PageSlice>(rawPages.size)
        for (idx in rawPages.indices) {
            val raw = rawPages[idx]
            val startInChapter = startOffsets[idx]
            val endInChapter = if (idx < rawPages.lastIndex) {
                startOffsets[idx + 1].coerceAtLeast(startInChapter)
            } else {
                model.plainText.length.coerceAtLeast(startInChapter)
            }
            slices.add(
                PageSlice(
                    chapterIndex = chapterIndex,
                    pageIndex = idx,
                    startParagraphIndex = raw.startParagraphIndex,
                    endParagraphIndex = raw.endParagraphIndex,
                    startCharOffset = raw.startCharOffset,
                    endCharOffset = raw.endCharOffset,
                    startOffsetInChapter = startInChapter,
                    endOffsetInChapter = endInChapter
                )
            )
        }
        return slices
    }

    // MARK: - Pure-JVM Paragraph Line Measurement

    private fun measureParagraphPureJvm(
        paragraphIndex: Int,
        paragraph: RenderedParagraph,
        columnWidthPx: Float,
        columnHeightPx: Float,
        density: Float
    ): MeasuredParagraph {
        val metricScale = if (paragraph.layoutDensity > 0f) {
            density / paragraph.layoutDensity
        } else {
            density
        }
        val spacingBeforePx = (paragraph.paragraphSpacingBeforePx * metricScale).toFloat().coerceAtLeast(0f)
        val spacingAfterPx = (paragraph.paragraphSpacingPx * metricScale).toFloat().coerceAtLeast(0f)
        val firstLineIndentPx = (paragraph.firstLineIndentPx * metricScale).toFloat().coerceAtLeast(0f)
        val headIndentPx = (paragraph.headIndentPx * metricScale).toFloat().coerceAtLeast(0f)
        val tailIndentPx = (paragraph.tailIndentPx * metricScale).toFloat().coerceAtLeast(0f)

        val text = paragraph.text

        if (paragraph.kind == ParagraphKind.IMAGE && paragraph.imageData != null && paragraph.imageData.isNotEmpty()) {
            val imgHeight = estimateImageHeightPx(
                imageData = paragraph.imageData,
                columnWidthPx = columnWidthPx,
                columnHeightPx = columnHeightPx
            )
            return MeasuredParagraph(
                paragraphIndex = paragraphIndex,
                pageBreakBefore = paragraph.pageBreakBefore,
                spacingBeforePx = spacingBeforePx,
                spacingAfterPx = spacingAfterPx,
                lines = listOf(MeasuredLine(0, text.length, imgHeight))
            )
        }

        val fontSizePx = (paragraph.fontSizeSp * density).toFloat().coerceAtLeast(8f)
        val lineHeightPx = (fontSizePx * 1.18 * paragraph.lineHeightMultiple.coerceIn(1.0, 3.0))
            .toFloat()
            .coerceAtLeast(fontSizePx)

        if (text.isEmpty()) {
            return MeasuredParagraph(
                paragraphIndex = paragraphIndex,
                pageBreakBefore = paragraph.pageBreakBefore,
                spacingBeforePx = spacingBeforePx,
                spacingAfterPx = spacingAfterPx,
                lines = listOf(MeasuredLine(0, 0, lineHeightPx))
            )
        }

        val letterSpacingPx = (paragraph.letterSpacingEm * fontSizePx).toFloat()
        val firstLineWidth = max(fontSizePx * 2f, columnWidthPx - firstLineIndentPx - tailIndentPx)
        val restLineWidth = max(fontSizePx * 2f, columnWidthPx - headIndentPx - tailIndentPx)

        val lines = mutableListOf<MeasuredLine>()
        val n = text.length
        var lineStart = 0
        var lineNumber = 0

        while (lineStart < n) {
            val maxLineWidth = if (lineNumber == 0) firstLineWidth else restLineWidth
            var cursor = lineStart
            var width = 0f
            var lastSoftBreak = -1

            while (cursor < n) {
                val ch = text[cursor]
                if (ch == '\n') {
                    cursor++
                    break
                }

                val adv = estimateCharWidthPx(ch, fontSizePx, paragraph.isMonospace) + letterSpacingPx
                if (cursor > lineStart && width + adv > maxLineWidth) {
                    if (lastSoftBreak > lineStart && !paragraph.isMonospace) {
                        cursor = lastSoftBreak
                    }
                    break
                }
                width += adv
                cursor++

                if (isSoftBreakAfter(ch)) {
                    lastSoftBreak = cursor
                }
            }

            if (cursor <= lineStart) {
                cursor = min(n, lineStart + 1)
            }
            lines.add(MeasuredLine(lineStart, cursor, lineHeightPx))
            lineStart = cursor
            lineNumber++
        }

        return MeasuredParagraph(
            paragraphIndex = paragraphIndex,
            pageBreakBefore = paragraph.pageBreakBefore,
            spacingBeforePx = spacingBeforePx,
            spacingAfterPx = spacingAfterPx,
            lines = lines
        )
    }

    private fun estimateCharWidthPx(ch: Char, fontSizePx: Float, isMonospace: Boolean): Float {
        if (isFullwidthOrCJK(ch)) return fontSizePx * 1.0f
        if (ch == '\t') return fontSizePx * 2.4f
        if (isMonospace) return fontSizePx * 0.60f
        return when (ch) {
            ' ' -> fontSizePx * 0.30f
            'i', 'l', 'I', 'j', 't', 'f', 'r', '1', '.', ',', ':', ';', '!', '\'', '|', '(', ')' ->
                fontSizePx * 0.34f
            'm', 'w', 'M', 'W', '@', '%', '#' -> fontSizePx * 0.78f
            in 'A'..'Z' -> fontSizePx * 0.64f
            in 'a'..'z', in '0'..'9' -> fontSizePx * 0.54f
            else -> fontSizePx * 0.56f
        }
    }

    private fun isFullwidthOrCJK(ch: Char): Boolean {
        val c = ch.code
        return c in 0x2E80..0x9FFF ||
            c in 0xAC00..0xD7AF ||
            c in 0xF900..0xFAFF ||
            c in 0xFE30..0xFE4F ||
            c in 0xFF00..0xFF60 ||
            c in 0xFFE0..0xFFE6
    }

    private fun isSoftBreakAfter(ch: Char): Boolean =
        ch == ' ' || ch == '\t' || ch == '-' || ch == '/' || isFullwidthOrCJK(ch)

    // MARK: - Native Android StaticLayout Measurement

    private fun isStaticLayoutAvailable(): Boolean = runCatching {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        paint.textSize = 36f
        val layout = StaticLayout.Builder.obtain("A", 0, 1, paint, 400).build()
        layout.lineCount >= 1 && layout.getLineEnd(0) == 1 && layout.height > 0
    }.getOrDefault(false)

    private fun measureParagraphWithStaticLayout(
        paragraphIndex: Int,
        paragraph: RenderedParagraph,
        isCJK: Boolean,
        columnWidthPx: Float,
        columnHeightPx: Float,
        density: Float,
        textPaintFactory: ((RenderedParagraph) -> TextPaint)?
    ): MeasuredParagraph {
        val metricScale = if (paragraph.layoutDensity > 0f) {
            density / paragraph.layoutDensity
        } else {
            density
        }
        val spacingBeforePx = (paragraph.paragraphSpacingBeforePx * metricScale).toFloat().coerceAtLeast(0f)
        val spacingAfterPx = (paragraph.paragraphSpacingPx * metricScale).toFloat().coerceAtLeast(0f)
        val tailIndentPx = (paragraph.tailIndentPx * metricScale).toFloat().coerceAtLeast(0f)
        val text = paragraph.text

        if (paragraph.kind == ParagraphKind.IMAGE && paragraph.imageData != null && paragraph.imageData.isNotEmpty()) {
            val imgHeight = estimateImageHeightPx(paragraph.imageData, columnWidthPx, columnHeightPx)
            return MeasuredParagraph(
                paragraphIndex = paragraphIndex,
                pageBreakBefore = paragraph.pageBreakBefore,
                spacingBeforePx = spacingBeforePx,
                spacingAfterPx = spacingAfterPx,
                lines = listOf(MeasuredLine(0, text.length, imgHeight))
            )
        }

        if (text.isEmpty()) {
            val fontSizePx = (paragraph.fontSizeSp * density).toFloat().coerceAtLeast(8f)
            val lineHeightPx = (fontSizePx * 1.18 * paragraph.lineHeightMultiple.coerceIn(1.0, 3.0)).toFloat()
            return MeasuredParagraph(
                paragraphIndex = paragraphIndex,
                pageBreakBefore = paragraph.pageBreakBefore,
                spacingBeforePx = spacingBeforePx,
                spacingAfterPx = spacingAfterPx,
                lines = listOf(MeasuredLine(0, 0, lineHeightPx))
            )
        }

        val measuredLines = runCatching {
            val paint = textPaintFactory?.invoke(paragraph) ?: defaultTextPaint(paragraph, density)
            val spannable = ChapterDocumentBuilder.buildSpannable(paragraph, density)
            val source: CharSequence = if (spannable.length == text.length) spannable else text
            val availWidth = max(1, (columnWidthPx - tailIndentPx).roundToInt())

            val builder = StaticLayout.Builder
                .obtain(source, 0, source.length, paint, availWidth)
                .setAlignment(layoutAlignment(paragraph.alignment))
                .setLineSpacing(0f, paragraph.lineHeightMultiple.toFloat().coerceIn(1f, 3f))
                .setIncludePad(false)
                .setBreakStrategy(Layout.BREAK_STRATEGY_HIGH_QUALITY)
                .setHyphenationFrequency(
                    if (!isCJK && paragraph.alignment == BlockTextAlignment.JUSTIFY) {
                        Layout.HYPHENATION_FREQUENCY_NORMAL
                    } else {
                        Layout.HYPHENATION_FREQUENCY_NONE
                    }
                )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
                paragraph.alignment == BlockTextAlignment.JUSTIFY
            ) {
                builder.setJustificationMode(Layout.JUSTIFICATION_MODE_INTER_WORD)
            }

            val layout = builder.build()
            if (layout.lineCount <= 0) return@runCatching null

            val list = ArrayList<MeasuredLine>(layout.lineCount)
            var prevEnd = 0
            for (lineIdx in 0 until layout.lineCount) {
                val rawStart = layout.getLineStart(lineIdx).coerceIn(0, text.length)
                val rawEnd = layout.getLineEnd(lineIdx).coerceIn(rawStart, text.length)
                val start = if (lineIdx == 0) 0 else prevEnd
                val end = if (lineIdx == layout.lineCount - 1) text.length else max(start, rawEnd)
                val h = (layout.getLineBottom(lineIdx) - layout.getLineTop(lineIdx)).toFloat().coerceAtLeast(1f)
                if (end > start || (lineIdx == 0 && text.isEmpty())) {
                    list.add(MeasuredLine(start, end, h))
                    prevEnd = end
                }
            }
            if (list.isEmpty() || prevEnd < text.length) null else list
        }.getOrNull()

        if (measuredLines == null) {
            return measureParagraphPureJvm(
                paragraphIndex = paragraphIndex,
                paragraph = paragraph,
                columnWidthPx = columnWidthPx,
                columnHeightPx = columnHeightPx,
                density = density
            )
        }

        return MeasuredParagraph(
            paragraphIndex = paragraphIndex,
            pageBreakBefore = paragraph.pageBreakBefore,
            spacingBeforePx = spacingBeforePx,
            spacingAfterPx = spacingAfterPx,
            lines = measuredLines
        )
    }

    private fun defaultTextPaint(paragraph: RenderedParagraph, density: Float): TextPaint {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        paint.textSize = (paragraph.fontSizeSp * density).toFloat().coerceAtLeast(8f)
        val styleBits = when {
            paragraph.fontWeight >= 600 && paragraph.isItalic -> Typeface.BOLD_ITALIC
            paragraph.fontWeight >= 600 -> Typeface.BOLD
            paragraph.isItalic -> Typeface.ITALIC
            else -> Typeface.NORMAL
        }
        val baseFamily = if (paragraph.isMonospace) Typeface.MONOSPACE else Typeface.SERIF
        paint.typeface = Typeface.create(baseFamily, styleBits)
        if (paragraph.letterSpacingEm != 0.0) {
            paint.letterSpacing = paragraph.letterSpacingEm.toFloat()
        }
        return paint
    }

    private fun layoutAlignment(align: BlockTextAlignment): Layout.Alignment = when (align) {
        BlockTextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
        BlockTextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
        BlockTextAlignment.LEFT, BlockTextAlignment.JUSTIFY -> Layout.Alignment.ALIGN_NORMAL
    }

    // MARK: - Pure-Kotlin Image Dimension Sniffing

    private fun estimateImageHeightPx(
        imageData: ByteArray,
        columnWidthPx: Float,
        columnHeightPx: Float
    ): Float {
        val maxW = max(60f, columnWidthPx)
        val maxH = max(80f, min(columnHeightPx * 0.85f, maxW * 1.35f))
        val dims = sniffImageDimensions(imageData)
        if (dims != null && dims.first > 0 && dims.second > 0) {
            val w = dims.first.toFloat()
            val h = dims.second.toFloat()
            val scale = min(1f, min(maxW / w, maxH / h))
            return max(24f, floor(h * scale))
        }
        return min(maxW * 0.65f, columnHeightPx * 0.55f).coerceAtLeast(48f)
    }

    private fun sniffImageDimensions(bytes: ByteArray): Pair<Int, Int>? {
        val len = bytes.size
        if (len < 10) return null

        // PNG: 89 50 4E 47 0D 0A 1A 0A, IHDR width@16..19, height@20..23
        if (len >= 24 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) {
            val w = readInt32BE(bytes, 16)
            val h = readInt32BE(bytes, 20)
            if (w > 0 && h > 0) return w to h
        }

        // GIF: GIF87a / GIF89a, width LE@6..7, height LE@8..9
        if (len >= 10 &&
            bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() && bytes[2] == 'F'.code.toByte()
        ) {
            val w = readUInt16LE(bytes, 6)
            val h = readUInt16LE(bytes, 8)
            if (w > 0 && h > 0) return w to h
        }

        // JPEG: FF D8 ... SOF marker
        if (bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
            var offset = 2
            while (offset + 9 < len) {
                while (offset < len && bytes[offset] != 0xFF.toByte()) offset++
                while (offset < len && bytes[offset] == 0xFF.toByte()) offset++
                if (offset >= len) break
                val marker = bytes[offset].toInt() and 0xFF
                offset++
                if (marker == 0xD9 || marker == 0xDA) break
                if (marker == 0x01 || marker in 0xD0..0xD7) continue
                if (offset + 2 > len) break
                val segLen = readUInt16BE(bytes, offset)
                if (segLen < 2 || offset + segLen > len) break
                val isSOF = marker in 0xC0..0xC3 || marker in 0xC5..0xC7 ||
                    marker in 0xC9..0xCB || marker in 0xCD..0xCF
                if (isSOF && segLen >= 7) {
                    val h = readUInt16BE(bytes, offset + 3)
                    val w = readUInt16BE(bytes, offset + 5)
                    if (w > 0 && h > 0) return w to h
                }
                offset += segLen
            }
        }

        // WebP: RIFF....WEBP
        if (len >= 30 &&
            bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() &&
            bytes[2] == 'F'.code.toByte() && bytes[3] == 'F'.code.toByte() &&
            bytes[8] == 'W'.code.toByte() && bytes[9] == 'E'.code.toByte() &&
            bytes[10] == 'B'.code.toByte() && bytes[11] == 'P'.code.toByte()
        ) {
            val chunk = String(bytes, 12, 4, Charsets.US_ASCII)
            when (chunk) {
                "VP8 " -> if (len >= 30) {
                    val w = readUInt16LE(bytes, 26) and 0x3FFF
                    val h = readUInt16LE(bytes, 28) and 0x3FFF
                    if (w > 0 && h > 0) return w to h
                }
                "VP8L" -> if (len >= 25) {
                    val b0 = bytes[21].toInt() and 0xFF
                    val b1 = bytes[22].toInt() and 0xFF
                    val b2 = bytes[23].toInt() and 0xFF
                    val b3 = bytes[24].toInt() and 0xFF
                    val bits = b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
                    val w = (bits and 0x3FFF) + 1
                    val h = ((bits ushr 14) and 0x3FFF) + 1
                    if (w > 0 && h > 0) return w to h
                }
                "VP8X" -> if (len >= 30) {
                    val w = 1 + ((bytes[24].toInt() and 0xFF) or
                        ((bytes[25].toInt() and 0xFF) shl 8) or
                        ((bytes[26].toInt() and 0xFF) shl 16))
                    val h = 1 + ((bytes[27].toInt() and 0xFF) or
                        ((bytes[28].toInt() and 0xFF) shl 8) or
                        ((bytes[29].toInt() and 0xFF) shl 16))
                    if (w > 0 && h > 0) return w to h
                }
            }
        }

        return null
    }

    private fun readInt32BE(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 24) or
            ((b[o + 1].toInt() and 0xFF) shl 16) or
            ((b[o + 2].toInt() and 0xFF) shl 8) or
            (b[o + 3].toInt() and 0xFF)

    private fun readUInt16BE(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)

    private fun readUInt16LE(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
}
