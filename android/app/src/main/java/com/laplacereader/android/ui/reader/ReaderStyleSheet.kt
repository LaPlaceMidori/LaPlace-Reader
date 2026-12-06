package com.laplacereader.android.ui.reader

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.BlurOff
import androidx.compose.material.icons.rounded.BlurOn
import androidx.compose.material.icons.rounded.BrightnessAuto
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.LightMode
import androidx.compose.material.icons.rounded.Opacity
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.laplacereader.android.designsystem.LaPlaceConfirmDialog
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceIconSlider
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlacePalettes
import com.laplacereader.android.designsystem.LaPlaceRadioDialog
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LaPlaceSectionLabel
import com.laplacereader.android.designsystem.LaPlaceSegmentedRow
import com.laplacereader.android.designsystem.LaPlaceSpacing
import com.laplacereader.android.designsystem.LaPlaceSwitchRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.android.designsystem.LocalToastController
import com.laplacereader.android.ui.common.normalizeHexColor
import com.laplacereader.android.ui.common.parseHexColor
import com.laplacereader.core.config.AppStoragePaths
import com.laplacereader.core.model.BackgroundImageFit
import com.laplacereader.core.model.BookFormat
import com.laplacereader.core.model.BookStyle
import com.laplacereader.core.model.ChineseConversionMode
import com.laplacereader.core.model.CodeHighlightTheme
import com.laplacereader.core.model.ColumnMode
import com.laplacereader.core.model.PageTurnStyle
import com.laplacereader.core.model.ReadTheme
import com.laplacereader.core.model.ReadingInfoConfig
import com.laplacereader.core.model.ReadingInfoSlot
import com.laplacereader.core.model.TextAlignmentOption
import com.laplacereader.core.model.WritingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.abs

private enum class StyleDialogKind {
    PARAGRAPH_SPACING,
    LETTER_SPACING,
    INDENT,
    FONT_WEIGHT,
    TEXT_ALIGNMENT,
    WRITING_MODE,
    CHINESE_CONVERSION,
    ALL_FONTS,
    PAGE_TURN,
    COLUMN_MODE,
    MARGIN_H,
    MARGIN_V,
    BG_FIT,
    CODE_THEME,
    HEADER_LEFT,
    HEADER_CENTER,
    HEADER_RIGHT,
    FOOTER_LEFT,
    FOOTER_CENTER,
    FOOTER_RIGHT
}

private enum class LineSpacingPreset(val value: Double, val label: String) {
    TIGHT(1.55, "紧凑"),
    NORMAL(1.85, "标准"),
    WIDE(2.15, "宽松")
}

private data class QuickFontPreset(
    val id: String,
    val label: String,
    val previewFamily: FontFamily
)

private val QUICK_FONT_PRESETS = listOf(
    QuickFontPreset("Serif", "宋体", FontFamily.Serif),
    QuickFontPreset("SansSerif", "黑体", FontFamily.SansSerif),
    QuickFontPreset("Kaiti", "楷体", FontFamily.Serif)
)

/**
 * Half-height live Reader Style Sheet matching `03-reader.html` (`state=style`).
 *
 * Uses a transparent scrim so the live book page remains 100% unobstructed above the sheet as
 * typography, line height, paper theme, font, and brightness update in real time.
 * Tapping `更多设置` reveals a secondary view inside the sheet exposing all advanced controls.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderStyleSheet(
    style: BookStyle,
    activeTheme: ReadTheme,
    themes: List<ReadTheme>,
    readingInfo: ReadingInfoConfig,
    bookFormat: BookFormat,
    eInkMode: Boolean,
    oledTrueDark: Boolean,
    brightnessValue: Float,
    followSystemBrightness: Boolean,
    onBrightnessChanged: (Float) -> Unit,
    onToggleSystemBrightness: () -> Unit,
    pdfDisplayMode: PdfDisplayMode,
    pdfDarkInvert: Boolean,
    onPdfDisplayModeChanged: (PdfDisplayMode) -> Unit,
    onPdfDarkInvertChanged: (Boolean) -> Unit,
    comicSpreadMode: ComicSpreadMode,
    comicMangaRtl: Boolean,
    onComicSpreadModeChanged: (ComicSpreadMode) -> Unit,
    onComicMangaRtlChanged: (Boolean) -> Unit,
    storagePaths: AppStoragePaths?,
    embeddedFonts: List<File>,
    onStyleChanged: (BookStyle) -> Unit,
    onSelectTheme: (ReadTheme) -> Unit,
    onCreateTheme: (ReadTheme) -> Unit,
    onUpdateTheme: (ReadTheme) -> Unit,
    onDeleteTheme: (ReadTheme) -> Unit,
    onReadingInfoChanged: (ReadingInfoConfig) -> Unit,
    onResetDefaults: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val tokens = LocalLaPlaceTokens.current
    val context = LocalContext.current
    val toast = LocalToastController.current
    val scope = rememberCoroutineScope()

    var showMoreSettings by remember { mutableStateOf(false) }
    var showThemeEditor by remember { mutableStateOf(false) }
    var activeDialog by remember { mutableStateOf<StyleDialogKind?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var assetRefreshTick by remember { mutableIntStateOf(0) }

    // Custom theme editor draft state
    var editingThemeId by remember { mutableStateOf<Long?>(null) }
    var draftName by remember { mutableStateOf("自定义") }
    var draftBgHex by remember { mutableStateOf("F8F5EE") }
    var draftTextHex by remember { mutableStateOf("2B2926") }
    var draftAccentHex by remember { mutableStateOf(LaPlacePalettes.DEFAULT_ACCENT_HEX) }
    var draftIsDark by remember { mutableStateOf(false) }

    val fontPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || storagePaths == null) return@rememberLauncherForActivityResult
        scope.launch {
            val imported = copyUriToDirectory(
                context = context,
                uri = uri,
                destDir = storagePaths.fontsDirectory,
                defaultExtension = "ttf"
            )
            if (imported != null) {
                ReaderFontResolver.clearCache()
                assetRefreshTick++
                onStyleChanged(style.copy(fontFamily = imported.nameWithoutExtension))
                toast.success("已导入字体")
            } else {
                toast.error("导入失败")
            }
        }
    }

    val bgImagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null || storagePaths == null) return@rememberLauncherForActivityResult
        scope.launch {
            val imported = copyUriToDirectory(
                context = context,
                uri = uri,
                destDir = storagePaths.backgroundsDirectory,
                defaultExtension = "jpg"
            )
            if (imported != null) {
                assetRefreshTick++
                onStyleChanged(style.copy(bgimgPath = imported.absolutePath))
                toast.success("已应用背景")
            } else {
                toast.error("导入失败")
            }
        }
    }

    val displayThemes = remember(themes) {
        if (themes.isEmpty()) ReadTheme.defaultThemes else themes
    }
    val fontOptions = remember(storagePaths, embeddedFonts, assetRefreshTick) {
        ReaderFontResolver.availableFonts(storagePaths, embeddedFonts)
    }
    val customBackgrounds = remember(storagePaths, assetRefreshTick) {
        storagePaths?.listCustomBackgrounds().orEmpty()
    }

    val sheetShape = RoundedCornerShape(topStart = LaPlaceRadius.Sheet, topEnd = LaPlaceRadius.Sheet)
    val sheetBg = if (tokens.isEInk) {
        tokens.surfaceCanvas
    } else {
        MaterialTheme.colorScheme.surfaceContainerLow
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        modifier = if (tokens.isEInk) {
            Modifier.border(1.25.dp, tokens.hairline, sheetShape)
        } else {
            Modifier
        },
        shape = sheetShape,
        containerColor = sheetBg,
        contentColor = tokens.textPrimary,
        tonalElevation = 0.dp,
        scrimColor = Color.Transparent,
        dragHandle = {
            BottomSheetDefaults.DragHandle(
                color = if (tokens.isEInk) tokens.textPrimary else tokens.textSecondary.copy(alpha = 0.40f)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = 16.dp)
        ) {
            when {
                showThemeEditor -> {
                    ThemeEditorSubView(
                        isEditingExisting = editingThemeId != null,
                        canDelete = editingThemeId != null && displayThemes.size > 1,
                        draftName = draftName,
                        draftBgHex = draftBgHex,
                        draftTextHex = draftTextHex,
                        draftIsDark = draftIsDark,
                        onNameChange = { draftName = it },
                        onBgHexChange = { next ->
                            draftBgHex = next
                            val parsed = parseHexColor(next, Color.White)
                            val lum = 0.2126f * parsed.red + 0.7152f * parsed.green + 0.0722f * parsed.blue
                            draftIsDark = lum < 0.42f
                        },
                        onTextHexChange = { draftTextHex = it },
                        onIsDarkChange = { draftIsDark = it },
                        onBack = { showThemeEditor = false },
                        onSave = {
                            val cleanedName = draftName.trim().ifEmpty { "自定义" }
                            val built = ReadTheme(
                                id = editingThemeId ?: 0L,
                                name = cleanedName,
                                backgroundColorHex = normalizeHexColor(draftBgHex, "F8F5EE"),
                                textColorHex = normalizeHexColor(draftTextHex, "2B2926"),
                                accentColorHex = normalizeHexColor(draftAccentHex, LaPlacePalettes.DEFAULT_ACCENT_HEX),
                                backgroundImagePath = "",
                                isDark = draftIsDark
                            )
                            if (editingThemeId == null) {
                                onCreateTheme(built)
                                toast.success("已新建主题")
                            } else {
                                onUpdateTheme(built)
                                toast.success("已更新主题")
                            }
                            showThemeEditor = false
                        },
                        onDelete = {
                            val target = displayThemes.firstOrNull { it.id == editingThemeId }
                            if (target != null) {
                                onDeleteTheme(target)
                                toast.info("已删除主题")
                            }
                            showThemeEditor = false
                        }
                    )
                }

                showMoreSettings -> {
                    MoreStyleSettingsSubView(
                        style = style,
                        activeTheme = activeTheme,
                        readingInfo = readingInfo,
                        eInkMode = eInkMode,
                        oledTrueDark = oledTrueDark,
                        customBackgrounds = customBackgrounds,
                        onBack = { showMoreSettings = false },
                        onOpenDialog = { activeDialog = it },
                        onStyleChanged = onStyleChanged,
                        onImportFontClick = { fontPickerLauncher.launch(arrayOf("*/*")) },
                        onImportBackgroundClick = { bgImagePickerLauncher.launch(arrayOf("image/*")) },
                        onEditActiveTheme = {
                            editingThemeId = activeTheme.id
                            draftName = activeTheme.name
                            draftBgHex = activeTheme.cleanBackgroundColorHex
                            draftTextHex = activeTheme.cleanTextColorHex
                            draftAccentHex = activeTheme.cleanAccentColorHex
                            draftIsDark = activeTheme.isDark
                            showThemeEditor = true
                        },
                        onCreateTheme = {
                            editingThemeId = null
                            draftName = "自定义"
                            draftBgHex = activeTheme.cleanBackgroundColorHex
                            draftTextHex = activeTheme.cleanTextColorHex
                            draftAccentHex = activeTheme.cleanAccentColorHex
                            draftIsDark = activeTheme.isDark
                            showThemeEditor = true
                        },
                        onRequestReset = { showResetConfirm = true }
                    )
                }

                else -> {
                    PrimaryLiveStyleContent(
                        style = style,
                        activeTheme = activeTheme,
                        themes = displayThemes,
                        bookFormat = bookFormat,
                        eInkMode = eInkMode,
                        brightnessValue = brightnessValue,
                        followSystemBrightness = followSystemBrightness,
                        onBrightnessChanged = onBrightnessChanged,
                        onToggleSystemBrightness = onToggleSystemBrightness,
                        pdfDisplayMode = pdfDisplayMode,
                        pdfDarkInvert = pdfDarkInvert,
                        onPdfDisplayModeChanged = onPdfDisplayModeChanged,
                        onPdfDarkInvertChanged = onPdfDarkInvertChanged,
                        comicSpreadMode = comicSpreadMode,
                        comicMangaRtl = comicMangaRtl,
                        onComicSpreadModeChanged = onComicSpreadModeChanged,
                        onComicMangaRtlChanged = onComicMangaRtlChanged,
                        onStyleChanged = onStyleChanged,
                        onSelectTheme = onSelectTheme,
                        onOpenMoreSettings = { showMoreSettings = true }
                    )
                }
            }
        }
    }

    // Native Material 3 Radio Dialogs for secondary settings
    when (activeDialog) {
        StyleDialogKind.PARAGRAPH_SPACING -> {
            val options = listOf(4.0 to "紧凑", 8.0 to "标准", 16.0 to "宽松", 24.0 to "特宽")
            val current = options.minByOrNull { abs(it.first - style.paragraphSpacing) } ?: options[1]
            LaPlaceRadioDialog(
                title = "段间距",
                options = options,
                selected = current,
                labelOf = { it.second },
                onSelect = { onStyleChanged(style.copy(paragraphSpacing = it.first)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.LETTER_SPACING -> {
            val options = listOf(-0.2 to "紧凑", 0.0 to "标准", 0.8 to "宽松", 1.8 to "特宽")
            val current = options.minByOrNull { abs(it.first - style.letterSpacing) } ?: options[1]
            LaPlaceRadioDialog(
                title = "字间距",
                options = options,
                selected = current,
                labelOf = { it.second },
                onSelect = { onStyleChanged(style.copy(letterSpacing = it.first)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.INDENT -> {
            val options = listOf(0.0 to "无缩进", 1.0 to "一字", 2.0 to "两字", 3.0 to "三字")
            val current = options.minByOrNull { abs(it.first - style.indent) } ?: options[2]
            LaPlaceRadioDialog(
                title = "首行缩进",
                options = options,
                selected = current,
                labelOf = { it.second },
                onSelect = { onStyleChanged(style.copy(indent = it.first)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.FONT_WEIGHT -> {
            val options = listOf(300, 400, 500, 600, 700)
            val current = options.minByOrNull { abs(it - style.fontWeight) } ?: 400
            LaPlaceRadioDialog(
                title = "字重",
                options = options,
                selected = current,
                labelOf = { fontWeightLabel(it) },
                onSelect = { onStyleChanged(style.copy(fontWeight = it)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.TEXT_ALIGNMENT -> {
            LaPlaceRadioDialog(
                title = "对齐方式",
                options = TextAlignmentOption.entries,
                selected = style.textAlignment,
                labelOf = { textAlignmentShortLabel(it) },
                onSelect = { onStyleChanged(style.copy(textAlignment = it)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.WRITING_MODE -> {
            LaPlaceRadioDialog(
                title = "排版方向",
                options = WritingMode.entries,
                selected = style.writingMode,
                labelOf = { writingModeShortLabel(it) },
                onSelect = { onStyleChanged(style.copy(writingMode = it)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.CHINESE_CONVERSION -> {
            LaPlaceRadioDialog(
                title = "简繁转换",
                options = ChineseConversionMode.entries,
                selected = style.chineseConversion,
                labelOf = { conversionShortLabel(it) },
                onSelect = { onStyleChanged(style.copy(chineseConversion = it)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.ALL_FONTS -> {
            val selectedOpt = fontOptions.firstOrNull {
                it.id.equals(style.fontFamily, ignoreCase = true)
            } ?: fontOptions.first()
            LaPlaceRadioDialog(
                title = "正文字体",
                options = fontOptions,
                selected = selectedOpt,
                labelOf = { it.displayName },
                onSelect = { onStyleChanged(style.copy(fontFamily = it.id)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.PAGE_TURN -> {
            LaPlaceRadioDialog(
                title = "翻页方式",
                options = PageTurnStyle.entries,
                selected = style.pageTurnStyle,
                labelOf = { pageTurnShortLabel(it) },
                onSelect = { onStyleChanged(style.copy(pageTurnStyle = it)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.COLUMN_MODE -> {
            LaPlaceRadioDialog(
                title = "分栏排版",
                options = ColumnMode.entries,
                selected = style.columnMode,
                labelOf = { it.displayName },
                onSelect = { onStyleChanged(style.copy(columnMode = it)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.MARGIN_H -> {
            val options = listOf(16.0 to "窄", 24.0 to "标准", 36.0 to "宽", 52.0 to "特宽")
            val current = options.minByOrNull { abs(it.first - style.marginHorizontal) } ?: options[1]
            LaPlaceRadioDialog(
                title = "左右边距",
                options = options,
                selected = current,
                labelOf = { it.second },
                onSelect = { onStyleChanged(style.copy(marginHorizontal = it.first)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.MARGIN_V -> {
            val options = listOf(12.0 to "窄", 20.0 to "标准", 32.0 to "宽")
            val current = options.minByOrNull { abs(it.first - style.marginVertical) } ?: options[1]
            LaPlaceRadioDialog(
                title = "上下边距",
                options = options,
                selected = current,
                labelOf = { it.second },
                onSelect = { onStyleChanged(style.copy(marginVertical = it.first)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.BG_FIT -> {
            LaPlaceRadioDialog(
                title = "填充方式",
                options = BackgroundImageFit.entries,
                selected = style.bgimgFit,
                labelOf = { it.displayName },
                onSelect = { onStyleChanged(style.copy(bgimgFit = it)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.CODE_THEME -> {
            LaPlaceRadioDialog(
                title = "代码主题",
                options = CodeHighlightTheme.entries,
                selected = style.codeHighlightTheme,
                labelOf = { it.displayName },
                onSelect = { onStyleChanged(style.copy(codeHighlightTheme = it)) },
                onDismiss = { activeDialog = null }
            )
        }

        StyleDialogKind.HEADER_LEFT -> ReadingSlotRadioDialog("页眉左侧", readingInfo.headerLeft, { onReadingInfoChanged(readingInfo.copy(headerLeft = it)) }, { activeDialog = null })
        StyleDialogKind.HEADER_CENTER -> ReadingSlotRadioDialog("页眉居中", readingInfo.headerCenter, { onReadingInfoChanged(readingInfo.copy(headerCenter = it)) }, { activeDialog = null })
        StyleDialogKind.HEADER_RIGHT -> ReadingSlotRadioDialog("页眉右侧", readingInfo.headerRight, { onReadingInfoChanged(readingInfo.copy(headerRight = it)) }, { activeDialog = null })
        StyleDialogKind.FOOTER_LEFT -> ReadingSlotRadioDialog("页脚左侧", readingInfo.footerLeft, { onReadingInfoChanged(readingInfo.copy(footerLeft = it)) }, { activeDialog = null })
        StyleDialogKind.FOOTER_CENTER -> ReadingSlotRadioDialog("页脚居中", readingInfo.footerCenter, { onReadingInfoChanged(readingInfo.copy(footerCenter = it)) }, { activeDialog = null })
        StyleDialogKind.FOOTER_RIGHT -> ReadingSlotRadioDialog("页脚右侧", readingInfo.footerRight, { onReadingInfoChanged(readingInfo.copy(footerRight = it)) }, { activeDialog = null })
        null -> Unit
    }

    if (showResetConfirm) {
        LaPlaceConfirmDialog(
            title = "重置排版",
            message = "恢复默认字号、行距、边距与信息栏？",
            confirmLabel = "重置",
            destructive = true,
            onConfirm = {
                showResetConfirm = false
                onResetDefaults()
                toast.success("已重置")
            },
            onDismiss = { showResetConfirm = false }
        )
    }
}

@Composable
private fun ReadingSlotRadioDialog(
    title: String,
    selected: ReadingInfoSlot,
    onSelect: (ReadingInfoSlot) -> Unit,
    onDismiss: () -> Unit
) {
    LaPlaceRadioDialog(
        title = title,
        options = ReadingInfoSlot.entries,
        selected = selected,
        labelOf = { it.displayName },
        onSelect = onSelect,
        onDismiss = onDismiss
    )
}

// MARK: - Primary Silent Live Style View (Matches 03-reader-style.png)

@Composable
private fun PrimaryLiveStyleContent(
    style: BookStyle,
    activeTheme: ReadTheme,
    themes: List<ReadTheme>,
    bookFormat: BookFormat,
    eInkMode: Boolean,
    brightnessValue: Float,
    followSystemBrightness: Boolean,
    onBrightnessChanged: (Float) -> Unit,
    onToggleSystemBrightness: () -> Unit,
    pdfDisplayMode: PdfDisplayMode,
    pdfDarkInvert: Boolean,
    onPdfDisplayModeChanged: (PdfDisplayMode) -> Unit,
    onPdfDarkInvertChanged: (Boolean) -> Unit,
    comicSpreadMode: ComicSpreadMode,
    comicMangaRtl: Boolean,
    onComicSpreadModeChanged: (ComicSpreadMode) -> Unit,
    onComicMangaRtlChanged: (Boolean) -> Unit,
    onStyleChanged: (BookStyle) -> Unit,
    onSelectTheme: (ReadTheme) -> Unit,
    onOpenMoreSettings: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val isFixedLayout = bookFormat.isFixedLayout

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Row 1: Brightness slider (icons only, NO numeric text!) + system-auto icon toggle
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            LaPlaceIconSlider(
                value = brightnessValue.coerceIn(0.05f, 1f),
                valueRange = 0.05f..1f,
                onValueChange = onBrightnessChanged,
                leadingIcon = Icons.Outlined.LightMode,
                trailingIcon = Icons.Rounded.LightMode,
                modifier = Modifier.weight(1f)
            )
            Surface(
                onClick = onToggleSystemBrightness,
                shape = CircleShape,
                color = when {
                    tokens.isEInk && followSystemBrightness -> tokens.accent
                    tokens.isEInk -> tokens.surfaceCanvas
                    followSystemBrightness -> MaterialTheme.colorScheme.secondaryContainer
                    else -> Color.Transparent
                },
                border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.BrightnessAuto,
                        contentDescription = "自动亮度",
                        tint = when {
                            tokens.isEInk && followSystemBrightness -> tokens.onAccent
                            tokens.isEInk -> tokens.textPrimary
                            followSystemBrightness -> MaterialTheme.colorScheme.onSecondaryContainer
                            else -> tokens.textSecondary
                        },
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        }

        if (isFixedLayout) {
            // Fixed-layout quick controls (PDF / CBZ)
            if (bookFormat == BookFormat.PDF) {
                LaPlaceSegmentedRow(
                    options = PdfDisplayMode.entries,
                    selected = pdfDisplayMode,
                    labelOf = { it.displayName },
                    onSelect = onPdfDisplayModeChanged
                )
            } else {
                LaPlaceSegmentedRow(
                    options = ComicSpreadMode.entries,
                    selected = comicSpreadMode,
                    labelOf = { it.displayName },
                    onSelect = onComicSpreadModeChanged
                )
            }
        }
    }

    if (isFixedLayout) {
        Spacer(modifier = Modifier.height(8.dp))
        if (bookFormat == BookFormat.PDF) {
            LaPlaceSwitchRow(
                title = "深色反色",
                checked = pdfDarkInvert,
                onCheckedChange = onPdfDarkInvertChanged,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        } else {
            LaPlaceSwitchRow(
                title = "从右向左",
                checked = comicMangaRtl,
                onCheckedChange = onComicMangaRtlChanged,
                modifier = Modifier.padding(horizontal = 8.dp)
            )
        }
        return
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Spacer(modifier = Modifier.height(0.dp))

        // Row 2: A− / A+ segmented pill + 3 line-spacing icon segmented buttons
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Font size stepper pill (NO numeric size readout!)
            val pillBg = if (tokens.isEInk) tokens.surfaceCanvas else MaterialTheme.colorScheme.surfaceContainerHigh
            Row(
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(pillBg)
                    .then(
                        if (tokens.isEInk) Modifier.border(1.25.dp, tokens.hairline, CircleShape)
                        else Modifier
                    ),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(CircleShape)
                        .clickable(enabled = style.fontSize > 12.0) {
                            onStyleChanged(style.copy(fontSize = (style.fontSize - 1.0).coerceIn(12.0, 36.0)))
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "A",
                        fontFamily = FontFamily.Serif,
                        fontSize = 15.sp,
                        color = if (style.fontSize > 12.0) tokens.textPrimary else tokens.textTertiary
                    )
                }

                Box(
                    modifier = Modifier
                        .width(1.dp)
                        .height(20.dp)
                        .background(tokens.hairline)
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .clip(CircleShape)
                        .clickable(enabled = style.fontSize < 36.0) {
                            onStyleChanged(style.copy(fontSize = (style.fontSize + 1.0).coerceIn(12.0, 36.0)))
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "A",
                        fontFamily = FontFamily.Serif,
                        fontSize = 23.sp,
                        color = if (style.fontSize < 36.0) tokens.textPrimary else tokens.textTertiary
                    )
                }
            }

            // 3 line-spacing icon buttons (tight / normal / wide)
            val activeLinePreset = remember(style.lineHeight) {
                LineSpacingPreset.entries.minByOrNull { abs(it.value - style.lineHeight) } ?: LineSpacingPreset.NORMAL
            }
            Row(
                modifier = Modifier
                    .height(48.dp)
                    .clip(CircleShape)
                    .background(pillBg)
                    .then(
                        if (tokens.isEInk) Modifier.border(1.25.dp, tokens.hairline, CircleShape)
                        else Modifier
                    )
                    .padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                LineSpacingPreset.entries.forEach { preset ->
                    val isSelected = preset == activeLinePreset
                    val itemBg = when {
                        tokens.isEInk && isSelected -> tokens.accent
                        isSelected -> MaterialTheme.colorScheme.secondaryContainer
                        else -> Color.Transparent
                    }
                    val itemFg = when {
                        tokens.isEInk && isSelected -> tokens.onAccent
                        tokens.isEInk -> tokens.textPrimary
                        isSelected -> MaterialTheme.colorScheme.onSecondaryContainer
                        else -> tokens.textSecondary
                    }
                    Box(
                        modifier = Modifier
                            .size(width = 48.dp, height = 40.dp)
                            .clip(CircleShape)
                            .background(itemBg)
                            .clickable { onStyleChanged(style.copy(lineHeight = preset.value)) },
                        contentAlignment = Alignment.Center
                    ) {
                        LineSpacingGlyph(preset = preset, tint = itemFg)
                    }
                }
            }
        }

        // Row 3: 5 Paper Color Swatch Circles (NO labels underneath; HIDDEN in E-Ink!)
        if (!eInkMode) {
            val useSpaceBetween = themes.size <= 6
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .then(if (useSpaceBetween) Modifier else Modifier.horizontalScroll(rememberScrollState())),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = if (useSpaceBetween) Arrangement.SpaceBetween else Arrangement.spacedBy(16.dp)
            ) {
                themes.forEach { theme ->
                    val isSelected = theme.id == activeTheme.id
                    val bg = parseHexColor(theme.backgroundColorHex, Color(0xFFF8F5EE))
                    val fg = parseHexColor(theme.textColorHex, Color(0xFF23211E))
                    val subtleBorder = if (theme.isDark) {
                        Color.White.copy(alpha = 0.16f)
                    } else {
                        Color.Black.copy(alpha = 0.12f)
                    }

                    Box(
                        modifier = Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .then(
                                if (isSelected) {
                                    Modifier.border(2.dp, tokens.accent, CircleShape)
                                } else {
                                    Modifier
                                }
                            )
                            .clickable { onSelectTheme(theme) }
                            .padding(3.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(bg)
                                .border(1.dp, subtleBorder, CircleShape),
                            contentAlignment = Alignment.Center
                        ) {
                            if (isSelected) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = theme.name,
                                    tint = fg,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Row 4: Clean Font Family Pills (宋体 / 黑体 / 楷体 + active custom font if selected)
        val normalizedFont = style.fontFamily.trim().lowercase()
        val activePresetId = when {
            normalizedFont == "serif" || normalizedFont == "songti" || normalizedFont == "noto serif cjk" -> "Serif"
            normalizedFont == "kaiti" || normalizedFont == "kaiti sc" -> "Kaiti"
            normalizedFont.isEmpty() || normalizedFont == "system" || normalizedFont == "sansserif" ||
                normalizedFont == "sans" || normalizedFont == "noto sans cjk" -> "SansSerif"
            else -> null
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 46.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QUICK_FONT_PRESETS.forEach { preset ->
                val isSelected = activePresetId == preset.id
                FontQuickPill(
                    label = preset.label,
                    fontFamily = preset.previewFamily,
                    selected = isSelected,
                    onClick = { onStyleChanged(style.copy(fontFamily = preset.id)) },
                    modifier = Modifier.weight(1f)
                )
            }
            if (activePresetId == null) {
                FontQuickPill(
                    label = style.fontFamily.take(4),
                    fontFamily = FontFamily.Default,
                    selected = true,
                    onClick = onOpenMoreSettings,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }

    Spacer(modifier = Modifier.height(10.dp))
    LaPlaceDivider(modifier = Modifier.padding(horizontal = 24.dp))

    // Row 5: Single 「更多设置」 link row
    LaPlaceListRow(
        title = "更多设置",
        trailing = {
            Icon(
                imageVector = Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = tokens.textSecondary,
                modifier = Modifier.size(22.dp)
            )
        },
        onClick = onOpenMoreSettings,
        modifier = Modifier.padding(horizontal = 8.dp)
    )
}

@Composable
private fun FontQuickPill(
    label: String,
    fontFamily: FontFamily,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val bg = when {
        tokens.isEInk && selected -> tokens.accent
        tokens.isEInk -> tokens.surfaceCanvas
        selected -> MaterialTheme.colorScheme.secondaryContainer
        else -> Color.Transparent
    }
    val fg = when {
        tokens.isEInk && selected -> tokens.onAccent
        tokens.isEInk -> tokens.textPrimary
        selected -> MaterialTheme.colorScheme.onSecondaryContainer
        else -> tokens.textSecondary
    }
    val border = when {
        tokens.isEInk -> BorderStroke(1.25.dp, tokens.hairline)
        selected -> null
        else -> BorderStroke(1.dp, tokens.hairline)
    }

    Surface(
        onClick = onClick,
        shape = CircleShape,
        color = bg,
        contentColor = fg,
        border = border,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        modifier = modifier.height(40.dp)
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text(
                text = label,
                fontFamily = fontFamily,
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = fg,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun LineSpacingGlyph(
    preset: LineSpacingPreset,
    tint: Color
) {
    Canvas(modifier = Modifier.size(20.dp)) {
        val barW = size.width * 0.70f
        val barH = size.height * 0.09f
        val left = (size.width - barW) * 0.5f
        val r = CornerRadius(barH * 0.5f, barH * 0.5f)
        val ys = when (preset) {
            LineSpacingPreset.TIGHT -> floatArrayOf(0.26f, 0.455f, 0.65f)
            LineSpacingPreset.NORMAL -> floatArrayOf(0.18f, 0.455f, 0.73f)
            LineSpacingPreset.WIDE -> floatArrayOf(0.09f, 0.455f, 0.82f)
        }
        for (frac in ys) {
            drawRoundRect(
                color = tint,
                topLeft = Offset(left, size.height * frac),
                size = Size(barW, barH),
                cornerRadius = r
            )
        }
    }
}

// MARK: - Secondary Sub-View: 「更多设置」

@Composable
private fun MoreStyleSettingsSubView(
    style: BookStyle,
    activeTheme: ReadTheme,
    readingInfo: ReadingInfoConfig,
    eInkMode: Boolean,
    oledTrueDark: Boolean,
    customBackgrounds: List<File>,
    onBack: () -> Unit,
    onOpenDialog: (StyleDialogKind) -> Unit,
    onStyleChanged: (BookStyle) -> Unit,
    onImportFontClick: () -> Unit,
    onImportBackgroundClick: () -> Unit,
    onEditActiveTheme: () -> Unit,
    onCreateTheme: () -> Unit,
    onRequestReset: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current

    // Sub-view top bar
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = "返回",
                tint = tokens.textPrimary
            )
        }
        Text(
            text = "更多设置",
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp),
            color = tokens.textPrimary,
            modifier = Modifier.weight(1f)
        )
        TextButton(onClick = onRequestReset) {
            Text("重置", color = tokens.resolveTint(tokens.danger))
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(max = 500.dp)
            .verticalScroll(rememberScrollState())
    ) {
        // Section 1: 排版
        LaPlaceSectionLabel("排版")

        MoreValueRow("段间距", paragraphSpacingShortLabel(style.paragraphSpacing)) {
            onOpenDialog(StyleDialogKind.PARAGRAPH_SPACING)
        }
        MoreValueRow("字间距", letterSpacingShortLabel(style.letterSpacing)) {
            onOpenDialog(StyleDialogKind.LETTER_SPACING)
        }
        MoreValueRow("首行缩进", indentShortLabel(style.indent)) {
            onOpenDialog(StyleDialogKind.INDENT)
        }
        MoreValueRow("字重", fontWeightLabel(style.fontWeight)) {
            onOpenDialog(StyleDialogKind.FONT_WEIGHT)
        }
        MoreValueRow("对齐方式", textAlignmentShortLabel(style.textAlignment)) {
            onOpenDialog(StyleDialogKind.TEXT_ALIGNMENT)
        }
        MoreValueRow("排版方向", writingModeShortLabel(style.writingMode)) {
            onOpenDialog(StyleDialogKind.WRITING_MODE)
        }
        MoreValueRow("简繁转换", conversionShortLabel(style.chineseConversion)) {
            onOpenDialog(StyleDialogKind.CHINESE_CONVERSION)
        }
        MoreValueRow("正文字体", ReaderFontResolver.fontDisplayName(style.fontFamily)) {
            onOpenDialog(StyleDialogKind.ALL_FONTS)
        }
        LaPlaceListRow(
            title = "导入字体",
            trailing = { Icon(Icons.Rounded.ChevronRight, contentDescription = null, modifier = Modifier.size(20.dp)) },
            onClick = onImportFontClick
        )

        // Section 2: 页面
        LaPlaceSectionLabel("页面")

        MoreValueRow("翻页方式", pageTurnShortLabel(style.pageTurnStyle)) {
            onOpenDialog(StyleDialogKind.PAGE_TURN)
        }
        MoreValueRow("分栏排版", style.columnMode.displayName) {
            onOpenDialog(StyleDialogKind.COLUMN_MODE)
        }
        MoreValueRow("左右边距", marginHShortLabel(style.marginHorizontal)) {
            onOpenDialog(StyleDialogKind.MARGIN_H)
        }
        MoreValueRow("上下边距", marginVShortLabel(style.marginVertical)) {
            onOpenDialog(StyleDialogKind.MARGIN_V)
        }

        if (!eInkMode) {
            MoreValueRow("编辑主题", activeTheme.name) { onEditActiveTheme() }
            LaPlaceListRow(
                title = "新建主题",
                trailing = { Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(20.dp)) },
                onClick = onCreateTheme
            )

            // Paper texture picker strip
            val paperColor = resolveReaderPaperColor(activeTheme, eInkMode = false, oledTrueDark = oledTrueDark)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("背景纹理", style = MaterialTheme.typography.bodyLarge, color = tokens.textPrimary)
                TextButton(
                    onClick = onImportBackgroundClick,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Icon(Icons.Rounded.AddPhotoAlternate, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("导入", style = MaterialTheme.typography.labelLarge)
                }
            }

            LazyRow(
                contentPadding = PaddingValues(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 8.dp)
            ) {
                items(BUILTIN_READER_BACKGROUNDS, key = { it.id }) { tex ->
                    val isSelected = style.bgimgPath == tex.id
                    BackgroundThumbCell(
                        label = tex.displayName.take(4),
                        selected = isSelected,
                        onClick = { onStyleChanged(style.copy(bgimgPath = tex.id)) }
                    ) {
                        BackgroundTexturePreviewThumb(
                            id = tex.id,
                            isDark = activeTheme.isDark,
                            paperColor = paperColor,
                            modifier = Modifier.size(width = 64.dp, height = 44.dp)
                        )
                    }
                }
                items(customBackgrounds, key = { it.absolutePath }) { file ->
                    val isSelected = style.bgimgPath == file.absolutePath
                    BackgroundThumbCell(
                        label = file.nameWithoutExtension.take(4),
                        selected = isSelected,
                        onClick = { onStyleChanged(style.copy(bgimgPath = file.absolutePath)) }
                    ) {
                        BackgroundTexturePreviewThumb(
                            id = "",
                            imagePath = file.absolutePath,
                            isDark = activeTheme.isDark,
                            paperColor = paperColor,
                            modifier = Modifier.size(width = 64.dp, height = 44.dp)
                        )
                    }
                }
            }

            if (style.bgimgPath.isNotBlank()) {
                if (!style.bgimgPath.startsWith("builtin:")) {
                    MoreValueRow("填充方式", style.bgimgFit.displayName) {
                        onOpenDialog(StyleDialogKind.BG_FIT)
                    }
                }
                LaPlaceIconSlider(
                    value = style.bgimgOpacity.toFloat(),
                    valueRange = 0.1f..1f,
                    step = 0.05f,
                    onValueChange = { onStyleChanged(style.copy(bgimgOpacity = it.toDouble())) },
                    leadingIcon = Icons.Rounded.Opacity,
                    trailingIcon = Icons.Rounded.Visibility,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
                LaPlaceIconSlider(
                    value = style.bgimgBlur.toFloat(),
                    valueRange = 0f..20f,
                    step = 1f,
                    onValueChange = { onStyleChanged(style.copy(bgimgBlur = it.toDouble())) },
                    leadingIcon = Icons.Rounded.BlurOff,
                    trailingIcon = Icons.Rounded.BlurOn,
                    modifier = Modifier.padding(horizontal = 16.dp)
                )
            }
        }

        // Section 3: 信息栏
        LaPlaceSectionLabel("信息栏")

        MoreValueRow("页眉左", readingInfo.headerLeft.displayName) { onOpenDialog(StyleDialogKind.HEADER_LEFT) }
        MoreValueRow("页眉中", readingInfo.headerCenter.displayName) { onOpenDialog(StyleDialogKind.HEADER_CENTER) }
        MoreValueRow("页眉右", readingInfo.headerRight.displayName) { onOpenDialog(StyleDialogKind.HEADER_RIGHT) }
        MoreValueRow("页脚左", readingInfo.footerLeft.displayName) { onOpenDialog(StyleDialogKind.FOOTER_LEFT) }
        MoreValueRow("页脚中", readingInfo.footerCenter.displayName) { onOpenDialog(StyleDialogKind.FOOTER_CENTER) }
        MoreValueRow("页脚右", readingInfo.footerRight.displayName) { onOpenDialog(StyleDialogKind.FOOTER_RIGHT) }

        // Section 4: 高级
        LaPlaceSectionLabel("高级")

        MoreValueRow("代码主题", style.codeHighlightTheme.displayName) {
            onOpenDialog(StyleDialogKind.CODE_THEME)
        }
        LaPlaceSwitchRow(
            title = "书籍原样式",
            checked = style.useBookStyles,
            onCheckedChange = { onStyleChanged(style.copy(useBookStyles = it)) }
        )
        LaPlaceSwitchRow(
            title = "自定义样式",
            checked = style.customCSSEnabled,
            onCheckedChange = { onStyleChanged(style.copy(customCSSEnabled = it)) }
        )
        if (style.customCSSEnabled) {
            OutlinedTextField(
                value = style.customCSS,
                onValueChange = { onStyleChanged(style.copy(customCSS = it)) },
                placeholder = { Text("输入样式规则…") },
                minLines = 3,
                maxLines = 5,
                shape = RoundedCornerShape(LaPlaceRadius.Control),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
    }
}

@Composable
private fun MoreValueRow(
    title: String,
    value: String,
    onClick: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    LaPlaceListRow(
        title = title,
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Text(
                    text = value,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = Icons.Rounded.ChevronRight,
                    contentDescription = null,
                    tint = tokens.textTertiary,
                    modifier = Modifier.size(18.dp)
                )
            }
        },
        onClick = onClick
    )
}

@Composable
private fun BackgroundThumbCell(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    thumb: @Composable () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
        modifier = Modifier
            .clip(RoundedCornerShape(LaPlaceRadius.Chip))
            .clickable(onClick = onClick)
            .padding(2.dp)
    ) {
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(LaPlaceRadius.Chip))
                .border(
                    width = if (selected) 2.dp else 0.75.dp,
                    color = if (selected) tokens.accent else tokens.hairline,
                    shape = RoundedCornerShape(LaPlaceRadius.Chip)
                )
        ) {
            thumb()
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = if (selected) tokens.accent else tokens.textSecondary,
            maxLines = 1
        )
    }
}

// MARK: - Custom Theme Editor Sub-View (Visual Swatches, Zero Hex Codes in UI)

@Composable
private fun ThemeEditorSubView(
    isEditingExisting: Boolean,
    canDelete: Boolean,
    draftName: String,
    draftBgHex: String,
    draftTextHex: String,
    draftIsDark: Boolean,
    onNameChange: (String) -> Unit,
    onBgHexChange: (String) -> Unit,
    onTextHexChange: (String) -> Unit,
    onIsDarkChange: (Boolean) -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    val bgPresets = remember { listOf("F8F5EE", "FFFFFF", "EFE4CC", "DCE8DA", "E3E8EF", "16171B", "131720", "000000") }
    val textPresets = remember { listOf("23211E", "111111", "3B2E20", "1F3326", "CFCCC4", "EAE6DF", "D6D7DC") }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(48.dp)) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = tokens.textPrimary)
        }
        Text(
            text = if (isEditingExisting) "编辑主题" else "新建主题",
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp),
            color = tokens.textPrimary,
            modifier = Modifier.weight(1f)
        )
        if (canDelete) {
            IconButton(onClick = onDelete, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Rounded.DeleteOutline,
                    contentDescription = "删除",
                    tint = tokens.resolveTint(tokens.danger)
                )
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        OutlinedTextField(
            value = draftName,
            onValueChange = onNameChange,
            label = { Text("名称") },
            singleLine = true,
            shape = RoundedCornerShape(LaPlaceRadius.Control),
            modifier = Modifier.fillMaxWidth()
        )

        ThemeSwatchRow(
            title = "背景色",
            selectedHex = draftBgHex,
            presets = bgPresets,
            onSelect = onBgHexChange
        )

        ThemeSwatchRow(
            title = "文字色",
            selectedHex = draftTextHex,
            presets = textPresets,
            onSelect = onTextHexChange
        )
    }

    LaPlaceSwitchRow(
        title = "深色主题",
        checked = draftIsDark,
        onCheckedChange = onIsDarkChange,
        modifier = Modifier.padding(horizontal = 8.dp)
    )

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 8.dp)
    ) {
        Button(
            onClick = onSave,
            shape = CircleShape,
            colors = ButtonDefaults.buttonColors(
                containerColor = tokens.accent,
                contentColor = tokens.onAccent
            ),
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
        ) {
            Text("保存", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun ThemeSwatchRow(
    title: String,
    selectedHex: String,
    presets: List<String>,
    onSelect: (String) -> Unit
) {
    val tokens = LocalLaPlaceTokens.current
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = tokens.textSecondary)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            presets.forEach { preset ->
                val color = parseHexColor(preset)
                val isSelected = normalizeHexColor(selectedHex, "").equals(preset, ignoreCase = true)
                val checkTint = if (color.red * 0.3f + color.green * 0.6f + color.blue * 0.1f > 0.55f) {
                    Color(0xFF111111)
                } else {
                    Color.White
                }
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(CircleShape)
                        .background(color)
                        .border(
                            width = if (isSelected) 2.5.dp else 1.dp,
                            color = if (isSelected) tokens.accent else tokens.hairline,
                            shape = CircleShape
                        )
                        .clickable { onSelect(preset) },
                    contentAlignment = Alignment.Center
                ) {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            tint = checkTint,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }
            }
        }
    }
}

// MARK: - Concise Display Label Helpers (Zero Units / Zero Jargon)

private fun paragraphSpacingShortLabel(value: Double): String = when {
    value <= 5.5 -> "紧凑"
    value <= 12.0 -> "标准"
    value <= 20.0 -> "宽松"
    else -> "特宽"
}

private fun letterSpacingShortLabel(value: Double): String = when {
    value < -0.05 -> "紧凑"
    value <= 0.35 -> "标准"
    value <= 1.3 -> "宽松"
    else -> "特宽"
}

private fun indentShortLabel(value: Double): String = when {
    value < 0.5 -> "无缩进"
    value < 1.5 -> "一字"
    value < 2.5 -> "两字"
    else -> "三字"
}

private fun marginHShortLabel(value: Double): String = when {
    value <= 19.0 -> "窄"
    value <= 30.0 -> "标准"
    value <= 44.0 -> "宽"
    else -> "特宽"
}

private fun marginVShortLabel(value: Double): String = when {
    value <= 15.0 -> "窄"
    value <= 26.0 -> "标准"
    else -> "宽"
}

private fun fontWeightLabel(weight: Int): String = when {
    weight <= 340 -> "细体"
    weight <= 440 -> "常规"
    weight <= 540 -> "中等"
    weight <= 640 -> "半粗"
    else -> "粗体"
}

private fun textAlignmentShortLabel(align: TextAlignmentOption): String = when (align) {
    TextAlignmentOption.AUTO -> "自动"
    TextAlignmentOption.LEFT -> "左对齐"
    TextAlignmentOption.JUSTIFY -> "两端对齐"
    TextAlignmentOption.CENTER -> "居中"
    TextAlignmentOption.RIGHT -> "右对齐"
}

private fun writingModeShortLabel(mode: WritingMode): String = when (mode) {
    WritingMode.AUTO -> "自动"
    WritingMode.HORIZONTAL -> "横排"
    WritingMode.VERTICAL_RL -> "竖排"
}

private fun conversionShortLabel(mode: ChineseConversionMode): String = when (mode) {
    ChineseConversionMode.NONE -> "原文"
    ChineseConversionMode.S2T -> "简转繁"
    ChineseConversionMode.T2S -> "繁转简"
}

private fun pageTurnShortLabel(style: PageTurnStyle): String = when (style) {
    PageTurnStyle.SLIDE -> "滑动"
    PageTurnStyle.NONE -> "无动画"
    PageTurnStyle.SCROLL -> "滚动"
}

private suspend fun copyUriToDirectory(
    context: Context,
    uri: Uri,
    destDir: File,
    defaultExtension: String
): File? = withContext(Dispatchers.IO) {
    runCatching {
        if (!destDir.exists()) destDir.mkdirs()
        val displayName = resolveDocumentDisplayName(context, uri)
            ?.replace(Regex("[^\\p{L}\\p{N}._-]"), "_")
            ?.takeIf { it.isNotBlank() }
            ?: "import_${System.currentTimeMillis()}.$defaultExtension"
        val finalName = if (displayName.contains('.')) displayName else "$displayName.$defaultExtension"
        val target = File(destDir, finalName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: return@runCatching null
        if (target.length() > 0L) target else null
    }.getOrNull()
}

private fun resolveDocumentDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (idx >= 0) cursor.getString(idx) else null
            } else null
        }
    }.getOrNull()
}
