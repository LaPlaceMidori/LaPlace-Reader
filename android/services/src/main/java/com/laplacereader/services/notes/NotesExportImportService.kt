package com.laplacereader.services.notes

import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.Iso8601DateHelper
import com.laplacereader.core.model.NotesExportFormat
import com.laplacereader.core.model.NotesJSONMatchKind
import com.laplacereader.core.model.NotesJSONPayload
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets

/**
 * 笔记导出结果载体。
 */
data class NotesExportOutput(
    val format: NotesExportFormat,
    val data: ByteArray,
    val text: String,
    val suggestedFilename: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NotesExportOutput) return false
        return format == other.format &&
            data.contentEquals(other.data) &&
            text == other.text &&
            suggestedFilename == other.suggestedFilename
    }

    override fun hashCode(): Int {
        var result = format.hashCode()
        result = 31 * result + data.contentHashCode()
        result = 31 * result + text.hashCode()
        result = 31 * result + suggestedFilename.hashCode()
        return result
    }
}

/**
 * 笔记 JSON 导入前指纹预检结果。
 */
data class NotesImportInspection(
    val payload: NotesJSONPayload,
    val matchKind: NotesJSONMatchKind,
    val noteCount: Int
)

/**
 * 笔记 JSON 导入执行统计摘要。
 */
data class NotesImportSummary(
    val matchKind: NotesJSONMatchKind,
    val importedCount: Int,
    val updatedCount: Int,
    val skippedOlderCount: Int
)

/**
 * 全书库多本书籍笔记 JSON 导出载体。
 */
@Serializable
data class LibraryNotesJSONPayload(
    val version: Int = 1,
    val exportedAt: String = Iso8601DateHelper.nowString(),
    val books: List<NotesJSONPayload>
)

/**
 * 笔记导入/导出错误（纯简体中文用户提示）。
 */
sealed class NotesTransferError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class InvalidJson(val detail: String, cause: Throwable? = null) :
        NotesTransferError("无效的笔记 JSON 文件：$detail", cause)

    class FingerprintMismatch(val expectedTitle: String, val incomingTitle: String) :
        NotesTransferError("该笔记文件属于《$incomingTitle》，与当前书籍《$expectedTitle》不匹配。")

    class FuzzyMatchRequiresConfirmation(val incomingTitle: String, val incomingAuthor: String) :
        NotesTransferError("文件 MD5 不一致，但书名与作者匹配（《$incomingTitle》/ $incomingAuthor），请确认是否执行模糊匹配导入。")
}

/**
 * 读书笔记导出与导入服务：
 * - 完整支持全部 5 种格式（复制纯文本、Markdown 含同章合并、TXT、带 UTF-8 BOM 的 RFC 4180 CSV、Anx 兼容 Notes JSON v1）；
 * - 支持单书导出与全书库批量导出；
 * - 导入 Notes JSON 时进行精确 MD5 / 书名作者模糊匹配与基于 `updateTime` 的去重冲突解决。
 */
class NotesExportImportService {

    // MARK: - 单书笔记导出

    fun exportNotes(
        book: Book,
        notes: List<BookNote>,
        format: NotesExportFormat,
        mergeChapters: Boolean = true
    ): NotesExportOutput {
        val baseName = sanitizeFileStem(book.title.ifBlank { "notes" })

        return when (format) {
            NotesExportFormat.COPY -> {
                val text = renderPlainCopy(book, notes)
                NotesExportOutput(
                    format = NotesExportFormat.COPY,
                    data = text.toByteArray(StandardCharsets.UTF_8),
                    text = text,
                    suggestedFilename = "${baseName}_notes.txt"
                )
            }

            NotesExportFormat.MARKDOWN -> {
                val text = renderMarkdown(book, notes, mergeChapters)
                NotesExportOutput(
                    format = NotesExportFormat.MARKDOWN,
                    data = text.toByteArray(StandardCharsets.UTF_8),
                    text = text,
                    suggestedFilename = "${baseName}_notes.md"
                )
            }

            NotesExportFormat.TXT -> {
                val text = renderTxt(book, notes, mergeChapters)
                NotesExportOutput(
                    format = NotesExportFormat.TXT,
                    data = text.toByteArray(StandardCharsets.UTF_8),
                    text = text,
                    suggestedFilename = "${baseName}_notes.txt"
                )
            }

            NotesExportFormat.CSV -> {
                val csvText = renderCsv(listOf(book to notes))
                val utf8Bytes = csvText.toByteArray(StandardCharsets.UTF_8)
                val dataWithBom = ByteArray(UTF8_BOM.size + utf8Bytes.size).apply {
                    System.arraycopy(UTF8_BOM, 0, this, 0, UTF8_BOM.size)
                    System.arraycopy(utf8Bytes, 0, this, UTF8_BOM.size, utf8Bytes.size)
                }
                NotesExportOutput(
                    format = NotesExportFormat.CSV,
                    data = dataWithBom,
                    text = csvText,
                    suggestedFilename = "${baseName}_notes.csv"
                )
            }

            NotesExportFormat.JSON -> {
                val payload = NotesJSONPayload.build(book, notes)
                val text = payload.encodePrettyJson()
                NotesExportOutput(
                    format = NotesExportFormat.JSON,
                    data = text.toByteArray(StandardCharsets.UTF_8),
                    text = text,
                    suggestedFilename = "${baseName}_notes.json"
                )
            }
        }
    }

    // MARK: - 全书库批量导出

    fun exportLibraryNotes(
        booksWithNotes: List<Pair<Book, List<BookNote>>>,
        format: NotesExportFormat,
        mergeChapters: Boolean = true
    ): NotesExportOutput {
        val nonEmptyPairs = booksWithNotes.filter { it.second.isNotEmpty() }

        return when (format) {
            NotesExportFormat.COPY -> {
                val text = nonEmptyPairs.joinToString("\n\n====================\n\n") { (book, notes) ->
                    renderPlainCopy(book, notes)
                }
                NotesExportOutput(
                    format = NotesExportFormat.COPY,
                    data = text.toByteArray(StandardCharsets.UTF_8),
                    text = text,
                    suggestedFilename = "laplace_library_notes.txt"
                )
            }

            NotesExportFormat.MARKDOWN -> {
                val lines = mutableListOf<String>()
                lines.add("# 全部读书笔记")
                lines.add("")
                for ((book, notes) in nonEmptyPairs) {
                    lines.add(renderMarkdown(book, notes, mergeChapters, topHeadingLevel = 2))
                    lines.add("")
                }
                val text = lines.joinToString("\n").trimEnd() + "\n"
                NotesExportOutput(
                    format = NotesExportFormat.MARKDOWN,
                    data = text.toByteArray(StandardCharsets.UTF_8),
                    text = text,
                    suggestedFilename = "laplace_library_notes.md"
                )
            }

            NotesExportFormat.TXT -> {
                val text = nonEmptyPairs.joinToString("\n\n") { (book, notes) ->
                    renderTxt(book, notes, mergeChapters)
                }
                NotesExportOutput(
                    format = NotesExportFormat.TXT,
                    data = text.toByteArray(StandardCharsets.UTF_8),
                    text = text,
                    suggestedFilename = "laplace_library_notes.txt"
                )
            }

            NotesExportFormat.CSV -> {
                val csvText = renderCsv(nonEmptyPairs)
                val utf8Bytes = csvText.toByteArray(StandardCharsets.UTF_8)
                val dataWithBom = ByteArray(UTF8_BOM.size + utf8Bytes.size).apply {
                    System.arraycopy(UTF8_BOM, 0, this, 0, UTF8_BOM.size)
                    System.arraycopy(utf8Bytes, 0, this, UTF8_BOM.size, utf8Bytes.size)
                }
                NotesExportOutput(
                    format = NotesExportFormat.CSV,
                    data = dataWithBom,
                    text = csvText,
                    suggestedFilename = "laplace_library_notes.csv"
                )
            }

            NotesExportFormat.JSON -> {
                val payload = LibraryNotesJSONPayload(
                    version = 1,
                    exportedAt = Iso8601DateHelper.nowString(),
                    books = nonEmptyPairs.map { (book, notes) ->
                        NotesJSONPayload.build(book, notes)
                    }
                )
                val text = prettyJson.encodeToString(payload)
                NotesExportOutput(
                    format = NotesExportFormat.JSON,
                    data = text.toByteArray(StandardCharsets.UTF_8),
                    text = text,
                    suggestedFilename = "laplace_library_notes.json"
                )
            }
        }
    }

    // MARK: - 笔记 JSON 导入（Anx 兼容 Notes JSON v1）

    /**
     * 解析笔记 JSON 并检查与目标书籍的指纹匹配度（精确 MD5 / 书名作者模糊匹配 / 不匹配）。
     */
    fun inspectNotesJson(
        data: ByteArray,
        targetBook: Book
    ): NotesImportInspection {
        val rawText = decodeUtf8StrippingBom(data)
        val payload = try {
            NotesJSONPayload.decode(rawText)
        } catch (t: Throwable) {
            throw NotesTransferError.InvalidJson(t.message ?: t.javaClass.simpleName, t)
        }
        val matchKind = payload.book.matchAgainst(targetBook)
        return NotesImportInspection(
            payload = payload,
            matchKind = matchKind,
            noteCount = payload.notes.size
        )
    }

    /**
     * 导入笔记 JSON 到目标书籍：
     * - [NotesJSONMatchKind.EXACT_MD5]：直接导入；
     * - [NotesJSONMatchKind.FUZZY_TITLE_AUTHOR]：需 `allowFuzzyMatch == true`；
     * - [NotesJSONMatchKind.NONE]：拒绝导入，除非 `allowMismatchOverride == true`；
     * - 按 `(location, type)` 去重，仅当导入项 `updateTime >= 现有 updateTime` 或 `forceOverwrite == true` 时更新。
     */
    suspend fun importNotesJson(
        data: ByteArray,
        targetBook: Book,
        noteRepository: BookNoteRepository,
        allowFuzzyMatch: Boolean = false,
        allowMismatchOverride: Boolean = false,
        forceOverwrite: Boolean = false
    ): NotesImportSummary {
        val inspection = inspectNotesJson(data, targetBook)

        when (inspection.matchKind) {
            NotesJSONMatchKind.EXACT_MD5 -> Unit
            NotesJSONMatchKind.FUZZY_TITLE_AUTHOR -> {
                if (!allowFuzzyMatch) {
                    throw NotesTransferError.FuzzyMatchRequiresConfirmation(
                        incomingTitle = inspection.payload.book.title,
                        incomingAuthor = inspection.payload.book.author
                    )
                }
            }
            NotesJSONMatchKind.NONE -> {
                if (!allowMismatchOverride) {
                    throw NotesTransferError.FingerprintMismatch(
                        expectedTitle = targetBook.title,
                        incomingTitle = inspection.payload.book.title
                    )
                }
            }
        }

        val existingNotes = noteRepository.fetchNotes(bookId = targetBook.id)
        val existingByKey = LinkedHashMap<String, BookNote>(existingNotes.size)
        for (existing in existingNotes) {
            val key = "${existing.location}|${existing.type.rawValue}"
            existingByKey[key] = existing
        }

        var importedCount = 0
        var updatedCount = 0
        var skippedOlderCount = 0

        for (item in inspection.payload.notes) {
            val incoming = item.toBookNote(targetBook.id)
            val key = "${incoming.location}|${incoming.type.rawValue}"
            val existing = existingByKey[key]
            if (existing != null) {
                if (forceOverwrite || incoming.updateTime >= existing.updateTime) {
                    val updated = noteRepository.upsertByLocation(incoming, forceOverwrite = true)
                    existingByKey[key] = updated
                    updatedCount += 1
                } else {
                    skippedOlderCount += 1
                }
            } else {
                val inserted = noteRepository.insert(incoming)
                existingByKey[key] = inserted
                importedCount += 1
            }
        }

        return NotesImportSummary(
            matchKind = inspection.matchKind,
            importedCount = importedCount,
            updatedCount = updatedCount,
            skippedOlderCount = skippedOlderCount
        )
    }

    // MARK: - 格式渲染器

    private fun renderPlainCopy(book: Book, notes: List<BookNote>): String {
        val lines = mutableListOf<String>()
        val authorSuffix = if (book.author.isBlank()) "" else " — ${book.author}"
        lines.add("${book.title}$authorSuffix")
        lines.add("")
        for (note in notes) {
            if (note.chapter.isNotBlank()) {
                lines.add("[${note.chapter}]")
            }
            lines.add(note.content)
            val comment = note.readerNote?.trim().orEmpty()
            if (comment.isNotEmpty()) {
                lines.add("想法：$comment")
            }
            lines.add("")
        }
        return lines.joinToString("\n").trim()
    }

    private fun renderMarkdown(
        book: Book,
        notes: List<BookNote>,
        mergeChapters: Boolean,
        topHeadingLevel: Int = 1
    ): String {
        val bookHeadingPrefix = "#".repeat(topHeadingLevel.coerceIn(1, 5))
        val chapterHeadingPrefix = "#".repeat((topHeadingLevel + 1).coerceIn(2, 6))
        val lines = mutableListOf<String>()
        lines.add("$bookHeadingPrefix ${book.title}")
        if (book.author.isNotBlank()) {
            lines.add("*${book.author}*")
        }
        lines.add("")

        var lastChapter: String? = null
        for (note in notes) {
            val chapterTitle = note.chapter.trim()
            if (chapterTitle.isNotEmpty()) {
                if (!mergeChapters || chapterTitle != lastChapter) {
                    lines.add("$chapterHeadingPrefix $chapterTitle")
                    lines.add("")
                    lastChapter = chapterTitle
                }
            }

            val quotedContent = note.content
                .replace("\r\n", "\n")
                .replace("\r", "\n")
                .split('\n')
                .joinToString("\n") { "> $it" }
            lines.add(quotedContent)
            lines.add("")

            val comment = note.readerNote?.trim().orEmpty()
            if (comment.isNotEmpty()) {
                lines.add("**想法：** $comment")
                lines.add("")
            }

            lines.add("<sub>${note.type.displayName} · ${Iso8601DateHelper.format(note.updateTime)}</sub>")
            lines.add("")
            lines.add("---")
            lines.add("")
        }
        return lines.joinToString("\n")
    }

    private fun renderTxt(book: Book, notes: List<BookNote>, mergeChapters: Boolean): String {
        val lines = mutableListOf<String>()
        lines.add(book.title)
        if (book.author.isNotBlank()) {
            lines.add("作者：${book.author}")
        }
        lines.add("=".repeat(48))
        lines.add("")

        var lastChapter: String? = null
        for (note in notes) {
            val chapterTitle = note.chapter.trim()
            if (chapterTitle.isNotEmpty() && (!mergeChapters || chapterTitle != lastChapter)) {
                lines.add("[$chapterTitle]")
                lines.add("-".repeat(32))
                lastChapter = chapterTitle
            }
            lines.add(note.content)
            val comment = note.readerNote?.trim().orEmpty()
            if (comment.isNotEmpty()) {
                lines.add("  -> $comment")
            }
            lines.add("  （${note.type.displayName} | ${Iso8601DateHelper.format(note.updateTime)}）")
            lines.add("")
        }
        return lines.joinToString("\n")
    }

    private fun renderCsv(booksWithNotes: List<Pair<Book, List<BookNote>>>): String {
        val rows = mutableListOf<String>()
        val header = listOf("书名", "作者", "章节", "摘录内容", "笔记", "类型", "颜色", "位置", "创建时间", "更新时间")
        rows.add(header.joinToString(",") { csvEscape(it) })

        for ((book, notes) in booksWithNotes) {
            for (note in notes) {
                val cols = listOf(
                    book.title,
                    book.author,
                    note.chapter,
                    note.content,
                    note.readerNote.orEmpty(),
                    note.type.displayName,
                    note.normalizedColorHex,
                    note.location,
                    Iso8601DateHelper.format(note.createTime),
                    Iso8601DateHelper.format(note.updateTime)
                )
                rows.add(cols.joinToString(",") { csvEscape(it) })
            }
        }
        return rows.joinToString("\r\n") + "\r\n"
    }

    private fun csvEscape(field: String): String {
        val needsQuotes = field.contains(',') ||
            field.contains('"') ||
            field.contains('\n') ||
            field.contains('\r')
        if (!needsQuotes) return field
        return "\"" + field.replace("\"", "\"\"") + "\""
    }

    private fun decodeUtf8StrippingBom(data: ByteArray): String {
        val hasBom = data.size >= 3 &&
            data[0] == UTF8_BOM[0] &&
            data[1] == UTF8_BOM[1] &&
            data[2] == UTF8_BOM[2]
        val offset = if (hasBom) 3 else 0
        return String(data, offset, data.size - offset, StandardCharsets.UTF_8)
    }

    private fun sanitizeFileStem(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            if (ch in ILLEGAL_FILENAME_CHARS || ch.isISOControl()) {
                sb.append('_')
            } else {
                sb.append(ch)
            }
        }
        val cleaned = sb.toString().trim()
        return if (cleaned.isEmpty()) "notes" else cleaned.take(48)
    }

    companion object {
        /**
         * UTF-8 Byte Order Mark（`0xEF, 0xBB, 0xBF`），确保 Excel 等表格软件无损打开中英文、西里尔文与 Emoji CSV。
         */
        val UTF8_BOM: ByteArray = byteArrayOf(
            0xEF.toByte(),
            0xBB.toByte(),
            0xBF.toByte()
        )

        private const val ILLEGAL_FILENAME_CHARS = "<>:\"/\\|?*#%&@\$^+={}[]~;!"

        private val prettyJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
            prettyPrint = true
        }
    }
}
