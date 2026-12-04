package com.havenmab.amclient.core.player

import kotlinx.coroutines.flow.StateFlow

data class PlayerState(
    val currentTrackId: String? = null,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
) {
    /** 0..1 的播放进度；时长未知时为 0。 */
    val progress: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs).coerceIn(0f, 1f) else 0f
}

/** UI 背后的播放引擎：现在是 Media3，之后是 MusicKit。 */
interface PlayerBackend {
    val state: StateFlow<PlayerState>

    fun play(trackIds: List<String>, startIndex: Int)

    fun togglePlayPause()

    fun seekTo(positionMs: Long)

    fun skipNext()

    fun skipPrevious()
}
