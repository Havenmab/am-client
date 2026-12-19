package com.ljyh.mei.source.apple.web

import com.google.gson.JsonParser
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.TrackRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AppleSongRatingsTest {
    private val refs = listOf("1", "2", "3").map { TrackRef(ProviderIds.APPLE_MUSIC, it) }

    @Test fun matchesByIdAndTreatsMissingAndNegativeRatingsAsUnliked() {
        val response = JsonParser.parseString("""{"data":[
            {"id":"2","attributes":{"value":-1}},
            {"id":"1","attributes":{"value":1}}
        ]}""").asJsonObject
        assertEquals(mapOf(refs[0] to true, refs[1] to false, refs[2] to false), songRatings(refs, response))
    }

    @Test fun malformedRatingsNeverReplaceCachedState() {
        for (body in listOf("{}", """{"data":[{"id":"2","attributes":{"value":0}}]}""",
            """{"data":[{"id":"1","attributes":{"value":1.5}}]}""", """{"data":[{}]}""")) {
            assertThrows(SourceException::class.java) { songRatings(refs, JsonParser.parseString(body).asJsonObject) }
        }
    }

    @Test fun libraryAndCatalogIdsUseSeparateEndpoints() {
        assertEquals("library-songs", ratingKind("i.123"))
        assertEquals("songs", ratingKind("123"))
    }
}
