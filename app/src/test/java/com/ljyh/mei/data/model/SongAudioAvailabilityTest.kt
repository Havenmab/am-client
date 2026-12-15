package com.ljyh.mei.data.model

import com.google.gson.Gson
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Metadata mapping for the catalog models.
 *
 * The former NetEase/QQ "availableMusicQualities" cases were dropped together with those protocol
 * models (919d547); what remains pins the translation and long-id mapping that still exist.
 */
class SongAudioAvailabilityTest {
    private val gson = Gson()

    @Test
    fun playlistAndDailySongsAcceptMissingEmptyAndPresentTranslations() {
        for ((translations, expected) in listOf("null" to null, "[]" to null, "[\"Translation\"]" to "Translation")) {
            val json = """{"id":1,"name":"Song","ar":[],"al":{"id":2,"name":"Album","picUrl":""},"tns":$translations}"""
            assertEquals(expected, gson.fromJson(json, PlaylistDetail.Playlist.Track::class.java).toMediaMetadata().tns)
        }
    }

    @Test
    fun albumSongMetadataRetainsDistinctLongAlbumIdentity() {
        val song = gson.fromJson(
            """{"id":3447570734,"name":"Track title","dt":180000,"ar":[{"id":1,"name":"Artist"}],"al":{"id":3000000001,"name":"Album title","pic":123}}""",
            AlbumDetail.Song::class.java,
        )

        val metadata = song.toMediaMetadata()

        assertEquals(3_447_570_734L, metadata.id)
        assertEquals("Track title", metadata.title)
        assertEquals(3_000_000_001L, metadata.album.id)
        assertEquals("Album title", metadata.album.title)
    }
}
