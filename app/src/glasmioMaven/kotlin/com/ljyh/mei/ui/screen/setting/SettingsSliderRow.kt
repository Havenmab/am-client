package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.ui.glasmioGroupedListSeparator

@Composable
internal fun SettingsSliderRow(
    title: String,
    symbol: String? = null,
    description: String? = null,
    valueLabel: String? = null,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    slider: @Composable () -> Unit,
) {
    val colors = LocalGlassColors.current
    Column(modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (symbol != null) {
                Box(Modifier.width(30.dp).padding(top = 12.dp).alpha(if (enabled) 1f else 0.4f), contentAlignment = Alignment.Center) {
                    SettingsOptionIcon(symbol)
                }
            }
            Column(
                Modifier.weight(1f)
                    .glasmioGroupedListSeparator(colors.separator)
                    .alpha(if (enabled) 1f else 0.4f)
                    .padding(top = 12.dp)
                    .heightIn(min = if (symbol == null) 0.dp else 24.dp),
                verticalArrangement = Arrangement.Bottom,
            ) {
                if (valueLabel == null) {
                    Text(title, style = IosTypography.body)
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(title, Modifier.weight(1f).padding(end = 12.dp), style = IosTypography.body)
                        Text(valueLabel, style = IosTypography.subheadline, color = colors.secondaryContent)
                    }
                }
                if (description != null) {
                    Text(description, style = IosTypography.subheadline, color = colors.secondaryContent)
                }
            }
        }
        Box(Modifier.fillMaxWidth()) {
            slider()
        }
    }
}
