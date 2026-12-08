package com.laplacereader.services.sync

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.laplacereader.core.config.AppLogger
import com.laplacereader.core.config.AppPreferences
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.AnxReaderMigrationImporter
import com.laplacereader.core.database.BookRepository
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookSyncStatus
import com.laplacereader.core.model.Iso8601DateHelper
import com.laplacereader.core.model.NotesJSONPayload
import com.laplacereader.core.model.SyncConflictChoice
import com.laplacereader.core.model.SyncDirection
import com.laplacereader.core.model.SyncStatus
import com.laplacereader.core.model.SyncSummary
import com.laplacereader.core.model.SyncTrigger
import com.laplacereader.core.model.WebDAVConfig
import com.laplacereader.core.security.InMemorySecretStore
import com.laplacereader.core.security.SecretStore
import com.laplacereader.services.network.NetworkClientFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * WebDAV 同步错误（纯简体中文用户提示）。
 */
sealed class SyncError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    data object NotConfigured : SyncError("尚未配置或启用 WebDAV 同步。")
    data object AlreadySyncing : SyncError("当前已有同步任务正在进行中。")
    data object EmptyLocalLibraryUploadRejected : SyncError(
        "为保护云端数据已阻止上传：本地书库当前共有 0 本书，请改用“仅下载”从 WebDAV 恢复数据。"
    )
    class RemoteDatabaseNotFound(val remoteUrl: String) : SyncError(
        "云端未找到数据库（HTTP 404）：$remoteUrl。本地当前为 0 本书，请确认服务器地址与目录名是否与另一端一致。"
    )
    data object RemoteDatabaseEmpty : SyncError("云端数据库包含 0 本书，为防止覆盖本地书库已拒绝恢复。")
    class ConflictRequiresDecision(
        val localModifiedMillis: Long,
        val remoteModifiedMillis: Long
    ) : SyncError(
        "检测到同步冲突（本地：${Iso8601DateHelper.format(localModifiedMillis)}，云端：${Iso8601DateHelper.format(remoteModifiedMillis)}），请选择以本地为准、以云端为准或智能合并。"
    )
    class DatabaseDownloadFailed(val detail: String, cause: Throwable? = null) :
        SyncError("云端数据库下载或校验失败（已安全中止，未清理任何文件）：$detail", cause)
    class BookFileUnavailableRemotely(val fileName: String) :
        SyncError("WebDAV 服务器上未找到书籍文件“$fileName”。")
}

/**
 * 单次同步执行结果摘要。
 */
data class SyncOutcome(
    val directionExecuted: SyncDirection?,
    val uploadedFiles: Int = 0,
    val downloadedFiles: Int = 0,
    val prunedRemoteFiles: Int = 0,
    val prunedLocalFiles: Int = 0,
    val skippedDueToFreshness: Boolean = false,
    val mergedFromRemote: Boolean = false,
    val completedAtMillis: Long = System.currentTimeMillis()
)

/**
 * WebDAV 连接测试详细结果，指示目标同步路径下是否已检测到云端数据库。
 */
data class TestConnectionResult(
    val databaseExists: Boolean,
    val resolvedDatabaseUrl: String
)

/**
 * 同步冲突双方修改时间摘要。
 */
data class SyncConflictInfo(
    val localModifiedMillis: Long,
    val remoteModifiedMillis: Long
)

/**
 * 独立于 SQLite 之外持久化的同步基线（防止写入 `tb_sync_state` 污染数据库 mtime）。
 */
data class SyncBaseline(
    val lastSyncTimeMillis: Long? = null,
    val lastSyncedRemoteETag: String? = null,
    val lastSyncedRemoteModifiedMillis: Long? = null,
    val localDataRevision: Long = 0L,
    val lastSyncedLocalRevision: Long = 0L,
    val lastSyncedServerKey: String? = null
)

/**
 * 同步基线读写存储接口（生产环境由 [AppPreferencesSyncBaselineStore] 持久化至 SharedPreferences，
 * 单元测试可使用 [InMemorySyncBaselineStore] 或默认会话存储）。
 */
interface SyncBaselineStore {
    fun read(): SyncBaseline
    fun update(transform: (SyncBaseline) -> SyncBaseline): SyncBaseline
}

class InMemorySyncBaselineStore(
    initial: SyncBaseline = SyncBaseline()
) : SyncBaselineStore {
    private val lock = Any()
    private var current: SyncBaseline = initial

    override fun read(): SyncBaseline = synchronized(lock) { current }

    override fun update(transform: (SyncBaseline) -> SyncBaseline): SyncBaseline = synchronized(lock) {
        val next = transform(current)
        current = next
        next
    }

    fun attachTo(dbHelper: LaPlaceDatabaseHelper, listenerKey: String = DEFAULT_LISTENER_KEY) {
        dbHelper.registerUserMutationListener(listenerKey) {
            update { it.copy(localDataRevision = it.localDataRevision + 1L) }
        }
    }

    companion object {
        private const val DEFAULT_LISTENER_KEY = "sync.baseline.in_memory"
    }
}

class AppPreferencesSyncBaselineStore(
    private val preferences: AppPreferences
) : SyncBaselineStore {
    override fun read(): SyncBaseline {
        val s = preferences.sync.value
        return SyncBaseline(
            lastSyncTimeMillis = s.lastSyncTime,
            lastSyncedRemoteETag = s.lastSyncedRemoteETag,
            lastSyncedRemoteModifiedMillis = s.lastSyncedRemoteModifiedMillis,
            localDataRevision = s.localDataRevision,
            lastSyncedLocalRevision = s.lastSyncedLocalRevision,
            lastSyncedServerKey = s.lastSyncedServerKey
        )
    }

    override fun update(transform: (SyncBaseline) -> SyncBaseline): SyncBaseline {
        lateinit var result: SyncBaseline
        preferences.updateSync { s ->
            val current = SyncBaseline(
                lastSyncTimeMillis = s.lastSyncTime,
                lastSyncedRemoteETag = s.lastSyncedRemoteETag,
                lastSyncedRemoteModifiedMillis = s.lastSyncedRemoteModifiedMillis,
                localDataRevision = s.localDataRevision,
                lastSyncedLocalRevision = s.lastSyncedLocalRevision,
                lastSyncedServerKey = s.lastSyncedServerKey
            )
            val next = transform(current)
            result = next
            s.copy(
                lastSyncTime = next.lastSyncTimeMillis,
                lastSyncedRemoteETag = next.lastSyncedRemoteETag,
                lastSyncedRemoteModifiedMillis = next.lastSyncedRemoteModifiedMillis,
                localDataRevision = next.localDataRevision,
                lastSyncedLocalRevision = next.lastSyncedLocalRevision,
                lastSyncedServerKey = next.lastSyncedServerKey
            )
        }
        return result
    }

    fun attachTo(dbHelper: LaPlaceDatabaseHelper) {
        dbHelper.registerUserMutationListener(LISTENER_KEY) {
            update { it.copy(localDataRevision = it.localDataRevision + 1L) }
        }
    }

    companion object {
        private const val LISTENER_KEY = "sync.baseline.app_preferences"
    }
}

internal class DatabaseSessionSyncBaselineStore(
    private val dbHelper: LaPlaceDatabaseHelper,
    initial: SyncBaseline = SyncBaseline()
) : SyncBaselineStore {
    private val lock = Any()
    private var baseline: SyncBaseline = initial
    private var observedDbMutationVersion: Long = 0L

    private fun syncRevisionFromDbLocked() {
        val currentDbVersion = dbHelper.userMutationVersion.value
        if (currentDbVersion > observedDbMutationVersion) {
            val delta = currentDbVersion - observedDbMutationVersion
            observedDbMutationVersion = currentDbVersion
            baseline = baseline.copy(localDataRevision = baseline.localDataRevision + delta)
        }
    }

    override fun read(): SyncBaseline = synchronized(lock) {
        syncRevisionFromDbLocked()
        baseline
    }

    override fun update(transform: (SyncBaseline) -> SyncBaseline): SyncBaseline = synchronized(lock) {
        syncRevisionFromDbLocked()
        val next = transform(baseline)
        baseline = next
        next
    }
}

/**
 * 线程安全的 WebDAV 同步协调器。
 *
 * 完整安全保障：
 * 1. 通过协程 [Mutex] 非阻塞 `tryLock()` 保证同一时间仅有一个同步任务运行，杜绝并发状态竞态。
 * 2. 外部同步基线（[SyncBaselineStore]）记录远端 ETag/服务器修改时间与本地用户变更版本号，绝不向 SQLite 写入同步状态，
 *    彻底消除跨设备时钟偏移与 DB mtime 污染导致的误覆盖和乒乓同步。
 * 3. 空库上传防护（[NotesJSONPayload.shouldRejectEmptyLibraryUpload]）：本地有效书籍为 0 时拒绝上传覆盖云端。
 * 4. 原子数据库上传：先 `PUT` 到 `<base>/database.tmp.db` 再 `MOVE` 覆盖 `<base>/database.db`
 *    （服务器不支持 `MOVE` 时回退直接 `PUT` 覆盖，绝不先删除远端数据库）。
 * 5. 明确区分 HTTP 404 与网络/鉴权故障，避免网络异常误判为云端空库。
 * 6. 安全数据库下载：强制 `PRAGMA integrity_check` + 有效书籍数量 > 0 + 自动备份 + 原子替换；
 *    数据库下载或校验失败时立即中止，绝不执行任何孤立文件清理。
 * 7. 冲突处理支持 `USE_LOCAL`、`USE_REMOTE`、`MERGE_BOTH`（事务级智能合并后上传）与 `CANCEL`。
 * 8. 安全孤立文件清理：仅在权威推送（`UPLOAD`/`MERGE_BOTH`）时清理远端孤立文件，仅在下载/合并时清理本地孤立文件。
 * 9. 支持仅云端省空间管理（[syncStatus]、[releaseLocalBook]、[downloadBookOnDemand]）。
 */
class SyncCoordinator(
    private val dbHelper: LaPlaceDatabaseHelper,
    private val storage: AppStoragePaths,
    private val secretStore: SecretStore = InMemorySecretStore(),
    private val clientFactory: NetworkClientFactory = NetworkClientFactory(),
    initialLastSyncTimeMillis: Long? = null,
    private val baselineStore: SyncBaselineStore = DatabaseSessionSyncBaselineStore(
        dbHelper = dbHelper,
        initial = SyncBaseline(lastSyncTimeMillis = initialLastSyncTimeMillis)
    ),
    private val transportFactory: ((WebDAVConfig, String) -> WebDAVTransport)? = null
) {
    private val bookRepository = BookRepository(dbHelper)
    private val syncMutex = Mutex()

    private val activeDownloadingBookIds = ConcurrentHashMap.newKeySet<Long>()
    private val activeUploadingBookIds = ConcurrentHashMap.newKeySet<Long>()
    private val perBookDownloadLocks = ConcurrentHashMap<Long, Mutex>()

    private val _state = MutableStateFlow(
        SyncSummary(lastSyncTime = baselineStore.read().lastSyncTimeMillis ?: initialLastSyncTimeMillis)
    )
    val state: StateFlow<SyncSummary> = _state.asStateFlow()

    private val _status = MutableStateFlow(SyncStatus.IDLE)
    val status: StateFlow<SyncStatus> = _status.asStateFlow()

    private val _pendingConflict = MutableStateFlow<SyncConflictInfo?>(null)
    val pendingConflict: StateFlow<SyncConflictInfo?> = _pendingConflict.asStateFlow()

    fun currentState(): SyncSummary = _state.value

    fun currentBaseline(): SyncBaseline = baselineStore.read()

    fun setLastSyncTime(epochMillis: Long?) {
        baselineStore.update { it.copy(lastSyncTimeMillis = epochMillis) }
        val next = _state.value.copy(lastSyncTime = epochMillis)
        _state.value = next
    }

    /**
     * 测试 WebDAV 连通性与账号凭据。
     */
    suspend fun testConnection(
        config: WebDAVConfig,
        passwordOverride: String? = null
    ) {
        val client = makeTransport(config, passwordOverride)
        client.testConnection()
    }

    /**
     * 测试 WebDAV 根目录连通性与鉴权，并探测目标同步路径下是否已存在云端书库数据库（含旧版 Anx 路径兼容）。
     */
    suspend fun testConnectionDetailed(
        config: WebDAVConfig,
        passwordOverride: String? = null
    ): TestConnectionResult {
        val client = makeTransport(config, passwordOverride)
        client.testConnection()

        val remoteBase = effectiveRemoteBase(config)
        val primaryDbPath = joinRemotePath(remoteBase, "database.db")
        val primaryDbUrl = resolveFullRemoteUrl(config, "database.db")

        val primaryLookup = client.readProps(primaryDbPath)
        if (primaryLookup is WebDAVPropsLookupResult.Found) {
            return TestConnectionResult(
                databaseExists = true,
                resolvedDatabaseUrl = primaryDbUrl
            )
        }

        val legacyCandidates = listOf("database7.db", "data/database7.db")
        for (legacyRel in legacyCandidates) {
            val legacyPath = joinRemotePath(remoteBase, legacyRel)
            val legacyLookup = try {
                client.readProps(legacyPath)
            } catch (ce: CancellationException) {
                throw ce
            } catch (auth: WebDAVError.Unauthorized) {
                throw auth
            } catch (_: Throwable) {
                null
            }
            if (legacyLookup is WebDAVPropsLookupResult.Found) {
                return TestConnectionResult(
                    databaseExists = true,
                    resolvedDatabaseUrl = resolveFullRemoteUrl(config, legacyRel)
                )
            }
        }

        return TestConnectionResult(
            databaseExists = false,
            resolvedDatabaseUrl = primaryDbUrl
        )
    }

    /**
     * 执行完整数据库与文件同步周期。
     */
    suspend fun sync(
        config: WebDAVConfig,
        direction: SyncDirection = SyncDirection.BOTH,
        trigger: SyncTrigger = SyncTrigger.MANUAL,
        passwordOverride: String? = null,
        allowPruneOrphans: Boolean = true
    ): SyncOutcome {
        if (!config.enabled && trigger != SyncTrigger.MANUAL) {
            throw SyncError.NotConfigured
        }
        if (!syncMutex.tryLock()) {
            throw SyncError.AlreadySyncing
        }

        try {
            _pendingConflict.value = null
            updateState(
                status = SyncStatus.CONNECTING,
                isSyncing = true,
                message = "正在连接 WebDAV…",
                progress = 0.05,
                errorMessage = null
            )

            val initialBaseline = baselineStore.read()
            val syncStartRevision = initialBaseline.localDataRevision
            val currentServerKey = buildServerKey(config)

            val client = makeTransport(config, passwordOverride)
            val remoteBase = effectiveRemoteBase(config)
            val remoteDBPath = joinRemotePath(remoteBase, "database.db")
            val remoteTmpDBPath = joinRemotePath(remoteBase, "database.tmp.db")
            val legacyRemoteDBPaths = listOf(
                joinRemotePath(remoteBase, "database7.db"),
                joinRemotePath(remoteBase, "data/database7.db")
            )
            val remoteFilesDir = joinRemotePath(remoteBase, "data/file")
            val remoteCoversDir = joinRemotePath(remoteBase, "data/cover")
            val fullDbUrl = resolveFullRemoteUrl(config, "database.db")

            // 步骤 1：探测远端数据库属性（严格区分 404 与网络故障；仅在需要上传时才按需建目录）
            updateState(
                status = SyncStatus.SYNCING_DATABASE,
                isSyncing = true,
                message = "正在检查云端数据库…",
                progress = 0.15
            )
            var effectiveRemoteDBPath = remoteDBPath
            var remoteLookup = client.readProps(remoteDBPath)
            if (remoteLookup is WebDAVPropsLookupResult.NotFound && direction != SyncDirection.UPLOAD) {
                for (legacyPath in legacyRemoteDBPaths) {
                    val legacyLookup = try {
                        client.readProps(legacyPath)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (auth: WebDAVError.Unauthorized) {
                        throw auth
                    } catch (_: Throwable) {
                        null
                    }
                    if (legacyLookup is WebDAVPropsLookupResult.Found) {
                        remoteLookup = legacyLookup
                        effectiveRemoteDBPath = legacyPath
                        break
                    }
                }
            }

            val localBookCount = bookRepository.countNonDeleted()
            val localModified = dbHelper.latestModificationTime().takeIf { it > 0L }
                ?: System.currentTimeMillis()

            val resolvedDirection: SyncDirection? = when (direction) {
                SyncDirection.UPLOAD -> {
                    if (NotesJSONPayload.shouldRejectEmptyLibraryUpload(localBookCount, SyncDirection.UPLOAD)) {
                        throw SyncError.EmptyLocalLibraryUploadRejected
                    }
                    SyncDirection.UPLOAD
                }

                SyncDirection.DOWNLOAD -> {
                    when (remoteLookup) {
                        is WebDAVPropsLookupResult.NotFound ->
                            throw SyncError.DatabaseDownloadFailed("云端未找到数据库（HTTP 404）：$fullDbUrl")
                        is WebDAVPropsLookupResult.Found -> SyncDirection.DOWNLOAD
                    }
                }

                SyncDirection.BOTH -> {
                    when (val found = remoteLookup) {
                        is WebDAVPropsLookupResult.NotFound -> {
                            // 远端明确 404 不存在 -> 本地为 0 本书时报告具体 404 URL，本地非空时执行首次上传
                            if (localBookCount <= 0) {
                                throw SyncError.RemoteDatabaseNotFound(fullDbUrl)
                            }
                            SyncDirection.UPLOAD
                        }

                        is WebDAVPropsLookupResult.Found -> {
                            val remoteRes = found.resource
                            val remoteMod = remoteRes.lastModifiedEpochMillis ?: 0L
                            val hasBaseline = (initialBaseline.lastSyncedServerKey == currentServerKey) &&
                                (!initialBaseline.lastSyncedRemoteETag.isNullOrBlank() ||
                                    initialBaseline.lastSyncedRemoteModifiedMillis != null)

                            val remoteChanged = isRemoteChanged(
                                hasBaseline = hasBaseline,
                                remoteResource = remoteRes,
                                baseline = initialBaseline
                            )
                            val localChanged = if (hasBaseline) {
                                syncStartRevision > initialBaseline.lastSyncedLocalRevision
                            } else {
                                localBookCount > 0
                            }

                            when {
                                localBookCount == 0 -> SyncDirection.DOWNLOAD
                                !hasBaseline && localBookCount > 0 -> {
                                    raiseConflict(
                                        localModifiedMillis = localModified,
                                        remoteModifiedMillis = remoteMod,
                                        statusMessage = "同步冲突：首次关联检测到本地与云端均有书库数据。"
                                    )
                                }
                                !localChanged && !remoteChanged -> null
                                !localChanged && remoteChanged -> SyncDirection.DOWNLOAD
                                localChanged && !remoteChanged -> SyncDirection.UPLOAD
                                else -> {
                                    raiseConflict(
                                        localModifiedMillis = localModified,
                                        remoteModifiedMillis = remoteMod,
                                        statusMessage = "同步冲突：本地与云端均有更新。"
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 步骤 2：执行数据库同步（必须先成功，才能继续同步或清理文件！）
            when (resolvedDirection) {
                SyncDirection.UPLOAD -> {
                    ensureRemoteDirectory(client, remoteBase)
                    uploadDatabaseAtomically(
                        client = client,
                        remoteDBPath = remoteDBPath,
                        remoteTmpDBPath = remoteTmpDBPath
                    )
                    val postUploadRes = (runCatching { client.readProps(remoteDBPath) }.getOrNull()
                        as? WebDAVPropsLookupResult.Found)?.resource
                    baselineStore.update { current ->
                        current.copy(
                            lastSyncedRemoteETag = postUploadRes?.etag,
                            lastSyncedRemoteModifiedMillis = postUploadRes?.lastModifiedEpochMillis,
                            lastSyncedLocalRevision = syncStartRevision,
                            lastSyncedServerKey = currentServerKey
                        )
                    }
                }
                SyncDirection.DOWNLOAD -> {
                    downloadAndVerifyDatabase(
                        client = client,
                        remoteDBPath = effectiveRemoteDBPath
                    )
                    var downloadedRes = (remoteLookup as? WebDAVPropsLookupResult.Found)?.resource
                    if (downloadedRes == null ||
                        (downloadedRes.etag.isNullOrBlank() && downloadedRes.lastModifiedEpochMillis == null)
                    ) {
                        downloadedRes = (runCatching { client.readProps(effectiveRemoteDBPath) }.getOrNull()
                            as? WebDAVPropsLookupResult.Found)?.resource ?: downloadedRes
                    }
                    baselineStore.update { current ->
                        current.copy(
                            lastSyncedRemoteETag = downloadedRes?.etag,
                            lastSyncedRemoteModifiedMillis = downloadedRes?.lastModifiedEpochMillis,
                            lastSyncedLocalRevision = current.localDataRevision,
                            lastSyncedServerKey = currentServerKey
                        )
                    }
                }
                else -> Unit
            }

            // 步骤 3：仅在数据库校验成功后同步书库文件与封面
            updateState(
                status = SyncStatus.SYNCING_FILES,
                isSyncing = true,
                message = "正在同步书库文件…",
                progress = 0.50
            )
            val fileStats = syncFilesAfterVerifiedDatabase(
                client = client,
                remoteFilesDir = remoteFilesDir,
                remoteCoversDir = remoteCoversDir,
                allowPruneRemote = allowPruneOrphans && resolvedDirection == SyncDirection.UPLOAD,
                allowPruneLocal = allowPruneOrphans && resolvedDirection == SyncDirection.DOWNLOAD
            )

            val finishedAt = System.currentTimeMillis()
            baselineStore.update { it.copy(lastSyncTimeMillis = finishedAt) }

            val finalLocalCount = bookRepository.countNonDeleted()
            updateState(
                status = SyncStatus.COMPLETED,
                isSyncing = false,
                message = "同步完成",
                progress = 1.0,
                completedFiles = fileStats.uploaded + fileStats.downloaded,
                totalFiles = fileStats.uploaded + fileStats.downloaded,
                uploadedFiles = fileStats.uploaded,
                downloadedFiles = fileStats.downloaded,
                lastSyncTime = finishedAt,
                localBookCount = finalLocalCount,
                remoteBookCount = fileStats.remoteBookCount,
                errorMessage = null
            )

            return SyncOutcome(
                directionExecuted = resolvedDirection,
                uploadedFiles = fileStats.uploaded,
                downloadedFiles = fileStats.downloaded,
                prunedRemoteFiles = fileStats.prunedRemote,
                prunedLocalFiles = fileStats.prunedLocal,
                skippedDueToFreshness = resolvedDirection == null &&
                    fileStats.uploaded == 0 &&
                    fileStats.downloaded == 0,
                mergedFromRemote = false,
                completedAtMillis = finishedAt
            )
        } catch (ce: CancellationException) {
            if (_state.value.status != SyncStatus.CONFLICT) {
                updateState(
                    status = SyncStatus.IDLE,
                    isSyncing = false,
                    message = "同步已取消",
                    progress = 0.0,
                    errorMessage = null
                )
            }
            throw ce
        } catch (t: Throwable) {
            if (_state.value.status != SyncStatus.CONFLICT) {
                updateState(
                    status = SyncStatus.FAILED,
                    isSyncing = false,
                    message = "同步失败",
                    progress = 0.0,
                    errorMessage = t.message ?: "未知同步错误"
                )
            }
            throw t
        } finally {
            syncMutex.unlock()
        }
    }

    /**
     * 解决同步冲突：
     * - [SyncConflictChoice.USE_LOCAL]：以本地为准上传覆盖云端
     * - [SyncConflictChoice.USE_REMOTE]：以云端为准下载覆盖本地
     * - [SyncConflictChoice.MERGE_BOTH]：下载云端库至暂存区校验并在事务内智能合并书籍、笔记、阅读时长、分组与标签，随后原子上传并同步文件
     * - [SyncConflictChoice.CANCEL]：取消同步并将状态重置为空闲
     */
    suspend fun resolveConflict(
        choice: SyncConflictChoice,
        config: WebDAVConfig,
        passwordOverride: String? = null,
        allowPruneOrphans: Boolean = true
    ): SyncOutcome {
        return when (choice) {
            SyncConflictChoice.CANCEL -> {
                if (!syncMutex.tryLock()) {
                    throw SyncError.AlreadySyncing
                }
                try {
                    _pendingConflict.value = null
                    updateState(
                        status = SyncStatus.IDLE,
                        isSyncing = false,
                        message = "已取消同步",
                        progress = 0.0,
                        errorMessage = null
                    )
                    SyncOutcome(
                        directionExecuted = null,
                        skippedDueToFreshness = true
                    )
                } finally {
                    syncMutex.unlock()
                }
            }

            SyncConflictChoice.USE_LOCAL -> {
                sync(
                    config = config,
                    direction = SyncDirection.UPLOAD,
                    trigger = SyncTrigger.MANUAL,
                    passwordOverride = passwordOverride,
                    allowPruneOrphans = allowPruneOrphans
                )
            }

            SyncConflictChoice.USE_REMOTE -> {
                sync(
                    config = config,
                    direction = SyncDirection.DOWNLOAD,
                    trigger = SyncTrigger.MANUAL,
                    passwordOverride = passwordOverride,
                    allowPruneOrphans = allowPruneOrphans
                )
            }

            SyncConflictChoice.MERGE_BOTH -> {
                executeMergeBoth(
                    config = config,
                    passwordOverride = passwordOverride,
                    allowPruneOrphans = allowPruneOrphans
                )
            }
        }
    }

    private suspend fun executeMergeBoth(
        config: WebDAVConfig,
        passwordOverride: String?,
        allowPruneOrphans: Boolean
    ): SyncOutcome {
        if (!syncMutex.tryLock()) {
            throw SyncError.AlreadySyncing
        }

        try {
            _pendingConflict.value = null
            updateState(
                status = SyncStatus.CONNECTING,
                isSyncing = true,
                message = "正在连接 WebDAV 以合并书库…",
                progress = 0.05,
                errorMessage = null
            )

            val currentServerKey = buildServerKey(config)
            val client = makeTransport(config, passwordOverride)
            val remoteBase = effectiveRemoteBase(config)
            val remoteDBPath = joinRemotePath(remoteBase, "database.db")
            val remoteTmpDBPath = joinRemotePath(remoteBase, "database.tmp.db")
            val legacyRemoteDBPaths = listOf(
                joinRemotePath(remoteBase, "database7.db"),
                joinRemotePath(remoteBase, "data/database7.db")
            )
            val remoteFilesDir = joinRemotePath(remoteBase, "data/file")
            val remoteCoversDir = joinRemotePath(remoteBase, "data/cover")

            updateState(
                status = SyncStatus.SYNCING_DATABASE,
                isSyncing = true,
                message = "正在获取云端数据库以执行智能合并…",
                progress = 0.15
            )
            var effectiveRemoteDBPath = remoteDBPath
            var remoteLookup = client.readProps(remoteDBPath)
            if (remoteLookup is WebDAVPropsLookupResult.NotFound) {
                for (legacyPath in legacyRemoteDBPaths) {
                    val legacyLookup = try {
                        client.readProps(legacyPath)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (auth: WebDAVError.Unauthorized) {
                        throw auth
                    } catch (_: Throwable) {
                        null
                    }
                    if (legacyLookup is WebDAVPropsLookupResult.Found) {
                        remoteLookup = legacyLookup
                        effectiveRemoteDBPath = legacyPath
                        break
                    }
                }
            }

            var didMerge = false
            if (remoteLookup is WebDAVPropsLookupResult.Found) {
                storage.ensureDirectoriesExist()
                val stagingFile = File(storage.cacheDirectory, "merge_staging_${UUID.randomUUID()}.db")
                try {
                    client.downloadFile(effectiveRemoteDBPath, stagingFile)
                    updateState(
                        status = SyncStatus.SYNCING_DATABASE,
                        isSyncing = true,
                        message = "正在校验并合并云端数据…",
                        progress = 0.25
                    )
                    LaPlaceDatabaseHelper.integrityCheck(stagingFile)
                    runCatching { dbHelper.backupDatabase(storage.backupsDirectory) }

                    if (isLegacyAnxSchema(stagingFile)) {
                        AnxReaderMigrationImporter(dbHelper, storage).importLegacyDatabase(stagingFile)
                    } else {
                        mergeRemoteDatabaseIntoLocal(stagingFile)
                    }
                    didMerge = true
                } catch (syncErr: SyncError) {
                    throw syncErr
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    throw SyncError.DatabaseDownloadFailed(t.message ?: t.javaClass.simpleName, t)
                } finally {
                    runCatching { stagingFile.delete() }
                }
            }

            val postMergeSnapshotRevision = baselineStore.read().localDataRevision

            // 将合并后的完整本地数据库原子上传至云端
            ensureRemoteDirectory(client, remoteBase)
            uploadDatabaseAtomically(
                client = client,
                remoteDBPath = remoteDBPath,
                remoteTmpDBPath = remoteTmpDBPath
            )
            val postUploadRes = (runCatching { client.readProps(remoteDBPath) }.getOrNull()
                as? WebDAVPropsLookupResult.Found)?.resource
            baselineStore.update { current ->
                current.copy(
                    lastSyncedRemoteETag = postUploadRes?.etag,
                    lastSyncedRemoteModifiedMillis = postUploadRes?.lastModifiedEpochMillis,
                    lastSyncedLocalRevision = postMergeSnapshotRevision,
                    lastSyncedServerKey = currentServerKey
                )
            }

            // 同步书籍与封面文件
            updateState(
                status = SyncStatus.SYNCING_FILES,
                isSyncing = true,
                message = "正在同步合并后的书库文件…",
                progress = 0.55
            )
            val fileStats = syncFilesAfterVerifiedDatabase(
                client = client,
                remoteFilesDir = remoteFilesDir,
                remoteCoversDir = remoteCoversDir,
                allowPruneRemote = allowPruneOrphans,
                allowPruneLocal = allowPruneOrphans
            )

            val finishedAt = System.currentTimeMillis()
            baselineStore.update { it.copy(lastSyncTimeMillis = finishedAt) }

            val finalLocalCount = bookRepository.countNonDeleted()
            updateState(
                status = SyncStatus.COMPLETED,
                isSyncing = false,
                message = "双向合并同步完成",
                progress = 1.0,
                completedFiles = fileStats.uploaded + fileStats.downloaded,
                totalFiles = fileStats.uploaded + fileStats.downloaded,
                uploadedFiles = fileStats.uploaded,
                downloadedFiles = fileStats.downloaded,
                lastSyncTime = finishedAt,
                localBookCount = finalLocalCount,
                remoteBookCount = fileStats.remoteBookCount,
                errorMessage = null
            )

            return SyncOutcome(
                directionExecuted = SyncDirection.BOTH,
                uploadedFiles = fileStats.uploaded,
                downloadedFiles = fileStats.downloaded,
                prunedRemoteFiles = fileStats.prunedRemote,
                prunedLocalFiles = fileStats.prunedLocal,
                skippedDueToFreshness = false,
                mergedFromRemote = didMerge,
                completedAtMillis = finishedAt
            )
        } catch (ce: CancellationException) {
            updateState(
                status = SyncStatus.IDLE,
                isSyncing = false,
                message = "同步已取消",
                progress = 0.0,
                errorMessage = null
            )
            throw ce
        } catch (t: Throwable) {
            updateState(
                status = SyncStatus.FAILED,
                isSyncing = false,
                message = "合并同步失败",
                progress = 0.0,
                errorMessage = t.message ?: "未知合并错误"
            )
            throw t
        } finally {
            syncMutex.unlock()
        }
    }

    // MARK: - Atomic Database Upload & Safe Verified Download

    private suspend fun uploadDatabaseAtomically(
        client: WebDAVTransport,
        remoteDBPath: String,
        remoteTmpDBPath: String
    ) {
        val nonDeletedCount = bookRepository.countNonDeleted()
        if (NotesJSONPayload.shouldRejectEmptyLibraryUpload(nonDeletedCount, SyncDirection.UPLOAD)) {
            throw SyncError.EmptyLocalLibraryUploadRejected
        }

        storage.ensureDirectoriesExist()
        updateState(
            status = SyncStatus.SYNCING_DATABASE,
            isSyncing = true,
            message = "正在生成一致性数据库快照…",
            progress = 0.25
        )
        val tempSnapshot = File(storage.cacheDirectory, "upload_snapshot_${UUID.randomUUID()}.db")
        try {
            dbHelper.prepareConsistentSnapshot(tempSnapshot)
            LaPlaceDatabaseHelper.integrityCheck(tempSnapshot)

            updateState(
                status = SyncStatus.SYNCING_DATABASE,
                isSyncing = true,
                message = "正在原子上传数据库…",
                progress = 0.35
            )

            // 原子上传：先 PUT 到 database.tmp.db，再 MOVE 覆盖 database.db（绝不先删远端库）。
            // 若服务器不支持 MOVE，回退为直接 PUT 覆盖。
            try {
                client.uploadFile(tempSnapshot, remoteTmpDBPath, SQLITE_MIME_TYPE)
                client.move(from = remoteTmpDBPath, to = remoteDBPath, overwrite = true)
            } catch (ce: CancellationException) {
                throw ce
            } catch (auth: WebDAVError.Unauthorized) {
                throw auth
            } catch (t: Throwable) {
                AppLogger.warning(
                    "WebDAV 原子 MOVE 失败（${t.message ?: t.javaClass.simpleName}），已回退为直接 PUT 覆盖上传。",
                    category = "同步"
                )
                client.uploadFile(tempSnapshot, remoteDBPath, SQLITE_MIME_TYPE)
                runCatching { client.delete(remoteTmpDBPath) }
            }
        } finally {
            runCatching { tempSnapshot.delete() }
        }
    }

    private suspend fun downloadAndVerifyDatabase(
        client: WebDAVTransport,
        remoteDBPath: String
    ) {
        storage.ensureDirectoriesExist()
        updateState(
            status = SyncStatus.SYNCING_DATABASE,
            isSyncing = true,
            message = "正在下载云端数据库…",
            progress = 0.25
        )
        val stagingFile = File(storage.cacheDirectory, "download_staging_${UUID.randomUUID()}.db")
        try {
            client.downloadFile(remoteDBPath, stagingFile)
            updateState(
                status = SyncStatus.SYNCING_DATABASE,
                isSyncing = true,
                message = "正在校验下载的数据库完整性…",
                progress = 0.35
            )
            LaPlaceDatabaseHelper.integrityCheck(stagingFile)

            val remoteBookCount = LaPlaceDatabaseHelper.inspectNonDeletedBookCount(stagingFile)
            if (remoteBookCount <= 0) {
                throw SyncError.RemoteDatabaseEmpty
            }

            if (isLegacyAnxSchema(stagingFile)) {
                runCatching { dbHelper.backupDatabase(storage.backupsDirectory) }
                AnxReaderMigrationImporter(dbHelper, storage).importLegacyDatabase(stagingFile)
            } else {
                dbHelper.atomicReplaceDatabase(
                    verifiedFile = stagingFile,
                    backupDirectory = storage.backupsDirectory
                )
            }
        } catch (syncErr: SyncError) {
            throw syncErr
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            // 关键：立刻抛出异常中止同步，绝不继续执行孤立文件清理！
            throw SyncError.DatabaseDownloadFailed(t.message ?: t.javaClass.simpleName, t)
        } finally {
            runCatching { stagingFile.delete() }
        }
    }

    // MARK: - Transactional Smart Merge (MERGE_BOTH)

    private data class RemoteGroupRow(
        val id: Long,
        val name: String,
        val parentId: Long?,
        val isDeleted: Boolean,
        val createTime: Long,
        val updateTime: Long
    )

    private data class RemoteBookRow(
        val id: Long,
        val title: String,
        val author: String,
        val description: String,
        val filePath: String,
        val coverPath: String,
        val format: String,
        val lastReadPosition: String,
        val readingPercentage: Double,
        val rating: Double,
        val groupId: Long,
        val fileMd5: String?,
        val fileSize: Long,
        val isDeleted: Boolean,
        val createTime: Long,
        val updateTime: Long,
        val lastReadTime: Long?
    )

    private data class RemoteNoteRow(
        val bookId: Long,
        val content: String,
        val location: String,
        val chapter: String,
        val type: String,
        val colorHex: String,
        val readerNote: String?,
        val createTime: Long,
        val updateTime: Long
    )

    private data class RemoteReadingTimeRow(
        val bookId: Long,
        val dateString: String,
        val seconds: Int
    )

    private data class RemoteTagRow(
        val id: Long,
        val name: String,
        val colorRgb: Int
    )

    private data class RemoteThemeRow(
        val name: String,
        val backgroundColorHex: String,
        val textColorHex: String,
        val accentColorHex: String,
        val backgroundImagePath: String,
        val isDark: Boolean
    )

    private data class RemoteAIConversationRow(
        val id: String,
        val title: String,
        val bookId: Long?,
        val providerId: String,
        val model: String,
        val createTime: Long,
        val updateTime: Long
    )

    private data class RemoteAIMessageRow(
        val id: String,
        val conversationId: String,
        val role: String,
        val content: String,
        val reasoningContent: String?,
        val toolStepsJson: String,
        val timestamp: Long,
        val sequenceOrder: Int
    )

    private suspend fun mergeRemoteDatabaseIntoLocal(stagingFile: File) {
        val remoteSnapshot = withContext(Dispatchers.IO) {
            readRemoteSnapshot(stagingFile)
        }

        // Sync-internal merge refreshes UI observers (notify = true) WITHOUT bumping user localDataRevision
        // or re-triggering auto-sync (recordUserMutation = false).
        dbHelper.withTransaction(notify = true, recordUserMutation = false) { localDb ->
            // 1. 合并分组
            val groupIdMap = mutableMapOf(0L to 0L)
            val localGroupsByName = mutableMapOf<String, Long>()
            localDb.rawQuery("SELECT id, name FROM tb_groups WHERE is_deleted = 0;", null).use { c ->
                while (c.moveToNext()) {
                    val id = c.safeLong("id")
                    val name = c.safeString("name").trim().lowercase(Locale.ROOT)
                    if (id != 0L && name.isNotEmpty()) {
                        localGroupsByName[name] = id
                    }
                }
            }

            val newlyInsertedGroupRows = mutableListOf<RemoteGroupRow>()
            for (rg in remoteSnapshot.groups) {
                if (rg.id == 0L || rg.isDeleted) continue
                val key = rg.name.trim().lowercase(Locale.ROOT)
                val existingLocalId = localGroupsByName[key]
                if (existingLocalId != null) {
                    groupIdMap[rg.id] = existingLocalId
                } else {
                    val values = ContentValues().apply {
                        put("name", rg.name)
                        put("parent_id", 0L)
                        put("is_deleted", 0)
                        put("create_time", Iso8601DateHelper.format(rg.createTime))
                        put("update_time", Iso8601DateHelper.format(rg.updateTime))
                    }
                    val newId = localDb.insertOrThrow("tb_groups", null, values)
                    groupIdMap[rg.id] = newId
                    localGroupsByName[key] = newId
                    newlyInsertedGroupRows.add(rg)
                }
            }

            // 二次遍历恢复嵌套父分组关系
            for (rg in newlyInsertedGroupRows) {
                val localId = groupIdMap[rg.id] ?: continue
                val mappedParent = rg.parentId?.let { groupIdMap[it] } ?: 0L
                if (mappedParent != localId) {
                    val values = ContentValues().apply { put("parent_id", mappedParent) }
                    localDb.update("tb_groups", values, "id = ?", arrayOf(localId.toString()))
                }
            }

            // 2. 合并书籍
            val localBooks = mutableListOf<RemoteBookRow>()
            localDb.rawQuery("SELECT * FROM tb_books;", null).use { c ->
                while (c.moveToNext()) {
                    localBooks.add(mapBookCursor(c))
                }
            }
            val localByMd5 = mutableMapOf<String, RemoteBookRow>()
            val localByFileName = mutableMapOf<String, RemoteBookRow>()
            val localByTitleAuthor = mutableMapOf<String, RemoteBookRow>()
            for (lb in localBooks) {
                lb.fileMd5?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }?.let {
                    localByMd5[it] = lb
                }
                val fileName = File(lb.filePath).name.trim().lowercase(Locale.ROOT)
                if (fileName.isNotEmpty()) {
                    localByFileName.putIfAbsent(fileName, lb)
                }
                val taKey = "${lb.title.trim().lowercase(Locale.ROOT)}|${lb.author.trim().lowercase(Locale.ROOT)}"
                if (lb.title.isNotBlank()) {
                    localByTitleAuthor.putIfAbsent(taKey, lb)
                }
            }

            val bookIdMap = mutableMapOf<Long, Long>()
            for (rb in remoteSnapshot.books) {
                val md5Key = rb.fileMd5?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
                val fileKey = File(rb.filePath).name.trim().lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
                val taKey = "${rb.title.trim().lowercase(Locale.ROOT)}|${rb.author.trim().lowercase(Locale.ROOT)}"

                val matchedLocal = md5Key?.let { localByMd5[it] }
                    ?: fileKey?.let { localByFileName[it] }
                    ?: if (rb.title.isNotBlank()) localByTitleAuthor[taKey] else null

                val mappedGroupId = groupIdMap[rb.groupId] ?: 0L

                if (matchedLocal != null) {
                    bookIdMap[rb.id] = matchedLocal.id

                    val remoteNewerMeta = rb.updateTime > matchedLocal.updateTime
                    val localLastRead = matchedLocal.lastReadTime ?: 0L
                    val remoteLastRead = rb.lastReadTime ?: 0L
                    val useRemoteProgress = when {
                        remoteLastRead > localLastRead -> true
                        remoteLastRead < localLastRead -> false
                        else -> rb.readingPercentage > matchedLocal.readingPercentage
                    }

                    val mergedValues = ContentValues().apply {
                        if (remoteNewerMeta) {
                            put("title", rb.title)
                            put("author", rb.author)
                            if (rb.description.isNotBlank()) put("description", rb.description)
                            put("rating", rb.rating.coerceIn(0.0, 5.0))
                            put("group_id", mappedGroupId)
                            put("update_time", Iso8601DateHelper.format(rb.updateTime))
                            if (!rb.isDeleted && matchedLocal.isDeleted) {
                                put("is_deleted", 0)
                            }
                        } else if (matchedLocal.description.isBlank() && rb.description.isNotBlank()) {
                            put("description", rb.description)
                        }

                        if (matchedLocal.coverPath.isBlank() && rb.coverPath.isNotBlank()) {
                            put("cover_path", rb.coverPath)
                        }
                        if (matchedLocal.fileMd5.isNullOrBlank() && !rb.fileMd5.isNullOrBlank()) {
                            put("file_md5", rb.fileMd5)
                        }
                        if (matchedLocal.fileSize <= 0L && rb.fileSize > 0L) {
                            put("file_size", rb.fileSize)
                        }

                        if (useRemoteProgress) {
                            if (rb.lastReadPosition.isNotEmpty()) {
                                put("last_read_position", rb.lastReadPosition)
                            }
                            put("reading_percentage", rb.readingPercentage.coerceIn(0.0, 1.0))
                            if (rb.lastReadTime != null) {
                                put("last_read_time", Iso8601DateHelper.format(rb.lastReadTime))
                            }
                        }
                    }

                    if (mergedValues.size() > 0) {
                        localDb.update("tb_books", mergedValues, "id = ?", arrayOf(matchedLocal.id.toString()))
                    }
                } else if (!rb.isDeleted) {
                    val values = ContentValues().apply {
                        put("title", rb.title)
                        put("author", rb.author)
                        put("description", rb.description)
                        put("file_path", rb.filePath)
                        put("cover_path", rb.coverPath)
                        put("format", BookFormat.fromRawValue(rb.format)?.rawValue ?: BookFormat.EPUB.rawValue)
                        put("last_read_position", rb.lastReadPosition)
                        put("reading_percentage", rb.readingPercentage.coerceIn(0.0, 1.0))
                        put("rating", rb.rating.coerceIn(0.0, 5.0))
                        put("group_id", mappedGroupId)
                        if (rb.fileMd5 != null) put("file_md5", rb.fileMd5) else putNull("file_md5")
                        put("file_size", rb.fileSize)
                        put("is_deleted", 0)
                        put("create_time", Iso8601DateHelper.format(rb.createTime))
                        put("update_time", Iso8601DateHelper.format(rb.updateTime))
                        if (rb.lastReadTime != null) {
                            put("last_read_time", Iso8601DateHelper.format(rb.lastReadTime))
                        } else {
                            putNull("last_read_time")
                        }
                    }
                    val insertedId = localDb.insertOrThrow("tb_books", null, values)
                    bookIdMap[rb.id] = insertedId
                    val insertedRow = rb.copy(id = insertedId, groupId = mappedGroupId)
                    md5Key?.let { localByMd5[it] = insertedRow }
                    fileKey?.let { localByFileName[it] = insertedRow }
                    if (rb.title.isNotBlank()) localByTitleAuthor[taKey] = insertedRow
                }
            }

            // 3. 合并笔记与书签（按 book_id + location + type 匹配，较新更新时间覆盖）
            for (rn in remoteSnapshot.notes) {
                val localBookId = bookIdMap[rn.bookId] ?: continue
                val existing = localDb.rawQuery(
                    "SELECT id, update_time FROM tb_notes WHERE book_id = ? AND location = ? AND type = ? LIMIT 1;",
                    arrayOf(localBookId.toString(), rn.location, rn.type)
                ).use { c ->
                    if (c.moveToFirst()) {
                        c.safeLong("id") to (Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("update_time")) ?: 0L)
                    } else {
                        null
                    }
                }

                if (existing != null) {
                    if (rn.updateTime > existing.second) {
                        val values = ContentValues().apply {
                            put("content", rn.content)
                            put("chapter", rn.chapter)
                            put("color_hex", rn.colorHex)
                            if (rn.readerNote != null) put("reader_note", rn.readerNote) else putNull("reader_note")
                            put("update_time", Iso8601DateHelper.format(rn.updateTime))
                        }
                        localDb.update("tb_notes", values, "id = ?", arrayOf(existing.first.toString()))
                    }
                } else {
                    val values = ContentValues().apply {
                        put("book_id", localBookId)
                        put("content", rn.content)
                        put("location", rn.location)
                        put("chapter", rn.chapter)
                        put("type", rn.type)
                        put("color_hex", rn.colorHex)
                        if (rn.readerNote != null) put("reader_note", rn.readerNote) else putNull("reader_note")
                        put("create_time", Iso8601DateHelper.format(rn.createTime))
                        put("update_time", Iso8601DateHelper.format(rn.updateTime))
                    }
                    localDb.insertOrThrow("tb_notes", null, values)
                }
            }

            // 4. 合并阅读时长（按 book_id + date_string 取最大值，保持幂等且防重复累加）
            for (rt in remoteSnapshot.readingTimes) {
                val localBookId = bookIdMap[rt.bookId] ?: continue
                if (rt.seconds <= 0 || rt.dateString.isBlank()) continue
                val existing = localDb.rawQuery(
                    "SELECT id, seconds FROM tb_reading_time WHERE book_id = ? AND date_string = ? LIMIT 1;",
                    arrayOf(localBookId.toString(), rt.dateString)
                ).use { c ->
                    if (c.moveToFirst()) c.safeLong("id") to c.safeInt("seconds") else null
                }

                if (existing != null) {
                    val mergedSeconds = maxOf(existing.second, rt.seconds)
                    if (mergedSeconds != existing.second) {
                        val values = ContentValues().apply { put("seconds", mergedSeconds) }
                        localDb.update("tb_reading_time", values, "id = ?", arrayOf(existing.first.toString()))
                    }
                } else {
                    val values = ContentValues().apply {
                        put("book_id", localBookId)
                        put("date_string", rt.dateString)
                        put("seconds", rt.seconds)
                    }
                    localDb.insertOrThrow("tb_reading_time", null, values)
                }
            }

            // 5. 合并标签与书籍标签关联
            val tagIdMap = mutableMapOf<Long, Long>()
            for (rt in remoteSnapshot.tags) {
                val trimmedName = rt.name.trim()
                if (trimmedName.isEmpty()) continue
                val existingTagId = localDb.rawQuery(
                    "SELECT id FROM tb_tags WHERE name = ? COLLATE NOCASE LIMIT 1;",
                    arrayOf(trimmedName)
                ).use { c ->
                    if (c.moveToFirst()) c.safeLong("id") else null
                }
                if (existingTagId != null) {
                    tagIdMap[rt.id] = existingTagId
                } else {
                    val values = ContentValues().apply {
                        put("name", trimmedName)
                        put("color_rgb", rt.colorRgb and 0x00FFFFFF)
                    }
                    val newTagId = localDb.insertOrThrow("tb_tags", null, values)
                    tagIdMap[rt.id] = newTagId
                }
            }

            for ((remoteBookId, remoteTagId) in remoteSnapshot.bookTagLinks) {
                val localBookId = bookIdMap[remoteBookId] ?: continue
                val localTagId = tagIdMap[remoteTagId] ?: continue
                localDb.execSQL(
                    "INSERT OR IGNORE INTO tb_book_tags (book_id, tag_id) VALUES (?, ?);",
                    arrayOf(localBookId, localTagId)
                )
            }

            // 6. 合并自定义主题
            val existingThemeKeys = mutableSetOf<String>()
            localDb.rawQuery(
                "SELECT name, background_color_hex, text_color_hex FROM tb_themes;",
                null
            ).use { c ->
                while (c.moveToNext()) {
                    val k = "${c.safeString("name")}|${c.safeString("background_color_hex").uppercase(Locale.ROOT)}|${c.safeString("text_color_hex").uppercase(Locale.ROOT)}"
                    existingThemeKeys.add(k)
                }
            }
            for (theme in remoteSnapshot.themes) {
                val k = "${theme.name}|${theme.backgroundColorHex.uppercase(Locale.ROOT)}|${theme.textColorHex.uppercase(Locale.ROOT)}"
                if (existingThemeKeys.add(k)) {
                    val values = ContentValues().apply {
                        put("name", theme.name)
                        put("background_color_hex", theme.backgroundColorHex)
                        put("text_color_hex", theme.textColorHex)
                        put("accent_color_hex", theme.accentColorHex)
                        put("background_image_path", theme.backgroundImagePath)
                        put("is_dark", if (theme.isDark) 1 else 0)
                    }
                    localDb.insertOrThrow("tb_themes", null, values)
                }
            }

            // 7. 合并 AI 对话与消息（按 id 合并，已存在对话保留较新 update_time，消息按 id INSERT OR IGNORE）
            val validConversationIds = mutableSetOf<String>()
            val localConvUpdateTimes = mutableMapOf<String, Long>()
            localDb.rawQuery("SELECT id, update_time FROM tb_ai_conversations;", null).use { c ->
                while (c.moveToNext()) {
                    val cid = c.safeStringOrNull("id")?.takeIf { it.isNotBlank() } ?: continue
                    validConversationIds.add(cid)
                    localConvUpdateTimes[cid] = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("update_time")) ?: 0L
                }
            }
            for (rc in remoteSnapshot.aiConversations) {
                if (rc.id.isBlank()) continue
                val mappedBookId = rc.bookId?.let { bookIdMap[it] }
                val existingUpdateTime = localConvUpdateTimes[rc.id]
                if (existingUpdateTime == null) {
                    val values = ContentValues().apply {
                        put("id", rc.id)
                        put("title", rc.title)
                        if (mappedBookId != null) put("book_id", mappedBookId) else putNull("book_id")
                        put("provider_id", rc.providerId)
                        put("model", rc.model)
                        put("create_time", Iso8601DateHelper.format(rc.createTime))
                        put("update_time", Iso8601DateHelper.format(rc.updateTime))
                    }
                    localDb.insertWithOnConflict(
                        "tb_ai_conversations",
                        null,
                        values,
                        SQLiteDatabase.CONFLICT_IGNORE
                    )
                    validConversationIds.add(rc.id)
                    localConvUpdateTimes[rc.id] = rc.updateTime
                } else if (rc.updateTime > existingUpdateTime) {
                    val values = ContentValues().apply {
                        put("title", rc.title)
                        if (mappedBookId != null) put("book_id", mappedBookId)
                        put("provider_id", rc.providerId)
                        put("model", rc.model)
                        put("update_time", Iso8601DateHelper.format(rc.updateTime))
                    }
                    localDb.update("tb_ai_conversations", values, "id = ?", arrayOf(rc.id))
                    localConvUpdateTimes[rc.id] = rc.updateTime
                }
            }
            for (rm in remoteSnapshot.aiMessages) {
                if (rm.id.isBlank() || rm.conversationId !in validConversationIds) continue
                val values = ContentValues().apply {
                    put("id", rm.id)
                    put("conversation_id", rm.conversationId)
                    put("role", rm.role)
                    put("content", rm.content)
                    if (rm.reasoningContent != null) put("reasoning_content", rm.reasoningContent) else putNull("reasoning_content")
                    put("tool_steps_json", rm.toolStepsJson)
                    put("timestamp", Iso8601DateHelper.format(rm.timestamp))
                    put("sequence_order", rm.sequenceOrder)
                }
                localDb.insertWithOnConflict(
                    "tb_ai_messages",
                    null,
                    values,
                    SQLiteDatabase.CONFLICT_IGNORE
                )
            }
        }
    }

    private data class RemoteDatabaseSnapshot(
        val groups: List<RemoteGroupRow>,
        val books: List<RemoteBookRow>,
        val notes: List<RemoteNoteRow>,
        val readingTimes: List<RemoteReadingTimeRow>,
        val tags: List<RemoteTagRow>,
        val bookTagLinks: List<Pair<Long, Long>>,
        val themes: List<RemoteThemeRow>,
        val aiConversations: List<RemoteAIConversationRow>,
        val aiMessages: List<RemoteAIMessageRow>
    )

    private fun readRemoteSnapshot(stagingFile: File): RemoteDatabaseSnapshot {
        return SQLiteDatabase.openDatabase(
            stagingFile.absolutePath,
            null,
            SQLiteDatabase.OPEN_READONLY
        ).use { db ->
            val tables = mutableSetOf<String>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table';", null).use { c ->
                while (c.moveToNext()) {
                    c.getString(0)?.let { tables.add(it) }
                }
            }
            val now = System.currentTimeMillis()

            val groups = if ("tb_groups" in tables) {
                db.rawQuery("SELECT * FROM tb_groups ORDER BY id ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            add(
                                RemoteGroupRow(
                                    id = c.safeLong("id"),
                                    name = c.safeString("name"),
                                    parentId = c.safeLongOrNull("parent_id"),
                                    isDeleted = c.safeLong("is_deleted") != 0L,
                                    createTime = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("create_time")) ?: now,
                                    updateTime = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("update_time")) ?: now
                                )
                            )
                        }
                    }
                }
            } else emptyList()

            val books = if ("tb_books" in tables) {
                db.rawQuery("SELECT * FROM tb_books ORDER BY id ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) add(mapBookCursor(c))
                    }
                }
            } else emptyList()

            val notes = if ("tb_notes" in tables) {
                db.rawQuery("SELECT * FROM tb_notes ORDER BY id ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            add(
                                RemoteNoteRow(
                                    bookId = c.safeLong("book_id"),
                                    content = c.safeString("content"),
                                    location = c.safeStringOrNull("location") ?: c.safeString("cfi"),
                                    chapter = c.safeString("chapter"),
                                    type = c.safeStringOrNull("type") ?: "highlight",
                                    colorHex = c.safeStringOrNull("color_hex") ?: c.safeStringOrNull("color") ?: "FFD54F",
                                    readerNote = c.safeStringOrNull("reader_note"),
                                    createTime = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("create_time")) ?: now,
                                    updateTime = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("update_time")) ?: now
                                )
                            )
                        }
                    }
                }
            } else emptyList()

            val readingTimes = if ("tb_reading_time" in tables) {
                db.rawQuery("SELECT * FROM tb_reading_time ORDER BY id ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val dateStr = c.safeStringOrNull("date_string") ?: c.safeString("date")
                            val secs = c.safeInt("seconds").let { if (it > 0) it else c.safeInt("reading_time") }
                            if (dateStr.isNotBlank() && secs > 0) {
                                add(
                                    RemoteReadingTimeRow(
                                        bookId = c.safeLong("book_id"),
                                        dateString = dateStr,
                                        seconds = secs
                                    )
                                )
                            }
                        }
                    }
                }
            } else emptyList()

            val tags = if ("tb_tags" in tables) {
                db.rawQuery("SELECT * FROM tb_tags ORDER BY id ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            add(
                                RemoteTagRow(
                                    id = c.safeLong("id"),
                                    name = c.safeString("name"),
                                    colorRgb = c.safeInt("color_rgb").let { if (it == 0) 0x4A90E2 else it }
                                )
                            )
                        }
                    }
                }
            } else emptyList()

            val bookTagLinks = if ("tb_book_tags" in tables) {
                db.rawQuery("SELECT book_id, tag_id FROM tb_book_tags;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            add(c.safeLong("book_id") to c.safeLong("tag_id"))
                        }
                    }
                }
            } else emptyList()

            val themes = if ("tb_themes" in tables) {
                db.rawQuery("SELECT * FROM tb_themes ORDER BY id ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val bg = c.safeStringOrNull("background_color_hex") ?: c.safeString("background_color")
                            val fg = c.safeStringOrNull("text_color_hex") ?: c.safeString("text_color")
                            if (bg.isNotBlank() && fg.isNotBlank()) {
                                add(
                                    RemoteThemeRow(
                                        name = c.safeStringOrNull("name") ?: "导入主题",
                                        backgroundColorHex = bg.removePrefix("#"),
                                        textColorHex = fg.removePrefix("#"),
                                        accentColorHex = (c.safeStringOrNull("accent_color_hex") ?: "5B5BD6").removePrefix("#"),
                                        backgroundImagePath = c.safeString("background_image_path"),
                                        isDark = c.safeLong("is_dark") != 0L
                                    )
                                )
                            }
                        }
                    }
                }
            } else emptyList()

            val aiConversations = if ("tb_ai_conversations" in tables) {
                db.rawQuery("SELECT * FROM tb_ai_conversations ORDER BY create_time ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val id = c.safeStringOrNull("id")?.takeIf { it.isNotBlank() } ?: continue
                            add(
                                RemoteAIConversationRow(
                                    id = id,
                                    title = c.safeStringOrNull("title") ?: "新对话",
                                    bookId = c.safeLongOrNull("book_id"),
                                    providerId = c.safeString("provider_id"),
                                    model = c.safeString("model"),
                                    createTime = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("create_time")) ?: now,
                                    updateTime = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("update_time")) ?: now
                                )
                            )
                        }
                    }
                }
            } else emptyList()

            val aiMessages = if ("tb_ai_messages" in tables) {
                db.rawQuery("SELECT * FROM tb_ai_messages ORDER BY sequence_order ASC, timestamp ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val id = c.safeStringOrNull("id")?.takeIf { it.isNotBlank() } ?: continue
                            val convId = c.safeStringOrNull("conversation_id")?.takeIf { it.isNotBlank() } ?: continue
                            add(
                                RemoteAIMessageRow(
                                    id = id,
                                    conversationId = convId,
                                    role = c.safeStringOrNull("role") ?: "assistant",
                                    content = c.safeString("content"),
                                    reasoningContent = c.safeStringOrNull("reasoning_content"),
                                    toolStepsJson = c.safeStringOrNull("tool_steps_json") ?: "[]",
                                    timestamp = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("timestamp")) ?: now,
                                    sequenceOrder = c.safeInt("sequence_order")
                                )
                            )
                        }
                    }
                }
            } else emptyList()

            RemoteDatabaseSnapshot(
                groups = groups,
                books = books,
                notes = notes,
                readingTimes = readingTimes,
                tags = tags,
                bookTagLinks = bookTagLinks,
                themes = themes,
                aiConversations = aiConversations,
                aiMessages = aiMessages
            )
        }
    }

    private fun isLegacyAnxSchema(dbFile: File): Boolean = runCatching {
        SQLiteDatabase.openDatabase(dbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            val columns = mutableSetOf<String>()
            db.rawQuery("PRAGMA table_info(tb_notes);", null).use { c ->
                val nameIdx = c.getColumnIndex("name")
                while (c.moveToNext()) {
                    if (nameIdx >= 0) {
                        c.getString(nameIdx)?.lowercase(Locale.ROOT)?.let { columns.add(it) }
                    }
                }
            }
            "cfi" in columns && "location" !in columns
        }
    }.getOrDefault(false)

    // MARK: - File Sync & Orphan Pruning (ONLY runs after DB sync succeeds!)

    private data class FileSyncStats(
        val uploaded: Int = 0,
        val downloaded: Int = 0,
        val prunedRemote: Int = 0,
        val prunedLocal: Int = 0,
        val remoteBookCount: Int = 0
    )

    private suspend fun syncFilesAfterVerifiedDatabase(
        client: WebDAVTransport,
        remoteFilesDir: String,
        remoteCoversDir: String,
        allowPruneRemote: Boolean,
        allowPruneLocal: Boolean
    ): FileSyncStats {
        var uploaded = 0
        var downloaded = 0
        var prunedRemote = 0
        var prunedLocal = 0
        var ensuredFilesDir = false
        var ensuredCoversDir = false

        val activeBooks = bookRepository.fetchAll(includeDeleted = false)
        storage.ensureDirectoriesExist()

        val remoteBookItems = client.listDirectory(remoteFilesDir).filter { !it.isDirectory }
        val remoteCoverItems = client.listDirectory(remoteCoversDir).filter { !it.isDirectory }
        val remoteBookNames = remoteBookItems.map { it.name }.toSet()
        val remoteCoverNames = remoteCoverItems.map { it.name }.toSet()

        val expectedBookNames = mutableSetOf<String>()
        val expectedCoverNames = mutableSetOf<String>()

        val totalOps = maxOf(1, activeBooks.size)
        var processed = 0

        for (book in activeBooks) {
            currentCoroutineContext().ensureActive()
            val localBookFile = book.resolvedFile(storage)
            val bookFileName = localBookFile.name
            if (bookFileName.isNotEmpty()) {
                expectedBookNames.add(bookFileName)
                // 本地存在且非空但云端缺失则上传；不自动全量下载远端书籍，保留仅云端省空间机制
                if (localBookFile.exists() && localBookFile.isFile && localBookFile.length() > 0L && bookFileName !in remoteBookNames) {
                    if (!ensuredFilesDir) {
                        ensureRemoteDirectory(client, remoteFilesDir)
                        ensuredFilesDir = true
                    }
                    activeUploadingBookIds.add(book.id)
                    try {
                        client.uploadFile(
                            localFile = localBookFile,
                            remotePath = "$remoteFilesDir/$bookFileName",
                            contentType = "application/octet-stream"
                        )
                        uploaded += 1
                    } finally {
                        activeUploadingBookIds.remove(book.id)
                    }
                }
            }

            // 封面文件轻量双向同步
            val coverFile = book.resolvedCoverFile(storage)
            if (coverFile != null && coverFile.name.isNotEmpty()) {
                val coverName = coverFile.name
                expectedCoverNames.add(coverName)
                val localExists = coverFile.exists() && coverFile.isFile
                val remoteExists = coverName in remoteCoverNames
                if (localExists && !remoteExists) {
                    if (!ensuredCoversDir) {
                        ensureRemoteDirectory(client, remoteCoversDir)
                        ensuredCoversDir = true
                    }
                    client.uploadFile(
                        localFile = coverFile,
                        remotePath = "$remoteCoversDir/$coverName",
                        contentType = guessImageContentType(coverName)
                    )
                    uploaded += 1
                } else if (!localExists && remoteExists) {
                    client.downloadFile(
                        remotePath = "$remoteCoversDir/$coverName",
                        localFile = coverFile
                    )
                    downloaded += 1
                }
            }

            processed += 1
            val progress = 0.50 + 0.40 * (processed.toDouble() / totalOps.toDouble())
            updateState(
                status = SyncStatus.SYNCING_FILES,
                isSyncing = true,
                message = "正在同步文件（$processed/${activeBooks.size}）…",
                progress = progress,
                completedFiles = processed,
                totalFiles = activeBooks.size,
                uploadedFiles = uploaded,
                downloadedFiles = downloaded
            )
        }

        // 安全孤立文件清理：
        // - 仅在权威推送（UPLOAD / MERGE_BOTH）时清理远端孤立文件，绝不在 DOWNLOAD 或无变更同步中删除云端文件！
        // - 仅在下载/合并（DOWNLOAD / MERGE_BOTH）且有效书籍非空时清理本地孤立文件。
        if (allowPruneRemote && activeBooks.isNotEmpty()) {
            for (item in remoteBookItems) {
                if (item.name !in expectedBookNames) {
                    runCatching { client.delete("$remoteFilesDir/${item.name}") }
                    prunedRemote += 1
                }
            }
            for (item in remoteCoverItems) {
                if (item.name !in expectedCoverNames) {
                    runCatching { client.delete("$remoteCoversDir/${item.name}") }
                    prunedRemote += 1
                }
            }
        }
        if (allowPruneLocal && activeBooks.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                storage.filesDirectory.listFiles()?.forEach { file ->
                    if (file.isFile && !file.name.startsWith(".") && file.name !in expectedBookNames) {
                        if (runCatching { file.delete() }.getOrDefault(false)) {
                            prunedLocal += 1
                        }
                    }
                }
                storage.coversDirectory.listFiles()?.forEach { file ->
                    if (file.isFile && !file.name.startsWith(".") && file.name !in expectedCoverNames) {
                        if (runCatching { file.delete() }.getOrDefault(false)) {
                            prunedLocal += 1
                        }
                    }
                }
            }
        }

        return FileSyncStats(
            uploaded = uploaded,
            downloaded = downloaded,
            prunedRemote = prunedRemote,
            prunedLocal = prunedLocal,
            remoteBookCount = (remoteBookNames + expectedBookNames).size
        )
    }

    // MARK: - Cloud-Only Storage Saving & On-Demand Download

    /**
     * 计算每本书的同步状态（仅本地 / 仅云端 / 已同步 / 文件缺失 / 下载中 / 上传中）。
     */
    suspend fun syncStatus(
        books: List<Book>,
        config: WebDAVConfig?,
        passwordOverride: String? = null
    ): Map<Long, BookSyncStatus> {
        var remoteFileNames: Set<String> = emptySet()

        if (config != null && config.enabled && config.url.isNotBlank()) {
            val client = runCatching { makeTransport(config, passwordOverride) }.getOrNull()
            if (client != null) {
                val remoteFilesDir = joinRemotePath(effectiveRemoteBase(config), "data/file")
                val items = runCatching { client.listDirectory(remoteFilesDir) }.getOrDefault(emptyList())
                remoteFileNames = items.filter { !it.isDirectory }.map { it.name }.toSet()
            }
        }

        val result = LinkedHashMap<Long, BookSyncStatus>(books.size)
        for (book in books) {
            if (book.id in activeDownloadingBookIds) {
                result[book.id] = BookSyncStatus.DOWNLOADING
                continue
            }
            if (book.id in activeUploadingBookIds) {
                result[book.id] = BookSyncStatus.UPLOADING
                continue
            }
            val localFile = book.resolvedFile(storage)
            val existsLocally = localFile.exists() && localFile.isFile && localFile.length() > 0L
            val existsRemotely = localFile.name in remoteFileNames

            result[book.id] = when {
                existsLocally && existsRemotely -> BookSyncStatus.BOTH
                existsLocally && !existsRemotely -> BookSyncStatus.LOCAL_ONLY
                !existsLocally && existsRemotely -> BookSyncStatus.REMOTE_ONLY
                else -> BookSyncStatus.NON_EXISTENT
            }
        }
        return result
    }

    /**
     * 释放单本书籍占用的本地存储空间（保留数据库记录与封面）。
     * 若 [verifyCloudCopy] 为 `true` 且已启用 WebDAV，则在删除本地文件前确认云端副本存在，若缺失则先自动上传以防数据丢失。
     */
    suspend fun releaseLocalBook(
        book: Book,
        config: WebDAVConfig? = null,
        verifyCloudCopy: Boolean = true,
        passwordOverride: String? = null
    ) {
        val localFile = book.resolvedFile(storage)
        if (!localFile.exists() || !localFile.isFile) return
        val fileName = localFile.name

        if (verifyCloudCopy && localFile.length() > 0L && config != null && config.enabled) {
            val client = makeTransport(config, passwordOverride)
            val remoteFilesDir = resolveRelativePath(config, "data/file")
            val remotePath = resolveRelativePath(config, "data/file/$fileName")
            val lookup = client.readProps(remotePath)
            if (lookup is WebDAVPropsLookupResult.NotFound) {
                activeUploadingBookIds.add(book.id)
                try {
                    ensureRemoteDirectory(client, remoteFilesDir)
                    client.uploadFile(localFile, remotePath, "application/octet-stream")
                } finally {
                    activeUploadingBookIds.remove(book.id)
                }
            }
        }

        withContext(Dispatchers.IO) {
            localFile.delete()
        }
    }

    /**
     * 按需从 WebDAV 下载仅云端书籍到本地 `storage.filesDirectory`。
     */
    suspend fun downloadBookOnDemand(
        book: Book,
        config: WebDAVConfig,
        passwordOverride: String? = null
    ): File {
        val bookMutex = perBookDownloadLocks.computeIfAbsent(book.id) { Mutex() }
        return bookMutex.withLock {
            val localFile = book.resolvedFile(storage)
            val existingValid = withContext(Dispatchers.IO) {
                if (localFile.exists() && localFile.isFile) {
                    if (localFile.length() > 0L) {
                        true
                    } else {
                        runCatching { localFile.delete() }
                        false
                    }
                } else {
                    false
                }
            }
            if (existingValid) {
                return@withLock localFile
            }

            storage.ensureDirectoriesExist()
            val fileName = localFile.name.trim()
            if (fileName.isEmpty()) {
                throw SyncError.BookFileUnavailableRemotely(book.filePath)
            }
            val client = makeTransport(config, passwordOverride)
            val remotePath = resolveRelativePath(config, "data/file/$fileName")
            val fullRemoteUrl = resolveFullRemoteUrl(config, "data/file/$fileName")

            runCatching {
                android.util.Log.i(
                    LOG_TAG,
                    "On-demand download start: bookId=${book.id}, title=《${book.title}》, remote=$fullRemoteUrl"
                )
            }
            AppLogger.info("开始按需下载云端书籍《${book.title}》：$fileName", category = "同步")

            activeDownloadingBookIds.add(book.id)
            try {
                val lookup = client.readProps(remotePath)
                if (lookup !is WebDAVPropsLookupResult.Found) {
                    runCatching {
                        android.util.Log.w(
                            LOG_TAG,
                            "On-demand download 404: bookId=${book.id}, remote=$fullRemoteUrl"
                        )
                    }
                    throw SyncError.BookFileUnavailableRemotely(fileName)
                }
                client.downloadFile(remotePath, localFile)

                val downloadedSize = withContext(Dispatchers.IO) {
                    if (localFile.exists() && localFile.isFile) localFile.length() else 0L
                }
                if (downloadedSize <= 0L) {
                    withContext(Dispatchers.IO) { runCatching { localFile.delete() } }
                    runCatching {
                        android.util.Log.w(
                            LOG_TAG,
                            "On-demand download produced empty file: bookId=${book.id}, file=$fileName"
                        )
                    }
                    throw SyncError.BookFileUnavailableRemotely(fileName)
                }

                runCatching {
                    android.util.Log.i(
                        LOG_TAG,
                        "On-demand download succeeded: bookId=${book.id}, file=$fileName, bytes=$downloadedSize"
                    )
                }
                AppLogger.info("按需下载书籍成功《${book.title}》：$fileName（$downloadedSize 字节）", category = "同步")
                localFile
            } catch (ce: CancellationException) {
                runCatching {
                    android.util.Log.i(
                        LOG_TAG,
                        "On-demand download cancelled: bookId=${book.id}, file=$fileName"
                    )
                }
                throw ce
            } catch (t: Throwable) {
                runCatching {
                    android.util.Log.w(
                        LOG_TAG,
                        "On-demand download failed: bookId=${book.id}, file=$fileName, error=${t.message ?: t.javaClass.simpleName}"
                    )
                }
                AppLogger.warning(
                    "按需下载书籍失败《${book.title}》：${t.message ?: t.javaClass.simpleName}",
                    category = "同步"
                )
                throw t
            } finally {
                activeDownloadingBookIds.remove(book.id)
            }
        }
    }

    // MARK: - Helpers

    private fun isRemoteChanged(
        hasBaseline: Boolean,
        remoteResource: WebDAVResource,
        baseline: SyncBaseline
    ): Boolean {
        if (!hasBaseline) return true
        val curEtag = remoteResource.etag?.trim()?.takeIf { it.isNotEmpty() }
        val lastEtag = baseline.lastSyncedRemoteETag?.trim()?.takeIf { it.isNotEmpty() }
        val curMod = remoteResource.lastModifiedEpochMillis
        val lastMod = baseline.lastSyncedRemoteModifiedMillis
        return when {
            curEtag != null && lastEtag != null -> {
                if (curEtag != lastEtag) {
                    true
                } else if (curMod != null && lastMod != null) {
                    abs(curMod - lastMod) > REMOTE_MOD_TOLERANCE_MS
                } else {
                    false
                }
            }
            curMod != null && lastMod != null -> {
                abs(curMod - lastMod) > REMOTE_MOD_TOLERANCE_MS
            }
            else -> true
        }
    }

    private fun raiseConflict(
        localModifiedMillis: Long,
        remoteModifiedMillis: Long,
        statusMessage: String
    ): Nothing {
        val err = SyncError.ConflictRequiresDecision(localModifiedMillis, remoteModifiedMillis)
        _pendingConflict.value = SyncConflictInfo(localModifiedMillis, remoteModifiedMillis)
        updateState(
            status = SyncStatus.CONFLICT,
            isSyncing = false,
            message = statusMessage,
            progress = 0.0,
            errorMessage = err.message
        )
        throw err
    }

    private suspend fun ensureRemoteDirectory(client: WebDAVTransport, remotePath: String) {
        val normalized = remotePath.trim().trim('/')
        if (normalized.isEmpty()) return
        val existing = try {
            client.readProps("$normalized/")
        } catch (ce: CancellationException) {
            throw ce
        } catch (auth: WebDAVError.Unauthorized) {
            throw auth
        } catch (_: Throwable) {
            null
        }
        if (existing is WebDAVPropsLookupResult.Found && existing.resource.isDirectory) {
            return
        }
        client.createDirectory(normalized, recursive = true)
    }

    private fun makeTransport(config: WebDAVConfig, passwordOverride: String?): WebDAVTransport {
        val trimmedUrl = config.url.trim()
        if (trimmedUrl.isEmpty()) {
            throw SyncError.NotConfigured
        }
        val password = passwordOverride ?: config.resolvedPassword(secretStore).orEmpty()
        transportFactory?.let { factory ->
            return factory(config, password)
        }
        return WebDAVClient(
            baseUrlString = trimmedUrl,
            username = config.username,
            password = password,
            clientFactory = clientFactory
        )
    }

    private fun updateState(
        status: SyncStatus,
        isSyncing: Boolean,
        message: String,
        progress: Double,
        completedFiles: Int? = null,
        totalFiles: Int? = null,
        uploadedFiles: Int? = null,
        downloadedFiles: Int? = null,
        lastSyncTime: Long? = null,
        localBookCount: Int? = null,
        remoteBookCount: Int? = null,
        errorMessage: String? = null
    ) {
        val current = _state.value
        val next = current.copy(
            status = status,
            isSyncing = isSyncing,
            message = message,
            progress = progress.coerceIn(0.0, 1.0),
            completedFiles = completedFiles ?: current.completedFiles,
            totalFiles = totalFiles ?: current.totalFiles,
            uploadedFiles = uploadedFiles ?: current.uploadedFiles,
            downloadedFiles = downloadedFiles ?: current.downloadedFiles,
            lastSyncTime = lastSyncTime ?: current.lastSyncTime,
            localBookCount = localBookCount ?: current.localBookCount,
            remoteBookCount = remoteBookCount ?: current.remoteBookCount,
            errorMessage = errorMessage
        )
        _state.value = next
        _status.value = status
    }

    private fun mapBookCursor(c: Cursor): RemoteBookRow {
        val now = System.currentTimeMillis()
        return RemoteBookRow(
            id = c.safeLong("id"),
            title = c.safeString("title"),
            author = c.safeString("author"),
            description = c.safeString("description"),
            filePath = c.safeString("file_path"),
            coverPath = c.safeString("cover_path"),
            format = c.safeStringOrNull("format") ?: "epub",
            lastReadPosition = c.safeString("last_read_position"),
            readingPercentage = c.safeDouble("reading_percentage").coerceIn(0.0, 1.0),
            rating = c.safeDouble("rating").coerceIn(0.0, 5.0),
            groupId = c.safeLong("group_id"),
            fileMd5 = c.safeStringOrNull("file_md5"),
            fileSize = c.safeLong("file_size"),
            isDeleted = c.safeLong("is_deleted") != 0L,
            createTime = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("create_time")) ?: now,
            updateTime = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("update_time")) ?: now,
            lastReadTime = Iso8601DateHelper.parseEpochMillis(c.safeStringOrNull("last_read_time"))
        )
    }

    private fun guessImageContentType(fileName: String): String =
        when (fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "png" -> "image/png"
            "webp" -> "image/webp"
            "gif" -> "image/gif"
            else -> "image/jpeg"
        }

    private fun Cursor.safeStringOrNull(column: String): String? {
        val idx = getColumnIndex(column)
        return if (idx < 0 || isNull(idx)) null else getString(idx)
    }

    private fun Cursor.safeString(column: String): String = safeStringOrNull(column).orEmpty()

    private fun Cursor.safeLongOrNull(column: String): Long? {
        val idx = getColumnIndex(column)
        return if (idx < 0 || isNull(idx)) null else getLong(idx)
    }

    private fun Cursor.safeLong(column: String): Long = safeLongOrNull(column) ?: 0L

    private fun Cursor.safeInt(column: String): Int {
        val idx = getColumnIndex(column)
        return if (idx < 0 || isNull(idx)) 0 else getInt(idx)
    }

    private fun Cursor.safeDouble(column: String): Double {
        val idx = getColumnIndex(column)
        return if (idx < 0 || isNull(idx)) 0.0 else getDouble(idx)
    }

    companion object {
        private const val LOG_TAG = "LaPlaceSync"
        private const val REMOTE_MOD_TOLERANCE_MS = 2_000L
        private const val SQLITE_MIME_TYPE = "application/x-sqlite3"

        fun isBookFilePresentLocally(book: Book, storage: AppStoragePaths): Boolean {
            val file = book.resolvedFile(storage)
            return file.exists() && file.isFile && file.length() > 0L
        }

        /**
         * 解析最终生效的相对同步目录：
         * - 去除首尾空白与 `/`；若留空则直接返回 `""`（允许 `config.url` 本身作为同步根目录，绝不强行回填 `"anx"`）。
         * - 智能去重：若 `config.url` 解码后的路径已精确等于该目录或以 `"/$trimmedBase"` 结尾，
         *   返回 `""`，避免拼出 `.../LaPlace-Reader/LaPlace-Reader/database.db` 重复路径。
         */
        fun effectiveRemoteBase(config: WebDAVConfig): String {
            val trimmedBase = config.remoteBasePath
                .trim()
                .split('/')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .joinToString("/")
            if (trimmedBase.isEmpty()) return ""

            val rawUrl = config.url.trim()
            if (rawUrl.isEmpty()) return trimmedBase

            val decodedUrlPath = rawUrl.toHttpUrlOrNull()
                ?.pathSegments
                ?.filter { it.isNotEmpty() }
                ?.joinToString("/")
                ?: runCatching {
                    URI(rawUrl).path
                        ?.trim('/')
                        ?.split('/')
                        ?.filter { it.isNotEmpty() }
                        ?.joinToString("/")
                        .orEmpty()
                }.getOrDefault("")

            if (decodedUrlPath == trimmedBase || decodedUrlPath.endsWith("/$trimmedBase")) {
                return ""
            }
            return trimmedBase
        }

        internal fun joinRemotePath(base: String, relative: String): String {
            val cleanBase = base.trim().trim('/')
            val cleanRelative = relative.trim().trim('/')
            return when {
                cleanBase.isEmpty() -> cleanRelative
                cleanRelative.isEmpty() -> cleanBase
                else -> "$cleanBase/$cleanRelative"
            }
        }

        fun resolveRelativePath(config: WebDAVConfig, relativePath: String): String =
            joinRemotePath(effectiveRemoteBase(config), relativePath)

        /**
         * 将同步根目录下的相对路径（如 `"database.db"`）解析为完整 WebDAV URL（已自动应用空目录与重复目录去重）。
         */
        fun resolveFullRemoteUrl(config: WebDAVConfig, relativePath: String): String {
            val trimmedUrl = config.url.trim()
            if (trimmedUrl.isEmpty()) return ""
            val transportPath = resolveRelativePath(config, relativePath)
            val parsed = trimmedUrl.toHttpUrlOrNull()
            if (parsed != null) {
                val sanitizedBase = if (parsed.username.isEmpty() && parsed.password.isEmpty()) {
                    parsed
                } else {
                    parsed.newBuilder().username("").password("").build()
                }
                return WebDAVClient.buildUrl(sanitizedBase, transportPath).toString()
            }
            val baseTrimmed = trimmedUrl.trimEnd('/')
            return if (transportPath.isEmpty()) baseTrimmed else "$baseTrimmed/$transportPath"
        }

        /**
         * 格式化用于设置副标题展示的紧凑端点路径（含 host、URL 路径与去重后的有效目录）。
         */
        fun formatDisplayEndpoint(config: WebDAVConfig): String {
            val rawUrl = config.url.trim()
            if (rawUrl.isEmpty()) return ""
            val effectiveBase = effectiveRemoteBase(config)
            val baseSegments = effectiveBase.split('/').filter { it.isNotEmpty() }
            val parsed = rawUrl.toHttpUrlOrNull()
            if (parsed != null) {
                val defaultPort = okhttp3.HttpUrl.defaultPort(parsed.scheme)
                val hostPart = if (parsed.port != defaultPort) "${parsed.host}:${parsed.port}" else parsed.host
                val allSegments = parsed.pathSegments.filter { it.isNotEmpty() } + baseSegments
                return if (allSegments.isEmpty()) hostPart else "$hostPart/${allSegments.joinToString("/")}"
            }
            val withoutScheme = rawUrl.substringAfter("://", rawUrl).trimEnd('/')
            return if (effectiveBase.isEmpty()) withoutScheme else "$withoutScheme/$effectiveBase"
        }

        fun buildServerKey(config: WebDAVConfig): String {
            val trimmedUrl = config.url.trim().trimEnd('/')
            val trimmedUsername = config.username.trim()
            val effectiveBase = effectiveRemoteBase(config)
            return "$trimmedUrl|$trimmedUsername|$effectiveBase"
        }
    }
}
