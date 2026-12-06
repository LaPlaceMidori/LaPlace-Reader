import Foundation

public struct AnxMigrationReport: Codable, Hashable, Sendable {
    public var booksImported: Int
    public var skippedDuplicateBooks: Int
    public var notesImported: Int
    public var readingRecordsImported: Int
    public var groupsImported: Int
    public var tagsImported: Int
    public var themesImported: Int

    public init(
        booksImported: Int = 0,
        skippedDuplicateBooks: Int = 0,
        notesImported: Int = 0,
        readingRecordsImported: Int = 0,
        groupsImported: Int = 0,
        tagsImported: Int = 0,
        themesImported: Int = 0
    ) {
        self.booksImported = booksImported
        self.skippedDuplicateBooks = skippedDuplicateBooks
        self.notesImported = notesImported
        self.readingRecordsImported = readingRecordsImported
        self.groupsImported = groupsImported
        self.tagsImported = tagsImported
        self.themesImported = themesImported
    }
}

/// Imports legacy Anx Reader SQLite v7 (`app_database.db`) databases cleanly into LaPlace Reader's normalized SQLite schema.
public struct AnxReaderMigrationImporter: Sendable {
    private let targetDB: DatabaseManager
    private let storage: AppStoragePaths

    public init(targetDB: DatabaseManager, storage: AppStoragePaths = .shared) {
        self.targetDB = targetDB
        self.storage = storage
    }

    public func importLegacyDatabase(
        from legacyDBURL: URL,
        sourceDataDirectory: URL? = nil
    ) async throws -> AnxMigrationReport {
        guard FileManager.default.fileExists(atPath: legacyDBURL.path) else {
            throw DatabaseError.invalidDatabaseFile(reason: "未找到旧版 Anx Reader 数据库：\(legacyDBURL.path)")
        }

        let legacyConn = try SQLiteConnection(path: legacyDBURL.path, readOnly: true)
        defer { legacyConn.close() }

        let tables = Set(
            try legacyConn.query("SELECT name FROM sqlite_master WHERE type = 'table';")
                .compactMap { $0.string("name") }
        )
        guard tables.contains("tb_books") else {
            throw DatabaseError.invalidDatabaseFile(reason: "旧版 Anx 数据库中缺少 tb_books 表")
        }

        let legacyGroups = tables.contains("tb_groups")
            ? try legacyConn.query("SELECT * FROM tb_groups WHERE id != 0 AND COALESCE(is_deleted, 0) = 0 ORDER BY id ASC;")
            : []
        let legacyBooks = try legacyConn.query("SELECT * FROM tb_books WHERE COALESCE(is_deleted, 0) = 0 ORDER BY id ASC;")
        let legacyNotes = tables.contains("tb_notes")
            ? try legacyConn.query("SELECT * FROM tb_notes ORDER BY id ASC;")
            : []
        let legacyReadingTime = tables.contains("tb_reading_time")
            ? try legacyConn.query("SELECT * FROM tb_reading_time ORDER BY id ASC;")
            : []
        let legacyThemes = tables.contains("tb_themes")
            ? try legacyConn.query("SELECT * FROM tb_themes ORDER BY id ASC;")
            : []
        let legacyTags = tables.contains("tb_styles")
            ? try legacyConn.query("SELECT * FROM tb_styles WHERE ABS(font_size - 1.0) < 0.0001 AND font_family IS NOT NULL;")
            : []
        let legacyTagRels = tables.contains("tb_styles")
            ? try legacyConn.query("SELECT * FROM tb_styles WHERE ABS(font_size - 2.0) < 0.0001;")
            : []

        let groupRepo = GroupRepository(db: targetDB)
        let bookRepo = BookRepository(db: targetDB)
        let noteRepo = NoteRepository(db: targetDB)
        let timeRepo = ReadingTimeRepository(db: targetDB)
        let tagRepo = TagRepository(db: targetDB)
        let themeRepo = ThemeRepository(db: targetDB)

        var report = AnxMigrationReport()
        var groupIdMap: [Int64: Int64] = [0: 0]
        var bookIdMap: [Int64: Int64] = [:]
        var tagIdMap: [Int64: Int64] = [:]

        // 1. Groups (two passes to safely preserve nested parent_id)
        for row in legacyGroups {
            guard let oldId = row.int64("id") else { continue }
            let name = row.string("name") ?? "导入的分组"
            let created = try await groupRepo.insert(name: name, parentId: 0)
            groupIdMap[oldId] = created.id
            report.groupsImported += 1
        }
        for row in legacyGroups {
            guard let oldId = row.int64("id"),
                  let newId = groupIdMap[oldId],
                  let oldParent = row.int64("parent_id"),
                  let newParent = groupIdMap[oldParent],
                  newParent != newId else { continue }
            try await groupRepo.move(id: newId, newParentId: newParent)
        }

        // 2. Books
        let fm = FileManager.default
        try storage.ensureDirectoriesExist()
        for row in legacyBooks {
            guard let oldBookId = row.int64("id") else { continue }
            let title = row.string("title") ?? "未命名书籍"
            let author = row.string("author") ?? ""
            let md5 = row.string("file_md5")

            if let md5, !md5.isEmpty, let existing = try await bookRepo.fetchByMD5(md5) {
                bookIdMap[oldBookId] = existing.id
                report.skippedDuplicateBooks += 1
                continue
            }

            let rawFilePath = row.string("file_path") ?? ""
            let rawCoverPath = row.string("cover_path") ?? ""
            let fileName = URL(fileURLWithPath: rawFilePath).lastPathComponent
            let coverName = rawCoverPath.isEmpty ? "" : URL(fileURLWithPath: rawCoverPath).lastPathComponent
            var fileSize: Int64 = 0

            if let srcDir = sourceDataDirectory {
                if !fileName.isEmpty {
                    let srcFile = srcDir.appendingPathComponent("file").appendingPathComponent(fileName)
                    let dstFile = storage.filesDirectory.appendingPathComponent(fileName)
                    if fm.fileExists(atPath: srcFile.path) && !fm.fileExists(atPath: dstFile.path) {
                        try? fm.copyItem(at: srcFile, to: dstFile)
                    }
                    if let attrs = try? fm.attributesOfItem(atPath: dstFile.path),
                       let sz = (attrs[.size] as? NSNumber)?.int64Value {
                        fileSize = sz
                    }
                }
                if !coverName.isEmpty {
                    let srcCover = srcDir.appendingPathComponent("cover").appendingPathComponent(coverName)
                    let dstCover = storage.coversDirectory.appendingPathComponent(coverName)
                    if fm.fileExists(atPath: srcCover.path) && !fm.fileExists(atPath: dstCover.path) {
                        try? fm.copyItem(at: srcCover, to: dstCover)
                    }
                }
            }

            let format = BookFormat.from(fileExtension: URL(fileURLWithPath: fileName).pathExtension) ?? .epub
            let oldGroupId = row.int64("group_id") ?? 0
            let mappedGroupId = groupIdMap[oldGroupId] ?? 0
            let book = Book(
                title: title,
                author: author,
                description: row.string("description") ?? "",
                filePath: fileName.isEmpty ? rawFilePath : fileName,
                coverPath: coverName,
                format: format,
                lastReadPosition: row.string("last_read_position") ?? "",
                readingPercentage: row.double("reading_percentage") ?? 0.0,
                rating: row.double("rating") ?? 0.0,
                groupId: mappedGroupId,
                fileMd5: md5,
                fileSize: fileSize,
                isDeleted: false,
                createTime: row.date("create_time") ?? Date(),
                updateTime: row.date("update_time") ?? Date(),
                lastReadTime: row.date("update_time")
            )
            let inserted = try await bookRepo.insert(book)
            bookIdMap[oldBookId] = inserted.id
            report.booksImported += 1
        }

        // 3. Notes & Bookmarks
        for row in legacyNotes {
            guard let oldBookId = row.int64("book_id"),
                  let newBookId = bookIdMap[oldBookId] else { continue }
            let note = BookNote(
                bookId: newBookId,
                content: row.string("content") ?? "",
                location: row.string("cfi") ?? "",
                chapter: row.string("chapter") ?? "",
                type: BookNoteType.from(row.string("type") ?? "highlight"),
                colorHex: row.string("color") ?? "FFD54F",
                readerNote: row.string("reader_note"),
                createTime: row.date("create_time") ?? Date(),
                updateTime: row.date("update_time") ?? Date()
            )
            _ = try await noteRepo.upsertByLocation(note)
            report.notesImported += 1
        }

        // 4. Reading Time
        for row in legacyReadingTime {
            guard let oldBookId = row.int64("book_id"),
                  let newBookId = bookIdMap[oldBookId],
                  let dateStr = row.string("date"),
                  let sec = row.int("reading_time"), sec > 0 else { continue }
            let date = ReadingTime.parseDate(dateStr) ?? Date()
            try await timeRepo.record(bookId: newBookId, seconds: sec, date: date)
            report.readingRecordsImported += 1
        }

        // 5. Tags & Book-Tag relations (from legacy tb_styles polymorphic hack)
        for row in legacyTags {
            guard let oldTagId = row.int64("id"),
                  let name = row.string("font_family"),
                  !name.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else { continue }
            let color = Int(row.double("line_height") ?? Double(0x4A90E2)) & 0x00FFFFFF
            let tag = try await tagRepo.upsertTag(name: name, colorRGB: color)
            tagIdMap[oldTagId] = tag.id
            report.tagsImported += 1
        }
        for row in legacyTagRels {
            let oldBookId = Int64(row.double("line_height") ?? -1)
            let oldTagId = Int64(row.double("letter_spacing") ?? -1)
            guard let newBookId = bookIdMap[oldBookId],
                  let newTagId = tagIdMap[oldTagId] else { continue }
            try await tagRepo.addTag(tagId: newTagId, toBookId: newBookId)
        }

        // 6. Custom Themes
        let existingThemes = try await themeRepo.fetchAll()
        let existingPairs = Set(existingThemes.map { "\($0.backgroundColorHex)-\($0.textColorHex)" })
        for (idx, row) in legacyThemes.enumerated() {
            let bg = row.string("background_color") ?? ""
            let fg = row.string("text_color") ?? ""
            let theme = ReadTheme(
                name: "导入的主题 \(idx + 1)",
                backgroundColorHex: bg,
                textColorHex: fg,
                backgroundImagePath: row.string("background_image_path") ?? "",
                isDark: false
            )
            let pairKey = "\(theme.backgroundColorHex)-\(theme.textColorHex)"
            guard !theme.backgroundColorHex.isEmpty, !existingPairs.contains(pairKey) else { continue }
            _ = try await themeRepo.insert(theme)
            report.themesImported += 1
        }

        return report
    }
}
