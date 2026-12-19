package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.semantics.Role
import io.github.neoruaa.glasmio.ui.GlasmioCard
import io.github.neoruaa.glasmio.ui.glasmioGroupedListSeparator
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassContentColor
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalPointerSlopOrCancellation
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioGroupedTableFooter
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioPopUpButton
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.core.LocalGlassColors
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.screen.Screen

@Composable
fun SettingScreen() {
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    MeiloXPinnedListPage(
        title = stringResource(R.string.settings),
        bottomPadding = insets.calculateBottomPadding(),
        // A horizontal drag can stay inside a wide row until release. Cancel that tap on
        // the settings root, leaving vertical scrolling and detail-page back gestures to their owners.
        modifier = Modifier.pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                awaitHorizontalPointerSlopOrCancellation(down.id, down.type) { change, _ -> change.consume() }
            }
        },
    ) {
        item {
            SettingsGroup(stringResource(R.string.settings_application)) {
                SettingsEntry(stringResource(R.string.general_settings), "gearshape", false) { Screen.GeneralSettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.settings_appearance), "paintbrush") { Screen.AppearanceSettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.settings_content), "rectangle.grid.1x2") { Screen.ContentSettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.settings_playback), "waveform") { Screen.PlaySettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.lyrics_settings), "quote.bubble") { Screen.LyricsSettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.settings_downloads), "arrow.down.circle") { Screen.DownloadSettings.navigate(navController) }
                SettingsEntry(stringResource(R.string.storage_management), "internaldrive.fill") { Screen.StorageManagement.navigate(navController) }
                SettingsEntry(stringResource(R.string.apple_music_account), "person.crop.circle") {
                    Screen.AppleMusicAccount.navigate(navController)
                }
            }
        }
        item("information") {
            SettingsGroup(stringResource(R.string.settings_information)) {
                SettingsEntry(stringResource(R.string.settings_about), "info.circle", false) { Screen.About.navigate(navController) }
            }
        }
    }
}

@Composable
internal fun SettingsSectionTitle(title: String) {
    Text(
        title,
        style = IosTypography.subheadline,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 12.dp, start = 16.dp),
    )
}

@Composable
fun SettingsGroup(
    title: String,
    footer: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column {
        GlasmioSectionTitle(title)
        SettingsGroupedList(content = content)
        footer?.let { GlasmioGroupedTableFooter(it) }
    }
}

@Composable
internal fun SettingsGroupedList(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    GlasmioGroupedList(modifier = modifier) {
        CompositionLocalProvider(LocalSettingsGroup provides true) { content() }
    }
}

internal val SettingsOptionIconSize = 24.dp
internal val SettingsOptionIconGap = 16.dp

@Composable
internal fun SettingsOptionIcon(systemName: String) {
    SfIcon(
        systemName,
        contentDescription = null,
        size = SettingsOptionIconSize,
        tint = LocalGlassColors.current.accent,
    )
}

@Composable
internal fun <T> SettingsChoice(
    titleRes: Int,
    systemName: String,
    selected: T,
    values: List<T>,
    valueLabel: @Composable (T) -> String,
    onSelected: (T) -> Unit,
    enabled: Boolean = true,
) = GlasmioListRow(
    title = stringResource(titleRes),
    systemName = systemName,
    enabled = enabled,
    trailing = {
        GlasmioPopUpButton(
            selected = selected,
            items = values,
            onSelected = onSelected,
            label = valueLabel,
            enabled = enabled,
        )
    },
)

@Composable
internal fun SettingsEntry(
    title: String,
    systemName: String,
    showTopSeparator: Boolean = true,
    onClick: () -> Unit,
) = GlasmioListRow(
    title = title,
    systemName = systemName,
    showTopSeparator = showTopSeparator,
    onClick = onClick,
)

private val LocalSettingsGroup = staticCompositionLocalOf { false }

/** Custom settings rows use the same group-boundary separator rule as library list rows. */
@Composable
internal fun SettingsCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    if (!LocalSettingsGroup.current) {
        GlasmioCard(modifier = modifier, onClick = onClick, content = content)
        return
    }
    val colors = LocalGlassColors.current
    Box(
        modifier = modifier
            .glasmioGroupedListSeparator(colors.separator, horizontalInset = 16.dp)
            .then(
                if (onClick != null) Modifier.clickable(
                    interactionSource = null,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ) else Modifier,
            ),
    ) {
        CompositionLocalProvider(
            LocalContentColor provides colors.content,
            LocalGlassContentColor provides colors.content,
        ) {
            content()
        }
    }
}
