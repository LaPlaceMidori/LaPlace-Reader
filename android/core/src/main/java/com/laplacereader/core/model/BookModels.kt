package com.laplacereader.core.model

import com.laplacereader.core.config.AppStoragePaths
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File

@OptIn(ExperimentalSerializationApi::class)
internal val CoreJson: Json = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
    explicitNulls = false
    coerceInputValues = true
}

@Serializable
enum class BookFormat(
    val rawValue: String,
    val displayName: String,
    val isFixedLayout: Boolean
) {
    @SerialName("epub")
    EPUB(rawValue = "epub", displayName = "EPUB", isFixedLayout = false),

    @SerialName("pdf")
    PDF(rawValue = "pdf", displayName = "PDF", isFixedLayout = true),

    @SerialName("txt")
    TXT(rawValue = "txt", displayName = "TXT", isFixedLayout = false),

    @SerialName("mobi")
    MOBI(rawValue = "mobi", displayName = "MOBI", isFixedLayout = false),

    @SerialName("azw3")
    AZW3(rawValue = "azw3", displayName = "AZW3", isFixedLayout = false),

    @SerialName("fb2")
    FB2(rawValue = "fb2", displayName = "FB2", isFixedLayout = false),

    @SerialName("cbz")
    CBZ(rawValue = "cbz", displayName = "CBZ", isFixedLayout = true);

    val fileExtension: String
        get() = rawValue

    companion object {
        val supportedExtensions: List<String> = listOf(
            "epub", "pdf", "txt", "fb2", "mobi", "azw3", "cbz"
        )

        fun fromRawValue(raw: String): BookFormat? {
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.rawValue == normalized }
        }

        fun fromExtension(ext: String): BookFormat? {
            val normalized = ext.trim().lowercase().trimStart('.')
            return when (normalized) {
                "epub" -> EPUB
                "pdf" -> PDF
                "txt", "text" -> TXT
                "fb2", "fbz" -> FB2
                "mobi", "prc" -> MOBI
                "azw3", "azw", "kf8" -> AZW3
                "cbz" -> CBZ
                else -> null
            }
        }

        fun fromFileName(fileName: String): BookFormat? {
            val lower = fileName.trim().lowercase()
            if (lower.endsWith(".fb2.zip")) {
                return FB2
            }
            val dotIndex = lower.lastIndexOf('.')
            if (dotIndex < 0 || dotIndex == lower.lastIndex) return null
            return fromExtension(lower.substring(dotIndex + 1))
        }
    }
}

@Serializable
enum class ReadingStatusFilter(val rawValue: String, val displayName: String) {
    @SerialName("all")
    ALL("all", "全部"),

    @SerialName("reading")
    READING("reading", "阅读中"),

    @SerialName("finished")
    FINISHED("finished", "已读完"),

    @SerialName("unread")
    UNREAD("unread", "未开始");

    companion object {
        fun fromRawValue(raw: String): ReadingStatusFilter =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: ALL
    }
}

@Serializable
enum class BookSortField(val rawValue: String, val displayName: String) {
    @SerialName("title")
    TITLE("title", "书名"),

    @SerialName("author")
    AUTHOR("author", "作者"),

    @SerialName("lastReadTime")
    LAST_READ_TIME("lastReadTime", "最近阅读"),

    @SerialName("readingPercentage")
    READING_PERCENTAGE("readingPercentage", "阅读进度"),

    @SerialName("createTime")
    CREATE_TIME("createTime", "导入时间"),

    @SerialName("rating")
    RATING("rating", "评分");

    companion object {
        fun fromRawValue(raw: String): BookSortField =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: LAST_READ_TIME
    }
}

@Serializable
enum class SortOrder(val rawValue: String, val displayName: String) {
    @SerialName("ascending")
    ASCENDING("ascending", "升序"),

    @SerialName("descending")
    DESCENDING("descending", "降序");

    companion object {
        fun fromRawValue(raw: String): SortOrder =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: DESCENDING
    }
}

/**
 * Unified, format-agnostic reading location anchor across EPUB, PDF, TXT, FB2, MOBI, AZW3, and CBZ.
 * Wire-format matches macOS LaPlace Reader (`BookLocation`) so WebDAV sync is seamless.
 */
@Serializable
data class BookLocation(
    val chapterIndex: Int = 0,
    val characterOffset: Int = 0,
    val endCharacterOffset: Int? = null,
    val pageIndex: Int? = null,
    val cfiFallback: String? = null
) {
    val safeChapterIndex: Int
        get() = chapterIndex.coerceAtLeast(0)

    val safeCharacterOffset: Int
        get() = characterOffset.coerceAtLeast(0)

    fun normalized(): BookLocation = copy(
        chapterIndex = chapterIndex.coerceAtLeast(0),
        characterOffset = characterOffset.coerceAtLeast(0)
    )

    fun encodedString(): String {
        val norm = normalized()
        return runCatching { CoreJson.encodeToString(norm) }
            .getOrElse { """{"chapterIndex":${norm.chapterIndex},"characterOffset":${norm.characterOffset}}""" }
    }

    companion object {
        fun decode(raw: String): BookLocation? {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return null

            if (trimmed.startsWith("{")) {
                runCatching { CoreJson.decodeFromString<BookLocation>(trimmed) }
                    .getOrNull()
                    ?.let { return it.normalized() }
            }

            // Support compact "chapter:offset" or "chapter:start-end" syntax
            val parts = trimmed.split(":")
            if (parts.size == 2) {
                val ch = parts[0].toIntOrNull()
                if (ch != null) {
                    val rangeParts = parts[1].split("-")
                    if (rangeParts.size == 2) {
                        val s = rangeParts[0].toIntOrNull()
                        val e = rangeParts[1].toIntOrNull()
                        if (s != null && e != null) {
                            return BookLocation(
                                chapterIndex = ch.coerceAtLeast(0),
                                characterOffset = s.coerceAtLeast(0),
                                endCharacterOffset = e.coerceAtLeast(0)
                            )
                        }
                    }
                    val offset = parts[1].toIntOrNull()
                    if (offset != null) {
                        return BookLocation(
                            chapterIndex = ch.coerceAtLeast(0),
                            characterOffset = offset.coerceAtLeast(0)
                        )
                    }
                }
            }

            // Support raw page index string
            trimmed.toIntOrNull()?.let { page ->
                val safePage = page.coerceAtLeast(0)
                return BookLocation(
                    chapterIndex = safePage,
                    characterOffset = 0,
                    pageIndex = safePage
                )
            }

            // Preserve legacy EPUB CFI or custom locator string
            return BookLocation(
                chapterIndex = 0,
                characterOffset = 0,
                pageIndex = null,
                cfiFallback = trimmed
            )
        }
    }
}

@Serializable
data class Book(
    val id: Long = 0L,
    val title: String,
    val author: String = "",
    val description: String = "",
    val filePath: String,
    val coverPath: String = "",
    val format: BookFormat = BookFormat.EPUB,
    val lastReadPosition: String = "",
    val readingPercentage: Double = 0.0,
    val rating: Double = 0.0,
    val groupId: Long = 0L,
    val fileMd5: String? = null,
    val fileSize: Long = 0L,
    val isDeleted: Boolean = false,
    val createTime: Long = System.currentTimeMillis(),
    val updateTime: Long = System.currentTimeMillis(),
    val lastReadTime: Long? = null
) {
    val clampedReadingPercentage: Double
        get() = readingPercentage.coerceIn(0.0, 1.0)

    val clampedRating: Double
        get() = rating.coerceIn(0.0, 5.0)

    val isFinished: Boolean
        get() = clampedReadingPercentage >= 0.99

    val isUnread: Boolean
        get() = clampedReadingPercentage <= 0.001 && lastReadTime == null

    val isReading: Boolean
        get() = !isFinished && !isUnread

    val decodedLocation: BookLocation?
        get() = BookLocation.decode(lastReadPosition)

    fun resolvedFile(storage: AppStoragePaths): File {
        if (filePath.startsWith("/")) {
            return File(filePath)
        }
        val cleaned = filePath.removePrefix("file/")
        return File(storage.filesDirectory, cleaned)
    }

    fun resolvedCoverFile(storage: AppStoragePaths): File? {
        if (coverPath.isBlank()) return null
        if (coverPath.startsWith("/")) {
            return File(coverPath)
        }
        val cleaned = coverPath.removePrefix("cover/")
        return File(storage.coversDirectory, cleaned)
    }
}

@Serializable
data class BookGroup(
    val id: Long = 0L,
    val name: String,
    val parentId: Long? = 0L,
    val isDeleted: Boolean = false,
    val createTime: Long = System.currentTimeMillis(),
    val updateTime: Long = System.currentTimeMillis()
)

@Serializable
data class BookTag(
    val id: Long = 0L,
    val name: String,
    val colorRGB: Int = 0x4A90E2
) {
    val sanitizedColorRGB: Int
        get() = colorRGB and 0x00FFFFFF

    val colorHex: String
        get() = String.format("#%06X", sanitizedColorRGB)

    companion object {
        fun rgbFromHex(hex: String): Int? {
            val trimmed = hex.trim()
                .removePrefix("#")
                .removePrefix("0x")
                .removePrefix("0X")
            val parsed = trimmed.toIntOrNull(16) ?: return null
            return parsed and 0x00FFFFFF
        }
    }
}

@Serializable
data class BookTagRelation(
    val bookId: Long,
    val tagId: Long
)

data class BookMetadata(
    val title: String,
    val author: String = "",
    val description: String = "",
    val language: String? = null,
    val format: BookFormat,
    val coverImageBytes: ByteArray? = null
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is BookMetadata) return false
        if (title != other.title) return false
        if (author != other.author) return false
        if (description != other.description) return false
        if (language != other.language) return false
        if (format != other.format) return false
        if (coverImageBytes != null) {
            if (other.coverImageBytes == null) return false
            if (!coverImageBytes.contentEquals(other.coverImageBytes)) return false
        } else if (other.coverImageBytes != null) return false
        return true
    }

    override fun hashCode(): Int {
        var result = title.hashCode()
        result = 31 * result + author.hashCode()
        result = 31 * result + description.hashCode()
        result = 31 * result + (language?.hashCode() ?: 0)
        result = 31 * result + format.hashCode()
        result = 31 * result + (coverImageBytes?.contentHashCode() ?: 0)
        return result
    }
}
