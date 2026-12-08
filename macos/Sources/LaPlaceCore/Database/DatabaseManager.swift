import Foundation
import SQLite3

public enum DatabaseError: Error, LocalizedError, Sendable {
    case openFailed(path: String, code: Int32, message: String)
    case prepareFailed(sql: String, code: Int32, message: String)
    case stepFailed(sql: String, code: Int32, message: String)
    case execFailed(sql: String, code: Int32, message: String)
    case integrityCheckFailed(details: String)
    case invalidDatabaseFile(reason: String)
    case notOpen

    public var errorDescription: String? {
        switch self {
        case .openFailed(let path, let code, let message):
            return "打开 SQLite 数据库失败（\(path)，错误码 \(code)）：\(message)"
        case .prepareFailed(let sql, let code, let message):
            return "SQLite 语句预处理失败（错误码 \(code)）：\(message) | SQL: \(sql)"
        case .stepFailed(let sql, let code, let message):
            return "SQLite 语句执行失败（错误码 \(code)）：\(message) | SQL: \(sql)"
        case .execFailed(let sql, let code, let message):
            return "SQLite 执行失败（错误码 \(code)）：\(message) | SQL: \(sql)"
        case .integrityCheckFailed(let details):
            return "SQLite 完整性校验失败：\(details)"
        case .invalidDatabaseFile(let reason):
            return "无效的 SQLite 数据库文件：\(reason)"
        case .notOpen:
            return "数据库连接尚未打开"
        }
    }
}

public enum SQLiteValue: Sendable, Hashable {
    case null
    case integer(Int64)
    case real(Double)
    case text(String)
    case blob(Data)

    public static func from(_ value: Int?) -> SQLiteValue {
        guard let value else { return .null }
        return .integer(Int64(value))
    }

    public static func from(_ value: Int64?) -> SQLiteValue {
        guard let value else { return .null }
        return .integer(value)
    }

    public static func from(_ value: Double?) -> SQLiteValue {
        guard let value else { return .null }
        return .real(value)
    }

    public static func from(_ value: String?) -> SQLiteValue {
        guard let value else { return .null }
        return .text(value)
    }

    public static func from(_ value: Bool) -> SQLiteValue {
        .integer(value ? 1 : 0)
    }

    public static func from(_ date: Date?) -> SQLiteValue {
        guard let date else { return .null }
        return .text(ISO8601DateHelper.string(from: date))
    }
}

public struct SQLiteRow: Sendable {
    private let values: [String: SQLiteValue]

    public init(values: [String: SQLiteValue]) {
        self.values = values
    }

    public subscript(_ column: String) -> SQLiteValue? {
        values[column]
    }

    public func int64(_ column: String) -> Int64? {
        switch values[column] {
        case .integer(let v): return v
        case .real(let v): return Int64(v)
        case .text(let s): return Int64(s)
        default: return nil
        }
    }

    public func int(_ column: String) -> Int? {
        int64(column).map { Int($0) }
    }

    public func double(_ column: String) -> Double? {
        switch values[column] {
        case .real(let v): return v
        case .integer(let v): return Double(v)
        case .text(let s): return Double(s)
        default: return nil
        }
    }

    public func string(_ column: String) -> String? {
        switch values[column] {
        case .text(let s): return s
        case .integer(let v): return String(v)
        case .real(let v): return String(v)
        default: return nil
        }
    }

    public func bool(_ column: String) -> Bool {
        (int64(column) ?? 0) != 0
    }

    public func date(_ column: String) -> Date? {
        guard let raw = string(column) else { return nil }
        return ISO8601DateHelper.date(from: raw)
    }

    public func data(_ column: String) -> Data? {
        if case .blob(let d) = values[column] {
            return d
        }
        return nil
    }
}

private let sqliteTransient = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

/// Synchronous SQLite connection wrapper used exclusively inside DatabaseManager's actor isolation.
public final class SQLiteConnection {
    private var db: OpaquePointer?
    public let path: String

    public init(path: String, readOnly: Bool = false) throws {
        self.path = path
        var handle: OpaquePointer?
        let flags: Int32 = readOnly
            ? (SQLITE_OPEN_READONLY | SQLITE_OPEN_FULLMUTEX)
            : (SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX)
        let rc = sqlite3_open_v2(path, &handle, flags, nil)
        guard rc == SQLITE_OK, let opened = handle else {
            let msg = handle.map { String(cString: sqlite3_errmsg($0)) } ?? "未知错误"
            if let handle { sqlite3_close_v2(handle) }
            throw DatabaseError.openFailed(path: path, code: rc, message: msg)
        }
        self.db = opened
    }

    deinit {
        close()
    }

    public func close() {
        if let db {
            sqlite3_close_v2(db)
            self.db = nil
        }
    }

    public func executeRaw(_ sql: String) throws {
        guard let db else { throw DatabaseError.notOpen }
        var errMsg: UnsafeMutablePointer<CChar>?
        let rc = sqlite3_exec(db, sql, nil, nil, &errMsg)
        if rc != SQLITE_OK {
            let message = errMsg.map { String(cString: $0) } ?? String(cString: sqlite3_errmsg(db))
            if let errMsg { sqlite3_free(errMsg) }
            throw DatabaseError.execFailed(sql: sql, code: rc, message: message)
        }
    }

    public func execute(_ sql: String, arguments: [SQLiteValue] = []) throws {
        let stmt = try prepare(sql, arguments: arguments)
        defer { sqlite3_finalize(stmt) }
        let rc = sqlite3_step(stmt)
        if rc != SQLITE_DONE && rc != SQLITE_ROW {
            let message = db.map { String(cString: sqlite3_errmsg($0)) } ?? "执行步骤失败"
            throw DatabaseError.stepFailed(sql: sql, code: rc, message: message)
        }
    }

    @discardableResult
    public func insert(_ sql: String, arguments: [SQLiteValue] = []) throws -> Int64 {
        try execute(sql, arguments: arguments)
        guard let db else { throw DatabaseError.notOpen }
        return sqlite3_last_insert_rowid(db)
    }

    public func query(_ sql: String, arguments: [SQLiteValue] = []) throws -> [SQLiteRow] {
        let stmt = try prepare(sql, arguments: arguments)
        defer { sqlite3_finalize(stmt) }
        var rows: [SQLiteRow] = []
        let columnCount = sqlite3_column_count(stmt)
        var columnNames: [String] = []
        columnNames.reserveCapacity(Int(columnCount))
        for i in 0..<columnCount {
            if let namePtr = sqlite3_column_name(stmt, i) {
                columnNames.append(String(cString: namePtr))
            } else {
                columnNames.append("col_\(i)")
            }
        }

        while true {
            let rc = sqlite3_step(stmt)
            if rc == SQLITE_ROW {
                var dict: [String: SQLiteValue] = [:]
                dict.reserveCapacity(Int(columnCount))
                for i in 0..<columnCount {
                    let colType = sqlite3_column_type(stmt, i)
                    let value: SQLiteValue
                    switch colType {
                    case SQLITE_NULL:
                        value = .null
                    case SQLITE_INTEGER:
                        value = .integer(sqlite3_column_int64(stmt, i))
                    case SQLITE_FLOAT:
                        value = .real(sqlite3_column_double(stmt, i))
                    case SQLITE_TEXT:
                        if let ptr = sqlite3_column_text(stmt, i) {
                            value = .text(String(cString: ptr))
                        } else {
                            value = .text("")
                        }
                    case SQLITE_BLOB:
                        let length = Int(sqlite3_column_bytes(stmt, i))
                        if length > 0, let bytes = sqlite3_column_blob(stmt, i) {
                            value = .blob(Data(bytes: bytes, count: length))
                        } else {
                            value = .blob(Data())
                        }
                    default:
                        value = .null
                    }
                    dict[columnNames[Int(i)]] = value
                }
                rows.append(SQLiteRow(values: dict))
            } else if rc == SQLITE_DONE {
                break
            } else {
                let message = db.map { String(cString: sqlite3_errmsg($0)) } ?? "执行步骤失败"
                throw DatabaseError.stepFailed(sql: sql, code: rc, message: message)
            }
        }
        return rows
    }

    public func queryOne(_ sql: String, arguments: [SQLiteValue] = []) throws -> SQLiteRow? {
        try query(sql, arguments: arguments).first
    }

    private func prepare(_ sql: String, arguments: [SQLiteValue]) throws -> OpaquePointer {
        guard let db else { throw DatabaseError.notOpen }
        var stmt: OpaquePointer?
        let rc = sqlite3_prepare_v2(db, sql, -1, &stmt, nil)
        guard rc == SQLITE_OK, let prepared = stmt else {
            let message = String(cString: sqlite3_errmsg(db))
            throw DatabaseError.prepareFailed(sql: sql, code: rc, message: message)
        }
        for (index, arg) in arguments.enumerated() {
            let bindIndex = Int32(index + 1)
            let bindRC: Int32
            switch arg {
            case .null:
                bindRC = sqlite3_bind_null(prepared, bindIndex)
            case .integer(let v):
                bindRC = sqlite3_bind_int64(prepared, bindIndex, v)
            case .real(let v):
                bindRC = sqlite3_bind_double(prepared, bindIndex, v)
            case .text(let s):
                bindRC = s.withCString { cStr in
                    sqlite3_bind_text(prepared, bindIndex, cStr, -1, sqliteTransient)
                }
            case .blob(let data):
                if data.isEmpty {
                    bindRC = sqlite3_bind_blob(prepared, bindIndex, nil, 0, sqliteTransient)
                } else {
                    bindRC = data.withUnsafeBytes { rawBuffer in
                        sqlite3_bind_blob(prepared, bindIndex, rawBuffer.baseAddress, Int32(data.count), sqliteTransient)
                    }
                }
            }
            if bindRC != SQLITE_OK {
                sqlite3_finalize(prepared)
                let message = String(cString: sqlite3_errmsg(db))
                throw DatabaseError.prepareFailed(sql: sql, code: bindRC, message: "参数绑定失败（位置 \(bindIndex)）：\(message)")
            }
        }
        return prepared
    }
}

public actor DatabaseManager {
    public static let schemaVersion: Int32 = 1

    public let databaseURL: URL
    private var connection: SQLiteConnection?
    private var baselineStore: (any SyncBaselineStore)?
    private var onUserDataMutated: (@Sendable () -> Void)?
    private var lastUserMutationDate: Date?

    public init(
        databaseURL: URL,
        baselineStore: (any SyncBaselineStore)? = nil,
        onUserDataMutated: (@Sendable () -> Void)? = nil
    ) {
        self.databaseURL = databaseURL
        self.baselineStore = baselineStore
        self.onUserDataMutated = onUserDataMutated
    }

    public static func makeDefault(
        storage: AppStoragePaths = .shared,
        baselineStore: (any SyncBaselineStore)? = nil,
        onUserDataMutated: (@Sendable () -> Void)? = nil
    ) -> DatabaseManager {
        DatabaseManager(
            databaseURL: storage.databaseFileURL,
            baselineStore: baselineStore,
            onUserDataMutated: onUserDataMutated
        )
    }

    public func setBaselineStore(_ store: (any SyncBaselineStore)?) {
        self.baselineStore = store
    }

    public func setUserMutationHandler(_ handler: (@Sendable () -> Void)?) {
        self.onUserDataMutated = handler
    }

    public func latestUserMutationDate() -> Date? {
        lastUserMutationDate
    }

    private func recordUserMutation() {
        lastUserMutationDate = Date()
        _ = baselineStore?.incrementLocalDataRevision()
        onUserDataMutated?()
    }

    public func initialize() throws {
        if connection != nil { return }
        let parentDir = databaseURL.deletingLastPathComponent()
        try FileManager.default.createDirectory(at: parentDir, withIntermediateDirectories: true)

        let conn = try SQLiteConnection(path: databaseURL.path, readOnly: false)
        let currentJournalMode = try conn.queryOne("PRAGMA journal_mode;")?.string("journal_mode")?.lowercased()
        if currentJournalMode != "wal" {
            try conn.executeRaw("PRAGMA journal_mode = WAL;")
        }
        try conn.executeRaw("PRAGMA foreign_keys = ON;")
        try conn.executeRaw("PRAGMA synchronous = NORMAL;")
        try conn.executeRaw("PRAGMA busy_timeout = 5000;")

        try migrateIfNeeded(conn)
        self.connection = conn
    }

    public func close() {
        if let conn = connection {
            _ = try? conn.query("PRAGMA wal_checkpoint(TRUNCATE);")
            conn.close()
            self.connection = nil
        }
    }

    private func requireConnection() throws -> SQLiteConnection {
        if let conn = connection { return conn }
        try initialize()
        guard let conn = connection else { throw DatabaseError.notOpen }
        return conn
    }

    public func query(_ sql: String, arguments: [SQLiteValue] = []) throws -> [SQLiteRow] {
        let conn = try requireConnection()
        return try conn.query(sql, arguments: arguments)
    }

    public func queryOne(_ sql: String, arguments: [SQLiteValue] = []) throws -> SQLiteRow? {
        let conn = try requireConnection()
        return try conn.queryOne(sql, arguments: arguments)
    }

    public func execute(
        _ sql: String,
        arguments: [SQLiteValue] = [],
        recordsUserMutation: Bool = true
    ) throws {
        let conn = try requireConnection()
        try conn.execute(sql, arguments: arguments)
        if recordsUserMutation {
            recordUserMutation()
        }
    }

    @discardableResult
    public func insert(
        _ sql: String,
        arguments: [SQLiteValue] = [],
        recordsUserMutation: Bool = true
    ) throws -> Int64 {
        let conn = try requireConnection()
        let rowId = try conn.insert(sql, arguments: arguments)
        if recordsUserMutation {
            recordUserMutation()
        }
        return rowId
    }

    public func inTransaction<T: Sendable>(
        recordsUserMutation: Bool = true,
        _ body: (SQLiteConnection) throws -> T
    ) throws -> T {
        let conn = try requireConnection()
        try conn.executeRaw("BEGIN IMMEDIATE TRANSACTION;")
        do {
            let result = try body(conn)
            try conn.executeRaw("COMMIT;")
            if recordsUserMutation {
                recordUserMutation()
            }
            return result
        } catch {
            try? conn.executeRaw("ROLLBACK;")
            throw error
        }
    }

    public func checkpointWAL() throws {
        let conn = try requireConnection()
        _ = try conn.query("PRAGMA wal_checkpoint(TRUNCATE);")
    }

    /// Creates a transactionally consistent standalone SQLite snapshot suitable for cloud upload or backup.
    public func prepareConsistentSnapshot(to destinationURL: URL) throws {
        let conn = try requireConnection()
        let fm = FileManager.default
        try fm.createDirectory(at: destinationURL.deletingLastPathComponent(), withIntermediateDirectories: true)
        if fm.fileExists(atPath: destinationURL.path) {
            try fm.removeItem(at: destinationURL)
        }

        let escaped = destinationURL.path.replacingOccurrences(of: "'", with: "''")
        do {
            try conn.executeRaw("VACUUM INTO '\(escaped)';")
        } catch {
            // Fallback to WAL checkpoint + copy if VACUUM INTO fails on a constrained filesystem.
            _ = try conn.query("PRAGMA wal_checkpoint(TRUNCATE);")
            try fm.copyItem(at: databaseURL, to: destinationURL)
        }

        try Self.patchHeaderToLegacyJournalMode(at: destinationURL)
    }

    /// Patches SQLite header offsets 18 and 19 from WAL (2) to Legacy (1) so standalone snapshots open cleanly without -wal.
    public static func patchHeaderToLegacyJournalMode(at fileURL: URL) throws {
        let handle = try FileHandle(forUpdating: fileURL)
        defer { try? handle.close() }
        let header = try handle.read(upToCount: 20) ?? Data()
        guard header.count >= 20 else { return }
        if header[18] == 2 || header[19] == 2 {
            try handle.seek(toOffset: 18)
            try handle.write(contentsOf: Data([1, 1]))
            try handle.synchronize()
        }
    }

    /// Verifies that a SQLite file is non-empty, passes `PRAGMA integrity_check`, and contains core schema tables.
    public static func integrityCheck(at fileURL: URL) throws -> Bool {
        let fm = FileManager.default
        guard fm.fileExists(atPath: fileURL.path) else {
            throw DatabaseError.invalidDatabaseFile(reason: "文件不存在：\(fileURL.path)")
        }
        let attrs = try fm.attributesOfItem(atPath: fileURL.path)
        let fileSize = (attrs[.size] as? NSNumber)?.int64Value ?? 0
        guard fileSize >= 1024 else {
            throw DatabaseError.invalidDatabaseFile(reason: "文件过小（\(fileSize) 字节）")
        }

        let conn = try SQLiteConnection(path: fileURL.path, readOnly: true)
        defer { conn.close() }

        let checkRows = try conn.query("PRAGMA integrity_check;")
        let status = checkRows.first?.string("integrity_check")?.lowercased()
        guard status == "ok" else {
            throw DatabaseError.integrityCheckFailed(details: status ?? "空结果")
        }

        let tableRows = try conn.query("SELECT name FROM sqlite_master WHERE type = 'table';")
        let tables = Set(tableRows.compactMap { $0.string("name") })
        let requiredTables: Set<String> = ["tb_books", "tb_notes", "tb_reading_time", "tb_groups"]
        let missing = requiredTables.subtracting(tables)
        if !missing.isEmpty {
            throw DatabaseError.invalidDatabaseFile(reason: "缺少必需的数据表：\(missing.sorted().joined(separator: ", "))")
        }

        return true
    }

    public static func inspectNonDeletedBookCount(at fileURL: URL) throws -> Int {
        let conn = try SQLiteConnection(path: fileURL.path, readOnly: true)
        defer { conn.close() }
        let row = try conn.queryOne("SELECT COUNT(*) AS cnt FROM tb_books WHERE is_deleted = 0;")
        return row?.int("cnt") ?? 0
    }

    public func backupDatabase(to backupDirectory: URL, maxBackups: Int = 5) throws -> URL {
        let fm = FileManager.default
        try fm.createDirectory(at: backupDirectory, withIntermediateDirectories: true)
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyyMMdd_HHmmss_SSS"
        let fileName = "laplace_backup_\(formatter.string(from: Date())).db"
        let backupURL = backupDirectory.appendingPathComponent(fileName)
        try prepareConsistentSnapshot(to: backupURL)

        // Prune older backups beyond maxBackups
        let existing = (try? fm.contentsOfDirectory(
            at: backupDirectory,
            includingPropertiesForKeys: [.creationDateKey],
            options: [.skipsHiddenFiles]
        )) ?? []
        let dbBackups = existing.filter { $0.pathExtension == "db" }
            .sorted { lhs, rhs in
                let lDate = (try? lhs.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? .distantPast
                let rDate = (try? rhs.resourceValues(forKeys: [.creationDateKey]).creationDate) ?? .distantPast
                return lDate > rDate
            }
        if dbBackups.count > maxBackups {
            for old in dbBackups.dropFirst(maxBackups) {
                try? fm.removeItem(at: old)
            }
        }
        return backupURL
    }

    /// Safely replaces the active database file using atomic `replaceItemAt`, WAL cleanup, and rollback on failure.
    public func atomicReplaceDatabase(with verifiedFileURL: URL, backupDirectory: URL? = nil) throws {
        _ = try Self.integrityCheck(at: verifiedFileURL)
        let fm = FileManager.default
        var backupURL: URL?
        if fm.fileExists(atPath: databaseURL.path), let backupDirectory {
            backupURL = try? backupDatabase(to: backupDirectory)
        }

        close()
        cleanupWALFiles()

        let stagingURL = databaseURL.deletingLastPathComponent()
            .appendingPathComponent(".staging_\(UUID().uuidString).db")
        if fm.fileExists(atPath: stagingURL.path) {
            try? fm.removeItem(at: stagingURL)
        }
        try fm.copyItem(at: verifiedFileURL, to: stagingURL)

        do {
            if fm.fileExists(atPath: databaseURL.path) {
                _ = try fm.replaceItemAt(databaseURL, withItemAt: stagingURL)
            } else {
                try fm.moveItem(at: stagingURL, to: databaseURL)
            }
            cleanupWALFiles()
            try initialize()
        } catch {
            try? fm.removeItem(at: stagingURL)
            if let backupURL, fm.fileExists(atPath: backupURL.path) {
                cleanupWALFiles()
                let rollbackStage = databaseURL.deletingLastPathComponent()
                    .appendingPathComponent(".rollback_\(UUID().uuidString).db")
                try? fm.copyItem(at: backupURL, to: rollbackStage)
                if fm.fileExists(atPath: databaseURL.path) {
                    _ = try? fm.replaceItemAt(databaseURL, withItemAt: rollbackStage)
                } else {
                    try? fm.moveItem(at: rollbackStage, to: databaseURL)
                }
                try? initialize()
            }
            throw error
        }
    }

    public func cleanupWALFiles() {
        let fm = FileManager.default
        for suffix in ["-wal", "-shm"] {
            let auxPath = databaseURL.path + suffix
            if fm.fileExists(atPath: auxPath) {
                try? fm.removeItem(atPath: auxPath)
            }
        }
    }

    /// Returns the most recent modification date across the main `.db` file and its `-wal` journal.
    public func latestModificationDate() -> Date {
        let fm = FileManager.default
        var latest = Date.distantPast
        for path in [databaseURL.path, databaseURL.path + "-wal"] {
            if let attrs = try? fm.attributesOfItem(atPath: path),
               let mdate = attrs[.modificationDate] as? Date,
               mdate > latest {
                latest = mdate
            }
        }
        return latest
    }

    // MARK: - Schema v1 Initialization & Migrations

    private func migrateIfNeeded(_ conn: SQLiteConnection) throws {
        let currentVersion = Int32(try conn.queryOne("PRAGMA user_version;")?.int("user_version") ?? 0)
        if currentVersion >= Self.schemaVersion {
            try ensureSeedData(conn)
            return
        }

        try conn.executeRaw("BEGIN IMMEDIATE TRANSACTION;")
        do {
            if currentVersion == 0 {
                try createSchemaV1(conn)
            }
            try ensureSeedData(conn)
            try conn.executeRaw("PRAGMA user_version = \(Self.schemaVersion);")
            try conn.executeRaw("COMMIT;")
        } catch {
            try? conn.executeRaw("ROLLBACK;")
            throw error
        }
    }

    private func createSchemaV1(_ conn: SQLiteConnection) throws {
        let statements: [String] = [
            """
            CREATE TABLE IF NOT EXISTS tb_groups (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                parent_id INTEGER REFERENCES tb_groups(id) ON DELETE SET NULL,
                is_deleted INTEGER NOT NULL DEFAULT 0,
                create_time TEXT NOT NULL,
                update_time TEXT NOT NULL
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS tb_books (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                title TEXT NOT NULL,
                author TEXT NOT NULL DEFAULT '',
                description TEXT NOT NULL DEFAULT '',
                file_path TEXT NOT NULL,
                cover_path TEXT NOT NULL DEFAULT '',
                format TEXT NOT NULL DEFAULT 'epub',
                last_read_position TEXT NOT NULL DEFAULT '',
                reading_percentage REAL NOT NULL DEFAULT 0.0,
                rating REAL NOT NULL DEFAULT 0.0,
                group_id INTEGER NOT NULL DEFAULT 0 REFERENCES tb_groups(id) ON DELETE SET DEFAULT,
                file_md5 TEXT,
                file_size INTEGER NOT NULL DEFAULT 0,
                is_deleted INTEGER NOT NULL DEFAULT 0,
                create_time TEXT NOT NULL,
                update_time TEXT NOT NULL,
                last_read_time TEXT
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS tb_notes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                book_id INTEGER NOT NULL REFERENCES tb_books(id) ON DELETE CASCADE,
                content TEXT NOT NULL,
                location TEXT NOT NULL,
                chapter TEXT NOT NULL DEFAULT '',
                type TEXT NOT NULL DEFAULT 'highlight',
                color_hex TEXT NOT NULL DEFAULT 'FFD54F',
                reader_note TEXT,
                create_time TEXT NOT NULL,
                update_time TEXT NOT NULL
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS tb_reading_time (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                book_id INTEGER NOT NULL REFERENCES tb_books(id) ON DELETE CASCADE,
                date_string TEXT NOT NULL,
                seconds INTEGER NOT NULL DEFAULT 0,
                UNIQUE(book_id, date_string)
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS tb_tags (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL COLLATE NOCASE UNIQUE,
                color_rgb INTEGER NOT NULL DEFAULT 4886754
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS tb_book_tags (
                book_id INTEGER NOT NULL REFERENCES tb_books(id) ON DELETE CASCADE,
                tag_id INTEGER NOT NULL REFERENCES tb_tags(id) ON DELETE CASCADE,
                PRIMARY KEY (book_id, tag_id)
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS tb_themes (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                background_color_hex TEXT NOT NULL,
                text_color_hex TEXT NOT NULL,
                accent_color_hex TEXT NOT NULL DEFAULT '007AFF',
                background_image_path TEXT NOT NULL DEFAULT '',
                is_dark INTEGER NOT NULL DEFAULT 0
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS tb_ai_conversations (
                id TEXT PRIMARY KEY,
                title TEXT NOT NULL,
                book_id INTEGER REFERENCES tb_books(id) ON DELETE SET NULL,
                provider_id TEXT NOT NULL DEFAULT '',
                model TEXT NOT NULL DEFAULT '',
                create_time TEXT NOT NULL,
                update_time TEXT NOT NULL
            );
            """,
            """
            CREATE TABLE IF NOT EXISTS tb_ai_messages (
                id TEXT PRIMARY KEY,
                conversation_id TEXT NOT NULL REFERENCES tb_ai_conversations(id) ON DELETE CASCADE,
                role TEXT NOT NULL,
                content TEXT NOT NULL,
                reasoning_content TEXT,
                tool_steps_json TEXT NOT NULL DEFAULT '[]',
                timestamp TEXT NOT NULL,
                sequence_order INTEGER NOT NULL DEFAULT 0
            );
            """,
            // Secondary Indexes
            "CREATE INDEX IF NOT EXISTS idx_books_group_id ON tb_books(group_id);",
            "CREATE INDEX IF NOT EXISTS idx_books_is_deleted ON tb_books(is_deleted);",
            "CREATE INDEX IF NOT EXISTS idx_books_file_md5 ON tb_books(file_md5);",
            "CREATE INDEX IF NOT EXISTS idx_books_last_read ON tb_books(last_read_time DESC);",
            "CREATE INDEX IF NOT EXISTS idx_notes_book_id ON tb_notes(book_id);",
            "CREATE INDEX IF NOT EXISTS idx_notes_type ON tb_notes(type);",
            "CREATE INDEX IF NOT EXISTS idx_notes_book_location ON tb_notes(book_id, location);",
            "CREATE INDEX IF NOT EXISTS idx_reading_time_book_id ON tb_reading_time(book_id);",
            "CREATE INDEX IF NOT EXISTS idx_reading_time_date ON tb_reading_time(date_string);",
            "CREATE INDEX IF NOT EXISTS idx_book_tags_tag_id ON tb_book_tags(tag_id);",
            "CREATE INDEX IF NOT EXISTS idx_groups_parent_id ON tb_groups(parent_id);",
            "CREATE INDEX IF NOT EXISTS idx_ai_messages_conv_order ON tb_ai_messages(conversation_id, sequence_order);"
        ]

        for sql in statements {
            try conn.executeRaw(sql)
        }
    }

    private func ensureSeedData(_ conn: SQLiteConnection) throws {
        let hasRootGroup = (try conn.queryOne("SELECT 1 AS ok FROM tb_groups WHERE id = 0 LIMIT 1;")?.int("ok") ?? 0) == 1
        if !hasRootGroup {
            let now = ISO8601DateHelper.string(from: Date())
            try conn.execute(
                """
                INSERT OR IGNORE INTO tb_groups (id, name, parent_id, is_deleted, create_time, update_time)
                VALUES (0, 'Root', NULL, 0, ?, ?);
                """,
                arguments: [.text(now), .text(now)]
            )
        }

        let themeCount = try conn.queryOne("SELECT COUNT(*) AS cnt FROM tb_themes;")?.int("cnt") ?? 0
        if themeCount == 0 {
            for theme in ReadTheme.defaultThemes {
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
    }
}
