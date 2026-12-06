package com.laplacereader.android.ui.settings

import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FontDownload
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplace.ui.chrome.LaPlaceEmblem
import com.laplace.ui.chrome.LaPlaceEmblemStyle
import com.laplacereader.android.BuildConfig
import com.laplacereader.android.designsystem.BookCoverImageCache
import com.laplacereader.android.designsystem.LaPlaceConfirmDialog
import com.laplacereader.android.designsystem.LaPlaceEmptyState
import com.laplacereader.android.designsystem.LaPlaceFilterChip
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceProgressBar
import com.laplacereader.android.designsystem.LaPlaceRadioDialog
import com.laplacereader.android.designsystem.LaPlaceSectionLabel
import com.laplacereader.android.designsystem.LaPlaceSegmentedRow
import com.laplacereader.android.designsystem.LaPlaceSheetActionRow
import com.laplacereader.android.designsystem.LaPlaceSwitchRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.designsystem.tabular
import com.laplacereader.android.ui.common.formatFileSize
import com.laplacereader.android.ui.common.formatRelativeDateZh
import com.laplacereader.android.ui.reader.ReaderFontResolver
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.config.LogEntry
import com.laplacereader.core.config.LogLevel
import com.laplacereader.core.database.LaPlaceDatabaseHelper
import com.laplacereader.core.model.ChapterSplitRule
import com.laplacereader.core.model.SearchDisplayMode
import com.laplacereader.core.model.SearchEngineConfig
import com.laplacereader.core.model.StorageBreakdown
import com.laplacereader.services.network.CustomCertificateLoader
import com.laplacereader.services.network.NetworkClientFactory
import com.laplacereader.services.network.ProxyProtocolType
import com.laplacereader.services.network.ProxyTester
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.time.Instant
import java.time.ZoneId
import java.util.Date
import java.util.Locale

// ============================================================================
// 15 存储
// ============================================================================

private data class StorageLegendSlice(
    val title: String,
    val bytes: Long,
    val color: Color,
    val outlinedInEInk: Boolean = false
)

/**
 * 15 存储：Android 系统存储风格单一圆角堆叠条 + 4 项色点图例 + 清除缓存确认框 + 自定义资源面板。
 */
@Composable
internal fun StorageSettingsPane(deps: SettingsDependencies) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var refreshTick by remember { mutableIntStateOf(0) }
    var breakdown by remember { mutableStateOf(StorageBreakdown()) }
    var backupsBytes by remember { mutableLongStateOf(0L) }
    var importedFonts by remember { mutableStateOf<List<File>>(emptyList()) }
    var importedBackgrounds by remember { mutableStateOf<List<File>>(emptyList()) }

    var showClearCacheConfirm by remember { mutableStateOf(false) }
    var showAssetsSheet by remember { mutableStateOf(false) }
    var isVerifyingLibrary by remember { mutableStateOf(false) }
    var verifyDone by remember { mutableIntStateOf(0) }
    var verifyTotal by remember { mutableIntStateOf(0) }

    LaunchedEffect(refreshTick) {
        withContext(Dispatchers.IO) {
            deps.storage.ensureDirectoriesExist()
            val bd = deps.storage.calculateStorageBreakdown()
            val bkpSize = AppStoragePaths.directorySize(deps.storage.backupsDirectory)
            val fonts = deps.storage.listImportedFonts()
            val bgs = deps.storage.listCustomBackgrounds()
            withContext(Dispatchers.Main) {
                breakdown = bd
                backupsBytes = bkpSize
                importedFonts = fonts
                importedBackgrounds = bgs
            }
        }
    }

    val fontImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = copySafUriToDirectory(context, uri, deps.storage.fontsDirectory, "ttf")
            if (file != null) {
                ReaderFontResolver.clearCache()
                refreshTick++
                toast.success("已导入字体")
            } else {
                toast.error("导入失败")
            }
        }
    }

    val backgroundImportLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val file = copySafUriToDirectory(context, uri, deps.storage.backgroundsDirectory, "jpg")
            if (file != null) {
                refreshTick++
                toast.success("已导入背景图")
            } else {
                toast.error("导入失败")
            }
        }
    }

    val otherBytes = breakdown.fontsBytes +
        breakdown.backgroundsBytes +
        breakdown.databaseBytes +
        breakdown.logsBytes +
        backupsBytes
    val totalBytes = breakdown.booksBytes + breakdown.coversBytes + breakdown.cacheBytes + otherBytes
    val (totalNum, totalUnit) = remember(totalBytes) { splitFileSizeParts(totalBytes) }

    val slices = remember(
        breakdown,
        otherBytes,
        tokens.accent,
        tokens.info,
        tokens.textTertiary,
        tokens.isEInk
    ) {
        listOf(
            StorageLegendSlice(
                title = "书籍",
                bytes = breakdown.booksBytes,
                color = if (tokens.isEInk) Color(0xFF111111) else tokens.accent
            ),
            StorageLegendSlice(
                title = "封面",
                bytes = breakdown.coversBytes,
                color = if (tokens.isEInk) Color(0xFF555555) else Color(0xFF8B5E3C)
            ),
            StorageLegendSlice(
                title = "缓存",
                bytes = breakdown.cacheBytes,
                color = if (tokens.isEInk) Color(0xFF9A9A9A) else tokens.info
            ),
            StorageLegendSlice(
                title = "其他",
                bytes = otherBytes,
                color = if (tokens.isEInk) Color(0xFFFFFFFF) else tokens.textTertiary,
                outlinedInEInk = true
            )
        )
    }

    val customAssetCount = importedFonts.size + importedBackgrounds.size

    Column(modifier = Modifier.fillMaxWidth()) {
        // 顶部总用量 + 单一圆角堆叠条
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 20.dp)
        ) {
            Row(
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = totalNum,
                    style = MaterialTheme.typography.displaySmall.copy(
                        fontSize = 44.sp,
                        lineHeight = 52.sp,
                        fontWeight = FontWeight.Normal
                    ).tabular(),
                    color = tokens.textPrimary
                )
                Text(
                    text = totalUnit,
                    style = MaterialTheme.typography.titleLarge,
                    color = tokens.textSecondary,
                    modifier = Modifier.padding(bottom = 5.dp)
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            val nonZeroSlices = slices.filter { it.bytes > 0L }
            val safeTotal = totalBytes.coerceAtLeast(1L).toFloat()

            if (nonZeroSlices.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(16.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(tokens.surfaceInset)
                        .then(
                            if (tokens.isEInk) Modifier.border(1.25.dp, tokens.hairline, RoundedCornerShape(8.dp))
                            else Modifier
                        )
                )
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    nonZeroSlices.forEachIndexed { idx, slice ->
                        val isFirst = idx == 0
                        val isLast = idx == nonZeroSlices.lastIndex
                        val segShape = RoundedCornerShape(
                            topStart = if (isFirst) 8.dp else 3.dp,
                            bottomStart = if (isFirst) 8.dp else 3.dp,
                            topEnd = if (isLast) 8.dp else 3.dp,
                            bottomEnd = if (isLast) 8.dp else 3.dp
                        )
                        val weight = (slice.bytes.toFloat() / safeTotal).coerceAtLeast(0.03f)
                        Box(
                            modifier = Modifier
                                .weight(weight)
                                .height(16.dp)
                                .clip(segShape)
                                .background(slice.color)
                                .then(
                                    if (tokens.isEInk) Modifier.border(1.25.dp, tokens.hairline, segShape)
                                    else Modifier
                                )
                        )
                    }
                }
            }
        }

        // 4 项色点图例行（无重复进度条）
        slices.forEach { slice ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(slice.color)
                        .then(
                            if (tokens.isEInk && slice.outlinedInEInk) {
                                Modifier.border(1.25.dp, tokens.hairline, CircleShape)
                            } else {
                                Modifier
                            }
                        )
                )
                Text(
                    text = slice.title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = tokens.textPrimary,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = formatFileSize(slice.bytes),
                    style = MaterialTheme.typography.bodyMedium.tabular(),
                    color = tokens.textSecondary
                )
            }
        }

        SettingsSubDivider(horizontalInset = true)

        LaPlaceListRow(
            title = "清除缓存",
            onClick = { showClearCacheConfirm = true }
        )
        LaPlaceListRow(
            title = "字体与背景",
            subtitle = if (customAssetCount > 0) "$customAssetCount 项" else null,
            trailing = { SettingsChevron() },
            onClick = { showAssetsSheet = true }
        )
        LaPlaceListRow(
            title = "校验书库",
            subtitle = if (isVerifyingLibrary) "$verifyDone / $verifyTotal" else null,
            enabled = !isVerifyingLibrary,
            onClick = {
                scope.launch {
                    isVerifyingLibrary = true
                    verifyDone = 0
                    verifyTotal = 0
                    try {
                        val res = deps.bookImportService.recalculateMissingMD5s(recalculateAll = false) { done, total ->
                            verifyDone = done
                            verifyTotal = total
                        }
                        deps.onLibraryMutated?.invoke()
                        toast.success("已校验 ${res.updatedCount + res.skippedAlreadyHasMD5} 本")
                    } catch (e: Throwable) {
                        toast.error(e.message ?: "校验失败")
                    } finally {
                        isVerifyingLibrary = false
                    }
                }
            }
        )
    }

    if (showClearCacheConfirm) {
        LaPlaceConfirmDialog(
            title = "清除缓存？",
            message = "将释放 ${formatFileSize(breakdown.cacheBytes)}",
            confirmLabel = "清除",
            onConfirm = {
                showClearCacheConfirm = false
                scope.launch {
                    withContext(Dispatchers.IO) { deps.storage.clearCache() }
                    BookCoverImageCache.clear()
                    refreshTick++
                    toast.success("已清除")
                }
            },
            onDismiss = { showClearCacheConfirm = false }
        )
    }

    if (showAssetsSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showAssetsSheet = false },
            title = "字体与背景"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                LaPlaceSheetActionRow(
                    icon = Icons.Rounded.FontDownload,
                    label = "导入字体",
                    onClick = { fontImportLauncher.launch(arrayOf("*/*")) }
                )
                LaPlaceSheetActionRow(
                    icon = Icons.Rounded.AddPhotoAlternate,
                    label = "导入背景图",
                    onClick = { backgroundImportLauncher.launch(arrayOf("image/*")) }
                )

                if (importedFonts.isNotEmpty()) {
                    SettingsSubDivider(horizontalInset = true)
                    LaPlaceSectionLabel(title = "字体", modifier = Modifier.padding(top = 4.dp))
                    importedFonts.forEach { file ->
                        LaPlaceListRow(
                            title = file.nameWithoutExtension,
                            subtitle = formatFileSize(file.length()),
                            trailing = {
                                IconButton(
                                    onClick = {
                                        runCatching { file.delete() }
                                        ReaderFontResolver.clearCache()
                                        if (deps.preferences.reading.value.bookStyle.fontFamily.equals(file.nameWithoutExtension, ignoreCase = true)) {
                                            deps.preferences.updateBookStyle { it.copy(fontFamily = "System") }
                                        }
                                        refreshTick++
                                        toast.info("已删除")
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "删除",
                                        tint = tokens.resolveTint(tokens.danger),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        )
                    }
                }

                if (importedBackgrounds.isNotEmpty()) {
                    SettingsSubDivider(horizontalInset = true)
                    LaPlaceSectionLabel(title = "背景图", modifier = Modifier.padding(top = 4.dp))
                    importedBackgrounds.forEach { file ->
                        LaPlaceListRow(
                            title = file.nameWithoutExtension,
                            subtitle = formatFileSize(file.length()),
                            trailing = {
                                IconButton(
                                    onClick = {
                                        runCatching { file.delete() }
                                        if (deps.preferences.reading.value.bookStyle.bgimgPath == file.absolutePath) {
                                            deps.preferences.updateBookStyle { it.copy(bgimgPath = "") }
                                        }
                                        refreshTick++
                                        toast.info("已删除")
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "删除",
                                        tint = tokens.resolveTint(tokens.danger),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

private fun splitFileSizeParts(bytes: Long): Pair<String, String> {
    val safe = bytes.coerceAtLeast(0L)
    if (safe < 1024L) return safe.toString() to "B"
    val kb = safe / 1024.0
    if (kb < 1024.0) return String.format(Locale.US, "%.1f", kb) to "KB"
    val mb = kb / 1024.0
    if (mb < 1024.0) return String.format(Locale.US, "%.1f", mb) to "MB"
    val gb = mb / 1024.0
    return String.format(Locale.US, "%.1f", gb) to "GB"
}

// ============================================================================
// 16 搜索
// ============================================================================

/**
 * 16 搜索：索引状态头 + 自动索引开关 + TXT 分章规则面板 + 外部搜索引擎面板 + 重建/清空索引。
 */
@Composable
internal fun SearchAndImportSettingsPane(deps: SettingsDependencies) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val reading by deps.preferences.reading.collectAsState()
    val translation by deps.preferences.translation.collectAsState()

    var bookCount by remember { mutableIntStateOf(0) }
    var autoIndex by remember { mutableStateOf(SettingsUiPrefs.isSearchAutoIndex(context)) }
    var lastIndexedMillis by remember { mutableLongStateOf(SettingsUiPrefs.getSearchLastIndexedMillis(context)) }
    var isCleared by remember { mutableStateOf(SettingsUiPrefs.isSearchIndexCleared(context)) }

    var isRebuilding by remember { mutableStateOf(false) }
    var rebuildDone by remember { mutableIntStateOf(0) }
    var rebuildTotal by remember { mutableIntStateOf(0) }

    var showChapterRuleSheet by remember { mutableStateOf(false) }
    var showSearchEngineSheet by remember { mutableStateOf(false) }
    var showRebuildConfirm by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        val count = withContext(Dispatchers.IO) {
            runCatching {
                LaPlaceDatabaseHelper.inspectNonDeletedBookCount(deps.databaseHelper.databaseFile)
            }.getOrDefault(0)
        }
        bookCount = count
    }

    val statusTitle = when {
        isRebuilding -> "正在索引"
        isCleared -> "未索引"
        else -> "已索引 $bookCount 本"
    }
    val statusSub = when {
        isRebuilding -> "$rebuildDone / $rebuildTotal"
        isCleared -> "0 本"
        lastIndexedMillis > 0L -> formatRelativeDateZh(lastIndexedMillis, emptyLabel = "就绪")
        else -> "就绪"
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // 状态头部
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 18.dp)
        ) {
            Text(
                text = statusTitle,
                style = MaterialTheme.typography.titleLarge.tabular(),
                color = tokens.textPrimary
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = statusSub,
                style = MaterialTheme.typography.bodyMedium.tabular(),
                color = tokens.textSecondary
            )
            if (isRebuilding) {
                Spacer(modifier = Modifier.height(14.dp))
                val progress = if (rebuildTotal > 0) rebuildDone.toFloat() / rebuildTotal.toFloat() else 0f
                LaPlaceProgressBar(progress = progress)
            }
        }

        LaPlaceSwitchRow(
            title = "自动索引",
            checked = autoIndex,
            onCheckedChange = { enabled ->
                autoIndex = enabled
                SettingsUiPrefs.setSearchAutoIndex(context, enabled)
            }
        )

        SettingsSubDivider(horizontalInset = true)

        LaPlaceListRow(
            title = "TXT 分章规则",
            subtitle = reading.activeChapterSplitRule.name,
            onClick = { showChapterRuleSheet = true }
        )
        LaPlaceListRow(
            title = "外部搜索引擎",
            subtitle = translation.activeSearchEngine.name,
            onClick = { showSearchEngineSheet = true }
        )

        SettingsSubDivider(horizontalInset = true)

        LaPlaceListRow(
            title = "重建索引",
            enabled = !isRebuilding,
            onClick = { showRebuildConfirm = true }
        )
        LaPlaceListRow(
            title = "清空索引",
            destructive = true,
            enabled = !isRebuilding,
            onClick = { showClearConfirm = true }
        )
    }

    if (showChapterRuleSheet) {
        ChapterSplitRuleSheet(
            deps = deps,
            allRules = reading.allChapterSplitRules,
            activeRuleId = reading.activeChapterSplitRule.id,
            onDismiss = { showChapterRuleSheet = false }
        )
    }

    if (showSearchEngineSheet) {
        ExternalSearchEngineSheet(
            deps = deps,
            customEngines = translation.customSearchEngines,
            selectedEngineId = translation.selectedSearchEngineId,
            displayMode = translation.searchDisplayMode,
            onDismiss = { showSearchEngineSheet = false }
        )
    }

    if (showRebuildConfirm) {
        LaPlaceConfirmDialog(
            title = "重建索引？",
            confirmLabel = "重建",
            onConfirm = {
                showRebuildConfirm = false
                scope.launch {
                    isRebuilding = true
                    isCleared = false
                    rebuildDone = 0
                    rebuildTotal = bookCount
                    try {
                        deps.bookImportService.recalculateMissingMD5s(recalculateAll = false) { done, total ->
                            rebuildDone = done
                            rebuildTotal = total
                        }
                        val refreshedCount = withContext(Dispatchers.IO) {
                            runCatching {
                                LaPlaceDatabaseHelper.inspectNonDeletedBookCount(deps.databaseHelper.databaseFile)
                            }.getOrDefault(bookCount)
                        }
                        bookCount = refreshedCount
                        val now = System.currentTimeMillis()
                        lastIndexedMillis = now
                        SettingsUiPrefs.setSearchLastIndexedMillis(context, now)
                        SettingsUiPrefs.setSearchIndexCleared(context, false)
                        deps.logger.info("已索引 $refreshedCount 本", category = "搜索")
                        toast.success("重建完成")
                    } catch (e: Throwable) {
                        toast.error(e.message ?: "重建失败")
                    } finally {
                        isRebuilding = false
                    }
                }
            },
            onDismiss = { showRebuildConfirm = false }
        )
    }

    if (showClearConfirm) {
        LaPlaceConfirmDialog(
            title = "清空索引？",
            confirmLabel = "清空",
            destructive = true,
            onConfirm = {
                showClearConfirm = false
                scope.launch {
                    withContext(Dispatchers.IO) { deps.storage.clearCache() }
                    isCleared = true
                    SettingsUiPrefs.setSearchIndexCleared(context, true)
                    deps.logger.info("已清空搜索索引缓存", category = "搜索")
                    toast.info("已清空")
                }
            },
            onDismiss = { showClearConfirm = false }
        )
    }
}

@Composable
private fun ChapterSplitRuleSheet(
    deps: SettingsDependencies,
    allRules: List<ChapterSplitRule>,
    activeRuleId: String,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    var showAddForm by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newPattern by remember { mutableStateOf("") }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "TXT 分章规则"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .verticalScroll(rememberScrollState())
        ) {
            allRules.forEach { rule ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsSheetRadioRow(
                        label = rule.name,
                        selected = rule.id == activeRuleId,
                        onClick = {
                            deps.preferences.updateReading { it.copy(selectedChapterSplitRuleId = rule.id) }
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    if (!rule.isBuiltin) {
                        IconButton(
                            onClick = {
                                deps.preferences.updateReading { current ->
                                    val remaining = current.customChapterSplitRules.filterNot { it.id == rule.id }
                                    val nextId = if (current.selectedChapterSplitRuleId == rule.id) {
                                        ChapterSplitRule.DEFAULT_RULE_ID
                                    } else {
                                        current.selectedChapterSplitRuleId
                                    }
                                    current.copy(
                                        customChapterSplitRules = remaining,
                                        selectedChapterSplitRuleId = nextId
                                    )
                                }
                                toast.info("已删除")
                            },
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "删除",
                                tint = tokens.resolveTint(tokens.danger),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            SettingsSubDivider(horizontalInset = true)

            if (!showAddForm) {
                LaPlaceSheetActionRow(
                    icon = Icons.Rounded.Add,
                    label = "添加规则",
                    onClick = { showAddForm = true }
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SettingsOutlinedField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = "名称"
                    )
                    SettingsOutlinedField(
                        value = newPattern,
                        onValueChange = { newPattern = it },
                        label = "正则",
                        monospace = true
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                    ) {
                        TextButton(onClick = { showAddForm = false }) {
                            Text("取消")
                        }
                        SettingsFilledPillButton(
                            text = "保存",
                            enabled = newName.trim().isNotEmpty() && newPattern.trim().isNotEmpty(),
                            onClick = {
                                val rule = ChapterSplitRule(
                                    name = newName.trim(),
                                    pattern = newPattern.trim(),
                                    isBuiltin = false,
                                    caseSensitive = false,
                                    multiLine = true
                                )
                                runCatching { rule.compileRegex() }
                                    .onSuccess {
                                        deps.preferences.updateReading { current ->
                                            current.copy(
                                                customChapterSplitRules = current.customChapterSplitRules + rule,
                                                selectedChapterSplitRuleId = rule.id
                                            )
                                        }
                                        newName = ""
                                        newPattern = ""
                                        showAddForm = false
                                        toast.success("已添加")
                                    }
                                    .onFailure { err ->
                                        toast.error(err.message ?: "规则格式无效")
                                    }
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ExternalSearchEngineSheet(
    deps: SettingsDependencies,
    customEngines: List<SearchEngineConfig>,
    selectedEngineId: String,
    displayMode: SearchDisplayMode,
    onDismiss: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val allEngines = remember(customEngines) {
        deps.searchEngineService.allEngines(customEngines)
    }

    var showAddForm by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }
    var newTemplate by remember { mutableStateOf("https://zh.wikipedia.org/wiki/Special:Search?search={query}") }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "外部搜索引擎"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 480.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Box(modifier = Modifier.padding(horizontal = 24.dp, vertical = 4.dp)) {
                LaPlaceSegmentedRow(
                    options = SearchDisplayMode.entries,
                    selected = displayMode,
                    labelOf = { it.displayName },
                    onSelect = { mode ->
                        deps.preferences.updateTranslation { it.copy(searchDisplayMode = mode) }
                    }
                )
            }

            Spacer(modifier = Modifier.height(8.dp))

            allEngines.forEach { engine ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SettingsSheetRadioRow(
                        label = engine.name,
                        selected = engine.id == selectedEngineId,
                        onClick = {
                            deps.preferences.updateTranslation { it.copy(selectedSearchEngineId = engine.id) }
                            onDismiss()
                        },
                        modifier = Modifier.weight(1f)
                    )
                    if (!engine.isBuiltin) {
                        IconButton(
                            onClick = {
                                runCatching {
                                    deps.searchEngineService.deleteCustomEngine(engine.id, customEngines)
                                }.onSuccess { updated ->
                                    deps.preferences.updateTranslation { current ->
                                        val nextSelected = if (current.selectedSearchEngineId == engine.id) {
                                            SearchEngineConfig.builtins.first().id
                                        } else {
                                            current.selectedSearchEngineId
                                        }
                                        current.copy(
                                            customSearchEngines = updated,
                                            selectedSearchEngineId = nextSelected
                                        )
                                    }
                                    toast.info("已删除")
                                }.onFailure { err ->
                                    toast.error(err.message ?: "删除失败")
                                }
                            },
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.DeleteOutline,
                                contentDescription = "删除",
                                tint = tokens.resolveTint(tokens.danger),
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                }
            }

            SettingsSubDivider(horizontalInset = true)

            if (!showAddForm) {
                LaPlaceSheetActionRow(
                    icon = Icons.Rounded.Add,
                    label = "添加引擎",
                    onClick = { showAddForm = true }
                )
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    SettingsOutlinedField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = "名称"
                    )
                    SettingsOutlinedField(
                        value = newTemplate,
                        onValueChange = { newTemplate = it },
                        label = "链接模板",
                        monospace = true
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
                    ) {
                        TextButton(onClick = { showAddForm = false }) {
                            Text("取消")
                        }
                        SettingsFilledPillButton(
                            text = "保存",
                            enabled = newName.trim().isNotEmpty() && newTemplate.trim().isNotEmpty(),
                            onClick = {
                                runCatching {
                                    deps.searchEngineService.addCustomEngine(
                                        name = newName,
                                        urlTemplate = newTemplate,
                                        customEngines = customEngines
                                    )
                                }.onSuccess { (_, updated) ->
                                    deps.preferences.updateTranslation { it.copy(customSearchEngines = updated) }
                                    newName = ""
                                    showAddForm = false
                                    toast.success("已添加")
                                }.onFailure { err ->
                                    toast.error(err.message ?: "添加失败")
                                }
                            }
                        )
                    }
                }
            }
        }
    }
}

// ============================================================================
// 17 网络
// ============================================================================

private val NETWORK_TIMEOUT_OPTIONS = listOf(10, 30, 60)

/**
 * 17 网络：Pixel 风格胶囊主开关「使用代理」+ 代理设置底部面板 + 超时 + 严格证书校验 + 自定义证书面板。
 */
@Composable
internal fun NetworkSecuritySettingsPane(deps: SettingsDependencies) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val network by deps.preferences.network.collectAsState()

    var proxyMode by remember {
        mutableStateOf(
            SettingsRuntimeSync.readProxyMode(network, deps.secretStore).let {
                if (it == SettingsProxyMode.OFF) SettingsProxyMode.HTTP else it
            }
        )
    }
    var proxyUsername by remember { mutableStateOf(SettingsRuntimeSync.readProxyUsername(deps.secretStore)) }
    var proxyPassword by remember { mutableStateOf(SettingsRuntimeSync.readProxyPassword(deps.secretStore)) }
    var strictTls by remember { mutableStateOf(SettingsRuntimeSync.readStrictTls(deps.secretStore)) }
    var timeoutSeconds by remember { mutableIntStateOf(SettingsUiPrefs.getNetworkTimeoutSeconds(context)) }

    var showProxySheet by remember { mutableStateOf(false) }
    var showTimeoutDialog by remember { mutableStateOf(false) }
    var showInsecureTlsConfirm by remember { mutableStateOf(false) }
    var showCertSheet by remember { mutableStateOf(false) }

    fun applyNetworkRuntime(timeoutSec: Int = timeoutSeconds) {
        val cfg = SettingsRuntimeSync.buildNetworkClientConfig(
            network = deps.preferences.network.value,
            storage = deps.storage,
            secretStore = deps.secretStore
        ).copy(connectTimeoutSeconds = timeoutSec.toLong())
        deps.networkClientFactory.updateConfig(cfg)
    }

    val certPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val bytes = readSafUriBytes(context, uri)
            if (bytes == null) {
                toast.error("读取证书失败")
                return@launch
            }
            val parsed = CustomCertificateLoader.parseCertificates(bytes)
            if (parsed.isEmpty()) {
                toast.error("证书格式无效")
                return@launch
            }
            val fileName = resolveUriDisplayName(context, uri)
                ?.replace(Regex("[^\\p{L}\\p{N}._-]"), "_")
                ?.takeIf { it.isNotBlank() }
                ?: "custom_ca_${System.currentTimeMillis()}.pem"
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    deps.storage.ensureDirectoriesExist()
                    val dst = File(deps.storage.certificatesDirectory, fileName)
                    dst.writeBytes(bytes)
                    dst
                }.getOrNull()
            }
            if (saved != null) {
                deps.preferences.updateNetwork { current ->
                    val nextList = if (current.customCACertificateFileNames.contains(saved.name)) {
                        current.customCACertificateFileNames
                    } else {
                        current.customCACertificateFileNames + saved.name
                    }
                    current.copy(
                        customCAEnabled = true,
                        customCACertificateFileNames = nextList
                    )
                }
                applyNetworkRuntime()
                toast.success("已导入证书")
            } else {
                toast.error("保存失败")
            }
        }
    }

    val proxyEnabled = network.proxyEnabled
    val tileShape = RoundedCornerShape(28.dp)
    val tileBg = when {
        tokens.isEInk -> tokens.surfaceCanvas
        proxyEnabled -> tokens.accentContainer
        else -> MaterialTheme.colorScheme.surfaceContainerHigh
    }
    val tileFg = when {
        tokens.isEInk -> tokens.textPrimary
        proxyEnabled -> tokens.onAccentContainer
        else -> tokens.textPrimary
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        // 顶部 Pixel 风格主开关胶囊
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp)
                .heightIn(min = 72.dp)
                .clip(tileShape)
                .background(tileBg)
                .then(
                    if (tokens.isEInk) Modifier.border(1.25.dp, tokens.hairline, tileShape)
                    else Modifier
                )
                .toggleable(
                    value = proxyEnabled,
                    role = Role.Switch,
                    onValueChange = { enabled ->
                        val effectiveMode = if (enabled) {
                            if (proxyMode == SettingsProxyMode.OFF) SettingsProxyMode.HTTP else proxyMode
                        } else {
                            SettingsProxyMode.OFF
                        }
                        SettingsRuntimeSync.writeProxyMode(effectiveMode, deps.secretStore)
                        deps.preferences.updateNetwork { it.copy(proxyEnabled = enabled) }
                        applyNetworkRuntime()
                    }
                )
                .padding(start = 24.dp, end = 16.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "使用代理",
                style = MaterialTheme.typography.titleMedium.copy(fontSize = 18.sp),
                color = tileFg,
                modifier = Modifier.weight(1f)
            )
            Switch(
                checked = proxyEnabled,
                onCheckedChange = null,
                thumbContent = null,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = tokens.onAccent,
                    checkedTrackColor = tokens.accent,
                    checkedBorderColor = tokens.accent,
                    uncheckedThumbColor = if (tokens.isEInk) tokens.textPrimary else MaterialTheme.colorScheme.outline,
                    uncheckedTrackColor = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerHighest,
                    uncheckedBorderColor = if (tokens.isEInk) tokens.hairline else MaterialTheme.colorScheme.outline
                )
            )
        }

        if (proxyEnabled) {
            LaPlaceListRow(
                title = "代理设置",
                subtitle = "${proxyMode.displayName} · ${network.proxyHost.ifBlank { "127.0.0.1" }}",
                onClick = { showProxySheet = true }
            )
        }

        LaPlaceListRow(
            title = "超时",
            subtitle = "$timeoutSeconds 秒",
            onClick = { showTimeoutDialog = true }
        )

        SettingsSubDivider(horizontalInset = true)

        LaPlaceSwitchRow(
            title = "严格证书校验",
            checked = strictTls,
            onCheckedChange = { enabled ->
                if (enabled) {
                    strictTls = true
                    SettingsRuntimeSync.writeStrictTls(true, deps.secretStore)
                    applyNetworkRuntime()
                } else {
                    showInsecureTlsConfirm = true
                }
            }
        )

        LaPlaceListRow(
            title = "自定义证书",
            subtitle = if (network.customCACertificateFileNames.isEmpty()) {
                "未导入"
            } else {
                "${network.customCACertificateFileNames.size} 项"
            },
            onClick = { showCertSheet = true }
        )
    }

    if (showProxySheet) {
        ProxyEditorSheet(
            deps = deps,
            initialMode = proxyMode,
            initialHost = network.proxyHost,
            initialPort = network.proxyPort,
            initialUsername = proxyUsername,
            initialPassword = proxyPassword,
            testUrl = network.proxyTestURL,
            onSave = { mode, host, port, user, pwd ->
                proxyMode = mode
                proxyUsername = user
                proxyPassword = pwd
                SettingsRuntimeSync.writeProxyMode(mode, deps.secretStore)
                SettingsRuntimeSync.writeProxyCredentials(user, pwd, deps.secretStore)
                deps.preferences.updateNetwork {
                    it.copy(
                        proxyEnabled = true,
                        proxyHost = host.trim().ifEmpty { "127.0.0.1" },
                        proxyPort = port
                    )
                }
                applyNetworkRuntime()
                showProxySheet = false
                toast.success("已保存")
            },
            onDismiss = { showProxySheet = false }
        )
    }

    if (showTimeoutDialog) {
        LaPlaceRadioDialog(
            title = "超时",
            options = NETWORK_TIMEOUT_OPTIONS,
            selected = timeoutSeconds,
            labelOf = { "$it 秒" },
            onSelect = { sec ->
                timeoutSeconds = sec
                SettingsUiPrefs.setNetworkTimeoutSeconds(context, sec)
                applyNetworkRuntime(sec)
            },
            onDismiss = { showTimeoutDialog = false }
        )
    }

    if (showInsecureTlsConfirm) {
        LaPlaceConfirmDialog(
            title = "关闭严格证书校验？",
            message = "关闭后将跳过证书校验",
            confirmLabel = "关闭",
            destructive = true,
            onConfirm = {
                strictTls = false
                SettingsRuntimeSync.writeStrictTls(false, deps.secretStore)
                applyNetworkRuntime()
                showInsecureTlsConfirm = false
            },
            onDismiss = { showInsecureTlsConfirm = false }
        )
    }

    if (showCertSheet) {
        var newAllowedHost by remember { mutableStateOf("") }
        LaPlaceModalSheet(
            onDismissRequest = { showCertSheet = false },
            title = "自定义证书"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                LaPlaceSwitchRow(
                    title = "信任自定义证书",
                    checked = network.customCAEnabled,
                    onCheckedChange = { enabled ->
                        deps.preferences.updateNetwork { it.copy(customCAEnabled = enabled) }
                        applyNetworkRuntime()
                    }
                )
                LaPlaceSheetActionRow(
                    icon = Icons.Rounded.Add,
                    label = "导入证书",
                    onClick = { certPickerLauncher.launch(arrayOf("*/*")) }
                )

                if (network.customCACertificateFileNames.isNotEmpty()) {
                    SettingsSubDivider(horizontalInset = true)
                    network.customCACertificateFileNames.forEach { fileName ->
                        LaPlaceListRow(
                            title = fileName,
                            trailing = {
                                IconButton(
                                    onClick = {
                                        runCatching { File(deps.storage.certificatesDirectory, fileName).delete() }
                                        deps.preferences.updateNetwork { current ->
                                            current.copy(
                                                customCACertificateFileNames = current.customCACertificateFileNames - fileName
                                            )
                                        }
                                        applyNetworkRuntime()
                                        toast.info("已移除")
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "删除",
                                        tint = tokens.resolveTint(tokens.danger),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        )
                    }
                }

                SettingsSubDivider(horizontalInset = true)

                if (network.customCAAllowedHosts.isNotEmpty()) {
                    LaPlaceSectionLabel(title = "域名白名单", modifier = Modifier.padding(top = 4.dp))
                    network.customCAAllowedHosts.forEach { host ->
                        LaPlaceListRow(
                            title = host,
                            trailing = {
                                IconButton(
                                    onClick = {
                                        deps.preferences.updateNetwork {
                                            it.copy(customCAAllowedHosts = it.customCAAllowedHosts - host)
                                        }
                                        applyNetworkRuntime()
                                    }
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "移除",
                                        tint = tokens.resolveTint(tokens.danger),
                                        modifier = Modifier.size(20.dp)
                                    )
                                }
                            }
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    SettingsOutlinedField(
                        value = newAllowedHost,
                        onValueChange = { newAllowedHost = it },
                        label = "允许域名",
                        placeholder = "dav.home.local",
                        monospace = true,
                        modifier = Modifier.weight(1f)
                    )
                    SettingsOutlinedPillButton(
                        text = "添加",
                        enabled = newAllowedHost.trim().isNotEmpty(),
                        onClick = {
                            val cleaned = newAllowedHost.trim().lowercase(Locale.ROOT)
                            if (cleaned.isNotEmpty() && !network.customCAAllowedHosts.contains(cleaned)) {
                                deps.preferences.updateNetwork {
                                    it.copy(customCAAllowedHosts = it.customCAAllowedHosts + cleaned)
                                }
                                applyNetworkRuntime()
                                newAllowedHost = ""
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ProxyEditorSheet(
    deps: SettingsDependencies,
    initialMode: SettingsProxyMode,
    initialHost: String,
    initialPort: Int,
    initialUsername: String,
    initialPassword: String,
    testUrl: String,
    onSave: (SettingsProxyMode, String, Int, String, String) -> Unit,
    onDismiss: () -> Unit
) {
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    var mode by remember {
        mutableStateOf(if (initialMode == SettingsProxyMode.SOCKS5) SettingsProxyMode.SOCKS5 else SettingsProxyMode.HTTP)
    }
    var host by remember { mutableStateOf(initialHost.ifBlank { "127.0.0.1" }) }
    var portText by remember { mutableStateOf(initialPort.toString()) }
    var username by remember { mutableStateOf(initialUsername) }
    var password by remember { mutableStateOf(initialPassword) }
    var isTesting by remember { mutableStateOf(false) }

    LaPlaceModalSheet(
        onDismissRequest = onDismiss,
        title = "代理设置"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            LaPlaceSegmentedRow(
                options = listOf(SettingsProxyMode.HTTP, SettingsProxyMode.SOCKS5),
                selected = mode,
                labelOf = { it.displayName },
                onSelect = { mode = it }
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SettingsOutlinedField(
                    value = host,
                    onValueChange = { host = it },
                    label = "主机",
                    monospace = true,
                    modifier = Modifier.weight(2f)
                )
                SettingsOutlinedField(
                    value = portText,
                    onValueChange = { raw -> portText = raw.filter { it.isDigit() }.take(5) },
                    label = "端口",
                    monospace = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
            }

            SettingsOutlinedField(
                value = username,
                onValueChange = { username = it },
                label = "用户名"
            )
            SettingsSecretOutlinedField(
                value = password,
                onValueChange = { password = it },
                label = "密码"
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)
            ) {
                SettingsOutlinedPillButton(
                    text = "测试",
                    loading = isTesting,
                    enabled = host.trim().isNotEmpty(),
                    onClick = {
                        val parsedPort = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: initialPort
                        scope.launch {
                            isTesting = true
                            try {
                                val res = when (mode) {
                                    SettingsProxyMode.HTTP -> ProxyTester.testProxy(
                                        host = host.trim(),
                                        port = parsedPort,
                                        testUrlString = testUrl,
                                        username = username.takeIf { it.isNotBlank() },
                                        password = password.takeIf { it.isNotEmpty() }
                                    )
                                    else -> {
                                        val socksCfg = SettingsRuntimeSync.buildNetworkClientConfig(
                                            network = deps.preferences.network.value.copy(
                                                proxyEnabled = true,
                                                proxyHost = host.trim(),
                                                proxyPort = parsedPort
                                            ),
                                            storage = deps.storage,
                                            secretStore = deps.secretStore
                                        ).copy(proxyType = ProxyProtocolType.SOCKS)
                                        ProxyTester.testConnectivity(
                                            testUrlString = testUrl,
                                            clientFactory = NetworkClientFactory(socksCfg)
                                        )
                                    }
                                }
                                if (res.success) {
                                    toast.success("连接正常 · ${res.latencyMs} ms")
                                } else {
                                    toast.error(res.message)
                                }
                            } catch (e: Throwable) {
                                toast.error(e.message ?: "连接失败")
                            } finally {
                                isTesting = false
                            }
                        }
                    }
                )
                SettingsFilledPillButton(
                    text = "保存",
                    enabled = host.trim().isNotEmpty(),
                    onClick = {
                        val parsedPort = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: initialPort
                        onSave(mode, host, parsedPort, username, password)
                    }
                )
            }
        }
    }
}

// ============================================================================
// 18 诊断 + 独立全屏日志查看器（零嵌套滚动冲突）
// ============================================================================

/**
 * 18 诊断：查看日志 / 导出日志 / 日志级别 / 检查数据库。
 */
@Composable
internal fun DiagnosticsSettingsPane(
    deps: SettingsDependencies,
    onOpenLogs: () -> Unit
) {
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var logLevel by remember { mutableStateOf(SettingsUiPrefs.getDiagnosticsLogLevel(context)) }
    var showLevelDialog by remember { mutableStateOf(false) }
    var isCheckingDb by remember { mutableStateOf(false) }
    var dbStatusSubtitle by remember { mutableStateOf<String?>(null) }

    val exportLogsLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("text/plain")
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val content = withContext(Dispatchers.IO) { deps.logger.exportLogsText() }
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    context.contentResolver.openOutputStream(uri)?.use { out ->
                        out.write(content.toByteArray(StandardCharsets.UTF_8))
                        out.flush()
                    } != null
                }.getOrDefault(false)
            }
            if (ok) toast.success("已导出") else toast.error("导出失败")
        }
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        LaPlaceListRow(
            title = "查看日志",
            trailing = { SettingsChevron() },
            onClick = onOpenLogs
        )
        LaPlaceListRow(
            title = "导出日志",
            onClick = {
                val stamp = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
                exportLogsLauncher.launch("LaPlace_Logs_$stamp.txt")
            }
        )
        LaPlaceListRow(
            title = "日志级别",
            subtitle = logLevel.displayName,
            onClick = { showLevelDialog = true }
        )

        SettingsSubDivider(horizontalInset = true)

        LaPlaceListRow(
            title = "检查数据库",
            subtitle = dbStatusSubtitle,
            enabled = !isCheckingDb,
            onClick = {
                scope.launch {
                    isCheckingDb = true
                    dbStatusSubtitle = "正在检查…"
                    try {
                        val bookCount = withContext(Dispatchers.IO) {
                            deps.databaseHelper.checkpointWal()
                            val dbFile = deps.databaseHelper.databaseFile
                            LaPlaceDatabaseHelper.integrityCheck(dbFile)
                            LaPlaceDatabaseHelper.inspectNonDeletedBookCount(dbFile)
                        }
                        deps.logger.info("数据库检查通过（$bookCount 本）", category = "诊断")
                        dbStatusSubtitle = "正常 · 刚刚"
                        toast.success("数据库正常")
                    } catch (e: Throwable) {
                        val err = e.message ?: "检查失败"
                        deps.logger.error(err, category = "诊断")
                        dbStatusSubtitle = "异常"
                        toast.error(err)
                    } finally {
                        isCheckingDb = false
                    }
                }
            }
        )
    }

    if (showLevelDialog) {
        LaPlaceRadioDialog(
            title = "日志级别",
            options = LogLevel.entries,
            selected = logLevel,
            labelOf = { it.displayName },
            onSelect = { level ->
                logLevel = level
                SettingsUiPrefs.setDiagnosticsLogLevel(context, level)
            },
            onDismiss = { showLevelDialog = false }
        )
    }
}

private enum class LogFilterChipOption(val label: String, val matchLevel: LogLevel?) {
    ALL("全部", null),
    INFO("信息", LogLevel.INFO),
    WARNING("警告", LogLevel.WARNING),
    ERROR("错误", LogLevel.ERROR)
}

/**
 * 独立全屏日志查看器：单层 LazyColumn，无任何嵌套滚动冲突，含级别筛选胶囊与复制/清空操作。
 */
@Composable
internal fun DiagnosticsLogsView(
    deps: SettingsDependencies,
    onBack: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val clipboard = LocalClipboardManager.current

    val allEntries by deps.logger.entries.collectAsState()
    var filter by remember { mutableStateOf(LogFilterChipOption.ALL) }

    val visibleEntries = remember(allEntries, filter) {
        val target = filter.matchLevel
        val filtered = if (target == null) {
            allEntries
        } else {
            allEntries.filter { it.level == target }
        }
        filtered.asReversed()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(tokens.surfaceCanvas)
            .statusBarsPadding()
    ) {
        // 标准二级页顶栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(64.dp)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = tokens.textPrimary
                )
            }
            Text(
                text = "日志",
                style = MaterialTheme.typography.titleLarge,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = 4.dp)
            )
            IconButton(
                enabled = visibleEntries.isNotEmpty(),
                onClick = {
                    val text = visibleEntries.joinToString("\n") { it.formattedLine }
                    clipboard.setText(AnnotatedString(text))
                    toast.success("已复制")
                }
            ) {
                Icon(
                    imageVector = Icons.Rounded.Share,
                    contentDescription = "复制日志",
                    tint = if (visibleEntries.isNotEmpty()) tokens.textPrimary else tokens.textTertiary
                )
            }
            IconButton(
                enabled = allEntries.isNotEmpty(),
                onClick = {
                    deps.logger.clearLogs()
                    toast.info("已清空")
                }
            ) {
                Icon(
                    imageVector = Icons.Rounded.DeleteOutline,
                    contentDescription = "清空日志",
                    tint = if (allEntries.isNotEmpty()) tokens.textPrimary else tokens.textTertiary
                )
            }
        }

        // 级别筛选胶囊
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LogFilterChipOption.entries.forEach { opt ->
                LaPlaceFilterChip(
                    label = opt.label,
                    selected = filter == opt,
                    onClick = { filter = opt }
                )
            }
        }

        if (visibleEntries.isEmpty()) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentAlignment = Alignment.Center
            ) {
                LaPlaceEmptyState(
                    icon = Icons.Rounded.BugReport,
                    title = "暂无日志"
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp)
            ) {
                items(visibleEntries, key = { it.id }) { entry ->
                    MonospaceLogRow(entry = entry)
                }
            }
        }
    }
}

@Composable
private fun MonospaceLogRow(entry: LogEntry) {
    val tokens = LocalLaPlaceTokens.current
    val timeText = remember(entry.timestamp) {
        val dt = Instant.ofEpochMilli(entry.timestamp).atZone(ZoneId.systemDefault())
        String.format(Locale.US, "%02d:%02d:%02d", dt.hour, dt.minute, dt.second)
    }
    val (levelCode, levelColor) = when (entry.level) {
        LogLevel.DEBUG -> "D" to tokens.textTertiary
        LogLevel.INFO -> "I" to tokens.textSecondary
        LogLevel.WARNING -> "W" to tokens.resolveTint(tokens.warning)
        LogLevel.ERROR -> "E" to tokens.resolveTint(tokens.danger)
    }

    val monoStyle = MaterialTheme.typography.bodySmall.copy(
        fontFamily = FontFamily.Monospace,
        fontSize = 12.5.sp,
        lineHeight = 20.sp
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.Top
    ) {
        Text(
            text = timeText,
            style = monoStyle.tabular(),
            color = if (tokens.isEInk) tokens.textPrimary else tokens.textTertiary
        )
        Text(
            text = levelCode,
            style = monoStyle.copy(fontWeight = FontWeight.Bold),
            color = if (tokens.isEInk) tokens.textPrimary else levelColor
        )
        Text(
            text = entry.category,
            style = monoStyle,
            color = if (tokens.isEInk) tokens.textPrimary else tokens.textSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(52.dp)
        )
        Text(
            text = entry.message,
            style = monoStyle.copy(
                fontWeight = if (tokens.isEInk && entry.level == LogLevel.ERROR) FontWeight.Bold else FontWeight.Normal
            ),
            color = tokens.textPrimary,
            modifier = Modifier.weight(1f)
        )
    }
}

// ============================================================================
// 19 关于
// ============================================================================

/**
 * 19 关于：居中应用图标 + 名称与版本号 + 4 条极简列表行。
 */
@Composable
internal fun AboutSettingsPane() {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val clipboard = LocalClipboardManager.current

    var showLicenseSheet by remember { mutableStateOf(false) }
    var showPrivacySheet by remember { mutableStateOf(false) }
    var showFeedbackSheet by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        // 居中应用标识区（使用 LDS 3.0 统一六瓣玫瑰品牌徽章）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 32.dp, bottom = 28.dp, start = 24.dp, end = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            LaPlaceEmblem(
                size = 88.dp,
                style = LaPlaceEmblemStyle.BRAND,
                tint = tokens.accent,
                showContainer = true
            )
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = "LaPlace Reader",
                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Medium),
                color = tokens.textPrimary
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = "版本 ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.bodyMedium.tabular(),
                color = tokens.textSecondary
            )
        }

        LaPlaceListRow(
            title = "检查更新",
            onClick = { toast.info("已是最新版本") }
        )
        LaPlaceListRow(
            title = "开源许可",
            trailing = { SettingsChevron() },
            onClick = { showLicenseSheet = true }
        )
        LaPlaceListRow(
            title = "隐私政策",
            trailing = { SettingsChevron() },
            onClick = { showPrivacySheet = true }
        )
        LaPlaceListRow(
            title = "反馈",
            trailing = { SettingsChevron() },
            onClick = { showFeedbackSheet = true }
        )
    }

    if (showLicenseSheet) {
        val licenses = remember {
            listOf(
                "Kotlin" to "Apache 2.0",
                "Jetpack Compose" to "Apache 2.0",
                "Material Components" to "Apache 2.0",
                "OkHttp" to "Apache 2.0",
                "Kotlinx Serialization" to "Apache 2.0"
            )
        }
        LaPlaceModalSheet(
            onDismissRequest = { showLicenseSheet = false },
            title = "开源许可"
        ) {
            licenses.forEach { (lib, license) ->
                LaPlaceListRow(title = lib, subtitle = license)
            }
        }
    }

    if (showPrivacySheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showPrivacySheet = false },
            title = "隐私政策"
        ) {
            Text(
                text = "您的书籍、笔记与阅读记录默认仅保存在本地设备中。只有当您主动启用同步、翻译、语音或 AI 服务时，数据才会发送至您自行配置的服务端。",
                style = MaterialTheme.typography.bodyMedium,
                color = tokens.textSecondary,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp)
            )
        }
    }

    if (showFeedbackSheet) {
        val deviceSummary = "LaPlace Reader ${BuildConfig.VERSION_NAME} · Android ${Build.VERSION.RELEASE}"
        LaPlaceModalSheet(
            onDismissRequest = { showFeedbackSheet = false },
            title = "反馈"
        ) {
            LaPlaceListRow(
                title = "环境信息",
                subtitle = deviceSummary
            )
            LaPlaceSheetActionRow(
                icon = Icons.Rounded.ContentCopy,
                label = "复制信息",
                onClick = {
                    clipboard.setText(AnnotatedString(deviceSummary))
                    showFeedbackSheet = false
                    toast.success("已复制")
                }
            )
        }
    }
}
