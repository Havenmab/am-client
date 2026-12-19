package com.ljyh.mei.ui.component.sheet

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.LocalBlurBackdrop
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCanvasBackdrop
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioButtonDefaults
import io.github.neoruaa.glasmio.ui.GlasmioSheetState
import io.github.neoruaa.glasmio.ui.LocalGlasmioSheetContentPadding
import io.github.neoruaa.glasmio.ui.rememberGlasmioSheetState

internal val SheetCardGroupSpacing = 20.dp
internal val SheetFooterButtonSpacing = 10.dp

@Composable
internal fun ColumnScope.MeiloXSheetFooterLayout(
    footer: (@Composable () -> Unit)?,
    footerRows: Int = 1,
    content: @Composable BoxScope.(PaddingValues) -> Unit,
) {
    val sheetPadding = LocalGlasmioSheetContentPadding.current
    val inset = sheetPadding.calculateBottomPadding()
    val margin = 16.dp
    val footerHeight = if (footer == null) 0.dp else {
        GlasmioButtonDefaults.LargeHeight * footerRows + SheetFooterButtonSpacing * (footerRows - 1) + margin
    }
    Box(Modifier.fillMaxWidth().weight(1f)) {
        content(PaddingValues(
            start = margin,
            top = sheetPadding.calculateTopPadding() + 8.dp,
            end = margin,
            bottom = inset + margin + footerHeight,
        ))
        if (footer != null) {
            Box(Modifier.align(Alignment.BottomCenter)
                .padding(bottom = inset + margin)
                .padding(horizontal = margin)
                .fillMaxWidth()) {
                footer()
            }
        }
    }
}

// Nested modals retain their original presenter instead of inheriting a menu-only source.
private val LocalMeiloXSheetPresenterBackdrop = staticCompositionLocalOf<Backdrop?> { null }

/** Keep modal controls on the sheet's neutral material instead of the presenting album/page. */
@Composable
fun MeiloXBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    skipPartiallyExpanded: Boolean = true,
    sheetState: GlasmioSheetState = rememberGlasmioSheetState(skipPartiallyExpanded),
    contentWindowInsets: @Composable () -> WindowInsets = { WindowInsets.statusBars.union(WindowInsets.ime) },
    visible: Boolean = true,
    fitContent: Boolean = false,
    dismissOnClickOutside: Boolean = true,
    dismissOnBackPress: Boolean = true,
    title: String = "Sheet",
    topBar: (@Composable () -> Unit)? = null,
    topBarBlurProgress: Float = 0f,
    content: @Composable ColumnScope.() -> Unit,
) {
    val presenterBackdrop = LocalMeiloXSheetPresenterBackdrop.current ?: LocalBlurBackdrop.current
    CompositionLocalProvider(LocalMeiloXSheetPresenterBackdrop provides presenterBackdrop) {
        GlasmioBottomSheet(
            onDismissRequest = onDismissRequest,
            modifier = modifier,
            skipPartiallyExpanded = skipPartiallyExpanded,
            backdrop = presenterBackdrop,
            sheetState = sheetState,
            contentWindowInsets = contentWindowInsets,
            visible = visible,
            fitContent = fitContent,
            dismissOnClickOutside = dismissOnClickOutside,
            dismissOnBackPress = dismissOnBackPress,
            title = title,
            topBar = topBar?.let { toolbar ->
                {
                    val menuBackdrop = rememberSheetControlBackdrop()
                    // The toolbar keeps Glasmio's body capture. Only its popup menus use this source.
                    CompositionLocalProvider(LocalBlurBackdrop provides menuBackdrop) { toolbar() }
                }
            },
            topBarBlurProgress = topBarBlurProgress,
        ) {
            val controlBackdrop = rememberSheetControlBackdrop()
            CompositionLocalProvider(
                LocalGlassBackdrop provides controlBackdrop,
                LocalBlurBackdrop provides controlBackdrop,
            ) { content() }
        }
    }
}

@Composable
private fun rememberSheetControlBackdrop(): Backdrop {
    val surfaceColor = LocalGlassColors.current.groupedBackground.copy(alpha = 1f)
    return rememberCanvasBackdrop { drawRect(surfaceColor) }
}
