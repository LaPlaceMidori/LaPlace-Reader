package com.laplacereader.android.ui.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.tabular

/**
 * Pure testable tick-filtering helper preserved for contract tests:
 * - Returns an empty list whenever `ticks.size > MAX_DISPLAYED_TICKS` (36) so long novels
 *   NEVER display cluttered barcode ticks.
 * - Filters ticks closer than `MIN_TICK_SPACING_DP` (12dp) on shorter books.
 */
object ReaderProgressScrubberHelper {
    const val MAX_DISPLAYED_TICKS: Int = 36
    const val MIN_TICK_SPACING_DP: Float = 12f

    fun visibleTickFractions(
        ticks: List<Double>,
        trackWidthPx: Float,
        density: Float = 1f
    ): List<Double> {
        if (ticks.size > MAX_DISPLAYED_TICKS || trackWidthPx <= 0f) return emptyList()
        val minSpacingPx = MIN_TICK_SPACING_DP * density.coerceAtLeast(0.5f)
        val sorted = ticks.sorted()
        val result = ArrayList<Double>(sorted.size)
        var lastX: Float? = null
        for (tick in sorted) {
            if (tick <= 0.015 || tick >= 0.985) continue
            val x = trackWidthPx * tick.toFloat()
            val prev = lastX
            if (prev != null && x - prev < minSpacingPx) continue
            result.add(tick)
            lastX = x
        }
        return result
    }
}

/**
 * Silent v2 floating preview bubble shown above the bottom menu panel while dragging the progress
 * slider, or a subtle jump-back 「撤销」 pill right after a chapter/progress jump.
 */
@Composable
fun ReaderProgressFloatingPill(
    draggingFraction: Float?,
    previewLabel: (Double) -> String,
    canUndoJump: Boolean,
    onUndoJump: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val enterAnim = if (tokens.reduceMotion) fadeIn(snap()) else fadeIn(tween(120))
    val exitAnim = if (tokens.reduceMotion) fadeOut(snap()) else fadeOut(tween(120))

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        // Floating chapter + percent preview pill while dragging
        AnimatedVisibility(
            visible = draggingFraction != null,
            enter = enterAnim,
            exit = exitAnim
        ) {
            val frac = (draggingFraction ?: 0f).toDouble().coerceIn(0.0, 1.0)
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.inverseSurface,
                contentColor = if (tokens.isEInk) tokens.textPrimary else MaterialTheme.colorScheme.inverseOnSurface,
                border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                tonalElevation = 0.dp,
                shadowElevation = if (tokens.isEInk) 0.dp else 4.dp
            ) {
                Text(
                    text = previewLabel(frac),
                    style = MaterialTheme.typography.labelLarge.tabular().copy(fontWeight = FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .widthIn(max = 300.dp)
                        .padding(horizontal = 14.dp, vertical = 7.dp)
                )
            }
        }

        // Subtle jump-back 「撤销」 action pill when not dragging
        AnimatedVisibility(
            visible = draggingFraction == null && canUndoJump,
            enter = enterAnim,
            exit = exitAnim
        ) {
            Surface(
                onClick = onUndoJump,
                shape = CircleShape,
                color = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerHigh,
                contentColor = tokens.accent,
                border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                tonalElevation = 0.dp,
                shadowElevation = if (tokens.isEInk) 0.dp else 3.dp
            ) {
                Row(
                    modifier = Modifier
                        .heightIn(min = 38.dp)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.Undo,
                        contentDescription = null,
                        tint = tokens.accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "撤销",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = tokens.accent
                    )
                }
            }
        }
    }
}

/**
 * Clean tickless progress scrubber row inside the Reader bottom chrome panel:
 * `[SkipPrevious 48dp] — [Tickless M3 Slider (steps = 0)] — [SkipNext 48dp]`
 *
 * Emits live drag state via [onDraggingFractionChanged] so [ReaderProgressFloatingPill] can
 * float cleanly above the bottom menu panel without clipping.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderProgressScrubber(
    progress: Double,
    stepNoun: String,
    onSeek: (Double) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onDraggingFractionChanged: (Float?) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    var dragFraction by remember { mutableStateOf<Float?>(null) }
    val shownFraction = (dragFraction ?: progress.toFloat()).coerceIn(0f, 1f)

    val updatedOnSeek by rememberUpdatedState(onSeek)
    val updatedOnDragging by rememberUpdatedState(onDraggingFractionChanged)

    val sliderColors = SliderDefaults.colors(
        thumbColor = tokens.accent,
        activeTrackColor = tokens.accent,
        inactiveTrackColor = if (tokens.isEInk) {
            tokens.hairline.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        activeTickColor = Color.Transparent,
        inactiveTickColor = Color.Transparent
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconButton(
                onClick = onPrevious,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipPrevious,
                    contentDescription = "上一$stepNoun",
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(24.dp)
                )
            }

            Slider(
                value = shownFraction,
                onValueChange = { raw ->
                    val clamped = raw.coerceIn(0f, 1f)
                    dragFraction = clamped
                    updatedOnDragging(clamped)
                },
                onValueChangeFinished = {
                    val target = dragFraction
                    dragFraction = null
                    updatedOnDragging(null)
                    if (target != null) {
                        updatedOnSeek(target.toDouble())
                    }
                },
                valueRange = 0f..1f,
                steps = 0,
                colors = sliderColors,
                track = { sliderState ->
                    SliderDefaults.Track(
                        sliderState = sliderState,
                        colors = sliderColors,
                        drawStopIndicator = null,
                        drawTick = { _, _ -> },
                        thumbTrackGapSize = 4.dp,
                        trackInsideCornerSize = 3.dp
                    )
                },
                modifier = Modifier.weight(1f)
            )

            IconButton(
                onClick = onNext,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.SkipNext,
                    contentDescription = "下一$stepNoun",
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(24.dp)
                )
            }
        }
    }
}
