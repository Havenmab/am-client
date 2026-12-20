package com.ljyh.mei.playback

import androidx.media3.common.Player
import com.ljyh.mei.source.api.AccountRevisionCapability
import com.ljyh.mei.source.api.MusicProvider
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceCapability
import com.ljyh.mei.source.api.SourceStatus
import com.ljyh.mei.source.api.StationCapability
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.core.ProviderRegistry
import com.ljyh.mei.ui.component.player.component.applemusic.playbackControlSymbol
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StationQueueTest {
    @Test fun stationCannotAppendUnderAnotherAccountOrProvider() = runTest {
        val provider = object : MusicProvider, AccountRevisionCapability, StationCapability {
            override suspend fun nextStationTracks(stationId: String) = emptyList<Track>()
            override suspend fun openStation(target: SourceFeedTarget.Station) = error("Unexpected request")
            override val id = ProviderIds.APPLE_MUSIC
            override val displayName = "Fixture"
            override val capabilities = setOf(SourceCapability.PLAYBACK)
            override val accountRevision = MutableStateFlow<String?>("original")
            override val status = SourceStatus.READY
        }
        val registry = ProviderRegistry(listOf(provider))
        val source = StationSource("ra.123", provider, "original")
        assertTrue(source.current(registry))
        provider.accountRevision.value = "changed"
        assertFalse(source.current(registry))
        provider.accountRevision.value = "original"
        registry.unregister(provider.instanceId)
        assertFalse(source.current(registry))
    }

    @Test fun repeatedTracksDoNotLoopAtTheBoundary() {
        fun song(id: String) = Track(TrackRef(ProviderIds.APPLE_MUSIC, id), id, emptyList())
        val batch = listOf(song("1"), song("2"), song("2"), song("3"))
        assertEquals(listOf(song("2"), song("3")), freshStationTracks(batch, setOf(song("1").ref)))
        assertTrue(freshStationTracks(batch, batch.map { it.ref }.toSet()).isEmpty())
    }

    @Test fun timedIdsDropUnplayableAndDuplicateStorefronts() {
        assertEquals(listOf("123", "45"), stationSongIds("143441:123,143465:0, gb:123,fr:45,bad,es:-1\u0000"))
    }

    @Test fun manifestSelectsWidevineUriWithoutExposingOtherFormats() {
        val fairplay = """#EXT-X-KEY:METHOD=SAMPLE-AES,URI="skd://ignored",KEYFORMAT="com.apple.streamingkeydelivery""""
        val widevine = """#EXT-X-KEY:METHOD=SAMPLE-AES,URI="data:text/plain;base64,AA==",KEYFORMAT="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed""""
        assertNull(stationLicenseUri(listOf(fairplay)))
        assertEquals("data:text/plain;base64,AA==", stationLicenseUri(listOf(widevine, fairplay)))
    }

    @Test fun stopIsOnlyOfferedForPlayingLiveRadio() {
        assertEquals("stop.fill", playbackControlSymbol(Player.STATE_READY, true, live = true))
        assertEquals("play.fill", playbackControlSymbol(Player.STATE_IDLE, false, live = true))
        assertEquals("pause.fill", playbackControlSymbol(Player.STATE_READY, true))
    }
}
