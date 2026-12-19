package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.key
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.constants.SystemLyricsEnabledKey
import com.ljyh.mei.constants.BluetoothLyricsEnabledKey
import com.ljyh.mei.constants.FlymeStatusBarLyricsEnabledKey
import com.ljyh.mei.constants.LyricRomanizationEnabledKey
import com.ljyh.mei.constants.LyricTranslationEnabledKey
import com.ljyh.mei.constants.FloatingLyricsFontScaleKey
import com.ljyh.mei.ui.component.MeiloXSwitch
import com.ljyh.mei.constants.LyricDistanceBlurEnabledKey
import com.ljyh.mei.constants.LyricLightweightModeKey
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.local.LocalNavController
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.utils.rememberPreference
import com.ljyh.mei.utils.FlymeSystem
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import com.ljyh.mei.constants.AccompanimentLyricTextSizeKey
import com.ljyh.mei.constants.LyricTextSize
import com.ljyh.mei.constants.NormalLyricTextSizeKey
import com.ljyh.mei.constants.NormalLyricTextWeightKey
import com.ljyh.mei.constants.TranslationLyricTextWeightKey
import com.ljyh.mei.utils.rememberEnumPreference
import kotlin.math.roundToInt

@Composable
fun LyricsSettings() {
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val (translation, onTranslation) = rememberPreference(LyricTranslationEnabledKey, true)
    val (romanization, onRomanization) = rememberPreference(LyricRomanizationEnabledKey, true)
    val (distanceBlur, onDistanceBlur) = rememberPreference(LyricDistanceBlurEnabledKey, true)
    val (lightweightMode, onLightweightMode) = rememberPreference(LyricLightweightModeKey, false)
    val (primarySize, setPrimarySize) = rememberEnumPreference(NormalLyricTextSizeKey, LyricTextSize.Size28)
    val (primaryWeight, setPrimaryWeight) = rememberPreference(NormalLyricTextWeightKey, 700)
    val (secondarySize, setSecondarySize) = rememberEnumPreference(AccompanimentLyricTextSizeKey, LyricTextSize.Size18)
    val (secondaryWeight, setSecondaryWeight) = rememberPreference(TranslationLyricTextWeightKey, 700)
    val (systemLyrics, onSystemLyrics) = rememberPreference(SystemLyricsEnabledKey, true)
    val (bluetoothLyrics, onBluetoothLyrics) = rememberPreference(BluetoothLyricsEnabledKey, false)
    val (flymeLyrics, onFlymeLyrics) = rememberPreference(FlymeStatusBarLyricsEnabledKey, false)
    val (storedFloatingScale, onFloatingScale) = rememberPreference(FloatingLyricsFontScaleKey, 1f)
    var floatingScalePreview by remember { mutableStateOf<Float?>(null) }
    val floatingScale = floatingScalePreview ?: storedFloatingScale

    MeiloXPinnedListPage(
        title = stringResource(R.string.lyrics_settings),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            SettingsGroup(stringResource(R.string.lyrics_content)) {
                LyricsToggleRow(stringResource(R.string.lyrics_translation), translation, onTranslation)
                LyricsToggleRow(stringResource(R.string.lyrics_romanization), romanization, onRomanization)
            }
        }
        item {
            SettingsGroup(stringResource(R.string.appearance_lyrics)) {
                LyricWeight(R.string.appearance_primary_weight, primaryWeight, setPrimaryWeight)
                LyricSize(R.string.appearance_primary_size, primarySize, 16..48, setPrimarySize)
                LyricWeight(R.string.appearance_secondary_weight, secondaryWeight, setSecondaryWeight)
                LyricSize(R.string.appearance_secondary_size, secondarySize, 16..36, setSecondarySize)
            }
        }
        item {
            SettingsGroup(stringResource(R.string.lyrics_presentation)) {
                LyricsToggleRow(stringResource(R.string.lyrics_distance_blur), distanceBlur, onDistanceBlur)
                LyricsToggleRow(stringResource(R.string.lyrics_lightweight_mode), lightweightMode, onLightweightMode)
            }
        }
        item {
            SettingsGroup(stringResource(R.string.external_devices_settings)) {
                LyricsToggleRow(stringResource(R.string.bluetooth_lyrics_enabled), bluetoothLyrics, onBluetoothLyrics)
            }
        }
        item {
            SettingsGroup(
                title = stringResource(R.string.system_lyrics_settings),
                footer = stringResource(R.string.system_lyrics_usage),
            ) {
                LyricsToggleRow(stringResource(R.string.system_lyrics_enabled), systemLyrics, onSystemLyrics)
                FlymeStatusBarLyricsSetting(flymeLyrics, onFlymeLyrics)
            }
        }
        item {
            SettingsGroup(
                title = stringResource(R.string.floating_lyrics_settings),
                footer = stringResource(R.string.floating_lyrics_usage),
            ) {
                SettingsSliderRow(
                    title = stringResource(R.string.floating_lyrics_size),
                    valueLabel = "${(floatingScale * 100).toInt()}%",
                ) {
                    GlasmioSlider(
                        value = floatingScale,
                        onValueChange = { floatingScalePreview = it },
                        modifier = Modifier.fillMaxWidth(),
                        valueRange = .75f..1.35f,
                        onValueChangeFinished = {
                            onFloatingScale(floatingScalePreview ?: storedFloatingScale)
                        },
                    )
                }
            }
        }
    }
}

@Composable
internal fun FlymeStatusBarLyricsSetting(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    isFlyme: Boolean = FlymeSystem.isFlyme,
) {
    val showWarning = rememberSaveable { mutableStateOf(false) }
    val onToggle: (Boolean) -> Unit = { requested ->
        if (requested && !isFlyme) showWarning.value = true
        else onCheckedChange(requested)
    }
    // Reset the glass toggle's optimistic gesture state while confirmation is pending.
    key(checked, showWarning.value) {
        LyricsToggleRow(
            stringResource(R.string.flyme_status_bar_lyrics),
            checked,
            onToggle,
            Modifier.semantics {
                toggleableState = if (checked) ToggleableState.On else ToggleableState.Off
                onClick { onToggle(!checked); true }
            },
        )
    }
    GlasmioAlertDialog(
        visible = showWarning.value,
        onDismissRequest = { showWarning.value = false },
        title = stringResource(R.string.flyme_status_bar_lyrics),
        message = stringResource(R.string.flyme_status_bar_lyrics_warning),
        buttons = listOf(
            GlasmioAlertButtonSpec(
                label = stringResource(android.R.string.cancel),
                role = GlasmioAlertButtonRole.Cancel,
                onClick = { showWarning.value = false },
            ),
            GlasmioAlertButtonSpec(
                label = stringResource(android.R.string.ok),
                onClick = {
                    showWarning.value = false
                    onCheckedChange(true)
                },
            ),
        ),
    )
}

@Composable
private fun LyricsToggleRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    toggleModifier: Modifier = Modifier,
) = SettingsToggleRow(
    title = title,
    symbol = null,
    checked = checked,
    onCheckedChange = onCheckedChange,
    toggleModifier = toggleModifier,
)

@Composable
private fun LyricWeight(titleRes: Int, weight: Int, setWeight: (Int) -> Unit) {
    SettingsChoice(titleRes, "bold", weight, (100..900 step 100).toList(), { it.toString() }, setWeight)
}

@Composable
private fun LyricSize(
    titleRes: Int,
    savedSize: LyricTextSize,
    range: IntRange,
    setSize: (LyricTextSize) -> Unit,
) {
    val size = savedSize.text.coerceIn(range)
    var draftSize by remember { mutableStateOf<Int?>(null) }
    val displayedSize = draftSize ?: size
    val title = stringResource(titleRes)
    val valueLabel = "$displayedSize sp"
    SettingsSliderRow(title = title, symbol = "textformat.size", valueLabel = valueLabel) {
        GlasmioSlider(
            value = displayedSize.toFloat(),
            onValueChange = { draftSize = it.roundToInt().coerceIn(range) },
            onValueChangeFinished = {
                val selectedSize = draftSize ?: size
                setSize(LyricTextSize.entries.first { it.text == selectedSize })
            },
            valueRange = range.first.toFloat()..range.last.toFloat(),
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = title
                stateDescription = valueLabel
            },
        )
    }
}
