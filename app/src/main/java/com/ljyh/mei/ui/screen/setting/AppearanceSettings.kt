package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.constants.AccentColorKey
import com.ljyh.mei.constants.ColorfulDetailBackgroundsKey
import com.ljyh.mei.constants.DefaultAccentColorArgb
import com.ljyh.mei.constants.DefaultInterfaceLetterSpacing
import com.ljyh.mei.constants.MaxInterfaceLetterSpacing
import com.ljyh.mei.constants.AppAppearance
import com.ljyh.mei.constants.AppAppearanceKey
import com.ljyh.mei.constants.ThemeColorMode
import com.ljyh.mei.constants.ThemeColorModeKey
import com.ljyh.mei.constants.InterfaceLetterSpacingKey
import com.ljyh.mei.constants.MeshFlowSpeedKey
import com.ljyh.mei.constants.MeshLowFreqVolumeKey
import com.ljyh.mei.constants.MeshAnimationMode
import com.ljyh.mei.constants.MeshAnimationModeKey
import com.ljyh.mei.constants.MeshRenderScaleKey
import com.ljyh.mei.constants.MeshSubdivisionKey
import com.ljyh.mei.constants.OriginalCoverKey
import com.ljyh.mei.constants.KeepBottomBarExpandedKey
import com.ljyh.mei.constants.MergeNavigationSearchKey
import com.ljyh.mei.constants.HorizontalSafeAreaEnabledKey
import com.ljyh.mei.constants.BottomFloatingContentExtraSpacingKey
import com.ljyh.mei.constants.DefaultBottomFloatingContentExtraSpacing
import com.ljyh.mei.constants.MaxBottomFloatingContentExtraSpacing
import com.ljyh.mei.constants.GlassHdrEffectsKey
import com.ljyh.mei.constants.LiquidGlassEnabledKey
import com.ljyh.mei.constants.ReduceTransparencyKey
import com.ljyh.mei.constants.PredictiveBackAnimationEnabledKey
import com.ljyh.mei.constants.DownloadsEnabledKey
import com.ljyh.mei.constants.ListeningHistoryEnabledKey
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.constants.GlassDiffusionKey
import io.github.neoruaa.glasmio.core.LocalGlassAppearance
import androidx.compose.runtime.CompositionLocalProvider
import com.ljyh.mei.constants.PlayerKeepScreenOnKey
import com.ljyh.mei.constants.PlaylistCoverStyle
import com.ljyh.mei.constants.PlaylistCoverStyleKey
import com.ljyh.mei.constants.PlaylistTrackTableHeaderKey
import com.ljyh.mei.constants.ProgressBarStyle
import com.ljyh.mei.constants.ProgressBarStyleKey
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import com.ljyh.mei.ui.component.MeiloXSwitch
import io.github.neoruaa.glasmio.ui.GlasmioColorPicker
import io.github.neoruaa.glasmio.ui.GlasmioColorPickerLabels
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.local.LocalAppPreferences
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.utils.rememberEnumPreference
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.glass.render.isRuntimeShaderSupported
import kotlin.math.roundToInt
import androidx.datastore.preferences.core.edit
import com.ljyh.mei.utils.dataStore
import kotlinx.coroutines.launch

@Composable
fun AppearanceSettings() {
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val (appearance, setAppearance) = rememberEnumPreference(AppAppearanceKey, AppAppearance.System)
    val (themeColorMode, setThemeColorMode) = rememberEnumPreference(ThemeColorModeKey, ThemeColorMode.Default)
    val customAccent = LocalAppPreferences.current?.get(AccentColorKey)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (colorfulDetailBackgrounds, setColorfulDetailBackgrounds) =
        rememberPreference(ColorfulDetailBackgroundsKey, true)
    val (letterSpacing, setLetterSpacing) = rememberPreference(InterfaceLetterSpacingKey, DefaultInterfaceLetterSpacing)
    var showColorPicker by remember { mutableStateOf(false) }
    val (playlistStyle, setPlaylistStyle) = rememberEnumPreference(PlaylistCoverStyleKey, PlaylistCoverStyle.Combination)
    val (playlistHeader, setPlaylistHeader) = rememberPreference(PlaylistTrackTableHeaderKey, false)
    val (mergeNavigationSearch, setMergeNavigationSearch) = rememberPreference(MergeNavigationSearchKey, false)
    val (keepBottomBarExpanded, setKeepBottomBarExpanded) = rememberPreference(KeepBottomBarExpandedKey, false)
    val (horizontalSafeAreaEnabled, setHorizontalSafeAreaEnabled) =
        rememberPreference(HorizontalSafeAreaEnabledKey, true)
    val (bottomFloatingExtraSpacing, setBottomFloatingExtraSpacing) =
        rememberPreference(BottomFloatingContentExtraSpacingKey, DefaultBottomFloatingContentExtraSpacing)
    val shaderEffectsSupported = isRuntimeShaderSupported()
    val (predictiveBackAnimation, setPredictiveBackAnimation) =
        rememberPreference(PredictiveBackAnimationEnabledKey, true)
    val (keepScreenOn, setKeepScreenOn) = rememberPreference(PlayerKeepScreenOnKey, false)
    val (originalCover, setOriginalCover) = rememberPreference(OriginalCoverKey, false)
    val (progressStyle, setProgressStyle) = rememberEnumPreference(ProgressBarStyleKey, ProgressBarStyle.LINEAR)
    val (meshFlowSpeed, setMeshFlowSpeed) = rememberPreference(MeshFlowSpeedKey, 0.25f)
    val (meshRenderScale, setMeshRenderScale) = rememberPreference(MeshRenderScaleKey, 0.75f)
    val (meshLowFrequency, setMeshLowFrequency) = rememberPreference(MeshLowFreqVolumeKey, 0.1f)
    val (meshSubdivision, setMeshSubdivision) = rememberPreference(MeshSubdivisionKey, 50)
    val (meshAnimationMode, setMeshAnimationMode) =
        rememberEnumPreference(MeshAnimationModeKey, MeshAnimationMode.FollowPlayback)

    MeiloXPinnedListPage(
        title = stringResource(R.string.appearance_settings),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            SettingsGroup(stringResource(R.string.appearance_theme)) {
                SettingsChoice(
                    R.string.general_theme,
                    when (appearance) {
                        AppAppearance.System -> "circle.lefthalf.filled"
                        AppAppearance.Light -> "sun.max.fill"
                        AppAppearance.Dark -> "moon.fill"
                    },
                    appearance,
                    AppAppearance.entries,
                    { value ->
                        stringResource(
                            when (value) {
                                AppAppearance.System -> R.string.general_theme_system
                                AppAppearance.Light -> R.string.general_theme_light
                                AppAppearance.Dark -> R.string.general_theme_dark
                            },
                        )
                    },
                    setAppearance,
                )
                SettingsChoice(
                    R.string.appearance_theme_color,
                    "paintpalette.fill",
                    themeColorMode,
                    ThemeColorMode.entries,
                    { value ->
                        stringResource(
                            when (value) {
                                ThemeColorMode.Default -> R.string.appearance_accent_default
                                ThemeColorMode.Artwork -> R.string.appearance_accent_dynamic
                                ThemeColorMode.Custom -> R.string.appearance_accent_custom
                            },
                        )
                    },
                    { value ->
                        if (value != ThemeColorMode.Custom || customAccent != null) {
                            setThemeColorMode(value)
                        }
                        if (value == ThemeColorMode.Custom) showColorPicker = true
                    },
                )
                AppearanceToggle(
                    R.string.appearance_colorful_detail_backgrounds,
                    R.string.appearance_colorful_detail_backgrounds_description,
                    "photo.stack",
                    colorfulDetailBackgrounds,
                    setColorfulDetailBackgrounds,
                )
            }
        }
        item {
            SettingsGroup(stringResource(R.string.appearance_interface)) {
                SettingsEntry(stringResource(R.string.appearance_liquid_glass), LiquidGlassClearSymbol) {
                    Screen.LiquidGlassSettings.navigate(navController)
                }
                AppearanceToggle(
                    R.string.appearance_merge_navigation_search,
                    null,
                    "magnifyingglass",
                    mergeNavigationSearch,
                    setMergeNavigationSearch,
                )
                AppearanceToggle(
                    R.string.appearance_fixed_bottom_bar,
                    R.string.appearance_fixed_bottom_bar_description,
                    "rectangle.split.3x1.fill",
                    keepBottomBarExpanded,
                    setKeepBottomBarExpanded,
                )
                AppearanceBottomFloatingSpacing(bottomFloatingExtraSpacing, setBottomFloatingExtraSpacing)
                AppearanceLetterSpacing(letterSpacing, setLetterSpacing)
                AppearanceToggle(
                    R.string.appearance_horizontal_safe_area,
                    null,
                    "arrow.left.and.right",
                    horizontalSafeAreaEnabled,
                    setHorizontalSafeAreaEnabled,
                )
                AppearanceToggle(
                    R.string.appearance_predictive_back,
                    R.string.appearance_predictive_back_description,
                    "arrow.uturn.backward.circle",
                    predictiveBackAnimation,
                    setPredictiveBackAnimation,
                )
            }
        }
        item {
            SettingsGroup(stringResource(R.string.appearance_playlist)) {
                SettingsChoice(
                    R.string.appearance_playlist_cover,
                    "photo.stack",
                    playlistStyle,
                    PlaylistCoverStyle.entries,
                    { style -> stringResource(when (style) {
                        PlaylistCoverStyle.Cover -> R.string.appearance_cover_playlist
                        PlaylistCoverStyle.FirstSongImage -> R.string.appearance_cover_first_song
                        PlaylistCoverStyle.Combination -> R.string.appearance_cover_combination
                    }) },
                    setPlaylistStyle,
                )
                AppearanceToggle(R.string.appearance_playlist_header, R.string.appearance_playlist_header_description, "rectangle.split.3x1.fill", playlistHeader, setPlaylistHeader)
            }
        }
        item {
            SettingsGroup(stringResource(R.string.appearance_player)) {
                AppearanceToggle(
                    R.string.appearance_keep_screen_on,
                    R.string.appearance_keep_screen_on_description,
                    "sun.max",
                    keepScreenOn,
                    setKeepScreenOn,
                )
                AppearanceToggle(R.string.appearance_original_cover, R.string.appearance_original_cover_description, "photo", originalCover, setOriginalCover)
                SettingsChoice(
                    R.string.appearance_progress_style, "waveform.path", progressStyle, ProgressBarStyle.entries,
                    { if (it == ProgressBarStyle.WAVE) stringResource(R.string.appearance_progress_wave) else stringResource(R.string.appearance_progress_linear) }, setProgressStyle,
                )
            }
        }
        item {
            SettingsGroup(
                title = stringResource(R.string.appearance_fluid_background),
                footer = if (shaderEffectsSupported) null else stringResource(R.string.legacy_appearance_fluid_description),
            ) {
                SettingsChoice(
                    R.string.appearance_background_animation,
                    "play.circle",
                    if (shaderEffectsSupported) meshAnimationMode else MeshAnimationMode.Static,
                    MeshAnimationMode.entries,
                    { mode ->
                        stringResource(
                            when (mode) {
                                MeshAnimationMode.FollowPlayback -> R.string.appearance_background_follow_playback
                                MeshAnimationMode.Always -> R.string.appearance_background_always_flow
                                MeshAnimationMode.Static -> R.string.appearance_background_static
                            },
                        )
                    },
                    setMeshAnimationMode,
                    enabled = shaderEffectsSupported,
                )
                AppearanceFloatChoice(R.string.appearance_flow_speed, "gauge.with.dots.needle.33percent", meshFlowSpeed, listOf(.05f, .1f, .15f, .25f, .5f), setMeshFlowSpeed, enabled = shaderEffectsSupported)
                AppearanceFloatChoice(R.string.appearance_render_scale, "eye", meshRenderScale, listOf(.25f, .5f, .75f, 1f), setMeshRenderScale, enabled = shaderEffectsSupported)
                AppearanceFloatChoice(R.string.appearance_beat_sensitivity, "waveform.path.ecg", meshLowFrequency, listOf(0f, .1f, .2f, .3f, .4f, .5f), setMeshLowFrequency, enabled = shaderEffectsSupported)
                val displayedMeshSubdivision = ((meshSubdivision.coerceIn(10, 50) + 5) / 10) * 10
                SettingsChoice(R.string.appearance_mesh_subdivision, "circle.grid.2x2.fill", displayedMeshSubdivision, (1..5).map { it * 10 }, { it.toString() }, setMeshSubdivision, enabled = shaderEffectsSupported)
            }
        }
    }
    GlasmioColorPicker(
        visible = showColorPicker,
        selectedColor = Color((customAccent ?: DefaultAccentColorArgb).toInt()),
        onColorSelected = { color ->
            scope.launch {
                context.dataStore.edit { preferences ->
                    preferences[AccentColorKey] = color.toArgb().toLong() and 0xFFFFFFFFL
                    preferences[ThemeColorModeKey] = ThemeColorMode.Custom.name
                }
            }
        },
        onDismiss = { showColorPicker = false },
        title = stringResource(R.string.appearance_theme_color),
        labels = GlasmioColorPickerLabels(
            grid = stringResource(R.string.color_picker_grid),
            spectrum = stringResource(R.string.color_picker_spectrum),
            sliders = stringResource(R.string.color_picker_sliders),
            opacity = stringResource(R.string.color_picker_opacity),
        ),
    )
}

@Composable
private fun AppearanceLetterSpacing(savedSpacing: Float, setSpacing: (Float) -> Unit) {
    val spacing = (savedSpacing.takeIf { it.isFinite() } ?: DefaultInterfaceLetterSpacing)
        .coerceIn(0f, MaxInterfaceLetterSpacing)
    // Keep the latest local edit visible while consecutive preference writes settle.
    var draftSpacing by remember { mutableStateOf<Float?>(null) }
    val displayedSpacing = draftSpacing ?: spacing
    val title = stringResource(R.string.appearance_letter_spacing)
    val valueLabel = stringResource(R.string.appearance_letter_spacing_value, displayedSpacing)

    SettingsSliderRow(title = title, symbol = "textformat.size", valueLabel = valueLabel) {
        GlasmioSlider(
            value = displayedSpacing,
            onValueChange = { draftSpacing = it },
            onValueChangeFinished = {
                val rounded = ((draftSpacing ?: spacing) * 10f).roundToInt() / 10f
                draftSpacing = rounded
                setSpacing(rounded)
            },
            valueRange = 0f..MaxInterfaceLetterSpacing,
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = title
                stateDescription = valueLabel
            },
        )
    }
}

@Composable
private fun AppearanceBottomFloatingSpacing(savedSpacing: Int, setSpacing: (Int) -> Unit) {
    val spacing = savedSpacing.coerceIn(0, MaxBottomFloatingContentExtraSpacing)
    // Keep the latest local edit visible while consecutive preference writes settle.
    var draftSpacing by remember { mutableStateOf<Int?>(null) }
    val displayedSpacing = draftSpacing ?: spacing
    val title = stringResource(R.string.appearance_bottom_floating_extra_spacing)
    val valueLabel = stringResource(R.string.appearance_bottom_floating_extra_spacing_value, displayedSpacing)

    SettingsSliderRow(
        title = title,
        symbol = "arrow.up",
        description = stringResource(R.string.appearance_bottom_floating_extra_spacing_description),
        valueLabel = valueLabel,
    ) {
        GlasmioSlider(
            value = displayedSpacing.toFloat(),
            onValueChange = { draftSpacing = it.roundToInt().coerceIn(0, MaxBottomFloatingContentExtraSpacing) },
            onValueChangeFinished = { setSpacing(draftSpacing ?: spacing) },
            valueRange = 0f..MaxBottomFloatingContentExtraSpacing.toFloat(),
            modifier = Modifier.fillMaxWidth().semantics {
                contentDescription = title
                stateDescription = valueLabel
            },
        )
    }
}

@Composable
fun LiquidGlassSettings() {
    val navController = LocalNavController.current
    val shaderEffectsSupported = isRuntimeShaderSupported()
    val (liquidGlassEnabled, setLiquidGlassEnabled) = rememberPreference(LiquidGlassEnabledKey, true)
    val (glassHdrEffects, setGlassHdrEffects) = rememberPreference(GlassHdrEffectsKey, false)
    val (reduceTransparency, setReduceTransparency) = rememberPreference(ReduceTransparencyKey, false)
    val appearance = LocalGlassAppearance.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var diffusion by remember(appearance.resolvedGlassDiffusion) { mutableStateOf(appearance.resolvedGlassDiffusion) }

    CompositionLocalProvider(LocalGlassAppearance provides appearance.copy(glassDiffusion = diffusion)) {
        MeiloXPinnedListPage(
            title = stringResource(R.string.appearance_liquid_glass),
            onNavigateBack = navController::navigateUp,
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item { LiquidGlassPreviewCard() }
            item {
                SettingsGroupedList {
                    LiquidGlassDiffusionSliderRow(
                        value = diffusion,
                        onValueChange = { diffusion = it },
                        onCommit = { value ->
                            diffusion = value
                            scope.launch { context.dataStore.edit { it[GlassDiffusionKey] = value } }
                        },
                        enabled = appearance.usesRefraction,
                    )
                }
            }
            item {
                SettingsGroupedList {
                    AppearanceToggle(
                        R.string.appearance_liquid_glass,
                        if (shaderEffectsSupported) R.string.appearance_liquid_glass_description
                        else R.string.legacy_appearance_shader_requirement,
                        "square.on.square",
                        liquidGlassEnabled && shaderEffectsSupported,
                        setLiquidGlassEnabled,
                        enabled = shaderEffectsSupported && !reduceTransparency,
                    )
                    AppearanceToggle(
                        R.string.appearance_glass_hdr_effects,
                        if (shaderEffectsSupported) null else R.string.legacy_appearance_shader_requirement,
                        "sun.max.fill",
                        glassHdrEffects && shaderEffectsSupported,
                        setGlassHdrEffects,
                        enabled = shaderEffectsSupported && liquidGlassEnabled && !reduceTransparency,
                    )
                    AppearanceToggle(
                        R.string.appearance_reduce_transparency,
                        if (shaderEffectsSupported) R.string.appearance_reduce_transparency_description
                        else R.string.legacy_appearance_reduce_transparency_description,
                        "circle.lefthalf.filled",
                        !shaderEffectsSupported || reduceTransparency,
                        setReduceTransparency,
                        enabled = shaderEffectsSupported,
                    )
                }
            }
        }
    }
}

@Composable
private fun AppearanceToggle(
    titleRes: Int,
    descriptionRes: Int?,
    systemName: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
) = SettingsToggleRow(
    title = stringResource(titleRes),
    symbol = systemName,
    checked = checked,
    onCheckedChange = onCheckedChange,
    description = descriptionRes?.let { stringResource(it) },
    enabled = enabled,
)

@Composable
private fun AppearanceFloatChoice(
    titleRes: Int,
    systemName: String,
    selected: Float,
    values: List<Float>,
    onSelected: (Float) -> Unit,
    enabled: Boolean = true,
) {
    SettingsChoice(titleRes, systemName, selected, values, { "${(it * 100).toInt()}%" }, onSelected, enabled)
}
