package com.ljyh.mei.ui.screen.setting

import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarScrollBehavior
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.ljyh.mei.R
import com.ljyh.mei.constants.AllowConcurrentPlaybackKey
import com.ljyh.mei.constants.AudioOutputMode
import com.ljyh.mei.constants.AudioOutputModeKey
import com.ljyh.mei.constants.AutoMixCore
import com.ljyh.mei.constants.AutoMixCoreKey
import com.ljyh.mei.constants.AutoMixDurationKey
import com.ljyh.mei.constants.AutoMixEnabledKey
import com.ljyh.mei.constants.AutoMixFadeCurve
import com.ljyh.mei.constants.AutoMixFadeCurveKey
import com.ljyh.mei.constants.AutoMixMode
import com.ljyh.mei.constants.AutoMixModeKey
import com.ljyh.mei.constants.LoopPlaybackKey
import com.ljyh.mei.constants.AudioQuality
import com.ljyh.mei.constants.AudioQualityKey
import com.ljyh.mei.constants.SpatialAudioKey
import com.ljyh.mei.constants.NoAudioSourceKey
import com.ljyh.mei.constants.NotificationAction
import com.ljyh.mei.constants.NotificationLeftActionKey
import com.ljyh.mei.constants.NotificationRightActionKey
import com.ljyh.mei.constants.PreviousPlaybackKey
import com.ljyh.mei.constants.RestorePlaybackPositionKey
import com.ljyh.mei.constants.RestorePlaybackStateKey
import com.ljyh.mei.playback.UsbAudioStatus
import com.ljyh.mei.ui.component.player.hasFloatingLyricsBackgroundPermission
import com.ljyh.mei.ui.component.player.isXiaomiFloatingLyricsPermissionRequired
import com.ljyh.mei.ui.component.player.openFloatingLyricsPermissionSettings
import io.github.neoruaa.glasmio.ui.GlasmioSegmentedControl
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import com.ljyh.mei.ui.component.MeiloXSwitch
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import io.github.neoruaa.glasmio.ui.GlasmioPopUpButton
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.local.LocalPlayerConnection
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.utils.rememberEnumPreference
import com.ljyh.mei.utils.rememberPreference
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaySetting(
    @Suppress("UNUSED_PARAMETER") scrollBehavior: TopAppBarScrollBehavior,
) {
    val context = LocalContext.current
    val navController = LocalNavController.current
    val playerConnection = LocalPlayerConnection.current
    val (audioOutputMode, onAudioOutputModeChange) = rememberEnumPreference(AudioOutputModeKey, AudioOutputMode.AudioTrack)
    val usbBitPerfect = audioOutputMode == AudioOutputMode.UsbBitPerfect
    val usbAudioStatus = playerConnection?.service?.audioOutputStatus?.collectAsState()?.value ?: UsbAudioStatus.Inactive
    val audioOutputModes = remember {
        AudioOutputMode.entries.filter { it != AudioOutputMode.UsbBitPerfect || Build.VERSION.SDK_INT >= 34 }
    }
    val (audioQuality, _) = rememberEnumPreference(AudioQualityKey, AudioQuality.HIGH)
    val (spatialAudio, _) = rememberPreference(SpatialAudioKey, false)
    val (loopPlayback, onLoopPlaybackChange) = rememberPreference(LoopPlaybackKey, true)
    val (allowConcurrentPlayback, onAllowConcurrentPlaybackChange) = rememberPreference(AllowConcurrentPlaybackKey, false)
    val (previousPlayback, onPreviousPlaybackChange) = rememberPreference(PreviousPlaybackKey, true)
    val (restorePlaybackPosition, onRestorePlaybackPositionChange) = rememberPreference(RestorePlaybackPositionKey, true)
    val (restorePlaybackState, onRestorePlaybackStateChange) = rememberPreference(RestorePlaybackStateKey, true)
    val (notificationLeftAction, onNotificationLeftActionChange) = rememberEnumPreference(NotificationLeftActionKey, NotificationAction.PlayMode)
    val (notificationRightAction, onNotificationRightActionChange) = rememberEnumPreference(NotificationRightActionKey, NotificationAction.None)
    // A source that cannot like offers no like action; a stored one then reads as none.
    val likeAvailable = playerConnection?.notificationLikeSupported?.collectAsState()?.value ?: false
    val notificationActions = NotificationAction.entries.filter { it != NotificationAction.Like || likeAvailable }
    val leftAction = notificationLeftAction.takeUnless { it == NotificationAction.Like && !likeAvailable }
        ?: NotificationAction.None
    val rightAction = notificationRightAction.takeUnless { it == NotificationAction.Like && !likeAvailable }
        ?: NotificationAction.None
    val (noAudioSource, onNoAudioSourceChange) = rememberPreference(NoAudioSourceKey, true)
    val (autoMixEnabled, onAutoMixEnabledChange) = rememberPreference(AutoMixEnabledKey, false)
    val (autoMixMode, onAutoMixModeChange) = rememberEnumPreference(AutoMixModeKey, AutoMixMode.Smart)
    val (autoMixCore, onAutoMixCoreChange) = rememberEnumPreference(AutoMixCoreKey, AutoMixCore.Core26)
    val (autoMixFadeCurve, onAutoMixFadeCurveChange) = rememberEnumPreference(
        AutoMixFadeCurveKey,
        AutoMixFadeCurve.EqualPower,
    )
    // Smart mode runs the And-Mix decision chain and exposes only the 26/27 core choice; Fixed mode
    // is a plain crossfade whose length and curve are user-adjustable.
    val (storedAutoMixDuration, onAutoMixDurationChange) = rememberPreference(AutoMixDurationKey, 8f)
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    var autoMixDurationPreview by remember { mutableStateOf<Float?>(null) }
    val autoMixDuration = autoMixDurationPreview ?: storedAutoMixDuration
    val requiresXiaomiFloatingLyricsPermission = remember { isXiaomiFloatingLyricsPermissionRequired() }
    val floatingLyricsPermissionDescription = stringResource(
        if (requiresXiaomiFloatingLyricsPermission) R.string.notification_floating_lyrics_background_permission_description_xiaomi
        else R.string.notification_floating_lyrics_background_permission_description,
    )
    var floatingLyricsBackgroundAllowed by remember(context) {
        mutableStateOf(hasFloatingLyricsBackgroundPermission(context))
    }
    var showFloatingLyricsPermission by remember { mutableStateOf(false) }
    val checkFloatingLyricsPermission: (NotificationAction) -> Unit = { action ->
        if (action == NotificationAction.FloatingLyrics) {
            floatingLyricsBackgroundAllowed = hasFloatingLyricsBackgroundPermission(context)
            showFloatingLyricsPermission = !floatingLyricsBackgroundAllowed
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        floatingLyricsBackgroundAllowed = hasFloatingLyricsBackgroundPermission(context)
    }

    MeiloXPinnedListPage(
        title = stringResource(R.string.playback_settings),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            SettingsGroup(stringResource(R.string.playback_behavior)) {
                GlasmioListRow(
                    title = stringResource(R.string.equalizer),
                    systemName = "slider.vertical.3",
                    enabled = !usbBitPerfect,
                    onClick = { Screen.EqualizerSettings.navigate(navController) },
                )
                GlasmioListRow(
                    title = stringResource(R.string.settings_karaoke),
                    systemName = "music.mic",
                    onClick = { Screen.KaraokeSettings.navigate(navController) },
                )
                SettingsToggleRow(stringResource(R.string.loop_playback), "arrow.trianglehead.2.clockwise.rotate.90", loopPlayback, onLoopPlaybackChange)
                SettingsToggleRow(
                    stringResource(R.string.allow_concurrent_playback), "waveform",
                    allowConcurrentPlayback, onAllowConcurrentPlaybackChange,
                )
                SettingsToggleRow(stringResource(R.string.skip_unavailable), "waveform.slash", noAudioSource, onNoAudioSourceChange)
                SettingsToggleRow(stringResource(R.string.previous_behavior), "backward.fill", previousPlayback, onPreviousPlaybackChange)
                SettingsToggleRow(
                    stringResource(R.string.restore_playback_position), "arrow.counterclockwise",
                    restorePlaybackPosition, onRestorePlaybackPositionChange,
                    description = stringResource(R.string.restore_playback_position_description),
                )
                SettingsToggleRow(
                    stringResource(R.string.restore_playback_state), "play.fill",
                    restorePlaybackState, onRestorePlaybackStateChange,
                    description = stringResource(R.string.restore_playback_state_description),
                )
                GlasmioListRow(
                    title = stringResource(R.string.audio_quality),
                    systemName = "waveform",
                    subtitle = stringResource(audioQuality.labelRes) +
                        if (spatialAudio) " · " + stringResource(R.string.spatial_audio) else "",
                    onClick = { Screen.AudioQualitySettings.navigate(navController) },
                )
                ValueRow(
                    title = stringResource(R.string.audio_output),
                    symbol = "speaker.wave.2.fill",
                    description = if (usbBitPerfect) {
                        stringResource(usbAudioStatus.labelResource()) + "\n" + stringResource(R.string.audio_output_usb_description)
                    } else null,
                ) {
                    GlasmioPopUpButton(
                        selected = audioOutputMode,
                        items = audioOutputModes,
                        onSelected = onAudioOutputModeChange,
                        label = { stringResource(it.labelResource()) },
                    )
                }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.notification_controls)) {
                ValueRow(stringResource(R.string.notification_left_action), leftAction.systemName) {
                    GlasmioPopUpButton(
                        selected = leftAction,
                        items = notificationActions,
                        onSelected = { action ->
                            onNotificationLeftActionChange(action)
                            checkFloatingLyricsPermission(action)
                        },
                        label = { stringResource(it.labelRes) },
                    )
                }
                ValueRow(stringResource(R.string.notification_right_action), rightAction.systemName) {
                    GlasmioPopUpButton(
                        selected = rightAction,
                        items = notificationActions,
                        onSelected = { action ->
                            onNotificationRightActionChange(action)
                            checkFloatingLyricsPermission(action)
                        },
                        label = { stringResource(it.labelRes) },
                    )
                }
                if (leftAction == NotificationAction.FloatingLyrics || rightAction == NotificationAction.FloatingLyrics) {
                    SettingsCard(
                        Modifier.fillMaxWidth(),
                        onClick = { openFloatingLyricsPermissionSettings(context) },
                    ) {
                        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                            SfIcon("text.rectangle", contentDescription = null)
                            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                Text(stringResource(R.string.notification_floating_lyrics_background_permission))
                                Text(
                                    floatingLyricsPermissionDescription,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                stringResource(
                                    if (floatingLyricsBackgroundAllowed) R.string.notification_floating_lyrics_permission_allowed
                                    else R.string.notification_floating_lyrics_permission_allow,
                                ),
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.automix)) {
                SettingsToggleRow(
                    stringResource(R.string.automix_enabled), "waveform.path", autoMixEnabled, onAutoMixEnabledChange,
                    enabled = !usbBitPerfect,
                )
                if (autoMixEnabled && !usbBitPerfect) {
                    SettingsChoice(
                        R.string.automix_mode,
                        "arrow.triangle.swap",
                        autoMixMode,
                        AutoMixMode.entries,
                        { mode ->
                            stringResource(
                                when (mode) {
                                    AutoMixMode.Smart -> R.string.automix_smart
                                    AutoMixMode.Fixed -> R.string.automix_fixed
                                },
                            )
                        },
                        onAutoMixModeChange,
                    )
                    if (autoMixMode == AutoMixMode.Smart) {
                        SettingsChoice(
                            R.string.automix_core,
                            "cpu",
                            autoMixCore,
                            AutoMixCore.entries,
                            { core ->
                                stringResource(
                                    when (core) {
                                        AutoMixCore.Core26 -> R.string.automix_core_26
                                        AutoMixCore.Core27 -> R.string.automix_core_27
                                    },
                                )
                            },
                            onAutoMixCoreChange,
                        )
                    }
                }
            }
        }
        if (autoMixEnabled && !usbBitPerfect && autoMixMode == AutoMixMode.Fixed) {
            item {
                SettingsGroupedList {
                    SliderRow(
                        title = stringResource(R.string.automix_duration, autoMixDuration.roundToInt()),
                        value = autoMixDuration,
                        onValueChange = { autoMixDurationPreview = it },
                        range = 1f..12f,
                        onValueChangeFinished = {
                            onAutoMixDurationChange(autoMixDurationPreview ?: storedAutoMixDuration)
                        },
                    )
                    SettingsChoice(
                        R.string.automix_curve,
                        "chart.xyaxis.line",
                        autoMixFadeCurve,
                        AutoMixFadeCurve.entries,
                        { curve ->
                            stringResource(
                                when (curve) {
                                    AutoMixFadeCurve.EqualPower -> R.string.automix_curve_equal_power
                                    AutoMixFadeCurve.Smooth -> R.string.automix_curve_smooth
                                    AutoMixFadeCurve.Linear -> R.string.automix_curve_linear
                                },
                            )
                        },
                        onAutoMixFadeCurveChange,
                    )
                }
            }
        }
    }
    GlasmioAlertDialog(
        visible = showFloatingLyricsPermission,
        onDismissRequest = { showFloatingLyricsPermission = false },
        title = stringResource(R.string.notification_floating_lyrics_background_permission),
        message = floatingLyricsPermissionDescription,
        buttons = listOf(
            GlasmioAlertButtonSpec(
                label = stringResource(R.string.notification_floating_lyrics_permission_later),
                role = GlasmioAlertButtonRole.Cancel,
                onClick = { showFloatingLyricsPermission = false },
            ),
            GlasmioAlertButtonSpec(
                label = stringResource(R.string.pc_qr_login_open_settings),
                onClick = {
                    showFloatingLyricsPermission = false
                    openFloatingLyricsPermissionSettings(context)
                },
            ),
        ),
    )
}

@Composable
private fun ValueRow(title: String, symbol: String, description: String? = null, value: @Composable () -> Unit) {
    GlasmioListRow(title = title, systemName = symbol, subtitle = description, trailing = { value() })
}

private fun AudioOutputMode.labelResource(): Int = when (this) {
    AudioOutputMode.AudioTrack -> R.string.audio_output_audiotrack
    AudioOutputMode.AAudio -> R.string.audio_output_aaudio
    AudioOutputMode.OpenSLES -> R.string.audio_output_opensles
    AudioOutputMode.UsbBitPerfect -> R.string.audio_output_usb
}

private fun UsbAudioStatus.labelResource(): Int = when (this) {
    UsbAudioStatus.Inactive -> R.string.audio_output_usb_inactive
    UsbAudioStatus.WaitingForDevice -> R.string.audio_output_usb_waiting
    UsbAudioStatus.UnsupportedDevice -> R.string.audio_output_usb_unsupported_device
    UsbAudioStatus.UnsupportedFormat -> R.string.audio_output_usb_unsupported_format
    UsbAudioStatus.Active -> R.string.audio_output_usb_active
    UsbAudioStatus.Unavailable -> R.string.audio_output_usb_unavailable
}

@Composable
private fun SliderRow(
    title: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    range: ClosedFloatingPointRange<Float>,
    onValueChangeFinished: () -> Unit,
) {
    SettingsSliderRow(title = title) {
        GlasmioSlider(
            value, onValueChange, modifier = Modifier.fillMaxWidth(),
            valueRange = range, onValueChangeFinished = onValueChangeFinished,
        )
    }
}
