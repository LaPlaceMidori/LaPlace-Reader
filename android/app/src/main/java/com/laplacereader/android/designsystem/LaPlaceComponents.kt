package com.laplacereader.android.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.laplace.ui.components.LaPlaceCard as SharedLaPlaceCard
import com.laplace.ui.components.LaPlaceChip as SharedLaPlaceChip
import com.laplace.ui.components.LaPlaceCircleIconBadge as SharedLaPlaceCircleIconBadge
import com.laplace.ui.components.LaPlaceColorSwatchRow as SharedLaPlaceColorSwatchRow
import com.laplace.ui.components.LaPlaceConfirmDialog as SharedLaPlaceConfirmDialog
import com.laplace.ui.components.LaPlaceDivider as SharedLaPlaceDivider
import com.laplace.ui.components.LaPlaceEmptyState as SharedLaPlaceEmptyState
import com.laplace.ui.components.LaPlaceFilterChip as SharedLaPlaceFilterChip
import com.laplace.ui.components.LaPlaceIconSlider as SharedLaPlaceIconSlider
import com.laplace.ui.components.LaPlaceListRow as SharedLaPlaceListRow
import com.laplace.ui.components.LaPlaceModalSheet as SharedLaPlaceModalSheet
import com.laplace.ui.components.LaPlacePrimaryButton as SharedLaPlacePrimaryButton
import com.laplace.ui.components.LaPlaceProgressBar as SharedLaPlaceProgressBar
import com.laplace.ui.components.LaPlaceRadioDialog as SharedLaPlaceRadioDialog
import com.laplace.ui.components.LaPlaceSearchBar as SharedLaPlaceSearchBar
import com.laplace.ui.components.LaPlaceSecondaryButton as SharedLaPlaceSecondaryButton
import com.laplace.ui.components.LaPlaceSectionHeader as SharedLaPlaceSectionHeader
import com.laplace.ui.components.LaPlaceSectionLabel as SharedLaPlaceSectionLabel
import com.laplace.ui.components.LaPlaceSegmentedBar as SharedLaPlaceSegmentedBar
import com.laplace.ui.components.LaPlaceSegmentedRow as SharedLaPlaceSegmentedRow
import com.laplace.ui.components.LaPlaceSheetActionRow as SharedLaPlaceSheetActionRow
import com.laplace.ui.components.LaPlaceSliderRow as SharedLaPlaceSliderRow
import com.laplace.ui.components.LaPlaceSwitchRow as SharedLaPlaceSwitchRow
import com.laplace.ui.components.LaPlaceToastHost as SharedLaPlaceToastHost
import com.laplace.ui.components.LocalToastController as SharedLocalToastController
import com.laplace.ui.components.rememberToastController as sharedRememberToastController

/**
 * Thin LDS 3.0 bridge re-exporting shared UI components from `:laplace-ui`
 * (`com.laplace.ui.components.*`) into `com.laplacereader.android.designsystem`.
 */

@Composable
fun LaPlaceCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    containerColor: Color = LocalLaPlaceTokens.current.surfaceCard,
    contentColor: Color = LocalLaPlaceTokens.current.textPrimary,
    shape: Shape = RoundedCornerShape(LaPlaceRadius.Card),
    border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(LaPlaceSpacing.lg),
    content: @Composable ColumnScope.() -> Unit
) {
    SharedLaPlaceCard(
        modifier = modifier,
        onClick = onClick,
        containerColor = containerColor,
        contentColor = contentColor,
        shape = shape,
        border = border,
        contentPadding = contentPadding,
        content = content
    )
}

@Composable
fun LaPlaceDivider(
    modifier: Modifier = Modifier,
    color: Color = LocalLaPlaceTokens.current.hairline
) {
    SharedLaPlaceDivider(
        modifier = modifier,
        color = color
    )
}

@Composable
fun LaPlaceProgressBar(
    progress: Float,
    modifier: Modifier = Modifier,
    height: Dp = 4.dp,
    color: Color = LocalLaPlaceTokens.current.accent,
    trackColor: Color = LocalLaPlaceTokens.current.surfaceInset
) {
    SharedLaPlaceProgressBar(
        progress = progress,
        modifier = modifier,
        height = height,
        color = color,
        trackColor = trackColor
    )
}

@Composable
fun LaPlaceSectionLabel(
    title: String,
    modifier: Modifier = Modifier
) {
    SharedLaPlaceSectionLabel(
        title = title,
        modifier = modifier
    )
}

@Composable
fun LaPlaceListRow(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    destructive: Boolean = false
) {
    SharedLaPlaceListRow(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        leading = leading,
        trailing = trailing,
        onClick = onClick,
        enabled = enabled,
        destructive = destructive
    )
}

@Composable
fun LaPlaceSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    leading: (@Composable () -> Unit)? = null,
    enabled: Boolean = true
) {
    SharedLaPlaceSwitchRow(
        title = title,
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        subtitle = subtitle,
        leading = leading,
        enabled = enabled
    )
}

@Composable
fun LaPlaceCircleIconBadge(
    icon: ImageVector,
    containerColor: Color,
    contentColor: Color,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    iconSize: Dp = 20.dp
) {
    SharedLaPlaceCircleIconBadge(
        icon = icon,
        containerColor = containerColor,
        contentColor = contentColor,
        modifier = modifier,
        size = size,
        iconSize = iconSize
    )
}

@Composable
fun LaPlacePrimaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    loading: Boolean = false,
    destructive: Boolean = false,
    shape: Shape = RoundedCornerShape(LaPlaceRadius.Control),
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 12.dp)
) {
    SharedLaPlacePrimaryButton(
        label = label,
        onClick = onClick,
        modifier = modifier,
        icon = icon,
        enabled = enabled,
        loading = loading,
        destructive = destructive,
        shape = shape,
        contentPadding = contentPadding
    )
}

@Composable
fun LaPlaceSecondaryButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    destructive: Boolean = false,
    shape: Shape = RoundedCornerShape(LaPlaceRadius.Control),
    contentPadding: PaddingValues = PaddingValues(horizontal = 18.dp, vertical = 12.dp)
) {
    SharedLaPlaceSecondaryButton(
        label = label,
        onClick = onClick,
        modifier = modifier,
        icon = icon,
        enabled = enabled,
        destructive = destructive,
        shape = shape,
        contentPadding = contentPadding
    )
}

@Composable
fun LaPlaceSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "搜索",
    onSearch: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    SharedLaPlaceSearchBar(
        query = query,
        onQueryChange = onQueryChange,
        modifier = modifier,
        placeholder = placeholder,
        onSearch = onSearch,
        focusRequester = focusRequester,
        leading = leading,
        trailing = trailing
    )
}

@Composable
fun LaPlaceModalSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    SharedLaPlaceModalSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        title = title,
        content = content
    )
}

@Composable
fun LaPlaceSheetActionRow(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    trailingText: String? = null
) {
    SharedLaPlaceSheetActionRow(
        icon = icon,
        label = label,
        onClick = onClick,
        modifier = modifier,
        destructive = destructive,
        trailingText = trailingText
    )
}

@Composable
fun <T> LaPlaceRadioDialog(
    title: String,
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit
) {
    SharedLaPlaceRadioDialog(
        title = title,
        options = options,
        selected = selected,
        labelOf = labelOf,
        onSelect = onSelect,
        onDismiss = onDismiss
    )
}

@Composable
fun LaPlaceConfirmDialog(
    title: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    message: String? = null,
    cancelLabel: String = "取消",
    destructive: Boolean = false
) {
    SharedLaPlaceConfirmDialog(
        title = title,
        confirmLabel = confirmLabel,
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        message = message,
        cancelLabel = cancelLabel,
        destructive = destructive
    )
}

@Composable
fun LaPlaceIconSlider(
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    onValueChange: (Float) -> Unit,
    leadingIcon: ImageVector,
    trailingIcon: ImageVector,
    modifier: Modifier = Modifier,
    step: Float = 0f,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true
) {
    SharedLaPlaceIconSlider(
        value = value,
        valueRange = valueRange,
        onValueChange = onValueChange,
        leadingIcon = leadingIcon,
        trailingIcon = trailingIcon,
        modifier = modifier,
        step = step,
        onValueChangeFinished = onValueChangeFinished,
        enabled = enabled
    )
}

@Composable
fun LaPlaceSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    SharedLaPlaceSectionHeader(
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        icon = icon,
        trailing = trailing
    )
}

@Composable
fun LaPlaceSliderRow(
    title: String,
    valueText: String,
    value: Float,
    valueRange: ClosedFloatingPointRange<Float>,
    step: Float = 0f,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
    labelWidth: Dp = 84.dp,
    valueWidth: Dp = 58.dp
) {
    SharedLaPlaceSliderRow(
        title = title,
        valueText = valueText,
        value = value,
        valueRange = valueRange,
        step = step,
        onValueChange = onValueChange,
        modifier = modifier,
        onValueChangeFinished = onValueChangeFinished,
        enabled = enabled,
        labelWidth = labelWidth,
        valueWidth = valueWidth
    )
}

@Composable
fun LaPlaceSliderRow(
    title: String,
    valueText: String,
    value: Double,
    valueRange: ClosedFloatingPointRange<Double>,
    step: Double = 0.0,
    onValueChange: (Double) -> Unit,
    modifier: Modifier = Modifier,
    onValueChangeFinished: (() -> Unit)? = null,
    enabled: Boolean = true,
    labelWidth: Dp = 84.dp,
    valueWidth: Dp = 58.dp
) {
    SharedLaPlaceSliderRow(
        title = title,
        valueText = valueText,
        value = value,
        valueRange = valueRange,
        step = step,
        onValueChange = onValueChange,
        modifier = modifier,
        onValueChangeFinished = onValueChangeFinished,
        enabled = enabled,
        labelWidth = labelWidth,
        valueWidth = valueWidth
    )
}

@Composable
fun <T> LaPlaceSegmentedRow(
    options: List<T>,
    selected: T,
    labelOf: (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    iconOf: ((T) -> ImageVector?)? = null,
    enabled: Boolean = true
) {
    SharedLaPlaceSegmentedRow(
        options = options,
        selected = selected,
        labelOf = labelOf,
        onSelect = onSelect,
        modifier = modifier,
        iconOf = iconOf,
        enabled = enabled
    )
}

@Composable
fun <T> LaPlaceSegmentedBar(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    SharedLaPlaceSegmentedBar(
        options = options,
        selected = selected,
        onSelect = onSelect,
        modifier = modifier,
        enabled = enabled
    )
}

@Composable
fun LaPlaceColorSwatchRow(
    selectedHex: String,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier,
    colors: List<String> = LaPlacePalettes.accentPresets.map { "#${it.hex}" },
    swatchSize: Dp = 32.dp
) {
    SharedLaPlaceColorSwatchRow(
        selectedHex = selectedHex,
        onSelect = onSelect,
        modifier = modifier,
        colors = colors,
        swatchSize = swatchSize
    )
}

@Composable
fun LaPlaceChip(
    label: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    dotColor: Color? = null,
    containerColor: Color = LocalLaPlaceTokens.current.surfaceInset,
    contentColor: Color = LocalLaPlaceTokens.current.textSecondary,
    onClick: (() -> Unit)? = null
) {
    SharedLaPlaceChip(
        label = label,
        modifier = modifier,
        icon = icon,
        dotColor = dotColor,
        containerColor = containerColor,
        contentColor = contentColor,
        onClick = onClick
    )
}

@Composable
fun LaPlaceFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    leadingIcon: ImageVector? = null,
    dotColor: Color? = null,
    count: Int? = null,
    enabled: Boolean = true
) {
    SharedLaPlaceFilterChip(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        leadingIcon = leadingIcon,
        dotColor = dotColor,
        count = count,
        enabled = enabled
    )
}

@Composable
fun LaPlaceEmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    isLoading: Boolean = false
) {
    SharedLaPlaceEmptyState(
        icon = icon,
        title = title,
        modifier = modifier,
        subtitle = subtitle,
        actionLabel = actionLabel,
        onAction = onAction,
        isLoading = isLoading
    )
}

// MARK: - Toast / Snackbar System (Shared LDS 3.0)

typealias ToastKind = com.laplace.ui.components.ToastKind
typealias ToastMessage = com.laplace.ui.components.ToastMessage
typealias ToastController = com.laplace.ui.components.ToastController

/**
 * Re-exported CompositionLocal referencing the exact shared [com.laplace.ui.components.LocalToastController].
 */
val LocalToastController: ProvidableCompositionLocal<ToastController> = SharedLocalToastController

@Composable
fun rememberToastController(): ToastController = sharedRememberToastController()

@Composable
fun LaPlaceToastHost(
    controller: ToastController,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.BottomCenter
) {
    SharedLaPlaceToastHost(
        controller = controller,
        modifier = modifier,
        alignment = alignment
    )
}
