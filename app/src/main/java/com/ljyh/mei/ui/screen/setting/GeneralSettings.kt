package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.constants.AppAppearance
import com.ljyh.mei.constants.AppAppearanceKey
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import io.github.neoruaa.glasmio.ui.GlasmioPopUpButton
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.utils.rememberEnumPreference

@Composable
fun GeneralSettings() {
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val (appearance, setAppearance) = rememberEnumPreference(AppAppearanceKey, AppAppearance.System)

    MeiloXPinnedListPage(
        title = stringResource(R.string.general_settings),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            SettingsGroup(stringResource(R.string.general_appearance)) {
                GeneralChoice(
                    title = stringResource(R.string.general_theme),
                    systemName = when (appearance) {
                        AppAppearance.System -> "circle.lefthalf.filled"
                        AppAppearance.Light -> "sun.max.fill"
                        AppAppearance.Dark -> "moon.fill"
                    },
                    selected = appearance,
                    values = AppAppearance.entries,
                    valueLabel = { themeLabel(it) },
                    onSelected = setAppearance,
                )
                Text(
                    stringResource(R.string.general_theme_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(14.dp),
                )
            }
        }
        item {
            SettingsGroup(stringResource(R.string.settings_application)) {
                GlasmioListRow(
                    title = stringResource(R.string.source_management),
                    systemName = "music.note.list",
                    onClick = { Screen.SourceManagement.navigate(navController) },
                )
                GlasmioListRow(
                    title = stringResource(R.string.mcp_title),
                    systemName = "server.rack",
                    onClick = { Screen.LocalMcpSettings.navigate(navController) },
                )
            }
        }
    }
}

@Composable
private fun <T> GeneralChoice(
    title: String,
    systemName: String,
    selected: T,
    values: List<T>,
    valueLabel: @Composable (T) -> String,
    onSelected: (T) -> Unit,
    enabled: Boolean = true,
) {
    SettingsCard(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SfIcon(systemName, null)
            Text(title, modifier = Modifier.weight(1f).padding(horizontal = 13.dp, vertical = 14.dp))
            GlasmioPopUpButton(
                selected = selected,
                items = values,
                onSelected = onSelected,
                label = valueLabel,
                enabled = enabled,
            )
        }
    }
}

@Composable
private fun themeLabel(appearance: AppAppearance): String = stringResource(
    when (appearance) {
        AppAppearance.System -> R.string.general_theme_system
        AppAppearance.Light -> R.string.general_theme_light
        AppAppearance.Dark -> R.string.general_theme_dark
    },
)
