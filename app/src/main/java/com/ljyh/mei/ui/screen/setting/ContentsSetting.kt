package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.ljyh.mei.ui.component.MeiloXSwitch
import io.github.neoruaa.glasmio.ui.GlasmioGroupedTableFooter
import com.ljyh.mei.R
import com.ljyh.mei.constants.DownloadsEnabledKey
import com.ljyh.mei.constants.DownloadsTabEnabledKey
import com.ljyh.mei.constants.FindMusicTabEnabledKey
import com.ljyh.mei.constants.RadioTabEnabledKey
import com.ljyh.mei.constants.LibraryTabEnabledKey
import com.ljyh.mei.constants.ListeningHistoryEnabledKey
import com.ljyh.mei.constants.ListeningHistoryTabEnabledKey
import com.ljyh.mei.constants.NavigationTabOrderKey
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import io.github.neoruaa.glasmio.ui.GlasmioReorderableGroup
import io.github.neoruaa.glasmio.ui.GlasmioListRowText
import io.github.neoruaa.glasmio.ui.GlasmioSectionTitle
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.ContentFeature
import com.ljyh.mei.ui.screen.Index
import com.ljyh.mei.utils.rememberPreference

private data class ContentFeatureSetting(
    val feature: ContentFeature,
    val titleRes: Int,
    val descriptionRes: Int,
    val symbol: String,
)

private val contentFeatureSettings = listOf(
    ContentFeatureSetting(ContentFeature.Downloads, R.string.content_downloads, R.string.content_downloads_description, "arrow.down.circle"),
    ContentFeatureSetting(ContentFeature.ListeningHistory, R.string.content_history, R.string.content_history_description, "clock"),
)

@Composable
fun ContentsSetting() {
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val (downloads, setDownloads) = rememberPreference(DownloadsEnabledKey, true)
    val (history, setHistory) = rememberPreference(ListeningHistoryEnabledKey, true)
    val tabVisibility = mapOf(
        Index.FindMusic to rememberPreference(FindMusicTabEnabledKey, true),
        Index.Radio to rememberPreference(RadioTabEnabledKey, true),
        Index.Library to rememberPreference(LibraryTabEnabledKey, true),
        Index.Downloads to rememberPreference(DownloadsTabEnabledKey, false),
        Index.History to rememberPreference(ListeningHistoryTabEnabledKey, false),
    )
    val (order, setOrder) = rememberPreference(
        NavigationTabOrderKey,
        Index.DefaultOrder.joinToString(",", transform = Index::name),
    )
    val enabledByFeature = mapOf(
        ContentFeature.Downloads to downloads,
        ContentFeature.ListeningHistory to history,
    )
    val setFeature: (ContentFeature, Boolean) -> Unit = { feature, value ->
        when (feature) {
            ContentFeature.Downloads -> setDownloads(value)
            ContentFeature.ListeningHistory -> setHistory(value)
        }
    }

    MeiloXPinnedListPage(
        title = stringResource(R.string.content_settings),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            SettingsGroup(stringResource(R.string.content_modules)) {
                contentFeatureSettings.forEach { setting ->
                    val enabled = enabledByFeature.getValue(setting.feature)
                    SettingsToggleRow(
                        title = stringResource(setting.titleRes),
                        symbol = setting.symbol,
                        description = stringResource(setting.descriptionRes),
                        checked = enabled,
                        onCheckedChange = { setFeature(setting.feature, it) },
                    )
                }
            }
        }
        val currentOrder = order.split(',')
            .mapNotNull { name -> Index.entries.firstOrNull { it.name == name } }
            .distinct()
            .toMutableList()
            .apply { Index.entries.forEach { if (it !in this) add(it) } }
        val reorderable = currentOrder.filter { it in tabVisibility }
        item {
            Column {
                GlasmioSectionTitle(stringResource(R.string.content_navigation_bar))
                SettingsReorderableRows {
                    GlasmioReorderableGroup(
                        items = reorderable,
                        onReorder = { reordered ->
                            val reorderedIterator = reordered.iterator()
                            val updatedOrder = currentOrder.map { item ->
                                if (item in reorderable) reorderedIterator.next() else item
                            }
                            setOrder(updatedOrder.joinToString(",", transform = Index::name))
                        },
                        dragHandleContentDescription = stringResource(R.string.reorder_drag_handle),
                        moveUpLabel = stringResource(R.string.move_up),
                        moveDownLabel = stringResource(R.string.move_down),
                    ) { item ->
                        val title = stringResource(item.labelRes)
                        val visible = tabVisibility.getValue(item)
                        val enabled = item.requiredFeature?.let(enabledByFeature::getValue) ?: true
                        SettingsOptionIcon(item.symbol.systemName)
                        GlasmioListRowText(
                            text = title,
                            modifier = Modifier.weight(1f).padding(start = SettingsOptionIconGap, end = 12.dp),
                        )
                        MeiloXSwitch(
                            checked = enabled && visible.value,
                            onCheckedChange = { visible.value = it },
                            enabled = enabled,
                            modifier = Modifier.semantics { contentDescription = title },
                        )
                    }
                }
                GlasmioGroupedTableFooter(stringResource(R.string.content_tab_order_hint))
            }
        }
    }
}
