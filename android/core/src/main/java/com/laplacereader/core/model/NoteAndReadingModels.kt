package com.laplacereader.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Serializable
enum class NoteType(val rawValue: String, val displayName: String) {
    @SerialName("highlight")
    HIGHLIGHT("highlight", "高亮"),

    @SerialName("underline")
    UNDERLINE("underline", "下划线"),

    @SerialName("wave")
    WAVE("wave", "波浪线"),

    @SerialName("bookmark")
    BOOKMARK("bookmark", "书签");

    companion object {
        fun from(raw: String): NoteType {
            val normalized = raw.trim().lowercase()
            return entries.firstOrNull { it.rawValue == normalized } ?: HIGHLIGHT
        }
    }
}

typealias BookNoteType = NoteType

@Serializable
data class BookNote(
    val id: Long = 0L,
    val bookId: Long,
    val content: String,
    val location: String,
    val chapter: String = "",
    val type: NoteType = NoteType.HIGHLIGHT,
    val colorHex: String = "FFD54F",
    val readerNote: String? = null,
    val createTime: Long = System.currentTimeMillis(),
    val updateTime: Long = System.currentTimeMillis()
) {
    val normalizedColorHex: String
        get() = normalizeColorHex(colorHex, type)

    companion object {
        val defaultColors: List<String> = listOf(
            "FFD54F", // 琥珀黄
            "81C784", // 柔和绿
            "64B5F6", // 天空蓝
            "E57373", // 珊瑚红
            "BA68C8"  // 薰衣草紫
        )

        fun normalizeColorHex(raw: String, type: NoteType = NoteType.HIGHLIGHT): String {
            val trimmed = raw.trim()
            if (type == NoteType.BOOKMARK && trimmed.toDoubleOrNull() != null) {
                return trimmed
            }
            val cleaned = trimmed.removePrefix("#")
            if (cleaned.length == 8) {
                return cleaned.takeLast(6).uppercase()
            }
            return if (cleaned.isEmpty()) "FFD54F" else cleaned.uppercase()
        }
    }
}

@Serializable
data class ReadingTimeRecord(
    val id: Long = 0L,
    val bookId: Long,
    val dateString: String,
    val seconds: Int
) {
    val safeSeconds: Int
        get() = seconds.coerceAtLeast(0)

    companion object {
        private val dateFormatter: DateTimeFormatter = DateTimeFormatter.ISO_LOCAL_DATE

        fun dateStringFor(
            epochMillis: Long = System.currentTimeMillis(),
            zoneId: ZoneId = ZoneId.systemDefault()
        ): String {
            val localDate = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
            return localDate.format(dateFormatter)
        }

        fun parseLocalDate(dateString: String): LocalDate? {
            return runCatching { LocalDate.parse(dateString.trim(), dateFormatter) }.getOrNull()
        }

        fun parseDateToEpochMillis(
            dateString: String,
            zoneId: ZoneId = ZoneId.systemDefault()
        ): Long? {
            return parseLocalDate(dateString)
                ?.atStartOfDay(zoneId)
                ?.toInstant()
                ?.toEpochMilli()
        }
    }
}

typealias ReadingTime = ReadingTimeRecord

@Serializable
enum class NotesSortField(val rawValue: String, val displayName: String) {
    @SerialName("createTime")
    CREATE_TIME("createTime", "创建时间"),

    @SerialName("updateTime")
    UPDATE_TIME("updateTime", "更新时间"),

    @SerialName("location")
    LOCATION("location", "书中位置");

    companion object {
        fun fromRawValue(raw: String): NotesSortField =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: CREATE_TIME
    }
}

@Serializable
enum class NotesExportFormat(val rawValue: String, val displayName: String) {
    @SerialName("copy")
    COPY("copy", "复制文本"),

    @SerialName("markdown")
    MARKDOWN("markdown", "Markdown"),

    @SerialName("txt")
    TXT("txt", "纯文本 (TXT)"),

    @SerialName("csv")
    CSV("csv", "表格 (CSV)"),

    @SerialName("json")
    JSON("json", "JSON");

    companion object {
        fun fromRawValue(raw: String): NotesExportFormat =
            entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: MARKDOWN
    }
}
