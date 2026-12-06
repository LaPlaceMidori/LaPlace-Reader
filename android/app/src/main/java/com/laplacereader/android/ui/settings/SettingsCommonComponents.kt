package com.laplacereader.android.ui.settings

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.laplacereader.android.designsystem.LaPlaceDivider
import com.laplacereader.android.designsystem.LaPlaceRadius
import com.laplacereader.android.designsystem.LocalLaPlaceTokens
import com.laplacereader.core.config.LogLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Clean Pixel-style hairline divider separating groups inside Settings sub-pages.
 */
@Composable
internal fun SettingsSubDivider(
    modifier: Modifier = Modifier,
    horizontalInset: Boolean = false
) {
    LaPlaceDivider(
        modifier = modifier.padding(
            horizontal = if (horizontalInset) 16.dp else 0.dp,
            vertical = 8.dp
        )
    )
}

/**
 * Subtle right chevron used on Settings rows that push a nested view or action sheet.
 */
@Composable
internal fun SettingsChevron(modifier: Modifier = Modifier) {
    val tokens = LocalLaPlaceTokens.current
    Icon(
        imageVector = Icons.Rounded.ChevronRight,
        contentDescription = null,
        tint = tokens.textSecondary,
        modifier = modifier.size(22.dp)
    )
}

/**
 * Clean Material 3 single-choice radio row for ModalBottomSheet pickers (56dp height).
 */
@Composable
internal fun SettingsSheetRadioRow(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    radioAtEnd: Boolean = false
) {
    val tokens = LocalLaPlaceTokens.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .selectable(
                selected = selected,
                role = Role.RadioButton,
                onClick = onClick
            )
            .padding(horizontal = 24.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        if (!radioAtEnd) {
            RadioButton(
                selected = selected,
                onClick = null,
                colors = RadioButtonDefaults.colors(
                    selectedColor = tokens.accent,
                    unselectedColor = tokens.textSecondary
                )
            )
        }
        if (leading != null) {
            Box(contentAlignment = Alignment.Center) {
                leading()
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyLarge,
                color = tokens.textPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = tokens.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (radioAtEnd) {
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
}

/**
 * Clean Material 3 outlined text field for modal sheet editors.
 */
@Composable
internal fun SettingsOutlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    singleLine: Boolean = true,
    minLines: Int = 1,
    maxLines: Int = if (singleLine) 1 else 6,
    monospace: Boolean = false,
    enabled: Boolean = true,
    isError: Boolean = false,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingIcon: (@Composable () -> Unit)? = null
) {
    val tokens = LocalLaPlaceTokens.current
    val baseStyle = MaterialTheme.typography.bodyLarge.let {
        if (monospace) it.copy(fontFamily = FontFamily.Monospace) else it
    }
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        textStyle = baseStyle,
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it, color = tokens.textTertiary) } },
        isError = isError,
        singleLine = singleLine,
        minLines = minLines,
        maxLines = maxLines,
        shape = RoundedCornerShape(LaPlaceRadius.Control),
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        trailingIcon = trailingIcon,
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = tokens.accent,
            unfocusedBorderColor = if (tokens.isEInk) tokens.hairline else MaterialTheme.colorScheme.outline,
            focusedLabelColor = tokens.accent,
            unfocusedLabelColor = tokens.textSecondary,
            cursorColor = tokens.accent,
            focusedTextColor = tokens.textPrimary,
            unfocusedTextColor = tokens.textPrimary,
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent
        )
    )
}

/**
 * Clean Material 3 secret / password field with inline visibility toggle.
 */
@Composable
internal fun SettingsSecretOutlinedField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    enabled: Boolean = true
) {
    val tokens = LocalLaPlaceTokens.current
    var visible by remember { mutableStateOf(false) }

    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        textStyle = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
        label = { Text(label) },
        placeholder = placeholder?.let { { Text(it, color = tokens.textTertiary) } },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    imageVector = if (visible) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility,
                    contentDescription = if (visible) "隐藏" else "显示",
                    tint = tokens.textSecondary,
                    modifier = Modifier.size(20.dp)
                )
            }
        },
        shape = RoundedCornerShape(LaPlaceRadius.Control),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = tokens.accent,
            unfocusedBorderColor = if (tokens.isEInk) tokens.hairline else MaterialTheme.colorScheme.outline,
            focusedLabelColor = tokens.accent,
            unfocusedLabelColor = tokens.textSecondary,
            cursorColor = tokens.accent,
            focusedTextColor = tokens.textPrimary,
            unfocusedTextColor = tokens.textPrimary,
            focusedContainerColor = Color.Transparent,
            unfocusedContainerColor = Color.Transparent
        )
    )
}

/**
 * Native Material 3 tonal pill button (e.g. "立即同步", "试听").
 */
@Composable
internal fun SettingsTonalPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false
) {
    val tokens = LocalLaPlaceTokens.current
    val bg = if (tokens.isEInk) tokens.surfaceCanvas else tokens.accentContainer
    val fg = if (tokens.isEInk) tokens.textPrimary else tokens.onAccentContainer
    val border = if (tokens.isEInk) BorderStroke(1.25.dp, tokens.hairline) else null

    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.heightIn(min = 44.dp),
        shape = CircleShape,
        border = border,
        colors = ButtonDefaults.buttonColors(
            containerColor = bg,
            contentColor = fg,
            disabledContainerColor = tokens.surfaceInset,
            disabledContentColor = tokens.textTertiary
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            hoveredElevation = 0.dp
        ),
        contentPadding = PaddingValues(
            start = if (icon != null || loading) 18.dp else 24.dp,
            end = 24.dp,
            top = 10.dp,
            bottom = 10.dp
        )
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = fg,
                strokeWidth = 2.dp
            )
            Spacer(modifier = Modifier.width(8.dp))
        } else if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Native Material 3 filled pill button for modal sheet confirmation (e.g. "保存").
 */
@Composable
internal fun SettingsFilledPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false
) {
    val tokens = LocalLaPlaceTokens.current
    Button(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.heightIn(min = 44.dp),
        shape = CircleShape,
        colors = ButtonDefaults.buttonColors(
            containerColor = tokens.accent,
            contentColor = tokens.onAccent,
            disabledContainerColor = tokens.surfaceInset,
            disabledContentColor = tokens.textTertiary
        ),
        elevation = ButtonDefaults.buttonElevation(
            defaultElevation = 0.dp,
            pressedElevation = 0.dp,
            hoveredElevation = 0.dp
        ),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp)
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = tokens.onAccent,
                strokeWidth = 2.dp
            )
            Spacer(modifier = Modifier.width(8.dp))
        } else if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Native Material 3 outlined pill button (e.g. "测试" inside WebDAV / Proxy sheets).
 */
@Composable
internal fun SettingsOutlinedPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    destructive: Boolean = false
) {
    val tokens = LocalLaPlaceTokens.current
    val fg = when {
        !enabled -> tokens.textTertiary
        destructive -> tokens.resolveTint(tokens.danger)
        else -> tokens.accent
    }
    val borderColor = when {
        tokens.isEInk -> tokens.hairline
        destructive -> tokens.danger.copy(alpha = 0.5f)
        else -> MaterialTheme.colorScheme.outline
    }
    OutlinedButton(
        onClick = onClick,
        enabled = enabled && !loading,
        modifier = modifier.heightIn(min = 44.dp),
        shape = CircleShape,
        border = BorderStroke(if (tokens.isEInk) 1.25.dp else 1.dp, borderColor),
        colors = ButtonDefaults.outlinedButtonColors(
            contentColor = fg,
            disabledContentColor = tokens.textTertiary
        ),
        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp)
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                color = fg,
                strokeWidth = 2.dp
            )
            Spacer(modifier = Modifier.width(8.dp))
        } else if (icon != null) {
            Icon(imageVector = icon, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(modifier = Modifier.width(8.dp))
        }
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * Lightweight local UI preferences for v2 Settings toggles that live purely in the app layer.
 */
internal object SettingsUiPrefs {
    private const val PREFS_NAME = "com.laplacereader.settings.ui"
    private const val KEY_SYNC_WIFI_ONLY = "sync_wifi_only"
    private const val KEY_TTS_BACKGROUND_PLAY = "tts_background_play"
    private const val KEY_TTS_SLEEP_MINUTES = "tts_sleep_minutes"
    private const val KEY_SEARCH_AUTO_INDEX = "search_auto_index"
    private const val KEY_SEARCH_LAST_INDEXED = "search_last_indexed_ms"
    private const val KEY_SEARCH_CLEARED = "search_cleared"
    private const val KEY_NETWORK_TIMEOUT_SEC = "network_timeout_sec"
    private const val KEY_DIAGNOSTICS_LOG_LEVEL = "diagnostics_log_level"

    private fun prefs(context: Context) =
        (context.applicationContext ?: context).getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isSyncWifiOnly(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SYNC_WIFI_ONLY, true)

    fun setSyncWifiOnly(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SYNC_WIFI_ONLY, enabled).apply()
    }

    fun isTtsBackgroundPlay(context: Context): Boolean =
        prefs(context).getBoolean(KEY_TTS_BACKGROUND_PLAY, true)

    fun setTtsBackgroundPlay(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_TTS_BACKGROUND_PLAY, enabled).apply()
    }

    fun getTtsSleepMinutes(context: Context): Int =
        prefs(context).getInt(KEY_TTS_SLEEP_MINUTES, 0)

    fun setTtsSleepMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(KEY_TTS_SLEEP_MINUTES, minutes).apply()
    }

    fun isSearchAutoIndex(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SEARCH_AUTO_INDEX, true)

    fun setSearchAutoIndex(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_SEARCH_AUTO_INDEX, enabled).apply()
    }

    fun getSearchLastIndexedMillis(context: Context): Long =
        prefs(context).getLong(KEY_SEARCH_LAST_INDEXED, 0L)

    fun setSearchLastIndexedMillis(context: Context, millis: Long) {
        prefs(context).edit().putLong(KEY_SEARCH_LAST_INDEXED, millis).apply()
    }

    fun isSearchIndexCleared(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SEARCH_CLEARED, false)

    fun setSearchIndexCleared(context: Context, cleared: Boolean) {
        prefs(context).edit().putBoolean(KEY_SEARCH_CLEARED, cleared).apply()
    }

    fun getNetworkTimeoutSeconds(context: Context): Int =
        prefs(context).getInt(KEY_NETWORK_TIMEOUT_SEC, 30)

    fun setNetworkTimeoutSeconds(context: Context, seconds: Int) {
        prefs(context).edit().putInt(KEY_NETWORK_TIMEOUT_SEC, seconds).apply()
    }

    fun getDiagnosticsLogLevel(context: Context): LogLevel {
        val raw = prefs(context).getString(KEY_DIAGNOSTICS_LOG_LEVEL, LogLevel.INFO.rawValue)
        return LogLevel.entries.firstOrNull { it.rawValue.equals(raw, ignoreCase = true) } ?: LogLevel.INFO
    }

    fun setDiagnosticsLogLevel(context: Context, level: LogLevel) {
        prefs(context).edit().putString(KEY_DIAGNOSTICS_LOG_LEVEL, level.rawValue).apply()
    }
}

/**
 * Masks sensitive keys while preserving only the trailing 4 characters.
 */
internal fun maskSecretDisplay(secret: String?): String {
    val trimmed = secret?.trim().orEmpty()
    if (trimmed.isEmpty()) return "未设置"
    val suffix = trimmed.takeLast(4)
    return if (trimmed.length > 10 && trimmed.startsWith("sk-", ignoreCase = true)) {
        "sk-••••••••$suffix"
    } else {
        "••••••••$suffix"
    }
}

/**
 * Safely resolves display file name from a SAF [Uri].
 */
internal fun resolveUriDisplayName(context: Context, uri: Uri): String? {
    return runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0) cursor.getString(index) else null
            } else null
        }
    }.getOrNull()
}

/**
 * Streams a SAF [Uri] into an internal app directory and returns the written [File].
 */
internal suspend fun copySafUriToDirectory(
    context: Context,
    uri: Uri,
    destDir: File,
    defaultExtension: String
): File? = withContext(Dispatchers.IO) {
    runCatching {
        if (!destDir.exists()) destDir.mkdirs()
        val rawName = resolveUriDisplayName(context, uri)
            ?.replace(Regex("[^\\p{L}\\p{N}._-]"), "_")
            ?.trim('_', '.')
            ?.takeIf { it.isNotBlank() }
            ?: "import_${System.currentTimeMillis()}.$defaultExtension"
        val finalName = if (rawName.contains('.')) rawName else "$rawName.$defaultExtension"
        val target = File(destDir, finalName)
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output ->
                input.copyTo(output)
            }
        } ?: return@runCatching null
        if (target.length() > 0L) target else {
            runCatching { target.delete() }
            null
        }
    }.getOrNull()
}

/**
 * Reads bounded bytes from a SAF [Uri] (for certificate files).
 */
internal suspend fun readSafUriBytes(
    context: Context,
    uri: Uri,
    maxBytes: Int = 2 * 1024 * 1024
): ByteArray? = withContext(Dispatchers.IO) {
    runCatching {
        context.contentResolver.openInputStream(uri)?.use { input ->
            val bytes = input.readBytes()
            if (bytes.isEmpty() || bytes.size > maxBytes) null else bytes
        }
    }.getOrNull()
}
