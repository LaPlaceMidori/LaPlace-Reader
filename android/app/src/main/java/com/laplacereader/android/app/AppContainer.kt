package com.laplacereader.android.app

import android.content.Context
import com.laplacereader.android.ui.settings.SettingsDependencies
import com.laplacereader.android.ui.settings.SettingsRuntimeSync
import com.laplacereader.core.config.AppLogger
import com.laplacereader.core.config.AppPreferences
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.AIConversationRepository
import com.laplacereader.core.database.BookGroupRepository
import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.database.BookRepository
import com.laplacereader.core.database.BookTagRepository
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.database.ReadThemeRepository
import com.laplacereader.core.database.ReadingTimeRepository
import com.laplacereader.core.database.SyncStateRepository
import com.laplacereader.core.security.KeystoreSecretStore
import com.laplacereader.core.security.SecretStore
import com.laplacereader.services.ai.AIAgentRunner
import com.laplacereader.services.ai.AIKeyRotator
import com.laplacereader.services.ai.AIModelDiscoveryService
import com.laplacereader.services.ai.AIProtocolClient
import com.laplacereader.services.ai.AIRateLimiter
import com.laplacereader.services.ai.tools.AIReadingContextStore
import com.laplacereader.services.ai.tools.AIToolRegistry
import com.laplacereader.services.importexport.BookImportService
import com.laplacereader.services.importexport.LibraryBackupService
import com.laplacereader.services.network.NetworkClientFactory
import com.laplacereader.services.notes.NotesExportImportService
import com.laplacereader.services.search.SearchEngineService
import com.laplacereader.services.sync.AppPreferencesSyncBaselineStore
import com.laplacereader.services.sync.SyncConflictInfo
import com.laplacereader.services.sync.SyncCoordinator
import com.laplacereader.services.translation.TranslationService
import com.laplacereader.services.tts.TTSCoordinator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Pure manual dependency-injection container holding every `:core` and `:services` component
 * for LaPlace Reader Android (zero reflection / codegen framework overhead).
 */
class AppContainer(context: Context) {

    val appContext: Context = context.applicationContext ?: context

    // MARK: - Core Storage, Logging, Preferences & Security

    val storage: AppStoragePaths = AppStoragePaths.fromContext(appContext).also {
        it.ensureDirectoriesExist()
    }

    val logger: AppLogger = AppLogger.initialize(storage).also {
        it.info("LaPlace 阅读容器初始化完成", category = "启动")
    }

    val preferences: AppPreferences = AppPreferences(appContext)

    val secretStore: SecretStore = KeystoreSecretStore(appContext)

    // MARK: - SQLite Database & Repositories

    val databaseHelper: LaPlaceDatabaseHelper = LaPlaceDatabaseHelper(
        context = appContext,
        databasePath = storage.databaseFile.absolutePath
    )

    val bookRepository: BookRepository = BookRepository(databaseHelper)
    val bookGroupRepository: BookGroupRepository = BookGroupRepository(databaseHelper)
    val bookNoteRepository: BookNoteRepository = BookNoteRepository(databaseHelper)
    val readingTimeRepository: ReadingTimeRepository = ReadingTimeRepository(databaseHelper)
    val bookTagRepository: BookTagRepository = BookTagRepository(databaseHelper)
    val readThemeRepository: ReadThemeRepository = ReadThemeRepository(databaseHelper)
    val aiConversationRepository: AIConversationRepository = AIConversationRepository(databaseHelper)
    val syncStateRepository: SyncStateRepository = SyncStateRepository(databaseHelper)

    // MARK: - Networking

    val networkClientFactory: NetworkClientFactory = NetworkClientFactory()

    // MARK: - AI Stack

    val aiKeyRotator: AIKeyRotator = AIKeyRotator(secretStore = secretStore)

    val aiRateLimiter: AIRateLimiter = AIRateLimiter(
        maxRequestsPerMinute = preferences.ai.value.rpmLimit
    )

    val aiProtocolClient: AIProtocolClient = AIProtocolClient(
        clientFactory = networkClientFactory,
        rateLimiter = aiRateLimiter,
        keyRotator = aiKeyRotator
    )

    val aiModelDiscoveryService: AIModelDiscoveryService = AIModelDiscoveryService(
        clientFactory = networkClientFactory,
        keyRotator = aiKeyRotator
    )

    val aiReadingContextStore: AIReadingContextStore = AIReadingContextStore()

    val aiAgentRunner: AIAgentRunner = AIAgentRunner(
        client = aiProtocolClient,
        toolRegistry = AIToolRegistry.shared,
        dbHelper = databaseHelper,
        storage = storage,
        readingContextStore = aiReadingContextStore,
        chapterSplitRule = preferences.reading.value.activeChapterSplitRule
    )

    // MARK: - Sync, TTS, Translation, Search, Notes & Import/Backup

    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val syncBaselineStore: AppPreferencesSyncBaselineStore = AppPreferencesSyncBaselineStore(
        preferences = preferences
    ).also { store ->
        store.attachTo(databaseHelper)
    }

    val pendingAutomaticSyncConflict: MutableStateFlow<SyncConflictInfo?> = MutableStateFlow(null)

    val syncCoordinator: SyncCoordinator = SyncCoordinator(
        dbHelper = databaseHelper,
        storage = storage,
        secretStore = secretStore,
        clientFactory = networkClientFactory,
        initialLastSyncTimeMillis = preferences.sync.value.lastSyncTime,
        baselineStore = syncBaselineStore
    )

    val ttsCoordinator: TTSCoordinator = TTSCoordinator(
        context = appContext,
        clientFactory = networkClientFactory,
        secretStore = secretStore,
        cacheDir = storage.cacheDirectory
    )

    val translationService: TranslationService = TranslationService(
        clientFactory = networkClientFactory,
        aiClient = aiProtocolClient,
        secretStore = secretStore
    )

    val searchEngineService: SearchEngineService = SearchEngineService()

    val notesExportImportService: NotesExportImportService = NotesExportImportService()

    val bookImportService: BookImportService = BookImportService(
        dbHelper = databaseHelper,
        storage = storage
    )

    val libraryBackupService: LibraryBackupService = LibraryBackupService(
        dbHelper = databaseHelper,
        storage = storage,
        secretStore = secretStore
    )

    // MARK: - Settings Dependencies

    val settingsDependencies: SettingsDependencies = SettingsDependencies(
        preferences = preferences,
        storage = storage,
        secretStore = secretStore,
        databaseHelper = databaseHelper,
        logger = logger,
        aiModelDiscoveryService = aiModelDiscoveryService,
        aiProtocolClient = aiProtocolClient,
        syncCoordinator = syncCoordinator,
        ttsCoordinator = ttsCoordinator,
        translationService = translationService,
        searchEngineService = searchEngineService,
        bookImportService = bookImportService,
        libraryBackupService = libraryBackupService,
        networkClientFactory = networkClientFactory,
        onLibraryMutated = { databaseHelper.notifyChanged() }
    )

    init {
        runCatching {
            SettingsRuntimeSync.applyNetworkConfig(settingsDependencies)
        }.onFailure { err ->
            logger.warning("应用启动恢复网络代理配置失败：${err.message}", category = "网络")
        }
        runCatching {
            SettingsRuntimeSync.applyTTSPreferences(settingsDependencies)
        }.onFailure { err ->
            logger.warning("应用启动恢复听书配置失败：${err.message}", category = "听书")
        }
    }

    fun release() {
        runCatching { applicationScope.cancel() }
        runCatching { ttsCoordinator.release() }
        runCatching { databaseHelper.close() }
    }
}
