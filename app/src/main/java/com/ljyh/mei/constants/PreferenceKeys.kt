package com.ljyh.mei.constants

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.ljyh.mei.R
import com.ljyh.mei.playback.PlayMode
import com.materialkolor.scheme.DynamicScheme

val LastHomePageTime = longPreferencesKey("lastHomePageTime")
val LastHomePageData_1 = stringPreferencesKey("lastHomePageData_1")
val LastHomePageData_2 = stringPreferencesKey("lastHomePageData_2")
val DarkModeKey = stringPreferencesKey("darkMode")
val PureBlackKey = booleanPreferencesKey("pureBlack")

val UserIdKey = stringPreferencesKey("userId")
val UserNicknameKey = stringPreferencesKey("userNickname")
val UserAvatarUrlKey = stringPreferencesKey("userAvatarUrl")
val UserPhotoKey = stringPreferencesKey("userPhoto")
val LyricTranslationEnabledKey = booleanPreferencesKey("lyrics.translationEnabled")
val LyricRomanizationEnabledKey = booleanPreferencesKey("lyrics.romanizationEnabled")
val LyricDistanceBlurEnabledKey = booleanPreferencesKey("lyrics.distanceBlurEnabled")
val LyricLightweightModeKey = booleanPreferencesKey("lyrics.lightweightMode")
val SystemLyricsEnabledKey = booleanPreferencesKey("lyrics.systemEnabled")
val BluetoothLyricsEnabledKey = booleanPreferencesKey("lyrics.bluetoothEnabled")
val FloatingLyricsFontScaleKey = floatPreferencesKey("floatingLyrics.fontScale")


/**
 * The quality streaming asks for, and whether spatial audio is wanted. A track that lacks the chosen
 * quality is served the next lower one, so these two say what is asked for, never what is played.
 */
val AudioQualityKey = stringPreferencesKey("playback.audioQuality")
val SpatialAudioKey = booleanPreferencesKey("playback.spatialAudio")

/** The single NetEase-era quality key, read once to move an existing choice onto [AudioQualityKey]. */
val LegacyMusicQualityKey = stringPreferencesKey("musicQuality")


val DynamicThemeKey = booleanPreferencesKey("dynamicTheme")
const val DefaultAccentColorArgb = 0xFFFF3B30L
val AccentColorKey = longPreferencesKey("accentColor")
const val DefaultInterfaceLetterSpacing = 0.4f
const val MaxInterfaceLetterSpacing = 1.4f
val InterfaceLetterSpacingKey = floatPreferencesKey("interfaceLetterSpacing")
val PlayerActionKey = stringPreferencesKey("playerBottomAction")

val NormalLyricTextSizeKey = stringPreferencesKey("lyricTextSize")
val NormalLyricTextWeightKey = intPreferencesKey("lyricTextWeight")
val NormalLyricTextBoldKey = booleanPreferencesKey("lyricTextBold")

val AccompanimentLyricTextSizeKey = stringPreferencesKey("accompanimentLyricTextSize")
val TranslationLyricTextWeightKey = intPreferencesKey("translationLyricTextWeight")
val AccompanimentLyricTextBoldKey = booleanPreferencesKey("accompanimentLyricTextBold")

val LoopPlaybackKey = booleanPreferencesKey("loopPlayback")
val AllowConcurrentPlaybackKey = booleanPreferencesKey("playback.allowConcurrentPlayback")
val AudioOutputModeKey = stringPreferencesKey("playback.audioOutputMode")
val PreviousPlaybackKey = booleanPreferencesKey("previousPlayback")
val NoAudioSourceKey = booleanPreferencesKey("noAudioSource")
val IsShuffleModeKey = booleanPreferencesKey("shuffleMode")
val RepeatModeKey = intPreferencesKey("repeatMode")
val PlaybackSnapshotKey = stringPreferencesKey("playback.snapshot")
val RestorePlaybackPositionKey = booleanPreferencesKey("playback.restorePosition")
val RestorePlaybackStateKey = booleanPreferencesKey("playback.restoreState")
val NotificationLeftActionKey = stringPreferencesKey("notification.leftAction")
val NotificationRightActionKey = stringPreferencesKey("notification.rightAction")
val QueueModesIntroDismissedKey = booleanPreferencesKey("player.queueModesIntroDismissed")

val AutoMixEnabledKey = booleanPreferencesKey("autoMix.enabled")
val AutoMixModeKey = stringPreferencesKey("autoMix.mode")
val AutoMixDurationKey = floatPreferencesKey("autoMix.fixedDuration")
val AutoMixFadeCurveKey = stringPreferencesKey("autoMix.fadeCurve")
val AutoMixTempoMatchingKey = booleanPreferencesKey("autoMix.tempoMatchingEnabled")
val AutoMixMaxTempoAdjustmentKey = floatPreferencesKey("autoMix.maximumTempoAdjustmentPercent")
val AutoMixTransitionBarsKey = intPreferencesKey("autoMix.transitionBars")
val AutoMixTailCutBarsKey = intPreferencesKey("autoMix.tailCutBars")
val AutoMixSkipsQuietOpeningKey = booleanPreferencesKey("autoMix.skipsQuietOpening")
val AutoMixMinimumConfidenceKey = floatPreferencesKey("autoMix.minimumAnalysisConfidence")
val AutoMixFallbackBehaviorKey = stringPreferencesKey("autoMix.fallbackBehavior")
val EqualizerEnabledKey = booleanPreferencesKey("equalizer.enabled")
val EqualizerPresetKey = stringPreferencesKey("equalizer.preset")
val EqualizerPreampKey = floatPreferencesKey("equalizer.preamp")
val EqualizerBandGainsKey = stringPreferencesKey("equalizer.bandGains")

val DevModeKey = booleanPreferencesKey("dev_mode")

// 原图封面
val OriginalCoverKey = booleanPreferencesKey("originalCover")
val ProgressBarStyleKey = stringPreferencesKey("progressBarStyle")

val MeshFlowSpeedKey = floatPreferencesKey("meshFlowSpeed")
val MeshRenderScaleKey = floatPreferencesKey("meshRenderScale")
val MeshStaticModeKey = booleanPreferencesKey("meshStaticMode")
val MeshPlayingKey = booleanPreferencesKey("meshPlaying")
val MeshLowFreqVolumeKey = floatPreferencesKey("meshLowFreqVolume")
val MeshSubdivisionKey = intPreferencesKey("meshSubdivision")

val LibraryStyleKey = stringPreferencesKey("libraryStyle")
val LibraryDefaultPageKey = stringPreferencesKey("libraryDefaultPage")
val KeepBottomBarExpandedKey = booleanPreferencesKey("appearance.keepBottomBarExpanded")
val HorizontalSafeAreaEnabledKey = booleanPreferencesKey("appearance.horizontalSafeAreaEnabled")
val BottomFloatingContentExtraSpacingKey = intPreferencesKey("appearance.bottomFloatingContentExtraSpacing")
const val DefaultBottomFloatingContentExtraSpacing = 8
const val MaxBottomFloatingContentExtraSpacing = 64
val LiquidGlassEnabledKey = booleanPreferencesKey("appearance.liquidGlassEnabled")
val LegacyApiCompatibilityNoticeShownKey = booleanPreferencesKey("appearance.legacyApiCompatibilityNoticeShown")
val GlassHdrEffectsKey = booleanPreferencesKey("appearance.glassHdrEffects")
val ReduceTransparencyKey = booleanPreferencesKey("appearance.reduceTransparency")
val ColorfulDetailBackgroundsKey = booleanPreferencesKey("appearance.colorfulDetailBackgrounds")
val PredictiveBackAnimationEnabledKey = booleanPreferencesKey("appearance.predictiveBackAnimationEnabled")

val PlayerKeepScreenOnKey = booleanPreferencesKey("player.keepScreenOn")
val PlaylistCoverStyleKey = stringPreferencesKey("playlistCoverStyle")
val PlaylistTrackTableHeaderKey = booleanPreferencesKey("playlistTrackTableHeader")

val DownloadPathKey = stringPreferencesKey("downloadPath")
val DownloadQualityKey = stringPreferencesKey("downloadQuality")
val AutoCacheEnabledKey = booleanPreferencesKey("automaticCache.enabled")
val AutoCachePlaybackThresholdKey = intPreferencesKey("automaticCache.playbackThreshold")
val AutoCacheQualityKey = stringPreferencesKey("automaticCache.quality")
val ImageCacheLimitMbKey = intPreferencesKey("imageCacheLimitMb")
val MusicCacheLimitMbKey = intPreferencesKey("musicCacheLimitMb")
const val DefaultImageCacheLimitMb = 250
const val DefaultMusicCacheLimitMb = 10 * 1024
val DownloadsEnabledKey = booleanPreferencesKey("content.downloadsEnabled")
val ListeningHistoryEnabledKey = booleanPreferencesKey("content.listeningHistoryEnabled")
val FindMusicTabEnabledKey = booleanPreferencesKey("navigation.findMusicTabEnabled")
val LibraryTabEnabledKey = booleanPreferencesKey("navigation.libraryTabEnabled")
val DownloadsTabEnabledKey = booleanPreferencesKey("navigation.downloadsTabEnabled")
val ListeningHistoryTabEnabledKey = booleanPreferencesKey("navigation.listeningHistoryTabEnabled")
val NavigationTabOrderKey = stringPreferencesKey("navigation.tabOrder")
val AppAppearanceKey = stringPreferencesKey("application.appearance")
val LastSelectedTabKey = stringPreferencesKey("navigation.lastSelectedTab")
val BetaUpdatesEnabledKey = booleanPreferencesKey("application.betaUpdatesEnabled")

enum class LibraryStyle {
    AppleMusic,
    Default,
}

enum class AppAppearance { System, Light, Dark }

enum class AudioOutputMode { AudioTrack, AAudio, OpenSLES, UsbBitPerfect }

enum class AutoMixMode { Smart, Fixed }
enum class AutoMixFadeCurve { EqualPower, Smooth, Linear }


enum class PlaylistCoverStyle {
    Cover,
    FirstSongImage,
    Combination
}

/**
 * The audio quality a person picks, best last. [text] is what sources are asked for; a track without
 * that rendition is served the next lower one. Dolby Atmos is not a rung here: it is the separate
 * spatial audio switch, and only a track mixed in Atmos is asked for it.
 */
enum class AudioQuality(val text: String, val labelRes: Int, val detailRes: Int) {
    EFFICIENT("efficient", R.string.audio_quality_efficient, R.string.audio_quality_efficient_detail),
    HIGH("high", R.string.audio_quality_high, R.string.audio_quality_high_detail),
    LOSSLESS("lossless", R.string.audio_quality_lossless, R.string.audio_quality_lossless_detail),
    HIRES("hires", R.string.audio_quality_hires, R.string.audio_quality_hires_detail);

    companion object {
        /** The stored name, or null for a value this build does not know (an older or newer one). */
        fun fromStored(value: String?): AudioQuality? = entries.firstOrNull { it.name == value }
    }
}

enum class LyricTextSize(val text: Int) {
    Size16(16),
    Size17(17),
    Size18(18),
    Size19(19),
    Size20(20),
    Size21(21),
    Size22(22),
    Size23(23),
    Size24(24),
    Size25(25),
    Size26(26),
    Size27(27),
    Size28(28),
    Size29(29),
    Size30(30),
    Size31(31),
    Size32(32),
    Size33(33),
    Size34(34),
    Size35(35),
    Size36(36),
    Size37(37),
    Size38(38),
    Size39(39),
    Size40(40),
    Size41(41),
    Size42(42),
    Size43(43),
    Size44(44),
    Size45(45),
    Size46(46),
    Size47(47),
    Size48(48)
}

enum class ProgressBarStyle(val label: String) {
    WAVE("动态波浪"),       // 原来的波浪样式
    LINEAR("正常样式")   // 新写的直线样式
}

val FlymeStatusBarLyricsEnabledKey = booleanPreferencesKey("lyrics.flymeStatusBarEnabled")
