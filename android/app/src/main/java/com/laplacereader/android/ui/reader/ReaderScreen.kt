package com.laplacereader.android.ui.reader

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.BrightnessHigh
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.DarkMode
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.laplacereader.android.designsystem.BookCoverThumbnail
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceEmptyState
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceRadioDialog
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LaPlaceSpacing
import com.laplacereader.android.designsystem.LaPlaceTheme
import com.laplacereader.android.designsystem.LaPlaceToastHost
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.designsystem.rememberToastController
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.android.ui.common.formatFileSize
import com.laplacereader.android.ui.common.formatProgressPercent
import com.laplacereader.android.ui.common.formatTimeHm
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.config.AppThemeMode
import com.laplacereader.core.config.AppearanceSettings
import com.laplacereader.core.config.ReadingSettings
import com.laplacereader.core.config.TranslationSettings
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.PageTurnStyle
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.ReadingInfoConfig
import com.laplacereader.core.model.ReadingInfoSlot
import com.laplacereader.core.model.TTSPlaybackStatus
import com.laplacereader.core.model.TranslationDisplayMode
import com.laplacereader.core.model.WebDAVConfig
import com.laplacereader.core.model.WritingMode
import com.laplacereader.engine.model.BookSearchHit
import com.laplacereader.engine.model.BookTOCItem
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.parser.BookEngineRouter
import com.laplacereader.engine.render.BookPaginationEngine
import com.laplacereader.engine.render.ChapterDocumentBuilder
import com.laplacereader.engine.render.ChapterPaginationResult
import com.laplacereader.engine.render.ChapterRenderModel
import com.laplacereader.services.sync.SyncCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Top-level 100% native Android Reader screen supporting EPUB, TXT, MOBI, AZW3, FB2, PDF, and CBZ.
 *
 * Implements the silent v2 reading canvas & minimal Material 3 overlays (`03-reader.html`):
 * - Silent reading state: full-bleed book text + faint 11sp edge header & footer ONLY.
 * - Center tap menu: 4-item minimal top bar + slim bottom tonal panel (tickless scrubber + 5 thumb-zone actions).
 * - Anchor-positioned selection & highlight toolbar directly above/below selected text.
 * - Half-height live style sheet with transparent scrim + full-height 84% sliding side TOC drawer.
 * - Compact floating TTS capsule + minimal modal controls sheet.
 */
@Composable
fun ReaderScreen(
    bookId: Long,
    initialBook: Book? = null,
    initialLocation: BookLocation? = null,
    appearanceSettings: AppearanceSettings = AppearanceSettings(),
    readingSettings: ReadingSettings = ReadingSettings(),
    translationSettings: TranslationSettings = TranslationSettings(),
    themes: List<ReadTheme> = ReadTheme.defaultThemes,
    storagePaths: AppStoragePaths,
    delegates: ReaderDelegates = ReaderDelegates(),
    volumeKeyEvents: Flow<VolumeKeyDirection> = emptyFlow(),
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    syncCoordinator: SyncCoordinator? = null,
    webDAVConfig: WebDAVConfig = WebDAVConfig()
) {
    val context = LocalContext.current
    val view = LocalView.current
    val density = LocalDensity.current.density
    val clipboard = LocalClipboardManager.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val localToast = rememberToastController()

    // Core book & parsed document state
    var book by remember(bookId) { mutableStateOf(initialBook) }
    var parsedBook by remember(bookId) { mutableStateOf<ParsedBook?>(null) }
    var isLoading by remember(bookId) { mutableStateOf(true) }
    var loadingStatusText by remember(bookId) { mutableStateOf("正在打开…") }
    var loadError by remember(bookId) { mutableStateOf<String?>(null) }
    var reloadTrigger by remember(bookId) { mutableIntStateOf(0) }
    val updatedSyncCoordinator by rememberUpdatedState(syncCoordinator)
    val updatedWebDAVConfig by rememberUpdatedState(webDAVConfig)

    // Reading location & pagination state
    var currentChapterIndex by remember(bookId) { mutableIntStateOf(0) }
    var currentCharacterOffset by remember(bookId) { mutableIntStateOf(0) }
    var currentPageIndex by remember(bookId) { mutableIntStateOf(0) }
    var currentPagination by remember(bookId) { mutableStateOf<ChapterPaginationResult?>(null) }
    var pendingPageAfterChapterChange by remember(bookId) { mutableStateOf<Boolean?>(null) }
    var scrollToCharacterOffset by remember(bookId) { mutableStateOf<Int?>(null) }
    var scrollToken by remember(bookId) { mutableIntStateOf(0) }
    var currentChapterProgress by remember(bookId) { mutableDoubleStateOf(0.0) }
    var overallBookProgress by remember(bookId) { mutableDoubleStateOf(0.0) }

    // Jump-back 「撤销」 location state
    var jumpBackLocation by remember(bookId) { mutableStateOf<BookLocation?>(null) }

    // PDF & Comic format-specific state
    var pdfDisplayMode by remember(bookId) { mutableStateOf(PdfDisplayMode.SINGLE_PAGE) }
    var pdfCurrentPage by remember(bookId) { mutableIntStateOf(0) }
    var pdfTotalPages by remember(bookId) { mutableIntStateOf(1) }
    var pdfZoomScale by remember(bookId) { mutableFloatStateOf(1f) }
    var pdfDarkInvert by remember(bookId) { mutableStateOf(false) }
    var pdfNavToken by remember(bookId) { mutableIntStateOf(0) }

    var comicCurrentPage by remember(bookId) { mutableIntStateOf(0) }
    var comicSpreadMode by remember(bookId) { mutableStateOf(ComicSpreadMode.SINGLE_PAGE) }
    var comicMangaRtl by remember(bookId) { mutableStateOf(false) }

    // Local theme, brightness & style overrides synced with parent preferences
    var bookStyle by remember(readingSettings.bookStyle) { mutableStateOf(readingSettings.bookStyle) }
    var activeThemeId by remember(readingSettings.activeThemeId) { mutableStateOf(readingSettings.activeThemeId) }
    var readingInfo by remember(readingSettings.readingInfo) { mutableStateOf(readingSettings.readingInfo) }
    var localThemes by remember(themes) {
        mutableStateOf(if (themes.isEmpty()) ReadTheme.defaultThemes else themes)
    }
    var lastLightThemeId by remember(bookId) {
        val initialLight = localThemes.firstOrNull { it.id == readingSettings.activeThemeId && !it.isDark }?.id
            ?: localThemes.firstOrNull { !it.isDark }?.id
            ?: ReadTheme.paperLight.id
        mutableStateOf(initialLight)
    }
    var lastDarkThemeId by remember(bookId) {
        val initialDark = localThemes.firstOrNull { it.id == readingSettings.activeThemeId && it.isDark }?.id
            ?: localThemes.firstOrNull { it.isDark }?.id
            ?: ReadTheme.charcoalDark.id
        mutableStateOf(initialDark)
    }
    var keepScreenAwake by remember(readingSettings.keepScreenAwakeMinutes) {
        mutableStateOf(readingSettings.keepScreenAwakeMinutes > 0)
    }
    var followSystemBrightness by remember(bookId) { mutableStateOf(true) }
    var customBrightness by remember(bookId) { mutableFloatStateOf(0.62f) }

    // Viewport geometry for accurate anchor-positioned SelectionContextBar
    var rootOriginInWindow by remember { mutableStateOf(Offset.Zero) }
    var canvasOriginInWindow by remember { mutableStateOf(Offset.Zero) }

    // Notes, bookmarks, selection & popups
    var notes by remember(bookId) { mutableStateOf<List<BookNote>>(emptyList()) }
    var activeSelection by remember(bookId) { mutableStateOf<ReaderSelection?>(null) }
    var excerptTranslationState by remember(bookId) { mutableStateOf<ExcerptTranslationUiState?>(null) }
    var activeFootnote by remember(bookId) { mutableStateOf<FootnotePopupItem?>(null) }
    var activeLightboxImage by remember(bookId) { mutableStateOf<LightboxImageItem?>(null) }
    var activeSharePayload by remember(bookId) { mutableStateOf<ShareExcerptPayload?>(null) }

    // Overlays & chrome visibility — STARTS 100% SILENT & IMMERSIVE!
    var chromeVisible by remember(bookId) { mutableStateOf(false) }
    var draggingProgressFraction by remember(bookId) { mutableStateOf<Float?>(null) }
    var showStyleSheet by remember(bookId) { mutableStateOf(false) }
    var showTocDrawer by remember(bookId) { mutableStateOf(false) }
    var tocDrawerInitialTab by remember(bookId) { mutableStateOf(ReaderTocTab.TOC) }
    var showSearchSheet by remember(bookId) { mutableStateOf(false) }
    var showBookInfoSheet by remember(bookId) { mutableStateOf(false) }
    var showTranslationModeDialog by remember(bookId) { mutableStateOf(false) }
    var showPdfModeDialog by remember(bookId) { mutableStateOf(false) }
    var showJumpDialog by remember(bookId) { mutableStateOf(false) }
    var showTTSBar by remember(bookId) { mutableStateOf(false) }
    var showMoreMenu by remember(bookId) { mutableStateOf(false) }

    // In-book search state
    var searchQuery by remember(bookId) { mutableStateOf("") }
    var searchResults by remember(bookId) { mutableStateOf<List<BookSearchHit>>(emptyList()) }
    var isSearching by remember(bookId) { mutableStateOf(false) }
    var activeSearchHighlightRange by remember(bookId) { mutableStateOf<IntRange?>(null) }
    var searchJob by remember { mutableStateOf<Job?>(null) }

    // Bilingual full-chapter translation state
    var translationMode by remember(bookId, translationSettings.config) {
        mutableStateOf(translationSettings.config.displayModeForBook(bookId))
    }
    val chapterTranslations = remember(bookId) { mutableStateMapOf<Int, Map<Int, String>>() }
    var isTranslatingChapter by remember(bookId) { mutableStateOf(false) }
    var translationProgressText by remember(bookId) { mutableStateOf<String?>(null) }
    var chapterTranslateJob by remember { mutableStateOf<Job?>(null) }

    // TTS external flow observation
    val ttsPlaybackState by delegates.tts.playbackState.collectAsState()
    val ttsVoices by delegates.tts.availableVoices.collectAsState()
    var selectedTTSVoiceId by remember(bookId) { mutableStateOf("") }
    val ttsUiState = remember(ttsPlaybackState, ttsVoices, selectedTTSVoiceId) {
        ReaderTTSState(
            status = ttsPlaybackState.status,
            chapterIndex = ttsPlaybackState.chapterIndex,
            sentenceIndex = ttsPlaybackState.sentenceIndex,
            currentSentenceText = ttsPlaybackState.currentSentenceText,
            rate = ttsPlaybackState.rate,
            sleepTimerEndTimeMillis = ttsPlaybackState.sleepTimerEndTime,
            selectedVoiceId = selectedTTSVoiceId,
            availableVoices = ttsVoices,
            errorMessage = ttsPlaybackState.errorMessage
        )
    }

    // Derived theme & canvas polarity
    val eInkMode = appearanceSettings.eInkMode
    val oledMode = !eInkMode && appearanceSettings.oledTrueDark
    val isComicCanvas = !eInkMode && book?.format == BookFormat.CBZ

    val activeTheme = remember(localThemes, activeThemeId, eInkMode, oledMode) {
        if (eInkMode) {
            ReadTheme(
                id = activeThemeId,
                name = "墨水屏",
                backgroundColorHex = "FFFFFF",
                textColorHex = "111111",
                accentColorHex = "111111",
                isDark = false
            )
        } else {
            val base = localThemes.firstOrNull { it.id == activeThemeId }
                ?: localThemes.firstOrNull()
                ?: ReadTheme.paperLight
            if (oledMode) {
                if (base.isDark) base.copy(backgroundColorHex = "000000") else base
            } else {
                base
            }
        }
    }
    val isDarkCanvas = !eInkMode && (isComicCanvas || activeTheme.isDark)
    val inkColor = remember(activeTheme, eInkMode, isComicCanvas) {
        resolveReaderInkColor(activeTheme, eInkMode, isComicCanvas)
    }

    // Live clock & battery status for edge header/footer slots
    var liveTimeText by remember { mutableStateOf(formatTimeHm(System.currentTimeMillis())) }
    var liveBatteryText by remember { mutableStateOf(readAndroidBatteryLabel(context)) }
    LaunchedEffect(Unit) {
        while (isActive) {
            liveTimeText = formatTimeHm(System.currentTimeMillis())
            liveBatteryText = readAndroidBatteryLabel(context)
            delay(30_000L)
        }
    }

    // Apply live window brightness override (restored automatically when leaving Reader)
    DisposableEffect(view, followSystemBrightness, customBrightness) {
        val window = view.context.findActivity()?.window
        if (window != null) {
            val params = window.attributes
            params.screenBrightness = if (followSystemBrightness) {
                WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            } else {
                customBrightness.coerceIn(0.02f, 1f)
            }
            window.attributes = params
        }
        onDispose {}
    }
    DisposableEffect(view) {
        onDispose {
            val window = view.context.findActivity()?.window
            if (window != null) {
                val params = window.attributes
                params.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
                window.attributes = params
            }
        }
    }

    // Keep screen awake window flag
    DisposableEffect(view, keepScreenAwake) {
        val window = view.context.findActivity()?.window
        if (keepScreenAwake) {
            window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        onDispose {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    // True immersive system bars: hidden during silent reading, shown with menu/drawer, restored on exit
    val effectiveChromeVisible = chromeVisible ||
        draggingProgressFraction != null ||
        showTocDrawer ||
        showSearchSheet ||
        isLoading ||
        loadError != null
    DisposableEffect(view, effectiveChromeVisible, isDarkCanvas) {
        val window = view.context.findActivity()?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (controller != null) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.isAppearanceLightStatusBars = !isDarkCanvas
            controller.isAppearanceLightNavigationBars = !isDarkCanvas
            if (effectiveChromeVisible) {
                controller.show(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose {}
    }
    DisposableEffect(view) {
        onDispose {
            val window = view.context.findActivity()?.window
            window?.let {
                WindowCompat.getInsetsController(it, view).show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Active reading time tracker (flushes every 15s while resumed + on pause/dispose)
    var isResumed by remember { mutableStateOf(true) }
    var unsavedReadingSeconds by remember(bookId) { mutableIntStateOf(0) }
    val updatedDelegates by rememberUpdatedState(delegates)

    DisposableEffect(lifecycleOwner, bookId) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> isResumed = true
                Lifecycle.Event.ON_PAUSE -> {
                    isResumed = false
                    val pending = unsavedReadingSeconds
                    if (pending > 0) {
                        unsavedReadingSeconds = 0
                        scope.launch(Dispatchers.IO) {
                            updatedDelegates.bookData.recordReadingTime(bookId, pending)
                        }
                    }
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            val pending = unsavedReadingSeconds
            if (pending > 0) {
                unsavedReadingSeconds = 0
                scope.launch(Dispatchers.IO) {
                    updatedDelegates.bookData.recordReadingTime(bookId, pending)
                }
            }
        }
    }

    LaunchedEffect(bookId, isResumed, isLoading, loadError) {
        if (!isResumed || isLoading || loadError != null) return@LaunchedEffect
        while (isActive && isResumed) {
            delay(1_000L)
            unsavedReadingSeconds += 1
            if (unsavedReadingSeconds >= 15) {
                val toSave = unsavedReadingSeconds
                unsavedReadingSeconds = 0
                launch(Dispatchers.IO) {
                    updatedDelegates.bookData.recordReadingTime(bookId, toSave)
                }
            }
        }
    }

    // Location snapshot & jump helpers
    fun currentLocationSnapshot(): BookLocation {
        return when (book?.format) {
            BookFormat.PDF -> BookLocation(
                chapterIndex = pdfCurrentPage,
                characterOffset = 0,
                pageIndex = pdfCurrentPage
            )
            BookFormat.CBZ -> BookLocation(
                chapterIndex = comicCurrentPage,
                characterOffset = 0,
                pageIndex = comicCurrentPage
            )
            else -> BookLocation(
                chapterIndex = currentChapterIndex,
                characterOffset = currentCharacterOffset
            )
        }
    }

    fun jumpToChapter(
        chapterIdx: Int,
        charOffset: Int = 0,
        landAtEnd: Boolean = false,
        recordJumpBack: Boolean = true
    ) {
        val pb = parsedBook ?: return
        if (pb.chapters.isEmpty()) return
        val clampedCh = chapterIdx.coerceIn(0, pb.chapters.lastIndex)
        val clampedOff = charOffset.coerceAtLeast(0)
        if (recordJumpBack) {
            val origin = currentLocationSnapshot()
            if (origin.chapterIndex != clampedCh || abs(origin.characterOffset - clampedOff) >= 80) {
                jumpBackLocation = origin
            }
        }
        activeSelection = null
        excerptTranslationState = null
        currentChapterIndex = clampedCh
        currentCharacterOffset = clampedOff
        pendingPageAfterChapterChange = landAtEnd
        if (!landAtEnd && currentPagination?.chapterIndex == clampedCh) {
            currentPageIndex = BookPaginationEngine.pageIndex(clampedOff, currentPagination!!.pages)
        } else if (!landAtEnd) {
            currentPageIndex = 0
        }
        scrollToCharacterOffset = clampedOff
        scrollToken++
        overallBookProgress = BookPaginationEngine.bookProgress(clampedCh, clampedOff, pb.chapterLengths)
    }

    fun restoreLocation(loc: BookLocation) {
        when (book?.format) {
            BookFormat.PDF -> {
                val target = (loc.pageIndex ?: loc.chapterIndex).coerceIn(0, max(0, pdfTotalPages - 1))
                pdfCurrentPage = target
                pdfNavToken++
                overallBookProgress = if (pdfTotalPages > 1) target.toDouble() / (pdfTotalPages - 1).toDouble() else 1.0
            }
            BookFormat.CBZ -> {
                val total = max(1, parsedBook?.comicImageEntries?.size ?: 1)
                val target = (loc.pageIndex ?: loc.chapterIndex).coerceIn(0, total - 1)
                comicCurrentPage = target
                overallBookProgress = if (total > 1) target.toDouble() / (total - 1).toDouble() else 1.0
            }
            else -> jumpToChapter(loc.safeChapterIndex, loc.safeCharacterOffset, recordJumpBack = false)
        }
    }

    fun jumpToNoteLocation(note: BookNote) {
        val loc = BookLocation.decode(note.location) ?: return
        val origin = currentLocationSnapshot()
        jumpBackLocation = origin
        chromeVisible = false
        restoreLocation(loc)
        localToast.show(
            text = "已跳转",
            actionLabel = "撤销",
            onAction = {
                restoreLocation(origin)
                jumpBackLocation = null
            }
        )
    }

    // System Back leaves the reader cleanly (including cancelling an in-progress cloud download)
    BackHandler(
        enabled = !showTocDrawer &&
            !showStyleSheet &&
            !showSearchSheet &&
            activeLightboxImage == null &&
            activeSharePayload == null
    ) {
        onBack()
    }

    // Load book (auto-downloading cloud-only books on demand via WebDAV) & parse via BookEngineRouter
    LaunchedEffect(bookId, reloadTrigger) {
        isLoading = true
        loadingStatusText = "正在打开…"
        loadError = null
        val loadedBook = initialBook ?: withContext(Dispatchers.IO) {
            delegates.bookData.loadBook(bookId)
        }
        if (loadedBook == null) {
            loadError = "未找到该书籍"
            isLoading = false
            return@LaunchedEffect
        }
        book = loadedBook

        var file = loadedBook.resolvedFile(storagePaths)
        val localFileMissing = withContext(Dispatchers.IO) {
            !file.exists() || !file.isFile || file.length() == 0L
        }
        if (localFileMissing) {
            val webDAV = updatedWebDAVConfig
            val coordinator = updatedSyncCoordinator
            if (coordinator != null && webDAV.enabled && webDAV.url.isNotBlank()) {
                loadingStatusText = "正在从云端下载《${loadedBook.title.ifBlank { "书籍" }}》…"
                try {
                    val downloaded = coordinator.downloadBookOnDemand(
                        book = loadedBook,
                        config = webDAV
                    )
                    val verifiedReady = withContext(Dispatchers.IO) {
                        downloaded.exists() && downloaded.isFile && downloaded.length() > 0L
                    }
                    if (!verifiedReady) {
                        loadError = "云端下载完成但书籍文件为空，请点击重试"
                        isLoading = false
                        return@LaunchedEffect
                    }
                    file = downloaded
                    loadingStatusText = "正在打开…"
                } catch (ce: CancellationException) {
                    throw ce
                } catch (err: Throwable) {
                    loadError = err.message?.takeIf { it.isNotBlank() } ?: "从云端下载书籍失败，请检查网络后重试"
                    isLoading = false
                    return@LaunchedEffect
                }
            }
        }

        val parsedResult = try {
            Result.success(BookEngineRouter.openBook(file, readingSettings.activeChapterSplitRule))
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Throwable) {
            Result.failure(err)
        }
        parsedResult.fold(
            onSuccess = { parsed ->
                parsedBook = parsed
                val restoreLoc = initialLocation ?: loadedBook.decodedLocation
                when (loadedBook.format) {
                    BookFormat.PDF -> {
                        val total = max(1, parsed.pdfPageSizes.size.takeIf { it > 0 } ?: parsed.chapters.size)
                        pdfTotalPages = total
                        pdfCurrentPage = (restoreLoc?.pageIndex ?: restoreLoc?.chapterIndex ?: 0).coerceIn(0, total - 1)
                        overallBookProgress = if (total > 1) pdfCurrentPage.toDouble() / (total - 1).toDouble() else 1.0
                    }
                    BookFormat.CBZ -> {
                        val total = max(1, parsed.comicImageEntries.size)
                        comicCurrentPage = (restoreLoc?.pageIndex ?: restoreLoc?.chapterIndex ?: 0).coerceIn(0, total - 1)
                        overallBookProgress = if (total > 1) comicCurrentPage.toDouble() / (total - 1).toDouble() else 1.0
                    }
                    else -> {
                        val maxCh = max(0, parsed.chapters.lastIndex)
                        currentChapterIndex = (restoreLoc?.safeChapterIndex ?: 0).coerceIn(0, maxCh)
                        currentCharacterOffset = restoreLoc?.safeCharacterOffset ?: 0
                        scrollToCharacterOffset = currentCharacterOffset
                        scrollToken++
                        overallBookProgress = BookPaginationEngine.bookProgress(
                            chapterIndex = currentChapterIndex,
                            characterOffset = currentCharacterOffset,
                            chapterLengths = parsed.chapterLengths
                        )
                    }
                }
                isLoading = false
            },
            onFailure = { err ->
                loadError = err.message ?: "无法打开"
                isLoading = false
            }
        )
    }

    // Load & observe book notes reactively
    LaunchedEffect(bookId) {
        val initial = withContext(Dispatchers.IO) { delegates.bookData.loadNotes(bookId) }
        if (initial.isNotEmpty()) notes = initial
        delegates.bookData.observeNotes(bookId).collectLatest { updated ->
            notes = updated
        }
    }

    // Auto-persist reading progress (debounced 800ms + flush on dispose)
    LaunchedEffect(bookId, currentChapterIndex, currentCharacterOffset, pdfCurrentPage, comicCurrentPage, overallBookProgress, isLoading) {
        if (isLoading || parsedBook == null) return@LaunchedEffect
        delay(800L)
        val loc = currentLocationSnapshot()
        withContext(Dispatchers.IO) {
            delegates.bookData.saveReadingProgress(bookId, loc, overallBookProgress)
        }
    }
    DisposableEffect(bookId) {
        onDispose {
            if (parsedBook != null) {
                val loc = currentLocationSnapshot()
                val pct = overallBookProgress
                scope.launch(Dispatchers.IO) {
                    updatedDelegates.bookData.saveReadingProgress(bookId, loc, pct)
                }
            }
        }
    }

    // Trigger full-chapter translation whenever bilingual/translation-only mode is active
    LaunchedEffect(parsedBook, currentChapterIndex, translationMode) {
        val pb = parsedBook ?: return@LaunchedEffect
        val ch = pb.chapter(currentChapterIndex) ?: return@LaunchedEffect
        if (book?.format?.isFixedLayout == true) return@LaunchedEffect
        if (translationMode != TranslationDisplayMode.BILINGUAL &&
            translationMode != TranslationDisplayMode.TRANSLATION_ONLY
        ) {
            isTranslatingChapter = false
            translationProgressText = null
            return@LaunchedEffect
        }
        if (chapterTranslations[currentChapterIndex]?.isNotEmpty() == true) return@LaunchedEffect

        val translatable = LinkedHashMap<Int, String>()
        ch.blocks.forEachIndexed { idx, block ->
            if (block.isTranslatable) {
                translatable[idx] = block.plainText
            }
        }
        if (translatable.isEmpty()) return@LaunchedEffect

        chapterTranslateJob?.cancel()
        chapterTranslateJob = launch {
            isTranslatingChapter = true
            translationProgressText = "翻译中 0/${translatable.size}"
            val partial = LinkedHashMap<Int, String>()
            val result = delegates.translation.translateParagraphs(
                bookId = bookId,
                chapterIndex = currentChapterIndex,
                paragraphs = translatable,
                from = translationSettings.config.fullTextFromLanguage,
                to = translationSettings.config.fullTextToLanguage,
                onProgress = { completed, total, blockIdx, translated ->
                    partial[blockIdx] = translated
                    chapterTranslations[currentChapterIndex] = LinkedHashMap(partial)
                    translationProgressText = "翻译中 $completed/$total"
                }
            )
            result.fold(
                onSuccess = { fullMap ->
                    if (fullMap.isNotEmpty()) {
                        chapterTranslations[currentChapterIndex] = fullMap
                    }
                    isTranslatingChapter = false
                    translationProgressText = null
                },
                onFailure = { err ->
                    isTranslatingChapter = false
                    translationProgressText = null
                    localToast.error(err.message ?: "翻译失败")
                }
            )
        }
    }

    // Build native ChapterRenderModel for current reflowable chapter
    val currentChapter = parsedBook?.chapter(currentChapterIndex)
    val currentChapterTranslations = chapterTranslations[currentChapterIndex].orEmpty()
    val chapterRenderModel: ChapterRenderModel? = remember(
        currentChapter,
        bookStyle,
        activeTheme,
        notes,
        currentChapterTranslations,
        translationMode,
        appearanceSettings.accentColorHex,
        eInkMode,
        density
    ) {
        val ch = currentChapter ?: return@remember null
        if (book?.format?.isFixedLayout == true) return@remember null
        ChapterDocumentBuilder.build(
            chapter = ch,
            style = bookStyle,
            theme = activeTheme,
            notes = notes,
            bilingualTranslations = currentChapterTranslations,
            translationMode = translationMode,
            appAccentColorHex = appearanceSettings.accentColorHex,
            eInkMode = eInkMode,
            density = density
        )
    }

    // Active TTS sentence range inside current chapter
    val activeTTSSentenceRange: IntRange? = remember(ttsPlaybackState, currentChapter) {
        val ch = currentChapter ?: return@remember null
        if (ttsPlaybackState.status == TTSPlaybackStatus.STOPPED) return@remember null
        if (ttsPlaybackState.chapterIndex != ch.index) return@remember null
        val sentences = ch.extractSentences()
        sentences.getOrNull(ttsPlaybackState.sentenceIndex)?.characterRange
    }

    // Follow TTS chapter switches automatically
    LaunchedEffect(ttsPlaybackState.chapterIndex, ttsPlaybackState.sentenceIndex, ttsPlaybackState.status) {
        if (ttsPlaybackState.status != TTSPlaybackStatus.PLAYING) return@LaunchedEffect
        val pb = parsedBook ?: return@LaunchedEffect
        if (book?.format?.isFixedLayout == true) return@LaunchedEffect
        if (ttsPlaybackState.chapterIndex in pb.chapters.indices && ttsPlaybackState.chapterIndex != currentChapterIndex) {
            currentChapterIndex = ttsPlaybackState.chapterIndex
            currentCharacterOffset = 0
            currentPageIndex = 0
            pendingPageAfterChapterChange = false
        }
    }

    // Page turning (NEVER reveals chrome!)
    fun navigateReflowablePage(delta: Int) {
        val pb = parsedBook ?: return
        val pag = currentPagination
        if (bookStyle.pageTurnStyle == PageTurnStyle.SCROLL || bookStyle.writingMode == WritingMode.VERTICAL_RL || pag == null) {
            val targetCh = (currentChapterIndex + delta).coerceIn(0, pb.chapters.lastIndex)
            if (targetCh != currentChapterIndex) jumpToChapter(targetCh, 0, recordJumpBack = false)
            return
        }
        val step = pag.columnsPerSpread.coerceAtLeast(1)
        val nextPage = currentPageIndex + delta * step
        when {
            nextPage in pag.pages.indices -> {
                currentPageIndex = nextPage
                val off = BookPaginationEngine.characterOffset(nextPage, pag.pages)
                currentCharacterOffset = off
                currentChapterProgress = if (pag.totalPages > 1) {
                    nextPage.toDouble() / (pag.totalPages - 1).toDouble()
                } else 1.0
                overallBookProgress = BookPaginationEngine.bookProgress(currentChapterIndex, off, pb.chapterLengths)
            }
            nextPage >= pag.pages.size -> {
                if (currentChapterIndex < pb.chapters.lastIndex) {
                    jumpToChapter(currentChapterIndex + 1, 0, landAtEnd = false, recordJumpBack = false)
                } else {
                    localToast.info("已是最后一页")
                }
            }
            else -> {
                if (currentChapterIndex > 0) {
                    jumpToChapter(currentChapterIndex - 1, 0, landAtEnd = true, recordJumpBack = false)
                } else {
                    localToast.info("已是第一页")
                }
            }
        }
    }

    fun navigateAnyPage(delta: Int) {
        when (book?.format) {
            BookFormat.PDF -> {
                val step = if (pdfDisplayMode == PdfDisplayMode.TWO_PAGE_FACING) 2 else 1
                val target = (pdfCurrentPage + delta * step).coerceIn(0, max(0, pdfTotalPages - 1))
                if (target != pdfCurrentPage) {
                    pdfCurrentPage = target
                    pdfNavToken++
                    overallBookProgress = if (pdfTotalPages > 1) target.toDouble() / (pdfTotalPages - 1).toDouble() else 1.0
                }
            }
            BookFormat.CBZ -> {
                val total = parsedBook?.comicImageEntries?.size ?: 1
                val step = if (comicSpreadMode == ComicSpreadMode.DOUBLE_PAGE) 2 else 1
                val target = (comicCurrentPage + delta * step).coerceIn(0, max(0, total - 1))
                if (target != comicCurrentPage) {
                    comicCurrentPage = target
                    overallBookProgress = if (total > 1) target.toDouble() / (total - 1).toDouble() else 1.0
                }
            }
            else -> navigateReflowablePage(delta)
        }
    }

    // Hardware Volume Up / Down page turning (keeps chrome hidden)
    val updatedNavigateAny by rememberUpdatedState(::navigateAnyPage)
    LaunchedEffect(volumeKeyEvents, readingSettings.volumeKeyTurnPage) {
        if (!readingSettings.volumeKeyTurnPage) return@LaunchedEffect
        volumeKeyEvents.collect { dir ->
            when (dir) {
                VolumeKeyDirection.PREVIOUS -> updatedNavigateAny(-1)
                VolumeKeyDirection.NEXT -> updatedNavigateAny(+1)
            }
        }
    }

    // Tap zones: edge tap turns page silently; center tap toggles menu chrome
    fun handleCanvasTapZone(xRatio: Float) {
        if (activeSelection != null) {
            activeSelection = null
            excerptTranslationState = null
            return
        }
        if (chromeVisible) {
            chromeVisible = false
            return
        }
        when {
            xRatio < 0.24f -> navigateAnyPage(-1)
            xRatio > 0.76f -> navigateAnyPage(+1)
            else -> chromeVisible = true
        }
    }

    // Trigger in-book search helper
    fun runInBookSearch(query: String) {
        searchQuery = query
        searchJob?.cancel()
        val pb = parsedBook
        if (query.isBlank() || pb == null) {
            searchResults = emptyList()
            isSearching = false
        } else {
            searchJob = scope.launch {
                isSearching = true
                delay(220L)
                val hits = withContext(Dispatchers.Default) {
                    BookEngineRouter.search(pb, query, maxResults = 120)
                }
                searchResults = hits
                isSearching = false
            }
        }
    }

    // Bookmarks & annotations split
    val bookmarks = remember(notes) { notes.filter { it.type == NoteType.BOOKMARK } }
    val annotations = remember(notes) { notes.filter { it.type != NoteType.BOOKMARK } }
    val isCurrentBookmarked = remember(bookmarks, currentChapterIndex, currentCharacterOffset, pdfCurrentPage, comicCurrentPage, book) {
        bookmarks.any { bm ->
            val loc = BookLocation.decode(bm.location) ?: return@any false
            when (book?.format) {
                BookFormat.PDF -> (loc.pageIndex ?: loc.chapterIndex) == pdfCurrentPage
                BookFormat.CBZ -> (loc.pageIndex ?: loc.chapterIndex) == comicCurrentPage
                else -> loc.chapterIndex == currentChapterIndex && abs(loc.characterOffset - currentCharacterOffset) < 600
            }
        }
    }

    fun toggleBookmarkAtCurrentLocation() {
        val existing = bookmarks.firstOrNull { bm ->
            val loc = BookLocation.decode(bm.location) ?: return@firstOrNull false
            when (book?.format) {
                BookFormat.PDF -> (loc.pageIndex ?: loc.chapterIndex) == pdfCurrentPage
                BookFormat.CBZ -> (loc.pageIndex ?: loc.chapterIndex) == comicCurrentPage
                else -> loc.chapterIndex == currentChapterIndex && abs(loc.characterOffset - currentCharacterOffset) < 600
            }
        }
        if (existing != null) {
            notes = notes.filterNot { it.id == existing.id }
            scope.launch(Dispatchers.IO) { delegates.bookData.deleteNote(existing.id) }
            localToast.info("已移除书签")
        } else {
            val loc = currentLocationSnapshot()
            val snippet = when (book?.format) {
                BookFormat.PDF -> "第 ${pdfCurrentPage + 1} / $pdfTotalPages 页"
                BookFormat.CBZ -> "第 ${comicCurrentPage + 1} / ${max(1, parsedBook?.comicImageEntries?.size ?: 1)} 页"
                else -> {
                    val text = currentChapter?.plainText.orEmpty()
                    val s = currentCharacterOffset.coerceIn(0, text.length)
                    val e = min(text.length, s + 64)
                    text.substring(s, e).replace('\n', ' ').trim().ifEmpty { currentChapter?.title.orEmpty() }
                }
            }
            val title = when (book?.format) {
                BookFormat.PDF -> "第 ${pdfCurrentPage + 1} 页"
                BookFormat.CBZ -> "第 ${comicCurrentPage + 1} 页"
                else -> currentChapter?.title?.ifBlank { "第 ${currentChapterIndex + 1} 章" } ?: ""
            }
            val tempId = -System.currentTimeMillis()
            val newBm = BookNote(
                id = tempId,
                bookId = bookId,
                content = snippet,
                location = loc.encodedString(),
                chapter = title,
                type = NoteType.BOOKMARK,
                colorHex = String.format(Locale.US, "%.4f", overallBookProgress)
            )
            notes = notes + newBm
            scope.launch(Dispatchers.IO) {
                val savedId = delegates.bookData.saveNote(newBm.copy(id = 0L))
                if (savedId > 0L) {
                    withContext(Dispatchers.Main) {
                        notes = notes.map { if (it.id == tempId) it.copy(id = savedId) else it }
                    }
                }
            }
            localToast.success("已加书签")
        }
    }

    fun selectTheme(theme: ReadTheme) {
        activeThemeId = theme.id
        if (theme.isDark) lastDarkThemeId = theme.id else lastLightThemeId = theme.id
        delegates.preferences.onActiveThemeChanged(theme.id)
    }

    fun toggleNightDayTheme() {
        if (eInkMode) {
            localToast.info("墨水屏模式")
            return
        }
        val target = if (activeTheme.isDark) {
            localThemes.firstOrNull { it.id == lastLightThemeId && !it.isDark }
                ?: localThemes.firstOrNull { !it.isDark }
                ?: ReadTheme.paperLight
        } else {
            localThemes.firstOrNull { it.id == lastDarkThemeId && it.isDark }
                ?: localThemes.firstOrNull { it.isDark }
                ?: (if (oledMode) ReadTheme.oledBlack else ReadTheme.charcoalDark)
        }
        selectTheme(target)
    }

    fun startOrToggleTTS() {
        if (book?.format?.isFixedLayout == true) {
            localToast.info("暂不支持朗读")
            return
        }
        if (ttsUiState.isActive) {
            showTTSBar = true
            chromeVisible = false
            return
        }
        val pb = parsedBook ?: return
        val sentences = pb.sentences(
            startingAtChapter = currentChapterIndex,
            characterOffset = currentCharacterOffset
        )
        if (sentences.isEmpty()) {
            localToast.warning("无可朗读文本")
        } else {
            delegates.tts.startNarration(
                bookId = bookId,
                bookTitle = book?.title.orEmpty(),
                sentences = sentences,
                startIndex = 0
            )
            showTTSBar = true
            chromeVisible = false
        }
    }

    // Effective TOC (falls back to chapter list when TOC is empty)
    val effectiveToc = remember(parsedBook) {
        val pb = parsedBook ?: return@remember emptyList()
        if (pb.toc.isNotEmpty()) pb.toc
        else pb.chapters.map { ch ->
            BookTOCItem(
                id = "ch-${ch.index}",
                title = ch.title.ifBlank { "第 ${ch.index + 1} 章" },
                href = ch.href,
                chapterIndex = ch.index,
                pageIndex = ch.pageIndex,
                level = 0
            )
        }
    }

    // Header & footer reading info slot resolver
    val currentTitleLabel = when (book?.format) {
        BookFormat.PDF -> "第 ${pdfCurrentPage + 1} / $pdfTotalPages 页"
        BookFormat.CBZ -> "第 ${comicCurrentPage + 1} / ${max(1, parsedBook?.comicImageEntries?.size ?: 1)} 页"
        else -> currentChapter?.title?.ifBlank { book?.title.orEmpty() } ?: book?.title.orEmpty()
    }
    val chapterProgressText = when (book?.format) {
        BookFormat.PDF -> "${pdfCurrentPage + 1} / $pdfTotalPages"
        BookFormat.CBZ -> "${comicCurrentPage + 1} / ${max(1, parsedBook?.comicImageEntries?.size ?: 1)}"
        else -> {
            val pag = currentPagination
            if (bookStyle.pageTurnStyle != PageTurnStyle.SCROLL &&
                bookStyle.writingMode != WritingMode.VERTICAL_RL &&
                pag != null && pag.totalPages > 0
            ) {
                "${min(currentPageIndex + 1, pag.totalPages)} / ${pag.totalPages}"
            } else {
                formatProgressPercent(overallBookProgress)
            }
        }
    }

    fun resolveSlot(slot: ReadingInfoSlot): String = when (slot) {
        ReadingInfoSlot.NONE -> ""
        ReadingInfoSlot.CHAPTER_TITLE -> currentTitleLabel
        ReadingInfoSlot.CHAPTER_PROGRESS -> chapterProgressText
        ReadingInfoSlot.BOOK_PROGRESS -> formatProgressPercent(overallBookProgress, decimals = 1)
        ReadingInfoSlot.BOOK_TITLE -> book?.title.orEmpty()
        ReadingInfoSlot.TIME -> liveTimeText
        ReadingInfoSlot.BATTERY -> liveBatteryText
    }

    val hasHeaderSlots = readingInfo.headerLeft != ReadingInfoSlot.NONE ||
        readingInfo.headerCenter != ReadingInfoSlot.NONE ||
        readingInfo.headerRight != ReadingInfoSlot.NONE
    val hasFooterSlots = readingInfo.footerLeft != ReadingInfoSlot.NONE ||
        readingInfo.footerCenter != ReadingInfoSlot.NONE ||
        readingInfo.footerRight != ReadingInfoSlot.NONE

    // Wrap ReaderScreen in canvas-matched LaPlaceTheme so floating chrome & sheets match paper polarity
    LaPlaceTheme(
        accentColorHex = appearanceSettings.accentColorHex,
        themeMode = if (isDarkCanvas) AppThemeMode.DARK else AppThemeMode.LIGHT,
        eInkMode = eInkMode,
        oledTrueDark = oledMode
    ) {
        CompositionLocalProvider(LocalToastController provides localToast) {
            val tokens = LocalLaPlaceTokens.current
            val barContainerColor = if (eInkMode) {
                tokens.surfaceCanvas
            } else {
                MaterialTheme.colorScheme.surfaceContainer
            }

            Box(
                modifier = modifier
                    .fillMaxSize()
                    .onGloballyPositioned { coords ->
                        rootOriginInWindow = coords.positionInRoot()
                    }
            ) {
                // 1. FULL-BLEED PAPER BACKGROUND
                ReaderPaperBackground(
                    theme = activeTheme,
                    style = bookStyle,
                    eInkMode = eInkMode,
                    oledTrueDark = oledMode,
                    isComicCanvas = isComicCanvas,
                    modifier = Modifier.fillMaxSize()
                )

                // 2. SILENT READING CANVAS (Faint 11sp edge header + Native renderer + Faint 11sp edge footer)
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .displayCutoutPadding()
                ) {
                    if (hasHeaderSlots && !isLoading && loadError == null) {
                        EdgeReadingInfoStrip(
                            left = resolveSlot(readingInfo.headerLeft),
                            center = resolveSlot(readingInfo.headerCenter),
                            right = resolveSlot(readingInfo.headerRight),
                            inkColor = inkColor,
                            isEInk = eInkMode,
                            horizontalPaddingDp = readingInfo.marginHorizontal.coerceIn(16.0, 48.0).toFloat(),
                            heightDp = 28f
                        )
                    } else {
                        Spacer(modifier = Modifier.height(12.dp))
                    }

                    // Core Native Book / PDF / Comic Renderer Area
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .onGloballyPositioned { coords ->
                                canvasOriginInWindow = coords.positionInRoot()
                            }
                    ) {
                        when {
                            isLoading -> {
                                LaPlaceEmptyState(
                                    icon = Icons.AutoMirrored.Rounded.MenuBook,
                                    title = loadingStatusText,
                                    isLoading = true,
                                    modifier = Modifier.align(Alignment.Center)
                                )
                            }

                            loadError != null || parsedBook == null -> {
                                LaPlaceEmptyState(
                                    icon = Icons.Rounded.ErrorOutline,
                                    title = loadError ?: "无法打开书籍",
                                    actionLabel = "重试",
                                    onAction = { reloadTrigger++ },
                                    modifier = Modifier.align(Alignment.Center)
                                )
                            }

                            book?.format == BookFormat.PDF -> {
                                val pdfFile = parsedBook?.pdfFile ?: book!!.resolvedFile(storagePaths)
                                NativePdfReaderView(
                                    pdfFile = pdfFile,
                                    currentPage = pdfCurrentPage,
                                    displayMode = pdfDisplayMode,
                                    darkInvertEnabled = pdfDarkInvert || (isDarkCanvas && !eInkMode),
                                    eInkMode = eInkMode,
                                    zoomScaleExternal = pdfZoomScale,
                                    navigationToken = pdfNavToken,
                                    onPageChanged = { page, total ->
                                        pdfCurrentPage = page
                                        pdfTotalPages = max(1, total)
                                        overallBookProgress = if (total > 1) page.toDouble() / (total - 1).toDouble() else 1.0
                                    },
                                    onZoomScaleChanged = { pdfZoomScale = it },
                                    onCanvasTapZone = ::handleCanvasTapZone,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            book?.format == BookFormat.CBZ -> {
                                NativeComicReaderView(
                                    archiveFile = parsedBook!!.sourceFile,
                                    imageEntries = parsedBook!!.comicImageEntries,
                                    currentPage = comicCurrentPage,
                                    spreadMode = comicSpreadMode,
                                    mangaRtl = comicMangaRtl,
                                    eInkMode = eInkMode,
                                    onPageChanged = { nextPage ->
                                        comicCurrentPage = nextPage
                                        val total = max(1, parsedBook?.comicImageEntries?.size ?: 1)
                                        overallBookProgress = if (total > 1) nextPage.toDouble() / (total - 1).toDouble() else 1.0
                                    },
                                    onImageLongPressed = { activeLightboxImage = it },
                                    onCanvasTapZone = ::handleCanvasTapZone,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }

                            currentChapter != null && chapterRenderModel != null -> {
                                NativeBookCanvasView(
                                    chapter = currentChapter,
                                    renderModel = chapterRenderModel,
                                    style = bookStyle,
                                    theme = activeTheme,
                                    eInkMode = eInkMode,
                                    currentPageIndex = currentPageIndex,
                                    scrollToCharacterOffset = scrollToCharacterOffset,
                                    scrollToken = scrollToken,
                                    activeSelection = activeSelection,
                                    notes = notes,
                                    ttsHighlightRange = activeTTSSentenceRange,
                                    searchHighlightRange = activeSearchHighlightRange,
                                    storagePaths = storagePaths,
                                    embeddedFonts = parsedBook?.embeddedFontFiles.orEmpty(),
                                    onPaginationUpdated = { result ->
                                        currentPagination = result
                                        val pendingEnd = pendingPageAfterChapterChange
                                        if (pendingEnd != null) {
                                            pendingPageAfterChapterChange = null
                                            currentPageIndex = if (pendingEnd) {
                                                val cols = result.columnsPerSpread.coerceAtLeast(1)
                                                val lastSpreadStart = ((result.pages.lastIndex) / cols) * cols
                                                lastSpreadStart.coerceIn(0, result.pages.lastIndex)
                                            } else {
                                                BookPaginationEngine.pageIndex(currentCharacterOffset, result.pages)
                                            }
                                        } else {
                                            currentPageIndex = BookPaginationEngine.pageIndex(currentCharacterOffset, result.pages)
                                        }
                                        currentCharacterOffset = BookPaginationEngine.characterOffset(currentPageIndex, result.pages)
                                        currentChapterProgress = if (result.totalPages > 1) {
                                            currentPageIndex.toDouble() / (result.totalPages - 1).toDouble()
                                        } else 1.0
                                    },
                                    onScrollProgress = { charOff, chProg ->
                                        currentCharacterOffset = charOff
                                        currentChapterProgress = chProg
                                        parsedBook?.let { pb ->
                                            overallBookProgress = BookPaginationEngine.bookProgress(
                                                currentChapterIndex,
                                                charOff,
                                                pb.chapterLengths
                                            )
                                        }
                                    },
                                    onSelectionChanged = { sel ->
                                        activeSelection = sel
                                        excerptTranslationState = null
                                    },
                                    onNoteClicked = { clickedNote, bounds ->
                                        val loc = BookLocation.decode(clickedNote.location)
                                        val startOff = loc?.safeCharacterOffset ?: 0
                                        val endOff = loc?.endCharacterOffset ?: (startOff + clickedNote.content.length)
                                        activeSelection = ReaderSelection(
                                            chapterIndex = currentChapterIndex,
                                            chapterTitle = currentChapter.title,
                                            startOffsetInChapter = startOff,
                                            endOffsetInChapter = endOff,
                                            selectedText = clickedNote.content,
                                            anchorBoundsInViewport = bounds,
                                            existingNoteId = clickedNote.id,
                                            existingNote = clickedNote
                                        )
                                        excerptTranslationState = null
                                    },
                                    onImageClicked = { activeLightboxImage = it },
                                    onFootnoteClicked = { activeFootnote = it },
                                    onLinkClicked = { href ->
                                        val pb = parsedBook ?: return@NativeBookCanvasView
                                        val dest = pb.resolvedDestination(href, relativeTo = currentChapter.href)
                                        if (dest != null) {
                                            val targetCh = pb.chapter(dest.chapterIndex)
                                            val anchorOffset = if (dest.anchorId != null && targetCh != null) {
                                                val blockIdx = targetCh.anchorBlockIndices[dest.anchorId]
                                                if (blockIdx != null) {
                                                    targetCh.blocks.take(blockIdx).sumOf { it.plainText.length + 1 }
                                                } else 0
                                            } else 0
                                            val origin = currentLocationSnapshot()
                                            jumpToChapter(dest.chapterIndex, anchorOffset)
                                            localToast.show(
                                                text = "已跳转",
                                                actionLabel = "撤销",
                                                onAction = {
                                                    restoreLocation(origin)
                                                    jumpBackLocation = null
                                                }
                                            )
                                        } else if (href.startsWith("http://", true) || href.startsWith("https://", true)) {
                                            runCatching {
                                                context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(href)))
                                            }
                                        }
                                    },
                                    onTTSSentenceClicked = { showTTSBar = true },
                                    onPageNavigate = { delta -> navigateAnyPage(delta) },
                                    onCanvasTapZone = ::handleCanvasTapZone,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                        }

                        // Quiet live chapter translation progress pill
                        if (isTranslatingChapter && !translationProgressText.isNullOrBlank()) {
                            Surface(
                                shape = CircleShape,
                                color = if (eInkMode) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerHigh,
                                border = if (eInkMode) BorderStroke(1.25.dp, tokens.hairline) else null,
                                shadowElevation = if (eInkMode) 0.dp else 3.dp,
                                modifier = Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(top = 10.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(14.dp),
                                        strokeWidth = 2.dp,
                                        color = tokens.accent
                                    )
                                    Text(
                                        text = translationProgressText!!,
                                        style = MaterialTheme.typography.labelMedium.tabular(),
                                        color = tokens.textPrimary
                                    )
                                }
                            }
                        }
                    }

                    if (hasFooterSlots && !isLoading && loadError == null) {
                        EdgeReadingInfoStrip(
                            left = resolveSlot(readingInfo.footerLeft),
                            center = resolveSlot(readingInfo.footerCenter),
                            right = resolveSlot(readingInfo.footerRight),
                            inkColor = inkColor,
                            isEInk = eInkMode,
                            horizontalPaddingDp = readingInfo.marginHorizontal.coerceIn(16.0, 48.0).toFloat(),
                            heightDp = 26f
                        )
                    } else {
                        Spacer(modifier = Modifier.height(10.dp))
                    }
                }

                // 3. MINIMAL TOP BAR (4 items ONLY: Back + Book Title + Bookmark + Overflow MoreVert)
                val menuVisible = chromeVisible && !showTocDrawer && !showStyleSheet
                val topBarVisible = (chromeVisible || isLoading || loadError != null) && !showTocDrawer && !showStyleSheet
                AnimatedVisibility(
                    visible = topBarVisible,
                    enter = if (eInkMode) fadeIn(snap()) else slideInVertically(tween(220)) { -it } + fadeIn(tween(180)),
                    exit = if (eInkMode) fadeOut(snap()) else slideOutVertically(tween(180)) { -it } + fadeOut(tween(150)),
                    modifier = Modifier.align(Alignment.TopCenter)
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        Surface(
                            color = barContainerColor,
                            contentColor = tokens.textPrimary,
                            tonalElevation = 0.dp,
                            shadowElevation = 0.dp,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .statusBarsPadding()
                                    .height(64.dp)
                                    .padding(horizontal = 4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                IconButton(
                                    onClick = onBack,
                                    modifier = Modifier.size(48.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                                        contentDescription = "返回",
                                        tint = tokens.textSecondary
                                    )
                                }

                                Text(
                                    text = book?.title?.ifBlank { "阅读" } ?: "阅读",
                                    fontSize = 18.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = tokens.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier
                                        .weight(1f)
                                        .padding(horizontal = 8.dp)
                                )

                                if (!isLoading && loadError == null && parsedBook != null) {
                                    IconButton(
                                        onClick = ::toggleBookmarkAtCurrentLocation,
                                        modifier = Modifier.size(48.dp)
                                    ) {
                                        Icon(
                                            imageVector = if (isCurrentBookmarked) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                                            contentDescription = "书签",
                                            tint = if (isCurrentBookmarked) tokens.accent else tokens.textSecondary
                                        )
                                    }

                                    Box {
                                        IconButton(
                                            onClick = { showMoreMenu = true },
                                            modifier = Modifier.size(48.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Rounded.MoreVert,
                                                contentDescription = "更多",
                                                tint = tokens.textSecondary
                                            )
                                        }

                                    DropdownMenu(
                                        expanded = showMoreMenu,
                                        onDismissRequest = { showMoreMenu = false },
                                        shape = RoundedCornerShape(12.dp),
                                        containerColor = if (eInkMode) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerHigh,
                                        border = if (eInkMode) BorderStroke(1.25.dp, tokens.hairline) else null
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("书内搜索") },
                                            leadingIcon = {
                                                Icon(Icons.Rounded.Search, contentDescription = null, modifier = Modifier.size(20.dp))
                                            },
                                            onClick = {
                                                showMoreMenu = false
                                                chromeVisible = false
                                                showSearchSheet = true
                                            }
                                        )

                                        if (book?.format?.isFixedLayout != true) {
                                            DropdownMenuItem(
                                                text = { Text("翻译") },
                                                leadingIcon = {
                                                    Icon(
                                                        Icons.Rounded.Translate,
                                                        contentDescription = null,
                                                        tint = if (translationMode != TranslationDisplayMode.OFF) tokens.accent else tokens.textSecondary,
                                                        modifier = Modifier.size(20.dp)
                                                    )
                                                },
                                                trailingIcon = if (translationMode != TranslationDisplayMode.OFF) {
                                                    { Icon(Icons.Rounded.Check, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(16.dp)) }
                                                } else null,
                                                onClick = {
                                                    showMoreMenu = false
                                                    showTranslationModeDialog = true
                                                }
                                            )
                                        }

                                        if (book?.format == BookFormat.PDF) {
                                            DropdownMenuItem(
                                                text = { Text("版式") },
                                                trailingIcon = {
                                                    Text(pdfDisplayMode.displayName, style = MaterialTheme.typography.labelMedium, color = tokens.textSecondary)
                                                },
                                                onClick = {
                                                    showMoreMenu = false
                                                    showPdfModeDialog = true
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text(if (pdfZoomScale > 1.05f) "重置缩放" else "放大视图") },
                                                onClick = {
                                                    showMoreMenu = false
                                                    pdfZoomScale = if (pdfZoomScale > 1.05f) 1f else 1.6f
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("深色反色") },
                                                trailingIcon = if (pdfDarkInvert) {
                                                    { Icon(Icons.Rounded.Check, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(16.dp)) }
                                                } else null,
                                                onClick = {
                                                    showMoreMenu = false
                                                    pdfDarkInvert = !pdfDarkInvert
                                                }
                                            )
                                        }

                                        if (book?.format == BookFormat.CBZ) {
                                            DropdownMenuItem(
                                                text = {
                                                    Text(if (comicSpreadMode == ComicSpreadMode.DOUBLE_PAGE) "切换单页" else "切换双页")
                                                },
                                                onClick = {
                                                    showMoreMenu = false
                                                    comicSpreadMode = if (comicSpreadMode == ComicSpreadMode.DOUBLE_PAGE) {
                                                        ComicSpreadMode.SINGLE_PAGE
                                                    } else {
                                                        ComicSpreadMode.DOUBLE_PAGE
                                                    }
                                                }
                                            )
                                            DropdownMenuItem(
                                                text = { Text("从右向左") },
                                                trailingIcon = if (comicMangaRtl) {
                                                    { Icon(Icons.Rounded.Check, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(16.dp)) }
                                                } else null,
                                                onClick = {
                                                    showMoreMenu = false
                                                    comicMangaRtl = !comicMangaRtl
                                                }
                                            )
                                        }

                                        DropdownMenuItem(
                                            text = { Text("跳转") },
                                            leadingIcon = {
                                                Icon(Icons.Rounded.Tag, contentDescription = null, modifier = Modifier.size(20.dp))
                                            },
                                            onClick = {
                                                showMoreMenu = false
                                                showJumpDialog = true
                                            }
                                        )

                                        DropdownMenuItem(
                                            text = { Text("屏幕常亮") },
                                            leadingIcon = {
                                                Icon(Icons.Rounded.BrightnessHigh, contentDescription = null, modifier = Modifier.size(20.dp))
                                            },
                                            trailingIcon = if (keepScreenAwake) {
                                                { Icon(Icons.Rounded.Check, contentDescription = null, tint = tokens.accent, modifier = Modifier.size(16.dp)) }
                                            } else null,
                                            onClick = {
                                                showMoreMenu = false
                                                keepScreenAwake = !keepScreenAwake
                                                delegates.preferences.onKeepScreenAwakeChanged(if (keepScreenAwake) 15 else 0)
                                                localToast.info(if (keepScreenAwake) "已开启常亮" else "已关闭常亮")
                                            }
                                        )

                                        DropdownMenuItem(
                                            text = { Text("书籍详情") },
                                            leadingIcon = {
                                                Icon(Icons.Outlined.Info, contentDescription = null, modifier = Modifier.size(20.dp))
                                            },
                                            onClick = {
                                                showMoreMenu = false
                                                chromeVisible = false
                                                showBookInfoSheet = true
                                            }
                                        )
                                    }
                                    }
                                }
                            }
                        }
                        if (eInkMode) {
                            LaPlaceDivider()
                        }
                    }
                }

                // 4. MINIMAL BOTTOM MENU PANEL (Scrubber + 5 thumb-zone actions)
                AnimatedVisibility(
                    visible = menuVisible && !isLoading && loadError == null && parsedBook != null,
                    enter = if (eInkMode) fadeIn(snap()) else slideInVertically(tween(220)) { it } + fadeIn(tween(180)),
                    exit = if (eInkMode) fadeOut(snap()) else slideOutVertically(tween(180)) { it } + fadeOut(tween(150)),
                    modifier = Modifier.align(Alignment.BottomCenter)
                ) {
                    val pb = parsedBook
                    val isFixed = book?.format?.isFixedLayout == true

                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        // Floating preview pill (while dragging) or subtle 「撤销」 pill (after jump)
                        ReaderProgressFloatingPill(
                            draggingFraction = draggingProgressFraction,
                            previewLabel = { frac ->
                                when (book?.format) {
                                    BookFormat.PDF -> {
                                        val p = (frac * max(1, pdfTotalPages - 1)).roundToInt().coerceIn(0, max(0, pdfTotalPages - 1))
                                        "第 ${p + 1} / $pdfTotalPages 页 · ${formatProgressPercent(frac)}"
                                    }
                                    BookFormat.CBZ -> {
                                        val total = max(1, pb?.comicImageEntries?.size ?: 1)
                                        val p = (frac * max(1, total - 1)).roundToInt().coerceIn(0, max(0, total - 1))
                                        "第 ${p + 1} / $total 页 · ${formatProgressPercent(frac)}"
                                    }
                                    else -> {
                                        val loc = BookPaginationEngine.locationForBookProgress(frac, pb?.chapterLengths.orEmpty())
                                        val title = pb?.chapter(loc.chapterIndex)?.title?.ifBlank { "第 ${loc.chapterIndex + 1} 章" }
                                            ?: "第 ${loc.chapterIndex + 1} 章"
                                        "$title · ${formatProgressPercent(frac)}"
                                    }
                                }
                            },
                            canUndoJump = jumpBackLocation != null,
                            onUndoJump = {
                                val target = jumpBackLocation ?: return@ReaderProgressFloatingPill
                                jumpBackLocation = null
                                restoreLocation(target)
                            },
                            modifier = Modifier.padding(bottom = 10.dp)
                        )

                        val bottomShape = if (eInkMode) {
                            RectangleShape
                        } else {
                            RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
                        }

                        Column(modifier = Modifier.fillMaxWidth()) {
                            if (eInkMode) {
                                LaPlaceDivider()
                            }
                            Surface(
                                shape = bottomShape,
                                color = barContainerColor,
                                contentColor = tokens.textPrimary,
                                tonalElevation = 0.dp,
                                shadowElevation = 0.dp,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .navigationBarsPadding()
                                        .padding(start = 8.dp, end = 8.dp, top = 4.dp, bottom = 8.dp)
                                ) {
                                    ReaderProgressScrubber(
                                        progress = overallBookProgress,
                                        stepNoun = if (isFixed) "页" else "章",
                                        onSeek = { frac ->
                                            val origin = currentLocationSnapshot()
                                            jumpBackLocation = origin
                                            when (book?.format) {
                                                BookFormat.PDF -> {
                                                    val target = (frac * max(1, pdfTotalPages - 1)).roundToInt().coerceIn(0, max(0, pdfTotalPages - 1))
                                                    pdfCurrentPage = target
                                                    pdfNavToken++
                                                    overallBookProgress = frac
                                                }
                                                BookFormat.CBZ -> {
                                                    val total = max(1, pb?.comicImageEntries?.size ?: 1)
                                                    comicCurrentPage = (frac * max(1, total - 1)).roundToInt().coerceIn(0, max(0, total - 1))
                                                    overallBookProgress = frac
                                                }
                                                else -> {
                                                    val loc = BookPaginationEngine.locationForBookProgress(frac, pb?.chapterLengths.orEmpty())
                                                    jumpToChapter(loc.chapterIndex, loc.characterOffset, recordJumpBack = false)
                                                }
                                            }
                                        },
                                        onPrevious = {
                                            if (isFixed) {
                                                navigateAnyPage(-1)
                                            } else if (currentChapterIndex > 0) {
                                                jumpToChapter(currentChapterIndex - 1, 0)
                                            }
                                        },
                                        onNext = {
                                            if (isFixed) {
                                                navigateAnyPage(+1)
                                            } else if (pb != null && currentChapterIndex < pb.chapters.lastIndex) {
                                                jumpToChapter(currentChapterIndex + 1, 0)
                                            }
                                        },
                                        onDraggingFractionChanged = { draggingProgressFraction = it }
                                    )

                                    // 5 thumb-zone icon + 2-char actions (all >= 48dp tap targets)
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(64.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        ReaderBottomAction(
                                            icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
                                            label = "目录",
                                            onClick = {
                                                tocDrawerInitialTab = ReaderTocTab.TOC
                                                chromeVisible = false
                                                showTocDrawer = true
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                        ReaderBottomAction(
                                            icon = Icons.Rounded.TextFields,
                                            label = "排版",
                                            onClick = {
                                                chromeVisible = false
                                                showStyleSheet = true
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                        ReaderBottomAction(
                                            icon = if (activeTheme.isDark) Icons.Rounded.LightMode else Icons.Rounded.DarkMode,
                                            label = if (activeTheme.isDark) "日间" else "夜间",
                                            onClick = ::toggleNightDayTheme,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ReaderBottomAction(
                                            icon = Icons.Rounded.Headphones,
                                            label = "朗读",
                                            active = ttsUiState.isActive,
                                            onClick = ::startOrToggleTTS,
                                            modifier = Modifier.weight(1f)
                                        )
                                        ReaderBottomAction(
                                            icon = Icons.Rounded.AutoAwesome,
                                            label = "AI",
                                            onClick = {
                                                val currentBook = book ?: return@ReaderBottomAction
                                                chromeVisible = false
                                                delegates.ai.openAIAssistant(
                                                    book = currentBook,
                                                    parsedBook = parsedBook,
                                                    chapterIndex = currentChapterIndex,
                                                    chapterTitle = currentTitleLabel,
                                                    readingPercentage = overallBookProgress,
                                                    prefillPrompt = null
                                                )
                                            },
                                            modifier = Modifier.weight(1f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // 5. ANCHOR-POSITIONED SELECTION CONTEXT BAR
                val sel = activeSelection
                if (sel != null) {
                    val canvasOffsetInContainer = Offset(
                        x = canvasOriginInWindow.x - rootOriginInWindow.x,
                        y = canvasOriginInWindow.y - rootOriginInWindow.y
                    )
                    SelectionContextBar(
                        selection = sel,
                        canvasOriginInRoot = canvasOffsetInContainer,
                        defaultNoteType = readingSettings.annotationType,
                        defaultColorHex = readingSettings.annotationColorHex,
                        translationState = excerptTranslationState,
                        onSaveAnnotation = { payload ->
                            val locStr = BookLocation(
                                chapterIndex = payload.chapterIndex,
                                characterOffset = payload.startOffsetInChapter,
                                endCharacterOffset = payload.endOffsetInChapter
                            ).encodedString()
                            delegates.preferences.onDefaultAnnotationStyleChanged(payload.type, payload.colorHex)

                            if (payload.existingNoteId != null) {
                                val updated = (notes.firstOrNull { it.id == payload.existingNoteId } ?: BookNote(
                                    id = payload.existingNoteId,
                                    bookId = bookId,
                                    content = payload.content,
                                    location = locStr,
                                    chapter = payload.chapterTitle
                                )).copy(
                                    type = payload.type,
                                    colorHex = payload.colorHex,
                                    readerNote = payload.readerNote,
                                    updateTime = System.currentTimeMillis()
                                )
                                notes = notes.map { if (it.id == updated.id) updated else it }
                                activeSelection = sel.copy(existingNote = updated)
                                scope.launch(Dispatchers.IO) { delegates.bookData.updateNote(updated) }
                                localToast.success("已更新")
                            } else {
                                val tempId = -System.currentTimeMillis()
                                val newNote = BookNote(
                                    id = tempId,
                                    bookId = bookId,
                                    content = payload.content,
                                    location = locStr,
                                    chapter = payload.chapterTitle,
                                    type = payload.type,
                                    colorHex = payload.colorHex,
                                    readerNote = payload.readerNote
                                )
                                notes = notes + newNote
                                activeSelection = sel.copy(existingNoteId = tempId, existingNote = newNote)
                                scope.launch(Dispatchers.IO) {
                                    val savedId = delegates.bookData.saveNote(newNote.copy(id = 0L))
                                    if (savedId > 0L) {
                                        withContext(Dispatchers.Main) {
                                            notes = notes.map { if (it.id == tempId) it.copy(id = savedId) else it }
                                            if (activeSelection?.existingNoteId == tempId) {
                                                activeSelection = activeSelection?.copy(
                                                    existingNoteId = savedId,
                                                    existingNote = newNote.copy(id = savedId)
                                                )
                                            }
                                        }
                                    }
                                }
                                localToast.success("已保存")
                            }
                        },
                        onDeleteNote = { noteId ->
                            notes = notes.filterNot { it.id == noteId }
                            activeSelection = null
                            excerptTranslationState = null
                            scope.launch(Dispatchers.IO) { delegates.bookData.deleteNote(noteId) }
                            localToast.info("已删除")
                        },
                        onTranslate = {
                            scope.launch {
                                excerptTranslationState = ExcerptTranslationUiState(isLoading = true)
                                val res = delegates.translation.translateExcerpt(
                                    text = sel.selectedText,
                                    from = translationSettings.config.selectionFromLanguage,
                                    to = translationSettings.config.selectionToLanguage
                                )
                                excerptTranslationState = res.fold(
                                    onSuccess = { ExcerptTranslationUiState(translatedText = it) },
                                    onFailure = { ExcerptTranslationUiState(errorMessage = it.message ?: "翻译失败") }
                                )
                            }
                        },
                        onDismissTranslation = { excerptTranslationState = null },
                        onReadAloud = {
                            val pb = parsedBook ?: return@SelectionContextBar
                            val sentences = pb.sentences(sel.chapterIndex, sel.startOffsetInChapter)
                            if (sentences.isNotEmpty()) {
                                delegates.tts.startNarration(
                                    bookId = bookId,
                                    bookTitle = book?.title.orEmpty(),
                                    sentences = sentences,
                                    startIndex = 0
                                )
                                showTTSBar = true
                                activeSelection = null
                            }
                        },
                        onAskAI = {
                            val currentBook = book ?: return@SelectionContextBar
                            delegates.ai.openAIAssistant(
                                book = currentBook,
                                parsedBook = parsedBook,
                                chapterIndex = sel.chapterIndex,
                                chapterTitle = sel.chapterTitle,
                                readingPercentage = overallBookProgress,
                                prefillPrompt = "请结合《${currentBook.title}》上下文，帮我解读以下段落：\n\n「${sel.selectedText}」"
                            )
                            activeSelection = null
                        },
                        onShareExcerpt = {
                            activeSharePayload = ShareExcerptPayload(
                                excerpt = sel.selectedText,
                                bookTitle = book?.title.orEmpty(),
                                author = book?.author.orEmpty(),
                                chapter = sel.chapterTitle,
                                readerNote = sel.existingNote?.readerNote
                            )
                            activeSelection = null
                        },
                        onCopy = {
                            clipboard.setText(AnnotatedString(sel.selectedText))
                            localToast.success("已复制")
                            activeSelection = null
                        },
                        onCopyTranslatedText = { translated ->
                            clipboard.setText(AnnotatedString(translated))
                            localToast.success("已复制")
                        },
                        onSearchSelection = {
                            val query = sel.selectedText.replace('\n', ' ').trim().take(32)
                            activeSelection = null
                            excerptTranslationState = null
                            showSearchSheet = true
                            runInBookSearch(query)
                        },
                        onExpandToSentence = {
                            val model = chapterRenderModel ?: return@SelectionContextBar
                            val full = model.plainText
                            val delims = setOf('。', '！', '？', '\n', '.', '!', '?')
                            var s = sel.startOffsetInChapter.coerceIn(0, full.length)
                            while (s > 0 && !delims.contains(full[s - 1])) s--
                            var e = sel.endOffsetInChapter.coerceIn(s, full.length)
                            while (e < full.length && !delims.contains(full[e - 1])) e++
                            val text = full.substring(s, e).trim()
                            if (text.isNotEmpty()) {
                                activeSelection = sel.copy(
                                    startOffsetInChapter = s,
                                    endOffsetInChapter = e,
                                    selectedText = text
                                )
                            }
                        },
                        onExpandToParagraph = {
                            val model = chapterRenderModel ?: return@SelectionContextBar
                            val para = model.paragraphs.firstOrNull { p ->
                                sel.startOffsetInChapter in p.charStart..p.charEnd
                            } ?: return@SelectionContextBar
                            val text = para.text.trim()
                            if (text.isNotEmpty()) {
                                activeSelection = sel.copy(
                                    startOffsetInChapter = para.charStart,
                                    endOffsetInChapter = para.charEnd,
                                    selectedText = text
                                )
                            }
                        },
                        onDismiss = {
                            activeSelection = null
                            excerptTranslationState = null
                        }
                    )
                }

                // 6. COMPACT FLOATING TTS PILL CAPSULE
                AnimatedVisibility(
                    visible = (showTTSBar || ttsUiState.isActive) &&
                        activeSelection == null &&
                        !chromeVisible &&
                        !showStyleSheet &&
                        !showTocDrawer,
                    enter = if (eInkMode) fadeIn(snap()) else fadeIn(tween(180)) + slideInVertically(tween(220)) { it / 2 },
                    exit = if (eInkMode) fadeOut(snap()) else fadeOut(tween(150)) + slideOutVertically(tween(180)) { it / 2 },
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = LaPlaceSpacing.lg, vertical = 20.dp)
                ) {
                    TTSFloatingBar(
                        state = ttsUiState,
                        chapterTitle = currentTitleLabel,
                        onTogglePlayPause = { delegates.tts.togglePlayPause() },
                        onPreviousSentence = { delegates.tts.previousSentence() },
                        onNextSentence = { delegates.tts.nextSentence() },
                        onRateChanged = { delegates.tts.setRate(it) },
                        onSleepTimerSelected = { delegates.tts.setSleepTimerMinutes(it) },
                        onVoiceSelected = { voiceId ->
                            selectedTTSVoiceId = voiceId
                            delegates.tts.selectVoice(voiceId)
                        },
                        onClose = {
                            delegates.tts.stop()
                            showTTSBar = false
                        }
                    )
                }

                // 7. FULL-HEIGHT 84% WIDTH SLIDING SIDE TOC DRAWER
                ReaderTocDrawer(
                    visible = showTocDrawer,
                    book = book,
                    storagePaths = storagePaths,
                    initialTab = tocDrawerInitialTab,
                    tocItems = effectiveToc,
                    currentChapterIndex = when (book?.format) {
                        BookFormat.PDF -> pdfCurrentPage
                        BookFormat.CBZ -> comicCurrentPage
                        else -> currentChapterIndex
                    },
                    bookmarks = bookmarks,
                    annotations = annotations,
                    onSelectTocItem = { item ->
                        val origin = currentLocationSnapshot()
                        jumpBackLocation = origin
                        chromeVisible = false
                        when (book?.format) {
                            BookFormat.PDF -> {
                                pdfCurrentPage = (item.pageIndex ?: item.chapterIndex).coerceIn(0, max(0, pdfTotalPages - 1))
                                pdfNavToken++
                                overallBookProgress = if (pdfTotalPages > 1) pdfCurrentPage.toDouble() / (pdfTotalPages - 1).toDouble() else 1.0
                            }
                            BookFormat.CBZ -> {
                                val total = max(1, parsedBook?.comicImageEntries?.size ?: 1)
                                comicCurrentPage = (item.pageIndex ?: item.chapterIndex).coerceIn(0, total - 1)
                                overallBookProgress = if (total > 1) comicCurrentPage.toDouble() / (total - 1).toDouble() else 1.0
                            }
                            else -> jumpToChapter(item.chapterIndex, 0, recordJumpBack = false)
                        }
                        localToast.show(
                            text = "已跳转",
                            actionLabel = "撤销",
                            onAction = {
                                restoreLocation(origin)
                                jumpBackLocation = null
                            }
                        )
                    },
                    onSelectBookmark = ::jumpToNoteLocation,
                    onDeleteBookmark = { bm ->
                        notes = notes.filterNot { it.id == bm.id }
                        scope.launch(Dispatchers.IO) { delegates.bookData.deleteNote(bm.id) }
                        localToast.info("已删除书签")
                    },
                    onSelectAnnotation = ::jumpToNoteLocation,
                    onDismiss = { showTocDrawer = false }
                )

                // 8. LOCAL TOAST / SNACKBAR HOST
                LaPlaceToastHost(
                    controller = localToast,
                    alignment = Alignment.BottomCenter,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(bottom = if (menuVisible) 136.dp else 16.dp)
                )
            }

            // 9. MODAL SHEETS & DIALOGS

            // Half-height Live Style Sheet (transparent scrim so page stays visible!)
            if (showStyleSheet) {
                ReaderStyleSheet(
                    style = bookStyle,
                    activeTheme = activeTheme,
                    themes = localThemes,
                    readingInfo = readingInfo,
                    bookFormat = book?.format ?: BookFormat.EPUB,
                    eInkMode = eInkMode,
                    oledTrueDark = oledMode,
                    brightnessValue = customBrightness,
                    followSystemBrightness = followSystemBrightness,
                    onBrightnessChanged = { next ->
                        followSystemBrightness = false
                        customBrightness = next.coerceIn(0.05f, 1f)
                    },
                    onToggleSystemBrightness = {
                        followSystemBrightness = !followSystemBrightness
                    },
                    pdfDisplayMode = pdfDisplayMode,
                    pdfDarkInvert = pdfDarkInvert,
                    onPdfDisplayModeChanged = { pdfDisplayMode = it },
                    onPdfDarkInvertChanged = { pdfDarkInvert = it },
                    comicSpreadMode = comicSpreadMode,
                    comicMangaRtl = comicMangaRtl,
                    onComicSpreadModeChanged = { comicSpreadMode = it },
                    onComicMangaRtlChanged = { comicMangaRtl = it },
                    storagePaths = storagePaths,
                    embeddedFonts = parsedBook?.embeddedFontFiles.orEmpty(),
                    onStyleChanged = { next ->
                        bookStyle = next
                        delegates.preferences.onBookStyleChanged(next)
                    },
                    onSelectTheme = ::selectTheme,
                    onCreateTheme = { newTheme ->
                        scope.launch {
                            val id = withContext(Dispatchers.IO) { delegates.bookData.createTheme(newTheme) }
                            val resolved = newTheme.copy(
                                id = if (id > 0L) id else (localThemes.maxOfOrNull { it.id } ?: 5L) + 1L
                            )
                            localThemes = localThemes + resolved
                            selectTheme(resolved)
                        }
                    },
                    onUpdateTheme = { edited ->
                        localThemes = localThemes.map { if (it.id == edited.id) edited else it }
                        scope.launch(Dispatchers.IO) { delegates.bookData.updateTheme(edited) }
                    },
                    onDeleteTheme = { removed ->
                        if (localThemes.size <= 1) return@ReaderStyleSheet
                        localThemes = localThemes.filterNot { it.id == removed.id }
                        if (activeThemeId == removed.id) {
                            selectTheme(localThemes.first())
                        }
                        scope.launch(Dispatchers.IO) { delegates.bookData.deleteTheme(removed.id) }
                    },
                    onReadingInfoChanged = { nextInfo ->
                        readingInfo = nextInfo
                        delegates.preferences.onReadingInfoChanged(nextInfo)
                    },
                    onResetDefaults = {
                        val defStyle = BookStyle()
                        val defInfo = ReadingInfoConfig()
                        bookStyle = defStyle
                        readingInfo = defInfo
                        delegates.preferences.onBookStyleChanged(defStyle)
                        delegates.preferences.onReadingInfoChanged(defInfo)
                        delegates.preferences.onResetStyleToDefaults()
                    },
                    onDismiss = { showStyleSheet = false }
                )
            }

            // In-Book Search Modal Sheet
            if (showSearchSheet) {
                ReaderInBookSearchSheet(
                    query = searchQuery,
                    results = searchResults,
                    isSearching = isSearching,
                    onQueryChanged = ::runInBookSearch,
                    onSelectHit = { hit ->
                        val origin = currentLocationSnapshot()
                        jumpBackLocation = origin
                        chromeVisible = false
                        activeSearchHighlightRange = hit.characterOffset until (hit.characterOffset + hit.matchLength)
                        when (book?.format) {
                            BookFormat.PDF -> {
                                pdfCurrentPage = (hit.pageIndex ?: hit.chapterIndex).coerceIn(0, max(0, pdfTotalPages - 1))
                                pdfNavToken++
                            }
                            else -> jumpToChapter(hit.chapterIndex, hit.characterOffset, recordJumpBack = false)
                        }
                        localToast.show(
                            text = "已定位",
                            actionLabel = "撤销",
                            onAction = {
                                restoreLocation(origin)
                                jumpBackLocation = null
                            }
                        )
                    },
                    onDismiss = { showSearchSheet = false }
                )
            }

            // Translation Display Mode Radio Dialog
            if (showTranslationModeDialog) {
                LaPlaceRadioDialog(
                    title = "全文翻译",
                    options = TranslationDisplayMode.entries,
                    selected = translationMode,
                    labelOf = { it.displayName },
                    onSelect = { mode ->
                        translationMode = mode
                        delegates.preferences.onTranslationDisplayModeChanged(bookId, mode)
                    },
                    onDismiss = { showTranslationModeDialog = false }
                )
            }

            // PDF Display Mode Radio Dialog
            if (showPdfModeDialog) {
                LaPlaceRadioDialog(
                    title = "PDF 版式",
                    options = PdfDisplayMode.entries,
                    selected = pdfDisplayMode,
                    labelOf = { it.displayName },
                    onSelect = { pdfDisplayMode = it },
                    onDismiss = { showPdfModeDialog = false }
                )
            }

            // Book Info Modal Sheet (from Overflow 「书籍详情」)
            if (showBookInfoSheet && book != null) {
                val activeBook = book!!
                LaPlaceModalSheet(
                    onDismissRequest = { showBookInfoSheet = false },
                    title = "书籍详情"
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        BookCoverThumbnail(
                            book = activeBook,
                            storage = storagePaths,
                            aspectRatio = 0.70f,
                            showFormatBadge = false,
                            modifier = Modifier.width(64.dp)
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = activeBook.title,
                                style = MaterialTheme.typography.titleMedium,
                                color = tokens.textPrimary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (activeBook.author.isNotBlank()) {
                                Text(
                                    text = activeBook.author,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = tokens.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    LaPlaceListRow(
                        title = "格式",
                        trailing = { Text(activeBook.format.displayName, style = MaterialTheme.typography.bodyMedium) }
                    )
                    if (activeBook.fileSize > 0L) {
                        LaPlaceListRow(
                            title = "大小",
                            trailing = {
                                Text(
                                    formatFileSize(activeBook.fileSize),
                                    style = MaterialTheme.typography.bodyMedium.tabular()
                                )
                            }
                        )
                    }
                    LaPlaceListRow(
                        title = "阅读进度",
                        trailing = {
                            Text(
                                formatProgressPercent(overallBookProgress, decimals = 1),
                                style = MaterialTheme.typography.bodyMedium.tabular()
                            )
                        }
                    )
                    LaPlaceListRow(
                        title = "笔记",
                        trailing = {
                            Text(
                                "${annotations.size}",
                                style = MaterialTheme.typography.bodyMedium.tabular()
                            )
                        }
                    )
                }
            }

            // Footnote Popup
            activeFootnote?.let { fn ->
                FootnotePopupDialog(
                    footnote = fn,
                    onDismiss = { activeFootnote = null }
                )
            }

            // Full-Screen Darkroom Image Lightbox
            activeLightboxImage?.let { img ->
                ImageLightboxDialog(
                    item = img,
                    onDismiss = { activeLightboxImage = null }
                )
            }

            // Excerpt Share Studio Sheet
            activeSharePayload?.let { payload ->
                ExcerptShareStudioSheet(
                    payload = payload,
                    initialTemplate = readingSettings.excerptShareTemplate,
                    initialColorIndex = readingSettings.excerptShareColorIndex,
                    onDismiss = { activeSharePayload = null }
                )
            }

            // Quick Jump Dialog
            if (showJumpDialog) {
                JumpToPageOrChapterDialog(
                    isFixedLayout = book?.format?.isFixedLayout == true,
                    maxCount = when (book?.format) {
                        BookFormat.PDF -> pdfTotalPages
                        BookFormat.CBZ -> max(1, parsedBook?.comicImageEntries?.size ?: 1)
                        else -> max(1, parsedBook?.chapters?.size ?: 1)
                    },
                    onJump = { oneBased ->
                        val origin = currentLocationSnapshot()
                        jumpBackLocation = origin
                        showJumpDialog = false
                        chromeVisible = false
                        when (book?.format) {
                            BookFormat.PDF -> {
                                pdfCurrentPage = (oneBased - 1).coerceIn(0, max(0, pdfTotalPages - 1))
                                pdfNavToken++
                                overallBookProgress = if (pdfTotalPages > 1) pdfCurrentPage.toDouble() / (pdfTotalPages - 1).toDouble() else 1.0
                            }
                            BookFormat.CBZ -> {
                                val total = max(1, parsedBook?.comicImageEntries?.size ?: 1)
                                comicCurrentPage = (oneBased - 1).coerceIn(0, total - 1)
                                overallBookProgress = if (total > 1) comicCurrentPage.toDouble() / (total - 1).toDouble() else 1.0
                            }
                            else -> jumpToChapter(oneBased - 1, 0, recordJumpBack = false)
                        }
                        localToast.show(
                            text = "已跳转",
                            actionLabel = "撤销",
                            onAction = {
                                restoreLocation(origin)
                                jumpBackLocation = null
                            }
                        )
                    },
                    onDismiss = { showJumpDialog = false }
                )
            }
        }
    }
}

// MARK: - Bottom Menu Thumb-Zone Action Button

@Composable
private fun ReaderBottomAction(
    icon: ImageVector,
    label: String,
    active: Boolean = false,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val tint = if (active) tokens.accent else tokens.textSecondary
    Column(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = tint,
            modifier = Modifier.size(24.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = tint,
            maxLines = 1
        )
    }
}

// MARK: - Faint 11sp Edge Reading Info Strip (Header & Footer)

@Composable
private fun EdgeReadingInfoStrip(
    left: String,
    center: String,
    right: String,
    inkColor: Color,
    isEInk: Boolean,
    horizontalPaddingDp: Float,
    heightDp: Float
) {
    val mutedColor = if (isEInk) Color(0xFF555555) else inkColor.copy(alpha = 0.42f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(heightDp.dp)
            .padding(horizontal = horizontalPaddingDp.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = left,
            fontSize = 11.sp,
            color = mutedColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Start,
            style = MaterialTheme.typography.labelSmall.tabular(),
            modifier = Modifier.weight(1f)
        )
        if (center.isNotBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = center,
                fontSize = 11.sp,
                color = mutedColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
                style = MaterialTheme.typography.labelSmall.tabular(),
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = right,
            fontSize = 11.sp,
            color = mutedColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.End,
            style = MaterialTheme.typography.labelSmall.tabular(),
            modifier = Modifier.weight(if (center.isNotBlank()) 1f else 0.7f)
        )
    }
}

@Composable
private fun JumpToPageOrChapterDialog(
    isFixedLayout: Boolean,
    maxCount: Int,
    onJump: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    var input by remember { mutableStateOf("") }
    val dialogShape = RoundedCornerShape(LaPlaceRadius.Sheet)
    val containerColor = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = if (tokens.isEInk) {
            Modifier.border(1.25.dp, tokens.hairline, dialogShape)
        } else {
            Modifier
        },
        shape = dialogShape,
        containerColor = containerColor,
        titleContentColor = tokens.textPrimary,
        textContentColor = tokens.textPrimary,
        tonalElevation = 0.dp,
        title = {
            Text(
                text = if (isFixedLayout) "跳转页码" else "跳转章节",
                style = MaterialTheme.typography.headlineSmall
            )
        },
        text = {
            OutlinedTextField(
                value = input,
                onValueChange = { raw -> input = raw.filter { it.isDigit() } },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                placeholder = { Text("1 – $maxCount") },
                shape = RoundedCornerShape(LaPlaceRadius.Control),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    val num = input.toIntOrNull()
                    if (num != null) onJump(num.coerceIn(1, maxCount))
                },
                enabled = input.toIntOrNull() != null
            ) {
                Text("跳转", color = tokens.accent)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消", color = tokens.textSecondary)
            }
        }
    )
}

private fun readAndroidBatteryLabel(context: Context): String {
    return runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        val level = intent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = intent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val status = intent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        if (level < 0 || scale <= 0) return@runCatching ""
        val pct = ((level.toFloat() / scale.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        if (charging) "⚡$pct%" else "$pct%"
    }.getOrDefault("")
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
