package com.ljyh.mei.source.lyrics

import com.ljyh.mei.utils.lyric.LyricQuery
import com.ljyh.mei.utils.lyric.LyricSource
import io.github.zennmn.lyrickt.LyricLine
import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.LyricVoice
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricRepositoryTest {
    private class FakeSource(
        override val id: String,
        override val priority: Int,
        private val ttml: String?,
    ) : LyricSource {
        var calls = 0
            private set

        override suspend fun fetch(query: LyricQuery): String? {
            calls++
            return ttml
        }
    }

    private class MemoryCache : LyricTextCache {
        val entries = mutableMapOf<Pair<String, String>, String>()

        override suspend fun read(trackId: String, sourceId: String) = entries[trackId to sourceId]

        override suspend fun write(trackId: String, sourceId: String, ttml: String) {
            entries[trackId to sourceId] = ttml
        }

        override suspend fun delete(trackId: String, sourceId: String) {
            entries.remove(trackId to sourceId)
        }
    }

    private class FakeParser(private val songs: Map<String, LyricSong>) : LyricParser {
        override suspend fun parse(ttml: String) = songs[ttml]
    }

    private val song = LyricSong(
        timing = "Line",
        lines = listOf(LyricLine(begin = 1_000L, end = 2_000L, main = LyricVoice(text = "Line"))),
    )

    private fun query(trackId: String = "1440857781") = LyricQuery(
        trackId = trackId,
        title = "Title",
        artist = "Artist",
        album = null,
        durationMs = 2_000L,
        isrc = null,
    )

    @Test
    fun ordersSourcesByPriorityThenId() {
        val ordered = orderLyricSources(
            setOf(
                FakeSource("amll-ttml-db", 10, null),
                FakeSource("apple-music", 0, null),
                FakeSource("backup", 10, null),
            ),
        )
        assertEquals(listOf("apple-music", "amll-ttml-db", "backup"), ordered.map { it.id })
    }

    @Test
    fun returnsTheFirstHitAndDoesNotConsultLaterSources() = runBlocking {
        val apple = FakeSource("apple-music", 0, "apple-ttml")
        val amll = FakeSource("amll-ttml-db", 10, "amll-ttml")
        val cache = MemoryCache()
        val repository = LyricRepository(
            setOf(amll, apple),
            cache,
            FakeParser(mapOf("apple-ttml" to song, "amll-ttml" to song)),
        )

        val result = repository.load(query())

        assertEquals("apple-music", result?.sourceId)
        assertEquals(song, result?.song)
        assertEquals(1, apple.calls)
        assertEquals(0, amll.calls)
        assertEquals("apple-ttml", cache.entries["1440857781" to "apple-music"])
    }

    @Test
    fun skipsSourcesWithoutLyricsInPriorityOrder() = runBlocking {
        val apple = FakeSource("apple-music", 0, null)
        val amll = FakeSource("amll-ttml-db", 10, null)
        val repository = LyricRepository(setOf(amll, apple), MemoryCache(), FakeParser(emptyMap()))

        assertNull(repository.load(query()))
        assertEquals(1, apple.calls)
        assertEquals(1, amll.calls)
    }

    @Test
    fun dropsAnUnparsableCachedEntryAndRefetches() = runBlocking {
        val amll = FakeSource("amll-ttml-db", 10, null)
        val cache = MemoryCache().apply { entries["1440857781" to "amll-ttml-db"] = "broken" }
        val repository = LyricRepository(setOf(amll), cache, FakeParser(emptyMap()))

        assertNull(repository.load(query()))
        assertTrue(cache.entries.isEmpty())
        assertEquals(1, amll.calls)
    }

    @Test
    fun reusesACachedEntryWithoutCallingTheSource() = runBlocking {
        val amll = FakeSource("amll-ttml-db", 10, null)
        val cache = MemoryCache().apply { entries["1440857781" to "amll-ttml-db"] = "cached-ttml" }
        val repository = LyricRepository(setOf(amll), cache, FakeParser(mapOf("cached-ttml" to song)))

        val result = repository.load(query())

        assertEquals("amll-ttml-db", result?.sourceId)
        assertEquals(0, amll.calls)
    }
}
