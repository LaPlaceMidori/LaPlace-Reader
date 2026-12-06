package com.laplacereader.android.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.laplacereader.android.designsystem.LaPlaceEmptyState
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Thread-safe native Android [PdfRenderer] host with bounded LRU page bitmap cache.
 */
private class NativePdfDocumentController(private val file: File) {
    private val mutex = Mutex()
    private var descriptor: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var isClosed: Boolean = false

    val pageCache = object : LruCache<String, Bitmap>(32 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.byteCount / 1024)
    }

    var pageCount: Int = 0
        private set

    suspend fun open(): Result<Int> = withContext(Dispatchers.IO) {
        mutex.withLock {
            runCatching {
                if (!file.exists()) error("PDF 文件不存在：${file.name}")
                val pfd = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
                val r = PdfRenderer(pfd)
                descriptor = pfd
                renderer = r
                pageCount = r.pageCount
                pageCount
            }
        }
    }

    suspend fun renderPage(pageIndex: Int, targetWidthPx: Int): Bitmap? = withContext(Dispatchers.IO) {
        if (isClosed || pageIndex < 0) return@withContext null
        val clampedW = targetWidthPx.coerceIn(240, 2600)
        val cacheKey = "${file.absolutePath}:$pageIndex:$clampedW"
        pageCache.get(cacheKey)?.let { if (!it.isRecycled) return@withContext it }

        mutex.withLock {
            if (isClosed) return@withLock null
            val r = renderer ?: return@withLock null
            if (pageIndex !in 0 until r.pageCount) return@withLock null
            pageCache.get(cacheKey)?.let { if (!it.isRecycled) return@withLock it }

            runCatching {
                r.openPage(pageIndex).use { page ->
                    val aspect = if (page.width > 0) page.height.toFloat() / page.width.toFloat() else 1.414f
                    val bmpW = clampedW
                    val bmpH = (bmpW * aspect).roundToInt().coerceIn(240, 3800)
                    val bitmap = Bitmap.createBitmap(bmpW, bmpH, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bitmap)
                    canvas.drawColor(AndroidColor.WHITE)
                    page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                    pageCache.put(cacheKey, bitmap)
                    bitmap
                }
            }.getOrNull()
        }
    }

    fun close() {
        isClosed = true
        pageCache.evictAll()
        runCatching { renderer?.close() }
        runCatching { descriptor?.close() }
        renderer = null
        descriptor = null
    }
}

/**
 * Pure native Android `PdfRenderer` PDF reader composable.
 * Supports single-page, continuous vertical scroll, and 2-page facing spread modes,
 * pinch-to-zoom (`1f..4f`) + pan + double-tap zoom, optional dark-mode smart inversion & E-Ink
 * grayscale filter, swipe page turns, and tap zones (`<22%` prev, `>78%` next, center toggles chrome).
 */
@Composable
fun NativePdfReaderView(
    pdfFile: File,
    currentPage: Int,
    displayMode: PdfDisplayMode,
    darkInvertEnabled: Boolean,
    eInkMode: Boolean,
    zoomScaleExternal: Float,
    navigationToken: Int,
    modifier: Modifier = Modifier,
    onPageChanged: (pageIndex: Int, totalPages: Int) -> Unit,
    onZoomScaleChanged: (Float) -> Unit,
    onCanvasTapZone: (xRatio: Float) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val density = LocalDensity.current.density
    val controller = remember(pdfFile.absolutePath) { NativePdfDocumentController(pdfFile) }
    var totalPages by remember(pdfFile.absolutePath) { mutableIntStateOf(0) }
    var openError by remember(pdfFile.absolutePath) { mutableStateOf<String?>(null) }
    var isOpening by remember(pdfFile.absolutePath) { mutableStateOf(true) }

    val updatedOnPageChanged by rememberUpdatedState(onPageChanged)

    DisposableEffect(controller) {
        onDispose { controller.close() }
    }

    LaunchedEffect(controller) {
        isOpening = true
        openError = null
        controller.open().fold(
            onSuccess = { count ->
                totalPages = count
                isOpening = false
                if (count > 0) {
                    updatedOnPageChanged(currentPage.coerceIn(0, count - 1), count)
                }
            },
            onFailure = { err ->
                openError = err.message ?: "无法打开 PDF 文档"
                isOpening = false
            }
        )
    }

    // Color filter: dark-mode smart inversion or E-Ink crisp monochrome
    val colorFilter = remember(darkInvertEnabled, eInkMode) {
        when {
            eInkMode -> {
                val matrix = ColorMatrix().apply { setToSaturation(0f) }
                ColorFilter.colorMatrix(matrix)
            }
            darkInvertEnabled -> {
                // Soft dark inversion (maps white paper -> #181A20 dark slate, black ink -> #E4E6EB)
                ColorFilter.colorMatrix(
                    ColorMatrix(
                        floatArrayOf(
                            -0.84f, 0f, 0f, 0f, 232f,
                            0f, -0.84f, 0f, 0f, 234f,
                            0f, 0f, -0.84f, 0f, 238f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            else -> null
        }
    }

    when {
        isOpening -> {
            Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = tokens.accent, strokeWidth = 2.5.dp)
            }
        }
        openError != null || totalPages <= 0 -> {
            Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                LaPlaceEmptyState(
                    icon = Icons.Rounded.BrokenImage,
                    title = "无法显示 PDF",
                    subtitle = openError ?: "该 PDF 文档不包含可渲染页面"
                )
            }
        }
        else -> {
            val safePage = currentPage.coerceIn(0, totalPages - 1)
            when (displayMode) {
                PdfDisplayMode.CONTINUOUS_VERTICAL -> {
                    PdfContinuousVerticalView(
                        controller = controller,
                        totalPages = totalPages,
                        currentPage = safePage,
                        navigationToken = navigationToken,
                        zoomScaleExternal = zoomScaleExternal,
                        colorFilter = colorFilter,
                        density = density,
                        onPageChanged = onPageChanged,
                        onZoomScaleChanged = onZoomScaleChanged,
                        onCanvasTapZone = onCanvasTapZone,
                        modifier = modifier
                    )
                }
                PdfDisplayMode.SINGLE_PAGE, PdfDisplayMode.TWO_PAGE_FACING -> {
                    PdfPagedView(
                        controller = controller,
                        totalPages = totalPages,
                        currentPage = safePage,
                        isTwoPage = displayMode == PdfDisplayMode.TWO_PAGE_FACING,
                        zoomScaleExternal = zoomScaleExternal,
                        colorFilter = colorFilter,
                        density = density,
                        onPageChanged = onPageChanged,
                        onZoomScaleChanged = onZoomScaleChanged,
                        onCanvasTapZone = onCanvasTapZone,
                        modifier = modifier
                    )
                }
            }
        }
    }
}

@Composable
private fun PdfPagedView(
    controller: NativePdfDocumentController,
    totalPages: Int,
    currentPage: Int,
    isTwoPage: Boolean,
    zoomScaleExternal: Float,
    colorFilter: ColorFilter?,
    density: Float,
    onPageChanged: (Int, Int) -> Unit,
    onZoomScaleChanged: (Float) -> Unit,
    onCanvasTapZone: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    var scale by remember { mutableFloatStateOf(zoomScaleExternal.coerceIn(1f, 4f)) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(zoomScaleExternal) {
        val clamped = zoomScaleExternal.coerceIn(1f, 4f)
        if (kotlin.math.abs(clamped - scale) > 0.02f) {
            scale = clamped
            if (clamped <= 1.01f) panOffset = Offset.Zero
        }
    }

    LaunchedEffect(currentPage, isTwoPage) {
        panOffset = Offset.Zero
    }

    val updatedPage by rememberUpdatedState(currentPage)
    val step = if (isTwoPage) 2 else 1

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(totalPages, step, scale) {
                detectTapGestures(
                    onDoubleTap = {
                        val next = if (scale > 1.25f) 1f else 2.2f
                        scale = next
                        if (next <= 1.01f) panOffset = Offset.Zero
                        onZoomScaleChanged(next)
                    },
                    onTap = { pos ->
                        val ratio = (pos.x / max(1f, size.width.toFloat())).coerceIn(0f, 1f)
                        onCanvasTapZone(ratio)
                    }
                )
            }
            .pointerInput(totalPages, step) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (scale * zoom).coerceIn(1f, 4f)
                    scale = nextScale
                    onZoomScaleChanged(nextScale)
                    if (nextScale > 1.02f) {
                        val maxX = size.width * (nextScale - 1f) * 0.55f
                        val maxY = size.height * (nextScale - 1f) * 0.55f
                        panOffset = Offset(
                            x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                            y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                        )
                    } else {
                        panOffset = Offset.Zero
                    }
                }
            }
            .pointerInput(totalPages, step, scale <= 1.05f) {
                if (scale > 1.05f) return@pointerInput
                var totalDrag = 0f
                detectHorizontalDragGestures(
                    onDragStart = { totalDrag = 0f },
                    onHorizontalDrag = { change, amount ->
                        totalDrag += amount
                        change.consume()
                    },
                    onDragEnd = {
                        val threshold = 64f * density
                        if (totalDrag < -threshold && updatedPage + step < totalPages) {
                            onPageChanged((updatedPage + step).coerceAtMost(totalPages - 1), totalPages)
                        } else if (totalDrag > threshold && updatedPage > 0) {
                            onPageChanged((updatedPage - step).coerceAtLeast(0), totalPages)
                        }
                    }
                )
            }
    ) {
        val viewportW = constraints.maxWidth.coerceAtLeast(1)
        val perPageWidth = if (isTwoPage) (viewportW / 2) else viewportW
        val renderWidthPx = (perPageWidth * min(scale, 2.2f)).roundToInt().coerceIn(320, 2200)

        // Background prefetch adjacent pages
        LaunchedEffect(currentPage, renderWidthPx, isTwoPage) {
            val prefetchIndices = listOf(currentPage + step, currentPage - step)
                .filter { it in 0 until totalPages }
            for (idx in prefetchIndices) {
                controller.renderPage(idx, perPageWidth)
            }
        }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = panOffset.x
                    translationY = panOffset.y
                },
            contentAlignment = Alignment.Center
        ) {
            if (isTwoPage) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PdfSinglePageBitmap(
                        controller = controller,
                        pageIndex = currentPage,
                        targetWidthPx = renderWidthPx,
                        colorFilter = colorFilter,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                    )
                    if (currentPage + 1 < totalPages) {
                        PdfSinglePageBitmap(
                            controller = controller,
                            pageIndex = currentPage + 1,
                            targetWidthPx = renderWidthPx,
                            colorFilter = colorFilter,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    } else {
                        Box(modifier = Modifier.weight(1f).fillMaxHeight())
                    }
                }
            } else {
                PdfSinglePageBitmap(
                    controller = controller,
                    pageIndex = currentPage,
                    targetWidthPx = renderWidthPx,
                    colorFilter = colorFilter,
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 8.dp, vertical = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun PdfContinuousVerticalView(
    controller: NativePdfDocumentController,
    totalPages: Int,
    currentPage: Int,
    navigationToken: Int,
    zoomScaleExternal: Float,
    colorFilter: ColorFilter?,
    density: Float,
    onPageChanged: (Int, Int) -> Unit,
    onZoomScaleChanged: (Float) -> Unit,
    onCanvasTapZone: (Float) -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = currentPage)
    var scale by remember { mutableFloatStateOf(zoomScaleExternal.coerceIn(1f, 3.5f)) }
    var panX by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(zoomScaleExternal) {
        val clamped = zoomScaleExternal.coerceIn(1f, 3.5f)
        if (kotlin.math.abs(clamped - scale) > 0.02f) {
            scale = clamped
            if (clamped <= 1.01f) panX = 0f
        }
    }

    LaunchedEffect(navigationToken) {
        if (currentPage in 0 until totalPages && listState.firstVisibleItemIndex != currentPage) {
            listState.scrollToItem(currentPage)
        }
    }

    val visiblePage by remember { derivedStateOf { listState.firstVisibleItemIndex } }
    val updatedOnPageChanged by rememberUpdatedState(onPageChanged)
    LaunchedEffect(visiblePage, totalPages) {
        if (visiblePage in 0 until totalPages) {
            updatedOnPageChanged(visiblePage, totalPages)
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(
                    onDoubleTap = {
                        val next = if (scale > 1.25f) 1f else 2.0f
                        scale = next
                        if (next <= 1.01f) panX = 0f
                        onZoomScaleChanged(next)
                    },
                    onTap = { pos ->
                        onCanvasTapZone((pos.x / max(1f, size.width.toFloat())).coerceIn(0f, 1f))
                    }
                )
            }
            .pointerInput(Unit) {
                detectTransformGestures { _, pan, zoom, _ ->
                    if (kotlin.math.abs(zoom - 1f) > 0.01f || scale > 1.02f) {
                        val next = (scale * zoom).coerceIn(1f, 3.5f)
                        scale = next
                        onZoomScaleChanged(next)
                        if (next > 1.02f) {
                            val maxX = size.width * (next - 1f) * 0.5f
                            panX = (panX + pan.x).coerceIn(-maxX, maxX)
                        } else {
                            panX = 0f
                        }
                    }
                }
            }
    ) {
        val viewportW = constraints.maxWidth.coerceAtLeast(1)
        val estimatedPageHeightDp = ((viewportW / density) * 1.414f).coerceIn(320f, 920f)
        val renderW = (viewportW * min(scale, 2.0f)).roundToInt().coerceIn(480, 2000)

        LazyColumn(
            state = listState,
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationX = panX
                }
        ) {
            items(count = totalPages, key = { it }) { pageIndex ->
                PdfSinglePageBitmap(
                    controller = controller,
                    pageIndex = pageIndex,
                    targetWidthPx = renderW,
                    colorFilter = colorFilter,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(estimatedPageHeightDp.dp)
                )
            }
        }
    }
}

@Composable
private fun PdfSinglePageBitmap(
    controller: NativePdfDocumentController,
    pageIndex: Int,
    targetWidthPx: Int,
    colorFilter: ColorFilter?,
    modifier: Modifier = Modifier
) {
    var bitmap by remember(controller, pageIndex, targetWidthPx) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(controller, pageIndex, targetWidthPx) {
        bitmap = controller.renderPage(pageIndex, targetWidthPx)
    }

    val bmp = bitmap
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(4.dp))
            .background(Color.Transparent),
        contentAlignment = Alignment.Center
    ) {
        if (bmp != null && !bmp.isRecycled) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = "第 ${pageIndex + 1} 页",
                contentScale = ContentScale.Fit,
                colorFilter = colorFilter,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Text(
                text = "正在加载第 ${pageIndex + 1} 页…",
                color = LocalLaPlaceTokens.current.textTertiary
            )
        }
    }
}
