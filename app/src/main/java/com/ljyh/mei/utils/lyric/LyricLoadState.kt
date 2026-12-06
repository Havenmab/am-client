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
    /**
     * 歌词页现在能不能展开。来源已经判定没歌词时，切歌的同一刻就是 false；
     * 加载中按来源的预判给页面准备时间，加载完没有歌词就收起。
     */
    val available: Boolean = true,
)
