package com.ljyh.mei.ui.screen.history

import com.ljyh.mei.data.model.MediaMetadata
import org.junit.Assert.assertEquals
import org.junit.Test

class HistoryMergeTest {
    @Test
    fun localHistoryIsSortedAndDeduplicated() {
        val result = mergeHistoryEntries(
            listOf(
                entry(1, "local-old", 100_000),
                entry(1, "local-new", 200_000),
                entry(2, "local-unknown"),
            ),
        )

        assertEquals(listOf(1L, 2L), result.map { it.song.id })
        assertEquals("local-new", result.first().key)
    }

    @Test
    fun localHistoryKeepsTheLatestPlaybackTimeForEachSong() {
        val result = mergeHistoryEntries(listOf(entry(1, "local-new", 200), entry(1, "local-old", 100)))

        assertEquals(listOf("local-new"), result.map(ListeningHistoryEntry::key))
    }

    private fun entry(id: Long, key: String, playedAt: Long? = null, hasAlternateVersion: Boolean = false) = ListeningHistoryEntry(
        key = key,
        song = MediaMetadata(
            id = id,
            title = "Song $id",
            coverUrl = "",
            artists = listOf(MediaMetadata.Artist(id, "Artist $id")),
            duration = 180_000,
            album = MediaMetadata.Album(id, "Album $id"),
            hasAlternateVersion = hasAlternateVersion,
        ),
        playedAt = playedAt,
    )
}
