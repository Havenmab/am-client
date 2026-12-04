package com.ljyh.mei.ui.component.player.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import io.github.neoruaa.glasmio.ui.LocalMenuPopoverMotion

@Composable
internal fun PlayerTitleMenuMotion(content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalMenuPopoverMotion provides true, content = content)
}
