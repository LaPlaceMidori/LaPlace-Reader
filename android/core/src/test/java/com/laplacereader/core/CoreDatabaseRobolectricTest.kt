package com.laplacereader.core

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import com.laplacereader.core.config.AppPreferences
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.AIConversationRepository
import com.laplacereader.core.database.AnxReaderMigrationImporter
import com.laplacereader.core.database.BookGroupRepository
import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.database.BookRepository
import com.laplacereader.core.database.BookTagRepository
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.database.ReadThemeRepository
import com.laplacereader.core.database.ReadingTimeRepository
import com.laplacereader.core.database.SyncStateRepository
import com.laplacereader.core.model.AIChatConversation
import com.laplacereader.core.model.AIChatMessage
import com.laplacereader.core.model.AIMessageRole
import com.laplacereader.core.model.AIToolCall
import com.laplacereader.core.model.AIToolCallStatus
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.security.KeystoreSecretStore
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class CoreDatabaseRobolectricTest {

    private lateinit var context: Context
    private lateinit var tempRoot: File
    private lateinit var storage: AppStoragePaths
    private lateinit var dbHelper: LaPlaceDatabaseHelper

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        tempRoot = Files.createTempDirectory("laplace_core_db_test").toFile()
        storage = AppStoragePaths(baseDirectory = tempRoot)
        storage.ensureDirectoriesExist()
        dbHelper = LaPlaceDatabaseHelper(context, storage.databaseFile.absolutePath)
    }

    @After
    fun tearDown() {
        dbHelper.close()
        tempRoot.deleteRecursively()
    }

    @Test
    fun schemaCreatesAllTablesTwelveIndexesAndSeedData() = runTest {
        val tablesAndIndexes = dbHelper.withRead { db ->
            val tables = mutableSetOf<String>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table';", null).use { c ->
                while (c.moveToNext()) c.getString(0)?.let { tables.add(it) }
            }
            val indexes = mutableSetOf<String>()
            db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE 'idx_%';", null).use { c ->
                while (c.moveToNext()) c.getString(0)?.let { indexes.add(it) }
            }
            tables to indexes
        }

        val requiredTables = setOf(
            "tb_groups", "tb_books", "tb_notes", "tb_reading_time",
            "tb_tags", "tb_book_tags", "tb_themes",
            "tb_ai_conversations", "tb_ai_messages", "tb_sync_state"
        )
        assertTrue(tablesAndIndexes.first.containsAll(requiredTables))

        val expectedIndexes = setOf(
            "idx_books_group_id", "idx_books_is_deleted", "idx_books_file_md5", "idx_books_last_read",
            "idx_notes_book_id", "idx_notes_type", "idx_notes_book_location",
            "idx_reading_time_book_id", "idx_reading_time_date",
            "idx_book_tags_tag_id", "idx_groups_parent_id", "idx_ai_messages_conv_order"
        )
        assertEquals(expectedIndexes, tablesAndIndexes.second)

        val rootGroup = BookGroupRepository(dbHelper).fetch(0L)
        assertNotNull(rootGroup)
        assertEquals("Root", rootGroup?.name)

        val themes = ReadThemeRepository(dbHelper).fetchAll()
        assertEquals(5, themes.size)
        assertEquals("纸白", themes.first().name)
    }

    @Test
    fun repositoriesFullCrudSearchAndDashboardAggregation() = runTest {
        val groupRepo = BookGroupRepository(dbHelper)
        val bookRepo = BookRepository(dbHelper)
        val noteRepo = BookNoteRepository(dbHelper)
        val timeRepo = ReadingTimeRepository(dbHelper)
        val tagRepo = BookTagRepository(dbHelper)
        val themeRepo = ReadThemeRepository(dbHelper)
        val aiRepo = AIConversationRepository(dbHelper)
        val syncRepo = SyncStateRepository(dbHelper)

        // Groups & nested dissolve
        val sciFi = groupRepo.insert("科幻小说", parentId = 0L)
        val classicSciFi = groupRepo.insert("硬科幻", parentId = sciFi.id)
        assertEquals(1, groupRepo.fetchChildren(sciFi.id).size)

        // Books + MD5 dedup + progress
        val insertedBook = bookRepo.insert(
            Book(
                title = "三体",
                author = "刘慈欣",
                description = "地球往事三部曲",
                filePath = "santi.epub",
                format = BookFormat.EPUB,
                groupId = classicSciFi.id,
                fileMd5 = "DEADBEEF01",
                fileSize = 204800
            )
        )
        assertTrue(insertedBook.id > 0)
        assertEquals(insertedBook.id, bookRepo.fetchByMd5("deadbeef01")?.id)
        assertEquals(1, bookRepo.search("三体").size)

        val progressLoc = BookLocation(chapterIndex = 4, characterOffset = 512).encodedString()
        bookRepo.updateReadingProgress(insertedBook.id, progressLoc, 0.42)
        val updatedBook = bookRepo.fetch(insertedBook.id)!!
        assertEquals(0.42, updatedBook.readingPercentage, 0.001)
        assertEquals(4, updatedBook.decodedLocation?.chapterIndex)

        // Dissolve subgroup moves book to parent group (sciFi)
        groupRepo.dissolve(classicSciFi.id)
        assertEquals(sciFi.id, bookRepo.fetch(insertedBook.id)?.groupId)

        // Notes & timestamp-aware upsert
        val note1 = noteRepo.insert(
            BookNote(
                bookId = insertedBook.id,
                content = "给岁月以文明，而不是给文明以岁月。",
                location = "4:512-530",
                chapter = "第四章",
                type = NoteType.HIGHLIGHT,
                colorHex = "#FFD54F",
                readerNote = "经典金句",
                updateTime = 1_000_000L
            )
        )
        assertEquals("FFD54F", note1.colorHex)
        assertEquals(1, noteRepo.search("岁月").size)

        // Older upsert should NOT overwrite newer note
        val ignored = noteRepo.upsertByLocation(note1.copy(content = "旧版本", updateTime = 500_000L))
        assertEquals("给岁月以文明，而不是给文明以岁月。", ignored.content)

        // Newer upsert SHOULD overwrite
        val overwritten = noteRepo.upsertByLocation(note1.copy(content = "更新后的摘录", updateTime = 2_000_000L))
        assertEquals("更新后的摘录", overwritten.content)
        assertEquals(1, noteRepo.totalCount())

        // Tags
        val tagA = tagRepo.upsertTag("雨果奖", 0xFF9800)
        val tagB = tagRepo.upsertTag("太空歌剧", 0x2196F3)
        tagRepo.setTagsForBook(listOf(tagA.id, tagB.id), insertedBook.id)
        assertEquals(2, tagRepo.fetchTagsForBook(insertedBook.id).size)
        assertEquals(2, tagRepo.fetchBookIdToTagsMap()[insertedBook.id]?.size)

        // Reading time additive accumulation & streak
        val zone = ZoneId.systemDefault()
        val today = LocalDate.now(zone)
        val yesterday = today.minusDays(1)
        timeRepo.recordForDateString(insertedBook.id, yesterday.toString(), 600)
        timeRepo.recordForDateString(insertedBook.id, today.toString(), 300)
        timeRepo.recordForDateString(insertedBook.id, today.toString(), 450)
        assertEquals(1350, timeRepo.totalSeconds(insertedBook.id))

        val streak = timeRepo.streakInfo()
        assertEquals(2, streak.currentStreakDays)
        assertEquals(2, streak.longestStreakDays)
        assertEquals(2, streak.totalReadingDays)

        val stats = timeRepo.buildDashboardStats()
        assertEquals(1350, stats.totalSeconds)
        assertEquals(750, stats.todaySeconds)
        assertEquals(1, stats.totalBooks)
        assertEquals(1, stats.readingBooks)
        assertEquals(1, stats.totalNotes)
        assertNotNull(stats.randomHighlightNote)

        // Custom Theme
        val customTheme = themeRepo.insert(
            ReadTheme(name = "自定义羊皮纸", backgroundColorHex = "#EFE4CE", textColorHex = "#332211")
        )
        assertTrue(customTheme.id > 5L)

        // AI Conversation with tool calls
        val conv = AIChatConversation(
            title = "三体人物关系讨论",
            bookId = insertedBook.id,
            providerId = "openai",
            model = "gpt-4o-mini",
            messages = listOf(
                AIChatMessage(role = AIMessageRole.USER, content = "总结叶文洁的动机"),
                AIChatMessage(
                    role = AIMessageRole.ASSISTANT,
                    content = "叶文洁经历了……",
                    toolCalls = listOf(
                        AIToolCall(toolName = "current_book_toc", status = AIToolCallStatus.SUCCESS, outputJson = "[]")
                    )
                )
            )
        )
        aiRepo.saveConversation(conv)
        val loadedConv = aiRepo.fetch(conv.id)
        assertNotNull(loadedConv)
        assertEquals(2, loadedConv!!.messages.size)
        assertEquals("current_book_toc", loadedConv.messages[1].toolCalls.first().toolName)

        // Sync state
        syncRepo.setValue("last_etag", "etag-v1")
        assertEquals("etag-v1", syncRepo.getValue("last_etag"))

        // Soft delete & restore
        bookRepo.softDelete(insertedBook.id)
        assertEquals(0, bookRepo.countNonDeleted())
        bookRepo.restore(insertedBook.id)
        assertEquals(1, bookRepo.countNonDeleted())
    }

    @Test
    fun snapshotIntegrityCheckAndAnxMigrationImporter() = runTest {
        val bookRepo = BookRepository(dbHelper)
        bookRepo.insert(Book(title = "测试书", filePath = "test.txt", format = BookFormat.TXT))

        val snapshotFile = File(tempRoot, "snapshot.db")
        dbHelper.prepareConsistentSnapshot(snapshotFile)
        assertTrue(LaPlaceDatabaseHelper.integrityCheck(snapshotFile))
        assertEquals(1, LaPlaceDatabaseHelper.inspectNonDeletedBookCount(snapshotFile))

        // Verify header bytes 18 and 19 were patched to legacy mode (1)
        val header = snapshotFile.inputStream().use { it.readNBytes(20) }
        assertEquals(1, header[18].toInt())
        assertEquals(1, header[19].toInt())

        // Create a real legacy Anx Reader v7 database and migrate it
        val legacyDbFile = File(tempRoot, "anx_app_database.db")
        SQLiteDatabase.openOrCreateDatabase(legacyDbFile, null).use { ldb ->
            ldb.execSQL("CREATE TABLE tb_groups (id INTEGER PRIMARY KEY, name TEXT, parent_id INTEGER, is_deleted INTEGER DEFAULT 0);")
            ldb.execSQL("CREATE TABLE tb_books (id INTEGER PRIMARY KEY, title TEXT, author TEXT, description TEXT, file_path TEXT, cover_path TEXT, last_read_position TEXT, reading_percentage REAL, rating REAL, group_id INTEGER, file_md5 TEXT, is_deleted INTEGER DEFAULT 0, create_time TEXT, update_time TEXT);")
            ldb.execSQL("CREATE TABLE tb_notes (id INTEGER PRIMARY KEY, book_id INTEGER, content TEXT, cfi TEXT, chapter TEXT, type TEXT, color TEXT, reader_note TEXT, create_time TEXT, update_time TEXT);")
            ldb.execSQL("CREATE TABLE tb_reading_time (id INTEGER PRIMARY KEY, book_id INTEGER, date TEXT, reading_time INTEGER);")
            ldb.execSQL("CREATE TABLE tb_themes (id INTEGER PRIMARY KEY, background_color TEXT, text_color TEXT, background_image_path TEXT);")
            ldb.execSQL("CREATE TABLE tb_styles (id INTEGER PRIMARY KEY, font_size REAL, font_family TEXT, line_height REAL, letter_spacing REAL);")

            ldb.execSQL("INSERT INTO tb_groups (id, name, parent_id, is_deleted) VALUES (0, 'Root', NULL, 0);")
            ldb.execSQL("INSERT INTO tb_groups (id, name, parent_id, is_deleted) VALUES (10, '历史', 0, 0);")
            ldb.execSQL("INSERT INTO tb_books (id, title, author, description, file_path, cover_path, last_read_position, reading_percentage, rating, group_id, file_md5, is_deleted, create_time, update_time) VALUES (100, '万历十五年', '黄仁宇', '', 'file/wanli.epub', 'cover/wanli.jpg', '0:12', 0.35, 4.5, 10, 'ANXMD5001', 0, '2025-05-01 10:00:00', '2025-05-02 10:00:00');")
            ldb.execSQL("INSERT INTO tb_notes (id, book_id, content, cfi, chapter, type, color, reader_note, create_time, update_time) VALUES (1, 100, '公元1587年', 'epubcfi(/6/2)', '第一章', 'highlight', '81C784', '注记', '2025-05-02 11:00:00', '2025-05-02 11:00:00');")
            ldb.execSQL("INSERT INTO tb_reading_time (id, book_id, date, reading_time) VALUES (1, 100, '2025-05-02', 900);")
            ldb.execSQL("INSERT INTO tb_themes (id, background_color, text_color, background_image_path) VALUES (1, 'F5EFE0', '2E2A24', '');")
            ldb.execSQL("INSERT INTO tb_styles (id, font_size, font_family, line_height, letter_spacing) VALUES (50, 1.0, '明史', 123456.0, 0.0);")
            ldb.execSQL("INSERT INTO tb_styles (id, font_size, font_family, line_height, letter_spacing) VALUES (51, 2.0, NULL, 100.0, 50.0);")
        }

        val importer = AnxReaderMigrationImporter(dbHelper, storage)
        val report = importer.importLegacyDatabase(legacyDbFile)
        assertEquals(1, report.groupsImported)
        assertEquals(1, report.booksImported)
        assertEquals(0, report.skippedDuplicateBooks)
        assertEquals(1, report.notesImported)
        assertEquals(1, report.readingRecordsImported)
        assertEquals(1, report.tagsImported)
        assertEquals(1, report.themesImported)

        // Re-importing same DB should deduplicate by MD5
        val report2 = importer.importLegacyDatabase(legacyDbFile)
        assertEquals(0, report2.booksImported)
        assertEquals(1, report2.skippedDuplicateBooks)

        // Verify Android context-backed KeystoreSecretStore & AppPreferences
        val ctxStore = KeystoreSecretStore(context, prefsName = "test_secrets_robo")
        ctxStore.setString("k_test", "机密值")
        assertEquals("机密值", ctxStore.getString("k_test"))
        assertEquals(setOf("k_test"), ctxStore.allKeys())

        val ctxPrefs = AppPreferences(context, name = "test_prefs_robo")
        ctxPrefs.updateBookStyle { it.copy(fontSize = 20.0) }
        assertEquals(20.0, AppPreferences(context, name = "test_prefs_robo").reading.value.bookStyle.fontSize, 0.001)
    }
}
