package com.ljyh.mei.source.script

import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.*
import com.ljyh.mei.source.lyrics.NeteaseCloudLyricClient
import com.google.gson.JsonParser
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.delay
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.sync.Mutex
import java.net.InetAddress
import java.util.Base64
import java.io.IOException
import java.net.SocketTimeoutException
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.MediaType
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test
import com.ljyh.mei.data.network.NeteaseWireCodec
import okhttp3.FormBody
import okhttp3.Headers.Companion.headersOf
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.RequestBody.Companion.toRequestBody

class ScriptPluginPolicyTest {
    @Test fun lxCatalogUsesTheMatchedPlatformsIdsAndRejectsAmbiguousRecordings() = runTest {
        val origin = Track(TrackRef("netease", "42"), "Song", listOf(SourceArtist("Artist")), SourceAlbum("Album"), 180_000)
        fun row(json: String) = JsonParser.parseString(json).asJsonObject
        val wy = LxPlaybackCatalog.candidates(origin, "wy").single()
        assertEquals(42L, wy.get("songId").asLong)
        assertTrue(wy.getAsJsonObject("_types").has("128k"))
        val qqOrigin = origin.copy(ref = TrackRef("qqmusic", "42"))
        val studio = row("""{"id":81,"name":"Song","artists":[{"name":"Artist"}],"album":{"id":9,"name":"Album"},"duration":180040}""")
        val differentArtist = studio.deepCopy().apply {
            addProperty("id", 42)
            getAsJsonArray("artists")[0].asJsonObject.addProperty("name", "Other")
        }
        val demo = studio.deepCopy().apply {
            addProperty("id", 83)
            getAsJsonObject("album").addProperty("name", "Album demo")
        }
        val live = studio.deepCopy().apply { addProperty("id", 84); add("alias", JsonParser.parseString("""["Live"]""")) }
        val clip = studio.deepCopy().apply { addProperty("id", 85); addProperty("duration", 30_000) }
        val wrongVersions = listOf(differentArtist, demo, live, clip)
        assertNull(LxPlaybackCatalog.match(qqOrigin, "wy", wrongVersions))
        val wyMatch = requireNotNull(LxPlaybackCatalog.match(qqOrigin, "wy", wrongVersions + studio))
        assertEquals(81L, wyMatch.get("songId").asLong)
        assertEquals("81", wyMatch.get("songmid").asString)
        assertEquals("9", wyMatch.get("albumId").asString)
        assertNull(LxPlaybackCatalog.match(qqOrigin, "wy", listOf(studio, studio.deepCopy().apply { addProperty("id", 86) })))
        val qq = row("""{"songmid":"SongMid","songid":100,"songname":"Song","singer":[{"name":"Artist"}],
            "interval":180,"albumname":"Album","albummid":"AlbumMid","media_mid":"MediaMid"}""")
        val tx = requireNotNull(LxPlaybackCatalog.match(origin, "tx", listOf(qq)))
        assertEquals("SongMid", tx.get("songmid").asString)
        assertEquals(100L, tx.get("songId").asLong)
        assertEquals("MediaMid", tx.get("strMediaMid").asString)
        assertNull(LxPlaybackCatalog.match(origin, "tx", listOf(qq, qq.deepCopy().apply { addProperty("songid", 101) })))
        val kg = row("""{"Audioid":54,"OriSongName":"Song","FileHash":"low","HQFileHash":"high","ResFileHash":"000",
            "Singers":[{"name":"Artist"}],"AlbumName":"Album","Duration":180}""")
        val hashes = requireNotNull(LxPlaybackCatalog.match(origin, "kg", listOf(kg))).getAsJsonObject("_types")
        assertEquals(setOf("128k", "320k"), hashes.keySet())
        assertEquals("high", hashes.getAsJsonObject("320k").get("hash").asString)
        val mg = row("""{"contentId":"600913000007639264","copyrightId":"6005751YL8P","songId":"1135162566","name":"Song",
            "length":"00:03:00","singers":[{"name":"Artist"}],"albums":[{"name":"Album","id":"56"}]}""")
        val migu = requireNotNull(LxPlaybackCatalog.match(origin, "mg", listOf(mg)))
        assertEquals("600913000007639264", migu.get("contentId").asString)
        assertEquals("1135162566", migu.get("songmid").asString)
        assertEquals("6005751YL8P", migu.get("copyrightId").asString)
        assertNull(LxPlaybackCatalog.match(origin, "mg", listOf(mg.apply { addProperty("length", "00:00:30") })))
    }

    @Test fun missingCompatibilityGrantsExposeOnlyTheExactApprovableDomain() {
        val requested = mutableListOf<String>()
        val policy = ScriptNetworkPolicy(listOf("known.example"), strictRedirects = true, onMissingDomain = { requested += it })
        val upgraded = ScriptNetworkPolicy.compatibilityUrl("http://media.example:80/audio?ticket=opaque")
        assertEquals("https://media.example/audio?ticket=opaque", upgraded)
        val direct = assertThrows(SourceException::class.java) { policy.validateUrl(upgraded) }
        assertEquals(SourceErrorCode.PERMISSION_DENIED, direct.code)
        for (url in listOf("https://127.0.0.1", "https://media.example:8888/audio", "https://secret@private.example/audio")) {
            assertThrows(SourceException::class.java) { policy.validateUrl(url) }
            assertEquals(SourceErrorCode.PLUGIN, assertThrows(SourceException::class.java) {
                policy.validateCompatibilityRedirectTarget(url)
            }.code)
        }
        val redirect = assertThrows(SourceException::class.java) {
            policy.validateCompatibilityRedirectTarget("https://cdn.example/audio")
        }
        val generic = SourceException(SourceErrorCode.PERMISSION_DENIED)
        assertSame(direct, ScriptNetworkPolicy.preferredCompatibilityFailure(generic, direct))
        assertSame(redirect, ScriptNetworkPolicy.preferredCompatibilityFailure(direct, redirect))
        assertSame(redirect, ScriptNetworkPolicy.preferredCompatibilityFailure(redirect, direct))
        assertEquals(listOf("media.example"), requested)
        policy.reportMissingDomain(redirect)
        assertEquals(listOf("media.example", "cdn.example"), requested)
    }

    @Test fun mediaRedirectsUseTlsAndKeepTheDestinationGrantBoundary() {
        val policy = ScriptNetworkPolicy(listOf("api.example", "cdn.example"), strictRedirects = true, onMissingDomain = {})
        val request = Request.Builder().url("https://api.example/media").head().build()
        fun redirect(location: String) = response(byteArrayOf(), code = 302).newBuilder()
            .request(request).header("Location", location).build()

        redirect("http://cdn.example/song?token=a%2Fb").use {
            assertEquals("https://cdn.example/song?token=a%2Fb", policy.secureCompatibilityRedirect(it).header("Location"))
        }
        redirect("/song").use { assertSame(it, policy.secureCompatibilityRedirect(it)) }
        for ((target, code) in listOf("http://unapproved.example/song" to SourceErrorCode.PERMISSION_DENIED,
            "http://cdn.example:1234/song" to SourceErrorCode.PLUGIN, "https://user@cdn.example/song" to SourceErrorCode.PLUGIN)) {
            assertEquals(code, assertThrows(SourceException::class.java) {
                policy.secureCompatibilityRedirect(redirect(target))
            }.code)
        }
        val mediaLength = ScriptNetworkPolicy.MAX_RESPONSE_BYTES + 30L
        response(byteArrayOf(), mediaLength).newBuilder().request(request).header("Content-Length", mediaLength.toString()).build().use {
            val payload = policy.responsePayload(it, "utf8")
            assertEquals("", payload.get("body").asString)
            assertEquals(mediaLength.toString(), payload.getAsJsonObject("headers").get("Content-Length").asString)
        }
    }

    @Test fun compatibilityAudioRevocationGuardsPreviouslyIssuedHandlesAndUnstartedCalls() {
        val policy = ScriptNetworkPolicy(listOf("media.example.com"), strictRedirects = true)
        val resource = AudioResource("https://media.example.com/track", "standard")
        val directory = java.io.File(".")
        var current = true
        val handle = ScriptAudioResources.register("compatibility-audio-fixture", resource, policy, directory) { current }
        val native = ScriptAudioResources.register("native-audio-fixture", resource, policy, directory)
        try {
            assertTrue(ScriptAudioResources.isRegistered(handle.uri))
            val entry = ScriptAudioResources.entry(handle.uri)
            val call = entry.audioClient().newCall(Request.Builder().url(resource.uri).build())

            current = false
            assertFalse(ScriptAudioResources.isRegistered(handle.uri))
            assertEquals(SourceErrorCode.CANCELLED, assertThrows(SourceException::class.java) {
                ScriptAudioResources.entry(handle.uri)
            }.code)
            assertEquals(SourceErrorCode.CANCELLED, assertThrows(SourceException::class.java) {
                call.execute().close()
            }.code)
            assertTrue(ScriptAudioResources.isRegistered(native.uri))
        } finally {
            ScriptAudioResources.remove("compatibility-audio-fixture")
            ScriptAudioResources.remove("native-audio-fixture")
        }
    }

    @Test fun compatibilityTrackStoreRestoresOpaqueInputsAndKeepsLastCommittedRecord() {
        val directory = java.nio.file.Files.createTempDirectory("compatibility-tracks").toFile()
        try {
            val trackId = "[\"007\",[\"edition\",\"live\"]]"
            val track = com.google.gson.JsonObject().apply { addProperty("trackId", trackId) }
            val input = json("""{"id":"007","edition":"live","opaque":{"streamId":"S/21"}}""")
            val stored = CompatibilityTrackStore.Stored(trackId, track, input)
            CompatibilityTrackStore(directory).put(listOf(stored)) {}
            val reopened = CompatibilityTrackStore(directory)
            assertEquals(stored, reopened.get(trackId))
            assertNull(reopened.get("007"))

            var checkpoints = 0
            assertThrows(CancellationException::class.java) {
                val replacement = stored.copy(media = json("""{"id":"007","edition":"live","opaque":null}"""))
                reopened.put(listOf(replacement)) {
                    if (++checkpoints == 3) throw CancellationException("Source revision changed")
                }
            }
            assertEquals(stored, reopened.get(trackId))
            assertEquals(1, directory.listFiles().orEmpty().size)
        } finally { directory.deleteRecursively() }
    }

    @Test fun concurrentReadDeclarationsCannotIncludeWritesOrUndeclaredCapabilities() {
        val base = json("""{"id":"org.meilox.concurrent","name":"Fixture","author":"Tests","version":"1","apiVersion":2,
            "capabilities":["catalog.track","track.like","feature.invoke"],
            "features":{"cloud":["cloudSongs","deleteCloudSong"]},"permissions":{"storage":true}}""")
        val valid = base.deepCopy().apply {
            add("concurrentReadOperations", JsonParser.parseString("[\"catalog.track\"]"))
            add("concurrentReadFeatures", json("{\"cloud\":[\"cloudSongs\"]}"))
        }
        val manifest = PluginManifest.parse(valid.toString())
        assertEquals(setOf("catalog.track"), manifest.concurrentReadOperations)
        assertEquals(mapOf("cloud" to setOf("cloudSongs")), manifest.concurrentReadFeatures)
        for (operation in listOf("track.like", "account.get", "catalog.search", "unknown.read")) {
            rejects { PluginManifest.parse(valid.deepCopy().apply {
                add("concurrentReadOperations", com.google.gson.JsonArray().apply { add(operation) })
            }.toString()) }
        }
        rejects { PluginManifest.parse(valid.deepCopy().apply {
            add("concurrentReadFeatures", json("{\"cloud\":[\"undeclared\"]}"))
        }.toString()) }
        assertTrue(PluginManifest.parse(base.toString()).concurrentReadOperations.isEmpty())
    }

    @Test fun sandboxPoolSharesOnlyTheBindingAndRetiresAfterTheLastIdleLease() = runTest {
        var created = 0
        var closed = 0
        val pool = ScriptSandboxPool<java.io.Closeable>(ScriptConnectionGate(), this, idleTimeoutMs = 100)
        val factory = {
            created++
            com.google.common.util.concurrent.Futures.immediateFuture(java.io.Closeable { closed++ })
        }
        val first = pool.acquire(factory)
        val second = pool.acquire(factory)
        assertSame(first.value, second.value)
        assertEquals(1, created)
        pool.release(first)
        advanceTimeBy(200)
        assertEquals("An active invocation must retain the binding", 0, closed)
        pool.release(second)
        advanceTimeBy(50)
        val warm = pool.acquire(factory)
        assertSame(second.value, warm.value)
        advanceTimeBy(100)
        assertFalse(warm.retired.isCompleted)
        pool.release(warm)
        advanceUntilIdle()
        assertTrue(warm.retired.isCompleted)
        assertEquals(1, closed)
        val replacement = pool.acquire(factory)
        assertNotSame(warm.value, replacement.value)
        assertEquals(2, created)
        pool.invalidate(replacement)
        pool.release(replacement)
        advanceUntilIdle()
        assertEquals(2, closed)
    }

    @Test fun sandboxPoolKeepWarmRetainsBindingDuringPlaybackAndRetiresOncePaused() = runTest {
        var created = 0
        var closed = 0
        val pool = ScriptSandboxPool<java.io.Closeable>(ScriptConnectionGate(), this, idleTimeoutMs = 100)
        val factory = {
            created++
            com.google.common.util.concurrent.Futures.immediateFuture(java.io.Closeable { closed++ })
        }

        pool.setKeepWarm(enabled = true, create = factory, isClosed = { false })
        assertEquals(1, created)
        assertEquals(0, closed)

        advanceTimeBy(5_000)
        assertEquals("Keep-warm must prevent idle unbind across long songs", 0, closed)

        val preloaded = pool.acquire(factory)
        assertEquals("Background preload must reuse the warm sandbox without rebinding", 1, created)
        pool.release(preloaded)
        advanceTimeBy(500)
        assertEquals(0, closed)

        pool.setKeepWarm(enabled = false)
        advanceTimeBy(99)
        assertEquals(0, closed)
        advanceTimeBy(10)
        runCurrent()
        assertEquals("Turning keep-warm off must schedule normal idle retirement", 1, closed)
    }

    @Test fun retiredSandboxLeasesReleaseWhileAReplacementConnectionIsStillPending() = runTest {
        val pool = ScriptSandboxPool<java.io.Closeable>(ScriptConnectionGate(), this, idleTimeoutMs = 10)
        var closes = 0
        val old = pool.acquire { com.google.common.util.concurrent.Futures.immediateFuture(java.io.Closeable { closes++ }) }
        pool.invalidate(old)
        runCurrent()
        val future = com.google.common.util.concurrent.SettableFuture.create<java.io.Closeable>()
        val pending = async { pool.acquire { future } }
        runCurrent()
        val released = async { pool.release(old) }
        runCurrent()
        assertTrue("Retired callers must not wait for an unrelated replacement bind", released.isCompleted)
        future.set(java.io.Closeable { closes++ })
        val next = pending.await()
        assertFalse(next.retired.isCompleted)
        pool.release(next)
        advanceUntilIdle()
        assertEquals(2, closes)
    }

    @Test fun sandboxConnectionRetriesOnceBeforeExecutingTheInvocation() = runTest {
        val pool = ScriptSandboxPool<java.io.Closeable>(ScriptConnectionGate(), this, idleTimeoutMs = 10)
        var connections = 0
        var invocations = 0
        var closes = 0
        val pending = async {
            pool.withSandbox(
                create = {
                    connections++
                    if (connections == 1) {
                        com.google.common.util.concurrent.Futures.immediateFailedFuture(QuickJsSandboxDeadException())
                    } else {
                        com.google.common.util.concurrent.Futures.immediateFuture(java.io.Closeable { closes++ })
                    }
                },
                isClosed = { false },
            ) { _, _ -> invocations++; "resolved" }
        }
        runCurrent()
        assertEquals(1, connections)
        assertEquals(0, invocations)
        assertFalse(pending.isCompleted)
        advanceUntilIdle()
        assertEquals("resolved", pending.await())
        assertEquals(2, connections)
        assertEquals(1, invocations)
        assertEquals(1, closes)
    }

    @Test fun unavailableBindingsAreBoundedAndUnsupportedBindingsAreNotRetried() = runTest {
        for ((failure, expectedConnections) in listOf(
            QuickJsSandboxDeadException() to 2,
            QuickJsSandboxUnsupportedException() to 1,
        )) {
            val pool = ScriptSandboxPool<java.io.Closeable>(ScriptConnectionGate(), this, idleTimeoutMs = 10)
            var connections = 0
            var invocations = 0
            val pending = async {
                runCatching {
                    pool.withSandbox(
                        create = {
                            connections++
                            com.google.common.util.concurrent.Futures.immediateFailedFuture<java.io.Closeable>(failure)
                        },
                        isClosed = { false },
                    ) { _, _ -> invocations++ }
                }
            }
            advanceUntilIdle()
            assertTrue(pending.await().isFailure)
            assertEquals(expectedConnections, connections)
            assertEquals(0, invocations)
        }
    }

    @Test fun concurrentInvocationsShareTheReplacementAfterAConnectionFailure() = runTest {
        val pool = ScriptSandboxPool<java.io.Closeable>(ScriptConnectionGate(), this, idleTimeoutMs = 10)
        val binding = com.google.common.util.concurrent.SettableFuture.create<java.io.Closeable>()
        val replacement = java.io.Closeable { }
        var connections = 0
        var invocations = 0
        val create = {
            connections++
            if (connections == 1) binding
            else com.google.common.util.concurrent.Futures.immediateFuture(replacement)
        }
        val pending = List(2) {
            async {
                pool.withSandbox(create, isClosed = { false }) { value, _ -> invocations++; value }
            }
        }
        runCurrent()
        assertEquals(1, connections)
        binding.setException(QuickJsSandboxDeadException())
        advanceUntilIdle()
        pending.forEach { assertSame(replacement, it.await()) }
        assertEquals(2, connections)
        assertEquals(2, invocations)
    }

    @Test fun cancellingASandboxConnectionDoesNotRetryOrRunTheInvocation() = runTest {
        val pool = ScriptSandboxPool<java.io.Closeable>(ScriptConnectionGate(), this, idleTimeoutMs = 10)
        val binding = com.google.common.util.concurrent.SettableFuture.create<java.io.Closeable>()
        var connections = 0
        var invocations = 0
        var closes = 0
        val pending = async {
            pool.withSandbox(
                create = { connections++; binding },
                isClosed = { false },
            ) { _, _ -> invocations++ }
        }
        runCurrent()
        pending.cancelAndJoin()
        binding.set(java.io.Closeable { closes++ })
        advanceUntilIdle()
        assertTrue(pending.isCancelled)
        assertEquals(1, connections)
        assertEquals(0, invocations)
        assertEquals(1, closes)
    }

    @Test fun aClosedLeaseReconnectsButAnInvocationFailureIsNeverReplayed() = runTest {
        val closed = java.io.Closeable { }
        val replacement = java.io.Closeable { }
        val pool = ScriptSandboxPool<java.io.Closeable>(ScriptConnectionGate(), this, idleTimeoutMs = 10)
        var connections = 0
        var invocations = 0
        val result = pool.withSandbox(
            create = {
                connections++
                com.google.common.util.concurrent.Futures.immediateFuture(if (connections == 1) closed else replacement)
            },
            isClosed = { it === closed },
        ) { value, _ -> invocations++; value }
        assertSame(replacement, result)
        assertEquals(2, connections)
        assertEquals(1, invocations)
        val failure = runCatching {
            pool.withSandbox(
                create = { connections++; com.google.common.util.concurrent.Futures.immediateFuture(replacement) },
                isClosed = { false },
            ) { _, _ -> invocations++; throw QuickJsSandboxDeadException() }
        }.exceptionOrNull()
        assertTrue(failure is QuickJsSandboxDeadException)
        assertEquals(2, connections)
        assertEquals(2, invocations)
        advanceUntilIdle()
    }

    @Test fun apiAdmissionHasAnEndToEndDeadlineAndCallerCancellationDoesNotConsumeASlot() = runTest {
        val policy = ScriptNetworkPolicy(listOf("api.example.com"))
        val field = ScriptNetworkPolicy::class.java.getDeclaredField("apiConcurrency").apply { isAccessible = true }
        val permits = field.get(policy) as kotlinx.coroutines.sync.Semaphore
        repeat(ScriptNetworkPolicy.API_CONCURRENCY) { permits.acquire() }
        try {
            val expired = async { runCatching { policy.request(json("{\"url\":\"https://api.example.com/feed\"}")) } }
            runCurrent()
            advanceTimeBy(ScriptNetworkPolicy.REQUEST_TIMEOUT_MS + 1)
            runCurrent()
            assertEquals(SourceErrorCode.TIMEOUT, (expired.await().exceptionOrNull() as SourceException).code)
            val cancelled = async { policy.request(json("{\"url\":\"https://api.example.com/feed\"}")) }
            runCurrent()
            cancelled.cancelAndJoin()
            assertTrue(cancelled.isCancelled)
            assertEquals(0, permits.availablePermits)
        } finally { repeat(ScriptNetworkPolicy.API_CONCURRENCY) { permits.release() } }
        assertEquals(ScriptNetworkPolicy.API_CONCURRENCY, permits.availablePermits)
    }

    @Test fun cachedArtworkBypassesOccupiedDownloadSlotsAndStillChecksItsOwner() = kotlinx.coroutines.runBlocking {
        val policy = ScriptNetworkPolicy(listOf("images.example.com"))
        val directory = java.nio.file.Files.createTempDirectory("cached-artwork").toFile()
        val url = "https://images.example.com/cover"
        val file = ScriptNetworkPolicy.artworkFile(url, directory).apply { parentFile.mkdirs(); writeBytes(byteArrayOf(1, 2, 3)) }
        val field = ScriptNetworkPolicy::class.java.getDeclaredField("artworkConcurrency").apply { isAccessible = true }
        val permits = field.get(policy) as kotlinx.coroutines.sync.Semaphore
        repeat(ScriptNetworkPolicy.ARTWORK_CONCURRENCY) { permits.acquire() }
        try {
            assertEquals(ScriptNetworkPolicy.artworkUri(file), policy.artwork(url, directory))
            try {
                policy.artwork(url, directory) { throw CancellationException("Owner changed") }
                fail("A cached image still belongs to its original account")
            } catch (_: CancellationException) { }
        } finally {
            repeat(ScriptNetworkPolicy.ARTWORK_CONCURRENCY) { permits.release() }
            directory.deleteRecursively()
        }
    }

    @Test fun progressiveAudioSharesConnectionsWithoutTheMetadataTransferDeadline() {
        val policy = ScriptNetworkPolicy(listOf("api.example.com"))
        assertEquals(15_000, policy.client.callTimeoutMillis)
        assertEquals(0, policy.audioClient.callTimeoutMillis)
        assertEquals(policy.client.connectTimeoutMillis, policy.audioClient.connectTimeoutMillis)
        assertEquals(policy.client.readTimeoutMillis, policy.audioClient.readTimeoutMillis)
        assertSame(policy.client.connectionPool, policy.audioClient.connectionPool)
        assertNotSame(policy.client.dispatcher, policy.audioClient.dispatcher)
        assertSame(policy.audioClient, policy.audioClient)
        assertTrue(policy.audioClient.followRedirects)
    }

    @Test fun typedCatalogCacheSeparatesOwnersAndRejectsRetiredWritesAndAccountRebinds() {
        val cache = SourceCatalogCache()
        val first = cache.bind("source-a", "1+7", "account-a")
        val other = cache.bind("source-b", "1+7", "account-a")
        val track = Track(TrackRef("source", "opaque/A"), "Private A", emptyList())
        cache.putTracks(first, listOf(track))
        assertTrue(cache.tracks(other, listOf(track.ref)).isEmpty())
        val replacement = cache.bind("source-a", "1+8", "account-a")
        assertTrue(cache.tracks(replacement, listOf(track.ref)).isEmpty())
        val current = track.copy(title = "Current owner")
        cache.putTracks(replacement, listOf(current))
        for (action in listOf<() -> Unit>(
            { cache.putTracks(first, listOf(track)) },
            { cache.putAlbumSnapshot(first, SourceCatalogCache.AlbumSnapshot(
                SourceAlbumInfo(AlbumRef("source", "album"), "Retired"), listOf(track.ref))) },
            { cache.rebind(first, "late-account") },
            { cache.ensureOwner(first) },
        )) {
            try { action(); fail("A retired invocation must not mutate or replace the current scope") }
            catch (_: CancellationException) { }
        }
        cache.release(first)
        assertEquals(current, cache.tracks(replacement, listOf(track.ref))[track.ref])
        var checks = 0
        try {
            cache.putTracks(replacement, listOf(track)) {
                if (++checks == 2) throw CancellationException("Cancelled before commit")
            }
            fail("Cancellation must precede a cache mutation")
        } catch (_: CancellationException) { }
        assertEquals(current, cache.tracks(replacement, listOf(track.ref))[track.ref])
        val sameAccount = cache.rebind(replacement, "account-a")
        assertNotSame(replacement, sameAccount)
        assertTrue(cache.tracks(sameAccount, listOf(track.ref)).isEmpty())
        try { cache.rebind(replacement, "late-account"); fail("Same-account rebinding must retire the old token") }
        catch (_: CancellationException) { }
        cache.putTracks(sameAccount, listOf(track))
        val nextAccount = cache.rebind(sameAccount, "account-b")
        assertTrue(cache.tracks(nextAccount, listOf(track.ref)).isEmpty())
        cache.release(nextAccount)
        try { cache.account(nextAccount); fail("Released scopes must not serve account or catalog data") }
        catch (_: CancellationException) { }
    }

    @Test fun catalogMutationsRetireInterleavedIndexesOnSuccessAndFailureWithoutLosingAccountOrTrackReuse() {
        for (fail in listOf(false, true)) {
            val cache = SourceCatalogCache()
            val owner = cache.bind("source", "1", "account")
            val track = Track(TrackRef("source", "track"), "Retained metadata", emptyList())
            val ref = PlaylistRef("source", "liked")
            val snapshot = SourceCatalogCache.Snapshot(SourcePlaylist(ref, "Likes", trackCount = 1), listOf(track.ref))
            val account = SourceAccount(SourceAccountRef(ProviderInstanceId("source"), ProviderAccountId("account")), "Account")
            cache.putTracks(owner, listOf(track))
            cache.putAccount(owner, account)
            cache.putSnapshot(owner, snapshot)
            val before = cache.generation(owner)
            val failure = runCatching {
                cache.beginMutation(owner).use { mutation ->
                    assertEquals(before + 1, mutation.generation)
                    assertNull(cache.snapshot(owner, ref.playlistId))
                    // An overlapping read may observe the server before its mutation commits.
                    cache.putSnapshot(owner, snapshot)
                    cache.putLikedPlaylist(owner, ref.playlistId)
                    if (fail) throw java.io.IOException("The server outcome is unknown")
                }
            }.exceptionOrNull()
            assertEquals(fail, failure is java.io.IOException)
            assertEquals(before + 2, cache.generation(owner))
            assertNull(cache.snapshot(owner, ref.playlistId))
            assertNull(cache.likedPlaylist(owner))
            assertEquals(track, cache.tracks(owner, listOf(track.ref))[track.ref])
            assertEquals(true to account, cache.account(owner))
        }
    }

    @Test fun finishingAnOldCatalogMutationCannotClearAReplacementAccount() {
        val cache = SourceCatalogCache()
        val old = cache.bind("source", "1", "old")
        val mutation = cache.beginMutation(old)
        val replacement = cache.rebind(old, "new")
        val ref = PlaylistRef("source", "playlist")
        val snapshot = SourceCatalogCache.Snapshot(SourcePlaylist(ref, "New account"), emptyList())
        cache.putSnapshot(replacement, snapshot)
        mutation.close()
        mutation.close()
        assertNull(mutation.completedGeneration)
        assertEquals(snapshot, cache.snapshot(replacement, ref.playlistId))
        assertEquals(0L, cache.generation(replacement))
    }

    @Test fun invalidationEpochAndEntryRemovalStayInsideTheCachePublicationLock() {
        val cache = SourceCatalogCache()
        val owner = cache.bind("source", "1", "account")
        val ref = PlaylistRef("source", "playlist")
        val snapshot = SourceCatalogCache.Snapshot(SourcePlaylist(ref, "Old index"), emptyList())
        val oldGeneration = cache.generation(owner)
        val checked = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val publisher = executor.submit {
                cache.putSnapshot(owner, snapshot) {
                    assertEquals(oldGeneration, cache.generation(owner))
                    checked.countDown()
                    assertTrue(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
                }
            }
            assertTrue(checked.await(5, java.util.concurrent.TimeUnit.SECONDS))
            val invalidator = executor.submit<Long> { cache.invalidateCatalog(owner) }
            release.countDown()
            publisher.get(5, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals(oldGeneration + 1, invalidator.get(5, java.util.concurrent.TimeUnit.SECONDS))
            assertNull(cache.snapshot(owner, ref.playlistId))
            assertEquals(oldGeneration + 1, cache.generation(owner))
        } finally { release.countDown(); executor.shutdownNow() }
    }

    @Test fun typedCatalogCacheBoundsMemoryAndEvictsLeastRecentlyUsedTracksWithoutATtl() {
        var now = 1_000L
        val cache = SourceCatalogCache { now }
        val owner = cache.bind("source", "1", null)
        val account = SourceAccount(SourceAccountRef(ProviderInstanceId("source"), ProviderAccountId("verified-user")), "User")
        cache.putAccount(owner, account)
        val title = "x".repeat((SourceCatalogCache.MAX_BYTES - 16_384) / 8)
        fun track(id: String) = Track(TrackRef("source", id), title, emptyList())
        val tracks = listOf("a", "b", "c", "d").map(::track)
        cache.putTracks(owner, tracks)
        assertEquals(4, cache.tracks(owner, tracks.map { it.ref }).size)
        assertEquals(tracks.first(), cache.tracks(owner, listOf(tracks.first().ref))[tracks.first().ref])
        cache.putTracks(owner, listOf(track("e")))
        assertFalse(cache.tracks(owner, listOf(TrackRef("source", "b"))).containsKey(TrackRef("source", "b")))
        assertEquals(tracks.first(), cache.tracks(owner, listOf(tracks.first().ref))[tracks.first().ref])
        cache.putTracks(owner, listOf(track("huge").copy(title = "雪".repeat(SourceCatalogCache.MAX_BYTES / 2))))
        assertTrue(cache.tracks(owner, listOf(TrackRef("source", "huge"))).isEmpty())
        assertEquals(tracks.first(), cache.tracks(owner, listOf(tracks.first().ref))[tracks.first().ref])
        now += 10 * SourceCatalogCache.PAGE_TTL_MS
        assertEquals(tracks.first(), cache.tracks(owner, listOf(tracks.first().ref))[tracks.first().ref])
        assertEquals(true to account, cache.account(owner))
        assertEquals("verified-user", cache.account(owner).second?.ref?.accountId?.value)
        assertEquals(8192, SourceCatalogCache.MAX_ENTRIES)
    }

    @Test fun typedCatalogCachePreservesCompleteIndexesPageIdentityAndVerifiedAccounts() {
        var now = 1_000L
        val cache = SourceCatalogCache { now }
        val owner = cache.bind("source", "1", "account")
        val artists = mutableListOf(SourceArtist("Artist", ArtistRef("source", "artist/A")))
        val track = Track(TrackRef("source", "opaque/A"), "A", artists, artworkUrl = "owned:art/A")
        val second = track.copy(ref = TrackRef("source", "opaque/B"), title = "B")
        cache.putTracks(owner, listOf(track, second))
        artists.clear()
        val refs = listOf(second.ref, TrackRef("source", "missing"), track.ref, track.ref)
        val hits = cache.tracks(owner, refs)
        assertEquals(listOf("B", "A", "A"), refs.mapNotNull(hits::get).map { it.title })
        assertEquals("owned:art/A", hits[track.ref]?.artworkUrl)
        assertEquals("Artist", hits[track.ref]?.artists?.single()?.name)
        val playlist = SourcePlaylist(PlaylistRef("source", "playlist"), "Playlist", trackCount = 1534)
        cache.putSnapshot(owner, SourceCatalogCache.Snapshot(playlist, null))
        assertNull(cache.snapshot(owner, "playlist")?.ids)
        cache.putSnapshot(owner, SourceCatalogCache.Snapshot(playlist, emptyList()))
        assertEquals(emptyList<TrackRef>(), cache.snapshot(owner, "playlist")?.ids)
        val ids = (1..1534).map { TrackRef("source", "opaque/$it") }.toMutableList()
        cache.putSnapshot(owner, SourceCatalogCache.Snapshot(playlist, ids, metadataLimit = 5000))
        ids.clear()
        assertEquals(1534, cache.snapshot(owner, "playlist")?.ids?.size)
        assertEquals(5000, cache.snapshot(owner, "playlist")?.metadataLimit)
        cache.putLikedPlaylist(owner, "playlist")
        val albumArtists = mutableListOf(SourceArtist("Album artist"))
        val albumIds = mutableListOf(second.ref, track.ref, track.ref)
        val album = SourceAlbumInfo(AlbumRef("source", "playlist"), "Album", artists = albumArtists, trackCount = 3)
        cache.putAlbumSnapshot(owner, SourceCatalogCache.AlbumSnapshot(album, albumIds))
        albumArtists.clear()
        albumIds.clear()
        assertEquals(listOf(second.ref, track.ref, track.ref), cache.albumSnapshot(owner, "playlist")?.ids)
        assertEquals("Album artist", cache.albumSnapshot(owner, "playlist")?.album?.artists?.single()?.name)
        assertEquals(1534, cache.snapshot(owner, "playlist")?.ids?.size)
        val key = SourceCatalogCache.PageKey("playlist.tracks", "playlist", PageRequest())
        val page = SourcePage<SourceItem>(listOf(SourceItem.TrackItem(second)), hasMore = true, nextCursor = "next-page")
        cache.putPage(owner, key, page)
        assertEquals(page, cache.page(owner, key))
        assertNull(cache.page(owner, key.copy(page = PageRequest(offset = 30))))
        assertNull(cache.page(owner, key.copy(identity = "another-playlist")))
        assertNull(cache.page(owner, key.copy(operation = "library.likedTracks")))
        assertEquals(false to null, cache.account(owner))
        cache.putAccount(owner, null)
        assertEquals(true to null, cache.account(owner))
        val account = SourceAccount(SourceAccountRef(ProviderInstanceId("source"), ProviderAccountId("account")), "User")
        cache.putAccount(owner, account)
        now += SourceCatalogCache.PAGE_TTL_MS
        assertNull(cache.page(owner, key))
        assertEquals(1534, cache.snapshot(owner, "playlist")?.ids?.size)
        assertEquals(true to account, cache.account(owner))
        cache.putPage(owner, key, page)
        cache.invalidateCatalog(owner)
        assertNull(cache.snapshot(owner, "playlist"))
        assertNull(cache.albumSnapshot(owner, "playlist"))
        assertNull(cache.likedPlaylist(owner))
        assertNull(cache.page(owner, key))
        assertEquals(true to account, cache.account(owner))
        assertEquals(setOf(track.ref, second.ref), cache.tracks(owner, refs).keys)
        val next = cache.rebind(owner, "next-account")
        assertEquals(false to null, cache.account(next))
        assertTrue(cache.tracks(next, refs).isEmpty())
    }

    @Test fun albumIndexesShareTheCatalogBudgetAndCannotDisplaceMetadataWithAnOversizedEntry() {
        val cache = SourceCatalogCache()
        val owner = cache.bind("source", "1", null)
        val other = cache.bind("other", "1", null)
        val track = Track(TrackRef("source", "track"), "Track", emptyList())
        cache.putTracks(owner, listOf(track))
        val album = SourceAlbumInfo(AlbumRef("source", "album"), "Album")
        cache.putAlbumSnapshot(owner, SourceCatalogCache.AlbumSnapshot(album, listOf(track.ref, track.ref)))
        assertNull(cache.albumSnapshot(other, "album"))
        assertEquals(listOf(track.ref, track.ref), cache.albumSnapshot(owner, "album")?.ids)
        cache.putAlbumSnapshot(owner, SourceCatalogCache.AlbumSnapshot(album.copy(ref = AlbumRef("source", "oversized")),
            List(100_000) { track.ref }))
        assertNull(cache.albumSnapshot(owner, "oversized"))
        assertEquals(track, cache.tracks(owner, listOf(track.ref))[track.ref])
        assertEquals(album, cache.albumSnapshot(owner, "album")?.album)
        cache.release(owner)
        try { cache.albumSnapshot(owner, "album"); fail("Released owners must not retain album indexes") }
        catch (_: CancellationException) { }
    }

    @Test fun largeCatalogResultsStayExplicitlyDeclaredAndCannotExpandProtocolState() {
        assertEquals(32L * 1024 * 1024, ScriptRuntime.MAX_HEAP_BYTES)
        assertEquals(256 * 1024, ScriptRuntime.MAX_RESULT_BYTES)
        assertEquals(2 * 1024 * 1024, ScriptRuntime.MAX_CATALOG_RESULT_BYTES)
        val manifest = PluginManifest("example.source", name = "Source", author = "Author", version = "1", apiVersion = 2,
            capabilities = setOf("playlist.get", "album.get", "catalog.tracks", "library.likedTracks", "catalog.track", "feature.invoke"))
        for (operation in listOf("playlist.get", "album.get", "catalog.tracks")) {
            assertEquals(ScriptRuntime.MAX_CATALOG_RESULT_BYTES, scriptResultLimit(manifest, operation, json("{}")))
            assertEquals(ScriptRuntime.MAX_RESULT_BYTES, scriptResultLimit(manifest.copy(capabilities = emptySet()), operation, json("{}")))
        }
        assertEquals(ScriptRuntime.MAX_CATALOG_RESULT_BYTES, scriptResultLimit(manifest, "library.likedTracks", json("{\"metadataOnly\":true}")))
        for (operation in listOf("library.likedTracks", "catalog.track", "feature.invoke")) {
            assertEquals(ScriptRuntime.MAX_RESULT_BYTES, scriptResultLimit(manifest, operation, json("{}")))
        }
        assertEquals(ScriptRuntime.MAX_RESULT_BYTES, scriptResultLimit(manifest, "library.likedTracks", json("{\"metadataOnly\":\"true\"}")))
        val large = "x".repeat(600 * 1024)
        val result = com.google.gson.JsonObject().apply { addProperty("result", large) }.toString()
        rejects { parseScriptResult(result) }
        assertEquals(large, parseScriptResult(result, ScriptRuntime.MAX_CATALOG_RESULT_BYTES).asJsonObject["result"].asString)
        rejects { parseScriptResult(result, ScriptRuntime.MAX_CATALOG_RESULT_BYTES + 1) }
        rejects { parseScriptResult(com.google.gson.JsonObject().apply {
            addProperty("result", "雪".repeat(ScriptRuntime.MAX_CATALOG_RESULT_BYTES / 3 + 1))
        }.toString(), ScriptRuntime.MAX_CATALOG_RESULT_BYTES) }
        rejects { parseScriptResult("""{"request":{"cache":{"op":"get","key":"catalog"}}}""", ScriptRuntime.MAX_CATALOG_RESULT_BYTES) }
        rejects { parseScriptResult(com.google.gson.JsonObject().apply {
            add("request", com.google.gson.JsonObject().apply { addProperty("url", "https://example.com/"); addProperty("body", large) })
            add("state", json("{}"))
        }.toString(), ScriptRuntime.MAX_CATALOG_RESULT_BYTES) }
        rejects { parseScriptResult(com.google.gson.JsonObject().apply {
            add("result", com.google.gson.JsonObject().apply {
                add("hostEffect", json("{\"type\":\"source.continue\"}")); addProperty("continuation", large)
            })
        }.toString(), ScriptRuntime.MAX_CATALOG_RESULT_BYTES) }
        rejects { parseScriptResult(com.google.gson.JsonObject().apply {
            add("request", json("{\"url\":\"https://example.com/\"}")); addProperty("state", "x".repeat(65_537))
        }.toString(), ScriptRuntime.MAX_CATALOG_RESULT_BYTES) }
        val declared = json(minimal.replace("\"apiVersion\":1", "\"apiVersion\":2")).apply {
            add("capabilities", com.google.gson.JsonArray().apply { add("catalog.track"); add("catalog.tracks") })
            addProperty("catalogBatchSize", 1000)
            add("discardStorageKeys", com.google.gson.JsonArray().apply { add("profile") })
        }
        assertEquals(1000, PluginManifest.parse(declared.toString()).catalogBatchSize)
        assertEquals(setOf("profile"), PluginManifest.parse(declared.toString()).discardStorageKeys)
        rejects { PluginManifest.parse(declared.deepCopy().apply { addProperty("catalogBatchSize", 1001) }.toString()) }
        rejects { PluginManifest.parse(declared.deepCopy().apply {
            add("sessionKeys", com.google.gson.JsonArray().apply { add("profile") })
            add("permissions", json("{\"storage\":true}"))
        }.toString()) }
    }

    @Test fun onlyOptedInResponseSizeFailuresJoinTheExistingNetworkRecoveryProtocol() {
        val size = SourceResponseSizeException()
        assertNull(scriptErrorResponse(size, false))
        assertEquals("RESPONSE_TOO_LARGE", scriptErrorResponse(size, true)?.get("error")?.asString)
        for (code in listOf(SourceErrorCode.NETWORK, SourceErrorCode.TIMEOUT)) {
            assertEquals(code.name, scriptErrorResponse(SourceException(code), true)?.get("error")?.asString)
            assertNull(scriptErrorResponse(SourceException(code), false))
        }
        for (code in listOf(SourceErrorCode.INVALID_RESPONSE, SourceErrorCode.PLUGIN, SourceErrorCode.AUTH_REQUIRED, SourceErrorCode.AUTH_EXPIRED)) {
            assertNull(scriptErrorResponse(SourceException(code), true))
        }
    }

    @Test fun libraryDiagnosticsOnlySummarizeKnownRoutesAndResponseFields() {
        val frame = json("""{"url":"https://music.163.com/weapi/user/playlist/collect?uid=private-query","headers":{"Cookie":"private-cookie"}}""")
        val label = libraryRequestLabel(frame)
        assertEquals("music.163.com/weapi/user/playlist/collect", label)
        assertEquals("other-route", libraryRequestLabel(json("""{"url":"https://music.163.com/weapi/user/playlist/private-id"}""")))
        assertEquals("other-route", libraryRequestLabel(json("""{"url":"https://example.org/weapi/user/playlist/collect"}""")))
        val response = json("""{"status":200,"body":" <html>private-body","setCookies":["private-cookie"]}""")
        assertEquals("$label http=200 body=markup chars=19 apiCode=200 reason=invalid-json",
            libraryResponseSummary(label, response, json("""{"reason":"invalid-json","apiCode":200,"extra":"private-body"}""")))
        assertEquals("$label http=200 body=markup chars=19 apiCode=- reason=-",
            libraryResponseSummary(label, response, json("""{"reason":"private-body","apiCode":200}""")))
    }

    @Test fun smsLoginDiagnosticsOnlySummarizeKnownStagesAndStatusCodes() {
        val frame = json("""{"url":"https://sdk.reg.163.com/uns/sdk/login/mob/sms/v1/login?query=private-query","body":"private-request"}""")
        val label = loginRequestLabel(frame)
        assertEquals("urs-verify", label)
        val response = json("""{"status":200,"body":"{\"result\":\"12022\",\"data\":\"private-body\"}","setCookies":["private-cookie"]}""")
        assertEquals("urs-verify http=200 apiCode=12022", loginResponseSummary(label, response, null))
        val unknown = loginRequestLabel(json("""{"url":"https://example.org/uns/sdk/login/mob/sms/v1/login"}"""))
        assertEquals("other-route http=200 apiCode=-", loginResponseSummary(unknown, response, null))
        val invalid = json("""{"apiCode":"private-value"}""")
        assertEquals("urs-verify http=- apiCode=-", loginResponseSummary(label, null, invalid))
    }

    @Test fun phoneBindingDiagnosticsOnlyTraceTheBindingActionsAndKnownEndpoints() {
        val plugin = BundledSourceProvisioner.NETEASE_ID
        val submit = json("""{"feature":"security","action":"submitPhoneBindingCode","parameters":{"code":"042391"}}""")
        assertEquals("submitPhoneBindingCode", phoneBindingTraceAction(plugin, "feature.invoke", submit))
        assertEquals("beginPhoneBinding", phoneBindingTraceAction(plugin, "feature.invoke",
            json("""{"feature":"security","action":"beginPhoneBinding"}""")))
        assertEquals("sendPhoneBindingCode", phoneBindingTraceAction(plugin, "feature.invoke",
            json("""{"feature":"security","action":"sendPhoneBindingCode"}""")))
        assertEquals("confirmPhoneBinding", phoneBindingTraceAction(plugin, "feature.invoke",
            json("""{"feature":"security","action":"confirmPhoneBinding"}""")))
        assertNull(phoneBindingTraceAction(plugin, "feature.invoke",
            json("""{"feature":"security","action":"summary"}""")))
        assertNull(phoneBindingTraceAction(plugin, "feature.invoke",
            json("""{"feature":"login","action":"submitPhoneBindingCode"}""")))
        assertNull(phoneBindingTraceAction(plugin, "account.get", submit))
        assertNull(phoneBindingTraceAction("org.example.source", "feature.invoke", submit))

        val path = "/eapi/feedback/account/cellphone/replace"
        fun frame(url: String, method: String = "POST") =
            json("""{"url":"$url","method":"$method","body":"private-proof","headers":{"Cookie":"private-cookie"}}""")
        val recognized = frame("https://interface3.music.163.com$path?ignored=private-query")
        assertEquals("phone-replace", phoneBindingRequestLabel(recognized))
        for ((suffix, label) in mapOf(
            "/eapi/user/binding/cellphone" to "phone-status",
            "/eapi/user/bindorunbind/safecheck" to "phone-safecheck",
            "$path/check" to "phone-replace-check",
            "/eapi/middle/captcha/sent/v1" to "phone-send",
        )) {
            assertEquals(label, phoneBindingRequestLabel(frame("https://interface3.music.163.com$suffix")))
        }
        assertEquals("other-route", phoneBindingRequestLabel(frame("https://interface3.music.163.com$path/check/private-path")))
        assertEquals("other-route", phoneBindingRequestLabel(frame("https://interface3.music.163.com$path", "GET")))
        assertEquals("other-route", phoneBindingRequestLabel(frame("https://example.org$path")))
        assertEquals("other-route", phoneBindingRequestLabel(frame("http://interface3.music.163.com$path")))
        assertEquals("other-route", phoneBindingRequestLabel(frame("https://interface3.music.163.com:8443$path")))
    }

    @Test fun phoneBindingCookiesFollowProviderPathAndSecureOrigin() {
        val jar = NeteasePhoneBindingCookies()
        val origin = "https://interface3.music.163.com"
        val safecheck = "$origin/eapi/user/bindorunbind/safecheck".toHttpUrl()
        val replaceCheck = "$origin/eapi/feedback/account/cellphone/replace/check".toHttpUrl()
        val replace = "$origin/eapi/feedback/account/cellphone/replace"
        val send = "$origin/eapi/middle/captcha/sent/v1"

        assertEquals(2, jar.save(safecheck, headersOf(
            "Set-Cookie", "flow_check=fixture-a; Path=/eapi; Secure; HttpOnly",
            "Set-Cookie", "flow_device=fixture-b; Domain=.music.163.com; Path=/eapi; Secure",
        )))
        assertEquals(1, jar.save(replaceCheck, headersOf(
            "Set-Cookie", "flow_replace=fixture-c; Path=/eapi/feedback/account/cellphone/replace; Secure",
        )))

        val (sendRequest, sendCount) = jar.attach(phoneBindingPost(send))
        assertEquals(2, sendCount)
        assertEquals(setOf("flow_check=fixture-a", "flow_device=fixture-b"),
            sendRequest.header("Cookie").orEmpty().split("; ").toSet())

        val (replaceRequest, replaceCount) = jar.attach(phoneBindingPost("$replace?ignored=value"))
        assertEquals(3, replaceCount)
        assertEquals(setOf("flow_check=fixture-a", "flow_device=fixture-b", "flow_replace=fixture-c"),
            replaceRequest.header("Cookie").orEmpty().split("; ").toSet())

        val excluded = listOf(
            phoneBindingPost("http://interface3.music.163.com/eapi/feedback/account/cellphone/replace"),
            phoneBindingPost("https://interface.music.163.com/eapi/feedback/account/cellphone/replace"),
            phoneBindingPost("https://interface3.music.163.com:8443/eapi/feedback/account/cellphone/replace"),
            phoneBindingPost("$replace/extra"),
            phoneBindingPost("$origin/eapi/song/detail"),
            phoneBindingPost(replace).newBuilder().get().build(),
        )
        for (request in excluded) {
            val (outgoing, count) = jar.attach(request)
            assertEquals(request.url.toString(), 0, count)
            assertNull(outgoing.header("Cookie"))
        }
    }

    @Test fun phoneBindingCookiesRespectExpirationAndCannotOverrideRequestOrAccountCookies() {
        val jar = NeteasePhoneBindingCookies()
        val origin = "https://interface3.music.163.com"
        val safecheck = "$origin/eapi/user/bindorunbind/safecheck".toHttpUrl()
        val replace = "$origin/eapi/feedback/account/cellphone/replace"

        jar.save(safecheck, headersOf(
            "Set-Cookie", "flow_collision=server-value; Path=/eapi; Secure",
            "Set-Cookie", "flow_deleted=initial-value; Path=/eapi; Secure",
            "Set-Cookie", "flow_keep=fixture; Path=/eapi; Secure",
            "Set-Cookie", "flow_wrong_domain=fixture; Domain=example.org; Path=/eapi; Secure",
            "Set-Cookie", "flow_expired=fixture; Expires=Tue, 01 Jan 1980 00:00:00 GMT; Path=/eapi; Secure",
            "Set-Cookie", "MUSIC_U=server-session; Path=/eapi; Secure",
            "Set-Cookie", "MUSIC_A=server-anonymous-session; Path=/eapi; Secure",
            "Set-Cookie", "__csrf=server-csrf; Path=/eapi; Secure",
        ))
        val (beforeDeletion, beforeCount) = jar.attach(phoneBindingPost(replace))
        assertEquals(3, beforeCount)
        assertEquals(setOf("flow_collision=server-value", "flow_deleted=initial-value", "flow_keep=fixture"),
            beforeDeletion.header("Cookie").orEmpty().split("; ").toSet())

        jar.save(safecheck, headersOf("Set-Cookie", "flow_deleted=; Max-Age=0; Path=/eapi; Secure"))

        val original = "MUSIC_U=account-session; __csrf=account-csrf; flow_collision=request-value"
        val request = phoneBindingPost(replace).newBuilder().header("Cookie", original).build()
        val (outgoing, count) = jar.attach(request)
        assertEquals(1, count)
        assertEquals("$original; flow_keep=fixture", outgoing.header("Cookie"))
        assertEquals(original, request.header("Cookie"))
    }

    @Test fun phoneBindingCookiesAreScopedToTheJarAndClosedPermanently() {
        val jar = NeteasePhoneBindingCookies()
        val origin = "https://interface3.music.163.com"
        val replaceCheck = "$origin/eapi/feedback/account/cellphone/replace/check".toHttpUrl()
        val request = phoneBindingPost("$origin/eapi/feedback/account/cellphone/replace")
        val fixture = headersOf("Set-Cookie", "flow_replace=fixture; Path=/eapi; Secure")
        assertEquals(1, jar.save(replaceCheck, fixture))
        assertEquals(1, jar.attach(request).second)
        assertNull(NeteasePhoneBindingCookies().attach(request).first.header("Cookie"))

        jar.close()
        assertEquals(0, jar.attach(request).second)
        assertNull(jar.attach(request).first.header("Cookie"))
        assertEquals(0, jar.save(replaceCheck, fixture))
        assertNull(jar.attach(request).first.header("Cookie"))

        val freshJar = NeteasePhoneBindingCookies()
        val wrongOriginsAndRoutes = listOf(
            "http://interface3.music.163.com/eapi/feedback/account/cellphone/replace/check",
            "https://interface.music.163.com/eapi/feedback/account/cellphone/replace/check",
            "https://interface3.music.163.com:8443/eapi/feedback/account/cellphone/replace/check",
            "$origin/eapi/song/detail",
        )
        for (url in wrongOriginsAndRoutes) {
            assertEquals(url, 0, freshJar.save(url.toHttpUrl(), fixture))
        }
        assertEquals(0, freshJar.attach(request).second)
    }

    private fun phoneBindingPost(url: String): Request = Request.Builder()
        .url(url)
        .post("".toRequestBody())
        .build()

    @Test fun phoneBindingDiagnosticsOnlySummarizeAllowlistedResponseMetadata() {
        fun response(body: String, cookies: String = "[]") = json("""{"status":200,"setCookies":$cookies}""").apply {
            addProperty("body", body)
        }
        val label = "phone-replace"
        val details = response("""
            {"code":200,"message":"private-message","data":{"replaceResult":false,"phoneCheckResult":{"exist":-1},
            "phone":"12345678901","countryCode":86,"flowId":"private-identifier","proof":"private-proof"}}
        """.trimIndent(), """[
            "NMTID=private-token; Secure", "unknown-name=private-value", "NMCID=first", "NMCID=duplicate",
            "unknown=MUSIC_A=private-value", "NMDI; Path=/invalid", "MUSIC_U=private-session", "__csrf=private-csrf"
        ]""")
        assertEquals(
            "phone-replace requestStage=new http=200 apiCode=200 setCookies=8 cookieNames=[NMCID,NMTID,MUSIC_U,__csrf] " +
                "replaceResult=boolean phoneCheckResult.exist=number",
            phoneBindingResponseSummary(label, details, "new"),
        )
        assertEquals(
            "phone-replace http=200 apiCode=- setCookies=0 cookieNames=[] replaceResult=object phoneCheckResult.exist=string",
            phoneBindingResponseSummary(label, response(
                """{"code":"042391","replaceResult":{"value":"private-secret"},"phoneCheckResult":{"exist":"12345678901"}}"""
            )),
        )
        assertEquals(
            "phone-replace http=200 apiCode=- setCookies=0 cookieNames=[] replaceResult=null phoneCheckResult.exist=missing",
            phoneBindingResponseSummary(label, response("""{"code":12345678901,"data":{"replaceResult":null}}""")),
        )
        assertEquals("phone-replace http=200 apiCode=- setCookies=0 cookieNames=[]",
            phoneBindingResponseSummary(label, response("<html>private"), "private-stage"))
        assertEquals("phone-replace requestStage=old http=- apiCode=- setCookies=- cookieNames=[]",
            phoneBindingResponseSummary(label, null, "old"))
        assertEquals("phone-send requestStage=old http=200 apiCode=200 setCookies=8 cookieNames=[NMCID,NMTID,MUSIC_U,__csrf]",
            phoneBindingResponseSummary("phone-send", details, "old"))
        assertEquals(
            "phone-replace requestStage=new http=200 apiCode=200 setCookies=8 cookieNames=[NMCID,NMTID,MUSIC_U,__csrf] " +
                "flowCookiesSent=3 flowCookiesSaved=0 replaceResult=boolean phoneCheckResult.exist=number",
            phoneBindingResponseSummary(label, details.deepCopy().apply {
                addProperty("flowCookiesSent", 3)
                addProperty("flowCookiesSaved", 0)
            }, "new"),
        )
        assertEquals(
            "phone-send http=200 apiCode=200 setCookies=0 cookieNames=[]",
            phoneBindingResponseSummary("phone-send", response("""{"code":200}""").apply {
                addProperty("flowCookiesSent", "12345678901")
                addProperty("flowCookiesSaved", "private-value")
            }),
        )
        assertEquals("other-route", phoneBindingResponseSummary("other-route", details))
        assertEquals("no-request", phoneBindingResponseSummary("no-request", details))
    }

    @Test fun phoneBindingDiagnosticsOnlySummarizeKnownRequestAndResultStages() {
        fun requestState(stage: String) = json("""{"phoneBindingFlow":{"stage":"$stage","owner":"private-owner","id":"private-id"}}""")
        assertEquals("old", phoneBindingRequestStage("phone-send", requestState("old")))
        assertEquals("new", phoneBindingRequestStage("phone-replace", requestState("new")))
        assertEquals("confirm", phoneBindingRequestStage("phone-replace", requestState("confirm")))
        assertNull(phoneBindingRequestStage("phone-safecheck", requestState("old")))
        assertNull(phoneBindingRequestStage("phone-replace", requestState("private-stage")))
        assertEquals("old-missing-verification",
            phoneBindingResultStage(json("""{"stage":"old","reason":"missingVerification","message":"private-message"}""")))
        assertEquals("old-sent", phoneBindingResultStage(json("""{"stage":"old","status":"sent"}""")))
        assertEquals("complete", phoneBindingResultStage(json("""{"stage":"complete","message":"private-message"}""")))
        assertEquals("rejected", phoneBindingResultStage(json("""{"stage":"rejected","message":"private-message"}""")))
        assertEquals("continue", phoneBindingResultStage(json("""{"hostEffect":{"type":"private-proof"}}""")))
        assertNull(phoneBindingResultStage(json("""{"stage":"private-stage","status":"private-status"}""")))
    }

    @Test fun queuedScriptOperationsHaveBoundedAdmissionAndNeverRunAfterCancellation() = runTest {
        val operations = Mutex()
        var expiredStarted = false
        var cancelledStarted = false
        val first = async { operations.withScriptOperationTimeout(200) { delay(150); "first" } }
        val expired = async { runCatching { operations.withScriptOperationTimeout(100) { expiredStarted = true } } }
        val cancelled = async { operations.withScriptOperationTimeout(200) { cancelledStarted = true } }
        runCurrent()
        assertFalse(first.isCompleted)
        assertFalse(expired.isCompleted)
        cancelled.cancelAndJoin()
        advanceUntilIdle()
        assertEquals("first", first.await())
        assertTrue(expired.await().exceptionOrNull() is TimeoutCancellationException)
        assertFalse(expiredStarted)
        assertFalse(cancelledStarted)
        assertEquals("recovered", operations.withScriptOperationTimeout(100) { "recovered" })
    }

    @Test fun scriptExecutionTimeoutAndCallerCancellationReleaseTheOperationLock() = runTest {
        val operations = Mutex()
        val expired = async {
            runCatching { operations.withScriptOperationTimeout(100) { delay(101) } }
        }
        advanceUntilIdle()
        assertTrue(expired.await().exceptionOrNull() is TimeoutCancellationException)
        assertEquals("recovered", operations.withScriptOperationTimeout(100) { "recovered" })

        var entered = false
        val cancelled = async {
            operations.withScriptOperationTimeout(1000) { entered = true; awaitCancellation() }
        }
        runCurrent()
        assertTrue(entered)
        cancelled.cancelAndJoin()
        assertTrue(cancelled.isCancelled)
        assertEquals("after cancellation", operations.withScriptOperationTimeout(100) { "after cancellation" })
    }

    @Test fun cancelledBindingsRetireTheirLateSandboxBeforeAnotherConnectionStarts() = runTest {
        for (completedBeforeCancellation in listOf(false, true)) {
            val gate = ScriptConnectionGate()
            val pending = com.google.common.util.concurrent.SettableFuture.create<java.io.Closeable>()
            var created = 0
            var retired = 0
            val oldSandbox = java.io.Closeable { retired++ }
            val currentSandbox = java.io.Closeable { }
            val old = async { gate.connect { created++; pending } }
            runCurrent()
            if (completedBeforeCancellation) pending.set(oldSandbox)
            old.cancelAndJoin()
            assertFalse("Cancelling a waiter must not cancel AndroidX's binding future", pending.isCancelled)
            val next = async { gate.connect { created++; com.google.common.util.concurrent.Futures.immediateFuture(currentSandbox) } }
            runCurrent()
            if (!completedBeforeCancellation) {
                assertEquals(1, created)
                assertFalse(next.isCompleted)
                val abandoned = async { gate.connect<java.io.Closeable> { error("A cancelled successor must not open another binding") } }
                runCurrent()
                abandoned.cancelAndJoin()
                pending.set(oldSandbox)
            }
            val lease = next.await()
            assertSame(currentSandbox, lease.value)
            assertEquals(1, retired)
            assertEquals(2, created)
            lease.close()
        }
    }

    @Test fun failedLateAndNormalClosesKeepTheBindingRetiredAndSanitizeTheirFailures() = runTest {
        val secret = "private-framework-close-message"
        for (lateClose in listOf(false, true)) {
            val gate = ScriptConnectionGate()
            var closes = 0
            var factories = 0
            val sandbox = java.io.Closeable { closes++; throw IllegalStateException(secret) }
            if (lateClose) {
                val pending = com.google.common.util.concurrent.SettableFuture.create<java.io.Closeable>()
                val waiting = async { gate.connect { factories++; pending } }
                runCurrent()
                waiting.cancelAndJoin()
                pending.set(sandbox)
                runCurrent()
            } else {
                val lease = gate.connect { factories++; com.google.common.util.concurrent.Futures.immediateFuture(sandbox) }
                val failure = runCatching { lease.close() }.exceptionOrNull() ?: error("Expected the failed close")
                val result = scriptRuntimeFailure(failure, ScriptRuntimePhase.REQUEST, requestSent = true)
                assertEquals(SourceErrorCode.UNAVAILABLE, result.code)
                assertTrue(result.outcomeUnknown)
                assertFalse(result.message.orEmpty().contains(secret))
                assertNull(result.cause)
                lease.close()
            }
            repeat(2) {
                try {
                    gate.connect<java.io.Closeable> { factories++; error("A failed unbind must not be retried") }
                    fail("Expected the retired connection failure")
                } catch (failure: Exception) {
                    val result = scriptRuntimeFailure(failure, ScriptRuntimePhase.CONNECTION)
                    assertEquals(SourceErrorCode.UNAVAILABLE, result.code)
                    assertFalse(result.outcomeUnknown)
                    assertFalse(result.message.orEmpty().contains(secret))
                    assertNull(result.cause)
                }
            }
            assertEquals(1, factories)
            assertEquals(1, closes)
        }
    }

    @Test fun engineAvailabilityDoesNotRevokeSourcesAndResourceViolationsRemainFatal() {
        val secret = "private-session-in-engine-message"
        val failures = listOf(
            QuickJsSandboxDeadException(secret) to SourceErrorCode.UNAVAILABLE,
            QuickJsIsolateTerminatedException(secret) to SourceErrorCode.UNAVAILABLE,
            QuickJsDataInputException(secret) to SourceErrorCode.UNAVAILABLE,
            IllegalStateException(secret) to SourceErrorCode.UNAVAILABLE,
            QuickJsSandboxUnsupportedException(secret) to SourceErrorCode.UNSUPPORTED,
            QuickJsMemoryLimitExceededException(secret) to SourceErrorCode.PLUGIN,
            QuickJsEvaluationResultSizeLimitExceededException(secret) to SourceErrorCode.INVALID_RESPONSE,
        )
        for ((failure, code) in failures) {
            val result = scriptRuntimeFailure(java.util.concurrent.ExecutionException(failure), ScriptRuntimePhase.CONNECTION)
            assertEquals(code, result.code)
            assertFalse(result.message.orEmpty().contains(secret))
            assertNull(result.cause)
            assertFalse(result.outcomeUnknown)
            assertEquals(code == SourceErrorCode.UNAVAILABLE, result is SourceRuntimeUnavailableException)
        }
        val evaluation = QuickJsEvaluationFailedException(secret)
        assertEquals(SourceErrorCode.PLUGIN, scriptRuntimeFailure(evaluation, ScriptRuntimePhase.SCRIPT).code)
        assertEquals(SourceErrorCode.INVALID_RESPONSE, scriptRuntimeFailure(evaluation, ScriptRuntimePhase.OPERATION).code)
        assertEquals(SourceErrorCode.PLUGIN, scriptRuntimeFailure(
            QuickJsSandboxDeadException(secret), ScriptRuntimePhase.OPERATION, memoryLimited = true).code)
        assertTrue(scriptRuntimeFailure(QuickJsSandboxDeadException(secret),
            ScriptRuntimePhase.OPERATION, requestSent = true).outcomeUnknown)
        val explicitBusinessFailure = SourceException(SourceErrorCode.UNAVAILABLE)
        assertSame(explicitBusinessFailure, scriptRuntimeFailure(explicitBusinessFailure, ScriptRuntimePhase.OPERATION, requestSent = true))
        assertFalse(explicitBusinessFailure.outcomeUnknown)
        assertFalse(explicitBusinessFailure is SourceRuntimeUnavailableException)
        val denied = SourceException(SourceErrorCode.PLUGIN)
        assertSame(denied, scriptRuntimeFailure(denied, ScriptRuntimePhase.REQUEST))
    }

    @Test fun lazyArtworkUsesTheExistingDurableFileKeyWithoutExposingUrlCredentials() {
        val root = java.nio.file.Files.createTempDirectory("source-artwork").toFile()
        try {
            val url = "https://cdn.example/cover.jpg?token=private-token"
            val file = ScriptNetworkPolicy.artworkFile(url, java.io.File(root, "org.example.music"))
            val uri = ScriptNetworkPolicy.artworkUri(file)
            assertEquals("18d2af4d3b1377406286612d6b43c405f2d25102d16a1296588bb67f5df2eeff", file.name)
            assertFalse(uri.contains("private-token"))
            assertFalse(uri.contains("cdn.example"))
            assertEquals("org.example.music" to file.canonicalFile, sourceArtworkLocation(root, uri))
            assertFalse("Registration must not require an existing image", file.exists())
            file.parentFile.mkdirs(); file.writeBytes(byteArrayOf(1, 2, 3))
            assertEquals(file.canonicalFile, sourceArtworkLocation(root, uri)?.second)
            for (invalid in listOf("file://attacker${file.absolutePath}", "$uri?token=secret", "$uri#fragment",
                java.io.File(root.parentFile, "outside/artwork/${file.name}").toURI().toString(),
                "https://cdn.example/${file.name}", "content://media/${file.name}")) {
                assertNull(sourceArtworkLocation(root, invalid))
            }
            try { ScriptNetworkPolicy(listOf("other.example")).validateUrl(url); fail("Updates must use the current domain grant") }
            catch (error: SourceException) { assertEquals(SourceErrorCode.PLUGIN, error.code) }
        } finally { root.deleteRecursively() }
    }

    @Test fun artworkDescriptorsRetainOnlyBoundedSourceDataAndRedactTheirStringForm() {
        val values = mapOf("url" to "https://cdn.example/cover?token=private-token", "account" to "opaque-account-digest")
        val descriptor = SourceArtworkDescriptor.parse(values)
        assertEquals(values, descriptor.values())
        assertNull(descriptor.sourceVersion)
        assertFalse(descriptor.toString().contains("private-token"))
        val version = "1.2.3+42"
        val current = SourceArtworkDescriptor.parse(values + ("sourceVersion" to version))
        assertEquals(version, current.sourceVersion)
        assertEquals(values + ("sourceVersion" to version), current.values())
        assertEquals(current.values(), SourceArtworkDescriptor(descriptor.url, descriptor.account, version).values())
        val longestProviderVersion = "v".repeat(50) + "+" + Long.MIN_VALUE
        assertEquals(longestProviderVersion, SourceArtworkDescriptor.parse(values + ("sourceVersion" to longestProviderVersion)).sourceVersion)
        assertFalse(current.toString().contains(version))
        for (invalid in listOf(values + ("cookie" to "secret"), values - "account", values + ("url" to "x".repeat(8193)),
            values + ("sourceVersion" to ""), values + ("sourceVersion" to " "), values + ("sourceVersion" to "v".repeat(81)),
            current.values() + ("cookie" to "secret"))) {
            assertThrows(IllegalArgumentException::class.java) { SourceArtworkDescriptor.parse(invalid) }
        }
    }

    @Test fun largeArtworkStreamsWithoutTheScriptJsonLimit() {
        val directory = java.nio.file.Files.createTempDirectory("source-artwork-stream").toFile()
        val policy = ScriptNetworkPolicy(listOf("cdn.example"))
        val url = "https://cdn.example/large-cover.jpg"
        val file = ScriptNetworkPolicy.artworkFile(url, directory)
        // NetEase track 3451609995 has a 19,661,282-byte original cover.
        val bytes = ByteArray(19_661_282) { (it % 251).toByte() }
        try {
            for (length in listOf(bytes.size.toLong(), -1L)) {
                var largestRead = 0L
                var closed = false
                val data = Buffer().write(bytes)
                val source = object : Source {
                    override fun timeout() = Timeout.NONE
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        largestRead = maxOf(largestRead, byteCount)
                        return data.read(sink, byteCount)
                    }
                    override fun close() { closed = true; data.close() }
                }.buffer()
                val body = object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength() = length
                    override fun source() = source
                }
                val response = Response.Builder().request(Request.Builder().url(url).build())
                    .protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body).build()
                response.use {
                    assertEquals(ScriptNetworkPolicy.artworkUri(file), policy.cacheArtwork(it, file) {})
                }
                assertArrayEquals(bytes, file.readBytes())
                assertTrue("Image reads must stay incremental", largestRead in 1..65_536)
                assertTrue(closed)
                assertEquals(listOf(file.name), file.parentFile!!.list()!!.toList())
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun interruptedArtworkKeepsThePreviousFileAndRemovesItsPartialWrite() {
        val directory = java.nio.file.Files.createTempDirectory("source-artwork-interrupted").toFile()
        val policy = ScriptNetworkPolicy(listOf("cdn.example"))
        val url = "https://cdn.example/large-cover.jpg"
        val file = ScriptNetworkPolicy.artworkFile(url, directory)
        val previous = byteArrayOf(1, 2, 3)
        file.parentFile!!.mkdirs()
        try {
            for (cancelled in listOf(false, true)) {
                file.writeBytes(previous)
                var reads = 0
                var checks = 0
                var closed = false
                val data = Buffer().write(ByteArray(1_128_119))
                val source = object : Source {
                    override fun timeout() = Timeout.NONE
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (++reads > 1 && !cancelled) throw IOException("Interrupted artwork")
                        return data.read(sink, byteCount)
                    }
                    override fun close() { closed = true; data.close() }
                }.buffer()
                val body = object : ResponseBody() {
                    override fun contentType(): MediaType? = null
                    override fun contentLength() = -1L
                    override fun source() = source
                }
                val response = Response.Builder().request(Request.Builder().url(url).build())
                    .protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body).build()
                val failure = runCatching {
                    response.use {
                        policy.cacheArtwork(it, file) {
                            if (++checks > 2 && cancelled) throw CancellationException("Source retired")
                        }
                    }
                }.exceptionOrNull()
                if (cancelled) assertTrue(failure is CancellationException) else assertTrue(failure is IOException)
                assertArrayEquals(previous, file.readBytes())
                assertEquals(listOf(file.name), file.parentFile!!.list()!!.toList())
                assertTrue(closed)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun sourceNetworkCancellationStillOwnsTheCallAfterHeadersWhileTheBodyIsReading() = runTest {
        val started = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        val body = object : ResponseBody() {
            private val data = Buffer().writeUtf8("{}")
            private val input = object : Source {
                override fun timeout() = Timeout.NONE
                override fun read(sink: Buffer, byteCount: Long): Long {
                    started.countDown()
                    check(release.await(3, java.util.concurrent.TimeUnit.SECONDS))
                    return data.read(sink, byteCount)
                }
                override fun close() { data.close(); closed.countDown() }
            }.buffer()
            override fun contentType(): MediaType? = null
            override fun contentLength() = -1L
            override fun source() = input
        }
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(body).build()
        }.build()
        val call = client.newCall(Request.Builder().url("https://source.example/fixture").build())
        val policy = ScriptNetworkPolicy(listOf("source.example"))
        val pending = async(kotlinx.coroutines.Dispatchers.IO) {
            policy.exchange(call, {}) { response, _ -> policy.responsePayload(response, "utf8") }
        }
        try {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { assertTrue(started.await(3, java.util.concurrent.TimeUnit.SECONDS)) }
            pending.cancel()
            pending.join()
            assertTrue("Revocation must cancel the socket after its headers were delivered", call.isCanceled())
            release.countDown()
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { assertTrue(closed.await(3, java.util.concurrent.TimeUnit.SECONDS)) }
        } finally {
            release.countDown(); pending.cancel()
            client.dispatcher.executorService.shutdown(); client.connectionPool.evictAll()
        }
    }

    @Test fun wireTransportClosesBodiesAndBoundsKnownAndUnknownLengthResponses() {
        val limit = ScriptNetworkPolicy.MAX_RESPONSE_BYTES
        var closed = false
        fun exchange(bytes: ByteArray, length: Long, failure: IOException? = null, status: Int = 200): Response {
            closed = false
            val body = object : ResponseBody() {
                private val input = Buffer().write(bytes)
                private val stream = object : Source {
                    override fun timeout() = Timeout.NONE
                    override fun read(sink: Buffer, byteCount: Long): Long {
                        if (failure != null) throw failure
                        return input.read(sink, byteCount)
                    }
                    override fun close() { closed = true; input.close() }
                }.buffer()
                override fun contentType(): MediaType? = null
                override fun contentLength() = length
                override fun source() = stream
                override fun close() { closed = true; stream.close() }
            }
            // A terminal application interceptor prevents DNS/network access.
            val client = okhttp3.OkHttpClient.Builder()
                .addInterceptor(NeteaseWireCodec.interceptor(mapOf("mode" to "api")))
                .addInterceptor { chain -> Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(status).message("Fixture").body(body).build() }.build()
            return client.newCall(Request.Builder().url("https://source.example/fixture").post("{}".toRequestBody()).build()).execute()
        }
        for (bytes in listOf(byteArrayOf(), "{\"code\":200}".toByteArray())) {
            exchange(bytes, bytes.size.toLong(), status = 403).use { response ->
                assertEquals(403, response.code)
                assertArrayEquals(bytes, response.body!!.bytes())
            }
            assertTrue("The original streamed response must always close", closed)
        }
        val prefix = "{\"code\":200,\"padding\":\""
        val suffix = "\"}"
        val largeJson = prefix + "x".repeat(limit - prefix.length - suffix.length) + suffix
        val largeBytes = largeJson.toByteArray(Charsets.UTF_8)
        assertTrue(largeBytes.size > 1024 * 1024)
        assertArrayEquals(largeBytes, NeteaseWireCodec.decodeResponseBytes(largeBytes, "eapi"))
        for (length in listOf(-1L, largeBytes.size.toLong())) {
            exchange(largeBytes, length).use { response ->
                val payload = ScriptNetworkPolicy(emptyList()).responsePayload(response, "utf8")
                assertEquals(largeJson, payload["body"].asString)
                assertEquals(200, JsonParser.parseString(payload["body"].asString).asJsonObject["code"].asInt)
            }
            assertTrue("Accepted large responses must close their original body", closed)
        }
        for (length in listOf(-1L, limit + 1L)) {
            try { exchange(ByteArray(limit + 1), length); fail("Expected the response limit") }
            catch (error: SourceException) { assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code) }
            assertTrue("Oversized bodies must close before rejecting the response", closed)
        }
        val failure = IOException("Synthetic body failure")
        try { exchange(byteArrayOf(), -1, failure); fail("Expected the original read failure") }
        catch (error: IOException) { assertSame(failure, error) }
        assertTrue("Failed reads must also close the original body", closed)
    }

    @Test fun wireCodecsPreserveSourceOwnedRequestDataAndMatchIndependentCryptoVectors() {
        val payload = """{"id":"42","header":{},"e_r":false}"""
        val request = Request.Builder().url("https://source.example/unrelated/path?source=fixture")
            .header("Cookie", "source-owned-session").header("User-Agent", "Source fixture")
            .post(payload.toRequestBody()).build()
        val eapi = NeteaseWireCodec.encodeRequest(request, mapOf("mode" to "eapi",
            "signingPath" to "/arbitrary/signing/path", "formFields" to """{"proof":"source-owned-proof"}"""))
        assertEquals(request.url, eapi.url)
        assertEquals("source-owned-session", eapi.header("Cookie"))
        assertEquals("Source fixture", eapi.header("User-Agent"))
        assertNull(eapi.header("X-Music-U"))
        assertNull(eapi.header("X-Real-IP"))
        val eapiForm = eapi.body as FormBody
        assertEquals("1b0d7853ce1121d858dec5e64d415d3e183dbd1f7d9dfc1c38578844a18a3443e0a2bf6edef312e67a3fe8d346b4c25059386fcc1f294cdfac9d5a862f20016dffbc6c60beec14874768be51267fb8aae4d5a752f76d80c97fe89a084a0aa50296bcd8e55f14b7a302e2ff984f935db8459027e5c2e362466457579c44a0b17c", eapiForm.value(0))
        assertEquals("proof", eapiForm.name(1))
        assertEquals("source-owned-proof", eapiForm.value(1))
        val weapi = NeteaseWireCodec.encodeRequest(request, mapOf("mode" to "weapi", "weapiKey" to "0123456789abcdef")).body as FormBody
        assertEquals("NCzEpdBW+9y5ivnuOSBe6W/NFq6NXUcxmHjcLjVldx96PAB/dCMbVdWATl2Q1GMurXWwRDgQ9Tp0Ec7GBrVC0zejcvw9srzD6POn5+RYohY=", weapi.value(0))
        assertEquals("35701388baf89fed412e11269b9c76625d095ecaf17f03fa018abe19ea2d38b949debf242ee39a71ca1f6cda71b1b86a45aa909ee27f7e78e267d34e732f0de948206c3340a788d0003372183e2f753c1f78b66ac23d134ac1fc9b993156520ea826b8aa89a962d4491b4b8d7e08738e1da9b07aa39bf4a7ef0b1c210728cd52", weapi.value(1))
        val api = NeteaseWireCodec.encodeRequest(request, mapOf("mode" to "api"))
        assertEquals(request.url, api.url)
        assertEquals(listOf("42", "{}", "false"), (api.body as FormBody).let { form -> (0 until form.size).map(form::value) })

        val query = request.newBuilder().get().build()
        assertSame(query, NeteaseWireCodec.encodeRequest(query, mapOf("mode" to "api")))
        for (arguments in listOf(mapOf("mode" to "eapi", "signingPath" to "/path"),
            mapOf("mode" to "api", "formFields" to """{"extra":"value"}"""))) {
            try { NeteaseWireCodec.encodeRequest(query, arguments); fail("Expected GET with codec fields to be rejected") }
            catch (error: SourceException) { assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code) }
        }
    }

    @Test fun wireDecodeBoundsEncryptedAndCompressedResponsesWithoutServiceKnowledge() {
        fun bytes(hex: String) = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val plain = """{"code":200,"message":"雪"}""".toByteArray()
        val encrypted = bytes("4dc12a14eca8f30f33123e619c7b9c896947855aec4bbd3c709b194a0191abd6")
        assertArrayEquals(plain, NeteaseWireCodec.decodeResponseBytes(encrypted, "eapi"))
        assertArrayEquals(plain, NeteaseWireCodec.decodeResponseBytes(plain, "eapi"))
        assertArrayEquals(plain, NeteaseWireCodec.decodeResponseBytes(bytes("3727608801dc00f6f0bcd388f24799d10d9c3ecfd24566aaf091083aa767e93105bd45f8ba4ec8d5805388e03e31eaf8"), "eapi"))
        val malformed = "invalid encrypted response".toByteArray()
        assertArrayEquals(malformed, NeteaseWireCodec.decodeResponseBytes(malformed, "eapi"))
        try {
            NeteaseWireCodec.decodeResponseBytes(bytes("fba5b125f70d46b164ed584a21ec3e7af7176b4ac933f1b36f5cbd8fc6278d8b8906943155b096aab0b9b60d1ec86980"), "eapi", limit = 1024)
            fail("An inflated response must remain bounded")
        } catch (error: SourceException) {
            assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code)
            assertTrue(error is SourceResponseSizeException)
        }
        val request = Request.Builder().url("https://source.example/").post("{}".toRequestBody()).build()
        for (arguments in listOf(mapOf("mode" to "eapi"), mapOf("mode" to "weapi"),
            mapOf("mode" to "eapi", "signingPath" to "/path?query=forbidden"),
            mapOf("mode" to "api", "sessionType" to "mobile"),
            mapOf("mode" to "api", "formFields" to """{"params":"override"}"""))) {
            try { NeteaseWireCodec.encodeRequest(request, arguments); fail("Expected invalid explicit codec arguments") }
            catch (error: SourceException) { assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code) }
        }
    }

    private val minimal = """{"id":"example.source","name":"Example","author":"Author","version":"1",
        "apiVersion":1,"capabilities":["catalog.search","playback.resolve"]}"""

    @Test fun migratedSessionKeepsTheCurrentAccountAcrossConfigurationChanges() {
        val source = BundledSourceProvisioner
        val config = mapOf("deviceId" to "old-device")
        val changed = mapOf("deviceId" to "new-device")
        val oldConfig = config + mapOf("cookie" to "MUSIC_U=before; MUSIC_A=old", "csrf" to "old-csrf",
            "refreshToken" to "old-refresh", "sessionType" to "mobile")
        val device = mapOf("deviceRegisteredModel" to "test")
        val unbound = source.migrateStoredSession(oldConfig, device)
        assertEquals(oldConfig["cookie"], unbound["cookie"])
        assertEquals("mobile", unbound["sessionType"])
        assertFalse("credentialOwner" in unbound)
        for (token in listOf("before", "after")) {
            val mixed = device + mapOf("cookie" to "MUSIC_U=$token; MUSIC_A=old; __csrf=old", "musicA" to "old",
                "csrf" to "old", "refreshToken" to "old-refresh", "userId" to "9", "credentialAccountId" to "9",
                "ncblSessions" to "stale history", "pending:login" to "stale login")
            val recovered = source.migrateStoredSession(oldConfig, mixed)
            assertEquals(mixed["cookie"], recovered["cookie"])
            assertFalse("credentialOwner" in recovered)
            assertEquals("retired", source.migrateStoredSession(oldConfig, mixed + ("credentialOwner" to "retired"))["credentialOwner"])
            if (token != "before") assertEquals(mixed, recovered)
        }

        val verified = device + mapOf("cookie" to "MUSIC_U=after; MUSIC_A=current", "credentialOwner" to "after",
            "credentialAccountId" to "11", "refreshToken" to "current-refresh", "sessionType" to "mobile")
        assertEquals(verified, source.migrateStoredSession(oldConfig, verified))
        assertEquals(verified, source.configuredSession(config, verified, changed))
        assertTrue(source.webCredentialsChanged(emptyMap(), verified))
        assertFalse(source.webCredentialsChanged(verified, verified))
        assertTrue(source.webCredentialsChanged(verified, verified + ("credentialAccountId" to "12")))
        val header = "MUSIC_A=manual-anonymous; MUSIC_U=manual==; __csrf=manual-csrf"
        val manual = source.configuredSession(config, verified, changed + ("cookie" to header))
        assertEquals(mapOf("cookie" to header, "credentialOwner" to "manual=="), manual)
        assertEquals(manual, source.migrateStoredSession(oldConfig, manual))
        assertEquals(manual, source.configuredSession(config, manual, changed))

        val signedOut = source.configuredSession(config, manual, changed + ("cookie" to ""))
        assertEquals(mapOf("cookie" to ""), signedOut)
        assertEquals(signedOut, source.migrateStoredSession(oldConfig, signedOut))
        assertEquals(signedOut, source.configuredSession(config, signedOut, changed))
    }

    @Test fun cloudLyricsUseOnlyTheVerifiedAccountToken() {
        val verified = mapOf("cookie" to "MUSIC_A=guest; MUSIC_U=token==; __csrf=csrf", "credentialOwner" to "token==",
            "credentialAccountId" to "7", "userId" to "old")
        val source = BundledSourceProvisioner
        assertEquals("token==", source.verifiedAccountToken(verified, "7"))
        assertEquals("token==", source.verifiedAccountToken(verified + ("cookie" to "token=="), "7"))
        assertNull(source.verifiedAccountToken(verified, "old"))
        assertNull(source.verifiedAccountToken(verified - "credentialAccountId", "7"))
        assertNull(source.verifiedAccountToken(verified + ("credentialOwner" to ""), "7"))
        assertNull(source.verifiedAccountToken(verified + ("cookie" to "MUSIC_U=new"), "7"))
        assertFalse(source.verifiedAccountChanged(verified - "credentialAccountId", verified))
        assertFalse(source.verifiedAccountChanged(verified, verified))
        assertTrue(source.verifiedAccountChanged(verified, verified + ("credentialAccountId" to "8")))
        assertTrue(source.verifiedAccountChanged(verified, verified - "credentialAccountId"))
    }

    @Test fun restoredBundledWebAccountKeepsItsRevisionOnFirstVerification() {
        val manifest = PluginManifest.parse(minimal).copy(sessionKeys = setOf("cookie", "sessionType"),
            sessionCookieNames = mapOf("cookie" to setOf("MUSIC_U")))
        val legacy = mapOf("cookie" to "fixture==")
        val verified = mapOf("cookie" to "MUSIC_U=fixture==", "credentialOwner" to "fixture==",
            "credentialAccountId" to "7", "sessionType" to "Web")
        fun revision(storage: Map<String, String>, bundled: Boolean = true) =
            manifest.sessionFingerprint(storage, emptyMap(), "0.1.22", bundled)
        assertNotNull(revision(legacy))
        assertEquals(revision(legacy), revision(verified))
        assertEquals(revision(verified), revision(verified + ("sessionType" to "web")))
        assertEquals(revision(verified + ("sessionType" to "mobile")), revision(verified + ("sessionType" to "Mobile")))
        assertNotEquals(revision(verified), revision(verified + ("sessionType" to "mobile")))
        assertNotEquals(revision(verified), revision(verified + ("cookie" to "MUSIC_U=other")))
        assertNotEquals(revision(legacy, false), revision(verified, false))
    }

    @Test fun privateLyricRequestsNeverFollowRedirects() = runTest {
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        val requests = java.util.concurrent.ConcurrentLinkedQueue<Pair<String, String?>>()
        server.createContext("/") { exchange ->
            requests.add(exchange.requestURI.path to exchange.requestHeaders.getFirst("Cookie"))
            exchange.responseHeaders.add("Location", "/redirected")
            exchange.sendResponseHeaders(if (exchange.requestURI.path == "/redirected") 204 else 302, -1)
            exchange.close()
        }
        server.start()
        val client = okhttp3.OkHttpClient.Builder().addInterceptor { chain ->
            chain.proceed(chain.request().newBuilder().url("http://127.0.0.1:${server.address.port}/lyric").build())
        }.build()
        try {
            val policy = ScriptNetworkPolicy(listOf("interface.music.163.com"))
            ScriptNetworkPolicy::class.java.getDeclaredField("client").apply { isAccessible = true }.set(policy, client)
            assertNull(NeteaseCloudLyricClient(policy).fetch("1", "7", "fixture") {})
            assertEquals(listOf("/lyric" to "MUSIC_U=fixture"), requests.toList())
        } finally {
            server.stop(0)
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    @Test fun trustedBundleMigrationPreservesLegacyMobileIdentityAndFallbackPosition() {
        val values = androidx.datastore.preferences.core.mutablePreferencesOf(
            com.ljyh.mei.constants.CookieKey to "fixture-token==",
            com.ljyh.mei.constants.NeteaseMusicAKey to "fixture-anonymous",
            com.ljyh.mei.constants.NeteaseCsrfKey to "fixture-csrf",
            com.ljyh.mei.constants.NeteaseUrsAppIdKey to "fixture-urs",
            com.ljyh.mei.constants.NeteaseRefreshTokenKey to "fixture-refresh",
            com.ljyh.mei.constants.DeviceIdKey to "fixture-device",
            com.ljyh.mei.constants.UserIdKey to "1234",
        )
        val source = BundledSourceProvisioner
        val inferred = source.legacyStorage(values)
        assertEquals("mobile", inferred["sessionType"])
        assertFalse("credentialOwner" in inferred)
        values[com.ljyh.mei.constants.NeteaseSessionTypeKey] = "Mobile"
        val migrated = source.legacyStorage(values)
        assertEquals("fixture-token==", migrated["credentialOwner"])
        assertEquals("fixture-refresh", migrated["refreshToken"])
        assertEquals("MUSIC_U=fixture-token==; MUSIC_A=fixture-anonymous; __csrf=fixture-csrf", migrated["cookie"])
        assertEquals(mapOf("deviceId" to "fixture-device"), source.legacyConfiguration(values))
        assertEquals("1234", migrated["userId"])
        values[com.ljyh.mei.constants.NeteaseSessionTypeKey] = "Web"
        assertFalse("credentialOwner" in source.legacyStorage(values))
        values[com.ljyh.mei.constants.NeteaseSessionTypeKey] = "Mobile"
        values.remove(com.ljyh.mei.constants.CookieKey)
        assertFalse("credentialOwner" in source.legacyStorage(values))
        assertEquals(listOf("qq", "script:org.meilox.source.netease:default", "local", "missing"),
            BundledSourceProvisioner.legacyOrder(listOf("qq", "netease", "local", "missing")))
        val asset = java.io.File("src/main/assets/music-sources/netease.meisource").readBytes()
        assertTrue(BundledSourceProvisioner.matches(asset))
        asset[asset.lastIndex] = (asset.last().toInt() xor 1).toByte()
        assertFalse(BundledSourceProvisioner.matches(asset))
    }

    @Test fun bundledUpdatesOnlyOwnUnmodifiedPackagesAndNeverRemovedOrExternalSources() {
        val directory = java.nio.file.Files.createTempDirectory("source-provenance").toFile()
        try {
            listOf("manifest.json", "index.js", "LICENSE", "NOTICE").forEach { java.io.File(directory, it).writeText(it) }
            val fingerprint = BundledSourceProvisioner.contentFingerprint(directory)
            val provenance = "${"a".repeat(64)}:$fingerprint"
            assertTrue(BundledSourceProvisioner.ownsBundledInstallation(directory, provenance))
            java.io.File(directory, "state.json").writeText("{\"enabled\":false}")
            assertTrue(BundledSourceProvisioner.ownsBundledInstallation(directory, provenance))
            assertFalse(BundledSourceProvisioner.ownsBundledInstallation(directory, "removed"))
            assertFalse(BundledSourceProvisioner.ownsBundledInstallation(directory, "external"))
            java.io.File(directory, "index.js").appendText("updated separately")
            assertFalse(BundledSourceProvisioner.ownsBundledInstallation(directory, provenance))
        } finally { directory.deleteRecursively() }
    }

    @Test fun bundledSessionUsesStoredTypeAndHonorsExplicitLogout() {
        val configuration = mapOf("cookie" to "MUSIC_U=fixture==; __csrf=fixture", "sessionType" to "web")
        fun kind(storage: Map<String, String>) = BundledSourceProvisioner.sessionState(configuration, storage).kind
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.Web, kind(emptyMap()))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.Mobile, kind(mapOf("sessionType" to "Mobile")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.None, kind(mapOf("cookie" to "")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.None, kind(mapOf("cookie" to "MUSIC_A=fixture")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.None, kind(mapOf("cookie" to "URS_APPID=fixture")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.None, kind(mapOf("cookie" to "unknown=fixture")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.Web, kind(mapOf("cookie" to "padded==")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.Web,
            kind(mapOf("cookie" to "token=with-padding==", "credentialOwner" to "token=with-padding==")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.None, kind(mapOf("cookie" to "unknown=fixture", "credentialOwner" to "")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.None, kind(mapOf("cookie" to "MUSIC_U=\nfixture")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.None, kind(mapOf("cookie" to "   ")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.None, kind(mapOf("cookie" to ";junk")))
        assertEquals(com.ljyh.mei.source.shared.OnlineSessionKind.Web, kind(mapOf("cookie" to "legacy-bare-token==")))
    }

    @Test fun interruptedBundledSwapsRecoverProvenanceWithoutOverwritingExternalPackages() {
        val root = java.nio.file.Files.createTempDirectory("source-transaction").toFile()
        try {
            val destination = java.io.File(root, BundledSourceProvisioner.NETEASE_ID).apply { mkdirs() }
            listOf("manifest.json", "index.js", "LICENSE", "NOTICE").forEach { java.io.File(destination, it).writeText(it) }
            val next = "${"a".repeat(64)}:${BundledSourceProvisioner.contentFingerprint(destination)}"
            val marker = java.io.File(root, ".netease-default-v1")
            val journal = java.io.File(root, ".netease-bundle-transaction")
            val backup = java.io.File(root, ".netease-bundle-backup")
            for (previous in listOf("absent", "b".repeat(64))) {
                if (previous == "absent") marker.delete() else marker.writeText(previous)
                backup.mkdirs()
                journal.writeText("$previous\n$next")
                BundledSourceProvisioner.recover(root)
                assertEquals(next, marker.readText())
                assertFalse(backup.exists())
                assertFalse(journal.exists())
            }
            marker.writeText("external")
            journal.writeText("${"b".repeat(64)}\n$next")
            BundledSourceProvisioner.recover(root)
            assertEquals("external", marker.readText())
            assertTrue(destination.isDirectory)
        } finally { root.deleteRecursively() }
    }

    @Test
    fun manifestsKeepStableIdentityAndExplicitCapabilities() {
        val manifest = PluginManifest.parse(minimal)
        assertEquals("example.source", manifest.providerId)
        assertEquals("index.js", manifest.entry)
        assertTrue(manifest.permissions.network.isEmpty())
        assertFalse(manifest.permissions.storage)
        assertTrue(manifest.supported)
        assertTrue(PluginManifest.parse(minimal.replace("\"apiVersion\":1", "\"apiVersion\":2")).supported)
        assertFalse(PluginManifest.parse(minimal.replace("\"apiVersion\":1", "\"apiVersion\":3")).supported)
        rejects { PluginManifest.parse(minimal.dropLast(1) + ",\"compatibilityUpdateId\":\"compat.lx.${"a".repeat(40)}\"}") }
    }

    @Test fun batchCatalogIsAnOptionalV2SupplementToSingleTrackLookup() {
        val single = minimal.replace("\"catalog.search\"", "\"catalog.track\"")
        val batch = single.replace("\"apiVersion\":1", "\"apiVersion\":2")
            .replace("\"catalog.track\"", "\"catalog.track\",\"catalog.tracks\"")
        assertFalse("catalog.tracks" in PluginManifest.parse(single).capabilities)
        val manifest = PluginManifest.parse(batch)
        assertTrue("catalog.tracks" in manifest.capabilities)
        assertTrue(SourceCapability.TRACK in manifest.sourceCapabilities)
        rejects { PluginManifest.parse(batch.replace("\"apiVersion\":2", "\"apiVersion\":1")) }
        rejects { PluginManifest.parse(batch.replace("\"catalog.track\",", "")) }
    }

    @Test fun sharedFeaturesAndNativeCodecsRequireExplicitIndependentPermissions() {
        val value = """{"id":"example.source","name":"Example","author":"Author","version":"2","apiVersion":2,
            "capabilities":["feature.invoke","playback.qualities"],"features":{"messages":["conversations","send"]},
            "featureRoutes":["private_messages"],"permissions":{"nativeSdks":["netease.transport"]}}"""
        val manifest = PluginManifest.parse(value)
        assertEquals(setOf("conversations", "send"), manifest.features["messages"])
        assertEquals(setOf("netease.transport"), manifest.permissions.nativeSdks)
        assertTrue(manifest.permissions.network.isEmpty())
        rejects { PluginManifest.parse(value.replace("netease.transport", "android.reflect")) }
        rejects { PluginManifest.parse(value.replace("\"feature.invoke\",", "")) }
        rejects { PluginManifest.parse(value.replace("\"apiVersion\":2", "\"apiVersion\":1")) }
        rejects { PluginManifest.parse(value.replace("conversations", "../invoke")) }
        rejects { PluginManifest.parse(value.replace("\"id\":\"example.source\"", "\"id\":\"example.source\",\"providerId\":\"netease\"")) }
    }

    @Test fun responseCookiesPreserveEveryHeaderWithoutASharedJar() {
        val response = response(byteArrayOf()).newBuilder()
            .addHeader("Set-Cookie", "first=one; HttpOnly")
            .addHeader("Set-Cookie", "second=two; Secure").build()
        response.use {
            val payload = ScriptNetworkPolicy(emptyList()).responsePayload(it, "utf8")
            assertEquals(listOf("first=one; HttpOnly", "second=two; Secure"), payload.getAsJsonArray("setCookies").map { value -> value.asString })
        }
    }

    @Test fun apiTwoCapabilitiesRemainOptionalAndCannotExpandAnApiOneManifest() {
        val expanded = """{"id":"example.source","name":"Example","author":"Author","version":"2","apiVersion":2,
            "capabilities":["catalog.search","feed.home","playlist.get","library.createdPlaylists","collection.saved"],
            "searchTypes":["track","playlist"],"collectionTypes":["playlist"]}"""
        val manifest = PluginManifest.parse(expanded)
        assertTrue(manifest.supported)
        assertEquals(setOf("track", "playlist"), manifest.searchTypes)
        assertTrue(SourceCapability.FEED in manifest.sourceCapabilities)
        assertFalse(SourceCapability.PLAYLIST_EDIT in manifest.sourceCapabilities)
        rejects { PluginManifest.parse(expanded.replace("\"apiVersion\":2", "\"apiVersion\":1")) }
        rejects { PluginManifest.parse(expanded.replace("\"collectionTypes\":[\"playlist\"]", "\"collectionTypes\":[\"track\"]")) }
        rejects { PluginManifest.parse(expanded.replace("\"collectionTypes\":[\"playlist\"]", "\"collectionTypes\":[]")) }
    }

    @Test fun apiTwoCatalogParsingPreservesTypedRefsAndRoutesAllArtworkThroughTheHost() = runTest {
        val checked = mutableListOf<String>()
        val parser = ScriptContentParser("example.source", 2, setOf(PlaylistEditAction.UPDATE)) { checked += it; "checked:$it" }
        val track = parser.track(json("""{"trackId":"曲目:42/one","title":"Song","durationMs":180000,
            "artists":[{"name":"Artist","artistId":"artist/mid"}],"album":{"title":"Album","albumId":"album:mid"},
            "artworkUrl":"https://images.example/cover","providerId":"netease"}"""))
        assertEquals(TrackRef("example.source", "曲目:42/one"), track.ref)
        assertEquals(ArtistRef("example.source", "artist/mid"), track.artists.single().ref)
        assertEquals(AlbumRef("example.source", "album:mid"), track.album.ref)
        assertEquals("checked:https://images.example/cover", track.artworkUrl)
        assertEquals(listOf("https://images.example/cover"), checked)
        val playlist = parser.playlist(json("""{"playlistId":"chart:26","title":"Chart","trackCount":100,"editableActions":["update"]}"""))
        assertEquals(PlaylistRef("example.source", "chart:26"), playlist.ref)
        assertFalse(playlist.supportsComments)
        assertTrue(parser.playlist(json("""{"playlistId":"p","title":"P","supportsComments":true}""")).supportsComments)
        assertTrue(parser.album(json("""{"albumId":"a","title":"A","supportsComments":true}""")).supportsComments)
        assertEquals(setOf(PlaylistEditAction.UPDATE), playlist.editableActions)
        assertNull(playlist.playCount)
        assertNull(playlist.subtitle)
        assertEquals("Recommended for you", parser.playlist(json("""{"playlistId":"p","title":"P","subtitle":"Recommended for you"}""")).subtitle)
        assertNull(parser.playlist(json("""{"playlistId":"p","title":"P","playCount":null}""")).playCount)
        for (count in listOf(0L, 4_500_000_000L)) {
            assertEquals(count, parser.playlist(json("""{"playlistId":"p","title":"P","playCount":$count}""")).playCount)
        }
        val feed = parser.feed(json("""{"sections":[{"id":"charts","title":"Charts","layout":"playlists",
            "items":[{"type":"playlist","playlist":{"playlistId":"chart:26","title":"Chart"}}]}],
            "categories":[{"id":"all","title":"All"}]}"""))
        assertEquals(playlist.ref, feed.sections.single().items.single().ref)
        val page = parser.page(json("""{"items":[{"trackId":"42","title":"Song"}],"hasMore":true,"nextCursor":"page:2"}"""), PageRequest(limit = 1), parser::track)
        assertEquals("page:2", page.nextCursor)
        assertEquals(TrackRef("example.source", "42"), page.items.single().ref)
    }

    @Test fun untrustedCatalogPagesRejectWrongKindsCountsCursorsAndMutationClaims() = runTest {
        val parser = ScriptContentParser("example.source", 2, emptySet()) { it }
        suspend fun rejected(block: suspend () -> Unit) {
            try { block(); fail("Expected invalid source content") } catch (error: SourceException) {
                assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code)
            }
        }
        rejected { parser.track(json("""{"trackId":"42","title":"Song","durationMs":1.5}""")) }
        rejected { parser.track(json("""{"trackId":42,"title":"Song"}""")) }
        rejected { parser.playlist(json("""{"playlistId":"p","title":"P","editableActions":["delete"]}""")) }
        for (count in listOf("-1", "1.5", "\"1\"", "true", "9223372036854775808")) {
            rejected { parser.playlist(json("""{"playlistId":"p","title":"P","playCount":$count}""")) }
        }
        rejected { parser.item(json("""{"type":"playlist","playlist":{"playlistId":"p","title":"P"}}"""), ContentType.TRACK) }
        rejected { parser.page(json("""{"items":[],"hasMore":true}"""), PageRequest(), parser::track) }
        rejected { parser.page(json("""{"items":[{"trackId":"t","title":"T"}],"hasMore":true,"nextCursor":"same"}"""), PageRequest(cursor = "same"), parser::track) }
        rejected { parser.page(json("""{"items":[{},{}]}"""), PageRequest(limit = 1), parser::track) }
        rejected { parser.boolean(com.google.gson.JsonPrimitive("true")) }
        rejected { parser.feed(json("""{"sections":[{"id":"one","title":"One","layout":"tracks","items":[]},
            {"id":"one","title":"Again","layout":"tracks","items":[]}]}""")) }
    }

    @Test fun feedActionsKeepOpaqueIdsAndRequireOwnedDeclaredCapabilities() = runTest {
        val parser = ScriptContentParser("example.source", 2, emptySet(),
            mapOf("discovery" to setOf("homePlayback", "personalRadio")), setOf("everyday")) { "checked:$it" }
        val feed = parser.feed(json("""{"sections":[{"id":"hero","title":"","layout":"HERO","items":[],"cards":[
            {"id":"daily","title":"Daily","artworkUrl":"https://images.example/daily","iconUrl":"https://images.example/icon","target":{"kind":"route","route":"everyday","parameters":{"category":"daily/新"}}},
            {"id":"queue","title":"Queue","target":{"kind":"queue","feature":"discovery","action":"homePlayback","parameters":{"episodeId":"episode:9223372036854775806"}}},
            {"id":"radio","title":"Radio","target":{"kind":"radio","seedIds":["track:mid/新"],"similar":true}},
            {"id":"playlist","title":"List","target":{"kind":"content","contentRef":{"type":"playlist","contentId":"chart:26"}}}
        ]}]}"""))
        val cards = feed.sections.single().cards
        assertEquals(listOf("daily", "queue", "radio", "playlist"), cards.map { it.id })
        assertEquals("checked:https://images.example/daily", cards[0].artworkUrl)
        assertEquals("checked:https://images.example/icon", cards[0].iconUrl)
        assertEquals(mapOf("category" to "daily/新"), (cards[0].target as SourceFeedTarget.Route).parameters)
        assertEquals("episode:9223372036854775806", (cards[1].target as SourceFeedTarget.Queue).parameters.get("episodeId").asString)
        assertEquals(listOf("track:mid/新"), (cards[2].target as SourceFeedTarget.Radio).seedIds)
        assertEquals(PlaylistRef("example.source", "chart:26"), (cards[3].target as SourceFeedTarget.Content).ref)
        suspend fun rejected(target: String, layout: String = "HERO") {
            try {
                parser.feed(json("""{"sections":[{"id":"hero","title":"","layout":"$layout","items":[],"cards":[{"id":"one","title":"One","target":$target}]}]}"""))
                fail("Expected invalid feed action")
            } catch (error: SourceException) { assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code) }
        }
        rejected("""{"kind":"content","contentRef":{"providerId":"other","type":"track","contentId":"42"}}""")
        rejected("""{"kind":"route","route":"account/security","parameters":{}}""")
        rejected("""{"kind":"route","route":"everyday","parameters":{"providerId":"other"}}""")
        rejected("""{"kind":"queue","feature":"discovery","action":"arbitraryHttp","parameters":{}}""")
        rejected("""{"kind":"radio","seedIds":[],"similar":true}""")
        rejected("""{"kind":"radio","seedIds":[42]}""")
        rejected("""{"kind":"radio","seedIds":["42"]}""", "TRACKS")
    }

    @Test fun squareFeedCardsPreserveOriginalCaptionsAndRejectUntrustedPresentation() = runTest {
        val parser = ScriptContentParser("example.source", 2, emptySet(), emptyMap(), setOf("everyday")) { "checked:$it" }
        fun section(card: String, layout: String = "PLAYLISTS") = json("""{"sections":[{
            "id":"recommendations","title":"Cards","layout":"$layout","items":[],"cards":[$card]}]}""")
        val card = """{"id":"radar","title":"","subtitle":"Original playlist title",
            "artworkUrl":"https://images.example/processed","coverCaptions":["First caption","Second caption"],
            "detail":"12.3万","titleMaxLines":1,
            "target":{"kind":"content","contentRef":{"type":"playlist","contentId":"playlist/opaque:26"}}}"""
        val parsed = parser.feed(section(card)).sections.single().cards.single()
        assertEquals("", parsed.title)
        assertEquals("Original playlist title", parsed.subtitle)
        assertEquals(listOf("First caption", "Second caption"), parsed.coverCaptions)
        assertEquals("12.3万", parsed.detail)
        assertEquals(1, parsed.titleMaxLines)
        assertEquals("checked:https://images.example/processed", parsed.artworkUrl)
        assertEquals(PlaylistRef("example.source", "playlist/opaque:26"), (parsed.target as SourceFeedTarget.Content).ref)
        val defaults = parser.feed(section("""{"id":"plain","title":"Plain",
            "target":{"kind":"content","contentRef":{"type":"playlist","contentId":"26"}}}""")).sections.single().cards.single()
        assertEquals(emptyList<String>(), defaults.coverCaptions)
        assertNull(defaults.detail)
        assertEquals(2, defaults.titleMaxLines)
        suspend fun rejected(value: String, layout: String = "PLAYLISTS") {
            try { parser.feed(section(value, layout)); fail("Expected invalid square-card presentation") }
            catch (error: SourceException) { assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code) }
        }
        for (value in listOf("0", "3", "1.5", "\"1\"")) rejected(card.replace("\"titleMaxLines\":1", "\"titleMaxLines\":$value"))
        rejected(card.replace("[\"First caption\",\"Second caption\"]", "[42]"))
        rejected(card.replace("\"detail\":\"12.3万\"", "\"detail\":123"))
        rejected(card, "ALBUMS")
        rejected("""{"id":"route","title":"Route","target":{"kind":"route","route":"everyday"}}""")
    }

    @Test fun unavailableArtworkPreservesCatalogButPermissionErrorsAndCancellationStillStopIt() = runTest {
        val value = json("""{"trackId":"42","title":"Song","artworkUrl":"https://images.example/missing"}""")
        for (code in listOf(SourceErrorCode.NOT_FOUND, SourceErrorCode.NETWORK, SourceErrorCode.TIMEOUT)) {
            val parser = ScriptContentParser("example.source", 2, emptySet()) { throw SourceException(code) }
            assertEquals("", parser.track(value).artworkUrl)
        }
        val denied = ScriptContentParser("example.source", 2, emptySet()) { throw SourceException(SourceErrorCode.PLUGIN) }
        try { denied.track(value); fail("Expected a permission failure") }
        catch (error: SourceException) { assertEquals(SourceErrorCode.PLUGIN, error.code) }
        val cancelled = ScriptContentParser("example.source", 2, emptySet()) { throw CancellationException() }
        try { cancelled.track(value); fail("Expected cancellation") } catch (_: CancellationException) { }
    }

    @Test fun accountSessionRevisionsAreIsolatedAndNeverRetainThePluginSecret() = runTest {
        val parser = ScriptContentParser("example.source", 2, emptySet()) { it }
        val value = json("""{"accountId":"account:one","displayName":"User","sessionRevision":"plugin-owned-secret"}""")
        val instance = ProviderInstanceId("script:example.source:default")
        val first = parser.account(value, instance, "2+1")
        val next = parser.account(value, instance, "2+2")
        assertEquals(instance, first.ref.instanceId)
        assertEquals(ProviderAccountId("account:one"), first.ref.accountId)
        assertEquals(64, first.sessionRevision.length)
        assertFalse(first.sessionRevision.contains("plugin-owned-secret"))
        assertNotEquals(first.sessionRevision, next.sessionRevision)
    }

    @Test fun membershipIsOptionalAndItsIconUsesSourceArtworkResolution() = runTest {
        val parser = ScriptContentParser("example.source", 2, emptySet()) { "checked:$it" }
        val instance = ProviderInstanceId("script:example.source:default")
        val value = json("""{"accountId":"one","displayName":"User"}""")
        val plain = parser.account(value, instance, "1")
        assertNull(plain.membership)
        value.add("membership", json("""{"label":"VIP","iconUrl":"https://images.example/vip.png"}"""))
        val member = parser.account(value, instance, "1")
        assertEquals("VIP", member.membership?.label)
        assertEquals("checked:https://images.example/vip.png", member.membership?.iconUrl)
        assertEquals(plain.sessionRevision, member.sessionRevision)
        value.add("membership", json("""{"label":" ","iconUrl":"https://images.example/vip.png"}"""))
        assertNull(parser.account(value, instance, "1").membership)
    }

    private fun json(value: String) = JsonParser.parseString(value).asJsonObject

    @Test
    fun manifestsRejectReservedIdentityAndUnknownPrivileges() {
        fun withHosts(count: Int) = minimal.dropLast(1) + ",\"permissions\":{\"network\":[" +
            (1..count).joinToString(",") { "\"cdn$it.example.com\"" } + "]}}"
        assertEquals(32, PluginManifest.parse(withHosts(32)).permissions.network.size)
        rejects { PluginManifest.parse(withHosts(33)) }
        listOf(
            minimal.replace("\"example.source\"", "\"netease\""),
            minimal.replace("\"example.source\"", "\"local\""),
            minimal.replace("\"catalog.search\"", "\"android.exec\""),
            minimal.replace("\"apiVersion\":1", "\"apiVersion\":1,\"entry\":\"../index.js\""),
            minimal.dropLast(1) + ",\"permissions\":{\"network\":[\"api.*.example.com\"]}}",
        ).forEach { json -> rejects { PluginManifest.parse(json) } }
    }

    @Test
    fun networkingRequiresExactDeclaredHttpsHostAndSafeHeaders() {
        val policy = ScriptNetworkPolicy(listOf("api.example.com"))
        assertEquals("api.example.com", policy.validateUrl("https://api.example.com/path").host)
        listOf(
            "http://api.example.com/path", "https://evil.example.com/", "https://api.example.com.evil.com/",
            "https://api.example.com:8443/", "https://user:secret@api.example.com/", "https://127.0.0.1/",
            "https://api.example.com/path#fragment",
        ).forEach { value -> rejects { policy.validateUrl(value) } }
        rejects { policy.validateHeaders(mapOf("Host" to "localhost")) }
        rejects { policy.validateHeaders(mapOf("Authorization" to "Bearer abc\r\nInjected: yes")) }
        rejects { policy.validateHeaders(mapOf("X-Audio" to "control\u007f")) }
        rejects { policy.validateHeaders(mapOf("X-Audio" to "non-ASCII \u00e9")) }
        policy.validateHeaders(mapOf("Authorization" to "Bearer plugin-owned-secret"))
        policy.validateHeaders(mapOf("X-Audio" to "value\tvalue"))
        assertTrue(policy.client.followRedirects)
        assertTrue(policy.client.followSslRedirects)
    }

    @Test
    fun wildcardNetworkGrantsCoverOnlyConcreteSubdomainsOfRegistrableDomains() {
        val manifest = PluginManifest.parse(minimal.dropLast(1) +
            ",\"permissions\":{\"network\":[\"*.music.126.net\"]}}")
        val policy = ScriptNetworkPolicy(manifest.permissions.network)
        listOf("m803.music.126.net", "p100.music.126.net", "edge.m803.music.126.net").forEach { host ->
            assertEquals(host, policy.validateUrl("https://$host/audio.flac").host)
        }
        listOf("music.126.net", "badmusic.126.net", "m803.music.126.net.evil.com", "evil.126.net",
            "*.music.126.net", "127.0.0.1").forEach { host ->
            rejects { policy.validateUrl("https://$host/audio.flac") }
        }
        listOf("*", "*.com", "*.co.uk", "*.github.io", "api.*.126.net", "*music.126.net", "*.*.126.net",
            "*.127.0.0.1", "*.localhost", "*.home.local", "*.MUSIC.126.NET", "*.music.126.net.").forEach { grant ->
            rejects { ScriptNetworkPolicy(listOf(grant)) }
            rejects { PluginManifest.parse(minimal.dropLast(1) + ",\"permissions\":{\"network\":[\"$grant\"]}}") }
        }
        val grants = listOf("*.music.126.net", "api.example.com")
        listOf("*.music.126.net", "*.edge.music.126.net", "m803.music.126.net", "api.example.com").forEach {
            assertTrue(it, ScriptNetworkPolicy.isGrantCovered(it, grants))
        }
        listOf("music.126.net", "*.126.net", "*.example.com", "evil.example.com").forEach {
            assertFalse(it, ScriptNetworkPolicy.isGrantCovered(it, grants))
        }
        val linked = minimal.replace("\"apiVersion\":1", "\"apiVersion\":2")
            .replace("\"catalog.search\"", "\"catalog.search\",\"links.resolve\"").dropLast(1) +
            ",\"permissions\":{\"network\":[\"*.music.126.net\"]},\"linkHosts\":[\"m803.music.126.net\"]}"
        assertEquals(setOf("m803.music.126.net"), PluginManifest.parse(linked).linkHosts)
        rejects { PluginManifest.parse(linked.replace("\"linkHosts\":[\"m803.music.126.net\"]", "\"linkHosts\":[\"*.music.126.net\"]")) }
        assertTrue(policy.client.followRedirects)
        assertTrue(policy.client.followSslRedirects)
    }

    @Test
    fun everyEvaluationContextGetsFreshBoundedCsprngEntropyWithoutSharingStorage() {
        val manifest = PluginManifest.parse(minimal.replace("\"apiVersion\":1", "\"apiVersion\":2"))
        val first = ScriptRuntime.newContext(manifest, mapOf("configuration" to "value"), mapOf("private" to "unshared"))
        val next = ScriptRuntime.newContext(manifest, emptyMap(), emptyMap())
        val firstPool = first["secureRandomBase64"].asString
        val nextPool = next["secureRandomBase64"].asString
        assertEquals(256, Base64.getDecoder().decode(firstPool).size)
        assertEquals(256, Base64.getDecoder().decode(nextPool).size)
        assertNotEquals(firstPool, nextPool)
        assertEquals("value", first["config"].asJsonObject["configuration"].asString)
        assertEquals(0, first["storage"].asJsonObject.size())
        assertEquals(0, next["config"].asJsonObject.size())
        assertEquals(0, first["account"].asJsonObject.size())
        val verified = ScriptRuntime.newContext(manifest, emptyMap(), mapOf("userId" to "unverified"), verifiedUserId = "verified")
        assertEquals("verified", verified["account"].asJsonObject["userId"].asString)
        assertFalse(verified.has("cache"))
        assertEquals(1, ScriptRuntime.newContext(PluginManifest.parse(minimal), emptyMap(), emptyMap())["apiVersion"].asInt)
    }

    @Test
    fun binaryResponsesPreserveRawBytesAndKeepEncodingAndSizeRestrictions() {
        val policy = ScriptNetworkPolicy(listOf("api.example.com"))
        assertEquals("utf8", policy.responseEncoding(json("{}")))
        assertEquals("base64", policy.responseEncoding(json("""{"responseEncoding":"base64"}""")))
        listOf("null", "true", "1", "\"hex\"", "\"BASE64\"").forEach {
            rejects { policy.responseEncoding(json("""{"responseEncoding":$it}""")) }
        }
        val binary = ByteArray(256) { it.toByte() }
        response(binary).use { response ->
            val payload = policy.responsePayload(response, "base64")
            assertEquals(200, payload["status"].asInt)
            assertEquals("application/octet-stream", payload["headers"].asJsonObject["content-type"].asString)
            assertEquals("", payload["body"].asString)
            assertArrayEquals(binary, Base64.getDecoder().decode(payload["bodyBase64"].asString))
        }
        response("Text 中文".toByteArray()).use { response ->
            val payload = policy.responsePayload(response, "utf8")
            assertEquals("Text 中文", payload["body"].asString)
            assertFalse(payload.has("bodyBase64"))
        }
        response(ByteArray(ScriptNetworkPolicy.MAX_RESPONSE_BYTES)).use { response ->
            assertEquals(ScriptNetworkPolicy.MAX_RESPONSE_BYTES,
                Base64.getDecoder().decode(policy.responsePayload(response, "base64")["bodyBase64"].asString).size)
        }
        listOf(-1L, ScriptNetworkPolicy.MAX_RESPONSE_BYTES + 1L).forEach { length ->
            response(ByteArray(ScriptNetworkPolicy.MAX_RESPONSE_BYTES + 1), length).use { response ->
                assertEquals(SourceErrorCode.INVALID_RESPONSE, assertThrows(SourceException::class.java) {
                    policy.responsePayload(response, "base64")
                }.code)
            }
        }
        response(binary, code = 302).use { response ->
            val payload = policy.responsePayload(response, "base64")
            assertEquals(302, payload["status"].asInt)
            assertArrayEquals(binary, Base64.getDecoder().decode(payload["bodyBase64"].asString))
        }
    }

    @Test
    fun responseReadFailuresRemainTransportErrorsAndPreserveCancellationAndTypedErrors() {
        val policy = ScriptNetworkPolicy(listOf("api.example.com"))
        listOf(IOException("signed URL and credentials") to SourceErrorCode.NETWORK,
            SocketTimeoutException("private timeout details") to SourceErrorCode.TIMEOUT).forEach { (failure, expected) ->
            listOf("utf8", "base64").forEach { encoding ->
                failingResponse(failure).use { response ->
                    try { policy.responsePayload(response, encoding); fail("Expected a transport failure") }
                    catch (error: SourceException) {
                        assertEquals(expected, error.code)
                        assertEquals(expected.name, error.message)
                        assertNull(error.cause)
                    }
                }
            }
        }
        val typed = SourceException(SourceErrorCode.AUTH_EXPIRED)
        failingResponse(typed).use { response ->
            try { policy.responsePayload(response, "base64"); fail("Expected the typed error") }
            catch (error: SourceException) { assertSame(typed, error) }
        }
        val cancelled = CancellationException("Cancelled source")
        failingResponse(cancelled).use { response ->
            try { policy.responsePayload(response, "utf8"); fail("Expected cancellation") }
            catch (error: CancellationException) { assertSame(cancelled, error) }
        }
    }

    @Test
    fun packagesPermitOnlyRootUtf8LegalTextWithinTheirExistingSizeBudget() {
        assertEquals(64 * 1024, ScriptPluginManager.packageFileLimit("LICENSE"))
        assertEquals(64 * 1024, ScriptPluginManager.packageFileLimit("NOTICE"))
        assertEquals(256 * 1024, ScriptPluginManager.packageFileLimit("index.js"))
        assertEquals(4 * 1024 * 1024, ScriptPluginManager.packageFileLimit("assets/test.wav"))
        listOf("helper.js", "assets/helper.js", "../LICENSE", "nested/LICENSE", "LICENSE.txt", "license", "NOTICE/").forEach {
            rejects { ScriptPluginManager.packageFileLimit(it) }
        }
        ScriptPluginManager.validateLegalText("MIT License\n版权所有\t\r\n".toByteArray())
        ScriptPluginManager.validateLegalText(ByteArray(64 * 1024) { 'a'.code.toByte() })
        listOf(byteArrayOf(0), byteArrayOf(0xff.toByte()), ByteArray(64 * 1024 + 1)).forEach {
            rejects { ScriptPluginManager.validateLegalText(it) }
        }
    }

    private fun response(bytes: ByteArray, length: Long = bytes.size.toLong(), code: Int = 200): Response {
        val buffer = Buffer().write(bytes)
        return Response.Builder().request(Request.Builder().url("https://api.example.com/binary").build())
            .protocol(Protocol.HTTP_1_1).code(code).message("Fixture").header("content-type", "application/octet-stream")
            .body(object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = length
                override fun source() = buffer
            }).build()
    }

    private fun failingResponse(failure: Exception): Response {
        val source = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long = throw failure
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }.buffer()
        return Response.Builder().request(Request.Builder().url("https://api.example.com/binary").build())
            .protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(object : ResponseBody() {
                override fun contentType(): MediaType? = null
                override fun contentLength() = -1L
                override fun source() = source
            }).build()
    }

    @Test
    fun dnsRejectsPrivateLoopbackSharedAndMappedAddresses() {
        val blocked = listOf("0.0.0.0", "10.0.0.1", "127.0.0.1", "169.254.169.254", "172.16.0.1",
            "192.168.1.1", "100.64.0.1", "198.18.0.1", "::1", "fc00::1", "fe80::1", "::ffff:127.0.0.1", "2002:7f00:1::")
        blocked.forEach { assertFalse(it, ScriptNetworkPolicy.isPublicAddress(InetAddress.getByName(it))) }
        assertTrue(ScriptNetworkPolicy.isPublicAddress(InetAddress.getByName("8.8.8.8")))
        assertTrue(ScriptNetworkPolicy.isPublicAddress(InetAddress.getByName("2606:4700:4700::1111")))
        for (address in listOf("198.18.0.0", "198.19.255.255", "8.8.8.8", "2606:4700:4700::1111")) {
            ScriptNetworkPolicy.validateResolvedAddresses(listOf(InetAddress.getByName(address)))
        }
        val policy = ScriptNetworkPolicy(listOf("api.example.com"))
        assertEquals(SourceErrorCode.PLUGIN, assertThrows(SourceException::class.java) {
            policy.validateUrl("https://198.18.0.1/api")
        }.code)
        for (addresses in listOf(emptyList<InetAddress>()) + blocked.filter { it != "198.18.0.1" }.map { blockedAddress ->
            listOf(InetAddress.getByName("8.8.8.8"), InetAddress.getByName(blockedAddress))
        }) {
            assertEquals(SourceErrorCode.NETWORK, assertThrows(SourceException::class.java) {
                ScriptNetworkPolicy.validateResolvedAddresses(addresses)
            }.code)
        }
    }

    @Test
    fun accountReplacementRejectsStaleReadsStorageAndDiagnosticsIncludingReinstall() {
        val gate = PluginRevisionGate()
        var account = "first"
        var storage = "first-account-token"
        var diagnostic = ""
        val old = gate.change { it }
        assertEquals("first", gate.read(old) { account })
        val replacement = gate.change { revision -> account = "second"; storage = ""; revision }
        assertFalse(gate.commit(old) { storage = "stale-token"; diagnostic = "stale-error" })
        try { gate.read(old) { account }; fail("Expected stale account read to cancel") } catch (_: CancellationException) { }
        assertTrue(gate.commit(replacement) { storage = "second-account-token" })
        assertEquals("second-account-token", storage)
        assertEquals("", diagnostic)
        gate.change { storage = "" }
        val reinstalled = gate.change { it }
        assertFalse(gate.commit(replacement) { storage = "removed-account-token" })
        assertTrue(gate.isCurrent(reinstalled))
        assertEquals("", storage)
    }

    @Test
    fun accountChangeIsAtomicWithAStorageCommitAlreadyInProgress() {
        val gate = PluginRevisionGate()
        val old = gate.change { it }
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val executor = java.util.concurrent.Executors.newFixedThreadPool(2)
        var storage = ""
        try {
            val writer = executor.submit<Boolean> {
                gate.commit(old) {
                    entered.countDown()
                    check(release.await(2, java.util.concurrent.TimeUnit.SECONDS))
                    storage = "old-token"
                }
            }
            assertTrue(entered.await(2, java.util.concurrent.TimeUnit.SECONDS))
            val replacement = executor.submit<PluginRevisionGate.Revision> {
                gate.change { revision -> storage = "new-account"; revision }
            }
            release.countDown()
            assertTrue(writer.get(2, java.util.concurrent.TimeUnit.SECONDS))
            val current = replacement.get(2, java.util.concurrent.TimeUnit.SECONDS)
            assertEquals("new-account", gate.read(current) { storage })
            assertFalse(gate.commit(old) { storage = "late-old-token" })
        } finally { release.countDown(); executor.shutdownNow() }
    }

    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected permission or manifest rejection") } catch (_: SourceException) { }
    }
}
