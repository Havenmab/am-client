package com.ljyh.mei.ui.component.player.component

import io.github.zennmn.lyrickt.LyricLine
import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.LyricToken
import io.github.zennmn.lyrickt.LyricVoice
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLyricToolsTest {
    @Test
    fun emptySongsAndBlankAnnotationsAreUnavailable() {
        val noSong: LyricSong? = null
        val song = LyricSong(
            lines = listOf(
                LyricLine(
                    begin = 0L,
                    end = 1_000L,
                    main = LyricVoice(translation = "  ", pronunciation = "\n"),
                    background = LyricVoice(),
                ),
            ),
        )

        assertFalse(noSong.hasTranslation())
        assertFalse(LyricSong().hasPronunciation())
        assertFalse(song.hasTranslation())
        assertFalse(song.hasPronunciation())
    }

    @Test
    fun annotationsInBackgroundVoicesAreAvailable() {
        val song = LyricSong(
            lines = listOf(
                LyricLine(
                    begin = 0L,
                    end = 1_000L,
                    main = LyricVoice(text = "Main"),
                    background = LyricVoice(translation = "背景翻译", pronunciation = "haikei"),
                ),
            ),
        )

        assertTrue(song.hasTranslation())
        assertTrue(song.hasPronunciation())
    }

    @Test
    fun tokenPronunciationMakesThePronunciationOptionAvailable() {
        val song = LyricSong(
            lines = listOf(
                LyricLine(
                    begin = 0L,
                    end = 1_000L,
                    main = LyricVoice(
                        text = "歌",
                        tokens = listOf(LyricToken(0L, 1_000L, "歌", pronunciation = "うた")),
                    ),
                ),
            ),
        )

        assertTrue(song.hasPronunciation())
    }
}
