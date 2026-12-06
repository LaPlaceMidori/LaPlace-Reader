package com.laplacereader.android.designsystem

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.model.Book
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * In-memory bounded [LruCache] for decoded book cover thumbnails to guarantee smooth scrolling
 * with zero repeated disk decoding or OOM risk.
 */
object BookCoverImageCache {
    private val maxCacheKb: Int = run {
        val maxMemKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        (maxMemKb / 10).coerceIn(8 * 1024, 24 * 1024)
    }

    private val cache = object : LruCache<String, ImageBitmap>(maxCacheKb) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            val bytes = value.width.toLong() * value.height.toLong() * 4L
            return (bytes / 1024L).toInt().coerceAtLeast(1)
        }
    }

    fun get(key: String): ImageBitmap? = cache.get(key)

    fun put(key: String, bitmap: ImageBitmap) {
        cache.put(key, bitmap)
    }

    fun evictByPathPrefix(filePath: String) {
        val snapshot = cache.snapshot()
        snapshot.keys.filter { it.startsWith(filePath) }.forEach { cache.remove(it) }
    }

    fun clear() {
        cache.evictAll()
    }
}

/**
 * Deterministic literary palettes & hash utilities for generated covers and hero ambient tints.
 */
object GeneratedBookCoverPalettes {
    private val duotones: List<Pair<Color, Color>> = listOf(
        Color(0xFF3730A3) to Color(0xFF6D4AFF), // 墨靛 → 紫罗兰
        Color(0xFF0F4C5C) to Color(0xFF2A9D8F), // 深青 → 松绿
        Color(0xFF7F1D4F) to Color(0xFFD9547D), // 莓红 → 玫瑰
        Color(0xFF1E3A8A) to Color(0xFF3288C8), // 海军蓝 → 天青
        Color(0xFF7C2D12) to Color(0xFFD98218), // 焦糖 → 琥珀
        Color(0xFF14532D) to Color(0xFF4E8B24), // 森林 → 青苔
        Color(0xFF3F3A66) to Color(0xFF8E76D8), // 暮霭 → 薰衣草
        Color(0xFF7B1E43) to Color(0xFFD86A2E), // 梅紫 → 暮橙
        Color(0xFF155E75) to Color(0xFF5561D6), // 礁湖 → 靛蓝
        Color(0xFF44403C) to Color(0xFF8C857E), // 黛石 → 暖灰
        Color(0xFF4C1D95) to Color(0xFFC8458B), // 深葡 → 绯粉
        Color(0xFF064E3B) to Color(0xFF149E8E)  // 云杉 → 碧青
    )

    internal fun djb2Hash(input: String): Long {
        var h = 5381L
        val bytes = input.toByteArray(Charsets.UTF_8)
        for (b in bytes) {
            h = ((h shl 5) + h) + (b.toInt() and 0xFF)
        }
        return h
    }

    fun colorsFor(title: String): Pair<Color, Color> {
        val hash = djb2Hash(title.ifBlank { "LaPlace" })
        val index = ((hash % duotones.size) + duotones.size).toInt() % duotones.size
        return duotones[index]
    }
}

private fun bookCoverShape(cornerRadius: Dp): RoundedCornerShape {
    val spineRadius = (cornerRadius * 0.42f).coerceAtLeast(2.dp)
    return RoundedCornerShape(
        topStart = spineRadius,
        bottomStart = spineRadius,
        topEnd = cornerRadius,
        bottomEnd = cornerRadius
    )
}

/**
 * Draws the subtle physical paper-book spine crease, left highlight ridge, right page-edge glint,
 * and gentle ambient sheen in Light/Dark modes.
 */
private fun DrawScope.drawBookSpineAndSheen(
    spineDarkAlpha: Float,
    creaseHighlightAlpha: Float,
    topGlossAlpha: Float
) {
    val w = size.width
    val h = size.height
    val spineW = (w * 0.10f).coerceIn(5.dp.toPx(), 13.dp.toPx())

    // Soft top ambient gloss
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(Color.White.copy(alpha = topGlossAlpha), Color.Transparent),
            startY = 0f,
            endY = h * 0.40f
        )
    )

    // Left vertical spine shadow + crisp page-crease highlight
    drawRect(
        brush = Brush.horizontalGradient(
            colorStops = arrayOf(
                0.00f to Color.Black.copy(alpha = spineDarkAlpha),
                0.68f to Color.Black.copy(alpha = spineDarkAlpha * 0.25f),
                0.84f to Color.White.copy(alpha = creaseHighlightAlpha),
                1.00f to Color.Transparent
            ),
            startX = 0f,
            endX = spineW
        ),
        size = Size(spineW, h)
    )

    // Crisp left crease hairline & right fore-edge paper glint
    val edgeStroke = 1.dp.toPx()
    drawLine(
        color = Color.White.copy(alpha = creaseHighlightAlpha * 0.85f),
        start = Offset(spineW * 0.84f, 0f),
        end = Offset(spineW * 0.84f, h),
        strokeWidth = edgeStroke
    )
    drawLine(
        color = Color.White.copy(alpha = 0.22f),
        start = Offset(w - edgeStroke * 0.5f, 0f),
        end = Offset(w - edgeStroke * 0.5f, h),
        strokeWidth = edgeStroke
    )
}

/**
 * Deterministic, tactile paper-book generated cover with subtle left spine crease,
 * crisp crease highlight, editorial serif title & author, and optional format badge.
 * Adapts cleanly to E-Ink monochrome mode with pure-white card and crisp 1.25dp ink frame.
 */
@Composable
fun GeneratedBookCover(
    title: String,
    modifier: Modifier = Modifier,
    author: String = "",
    formatBadge: String? = null,
    showTitle: Boolean = true,
    showAuthor: Boolean = true,
    cornerRadius: Dp = LaPlaceRadius.Cover
) {
    val tokens = LocalLaPlaceTokens.current
    val shape = bookCoverShape(cornerRadius)
    val shadowColor = if (tokens.isDark) Color.Black else Color(0xFF1C1812)

    Box(
        modifier = modifier
            .then(
                if (tokens.isEInk) {
                    Modifier
                } else {
                    Modifier.shadow(
                        elevation = 4.dp,
                        shape = shape,
                        ambientColor = shadowColor,
                        spotColor = shadowColor
                    )
                }
            )
            .clip(shape)
            .then(
                if (tokens.isEInk) {
                    Modifier.border(width = 1.25.dp, color = tokens.hairline, shape = shape)
                } else {
                    Modifier
                }
            )
    ) {
        GeneratedBookCoverBody(
            title = title,
            author = author,
            formatBadge = formatBadge,
            showTitle = showTitle,
            showAuthor = showAuthor,
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
private fun GeneratedBookCoverBody(
    title: String,
    author: String,
    formatBadge: String?,
    showTitle: Boolean,
    showAuthor: Boolean,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val safeTitle = title.trim().ifEmpty { "无标题" }
    val safeAuthor = author.trim()
    val hash = remember(safeTitle) { GeneratedBookCoverPalettes.djb2Hash(safeTitle) }
    val palette = remember(safeTitle) { GeneratedBookCoverPalettes.colorsFor(safeTitle) }
    val motif = remember(hash) { (((hash ushr 8) % 4L) + 4L).toInt() % 4 }

    BoxWithConstraints(
        modifier = modifier.background(
            if (tokens.isEInk) tokens.surfaceCard else palette.first
        )
    ) {
        val widthDp = maxWidth
        val compact = widthDp < 78.dp
        val medium = widthDp < 108.dp

        if (!tokens.isEInk) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val w = size.width
                val h = size.height

                // Base literary duotone gradient
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(palette.first, palette.second),
                        start = Offset.Zero,
                        end = Offset(w, h)
                    )
                )

                // Subtle deterministic editorial motif
                when (motif) {
                    0 -> {
                        drawCircle(
                            brush = Brush.radialGradient(
                                colors = listOf(Color.White.copy(alpha = 0.20f), Color.Transparent),
                                center = Offset(w * 0.92f, h * 0.88f),
                                radius = w * 0.85f
                            ),
                            radius = w * 0.85f,
                            center = Offset(w * 0.92f, h * 0.88f)
                        )
                    }
                    1 -> {
                        for (i in 0 until 4) {
                            drawCircle(
                                color = Color.White.copy(alpha = (0.13f - i * 0.025f).coerceAtLeast(0.03f)),
                                radius = w * (0.34f + i * 0.18f),
                                center = Offset(w * 0.88f, h * 0.96f),
                                style = Stroke(width = 1.2.dp.toPx())
                            )
                        }
                    }
                    2 -> {
                        rotate(degrees = 26f, pivot = Offset(w * 0.72f, h * 0.58f)) {
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colors = listOf(Color.White.copy(alpha = 0.14f), Color.Transparent)
                                ),
                                topLeft = Offset(w * 0.48f, -h * 0.2f),
                                size = Size(w * 0.46f, h * 1.4f)
                            )
                        }
                    }
                    else -> {
                        val barStartX = w * 0.16f
                        for (i in 0 until 4) {
                            val barWidth = (w * (0.68f - i * 0.13f)).coerceAtLeast(w * 0.2f)
                            val y = h * (0.68f + i * 0.055f)
                            drawRoundRect(
                                color = Color.White.copy(alpha = 0.10f - i * 0.015f),
                                topLeft = Offset(barStartX, y),
                                size = Size(barWidth, max(2f, h * 0.014f)),
                                cornerRadius = CornerRadius(4f, 4f)
                            )
                        }
                    }
                }

                // Tactile book spine shadow, crease highlight, right edge glint, and soft sheen
                drawBookSpineAndSheen(
                    spineDarkAlpha = 0.30f,
                    creaseHighlightAlpha = 0.28f,
                    topGlossAlpha = 0.14f
                )
            }
        } else {
            // Crisp monochrome spine rule in E-Ink mode
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .padding(start = if (compact) 5.dp else 9.dp)
                    .width(1.dp)
                    .background(tokens.hairline.copy(alpha = 0.55f))
            )
        }

        val titleSizeSp = min(19f, max(9.5f, widthDp.value * 0.125f)).sp
        val authorSizeSp = min(12f, max(9f, widthDp.value * 0.075f)).sp
        val horizontalStartPadding = (widthDp * 0.16f).coerceIn(8.dp, 20.dp)
        val horizontalEndPadding = (widthDp * 0.10f).coerceIn(6.dp, 14.dp)
        val topPadding = (widthDp * 0.13f).coerceIn(8.dp, 18.dp)

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    start = horizontalStartPadding,
                    end = horizontalEndPadding,
                    top = topPadding,
                    bottom = if (compact) 6.dp else 10.dp
                )
        ) {
            if (showTitle) {
                Text(
                    text = safeTitle,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = titleSizeSp,
                    lineHeight = (titleSizeSp.value * 1.26f).sp,
                    color = if (tokens.isEInk) tokens.textPrimary else Color.White,
                    maxLines = if (compact) 3 else 4,
                    overflow = TextOverflow.Ellipsis
                )
            }

            if (showTitle && showAuthor && safeAuthor.isNotEmpty() && !compact) {
                Spacer(modifier = Modifier.height(6.dp))
                Box(
                    modifier = Modifier
                        .width((widthDp * 0.16f).coerceIn(14.dp, 24.dp))
                        .height(1.dp)
                        .background(
                            if (tokens.isEInk) {
                                tokens.textPrimary.copy(alpha = 0.55f)
                            } else {
                                Color.White.copy(alpha = 0.55f)
                            }
                        )
                )
                Spacer(modifier = Modifier.height(5.dp))
            }

            if (showAuthor && safeAuthor.isNotEmpty() && !compact) {
                Text(
                    text = safeAuthor,
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Normal,
                    fontSize = authorSizeSp,
                    lineHeight = (authorSizeSp.value * 1.3f).sp,
                    color = if (tokens.isEInk) tokens.textSecondary else Color.White.copy(alpha = 0.86f),
                    maxLines = if (medium) 1 else 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        if (!formatBadge.isNullOrBlank() && !compact) {
            CoverFormatBadge(
                formatText = formatBadge.uppercase(),
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(6.dp)
            )
        }
    }
}

/**
 * Loads a book's saved cover image asynchronously with bounded [BookCoverImageCache] and
 * power-of-2 downsampling, rendered with tactile paper-book craft (subtle left spine crease,
 * crisp crease highlight, soft elevation shadow in Light/Dark, and 1.25dp black border in E-Ink).
 */
@Composable
fun BookCoverThumbnail(
    book: Book,
    storage: AppStoragePaths,
    modifier: Modifier = Modifier,
    aspectRatio: Float = 0.70f,
    cornerRadius: Dp = LaPlaceRadius.Cover,
    showTitleOnDefault: Boolean = true,
    showAuthorOnDefault: Boolean = true,
    showFormatBadge: Boolean = true,
    maxDecodeWidthPx: Int = 420
) {
    val tokens = LocalLaPlaceTokens.current
    val shape = bookCoverShape(cornerRadius)
    val shadowColor = if (tokens.isDark) Color.Black else Color(0xFF1C1812)
    val coverFile = remember(book.coverPath, storage.baseDirectory.absolutePath) {
        book.resolvedCoverFile(storage)
    }
    val cacheKey = remember(coverFile?.absolutePath, coverFile?.lastModified(), maxDecodeWidthPx) {
        if (coverFile != null && coverFile.isFile) {
            "${coverFile.absolutePath}:${coverFile.lastModified()}:$maxDecodeWidthPx"
        } else {
            null
        }
    }

    var bitmap by remember(cacheKey) {
        mutableStateOf(cacheKey?.let { BookCoverImageCache.get(it) })
    }

    LaunchedEffect(cacheKey) {
        if (cacheKey == null || coverFile == null) {
            bitmap = null
            return@LaunchedEffect
        }
        val cached = BookCoverImageCache.get(cacheKey)
        if (cached != null) {
            bitmap = cached
            return@LaunchedEffect
        }
        val decoded = withContext(Dispatchers.IO) {
            decodeSampledCover(coverFile, maxDecodeWidthPx)
        }
        if (decoded != null) {
            BookCoverImageCache.put(cacheKey, decoded)
            bitmap = decoded
        } else {
            bitmap = null
        }
    }

    Box(
        modifier = modifier
            .aspectRatio(aspectRatio.coerceIn(0.55f, 0.90f))
            .then(
                if (tokens.isEInk) {
                    Modifier
                } else {
                    Modifier.shadow(
                        elevation = 4.dp,
                        shape = shape,
                        ambientColor = shadowColor,
                        spotColor = shadowColor
                    )
                }
            )
            .clip(shape)
            .then(
                if (tokens.isEInk) {
                    Modifier.border(width = 1.25.dp, color = tokens.hairline, shape = shape)
                } else {
                    Modifier
                }
            )
    ) {
        val loaded = bitmap
        if (loaded != null) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                Image(
                    bitmap = loaded,
                    contentDescription = book.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
                if (!tokens.isEInk) {
                    Canvas(modifier = Modifier.fillMaxSize()) {
                        drawBookSpineAndSheen(
                            spineDarkAlpha = 0.22f,
                            creaseHighlightAlpha = 0.22f,
                            topGlossAlpha = 0.08f
                        )
                    }
                }
                if (showFormatBadge && maxWidth >= 78.dp) {
                    CoverFormatBadge(
                        formatText = book.format.displayName,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(6.dp)
                    )
                }
            }
        } else {
            GeneratedBookCoverBody(
                title = book.title,
                author = book.author,
                formatBadge = if (showFormatBadge) book.format.displayName else null,
                showTitle = showTitleOnDefault,
                showAuthor = showAuthorOnDefault,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun CoverFormatBadge(
    formatText: String,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val pillShape = RoundedCornerShape(4.dp)
    Box(
        modifier = modifier
            .clip(pillShape)
            .background(
                if (tokens.isEInk) tokens.surfaceCanvas else Color(0x8F101218)
            )
            .then(
                if (tokens.isEInk) {
                    Modifier.border(1.dp, tokens.hairline, pillShape)
                } else {
                    Modifier
                }
            )
            .padding(horizontal = 5.dp, vertical = 2.dp)
    ) {
        Text(
            text = formatText,
            fontSize = 9.sp,
            lineHeight = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.35.sp,
            color = if (tokens.isEInk) tokens.textPrimary else Color.White.copy(alpha = 0.94f),
            maxLines = 1
        )
    }
}

private fun decodeSampledCover(file: File, targetWidthPx: Int): ImageBitmap? {
    if (!file.exists() || !file.isFile || file.length() <= 0L) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        val target = targetWidthPx.coerceAtLeast(120)
        while (bounds.outWidth / (sampleSize * 2) >= target) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = android.graphics.Bitmap.Config.RGB_565
        }
        BitmapFactory.decodeFile(file.absolutePath, decodeOpts)?.asImageBitmap()
    }.getOrNull()
}
