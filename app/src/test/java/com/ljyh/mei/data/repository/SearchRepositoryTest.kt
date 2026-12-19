package com.ljyh.mei.data.repository

import com.google.gson.JsonParser
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.apple.web.AppleMusicMapper
import com.ljyh.mei.ui.screen.search.decodeSearchHistory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchRepositoryTest {
    private val mapper = AppleMusicMapper()

    @Test fun searchResultsPreserveOpaquePlaylistOwnershipAndCategory() {
        val id = "pl.9223372036854775806"
        val resource = JsonParser.parseString("""
            {"type":"playlists","id":"$id","attributes":{"name":"Recommended"}}
        """).asJsonObject
        val result = mapper.item(resource) as SourceItem.PlaylistItem
        assertEquals(PlaylistRef(ProviderIds.APPLE_MUSIC, id), result.playlist.ref)
        assertEquals("Recommended", result.playlist.title)
        assertEquals(listOf("Live", "Song"), decodeSearchHistory("""["Live"," Live ","Song"]"""))
    }

    @Test fun numericIdentitiesRetainAllDigitsAndMalformedIdentitiesAreRejected() {
        val resource = JsonParser.parseString("""
            {"type":"playlists","id":9223372036854775806,"attributes":{"name":"Playlist"}}
        """).asJsonObject
        assertEquals("9223372036854775806", mapper.playlist(resource)?.ref?.playlistId)
        resource.addProperty("id", "bad/id")
        assertNull(mapper.item(resource))
    }
}
