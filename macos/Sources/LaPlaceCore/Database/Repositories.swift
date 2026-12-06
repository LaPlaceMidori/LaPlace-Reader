import Foundation

// MARK: - BookRepository

public struct BookRepository: Sendable {
    public let db: DatabaseManager

    public init(db: DatabaseManager) {
        self.db = db
    }

    public func fetchAll(includeDeleted: Bool = false) async throws -> [Book] {
        let sql = includeDeleted
            ? "SELECT * FROM tb_books ORDER BY COALESCE(last_read_time, update_time) DESC;"
            : "SELECT * FROM tb_books WHERE is_deleted = 0 ORDER BY COALESCE(last_read_time, update_time) DESC;"
        let rows = try await db.query(sql)
        return rows.map(Self.mapRow)
    }

    public func fetch(id: Int64) async throws -> Book? {
        let row = try await db.queryOne("SELECT * FROM tb_books WHERE id = ? LIMIT 1;", arguments: [.integer(id)])
        return row.map(Self.mapRow)
    }

    public func fetchByMD5(_ md5: String, includeDeleted: Bool = false) async throws -> Book? {
        let sql = includeDeleted
            ? "SELECT * FROM tb_books WHERE LOWER(file_md5) = LOWER(?) LIMIT 1;"
            : "SELECT * FROM tb_books WHERE LOWER(file_md5) = LOWER(?) AND is_deleted = 0 LIMIT 1;"
        let row = try await db.queryOne(sql, arguments: [.text(md5)])
        return row.map(Self.mapRow)
    }

    public func fetchByGroup(groupId: Int64) async throws -> [Book] {
        let rows = try await db.query(
            "SELECT * FROM tb_books WHERE is_deleted = 0 AND group_id = ? ORDER BY COALESCE(last_read_time, update_time) DESC;",
            arguments: [.integer(groupId)]
        )
        return rows.map(Self.mapRow)
    }

    public func search(query: String, groupId: Int64? = nil, includeDeleted: Bool = false) async throws -> [Book] {
        var clauses: [String] = []
        var args: [SQLiteValue] = []
        if !includeDeleted {
            clauses.append("is_deleted = 0")
        }
        if let groupId {
            clauses.append("group_id = ?")
            args.append(.integer(groupId))
        }
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty {
            clauses.append("(title LIKE ? ESCAPE '\\' OR author LIKE ? ESCAPE '\\' OR description LIKE ? ESCAPE '\\')")
            let pattern = "%\(Self.escapeLike(trimmed))%"
            args.append(.text(pattern))
            args.append(.text(pattern))
            args.append(.text(pattern))
        }
        let whereSQL = clauses.isEmpty ? "" : "WHERE " + clauses.joined(separator: " AND ")
        let rows = try await db.query(
            "SELECT * FROM tb_books \(whereSQL) ORDER BY COALESCE(last_read_time, update_time) DESC;",
            arguments: args
        )
        return rows.map(Self.mapRow)
    }

    public func countNonDeleted() async throws -> Int {
        let row = try await db.queryOne("SELECT COUNT(*) AS cnt FROM tb_books WHERE is_deleted = 0;")
        return row?.int("cnt") ?? 0
    }

    @discardableResult
    public func insert(_ book: Book) async throws -> Book {
        let now = Date()
        var copy = book
        copy.updateTime = now
        let insertedId = try await db.insert(
            """
            INSERT INTO tb_books (
                title, author, description, file_path, cover_path, format,
                last_read_position, reading_percentage, rating, group_id,
                file_md5, file_size, is_deleted, create_time, update_time, last_read_time
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?);
            """,
            arguments: [
                .text(copy.title),
                .text(copy.author),
                .text(copy.description),
                .text(copy.filePath),
                .text(copy.coverPath),
                .text(copy.format.rawValue),
                .text(copy.lastReadPosition),
                .real(copy.readingPercentage),
                .real(copy.rating),
                .integer(copy.groupId),
                .from(copy.fileMd5),
                .integer(copy.fileSize),
                .from(copy.isDeleted),
                .from(copy.createTime),
                .from(copy.updateTime),
                .from(copy.lastReadTime)
            ]
        )
        copy.id = insertedId
        return copy
    }

    public func update(_ book: Book) async throws {
        let now = Date()
        try await db.execute(
            """
            UPDATE tb_books SET
                title = ?, author = ?, description = ?, file_path = ?, cover_path = ?,
                format = ?, last_read_position = ?, reading_percentage = ?, rating = ?,
                group_id = ?, file_md5 = ?, file_size = ?, is_deleted = ?,
                update_time = ?, last_read_time = ?
            WHERE id = ?;
            """,
            arguments: [
                .text(book.title),
                .text(book.author),
                .text(book.description),
                .text(book.filePath),
                .text(book.coverPath),
                .text(book.format.rawValue),
                .text(book.lastReadPosition),
                .real(book.readingPercentage),
                .real(book.rating),
                .integer(book.groupId),
                .from(book.fileMd5),
                .integer(book.fileSize),
                .from(book.isDeleted),
                .from(now),
                .from(book.lastReadTime),
                .integer(book.id)
            ]
        )
    }

    public func updateReadingProgress(
        bookId: Int64,
        position: String,
        percentage: Double,
        lastReadTime: Date = Date()
    ) async throws {
        let clamped = min(max(percentage, 0.0), 1.0)
        try await db.execute(
            """
            UPDATE tb_books
            SET last_read_position = ?, reading_percentage = ?, last_read_time = ?, update_time = ?
            WHERE id = ?;
            """,
            arguments: [
                .text(position),
                .real(clamped),
                .from(lastReadTime),
                .from(Date()),
                .integer(bookId)
            ]
        )
    }

    public func updateGroup(bookIds: [Int64], groupId: Int64) async throws {
        guard !bookIds.isEmpty else { return }
        let now = Date()
        try await db.inTransaction { conn in
            for bookId in bookIds {
                try conn.execute(
                    "UPDATE tb_books SET group_id = ?, update_time = ? WHERE id = ?;",
                    arguments: [.integer(groupId), .from(now), .integer(bookId)]
                )
            }
        }
    }

    public func softDelete(id: Int64) async throws {
        try await db.execute(
            "UPDATE tb_books SET is_deleted = 1, update_time = ? WHERE id = ?;",
            arguments: [.from(Date()), .integer(id)]
        )
    }

    public func hardDelete(id: Int64) async throws {
        try await db.execute("DELETE FROM tb_books WHERE id = ?;", arguments: [.integer(id)])
    }

    static func mapRow(_ row: SQLiteRow) -> Book {
        let formatRaw = row.string("format") ?? "epub"
        let filePath = row.string("file_path") ?? ""
        let resolvedFormat = BookFormat(rawValue: formatRaw)
            ?? BookFormat.from(fileExtension: URL(fileURLWithPath: filePath).pathExtension)
            ?? .epub
        return Book(
            id: row.int64("id") ?? 0,
            title: row.string("title") ?? "",
            author: row.string("author") ?? "",
            description: row.string("description") ?? "",
            filePath: filePath,
            coverPath: row.string("cover_path") ?? "",
            format: resolvedFormat,
            lastReadPosition: row.string("last_read_position") ?? "",
            readingPercentage: row.double("reading_percentage") ?? 0.0,
            rating: row.double("rating") ?? 0.0,
            groupId: row.int64("group_id") ?? 0,
            fileMd5: row.string("file_md5"),
            fileSize: row.int64("file_size") ?? 0,
            isDeleted: row.bool("is_deleted"),
            createTime: row.date("create_time") ?? Date(),
            updateTime: row.date("update_time") ?? Date(),
            lastReadTime: row.date("last_read_time")
        )
    }

    static func escapeLike(_ input: String) -> String {
        input
            .replacingOccurrences(of: "\\", with: "\\\\")
            .replacingOccurrences(of: "%", with: "\\%")
            .replacingOccurrences(of: "_", with: "\\_")
    }
}

// MARK: - NoteRepository

public struct NoteRepository: Sendable {
    public let db: DatabaseManager

    public init(db: DatabaseManager) {
        self.db = db
    }

    public func fetchNotes(
        bookId: Int64,
        types: [BookNoteType]? = nil,
        colors: [String]? = nil,
        sortBy: NotesSortField = .createTime,
        ascending: Bool = false
    ) async throws -> [BookNote] {
        var clauses: [String] = ["book_id = ?"]
        var args: [SQLiteValue] = [.integer(bookId)]

        if let types, !types.isEmpty {
            let placeholders = Array(repeating: "?", count: types.count).joined(separator: ",")
            clauses.append("type IN (\(placeholders))")
            args.append(contentsOf: types.map { .text($0.rawValue) })
        }

        if let colors, !colors.isEmpty {
            let placeholders = Array(repeating: "?", count: colors.count).joined(separator: ",")
            clauses.append("UPPER(color_hex) IN (\(placeholders))")
            args.append(contentsOf: colors.map { .text($0.replacingOccurrences(of: "#", with: "").uppercased()) })
        }

        let orderColumn: String
        switch sortBy {
        case .createTime: orderColumn = "create_time"
        case .updateTime: orderColumn = "update_time"
        case .location: orderColumn = "location"
        }
        let direction = ascending ? "ASC" : "DESC"
        let sql = "SELECT * FROM tb_notes WHERE \(clauses.joined(separator: " AND ")) ORDER BY \(orderColumn) \(direction);"
        let rows = try await db.query(sql, arguments: args)
        return rows.map(Self.mapRow)
    }

    public func fetchAll(types: [BookNoteType]? = nil, limit: Int? = nil) async throws -> [BookNote] {
        var clauses: [String] = []
        var args: [SQLiteValue] = []
        if let types, !types.isEmpty {
            let placeholders = Array(repeating: "?", count: types.count).joined(separator: ",")
            clauses.append("type IN (\(placeholders))")
            args.append(contentsOf: types.map { .text($0.rawValue) })
        }
        let whereSQL = clauses.isEmpty ? "" : "WHERE " + clauses.joined(separator: " AND ")
        let limitSQL = limit.map { " LIMIT \($0)" } ?? ""
        let rows = try await db.query(
            "SELECT * FROM tb_notes \(whereSQL) ORDER BY update_time DESC\(limitSQL);",
            arguments: args
        )
        return rows.map(Self.mapRow)
    }

    public func fetch(id: Int64) async throws -> BookNote? {
        let row = try await db.queryOne("SELECT * FROM tb_notes WHERE id = ? LIMIT 1;", arguments: [.integer(id)])
        return row.map(Self.mapRow)
    }

    public func search(
        query: String,
        bookId: Int64? = nil,
        types: [BookNoteType]? = nil
    ) async throws -> [BookNote] {
        var clauses: [String] = []
        var args: [SQLiteValue] = []
        if let bookId {
            clauses.append("book_id = ?")
            args.append(.integer(bookId))
        }
        if let types, !types.isEmpty {
            let placeholders = Array(repeating: "?", count: types.count).joined(separator: ",")
            clauses.append("type IN (\(placeholders))")
            args.append(contentsOf: types.map { .text($0.rawValue) })
        }
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty {
            clauses.append("(content LIKE ? ESCAPE '\\' OR COALESCE(reader_note, '') LIKE ? ESCAPE '\\' OR chapter LIKE ? ESCAPE '\\')")
            let pattern = "%\(BookRepository.escapeLike(trimmed))%"
            args.append(contentsOf: [.text(pattern), .text(pattern), .text(pattern)])
        }
        let whereSQL = clauses.isEmpty ? "" : "WHERE " + clauses.joined(separator: " AND ")
        let rows = try await db.query(
            "SELECT * FROM tb_notes \(whereSQL) ORDER BY update_time DESC;",
            arguments: args
        )
        return rows.map(Self.mapRow)
    }

    public func noteCountsByBook(includeBookmarks: Bool = false) async throws -> [Int64: Int] {
        let sql = includeBookmarks
            ? "SELECT book_id, COUNT(*) AS cnt FROM tb_notes GROUP BY book_id;"
            : "SELECT book_id, COUNT(*) AS cnt FROM tb_notes WHERE type != 'bookmark' GROUP BY book_id;"
        let rows = try await db.query(sql)
        var result: [Int64: Int] = [:]
        for row in rows {
            if let bookId = row.int64("book_id"), let count = row.int("cnt") {
                result[bookId] = count
            }
        }
        return result
    }

    public func totalCount(includeBookmarks: Bool = false) async throws -> Int {
        let sql = includeBookmarks
            ? "SELECT COUNT(*) AS cnt FROM tb_notes;"
            : "SELECT COUNT(*) AS cnt FROM tb_notes WHERE type != 'bookmark';"
        return try await db.queryOne(sql)?.int("cnt") ?? 0
    }

    public func randomHighlight() async throws -> (BookNote, Book)? {
        let row = try await db.queryOne(
            """
            SELECT n.id AS note_id, b.id AS target_book_id
            FROM tb_notes n
            JOIN tb_books b ON b.id = n.book_id
            WHERE b.is_deleted = 0 AND n.type != 'bookmark' AND LENGTH(TRIM(n.content)) > 0
            ORDER BY RANDOM()
            LIMIT 1;
            """
        )
        guard let row,
              let noteId = row.int64("note_id"),
              let bookId = row.int64("target_book_id"),
              let note = try await fetch(id: noteId),
              let book = try await BookRepository(db: db).fetch(id: bookId) else {
            return nil
        }
        return (note, book)
    }

    @discardableResult
    public func insert(_ note: BookNote) async throws -> BookNote {
        var copy = note
        let insertedId = try await db.insert(
            """
            INSERT INTO tb_notes (
                book_id, content, location, chapter, type, color_hex, reader_note, create_time, update_time
            ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?);
            """,
            arguments: [
                .integer(copy.bookId),
                .text(copy.content),
                .text(copy.location),
                .text(copy.chapter),
                .text(copy.type.rawValue),
                .text(copy.colorHex),
                .from(copy.readerNote),
                .from(copy.createTime),
                .from(copy.updateTime)
            ]
        )
        copy.id = insertedId
        return copy
    }

    public func update(_ note: BookNote) async throws {
        try await db.execute(
            """
            UPDATE tb_notes SET
                content = ?, location = ?, chapter = ?, type = ?,
                color_hex = ?, reader_note = ?, update_time = ?
            WHERE id = ?;
            """,
            arguments: [
                .text(note.content),
                .text(note.location),
                .text(note.chapter),
                .text(note.type.rawValue),
                .text(note.colorHex),
                .from(note.readerNote),
                .from(Date()),
                .integer(note.id)
            ]
        )
    }

    /// Timestamp-aware upsert matching `(book_id, location, type)`. Only overwrites if incoming `updateTime >= existing.updateTime`.
    @discardableResult
    public func upsertByLocation(_ note: BookNote, forceOverwrite: Bool = false) async throws -> BookNote {
        if let existingRow = try await db.queryOne(
            "SELECT * FROM tb_notes WHERE book_id = ? AND location = ? AND type = ? LIMIT 1;",
            arguments: [.integer(note.bookId), .text(note.location), .text(note.type.rawValue)]
        ) {
            let existing = Self.mapRow(existingRow)
            if forceOverwrite || note.updateTime >= existing.updateTime {
                var updated = note
                updated.id = existing.id
                try await db.execute(
                    """
                    UPDATE tb_notes SET
                        content = ?, chapter = ?, color_hex = ?, reader_note = ?, update_time = ?
                    WHERE id = ?;
                    """,
                    arguments: [
                        .text(updated.content),
                        .text(updated.chapter),
                        .text(updated.colorHex),
                        .from(updated.readerNote),
                        .from(updated.updateTime),
                        .integer(updated.id)
                    ]
                )
                return updated
            }
            return existing
        }
        return try await insert(note)
    }

    public func delete(id: Int64) async throws {
        try await db.execute("DELETE FROM tb_notes WHERE id = ?;", arguments: [.integer(id)])
    }

    public func deleteBatch(ids: [Int64]) async throws {
        guard !ids.isEmpty else { return }
        try await db.inTransaction { conn in
            for id in ids {
                try conn.execute("DELETE FROM tb_notes WHERE id = ?;", arguments: [.integer(id)])
            }
        }
    }

    static func mapRow(_ row: SQLiteRow) -> BookNote {
        let type = BookNoteType.from(row.string("type") ?? "highlight")
        return BookNote(
            id: row.int64("id") ?? 0,
            bookId: row.int64("book_id") ?? 0,
            content: row.string("content") ?? "",
            location: row.string("location") ?? "",
            chapter: row.string("chapter") ?? "",
            type: type,
            colorHex: row.string("color_hex") ?? "FFD54F",
            readerNote: row.string("reader_note"),
            createTime: row.date("create_time") ?? Date(),
            updateTime: row.date("update_time") ?? Date()
        )
    }
}

// MARK: - ReadingTimeRepository

public struct ReadingTimeRepository: Sendable {
    public let db: DatabaseManager

    public init(db: DatabaseManager) {
        self.db = db
    }

    public func record(bookId: Int64, seconds: Int, date: Date = Date()) async throws {
        guard seconds > 0 else { return }
        let dateStr = ReadingTime.dateString(for: date)
        try await db.execute(
            """
            INSERT INTO tb_reading_time (book_id, date_string, seconds)
            VALUES (?, ?, ?)
            ON CONFLICT(book_id, date_string) DO UPDATE SET seconds = seconds + excluded.seconds;
            """,
            arguments: [.integer(bookId), .text(dateStr), .integer(Int64(seconds))]
        )
    }

    public func fetch(bookId: Int64) async throws -> [ReadingTime] {
        let rows = try await db.query(
            "SELECT * FROM tb_reading_time WHERE book_id = ? ORDER BY date_string DESC;",
            arguments: [.integer(bookId)]
        )
        return rows.map(Self.mapRow)
    }

    public func fetch(
        from startDate: String? = nil,
        to endDate: String? = nil,
        bookId: Int64? = nil
    ) async throws -> [ReadingTime] {
        var clauses: [String] = []
        var args: [SQLiteValue] = []
        if let bookId {
            clauses.append("book_id = ?")
            args.append(.integer(bookId))
        }
        if let startDate {
            clauses.append("date_string >= ?")
            args.append(.text(startDate))
        }
        if let endDate {
            clauses.append("date_string <= ?")
            args.append(.text(endDate))
        }
        let whereSQL = clauses.isEmpty ? "" : "WHERE " + clauses.joined(separator: " AND ")
        let rows = try await db.query(
            "SELECT * FROM tb_reading_time \(whereSQL) ORDER BY date_string DESC;",
            arguments: args
        )
        return rows.map(Self.mapRow)
    }

    public func dailyTotals(from startDate: String? = nil, to endDate: String? = nil) async throws -> [DailyReadingTotal] {
        var clauses: [String] = []
        var args: [SQLiteValue] = []
        if let startDate {
            clauses.append("date_string >= ?")
            args.append(.text(startDate))
        }
        if let endDate {
            clauses.append("date_string <= ?")
            args.append(.text(endDate))
        }
        let whereSQL = clauses.isEmpty ? "" : "WHERE " + clauses.joined(separator: " AND ")
        let rows = try await db.query(
            "SELECT date_string, SUM(seconds) AS total_sec FROM tb_reading_time \(whereSQL) GROUP BY date_string ORDER BY date_string ASC;",
            arguments: args
        )
        return rows.compactMap { row in
            guard let dateStr = row.string("date_string") else { return nil }
            return DailyReadingTotal(dateString: dateStr, seconds: row.int("total_sec") ?? 0)
        }
    }

    public func totalSeconds(bookId: Int64? = nil) async throws -> Int {
        if let bookId {
            let row = try await db.queryOne(
                "SELECT COALESCE(SUM(seconds), 0) AS total_sec FROM tb_reading_time WHERE book_id = ?;",
                arguments: [.integer(bookId)]
            )
            return row?.int("total_sec") ?? 0
        }
        let row = try await db.queryOne("SELECT COALESCE(SUM(seconds), 0) AS total_sec FROM tb_reading_time;")
        return row?.int("total_sec") ?? 0
    }

    public func totalSecondsByBook(from startDate: String? = nil, to endDate: String? = nil) async throws -> [Int64: Int] {
        var clauses: [String] = []
        var args: [SQLiteValue] = []
        if let startDate {
            clauses.append("date_string >= ?")
            args.append(.text(startDate))
        }
        if let endDate {
            clauses.append("date_string <= ?")
            args.append(.text(endDate))
        }
        let whereSQL = clauses.isEmpty ? "" : "WHERE " + clauses.joined(separator: " AND ")
        let rows = try await db.query(
            "SELECT book_id, SUM(seconds) AS total_sec FROM tb_reading_time \(whereSQL) GROUP BY book_id;",
            arguments: args
        )
        var map: [Int64: Int] = [:]
        for row in rows {
            if let bid = row.int64("book_id") {
                map[bid] = row.int("total_sec") ?? 0
            }
        }
        return map
    }

    public func streakInfo(referenceDate: Date = Date()) async throws -> ReadingStreakInfo {
        let rows = try await db.query(
            "SELECT DISTINCT date_string FROM tb_reading_time WHERE seconds > 0 ORDER BY date_string ASC;"
        )
        let dateStrings = rows.compactMap { $0.string("date_string") }
        guard !dateStrings.isEmpty else {
            return ReadingStreakInfo()
        }

        let calendar = Calendar.current
        let parsedDates = dateStrings.compactMap { ReadingTime.parseDate($0, calendar: calendar) }
        var longest = 0
        var run = 0
        var prevDate: Date?
        for d in parsedDates {
            if let prev = prevDate,
               let nextExpected = calendar.date(byAdding: .day, value: 1, to: prev),
               calendar.isDate(nextExpected, inSameDayAs: d) {
                run += 1
            } else {
                run = 1
            }
            if run > longest { longest = run }
            prevDate = d
        }

        // Calculate current streak anchored to today or yesterday
        let dateSet = Set(dateStrings)
        var current = 0
        var cursor = calendar.startOfDay(for: referenceDate)
        let todayKey = ReadingTime.dateString(for: cursor, calendar: calendar)
        if !dateSet.contains(todayKey),
           let yesterday = calendar.date(byAdding: .day, value: -1, to: cursor) {
            cursor = yesterday
        }
        while dateSet.contains(ReadingTime.dateString(for: cursor, calendar: calendar)) {
            current += 1
            guard let prev = calendar.date(byAdding: .day, value: -1, to: cursor) else { break }
            cursor = prev
        }

        return ReadingStreakInfo(
            currentStreakDays: current,
            longestStreakDays: longest,
            totalReadingDays: dateStrings.count,
            lastReadDateString: dateStrings.last
        )
    }

    public func delete(bookId: Int64, dateString: String) async throws {
        try await db.execute(
            "DELETE FROM tb_reading_time WHERE book_id = ? AND date_string = ?;",
            arguments: [.integer(bookId), .text(dateString)]
        )
    }

    public func delete(id: Int64) async throws {
        try await db.execute("DELETE FROM tb_reading_time WHERE id = ?;", arguments: [.integer(id)])
    }

    static func mapRow(_ row: SQLiteRow) -> ReadingTime {
        ReadingTime(
            id: row.int64("id") ?? 0,
            bookId: row.int64("book_id") ?? 0,
            dateString: row.string("date_string") ?? "",
            seconds: row.int("seconds") ?? 0
        )
    }
}

// MARK: - GroupRepository

public struct GroupRepository: Sendable {
    public let db: DatabaseManager

    public init(db: DatabaseManager) {
        self.db = db
    }

    public func fetchAll(includeDeleted: Bool = false) async throws -> [BookGroup] {
        let sql = includeDeleted
            ? "SELECT * FROM tb_groups ORDER BY id ASC;"
            : "SELECT * FROM tb_groups WHERE is_deleted = 0 ORDER BY id ASC;"
        let rows = try await db.query(sql)
        return rows.map(Self.mapRow)
    }

    public func fetch(id: Int64) async throws -> BookGroup? {
        let row = try await db.queryOne("SELECT * FROM tb_groups WHERE id = ? LIMIT 1;", arguments: [.integer(id)])
        return row.map(Self.mapRow)
    }

    public func fetchChildren(parentId: Int64) async throws -> [BookGroup] {
        let rows = try await db.query(
            "SELECT * FROM tb_groups WHERE is_deleted = 0 AND parent_id = ? ORDER BY name COLLATE NOCASE ASC;",
            arguments: [.integer(parentId)]
        )
        return rows.map(Self.mapRow)
    }

    public func search(query: String) async throws -> [BookGroup] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return [] }
        let pattern = "%\(BookRepository.escapeLike(trimmed))%"
        let rows = try await db.query(
            "SELECT * FROM tb_groups WHERE is_deleted = 0 AND id != 0 AND name LIKE ? ESCAPE '\\' ORDER BY name COLLATE NOCASE ASC;",
            arguments: [.text(pattern)]
        )
        return rows.map(Self.mapRow)
    }

    @discardableResult
    public func insert(name: String, parentId: Int64? = 0) async throws -> BookGroup {
        let now = Date()
        let id = try await db.insert(
            """
            INSERT INTO tb_groups (name, parent_id, is_deleted, create_time, update_time)
            VALUES (?, ?, 0, ?, ?);
            """,
            arguments: [.text(name), .from(parentId), .from(now), .from(now)]
        )
        return BookGroup(id: id, name: name, parentId: parentId, isDeleted: false, createTime: now, updateTime: now)
    }

    public func rename(id: Int64, name: String) async throws {
        guard id != 0 else { return }
        try await db.execute(
            "UPDATE tb_groups SET name = ?, update_time = ? WHERE id = ?;",
            arguments: [.text(name), .from(Date()), .integer(id)]
        )
    }

    public func move(id: Int64, newParentId: Int64?) async throws {
        guard id != 0, newParentId != id else { return }
        try await db.execute(
            "UPDATE tb_groups SET parent_id = ?, update_time = ? WHERE id = ?;",
            arguments: [.from(newParentId), .from(Date()), .integer(id)]
        )
    }

    /// Atomically moves books & child groups to the parent group (or root 0) and soft-deletes the group.
    public func dissolve(id: Int64) async throws {
        guard id != 0 else { return }
        let now = Date()
        try await db.inTransaction { conn in
            let row = try conn.queryOne("SELECT parent_id FROM tb_groups WHERE id = ? LIMIT 1;", arguments: [.integer(id)])
            let targetParent = row?.int64("parent_id") ?? 0
            try conn.execute(
                "UPDATE tb_books SET group_id = ?, update_time = ? WHERE group_id = ?;",
                arguments: [.integer(targetParent), .from(now), .integer(id)]
            )
            try conn.execute(
                "UPDATE tb_groups SET parent_id = ?, update_time = ? WHERE parent_id = ?;",
                arguments: [.integer(targetParent), .from(now), .integer(id)]
            )
            try conn.execute(
                "UPDATE tb_groups SET is_deleted = 1, update_time = ? WHERE id = ?;",
                arguments: [.from(now), .integer(id)]
            )
        }
    }

    static func mapRow(_ row: SQLiteRow) -> BookGroup {
        BookGroup(
            id: row.int64("id") ?? 0,
            name: row.string("name") ?? "",
            parentId: row.int64("parent_id"),
            isDeleted: row.bool("is_deleted"),
            createTime: row.date("create_time") ?? Date(),
            updateTime: row.date("update_time") ?? Date()
        )
    }
}

// MARK: - TagRepository

public struct TagRepository: Sendable {
    public let db: DatabaseManager

    public init(db: DatabaseManager) {
        self.db = db
    }

    public func fetchAll() async throws -> [BookTag] {
        let rows = try await db.query("SELECT * FROM tb_tags ORDER BY name COLLATE NOCASE ASC;")
        return rows.map(Self.mapRow)
    }

    public func fetch(id: Int64) async throws -> BookTag? {
        let row = try await db.queryOne("SELECT * FROM tb_tags WHERE id = ? LIMIT 1;", arguments: [.integer(id)])
        return row.map(Self.mapRow)
    }

    public func fetchByName(_ name: String) async throws -> BookTag? {
        let row = try await db.queryOne(
            "SELECT * FROM tb_tags WHERE name = ? COLLATE NOCASE LIMIT 1;",
            arguments: [.text(name.trimmingCharacters(in: .whitespacesAndNewlines))]
        )
        return row.map(Self.mapRow)
    }

    public func search(query: String) async throws -> [BookTag] {
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return [] }
        let pattern = "%\(BookRepository.escapeLike(trimmed))%"
        let rows = try await db.query(
            "SELECT * FROM tb_tags WHERE name LIKE ? ESCAPE '\\' ORDER BY name COLLATE NOCASE ASC;",
            arguments: [.text(pattern)]
        )
        return rows.map(Self.mapRow)
    }

    @discardableResult
    public func upsertTag(name: String, colorRGB: Int? = nil) async throws -> BookTag {
        let trimmed = name.trimmingCharacters(in: .whitespacesAndNewlines)
        let color = (colorRGB ?? 0x4A90E2) & 0x00FFFFFF
        return try await db.inTransaction { conn in
            if let existing = try conn.queryOne(
                "SELECT * FROM tb_tags WHERE name = ? COLLATE NOCASE LIMIT 1;",
                arguments: [.text(trimmed)]
            ) {
                let tag = Self.mapRow(existing)
                if let colorRGB {
                    let sanitized = colorRGB & 0x00FFFFFF
                    try conn.execute(
                        "UPDATE tb_tags SET color_rgb = ? WHERE id = ?;",
                        arguments: [.integer(Int64(sanitized)), .integer(tag.id)]
                    )
                    return BookTag(id: tag.id, name: tag.name, colorRGB: sanitized)
                }
                return tag
            }
            let id = try conn.insert(
                "INSERT INTO tb_tags (name, color_rgb) VALUES (?, ?);",
                arguments: [.text(trimmed), .integer(Int64(color))]
            )
            return BookTag(id: id, name: trimmed, colorRGB: color)
        }
    }

    public func updateTag(id: Int64, name: String? = nil, colorRGB: Int? = nil) async throws {
        var updates: [String] = []
        var args: [SQLiteValue] = []
        if let name {
            updates.append("name = ?")
            args.append(.text(name.trimmingCharacters(in: .whitespacesAndNewlines)))
        }
        if let colorRGB {
            updates.append("color_rgb = ?")
            args.append(.integer(Int64(colorRGB & 0x00FFFFFF)))
        }
        guard !updates.isEmpty else { return }
        args.append(.integer(id))
        try await db.execute(
            "UPDATE tb_tags SET \(updates.joined(separator: ", ")) WHERE id = ?;",
            arguments: args
        )
    }

    public func deleteTag(id: Int64) async throws {
        try await db.execute("DELETE FROM tb_tags WHERE id = ?;", arguments: [.integer(id)])
    }

    public func fetchTags(forBookId bookId: Int64) async throws -> [BookTag] {
        let rows = try await db.query(
            """
            SELECT t.* FROM tb_tags t
            JOIN tb_book_tags bt ON bt.tag_id = t.id
            WHERE bt.book_id = ?
            ORDER BY t.name COLLATE NOCASE ASC;
            """,
            arguments: [.integer(bookId)]
        )
        return rows.map(Self.mapRow)
    }

    public func fetchBookIds(forTagId tagId: Int64) async throws -> [Int64] {
        let rows = try await db.query(
            "SELECT book_id FROM tb_book_tags WHERE tag_id = ?;",
            arguments: [.integer(tagId)]
        )
        return rows.compactMap { $0.int64("book_id") }
    }

    /// Returns a map from bookId -> [BookTag]. When `bookIds` is nil or empty, returns tags for ALL books.
    public func fetchBookIdToTagsMap(bookIds: [Int64]? = nil) async throws -> [Int64: [BookTag]] {
        let rows: [SQLiteRow]
        if let bookIds, !bookIds.isEmpty {
            let placeholders = Array(repeating: "?", count: bookIds.count).joined(separator: ",")
            rows = try await db.query(
                """
                SELECT bt.book_id, t.id, t.name, t.color_rgb
                FROM tb_book_tags bt
                JOIN tb_tags t ON t.id = bt.tag_id
                WHERE bt.book_id IN (\(placeholders))
                ORDER BY t.name COLLATE NOCASE ASC;
                """,
                arguments: bookIds.map { .integer($0) }
            )
        } else {
            rows = try await db.query(
                """
                SELECT bt.book_id, t.id, t.name, t.color_rgb
                FROM tb_book_tags bt
                JOIN tb_tags t ON t.id = bt.tag_id
                ORDER BY t.name COLLATE NOCASE ASC;
                """
            )
        }
        var map: [Int64: [BookTag]] = [:]
        for row in rows {
            guard let bookId = row.int64("book_id") else { continue }
            let tag = Self.mapRow(row)
            map[bookId, default: []].append(tag)
        }
        return map
    }

    public func addTag(tagId: Int64, toBookId bookId: Int64) async throws {
        try await db.execute(
            "INSERT OR IGNORE INTO tb_book_tags (book_id, tag_id) VALUES (?, ?);",
            arguments: [.integer(bookId), .integer(tagId)]
        )
    }

    public func removeTag(tagId: Int64, fromBookId bookId: Int64) async throws {
        try await db.execute(
            "DELETE FROM tb_book_tags WHERE book_id = ? AND tag_id = ?;",
            arguments: [.integer(bookId), .integer(tagId)]
        )
    }

    public func setTags(tagIds: [Int64], forBookId bookId: Int64) async throws {
        try await db.inTransaction { conn in
            try conn.execute("DELETE FROM tb_book_tags WHERE book_id = ?;", arguments: [.integer(bookId)])
            for tagId in Set(tagIds) {
                try conn.execute(
                    "INSERT OR IGNORE INTO tb_book_tags (book_id, tag_id) VALUES (?, ?);",
                    arguments: [.integer(bookId), .integer(tagId)]
                )
            }
        }
    }

    static func mapRow(_ row: SQLiteRow) -> BookTag {
        BookTag(
            id: row.int64("id") ?? 0,
            name: row.string("name") ?? "",
            colorRGB: row.int("color_rgb") ?? 0x4A90E2
        )
    }
}

// MARK: - ThemeRepository

public struct ThemeRepository: Sendable {
    public let db: DatabaseManager

    public init(db: DatabaseManager) {
        self.db = db
    }

    public func fetchAll() async throws -> [ReadTheme] {
        let rows = try await db.query("SELECT * FROM tb_themes ORDER BY id ASC;")
        return rows.map(Self.mapRow)
    }

    @discardableResult
    public func insert(_ theme: ReadTheme) async throws -> ReadTheme {
        var copy = theme
        let id = try await db.insert(
            """
            INSERT INTO tb_themes (name, background_color_hex, text_color_hex, accent_color_hex, background_image_path, is_dark)
            VALUES (?, ?, ?, ?, ?, ?);
            """,
            arguments: [
                .text(copy.name),
                .text(copy.backgroundColorHex),
                .text(copy.textColorHex),
                .text(copy.accentColorHex),
                .text(copy.backgroundImagePath),
                .from(copy.isDark)
            ]
        )
        copy.id = id
        return copy
    }

    public func update(_ theme: ReadTheme) async throws {
        try await db.execute(
            """
            UPDATE tb_themes SET
                name = ?, background_color_hex = ?, text_color_hex = ?,
                accent_color_hex = ?, background_image_path = ?, is_dark = ?
            WHERE id = ?;
            """,
            arguments: [
                .text(theme.name),
                .text(theme.backgroundColorHex),
                .text(theme.textColorHex),
                .text(theme.accentColorHex),
                .text(theme.backgroundImagePath),
                .from(theme.isDark),
                .integer(theme.id)
            ]
        )
    }

    public func delete(id: Int64) async throws {
        try await db.execute("DELETE FROM tb_themes WHERE id = ?;", arguments: [.integer(id)])
    }

    static func mapRow(_ row: SQLiteRow) -> ReadTheme {
        ReadTheme(
            id: row.int64("id") ?? 0,
            name: row.string("name") ?? "默认主题",
            backgroundColorHex: row.string("background_color_hex") ?? "FBFBF3",
            textColorHex: row.string("text_color_hex") ?? "2C2C2E",
            accentColorHex: row.string("accent_color_hex") ?? "007AFF",
            backgroundImagePath: row.string("background_image_path") ?? "",
            isDark: row.bool("is_dark")
        )
    }
}

// MARK: - AIConversationRepository

public struct AIConversationRepository: Sendable {
    public let db: DatabaseManager

    public init(db: DatabaseManager) {
        self.db = db
    }

    public func fetchAll(bookId: Int64? = nil) async throws -> [AIConversation] {
        let rows: [SQLiteRow]
        if let bookId {
            rows = try await db.query(
                "SELECT * FROM tb_ai_conversations WHERE book_id = ? ORDER BY update_time DESC;",
                arguments: [.integer(bookId)]
            )
        } else {
            rows = try await db.query("SELECT * FROM tb_ai_conversations ORDER BY update_time DESC;")
        }
        var conversations: [AIConversation] = []
        conversations.reserveCapacity(rows.count)
        for row in rows {
            var conv = Self.mapConversation(row)
            conv.messages = try await fetchMessages(conversationId: conv.id)
            conversations.append(conv)
        }
        return conversations
    }

    public func fetch(id: String) async throws -> AIConversation? {
        guard let row = try await db.queryOne(
            "SELECT * FROM tb_ai_conversations WHERE id = ? LIMIT 1;",
            arguments: [.text(id)]
        ) else {
            return nil
        }
        var conv = Self.mapConversation(row)
        conv.messages = try await fetchMessages(conversationId: id)
        return conv
    }

    public func fetchMessages(conversationId: String) async throws -> [AIMessage] {
        let rows = try await db.query(
            "SELECT * FROM tb_ai_messages WHERE conversation_id = ? ORDER BY sequence_order ASC, timestamp ASC;",
            arguments: [.text(conversationId)]
        )
        return rows.map(Self.mapMessage)
    }

    public func saveConversation(_ conversation: AIConversation) async throws {
        let encoder = JSONEncoder()
        try await db.inTransaction { conn in
            try conn.execute(
                """
                INSERT INTO tb_ai_conversations (id, title, book_id, provider_id, model, create_time, update_time)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT(id) DO UPDATE SET
                    title = excluded.title,
                    book_id = excluded.book_id,
                    provider_id = excluded.provider_id,
                    model = excluded.model,
                    update_time = excluded.update_time;
                """,
                arguments: [
                    .text(conversation.id),
                    .text(conversation.title),
                    .from(conversation.bookId),
                    .text(conversation.providerId),
                    .text(conversation.model),
                    .from(conversation.createTime),
                    .from(conversation.updateTime)
                ]
            )
            try conn.execute(
                "DELETE FROM tb_ai_messages WHERE conversation_id = ?;",
                arguments: [.text(conversation.id)]
            )
            for (index, msg) in conversation.messages.enumerated() {
                let stepsJSON = (try? String(data: encoder.encode(msg.toolSteps), encoding: .utf8)) ?? "[]"
                try conn.execute(
                    """
                    INSERT INTO tb_ai_messages (
                        id, conversation_id, role, content, reasoning_content, tool_steps_json, timestamp, sequence_order
                    ) VALUES (?, ?, ?, ?, ?, ?, ?, ?);
                    """,
                    arguments: [
                        .text(msg.id),
                        .text(conversation.id),
                        .text(msg.role.rawValue),
                        .text(msg.content),
                        .from(msg.reasoningContent),
                        .text(stepsJSON),
                        .from(msg.timestamp),
                        .integer(Int64(index))
                    ]
                )
            }
        }
    }

    public func appendMessage(_ message: AIMessage, toConversationId conversationId: String) async throws {
        let encoder = JSONEncoder()
        let stepsJSON = (try? String(data: encoder.encode(message.toolSteps), encoding: .utf8)) ?? "[]"
        try await db.inTransaction { conn in
            let maxOrder = try conn.queryOne(
                "SELECT COALESCE(MAX(sequence_order), -1) AS max_ord FROM tb_ai_messages WHERE conversation_id = ?;",
                arguments: [.text(conversationId)]
            )?.int64("max_ord") ?? -1
            try conn.execute(
                """
                INSERT OR REPLACE INTO tb_ai_messages (
                    id, conversation_id, role, content, reasoning_content, tool_steps_json, timestamp, sequence_order
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?);
                """,
                arguments: [
                    .text(message.id),
                    .text(conversationId),
                    .text(message.role.rawValue),
                    .text(message.content),
                    .from(message.reasoningContent),
                    .text(stepsJSON),
                    .from(message.timestamp),
                    .integer(maxOrder + 1)
                ]
            )
            try conn.execute(
                "UPDATE tb_ai_conversations SET update_time = ? WHERE id = ?;",
                arguments: [.from(Date()), .text(conversationId)]
            )
        }
    }

    public func updateTitle(conversationId: String, title: String) async throws {
        try await db.execute(
            "UPDATE tb_ai_conversations SET title = ?, update_time = ? WHERE id = ?;",
            arguments: [.text(title), .from(Date()), .text(conversationId)]
        )
    }

    public func delete(id: String) async throws {
        try await db.execute("DELETE FROM tb_ai_conversations WHERE id = ?;", arguments: [.text(id)])
    }

    public func deleteAll() async throws {
        try await db.execute("DELETE FROM tb_ai_conversations;")
    }

    static func mapConversation(_ row: SQLiteRow) -> AIConversation {
        AIConversation(
            id: row.string("id") ?? UUID().uuidString,
            title: row.string("title") ?? "新对话",
            bookId: row.int64("book_id"),
            providerId: row.string("provider_id") ?? "",
            model: row.string("model") ?? "",
            createTime: row.date("create_time") ?? Date(),
            updateTime: row.date("update_time") ?? Date(),
            messages: []
        )
    }

    static func mapMessage(_ row: SQLiteRow) -> AIMessage {
        let stepsJSON = row.string("tool_steps_json") ?? "[]"
        let steps: [AIToolStep]
        if let data = stepsJSON.data(using: .utf8),
           let decoded = try? JSONDecoder().decode([AIToolStep].self, from: data) {
            steps = decoded
        } else {
            steps = []
        }
        return AIMessage(
            id: row.string("id") ?? UUID().uuidString,
            conversationId: row.string("conversation_id") ?? "",
            role: AIMessageRole(rawValue: row.string("role") ?? "assistant") ?? .assistant,
            content: row.string("content") ?? "",
            reasoningContent: row.string("reasoning_content"),
            toolSteps: steps,
            timestamp: row.date("timestamp") ?? Date()
        )
    }
}
