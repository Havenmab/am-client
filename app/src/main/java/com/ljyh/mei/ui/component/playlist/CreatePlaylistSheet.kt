package com.ljyh.mei.ui.component.playlist

import com.ljyh.mei.ui.component.sheet.SheetFooterButtonSpacing
import androidx.compose.foundation.layout.fillMaxSize
import com.ljyh.mei.ui.component.sheet.MeiloXSheetFooterLayout
import com.ljyh.mei.ui.component.sheet.SheetCardGroupSpacing
import com.ljyh.mei.ui.component.sheet.MeiloXBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioButtonSize
import io.github.neoruaa.glasmio.core.LocalGlassColors
import com.ljyh.mei.ui.component.sheet.rememberMeiloXSheetScrollEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import io.github.neoruaa.glasmio.ui.GlasmioSheetTopToolbar
import io.github.neoruaa.glasmio.ui.GlasmioSheetToolbarButton
import com.ljyh.mei.ui.component.sheet.rememberMeiloXSheetDismissal
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import com.ljyh.mei.ui.component.MeiloXSwitch
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioTextField
import io.github.neoruaa.glasmio.icons.SfIcon

@Composable
fun CreatePlaylistSheet(
    title: String? = null,
    defaultText: String = "",
    defaultHidden: Boolean = false,
    onDismiss: () -> Unit,
    onConfirm: (text: String, privacy: Boolean) -> Unit,
) {
    var text by remember { mutableStateOf(defaultText) }
    var isPrivate by remember { mutableStateOf(defaultHidden) }
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val dismissal = rememberMeiloXSheetDismissal(onDismiss)
    val scrollState = rememberScrollState()
    val scrollProgress = rememberMeiloXSheetScrollEdge(scrollState)
    val sheetTitle = title ?: stringResource(R.string.create_playlist_title)
    val submit = {
        text.trim().takeIf(String::isNotEmpty)?.let {
            val privacy = isPrivate
            focusManager.clearFocus()
            dismissal.requestDismiss { onConfirm(it, privacy) }
        }
        Unit
    }

    LaunchedEffect(Unit) {
        runCatching { focusRequester.requestFocus() }
    }

    MeiloXBottomSheet(
        onDismissRequest = dismissal::onDismissed,
        sheetState = dismissal.state,
        skipPartiallyExpanded = false,
        fitContent = false,
        title = sheetTitle,
        contentWindowInsets = { WindowInsets.statusBars.union(WindowInsets.ime) },
        topBarBlurProgress = scrollProgress,
        topBar = {
            GlasmioSheetTopToolbar(sheetTitle, actions = {
                GlasmioSheetToolbarButton(onClick = { dismissal.requestDismiss() }) {
                    SfIcon("xmark", stringResource(R.string.cancel))
                }
            })
        },
    ) {
        MeiloXSheetFooterLayout(footer = {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(SheetFooterButtonSpacing),
            ) {
                GlasmioButton(
                    onClick = { dismissal.requestDismiss() },
                    modifier = Modifier.weight(1f),
                    size = GlasmioButtonSize.Large,
                ) {
                    Text(stringResource(R.string.cancel))
                }
                GlasmioButton(
                    onClick = submit,
                    modifier = Modifier.weight(1f),
                    enabled = text.isNotBlank(),
                    size = GlasmioButtonSize.Large,
                    emphasis = GlassEmphasis.Prominent,
                ) {
                    Text(stringResource(R.string.done))
                }
            }
        }) { padding ->
            Column(
                modifier = Modifier.fillMaxSize().verticalScroll(scrollState).padding(padding),
                verticalArrangement = Arrangement.spacedBy(SheetCardGroupSpacing),
            ) {
                GlasmioGroupedList {
                    GlasmioTextField(
                        value = text,
                        onValueChange = { if (it.length <= 20) text = it },
                        modifier = Modifier.focusRequester(focusRequester),
                        placeholder = stringResource(R.string.playlist_name_placeholder),
                        trailing = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    "${text.length}/20",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = LocalGlassColors.current.secondaryContent,
                                )
                                if (text.isNotEmpty()) {
                                    GlasmioIconButton(onClick = { text = "" }, modifier = Modifier.size(34.dp)) {
                                        SfIcon("xmark", stringResource(R.string.clear), size = 16.dp)
                                    }
                                }
                            }
                        },
                    )
                }

                GlasmioGroupedList {
                    GlasmioListRow(
                        title = stringResource(R.string.private_playlist_toggle),
                        subtitle = stringResource(if (isPrivate) R.string.private_playlist_only_me else R.string.private_playlist_everyone),
                        systemName = if (isPrivate) "lock.iphone" else "globe",
                        showTopSeparator = false,
                        onClick = { isPrivate = !isPrivate },
                        trailing = { MeiloXSwitch(checked = isPrivate, onCheckedChange = { isPrivate = it }) },
                    )
                }
            }
        }
    }
}
