package com.ljyh.mei.source.apple.web

import com.google.gson.Gson
import com.google.gson.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The artwork template lives under a resource's `attributes`, which is what the mapper passes. Reading
 * it one level too deep returned an empty URL for every item, so every cover rendered as a placeholder.
 */
class AppleMusicMapperTest {
    private val mapper = AppleMusicMapper()
    private val gson = Gson()

    @Test fun trackArtworkTemplateIsResolved() {
        val track = mapper.track(gson.fromJson(TRACK, JsonObject::class.java))

        assertEquals("https://is1-ssl.mzstatic.com/image/thumb/Music/300x300bb.jpg", track?.artworkUrl)
    }

    @Test fun albumWithoutArtworkHasNoUrl() {
        val album = mapper.album(gson.fromJson(ALBUM_WITHOUT_ARTWORK, JsonObject::class.java))

        assertEquals("", album?.artworkUrl)
    }

    private companion object {
        const val TRACK = """{"id":"1440857781","type":"songs","attributes":{"name":"Song","artistName":"Artist","durationInMillis":1000,"artwork":{"url":"https://is1-ssl.mzstatic.com/image/thumb/Music/{w}x{h}bb.{f}"}}}"""
        const val ALBUM_WITHOUT_ARTWORK = """{"id":"1440857782","type":"albums","attributes":{"name":"Album"}}"""
    }
}
