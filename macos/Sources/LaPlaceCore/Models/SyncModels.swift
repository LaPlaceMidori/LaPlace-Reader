import Foundation

public enum SyncDirection: String, Codable, CaseIterable, Hashable, Sendable {
    case both
    case upload
    case download

    public var displayName: String {
        switch self {
        case .both: return "双向同步"
        case .upload: return "仅上传"
        case .download: return "仅下载"
        }
    }
}

public enum SyncConflictChoice: String, Codable, CaseIterable, Hashable, Sendable {
    case useLocal
    case useRemote
    case mergeBoth
    case cancel

    public var displayName: String {
        switch self {
        case .useLocal: return "以本地为准（上传）"
        case .useRemote: return "以云端为准（下载）"
        case .mergeBoth: return "智能合并"
        case .cancel: return "取消"
        }
    }
}

/// External synchronization baseline persisted outside SQLite (e.g. in `SyncPreferences` / UserDefaults).
public struct SyncBaseline: Codable, Hashable, Sendable {
    public var lastSyncedRemoteETag: String?
    public var lastSyncedRemoteModified: Date?
    public var localDataRevision: Int64
    public var lastSyncedLocalRevision: Int64
    public var lastSyncedServerKey: String?
    public var lastSyncDate: Date?

    public init(
        lastSyncedRemoteETag: String? = nil,
        lastSyncedRemoteModified: Date? = nil,
        localDataRevision: Int64 = 0,
        lastSyncedLocalRevision: Int64 = 0,
        lastSyncedServerKey: String? = nil,
        lastSyncDate: Date? = nil
    ) {
        self.lastSyncedRemoteETag = lastSyncedRemoteETag
        self.lastSyncedRemoteModified = lastSyncedRemoteModified
        self.localDataRevision = localDataRevision
        self.lastSyncedLocalRevision = lastSyncedLocalRevision
        self.lastSyncedServerKey = lastSyncedServerKey
        self.lastSyncDate = lastSyncDate
    }
}

/// Thread-safe external storage for sync baseline state (NEVER stored inside SQLite).
public protocol SyncBaselineStore: AnyObject, Sendable {
    func loadBaseline() -> SyncBaseline
    func saveBaseline(_ baseline: SyncBaseline)
    @discardableResult
    func incrementLocalDataRevision() -> Int64
    func currentLocalDataRevision() -> Int64
}

/// Default in-memory `SyncBaselineStore` suitable for unit tests and ephemeral coordinators.
public final class InMemorySyncBaselineStore: SyncBaselineStore, @unchecked Sendable {
    private let lock = NSLock()
    private var baseline: SyncBaseline

    public init(initial: SyncBaseline = SyncBaseline()) {
        self.baseline = initial
    }

    public func loadBaseline() -> SyncBaseline {
        lock.lock()
        defer { lock.unlock() }
        return baseline
    }

    public func saveBaseline(_ next: SyncBaseline) {
        lock.lock()
        defer { lock.unlock() }
        var merged = next
        // Preserve monotonic localDataRevision if a user mutation happened concurrently during sync.
        merged.localDataRevision = max(baseline.localDataRevision, next.localDataRevision)
        baseline = merged
    }

    @discardableResult
    public func incrementLocalDataRevision() -> Int64 {
        lock.lock()
        defer { lock.unlock() }
        baseline.localDataRevision += 1
        return baseline.localDataRevision
    }

    public func currentLocalDataRevision() -> Int64 {
        lock.lock()
        defer { lock.unlock() }
        return baseline.localDataRevision
    }
}

public enum SyncTrigger: String, Codable, CaseIterable, Hashable, Sendable {
    case manual
    case auto
    case launch
    case background

    public var displayName: String {
        switch self {
        case .manual: return "手动"
        case .auto: return "自动"
        case .launch: return "启动时"
        case .background: return "后台"
        }
    }
}

public enum BookSyncStatus: String, Codable, CaseIterable, Hashable, Sendable {
    case localOnly
    case remoteOnly
    case both
    case nonExistent
    case downloading
    case uploading

    public var displayName: String {
        switch self {
        case .localOnly: return "仅本地"
        case .remoteOnly: return "仅云端"
        case .both: return "已同步"
        case .nonExistent: return "文件缺失"
        case .downloading: return "下载中"
        case .uploading: return "上传中"
        }
    }
}

public struct WebDAVConfig: Codable, Hashable, Sendable {
    public var url: String
    public var username: String
    public var passwordKeyRef: String
    public var enabled: Bool
    public var remoteBasePath: String

    public init(
        url: String = "",
        username: String = "",
        passwordKeyRef: String = "sync.webdav.password",
        enabled: Bool = false,
        remoteBasePath: String = "anx"
    ) {
        self.url = url
        self.username = username
        self.passwordKeyRef = passwordKeyRef
        self.enabled = enabled
        self.remoteBasePath = remoteBasePath
    }

    public func resolvedPassword(using keychain: KeychainStore = .shared) -> String? {
        try? keychain.getString(forKey: passwordKeyRef)
    }

    /// Resolves the effective remote base directory relative to `url`.
    /// - Trims `/` and whitespace from `remoteBasePath`.
    /// - Returns `""` when empty (allowing `url` itself to be the sync root without forcing `"anx"`).
    /// - Deduplicates when `url`'s decoded path already equals or ends with `"/<trimmedBase>"`,
    ///   e.g. `https://host/onedrive/Backup/LaPlace-Reader` + `LaPlace-Reader` -> `""`.
    public var effectiveRemoteBasePath: String {
        let trimmedBase = remoteBasePath.trimmingCharacters(in: CharacterSet(charactersIn: "/ \t\r\n"))
        guard !trimmedBase.isEmpty else { return "" }

        let trimmedURL = url.trimmingCharacters(in: .whitespacesAndNewlines)
        let rawPath: String
        if let parsed = URL(string: trimmedURL) {
            rawPath = parsed.path
        } else if let encoded = trimmedURL.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
                  let parsed = URL(string: encoded) {
            rawPath = parsed.path
        } else {
            rawPath = ""
        }

        let urlPath = rawPath.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        if urlPath == trimmedBase || urlPath.hasSuffix("/\(trimmedBase)") {
            return ""
        }
        return trimmedBase
    }

    /// Backwards-compatible alias for `effectiveRemoteBasePath`.
    public var normalizedRemoteBasePath: String {
        effectiveRemoteBasePath
    }

    /// Joins `effectiveRemoteBasePath` with a relative path (e.g. `"database.db"`, `"data/file"`).
    /// When `effectiveRemoteBasePath` is empty, returns the cleaned relative path directly.
    public func remotePath(_ relativePath: String) -> String {
        let cleanRelative = relativePath.trimmingCharacters(in: CharacterSet(charactersIn: "/ \t\r\n"))
        let base = effectiveRemoteBasePath
        if base.isEmpty {
            return cleanRelative
        }
        if cleanRelative.isEmpty {
            return base
        }
        return "\(base)/\(cleanRelative)"
    }

    /// Formats the exact full remote URL string for a relative sync path.
    public func resolvedURLString(for relativePath: String) -> String {
        let trimmedURL = url.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmedURL.isEmpty else { return "" }

        var cleanURL = trimmedURL
        while cleanURL.hasSuffix("/") && !cleanURL.hasSuffix("://") {
            cleanURL.removeLast()
        }

        let fullRelative = remotePath(relativePath)
        if var parsed = URL(string: cleanURL),
           let scheme = parsed.scheme?.lowercased(),
           (scheme == "http" || scheme == "https"),
           parsed.host != nil {
            if !fullRelative.isEmpty {
                for comp in fullRelative.split(separator: "/").map(String.init) {
                    parsed.appendPathComponent(comp, isDirectory: false)
                }
            }
            return parsed.absoluteString
        }

        let baseClean = cleanURL.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard !fullRelative.isEmpty else { return baseClean }
        return "\(baseClean)/\(fullRelative)"
    }

    /// Exact full remote URL string for the synced database (`https://.../database.db`).
    public var resolvedDatabaseURLString: String {
        resolvedURLString(for: "database.db")
    }

    /// Canonical server identity key used to invalidate stale baselines when switching WebDAV endpoints/accounts/paths.
    public var serverKey: String {
        let trimmedURL = url
            .trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        let trimmedUser = username.trimmingCharacters(in: .whitespacesAndNewlines)
        return "\(trimmedURL)|\(trimmedUser)|\(effectiveRemoteBasePath)"
    }
}

public enum SyncPhase: String, Codable, CaseIterable, Hashable, Sendable {
    case idle
    case connecting
    case syncingDatabase
    case syncingFiles
    case conflict
    case completed
    case failed

    public var displayName: String {
        switch self {
        case .idle: return "空闲"
        case .connecting: return "正在连接"
        case .syncingDatabase: return "正在同步数据库"
        case .syncingFiles: return "正在同步文件"
        case .conflict: return "同步冲突"
        case .completed: return "同步完成"
        case .failed: return "同步失败"
        }
    }
}

public struct SyncStateSnapshot: Codable, Hashable, Sendable {
    public var phase: SyncPhase
    public var isSyncing: Bool
    public var message: String
    public var progress: Double
    public var completedFiles: Int
    public var totalFiles: Int
    public var lastSyncTime: Date?
    public var errorMessage: String?
    public var localBookCount: Int
    public var remoteBookCount: Int

    public init(
        phase: SyncPhase = .idle,
        isSyncing: Bool = false,
        message: String = "",
        progress: Double = 0.0,
        completedFiles: Int = 0,
        totalFiles: Int = 0,
        lastSyncTime: Date? = nil,
        errorMessage: String? = nil,
        localBookCount: Int = 0,
        remoteBookCount: Int = 0
    ) {
        self.phase = phase
        self.isSyncing = isSyncing
        self.message = message
        self.progress = min(max(progress, 0.0), 1.0)
        self.completedFiles = completedFiles
        self.totalFiles = totalFiles
        self.lastSyncTime = lastSyncTime
        self.errorMessage = errorMessage
        self.localBookCount = localBookCount
        self.remoteBookCount = remoteBookCount
    }
}

public struct RemoteFileInfo: Codable, Hashable, Sendable {
    public var path: String
    public var name: String
    public var isDirectory: Bool
    public var size: Int64
    public var modifiedDate: Date?
    public var etag: String?

    public init(
        path: String,
        name: String,
        isDirectory: Bool = false,
        size: Int64 = 0,
        modifiedDate: Date? = nil,
        etag: String? = nil
    ) {
        self.path = path
        self.name = name
        self.isDirectory = isDirectory
        self.size = size
        self.modifiedDate = modifiedDate
        self.etag = etag
    }
}

public enum NotesJSONMatchKind: String, Codable, Hashable, Sendable {
    case exactMd5
    case fuzzyTitleAuthor
    case none
}

public struct NotesJSONBookFingerprint: Codable, Hashable, Sendable {
    public var fileMd5: String?
    public var title: String
    public var author: String
    public var fileSize: Int64?
    public var fileName: String?

    public init(
        fileMd5: String? = nil,
        title: String,
        author: String = "",
        fileSize: Int64? = nil,
        fileName: String? = nil
    ) {
        self.fileMd5 = fileMd5
        self.title = title
        self.author = author
        self.fileSize = fileSize
        self.fileName = fileName
    }

    public init(book: Book) {
        self.fileMd5 = book.fileMd5
        self.title = book.title
        self.author = book.author
        self.fileSize = book.fileSize > 0 ? book.fileSize : nil
        self.fileName = book.filePath.isEmpty ? nil : URL(fileURLWithPath: book.filePath).lastPathComponent
    }

    public func match(against target: Book) -> NotesJSONMatchKind {
        let fpMd5 = fileMd5?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        let targetMd5 = target.fileMd5?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !fpMd5.isEmpty && !targetMd5.isEmpty && fpMd5.caseInsensitiveCompare(targetMd5) == .orderedSame {
            return .exactMd5
        }

        let fpTitle = title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let fpAuthor = author.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let targetTitle = target.title.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let targetAuthor = target.author.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        if !fpTitle.isEmpty && !targetTitle.isEmpty && fpTitle == targetTitle && fpAuthor == targetAuthor {
            return .fuzzyTitleAuthor
        }
        return .none
    }
}

public struct NotesJSONItem: Codable, Hashable, Sendable {
    public var cfi: String
    public var chapter: String
    public var type: String
    public var color: String
    public var content: String
    public var readerNote: String?
    public var createTime: String?
    public var updateTime: String

    public init(
        cfi: String,
        chapter: String = "",
        type: String = "highlight",
        color: String = "FFD54F",
        content: String,
        readerNote: String? = nil,
        createTime: String? = nil,
        updateTime: String
    ) {
        self.cfi = cfi
        self.chapter = chapter
        self.type = type
        self.color = color
        self.content = content
        self.readerNote = readerNote
        self.createTime = createTime
        self.updateTime = updateTime
    }

    public init(note: BookNote) {
        self.cfi = note.location
        self.chapter = note.chapter
        self.type = note.type.rawValue
        self.color = note.colorHex
        self.content = note.content
        self.readerNote = note.readerNote
        self.createTime = ISO8601DateHelper.string(from: note.createTime)
        self.updateTime = ISO8601DateHelper.string(from: note.updateTime)
    }

    public func toBookNote(bookId: Int64) -> BookNote {
        let noteType = BookNoteType.from(type)
        let created = createTime.flatMap { ISO8601DateHelper.date(from: $0) } ?? Date()
        let updated = ISO8601DateHelper.date(from: updateTime) ?? created
        return BookNote(
            id: 0,
            bookId: bookId,
            content: content,
            location: cfi,
            chapter: chapter,
            type: noteType,
            colorHex: color,
            readerNote: readerNote,
            createTime: created,
            updateTime: updated
        )
    }
}

public struct NotesJSONPayload: Codable, Hashable, Sendable {
    public var version: Int
    public var book: NotesJSONBookFingerprint
    public var notes: [NotesJSONItem]

    public init(
        version: Int = 1,
        book: NotesJSONBookFingerprint,
        notes: [NotesJSONItem]
    ) {
        self.version = version
        self.book = book
        self.notes = notes
    }

    public static func build(book: Book, notes: [BookNote]) -> NotesJSONPayload {
        NotesJSONPayload(
            version: 1,
            book: NotesJSONBookFingerprint(book: book),
            notes: notes.map { NotesJSONItem(note: $0) }
        )
    }

    public func encodePrettyJSON() throws -> Data {
        let encoder = JSONEncoder()
        encoder.outputFormatting = [.prettyPrinted, .sortedKeys]
        return try encoder.encode(self)
    }

    public static func decode(from data: Data) throws -> NotesJSONPayload {
        try JSONDecoder().decode(NotesJSONPayload.self, from: data)
    }

    /// Guard against overwriting a remote cloud database with an empty local library.
    public static func shouldRejectEmptyLibraryUpload(
        nonDeletedBookCount: Int,
        direction: SyncDirection
    ) -> Bool {
        guard direction == .upload || direction == .both else { return false }
        return nonDeletedBookCount <= 0
    }
}

public enum ISO8601DateHelper {
    public static func string(from date: Date) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.string(from: date)
    }

    public static func date(from string: String) -> Date? {
        let trimmed = string.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return nil }

        let fractional = ISO8601DateFormatter()
        fractional.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        if let d = fractional.date(from: trimmed) { return d }

        let standard = ISO8601DateFormatter()
        standard.formatOptions = [.withInternetDateTime]
        if let d = standard.date(from: trimmed) { return d }

        // Legacy SQLite datetime('now') or Dart DateTime.toIso8601String() without timezone
        let fallbackFormats = [
            "yyyy-MM-dd'T'HH:mm:ss.SSSSSS",
            "yyyy-MM-dd'T'HH:mm:ss.SSS",
            "yyyy-MM-dd'T'HH:mm:ss",
            "yyyy-MM-dd HH:mm:ss"
        ]
        let df = DateFormatter()
        df.locale = Locale(identifier: "en_US_POSIX")
        df.timeZone = TimeZone(secondsFromGMT: 0)
        for fmt in fallbackFormats {
            df.dateFormat = fmt
            if let d = df.date(from: trimmed) { return d }
        }
        return nil
    }
}
