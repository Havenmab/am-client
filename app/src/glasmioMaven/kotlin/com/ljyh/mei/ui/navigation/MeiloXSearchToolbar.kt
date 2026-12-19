package com.ljyh.mei.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.ui.GlasmioSearchToolbar

@Composable
internal fun searchToolbarSurfaceHeight(): Dp = 48.dp

@Composable
internal fun MeiloXSearchToolbar(
    query: TextFieldValue,
    onQueryChange: (TextFieldValue) -> Unit,
    onSearch: (String) -> Unit,
    onCancel: () -> Unit,
    cancelLabel: String,
    placeholder: String,
    focusRequester: FocusRequester,
    autoFocus: Boolean,
    @Suppress("UNUSED_PARAMETER") topAligned: Boolean,
    modifier: Modifier,
) = GlasmioSearchToolbar(
    query = query,
    onQueryChange = onQueryChange,
    onSearch = onSearch,
    onCancel = onCancel,
    cancelLabel = cancelLabel,
    placeholder = placeholder,
    focusRequester = focusRequester,
    autoFocus = autoFocus,
    modifier = modifier,
)
