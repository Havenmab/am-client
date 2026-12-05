package com.ljyh.mei.ui.component.player.component

import androidx.datastore.preferences.core.booleanPreferencesKey

/**
 * LyricKt 视图的呈现开关。
 *
 * 键先放在这里，是因为 `constants/` 不在歌词视图任务的写入范围内；合并后应迁到
 * `constants/PreferenceKeys.kt` 与其它键集中管理。
 */
internal val LyricDistanceBlurEnabledKey = booleanPreferencesKey("lyrics.distanceBlurEnabled")
internal val LyricLightweightModeKey = booleanPreferencesKey("lyrics.lightweightMode")
