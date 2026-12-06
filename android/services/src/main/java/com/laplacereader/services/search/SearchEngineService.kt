package com.laplacereader.services.search

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.database.BookRepository
import com.laplacereader.core.database.BookTagRepository
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookTag
import com.laplacereader.core.model.ChapterSplitRule
import com.laplacereader.core.model.SearchEngineConfig
import com.laplacereader.engine.model.BookSearchHit
import com.laplacereader.engine.model.ParsedBook
import com.laplacereader.engine.parser.BookEngineRouter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.UUID

/**
 * 搜索引擎配置错误（纯简体中文用户提示）。
 */
sealed class SearchEngineError(message: String) : Exception(message) {
    data object EmptyName : SearchEngineError("搜索引擎名称不能为空。")
    class InvalidURLTemplate(val template: String) :
        SearchEngineError("URL 模板必须以 http:// 或 https:// 开头，且包含 {query} 占位符：$template")
    class CannotDeleteBuiltin(val engineId: String) :
        SearchEngineError("内置搜索引擎“$engineId”不可删除。")
    class EngineNotFound(val engineId: String) :
        SearchEngineError("未找到搜索引擎“$engineId”。")
}

/**
 * 书库元数据搜索命中项（匹配书名、作者、简介或标签）。
 */
data class BookSearchMatch(
    val book: Book,
    val matchedTags: List<BookTag> = emptyList(),
    val matchReason: String
)

/**
 * 笔记搜索命中项。
 */
data class NoteSearchMatch(
    val note: BookNote,
    val bookTitle: String
)

/**
 * 书籍正文全文搜索命中项。
 */
data class BookFullTextSearchMatch(
    val book: Book,
    val hit: BookSearchHit
)

/**
 * 全局书库统一搜索聚合结果（书籍元数据 + 笔记批注 + 书内全文）。
 */
data class LibrarySearchResults(
    val query: String,
    val books: List<BookSearchMatch> = emptyList(),
    val notes: List<NoteSearchMatch> = emptyList(),
    val fullTextHits: List<BookFullTextSearchMatch> = emptyList()
) {
    val isEmpty: Boolean
        get() = books.isEmpty() && notes.isEmpty() && fullTextHits.isEmpty()

    val totalCount: Int
        get() = books.size + notes.size + fullTextHits.size
}

/**
 * 搜索服务：
 * 1. 管理内置（必应、谷歌、DuckDuckGo、百度）与自定义 `{query}` 外部搜索引擎、URL 校验与外部浏览器拉起；
 * 2. 提供全局书库统一搜索（书名/作者/简介/标签 + 全部笔记 + 本地书库全文检索）与单本书籍全文检索。
 */
class SearchEngineService {

    // MARK: - 外部搜索引擎管理

    /**
     * 返回内置搜索引擎及用户自定义引擎（按 ID 去重）。
     */
    fun allEngines(customEngines: List<SearchEngineConfig>): List<SearchEngineConfig> {
        val result = ArrayList<SearchEngineConfig>(SearchEngineConfig.builtins.size + customEngines.size)
        val seen = LinkedHashSet<String>()
        for (engine in SearchEngineConfig.builtins) {
            if (seen.add(engine.id)) {
                result.add(engine)
            }
        }
        for (engine in customEngines) {
            if (seen.add(engine.id)) {
                result.add(engine)
            }
        }
        return result
    }

    /**
     * 校验搜索引擎名称和 URL 模板（必须为 http/https 且包含 `{query}` 占位符）。
     */
    fun validate(name: String, urlTemplate: String) {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) {
            throw SearchEngineError.EmptyName
        }
        val trimmedUrl = urlTemplate.trim()
        if (!trimmedUrl.contains("{query}")) {
            throw SearchEngineError.InvalidURLTemplate(trimmedUrl)
        }
        val sample = trimmedUrl.replace("{query}", "test")
        val uri = runCatching { URI(sample) }.getOrNull()
        val scheme = uri?.scheme?.lowercase(Locale.ROOT)
        if (uri == null || (scheme != "http" && scheme != "https") || uri.host.isNullOrBlank()) {
            throw SearchEngineError.InvalidURLTemplate(trimmedUrl)
        }
    }

    /**
     * 新增经校验的自定义搜索引擎，返回 `(新建引擎, 更新后的自定义列表)`。
     */
    fun addCustomEngine(
        name: String,
        urlTemplate: String,
        customEngines: List<SearchEngineConfig>
    ): Pair<SearchEngineConfig, List<SearchEngineConfig>> {
        validate(name, urlTemplate)
        val engine = SearchEngineConfig(
            id = "custom_${UUID.randomUUID().toString().take(8)}",
            name = name.trim(),
            urlTemplate = urlTemplate.trim(),
            isBuiltin = false
        )
        return engine to (customEngines + engine)
    }

    /**
     * 更新已有自定义搜索引擎，返回更新后的自定义列表。
     */
    fun updateCustomEngine(
        id: String,
        name: String,
        urlTemplate: String,
        customEngines: List<SearchEngineConfig>
    ): List<SearchEngineConfig> {
        validate(name, urlTemplate)
        val idx = customEngines.indexOfFirst { it.id == id && !it.isBuiltin }
        if (idx < 0) {
            throw SearchEngineError.EngineNotFound(id)
        }
        val mutable = customEngines.toMutableList()
        mutable[idx] = mutable[idx].copy(
            name = name.trim(),
            urlTemplate = urlTemplate.trim()
        )
        return mutable
    }

    /**
     * 删除自定义搜索引擎（禁止删除内置引擎）。
     */
    fun deleteCustomEngine(
        id: String,
        customEngines: List<SearchEngineConfig>
    ): List<SearchEngineConfig> {
        if (SearchEngineConfig.builtins.any { it.id == id }) {
            throw SearchEngineError.CannotDeleteBuiltin(id)
        }
        return customEngines.filterNot { it.id == id }
    }

    /**
     * 根据指定引擎 ID 构造百分号编码的搜索 URL（未找到时回退至默认内置引擎必应）。
     */
    fun buildSearchUrl(
        query: String,
        engineId: String,
        customEngines: List<SearchEngineConfig> = emptyList()
    ): String? {
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) return null
        val engines = allEngines(customEngines)
        val engine = engines.firstOrNull { it.id == engineId } ?: SearchEngineConfig.builtins.first()

        val encoded = URLEncoder.encode(trimmedQuery, StandardCharsets.UTF_8.name())
            .replace("+", "%20")
        val finalUrl = engine.urlTemplate.replace("{query}", encoded)
        val uri = runCatching { URI(finalUrl) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        return if ((scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()) {
            finalUrl
        } else {
            null
        }
    }

    /**
     * 通过系统 `Intent.ACTION_VIEW` 在外部浏览器中打开搜索链接（不使用 WebView）。
     */
    fun openInExternalBrowser(
        context: Context,
        query: String,
        engineId: String,
        customEngines: List<SearchEngineConfig> = emptyList()
    ): Boolean {
        val urlString = buildSearchUrl(query = query, engineId = engineId, customEngines = customEngines)
            ?: return false
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(urlString)).apply {
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }

    // MARK: - 全局书库统一搜索 & 单书全文搜索

    /**
     * 统一搜索全书库：书籍元数据（书名、作者、简介、标签）、读书笔记/高亮与本地书内全文。
     */
    suspend fun searchLibrary(
        query: String,
        bookRepository: BookRepository,
        noteRepository: BookNoteRepository,
        tagRepository: BookTagRepository,
        storage: AppStoragePaths,
        includeFullText: Boolean = true,
        maxFullTextPerBook: Int = 5,
        maxTotalFullText: Int = 50,
        chapterSplitRule: ChapterSplitRule? = null
    ): LibrarySearchResults {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            return LibrarySearchResults(query = "")
        }

        val activeBooks = bookRepository.fetchAll(includeDeleted = false)
        val bookById = activeBooks.associateBy { it.id }
        val tagsByBookId = if (activeBooks.isNotEmpty()) {
            tagRepository.fetchBookIdToTagsMap(activeBooks.map { it.id })
        } else {
            emptyMap()
        }

        // 1. 匹配书籍元数据与标签
        val bookMatches = mutableListOf<BookSearchMatch>()
        for (book in activeBooks) {
            currentCoroutineContext().ensureActive()
            val reasons = mutableListOf<String>()
            if (book.title.contains(trimmed, ignoreCase = true)) {
                reasons.add("书名")
            }
            if (book.author.contains(trimmed, ignoreCase = true)) {
                reasons.add("作者")
            }
            if (book.description.contains(trimmed, ignoreCase = true)) {
                reasons.add("简介")
            }
            val matchedTags = tagsByBookId[book.id]
                .orEmpty()
                .filter { it.name.contains(trimmed, ignoreCase = true) }
            if (matchedTags.isNotEmpty()) {
                reasons.add("标签")
            }
            if (reasons.isNotEmpty()) {
                bookMatches.add(
                    BookSearchMatch(
                        book = book,
                        matchedTags = matchedTags,
                        matchReason = reasons.joinToString("、")
                    )
                )
            }
        }

        // 2. 匹配笔记、书签与批注
        val matchedNotes = noteRepository.search(query = trimmed)
        val noteMatches = matchedNotes.mapNotNull { note ->
            val ownerBook = bookById[note.bookId] ?: return@mapNotNull null
            NoteSearchMatch(note = note, bookTitle = ownerBook.title)
        }

        // 3. 匹配本地已有电子书文件的全文内容
        val fullTextHits = mutableListOf<BookFullTextSearchMatch>()
        if (includeFullText && maxFullTextPerBook > 0 && maxTotalFullText > 0) {
            withContext(Dispatchers.IO) {
                for (book in activeBooks) {
                    currentCoroutineContext().ensureActive()
                    if (fullTextHits.size >= maxTotalFullText) break
                    if (book.format == BookFormat.CBZ) continue

                    val localFile = book.resolvedFile(storage)
                    if (!localFile.exists() || !localFile.isFile) continue

                    val parsed = runCatching {
                        BookEngineRouter.openBookSync(localFile, chapterSplitRule)
                    }.getOrNull() ?: continue

                    val remaining = minOf(maxFullTextPerBook, maxTotalFullText - fullTextHits.size)
                    val hits = BookEngineRouter.search(parsed, trimmed, maxResults = remaining)
                    for (hit in hits) {
                        fullTextHits.add(BookFullTextSearchMatch(book = book, hit = hit))
                    }
                }
            }
        }

        return LibrarySearchResults(
            query = trimmed,
            books = bookMatches,
            notes = noteMatches,
            fullTextHits = fullTextHits
        )
    }

    /**
     * 在已解析的 [ParsedBook] 中执行全文关键词检索。
     */
    fun searchSingleBook(
        parsedBook: ParsedBook,
        query: String,
        maxResults: Int = 100
    ): List<BookSearchHit> = BookEngineRouter.search(parsedBook, query, maxResults)

    /**
     * 按需解析本地书籍文件并执行全文关键词检索（仅云端或文件缺失时返回空列表）。
     */
    suspend fun searchSingleBook(
        book: Book,
        storage: AppStoragePaths,
        query: String,
        maxResults: Int = 100,
        chapterSplitRule: ChapterSplitRule? = null
    ): List<BookSearchHit> {
        val trimmed = query.trim()
        if (trimmed.isEmpty() || maxResults <= 0) return emptyList()
        val localFile = book.resolvedFile(storage)
        if (!localFile.exists() || !localFile.isFile) return emptyList()
        val parsed = BookEngineRouter.openBook(localFile, chapterSplitRule)
        return BookEngineRouter.search(parsed, trimmed, maxResults)
    }
}
