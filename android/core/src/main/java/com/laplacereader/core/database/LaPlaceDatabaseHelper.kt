package com.laplacereader.core.database

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.model.Iso8601DateHelper
import com.laplacereader.core.model.ReadTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

sealed class DatabaseException(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class IntegrityCheckFailed(details: String) : DatabaseException("SQLite 完整性校验失败：$details")
    class InvalidDatabaseFile(reason: String) : DatabaseException("无效的 SQLite 数据库文件：$reason")
    class OperationFailed(reason: String, cause: Throwable? = null) : DatabaseException(reason, cause)
}

/**
 * Native Android SQLiteOpenHelper implementing LaPlace Reader's normalized SQLite v1 schema
 * with 100% table, column, and index parity with macOS `DatabaseManager.swift` for cross-platform WebDAV sync.
 */
class LaPlaceDatabaseHelper(
    context: Context,
    val databasePath: String = AppStoragePaths.fromContext(context).also { it.ensureDirectoriesExist() }.databaseFile.absolutePath
) : SQLiteOpenHelper(
    context.applicationContext ?: context,
    ensureParentDir(databasePath),
    null,
    SCHEMA_VERSION
) {
    private val ioMutex = Mutex()
    private val changeVersionCounter = AtomicLong(0L)
    private val _changeVersion = MutableStateFlow(0L)
    val changeVersion: StateFlow<Long> = _changeVersion.asStateFlow()

    private val userMutationCounter = AtomicLong(0L)
    private val _userMutationVersion = MutableStateFlow(0L)
    val userMutationVersion: StateFlow<Long> = _userMutationVersion.asStateFlow()
    private val userMutationListeners = ConcurrentHashMap<String, () -> Unit>()

    val databaseFile: File
        get() = File(databasePath)

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.enableWriteAheadLogging()
        db.setForeignKeyConstraintsEnabled(true)
        db.rawQuery("PRAGMA synchronous = NORMAL;", null).close()
        db.rawQuery("PRAGMA busy_timeout = 5000;", null).close()
    }

    override fun onCreate(db: SQLiteDatabase) {
        createSchemaV1(db)
        ensureSeedData(db)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 1) {
            createSchemaV1(db)
        }
        ensureSeedData(db)
    }

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        if (!db.isReadOnly) {
            // Read-check first so opening an existing DB performs ZERO writes and never dirties WAL/mtime.
            if (!tableExists(db, "tb_sync_state")) {
                db.execSQL(CREATE_SYNC_STATE_TABLE_SQL)
            }
            ensureSeedData(db)
        }
    }

    fun notifyChanged() {
        _changeVersion.value = changeVersionCounter.incrementAndGet()
    }

    fun registerUserMutationListener(key: String, listener: () -> Unit) {
        userMutationListeners[key] = listener
    }

    fun unregisterUserMutationListener(key: String) {
        userMutationListeners.remove(key)
    }

    fun recordUserMutation() {
        _userMutationVersion.value = userMutationCounter.incrementAndGet()
        userMutationListeners.values.forEach { listener ->
            runCatching { listener() }
        }
    }

    suspend fun <T> withRead(block: (SQLiteDatabase) -> T): T = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            block(readableDatabase)
        }
    }

    suspend fun <T> withWrite(
        notify: Boolean = true,
        recordUserMutation: Boolean = notify,
        block: (SQLiteDatabase) -> T
    ): T = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val result = block(writableDatabase)
            if (recordUserMutation) {
                recordUserMutation()
            }
            if (notify) {
                notifyChanged()
            }
            result
        }
    }

    suspend fun <T> withTransaction(
        notify: Boolean = true,
        recordUserMutation: Boolean = notify,
        block: (SQLiteDatabase) -> T
    ): T = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val db = writableDatabase
            var committed = false
            db.beginTransactionNonExclusive()
            try {
                val result = block(db)
                db.setTransactionSuccessful()
                committed = true
                result
            } finally {
                db.endTransaction()
                if (committed) {
                    if (recordUserMutation) {
                        recordUserMutation()
                    }
                    if (notify) {
                        notifyChanged()
                    }
                }
            }
        }
    }

    suspend fun checkpointWal() = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE);", null).use { cursor ->
                cursor.moveToFirst()
            }
        }
    }

    /**
     * Creates a transactionally consistent standalone SQLite snapshot suitable for cloud upload or local backup.
     * Patches header bytes 18-19 to Legacy journal mode (1) so standalone snapshots open cleanly without `-wal`.
     */
    suspend fun prepareConsistentSnapshot(destinationFile: File) = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            destinationFile.parentFile?.mkdirs()
            if (destinationFile.exists()) {
                destinationFile.delete()
            }
            val db = writableDatabase
            val escaped = destinationFile.absolutePath.replace("'", "''")
            val vacuumSucceeded = runCatching {
                db.execSQL("VACUUM INTO '$escaped';")
                destinationFile.exists() && destinationFile.length() >= 1024L
            }.getOrDefault(false)

            if (!vacuumSucceeded) {
                if (destinationFile.exists()) {
                    destinationFile.delete()
                }
                db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE);", null).use { it.moveToFirst() }
                databaseFile.copyTo(destinationFile, overwrite = true)
            }

            patchHeaderToLegacyJournalMode(destinationFile)
        }
    }

    suspend fun backupDatabase(backupDirectory: File, maxBackups: Int = 5): File {
        backupDirectory.mkdirs()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).format(Date())
        val backupFile = File(backupDirectory, "laplace_backup_$stamp.db")
        prepareConsistentSnapshot(backupFile)

        val existing = backupDirectory.listFiles { f -> f.isFile && f.extension.equals("db", ignoreCase = true) }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        if (existing.size > maxBackups) {
            existing.drop(maxBackups).forEach { runCatching { it.delete() } }
        }
        return backupFile
    }

    /**
     * Safely replaces the active database file with a verified snapshot, keeping rollback backup on failure.
     */
    suspend fun atomicReplaceDatabase(verifiedFile: File, backupDirectory: File? = null) = withContext(Dispatchers.IO) {
        integrityCheck(verifiedFile)

        var backupFile: File? = null
        if (databaseFile.exists() && backupDirectory != null) {
            backupFile = runCatching { backupDatabase(backupDirectory) }.getOrNull()
        }

        ioMutex.withLock {
            runCatching {
                writableDatabase.rawQuery("PRAGMA wal_checkpoint(TRUNCATE);", null).use { it.moveToFirst() }
            }
            close()
            cleanupWalFiles()

            val parent = databaseFile.parentFile ?: throw DatabaseException.OperationFailed("无法定位数据库目录")
            parent.mkdirs()
            val staging = File(parent, ".staging_${UUID.randomUUID()}.db")
            verifiedFile.copyTo(staging, overwrite = true)

            try {
                if (databaseFile.exists() && !databaseFile.delete()) {
                    throw DatabaseException.OperationFailed("无法删除旧数据库文件")
                }
                if (!staging.renameTo(databaseFile)) {
                    staging.copyTo(databaseFile, overwrite = true)
                    staging.delete()
                }
                cleanupWalFiles()
                // Force reopen & validate schema seed
                writableDatabase
                notifyChanged()
            } catch (e: Throwable) {
                runCatching { staging.delete() }
                if (backupFile != null && backupFile.exists()) {
                    cleanupWalFiles()
                    runCatching {
                        backupFile.copyTo(databaseFile, overwrite = true)
                        writableDatabase
                    }
                }
                throw DatabaseException.OperationFailed("替换数据库失败：${e.message}", e)
            }
        }
    }

    fun cleanupWalFiles() {
        listOf("-wal", "-shm", "-journal").forEach { suffix ->
            val aux = File(databasePath + suffix)
            if (aux.exists()) {
                runCatching { aux.delete() }
            }
        }
    }

    fun latestModificationTime(): Long {
        var latest = 0L
        listOf(databaseFile, File("$databasePath-wal")).forEach { f ->
            if (f.exists()) {
                latest = maxOf(latest, f.lastModified())
            }
        }
        return latest
    }

    private fun createSchemaV1(db: SQLiteDatabase) {
        SCHEMA_V1_STATEMENTS.forEach { sql ->
            db.execSQL(sql)
        }
    }

    private fun tableExists(db: SQLiteDatabase, tableName: String): Boolean {
        return db.rawQuery(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ? LIMIT 1;",
            arrayOf(tableName)
        ).use { it.moveToFirst() }
    }

    private fun ensureSeedData(db: SQLiteDatabase) {
        val hasRootGroup = db.rawQuery(
            "SELECT 1 FROM tb_groups WHERE id = 0 LIMIT 1;",
            null
        ).use { it.moveToFirst() }
        if (!hasRootGroup) {
            val now = Iso8601DateHelper.nowString()
            db.execSQL(
                """
                INSERT OR IGNORE INTO tb_groups (id, name, parent_id, is_deleted, create_time, update_time)
                VALUES (0, 'Root', NULL, 0, ?, ?);
                """.trimIndent(),
                arrayOf(now, now)
            )
        }

        val themeCount = db.rawQuery("SELECT COUNT(*) FROM tb_themes;", null).use { c ->
            if (c.moveToFirst()) c.getInt(0) else 0
        }
        if (themeCount == 0) {
            for (theme in ReadTheme.defaultThemes) {
                val values = ContentValues().apply {
                    put("name", theme.name)
                    put("background_color_hex", theme.cleanBackgroundColorHex)
                    put("text_color_hex", theme.cleanTextColorHex)
                    put("accent_color_hex", theme.cleanAccentColorHex)
                    put("background_image_path", theme.backgroundImagePath)
                    put("is_dark", if (theme.isDark) 1 else 0)
                }
                db.insert("tb_themes", null, values)
            }
        }
    }

    companion object {
        const val SCHEMA_VERSION = 1

        private const val CREATE_SYNC_STATE_TABLE_SQL = """
            CREATE TABLE IF NOT EXISTS tb_sync_state (
                key TEXT PRIMARY KEY,
                value TEXT NOT NULL,
                update_time TEXT NOT NULL
            );
        """

        private val SCHEMA_V1_STATEMENTS: List<String> = listOf(
            """
            CREATE TABLE IF NOT EXISTS tb_groups (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                parent_id INTEGER REFERENCES tb_groups(id) ON DELETE SET NULL,
                is_deleted INTEGER NOT NULL DEFAULT 0,
                create_time TEXT NOT NULL,
                update_time TEXT NOT NULL
            );
            """.trimIndent(),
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
            """.trimIndent(),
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
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS tb_reading_time (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                book_id INTEGER NOT NULL REFERENCES tb_books(id) ON DELETE CASCADE,
                date_string TEXT NOT NULL,
                seconds INTEGER NOT NULL DEFAULT 0,
                UNIQUE(book_id, date_string)
            );
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS tb_tags (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL COLLATE NOCASE UNIQUE,
                color_rgb INTEGER NOT NULL DEFAULT 4886754
            );
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS tb_book_tags (
                book_id INTEGER NOT NULL REFERENCES tb_books(id) ON DELETE CASCADE,
                tag_id INTEGER NOT NULL REFERENCES tb_tags(id) ON DELETE CASCADE,
                PRIMARY KEY (book_id, tag_id)
            );
            """.trimIndent(),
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
            """.trimIndent(),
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
            """.trimIndent(),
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
            """.trimIndent(),
            CREATE_SYNC_STATE_TABLE_SQL.trimIndent(),
            // 12 Secondary Indexes matching macOS DatabaseManager.swift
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
        )

        private fun ensureParentDir(path: String): String {
            File(path).parentFile?.mkdirs()
            return path
        }

        /**
         * Patches SQLite header offsets 18 and 19 from WAL (2) to Legacy (1) so standalone snapshots
         * open cleanly across macOS and Android without requiring `-wal`.
         */
        fun patchHeaderToLegacyJournalMode(file: File) {
            if (!file.exists() || file.length() < 20L) return
            RandomAccessFile(file, "rw").use { raf ->
                val header = ByteArray(20)
                if (raf.read(header) >= 20 && (header[18].toInt() == 2 || header[19].toInt() == 2)) {
                    raf.seek(18L)
                    raf.write(byteArrayOf(1, 1))
                    raf.fd.sync()
                }
            }
        }

        /**
         * Verifies that a SQLite file is non-empty, passes `PRAGMA integrity_check`, and contains core schema tables.
         */
        fun integrityCheck(file: File): Boolean {
            if (!file.exists()) {
                throw DatabaseException.InvalidDatabaseFile("文件不存在：${file.absolutePath}")
            }
            if (file.length() < 1024L) {
                throw DatabaseException.InvalidDatabaseFile("文件过小（${file.length()} 字节）")
            }

            val db = runCatching {
                SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY)
            }.getOrElse { e ->
                throw DatabaseException.InvalidDatabaseFile("无法打开数据库文件：${e.message}")
            }

            db.use { opened ->
                val status = opened.rawQuery("PRAGMA integrity_check;", null).use { c ->
                    if (c.moveToFirst()) c.getString(0)?.lowercase() else null
                }
                if (status != "ok") {
                    throw DatabaseException.IntegrityCheckFailed(status ?: "空结果")
                }

                val tables = mutableSetOf<String>()
                opened.rawQuery("SELECT name FROM sqlite_master WHERE type = 'table';", null).use { c ->
                    while (c.moveToNext()) {
                        c.getString(0)?.let { tables.add(it) }
                    }
                }
                val required = setOf("tb_books", "tb_notes", "tb_reading_time", "tb_groups")
                val missing = required - tables
                if (missing.isNotEmpty()) {
                    throw DatabaseException.InvalidDatabaseFile("缺少必需的数据表：${missing.sorted().joinToString(", ")}")
                }
            }
            return true
        }

        fun inspectNonDeletedBookCount(file: File): Int {
            if (!file.exists()) return 0
            return SQLiteDatabase.openDatabase(file.absolutePath, null, SQLiteDatabase.OPEN_READONLY).use { db ->
                db.rawQuery("SELECT COUNT(*) FROM tb_books WHERE is_deleted = 0;", null).use { c ->
                    if (c.moveToFirst()) c.getInt(0) else 0
                }
            }
        }
    }
}
