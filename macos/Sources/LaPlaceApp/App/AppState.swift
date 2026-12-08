import AppKit
import Foundation
import LaPlaceCore
import LaPlaceEngine
import LaPlaceServices
import Observation
import LaPlaceUI
import SwiftUI

/// Payload for inline single-window Reader sessions.
public struct ReaderWindowPayload: Codable, Hashable, Sendable {
    public var bookId: Int64
    public var initialLocation: BookLocation?

    public init(bookId: Int64, initialLocation: BookLocation? = nil) {
        self.bookId = bookId
        self.initialLocation = initialLocation
    }
}

/// Top-level navigation sections in `MainWindowView`'s single-window sidebar.
public enum MainSidebarSection: String, CaseIterable, Identifiable, Hashable, Sendable {
    case bookshelf
    case notes
    case statistics
    case ai
    case search
    case settings

    public var id: String { rawValue }

    public var systemImage: String {
        switch self {
        case .bookshelf: return "books.vertical"
        case .notes: return "highlighter"
        case .statistics: return "chart.bar.xaxis"
        case .ai: return "sparkles"
        case .search: return "magnifyingglass"
        case .settings: return "gearshape"
        }
    }

    public var title: String {
        switch self {
        case .bookshelf: return "书架"
        case .notes: return "笔记"
        case .statistics: return "统计"
        case .ai: return "AI 助手"
        case .search: return "搜索"
        case .settings: return "设置"
        }
    }
}

public struct SyncConflictPrompt: Identifiable, Sendable {
    public let id = UUID()
    public let localModified: Date
    public let remoteModified: Date
}

/// Central `@Observable` `@MainActor` application state container for LaPlace Reader.
/// Owns initialized Core persistence, preferences, repositories, Engine router, Services, and live UI models.
@Observable
@MainActor
public final class AppState {
    public static let shared = AppState()

    // MARK: - Core & Persistence

    public let storage: AppStoragePaths
    public let database: DatabaseManager
    public let keychain: KeychainStore

    // MARK: - Domain-Split Preference Stores

    public let appearance: AppearancePreferences
    public let reading: ReadingPreferences
    public let syncPrefs: SyncPreferences
    public let aiPrefs: AIPreferences
    public let ttsPrefs: TTSPreferences
    public let translationPrefs: TranslationPreferences
    public let networkPrefs: NetworkPreferences
    public let dashboardPrefs: DashboardPreferences

    // MARK: - Typed Repositories

    public let bookRepo: BookRepository
    public let noteRepo: NoteRepository
    public let readingTimeRepo: ReadingTimeRepository
    public let groupRepo: GroupRepository
    public let tagRepo: TagRepository
    public let themeRepo: ThemeRepository
    public let aiConversationRepo: AIConversationRepository

    // MARK: - Engine & Services

    public let networkFactory: NetworkSessionFactory
    public let engineRouter: BookEngineRouter
    public let aiClient: AIProtocolClient
    public let aiModelDiscovery: AIModelDiscoveryService
    public let aiAgentRunner: AIAgentRunner
    public let syncCoordinator: SyncCoordinator
    public let ttsCoordinator: TTSCoordinator
    public let translationService: TranslationService
    public let searchEngineService: SearchEngineService
    public let bookImportService: BookImportService
    public let notesExportImportService: NotesExportImportService
    public let libraryBackupService: LibraryBackupService

    // MARK: - Live Observable Library & UI State

    public var books: [Book] = []
    public var groups: [BookGroup] = []
    public var tags: [BookTag] = []
    public var bookTagsMap: [Int64: [BookTag]] = [:]
    public var themes: [ReadTheme] = ReadTheme.defaultThemes
    public var noteCountsByBook: [Int64: Int] = [:]
    public var readingSecondsByBook: [Int64: Int] = [:]
    public var bookSyncStatuses: [Int64: BookSyncStatus] = [:]
    public var syncSnapshot: SyncStateSnapshot = SyncStateSnapshot()

    public var coverCacheBuster: Int = 0
    public var isBootstrapped: Bool = false

    // Navigation & Filtering State
    public var selectedSidebarSection: MainSidebarSection = .bookshelf
    public var selectedSettingsPane: SettingsPaneKind = .appearance
    /// Non-nil when a book is open inline inside the single main window.
    public var activeReaderPayload: ReaderWindowPayload? = nil
    public var activeGroupId: Int64 = 0
    public var readingStatusFilter: ReadingStatusFilter = .all
    public var selectedTagFilterIds: Set<Int64> = []
    public var filterUntaggedOnly: Bool = false
    public var isBookshelfMultiSelect: Bool = false
    public var selectedBookshelfIds: Set<Int64> = []

    // MenuBar & Global Triggers
    public var focusedSearchTrigger: Int = 0
    public var aiPanelToggleTrigger: Int = 0
    public var newFolderTrigger: Int = 0
    public var sidebarToggleTrigger: Int = 0
    public var pendingImportURLs: [URL] = []
    public var showImportDialog: Bool = false
    public var pendingSyncConflict: SyncConflictPrompt? = nil
    /// ⌘K Spotlight-style command palette (floating over any section).
    public var showSearchPalette: Bool = false
    /// True while files are dragged over the main window (drives drop-zone highlights).
    public var isFileDropTargeted: Bool = false

    public let toast = ToastManager()

    @ObservationIgnored
    public var didApplyLaunchArguments: Bool = false

    @ObservationIgnored
    private var autoSyncDebounceTask: Task<Void, Never>?

    @ObservationIgnored
    private var lastAutoSyncFinishedAt: Date?

    @ObservationIgnored
    private var resignActiveObserver: NSObjectProtocol?

    // MARK: - Init

    public init(
        storage: AppStoragePaths = .shared,
        keychain: KeychainStore = .shared,
        defaults: UserDefaults = .standard
    ) {
        self.storage = storage
        self.keychain = keychain

        let appearance = AppearancePreferences(defaults: defaults)
        let reading = ReadingPreferences(defaults: defaults)
        let syncPrefs = SyncPreferences(defaults: defaults)
        let aiPrefs = AIPreferences(defaults: defaults)
        let ttsPrefs = TTSPreferences(defaults: defaults)
        let translationPrefs = TranslationPreferences(defaults: defaults)
        let networkPrefs = NetworkPreferences(defaults: defaults)
        let dashboardPrefs = DashboardPreferences(defaults: defaults)

        self.database = DatabaseManager.makeDefault(storage: storage, baselineStore: syncPrefs)

        self.appearance = appearance
        self.reading = reading
        self.syncPrefs = syncPrefs
        self.aiPrefs = aiPrefs
        self.ttsPrefs = ttsPrefs
        self.translationPrefs = translationPrefs
        self.networkPrefs = networkPrefs
        self.dashboardPrefs = dashboardPrefs
        self.syncSnapshot = SyncStateSnapshot(lastSyncTime: syncPrefs.lastSyncDate)

        self.bookRepo = BookRepository(db: database)
        self.noteRepo = NoteRepository(db: database)
        self.readingTimeRepo = ReadingTimeRepository(db: database)
        self.groupRepo = GroupRepository(db: database)
        self.tagRepo = TagRepository(db: database)
        self.themeRepo = ThemeRepository(db: database)
        self.aiConversationRepo = AIConversationRepository(db: database)

        let netConfig = Self.makeNetworkClientConfig(from: networkPrefs, storage: storage)
        let networkFactory = NetworkSessionFactory(config: netConfig)
        self.networkFactory = networkFactory
        self.engineRouter = BookEngineRouter()

        let rateLimiter = AIRateLimiter(maxRequestsPerMinute: aiPrefs.rpmLimit)
        let keyRotator = AIKeyRotator(keychain: keychain)
        let aiClient = AIProtocolClient(
            sessionFactory: networkFactory,
            rateLimiter: rateLimiter,
            keyRotator: keyRotator
        )
        self.aiClient = aiClient
        self.aiModelDiscovery = AIModelDiscoveryService(sessionFactory: networkFactory, keyRotator: keyRotator)
        self.aiAgentRunner = AIAgentRunner(
            client: aiClient,
            database: database,
            storage: storage,
            chapterSplitRule: reading.activeChapterSplitRule
        )
        self.syncCoordinator = SyncCoordinator(
            database: database,
            storage: storage,
            keychain: keychain,
            sessionFactory: networkFactory,
            lastSyncTime: syncPrefs.lastSyncDate,
            baselineStore: syncPrefs
        )
        self.ttsCoordinator = TTSCoordinator(
            sessionFactory: networkFactory,
            keychain: keychain,
            enableRemoteMediaCommands: true
        )
        self.translationService = TranslationService(
            sessionFactory: networkFactory,
            aiClient: aiClient,
            keychain: keychain
        )
        self.searchEngineService = SearchEngineService()
        self.bookImportService = BookImportService(
            database: database,
            storage: storage,
            engineRouter: engineRouter
        )
        self.notesExportImportService = NotesExportImportService()
        self.libraryBackupService = LibraryBackupService(
            database: database,
            storage: storage,
            keychain: keychain
        )
    }

    // MARK: - Computed Presentation Helpers

    public var preferredColorScheme: ColorScheme? {
        switch appearance.themeMode {
        case .system: return nil
        case .light: return .light
        case .dark: return .dark
        }
    }

    public var accentColor: Color {
        Theme.resolvedAccent(hex: appearance.accentColorHex, eInk: appearance.eInkMode)
    }

    public var activeTheme: ReadTheme {
        themes.first { $0.id == reading.activeThemeId } ?? themes.first ?? .paperLight
    }

    // MARK: - Lifecycle

    public func bootstrap() async {
        guard !isBootstrapped else { return }
        do {
            try storage.ensureDirectoriesExist()
            try await database.initialize()
            await AppLogger.shared.info("LaPlace 阅读数据库已初始化：\(storage.databaseFileURL.path)", category: "应用")
        } catch {
            await AppLogger.shared.error("启动初始化失败：\(error.localizedDescription)", category: "应用")
            showToast(error.localizedDescription, kind: .error)
        }

        await syncCoordinator.setStateObserver { [weak self] snapshot in
            Task { @MainActor in
                self?.syncSnapshot = snapshot
            }
        }
        await database.setUserMutationHandler { [weak self] in
            Task { @MainActor in
                self?.scheduleAutoSyncIfNeeded()
            }
        }
        if resignActiveObserver == nil {
            resignActiveObserver = NotificationCenter.default.addObserver(
                forName: NSApplication.willResignActiveNotification,
                object: nil,
                queue: .main
            ) { [weak self] _ in
                Task { @MainActor in
                    await self?.triggerBackgroundSyncIfNeeded()
                }
            }
        }
        applyTTSPreferences()
        await aiClient.rateLimiter.updateLimit(aiPrefs.rpmLimit)
        await refreshAll()
        isBootstrapped = true

        if syncPrefs.webDAV.enabled && syncPrefs.syncOnLaunch {
            Task {
                await triggerSync(direction: .both, trigger: .launch)
            }
        }
    }

    public func gracefulShutdown() async {
        autoSyncDebounceTask?.cancel()
        ttsCoordinator.stop()
        if syncPrefs.webDAV.enabled
            && syncPrefs.syncOnBackground
            && hasUnsyncedLocalChanges
            && !syncPrefs.webDAV.url.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && !syncSnapshot.isSyncing {
            _ = try? await syncCoordinator.sync(
                config: syncPrefs.webDAV,
                direction: .both,
                trigger: .background
            )
        }
        do {
            try await database.checkpointWAL()
            await database.close()
            await AppLogger.shared.info("应用已安全退出（WAL 检查点已提交，TTS 朗读已停止）。", category: "应用")
        } catch {
            await AppLogger.shared.warning("退出时 WAL 检查点警告：\(error.localizedDescription)", category: "应用")
            await database.close()
        }
    }

    // MARK: - Refresh Data

    public func refreshAll() async {
        await refreshBooks()
        await refreshGroups()
        await refreshTags()
        await refreshThemes()
        await refreshNoteCountsAndReadingTimes()
        await refreshSyncStatuses(checkRemote: false)
    }

    public func refreshBooks() async {
        do {
            books = try await bookRepo.fetchAll(includeDeleted: false)
        } catch {
            await AppLogger.shared.error("读取书籍列表失败：\(error.localizedDescription)", category: "数据库")
        }
    }

    public func refreshGroups() async {
        do {
            groups = try await groupRepo.fetchAll(includeDeleted: false)
        } catch {
            await AppLogger.shared.error("读取分组列表失败：\(error.localizedDescription)", category: "数据库")
        }
    }

    public func refreshTags() async {
        do {
            tags = try await tagRepo.fetchAll()
            bookTagsMap = try await tagRepo.fetchBookIdToTagsMap()
        } catch {
            await AppLogger.shared.error("读取标签列表失败：\(error.localizedDescription)", category: "数据库")
        }
    }

    public func refreshThemes() async {
        do {
            let fetched = try await themeRepo.fetchAll()
            themes = fetched.isEmpty ? ReadTheme.defaultThemes : fetched
        } catch {
            await AppLogger.shared.error("读取阅读主题失败：\(error.localizedDescription)", category: "数据库")
        }
    }

    public func refreshNoteCountsAndReadingTimes() async {
        async let noteCounts = (try? noteRepo.noteCountsByBook(includeBookmarks: false)) ?? [:]
        async let readSecs = (try? readingTimeRepo.totalSecondsByBook()) ?? [:]
        noteCountsByBook = await noteCounts
        readingSecondsByBook = await readSecs
    }

    public func refreshSyncStatuses(checkRemote: Bool = true) async {
        let cfg: WebDAVConfig? = (checkRemote && syncPrefs.webDAV.enabled) ? syncPrefs.webDAV : nil
        if let statuses = try? await syncCoordinator.syncStatus(for: books, config: cfg) {
            bookSyncStatuses = statuses
        }
    }

    // MARK: - Configuration Syncing

    public func applyNetworkConfig() {
        let config = Self.makeNetworkClientConfig(from: networkPrefs, storage: storage)
        networkFactory.updateConfig(config)
    }

    public func applyTTSPreferences() {
        let engine = ttsPrefs.selectedEngine
        var backendCfg = ttsPrefs.config(for: engine)
        if engine == .system && !ttsPrefs.systemVoiceId.isEmpty {
            backendCfg.voiceId = ttsPrefs.systemVoiceId
        }
        ttsCoordinator.configure(
            engine: engine,
            backendConfig: backendCfg,
            rate: ttsPrefs.rate,
            pitch: ttsPrefs.pitch,
            volume: ttsPrefs.volume
        )
    }

    public func applyAIRateLimit() {
        let rpm = aiPrefs.rpmLimit
        Task {
            await aiClient.rateLimiter.updateLimit(rpm)
        }
    }

    public func bumpCoverCache(for url: URL?) async {
        if let url {
            await CoverImageCache.shared.invalidate(url: url)
        } else {
            await CoverImageCache.shared.clearAll()
        }
        coverCacheBuster += 1
    }

    // MARK: - Reader, Settings & Font Commands (Single-Window)

    /// Opens a book inline inside the single main window (no separate popup window).
    public func openBook(_ bookId: Int64, location: BookLocation? = nil) {
        showSearchPalette = false
        if let book = books.first(where: { $0.id == bookId }) {
            requestOpenBook(book, location: location)
        } else {
            activeReaderPayload = ReaderWindowPayload(bookId: bookId, initialLocation: location)
        }
    }

    /// Closes the inline Reader and returns to the active library section in the same window.
    public func closeReader() {
        guard activeReaderPayload != nil else { return }
        activeReaderPayload = nil
        Task {
            await refreshBooks()
            await refreshNoteCountsAndReadingTimes()
            if hasUnsyncedLocalChanges {
                scheduleAutoSyncIfNeeded(delaySeconds: 2.0)
            }
        }
    }

    /// Switches to the inline Settings view inside the single main window.
    public func openSettings(pane: SettingsPaneKind? = nil) {
        showSearchPalette = false
        if activeReaderPayload != nil {
            closeReader()
        }
        if let pane {
            selectedSettingsPane = pane
        }
        selectedSidebarSection = .settings
    }

    /// Switches to a sidebar section inside the single main window (closing inline Reader if active).
    public func navigateToSection(_ section: MainSidebarSection) {
        showSearchPalette = false
        if activeReaderPayload != nil {
            closeReader()
        }
        selectedSidebarSection = section
    }

    public func requestOpenBook(_ book: Book, location: BookLocation? = nil) {
        showSearchPalette = false
        let resolvedURL = book.resolvedFileURL(storage: storage)
        if !FileManager.default.fileExists(atPath: resolvedURL.path) {
            if syncPrefs.webDAV.enabled {
                showToast("正在从云端按需下载《\(book.title)》…", kind: .info)
                Task {
                    do {
                        _ = try await syncCoordinator.downloadBookOnDemand(book, config: syncPrefs.webDAV)
                        await refreshSyncStatuses(checkRemote: false)
                        activeReaderPayload = ReaderWindowPayload(bookId: book.id, initialLocation: location)
                    } catch {
                        showToast(error.localizedDescription, kind: .error)
                    }
                }
                return
            } else {
                showToast(
                    "本地文件不存在：\(resolvedURL.lastPathComponent)",
                    kind: .error
                )
                return
            }
        }
        activeReaderPayload = ReaderWindowPayload(bookId: book.id, initialLocation: location)
    }

    public func adjustFontSize(delta: Double) {
        let next = min(max(reading.bookStyle.fontSize + delta, 11.0), 42.0)
        reading.bookStyle.fontSize = next
    }

    public func resetFontSize() {
        reading.bookStyle.fontSize = 18.0
    }

    // MARK: - Import & Open-With

    public func presentImportPicker() {
        let panel = NSOpenPanel()
        panel.canChooseFiles = true
        panel.canChooseDirectories = false
        panel.allowsMultipleSelection = true
        panel.message = "选择要导入的电子书（EPUB、PDF、TXT、FB2、MOBI、AZW3、CBZ）"
        if panel.runModal() == .OK {
            stageImportFiles(panel.urls)
        }
    }

    public func stageImportFiles(_ urls: [URL]) {
        let valid = urls.filter { $0.isFileURL }
        guard !valid.isEmpty else { return }
        pendingImportURLs = valid
        showImportDialog = true
    }

    /// Handles macOS Finder "Open With" file URLs and `laplace-reader://` suite deep-link URLs.
    public func handleFinderOpenURLs(_ urls: [URL]) {
        for url in urls where url.scheme?.lowercased() == "laplace-reader" {
            NSApp.activate(ignoringOtherApps: true)
            if let host = url.host?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
               let section = MainSidebarSection(rawValue: host) {
                navigateToSection(section)
            }
        }

        let supported = urls.filter { $0.isFileURL && BookFormat.from(url: $0) != nil }
        guard !supported.isEmpty else { return }

        if supported.count == 1, let singleURL = supported.first {
            Task {
                await bootstrap()
                let scoped = singleURL.startAccessingSecurityScopedResource()
                defer { if scoped { singleURL.stopAccessingSecurityScopedResource() } }
                if let md5 = try? await BookImportService.computeStreamingMD5(of: singleURL),
                   let existing = try? await bookRepo.fetchByMD5(md5, includeDeleted: false) {
                    requestOpenBook(existing, location: BookLocation.decode(from: existing.lastReadPosition))
                    return
                }
                do {
                    let imported = try await bookImportService.importBook(from: singleURL, skipIfDuplicate: true, targetGroupId: activeGroupId)
                    await refreshAll()
                    showToast(
                        "已导入《\(imported.title)》",
                        kind: .success
                    )
                    requestOpenBook(imported, location: nil)
                } catch {
                    showToast(error.localizedDescription, kind: .error)
                }
            }
        } else {
            stageImportFiles(supported)
        }
    }

    // MARK: - Sync

    /// True when local user business data has unpushed mutations relative to the last synced baseline.
    public var hasUnsyncedLocalChanges: Bool {
        let baseline = syncPrefs.loadBaseline()
        let currentKey = syncPrefs.webDAV.serverKey
        if baseline.lastSyncedServerKey != currentKey {
            return !books.isEmpty || baseline.localDataRevision > 0
        }
        return baseline.localDataRevision > baseline.lastSyncedLocalRevision
    }

    /// Marks local data as mutated after user-initiated restore operations (snapshot/ZIP restore)
    /// where `atomicReplaceDatabase` itself intentionally skips revision bumps.
    public func markLocalDataMutated() {
        _ = syncPrefs.incrementLocalDataRevision()
        scheduleAutoSyncIfNeeded()
    }

    /// Schedules a debounced automatic safe `BOTH` sync when `syncPrefs.autoSync` is enabled.
    public func scheduleAutoSyncIfNeeded(delaySeconds: Double = 2.5) {
        guard isBootstrapped,
              syncPrefs.webDAV.enabled,
              syncPrefs.autoSync,
              !syncPrefs.webDAV.url.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return
        }

        let effectiveDelay: Double
        if let lastAuto = lastAutoSyncFinishedAt,
           activeReaderPayload != nil,
           Date().timeIntervalSince(lastAuto) < 20.0 {
            effectiveDelay = max(delaySeconds, 20.0 - Date().timeIntervalSince(lastAuto))
        } else {
            effectiveDelay = delaySeconds
        }

        autoSyncDebounceTask?.cancel()
        autoSyncDebounceTask = Task { @MainActor [weak self] in
            let nanos = UInt64(max(0.2, effectiveDelay) * 1_000_000_000)
            try? await Task.sleep(nanoseconds: nanos)
            guard !Task.isCancelled, let self else { return }
            guard self.syncPrefs.webDAV.enabled, self.syncPrefs.autoSync else { return }
            if self.syncSnapshot.isSyncing {
                self.scheduleAutoSyncIfNeeded(delaySeconds: 3.0)
                return
            }
            await self.triggerSync(direction: .both, trigger: .auto)
        }
    }

    /// Triggers a safe `BOTH` sync when the app moves to background and local data has unsynced changes.
    public func triggerBackgroundSyncIfNeeded() async {
        guard isBootstrapped,
              syncPrefs.webDAV.enabled,
              syncPrefs.syncOnBackground,
              hasUnsyncedLocalChanges,
              !syncSnapshot.isSyncing,
              !syncPrefs.webDAV.url.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return
        }
        autoSyncDebounceTask?.cancel()
        await triggerSync(direction: .both, trigger: .background)
    }

    public func triggerSync(
        direction: SyncDirection = .both,
        trigger: SyncTrigger = .manual,
        passwordOverride: String? = nil
    ) async {
        guard syncPrefs.webDAV.enabled || trigger == .manual else { return }
        guard !syncPrefs.webDAV.url.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            if trigger == .manual {
                showToast(
                    "请先在「设置 → 同步与备份」中配置 WebDAV 地址。",
                    kind: .warning
                )
            }
            return
        }

        do {
            let outcome = try await syncCoordinator.sync(
                config: syncPrefs.webDAV,
                direction: direction,
                trigger: trigger,
                passwordOverride: passwordOverride
            )
            syncPrefs.lastSyncDate = outcome.completedAt
            if trigger == .auto {
                lastAutoSyncFinishedAt = outcome.completedAt
            }
            await bumpCoverCache(for: nil)
            await refreshAll()
            await refreshSyncStatuses(checkRemote: true)
            if trigger == .manual || (syncPrefs.showSyncCompletedToast && !outcome.skippedDueToFreshness) {
                let msg: String
                if outcome.skippedDueToFreshness {
                    msg = "云端已是最新状态"
                } else {
                    msg = "同步完成（上传 \(outcome.uploadedFiles)，下载 \(outcome.downloadedFiles)）"
                }
                showToast(msg, kind: .success)
            }
        } catch SyncError.conflictRequiresDecision(let local, let remote) {
            pendingSyncConflict = SyncConflictPrompt(localModified: local, remoteModified: remote)
        } catch SyncError.remoteDatabaseNotFound(let url) {
            if trigger == .manual {
                showToast(SyncError.remoteDatabaseNotFound(url: url).localizedDescription, kind: .error)
            } else {
                await syncCoordinator.clearTransientError()
                await AppLogger.shared.warning("自动同步未在云端找到数据库（HTTP 404）：\(url)", category: "同步")
            }
        } catch SyncError.emptyLocalLibraryUploadRejected {
            if trigger == .manual {
                showToast(SyncError.emptyLocalLibraryUploadRejected.localizedDescription, kind: .error)
            } else {
                await syncCoordinator.clearTransientError()
                await AppLogger.shared.info("自动同步已跳过空库上传保护。", category: "同步")
            }
        } catch SyncError.alreadySyncing {
            if trigger == .manual {
                showToast(SyncError.alreadySyncing.localizedDescription, kind: .warning)
            }
        } catch {
            if trigger == .manual {
                showToast(error.localizedDescription, kind: .error)
            }
            await AppLogger.shared.error("云同步失败：\(error.localizedDescription)", category: "同步")
        }
    }

    public func resolveSyncConflict(
        _ choice: SyncConflictChoice,
        passwordOverride: String? = nil
    ) async {
        pendingSyncConflict = nil
        do {
            let outcome = try await syncCoordinator.resolveConflict(
                choice: choice,
                config: syncPrefs.webDAV,
                passwordOverride: passwordOverride
            )
            if choice == .cancel {
                return
            }
            syncPrefs.lastSyncDate = outcome.completedAt
            await bumpCoverCache(for: nil)
            await refreshAll()
            await refreshSyncStatuses(checkRemote: true)
            let msg: String
            switch choice {
            case .mergeBoth:
                msg = "智能合并同步完成（上传 \(outcome.uploadedFiles)，下载 \(outcome.downloadedFiles)）"
            case .useLocal:
                msg = "已以本地为准上传（上传 \(outcome.uploadedFiles)）"
            case .useRemote:
                msg = "已以云端为准下载（下载 \(outcome.downloadedFiles)）"
            case .cancel:
                msg = ""
            }
            if !msg.isEmpty {
                showToast(msg, kind: .success)
            }
        } catch {
            showToast(error.localizedDescription, kind: .error)
            await AppLogger.shared.error("同步冲突处理失败：\(error.localizedDescription)", category: "同步")
        }
    }

    public func showToast(_ text: String, kind: ToastKind = .info) {
        toast.show(text, kind: kind)
    }

    // MARK: - Private

    private static func makeNetworkClientConfig(from prefs: NetworkPreferences, storage: AppStoragePaths) -> NetworkClientConfig {
        let certPaths: [String] = prefs.customCAEnabled
            ? prefs.customCACertificateFileNames.map { storage.certificatesDirectory.appendingPathComponent($0).path }
            : []
        return NetworkClientConfig(
            httpProxyEnabled: prefs.proxyEnabled,
            httpProxyHost: prefs.proxyHost,
            httpProxyPort: prefs.proxyPort,
            customCACertificatePaths: certPaths,
            customCAAllowedHosts: prefs.customCAEnabled ? prefs.customCAAllowedHosts : []
        )
    }
}
