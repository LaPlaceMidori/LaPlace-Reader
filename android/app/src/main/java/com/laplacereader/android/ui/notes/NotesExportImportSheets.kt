package com.laplacereader.android.ui.notes

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.MenuBook
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.laplacereader.android.designsystem.BookCoverThumbnail
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceFilterChip
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceSegmentedRow
import com.laplacereader.android.designsystem.LaPlaceSwitchRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.database.BookNoteRepository
import com.laplacereader.core.model.Book
import com.laplacereader.core.model.BookNote
import com.laplacereader.core.model.NotesExportFormat
import com.laplacereader.core.model.NotesJSONMatchKind
import com.laplacereader.services.notes.NotesExportImportService
import com.laplacereader.services.notes.NotesExportOutput
import com.laplacereader.services.notes.NotesImportInspection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private enum class ExportScopeOption(val label: String) {
    SINGLE_BOOK("本书"),
    FULL_LIBRARY("全部")
}

private data class ExportFormatChipInfo(
    val format: NotesExportFormat,
    val label: String,
    val mimeType: String
)

private val ExportFormatOptions = listOf(
    ExportFormatChipInfo(NotesExportFormat.MARKDOWN, "Markdown", "text/markdown"),
    ExportFormatChipInfo(NotesExportFormat.TXT, "纯文本", "text/plain"),
    ExportFormatChipInfo(NotesExportFormat.CSV, "表格", "text/csv"),
    ExportFormatChipInfo(NotesExportFormat.JSON, "JSON", "application/json")
)

/**
 * 笔记导出底部面板：
 * 支持范围切换（本书 / 全部）、格式选择（Markdown / 纯文本 / 表格 / JSON）、
 * 剪贴板复制、系统文件分享与 SAF 保存导出。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun NotesExportSheet(
    selectedBook: Book?,
    selectedBookNotes: List<BookNote>,
    allBooksWithNotes: List<Pair<Book, List<BookNote>>>,
    notesExportService: NotesExportImportService,
    onDismiss: () -> Unit,
    initialFormat: NotesExportFormat = NotesExportFormat.MARKDOWN
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val canExportSingle = selectedBook != null && selectedBookNotes.isNotEmpty()
    val hasMultipleScopeChoices = canExportSingle && (
        allBooksWithNotes.size > 1 ||
            (allBooksWithNotes.size == 1 && allBooksWithNotes.first().first.id != selectedBook?.id)
        )

    var exportScope by remember(canExportSingle) {
        mutableStateOf(
            if (canExportSingle) ExportScopeOption.SINGLE_BOOK else ExportScopeOption.FULL_LIBRARY
        )
    }
    var selectedFormat by remember(initialFormat) {
        mutableStateOf(
            if (initialFormat == NotesExportFormat.COPY) NotesExportFormat.MARKDOWN else initialFormat
        )
    }
    var mergeChapters by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val activeOutput: NotesExportOutput? = remember(
        exportScope,
        selectedFormat,
        mergeChapters,
        selectedBook,
        selectedBookNotes,
        allBooksWithNotes
    ) {
        runCatching {
            when (exportScope) {
                ExportScopeOption.SINGLE_BOOK -> {
                    val book = selectedBook ?: return@runCatching null
                    notesExportService.exportNotes(
                        book = book,
                        notes = selectedBookNotes,
                        format = selectedFormat,
                        mergeChapters = mergeChapters
                    )
                }
                ExportScopeOption.FULL_LIBRARY -> {
                    if (allBooksWithNotes.isEmpty()) return@runCatching null
                    notesExportService.exportLibraryNotes(
                        booksWithNotes = allBooksWithNotes,
                        format = selectedFormat,
                        mergeChapters = mergeChapters
                    )
                }
            }
        }.onFailure { err ->
            errorMessage = err.message ?: "导出准备失败"
        }.onSuccess {
            errorMessage = null
        }.getOrNull()
    }

    val activeMimeType = remember(selectedFormat) {
        ExportFormatOptions.firstOrNull { it.format == selectedFormat }?.mimeType ?: "text/plain"
    }

    val createDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(activeMimeType)
    ) { uri ->
        val output = activeOutput ?: return@rememberLauncherForActivityResult
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { stream ->
                        stream.write(output.data)
                        stream.flush()
                    } ?: error("无法写入文件")
                }
            }
            saved.onSuccess {
                toast.success("已导出")
                onDismiss()
            }.onFailure { err ->
                errorMessage = err.message ?: "保存失败"
            }
        }
    }

    val hasExportData = activeOutput != null && activeOutput.text.isNotBlank()

    LaPlaceModalSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
        ) {
            // 顶部标题与分享图标
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 24.dp, end = 12.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "导出",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary
                )
                IconButton(
                    onClick = {
                        val output = activeOutput ?: return@IconButton
                        scope.launch {
                            val result = shareExportedFile(context, output, activeMimeType)
                            result.onFailure { err ->
                                errorMessage = err.message ?: "分享失败"
                            }
                        }
                    },
                    enabled = hasExportData
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Share,
                        contentDescription = "分享",
                        tint = if (hasExportData) tokens.textSecondary else tokens.textTertiary
                    )
                }
            }

            if (hasMultipleScopeChoices) {
                LaPlaceSegmentedRow(
                    options = ExportScopeOption.entries,
                    selected = exportScope,
                    labelOf = { it.label },
                    onSelect = { exportScope = it },
                    modifier = Modifier.padding(horizontal = 20.dp)
                )
                Spacer(Modifier.height(16.dp))
            }

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ExportFormatOptions.forEach { option ->
                    LaPlaceFilterChip(
                        label = option.label,
                        selected = selectedFormat == option.format,
                        onClick = { selectedFormat = option.format }
                    )
                }
            }

            if (selectedFormat == NotesExportFormat.MARKDOWN || selectedFormat == NotesExportFormat.TXT) {
                Spacer(Modifier.height(8.dp))
                LaPlaceSwitchRow(
                    title = "合并章节",
                    checked = mergeChapters,
                    onCheckedChange = { mergeChapters = it },
                    modifier = Modifier.padding(horizontal = 4.dp)
                )
            }

            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage.orEmpty(),
                    style = MaterialTheme.typography.bodySmall,
                    color = tokens.resolveTint(tokens.danger),
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp)
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 20.dp, top = 24.dp, bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        val text = activeOutput?.text ?: return@OutlinedButton
                        copyTextToClipboard(context, "读书笔记", text)
                        toast.success("已复制")
                        onDismiss()
                    },
                    enabled = hasExportData,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = CircleShape,
                    border = BorderStroke(
                        width = if (tokens.isEInk) 1.25.dp else 1.dp,
                        color = tokens.hairline
                    ),
                    contentPadding = PaddingValues(horizontal = 16.dp)
                ) {
                    Text(
                        text = "复制",
                        style = MaterialTheme.typography.labelLarge,
                        color = if (hasExportData) tokens.accent else tokens.textTertiary,
                        maxLines = 1
                    )
                }

                Button(
                    onClick = {
                        val output = activeOutput ?: return@Button
                        createDocumentLauncher.launch(output.suggestedFilename)
                    },
                    enabled = hasExportData,
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp),
                    shape = CircleShape,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = tokens.accent,
                        contentColor = tokens.onAccent
                    ),
                    elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp),
                    contentPadding = PaddingValues(horizontal = 16.dp)
                ) {
                    Text(
                        text = "导出",
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/**
 * 笔记导入底部面板：
 * 使用原生底部列表切换目标书籍（替代 DropdownMenu），通过 SAF 选择备份文件并执行导入。
 */
@Composable
fun NotesImportSheet(
    books: List<Book>,
    initialTargetBook: Book?,
    bookNoteRepository: BookNoteRepository,
    notesExportService: NotesExportImportService,
    onImportCompleted: () -> Unit,
    onDismiss: () -> Unit,
    storage: AppStoragePaths? = null
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var targetBook by remember(initialTargetBook, books) {
        mutableStateOf(initialTargetBook ?: books.firstOrNull())
    }
    var pickingBook by remember { mutableStateOf(false) }

    var selectedBytes by remember { mutableStateOf<ByteArray?>(null) }
    var selectedFileName by remember { mutableStateOf<String?>(null) }
    var inspection by remember { mutableStateOf<NotesImportInspection?>(null) }
    var allowFuzzyMatch by remember { mutableStateOf(true) }
    var allowMismatchOverride by remember { mutableStateOf(false) }
    var forceOverwrite by remember { mutableStateOf(false) }
    var isImporting by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(targetBook, selectedBytes) {
        val bytes = selectedBytes
        val book = targetBook
        if (bytes != null && book != null) {
            runCatching {
                notesExportService.inspectNotesJson(bytes, book)
            }.onSuccess { result ->
                inspection = result
                errorMessage = null
                if (result.matchKind != NotesJSONMatchKind.NONE) {
                    allowMismatchOverride = false
                }
            }.onFailure { err ->
                inspection = null
                errorMessage = err.message ?: "无法解析文件"
            }
        }
    }

    val openDocumentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val readResult = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                        ?: error("无法读取文件")
                    val name = uri.lastPathSegment?.substringAfterLast('/') ?: "notes.json"
                    name to bytes
                }
            }
            readResult.onSuccess { (name, bytes) ->
                selectedFileName = name
                selectedBytes = bytes
                errorMessage = null
            }.onFailure { err ->
                errorMessage = err.message ?: "读取失败"
            }
        }
    }

    LaPlaceModalSheet(onDismissRequest = onDismiss) {
        if (pickingBook) {
            // 干净的原生书籍选择列表
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 8.dp, end = 20.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(onClick = { pickingBook = false }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            tint = tokens.textPrimary
                        )
                    }
                    Text(
                        text = "选择书籍",
                        style = MaterialTheme.typography.headlineSmall,
                        color = tokens.textPrimary
                    )
                }

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 380.dp)
                        .verticalScroll(rememberScrollState())
                ) {
                    books.forEach { book ->
                        val isSelected = targetBook?.id == book.id
                        LaPlaceListRow(
                            title = book.title,
                            subtitle = book.author.takeIf { it.isNotBlank() },
                            leading = {
                                if (storage != null) {
                                    BookCoverThumbnail(
                                        book = book,
                                        storage = storage,
                                        showTitleOnDefault = false,
                                        showAuthorOnDefault = false,
                                        showFormatBadge = false,
                                        cornerRadius = 4.dp,
                                        modifier = Modifier.width(32.dp)
                                    )
                                } else {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                                        contentDescription = null,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                            },
                            trailing = if (isSelected) {
                                {
                                    Icon(
                                        imageVector = Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = tokens.accent,
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            } else {
                                null
                            },
                            onClick = {
                                targetBook = book
                                pickingBook = false
                            }
                        )
                    }
                }
            }
        } else {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = "导入",
                    style = MaterialTheme.typography.headlineSmall,
                    color = tokens.textPrimary,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp)
                )

                // 目标书籍行
                LaPlaceListRow(
                    title = targetBook?.title ?: "选择书籍",
                    subtitle = targetBook?.author?.takeIf { it.isNotBlank() },
                    leading = {
                        val book = targetBook
                        if (storage != null && book != null) {
                            BookCoverThumbnail(
                                book = book,
                                storage = storage,
                                showTitleOnDefault = false,
                                showAuthorOnDefault = false,
                                showFormatBadge = false,
                                cornerRadius = 4.dp,
                                modifier = Modifier.width(32.dp)
                            )
                        } else {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.MenuBook,
                                contentDescription = null,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    },
                    trailing = {
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = tokens.textTertiary,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    onClick = if (books.isNotEmpty() && !isImporting) {
                        { pickingBook = true }
                    } else {
                        null
                    },
                    enabled = books.isNotEmpty() && !isImporting
                )

                LaPlaceDivider(modifier = Modifier.padding(horizontal = 16.dp))

                // 文件选择行
                LaPlaceListRow(
                    title = "选择文件",
                    subtitle = selectedFileName,
                    leading = {
                        Icon(
                            imageVector = Icons.Rounded.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp)
                        )
                    },
                    trailing = {
                        Icon(
                            imageVector = Icons.Rounded.ChevronRight,
                            contentDescription = null,
                            tint = tokens.textTertiary,
                            modifier = Modifier.size(20.dp)
                        )
                    },
                    onClick = if (targetBook != null && !isImporting) {
                        { openDocumentLauncher.launch(arrayOf("application/json", "text/plain", "*/*")) }
                    } else {
                        null
                    },
                    enabled = targetBook != null && !isImporting
                )

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage.orEmpty(),
                        style = MaterialTheme.typography.bodySmall,
                        color = tokens.resolveTint(tokens.danger),
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    )
                }

                // 预检结果与极简开关
                val currentInspection = inspection
                val currentBook = targetBook
                if (currentInspection != null && currentBook != null) {
                    LaPlaceDivider(modifier = Modifier.padding(horizontal = 16.dp))

                    val (statusIcon, statusTint, statusLabel) = when (currentInspection.matchKind) {
                        NotesJSONMatchKind.EXACT_MD5 ->
                            Triple(Icons.Rounded.CheckCircle, tokens.success, "已匹配 · ${currentInspection.noteCount} 条")
                        NotesJSONMatchKind.FUZZY_TITLE_AUTHOR ->
                            Triple(Icons.Rounded.Warning, tokens.warning, "书名匹配 · ${currentInspection.noteCount} 条")
                        NotesJSONMatchKind.NONE ->
                            Triple(Icons.Rounded.ErrorOutline, tokens.danger, "书籍不同 · ${currentInspection.noteCount} 条")
                    }

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = statusIcon,
                            contentDescription = null,
                            tint = tokens.resolveTint(statusTint),
                            modifier = Modifier.size(20.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = statusLabel,
                                style = MaterialTheme.typography.bodyMedium,
                                color = tokens.textPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            val sourceTitle = currentInspection.payload.book.title.trim()
                            if (currentInspection.matchKind == NotesJSONMatchKind.NONE && sourceTitle.isNotEmpty()) {
                                Text(
                                    text = sourceTitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = tokens.textSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    if (currentInspection.matchKind == NotesJSONMatchKind.FUZZY_TITLE_AUTHOR) {
                        LaPlaceSwitchRow(
                            title = "按书名导入",
                            checked = allowFuzzyMatch,
                            onCheckedChange = { allowFuzzyMatch = it }
                        )
                    } else if (currentInspection.matchKind == NotesJSONMatchKind.NONE) {
                        LaPlaceSwitchRow(
                            title = "仍要导入",
                            checked = allowMismatchOverride,
                            onCheckedChange = { allowMismatchOverride = it }
                        )
                    }

                    LaPlaceSwitchRow(
                        title = "覆盖已有",
                        checked = forceOverwrite,
                        onCheckedChange = { forceOverwrite = it }
                    )
                }

                // 底部按钮
                val canConfirmImport = currentInspection != null &&
                    currentBook != null &&
                    selectedBytes != null &&
                    !isImporting &&
                    when (currentInspection.matchKind) {
                        NotesJSONMatchKind.EXACT_MD5 -> true
                        NotesJSONMatchKind.FUZZY_TITLE_AUTHOR -> allowFuzzyMatch
                        NotesJSONMatchKind.NONE -> allowMismatchOverride
                    }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 20.dp, end = 20.dp, top = 20.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onDismiss,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = CircleShape,
                        border = BorderStroke(
                            width = if (tokens.isEInk) 1.25.dp else 1.dp,
                            color = tokens.hairline
                        )
                    ) {
                        Text(
                            text = "取消",
                            style = MaterialTheme.typography.labelLarge,
                            color = tokens.textPrimary
                        )
                    }

                    val importBg = if (currentInspection?.matchKind == NotesJSONMatchKind.NONE) {
                        tokens.resolveTint(tokens.danger)
                    } else {
                        tokens.accent
                    }

                    Button(
                        onClick = {
                            val bytes = selectedBytes ?: return@Button
                            val book = currentBook ?: return@Button
                            scope.launch {
                                isImporting = true
                                errorMessage = null
                                val result = withContext(Dispatchers.IO) {
                                    runCatching {
                                        notesExportService.importNotesJson(
                                            data = bytes,
                                            targetBook = book,
                                            noteRepository = bookNoteRepository,
                                            allowFuzzyMatch = allowFuzzyMatch,
                                            allowMismatchOverride = allowMismatchOverride,
                                            forceOverwrite = forceOverwrite
                                        )
                                    }
                                }
                                isImporting = false
                                result.onSuccess { summary ->
                                    val totalApplied = summary.importedCount + summary.updatedCount
                                    toast.success("已导入 $totalApplied 条")
                                    onImportCompleted()
                                    onDismiss()
                                }.onFailure { err ->
                                    errorMessage = err.message ?: "导入失败"
                                }
                            }
                        },
                        enabled = canConfirmImport,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = importBg,
                            contentColor = tokens.onAccent
                        ),
                        elevation = ButtonDefaults.buttonElevation(0.dp, 0.dp, 0.dp)
                    ) {
                        if (isImporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                color = tokens.onAccent,
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text(
                                text = "导入",
                                style = MaterialTheme.typography.labelLarge
                            )
                        }
                    }
                }
            }
        }
    }
}

internal fun copyTextToClipboard(context: Context, label: String, text: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
}

private suspend fun shareExportedFile(
    context: Context,
    output: NotesExportOutput,
    mimeType: String
): Result<Unit> = runCatching {
    val tempFile = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "shared_notes").apply { mkdirs() }
        File(dir, output.suggestedFilename).apply { writeBytes(output.data) }
    }
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        tempFile
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = mimeType
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, output.suggestedFilename)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    val chooser = Intent.createChooser(intent, "分享笔记").apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(chooser)
}
