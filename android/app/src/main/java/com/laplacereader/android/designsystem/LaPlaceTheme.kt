package com.laplacereader.android.designsystem

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.text.TextStyle
import com.laplace.ui.theme.LaPlaceThemeMode as SharedLaPlaceThemeMode
import com.laplace.ui.theme.LocalLaPlaceTokens as SharedLocalLaPlaceTokens
import com.laplace.ui.theme.LaPlaceShapes as SharedLaPlaceShapes
import com.laplace.ui.theme.LaPlaceTypography as SharedLaPlaceTypography
import com.laplace.ui.theme.LaPlaceTheme as SharedLaPlaceTheme
import com.laplace.ui.theme.buildLaPlaceColorScheme as sharedBuildLaPlaceColorScheme
import com.laplace.ui.theme.buildLaPlaceTokens as sharedBuildLaPlaceTokens
import com.laplace.ui.theme.tabular as sharedTabular
import com.laplacereader.core.config.AppThemeMode
import com.laplacereader.core.config.AppearanceSettings

/**
 * Shared LDS 3.0 theme tokens, palettes, spacing, radii, and Material 3 theme bridge
 * delegating directly to `:laplace-ui` (`com.laplace.ui.theme.*`).
 *
 * Book reading paper themes (`ReadTheme.defaultThemes`, `ReaderPaperBackground.kt`,
 * `NativeBookCanvasView.kt`) remain independent warm/eye-care reading canvases.
 */

typealias LaPlaceThemeMode = SharedLaPlaceThemeMode
typealias LaPlaceSpacing = com.laplace.ui.theme.LaPlaceSpacing
typealias LaPlaceRadius = com.laplace.ui.theme.LaPlaceRadius
typealias AccentPreset = com.laplace.ui.theme.AccentPreset
typealias HighlightPreset = com.laplace.ui.theme.HighlightPreset
typealias LaPlacePalettes = com.laplace.ui.theme.LaPlacePalettes
typealias LaPlaceDesignTokens = com.laplace.ui.theme.LaPlaceDesignTokens
typealias LaPlaceThemeTokens = com.laplace.ui.theme.LaPlaceThemeTokens

/**
 * Re-exported CompositionLocal referencing the exact shared [com.laplace.ui.theme.LocalLaPlaceTokens]
 * instance so Reader screens and `:laplace-ui` components observe identical dynamic tokens.
 */
val LocalLaPlaceTokens: ProvidableCompositionLocal<LaPlaceDesignTokens> = SharedLocalLaPlaceTokens

val LaPlaceTypography: Typography = SharedLaPlaceTypography

val LaPlaceShapes: Shapes = SharedLaPlaceShapes

/**
 * Maps `:core` [AppThemeMode] to shared LDS 3.0 [LaPlaceThemeMode].
 */
fun AppThemeMode.toLaPlaceThemeMode(): LaPlaceThemeMode = when (this) {
    AppThemeMode.SYSTEM -> LaPlaceThemeMode.SYSTEM
    AppThemeMode.LIGHT -> LaPlaceThemeMode.LIGHT
    AppThemeMode.DARK -> LaPlaceThemeMode.DARK
}

/**
 * Applies LaPlace Design System 3.0 Material 3 theme + dynamic [LocalLaPlaceTokens]
 * from [AppearanceSettings], defaulting to Reader's Ink Indigo signature accent.
 */
@Composable
fun LaPlaceTheme(
    appearance: AppearanceSettings,
    content: @Composable () -> Unit
) {
    SharedLaPlaceTheme(
        accentColorHex = appearance.accentColorHex,
        defaultAccentHex = LaPlacePalettes.READER_DEFAULT_ACCENT_HEX,
        themeMode = appearance.themeMode.toLaPlaceThemeMode(),
        eInkMode = appearance.eInkMode,
        oledTrueDark = appearance.oledTrueDark,
        content = content
    )
}

/**
 * Applies LaPlace Design System 3.0 Material 3 theme + dynamic [LocalLaPlaceTokens].
 */
@Composable
fun LaPlaceTheme(
    accentColorHex: String = LaPlacePalettes.READER_DEFAULT_ACCENT_HEX,
    themeMode: AppThemeMode = AppThemeMode.SYSTEM,
    eInkMode: Boolean = false,
    oledTrueDark: Boolean = false,
    content: @Composable () -> Unit
) {
    SharedLaPlaceTheme(
        accentColorHex = accentColorHex,
        themeMode = themeMode.toLaPlaceThemeMode(),
        eInkMode = eInkMode,
        oledTrueDark = oledTrueDark,
        defaultAccentHex = LaPlacePalettes.READER_DEFAULT_ACCENT_HEX,
        content = content
    )
}

/**
 * Applies tabular numerals (`tnum`) to any numeric [TextStyle].
 */
fun TextStyle.tabular(): TextStyle = sharedTabular()

internal fun resolveEffectiveAccentHex(hex: String): String =
    LaPlacePalettes.resolveAccentKeyOrHex(
        raw = hex,
        defaultHex = LaPlacePalettes.READER_DEFAULT_ACCENT_HEX
    )

internal fun buildLaPlaceTokens(
    accentColorHex: String,
    isDark: Boolean,
    eInkMode: Boolean,
    oledTrueDark: Boolean
): LaPlaceDesignTokens = sharedBuildLaPlaceTokens(
    accentColorHex = accentColorHex,
    isDark = isDark,
    eInkMode = eInkMode,
    oledTrueDark = oledTrueDark,
    defaultAccentHex = LaPlacePalettes.READER_DEFAULT_ACCENT_HEX
)

internal fun buildLaPlaceColorScheme(tokens: LaPlaceDesignTokens): ColorScheme =
    sharedBuildLaPlaceColorScheme(tokens)
