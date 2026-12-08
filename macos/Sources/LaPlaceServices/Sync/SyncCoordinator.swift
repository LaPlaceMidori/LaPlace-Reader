import Foundation
import LaPlaceCore

/// Abstraction over `WebDAVClient` enabling deterministic unit tests of `SyncCoordinator`
/// (including verifying empty-library guard, atomic upload, 4-quadrant state machine,
/// smart merge, and abort-without-pruning on DB failure).
public protocol WebDAVTransport: Sendable {
    func testConnection() async throws
    func readProps(remotePath: String) async throws -> WebDAVPropsLookupResult
    func listDirectory(remotePath: String) async throws -> [WebDAVResource]
    func createDirectory(remotePath: String, recursive: Bool) async throws
    func downloadData(remotePath: String) async throws -> Data
    func downloadFile(remotePath: String, to localURL: URL) async throws
    func uploadData(_ data: Data, to remotePath: String, contentType: String) async throws
    func uploadFile(from localURL: URL, to remotePath: String, contentType: String) async throws
    func move(from sourcePath: String, to destinationPath: String, overwrite: Bool) async throws
    func delete(remotePath: String) async throws
}

extension WebDAVClient: WebDAVTransport {}

public enum SyncError: Error, LocalizedError, Sendable {
    case notConfigured
    case alreadySyncing
    case emptyLocalLibraryUploadRejected
    case remoteDatabaseNotFound(url: String)
    case remoteDatabaseEmpty
    case conflictRequiresDecision(localModified: Date, remoteModified: Date)
    case databaseDownloadFailed(String)
    case bookFileUnavailableRemotely(String)

    public var errorDescription: String? {
        switch self {
        case .notConfigured:
            return "尚未配置或启用 WebDAV 同步。"
        case .alreadySyncing:
            return "当前已有同步任务正在进行中。"
        case .emptyLocalLibraryUploadRejected:
            return "为保护云端数据已阻止上传：本地书库当前共有 0 本书，请改用“仅下载”从 WebDAV 恢复数据。"
        case .remoteDatabaseNotFound(let url):
            return "云端未找到数据库（HTTP 404）：\(url)。本地当前为 0 本书，请确认服务器地址与远端目录名是否与另一端一致。"
        case .remoteDatabaseEmpty:
            return "云端数据库包含 0 本书，为防止覆盖本地书库已拒绝恢复。"
        case .conflictRequiresDecision(let local, let remote):
            return "检测到同步冲突（本地：\(ISO8601DateHelper.string(from: local))，云端：\(ISO8601DateHelper.string(from: remote))），请选择“智能合并”、“以本地为准（上传）”或“以云端为准（下载）”。"
        case .databaseDownloadFailed(let detail):
            return "云端数据库下载或校验失败（已安全中止，未清理任何文件）：\(detail)"
        case .bookFileUnavailableRemotely(let name):
            return "WebDAV 服务器上未找到书籍文件“\(name)”。"
        }
    }
}

public struct WebDAVConnectionTestResult: Sendable, Equatable {
    public let databaseExists: Bool
    public let resolvedDatabaseURL: String

    public init(databaseExists: Bool, resolvedDatabaseURL: String) {
        self.databaseExists = databaseExists
        self.resolvedDatabaseURL = resolvedDatabaseURL
    }
}

public struct SyncOutcome: Sendable, Equatable {
    public let directionExecuted: SyncDirection?
    public let uploadedFiles: Int
    public let downloadedFiles: Int
    public let prunedRemoteFiles: Int
    public let prunedLocalFiles: Int
    public let skippedDueToFreshness: Bool
    public let mergedFromRemote: Bool
    public let completedAt: Date

    public init(
        directionExecuted: SyncDirection?,
        uploadedFiles: Int = 0,
        downloadedFiles: Int = 0,
        prunedRemoteFiles: Int = 0,
        prunedLocalFiles: Int = 0,
        skippedDueToFreshness: Bool = false,
        mergedFromRemote: Bool = false,
        completedAt: Date = Date()
    ) {
        self.directionExecuted = directionExecuted
        self.uploadedFiles = uploadedFiles
        self.downloadedFiles = downloadedFiles
        self.prunedRemoteFiles = prunedRemoteFiles
        self.prunedLocalFiles = prunedLocalFiles
        self.skippedDueToFreshness = skippedDueToFreshness
        self.mergedFromRemote = mergedFromRemote
        self.completedAt = completedAt
    }
}

/// Thread-safe WebDAV synchronization coordinator (`actor`).
///
/// Unified cross-platform sync protocol (matches Android `SyncCoordinator.kt` 1:1):
/// 1. External sync baseline (`SyncBaselineStore` / `SyncPreferences` — NEVER written into SQLite):
///    tracks server ETag + server Last-Modified + monotonic local user-mutation revision + server key.
/// 2. Zero cross-clock comparison: remote changes are detected strictly by comparing server-to-server
///    ETag and Last-Modified against the exact server metadata queried right after the last sync.
/// 3. Deterministic 4-quadrant state machine for `SyncDirection.both` with zero blind overwrite fallback.
/// 4. Atomic remote DB upload (`database.tmp.db` -> `MOVE` -> `database.db`, fallback direct `PUT`).
/// 5. Safe verified DB download (`PRAGMA integrity_check` + book count > 0 + backup + atomic replace),
///    aborting immediately before any file operations if DB verification fails.
/// 6. Directional orphan pruning: remote orphans only pruned on authoritative push (`.upload` / `MERGE_BOTH`),
///    local orphans only pruned on `.download` / `MERGE_BOTH` when `activeBooks` is non-empty.
/// 7. Transactional `MERGE_BOTH` conflict resolution across all library + AI tables.
public actor SyncCoordinator {
    private static let remoteModifiedToleranceSeconds: TimeInterval = 2.0

    private let database: DatabaseManager
    private let bookRepository: BookRepository
    private let storage: AppStoragePaths
    private let keychain: KeychainStore
    private let sessionFactory: NetworkSessionFactory
    private let baselineStore: any SyncBaselineStore
    private let transportFactory: (@Sendable (WebDAVConfig, String) throws -> any WebDAVTransport)?

    private var state: SyncStateSnapshot
    private var activeDownloadingBookIds: Set<Int64> = []
    private var activeUploadingBookIds: Set<Int64> = []
    private var onStateChanged: (@Sendable (SyncStateSnapshot) -> Void)?

    public init(
        database: DatabaseManager,
        storage: AppStoragePaths = .shared,
        keychain: KeychainStore = .shared,
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        lastSyncTime: Date? = nil,
        baselineStore: (any SyncBaselineStore)? = nil,
        transportFactory: (@Sendable (WebDAVConfig, String) throws -> any WebDAVTransport)? = nil
    ) {
        self.database = database
        self.bookRepository = BookRepository(db: database)
        self.storage = storage
        self.keychain = keychain
        self.sessionFactory = sessionFactory

        let resolvedStore: any SyncBaselineStore
        if let baselineStore {
            resolvedStore = baselineStore
        } else {
            let mem = InMemorySyncBaselineStore()
            if let lastSyncTime {
                var initial = mem.loadBaseline()
                initial.lastSyncDate = lastSyncTime
                mem.saveBaseline(initial)
            }
            resolvedStore = mem
        }
        self.baselineStore = resolvedStore
        let initialLastSync = lastSyncTime ?? resolvedStore.loadBaseline().lastSyncDate
        self.state = SyncStateSnapshot(lastSyncTime: initialLastSync)
        self.transportFactory = transportFactory
    }

    public func setStateObserver(_ observer: (@Sendable (SyncStateSnapshot) -> Void)?) {
        self.onStateChanged = observer
        observer?(state)
    }

    public func currentState() -> SyncStateSnapshot {
        state
    }

    public func currentBaseline() -> SyncBaseline {
        baselineStore.loadBaseline()
    }

    public func setLastSyncTime(_ date: Date?) {
        var baseline = baselineStore.loadBaseline()
        baseline.lastSyncDate = date
        baselineStore.saveBaseline(baseline)
        state.lastSyncTime = date
        onStateChanged?(state)
    }

    /// Resets a non-syncing error/conflict snapshot back to `.idle` (used for silent automatic trigger handling).
    public func clearTransientError() {
        guard !state.isSyncing else { return }
        updateState(phase: .idle, isSyncing: false, message: "", progress: 0.0, error: nil)
    }

    /// Tests WebDAV connection and credentials.
    public func testConnection(config: WebDAVConfig, passwordOverride: String? = nil) async throws {
        let client = try makeTransport(config: config, passwordOverride: passwordOverride)
        try await client.testConnection()
    }

    /// Tests WebDAV connection/credentials AND checks whether the resolved remote `database.db` exists.
    public func testConnectionDetailed(
        config: WebDAVConfig,
        passwordOverride: String? = nil
    ) async throws -> WebDAVConnectionTestResult {
        let client = try makeTransport(config: config, passwordOverride: passwordOverride)
        try await client.testConnection()
        let remoteDBPath = config.remotePath("database.db")
        let lookup = try await client.readProps(remotePath: remoteDBPath)
        let databaseExists: Bool
        switch lookup {
        case .found:
            databaseExists = true
        case .notFound:
            databaseExists = false
        }
        let resolvedURL = config.resolvedDatabaseURLString.isEmpty ? remoteDBPath : config.resolvedDatabaseURLString
        return WebDAVConnectionTestResult(
            databaseExists: databaseExists,
            resolvedDatabaseURL: resolvedURL
        )
    }

    /// Pure deterministic server-to-server remote change detector (zero client-vs-server clock comparison).
    public static func computeRemoteChanged(
        hasBaseline: Bool,
        remoteResource: WebDAVResource,
        baseline: SyncBaseline
    ) -> Bool {
        guard hasBaseline else { return true }

        let remoteETag = remoteResource.etag?.trimmingCharacters(in: .whitespacesAndNewlines)
        let baselineETag = baseline.lastSyncedRemoteETag?.trimmingCharacters(in: .whitespacesAndNewlines)
        let hasRemoteETag = !(remoteETag?.isEmpty ?? true)
        let hasBaselineETag = !(baselineETag?.isEmpty ?? true)

        if hasRemoteETag && hasBaselineETag {
            if remoteETag != baselineETag {
                return true
            }
            if let remoteMod = remoteResource.lastModified,
               let lastRemoteMod = baseline.lastSyncedRemoteModified {
                return abs(remoteMod.timeIntervalSince(lastRemoteMod)) > remoteModifiedToleranceSeconds
            }
            return false
        }

        if let remoteMod = remoteResource.lastModified,
           let lastRemoteMod = baseline.lastSyncedRemoteModified {
            return abs(remoteMod.timeIntervalSince(lastRemoteMod)) > remoteModifiedToleranceSeconds
        }

        // Conservative fallback when server provides neither ETag nor Last-Modified
        return true
    }

    /// Runs a full database + files synchronization cycle.
    public func sync(
        config: WebDAVConfig,
        direction: SyncDirection = .both,
        trigger: SyncTrigger = .manual,
        passwordOverride: String? = nil,
        allowPruneOrphans: Bool = true
    ) async throws -> SyncOutcome {
        guard config.enabled || trigger == .manual else {
            throw SyncError.notConfigured
        }
        guard !state.isSyncing else {
            throw SyncError.alreadySyncing
        }

        updateState(phase: .connecting, isSyncing: true, message: "正在连接 WebDAV…", progress: 0.05, error: nil)

        do {
            let syncStartRevision = baselineStore.currentLocalDataRevision()
            let baseline = baselineStore.loadBaseline()
            let currentServerKey = config.serverKey

            let client = try makeTransport(config: config, passwordOverride: passwordOverride)
            let remoteBase = config.effectiveRemoteBasePath
            let remoteDBPath = config.remotePath("database.db")
            let remoteTmpDBPath = config.remotePath("database.tmp.db")
            let remoteFilesDir = config.remotePath("data/file")
            let remoteCoversDir = config.remotePath("data/cover")
            let fullDbUrl = config.resolvedDatabaseURLString.isEmpty ? remoteDBPath : config.resolvedDatabaseURLString

            // Step 1: Probe remote DB properties (strictly distinguishing 404 vs network/auth failure)
            updateState(phase: .syncingDatabase, isSyncing: true, message: "正在检查云端数据库…", progress: 0.15)
            let remoteLookup = try await client.readProps(remotePath: remoteDBPath)
            let localBookCount = try await bookRepository.countNonDeleted()
            let latestUserMutation = await database.latestUserMutationDate()
            let fallbackModified = await database.latestModificationDate()
            let localModified = latestUserMutation ?? fallbackModified

            let resolvedDirection: SyncDirection?
            var downloadedRemoteResource: WebDAVResource? = nil

            switch direction {
            case .upload:
                if NotesJSONPayload.shouldRejectEmptyLibraryUpload(nonDeletedBookCount: localBookCount, direction: .upload) {
                    throw SyncError.emptyLocalLibraryUploadRejected
                }
                resolvedDirection = .upload

            case .download:
                switch remoteLookup {
                case .notFound:
                    throw SyncError.databaseDownloadFailed("云端未找到数据库（HTTP 404）：\(fullDbUrl)")
                case .found(let remoteRes):
                    resolvedDirection = .download
                    downloadedRemoteResource = remoteRes
                }

            case .both:
                switch remoteLookup {
                case .notFound:
                    if localBookCount == 0 {
                        throw SyncError.remoteDatabaseNotFound(url: fullDbUrl)
                    }
                    resolvedDirection = .upload

                case .found(let remoteRes):
                    let baselineETag = baseline.lastSyncedRemoteETag?.trimmingCharacters(in: .whitespacesAndNewlines)
                    let hasBaselineETag = !(baselineETag?.isEmpty ?? true)
                    let hasBaseline = (baseline.lastSyncedServerKey == currentServerKey)
                        && (hasBaselineETag || baseline.lastSyncedRemoteModified != nil)

                    let remoteChanged = Self.computeRemoteChanged(
                        hasBaseline: hasBaseline,
                        remoteResource: remoteRes,
                        baseline: baseline
                    )
                    let localChanged = hasBaseline
                        ? (syncStartRevision > baseline.lastSyncedLocalRevision)
                        : (localBookCount > 0)

                    // Deterministic 4-Quadrant Decision Table
                    if localBookCount == 0 {
                        // Quadrant 1: Empty local library always pulls cloud DB
                        resolvedDirection = .download
                        downloadedRemoteResource = remoteRes
                    } else if !hasBaseline {
                        // Quadrant 2: First bind with both sides non-empty MUST ask user — NEVER blind overwrite!
                        let remoteMod = remoteRes.lastModified ?? .distantPast
                        let err = SyncError.conflictRequiresDecision(localModified: localModified, remoteModified: remoteMod)
                        updateState(
                            phase: .conflict,
                            isSyncing: false,
                            message: "同步冲突：首次同步检测到本地与云端均有书库数据。",
                            progress: 0.0,
                            error: err.localizedDescription
                        )
                        throw err
                    } else if !localChanged && !remoteChanged {
                        // Quadrant 3: Already in sync — skip DB transfer!
                        resolvedDirection = nil
                    } else if !localChanged && remoteChanged {
                        // Quadrant 4: Only cloud changed -> download
                        resolvedDirection = .download
                        downloadedRemoteResource = remoteRes
                    } else if localChanged && !remoteChanged {
                        // Quadrant 5: Only local changed -> upload
                        resolvedDirection = .upload
                    } else {
                        // Quadrant 6: Both local and cloud changed -> conflict dialog!
                        let remoteMod = remoteRes.lastModified ?? .distantPast
                        let err = SyncError.conflictRequiresDecision(localModified: localModified, remoteModified: remoteMod)
                        updateState(
                            phase: .conflict,
                            isSyncing: false,
                            message: "同步冲突：本地与云端均有更新。",
                            progress: 0.0,
                            error: err.localizedDescription
                        )
                        throw err
                    }
                }
            }

            // Step 2: Execute Database Sync (MUST succeed before any file operations or pruning!)
            if resolvedDirection == .upload {
                try await ensureRemoteDirectory(remoteBase, client: client)
                try await uploadDatabaseAtomically(
                    client: client,
                    remoteDBPath: remoteDBPath,
                    remoteTmpDBPath: remoteTmpDBPath
                )
                // Re-query server props immediately to capture exact server-assigned ETag & Last-Modified
                let postUploadProps: WebDAVResource?
                if case .found(let props) = try? await client.readProps(remotePath: remoteDBPath) {
                    postUploadProps = props
                } else {
                    postUploadProps = nil
                }
                persistSyncedBaseline(
                    remoteETag: postUploadProps?.etag,
                    remoteModified: postUploadProps?.lastModified,
                    syncedLocalRevision: syncStartRevision,
                    serverKey: currentServerKey,
                    syncDate: Date()
                )
            } else if resolvedDirection == .download {
                try await downloadAndVerifyDatabase(
                    client: client,
                    remoteDBPath: remoteDBPath
                )
                let postDownloadRevision = baselineStore.currentLocalDataRevision()
                persistSyncedBaseline(
                    remoteETag: downloadedRemoteResource?.etag,
                    remoteModified: downloadedRemoteResource?.lastModified,
                    syncedLocalRevision: postDownloadRevision,
                    serverKey: currentServerKey,
                    syncDate: Date()
                )
            }

            // Step 3: Synchronize book files & covers ONLY AFTER DB sync succeeded!
            updateState(phase: .syncingFiles, isSyncing: true, message: "正在同步书库文件…", progress: 0.50)
            try await ensureRemoteDirectory(remoteFilesDir, client: client)
            try await ensureRemoteDirectory(remoteCoversDir, client: client)

            // Safe directional orphan pruning:
            // - Remote orphans ONLY pruned on authoritative push (`.upload`) — NEVER on `.download` or `nil`!
            // - Local orphans ONLY pruned on `.download` (when activeBooks is non-empty).
            let fileStats = try await syncFilesAfterVerifiedDatabase(
                client: client,
                remoteFilesDir: remoteFilesDir,
                remoteCoversDir: remoteCoversDir,
                pruneRemoteOrphans: allowPruneOrphans && resolvedDirection == .upload,
                pruneLocalOrphans: allowPruneOrphans && resolvedDirection == .download
            )

            let finishedAt = Date()
            updateLastSyncTimestamp(finishedAt)
            let finalLocalCount = try await bookRepository.countNonDeleted()
            state.localBookCount = finalLocalCount
            state.lastSyncTime = finishedAt
            updateState(
                phase: .completed,
                isSyncing: false,
                message: "同步完成",
                progress: 1.0,
                completedFiles: fileStats.uploaded + fileStats.downloaded,
                totalFiles: fileStats.uploaded + fileStats.downloaded,
                error: nil
            )

            return SyncOutcome(
                directionExecuted: resolvedDirection,
                uploadedFiles: fileStats.uploaded,
                downloadedFiles: fileStats.downloaded,
                prunedRemoteFiles: fileStats.prunedRemote,
                prunedLocalFiles: fileStats.prunedLocal,
                skippedDueToFreshness: resolvedDirection == nil && fileStats.uploaded == 0 && fileStats.downloaded == 0,
                mergedFromRemote: false,
                completedAt: finishedAt
            )
        } catch {
            // Preserve `.conflict` phase if already set
            if state.phase != .conflict {
                updateState(
                    phase: .failed,
                    isSyncing: false,
                    message: "同步失败",
                    progress: 0.0,
                    error: error.localizedDescription
                )
            }
            throw error
        }
    }

    // MARK: - Conflict Resolution (useLocal / useRemote / mergeBoth / cancel)

    /// Resolves a sync conflict surfaced by `.conflictRequiresDecision`.
    public func resolveConflict(
        choice: SyncConflictChoice,
        config: WebDAVConfig,
        passwordOverride: String? = nil,
        allowPruneOrphans: Bool = true
    ) async throws -> SyncOutcome {
        switch choice {
        case .cancel:
            guard !state.isSyncing else {
                throw SyncError.alreadySyncing
            }
            updateState(
                phase: .idle,
                isSyncing: false,
                message: "已取消同步",
                progress: 0.0,
                error: nil
            )
            return SyncOutcome(directionExecuted: nil, skippedDueToFreshness: true)

        case .useLocal:
            return try await sync(
                config: config,
                direction: .upload,
                trigger: .manual,
                passwordOverride: passwordOverride,
                allowPruneOrphans: allowPruneOrphans
            )

        case .useRemote:
            return try await sync(
                config: config,
                direction: .download,
                trigger: .manual,
                passwordOverride: passwordOverride,
                allowPruneOrphans: allowPruneOrphans
            )

        case .mergeBoth:
            return try await executeMergeBoth(
                config: config,
                passwordOverride: passwordOverride,
                allowPruneOrphans: allowPruneOrphans
            )
        }
    }

    private func executeMergeBoth(
        config: WebDAVConfig,
        passwordOverride: String?,
        allowPruneOrphans: Bool
    ) async throws -> SyncOutcome {
        guard !state.isSyncing else {
            throw SyncError.alreadySyncing
        }

        updateState(phase: .connecting, isSyncing: true, message: "正在连接 WebDAV 以合并书库…", progress: 0.05, error: nil)

        do {
            let currentServerKey = config.serverKey
            let client = try makeTransport(config: config, passwordOverride: passwordOverride)
            let remoteBase = config.effectiveRemoteBasePath
            let remoteDBPath = config.remotePath("database.db")
            let remoteTmpDBPath = config.remotePath("database.tmp.db")
            let remoteFilesDir = config.remotePath("data/file")
            let remoteCoversDir = config.remotePath("data/cover")

            updateState(phase: .syncingDatabase, isSyncing: true, message: "正在获取云端数据库以执行智能合并…", progress: 0.15)
            let remoteLookup = try await client.readProps(remotePath: remoteDBPath)

            var didMerge = false
            if case .found = remoteLookup {
                try storage.ensureDirectoriesExist()
                let stagingURL = storage.cacheDirectory.appendingPathComponent("merge_staging_\(UUID().uuidString).db")
                defer { try? FileManager.default.removeItem(at: stagingURL) }

                do {
                    try await client.downloadFile(remotePath: remoteDBPath, to: stagingURL)
                    updateState(phase: .syncingDatabase, isSyncing: true, message: "正在校验并合并云端数据…", progress: 0.25)
                    _ = try DatabaseManager.integrityCheck(at: stagingURL)
                    _ = try? await database.backupDatabase(to: storage.backupsDirectory)

                    try await mergeRemoteDatabaseIntoLocal(from: stagingURL)
                    didMerge = true
                } catch let syncErr as SyncError {
                    throw syncErr
                } catch {
                    throw SyncError.databaseDownloadFailed(error.localizedDescription)
                }
            }

            let postMergeRevision = baselineStore.currentLocalDataRevision()

            try await ensureRemoteDirectory(remoteBase, client: client)
            try await uploadDatabaseAtomically(
                client: client,
                remoteDBPath: remoteDBPath,
                remoteTmpDBPath: remoteTmpDBPath
            )

            let postUploadProps: WebDAVResource?
            if case .found(let props) = try? await client.readProps(remotePath: remoteDBPath) {
                postUploadProps = props
            } else {
                postUploadProps = nil
            }
            persistSyncedBaseline(
                remoteETag: postUploadProps?.etag,
                remoteModified: postUploadProps?.lastModified,
                syncedLocalRevision: postMergeRevision,
                serverKey: currentServerKey,
                syncDate: Date()
            )

            updateState(phase: .syncingFiles, isSyncing: true, message: "正在同步合并后的书库文件…", progress: 0.55)
            try await ensureRemoteDirectory(remoteFilesDir, client: client)
            try await ensureRemoteDirectory(remoteCoversDir, client: client)

            let fileStats = try await syncFilesAfterVerifiedDatabase(
                client: client,
                remoteFilesDir: remoteFilesDir,
                remoteCoversDir: remoteCoversDir,
                pruneRemoteOrphans: allowPruneOrphans,
                pruneLocalOrphans: allowPruneOrphans
            )

            let finishedAt = Date()
            updateLastSyncTimestamp(finishedAt)
            let finalLocalCount = try await bookRepository.countNonDeleted()
            state.localBookCount = finalLocalCount
            state.lastSyncTime = finishedAt
            updateState(
                phase: .completed,
                isSyncing: false,
                message: "双向合并同步完成",
                progress: 1.0,
                completedFiles: fileStats.uploaded + fileStats.downloaded,
                totalFiles: fileStats.uploaded + fileStats.downloaded,
                error: nil
            )

            return SyncOutcome(
                directionExecuted: .both,
                uploadedFiles: fileStats.uploaded,
                downloadedFiles: fileStats.downloaded,
                prunedRemoteFiles: fileStats.prunedRemote,
                prunedLocalFiles: fileStats.prunedLocal,
                skippedDueToFreshness: false,
                mergedFromRemote: didMerge,
                completedAt: finishedAt
            )
        } catch {
            updateState(
                phase: .failed,
                isSyncing: false,
                message: "合并同步失败",
                progress: 0.0,
                error: error.localizedDescription
            )
            throw error
        }
    }

    // MARK: - Transactional Smart Merge (MERGE_BOTH)

    private struct RemoteGroupRow: Sendable {
        let id: Int64
        let name: String
        let parentId: Int64?
        let isDeleted: Bool
        let createTime: Date
        let updateTime: Date
    }

    private struct RemoteBookRow: Sendable {
        let id: Int64
        let title: String
        let author: String
        let description: String
        let filePath: String
        let coverPath: String
        let format: String
        let lastReadPosition: String
        let readingPercentage: Double
        let rating: Double
        let groupId: Int64
        let fileMd5: String?
        let fileSize: Int64
        let isDeleted: Bool
        let createTime: Date
        let updateTime: Date
        let lastReadTime: Date?
    }

    private struct RemoteNoteRow: Sendable {
        let bookId: Int64
        let content: String
        let location: String
        let chapter: String
        let type: String
        let colorHex: String
        let readerNote: String?
        let createTime: Date
        let updateTime: Date
    }

    private struct RemoteReadingTimeRow: Sendable {
        let bookId: Int64
        let dateString: String
        let seconds: Int
    }

    private struct RemoteTagRow: Sendable {
        let id: Int64
        let name: String
        let colorRgb: Int
    }

    private struct RemoteThemeRow: Sendable {
        let name: String
        let backgroundColorHex: String
        let textColorHex: String
        let accentColorHex: String
        let backgroundImagePath: String
        let isDark: Bool
    }

    private struct RemoteAIConversationRow: Sendable {
        let id: String
        let title: String
        let bookId: Int64?
        let providerId: String
        let model: String
        let createTime: Date
        let updateTime: Date
    }

    private struct RemoteAIMessageRow: Sendable {
        let id: String
        let conversationId: String
        let role: String
        let content: String
        let reasoningContent: String?
        let toolStepsJson: String
        let timestamp: Date
        let sequenceOrder: Int64
    }

    private struct RemoteDatabaseSnapshot: Sendable {
        let groups: [RemoteGroupRow]
        let books: [RemoteBookRow]
        let notes: [RemoteNoteRow]
        let readingTimes: [RemoteReadingTimeRow]
        let tags: [RemoteTagRow]
        let bookTagLinks: [(Int64, Int64)]
        let themes: [RemoteThemeRow]
        let aiConversations: [RemoteAIConversationRow]
        let aiMessages: [RemoteAIMessageRow]
    }

    private func mergeRemoteDatabaseIntoLocal(from stagingURL: URL) async throws {
        let remoteSnapshot = try readRemoteSnapshot(from: stagingURL)

        // Execute entire merge atomically in ONE SQLite transaction without firing user-mutation auto-sync.
        try await database.inTransaction(recordsUserMutation: false) { conn in
            // 1. Merge groups (match by trimmed lowercase name; two-pass nested parent remap)
            var groupIdMap: [Int64: Int64] = [0: 0]
            var localGroupsByName: [String: Int64] = [:]
            let localGroupRows = try conn.query("SELECT id, name FROM tb_groups WHERE is_deleted = 0;")
            for row in localGroupRows {
                let id = row.int64("id") ?? 0
                let key = (row.string("name") ?? "").trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                if id != 0 && !key.isEmpty {
                    localGroupsByName[key] = id
                }
            }

            var newlyInsertedGroups: [RemoteGroupRow] = []
            for rg in remoteSnapshot.groups {
                if rg.id == 0 || rg.isDeleted { continue }
                let key = rg.name.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                if let existingId = localGroupsByName[key] {
                    groupIdMap[rg.id] = existingId
                } else {
                    let newId = try conn.insert(
                        """
                        INSERT INTO tb_groups (name, parent_id, is_deleted, create_time, update_time)
                        VALUES (?, 0, 0, ?, ?);
                        """,
                        arguments: [.text(rg.name), .from(rg.createTime), .from(rg.updateTime)]
                    )
                    groupIdMap[rg.id] = newId
                    localGroupsByName[key] = newId
                    newlyInsertedGroups.append(rg)
                }
            }

            for rg in newlyInsertedGroups {
                guard let localId = groupIdMap[rg.id] else { continue }
                let mappedParent = rg.parentId.flatMap { groupIdMap[$0] } ?? 0
                if mappedParent != localId {
                    try conn.execute(
                        "UPDATE tb_groups SET parent_id = ? WHERE id = ?;",
                        arguments: [.integer(mappedParent), .integer(localId)]
                    )
                }
            }

            // 2. Merge books (MD5 -> filename -> title+author; keep newer metadata & progress)
            let localBookRows = try conn.query("SELECT * FROM tb_books;").map(Self.mapRemoteBookRow)
            var localByMd5: [String: RemoteBookRow] = [:]
            var localByFileName: [String: RemoteBookRow] = [:]
            var localByTitleAuthor: [String: RemoteBookRow] = [:]
            for lb in localBookRows {
                if let md5 = lb.fileMd5?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(), !md5.isEmpty {
                    localByMd5[md5] = lb
                }
                let fileName = URL(fileURLWithPath: lb.filePath).lastPathComponent
                    .trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                if !fileName.isEmpty && localByFileName[fileName] == nil {
                    localByFileName[fileName] = lb
                }
                let trimmedTitle = lb.title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                let trimmedAuthor = lb.author.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                if !trimmedTitle.isEmpty {
                    let taKey = "\(trimmedTitle)|\(trimmedAuthor)"
                    if localByTitleAuthor[taKey] == nil {
                        localByTitleAuthor[taKey] = lb
                    }
                }
            }

            var bookIdMap: [Int64: Int64] = [:]
            for rb in remoteSnapshot.books {
                let md5Key = rb.fileMd5?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                let nonEmptyMd5 = (md5Key?.isEmpty == false) ? md5Key : nil
                let rawFileName = URL(fileURLWithPath: rb.filePath).lastPathComponent
                    .trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                let fileKey = rawFileName.isEmpty ? nil : rawFileName
                let trimmedTitle = rb.title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                let trimmedAuthor = rb.author.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
                let taKey = "\(trimmedTitle)|\(trimmedAuthor)"

                let matchedLocal = nonEmptyMd5.flatMap { localByMd5[$0] }
                    ?? fileKey.flatMap { localByFileName[$0] }
                    ?? (!trimmedTitle.isEmpty ? localByTitleAuthor[taKey] : nil)

                let mappedGroupId = groupIdMap[rb.groupId] ?? 0

                if let matchedLocal {
                    bookIdMap[rb.id] = matchedLocal.id

                    let remoteNewerMeta = rb.updateTime > matchedLocal.updateTime
                    let localLastRead = matchedLocal.lastReadTime ?? .distantPast
                    let remoteLastRead = rb.lastReadTime ?? .distantPast
                    let useRemoteProgress: Bool
                    if remoteLastRead > localLastRead {
                        useRemoteProgress = true
                    } else if remoteLastRead < localLastRead {
                        useRemoteProgress = false
                    } else {
                        useRemoteProgress = rb.readingPercentage > matchedLocal.readingPercentage
                    }

                    var sets: [String] = []
                    var args: [SQLiteValue] = []

                    if remoteNewerMeta {
                        sets.append("title = ?")
                        args.append(.text(rb.title))
                        sets.append("author = ?")
                        args.append(.text(rb.author))
                        if !rb.description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                            sets.append("description = ?")
                            args.append(.text(rb.description))
                        }
                        sets.append("rating = ?")
                        args.append(.real(min(max(rb.rating, 0.0), 5.0)))
                        sets.append("group_id = ?")
                        args.append(.integer(mappedGroupId))
                        sets.append("update_time = ?")
                        args.append(.from(rb.updateTime))
                        if !rb.isDeleted && matchedLocal.isDeleted {
                            sets.append("is_deleted = 0")
                        }
                    } else if matchedLocal.description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                                && !rb.description.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        sets.append("description = ?")
                        args.append(.text(rb.description))
                    }

                    if matchedLocal.coverPath.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
                        && !rb.coverPath.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        sets.append("cover_path = ?")
                        args.append(.text(rb.coverPath))
                    }
                    if (matchedLocal.fileMd5?.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty ?? true),
                       let rMd5 = rb.fileMd5, !rMd5.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty {
                        sets.append("file_md5 = ?")
                        args.append(.text(rMd5))
                    }
                    if matchedLocal.fileSize <= 0 && rb.fileSize > 0 {
                        sets.append("file_size = ?")
                        args.append(.integer(rb.fileSize))
                    }

                    if useRemoteProgress {
                        if !rb.lastReadPosition.isEmpty {
                            sets.append("last_read_position = ?")
                            args.append(.text(rb.lastReadPosition))
                        }
                        sets.append("reading_percentage = ?")
                        args.append(.real(min(max(rb.readingPercentage, 0.0), 1.0)))
                        if let rLastRead = rb.lastReadTime {
                            sets.append("last_read_time = ?")
                            args.append(.from(rLastRead))
                        }
                    }

                    if !sets.isEmpty {
                        args.append(.integer(matchedLocal.id))
                        try conn.execute(
                            "UPDATE tb_books SET \(sets.joined(separator: ", ")) WHERE id = ?;",
                            arguments: args
                        )
                    }
                } else if !rb.isDeleted {
                    let resolvedFormat = BookFormat(rawValue: rb.format)?.rawValue
                        ?? BookFormat.from(fileExtension: URL(fileURLWithPath: rb.filePath).pathExtension)?.rawValue
                        ?? BookFormat.epub.rawValue
                    let insertedId = try conn.insert(
                        """
                        INSERT INTO tb_books (
                            title, author, description, file_path, cover_path, format,
                            last_read_position, reading_percentage, rating, group_id,
                            file_md5, file_size, is_deleted, create_time, update_time, last_read_time
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 0, ?, ?, ?);
                        """,
                        arguments: [
                            .text(rb.title),
                            .text(rb.author),
                            .text(rb.description),
                            .text(rb.filePath),
                            .text(rb.coverPath),
                            .text(resolvedFormat),
                            .text(rb.lastReadPosition),
                            .real(min(max(rb.readingPercentage, 0.0), 1.0)),
                            .real(min(max(rb.rating, 0.0), 5.0)),
                            .integer(mappedGroupId),
                            .from(rb.fileMd5),
                            .integer(rb.fileSize),
                            .from(rb.createTime),
                            .from(rb.updateTime),
                            .from(rb.lastReadTime)
                        ]
                    )
                    bookIdMap[rb.id] = insertedId
                    let insertedRow = RemoteBookRow(
                        id: insertedId,
                        title: rb.title,
                        author: rb.author,
                        description: rb.description,
                        filePath: rb.filePath,
                        coverPath: rb.coverPath,
                        format: resolvedFormat,
                        lastReadPosition: rb.lastReadPosition,
                        readingPercentage: rb.readingPercentage,
                        rating: rb.rating,
                        groupId: mappedGroupId,
                        fileMd5: rb.fileMd5,
                        fileSize: rb.fileSize,
                        isDeleted: false,
                        createTime: rb.createTime,
                        updateTime: rb.updateTime,
                        lastReadTime: rb.lastReadTime
                    )
                    if let nonEmptyMd5 { localByMd5[nonEmptyMd5] = insertedRow }
                    if let fileKey { localByFileName[fileKey] = insertedRow }
                    if !trimmedTitle.isEmpty { localByTitleAuthor[taKey] = insertedRow }
                }
            }

            // 3. Merge notes (match by book_id + location + type; keep newer updateTime)
            for rn in remoteSnapshot.notes {
                guard let localBookId = bookIdMap[rn.bookId] else { continue }
                if let existing = try conn.queryOne(
                    "SELECT id, update_time FROM tb_notes WHERE book_id = ? AND location = ? AND type = ? LIMIT 1;",
                    arguments: [.integer(localBookId), .text(rn.location), .text(rn.type)]
                ), let existingId = existing.int64("id") {
                    let existingUpdateTime = existing.date("update_time") ?? .distantPast
                    if rn.updateTime > existingUpdateTime {
                        try conn.execute(
                            """
                            UPDATE tb_notes SET
                                content = ?, chapter = ?, color_hex = ?, reader_note = ?, update_time = ?
                            WHERE id = ?;
                            """,
                            arguments: [
                                .text(rn.content),
                                .text(rn.chapter),
                                .text(rn.colorHex),
                                .from(rn.readerNote),
                                .from(rn.updateTime),
                                .integer(existingId)
                            ]
                        )
                    }
                } else {
                    try conn.execute(
                        """
                        INSERT INTO tb_notes (
                            book_id, content, location, chapter, type, color_hex, reader_note, create_time, update_time
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?);
                        """,
                        arguments: [
                            .integer(localBookId),
                            .text(rn.content),
                            .text(rn.location),
                            .text(rn.chapter),
                            .text(rn.type),
                            .text(rn.colorHex),
                            .from(rn.readerNote),
                            .from(rn.createTime),
                            .from(rn.updateTime)
                        ]
                    )
                }
            }

            // 4. Merge reading time (by book_id + date_string taking max seconds for idempotency)
            for rt in remoteSnapshot.readingTimes {
                guard let localBookId = bookIdMap[rt.bookId],
                      rt.seconds > 0,
                      !rt.dateString.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
                if let existing = try conn.queryOne(
                    "SELECT id, seconds FROM tb_reading_time WHERE book_id = ? AND date_string = ? LIMIT 1;",
                    arguments: [.integer(localBookId), .text(rt.dateString)]
                ), let existingId = existing.int64("id") {
                    let existingSeconds = existing.int("seconds") ?? 0
                    let mergedSeconds = max(existingSeconds, rt.seconds)
                    if mergedSeconds != existingSeconds {
                        try conn.execute(
                            "UPDATE tb_reading_time SET seconds = ? WHERE id = ?;",
                            arguments: [.integer(Int64(mergedSeconds)), .integer(existingId)]
                        )
                    }
                } else {
                    try conn.execute(
                        "INSERT INTO tb_reading_time (book_id, date_string, seconds) VALUES (?, ?, ?);",
                        arguments: [.integer(localBookId), .text(rt.dateString), .integer(Int64(rt.seconds))]
                    )
                }
            }

            // 5. Merge tags & book_tags union
            var tagIdMap: [Int64: Int64] = [:]
            for rt in remoteSnapshot.tags {
                let trimmedName = rt.name.trimmingCharacters(in: .whitespacesAndNewlines)
                guard !trimmedName.isEmpty else { continue }
                if let existing = try conn.queryOne(
                    "SELECT id FROM tb_tags WHERE name = ? COLLATE NOCASE LIMIT 1;",
                    arguments: [.text(trimmedName)]
                ), let existingId = existing.int64("id") {
                    tagIdMap[rt.id] = existingId
                } else {
                    let newTagId = try conn.insert(
                        "INSERT INTO tb_tags (name, color_rgb) VALUES (?, ?);",
                        arguments: [.text(trimmedName), .integer(Int64(rt.colorRgb & 0x00FFFFFF))]
                    )
                    tagIdMap[rt.id] = newTagId
                }
            }

            for (remoteBookId, remoteTagId) in remoteSnapshot.bookTagLinks {
                guard let localBookId = bookIdMap[remoteBookId],
                      let localTagId = tagIdMap[remoteTagId] else { continue }
                try conn.execute(
                    "INSERT OR IGNORE INTO tb_book_tags (book_id, tag_id) VALUES (?, ?);",
                    arguments: [.integer(localBookId), .integer(localTagId)]
                )
            }

            // 6. Merge themes union
            var existingThemeKeys: Set<String> = []
            for row in try conn.query("SELECT name, background_color_hex, text_color_hex FROM tb_themes;") {
                let k = "\(row.string("name") ?? "")|\((row.string("background_color_hex") ?? "").uppercased())|\((row.string("text_color_hex") ?? "").uppercased())"
                existingThemeKeys.insert(k)
            }
            for theme in remoteSnapshot.themes {
                let k = "\(theme.name)|\(theme.backgroundColorHex.uppercased())|\(theme.textColorHex.uppercased())"
                if existingThemeKeys.insert(k).inserted {
                    try conn.execute(
                        """
                        INSERT INTO tb_themes (name, background_color_hex, text_color_hex, accent_color_hex, background_image_path, is_dark)
                        VALUES (?, ?, ?, ?, ?, ?);
                        """,
                        arguments: [
                            .text(theme.name),
                            .text(theme.backgroundColorHex),
                            .text(theme.textColorHex),
                            .text(theme.accentColorHex),
                            .text(theme.backgroundImagePath),
                            .from(theme.isDark)
                        ]
                    )
                }
            }

            // 7. Merge AI conversations & messages union by id
            var validConversationIds = Set(
                (try conn.query("SELECT id FROM tb_ai_conversations;")).compactMap { $0.string("id") }
            )
            for rc in remoteSnapshot.aiConversations {
                let mappedBookId = rc.bookId.flatMap { bookIdMap[$0] }
                if let existing = try conn.queryOne(
                    "SELECT update_time FROM tb_ai_conversations WHERE id = ? LIMIT 1;",
                    arguments: [.text(rc.id)]
                ) {
                    let existingUpdate = existing.date("update_time") ?? .distantPast
                    if rc.updateTime > existingUpdate {
                        try conn.execute(
                            """
                            UPDATE tb_ai_conversations SET
                                title = ?, book_id = ?, provider_id = ?, model = ?, update_time = ?
                            WHERE id = ?;
                            """,
                            arguments: [
                                .text(rc.title),
                                .from(mappedBookId),
                                .text(rc.providerId),
                                .text(rc.model),
                                .from(rc.updateTime),
                                .text(rc.id)
                            ]
                        )
                    }
                    validConversationIds.insert(rc.id)
                } else {
                    try conn.execute(
                        """
                        INSERT INTO tb_ai_conversations (id, title, book_id, provider_id, model, create_time, update_time)
                        VALUES (?, ?, ?, ?, ?, ?, ?);
                        """,
                        arguments: [
                            .text(rc.id),
                            .text(rc.title),
                            .from(mappedBookId),
                            .text(rc.providerId),
                            .text(rc.model),
                            .from(rc.createTime),
                            .from(rc.updateTime)
                        ]
                    )
                    validConversationIds.insert(rc.id)
                }
            }

            for rm in remoteSnapshot.aiMessages {
                guard validConversationIds.contains(rm.conversationId) else { continue }
                try conn.execute(
                    """
                    INSERT OR IGNORE INTO tb_ai_messages (
                        id, conversation_id, role, content, reasoning_content, tool_steps_json, timestamp, sequence_order
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?);
                    """,
                    arguments: [
                        .text(rm.id),
                        .text(rm.conversationId),
                        .text(rm.role),
                        .text(rm.content),
                        .from(rm.reasoningContent),
                        .text(rm.toolStepsJson),
                        .from(rm.timestamp),
                        .integer(rm.sequenceOrder)
                    ]
                )
            }
        }
    }

    private func readRemoteSnapshot(from stagingURL: URL) throws -> RemoteDatabaseSnapshot {
        let conn = try SQLiteConnection(path: stagingURL.path, readOnly: true)
        defer { conn.close() }

        let tables = Set(
            (try conn.query("SELECT name FROM sqlite_master WHERE type = 'table';"))
                .compactMap { $0.string("name") }
        )
        let now = Date()

        let groups: [RemoteGroupRow] = tables.contains("tb_groups")
            ? (try conn.query("SELECT * FROM tb_groups ORDER BY id ASC;")).map { row in
                RemoteGroupRow(
                    id: row.int64("id") ?? 0,
                    name: row.string("name") ?? "",
                    parentId: row.int64("parent_id"),
                    isDeleted: row.bool("is_deleted"),
                    createTime: row.date("create_time") ?? now,
                    updateTime: row.date("update_time") ?? now
                )
            }
            : []

        let books: [RemoteBookRow] = tables.contains("tb_books")
            ? (try conn.query("SELECT * FROM tb_books ORDER BY id ASC;")).map(Self.mapRemoteBookRow)
            : []

        let notes: [RemoteNoteRow] = tables.contains("tb_notes")
            ? (try conn.query("SELECT * FROM tb_notes ORDER BY id ASC;")).map { row in
                RemoteNoteRow(
                    bookId: row.int64("book_id") ?? 0,
                    content: row.string("content") ?? "",
                    location: row.string("location") ?? row.string("cfi") ?? "",
                    chapter: row.string("chapter") ?? "",
                    type: row.string("type") ?? "highlight",
                    colorHex: row.string("color_hex") ?? row.string("color") ?? "FFD54F",
                    readerNote: row.string("reader_note"),
                    createTime: row.date("create_time") ?? now,
                    updateTime: row.date("update_time") ?? now
                )
            }
            : []

        let readingTimes: [RemoteReadingTimeRow] = tables.contains("tb_reading_time")
            ? (try conn.query("SELECT * FROM tb_reading_time ORDER BY id ASC;")).compactMap { row in
                let dateStr = row.string("date_string") ?? row.string("date") ?? ""
                let secs = row.int("seconds") ?? row.int("reading_time") ?? 0
                guard !dateStr.isEmpty, secs > 0 else { return nil }
                return RemoteReadingTimeRow(
                    bookId: row.int64("book_id") ?? 0,
                    dateString: dateStr,
                    seconds: secs
                )
            }
            : []

        let tags: [RemoteTagRow] = tables.contains("tb_tags")
            ? (try conn.query("SELECT * FROM tb_tags ORDER BY id ASC;")).map { row in
                let rgb = row.int("color_rgb") ?? 0
                return RemoteTagRow(
                    id: row.int64("id") ?? 0,
                    name: row.string("name") ?? "",
                    colorRgb: rgb == 0 ? 0x4A90E2 : rgb
                )
            }
            : []

        let bookTagLinks: [(Int64, Int64)] = tables.contains("tb_book_tags")
            ? (try conn.query("SELECT book_id, tag_id FROM tb_book_tags;")).compactMap { row in
                guard let bookId = row.int64("book_id"), let tagId = row.int64("tag_id") else { return nil }
                return (bookId, tagId)
            }
            : []

        let themes: [RemoteThemeRow] = tables.contains("tb_themes")
            ? (try conn.query("SELECT * FROM tb_themes ORDER BY id ASC;")).compactMap { row in
                let bg = (row.string("background_color_hex") ?? row.string("background_color") ?? "")
                    .replacingOccurrences(of: "#", with: "")
                let fg = (row.string("text_color_hex") ?? row.string("text_color") ?? "")
                    .replacingOccurrences(of: "#", with: "")
                guard !bg.isEmpty, !fg.isEmpty else { return nil }
                let accent = (row.string("accent_color_hex") ?? "007AFF").replacingOccurrences(of: "#", with: "")
                return RemoteThemeRow(
                    name: row.string("name") ?? "导入主题",
                    backgroundColorHex: bg,
                    textColorHex: fg,
                    accentColorHex: accent,
                    backgroundImagePath: row.string("background_image_path") ?? "",
                    isDark: row.bool("is_dark")
                )
            }
            : []

        let aiConversations: [RemoteAIConversationRow] = tables.contains("tb_ai_conversations")
            ? (try conn.query("SELECT * FROM tb_ai_conversations ORDER BY create_time ASC;")).compactMap { row in
                guard let id = row.string("id"), !id.isEmpty else { return nil }
                return RemoteAIConversationRow(
                    id: id,
                    title: row.string("title") ?? "新对话",
                    bookId: row.int64("book_id"),
                    providerId: row.string("provider_id") ?? "",
                    model: row.string("model") ?? "",
                    createTime: row.date("create_time") ?? now,
                    updateTime: row.date("update_time") ?? now
                )
            }
            : []

        let aiMessages: [RemoteAIMessageRow] = tables.contains("tb_ai_messages")
            ? (try conn.query("SELECT * FROM tb_ai_messages ORDER BY sequence_order ASC, timestamp ASC;")).compactMap { row in
                guard let id = row.string("id"), !id.isEmpty,
                      let convId = row.string("conversation_id"), !convId.isEmpty else { return nil }
                return RemoteAIMessageRow(
                    id: id,
                    conversationId: convId,
                    role: row.string("role") ?? "assistant",
                    content: row.string("content") ?? "",
                    reasoningContent: row.string("reasoning_content"),
                    toolStepsJson: row.string("tool_steps_json") ?? "[]",
                    timestamp: row.date("timestamp") ?? now,
                    sequenceOrder: row.int64("sequence_order") ?? 0
                )
            }
            : []

        return RemoteDatabaseSnapshot(
            groups: groups,
            books: books,
            notes: notes,
            readingTimes: readingTimes,
            tags: tags,
            bookTagLinks: bookTagLinks,
            themes: themes,
            aiConversations: aiConversations,
            aiMessages: aiMessages
        )
    }

    private static func mapRemoteBookRow(_ row: SQLiteRow) -> RemoteBookRow {
        let now = Date()
        return RemoteBookRow(
            id: row.int64("id") ?? 0,
            title: row.string("title") ?? "",
            author: row.string("author") ?? "",
            description: row.string("description") ?? "",
            filePath: row.string("file_path") ?? "",
            coverPath: row.string("cover_path") ?? "",
            format: row.string("format") ?? "epub",
            lastReadPosition: row.string("last_read_position") ?? "",
            readingPercentage: min(max(row.double("reading_percentage") ?? 0.0, 0.0), 1.0),
            rating: min(max(row.double("rating") ?? 0.0, 0.0), 5.0),
            groupId: row.int64("group_id") ?? 0,
            fileMd5: row.string("file_md5"),
            fileSize: row.int64("file_size") ?? 0,
            isDeleted: row.bool("is_deleted"),
            createTime: row.date("create_time") ?? now,
            updateTime: row.date("update_time") ?? now,
            lastReadTime: row.date("last_read_time")
        )
    }

    // MARK: - Atomic Database Upload & Safe Verified Download

    private func uploadDatabaseAtomically(
        client: any WebDAVTransport,
        remoteDBPath: String,
        remoteTmpDBPath: String
    ) async throws {
        // Double-check empty library guard right before creating snapshot
        let nonDeletedCount = try await bookRepository.countNonDeleted()
        if NotesJSONPayload.shouldRejectEmptyLibraryUpload(nonDeletedBookCount: nonDeletedCount, direction: .upload) {
            throw SyncError.emptyLocalLibraryUploadRejected
        }

        try storage.ensureDirectoriesExist()
        updateState(phase: .syncingDatabase, isSyncing: true, message: "正在生成一致性数据库快照…", progress: 0.25)
        let tempSnapshotURL = storage.cacheDirectory.appendingPathComponent("upload_snapshot_\(UUID().uuidString).db")
        defer { try? FileManager.default.removeItem(at: tempSnapshotURL) }

        try await database.prepareConsistentSnapshot(to: tempSnapshotURL)
        _ = try DatabaseManager.integrityCheck(at: tempSnapshotURL)

        updateState(phase: .syncingDatabase, isSyncing: true, message: "正在原子上传数据库…", progress: 0.35)
        // Atomic upload: PUT to `.tmp.db` -> MOVE to `database.db` (NEVER deletes remote DB first!).
        // If server does not support MOVE (e.g., 405/501), fall back to direct PUT overwrite.
        do {
            try await client.uploadFile(from: tempSnapshotURL, to: remoteTmpDBPath, contentType: "application/x-sqlite3")
            try await client.move(from: remoteTmpDBPath, to: remoteDBPath, overwrite: true)
        } catch let authErr as WebDAVError {
            if case .unauthorized = authErr { throw authErr }
            AppLogger.warning("WebDAV 原子 MOVE 失败（\(authErr.localizedDescription)），已回退为直接 PUT 覆盖上传。", category: "同步")
            try await client.uploadFile(from: tempSnapshotURL, to: remoteDBPath, contentType: "application/x-sqlite3")
            try? await client.delete(remotePath: remoteTmpDBPath)
        } catch {
            AppLogger.warning("WebDAV 原子 MOVE 失败（\(error.localizedDescription)），已回退为直接 PUT 覆盖上传。", category: "同步")
            try await client.uploadFile(from: tempSnapshotURL, to: remoteDBPath, contentType: "application/x-sqlite3")
            try? await client.delete(remotePath: remoteTmpDBPath)
        }
    }

    private func downloadAndVerifyDatabase(
        client: any WebDAVTransport,
        remoteDBPath: String
    ) async throws {
        try storage.ensureDirectoriesExist()
        updateState(phase: .syncingDatabase, isSyncing: true, message: "正在下载云端数据库…", progress: 0.25)
        let stagingURL = storage.cacheDirectory.appendingPathComponent("download_staging_\(UUID().uuidString).db")
        defer { try? FileManager.default.removeItem(at: stagingURL) }

        do {
            try await client.downloadFile(remotePath: remoteDBPath, to: stagingURL)
            updateState(phase: .syncingDatabase, isSyncing: true, message: "正在校验下载的数据库完整性…", progress: 0.35)
            _ = try DatabaseManager.integrityCheck(at: stagingURL)

            let remoteBookCount = try DatabaseManager.inspectNonDeletedBookCount(at: stagingURL)
            guard remoteBookCount > 0 else {
                throw SyncError.remoteDatabaseEmpty
            }

            try await database.atomicReplaceDatabase(with: stagingURL, backupDirectory: storage.backupsDirectory)
        } catch let syncErr as SyncError {
            throw syncErr
        } catch {
            // CRITICAL: Throw immediately so sync() aborts and NEVER runs file pruning!
            throw SyncError.databaseDownloadFailed(error.localizedDescription)
        }
    }

    // MARK: - File Sync & Directional Orphan Pruning (ONLY runs after DB sync succeeds!)

    private struct FileSyncStats {
        var uploaded = 0
        var downloaded = 0
        var prunedRemote = 0
        var prunedLocal = 0
    }

    private func syncFilesAfterVerifiedDatabase(
        client: any WebDAVTransport,
        remoteFilesDir: String,
        remoteCoversDir: String,
        pruneRemoteOrphans: Bool,
        pruneLocalOrphans: Bool
    ) async throws -> FileSyncStats {
        var stats = FileSyncStats()
        let activeBooks = try await bookRepository.fetchAll(includeDeleted: false)
        let fm = FileManager.default
        try storage.ensureDirectoriesExist()

        let remoteBookItems = try await client.listDirectory(remotePath: remoteFilesDir).filter { !$0.isDirectory }
        let remoteCoverItems = try await client.listDirectory(remotePath: remoteCoversDir).filter { !$0.isDirectory }
        let remoteBookNames = Set(remoteBookItems.map(\.name))
        let remoteCoverNames = Set(remoteCoverItems.map(\.name))

        var expectedBookNames: Set<String> = []
        var expectedCoverNames: Set<String> = []

        let totalOps = max(1, activeBooks.count)
        var processed = 0

        for book in activeBooks {
            try Task.checkCancellation()
            let bookFileURL = book.resolvedFileURL(storage: storage)
            let bookFileName = bookFileURL.lastPathComponent
            if !bookFileName.isEmpty {
                expectedBookNames.insert(bookFileName)
                // Upload local book if missing on cloud (do NOT auto-download all remote books to preserve cloud-only space saving!)
                if fm.fileExists(atPath: bookFileURL.path) && !remoteBookNames.contains(bookFileName) {
                    activeUploadingBookIds.insert(book.id)
                    defer { activeUploadingBookIds.remove(book.id) }
                    try await client.uploadFile(
                        from: bookFileURL,
                        to: "\(remoteFilesDir)/\(bookFileName)",
                        contentType: "application/octet-stream"
                    )
                    stats.uploaded += 1
                }
            }

            // Bidirectional sync for lightweight book covers
            if let coverURL = book.resolvedCoverURL(storage: storage) {
                let coverName = coverURL.lastPathComponent
                if !coverName.isEmpty {
                    expectedCoverNames.insert(coverName)
                    let localExists = fm.fileExists(atPath: coverURL.path)
                    let remoteExists = remoteCoverNames.contains(coverName)
                    if localExists && !remoteExists {
                        try await client.uploadFile(
                            from: coverURL,
                            to: "\(remoteCoversDir)/\(coverName)",
                            contentType: guessImageContentType(coverName)
                        )
                        stats.uploaded += 1
                    } else if !localExists && remoteExists {
                        try await client.downloadFile(
                            remotePath: "\(remoteCoversDir)/\(coverName)",
                            to: coverURL
                        )
                        stats.downloaded += 1
                    }
                }
            }

            processed += 1
            let progress = 0.50 + 0.40 * (Double(processed) / Double(totalOps))
            updateState(
                phase: .syncingFiles,
                isSyncing: true,
                message: "正在同步文件（\(processed)/\(activeBooks.count)）…",
                progress: progress,
                completedFiles: processed,
                totalFiles: activeBooks.count
            )
        }

        // Prune REMOTE orphans ONLY on authoritative upload / MERGE_BOTH when activeBooks is non-empty
        if pruneRemoteOrphans && !activeBooks.isEmpty {
            for item in remoteBookItems where !expectedBookNames.contains(item.name) {
                try? await client.delete(remotePath: "\(remoteFilesDir)/\(item.name)")
                stats.prunedRemote += 1
            }
            for item in remoteCoverItems where !expectedCoverNames.contains(item.name) {
                try? await client.delete(remotePath: "\(remoteCoversDir)/\(item.name)")
                stats.prunedRemote += 1
            }
        }

        // Prune LOCAL orphans ONLY on download / MERGE_BOTH when activeBooks is non-empty
        if pruneLocalOrphans && !activeBooks.isEmpty {
            if let localFiles = try? fm.contentsOfDirectory(at: storage.filesDirectory, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles]) {
                for url in localFiles where !expectedBookNames.contains(url.lastPathComponent) {
                    try? fm.removeItem(at: url)
                    stats.prunedLocal += 1
                }
            }
            if let localCovers = try? fm.contentsOfDirectory(at: storage.coversDirectory, includingPropertiesForKeys: nil, options: [.skipsHiddenFiles]) {
                for url in localCovers where !expectedCoverNames.contains(url.lastPathComponent) {
                    try? fm.removeItem(at: url)
                    stats.prunedLocal += 1
                }
            }
        }

        state.remoteBookCount = remoteBookNames.union(expectedBookNames).count
        return stats
    }

    // MARK: - Cloud-Only Storage Saving & On-Demand Download

    /// Computes per-book sync status (`.localOnly`, `.remoteOnly`, `.both`, `.nonExistent`, `.downloading`, `.uploading`).
    public func syncStatus(
        for books: [Book],
        config: WebDAVConfig?,
        passwordOverride: String? = nil
    ) async throws -> [Int64: BookSyncStatus] {
        let fm = FileManager.default
        var remoteFileNames: Set<String> = []

        if let config, config.enabled, !config.url.isEmpty {
            if let client = try? makeTransport(config: config, passwordOverride: passwordOverride) {
                let remoteFilesDir = config.remotePath("data/file")
                let items = (try? await client.listDirectory(remotePath: remoteFilesDir)) ?? []
                remoteFileNames = Set(items.filter { !$0.isDirectory }.map(\.name))
            }
        }

        var result: [Int64: BookSyncStatus] = [:]
        for book in books {
            if activeDownloadingBookIds.contains(book.id) {
                result[book.id] = .downloading
                continue
            }
            if activeUploadingBookIds.contains(book.id) {
                result[book.id] = .uploading
                continue
            }
            let localURL = book.resolvedFileURL(storage: storage)
            let existsLocally = fm.fileExists(atPath: localURL.path)
            let existsRemotely = remoteFileNames.contains(localURL.lastPathComponent)

            switch (existsLocally, existsRemotely) {
            case (true, true): result[book.id] = .both
            case (true, false): result[book.id] = .localOnly
            case (false, true): result[book.id] = .remoteOnly
            case (false, false): result[book.id] = .nonExistent
            }
        }
        return result
    }

    /// Releases local disk space for a book by deleting its local ebook file while keeping its DB record and cover.
    /// If `verifyCloudCopy` is true and WebDAV is configured, ensures the remote copy exists before deleting locally!
    public func releaseLocalBook(
        _ book: Book,
        config: WebDAVConfig? = nil,
        verifyCloudCopy: Bool = true,
        passwordOverride: String? = nil
    ) async throws {
        let localURL = book.resolvedFileURL(storage: storage)
        let fileName = localURL.lastPathComponent
        let fm = FileManager.default
        guard fm.fileExists(atPath: localURL.path) else { return }

        if verifyCloudCopy, let config, config.enabled {
            let client = try makeTransport(config: config, passwordOverride: passwordOverride)
            let remoteFilesDir = config.remotePath("data/file")
            let remotePath = "\(remoteFilesDir)/\(fileName)"
            let lookup = try await client.readProps(remotePath: remotePath)
            if case .notFound = lookup {
                // Upload before releasing so the user never loses their only copy!
                activeUploadingBookIds.insert(book.id)
                defer { activeUploadingBookIds.remove(book.id) }
                try await ensureRemoteDirectory(remoteFilesDir, client: client)
                try await client.uploadFile(from: localURL, to: remotePath, contentType: "application/octet-stream")
            }
        }

        try fm.removeItem(at: localURL)
    }

    /// Downloads a cloud-only book file on demand from WebDAV into local `storage.filesDirectory`.
    @discardableResult
    public func downloadBookOnDemand(
        _ book: Book,
        config: WebDAVConfig,
        passwordOverride: String? = nil
    ) async throws -> URL {
        let localURL = book.resolvedFileURL(storage: storage)
        if FileManager.default.fileExists(atPath: localURL.path) {
            return localURL
        }

        let fileName = localURL.lastPathComponent
        let client = try makeTransport(config: config, passwordOverride: passwordOverride)
        let remotePath = "\(config.remotePath("data/file"))/\(fileName)"

        activeDownloadingBookIds.insert(book.id)
        defer { activeDownloadingBookIds.remove(book.id) }

        let lookup = try await client.readProps(remotePath: remotePath)
        guard case .found = lookup else {
            throw SyncError.bookFileUnavailableRemotely(fileName)
        }

        try await client.downloadFile(remotePath: remotePath, to: localURL)
        return localURL
    }

    // MARK: - Helpers

    private func ensureRemoteDirectory(_ remotePath: String, client: any WebDAVTransport) async throws {
        let trimmed = remotePath.trimmingCharacters(in: CharacterSet(charactersIn: "/ \t\r\n"))
        guard !trimmed.isEmpty else { return }
        let lookup = try await client.readProps(remotePath: trimmed)
        if case .found = lookup {
            return
        }
        try await client.createDirectory(remotePath: trimmed, recursive: true)
    }

    private func persistSyncedBaseline(
        remoteETag: String?,
        remoteModified: Date?,
        syncedLocalRevision: Int64,
        serverKey: String,
        syncDate: Date
    ) {
        var baseline = baselineStore.loadBaseline()
        let cleanedETag = remoteETag?.trimmingCharacters(in: .whitespacesAndNewlines)
        baseline.lastSyncedRemoteETag = (cleanedETag?.isEmpty == false) ? cleanedETag : nil
        baseline.lastSyncedRemoteModified = remoteModified
        baseline.lastSyncedLocalRevision = syncedLocalRevision
        baseline.lastSyncedServerKey = serverKey
        baseline.lastSyncDate = syncDate
        baselineStore.saveBaseline(baseline)
    }

    private func updateLastSyncTimestamp(_ date: Date) {
        var baseline = baselineStore.loadBaseline()
        baseline.lastSyncDate = date
        baselineStore.saveBaseline(baseline)
    }

    private func makeTransport(config: WebDAVConfig, passwordOverride: String?) throws -> any WebDAVTransport {
        let trimmedURL = config.url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedURL.isEmpty else {
            throw SyncError.notConfigured
        }
        let password = passwordOverride ?? config.resolvedPassword(using: keychain) ?? ""
        if let transportFactory {
            return try transportFactory(config, password)
        }
        return try WebDAVClient(
            baseURLString: trimmedURL,
            username: config.username,
            password: password,
            sessionFactory: sessionFactory
        )
    }

    private func guessImageContentType(_ fileName: String) -> String {
        switch URL(fileURLWithPath: fileName).pathExtension.lowercased() {
        case "png": return "image/png"
        case "webp": return "image/webp"
        case "gif": return "image/gif"
        default: return "image/jpeg"
        }
    }

    private func updateState(
        phase: SyncPhase,
        isSyncing: Bool,
        message: String,
        progress: Double,
        completedFiles: Int? = nil,
        totalFiles: Int? = nil,
        error: String? = nil
    ) {
        state.phase = phase
        state.isSyncing = isSyncing
        state.message = message
        state.progress = min(max(progress, 0.0), 1.0)
        if let completedFiles { state.completedFiles = completedFiles }
        if let totalFiles { state.totalFiles = totalFiles }
        state.errorMessage = error
        onStateChanged?(state)
    }
}
