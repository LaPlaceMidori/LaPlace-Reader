import Foundation
import LaPlaceCore

/// Abstraction over `WebDAVClient` enabling deterministic unit tests of `SyncCoordinator`
/// (including verifying empty-library guard, atomic upload, and abort-without-pruning on DB failure).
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
        case .remoteDatabaseEmpty:
            return "云端数据库包含 0 本书，为防止覆盖本地书库已拒绝恢复。"
        case .conflictRequiresDecision(let local, let remote):
            return "检测到同步冲突（本地：\(ISO8601DateHelper.string(from: local))，云端：\(ISO8601DateHelper.string(from: remote))），请选择“上传覆盖”或“下载覆盖”。"
        case .databaseDownloadFailed(let detail):
            return "云端数据库下载或校验失败（已安全中止，未清理任何文件）：\(detail)"
        case .bookFileUnavailableRemotely(let name):
            return "WebDAV 服务器上未找到书籍文件“\(name)”。"
        }
    }
}

public struct SyncOutcome: Sendable, Equatable {
    public let directionExecuted: SyncDirection?
    public let uploadedFiles: Int
    public let downloadedFiles: Int
    public let prunedRemoteFiles: Int
    public let prunedLocalFiles: Int
    public let skippedDueToFreshness: Bool
    public let completedAt: Date

    public init(
        directionExecuted: SyncDirection?,
        uploadedFiles: Int = 0,
        downloadedFiles: Int = 0,
        prunedRemoteFiles: Int = 0,
        prunedLocalFiles: Int = 0,
        skippedDueToFreshness: Bool = false,
        completedAt: Date = Date()
    ) {
        self.directionExecuted = directionExecuted
        self.uploadedFiles = uploadedFiles
        self.downloadedFiles = downloadedFiles
        self.prunedRemoteFiles = prunedRemoteFiles
        self.prunedLocalFiles = prunedLocalFiles
        self.skippedDueToFreshness = skippedDueToFreshness
        self.completedAt = completedAt
    }
}

/// Thread-safe WebDAV synchronization coordinator (`actor`).
///
/// Fixes EVERY P0/P1 sync bug from the Anx Reader audit:
/// 1. Actor serialization guarantees zero concurrent sync races (no premature `isSyncing = false`).
/// 2. Empty-library upload guard rejects uploading when local non-deleted book count == 0.
/// 3. Atomic remote DB upload: writes to `<base>/database.tmp.db` and `MOVE`s to `<base>/database.db`
///    (fallback direct `PUT` overwrite if server lacks `MOVE` — NEVER deletes remote DB before uploading!).
/// 4. Explicit 404 vs network error in `readProps` (network failure never masquerades as missing remote DB).
/// 5. Safe DB download: integrity check + non-deleted book count > 0 + local backup + WAL cleanup + atomic replace.
///    **CRITICAL**: If DB download or verification fails, ABORTS IMMEDIATELY without running file pruning!
/// 6. Cloud-only storage saving (`releaseLocalBook`, `downloadBookOnDemand`, `syncStatus`).
public actor SyncCoordinator {
    private let database: DatabaseManager
    private let bookRepository: BookRepository
    private let storage: AppStoragePaths
    private let keychain: KeychainStore
    private let sessionFactory: NetworkSessionFactory
    private let transportFactory: (@Sendable (WebDAVConfig, String) throws -> any WebDAVTransport)?

    private var state = SyncStateSnapshot()
    private var lastSyncTime: Date?
    private var activeDownloadingBookIds: Set<Int64> = []
    private var activeUploadingBookIds: Set<Int64> = []
    private var onStateChanged: (@Sendable (SyncStateSnapshot) -> Void)?

    public init(
        database: DatabaseManager,
        storage: AppStoragePaths = .shared,
        keychain: KeychainStore = .shared,
        sessionFactory: NetworkSessionFactory = NetworkSessionFactory(),
        lastSyncTime: Date? = nil,
        transportFactory: (@Sendable (WebDAVConfig, String) throws -> any WebDAVTransport)? = nil
    ) {
        self.database = database
        self.bookRepository = BookRepository(db: database)
        self.storage = storage
        self.keychain = keychain
        self.sessionFactory = sessionFactory
        self.lastSyncTime = lastSyncTime
        self.transportFactory = transportFactory
    }

    public func setStateObserver(_ observer: (@Sendable (SyncStateSnapshot) -> Void)?) {
        self.onStateChanged = observer
    }

    public func currentState() -> SyncStateSnapshot {
        state
    }

    public func setLastSyncTime(_ date: Date?) {
        self.lastSyncTime = date
        state.lastSyncTime = date
    }

    /// Tests WebDAV connection and credentials.
    public func testConnection(config: WebDAVConfig, passwordOverride: String? = nil) async throws {
        let client = try makeTransport(config: config, passwordOverride: passwordOverride)
        try await client.testConnection()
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
            let client = try makeTransport(config: config, passwordOverride: passwordOverride)
            let remoteBase = normalizedRemoteBase(config.remoteBasePath)
            let remoteDBPath = "\(remoteBase)/database.db"
            let remoteTmpDBPath = "\(remoteBase)/database.tmp.db"
            let remoteFilesDir = "\(remoteBase)/data/file"
            let remoteCoversDir = "\(remoteBase)/data/cover"

            // Ensure remote folder hierarchy exists
            try await client.createDirectory(remotePath: remoteBase, recursive: true)
            try await client.createDirectory(remotePath: remoteFilesDir, recursive: true)
            try await client.createDirectory(remotePath: remoteCoversDir, recursive: true)

            // Step 1: Inspect remote DB properties (distinguishing 404 vs network failure!)
            updateState(phase: .syncingDatabase, isSyncing: true, message: "正在检查云端数据库…", progress: 0.15)
            let remoteLookup = try await client.readProps(remotePath: remoteDBPath)
            let localBookCount = try await bookRepository.countNonDeleted()
            let localModified = await database.latestModificationDate()

            let resolvedDirection: SyncDirection?
            switch direction {
            case .upload:
                if NotesJSONPayload.shouldRejectEmptyLibraryUpload(nonDeletedBookCount: localBookCount, direction: .upload) {
                    throw SyncError.emptyLocalLibraryUploadRejected
                }
                resolvedDirection = .upload

            case .download:
                switch remoteLookup {
                case .notFound:
                    throw SyncError.databaseDownloadFailed("云端数据库“\(remoteDBPath)”尚不存在。")
                case .found:
                    resolvedDirection = .download
                }

            case .both:
                switch remoteLookup {
                case .notFound:
                    // Remote DB genuinely does not exist (HTTP 404) -> upload local if non-empty
                    if NotesJSONPayload.shouldRejectEmptyLibraryUpload(nonDeletedBookCount: localBookCount, direction: .upload) {
                        throw SyncError.emptyLocalLibraryUploadRejected
                    }
                    resolvedDirection = .upload

                case .found(let remoteRes):
                    let remoteMod = remoteRes.lastModified ?? .distantPast
                    let delta = abs(localModified.timeIntervalSince(remoteMod))

                    if localBookCount == 0 {
                        // Empty local library + existing remote DB -> always download!
                        resolvedDirection = .download
                    } else if delta < 5.0 {
                        // Timestamps within 5s tolerance -> database already in sync
                        resolvedDirection = nil
                    } else if let lastSync = lastSyncTime {
                        let localChanged = localModified.timeIntervalSince(lastSync) > 5.0
                        let remoteChanged = remoteMod.timeIntervalSince(lastSync) > 5.0
                        if localChanged && remoteChanged {
                            updateState(
                                phase: .conflict,
                                isSyncing: false,
                                message: "同步冲突：本地与云端均有更新。",
                                progress: 0.0,
                                error: SyncError.conflictRequiresDecision(localModified: localModified, remoteModified: remoteMod).localizedDescription
                            )
                            throw SyncError.conflictRequiresDecision(localModified: localModified, remoteModified: remoteMod)
                        } else if remoteChanged {
                            resolvedDirection = .download
                        } else if localChanged {
                            resolvedDirection = .upload
                        } else {
                            resolvedDirection = (localModified >= remoteMod) ? .upload : .download
                        }
                    } else {
                        resolvedDirection = (localModified >= remoteMod) ? .upload : .download
                    }
                }
            }

            // Step 2: Execute Database Sync (MUST succeed before any file pruning runs!)
            if resolvedDirection == .upload {
                try await uploadDatabaseAtomically(
                    client: client,
                    remoteDBPath: remoteDBPath,
                    remoteTmpDBPath: remoteTmpDBPath
                )
            } else if resolvedDirection == .download {
                try await downloadAndVerifyDatabase(
                    client: client,
                    remoteDBPath: remoteDBPath
                )
            }

            // Step 3: Synchronize book files & covers ONLY AFTER DB sync succeeded!
            updateState(phase: .syncingFiles, isSyncing: true, message: "正在同步书库文件…", progress: 0.50)
            let fileStats = try await syncFilesAfterVerifiedDatabase(
                client: client,
                remoteFilesDir: remoteFilesDir,
                remoteCoversDir: remoteCoversDir,
                allowPruneOrphans: allowPruneOrphans
            )

            let finishedAt = Date()
            self.lastSyncTime = finishedAt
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

    // MARK: - File Sync & Pruning (ONLY runs after DB sync succeeds!)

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
        allowPruneOrphans: Bool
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
                            contentType: "image/jpeg"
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

        // Prune orphaned remote & local files ONLY when DB is verified non-empty and pruning is enabled
        if allowPruneOrphans && !activeBooks.isEmpty {
            for item in remoteBookItems where !expectedBookNames.contains(item.name) {
                try? await client.delete(remotePath: "\(remoteFilesDir)/\(item.name)")
                stats.prunedRemote += 1
            }
            for item in remoteCoverItems where !expectedCoverNames.contains(item.name) {
                try? await client.delete(remotePath: "\(remoteCoversDir)/\(item.name)")
                stats.prunedRemote += 1
            }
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
                let remoteFilesDir = "\(normalizedRemoteBase(config.remoteBasePath))/data/file"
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
            let remotePath = "\(normalizedRemoteBase(config.remoteBasePath))/data/file/\(fileName)"
            let lookup = try await client.readProps(remotePath: remotePath)
            if case .notFound = lookup {
                // Upload before releasing so the user never loses their only copy!
                activeUploadingBookIds.insert(book.id)
                defer { activeUploadingBookIds.remove(book.id) }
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
        let remotePath = "\(normalizedRemoteBase(config.remoteBasePath))/data/file/\(fileName)"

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

    private func normalizedRemoteBase(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: CharacterSet(charactersIn: "/ "))
        return trimmed.isEmpty ? "anx" : trimmed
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
