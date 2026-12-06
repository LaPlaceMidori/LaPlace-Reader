package com.laplacereader.core.database

import android.database.sqlite.SQLiteDatabase
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.ReadingTimeRecord
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File

@Serializable
data class AnxMigrationReport(
    val booksImported: Int = 0,
    val skippedDuplicateBooks: Int = 0,
    val notesImported: Int = 0,
    val readingRecordsImported: Int = 0,
    val groupsImported: Int = 0,
    val tagsImported: Int = 0,
    val themesImported: Int = 0
)

/**
 * Natively migrates existing Anx Reader SQLite (`app_database.db`) databases into LaPlace Reader's
 * normalized SQLite schema, including books, nested groups, notes/bookmarks, reading time,
 * polymorphic `tb_styles` tags, custom themes, and optional book/cover files.
 */
class AnxReaderMigrationImporter(
    private val dbHelper: LaPlaceDatabaseHelper,
    private val storage: AppStoragePaths
) {
    suspend fun importLegacyDatabase(
        legacyDbFile: File,
        sourceDataDirectory: File? = null
    ): AnxMigrationReport = withContext(Dispatchers.IO) {
        if (!legacyDbFile.exists()) {
            throw DatabaseException.InvalidDatabaseFile("未找到旧版 Anx Reader 数据库：${legacyDbFile.absolutePath}")
        }

        val legacyDb = runCatching {
            SQLiteDatabase.openDatabase(legacyDbFile.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
        }.getOrElse { e ->
            throw DatabaseException.InvalidDatabaseFile("无法打开旧版 Anx 数据库：${e.message}")
        }

        val tables: Set<String>
        val legacyGroups: List<LegacyGroupRow>
        val legacyBooks: List<LegacyBookRow>
        val legacyNotes: List<LegacyNoteRow>
        val legacyReadingTimes: List<LegacyReadingTimeRow>
        val legacyThemes: List<LegacyThemeRow>
        val legacyTags: List<LegacyTagRow>
        val legacyTagRels: List<Pair<Long, Long>>

        legacyDb.use { db ->
            tables = db.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table';", null).use { c ->
                buildSet {
                    while (c.moveToNext()) c.getString(0)?.let { add(it) }
                }
            }
            if (!tables.contains("tb_books")) {
                throw DatabaseException.InvalidDatabaseFile("旧版 Anx 数据库中缺少 tb_books 表")
            }

            legacyGroups = if (tables.contains("tb_groups")) {
                db.rawQuery(
                    "SELECT * FROM tb_groups WHERE id != 0 AND COALESCE(is_deleted, 0) = 0 ORDER BY id ASC;",
                    null
                ).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val id = c.longOrNull("id") ?: continue
                            add(
                                LegacyGroupRow(
                                    id = id,
                                    name = c.stringOrNull("name") ?: "导入的分组",
                                    parentId = c.longOrNull("parent_id")
                                )
                            )
                        }
                    }
                }
            } else emptyList()

            legacyBooks = db.rawQuery(
                "SELECT * FROM tb_books WHERE COALESCE(is_deleted, 0) = 0 ORDER BY id ASC;",
                null
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val id = c.longOrNull("id") ?: continue
                        val now = System.currentTimeMillis()
                        add(
                            LegacyBookRow(
                                id = id,
                                title = c.stringOrNull("title") ?: "未命名书籍",
                                author = c.stringOrEmpty("author"),
                                description = c.stringOrEmpty("description"),
                                rawFilePath = c.stringOrEmpty("file_path"),
                                rawCoverPath = c.stringOrEmpty("cover_path"),
                                lastReadPosition = c.stringOrEmpty("last_read_position"),
                                readingPercentage = c.doubleOrZero("reading_percentage"),
                                rating = c.doubleOrZero("rating"),
                                groupId = c.longOrZero("group_id"),
                                fileMd5 = c.stringOrNull("file_md5"),
                                createTime = c.epochMillisOrNull("create_time") ?: now,
                                updateTime = c.epochMillisOrNull("update_time") ?: now
                            )
                        )
                    }
                }
            }

            legacyNotes = if (tables.contains("tb_notes")) {
                db.rawQuery("SELECT * FROM tb_notes ORDER BY id ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val oldBookId = c.longOrNull("book_id") ?: continue
                            val now = System.currentTimeMillis()
                            add(
                                LegacyNoteRow(
                                    oldBookId = oldBookId,
                                    content = c.stringOrEmpty("content"),
                                    location = c.stringOrNull("cfi") ?: c.stringOrEmpty("location"),
                                    chapter = c.stringOrEmpty("chapter"),
                                    type = c.stringOrNull("type") ?: "highlight",
                                    color = c.stringOrNull("color") ?: c.stringOrNull("color_hex") ?: "FFD54F",
                                    readerNote = c.stringOrNull("reader_note"),
                                    createTime = c.epochMillisOrNull("create_time") ?: now,
                                    updateTime = c.epochMillisOrNull("update_time") ?: now
                                )
                            )
                        }
                    }
                }
            } else emptyList()

            legacyReadingTimes = if (tables.contains("tb_reading_time")) {
                db.rawQuery("SELECT * FROM tb_reading_time ORDER BY id ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val oldBookId = c.longOrNull("book_id") ?: continue
                            val dateStr = c.stringOrNull("date") ?: c.stringOrNull("date_string") ?: continue
                            val sec = c.intOrZero("reading_time").let { if (it > 0) it else c.intOrZero("seconds") }
                            if (sec > 0) {
                                add(LegacyReadingTimeRow(oldBookId, dateStr, sec))
                            }
                        }
                    }
                }
            } else emptyList()

            legacyThemes = if (tables.contains("tb_themes")) {
                db.rawQuery("SELECT * FROM tb_themes ORDER BY id ASC;", null).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            add(
                                LegacyThemeRow(
                                    bg = c.stringOrNull("background_color") ?: c.stringOrEmpty("background_color_hex"),
                                    fg = c.stringOrNull("text_color") ?: c.stringOrEmpty("text_color_hex"),
                                    bgImage = c.stringOrEmpty("background_image_path")
                                )
                            )
                        }
                    }
                }
            } else emptyList()

            legacyTags = if (tables.contains("tb_styles")) {
                db.rawQuery(
                    "SELECT * FROM tb_styles WHERE ABS(font_size - 1.0) < 0.0001 AND font_family IS NOT NULL;",
                    null
                ).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val oldTagId = c.longOrNull("id") ?: continue
                            val name = c.stringOrNull("font_family")?.trim().orEmpty()
                            if (name.isEmpty()) continue
                            val color = c.doubleOrZero("line_height").let {
                                if (it == 0.0) 0x4A90E2 else it.toInt() and 0x00FFFFFF
                            }
                            add(LegacyTagRow(oldTagId, name, color))
                        }
                    }
                }
            } else emptyList()

            legacyTagRels = if (tables.contains("tb_styles")) {
                db.rawQuery(
                    "SELECT * FROM tb_styles WHERE ABS(font_size - 2.0) < 0.0001;",
                    null
                ).use { c ->
                    buildList {
                        while (c.moveToNext()) {
                            val oldBookId = c.doubleOrZero("line_height").toLong()
                            val oldTagId = c.doubleOrZero("letter_spacing").toLong()
                            if (oldBookId > 0 && oldTagId > 0) {
                                add(oldBookId to oldTagId)
                            }
                        }
                    }
                }
            } else emptyList()
        }

        val groupRepo = BookGroupRepository(dbHelper)
        val bookRepo = BookRepository(dbHelper)
        val noteRepo = BookNoteRepository(dbHelper)
        val timeRepo = ReadingTimeRepository(dbHelper)
        val tagRepo = BookTagRepository(dbHelper)
        val themeRepo = ReadThemeRepository(dbHelper)

        var groupsImported = 0
        var booksImported = 0
        var skippedDuplicateBooks = 0
        var notesImported = 0
        var readingRecordsImported = 0
        var tagsImported = 0
        var themesImported = 0

        val groupIdMap = mutableMapOf<Long, Long>(0L to 0L)
        val bookIdMap = mutableMapOf<Long, Long>()
        val tagIdMap = mutableMapOf<Long, Long>()

        // 1. Groups (two passes to preserve nested hierarchy)
        for (row in legacyGroups) {
            val created = groupRepo.insert(name = row.name, parentId = 0L)
            groupIdMap[row.id] = created.id
            groupsImported++
        }
        for (row in legacyGroups) {
            val newId = groupIdMap[row.id] ?: continue
            val newParent = row.parentId?.let { groupIdMap[it] } ?: continue
            if (newParent != newId) {
                groupRepo.move(newId, newParent)
            }
        }

        // 2. Books
        storage.ensureDirectoriesExist()
        for (row in legacyBooks) {
            val md5 = row.fileMd5
            if (!md5.isNullOrBlank()) {
                val existing = bookRepo.fetchByMd5(md5)
                if (existing != null) {
                    bookIdMap[row.id] = existing.id
                    skippedDuplicateBooks++
                    continue
                }
            }

            val fileName = File(row.rawFilePath).name
            val coverName = if (row.rawCoverPath.isBlank()) "" else File(row.rawCoverPath).name
            var fileSize = 0L

            if (sourceDataDirectory != null) {
                if (fileName.isNotEmpty()) {
                    val srcFile = File(File(sourceDataDirectory, "file"), fileName)
                    val dstFile = File(storage.filesDirectory, fileName)
                    if (srcFile.exists() && !dstFile.exists()) {
                        runCatching { srcFile.copyTo(dstFile) }
                    }
                    if (dstFile.exists()) {
                        fileSize = dstFile.length()
                    }
                }
                if (coverName.isNotEmpty()) {
                    val srcCover = File(File(sourceDataDirectory, "cover"), coverName)
                    val dstCover = File(storage.coversDirectory, coverName)
                    if (srcCover.exists() && !dstCover.exists()) {
                        runCatching { srcCover.copyTo(dstCover) }
                    }
                }
            }

            val format = BookFormat.fromFileName(fileName) ?: BookFormat.EPUB
            val mappedGroupId = groupIdMap[row.groupId] ?: 0L
            val inserted = bookRepo.insert(
                Book(
                    title = row.title,
                    author = row.author,
                    description = row.description,
                    filePath = fileName.ifEmpty { row.rawFilePath },
                    coverPath = coverName,
                    format = format,
                    lastReadPosition = row.lastReadPosition,
                    readingPercentage = row.readingPercentage,
                    rating = row.rating,
                    groupId = mappedGroupId,
                    fileMd5 = md5,
                    fileSize = fileSize,
                    isDeleted = false,
                    createTime = row.createTime,
                    updateTime = row.updateTime,
                    lastReadTime = row.updateTime
                )
            )
            bookIdMap[row.id] = inserted.id
            booksImported++
        }

        // 3. Notes & Bookmarks
        for (row in legacyNotes) {
            val newBookId = bookIdMap[row.oldBookId] ?: continue
            val note = BookNote(
                bookId = newBookId,
                content = row.content,
                location = row.location,
                chapter = row.chapter,
                type = NoteType.from(row.type),
                colorHex = row.color,
                readerNote = row.readerNote,
                createTime = row.createTime,
                updateTime = row.updateTime
            )
            noteRepo.upsertByLocation(note)
            notesImported++
        }

        // 4. Reading Time
        for (row in legacyReadingTimes) {
            val newBookId = bookIdMap[row.oldBookId] ?: continue
            val parsedDate = ReadingTimeRecord.parseLocalDate(row.dateString)?.toString()
                ?: ReadingTimeRecord.dateStringFor()
            timeRepo.recordForDateString(newBookId, parsedDate, row.seconds)
            readingRecordsImported++
        }

        // 5. Tags & Book-Tag relations
        for (row in legacyTags) {
            val tag = tagRepo.upsertTag(name = row.name, colorRGB = row.colorRGB)
            tagIdMap[row.oldTagId] = tag.id
            tagsImported++
        }
        for ((oldBookId, oldTagId) in legacyTagRels) {
            val newBookId = bookIdMap[oldBookId] ?: continue
            val newTagId = tagIdMap[oldTagId] ?: continue
            tagRepo.addTagToBook(newTagId, newBookId)
        }

        // 6. Custom Themes
        val existingThemes = themeRepo.fetchAll()
        val existingPairs = existingThemes.map { "${it.cleanBackgroundColorHex}-${it.cleanTextColorHex}" }.toMutableSet()
        legacyThemes.forEachIndexed { idx, row ->
            val theme = ReadTheme(
                name = "导入的主题 ${idx + 1}",
                backgroundColorHex = row.bg,
                textColorHex = row.fg,
                backgroundImagePath = row.bgImage,
                isDark = false
            )
            val pairKey = "${theme.cleanBackgroundColorHex}-${theme.cleanTextColorHex}"
            if (theme.cleanBackgroundColorHex.isNotEmpty() && existingPairs.add(pairKey)) {
                themeRepo.insert(theme)
                themesImported++
            }
        }

        AnxMigrationReport(
            booksImported = booksImported,
            skippedDuplicateBooks = skippedDuplicateBooks,
            notesImported = notesImported,
            readingRecordsImported = readingRecordsImported,
            groupsImported = groupsImported,
            tagsImported = tagsImported,
            themesImported = themesImported
        )
    }

    private data class LegacyGroupRow(val id: Long, val name: String, val parentId: Long?)
    private data class LegacyBookRow(
        val id: Long,
        val title: String,
        val author: String,
        val description: String,
        val rawFilePath: String,
        val rawCoverPath: String,
        val lastReadPosition: String,
        val readingPercentage: Double,
        val rating: Double,
        val groupId: Long,
        val fileMd5: String?,
        val createTime: Long,
        val updateTime: Long
    )
    private data class LegacyNoteRow(
        val oldBookId: Long,
        val content: String,
        val location: String,
        val chapter: String,
        val type: String,
        val color: String,
        val readerNote: String?,
        val createTime: Long,
        val updateTime: Long
    )
    private data class LegacyReadingTimeRow(val oldBookId: Long, val dateString: String, val seconds: Int)
    private data class LegacyThemeRow(val bg: String, val fg: String, val bgImage: String)
    private data class LegacyTagRow(val oldTagId: Long, val name: String, val colorRGB: Int)
}
