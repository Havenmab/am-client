package com.ljyh.mei.ui.screen.setting

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.preference.GlasmioSwitchPreference
import io.github.neoruaa.glasmio.ui.LocalGlasmioReorderableSeparatorStartOffsetPx

@Composable
internal fun SettingsToggleRow(
    title: String,
    symbol: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    description: String? = null,
    enabled: Boolean = true,
    toggleModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
) {
    GlasmioSwitchPreference(
        modifier = modifier,
        title = { Text(title) },
        description = description,
        icon = symbol?.let { { SettingsOptionIcon(it) } },
        checked = checked,
        onCheckedChange = onCheckedChange,
        isEnabled = enabled,
        switchContentDescription = title,
        switchModifier = toggleModifier,
        switchOnTintColor = LocalGlassColors.current.accent,
    )
}

@Composable
internal fun SettingsReorderableRows(content: @Composable () -> Unit) {
    val iconAndGapPx = with(LocalDensity.current) {
        SettingsOptionIconSize.roundToPx() + SettingsOptionIconGap.roundToPx()
    }
    CompositionLocalProvider(
        LocalGlasmioReorderableSeparatorStartOffsetPx provides iconAndGapPx,
        content = content,
    )
}
