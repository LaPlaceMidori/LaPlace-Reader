package com.laplacereader.android.ui.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BorderColor
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FormatUnderlined
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplace.ui.patterns.LaPlaceMarkdownContent
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlacePalettes
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LaPlaceSpacing
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.core.model.NoteType
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Anchor-positioned floating selection & highlight toolbar matching `03-reader.html`
 * (`state=selection` / `state=highlight`).
 *
 * Positions dynamically ABOVE `selection.anchorBoundsInViewport` (or BELOW when near the top edge),
 * never pinned statically at the bottom covering text.
 *
 * - Default compact row: `划线`, `笔记`, `复制`, `分享`, `AI`, plus compact overflow (`翻译`, `朗读`, `搜全书`, `选整句`, `选整段`).
 * - Highlight palette mode (on tapping `划线` or tapping an existing highlight): 5 color dots +
 *   delete + compact `高亮`/`下划线`/`波浪线` & quick edit actions.
 */
@Composable
fun SelectionContextBar(
    selection: ReaderSelection,
    canvasOriginInRoot: Offset,
    defaultNoteType: NoteType,
    defaultColorHex: String,
    translationState: ExcerptTranslationUiState?,
    onSaveAnnotation: (NoteMutationPayload) -> Unit,
    onDeleteNote: (Long) -> Unit,
    onTranslate: () -> Unit,
    onDismissTranslation: () -> Unit,
    onReadAloud: () -> Unit,
    onAskAI: () -> Unit,
    onShareExcerpt: () -> Unit,
    onCopy: () -> Unit,
    onCopyTranslatedText: (String) -> Unit,
    onSearchSelection: () -> Unit,
    onExpandToSentence: () -> Unit,
    onExpandToParagraph: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val density = LocalDensity.current

    var selectedType by remember(selection.existingNoteId, defaultNoteType) {
        mutableStateOf(
            selection.existingNote?.type?.takeIf { it != NoteType.BOOKMARK } ?: defaultNoteType
        )
    }
    var selectedColorHex by remember(selection.existingNoteId, defaultColorHex) {
        mutableStateOf(
            selection.existingNote?.normalizedColorHex ?: defaultColorHex
        )
    }
    var showHighlightPalette by remember(selection.existingNoteId) {
        mutableStateOf(selection.isExistingNote)
    }
    var showNoteSheet by remember(selection.existingNoteId) {
        mutableStateOf(false)
    }
    var noteDraft by remember(selection.existingNoteId) {
        mutableStateOf(selection.existingNote?.readerNote.orEmpty())
    }
    var showOverflowMenu by remember(selection.existingNoteId) {
        mutableStateOf(false)
    }

    fun emitSave(
        type: NoteType = selectedType,
        colorHex: String = selectedColorHex,
        noteText: String? = noteDraft.trim().takeIf { it.isNotEmpty() }
    ) {
        onSaveAnnotation(
            NoteMutationPayload(
                existingNoteId = selection.existingNoteId,
                content = selection.selectedText,
                chapterIndex = selection.chapterIndex,
                chapterTitle = selection.chapterTitle,
                startOffsetInChapter = selection.startOffsetInChapter,
                endOffsetInChapter = selection.endOffsetInChapter,
                type = type,
                colorHex = colorHex,
                readerNote = noteText
            )
        )
    }

    val barContainerColor = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.inverseSurface
    }
    val barContentColor = if (tokens.isEInk) {
        tokens.textPrimary
    } else {
        MaterialTheme.colorScheme.inverseOnSurface
    }
    val barDividerColor = barContentColor.copy(alpha = if (tokens.isEInk) 0.45f else 0.22f)

    val statusTopPx = WindowInsets.statusBars.getTop(density)
    val navBottomPx = WindowInsets.navigationBars.getBottom(density)
    val safeTopPx = statusTopPx + with(density) { 12.dp.roundToPx() }
    val safeBottomPx = navBottomPx + with(density) { 16.dp.roundToPx() }
    val marginXPx = with(density) { 12.dp.roundToPx() }
    val gapPx = with(density) { 10.dp.roundToPx() }
    val cornerGuardPx = with(density) { 18.dp.roundToPx() }

    val anchorRectInRoot: Rect? = remember(selection.anchorBoundsInViewport, canvasOriginInRoot) {
        val raw = selection.anchorBoundsInViewport
        if (raw == Rect.Zero || (raw.width <= 0f && raw.height <= 0f)) {
            null
        } else {
            Rect(
                left = canvasOriginInRoot.x + raw.left,
                top = canvasOriginInRoot.y + raw.top,
                right = canvasOriginInRoot.x + raw.right,
                bottom = canvasOriginInRoot.y + raw.bottom
            )
        }
    }

    Layout(
        modifier = modifier.fillMaxSize(),
        content = {
            // Child 0: Main floating inverted toolbar pill
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = barContainerColor,
                contentColor = barContentColor,
                border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                tonalElevation = 0.dp,
                shadowElevation = if (tokens.isEInk) 0.dp else 8.dp
            ) {
                if (!showHighlightPalette) {
                    // Compact single-row action bar matching 03-reader-selection.png
                    Row(
                        modifier = Modifier.padding(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SelectionToolbarButton(
                            icon = Icons.Rounded.BorderColor,
                            label = "划线",
                            contentColor = barContentColor,
                            onClick = {
                                emitSave(type = selectedType, colorHex = selectedColorHex)
                                showHighlightPalette = true
                            }
                        )
                        SelectionToolbarButton(
                            icon = Icons.Rounded.Edit,
                            label = "笔记",
                            contentColor = barContentColor,
                            onClick = { showNoteSheet = true }
                        )
                        SelectionToolbarButton(
                            icon = Icons.Rounded.ContentCopy,
                            label = "复制",
                            contentColor = barContentColor,
                            onClick = onCopy
                        )
                        SelectionToolbarButton(
                            icon = Icons.Rounded.Share,
                            label = "分享",
                            contentColor = barContentColor,
                            onClick = onShareExcerpt
                        )
                        SelectionToolbarButton(
                            icon = Icons.Rounded.AutoAwesome,
                            label = "AI",
                            contentColor = barContentColor,
                            onClick = onAskAI
                        )

                        Box {
                            Box(
                                modifier = Modifier
                                    .size(width = 44.dp, height = 54.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { showOverflowMenu = true },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.MoreHoriz,
                                    contentDescription = "更多",
                                    tint = barContentColor,
                                    modifier = Modifier.size(20.dp)
                                )
                            }

                            DropdownMenu(
                                expanded = showOverflowMenu,
                                onDismissRequest = { showOverflowMenu = false }
                            ) {
                                DropdownMenuItem(
                                    text = { Text("翻译") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Translate,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onTranslate()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("朗读") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Headphones,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onReadAloud()
                                    }
                                )
                                DropdownMenuItem(
                                    text = { Text("搜全书") },
                                    leadingIcon = {
                                        Icon(
                                            Icons.Rounded.Search,
                                            contentDescription = null,
                                            modifier = Modifier.size(20.dp)
                                        )
                                    },
                                    onClick = {
                                        showOverflowMenu = false
                                        onSearchSelection()
                                    }
                                )
                                if (!selection.isExistingNote) {
                                    DropdownMenuItem(
                                        text = { Text("选整句") },
                                        onClick = {
                                            showOverflowMenu = false
                                            onExpandToSentence()
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("选整段") },
                                        onClick = {
                                            showOverflowMenu = false
                                            onExpandToParagraph()
                                        }
                                    )
                                }
                            }
                        }
                    }
                } else {
                    // Highlight palette bar matching 03-reader-highlight.png + compact style toggles
                    Column(
                        modifier = Modifier
                            .width(IntrinsicSize.Max)
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // Row 1: 5 color dots + divider + Delete
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LaPlacePalettes.highlightPresets.forEach { preset ->
                                val isPicked = selectedColorHex.equals(preset.hex, ignoreCase = true)
                                Box(
                                    modifier = Modifier
                                        .size(width = 46.dp, height = 50.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .clickable {
                                            selectedColorHex = preset.hex
                                            emitSave(type = selectedType, colorHex = preset.hex)
                                        },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(if (isPicked) 30.dp else 26.dp)
                                            .clip(CircleShape)
                                            .then(
                                                if (isPicked) {
                                                    Modifier
                                                        .border(2.dp, barContentColor, CircleShape)
                                                        .padding(3.dp)
                                                        .clip(CircleShape)
                                                } else if (tokens.isEInk) {
                                                    Modifier.border(1.25.dp, tokens.hairline, CircleShape)
                                                } else {
                                                    Modifier
                                                }
                                            )
                                            .background(preset.color),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (isPicked) {
                                            Icon(
                                                imageVector = Icons.Rounded.Check,
                                                contentDescription = preset.name,
                                                tint = Color(0xFF1A1A1A),
                                                modifier = Modifier.size(14.dp)
                                            )
                                        }
                                    }
                                }
                            }

                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .width(1.dp)
                                    .height(26.dp)
                                    .background(barDividerColor)
                            )

                            Box(
                                modifier = Modifier
                                    .size(width = 46.dp, height = 50.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable {
                                        val noteId = selection.existingNoteId
                                        if (noteId != null) {
                                            onDeleteNote(noteId)
                                        } else {
                                            onDismiss()
                                        }
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "删除",
                                    tint = barContentColor,
                                    modifier = Modifier.size(22.dp)
                                )
                            }
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp)
                                .height(0.8.dp)
                                .background(barDividerColor)
                        )

                        // Row 2: Compact style toggles (高亮 / 下划线 / 波浪线) + quick note/share/AI
                        Row(
                            modifier = Modifier.padding(top = 2.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            HighlightStyleIconButton(
                                icon = Icons.Rounded.BorderColor,
                                contentDescription = "高亮",
                                selected = selectedType == NoteType.HIGHLIGHT,
                                contentColor = barContentColor,
                                onClick = {
                                    selectedType = NoteType.HIGHLIGHT
                                    emitSave(type = NoteType.HIGHLIGHT, colorHex = selectedColorHex)
                                }
                            )
                            HighlightStyleIconButton(
                                icon = Icons.Rounded.FormatUnderlined,
                                contentDescription = "下划线",
                                selected = selectedType == NoteType.UNDERLINE,
                                contentColor = barContentColor,
                                onClick = {
                                    selectedType = NoteType.UNDERLINE
                                    emitSave(type = NoteType.UNDERLINE, colorHex = selectedColorHex)
                                }
                            )
                            HighlightStyleIconButton(
                                icon = Icons.Rounded.Waves,
                                contentDescription = "波浪线",
                                selected = selectedType == NoteType.WAVE,
                                contentColor = barContentColor,
                                onClick = {
                                    selectedType = NoteType.WAVE
                                    emitSave(type = NoteType.WAVE, colorHex = selectedColorHex)
                                }
                            )

                            Box(
                                modifier = Modifier
                                    .padding(horizontal = 4.dp)
                                    .width(1.dp)
                                    .height(20.dp)
                                    .background(barDividerColor)
                            )

                            HighlightStyleIconButton(
                                icon = Icons.Rounded.Edit,
                                contentDescription = "笔记",
                                selected = !selection.existingNote?.readerNote.isNullOrBlank(),
                                contentColor = barContentColor,
                                onClick = { showNoteSheet = true }
                            )
                            HighlightStyleIconButton(
                                icon = Icons.Rounded.Share,
                                contentDescription = "分享",
                                selected = false,
                                contentColor = barContentColor,
                                onClick = onShareExcerpt
                            )
                            HighlightStyleIconButton(
                                icon = Icons.Rounded.AutoAwesome,
                                contentDescription = "AI",
                                selected = false,
                                contentColor = barContentColor,
                                onClick = onAskAI
                            )
                        }
                    }
                }
            }

            // Child 1: Downward caret (when toolbar is ABOVE selection)
            SelectionCaret(
                pointingDown = true,
                fillColor = barContainerColor,
                borderColor = if (tokens.isEInk) tokens.hairline else null
            )

            // Child 2: Upward caret (when toolbar is BELOW selection)
            SelectionCaret(
                pointingDown = false,
                fillColor = barContainerColor,
                borderColor = if (tokens.isEInk) tokens.hairline else null
            )
        }
    ) { measurables, constraints ->
        val maxBarW = max(120, constraints.maxWidth - marginXPx * 2)
        val pill = measurables[0].measure(
            constraints.copy(minWidth = 0, minHeight = 0, maxWidth = maxBarW)
        )
        val caretDown = measurables[1].measure(constraints.copy(minWidth = 0, minHeight = 0))
        val caretUp = measurables[2].measure(constraints.copy(minWidth = 0, minHeight = 0))

        layout(constraints.maxWidth, constraints.maxHeight) {
            if (anchorRectInRoot != null) {
                val centerX = (anchorRectInRoot.left + anchorRectInRoot.right) * 0.5f
                val maxLeft = max(marginXPx, constraints.maxWidth - marginXPx - pill.width)
                val pillX = (centerX - pill.width * 0.5f).roundToInt().coerceIn(marginXPx, maxLeft)

                val aboveY = (anchorRectInRoot.top - pill.height - caretDown.height - gapPx).roundToInt()
                val placeAbove = aboveY >= safeTopPx
                val maxTop = max(safeTopPx, constraints.maxHeight - safeBottomPx - pill.height)
                val pillY = if (placeAbove) {
                    aboveY.coerceIn(safeTopPx, maxTop)
                } else {
                    (anchorRectInRoot.bottom + caretUp.height + gapPx).roundToInt().coerceIn(safeTopPx, maxTop)
                }

                val caretMinX = pillX + cornerGuardPx
                val caretMaxX = max(caretMinX, pillX + pill.width - cornerGuardPx - caretDown.width)
                val caretX = (centerX - caretDown.width * 0.5f).roundToInt().coerceIn(caretMinX, caretMaxX)

                pill.placeRelative(pillX, pillY)
                if (placeAbove) {
                    caretDown.placeRelative(caretX, pillY + pill.height - 1)
                } else {
                    caretUp.placeRelative(caretX, pillY - caretUp.height + 1)
                }
            } else {
                // Fallback when anchor bounds are unavailable: upper-third center (never statically pinned at bottom)
                val maxLeft = max(marginXPx, constraints.maxWidth - marginXPx - pill.width)
                val pillX = ((constraints.maxWidth - pill.width) / 2).coerceIn(marginXPx, maxLeft)
                val maxTop = max(safeTopPx, constraints.maxHeight - safeBottomPx - pill.height)
                val pillY = (constraints.maxHeight * 0.28f).roundToInt().coerceIn(safeTopPx, maxTop)
                pill.placeRelative(pillX, pillY)
            }
        }
    }

    // Native bottom sheet for editing note text comfortably above the keyboard
    if (showNoteSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showNoteSheet = false },
            title = "笔记"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
            ) {
                Surface(
                    shape = RoundedCornerShape(LaPlaceRadius.Control),
                    color = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = if (tokens.isEInk) BorderStroke(1.dp, tokens.hairline) else null,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = selection.selectedText.replace('\n', ' '),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Serif),
                        color = tokens.textSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                    )
                }

                OutlinedTextField(
                    value = noteDraft,
                    onValueChange = { noteDraft = it },
                    placeholder = { Text("写下想法…") },
                    minLines = 3,
                    maxLines = 6,
                    shape = RoundedCornerShape(LaPlaceRadius.Control),
                    modifier = Modifier.fillMaxWidth()
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = { showNoteSheet = false }) {
                        Text("取消", color = tokens.textSecondary)
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            emitSave(
                                type = selectedType,
                                colorHex = selectedColorHex,
                                noteText = noteDraft.trim().takeIf { it.isNotEmpty() }
                            )
                            showNoteSheet = false
                        },
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tokens.accent,
                            contentColor = tokens.onAccent
                        ),
                        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp)
                    ) {
                        Text("保存", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }

    // Native bottom sheet for excerpt translation result
    if (translationState != null) {
        LaPlaceModalSheet(
            onDismissRequest = onDismissTranslation,
            title = "译文"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(LaPlaceSpacing.md)
            ) {
                Text(
                    text = selection.selectedText.replace('\n', ' '),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Serif),
                    color = tokens.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )

                when {
                    translationState.isLoading -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = tokens.accent
                            )
                            Text(
                                text = "翻译中…",
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.textSecondary
                            )
                        }
                    }

                    translationState.errorMessage != null -> {
                        Text(
                            text = translationState.errorMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            color = tokens.resolveTint(tokens.danger)
                        )
                    }

                    translationState.translatedText != null -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 360.dp)
                                .verticalScroll(rememberScrollState())
                        ) {
                            LaPlaceMarkdownContent(
                                markdown = translationState.translatedText,
                                textColor = tokens.textPrimary,
                                selectable = true,
                                onCopyCode = onCopyTranslatedText
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.End
                        ) {
                            TextButton(
                                onClick = {
                                    onCopyTranslatedText(translationState.translatedText)
                                    onDismissTranslation()
                                }
                            ) {
                                Text("复制", color = tokens.accent)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SelectionToolbarButton(
    icon: ImageVector,
    label: String,
    contentColor: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .size(width = 52.dp, height = 54.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = contentColor,
            modifier = Modifier.size(20.dp)
        )
        Spacer(modifier = Modifier.height(3.dp))
        Text(
            text = label,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Normal,
            color = contentColor,
            maxLines = 1
        )
    }
}

@Composable
private fun HighlightStyleIconButton(
    icon: ImageVector,
    contentDescription: String,
    selected: Boolean,
    contentColor: Color,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .size(width = 44.dp, height = 40.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (selected) contentColor.copy(alpha = 0.16f) else Color.Transparent)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (selected) contentColor else contentColor.copy(alpha = 0.72f),
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun SelectionCaret(
    pointingDown: Boolean,
    fillColor: Color,
    borderColor: Color?
) {
    Canvas(modifier = Modifier.size(width = 14.dp, height = 7.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            if (pointingDown) {
                moveTo(0f, 0f)
                lineTo(w, 0f)
                lineTo(w * 0.5f, h)
                close()
            } else {
                moveTo(0f, h)
                lineTo(w, h)
                lineTo(w * 0.5f, 0f)
                close()
            }
        }
        drawPath(path = path, color = fillColor)
        if (borderColor != null) {
            val strokePx = 1.25.dp.toPx()
            if (pointingDown) {
                drawLine(borderColor, Offset(0f, 0f), Offset(w * 0.5f, h), strokePx)
                drawLine(borderColor, Offset(w, 0f), Offset(w * 0.5f, h), strokePx)
            } else {
                drawLine(borderColor, Offset(0f, h), Offset(w * 0.5f, 0f), strokePx)
                drawLine(borderColor, Offset(w, h), Offset(w * 0.5f, 0f), strokePx)
            }
        }
    }
}

/**
 * Clean dialog displaying a tapped EPUB/FB2 footnote marker's text.
 */
@Composable
fun FootnotePopupDialog(
    footnote: FootnotePopupItem,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val dialogShape = RoundedCornerShape(LaPlaceRadius.Sheet)
    val containerColor = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = if (tokens.isEInk) {
            Modifier.border(1.25.dp, tokens.hairline, dialogShape)
        } else {
            Modifier
        },
        shape = dialogShape,
        containerColor = containerColor,
        titleContentColor = tokens.textPrimary,
        textContentColor = tokens.textPrimary,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = "注释 ${footnote.footnoteId}",
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            Text(
                text = footnote.text,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textPrimary
            )
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭", color = tokens.accent)
            }
        }
    )
}
