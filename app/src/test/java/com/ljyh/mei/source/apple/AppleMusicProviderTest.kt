package com.ljyh.mei.source.apple

import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.ArtistRef
import com.ljyh.mei.source.api.AudioResource
import com.ljyh.mei.source.api.CachePolicy
import com.ljyh.mei.source.api.ContentType
import com.ljyh.mei.source.api.PageRequest
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.SourcePage
import com.ljyh.mei.source.api.SourceStatus
import com.ljyh.mei.source.api.TrackRef
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AppleMusicProviderTest {
    private val page = PageRequest()

    @Test fun signedOutSourceRequiresAuthentication() = runTest {
        val backend = FakeAppleMusicBackend()
        val provider = AppleMusicProvider(backend)
        assertEquals(SourceStatus.READY, provider.status)
        assertEquals("fake-revision-1", provider.accountRevision.first())

        backend.session.signOut()

        assertEquals(SourceStatus.NEEDS_CONFIGURATION, provider.status)
        assertNull(provider.accountRevision.first())
        assertCodeOf(SourceErrorCode.AUTH_REQUIRED) { provider.search("harbor", ContentType.TRACK, page) }
    }

    @Test fun signedInCatalogIsDelegatedToTheSeamWithAppleReferences() = runTest {
        val backend = FakeAppleMusicBackend()
        val provider = AppleMusicProvider(backend)
        assertEquals(ProviderIds.APPLE_MUSIC, provider.id)
        assertEquals(ProviderIds.APPLE_MUSIC, provider.instanceId.value)

        val queries = linkedMapOf(
            ContentType.TRACK to "harbor",
            ContentType.ALBUM to "paper",
            ContentType.ARTIST to "harbor",
            ContentType.PLAYLIST to "drift",
        )
        for ((type, query) in queries) {
            val items = provider.search(query, type, page)
            assertEquals(backend.search(query, type, page), items)
            assertTrue("$type search must return fake content", items.items.isNotEmpty())
            assertTrue(items.items.all { it.ref.providerId == ProviderIds.APPLE_MUSIC })
        }
        assertTrue(provider.search("harbor", page).items.all {
            it.ref.providerId == ProviderIds.APPLE_MUSIC
        })

        val album = AlbumRef(ProviderIds.APPLE_MUSIC, "2001")
        assertEquals(backend.album(album), provider.album(album))
        assertTrue(provider.albumTracks(album, page).items.all { it.ref.providerId == ProviderIds.APPLE_MUSIC })

        val artist = ArtistRef(ProviderIds.APPLE_MUSIC, "1001")
        assertEquals(backend.artist(artist), provider.artist(artist))
        assertTrue(provider.artistTracks(artist, page).items.isNotEmpty())
        assertTrue(provider.artistAlbums(artist, page).items.isNotEmpty())

        val playlist = PlaylistRef(ProviderIds.APPLE_MUSIC, "4001")
        assertEquals(backend.playlist(playlist), provider.playlist(playlist))
        assertTrue(provider.playlistTracks(playlist, page).items.isNotEmpty())

        for (collection in provider.collections) {
            val expected = backend.library(collection, page)
            assertTrue("$collection must have fake content", expected.items.isNotEmpty())
            assertEquals(expected, provider.library(collection, page))
        }

        for (kind in provider.feedKinds) {
            val expected = backend.feed(kind, null, page)
            assertEquals(expected, provider.getFeed(kind, null, page))
            assertTrue(expected.sections.isNotEmpty())
            assertTrue(expected.sections.flatMap { it.items }.all {
                it.ref.providerId == ProviderIds.APPLE_MUSIC
            })
        }
    }

    @Test fun resolvingBeforePreparationFailsWithoutACatalogRequest() = runTest {
        val provider = AppleMusicProvider(FakeAppleMusicBackend())
        assertCodeOf(SourceErrorCode.UNAVAILABLE) {
            provider.resolve(TrackRef(ProviderIds.APPLE_MUSIC, "3001"), "lossless")
        }
    }

    @Test fun concurrentPreparationsShareOneSeamCall() = runTest {
        val backend = RecordingBackend()
        val provider = AppleMusicProvider(backend)
        val ref = TrackRef(ProviderIds.APPLE_MUSIC, "3001")
        var progress = 0f
        val first = async(start = CoroutineStart.UNDISPATCHED) {
            provider.preparePlayback(ref, "lossless") { progress = it }
        }
        val second = async(start = CoroutineStart.UNDISPATCHED) {
            provider.preparePlayback(ref, "lossless") { progress = it }
        }
        assertEquals(1, backend.prepareCalls)

        backend.release()
        val prepared = first.await()
        assertEquals(prepared, second.await())
        assertEquals(1, backend.prepareCalls)
        assertEquals(0.5f, progress)
        assertEquals(prepared.uri, provider.resolve(ref, "lossless").uri)
        assertEquals("file:///fake/3001/standard.mp3", provider.resolve(ref, "standard").uri)
        assertEquals(2, backend.prepareCalls)
        assertEquals(prepared.uri, provider.resolve(ref, "lossless").uri)
        assertTrue(provider.acceptsResource(prepared))
        assertFalse(provider.acceptsResource(prepared.copy(uri = "file:///elsewhere/3001.mp3")))
    }

    @Test fun signingOutDropsPreparedResources() = runTest {
        val backend = RecordingBackend(startReleased = true)
        val provider = AppleMusicProvider(backend)
        val ref = TrackRef(ProviderIds.APPLE_MUSIC, "3001")
        val prepared = provider.preparePlayback(ref, "lossless") { }
        assertTrue(provider.acceptsResource(prepared))

        backend.session.signOut()

        assertEquals(SourceStatus.NEEDS_CONFIGURATION, provider.status)
        assertFalse(provider.acceptsResource(prepared))
        assertCodeOf(SourceErrorCode.AUTH_REQUIRED) { provider.resolve(ref, "lossless") }
    }

    @Test fun seamIoFailuresBecomeNetworkErrors() = runTest {
        val provider = AppleMusicProvider(FailingBackend { IOException("seam offline") })
        assertCodeOf(SourceErrorCode.NETWORK) { provider.search("harbor", ContentType.TRACK, page) }
    }

    @Test fun unexpectedSeamFailuresBecomeInvalidResponses() = runTest {
        val provider = AppleMusicProvider(FailingBackend { IllegalStateException("seam bug") })
        assertCodeOf(SourceErrorCode.INVALID_RESPONSE) { provider.search("harbor", ContentType.TRACK, page) }
    }

    @Test fun seamSourceErrorsPassThroughUnchanged() = runTest {
        val provider = AppleMusicProvider(FailingBackend { SourceException(SourceErrorCode.AUTH_EXPIRED) })
        assertCodeOf(SourceErrorCode.AUTH_EXPIRED) { provider.search("harbor", ContentType.TRACK, page) }
    }

    @Test fun seamCancellationIsRethrownUnchanged() = runTest {
        val provider = AppleMusicProvider(FailingBackend { CancellationException("stale session") })
        try {
            provider.search("harbor", ContentType.TRACK, page)
            fail("Cancellation must stay a cancellation, not a source error")
        } catch (error: CancellationException) {
            assertEquals("stale session", error.message)
        }
    }

    private suspend fun assertCodeOf(code: SourceErrorCode, block: suspend () -> Unit) {
        try {
            block()
            fail("Expected a source failure with $code")
        } catch (error: SourceException) {
            assertEquals(code, error.code)
        }
    }

    private class RecordingBackend(startReleased: Boolean = false) :
        AppleMusicBackend by FakeAppleMusicBackend() {
        private val gate = CompletableDeferred<Unit>().apply { if (startReleased) complete(Unit) }
        var prepareCalls = 0

        fun release() {
            gate.complete(Unit)
        }

        override suspend fun prepare(ref: TrackRef, quality: String, onProgress: (Float) -> Unit): AudioResource {
            prepareCalls++
            onProgress(0.5f)
            gate.await()
            return AudioResource("file:///fake/" + ref.trackId + "/" + quality + ".mp3", quality = quality,
                cachePolicy = CachePolicy.NO_STORE)
        }

        override fun accepts(resource: AudioResource): Boolean = resource.uri.startsWith("file:///fake/")
    }

    private class FailingBackend(private val failure: () -> Throwable) :
        AppleMusicBackend by FakeAppleMusicBackend() {
        override suspend fun search(query: String, type: ContentType, page: PageRequest): SourcePage<SourceItem> =
            throw failure()
    }
}
