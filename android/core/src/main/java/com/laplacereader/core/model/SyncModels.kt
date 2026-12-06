package com.laplacereader.core.model

import com.laplacereader.core.security.SecretStore
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder
import java.time.temporal.ChronoField

@Serializable
enum class SyncProtocol(val rawValue: String, val displayName: String) {
    @SerialName("webdav")
    WEBDAV("webdav", "WebDAV");

    companion object {
        fun fromRawValue(raw: String): SyncProtocol =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: WEBDAV
    }
}

@Serializable
enum class SyncDirection(val rawValue: String, val displayName: String) {
    @SerialName("both")
    BOTH("both", "双向同步"),

    @SerialName("upload")
    UPLOAD("upload", "仅上传"),

    @SerialName("download")
    DOWNLOAD("download", "仅下载");

    companion object {
        fun fromRawValue(raw: String): SyncDirection =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: BOTH
    }
}

@Serializable
enum class SyncTrigger(val rawValue: String, val displayName: String) {
    @SerialName("manual")
    MANUAL("manual", "手动"),

    @SerialName("auto")
    AUTO("auto", "自动"),

    @SerialName("launch")
    LAUNCH("launch", "启动时"),

    @SerialName("background")
    BACKGROUND("background", "后台");

    companion object {
        fun fromRawValue(raw: String): SyncTrigger =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: MANUAL
    }
}

@Serializable
enum class BookSyncStatus(val rawValue: String, val displayName: String) {
    @SerialName("localOnly")
    LOCAL_ONLY("localOnly", "仅本地"),

    @SerialName("remoteOnly")
    REMOTE_ONLY("remoteOnly", "仅云端"),

    @SerialName("both")
    BOTH("both", "已同步"),

    @SerialName("nonExistent")
    NON_EXISTENT("nonExistent", "文件缺失"),

    @SerialName("downloading")
    DOWNLOADING("downloading", "下载中"),

    @SerialName("uploading")
    UPLOADING("uploading", "上传中");

    companion object {
        fun fromRawValue(raw: String): BookSyncStatus =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: LOCAL_ONLY
    }
}

@Serializable
enum class SyncStatus(val rawValue: String, val displayName: String) {
    @SerialName("idle")
    IDLE("idle", "空闲"),

    @SerialName("connecting")
    CONNECTING("connecting", "正在连接"),

    @SerialName("syncingDatabase")
    SYNCING_DATABASE("syncingDatabase", "正在同步数据库"),

    @SerialName("syncingFiles")
    SYNCING_FILES("syncingFiles", "正在同步文件"),

    @SerialName("conflict")
    CONFLICT("conflict", "同步冲突"),

    @SerialName("completed")
    COMPLETED("completed", "同步完成"),

    @SerialName("failed")
    FAILED("failed", "同步失败");

    companion object {
        fun fromRawValue(raw: String): SyncStatus =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: IDLE
    }
}

typealias SyncPhase = SyncStatus

@Serializable
enum class SyncConflictChoice(val rawValue: String, val displayName: String) {
    @SerialName("useLocal")
    USE_LOCAL("useLocal", "以本地为准"),

    @SerialName("useRemote")
    USE_REMOTE("useRemote", "以云端为准"),

    @SerialName("mergeBoth")
    MERGE_BOTH("mergeBoth", "智能合并"),

    @SerialName("cancel")
    CANCEL("cancel", "取消同步");

    companion object {
        fun fromRawValue(raw: String): SyncConflictChoice =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: CANCEL
    }
}

@Serializable
data class WebDAVConfig(
    val url: String = "",
    val username: String = "",
    val passwordKeyRef: String = "sync.webdav.password",
    val enabled: Boolean = false,
    val remoteBasePath: String = "anx"
) {
    fun resolvedPassword(secretStore: SecretStore): String? =
        runCatching { secretStore.getString(passwordKeyRef) }.getOrNull()
}

@Serializable
data class SyncSummary(
    val status: SyncStatus = SyncStatus.IDLE,
    val isSyncing: Boolean = false,
    val message: String = "",
    val progress: Double = 0.0,
    val completedFiles: Int = 0,
    val totalFiles: Int = 0,
    val uploadedFiles: Int = 0,
    val downloadedFiles: Int = 0,
    val lastSyncTime: Long? = null,
    val errorMessage: String? = null,
    val localBookCount: Int = 0,
    val remoteBookCount: Int = 0
) {
    val clampedProgress: Double
        get() = progress.coerceIn(0.0, 1.0)
}

typealias SyncStateSnapshot = SyncSummary

@Serializable
data class RemoteFileInfo(
    val path: String,
    val name: String,
    val isDirectory: Boolean = false,
    val size: Long = 0L,
    val modifiedTime: Long? = null,
    val etag: String? = null
)

@Serializable
enum class NotesJSONMatchKind(val rawValue: String) {
    @SerialName("exactMd5")
    EXACT_MD5("exactMd5"),

    @SerialName("fuzzyTitleAuthor")
    FUZZY_TITLE_AUTHOR("fuzzyTitleAuthor"),

    @SerialName("none")
    NONE("none")
}

@Serializable
data class NotesJSONBookFingerprint(
    val fileMd5: String? = null,
    val title: String,
    val author: String = "",
    val fileSize: Long? = null,
    val fileName: String? = null
) {
    fun matchAgainst(target: Book): NotesJSONMatchKind {
        val fpMd5 = fileMd5?.trim().orEmpty()
        val targetMd5 = target.fileMd5?.trim().orEmpty()
        if (fpMd5.isNotEmpty() && targetMd5.isNotEmpty() && fpMd5.equals(targetMd5, ignoreCase = true)) {
            return NotesJSONMatchKind.EXACT_MD5
        }
        val fpTitle = title.trim().lowercase()
        val fpAuthor = author.trim().lowercase()
        val targetTitle = target.title.trim().lowercase()
        val targetAuthor = target.author.trim().lowercase()
        if (fpTitle.isNotEmpty() && targetTitle.isNotEmpty() && fpTitle == targetTitle && fpAuthor == targetAuthor) {
            return NotesJSONMatchKind.FUZZY_TITLE_AUTHOR
        }
        return NotesJSONMatchKind.NONE
    }

    companion object {
        fun fromBook(book: Book): NotesJSONBookFingerprint = NotesJSONBookFingerprint(
            fileMd5 = book.fileMd5,
            title = book.title,
            author = book.author,
            fileSize = book.fileSize.takeIf { it > 0 },
            fileName = book.filePath.takeIf { it.isNotBlank() }?.let { File(it).name }
        )
    }
}

@Serializable
data class NotesJSONItem(
    val cfi: String,
    val chapter: String = "",
    val type: String = "highlight",
    val color: String = "FFD54F",
    val content: String,
    val readerNote: String? = null,
    val createTime: String? = null,
    val updateTime: String
) {
    fun toBookNote(bookId: Long): BookNote {
        val noteType = NoteType.from(type)
        val created = createTime?.let { Iso8601DateHelper.parseEpochMillis(it) } ?: System.currentTimeMillis()
        val updated = Iso8601DateHelper.parseEpochMillis(updateTime) ?: created
        return BookNote(
            id = 0L,
            bookId = bookId,
            content = content,
            location = cfi,
            chapter = chapter,
            type = noteType,
            colorHex = color,
            readerNote = readerNote,
            createTime = created,
            updateTime = updated
        )
    }

    companion object {
        fun fromNote(note: BookNote): NotesJSONItem = NotesJSONItem(
            cfi = note.location,
            chapter = note.chapter,
            type = note.type.rawValue,
            color = note.normalizedColorHex,
            content = note.content,
            readerNote = note.readerNote,
            createTime = Iso8601DateHelper.format(note.createTime),
            updateTime = Iso8601DateHelper.format(note.updateTime)
        )
    }
}

@Serializable
data class NotesJSONPayload(
    val version: Int = 1,
    val book: NotesJSONBookFingerprint,
    val notes: List<NotesJSONItem>
) {
    fun encodePrettyJson(): String = prettyJson.encodeToString(this)

    companion object {
        private val prettyJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }

        fun build(book: Book, notes: List<BookNote>): NotesJSONPayload = NotesJSONPayload(
            version = 1,
            book = NotesJSONBookFingerprint.fromBook(book),
            notes = notes.map { NotesJSONItem.fromNote(it) }
        )

        fun decode(rawJson: String): NotesJSONPayload = prettyJson.decodeFromString(rawJson)

        /**
         * Guard against overwriting a remote cloud database with an empty local library.
         */
        fun shouldRejectEmptyLibraryUpload(
            nonDeletedBookCount: Int,
            direction: SyncDirection
        ): Boolean {
            if (direction != SyncDirection.UPLOAD && direction != SyncDirection.BOTH) return false
            return nonDeletedBookCount <= 0
        }
    }
}

/**
 * Cross-platform ISO-8601 timestamp helper matching macOS `ISO8601DateHelper` and legacy Anx/SQLite strings.
 */
object Iso8601DateHelper {
    private val utcMillisFormatter: DateTimeFormatter = DateTimeFormatterBuilder()
        .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
        .appendFraction(ChronoField.MILLI_OF_SECOND, 3, 3, true)
        .appendLiteral('Z')
        .toFormatter()
        .withZone(ZoneOffset.UTC)

    private val fallbackLocalFormatters: List<DateTimeFormatter> = listOf(
        DateTimeFormatterBuilder()
            .appendPattern("yyyy-MM-dd'T'HH:mm:ss")
            .optionalStart()
            .appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
            .optionalEnd()
            .toFormatter(),
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    )

    fun format(epochMillis: Long): String =
        utcMillisFormatter.format(Instant.ofEpochMilli(epochMillis))

    fun nowString(): String = format(System.currentTimeMillis())

    fun parseEpochMillis(raw: String?): Long? {
        val trimmed = raw?.trim()
        if (trimmed.isNullOrEmpty()) return null

        runCatching { return Instant.parse(trimmed).toEpochMilli() }
        runCatching { return OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }

        for (formatter in fallbackLocalFormatters) {
            runCatching {
                val ldt = LocalDateTime.parse(trimmed, formatter)
                return ldt.toInstant(ZoneOffset.UTC).toEpochMilli()
            }
        }
        return null
    }
}
