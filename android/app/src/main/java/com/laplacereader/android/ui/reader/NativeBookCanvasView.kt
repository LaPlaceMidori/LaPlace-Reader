package com.laplacereader.android.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.text.LineBreakConfig
import android.os.Build
import android.text.Layout
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.StaticLayout
import android.text.TextPaint
import android.text.style.AbsoluteSizeSpan
import android.text.style.AlignmentSpan
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.text.style.LeadingMarginSpan
import android.text.style.StrikethroughSpan
import android.text.style.StyleSpan
import android.text.style.SuperscriptSpan
import android.text.style.TypefaceSpan
import android.text.style.UnderlineSpan
import android.util.LruCache
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.laplacereader.android.ui.common.parseHexColor
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.PageTurnStyle
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.WritingMode
import com.laplacereader.engine.model.BlockTextAlignment
import com.laplacereader.engine.model.BookChapter
import com.laplacereader.engine.render.BookPaginationEngine
import com.laplacereader.engine.render.ChapterPaginationResult
import com.laplacereader.engine.render.ChapterRenderModel
import com.laplacereader.engine.render.CodeSyntaxHighlighter
import com.laplacereader.engine.render.PageSlice
import com.laplacereader.engine.render.ParagraphKind
import com.laplacereader.engine.render.RenderedParagraph
import com.laplacereader.engine.render.ResolvedBoxDecoration
import com.laplacereader.engine.render.SemanticDecorationKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

// MARK: - Inline Image Bitmap Cache

private object InlineImageBitmapCache {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.byteCount / 1024)
    }

    fun getOrDecode(key: String, bytes: ByteArray, maxWidthPx: Int): Bitmap? {
        cache.get(key)?.let { if (!it.isRecycled) return it }
        val decoded = runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            val targetMax = max(256, maxWidthPx)
            var sample = 1
            while (bounds.outWidth / sample > targetMax * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
        }.getOrNull() ?: return null
        cache.put(key, decoded)
        return decoded
    }
}

// MARK: - Unified Native Book Canvas View (ZERO WebView!)

/**
 * 100% pure native Android book renderer supporting:
 * - Paginated 1-column & 2-column spreads with direct responsive margins, whisper-thin faded
 *   center hairline, smooth slide/instant turns, and mid-paragraph continuation indent fix.
 * - Continuous vertical scrolling (`PageTurnStyle.SCROLL`) via `LazyColumn`.
 * - Traditional right-to-left vertical CJK layout (`WritingMode.VERTICAL_RL`) with rotated
 *   punctuation and kinsoku line-breaking.
 * - Native Canvas rendering of EPUB CSS boxes (incl. `double` borders), blockquotes, syntax-highlighted
 *   code cards with language header, tables, horizontal rules, rounded inline images, soft glyph-hugging
 *   highlights, underlines, native Bezier wavy underlines, TTS & search highlights, and interactive
 *   long-press selection with draggable start/end handles.
 */
@Composable
fun NativeBookCanvasView(
    chapter: BookChapter,
    renderModel: ChapterRenderModel,
    style: BookStyle,
    theme: ReadTheme,
    eInkMode: Boolean,
    currentPageIndex: Int,
    scrollToCharacterOffset: Int?,
    scrollToken: Int,
    activeSelection: ReaderSelection?,
    notes: List<BookNote>,
    ttsHighlightRange: IntRange?,
    searchHighlightRange: IntRange?,
    storagePaths: AppStoragePaths?,
    embeddedFonts: List<File>,
    modifier: Modifier = Modifier,
    onPaginationUpdated: (ChapterPaginationResult) -> Unit,
    onScrollProgress: (characterOffset: Int, chapterProgress: Double) -> Unit,
    onSelectionChanged: (ReaderSelection?) -> Unit,
    onNoteClicked: (BookNote, Rect) -> Unit,
    onImageClicked: (LightboxImageItem) -> Unit,
    onFootnoteClicked: (FootnotePopupItem) -> Unit,
    onLinkClicked: (String) -> Unit,
    onTTSSentenceClicked: () -> Unit,
    onPageNavigate: (delta: Int) -> Unit,
    onCanvasTapZone: (xRatio: Float) -> Unit
) {
    val density = LocalDensity.current.density
    val isVerticalCJK = style.writingMode == WritingMode.VERTICAL_RL
    val isScrollMode = style.pageTurnStyle == PageTurnStyle.SCROLL && !isVerticalCJK

    val inkColorArgb = remember(theme, eInkMode, renderModel.textColorHex) {
        if (eInkMode) 0xFF111111.toInt()
        else CodeSyntaxHighlighter.parseColorArgb(renderModel.textColorHex)
            ?: parseHexColor(theme.textColorHex).toArgb()
    }
    val accentColorArgb = remember(eInkMode, renderModel.resolvedAccentHex, theme.accentColorHex) {
        if (eInkMode) 0xFF111111.toInt()
        else CodeSyntaxHighlighter.parseColorArgb(renderModel.resolvedAccentHex)
            ?: parseHexColor(theme.accentColorHex).toArgb()
    }

    val paintFactory = remember(style.fontFamily, style.fontWeight, storagePaths, embeddedFonts, density) {
        { para: RenderedParagraph ->
            NativeParagraphRenderer.createBaseTextPaint(
                paragraph = para,
                style = style,
                density = density,
                storagePaths = storagePaths,
                embeddedFonts = embeddedFonts
            )
        }
    }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val viewportWidthPx = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val viewportHeightPx = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val viewportWidthDp = viewportWidthPx / density
        val viewportHeightDp = viewportHeightPx / density

        when {
            isVerticalCJK -> {
                VerticalCJKReaderCanvas(
                    chapter = chapter,
                    renderModel = renderModel,
                    style = style,
                    inkColorArgb = inkColorArgb,
                    accentColorArgb = accentColorArgb,
                    eInkMode = eInkMode,
                    storagePaths = storagePaths,
                    embeddedFonts = embeddedFonts,
                    scrollToCharacterOffset = scrollToCharacterOffset,
                    scrollToken = scrollToken,
                    activeSelection = activeSelection,
                    ttsHighlightRange = ttsHighlightRange,
                    searchHighlightRange = searchHighlightRange,
                    onScrollProgress = onScrollProgress,
                    onSelectionChanged = onSelectionChanged,
                    onCanvasTapZone = onCanvasTapZone,
                    modifier = Modifier.fillMaxSize()
                )
            }

            isScrollMode -> {
                val marginHDp = directHorizontalMarginDp(viewportWidthDp.toDouble(), style.marginHorizontal)
                val marginVDp = directVerticalMarginDp(viewportHeightDp.toDouble(), style.marginVertical)
                ContinuousScrollReaderView(
                    chapter = chapter,
                    renderModel = renderModel,
                    style = style,
                    theme = theme,
                    eInkMode = eInkMode,
                    marginHDp = marginHDp,
                    marginVDp = marginVDp,
                    columnWidthPx = max(120f, viewportWidthPx - marginHDp * 2f * density),
                    viewportHeightPx = viewportHeightPx,
                    inkColorArgb = inkColorArgb,
                    accentColorArgb = accentColorArgb,
                    paintFactory = paintFactory,
                    notes = notes,
                    activeSelection = activeSelection,
                    ttsHighlightRange = ttsHighlightRange,
                    searchHighlightRange = searchHighlightRange,
                    scrollToCharacterOffset = scrollToCharacterOffset,
                    scrollToken = scrollToken,
                    onScrollProgress = onScrollProgress,
                    onSelectionChanged = onSelectionChanged,
                    onNoteClicked = onNoteClicked,
                    onImageClicked = onImageClicked,
                    onFootnoteClicked = onFootnoteClicked,
                    onLinkClicked = onLinkClicked,
                    onTTSSentenceClicked = onTTSSentenceClicked,
                    onCanvasTapZone = onCanvasTapZone,
                    modifier = Modifier.fillMaxSize()
                )
            }

            else -> {
                PaginatedSpreadReaderView(
                    chapter = chapter,
                    renderModel = renderModel,
                    style = style,
                    theme = theme,
                    eInkMode = eInkMode,
                    viewportWidthPx = viewportWidthPx,
                    viewportHeightPx = viewportHeightPx,
                    density = density,
                    currentPageIndex = currentPageIndex,
                    inkColorArgb = inkColorArgb,
                    accentColorArgb = accentColorArgb,
                    paintFactory = paintFactory,
                    notes = notes,
                    activeSelection = activeSelection,
                    ttsHighlightRange = ttsHighlightRange,
                    searchHighlightRange = searchHighlightRange,
                    onPaginationUpdated = onPaginationUpdated,
                    onSelectionChanged = onSelectionChanged,
                    onNoteClicked = onNoteClicked,
                    onImageClicked = onImageClicked,
                    onFootnoteClicked = onFootnoteClicked,
                    onLinkClicked = onLinkClicked,
                    onTTSSentenceClicked = onTTSSentenceClicked,
                    onPageNavigate = onPageNavigate,
                    onCanvasTapZone = onCanvasTapZone,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

// MARK: - Direct User-Controlled Responsive Margins (Zero Silent Clamp!)

private fun directHorizontalMarginDp(viewportWidthDp: Double, requestedMarginDp: Double): Float {
    val maxMargin = max(12.0, viewportWidthDp * 0.36)
    return floor(requestedMarginDp.coerceIn(12.0, maxMargin)).toFloat()
}

private fun directVerticalMarginDp(viewportHeightDp: Double, requestedMarginDp: Double): Float {
    val maxMargin = max(8.0, viewportHeightDp * 0.30)
    return floor(requestedMarginDp.coerceIn(8.0, maxMargin)).toFloat()
}

private data class EffectiveSpreadGeometry(
    val columns: Int,
    val marginHDp: Float,
    val marginVDp: Float,
    val columnGapDp: Float,
    val effectiveStyle: BookStyle
)

private fun computeSpreadGeometry(
    viewportWidthDp: Double,
    viewportHeightDp: Double,
    style: BookStyle
): EffectiveSpreadGeometry {
    val columns = BookPaginationEngine.effectiveColumnCount(viewportWidthDp, style)
    val columnGapDp = BookPaginationEngine.DEFAULT_COLUMN_GAP_DP
    val marginVDp = directVerticalMarginDp(viewportHeightDp, style.marginVertical)
    val marginHDp = if (columns == 1) {
        directHorizontalMarginDp(viewportWidthDp, style.marginHorizontal)
    } else {
        val maxMarginH = max(12.0, floor((viewportWidthDp - columnGapDp - 320.0) / 2.0))
        floor(style.marginHorizontal.coerceIn(12.0, maxMarginH)).toFloat()
    }
    return EffectiveSpreadGeometry(
        columns = columns,
        marginHDp = marginHDp,
        marginVDp = marginVDp,
        columnGapDp = columnGapDp,
        effectiveStyle = style.copy(
            marginHorizontal = marginHDp.toDouble(),
            marginVertical = marginVDp.toDouble()
        )
    )
}

// MARK: - 1. Paginated Single-Column & 2-Column Spread View

@Composable
private fun PaginatedSpreadReaderView(
    chapter: BookChapter,
    renderModel: ChapterRenderModel,
    style: BookStyle,
    theme: ReadTheme,
    eInkMode: Boolean,
    viewportWidthPx: Float,
    viewportHeightPx: Float,
    density: Float,
    currentPageIndex: Int,
    inkColorArgb: Int,
    accentColorArgb: Int,
    paintFactory: (RenderedParagraph) -> TextPaint,
    notes: List<BookNote>,
    activeSelection: ReaderSelection?,
    ttsHighlightRange: IntRange?,
    searchHighlightRange: IntRange?,
    onPaginationUpdated: (ChapterPaginationResult) -> Unit,
    onSelectionChanged: (ReaderSelection?) -> Unit,
    onNoteClicked: (BookNote, Rect) -> Unit,
    onImageClicked: (LightboxImageItem) -> Unit,
    onFootnoteClicked: (FootnotePopupItem) -> Unit,
    onLinkClicked: (String) -> Unit,
    onTTSSentenceClicked: () -> Unit,
    onPageNavigate: (Int) -> Unit,
    onCanvasTapZone: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val viewportWidthDp = (viewportWidthPx / density).toDouble()
    val viewportHeightDp = (viewportHeightPx / density).toDouble()
    val geometry = remember(viewportWidthDp, viewportHeightDp, style) {
        computeSpreadGeometry(viewportWidthDp, viewportHeightDp, style)
    }

    var pagination by remember { mutableStateOf<ChapterPaginationResult?>(null) }
    val paginationKey = remember(
        chapter.index,
        renderModel.plainText.length,
        renderModel.paragraphs.size,
        viewportWidthPx.roundToInt(),
        viewportHeightPx.roundToInt(),
        style.fontSize,
        style.lineHeight,
        style.fontFamily,
        style.fontWeight,
        style.headingScale,
        style.indent,
        style.textAlignment,
        style.useBookStyles,
        style.marginHorizontal,
        style.marginVertical,
        style.columnMode,
        style.columnThreshold,
        style.paragraphSpacing,
        style.letterSpacing,
        style.chineseConversion
    ) {
        "${chapter.index}:${renderModel.plainText.length}:${renderModel.paragraphs.size}:${viewportWidthPx.roundToInt()}x${viewportHeightPx.roundToInt()}:${style.hashCode()}"
    }

    val updatedOnPagination by rememberUpdatedState(onPaginationUpdated)
    LaunchedEffect(paginationKey) {
        val result = withContext(Dispatchers.Default) {
            BookPaginationEngine.paginateWithLayout(
                model = renderModel,
                chapterIndex = chapter.index,
                viewportWidthPx = viewportWidthPx,
                viewportHeightPx = viewportHeightPx,
                density = density,
                style = geometry.effectiveStyle,
                textPaintFactory = paintFactory
            )
        }
        pagination = result
        updatedOnPagination(result)
    }

    val currentPagination = pagination
    if (currentPagination == null || currentPagination.pages.isEmpty()) {
        Box(modifier = modifier, contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                color = Color(accentColorArgb),
                strokeWidth = 2.dp
            )
        }
        return
    }

    val cols = currentPagination.columnsPerSpread
    val safeFirstIndex = currentPageIndex.coerceIn(0, currentPagination.pages.lastIndex)
    val animateTurn = !eInkMode && style.pageTurnStyle == PageTurnStyle.SLIDE

    val scope = rememberCoroutineScope()
    val dragOffsetX = remember { Animatable(0f) }
    val updatedOnNavigate by rememberUpdatedState(onPageNavigate)
    val updatedActiveSelection by rememberUpdatedState(activeSelection)

    var lastRenderedPage by remember { mutableStateOf(safeFirstIndex) }
    val turnDirection = if (safeFirstIndex >= lastRenderedPage) 1 else -1
    LaunchedEffect(safeFirstIndex) {
        lastRenderedPage = safeFirstIndex
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .clipToBounds()
            .pointerInput(currentPagination, animateTurn, viewportWidthPx) {
                var totalDrag = 0f
                detectHorizontalDragGestures(
                    onDragStart = {
                        totalDrag = 0f
                    },
                    onHorizontalDrag = { change, dragAmount ->
                        if (updatedActiveSelection != null) return@detectHorizontalDragGestures
                        totalDrag += dragAmount
                        if (animateTurn) {
                            scope.launch {
                                dragOffsetX.snapTo(
                                    (dragOffsetX.value + dragAmount).coerceIn(
                                        -viewportWidthPx * 0.35f,
                                        viewportWidthPx * 0.35f
                                    )
                                )
                            }
                        }
                        change.consume()
                    },
                    onDragEnd = {
                        if (updatedActiveSelection != null) {
                            scope.launch { dragOffsetX.snapTo(0f) }
                            return@detectHorizontalDragGestures
                        }
                        val threshold = min(90f * density, viewportWidthPx * 0.14f)
                        when {
                            totalDrag < -threshold -> {
                                scope.launch { dragOffsetX.snapTo(0f) }
                                updatedOnNavigate(+1)
                            }
                            totalDrag > threshold -> {
                                scope.launch { dragOffsetX.snapTo(0f) }
                                updatedOnNavigate(-1)
                            }
                            else -> {
                                if (animateTurn) {
                                    scope.launch { dragOffsetX.animateTo(0f, tween(160)) }
                                } else {
                                    scope.launch { dragOffsetX.snapTo(0f) }
                                }
                            }
                        }
                    },
                    onDragCancel = {
                        scope.launch {
                            if (animateTurn) dragOffsetX.animateTo(0f, tween(140))
                            else dragOffsetX.snapTo(0f)
                        }
                    }
                )
            }
    ) {
        // Subtle whisper-thin faded vertical center hairline in 2-column spread
        // (ZERO floating white box or spine smear!)
        if (cols == 2) {
            SpreadCenterHairline(
                inkColor = Color(inkColorArgb),
                isDark = theme.isDark,
                eInkMode = eInkMode,
                verticalMarginDp = geometry.marginVDp,
                modifier = Modifier.fillMaxSize()
            )
        }

        AnimatedContent(
            targetState = Pair(chapter.index, safeFirstIndex),
            transitionSpec = {
                if (animateTurn) {
                    val dir = if (targetState.first > initialState.first ||
                        (targetState.first == initialState.first && targetState.second >= initialState.second)
                    ) 1 else -1
                    (slideInHorizontally(tween(220)) { w -> (w * 0.14f * dir).roundToInt() } + fadeIn(tween(180)))
                        .togetherWith(slideOutHorizontally(tween(200)) { w -> (-w * 0.10f * dir).roundToInt() } + fadeOut(tween(150)))
                } else {
                    fadeIn(tween(0)) togetherWith fadeOut(tween(0))
                }
            },
            label = "readerPageSpread",
            modifier = Modifier
                .fillMaxSize()
                .offset { IntOffset(dragOffsetX.value.roundToInt(), 0) }
        ) { (_, pageIdx) ->
            val clampedIdx = pageIdx.coerceIn(0, currentPagination.pages.lastIndex)
            val leftSlice = currentPagination.pages[clampedIdx]
            val rightSlice = if (cols == 2 && clampedIdx + 1 < currentPagination.pages.size) {
                currentPagination.pages[clampedIdx + 1]
            } else {
                null
            }

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(
                        horizontal = geometry.marginHDp.dp,
                        vertical = geometry.marginVDp.dp
                    )
            ) {
                NativePageColumnCanvas(
                    chapter = chapter,
                    renderModel = renderModel,
                    slice = leftSlice,
                    columnWidthPx = currentPagination.columnWidthPx,
                    columnHeightPx = currentPagination.columnHeightPx,
                    columnOriginXInViewport = geometry.marginHDp * density,
                    columnOriginYInViewport = geometry.marginVDp * density,
                    viewportWidthPx = viewportWidthPx,
                    density = density,
                    eInkMode = eInkMode,
                    inkColorArgb = inkColorArgb,
                    accentColorArgb = accentColorArgb,
                    paintFactory = paintFactory,
                    notes = notes,
                    activeSelection = activeSelection,
                    ttsHighlightRange = ttsHighlightRange,
                    searchHighlightRange = searchHighlightRange,
                    onSelectionChanged = onSelectionChanged,
                    onNoteClicked = onNoteClicked,
                    onImageClicked = onImageClicked,
                    onFootnoteClicked = onFootnoteClicked,
                    onLinkClicked = onLinkClicked,
                    onTTSSentenceClicked = onTTSSentenceClicked,
                    onCanvasTapZone = onCanvasTapZone,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                )

                if (cols == 2) {
                    Spacer(modifier = Modifier.width(geometry.columnGapDp.dp))
                    if (rightSlice != null) {
                        NativePageColumnCanvas(
                            chapter = chapter,
                            renderModel = renderModel,
                            slice = rightSlice,
                            columnWidthPx = currentPagination.columnWidthPx,
                            columnHeightPx = currentPagination.columnHeightPx,
                            columnOriginXInViewport = geometry.marginHDp * density +
                                currentPagination.columnWidthPx + geometry.columnGapDp * density,
                            columnOriginYInViewport = geometry.marginVDp * density,
                            viewportWidthPx = viewportWidthPx,
                            density = density,
                            eInkMode = eInkMode,
                            inkColorArgb = inkColorArgb,
                            accentColorArgb = accentColorArgb,
                            paintFactory = paintFactory,
                            notes = notes,
                            activeSelection = activeSelection,
                            ttsHighlightRange = ttsHighlightRange,
                            searchHighlightRange = searchHighlightRange,
                            onSelectionChanged = onSelectionChanged,
                            onNoteClicked = onNoteClicked,
                            onImageClicked = onImageClicked,
                            onFootnoteClicked = onFootnoteClicked,
                            onLinkClicked = onLinkClicked,
                            onTTSSentenceClicked = onTTSSentenceClicked,
                            onCanvasTapZone = onCanvasTapZone,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .pointerInput(viewportWidthPx) {
                                    detectTapGestures { tapOffset ->
                                        val globalX = geometry.marginHDp * density +
                                            currentPagination.columnWidthPx +
                                            geometry.columnGapDp * density + tapOffset.x
                                        onCanvasTapZone((globalX / viewportWidthPx).coerceIn(0f, 1f))
                                    }
                                }
                        )
                    }
                }
            }
        }
    }
    // Keep turnDirection referenced cleanly
    @Suppress("UNUSED_EXPRESSION")
    turnDirection
}

/**
 * Subtle whisper-thin faded vertical hairline between two spread columns.
 * Zero floating white box, zero dark spine smear.
 */
@Composable
private fun SpreadCenterHairline(
    inkColor: Color,
    isDark: Boolean,
    eInkMode: Boolean,
    verticalMarginDp: Float,
    modifier: Modifier = Modifier
) {
    val lineColor = if (eInkMode) {
        Color(0xFF111111).copy(alpha = 0.30f)
    } else {
        inkColor.copy(alpha = if (isDark) 0.14f else 0.11f)
    }

    Canvas(modifier = modifier) {
        val insetY = (verticalMarginDp + 8f) * density
        val topY = insetY.coerceIn(0f, size.height * 0.45f)
        val bottomY = (size.height - insetY).coerceIn(topY + 1f, size.height)
        val strokeWidthPx = max(1f, (if (eInkMode) 1f else 0.75f) * density)
        val centerX = floor(size.width * 0.5f) + strokeWidthPx * 0.5f
        drawLine(
            brush = Brush.verticalGradient(
                0.0f to Color.Transparent,
                0.08f to lineColor,
                0.92f to lineColor,
                1.0f to Color.Transparent,
                startY = topY,
                endY = bottomY
            ),
            start = Offset(centerX, topY),
            end = Offset(centerX, bottomY),
            strokeWidth = strokeWidthPx
        )
    }
}

// MARK: - Single Page Column Native Canvas (Layouts + Draws + Hit-Tests + Handles)

@Composable
private fun NativePageColumnCanvas(
    chapter: BookChapter,
    renderModel: ChapterRenderModel,
    slice: PageSlice,
    columnWidthPx: Float,
    columnHeightPx: Float,
    columnOriginXInViewport: Float,
    columnOriginYInViewport: Float,
    viewportWidthPx: Float,
    density: Float,
    eInkMode: Boolean,
    inkColorArgb: Int,
    accentColorArgb: Int,
    paintFactory: (RenderedParagraph) -> TextPaint,
    notes: List<BookNote>,
    activeSelection: ReaderSelection?,
    ttsHighlightRange: IntRange?,
    searchHighlightRange: IntRange?,
    onSelectionChanged: (ReaderSelection?) -> Unit,
    onNoteClicked: (BookNote, Rect) -> Unit,
    onImageClicked: (LightboxImageItem) -> Unit,
    onFootnoteClicked: (FootnotePopupItem) -> Unit,
    onLinkClicked: (String) -> Unit,
    onTTSSentenceClicked: () -> Unit,
    onCanvasTapZone: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val placements = remember(
        renderModel,
        slice,
        columnWidthPx.roundToInt(),
        columnHeightPx.roundToInt(),
        density,
        paintFactory
    ) {
        NativeParagraphRenderer.layoutPageSlice(
            model = renderModel,
            slice = slice,
            columnWidthPx = columnWidthPx,
            columnHeightPx = columnHeightPx,
            density = density,
            paintFactory = paintFactory
        )
    }

    val updatedSelection by rememberUpdatedState(activeSelection)
    val updatedNotes by rememberUpdatedState(notes)
    val updatedTtsRange by rememberUpdatedState(ttsHighlightRange)

    var draggingHandle by remember { mutableStateOf<SelectionHandleDrag?>(null) }

    Box(
        modifier = modifier
            .pointerInput(placements, chapter.index, columnOriginXInViewport, viewportWidthPx) {
                detectTapGestures(
                    onTap = { tapPos ->
                        // If a selection is currently active, tapping dismisses it first
                        if (updatedSelection != null) {
                            onSelectionChanged(null)
                            return@detectTapGestures
                        }

                        // Hit-test interactive targets before falling through to page-turn/chrome tap zones
                        val hit = NativeParagraphRenderer.hitTestPoint(
                            placements = placements,
                            x = tapPos.x,
                            y = tapPos.y,
                            columnOriginX = columnOriginXInViewport,
                            columnOriginY = columnOriginYInViewport,
                            renderModel = renderModel,
                            notes = updatedNotes,
                            ttsHighlightRange = updatedTtsRange
                        )
                        when (hit) {
                            is CanvasHitResult.Image -> onImageClicked(hit.item)
                            is CanvasHitResult.Footnote -> onFootnoteClicked(hit.item)
                            is CanvasHitResult.Note -> onNoteClicked(hit.note, hit.bounds)
                            is CanvasHitResult.Link -> onLinkClicked(hit.href)
                            is CanvasHitResult.TTSSentence -> onTTSSentenceClicked()
                            null -> {
                                val globalX = columnOriginXInViewport + tapPos.x
                                onCanvasTapZone((globalX / viewportWidthPx).coerceIn(0f, 1f))
                            }
                        }
                    },
                    onLongPress = { pressPos ->
                        val selection = NativeParagraphRenderer.buildInitialSelectionAt(
                            placements = placements,
                            x = pressPos.x,
                            y = pressPos.y,
                            chapterIndex = chapter.index,
                            chapterTitle = chapter.title,
                            renderModel = renderModel,
                            columnOriginX = columnOriginXInViewport,
                            columnOriginY = columnOriginYInViewport
                        )
                        if (selection != null) {
                            onSelectionChanged(selection)
                        }
                    }
                )
            }
            .pointerInput(placements, activeSelection != null) {
                if (activeSelection == null) return@pointerInput
                detectDragGestures(
                    onDragStart = { startPos ->
                        val sel = updatedSelection ?: return@detectDragGestures
                        val handles = NativeParagraphRenderer.selectionHandlePositions(
                            placements = placements,
                            selectionRange = sel.charRange
                        ) ?: return@detectDragGestures
                        val touchSlop = 28f * density
                        val distStart = (startPos - handles.startHandle).getDistance()
                        val distEnd = (startPos - handles.endHandle).getDistance()
                        draggingHandle = when {
                            distStart <= touchSlop && distStart <= distEnd -> SelectionHandleDrag.START
                            distEnd <= touchSlop -> SelectionHandleDrag.END
                            else -> null
                        }
                    },
                    onDrag = { change, _ ->
                        val handle = draggingHandle ?: return@detectDragGestures
                        val sel = updatedSelection ?: return@detectDragGestures
                        val charOffset = NativeParagraphRenderer.chapterCharOffsetAt(
                            placements = placements,
                            x = change.position.x,
                            y = change.position.y
                        ) ?: return@detectDragGestures
                        val newStart: Int
                        val newEnd: Int
                        if (handle == SelectionHandleDrag.START) {
                            newStart = charOffset.coerceIn(0, max(0, sel.endOffsetInChapter - 1))
                            newEnd = sel.endOffsetInChapter
                        } else {
                            newStart = sel.startOffsetInChapter
                            newEnd = (charOffset + 1).coerceIn(
                                min(renderModel.plainText.length, sel.startOffsetInChapter + 1),
                                renderModel.plainText.length
                            )
                        }
                        if (newEnd > newStart && newEnd <= renderModel.plainText.length) {
                            val text = renderModel.plainText.substring(newStart, newEnd).trim()
                            if (text.isNotEmpty()) {
                                val bounds = NativeParagraphRenderer.selectionBoundsInViewport(
                                    placements = placements,
                                    range = newStart until newEnd,
                                    columnOriginX = columnOriginXInViewport,
                                    columnOriginY = columnOriginYInViewport
                                )
                                onSelectionChanged(
                                    sel.copy(
                                        startOffsetInChapter = newStart,
                                        endOffsetInChapter = newEnd,
                                        selectedText = text,
                                        anchorBoundsInViewport = bounds
                                    )
                                )
                            }
                        }
                        change.consume()
                    },
                    onDragEnd = { draggingHandle = null },
                    onDragCancel = { draggingHandle = null }
                )
            }
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawIntoCanvas { canvas ->
                val nativeCanvas = canvas.nativeCanvas
                NativeParagraphRenderer.drawPlacements(
                    canvas = nativeCanvas,
                    placements = placements,
                    columnWidthPx = columnWidthPx,
                    density = density,
                    isDarkTheme = renderModel.isDarkTheme,
                    eInkMode = eInkMode,
                    inkColorArgb = inkColorArgb,
                    accentColorArgb = accentColorArgb,
                    selectionRange = activeSelection?.takeIf { it.chapterIndex == chapter.index }?.charRange,
                    ttsHighlightRange = ttsHighlightRange,
                    searchHighlightRange = searchHighlightRange
                )
            }
        }
    }
}

private enum class SelectionHandleDrag { START, END }

// MARK: - 2. Continuous Scroll Reader Mode (`PageTurnStyle.SCROLL`)

@Composable
private fun ContinuousScrollReaderView(
    chapter: BookChapter,
    renderModel: ChapterRenderModel,
    style: BookStyle,
    theme: ReadTheme,
    eInkMode: Boolean,
    marginHDp: Float,
    marginVDp: Float,
    columnWidthPx: Float,
    viewportHeightPx: Float,
    inkColorArgb: Int,
    accentColorArgb: Int,
    paintFactory: (RenderedParagraph) -> TextPaint,
    notes: List<BookNote>,
    activeSelection: ReaderSelection?,
    ttsHighlightRange: IntRange?,
    searchHighlightRange: IntRange?,
    scrollToCharacterOffset: Int?,
    scrollToken: Int,
    onScrollProgress: (Int, Double) -> Unit,
    onSelectionChanged: (ReaderSelection?) -> Unit,
    onNoteClicked: (BookNote, Rect) -> Unit,
    onImageClicked: (LightboxImageItem) -> Unit,
    onFootnoteClicked: (FootnotePopupItem) -> Unit,
    onLinkClicked: (String) -> Unit,
    onTTSSentenceClicked: () -> Unit,
    onCanvasTapZone: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density
    val listState = rememberLazyListState()
    val updatedOnScrollProgress by rememberUpdatedState(onScrollProgress)
    val updatedSelection by rememberUpdatedState(activeSelection)

    // Scroll to target character offset when requested (TOC/bookmark/search jump)
    LaunchedEffect(chapter.index, scrollToken) {
        val targetOffset = scrollToCharacterOffset ?: return@LaunchedEffect
        val targetIdx = renderModel.paragraphs.indexOfFirst { para ->
            targetOffset in para.charStart..para.charEnd
        }.takeIf { it >= 0 } ?: 0
        listState.scrollToItem(targetIdx)
    }

    // Report live scroll progress
    val firstVisibleIdx by remember { derivedStateOf { listState.firstVisibleItemIndex } }
    val firstVisibleOffset by remember { derivedStateOf { listState.firstVisibleItemScrollOffset } }
    LaunchedEffect(chapter.index, firstVisibleIdx, firstVisibleOffset, renderModel.paragraphs.size) {
        if (renderModel.paragraphs.isEmpty()) return@LaunchedEffect
        val safeIdx = firstVisibleIdx.coerceIn(0, renderModel.paragraphs.lastIndex)
        val charOffset = renderModel.paragraphs[safeIdx].charStart
        val totalChars = max(1, renderModel.plainText.length)
        val progress = if (!listState.canScrollForward && safeIdx > 0) {
            1.0
        } else {
            (charOffset.toDouble() / totalChars.toDouble()).coerceIn(0.0, 1.0)
        }
        updatedOnScrollProgress(charOffset, progress)
    }

    val viewportWidthPx = columnWidthPx + marginHDp * 2f * density

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(
            start = marginHDp.dp,
            end = marginHDp.dp,
            top = marginVDp.dp,
            bottom = (marginVDp + 48f).dp
        ),
        modifier = modifier
            .fillMaxSize()
            .pointerInput(viewportWidthPx) {
                detectTapGestures { pos ->
                    if (updatedSelection != null) {
                        onSelectionChanged(null)
                    } else {
                        onCanvasTapZone((pos.x / max(1f, viewportWidthPx)).coerceIn(0f, 1f))
                    }
                }
            }
    ) {
        itemsIndexed(
            items = renderModel.paragraphs,
            key = { index, para -> "${chapter.index}:$index:${para.charStart}" }
        ) { pIdx, para ->
            val placement = remember(para, columnWidthPx.roundToInt(), density, paintFactory) {
                NativeParagraphRenderer.layoutSingleParagraph(
                    paragraph = para,
                    paragraphIndex = pIdx,
                    isFirstInColumn = pIdx == 0,
                    isCJK = renderModel.isCJK,
                    columnWidthPx = columnWidthPx,
                    columnHeightPx = viewportHeightPx,
                    density = density,
                    paintFactory = paintFactory
                )
            }
            val placementsList = remember(placement) { listOf(placement) }
            val totalHeightPx = placement.topY + placement.contentHeight + placement.spacingAfterPx

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height((totalHeightPx / density).coerceAtLeast(1f).dp)
                    .pointerInput(placement, notes, ttsHighlightRange, viewportWidthPx) {
                        detectTapGestures(
                            onTap = { tapPos ->
                                if (updatedSelection != null) {
                                    onSelectionChanged(null)
                                    return@detectTapGestures
                                }
                                val hit = NativeParagraphRenderer.hitTestPoint(
                                    placements = placementsList,
                                    x = tapPos.x,
                                    y = tapPos.y,
                                    columnOriginX = marginHDp * density,
                                    columnOriginY = 0f,
                                    renderModel = renderModel,
                                    notes = notes,
                                    ttsHighlightRange = ttsHighlightRange
                                )
                                when (hit) {
                                    is CanvasHitResult.Image -> onImageClicked(hit.item)
                                    is CanvasHitResult.Footnote -> onFootnoteClicked(hit.item)
                                    is CanvasHitResult.Note -> onNoteClicked(hit.note, hit.bounds)
                                    is CanvasHitResult.Link -> onLinkClicked(hit.href)
                                    is CanvasHitResult.TTSSentence -> onTTSSentenceClicked()
                                    null -> {
                                        val globalX = marginHDp * density + tapPos.x
                                        onCanvasTapZone((globalX / max(1f, viewportWidthPx)).coerceIn(0f, 1f))
                                    }
                                }
                            },
                            onLongPress = { pressPos ->
                                val sel = NativeParagraphRenderer.buildInitialSelectionAt(
                                    placements = placementsList,
                                    x = pressPos.x,
                                    y = pressPos.y,
                                    chapterIndex = chapter.index,
                                    chapterTitle = chapter.title,
                                    renderModel = renderModel,
                                    columnOriginX = marginHDp * density,
                                    columnOriginY = 180f * density
                                )
                                if (sel != null) {
                                    onSelectionChanged(sel)
                                }
                            }
                        )
                    }
            ) {
                drawIntoCanvas { canvas ->
                    NativeParagraphRenderer.drawPlacements(
                        canvas = canvas.nativeCanvas,
                        placements = placementsList,
                        columnWidthPx = columnWidthPx,
                        density = density,
                        isDarkTheme = renderModel.isDarkTheme,
                        eInkMode = eInkMode,
                        inkColorArgb = inkColorArgb,
                        accentColorArgb = accentColorArgb,
                        selectionRange = activeSelection?.takeIf { it.chapterIndex == chapter.index }?.charRange,
                        ttsHighlightRange = ttsHighlightRange,
                        searchHighlightRange = searchHighlightRange
                    )
                }
            }
        }
    }
}

// MARK: - 3. Vertical CJK Right-to-Left Canvas (`WritingMode.VERTICAL_RL`)

internal data class VerticalGlyphCell(
    val displayChar: String,
    val charOffsetInChapter: Int,
    val isHeading: Boolean
)

internal object VerticalCJKHelper {
    val punctuationMap: Map<Char, Char> = mapOf(
        '「' to '﹁', '」' to '﹂',
        '『' to '﹃', '』' to '﹄',
        '\u201C' to '﹁', '\u201D' to '﹂',
        '\u2018' to '﹃', '\u2019' to '﹄',
        '（' to '︵', '）' to '︶',
        '(' to '︵', ')' to '︶',
        '《' to '︽', '》' to '︾',
        '〈' to '︿', '〉' to '﹀',
        '【' to '︻', '】' to '︼',
        '—' to '︱', '─' to '︱',
        '…' to '⋮', '⋯' to '⋮',
        '，' to '︐', '、' to '︑',
        '。' to '︒', '：' to '︓',
        '；' to '︔', '！' to '︕',
        '？' to '︖'
    )

    val noLineStart: Set<Char> = setOf(
        '，', '、', '。', '：', '；', '！', '？',
        '）', ')', '」', '』', '》', '〉', '】',
        '\u201D', '\u2019', '…', '⋯'
    )

    fun buildColumns(
        model: ChapterRenderModel,
        charsPerColumn: Int
    ): List<List<VerticalGlyphCell>> {
        val maxPerCol = charsPerColumn.coerceAtLeast(6)
        val columns = mutableListOf<List<VerticalGlyphCell>>()
        for (para in model.paragraphs) {
            if (para.kind == ParagraphKind.IMAGE) continue
            val text = para.text
            if (text.isBlank()) continue
            val isHeading = para.kind == ParagraphKind.HEADING
            var current = mutableListOf<VerticalGlyphCell>()
            for (i in text.indices) {
                val raw = text[i]
                if (raw == '\n' || raw == '\r') {
                    if (current.isNotEmpty()) {
                        columns.add(current)
                        current = mutableListOf()
                    }
                    continue
                }
                if (current.size >= maxPerCol && !noLineStart.contains(raw)) {
                    columns.add(current)
                    current = mutableListOf()
                }
                val mapped = punctuationMap[raw] ?: raw
                current.add(
                    VerticalGlyphCell(
                        displayChar = mapped.toString(),
                        charOffsetInChapter = para.charStart + i,
                        isHeading = isHeading
                    )
                )
            }
            if (current.isNotEmpty()) {
                columns.add(current)
            }
        }
        return columns
    }
}

@Composable
private fun VerticalCJKReaderCanvas(
    chapter: BookChapter,
    renderModel: ChapterRenderModel,
    style: BookStyle,
    inkColorArgb: Int,
    accentColorArgb: Int,
    eInkMode: Boolean,
    storagePaths: AppStoragePaths?,
    embeddedFonts: List<File>,
    scrollToCharacterOffset: Int?,
    scrollToken: Int,
    activeSelection: ReaderSelection?,
    ttsHighlightRange: IntRange?,
    searchHighlightRange: IntRange?,
    onScrollProgress: (Int, Double) -> Unit,
    onSelectionChanged: (ReaderSelection?) -> Unit,
    onCanvasTapZone: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current.density
    val scrollState = rememberScrollState()
    val updatedOnScrollProgress by rememberUpdatedState(onScrollProgress)
    val updatedSelection by rememberUpdatedState(activeSelection)

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val viewportW = constraints.maxWidth.toFloat().coerceAtLeast(1f)
        val viewportH = constraints.maxHeight.toFloat().coerceAtLeast(1f)
        val marginHPx = directHorizontalMarginDp((viewportW / density).toDouble(), style.marginHorizontal) * density
        val marginVPx = directVerticalMarginDp((viewportH / density).toDouble(), style.marginVertical) * density
        val fontSizePx = (style.fontSize.coerceIn(12.0, 42.0) * density).toFloat()
        val cellPitchY = fontSizePx * 1.18f
        val colPitchX = (fontSizePx * style.lineHeight.coerceIn(1.2, 2.5)).toFloat()
        val usableH = max(cellPitchY * 4f, viewportH - marginVPx * 2f)
        val charsPerCol = max(6, floor(usableH / cellPitchY).toInt())

        val columns = remember(renderModel, charsPerCol) {
            VerticalCJKHelper.buildColumns(renderModel, charsPerCol)
        }
        val totalCanvasWidthPx = max(viewportW, columns.size * colPitchX + marginHPx * 2f)

        val typeface = remember(style.fontFamily, style.fontWeight, storagePaths, embeddedFonts) {
            ReaderFontResolver.resolveTypeface(
                fontFamily = style.fontFamily,
                fontWeight = style.fontWeight,
                isItalic = false,
                isMonospace = false,
                storagePaths = storagePaths,
                embeddedFonts = embeddedFonts
            )
        }
        val boldTypeface = remember(style.fontFamily, storagePaths, embeddedFonts) {
            ReaderFontResolver.resolveTypeface(
                fontFamily = style.fontFamily,
                fontWeight = 700,
                isItalic = false,
                isMonospace = false,
                storagePaths = storagePaths,
                embeddedFonts = embeddedFonts
            )
        }

        // Start scrolled to rightmost edge for traditional RTL vertical reading (or target offset)
        LaunchedEffect(chapter.index, scrollToken, totalCanvasWidthPx) {
            val targetOffset = scrollToCharacterOffset ?: 0
            val maxScroll = max(0, (totalCanvasWidthPx - viewportW).roundToInt())
            if (targetOffset <= 0 || columns.isEmpty()) {
                scrollState.scrollTo(maxScroll)
            } else {
                val colIdx = columns.indexOfFirst { col ->
                    col.any { it.charOffsetInChapter >= targetOffset }
                }.coerceAtLeast(0)
                val targetX = (totalCanvasWidthPx - marginHPx - (colIdx + 1) * colPitchX - viewportW * 0.5f)
                    .roundToInt()
                    .coerceIn(0, maxScroll)
                scrollState.scrollTo(targetX)
            }
        }

        LaunchedEffect(scrollState.value, totalCanvasWidthPx, columns.size) {
            if (columns.isEmpty()) return@LaunchedEffect
            val maxScroll = max(1f, totalCanvasWidthPx - viewportW)
            // RTL progress: 0.0 at right edge (maxScroll), 1.0 at left edge (0)
            val progress = (1.0 - scrollState.value.toDouble() / maxScroll.toDouble()).coerceIn(0.0, 1.0)
            val colIdx = ((columns.lastIndex) * progress).roundToInt().coerceIn(0, columns.lastIndex)
            val offset = columns[colIdx].firstOrNull()?.charOffsetInChapter ?: 0
            updatedOnScrollProgress(offset, progress)
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .horizontalScroll(scrollState)
        ) {
            Canvas(
                modifier = Modifier
                    .width((totalCanvasWidthPx / density).dp)
                    .fillMaxHeight()
                    .pointerInput(columns, viewportW, scrollState.value) {
                        detectTapGestures(
                            onTap = { pos ->
                                if (updatedSelection != null) {
                                    onSelectionChanged(null)
                                    return@detectTapGestures
                                }
                                val screenX = pos.x - scrollState.value
                                onCanvasTapZone((screenX / viewportW).coerceIn(0f, 1f))
                            },
                            onLongPress = { pos ->
                                val colFromRight = floor((totalCanvasWidthPx - marginHPx - pos.x) / colPitchX).toInt()
                                val col = columns.getOrNull(colFromRight) ?: return@detectTapGestures
                                val row = floor((pos.y - marginVPx) / cellPitchY).toInt().coerceIn(0, col.lastIndex)
                                val anchor = col[row].charOffsetInChapter
                                val start = (anchor - 8).coerceAtLeast(0)
                                val end = (anchor + 16).coerceAtMost(renderModel.plainText.length)
                                if (end > start) {
                                    val selectedText = renderModel.plainText.substring(start, end).trim()
                                    if (selectedText.isNotEmpty()) {
                                        val screenX = (pos.x - scrollState.value).coerceIn(16f, viewportW - 16f)
                                        onSelectionChanged(
                                            ReaderSelection(
                                                chapterIndex = chapter.index,
                                                chapterTitle = chapter.title,
                                                startOffsetInChapter = start,
                                                endOffsetInChapter = end,
                                                selectedText = selectedText,
                                                anchorBoundsInViewport = Rect(
                                                    left = screenX - 24f,
                                                    top = pos.y - 24f,
                                                    right = screenX + 24f,
                                                    bottom = pos.y + 24f
                                                )
                                            )
                                        )
                                    }
                                }
                            }
                        )
                    }
            ) {
                drawIntoCanvas { composeCanvas ->
                    val nc = composeCanvas.nativeCanvas
                    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = inkColorArgb
                        textSize = fontSizePx
                        textAlign = Paint.Align.CENTER
                    }
                    val hlPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.style = Paint.Style.FILL }
                    val selRange = activeSelection?.takeIf { it.chapterIndex == chapter.index }?.charRange

                    // Draw only columns visible inside current horizontal scroll window for 60fps
                    val visLeft = scrollState.value.toFloat() - colPitchX * 2f
                    val visRight = scrollState.value.toFloat() + viewportW + colPitchX * 2f

                    for ((colIdx, col) in columns.withIndex()) {
                        val centerX = totalCanvasWidthPx - marginHPx - colIdx * colPitchX - colPitchX * 0.5f
                        if (centerX < visLeft || centerX > visRight) continue
                        for ((rowIdx, cell) in col.withIndex()) {
                            val topY = marginVPx + rowIdx * cellPitchY
                            val baselineY = topY + fontSizePx * 0.88f

                            // Highlight pills (selection / TTS / search)
                            val hlColor = when {
                                selRange != null && cell.charOffsetInChapter in selRange ->
                                    withAlphaArgb(accentColorArgb, 0.28f)
                                ttsHighlightRange != null && cell.charOffsetInChapter in ttsHighlightRange ->
                                    withAlphaArgb(accentColorArgb, 0.20f)
                                searchHighlightRange != null && cell.charOffsetInChapter in searchHighlightRange ->
                                    0x55FFB300
                                else -> null
                            }
                            if (hlColor != null && !eInkMode) {
                                hlPaint.color = hlColor
                                nc.drawRoundRect(
                                    centerX - fontSizePx * 0.58f,
                                    topY,
                                    centerX + fontSizePx * 0.58f,
                                    topY + cellPitchY,
                                    4f * density,
                                    4f * density,
                                    hlPaint
                                )
                            }

                            textPaint.typeface = if (cell.isHeading) boldTypeface else typeface
                            textPaint.textSize = if (cell.isHeading) fontSizePx * 1.12f else fontSizePx
                            nc.drawText(cell.displayChar, centerX, baselineY, textPaint)
                        }
                    }
                }
            }
        }
    }
}

// MARK: - Core Native Paragraph Layout, Drawing & Hit-Testing Engine

internal sealed class CanvasHitResult {
    data class Image(val item: LightboxImageItem) : CanvasHitResult()
    data class Footnote(val item: FootnotePopupItem) : CanvasHitResult()
    data class Note(val note: BookNote, val bounds: Rect) : CanvasHitResult()
    data class Link(val href: String) : CanvasHitResult()
    data object TTSSentence : CanvasHitResult()
}

internal data class SelectionHandlePositions(
    val startHandle: Offset,
    val endHandle: Offset
)

internal data class RenderedBlockPlacement(
    val paragraph: RenderedParagraph,
    val paragraphIndex: Int,
    val sliceStartInPara: Int,
    val sliceEndInPara: Int,
    val layout: StaticLayout?,
    val visibleLineCount: Int,
    val topY: Float,
    val contentHeight: Float,
    val spacingBeforePx: Float,
    val spacingAfterPx: Float,
    val imageBitmap: Bitmap? = null,
    val imageRect: RectF? = null,
    val isContinuationFromPrevPage: Boolean = false,
    val continuesOnNextPage: Boolean = false
)

internal object NativeParagraphRenderer {

    fun createBaseTextPaint(
        paragraph: RenderedParagraph,
        style: BookStyle,
        density: Float,
        storagePaths: AppStoragePaths?,
        embeddedFonts: List<File>
    ): TextPaint {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG)
        paint.textSize = (paragraph.fontSizeSp * density).toFloat().coerceAtLeast(8f)
        paint.typeface = ReaderFontResolver.resolveTypeface(
            fontFamily = style.fontFamily,
            fontWeight = paragraph.fontWeight,
            isItalic = paragraph.isItalic,
            isMonospace = paragraph.isMonospace,
            storagePaths = storagePaths,
            embeddedFonts = embeddedFonts
        )
        paint.color = CodeSyntaxHighlighter.parseColorArgb(paragraph.textColorHex) ?: 0xFF2B2926.toInt()
        if (paragraph.letterSpacingEm != 0.0) {
            paint.letterSpacing = paragraph.letterSpacingEm.toFloat()
        }
        return paint
    }

    /**
     * Lays out every paragraph fragment inside [slice], enforcing:
     * 1. Mid-paragraph continuation fix: if `slice.startCharOffset > 0` on the opening paragraph,
     *    strips `firstLineIndentPx` (replaces with `headIndentPx`) and `paragraphSpacingBeforePx = 0`.
     * 2. Mid-paragraph split justification fix: if a paragraph ends mid-paragraph at the bottom of
     *    a page, keeps trailing paragraph text during `StaticLayout` construction so the final visible
     *    line stays properly justified, then clips drawing to lines ending at `sliceEndInPara`.
     */
    fun layoutPageSlice(
        model: ChapterRenderModel,
        slice: PageSlice,
        columnWidthPx: Float,
        columnHeightPx: Float,
        density: Float,
        paintFactory: (RenderedParagraph) -> TextPaint
    ): List<RenderedBlockPlacement> {
        if (model.paragraphs.isEmpty()) return emptyList()
        val startP = slice.startParagraphIndex.coerceIn(0, model.paragraphs.lastIndex)
        val endP = slice.endParagraphIndex.coerceIn(startP, model.paragraphs.lastIndex)

        val result = ArrayList<RenderedBlockPlacement>(endP - startP + 1)
        var cursorY = 0f

        for (pIdx in startP..endP) {
            val para = model.paragraphs[pIdx]
            val paraLen = para.text.length
            val rawStart = if (pIdx == startP) slice.startCharOffset.coerceIn(0, paraLen) else 0
            val rawEnd = if (pIdx == endP) slice.endCharOffset.coerceIn(rawStart, paraLen) else paraLen

            // Strip orphan leading newline on continuation fragment
            var localStart = rawStart
            while (localStart < rawEnd && (para.text[localStart] == '\n' || para.text[localStart] == '\r')) {
                localStart++
            }
            val isFirstInCol = (pIdx == startP)
            val isContinuation = (localStart > 0)
            val continuesNext = (rawEnd < paraLen)

            val placement = layoutParagraphFragment(
                paragraph = para,
                paragraphIndex = pIdx,
                sliceStartInPara = localStart,
                sliceEndInPara = rawEnd,
                topYStart = cursorY,
                isFirstInColumn = isFirstInCol,
                isContinuationFromPrev = isContinuation,
                continuesOnNextPage = continuesNext,
                isCJK = model.isCJK,
                columnWidthPx = columnWidthPx,
                columnHeightPx = columnHeightPx,
                density = density,
                paintFactory = paintFactory
            )
            result.add(placement)
            cursorY = placement.topY + placement.contentHeight + placement.spacingAfterPx
        }
        return result
    }

    fun layoutSingleParagraph(
        paragraph: RenderedParagraph,
        paragraphIndex: Int,
        isFirstInColumn: Boolean,
        isCJK: Boolean,
        columnWidthPx: Float,
        columnHeightPx: Float,
        density: Float,
        paintFactory: (RenderedParagraph) -> TextPaint
    ): RenderedBlockPlacement {
        return layoutParagraphFragment(
            paragraph = paragraph,
            paragraphIndex = paragraphIndex,
            sliceStartInPara = 0,
            sliceEndInPara = paragraph.text.length,
            topYStart = 0f,
            isFirstInColumn = isFirstInColumn,
            isContinuationFromPrev = false,
            continuesOnNextPage = false,
            isCJK = isCJK,
            columnWidthPx = columnWidthPx,
            columnHeightPx = columnHeightPx,
            density = density,
            paintFactory = paintFactory
        )
    }

    private fun layoutParagraphFragment(
        paragraph: RenderedParagraph,
        paragraphIndex: Int,
        sliceStartInPara: Int,
        sliceEndInPara: Int,
        topYStart: Float,
        isFirstInColumn: Boolean,
        isContinuationFromPrev: Boolean,
        continuesOnNextPage: Boolean,
        isCJK: Boolean,
        columnWidthPx: Float,
        columnHeightPx: Float,
        density: Float,
        paintFactory: (RenderedParagraph) -> TextPaint
    ): RenderedBlockPlacement {
        val metricScale = if (paragraph.layoutDensity > 0f) density / paragraph.layoutDensity else density
        val rawSpacingBefore = (paragraph.paragraphSpacingBeforePx * metricScale).toFloat().coerceAtLeast(0f)
        val rawSpacingAfter = (paragraph.paragraphSpacingPx * metricScale).toFloat().coerceAtLeast(0f)
        val tailIndentPx = (paragraph.tailIndentPx * metricScale).toFloat().coerceAtLeast(0f)

        // CRITICAL FIX: strip top spacing on opening paragraph of column & on continuation fragments
        val effectiveBefore = if (isFirstInColumn || isContinuationFromPrev) {
            // Keep minimal box top padding when a CSS box/code/quote card opens a column
            when {
                isContinuationFromPrev -> 0f
                paragraph.semanticDecoration?.kind == SemanticDecorationKind.CODE -> 34f * density
                paragraph.boxDecoration != null -> (paragraph.boxDecoration!!.paddingTopDp * density).toFloat().coerceAtLeast(4f * density)
                paragraph.semanticDecoration?.kind == SemanticDecorationKind.QUOTE -> 10f * density
                else -> 0f
            }
        } else {
            rawSpacingBefore
        }
        val effectiveAfter = if (continuesOnNextPage) 0f else rawSpacingAfter
        val topY = topYStart + effectiveBefore

        // Image block
        if (paragraph.kind == ParagraphKind.IMAGE && paragraph.imageData != null && paragraph.imageData!!.isNotEmpty()) {
            val key = "img:${paragraph.blockIndex}:${paragraph.charStart}:${columnWidthPx.roundToInt()}"
            val bmp = InlineImageBitmapCache.getOrDecode(key, paragraph.imageData!!, columnWidthPx.roundToInt())
            val maxW = max(60f, columnWidthPx)
            val maxH = max(80f, min(columnHeightPx * 0.85f, maxW * 1.35f))
            val drawW: Float
            val drawH: Float
            if (bmp != null && bmp.width > 0 && bmp.height > 0) {
                val scale = min(1f, min(maxW / bmp.width.toFloat(), maxH / bmp.height.toFloat()))
                drawW = max(24f, bmp.width * scale)
                drawH = max(24f, bmp.height * scale)
            } else {
                drawW = maxW * 0.8f
                drawH = min(maxW * 0.55f, columnHeightPx * 0.45f).coerceAtLeast(48f)
            }
            val left = (columnWidthPx - drawW) * 0.5f
            return RenderedBlockPlacement(
                paragraph = paragraph,
                paragraphIndex = paragraphIndex,
                sliceStartInPara = sliceStartInPara,
                sliceEndInPara = sliceEndInPara,
                layout = null,
                visibleLineCount = 1,
                topY = topY,
                contentHeight = drawH,
                spacingBeforePx = effectiveBefore,
                spacingAfterPx = effectiveAfter,
                imageBitmap = bmp,
                imageRect = RectF(left, topY, left + drawW, topY + drawH),
                isContinuationFromPrevPage = isContinuationFromPrev,
                continuesOnNextPage = continuesOnNextPage
            )
        }

        // Table row: custom multi-column layout is drawn directly, still construct lightweight StaticLayout for height
        val fullText = paragraph.text
        val layoutEndInPara = if (continuesOnNextPage) {
            min(fullText.length, sliceEndInPara + 240)
        } else {
            sliceEndInPara
        }

        if (fullText.isEmpty() || sliceStartInPara >= layoutEndInPara) {
            val fallbackH = (paragraph.fontSizeSp * density * paragraph.lineHeightMultiple).toFloat().coerceAtLeast(12f)
            return RenderedBlockPlacement(
                paragraph = paragraph,
                paragraphIndex = paragraphIndex,
                sliceStartInPara = sliceStartInPara,
                sliceEndInPara = sliceEndInPara,
                layout = null,
                visibleLineCount = 0,
                topY = topY,
                contentHeight = fallbackH,
                spacingBeforePx = effectiveBefore,
                spacingAfterPx = effectiveAfter,
                isContinuationFromPrevPage = isContinuationFromPrev,
                continuesOnNextPage = continuesOnNextPage
            )
        }

        val ssb = buildRenderSpannable(
            paragraph = paragraph,
            startInPara = sliceStartInPara,
            endInPara = layoutEndInPara,
            stripFirstLineIndent = isContinuationFromPrev,
            density = density,
            metricScale = metricScale
        )

        val paint = paintFactory(paragraph)
        val availWidth = max(1, (columnWidthPx - tailIndentPx).roundToInt())
        val layoutAlign = when (paragraph.alignment) {
            BlockTextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            BlockTextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            BlockTextAlignment.LEFT, BlockTextAlignment.JUSTIFY -> Layout.Alignment.ALIGN_NORMAL
        }

        val builder = StaticLayout.Builder
            .obtain(ssb, 0, ssb.length, paint, availWidth)
            .setAlignment(layoutAlign)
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
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val lbConfig = LineBreakConfig.Builder()
                .setLineBreakStyle(LineBreakConfig.LINE_BREAK_STYLE_NORMAL)
                .setLineBreakWordStyle(
                    if (isCJK) LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE
                    else LineBreakConfig.LINE_BREAK_WORD_STYLE_NONE
                )
                .build()
            builder.setLineBreakConfig(lbConfig)
        }

        val staticLayout = builder.build()
        val visibleTargetLen = (sliceEndInPara - sliceStartInPara).coerceAtLeast(0)
        val visibleLines = if (!continuesOnNextPage) {
            staticLayout.lineCount
        } else {
            var count = 0
            for (l in 0 until staticLayout.lineCount) {
                if (staticLayout.getLineStart(l) < visibleTargetLen) {
                    count = l + 1
                } else {
                    break
                }
            }
            count.coerceAtLeast(1).coerceAtMost(staticLayout.lineCount)
        }

        val contentHeight = if (visibleLines > 0) {
            staticLayout.getLineBottom(visibleLines - 1).toFloat().coerceAtLeast(1f)
        } else {
            staticLayout.height.toFloat().coerceAtLeast(1f)
        }

        return RenderedBlockPlacement(
            paragraph = paragraph,
            paragraphIndex = paragraphIndex,
            sliceStartInPara = sliceStartInPara,
            sliceEndInPara = sliceEndInPara,
            layout = staticLayout,
            visibleLineCount = visibleLines,
            topY = topY,
            contentHeight = contentHeight,
            spacingBeforePx = effectiveBefore,
            spacingAfterPx = effectiveAfter,
            isContinuationFromPrevPage = isContinuationFromPrev,
            continuesOnNextPage = continuesOnNextPage
        )
    }

    /**
     * Builds a clean [SpannableStringBuilder] for a slice `[startInPara, endInPara)` of [paragraph].
     * Note highlights/underlines/waves are intentionally omitted here and drawn natively with
     * glyph-hugging rounded rects and cubic Bezier waves in [drawPlacements].
     */
    private fun buildRenderSpannable(
        paragraph: RenderedParagraph,
        startInPara: Int,
        endInPara: Int,
        stripFirstLineIndent: Boolean,
        density: Float,
        metricScale: Float
    ): SpannableStringBuilder {
        val sliceText = paragraph.text.substring(startInPara, endInPara)
        val ssb = SpannableStringBuilder(sliceText)
        val len = ssb.length
        if (len == 0) return ssb

        val layoutAlign = when (paragraph.alignment) {
            BlockTextAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
            BlockTextAlignment.RIGHT -> Layout.Alignment.ALIGN_OPPOSITE
            BlockTextAlignment.LEFT, BlockTextAlignment.JUSTIFY -> Layout.Alignment.ALIGN_NORMAL
        }
        ssb.setSpan(AlignmentSpan.Standard(layoutAlign), 0, len, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)

        val restPx = (paragraph.headIndentPx * metricScale).roundToInt().coerceAtLeast(0)
        // CRITICAL FIX: when continuing mid-paragraph, NEVER apply firstLineIndentPx!
        val firstPx = if (stripFirstLineIndent) {
            restPx
        } else {
            (paragraph.firstLineIndentPx * metricScale).roundToInt().coerceAtLeast(0)
        }
        if (firstPx > 0 || restPx > 0) {
            ssb.setSpan(LeadingMarginSpan.Standard(firstPx, restPx), 0, len, Spanned.SPAN_INCLUSIVE_EXCLUSIVE)
        }

        for (run in paragraph.runs) {
            val rStart = (run.startInParagraph - startInPara).coerceIn(0, len)
            val rEnd = (run.endInParagraph - startInPara).coerceIn(rStart, len)
            if (rEnd <= rStart) continue

            CodeSyntaxHighlighter.parseColorArgb(run.colorHex)?.let { fg ->
                ssb.setSpan(ForegroundColorSpan(fg), rStart, rEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            run.backgroundColorHex?.let { bgHex ->
                CodeSyntaxHighlighter.parseColorArgb(bgHex)?.let { bg ->
                    ssb.setSpan(BackgroundColorSpan(bg), rStart, rEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                }
            }
            val sizePx = (run.fontSizeSp * density).roundToInt().coerceAtLeast(1)
            ssb.setSpan(AbsoluteSizeSpan(sizePx, false), rStart, rEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)

            val bold = run.isBold || run.fontWeight >= 600
            val styleBits = when {
                bold && run.isItalic -> Typeface.BOLD_ITALIC
                bold -> Typeface.BOLD
                run.isItalic -> Typeface.ITALIC
                else -> Typeface.NORMAL
            }
            if (styleBits != Typeface.NORMAL) {
                ssb.setSpan(StyleSpan(styleBits), rStart, rEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.isCode || run.isMonospace) {
                ssb.setSpan(TypefaceSpan("monospace"), rStart, rEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.isUnderline) {
                ssb.setSpan(UnderlineSpan(), rStart, rEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.isStrikethrough) {
                ssb.setSpan(StrikethroughSpan(), rStart, rEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            if (run.baselineShiftRatio > 0.05) {
                ssb.setSpan(SuperscriptSpan(), rStart, rEnd, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        return ssb
    }

    // MARK: - Native Canvas Drawing Pass

    fun drawPlacements(
        canvas: AndroidCanvas,
        placements: List<RenderedBlockPlacement>,
        columnWidthPx: Float,
        density: Float,
        isDarkTheme: Boolean,
        eInkMode: Boolean,
        inkColorArgb: Int,
        accentColorArgb: Int,
        selectionRange: IntRange?,
        ttsHighlightRange: IntRange?,
        searchHighlightRange: IntRange?
    ) {
        val hairlineArgb = if (eInkMode) 0xFF222222.toInt() else withAlphaArgb(inkColorArgb, if (isDarkTheme) 0.20f else 0.16f)

        // Pass 1: Block backgrounds, EPUB CSS boxes, semantic cards, images, highlights, text & underlines
        for (p in placements) {
            val para = p.paragraph

            // 1A. EPUB CSS Box Decoration (with crisp `double` border support!)
            para.boxDecoration?.let { box ->
                drawCssBoxDecoration(
                    canvas = canvas,
                    placement = p,
                    box = box,
                    columnWidthPx = columnWidthPx,
                    density = density,
                    eInkMode = eInkMode,
                    hairlineArgb = hairlineArgb
                )
            }

            // 1B. Semantic Card Decoration (Blockquote, Code with language pill, Table, Translation bar)
            para.semanticDecoration?.let { dec ->
                drawSemanticDecoration(
                    canvas = canvas,
                    placement = p,
                    kind = dec.kind,
                    fillHex = dec.fillColorHex,
                    accentHex = dec.accentColorHex,
                    borderHex = dec.borderColorHex,
                    label = dec.label,
                    columnWidthPx = columnWidthPx,
                    density = density,
                    eInkMode = eInkMode,
                    hairlineArgb = hairlineArgb
                )
            }

            // 1C. Inline rounded Image
            if (para.kind == ParagraphKind.IMAGE && p.imageRect != null) {
                drawInlineImage(
                    canvas = canvas,
                    bitmap = p.imageBitmap,
                    rect = p.imageRect,
                    density = density,
                    eInkMode = eInkMode,
                    hairlineArgb = hairlineArgb
                )
                continue
            }

            // 1D. Table row cells rendered in crisp aligned columns
            val tableCells = para.tableCells
            if ((para.kind == ParagraphKind.TABLE_HEADER || para.kind == ParagraphKind.TABLE_ROW) &&
                !tableCells.isNullOrEmpty()
            ) {
                drawTableRow(
                    canvas = canvas,
                    placement = p,
                    cells = tableCells,
                    columnWidthPx = columnWidthPx,
                    density = density,
                    isHeader = para.kind == ParagraphKind.TABLE_HEADER,
                    inkColorArgb = inkColorArgb
                )
                continue
            }

            val layout = p.layout ?: continue
            if (p.visibleLineCount <= 0) continue

            val sliceChapStart = para.charStart + p.sliceStartInPara
            val sliceChapEnd = para.charStart + p.sliceEndInPara

            // 1E. Background highlight spans (note HIGHLIGHT + TTS + search + active selection)
            for (noteSpan in para.noteSpans) {
                if (noteSpan.type == NoteType.HIGHLIGHT) {
                    val localStart = (noteSpan.startInParagraph - p.sliceStartInPara).coerceIn(0, p.sliceEndInPara - p.sliceStartInPara)
                    val localEnd = (noteSpan.endInParagraph - p.sliceStartInPara).coerceIn(localStart, p.sliceEndInPara - p.sliceStartInPara)
                    if (localEnd > localStart) {
                        val baseArgb = CodeSyntaxHighlighter.parseColorArgb(noteSpan.colorHex) ?: 0xFFFFD54F.toInt()
                        val fillArgb = if (eInkMode) 0x22000000 else withAlphaArgb(baseArgb, if (isDarkTheme) 0.30f else 0.38f)
                        drawGlyphHuggingHighlight(
                            canvas = canvas,
                            layout = layout,
                            visibleLineCount = p.visibleLineCount,
                            originY = p.topY,
                            start = localStart,
                            end = localEnd,
                            colorArgb = fillArgb,
                            fontSizePx = (para.fontSizeSp * density).toFloat(),
                            density = density
                        )
                    }
                }
            }

            if (ttsHighlightRange != null) {
                drawChapterRangeHighlight(
                    canvas = canvas,
                    placement = p,
                    sliceChapStart = sliceChapStart,
                    sliceChapEnd = sliceChapEnd,
                    range = ttsHighlightRange,
                    colorArgb = if (eInkMode) 0x26000000 else withAlphaArgb(accentColorArgb, if (isDarkTheme) 0.24f else 0.18f),
                    density = density
                )
            }

            if (searchHighlightRange != null) {
                drawChapterRangeHighlight(
                    canvas = canvas,
                    placement = p,
                    sliceChapStart = sliceChapStart,
                    sliceChapEnd = sliceChapEnd,
                    range = searchHighlightRange,
                    colorArgb = if (eInkMode) 0x33000000 else 0x59FFB300,
                    density = density
                )
            }

            if (selectionRange != null) {
                drawChapterRangeHighlight(
                    canvas = canvas,
                    placement = p,
                    sliceChapStart = sliceChapStart,
                    sliceChapEnd = sliceChapEnd,
                    range = selectionRange,
                    colorArgb = if (eInkMode) 0x30000000 else withAlphaArgb(accentColorArgb, if (isDarkTheme) 0.32f else 0.24f),
                    density = density
                )
            }

            // 1F. Draw the native StaticLayout text (clipped cleanly to visible lines if split across pages!)
            canvas.save()
            canvas.translate(0f, p.topY)
            if (p.continuesOnNextPage && p.visibleLineCount < layout.lineCount) {
                canvas.clipRect(0f, -4f * density, columnWidthPx + 4f * density, p.contentHeight)
            }
            layout.draw(canvas)
            canvas.restore()

            // 1G. Native underlines & cubic Bezier wavy underlines for notes
            for (noteSpan in para.noteSpans) {
                if (noteSpan.type == NoteType.UNDERLINE || noteSpan.type == NoteType.WAVE) {
                    val localStart = (noteSpan.startInParagraph - p.sliceStartInPara).coerceIn(0, p.sliceEndInPara - p.sliceStartInPara)
                    val localEnd = (noteSpan.endInParagraph - p.sliceStartInPara).coerceIn(localStart, p.sliceEndInPara - p.sliceStartInPara)
                    if (localEnd > localStart) {
                        val baseArgb = if (eInkMode) 0xFF111111.toInt()
                        else CodeSyntaxHighlighter.parseColorArgb(noteSpan.colorHex) ?: 0xFFFFD54F.toInt()
                        drawNoteUnderlineOrWave(
                            canvas = canvas,
                            layout = layout,
                            visibleLineCount = p.visibleLineCount,
                            originY = p.topY,
                            start = localStart,
                            end = localEnd,
                            isWave = noteSpan.type == NoteType.WAVE,
                            colorArgb = baseArgb,
                            density = density
                        )
                    }
                }
            }
        }

        // Pass 2: Draw crisp teardrop selection handles if selection intersects this column
        if (selectionRange != null) {
            val handles = selectionHandlePositions(placements, selectionRange)
            if (handles != null) {
                drawSelectionTeardrops(
                    canvas = canvas,
                    handles = handles,
                    colorArgb = if (eInkMode) 0xFF111111.toInt() else accentColorArgb,
                    density = density
                )
            }
        }
    }

    private fun drawCssBoxDecoration(
        canvas: AndroidCanvas,
        placement: RenderedBlockPlacement,
        box: ResolvedBoxDecoration,
        columnWidthPx: Float,
        density: Float,
        eInkMode: Boolean,
        hairlineArgb: Int
    ) {
        val leftW = ((box.borderLeftWidthDp ?: 0.0) * density).toFloat()
        val rightW = ((box.borderRightWidthDp ?: 0.0) * density).toFloat()
        val topW = ((box.borderTopWidthDp ?: 0.0) * density).toFloat()
        val bottomW = ((box.borderBottomWidthDp ?: 0.0) * density).toFloat()
        val uniW = ((box.uniformBorderWidthDp ?: 0.0) * density).toFloat()

        val padTop = (box.paddingTopDp * density).toFloat()
        val padBottom = (box.paddingBottomDp * density).toFloat()
        val padLeft = (box.paddingLeftDp * density).toFloat()
        val padRight = (box.paddingRightDp * density).toFloat()
        val effLeftW = if (leftW > 0f) leftW else uniW
        val effRightW = if (rightW > 0f) rightW else uniW

        val metricScale = if (placement.paragraph.layoutDensity > 0f) density / placement.paragraph.layoutDensity else density
        val headIndent = (placement.paragraph.headIndentPx * metricScale).toFloat()
        val tailIndent = (placement.paragraph.tailIndentPx * metricScale).toFloat()

        val boxLeft = max(0f, headIndent - padLeft - effLeftW)
        val marginRight = max(0f, tailIndent - padRight - effRightW)
        val boxRight = max(boxLeft + 24f * density, columnWidthPx - marginRight)

        // Optically balanced vertical box bounds around text ink
        val opticalTop = placement.topY - if (placement.isContinuationFromPrevPage) 0f else padTop
        val opticalBottom = placement.topY + placement.contentHeight + if (placement.continuesOnNextPage) 0f else padBottom
        val rect = RectF(boxLeft, opticalTop, boxRight, max(opticalTop + 12f * density, opticalBottom))

        val isAsymmetricBar = (leftW > 0f && topW == 0f && bottomW == 0f)
        val cornerRadius = if (isAsymmetricBar) 0f else if (box.backgroundColorHex != null || uniW > 0f) 4f * density else 0f

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        // 1. Background fill
        if (box.backgroundColorHex != null) {
            if (!eInkMode) {
                val bgArgb = CodeSyntaxHighlighter.parseColorArgb(box.backgroundColorHex!!)
                if (bgArgb != null) {
                    paint.style = Paint.Style.FILL
                    paint.color = bgArgb
                    if (cornerRadius > 0f) {
                        canvas.drawRoundRect(rect, cornerRadius, cornerRadius, paint)
                    } else {
                        canvas.drawRect(rect, paint)
                    }
                }
            } else if (uniW == 0f && leftW == 0f) {
                paint.style = Paint.Style.STROKE
                paint.color = hairlineArgb
                paint.strokeWidth = 0.75f * density
                canvas.drawRoundRect(rect, 2f * density, 2f * density, paint)
            }
        }

        // 2. Uniform border vs individual per-side borders (including `double` two-line rendering!)
        val hasUniformOnly = uniW > 0f &&
            (leftW == 0f || abs(leftW - uniW) < 0.2f) &&
            (rightW == 0f || abs(rightW - uniW) < 0.2f) &&
            (topW == 0f || abs(topW - uniW) < 0.2f) &&
            (bottomW == 0f || abs(bottomW - uniW) < 0.2f) &&
            (box.borderLeftColorHex == null || box.borderLeftColorHex == box.uniformBorderColorHex) &&
            (box.borderRightColorHex == null || box.borderRightColorHex == box.uniformBorderColorHex)

        if (hasUniformOnly) {
            val col = if (eInkMode) hairlineArgb
            else box.uniformBorderColorHex?.let { CodeSyntaxHighlighter.parseColorArgb(it) } ?: hairlineArgb
            paint.style = Paint.Style.STROKE
            paint.color = col
            paint.strokeWidth = uniW
            val half = uniW * 0.5f
            val strokeRect = RectF(rect.left + half, rect.top + half, rect.right - half, rect.bottom - half)
            if (cornerRadius > 0f) {
                canvas.drawRoundRect(strokeRect, cornerRadius, cornerRadius, paint)
            } else {
                canvas.drawRect(strokeRect, paint)
            }
        } else {
            paint.style = Paint.Style.FILL
            if (leftW > 0f) {
                paint.color = if (eInkMode) 0xBF111111.toInt()
                else box.borderLeftColorHex?.let { CodeSyntaxHighlighter.parseColorArgb(it) } ?: hairlineArgb
                val isDouble = box.borderLeftStyle.equals("double", ignoreCase = true)
                if (isDouble && leftW >= 3f * density) {
                    val stripe = max(1.25f * density, leftW * 0.30f)
                    canvas.drawRect(rect.left, rect.top, rect.left + stripe, rect.bottom, paint)
                    canvas.drawRect(rect.left + leftW - stripe, rect.top, rect.left + leftW, rect.bottom, paint)
                } else {
                    val bar = RectF(rect.left, rect.top, rect.left + leftW, rect.bottom)
                    if (leftW <= 4f * density && box.backgroundColorHex == null && rightW == 0f && topW == 0f && bottomW == 0f) {
                        canvas.drawRoundRect(bar, leftW * 0.5f, leftW * 0.5f, paint)
                    } else {
                        canvas.drawRect(bar, paint)
                    }
                }
            }
            if (rightW > 0f) {
                paint.color = if (eInkMode) hairlineArgb
                else box.borderRightColorHex?.let { CodeSyntaxHighlighter.parseColorArgb(it) } ?: hairlineArgb
                val isDouble = box.borderRightStyle.equals("double", ignoreCase = true) ||
                    (rightW >= 4f * density && leftW >= 10f * density && topW == 0f && bottomW == 0f)
                if (isDouble && rightW >= 3f * density) {
                    // Crisp two-line double right border matching perfected macOS fix!
                    val stripe = max(1.25f * density, floor(rightW * 0.30f * 2f) / 2f)
                    canvas.drawRect(rect.right - rightW, rect.top, rect.right - rightW + stripe, rect.bottom, paint)
                    canvas.drawRect(rect.right - stripe, rect.top, rect.right, rect.bottom, paint)
                } else {
                    canvas.drawRect(rect.right - rightW, rect.top, rect.right, rect.bottom, paint)
                }
            }
            if (topW > 0f && !placement.isContinuationFromPrevPage) {
                paint.color = if (eInkMode) hairlineArgb
                else box.borderTopColorHex?.let { CodeSyntaxHighlighter.parseColorArgb(it) } ?: hairlineArgb
                val isDouble = box.borderTopStyle.equals("double", ignoreCase = true)
                if (isDouble && topW >= 3f * density) {
                    val stripe = max(1.25f * density, topW * 0.30f)
                    canvas.drawRect(rect.left, rect.top, rect.right, rect.top + stripe, paint)
                    canvas.drawRect(rect.left, rect.top + topW - stripe, rect.right, rect.top + topW, paint)
                } else {
                    canvas.drawRect(rect.left, rect.top, rect.right, rect.top + topW, paint)
                }
            }
            if (bottomW > 0f && !placement.continuesOnNextPage) {
                paint.color = if (eInkMode) hairlineArgb
                else box.borderBottomColorHex?.let { CodeSyntaxHighlighter.parseColorArgb(it) } ?: hairlineArgb
                val isDouble = box.borderBottomStyle.equals("double", ignoreCase = true)
                if (isDouble && bottomW >= 3f * density) {
                    val stripe = max(1.25f * density, bottomW * 0.30f)
                    canvas.drawRect(rect.left, rect.bottom - bottomW, rect.right, rect.bottom - bottomW + stripe, paint)
                    canvas.drawRect(rect.left, rect.bottom - stripe, rect.right, rect.bottom, paint)
                } else {
                    canvas.drawRect(rect.left, rect.bottom - bottomW, rect.right, rect.bottom, paint)
                }
            }
        }
    }

    private fun drawSemanticDecoration(
        canvas: AndroidCanvas,
        placement: RenderedBlockPlacement,
        kind: SemanticDecorationKind,
        fillHex: String?,
        accentHex: String?,
        borderHex: String?,
        label: String?,
        columnWidthPx: Float,
        density: Float,
        eInkMode: Boolean,
        hairlineArgb: Int
    ) {
        val fillArgb = fillHex?.let { CodeSyntaxHighlighter.parseColorArgb(it) }
        val accentArgb = accentHex?.let { CodeSyntaxHighlighter.parseColorArgb(it) } ?: hairlineArgb
        val strokeArgb = borderHex?.let { CodeSyntaxHighlighter.parseColorArgb(it) } ?: hairlineArgb
        val top = placement.topY
        val bottom = top + placement.contentHeight

        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        when (kind) {
            SemanticDecorationKind.QUOTE -> {
                val cardRect = RectF(0f, top - 8f * density, columnWidthPx, bottom + 8f * density)
                drawRoundedCard(canvas, cardRect, 10f * density, fillArgb, null, eInkMode, hairlineArgb)
                paint.style = Paint.Style.FILL
                paint.color = if (eInkMode) 0xFF111111.toInt() else accentArgb
                val bar = RectF(2f * density, cardRect.top + 8f * density, 5f * density, max(cardRect.top + 14f * density, cardRect.bottom - 8f * density))
                canvas.drawRoundRect(bar, 1.5f * density, 1.5f * density, paint)
            }

            SemanticDecorationKind.TRANSLATION_BAR -> {
                paint.style = Paint.Style.FILL
                paint.color = if (eInkMode) 0xFF444444.toInt() else accentArgb
                val bar = RectF(2f * density, top + 2f * density, 4.5f * density, max(top + 10f * density, bottom - 2f * density))
                canvas.drawRoundRect(bar, 1.25f * density, 1.25f * density, paint)
            }

            SemanticDecorationKind.CODE -> {
                val headerH = if (placement.isContinuationFromPrevPage) 8f * density else 30f * density
                val cardRect = RectF(0f, top - headerH, columnWidthPx, bottom + 12f * density)
                drawRoundedCard(canvas, cardRect, 12f * density, fillArgb, strokeArgb, eInkMode, hairlineArgb)

                if (!placement.isContinuationFromPrevPage) {
                    // Header hairline
                    paint.style = Paint.Style.FILL
                    paint.color = hairlineArgb
                    canvas.drawRect(
                        cardRect.left + 12f * density,
                        cardRect.top + headerH - 0.6f * density,
                        cardRect.right - 12f * density,
                        cardRect.top + headerH,
                        paint
                    )
                    // Language pill badge
                    val badgeText = label?.takeIf { it.isNotBlank() } ?: "代码"
                    val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        typeface = Typeface.MONOSPACE
                        textSize = 10.5f * density
                        color = if (eInkMode) 0xFF111111.toInt() else withAlphaArgb(accentArgb, 0.90f)
                        letterSpacing = 0.08f
                    }
                    val fm = labelPaint.fontMetrics
                    val textY = cardRect.top + headerH * 0.5f - (fm.ascent + fm.descent) * 0.5f
                    canvas.drawText(badgeText, cardRect.left + 14f * density, textY, labelPaint)

                    // Three quiet decorative dots on right
                    paint.color = if (eInkMode) 0xFF666666.toInt() else withAlphaArgb(accentArgb, 0.30f)
                    for (i in 0 until 3) {
                        val cx = cardRect.right - 18f * density - i * 11f * density
                        val cy = cardRect.top + headerH * 0.5f
                        canvas.drawCircle(cx, cy, 2.8f * density, paint)
                    }
                }
            }

            SemanticDecorationKind.TABLE_HEADER, SemanticDecorationKind.TABLE -> {
                val cardRect = RectF(0f, top - 4f * density, columnWidthPx, bottom + 4f * density)
                val bg = if (kind == SemanticDecorationKind.TABLE_HEADER) fillArgb else null
                if (bg != null && !eInkMode) {
                    paint.style = Paint.Style.FILL
                    paint.color = bg
                    canvas.drawRoundRect(cardRect, 6f * density, 6f * density, paint)
                }
                paint.style = Paint.Style.FILL
                paint.color = if (eInkMode) hairlineArgb else withAlphaArgb(strokeArgb, if (kind == SemanticDecorationKind.TABLE_HEADER) 0.55f else 0.25f)
                val ruleH = if (kind == SemanticDecorationKind.TABLE_HEADER) 1.0f * density else 0.6f * density
                canvas.drawRect(
                    cardRect.left + 6f * density,
                    cardRect.bottom - ruleH,
                    cardRect.right - 6f * density,
                    cardRect.bottom,
                    paint
                )
            }
        }
    }

    private fun drawRoundedCard(
        canvas: AndroidCanvas,
        rect: RectF,
        radius: Float,
        fillArgb: Int?,
        strokeArgb: Int?,
        eInkMode: Boolean,
        hairlineArgb: Int
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        if (eInkMode) {
            paint.style = Paint.Style.STROKE
            paint.color = hairlineArgb
            paint.strokeWidth = 1f
            canvas.drawRoundRect(rect, radius, radius, paint)
            return
        }
        if (fillArgb != null) {
            paint.style = Paint.Style.FILL
            paint.color = fillArgb
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
        if (strokeArgb != null) {
            paint.style = Paint.Style.STROKE
            paint.color = withAlphaArgb(strokeArgb, 0.55f)
            paint.strokeWidth = 1f
            canvas.drawRoundRect(rect, radius, radius, paint)
        }
    }

    private fun drawInlineImage(
        canvas: AndroidCanvas,
        bitmap: Bitmap?,
        rect: RectF,
        density: Float,
        eInkMode: Boolean,
        hairlineArgb: Int
    ) {
        val radius = 8f * density
        val clipPath = Path().apply { addRoundRect(rect, radius, radius, Path.Direction.CW) }
        if (bitmap != null && !bitmap.isRecycled) {
            canvas.save()
            canvas.clipPath(clipPath)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            canvas.drawBitmap(bitmap, null, rect, paint)
            canvas.restore()
        } else {
            val placeholder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = 0x14888888
            }
            canvas.drawRoundRect(rect, radius, radius, placeholder)
        }
        if (eInkMode) {
            val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                color = hairlineArgb
                strokeWidth = 0.75f * density
            }
            canvas.drawRoundRect(rect, radius, radius, border)
        }
    }

    private fun drawTableRow(
        canvas: AndroidCanvas,
        placement: RenderedBlockPlacement,
        cells: List<String>,
        columnWidthPx: Float,
        density: Float,
        isHeader: Boolean,
        inkColorArgb: Int
    ) {
        val colCount = cells.size.coerceAtLeast(1)
        val padH = 10f * density
        val cellW = max(24f * density, (columnWidthPx - padH * 2f) / colCount.toFloat())
        val textPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = (placement.paragraph.fontSizeSp * density).toFloat().coerceAtLeast(10f * density)
            color = CodeSyntaxHighlighter.parseColorArgb(placement.paragraph.textColorHex) ?: inkColorArgb
            typeface = Typeface.create(Typeface.SANS_SERIF, if (isHeader) Typeface.BOLD else Typeface.NORMAL)
        }
        for ((idx, cellText) in cells.withIndex()) {
            val left = padH + idx * cellW
            val cellLayout = StaticLayout.Builder
                .obtain(cellText, 0, cellText.length, textPaint, max(1, (cellW - 6f * density).roundToInt()))
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setMaxLines(3)
                .setIncludePad(false)
                .build()
            canvas.save()
            canvas.translate(left, placement.topY)
            cellLayout.draw(canvas)
            canvas.restore()
        }
    }

    private fun drawChapterRangeHighlight(
        canvas: AndroidCanvas,
        placement: RenderedBlockPlacement,
        sliceChapStart: Int,
        sliceChapEnd: Int,
        range: IntRange,
        colorArgb: Int,
        density: Float
    ) {
        val layout = placement.layout ?: return
        val overlapStart = max(sliceChapStart, range.first)
        val overlapEnd = min(sliceChapEnd, range.last + 1)
        if (overlapEnd <= overlapStart) return
        val localStart = overlapStart - sliceChapStart
        val localEnd = overlapEnd - sliceChapStart
        drawGlyphHuggingHighlight(
            canvas = canvas,
            layout = layout,
            visibleLineCount = placement.visibleLineCount,
            originY = placement.topY,
            start = localStart,
            end = localEnd,
            colorArgb = colorArgb,
            fontSizePx = (placement.paragraph.fontSizeSp * density).toFloat(),
            density = density
        )
    }

    /**
     * Soft, rounded, glyph-hugging marker highlights matching macOS `ReaderLayoutManager`.
     */
    private fun drawGlyphHuggingHighlight(
        canvas: AndroidCanvas,
        layout: StaticLayout,
        visibleLineCount: Int,
        originY: Float,
        start: Int,
        end: Int,
        colorArgb: Int,
        fontSizePx: Float,
        density: Float
    ) {
        if (visibleLineCount <= 0 || end <= start) return
        val maxOffset = layout.text.length
        val s = start.coerceIn(0, maxOffset)
        val e = end.coerceIn(s, maxOffset)
        if (e <= s) return

        val startLine = layout.getLineForOffset(s).coerceIn(0, visibleLineCount - 1)
        val endLine = layout.getLineForOffset((e - 1).coerceAtLeast(s)).coerceIn(startLine, visibleLineCount - 1)
        val radius = min(5f * density, fontSizePx * 0.28f)
        val desiredH = fontSizePx * 1.38f
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colorArgb
        }

        for (line in startLine..endLine) {
            val lineStart = layout.getLineStart(line)
            val lineEnd = layout.getLineEnd(line)
            val segStart = max(s, lineStart)
            val segEnd = min(e, lineEnd)
            if (segEnd <= segStart) continue

            val x1 = layout.getPrimaryHorizontal(segStart)
            val x2 = if (segEnd >= lineEnd) layout.getLineRight(line) else layout.getPrimaryHorizontal(segEnd)
            val left = min(x1, x2) - 1.5f * density
            val right = max(x1, x2) + 1.5f * density
            if (right <= left) continue

            val baseline = originY + layout.getLineBaseline(line).toFloat()
            val top = baseline - fontSizePx * 0.96f
            val bottom = top + desiredH
            canvas.drawRoundRect(left, top, right, bottom, radius, radius, paint)
        }
    }

    /**
     * Native rounded underlines and cubic Bezier wavy underlines for notes.
     */
    private fun drawNoteUnderlineOrWave(
        canvas: AndroidCanvas,
        layout: StaticLayout,
        visibleLineCount: Int,
        originY: Float,
        start: Int,
        end: Int,
        isWave: Boolean,
        colorArgb: Int,
        density: Float
    ) {
        if (visibleLineCount <= 0 || end <= start) return
        val maxOffset = layout.text.length
        val s = start.coerceIn(0, maxOffset)
        val e = end.coerceIn(s, maxOffset)
        if (e <= s) return

        val startLine = layout.getLineForOffset(s).coerceIn(0, visibleLineCount - 1)
        val endLine = layout.getLineForOffset((e - 1).coerceAtLeast(s)).coerceIn(startLine, visibleLineCount - 1)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = withAlphaArgb(colorArgb, 0.94f)
            if (isWave) {
                style = Paint.Style.STROKE
                strokeWidth = 1.5f * density
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
            } else {
                style = Paint.Style.FILL
            }
        }

        val amplitude = 1.6f * density
        val halfWave = 3.5f * density

        for (line in startLine..endLine) {
            val lineStart = layout.getLineStart(line)
            val lineEnd = layout.getLineEnd(line)
            val segStart = max(s, lineStart)
            val segEnd = min(e, lineEnd)
            if (segEnd <= segStart) continue

            val x1 = layout.getPrimaryHorizontal(segStart)
            val x2 = if (segEnd >= lineEnd) layout.getLineRight(line) else layout.getPrimaryHorizontal(segEnd)
            val minX = min(x1, x2) + 0.5f * density
            val maxX = max(x1, x2) - 0.5f * density
            if (maxX <= minX) continue

            val y = originY + layout.getLineBaseline(line).toFloat() + 3.5f * density

            if (isWave) {
                val path = Path()
                var x = minX
                var cycle = 0
                path.moveTo(x, y)
                while (x < maxX) {
                    val nextX = min(maxX, x + halfWave)
                    val dir = if (cycle % 2 == 0) 1f else -1f
                    val mid = (x + nextX) * 0.5f
                    val span = nextX - x
                    path.cubicTo(
                        mid - span * 0.18f, y + amplitude * 1.35f * dir,
                        mid + span * 0.18f, y + amplitude * 1.35f * dir,
                        nextX, y
                    )
                    x = nextX
                    cycle++
                }
                canvas.drawPath(path, paint)
            } else {
                val thickness = 2.0f * density
                canvas.drawRoundRect(
                    minX,
                    y - thickness * 0.5f,
                    maxX,
                    y + thickness * 0.5f,
                    thickness * 0.5f,
                    thickness * 0.5f,
                    paint
                )
            }
        }
    }

    private fun drawSelectionTeardrops(
        canvas: AndroidCanvas,
        handles: SelectionHandlePositions,
        colorArgb: Int,
        density: Float
    ) {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = colorArgb
        }
        val radius = 6.5f * density
        val stemW = 2f * density
        val stemH = 18f * density

        // Start handle stem + bulb
        canvas.drawRect(
            handles.startHandle.x - stemW * 0.5f,
            handles.startHandle.y - stemH,
            handles.startHandle.x + stemW * 0.5f,
            handles.startHandle.y,
            paint
        )
        canvas.drawCircle(handles.startHandle.x, handles.startHandle.y + radius * 0.6f, radius, paint)

        // End handle stem + bulb
        canvas.drawRect(
            handles.endHandle.x - stemW * 0.5f,
            handles.endHandle.y - stemH,
            handles.endHandle.x + stemW * 0.5f,
            handles.endHandle.y,
            paint
        )
        canvas.drawCircle(handles.endHandle.x, handles.endHandle.y + radius * 0.6f, radius, paint)
    }

    // MARK: - Interactive Hit-Testing & Selection Geometry

    fun hitTestPoint(
        placements: List<RenderedBlockPlacement>,
        x: Float,
        y: Float,
        columnOriginX: Float,
        columnOriginY: Float,
        renderModel: ChapterRenderModel,
        notes: List<BookNote>,
        ttsHighlightRange: IntRange?
    ): CanvasHitResult? {
        // 1. Check inline images first
        for (p in placements) {
            val imgRect = p.imageRect ?: continue
            if (imgRect.contains(x, y) && p.paragraph.imageData != null) {
                return CanvasHitResult.Image(
                    LightboxImageItem(
                        imageBytes = p.paragraph.imageData!!,
                        caption = p.paragraph.imageCaption,
                        alt = p.paragraph.imageAlt
                    )
                )
            }
        }

        // 2. Locate paragraph & character offset under (x, y)
        for (p in placements) {
            val layout = p.layout ?: continue
            if (p.visibleLineCount <= 0) continue
            if (y < p.topY || y > p.topY + p.contentHeight) continue

            val localY = (y - p.topY).roundToInt().coerceAtLeast(0)
            val line = layout.getLineForVertical(localY).coerceIn(0, p.visibleLineCount - 1)
            val lineLeft = layout.getLineLeft(line)
            val lineRight = layout.getLineRight(line)
            if (x < lineLeft - 16f || x > lineRight + 16f) continue

            val offsetInLayout = layout.getOffsetForHorizontal(line, x)
                .coerceIn(0, max(0, p.sliceEndInPara - p.sliceStartInPara - 1))
            val offsetInPara = p.sliceStartInPara + offsetInLayout
            val offsetInChapter = p.paragraph.charStart + offsetInPara

            // 2A. Footnote superscript
            for (run in p.paragraph.runs) {
                if (!run.footnoteRef.isNullOrEmpty() &&
                    offsetInPara in (run.startInParagraph - 1)..(run.endInParagraph + 1)
                ) {
                    val fnText = run.footnoteText
                        ?: renderModel.footnotes[run.footnoteRef]
                        ?: "未找到脚注内容"
                    return CanvasHitResult.Footnote(
                        FootnotePopupItem(footnoteId = run.footnoteRef!!, text = fnText)
                    )
                }
            }

            // 2B. Existing Note / Highlight
            for (noteSpan in p.paragraph.noteSpans) {
                if (offsetInPara in noteSpan.startInParagraph until noteSpan.endInParagraph) {
                    val noteObj = notes.firstOrNull { it.id == noteSpan.noteId }
                    if (noteObj != null) {
                        val bounds = selectionBoundsInViewport(
                            placements = placements,
                            range = noteSpan.startInChapter until noteSpan.endInChapter,
                            columnOriginX = columnOriginX,
                            columnOriginY = columnOriginY
                        )
                        return CanvasHitResult.Note(noteObj, bounds)
                    }
                }
            }

            // 2C. Hyperlink (internal chapter/anchor or external URL)
            for (run in p.paragraph.runs) {
                if (!run.linkHref.isNullOrEmpty() && offsetInPara in run.startInParagraph until run.endInParagraph) {
                    return CanvasHitResult.Link(run.linkHref!!)
                }
            }

            // 2D. Active TTS sentence
            if (ttsHighlightRange != null && offsetInChapter in ttsHighlightRange) {
                return CanvasHitResult.TTSSentence
            }
        }
        return null
    }

    fun chapterCharOffsetAt(
        placements: List<RenderedBlockPlacement>,
        x: Float,
        y: Float
    ): Int? {
        if (placements.isEmpty()) return null
        val target = placements.firstOrNull { p ->
            p.layout != null && p.visibleLineCount > 0 && y in p.topY..(p.topY + p.contentHeight + p.spacingAfterPx)
        } ?: placements.minByOrNull { p ->
            if (p.layout == null || p.visibleLineCount <= 0) Float.MAX_VALUE
            else abs((p.topY + p.contentHeight * 0.5f) - y)
        } ?: return null

        val layout = target.layout ?: return null
        if (target.visibleLineCount <= 0) return null
        val localY = (y - target.topY).roundToInt().coerceAtLeast(0)
        val line = layout.getLineForVertical(localY).coerceIn(0, target.visibleLineCount - 1)
        val localOffset = layout.getOffsetForHorizontal(line, x)
            .coerceIn(0, max(0, target.sliceEndInPara - target.sliceStartInPara - 1))
        return target.paragraph.charStart + target.sliceStartInPara + localOffset
    }

    fun buildInitialSelectionAt(
        placements: List<RenderedBlockPlacement>,
        x: Float,
        y: Float,
        chapterIndex: Int,
        chapterTitle: String,
        renderModel: ChapterRenderModel,
        columnOriginX: Float,
        columnOriginY: Float
    ): ReaderSelection? {
        val anchor = chapterCharOffsetAt(placements, x, y) ?: return null
        val full = renderModel.plainText
        if (full.isEmpty() || anchor !in full.indices) return null

        // Select the natural clause/sentence surrounding the long-pressed character
        val delimiters = setOf('。', '！', '？', '；', '\n', '.', '!', '?')
        var start = anchor
        while (start > 0 && !delimiters.contains(full[start - 1]) && anchor - start < 42) {
            start--
        }
        var end = anchor + 1
        while (end < full.length && !delimiters.contains(full[end - 1]) && end - anchor < 56) {
            end++
        }
        while (start < end && full[start].isWhitespace()) start++
        while (end > start && full[end - 1].isWhitespace()) end--
        if (end <= start) {
            start = anchor
            end = min(full.length, anchor + 1)
        }
        val selected = full.substring(start, end)
        if (selected.isBlank()) return null

        val bounds = selectionBoundsInViewport(
            placements = placements,
            range = start until end,
            columnOriginX = columnOriginX,
            columnOriginY = columnOriginY
        )
        return ReaderSelection(
            chapterIndex = chapterIndex,
            chapterTitle = chapterTitle,
            startOffsetInChapter = start,
            endOffsetInChapter = end,
            selectedText = selected,
            anchorBoundsInViewport = bounds
        )
    }

    fun selectionHandlePositions(
        placements: List<RenderedBlockPlacement>,
        selectionRange: IntRange
    ): SelectionHandlePositions? {
        var startPos: Offset? = null
        var endPos: Offset? = null
        for (p in placements) {
            val layout = p.layout ?: continue
            if (p.visibleLineCount <= 0) continue
            val sliceChapStart = p.paragraph.charStart + p.sliceStartInPara
            val sliceChapEnd = p.paragraph.charStart + p.sliceEndInPara
            val overlapStart = max(sliceChapStart, selectionRange.first)
            val overlapEnd = min(sliceChapEnd, selectionRange.last + 1)
            if (overlapEnd <= overlapStart) continue

            val localStart = (overlapStart - sliceChapStart).coerceIn(0, layout.text.length)
            val localEnd = (overlapEnd - sliceChapStart).coerceIn(localStart, layout.text.length)
            if (startPos == null) {
                val sLine = layout.getLineForOffset(localStart).coerceIn(0, p.visibleLineCount - 1)
                startPos = Offset(
                    x = layout.getPrimaryHorizontal(localStart),
                    y = p.topY + layout.getLineBottom(sLine).toFloat()
                )
            }
            val eChar = (localEnd - 1).coerceAtLeast(localStart)
            val eLine = layout.getLineForOffset(eChar).coerceIn(0, p.visibleLineCount - 1)
            val eX = if (localEnd >= layout.getLineEnd(eLine)) {
                layout.getLineRight(eLine)
            } else {
                layout.getPrimaryHorizontal(localEnd)
            }
            endPos = Offset(
                x = eX,
                y = p.topY + layout.getLineBottom(eLine).toFloat()
            )
        }
        return if (startPos != null && endPos != null) SelectionHandlePositions(startPos, endPos) else null
    }

    fun selectionBoundsInViewport(
        placements: List<RenderedBlockPlacement>,
        range: IntRange,
        columnOriginX: Float,
        columnOriginY: Float
    ): Rect {
        var minX = Float.MAX_VALUE
        var minY = Float.MAX_VALUE
        var maxX = Float.MIN_VALUE
        var maxY = Float.MIN_VALUE

        for (p in placements) {
            val layout = p.layout ?: continue
            if (p.visibleLineCount <= 0) continue
            val sliceChapStart = p.paragraph.charStart + p.sliceStartInPara
            val sliceChapEnd = p.paragraph.charStart + p.sliceEndInPara
            val overlapStart = max(sliceChapStart, range.first)
            val overlapEnd = min(sliceChapEnd, range.last + 1)
            if (overlapEnd <= overlapStart) continue

            val localStart = (overlapStart - sliceChapStart).coerceIn(0, layout.text.length)
            val localEnd = (overlapEnd - sliceChapStart).coerceIn(localStart, layout.text.length)
            val sLine = layout.getLineForOffset(localStart).coerceIn(0, p.visibleLineCount - 1)
            val eLine = layout.getLineForOffset((localEnd - 1).coerceAtLeast(localStart)).coerceIn(sLine, p.visibleLineCount - 1)

            for (l in sLine..eLine) {
                val segS = max(localStart, layout.getLineStart(l))
                val segE = min(localEnd, layout.getLineEnd(l))
                val x1 = layout.getPrimaryHorizontal(segS)
                val x2 = if (segE >= layout.getLineEnd(l)) layout.getLineRight(l) else layout.getPrimaryHorizontal(segE)
                minX = min(minX, columnOriginX + min(x1, x2))
                maxX = max(maxX, columnOriginX + max(x1, x2))
                minY = min(minY, columnOriginY + p.topY + layout.getLineTop(l).toFloat())
                maxY = max(maxY, columnOriginY + p.topY + layout.getLineBottom(l).toFloat())
            }
        }
        return if (minX <= maxX && minY <= maxY) {
            Rect(minX, minY, maxX, maxY)
        } else {
            Rect.Zero
        }
    }
}

private fun withAlphaArgb(argb: Int, alphaFraction: Float): Int {
    val a = (alphaFraction.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255)
    return (a shl 24) or (argb and 0x00FFFFFF)
}
