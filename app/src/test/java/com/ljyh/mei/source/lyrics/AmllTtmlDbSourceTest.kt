package com.ljyh.mei.source.lyrics

import com.ljyh.mei.utils.lyric.LyricQuery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AmllTtmlDbSourceTest {
    private fun query(trackId: String) = LyricQuery(
        trackId = trackId,
        title = "Title",
        artist = "Artist",
        album = null,
        durationMs = 1_000L,
        isrc = null,
    )

    @Test
    fun buildsTheDatabaseUrlForPositiveIntegerIds() {
        assertEquals(
            "https://raw.githubusercontent.com/amll-dev/amll-ttml-db/refs/heads/main/am-lyrics/1440857781.ttml",
            amllTtmlUrl("1440857781"),
        )
    }

    @Test
    fun rejectsIdsThatAreNotPositiveIntegers() {
        listOf("", "0", "-42", "local_42", "1440857781a", "mei:track:v1:abc")
            .forEach { assertNull(amllTtmlUrl(it)) }
    }

    @Test
    fun returnsNullWithoutTouchingTheNetworkForUnsupportedIds() = runBlocking {
        assertNull(AmllTtmlDbSource().fetch(query("local_42")))
    }
}
