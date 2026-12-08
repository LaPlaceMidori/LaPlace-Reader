package com.laplacereader.android.ui.bookshelf

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Sort
import androidx.compose.material.icons.automirrored.rounded.ViewList
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FloatingActionButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplacereader.android.app.AppContainer
import com.laplacereader.android.designsystem.LaPlaceCard
import com.laplacereader.android.designsystem.LaPlaceConfirmDialog
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceEmptyState
import com.laplacereader.android.designsystem.LaPlaceFilterChip
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlacePalettes
import com.laplacereader.android.designsystem.LaPlaceProgressBar
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LaPlaceSheetActionRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.android.ui.common.colorFromRgbInt
import com.laplacereader.android.ui.notes.NotesExportSheet
import com.laplacereader.core.config.BookshelfViewMode
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookGroup
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookSortField
import com.laplacereader.core.model.BookTag
import com.laplacereader.core.model.ReadingStatusFilter
import com.laplacereader.core.model.SortOrder
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Native Android 15 Material 3 Bookshelf screen faithfully implementing `ui-prototypes-v2/01-bookshelf.html`.
 * Features collapsing large title, single tonal Continue Reading hero card, 4 minimal status filters,
 * 3-column phone grid / borderless list view, ExtendedFAB import sheet, long-press multi-select
 * with thumb-zone action bar, and full-screen [BookDetailScreen] overlay.
 */
@Composable
fun BookshelfScreen(
    container: AppContainer,
    onOpenBook: (Long) -> Unit,
    onOpenGlobalSearch: () -> Unit,
    onOpenSyncSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val books by container.bookRepository.observeAll(includeDeleted = false).collectAsState(initial = emptyList())
    val groups by container.bookGroupRepository.observeAll(includeDeleted = false).collectAsState(initial = emptyList())
    val tags by container.bookTagRepository.observeAll().collectAsState(initial = emptyList())
    val appearance by container.preferences.appearance.collectAsState()
    val dbVersion by container.databaseHelper.changeVersion.collectAsState()

    var bookTagsMap by remember { mutableStateOf<Map<Long, List<BookTag>>>(emptyMap()) }
    fun refreshBookTagsMap() {
        scope.launch {
            bookTagsMap = runCatching {
                container.bookTagRepository.fetchBookIdToTagsMap()
            }.getOrDefault(emptyMap())
        }
    }
    LaunchedEffect(dbVersion, books.size, tags.size) {
        bookTagsMap = runCatching {
            container.bookTagRepository.fetchBookIdToTagsMap()
        }.getOrDefault(emptyMap())
    }

    // Navigation & filter state
    var activeGroupId by remember { mutableStateOf<Long?>(null) }
    var statusFilter by remember { mutableStateOf(ReadingStatusFilter.ALL) }
    var selectedTagId by remember { mutableStateOf<Long?>(null) }
    var overflowExpanded by remember { mutableStateOf(false) }

    // Selection mode state
    var isSelectionMode by remember { mutableStateOf(false) }
    var selectedBookIds by remember { mutableStateOf<Set<Long>>(emptySet()) }

    // Overlays, sheets & confirmations
    var detailBookId by remember { mutableStateOf<Long?>(null) }
    var exportNotesBook by remember { mutableStateOf<Book?>(null) }
    var exportBookNotes by remember { mutableStateOf<List<BookNote>>(emptyList()) }
    var showImportSheet by remember { mutableStateOf(false) }
    var showSortSheet by remember { mutableStateOf(false) }
    var showSyncSheet by remember { mutableStateOf(false) }
    var showGroupsSheet by remember { mutableStateOf(false) }
    var showTagsSheet by remember { mutableStateOf(false) }
    var showCreateGroupSheet by remember { mutableStateOf(false) }
    var folderActionGroup by remember { mutableStateOf<BookGroup?>(null) }
    var renamingGroup by remember { mutableStateOf<BookGroup?>(null) }
    var deletingGroup by remember { mutableStateOf<BookGroup?>(null) }
    var showBatchMoveSheet by remember { mutableStateOf(false) }
    var showBatchTagSheet by remember { mutableStateOf(false) }
    var showBatchStatusSheet by remember { mutableStateOf(false) }
    var showBatchDeleteConfirm by remember { mutableStateOf(false) }

    // Import progress state
    var isImporting by remember { mutableStateOf(false) }
    var importCompleted by remember { mutableIntStateOf(0) }
    var importTotal by remember { mutableIntStateOf(0) }
    var importCurrentName by remember { mutableStateOf("") }

    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    val showCollapsedTitle by remember(appearance.bookshelfViewMode) {
        derivedStateOf {
            if (appearance.bookshelfViewMode == BookshelfViewMode.GRID) {
                gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 96
            } else {
                listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 96
            }
        }
    }

    BackHandler(enabled = detailBookId == null && (isSelectionMode || activeGroupId != null || selectedTagId != null)) {
        when {
            isSelectionMode -> {
                isSelectionMode = false
                selectedBookIds = emptySet()
            }
            selectedTagId != null -> selectedTagId = null
            activeGroupId != null -> activeGroupId = null
        }
    }

    fun runBatchImport(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            isImporting = true
            importCompleted = 0
            importTotal = uris.size
            importCurrentName = ""
            try {
                val report = container.bookImportService.importBooks(
                    context = context,
                    uris = uris,
                    skipDuplicates = true,
                    targetGroupId = activeGroupId ?: 0L,
                    onProgress = { done, total, name ->
                        importCompleted = done
                        importTotal = total
                        importCurrentName = name
                    }
                )
                val importedCount = report.importedBooks.size
                val dupCount = report.skippedDuplicates.size
                val failCount = report.failures.size
                when {
                    importedCount > 0 && failCount == 0 && dupCount == 0 ->
                        toast.success("已导入 $importedCount 本")
                    importedCount > 0 ->
                        toast.info("已导入 $importedCount 本，跳过 $dupCount 本")
                    dupCount > 0 && failCount == 0 ->
                        toast.info("书籍已在书架中")
                    else ->
                        toast.error(report.failures.firstOrNull()?.reason?.take(32) ?: "导入失败")
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                toast.error(t.message?.take(32) ?: "导入失败")
            } finally {
                isImporting = false
            }
        }
    }

    val importFilesLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments()
    ) { uris: List<Uri> ->
        runBatchImport(uris)
    }

    val importFolderLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { treeUri: Uri? ->
        if (treeUri == null) return@rememberLauncherForActivityResult
        scope.launch {
            isImporting = true
            importCompleted = 0
            importTotal = 0
            importCurrentName = ""
            val discoveredUris = try {
                collectBookUrisFromTree(context, treeUri)
            } catch (ce: CancellationException) {
                isImporting = false
                throw ce
            } catch (_: Throwable) {
                emptyList()
            }
            if (discoveredUris.isEmpty()) {
                isImporting = false
                toast.info("未发现可导入书籍")
            } else {
                runBatchImport(discoveredUris)
            }
        }
    }

    val activeGroups = remember(groups) { groups.filter { !it.isDeleted && it.id != 0L } }
    val activeGroup = remember(activeGroups, activeGroupId) {
        activeGroupId?.let { id -> activeGroups.firstOrNull { it.id == id } }
    }
    val selectedTag = remember(tags, selectedTagId) {
        selectedTagId?.let { id -> tags.firstOrNull { it.id == id } }
    }

    LaunchedEffect(activeGroupId, activeGroups) {
        if (activeGroupId != null && activeGroups.none { it.id == activeGroupId }) {
            activeGroupId = null
        }
    }
    LaunchedEffect(selectedTagId, tags) {
        if (selectedTagId != null && tags.none { it.id == selectedTagId }) {
            selectedTagId = null
        }
    }

    val hasActiveFilter = statusFilter != ReadingStatusFilter.ALL || selectedTagId != null
    val booksByGroupId = remember(books) { books.groupBy { it.groupId } }

    val sortedFilteredBooks = remember(
        books,
        activeGroups,
        activeGroupId,
        statusFilter,
        selectedTagId,
        bookTagsMap,
        appearance.sortField,
        appearance.sortOrder
    ) {
        val baseList = when {
            activeGroupId != null -> books.filter { it.groupId == activeGroupId }
            hasActiveFilter -> books
            else -> books.filter { book ->
                book.groupId == 0L || activeGroups.none { it.id == book.groupId }
            }
        }

        val filtered = baseList.filter { book ->
            val matchesStatus = when (statusFilter) {
                ReadingStatusFilter.ALL -> true
                ReadingStatusFilter.READING -> book.isReading
                ReadingStatusFilter.FINISHED -> book.isFinished
                ReadingStatusFilter.UNREAD -> book.isUnread
            }
            if (!matchesStatus) return@filter false

            if (selectedTagId != null) {
                val tagIds = bookTagsMap[book.id].orEmpty().map { it.id }
                if (!tagIds.contains(selectedTagId)) return@filter false
            }
            true
        }

        val comparator: Comparator<Book> = when (appearance.sortField) {
            BookSortField.TITLE -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.title }
            BookSortField.AUTHOR -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.author }
            BookSortField.LAST_READ_TIME -> compareBy { it.lastReadTime ?: 0L }
            BookSortField.READING_PERCENTAGE -> compareBy { it.clampedReadingPercentage }
            BookSortField.CREATE_TIME -> compareBy { it.createTime }
            BookSortField.RATING -> compareBy { it.clampedRating }
        }
        if (appearance.sortOrder == SortOrder.DESCENDING) {
            filtered.sortedWith(comparator.reversed())
        } else {
            filtered.sortedWith(comparator)
        }
    }

    val continueReadingBook = remember(books, activeGroupId, hasActiveFilter) {
        if (activeGroupId != null || hasActiveFilter) {
            null
        } else {
            books
                .filter { it.lastReadTime != null && it.lastReadTime!! > 0L }
                .maxByOrNull { it.lastReadTime ?: 0L }
                ?: books.firstOrNull()
        }
    }

    val visibleFolders = remember(activeGroups, activeGroupId, hasActiveFilter) {
        if (activeGroupId != null || hasActiveFilter) emptyList() else activeGroups
    }

    val detailBook = remember(books, detailBookId) {
        detailBookId?.let { id -> books.firstOrNull { it.id == id } }
    }

    val isLibraryCompletelyEmpty = books.isEmpty() && visibleFolders.isEmpty()

    fun toggleBookSelection(bookId: Long) {
        val next = if (selectedBookIds.contains(bookId)) {
            selectedBookIds - bookId
        } else {
            selectedBookIds + bookId
        }
        selectedBookIds = next
        if (next.isEmpty()) {
            isSelectionMode = false
        }
    }

    fun exitSelectionMode() {
        isSelectionMode = false
        selectedBookIds = emptySet()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
        ) {
            // Top bar: Contextual Select Bar OR Minimal Large/Group App Bar
            if (isSelectionMode) {
                BookshelfSelectionTopBar(
                    selectedCount = selectedBookIds.size,
                    allSelected = sortedFilteredBooks.isNotEmpty() && selectedBookIds.size >= sortedFilteredBooks.size,
                    onClose = ::exitSelectionMode,
                    onToggleSelectAll = {
                        selectedBookIds = if (selectedBookIds.size >= sortedFilteredBooks.size) {
                            emptySet()
                        } else {
                            sortedFilteredBooks.map { it.id }.toSet()
                        }
                    }
                )
            } else {
                BookshelfMinimalTopBar(
                    collapsedTitle = activeGroup?.name ?: if (showCollapsedTitle) "书架" else null,
                    showBack = activeGroup != null,
                    onBack = { activeGroupId = null },
                    onSearchClick = onOpenGlobalSearch,
                    overflowExpanded = overflowExpanded,
                    onOverflowExpandedChange = { overflowExpanded = it },
                    canSelect = sortedFilteredBooks.isNotEmpty(),
                    activeGroup = activeGroup,
                    onStartSelect = {
                        isSelectionMode = true
                        selectedBookIds = emptySet()
                    },
                    onSyncClick = { showSyncSheet = true },
                    onManageGroupsClick = { showGroupsSheet = true },
                    onManageTagsClick = { showTagsSheet = true },
                    onRenameActiveGroup = { activeGroup?.let { renamingGroup = it } },
                    onDeleteActiveGroup = { activeGroup?.let { deletingGroup = it } }
                )
            }

            // Quiet live import progress strip (only while importing)
            if (isImporting) {
                LaPlaceCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    containerColor = if (tokens.isEInk) {
                        tokens.surfaceCanvas
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                    contentPadding = PaddingValues(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            color = tokens.accent,
                            strokeWidth = 2.dp
                        )
                        Text(
                            text = if (importTotal > 0) {
                                "正在导入 $importCompleted/$importTotal"
                            } else {
                                "正在扫描"
                            },
                            style = MaterialTheme.typography.bodySmall.tabular(),
                            color = tokens.textPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        if (importCurrentName.isNotBlank()) {
                            Text(
                                text = importCurrentName,
                                style = MaterialTheme.typography.bodySmall,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    if (importTotal > 0) {
                        Spacer(modifier = Modifier.height(6.dp))
                        LaPlaceProgressBar(
                            progress = importCompleted.toFloat() / importTotal.coerceAtLeast(1),
                            height = 3.dp
                        )
                    }
                }
            }

            // Main scrollable body
            BoxWithConstraints(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
                val isWide = maxWidth >= 600.dp

                if (isLibraryCompletelyEmpty) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        if (activeGroup == null) {
                            BookshelfLargeTitle(
                                text = "书架",
                                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            contentAlignment = Alignment.Center
                        ) {
                            BookshelfEmptyPlaceholder(
                                onImportClick = { showImportSheet = true }
                            )
                        }
                    }
                } else {
                    val coverRatio = appearance.coverAspectRatio.toFloat().coerceIn(0.60f, 0.85f)
                    val gridColumns = if (isWide) {
                        GridCells.Adaptive(
                            minSize = appearance.bookCoverWidthDp.toFloat().coerceIn(104f, 168f).dp
                        )
                    } else {
                        GridCells.Fixed(3)
                    }

                    val toggleViewMode: () -> Unit = {
                        val next = if (appearance.bookshelfViewMode == BookshelfViewMode.GRID) {
                            BookshelfViewMode.LIST
                        } else {
                            BookshelfViewMode.GRID
                        }
                        container.preferences.updateAppearance { it.copy(bookshelfViewMode = next) }
                    }

                    if (appearance.bookshelfViewMode == BookshelfViewMode.GRID) {
                        LazyVerticalGrid(
                            columns = gridColumns,
                            state = gridState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                start = 16.dp,
                                end = 16.dp,
                                top = 0.dp,
                                bottom = if (isSelectionMode) 24.dp else 104.dp
                            ),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalArrangement = Arrangement.spacedBy(20.dp)
                        ) {
                            if (activeGroup == null && !isSelectionMode) {
                                item(key = "large_title", span = { GridItemSpan(maxLineSpan) }) {
                                    BookshelfLargeTitle(
                                        text = "书架",
                                        modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 4.dp)
                                    )
                                }
                            }

                            if (continueReadingBook != null && !isSelectionMode) {
                                item(key = "hero_${continueReadingBook.id}", span = { GridItemSpan(maxLineSpan) }) {
                                    ContinueReadingHeroCard(
                                        book = continueReadingBook,
                                        storage = container.storage,
                                        onContinue = { onOpenBook(continueReadingBook.id) },
                                        onLongClick = { detailBookId = continueReadingBook.id }
                                    )
                                }
                            }

                            if (!isSelectionMode) {
                                item(key = "filter_bar", span = { GridItemSpan(maxLineSpan) }) {
                                    BookshelfFilterBar(
                                        statusFilter = statusFilter,
                                        onSelectStatus = { statusFilter = it },
                                        viewMode = appearance.bookshelfViewMode,
                                        onSortClick = { showSortSheet = true },
                                        onToggleViewMode = toggleViewMode,
                                        activeTag = selectedTag,
                                        onClearTag = { selectedTagId = null }
                                    )
                                }
                            }

                            if (sortedFilteredBooks.isEmpty() && visibleFolders.isEmpty()) {
                                item(key = "filtered_empty", span = { GridItemSpan(maxLineSpan) }) {
                                    LaPlaceEmptyState(
                                        icon = if (activeGroup != null) Icons.Outlined.FolderOpen else Icons.Outlined.Search,
                                        title = if (activeGroup != null) "分组还是空的" else "没有找到书籍",
                                        actionLabel = if (hasActiveFilter) "查看全部" else "导入",
                                        onAction = {
                                            if (hasActiveFilter) {
                                                statusFilter = ReadingStatusFilter.ALL
                                                selectedTagId = null
                                            } else {
                                                showImportSheet = true
                                            }
                                        }
                                    )
                                }
                            } else {
                                if (visibleFolders.isNotEmpty() && !isSelectionMode) {
                                    items(visibleFolders, key = { "folder_${it.id}" }) { group ->
                                        FolderCard(
                                            group = group,
                                            booksInGroup = booksByGroupId[group.id].orEmpty(),
                                            storage = container.storage,
                                            folderStyle = appearance.bookshelfFolderStyle,
                                            coverAspectRatio = coverRatio,
                                            onClick = { activeGroupId = group.id },
                                            onLongClick = { folderActionGroup = group }
                                        )
                                    }
                                }

                                items(sortedFilteredBooks, key = { "book_${it.id}" }) { book ->
                                    val selected = selectedBookIds.contains(book.id)
                                    BookGridCard(
                                        book = book,
                                        storage = container.storage,
                                        isSelectionMode = isSelectionMode,
                                        isSelected = selected,
                                        coverAspectRatio = coverRatio,
                                        showTitleOnDefaultCover = appearance.showBookTitleOnDefaultCover,
                                        showAuthorOnDefaultCover = false,
                                        onClick = {
                                            if (isSelectionMode) {
                                                toggleBookSelection(book.id)
                                            } else {
                                                detailBookId = book.id
                                            }
                                        },
                                        onLongClick = {
                                            if (!isSelectionMode) {
                                                isSelectionMode = true
                                                selectedBookIds = setOf(book.id)
                                            } else {
                                                toggleBookSelection(book.id)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    } else {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(
                                top = 0.dp,
                                bottom = if (isSelectionMode) 24.dp else 104.dp
                            )
                        ) {
                            if (activeGroup == null && !isSelectionMode) {
                                item(key = "list_large_title") {
                                    BookshelfLargeTitle(
                                        text = "书架",
                                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp)
                                    )
                                }
                            }

                            if (continueReadingBook != null && !isSelectionMode) {
                                item(key = "hero_list_${continueReadingBook.id}") {
                                    ContinueReadingHeroCard(
                                        book = continueReadingBook,
                                        storage = container.storage,
                                        onContinue = { onOpenBook(continueReadingBook.id) },
                                        onLongClick = { detailBookId = continueReadingBook.id },
                                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 8.dp)
                                    )
                                }
                            }

                            if (!isSelectionMode) {
                                item(key = "list_filter_bar") {
                                    BookshelfFilterBar(
                                        statusFilter = statusFilter,
                                        onSelectStatus = { statusFilter = it },
                                        viewMode = appearance.bookshelfViewMode,
                                        onSortClick = { showSortSheet = true },
                                        onToggleViewMode = toggleViewMode,
                                        activeTag = selectedTag,
                                        onClearTag = { selectedTagId = null },
                                        modifier = Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 4.dp)
                                    )
                                }
                            }

                            if (sortedFilteredBooks.isEmpty() && visibleFolders.isEmpty()) {
                                item(key = "list_filtered_empty") {
                                    LaPlaceEmptyState(
                                        icon = if (activeGroup != null) Icons.Outlined.FolderOpen else Icons.Outlined.Search,
                                        title = if (activeGroup != null) "分组还是空的" else "没有找到书籍",
                                        actionLabel = if (hasActiveFilter) "查看全部" else "导入",
                                        onAction = {
                                            if (hasActiveFilter) {
                                                statusFilter = ReadingStatusFilter.ALL
                                                selectedTagId = null
                                            } else {
                                                showImportSheet = true
                                            }
                                        }
                                    )
                                }
                            } else {
                                if (visibleFolders.isNotEmpty() && !isSelectionMode) {
                                    items(visibleFolders, key = { "folder_row_${it.id}" }) { group ->
                                        FolderListRow(
                                            group = group,
                                            bookCount = booksByGroupId[group.id].orEmpty().size,
                                            onClick = { activeGroupId = group.id }
                                        )
                                    }
                                }

                                items(sortedFilteredBooks, key = { "book_row_${it.id}" }) { book ->
                                    val selected = selectedBookIds.contains(book.id)
                                    BookListRow(
                                        book = book,
                                        storage = container.storage,
                                        isSelectionMode = isSelectionMode,
                                        isSelected = selected,
                                        onClick = {
                                            if (isSelectionMode) {
                                                toggleBookSelection(book.id)
                                            } else {
                                                detailBookId = book.id
                                            }
                                        },
                                        onLongClick = {
                                            if (!isSelectionMode) {
                                                isSelectionMode = true
                                                selectedBookIds = setOf(book.id)
                                            } else {
                                                toggleBookSelection(book.id)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Thumb-zone Multi-Select Bottom Action Bar
            if (isSelectionMode) {
                BookshelfSelectionBottomBar(
                    enabled = selectedBookIds.isNotEmpty(),
                    onGroupClick = { showBatchMoveSheet = true },
                    onTagClick = { showBatchTagSheet = true },
                    onStatusClick = { showBatchStatusSheet = true },
                    onDeleteClick = { showBatchDeleteConfirm = true }
                )
            }
        }

        // Bottom-end ExtendedFloatingActionButton (+ 导入)
        AnimatedVisibility(
            visible = !isSelectionMode && !isLibraryCompletelyEmpty && detailBook == null,
            enter = if (tokens.reduceMotion) fadeIn(snap()) else fadeIn(tween(150)),
            exit = if (tokens.reduceMotion) fadeOut(snap()) else fadeOut(tween(120)),
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .padding(end = 16.dp, bottom = 16.dp)
        ) {
            ExtendedFloatingActionButton(
                onClick = { showImportSheet = true },
                icon = {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                },
                text = {
                    Text(
                        text = "导入",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
                    )
                },
                shape = RoundedCornerShape(16.dp),
                containerColor = if (tokens.isEInk) tokens.accent else tokens.accentContainer,
                contentColor = if (tokens.isEInk) tokens.onAccent else tokens.onAccentContainer,
                elevation = FloatingActionButtonDefaults.elevation(
                    defaultElevation = if (tokens.isEInk) 0.dp else 3.dp,
                    pressedElevation = if (tokens.isEInk) 0.dp else 4.dp,
                    focusedElevation = 0.dp,
                    hoveredElevation = 0.dp
                )
            )
        }

        // Full-screen Book Detail overlay (preserves bookshelf scroll position underneath)
        if (detailBook != null) {
            val assignedTagIds = bookTagsMap[detailBook.id].orEmpty().map { it.id }.toSet()
            BookDetailScreen(
                book = detailBook,
                container = container,
                groups = activeGroups,
                tags = tags,
                assignedTagIds = assignedTagIds,
                onBack = { detailBookId = null },
                onOpenBook = { onOpenBook(detailBook.id) },
                onExportNotes = { notes ->
                    exportBookNotes = notes
                    exportNotesBook = detailBook
                },
                onBookDeleted = { target ->
                    detailBookId = null
                    scope.launch {
                        runCatching { container.bookRepository.softDelete(target.id) }.onSuccess {
                            toast.show(
                                text = "已删除",
                                actionLabel = "撤销",
                                onAction = {
                                    scope.launch {
                                        runCatching { container.bookRepository.restore(target.id) }
                                    }
                                }
                            )
                        }
                    }
                },
                onTagsChanged = ::refreshBookTagsMap,
                modifier = Modifier.fillMaxSize()
            )
        }
    }

    // MARK: - Modal Sheets & Dialogs

    // Import Sheet (01-bookshelf-import-sheet.png)
    if (showImportSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showImportSheet = false },
            title = "导入"
        ) {
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.UploadFile,
                label = "本地文件",
                onClick = {
                    showImportSheet = false
                    importFilesLauncher.launch(arrayOf("*/*"))
                }
            )
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.FolderOpen,
                label = "扫描目录",
                onClick = {
                    showImportSheet = false
                    importFolderLauncher.launch(null)
                }
            )
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.CloudSync,
                label = "云端同步",
                onClick = {
                    showImportSheet = false
                    showSyncSheet = true
                }
            )
        }
    }

    // Sort Sheet (01-bookshelf-sort-sheet.png)
    if (showSortSheet) {
        BookshelfSortSheet(
            selectedField = appearance.sortField,
            sortOrder = appearance.sortOrder,
            onSelectField = { field ->
                container.preferences.updateAppearance { it.copy(sortField = field) }
                showSortSheet = false
            },
            onToggleOrder = {
                val nextOrder = if (appearance.sortOrder == SortOrder.DESCENDING) {
                    SortOrder.ASCENDING
                } else {
                    SortOrder.DESCENDING
                }
                container.preferences.updateAppearance { it.copy(sortOrder = nextOrder) }
            },
            onDismiss = { showSortSheet = false }
        )
    }

    // Sync Status Sheet
    if (showSyncSheet) {
        SyncStatusSheet(
            syncCoordinator = container.syncCoordinator,
            preferences = container.preferences,
            books = books,
            storage = container.storage,
            onOpenSyncSettings = onOpenSyncSettings,
            onDismiss = { showSyncSheet = false },
            secretStore = container.secretStore,
            onSyncDataUpdated = { container.databaseHelper.notifyChanged() }
        )
    }

    // Groups Management Sheet
    if (showGroupsSheet) {
        GroupsManagerSheet(
            groups = activeGroups,
            bookCounts = booksByGroupId.mapValues { it.value.size },
            onOpenGroup = { group ->
                activeGroupId = group.id
                showGroupsSheet = false
            },
            onCreateGroup = {
                showGroupsSheet = false
                showCreateGroupSheet = true
            },
            onRenameGroup = { group ->
                showGroupsSheet = false
                renamingGroup = group
            },
            onDeleteGroup = { group ->
                showGroupsSheet = false
                deletingGroup = group
            },
            onDismiss = { showGroupsSheet = false }
        )
    }

    // Folder Long-Press Actions Sheet
    folderActionGroup?.let { group ->
        LaPlaceModalSheet(
            onDismissRequest = { folderActionGroup = null },
            title = group.name.ifBlank { "分组" }
        ) {
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.FolderOpen,
                label = "打开",
                onClick = {
                    folderActionGroup = null
                    activeGroupId = group.id
                }
            )
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.Edit,
                label = "重命名",
                onClick = {
                    folderActionGroup = null
                    renamingGroup = group
                }
            )
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.DeleteOutline,
                label = "删除分组",
                destructive = true,
                onClick = {
                    folderActionGroup = null
                    deletingGroup = group
                }
            )
        }
    }

    // Create Group Sheet
    if (showCreateGroupSheet) {
        GroupNameEditorSheet(
            title = "新建分组",
            initialName = "",
            confirmLabel = "创建",
            onConfirm = { name ->
                showCreateGroupSheet = false
                scope.launch {
                    runCatching { container.bookGroupRepository.insert(name) }
                        .onSuccess { toast.success("已创建「$name」") }
                        .onFailure { toast.error("创建失败") }
                }
            },
            onDismiss = { showCreateGroupSheet = false }
        )
    }

    // Rename Group Sheet
    renamingGroup?.let { target ->
        GroupNameEditorSheet(
            title = "重命名",
            initialName = target.name,
            confirmLabel = "保存",
            onConfirm = { name ->
                renamingGroup = null
                scope.launch {
                    runCatching { container.bookGroupRepository.rename(target.id, name) }
                        .onSuccess { toast.success("已保存") }
                }
            },
            onDismiss = { renamingGroup = null }
        )
    }

    // Dissolve / Delete Group Confirmation
    deletingGroup?.let { target ->
        LaPlaceConfirmDialog(
            title = "删除分组",
            message = "「${target.name}」内的书籍将移回书架",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = {
                deletingGroup = null
                scope.launch {
                    runCatching { container.bookGroupRepository.dissolve(target.id) }.onSuccess {
                        if (activeGroupId == target.id) activeGroupId = null
                        toast.info("已删除分组")
                    }
                }
            },
            onDismiss = { deletingGroup = null }
        )
    }

    // Tags Management & Filter Sheet
    if (showTagsSheet) {
        TagsManagerSheet(
            tags = tags,
            selectedTagId = selectedTagId,
            onSelectFilterTag = { tagId ->
                selectedTagId = if (selectedTagId == tagId) null else tagId
                showTagsSheet = false
            },
            onCreateTag = { name, colorRgb ->
                scope.launch {
                    runCatching { container.bookTagRepository.upsertTag(name, colorRgb) }
                        .onSuccess { toast.success("已添加标签") }
                }
            },
            onDeleteTag = { tag ->
                scope.launch {
                    runCatching { container.bookTagRepository.deleteTag(tag.id) }.onSuccess {
                        if (selectedTagId == tag.id) selectedTagId = null
                        refreshBookTagsMap()
                        toast.info("已删除标签")
                    }
                }
            },
            onDismiss = { showTagsSheet = false }
        )
    }

    // Batch Move Group Sheet
    if (showBatchMoveSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showBatchMoveSheet = false },
            title = "移至分组"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 380.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                LaPlaceSheetActionRow(
                    icon = Icons.Outlined.FolderOpen,
                    label = "未分组",
                    onClick = {
                        val ids = selectedBookIds.toList()
                        showBatchMoveSheet = false
                        exitSelectionMode()
                        scope.launch {
                            runCatching { container.bookRepository.updateGroup(ids, 0L) }
                                .onSuccess { toast.success("已移至未分组") }
                        }
                    }
                )
                activeGroups.forEach { group ->
                    LaPlaceSheetActionRow(
                        icon = Icons.Outlined.Folder,
                        label = group.name.ifBlank { "未命名" },
                        onClick = {
                            val ids = selectedBookIds.toList()
                            showBatchMoveSheet = false
                            exitSelectionMode()
                            scope.launch {
                                runCatching { container.bookRepository.updateGroup(ids, group.id) }
                                    .onSuccess { toast.success("已移至「${group.name}」") }
                            }
                        }
                    )
                }
                LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
                LaPlaceSheetActionRow(
                    icon = Icons.Rounded.CreateNewFolder,
                    label = "新建分组",
                    onClick = {
                        showBatchMoveSheet = false
                        showCreateGroupSheet = true
                    }
                )
            }
        }
    }

    // Batch Add Tags Sheet
    if (showBatchTagSheet) {
        BatchTagPickerSheet(
            tags = tags,
            onApply = { tagIds ->
                val bookIds = selectedBookIds.toList()
                showBatchTagSheet = false
                exitSelectionMode()
                scope.launch {
                    runCatching {
                        for (bId in bookIds) {
                            for (tId in tagIds) {
                                container.bookTagRepository.addTagToBook(tId, bId)
                            }
                        }
                        bookTagsMap = container.bookTagRepository.fetchBookIdToTagsMap()
                    }.onSuccess {
                        toast.success("已添加标签")
                    }
                }
            },
            onCreateTag = { name, colorRgb ->
                scope.launch {
                    runCatching { container.bookTagRepository.upsertTag(name, colorRgb) }
                }
            },
            onDismiss = { showBatchTagSheet = false }
        )
    }

    // Batch Status Sheet
    if (showBatchStatusSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showBatchStatusSheet = false },
            title = "阅读状态"
        ) {
            fun applyBatchStatus(targetStatus: ReadingStatusFilter, toastMsg: String) {
                val selectedBooks = books.filter { selectedBookIds.contains(it.id) }
                showBatchStatusSheet = false
                exitSelectionMode()
                scope.launch {
                    val now = System.currentTimeMillis()
                    runCatching {
                        for (book in selectedBooks) {
                            val updated = when (targetStatus) {
                                ReadingStatusFilter.UNREAD -> book.copy(
                                    readingPercentage = 0.0,
                                    lastReadTime = null,
                                    updateTime = now
                                )
                                ReadingStatusFilter.READING -> book.copy(
                                    readingPercentage = if (book.clampedReadingPercentage in 0.01..0.98) {
                                        book.clampedReadingPercentage
                                    } else {
                                        0.05
                                    },
                                    lastReadTime = now,
                                    updateTime = now
                                )
                                ReadingStatusFilter.FINISHED -> book.copy(
                                    readingPercentage = 1.0,
                                    lastReadTime = now,
                                    updateTime = now
                                )
                                ReadingStatusFilter.ALL -> book
                            }
                            container.bookRepository.update(updated)
                        }
                    }.onSuccess {
                        toast.success(toastMsg)
                    }
                }
            }

            LaPlaceSheetActionRow(
                icon = Icons.AutoMirrored.Outlined.MenuBook,
                label = "标为在读",
                onClick = { applyBatchStatus(ReadingStatusFilter.READING, "已标为在读") }
            )
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.FolderOpen,
                label = "标为想读",
                onClick = { applyBatchStatus(ReadingStatusFilter.UNREAD, "已标为想读") }
            )
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.CheckCircleOutline,
                label = "标为读完",
                onClick = { applyBatchStatus(ReadingStatusFilter.FINISHED, "已标为读完") }
            )
        }
    }

    // Batch Delete Confirmation (with Undo Snackbar)
    if (showBatchDeleteConfirm) {
        val deleteCount = selectedBookIds.size
        LaPlaceConfirmDialog(
            title = "删除 $deleteCount 本书",
            message = "移除后可立即撤销",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = {
                val ids = selectedBookIds.toList()
                showBatchDeleteConfirm = false
                exitSelectionMode()
                scope.launch {
                    runCatching { container.bookRepository.softDeleteBatch(ids) }.onSuccess {
                        toast.show(
                            text = "已删除 ${ids.size} 本",
                            actionLabel = "撤销",
                            onAction = {
                                scope.launch {
                                    runCatching {
                                        ids.forEach { container.bookRepository.restore(it) }
                                    }
                                }
                            }
                        )
                    }
                }
            },
            onDismiss = { showBatchDeleteConfirm = false }
        )
    }

    // Single-book notes export sheet launched from BookDetailScreen
    exportNotesBook?.let { targetBook ->
        NotesExportSheet(
            selectedBook = targetBook,
            selectedBookNotes = exportBookNotes,
            allBooksWithNotes = listOf(targetBook to exportBookNotes),
            notesExportService = container.notesExportImportService,
            onDismiss = { exportNotesBook = null }
        )
    }
}

// MARK: - Top Bars & Headers

@Composable
private fun BookshelfMinimalTopBar(
    collapsedTitle: String?,
    showBack: Boolean,
    onBack: () -> Unit,
    onSearchClick: () -> Unit,
    overflowExpanded: Boolean,
    onOverflowExpandedChange: (Boolean) -> Unit,
    canSelect: Boolean,
    activeGroup: BookGroup?,
    onStartSelect: () -> Unit,
    onSyncClick: () -> Unit,
    onManageGroupsClick: () -> Unit,
    onManageTagsClick: () -> Unit,
    onRenameActiveGroup: () -> Unit,
    onDeleteActiveGroup: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(56.dp)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (showBack) {
            IconButton(
                onClick = onBack,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = tokens.textPrimary
                )
            }
        }

        if (!collapsedTitle.isNullOrBlank()) {
            Text(
                text = collapsedTitle,
                style = MaterialTheme.typography.titleLarge,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = if (showBack) 4.dp else 16.dp)
            )
        } else {
            Spacer(modifier = Modifier.weight(1f))
        }

        IconButton(
            onClick = onSearchClick,
            modifier = Modifier.size(48.dp)
        ) {
            Icon(
                imageVector = Icons.Outlined.Search,
                contentDescription = "搜索",
                tint = tokens.textPrimary
            )
        }

        Box {
            IconButton(
                onClick = { onOverflowExpandedChange(true) },
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.MoreVert,
                    contentDescription = "更多",
                    tint = tokens.textPrimary
                )
            }

            DropdownMenu(
                expanded = overflowExpanded,
                onDismissRequest = { onOverflowExpandedChange(false) },
                containerColor = if (tokens.isEInk) {
                    tokens.surfaceCanvas
                } else {
                    MaterialTheme.colorScheme.surfaceContainer
                }
            ) {
                if (canSelect) {
                    DropdownMenuItem(
                        text = { Text("选择", color = tokens.textPrimary) },
                        onClick = {
                            onOverflowExpandedChange(false)
                            onStartSelect()
                        }
                    )
                }
                DropdownMenuItem(
                    text = { Text("云同步", color = tokens.textPrimary) },
                    onClick = {
                        onOverflowExpandedChange(false)
                        onSyncClick()
                    }
                )
                if (activeGroup == null) {
                    DropdownMenuItem(
                        text = { Text("管理分组", color = tokens.textPrimary) },
                        onClick = {
                            onOverflowExpandedChange(false)
                            onManageGroupsClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("管理标签", color = tokens.textPrimary) },
                        onClick = {
                            onOverflowExpandedChange(false)
                            onManageTagsClick()
                        }
                    )
                } else {
                    DropdownMenuItem(
                        text = { Text("重命名", color = tokens.textPrimary) },
                        onClick = {
                            onOverflowExpandedChange(false)
                            onRenameActiveGroup()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("删除分组", color = tokens.resolveTint(tokens.danger)) },
                        onClick = {
                            onOverflowExpandedChange(false)
                            onDeleteActiveGroup()
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun BookshelfLargeTitle(
    text: String,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    Text(
        text = text,
        style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Medium),
        color = tokens.textPrimary,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier
    )
}

@Composable
private fun BookshelfSelectionTopBar(
    selectedCount: Int,
    allSelected: Boolean,
    onClose: () -> Unit,
    onToggleSelectAll: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val bg = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainer

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(
                onClick = onClose,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "取消",
                    tint = tokens.textPrimary
                )
            }

            Text(
                text = "已选 $selectedCount",
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium).tabular(),
                color = tokens.textPrimary,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp)
            )

            IconButton(
                onClick = onToggleSelectAll,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = if (allSelected) Icons.Rounded.CheckCircle else Icons.Outlined.CheckCircleOutline,
                    contentDescription = "全选",
                    tint = if (allSelected) tokens.accent else tokens.textPrimary
                )
            }
        }
        if (tokens.isEInk) {
            LaPlaceDivider()
        }
    }
}

@Composable
private fun BookshelfSelectionBottomBar(
    enabled: Boolean,
    onGroupClick: () -> Unit,
    onTagClick: () -> Unit,
    onStatusClick: () -> Unit,
    onDeleteClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val bg = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainer

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(bg)
    ) {
        if (tokens.isEInk) {
            LaPlaceDivider()
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(72.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceAround
        ) {
            SelectionThumbAction(
                icon = Icons.Outlined.Folder,
                label = "分组",
                enabled = enabled,
                onClick = onGroupClick,
                modifier = Modifier.weight(1f)
            )
            SelectionThumbAction(
                icon = Icons.AutoMirrored.Outlined.Label,
                label = "标签",
                enabled = enabled,
                onClick = onTagClick,
                modifier = Modifier.weight(1f)
            )
            SelectionThumbAction(
                icon = Icons.Outlined.CheckCircleOutline,
                label = "状态",
                enabled = enabled,
                onClick = onStatusClick,
                modifier = Modifier.weight(1f)
            )
            SelectionThumbAction(
                icon = Icons.Outlined.DeleteOutline,
                label = "删除",
                enabled = enabled,
                destructive = true,
                onClick = onDeleteClick,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun SelectionThumbAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false
) {
    val tokens = LocalLaPlaceTokens.current
    val fg = when {
        !enabled -> tokens.textTertiary
        destructive -> tokens.resolveTint(tokens.danger)
        tokens.isEInk -> tokens.textPrimary
        else -> tokens.textSecondary
    }

    Column(
        modifier = modifier
            .height(64.dp)
            .clickable(enabled = enabled, onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = label,
            tint = fg,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = fg,
            maxLines = 1
        )
    }
}

// MARK: - Filter Bar & Empty State

private val v2StatusFilterItems: List<Pair<ReadingStatusFilter, String>> = listOf(
    ReadingStatusFilter.ALL to "全部",
    ReadingStatusFilter.READING to "在读",
    ReadingStatusFilter.UNREAD to "想读",
    ReadingStatusFilter.FINISHED to "读完"
)

@Composable
private fun BookshelfFilterBar(
    statusFilter: ReadingStatusFilter,
    onSelectStatus: (ReadingStatusFilter) -> Unit,
    viewMode: BookshelfViewMode,
    onSortClick: () -> Unit,
    onToggleViewMode: () -> Unit,
    activeTag: BookTag?,
    onClearTag: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                v2StatusFilterItems.forEach { (filter, label) ->
                    LaPlaceFilterChip(
                        label = label,
                        selected = statusFilter == filter,
                        onClick = { onSelectStatus(filter) }
                    )
                }
            }

            IconButton(
                onClick = onSortClick,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.Sort,
                    contentDescription = "排序",
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(22.dp)
                )
            }

            IconButton(
                onClick = onToggleViewMode,
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    imageVector = if (viewMode == BookshelfViewMode.GRID) {
                        Icons.AutoMirrored.Rounded.ViewList
                    } else {
                        Icons.Rounded.GridView
                    },
                    contentDescription = "切换视图",
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }

        if (activeTag != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Surface(
                    onClick = onClearTag,
                    shape = RoundedCornerShape(8.dp),
                    color = if (tokens.isEInk) tokens.surfaceCanvas else tokens.accentContainer,
                    border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null
                ) {
                    Row(
                        modifier = Modifier
                            .heightIn(min = 32.dp)
                            .padding(start = 10.dp, end = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(
                                    if (tokens.isEInk) tokens.textPrimary else colorFromRgbInt(activeTag.sanitizedColorRGB)
                                )
                        )
                        Text(
                            text = activeTag.name,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (tokens.isEInk) tokens.textPrimary else tokens.onAccentContainer
                        )
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "清除标签",
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BookshelfEmptyPlaceholder(
    onImportClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val artShape = RoundedCornerShape(36.dp)

    Column(
        modifier = modifier.padding(horizontal = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center
    ) {
        Box(
            modifier = Modifier
                .size(112.dp)
                .clip(artShape)
                .background(
                    if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainer
                )
                .then(
                    if (tokens.isEInk) {
                        Modifier.border(1.25.dp, tokens.hairline, artShape)
                    } else {
                        Modifier
                    }
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.MenuBook,
                contentDescription = null,
                tint = if (tokens.isEInk) tokens.textPrimary else tokens.textSecondary,
                modifier = Modifier.size(48.dp)
            )
        }

        Spacer(modifier = Modifier.height(16.dp))

        Text(
            text = "书架还是空的",
            style = MaterialTheme.typography.titleMedium,
            color = tokens.textPrimary
        )

        Spacer(modifier = Modifier.height(16.dp))

        Button(
            onClick = onImportClick,
            shape = CircleShape,
            contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = tokens.accent,
                contentColor = tokens.onAccent
            ),
            elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "导入",
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold)
            )
        }
    }
}

// MARK: - Modal Sheets (Sort, Groups, Tags)

private val v2SortOptions: List<Pair<BookSortField, String>> = listOf(
    BookSortField.LAST_READ_TIME to "最近阅读",
    BookSortField.CREATE_TIME to "导入时间",
    BookSortField.TITLE to "书名",
    BookSortField.AUTHOR to "作者",
    BookSortField.READING_PERCENTAGE to "进度",
    BookSortField.RATING to "收藏"
)

@Composable
private fun BookshelfSortSheet(
    selectedField: BookSortField,
    sortOrder: SortOrder,
    onSelectField: (BookSortField) -> Unit,
    onToggleOrder: () -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "排序"
    ) {
        v2SortOptions.forEach { (field, label) ->
            val isSelected = field == selectedField
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .selectable(
                        selected = isSelected,
                        role = Role.RadioButton,
                        onClick = { onSelectField(field) }
                    )
                    .padding(horizontal = 24.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    color = tokens.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                RadioButton(
                    selected = isSelected,
                    onClick = null,
                    colors = RadioButtonDefaults.colors(
                        selectedColor = tokens.accent,
                        unselectedColor = tokens.textSecondary
                    )
                )
            }
        }

        LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))

        LaPlaceSheetActionRow(
            icon = if (sortOrder == SortOrder.DESCENDING) {
                Icons.Rounded.ArrowDownward
            } else {
                Icons.Rounded.ArrowUpward
            },
            label = "排序方向",
            trailingText = sortOrder.displayName,
            onClick = onToggleOrder
        )
    }
}

@Composable
private fun GroupsManagerSheet(
    groups: List<BookGroup>,
    bookCounts: Map<Long, Int>,
    onOpenGroup: (BookGroup) -> Unit,
    onCreateGroup: () -> Unit,
    onRenameGroup: (BookGroup) -> Unit,
    onDeleteGroup: (BookGroup) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "分组"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 420.dp)
                .verticalScroll(rememberScrollState())
        ) {
            if (groups.isEmpty()) {
                Text(
                    text = "暂无分组",
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp)
                )
            } else {
                groups.forEach { group ->
                    var menuOpen by remember(group.id) { mutableStateOf(false) }
                    val count = bookCounts[group.id] ?: 0
                    LaPlaceListRow(
                        title = group.name.ifBlank { "未命名" },
                        leading = {
                            Icon(
                                imageVector = Icons.Outlined.Folder,
                                contentDescription = null,
                                modifier = Modifier.size(22.dp)
                            )
                        },
                        trailing = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = "$count",
                                    style = MaterialTheme.typography.bodyMedium.tabular(),
                                    color = tokens.textSecondary
                                )
                                Box {
                                    IconButton(
                                        onClick = { menuOpen = true },
                                        modifier = Modifier.size(36.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Rounded.MoreVert,
                                            contentDescription = "更多",
                                            tint = tokens.textSecondary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                    DropdownMenu(
                                        expanded = menuOpen,
                                        onDismissRequest = { menuOpen = false },
                                        containerColor = if (tokens.isEInk) {
                                            tokens.surfaceCanvas
                                        } else {
                                            MaterialTheme.colorScheme.surfaceContainer
                                        }
                                    ) {
                                        DropdownMenuItem(
                                            text = { Text("重命名", color = tokens.textPrimary) },
                                            onClick = {
                                                menuOpen = false
                                                onRenameGroup(group)
                                            }
                                        )
                                        DropdownMenuItem(
                                            text = { Text("删除", color = tokens.resolveTint(tokens.danger)) },
                                            onClick = {
                                                menuOpen = false
                                                onDeleteGroup(group)
                                            }
                                        )
                                    }
                                }
                            }
                        },
                        onClick = { onOpenGroup(group) },
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
            }

            LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))

            LaPlaceSheetActionRow(
                icon = Icons.Rounded.CreateNewFolder,
                label = "新建分组",
                onClick = onCreateGroup
            )
        }
    }
}

@Composable
private fun GroupNameEditorSheet(
    title: String,
    initialName: String,
    confirmLabel: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    var name by remember(initialName) { mutableStateOf(initialName) }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = title
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("名称") },
                singleLine = true,
                shape = RoundedCornerShape(LaPlaceRadius.Control),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = tokens.accent,
                    unfocusedBorderColor = tokens.hairline,
                    focusedLabelColor = tokens.accent,
                    cursorColor = tokens.accent
                ),
                modifier = Modifier.fillMaxWidth()
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) {
                    Text("取消", color = tokens.accent)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = { onConfirm(name.trim()) },
                    enabled = name.trim().isNotEmpty(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.onAccent
                    ),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                ) {
                    Text(confirmLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagsManagerSheet(
    tags: List<BookTag>,
    selectedTagId: Long?,
    onSelectFilterTag: (Long) -> Unit,
    onCreateTag: (String, Int) -> Unit,
    onDeleteTag: (BookTag) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    var newTagName by remember { mutableStateOf("") }
    var selectedColorRgb by remember { mutableIntStateOf(LaPlacePalettes.tagRgbPresets.first()) }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "标签"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = newTagName,
                    onValueChange = { newTagName = it },
                    placeholder = { Text("新标签") },
                    singleLine = true,
                    shape = RoundedCornerShape(LaPlaceRadius.Control),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = tokens.accent,
                        unfocusedBorderColor = tokens.hairline,
                        cursorColor = tokens.accent
                    ),
                    modifier = Modifier.weight(1f)
                )
                Button(
                    onClick = {
                        val trimmed = newTagName.trim()
                        if (trimmed.isNotEmpty()) {
                            onCreateTag(trimmed, selectedColorRgb)
                            newTagName = ""
                        }
                    },
                    enabled = newTagName.trim().isNotEmpty(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.onAccent
                    ),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                ) {
                    Text("添加", style = MaterialTheme.typography.labelLarge)
                }
            }

            if (!tokens.isEInk) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    LaPlacePalettes.tagRgbPresets.forEach { rgb ->
                        val picked = rgb == selectedColorRgb
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(colorFromRgbInt(rgb))
                                .then(
                                    if (picked) {
                                        Modifier.border(2.dp, tokens.textPrimary, CircleShape)
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable { selectedColorRgb = rgb },
                            contentAlignment = Alignment.Center
                        ) {
                            if (picked) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                            }
                        }
                    }
                }
            }

            if (tags.isNotEmpty()) {
                LaPlaceDivider()
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                ) {
                    tags.forEach { tag ->
                        val active = tag.id == selectedTagId
                        Surface(
                            onClick = { onSelectFilterTag(tag.id) },
                            shape = RoundedCornerShape(8.dp),
                            color = when {
                                active && tokens.isEInk -> tokens.accent
                                active -> tokens.accentContainer
                                tokens.isEInk -> tokens.surfaceCanvas
                                else -> MaterialTheme.colorScheme.surfaceContainerHigh
                            },
                            border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null
                        ) {
                            Row(
                                modifier = Modifier
                                    .heightIn(min = 36.dp)
                                    .padding(start = 10.dp, end = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .clip(CircleShape)
                                        .background(
                                            when {
                                                tokens.isEInk && active -> tokens.onAccent
                                                tokens.isEInk -> tokens.textPrimary
                                                else -> colorFromRgbInt(tag.sanitizedColorRGB)
                                            }
                                        )
                                )
                                Text(
                                    text = tag.name,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = when {
                                        active && tokens.isEInk -> tokens.onAccent
                                        active -> tokens.onAccentContainer
                                        else -> tokens.textPrimary
                                    }
                                )
                                IconButton(
                                    onClick = { onDeleteTag(tag) },
                                    modifier = Modifier.size(28.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.Close,
                                        contentDescription = "删除标签",
                                        tint = if (active && tokens.isEInk) tokens.onAccent else tokens.textSecondary,
                                        modifier = Modifier.size(15.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            } else {
                Spacer(modifier = Modifier.height(8.dp))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BatchTagPickerSheet(
    tags: List<BookTag>,
    onApply: (List<Long>) -> Unit,
    onCreateTag: (String, Int) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    var chosenTagIds by remember { mutableStateOf<Set<Long>>(emptySet()) }
    var newTagName by remember { mutableStateOf("") }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "添加标签"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (tags.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    tags.forEach { tag ->
                        val picked = chosenTagIds.contains(tag.id)
                        LaPlaceFilterChip(
                            label = tag.name,
                            selected = picked,
                            dotColor = colorFromRgbInt(tag.sanitizedColorRGB),
                            onClick = {
                                chosenTagIds = if (picked) chosenTagIds - tag.id else chosenTagIds + tag.id
                            }
                        )
                    }
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newTagName,
                        onValueChange = { newTagName = it },
                        placeholder = { Text("新标签") },
                        singleLine = true,
                        shape = RoundedCornerShape(LaPlaceRadius.Control),
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = tokens.accent,
                            unfocusedBorderColor = tokens.hairline,
                            cursorColor = tokens.accent
                        ),
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = {
                            val trimmed = newTagName.trim()
                            if (trimmed.isNotEmpty()) {
                                onCreateTag(trimmed, LaPlacePalettes.tagRgbPresets.first())
                                newTagName = ""
                            }
                        },
                        enabled = newTagName.trim().isNotEmpty(),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tokens.accent,
                            contentColor = tokens.onAccent
                        ),
                        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                    ) {
                        Text("添加", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) {
                    Text("取消", color = tokens.accent)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = { onApply(chosenTagIds.toList()) },
                    enabled = chosenTagIds.isNotEmpty(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.onAccent
                    ),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                ) {
                    Text("应用", style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

// MARK: - Native SAF Folder Scanner

private suspend fun collectBookUrisFromTree(
    context: Context,
    treeUri: Uri,
    maxDepth: Int = 4,
    maxFiles: Int = 500
): List<Uri> = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    val rootDocId = runCatching { DocumentsContract.getTreeDocumentId(treeUri) }.getOrNull()
        ?: return@withContext emptyList()

    val results = mutableListOf<Uri>()
    val queue = ArrayDeque<Pair<String, Int>>()
    queue.add(rootDocId to 0)

    val projection = arrayOf(
        DocumentsContract.Document.COLUMN_DOCUMENT_ID,
        DocumentsContract.Document.COLUMN_DISPLAY_NAME,
        DocumentsContract.Document.COLUMN_MIME_TYPE
    )

    while (queue.isNotEmpty() && results.size < maxFiles) {
        val (docId, depth) = queue.removeFirst()
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
        runCatching {
            resolver.query(childrenUri, projection, null, null, null)?.use { cursor ->
                val idCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DOCUMENT_ID)
                val nameCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_DISPLAY_NAME)
                val mimeCol = cursor.getColumnIndex(DocumentsContract.Document.COLUMN_MIME_TYPE)
                while (cursor.moveToNext() && results.size < maxFiles) {
                    val childId = if (idCol >= 0) cursor.getString(idCol) else null
                    val name = if (nameCol >= 0) cursor.getString(nameCol) else null
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                    if (childId.isNullOrBlank()) continue
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < maxDepth) {
                            queue.add(childId to (depth + 1))
                        }
                    } else if (!name.isNullOrBlank() && BookFormat.fromFileName(name) != null) {
                        results.add(DocumentsContract.buildDocumentUriUsingTree(treeUri, childId))
                    }
                }
            }
        }
    }
    results
}
