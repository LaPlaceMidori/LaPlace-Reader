package com.laplacereader.android.app

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.InsertChart
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.AutoStories
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.InsertChart
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.laplacereader.android.designsystem.BookCoverImageCache
import com.laplacereader.android.designsystem.LaPlaceChip
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LaPlaceSpacing
import com.laplacereader.android.designsystem.LaPlaceToastHost
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.ui.ai.AIAssistantScreen
import com.laplacereader.android.ui.bookshelf.BookshelfScreen
import com.laplacereader.android.ui.notes.NotesScreen
import com.laplacereader.android.ui.reader.ExcerptShareStudioSheet
import com.laplacereader.android.ui.reader.ReaderScreen
import com.laplacereader.android.ui.reader.ShareExcerptPayload
import com.laplacereader.android.ui.reader.VolumeKeyDirection
import com.laplacereader.android.ui.search.GlobalSearchScreen
import com.laplacereader.android.ui.settings.SettingsPane
import com.laplacereader.android.ui.settings.SettingsScreen
import com.laplacereader.android.ui.settings.SettingsUiPrefs
import com.laplacereader.android.ui.settings.SyncConflictDialog
import com.laplacereader.android.ui.statistics.StatisticsScreen
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.SyncConflictChoice
import com.laplacereader.core.model.SyncDirection
import com.laplacereader.core.model.SyncStatus
import com.laplacereader.core.model.SyncTrigger
import com.laplacereader.services.ai.tools.AIActiveReadingSnapshot
import com.laplacereader.services.importexport.BookImportError
import com.laplacereader.services.sync.SyncConflictInfo
import com.laplacereader.services.sync.SyncCoordinator
import com.laplacereader.services.sync.SyncError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch

/**
 * Top-level destinations in LaPlace Reader Android.
 */
enum class AppTab(
    val shortLabel: String,
    val fullLabel: String,
    val icon: ImageVector,
    val unselectedIcon: ImageVector
) {
    BOOKSHELF("书架", "书架", Icons.Rounded.AutoStories, Icons.Outlined.AutoStories),
    NOTES("笔记", "笔记", Icons.Rounded.EditNote, Icons.Outlined.EditNote),
    STATISTICS("统计", "统计", Icons.Rounded.InsertChart, Icons.Outlined.InsertChart),
    AI("AI", "AI 助手", Icons.Rounded.AutoAwesome, Icons.Outlined.AutoAwesome),
    SEARCH("搜索", "全局搜索", Icons.Rounded.Search, Icons.Outlined.Search),
    SETTINGS("设置", "设置", Icons.Rounded.Settings, Icons.Outlined.Settings)
}

private data class ActiveReaderTarget(
    val bookId: Long,
    val initialLocation: BookLocation? = null
)

private data class ReaderAIOverlayRequest(
    val snapshot: AIActiveReadingSnapshot?,
    val prefillPrompt: String?
)

private const val AUTO_SYNC_DEBOUNCE_MS = 3_000L

internal object SyncNetworkGuard {
    fun isOnWifi(context: Context): Boolean {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            ?: return false
        val activeNetwork = cm.activeNetwork ?: return false
        val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }

    fun isAutomaticSyncAllowed(context: Context, trigger: SyncTrigger): Boolean {
        if (trigger == SyncTrigger.MANUAL) return true
        if (!SettingsUiPrefs.isSyncWifiOnly(context)) return true
        return isOnWifi(context)
    }
}

/**
 * Root adaptive application shell combining:
 * - Phone bottom [NavigationBar] (`< 720dp`, max 5 clean tabs with filled/outlined icons & tonal container)
 * - Tablet / Landscape leading [NavigationRail] (`>= 720dp`, all visible destinations)
 * - Full-screen inline [ReaderScreen] with volume-key turning & native [ModalBottomSheet] AI companion
 * - External `ACTION_VIEW` / `ACTION_SEND` book import handling
 * - Global [ExcerptShareStudioSheet] and root M3 [LaPlaceToastHost]
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppNavigation(
    container: AppContainer,
    volumeKeyEvents: Flow<VolumeKeyDirection>,
    incomingBookUris: SharedFlow<Uri>,
    onReaderActiveChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val appearance by container.preferences.appearance.collectAsState()
    val readingSettings by container.preferences.reading.collectAsState()
    val translationSettings by container.preferences.translation.collectAsState()
    val syncSettings by container.preferences.sync.collectAsState()
    val pendingAutoConflict by container.pendingAutomaticSyncConflict.collectAsState()
    val syncStatus by container.syncCoordinator.status.collectAsState()
    val lifecycleOwner = LocalLifecycleOwner.current

    val books by container.bookRepository.observeAll(includeDeleted = false).collectAsState(initial = emptyList())
    val themes by container.readThemeRepository.observeAll().collectAsState(initial = ReadTheme.defaultThemes)

    var selectedTab by remember { mutableStateOf(AppTab.BOOKSHELF) }
    var settingsTargetPane by remember { mutableStateOf(SettingsPane.APPEARANCE) }
    var settingsNavToken by remember { mutableStateOf(0) }
    var activeReaderTarget by remember { mutableStateOf<ActiveReaderTarget?>(null) }
    var readerAIOverlay by remember { mutableStateOf<ReaderAIOverlayRequest?>(null) }
    var latestReadingSnapshot by remember { mutableStateOf<AIActiveReadingSnapshot?>(null) }
    var aiTabPrefillPrompt by remember { mutableStateOf<String?>(null) }
    var shareExcerptPayload by remember { mutableStateOf<ShareExcerptPayload?>(null) }
    var isResolvingAutoConflict by remember { mutableStateOf(false) }

    val readerOpen = activeReaderTarget != null
    LaunchedEffect(readerOpen) {
        onReaderActiveChanged(readerOpen)
    }
    DisposableEffect(Unit) {
        onDispose { onReaderActiveChanged(false) }
    }

    LaunchedEffect(syncStatus) {
        if (syncStatus == SyncStatus.COMPLETED || syncStatus == SyncStatus.IDLE) {
            container.pendingAutomaticSyncConflict.value = null
        }
    }

    suspend fun runAutomaticSync(trigger: SyncTrigger) {
        val cfg = container.preferences.sync.value
        if (!cfg.webDAV.enabled || cfg.webDAV.url.isBlank()) return
        if (!SyncNetworkGuard.isAutomaticSyncAllowed(context, trigger)) {
            container.logger.debug("当前非 Wi-Fi 网络，已跳过${trigger.displayName}自动同步", category = "同步")
            return
        }
        try {
            val outcome = container.syncCoordinator.sync(
                config = cfg.webDAV,
                direction = SyncDirection.BOTH,
                trigger = trigger
            )
            container.pendingAutomaticSyncConflict.value = null
            if (outcome.directionExecuted == SyncDirection.DOWNLOAD ||
                outcome.downloadedFiles > 0 ||
                outcome.mergedFromRemote
            ) {
                BookCoverImageCache.clear()
                container.databaseHelper.notifyChanged()
            }
            if (trigger != SyncTrigger.BACKGROUND &&
                cfg.showSyncCompletedToast &&
                !outcome.skippedDueToFreshness
            ) {
                toast.success("已同步")
            }
        } catch (conflict: SyncError.ConflictRequiresDecision) {
            container.pendingAutomaticSyncConflict.value = SyncConflictInfo(
                localModifiedMillis = conflict.localModifiedMillis,
                remoteModifiedMillis = conflict.remoteModifiedMillis
            )
            container.logger.warning("${trigger.displayName}同步检测到冲突，已弹出决策提示", category = "同步")
        } catch (_: SyncError.AlreadySyncing) {
            // Ignore overlapping trigger cleanly
        } catch (_: SyncError.EmptyLocalLibraryUploadRejected) {
            container.logger.debug("${trigger.displayName}同步跳过：本地与云端书库均为空", category = "同步")
        } catch (notFound: SyncError.RemoteDatabaseNotFound) {
            container.logger.warning("${trigger.displayName}同步跳过：${notFound.message}", category = "同步")
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            container.logger.warning("${trigger.displayName}自动同步未完成：${err.message}", category = "同步")
        }
    }

    // 1. Launch sync when enabled by user
    LaunchedEffect(container) {
        val cfg = container.preferences.sync.value
        if (cfg.syncOnLaunch && cfg.webDAV.enabled && cfg.webDAV.url.isNotBlank()) {
            runAutomaticSync(SyncTrigger.LAUNCH)
        }
    }

    // 2. Debounced (3s) automatic safe BOTH sync triggered ONLY on real user business DB writes
    LaunchedEffect(container) {
        container.databaseHelper.userMutationVersion
            .drop(1)
            .collectLatest {
                delay(AUTO_SYNC_DEBOUNCE_MS)
                val cfg = container.preferences.sync.value
                if (!cfg.autoSync || !cfg.webDAV.enabled || cfg.webDAV.url.isBlank()) {
                    return@collectLatest
                }
                val currentServerKey = SyncCoordinator.buildServerKey(cfg.webDAV)
                val hasUnsyncedLocal = cfg.lastSyncedServerKey != currentServerKey ||
                    cfg.localDataRevision > cfg.lastSyncedLocalRevision
                if (!hasUnsyncedLocal) return@collectLatest
                runAutomaticSync(SyncTrigger.AUTO)
            }
    }

    // 3. Background sync on ON_STOP when enabled and local has unsynced changes
    DisposableEffect(lifecycleOwner, container) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                val cfg = container.preferences.sync.value
                val currentServerKey = SyncCoordinator.buildServerKey(cfg.webDAV)
                val hasUnsyncedLocal = cfg.localDataRevision > cfg.lastSyncedLocalRevision ||
                    (cfg.lastSyncedServerKey != currentServerKey && cfg.localDataRevision > 0L)
                if (cfg.syncOnBackground &&
                    cfg.webDAV.enabled &&
                    cfg.webDAV.url.isNotBlank() &&
                    hasUnsyncedLocal &&
                    SyncNetworkGuard.isAutomaticSyncAllowed(context, SyncTrigger.BACKGROUND)
                ) {
                    container.applicationScope.launch {
                        runAutomaticSync(SyncTrigger.BACKGROUND)
                    }
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Handle external ACTION_VIEW / ACTION_SEND book URIs from Files / Chrome / WeChat / Telegram
    LaunchedEffect(incomingBookUris) {
        incomingBookUris.collectLatest { uri ->
            try {
                val imported = container.bookImportService.importBook(
                    context = context,
                    uri = uri,
                    skipIfDuplicate = true
                )
                toast.success("已导入《${imported.title}》")
                readerAIOverlay = null
                activeReaderTarget = ActiveReaderTarget(bookId = imported.id)
            } catch (dup: BookImportError.DuplicateBook) {
                val existing = container.bookRepository.fetchAll(includeDeleted = false)
                    .firstOrNull { it.title.equals(dup.existingTitle, ignoreCase = true) }
                if (existing != null) {
                    toast.info("《${existing.title}》已在书库中，已为你打开")
                    readerAIOverlay = null
                    activeReaderTarget = ActiveReaderTarget(bookId = existing.id)
                } else {
                    toast.info(dup.message ?: "该书籍已在书库中")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                toast.error(t.message ?: "无法打开外部电子书文件")
            }
        }
    }

    val railTabs = remember(appearance.hiddenNavTabs) {
        buildList {
            add(AppTab.BOOKSHELF)
            if (appearance.showNotesTab) add(AppTab.NOTES)
            if (appearance.showStatisticsTab) add(AppTab.STATISTICS)
            if (appearance.showAITab) add(AppTab.AI)
            add(AppTab.SEARCH)
            add(AppTab.SETTINGS)
        }
    }

    val phoneBottomTabs = remember(appearance.hiddenNavTabs) {
        buildList {
            add(AppTab.BOOKSHELF)
            if (appearance.showNotesTab) add(AppTab.NOTES)
            if (appearance.showStatisticsTab) add(AppTab.STATISTICS)
            if (appearance.showAITab) add(AppTab.AI)
            // Keep NavigationBar <= 5 items so Chinese labels never wrap on narrow phones;
            // Search is always 1 tap away in Bookshelf top bar when 5 other tabs are visible.
            if (size < 4) add(AppTab.SEARCH)
            add(AppTab.SETTINGS)
        }
    }

    // Ensure selectedTab remains valid if user hides a tab in Appearance settings
    LaunchedEffect(railTabs) {
        if (!railTabs.contains(selectedTab)) {
            selectedTab = AppTab.BOOKSHELF
        }
    }

    val readerDelegates = remember(container, scope) {
        ReaderDelegateFactory.create(
            container = container,
            scope = scope,
            onOpenAI = { snapshot, prefillPrompt ->
                latestReadingSnapshot = snapshot
                readerAIOverlay = ReaderAIOverlayRequest(
                    snapshot = snapshot,
                    prefillPrompt = prefillPrompt
                )
            }
        )
    }

    fun openSettingsPane(pane: SettingsPane) {
        readerAIOverlay = null
        activeReaderTarget = null
        settingsTargetPane = pane
        settingsNavToken += 1
        selectedTab = AppTab.SETTINGS
    }

    fun openBookInReader(bookId: Long, location: BookLocation? = null) {
        readerAIOverlay = null
        activeReaderTarget = ActiveReaderTarget(bookId = bookId, initialLocation = location)
    }

    val navContainerColor = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        val currentReader = activeReaderTarget
        if (currentReader != null) {
            val initialBook = remember(currentReader.bookId, books) {
                books.firstOrNull { it.id == currentReader.bookId }
            }
            ReaderScreen(
                bookId = currentReader.bookId,
                initialBook = initialBook,
                initialLocation = currentReader.initialLocation,
                appearanceSettings = appearance,
                readingSettings = readingSettings,
                translationSettings = translationSettings,
                themes = themes.ifEmpty { ReadTheme.defaultThemes },
                storagePaths = container.storage,
                delegates = readerDelegates,
                volumeKeyEvents = volumeKeyEvents,
                syncCoordinator = container.syncCoordinator,
                webDAVConfig = syncSettings.webDAV,
                onBack = {
                    readerAIOverlay = null
                    activeReaderTarget = null
                },
                modifier = Modifier.fillMaxSize()
            )

            // Native ModalBottomSheet AI companion starting at half-expanded (no double top bar)
            val aiRequest = readerAIOverlay
            if (aiRequest != null) {
                val aiSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false)
                val sheetShape = RoundedCornerShape(
                    topStart = LaPlaceRadius.Sheet,
                    topEnd = LaPlaceRadius.Sheet
                )
                val sheetBg = if (tokens.isEInk) {
                    tokens.surfaceCanvas
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow
                }
                val contextLabel = aiRequest.snapshot?.book?.title?.trim()?.ifEmpty { null }
                    ?: initialBook?.title?.trim()?.ifEmpty { null }
                    ?: "当前阅读"

                ModalBottomSheet(
                    onDismissRequest = { readerAIOverlay = null },
                    sheetState = aiSheetState,
                    modifier = if (tokens.isEInk) {
                        Modifier.border(1.25.dp, tokens.hairline, sheetShape)
                    } else {
                        Modifier
                    },
                    shape = sheetShape,
                    containerColor = sheetBg,
                    contentColor = tokens.textPrimary,
                    tonalElevation = 0.dp,
                    scrimColor = MaterialTheme.colorScheme.scrim,
                    dragHandle = {
                        BottomSheetDefaults.DragHandle(
                            color = if (tokens.isEInk) {
                                tokens.textPrimary
                            } else {
                                tokens.textSecondary.copy(alpha = 0.40f)
                            }
                        )
                    }
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .fillMaxHeight(0.88f)
                            .navigationBarsPadding()
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 8.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(LaPlaceSpacing.sm)
                        ) {
                            LaPlaceChip(
                                label = contextLabel,
                                icon = Icons.Rounded.AutoStories,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                                contentColor = tokens.textPrimary,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                            Spacer(modifier = Modifier.weight(1f))
                            IconButton(
                                onClick = {
                                    latestReadingSnapshot = aiRequest.snapshot
                                    aiTabPrefillPrompt = aiRequest.prefillPrompt
                                    readerAIOverlay = null
                                    activeReaderTarget = null
                                    selectedTab = AppTab.AI
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.OpenInFull,
                                    contentDescription = "全屏打开 AI",
                                    tint = tokens.textSecondary,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }

                        AIAssistantScreen(
                            aiRunner = container.aiAgentRunner,
                            conversationRepository = container.aiConversationRepository,
                            dbHelper = container.databaseHelper,
                            preferences = container.preferences,
                            activeReadingContext = aiRequest.snapshot,
                            initialPrompt = aiRequest.prefillPrompt,
                            onConsumeInitialPrompt = {
                                readerAIOverlay = aiRequest.copy(prefillPrompt = null)
                            },
                            onOpenSettingsAI = { openSettingsPane(SettingsPane.AI_CONFIG) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }
        } else {
            // Back press on non-bookshelf top tabs returns cleanly to Bookshelf
            BackHandler(enabled = selectedTab != AppTab.BOOKSHELF) {
                selectedTab = AppTab.BOOKSHELF
            }

            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useNavigationRail = maxWidth >= 720.dp

                val renderActiveTab: @Composable (Modifier) -> Unit = { contentModifier ->
                    when (selectedTab) {
                        AppTab.BOOKSHELF -> {
                            BookshelfScreen(
                                container = container,
                                onOpenBook = { bookId -> openBookInReader(bookId) },
                                onOpenGlobalSearch = { selectedTab = AppTab.SEARCH },
                                onOpenSyncSettings = { openSettingsPane(SettingsPane.SYNC_BACKUP) },
                                modifier = contentModifier
                            )
                        }

                        AppTab.NOTES -> {
                            NotesScreen(
                                books = books,
                                bookNoteRepository = container.bookNoteRepository,
                                storage = container.storage,
                                notesExportService = container.notesExportImportService,
                                onOpenBookAtLocation = { bookId, location ->
                                    openBookInReader(bookId, location)
                                },
                                onShareExcerpt = { book, note ->
                                    shareExcerptPayload = ShareExcerptPayload(
                                        excerpt = note.content,
                                        bookTitle = book.title,
                                        author = book.author,
                                        chapter = note.chapter,
                                        readerNote = note.readerNote
                                    )
                                },
                                modifier = contentModifier
                            )
                        }

                        AppTab.STATISTICS -> {
                            StatisticsScreen(
                                readingTimeRepository = container.readingTimeRepository,
                                bookRepository = container.bookRepository,
                                noteRepository = container.bookNoteRepository,
                                storage = container.storage,
                                preferences = container.preferences,
                                onOpenBook = { bookId -> openBookInReader(bookId) },
                                modifier = contentModifier
                            )
                        }

                        AppTab.AI -> {
                            AIAssistantScreen(
                                aiRunner = container.aiAgentRunner,
                                conversationRepository = container.aiConversationRepository,
                                dbHelper = container.databaseHelper,
                                preferences = container.preferences,
                                activeReadingContext = latestReadingSnapshot,
                                initialPrompt = aiTabPrefillPrompt,
                                onConsumeInitialPrompt = { aiTabPrefillPrompt = null },
                                onOpenSettingsAI = { openSettingsPane(SettingsPane.AI_CONFIG) },
                                modifier = contentModifier
                            )
                        }

                        AppTab.SEARCH -> {
                            GlobalSearchScreen(
                                searchService = container.searchEngineService,
                                bookRepository = container.bookRepository,
                                noteRepository = container.bookNoteRepository,
                                tagRepository = container.bookTagRepository,
                                storage = container.storage,
                                preferences = container.preferences,
                                onOpenBook = { bookId, location ->
                                    openBookInReader(bookId, location)
                                },
                                modifier = contentModifier
                            )
                        }

                        AppTab.SETTINGS -> {
                            androidx.compose.runtime.key(settingsNavToken) {
                                SettingsScreen(
                                    deps = container.settingsDependencies,
                                    initialPane = settingsTargetPane,
                                    modifier = contentModifier
                                )
                            }
                        }
                    }
                }

                if (useNavigationRail) {
                    Row(modifier = Modifier.fillMaxSize()) {
                        NavigationRail(
                            containerColor = navContainerColor,
                            contentColor = tokens.textPrimary,
                            modifier = Modifier
                                .fillMaxHeight()
                                .background(navContainerColor)
                                .statusBarsPadding()
                                .navigationBarsPadding()
                        ) {
                            Spacer(modifier = Modifier.height(LaPlaceSpacing.sm))
                            railTabs.forEach { tab ->
                                val selected = selectedTab == tab
                                NavigationRailItem(
                                    selected = selected,
                                    onClick = { selectedTab = tab },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.icon else tab.unselectedIcon,
                                            contentDescription = tab.fullLabel,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = tab.shortLabel,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    colors = NavigationRailItemDefaults.colors(
                                        selectedIconColor = if (tokens.isEInk) tokens.onAccent else tokens.onAccentContainer,
                                        selectedTextColor = tokens.textPrimary,
                                        indicatorColor = if (tokens.isEInk) tokens.accent else tokens.accentContainer,
                                        unselectedIconColor = tokens.textSecondary,
                                        unselectedTextColor = tokens.textSecondary
                                    )
                                )
                            }
                        }

                        if (tokens.isEInk) {
                            Box(
                                modifier = Modifier
                                    .width(1.25.dp)
                                    .fillMaxHeight()
                                    .background(tokens.hairline)
                            )
                        }

                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxHeight()
                                .navigationBarsPadding()
                        ) {
                            renderActiveTab(Modifier.fillMaxSize())
                        }
                    }
                } else {
                    Column(modifier = Modifier.fillMaxSize()) {
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {
                            renderActiveTab(Modifier.fillMaxSize())
                        }

                        if (tokens.isEInk) {
                            LaPlaceDivider()
                        }

                        NavigationBar(
                            containerColor = navContainerColor,
                            contentColor = tokens.textPrimary,
                            tonalElevation = 0.dp,
                            windowInsets = WindowInsets(0, 0, 0, 0),
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(navContainerColor)
                                .navigationBarsPadding()
                        ) {
                            phoneBottomTabs.forEach { tab ->
                                val selected = selectedTab == tab
                                NavigationBarItem(
                                    selected = selected,
                                    onClick = { selectedTab = tab },
                                    icon = {
                                        Icon(
                                            imageVector = if (selected) tab.icon else tab.unselectedIcon,
                                            contentDescription = tab.fullLabel,
                                            modifier = Modifier.size(24.dp)
                                        )
                                    },
                                    label = {
                                        Text(
                                            text = tab.shortLabel,
                                            style = MaterialTheme.typography.labelMedium.copy(
                                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium
                                            ),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    alwaysShowLabel = true,
                                    colors = NavigationBarItemDefaults.colors(
                                        selectedIconColor = if (tokens.isEInk) tokens.onAccent else tokens.onAccentContainer,
                                        selectedTextColor = tokens.textPrimary,
                                        indicatorColor = if (tokens.isEInk) tokens.accent else tokens.accentContainer,
                                        unselectedIconColor = tokens.textSecondary,
                                        unselectedTextColor = tokens.textSecondary
                                    )
                                )
                            }
                        }
                    }
                }
            }
        }

        // Excerpt Share Studio sheet triggered from Notes
        shareExcerptPayload?.let { payload ->
            ExcerptShareStudioSheet(
                payload = payload,
                initialTemplate = readingSettings.excerptShareTemplate,
                initialColorIndex = readingSettings.excerptShareColorIndex,
                onDismiss = { shareExcerptPayload = null }
            )
        }

        // Global sync conflict resolution dialog for launch / auto / background sync triggers
        val activeAutoConflict = pendingAutoConflict
        if (activeAutoConflict != null) {
            SyncConflictDialog(
                localModifiedMillis = activeAutoConflict.localModifiedMillis,
                remoteModifiedMillis = activeAutoConflict.remoteModifiedMillis,
                isResolving = isResolvingAutoConflict,
                onChoice = { choice ->
                    scope.launch {
                        isResolvingAutoConflict = true
                        try {
                            val webdav = container.preferences.sync.value.webDAV
                            val outcome = container.syncCoordinator.resolveConflict(
                                choice = choice,
                                config = webdav
                            )
                            container.pendingAutomaticSyncConflict.value = null
                            if (choice != SyncConflictChoice.CANCEL) {
                                if (outcome.directionExecuted == SyncDirection.DOWNLOAD ||
                                    outcome.downloadedFiles > 0 ||
                                    outcome.mergedFromRemote ||
                                    choice == SyncConflictChoice.USE_REMOTE ||
                                    choice == SyncConflictChoice.MERGE_BOTH
                                ) {
                                    BookCoverImageCache.clear()
                                    container.databaseHelper.notifyChanged()
                                }
                                toast.success(if (choice == SyncConflictChoice.MERGE_BOTH) "已合并同步" else "同步完成")
                            } else {
                                toast.info("已取消同步")
                            }
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (t: Throwable) {
                            toast.error(t.message ?: "处理同步冲突失败")
                        } finally {
                            isResolvingAutoConflict = false
                        }
                    }
                }
            )
        }

        // Global native M3 Snackbar toast host
        LaPlaceToastHost(
            controller = toast,
            alignment = if (readerOpen) Alignment.TopCenter else Alignment.BottomCenter,
            modifier = Modifier
                .align(if (readerOpen) Alignment.TopCenter else Alignment.BottomCenter)
                .then(
                    if (readerOpen) {
                        Modifier
                            .statusBarsPadding()
                            .padding(top = 8.dp)
                    } else {
                        Modifier
                            .navigationBarsPadding()
                            .padding(bottom = 84.dp)
                    }
                )
        )
    }
}
