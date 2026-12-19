package com.ljyh.mei.utils

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.sqlite.db.SimpleSQLiteQuery
import com.ljyh.mei.constants.AccompanimentLyricTextBoldKey
import com.ljyh.mei.constants.AudioQuality
import com.ljyh.mei.constants.AudioQualityKey
import com.ljyh.mei.constants.LegacyMusicQualityKey
import com.ljyh.mei.constants.SpatialAudioKey
import com.ljyh.mei.constants.AccentColorKey
import com.ljyh.mei.constants.DefaultAccentColorArgb
import com.ljyh.mei.constants.MeshAnimationMode
import com.ljyh.mei.constants.MeshAnimationModeKey
import com.ljyh.mei.constants.NormalLyricTextBoldKey
import com.ljyh.mei.constants.NormalLyricTextWeightKey
import com.ljyh.mei.constants.TranslationLyricTextWeightKey
import com.ljyh.mei.constants.ThemeColorMode
import com.ljyh.mei.constants.ThemeColorModeKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
import kotlin.properties.ReadOnlyProperty

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(
    name = "settings",
    produceMigrations = { listOf(LyricWeightMigration, PlaybackQualityMigration, ThemeColorMigration, MeshAnimationModeMigration) },
)

internal object LyricWeightMigration : DataMigration<Preferences> {
    private val keys = listOf(
        NormalLyricTextBoldKey to NormalLyricTextWeightKey,
        AccompanimentLyricTextBoldKey to TranslationLyricTextWeightKey,
    )

    override suspend fun shouldMigrate(currentData: Preferences) = keys.any { (old, _) -> old in currentData }

    override suspend fun migrate(currentData: Preferences): Preferences = currentData.toMutablePreferences().apply {
        for ((old, weight) in keys) {
            val bold = currentData[old] ?: continue
            if (weight !in this) this[weight] = if (bold) 700 else 400
            remove(old)
        }
    }

    override suspend fun cleanUp() = Unit
}

/**
 * Moves the single NetEase-era quality choice onto the two settings it meant: the rung of the ladder
 * and the spatial audio switch. The old names only described Apple Music renditions loosely, so each
 * one maps onto the rung it used to fall back to.
 */
internal object PlaybackQualityMigration : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) =
        AudioQualityKey !in currentData && LegacyMusicQualityKey in currentData

    override suspend fun migrate(currentData: Preferences): Preferences = currentData.toMutablePreferences().apply {
        val (quality, spatial) = when (currentData[LegacyMusicQualityKey]?.uppercase()) {
            "EFFICIENT", "LOW" -> AudioQuality.EFFICIENT to false
            "LOSSLESS" -> AudioQuality.LOSSLESS to false
            "HIRES", "JYMASTER" -> AudioQuality.HIRES to false
            "DOLBY" -> AudioQuality.HIRES to true
            "JYEFFECT", "SKY" -> AudioQuality.LOSSLESS to false
            else -> AudioQuality.HIGH to false
        }
        this[AudioQualityKey] = quality.name
        this[SpatialAudioKey] = spatial
        remove(LegacyMusicQualityKey)
    }

    override suspend fun cleanUp() = Unit
}

internal object ThemeColorMigration : DataMigration<Preferences> {
    private val legacyDynamicThemeKey = booleanPreferencesKey("dynamicTheme")

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        legacyDynamicThemeKey in currentData ||
            (ThemeColorModeKey !in currentData && AccentColorKey in currentData)

    override suspend fun migrate(currentData: Preferences): Preferences = currentData.toMutablePreferences().apply {
        if (ThemeColorModeKey !in this) {
            val customAccent = this[AccentColorKey]?.takeUnless { it == DefaultAccentColorArgb }
            this[ThemeColorModeKey] = when {
                this[legacyDynamicThemeKey] == true -> ThemeColorMode.Artwork
                customAccent != null -> ThemeColorMode.Custom
                else -> ThemeColorMode.Default
            }.name
            if (customAccent == null) remove(AccentColorKey)
        }
        remove(legacyDynamicThemeKey)
    }

    override suspend fun cleanUp() = Unit
}

internal object MeshAnimationModeMigration : DataMigration<Preferences> {
    private val legacyStaticModeKey = booleanPreferencesKey("meshStaticMode")
    private val legacyPlayingKey = booleanPreferencesKey("meshPlaying")

    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        legacyStaticModeKey in currentData || legacyPlayingKey in currentData

    override suspend fun migrate(currentData: Preferences): Preferences = currentData.toMutablePreferences().apply {
        if (MeshAnimationModeKey !in this) {
            this[MeshAnimationModeKey] = when {
                this[legacyStaticModeKey] == true -> MeshAnimationMode.Static
                this[legacyPlayingKey] == false -> MeshAnimationMode.Always
                else -> MeshAnimationMode.FollowPlayback
            }.name
        }
        remove(legacyStaticModeKey)
        remove(legacyPlayingKey)
    }

    override suspend fun cleanUp() = Unit
}

operator fun <T> DataStore<Preferences>.get(key: Preferences.Key<T>): T? =
    runBlocking(Dispatchers.IO) {
        data.first()[key]
    }

fun <T> DataStore<Preferences>.get(key: Preferences.Key<T>, defaultValue: T): T =
    runBlocking(Dispatchers.IO) {
        data.first()[key] ?: defaultValue
    }

fun <T> preference(
    context: Context,
    key: Preferences.Key<T>,
    defaultValue: T,
) = ReadOnlyProperty<Any?, T> { _, _ -> context.dataStore[key] ?: defaultValue }

inline fun <reified T : Enum<T>> enumPreference(
    context: Context,
    key: Preferences.Key<String>,
    defaultValue: T,
) = ReadOnlyProperty<Any?, T> { _, _ -> context.dataStore[key].toEnum(defaultValue) }

@Composable
fun <T> rememberPreference(
    key: Preferences.Key<T>,
    defaultValue: T,
): MutableState<T> {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    val state = remember(key, context) {
        context.dataStore.data
            .map { it[key] ?: defaultValue }
            .distinctUntilChanged()
    }.collectAsState(initial = defaultValue)

    return remember(state, key, coroutineScope) {
        object : MutableState<T> {
            override var value: T
                get() = state.value
                set(value) {
                    coroutineScope.launch {
                        context.dataStore.edit {
                            it[key] = value
                        }
                    }
                }

            override fun component1() = value
            override fun component2(): (T) -> Unit = { value = it }
        }
    }
}

@Composable
inline fun <reified T : Enum<T>> rememberEnumPreference(
    key: Preferences.Key<String>,
    defaultValue: T,
): MutableState<T> {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()

    // 监听 Flow
    val state = remember(key, context) {
        context.dataStore.data
            .map { it[key].toEnum(defaultValue = defaultValue) }
            .distinctUntilChanged()
    }.collectAsState(initial = defaultValue)

    return remember(state, key, coroutineScope) {
        object : MutableState<T> {
            override var value: T
                get() = state.value
                set(value) {
                    coroutineScope.launch {
                        context.dataStore.edit {
                            it[key] = value.name
                        }
                    }
                }

            override fun component1() = value
            override fun component2(): (T) -> Unit = { value = it }
        }
    }
}

// 辅助扩展函数保持不变
inline fun <reified T : Enum<T>> String?.toEnum(defaultValue: T): T =
    this?.let { value ->
        enumValues<T>().firstOrNull { it.name.equals(value, ignoreCase = true) }
    } ?: defaultValue

fun String.toSQLiteQuery(): SimpleSQLiteQuery = SimpleSQLiteQuery(this)

fun String.toInetSocketAddress(): InetSocketAddress {
    val (host, port) = split(":")
    return InetSocketAddress.createUnresolved(host, port.toInt())
}
