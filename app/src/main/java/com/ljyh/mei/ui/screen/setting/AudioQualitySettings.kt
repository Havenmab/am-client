package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.constants.AudioQuality
import com.ljyh.mei.constants.AudioQualityKey
import com.ljyh.mei.constants.SpatialAudioKey
import com.ljyh.mei.ui.component.MeiloXSwitch
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.local.LocalPlayerConnection
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.utils.rememberEnumPreference
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.icons.SfIcon

/**
 * What playback asks sources for: spatial audio, and the rung of the quality ladder. A track that does
 * not offer the chosen rung is served the highest one below it, and the player says which it got, so
 * this page never promises a rendition a song may not have.
 */
@Composable
fun AudioQualitySettings() {
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val playerConnection = LocalPlayerConnection.current
    val (quality, onQualityChange) = rememberEnumPreference(AudioQualityKey, AudioQuality.HIGH)
    val (spatialAudio, onSpatialAudioChange) = rememberPreference(SpatialAudioKey, false)

    // The track that is playing is served again at the new choice; without a player only the choice changes.
    val apply: (AudioQuality, Boolean) -> Unit = { newQuality, newSpatial ->
        if (playerConnection != null) {
            playerConnection.changePlaybackQuality(newQuality, newSpatial)
        } else {
            onQualityChange(newQuality)
            onSpatialAudioChange(newSpatial)
        }
    }

    MeiloXPinnedListPage(
        title = stringResource(R.string.audio_quality),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            SettingsGroup(stringResource(R.string.spatial_audio)) {
                SettingsCard(Modifier.fillMaxWidth(), onClick = { apply(quality, !spatialAudio) }) {
                    Row(
                        Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.spatial_audio))
                            Text(
                                stringResource(R.string.spatial_audio_description),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        MeiloXSwitch(spatialAudio, { apply(quality, it) })
                    }
                }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.audio_quality_selection)) {
                AudioQuality.entries.forEach { option ->
                    SettingsCard(Modifier.fillMaxWidth(), onClick = { apply(option, spatialAudio) }) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            SfIcon(if (option == quality) "checkmark.circle.fill" else "circle", null)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(stringResource(option.labelRes))
                                Text(
                                    stringResource(option.detailRes),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
        item {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                Text(
                    stringResource(R.string.audio_quality_fallback_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.audio_quality_data_note),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}
