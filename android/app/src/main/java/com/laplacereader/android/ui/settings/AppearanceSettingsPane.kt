package com.laplacereader.android.ui.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.BarChart
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.EditNote
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.laplacereader.android.designsystem.LaPlaceListRow
import com.laplacereader.android.designsystem.LaPlaceModalSheet
import com.laplacereader.android.designsystem.LaPlacePalettes
import com.laplacereader.android.designsystem.LaPlaceRadioDialog
import com.laplacereader.android.designsystem.LaPlaceSectionLabel
import com.laplacereader.android.designsystem.LaPlaceSwitchRow
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.core.config.AppThemeMode
import com.laplacereader.core.config.AppearanceSettings
import com.laplacereader.core.config.BookshelfViewMode

private const val TAB_SEARCH_KEY = "search"

private enum class CoverSizePreset(
    val label: String,
    val aspectRatio: Double,
    val widthDp: Double
) {
    NARROW("窄", 0.62, 100.0),
    STANDARD("标准", 0.70, 112.0),
    WIDE("宽", 0.78, 128.0);

    companion object {
        fun fromRatio(ratio: Double): CoverSizePreset = when {
            ratio < 0.66 -> NARROW
            ratio > 0.74 -> WIDE
            else -> STANDARD
        }
    }
}

/**
 * 09 外观：Pixel 风格视觉主题缩略图、8 色强调色圆点、墨水屏/纯黑开关、底部导航面板与书架偏好。
 */
@Composable
internal fun AppearanceSettingsPane(deps: SettingsDependencies) {
    val tokens = LocalLaPlaceTokens.current
    val appearance by deps.preferences.appearance.collectAsState()

    val normalizedAccentHex = remember(appearance.accentColorHex) {
        LaPlacePalettes.resolveAccentKeyOrHex(
            raw = appearance.accentColorHex,
            defaultHex = LaPlacePalettes.READER_DEFAULT_ACCENT_HEX
        )
    }

    var showLayoutDialog by remember { mutableStateOf(false) }
    var showCoverDialog by remember { mutableStateOf(false) }
    var showNavSheet by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxWidth()) {
        // 1. 主题（浅色 / 深色 / 自动）
        LaPlaceSectionLabel(
            title = "主题",
            modifier = Modifier.padding(top = 0.dp)
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ThemeThumbnailItem(
                label = "浅色",
                mode = AppThemeMode.LIGHT,
                selected = !appearance.eInkMode && appearance.themeMode == AppThemeMode.LIGHT,
                onClick = {
                    deps.preferences.updateAppearance {
                        it.copy(themeMode = AppThemeMode.LIGHT, eInkMode = false)
                    }
                },
                modifier = Modifier.weight(1f)
            )
            ThemeThumbnailItem(
                label = "深色",
                mode = AppThemeMode.DARK,
                selected = !appearance.eInkMode && appearance.themeMode == AppThemeMode.DARK,
                onClick = {
                    deps.preferences.updateAppearance {
                        it.copy(themeMode = AppThemeMode.DARK, eInkMode = false)
                    }
                },
                modifier = Modifier.weight(1f)
            )
            ThemeThumbnailItem(
                label = "自动",
                mode = AppThemeMode.SYSTEM,
                selected = !appearance.eInkMode && appearance.themeMode == AppThemeMode.SYSTEM,
                onClick = {
                    deps.preferences.updateAppearance {
                        it.copy(themeMode = AppThemeMode.SYSTEM, eInkMode = false)
                    }
                },
                modifier = Modifier.weight(1f)
            )
        }

        // 2. 强调色（墨水屏模式自动隐藏，纯圆点无底部文字）
        if (!tokens.isEInk) {
            LaPlaceSectionLabel(title = "强调色")
            val presets = tokens.accentPresets
            val rows = remember(presets) { presets.chunked(4) }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                rows.forEach { rowPresets ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        rowPresets.forEach { preset ->
                            val isSelected = normalizedAccentHex.equals(preset.hex, ignoreCase = true)
                            AccentColorDot(
                                color = preset.color,
                                selected = isSelected,
                                contentDescription = preset.name,
                                onClick = {
                                    deps.preferences.updateAppearance {
                                        it.copy(accentColorHex = preset.hex)
                                    }
                                }
                            )
                        }
                        repeat((4 - rowPresets.size).coerceAtLeast(0)) {
                            Spacer(modifier = Modifier.size(48.dp))
                        }
                    }
                }
            }
        }

        // 3. 显示
        LaPlaceSectionLabel(title = "显示")
        LaPlaceSwitchRow(
            title = "墨水屏模式",
            checked = appearance.eInkMode,
            onCheckedChange = { enabled ->
                deps.preferences.updateAppearance { it.copy(eInkMode = enabled) }
            }
        )
        LaPlaceSwitchRow(
            title = "纯黑背景",
            checked = appearance.oledTrueDark,
            enabled = !appearance.eInkMode,
            onCheckedChange = { enabled ->
                deps.preferences.updateAppearance { it.copy(oledTrueDark = enabled) }
            }
        )
        LaPlaceListRow(
            title = "底部导航",
            onClick = { showNavSheet = true }
        )

        // 4. 书架
        LaPlaceSectionLabel(title = "书架")
        LaPlaceListRow(
            title = "书架布局",
            subtitle = appearance.bookshelfViewMode.displayName,
            onClick = { showLayoutDialog = true }
        )
        val currentCoverPreset = CoverSizePreset.fromRatio(appearance.coverAspectRatio)
        LaPlaceListRow(
            title = "封面尺寸",
            subtitle = currentCoverPreset.label,
            onClick = { showCoverDialog = true }
        )
    }

    if (showLayoutDialog) {
        LaPlaceRadioDialog(
            title = "书架布局",
            options = BookshelfViewMode.entries,
            selected = appearance.bookshelfViewMode,
            labelOf = { it.displayName },
            onSelect = { mode ->
                deps.preferences.updateAppearance { it.copy(bookshelfViewMode = mode) }
            },
            onDismiss = { showLayoutDialog = false }
        )
    }

    if (showCoverDialog) {
        val currentPreset = CoverSizePreset.fromRatio(appearance.coverAspectRatio)
        LaPlaceRadioDialog(
            title = "封面尺寸",
            options = CoverSizePreset.entries,
            selected = currentPreset,
            labelOf = { it.label },
            onSelect = { preset ->
                deps.preferences.updateAppearance {
                    it.copy(
                        coverAspectRatio = preset.aspectRatio,
                        bookCoverWidthDp = preset.widthDp
                    )
                }
            },
            onDismiss = { showCoverDialog = false }
        )
    }

    if (showNavSheet) {
        LaPlaceModalSheet(
            onDismissRequest = { showNavSheet = false },
            title = "底部导航"
        ) {
            val showSearch = !appearance.hiddenNavTabs.contains(TAB_SEARCH_KEY)
            LaPlaceSwitchRow(
                title = "笔记",
                checked = appearance.showNotesTab,
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.EditNote,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                },
                onCheckedChange = { visible ->
                    deps.preferences.updateAppearance { current ->
                        val next = if (visible) {
                            current.hiddenNavTabs - AppearanceSettings.TAB_NOTES
                        } else {
                            current.hiddenNavTabs + AppearanceSettings.TAB_NOTES
                        }
                        current.copy(hiddenNavTabs = next)
                    }
                }
            )
            LaPlaceSwitchRow(
                title = "统计",
                checked = appearance.showStatisticsTab,
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.BarChart,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                },
                onCheckedChange = { visible ->
                    deps.preferences.updateAppearance { current ->
                        val next = if (visible) {
                            current.hiddenNavTabs - AppearanceSettings.TAB_STATISTICS
                        } else {
                            current.hiddenNavTabs + AppearanceSettings.TAB_STATISTICS
                        }
                        current.copy(hiddenNavTabs = next)
                    }
                }
            )
            LaPlaceSwitchRow(
                title = "AI",
                checked = appearance.showAITab,
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.AutoAwesome,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                },
                onCheckedChange = { visible ->
                    deps.preferences.updateAppearance { current ->
                        val next = if (visible) {
                            current.hiddenNavTabs - AppearanceSettings.TAB_AI
                        } else {
                            current.hiddenNavTabs + AppearanceSettings.TAB_AI
                        }
                        current.copy(hiddenNavTabs = next)
                    }
                }
            )
            LaPlaceSwitchRow(
                title = "搜索",
                checked = showSearch,
                leading = {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        modifier = Modifier.size(24.dp)
                    )
                },
                onCheckedChange = { visible ->
                    deps.preferences.updateAppearance { current ->
                        val next = if (visible) {
                            current.hiddenNavTabs - TAB_SEARCH_KEY
                        } else {
                            current.hiddenNavTabs + TAB_SEARCH_KEY
                        }
                        current.copy(hiddenNavTabs = next)
                    }
                }
            )
        }
    }
}

@Composable
private fun ThemeThumbnailItem(
    label: String,
    mode: AppThemeMode,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val tokens = LocalLaPlaceTokens.current
    val previewShape = RoundedCornerShape(16.dp)
    val borderWidth = if (selected) 3.dp else if (tokens.isEInk) 1.5.dp else 1.dp
    val borderColor = when {
        selected && tokens.isEInk -> tokens.textPrimary
        selected -> tokens.accent
        tokens.isEInk -> tokens.hairline
        else -> tokens.hairline
    }

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .semantics { this.selected = selected }
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(bottom = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(128.dp)
                .clip(previewShape)
                .border(borderWidth, borderColor, previewShape)
        ) {
            ThemePreviewCanvas(
                mode = mode,
                accentColor = tokens.accent,
                isEInk = tokens.isEInk,
                modifier = Modifier.fillMaxSize()
            )
        }

        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (selected) {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(tokens.accent),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Check,
                        contentDescription = null,
                        tint = tokens.onAccent,
                        modifier = Modifier.size(13.dp)
                    )
                }
            }
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium.copy(
                    fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal
                ),
                color = if (selected) tokens.textPrimary else tokens.textSecondary,
                maxLines = 1
            )
        }
    }
}

@Composable
private fun ThemePreviewCanvas(
    mode: AppThemeMode,
    accentColor: Color,
    isEInk: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        val lightBg = if (isEInk) Color(0xFFFFFFFF) else Color(0xFFF6F7F9)
        val lightLine = if (isEInk) Color(0xFF999999) else Color(0xFFC5CAD4)
        val lightCover = if (isEInk) Color(0xFFD9D9D9) else lerp(Color.White, accentColor, 0.24f)
        val lightNav = if (isEInk) Color(0xFFEEEEEE) else Color(0xFFEEF0F4)

        val darkBg = if (isEInk) Color(0xFF222222) else Color(0xFF111318)
        val darkLine = if (isEInk) Color(0xFF777777) else Color(0xFF4A4D57)
        val darkCover = if (isEInk) Color(0xFF555555) else lerp(Color(0xFF181B22), accentColor, 0.45f)
        val darkNav = if (isEInk) Color(0xFF333333) else Color(0xFF1E222B)

        fun drawMiniScene(bg: Color, line: Color, cover: Color, nav: Color) {
            drawRect(color = bg, size = size)
            val pad = size.width * 0.11f
            val innerW = size.width - pad * 2f
            val lineH = (size.height * 0.048f).coerceAtLeast(4f)
            val radius = CornerRadius(lineH / 2f, lineH / 2f)

            // Top title bar line
            drawRoundRect(
                color = line,
                topLeft = Offset(pad, pad),
                size = Size(innerW * 0.60f, lineH),
                cornerRadius = radius
            )

            // Two mini book covers
            val coverTop = pad + lineH + size.height * 0.06f
            val coverGap = size.width * 0.06f
            val coverW = (innerW - coverGap) / 2f
            val coverH = size.height * 0.27f
            val coverRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            drawRoundRect(
                color = cover,
                topLeft = Offset(pad, coverTop),
                size = Size(coverW, coverH),
                cornerRadius = coverRadius
            )
            drawRoundRect(
                color = cover,
                topLeft = Offset(pad + coverW + coverGap, coverTop),
                size = Size(coverW, coverH),
                cornerRadius = coverRadius
            )

            // Two subtitle lines below covers
            val line2Top = coverTop + coverH + size.height * 0.065f
            drawRoundRect(
                color = line,
                topLeft = Offset(pad, line2Top),
                size = Size(innerW * 0.80f, lineH),
                cornerRadius = radius
            )
            drawRoundRect(
                color = line,
                topLeft = Offset(pad, line2Top + lineH + size.height * 0.045f),
                size = Size(innerW * 0.46f, lineH),
                cornerRadius = radius
            )

            // Bottom navigation bar
            val navH = size.height * 0.13f
            drawRect(
                color = nav,
                topLeft = Offset(0f, size.height - navH),
                size = Size(size.width, navH)
            )
        }

        when (mode) {
            AppThemeMode.LIGHT -> drawMiniScene(lightBg, lightLine, lightCover, lightNav)
            AppThemeMode.DARK -> drawMiniScene(darkBg, darkLine, darkCover, darkNav)
            AppThemeMode.SYSTEM -> {
                drawMiniScene(lightBg, lightLine, lightCover, lightNav)
                val diagonalDarkPath = Path().apply {
                    moveTo(size.width, 0f)
                    lineTo(size.width, size.height)
                    lineTo(0f, size.height)
                    close()
                }
                clipPath(diagonalDarkPath) {
                    drawMiniScene(darkBg, darkLine, darkCover, darkNav)
                }
            }
        }
    }
}

@Composable
private fun AccentColorDot(
    color: Color,
    selected: Boolean,
    contentDescription: String,
    onClick: () -> Unit
) {
    val checkTint = if (color.luminance() > 0.54f) Color(0xFF101114) else Color.White

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .semantics { this.selected = selected }
            .clickable(role = Role.RadioButton, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(44.dp)
                .then(
                    if (selected) {
                        Modifier.border(width = 2.dp, color = color, shape = CircleShape)
                    } else {
                        Modifier
                    }
                )
                .padding(if (selected) 4.dp else 2.dp)
                .clip(CircleShape)
                .background(color),
            contentAlignment = Alignment.Center
        ) {
            if (selected) {
                Icon(
                    imageVector = Icons.Rounded.Check,
                    contentDescription = contentDescription,
                    tint = checkTint,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
