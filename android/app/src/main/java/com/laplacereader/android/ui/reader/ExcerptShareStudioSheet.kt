package com.laplacereader.android.ui.reader

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas as ComposeCanvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.ui.common.parseHexColor
import com.laplacereader.core.model.ExcerptShareTemplate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Curated excerpt share paper themes.
 */
data class ExcerptShareColorPreset(
    val id: String,
    val name: String,
    val bgHex: String,
    val textHex: String,
    val secondaryHex: String,
    val accentHex: String,
    val isDark: Boolean
)

private val EXCERPT_COLOR_PRESETS: List<ExcerptShareColorPreset> = listOf(
    ExcerptShareColorPreset("warm_paper", "纸张", "#F4EBDB", "#3B2E20", "#6E5D4F", "#B56A3A", false),
    ExcerptShareColorPreset("midnight_slate", "夜蓝", "#1E2430", "#E6E9EF", "#9DA8B8", "#88C0D0", true),
    ExcerptShareColorPreset("celadon_jade", "青瓷", "#DCEBE0", "#1F3327", "#4E6E5B", "#2E7D5B", false),
    ExcerptShareColorPreset("obsidian_gold", "墨金", "#17171A", "#E9D9A8", "#A89B82", "#D4AF6A", true),
    ExcerptShareColorPreset("pure_minimal", "素白", "#FFFFFF", "#1A1A1D", "#63636B", "#3A6EA5", false),
    ExcerptShareColorPreset("rose_parchment", "绯霞", "#F7ECEC", "#382226", "#7A545B", "#B35264", false)
)

/**
 * Minimal v2 Excerpt Share Studio Bottom Sheet matching `03-reader.html` (`state=share`):
 * - Fixed live rendered card preview on top
 * - 4 visual template thumbnails (`CLASSIC` / `MINIMAL_QUOTE` / `ELEGANT_VERTICAL_HEADER` / `FULL_VERTICAL_CJK`)
 * - 6 circular paper color dots (no text clutter)
 * - Clean `保存` & `分享` pill buttons
 */
@Composable
fun ExcerptShareStudioSheet(
    payload: ShareExcerptPayload,
    initialTemplate: ExcerptShareTemplate = ExcerptShareTemplate.CLASSIC,
    initialColorIndex: Int = 0,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val context = LocalContext.current
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    var template by remember { mutableStateOf(initialTemplate) }
    var colorIndex by remember { mutableIntStateOf(initialColorIndex.coerceIn(0, EXCERPT_COLOR_PRESETS.lastIndex)) }

    val activePreset = EXCERPT_COLOR_PRESETS[colorIndex]
    var previewBitmap by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(payload, template, activePreset) {
        previewBitmap = withContext(Dispatchers.Default) {
            renderExcerptShareBitmap(
                payload = payload,
                template = template,
                preset = activePreset,
                showAuthor = true,
                showNote = !payload.readerNote.isNullOrBlank(),
                showBranding = true,
                useSerif = true
            )
        }
    }

    LaPlaceModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Fixed card preview on top (1:1 identical to exported PNG)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 330.dp),
                contentAlignment = Alignment.Center
            ) {
                val bmp = previewBitmap
                if (bmp != null) {
                    val ratio = (bmp.width.toFloat() / max(1, bmp.height).toFloat()).coerceIn(0.55f, 1.35f)
                    val cardShape = RoundedCornerShape(16.dp)
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "摘录卡片",
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .heightIn(max = 320.dp)
                            .aspectRatio(ratio)
                            .then(
                                if (tokens.isEInk) {
                                    Modifier
                                        .clip(cardShape)
                                        .border(1.25.dp, tokens.hairline, cardShape)
                                } else {
                                    Modifier
                                        .shadow(
                                            elevation = 10.dp,
                                            shape = cardShape,
                                            ambientColor = Color.Black.copy(alpha = 0.20f),
                                            spotColor = Color.Black.copy(alpha = 0.20f)
                                        )
                                        .clip(cardShape)
                                }
                            )
                    )
                } else {
                    CircularProgressIndicator(
                        color = tokens.accent,
                        strokeWidth = 2.5.dp,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(20.dp))

            // 4 visual template thumbnails (no text labels!)
            val activeBg = parseHexColor(activePreset.bgHex)
            val activeFg = parseHexColor(activePreset.textHex)
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ExcerptShareTemplate.entries.forEach { tpl ->
                    val isSelected = tpl == template
                    val thumbShape = RoundedCornerShape(8.dp)
                    Box(
                        modifier = Modifier
                            .size(width = 58.dp, height = 74.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .then(
                                if (isSelected) {
                                    Modifier.border(2.dp, tokens.accent, RoundedCornerShape(11.dp))
                                } else {
                                    Modifier
                                }
                            )
                            .clickable { template = tpl }
                            .padding(3.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(thumbShape)
                                .background(activeBg)
                                .border(
                                    width = if (tokens.isEInk) 1.25.dp else 1.dp,
                                    color = if (tokens.isEInk) tokens.hairline else Color.Black.copy(alpha = 0.12f),
                                    shape = thumbShape
                                )
                        ) {
                            TemplateThumbnailGlyph(
                                template = tpl,
                                inkColor = activeFg.copy(alpha = 0.62f),
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            // 6 circular paper color dots (no text labels!)
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                EXCERPT_COLOR_PRESETS.forEachIndexed { idx, preset ->
                    val isSelected = idx == colorIndex
                    val bg = parseHexColor(preset.bgHex)
                    val checkTint = parseHexColor(preset.textHex)
                    val dotBorder = if (preset.isDark) {
                        Color.White.copy(alpha = 0.20f)
                    } else {
                        Color.Black.copy(alpha = 0.14f)
                    }
                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .then(
                                if (isSelected) {
                                    Modifier.border(2.dp, tokens.accent, CircleShape)
                                } else {
                                    Modifier
                                }
                            )
                            .clickable { colorIndex = idx }
                            .padding(3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                                .background(bg)
                                .border(1.dp, dotBorder, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = preset.name,
                                    tint = checkTint,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(22.dp))

            // Primary actions: 「保存」 (tonal) + 「分享」 (filled)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FilledTonalButton(
                    onClick = {
                        val bmp = previewBitmap ?: return@FilledTonalButton
                        scope.launch {
                            val ok = saveBitmapToGallery(
                                context,
                                bmp,
                                "laplace_excerpt_${System.currentTimeMillis()}.png"
                            )
                            if (ok) toast.success("已保存到相册")
                            else toast.error("保存失败")
                        }
                    },
                    shape = CircleShape,
                    border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                    colors = ButtonDefaults.filledTonalButtonColors(
                        containerColor = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = if (tokens.isEInk) tokens.textPrimary else MaterialTheme.colorScheme.onSecondaryContainer
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("保存", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
                }

                Button(
                    onClick = {
                        val bmp = previewBitmap ?: return@Button
                        scope.launch {
                            val ok = shareBitmapViaFileProvider(
                                context = context,
                                bitmap = bmp,
                                fileName = "laplace_excerpt_card.png",
                                chooserTitle = "分享"
                            )
                            if (!ok) toast.error("分享失败")
                        }
                    },
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.onAccent
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                ) {
                    Icon(Icons.Rounded.Share, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("分享", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
                }
            }
        }
    }
}

@Composable
private fun TemplateThumbnailGlyph(
    template: ExcerptShareTemplate,
    inkColor: Color,
    modifier: Modifier = Modifier
) {
    ComposeCanvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val bar = 2.6.dp.toPx()
        val r = CornerRadius(bar * 0.5f, bar * 0.5f)
        when (template) {
            ExcerptShareTemplate.CLASSIC -> {
                drawRoundRect(inkColor, Offset(w * 0.18f, h * 0.30f), Size(w * 0.64f, bar), r)
                drawRoundRect(inkColor, Offset(w * 0.18f, h * 0.44f), Size(w * 0.48f, bar), r)
                drawRoundRect(inkColor.copy(alpha = 0.45f), Offset(w * 0.42f, h * 0.72f), Size(w * 0.40f, bar * 0.8f), r)
            }

            ExcerptShareTemplate.MINIMAL_QUOTE -> {
                drawCircle(inkColor, radius = bar * 0.9f, center = Offset(w * 0.5f, h * 0.24f))
                drawRoundRect(inkColor, Offset(w * 0.22f, h * 0.42f), Size(w * 0.56f, bar), r)
                drawRoundRect(inkColor, Offset(w * 0.28f, h * 0.56f), Size(w * 0.44f, bar), r)
            }

            ExcerptShareTemplate.ELEGANT_VERTICAL_HEADER -> {
                drawRoundRect(inkColor, Offset(w * 0.16f, h * 0.32f), Size(w * 0.46f, bar), r)
                drawRoundRect(inkColor, Offset(w * 0.16f, h * 0.46f), Size(w * 0.38f, bar), r)
                drawRoundRect(inkColor.copy(alpha = 0.5f), Offset(w * 0.74f, h * 0.20f), Size(bar, h * 0.56f), r)
            }

            ExcerptShareTemplate.FULL_VERTICAL_CJK -> {
                drawRoundRect(inkColor, Offset(w * 0.70f, h * 0.20f), Size(bar, h * 0.56f), r)
                drawRoundRect(inkColor, Offset(w * 0.50f, h * 0.20f), Size(bar, h * 0.48f), r)
                drawRoundRect(inkColor.copy(alpha = 0.5f), Offset(w * 0.28f, h * 0.28f), Size(bar, h * 0.42f), r)
            }
        }
    }
}

// MARK: - High-DPI Native Canvas Renderer for All 4 Share Templates

internal fun renderExcerptShareBitmap(
    payload: ShareExcerptPayload,
    template: ExcerptShareTemplate,
    preset: ExcerptShareColorPreset,
    showAuthor: Boolean,
    showNote: Boolean,
    showBranding: Boolean,
    useSerif: Boolean
): Bitmap {
    val width = 1080
    val bgArgb = parseHexColor(preset.bgHex).toArgb()
    val textArgb = parseHexColor(preset.textHex).toArgb()
    val secondaryArgb = parseHexColor(preset.secondaryHex).toArgb()
    val accentArgb = parseHexColor(preset.accentHex).toArgb()

    val baseFamily = if (useSerif) Typeface.SERIF else Typeface.SANS_SERIF
    val regularFace = Typeface.create(baseFamily, Typeface.NORMAL)
    val boldFace = Typeface.create(baseFamily, Typeface.BOLD)

    val excerpt = payload.excerpt.trim().ifEmpty { "……" }
    val bookTitle = "《${payload.bookTitle.ifBlank { "无题" }}》"
    val byline = if (showAuthor) {
        listOf(payload.author, payload.chapter).filter { it.isNotBlank() }.joinToString(" · ")
    } else ""
    val noteText = if (showNote) payload.readerNote?.trim()?.takeIf { it.isNotEmpty() } else null

    return when (template) {
        ExcerptShareTemplate.CLASSIC -> drawClassicCard(
            width, excerpt, bookTitle, byline, noteText, showBranding,
            bgArgb, textArgb, secondaryArgb, accentArgb, preset.isDark, regularFace, boldFace
        )
        ExcerptShareTemplate.MINIMAL_QUOTE -> drawMinimalQuoteCard(
            width, excerpt, bookTitle, byline, noteText, showBranding,
            bgArgb, textArgb, secondaryArgb, accentArgb, preset.isDark, regularFace, boldFace
        )
        ExcerptShareTemplate.ELEGANT_VERTICAL_HEADER -> drawElegantVerticalHeaderCard(
            width, excerpt, bookTitle, payload.author, payload.chapter, noteText, showAuthor, showBranding,
            bgArgb, textArgb, secondaryArgb, accentArgb, preset.isDark, regularFace, boldFace
        )
        ExcerptShareTemplate.FULL_VERTICAL_CJK -> drawFullVerticalCjkCard(
            width, excerpt, bookTitle, byline, noteText, showBranding,
            bgArgb, textArgb, secondaryArgb, accentArgb, preset.isDark, regularFace, boldFace
        )
    }
}

private fun drawCardBackdrop(canvas: Canvas, width: Int, height: Int, bgArgb: Int, textArgb: Int, isDark: Boolean) {
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    paint.color = bgArgb
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)

    val topLight = if (isDark) 0x0CFFFFFF else 0x55FFFFFF
    val bottomShade = if (isDark) 0x24000000 else (0x0C000000 or (textArgb and 0x00FFFFFF))
    paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), intArrayOf(topLight, 0x00000000, bottomShade), null, Shader.TileMode.CLAMP)
    canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    paint.shader = null

    val grainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = if (isDark) 0x0BFFFFFF else (0x0A000000 or (textArgb and 0x00FFFFFF))
    }
    var seed = 0x517CC1B727220A95UL
    val count = min(1400, (width * height) / 1100)
    repeat(count) {
        seed = seed * 6364136223846793005UL + 1442695040888963407UL
        val x = ((seed shr 33) and 0xFFFFUL).toFloat() / 65535f * width
        seed = seed * 6364136223846793005UL + 1442695040888963407UL
        val y = ((seed shr 33) and 0xFFFFUL).toFloat() / 65535f * height
        canvas.drawCircle(x, y, 1.4f, grainPaint)
    }

    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = if (isDark) 0x22FFFFFF else (0x18000000 or (textArgb and 0x00FFFFFF))
    }
    canvas.drawRoundRect(RectF(20f, 20f, width - 20f, height - 20f), 28f, 28f, borderPaint)
}

private fun adaptiveBodyFontSize(excerpt: String, basePx: Float): Float {
    val len = excerpt.length
    val step = when {
        len < 70 -> 0
        len < 140 -> 1
        len < 240 -> 2
        len < 380 -> 3
        len < 560 -> 4
        else -> 5
    }
    return max(30f, basePx - step * 3.5f)
}

private fun buildShareStaticLayout(
    text: String,
    textSizePx: Float,
    colorArgb: Int,
    typeface: Typeface,
    widthPx: Int,
    align: Layout.Alignment = Layout.Alignment.ALIGN_NORMAL,
    lineMult: Float = 1.65f,
    letterSpacing: Float = 0.03f
): StaticLayout {
    val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        this.textSize = textSizePx
        this.color = colorArgb
        this.typeface = typeface
        this.letterSpacing = letterSpacing
    }
    return StaticLayout.Builder
        .obtain(text, 0, text.length, tp, max(100, widthPx))
        .setAlignment(align)
        .setLineSpacing(0f, lineMult)
        .setIncludePad(false)
        .build()
}

private fun drawClassicCard(
    width: Int,
    excerpt: String,
    bookTitle: String,
    byline: String,
    noteText: String?,
    showBranding: Boolean,
    bgArgb: Int,
    textArgb: Int,
    secondaryArgb: Int,
    accentArgb: Int,
    isDark: Boolean,
    regularFace: Typeface,
    boldFace: Typeface
): Bitmap {
    val padH = 92
    val contentW = width - padH * 2
    val bodySize = adaptiveBodyFontSize(excerpt, 46f)
    val bodyLayout = buildShareStaticLayout(excerpt, bodySize, textArgb, regularFace, contentW)
    val noteLayout = noteText?.let {
        buildShareStaticLayout(it, 32f, secondaryArgb, regularFace, contentW - 64, lineMult = 1.55f)
    }

    val headerH = 110
    val noteBlockH = if (noteLayout != null) noteLayout.height + 110 else 0
    val footerH = 190
    val totalHeight = max(720, 96 + headerH + bodyLayout.height + noteBlockH + footerH + 80)

    val bitmap = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawCardBackdrop(canvas, width, totalHeight, bgArgb, textArgb, isDark)

    var y = 96f
    val quotePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = boldFace
        textSize = 118f
        color = accentArgb
    }
    canvas.drawText("\u201C", padH.toFloat(), y + 86f, quotePaint)

    val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (0x88000000.toInt() or (accentArgb and 0x00FFFFFF))
        strokeWidth = 2.5f
    }
    canvas.drawLine(padH + 84f, y + 34f, width - padH - 120f, y + 34f, linePaint)

    val tagPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = regularFace
        textSize = 26f
        color = secondaryArgb
        letterSpacing = 0.25f
        textAlign = Paint.Align.RIGHT
    }
    canvas.drawText("摘 录", (width - padH).toFloat(), y + 44f, tagPaint)

    y += headerH
    canvas.save()
    canvas.translate(padH.toFloat(), y)
    bodyLayout.draw(canvas)
    canvas.restore()
    y += bodyLayout.height

    if (noteLayout != null) {
        y += 48f
        val boxRect = RectF(padH.toFloat(), y, (width - padH).toFloat(), y + noteLayout.height + 76f)
        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = ((if (isDark) 0x22 else 0x16) shl 24) or (accentArgb and 0x00FFFFFF)
        }
        canvas.drawRoundRect(boxRect, 22f, 22f, fillPaint)
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentArgb }
        canvas.drawRoundRect(RectF(boxRect.left, boxRect.top + 16f, boxRect.left + 7f, boxRect.bottom - 16f), 4f, 4f, barPaint)

        val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = boldFace
            textSize = 24f
            color = accentArgb
            letterSpacing = 0.1f
        }
        canvas.drawText("阅读想法", boxRect.left + 36f, boxRect.top + 42f, labelPaint)

        canvas.save()
        canvas.translate(boxRect.left + 36f, boxRect.top + 60f)
        noteLayout.draw(canvas)
        canvas.restore()
        y = boxRect.bottom
    }

    val footerY = totalHeight - 196f
    drawOrnamentDivider(canvas, padH.toFloat(), (width - padH).toFloat(), footerY, textArgb, accentArgb)

    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = boldFace
        textSize = 34f
        color = textArgb
    }
    canvas.drawText(bookTitle, padH.toFloat(), footerY + 68f, titlePaint)

    if (byline.isNotBlank()) {
        val byPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = regularFace
            textSize = 26f
            color = secondaryArgb
        }
        canvas.drawText(byline.take(40), padH.toFloat(), footerY + 112f, byPaint)
    }

    if (showBranding) {
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = regularFace
            textSize = 24f
            color = secondaryArgb
            textAlign = Paint.Align.RIGHT
            letterSpacing = 0.08f
        }
        canvas.drawText("LaPlace Reader", (width - padH).toFloat(), footerY + 110f, brandPaint)
    }

    return bitmap
}

private fun drawMinimalQuoteCard(
    width: Int,
    excerpt: String,
    bookTitle: String,
    byline: String,
    noteText: String?,
    showBranding: Boolean,
    bgArgb: Int,
    textArgb: Int,
    secondaryArgb: Int,
    accentArgb: Int,
    isDark: Boolean,
    regularFace: Typeface,
    boldFace: Typeface
): Bitmap {
    val padH = 112
    val contentW = width - padH * 2
    val bodySize = adaptiveBodyFontSize(excerpt, 48f)
    val bodyLayout = buildShareStaticLayout(excerpt, bodySize, textArgb, regularFace, contentW, align = Layout.Alignment.ALIGN_CENTER)
    val noteLayout = noteText?.let {
        buildShareStaticLayout(it, 31f, secondaryArgb, regularFace, contentW - 40, align = Layout.Alignment.ALIGN_CENTER, lineMult = 1.55f)
    }

    val noteH = if (noteLayout != null) noteLayout.height + 92 else 0
    val totalHeight = max(780, 230 + bodyLayout.height + noteH + 250)

    val bitmap = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawCardBackdrop(canvas, width, totalHeight, bgArgb, textArgb, isDark)

    val cx = width * 0.5f
    val quotePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = boldFace
        textSize = 172f
        color = accentArgb
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText("\u201C", cx, 210f, quotePaint)

    var y = 230f
    canvas.save()
    canvas.translate(padH.toFloat(), y)
    bodyLayout.draw(canvas)
    canvas.restore()
    y += bodyLayout.height

    if (noteLayout != null) {
        y += 56f
        val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = boldFace
            textSize = 24f
            color = accentArgb
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.14f
        }
        canvas.drawText("— 阅读想法 —", cx, y, lblPaint)
        canvas.save()
        canvas.translate((padH + 20).toFloat(), y + 24f)
        noteLayout.draw(canvas)
        canvas.restore()
    }

    val divY = totalHeight - 210f
    drawOrnamentDivider(canvas, cx - 140f, cx + 140f, divY, textArgb, accentArgb)

    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = boldFace
        textSize = 33f
        color = textArgb
        textAlign = Paint.Align.CENTER
    }
    canvas.drawText(bookTitle, cx, divY + 58f, titlePaint)

    if (byline.isNotBlank()) {
        val byPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = regularFace
            textSize = 25f
            color = secondaryArgb
            textAlign = Paint.Align.CENTER
        }
        canvas.drawText(byline.take(44), cx, divY + 98f, byPaint)
    }

    if (showBranding) {
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = regularFace
            textSize = 23f
            color = secondaryArgb
            textAlign = Paint.Align.CENTER
            letterSpacing = 0.08f
        }
        canvas.drawText("LaPlace Reader", cx, totalHeight - 54f, brandPaint)
    }

    return bitmap
}

private fun drawElegantVerticalHeaderCard(
    width: Int,
    excerpt: String,
    bookTitle: String,
    author: String,
    chapter: String,
    noteText: String?,
    showAuthor: Boolean,
    showBranding: Boolean,
    bgArgb: Int,
    textArgb: Int,
    secondaryArgb: Int,
    accentArgb: Int,
    isDark: Boolean,
    regularFace: Typeface,
    boldFace: Typeface
): Bitmap {
    val leftPad = 84
    val rightColW = 190
    val contentW = width - leftPad - rightColW - 60
    val bodySize = adaptiveBodyFontSize(excerpt, 44f)
    val bodyLayout = buildShareStaticLayout(excerpt, bodySize, textArgb, regularFace, contentW)
    val noteLayout = noteText?.let {
        buildShareStaticLayout(it, 30f, secondaryArgb, regularFace, contentW - 36, lineMult = 1.55f)
    }

    val titleVerticalH = (bookTitle.length * 44) + 260
    val leftContentH = 160 + bodyLayout.height + (if (noteLayout != null) noteLayout.height + 100 else 0) + 120
    val totalHeight = max(840, max(titleVerticalH, leftContentH))

    val bitmap = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawCardBackdrop(canvas, width, totalHeight, bgArgb, textArgb, isDark)

    val chapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = regularFace
        textSize = 26f
        color = secondaryArgb
        letterSpacing = 0.14f
    }
    canvas.drawText(chapter.ifBlank { "摘录" }.take(24), leftPad.toFloat(), 116f, chapPaint)

    var y = 164f
    canvas.save()
    canvas.translate(leftPad.toFloat(), y)
    bodyLayout.draw(canvas)
    canvas.restore()
    y += bodyLayout.height

    if (noteLayout != null) {
        y += 44f
        val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentArgb }
        canvas.drawRoundRect(RectF(leftPad.toFloat(), y, leftPad + 6f, y + noteLayout.height + 14f), 3f, 3f, barPaint)
        canvas.save()
        canvas.translate((leftPad + 28).toFloat(), y + 6f)
        noteLayout.draw(canvas)
        canvas.restore()
    }

    if (showBranding) {
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = regularFace
            textSize = 23f
            color = secondaryArgb
        }
        canvas.drawText("LaPlace Reader", leftPad.toFloat(), totalHeight - 66f, brandPaint)
    }

    val divX = width - rightColW - 24f
    val divPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (0x3A000000 or (accentArgb and 0x00FFFFFF))
        strokeWidth = 2f
    }
    canvas.drawLine(divX, 92f, divX, totalHeight - 92f, divPaint)

    val titleX = width - rightColW * 0.45f
    val vTitlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = boldFace
        textSize = 36f
        color = textArgb
        textAlign = Paint.Align.CENTER
    }
    var ty = 132f
    for (ch in bookTitle.take(14)) {
        val mapped = VerticalCJKHelper.punctuationMap[ch] ?: ch
        canvas.drawText(mapped.toString(), titleX, ty, vTitlePaint)
        ty += 46f
    }

    if (showAuthor && author.isNotBlank()) {
        val authorX = divX + 52f
        val vAuthorPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = regularFace
            textSize = 26f
            color = secondaryArgb
            textAlign = Paint.Align.CENTER
        }
        var ay = 160f
        for (ch in author.take(12)) {
            canvas.drawText(ch.toString(), authorX, ay, vAuthorPaint)
            ay += 34f
        }
    }

    drawVermilionSeal(canvas, titleX, totalHeight - 110f, 62f, "阅", boldFace)

    return bitmap
}

private fun drawFullVerticalCjkCard(
    width: Int,
    excerpt: String,
    bookTitle: String,
    byline: String,
    noteText: String?,
    showBranding: Boolean,
    bgArgb: Int,
    textArgb: Int,
    secondaryArgb: Int,
    accentArgb: Int,
    isDark: Boolean,
    regularFace: Typeface,
    boldFace: Typeface
): Bitmap {
    val cleanLines = excerpt.lines().map { it.trim() }.filter { it.isNotEmpty() }
    val perCol = 16
    val cols = mutableListOf<List<Char>>()
    for (line in cleanLines) {
        var cur = mutableListOf<Char>()
        for (ch in line) {
            if (cur.size >= perCol && !VerticalCJKHelper.noLineStart.contains(ch)) {
                cols.add(cur)
                cur = mutableListOf()
            }
            cur.add(VerticalCJKHelper.punctuationMap[ch] ?: ch)
        }
        if (cur.isNotEmpty()) cols.add(cur)
    }
    if (cols.isEmpty()) cols.add(listOf('…'))

    val glyphSize = when {
        cols.size <= 7 -> 44f
        cols.size <= 11 -> 38f
        else -> 32f
    }
    val cellH = glyphSize * 1.32f
    val colPitch = glyphSize * 1.65f
    val maxRows = cols.maxOfOrNull { it.size }?.coerceAtLeast(8) ?: 12

    val bodyBlockH = (maxRows * cellH).roundToInt()
    val totalHeight = max(920, 200 + bodyBlockH + 220)
    val bitmap = Bitmap.createBitmap(width, totalHeight, Bitmap.Config.ARGB_8888)
    val canvas = Canvas(bitmap)
    drawCardBackdrop(canvas, width, totalHeight, bgArgb, textArgb, isDark)

    val vPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = regularFace
        textSize = glyphSize
        color = textArgb
        textAlign = Paint.Align.CENTER
    }
    val maxDrawableCols = max(1, ((width - 260f) / colPitch).toInt())
    val visibleCols = cols.take(maxDrawableCols)
    val startRightX = width - 110f
    val startTopY = 160f

    for ((cIdx, col) in visibleCols.withIndex()) {
        val cx = startRightX - cIdx * colPitch
        for ((rIdx, ch) in col.withIndex()) {
            val cy = startTopY + rIdx * cellH
            canvas.drawText(ch.toString(), cx, cy, vPaint)
        }
    }

    val leftX = 114f
    val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = boldFace
        textSize = 30f
        color = secondaryArgb
        textAlign = Paint.Align.CENTER
    }
    val colophon = buildString {
        append(bookTitle)
        if (byline.isNotBlank()) append(" ").append(byline.take(10))
    }
    var cy = totalHeight - 160f - min(14, colophon.length) * 36f
    cy = max(160f, cy)
    for (ch in colophon.take(16)) {
        val mapped = VerticalCJKHelper.punctuationMap[ch] ?: ch
        canvas.drawText(mapped.toString(), leftX, cy, titlePaint)
        cy += 36f
    }

    drawVermilionSeal(canvas, leftX, totalHeight - 112f, 58f, "摘", boldFace)

    if (!noteText.isNullOrBlank()) {
        val notePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = regularFace
            textSize = 24f
            color = secondaryArgb
        }
        canvas.drawText("想法：${noteText.replace('\n', ' ').take(34)}", 190f, totalHeight - 108f, notePaint)
    }

    if (showBranding) {
        val brandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = regularFace
            textSize = 22f
            color = secondaryArgb
            textAlign = Paint.Align.RIGHT
        }
        canvas.drawText("LaPlace Reader", (width - 84).toFloat(), totalHeight - 56f, brandPaint)
    }

    return bitmap
}

private fun drawOrnamentDivider(
    canvas: Canvas,
    leftX: Float,
    rightX: Float,
    y: Float,
    textArgb: Int,
    accentArgb: Int
) {
    val cx = (leftX + rightX) * 0.5f
    val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = (0x36000000 or (textArgb and 0x00FFFFFF))
        strokeWidth = 2f
    }
    canvas.drawLine(leftX, y, cx - 18f, y, linePaint)
    canvas.drawLine(cx + 18f, y, rightX, y, linePaint)

    val diamondPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentArgb }
    canvas.save()
    canvas.rotate(45f, cx, y)
    canvas.drawRect(cx - 6f, y - 6f, cx + 6f, y + 6f, diamondPaint)
    canvas.restore()
}

private fun drawVermilionSeal(
    canvas: Canvas,
    cx: Float,
    cy: Float,
    size: Float,
    glyph: String,
    boldFace: Typeface
) {
    val half = size * 0.5f
    canvas.save()
    canvas.rotate(-3f, cx, cy)
    val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xEEB8312A.toInt() }
    canvas.drawRoundRect(RectF(cx - half, cy - half, cx + half, cy + half), size * 0.14f, size * 0.14f, bgPaint)

    val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f
        color = 0x99FBF4E6.toInt()
    }
    val inset = size * 0.09f
    canvas.drawRoundRect(
        RectF(cx - half + inset, cy - half + inset, cx + half - inset, cy + half - inset),
        size * 0.10f,
        size * 0.10f,
        borderPaint
    )

    val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = boldFace
        textSize = size * 0.54f
        color = 0xFFFBF4E6.toInt()
        textAlign = Paint.Align.CENTER
    }
    val fm = textPaint.fontMetrics
    val textY = cy - (fm.ascent + fm.descent) * 0.5f
    canvas.drawText(glyph, cx, textY, textPaint)
    canvas.restore()
}
