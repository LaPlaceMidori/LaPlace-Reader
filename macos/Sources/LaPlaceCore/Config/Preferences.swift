import Foundation
import Observation

// MARK: - Helper Persistence

private enum PrefStore {
    static let prefix = "com.laplacereader.pref."

    static func key(_ name: String) -> String { prefix + name }

    static func decode<T: Decodable>(_ type: T.Type, forKey name: String, defaults: UserDefaults, fallback: T) -> T {
        guard let data = defaults.data(forKey: key(name)),
              let decoded = try? JSONDecoder().decode(T.self, from: data) else {
            return fallback
        }
        return decoded
    }

    static func encode<T: Encodable>(_ value: T, forKey name: String, defaults: UserDefaults) {
        if let data = try? JSONEncoder().encode(value) {
            defaults.set(data, forKey: key(name))
        }
    }
}

// MARK: - 1. AppearancePreferences

public enum AppThemeMode: String, Codable, CaseIterable, Hashable, Sendable {
    case system
    case light
    case dark

    public var displayName: String {
        switch self {
        case .system: return "跟随系统"
        case .light: return "浅色"
        case .dark: return "深色"
        }
    }
}

public enum BookshelfViewMode: String, Codable, CaseIterable, Hashable, Sendable {
    case grid
    case list

    public var displayName: String {
        switch self {
        case .grid: return "网格"
        case .list: return "列表"
        }
    }
}

@Observable
public final class AppearancePreferences {
    private let defaults: UserDefaults

    public var themeMode: AppThemeMode {
        didSet { defaults.set(themeMode.rawValue, forKey: PrefStore.key("appearance.themeMode")) }
    }
    public var accentColorHex: String {
        didSet { defaults.set(accentColorHex, forKey: PrefStore.key("appearance.accentColorHex")) }
    }
    public var oledTrueDark: Bool {
        didSet { defaults.set(oledTrueDark, forKey: PrefStore.key("appearance.oledTrueDark")) }
    }
    public var eInkMode: Bool {
        didSet { defaults.set(eInkMode, forKey: PrefStore.key("appearance.eInkMode")) }
    }
    public var bookCoverWidth: Double {
        didSet { defaults.set(bookCoverWidth, forKey: PrefStore.key("appearance.bookCoverWidth")) }
    }
    public var bookshelfFolderStyle: BookshelfFolderStyle {
        didSet { defaults.set(bookshelfFolderStyle.rawValue, forKey: PrefStore.key("appearance.bookshelfFolderStyle")) }
    }
    public var bookshelfViewMode: BookshelfViewMode {
        didSet { defaults.set(bookshelfViewMode.rawValue, forKey: PrefStore.key("appearance.bookshelfViewMode")) }
    }
    public var showBookTitleOnDefaultCover: Bool {
        didSet { defaults.set(showBookTitleOnDefaultCover, forKey: PrefStore.key("appearance.showBookTitleOnDefaultCover")) }
    }
    public var showAuthorOnDefaultCover: Bool {
        didSet { defaults.set(showAuthorOnDefaultCover, forKey: PrefStore.key("appearance.showAuthorOnDefaultCover")) }
    }
    public var showNotesTab: Bool {
        didSet { defaults.set(showNotesTab, forKey: PrefStore.key("appearance.showNotesTab")) }
    }
    public var showStatisticsTab: Bool {
        didSet { defaults.set(showStatisticsTab, forKey: PrefStore.key("appearance.showStatisticsTab")) }
    }
    public var showAITab: Bool {
        didSet { defaults.set(showAITab, forKey: PrefStore.key("appearance.showAITab")) }
    }
    public var sortField: BookSortField {
        didSet { defaults.set(sortField.rawValue, forKey: PrefStore.key("appearance.sortField")) }
    }
    public var sortOrder: SortOrder {
        didSet { defaults.set(sortOrder.rawValue, forKey: PrefStore.key("appearance.sortOrder")) }
    }

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.themeMode = defaults.string(forKey: PrefStore.key("appearance.themeMode"))
            .flatMap(AppThemeMode.init(rawValue:)) ?? .system
        self.accentColorHex = defaults.string(forKey: PrefStore.key("appearance.accentColorHex")) ?? "007AFF"
        self.oledTrueDark = defaults.bool(forKey: PrefStore.key("appearance.oledTrueDark"))
        self.eInkMode = defaults.bool(forKey: PrefStore.key("appearance.eInkMode"))

        let storedWidth = defaults.double(forKey: PrefStore.key("appearance.bookCoverWidth"))
        self.bookCoverWidth = storedWidth > 0 ? min(max(storedWidth, 100), 240) : 150
        self.bookshelfFolderStyle = defaults.string(forKey: PrefStore.key("appearance.bookshelfFolderStyle"))
            .flatMap(BookshelfFolderStyle.init(rawValue:)) ?? .grid2x2
        self.bookshelfViewMode = defaults.string(forKey: PrefStore.key("appearance.bookshelfViewMode"))
            .flatMap(BookshelfViewMode.init(rawValue:)) ?? .grid
        self.showBookTitleOnDefaultCover = defaults.object(forKey: PrefStore.key("appearance.showBookTitleOnDefaultCover")) as? Bool ?? true
        self.showAuthorOnDefaultCover = defaults.object(forKey: PrefStore.key("appearance.showAuthorOnDefaultCover")) as? Bool ?? true
        self.showNotesTab = defaults.object(forKey: PrefStore.key("appearance.showNotesTab")) as? Bool ?? true
        self.showStatisticsTab = defaults.object(forKey: PrefStore.key("appearance.showStatisticsTab")) as? Bool ?? true
        self.showAITab = defaults.object(forKey: PrefStore.key("appearance.showAITab")) as? Bool ?? true
        self.sortField = defaults.string(forKey: PrefStore.key("appearance.sortField"))
            .flatMap(BookSortField.init(rawValue:)) ?? .lastReadTime
        self.sortOrder = defaults.string(forKey: PrefStore.key("appearance.sortOrder"))
            .flatMap(SortOrder.init(rawValue:)) ?? .descending
    }
}

// MARK: - 2. ReadingPreferences

@Observable
public final class ReadingPreferences {
    private let defaults: UserDefaults

    public var bookStyle: BookStyle {
        didSet { PrefStore.encode(bookStyle, forKey: "reading.bookStyle", defaults: defaults) }
    }
    public var activeThemeId: Int64 {
        didSet { defaults.set(activeThemeId, forKey: PrefStore.key("reading.activeThemeId")) }
    }
    public var readingInfo: ReadingInfoConfig {
        didSet { PrefStore.encode(readingInfo, forKey: "reading.readingInfo", defaults: defaults) }
    }
    public var autoMarkSelection: Bool {
        didSet { defaults.set(autoMarkSelection, forKey: PrefStore.key("reading.autoMarkSelection")) }
    }
    public var keyboardTurnPage: Bool {
        didSet { defaults.set(keyboardTurnPage, forKey: PrefStore.key("reading.keyboardTurnPage")) }
    }
    public var keepScreenAwakeMinutes: Int {
        didSet { defaults.set(keepScreenAwakeMinutes, forKey: PrefStore.key("reading.keepScreenAwakeMinutes")) }
    }
    public var annotationType: BookNoteType {
        didSet { defaults.set(annotationType.rawValue, forKey: PrefStore.key("reading.annotationType")) }
    }
    public var annotationColorHex: String {
        didSet { defaults.set(annotationColorHex, forKey: PrefStore.key("reading.annotationColorHex")) }
    }
    public var notesExportMergeChapters: Bool {
        didSet { defaults.set(notesExportMergeChapters, forKey: PrefStore.key("reading.notesExportMergeChapters")) }
    }
    public var notesSortField: NotesSortField {
        didSet { defaults.set(notesSortField.rawValue, forKey: PrefStore.key("reading.notesSortField")) }
    }
    public var notesSortAscending: Bool {
        didSet { defaults.set(notesSortAscending, forKey: PrefStore.key("reading.notesSortAscending")) }
    }
    public var excerptShareTemplate: ExcerptShareTemplate {
        didSet { defaults.set(excerptShareTemplate.rawValue, forKey: PrefStore.key("reading.excerptShareTemplate")) }
    }
    public var excerptShareColorIndex: Int {
        didSet { defaults.set(excerptShareColorIndex, forKey: PrefStore.key("reading.excerptShareColorIndex")) }
    }
    public var excerptShareFontFamily: String {
        didSet { defaults.set(excerptShareFontFamily, forKey: PrefStore.key("reading.excerptShareFontFamily")) }
    }
    public var selectedChapterSplitRuleId: String {
        didSet { defaults.set(selectedChapterSplitRuleId, forKey: PrefStore.key("reading.selectedChapterSplitRuleId")) }
    }
    public var customChapterSplitRules: [ChapterSplitRule] {
        didSet { PrefStore.encode(customChapterSplitRules, forKey: "reading.customChapterSplitRules", defaults: defaults) }
    }

    public var allChapterSplitRules: [ChapterSplitRule] {
        ChapterSplitRule.builtinPresets + customChapterSplitRules
    }

    public var activeChapterSplitRule: ChapterSplitRule {
        allChapterSplitRules.first { $0.id == selectedChapterSplitRuleId } ?? ChapterSplitRule.defaultRule
    }

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.bookStyle = PrefStore.decode(BookStyle.self, forKey: "reading.bookStyle", defaults: defaults, fallback: BookStyle())
        let storedThemeId = defaults.object(forKey: PrefStore.key("reading.activeThemeId")) as? Int64
        self.activeThemeId = storedThemeId ?? 1
        self.readingInfo = PrefStore.decode(ReadingInfoConfig.self, forKey: "reading.readingInfo", defaults: defaults, fallback: ReadingInfoConfig())
        self.autoMarkSelection = defaults.bool(forKey: PrefStore.key("reading.autoMarkSelection"))
        self.keyboardTurnPage = defaults.object(forKey: PrefStore.key("reading.keyboardTurnPage")) as? Bool ?? true
        self.keepScreenAwakeMinutes = defaults.object(forKey: PrefStore.key("reading.keepScreenAwakeMinutes")) as? Int ?? 10
        self.annotationType = defaults.string(forKey: PrefStore.key("reading.annotationType"))
            .flatMap(BookNoteType.init(rawValue:)) ?? .highlight
        self.annotationColorHex = defaults.string(forKey: PrefStore.key("reading.annotationColorHex")) ?? "FFD54F"
        self.notesExportMergeChapters = defaults.object(forKey: PrefStore.key("reading.notesExportMergeChapters")) as? Bool ?? true
        self.notesSortField = defaults.string(forKey: PrefStore.key("reading.notesSortField"))
            .flatMap(NotesSortField.init(rawValue:)) ?? .createTime
        self.notesSortAscending = defaults.bool(forKey: PrefStore.key("reading.notesSortAscending"))
        self.excerptShareTemplate = defaults.string(forKey: PrefStore.key("reading.excerptShareTemplate"))
            .flatMap(ExcerptShareTemplate.init(rawValue:)) ?? .classic
        self.excerptShareColorIndex = defaults.integer(forKey: PrefStore.key("reading.excerptShareColorIndex"))
        self.excerptShareFontFamily = defaults.string(forKey: PrefStore.key("reading.excerptShareFontFamily")) ?? "System"
        self.selectedChapterSplitRuleId = defaults.string(forKey: PrefStore.key("reading.selectedChapterSplitRuleId"))
            ?? ChapterSplitRule.defaultRuleId
        self.customChapterSplitRules = PrefStore.decode(
            [ChapterSplitRule].self,
            forKey: "reading.customChapterSplitRules",
            defaults: defaults,
            fallback: []
        )
    }
}

// MARK: - 3. SyncPreferences

@Observable
public final class SyncPreferences: SyncBaselineStore, @unchecked Sendable {
    private let defaults: UserDefaults
    @ObservationIgnored private let baselineLock = NSLock()
    @ObservationIgnored private var storedLastSyncedRemoteETag: String?
    @ObservationIgnored private var storedLastSyncedRemoteModified: Date?
    @ObservationIgnored private var storedLocalDataRevision: Int64
    @ObservationIgnored private var storedLastSyncedLocalRevision: Int64
    @ObservationIgnored private var storedLastSyncedServerKey: String?
    @ObservationIgnored private var storedLastSyncDate: Date?

    public var webDAV: WebDAVConfig {
        didSet { PrefStore.encode(webDAV, forKey: "sync.webDAV", defaults: defaults) }
    }
    public var autoSync: Bool {
        didSet { defaults.set(autoSync, forKey: PrefStore.key("sync.autoSync")) }
    }
    public var syncOnLaunch: Bool {
        didSet { defaults.set(syncOnLaunch, forKey: PrefStore.key("sync.syncOnLaunch")) }
    }
    public var syncOnBackground: Bool {
        didSet { defaults.set(syncOnBackground, forKey: PrefStore.key("sync.syncOnBackground")) }
    }
    public var showSyncCompletedToast: Bool {
        didSet { defaults.set(showSyncCompletedToast, forKey: PrefStore.key("sync.showSyncCompletedToast")) }
    }
    public var lastSyncDate: Date? {
        didSet {
            baselineLock.lock()
            storedLastSyncDate = lastSyncDate
            if let lastSyncDate {
                defaults.set(lastSyncDate.timeIntervalSince1970, forKey: PrefStore.key("sync.lastSyncDate"))
            } else {
                defaults.removeObject(forKey: PrefStore.key("sync.lastSyncDate"))
            }
            baselineLock.unlock()
        }
    }

    public var lastSyncedRemoteETag: String? {
        get {
            baselineLock.lock()
            defer { baselineLock.unlock() }
            return storedLastSyncedRemoteETag
        }
        set {
            baselineLock.lock()
            storedLastSyncedRemoteETag = newValue
            if let newValue, !newValue.isEmpty {
                defaults.set(newValue, forKey: PrefStore.key("sync.lastSyncedRemoteETag"))
            } else {
                defaults.removeObject(forKey: PrefStore.key("sync.lastSyncedRemoteETag"))
            }
            baselineLock.unlock()
        }
    }

    public var lastSyncedRemoteModified: Date? {
        get {
            baselineLock.lock()
            defer { baselineLock.unlock() }
            return storedLastSyncedRemoteModified
        }
        set {
            baselineLock.lock()
            storedLastSyncedRemoteModified = newValue
            if let newValue {
                defaults.set(newValue.timeIntervalSince1970, forKey: PrefStore.key("sync.lastSyncedRemoteModified"))
            } else {
                defaults.removeObject(forKey: PrefStore.key("sync.lastSyncedRemoteModified"))
            }
            baselineLock.unlock()
        }
    }

    public var localDataRevision: Int64 {
        get {
            baselineLock.lock()
            defer { baselineLock.unlock() }
            return storedLocalDataRevision
        }
        set {
            baselineLock.lock()
            storedLocalDataRevision = newValue
            defaults.set(newValue, forKey: PrefStore.key("sync.localDataRevision"))
            baselineLock.unlock()
        }
    }

    public var lastSyncedLocalRevision: Int64 {
        get {
            baselineLock.lock()
            defer { baselineLock.unlock() }
            return storedLastSyncedLocalRevision
        }
        set {
            baselineLock.lock()
            storedLastSyncedLocalRevision = newValue
            defaults.set(newValue, forKey: PrefStore.key("sync.lastSyncedLocalRevision"))
            baselineLock.unlock()
        }
    }

    public var lastSyncedServerKey: String? {
        get {
            baselineLock.lock()
            defer { baselineLock.unlock() }
            return storedLastSyncedServerKey
        }
        set {
            baselineLock.lock()
            storedLastSyncedServerKey = newValue
            if let newValue, !newValue.isEmpty {
                defaults.set(newValue, forKey: PrefStore.key("sync.lastSyncedServerKey"))
            } else {
                defaults.removeObject(forKey: PrefStore.key("sync.lastSyncedServerKey"))
            }
            baselineLock.unlock()
        }
    }

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.webDAV = PrefStore.decode(WebDAVConfig.self, forKey: "sync.webDAV", defaults: defaults, fallback: WebDAVConfig())
        self.autoSync = defaults.bool(forKey: PrefStore.key("sync.autoSync"))
        self.syncOnLaunch = defaults.bool(forKey: PrefStore.key("sync.syncOnLaunch"))
        self.syncOnBackground = defaults.object(forKey: PrefStore.key("sync.syncOnBackground")) as? Bool ?? true
        self.showSyncCompletedToast = defaults.object(forKey: PrefStore.key("sync.showSyncCompletedToast")) as? Bool ?? true

        let initialLastSync: Date?
        if let ts = (defaults.object(forKey: PrefStore.key("sync.lastSyncDate")) as? NSNumber)?.doubleValue {
            initialLastSync = Date(timeIntervalSince1970: ts)
        } else {
            initialLastSync = nil
        }
        self.storedLastSyncDate = initialLastSync
        self.lastSyncDate = initialLastSync

        let storedETag = defaults.string(forKey: PrefStore.key("sync.lastSyncedRemoteETag"))
        self.storedLastSyncedRemoteETag = (storedETag?.isEmpty == false) ? storedETag : nil

        if let remoteTs = (defaults.object(forKey: PrefStore.key("sync.lastSyncedRemoteModified")) as? NSNumber)?.doubleValue {
            self.storedLastSyncedRemoteModified = Date(timeIntervalSince1970: remoteTs)
        } else {
            self.storedLastSyncedRemoteModified = nil
        }

        self.storedLocalDataRevision = (defaults.object(forKey: PrefStore.key("sync.localDataRevision")) as? NSNumber)?.int64Value ?? 0
        self.storedLastSyncedLocalRevision = (defaults.object(forKey: PrefStore.key("sync.lastSyncedLocalRevision")) as? NSNumber)?.int64Value ?? 0
        let storedServerKey = defaults.string(forKey: PrefStore.key("sync.lastSyncedServerKey"))
        self.storedLastSyncedServerKey = (storedServerKey?.isEmpty == false) ? storedServerKey : nil
    }

    // MARK: - SyncBaselineStore

    public func loadBaseline() -> SyncBaseline {
        baselineLock.lock()
        defer { baselineLock.unlock() }
        return SyncBaseline(
            lastSyncedRemoteETag: storedLastSyncedRemoteETag,
            lastSyncedRemoteModified: storedLastSyncedRemoteModified,
            localDataRevision: storedLocalDataRevision,
            lastSyncedLocalRevision: storedLastSyncedLocalRevision,
            lastSyncedServerKey: storedLastSyncedServerKey,
            lastSyncDate: storedLastSyncDate
        )
    }

    public func saveBaseline(_ baseline: SyncBaseline) {
        baselineLock.lock()
        let cleanedETag = baseline.lastSyncedRemoteETag?.trimmingCharacters(in: .whitespacesAndNewlines)
        storedLastSyncedRemoteETag = (cleanedETag?.isEmpty == false) ? cleanedETag : nil
        storedLastSyncedRemoteModified = baseline.lastSyncedRemoteModified
        // Never regress monotonic localDataRevision if user edited data concurrently while sync was in flight.
        storedLocalDataRevision = max(storedLocalDataRevision, baseline.localDataRevision)
        storedLastSyncedLocalRevision = baseline.lastSyncedLocalRevision
        let cleanedKey = baseline.lastSyncedServerKey?.trimmingCharacters(in: .whitespacesAndNewlines)
        storedLastSyncedServerKey = (cleanedKey?.isEmpty == false) ? cleanedKey : nil
        storedLastSyncDate = baseline.lastSyncDate

        if let etag = storedLastSyncedRemoteETag {
            defaults.set(etag, forKey: PrefStore.key("sync.lastSyncedRemoteETag"))
        } else {
            defaults.removeObject(forKey: PrefStore.key("sync.lastSyncedRemoteETag"))
        }
        if let remoteMod = storedLastSyncedRemoteModified {
            defaults.set(remoteMod.timeIntervalSince1970, forKey: PrefStore.key("sync.lastSyncedRemoteModified"))
        } else {
            defaults.removeObject(forKey: PrefStore.key("sync.lastSyncedRemoteModified"))
        }
        defaults.set(storedLocalDataRevision, forKey: PrefStore.key("sync.localDataRevision"))
        defaults.set(storedLastSyncedLocalRevision, forKey: PrefStore.key("sync.lastSyncedLocalRevision"))
        if let serverKey = storedLastSyncedServerKey {
            defaults.set(serverKey, forKey: PrefStore.key("sync.lastSyncedServerKey"))
        } else {
            defaults.removeObject(forKey: PrefStore.key("sync.lastSyncedServerKey"))
        }
        if let lastSync = storedLastSyncDate {
            defaults.set(lastSync.timeIntervalSince1970, forKey: PrefStore.key("sync.lastSyncDate"))
        } else {
            defaults.removeObject(forKey: PrefStore.key("sync.lastSyncDate"))
        }
        let syncedDate = storedLastSyncDate
        baselineLock.unlock()

        if Thread.isMainThread {
            if lastSyncDate != syncedDate {
                lastSyncDate = syncedDate
            }
        } else {
            Task { @MainActor [weak self] in
                guard let self else { return }
                if self.lastSyncDate != syncedDate {
                    self.lastSyncDate = syncedDate
                }
            }
        }
    }

    @discardableResult
    public func incrementLocalDataRevision() -> Int64 {
        baselineLock.lock()
        storedLocalDataRevision += 1
        let next = storedLocalDataRevision
        defaults.set(next, forKey: PrefStore.key("sync.localDataRevision"))
        baselineLock.unlock()
        return next
    }

    public func currentLocalDataRevision() -> Int64 {
        baselineLock.lock()
        defer { baselineLock.unlock() }
        return storedLocalDataRevision
    }
}

// MARK: - 4. AIPreferences

@Observable
public final class AIPreferences {
    public static let allToolIds: [String] = [
        "calculator",
        "current_time",
        "mindmap_draw",
        "book_content_search",
        "bookshelf_lookup",
        "bookshelf_organize",
        "notes_search",
        "reading_history",
        "current_reading_metadata",
        "current_book_toc",
        "current_chapter_content",
        "chapter_content_by_href",
        "tags_list",
        "books_tags_list",
        "apply_book_tags"
    ]

    private let defaults: UserDefaults

    public var providers: [AIProviderConfig] {
        didSet { PrefStore.encode(providers, forKey: "ai.providers", defaults: defaults) }
    }
    public var selectedProviderId: String {
        didSet { defaults.set(selectedProviderId, forKey: PrefStore.key("ai.selectedProviderId")) }
    }
    public var rpmLimit: Int {
        didSet { defaults.set(rpmLimit, forKey: PrefStore.key("ai.rpmLimit")) }
    }
    public var chatDisplayMode: AIChatDisplayMode {
        didSet { defaults.set(chatDisplayMode.rawValue, forKey: PrefStore.key("ai.chatDisplayMode")) }
    }
    public var panelPosition: AIPanelPosition {
        didSet { defaults.set(panelPosition.rawValue, forKey: PrefStore.key("ai.panelPosition")) }
    }
    public var panelWidth: Double {
        didSet { defaults.set(panelWidth, forKey: PrefStore.key("ai.panelWidth")) }
    }
    public var panelHeight: Double {
        didSet { defaults.set(panelHeight, forKey: PrefStore.key("ai.panelHeight")) }
    }
    public var chatFontSize: Double {
        didSet { defaults.set(chatFontSize, forKey: PrefStore.key("ai.chatFontSize")) }
    }
    public var autoSummaryPreviousContent: Bool {
        didSet { defaults.set(autoSummaryPreviousContent, forKey: PrefStore.key("ai.autoSummaryPreviousContent")) }
    }
    public var autoSummaryDelayHours: Int {
        didSet { defaults.set(autoSummaryDelayHours, forKey: PrefStore.key("ai.autoSummaryDelayHours")) }
    }
    public var builtInPromptOverrides: [String: String] {
        didSet { PrefStore.encode(builtInPromptOverrides, forKey: "ai.builtInPromptOverrides", defaults: defaults) }
    }
    public var userPrompts: [UserPrompt] {
        didSet { PrefStore.encode(userPrompts, forKey: "ai.userPrompts", defaults: defaults) }
    }
    public var enabledToolIds: Set<String> {
        didSet { PrefStore.encode(Array(enabledToolIds).sorted(), forKey: "ai.enabledToolIds", defaults: defaults) }
    }

    public var selectedProvider: AIProviderConfig? {
        providers.first { $0.id == selectedProviderId && $0.enabled }
            ?? providers.first { $0.isDefault && $0.enabled }
            ?? providers.first { $0.enabled }
            ?? providers.first
    }

    public func promptText(for kind: BuiltInPromptKind) -> String {
        if let override = builtInPromptOverrides[kind.rawValue],
           !override.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            return override
        }
        return kind.defaultPrompt
    }

    public func setPromptOverride(_ text: String?, for kind: BuiltInPromptKind) {
        if let text, !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
            builtInPromptOverrides[kind.rawValue] = text
        } else {
            builtInPromptOverrides.removeValue(forKey: kind.rawValue)
        }
    }

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        let loadedProviders = PrefStore.decode(
            [AIProviderConfig].self,
            forKey: "ai.providers",
            defaults: defaults,
            fallback: AIProviderConfig.builtinPresets
        )
        self.providers = loadedProviders.isEmpty ? AIProviderConfig.builtinPresets : loadedProviders
        self.selectedProviderId = defaults.string(forKey: PrefStore.key("ai.selectedProviderId")) ?? "openai"
        let rpm = defaults.integer(forKey: PrefStore.key("ai.rpmLimit"))
        self.rpmLimit = rpm > 0 ? rpm : 20
        self.chatDisplayMode = defaults.string(forKey: PrefStore.key("ai.chatDisplayMode"))
            .flatMap(AIChatDisplayMode.init(rawValue:)) ?? .adaptive
        self.panelPosition = defaults.string(forKey: PrefStore.key("ai.panelPosition"))
            .flatMap(AIPanelPosition.init(rawValue:)) ?? .right
        let w = defaults.double(forKey: PrefStore.key("ai.panelWidth"))
        self.panelWidth = w > 0 ? w : 380
        let h = defaults.double(forKey: PrefStore.key("ai.panelHeight"))
        self.panelHeight = h > 0 ? h : 320
        let fs = defaults.double(forKey: PrefStore.key("ai.chatFontSize"))
        self.chatFontSize = fs > 0 ? fs : 14
        self.autoSummaryPreviousContent = defaults.bool(forKey: PrefStore.key("ai.autoSummaryPreviousContent"))
        let delayH = defaults.integer(forKey: PrefStore.key("ai.autoSummaryDelayHours"))
        self.autoSummaryDelayHours = delayH > 0 ? delayH : 24
        self.builtInPromptOverrides = PrefStore.decode(
            [String: String].self,
            forKey: "ai.builtInPromptOverrides",
            defaults: defaults,
            fallback: [:]
        )
        self.userPrompts = PrefStore.decode(
            [UserPrompt].self,
            forKey: "ai.userPrompts",
            defaults: defaults,
            fallback: []
        )
        let savedTools = PrefStore.decode(
            [String].self,
            forKey: "ai.enabledToolIds",
            defaults: defaults,
            fallback: Self.allToolIds
        )
        self.enabledToolIds = Set(savedTools)
    }
}

// MARK: - 5. TTSPreferences

@Observable
public final class TTSPreferences {
    private let defaults: UserDefaults

    public var selectedEngine: TTSEngineKind {
        didSet { defaults.set(selectedEngine.rawValue, forKey: PrefStore.key("tts.selectedEngine")) }
    }
    public var rate: Double {
        didSet { defaults.set(rate, forKey: PrefStore.key("tts.rate")) }
    }
    public var pitch: Double {
        didSet { defaults.set(pitch, forKey: PrefStore.key("tts.pitch")) }
    }
    public var volume: Double {
        didSet { defaults.set(volume, forKey: PrefStore.key("tts.volume")) }
    }
    public var systemVoiceId: String {
        didSet { defaults.set(systemVoiceId, forKey: PrefStore.key("tts.systemVoiceId")) }
    }
    public var backendConfigs: [String: TTSBackendConfig] {
        didSet { PrefStore.encode(backendConfigs, forKey: "tts.backendConfigs", defaults: defaults) }
    }

    public func config(for engine: TTSEngineKind) -> TTSBackendConfig {
        backendConfigs[engine.rawValue] ?? TTSBackendConfig.defaultConfig(for: engine)
    }

    public func setConfig(_ config: TTSBackendConfig) {
        backendConfigs[config.engine.rawValue] = config
    }

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.selectedEngine = defaults.string(forKey: PrefStore.key("tts.selectedEngine"))
            .flatMap(TTSEngineKind.init(rawValue:)) ?? .system
        let storedRate = defaults.double(forKey: PrefStore.key("tts.rate"))
        self.rate = storedRate > 0 ? storedRate : 1.0
        let storedPitch = defaults.double(forKey: PrefStore.key("tts.pitch"))
        self.pitch = storedPitch > 0 ? storedPitch : 1.0
        let storedVolume = defaults.object(forKey: PrefStore.key("tts.volume")) as? Double
        self.volume = storedVolume ?? 1.0
        self.systemVoiceId = defaults.string(forKey: PrefStore.key("tts.systemVoiceId")) ?? ""
        self.backendConfigs = PrefStore.decode(
            [String: TTSBackendConfig].self,
            forKey: "tts.backendConfigs",
            defaults: defaults,
            fallback: [:]
        )
    }
}

// MARK: - 6. TranslationPreferences

@Observable
public final class TranslationPreferences {
    private let defaults: UserDefaults

    public var selectionProvider: TranslateProviderKind {
        didSet { defaults.set(selectionProvider.rawValue, forKey: PrefStore.key("translate.selectionProvider")) }
    }
    public var selectionFromLanguage: TranslationLanguage {
        didSet { defaults.set(selectionFromLanguage.rawValue, forKey: PrefStore.key("translate.selectionFromLanguage")) }
    }
    public var selectionToLanguage: TranslationLanguage {
        didSet { defaults.set(selectionToLanguage.rawValue, forKey: PrefStore.key("translate.selectionToLanguage")) }
    }
    public var autoTranslateSelection: Bool {
        didSet { defaults.set(autoTranslateSelection, forKey: PrefStore.key("translate.autoTranslateSelection")) }
    }
    public var fullTextProvider: TranslateProviderKind {
        didSet { defaults.set(fullTextProvider.rawValue, forKey: PrefStore.key("translate.fullTextProvider")) }
    }
    public var fullTextFromLanguage: TranslationLanguage {
        didSet { defaults.set(fullTextFromLanguage.rawValue, forKey: PrefStore.key("translate.fullTextFromLanguage")) }
    }
    public var fullTextToLanguage: TranslationLanguage {
        didSet { defaults.set(fullTextToLanguage.rawValue, forKey: PrefStore.key("translate.fullTextToLanguage")) }
    }
    public var defaultDisplayMode: TranslationDisplayMode {
        didSet { defaults.set(defaultDisplayMode.rawValue, forKey: PrefStore.key("translate.defaultDisplayMode")) }
    }
    public var bookDisplayModes: [String: TranslationDisplayMode] {
        didSet { PrefStore.encode(bookDisplayModes, forKey: "translate.bookDisplayModes", defaults: defaults) }
    }
    public var deeplEndpointURL: String {
        didSet { defaults.set(deeplEndpointURL, forKey: PrefStore.key("translate.deeplEndpointURL")) }
    }
    public var azureRegion: String {
        didSet { defaults.set(azureRegion, forKey: PrefStore.key("translate.azureRegion")) }
    }
    public var selectedSearchEngineId: String {
        didSet { defaults.set(selectedSearchEngineId, forKey: PrefStore.key("search.selectedEngineId")) }
    }
    public var searchDisplayMode: SearchDisplayMode {
        didSet { defaults.set(searchDisplayMode.rawValue, forKey: PrefStore.key("search.displayMode")) }
    }
    public var customSearchEngines: [SearchEngineConfig] {
        didSet { PrefStore.encode(customSearchEngines, forKey: "search.customEngines", defaults: defaults) }
    }

    public var allSearchEngines: [SearchEngineConfig] {
        SearchEngineConfig.builtins + customSearchEngines
    }

    public var activeSearchEngine: SearchEngineConfig {
        allSearchEngines.first { $0.id == selectedSearchEngineId } ?? SearchEngineConfig.builtins[0]
    }

    public func displayMode(forBookId bookId: Int64) -> TranslationDisplayMode {
        bookDisplayModes[String(bookId)] ?? defaultDisplayMode
    }

    public func setDisplayMode(_ mode: TranslationDisplayMode, forBookId bookId: Int64) {
        bookDisplayModes[String(bookId)] = mode
    }

    public static func apiKeyRef(for provider: TranslateProviderKind) -> String {
        "translate.\(provider.rawValue).apiKey"
    }

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.selectionProvider = defaults.string(forKey: PrefStore.key("translate.selectionProvider"))
            .flatMap(TranslateProviderKind.init(rawValue:)) ?? .ai
        self.selectionFromLanguage = defaults.string(forKey: PrefStore.key("translate.selectionFromLanguage"))
            .flatMap(TranslationLanguage.init(rawValue:)) ?? .auto
        self.selectionToLanguage = defaults.string(forKey: PrefStore.key("translate.selectionToLanguage"))
            .flatMap(TranslationLanguage.init(rawValue:)) ?? .simplifiedChinese
        self.autoTranslateSelection = defaults.bool(forKey: PrefStore.key("translate.autoTranslateSelection"))
        self.fullTextProvider = defaults.string(forKey: PrefStore.key("translate.fullTextProvider"))
            .flatMap(TranslateProviderKind.init(rawValue:)) ?? .ai
        self.fullTextFromLanguage = defaults.string(forKey: PrefStore.key("translate.fullTextFromLanguage"))
            .flatMap(TranslationLanguage.init(rawValue:)) ?? .auto
        self.fullTextToLanguage = defaults.string(forKey: PrefStore.key("translate.fullTextToLanguage"))
            .flatMap(TranslationLanguage.init(rawValue:)) ?? .simplifiedChinese
        self.defaultDisplayMode = defaults.string(forKey: PrefStore.key("translate.defaultDisplayMode"))
            .flatMap(TranslationDisplayMode.init(rawValue:)) ?? .off
        self.bookDisplayModes = PrefStore.decode(
            [String: TranslationDisplayMode].self,
            forKey: "translate.bookDisplayModes",
            defaults: defaults,
            fallback: [:]
        )
        self.deeplEndpointURL = defaults.string(forKey: PrefStore.key("translate.deeplEndpointURL"))
            ?? "https://api-free.deepl.com/v2/translate"
        self.azureRegion = defaults.string(forKey: PrefStore.key("translate.azureRegion")) ?? "global"
        self.selectedSearchEngineId = defaults.string(forKey: PrefStore.key("search.selectedEngineId")) ?? "bing"
        self.searchDisplayMode = defaults.string(forKey: PrefStore.key("search.displayMode"))
            .flatMap(SearchDisplayMode.init(rawValue:)) ?? .externalBrowser
        self.customSearchEngines = PrefStore.decode(
            [SearchEngineConfig].self,
            forKey: "search.customEngines",
            defaults: defaults,
            fallback: []
        )
    }
}

// MARK: - 7. NetworkPreferences

@Observable
public final class NetworkPreferences {
    private let defaults: UserDefaults

    public var proxyEnabled: Bool {
        didSet { defaults.set(proxyEnabled, forKey: PrefStore.key("network.proxyEnabled")) }
    }
    public var proxyHost: String {
        didSet { defaults.set(proxyHost, forKey: PrefStore.key("network.proxyHost")) }
    }
    public var proxyPort: Int {
        didSet { defaults.set(proxyPort, forKey: PrefStore.key("network.proxyPort")) }
    }
    public var proxyTestURL: String {
        didSet { defaults.set(proxyTestURL, forKey: PrefStore.key("network.proxyTestURL")) }
    }
    public var customCAEnabled: Bool {
        didSet { defaults.set(customCAEnabled, forKey: PrefStore.key("network.customCAEnabled")) }
    }
    public var customCACertificateFileNames: [String] {
        didSet { PrefStore.encode(customCACertificateFileNames, forKey: "network.customCACertificateFileNames", defaults: defaults) }
    }
    public var customCAAllowedHosts: [String] {
        didSet { PrefStore.encode(customCAAllowedHosts, forKey: "network.customCAAllowedHosts", defaults: defaults) }
    }

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.proxyEnabled = defaults.bool(forKey: PrefStore.key("network.proxyEnabled"))
        self.proxyHost = defaults.string(forKey: PrefStore.key("network.proxyHost")) ?? "127.0.0.1"
        let port = defaults.integer(forKey: PrefStore.key("network.proxyPort"))
        self.proxyPort = port > 0 ? port : 7890
        self.proxyTestURL = defaults.string(forKey: PrefStore.key("network.proxyTestURL"))
            ?? "https://www.apple.com/library/test/success.html"
        self.customCAEnabled = defaults.bool(forKey: PrefStore.key("network.customCAEnabled"))
        self.customCACertificateFileNames = PrefStore.decode(
            [String].self,
            forKey: "network.customCACertificateFileNames",
            defaults: defaults,
            fallback: []
        )
        self.customCAAllowedHosts = PrefStore.decode(
            [String].self,
            forKey: "network.customCAAllowedHosts",
            defaults: defaults,
            fallback: []
        )
    }
}

// MARK: - 8. DashboardPreferences

@Observable
public final class DashboardPreferences {
    private let defaults: UserDefaults

    public var enabledTiles: [DashboardTileKind] {
        didSet { PrefStore.encode(enabledTiles, forKey: "dashboard.enabledTiles", defaults: defaults) }
    }
    public var chartPeriodMode: ChartPeriodMode {
        didSet { defaults.set(chartPeriodMode.rawValue, forKey: PrefStore.key("dashboard.chartPeriodMode")) }
    }

    public init(defaults: UserDefaults = .standard) {
        self.defaults = defaults
        self.enabledTiles = PrefStore.decode(
            [DashboardTileKind].self,
            forKey: "dashboard.enabledTiles",
            defaults: defaults,
            fallback: DashboardTileKind.defaultEnabled
        )
        self.chartPeriodMode = defaults.string(forKey: PrefStore.key("dashboard.chartPeriodMode"))
            .flatMap(ChartPeriodMode.init(rawValue:)) ?? .week
    }
}

// MARK: - Non-Secret Preferences Snapshot for Library Backup

public struct PreferencesBackupSnapshot: Codable, Sendable {
    public var exportedAt: Date
    public var bookStyle: BookStyle
    public var readingInfo: ReadingInfoConfig
    public var customChapterSplitRules: [ChapterSplitRule]
    public var customSearchEngines: [SearchEngineConfig]
    public var dashboardTiles: [DashboardTileKind]
    public var userPrompts: [UserPrompt]
    public var builtInPromptOverrides: [String: String]

    public init(
        exportedAt: Date = Date(),
        reading: ReadingPreferences,
        translation: TranslationPreferences,
        dashboard: DashboardPreferences,
        ai: AIPreferences
    ) {
        self.exportedAt = exportedAt
        self.bookStyle = reading.bookStyle
        self.readingInfo = reading.readingInfo
        self.customChapterSplitRules = reading.customChapterSplitRules
        self.customSearchEngines = translation.customSearchEngines
        self.dashboardTiles = dashboard.enabledTiles
        self.userPrompts = ai.userPrompts
        self.builtInPromptOverrides = ai.builtInPromptOverrides
    }

    public func apply(
        reading: ReadingPreferences,
        translation: TranslationPreferences,
        dashboard: DashboardPreferences,
        ai: AIPreferences
    ) {
        reading.bookStyle = bookStyle
        reading.readingInfo = readingInfo
        reading.customChapterSplitRules = customChapterSplitRules
        translation.customSearchEngines = customSearchEngines
        dashboard.enabledTiles = dashboardTiles
        ai.userPrompts = userPrompts
        ai.builtInPromptOverrides = builtInPromptOverrides
    }
}
