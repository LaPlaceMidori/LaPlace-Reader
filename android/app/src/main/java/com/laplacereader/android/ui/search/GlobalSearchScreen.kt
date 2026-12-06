package com.laplacereader.android.ui.search

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.android.designsystem.BookCoverThumbnail
import com.laplacereader.android.designsystem.LaPlaceEmptyState
import com.laplacereader.android.designsystem.LaPlaceFilterChip
import com.laplacereader.android.designsystem.LaPlaceSectionLabel
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.android.ui.common.parseHexColor
import com.laplacereader.core.config.AppPreferences
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.database.BookRepository
import com.laplacereader.core.database.BookTagRepository
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.NoteType
import com.laplacereader.core.model.SearchEngineConfig
import com.laplacereader.services.search.BookFullTextSearchMatch
import com.laplacereader.services.search.LibrarySearchResults
import com.laplacereader.services.search.NoteSearchMatch
import com.laplacereader.services.search.SearchEngineService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class GlobalSearchScope(val label: String) {
    ALL("全部"),
    BOOKS("书籍"),
    NOTES("笔记"),
    FULL_TEXT("正文")
}

private data class FullTextBookGroup(
    val book: Book,
    val matches: List<BookFullTextSearchMatch>
)

private const val SEARCH_HISTORY_PREFS = "com.laplacereader.search_history"
private const val SEARCH_HISTORY_KEY = "recent_queries_v1"
private const val SEARCH_HISTORY_SEP = "\u001F"
private const val SEARCH_HISTORY_MAX = 12

private fun loadRecentSearchHistory(context: Context): List<String> {
    val prefs = (context.applicationContext ?: context)
        .getSharedPreferences(SEARCH_HISTORY_PREFS, Context.MODE_PRIVATE)
    val raw = prefs.getString(SEARCH_HISTORY_KEY, null).orEmpty()
    if (raw.isBlank()) return emptyList()
    return raw.split(SEARCH_HISTORY_SEP)
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .take(SEARCH_HISTORY_MAX)
}

private fun saveRecentSearchHistory(context: Context, items: List<String>) {
    val prefs = (context.applicationContext ?: context)
        .getSharedPreferences(SEARCH_HISTORY_PREFS, Context.MODE_PRIVATE)
    val cleaned = items.map { it.trim() }.filter { it.isNotEmpty() }.distinct().take(SEARCH_HISTORY_MAX)
    prefs.edit().putString(SEARCH_HISTORY_KEY, cleaned.joinToString(SEARCH_HISTORY_SEP)).apply()
}

/**
 * 全局统一搜索页面（v2 原生 Material 3 风格）：
 * - 顶部单一胶囊搜索栏（无多余页面大标题），支持即时防抖检索书籍、笔记与书内正文；
 * - 空白态展示最近搜索记录（点击填入、支持删除并撤销）；
 * - 结果态提供简洁范围筛选胶囊（全部 / 书籍 / 笔记 / 正文）与无外框分组平铺结果，
 *   正文命中按书籍归组展示（每书默认 2 条片段 +「更多」展开）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GlobalSearchScreen(
    searchService: SearchEngineService,
    bookRepository: BookRepository,
    noteRepository: BookNoteRepository,
    tagRepository: BookTagRepository,
    storage: AppStoragePaths,
    preferences: AppPreferences,
    onOpenBook: (Long, BookLocation?) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current

    val readingSettings by preferences.reading.collectAsState()
    val translationSettings by preferences.translation.collectAsState()

    val recentBooks by remember(bookRepository) {
        bookRepository.observeAll(includeDeleted = false)
    }.collectAsState(initial = emptyList())

    var query by remember { mutableStateOf("") }
    var selectedScope by remember { mutableStateOf(GlobalSearchScope.ALL) }
    var isSearching by remember { mutableStateOf(false) }
    var searchResults by remember { mutableStateOf(LibrarySearchResults(query = "")) }
    var recentQueries by remember(context) { mutableStateOf(loadRecentSearchHistory(context)) }
    var expandedFullTextBookIds by remember { mutableStateOf(emptySet<Long>()) }

    val trimmedQuery = query.trim()
    val hasQuery = trimmedQuery.isNotEmpty()

    val externalEngines: List<SearchEngineConfig> = remember(
        searchService,
        translationSettings.customSearchEngines
    ) {
        searchService.allEngines(translationSettings.customSearchEngines)
    }

    fun recordRecentQuery(rawTerm: String) {
        val clean = rawTerm.trim()
        if (clean.isEmpty()) return
        val next = (listOf(clean) + recentQueries.filterNot { it.equals(clean, ignoreCase = true) })
            .take(SEARCH_HISTORY_MAX)
        recentQueries = next
        saveRecentSearchHistory(context, next)
    }

    fun removeRecentQuery(term: String) {
        val prevIndex = recentQueries.indexOf(term)
        if (prevIndex < 0) return
        val next = recentQueries.filterNot { it == term }
        recentQueries = next
        saveRecentSearchHistory(context, next)
        toast.show(
            text = "已删除",
            actionLabel = "撤销",
            onAction = {
                val restored = recentQueries.toMutableList()
                val insertAt = prevIndex.coerceIn(0, restored.size)
                restored.add(insertAt, term)
                val deduped = restored.distinct().take(SEARCH_HISTORY_MAX)
                recentQueries = deduped
                saveRecentSearchHistory(context, deduped)
            }
        )
    }

    // 切换查询词时重置展开状态与筛选范围
    LaunchedEffect(trimmedQuery) {
        expandedFullTextBookIds = emptySet()
        if (trimmedQuery.isEmpty()) {
            selectedScope = GlobalSearchScope.ALL
        }
    }

    // 实时防抖检索（280ms）
    LaunchedEffect(trimmedQuery, readingSettings.activeChapterSplitRule) {
        if (trimmedQuery.isEmpty()) {
            searchResults = LibrarySearchResults(query = "")
            isSearching = false
            return@LaunchedEffect
        }
        isSearching = true
        try {
            delay(280L)
            val result = withContext(Dispatchers.IO) {
                searchService.searchLibrary(
                    query = trimmedQuery,
                    bookRepository = bookRepository,
                    noteRepository = noteRepository,
                    tagRepository = tagRepository,
                    storage = storage,
                    includeFullText = true,
                    maxFullTextPerBook = 8,
                    maxTotalFullText = 60,
                    chapterSplitRule = readingSettings.activeChapterSplitRule
                )
            }
            searchResults = result
            if (!result.isEmpty) {
                recordRecentQuery(trimmedQuery)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            toast.error(t.message ?: "搜索失败")
        } finally {
            isSearching = false
        }
    }

    val visibleBooks = remember(searchResults, selectedScope) {
        if (selectedScope == GlobalSearchScope.ALL || selectedScope == GlobalSearchScope.BOOKS) {
            searchResults.books
        } else {
            emptyList()
        }
    }
    val visibleNotes = remember(searchResults, selectedScope) {
        if (selectedScope == GlobalSearchScope.ALL || selectedScope == GlobalSearchScope.NOTES) {
            searchResults.notes
        } else {
            emptyList()
        }
    }
    val groupedFullText = remember(searchResults, selectedScope) {
        if (selectedScope == GlobalSearchScope.ALL || selectedScope == GlobalSearchScope.FULL_TEXT) {
            val map = LinkedHashMap<Long, MutableList<BookFullTextSearchMatch>>()
            for (hit in searchResults.fullTextHits) {
                map.getOrPut(hit.book.id) { mutableListOf() }.add(hit)
            }
            map.values.map { list -> FullTextBookGroup(book = list.first().book, matches = list) }
        } else {
            emptyList()
        }
    }
    val visibleTotalCount = visibleBooks.size + visibleNotes.size + groupedFullText.sumOf { it.matches.size }
    val searchBarBg = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainerHigh
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        // 顶部单一原生 M3 胶囊搜索栏 + 结果态范围筛选胶囊
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 8.dp)
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .height(56.dp),
                shape = CircleShape,
                color = searchBarBg,
                border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(start = 16.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = tokens.textSecondary,
                        modifier = Modifier.size(22.dp)
                    )

                    Box(
                        modifier = Modifier.weight(1f),
                        contentAlignment = Alignment.CenterStart
                    ) {
                        if (query.isEmpty()) {
                            Text(
                                text = "搜索书库",
                                style = MaterialTheme.typography.bodyLarge,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = tokens.textPrimary
                            ),
                            cursorBrush = SolidColor(tokens.accent),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            keyboardActions = KeyboardActions(
                                onSearch = { recordRecentQuery(query) }
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    if (isSearching) {
                        CircularProgressIndicator(
                            modifier = Modifier
                                .padding(end = if (query.isNotEmpty()) 0.dp else 12.dp)
                                .size(18.dp),
                            color = tokens.accent,
                            strokeWidth = 2.dp
                        )
                    }

                    if (query.isNotEmpty()) {
                        IconButton(
                            onClick = { query = "" },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "清除",
                                tint = tokens.textSecondary,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }

            if (hasQuery && (!searchResults.isEmpty || selectedScope != GlobalSearchScope.ALL)) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    GlobalSearchScope.entries.forEach { scopeItem ->
                        val isSelected = selectedScope == scopeItem
                        LaPlaceFilterChip(
                            label = scopeItem.label,
                            selected = isSelected,
                            leadingIcon = if (isSelected) Icons.Rounded.Check else null,
                            onClick = { selectedScope = scopeItem }
                        )
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(6.dp))
            }
        }

        // 主内容区：空闲态 / 结果态 / 无结果态
        if (!hasQuery) {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)
            ) {
                if (recentQueries.isNotEmpty()) {
                    items(recentQueries, key = { "hist_$it" }) { term ->
                        RecentSearchQueryRow(
                            term = term,
                            onSelect = { query = term },
                            onDelete = { removeRecentQuery(term) }
                        )
                    }
                } else {
                    val quickBooks = recentBooks.take(5)
                    if (quickBooks.isNotEmpty()) {
                        item(key = "recent_books_label") {
                            LaPlaceSectionLabel(title = "最近阅读")
                        }
                        items(quickBooks, key = { "rb_${it.id}" }) { book ->
                            SearchBookResultRow(
                                book = book,
                                query = "",
                                storage = storage,
                                onClick = { onOpenBook(book.id, book.decodedLocation) }
                            )
                        }
                    } else {
                        item(key = "idle_empty") {
                            LaPlaceEmptyState(
                                icon = Icons.Rounded.Search,
                                title = "搜索书库"
                            )
                        }
                    }
                }
            }
        } else if (!isSearching && visibleTotalCount == 0) {
            SearchNoResultsView(
                engines = externalEngines.take(4),
                onOpenEngine = { engine ->
                    recordRecentQuery(trimmedQuery)
                    val ok = searchService.openInExternalBrowser(
                        context = context,
                        query = trimmedQuery,
                        engineId = engine.id,
                        customEngines = translationSettings.customSearchEngines
                    )
                    if (!ok) {
                        toast.error("无法打开浏览器")
                    }
                },
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            )
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(bottom = 28.dp)
            ) {
                // 1. 书籍分组（无边框平铺）
                if (visibleBooks.isNotEmpty()) {
                    item(key = "sec_books") {
                        LaPlaceSectionLabel(title = "书籍")
                    }
                    items(visibleBooks, key = { "book_${it.book.id}" }) { match ->
                        SearchBookResultRow(
                            book = match.book,
                            query = trimmedQuery,
                            storage = storage,
                            onClick = {
                                recordRecentQuery(trimmedQuery)
                                onOpenBook(match.book.id, match.book.decodedLocation)
                            }
                        )
                    }
                }

                // 2. 笔记分组（左侧色条 + 摘录 + 静谧出处）
                if (visibleNotes.isNotEmpty()) {
                    item(key = "sec_notes") {
                        LaPlaceSectionLabel(title = "笔记")
                    }
                    items(visibleNotes, key = { "note_${it.note.id}" }) { match ->
                        SearchNoteResultRow(
                            match = match,
                            query = trimmedQuery,
                            onClick = {
                                recordRecentQuery(trimmedQuery)
                                onOpenBook(match.note.bookId, BookLocation.decode(match.note.location))
                            }
                        )
                    }
                }

                // 3. 正文分组（按书聚合：每书仅显示一次书名 + 默认 2 条高亮片段 +「更多」）
                if (groupedFullText.isNotEmpty()) {
                    item(key = "sec_fulltext") {
                        LaPlaceSectionLabel(title = "正文")
                    }
                    groupedFullText.forEach { group ->
                        val bookId = group.book.id
                        val isExpanded = bookId in expandedFullTextBookIds
                        val shownMatches = if (isExpanded) group.matches else group.matches.take(2)

                        item(key = "ft_hdr_$bookId") {
                            FullTextBookGroupHeader(
                                book = group.book,
                                hitCount = group.matches.size,
                                storage = storage
                            )
                        }

                        items(
                            items = shownMatches,
                            key = { "ft_${it.book.id}_${it.hit.chapterIndex}_${it.hit.characterOffset}" }
                        ) { match ->
                            FullTextSnippetRow(
                                match = match,
                                onClick = {
                                    recordRecentQuery(trimmedQuery)
                                    onOpenBook(match.book.id, match.hit.location)
                                }
                            )
                        }

                        if (!isExpanded && group.matches.size > 2) {
                            item(key = "ft_more_$bookId") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 50.dp, bottom = 6.dp)
                                ) {
                                    TextButton(
                                        onClick = {
                                            expandedFullTextBookIds = expandedFullTextBookIds + bookId
                                        },
                                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp)
                                    ) {
                                        Text(
                                            text = "更多",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = if (tokens.isEInk) tokens.textPrimary else tokens.accent
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun RecentSearchQueryRow(
    term: String,
    onSelect: () -> Unit,
    onDelete: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(onClick = onSelect)
            .padding(start = 22.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Rounded.History,
            contentDescription = null,
            tint = tokens.textSecondary,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(16.dp))
        Text(
            text = term,
            style = MaterialTheme.typography.bodyLarge,
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        IconButton(
            onClick = onDelete,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "删除",
                tint = tokens.textSecondary,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun SearchBookResultRow(
    book: Book,
    query: String,
    storage: AppStoragePaths,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        BookCoverThumbnail(
            book = book,
            storage = storage,
            showTitleOnDefault = false,
            showAuthorOnDefault = false,
            showFormatBadge = false,
            cornerRadius = 4.dp,
            modifier = Modifier.width(40.dp)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = highlightQueryInText(book.title, query, tokens.accent, tokens.isEInk),
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (book.author.isNotBlank()) {
                Text(
                    text = highlightQueryInText(book.author, query, tokens.accent, tokens.isEInk),
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun SearchNoteResultRow(
    match: NoteSearchMatch,
    query: String,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val note = match.note
    val barColor = remember(note.normalizedColorHex, note.type, tokens.isEInk, tokens.accent) {
        when {
            tokens.isEInk -> tokens.textPrimary
            note.type == NoteType.BOOKMARK -> tokens.accent
            else -> parseHexColor(note.normalizedColorHex, fallback = tokens.accent)
        }
    }
    val displayExcerpt = remember(note.content, note.readerNote, query) {
        val readerAnnotation = note.readerNote?.trim().orEmpty()
        if (readerAnnotation.isNotEmpty() &&
            !note.content.contains(query, ignoreCase = true) &&
            readerAnnotation.contains(query, ignoreCase = true)
        ) {
            readerAnnotation
        } else {
            note.content
        }
    }
    val caption = remember(match.bookTitle, note.chapter) {
        if (note.chapter.isNotBlank()) {
            "${match.bookTitle} · ${note.chapter}"
        } else {
            match.bookTitle
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 10.dp)
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(barColor)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Text(
                text = highlightQueryInText(displayExcerpt, query, tokens.accent, tokens.isEInk),
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontSize = 15.sp,
                    lineHeight = 22.sp
                ),
                color = tokens.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = caption,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = tokens.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun FullTextBookGroupHeader(
    book: Book,
    hitCount: Int,
    storage: AppStoragePaths
) {
    val tokens = LocalLaPlaceTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        BookCoverThumbnail(
            book = book,
            storage = storage,
            showTitleOnDefault = false,
            showAuthorOnDefault = false,
            showFormatBadge = false,
            cornerRadius = 3.dp,
            modifier = Modifier.width(28.dp)
        )
        Text(
            text = book.title,
            style = MaterialTheme.typography.bodyLarge,
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Text(
            text = "$hitCount 处",
            style = MaterialTheme.typography.bodySmall.tabular().copy(fontSize = 13.sp),
            color = tokens.textSecondary,
            maxLines = 1
        )
    }
}

@Composable
private fun FullTextSnippetRow(
    match: BookFullTextSearchMatch,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val hit = match.hit

    val highlightedSnippet = remember(
        hit.snippet,
        hit.matchStartInSnippet,
        hit.matchEndInSnippet,
        tokens.accent,
        tokens.isEInk
    ) {
        buildAnnotatedString {
            append(hit.snippet)
            val start = hit.matchStartInSnippet.coerceIn(0, hit.snippet.length)
            val end = hit.matchEndInSnippet.coerceIn(start, hit.snippet.length)
            if (start < end) {
                addStyle(
                    SpanStyle(
                        color = if (tokens.isEInk) Color.Unspecified else tokens.accent,
                        fontWeight = FontWeight.SemiBold,
                        textDecoration = if (tokens.isEInk) TextDecoration.Underline else TextDecoration.None
                    ),
                    start,
                    end
                )
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = 62.dp, end = 20.dp, top = 7.dp, bottom = 7.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = highlightedSnippet,
            style = MaterialTheme.typography.bodyMedium.copy(
                fontSize = 15.sp,
                lineHeight = 22.sp
            ),
            color = tokens.textPrimary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        if (hit.chapterTitle.isNotBlank()) {
            Text(
                text = hit.chapterTitle,
                style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                color = tokens.textSecondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchNoResultsView(
    engines: List<SearchEngineConfig>,
    onOpenEngine: (SearchEngineConfig) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val badgeBg = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }

    Column(
        modifier = modifier.padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(84.dp)
                .clip(CircleShape)
                .background(badgeBg)
                .then(
                    if (tokens.isEInk) Modifier.border(1.25.dp, tokens.hairline, CircleShape) else Modifier
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = null,
                tint = if (tokens.isEInk) tokens.textPrimary else tokens.textSecondary,
                modifier = Modifier.size(40.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = "无结果",
            style = MaterialTheme.typography.bodyLarge,
            color = tokens.textSecondary
        )

        if (engines.isNotEmpty()) {
            Spacer(modifier = Modifier.height(28.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                engines.forEach { engine ->
                    Surface(
                        onClick = { onOpenEngine(engine) },
                        shape = CircleShape,
                        color = if (tokens.isEInk) {
                            tokens.surfaceCanvas
                        } else {
                            MaterialTheme.colorScheme.surfaceContainerLow
                        },
                        border = BorderStroke(
                            width = if (tokens.isEInk) 1.25.dp else 1.dp,
                            color = tokens.hairline
                        ),
                        tonalElevation = 0.dp,
                        shadowElevation = 0.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 36.dp)
                                .padding(horizontal = 14.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(5.dp)
                        ) {
                            Text(
                                text = engine.name,
                                style = MaterialTheme.typography.labelLarge,
                                color = tokens.textPrimary,
                                maxLines = 1
                            )
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.OpenInNew,
                                contentDescription = null,
                                tint = tokens.textSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun highlightQueryInText(
    text: String,
    query: String,
    accent: Color,
    isEInk: Boolean
): AnnotatedString = buildAnnotatedString {
    append(text)
    if (query.isBlank()) return@buildAnnotatedString
    var startIndex = 0
    while (startIndex < text.length) {
        val found = text.indexOf(query, startIndex = startIndex, ignoreCase = true)
        if (found < 0) break
        val end = (found + query.length).coerceAtMost(text.length)
        addStyle(
            SpanStyle(
                color = if (isEInk) Color.Unspecified else accent,
                fontWeight = FontWeight.SemiBold,
                textDecoration = if (isEInk) TextDecoration.Underline else TextDecoration.None
            ),
            found,
            end
        )
        startIndex = end
    }
}
