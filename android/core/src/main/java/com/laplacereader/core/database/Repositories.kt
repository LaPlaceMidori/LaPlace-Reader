package com.laplacereader.core.database

import android.content.ContentValues
import android.database.Cursor
import com.laplacereader.core.model.AIChatConversation
import com.laplacereader.core.model.AIChatMessage
import com.laplacereader.core.model.AIMessageRole
import com.laplacereader.core.model.AIToolCall
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookGroup
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookReadingRankItem
import com.laplacereader.core.model.BookTag
import com.laplacereader.core.model.CoreJson
import com.laplacereader.core.model.DailyReadingPoint
import com.laplacereader.core.model.HeatmapDayCell
import com.laplacereader.core.model.Iso8601DateHelper
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.NotesSortField
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.ReadingDashboardStats
import com.laplacereader.core.model.ReadingStreakInfo
import com.laplacereader.core.model.ReadingTimeRecord
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.encodeToString
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters
import java.util.UUID

// MARK: - Cursor Helpers

internal fun Cursor.stringOrNull(column: String): String? {
    val idx = getColumnIndex(column)
    return if (idx < 0 || isNull(idx)) null else getString(idx)
}

internal fun Cursor.stringOrEmpty(column: String): String = stringOrNull(column).orEmpty()

internal fun Cursor.longOrNull(column: String): Long? {
    val idx = getColumnIndex(column)
    return if (idx < 0 || isNull(idx)) null else getLong(idx)
}

internal fun Cursor.longOrZero(column: String): Long = longOrNull(column) ?: 0L

internal fun Cursor.intOrZero(column: String): Int {
    val idx = getColumnIndex(column)
    return if (idx < 0 || isNull(idx)) 0 else getInt(idx)
}

internal fun Cursor.doubleOrZero(column: String): Double {
    val idx = getColumnIndex(column)
    return if (idx < 0 || isNull(idx)) 0.0 else getDouble(idx)
}

internal fun Cursor.bool(column: String): Boolean = longOrZero(column) != 0L

internal fun Cursor.epochMillisOrNull(column: String): Long? =
    Iso8601DateHelper.parseEpochMillis(stringOrNull(column))

internal fun escapeSqlLike(input: String): String =
    input.replace("\\", "\\\\")
        .replace("%", "\\%")
        .replace("_", "\\_")

// MARK: - BookRepository

class BookRepository(val dbHelper: LaPlaceDatabaseHelper) {

    fun observeAll(includeDeleted: Boolean = false): Flow<List<Book>> =
        dbHelper.changeVersion.map { fetchAll(includeDeleted) }

    fun observeByGroup(groupId: Long): Flow<List<Book>> =
        dbHelper.changeVersion.map { fetchByGroup(groupId) }

    suspend fun fetchAll(includeDeleted: Boolean = false): List<Book> = dbHelper.withRead { db ->
        val sql = if (includeDeleted) {
            "SELECT * FROM tb_books ORDER BY COALESCE(last_read_time, update_time) DESC;"
        } else {
            "SELECT * FROM tb_books WHERE is_deleted = 0 ORDER BY COALESCE(last_read_time, update_time) DESC;"
        }
        db.rawQuery(sql, null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(mapBookRow(cursor))
            }
        }
    }

    suspend fun fetch(id: Long): Book? = dbHelper.withRead { db ->
        db.rawQuery("SELECT * FROM tb_books WHERE id = ? LIMIT 1;", arrayOf(id.toString())).use { cursor ->
            if (cursor.moveToFirst()) mapBookRow(cursor) else null
        }
    }

    suspend fun fetchByMd5(md5: String, includeDeleted: Boolean = false): Book? = dbHelper.withRead { db ->
        val sql = if (includeDeleted) {
            "SELECT * FROM tb_books WHERE LOWER(file_md5) = LOWER(?) LIMIT 1;"
        } else {
            "SELECT * FROM tb_books WHERE LOWER(file_md5) = LOWER(?) AND is_deleted = 0 LIMIT 1;"
        }
        db.rawQuery(sql, arrayOf(md5)).use { cursor ->
            if (cursor.moveToFirst()) mapBookRow(cursor) else null
        }
    }

    suspend fun fetchByGroup(groupId: Long): List<Book> = dbHelper.withRead { db ->
        db.rawQuery(
            "SELECT * FROM tb_books WHERE is_deleted = 0 AND group_id = ? ORDER BY COALESCE(last_read_time, update_time) DESC;",
            arrayOf(groupId.toString())
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(mapBookRow(cursor))
            }
        }
    }

    suspend fun search(
        query: String,
        groupId: Long? = null,
        includeDeleted: Boolean = false
    ): List<Book> = dbHelper.withRead { db ->
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (!includeDeleted) clauses.add("is_deleted = 0")
        if (groupId != null) {
            clauses.add("group_id = ?")
            args.add(groupId.toString())
        }
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            clauses.add("(title LIKE ? ESCAPE '\\' OR author LIKE ? ESCAPE '\\' OR description LIKE ? ESCAPE '\\')")
            val pattern = "%${escapeSqlLike(trimmed)}%"
            args.add(pattern)
            args.add(pattern)
            args.add(pattern)
        }
        val whereSql = if (clauses.isEmpty()) "" else "WHERE ${clauses.joinToString(" AND ")}"
        db.rawQuery(
            "SELECT * FROM tb_books $whereSql ORDER BY COALESCE(last_read_time, update_time) DESC;",
            args.toTypedArray()
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(mapBookRow(cursor))
            }
        }
    }

    suspend fun countNonDeleted(): Int = dbHelper.withRead { db ->
        db.rawQuery("SELECT COUNT(*) FROM tb_books WHERE is_deleted = 0;", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    suspend fun insert(book: Book): Book = dbHelper.withWrite { db ->
        val now = System.currentTimeMillis()
        val copy = book.copy(
            readingPercentage = book.clampedReadingPercentage,
            rating = book.clampedRating,
            updateTime = now
        )
        val values = ContentValues().apply {
            put("title", copy.title)
            put("author", copy.author)
            put("description", copy.description)
            put("file_path", copy.filePath)
            put("cover_path", copy.coverPath)
            put("format", copy.format.rawValue)
            put("last_read_position", copy.lastReadPosition)
            put("reading_percentage", copy.readingPercentage)
            put("rating", copy.rating)
            put("group_id", copy.groupId)
            if (copy.fileMd5 != null) put("file_md5", copy.fileMd5) else putNull("file_md5")
            put("file_size", copy.fileSize)
            put("is_deleted", if (copy.isDeleted) 1 else 0)
            put("create_time", Iso8601DateHelper.format(copy.createTime))
            put("update_time", Iso8601DateHelper.format(copy.updateTime))
            if (copy.lastReadTime != null) {
                put("last_read_time", Iso8601DateHelper.format(copy.lastReadTime))
            } else {
                putNull("last_read_time")
            }
        }
        val id = db.insertOrThrow("tb_books", null, values)
        copy.copy(id = id)
    }

    suspend fun update(book: Book) = dbHelper.withWrite { db ->
        val now = System.currentTimeMillis()
        val values = ContentValues().apply {
            put("title", book.title)
            put("author", book.author)
            put("description", book.description)
            put("file_path", book.filePath)
            put("cover_path", book.coverPath)
            put("format", book.format.rawValue)
            put("last_read_position", book.lastReadPosition)
            put("reading_percentage", book.clampedReadingPercentage)
            put("rating", book.clampedRating)
            put("group_id", book.groupId)
            if (book.fileMd5 != null) put("file_md5", book.fileMd5) else putNull("file_md5")
            put("file_size", book.fileSize)
            put("is_deleted", if (book.isDeleted) 1 else 0)
            put("update_time", Iso8601DateHelper.format(now))
            if (book.lastReadTime != null) {
                put("last_read_time", Iso8601DateHelper.format(book.lastReadTime))
            } else {
                putNull("last_read_time")
            }
        }
        db.update("tb_books", values, "id = ?", arrayOf(book.id.toString()))
    }

    suspend fun updateReadingProgress(
        bookId: Long,
        position: String,
        percentage: Double,
        lastReadTime: Long = System.currentTimeMillis()
    ) = dbHelper.withWrite { db ->
        val values = ContentValues().apply {
            put("last_read_position", position)
            put("reading_percentage", percentage.coerceIn(0.0, 1.0))
            put("last_read_time", Iso8601DateHelper.format(lastReadTime))
            put("update_time", Iso8601DateHelper.nowString())
        }
        db.update("tb_books", values, "id = ?", arrayOf(bookId.toString()))
    }

    suspend fun updateGroup(bookIds: List<Long>, groupId: Long) {
        if (bookIds.isEmpty()) return
        val now = Iso8601DateHelper.nowString()
        dbHelper.withTransaction { db ->
            for (bookId in bookIds) {
                val values = ContentValues().apply {
                    put("group_id", groupId)
                    put("update_time", now)
                }
                db.update("tb_books", values, "id = ?", arrayOf(bookId.toString()))
            }
        }
    }

    suspend fun softDelete(id: Long) = dbHelper.withWrite { db ->
        val values = ContentValues().apply {
            put("is_deleted", 1)
            put("update_time", Iso8601DateHelper.nowString())
        }
        db.update("tb_books", values, "id = ?", arrayOf(id.toString()))
    }

    suspend fun softDeleteBatch(ids: List<Long>) {
        if (ids.isEmpty()) return
        val now = Iso8601DateHelper.nowString()
        dbHelper.withTransaction { db ->
            for (id in ids) {
                val values = ContentValues().apply {
                    put("is_deleted", 1)
                    put("update_time", now)
                }
                db.update("tb_books", values, "id = ?", arrayOf(id.toString()))
            }
        }
    }

    suspend fun restore(id: Long) = dbHelper.withWrite { db ->
        val values = ContentValues().apply {
            put("is_deleted", 0)
            put("update_time", Iso8601DateHelper.nowString())
        }
        db.update("tb_books", values, "id = ?", arrayOf(id.toString()))
    }

    suspend fun hardDelete(id: Long) = dbHelper.withWrite { db ->
        db.delete("tb_books", "id = ?", arrayOf(id.toString()))
    }

    companion object {
        internal fun mapBookRow(c: Cursor): Book {
            val filePath = c.stringOrEmpty("file_path")
            val formatRaw = c.stringOrNull("format") ?: "epub"
            val resolvedFormat = BookFormat.fromRawValue(formatRaw)
                ?: BookFormat.fromFileName(filePath)
                ?: BookFormat.EPUB
            val now = System.currentTimeMillis()
            return Book(
                id = c.longOrZero("id"),
                title = c.stringOrEmpty("title"),
                author = c.stringOrEmpty("author"),
                description = c.stringOrEmpty("description"),
                filePath = filePath,
                coverPath = c.stringOrEmpty("cover_path"),
                format = resolvedFormat,
                lastReadPosition = c.stringOrEmpty("last_read_position"),
                readingPercentage = c.doubleOrZero("reading_percentage").coerceIn(0.0, 1.0),
                rating = c.doubleOrZero("rating").coerceIn(0.0, 5.0),
                groupId = c.longOrZero("group_id"),
                fileMd5 = c.stringOrNull("file_md5"),
                fileSize = c.longOrZero("file_size"),
                isDeleted = c.bool("is_deleted"),
                createTime = c.epochMillisOrNull("create_time") ?: now,
                updateTime = c.epochMillisOrNull("update_time") ?: now,
                lastReadTime = c.epochMillisOrNull("last_read_time")
            )
        }
    }
}

// MARK: - BookGroupRepository

class BookGroupRepository(val dbHelper: LaPlaceDatabaseHelper) {

    fun observeAll(includeDeleted: Boolean = false): Flow<List<BookGroup>> =
        dbHelper.changeVersion.map { fetchAll(includeDeleted) }

    suspend fun fetchAll(includeDeleted: Boolean = false): List<BookGroup> = dbHelper.withRead { db ->
        val sql = if (includeDeleted) {
            "SELECT * FROM tb_groups ORDER BY id ASC;"
        } else {
            "SELECT * FROM tb_groups WHERE is_deleted = 0 ORDER BY id ASC;"
        }
        db.rawQuery(sql, null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(mapGroupRow(cursor))
            }
        }
    }

    suspend fun fetch(id: Long): BookGroup? = dbHelper.withRead { db ->
        db.rawQuery("SELECT * FROM tb_groups WHERE id = ? LIMIT 1;", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) mapGroupRow(c) else null
        }
    }

    suspend fun fetchChildren(parentId: Long): List<BookGroup> = dbHelper.withRead { db ->
        db.rawQuery(
            "SELECT * FROM tb_groups WHERE is_deleted = 0 AND parent_id = ? ORDER BY name COLLATE NOCASE ASC;",
            arrayOf(parentId.toString())
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(mapGroupRow(c))
            }
        }
    }

    suspend fun search(query: String): List<BookGroup> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val pattern = "%${escapeSqlLike(trimmed)}%"
        return dbHelper.withRead { db ->
            db.rawQuery(
                "SELECT * FROM tb_groups WHERE is_deleted = 0 AND id != 0 AND name LIKE ? ESCAPE '\\' ORDER BY name COLLATE NOCASE ASC;",
                arrayOf(pattern)
            ).use { c ->
                buildList {
                    while (c.moveToNext()) add(mapGroupRow(c))
                }
            }
        }
    }

    suspend fun insert(name: String, parentId: Long? = 0L): BookGroup = dbHelper.withWrite { db ->
        val now = System.currentTimeMillis()
        val nowStr = Iso8601DateHelper.format(now)
        val values = ContentValues().apply {
            put("name", name)
            if (parentId != null) put("parent_id", parentId) else putNull("parent_id")
            put("is_deleted", 0)
            put("create_time", nowStr)
            put("update_time", nowStr)
        }
        val id = db.insertOrThrow("tb_groups", null, values)
        BookGroup(id = id, name = name, parentId = parentId, isDeleted = false, createTime = now, updateTime = now)
    }

    suspend fun rename(id: Long, name: String) {
        if (id == 0L) return
        dbHelper.withWrite { db ->
            val values = ContentValues().apply {
                put("name", name)
                put("update_time", Iso8601DateHelper.nowString())
            }
            db.update("tb_groups", values, "id = ?", arrayOf(id.toString()))
        }
    }

    suspend fun move(id: Long, newParentId: Long?) {
        if (id == 0L || newParentId == id) return
        dbHelper.withWrite { db ->
            val values = ContentValues().apply {
                if (newParentId != null) put("parent_id", newParentId) else putNull("parent_id")
                put("update_time", Iso8601DateHelper.nowString())
            }
            db.update("tb_groups", values, "id = ?", arrayOf(id.toString()))
        }
    }

    /**
     * Atomically moves books & child groups to the parent group (or root 0) and soft-deletes the group.
     */
    suspend fun dissolve(id: Long) {
        if (id == 0L) return
        val now = Iso8601DateHelper.nowString()
        dbHelper.withTransaction { db ->
            val targetParent = db.rawQuery(
                "SELECT parent_id FROM tb_groups WHERE id = ? LIMIT 1;",
                arrayOf(id.toString())
            ).use { c ->
                if (c.moveToFirst()) c.longOrNull("parent_id") ?: 0L else 0L
            }
            val bookValues = ContentValues().apply {
                put("group_id", targetParent)
                put("update_time", now)
            }
            db.update("tb_books", bookValues, "group_id = ?", arrayOf(id.toString()))

            val childGroupValues = ContentValues().apply {
                put("parent_id", targetParent)
                put("update_time", now)
            }
            db.update("tb_groups", childGroupValues, "parent_id = ?", arrayOf(id.toString()))

            val deleteValues = ContentValues().apply {
                put("is_deleted", 1)
                put("update_time", now)
            }
            db.update("tb_groups", deleteValues, "id = ?", arrayOf(id.toString()))
        }
    }

    companion object {
        internal fun mapGroupRow(c: Cursor): BookGroup {
            val now = System.currentTimeMillis()
            return BookGroup(
                id = c.longOrZero("id"),
                name = c.stringOrEmpty("name"),
                parentId = c.longOrNull("parent_id"),
                isDeleted = c.bool("is_deleted"),
                createTime = c.epochMillisOrNull("create_time") ?: now,
                updateTime = c.epochMillisOrNull("update_time") ?: now
            )
        }
    }
}

typealias GroupRepository = BookGroupRepository

// MARK: - BookNoteRepository

class BookNoteRepository(val dbHelper: LaPlaceDatabaseHelper) {

    fun observeForBook(
        bookId: Long,
        types: List<NoteType>? = null,
        colors: List<String>? = null,
        sortBy: NotesSortField = NotesSortField.CREATE_TIME,
        ascending: Boolean = false
    ): Flow<List<BookNote>> =
        dbHelper.changeVersion.map { fetchNotes(bookId, types, colors, sortBy, ascending) }

    fun observeAll(types: List<NoteType>? = null, limit: Int? = null): Flow<List<BookNote>> =
        dbHelper.changeVersion.map { fetchAll(types, limit) }

    suspend fun fetchNotes(
        bookId: Long,
        types: List<NoteType>? = null,
        colors: List<String>? = null,
        sortBy: NotesSortField = NotesSortField.CREATE_TIME,
        ascending: Boolean = false
    ): List<BookNote> = dbHelper.withRead { db ->
        val clauses = mutableListOf("book_id = ?")
        val args = mutableListOf(bookId.toString())

        if (!types.isNullOrEmpty()) {
            val placeholders = types.joinToString(",") { "?" }
            clauses.add("type IN ($placeholders)")
            args.addAll(types.map { it.rawValue })
        }

        if (!colors.isNullOrEmpty()) {
            val placeholders = colors.joinToString(",") { "?" }
            clauses.add("UPPER(color_hex) IN ($placeholders)")
            args.addAll(colors.map { it.removePrefix("#").uppercase() })
        }

        val orderCol = when (sortBy) {
            NotesSortField.CREATE_TIME -> "create_time"
            NotesSortField.UPDATE_TIME -> "update_time"
            NotesSortField.LOCATION -> "location"
        }
        val dir = if (ascending) "ASC" else "DESC"
        val sql = "SELECT * FROM tb_notes WHERE ${clauses.joinToString(" AND ")} ORDER BY $orderCol $dir;"
        db.rawQuery(sql, args.toTypedArray()).use { c ->
            buildList {
                while (c.moveToNext()) add(mapNoteRow(c))
            }
        }
    }

    suspend fun fetchAll(types: List<NoteType>? = null, limit: Int? = null): List<BookNote> = dbHelper.withRead { db ->
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (!types.isNullOrEmpty()) {
            val placeholders = types.joinToString(",") { "?" }
            clauses.add("type IN ($placeholders)")
            args.addAll(types.map { it.rawValue })
        }
        val whereSql = if (clauses.isEmpty()) "" else "WHERE ${clauses.joinToString(" AND ")}"
        val limitSql = limit?.let { " LIMIT $it" }.orEmpty()
        db.rawQuery(
            "SELECT * FROM tb_notes $whereSql ORDER BY update_time DESC$limitSql;",
            args.toTypedArray()
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(mapNoteRow(c))
            }
        }
    }

    suspend fun fetch(id: Long): BookNote? = dbHelper.withRead { db ->
        db.rawQuery("SELECT * FROM tb_notes WHERE id = ? LIMIT 1;", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) mapNoteRow(c) else null
        }
    }

    suspend fun search(
        query: String,
        bookId: Long? = null,
        types: List<NoteType>? = null
    ): List<BookNote> = dbHelper.withRead { db ->
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (bookId != null) {
            clauses.add("book_id = ?")
            args.add(bookId.toString())
        }
        if (!types.isNullOrEmpty()) {
            val placeholders = types.joinToString(",") { "?" }
            clauses.add("type IN ($placeholders)")
            args.addAll(types.map { it.rawValue })
        }
        val trimmed = query.trim()
        if (trimmed.isNotEmpty()) {
            clauses.add("(content LIKE ? ESCAPE '\\' OR COALESCE(reader_note, '') LIKE ? ESCAPE '\\' OR chapter LIKE ? ESCAPE '\\')")
            val pattern = "%${escapeSqlLike(trimmed)}%"
            args.add(pattern)
            args.add(pattern)
            args.add(pattern)
        }
        val whereSql = if (clauses.isEmpty()) "" else "WHERE ${clauses.joinToString(" AND ")}"
        db.rawQuery(
            "SELECT * FROM tb_notes $whereSql ORDER BY update_time DESC;",
            args.toTypedArray()
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(mapNoteRow(c))
            }
        }
    }

    suspend fun noteCountsByBook(includeBookmarks: Boolean = false): Map<Long, Int> = dbHelper.withRead { db ->
        val sql = if (includeBookmarks) {
            "SELECT book_id, COUNT(*) AS cnt FROM tb_notes GROUP BY book_id;"
        } else {
            "SELECT book_id, COUNT(*) AS cnt FROM tb_notes WHERE type != 'bookmark' GROUP BY book_id;"
        }
        val map = mutableMapOf<Long, Int>()
        db.rawQuery(sql, null).use { c ->
            while (c.moveToNext()) {
                map[c.longOrZero("book_id")] = c.intOrZero("cnt")
            }
        }
        map
    }

    suspend fun totalCount(includeBookmarks: Boolean = false): Int = dbHelper.withRead { db ->
        val sql = if (includeBookmarks) {
            "SELECT COUNT(*) FROM tb_notes;"
        } else {
            "SELECT COUNT(*) FROM tb_notes WHERE type != 'bookmark';"
        }
        db.rawQuery(sql, null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    suspend fun randomHighlight(): Pair<BookNote, Book>? = dbHelper.withRead { db ->
        val pairIds = db.rawQuery(
            """
            SELECT n.id AS note_id, b.id AS target_book_id
            FROM tb_notes n
            JOIN tb_books b ON b.id = n.book_id
            WHERE b.is_deleted = 0 AND n.type != 'bookmark' AND LENGTH(TRIM(n.content)) > 0
            ORDER BY RANDOM()
            LIMIT 1;
            """.trimIndent(),
            null
        ).use { c ->
            if (c.moveToFirst()) c.longOrZero("note_id") to c.longOrZero("target_book_id") else null
        } ?: return@withRead null

        val note = db.rawQuery("SELECT * FROM tb_notes WHERE id = ? LIMIT 1;", arrayOf(pairIds.first.toString())).use { c ->
            if (c.moveToFirst()) mapNoteRow(c) else null
        } ?: return@withRead null

        val book = db.rawQuery("SELECT * FROM tb_books WHERE id = ? LIMIT 1;", arrayOf(pairIds.second.toString())).use { c ->
            if (c.moveToFirst()) BookRepository.mapBookRow(c) else null
        } ?: return@withRead null

        note to book
    }

    suspend fun insert(note: BookNote): BookNote = dbHelper.withWrite { db ->
        val normalizedColor = note.normalizedColorHex
        val values = ContentValues().apply {
            put("book_id", note.bookId)
            put("content", note.content)
            put("location", note.location)
            put("chapter", note.chapter)
            put("type", note.type.rawValue)
            put("color_hex", normalizedColor)
            if (note.readerNote != null) put("reader_note", note.readerNote) else putNull("reader_note")
            put("create_time", Iso8601DateHelper.format(note.createTime))
            put("update_time", Iso8601DateHelper.format(note.updateTime))
        }
        val id = db.insertOrThrow("tb_notes", null, values)
        note.copy(id = id, colorHex = normalizedColor)
    }

    suspend fun update(note: BookNote) = dbHelper.withWrite { db ->
        val values = ContentValues().apply {
            put("content", note.content)
            put("location", note.location)
            put("chapter", note.chapter)
            put("type", note.type.rawValue)
            put("color_hex", note.normalizedColorHex)
            if (note.readerNote != null) put("reader_note", note.readerNote) else putNull("reader_note")
            put("update_time", Iso8601DateHelper.nowString())
        }
        db.update("tb_notes", values, "id = ?", arrayOf(note.id.toString()))
    }

    /**
     * Timestamp-aware upsert matching `(book_id, location, type)`.
     * Only overwrites if incoming `updateTime >= existing.updateTime` (or `forceOverwrite == true`).
     */
    suspend fun upsertByLocation(note: BookNote, forceOverwrite: Boolean = false): BookNote =
        dbHelper.withTransaction { db ->
            val existing = db.rawQuery(
                "SELECT * FROM tb_notes WHERE book_id = ? AND location = ? AND type = ? LIMIT 1;",
                arrayOf(note.bookId.toString(), note.location, note.type.rawValue)
            ).use { c ->
                if (c.moveToFirst()) mapNoteRow(c) else null
            }

            if (existing != null) {
                if (forceOverwrite || note.updateTime >= existing.updateTime) {
                    val normalizedColor = note.normalizedColorHex
                    val values = ContentValues().apply {
                        put("content", note.content)
                        put("chapter", note.chapter)
                        put("color_hex", normalizedColor)
                        if (note.readerNote != null) put("reader_note", note.readerNote) else putNull("reader_note")
                        put("update_time", Iso8601DateHelper.format(note.updateTime))
                    }
                    db.update("tb_notes", values, "id = ?", arrayOf(existing.id.toString()))
                    note.copy(id = existing.id, colorHex = normalizedColor)
                } else {
                    existing
                }
            } else {
                val normalizedColor = note.normalizedColorHex
                val values = ContentValues().apply {
                    put("book_id", note.bookId)
                    put("content", note.content)
                    put("location", note.location)
                    put("chapter", note.chapter)
                    put("type", note.type.rawValue)
                    put("color_hex", normalizedColor)
                    if (note.readerNote != null) put("reader_note", note.readerNote) else putNull("reader_note")
                    put("create_time", Iso8601DateHelper.format(note.createTime))
                    put("update_time", Iso8601DateHelper.format(note.updateTime))
                }
                val id = db.insertOrThrow("tb_notes", null, values)
                note.copy(id = id, colorHex = normalizedColor)
            }
        }

    suspend fun delete(id: Long) = dbHelper.withWrite { db ->
        db.delete("tb_notes", "id = ?", arrayOf(id.toString()))
    }

    suspend fun deleteBatch(ids: List<Long>) {
        if (ids.isEmpty()) return
        dbHelper.withTransaction { db ->
            for (id in ids) {
                db.delete("tb_notes", "id = ?", arrayOf(id.toString()))
            }
        }
    }

    companion object {
        internal fun mapNoteRow(c: Cursor): BookNote {
            val type = NoteType.from(c.stringOrNull("type") ?: "highlight")
            val now = System.currentTimeMillis()
            return BookNote(
                id = c.longOrZero("id"),
                bookId = c.longOrZero("book_id"),
                content = c.stringOrEmpty("content"),
                location = c.stringOrEmpty("location"),
                chapter = c.stringOrEmpty("chapter"),
                type = type,
                colorHex = BookNote.normalizeColorHex(c.stringOrNull("color_hex") ?: "FFD54F", type),
                readerNote = c.stringOrNull("reader_note"),
                createTime = c.epochMillisOrNull("create_time") ?: now,
                updateTime = c.epochMillisOrNull("update_time") ?: now
            )
        }
    }
}

typealias NoteRepository = BookNoteRepository

// MARK: - ReadingTimeRepository

class ReadingTimeRepository(val dbHelper: LaPlaceDatabaseHelper) {

    fun observeDailyTotals(startDate: String? = null, endDate: String? = null): Flow<List<DailyReadingPoint>> =
        dbHelper.changeVersion.map { dailyTotals(startDate, endDate) }

    /**
     * Records reading seconds for a `(bookId, dateString)` pair.
     * Uses SQLite 3.19-compatible SELECT + UPDATE/INSERT inside a transaction (safe for Android API 26+).
     */
    suspend fun record(
        bookId: Long,
        seconds: Int,
        epochMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ) {
        if (seconds <= 0) return
        val dateStr = ReadingTimeRecord.dateStringFor(epochMillis, zoneId)
        recordForDateString(bookId, dateStr, seconds)
    }

    suspend fun recordForDateString(bookId: Long, dateString: String, seconds: Int) {
        if (seconds <= 0) return
        dbHelper.withTransaction { db ->
            val existing = db.rawQuery(
                "SELECT id, seconds FROM tb_reading_time WHERE book_id = ? AND date_string = ? LIMIT 1;",
                arrayOf(bookId.toString(), dateString)
            ).use { c ->
                if (c.moveToFirst()) c.longOrZero("id") to c.intOrZero("seconds") else null
            }
            if (existing != null) {
                val values = ContentValues().apply {
                    put("seconds", existing.second + seconds)
                }
                db.update("tb_reading_time", values, "id = ?", arrayOf(existing.first.toString()))
            } else {
                val values = ContentValues().apply {
                    put("book_id", bookId)
                    put("date_string", dateString)
                    put("seconds", seconds)
                }
                db.insertOrThrow("tb_reading_time", null, values)
            }
        }
    }

    suspend fun fetch(bookId: Long): List<ReadingTimeRecord> = dbHelper.withRead { db ->
        db.rawQuery(
            "SELECT * FROM tb_reading_time WHERE book_id = ? ORDER BY date_string DESC;",
            arrayOf(bookId.toString())
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(mapReadingTimeRow(c))
            }
        }
    }

    suspend fun fetch(
        startDate: String? = null,
        endDate: String? = null,
        bookId: Long? = null
    ): List<ReadingTimeRecord> = dbHelper.withRead { db ->
        val clauses = mutableListOf<String>()
        val args = mutableListOf<String>()
        if (bookId != null) {
            clauses.add("book_id = ?")
            args.add(bookId.toString())
        }
        if (startDate != null) {
            clauses.add("date_string >= ?")
            args.add(startDate)
        }
        if (endDate != null) {
            clauses.add("date_string <= ?")
            args.add(endDate)
        }
        val whereSql = if (clauses.isEmpty()) "" else "WHERE ${clauses.joinToString(" AND ")}"
        db.rawQuery(
            "SELECT * FROM tb_reading_time $whereSql ORDER BY date_string DESC;",
            args.toTypedArray()
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(mapReadingTimeRow(c))
            }
        }
    }

    suspend fun dailyTotals(startDate: String? = null, endDate: String? = null): List<DailyReadingPoint> =
        dbHelper.withRead { db ->
            val clauses = mutableListOf<String>()
            val args = mutableListOf<String>()
            if (startDate != null) {
                clauses.add("date_string >= ?")
                args.add(startDate)
            }
            if (endDate != null) {
                clauses.add("date_string <= ?")
                args.add(endDate)
            }
            val whereSql = if (clauses.isEmpty()) "" else "WHERE ${clauses.joinToString(" AND ")}"
            db.rawQuery(
                "SELECT date_string, SUM(seconds) AS total_sec FROM tb_reading_time $whereSql GROUP BY date_string ORDER BY date_string ASC;",
                args.toTypedArray()
            ).use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val dateStr = c.stringOrNull("date_string") ?: continue
                        add(DailyReadingPoint(dateString = dateStr, seconds = c.intOrZero("total_sec")))
                    }
                }
            }
        }

    suspend fun totalSeconds(bookId: Long? = null): Int = dbHelper.withRead { db ->
        val cursor = if (bookId != null) {
            db.rawQuery(
                "SELECT COALESCE(SUM(seconds), 0) FROM tb_reading_time WHERE book_id = ?;",
                arrayOf(bookId.toString())
            )
        } else {
            db.rawQuery("SELECT COALESCE(SUM(seconds), 0) FROM tb_reading_time;", null)
        }
        cursor.use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    suspend fun totalSecondsByBook(startDate: String? = null, endDate: String? = null): Map<Long, Int> =
        dbHelper.withRead { db ->
            val clauses = mutableListOf<String>()
            val args = mutableListOf<String>()
            if (startDate != null) {
                clauses.add("date_string >= ?")
                args.add(startDate)
            }
            if (endDate != null) {
                clauses.add("date_string <= ?")
                args.add(endDate)
            }
            val whereSql = if (clauses.isEmpty()) "" else "WHERE ${clauses.joinToString(" AND ")}"
            val result = mutableMapOf<Long, Int>()
            db.rawQuery(
                "SELECT book_id, SUM(seconds) AS total_sec FROM tb_reading_time $whereSql GROUP BY book_id;",
                args.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    result[c.longOrZero("book_id")] = c.intOrZero("total_sec")
                }
            }
            result
        }

    suspend fun streakInfo(
        referenceEpochMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ReadingStreakInfo = dbHelper.withRead { db ->
        val dateStrings = db.rawQuery(
            "SELECT DISTINCT date_string FROM tb_reading_time WHERE seconds > 0 ORDER BY date_string ASC;",
            null
        ).use { c ->
            buildList {
                while (c.moveToNext()) {
                    c.stringOrNull("date_string")?.let { add(it) }
                }
            }
        }
        if (dateStrings.isEmpty()) return@withRead ReadingStreakInfo()

        val parsedDates = dateStrings.mapNotNull { ReadingTimeRecord.parseLocalDate(it) }
        var longest = 0
        var run = 0
        var prevDate: LocalDate? = null
        for (d in parsedDates) {
            run = if (prevDate != null && prevDate.plusDays(1) == d) run + 1 else 1
            if (run > longest) longest = run
            prevDate = d
        }

        val dateSet = dateStrings.toHashSet()
        val refDate = Instant.ofEpochMilli(referenceEpochMillis).atZone(zoneId).toLocalDate()
        var cursor = if (dateSet.contains(refDate.toString())) refDate else refDate.minusDays(1)
        var current = 0
        while (dateSet.contains(cursor.toString())) {
            current += 1
            cursor = cursor.minusDays(1)
        }

        ReadingStreakInfo(
            currentStreakDays = current,
            longestStreakDays = longest,
            totalReadingDays = dateStrings.size,
            lastReadDateString = dateStrings.lastOrNull()
        )
    }

    /**
     * Builds a comprehensive `ReadingDashboardStats` aggregate for the Statistics Dashboard.
     */
    suspend fun buildDashboardStats(
        referenceEpochMillis: Long = System.currentTimeMillis(),
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ReadingDashboardStats {
        val bookRepo = BookRepository(dbHelper)
        val noteRepo = BookNoteRepository(dbHelper)

        val today = Instant.ofEpochMilli(referenceEpochMillis).atZone(zoneId).toLocalDate()
        val weekStart = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val lastWeekStart = weekStart.minusWeeks(1)
        val lastWeekEnd = weekStart.minusDays(1)
        val monthStart = today.withDayOfMonth(1)
        val heatmapStart = today.minusDays(364)

        val books = bookRepo.fetchAll(includeDeleted = false)
        val totalSec = totalSeconds()
        val allDaily = dailyTotals(startDate = heatmapStart.toString(), endDate = today.toString())
        val dailyMap = allDaily.associateBy { it.dateString }

        val todaySec = dailyMap[today.toString()]?.seconds ?: 0
        val thisWeekSec = allDaily.filter { it.dateString >= weekStart.toString() }.sumOf { it.seconds }
        val lastWeekSec = allDaily
            .filter { it.dateString >= lastWeekStart.toString() && it.dateString <= lastWeekEnd.toString() }
            .sumOf { it.seconds }
        val thisMonthSec = allDaily.filter { it.dateString >= monthStart.toString() }.sumOf { it.seconds }

        val secondsByBook = totalSecondsByBook()
        val notesByBook = noteRepo.noteCountsByBook(includeBookmarks = false)
        val totalNotesCount = noteRepo.totalCount(includeBookmarks = false)
        val streak = streakInfo(referenceEpochMillis, zoneId)
        val randomPair = noteRepo.randomHighlight()

        val topBooks = books.map { b ->
            BookReadingRankItem(
                book = b,
                totalSeconds = secondsByBook[b.id] ?: 0,
                noteCount = notesByBook[b.id] ?: 0
            )
        }.sortedByDescending { it.totalSeconds }

        val heatmapCells = allDaily.map { point ->
            HeatmapDayCell(dateString = point.dateString, seconds = point.seconds)
        }

        val continueBook = books.firstOrNull { it.isReading } ?: books.firstOrNull()

        return ReadingDashboardStats(
            totalSeconds = totalSec,
            todaySeconds = todaySec,
            thisWeekSeconds = thisWeekSec,
            lastWeekSeconds = lastWeekSec,
            thisMonthSeconds = thisMonthSec,
            totalBooks = books.size,
            finishedBooks = books.count { it.isFinished },
            readingBooks = books.count { it.isReading },
            unreadBooks = books.count { it.isUnread },
            totalNotes = totalNotesCount,
            streak = streak,
            dailyPoints = allDaily,
            heatmapCells = heatmapCells,
            topBooks = topBooks,
            randomHighlightNote = randomPair?.first,
            randomHighlightBook = randomPair?.second,
            continueReadingBook = continueBook
        )
    }

    suspend fun delete(bookId: Long, dateString: String) = dbHelper.withWrite { db ->
        db.delete(
            "tb_reading_time",
            "book_id = ? AND date_string = ?",
            arrayOf(bookId.toString(), dateString)
        )
    }

    suspend fun delete(id: Long) = dbHelper.withWrite { db ->
        db.delete("tb_reading_time", "id = ?", arrayOf(id.toString()))
    }

    companion object {
        internal fun mapReadingTimeRow(c: Cursor): ReadingTimeRecord = ReadingTimeRecord(
            id = c.longOrZero("id"),
            bookId = c.longOrZero("book_id"),
            dateString = c.stringOrEmpty("date_string"),
            seconds = c.intOrZero("seconds").coerceAtLeast(0)
        )
    }
}

// MARK: - BookTagRepository

class BookTagRepository(val dbHelper: LaPlaceDatabaseHelper) {

    fun observeAll(): Flow<List<BookTag>> =
        dbHelper.changeVersion.map { fetchAll() }

    suspend fun fetchAll(): List<BookTag> = dbHelper.withRead { db ->
        db.rawQuery("SELECT * FROM tb_tags ORDER BY name COLLATE NOCASE ASC;", null).use { c ->
            buildList {
                while (c.moveToNext()) add(mapTagRow(c))
            }
        }
    }

    suspend fun fetch(id: Long): BookTag? = dbHelper.withRead { db ->
        db.rawQuery("SELECT * FROM tb_tags WHERE id = ? LIMIT 1;", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) mapTagRow(c) else null
        }
    }

    suspend fun fetchByName(name: String): BookTag? = dbHelper.withRead { db ->
        db.rawQuery(
            "SELECT * FROM tb_tags WHERE name = ? COLLATE NOCASE LIMIT 1;",
            arrayOf(name.trim())
        ).use { c ->
            if (c.moveToFirst()) mapTagRow(c) else null
        }
    }

    suspend fun search(query: String): List<BookTag> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val pattern = "%${escapeSqlLike(trimmed)}%"
        return dbHelper.withRead { db ->
            db.rawQuery(
                "SELECT * FROM tb_tags WHERE name LIKE ? ESCAPE '\\' ORDER BY name COLLATE NOCASE ASC;",
                arrayOf(pattern)
            ).use { c ->
                buildList {
                    while (c.moveToNext()) add(mapTagRow(c))
                }
            }
        }
    }

    suspend fun upsertTag(name: String, colorRGB: Int? = null): BookTag {
        val trimmed = name.trim()
        val defaultColor = (colorRGB ?: 0x4A90E2) and 0x00FFFFFF
        return dbHelper.withTransaction { db ->
            val existing = db.rawQuery(
                "SELECT * FROM tb_tags WHERE name = ? COLLATE NOCASE LIMIT 1;",
                arrayOf(trimmed)
            ).use { c ->
                if (c.moveToFirst()) mapTagRow(c) else null
            }

            if (existing != null) {
                if (colorRGB != null) {
                    val sanitized = colorRGB and 0x00FFFFFF
                    val values = ContentValues().apply { put("color_rgb", sanitized) }
                    db.update("tb_tags", values, "id = ?", arrayOf(existing.id.toString()))
                    existing.copy(colorRGB = sanitized)
                } else {
                    existing
                }
            } else {
                val values = ContentValues().apply {
                    put("name", trimmed)
                    put("color_rgb", defaultColor)
                }
                val id = db.insertOrThrow("tb_tags", null, values)
                BookTag(id = id, name = trimmed, colorRGB = defaultColor)
            }
        }
    }

    suspend fun updateTag(id: Long, name: String? = null, colorRGB: Int? = null) {
        val values = ContentValues()
        if (name != null) values.put("name", name.trim())
        if (colorRGB != null) values.put("color_rgb", colorRGB and 0x00FFFFFF)
        if (values.size() == 0) return
        dbHelper.withWrite { db ->
            db.update("tb_tags", values, "id = ?", arrayOf(id.toString()))
        }
    }

    suspend fun deleteTag(id: Long) = dbHelper.withWrite { db ->
        db.delete("tb_tags", "id = ?", arrayOf(id.toString()))
    }

    suspend fun fetchTagsForBook(bookId: Long): List<BookTag> = dbHelper.withRead { db ->
        db.rawQuery(
            """
            SELECT t.* FROM tb_tags t
            JOIN tb_book_tags bt ON bt.tag_id = t.id
            WHERE bt.book_id = ?
            ORDER BY t.name COLLATE NOCASE ASC;
            """.trimIndent(),
            arrayOf(bookId.toString())
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(mapTagRow(c))
            }
        }
    }

    suspend fun fetchBookIdsForTag(tagId: Long): List<Long> = dbHelper.withRead { db ->
        db.rawQuery(
            "SELECT book_id FROM tb_book_tags WHERE tag_id = ?;",
            arrayOf(tagId.toString())
        ).use { c ->
            buildList {
                while (c.moveToNext()) add(c.longOrZero("book_id"))
            }
        }
    }

    suspend fun fetchBookIdToTagsMap(bookIds: List<Long>? = null): Map<Long, List<BookTag>> =
        dbHelper.withRead { db ->
            val cursor = if (!bookIds.isNullOrEmpty()) {
                val placeholders = bookIds.joinToString(",") { "?" }
                db.rawQuery(
                    """
                    SELECT bt.book_id, t.id, t.name, t.color_rgb
                    FROM tb_book_tags bt
                    JOIN tb_tags t ON t.id = bt.tag_id
                    WHERE bt.book_id IN ($placeholders)
                    ORDER BY t.name COLLATE NOCASE ASC;
                    """.trimIndent(),
                    bookIds.map { it.toString() }.toTypedArray()
                )
            } else {
                db.rawQuery(
                    """
                    SELECT bt.book_id, t.id, t.name, t.color_rgb
                    FROM tb_book_tags bt
                    JOIN tb_tags t ON t.id = bt.tag_id
                    ORDER BY t.name COLLATE NOCASE ASC;
                    """.trimIndent(),
                    null
                )
            }
            val map = mutableMapOf<Long, MutableList<BookTag>>()
            cursor.use { c ->
                while (c.moveToNext()) {
                    val bId = c.longOrZero("book_id")
                    val tag = mapTagRow(c)
                    map.getOrPut(bId) { mutableListOf() }.add(tag)
                }
            }
            map
        }

    suspend fun addTagToBook(tagId: Long, bookId: Long) = dbHelper.withWrite { db ->
        db.execSQL(
            "INSERT OR IGNORE INTO tb_book_tags (book_id, tag_id) VALUES (?, ?);",
            arrayOf(bookId, tagId)
        )
    }

    suspend fun removeTagFromBook(tagId: Long, bookId: Long) = dbHelper.withWrite { db ->
        db.delete(
            "tb_book_tags",
            "book_id = ? AND tag_id = ?",
            arrayOf(bookId.toString(), tagId.toString())
        )
    }

    suspend fun setTagsForBook(tagIds: List<Long>, bookId: Long) = dbHelper.withTransaction { db ->
        db.delete("tb_book_tags", "book_id = ?", arrayOf(bookId.toString()))
        for (tagId in tagIds.toSet()) {
            db.execSQL(
                "INSERT OR IGNORE INTO tb_book_tags (book_id, tag_id) VALUES (?, ?);",
                arrayOf(bookId, tagId)
            )
        }
    }

    companion object {
        internal fun mapTagRow(c: Cursor): BookTag = BookTag(
            id = c.longOrZero("id"),
            name = c.stringOrEmpty("name"),
            colorRGB = c.intOrZero("color_rgb").let { if (it == 0) 0x4A90E2 else it and 0x00FFFFFF }
        )
    }
}

typealias TagRepository = BookTagRepository

// MARK: - ReadThemeRepository

class ReadThemeRepository(val dbHelper: LaPlaceDatabaseHelper) {

    fun observeAll(): Flow<List<ReadTheme>> =
        dbHelper.changeVersion.map { fetchAll() }

    suspend fun fetchAll(): List<ReadTheme> = dbHelper.withRead { db ->
        db.rawQuery("SELECT * FROM tb_themes ORDER BY id ASC;", null).use { c ->
            buildList {
                while (c.moveToNext()) add(mapThemeRow(c))
            }
        }
    }

    suspend fun fetch(id: Long): ReadTheme? = dbHelper.withRead { db ->
        db.rawQuery("SELECT * FROM tb_themes WHERE id = ? LIMIT 1;", arrayOf(id.toString())).use { c ->
            if (c.moveToFirst()) mapThemeRow(c) else null
        }
    }

    suspend fun insert(theme: ReadTheme): ReadTheme = dbHelper.withWrite { db ->
        val values = ContentValues().apply {
            put("name", theme.name)
            put("background_color_hex", theme.cleanBackgroundColorHex)
            put("text_color_hex", theme.cleanTextColorHex)
            put("accent_color_hex", theme.cleanAccentColorHex)
            put("background_image_path", theme.backgroundImagePath)
            put("is_dark", if (theme.isDark) 1 else 0)
        }
        val id = db.insertOrThrow("tb_themes", null, values)
        theme.copy(
            id = id,
            backgroundColorHex = theme.cleanBackgroundColorHex,
            textColorHex = theme.cleanTextColorHex,
            accentColorHex = theme.cleanAccentColorHex
        )
    }

    suspend fun update(theme: ReadTheme) = dbHelper.withWrite { db ->
        val values = ContentValues().apply {
            put("name", theme.name)
            put("background_color_hex", theme.cleanBackgroundColorHex)
            put("text_color_hex", theme.cleanTextColorHex)
            put("accent_color_hex", theme.cleanAccentColorHex)
            put("background_image_path", theme.backgroundImagePath)
            put("is_dark", if (theme.isDark) 1 else 0)
        }
        db.update("tb_themes", values, "id = ?", arrayOf(theme.id.toString()))
    }

    suspend fun delete(id: Long) = dbHelper.withWrite { db ->
        db.delete("tb_themes", "id = ?", arrayOf(id.toString()))
    }

    companion object {
        internal fun mapThemeRow(c: Cursor): ReadTheme = ReadTheme(
            id = c.longOrZero("id"),
            name = c.stringOrNull("name") ?: "默认主题",
            backgroundColorHex = c.stringOrNull("background_color_hex") ?: "F8F5EE",
            textColorHex = c.stringOrNull("text_color_hex") ?: "2B2926",
            accentColorHex = c.stringOrNull("accent_color_hex") ?: "5B5BD6",
            backgroundImagePath = c.stringOrEmpty("background_image_path"),
            isDark = c.bool("is_dark")
        )
    }
}

typealias ThemeRepository = ReadThemeRepository

// MARK: - AIConversationRepository

class AIConversationRepository(val dbHelper: LaPlaceDatabaseHelper) {

    fun observeAll(bookId: Long? = null): Flow<List<AIChatConversation>> =
        dbHelper.changeVersion.map { fetchAll(bookId) }

    suspend fun fetchAll(bookId: Long? = null): List<AIChatConversation> = dbHelper.withRead { db ->
        val cursor = if (bookId != null) {
            db.rawQuery(
                "SELECT * FROM tb_ai_conversations WHERE book_id = ? ORDER BY update_time DESC;",
                arrayOf(bookId.toString())
            )
        } else {
            db.rawQuery("SELECT * FROM tb_ai_conversations ORDER BY update_time DESC;", null)
        }
        val list = mutableListOf<AIChatConversation>()
        cursor.use { c ->
            while (c.moveToNext()) {
                val conv = mapConversationRow(c)
                list.add(conv)
            }
        }
        list.map { conv ->
            val msgs = db.rawQuery(
                "SELECT * FROM tb_ai_messages WHERE conversation_id = ? ORDER BY sequence_order ASC, timestamp ASC;",
                arrayOf(conv.id)
            ).use { mc ->
                buildList {
                    while (mc.moveToNext()) add(mapMessageRow(mc))
                }
            }
            conv.copy(messages = msgs)
        }
    }

    suspend fun fetch(id: String): AIChatConversation? = dbHelper.withRead { db ->
        val conv = db.rawQuery(
            "SELECT * FROM tb_ai_conversations WHERE id = ? LIMIT 1;",
            arrayOf(id)
        ).use { c ->
            if (c.moveToFirst()) mapConversationRow(c) else null
        } ?: return@withRead null

        val msgs = db.rawQuery(
            "SELECT * FROM tb_ai_messages WHERE conversation_id = ? ORDER BY sequence_order ASC, timestamp ASC;",
            arrayOf(id)
        ).use { mc ->
            buildList {
                while (mc.moveToNext()) add(mapMessageRow(mc))
            }
        }
        conv.copy(messages = msgs)
    }

    suspend fun fetchMessages(conversationId: String): List<AIChatMessage> = dbHelper.withRead { db ->
        db.rawQuery(
            "SELECT * FROM tb_ai_messages WHERE conversation_id = ? ORDER BY sequence_order ASC, timestamp ASC;",
            arrayOf(conversationId)
        ).use { mc ->
            buildList {
                while (mc.moveToNext()) add(mapMessageRow(mc))
            }
        }
    }

    suspend fun saveConversation(conversation: AIChatConversation) = dbHelper.withTransaction { db ->
        val exists = db.rawQuery(
            "SELECT 1 FROM tb_ai_conversations WHERE id = ? LIMIT 1;",
            arrayOf(conversation.id)
        ).use { it.moveToFirst() }

        val convValues = ContentValues().apply {
            put("title", conversation.title)
            if (conversation.bookId != null) put("book_id", conversation.bookId) else putNull("book_id")
            put("provider_id", conversation.providerId)
            put("model", conversation.model)
            put("update_time", Iso8601DateHelper.format(conversation.updateTime))
        }
        if (exists) {
            db.update("tb_ai_conversations", convValues, "id = ?", arrayOf(conversation.id))
        } else {
            convValues.put("id", conversation.id)
            convValues.put("create_time", Iso8601DateHelper.format(conversation.createTime))
            db.insertOrThrow("tb_ai_conversations", null, convValues)
        }

        db.delete("tb_ai_messages", "conversation_id = ?", arrayOf(conversation.id))
        conversation.messages.forEachIndexed { index, msg ->
            val stepsJson = runCatching { CoreJson.encodeToString(msg.toolCalls) }.getOrDefault("[]")
            val msgValues = ContentValues().apply {
                put("id", msg.id)
                put("conversation_id", conversation.id)
                put("role", msg.role.rawValue)
                put("content", msg.content)
                if (msg.reasoningContent != null) put("reasoning_content", msg.reasoningContent) else putNull("reasoning_content")
                put("tool_steps_json", stepsJson)
                put("timestamp", Iso8601DateHelper.format(msg.timestamp))
                put("sequence_order", index)
            }
            db.insertOrThrow("tb_ai_messages", null, msgValues)
        }
    }

    suspend fun appendMessage(message: AIChatMessage, conversationId: String) = dbHelper.withTransaction { db ->
        val maxOrder = db.rawQuery(
            "SELECT COALESCE(MAX(sequence_order), -1) FROM tb_ai_messages WHERE conversation_id = ?;",
            arrayOf(conversationId)
        ).use { c ->
            if (c.moveToFirst()) c.getInt(0) else -1
        }
        val stepsJson = runCatching { CoreJson.encodeToString(message.toolCalls) }.getOrDefault("[]")
        val msgValues = ContentValues().apply {
            put("id", message.id)
            put("conversation_id", conversationId)
            put("role", message.role.rawValue)
            put("content", message.content)
            if (message.reasoningContent != null) put("reasoning_content", message.reasoningContent) else putNull("reasoning_content")
            put("tool_steps_json", stepsJson)
            put("timestamp", Iso8601DateHelper.format(message.timestamp))
            put("sequence_order", maxOrder + 1)
        }
        db.insertWithOnConflict("tb_ai_messages", null, msgValues, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)

        val updateValues = ContentValues().apply {
            put("update_time", Iso8601DateHelper.nowString())
        }
        db.update("tb_ai_conversations", updateValues, "id = ?", arrayOf(conversationId))
    }

    suspend fun updateTitle(conversationId: String, title: String) = dbHelper.withWrite { db ->
        val values = ContentValues().apply {
            put("title", title)
            put("update_time", Iso8601DateHelper.nowString())
        }
        db.update("tb_ai_conversations", values, "id = ?", arrayOf(conversationId))
    }

    suspend fun delete(id: String) = dbHelper.withWrite { db ->
        db.delete("tb_ai_conversations", "id = ?", arrayOf(id))
    }

    suspend fun deleteAll() = dbHelper.withWrite { db ->
        db.delete("tb_ai_conversations", null, null)
    }

    companion object {
        internal fun mapConversationRow(c: Cursor): AIChatConversation {
            val now = System.currentTimeMillis()
            return AIChatConversation(
                id = c.stringOrNull("id") ?: UUID.randomUUID().toString(),
                title = c.stringOrNull("title") ?: "新对话",
                bookId = c.longOrNull("book_id"),
                providerId = c.stringOrEmpty("provider_id"),
                model = c.stringOrEmpty("model"),
                createTime = c.epochMillisOrNull("create_time") ?: now,
                updateTime = c.epochMillisOrNull("update_time") ?: now,
                messages = emptyList()
            )
        }

        internal fun mapMessageRow(c: Cursor): AIChatMessage {
            val stepsJson = c.stringOrNull("tool_steps_json") ?: "[]"
            val steps = runCatching { CoreJson.decodeFromString<List<AIToolCall>>(stepsJson) }
                .getOrDefault(emptyList())
            val now = System.currentTimeMillis()
            return AIChatMessage(
                id = c.stringOrNull("id") ?: UUID.randomUUID().toString(),
                conversationId = c.stringOrEmpty("conversation_id"),
                role = AIMessageRole.fromRawValue(c.stringOrNull("role") ?: "assistant"),
                content = c.stringOrEmpty("content"),
                reasoningContent = c.stringOrNull("reasoning_content"),
                toolCalls = steps,
                timestamp = c.epochMillisOrNull("timestamp") ?: now
            )
        }
    }
}

// MARK: - SyncStateRepository

class SyncStateRepository(val dbHelper: LaPlaceDatabaseHelper) {

    suspend fun getValue(key: String): String? = dbHelper.withRead { db ->
        db.rawQuery("SELECT value FROM tb_sync_state WHERE key = ? LIMIT 1;", arrayOf(key)).use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }

    suspend fun setValue(key: String, value: String) = dbHelper.withWrite(notify = false) { db ->
        val values = ContentValues().apply {
            put("key", key)
            put("value", value)
            put("update_time", Iso8601DateHelper.nowString())
        }
        db.insertWithOnConflict("tb_sync_state", null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_REPLACE)
    }

    suspend fun deleteKey(key: String) = dbHelper.withWrite(notify = false) { db ->
        db.delete("tb_sync_state", "key = ?", arrayOf(key))
    }

    suspend fun getAll(): Map<String, String> = dbHelper.withRead { db ->
        val result = mutableMapOf<String, String>()
        db.rawQuery("SELECT key, value FROM tb_sync_state;", null).use { c ->
            while (c.moveToNext()) {
                val k = c.stringOrNull("key") ?: continue
                result[k] = c.stringOrEmpty("value")
            }
        }
        result
    }
}
