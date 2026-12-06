package com.laplacereader.android.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceRadioDialog
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.core.model.TTSPlaybackStatus
import kotlin.math.abs
import kotlin.math.max

/**
 * Compact floating TTS pill capsule matching `03-reader.html` (`state=tts` & `state=tts-sheet`):
 * `[Play/Pause 40dp]  [Chapter/Sentence Title]  [Settings 44dp]  [Close 44dp]`
 *
 * Tapping the title or settings icon opens a minimal native [LaPlaceModalSheet] with big transport
 * buttons, speed chips, timer chips, and a clean radio dialog voice selector (zero raw dropdowns).
 */
@Composable
fun TTSFloatingBar(
    state: ReaderTTSState,
    chapterTitle: String,
    onTogglePlayPause: () -> Unit,
    onPreviousSentence: () -> Unit,
    onNextSentence: () -> Unit,
    onRateChanged: (Double) -> Unit,
    onSleepTimerSelected: (Int?) -> Unit,
    onVoiceSelected: (String) -> Unit,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    var showSettingsSheet by remember { mutableStateOf(false) }
    var showVoiceDialog by remember { mutableStateOf(false) }

    val displayTitle = remember(state.errorMessage, chapterTitle, state.currentSentenceText) {
        when {
            !state.errorMessage.isNullOrBlank() -> state.errorMessage
            chapterTitle.isNotBlank() -> chapterTitle
            state.currentSentenceText.isNotBlank() -> state.currentSentenceText
            else -> "朗读"
        }
    }
    val isError = !state.errorMessage.isNullOrBlank()

    val pillBg = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }

    Surface(
        shape = CircleShape,
        color = pillBg,
        contentColor = tokens.textPrimary,
        border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
        tonalElevation = 0.dp,
        shadowElevation = if (tokens.isEInk) 0.dp else 6.dp,
        modifier = modifier
            .widthIn(min = 280.dp, max = 356.dp)
            .height(56.dp)
    ) {
        Row(
            modifier = Modifier.padding(start = 8.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            // Circular primary Play / Pause button
            Surface(
                onClick = onTogglePlayPause,
                shape = CircleShape,
                color = tokens.accent,
                contentColor = tokens.onAccent,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    if (state.status == TTSPlaybackStatus.BUFFERING) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = tokens.onAccent
                        )
                    } else {
                        Icon(
                            imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            contentDescription = if (state.isPlaying) "暂停" else "播放",
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            // Clickable title area -> opens minimal TTS controls sheet
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable { showSettingsSheet = true }
                    .padding(horizontal = 8.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                Text(
                    text = displayTitle,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isError) tokens.resolveTint(tokens.danger) else tokens.textPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // Settings icon button
            IconButton(
                onClick = { showSettingsSheet = true },
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Tune,
                    contentDescription = "朗读设置",
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }

            // Close icon button
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "停止朗读",
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }

    if (showSettingsSheet) {
        val speedOptions = remember {
            listOf(
                0.8 to "0.8×",
                1.0 to "1×",
                1.25 to "1.25×",
                1.5 to "1.5×",
                2.0 to "2×"
            )
        }
        val timerOptions = remember {
            listOf(
                15 to "15 分钟",
                30 to "30 分钟",
                60 to "60 分钟",
                null to "关闭"
            )
        }
        val activeTimerMinutes = remember(state.sleepTimerEndTimeMillis) {
            val end = state.sleepTimerEndTimeMillis ?: return@remember null
            val remaining = max(1, ((end - System.currentTimeMillis()) / 60_000L).toInt())
            when {
                remaining <= 20 -> 15
                remaining <= 45 -> 30
                else -> 60
            }
        }

        LaPlaceModalSheet(
            onDismissRequest = { showSettingsSheet = false }
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Centered chapter title
                Text(
                    text = chapterTitle.ifBlank { "朗读" },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = tokens.textPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                )

                // Big transport controls (matches 03-reader-tts-sheet.png)
                Row(
                    modifier = Modifier.padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(24.dp)
                ) {
                    IconButton(
                        onClick = onPreviousSentence,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipPrevious,
                            contentDescription = "上一句",
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(28.dp)
                        )
                    }

                    Surface(
                        onClick = onTogglePlayPause,
                        shape = RoundedCornerShape(24.dp),
                        color = tokens.accent,
                        contentColor = tokens.onAccent,
                        modifier = Modifier.size(72.dp)
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            if (state.status == TTSPlaybackStatus.BUFFERING) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(26.dp),
                                    strokeWidth = 2.5.dp,
                                    color = tokens.onAccent
                                )
                            } else {
                                Icon(
                                    imageVector = if (state.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                    contentDescription = if (state.isPlaying) "暂停" else "播放",
                                    modifier = Modifier.size(32.dp)
                                )
                            }
                        }
                    }

                    IconButton(
                        onClick = onNextSentence,
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.SkipNext,
                            contentDescription = "下一句",
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(28.dp)
                        )
                    }
                }

                // Speed chips row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Speed,
                        contentDescription = "语速",
                        tint = tokens.textSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val nearestSpeed = speedOptions.minByOrNull { abs(it.first - state.rate) }?.first
                        speedOptions.forEach { (rate, label) ->
                            val selected = rate == nearestSpeed
                            TTSSheetChip(
                                label = label,
                                selected = selected,
                                onClick = { onRateChanged(rate) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }

                // Timer chips row
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Timer,
                        contentDescription = "定时",
                        tint = tokens.textSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                    Row(
                        modifier = Modifier.weight(1f),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        timerOptions.forEach { (mins, label) ->
                            val selected = mins == activeTimerMinutes
                            TTSSheetChip(
                                label = label,
                                selected = selected,
                                onClick = {
                                    if (mins != null && selected) {
                                        onSleepTimerSelected(null)
                                    } else {
                                        onSleepTimerSelected(mins)
                                    }
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }

            // Voice selector row (only when voices exist)
            if (state.availableVoices.isNotEmpty()) {
                val activeVoice = remember(state.availableVoices, state.selectedVoiceId) {
                    state.availableVoices.firstOrNull { it.id == state.selectedVoiceId }
                }
                Spacer(modifier = Modifier.height(4.dp))
                LaPlaceListRow(
                    title = "音色",
                    leading = {
                        Icon(
                            imageVector = Icons.Rounded.RecordVoiceOver,
                            contentDescription = null,
                            modifier = Modifier.size(22.dp)
                        )
                    },
                    trailing = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = activeVoice?.name ?: "默认",
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.Rounded.ChevronRight,
                                contentDescription = null,
                                tint = tokens.textTertiary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    },
                    onClick = { showVoiceDialog = true },
                    modifier = Modifier.padding(horizontal = 8.dp)
                )
            }
        }
    }

    if (showVoiceDialog && state.availableVoices.isNotEmpty()) {
        val currentVoice = state.availableVoices.firstOrNull { it.id == state.selectedVoiceId }
            ?: state.availableVoices.first()
        LaPlaceRadioDialog(
            title = "选择音色",
            options = state.availableVoices.take(24),
            selected = currentVoice,
            labelOf = { it.name },
            onSelect = { onVoiceSelected(it.id) },
            onDismiss = { showVoiceDialog = false }
        )
    }
}

@Composable
private fun TTSSheetChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val bg = when {
        tokens.isEInk && selected -> tokens.accent
        tokens.isEInk -> tokens.surfaceCanvas
        selected -> MaterialTheme.colorScheme.secondaryContainer
        else -> Color.Transparent
    }
    val fg = when {
        tokens.isEInk && selected -> tokens.onAccent
        tokens.isEInk -> tokens.textPrimary
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> tokens.textSecondary
    }
    val border = when {
        tokens.isEInk -> BorderStroke(1.25.dp, tokens.hairline)
        selected -> null
        else -> BorderStroke(1.dp, tokens.hairline)
    }

    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(10.dp),
        color = bg,
        contentColor = fg,
        border = border,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = modifier.height(36.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.tabular().copy(
                    fontSize = 13.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
                ),
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
