package com.laplacereader.services.ai.tools

import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.BookGroupRepository
import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.database.BookRepository
import com.laplacereader.core.database.BookTagRepository
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.database.ReadingTimeRepository
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookTag
import com.laplacereader.core.model.ChapterSplitRule
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.services.ai.AIWireToolSchema
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.util.Locale

// MARK: - Active Reading Context Snapshot (Bridged from Reader Screen)

/**
 * Snapshot of the currently active reading session provided to reader-scoped AI tools
 * (`current_reading_metadata`, `current_book_toc`, `current_chapter_content`, `chapter_content_by_href`).
 */
data class AIActiveReadingSnapshot(
    val book: Book,
    val parsedBook: ParsedBook,
    val currentChapterIndex: Int,
    val readingPercentage: Double
) {
    val safeChapterIndex: Int = currentChapterIndex.coerceAtLeast(0)
    val clampedReadingPercentage: Double = readingPercentage.coerceIn(0.0, 1.0)
}

/**
 * Thread-safe holder allowing the active reader screen to register/update the focused book context
 * for AI tools without tight UI coupling.
 */
class AIReadingContextStore(initialSnapshot: AIActiveReadingSnapshot? = null) {
    private val mutex = Mutex()
    private var activeSnapshot: AIActiveReadingSnapshot? = initialSnapshot

    suspend fun setActive(snapshot: AIActiveReadingSnapshot?) = mutex.withLock {
        activeSnapshot = snapshot
    }

    suspend fun current(): AIActiveReadingSnapshot? = mutex.withLock {
        activeSnapshot
    }
}

// MARK: - Tool Execution Context, Output & Errors

class AIToolExecutionContext(
    val dbHelper: LaPlaceDatabaseHelper? = null,
    val storage: AppStoragePaths? = null,
    val readingContextStore: AIReadingContextStore = AIReadingContextStore(),
    val chapterSplitRule: ChapterSplitRule? = null
) {
    val bookRepository: BookRepository? = dbHelper?.let { BookRepository(it) }
    val noteRepository: BookNoteRepository? = dbHelper?.let { BookNoteRepository(it) }
    val readingTimeRepository: ReadingTimeRepository? = dbHelper?.let { ReadingTimeRepository(it) }
    val groupRepository: BookGroupRepository? = dbHelper?.let { BookGroupRepository(it) }
    val tagRepository: BookTagRepository? = dbHelper?.let { BookTagRepository(it) }

    internal fun requireBookRepository(): BookRepository =
        bookRepository ?: throw AIToolError.ExecutionFailed("工具上下文未配置书库数据库。")

    internal fun requireNoteRepository(): BookNoteRepository =
        noteRepository ?: throw AIToolError.ExecutionFailed("工具上下文未配置笔记数据库。")

    internal fun requireReadingTimeRepository(): ReadingTimeRepository =
        readingTimeRepository ?: throw AIToolError.ExecutionFailed("工具上下文未配置阅读记录数据库。")

    internal fun requireGroupRepository(): BookGroupRepository =
        groupRepository ?: throw AIToolError.ExecutionFailed("工具上下文未配置分组数据库。")

    internal fun requireTagRepository(): BookTagRepository =
        tagRepository ?: throw AIToolError.ExecutionFailed("工具上下文未配置标签数据库。")

    internal fun requireStorage(): AppStoragePaths =
        storage ?: throw AIToolError.ExecutionFailed("工具上下文未配置应用存储路径。")

    companion object {
        fun forStatelessTools(
            readingContextStore: AIReadingContextStore = AIReadingContextStore()
        ): AIToolExecutionContext = AIToolExecutionContext(
            dbHelper = null,
            storage = null,
            readingContextStore = readingContextStore
        )
    }
}

data class AIToolExecutionOutput(
    val json: String,
    val requiresConfirmation: Boolean = false
)

sealed class AIToolError(message: String, cause: Throwable? = null) : Exception(message, cause) {
    class UnknownTool(val toolName: String) : AIToolError("未知的 AI 工具：“$toolName”。")
    class InvalidInput(val detail: String) : AIToolError("工具参数无效：$detail")
    data object NoActiveBook : AIToolError("阅读器当前未打开任何书籍。")
    class ResourceNotFound(val detail: String) : AIToolError("未找到目标资源：$detail")
    class ExecutionFailed(val detail: String, cause: Throwable? = null) :
        AIToolError("工具执行失败：$detail", cause)
}

/**
 * Core interface implemented by all 15 native Kotlin AI tools.
 */
interface NativeAITool {
    val id: String
    val displayName: String
    val description: String
    val parametersSchemaJson: String
    suspend fun execute(argumentsJson: String, context: AIToolExecutionContext): AIToolExecutionOutput

    val wireSchema: AIWireToolSchema
        get() = AIWireToolSchema(name = id, description = description, parametersJson = parametersSchemaJson)
}

// MARK: - JSON & Color Helpers for Tools

object AIToolJson {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    }

    fun parseObject(rawJson: String): JsonObject {
        val trimmed = rawJson.trim().ifEmpty { "{}" }
        val element = runCatching { json.parseToJsonElement(trimmed) }.getOrElse { e ->
            throw AIToolError.InvalidInput("解析工具参数失败：${e.message}")
        }
        return element as? JsonObject
            ?: throw AIToolError.InvalidInput("工具参数必须是 JSON 对象。")
    }

    inline fun <reified T> encodeOutput(value: T): String = json.encodeToString(value)

    fun stringArg(obj: JsonObject, vararg keys: String): String? {
        for (key in keys) {
            val v = obj[key]?.jsonPrimitive?.contentOrNull
            if (v != null) return v
        }
        return null
    }

    fun boolArg(obj: JsonObject, vararg keys: String): Boolean? {
        for (key in keys) {
            val prim = obj[key] as? JsonPrimitive ?: continue
            prim.booleanOrNull?.let { return it }
            prim.contentOrNull?.lowercase(Locale.ROOT)?.let {
                if (it == "true") return true
                if (it == "false") return false
            }
        }
        return null
    }

    fun intArg(obj: JsonObject, vararg keys: String): Int? {
        for (key in keys) {
            val prim = obj[key] as? JsonPrimitive ?: continue
            prim.intOrNull?.let { return it }
            prim.doubleOrNull?.let { return it.toInt() }
            prim.contentOrNull?.trim()?.toIntOrNull()?.let { return it }
        }
        return null
    }

    fun longArg(obj: JsonObject, vararg keys: String): Long? {
        for (key in keys) {
            val prim = obj[key] as? JsonPrimitive ?: continue
            prim.longOrNull?.let { return it }
            prim.doubleOrNull?.let { return it.toLong() }
            prim.contentOrNull?.trim()?.toLongOrNull()?.let { return it }
        }
        return null
    }

    fun stringListArg(obj: JsonObject, vararg keys: String): List<String>? {
        for (key in keys) {
            val arr = obj[key] as? JsonArray ?: continue
            return arr.mapNotNull { it.jsonPrimitive.contentOrNull }
        }
        return null
    }

    fun longListArg(obj: JsonObject, vararg keys: String): List<Long>? {
        for (key in keys) {
            val arr = obj[key] as? JsonArray ?: continue
            return arr.mapNotNull { elem ->
                val prim = elem as? JsonPrimitive ?: return@mapNotNull null
                prim.longOrNull ?: prim.doubleOrNull?.toLong() ?: prim.contentOrNull?.trim()?.toLongOrNull()
            }
        }
        return null
    }

    fun parseFlexibleRgb(element: JsonElement?): Int? {
        val prim = element as? JsonPrimitive ?: return null
        if (!prim.isString) {
            prim.intOrNull?.let { return it and 0x00FFFFFF }
            prim.doubleOrNull?.let { return it.toInt() and 0x00FFFFFF }
            return null
        }
        val str = prim.contentOrNull?.trim().orEmpty()
        if (str.isEmpty()) return null
        if (str.startsWith("#") || str.startsWith("0x", ignoreCase = true)) {
            return BookTag.rgbFromHex(str)
        }
        // Check pure decimal first if length != 6, or hex fallback
        if (str.length == 6 && str.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return BookTag.rgbFromHex(str)
        }
        str.toIntOrNull()?.let { return it and 0x00FFFFFF }
        return BookTag.rgbFromHex(str)
    }

    /**
     * Deterministic 24-bit RGB color hash for tag names when no explicit RGB color is supplied.
     */
    fun deterministicTagColorRgb(name: String): Int {
        val palette = intArrayOf(
            0x4A90E2, 0x50B83C, 0xE67E22, 0x9B59B6, 0xE74C3C,
            0x1ABC9C, 0xF39C12, 0x3498DB, 0x2ECC71, 0xE84393
        )
        var hash = 5381UL
        for (b in name.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8)) {
            hash = ((hash shl 5) + hash) + (b.toUByte().toULong())
        }
        return palette[(hash % palette.size.toULong()).toInt()]
    }

    fun formatRgbHex(rgb: Int): String = String.format(Locale.US, "#%06X", rgb and 0x00FFFFFF)
}

// MARK: - Complete Registry of All 15 Native AI Tools

/**
 * Central registry providing discovery, schema generation, system-prompt catalog rendering,
 * and execution for all 15 native Kotlin AI tools matching macOS `AIToolRegistry` & `AISettings.ALL_TOOL_IDS`.
 */
class AIToolRegistry(
    tools: List<NativeAITool>? = null
) {
    val tools: List<NativeAITool> = tools ?: listOf(
        CalculatorTool(),
        CurrentTimeTool(),
        MindmapDrawTool(),
        BookContentSearchTool(),
        BookshelfLookupTool(),
        BookshelfOrganizeTool(),
        NotesSearchTool(),
        ReadingHistoryTool(),
        CurrentReadingMetadataTool(),
        CurrentBookTOCTool(),
        CurrentChapterContentTool(),
        ChapterContentByHrefTool(),
        TagsListTool(),
        BooksTagsListTool(),
        ApplyBookTagsTool()
    )

    private val toolsById: Map<String, NativeAITool> = this.tools.associateBy { it.id }

    val allToolIds: List<String>
        get() = tools.map { it.id }

    fun tool(id: String): NativeAITool? {
        toolsById[id]?.let { return it }
        val canonicalAlias = TOOL_ALIASES[id] ?: return null
        return toolsById[canonicalAlias]
    }

    /**
     * Returns enabled tools filtered by [enabledIds], preserving canonical order.
     */
    fun enabledTools(
        enabledIds: Set<String>,
        includeReaderTools: Boolean = true
    ): List<NativeAITool> = tools.filter { tool ->
        if (tool.id !in enabledIds) return@filter false
        if (!includeReaderTools && tool.id in READER_ONLY_TOOL_IDS) return@filter false
        true
    }

    /**
     * Builds non-empty human-readable Chinese tool catalog lines for the system prompt.
     */
    fun renderToolCatalogDescription(activeTools: List<NativeAITool>): String {
        if (activeTools.isEmpty()) return "当前未启用任何工具。"
        return activeTools.joinToString("\n") { tool ->
            "- `${tool.id}`（${tool.displayName}）：${tool.description}"
        }
    }

    /**
     * Executes a registered tool by ID (with alias support) and returns its structured JSON output.
     */
    suspend fun execute(
        toolId: String,
        argumentsJson: String,
        context: AIToolExecutionContext
    ): AIToolExecutionOutput {
        val tool = tool(toolId) ?: throw AIToolError.UnknownTool(toolId)
        return tool.execute(argumentsJson, context)
    }

    companion object {
        val shared: AIToolRegistry = AIToolRegistry()

        private val READER_ONLY_TOOL_IDS: Set<String> = setOf(
            "current_reading_metadata",
            "current_book_toc",
            "current_chapter_content",
            "chapter_content_by_href"
        )

        private val TOOL_ALIASES: Map<String, String> = mapOf(
            "fetch_all_tags" to "tags_list",
            "current_book_fulltext" to "current_chapter_content",
            "semantic_search_library" to "bookshelf_lookup"
        )
    }
}
