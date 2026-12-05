package com.ljyh.mei.ui.navigation

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.screen.Index
import com.ljyh.mei.ui.screen.Screen
import io.github.neoruaa.glasmio.core.IosPageHorizontalPadding
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioNavigationBarWithTrailingItem
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioTabItem
import io.github.neoruaa.glasmio.ui.NavigationBarSurfaceHeight

/** Distance from the safe-area top to the first row of page content below the title row. */
internal val MeiloXPageTopInset = 72.dp

/**
 * True while the phone-width top tab bar is on screen. Pages and the title row reserve their space
 * only then, so a hidden bar (search destination, selection toolbar, regular width) leaves no blank
 * strip above the content.
 */
internal val LocalTopNavigationBarVisible = compositionLocalOf { false }

/**
 * Height the top tab row reserves above the navigation scaffold, including the gap to the title
 * row. The row itself is drawn over that space, so its capsules start below the status bar while
 * the scaffold keeps the status-bar offset it already adds for the title row.
 */
internal val MeiloXTopNavigationBarInset = NavigationBarSurfaceHeight + 8.dp

/**
 * Phone-width primary navigation: the contiguous tab capsule with its trailing search control on
 * the left, then the account entry pinned to the screen's right edge on the same row. The regular
 * width host uses Glasmio's centered tab bar instead because four text labels do not fit between
 * the title bar's action groups on a phone.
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
    val nav = LocalNavController.current
    val accountLabel = stringResource(R.string.settings_account)
    val restingProgress = remember { mutableFloatStateOf(0f) }
    val select: (Index) -> Unit = { key -> if (key == searchItem.key) onSearchClick() else onSelected(key) }
    Row(
        modifier = modifier.fillMaxWidth().height(NavigationBarSurfaceHeight)
            .padding(horizontal = IosPageHorizontalPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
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
            modifier = Modifier.weight(1f),
        )
        // The account entry owns the row's trailing edge; the tabs keep everything to its left.
        GlasmioIconButton(
            onClick = { Screen.Setting.navigate(nav) },
            backdrop = backdrop,
            modifier = Modifier.padding(start = 8.dp).semantics { contentDescription = accountLabel },
        ) { SfIcon("person.crop.circle", null) }
    }
}
