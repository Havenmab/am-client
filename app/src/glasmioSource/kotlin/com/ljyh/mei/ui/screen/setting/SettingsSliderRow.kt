package com.ljyh.mei.ui.screen.setting

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.neoruaa.glasmio.ui.GlasmioListRow

@Composable
internal fun SettingsSliderRow(
    title: String,
    symbol: String? = null,
    description: String? = null,
    valueLabel: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    slider: @Composable () -> Unit,
) = GlasmioListRow(
    title = title,
    adjustment = slider,
    modifier = modifier,
    subtitle = description,
    systemName = symbol,
    enabled = enabled,
    detail = valueLabel,
)
