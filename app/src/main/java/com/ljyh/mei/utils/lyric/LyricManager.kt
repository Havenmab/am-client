package com.ljyh.mei.utils.lyric

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.source.lyrics.LyricFetchResult
import com.ljyh.mei.source.lyrics.LyricRepository
import com.ljyh.mei.utils.dataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.zennmn.lyrickt.LyricSong
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * 当前曲目的歌词。
 *
 * [state] 始终描述最近一次 [loadLyrics] 传入的曲目：切歌时同步发布 loading 并清空旧歌词，
 * 所以调用方在 [loadLyrics] 之后读 [state] 不会拿到上一首的歌词。
 */
@Singleton
class LyricManager @Inject constructor(
    private val repository: LyricRepository,
    @ApplicationContext private val context: Context,
) {
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())
    private val mutableState = MutableStateFlow(LyricLoadState())
    val state: StateFlow<LyricLoadState> = mutableState.asStateFlow()

    private var currentKey: String? = null
    private var generation = 0L
    private var loadJob: Job? = null
    private var preloadJob: Job? = null
    private var preloadingKey: String? = null
    private var rawSong: LyricSong? = null
    private var rawSourceId: String? = null
    private var offsetMs = 0
    /** 当前曲目来源给出的歌词预判；null 表示来源要查了才知道。 */
    private var expected: Boolean? = null
    private val preloaded = LinkedHashMap<String, LyricFetchResult>()

    fun loadLyrics(metadata: MediaMetadata, forceReload: Boolean = false) {
        val key = metadata.lyricStorageKey()
        if (!forceReload && currentKey == key) return
        val sameTrack = currentKey == key
        currentKey = key
        val load = ++generation
        loadJob?.cancel()
        if (!sameTrack) {
            rawSong = null
            rawSourceId = null
            offsetMs = 0
        }
        // 来源在曲目元数据里就带着有没有歌词，切歌的同一刻就能决定歌词页展开还是收起。
        expected = metadata.hasLyrics
        if (metadata.stationStream != null) {
            publish(loading = false)
            return
        }
        publish(loading = true)
        loadJob = scope.launch {
            val offset = readOffset(key)
            if (!isCurrent(key, load)) return@launch
            offsetMs = offset
            val result = preloaded.remove(key) ?: repository.load(metadata.toLyricQuery())
            if (!isCurrent(key, load)) return@launch
            rawSong = result?.song
            rawSourceId = result?.sourceId
            publish(loading = false)
        }
    }

    fun preloadLyrics(metadata: MediaMetadata) {
        if (metadata.stationStream != null) return
        val key = metadata.lyricStorageKey()
        if (key == currentKey || preloaded.containsKey(key)) return
        if (preloadJob?.isActive == true && preloadingKey == key) return
        preloadingKey = key
        preloadJob?.cancel()
        preloadJob = scope.launch {
            try {
                val result = repository.load(metadata.toLyricQuery()) ?: return@launch
                preloaded[key] = result
                while (preloaded.size > MAX_PRELOADED) {
                    preloaded.remove(preloaded.keys.first())
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.tag(TAG).w(error, "Lyric preload failed")
            } finally {
                if (preloadingKey == key) preloadingKey = null
            }
        }
    }

    fun cancelAll() {
        generation++
        loadJob?.cancel()
        loadJob = null
        preloadJob?.cancel()
        preloadJob = null
        preloadingKey = null
        currentKey = null
        rawSong = null
        rawSourceId = null
        offsetMs = 0
        expected = null
        mutableState.value = LyricLoadState()
    }

    fun adjustLyricOffset(metadata: MediaMetadata, deltaMs: Int) {
        updateOffset(metadata) { current ->
            (current.toLong() + deltaMs).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        }
    }

    fun resetLyricOffset(metadata: MediaMetadata) {
        updateOffset(metadata) { 0 }
    }

    private fun updateOffset(metadata: MediaMetadata, transform: (Int) -> Int) {
        val key = metadata.lyricStorageKey()
        if (key != currentKey) return
        offsetMs = transform(offsetMs)
        publish(loading = mutableState.value.loading)
        scope.launch { writeOffset(key, offsetMs) }
    }

    private fun publish(loading: Boolean) {
        mutableState.value = LyricLoadState(
            song = rawSong?.withOffset(offsetMs),
            loading = loading,
            sourceId = rawSourceId,
            available = rawSong != null || loading && expected != false,
        )
    }

    private fun isCurrent(key: String, load: Long) = key == currentKey && load == generation

    private suspend fun readOffset(key: String): Int =
        context.dataStore.data.first()[intPreferencesKey(offsetKey(key))] ?: 0

    private suspend fun writeOffset(key: String, offset: Int) {
        context.dataStore.edit { preferences ->
            val preferenceKey = intPreferencesKey(offsetKey(key))
            if (offset == 0) preferences.remove(preferenceKey) else preferences[preferenceKey] = offset
        }
    }

    private fun offsetKey(key: String) = "lyric_offset_ms_$key"

    private companion object {
        const val TAG = "LyricManager"
        const val MAX_PRELOADED = 8
    }
}
