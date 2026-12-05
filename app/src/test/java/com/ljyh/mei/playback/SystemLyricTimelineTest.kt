package com.ljyh.mei.playback

import androidx.media3.common.C
import com.hchen.superlyricapi.Publisher
import com.hchen.superlyricapi.model.Lyric
import com.ljyh.mei.data.model.MediaMetadata
import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song
import io.github.zennmn.lyrickt.LyricLine
import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.LyricToken
import io.github.zennmn.lyrickt.LyricVoice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemLyricTimelineTest {
    @Test
    fun expiredNegativeCreditsDoNotOverlapTheTimedLyrics() {
        val song = LyricSong(
            timing = "Word",
            lines = listOf(
                LyricLine(begin = -1_000L, end = -1_000L, main = LyricVoice(text = "Writer: Example")),
                LyricLine(begin = -500L, end = -500L, main = LyricVoice(text = "Composer: Example")),
                LyricLine(
                    begin = 0L,
                    end = 1_000L,
                    main = LyricVoice(
                        text = "First line",
                        tokens = listOf(LyricToken(0L, 400L, "First "), LyricToken(400L, 1_000L, "line")),
                        translation = "First translation",
                    ),
                ),
                LyricLine(
                    begin = 1_000L,
                    end = 2_000L,
                    main = LyricVoice(text = "Second line", translation = "Second translation"),
                ),
            ),
        )

        val lines = metadata().toSystemLyricSong(song).lyrics.orEmpty()

        assertEquals(listOf("First line", "Second line"), lines.map { it.text })
        assertEquals(listOf(0L, 1_000L), lines.map { it.begin })
        assertEquals(listOf(1_000L, 2_000L), lines.map { it.end })
        assertEquals(listOf(1_000L, 1_000L), lines.map { it.duration })
        assertEquals(listOf("First translation", "Second translation"), lines.map { it.translation })
        val words = lines.first().words.orEmpty()
        assertEquals(listOf("First ", "line"), words.map { it.text })
        assertEquals(listOf(0L, 400L), words.map { it.begin })
        assertEquals(listOf(400L, 1_000L), words.map { it.end })
        assertEquals(listOf(400L, 600L), words.map { it.duration })
    }

    @Test
    fun aWordCrossingZeroKeepsItsRemainingInterval() {
        val song = LyricSong(
            timing = "Word",
            lines = listOf(
                LyricLine(
                    begin = -200L,
                    end = 600L,
                    main = LyricVoice(
                        text = "First line",
                        tokens = listOf(LyricToken(-200L, 100L, "First "), LyricToken(100L, 600L, "line")),
                        translation = "Translation",
                    ),
                    duetRightAligned = true,
                ),
            ),
        )

        val line = metadata().toSystemLyricSong(song).lyrics.orEmpty().single()

        assertEquals("First line", line.text)
        assertEquals(0L, line.begin)
        assertEquals(600L, line.end)
        assertEquals(600L, line.duration)
        assertEquals("Translation", line.translation)
        assertTrue(line.isAlignedRight)
        assertEquals(listOf(0L, 100L), line.words.orEmpty().map { it.begin })
        assertEquals(listOf(100L, 600L), line.words.orEmpty().map { it.end })
        assertEquals(listOf(100L, 500L), line.words.orEmpty().map { it.duration })
    }

    @Test
    fun lineLyricsUseTheNextStartThenSongDurationForMissingEnds() {
        val song = LyricSong(
            timing = "Line",
            lines = listOf(
                LyricLine(begin = 0L, end = 0L, main = LyricVoice(text = "Opening line")),
                LyricLine(begin = 1_000L, end = 1_000L, main = LyricVoice(text = "First line", translation = "Translation")),
                LyricLine(begin = 2_000L, end = 2_000L, main = LyricVoice(text = "Second line")),
            ),
        )

        val shared = metadata(duration = 5_000).toSystemLyricSong(song)
        val lines = shared.lyrics.orEmpty()

        assertEquals(5_000L, shared.duration)
        assertEquals(listOf(0L, 1_000L, 2_000L), lines.map { it.begin })
        assertEquals(listOf(1_000L, 2_000L, 5_000L), lines.map { it.end })
        assertEquals(listOf(1_000L, 1_000L, 3_000L), lines.map { it.duration })
        assertEquals("Translation", lines[1].translation)
        lines.forEach { assertNull(it.words) }
        assertEquals(5_000L, metadata(duration = 0).toSystemLyricSong(song).lyrics.orEmpty().last().end)
    }

    @Test
    fun blankAndMissingLyricsDoNotExportDisplayTextAsLyrics() {
        val song = LyricSong(
            timing = "Line",
            lines = listOf(
                LyricLine(begin = 0L, end = 1_000L, main = LyricVoice(text = "Display text")),
                LyricLine(begin = 1_000L, end = 2_000L, main = LyricVoice(text = "   ")),
                LyricLine(begin = 2_000L, end = 3_000L, main = LyricVoice()),
            ),
        )

        assertEquals(listOf("Display text"), metadata().toSystemLyricSong(song).lyrics.orEmpty().map { it.text })
        assertTrue(metadata().toSystemLyricSong(null).lyrics.orEmpty().isEmpty())
        assertTrue(metadata().toSystemLyricSong(LyricSong()).lyrics.orEmpty().isEmpty())
    }

    @Test
    fun superLyricUsesPlaybackDurationAndKeepsBackingVocalsIndependentOfTranslation() {
        val song = Song(id = "48", name = "Example", duration = 180_000L, lyrics = listOf(
            RichLyricLine(text = "Lead", begin = 0L, end = 1_000L, translation = "Translation", secondary = "Backing"),
            RichLyricLine(text = "Lead", begin = 1_000L, end = 2_000L, secondary = "Backing", roma = "Roma"),
        ))

        val full = requireNotNull(song.toSuperLyric(null, translation = true, roma = true, playbackDuration = 183_000L))
        assertEquals(183_000L, full.duration)
        assertEquals("Translation", full.lines.first().translation)
        assertEquals(listOf("Backing", "Roma"), full.lines.map { it.phonetic })

        val plain = requireNotNull(song.toSuperLyric(null, translation = false, roma = false, playbackDuration = C.TIME_UNSET))
        assertEquals(0L, plain.duration)
        assertEquals(listOf(null, null), plain.lines.map { it.translation })
        assertEquals(listOf("Backing", "Backing"), plain.lines.map { it.phonetic })
    }

    @Test
    fun legacyPacketsFollowTheClockThroughGapsSeeksAndTheOutro() {
        val song = Song(id = "48", name = "Example", lyrics = listOf(
            RichLyricLine(text = "First", begin = 100L, end = 500L, secondary = "Backing"),
            RichLyricLine(text = "Second", begin = 1_000L, end = 2_000L, translation = "Translation",
                words = listOf(LyricWord(text = "Second", begin = 1_000L, end = 2_000L))),
        ))
        val lyric = requireNotNull(song.toSuperLyric(null, translation = true, roma = true, playbackDuration = 5_000L))

        assertNull(lyric.legacyLineAt(0))
        assertEquals("First", lyric.legacyLineAt(750)?.lyric?.text)
        val second = requireNotNull(lyric.legacyLineAt(1_250))
        assertEquals("Second", second.lyric?.text)
        assertEquals("Translation", second.translation?.text)
        assertEquals(1_000L, second.lyric?.words?.single()?.startTime)
        assertEquals(1, second.currentLyricIndex)
        assertEquals(1_250L, second.position)
        assertEquals("Second", lyric.legacyLineAt(3_200)?.lyric?.text)
        assertEquals("Backing", lyric.legacyLineAt(150)?.secondary?.text)
    }

    @Test
    fun fullPublicationRetriesRejectionsAndRepublishesTheSameSongAfterStop() {
        val song = Song(id = "48", name = "Example", lyrics = listOf(
            RichLyricLine(text = "Line", begin = 0L, end = 1_000L,
                words = listOf(LyricWord(text = "Line", begin = 0L, end = 1_000L))),
        ))
        val lyric = requireNotNull(song.toSuperLyric(null, translation = true, roma = true, playbackDuration = 1_000L))
        val packets = mutableListOf<Lyric>()
        var clears = 0
        val publisher = object : Publisher {
            override fun publish(lyric: Lyric): Publisher.PublishResult {
                packets += lyric
                return when (packets.size) {
                    1 -> Publisher.PublishResult.SERVICE_UNAVAILABLE
                    2 -> Publisher.PublishResult.PAYLOAD_TOO_LARGE
                    else -> Publisher.PublishResult.OK
                }
            }
            override fun clear() { clears++ }
        }
        val publication = SuperLyricTimelinePublication()
        publication.publish(publisher, lyric)
        publication.publish(publisher, lyric)
        publication.publish(publisher, lyric)
        assertEquals(3, packets.size)
        assertNull(packets.last().lines.single().words)
        publication.clear(publisher)
        publication.clear(publisher)
        assertEquals(1, clears)
        publication.publish(publisher, lyric)
        assertEquals(4, packets.size)
        assertEquals(lyric, packets.last())
        publication.disconnected()
        publication.publish(publisher, lyric)
        assertEquals(5, packets.size)
        assertEquals(1, clears)
    }

    private fun metadata(duration: Long = 199_090) = MediaMetadata(
        id = 48,
        title = "Example song",
        coverUrl = "",
        artists = listOf(MediaMetadata.Artist(id = 1, name = "Example artist")),
        duration = duration,
        album = MediaMetadata.Album(id = 1, title = "Example album"),
    )
}
