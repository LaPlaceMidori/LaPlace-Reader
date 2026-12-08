package com.laplacereader.android.ui.settings

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.MergeType
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.CloudDone
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CloudUpload
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoveToInbox
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.SaveAlt
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.laplacereader.android.designsystem.BookCoverImageCache
import com.laplacereader.android.designsystem.LaPlaceCard
import com.laplacereader.android.designsystem.LaPlaceConfirmDialog
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceProgressBar
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LaPlaceSectionLabel
import com.laplacereader.android.designsystem.LaPlaceSheetActionRow
import com.laplacereader.android.designsystem.LaPlaceSwitchRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.ui.common.formatDateTimeZh
import com.laplacereader.android.ui.common.formatFileSize
import com.laplacereader.android.ui.common.formatRelativeDateZh
import com.laplacereader.core.database.AnxReaderMigrationImporter
import com.laplacereader.core.model.SyncConflictChoice
import com.laplacereader.core.model.SyncDirection
import com.laplacereader.core.model.SyncStatus
import com.laplacereader.core.model.SyncTrigger
import com.laplacereader.core.model.TTSBackendType
import com.laplacereader.core.model.TranslationConfig
import com.laplacereader.core.model.TranslationServiceType
import com.laplacereader.core.model.WebDAVConfig
import com.laplacereader.services.sync.SyncCoordinator
import com.laplacereader.services.sync.SyncError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * 12 同步：顶部居中状态区 + 立即同步胶囊按钮 + WebDAV 编辑器底部面板 + 备份与恢复面板。
 */
@Composable
internal fun SyncAndBackupSettingsPane(deps: SettingsDependencies) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val syncPrefs by deps.preferences.sync.collectAsState()
    val syncSummary by deps.syncCoordinator.state.collectAsState()

    var wifiOnly by remember { mutableStateOf(SettingsUiPrefs.isSyncWifiOnly(context)) }
    var webdavPassword by remember { mutableStateOf("") }
    var includeSecretsInBackup by remember { mutableStateOf(false) }

    var showWebDavSheet by remember { mutableStateOf(false) }
    var showBackupSheet by remember { mutableStateOf(false) }
    var showRestoreSheet by remember { mutableStateOf(false) }

    var conflictDetail by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var isResolvingConflict by remember { mutableStateOf(false) }
    var pendingRestoreZipUri by remember { mutableStateOf<Uri?>(null) }
    var pendingRestoreSnapshot by remember { mutableStateOf<File?>(null) }
    var snapshotTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(syncPrefs.webDAV.passwordKeyRef) {
        webdavPassword = runCatching {
            deps.secretStore.getString(syncPrefs.webDAV.passwordKeyRef).orEmpty()
        }.getOrDefault("")
    }

    val snapshots = remember(deps.storage, snapshotTick) {
        val dir = deps.storage.backupsDirectory
        if (!dir.exists()) emptyList()
        else dir.listFiles { f -> f.isFile && f.extension.equals("db", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
    }

    fun collectAllSecretKeys(): List<String> {
        val keys = linkedSetOf<String>()
        keys.add(syncPrefs.webDAV.passwordKeyRef)
        deps.preferences.ai.value.providers.forEach { provider ->
            provider.keys.forEach { entry -> keys.add(entry.effectiveKeyRef) }
        }
        TranslationServiceType.entries.forEach { type ->
            keys.add(TranslationConfig.apiKeyRef(type))
        }
        TTSBackendType.entries.forEach { engine ->
            val cfg = deps.preferences.tts.value.configFor(engine)
            keys.add(cfg.effectiveApiKeyRef)
            keys.add(cfg.effectiveSecondarySecretRef)
        }
        keys.add(SettingsRuntimeSync.KEY_PROXY_USERNAME)
        keys.add(SettingsRuntimeSync.KEY_PROXY_PASSWORD)
        return keys.toList()
    }

    val exportBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                deps.libraryBackupService.exportLibraryBackupToUri(
                    context = context,
                    destinationUri = uri,
                    preferencesSnapshot = deps.preferences.exportBackupSnapshot(),
                    includeSecretsOptIn = includeSecretsInBackup,
                    secretKeysToInclude = if (includeSecretsInBackup) collectAllSecretKeys() else emptyList()
                )
                toast.success("已导出备份")
            } catch (e: Throwable) {
                toast.error(e.message ?: "导出失败")
            }
        }
    }

    val importBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            pendingRestoreZipUri = uri
        }
    }

    val importLegacyAnxLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            var tempFile: File? = null
            try {
                tempFile = withContext(Dispatchers.IO) {
                    deps.storage.ensureDirectoriesExist()
                    val dst = File(deps.storage.cacheDirectory, "anx_legacy_${UUID.randomUUID()}.db")
                    context.contentResolver.openInputStream(uri)?.use { input ->
                        dst.outputStream().use { output -> input.copyTo(output) }
                    } ?: error("无法读取所选文件")
                    dst
                }
                val importer = AnxReaderMigrationImporter(deps.databaseHelper, deps.storage)
                val report = importer.importLegacyDatabase(legacyDbFile = tempFile, sourceDataDirectory = null)
                deps.onLibraryMutated?.invoke()
                toast.success("已导入 ${report.booksImported} 本书")
            } catch (e: Throwable) {
                toast.error(e.message ?: "迁移失败")
            } finally {
                tempFile?.let { runCatching { it.delete() } }
            }
        }
    }

    val isConfigured = syncPrefs.webDAV.url.isNotBlank()
    val lastMillis = syncSummary.lastSyncTime ?: syncPrefs.lastSyncTime

    val heroIcon = when {
        syncSummary.status == SyncStatus.CONFLICT ||
            syncSummary.status == SyncStatus.FAILED ||
            syncSummary.errorMessage != null -> Icons.Rounded.SyncProblem
        isConfigured -> Icons.Rounded.CloudDone
        else -> Icons.Rounded.CloudOff
    }

    val heroStatusLine = when {
        syncSummary.isSyncing -> "正在同步…"
        syncSummary.status == SyncStatus.CONFLICT -> "存在冲突"
        syncSummary.status == SyncStatus.FAILED || syncSummary.errorMessage != null -> "同步失败"
        !isConfigured -> "未配置"
        lastMillis != null && lastMillis > 0L -> "已同步 · ${formatRelativeDateZh(lastMillis, emptyLabel = "尚未同步")}"
        else -> "未同步"
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // 顶部状态英雄区
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .clip(CircleShape)
                    .background(if (tokens.isEInk) tokens.surfaceCanvas else tokens.accentContainer)
                    .then(
                        if (tokens.isEInk) Modifier.border(2.dp, tokens.hairline, CircleShape)
                        else Modifier
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = heroIcon,
                    contentDescription = null,
                    tint = if (tokens.isEInk) tokens.textPrimary else tokens.onAccentContainer,
                    modifier = Modifier.size(34.dp)
                )
            }

            Text(
                text = heroStatusLine,
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.textPrimary
            )

            if (syncSummary.isSyncing) {
                LaPlaceProgressBar(
                    progress = syncSummary.clampedProgress.toFloat(),
                    modifier = Modifier.padding(horizontal = 32.dp)
                )
            }

            if (syncSummary.status == SyncStatus.FAILED && !syncSummary.errorMessage.isNullOrBlank()) {
                val dangerColor = tokens.resolveTint(tokens.danger)
                LaPlaceCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = if (tokens.isEInk) {
                        tokens.surfaceCanvas
                    } else {
                        tokens.danger.copy(alpha = 0.10f)
                    },
                    border = BorderStroke(
                        width = if (tokens.isEInk) 1.25.dp else 1.dp,
                        color = if (tokens.isEInk) tokens.hairline else dangerColor.copy(alpha = 0.35f)
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.ErrorOutline,
                            contentDescription = null,
                            tint = dangerColor,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(18.dp)
                        )
                        Text(
                            text = syncSummary.errorMessage.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = dangerColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            fun runManualSync(direction: SyncDirection) {
                if (!isConfigured) {
                    showWebDavSheet = true
                    return
                }
                scope.launch {
                    try {
                        val outcome = deps.syncCoordinator.sync(
                            config = syncPrefs.webDAV,
                            direction = direction,
                            trigger = SyncTrigger.MANUAL,
                            passwordOverride = webdavPassword.takeIf { it.isNotEmpty() }
                        )
                        if (outcome.directionExecuted == SyncDirection.DOWNLOAD ||
                            outcome.downloadedFiles > 0 ||
                            outcome.mergedFromRemote
                        ) {
                            BookCoverImageCache.clear()
                        }
                        deps.onLibraryMutated?.invoke()
                        val msg = when {
                            outcome.skippedDueToFreshness -> "已是最新"
                            outcome.mergedFromRemote -> "已合并同步"
                            else -> "同步完成"
                        }
                        toast.success(msg)
                    } catch (conflict: SyncError.ConflictRequiresDecision) {
                        conflictDetail = conflict.localModifiedMillis to conflict.remoteModifiedMillis
                    } catch (e: Throwable) {
                        toast.error(e.message ?: "同步失败")
                    }
                }
            }

            SettingsTonalPillButton(
                text = "立即同步",
                icon = Icons.Rounded.Sync,
                loading = syncSummary.isSyncing,
                onClick = { runManualSync(SyncDirection.BOTH) }
            )

            if (isConfigured) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsOutlinedPillButton(
                        text = "仅上传",
                        icon = Icons.Rounded.CloudUpload,
                        enabled = !syncSummary.isSyncing,
                        onClick = { runManualSync(SyncDirection.UPLOAD) }
                    )
                    SettingsOutlinedPillButton(
                        text = "仅下载",
                        icon = Icons.Rounded.CloudDownload,
                        enabled = !syncSummary.isSyncing,
                        onClick = { runManualSync(SyncDirection.DOWNLOAD) }
                    )
                }
            }
        }

        // 设置行
        LaPlaceListRow(
            title = "WebDAV",
            subtitle = webdavShortSubtitle(syncPrefs.webDAV),
            onClick = { showWebDavSheet = true }
        )
        LaPlaceSwitchRow(
            title = "自动同步",
            checked = syncPrefs.autoSync,
            onCheckedChange = { enabled ->
                deps.preferences.updateSync {
                    it.copy(
                        autoSync = enabled,
                        syncOnLaunch = enabled,
                        syncOnBackground = enabled
                    )
                }
            }
        )
        LaPlaceSwitchRow(
            title = "仅 Wi-Fi",
            checked = wifiOnly,
            onCheckedChange = { enabled ->
                wifiOnly = enabled
                SettingsUiPrefs.setSyncWifiOnly(context, enabled)
            }
        )

        SettingsSubDivider()

        LaPlaceListRow(
            title = "备份",
            trailing = { SettingsChevron() },
            onClick = { showBackupSheet = true }
        )
        LaPlaceListRow(
            title = "恢复",
            trailing = { SettingsChevron() },
            onClick = { showRestoreSheet = true }
        )
    }

    // WebDAV 配置底部面板
    if (showWebDavSheet) {
        WebDavEditorSheet(
            deps = deps,
            initialConfig = syncPrefs.webDAV,
            initialPassword = webdavPassword,
            onSaved = { updatedCfg, updatedPwd ->
                webdavPassword = updatedPwd
                deps.preferences.updateSync { it.copy(webDAV = updatedCfg) }
                runCatching {
                    val ref = updatedCfg.passwordKeyRef
                    if (updatedPwd.isEmpty()) deps.secretStore.delete(ref)
                    else deps.secretStore.setString(ref, updatedPwd)
                }
                showWebDavSheet = false
                toast.success("已保存")
            },
            onDismiss = { showWebDavSheet = false }
        )
    }

    // 备份面板
    if (showBackupSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showBackupSheet = false },
            title = "备份"
        ) {
            LaPlaceSheetActionRow(
                icon = Icons.Rounded.SaveAlt,
                label = "导出备份",
                onClick = {
                    showBackupSheet = false
                    val dateStamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                    exportBackupLauncher.launch("LaPlace_Backup_$dateStamp.zip")
                }
            )
            LaPlaceSheetActionRow(
                icon = Icons.Rounded.History,
                label = "创建快照",
                onClick = {
                    showBackupSheet = false
                    scope.launch {
                        runCatching {
                            deps.databaseHelper.backupDatabase(deps.storage.backupsDirectory, maxBackups = 5)
                        }.onSuccess {
                            snapshotTick++
                            toast.success("已创建快照")
                        }.onFailure { err ->
                            toast.error(err.message ?: "创建失败")
                        }
                    }
                }
            )
            SettingsSubDivider(horizontalInset = true)
            LaPlaceSwitchRow(
                title = "包含密钥",
                checked = includeSecretsInBackup,
                onCheckedChange = { includeSecretsInBackup = it }
            )
        }
    }

    // 恢复面板
    if (showRestoreSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showRestoreSheet = false },
            title = "恢复"
        ) {
            LaPlaceSheetActionRow(
                icon = Icons.Rounded.Restore,
                label = "从文件恢复",
                onClick = {
                    showRestoreSheet = false
                    importBackupLauncher.launch(arrayOf("application/zip", "application/octet-stream", "*/*"))
                }
            )
            LaPlaceSheetActionRow(
                icon = Icons.Rounded.MoveToInbox,
                label = "迁移旧库",
                onClick = {
                    showRestoreSheet = false
                    importLegacyAnxLauncher.launch(arrayOf("*/*"))
                }
            )
            if (snapshots.isNotEmpty()) {
                SettingsSubDivider(horizontalInset = true)
                LaPlaceSectionLabel(title = "本地快照", modifier = Modifier.padding(top = 4.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 220.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    snapshots.forEach { snapFile ->
                        LaPlaceListRow(
                            title = formatDateTimeZh(snapFile.lastModified()),
                            subtitle = formatFileSize(snapFile.length()),
                            onClick = {
                                showRestoreSheet = false
                                pendingRestoreSnapshot = snapFile
                            }
                        )
                    }
                }
            }
        }
    }

    // 冲突选择对话框
    val activeConflict = conflictDetail
    if (activeConflict != null) {
        SyncConflictDialog(
            localModifiedMillis = activeConflict.first,
            remoteModifiedMillis = activeConflict.second,
            isResolving = isResolvingConflict,
            onChoice = { choice ->
                scope.launch {
                    isResolvingConflict = true
                    try {
                        val outcome = deps.syncCoordinator.resolveConflict(
                            choice = choice,
                            config = syncPrefs.webDAV,
                            passwordOverride = webdavPassword.takeIf { it.isNotEmpty() }
                        )
                        conflictDetail = null
                        if (choice != SyncConflictChoice.CANCEL) {
                            if (outcome.directionExecuted == SyncDirection.DOWNLOAD ||
                                outcome.downloadedFiles > 0 ||
                                outcome.mergedFromRemote ||
                                choice == SyncConflictChoice.USE_REMOTE ||
                                choice == SyncConflictChoice.MERGE_BOTH
                            ) {
                                BookCoverImageCache.clear()
                            }
                            deps.onLibraryMutated?.invoke()
                            toast.success(if (choice == SyncConflictChoice.MERGE_BOTH) "已合并同步" else "同步完成")
                        }
                    } catch (e: Throwable) {
                        toast.error(e.message ?: "处理失败")
                    } finally {
                        isResolvingConflict = false
                    }
                }
            }
        )
    }

    // 备份文件恢复确认
    val restoreUri = pendingRestoreZipUri
    if (restoreUri != null) {
        LaPlaceConfirmDialog(
            title = "恢复备份？",
            message = "将覆盖当前本地数据",
            confirmLabel = "恢复",
            destructive = true,
            onConfirm = {
                pendingRestoreZipUri = null
                scope.launch {
                    try {
                        val res = deps.libraryBackupService.importLibraryBackupFromUri(
                            context = context,
                            sourceUri = restoreUri,
                            restoreOptInSecrets = includeSecretsInBackup
                        )
                        res.restoredPreferences?.let { deps.preferences.applyBackupSnapshot(it) }
                        BookCoverImageCache.clear()
                        deps.databaseHelper.recordUserMutation()
                        snapshotTick++
                        deps.onLibraryMutated?.invoke()
                        toast.success("已恢复书库")
                    } catch (e: Throwable) {
                        toast.error(e.message ?: "恢复失败")
                    }
                }
            },
            onDismiss = { pendingRestoreZipUri = null }
        )
    }

    // 快照恢复确认
    val snapFile = pendingRestoreSnapshot
    if (snapFile != null) {
        LaPlaceConfirmDialog(
            title = "恢复快照？",
            message = formatDateTimeZh(snapFile.lastModified()),
            confirmLabel = "恢复",
            onConfirm = {
                pendingRestoreSnapshot = null
                scope.launch {
                    runCatching {
                        deps.databaseHelper.atomicReplaceDatabase(snapFile, deps.storage.backupsDirectory)
                    }.onSuccess {
                        BookCoverImageCache.clear()
                        deps.databaseHelper.recordUserMutation()
                        snapshotTick++
                        deps.onLibraryMutated?.invoke()
                        toast.success("已恢复快照")
                    }.onFailure { err ->
                        toast.error(err.message ?: "恢复失败")
                    }
                }
            },
            onDismiss = { pendingRestoreSnapshot = null }
        )
    }
}

private data class WebDavTestFeedback(
    val message: String,
    val isError: Boolean = false,
    val isWarning: Boolean = false
)

@Composable
private fun WebDavEditorSheet(
    deps: SettingsDependencies,
    initialConfig: WebDAVConfig,
    initialPassword: String,
    onSaved: (WebDAVConfig, String) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    var draftUrl by remember(initialConfig) { mutableStateOf(initialConfig.url) }
    var draftUser by remember(initialConfig) { mutableStateOf(initialConfig.username) }
    var draftPassword by remember(initialPassword) { mutableStateOf(initialPassword) }
    var draftBasePath by remember(initialConfig) { mutableStateOf(initialConfig.remoteBasePath) }
    var isTesting by remember { mutableStateOf(false) }
    var testFeedback by remember(initialConfig) { mutableStateOf<WebDavTestFeedback?>(null) }

    val previewConfig = remember(initialConfig, draftUrl, draftUser, draftBasePath) {
        initialConfig.copy(
            url = draftUrl.trim(),
            username = draftUser.trim(),
            remoteBasePath = draftBasePath.trim(),
            enabled = draftUrl.trim().isNotEmpty()
        )
    }
    val previewDatabaseUrl = remember(previewConfig) {
        SyncCoordinator.resolveFullRemoteUrl(previewConfig, "database.db")
    }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "WebDAV"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            SettingsOutlinedField(
                value = draftUrl,
                onValueChange = {
                    draftUrl = it
                    testFeedback = null
                },
                label = "服务器",
                placeholder = "https://dav.jianguoyun.com/dav/"
            )
            SettingsOutlinedField(
                value = draftUser,
                onValueChange = {
                    draftUser = it
                    testFeedback = null
                },
                label = "用户名"
            )
            SettingsSecretOutlinedField(
                value = draftPassword,
                onValueChange = {
                    draftPassword = it
                    testFeedback = null
                },
                label = "密码"
            )
            SettingsOutlinedField(
                value = draftBasePath,
                onValueChange = {
                    draftBasePath = it
                    testFeedback = null
                },
                label = "目录",
                placeholder = "留空则直接使用服务器地址"
            )

            if (previewDatabaseUrl.isNotEmpty()) {
                Text(
                    text = "同步地址：$previewDatabaseUrl",
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            val activeFeedback = testFeedback
            if (activeFeedback != null) {
                val baseColor = when {
                    activeFeedback.isError -> tokens.danger
                    activeFeedback.isWarning -> tokens.warning
                    else -> tokens.success
                }
                val tintColor = tokens.resolveTint(baseColor)
                val feedbackIcon = when {
                    activeFeedback.isError -> Icons.Rounded.ErrorOutline
                    activeFeedback.isWarning -> Icons.Rounded.Info
                    else -> Icons.Rounded.CheckCircleOutline
                }
                LaPlaceCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = if (tokens.isEInk) {
                        tokens.surfaceCanvas
                    } else {
                        baseColor.copy(alpha = 0.10f)
                    },
                    border = BorderStroke(
                        width = if (tokens.isEInk) 1.25.dp else 1.dp,
                        color = if (tokens.isEInk) tokens.hairline else tintColor.copy(alpha = 0.35f)
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(
                            imageVector = feedbackIcon,
                            contentDescription = null,
                            tint = tintColor,
                            modifier = Modifier
                                .padding(top = 2.dp)
                                .size(18.dp)
                        )
                        Text(
                            text = activeFeedback.message,
                            style = MaterialTheme.typography.bodySmall,
                            color = tintColor,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                SettingsOutlinedPillButton(
                    text = "测试",
                    loading = isTesting,
                    enabled = draftUrl.trim().isNotEmpty(),
                    onClick = {
                        scope.launch {
                            isTesting = true
                            testFeedback = null
                            try {
                                val candidate = initialConfig.copy(
                                    url = draftUrl.trim(),
                                    username = draftUser.trim(),
                                    remoteBasePath = draftBasePath.trim(),
                                    enabled = true
                                )
                                val result = deps.syncCoordinator.testConnectionDetailed(
                                    config = candidate,
                                    passwordOverride = draftPassword.takeIf { it.isNotEmpty() }
                                )
                                if (result.databaseExists) {
                                    val msg = "连接正常，已检测到云端书库"
                                    testFeedback = WebDavTestFeedback(message = msg)
                                    toast.success(msg)
                                } else {
                                    val msg = "连接正常，该路径尚无书库（${result.resolvedDatabaseUrl}）"
                                    testFeedback = WebDavTestFeedback(message = msg, isWarning = true)
                                    toast.warning("连接正常，该路径尚无书库")
                                }
                            } catch (e: Throwable) {
                                val errMsg = e.message ?: "连接失败"
                                testFeedback = WebDavTestFeedback(message = errMsg, isError = true)
                                toast.error(errMsg)
                            } finally {
                                isTesting = false
                            }
                        }
                    }
                )
                SettingsFilledPillButton(
                    text = "保存",
                    onClick = {
                        val cleanedUrl = draftUrl.trim()
                        val updated = initialConfig.copy(
                            url = cleanedUrl,
                            username = draftUser.trim(),
                            remoteBasePath = draftBasePath.trim(),
                            enabled = cleanedUrl.isNotEmpty()
                        )
                        onSaved(updated, draftPassword)
                    }
                )
            }
        }
    }
}

@Composable
internal fun SyncConflictDialog(
    localModifiedMillis: Long,
    remoteModifiedMillis: Long,
    isResolving: Boolean,
    onChoice: (SyncConflictChoice) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val shape = RoundedCornerShape(LaPlaceRadius.Sheet)
    AlertDialog(
        onDismissRequest = { if (!isResolving) onChoice(SyncConflictChoice.CANCEL) },
        shape = shape,
        containerColor = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerHigh,
        title = {
            Text(
                text = "同步冲突",
                style = MaterialTheme.typography.headlineSmall,
                color = tokens.textPrimary
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "本地：${formatDateTimeZh(localModifiedMillis)}\n云端：${formatDateTimeZh(remoteModifiedMillis)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary
                )
                Spacer(modifier = Modifier.height(2.dp))
                SettingsFilledPillButton(
                    text = "智能合并",
                    icon = Icons.AutoMirrored.Rounded.MergeType,
                    loading = isResolving,
                    onClick = { onChoice(SyncConflictChoice.MERGE_BOTH) },
                    modifier = Modifier.fillMaxWidth()
                )
                SettingsOutlinedPillButton(
                    text = "以本地为准",
                    icon = Icons.Rounded.CloudUpload,
                    enabled = !isResolving,
                    onClick = { onChoice(SyncConflictChoice.USE_LOCAL) },
                    modifier = Modifier.fillMaxWidth()
                )
                SettingsOutlinedPillButton(
                    text = "以云端为准",
                    icon = Icons.Rounded.CloudDownload,
                    enabled = !isResolving,
                    onClick = { onChoice(SyncConflictChoice.USE_REMOTE) },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(
                enabled = !isResolving,
                onClick = { onChoice(SyncConflictChoice.CANCEL) }
            ) {
                Text("取消", color = tokens.textSecondary)
            }
        }
    )
}

private fun webdavShortSubtitle(config: WebDAVConfig): String {
    val endpoint = SyncCoordinator.formatDisplayEndpoint(config)
    return endpoint.ifBlank { "未配置" }
}
