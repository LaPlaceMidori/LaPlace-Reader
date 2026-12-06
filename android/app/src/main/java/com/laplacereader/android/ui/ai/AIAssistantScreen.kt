package com.laplacereader.android.ui.ai

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.View
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Label
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.Toc
import androidx.compose.material.icons.rounded.AccountTree
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddComment
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.ChatBubbleOutline
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import com.laplacereader.android.designsystem.LaPlaceConfirmDialog
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceEmptyState
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LaPlaceSheetActionRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.android.ui.common.parseHexColor
import com.laplacereader.core.config.AppPreferences
import com.laplacereader.core.database.AIConversationRepository
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.model.AIChatConversation
import com.laplacereader.core.model.AIChatMessage
import com.laplacereader.core.model.AIMessageRole
import com.laplacereader.core.model.CodeHighlightTheme
import com.laplacereader.engine.render.CodeSyntaxHighlighter
import com.laplacereader.services.ai.AIAgentEvent
import com.laplacereader.services.ai.AIAgentRunner
import com.laplacereader.services.ai.AIPromptBuilder
import com.laplacereader.services.ai.tools.AIActiveReadingSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

private data class EmptySuggestionItem(
    val id: String,
    val label: String,
    val icon: ImageVector,
    val promptText: String
)

private val VISUAL_TOOL_NAMES = setOf("mindmap_draw", "bookshelf_organize", "apply_book_tags")

/**
 * 原生 AI 阅读助手页面（v2 极简原生 Android 15 / Gemini 风格）：
 * - 极简顶栏：历史对话入口 + 居中模型切换胶囊 + 新对话按钮；
 * - 空白态：星标 + 简短问候 + 底部 3–4 枚胶囊建议；
 * - 流式对话流：右对齐柔和胶囊用户气泡 + 画布直出纯文本 AI 回复 + 单行可折叠查阅/思考步骤
 *   + 极简思维导图预览卡片与单层无边框交互方案卡片。
 */
@OptIn(
    ExperimentalMaterial3Api::class,
    ExperimentalLayoutApi::class,
    ExperimentalFoundationApi::class
)
@Composable
fun AIAssistantScreen(
    aiRunner: AIAgentRunner,
    conversationRepository: AIConversationRepository,
    dbHelper: LaPlaceDatabaseHelper,
    preferences: AppPreferences,
    activeReadingContext: AIActiveReadingSnapshot? = null,
    initialPrompt: String? = null,
    onConsumeInitialPrompt: () -> Unit = {},
    onOpenSettingsAI: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val view = LocalView.current
    val scope = rememberCoroutineScope()

    val isInsideSheetOrDialog = remember(view) {
        generateSequence<Any>(view) { (it as? View)?.parent }
            .any { it is DialogWindowProvider }
    }

    val aiSettings by preferences.ai.collectAsState()
    val savedConversations by remember(conversationRepository) {
        conversationRepository.observeAll()
    }.collectAsState(initial = emptyList())

    val activeProvider = aiSettings.selectedProvider
    val chatFontSizeSp = aiSettings.chatFontSize.coerceIn(14.0, 22.0).toFloat().sp

    var dismissedContextBookId by remember { mutableStateOf<Long?>(null) }
    val effectiveReadingContext = activeReadingContext?.takeIf { it.book.id != dismissedContextBookId }

    var activeConversation by remember {
        mutableStateOf(
            AIChatConversation(
                id = UUID.randomUUID().toString(),
                title = "新对话",
                bookId = activeReadingContext?.book?.id,
                providerId = activeProvider?.id.orEmpty(),
                model = activeProvider?.model.orEmpty()
            )
        )
    }
    var inputText by remember { mutableStateOf("") }
    var isStreaming by remember { mutableStateOf(false) }
    var streamingMessage by remember { mutableStateOf<AIChatMessage?>(null) }
    var streamingJob by remember { mutableStateOf<Job?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    var showHistorySheet by remember { mutableStateOf(false) }
    var showModelSheet by remember { mutableStateOf(false) }
    var renamingConversation by remember { mutableStateOf<AIChatConversation?>(null) }
    var showClearAllDialog by remember { mutableStateOf(false) }

    // 同步活跃阅读上下文到 AI 工具仓库
    LaunchedEffect(effectiveReadingContext) {
        aiRunner.setActiveReadingSnapshot(effectiveReadingContext)
    }

    // 离开页面时取消流式任务
    DisposableEffect(Unit) {
        onDispose {
            streamingJob?.cancel()
        }
    }

    // 数据库同步更新当前对话
    LaunchedEffect(savedConversations, isStreaming) {
        if (!isStreaming) {
            val matched = savedConversations.firstOrNull { it.id == activeConversation.id }
            if (matched != null && matched.messages.size >= activeConversation.messages.size) {
                activeConversation = matched
            }
        }
    }

    val emptySuggestions = remember(aiSettings, effectiveReadingContext != null) {
        buildList {
            val enabledCustom = aiSettings.userPrompts
                .filter { it.enabled && it.content.isNotBlank() }
                .sortedWith(compareBy({ it.order }, { it.createTime }))

            if (effectiveReadingContext != null) {
                add(
                    EmptySuggestionItem(
                        id = "sum_chapter",
                        label = "总结本章",
                        icon = Icons.AutoMirrored.Rounded.Toc,
                        promptText = AIPromptBuilder.summaryChapterPrompt(aiSettings)
                    )
                )
                add(
                    EmptySuggestionItem(
                        id = "sum_book",
                        label = "总结全书",
                        icon = Icons.AutoMirrored.Rounded.MenuBook,
                        promptText = AIPromptBuilder.summaryBookPrompt(aiSettings)
                    )
                )
                add(
                    EmptySuggestionItem(
                        id = "mindmap",
                        label = "思维导图",
                        icon = Icons.Rounded.AccountTree,
                        promptText = AIPromptBuilder.mindmapPrompt(aiSettings)
                    )
                )
                enabledCustom.firstOrNull()?.let { custom ->
                    add(
                        EmptySuggestionItem(
                            id = "user_${custom.id}",
                            label = custom.name.take(6),
                            icon = Icons.Rounded.AutoAwesome,
                            promptText = custom.content
                        )
                    )
                }
            } else {
                add(
                    EmptySuggestionItem(
                        id = "organize",
                        label = "整理书架",
                        icon = Icons.Rounded.AutoStories,
                        promptText = "请查看我的书架藏书，为我规划一份清晰的书架分组整理方案。"
                    )
                )
                add(
                    EmptySuggestionItem(
                        id = "notes",
                        label = "回顾笔记",
                        icon = Icons.Rounded.EditNote,
                        promptText = "请帮我检索最近的读书笔记与高亮摘录，梳理核心思考脉络。"
                    )
                )
                add(
                    EmptySuggestionItem(
                        id = "tags",
                        label = "推荐标签",
                        icon = Icons.AutoMirrored.Rounded.Label,
                        promptText = "请查看我的书架与已有标签，为书籍设计一套统一的标签方案。"
                    )
                )
                val fourthCustom = enabledCustom.firstOrNull()
                if (fourthCustom != null) {
                    add(
                        EmptySuggestionItem(
                            id = "user_${fourthCustom.id}",
                            label = fourthCustom.name.take(6),
                            icon = Icons.Rounded.AutoAwesome,
                            promptText = fourthCustom.content
                        )
                    )
                } else {
                    add(
                        EmptySuggestionItem(
                            id = "mindmap",
                            label = "思维导图",
                            icon = Icons.Rounded.AccountTree,
                            promptText = AIPromptBuilder.mindmapPrompt(aiSettings)
                        )
                    )
                }
            }
        }
    }

    val displayedMessages: List<AIChatMessage> = remember(activeConversation.messages, streamingMessage) {
        val base = activeConversation.messages
        val live = streamingMessage
        if (live != null) base + live else base
    }

    val listState = rememberLazyListState()

    LaunchedEffect(
        displayedMessages.size,
        streamingMessage?.content?.length,
        streamingMessage?.toolCalls?.size
    ) {
        if (displayedMessages.isNotEmpty()) {
            listState.scrollToItem(displayedMessages.lastIndex)
        }
    }

    fun startNewConversation() {
        streamingJob?.cancel()
        streamingJob = null
        isStreaming = false
        streamingMessage = null
        errorMessage = null
        activeConversation = AIChatConversation(
            id = UUID.randomUUID().toString(),
            title = "新对话",
            bookId = effectiveReadingContext?.book?.id,
            providerId = activeProvider?.id.orEmpty(),
            model = activeProvider?.model.orEmpty()
        )
    }

    fun sendPrompt(
        rawText: String,
        baseConversation: AIChatConversation = activeConversation
    ) {
        val prompt = rawText.trim()
        if (prompt.isEmpty() || isStreaming) return
        val provider = aiSettings.selectedProvider
        if (provider == null) {
            errorMessage = "尚未配置 AI 模型"
            return
        }

        errorMessage = null
        if (rawText == inputText) {
            inputText = ""
        }

        val now = System.currentTimeMillis()
        val isFresh = baseConversation.messages.isEmpty()
        val nextTitle = if (isFresh && (baseConversation.title.isBlank() || baseConversation.title == "新对话")) {
            prompt.take(36)
        } else {
            baseConversation.title
        }

        val userMsg = AIChatMessage(
            conversationId = baseConversation.id,
            role = AIMessageRole.USER,
            content = prompt,
            timestamp = now
        )
        activeConversation = baseConversation.copy(
            title = nextTitle,
            providerId = provider.id,
            model = provider.model,
            updateTime = now,
            messages = baseConversation.messages + userMsg
        )

        isStreaming = true
        streamingMessage = AIChatMessage(
            conversationId = baseConversation.id,
            role = AIMessageRole.ASSISTANT,
            content = "",
            timestamp = System.currentTimeMillis()
        )

        val job = scope.launch {
            try {
                aiRunner.sendMessage(
                    userText = prompt,
                    conversation = baseConversation.copy(
                        title = nextTitle,
                        providerId = provider.id,
                        model = provider.model
                    ),
                    provider = provider,
                    enabledToolIds = aiSettings.enabledToolIds,
                    rpmLimit = aiSettings.rpmLimit,
                    persistToDatabase = true
                ).collect { event ->
                    when (event) {
                        is AIAgentEvent.MessageUpdated -> {
                            streamingMessage = event.message
                        }
                        is AIAgentEvent.Completed -> {
                            streamingMessage = null
                            activeConversation = activeConversation.copy(
                                messages = activeConversation.messages + event.message,
                                updateTime = System.currentTimeMillis()
                            )
                        }
                        is AIAgentEvent.TextDelta,
                        is AIAgentEvent.ReasoningDelta,
                        is AIAgentEvent.ToolStepUpdated -> Unit
                    }
                }
            } catch (_: CancellationException) {
                val partial = streamingMessage
                if (partial != null && (partial.content.isNotBlank() || partial.toolCalls.isNotEmpty())) {
                    val savedPartial = partial.copy(content = partial.content + "\n\n（已停止）")
                    activeConversation = activeConversation.copy(
                        messages = activeConversation.messages + savedPartial,
                        updateTime = System.currentTimeMillis()
                    )
                    withContext(Dispatchers.IO) {
                        runCatching { conversationRepository.appendMessage(savedPartial, activeConversation.id) }
                    }
                }
                streamingMessage = null
            } catch (t: Throwable) {
                streamingMessage = null
                errorMessage = t.message?.take(80) ?: "请求失败，请检查模型配置"
            } finally {
                isStreaming = false
                streamingJob = null
            }
        }
        streamingJob = job
    }

    fun regenerateAt(assistantIndex: Int) {
        if (isStreaming) return
        val msgs = activeConversation.messages
        if (assistantIndex !in msgs.indices) return
        var userIndex = -1
        for (i in (assistantIndex - 1) downTo 0) {
            if (msgs[i].role == AIMessageRole.USER) {
                userIndex = i
                break
            }
        }
        if (userIndex < 0) return
        val prompt = msgs[userIndex].content
        val trimmedConv = activeConversation.copy(messages = msgs.take(userIndex))
        sendPrompt(rawText = prompt, baseConversation = trimmedConv)
    }

    // 消费来自阅读器划词或快捷入口的初始提示词
    LaunchedEffect(initialPrompt) {
        val pending = initialPrompt?.trim()
        if (!pending.isNullOrEmpty()) {
            onConsumeInitialPrompt()
            if (aiSettings.selectedProvider != null) {
                sendPrompt(pending)
            } else {
                inputText = pending
                errorMessage = "尚未配置 AI 模型"
            }
        }
    }

    val activeModelLabel = remember(activeProvider) {
        activeProvider?.model?.trim()?.ifEmpty { null }
            ?: activeProvider?.title?.trim()?.ifEmpty { null }
            ?: "选择模型"
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(if (isInsideSheetOrDialog) Color.Transparent else tokens.surfaceCanvas)
            .imePadding()
    ) {
        // 1. 极简顶栏：历史按钮 + 居中模型切换胶囊 + 新对话按钮
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isInsideSheetOrDialog) Modifier else Modifier.statusBarsPadding())
                .height(60.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = { showHistorySheet = true },
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Menu,
                    contentDescription = "历史",
                    tint = tokens.textPrimary,
                    modifier = Modifier.size(24.dp)
                )
            }

            Box(
                modifier = Modifier.weight(1f),
                contentAlignment = Alignment.Center
            ) {
                Surface(
                    onClick = { showModelSheet = true },
                    shape = CircleShape,
                    color = Color.Transparent,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 40.dp)
                            .padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = activeModelLabel,
                            style = MaterialTheme.typography.titleMedium,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 200.dp)
                        )
                        Icon(
                            imageVector = Icons.Rounded.ExpandMore,
                            contentDescription = "切换模型",
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }

            IconButton(
                onClick = { startNewConversation() },
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.AddComment,
                    contentDescription = "新对话",
                    tint = tokens.textPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        // 2. 主内容区（空态或对话流）
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            if (displayedMessages.isEmpty()) {
                AIEmptyGreetingState(
                    hasReadingContext = effectiveReadingContext != null,
                    suggestions = emptySuggestions,
                    onSelectSuggestion = { item -> sendPrompt(item.promptText) }
                )
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = 20.dp,
                        end = 20.dp,
                        top = 8.dp,
                        bottom = 20.dp
                    ),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    itemsIndexed(displayedMessages, key = { _, msg -> msg.id }) { index, msg ->
                        val isStreamingThis = isStreaming && streamingMessage?.id == msg.id
                        AIChatTurnItem(
                            message = msg,
                            fontSize = chatFontSizeSp,
                            isStreamingThis = isStreamingThis,
                            dbHelper = dbHelper,
                            onCopyText = { copied ->
                                copyAiTextToClipboard(context, copied)
                                toast.success("已复制")
                            },
                            onRegenerate = { regenerateAt(index) }
                        )
                    }
                }
            }
        }

        // 3. 底部输入区：错误条（按需）+ 阅读上下文胶囊（按需）+ 完整胶囊输入框
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            errorMessage?.let { err ->
                Surface(
                    shape = RoundedCornerShape(LaPlaceRadius.Card),
                    color = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerHigh,
                    border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = tokens.resolveTint(tokens.danger),
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = err,
                            style = MaterialTheme.typography.bodySmall,
                            color = tokens.textPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (activeProvider == null) {
                            TextButton(
                                onClick = onOpenSettingsAI,
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                            ) {
                                Text("配置", color = tokens.accent)
                            }
                        }
                        IconButton(
                            onClick = { errorMessage = null },
                            modifier = Modifier.size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "关闭",
                                tint = tokens.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // 活跃阅读上下文单行可关闭胶囊（阅读器弹窗顶部已有书名胶囊，避免重复）
            if (effectiveReadingContext != null && !isInsideSheetOrDialog) {
                Surface(
                    shape = CircleShape,
                    color = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerLow,
                    border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    modifier = Modifier.padding(horizontal = 4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 32.dp)
                            .padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                            contentDescription = null,
                            tint = if (tokens.isEInk) tokens.textPrimary else tokens.accent,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = effectiveReadingContext.book.title,
                            style = MaterialTheme.typography.labelMedium,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.widthIn(max = 220.dp)
                        )
                        IconButton(
                            onClick = { dismissedContextBookId = effectiveReadingContext.book.id },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "移除",
                                tint = tokens.textSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }

            // 底部色阶胶囊输入框 + 发送/停止按钮
            val composerShape = RoundedCornerShape(28.dp)
            val composerBg = if (tokens.isEInk) {
                tokens.surfaceCanvas
            } else {
                MaterialTheme.colorScheme.surfaceContainerHigh
            }
            Surface(
                shape = composerShape,
                color = composerBg,
                border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(start = 20.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (inputText.isEmpty()) {
                            Text(
                                text = "问点什么",
                                style = MaterialTheme.typography.bodyLarge,
                                color = tokens.textSecondary,
                                maxLines = 1
                            )
                        }
                        BasicTextField(
                            value = inputText,
                            onValueChange = { inputText = it },
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = tokens.textPrimary
                            ),
                            maxLines = 5,
                            cursorBrush = SolidColor(tokens.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                            keyboardActions = KeyboardActions(
                                onSend = {
                                    if (!isStreaming && inputText.trim().isNotEmpty()) {
                                        sendPrompt(inputText)
                                    }
                                }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (isStreaming) {
                        Surface(
                            onClick = { streamingJob?.cancel() },
                            shape = CircleShape,
                            color = tokens.resolveTint(tokens.danger),
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.Stop,
                                    contentDescription = "停止",
                                    tint = tokens.onAccent,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    } else {
                        val canSend = inputText.trim().isNotEmpty()
                        val sendBg = when {
                            canSend -> tokens.accent
                            tokens.isEInk -> tokens.surfaceInset
                            else -> MaterialTheme.colorScheme.surfaceContainerHighest
                        }
                        Surface(
                            onClick = { sendPrompt(inputText) },
                            enabled = canSend,
                            shape = CircleShape,
                            color = sendBg,
                            modifier = Modifier.size(44.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Rounded.ArrowUpward,
                                    contentDescription = "发送",
                                    tint = if (canSend) tokens.onAccent else tokens.textTertiary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // 历史对话底部面板（仅标题 + 日期 + 删除，长按可重命名）
    if (showHistorySheet) {
        LaPlaceModalSheet(onDismissRequest = { showHistorySheet = false }) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "对话",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                IconButton(
                    onClick = {
                        startNewConversation()
                        showHistorySheet = false
                    },
                    modifier = Modifier.size(48.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = "新对话",
                        tint = tokens.textPrimary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                if (savedConversations.isNotEmpty()) {
                    IconButton(
                        onClick = { showClearAllDialog = true },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "清空",
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }
                }
            }

            if (savedConversations.isEmpty()) {
                LaPlaceEmptyState(
                    icon = Icons.Rounded.ChatBubbleOutline,
                    title = "暂无对话"
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                    contentPadding = PaddingValues(bottom = 8.dp)
                ) {
                    items(savedConversations, key = { it.id }) { conv ->
                        val isSelected = conv.id == activeConversation.id
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 56.dp)
                                .combinedClickable(
                                    onClick = {
                                        streamingJob?.cancel()
                                        streamingJob = null
                                        isStreaming = false
                                        streamingMessage = null
                                        errorMessage = null
                                        activeConversation = conv
                                        showHistorySheet = false
                                    },
                                    onLongClick = { renamingConversation = conv }
                                )
                                .padding(start = 24.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = conv.title.ifBlank { "新对话" },
                                style = MaterialTheme.typography.bodyLarge.copy(
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal
                                ),
                                color = if (isSelected && !tokens.isEInk) tokens.accent else tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = formatShortHistoryDate(conv.updateTime),
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = tokens.textSecondary,
                                maxLines = 1
                            )
                            IconButton(
                                onClick = {
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            conversationRepository.delete(conv.id)
                                        }
                                        if (activeConversation.id == conv.id) {
                                            startNewConversation()
                                        }
                                        toast.info("已删除")
                                    }
                                },
                                modifier = Modifier.size(40.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Close,
                                    contentDescription = "删除",
                                    tint = tokens.textTertiary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    // 模型 / 服务商切换面板
    if (showModelSheet) {
        val selectableProviders = remember(aiSettings.providers) {
            val enabled = aiSettings.providers.filter { it.enabled }
            enabled.ifEmpty { aiSettings.providers }
        }
        LaPlaceModalSheet(
            onDismissRequest = { showModelSheet = false },
            title = "模型"
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
            ) {
                items(selectableProviders, key = { it.id }) { provider ->
                    val isSelected = provider.id == activeProvider?.id
                    val primaryName = provider.model.trim().ifEmpty { provider.title }
                    val showTrailingTitle = provider.title.isNotBlank() &&
                        !provider.title.equals(primaryName, ignoreCase = true)

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .selectable(
                                selected = isSelected,
                                role = Role.RadioButton,
                                onClick = {
                                    preferences.updateAI { current ->
                                        current.copy(selectedProviderId = provider.id)
                                    }
                                    showModelSheet = false
                                }
                            )
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        RadioButton(
                            selected = isSelected,
                            onClick = null,
                            colors = RadioButtonDefaults.colors(
                                selectedColor = tokens.accent,
                                unselectedColor = tokens.textSecondary
                            )
                        )
                        Text(
                            text = primaryName,
                            style = MaterialTheme.typography.bodyLarge,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (showTrailingTitle) {
                            Text(
                                text = provider.title,
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            LaPlaceDivider(modifier = Modifier.padding(vertical = 4.dp))

            LaPlaceSheetActionRow(
                icon = Icons.Rounded.Settings,
                label = "AI 设置",
                onClick = {
                    showModelSheet = false
                    onOpenSettingsAI()
                }
            )
        }
    }

    // 重命名对话弹窗（长按历史行触发）
    renamingConversation?.let { conv ->
        var newTitle by remember(conv.id) { mutableStateOf(conv.title) }
        val dialogShape = RoundedCornerShape(LaPlaceRadius.Sheet)
        AlertDialog(
            onDismissRequest = { renamingConversation = null },
            shape = dialogShape,
            containerColor = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerHigh,
            titleContentColor = tokens.textPrimary,
            tonalElevation = 0.dp,
            title = { Text("重命名", style = MaterialTheme.typography.headlineSmall) },
            text = {
                OutlinedTextField(
                    value = newTitle,
                    onValueChange = { newTitle = it },
                    singleLine = true,
                    placeholder = { Text("标题") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(LaPlaceRadius.Control),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = tokens.accent,
                        unfocusedBorderColor = tokens.hairline
                    )
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cleaned = newTitle.trim().ifEmpty { "新对话" }
                        renamingConversation = null
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                conversationRepository.updateTitle(conv.id, cleaned)
                            }
                            if (activeConversation.id == conv.id) {
                                activeConversation = activeConversation.copy(title = cleaned)
                            }
                            toast.success("已更新")
                        }
                    }
                ) {
                    Text("保存", color = tokens.accent, fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { renamingConversation = null }) {
                    Text("取消", color = tokens.textSecondary)
                }
            }
        )
    }

    // 清空全部对话确认弹窗
    if (showClearAllDialog) {
        LaPlaceConfirmDialog(
            title = "清空全部对话？",
            confirmLabel = "清空",
            destructive = true,
            onConfirm = {
                showClearAllDialog = false
                showHistorySheet = false
                scope.launch {
                    withContext(Dispatchers.IO) {
                        conversationRepository.deleteAll()
                    }
                    startNewConversation()
                    toast.info("已清空")
                }
            },
            onDismiss = { showClearAllDialog = false }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AIEmptyGreetingState(
    hasReadingContext: Boolean,
    suggestions: List<EmptySuggestionItem>,
    onSelectSuggestion: (EmptySuggestionItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val greetingText = if (hasReadingContext) "问问这本书？" else "今天读点什么？"
    val greetingStyle = if (tokens.isEInk) {
        MaterialTheme.typography.headlineLarge.copy(
            fontWeight = FontWeight.Medium,
            color = tokens.textPrimary
        )
    } else {
        MaterialTheme.typography.headlineLarge.copy(
            fontWeight = FontWeight.Medium,
            brush = tokens.accentBrush
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(start = 20.dp, end = 20.dp, bottom = 12.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.Start
        ) {
            Icon(
                imageVector = Icons.Rounded.AutoAwesome,
                contentDescription = null,
                tint = if (tokens.isEInk) tokens.textPrimary else tokens.accent,
                modifier = Modifier.size(32.dp)
            )
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = greetingText,
                style = greetingStyle
            )
        }

        if (suggestions.isNotEmpty()) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                suggestions.forEach { item ->
                    Surface(
                        onClick = { onSelectSuggestion(item) },
                        shape = CircleShape,
                        color = if (tokens.isEInk) {
                            tokens.surfaceCanvas
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = BorderStroke(
                            width = if (tokens.isEInk) 1.25.dp else 1.dp,
                            color = tokens.hairline
                        ),
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 40.dp)
                                .padding(start = 12.dp, end = 16.dp, top = 8.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                tint = if (tokens.isEInk) tokens.textPrimary else tokens.accent,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = item.label,
                                style = MaterialTheme.typography.labelLarge,
                                color = tokens.textPrimary,
                                maxLines = 1
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AIChatTurnItem(
    message: AIChatMessage,
    fontSize: TextUnit,
    isStreamingThis: Boolean,
    dbHelper: LaPlaceDatabaseHelper,
    onCopyText: (String) -> Unit,
    onRegenerate: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current

    if (message.role == AIMessageRole.USER) {
        val bubbleBg = if (tokens.isEInk) {
            tokens.surfaceCanvas
        } else {
            MaterialTheme.colorScheme.surfaceContainerHigh
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 300.dp),
                shape = RoundedCornerShape(
                    topStart = 20.dp,
                    topEnd = 20.dp,
                    bottomStart = 20.dp,
                    bottomEnd = 4.dp
                ),
                color = bubbleBg,
                border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
                SelectionContainer {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = fontSize,
                            lineHeight = (fontSize.value * 1.48f).sp
                        ),
                        color = tokens.textPrimary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                    )
                }
            }
        }
        return
    }

    // AI 回复：纯文本直接平铺于画布，彻底消除多层卡片嵌套
    val backgroundSteps = remember(message.toolCalls) {
        message.toolCalls.filterNot { it.toolName in VISUAL_TOOL_NAMES }
    }
    val mindmapSteps = remember(message.toolCalls) {
        message.toolCalls.filter { it.toolName == "mindmap_draw" }
    }
    val planSteps = remember(message.toolCalls) {
        message.toolCalls.filter {
            it.toolName == "bookshelf_organize" || it.toolName == "apply_book_tags"
        }
    }
    val reasoning = message.reasoningContent?.trim().orEmpty()

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. 单行可折叠思考 / 查阅步骤
        if (reasoning.isNotEmpty() || backgroundSteps.isNotEmpty()) {
            AIToolStepsAccordion(
                reasoning = reasoning.takeIf { it.isNotEmpty() },
                steps = backgroundSteps,
                isStreaming = isStreamingThis && message.content.isEmpty()
            )
        }

        // 2. 思维导图预览卡片（如调用了 mindmap_draw）
        mindmapSteps.forEach { step ->
            MindmapCard(step = step)
        }

        // 3. 原生 Markdown 回复正文直接铺于画布
        if (message.content.isNotBlank()) {
            SelectionContainer {
                AIMarkdownContent(
                    markdown = message.content,
                    fontSize = fontSize,
                    onCopyCode = onCopyText
                )
            }
        } else if (isStreamingThis && reasoning.isEmpty() && message.toolCalls.isEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(14.dp),
                    color = tokens.accent,
                    strokeWidth = 1.8.dp
                )
                Text(
                    text = "思考中…",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary
                )
            }
        }

        // 4. 交互式整理 / 标签方案卡片
        planSteps.forEach { step ->
            when (step.toolName) {
                "bookshelf_organize" -> BookshelfOrganizePlanCard(
                    step = step,
                    dbHelper = dbHelper
                )
                "apply_book_tags" -> ApplyBookTagsPlanCard(
                    step = step,
                    dbHelper = dbHelper
                )
            }
        }

        // 5. 底部安静图标操作行（复制 / 重新生成）
        if (!isStreamingThis && (message.content.isNotBlank() || planSteps.isNotEmpty() || mindmapSteps.isNotEmpty())) {
            Row(
                modifier = Modifier.offset(x = (-10).dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (message.content.isNotBlank()) {
                    IconButton(
                        onClick = { onCopyText(message.content) },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ContentCopy,
                            contentDescription = "复制",
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                IconButton(
                    onClick = onRegenerate,
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "重新生成",
                        tint = tokens.textSecondary,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }
    }
}

// MARK: - 原生 Jetpack Compose Markdown 渲染引擎

private sealed class MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock()
    data class Paragraph(val text: String) : MarkdownBlock()
    data class BulletItem(val marker: String, val text: String) : MarkdownBlock()
    data class Quote(val text: String) : MarkdownBlock()
    data class CodeFence(val language: String?, val code: String) : MarkdownBlock()
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock()
    data object HorizontalRule : MarkdownBlock()
}

@Composable
private fun AIMarkdownContent(
    markdown: String,
    fontSize: TextUnit,
    onCopyCode: (String) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    val bodyLineHeight = (fontSize.value * 1.62f).sp

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        blocks.forEach { block ->
            when (block) {
                is MarkdownBlock.Heading -> {
                    val headingSp = when (block.level) {
                        1 -> (fontSize.value + 5f).sp
                        2 -> (fontSize.value + 3f).sp
                        3 -> (fontSize.value + 1.5f).sp
                        else -> fontSize
                    }
                    Text(
                        text = renderInlineMarkdown(block.text, tokens.accent, tokens.surfaceInset),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontSize = headingSp,
                            fontWeight = FontWeight.SemiBold,
                            lineHeight = (headingSp.value * 1.38f).sp
                        ),
                        color = tokens.textPrimary
                    )
                }
                is MarkdownBlock.Paragraph -> {
                    Text(
                        text = renderInlineMarkdown(block.text, tokens.accent, tokens.surfaceInset),
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontSize = fontSize,
                            lineHeight = bodyLineHeight
                        ),
                        color = tokens.textPrimary
                    )
                }
                is MarkdownBlock.BulletItem -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Text(
                            text = block.marker,
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = fontSize,
                                lineHeight = bodyLineHeight,
                                fontWeight = FontWeight.Medium
                            ),
                            color = tokens.accent
                        )
                        Text(
                            text = renderInlineMarkdown(block.text, tokens.accent, tokens.surfaceInset),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = fontSize,
                                lineHeight = bodyLineHeight
                            ),
                            color = tokens.textPrimary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MarkdownBlock.Quote -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(IntrinsicSize.Min)
                            .padding(vertical = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .width(3.dp)
                                .fillMaxHeight()
                                .clip(CircleShape)
                                .background(if (tokens.isEInk) tokens.textPrimary else tokens.accent.copy(alpha = 0.6f))
                        )
                        Text(
                            text = renderInlineMarkdown(block.text, tokens.accent, tokens.surfaceInset),
                            style = MaterialTheme.typography.bodyLarge.copy(
                                fontSize = fontSize,
                                lineHeight = bodyLineHeight,
                                fontStyle = FontStyle.Italic
                            ),
                            color = tokens.textSecondary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
                is MarkdownBlock.CodeFence -> {
                    HighlightedCodeBlockCard(
                        code = block.code,
                        language = block.language,
                        onCopy = { onCopyCode(block.code) }
                    )
                }
                is MarkdownBlock.Table -> {
                    MarkdownTableBlock(headers = block.headers, rows = block.rows)
                }
                MarkdownBlock.HorizontalRule -> {
                    LaPlaceDivider(modifier = Modifier.padding(vertical = 4.dp))
                }
            }
        }
    }
}

@Composable
private fun HighlightedCodeBlockCard(
    code: String,
    language: String?,
    onCopy: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val palette = remember(tokens.isDark) {
        CodeSyntaxHighlighter.palette(CodeHighlightTheme.AUTO, isDarkTheme = tokens.isDark)
    }
    val highlightedText: AnnotatedString = remember(code, language, palette, tokens.isEInk, tokens.textPrimary) {
        if (tokens.isEInk) {
            AnnotatedString(code)
        } else {
            val syntaxTokens = CodeSyntaxHighlighter.highlight(
                code = code,
                language = language,
                palette = palette
            )
            val baseColor = parseHexColor(palette.textColorHex, fallback = tokens.textPrimary)
            buildAnnotatedString {
                append(code)
                addStyle(SpanStyle(color = baseColor), 0, code.length)
                for (tok in syntaxTokens) {
                    val safeStart = tok.start.coerceIn(0, code.length)
                    val safeEnd = tok.end.coerceIn(safeStart, code.length)
                    if (safeStart < safeEnd) {
                        addStyle(
                            SpanStyle(
                                color = parseHexColor(tok.colorHex, fallback = baseColor),
                                fontWeight = if (tok.isBold) FontWeight.SemiBold else FontWeight.Normal,
                                fontStyle = if (tok.isItalic) FontStyle.Italic else FontStyle.Normal
                            ),
                            safeStart,
                            safeEnd
                        )
                    }
                }
            }
        }
    }

    val bgColor = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }
    val shape = RoundedCornerShape(LaPlaceRadius.Card)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(bgColor)
            .then(
                if (tokens.isEInk) {
                    Modifier.border(1.25.dp, tokens.hairline, shape)
                } else {
                    Modifier
                }
            )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 6.dp, top = 4.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = language?.takeIf { it.isNotBlank() }?.uppercase() ?: "代码",
                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                color = tokens.textSecondary
            )
            IconButton(
                onClick = onCopy,
                modifier = Modifier.size(34.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.ContentCopy,
                    contentDescription = "复制",
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(start = 14.dp, end = 14.dp, bottom = 14.dp, top = 2.dp)
        ) {
            Text(
                text = highlightedText,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.5.sp,
                    lineHeight = 19.sp
                )
            )
        }
    }
}

@Composable
private fun MarkdownTableBlock(
    headers: List<String>,
    rows: List<List<String>>
) {
    val tokens = LocalLaPlaceTokens.current
    val shape = RoundedCornerShape(LaPlaceRadius.Control)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .clip(shape)
            .background(if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerLow)
            .then(
                if (tokens.isEInk) Modifier.border(1.25.dp, tokens.hairline, shape) else Modifier
            )
    ) {
        if (headers.isNotEmpty()) {
            Row {
                headers.forEach { cell ->
                    Text(
                        text = cell,
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textPrimary,
                        modifier = Modifier
                            .widthIn(min = 84.dp, max = 200.dp)
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                    )
                }
            }
            LaPlaceDivider()
        }
        rows.forEachIndexed { idx, row ->
            Row {
                row.forEach { cell ->
                    Text(
                        text = cell,
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.textSecondary,
                        modifier = Modifier
                            .widthIn(min = 84.dp, max = 200.dp)
                            .padding(horizontal = 12.dp, vertical = 7.dp)
                    )
                }
            }
            if (idx < rows.lastIndex) {
                LaPlaceDivider(color = tokens.hairline.copy(alpha = 0.55f))
            }
        }
    }
}

private fun parseMarkdownBlocks(raw: String): List<MarkdownBlock> {
    val lines = raw.replace("\r\n", "\n").replace("\r", "\n").split("\n")
    val result = mutableListOf<MarkdownBlock>()
    var i = 0

    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()

        if (trimmed.isEmpty()) {
            i++
            continue
        }

        if (trimmed.startsWith("```")) {
            val lang = trimmed.removePrefix("```").trim().ifEmpty { null }
            val codeLines = mutableListOf<String>()
            i++
            while (i < lines.size && !lines[i].trim().startsWith("```")) {
                codeLines.add(lines[i])
                i++
            }
            if (i < lines.size) i++
            result.add(MarkdownBlock.CodeFence(language = lang, code = codeLines.joinToString("\n")))
            continue
        }

        if (trimmed == "---" || trimmed == "***" || trimmed == "___") {
            result.add(MarkdownBlock.HorizontalRule)
            i++
            continue
        }

        val headingMatch = Regex("""^(#{1,4})\s+(.+)$""").matchEntire(trimmed)
        if (headingMatch != null) {
            result.add(MarkdownBlock.Heading(headingMatch.groupValues[1].length, headingMatch.groupValues[2].trim()))
            i++
            continue
        }

        if (trimmed.startsWith("|") && trimmed.endsWith("|") && i + 1 < lines.size &&
            lines[i + 1].trim().matches(Regex("""^\|[\s:|\-]+\|$"""))
        ) {
            val headers = splitTableRow(trimmed)
            i += 2
            val tableRows = mutableListOf<List<String>>()
            while (i < lines.size && lines[i].trim().startsWith("|")) {
                tableRows.add(splitTableRow(lines[i].trim()))
                i++
            }
            result.add(MarkdownBlock.Table(headers = headers, rows = tableRows))
            continue
        }

        if (trimmed.startsWith(">")) {
            val quoteLines = mutableListOf<String>()
            while (i < lines.size && lines[i].trim().startsWith(">")) {
                quoteLines.add(lines[i].trim().removePrefix(">").trim())
                i++
            }
            result.add(MarkdownBlock.Quote(quoteLines.joinToString("\n")))
            continue
        }

        val bulletMatch = Regex("""^[-*+•]\s+(.+)$""").matchEntire(trimmed)
        if (bulletMatch != null) {
            result.add(MarkdownBlock.BulletItem("•", bulletMatch.groupValues[1]))
            i++
            continue
        }

        val orderedMatch = Regex("""^(\d+[.)])\s+(.+)$""").matchEntire(trimmed)
        if (orderedMatch != null) {
            result.add(MarkdownBlock.BulletItem(orderedMatch.groupValues[1], orderedMatch.groupValues[2]))
            i++
            continue
        }

        val paraLines = mutableListOf<String>()
        while (i < lines.size) {
            val cur = lines[i].trim()
            if (cur.isEmpty() ||
                cur.startsWith("```") ||
                cur.startsWith("#") ||
                cur.startsWith(">") ||
                cur == "---" || cur == "***" || cur == "___" ||
                cur.matches(Regex("""^[-*+•]\s+.+$""")) ||
                cur.matches(Regex("""^\d+[.)]\s+.+$""")) ||
                (cur.startsWith("|") && cur.endsWith("|"))
            ) {
                break
            }
            paraLines.add(lines[i].trimEnd())
            i++
        }
        if (paraLines.isNotEmpty()) {
            result.add(MarkdownBlock.Paragraph(paraLines.joinToString("\n")))
        } else {
            i++
        }
    }
    return result
}

private fun splitTableRow(line: String): List<String> =
    line.trim().removePrefix("|").removeSuffix("|").split("|").map { it.trim() }

private fun renderInlineMarkdown(
    text: String,
    accentColor: Color,
    codeBg: Color
): AnnotatedString = buildAnnotatedString {
    var i = 0
    val n = text.length
    while (i < n) {
        when {
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    val start = length
                    append(text.substring(i + 1, end))
                    addStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            background = codeBg,
                            color = accentColor
                        ),
                        start,
                        length
                    )
                    i = end + 1
                } else {
                    append(text[i])
                    i++
                }
            }
            i + 1 < n && text[i] == '*' && text[i + 1] == '*' -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    val start = length
                    append(text.substring(i + 2, end))
                    addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
                    i = end + 2
                } else {
                    append("**")
                    i += 2
                }
            }
            i + 1 < n && text[i] == '~' && text[i + 1] == '~' -> {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    val start = length
                    append(text.substring(i + 2, end))
                    addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), start, length)
                    i = end + 2
                } else {
                    append("~~")
                    i += 2
                }
            }
            text[i] == '*' -> {
                val end = text.indexOf('*', i + 1)
                if (end > i + 1) {
                    val start = length
                    append(text.substring(i + 1, end))
                    addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, length)
                    i = end + 1
                } else {
                    append('*')
                    i++
                }
            }
            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i + 1 && closeBracket + 1 < n && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket + 2) {
                        val label = text.substring(i + 1, closeBracket)
                        val start = length
                        append(label)
                        addStyle(
                            SpanStyle(
                                color = accentColor,
                                textDecoration = TextDecoration.Underline
                            ),
                            start,
                            length
                        )
                        i = closeParen + 1
                        continue
                    }
                }
                append(text[i])
                i++
            }
            else -> {
                append(text[i])
                i++
            }
        }
    }
}

private fun formatShortHistoryDate(epochMillis: Long): String {
    if (epochMillis <= 0L) return ""
    val zone = ZoneId.systemDefault()
    val target = Instant.ofEpochMilli(epochMillis).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    val days = ChronoUnit.DAYS.between(target, today)
    return when {
        days == 0L -> "今天"
        days == 1L -> "昨天"
        target.year == today.year -> "${target.monthValue}/${target.dayOfMonth}"
        else -> "${target.year}/${target.monthValue}/${target.dayOfMonth}"
    }
}

private fun copyAiTextToClipboard(context: Context, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText("LaPlace AI", text))
}
