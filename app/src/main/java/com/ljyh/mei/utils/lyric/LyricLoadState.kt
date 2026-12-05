package com.ljyh.mei.utils.lyric

import io.github.zennmn.lyrickt.LyricSong

/**
 * 当前曲目的歌词快照。
 *
 * [song] 已经带上该曲目的偏移量；[sourceId] 是命中的 [LyricSource.id]。
 */
data class LyricLoadState(
    val song: LyricSong? = null,
    val loading: Boolean = false,
    val sourceId: String? = null,
)
