package com.laplacereader.android.ui.bookshelf

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplacereader.android.designsystem.BookCoverImageCache
import com.laplacereader.android.designsystem.LaPlaceCard
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceProgressBar
import com.laplacereader.android.designsystem.LaPlaceSheetActionRow
import com.laplacereader.android.designsystem.LaPlaceSpacing
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.android.ui.common.formatDateTimeZh
import com.laplacereader.android.ui.common.formatRelativeDateZh
import com.laplacereader.core.config.AppPreferences
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.SyncConflictChoice
import com.laplacereader.core.model.SyncDirection
import com.laplacereader.core.model.SyncStatus
import com.laplacereader.core.model.SyncTrigger
import com.laplacereader.core.security.SecretStore
import com.laplacereader.services.sync.SyncCoordinator
import com.laplacereader.services.sync.SyncError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Minimal native Material 3 cloud sync sheet:
 * quiet status line, concise manual sync trigger, clean conflict resolution, and sync settings entry.
 */
@Composable
fun SyncStatusSheet(
    syncCoordinator: SyncCoordinator,
    preferences: AppPreferences,
    onOpenSyncSettings: () -> Unit,
    onDismiss: () -> Unit,
    secretStore: SecretStore? = null,
    onSyncDataUpdated: (() -> Unit)? = null,
    books: List<Book> = emptyList(),
    storage: AppStoragePaths? = null
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    val syncState by syncCoordinator.state.collectAsState()
    val pendingConflict by syncCoordinator.pendingConflict.collectAsState()
    val syncSettings by preferences.sync.collectAsState()
    val webdav = syncSettings.webDAV
    val isConfigured = webdav.url.isNotBlank()

    var conflictTimestamps by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var localFilesRefreshTick by remember { mutableIntStateOf(0) }
    var cloudOnlyBooks by remember { mutableStateOf<List<Book>>(emptyList()) }
    var localAvailableCount by remember { mutableIntStateOf(0) }
    var isDownloadingAll by remember { mutableStateOf(false) }
    var downloadProgressText by remember { mutableStateOf("") }
    var downloadCompletedCount by remember { mutableIntStateOf(0) }
    var downloadTotalCount by remember { mutableIntStateOf(0) }

    LaunchedEffect(books, storage, localFilesRefreshTick, syncState.status) {
        val resolvedStorage = storage ?: return@LaunchedEffect
        val activeBooks = books.filter { !it.isDeleted }
        val (present, missing) = withContext(Dispatchers.IO) {
            activeBooks.partition { SyncCoordinator.isBookFilePresentLocally(it, resolvedStorage) }
        }
        localAvailableCount = present.size
        cloudOnlyBooks = missing
    }

    fun resolvePersistedPassword(): String? =
        secretStore?.let { webdav.resolvedPassword(it) }?.takeIf { it.isNotEmpty() }

    fun downloadAllCloudBooks() {
        val targets = cloudOnlyBooks
        if (!isConfigured || targets.isEmpty() || isDownloadingAll || syncState.isSyncing) return
        scope.launch {
            isDownloadingAll = true
            downloadCompletedCount = 0
            downloadTotalCount = targets.size
            var succeeded = 0
            var failed = 0
            var lastError: String? = null
            val password = resolvePersistedPassword()
            try {
                for ((idx, targetBook) in targets.withIndex()) {
                    downloadProgressText = "正在下载 (${idx + 1}/${targets.size})：《${targetBook.title.ifBlank { "书籍" }}》"
                    try {
                        syncCoordinator.downloadBookOnDemand(
                            book = targetBook,
                            config = webdav,
                            passwordOverride = password
                        )
                        succeeded += 1
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        failed += 1
                        lastError = t.message
                    }
                    downloadCompletedCount = idx + 1
                }
                localFilesRefreshTick += 1
                onSyncDataUpdated?.invoke()
                when {
                    failed == 0 -> toast.success("已下载 $succeeded 本云端书籍")
                    succeeded > 0 -> toast.warning("已下载 $succeeded 本，$failed 本失败")
                    else -> toast.error(lastError ?: "下载云端书籍失败")
                }
            } finally {
                isDownloadingAll = false
                downloadProgressText = ""
            }
        }
    }

    fun runSync(direction: SyncDirection) {
        if (!isConfigured) {
            toast.warning("请先配置云同步")
            return
        }
        scope.launch {
            try {
                val outcome = syncCoordinator.sync(
                    config = webdav,
                    direction = direction,
                    trigger = SyncTrigger.MANUAL,
                    passwordOverride = resolvePersistedPassword()
                )
                conflictTimestamps = null
                if (outcome.directionExecuted == SyncDirection.DOWNLOAD ||
                    outcome.downloadedFiles > 0 ||
                    outcome.mergedFromRemote
                ) {
                    BookCoverImageCache.clear()
                    onSyncDataUpdated?.invoke()
                }
                localFilesRefreshTick += 1
                val message = when {
                    outcome.skippedDueToFreshness -> "已是最新"
                    outcome.mergedFromRemote -> "已合并同步"
                    else -> "已同步"
                }
                toast.success(message)
            } catch (conflict: SyncError.ConflictRequiresDecision) {
                conflictTimestamps = conflict.localModifiedMillis to conflict.remoteModifiedMillis
                toast.warning("发现同步冲突")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                toast.error(t.message ?: "同步失败")
            }
        }
    }

    fun resolveConflict(choice: SyncConflictChoice) {
        scope.launch {
            try {
                val outcome = syncCoordinator.resolveConflict(
                    choice = choice,
                    config = webdav,
                    passwordOverride = resolvePersistedPassword()
                )
                conflictTimestamps = null
                if (choice != SyncConflictChoice.CANCEL) {
                    if (outcome.directionExecuted == SyncDirection.DOWNLOAD ||
                        outcome.downloadedFiles > 0 ||
                        outcome.mergedFromRemote ||
                        choice == SyncConflictChoice.USE_REMOTE ||
                        choice == SyncConflictChoice.MERGE_BOTH
                    ) {
                        BookCoverImageCache.clear()
                    }
                    onSyncDataUpdated?.invoke()
                    localFilesRefreshTick += 1
                    toast.success(if (choice == SyncConflictChoice.MERGE_BOTH) "已合并同步" else "已同步")
                } else {
                    toast.info("已取消")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                toast.error(t.message ?: "处理失败")
            }
        }
    }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "云同步"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            val lastSync = syncState.lastSyncTime ?: syncSettings.lastSyncTime
            val statusIcon = when (syncState.status) {
                SyncStatus.COMPLETED -> Icons.Outlined.CloudDone
                SyncStatus.FAILED -> Icons.Rounded.ErrorOutline
                SyncStatus.CONFLICT -> Icons.Rounded.WarningAmber
                SyncStatus.CONNECTING, SyncStatus.SYNCING_DATABASE, SyncStatus.SYNCING_FILES ->
                    Icons.Outlined.CloudSync
                SyncStatus.IDLE -> if (isConfigured) Icons.Outlined.CloudSync else Icons.Outlined.CloudOff
            }
            val statusTint = when (syncState.status) {
                SyncStatus.COMPLETED -> tokens.resolveTint(tokens.success)
                SyncStatus.FAILED -> tokens.resolveTint(tokens.danger)
                SyncStatus.CONFLICT -> tokens.resolveTint(tokens.warning)
                else -> tokens.textSecondary
            }
            val statusLine = when {
                !isConfigured -> "尚未配置"
                syncState.isSyncing -> "正在同步"
                syncState.status == SyncStatus.CONFLICT || conflictTimestamps != null -> "发现同步冲突"
                syncState.status == SyncStatus.FAILED -> "同步失败"
                else -> "上次同步 · ${formatRelativeDateZh(lastSync, emptyLabel = "从未同步")}"
            }

            // Quiet status line
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = statusTint,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = statusLine,
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            if (syncState.isSyncing) {
                LaPlaceProgressBar(
                    progress = syncState.clampedProgress.toFloat(),
                    height = 4.dp,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 10.dp)
                )
            }

            // Quiet local vs cloud-only book storage summary
            val totalTrackedBooks = localAvailableCount + cloudOnlyBooks.size
            if (storage != null && totalTrackedBooks > 0) {
                Text(
                    text = if (cloudOnlyBooks.isNotEmpty()) {
                        "本地已缓存 $localAvailableCount 本 · 仅云端 ${cloudOnlyBooks.size} 本"
                    } else {
                        "全部 $localAvailableCount 本书已缓存在本地"
                    },
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 4.dp)
                )
            }

            if (isDownloadingAll) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            color = tokens.accent,
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = downloadProgressText.ifBlank { "正在下载云端书籍…" },
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = tokens.textSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    LaPlaceProgressBar(
                        progress = downloadCompletedCount.toFloat() / downloadTotalCount.coerceAtLeast(1),
                        height = 4.dp
                    )
                }
            }

            if (syncState.status == SyncStatus.FAILED && !syncState.errorMessage.isNullOrBlank()) {
                val dangerColor = tokens.resolveTint(tokens.danger)
                LaPlaceCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    containerColor = if (tokens.isEInk) {
                        tokens.surfaceCanvas
                    } else {
                        tokens.danger.copy(alpha = 0.10f)
                    },
                    border = BorderStroke(
                        width = if (tokens.isEInk) 1.25.dp else 1.dp,
                        color = if (tokens.isEInk) tokens.hairline else dangerColor.copy(alpha = 0.35f)
                    ),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
                ) {
                    Text(
                        text = syncState.errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = dangerColor,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }

            // Clean conflict resolution block (only when conflict exists)
            if (syncState.status == SyncStatus.CONFLICT || conflictTimestamps != null) {
                val timestamps = conflictTimestamps ?: pendingConflict?.let {
                    it.localModifiedMillis to it.remoteModifiedMillis
                }
                LaPlaceCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 12.dp),
                    containerColor = if (tokens.isEInk) {
                        tokens.surfaceCanvas
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    },
                    border = if (tokens.isEInk) {
                        BorderStroke(1.25.dp, tokens.hairline)
                    } else {
                        null
                    },
                    contentPadding = PaddingValues(LaPlaceSpacing.lg)
                ) {
                    Text(
                        text = "同步冲突",
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = tokens.textPrimary
                    )
                    if (timestamps != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        Text(
                            text = "本地 · ${formatDateTimeZh(timestamps.first)}",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = tokens.textSecondary
                        )
                        Text(
                            text = "云端 · ${formatDateTimeZh(timestamps.second)}",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = tokens.textSecondary
                        )
                    }
                    Spacer(modifier = Modifier.height(12.dp))
                    Button(
                        onClick = { resolveConflict(SyncConflictChoice.MERGE_BOTH) },
                        enabled = !syncState.isSyncing,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tokens.accent,
                            contentColor = tokens.onAccent
                        ),
                        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                    ) {
                        Text("智能合并", style = MaterialTheme.typography.labelLarge)
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedButton(
                            onClick = { resolveConflict(SyncConflictChoice.USE_LOCAL) },
                            enabled = !syncState.isSyncing,
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp),
                            shape = CircleShape,
                            border = BorderStroke(if (tokens.isEInk) 1.25.dp else 1.dp, tokens.hairline)
                        ) {
                            Text("保留本地", color = tokens.textPrimary, style = MaterialTheme.typography.labelMedium)
                        }
                        OutlinedButton(
                            onClick = { resolveConflict(SyncConflictChoice.USE_REMOTE) },
                            enabled = !syncState.isSyncing,
                            modifier = Modifier
                                .weight(1f)
                                .height(40.dp),
                            shape = CircleShape,
                            border = BorderStroke(if (tokens.isEInk) 1.25.dp else 1.dp, tokens.hairline)
                        ) {
                            Text("使用云端", color = tokens.textPrimary, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    TextButton(
                        onClick = { resolveConflict(SyncConflictChoice.CANCEL) },
                        enabled = !syncState.isSyncing,
                        modifier = Modifier.align(Alignment.End)
                    ) {
                        Text("取消", color = tokens.textSecondary)
                    }
                }
            }

            // Primary action pill button
            Spacer(modifier = Modifier.height(12.dp))
            Button(
                onClick = {
                    if (isConfigured) {
                        runSync(SyncDirection.BOTH)
                    } else {
                        onDismiss()
                        onOpenSyncSettings()
                    }
                },
                enabled = !syncState.isSyncing && !isDownloadingAll,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp)
                    .height(48.dp),
                shape = CircleShape,
                colors = ButtonDefaults.buttonColors(
                    containerColor = tokens.accent,
                    contentColor = tokens.onAccent
                ),
                elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
            ) {
                if (syncState.isSyncing) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        color = tokens.onAccent,
                        strokeWidth = 2.dp
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("同步中", style = MaterialTheme.typography.labelLarge)
                } else {
                    Icon(
                        imageVector = if (isConfigured) Icons.Rounded.Sync else Icons.Outlined.Settings,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isConfigured) "立即同步" else "配置同步",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                    )
                }
            }

            if (isConfigured && cloudOnlyBooks.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
                OutlinedButton(
                    onClick = ::downloadAllCloudBooks,
                    enabled = !isDownloadingAll && !syncState.isSyncing,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .height(44.dp),
                    shape = CircleShape,
                    border = BorderStroke(if (tokens.isEInk) 1.25.dp else 1.dp, tokens.hairline)
                ) {
                    if (isDownloadingAll) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(15.dp),
                            color = tokens.textPrimary,
                            strokeWidth = 2.dp
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "下载中 ($downloadCompletedCount/$downloadTotalCount)",
                            color = tokens.textPrimary,
                            style = MaterialTheme.typography.labelLarge.tabular()
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Outlined.CloudDownload,
                            contentDescription = null,
                            tint = tokens.textPrimary,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "下载全部云端书籍（${cloudOnlyBooks.size}）",
                            color = tokens.textPrimary,
                            style = MaterialTheme.typography.labelLarge.tabular()
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            if (isConfigured) {
                LaPlaceSheetActionRow(
                    icon = Icons.Outlined.CloudUpload,
                    label = "仅上传",
                    onClick = { if (!syncState.isSyncing && !isDownloadingAll) runSync(SyncDirection.UPLOAD) }
                )
                LaPlaceSheetActionRow(
                    icon = Icons.Outlined.CloudDownload,
                    label = "仅下载",
                    onClick = { if (!syncState.isSyncing && !isDownloadingAll) runSync(SyncDirection.DOWNLOAD) }
                )
                LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
            }

            LaPlaceSheetActionRow(
                icon = Icons.Outlined.Settings,
                label = "同步设置",
                onClick = {
                    onDismiss()
                    onOpenSyncSettings()
                }
            )
        }
    }
}
