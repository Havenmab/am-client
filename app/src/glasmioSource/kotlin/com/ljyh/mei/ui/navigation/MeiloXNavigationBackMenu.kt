package com.ljyh.mei.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import com.ljyh.mei.R
import com.ljyh.mei.ui.screen.Index
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.scaffold.GlasmioHeaderSpec
import io.github.neoruaa.glasmio.scaffold.GlasmioNavigationBackMenu

internal const val SupportsNavigationBackHistory = true

@Composable
internal fun MeiloXNavigationBackMenu(
    navigator: MeiNavigator,
    headers: MeiloXPageHeaders,
    backdrop: Backdrop,
    content: @Composable ((Any) -> GlasmioHeaderSpec) -> Unit,
) {
    val resources = LocalResources.current
    val stack = navigator.selectedStack
    GlasmioNavigationBackMenu(
        backStack = stack.map(MeiRoute::contentKey),
        pageTitle = { key ->
            val position = stack.indexOfFirst { it.contentKey == key }
            val rootTab = stack.getOrNull(position)?.takeIf(MeiRoute::isTabRoot)?.tab
            headers.historyTitle(key) ?: Index.entries.firstOrNull { it.route == rootTab }
                ?.let { resources.getString(it.labelRes) }
                ?: resources.getString(R.string.navigation_history_page, (position + 1).coerceAtLeast(1))
        },
        onBackStackChange = { retained ->
            stack.firstOrNull { it.contentKey == retained.lastOrNull() }?.let(navigator::popTo)
        },
        backdrop = backdrop,
        backLabel = stringResource(R.string.navigation_back),
    ) { historyAction ->
        content { key ->
            val page = headers.entry(key)
            val spec = page.spec
            if (key !is String || !page.backHistoryEnabled) spec
            else {
                val history = historyAction(key)
                spec.copy(leading = spec.leading.map { group ->
                    if (group.key != "navigation") group
                    else group.copy(actions = group.actions.map { action ->
                        if (action.key != "back") action
                        else action.copy(menuAnchor = history.menuAnchor, onLongClick = history.onLongClick)
                    })
                })
            }
        }
    }
}
