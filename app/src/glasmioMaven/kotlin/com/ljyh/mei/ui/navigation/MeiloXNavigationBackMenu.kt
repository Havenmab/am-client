package com.ljyh.mei.ui.navigation

import androidx.compose.runtime.Composable
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.scaffold.GlasmioHeaderSpec

internal const val SupportsNavigationBackHistory = false

// The published Glasmio 0.1.6 API predates the Back history component.
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun MeiloXNavigationBackMenu(
    navigator: MeiNavigator,
    headers: MeiloXPageHeaders,
    backdrop: Backdrop,
    content: @Composable ((Any) -> GlasmioHeaderSpec) -> Unit,
) {
    content { headers.entry(it).spec }
}
