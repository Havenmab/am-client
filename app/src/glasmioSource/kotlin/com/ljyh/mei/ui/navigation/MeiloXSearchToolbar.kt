package com.ljyh.mei.ui.navigation

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import io.github.neoruaa.glasmio.core.LocalGlassDimensions
import io.github.neoruaa.glasmio.ui.GlasmioSearchToolbar

@Composable
internal fun searchToolbarSurfaceHeight(): Dp = LocalGlassDimensions.current.iconButtonSize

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
    topAligned: Boolean,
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
    glassFusion = !topAligned,
    modifier = modifier,
)
