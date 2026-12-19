package com.ljyh.mei.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Dp
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.scaffold.GlasmioNavigationBarWithTrailingItem
import io.github.neoruaa.glasmio.ui.GlasmioTabItem

internal data class HorizontalBottomBarDimensions(val height: Dp, val sideMargin: Dp)

@Composable
internal fun horizontalBottomBarDimensions(): HorizontalBottomBarDimensions? = null

@Composable
internal fun <T> MeiloXBottomNavigationBar(
    @Suppress("UNUSED_PARAMETER") horizontal: Boolean,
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
    @Suppress("UNUSED_PARAMETER") horizontalAccessorySpace: Dp,
    @Suppress("UNUSED_PARAMETER") onExpandedMainWidthChanged: ((Int) -> Unit)?,
    modifier: Modifier,
) = GlasmioNavigationBarWithTrailingItem(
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
    modifier = modifier,
)
