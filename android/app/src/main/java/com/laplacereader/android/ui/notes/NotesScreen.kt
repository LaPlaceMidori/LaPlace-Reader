package com.laplacereader.android.ui.notes

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.LibraryBooks
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.automirrored.rounded.StickyNote2
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SelectAll
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.android.designsystem.BookCoverThumbnail
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceEmptyState
import com.laplacereader.android.designsystem.LaPlaceFilterChip
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlacePalettes
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LaPlaceSheetActionRow
import com.laplacereader.android.designsystem.LaPlaceSwitchRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.designsystem.ToastKind
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.android.ui.common.parseHexColor
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookLocation
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.NoteType
import com.laplacereader.services.notes.NotesExportImportService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

private enum class NotesFilterType(val label: String) {
    ALL("全部"),
    HIGHLIGHT("划线"),
    ANNOTATION("批注"),
    BOOKMARK("书签")
}

private enum class NotesSortMode(val label: String) {
    LATEST("最新"),
    LOCATION("位置"),
    COLOR("颜色")
}

private data class ExportPayloadState(
    val selectedBook: Book?,
    val selectedBookNotes: List<BookNote>,
    val allBooksWithNotes: List<Pair<Book, List<BookNote>>>
)

/**
 * 读书笔记主页面（v2 极简原生 Android 15 风格）：
 * - 默认呈现按书归类的无边框书目列表，点击书籍钻取单书笔记流（支持系统返回键）；
 * - 单条笔记仅保留左侧高亮色条、衬线体摘录、读者批注与简洁日期，无多余工具栏；
 * - 单击笔记唤起底部操作面板（色点切换 + 原文 / 批注 / 分享 / 复制 / 删除），长按进入多选上下文操作栏；
 * - 筛选、导出、导入与批注编辑全部以原生 `LaPlaceModalSheet` 承载。
 */
@Composable
fun NotesScreen(
    books: List<Book>,
    bookNoteRepository: BookNoteRepository,
    storage: AppStoragePaths,
    notesExportService: NotesExportImportService,
    onOpenBookAtLocation: (Long, BookLocation) -> Unit,
    onShareExcerpt: (Book, BookNote) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val allNotes by remember(bookNoteRepository) {
        bookNoteRepository.observeAll()
    }.collectAsState(initial = emptyList())

    var selectedBookId by remember { mutableStateOf<Long?>(null) }
    var viewAllTimeline by remember { mutableStateOf(false) }
    var showBooksWithoutNotes by remember { mutableStateOf(false) }

    var isSearchActive by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    var selectedTypeFilter by remember { mutableStateOf(NotesFilterType.ALL) }
    var selectedColorHex by remember { mutableStateOf<String?>(null) }
    var sortMode by remember { mutableStateOf(NotesSortMode.LATEST) }

    var isSelectMode by remember { mutableStateOf(false) }
    var selectedNoteIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    var activeActionNoteId by remember { mutableStateOf<Long?>(null) }
    var editingNote by remember { mutableStateOf<BookNote?>(null) }
    var showFilterSheet by remember { mutableStateOf(false) }
    var exportPayload by remember { mutableStateOf<ExportPayloadState?>(null) }
    var showImportSheet by remember { mutableStateOf(false) }

    val activeBooks = remember(books) { books.filter { !it.isDeleted } }
    val booksById = remember(activeBooks) { activeBooks.associateBy { it.id } }

    val noteCountsByBook = remember(allNotes) {
        allNotes.groupingBy { it.bookId }.eachCount()
    }
    val latestNoteTimeByBook = remember(allNotes) {
        allNotes.groupBy { it.bookId }.mapValues { (_, list) -> list.maxOfOrNull { it.updateTime } ?: 0L }
    }

    val visibleBooks = remember(
        activeBooks,
        noteCountsByBook,
        latestNoteTimeByBook,
        showBooksWithoutNotes,
        selectedBookId
    ) {
        activeBooks.filter { book ->
            val count = noteCountsByBook[book.id] ?: 0
            showBooksWithoutNotes || count > 0 || book.id == selectedBookId
        }.sortedWith(
            compareByDescending<Book> { (noteCountsByBook[it.id] ?: 0) > 0 }
                .thenByDescending { latestNoteTimeByBook[it.id] ?: 0L }
                .thenByDescending { noteCountsByBook[it.id] ?: 0 }
                .thenByDescending { it.lastReadTime ?: it.updateTime }
        )
    }

    val selectedBook = remember(selectedBookId, booksById) {
        selectedBookId?.let { booksById[it] }
    }

    val activeActionNote = remember(activeActionNoteId, allNotes) {
        activeActionNoteId?.let { id -> allNotes.firstOrNull { it.id == id } }
    }

    val allBooksWithNotes = remember(activeBooks, allNotes) {
        val grouped = allNotes.groupBy { it.bookId }
        activeBooks.mapNotNull { book ->
            val list = grouped[book.id]
            if (list.isNullOrEmpty()) null else (book to list)
        }
    }

    val filteredNotes = remember(
        allNotes,
        selectedBookId,
        selectedTypeFilter,
        selectedColorHex,
        searchQuery,
        sortMode,
        booksById
    ) {
        val q = searchQuery.trim()
        val matching = allNotes.filter { note ->
            if (selectedBookId != null && note.bookId != selectedBookId) return@filter false
            if (selectedBookId == null && !booksById.containsKey(note.bookId)) return@filter false

            when (selectedTypeFilter) {
                NotesFilterType.ALL -> Unit
                NotesFilterType.HIGHLIGHT -> if (note.type == NoteType.BOOKMARK) return@filter false
                NotesFilterType.ANNOTATION -> if (note.readerNote.isNullOrBlank()) return@filter false
                NotesFilterType.BOOKMARK -> if (note.type != NoteType.BOOKMARK) return@filter false
            }

            if (selectedColorHex != null) {
                if (note.type == NoteType.BOOKMARK) return@filter false
                if (!note.normalizedColorHex.equals(selectedColorHex, ignoreCase = true)) return@filter false
            }

            if (q.isEmpty()) return@filter true
            val bookTitle = booksById[note.bookId]?.title.orEmpty()
            note.content.contains(q, ignoreCase = true) ||
                note.chapter.contains(q, ignoreCase = true) ||
                (note.readerNote?.contains(q, ignoreCase = true) == true) ||
                bookTitle.contains(q, ignoreCase = true)
        }

        when (sortMode) {
            NotesSortMode.LATEST -> matching.sortedWith(
                compareByDescending<BookNote> { it.updateTime }.thenByDescending { it.createTime }
            )
            NotesSortMode.LOCATION -> matching.sortedWith(
                compareBy<BookNote>(
                    { BookLocation.decode(it.location)?.safeChapterIndex ?: Int.MAX_VALUE },
                    { BookLocation.decode(it.location)?.safeCharacterOffset ?: Int.MAX_VALUE },
                    { it.createTime }
                )
            )
            NotesSortMode.COLOR -> {
                val colorOrder = LaPlacePalettes.highlightPresets.mapIndexed { idx, preset ->
                    preset.hex.uppercase() to idx
                }.toMap()
                matching.sortedWith(
                    compareBy<BookNote>(
                        { if (it.type == NoteType.BOOKMARK) Int.MAX_VALUE else (colorOrder[it.normalizedColorHex.uppercase()] ?: 99) },
                        { -it.updateTime }
                    )
                )
            }
        }
    }

    val hasActiveFilters = selectedTypeFilter != NotesFilterType.ALL || selectedColorHex != null

    // 清理已不存在的选中 ID
    LaunchedEffect(filteredNotes) {
        if (isSelectMode) {
            val validIds = filteredNotes.mapTo(HashSet()) { it.id }
            val pruned = selectedNoteIds.filterTo(HashSet()) { it in validIds }
            if (pruned.size != selectedNoteIds.size) {
                selectedNoteIds = pruned
                if (pruned.isEmpty()) {
                    isSelectMode = false
                }
            }
        }
    }

    fun exitSelectMode() {
        isSelectMode = false
        selectedNoteIds = emptySet()
    }

    fun deleteNotesWithUndo(targets: List<BookNote>) {
        if (targets.isEmpty()) return
        val ids = targets.map { it.id }
        val count = targets.size
        scope.launch {
            withContext(Dispatchers.IO) {
                bookNoteRepository.deleteBatch(ids)
            }
            toast.show(
                text = if (count == 1) "已删除" else "已删除 $count 条",
                kind = ToastKind.INFO,
                durationMillis = 4000L,
                actionLabel = "撤销",
                onAction = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            targets.forEach { restored ->
                                bookNoteRepository.insert(restored.copy(id = 0L))
                            }
                        }
                    }
                }
            )
        }
    }

    fun openDefaultExport() {
        exportPayload = ExportPayloadState(
            selectedBook = selectedBook,
            selectedBookNotes = if (selectedBook != null) filteredNotes else emptyList(),
            allBooksWithNotes = allBooksWithNotes
        )
    }

    fun openSelectedExport() {
        val picked = filteredNotes.filter { it.id in selectedNoteIds }
        if (picked.isEmpty()) return
        val grouped = picked.groupBy { it.bookId }.mapNotNull { (bookId, list) ->
            booksById[bookId]?.let { it to list }
        }
        val singleBook = if (grouped.size == 1) grouped.first().first else null
        exportPayload = ExportPayloadState(
            selectedBook = singleBook,
            selectedBookNotes = if (singleBook != null) picked else emptyList(),
            allBooksWithNotes = grouped
        )
        exitSelectMode()
    }

    fun shareSelectedNotes() {
        val picked = filteredNotes.filter { it.id in selectedNoteIds }
        if (picked.isEmpty()) return
        if (picked.size == 1) {
            val single = picked.first()
            val owner = booksById[single.bookId]
            if (owner != null) {
                exitSelectMode()
                onShareExcerpt(owner, single)
                return
            }
        }
        val text = picked.joinToString("\n\n") { note ->
            buildString {
                val title = booksById[note.bookId]?.title
                if (!title.isNullOrBlank()) {
                    append("《$title》\n")
                }
                append(note.content.ifBlank { note.chapter.ifBlank { "书签" } })
                val thought = note.readerNote?.trim().orEmpty()
                if (thought.isNotEmpty()) {
                    append("\n想法：$thought")
                }
            }
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, text)
        }
        val chooser = Intent.createChooser(intent, "分享笔记").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(chooser) }
        exitSelectMode()
    }

    fun copySingleNote(note: BookNote) {
        val copied = buildString {
            append(note.content.ifBlank { note.chapter.ifBlank { "书签" } })
            val comment = note.readerNote?.trim().orEmpty()
            if (comment.isNotEmpty()) {
                append("\n\n")
                append(comment)
            }
        }
        copyTextToClipboard(context, "读书笔记", copied)
        toast.success("已复制")
    }

    fun handleNoteClick(note: BookNote) {
        if (isSelectMode) {
            val next = if (note.id in selectedNoteIds) {
                selectedNoteIds - note.id
            } else {
                selectedNoteIds + note.id
            }
            selectedNoteIds = next
            if (next.isEmpty()) {
                isSelectMode = false
            }
        } else {
            activeActionNoteId = note.id
        }
    }

    fun handleNoteLongClick(note: BookNote) {
        if (!isSelectMode) {
            isSelectMode = true
            selectedNoteIds = setOf(note.id)
        } else {
            selectedNoteIds = selectedNoteIds + note.id
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        val isWideLayout = maxWidth >= 720.dp

        // 手机端系统返回键：多选 -> 搜索 -> 单书/时间线返回书目
        BackHandler(
            enabled = isSelectMode || isSearchActive || (!isWideLayout && (selectedBookId != null || viewAllTimeline))
        ) {
            when {
                isSelectMode -> exitSelectMode()
                isSearchActive -> {
                    isSearchActive = false
                    searchQuery = ""
                }
                selectedBookId != null -> selectedBookId = null
                viewAllTimeline -> viewAllTimeline = false
            }
        }

        if (isWideLayout) {
            Row(modifier = Modifier.fillMaxSize()) {
                // 左侧极简书目栏
                NotesWideBookPane(
                    books = visibleBooks,
                    noteCountsByBook = noteCountsByBook,
                    totalNoteCount = allNotes.count { booksById.containsKey(it.bookId) },
                    selectedBookId = selectedBookId,
                    storage = storage,
                    onSelectBook = { nextId ->
                        exitSelectMode()
                        selectedBookId = nextId
                    },
                    modifier = Modifier
                        .width(284.dp)
                        .fillMaxHeight()
                )

                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(if (tokens.isEInk) 1.25.dp else 0.6.dp)
                        .background(tokens.hairline)
                )

                // 右侧笔记流
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    if (isSelectMode) {
                        NotesSelectTopBar(
                            selectedCount = selectedNoteIds.size,
                            allSelected = filteredNotes.isNotEmpty() && selectedNoteIds.size >= filteredNotes.size,
                            onExit = ::exitSelectMode,
                            onToggleSelectAll = {
                                selectedNoteIds = if (selectedNoteIds.size >= filteredNotes.size) {
                                    emptySet()
                                } else {
                                    filteredNotes.mapTo(HashSet()) { it.id }
                                }
                                if (selectedNoteIds.isEmpty()) isSelectMode = false
                            }
                        )
                    } else if (isSearchActive) {
                        NotesSearchTopBar(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            onClose = {
                                isSearchActive = false
                                searchQuery = ""
                            }
                        )
                    } else {
                        NotesDrillTopBar(
                            title = selectedBook?.title ?: "全部笔记",
                            showBack = false,
                            hasActiveFilters = hasActiveFilters,
                            canExport = filteredNotes.isNotEmpty() || allBooksWithNotes.isNotEmpty(),
                            canImport = activeBooks.isNotEmpty(),
                            onBack = {},
                            onOpenSearch = { isSearchActive = true },
                            onOpenFilter = { showFilterSheet = true },
                            onOpenExport = ::openDefaultExport,
                            onOpenImport = { showImportSheet = true }
                        )
                    }

                    NotesStreamBody(
                        notes = filteredNotes,
                        booksById = booksById,
                        showBookTitle = selectedBookId == null,
                        isSelectMode = isSelectMode,
                        selectedNoteIds = selectedNoteIds,
                        hasActiveFilters = hasActiveFilters || searchQuery.isNotBlank(),
                        onResetFilters = {
                            selectedTypeFilter = NotesFilterType.ALL
                            selectedColorHex = null
                            searchQuery = ""
                        },
                        onNoteClick = ::handleNoteClick,
                        onNoteLongClick = ::handleNoteLongClick,
                        modifier = Modifier.weight(1f)
                    )

                    AnimatedVisibility(visible = isSelectMode) {
                        NotesSelectBottomBar(
                            onExport = ::openSelectedExport,
                            onShare = ::shareSelectedNotes,
                            onDelete = {
                                val targets = filteredNotes.filter { it.id in selectedNoteIds }
                                exitSelectMode()
                                deleteNotesWithUndo(targets)
                            }
                        )
                    }
                }
            }
        } else {
            // 手机单栏：书籍列表 <-> 单书笔记 / 全部时间线
            val showingNotesStream = selectedBookId != null || viewAllTimeline || (isSearchActive && searchQuery.isNotBlank())

            if (!showingNotesStream) {
                val listState = rememberLazyListState()
                val showCollapsedTitle by remember {
                    derivedStateOf {
                        listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 72
                    }
                }
                val titleAlpha by animateFloatAsState(
                    targetValue = if (showCollapsedTitle) 1f else 0f,
                    animationSpec = if (tokens.reduceMotion) snap() else tween(160),
                    label = "notesCollapsedTitleAlpha"
                )

                Column(modifier = Modifier.fillMaxSize()) {
                    if (isSearchActive) {
                        NotesSearchTopBar(
                            query = searchQuery,
                            onQueryChange = { searchQuery = it },
                            onClose = {
                                isSearchActive = false
                                searchQuery = ""
                            }
                        )
                    } else {
                        NotesRootTopBar(
                            collapsedTitleAlpha = titleAlpha,
                            hasActiveFilters = hasActiveFilters,
                            canExport = allBooksWithNotes.isNotEmpty(),
                            canImport = activeBooks.isNotEmpty(),
                            onOpenSearch = { isSearchActive = true },
                            onOpenFilter = { showFilterSheet = true },
                            onOpenTimeline = { viewAllTimeline = true },
                            onOpenExport = ::openDefaultExport,
                            onOpenImport = { showImportSheet = true }
                        )
                    }

                    if (visibleBooks.isEmpty()) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            if (!isSearchActive) {
                                Text(
                                    text = "笔记",
                                    style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Medium),
                                    color = tokens.textPrimary,
                                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth(),
                                contentAlignment = Alignment.Center
                            ) {
                                LaPlaceEmptyState(
                                    icon = Icons.AutoMirrored.Rounded.StickyNote2,
                                    title = "暂无笔记"
                                )
                            }
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(bottom = 20.dp)
                        ) {
                            if (!isSearchActive) {
                                item(key = "large_title") {
                                    Text(
                                        text = "笔记",
                                        style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Medium),
                                        color = tokens.textPrimary,
                                        modifier = Modifier.padding(
                                            start = 16.dp,
                                            end = 16.dp,
                                            top = 4.dp,
                                            bottom = 12.dp
                                        )
                                    )
                                }
                            }

                            itemsIndexed(visibleBooks, key = { _, book -> book.id }) { _, book ->
                                NotesBookRow(
                                    book = book,
                                    noteCount = noteCountsByBook[book.id] ?: 0,
                                    storage = storage,
                                    onClick = {
                                        selectedBookId = book.id
                                    }
                                )
                            }
                        }
                    }
                }
            } else {
                // 单书笔记 / 全部时间线 / 搜索结果流
                Column(modifier = Modifier.fillMaxSize()) {
                    when {
                        isSelectMode -> {
                            NotesSelectTopBar(
                                selectedCount = selectedNoteIds.size,
                                allSelected = filteredNotes.isNotEmpty() && selectedNoteIds.size >= filteredNotes.size,
                                onExit = ::exitSelectMode,
                                onToggleSelectAll = {
                                    selectedNoteIds = if (selectedNoteIds.size >= filteredNotes.size) {
                                        emptySet()
                                    } else {
                                        filteredNotes.mapTo(HashSet()) { it.id }
                                    }
                                    if (selectedNoteIds.isEmpty()) isSelectMode = false
                                }
                            )
                        }
                        isSearchActive -> {
                            NotesSearchTopBar(
                                query = searchQuery,
                                onQueryChange = { searchQuery = it },
                                onClose = {
                                    isSearchActive = false
                                    searchQuery = ""
                                }
                            )
                        }
                        else -> {
                            NotesDrillTopBar(
                                title = selectedBook?.title ?: "全部笔记",
                                showBack = true,
                                hasActiveFilters = hasActiveFilters,
                                canExport = filteredNotes.isNotEmpty() || allBooksWithNotes.isNotEmpty(),
                                canImport = activeBooks.isNotEmpty(),
                                onBack = {
                                    selectedBookId = null
                                    viewAllTimeline = false
                                },
                                onOpenSearch = { isSearchActive = true },
                                onOpenFilter = { showFilterSheet = true },
                                onOpenExport = ::openDefaultExport,
                                onOpenImport = null
                            )
                        }
                    }

                    NotesStreamBody(
                        notes = filteredNotes,
                        booksById = booksById,
                        showBookTitle = selectedBookId == null,
                        isSelectMode = isSelectMode,
                        selectedNoteIds = selectedNoteIds,
                        hasActiveFilters = hasActiveFilters || searchQuery.isNotBlank(),
                        onResetFilters = {
                            selectedTypeFilter = NotesFilterType.ALL
                            selectedColorHex = null
                            searchQuery = ""
                        },
                        onNoteClick = ::handleNoteClick,
                        onNoteLongClick = ::handleNoteLongClick,
                        modifier = Modifier.weight(1f)
                    )

                    AnimatedVisibility(visible = isSelectMode) {
                        NotesSelectBottomBar(
                            onExport = ::openSelectedExport,
                            onShare = ::shareSelectedNotes,
                            onDelete = {
                                val targets = filteredNotes.filter { it.id in selectedNoteIds }
                                exitSelectMode()
                                deleteNotesWithUndo(targets)
                            }
                        )
                    }
                }
            }
        }
    }

    // 单条笔记操作面板（5 色点 + 5 原生操作行）
    activeActionNote?.let { note ->
        NoteActionSheet(
            note = note,
            onDismiss = { activeActionNoteId = null },
            onChangeColor = { hex ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        bookNoteRepository.update(
                            note.copy(
                                colorHex = hex,
                                updateTime = System.currentTimeMillis()
                            )
                        )
                    }
                }
            },
            onOpenOriginal = {
                activeActionNoteId = null
                val loc = BookLocation.decode(note.location) ?: BookLocation()
                onOpenBookAtLocation(note.bookId, loc)
            },
            onEditAnnotation = {
                activeActionNoteId = null
                editingNote = note
            },
            onShare = {
                activeActionNoteId = null
                val owner = booksById[note.bookId]
                if (owner != null) {
                    onShareExcerpt(owner, note)
                } else {
                    toast.warning("无法分享")
                }
            },
            onCopy = {
                activeActionNoteId = null
                copySingleNote(note)
            },
            onDelete = {
                activeActionNoteId = null
                deleteNotesWithUndo(listOf(note))
            }
        )
    }

    // 批注编辑面板（LaPlaceModalSheet）
    editingNote?.let { note ->
        NoteEditorSheet(
            note = note,
            onDismiss = { editingNote = null },
            onSave = { updated ->
                scope.launch {
                    withContext(Dispatchers.IO) {
                        bookNoteRepository.update(updated)
                    }
                    toast.success("已保存")
                    editingNote = null
                }
            }
        )
    }

    // 筛选面板
    if (showFilterSheet) {
        NotesFilterSheet(
            selectedColorHex = selectedColorHex,
            onSelectColorHex = { selectedColorHex = it },
            selectedType = selectedTypeFilter,
            onSelectType = { selectedTypeFilter = it },
            sortMode = sortMode,
            onSelectSort = { sortMode = it },
            showBooksWithoutNotes = showBooksWithoutNotes,
            onToggleShowBooksWithoutNotes = { showBooksWithoutNotes = it },
            viewAllTimeline = viewAllTimeline,
            onToggleViewAllTimeline = { enabled ->
                viewAllTimeline = enabled
                if (enabled) selectedBookId = null
            },
            onReset = {
                selectedColorHex = null
                selectedTypeFilter = NotesFilterType.ALL
                sortMode = NotesSortMode.LATEST
            },
            onDismiss = { showFilterSheet = false }
        )
    }

    // 导出面板
    exportPayload?.let { payload ->
        NotesExportSheet(
            selectedBook = payload.selectedBook,
            selectedBookNotes = payload.selectedBookNotes,
            allBooksWithNotes = payload.allBooksWithNotes,
            notesExportService = notesExportService,
            onDismiss = { exportPayload = null }
        )
    }

    // 导入面板
    if (showImportSheet) {
        NotesImportSheet(
            books = activeBooks,
            initialTargetBook = selectedBook ?: visibleBooks.firstOrNull(),
            bookNoteRepository = bookNoteRepository,
            notesExportService = notesExportService,
            onImportCompleted = {},
            onDismiss = { showImportSheet = false },
            storage = storage
        )
    }
}

@Composable
private fun NotesRootTopBar(
    collapsedTitleAlpha: Float,
    hasActiveFilters: Boolean,
    canExport: Boolean,
    canImport: Boolean,
    onOpenSearch: () -> Unit,
    onOpenFilter: () -> Unit,
    onOpenTimeline: () -> Unit,
    onOpenExport: () -> Unit,
    onOpenImport: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    var overflowExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(start = 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "笔记",
            style = MaterialTheme.typography.titleLarge,
            color = tokens.textPrimary,
            maxLines = 1,
            modifier = Modifier
                .weight(1f)
                .alpha(collapsedTitleAlpha)
        )

        IconButton(onClick = onOpenSearch) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = "搜索",
                tint = tokens.textPrimary
            )
        }

        FilterIconButton(
            hasActiveFilters = hasActiveFilters,
            onClick = onOpenFilter
        )

        Box {
            IconButton(onClick = { overflowExpanded = true }) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多",
                    tint = tokens.textPrimary
                )
            }
            DropdownMenu(
                expanded = overflowExpanded,
                onDismissRequest = { overflowExpanded = false },
                containerColor = if (tokens.isEInk) {
                    tokens.surfaceCanvas
                } else {
                    MaterialTheme.colorScheme.surfaceContainerHigh
                }
            ) {
                DropdownMenuItem(
                    text = { Text("全部时间线", style = MaterialTheme.typography.bodyLarge, color = tokens.textPrimary) },
                    onClick = {
                        overflowExpanded = false
                        onOpenTimeline()
                    }
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "导出",
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (canExport) tokens.textPrimary else tokens.textTertiary
                        )
                    },
                    enabled = canExport,
                    onClick = {
                        overflowExpanded = false
                        onOpenExport()
                    }
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            text = "导入",
                            style = MaterialTheme.typography.bodyLarge,
                            color = if (canImport) tokens.textPrimary else tokens.textTertiary
                        )
                    },
                    enabled = canImport,
                    onClick = {
                        overflowExpanded = false
                        onOpenImport()
                    }
                )
            }
        }
    }
}

@Composable
private fun NotesDrillTopBar(
    title: String,
    showBack: Boolean,
    hasActiveFilters: Boolean,
    canExport: Boolean,
    canImport: Boolean,
    onBack: () -> Unit,
    onOpenSearch: () -> Unit,
    onOpenFilter: () -> Unit,
    onOpenExport: () -> Unit,
    onOpenImport: (() -> Unit)?
) {
    val tokens = LocalLaPlaceTokens.current
    var overflowExpanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(start = if (showBack) 4.dp else 16.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showBack) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = tokens.textPrimary
                )
            }
        }

        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .padding(end = 4.dp)
        )

        IconButton(onClick = onOpenSearch) {
            Icon(
                imageVector = Icons.Rounded.Search,
                contentDescription = "搜索",
                tint = tokens.textPrimary
            )
        }

        FilterIconButton(
            hasActiveFilters = hasActiveFilters,
            onClick = onOpenFilter
        )

        if (onOpenImport != null) {
            Box {
                IconButton(onClick = { overflowExpanded = true }) {
                    Icon(
                        imageVector = Icons.Rounded.MoreVert,
                        contentDescription = "更多",
                        tint = tokens.textPrimary
                    )
                }
                DropdownMenu(
                    expanded = overflowExpanded,
                    onDismissRequest = { overflowExpanded = false },
                    containerColor = if (tokens.isEInk) {
                        tokens.surfaceCanvas
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerHigh
                    }
                ) {
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "导出",
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (canExport) tokens.textPrimary else tokens.textTertiary
                            )
                        },
                        enabled = canExport,
                        onClick = {
                            overflowExpanded = false
                            onOpenExport()
                        }
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = "导入",
                                style = MaterialTheme.typography.bodyLarge,
                                color = if (canImport) tokens.textPrimary else tokens.textTertiary
                            )
                        },
                        enabled = canImport,
                        onClick = {
                            overflowExpanded = false
                            onOpenImport()
                        }
                    )
                }
            }
        } else {
            IconButton(
                onClick = onOpenExport,
                enabled = canExport
            ) {
                Icon(
                    imageVector = Icons.Rounded.FileDownload,
                    contentDescription = "导出",
                    tint = if (canExport) tokens.textPrimary else tokens.textTertiary
                )
            }
        }
    }
}

@Composable
private fun NotesSearchTopBar(
    query: String,
    onQueryChange: (String) -> Unit,
    onClose: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onClose) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "关闭搜索",
                tint = tokens.textPrimary
            )
        }

        Box(
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 4.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (query.isEmpty()) {
                Text(
                    text = "搜索笔记",
                    style = MaterialTheme.typography.bodyLarge,
                    color = tokens.textTertiary,
                    maxLines = 1
                )
            }
            BasicTextField(
                value = query,
                onValueChange = onQueryChange,
                singleLine = true,
                textStyle = MaterialTheme.typography.bodyLarge.copy(color = tokens.textPrimary),
                cursorBrush = SolidColor(tokens.accent),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focusRequester)
            )
        }

        if (query.isNotEmpty()) {
            IconButton(onClick = { onQueryChange("") }) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "清除",
                    tint = tokens.textSecondary
                )
            }
        }
    }
}

@Composable
private fun NotesSelectTopBar(
    selectedCount: Int,
    allSelected: Boolean,
    onExit: () -> Unit,
    onToggleSelectAll: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onExit) {
            Icon(
                imageVector = Icons.Rounded.Close,
                contentDescription = "取消",
                tint = tokens.textPrimary
            )
        }
        Text(
            text = "已选 $selectedCount",
            style = MaterialTheme.typography.titleLarge.tabular(),
            color = tokens.textPrimary,
            modifier = Modifier
                .weight(1f)
                .padding(start = 4.dp)
        )
        IconButton(onClick = onToggleSelectAll) {
            Icon(
                imageVector = Icons.Rounded.SelectAll,
                contentDescription = if (allSelected) "取消全选" else "全选",
                tint = if (allSelected) tokens.accent else tokens.textPrimary
            )
        }
    }
}

@Composable
private fun NotesSelectBottomBar(
    onExport: () -> Unit,
    onShare: () -> Unit,
    onDelete: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val bgColor = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainer
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        if (tokens.isEInk) {
            LaPlaceDivider()
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(76.dp)
                .background(bgColor)
                .padding(horizontal = 24.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceAround
        ) {
            SelectActionButton(
                icon = Icons.Rounded.FileDownload,
                label = "导出",
                tint = tokens.textPrimary,
                onClick = onExport
            )
            SelectActionButton(
                icon = Icons.Rounded.Share,
                label = "分享",
                tint = tokens.textPrimary,
                onClick = onShare
            )
            SelectActionButton(
                icon = Icons.Rounded.Delete,
                label = "删除",
                tint = tokens.resolveTint(tokens.danger),
                onClick = onDelete
            )
        }
    }
}

@Composable
private fun SelectActionButton(
    icon: ImageVector,
    label: String,
    tint: Color,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .widthIn(min = 72.dp)
            .heightIn(min = 56.dp)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = tint,
            maxLines = 1
        )
    }
}

@Composable
private fun FilterIconButton(
    hasActiveFilters: Boolean,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    IconButton(onClick = onClick) {
        Box {
            Icon(
                imageVector = Icons.Rounded.FilterList,
                contentDescription = "筛选",
                tint = if (hasActiveFilters) tokens.accent else tokens.textPrimary
            )
            if (hasActiveFilters) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(tokens.accent)
                )
            }
        }
    }
}

@Composable
private fun NotesBookRow(
    book: Book,
    noteCount: Int,
    storage: AppStoragePaths,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 84.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        BookCoverThumbnail(
            book = book,
            storage = storage,
            cornerRadius = 6.dp,
            showTitleOnDefault = true,
            showAuthorOnDefault = false,
            showFormatBadge = false,
            modifier = Modifier.width(46.dp)
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = book.title,
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "$noteCount 条",
                style = MaterialTheme.typography.bodyMedium.tabular(),
                color = tokens.textSecondary,
                maxLines = 1
            )
        }

        Icon(
            imageVector = Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = tokens.textTertiary,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun NotesWideBookPane(
    books: List<Book>,
    noteCountsByBook: Map<Long, Int>,
    totalNoteCount: Int,
    selectedBookId: Long?,
    storage: AppStoragePaths,
    onSelectBook: (Long?) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    Column(
        modifier = modifier.background(tokens.surfaceCanvas)
    ) {
        Text(
            text = "笔记",
            style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Medium),
            color = tokens.textPrimary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 12.dp)
        )

        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(bottom = 16.dp)
        ) {
            item(key = "wide_all_books") {
                val isSelected = selectedBookId == null
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .background(
                            if (isSelected) tokens.accentSoftFill else Color.Transparent
                        )
                        .clickable { onSelectBook(null) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.LibraryBooks,
                        contentDescription = null,
                        tint = if (isSelected) tokens.accent else tokens.textSecondary,
                        modifier = Modifier.size(22.dp)
                    )
                    Text(
                        text = "全部",
                        style = MaterialTheme.typography.bodyLarge,
                        color = tokens.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "$totalNoteCount",
                        style = MaterialTheme.typography.bodyMedium.tabular(),
                        color = tokens.textSecondary
                    )
                }
            }

            itemsIndexed(books, key = { _, b -> b.id }) { _, book ->
                val isSelected = selectedBookId == book.id
                val count = noteCountsByBook[book.id] ?: 0
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 72.dp)
                        .background(
                            if (isSelected) tokens.accentSoftFill else Color.Transparent
                        )
                        .clickable { onSelectBook(book.id) }
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    BookCoverThumbnail(
                        book = book,
                        storage = storage,
                        cornerRadius = 5.dp,
                        showTitleOnDefault = true,
                        showAuthorOnDefault = false,
                        showFormatBadge = false,
                        modifier = Modifier.width(38.dp)
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            text = book.title,
                            style = MaterialTheme.typography.bodyLarge,
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "$count 条",
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = tokens.textSecondary,
                            maxLines = 1
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NotesStreamBody(
    notes: List<BookNote>,
    booksById: Map<Long, Book>,
    showBookTitle: Boolean,
    isSelectMode: Boolean,
    selectedNoteIds: Set<Long>,
    hasActiveFilters: Boolean,
    onResetFilters: () -> Unit,
    onNoteClick: (BookNote) -> Unit,
    onNoteLongClick: (BookNote) -> Unit,
    modifier: Modifier = Modifier
) {
    if (notes.isEmpty()) {
        Box(
            modifier = modifier.fillMaxWidth(),
            contentAlignment = Alignment.Center
        ) {
            LaPlaceEmptyState(
                icon = Icons.AutoMirrored.Rounded.StickyNote2,
                title = "暂无笔记",
                actionLabel = if (hasActiveFilters) "重置" else null,
                onAction = if (hasActiveFilters) onResetFilters else null
            )
        }
    } else {
        LazyColumn(
            modifier = modifier.fillMaxWidth(),
            contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)
        ) {
            itemsIndexed(notes, key = { _, note -> note.id }) { index, note ->
                if (index > 0) {
                    LaPlaceDivider(
                        modifier = Modifier.padding(horizontal = 20.dp)
                    )
                }
                NoteStreamRow(
                    note = note,
                    bookTitle = if (showBookTitle) booksById[note.bookId]?.title else null,
                    isSelectMode = isSelectMode,
                    isSelected = note.id in selectedNoteIds,
                    onClick = { onNoteClick(note) },
                    onLongClick = { onNoteLongClick(note) }
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteStreamRow(
    note: BookNote,
    bookTitle: String?,
    isSelectMode: Boolean,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val barColor = remember(note.normalizedColorHex, note.type, tokens.isEInk, tokens.accent) {
        resolveHighlightBarColor(note, tokens.isEInk, tokens.accent, tokens.textPrimary)
    }

    val rowBg = when {
        !isSelected -> Color.Transparent
        tokens.isEInk -> tokens.surfaceInset
        else -> tokens.accentSoftFill
    }

    val quoteText = note.content.ifBlank { note.chapter.ifBlank { "书签" } }
    val thoughtText = note.readerNote?.trim().orEmpty()
    val metaLine = remember(note.updateTime, note.type, bookTitle) {
        val dateText = formatNoteDateCompactZh(note.updateTime)
        buildString {
            if (!bookTitle.isNullOrBlank()) {
                append(bookTitle)
                append(" · ")
            }
            if (note.type == NoteType.BOOKMARK) {
                append("书签 · ")
            }
            append(dateText)
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowBg)
            .combinedClickable(
                onClick = onClick,
                onLongClick = onLongClick
            )
            .padding(
                start = 20.dp,
                end = if (isSelectMode) 16.dp else 20.dp,
                top = 14.dp,
                bottom = 14.dp
            ),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                Box(
                    modifier = Modifier
                        .padding(vertical = 4.dp)
                        .width(3.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(barColor)
                        .then(
                            if (tokens.isEInk) {
                                Modifier.border(0.75.dp, tokens.textPrimary, RoundedCornerShape(2.dp))
                            } else {
                                Modifier
                            }
                        )
                )
                Text(
                    text = quoteText,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontFamily = FontFamily.Serif,
                        fontSize = 17.sp,
                        lineHeight = 28.sp
                    ),
                    color = tokens.textPrimary,
                    modifier = Modifier.weight(1f)
                )
            }

            if (thoughtText.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text(
                    text = thoughtText,
                    style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 21.sp),
                    color = tokens.textSecondary,
                    modifier = Modifier.padding(start = 14.dp)
                )
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = metaLine,
                style = MaterialTheme.typography.bodySmall.tabular(),
                color = tokens.textTertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 14.dp)
            )
        }

        if (isSelectMode) {
            Box(
                modifier = Modifier
                    .padding(top = 2.dp)
                    .size(24.dp)
                    .clip(CircleShape)
                    .background(if (isSelected) tokens.accent else Color.Transparent)
                    .border(
                        width = 2.dp,
                        color = if (isSelected) tokens.accent else MaterialTheme.colorScheme.outline,
                        shape = CircleShape
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = tokens.onAccent,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun NoteActionSheet(
    note: BookNote,
    onDismiss: () -> Unit,
    onChangeColor: (String) -> Unit,
    onOpenOriginal: () -> Unit,
    onEditAnnotation: () -> Unit,
    onShare: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val barColor = remember(note.normalizedColorHex, note.type, tokens.isEInk, tokens.accent) {
        resolveHighlightBarColor(note, tokens.isEInk, tokens.accent, tokens.textPrimary)
    }

    LaPlaceModalSheet(onDismissRequest = onDismiss) {
        // 摘录预览（最多 2 行）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 24.dp, end = 24.dp, bottom = 16.dp)
                .height(IntrinsicSize.Min),
            horizontalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            Box(
                modifier = Modifier
                    .padding(vertical = 4.dp)
                    .width(3.dp)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor)
            )
            Text(
                text = note.content.ifBlank { note.chapter.ifBlank { "书签" } },
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontFamily = FontFamily.Serif,
                    lineHeight = 25.sp
                ),
                color = tokens.textPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
        }

        // 5 色点（书签除外）
        if (note.type != NoteType.BOOKMARK) {
            HighlightColorDotRow(
                selectedHex = note.normalizedColorHex,
                allowDeselect = false,
                onSelectHex = { hex ->
                    if (hex != null) onChangeColor(hex)
                },
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 16.dp)
            )
        }

        LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp))
        Spacer(Modifier.height(4.dp))

        LaPlaceSheetActionRow(
            icon = Icons.AutoMirrored.Rounded.MenuBook,
            label = "原文",
            onClick = onOpenOriginal
        )
        LaPlaceSheetActionRow(
            icon = Icons.Rounded.Edit,
            label = "批注",
            onClick = onEditAnnotation
        )
        LaPlaceSheetActionRow(
            icon = Icons.Rounded.Share,
            label = "分享",
            onClick = onShare
        )
        LaPlaceSheetActionRow(
            icon = Icons.Rounded.ContentCopy,
            label = "复制",
            onClick = onCopy
        )
        LaPlaceSheetActionRow(
            icon = Icons.Rounded.Delete,
            label = "删除",
            destructive = true,
            onClick = onDelete
        )
    }
}

@Composable
private fun NoteEditorSheet(
    note: BookNote,
    onDismiss: () -> Unit,
    onSave: (BookNote) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    var readerNoteText by remember(note.id) { mutableStateOf(note.readerNote.orEmpty()) }
    var selectedColor by remember(note.id) { mutableStateOf(note.normalizedColorHex) }
    var selectedType by remember(note.id) { mutableStateOf(note.type) }

    val barColor = remember(selectedColor, selectedType, tokens.isEInk, tokens.accent) {
        when {
            tokens.isEInk -> tokens.textPrimary
            selectedType == NoteType.BOOKMARK -> tokens.accent
            else -> parseHexColor(selectedColor, fallback = tokens.accent)
        }
    }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "批注"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // 原文摘录预览
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min),
                horizontalArrangement = Arrangement.spacedBy(11.dp)
            ) {
                Box(
                    modifier = Modifier
                        .padding(vertical = 3.dp)
                        .width(3.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(barColor)
                )
                Text(
                    text = note.content.ifBlank { note.chapter.ifBlank { "书签" } },
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontFamily = FontFamily.Serif,
                        lineHeight = 22.sp
                    ),
                    color = tokens.textSecondary,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
            }

            if (note.type != NoteType.BOOKMARK) {
                HighlightColorDotRow(
                    selectedHex = selectedColor,
                    allowDeselect = false,
                    onSelectHex = { hex ->
                        if (hex != null) selectedColor = hex
                    }
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(NoteType.HIGHLIGHT, NoteType.UNDERLINE, NoteType.WAVE).forEach { type ->
                        LaPlaceFilterChip(
                            label = type.displayName,
                            selected = selectedType == type,
                            onClick = { selectedType = type }
                        )
                    }
                }
            }

            OutlinedTextField(
                value = readerNoteText,
                onValueChange = { readerNoteText = it },
                placeholder = { Text("写下想法…", color = tokens.textTertiary) },
                minLines = 3,
                maxLines = 6,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(LaPlaceRadius.Control),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = tokens.accent,
                    unfocusedBorderColor = tokens.hairline,
                    focusedTextColor = tokens.textPrimary,
                    unfocusedTextColor = tokens.textPrimary,
                    cursorColor = tokens.accent
                )
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = onDismiss,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = CircleShape,
                    border = BorderStroke(if (tokens.isEInk) 1.25.dp else 1.dp, tokens.hairline)
                ) {
                    Text(
                        text = "取消",
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.textPrimary
                    )
                }

                Button(
                    onClick = {
                        val cleaned = readerNoteText.trim().ifEmpty { null }
                        onSave(
                            note.copy(
                                type = selectedType,
                                colorHex = selectedColor,
                                readerNote = cleaned,
                                updateTime = System.currentTimeMillis()
                            )
                        )
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.onAccent
                    ),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                ) {
                    Text(
                        text = "保存",
                        style = MaterialTheme.typography.labelLarge
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NotesFilterSheet(
    selectedColorHex: String?,
    onSelectColorHex: (String?) -> Unit,
    selectedType: NotesFilterType,
    onSelectType: (NotesFilterType) -> Unit,
    sortMode: NotesSortMode,
    onSelectSort: (NotesSortMode) -> Unit,
    showBooksWithoutNotes: Boolean,
    onToggleShowBooksWithoutNotes: (Boolean) -> Unit,
    viewAllTimeline: Boolean,
    onToggleViewAllTimeline: (Boolean) -> Unit,
    onReset: () -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current

    LaPlaceModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 12.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "筛选",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
                TextButton(onClick = onReset) {
                    Text(
                        text = "重置",
                        style = MaterialTheme.typography.labelLarge,
                        color = tokens.accent
                    )
                }
            }

            Text(
                text = "颜色",
                style = MaterialTheme.typography.titleSmall,
                color = tokens.textSecondary,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 4.dp, bottom = 12.dp)
            )
            HighlightColorDotRow(
                selectedHex = selectedColorHex,
                allowDeselect = true,
                onSelectHex = onSelectColorHex,
                modifier = Modifier.padding(horizontal = 24.dp)
            )

            Spacer(Modifier.height(20.dp))

            Text(
                text = "类型",
                style = MaterialTheme.typography.titleSmall,
                color = tokens.textSecondary,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 10.dp)
            )
            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                NotesFilterType.entries.forEach { filter ->
                    LaPlaceFilterChip(
                        label = filter.label,
                        selected = selectedType == filter,
                        onClick = { onSelectType(filter) }
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            Text(
                text = "排序",
                style = MaterialTheme.typography.titleSmall,
                color = tokens.textSecondary,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 4.dp)
            )
            NotesSortMode.entries.forEach { mode ->
                val isSelected = sortMode == mode
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = { onSelectSort(mode) }
                        )
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RadioButton(
                        selected = isSelected,
                        onClick = null,
                        colors = RadioButtonDefaults.colors(
                            selectedColor = tokens.accent,
                            unselectedColor = tokens.textSecondary
                        )
                    )
                    Text(
                        text = mode.label,
                        style = MaterialTheme.typography.bodyLarge,
                        color = tokens.textPrimary
                    )
                }
            }

            Spacer(Modifier.height(8.dp))
            LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp))
            Spacer(Modifier.height(4.dp))

            LaPlaceSwitchRow(
                title = "显示全部书籍",
                checked = showBooksWithoutNotes,
                onCheckedChange = onToggleShowBooksWithoutNotes,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
            LaPlaceSwitchRow(
                title = "全部时间线",
                checked = viewAllTimeline,
                onCheckedChange = onToggleViewAllTimeline,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        }
    }
}

@Composable
private fun HighlightColorDotRow(
    selectedHex: String?,
    allowDeselect: Boolean,
    onSelectHex: (String?) -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val eInkShades = remember {
        listOf(
            Color(0xFF111111),
            Color(0xFF4A4A4A),
            Color(0xFF8A8A8A),
            Color(0xFFC4C4C4),
            Color(0xFFFFFFFF)
        )
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        LaPlacePalettes.highlightPresets.forEachIndexed { idx, preset ->
            val isSelected = selectedHex.equals(preset.hex, ignoreCase = true)
            val fillColor = if (tokens.isEInk) {
                eInkShades[idx % eInkShades.size]
            } else {
                preset.color
            }
            val checkColor = if (fillColor.luminance() > 0.56f) Color(0xFF16181D) else Color.White

            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .clickable(
                        role = Role.RadioButton,
                        onClick = {
                            if (isSelected && allowDeselect) {
                                onSelectHex(null)
                            } else {
                                onSelectHex(preset.hex)
                            }
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
                        .border(
                            width = 2.dp,
                            color = if (isSelected) tokens.textPrimary else Color.Transparent,
                            shape = CircleShape
                        )
                        .padding(4.dp)
                        .clip(CircleShape)
                        .background(fillColor)
                        .then(
                            if (tokens.isEInk) {
                                Modifier.border(1.25.dp, tokens.textPrimary, CircleShape)
                            } else {
                                Modifier
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = preset.name,
                            tint = checkColor,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun resolveHighlightBarColor(
    note: BookNote,
    isEInk: Boolean,
    accent: Color,
    ink: Color
): Color = when {
    isEInk -> ink
    note.type == NoteType.BOOKMARK -> accent
    else -> parseHexColor(note.normalizedColorHex, fallback = accent)
}

private fun formatNoteDateCompactZh(
    epochMillis: Long,
    zoneId: ZoneId = ZoneId.systemDefault()
): String {
    if (epochMillis <= 0L) return ""
    val date = Instant.ofEpochMilli(epochMillis).atZone(zoneId).toLocalDate()
    val today = LocalDate.now(zoneId)
    return if (date.year == today.year) {
        "${date.monthValue}月${date.dayOfMonth}日"
    } else {
        "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
    }
}
