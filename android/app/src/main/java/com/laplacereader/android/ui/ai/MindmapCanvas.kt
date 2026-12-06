package com.laplacereader.android.ui.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CenterFocusStrong
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.core.model.AIToolCall
import com.laplacereader.services.ai.tools.AIToolJson
import com.laplacereader.services.ai.tools.MindmapNode
import com.laplacereader.services.ai.tools.MindmapOutlineParser
import com.laplacereader.services.ai.tools.MindmapResult
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private data class PositionedMindmapNode(
    val id: String,
    val label: String,
    val depth: Int,
    val rect: Rect,
    val parentAnchor: Offset?,
    val childAnchor: Offset?,
    val textLayout: TextLayoutResult
)

private data class ComputedMindmapLayout(
    val nodes: List<PositionedMindmapNode>,
    val width: Float,
    val height: Float
)

/**
 * 从 `mindmap_draw` 工具调用的输出或输入数据中弹性解析出 [MindmapResult]。
 */
fun parseMindmapFromToolCall(step: AIToolCall): MindmapResult? {
    val output = step.outputJson?.trim().orEmpty()
    if (output.isNotEmpty()) {
        runCatching {
            AIToolJson.json.decodeFromString<MindmapResult>(output)
        }.getOrNull()?.let { return it }

        runCatching {
            val obj = AIToolJson.parseObject(output)
            val title = AIToolJson.stringArg(obj, "title") ?: "思维导图"
            val outline = AIToolJson.stringArg(obj, "outline", "hierarchicalList", "hierarchical_list")
            if (!outline.isNullOrBlank()) {
                MindmapOutlineParser().parse(title = title, outline = outline)
            } else {
                null
            }
        }.getOrNull()?.let { return it }
    }

    val input = step.inputJson.trim()
    if (input.isNotEmpty()) {
        runCatching {
            val obj = AIToolJson.parseObject(input)
            val title = AIToolJson.stringArg(obj, "title") ?: "思维导图"
            val outline = AIToolJson.stringArg(obj, "hierarchicalList", "hierarchical_list", "outline")
            if (!outline.isNullOrBlank()) {
                MindmapOutlineParser().parse(title = title, outline = outline)
            } else {
                null
            }
        }.getOrNull()?.let { return it }
    }
    return null
}

/**
 * 极简思维导图预览卡片：无多余标题栏，点击即全屏展开可缩放/拖拽的原生画布。
 */
@Composable
fun MindmapCard(
    step: AIToolCall,
    modifier: Modifier = Modifier
) {
    val mindmap = remember(step.outputJson, step.inputJson) {
        parseMindmapFromToolCall(step)
    }

    if (mindmap == null) {
        GenericToolStepCard(step = step, modifier = modifier)
        return
    }

    val tokens = LocalLaPlaceTokens.current
    var showFullscreen by remember { mutableStateOf(false) }
    val tileShape = RoundedCornerShape(LaPlaceRadius.Hero)
    val tileBg = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerLow
    val expandBg = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerHigh

    Surface(
        onClick = { showFullscreen = true },
        modifier = modifier
            .fillMaxWidth()
            .height(176.dp),
        shape = tileShape,
        color = tileBg,
        border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            MindmapCanvas(
                mindmap = mindmap,
                modifier = Modifier.fillMaxSize(),
                interactive = false,
                showGrid = false,
                showControls = false
            )

            Surface(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(10.dp)
                    .size(32.dp),
                shape = CircleShape,
                color = expandBg,
                border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.OpenInFull,
                        contentDescription = "展开",
                        tint = if (tokens.isEInk) tokens.textPrimary else tokens.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    if (showFullscreen) {
        Dialog(
            onDismissRequest = { showFullscreen = false },
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false
            )
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(tokens.surfaceCanvas)
            ) {
                MindmapCanvas(
                    mindmap = mindmap,
                    modifier = Modifier.fillMaxSize(),
                    interactive = true,
                    showGrid = true,
                    showControls = true,
                    applyNavigationBarInset = true
                )

                Surface(
                    onClick = { showFullscreen = false },
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .statusBarsPadding()
                        .padding(start = 12.dp, top = 8.dp)
                        .size(48.dp),
                    shape = CircleShape,
                    color = expandBg,
                    border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                    tonalElevation = 0.dp,
                    shadowElevation = if (tokens.isEInk) 0.dp else 2.dp
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "关闭",
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * 原生 Jetpack Compose 交互式思维导图画布：
 * - 居中根节点向两侧均衡展开的胶囊节点树与平滑三次贝塞尔连线；
 * - 支持双指捏合缩放（0.4x – 3.5x）、单指平移及右下角极简缩放/复位胶囊。
 */
@Composable
fun MindmapCanvas(
    mindmap: MindmapResult,
    modifier: Modifier = Modifier,
    interactive: Boolean = true,
    showGrid: Boolean = interactive,
    showControls: Boolean = interactive,
    applyNavigationBarInset: Boolean = false
) {
    val tokens = LocalLaPlaceTokens.current
    val colorScheme = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    var userScale by remember(mindmap) { mutableFloatStateOf(1f) }
    var userPan by remember(mindmap) { mutableStateOf(Offset.Zero) }

    val layout = remember(mindmap.root, density) {
        computeMindmapTreeLayout(
            root = mindmap.root,
            textMeasurer = textMeasurer,
            densityScale = density.density
        )
    }

    val canvasBg = if (interactive) {
        tokens.surfaceCanvas
    } else {
        Color.Transparent
    }
    val level2Fill = colorScheme.surfaceContainerHigh
    val controlBg = if (tokens.isEInk) tokens.surfaceCanvas else colorScheme.surfaceContainerHigh

    Box(
        modifier = modifier
            .background(canvasBg)
            .clipToBounds()
    ) {
        val gestureModifier = if (interactive) {
            Modifier.pointerInput(mindmap) {
                detectTransformGestures { _, pan, zoom, _ ->
                    val nextScale = (userScale * zoom).coerceIn(0.4f, 3.5f)
                    userScale = nextScale
                    userPan = Offset(userPan.x + pan.x, userPan.y + pan.y)
                }
            }
        } else {
            Modifier
        }

        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .then(gestureModifier)
        ) {
            // 1. 细腻点阵底纹（全屏交互态可见，墨水屏关闭）
            if (showGrid && !tokens.isEInk) {
                val dotStep = 22.dp.toPx()
                val dotRadius = 1.dp.toPx()
                val dotColor = tokens.hairline
                var y = dotStep / 2f
                while (y < size.height) {
                    var x = dotStep / 2f
                    while (x < size.width) {
                        drawCircle(color = dotColor, radius = dotRadius, center = Offset(x, y))
                        x += dotStep
                    }
                    y += dotStep
                }
            }

            // 2. 适配当前视口的居中与缩放变换
            val edgePadding = if (interactive) 32.dp.toPx() else 14.dp.toPx()
            val availW = max(1f, size.width - edgePadding * 2f)
            val availH = max(1f, size.height - edgePadding * 2f)
            val fitScale = min(
                if (interactive) 1.15f else 1.0f,
                min(
                    max(0.24f, availW / max(1f, layout.width)),
                    max(0.24f, availH / max(1f, layout.height))
                )
            )
            val totalScale = fitScale * userScale
            val centeredX = (size.width - layout.width * totalScale) / 2f + userPan.x
            val centeredY = (size.height - layout.height * totalScale) / 2f + userPan.y

            withTransform({
                translate(left = centeredX, top = centeredY)
                scale(scaleX = totalScale, scaleY = totalScale, pivot = Offset.Zero)
            }) {
                // 3. 平滑三次贝塞尔连线
                val linkColor = if (tokens.isEInk) {
                    tokens.textPrimary
                } else {
                    tokens.accent.copy(alpha = 0.45f)
                }
                val linkWidth = (if (tokens.isEInk) 1.25f else 2f) * density.density

                for (node in layout.nodes) {
                    val start = node.parentAnchor ?: continue
                    val end = node.childAnchor ?: continue
                    val midX = (start.x + end.x) / 2f
                    val curve = Path().apply {
                        moveTo(start.x, start.y)
                        cubicTo(midX, start.y, midX, end.y, end.x, end.y)
                    }
                    drawPath(
                        path = curve,
                        color = linkColor,
                        style = Stroke(width = linkWidth, cap = StrokeCap.Round)
                    )
                }

                // 4. 胶囊节点与文字
                val eInkStroke = 1.25f * density.density
                for (node in layout.nodes) {
                    val pillRadius = node.rect.height / 2f
                    val corner = CornerRadius(pillRadius, pillRadius)

                    val textColor: Color = when {
                        tokens.isEInk && node.depth == 0 -> {
                            drawRoundRect(
                                color = tokens.textPrimary,
                                topLeft = node.rect.topLeft,
                                size = node.rect.size,
                                cornerRadius = corner
                            )
                            tokens.surfaceCanvas
                        }
                        tokens.isEInk -> {
                            drawRoundRect(
                                color = tokens.surfaceCanvas,
                                topLeft = node.rect.topLeft,
                                size = node.rect.size,
                                cornerRadius = corner
                            )
                            drawRoundRect(
                                color = tokens.textPrimary,
                                topLeft = node.rect.topLeft,
                                size = node.rect.size,
                                cornerRadius = corner,
                                style = Stroke(width = eInkStroke)
                            )
                            tokens.textPrimary
                        }
                        node.depth == 0 -> {
                            drawRoundRect(
                                color = tokens.accent,
                                topLeft = node.rect.topLeft,
                                size = node.rect.size,
                                cornerRadius = corner
                            )
                            tokens.onAccent
                        }
                        node.depth == 1 -> {
                            drawRoundRect(
                                color = tokens.accentContainer,
                                topLeft = node.rect.topLeft,
                                size = node.rect.size,
                                cornerRadius = corner
                            )
                            tokens.onAccentContainer
                        }
                        else -> {
                            drawRoundRect(
                                color = level2Fill,
                                topLeft = node.rect.topLeft,
                                size = node.rect.size,
                                cornerRadius = corner
                            )
                            tokens.textPrimary
                        }
                    }

                    val textX = node.rect.left + (node.rect.width - node.textLayout.size.width) / 2f
                    val textY = node.rect.top + (node.rect.height - node.textLayout.size.height) / 2f
                    drawText(
                        textLayoutResult = node.textLayout,
                        color = textColor,
                        topLeft = Offset(textX, textY)
                    )
                }
            }
        }

        // 右下角极简浮动缩放/复位胶囊
        if (showControls) {
            Surface(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .then(if (applyNavigationBarInset) Modifier.navigationBarsPadding() else Modifier)
                    .padding(end = 16.dp, bottom = 24.dp),
                shape = RoundedCornerShape(LaPlaceRadius.Card),
                color = controlBg,
                border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                tonalElevation = 0.dp,
                shadowElevation = if (tokens.isEInk) 0.dp else 3.dp
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    IconButton(
                        onClick = { userScale = (userScale * 1.2f).coerceIn(0.4f, 3.5f) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Add,
                            contentDescription = "放大",
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    LaPlaceDivider(modifier = Modifier.width(48.dp))
                    IconButton(
                        onClick = { userScale = (userScale * 0.82f).coerceIn(0.4f, 3.5f) },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Remove,
                            contentDescription = "缩小",
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    LaPlaceDivider(modifier = Modifier.width(48.dp))
                    IconButton(
                        onClick = {
                            userScale = 1f
                            userPan = Offset.Zero
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.CenterFocusStrong,
                            contentDescription = "重置",
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

private data class MeasuredNode(
    val node: MindmapNode,
    val depth: Int,
    val textLayout: TextLayoutResult,
    val boxSize: Size,
    val children: List<MeasuredNode>,
    val subtreeHeight: Float
)

private fun computeMindmapTreeLayout(
    root: MindmapNode,
    textMeasurer: TextMeasurer,
    densityScale: Float
): ComputedMindmapLayout {
    val hGap = 44f * densityScale
    val vGap = 14f * densityScale
    val padding = 20f * densityScale
    val minNodeW = 68f * densityScale
    val maxNodeW = 200f * densityScale
    val hPad = 16f * densityScale
    val vPad = 8f * densityScale

    fun measureTree(node: MindmapNode, depth: Int): MeasuredNode {
        val style = TextStyle(
            fontSize = when (depth) {
                0 -> 14.5.sp
                1 -> 12.5.sp
                else -> 11.5.sp
            },
            fontWeight = when (depth) {
                0 -> FontWeight.SemiBold
                1 -> FontWeight.Medium
                else -> FontWeight.Normal
            }
        )
        val maxTextWidth = (maxNodeW - hPad * 2f).roundToInt().coerceAtLeast(44)
        val textLayout = textMeasurer.measure(
            text = node.label,
            style = style,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            constraints = Constraints(maxWidth = maxTextWidth)
        )
        val boxW = (textLayout.size.width + hPad * 2f).coerceIn(minNodeW, maxNodeW)
        val minH = when (depth) {
            0 -> 38f * densityScale
            1 -> 32f * densityScale
            else -> 28f * densityScale
        }
        val boxH = max(minH, textLayout.size.height + vPad * 2f)
        val measuredChildren = node.children.map { measureTree(it, depth + 1) }
        val childrenHeight = if (measuredChildren.isEmpty()) {
            0f
        } else {
            measuredChildren.sumOf { it.subtreeHeight.toDouble() }.toFloat() +
                vGap * (measuredChildren.size - 1)
        }
        return MeasuredNode(
            node = node,
            depth = depth,
            textLayout = textLayout,
            boxSize = Size(boxW, boxH),
            children = measuredChildren,
            subtreeHeight = max(boxH, childrenHeight)
        )
    }

    val measuredRoot = measureTree(root, depth = 0)
    val rawNodes = mutableListOf<PositionedMindmapNode>()

    fun placeSubtree(
        item: MeasuredNode,
        anchorX: Float,
        topY: Float,
        direction: Int, // +1 rightward, -1 leftward
        parentAnchor: Offset
    ) {
        val centerY = topY + item.subtreeHeight / 2f
        val left = if (direction >= 0) anchorX else anchorX - item.boxSize.width
        val rect = Rect(
            offset = Offset(left, centerY - item.boxSize.height / 2f),
            size = item.boxSize
        )
        val childConnectAnchor = if (direction >= 0) {
            Offset(rect.left, rect.center.y)
        } else {
            Offset(rect.right, rect.center.y)
        }
        rawNodes.add(
            PositionedMindmapNode(
                id = item.node.id,
                label = item.node.label,
                depth = item.depth,
                rect = rect,
                parentAnchor = parentAnchor,
                childAnchor = childConnectAnchor,
                textLayout = item.textLayout
            )
        )

        if (item.children.isNotEmpty()) {
            val totalChildrenH = item.children.sumOf { it.subtreeHeight.toDouble() }.toFloat() +
                vGap * (item.children.size - 1)
            var childTop = centerY - totalChildrenH / 2f
            val nextParentAnchor = if (direction >= 0) {
                Offset(rect.right, rect.center.y)
            } else {
                Offset(rect.left, rect.center.y)
            }
            val nextAnchorX = if (direction >= 0) rect.right + hGap else rect.left - hGap
            for (child in item.children) {
                placeSubtree(
                    item = child,
                    anchorX = nextAnchorX,
                    topY = childTop,
                    direction = direction,
                    parentAnchor = nextParentAnchor
                )
                childTop += child.subtreeHeight + vGap
            }
        }
    }

    val rootChildren = measuredRoot.children
    if (rootChildren.size >= 2) {
        val split = rootChildren.size / 2
        val leftSide = rootChildren.take(split)
        val rightSide = rootChildren.drop(split)

        val leftTotalH = leftSide.sumOf { it.subtreeHeight.toDouble() }.toFloat() +
            vGap * max(0, leftSide.size - 1)
        val rightTotalH = rightSide.sumOf { it.subtreeHeight.toDouble() }.toFloat() +
            vGap * max(0, rightSide.size - 1)
        val totalH = max(measuredRoot.boxSize.height, max(leftTotalH, rightTotalH))
        val rootCenterY = totalH / 2f

        val rootRect = Rect(
            offset = Offset(0f, rootCenterY - measuredRoot.boxSize.height / 2f),
            size = measuredRoot.boxSize
        )
        rawNodes.add(
            PositionedMindmapNode(
                id = measuredRoot.node.id,
                label = measuredRoot.node.label,
                depth = 0,
                rect = rootRect,
                parentAnchor = null,
                childAnchor = null,
                textLayout = measuredRoot.textLayout
            )
        )

        val rootLeftAnchor = Offset(rootRect.left, rootRect.center.y)
        var leftTop = rootCenterY - leftTotalH / 2f
        for (child in leftSide) {
            placeSubtree(
                item = child,
                anchorX = rootRect.left - hGap,
                topY = leftTop,
                direction = -1,
                parentAnchor = rootLeftAnchor
            )
            leftTop += child.subtreeHeight + vGap
        }

        val rootRightAnchor = Offset(rootRect.right, rootRect.center.y)
        var rightTop = rootCenterY - rightTotalH / 2f
        for (child in rightSide) {
            placeSubtree(
                item = child,
                anchorX = rootRect.right + hGap,
                topY = rightTop,
                direction = +1,
                parentAnchor = rootRightAnchor
            )
            rightTop += child.subtreeHeight + vGap
        }
    } else {
        val rootCenterY = measuredRoot.subtreeHeight / 2f
        val rootRect = Rect(
            offset = Offset(0f, rootCenterY - measuredRoot.boxSize.height / 2f),
            size = measuredRoot.boxSize
        )
        rawNodes.add(
            PositionedMindmapNode(
                id = measuredRoot.node.id,
                label = measuredRoot.node.label,
                depth = 0,
                rect = rootRect,
                parentAnchor = null,
                childAnchor = null,
                textLayout = measuredRoot.textLayout
            )
        )
        val rootRightAnchor = Offset(rootRect.right, rootRect.center.y)
        var childTop = rootCenterY - (
            rootChildren.sumOf { it.subtreeHeight.toDouble() }.toFloat() +
                vGap * max(0, rootChildren.size - 1)
            ) / 2f
        for (child in rootChildren) {
            placeSubtree(
                item = child,
                anchorX = rootRect.right + hGap,
                topY = childTop,
                direction = +1,
                parentAnchor = rootRightAnchor
            )
            childTop += child.subtreeHeight + vGap
        }
    }

    val minX = rawNodes.minOfOrNull { it.rect.left } ?: 0f
    val minY = rawNodes.minOfOrNull { it.rect.top } ?: 0f
    val shiftX = padding - minX
    val shiftY = padding - minY
    val shiftOffset = Offset(shiftX, shiftY)

    val normalized = rawNodes.map { node ->
        node.copy(
            rect = node.rect.translate(shiftX, shiftY),
            parentAnchor = node.parentAnchor?.plus(shiftOffset),
            childAnchor = node.childAnchor?.plus(shiftOffset)
        )
    }

    val maxX = normalized.maxOfOrNull { it.rect.right } ?: (300f * densityScale)
    val maxY = normalized.maxOfOrNull { it.rect.bottom } ?: (180f * densityScale)

    return ComputedMindmapLayout(
        nodes = normalized,
        width = maxX + padding,
        height = maxY + padding
    )
}
