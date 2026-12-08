package com.laplacereader.android.ui.bookshelf

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.MenuBook
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.FormatListBulleted
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.CheckCircleOutline
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.StarBorder
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.laplacereader.android.app.AppContainer
import com.laplacereader.android.designsystem.BookCoverThumbnail
import com.laplacereader.android.designsystem.LaPlaceCircleIconBadge
import com.laplacereader.android.designsystem.LaPlaceConfirmDialog
import com.laplacereader.android.designsystem.LaPlaceDivider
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
import com.laplacereader.android.ui.common.formatCompactDurationZh
import com.laplacereader.android.ui.common.formatFileSize
import com.laplacereader.android.ui.common.formatProgressPercent
import com.laplacereader.android.ui.common.parseHexColor
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookGroup
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.BookTag
import com.laplacereader.core.model.NoteType
import com.laplacereader.services.sync.SyncCoordinator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full-screen Book Detail overlay faithfully implementing `ui-prototypes-v2/02-book-detail.html`.
 * Back arrow only in top bar, centered tactile cover, serif title, accent author, 3 clean facts,
 * full-width primary pill CTA, progress bar, 4 circular actions, native rows, and modal sheets.
 */
@Composable
fun BookDetailScreen(
    book: Book,
    container: AppContainer,
    groups: List<BookGroup>,
    tags: List<BookTag>,
    assignedTagIds: Set<Long>,
    onBack: () -> Unit,
    onOpenBook: () -> Unit,
    onExportNotes: (List<BookNote>) -> Unit,
    onBookDeleted: (Book) -> Unit,
    onTagsChanged: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val bookNotes by remember(book.id) {
        container.bookNoteRepository.observeForBook(book.id)
    }.collectAsState(initial = emptyList())

    var totalReadingSeconds by remember(book.id) { mutableIntStateOf(0) }
    val dbVersion by container.databaseHelper.changeVersion.collectAsState()
    val syncSettings by container.preferences.sync.collectAsState()
    val webdav = syncSettings.webDAV
    val isWebDavConfigured = webdav.enabled && webdav.url.isNotBlank()
    var localFileCheckTick by remember(book.id) { mutableIntStateOf(0) }
    var isBookAvailableLocally by remember(book.id) { mutableStateOf(true) }
    var isCloudActionBusy by remember(book.id) { mutableStateOf(false) }

    LaunchedEffect(book.id, dbVersion) {
        totalReadingSeconds = runCatching {
            container.readingTimeRepository.totalSeconds(book.id)
        }.getOrDefault(0)
    }
    LaunchedEffect(book.id, book.filePath, localFileCheckTick, dbVersion) {
        isBookAvailableLocally = withContext(Dispatchers.IO) {
            SyncCoordinator.isBookFilePresentLocally(book, container.storage)
        }
    }

    val highlightNotes = remember(bookNotes) { bookNotes.filter { it.type != NoteType.BOOKMARK } }
    val bookmarks = remember(bookNotes) { bookNotes.filter { it.type == NoteType.BOOKMARK } }
    val assignedTags = remember(tags, assignedTagIds) {
        tags.filter { assignedTagIds.contains(it.id) }
    }
    val currentGroupName = remember(groups, book.groupId) {
        groups.firstOrNull { !it.isDeleted && it.id == book.groupId }?.name
    }

    var aboutExpanded by remember(book.id) { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }
    var showEditSheet by remember { mutableStateOf(false) }
    var showGroupSheet by remember { mutableStateOf(false) }
    var showNotesSheet by remember { mutableStateOf(false) }
    var showBookmarksSheet by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val replaceFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            try {
                container.bookImportService.replaceBookFile(context, book, uri)
                toast.success("已替换文件")
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                toast.error(t.message?.take(32) ?: "替换失败")
            }
        }
    }

    BackHandler(enabled = true) {
        onBack()
    }

    val isFavorited = book.clampedRating >= 4.5
    val chapterHint = remember(book.lastReadPosition, book.readingPercentage) {
        val loc = book.decodedLocation
        if (loc != null && (loc.safeChapterIndex > 0 || book.clampedReadingPercentage > 0.001)) {
            "第 ${loc.safeChapterIndex + 1} 章"
        } else {
            null
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
            .statusBarsPadding()
    ) {
        // Minimal top app bar: Back arrow only
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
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

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 40.dp)
        ) {
            // Centered hero cover, title, author, 3 compact facts
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 24.dp, top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                BookCoverThumbnail(
                    book = book,
                    storage = container.storage,
                    aspectRatio = 0.70f,
                    cornerRadius = 10.dp,
                    showTitleOnDefault = true,
                    showAuthorOnDefault = true,
                    showFormatBadge = false,
                    maxDecodeWidthPx = 640,
                    modifier = Modifier.width(156.dp)
                )

                Spacer(modifier = Modifier.height(24.dp))

                Text(
                    text = book.title.ifBlank { "无标题" },
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontFamily = FontFamily.Serif,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 24.sp,
                        lineHeight = 32.sp
                    ),
                    color = tokens.textPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(4.dp))

                Text(
                    text = book.author.trim().ifEmpty { "未知作者" },
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = FontWeight.Medium,
                        textDecoration = if (tokens.isEInk) TextDecoration.Underline else TextDecoration.None
                    ),
                    color = if (tokens.isEInk) tokens.textPrimary else tokens.accent,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Spacer(modifier = Modifier.height(16.dp))

                val firstFactText = if (totalReadingSeconds > 0) {
                    formatCompactDurationZh(totalReadingSeconds)
                } else {
                    when {
                        book.isFinished -> "已读完"
                        book.isReading -> "在读"
                        else -> "想读"
                    }
                }

                BookFactsRow(
                    facts = listOf(
                        Icons.AutoMirrored.Outlined.MenuBook to firstFactText,
                        Icons.Outlined.Description to book.format.displayName,
                        Icons.Outlined.Storage to formatFileSize(book.fileSize)
                    )
                )
            }

            // Primary full-width pill CTA + progress bar
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 24.dp, top = 24.dp)
            ) {
                Button(
                    onClick = onOpenBook,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(56.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.onAccent
                    ),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (book.isUnread) "开始阅读" else "继续阅读",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    LaPlaceProgressBar(
                        progress = book.clampedReadingPercentage.toFloat(),
                        height = 4.dp,
                        trackColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = formatProgressPercent(book.clampedReadingPercentage),
                        style = MaterialTheme.typography.labelMedium.tabular(),
                        color = tokens.textSecondary
                    )
                }
            }

            // 4 circular LaPlaceCircleIconBadge actions
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 12.dp, top = 20.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                BookCircleAction(
                    icon = if (isFavorited) Icons.Rounded.Star else Icons.Outlined.StarBorder,
                    label = "收藏",
                    active = isFavorited,
                    onClick = {
                        val nextRating = if (isFavorited) 0.0 else 5.0
                        scope.launch {
                            runCatching {
                                container.bookRepository.update(
                                    book.copy(
                                        rating = nextRating,
                                        updateTime = System.currentTimeMillis()
                                    )
                                )
                            }.onSuccess {
                                toast.info(if (nextRating >= 4.5) "已收藏" else "已取消收藏")
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                )

                BookCircleAction(
                    icon = Icons.Outlined.Folder,
                    label = "分组",
                    active = book.groupId > 0L && currentGroupName != null,
                    onClick = { showGroupSheet = true },
                    modifier = Modifier.weight(1f)
                )

                BookCircleAction(
                    icon = Icons.Outlined.Share,
                    label = "分享",
                    active = false,
                    onClick = {
                        shareBookFileOrText(
                            context = context,
                            book = book,
                            storage = container.storage,
                            onError = { toast.error("无法分享") }
                        )
                    },
                    modifier = Modifier.weight(1f)
                )

                BookCircleAction(
                    icon = Icons.Rounded.MoreHoriz,
                    label = "更多",
                    active = false,
                    onClick = { showMoreSheet = true },
                    modifier = Modifier.weight(1f)
                )
            }

            LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))

            // Clean native M3 rows wired to real data
            LaPlaceListRow(
                title = "目录",
                leading = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.FormatListBulleted,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                },
                trailing = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (!chapterHint.isNullOrBlank()) {
                            Text(
                                text = chapterHint,
                                style = MaterialTheme.typography.bodyMedium.tabular(),
                                color = tokens.textSecondary
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                },
                onClick = onOpenBook,
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            LaPlaceListRow(
                title = "笔记",
                leading = {
                    Icon(
                        imageVector = Icons.Outlined.EditNote,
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
                            text = "${highlightNotes.size}",
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            color = tokens.textSecondary
                        )
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                },
                onClick = { showNotesSheet = true },
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            LaPlaceListRow(
                title = "书签",
                leading = {
                    Icon(
                        imageVector = Icons.Outlined.BookmarkBorder,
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
                            text = "${bookmarks.size}",
                            style = MaterialTheme.typography.bodyMedium.tabular(),
                            color = tokens.textSecondary
                        )
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                },
                onClick = { showBookmarksSheet = true },
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            LaPlaceListRow(
                title = "编辑信息",
                leading = {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = null,
                        modifier = Modifier.size(22.dp)
                    )
                },
                trailing = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (assignedTags.isNotEmpty()) {
                            Text(
                                text = assignedTags.take(2).joinToString(" · ") { it.name },
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                },
                onClick = { showEditSheet = true },
                modifier = Modifier.padding(horizontal = 8.dp)
            )

            val descriptionText = book.description.trim()
            if (descriptionText.isNotEmpty()) {
                LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp))

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { aboutExpanded = !aboutExpanded }
                        .padding(horizontal = 24.dp, vertical = 4.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(44.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "简介",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = tokens.textPrimary
                        )
                        Icon(
                            imageVector = if (aboutExpanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore,
                            contentDescription = null,
                            tint = tokens.textSecondary,
                            modifier = Modifier.size(22.dp)
                        )
                    }

                    Text(
                        text = descriptionText,
                        style = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 15.sp,
                            lineHeight = 24.sp
                        ),
                        color = if (tokens.isEInk) tokens.textPrimary else tokens.textSecondary,
                        maxLines = if (aboutExpanded) Int.MAX_VALUE else 3,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    // More Actions Modal Sheet
    if (showMoreSheet) {
        LaPlaceModalSheet(onDismissRequest = { showMoreSheet = false }) {
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.Edit,
                label = "编辑信息",
                onClick = {
                    showMoreSheet = false
                    showEditSheet = true
                }
            )
            LaPlaceSheetActionRow(
                icon = if (book.isFinished) Icons.Outlined.Replay else Icons.Outlined.CheckCircleOutline,
                label = if (book.isFinished) "标为想读" else "标为读完",
                onClick = {
                    showMoreSheet = false
                    scope.launch {
                        val updated = if (book.isFinished) {
                            book.copy(
                                readingPercentage = 0.0,
                                lastReadTime = null,
                                updateTime = System.currentTimeMillis()
                            )
                        } else {
                            book.copy(
                                readingPercentage = 1.0,
                                lastReadTime = System.currentTimeMillis(),
                                updateTime = System.currentTimeMillis()
                            )
                        }
                        runCatching { container.bookRepository.update(updated) }.onSuccess {
                            toast.info(if (book.isFinished) "已标为想读" else "已标为读完")
                        }
                    }
                }
            )
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.Download,
                label = "导出笔记",
                onClick = {
                    showMoreSheet = false
                    onExportNotes(bookNotes)
                }
            )
            if (isWebDavConfigured) {
                if (!isBookAvailableLocally) {
                    LaPlaceSheetActionRow(
                        icon = Icons.Outlined.CloudDownload,
                        label = if (isCloudActionBusy) "正在下载…" else "下载到本地",
                        onClick = {
                            if (isCloudActionBusy) return@LaPlaceSheetActionRow
                            showMoreSheet = false
                            toast.info("正在从云端下载《${book.title.ifBlank { "书籍" }}》…")
                            scope.launch {
                                isCloudActionBusy = true
                                try {
                                    container.syncCoordinator.downloadBookOnDemand(
                                        book = book,
                                        config = webdav
                                    )
                                    localFileCheckTick += 1
                                    toast.success("已下载到本地")
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (t: Throwable) {
                                    toast.error(t.message ?: "下载失败")
                                } finally {
                                    isCloudActionBusy = false
                                }
                            }
                        }
                    )
                } else {
                    LaPlaceSheetActionRow(
                        icon = Icons.Outlined.CloudDone,
                        label = if (isCloudActionBusy) "正在处理…" else "释放本地空间",
                        onClick = {
                            if (isCloudActionBusy) return@LaPlaceSheetActionRow
                            showMoreSheet = false
                            toast.info("正在从云端下载《${book.title.ifBlank { "书籍" }}》…")
                            scope.launch {
                                isCloudActionBusy = true
                                try {
                                    container.syncCoordinator.releaseLocalBook(
                                        book = book,
                                        config = webdav,
                                        verifyCloudCopy = true
                                    )
                                    localFileCheckTick += 1
                                    toast.success("已释放本地空间")
                                } catch (ce: CancellationException) {
                                    throw ce
                                } catch (t: Throwable) {
                                    toast.error(t.message ?: "释放失败")
                                } finally {
                                    isCloudActionBusy = false
                                }
                            }
                        }
                    )
                }
            }
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.SwapHoriz,
                label = "替换文件",
                onClick = {
                    showMoreSheet = false
                    replaceFileLauncher.launch(arrayOf("*/*"))
                }
            )
            LaPlaceSheetActionRow(
                icon = Icons.Outlined.DeleteOutline,
                label = "删除",
                destructive = true,
                onClick = {
                    showMoreSheet = false
                    showDeleteConfirm = true
                }
            )
        }
    }

    // Edit Metadata & Tags Sheet (matches 02-book-detail-edit-sheet.png)
    if (showEditSheet) {
        BookEditMetadataSheet(
            book = book,
            allTags = tags,
            assignedTagIds = assignedTagIds,
            onSave = { newTitle, newAuthor, newDescription ->
                scope.launch {
                    runCatching {
                        container.bookRepository.update(
                            book.copy(
                                title = newTitle,
                                author = newAuthor,
                                description = newDescription,
                                updateTime = System.currentTimeMillis()
                            )
                        )
                    }.onSuccess {
                        toast.success("已保存")
                        showEditSheet = false
                    }.onFailure { err ->
                        toast.error(err.message?.take(32) ?: "保存失败")
                    }
                }
            },
            onToggleTag = { tagId ->
                scope.launch {
                    runCatching {
                        if (assignedTagIds.contains(tagId)) {
                            container.bookTagRepository.removeTagFromBook(tagId, book.id)
                        } else {
                            container.bookTagRepository.addTagToBook(tagId, book.id)
                        }
                        onTagsChanged()
                    }
                }
            },
            onCreateAndAssignTag = { tagName ->
                scope.launch {
                    runCatching {
                        val colorRgb = LaPlacePalettes.tagRgbPresets[tags.size % LaPlacePalettes.tagRgbPresets.size]
                        val created = container.bookTagRepository.upsertTag(tagName, colorRgb)
                        container.bookTagRepository.addTagToBook(created.id, book.id)
                        onTagsChanged()
                    }.onSuccess {
                        toast.success("已添加标签")
                    }
                }
            },
            onDismiss = { showEditSheet = false }
        )
    }

    // Group Picker Sheet
    if (showGroupSheet) {
        BookGroupPickerSheet(
            currentGroupId = book.groupId,
            groups = groups.filterNot { it.isDeleted },
            onSelectGroup = { groupId, label ->
                showGroupSheet = false
                if (book.groupId != groupId) {
                    scope.launch {
                        runCatching {
                            container.bookRepository.updateGroup(listOf(book.id), groupId)
                        }.onSuccess {
                            toast.success("已移至「$label」")
                        }
                    }
                }
            },
            onCreateGroup = { name ->
                scope.launch {
                    runCatching {
                        val created = container.bookGroupRepository.insert(name)
                        container.bookRepository.updateGroup(listOf(book.id), created.id)
                    }.onSuccess {
                        showGroupSheet = false
                        toast.success("已移至「$name」")
                    }.onFailure { err ->
                        toast.error(err.message?.take(32) ?: "创建失败")
                    }
                }
            },
            onDismiss = { showGroupSheet = false }
        )
    }

    // Book Notes Preview Sheet
    if (showNotesSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showNotesSheet = false },
            title = "笔记"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (highlightNotes.isEmpty()) {
                    Text(
                        text = "暂无笔记",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp)
                    )
                } else {
                    highlightNotes.take(30).forEachIndexed { index, note ->
                        if (index > 0) {
                            LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp))
                        }
                        BookDetailNoteItem(
                            note = note,
                            onClick = {
                                showNotesSheet = false
                                onOpenBook()
                            }
                        )
                    }
                    LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))
                    LaPlaceSheetActionRow(
                        icon = Icons.Outlined.Download,
                        label = "导出笔记",
                        onClick = {
                            showNotesSheet = false
                            onExportNotes(bookNotes)
                        }
                    )
                }
            }
        }
    }

    // Book Bookmarks Preview Sheet
    if (showBookmarksSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showBookmarksSheet = false },
            title = "书签"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                if (bookmarks.isEmpty()) {
                    Text(
                        text = "暂无书签",
                        style = MaterialTheme.typography.bodyMedium,
                        color = tokens.textSecondary,
                        modifier = Modifier.padding(horizontal = 24.dp, vertical = 20.dp)
                    )
                } else {
                    bookmarks.forEach { bm ->
                        LaPlaceListRow(
                            title = bm.chapter.trim().ifEmpty { bm.content.trim().ifEmpty { "书签" } },
                            subtitle = bm.content.trim().takeIf { it.isNotEmpty() && it != bm.chapter.trim() },
                            leading = {
                                Icon(
                                    imageVector = Icons.Outlined.BookmarkBorder,
                                    contentDescription = null,
                                    modifier = Modifier.size(20.dp)
                                )
                            },
                            trailing = {
                                IconButton(
                                    onClick = {
                                        scope.launch {
                                            runCatching { container.bookNoteRepository.delete(bm.id) }
                                                .onSuccess { toast.info("已删除书签") }
                                        }
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.DeleteOutline,
                                        contentDescription = "删除书签",
                                        tint = tokens.textSecondary,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            },
                            onClick = {
                                showBookmarksSheet = false
                                onOpenBook()
                            }
                        )
                    }
                }
            }
        }
    }

    // Delete Confirmation Dialog
    if (showDeleteConfirm) {
        LaPlaceConfirmDialog(
            title = "删除书籍",
            message = "将从书架移除《${book.title.ifBlank { "无标题" }}》",
            confirmLabel = "删除",
            destructive = true,
            onConfirm = {
                showDeleteConfirm = false
                onBookDeleted(book)
            },
            onDismiss = { showDeleteConfirm = false }
        )
    }
}

@Composable
private fun BookFactsRow(
    facts: List<Pair<ImageVector, String>>,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val contentColor = if (tokens.isEInk) tokens.textPrimary else tokens.textSecondary

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center
    ) {
        facts.forEachIndexed { index, (icon, value) ->
            if (index > 0) {
                Box(
                    modifier = Modifier
                        .width(if (tokens.isEInk) 1.25.dp else 1.dp)
                        .height(16.dp)
                        .background(tokens.hairline)
                )
            }
            Row(
                modifier = Modifier.padding(horizontal = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    color = contentColor,
                    maxLines = 1
                )
            }
        }
    }
}

@Composable
private fun BookCircleAction(
    icon: ImageVector,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val badgeBg = when {
        active && tokens.isEInk -> tokens.accent
        active -> tokens.accentContainer
        else -> MaterialTheme.colorScheme.surfaceContainer
    }
    val badgeFg = when {
        active && tokens.isEInk -> tokens.onAccent
        active -> tokens.accent
        else -> tokens.textPrimary
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        if (active && tokens.isEInk) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(tokens.accent),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = tokens.onAccent,
                    modifier = Modifier.size(22.dp)
                )
            }
        } else {
            LaPlaceCircleIconBadge(
                icon = icon,
                containerColor = badgeBg,
                contentColor = badgeFg,
                size = 48.dp,
                iconSize = 22.dp
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = if (tokens.isEInk) tokens.textPrimary else tokens.textSecondary,
            maxLines = 1
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BookEditMetadataSheet(
    book: Book,
    allTags: List<BookTag>,
    assignedTagIds: Set<Long>,
    onSave: (title: String, author: String, description: String) -> Unit,
    onToggleTag: (Long) -> Unit,
    onCreateAndAssignTag: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    var titleInput by remember(book.id, book.title) { mutableStateOf(book.title) }
    var authorInput by remember(book.id, book.author) { mutableStateOf(book.author) }
    var descInput by remember(book.id, book.description) { mutableStateOf(book.description) }
    var showTagPicker by remember { mutableStateOf(false) }
    var newTagName by remember { mutableStateOf("") }

    val assignedTags = remember(allTags, assignedTagIds) {
        allTags.filter { assignedTagIds.contains(it.id) }
    }
    val unassignedTags = remember(allTags, assignedTagIds) {
        allTags.filterNot { assignedTagIds.contains(it.id) }
    }

    val fieldColors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = tokens.accent,
        unfocusedBorderColor = tokens.hairline,
        focusedLabelColor = tokens.accent,
        unfocusedLabelColor = tokens.textSecondary,
        cursorColor = tokens.accent,
        focusedTextColor = tokens.textPrimary,
        unfocusedTextColor = tokens.textPrimary
    )

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "编辑"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
                .padding(horizontal = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            OutlinedTextField(
                value = titleInput,
                onValueChange = { titleInput = it },
                label = { Text("书名") },
                singleLine = true,
                shape = RoundedCornerShape(LaPlaceRadius.Control),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = authorInput,
                onValueChange = { authorInput = it },
                label = { Text("作者") },
                singleLine = true,
                shape = RoundedCornerShape(LaPlaceRadius.Control),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            OutlinedTextField(
                value = descInput,
                onValueChange = { descInput = it },
                label = { Text("简介") },
                minLines = 2,
                maxLines = 4,
                shape = RoundedCornerShape(LaPlaceRadius.Control),
                colors = fieldColors,
                modifier = Modifier.fillMaxWidth()
            )

            // Assigned tags + add tag toggle
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                assignedTags.forEach { tag ->
                    Surface(
                        onClick = { onToggleTag(tag.id) },
                        shape = RoundedCornerShape(8.dp),
                        color = if (tokens.isEInk) tokens.surfaceCanvas else tokens.accentContainer,
                        border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null
                    ) {
                        Row(
                            modifier = Modifier
                                .heightIn(min = 32.dp)
                                .padding(start = 12.dp, end = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Text(
                                text = tag.name,
                                style = MaterialTheme.typography.labelLarge,
                                color = if (tokens.isEInk) tokens.textPrimary else tokens.onAccentContainer
                            )
                            Icon(
                                imageVector = Icons.Rounded.Close,
                                contentDescription = "移除标签",
                                tint = tokens.textSecondary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }

                LaPlaceFilterChip(
                    label = "标签",
                    selected = showTagPicker,
                    leadingIcon = Icons.Rounded.Add,
                    onClick = { showTagPicker = !showTagPicker }
                )
            }

            if (showTagPicker) {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (unassignedTags.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            unassignedTags.forEach { tag ->
                                LaPlaceFilterChip(
                                    label = tag.name,
                                    selected = false,
                                    dotColor = colorFromRgbInt(tag.sanitizedColorRGB),
                                    onClick = { onToggleTag(tag.id) }
                                )
                            }
                        }
                    }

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
                            colors = fieldColors,
                            modifier = Modifier.weight(1f)
                        )
                        Button(
                            onClick = {
                                val trimmed = newTagName.trim()
                                if (trimmed.isNotEmpty()) {
                                    onCreateAndAssignTag(trimmed)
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
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                TextButton(onClick = onDismiss) {
                    Text("取消", color = tokens.accent)
                }
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = {
                        onSave(titleInput.trim(), authorInput.trim(), descInput.trim())
                    },
                    enabled = titleInput.trim().isNotEmpty(),
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.onAccent
                    ),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                ) {
                    Text("保存", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold))
                }
            }
        }
    }
}

@Composable
private fun BookGroupPickerSheet(
    currentGroupId: Long,
    groups: List<BookGroup>,
    onSelectGroup: (groupId: Long, label: String) -> Unit,
    onCreateGroup: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    var showCreateInput by remember { mutableStateOf(false) }
    var newGroupName by remember { mutableStateOf("") }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "分组"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .imePadding()
        ) {
            GroupRadioOptionRow(
                label = "未分组",
                selected = currentGroupId == 0L,
                onClick = { onSelectGroup(0L, "未分组") }
            )
            groups.filter { !it.isDeleted && it.id != 0L }.forEach { group ->
                GroupRadioOptionRow(
                    label = group.name.ifBlank { "未命名" },
                    selected = currentGroupId == group.id,
                    onClick = { onSelectGroup(group.id, group.name.ifBlank { "未命名" }) }
                )
            }

            LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp))

            if (!showCreateInput) {
                LaPlaceSheetActionRow(
                    icon = Icons.Rounded.CreateNewFolder,
                    label = "新建分组",
                    onClick = { showCreateInput = true }
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = newGroupName,
                        onValueChange = { newGroupName = it },
                        placeholder = { Text("分组名称") },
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
                            val trimmed = newGroupName.trim()
                            if (trimmed.isNotEmpty()) {
                                onCreateGroup(trimmed)
                            }
                        },
                        enabled = newGroupName.trim().isNotEmpty(),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = tokens.accent,
                            contentColor = tokens.onAccent
                        ),
                        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                    ) {
                        Text("创建", style = MaterialTheme.typography.labelLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun GroupRadioOptionRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick
            )
            .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            color = tokens.textPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(
                selectedColor = tokens.accent,
                unselectedColor = tokens.textSecondary
            )
        )
    }
}

@Composable
private fun BookDetailNoteItem(
    note: BookNote,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val accentBarColor = if (tokens.isEInk) {
        tokens.textPrimary
    } else {
        parseHexColor(note.normalizedColorHex, fallback = tokens.accent)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clickable(onClick = onClick)
            .padding(horizontal = 24.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .heightIn(min = 32.dp)
                .clip(CircleShape)
                .background(accentBarColor)
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = note.content.trim(),
                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Serif),
                color = tokens.textPrimary,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            val thought = note.readerNote?.trim().orEmpty()
            if (thought.isNotEmpty()) {
                Text(
                    text = thought,
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.textSecondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

private fun shareBookFileOrText(
    context: Context,
    book: Book,
    storage: com.laplacereader.core.config.AppStoragePaths,
    onError: () -> Unit
) {
    runCatching {
        val bookFile = book.resolvedFile(storage)
        val shareIntent = if (bookFile.exists() && bookFile.isFile && bookFile.length() > 0L) {
            val contentUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                bookFile
            )
            Intent(Intent.ACTION_SEND).apply {
                type = "application/octet-stream"
                putExtra(Intent.EXTRA_STREAM, contentUri)
                putExtra(Intent.EXTRA_SUBJECT, book.title.ifBlank { bookFile.name })
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            val shareText = buildString {
                append("《")
                append(book.title.ifBlank { "无标题" })
                append("》")
                if (book.author.isNotBlank()) {
                    append(" — ")
                    append(book.author.trim())
                }
            }
            Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, shareText)
            }
        }
        val chooser = Intent.createChooser(shareIntent, book.title.ifBlank { "分享" })
        chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(chooser)
    }.onFailure {
        onError()
    }
}
