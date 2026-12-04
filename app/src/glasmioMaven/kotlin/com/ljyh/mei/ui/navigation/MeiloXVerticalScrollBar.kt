package com.ljyh.mei.ui.navigation

import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

// The published scaffold does not expose a draggable scroll bar yet.
@Suppress("UNUSED_PARAMETER")
@Composable
internal fun MeiloXVerticalScrollBar(
    state: ScrollableState,
    modifier: Modifier = Modifier,
    trackPadding: PaddingValues = PaddingValues(0.dp),
) = Unit
