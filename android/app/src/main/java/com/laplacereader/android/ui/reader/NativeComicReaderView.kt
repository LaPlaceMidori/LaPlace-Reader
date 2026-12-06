package com.laplacereader.android.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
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
import com.laplacereader.engine.parser.CBZParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max

private object ComicPageBitmapCache {
    private val cache = object : LruCache<String, Bitmap>(36 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = max(1, value.byteCount / 1024)
    }

    fun get(key: String): Bitmap? = cache.get(key)?.takeIf { !it.isRecycled }
    fun put(key: String, bitmap: Bitmap) {
        cache.put(key, bitmap)
    }
}

/**
 * Pure native CBZ comic / manga reader powered by [CBZParser.loadPageBytes] and [BitmapFactory].
 * Supports single-page & 2-page spread modes, RTL Japanese manga reading order, pinch-to-zoom (`1f..4f`),
 * pan, double-tap zoom toggle, tap zones (`<22%` / `>78%` / center), swipe navigation, and long-press
 * full-screen [ImageLightboxDialog].
 */
@Composable
fun NativeComicReaderView(
    archiveFile: File,
    imageEntries: List<String>,
    currentPage: Int,
    spreadMode: ComicSpreadMode,
    mangaRtl: Boolean,
    eInkMode: Boolean,
    modifier: Modifier = Modifier,
    onPageChanged: (pageIndex: Int) -> Unit,
    onImageLongPressed: (LightboxImageItem) -> Unit,
    onCanvasTapZone: (xRatio: Float) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val density = LocalDensity.current.density
    val scope = rememberCoroutineScope()

    if (imageEntries.isEmpty()) {
        Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            LaPlaceEmptyState(
                icon = Icons.Rounded.BrokenImage,
                title = "没有可显示的漫画页面",
                subtitle = "该 CBZ 压缩包内未找到受支持的图片文件"
            )
        }
        return
    }

    val totalPages = imageEntries.size
    val safePage = currentPage.coerceIn(0, totalPages - 1)
    val isDouble = spreadMode == ComicSpreadMode.DOUBLE_PAGE && totalPages > 1
    val step = if (isDouble) 2 else 1

    var scale by remember { mutableFloatStateOf(1f) }
    var panOffset by remember { mutableStateOf(Offset.Zero) }

    LaunchedEffect(safePage, spreadMode) {
        scale = 1f
        panOffset = Offset.Zero
    }

    val updatedPage by rememberUpdatedState(safePage)
    val updatedRtl by rememberUpdatedState(mangaRtl)
    val updatedOnPageChanged by rememberUpdatedState(onPageChanged)

    val eInkFilter = remember(eInkMode) {
        if (eInkMode) ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) }) else null
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(archiveFile.absolutePath, totalPages, step, mangaRtl, scale) {
                detectTapGestures(
                    onDoubleTap = {
                        if (scale > 1.25f) {
                            scale = 1f
                            panOffset = Offset.Zero
                        } else {
                            scale = 2.4f
                        }
                    },
                    onLongPress = {
                        val entry = imageEntries.getOrNull(updatedPage) ?: return@detectTapGestures
                        scope.launch {
                            val bytes = withContext(Dispatchers.IO) {
                                runCatching { CBZParser.loadPageBytes(archiveFile, entry) }.getOrNull()
                            }
                            if (bytes != null && bytes.isNotEmpty()) {
                                onImageLongPressed(
                                    LightboxImageItem(
                                        imageBytes = bytes,
                                        caption = "第 ${updatedPage + 1} / $totalPages 页",
                                        alt = entry
                                    )
                                )
                            }
                        }
                    },
                    onTap = { pos ->
                        val ratio = (pos.x / max(1f, size.width.toFloat())).coerceIn(0f, 1f)
                        when {
                            ratio < 0.22f -> {
                                // In RTL manga mode, tapping the left edge advances to the NEXT page!
                                val delta = if (updatedRtl) +step else -step
                                val target = (updatedPage + delta).coerceIn(0, totalPages - 1)
                                if (target != updatedPage) updatedOnPageChanged(target)
                            }
                            ratio > 0.78f -> {
                                // In RTL manga mode, tapping the right edge goes to the PREVIOUS page!
                                val delta = if (updatedRtl) -step else +step
                                val target = (updatedPage + delta).coerceIn(0, totalPages - 1)
                                if (target != updatedPage) updatedOnPageChanged(target)
                            }
                            else -> onCanvasTapZone(ratio)
                        }
                    }
                )
            }
            .pointerInput(totalPages) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val next = (scale * zoom).coerceIn(1f, 4f)
                    scale = next
                    if (next > 1.02f) {
                        val maxX = size.width * (next - 1f) * 0.55f
                        val maxY = size.height * (next - 1f) * 0.55f
                        panOffset = Offset(
                            x = (panOffset.x + pan.x).coerceIn(-maxX, maxX),
                            y = (panOffset.y + pan.y).coerceIn(-maxY, maxY)
                        )
                    } else {
                        panOffset = Offset.Zero
                    }
                }
            }
            .pointerInput(totalPages, step, mangaRtl, scale <= 1.05f) {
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
                        if (kotlin.math.abs(totalDrag) > threshold) {
                            val swipedLeft = totalDrag < 0f
                            val delta = when {
                                swipedLeft && !updatedRtl -> +step
                                swipedLeft && updatedRtl -> -step
                                !swipedLeft && !updatedRtl -> -step
                                else -> +step
                            }
                            val next = (updatedPage + delta).coerceIn(0, totalPages - 1)
                            if (next != updatedPage) updatedOnPageChanged(next)
                        }
                    }
                )
            }
    ) {
        val maxDecodePx = max(constraints.maxWidth, constraints.maxHeight).coerceIn(800, 2400)

        // Prefetch adjacent pages in background
        LaunchedEffect(archiveFile.absolutePath, safePage, step, maxDecodePx) {
            val prefetchIndices = listOf(safePage + step, safePage + step + 1, safePage - step)
                .filter { it in imageEntries.indices }
            withContext(Dispatchers.IO) {
                for (idx in prefetchIndices) {
                    decodeComicPageCached(archiveFile, imageEntries[idx], maxDecodePx)
                }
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
            if (isDouble) {
                val firstIdx = safePage
                val secondIdx = (safePage + 1).takeIf { it < totalPages }
                // In RTL manga mode, the first page sits on the RIGHT and the second page on the LEFT
                val leftIdx = if (mangaRtl) secondIdx else firstIdx
                val rightIdx = if (mangaRtl) firstIdx else secondIdx

                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (leftIdx != null) {
                        ComicSinglePageImage(
                            archiveFile = archiveFile,
                            entryPath = imageEntries[leftIdx],
                            pageNumber = leftIdx + 1,
                            maxDecodePx = maxDecodePx,
                            colorFilter = eInkFilter,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    } else {
                        Box(modifier = Modifier.weight(1f).fillMaxHeight())
                    }
                    if (rightIdx != null) {
                        ComicSinglePageImage(
                            archiveFile = archiveFile,
                            entryPath = imageEntries[rightIdx],
                            pageNumber = rightIdx + 1,
                            maxDecodePx = maxDecodePx,
                            colorFilter = eInkFilter,
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                        )
                    } else {
                        Box(modifier = Modifier.weight(1f).fillMaxHeight())
                    }
                }
            } else {
                ComicSinglePageImage(
                    archiveFile = archiveFile,
                    entryPath = imageEntries[safePage],
                    pageNumber = safePage + 1,
                    maxDecodePx = maxDecodePx,
                    colorFilter = eInkFilter,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
private fun ComicSinglePageImage(
    archiveFile: File,
    entryPath: String,
    pageNumber: Int,
    maxDecodePx: Int,
    colorFilter: ColorFilter?,
    modifier: Modifier = Modifier
) {
    val cacheKey = remember(archiveFile.absolutePath, entryPath, maxDecodePx) {
        "${archiveFile.absolutePath}|$entryPath|$maxDecodePx"
    }
    var bitmap by remember(cacheKey) { mutableStateOf(ComicPageBitmapCache.get(cacheKey)) }
    var isFailed by remember(cacheKey) { mutableStateOf(false) }

    LaunchedEffect(cacheKey) {
        if (bitmap != null) return@LaunchedEffect
        isFailed = false
        val decoded = withContext(Dispatchers.IO) {
            decodeComicPageCached(archiveFile, entryPath, maxDecodePx)
        }
        if (decoded != null) {
            bitmap = decoded
        } else {
            isFailed = true
        }
    }

    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val bmp = bitmap
        when {
            bmp != null && !bmp.isRecycled -> {
                Image(
                    bitmap = bmp.asImageBitmap(),
                    contentDescription = "漫画第 $pageNumber 页",
                    contentScale = ContentScale.Fit,
                    colorFilter = colorFilter,
                    modifier = Modifier.fillMaxSize()
                )
            }
            isFailed -> {
                LaPlaceEmptyState(
                    icon = Icons.Rounded.BrokenImage,
                    title = "无法解码第 $pageNumber 页"
                )
            }
            else -> {
                CircularProgressIndicator(
                    color = LocalLaPlaceTokens.current.accent,
                    strokeWidth = 2.dp
                )
            }
        }
    }
}

private fun decodeComicPageCached(
    archiveFile: File,
    entryPath: String,
    maxDimensionPx: Int
): Bitmap? {
    val key = "${archiveFile.absolutePath}|$entryPath|$maxDimensionPx"
    ComicPageBitmapCache.get(key)?.let { return it }
    val bytes = runCatching { CBZParser.loadPageBytes(archiveFile, entryPath) }.getOrNull()
        ?.takeIf { it.isNotEmpty() } ?: return null

    val decoded = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > maxDimensionPx || bounds.outHeight / sample > maxDimensionPx) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }.getOrNull() ?: return null

    ComicPageBitmapCache.put(key, decoded)
    return decoded
}
