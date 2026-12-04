package com.havenmab.amclient.core.model

/** 一首可播放的曲目。id 在所属音源内唯一，跨音源不保证。 */
data class Track(
    val id: String,
    val sourceId: String,
    val title: String,
    val artist: String,
    val album: String? = null,
    val durationMs: Long = 0L,
    val artworkUri: String? = null,
)
