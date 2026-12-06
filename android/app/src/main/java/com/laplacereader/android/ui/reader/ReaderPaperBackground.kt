package com.laplacereader.android.ui.reader

import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.laplacereader.android.ui.common.parseHexColor
import com.laplacereader.core.model.BackgroundImageFit
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.ReadTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Built-in paper background textures matching macOS LaPlace Reader 1:1.
 */
data class BuiltinPaperTexture(
    val id: String,
    val displayName: String
)

val BUILTIN_READER_BACKGROUNDS: List<BuiltinPaperTexture> = listOf(
    BuiltinPaperTexture("", "无背景图"),
    BuiltinPaperTexture("builtin:warm_paper", "暖色纸纹"),
    BuiltinPaperTexture("builtin:linen_weave", "亚麻肌理"),
    BuiltinPaperTexture("builtin:parchment", "复古羊皮纸"),
    BuiltinPaperTexture("builtin:sage_mist", "青岚护眼"),
    BuiltinPaperTexture("builtin:night_grain", "静夜细纹")
)

private object ReaderBackgroundImageCache {
    private val cache = object : LruCache<String, ImageBitmap>(12 * 1024) {
        override fun sizeOf(key: String, value: ImageBitmap): Int {
            val bytes = value.width.toLong() * value.height.toLong() * 4L
            return max(1, (bytes / 1024L).toInt())
        }
    }

    fun get(key: String): ImageBitmap? = cache.get(key)
    fun put(key: String, bitmap: ImageBitmap) {
        cache.put(key, bitmap)
    }
}

fun resolveReaderPaperColor(
    theme: ReadTheme,
    eInkMode: Boolean,
    oledTrueDark: Boolean,
    isComicCanvas: Boolean = false
): Color {
    if (eInkMode) return Color.White
    if (isComicCanvas) {
        return if (oledTrueDark) Color.Black else Color(0xFF0F1013)
    }
    if (oledTrueDark && theme.isDark) return Color.Black
    return parseHexColor(
        theme.backgroundColorHex,
        fallback = if (theme.isDark) Color(0xFF1B1C20) else Color(0xFFF8F5EE)
    )
}

fun resolveReaderInkColor(
    theme: ReadTheme,
    eInkMode: Boolean,
    isComicCanvas: Boolean = false
): Color {
    if (eInkMode) return Color(0xFF111111)
    if (isComicCanvas) return Color(0xFFECEEF3)
    return parseHexColor(
        theme.textColorHex,
        fallback = if (theme.isDark) Color(0xFFD6D7DC) else Color(0xFF2B2926)
    )
}

/**
 * Full-bleed paper background filling 100% of the Reader screen (including behind transparent
 * status and navigation bars — zero top/bottom seams).
 */
@Composable
fun ReaderPaperBackground(
    theme: ReadTheme,
    style: BookStyle,
    eInkMode: Boolean,
    oledTrueDark: Boolean,
    modifier: Modifier = Modifier,
    isComicCanvas: Boolean = false
) {
    val basePaperColor = remember(theme, eInkMode, oledTrueDark, isComicCanvas) {
        resolveReaderPaperColor(theme, eInkMode, oledTrueDark, isComicCanvas)
    }

    val effectivePath = remember(style.bgimgPath, theme.backgroundImagePath) {
        style.bgimgPath.ifBlank { theme.backgroundImagePath }
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(basePaperColor)
            .clipToBounds()
    ) {
        if (!eInkMode && !isComicCanvas && effectivePath.isNotBlank()) {
            val opacity = style.bgimgOpacity.toFloat().coerceIn(0f, 1f)
            val blurDp = style.bgimgBlur.toFloat().coerceIn(0f, 32f)
            val useBlur = blurDp > 0.01f

            val layerModifier = Modifier
                .fillMaxSize()
                .then(
                    if (useBlur) {
                        Modifier
                            .oversizeBy(blurDp.dp * 2f)
                            .blur(blurDp.dp)
                    } else {
                        Modifier
                    }
                )
                .alpha(opacity)

            Box(modifier = layerModifier) {
                if (effectivePath.startsWith("builtin:")) {
                    BuiltinTextureCanvas(
                        textureId = effectivePath,
                        isDark = theme.isDark,
                        isThumb = false,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    CustomFileBackgroundImage(
                        imagePath = effectivePath,
                        fit = style.bgimgFit,
                        maxDimensionPx = 1800,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        }
    }
}

/**
 * 1:1 miniature preview of a built-in texture or custom background image for [ReaderStyleSheet].
 */
@Composable
fun BackgroundTexturePreviewThumb(
    id: String,
    imagePath: String? = null,
    isDark: Boolean = false,
    paperColor: Color = if (isDark) Color(0xFF1B1C20) else Color(0xFFF8F5EE),
    modifier: Modifier = Modifier
) {
    val targetPath = imagePath?.takeIf { it.isNotBlank() } ?: id
    Box(
        modifier = modifier
            .background(paperColor)
            .clipToBounds()
    ) {
        when {
            targetPath.isBlank() -> Unit
            targetPath.startsWith("builtin:") -> {
                BuiltinTextureCanvas(
                    textureId = targetPath,
                    isDark = isDark,
                    isThumb = true,
                    modifier = Modifier.fillMaxSize()
                )
            }
            else -> {
                CustomFileBackgroundImage(
                    imagePath = targetPath,
                    fit = BackgroundImageFit.COVER,
                    maxDimensionPx = 280,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
private fun BuiltinTextureCanvas(
    textureId: String,
    isDark: Boolean,
    isThumb: Boolean,
    modifier: Modifier = Modifier
) {
    when (textureId) {
        "builtin:warm_paper" -> {
            Box(
                modifier = modifier.background(
                    Brush.linearGradient(
                        colors = if (isDark) {
                            listOf(Color(0xFF28231D), Color(0xFF1D1915))
                        } else {
                            listOf(Color(0xFFFBF6EC), Color(0xFFF0E5D1))
                        },
                        start = Offset.Zero,
                        end = Offset(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
                    )
                )
            )
        }

        "builtin:linen_weave" -> {
            // Perfected linen weave texture: subtle base tint + unmistakably crisp pixel-aligned
            // primary horizontal threads every 5dp (4dp in thumb) + secondary mid-line + delicate warp grain.
            val tintColor = if (isDark) {
                Color(0xFF2A251F).copy(alpha = 0.35f)
            } else {
                Color(0xFFF4EEE3).copy(alpha = if (isThumb) 1f else 0.55f)
            }
            val primaryColor = if (isDark) {
                Color(0xFFE8DCC8).copy(alpha = 0.14f)
            } else {
                Color(0xFF7A5B3E).copy(alpha = 0.20f)
            }
            val secondaryColor = if (isDark) {
                Color(0xFFE8DCC8).copy(alpha = 0.05f)
            } else {
                Color(0xFF9C7C5B).copy(alpha = 0.08f)
            }
            val warpColor = if (isDark) {
                Color(0xFFE8DCC8).copy(alpha = 0.04f)
            } else {
                Color(0xFF7A5B3E).copy(alpha = 0.05f)
            }

            Canvas(modifier = modifier.background(tintColor)) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) return@Canvas

                val rowPitchPx = (if (isThumb) 4f else 5f) * density
                val midOffsetPx = rowPitchPx * 0.5f
                val warpPitchPx = (if (isThumb) 6f else 8f) * density
                val primaryStrokePx = max(1f, 1f * density)
                val fineStrokePx = max(0.75f, 0.5f * density)

                // 1. Delicate vertical warp grain
                var x = (if (isThumb) 3.5f else 4.5f) * density
                while (x < w) {
                    val alignedX = floor(x) + 0.5f
                    drawLine(
                        color = warpColor,
                        start = Offset(alignedX, 0f),
                        end = Offset(alignedX, h),
                        strokeWidth = fineStrokePx
                    )
                    x += warpPitchPx
                }

                // 2. Secondary mid-lines & primary horizontal linen weave threads
                var y = (if (isThumb) 2f else 2.5f) * density
                while (y < h) {
                    val alignedY = floor(y) + 0.5f
                    val midY = floor(alignedY + midOffsetPx) + 0.5f
                    if (midY < h) {
                        drawLine(
                            color = secondaryColor,
                            start = Offset(0f, midY),
                            end = Offset(w, midY),
                            strokeWidth = fineStrokePx
                        )
                    }
                    drawLine(
                        color = primaryColor,
                        start = Offset(0f, alignedY),
                        end = Offset(w, alignedY),
                        strokeWidth = primaryStrokePx
                    )
                    y += rowPitchPx
                }
            }
        }

        "builtin:parchment" -> {
            Canvas(modifier = modifier) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) return@Canvas
                val radius = max(w, h) * 0.78f
                val colors = if (isDark) {
                    listOf(Color(0xFF2D271E), Color(0xFF1D1812))
                } else {
                    listOf(Color(0xFFF6ECD5), Color(0xFFE3D1AE))
                }
                drawRect(
                    brush = Brush.radialGradient(
                        colors = colors,
                        center = Offset(w * 0.5f, h * 0.5f),
                        radius = radius.coerceAtLeast(1f)
                    )
                )
            }
        }

        "builtin:sage_mist" -> {
            Box(
                modifier = modifier.background(
                    Brush.verticalGradient(
                        colors = if (isDark) {
                            listOf(Color(0xFF1A251F), Color(0xFF131C17))
                        } else {
                            listOf(Color(0xFFEAF3EC), Color(0xFFD6E8DC))
                        }
                    )
                )
            )
        }

        "builtin:night_grain" -> {
            Canvas(modifier = modifier) {
                val w = size.width
                val h = size.height
                if (w <= 0f || h <= 0f) return@Canvas
                drawRect(
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF1A1D24), Color(0xFF101218)),
                        start = Offset.Zero,
                        end = Offset(w, h)
                    )
                )
                // Deterministic quiet grain speckles
                val speckleColor = Color.White.copy(alpha = 0.035f)
                val count = if (isThumb) 28 else 140
                var seed = 0x9E3779B97F4A7C15UL
                repeat(count) {
                    seed = seed * 6364136223846793005UL + 1442695040888963407UL
                    val fx = ((seed shr 33) and 0xFFFFUL).toFloat() / 65535f
                    seed = seed * 6364136223846793005UL + 1442695040888963407UL
                    val fy = ((seed shr 33) and 0xFFFFUL).toFloat() / 65535f
                    drawCircle(
                        color = speckleColor,
                        radius = 0.9f * density,
                        center = Offset(fx * w, fy * h)
                    )
                }
            }
        }
    }
}

@Composable
private fun CustomFileBackgroundImage(
    imagePath: String,
    fit: BackgroundImageFit,
    maxDimensionPx: Int,
    modifier: Modifier = Modifier
) {
    val cacheKey = remember(imagePath, maxDimensionPx) { "$imagePath@$maxDimensionPx" }
    var imageBitmap by remember(cacheKey) { mutableStateOf(ReaderBackgroundImageCache.get(cacheKey)) }

    LaunchedEffect(cacheKey) {
        if (imageBitmap != null) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            decodeSampledFileImage(File(imagePath), maxDimensionPx)
        }
        if (loaded != null) {
            ReaderBackgroundImageCache.put(cacheKey, loaded)
            imageBitmap = loaded
        }
    }

    val bmp = imageBitmap
    if (bmp != null) {
        Image(
            bitmap = bmp,
            contentDescription = null,
            contentScale = if (fit == BackgroundImageFit.STRETCH) {
                ContentScale.FillBounds
            } else {
                ContentScale.Crop
            },
            modifier = modifier
        )
    }
}

private fun decodeSampledFileImage(file: File, maxDimensionPx: Int): ImageBitmap? {
    if (!file.exists() || !file.isFile) return null
    return runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        while (bounds.outWidth / sampleSize > maxDimensionPx || bounds.outHeight / sampleSize > maxDimensionPx) {
            sampleSize *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
        }
        BitmapFactory.decodeFile(file.absolutePath, opts)?.asImageBitmap()
    }.getOrNull()
}

/**
 * Expands a composable outward by [extra] on all four sides without pushing siblings,
 * preventing blur kernels from bleeding transparent/white edges into the viewport.
 */
private fun Modifier.oversizeBy(extra: Dp): Modifier = layout { measurable, constraints ->
    val extraPx = extra.roundToPx().coerceAtLeast(0)
    val targetW = if (constraints.hasBoundedWidth) constraints.maxWidth + extraPx * 2 else constraints.maxWidth
    val targetH = if (constraints.hasBoundedHeight) constraints.maxHeight + extraPx * 2 else constraints.maxHeight
    val childConstraints = constraints.copy(
        minWidth = if (constraints.hasBoundedWidth) targetW else constraints.minWidth,
        maxWidth = targetW,
        minHeight = if (constraints.hasBoundedHeight) targetH else constraints.minHeight,
        maxHeight = targetH
    )
    val placeable = measurable.measure(childConstraints)
    layout(
        width = constraints.maxWidth.coerceAtMost(placeable.width),
        height = constraints.maxHeight.coerceAtMost(placeable.height)
    ) {
        placeable.placeRelative(-extraPx, -extraPx)
    }
}
