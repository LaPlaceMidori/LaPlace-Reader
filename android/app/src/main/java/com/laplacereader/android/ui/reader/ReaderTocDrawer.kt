package com.laplacereader.android.ui.reader

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.android.designsystem.BookCoverThumbnail
import com.laplacereader.android.designsystem.GeneratedBookCover
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceEmptyState
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LaPlaceSpacing
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.android.ui.common.formatRelativeDateZh
import com.laplacereader.android.ui.common.parseHexColor
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookNote
import com.laplacereader.engine.model.BookSearchHit
import com.laplacereader.engine.model.BookTOCItem

/**
 * Full-height 84% width sliding side drawer matching `03-reader.html` (`state=toc`).
 * Clean 3-tab strip (`目录` / `书签` / `笔记`), tactile book header, scrim backdrop, and swipe-left dismissal.
 */
@Composable
fun ReaderTocDrawer(
    visible: Boolean,
    book: Book?,
    storagePaths: AppStoragePaths?,
    initialTab: ReaderTocTab,
    tocItems: List<BookTOCItem>,
    currentChapterIndex: Int,
    bookmarks: List<BookNote>,
    annotations: List<BookNote>,
    onSelectTocItem: (BookTOCItem) -> Unit,
    onSelectBookmark: (BookNote) -> Unit,
    onDeleteBookmark: (BookNote) -> Unit,
    onSelectAnnotation: (BookNote) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    var selectedTab by remember(initialTab, visible) { mutableStateOf(initialTab) }

    val flatToc = remember(tocItems) {
        tocItems.flatMap { it.flattened() }
    }

    BackHandler(enabled = visible) {
        onDismiss()
    }

    val scrimEnter = if (tokens.reduceMotion) fadeIn(snap()) else fadeIn(tween(200))
    val scrimExit = if (tokens.reduceMotion) fadeOut(snap()) else fadeOut(tween(180))
    val panelEnter = if (tokens.reduceMotion) {
        fadeIn(snap())
    } else {
        slideInHorizontally(tween(240)) { -it }
    }
    val panelExit = if (tokens.reduceMotion) {
        fadeOut(snap())
    } else {
        slideOutHorizontally(tween(210)) { -it }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Scrim backdrop
        AnimatedVisibility(
            visible = visible,
            enter = scrimEnter,
            exit = scrimExit,
            modifier = Modifier.fillMaxSize()
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.scrim)
                    .pointerInput(Unit) {
                        detectTapGestures { onDismiss() }
                    }
            )
        }

        // Full-height 84% width sliding side panel
        AnimatedVisibility(
            visible = visible,
            enter = panelEnter,
            exit = panelExit,
            modifier = Modifier.align(Alignment.CenterStart)
        ) {
            val drawerShape = if (tokens.isEInk) {
                RectangleShape
            } else {
                RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp)
            }
            val drawerBg = if (tokens.isEInk) {
                tokens.surfaceCanvas
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }

            Row(
                modifier = Modifier
                    .fillMaxHeight()
                    .fillMaxWidth(0.84f)
                    .widthIn(max = 360.dp)
                    .pointerInput(Unit) {
                        var accumX = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { accumX = 0f },
                            onHorizontalDrag = { _, dragAmount -> accumX += dragAmount },
                            onDragEnd = {
                                if (accumX < -100f) onDismiss()
                            }
                        )
                    }
            ) {
                Surface(
                    shape = drawerShape,
                    color = drawerBg,
                    contentColor = tokens.textPrimary,
                    tonalElevation = 0.dp,
                    shadowElevation = if (tokens.isEInk) 0.dp else 12.dp,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .statusBarsPadding()
                            .navigationBarsPadding()
                    ) {
                        // Book cover + title + author header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            if (book != null && storagePaths != null) {
                                BookCoverThumbnail(
                                    book = book,
                                    storage = storagePaths,
                                    aspectRatio = 44f / 62f,
                                    cornerRadius = 5.dp,
                                    showFormatBadge = false,
                                    showAuthorOnDefault = false,
                                    modifier = Modifier.width(44.dp)
                                )
                            } else {
                                GeneratedBookCover(
                                    title = book?.title.orEmpty(),
                                    showAuthor = false,
                                    cornerRadius = 5.dp,
                                    modifier = Modifier.size(width = 44.dp, height = 62.dp)
                                )
                            }

                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                Text(
                                    text = book?.title?.ifBlank { "书籍" } ?: "书籍",
                                    fontSize = 17.sp,
                                    lineHeight = 24.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = tokens.textPrimary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                val author = book?.author?.trim().orEmpty()
                                if (author.isNotEmpty()) {
                                    Text(
                                        text = author,
                                        fontSize = 13.sp,
                                        lineHeight = 20.sp,
                                        color = tokens.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }

                        // Clean 3-tab strip (目录 / 书签 / 笔记)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 4.dp)
                        ) {
                            ReaderTocTab.entries.forEach { tab ->
                                val isSelected = tab == selectedTab
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .height(48.dp)
                                        .clickable { selectedTab = tab },
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = tab.title,
                                        fontSize = 15.sp,
                                        fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                        color = if (isSelected) tokens.accent else tokens.textSecondary,
                                        maxLines = 1
                                    )
                                    if (isSelected) {
                                        Box(
                                            modifier = Modifier
                                                .align(Alignment.BottomCenter)
                                                .fillMaxWidth(0.40f)
                                                .height(3.dp)
                                                .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                                .background(tokens.accent)
                                        )
                                    }
                                }
                            }
                        }

                        LaPlaceDivider()

                        // Tab Content
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        ) {
                            when (selectedTab) {
                                ReaderTocTab.TOC -> TocListContent(
                                    flatToc = flatToc,
                                    currentChapterIndex = currentChapterIndex,
                                    onSelect = { item ->
                                        onSelectTocItem(item)
                                        onDismiss()
                                    }
                                )

                                ReaderTocTab.BOOKMARKS -> BookmarksListContent(
                                    bookmarks = bookmarks,
                                    onSelect = { bm ->
                                        onSelectBookmark(bm)
                                        onDismiss()
                                    },
                                    onDelete = onDeleteBookmark
                                )

                                ReaderTocTab.NOTES -> NotesListContent(
                                    annotations = annotations,
                                    onSelect = { note ->
                                        onSelectAnnotation(note)
                                        onDismiss()
                                    }
                                )
                            }
                        }
                    }
                }

                // Crisp E-Ink right drawer boundary rule
                if (tokens.isEInk) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .width(1.25.dp)
                            .background(tokens.hairline)
                    )
                }
            }
        }
    }
}

@Composable
private fun TocListContent(
    flatToc: List<BookTOCItem>,
    currentChapterIndex: Int,
    onSelect: (BookTOCItem) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    if (flatToc.isEmpty()) {
        LaPlaceEmptyState(
            icon = Icons.AutoMirrored.Rounded.FormatListBulleted,
            title = "暂无目录"
        )
        return
    }

    val hasHierarchy = remember(flatToc) { flatToc.any { it.level > 0 } }
    val activeIndex = remember(flatToc, currentChapterIndex) {
        flatToc.indexOfLast { it.chapterIndex <= currentChapterIndex }.coerceAtLeast(0)
    }
    val listState = rememberLazyListState()
    LaunchedEffect(activeIndex) {
        if (activeIndex in flatToc.indices) {
            listState.scrollToItem((activeIndex - 3).coerceAtLeast(0))
        }
    }

    LazyColumn(
        state = listState,
        contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(flatToc, key = { it.id }) { item ->
            val isCurrent = item.chapterIndex == currentChapterIndex
            val isRead = item.chapterIndex < currentChapterIndex
            val isPartHeader = hasHierarchy && item.level == 0
            val indentDp = (item.level.coerceIn(0, 3) * 16).dp

            val textColor = when {
                isCurrent -> tokens.accent
                isRead -> tokens.textTertiary
                item.level > 0 -> tokens.textSecondary
                else -> tokens.textPrimary
            }
            val weight = when {
                isCurrent || isPartHeader -> FontWeight.SemiBold
                else -> FontWeight.Normal
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable { onSelect(item) }
                    .padding(
                        start = 24.dp + indentDp,
                        end = 24.dp,
                        top = 12.dp,
                        bottom = 12.dp
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = item.title.ifBlank { "第 ${item.chapterIndex + 1} 章" },
                    fontSize = 15.sp,
                    lineHeight = 22.sp,
                    fontWeight = weight,
                    color = textColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (isCurrent) {
                    Box(
                        modifier = Modifier
                            .size(8.dp)
                            .clip(CircleShape)
                            .background(tokens.accent)
                    )
                } else if (item.pageIndex != null) {
                    Text(
                        text = "${item.pageIndex!! + 1}",
                        style = MaterialTheme.typography.labelSmall.tabular(),
                        color = tokens.textTertiary
                    )
                }
            }
        }
    }
}

@Composable
private fun BookmarksListContent(
    bookmarks: List<BookNote>,
    onSelect: (BookNote) -> Unit,
    onDelete: (BookNote) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    if (bookmarks.isEmpty()) {
        LaPlaceEmptyState(
            icon = Icons.Rounded.BookmarkBorder,
            title = "暂无书签"
        )
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(bookmarks, key = { it.id }) { bm ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelect(bm) }
                    .padding(start = 24.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = bm.content.ifBlank { bm.chapter.ifBlank { "书签" } },
                        fontFamily = FontFamily.Serif,
                        fontSize = 15.sp,
                        lineHeight = 24.sp,
                        color = tokens.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val meta = listOf(
                        bm.chapter.trim(),
                        formatRelativeDateZh(bm.createTime)
                    ).filter { it.isNotEmpty() }.joinToString(" · ")
                    Text(
                        text = meta,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        color = tokens.textTertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                IconButton(
                    onClick = { onDelete(bm) },
                    modifier = Modifier.size(40.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteOutline,
                        contentDescription = "删除书签",
                        tint = tokens.textTertiary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun NotesListContent(
    annotations: List<BookNote>,
    onSelect: (BookNote) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    if (annotations.isEmpty()) {
        LaPlaceEmptyState(
            icon = Icons.Rounded.EditNote,
            title = "暂无笔记"
        )
        return
    }

    LazyColumn(
        contentPadding = PaddingValues(top = 8.dp, bottom = 28.dp),
        modifier = Modifier.fillMaxSize()
    ) {
        items(annotations, key = { it.id }) { note ->
            val barColor = if (tokens.isEInk) {
                tokens.textPrimary
            } else {
                parseHexColor(note.normalizedColorHex, fallback = tokens.accent)
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .clickable { onSelect(note) }
                    .padding(horizontal = 24.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Box(
                    modifier = Modifier
                        .width(3.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(2.dp))
                        .background(barColor)
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = note.content,
                        fontFamily = FontFamily.Serif,
                        fontSize = 15.sp,
                        lineHeight = 24.sp,
                        color = tokens.textPrimary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val thought = note.readerNote?.trim().orEmpty()
                    if (thought.isNotEmpty()) {
                        Text(
                            text = thought,
                            fontSize = 14.sp,
                            lineHeight = 20.sp,
                            color = tokens.textSecondary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * Clean native modal sheet for in-book full-text search (invoked from Top Overflow `书内搜索`
 * or Selection overflow `搜全书`).
 */
@Composable
fun ReaderInBookSearchSheet(
    query: String,
    results: List<BookSearchHit>,
    isSearching: Boolean,
    onQueryChanged: (String) -> Unit,
    onSelectHit: (BookSearchHit) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "书内搜索"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChanged,
                placeholder = { Text("搜索正文…") },
                leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        IconButton(onClick = { onQueryChanged("") }) {
                            Icon(Icons.Rounded.Close, contentDescription = "清除")
                        }
                    }
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { onQueryChanged(query) }),
                shape = CircleShape,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(LaPlaceSpacing.md))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 240.dp, max = 440.dp)
            ) {
                when {
                    isSearching -> {
                        Box(
                            modifier = Modifier.fillMaxSize(),
                            contentAlignment = Alignment.Center
                        ) {
                            CircularProgressIndicator(
                                color = tokens.accent,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(28.dp)
                            )
                        }
                    }

                    query.isBlank() -> {
                        LaPlaceEmptyState(
                            icon = Icons.Rounded.Search,
                            title = "输入关键词"
                        )
                    }

                    results.isEmpty() -> {
                        LaPlaceEmptyState(
                            icon = Icons.Rounded.Search,
                            title = "未找到匹配"
                        )
                    }

                    else -> {
                        LazyColumn(
                            contentPadding = PaddingValues(bottom = 12.dp),
                            modifier = Modifier.fillMaxSize()
                        ) {
                            items(results, key = { it.id }) { hit ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(LaPlaceRadius.Chip))
                                        .clickable {
                                            onSelectHit(hit)
                                            onDismiss()
                                        }
                                        .padding(vertical = 10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = hit.chapterTitle.ifBlank { "第 ${hit.chapterIndex + 1} 章" },
                                        style = MaterialTheme.typography.labelMedium,
                                        color = tokens.accent,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val annotated = remember(
                                        hit.snippet,
                                        hit.matchStartInSnippet,
                                        hit.matchEndInSnippet,
                                        tokens.accent
                                    ) {
                                        buildAnnotatedString {
                                            val s = hit.matchStartInSnippet.coerceIn(0, hit.snippet.length)
                                            val e = hit.matchEndInSnippet.coerceIn(s, hit.snippet.length)
                                            append(hit.snippet.substring(0, s))
                                            withStyle(
                                                SpanStyle(
                                                    color = tokens.accent,
                                                    fontWeight = FontWeight.SemiBold,
                                                    background = tokens.accentSoftFill
                                                )
                                            ) {
                                                append(hit.snippet.substring(s, e))
                                            }
                                            append(hit.snippet.substring(e))
                                        }
                                    }
                                    Text(
                                        text = annotated,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = tokens.textPrimary,
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                LaPlaceDivider(color = tokens.hairline.copy(alpha = 0.5f))
                            }
                        }
                    }
                }
            }
        }
    }
}
