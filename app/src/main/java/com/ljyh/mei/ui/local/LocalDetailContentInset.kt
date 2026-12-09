package com.ljyh.mei.ui.local

import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * The horizontal inset a detail page's list applies to every item it hosts.
 *
 * A detail page pads its list so the tracks line up under the title, but a shelf row has to run to the
 * screen's edges: its cards must pass that inset while it scrolls. Shelves widen themselves through this
 * inset instead of being clipped at it, and the page keeps its own items where they belong.
 */
val LocalDetailContentInset = staticCompositionLocalOf<Dp> { 0.dp }
