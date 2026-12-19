package com.ljyh.mei.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.scaffold.GlasmioNavigationBarWithTrailingItem
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import io.github.neoruaa.glasmio.ui.LocalEqualHorizontalTabs
import io.github.neoruaa.glasmio.scaffold.GlasmioAdaptiveNavigationDefaults
import io.github.neoruaa.glasmio.scaffold.glasmioNavigationBarStyle
import io.github.neoruaa.glasmio.ui.GlasmioNavigationBarStyle

internal data class HorizontalBottomBarDimensions(val height: Dp, val sideMargin: Dp)

@Composable
internal fun horizontalBottomBarDimensions(): HorizontalBottomBarDimensions? {
    val style = glasmioNavigationBarStyle()
    return if (style == GlasmioNavigationBarStyle.Horizontal) {
        HorizontalBottomBarDimensions(style.surfaceHeight, GlasmioAdaptiveNavigationDefaults.HorizontalLayoutSideMargin)
    } else null
}

@Composable
internal fun <T> MeiloXBottomNavigationBar(
    horizontal: Boolean,
    items: List<GlasmioTabItem<T>>,
    trailingItem: GlasmioTabItem<T>,
    detachTrailingItem: Boolean,
    selectedKey: T,
    onSelected: (T) -> Unit,
    onReselect: (T) -> Unit,
    onExpand: () -> Unit,
    compactProgress: State<Float>,
    backdrop: Backdrop,
    onItemBoundsChanged: (T, Rect) -> Unit,
    horizontalAccessorySpace: Dp,
    onExpandedMainWidthChanged: ((Int) -> Unit)?,
    modifier: Modifier,
) = CompositionLocalProvider(LocalEqualHorizontalTabs provides (horizontal && !detachTrailingItem)) {
    GlasmioNavigationBarWithTrailingItem(
        items = items,
        trailingItem = trailingItem,
        detachTrailingItem = detachTrailingItem,
        selectedKey = selectedKey,
        onSelected = onSelected,
        onReselect = onReselect,
        onExpand = onExpand,
        compactProgress = compactProgress,
        backdrop = backdrop,
        onItemBoundsChanged = onItemBoundsChanged,
        horizontalAccessorySpace = horizontalAccessorySpace,
        onExpandedMainWidthChanged = onExpandedMainWidthChanged,
        modifier = modifier,
        style = if (horizontal) GlasmioNavigationBarStyle.Horizontal else GlasmioNavigationBarStyle.Portrait,
    )
}
