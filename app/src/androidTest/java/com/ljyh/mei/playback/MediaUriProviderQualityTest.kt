package com.ljyh.mei.playback

import android.net.Uri
import com.ljyh.mei.data.model.toMediaMetadata
import androidx.core.content.FileProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.gson.Gson
import com.ljyh.mei.constants.AudioQuality
import com.ljyh.mei.data.model.SongUrl
import com.ljyh.mei.data.model.room.Song
import com.ljyh.mei.data.model.room.SourceType
import com.ljyh.mei.di.dao.SongDao
import com.ljyh.mei.di.dao.DownloadDao
import com.ljyh.mei.di.repository.DownloadRepository
import com.ljyh.mei.data.model.room.DownloadTask
import com.ljyh.mei.di.repository.SongRepository
import com.ljyh.mei.source.api.*
import com.ljyh.mei.source.core.*
import java.lang.reflect.Proxy
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MediaUriProviderQualityTest {
    private val gson = Gson()

    @Test
    fun qualityChoicesUseTheCatalogWithoutResolvingOrReplacingPlayback() = runBlocking {
        val calls = mutableListOf<String>()
        val provider = provider(listOf("high", "lossless", "lossless", "unknown")) { request ->
            calls += request.level
            source("lossless", "supported-source")
        }
        val observed = mutableListOf<ResolvedMediaSource>()
        provider.onSourceResolved = { _, resolved -> observed += resolved }
        val expected = listOf(AudioQuality.HIGH, AudioQuality.LOSSLESS)
        assertEquals(expected, provider.getAvailableDownloadQualities("1"))
        assertTrue(calls.isEmpty())
        assertTrue(observed.isEmpty())
        val resolved = provider.resolveMediaSource("1", "hires")
        assertEquals("lossless", resolved.actualQuality)
        assertEquals(expected, provider.getAvailableDownloadQualities("1"))
        assertEquals(listOf("hires"), calls)
        assertEquals(resolved, provider.resolvedMediaSource("1"))
        assertEquals(listOf(resolved), observed)
    }

    @Test
    fun unknownReportedLevelsCannotBecomeAliasesOrReachPlayback() = runBlocking {
        for (unsupported in listOf("vivid", "future-surround")) {
            val calls = mutableListOf<String>()
            val provider = provider { request ->
                calls += request.level
                if (calls.size == 1) source(unsupported, "unknown-source")
                else source("lossless", "supported-source")
            }
            val observed = mutableListOf<ResolvedMediaSource>()
            provider.onSourceResolved = { _, resolved -> observed += resolved }
            try {
                provider.resolveMediaSource("1", "hires")
                fail("Unsupported resource must be rejected")
            } catch (_: SourceNotFoundException) { }
            assertTrue(observed.isEmpty())
            assertEquals(null, provider.resolvedMediaSource("1"))
            assertTrue(provider.lowerQualityAfterUnavailable("1", "hires"))
            val lower = provider.requestedQuality("1", "hires")
            assertEquals("lossless", lower)
            val resolved = provider.resolveMediaSource("1", lower)
            assertEquals(listOf("hires", "lossless"), calls)
            assertEquals("supported-source", resolved.resolution?.resource?.contentId)
            assertEquals(resolvedPlaybackCacheKey(resolved.resolution!!), resolved.cacheKey)
            assertEquals(listOf(resolved), observed)
            assertEquals(resolved, provider.resolveMediaSource("1", lower))
            assertEquals(2, calls.size)
        }
    }

    @Test
    fun knownAndMissingReportedLevelsPreserveRequestedPlayback() = runBlocking {
        for (requestedQuality in listOf("hires+atmos", "hires")) {
            for (reportedQuality in listOf(requestedQuality.uppercase(), " ")) {
                val calls = mutableListOf<String>()
                val provider = provider { request ->
                    calls += request.level
                    source(reportedQuality, "supported-source")
                }

                val resolved = provider.resolveMediaSource("1", requestedQuality)

                assertEquals(listOf(requestedQuality), calls)
                assertEquals(requestedQuality, resolved.actualQuality)
                assertEquals("supported-source", resolved.resolution?.resource?.contentId)
            }
        }
    }

    @Test
    fun unknownOrMislabeledDiskSourcesAreNotRememberedAsPlayable() = runBlocking {
        val provider = provider { error("No URL request is expected") }
        val observed = mutableListOf<ResolvedMediaSource>()
        provider.onSourceResolved = { _, source -> observed += source }
        val unsupportedKey = playbackCacheKey("1", "vivid", "unsupported-source", 12345)
        val mismatchedKey = playbackCacheKey("1", "lossless", "mislabeled-source", 12345)

        provider.rememberCachedSource("1", "vivid", unsupportedKey, Uri.parse("https://example.test/vivid"))
        provider.rememberCachedSource("1", "dolby", mismatchedKey, Uri.parse("https://example.test/mislabeled"))

        assertTrue(provider.isRejectedCachedSource("1", unsupportedKey))
        assertFalse(provider.isRejectedCachedSource("1", mismatchedKey))
        assertEquals(null, provider.resolvedMediaSource("1"))
        assertTrue(observed.isEmpty())
        assertTrue(provider.getAvailableDownloadQualities("1").isEmpty())
    }

    @Test
    fun failedBytesAreRejectedAcrossFreshQualityAliasesUntilExplicitRetry() = runBlocking {
        val calls = mutableListOf<String>()
        val provider = provider { request ->
            calls += request.level
            when (request.level) {
                "hires" -> source(request.level, "failed-source")
                "lossless" -> source("lossless", "working-source")
                else -> error("A working fallback must retain the song")
            }
        }

        val failed = provider.resolveMediaSource("1", "hires")
        assertTrue(provider.rejectCurrentSource("1"))
        assertTrue(provider.isRejectedCachedSource("1", failed.cacheKey!!))
        assertTrue(
            provider.isRejectedCachedSource(
                "1", playbackCacheKey("1", "hires", "failed-source", 12345),
            ),
        )
        assertTrue(provider.lowerQualityAfterDecodeFailure("1", "hires", "hires"))
        val fallback = provider.resolveMediaSource("1", provider.requestedQuality("1", "hires"))

        assertEquals("lossless", fallback.actualQuality)
        assertEquals("working-source", fallback.resolution?.resource?.contentId)
        assertEquals(listOf("hires", "lossless"), calls)
        assertEquals("lossless", provider.requestedQuality("1", "hires"))

        provider.resetRejectedSources()
        assertFalse(provider.isRejectedCachedSource("1", failed.cacheKey))
        assertEquals("hires", provider.resolveMediaSource("1", "hires").actualQuality)
    }

    @Test
    fun fullyCachedSourceCanBeRejectedAndAccountChangesClearAllQualityState() = runBlocking {
        val calls = AtomicInteger()
        val provider = provider { request ->
            calls.incrementAndGet()
            source(request.level, "new-source")
        }
        val resolved = provider.resolveMediaSource("1", "hires")
        val cachedKey = checkNotNull(resolved.cacheKey)
        provider.clearQualityState()
        provider.rememberCachedSource("1", "hires", cachedKey, resolved.uri)

        assertEquals("hires", provider.resolvedMediaSource("1")?.actualQuality)
        assertTrue(provider.rejectCurrentSource("1"))
        assertTrue(provider.isRejectedCachedSource("1", cachedKey))
        provider.clearQualityState()
        assertEquals(null, provider.resolvedMediaSource("1"))
        assertFalse(provider.isRejectedCachedSource("1", cachedKey))
        provider.resolveMediaSource("1", "hires")
        assertEquals(2, calls.get())
    }

    @Test
    fun everyQualityCanBeListedWithoutProbingAudio() = runBlocking {
        val provider = provider(AudioQuality.entries.map { it.text }) { error("Unexpected URL probe") }
        assertEquals(AudioQuality.entries, provider.getAvailableDownloadQualities("1"))
    }

    @Test
    fun candidateCancellationIsPropagated() = runBlocking {
        val provider = provider(catalog = listOf("hires")) {
            throw CancellationException("Probe cancelled")
        }
        supervisorScope {
            val probe = async { provider.resolveMediaSource("1", "hires") }
            try {
                probe.await()
                fail("Cancellation must propagate")
            } catch (actual: CancellationException) {
                assertEquals("Probe cancelled", actual.message)
            }
            assertTrue(probe.isCancelled)
        }
    }

    @Test
    fun accountChangesDiscardInFlightPlaybackResponses() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val provider = provider(catalog = listOf("hires")) { request ->
            if (calls.incrementAndGet() == 1) {
                started.complete(Unit)
                complete.await()
                source(request.level, "old-account-source")
            } else {
                source(request.level, "new-account-source")
            }
        }
        val probe = async { provider.resolveMediaSource("1", "hires") }
        started.await()
        provider.clearQualityState()
        complete.complete(Unit)

        try {
            probe.await()
            fail("An old account must not publish a response")
        } catch (_: CancellationException) { }
        assertEquals(null, provider.resolvedMediaSource("1"))
        assertEquals("new-account-source", provider.resolveMediaSource("1", "hires").resolution?.resource?.contentId)
        assertEquals(2, calls.get())
    }

    @Test
    fun localCloudCopyStillOffersDownloadQualitiesWithoutChangingAnotherPlayingSong() = runBlocking {
        val localSong = Song(
            id = "1", title = "Downloaded song", artist = emptyList(), album = "", cover = "", duration = 1,
            path = "content://example.test/local-copy",
        )
        val provider = provider(
            catalog = listOf("high", "lossless", "hires"),
            localSong = localSong,
        ) { request -> source(request.level, "${request.level}-download") }
        val observed = mutableListOf<Pair<String, ResolvedMediaSource>>()
        provider.onSourceResolved = { id, source -> observed += id to source }
        provider.rememberCachedSource(
            "2", "exhigh", playbackCacheKey("2", "exhigh", "playing-source", 12345),
            Uri.parse("https://example.test/playing-source"),
        )
        val playing = provider.resolvedMediaSource("2")

        assertEquals(
            listOf(AudioQuality.HIGH, AudioQuality.LOSSLESS, AudioQuality.HIRES),
            provider.getAvailableDownloadQualities("1"),
        )
        assertEquals(playing, provider.resolvedMediaSource("2"))
        assertEquals(null, provider.resolvedMediaSource("1"))
        assertEquals(listOf("2" to playing), observed)
    }

    @Test
    fun decoderRejectedSourceRemainsDownloadable() = runBlocking {
        val provider = provider(listOf("hires")) { source(it.level, "original") }
        val played = provider.resolveMediaSource("1", "hires")
        assertTrue(provider.rejectCurrentSource("1"))
        assertEquals(listOf(AudioQuality.HIRES), provider.getAvailableDownloadQualities("1"))
        val track = Track(checkNotNull(TrackRefCodec.decode("1")), "Track", emptyList())
        assertEquals("original", provider.resolveDownloadSource(track, "hires").resource.contentId)
        assertTrue(provider.isRejectedCachedSource("1", checkNotNull(played.cacheKey)))
        assertEquals(played, provider.resolvedMediaSource("1"))
    }

    @Test
    fun playbackQualityChangesDoNotCancelAnInFlightDownloadResolution() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val resolver = provider { request ->
            started.complete(Unit)
            release.await()
            source(request.level, "download-source")
        }
        val download = async { resolver.resolveDownloadSource(
            Track(checkNotNull(TrackRefCodec.decode("1")), "Track", emptyList()), "lossless") }
        started.await()
        resolver.resetRejectedSources()
        resolver.preferOnlineSource("1")
        release.complete(Unit)
        assertEquals("lossless", download.await().resource.quality)
    }

    @Test
    fun downloadsExcludeTrialsAndUnavailableSources() = runBlocking {
        val track = Track(checkNotNull(TrackRefCodec.decode("1")), "Track", emptyList())
        for (trial in listOf(true, false)) {
            val provider = provider { source(it.level, "missing", if (trial) 200 else 404, trial) }
            try {
                provider.resolveDownloadSource(track, "high")
                fail("A trial or missing source cannot be downloaded")
            } catch (error: PlaybackResolutionException) {
                assertEquals(SourceErrorCode.UNAVAILABLE, error.code)
            }
            assertEquals(null, provider.resolvedMediaSource("1"))
        }
    }

    @Test
    fun cachedPlaybackWithoutOriginalRecordingProvenanceDoesNotAddMenuOptions() = runBlocking {
        val provider = provider { error("No catalog candidate should be queried") }
        val origin = TrackRef(ProviderIds.NETEASE, "1")
        val resource = AudioResource("https://example.test/saved-source", "hires", contentId = "saved-source")
        val keys = listOf(
            playbackCacheKey("1", resource.quality, resource.contentId, resource.contentLength),
            resolvedPlaybackCacheKey(PlaybackResolution(origin, TrackRef("fixture", "1"), "fixture",
                ProviderInstanceId("fixture"), resource, emptyList())),
            resolvedPlaybackCacheKey(PlaybackResolution(origin, origin.copy(trackId = "2"), origin.providerId,
                ProviderInstanceId(origin.providerId), resource, emptyList())),
        )
        for (key in keys) {
            provider.clearQualityState()
            provider.rememberCachedSource("1", resource.quality, key, Uri.parse(resource.uri))
            assertEquals(resource.quality, provider.resolvedMediaSource("1")?.actualQuality)
            assertFalse(provider.resolvedMediaSource("1")?.resolution.suppliesOriginalTrack(origin))
            assertTrue(provider.getAvailableDownloadQualities("1").isEmpty())
        }
    }

    @Test
    fun accountChangesDiscardInFlightDownloadResponses() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val complete = CompletableDeferred<Unit>()
        val calls = AtomicInteger()
        val provider = provider(catalog = listOf("hires")) { request ->
            if (calls.incrementAndGet() == 1) {
                started.complete(Unit)
                complete.await()
                source(request.level, "old-account-source")
            } else {
                source(request.level, "new-account-source")
            }
        }
        val query = async {
            provider.resolveDownloadSource(Track(checkNotNull(TrackRefCodec.decode("1")), "Track", emptyList()), "hires")
        }
        started.await()
        provider.clearQualityState()
        complete.complete(Unit)

        try {
            query.await()
            fail("An old account must not publish a response")
        } catch (_: CancellationException) { }
        assertEquals(null, provider.resolvedMediaSource("1"))
        assertEquals(listOf(AudioQuality.HIRES), provider.getAvailableDownloadQualities("1"))
        assertEquals("new-account-source", provider.resolveMediaSource("1", "hires").resolution?.resource?.contentId)
        assertEquals(2, calls.get())
    }

    @Test
    fun downloadedFileAndContentSourcesPublishRealFormatAndCanSwitchOnlineAndBack() = runBlocking {
        for (useContentUri in listOf(false, true)) withLocalWave(useContentUri) { uri ->
            val song = Song(
                id = "1", title = "Downloaded audio", artist = emptyList(), album = "", cover = "", duration = 100,
                path = uri.toString(), sourceType = SourceType.DOWNLOAD,
            )
            val provider = provider(
                catalog = listOf("high", "hires"), localSong = song,
            ) { request -> source(request.level, "${request.level}-online") }
            val observed = mutableListOf<ResolvedMediaSource>()
            provider.onSourceResolved = { _, resolved -> observed += resolved }

            val local = provider.resolveMediaSource("1", "hires")
            assertEquals(uri, local.uri)
            assertEquals(null, local.cacheKey)
            assertTrue("A local file must not inherit the requested online level", local.actualQuality.isBlank())
            assertNotNull(local.localPlaybackInfo)
            assertEquals("audio/raw", local.localPlaybackInfo?.mimeType)
            assertEquals(44_100, local.localPlaybackInfo?.sampleRate)
            assertEquals(local, provider.resolvedMediaSource("1"))
            assertEquals(listOf(local), observed)

            assertEquals(listOf(AudioQuality.HIGH, AudioQuality.HIRES), provider.getAvailableDownloadQualities("1"))
            assertEquals("Probing online choices must retain the local playing source", listOf(local), observed)
            provider.preferOnlineSource("1")
            val online = provider.resolveMediaSource("1", "hires")
            assertEquals("https", online.uri.scheme)
            assertEquals("hires", online.actualQuality)
            assertNotNull(online.cacheKey)
            assertEquals(null, online.localPlaybackInfo)
            assertEquals(local.localPlaybackInfo, provider.getLocalPlaybackInfo("1"))

            provider.preferLocalSource("1")
            assertEquals(local, provider.resolveMediaSource("1", "hires"))
            provider.preferOnlineSource("1")
            provider.clearQualityState()
            assertEquals("Account reset must return to the intact local copy", local, provider.resolveMediaSource("1", "hires"))
        }
    }

    @Test
    fun removedDownloadsFallBackToTheirOnlineTrackForContentAndFileUris() = runBlocking {
        for (useContentUri in listOf(true, false)) {
            lateinit var resolver: MediaUriProvider
            withLocalWave(useContentUri) { uri ->
                val song = Song("1", "Removed download", emptyList(), "", "", 100,
                    sourceType = SourceType.DOWNLOAD, path = uri.toString())
                resolver = provider(localSong = song) { request -> source(request.level, "replacement") }
                assertEquals(uri, resolver.resolveMediaUri("1", "standard"))
            }
            // The fixture deleted the file without updating its download record.
            assertFalse(resolver.hasLocalSource("1"))
            assertEquals(null, resolver.getLocalPlaybackInfo("1"))
            val online = resolver.resolveMediaSource("1", "standard")
            assertEquals("https://example.test/replacement", online.uri.toString())
            assertEquals(TrackRef(ProviderIds.NETEASE, "1"), online.resolution?.resolvedTrackRef)
        }
    }

    @Test
    fun negativePodcastIdentityNeverOpensTheUnrelatedLocalFile() = runBlocking {
        withLocalWave(false) { uri ->
            val local = Song("local_99", "Local recording", emptyList(), "", "", 100,
                sourceType = SourceType.LOCAL, path = uri.toString())
            val calls = AtomicInteger()
            val resolver = provider(localSong = local) {
                calls.incrementAndGet()
                source(it.level, "unavailable", code = 404)
            }
            val podcast = Track(TrackRef(ProviderIds.NETEASE, "-99"), "Podcast", emptyList()).toMediaMetadata()
                .copy(isPodcast = true)
            resolver.rememberTrack(podcast, "-99")
            assertEquals(null, resolver.resolveLocalSource("-99"))
            try {
                resolver.resolveMediaSource("-99", "exhigh")
                fail("A missing podcast source must not become local_99")
            } catch (_: SourceNotFoundException) { }
            assertTrue(calls.get() > 0)
            resolver.rememberTrack(local.toMediaMetadata(), "-99")
            assertEquals(uri, resolver.resolveMediaSource("-99", "exhigh").uri)
        }
    }

    @Test
    fun migratedNegativeLocalRowRetainsItsOriginalFileAndCannotBecomeAPodcastCopy() = runBlocking {
        withLocalWave(false) { uri ->
            val legacy = Song("-77", "Legacy local recording", emptyList(), "", "", 100,
                sourceType = SourceType.LOCAL, path = uri.toString())
            val alias = legacy.copy(id = "local_77", path = "content://example.test/different-copy")
            val resolver = provider(localSong = legacy, extraSongs = listOf(alias)) {
                error("A migrated local file must not resolve online")
            }
            resolver.rememberTrack(legacy.toMediaMetadata(), "-77")
            assertEquals(uri, resolver.resolveMediaSource("-77", "exhigh").uri)
            assertEquals(legacy.path, resolver.resolveLocalSource("-77")?.uri.toString())
            val podcast = Track(TrackRef(ProviderIds.NETEASE, "-77"), "Podcast", emptyList())
                .toMediaMetadata().copy(isPodcast = true)
            resolver.rememberTrack(podcast, "-77")
            assertEquals(null, resolver.resolveLocalSource("-77"))
            assertEquals(null, resolver.resolveLocalSource("77"))
        }
    }

    @Test
    fun downloadedFallbackRetainsItsActualSourceAndCannotEmitOfficialHistory() = runBlocking {
        withLocalWave(false) { uri ->
            val origin = TrackRef(ProviderIds.NETEASE, "1")
            val actual = TrackRef("fixture", "1")
            val song = Song("1", "Downloaded recording", emptyList(), "", "", 100,
                sourceType = SourceType.DOWNLOAD, path = uri.toString())
            val task = DownloadTask("1", originTrackRef = TrackRefCodec.encode(origin),
                resolvedTrackRef = TrackRefCodec.encode(actual), actualAudioProviderId = actual.providerId,
                actualProviderInstanceId = "fixture:account", actualQuality = "standard")
            val resolver = provider(localSong = song, downloadTasks = listOf(task)) {
                error("A downloaded file must not resolve online")
            }
            val source = resolver.resolveMediaSource("1", "lossless")
            assertEquals(uri, source.uri)
            assertNotNull(source.localPlaybackInfo)
            assertEquals(actual, source.resolution?.resolvedTrackRef)
            assertEquals("standard", source.resolution?.resource?.quality)
        }
    }

    @Test
    fun importedLocalSourceNeverQueriesAnUnrelatedOnlineSongWithTheSameNumericId() = runBlocking {
        for (hasOnlineRecord in listOf(false, true)) withLocalWave(useContentUri = true) { uri ->
            val onlineCalls = AtomicInteger()
            val song = Song(
                id = "local_1", title = "Imported audio", artist = emptyList(), album = "", cover = "", duration = 100,
                path = uri.toString(), sourceType = SourceType.LOCAL,
            )
            val provider = provider(
                catalog = listOf("hires"), localSong = song,
                extraSongs = if (hasOnlineRecord) listOf(song.copy(id = "1", path = null, sourceType = SourceType.STREAM)) else emptyList(),
                onDetailRequested = { onlineCalls.incrementAndGet() },
            ) {
                onlineCalls.incrementAndGet()
                error("Imported audio must never request an online source")
            }
            provider.preferOnlineSource("-1")
            val local = provider.resolveMediaSource("-1", "hires")
            assertEquals(uri, local.uri)
            assertNotNull(local.localPlaybackInfo)
            assertTrue(provider.getAvailableDownloadQualities("-1").isEmpty())
            assertEquals(null, local.cacheKey)
            assertEquals(0, onlineCalls.get())
            assertEquals("A catalog ID must never resolve its unrelated device-library row", null, provider.resolveLocalSource("1"))
        }
    }

    private suspend fun withLocalWave(useContentUri: Boolean, block: suspend (Uri) -> Unit) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = if (useContentUri) context.filesDir.resolve("app_logs").apply { mkdirs() } else context.filesDir
        val file = directory.resolve("quality-regression-${UUID.randomUUID()}.wav")
        val pcmBytes = 4_410 * 4
        val wave = ByteBuffer.allocate(44 + pcmBytes).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(36 + pcmBytes).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1.toShort()).putShort(2.toShort()).putInt(44_100)
            .putInt(44_100 * 4).putShort(4.toShort()).putShort(16.toShort())
            .put("data".toByteArray()).putInt(pcmBytes).array()
        file.writeBytes(wave)
        try {
            val uri = if (useContentUri) FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            else Uri.fromFile(file)
            block(uri)
            assertTrue("Selecting an online source must retain the original local bytes", wave.contentEquals(file.readBytes()))
        } finally {
            file.delete()
        }
    }

    private fun provider(
        catalog: List<String> = emptyList(),
        localSong: Song? = null,
        extraSongs: List<Song> = emptyList(),
        additionalProviders: List<MusicProvider> = emptyList(),
        downloadTasks: List<DownloadTask> = emptyList(),
        sourceSettings: SourceSettings = SourceSettings(),
        onDetailRequested: () -> Unit = {},
        response: suspend (FixtureUrlRequest) -> SongUrl,
    ): MediaUriProvider {
        val songDao = Proxy.newProxyInstance(
            SongDao::class.java.classLoader,
            arrayOf(SongDao::class.java),
        ) { _, method, arguments ->
            check(method.name == "getSong") { "Unexpected database call: ${method.name}" }
            flowOf((listOfNotNull(localSong) + extraSongs).firstOrNull { it.id == arguments!![0] })
        } as SongDao
        val native = object : MusicProvider, PlaybackCapability, QualityCapability {
            override val id = ProviderIds.NETEASE
            override val displayName = "Playback fixture"
            override val capabilities = setOf(SourceCapability.PLAYBACK)
            override val isBuiltIn = true
            override suspend fun resolve(ref: TrackRef, requestedQuality: String): AudioResource {
                val result = response(FixtureUrlRequest("[${ref.trackId}]", requestedQuality))
                if (result.code in setOf(301, 401, 403)) throw SourceException(SourceErrorCode.AUTH_REQUIRED)
                if (result.code != 200) throw SourceException(SourceErrorCode.NETWORK)
                val resource = result.fullSourceFor(ref.trackId) ?: throw SourceException(SourceErrorCode.UNAVAILABLE)
                return AudioResource(resource.url!!, resource.level.orEmpty(),
                    expiresAtMs = System.currentTimeMillis() + ((resource.expi?.toLong() ?: 300) * 1000 - 30_000).coerceAtLeast(1000),
                    contentLength = resource.size.toLong().takeIf { it > 0 },
                    contentId = playbackSourceIdentity(resource.md5, resource.size.toLong()))
            }
            override suspend fun availableQualities(ref: TrackRef): List<String> {
                onDetailRequested()
                return catalog
            }
        }
        val registry = ProviderRegistry(listOf(native) + additionalProviders)
        val downloads = if (downloadTasks.isEmpty()) null else DownloadRepository(
            Proxy.newProxyInstance(DownloadDao::class.java.classLoader, arrayOf(DownloadDao::class.java)) { _, method, args ->
                check(method.name == "getBySongId")
                downloadTasks.firstOrNull { it.songId == args!![0] }
            } as DownloadDao, songDao)
        return MediaUriProvider(PlaybackResolver(registry, { sourceSettings }), SourceRouter(registry),
            SongRepository(songDao), InstrumentationRegistry.getInstrumentation().targetContext, downloads)
    }

    private data class FixtureUrlRequest(val ids: String, val level: String)

    private fun source(
        level: String,
        md5: String,
        code: Int = 200,
        trial: Boolean = false,
    ): SongUrl = gson.fromJson(
        """{"code":200,"data":[{"id":1,"code":$code,"url":"https://example.test/$md5","level":"$level","md5":"$md5","size":12345,"expi":300,"freeTrialInfo":${if (trial) "{\"start\":0,\"end\":30}" else "null"}}]}""",
        SongUrl::class.java,
    )
}
