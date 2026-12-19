package com.ljyh.mei.playback

import com.google.gson.Gson
import com.ljyh.mei.playback.queue.PlaylistContinuation
import com.ljyh.mei.playback.queue.PlaylistQueueSource
import com.ljyh.mei.source.api.AccountRevisionCapability
import com.ljyh.mei.source.api.MusicProvider
import com.ljyh.mei.source.api.PageRequest
import com.ljyh.mei.source.api.SourceCapability
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceStatus
import com.ljyh.mei.source.core.ProviderRegistry
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceArtist
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourcePage
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class PlaylistPagingTest {
    private fun song(id: String) = Track(TrackRef(ProviderIds.APPLE_MUSIC, id), id, listOf(SourceArtist("Band")))
    private val a = song("A")
    private val b = song("B")

    @Test fun coldRestoreWaitsForTheSavedAccountButRejectsAReplacement() = runTest {
        for (account in listOf("old", "new")) {
            val source = object : MusicProvider, AccountRevisionCapability {
                override val id = ProviderIds.APPLE_MUSIC
                override val displayName = "Fixture"
                override val capabilities = setOf(SourceCapability.PLAYLIST)
                override val accountRevision = MutableStateFlow<String?>(null)
                override val status get() = if (accountRevision.value == null) SourceStatus.NEEDS_CONFIGURATION
                    else SourceStatus.READY
            }
            val registry = ProviderRegistry(listOf(source))
            val owner = async(start = CoroutineStart.UNDISPATCHED) { registry.playlistOwner(source.id, "old") }
            assertFalse(owner.isCompleted)
            source.accountRevision.value = account
            assertEquals(source.takeIf { account == "old" }, owner.await())
        }
    }

    @Test fun networkRecoveryRetriesTheSamePageAndStopsOnQueueChange() = runTest {
        val start = PageRequest(60, 100, "next")
        val paging = PlaylistPaging(listOf(a.ref), "", start)
        var attempts = 0
        val result = paging.fetchNext({ true }) { request ->
            assertEquals(start, request)
            when (++attempts) {
                1 -> throw SourceException(SourceErrorCode.NETWORK)
                2 -> throw SourceException(SourceErrorCode.TIMEOUT)
                else -> SourcePage(listOf(b), true, "last")
            }
        }
        assertEquals(3, attempts)
        assertEquals(listOf(b), paging.accept(checkNotNull(result)))
        var active = true
        assertNull(paging.fetchNext({ active }) {
            active = false
            SourcePage(listOf(a))
        })
        assertNull(paging.fetchNext({ false }) { error("Replaced queue must not be read") })
    }

    @Test fun restoredQueueVerifiesEveryOccurrenceAcrossPageBoundaries() {
        val paging = PlaylistPaging(listOf(a.ref, b.ref, a.ref), "")
        assertEquals(emptyList<Track>(), paging.accept(SourcePage(listOf(a, b), true, "next")))
        assertEquals(PageRequest(2, 100, "next"), paging.request)
        assertEquals(listOf(a, b), paging.accept(SourcePage(listOf(a, a, b))))
        assertNull(paging.request)
    }

    @Test fun liveCursorSkipsThePrefixAndFiltersEveryNewPage() {
        val start = PageRequest(60, 100, "next")
        val paging = PlaylistPaging(listOf(a.ref), "  a   BAND ", start)
        assertEquals(start, paging.request)
        val other = song("Other").copy(artists = listOf(SourceArtist("Different")))
        assertEquals(emptyList<Track>(), paging.accept(SourcePage(listOf(other), true, "last")))
        assertEquals(PageRequest(61, 100, "last"), paging.request)
        assertEquals(listOf(a), paging.accept(SourcePage(listOf(other, a))))
    }

    @Test fun changedOrShortenedPlaylistNeverAppendsUnverifiedRows() {
        for (rows in listOf(listOf(a), listOf(b, a), listOf(a, a, b))) {
            val paging = PlaylistPaging(listOf(a.ref, b.ref), "")
            assertThrows(SourceException::class.java) { paging.accept(SourcePage(rows)) }
        }
    }

    @Test fun invalidOrCyclicCursorsStopPagination() {
        for (cursor in listOf(null, "", "one", "two")) {
            val paging = PlaylistPaging(emptyList(), "")
            paging.accept(SourcePage(listOf(a), true, "one"))
            paging.accept(SourcePage(listOf(b), true, "two"))
            assertThrows(SourceException::class.java) { paging.accept(SourcePage(listOf(a), true, cursor)) }
        }
    }

    @Test fun checkpointPersistsOwnerAndQueryButNeverTheLiveCursor() {
        val source = PlaylistQueueSource(0, providerId = ProviderIds.APPLE_MUSIC, sourcePlaylistId = "pl.1",
            continuation = PlaylistContinuation("account", "live", PageRequest(60, 100, "ephemeral")))
        val gson = Gson()
        val encoded = gson.toJson(source)
        assertFalse(encoded.contains("ephemeral"))
        assertEquals(source.copy(continuation = PlaylistContinuation("account", "live")),
            gson.fromJson(encoded, PlaylistQueueSource::class.java))
        assertNull(gson.fromJson("""{"playlistId":5}""", PlaylistQueueSource::class.java).continuation)
    }

    @Test fun mergingRandomPagesKeepsHistoryCurrentAndPreparedNextSong() {
        val random = Random(42)
        for (size in 1..40) {
            val original = (0 until size).shuffled(random)
            original.forEachIndexed { position, current ->
                val order = extendPlaylistOrder(original, current, 13, random)
                assertEquals(original.take(position + 2), order.take(minOf(size, position + 2)))
                assertEquals(original, order.filter { it < size })
                assertEquals((0 until size + 13).toList(), order.sorted())
            }
        }
    }
}
