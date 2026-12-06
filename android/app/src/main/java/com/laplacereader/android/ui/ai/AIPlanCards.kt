package com.laplacereader.android.ui.ai

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.FolderOff
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.android.designsystem.GeneratedBookCoverPalettes
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.ui.common.colorFromRgbInt
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.model.AIToolCall
import com.laplacereader.core.model.AIToolCallStatus
import com.laplacereader.services.ai.tools.AIToolJson
import com.laplacereader.services.ai.tools.AIToolRegistry
import com.laplacereader.services.ai.tools.ApplyBookTagsEnvelope
import com.laplacereader.services.ai.tools.ApplyBookTagsPlan
import com.laplacereader.services.ai.tools.ApplyBookTagsResult
import com.laplacereader.services.ai.tools.ApplyBookTagsTool
import com.laplacereader.services.ai.tools.BookshelfOrganizeApplyResult
import com.laplacereader.services.ai.tools.BookshelfOrganizeEnvelope
import com.laplacereader.services.ai.tools.BookshelfOrganizePlan
import com.laplacereader.services.ai.tools.BookshelfOrganizeTool
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * 书架整理交互方案卡片（`bookshelf_organize`）：
 * 单层无边框色阶卡片，展示拟分组与书籍清单，底部单一胶囊「应用」按钮执行原子事务。
 */
@Composable
fun BookshelfOrganizePlanCard(
    step: AIToolCall,
    dbHelper: LaPlaceDatabaseHelper,
    onPlanApplied: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val plan = remember(step.outputJson) { parseOrganizePlan(step.outputJson) }
    if (plan == null) {
        GenericToolStepCard(step = step, modifier = modifier)
        return
    }

    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    var isApplying by remember(step.id) { mutableStateOf(false) }
    var applyResult by remember(step.id) { mutableStateOf<BookshelfOrganizeApplyResult?>(null) }
    var errorMessage by remember(step.id) { mutableStateOf<String?>(null) }
    val isApplied = applyResult != null || step.status == AIToolCallStatus.APPLIED

    val cardShape = RoundedCornerShape(LaPlaceRadius.Hero)
    val cardBg = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerLow

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = cardShape,
        color = cardBg,
        border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // 分组及书籍清单
            plan.groups.forEach { group ->
                val isRenamed = !group.createNew && group.currentName != null && group.currentName != group.proposedName
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Folder,
                            contentDescription = null,
                            tint = if (tokens.isEInk) tokens.textPrimary else tokens.accent,
                            modifier = Modifier.size(22.dp)
                        )
                        if (isRenamed && group.currentName != null) {
                            Text(
                                text = group.currentName!!,
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    textDecoration = TextDecoration.LineThrough
                                ),
                                color = tokens.textTertiary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.ArrowForward,
                                contentDescription = null,
                                tint = tokens.textTertiary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                        Text(
                            text = group.proposedName,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }

                    group.books.forEach { book ->
                        PlanMiniBookRow(
                            title = book.title,
                            author = book.author
                        )
                    }
                }
            }

            // 移出分组的书籍
            if (plan.ungroupedBooks.isNotEmpty()) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.FolderOff,
                            contentDescription = null,
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = "移出分组",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.textPrimary,
                            maxLines = 1
                        )
                    }
                    plan.ungroupedBooks.forEach { book ->
                        PlanMiniBookRow(
                            title = book.title,
                            author = book.author
                        )
                    }
                }
            }

            // 清理空分组
            if (plan.cleanupGroupIds.isNotEmpty()) {
                Text(
                    text = "清理 ${plan.cleanupGroupIds.size} 个空分组",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary
                )
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.resolveTint(tokens.danger)
                )
            }

            // 底部单一胶囊应用按钮
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.End
            ) {
                PlanApplyPillButton(
                    isApplied = isApplied,
                    isApplying = isApplying,
                    enabled = !isApplied && !isApplying,
                    onClick = {
                        scope.launch {
                            isApplying = true
                            errorMessage = null
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching { BookshelfOrganizeTool.applyPlan(plan, dbHelper) }
                            }
                            isApplying = false
                            outcome.onSuccess { res ->
                                applyResult = res
                                val toastText = if (res.movedBooksCount > 0) {
                                    "已移动 ${res.movedBooksCount} 本书"
                                } else {
                                    "已应用"
                                }
                                toast.success(toastText)
                                onPlanApplied()
                            }.onFailure { err ->
                                errorMessage = err.message ?: "应用失败"
                            }
                        }
                    }
                )
            }
        }
    }
}

/**
 * 书籍标签规划交互卡片（`apply_book_tags`）：
 * 单层无边框色阶卡片，展示书籍与标签变化，底部单一胶囊「应用」按钮原子写入数据库。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApplyBookTagsPlanCard(
    step: AIToolCall,
    dbHelper: LaPlaceDatabaseHelper,
    onPlanApplied: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val plan = remember(step.outputJson) { parseBookTagsPlan(step.outputJson) }
    if (plan == null) {
        GenericToolStepCard(step = step, modifier = modifier)
        return
    }

    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    var isApplying by remember(step.id) { mutableStateOf(false) }
    var applyResult by remember(step.id) { mutableStateOf<ApplyBookTagsResult?>(null) }
    var errorMessage by remember(step.id) { mutableStateOf<String?>(null) }
    val isApplied = applyResult != null || step.status == AIToolCallStatus.APPLIED
    val canApply = plan.createTags.isNotEmpty() || plan.updateTags.isNotEmpty() || plan.books.isNotEmpty()

    val cardShape = RoundedCornerShape(LaPlaceRadius.Hero)
    val cardBg = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerLow

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = cardShape,
        color = cardBg,
        border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Label,
                    contentDescription = null,
                    tint = if (tokens.isEInk) tokens.textPrimary else tokens.accent,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = "书籍标签",
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = tokens.textPrimary,
                    maxLines = 1,
                    modifier = Modifier.weight(1f)
                )
            }

            if (plan.createTags.isNotEmpty() && plan.books.isEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    plan.createTags.forEach { draft ->
                        PlanTagPill(
                            name = draft.name,
                            color = colorFromRgbInt(draft.colorRGB),
                            kind = TagDiffKind.ADDED
                        )
                    }
                }
            }

            plan.books.forEach { assignment ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.Top,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    MiniCoverSwatch(title = assignment.bookTitle)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = assignment.bookTitle,
                            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            assignment.finalTags.forEach { tag ->
                                val isNew = assignment.addedTags.any { it.equals(tag.name, ignoreCase = true) }
                                PlanTagPill(
                                    name = tag.name,
                                    color = colorFromRgbInt(tag.colorRGB),
                                    kind = if (isNew) TagDiffKind.ADDED else TagDiffKind.NEUTRAL
                                )
                            }
                            assignment.removedTags.forEach { removed ->
                                PlanTagPill(
                                    name = removed,
                                    color = tokens.danger,
                                    kind = TagDiffKind.REMOVED
                                )
                            }
                        }
                    }
                }
            }

            if (plan.conflicts.isNotEmpty()) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    plan.conflicts.forEach { conflict ->
                        Text(
                            text = conflict.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.resolveTint(tokens.warning),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage!!,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.resolveTint(tokens.danger)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.End
            ) {
                PlanApplyPillButton(
                    isApplied = isApplied,
                    isApplying = isApplying,
                    enabled = canApply && !isApplied && !isApplying,
                    onClick = {
                        scope.launch {
                            isApplying = true
                            errorMessage = null
                            val outcome = withContext(Dispatchers.IO) {
                                runCatching { ApplyBookTagsTool.applyPlan(plan, dbHelper) }
                            }
                            isApplying = false
                            outcome.onSuccess { res ->
                                applyResult = res
                                val toastText = if (res.updatedBooksCount > 0) {
                                    "已更新 ${res.updatedBooksCount} 本书"
                                } else {
                                    "已应用"
                                }
                                toast.success(toastText)
                                onPlanApplied()
                            }.onFailure { err ->
                                errorMessage = err.message ?: "应用失败"
                            }
                        }
                    }
                )
            }
        }
    }
}

@Composable
private fun PlanMiniBookRow(
    title: String,
    author: String
) {
    val tokens = LocalLaPlaceTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        MiniCoverSwatch(title = title)
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge.copy(fontSize = 15.sp),
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (author.isNotBlank()) {
            Text(
                text = author,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = tokens.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 104.dp)
            )
        }
    }
}

@Composable
private fun MiniCoverSwatch(title: String) {
    val tokens = LocalLaPlaceTokens.current
    val palette = remember(title) { GeneratedBookCoverPalettes.colorsFor(title) }
    val shape = RoundedCornerShape(3.dp)
    Box(
        modifier = Modifier
            .width(26.dp)
            .height(36.dp)
            .clip(shape)
            .then(
                if (tokens.isEInk) {
                    Modifier
                        .background(tokens.surfaceCanvas)
                        .border(1.25.dp, tokens.hairline, shape)
                } else {
                    Modifier.background(
                        Brush.linearGradient(listOf(palette.first, palette.second))
                    )
                }
            )
    )
}

@Composable
private fun PlanApplyPillButton(
    isApplied: Boolean,
    isApplying: Boolean,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val containerColor = when {
        isApplied -> if (tokens.isEInk) tokens.surfaceInset else MaterialTheme.colorScheme.surfaceContainerHigh
        else -> tokens.accent
    }
    val contentColor = when {
        isApplied -> tokens.textSecondary
        else -> tokens.onAccent
    }
    Button(
        onClick = onClick,
        enabled = enabled,
        shape = CircleShape,
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
        modifier = Modifier
            .widthIn(min = 84.dp)
            .height(40.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = containerColor,
            disabledContentColor = contentColor
        ),
        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
    ) {
        if (isApplying) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = contentColor,
                strokeWidth = 2.dp
            )
        } else {
            Text(
                text = if (isApplied) "已应用" else "应用",
                style = MaterialTheme.typography.labelLarge
            )
        }
    }
}

private enum class TagDiffKind { NEUTRAL, ADDED, REMOVED }

@Composable
private fun PlanTagPill(name: String, color: Color, kind: TagDiffKind) {
    val tokens = LocalLaPlaceTokens.current
    val bgColor = when {
        tokens.isEInk -> tokens.surfaceCanvas
        kind == TagDiffKind.ADDED -> tokens.success.copy(alpha = 0.14f)
        kind == TagDiffKind.REMOVED -> tokens.danger.copy(alpha = 0.12f)
        else -> color.copy(alpha = 0.15f)
    }

    Surface(
        shape = CircleShape,
        color = bgColor,
        border = if (tokens.isEInk) BorderStroke(1.dp, tokens.hairline) else null,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            when (kind) {
                TagDiffKind.ADDED -> Icon(
                    imageVector = Icons.Rounded.Add,
                    contentDescription = null,
                    tint = tokens.resolveTint(tokens.success),
                    modifier = Modifier.size(12.dp)
                )
                TagDiffKind.REMOVED -> Icon(
                    imageVector = Icons.Rounded.Remove,
                    contentDescription = null,
                    tint = tokens.resolveTint(tokens.danger),
                    modifier = Modifier.size(12.dp)
                )
                TagDiffKind.NEUTRAL -> Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(tokens.resolveTint(color))
                )
            }
            Text(
                text = name,
                style = MaterialTheme.typography.labelSmall.copy(
                    textDecoration = if (kind == TagDiffKind.REMOVED) TextDecoration.LineThrough else TextDecoration.None
                ),
                color = if (kind == TagDiffKind.REMOVED) tokens.textSecondary else tokens.textPrimary,
                maxLines = 1
            )
        }
    }
}

private data class StepSummaryRow(
    val label: String,
    val status: AIToolCallStatus
)

private data class AccordionSummary(
    val headerLabel: String,
    val rows: List<StepSummaryRow>,
    val isBookLookup: Boolean,
    val hasRunning: Boolean
)

/**
 * 安静的单行可折叠思考 / 工具查阅步骤（无外框卡片、零原始技术内容暴露）。
 */
@Composable
fun AIToolStepsAccordion(
    reasoning: String?,
    steps: List<AIToolCall>,
    isStreaming: Boolean,
    modifier: Modifier = Modifier
) {
    val cleanReasoning = reasoning?.trim().orEmpty()
    if (cleanReasoning.isEmpty() && steps.isEmpty()) return

    val tokens = LocalLaPlaceTokens.current
    var expanded by remember(steps.firstOrNull()?.id) { mutableStateOf(false) }

    val summary = remember(steps, cleanReasoning, isStreaming) {
        buildAccordionSummary(
            steps = steps,
            hasReasoning = cleanReasoning.isNotEmpty(),
            isStreaming = isStreaming
        )
    }

    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (tokens.reduceMotion) snap() else tween(durationMillis = 160),
        label = "stepsChevron"
    )

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(16.dp))
                .clickable { expanded = !expanded }
                .heightIn(min = 34.dp)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (summary.hasRunning || (isStreaming && steps.isEmpty())) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = tokens.accent,
                    strokeWidth = 1.8.dp
                )
            } else {
                Icon(
                    imageVector = if (summary.isBookLookup) {
                        Icons.AutoMirrored.Rounded.MenuBook
                    } else {
                        Icons.Rounded.AutoAwesome
                    },
                    contentDescription = null,
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(17.dp)
                )
            }

            Text(
                text = summary.headerLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Icon(
                imageVector = Icons.Rounded.ExpandMore,
                contentDescription = if (expanded) "收起" else "展开",
                tint = tokens.textSecondary,
                modifier = Modifier
                    .size(18.dp)
                    .rotate(chevronRotation)
            )
        }

        AnimatedVisibility(visible = expanded) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 11.dp, top = 4.dp, bottom = 4.dp)
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(if (tokens.isEInk) tokens.textPrimary else tokens.hairline)
                )

                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    summary.rows.forEach { row ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 28.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            when (row.status) {
                                AIToolCallStatus.RUNNING -> CircularProgressIndicator(
                                    modifier = Modifier.size(13.dp),
                                    color = tokens.accent,
                                    strokeWidth = 1.8.dp
                                )
                                AIToolCallStatus.FAILED -> Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = null,
                                    tint = tokens.resolveTint(tokens.danger),
                                    modifier = Modifier.size(16.dp)
                                )
                                else -> Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = if (tokens.isEInk) tokens.textPrimary else tokens.accent,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Text(
                                text = row.label,
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    if (cleanReasoning.isNotEmpty()) {
                        Text(
                            text = cleanReasoning,
                            style = MaterialTheme.typography.bodySmall.copy(lineHeight = 20.sp),
                            color = tokens.textSecondary,
                            modifier = Modifier.padding(top = if (summary.rows.isNotEmpty()) 4.dp else 0.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * 兜底的单步工具执行行（零 JSON 倾倒，保持与主对话流一致的极简风格）。
 */
@Composable
fun GenericToolStepCard(
    step: AIToolCall,
    modifier: Modifier = Modifier
) {
    AIToolStepsAccordion(
        reasoning = null,
        steps = listOf(step),
        isStreaming = step.status == AIToolCallStatus.RUNNING,
        modifier = modifier
    )
}

private fun buildAccordionSummary(
    steps: List<AIToolCall>,
    hasReasoning: Boolean,
    isStreaming: Boolean
): AccordionSummary {
    val hasRunning = steps.any { it.status == AIToolCallStatus.RUNNING }
    val extractedBooks = linkedSetOf<String>()
    val rows = mutableListOf<StepSummaryRow>()

    for (step in steps) {
        val displayName = AIToolRegistry.shared.tool(step.toolName)?.displayName ?: "处理中"
        if (step.status == AIToolCallStatus.FAILED) {
            rows.add(
                StepSummaryRow(
                    label = step.errorMessage?.take(28)?.ifBlank { null } ?: "${displayName}失败",
                    status = AIToolCallStatus.FAILED
                )
            )
            continue
        }

        val parsedTitles = extractBookTitlesFromOutput(step)
        if (parsedTitles.isNotEmpty()) {
            extractedBooks.addAll(parsedTitles)
            parsedTitles.take(6).forEach { title ->
                rows.add(StepSummaryRow(label = "《$title》", status = step.status))
            }
        } else {
            val detail = extractConciseToolDetail(step, displayName)
            rows.add(StepSummaryRow(label = detail, status = step.status))
        }
    }

    val header = when {
        hasRunning -> "正在查阅…"
        extractedBooks.isNotEmpty() -> "已查阅 ${extractedBooks.size} 本书"
        steps.size == 1 -> {
            val singleName = AIToolRegistry.shared.tool(steps.first().toolName)?.displayName ?: "步骤"
            when (steps.first().toolName) {
                "notes_search" -> "已查阅笔记"
                "reading_history" -> "已查阅阅读记录"
                "current_chapter_content", "chapter_content_by_href" -> "已阅读章节"
                "current_book_toc" -> "已查阅目录"
                "tags_list", "books_tags_list" -> "已查阅标签"
                else -> "已完成 $singleName"
            }
        }
        steps.size > 1 -> "已完成 ${steps.size} 个步骤"
        hasReasoning && isStreaming -> "思考中…"
        hasReasoning -> "已思考"
        else -> "已处理"
    }

    return AccordionSummary(
        headerLabel = header,
        rows = rows,
        isBookLookup = steps.isNotEmpty(),
        hasRunning = hasRunning
    )
}

private fun extractBookTitlesFromOutput(step: AIToolCall): List<String> {
    val raw = step.outputJson?.trim().orEmpty()
    if (raw.isEmpty()) return emptyList()
    return runCatching {
        val obj = AIToolJson.parseObject(raw)
        val titles = linkedSetOf<String>()

        AIToolJson.stringArg(obj, "bookTitle", "book_title")?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { titles.add(it) }

        val booksArr = obj["books"] as? JsonArray
        booksArr?.forEach { elem ->
            val item = elem as? JsonObject ?: return@forEach
            AIToolJson.stringArg(item, "title", "bookTitle")?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?.let { titles.add(it) }
        }
        titles.toList()
    }.getOrDefault(emptyList())
}

private fun extractConciseToolDetail(step: AIToolCall, displayName: String): String {
    val raw = step.outputJson?.trim().orEmpty()
    if (raw.isEmpty()) return displayName
    return runCatching {
        val obj = AIToolJson.parseObject(raw)
        when (step.toolName) {
            "notes_search" -> {
                val count = AIToolJson.intArg(obj, "totalMatched")
                if (count != null) "$displayName · $count 条" else displayName
            }
            "tags_list" -> {
                val count = AIToolJson.intArg(obj, "totalCount")
                if (count != null) "$displayName · $count 个" else displayName
            }
            "current_chapter_content", "chapter_content_by_href" -> {
                val chapter = AIToolJson.stringArg(obj, "chapterTitle", "title")?.trim()
                if (!chapter.isNullOrEmpty()) chapter else displayName
            }
            else -> displayName
        }
    }.getOrDefault(displayName)
}

private fun parseOrganizePlan(outputJson: String?): BookshelfOrganizePlan? {
    val raw = outputJson?.trim().orEmpty()
    if (raw.isEmpty()) return null
    runCatching { AIToolJson.json.decodeFromString<BookshelfOrganizeEnvelope>(raw).plan }
        .getOrNull()
        ?.let { return it }
    return runCatching { AIToolJson.json.decodeFromString<BookshelfOrganizePlan>(raw) }.getOrNull()
}

private fun parseBookTagsPlan(outputJson: String?): ApplyBookTagsPlan? {
    val raw = outputJson?.trim().orEmpty()
    if (raw.isEmpty()) return null
    runCatching { AIToolJson.json.decodeFromString<ApplyBookTagsEnvelope>(raw).plan }
        .getOrNull()
        ?.let { return it }
    return runCatching { AIToolJson.json.decodeFromString<ApplyBookTagsPlan>(raw) }.getOrNull()
}
