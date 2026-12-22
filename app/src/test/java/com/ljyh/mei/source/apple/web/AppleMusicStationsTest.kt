package com.ljyh.mei.source.apple.web

import com.google.gson.JsonParser
import com.google.gson.JsonObject
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.StationPlayback
import com.ljyh.mei.source.apple.FakeAppleMusicSession
import kotlinx.coroutines.test.runTest
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceFeedTarget
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class AppleMusicStationsTest {
    private fun json(payload: String) = JsonParser.parseString(payload).asJsonObject

    @Test fun homeAndRadioKeepThePlaybackFormat() {
        val resource = json("""{"id":"ra.123","type":"stations","attributes":{"name":"My Station",
            "isLive":false,"playParams":{"format":"tracks"}}}""")
        val songs = SourceFeedTarget.Station("ra.123", false)
        assertEquals(songs, AppleMusicFeedCards.recommendation(resource)?.target)
        assertEquals(songs, AppleMusicFeedCards.station(resource)?.target)
        resource.child("attributes")!!.addProperty("isLive", true)
        assertEquals(SourceFeedTarget.Station("ra.123", true), AppleMusicFeedCards.station(resource)?.target)
        assertEquals(true, stationStreamFormat(json("""{"isLive":false,"playParams":{"format":"stream"}}""")))
        assertNull(stationStreamFormat(json("""{"isLive":false}""")))
    }

    @Test fun stationPathCannotEscapeTheEndpoint() {
        assertEquals("ra.123", stationPathId("st:ra.123"))
        listOf("", "..", "../stations", "ra.1?limit=1", "ra.%2F").forEach {
            assertThrows(SourceException::class.java) { stationPathId(it) }
        }
    }

    @Test fun nextTracksUsePlayableCatalogSongsInOrder() {
        val result = stationSongs(json("""{"data":[
            {"type":"songs","id":"3","attributes":{"name":"First","artistName":"Band","durationInMillis":240000}},
            {"type":"music-videos","id":"4","attributes":{"name":"Clip"}},
            {"type":"songs","id":"3","attributes":{"name":"Duplicate"}},
            {"type":"library-songs","id":"i.2","attributes":{"name":"Second","playParams":{"catalogId":"2"}}},
            {"type":"stations","id":"ra.5","attributes":{"name":"Station"}},
            {"id":"6","attributes":{}}
        ]}"""), AppleMusicMapper())
        assertEquals(listOf("3", "2"), result.map { it.ref.trackId })
        assertEquals(240000L, result.first().durationMs)
        assertEquals("Band", result.first().artists.single().name)
    }

    @Test fun liveRequestUsesPlayParamsAndOnlyHttpsMedia() {
        val params = stationAssetParams(json("""{"playParams":{"kind":"radioStation","id":"ra.1",
            "format":"stream","nested":{},"keyFormat":"ignored"}}"""), "ra.other")
        assertEquals(mapOf("kind" to "radioStation", "format" to "stream", "id" to "ra.1",
            "keyFormat" to "web"), params)
        assertEquals("https://cdn.example/a.m3u8?x=2", stationMediaUrl("https://cdn.example/a.m3u8?x=2"))
        listOf("http://cdn.example/x", "file:///x", "https://user@cdn.example/a", "https://cdn.example:888/x")
            .forEach { assertNull(stationMediaUrl(it)) }
    }

    @Test fun stationLicenseDestinationsStayOnTrustedHosts() {
        for (host in listOf("linear.tv.apple.com", "play-edge.itunes.apple.com", "play.itunes.apple.com",
            "play.music.apple.com", "api.music.apple.com")) {
            val server = "https://$host/v1/play/license?x=1"
            assertEquals(server, stationLicenseUrl(server)?.toString())
        }
        assertEquals("https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/acquireWebPlaybackLicense",
            stationLicenseUrl("https://alias.itunes.apple.com/other?private=1")?.toString())
        listOf("http://linear.tv.apple.com/a", "https://linear.tv.apple.com:444/a", "https://a@play.itunes.apple.com/",
            "https://linear.tv.apple.com.example.org/a", "https://notapple.com/", "https://user:pass@alias.apple.com",
            "file:///local", "invalid").forEach { assertNull(stationLicenseUrl(it)) }
    }

    @Test fun stationAssetAndLicenseRequestsUseTheirOwnUserHeaders() {
        val asset = Request.Builder().url("https://api.music.apple.com/v1/play/assets").build()
            .withStationHeaders("fixture")
        assertEquals("fixture", asset.header("Media-User-Token"))
        assertNull(asset.header("X-Apple-Music-User-Token"))
        val license = Request.Builder().url("https://play.itunes.apple.com/license")
            .post("{}".toRequestBody()).build().withStationHeaders("fixture")
        assertEquals("fixture", license.header("X-Apple-Music-User-Token"))
        assertNull(license.header("Media-User-Token"))
    }

    @Test fun licenseResponsesAcceptDirectAndWrappedResultsAndRespectDenials() {
        for (body in listOf("""{"license":"AQID","status":0}""",
            """{"streaming-response":{"streaming-keys":[{"license":"AQID","status":0}]}}""",
            """{"license-responses":[{"license":"AQID","status":0}]}""")) {
            assertArrayEquals(byteArrayOf(1, 2, 3), stationLicenseBytes(json(body)))
        }
        assertEquals(SourceErrorCode.PERMISSION_DENIED, assertThrows(SourceException::class.java) {
            stationLicenseBytes(json("""{"license-responses":[{"status":1,"license":"AQID"}]}"""))
        }.code)
        for (invalid in listOf("{}", """{"license":"!"}""")) {
            assertEquals(SourceErrorCode.INVALID_RESPONSE, assertThrows(SourceException::class.java) {
                stationLicenseBytes(json(invalid))
            }.code)
        }
    }

    private inner class Transport : StationTransport {
        val calls = mutableListOf<String>()
        var catalog: JsonObject? = null
        var server: String? = null
        var licenseBody: JsonObject? = null
        override suspend fun stationAttributes(id: String): JsonObject? {
            calls += "catalog:$id"
            return catalog
        }
        override suspend fun queueAutoplay(seedIds: List<String>): JsonObject {
            calls += "continuous:${seedIds.joinToString()}"
            return json("""{"results":{"station":{"id":"st:ra.continuous"},
                "tracks":[{"type":"songs","id":"99","attributes":{"name":"First"}}]}}""")
        }
        override suspend fun stationBatch(id: String): JsonObject {
            calls += "batch:$id"
            return json("""{"data":[{"type":"songs","id":"100","attributes":{"name":"Song"}}]}""")
        }
        override suspend fun stationAssets(params: Map<String, String>, revision: String): JsonObject {
            calls += "assets:${params["id"]}"
            val result = json("""{"results":{"assets":[{"url":"https://cdn.example/live.m3u8"}]}}""")
            server?.let { result.child("results").children("assets").first().addProperty("keyServerUrl", it) }
            return result
        }
        override suspend fun stationLicense(server: String, body: JsonObject, revision: String): JsonObject {
            assertEquals(this.server, server)
            calls += "license"
            licenseBody = body
            return json("""{"license-responses":[{"status":0,"license":"AQID"}]}""")
        }
    }

    @Test fun liveLicenseUsesTheSelectedAssetAndThePlatformChallenge() = runTest {
        val http = Transport().apply {
            catalog = json("""{"isLive":true}""")
            server = "https://linear.tv.apple.com/license"
        }
        val stations = AppleMusicStations(http, AppleMusicMapper(), FakeAppleMusicSession())
        val stream = stations.openStation(SourceFeedTarget.Station("ra.1", true)) as StationPlayback.Stream
        val result = checkNotNull(stream.license).invoke("fixture", byteArrayOf(4, 5, 6))
        assertArrayEquals(byteArrayOf(1, 2, 3), result)
        assertEquals("beats1", http.licenseBody.text("event"))
        assertEquals("BAUG", http.licenseBody.text("challenge"))
        assertEquals("fixture", http.licenseBody.text("uri"))
        assertEquals(listOf("catalog:ra.1", "assets:ra.1", "license"), http.calls)
    }

    @Test fun continuousStationUsesTheReturnedIdForTheNextBatch() = runTest {
        val http = Transport()
        val stations = AppleMusicStations(http, AppleMusicMapper(), FakeAppleMusicSession())
        val first = stations.startQueueAutoplay(listOf(TrackRef(ProviderIds.APPLE_MUSIC, "12")))
        assertEquals("99", first.tracks.single().ref.trackId)
        assertEquals("100", stations.nextQueueAutoplayTracks(first.stationId).single().ref.trackId)
        assertEquals(listOf("continuous:12", "batch:ra.continuous"), http.calls)
    }

    @Test fun personalStationAndItsContinuationDoNotRequireCatalogAccess() = runTest {
        val http = Transport()
        val stations = AppleMusicStations(http, AppleMusicMapper(), FakeAppleMusicSession())
        val first = stations.openStation(SourceFeedTarget.Station("ra.personal", false)) as StationPlayback.Songs
        assertEquals("100", first.tracks.single().ref.trackId)
        assertEquals(first.tracks, stations.nextStationTracks("ra.personal"))
        assertEquals(listOf("batch:ra.personal", "batch:ra.personal"), http.calls)
    }

    @Test fun cachedStationResolvesToLiveStreamWithoutRequestingSongs() = runTest {
        val http = Transport()
        http.catalog = json("""{"name":"Live station","isLive":true,"playParams":{"format":"stream","id":"ra.5"}}""")
        val stations = AppleMusicStations(http, AppleMusicMapper(), FakeAppleMusicSession())
        val stream = stations.openStation(SourceFeedTarget.Station("ra.5")) as StationPlayback.Stream
        assertEquals(true, stream.live)
        assertEquals("https://cdn.example/live.m3u8", stream.url)
        assertEquals(listOf("catalog:ra.5", "assets:ra.5"), http.calls)
    }

    @Test fun liveRetryRequestsNewAssetsAndStopsAfterSignOut() = runTest {
        val http = Transport()
        http.catalog = json("""{"name":"Live station","isLive":true}""")
        val session = FakeAppleMusicSession()
        val stations = AppleMusicStations(http, AppleMusicMapper(), session)
        val stream = stations.openStation(SourceFeedTarget.Station("ra.5")) as StationPlayback.Stream
        val refresh = checkNotNull(stream.refresh)
        assertEquals(true, refresh()?.live)
        session.signOut()
        assertNull(refresh())
        assertEquals(listOf("catalog:ra.5", "assets:ra.5", "catalog:ra.5", "assets:ra.5"), http.calls)
    }

    @Test fun episodeDoesNotGetLiveTransportControls() = runTest {
        val http = Transport()
        http.catalog = json("""{"isLive":false,"streamingRadioSubType":"Episode",
            "offers":[{"hlsUrl":"https://cdn.example/episode.m3u8"}]}""")
        val stations = AppleMusicStations(http, AppleMusicMapper(), FakeAppleMusicSession())
        val stream = stations.openStation(SourceFeedTarget.Station("ra.6", true)) as StationPlayback.Stream
        assertEquals(false, stream.live)
        assertNull(stream.refresh)
        assertEquals(listOf("catalog:ra.6"), http.calls)
    }
}
