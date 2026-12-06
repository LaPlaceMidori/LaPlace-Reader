package com.laplacereader.android.ui.settings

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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplacereader.android.designsystem.LaPlaceConfirmDialog
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceRadioDialog
import com.laplacereader.android.designsystem.LaPlaceSectionLabel
import com.laplacereader.android.designsystem.LaPlaceSegmentedRow
import com.laplacereader.android.designsystem.LaPlaceSwitchRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.core.config.AISettings
import com.laplacereader.core.model.AIAPIKeyEntry
import com.laplacereader.core.model.AICustomPrompt
import com.laplacereader.core.model.AIProtocol
import com.laplacereader.core.model.AIProviderConfig
import com.laplacereader.core.model.AIReasoningEffort
import com.laplacereader.core.model.BuiltInPromptKind
import com.laplacereader.services.ai.AIKeyRotator
import com.laplacereader.services.ai.tools.AIToolRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.util.UUID

private data class AIToolCategory(
    val title: String,
    val toolIds: List<String>
)

private val AI_TOOL_CATEGORIES = listOf(
    AIToolCategory("通用", listOf("calculator", "current_time", "mindmap_draw")),
    AIToolCategory(
        "书库",
        listOf("book_content_search", "bookshelf_lookup", "bookshelf_organize", "notes_search", "reading_history")
    ),
    AIToolCategory(
        "阅读",
        listOf("current_reading_metadata", "current_book_toc", "current_chapter_content", "chapter_content_by_href")
    ),
    AIToolCategory("标签", listOf("tags_list", "books_tags_list", "apply_book_tags"))
)

/**
 * 11 AI：极简 6 行列表主页面，服务商、模型、API 密钥、提示词、工具均通过原生底部面板操作。
 */
@Composable
internal fun AIConfigSettingsPane(deps: SettingsDependencies) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current

    val aiSettings by deps.preferences.ai.collectAsState()
    val activeProvider = aiSettings.selectedProvider ?: aiSettings.providers.firstOrNull()

    var showProviderSheet by remember { mutableStateOf(false) }
    var showAddProviderSheet by remember { mutableStateOf(false) }
    var pendingDeleteProvider by remember { mutableStateOf<AIProviderConfig?>(null) }
    var showModelSheet by remember { mutableStateOf(false) }
    var showKeySheet by remember { mutableStateOf(false) }
    var showPromptsSheet by remember { mutableStateOf(false) }
    var showToolsSheet by remember { mutableStateOf(false) }

    fun updateProvider(providerId: String, transform: (AIProviderConfig) -> AIProviderConfig) {
        deps.preferences.updateAI { current ->
            current.copy(
                providers = current.providers.map { p ->
                    if (p.id == providerId) transform(p) else p
                }
            )
        }
    }

    val keyStatusText = remember(activeProvider, activeProvider?.keys) {
        if (activeProvider == null) {
            "未设置"
        } else {
            val validCount = activeProvider.keys.count { entry ->
                entry.enabled && !entry.resolvedSecret(deps.secretStore).isNullOrBlank()
            }
            when {
                validCount > 1 -> "已设置 · $validCount 个"
                validCount == 1 -> "已设置"
                AIKeyRotator.isKeylessLocalProvider(activeProvider) -> "无需密钥"
                else -> "未设置"
            }
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        LaPlaceListRow(
            title = "服务商",
            subtitle = activeProvider?.title ?: "未配置",
            onClick = { showProviderSheet = true }
        )
        LaPlaceListRow(
            title = "模型",
            subtitle = activeProvider?.model?.ifBlank { "未选择" } ?: "未选择",
            onClick = { if (activeProvider != null) showModelSheet = true }
        )
        LaPlaceListRow(
            title = "API 密钥",
            subtitle = keyStatusText,
            onClick = { if (activeProvider != null) showKeySheet = true }
        )

        SettingsSubDivider()

        LaPlaceListRow(
            title = "提示词",
            trailing = { SettingsChevron() },
            onClick = { showPromptsSheet = true }
        )
        LaPlaceListRow(
            title = "工具",
            trailing = { SettingsChevron() },
            onClick = { showToolsSheet = true }
        )

        SettingsSubDivider()

        LaPlaceSwitchRow(
            title = "前情回顾",
            checked = aiSettings.autoSummaryPreviousContent,
            onCheckedChange = { enabled ->
                deps.preferences.updateAI { it.copy(autoSummaryPreviousContent = enabled) }
            }
        )
    }

    // 1. 服务商单选底部面板
    if (showProviderSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showProviderSheet = false },
            title = "服务商"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                aiSettings.providers.forEach { provider ->
                    val isSelected = provider.id == activeProvider?.id
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsSheetRadioRow(
                            label = provider.title,
                            selected = isSelected,
                            radioAtEnd = true,
                            leading = {
                                ProviderInitialAvatar(provider = provider)
                            },
                            onClick = {
                                deps.preferences.updateAI { current ->
                                    current.copy(
                                        selectedProviderId = provider.id,
                                        providers = current.providers.map { p ->
                                            p.copy(
                                                isDefault = p.id == provider.id,
                                                enabled = if (p.id == provider.id) true else p.enabled
                                            )
                                        }
                                    )
                                }
                                showProviderSheet = false
                            },
                            modifier = Modifier.weight(1f)
                        )
                        if (!provider.isBuiltin) {
                            IconButton(
                                onClick = {
                                    showProviderSheet = false
                                    pendingDeleteProvider = provider
                                },
                                modifier = Modifier.padding(end = 8.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.DeleteOutline,
                                    contentDescription = "删除",
                                    tint = tokens.resolveTint(tokens.danger),
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
            SettingsSubDivider(horizontalInset = true)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable {
                        showProviderSheet = false
                        showAddProviderSheet = true
                    }
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier.size(40.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        tint = tokens.accent,
                        modifier = Modifier.size(24.dp)
                    )
                }
                Text(
                    text = "自定义",
                    style = MaterialTheme.typography.bodyLarge,
                    color = tokens.accent
                )
            }
        }
    }

    // 自定义服务商编辑器
    if (showAddProviderSheet) {
        AddCustomProviderSheet(
            onSave = { custom ->
                deps.preferences.updateAI { current ->
                    current.copy(
                        selectedProviderId = custom.id,
                        providers = current.providers.map { it.copy(isDefault = false) } + custom
                    )
                }
                showAddProviderSheet = false
                toast.success("已添加")
            },
            onDismiss = { showAddProviderSheet = false }
        )
    }

    // 删除自定义服务商确认
    val toDelete = pendingDeleteProvider
    if (toDelete != null) {
        LaPlaceConfirmDialog(
            title = "删除「${toDelete.title}」？",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = {
                toDelete.keys.forEach { k -> runCatching { deps.secretStore.delete(k.effectiveKeyRef) } }
                deps.preferences.updateAI { current ->
                    val remaining = current.providers.filterNot { it.id == toDelete.id }
                    val nextId = if (current.selectedProviderId == toDelete.id) {
                        remaining.firstOrNull()?.id.orEmpty()
                    } else {
                        current.selectedProviderId
                    }
                    current.copy(
                        providers = remaining.map { it.copy(isDefault = it.id == nextId) },
                        selectedProviderId = nextId
                    )
                }
                pendingDeleteProvider = null
                toast.info("已删除")
            },
            onDismiss = { pendingDeleteProvider = null }
        )
    }

    // 2. 模型拉取与选择底部面板
    if (showModelSheet && activeProvider != null) {
        AIModelEditorSheet(
            deps = deps,
            provider = activeProvider,
            onSave = { modelId, baseUrl, reasoningEffort ->
                updateProvider(activeProvider.id) {
                    it.copy(
                        model = modelId.trim().ifEmpty { it.model },
                        baseURL = baseUrl.trim().ifEmpty { it.baseURL },
                        reasoningEffort = reasoningEffort
                    )
                }
                showModelSheet = false
                toast.success("已保存")
            },
            onDismiss = { showModelSheet = false }
        )
    }

    // 3. API 密钥管理与测试底部面板
    if (showKeySheet && activeProvider != null) {
        AIApiKeyEditorSheet(
            deps = deps,
            aiSettings = aiSettings,
            provider = activeProvider,
            onUpdateProvider = { transform -> updateProvider(activeProvider.id, transform) },
            onDismiss = { showKeySheet = false }
        )
    }

    // 4. 提示词管理底部面板
    if (showPromptsSheet) {
        AIPromptsSheet(
            deps = deps,
            aiSettings = aiSettings,
            onDismiss = { showPromptsSheet = false }
        )
    }

    // 5. 15 个工具开关底部面板
    if (showToolsSheet) {
        AIToolsSheet(
            deps = deps,
            aiSettings = aiSettings,
            onDismiss = { showToolsSheet = false }
        )
    }
}

@Composable
private fun ProviderInitialAvatar(provider: AIProviderConfig) {
    val tokens = LocalLaPlaceTokens.current
    val (bgColor, label) = when (provider.id.lowercase()) {
        "openai" -> Color(0xFF10A37F) to "O"
        "claude" -> Color(0xFFD97757) to "C"
        "gemini" -> Color(0xFF4285F4) to "G"
        "deepseek" -> Color(0xFF4D6BFE) to "D"
        "openrouter" -> Color(0xFF4E4DC4) to "R"
        "requesty" -> Color(0xFF0D9488) to "Q"
        "dashscope" -> Color(0xFF615CED) to "通"
        "ollama" -> Color(0xFF374151) to "L"
        else -> tokens.accent to provider.title.trim().firstOrNull()?.uppercaseChar()?.toString().orEmpty().ifEmpty { "A" }
    }

    val resolvedBg = if (tokens.isEInk) tokens.surfaceCanvas else bgColor
    val resolvedFg = if (tokens.isEInk) tokens.textPrimary else Color.White

    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(resolvedBg)
            .then(
                if (tokens.isEInk) {
                    Modifier.border(1.25.dp, tokens.hairline, CircleShape)
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = resolvedFg
        )
    }
}

@Composable
private fun AddCustomProviderSheet(
    onSave: (AIProviderConfig) -> Unit,
    onDismiss: () -> Unit
) {
    var title by remember { mutableStateOf("") }
    var protocol by remember { mutableStateOf(AIProtocol.OPENAI) }
    var baseUrl by remember { mutableStateOf("https://api.openai.com/v1") }
    var model by remember { mutableStateOf("gpt-4o-mini") }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "自定义服务商"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SettingsOutlinedField(
                value = title,
                onValueChange = { title = it },
                label = "名称",
                placeholder = "自定义服务商"
            )
            LaPlaceSegmentedRow(
                options = AIProtocol.entries,
                selected = protocol,
                labelOf = {
                    when (it) {
                        AIProtocol.OPENAI -> "OpenAI"
                        AIProtocol.CLAUDE -> "Claude"
                        AIProtocol.GEMINI -> "Gemini"
                    }
                },
                onSelect = { protocol = it }
            )
            SettingsOutlinedField(
                value = baseUrl,
                onValueChange = { baseUrl = it },
                label = "地址",
                monospace = true
            )
            SettingsOutlinedField(
                value = model,
                onValueChange = { model = it },
                label = "模型",
                monospace = true
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                TextButton(onClick = onDismiss) {
                    Text("取消")
                }
                SettingsFilledPillButton(
                    text = "保存",
                    enabled = baseUrl.trim().isNotEmpty() && model.trim().isNotEmpty(),
                    onClick = {
                        onSave(
                            AIProviderConfig(
                                id = "custom_${UUID.randomUUID().toString().take(8)}",
                                title = title.trim().ifEmpty { "自定义" },
                                protocolType = protocol,
                                baseURL = baseUrl.trim(),
                                model = model.trim(),
                                enabled = true,
                                isBuiltin = false,
                                isDefault = true
                            )
                        )
                    }
                )
            }
        }
    }
}

@Composable
private fun AIModelEditorSheet(
    deps: SettingsDependencies,
    provider: AIProviderConfig,
    onSave: (model: String, baseUrl: String, effort: AIReasoningEffort) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    var draftModel by remember(provider.id) { mutableStateOf(provider.model) }
    var draftBaseUrl by remember(provider.id) { mutableStateOf(provider.baseURL) }
    var draftEffort by remember(provider.id) { mutableStateOf(provider.reasoningEffort) }
    var fetchedModels by remember(provider.id) { mutableStateOf<List<String>>(emptyList()) }
    var isFetching by remember(provider.id) { mutableStateOf(false) }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "模型"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SettingsOutlinedField(
                    value = draftModel,
                    onValueChange = { draftModel = it },
                    label = "模型",
                    monospace = true,
                    modifier = Modifier.weight(1f)
                )
                SettingsOutlinedPillButton(
                    text = "拉取",
                    loading = isFetching,
                    onClick = {
                        scope.launch {
                            isFetching = true
                            try {
                                val candidate = provider.copy(baseURL = draftBaseUrl.trim().ifEmpty { provider.baseURL })
                                val models = deps.aiModelDiscoveryService.fetchModels(candidate)
                                fetchedModels = models
                                if (models.isEmpty()) {
                                    toast.info("未发现可用模型")
                                } else {
                                    toast.success("已获取 ${models.size} 个模型")
                                }
                            } catch (e: Throwable) {
                                toast.error(e.message ?: "拉取失败")
                            } finally {
                                isFetching = false
                            }
                        }
                    }
                )
            }

            if (fetchedModels.isNotEmpty()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 200.dp)
                ) {
                    items(fetchedModels, key = { it }) { modelId ->
                        SettingsSheetRadioRow(
                            label = modelId,
                            selected = draftModel == modelId,
                            onClick = { draftModel = modelId }
                        )
                    }
                }
            }

            SettingsOutlinedField(
                value = draftBaseUrl,
                onValueChange = { draftBaseUrl = it },
                label = "地址",
                monospace = true
            )

            Text(
                text = "推理强度",
                style = MaterialTheme.typography.titleSmall,
                color = tokens.textSecondary
            )
            LaPlaceSegmentedRow(
                options = AIReasoningEffort.entries,
                selected = draftEffort,
                labelOf = { it.displayName },
                onSelect = { draftEffort = it }
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                TextButton(onClick = onDismiss) {
                    Text("取消")
                }
                SettingsFilledPillButton(
                    text = "保存",
                    enabled = draftModel.trim().isNotEmpty(),
                    onClick = { onSave(draftModel, draftBaseUrl, draftEffort) }
                )
            }
        }
    }
}

@Composable
private fun AIApiKeyEditorSheet(
    deps: SettingsDependencies,
    aiSettings: AISettings,
    provider: AIProviderConfig,
    onUpdateProvider: ((AIProviderConfig) -> AIProviderConfig) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    var keyInput by remember(provider.id) { mutableStateOf("") }
    var isTesting by remember(provider.id) { mutableStateOf(false) }
    var testStatusText by remember(provider.id) { mutableStateOf<String?>(null) }
    var testJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(provider.id) {
        onDispose {
            testJob?.cancel()
            testJob = null
        }
    }

    fun persistDraftKeyIfPresent(): AIProviderConfig {
        val cleaned = keyInput.trim()
        if (cleaned.isEmpty()) return provider
        val id = UUID.randomUUID().toString()
        val ref = "ai.key.$id"
        deps.secretStore.setString(ref, cleaned)
        val entry = AIAPIKeyEntry(
            id = id,
            label = "密钥 #${provider.keys.size + 1}",
            keyRef = ref,
            key = null,
            enabled = true
        )
        val updated = provider.copy(keys = provider.keys + entry)
        onUpdateProvider { p -> p.copy(keys = p.keys + entry) }
        scope.launch { deps.aiProtocolClient.keyRotator.reset(provider.id) }
        keyInput = ""
        return updated
    }

    LaPlaceModalSheet(
        onDismissRequest = {
            testJob?.cancel()
            onDismiss()
        },
        title = "API 密钥"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (provider.keys.isNotEmpty()) {
                provider.keys.forEach { entry ->
                    val resolved = remember(entry.id, entry.keyRef) {
                        entry.resolvedSecret(deps.secretStore)
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = maskSecretDisplay(resolved),
                            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                            color = if (entry.enabled) tokens.textPrimary else tokens.textTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = entry.enabled,
                            onCheckedChange = { enabled ->
                                onUpdateProvider { p ->
                                    p.copy(
                                        keys = p.keys.map { k ->
                                            if (k.id == entry.id) k.copy(enabled = enabled) else k
                                        }
                                    )
                                }
                                scope.launch { deps.aiProtocolClient.keyRotator.reset(provider.id) }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = tokens.onAccent,
                                checkedTrackColor = tokens.accent,
                                checkedBorderColor = tokens.accent
                            )
                        )
                        IconButton(
                            onClick = {
                                runCatching { deps.secretStore.delete(entry.effectiveKeyRef) }
                                onUpdateProvider { p ->
                                    p.copy(keys = p.keys.filterNot { it.id == entry.id })
                                }
                                scope.launch { deps.aiProtocolClient.keyRotator.reset(provider.id) }
                                toast.info("已删除")
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "删除",
                                tint = tokens.resolveTint(tokens.danger),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                SettingsSubDivider()
            }

            SettingsSecretOutlinedField(
                value = keyInput,
                onValueChange = { keyInput = it },
                label = provider.title
            )

            val feedback = testStatusText
            if (!feedback.isNullOrBlank()) {
                Text(
                    text = feedback,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                SettingsOutlinedPillButton(
                    text = if (isTesting) "停止" else "测试",
                    onClick = {
                        if (isTesting) {
                            testJob?.cancel()
                            testJob = null
                            isTesting = false
                            return@SettingsOutlinedPillButton
                        }
                        val targetProvider = runCatching { persistDraftKeyIfPresent() }.getOrElse {
                            toast.error(it.message ?: "保存失败")
                            return@SettingsOutlinedPillButton
                        }
                        testJob?.cancel()
                        isTesting = true
                        testStatusText = "正在测试…"
                        val prompt = aiSettings.promptText(BuiltInPromptKind.TEST)
                        testJob = scope.launch {
                            var output = ""
                            try {
                                deps.aiProtocolClient.streamTestConnection(
                                    provider = targetProvider,
                                    prompt = prompt
                                ).collect { chunk ->
                                    output = chunk
                                    testStatusText = chunk.take(120)
                                }
                                testStatusText = output.ifBlank { "连接正常" }
                                toast.success("连接正常")
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Throwable) {
                                val msg = e.message ?: "连接失败"
                                testStatusText = msg
                                toast.error(msg)
                            } finally {
                                isTesting = false
                            }
                        }
                    }
                )
                SettingsFilledPillButton(
                    text = "保存",
                    onClick = {
                        runCatching { persistDraftKeyIfPresent() }
                            .onSuccess {
                                onDismiss()
                                toast.success("已保存")
                            }
                            .onFailure { err ->
                                toast.error(err.message ?: "保存失败")
                            }
                    }
                )
            }
        }
    }
}

@Composable
private fun AIPromptsSheet(
    deps: SettingsDependencies,
    aiSettings: AISettings,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current

    var selectedBuiltIn by remember { mutableStateOf(BuiltInPromptKind.SUMMARY_THE_CHAPTER) }
    var showBuiltInPicker by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newContent by remember { mutableStateOf("") }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "提示词"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 500.dp)
                .verticalScroll(rememberScrollState())
        ) {
            LaPlaceListRow(
                title = "内置模板",
                subtitle = selectedBuiltIn.displayName,
                onClick = { showBuiltInPicker = true }
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SettingsOutlinedField(
                    value = aiSettings.promptText(selectedBuiltIn),
                    onValueChange = { text ->
                        deps.preferences.updateAI { it.withPromptOverride(selectedBuiltIn, text) }
                    },
                    label = selectedBuiltIn.displayName,
                    singleLine = false,
                    minLines = 3,
                    maxLines = 6
                )
                if (aiSettings.builtInPromptOverrides.containsKey(selectedBuiltIn.rawValue)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(
                            onClick = {
                                deps.preferences.updateAI { it.withPromptOverride(selectedBuiltIn, null) }
                                toast.info("已恢复默认")
                            }
                        ) {
                            Text("恢复默认", color = tokens.accent)
                        }
                    }
                }
            }

            SettingsSubDivider(horizontalInset = true)

            if (aiSettings.userPrompts.isNotEmpty()) {
                LaPlaceSectionLabel(title = "自定义", modifier = Modifier.padding(top = 4.dp))
                aiSettings.userPrompts.forEachIndexed { idx, prompt ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = prompt.name,
                            style = MaterialTheme.typography.bodyLarge,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Switch(
                            checked = prompt.enabled,
                            onCheckedChange = { enabled ->
                                deps.preferences.updateAI { current ->
                                    current.copy(
                                        userPrompts = current.userPrompts.mapIndexed { i, p ->
                                            if (i == idx) p.copy(enabled = enabled, updateTime = System.currentTimeMillis()) else p
                                        }
                                    )
                                }
                            },
                            colors = SwitchDefaults.colors(
                                checkedThumbColor = tokens.onAccent,
                                checkedTrackColor = tokens.accent,
                                checkedBorderColor = tokens.accent
                            )
                        )
                        IconButton(
                            onClick = {
                                deps.preferences.updateAI { current ->
                                    current.copy(userPrompts = current.userPrompts.filterNot { it.id == prompt.id })
                                }
                                toast.info("已删除")
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "删除",
                                tint = tokens.resolveTint(tokens.danger),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
                SettingsSubDivider(horizontalInset = true)
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                SettingsOutlinedField(
                    value = newName,
                    onValueChange = { newName = it },
                    label = "新建标题"
                )
                SettingsOutlinedField(
                    value = newContent,
                    onValueChange = { newContent = it },
                    label = "提示词内容",
                    singleLine = false,
                    minLines = 2,
                    maxLines = 4
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    SettingsFilledPillButton(
                        text = "添加",
                        enabled = newName.trim().isNotEmpty() && newContent.trim().isNotEmpty(),
                        onClick = {
                            val item = AICustomPrompt(
                                name = newName.trim(),
                                content = newContent.trim(),
                                enabled = true,
                                order = aiSettings.userPrompts.size
                            )
                            deps.preferences.updateAI { it.copy(userPrompts = it.userPrompts + item) }
                            newName = ""
                            newContent = ""
                            toast.success("已添加")
                        }
                    )
                }
            }
        }
    }

    if (showBuiltInPicker) {
        LaPlaceRadioDialog(
            title = "内置模板",
            options = BuiltInPromptKind.entries,
            selected = selectedBuiltIn,
            labelOf = { it.displayName },
            onSelect = { selectedBuiltIn = it },
            onDismiss = { showBuiltInPicker = false }
        )
    }
}

@Composable
private fun AIToolsSheet(
    deps: SettingsDependencies,
    aiSettings: AISettings,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val allEnabled = aiSettings.enabledToolIds.containsAll(AISettings.ALL_TOOL_IDS)

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "工具"
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            horizontalArrangement = Arrangement.End
        ) {
            TextButton(
                onClick = {
                    deps.preferences.updateAI {
                        it.copy(
                            enabledToolIds = if (allEnabled) emptySet() else AISettings.ALL_TOOL_IDS.toSet()
                        )
                    }
                }
            ) {
                Text(
                    text = if (allEnabled) "全部关闭" else "全部开启",
                    color = tokens.accent
                )
            }
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 440.dp)
        ) {
            AI_TOOL_CATEGORIES.forEach { category ->
                item(key = "cat_${category.title}") {
                    LaPlaceSectionLabel(
                        title = category.title,
                        modifier = Modifier.padding(top = 8.dp)
                    )
                }
                items(category.toolIds, key = { it }) { toolId ->
                    val tool = AIToolRegistry.shared.tool(toolId)
                    LaPlaceSwitchRow(
                        title = tool?.displayName ?: toolId,
                        checked = aiSettings.enabledToolIds.contains(toolId),
                        onCheckedChange = { checked ->
                            deps.preferences.updateAI { current ->
                                val next = if (checked) {
                                    current.enabledToolIds + toolId
                                } else {
                                    current.enabledToolIds - toolId
                                }
                                current.copy(enabledToolIds = next)
                            }
                        }
                    )
                }
            }
            item(key = "tools_bottom_spacer") {
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}
