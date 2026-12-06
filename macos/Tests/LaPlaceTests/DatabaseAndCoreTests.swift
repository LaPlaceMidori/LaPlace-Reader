import Foundation
import SQLite3
import XCTest
@testable import LaPlaceCore

final class DatabaseAndCoreTests: XCTestCase {
    private var tempDir: URL!
    private var storage: AppStoragePaths!
    private var db: DatabaseManager!

    override func setUp() async throws {
        try await super.setUp()
        tempDir = FileManager.default.temporaryDirectory
            .appendingPathComponent("LaPlaceCoreTests-\(UUID().uuidString)", isDirectory: true)
        try FileManager.default.createDirectory(at: tempDir, withIntermediateDirectories: true)
        storage = AppStoragePaths(baseDirectory: tempDir)
        try storage.ensureDirectoriesExist()
        db = DatabaseManager(databaseURL: storage.databaseFileURL)
        try await db.initialize()
    }

    override func tearDown() async throws {
        await db.close()
        if let tempDir {
            try? FileManager.default.removeItem(at: tempDir)
        }
        try await super.tearDown()
    }

    // MARK: - 1. SQLite WAL, Foreign Keys & Secondary Indexes

    func testSQLitePragmasSchemaAndIndexes() async throws {
        let journalRow = try await db.queryOne("PRAGMA journal_mode;")
        let journalMode = journalRow?.string("journal_mode")?.lowercased()
        XCTAssertEqual(journalMode, "wal", "Database must use WAL journal mode")

        let fkRow = try await db.queryOne("PRAGMA foreign_keys;")
        XCTAssertEqual(fkRow?.int("foreign_keys"), 1, "PRAGMA foreign_keys must be enabled")

        let versionRow = try await db.queryOne("PRAGMA user_version;")
        XCTAssertEqual(versionRow?.int("user_version"), Int(DatabaseManager.schemaVersion))

        // Verify all normalized tables exist (no tb_styles hack!)
        let tableRows = try await db.query("SELECT name FROM sqlite_master WHERE type = 'table';")
        let tables = Set(tableRows.compactMap { $0.string("name") })
        let expectedTables: Set<String> = [
            "tb_books", "tb_notes", "tb_reading_time", "tb_groups",
            "tb_tags", "tb_book_tags", "tb_themes",
            "tb_ai_conversations", "tb_ai_messages"
        ]
        XCTAssertTrue(expectedTables.isSubset(of: tables), "Missing tables: \(expectedTables.subtracting(tables))")
        XCTAssertFalse(tables.contains("tb_styles"), "Legacy polymorphic tb_styles hack must not exist")

        // Verify all required secondary indexes exist
        let indexRows = try await db.query("SELECT name FROM sqlite_master WHERE type = 'index';")
        let indexes = Set(indexRows.compactMap { $0.string("name") })
        let expectedIndexes: Set<String> = [
            "idx_books_group_id",
            "idx_books_is_deleted",
            "idx_books_file_md5",
            "idx_books_last_read",
            "idx_notes_book_id",
            "idx_notes_type",
            "idx_notes_book_location",
            "idx_reading_time_book_id",
            "idx_reading_time_date",
            "idx_book_tags_tag_id",
            "idx_groups_parent_id",
            "idx_ai_messages_conv_order"
        ]
        XCTAssertTrue(expectedIndexes.isSubset(of: indexes), "Missing indexes: \(expectedIndexes.subtracting(indexes))")
    }

    func testForeignKeyEnforcementAndCascades() async throws {
        let bookRepo = BookRepository(db: db)
        let noteRepo = NoteRepository(db: db)
        let timeRepo = ReadingTimeRepository(db: db)
        let tagRepo = TagRepository(db: db)
        let convRepo = AIConversationRepository(db: db)

        // Inserting a note referencing a non-existent book_id must fail due to foreign key enforcement
        let orphanNote = BookNote(bookId: 999_999, content: "Orphan", location: "ch0:0")
        do {
            _ = try await noteRepo.insert(orphanNote)
            XCTFail("Expected foreign key constraint violation when inserting note for nonexistent book")
        } catch {
            // Expected
        }

        // Insert a real book + note + reading time + tag relation + AI conversation
        let book = try await bookRepo.insert(Book(title: "Cascade Book", author: "Author", filePath: "cascade.epub"))
        _ = try await noteRepo.insert(BookNote(bookId: book.id, content: "Quote", location: "0:10"))
        try await timeRepo.record(bookId: book.id, seconds: 120, date: Date())
        let tag = try await tagRepo.upsertTag(name: "SciFi", colorRGB: 0x112233)
        try await tagRepo.addTag(tagId: tag.id, toBookId: book.id)

        let conv = AIConversation(
            id: "conv-cascade-1",
            title: "Book Discussion",
            bookId: book.id,
            providerId: "openai",
            model: "gpt-4o-mini",
            messages: [AIMessage(conversationId: "conv-cascade-1", role: .user, content: "Hello")]
        )
        try await convRepo.saveConversation(conv)

        // Hard deleting the book must cascade delete notes, reading time, book_tags, and SET NULL on conversation.book_id
        try await bookRepo.hardDelete(id: book.id)

        let notesAfter = try await noteRepo.fetchNotes(bookId: book.id)
        XCTAssertTrue(notesAfter.isEmpty)
        let timeAfter = try await timeRepo.fetch(bookId: book.id)
        XCTAssertTrue(timeAfter.isEmpty)
        let tagsAfter = try await tagRepo.fetchTags(forBookId: book.id)
        XCTAssertTrue(tagsAfter.isEmpty)

        let convAfter = try await convRepo.fetch(id: "conv-cascade-1")
        XCTAssertNotNil(convAfter)
        XCTAssertNil(convAfter?.bookId, "AI conversation book_id should be SET NULL when book is deleted")
    }

    // MARK: - 2. CRUD for Books, Notes, Groups, Tags, ReadingTime, Themes, AI Conversations

    func testBooksCRUDAndSearch() async throws {
        let repo = BookRepository(db: db)

        let inserted = try await repo.insert(Book(
            title: "The 100% Native_Book",
            author: "Jane Doe",
            description: "Deep dive into Swift 6",
            filePath: "native_book.epub",
            coverPath: "native_book.png",
            format: .epub,
            fileMd5: "ABCDEF0123456789ABCDEF0123456789",
            fileSize: 4096
        ))
        XCTAssertGreaterThan(inserted.id, 0)

        let fetched = try await repo.fetch(id: inserted.id)
        XCTAssertEqual(fetched?.title, "The 100% Native_Book")
        XCTAssertEqual(fetched?.format, .epub)
        XCTAssertEqual(fetched?.fileSize, 4096)

        // Case-insensitive MD5 lookup
        let byMd5 = try await repo.fetchByMD5("abcdef0123456789abcdef0123456789")
        XCTAssertEqual(byMd5?.id, inserted.id)

        // LIKE wildcard escaping (% and _ must match literally)
        let wildcardMatch = try await repo.search(query: "100% Native_")
        XCTAssertEqual(wildcardMatch.count, 1)
        let nonMatch = try await repo.search(query: "100X NativeX")
        XCTAssertTrue(nonMatch.isEmpty)

        // Reading progress clamping & update
        try await repo.updateReadingProgress(bookId: inserted.id, position: "ch2:42", percentage: 1.5)
        let progressed = try await repo.fetch(id: inserted.id)
        XCTAssertEqual(progressed?.lastReadPosition, "ch2:42")
        XCTAssertEqual(progressed?.readingPercentage, 1.0)
        XCTAssertTrue(progressed?.isFinished == true)

        // Full update
        var modified = try XCTUnwrap(progressed)
        modified.rating = 4.5
        modified.author = "Jane M. Doe"
        try await repo.update(modified)
        let reloaded = try await repo.fetch(id: inserted.id)
        XCTAssertEqual(reloaded?.rating, 4.5)
        XCTAssertEqual(reloaded?.author, "Jane M. Doe")

        // Soft delete hides from default fetchAll & countNonDeleted
        let countBeforeDelete = try await repo.countNonDeleted()
        XCTAssertEqual(countBeforeDelete, 1)
        try await repo.softDelete(id: inserted.id)
        let countAfterDelete = try await repo.countNonDeleted()
        XCTAssertEqual(countAfterDelete, 0)
        let activeAfterDelete = try await repo.fetchAll()
        XCTAssertTrue(activeAfterDelete.isEmpty)
        let allIncludingDeleted = try await repo.fetchAll(includeDeleted: true)
        XCTAssertEqual(allIncludingDeleted.count, 1)
    }

    func testNotesCRUDFilteringAndTimestampUpsert() async throws {
        let bookRepo = BookRepository(db: db)
        let noteRepo = NoteRepository(db: db)

        let book = try await bookRepo.insert(Book(title: "Notes Book", author: "A", filePath: "n.epub"))

        let t1 = Date(timeIntervalSince1970: 1_700_000_000)
        let t2 = Date(timeIntervalSince1970: 1_700_000_500)
        let t0 = Date(timeIntervalSince1970: 1_699_999_000)

        let n1 = try await noteRepo.insert(BookNote(
            bookId: book.id,
            content: "First highlight text",
            location: "ch1:10-30",
            chapter: "Chapter 1",
            type: .highlight,
            colorHex: "#ffd54f",
            readerNote: "Great point",
            createTime: t1,
            updateTime: t1
        ))
        let n2 = try await noteRepo.insert(BookNote(
            bookId: book.id,
            content: "Bookmark marker",
            location: "ch2:0",
            chapter: "Chapter 2",
            type: .bookmark,
            colorHex: "0.42",
            createTime: t2,
            updateTime: t2
        ))
        let n3 = try await noteRepo.insert(BookNote(
            bookId: book.id,
            content: "Wave underline passage",
            location: "ch3:5-20",
            chapter: "Chapter 3",
            type: .wave,
            colorHex: "64B5F6",
            createTime: t2,
            updateTime: t2
        ))

        // Filter by type and color
        let blueWaves = try await noteRepo.fetchNotes(bookId: book.id, types: [.wave], colors: ["#64b5f6"])
        XCTAssertEqual(blueWaves.map(\.id), [n3.id])

        // Counts exclude bookmarks by default
        let counts = try await noteRepo.noteCountsByBook(includeBookmarks: false)
        XCTAssertEqual(counts[book.id], 2)
        let totalWithBookmarks = try await noteRepo.totalCount(includeBookmarks: true)
        XCTAssertEqual(totalWithBookmarks, 3)

        // Search notes
        let searchHits = try await noteRepo.search(query: "Great point", bookId: book.id)
        XCTAssertEqual(searchHits.map(\.id), [n1.id])

        // Random highlight excludes bookmarks
        let rand = try await noteRepo.randomHighlight()
        XCTAssertNotNil(rand)
        XCTAssertNotEqual(rand?.0.type, .bookmark)

        // Timestamp-aware upsert: older updateTime should NOT overwrite
        let olderIncoming = BookNote(
            bookId: book.id,
            content: "Stale content",
            location: "ch1:10-30",
            chapter: "Chapter 1",
            type: .highlight,
            colorHex: "E57373",
            readerNote: "Stale note",
            createTime: t0,
            updateTime: t0
        )
        let kept = try await noteRepo.upsertByLocation(olderIncoming, forceOverwrite: false)
        XCTAssertEqual(kept.content, "First highlight text")

        // Newer updateTime SHOULD overwrite
        let newerIncoming = BookNote(
            bookId: book.id,
            content: "Updated highlight text",
            location: "ch1:10-30",
            chapter: "Chapter 1",
            type: .highlight,
            colorHex: "81C784",
            readerNote: "Refined thought",
            createTime: t1,
            updateTime: t2
        )
        let updated = try await noteRepo.upsertByLocation(newerIncoming, forceOverwrite: false)
        XCTAssertEqual(updated.id, n1.id)
        XCTAssertEqual(updated.content, "Updated highlight text")
        XCTAssertEqual(updated.colorHex, "81C784")

        // Batch delete
        try await noteRepo.deleteBatch(ids: [n2.id, n3.id])
        let remaining = try await noteRepo.fetchNotes(bookId: book.id)
        XCTAssertEqual(remaining.count, 1)
    }

    func testGroupsNestedHierarchyAndDissolve() async throws {
        let groupRepo = GroupRepository(db: db)
        let bookRepo = BookRepository(db: db)

        // Root group 0 must be seeded
        let root = try await groupRepo.fetch(id: 0)
        XCTAssertNotNil(root)

        let parent = try await groupRepo.insert(name: "Engineering", parentId: 0)
        let child = try await groupRepo.insert(name: "Compilers", parentId: parent.id)
        try await groupRepo.rename(id: child.id, name: "Swift Compilers")

        let children = try await groupRepo.fetchChildren(parentId: parent.id)
        XCTAssertEqual(children.map(\.name), ["Swift Compilers"])

        let searchGroups = try await groupRepo.search(query: "Swift")
        XCTAssertEqual(searchGroups.map(\.id), [child.id])

        // Assign book to child group, then dissolve child -> book moves up to parent
        let book = try await bookRepo.insert(Book(title: "Dragon Book", filePath: "dragon.pdf", format: .pdf, groupId: child.id))
        let grandchild = try await groupRepo.insert(name: "LLVM", parentId: child.id)

        try await groupRepo.dissolve(id: child.id)

        let bookAfter = try await bookRepo.fetch(id: book.id)
        XCTAssertEqual(bookAfter?.groupId, parent.id)

        let grandchildAfter = try await groupRepo.fetch(id: grandchild.id)
        XCTAssertEqual(grandchildAfter?.parentId, parent.id)

        let childAfter = try await groupRepo.fetch(id: child.id)
        XCTAssertEqual(childAfter?.isDeleted, true)
    }

    func testTagsCRUDAndBookTagMap() async throws {
        let bookRepo = BookRepository(db: db)
        let tagRepo = TagRepository(db: db)

        let b1 = try await bookRepo.insert(Book(title: "Book One", filePath: "1.epub"))
        let b2 = try await bookRepo.insert(Book(title: "Book Two", filePath: "2.epub"))

        let t1 = try await tagRepo.upsertTag(name: "Philosophy", colorRGB: 0xFF5500)
        // Case-insensitive upsert updates color rather than duplicating
        let t1Again = try await tagRepo.upsertTag(name: "philosophy", colorRGB: 0x00AAFF)
        XCTAssertEqual(t1.id, t1Again.id)
        XCTAssertEqual(t1Again.colorRGB, 0x00AAFF)
        XCTAssertEqual(t1Again.colorHex, "#00AAFF")
        XCTAssertEqual(BookTag.rgb(fromHex: "#00AAFF"), 0x00AAFF)

        let t2 = try await tagRepo.upsertTag(name: "History", colorRGB: 0x228833)

        try await tagRepo.addTag(tagId: t1.id, toBookId: b1.id)
        try await tagRepo.addTag(tagId: t2.id, toBookId: b1.id)
        try await tagRepo.addTag(tagId: t2.id, toBookId: b2.id)

        // Nil bookIds returns ALL books' tags
        let allMap = try await tagRepo.fetchBookIdToTagsMap(bookIds: nil)
        XCTAssertEqual(allMap[b1.id]?.count, 2)
        XCTAssertEqual(allMap[b2.id]?.count, 1)

        // Filtered bookIds returns only requested books
        let b2Map = try await tagRepo.fetchBookIdToTagsMap(bookIds: [b2.id])
        XCTAssertEqual(b2Map.keys.sorted(), [b2.id])

        // Replace tags on b1
        try await tagRepo.setTags(tagIds: [t2.id], forBookId: b1.id)
        let b1Tags = try await tagRepo.fetchTags(forBookId: b1.id)
        XCTAssertEqual(b1Tags.map(\.id), [t2.id])

        // Delete tag cascades relation
        try await tagRepo.deleteTag(id: t2.id)
        let b1TagsAfterDelete = try await tagRepo.fetchTags(forBookId: b1.id)
        XCTAssertTrue(b1TagsAfterDelete.isEmpty)
        let t2BooksAfterDelete = try await tagRepo.fetchBookIds(forTagId: t2.id)
        XCTAssertTrue(t2BooksAfterDelete.isEmpty)
    }

    func testReadingTimeAccumulationAndStreak() async throws {
        let bookRepo = BookRepository(db: db)
        let timeRepo = ReadingTimeRepository(db: db)

        let b1 = try await bookRepo.insert(Book(title: "Book A", filePath: "a.epub"))
        let b2 = try await bookRepo.insert(Book(title: "Book B", filePath: "b.epub"))

        let calendar = Calendar.current
        let today = calendar.startOfDay(for: Date())
        let dayMinus1 = try XCTUnwrap(calendar.date(byAdding: .day, value: -1, to: today))
        let dayMinus2 = try XCTUnwrap(calendar.date(byAdding: .day, value: -2, to: today))
        let dayMinus5 = try XCTUnwrap(calendar.date(byAdding: .day, value: -5, to: today))
        let dayMinus6 = try XCTUnwrap(calendar.date(byAdding: .day, value: -6, to: today))

        // Accumulate multiple sessions on same book + same day
        try await timeRepo.record(bookId: b1.id, seconds: 300, date: today)
        try await timeRepo.record(bookId: b1.id, seconds: 150, date: today)
        try await timeRepo.record(bookId: b2.id, seconds: 200, date: today)
        try await timeRepo.record(bookId: b1.id, seconds: 600, date: dayMinus1)
        try await timeRepo.record(bookId: b1.id, seconds: 400, date: dayMinus2)
        // Earlier 2-day streak separated by a gap
        try await timeRepo.record(bookId: b2.id, seconds: 100, date: dayMinus5)
        try await timeRepo.record(bookId: b2.id, seconds: 100, date: dayMinus6)

        let b1Total = try await timeRepo.totalSeconds(bookId: b1.id)
        XCTAssertEqual(b1Total, 1450)
        let overallTotal = try await timeRepo.totalSeconds(bookId: nil)
        XCTAssertEqual(overallTotal, 1850)

        let byBook = try await timeRepo.totalSecondsByBook()
        XCTAssertEqual(byBook[b1.id], 1450)
        XCTAssertEqual(byBook[b2.id], 400)

        let streak = try await timeRepo.streakInfo(referenceDate: today)
        XCTAssertEqual(streak.currentStreakDays, 3)
        XCTAssertEqual(streak.longestStreakDays, 3)
        XCTAssertEqual(streak.totalReadingDays, 5)
    }

    func testThemesAndAIConversationsCRUD() async throws {
        let themeRepo = ThemeRepository(db: db)
        let seeded = try await themeRepo.fetchAll()
        XCTAssertEqual(seeded.count, ReadTheme.defaultThemes.count)

        var custom = try await themeRepo.insert(ReadTheme(
            name: "Solarized Custom",
            backgroundColorHex: "#FDF6E3",
            textColorHex: "#657B83",
            accentColorHex: "#268BD2",
            isDark: false
        ))
        XCTAssertGreaterThan(custom.id, 0)
        custom.name = "Solarized Updated"
        try await themeRepo.update(custom)
        let allThemes = try await themeRepo.fetchAll()
        XCTAssertTrue(allThemes.contains { $0.id == custom.id && $0.name == "Solarized Updated" })
        try await themeRepo.delete(id: custom.id)
        let themesAfterDelete = try await themeRepo.fetchAll()
        XCTAssertEqual(themesAfterDelete.count, seeded.count)

        // AI Conversations + Messages + ToolSteps persistence
        let convRepo = AIConversationRepository(db: db)
        let step = AIToolStep(
            id: "step-1",
            toolName: "calculator",
            status: .success,
            inputJSON: "{\"expression\":\"2+2\"}",
            outputJSON: "{\"result\":4}"
        )
        let conv = AIConversation(
            id: "conv-1",
            title: "Math Help",
            bookId: nil,
            providerId: "openai",
            model: "gpt-4o",
            messages: [
                AIMessage(id: "m1", conversationId: "conv-1", role: .user, content: "What is 2+2?"),
                AIMessage(
                    id: "m2",
                    conversationId: "conv-1",
                    role: .assistant,
                    content: "4",
                    reasoningContent: "Let me compute 2+2.",
                    toolSteps: [step]
                )
            ]
        )
        try await convRepo.saveConversation(conv)

        try await convRepo.appendMessage(
            AIMessage(id: "m3", conversationId: "conv-1", role: .user, content: "Thanks!"),
            toConversationId: "conv-1"
        )
        try await convRepo.updateTitle(conversationId: "conv-1", title: "Math Solved")

        let loaded = try await convRepo.fetch(id: "conv-1")
        XCTAssertEqual(loaded?.title, "Math Solved")
        XCTAssertEqual(loaded?.messages.count, 3)
        XCTAssertEqual(loaded?.messages[1].reasoningContent, "Let me compute 2+2.")
        XCTAssertEqual(loaded?.messages[1].toolSteps.first?.toolName, "calculator")
        XCTAssertEqual(loaded?.messages[2].content, "Thanks!")

        // Deleting conversation cascades messages
        try await convRepo.delete(id: "conv-1")
        let deletedConv = try await convRepo.fetch(id: "conv-1")
        XCTAssertNil(deletedConv)
        let deletedMsgs = try await convRepo.fetchMessages(conversationId: "conv-1")
        XCTAssertTrue(deletedMsgs.isEmpty)
    }

    // MARK: - 3. VACUUM INTO Snapshot, Integrity Check, Backup & Atomic Replace

    func testVacuumSnapshotIntegrityCheckAndAtomicReplace() async throws {
        let bookRepo = BookRepository(db: db)
        let b1 = try await bookRepo.insert(Book(title: "Snapshot Book 1", author: "Alice", filePath: "s1.epub"))
        _ = try await bookRepo.insert(Book(title: "Snapshot Book 2", author: "Bob", filePath: "s2.epub"))

        let snapshotURL = tempDir.appendingPathComponent("snapshot.db")
        try await db.prepareConsistentSnapshot(to: snapshotURL)

        // Snapshot passes integrityCheck & reports exact book count
        XCTAssertTrue(try DatabaseManager.integrityCheck(at: snapshotURL))
        XCTAssertEqual(try DatabaseManager.inspectNonDeletedBookCount(at: snapshotURL), 2)

        // Header offsets 18 and 19 must be patched to legacy journal mode (1) so standalone snapshot opens without -wal
        let headerData = try Data(contentsOf: snapshotURL).prefix(20)
        XCTAssertEqual(headerData.count, 20)
        XCTAssertEqual(headerData[18], 1)
        XCTAssertEqual(headerData[19], 1)

        // Corrupted / tiny / missing files fail integrity check
        let tinyURL = tempDir.appendingPathComponent("tiny.db")
        try Data("not a db".utf8).write(to: tinyURL)
        XCTAssertThrowsError(try DatabaseManager.integrityCheck(at: tinyURL))

        let garbageURL = tempDir.appendingPathComponent("garbage.db")
        try Data(repeating: 0xAB, count: 4096).write(to: garbageURL)
        XCTAssertThrowsError(try DatabaseManager.integrityCheck(at: garbageURL))

        let missingURL = tempDir.appendingPathComponent("nonexistent.db")
        XCTAssertThrowsError(try DatabaseManager.integrityCheck(at: missingURL))

        // Backup pruning respects maxBackups
        for _ in 0..<4 {
            _ = try await db.backupDatabase(to: storage.backupsDirectory, maxBackups: 2)
            try await Task.sleep(nanoseconds: 15_000_000)
        }
        let backups = try FileManager.default.contentsOfDirectory(at: storage.backupsDirectory, includingPropertiesForKeys: nil)
            .filter { $0.pathExtension == "db" }
        XCTAssertLessThanOrEqual(backups.count, 2)

        // Modify live DB, then atomicReplaceDatabase with earlier snapshot restores 2 books cleanly
        try await bookRepo.softDelete(id: b1.id)
        let countBeforeRestore = try await bookRepo.countNonDeleted()
        XCTAssertEqual(countBeforeRestore, 1)

        try await db.atomicReplaceDatabase(with: snapshotURL, backupDirectory: storage.backupsDirectory)
        let countAfterRestore = try await bookRepo.countNonDeleted()
        XCTAssertEqual(countAfterRestore, 2)
    }

    // MARK: - 4. KeychainStore Round-Trip

    func testKeychainStoreRoundTripAndPermissions() throws {
        let secretsFile = tempDir.appendingPathComponent("secrets/.test_secrets.json")
        let store = KeychainStore(
            service: "com.laplacereader.tests.\(UUID().uuidString)",
            fallbackFileURL: secretsFile,
            forceFileFallback: true
        )

        XCTAssertNil(try store.getString(forKey: "api.openai"))

        try store.setString("sk-test-secret-12345", forKey: "api.openai")
        XCTAssertEqual(try store.getString(forKey: "api.openai"), "sk-test-secret-12345")

        // Verify restricted 0600 POSIX permissions on fallback file
        let attrs = try FileManager.default.attributesOfItem(atPath: secretsFile.path)
        let perms = (attrs[.posixPermissions] as? NSNumber)?.intValue
        XCTAssertEqual(perms, 0o600)

        // Update existing key
        try store.setString("sk-updated-67890", forKey: "api.openai")
        XCTAssertEqual(try store.getString(forKey: "api.openai"), "sk-updated-67890")

        // Binary data round-trip
        let rawBytes = Data([0x01, 0x02, 0xFE, 0xFF])
        try store.setData(rawBytes, forKey: "cert.key")
        XCTAssertEqual(try store.getData(forKey: "cert.key"), rawBytes)

        // Delete removes key
        try store.delete(forKey: "api.openai")
        XCTAssertNil(try store.getString(forKey: "api.openai"))
        XCTAssertEqual(store.allFallbackKeys(), ["cert.key"])
    }

    // MARK: - 5. Notes JSON Fingerprint Match & Empty-Library Upload Guard

    func testNotesJSONFingerprintMatchAndEmptyLibraryGuard() throws {
        let targetBook = Book(
            id: 42,
            title: "Designing Data-Intensive Applications",
            author: "Martin Kleppmann",
            filePath: "ddia.epub",
            fileMd5: "d41d8cd98f00b204e9800998ecf8427e",
            fileSize: 12_345
        )

        // 1. Exact MD5 match (case-insensitive, even if title/author differ)
        let exactFP = NotesJSONBookFingerprint(
            fileMd5: "D41D8CD98F00B204E9800998ECF8427E",
            title: "Different Title",
            author: "Different Author"
        )
        XCTAssertEqual(exactFP.match(against: targetBook), .exactMd5)

        // 2. Fuzzy title + author match (case-insensitive, whitespace trimmed, when MD5 missing/different)
        let fuzzyFP = NotesJSONBookFingerprint(
            fileMd5: "00000000000000000000000000000000",
            title: "  designing data-intensive applications  ",
            author: " MARTIN KLEPPMANN "
        )
        XCTAssertEqual(fuzzyFP.match(against: targetBook), .fuzzyTitleAuthor)

        // 3. Reject when neither MD5 nor title+author match
        let mismatchFP = NotesJSONBookFingerprint(
            fileMd5: "11111111111111111111111111111111",
            title: "Designing Data-Intensive Applications",
            author: "Wrong Author"
        )
        XCTAssertEqual(mismatchFP.match(against: targetBook), .none)

        // 4. Payload encode/decode round-trip
        let note = BookNote(
            bookId: targetBook.id,
            content: "Reliability means continuing to work correctly even when things go wrong.",
            location: "ch1:120-200",
            chapter: "Chapter 1",
            type: .highlight,
            colorHex: "FFD54F",
            readerNote: "Key definition"
        )
        let payload = NotesJSONPayload.build(book: targetBook, notes: [note])
        let encoded = try payload.encodePrettyJSON()
        let decoded = try NotesJSONPayload.decode(from: encoded)
        XCTAssertEqual(decoded.version, 1)
        XCTAssertEqual(decoded.book.fileMd5, targetBook.fileMd5)
        XCTAssertEqual(decoded.notes.count, 1)
        XCTAssertEqual(decoded.notes[0].content, note.content)
        XCTAssertEqual(decoded.notes[0].toBookNote(bookId: targetBook.id).readerNote, "Key definition")

        // 5. Empty-library upload guard
        XCTAssertTrue(NotesJSONPayload.shouldRejectEmptyLibraryUpload(nonDeletedBookCount: 0, direction: .upload))
        XCTAssertTrue(NotesJSONPayload.shouldRejectEmptyLibraryUpload(nonDeletedBookCount: 0, direction: .both))
        XCTAssertFalse(NotesJSONPayload.shouldRejectEmptyLibraryUpload(nonDeletedBookCount: 0, direction: .download))
        XCTAssertFalse(NotesJSONPayload.shouldRejectEmptyLibraryUpload(nonDeletedBookCount: 1, direction: .upload))
        XCTAssertFalse(NotesJSONPayload.shouldRejectEmptyLibraryUpload(nonDeletedBookCount: 3, direction: .both))
    }

    // MARK: - 6. Legacy Anx Reader SQLite v7 Migration Importer

    func testLegacyAnxReaderDatabaseMigration() async throws {
        let legacyURL = tempDir.appendingPathComponent("anx_legacy_v7.db")
        try createSyntheticLegacyAnxDatabase(at: legacyURL)

        let importer = AnxReaderMigrationImporter(targetDB: db, storage: storage)
        let report = try await importer.importLegacyDatabase(from: legacyURL)

        XCTAssertEqual(report.groupsImported, 2)
        XCTAssertEqual(report.booksImported, 1)
        XCTAssertEqual(report.notesImported, 1)
        XCTAssertEqual(report.readingRecordsImported, 1)
        XCTAssertEqual(report.tagsImported, 1)
        XCTAssertEqual(report.themesImported, 1)

        // Verify nested group preserved
        let groupRepo = GroupRepository(db: db)
        let groups = try await groupRepo.fetchAll()
        let parentGroup = try XCTUnwrap(groups.first { $0.name == "Legacy Parent" })
        let childGroup = try XCTUnwrap(groups.first { $0.name == "Legacy Child" })
        XCTAssertEqual(childGroup.parentId, parentGroup.id)

        // Verify book & tag relation imported cleanly from polymorphic tb_styles hack
        let bookRepo = BookRepository(db: db)
        let books = try await bookRepo.fetchAll()
        XCTAssertEqual(books.count, 1)
        XCTAssertEqual(books[0].title, "Legacy EPUB")
        XCTAssertEqual(books[0].groupId, childGroup.id)

        let tagRepo = TagRepository(db: db)
        let tagsForBook = try await tagRepo.fetchTags(forBookId: books[0].id)
        XCTAssertEqual(tagsForBook.map(\.name), ["Classic"])

        // Running migration a second time skips duplicate book by MD5
        let report2 = try await importer.importLegacyDatabase(from: legacyURL)
        XCTAssertEqual(report2.booksImported, 0)
        XCTAssertEqual(report2.skippedDuplicateBooks, 1)
    }

    // MARK: - 7. Pure Simplified Chinese Localization Regression Test

    func testSimplifiedChineseOnlyLocalizationAndDefaults() throws {
        // Locate package root from this test file: Tests/LaPlaceTests/DatabaseAndCoreTests.swift -> repo root
        let packageRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()

        let resourcesDir = packageRoot.appendingPathComponent("Resources", isDirectory: true)
        let resourceItems = try FileManager.default.contentsOfDirectory(atPath: resourcesDir.path)
        let lprojDirs = resourceItems.filter { $0.hasSuffix(".lproj") }.sorted()
        XCTAssertEqual(lprojDirs, ["zh-Hans.lproj"], "Only zh-Hans.lproj localization bundle may exist")
        XCTAssertFalse(FileManager.default.fileExists(atPath: resourcesDir.appendingPathComponent("en.lproj").path))
        XCTAssertFalse(FileManager.default.fileExists(atPath: resourcesDir.appendingPathComponent("zh-Hant.lproj").path))

        // L10n.swift must remain permanently deleted
        let l10nPath = packageRoot.appendingPathComponent("Sources/LaPlaceCore/Config/L10n.swift").path
        XCTAssertFalse(FileManager.default.fileExists(atPath: l10nPath), "L10n.swift must not exist")

        // Verify Info.plist pins zh-Hans as the sole localization
        let infoPlistURL = resourcesDir.appendingPathComponent("Info.plist")
        let plistData = try Data(contentsOf: infoPlistURL)
        let plist = try XCTUnwrap(PropertyListSerialization.propertyList(from: plistData, format: nil) as? [String: Any])
        XCTAssertEqual(plist["CFBundleDevelopmentRegion"] as? String, "zh-Hans")
        XCTAssertEqual(plist["CFBundleLocalizations"] as? [String], ["zh-Hans"])
        XCTAssertEqual(plist["CFBundleDisplayName"] as? String, "LaPlace Reader")
        let urlTypes = plist["CFBundleURLTypes"] as? [[String: Any]] ?? []
        let urlSchemes = urlTypes.flatMap { $0["CFBundleURLSchemes"] as? [String] ?? [] }
        XCTAssertTrue(urlSchemes.contains("laplace-reader"), "Info.plist must register laplace-reader URL scheme")

        // Verify core default themes, enums, and translation language names are Simplified Chinese
        func containsChinese(_ text: String) -> Bool {
            text.unicodeScalars.contains { (0x4E00...0x9FFF).contains($0.value) }
        }
        for theme in ReadTheme.defaultThemes {
            XCTAssertTrue(containsChinese(theme.name), "Default theme name must be Simplified Chinese: \(theme.name)")
        }
        for mode in AppThemeMode.allCases {
            XCTAssertTrue(containsChinese(mode.displayName), "AppThemeMode must be Simplified Chinese: \(mode.displayName)")
        }
        for status in ReadingStatusFilter.allCases {
            XCTAssertTrue(containsChinese(status.displayName), "ReadingStatusFilter must be Simplified Chinese: \(status.displayName)")
        }
        for tile in DashboardTileKind.allCases {
            XCTAssertTrue(containsChinese(tile.displayName), "DashboardTileKind must be Simplified Chinese: \(tile.displayName)")
        }
        for promptKind in BuiltInPromptKind.allCases {
            XCTAssertTrue(containsChinese(promptKind.displayName), "BuiltInPromptKind displayName must be Simplified Chinese")
            XCTAssertTrue(containsChinese(promptKind.defaultPrompt), "BuiltInPromptKind defaultPrompt must be Simplified Chinese")
        }
        for lang in TranslationLanguage.allCases {
            XCTAssertTrue(containsChinese(lang.displayName), "TranslationLanguage displayName must be Simplified Chinese: \(lang.displayName)")
        }

        // Verify backwards-safe decoding of legacy PreferencesBackupSnapshot containing removed `appLanguage`
        let suiteName = "com.laplacereader.tests.prefs.\(UUID().uuidString)"
        let defaults = try XCTUnwrap(UserDefaults(suiteName: suiteName))
        defer { defaults.removePersistentDomain(forName: suiteName) }

        let snapshot = PreferencesBackupSnapshot(
            reading: ReadingPreferences(defaults: defaults),
            translation: TranslationPreferences(defaults: defaults),
            dashboard: DashboardPreferences(defaults: defaults),
            ai: AIPreferences(defaults: defaults)
        )
        let encoded = try JSONEncoder().encode(snapshot)
        var jsonObj = try XCTUnwrap(JSONSerialization.jsonObject(with: encoded) as? [String: Any])
        jsonObj["appLanguage"] = "en"
        let legacyData = try JSONSerialization.data(withJSONObject: jsonObj)
        let decoded = try JSONDecoder().decode(PreferencesBackupSnapshot.self, from: legacyData)
        XCTAssertEqual(decoded.dashboardTiles, snapshot.dashboardTiles)
    }

    func testRefinedDefaultReadingThemes() {
        let themes = ReadTheme.defaultThemes
        XCTAssertEqual(themes.count, 5)
        XCTAssertEqual(themes.map(\.name), ["纸白", "暖黄", "护眼绿", "深灰", "纯黑"])

        // Paper light must be warm off-white (never pure #FFFFFF) with LaPlace Ink indigo accent.
        XCTAssertEqual(ReadTheme.paperLight.backgroundColorHex, "F8F5EE")
        XCTAssertEqual(ReadTheme.paperLight.textColorHex, "2B2926")
        XCTAssertEqual(ReadTheme.paperLight.accentColorHex, "5B5BD6")
        XCTAssertFalse(ReadTheme.paperLight.isDark)

        XCTAssertEqual(ReadTheme.sepiaWarm.backgroundColorHex, "F2E8D0")
        XCTAssertEqual(ReadTheme.mintEyeCare.backgroundColorHex, "DFEBDD")

        // Dark themes use layered charcoal / OLED black with soft lavender-indigo accent.
        XCTAssertEqual(ReadTheme.charcoalDark.backgroundColorHex, "1B1C20")
        XCTAssertEqual(ReadTheme.charcoalDark.accentColorHex, "8E8EF5")
        XCTAssertTrue(ReadTheme.charcoalDark.isDark)

        XCTAssertEqual(ReadTheme.oledBlack.backgroundColorHex, "000000")
        XCTAssertEqual(ReadTheme.oledBlack.accentColorHex, "8E8EF5")
        XCTAssertTrue(ReadTheme.oledBlack.isDark)
    }

    private func createSyntheticLegacyAnxDatabase(at url: URL) throws {
        var handle: OpaquePointer?
        XCTAssertEqual(sqlite3_open(url.path, &handle), SQLITE_OK)
        defer { sqlite3_close(handle) }

        let sql = """
        CREATE TABLE tb_groups (id INTEGER PRIMARY KEY, name TEXT, parent_id INTEGER, is_deleted INTEGER, create_time TEXT, update_time TEXT);
        CREATE TABLE tb_books (id INTEGER PRIMARY KEY, title TEXT, author TEXT, description TEXT, file_path TEXT, cover_path TEXT, last_read_position TEXT, reading_percentage REAL, rating REAL, group_id INTEGER, file_md5 TEXT, is_deleted INTEGER, create_time TEXT, update_time TEXT);
        CREATE TABLE tb_notes (id INTEGER PRIMARY KEY, book_id INTEGER, content TEXT, cfi TEXT, chapter TEXT, type TEXT, color TEXT, reader_note TEXT, create_time TEXT, update_time TEXT);
        CREATE TABLE tb_reading_time (id INTEGER PRIMARY KEY, book_id INTEGER, date TEXT, reading_time INTEGER);
        CREATE TABLE tb_themes (id INTEGER PRIMARY KEY, background_color TEXT, text_color TEXT, background_image_path TEXT);
        CREATE TABLE tb_styles (id INTEGER PRIMARY KEY, font_size REAL, font_family TEXT, line_height REAL, letter_spacing REAL);

        INSERT INTO tb_groups VALUES (0, 'Root', NULL, 0, '2025-01-01T00:00:00Z', '2025-01-01T00:00:00Z');
        INSERT INTO tb_groups VALUES (10, 'Legacy Parent', 0, 0, '2025-01-01T00:00:00Z', '2025-01-01T00:00:00Z');
        INSERT INTO tb_groups VALUES (11, 'Legacy Child', 10, 0, '2025-01-01T00:00:00Z', '2025-01-01T00:00:00Z');

        INSERT INTO tb_books VALUES (100, 'Legacy EPUB', 'Old Author', 'Desc', 'file/legacy.epub', '', 'epubcfi(/6/2)', 0.5, 4.0, 11, 'aaaabbbbccccdddd1111222233334444', 0, '2025-01-01T00:00:00Z', '2025-01-02T00:00:00Z');
        INSERT INTO tb_notes VALUES (200, 100, 'Legacy quote', 'epubcfi(/6/2!/4/2)', 'Ch 1', 'highlight', 'FFD54F', 'Note', '2025-01-02T00:00:00Z', '2025-01-02T00:00:00Z');
        INSERT INTO tb_reading_time VALUES (300, 100, '2025-01-02', 900);
        INSERT INTO tb_themes VALUES (400, 'FFF8E7', '222222', '');
        INSERT INTO tb_styles VALUES (500, 1.0, 'Classic', 16733525.0, 0.0);
        INSERT INTO tb_styles VALUES (501, 2.0, NULL, 100.0, 500.0);
        """
        var errMsg: UnsafeMutablePointer<CChar>?
        let rc = sqlite3_exec(handle, sql, nil, nil, &errMsg)
        if rc != SQLITE_OK {
            let msg = errMsg.map { String(cString: $0) } ?? "SQLite error"
            sqlite3_free(errMsg)
            XCTFail("Failed creating legacy DB: \(msg)")
        }
    }
}
