package com.ljyh.mei.utils.lyric

import io.github.zennmn.lyrickt.LyricLine
import io.github.zennmn.lyrickt.LyricRuby
import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.LyricToken
import io.github.zennmn.lyrickt.LyricVoice

/** 把偏移量加到所有 begin/end 上再发布，不改 LyricKt 本体；时间不会小于 0。 */
internal fun LyricSong.withOffset(offsetMs: Int): LyricSong {
    if (offsetMs == 0) return this
    val delta = offsetMs.toLong()
    return copy(lines = lines.map { it.shifted(delta) })
}

private fun LyricLine.shifted(delta: Long): LyricLine = copy(
    begin = begin.shifted(delta),
    end = end.shifted(delta),
    main = main.shifted(delta),
    background = background.shifted(delta),
    paragraphBegin = paragraphBegin?.shifted(delta),
    paragraphEnd = paragraphEnd?.shifted(delta),
)

private fun LyricVoice.shifted(delta: Long): LyricVoice = copy(
    tokens = tokens.map { it.shifted(delta) },
    begin = begin?.shifted(delta),
    end = end?.shifted(delta),
)

private fun LyricToken.shifted(delta: Long): LyricToken = copy(
    begin = begin.shifted(delta),
    end = end.shifted(delta),
    ruby = ruby.map { it.shifted(delta) },
)

private fun LyricRuby.shifted(delta: Long): LyricRuby = copy(
    begin = begin?.shifted(delta),
    end = end?.shifted(delta),
)

private fun Long.shifted(delta: Long): Long = (this + delta).coerceAtLeast(0L)
