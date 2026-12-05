package com.ljyh.mei.ui.navigation

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.dp
import com.ljyh.mei.ui.screen.Index
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.scaffold.GlasmioNavigationBarWithTrailingItem
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import io.github.neoruaa.glasmio.ui.NavigationBarSurfaceHeight

/** Distance from the safe-area top to the first row of page content below the title row. */
internal val MeiloXPageTopInset = 72.dp

/**
 * True while the phone-width top tab bar is on screen. Pages reserve its height only then, so a
 * hidden bar (search destination, selection toolbar, regular width) leaves no blank strip above
 * the content.
 */
internal val LocalTopNavigationBarVisible = compositionLocalOf { false }

/**
 * Space the top tab bar occupies below the page title row. Portrait pages add it to their top
 * content padding so the bar never covers the first row of content.
 */
internal val MeiloXTopNavigationBarInset = NavigationBarSurfaceHeight + 8.dp

/**
 * Phone-width navigation tabs. The regular-width host uses Glasmio's centered tab bar instead
 * because four text labels do not fit between the title bar's action groups on a phone. The bar
 * rests in its expanded shape; there is no scroll compaction above the page content.
 */
@Composable
internal fun MeiloXTopNavigationBar(
    items: List<GlasmioTabItem<Index>>,
    selectedKey: Index,
    searchItem: GlasmioTabItem<Index>,
    onSelected: (Index) -> Unit,
    onSearchClick: () -> Unit,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
    onSearchBoundsChanged: (Rect) -> Unit = {},
) {
    val restingProgress = remember { mutableFloatStateOf(0f) }
    val select: (Index) -> Unit = { key -> if (key == searchItem.key) onSearchClick() else onSelected(key) }
    GlasmioNavigationBarWithTrailingItem(
        items = items,
        trailingItem = searchItem,
        selectedKey = selectedKey,
        onSelected = select,
        onReselect = select,
        onExpand = {},
        compactProgress = restingProgress,
        backdrop = backdrop,
        onItemBoundsChanged = { key, bounds ->
            if (key == searchItem.key) onSearchBoundsChanged(bounds)
        },
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = IosPageHorizontalPadding),
    )
}
