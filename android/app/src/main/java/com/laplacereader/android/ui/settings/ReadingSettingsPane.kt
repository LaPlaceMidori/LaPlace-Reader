package com.laplacereader.android.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.laplacereader.android.designsystem.LaPlaceConfirmDialog
import com.laplacereader.android.designsystem.LaPlaceIconSlider
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlaceRadioDialog
import com.laplacereader.android.designsystem.LaPlaceSectionLabel
import com.laplacereader.android.designsystem.LaPlaceSheetActionRow
import com.laplacereader.android.designsystem.LaPlaceSwitchRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.ui.reader.ReaderFontResolver
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.ChineseConversionMode
import com.laplacereader.core.model.ColumnMode
import com.laplacereader.core.model.PageTurnStyle
import com.laplacereader.core.model.ReadingInfoConfig
import com.laplacereader.core.model.ReadingInfoSlot
import com.laplacereader.core.model.WritingMode
import kotlinx.coroutines.launch

private enum class LineHeightPreset(val label: String, val value: Double) {
    COMPACT("紧凑", 1.40),
    STANDARD("标准", 1.68),
    RELAXED("宽松", 2.00);

    companion object {
        fun fromValue(lineHeight: Double): LineHeightPreset = when {
            lineHeight < 1.54 -> COMPACT
            lineHeight > 1.84 -> RELAXED
            else -> STANDARD
        }
    }
}

private enum class MarginPreset(
    val label: String,
    val horizontal: Double,
    val vertical: Double
) {
    NARROW("窄", 16.0, 16.0),
    STANDARD("标准", 24.0, 20.0),
    WIDE("宽", 40.0, 28.0);

    companion object {
        fun fromHorizontal(marginH: Double): MarginPreset = when {
            marginH < 20.0 -> NARROW
            marginH > 32.0 -> WIDE
            else -> STANDARD
        }
    }
}

private enum class ReadingSlotPosition(val title: String) {
    HEADER_LEFT("页眉左侧"),
    HEADER_CENTER("页眉居中"),
    HEADER_RIGHT("页眉右侧"),
    FOOTER_LEFT("页脚左侧"),
    FOOTER_CENTER("页脚居中"),
    FOOTER_RIGHT("页脚右侧")
}

/**
 * 10 阅读：排版、翻页与操作设置（原生 Pixel 风格无刻度图标滑块 + 单选弹窗）。
 */
@Composable
internal fun ReadingSettingsPane(deps: SettingsDependencies) {
    val tokens = LocalLaPlaceTokens.current
    val toast = LocalToastController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    val reading by deps.preferences.reading.collectAsState()
    val style = reading.bookStyle
    val readingInfo = reading.readingInfo

    var fontRefreshTick by remember { mutableIntStateOf(0) }
    var showFontSheet by remember { mutableStateOf(false) }
    var showLineHeightDialog by remember { mutableStateOf(false) }
    var showMarginDialog by remember { mutableStateOf(false) }
    var showPageTurnDialog by remember { mutableStateOf(false) }
    var showColumnDialog by remember { mutableStateOf(false) }
    var showWritingModeDialog by remember { mutableStateOf(false) }
    var showConversionDialog by remember { mutableStateOf(false) }
    var showHeaderFooterSheet by remember { mutableStateOf(false) }
    var activeSlotPicker by remember { mutableStateOf<ReadingSlotPosition?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }

    val availableFonts = remember(deps.storage, fontRefreshTick) {
        ReaderFontResolver.availableFonts(deps.storage, emptyList())
    }

    val currentFontName = remember(availableFonts, style.fontFamily) {
        availableFonts.firstOrNull {
            it.id.equals(style.fontFamily, ignoreCase = true)
        }?.displayName ?: ReaderFontResolver.fontDisplayName(style.fontFamily)
    }

    val fontPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val imported = copySafUriToDirectory(
                context = context,
                uri = uri,
                destDir = deps.storage.fontsDirectory,
                defaultExtension = "ttf"
            )
            if (imported != null) {
                ReaderFontResolver.clearCache()
                fontRefreshTick++
                deps.preferences.updateBookStyle { it.copy(fontFamily = imported.nameWithoutExtension) }
                showFontSheet = false
                toast.success("已导入字体")
            } else {
                toast.error("导入失败")
            }
        }
    }

    val currentLinePreset = LineHeightPreset.fromValue(style.lineHeight)
    val currentMarginPreset = MarginPreset.fromHorizontal(style.marginHorizontal)

    Column(modifier = Modifier.fillMaxWidth()) {
        // 1. 排版
        LaPlaceSectionLabel(
            title = "排版",
            modifier = Modifier.padding(top = 0.dp)
        )
        LaPlaceListRow(
            title = "默认字体",
            subtitle = currentFontName,
            onClick = { showFontSheet = true }
        )

        // 字号无刻度图标滑块（无数字杂乱展示）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            Text(
                text = "字号",
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.textPrimary
            )
            LaPlaceIconSlider(
                value = style.fontSize.toFloat(),
                valueRange = 12f..36f,
                step = 1f,
                leadingIcon = Icons.Rounded.TextFields,
                trailingIcon = Icons.Rounded.TextFields,
                onValueChange = { next ->
                    deps.preferences.updateBookStyle { it.copy(fontSize = next.toDouble()) }
                }
            )
        }

        LaPlaceListRow(
            title = "行距",
            subtitle = currentLinePreset.label,
            onClick = { showLineHeightDialog = true }
        )
        LaPlaceListRow(
            title = "页边距",
            subtitle = currentMarginPreset.label,
            onClick = { showMarginDialog = true }
        )

        // 2. 翻页
        LaPlaceSectionLabel(title = "翻页")
        LaPlaceListRow(
            title = "翻页方式",
            subtitle = pageTurnShortLabel(style.pageTurnStyle),
            onClick = { showPageTurnDialog = true }
        )
        LaPlaceListRow(
            title = "分栏模式",
            subtitle = style.columnMode.displayName,
            onClick = { showColumnDialog = true }
        )
        LaPlaceListRow(
            title = "屏幕方向",
            subtitle = writingModeShortLabel(style.writingMode),
            onClick = { showWritingModeDialog = true }
        )
        LaPlaceSwitchRow(
            title = "音量键翻页",
            checked = reading.volumeKeyTurnPage,
            onCheckedChange = { checked ->
                deps.preferences.updateReading { it.copy(volumeKeyTurnPage = checked) }
            }
        )

        // 3. 操作
        LaPlaceSectionLabel(title = "操作")
        LaPlaceSwitchRow(
            title = "保持常亮",
            checked = reading.keepScreenAwakeMinutes > 0,
            onCheckedChange = { enabled ->
                deps.preferences.updateReading {
                    it.copy(keepScreenAwakeMinutes = if (enabled) 15 else 0)
                }
            }
        )
        LaPlaceSwitchRow(
            title = "划选高亮",
            checked = reading.autoMarkSelection,
            onCheckedChange = { checked ->
                deps.preferences.updateReading { it.copy(autoMarkSelection = checked) }
            }
        )
        LaPlaceListRow(
            title = "简繁转换",
            subtitle = style.chineseConversion.displayName,
            onClick = { showConversionDialog = true }
        )
        LaPlaceListRow(
            title = "页眉页脚",
            subtitle = headerFooterSummary(readingInfo),
            onClick = { showHeaderFooterSheet = true }
        )

        SettingsSubDivider()

        LaPlaceListRow(
            title = "恢复默认",
            destructive = true,
            onClick = { showResetConfirm = true }
        )
    }

    // 字体选择面板（含 SAF 导入字体）
    if (showFontSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showFontSheet = false },
            title = "默认字体"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                availableFonts.forEach { fontOpt ->
                    SettingsSheetRadioRow(
                        label = fontOpt.displayName,
                        selected = fontOpt.id.equals(style.fontFamily, ignoreCase = true),
                        onClick = {
                            deps.preferences.updateBookStyle { it.copy(fontFamily = fontOpt.id) }
                            showFontSheet = false
                        }
                    )
                }
            }
            SettingsSubDivider(horizontalInset = true)
            LaPlaceSheetActionRow(
                icon = Icons.Rounded.Add,
                label = "导入字体",
                onClick = { fontPickerLauncher.launch(arrayOf("*/*")) }
            )
        }
    }

    if (showLineHeightDialog) {
        LaPlaceRadioDialog(
            title = "行距",
            options = LineHeightPreset.entries,
            selected = currentLinePreset,
            labelOf = { it.label },
            onSelect = { preset ->
                deps.preferences.updateBookStyle { it.copy(lineHeight = preset.value) }
            },
            onDismiss = { showLineHeightDialog = false }
        )
    }

    if (showMarginDialog) {
        LaPlaceRadioDialog(
            title = "页边距",
            options = MarginPreset.entries,
            selected = currentMarginPreset,
            labelOf = { it.label },
            onSelect = { preset ->
                deps.preferences.updateBookStyle {
                    it.copy(
                        marginHorizontal = preset.horizontal,
                        marginVertical = preset.vertical
                    )
                }
            },
            onDismiss = { showMarginDialog = false }
        )
    }

    if (showPageTurnDialog) {
        LaPlaceRadioDialog(
            title = "翻页方式",
            options = PageTurnStyle.entries,
            selected = style.pageTurnStyle,
            labelOf = { pageTurnShortLabel(it) },
            onSelect = { turn ->
                deps.preferences.updateBookStyle { it.copy(pageTurnStyle = turn) }
            },
            onDismiss = { showPageTurnDialog = false }
        )
    }

    if (showColumnDialog) {
        LaPlaceRadioDialog(
            title = "分栏模式",
            options = ColumnMode.entries,
            selected = style.columnMode,
            labelOf = { it.displayName },
            onSelect = { mode ->
                deps.preferences.updateBookStyle { it.copy(columnMode = mode) }
            },
            onDismiss = { showColumnDialog = false }
        )
    }

    if (showWritingModeDialog) {
        LaPlaceRadioDialog(
            title = "屏幕方向",
            options = WritingMode.entries,
            selected = style.writingMode,
            labelOf = { writingModeShortLabel(it) },
            onSelect = { mode ->
                deps.preferences.updateBookStyle { it.copy(writingMode = mode) }
            },
            onDismiss = { showWritingModeDialog = false }
        )
    }

    if (showConversionDialog) {
        LaPlaceRadioDialog(
            title = "简繁转换",
            options = ChineseConversionMode.entries,
            selected = style.chineseConversion,
            labelOf = { it.displayName },
            onSelect = { mode ->
                deps.preferences.updateBookStyle { it.copy(chineseConversion = mode) }
            },
            onDismiss = { showConversionDialog = false }
        )
    }

    if (showHeaderFooterSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showHeaderFooterSheet = false },
            title = "页眉页脚"
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                LaPlaceListRow(
                    title = "页眉左侧",
                    subtitle = readingInfo.headerLeft.displayName,
                    onClick = { activeSlotPicker = ReadingSlotPosition.HEADER_LEFT }
                )
                LaPlaceListRow(
                    title = "页眉居中",
                    subtitle = readingInfo.headerCenter.displayName,
                    onClick = { activeSlotPicker = ReadingSlotPosition.HEADER_CENTER }
                )
                LaPlaceListRow(
                    title = "页眉右侧",
                    subtitle = readingInfo.headerRight.displayName,
                    onClick = { activeSlotPicker = ReadingSlotPosition.HEADER_RIGHT }
                )
                SettingsSubDivider(horizontalInset = true)
                LaPlaceListRow(
                    title = "页脚左侧",
                    subtitle = readingInfo.footerLeft.displayName,
                    onClick = { activeSlotPicker = ReadingSlotPosition.FOOTER_LEFT }
                )
                LaPlaceListRow(
                    title = "页脚居中",
                    subtitle = readingInfo.footerCenter.displayName,
                    onClick = { activeSlotPicker = ReadingSlotPosition.FOOTER_CENTER }
                )
                LaPlaceListRow(
                    title = "页脚右侧",
                    subtitle = readingInfo.footerRight.displayName,
                    onClick = { activeSlotPicker = ReadingSlotPosition.FOOTER_RIGHT }
                )
            }
        }
    }

    val editingSlot = activeSlotPicker
    if (editingSlot != null) {
        val currentSlot = when (editingSlot) {
            ReadingSlotPosition.HEADER_LEFT -> readingInfo.headerLeft
            ReadingSlotPosition.HEADER_CENTER -> readingInfo.headerCenter
            ReadingSlotPosition.HEADER_RIGHT -> readingInfo.headerRight
            ReadingSlotPosition.FOOTER_LEFT -> readingInfo.footerLeft
            ReadingSlotPosition.FOOTER_CENTER -> readingInfo.footerCenter
            ReadingSlotPosition.FOOTER_RIGHT -> readingInfo.footerRight
        }
        LaPlaceRadioDialog(
            title = editingSlot.title,
            options = ReadingInfoSlot.entries,
            selected = currentSlot,
            labelOf = { it.displayName },
            onSelect = { slot ->
                deps.preferences.updateReadingInfo { info ->
                    when (editingSlot) {
                        ReadingSlotPosition.HEADER_LEFT -> info.copy(headerLeft = slot)
                        ReadingSlotPosition.HEADER_CENTER -> info.copy(headerCenter = slot)
                        ReadingSlotPosition.HEADER_RIGHT -> info.copy(headerRight = slot)
                        ReadingSlotPosition.FOOTER_LEFT -> info.copy(footerLeft = slot)
                        ReadingSlotPosition.FOOTER_CENTER -> info.copy(footerCenter = slot)
                        ReadingSlotPosition.FOOTER_RIGHT -> info.copy(footerRight = slot)
                    }
                }
            },
            onDismiss = { activeSlotPicker = null }
        )
    }

    if (showResetConfirm) {
        LaPlaceConfirmDialog(
            title = "恢复默认排版？",
            confirmLabel = "恢复",
            destructive = true,
            onConfirm = {
                deps.preferences.updateReading {
                    it.copy(
                        bookStyle = BookStyle(),
                        readingInfo = ReadingInfoConfig()
                    )
                }
                showResetConfirm = false
                toast.info("已恢复默认")
            },
            onDismiss = { showResetConfirm = false }
        )
    }
}

private fun pageTurnShortLabel(style: PageTurnStyle): String = when (style) {
    PageTurnStyle.SLIDE -> "平移"
    PageTurnStyle.NONE -> "无动画"
    PageTurnStyle.SCROLL -> "上下滚动"
}

private fun writingModeShortLabel(mode: WritingMode): String = when (mode) {
    WritingMode.AUTO -> "自动"
    WritingMode.HORIZONTAL -> "横排"
    WritingMode.VERTICAL_RL -> "竖排"
}

private fun headerFooterSummary(info: ReadingInfoConfig): String {
    val activeCount = listOf(
        info.headerLeft,
        info.headerCenter,
        info.headerRight,
        info.footerLeft,
        info.footerCenter,
        info.footerRight
    ).count { it != ReadingInfoSlot.NONE }
    return if (activeCount == 0) "已隐藏" else "显示 $activeCount 项"
}
