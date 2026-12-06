package com.laplacereader.android.ui.settings

import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.automirrored.rounded.DirectionsWalk
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.rounded.StopCircle
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.laplacereader.android.designsystem.LaPlaceConfirmDialog
import com.laplacereader.android.designsystem.LaPlaceIconSlider
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceRadioDialog
import com.laplacereader.android.designsystem.LaPlaceSectionLabel
import com.laplacereader.android.designsystem.LaPlaceSwitchRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TTSConfig
import com.laplacereader.core.model.TTSVoiceInfo
import com.laplacereader.core.model.TranslationConfig
import com.laplacereader.core.model.TranslationDisplayMode
import com.laplacereader.core.model.TranslationLanguage
import com.laplacereader.core.model.TranslationServiceType
import com.laplacereader.services.translation.TranslationBackendConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

// ============================================================================
// 13 翻译
// ============================================================================

private enum class TranslationLangSlot(val title: String, val allowAuto: Boolean) {
    SOURCE("源语言", true),
    TARGET("目标语言", false)
}

/**
 * 13 翻译：引擎 / 源语言 / 目标语言 / 显示方式 / 划词即译 / 引擎密钥（AI 时隐藏）/ 试译 / 清除缓存。
 */
@Composable
internal fun TranslationSettingsPane(deps: SettingsDependencies) {
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    val translationSettings by deps.preferences.translation.collectAsState()
    val aiSettings by deps.preferences.ai.collectAsState()
    val config = translationSettings.config

    var cacheCount by remember { mutableIntStateOf(0) }
    var currentProviderKey by remember(config.selectionProvider) { mutableStateOf("") }

    var showEngineDialog by remember { mutableStateOf(false) }
    var activeLangSlot by remember { mutableStateOf<TranslationLangSlot?>(null) }
    var showModeDialog by remember { mutableStateOf(false) }
    var showKeySheet by remember { mutableStateOf(false) }
    var showTestSheet by remember { mutableStateOf(false) }
    var showClearCacheConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(config.selectionProvider) {
        currentProviderKey = runCatching {
            deps.secretStore.getString(TranslationConfig.apiKeyRef(config.selectionProvider)).orEmpty()
        }.getOrDefault("")
        cacheCount = runCatching { deps.translationService.cache.count() }.getOrDefault(0)
    }

    fun updateConfig(transform: (TranslationConfig) -> TranslationConfig) {
        deps.preferences.updateTranslation { it.copy(config = transform(it.config)) }
    }

    val needsEngineKey = config.selectionProvider != TranslationServiceType.AI &&
        config.selectionProvider != TranslationServiceType.SYSTEM_DICTIONARY

    Column(modifier = Modifier.fillMaxWidth()) {
        LaPlaceListRow(
            title = "引擎",
            subtitle = translationEngineShortLabel(config.selectionProvider),
            onClick = { showEngineDialog = true }
        )
        LaPlaceListRow(
            title = "源语言",
            subtitle = config.selectionFromLanguage.displayName,
            onClick = { activeLangSlot = TranslationLangSlot.SOURCE }
        )
        LaPlaceListRow(
            title = "目标语言",
            subtitle = config.selectionToLanguage.displayName,
            onClick = { activeLangSlot = TranslationLangSlot.TARGET }
        )
        LaPlaceListRow(
            title = "显示方式",
            subtitle = translationDisplayShortLabel(config.defaultDisplayMode),
            onClick = { showModeDialog = true }
        )

        SettingsSubDivider()

        LaPlaceSwitchRow(
            title = "划词即译",
            checked = config.autoTranslateSelection,
            onCheckedChange = { checked ->
                updateConfig { it.copy(autoTranslateSelection = checked) }
            }
        )

        if (needsEngineKey) {
            LaPlaceListRow(
                title = "引擎密钥",
                subtitle = if (currentProviderKey.isNotBlank()) "已设置" else "未设置",
                onClick = { showKeySheet = true }
            )
        }

        LaPlaceListRow(
            title = "试译",
            trailing = { SettingsChevron() },
            onClick = { showTestSheet = true }
        )

        LaPlaceListRow(
            title = "清除缓存",
            subtitle = if (cacheCount > 0) "$cacheCount 条" else null,
            onClick = { showClearCacheConfirm = true }
        )
    }

    if (showEngineDialog) {
        LaPlaceRadioDialog(
            title = "翻译引擎",
            options = TranslationServiceType.entries,
            selected = config.selectionProvider,
            labelOf = { translationEngineShortLabel(it) },
            onSelect = { engine ->
                updateConfig { it.copy(selectionProvider = engine, fullTextProvider = engine) }
            },
            onDismiss = { showEngineDialog = false }
        )
    }

    val langSlot = activeLangSlot
    if (langSlot != null) {
        TranslationLanguageSheet(
            title = langSlot.title,
            allowAuto = langSlot.allowAuto,
            selected = if (langSlot == TranslationLangSlot.SOURCE) {
                config.selectionFromLanguage
            } else {
                config.selectionToLanguage
            },
            onSelect = { lang ->
                updateConfig { cfg ->
                    if (langSlot == TranslationLangSlot.SOURCE) {
                        cfg.copy(selectionFromLanguage = lang, fullTextFromLanguage = lang)
                    } else {
                        cfg.copy(selectionToLanguage = lang, fullTextToLanguage = lang)
                    }
                }
                activeLangSlot = null
            },
            onDismiss = { activeLangSlot = null }
        )
    }

    if (showModeDialog) {
        LaPlaceRadioDialog(
            title = "显示方式",
            options = TranslationDisplayMode.entries,
            selected = config.defaultDisplayMode,
            labelOf = { translationDisplayShortLabel(it) },
            onSelect = { mode ->
                updateConfig { it.copy(defaultDisplayMode = mode) }
            },
            onDismiss = { showModeDialog = false }
        )
    }

    if (showKeySheet && needsEngineKey) {
        TranslationKeyEditorSheet(
            provider = config.selectionProvider,
            initialKey = currentProviderKey,
            initialDeeplUrl = config.deeplEndpointURL,
            initialAzureRegion = config.azureRegion,
            onSave = { newKey, deeplUrl, azureRegion ->
                val ref = TranslationConfig.apiKeyRef(config.selectionProvider)
                runCatching {
                    if (newKey.isBlank()) deps.secretStore.delete(ref)
                    else deps.secretStore.setString(ref, newKey.trim())
                }
                currentProviderKey = newKey.trim()
                updateConfig {
                    it.copy(
                        deeplEndpointURL = deeplUrl.trim().ifEmpty { it.deeplEndpointURL },
                        azureRegion = azureRegion.trim().ifEmpty { it.azureRegion }
                    )
                }
                showKeySheet = false
                toast.success("已保存")
            },
            onDismiss = { showKeySheet = false }
        )
    }

    if (showTestSheet) {
        TranslationQuickTestSheet(
            deps = deps,
            config = config,
            activeAiProvider = aiSettings.selectedProvider,
            onDismiss = { showTestSheet = false }
        )
    }

    if (showClearCacheConfirm) {
        LaPlaceConfirmDialog(
            title = "清除缓存？",
            confirmLabel = "清除",
            onConfirm = {
                showClearCacheConfirm = false
                scope.launch {
                    deps.translationService.cache.clear()
                    cacheCount = 0
                    toast.info("已清除")
                }
            },
            onDismiss = { showClearCacheConfirm = false }
        )
    }
}

@Composable
private fun TranslationLanguageSheet(
    title: String,
    allowAuto: Boolean,
    selected: TranslationLanguage,
    onSelect: (TranslationLanguage) -> Unit,
    onDismiss: () -> Unit
) {
    var query by remember { mutableStateOf("") }
    val allLanguages = remember(allowAuto) {
        TranslationLanguage.entries.filter { allowAuto || it != TranslationLanguage.AUTO }
    }
    val filtered = remember(allLanguages, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) allLanguages
        else allLanguages.filter {
            it.displayName.lowercase().contains(q) || it.code.lowercase().contains(q)
        }
    }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = title
    ) {
        SettingsOutlinedField(
            value = query,
            onValueChange = { query = it },
            label = "搜索语言",
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)
        )
        Spacer(modifier = Modifier.height(6.dp))
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
        ) {
            items(filtered, key = { it.code }) { lang ->
                SettingsSheetRadioRow(
                    label = lang.displayName,
                    selected = lang == selected,
                    onClick = { onSelect(lang) }
                )
            }
        }
    }
}

@Composable
private fun TranslationKeyEditorSheet(
    provider: TranslationServiceType,
    initialKey: String,
    initialDeeplUrl: String,
    initialAzureRegion: String,
    onSave: (key: String, deeplUrl: String, azureRegion: String) -> Unit,
    onDismiss: () -> Unit
) {
    var draftKey by remember(provider, initialKey) { mutableStateOf(initialKey) }
    var draftDeeplUrl by remember(initialDeeplUrl) { mutableStateOf(initialDeeplUrl) }
    var draftAzureRegion by remember(initialAzureRegion) { mutableStateOf(initialAzureRegion) }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "引擎密钥"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SettingsSecretOutlinedField(
                value = draftKey,
                onValueChange = { draftKey = it },
                label = "密钥"
            )
            if (provider == TranslationServiceType.DEEPL) {
                SettingsOutlinedField(
                    value = draftDeeplUrl,
                    onValueChange = { draftDeeplUrl = it },
                    label = "接口地址",
                    monospace = true
                )
            }
            if (provider == TranslationServiceType.AZURE) {
                SettingsOutlinedField(
                    value = draftAzureRegion,
                    onValueChange = { draftAzureRegion = it },
                    label = "区域",
                    placeholder = "global"
                )
            }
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
                    onClick = { onSave(draftKey, draftDeeplUrl, draftAzureRegion) }
                )
            }
        }
    }
}

@Composable
private fun TranslationQuickTestSheet(
    deps: SettingsDependencies,
    config: TranslationConfig,
    activeAiProvider: com.laplacereader.core.model.AIProviderConfig?,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val scope = rememberCoroutineScope()

    var sampleText by remember { mutableStateOf("阅读是一场跨越时空的对话。") }
    var resultText by remember { mutableStateOf<String?>(null) }
    var isError by remember { mutableStateOf(false) }
    var isRunning by remember { mutableStateOf(false) }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "试译"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            SettingsOutlinedField(
                value = sampleText,
                onValueChange = { sampleText = it },
                label = "原文",
                singleLine = false,
                minLines = 2,
                maxLines = 4
            )
            val output = resultText
            if (!output.isNullOrBlank()) {
                Text(
                    text = output,
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (isError) tokens.resolveTint(tokens.danger) else tokens.textPrimary
                )
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                TextButton(onClick = onDismiss) {
                    Text("关闭")
                }
                SettingsFilledPillButton(
                    text = "翻译",
                    loading = isRunning,
                    enabled = sampleText.trim().isNotEmpty(),
                    onClick = {
                        scope.launch {
                            isRunning = true
                            isError = false
                            try {
                                val provider = config.selectionProvider
                                val backendCfg = TranslationBackendConfig.fromTranslationConfig(provider, config)
                                resultText = deps.translationService.translate(
                                    text = sampleText.trim(),
                                    from = config.selectionFromLanguage,
                                    to = config.selectionToLanguage,
                                    provider = provider,
                                    isFullText = false,
                                    backendConfig = backendCfg,
                                    aiProvider = activeAiProvider,
                                    bypassCache = true
                                )
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Throwable) {
                                isError = true
                                resultText = e.message ?: "翻译失败"
                            } finally {
                                isRunning = false
                            }
                        }
                    }
                )
            }
        }
    }
}

private fun translationEngineShortLabel(type: TranslationServiceType): String = when (type) {
    TranslationServiceType.AI -> "AI"
    TranslationServiceType.DEEPL -> "DeepL"
    TranslationServiceType.GOOGLE -> "谷歌"
    TranslationServiceType.AZURE -> "微软"
    TranslationServiceType.SYSTEM_DICTIONARY -> "系统词典"
}

private fun translationDisplayShortLabel(mode: TranslationDisplayMode): String = when (mode) {
    TranslationDisplayMode.OFF -> "关闭"
    TranslationDisplayMode.BILINGUAL -> "对照"
    TranslationDisplayMode.TRANSLATION_ONLY -> "仅译文"
    TranslationDisplayMode.ORIGINAL_ONLY -> "仅原文"
}

// ============================================================================
// 14 朗读 (TTS)
// ============================================================================

private val TTS_SLEEP_TIMER_OPTIONS = listOf(0, 15, 30, 60)

/**
 * 14 朗读：引擎 / 音色 / 语速与音调无刻度图标滑块 / 试听胶囊 / 定时关闭 / 后台播放。
 */
@Composable
internal fun TTSSettingsPane(deps: SettingsDependencies) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val ttsSettings by deps.preferences.tts.collectAsState()
    val isPreviewing by deps.ttsCoordinator.isPreviewing.collectAsState()

    val selectedEngine = ttsSettings.selectedEngine
    val engineConfig = ttsSettings.configFor(selectedEngine)
    val activeVoiceId = if (selectedEngine == TTSBackendType.SYSTEM) {
        ttsSettings.systemVoiceId
    } else {
        engineConfig.voiceId
    }

    var primarySecret by remember(selectedEngine) { mutableStateOf("") }
    var secondarySecret by remember(selectedEngine) { mutableStateOf("") }
    var voices by remember(selectedEngine) { mutableStateOf<List<TTSVoiceInfo>>(emptyList()) }
    var isLoadingVoices by remember(selectedEngine) { mutableStateOf(false) }

    var sleepMinutes by remember { mutableIntStateOf(SettingsUiPrefs.getTtsSleepMinutes(context)) }
    var backgroundPlay by remember { mutableStateOf(SettingsUiPrefs.isTtsBackgroundPlay(context)) }

    var showEngineDialog by remember { mutableStateOf(false) }
    var showVoiceSheet by remember { mutableStateOf(false) }
    var showKeySheet by remember { mutableStateOf(false) }
    var showTimerDialog by remember { mutableStateOf(false) }

    suspend fun loadVoices(engine: TTSBackendType) {
        isLoadingVoices = true
        SettingsRuntimeSync.applyTTSPreferences(deps)
        try {
            voices = deps.ttsCoordinator.availableVoices(engine)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            voices = emptyList()
        } finally {
            isLoadingVoices = false
        }
    }

    LaunchedEffect(selectedEngine) {
        val cfg = deps.preferences.tts.value.configFor(selectedEngine)
        primarySecret = runCatching { deps.secretStore.getString(cfg.effectiveApiKeyRef).orEmpty() }.getOrDefault("")
        secondarySecret = runCatching { deps.secretStore.getString(cfg.effectiveSecondarySecretRef).orEmpty() }.getOrDefault("")
        loadVoices(selectedEngine)
    }

    fun updateEngineConfig(transform: (TTSConfig) -> TTSConfig) {
        deps.preferences.updateTTS { current ->
            current.withConfig(transform(current.configFor(selectedEngine)))
        }
        SettingsRuntimeSync.applyTTSPreferences(deps)
    }

    val activeVoiceName = remember(voices, activeVoiceId) {
        voices.firstOrNull { it.id == activeVoiceId }?.name
            ?: activeVoiceId.ifBlank { "默认" }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        LaPlaceListRow(
            title = "引擎",
            subtitle = ttsEngineShortLabel(selectedEngine),
            onClick = { showEngineDialog = true }
        )
        LaPlaceListRow(
            title = "音色",
            subtitle = activeVoiceName,
            onClick = { showVoiceSheet = true }
        )
        if (selectedEngine != TTSBackendType.SYSTEM) {
            LaPlaceListRow(
                title = "引擎密钥",
                subtitle = if (primarySecret.isNotBlank()) "已设置" else "未设置",
                onClick = { showKeySheet = true }
            )
        }

        // 语速无刻度图标滑块
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Text(
                text = "语速",
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.textPrimary
            )
            LaPlaceIconSlider(
                value = ttsSettings.rate.toFloat(),
                valueRange = 0.5f..2.5f,
                step = 0.05f,
                leadingIcon = Icons.AutoMirrored.Rounded.DirectionsWalk,
                trailingIcon = Icons.AutoMirrored.Rounded.DirectionsRun,
                onValueChange = { next ->
                    val rate = next.toDouble()
                    deps.preferences.updateTTS { it.copy(rate = rate) }
                    deps.ttsCoordinator.setRate(rate)
                }
            )
        }

        // 音调无刻度图标滑块
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Text(
                text = "音调",
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.textPrimary
            )
            LaPlaceIconSlider(
                value = ttsSettings.pitch.toFloat(),
                valueRange = 0.5f..2.0f,
                step = 0.05f,
                leadingIcon = Icons.Rounded.Waves,
                trailingIcon = Icons.Rounded.GraphicEq,
                onValueChange = { next ->
                    val pitch = next.toDouble()
                    deps.preferences.updateTTS { it.copy(pitch = pitch) }
                    deps.ttsCoordinator.setPitch(pitch)
                }
            )
        }

        // 试听胶囊按钮
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
        ) {
            SettingsTonalPillButton(
                text = if (isPreviewing) "停止" else "试听",
                icon = if (isPreviewing) Icons.Rounded.Stop else Icons.Rounded.PlayArrow,
                onClick = {
                    if (isPreviewing) {
                        deps.ttsCoordinator.stop()
                    } else {
                        scope.launch {
                            SettingsRuntimeSync.applyTTSPreferences(deps)
                            try {
                                deps.ttsCoordinator.previewVoice(
                                    sampleText = "你好，欢迎使用 LaPlace 阅读。",
                                    engine = selectedEngine
                                )
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (e: Throwable) {
                                toast.error(e.message ?: "试听失败")
                            }
                        }
                    }
                }
            )
        }

        LaPlaceSectionLabel(title = "播放")

        LaPlaceListRow(
            title = "定时关闭",
            subtitle = sleepTimerLabel(sleepMinutes),
            onClick = { showTimerDialog = true }
        )
        LaPlaceSwitchRow(
            title = "后台播放",
            checked = backgroundPlay,
            onCheckedChange = { enabled ->
                backgroundPlay = enabled
                SettingsUiPrefs.setTtsBackgroundPlay(context, enabled)
            }
        )
    }

    if (showEngineDialog) {
        LaPlaceRadioDialog(
            title = "引擎",
            options = TTSBackendType.entries,
            selected = selectedEngine,
            labelOf = { ttsEngineShortLabel(it) },
            onSelect = { engine ->
                deps.preferences.updateTTS { it.copy(selectedEngine = engine) }
                SettingsRuntimeSync.applyTTSPreferences(deps)
            },
            onDismiss = { showEngineDialog = false }
        )
    }

    if (showVoiceSheet) {
        TTSVoicePickerSheet(
            deps = deps,
            engine = selectedEngine,
            engineConfig = engineConfig,
            voices = voices,
            activeVoiceId = activeVoiceId,
            isLoading = isLoadingVoices,
            isPreviewing = isPreviewing,
            onRefresh = { scope.launch { loadVoices(selectedEngine) } },
            onSelectVoice = { voice ->
                if (selectedEngine == TTSBackendType.SYSTEM) {
                    deps.preferences.updateTTS { it.copy(systemVoiceId = voice.id) }
                } else {
                    updateEngineConfig { it.copy(voiceId = voice.id) }
                }
                SettingsRuntimeSync.applyTTSPreferences(deps)
                showVoiceSheet = false
            },
            onDismiss = { showVoiceSheet = false }
        )
    }

    if (showKeySheet && selectedEngine != TTSBackendType.SYSTEM) {
        TTSCredentialEditorSheet(
            engine = selectedEngine,
            initialConfig = engineConfig,
            initialPrimarySecret = primarySecret,
            initialSecondarySecret = secondarySecret,
            onSave = { updatedCfg, newPrimary, newSecondary ->
                runCatching {
                    if (newPrimary.isBlank()) deps.secretStore.delete(updatedCfg.effectiveApiKeyRef)
                    else deps.secretStore.setString(updatedCfg.effectiveApiKeyRef, newPrimary.trim())

                    if (newSecondary.isBlank()) deps.secretStore.delete(updatedCfg.effectiveSecondarySecretRef)
                    else deps.secretStore.setString(updatedCfg.effectiveSecondarySecretRef, newSecondary.trim())
                }
                primarySecret = newPrimary.trim()
                secondarySecret = newSecondary.trim()
                updateEngineConfig { updatedCfg }
                showKeySheet = false
                toast.success("已保存")
                scope.launch { loadVoices(selectedEngine) }
            },
            onDismiss = { showKeySheet = false }
        )
    }

    if (showTimerDialog) {
        LaPlaceRadioDialog(
            title = "定时关闭",
            options = TTS_SLEEP_TIMER_OPTIONS,
            selected = sleepMinutes,
            labelOf = { sleepTimerLabel(it) },
            onSelect = { minutes ->
                sleepMinutes = minutes
                SettingsUiPrefs.setTtsSleepMinutes(context, minutes)
                if (minutes <= 0) {
                    deps.ttsCoordinator.cancelSleepTimer()
                } else {
                    deps.ttsCoordinator.setSleepTimer(minutes)
                }
            },
            onDismiss = { showTimerDialog = false }
        )
    }
}

@Composable
private fun TTSVoicePickerSheet(
    deps: SettingsDependencies,
    engine: TTSBackendType,
    engineConfig: TTSConfig,
    voices: List<TTSVoiceInfo>,
    activeVoiceId: String,
    isLoading: Boolean,
    isPreviewing: Boolean,
    onRefresh: () -> Unit,
    onSelectVoice: (TTSVoiceInfo) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    var query by remember { mutableStateOf("") }
    var previewingId by remember { mutableStateOf<String?>(null) }

    val filtered = remember(voices, query) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) voices
        else voices.filter {
            it.name.lowercase().contains(q) ||
                it.id.lowercase().contains(q) ||
                it.languageCode.lowercase().contains(q)
        }
    }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "音色"
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SettingsOutlinedField(
                value = query,
                onValueChange = { query = it },
                label = "搜索音色",
                modifier = Modifier.weight(1f)
            )
            IconButton(onClick = onRefresh, enabled = !isLoading) {
                Icon(
                    imageVector = Icons.Rounded.Refresh,
                    contentDescription = "刷新",
                    tint = tokens.accent
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))

        if (filtered.isEmpty()) {
            Text(
                text = if (isLoading) "正在加载…" else "暂无可用音色",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textSecondary,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp)
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
            ) {
                items(filtered, key = { it.id }) { voice ->
                    val isThisPlaying = previewingId == voice.id && isPreviewing
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SettingsSheetRadioRow(
                            label = voice.name,
                            subtitle = voice.languageCode,
                            selected = voice.id == activeVoiceId,
                            onClick = { onSelectVoice(voice) },
                            modifier = Modifier.weight(1f)
                        )
                        IconButton(
                            onClick = {
                                if (isThisPlaying) {
                                    deps.ttsCoordinator.stop()
                                    previewingId = null
                                } else {
                                    scope.launch {
                                        previewingId = voice.id
                                        SettingsRuntimeSync.applyTTSPreferences(deps)
                                        try {
                                            deps.ttsCoordinator.previewVoice(
                                                sampleText = "你好，欢迎使用 LaPlace 阅读。",
                                                engine = engine,
                                                configOverride = engineConfig.copy(voiceId = voice.id)
                                            )
                                        } catch (ce: CancellationException) {
                                            throw ce
                                        } catch (e: Throwable) {
                                            toast.error(e.message ?: "试听失败")
                                        } finally {
                                            if (previewingId == voice.id) previewingId = null
                                        }
                                    }
                                }
                            },
                            modifier = Modifier.padding(end = 12.dp)
                        ) {
                            Icon(
                                imageVector = if (isThisPlaying) Icons.Rounded.StopCircle else Icons.Rounded.PlayCircle,
                                contentDescription = if (isThisPlaying) "停止" else "试听",
                                tint = tokens.accent,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TTSCredentialEditorSheet(
    engine: TTSBackendType,
    initialConfig: TTSConfig,
    initialPrimarySecret: String,
    initialSecondarySecret: String,
    onSave: (TTSConfig, String, String) -> Unit,
    onDismiss: () -> Unit
) {
    var endpoint by remember(engine, initialConfig) { mutableStateOf(initialConfig.endpointURL) }
    var region by remember(engine, initialConfig) { mutableStateOf(initialConfig.region) }
    var model by remember(engine, initialConfig) { mutableStateOf(initialConfig.model) }
    var appKey by remember(engine, initialConfig) { mutableStateOf(initialConfig.appKey) }
    var voiceId by remember(engine, initialConfig) { mutableStateOf(initialConfig.voiceId) }
    var primarySecret by remember(engine, initialPrimarySecret) { mutableStateOf(initialPrimarySecret) }
    var secondarySecret by remember(engine, initialSecondarySecret) { mutableStateOf(initialSecondarySecret) }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = ttsEngineShortLabel(engine)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (engine) {
                TTSBackendType.AZURE -> {
                    SettingsOutlinedField(
                        value = region,
                        onValueChange = { region = it },
                        label = "区域",
                        placeholder = "eastasia"
                    )
                    SettingsSecretOutlinedField(
                        value = primarySecret,
                        onValueChange = { primarySecret = it },
                        label = "订阅密钥"
                    )
                    SettingsOutlinedField(
                        value = voiceId,
                        onValueChange = { voiceId = it },
                        label = "音色",
                        monospace = true
                    )
                }

                TTSBackendType.ALIYUN -> {
                    SettingsOutlinedField(
                        value = appKey,
                        onValueChange = { appKey = it },
                        label = "AppKey",
                        monospace = true
                    )
                    SettingsSecretOutlinedField(
                        value = primarySecret,
                        onValueChange = { primarySecret = it },
                        label = "AccessKey ID"
                    )
                    SettingsSecretOutlinedField(
                        value = secondarySecret,
                        onValueChange = { secondarySecret = it },
                        label = "AccessKey Secret"
                    )
                    SettingsOutlinedField(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        label = "地址",
                        monospace = true
                    )
                }

                TTSBackendType.OPENAI -> {
                    SettingsOutlinedField(
                        value = endpoint,
                        onValueChange = { endpoint = it },
                        label = "地址",
                        monospace = true
                    )
                    SettingsOutlinedField(
                        value = model,
                        onValueChange = { model = it },
                        label = "模型",
                        monospace = true
                    )
                    SettingsSecretOutlinedField(
                        value = primarySecret,
                        onValueChange = { primarySecret = it },
                        label = "密钥"
                    )
                }

                TTSBackendType.SYSTEM -> Unit
            }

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
                    onClick = {
                        onSave(
                            initialConfig.copy(
                                endpointURL = endpoint.trim(),
                                region = region.trim(),
                                model = model.trim(),
                                appKey = appKey.trim(),
                                voiceId = voiceId.trim()
                            ),
                            primarySecret,
                            secondarySecret
                        )
                    }
                )
            }
        }
    }
}

private fun ttsEngineShortLabel(engine: TTSBackendType): String = when (engine) {
    TTSBackendType.SYSTEM -> "系统"
    TTSBackendType.AZURE -> "微软 Azure"
    TTSBackendType.ALIYUN -> "阿里云"
    TTSBackendType.OPENAI -> "OpenAI"
}

private fun sleepTimerLabel(minutes: Int): String = when {
    minutes <= 0 -> "关闭"
    else -> "$minutes 分钟"
}
