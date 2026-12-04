package com.ljyh.mei.source.script

import android.net.Uri
import com.ljyh.mei.AppContext
import com.ljyh.mei.utils.dataStore
import kotlinx.coroutines.flow.first
import androidx.media3.datasource.DataSpec
import androidx.test.platform.app.InstrumentationRegistry
import coil3.imageLoader
import com.ljyh.mei.source.api.*
import com.ljyh.mei.source.core.PlaybackResolver
import com.ljyh.mei.source.core.ProviderRegistry
import com.ljyh.mei.source.core.SourceSettings
import com.ljyh.mei.source.platform.SourceWebProfiles
import com.ljyh.mei.source.update.CompatibilityMarketEntry
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import com.google.gson.JsonObject
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.Source
import okio.Timeout
import okio.buffer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ScriptPluginInstrumentedTest {
    @Test
    fun lxCompatibilityBridgesPromisesTimersAndHttpWithoutNativeBindings() = runBlocking {
        val runtime = ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext)
        val fixture = """
            /**
             * @name LX fixture
             * @author MeiloX
             * @version 1.2.3
             */
            lx.on(lx.EVENT_NAMES.request, ({source, action, info}) => new Promise((resolve, reject) => {
                if (source !== 'wy' || action !== 'musicUrl' || info.type !== '320k' || info.musicInfo.id !== '007') {
                    reject(new Error('Invalid music identity'));
                    return;
                }
                if (!Object.hasOwn(info.musicInfo, '__proto__') || info.musicInfo.inherited) {
                    reject(new Error('Host input was interpreted as an object literal'));
                    return;
                }
                if (lx.utils.crypto.md5('abc') !== '900150983cd24fb0d6963f7d28e17f72') {
                    reject(new Error('Invalid digest'));
                    return;
                }
                const discarded = setTimeout(() => reject(new Error('Cancelled timer fired')), 0);
                clearTimeout(discarded);
                setTimeout(() => lx.request('https://api.example.com/song', {method: 'POST', form: {id: info.musicInfo.id}},
                    (error, response, body) => error ? reject(error) : resolve(
                        response.statusCode === 200 && response.statusMessage === 'OK' && response.headers['x-format'] === 'lx' &&
                            response.body === body && !body.data[0].freeTrialInfo ? body.data[0].url : null)), 2);
            }));
            lx.send(lx.EVENT_NAMES.inited, {sources: {wy: {actions: ['musicUrl'], qualitys: ['128k','320k']}}});
        """.trimIndent()
        val inspected = runtime.invokeCompatibility(fixture, "lx", "inspect", JsonObject(), emptyMap()).asJsonObject
        assertEquals("LX fixture", inspected.get("name").asString)
        assertEquals("wy", inspected.getAsJsonArray("platforms").single().asString)
        assertEquals(listOf("128k", "320k"), inspected.getAsJsonObject("qualities").getAsJsonArray("wy").map { it.asString })

        val params = JsonObject().apply {
            addProperty("platform", "wy")
            add("qualities", com.google.gson.JsonArray().apply { add("flac"); add("320k"); add("128k") })
            add("musicInfo", JsonObject().apply {
                addProperty("id", "007")
                add("__proto__", JsonObject().apply { addProperty("inherited", true) })
            })
        }
        val resolved = runtime.invokeCompatibility(fixture, "lx", "playback.resolve", params, emptyMap(), request = { frame ->
            assertEquals("https://api.example.com/song", frame.get("url").asString)
            assertEquals("POST", frame.get("method").asString)
            assertEquals("id=007", frame.get("body").asString)
            assertEquals("Mozilla/5.0", frame.getAsJsonObject("headers").get("User-Agent").asString)
            JsonObject().apply {
                addProperty("status", 200)
                addProperty("statusText", "OK")
                add("headers", JsonObject().apply {
                    addProperty("Content-Type", "text/plain;charset=UTF-8")
                    addProperty("X-Format", "lx")
                })
                addProperty("body", """{"code":200,"data":[{"url":"https://audio.example.com/song.mp3","freeTrialInfo":null}]}""")
            }
        }).asJsonObject
        assertEquals("https://audio.example.com/song.mp3", resolved.get("uri").asString)
        assertEquals("320k", resolved.get("requestedQuality").asString)
    }

    @Test
    fun lxDeniedRequestAllowsOtherCandidatesToFinish() = runBlocking {
        val runtime = ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext)
        val fixture = """
            lx.on(lx.EVENT_NAMES.request, async ({info}) => {
                const get = url => new Promise((resolve, reject) => lx.request(url, {}, (e, r, body) =>
                    e ? reject(e) : resolve(body)));
                const host = 'https://allowed.example.com/';
                const cancel = lx.request(host + 'slow', {}, () => { throw Error('Cancelled callback'); });
                const retry = get('https://blocked.example.com/api').catch(error => {
                    cancel();
                    if (error.code !== 'PERMISSION_DENIED') throw Error('Unexpected failure');
                    if (info.musicInfo.stop) return get(host + 'redirect').catch(() => { throw Error('No candidates'); });
                    return get(host + 'retry');
                });
                const other = ['a','b','c','d','e'].map(path => get(host + path));
                const values = await Promise.all([retry, ...other]);
                if (values.join(',') !== '/retry,/a,/b,/c,/d,/e') throw Error('Lost response');
                return host + 'audio';
            });
            lx.send(lx.EVENT_NAMES.inited, {sources: {wy: {actions: ['musicUrl'], qualitys: ['128k']}}});
        """.trimIndent()
        val notices = mutableListOf<String>()
        val policy = ScriptNetworkPolicy(listOf("allowed.example.com"), strictRedirects = true, onMissingDomain = { notices += it })
        suspend fun resolve(stop: Boolean): String {
            val params = JsonObject().apply {
                addProperty("platform", "wy")
                addProperty("quality", "128k")
                add("musicInfo", JsonObject().apply { addProperty("stop", stop) })
            }
            return runtime.invokeCompatibility(fixture, "lx", "playback.resolve", params, emptyMap(), request = { frame ->
                val rawUrl = frame.get("url").asString
                if (rawUrl == "https://blocked.example.com/api") return@invokeCompatibility policy.deferredRequest(frame) {}
                val url = policy.validateUrl(rawUrl)
                if (url.encodedPath == "/redirect") policy.validateCompatibilityRedirectTarget("https://cdn.example.com/audio")
                if (url.encodedPath == "/slow") kotlinx.coroutines.awaitCancellation()
                JsonObject().apply { addProperty("body", url.encodedPath) }
            }).asJsonObject.get("uri").asString
        }
        assertEquals("https://allowed.example.com/audio", resolve(false))
        assertTrue(notices.isEmpty())
        val failure = runCatching { resolve(true) }.exceptionOrNull() as SourceException
        assertEquals(SourceErrorCode.PERMISSION_DENIED, failure.code)
        policy.reportMissingDomain(failure)
        assertEquals(listOf("cdn.example.com"), notices)
    }

    @Test
    fun lxPlaybackTriesLowerQualitiesUntilTheFullRecordingPasses() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val directory = File(context.cacheDir, "lx-playback-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val manifest = PluginManifest.parse("""{"id":"compat.lx.${"a".repeat(40)}","name":"LX playback fixture","author":"Tests",
            "version":"1","apiVersion":2,"compatibility":"lx","compatibilityPlatforms":["wy"],
            "capabilities":["playback.resolve"],"permissions":{"network":["audio.example.com"]}}""")
        try {
            File(directory, "index.js").writeText("""
                lx.on(lx.EVENT_NAMES.request, async ({source, info}) => {
                    if (source !== 'wy' || info.musicInfo.songmid !== '27906318') throw new Error('Unexpected recording');
                    if (info.type === 'flac24bit') return 'https://unused.example.com/hires';
                    const signature = lx.utils.buffer.bufToString(lx.utils.crypto.randomBytes(8), 'hex');
                    return 'http://audio.example.com/' + info.type + '?signature=' + signature;
                });
                lx.send(lx.EVENT_NAMES.inited, {sources: {wy: {actions: ['musicUrl'], qualitys: ['flac24bit','flac','320k','128k']}}});
            """.trimIndent())
            val provider = ScriptMusicProvider(manifest, directory, ScriptRuntime(context), true, emptyMap(), { true },
                { emptyMap() }, { emptyMap() }, {}, { fail("A missing audio quality must not disable playback") }, 0)
            val policy = ScriptMusicProvider::class.java.getDeclaredField("network")
                .apply { isAccessible = true }.get(provider) as ScriptNetworkPolicy
            val field = ScriptNetworkPolicy::class.java.getDeclaredField("client").apply { isAccessible = true }
            val client = field.get(policy) as okhttp3.OkHttpClient
            val assets = instrumentation.context.assets
            val preview = assets.open("download-tags/blank.flac").use { it.readBytes() }
            val full = assets.open("beatnet-192khz-stereo.flac").use { it.readBytes() }
            var lowestQuality = full
            val requests = mutableListOf<String>()
            field.set(policy, client.newBuilder().addInterceptor { chain ->
                assertTrue(chain.request().url.isHttps)
                assertEquals("Mozilla/5.0", chain.request().header("User-Agent"))
                val path = chain.request().url.encodedPath
                requests += path
                val bytes = when (path) {
                    "/flac" -> preview
                    "/128k" -> lowestQuality
                    else -> full
                }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(bytes.toResponseBody()).build()
            }.build())
            val settings = SourceSettings(autoFallbackEnabled = true, fallbackOrder = listOf(provider.instanceId.value))
            val resolver = PlaybackResolver(ProviderRegistry(listOf(provider)), { settings })
            val track = Track(TrackRef(ProviderIds.NETEASE, "27906318"), "Fixture", listOf(SourceArtist("Fixture")), durationMs = 36_000)
            val first = resolver.resolve(track, "dolby")
            assertEquals(track.ref, first.originTrackRef)
            assertEquals(provider.id, first.actualAudioProviderId)
            assertEquals(CachePolicy.NO_STORE, first.resource.cachePolicy)
            assertEquals("hires", first.resource.quality)
            assertNull(provider.requestedDomain)
            val stream = ScriptAudioDataSource()
            try {
                stream.open(DataSpec(Uri.parse(first.resource.uri)))
                val marker = ByteArray(4)
                assertEquals(4, stream.read(marker, 0, marker.size))
                assertEquals("fLaC", marker.toString(Charsets.US_ASCII))
            } finally { stream.close() }
            assertEquals(listOf("/flac", "/320k"), requests.distinct())
            requests.clear()
            val rejected = setOf(com.ljyh.mei.source.core.audioResourceIdentity(first))
            try {
                resolver.resolve(track, "dolby", rejected)
                fail("A new URL and lower LX tier must not replay the rejected bytes")
            } catch (_: com.ljyh.mei.source.core.PlaybackResolutionException) {}
            assertEquals(listOf("/flac", "/320k", "/128k"), requests.distinct())

            // A different encoding of the same length in time can recover playback.
            val samples = 8_000 * 36
            lowestQuality = java.nio.ByteBuffer.allocate(44 + samples).order(java.nio.ByteOrder.LITTLE_ENDIAN).apply {
                put("RIFF".toByteArray()).putInt(36 + samples).put("WAVEfmt ".toByteArray()).putInt(16)
                putShort(1).putShort(1).putInt(8_000).putInt(8_000).putShort(1).putShort(8)
                put("data".toByteArray()).putInt(samples)
            }.array()
            requests.clear()
            val next = resolver.resolve(track, "dolby", rejected)
            assertNotEquals(first.resource.contentId, next.resource.contentId)
            assertEquals("audio/raw", next.resource.mimeType)
            assertEquals(listOf("/flac", "/320k", "/128k"), requests.distinct())
        } finally {
            ScriptAudioResources.remove(manifest.id)
            directory.deleteRecursively()
        }
    }

    @Test
    fun importsLxWithoutLiteralMarkersOrNeteaseAndRetainsItsDeclaredPlatforms() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = ScriptPluginManager(context, ProviderRegistry(emptyList()), ScriptRuntime(context))
        val file = File.createTempFile("lx-compat-", ".js", context.cacheDir)
        val renamed = File.createTempFile("renamed-lx-", ".js", context.cacheDir)
        val installed = mutableListOf<String>()
        val source = """
            /** @license MIT
             * @name Multi-platform fixture
             */
            const host = globalThis[['l', 'x'].join('')];
            if (!host.currentScriptInfo.rawScript.includes('@name Multi-platform fixture')) throw Error();
            const music = {type: 'music', actions: ['musicUrl'], qualitys: ['128k']};
            host.send(host.EVENT_NAMES.inited, {sources: {kw: music, tx: music, wy: {...music, type: 'video'}}});
            host.on(host.EVENT_NAMES.request, () => Promise.resolve('http://audio.example.com/file')).then(() => {});
        """.trimIndent()
        try {
            file.writeText(source)
            val prepared = manager.inspectFile(android.net.Uri.fromFile(file))
            assertEquals("Multi-platform fixture", prepared.manifest.name)
            assertEquals("lx", prepared.manifest.compatibility)
            assertEquals(setOf("kw", "tx"), prepared.manifest.compatibilityPlatforms)
            assertEquals(listOf("audio.example.com"), prepared.manifest.permissions.network)
            assertFalse(File(prepared.directory, "manifest.json").readText().contains("rawScript"))
            installed += manager.install(prepared, approved = true).manifest.id

            val anonymous = source.replace("@name Multi-platform fixture", "Anonymous fixture")
            file.writeText(anonymous)
            try {
                manager.inspectFile(Uri.fromFile(file), replacingId = installed.single())
                fail("A different anonymous script must not inherit the installed source's name")
            } catch (error: SourceException) { assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code) }

            val original = manager.install(manager.inspectFile(Uri.fromFile(file)), approved = true).manifest
            installed += original.id
            assertEquals(file.nameWithoutExtension, original.name)
            renamed.writeText(anonymous)
            val unchanged = manager.inspectFile(Uri.fromFile(renamed))
            try {
                assertEquals(original.id, unchanged.manifest.id)
                assertEquals(original.name, unchanged.manifest.name)
            } finally { manager.discardPrepared(unchanged) }
        } finally {
            installed.forEach { manager.uninstall(it) }
            renamed.delete()
            file.delete()
        }
    }

    @Test
    fun publishedLxCatalogsMatchTheReportedRecording() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("lxCatalogLive") == "true")
        val track = Track(TrackRef(ProviderIds.NETEASE, "3382908505"), "玻璃", listOf(SourceArtist("Gareth.T")),
            durationMs = 185_040)
        for (platform in LxPlaybackCatalog.platforms) {
            val song = LxPlaybackCatalog.candidates(track, platform).singleOrNull()
            assertNotNull("Expected a unique match for the reported recording on $platform", song)
            assertEquals(platform, song!!.get("source").asString)
            assertEquals("03:05", song.get("interval").asString)
            assertTrue(song.get("songmid").asString.isNotBlank())
        }
        val qqTrack = track.copy(ref = TrackRef("qqmusic", "001brxL63DYjSr"), album = SourceAlbum("玻璃"),
            durationMs = 185_000)
        val wy = LxPlaybackCatalog.candidates(qqTrack, "wy").single()
        assertEquals("wy", wy.get("source").asString)
        assertEquals(track.ref.trackId, wy.get("songmid").asString)
        assertEquals(3_382_908_505L, wy.get("songId").asLong)
    }

    @Test
    fun compatibilityInspectionDiscardsNetworkAndPlaybackDiscardsNativeRequestFields() = runBlocking {
        val runtime = ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext)
        val fixture = """
            const lxHost = globalThis.__meiloxCompat;
            let afterUpdate;
            const updateFinished = new Promise(resolve => { afterUpdate = resolve; });
            lx.on(lx.EVENT_NAMES.request, async () => {
                await updateFinished;
                return lxHost.request({url: 'https://api.example.com/song',
                    sdk: 'netease.ursCaptcha', sdkConfig: {key: 'value'}}).promise.then(response => response.body);
            });
            lx.send(lx.EVENT_NAMES.inited, {sources: {wy: {actions: ['musicUrl'], qualitys: ['128k']}}});
            // Free listen checks for updates after initialization and leaves its rejection unhandled.
            lxHost.request({url: 'https://updates.example.com/version'}).promise.finally(afterUpdate);
        """.trimIndent()
        val inspected = runtime.invokeCompatibility(fixture, "lx", "inspect", JsonObject(), emptyMap(), request = {
            error("Inspection must never start an HTTP request")
        }).asJsonObject
        assertTrue(inspected.has("platforms"))

        val params = JsonObject().apply { addProperty("platform", "wy"); addProperty("quality", "128k") }
        val resolved = runtime.invokeCompatibility(fixture, "lx", "playback.resolve", params, emptyMap(), request = { frame ->
            assertEquals(setOf("url"), frame.keySet())
            if (frame.get("url").asString == "https://updates.example.com/version") throw SourceException(SourceErrorCode.PERMISSION_DENIED)
            JsonObject().apply { addProperty("body", "https://audio.example.com/song.mp3") }
        }).asJsonObject
        assertEquals("https://audio.example.com/song.mp3", resolved.get("uri").asString)
        assertEquals("128k", resolved.get("requestedQuality").asString)
    }

    @Test
    fun musicFreeImportRestoresOriginalSearchInputsAndKeepsIdentityWhenUpdated() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registry = ProviderRegistry(emptyList())
        val manager = ScriptPluginManager(context, registry, ScriptRuntime(context))
        val file = File.createTempFile("musicfree-fixture-", ".js", context.cacheDir)
        val script = """
            module.exports = {
                platform: 'Compatibility fixture', author: 'MeiloX',
                version: 'VERSION',
                supportedSearchType: ['music'],
                async search(query, page, type) {
                    return {isEnd: true, data: [
                        {id: '001/曲', title: query, artist: 'Fixture', duration: 98, key: 'required',
                            artwork: ['https:', '', 'optional.example.com', 'artwork'].join('/')},
                        {id: '002', title: 'Second track', artist: 'Fixture'}
                    ]};
                },
                async getMediaSource(track, quality) {
                    return track.key === 'required' && quality === 'standard' ? {url: 'https://audio.example.com/song.mp3',
                        headers: {'X-Fixture': encodeURIComponent(track.id)}} : null;
                }
            };
        """.trimIndent()
        var installedId: String? = null
        try {
            file.writeText(script.replace("VERSION", "1.0.0"))
            val staged = manager.inspectFile(Uri.fromFile(file))
            assertEquals("musicfree", staged.manifest.compatibility)
            assertEquals(listOf("audio.example.com"), staged.manifest.permissions.network)
            val installed = manager.install(staged, approved = true)
            installedId = installed.manifest.id
            val provider = registry.provider(installed.manifest.providerId) as ScriptMusicProvider
            val page = provider.search("Fixture track", PageRequest(limit = 1))
            assertEquals("Fixture track", page.items.single().title)
            assertEquals(98_000L, page.items.single().durationMs)
            assertEquals("", page.items.single().artworkUrl)
            assertEquals("", provider.featureArtwork("https://optional.example.com/other"))
            assertNull(manager.installed.value.single { it.manifest.id == installedId }.requestedDomain)
            assertEquals("002", provider.search("Fixture track", PageRequest(limit = 1, cursor = page.nextCursor))
                .items.single().ref.trackId)
            val ref = page.items.single().ref

            file.writeText(script.replace("VERSION", "1.0.1"))
            val updated = manager.inspectFile(Uri.fromFile(file), installedId)
            assertEquals(installedId, updated.manifest.id)
            manager.install(updated, approved = true)
            try {
                manager.configureCompatibilityDomains(installed, listOf("old-review.example.com"))
                fail("A stale permission review cannot authorize a replacement script")
            } catch (error: SourceException) { assertEquals(SourceErrorCode.UNAVAILABLE, error.code) }
            val reopenedRegistry = ProviderRegistry(emptyList())
            ScriptPluginManager(context, reopenedRegistry, ScriptRuntime(context)).loadInstalled()
            val reopened = reopenedRegistry.provider(ref.providerId) as ScriptMusicProvider
            assertEquals("Fixture track", reopened.getTrack(ref)?.title)
            val first = reopened.resolve(ref, "standard")
            val second = reopened.resolve(ref, "standard")
            assertNotEquals(first.uri, second.uri)
            assertNotNull(first.contentId)
            assertEquals(first.contentId, second.contentId)
            val resource = ScriptAudioResources.entry(first.uri).resource
            assertEquals("https://audio.example.com/song.mp3", resource.uri)
            assertEquals("001%2F%E6%9B%B2", resource.headers["X-Fixture"])
        } finally {
            installedId?.let { manager.uninstall(it) }
            file.delete()
        }
    }

    @Test
    fun marketScriptReviewPinsBytesAndPermissionEditsKeepConfiguration() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registry = ProviderRegistry(emptyList())
        val manager = ScriptPluginManager(context, registry, ScriptRuntime(context))
        val script = """
            const defaultEndpoint = 'https://suggested.example.com/api';
            module.exports = {
                platform: 'Market fixture', author: 'MeiloX', version: '1.0.0',
                userVariables: [{key: 'token', name: 'Token', required: true}],
                async search() { return {isEnd: true, data: [{id: 'one', title: env.getUserVariables().token}]}; }
            };
        """.trimIndent().toByteArray()
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(script).joinToString("") { "%02x".format(it) }
        val entry = CompatibilityMarketEntry("musicfree.market-fixture", "Market fixture", "1.0.0", "musicfree",
            "https://github.com/meilox/fixture", "1".repeat(40), "dist/index.js", digest)
        val imports = mutableListOf<PreparedPlugin>()
        val manualScript = File.createTempFile("musicfree-market-fixture-", ".js", context.cacheDir)
        try {
            try {
                manager.inspectMarketScript(entry) { it.writeText("unaudited bytes") }
                fail("Market import must verify the captured script")
            } catch (error: SourceException) {
                assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code)
            }

            val staged = manager.inspectMarketScript(entry) { it.writeBytes(script) }.also { imports += it }
            val lateInstall = manager.inspectMarketScript(entry) { it.writeBytes(script) }.also { imports += it }
            val installed = manager.install(staged, approved = true)
            assertEquals(entry.packageId, installed.manifest.id)
            assertEquals(SourceStatus.NEEDS_CONFIGURATION, installed.status)
            try {
                manager.install(lateInstall, approved = true)
                fail("A review for an absent installation must not overwrite an existing source")
            } catch (error: SourceException) {
                assertEquals(SourceErrorCode.PLUGIN, error.code)
            }
            manager.configure(entry.packageId, mapOf("token" to "Configured title"))
            val configured = manager.configureCompatibilityDomains(manager.installed.value.single(), listOf("audio.example.com"))
            assertEquals(SourceStatus.READY, configured.status)
            assertEquals(entry.packageId, configured.manifest.id)
            assertEquals(listOf("audio.example.com"), configured.manifest.permissions.network)

            manualScript.writeBytes("\uFEFF".toByteArray() + script)
            val reimport = manager.inspectFile(Uri.fromFile(manualScript)).also { imports += it }
            assertEquals(entry.packageId, reimport.manifest.id)
            assertEquals(listOf("audio.example.com"), reimport.manifest.permissions.network)
            assertEquals(SourceStatus.READY, manager.install(reimport, approved = true).status)
            assertEquals(listOf(entry.packageId), manager.installed.value.map { it.manifest.id })

            val newerScript = script.toString(Charsets.UTF_8).replace("1.0.0", "1.0.1").toByteArray()
            val newerDigest = java.security.MessageDigest.getInstance("SHA-256").digest(newerScript).joinToString("") { "%02x".format(it) }
            val newerEntry = entry.copy(version = "1.0.1", sha256 = newerDigest)
            val update = manager.inspectMarketScript(newerEntry) {
                it.writeBytes(newerScript)
            }.also { imports += it }
            val editedReview = manager.withCompatibilityDomains(update, listOf("updated.example.com")).also { imports += it }
            manager.configureCompatibilityDomains(manager.installed.value.single(), listOf("metadata.example.com", "*.music.126.net"))
            try {
                manager.install(editedReview, approved = true)
                fail("Editing a review must retain its original installed fingerprint")
            } catch (error: SourceException) {
                assertEquals(SourceErrorCode.PLUGIN, error.code)
            }

            try {
                manager.configureCompatibilityDomains(manager.installed.value.single(), listOf("*.example.com"))
                fail("An unrelated wildcard must not be accepted as a media CDN grant")
            } catch (error: SourceException) {
                assertEquals(SourceErrorCode.PERMISSION_DENIED, error.code)
            }
            val reopened = ProviderRegistry(emptyList())
            ScriptPluginManager(context, reopened, ScriptRuntime(context)).loadInstalled()
            val provider = reopened.provider(entry.packageId) as ScriptMusicProvider
            assertEquals("1.0.0", provider.manifest.version)
            assertEquals(listOf("metadata.example.com", "*.music.126.net"), provider.manifest.permissions.network)
            assertEquals("Configured title", provider.search("a song").items.single().title)

            val previousManifest = manager.installed.value.single().manifest
            val sameFile = manager.inspectFile(Uri.fromFile(manualScript)).also { imports += it }
            assertEquals(previousManifest, manager.install(sameFile, approved = true).manifest)
            manager.inspectMarketScript(newerEntry, previousManifest) { it.writeBytes(newerScript) }.also { imports += it }

            manualScript.writeText(script.toString(Charsets.UTF_8) + "\n// Independent replacement of a market install")
            val independent = manager.inspectFile(Uri.fromFile(manualScript), replacingId = entry.packageId).also { imports += it }
            manager.install(independent, approved = true)
            val official = manager.inspectMarketScript(newerEntry) { it.writeBytes(newerScript) }.also { imports += it }
            val officialId = manager.install(official, approved = true).manifest.id
            try {
                assertNotEquals(entry.packageId, officialId)
                assertEquals("1.0.0", manager.updateSnapshot(entry.packageId)!!.manifest.version)
                assertEquals(mapOf("token" to "Configured title"), manager.configuration(entry.packageId))
                assertEquals("1.0.1", manager.updateSnapshot(officialId)!!.manifest.version)
                assertEquals(officialId, com.ljyh.mei.source.update.compatibilityMarketItems(
                    listOf(entry), listOf(newerEntry), manager.installed.value).single().installedPackageId)
            } finally { manager.uninstall(officialId) }
            manager.uninstall(entry.packageId)
            manualScript.writeBytes(script)
            val manual = manager.install(manager.inspectFile(Uri.fromFile(manualScript)).also { imports += it }, approved = true)
            val manualId = manual.manifest.id
            assertNotEquals(entry.packageId, manualId)
            try {
                val item = com.ljyh.mei.source.update.compatibilityMarketItems(listOf(entry), listOf(newerEntry),
                    manager.installed.value).single()
                assertTrue(item.updateAvailable)
                assertEquals(manualId, item.installedPackageId)
                val upgrade = manager.inspectMarketScript(newerEntry, item.installedManifest) {
                    it.writeBytes(newerScript)
                }.also { imports += it }
                manager.install(upgrade, approved = true)
                assertEquals(listOf(manualId), manager.installed.value.map { it.manifest.id })
                assertEquals("1.0.1", manager.updateSnapshot(manualId)!!.manifest.version)
                val restored = ScriptPluginManager(context, ProviderRegistry(emptyList()), ScriptRuntime(context))
                restored.loadInstalled()
                val nextApkEntry = newerEntry.copy(version = "1.0.2", sha256 = "c".repeat(64))
                val next = com.ljyh.mei.source.update.compatibilityMarketItems(listOf(nextApkEntry), emptyList(),
                    restored.installed.value).single()
                assertEquals(manualId, next.installedPackageId)
                assertTrue(next.updateAvailable)

                manualScript.writeText(newerScript.toString(Charsets.UTF_8) + "\n// Independent file replacement")
                val replacement = manager.inspectFile(Uri.fromFile(manualScript), replacingId = manualId)
                    .also { imports += it }
                manager.install(replacement, approved = true)
                val detached = com.ljyh.mei.source.update.compatibilityMarketItems(listOf(entry), listOf(nextApkEntry),
                    manager.installed.value).single()
                assertNull(detached.installedPackageId)
                assertFalse(detached.updateAvailable)
                try {
                    manager.inspectMarketScript(newerEntry, item.installedManifest) { it.writeBytes(newerScript) }
                    fail("A previously matched market entry must not reclaim a replaced script")
                } catch (error: SourceException) {
                    assertEquals(SourceErrorCode.PLUGIN, error.code)
                }
                val file = File(context.filesDir, "music-sources/$manualId/manifest.json")
                val legacyManifest = com.google.gson.JsonParser.parseString(file.readText()).asJsonObject
                legacyManifest.remove("compatibilityUpdateId")
                file.writeText(legacyManifest.toString())
                val legacy = ScriptPluginManager(context, ProviderRegistry(emptyList()), ScriptRuntime(context))
                legacy.loadInstalled()
                val legacyItem = com.ljyh.mei.source.update.compatibilityMarketItems(listOf(entry), listOf(nextApkEntry),
                    legacy.installed.value).single()
                assertNull("The ID of an obsolete payload must not identify a replaced legacy file", legacyItem.installedPackageId)
            } finally { manager.uninstall(manualId) }
        } finally {
            imports.forEach { manager.discardPrepared(it) }
            if (manager.installed.value.any { it.manifest.id == entry.packageId }) manager.uninstall(entry.packageId)
            manualScript.delete()
        }
    }

    @Test
    fun overlappingReadIndexesAreDiscardedAfterSuccessfulOrUncertainCatalogMutations() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (uncertain in listOf(false, true)) {
            val directory = File(context.cacheDir, "catalog-mutation-${java.util.UUID.randomUUID()}").apply { mkdirs() }
            val manifest = PluginManifest.parse("""{"id":"org.meilox.catalog-mutation-fixture","name":"Mutation fixture","author":"Tests",
                "version":"1","apiVersion":2,"capabilities":["library.likedTracks","track.like"],
                "permissions":{"network":["api.example.com"]}}""")
            File(directory, "index.js").writeText("""globalThis.sourcePlugin={
                'library.likedTracks':function(){return {request:{url:'https://api.example.com/library'}};},
                'track.like':function(){return {request:{url:'https://api.example.com/like',method:'POST'}};},
                onResponse:function(op,r){return JSON.parse(r.body);}
            };""")
            val provider = ScriptMusicProvider(manifest, directory, ScriptRuntime(context), true, emptyMap(), { true },
                { emptyMap() }, { emptyMap() }, {}, { fail("A network failure must not disable the source") }, 0)
            val policy = ScriptMusicProvider::class.java.getDeclaredField("network").apply { isAccessible = true }.get(provider) as ScriptNetworkPolicy
            val field = ScriptNetworkPolicy::class.java.getDeclaredField("client").apply { isAccessible = true }
            val original = field.get(policy) as okhttp3.OkHttpClient
            val entered = CompletableDeferred<Unit>()
            val release = java.util.concurrent.CountDownLatch(1)
            val committed = java.util.concurrent.atomic.AtomicBoolean()
            val libraryReads = java.util.concurrent.atomic.AtomicInteger()
            var mutation: kotlinx.coroutines.Deferred<Throwable?>? = null
            try {
                field.set(policy, original.newBuilder().addInterceptor { chain ->
                    val request = chain.request()
                    val result: Any = if (request.url.encodedPath == "/like") {
                        entered.complete(Unit)
                        check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                        committed.set(true)
                        if (uncertain) mapOf("error" to "NETWORK") else true
                    } else {
                        libraryReads.incrementAndGet()
                        val id = if (committed.get()) "after" else "before"
                        mapOf("playlistId" to "liked", "title" to "Likes", "trackCount" to 1, "trackIds" to listOf(id),
                            "tracks" to listOf(mapOf("trackId" to id, "title" to "Track $id", "artists" to listOf("Fixture"), "durationMs" to 1000)))
                    }
                    Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                        .body(com.google.gson.Gson().toJson(result).toResponseBody()).build()
                }.build())
                withTimeout(30_000) {
                    suspend fun index() = provider.library(LibraryCollection.LIKED_TRACKS, PageRequest(limit = 30))
                        .items.map { it.ref.contentId }
                    assertEquals(listOf("before"), index())
                    mutation = async { runCatching { provider.setLiked(TrackRef(provider.id, "song"), true) }.exceptionOrNull() }
                    entered.await()
                    assertEquals("Independent reads must progress while the mutation waits", listOf("before"), index())
                    assertEquals(2, libraryReads.get())
                    release.countDown()
                    val failure = mutation!!.await()
                    if (uncertain) assertEquals(SourceErrorCode.NETWORK, (failure as? SourceException)?.code)
                    else assertNull(failure)
                    assertEquals("The next read must not reuse an index fetched before commit", listOf("after"), index())
                    assertEquals(3, libraryReads.get())
                }
            } finally {
                release.countDown()
                mutation?.cancelAndJoin()
                field.set(policy, original)
                directory.deleteRecursively()
            }
        }
    }

    @Test
    fun coldWorkerCreatesFourIndependentRuntimesConcurrently() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        QuickJsSandbox.createConnectedInstanceAsync(context).get(10, java.util.concurrent.TimeUnit.SECONDS).use { sandbox ->
            val runtimes = List(4) { sandbox.createIsolate(QuickJsIsolateParameters()) }
            try {
                val values = runtimes.mapIndexed { index, runtime ->
                    async(Dispatchers.IO) {
                        runtime.evaluateJavaScriptAsync("var own='$index'; own").get(10, java.util.concurrent.TimeUnit.SECONDS)
                    }
                }
                values.forEachIndexed { index, value -> assertEquals("$index", value.await()) }
                val invalid = runtimes.mapIndexed { index, runtime ->
                    async(Dispatchers.IO) {
                        val source = listOf("new Uint8Array([1])", "new Map([[true, 1]])", "[1, {}]", "null")[index]
                        val failure = runCatching {
                            runtime.evaluateJavaScriptAsync(source).get(10, java.util.concurrent.TimeUnit.SECONDS)
                        }.exceptionOrNull()
                        assertTrue("Non-string results must fail only their evaluation",
                            (failure as? java.util.concurrent.ExecutionException)?.cause is QuickJsEvaluationFailedException)
                        repeat(12) {
                            assertEquals("$index", runtime.evaluateJavaScriptAsync("own")
                                .get(10, java.util.concurrent.TimeUnit.SECONDS))
                        }
                    }
                }
                invalid.forEach { it.await() }
            } finally { runtimes.forEach { it.close() } }
        }
    }

    @Test
    fun legacyStatelessCoreReadsAutomaticallyOverlapWithoutNewDeclarations() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "stateless-reads-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val manifest = PluginManifest.parse("""{"id":"org.meilox.stateless","name":"Fixture","author":"Tests",
            "version":"1","apiVersion":1,"capabilities":["catalog.track"],"permissions":{"network":["api.example.com"]}}""")
        val entered = java.util.concurrent.CountDownLatch(3)
        val release = java.util.concurrent.CountDownLatch(1)
        try {
            File(directory, "index.js").writeText("""globalThis.sourcePlugin={
                'catalog.track':function(p,c){if(!c.readOnlyStorage)throw new Error('Missing immutable context');
                    return {request:{url:'https://api.example.com/'+encodeURIComponent(p.trackId)}};},
                onResponse:function(op,r){return JSON.parse(r.body);}};""")
            val provider = ScriptMusicProvider(manifest, directory, ScriptRuntime(context), true, emptyMap(), { true },
                { emptyMap() }, { emptyMap() }, { fail("Stateless sources cannot save storage") },
                { fail("Concurrent stateless reads must remain usable") }, 0)
            val policy = ScriptMusicProvider::class.java.getDeclaredField("network").apply { isAccessible = true }.get(provider) as ScriptNetworkPolicy
            val field = ScriptNetworkPolicy::class.java.getDeclaredField("client").apply { isAccessible = true }
            val base = field.get(policy) as okhttp3.OkHttpClient
            field.set(policy, base.newBuilder().addInterceptor { chain ->
                entered.countDown()
                check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                val id = chain.request().url.pathSegments.last()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                    .body("""{"trackId":"$id","title":"Fixture","artists":[],"durationMs":1000}""".toResponseBody()).build()
            }.build())
            val values = List(3) { index -> async(Dispatchers.IO) { provider.getTrack(TrackRef(provider.id, "$index")) } }
            try {
                assertTrue("Legacy stateless reads must reach HTTP together", entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
                release.countDown()
                values.forEachIndexed { index, result -> assertEquals("$index", result.await()?.ref?.trackId) }
            } finally { release.countDown(); values.forEach { it.cancelAndJoin() } }
        } finally { release.countDown(); directory.deleteRecursively() }
    }

    @Test
    fun bundledWorkerUsesAnIsolatedProcessAndStreamsUnicodeBeyondBinderLimits() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val first = QuickJsSandbox.createConnectedInstanceAsync(context).get(10, java.util.concurrent.TimeUnit.SECONDS)
        val firstPid = first.processId
        try {
            assertNotEquals("Plugin code must execute outside the application process", android.os.Process.myPid(), firstPid)
            val settings = QuickJsIsolateParameters(maxEvaluationReturnSizeBytes = ScriptRuntime.MAX_CATALOG_RESULT_BYTES)
            first.createIsolate(settings).use { isolate ->
                val unicode = "歌曲🌙🎶𠮷/9223372036854775807"
                val literal = com.google.gson.Gson().toJson(unicode)
                assertEquals(unicode, isolate.evaluateJavaScriptAsync(literal).get(10, java.util.concurrent.TimeUnit.SECONDS))
                val code = "/*" + "x".repeat(1_100_000) + "*/ 'large input';"
                assertEquals("large input", isolate.evaluateJavaScriptAsync(code).get(10, java.util.concurrent.TimeUnit.SECONDS))
                val large = isolate.evaluateJavaScriptAsync("'🌙'.repeat(300000)").get(10, java.util.concurrent.TimeUnit.SECONDS)
                assertEquals(1_200_000, large.toByteArray(Charsets.UTF_8).size)
                assertTrue(large.startsWith("🌙") && large.endsWith("🌙"))
                isolate.evaluateJavaScriptAsync("var privateGlobal='first';'ready'").get(10, java.util.concurrent.TimeUnit.SECONDS)
            }
            first.createIsolate(settings).use { second ->
                val raw = second.evaluateJavaScriptAsync("JSON.stringify([typeof privateGlobal,typeof Android,typeof Java,typeof require,typeof std,typeof os,typeof fetch])")
                    .get(10, java.util.concurrent.TimeUnit.SECONDS)
                val values = com.google.gson.JsonParser.parseString(raw).asJsonArray
                assertTrue("Fresh runtimes must not expose host APIs or another call's globals", values.all { it.asString == "undefined" })
            }
        } finally { first.close() }
        QuickJsSandbox.createConnectedInstanceAsync(context).get(10, java.util.concurrent.TimeUnit.SECONDS).use { replacement ->
            assertNotEquals(firstPid, replacement.processId)
            replacement.createIsolate(QuickJsIsolateParameters()).use {
                assertEquals("recovered", it.evaluateJavaScriptAsync("'recovered'").get(10, java.util.concurrent.TimeUnit.SECONDS))
            }
        }
    }

    @Test
    fun runtimeMemoryFailureLeavesOtherHttpAliveWithoutReplayingAndThenRecovers() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(context)
        val manifest = PluginManifest("org.meilox.memory-recovery", name = "Fixture", author = "Tests", version = "1",
            apiVersion = 2, capabilities = setOf("catalog.track"))
        val script = """globalThis.sourcePlugin={
            'catalog.track':function(p){return p.fast?true:{request:{url:'https://api.example.com/fixture'},state:p};},
            onResponse:function(op,r,s){if(s.oom){var a=[];while(true)a.push(new Array(32768).fill('memory'));}return true;}};"""
        runtime.invoke(script, manifest, "catalog.track", JsonObject().apply { addProperty("fast", true) },
            emptyMap(), emptyMap(), request = { error("Warm-up has no HTTP") })
        assertTrue("The bundled engine must support independent calls", runtime.concurrentExecutionSupported == true)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val requests = java.util.concurrent.atomic.AtomicInteger()
        val sibling = async(Dispatchers.IO) {
            runCatching { runtime.invoke(script, manifest, "catalog.track", JsonObject(), emptyMap(), emptyMap(), request = {
                requests.incrementAndGet(); entered.complete(Unit)
                release.await(); JsonObject()
            }) }
        }
        try {
            withTimeout(10_000) { entered.await() }
            val failure = runCatching {
                runtime.invoke(script, manifest, "catalog.track", JsonObject().apply { addProperty("oom", true) },
                    emptyMap(), emptyMap(), request = { requests.incrementAndGet(); JsonObject() })
            }.exceptionOrNull() as SourceException
            assertEquals(SourceErrorCode.PLUGIN, failure.code)
            assertTrue("An HTTP result must remain uncertain after engine memory loss", failure.outcomeUnknown)
            assertFalse("A memory-limited runtime must not terminate another runtime", sibling.isCompleted)
            release.complete(Unit)
            assertTrue(withTimeout(5_000) { sibling.await() }.getOrThrow().result.asBoolean)
            assertEquals("Sent requests must not be replayed", 2, requests.get())
            val recovered = withTimeout(10_000) {
                runtime.invoke(script, manifest, "catalog.track", JsonObject().apply { addProperty("fast", true) },
                    emptyMap(), emptyMap(), request = { error("Recovery has no HTTP") })
            }
            assertTrue(recovered.result.asBoolean)
        } finally { release.complete(Unit); sibling.cancelAndJoin() }
    }

    @Test
    fun saturatedApiAdmissionCannotBlockArtworkOrAudioConnections() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val policy = ScriptNetworkPolicy(listOf("api.example.com"))
        val directory = File(context.cacheDir, "transport-lanes-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val entered = java.util.concurrent.CountDownLatch(ScriptNetworkPolicy.API_CONCURRENCY)
        val release = java.util.concurrent.CountDownLatch(1)
        val field = ScriptNetworkPolicy::class.java.getDeclaredField("client").apply { isAccessible = true }
        val base = field.get(policy) as okhttp3.OkHttpClient
        field.set(policy, base.newBuilder().addInterceptor { chain ->
            if (chain.request().url.encodedPath.startsWith("/api/")) {
                entered.countDown()
                check(release.await(15, java.util.concurrent.TimeUnit.SECONDS))
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body("fixture".toResponseBody()).build()
        }.build())
        val calls = List(ScriptNetworkPolicy.API_CONCURRENCY) { index ->
            async(Dispatchers.IO) { policy.request(JsonObject().apply { addProperty("url", "https://api.example.com/api/$index") }) }
        }
        val pluginId = "org.meilox.transport-lanes"
        try {
            assertTrue(entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
            withTimeout(3_000) {
                val image = async(Dispatchers.IO) { policy.artwork("https://api.example.com/cover", directory) }
                val audio = async(Dispatchers.IO) {
                    val handle = ScriptAudioResources.register(pluginId,
                        AudioResource("https://api.example.com/audio", quality = "standard"), policy, directory)
                    val source = ScriptAudioDataSource()
                    try {
                        source.open(DataSpec(Uri.parse(handle.uri)))
                        val bytes = ByteArray(7)
                        assertEquals(7, source.read(bytes, 0, bytes.size))
                        assertEquals("fixture", bytes.toString(Charsets.UTF_8))
                    } finally { source.close() }
                }
                assertTrue(image.await().startsWith("file:"))
                audio.await()
            }
        } finally {
            release.countDown()
            calls.forEach { it.cancelAndJoin() }
            ScriptAudioResources.remove(pluginId)
            directory.deleteRecursively()
        }
    }

    @Test
    fun independentInvocationsOverlapHttpAndCancelWithoutSharingGlobals() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(context)
        val manifest = PluginManifest.parse("""{"id":"org.meilox.parallel-runtime","name":"Fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["catalog.track"],"permissions":{}}""")
        val script = """var counter=0;globalThis.sourcePlugin={
            'catalog.track':function(p){counter++;if(p.id==='cpu')while(true){};
                return p.id==='fast'?{id:p.id,counter:counter}:{request:{url:'https://api.example.com/'+p.id},state:p};},
            onResponse:function(op,r,s){return {id:s.id,counter:counter};}};"""
        runtime.invoke(script, manifest, "catalog.track", JsonObject().apply { addProperty("id", "fast") },
            emptyMap(), emptyMap(), request = { error("The warm-up must not use HTTP") })
        assertTrue("The bundled engine must support independent calls", runtime.concurrentExecutionSupported == true)
        val entered = List(3) { CompletableDeferred<Unit>() }
        val release = CompletableDeferred<Unit>()
        val cancelledHttp = CompletableDeferred<Unit>()
        val calls = List(3) { index ->
            async(Dispatchers.IO) {
                runtime.invoke(script, manifest, "catalog.track", JsonObject().apply { addProperty("id", "$index") },
                    emptyMap(), emptyMap(), request = {
                        entered[index].complete(Unit)
                        try { release.await(); JsonObject() }
                        finally { if (index == 0) cancelledHttp.complete(Unit) }
                    })
            }
        }
        try {
            withTimeout(10_000) { entered.forEach { it.await() } }
            val quick = withTimeout(3_000) {
                runtime.invoke(script, manifest, "catalog.track", JsonObject().apply { addProperty("id", "fast") },
                    emptyMap(), emptyMap(), request = { error("An independent immediate call must not use HTTP") })
            }.result.asJsonObject
            assertEquals(1, quick["counter"].asInt)
            calls[0].cancelAndJoin()
            withTimeout(1_000) { cancelledHttp.await() }
            val cpu = async(Dispatchers.IO) {
                runCatching { runtime.invoke(script, manifest, "catalog.track", JsonObject().apply { addProperty("id", "cpu") },
                    emptyMap(), emptyMap(), request = { error("A CPU loop has no HTTP") }) }
            }
            val failure = withTimeout(5_000) { cpu.await() }.exceptionOrNull()
            assertEquals(SourceErrorCode.TIMEOUT, (failure as SourceException).code)
            assertFalse("One runaway isolate must not cancel another HTTP request", calls[1].isCompleted)
            release.complete(Unit)
            for (index in 1..2) {
                val result = calls[index].await().result.asJsonObject
                assertEquals("$index", result["id"].asString)
                assertEquals("Each invocation must have fresh globals", 1, result["counter"].asInt)
            }
        } finally {
            release.complete(Unit)
            calls.forEach { it.cancelAndJoin() }
        }
    }

    @Test
    fun immutableReadsOverlapAStorageWriterAndRejectTheirOwnStorageChanges() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(context)
        val manifest = PluginManifest.parse("""{"id":"org.meilox.parallel-provider","name":"Fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["catalog.track","track.like","feature.invoke"],"features":{"login":["rotate"]},
            "concurrentReadOperations":["catalog.track"],"sessionKeys":["session"],
            "permissions":{"network":["api.example.com"],"storage":true}}""")
        val directory = File(context.cacheDir, "parallel-provider-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val state = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(mapOf("session" to "initial"))
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val commits = java.util.concurrent.atomic.AtomicInteger()
        val lateEntered = java.util.concurrent.CountDownLatch(1)
        val lateRelease = java.util.concurrent.CountDownLatch(1)
        try {
            File(directory, "index.js").writeText("""globalThis.sourcePlugin={
                'track.like':function(){return {request:{url:'https://api.example.com/write'}};},
                'feature.invoke':function(){return {result:true,storage:{session:'next'}};},
                onResponse:function(op,r,s,c){return op==='catalog.track'?{result:{trackId:'late',title:'Old account'},storage:c.storage}:{result:true,storage:{session:'initial',counter:'committed'}};},
                'catalog.track':function(p,c){if(p.trackId==='late')return {request:{url:'https://api.example.com/read'}};if(!c.readOnlyStorage)throw new Error('Missing immutable context');
                    var r={trackId:p.trackId,title:'Read while writing'};
                    return p.trackId==='invalid'?{result:r,storage:{session:'changed'}}:{result:r,storage:c.storage};}};""")
            val provider = ScriptMusicProvider(manifest, directory, runtime, true, emptyMap(), { true },
                { emptyMap() }, { state.get() }, { state.set(it.toMap()); commits.incrementAndGet() },
                { fail("A rejected immutable result must not disable its provider") }, 0)
            val policy = ScriptMusicProvider::class.java.getDeclaredField("network").apply { isAccessible = true }.get(provider) as ScriptNetworkPolicy
            val field = ScriptNetworkPolicy::class.java.getDeclaredField("client").apply { isAccessible = true }
            val base = field.get(policy) as okhttp3.OkHttpClient
            field.set(policy, base.newBuilder().addInterceptor { chain ->
                if(chain.request().url.encodedPath=="/read") {
                    lateEntered.countDown();check(lateRelease.await(15, java.util.concurrent.TimeUnit.SECONDS))
                } else { entered.countDown();check(release.await(15, java.util.concurrent.TimeUnit.SECONDS)) }
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                    .body("{}".toResponseBody()).build()
            }.build())
            val warm = provider.getTrack(TrackRef(provider.id, "warm"))
            assertNotNull(warm)
            assertTrue("The bundled engine must support independent calls", runtime.concurrentExecutionSupported == true)
            val writer = async(Dispatchers.IO) { provider.setLiked(TrackRef(provider.id, "song"), true) }
            try {
                assertTrue(entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
                val read = withTimeout(3_000) { provider.getTrack(TrackRef(provider.id, "overlap")) }
                assertEquals("overlap", read?.ref?.trackId)
                assertEquals(0, commits.get())
                try { provider.getTrack(TrackRef(provider.id, "invalid")); fail("A read must not change storage") }
                catch (error: SourceException) { assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code) }
                assertEquals(mapOf("session" to "initial"), state.get())
                release.countDown()
                writer.await()
                assertEquals(mapOf("session" to "initial", "counter" to "committed"), state.get())
                assertEquals(1, commits.get())
                assertEquals(SourceStatus.READY, provider.status)
                val late = async(Dispatchers.IO) { provider.getTrack(TrackRef(provider.id, "late")) }
                try {
                    assertTrue(lateEntered.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    val revision = provider.accountRevision.value
                    provider.invokeFeature("login", "rotate", JsonObject(), revision, null)
                    assertNotEquals(revision, provider.accountRevision.value)
                    lateRelease.countDown()
                    try { late.await(); fail("A response from the previous account must not be published") }
                    catch (_: CancellationException) { }
                    assertEquals(mapOf("session" to "next"), state.get())
                    assertEquals(2, commits.get())
                } finally { lateRelease.countDown(); late.cancelAndJoin() }
            } finally { release.countDown(); writer.cancelAndJoin() }
        } finally { release.countDown(); lateRelease.countDown(); directory.deleteRecursively() }
    }

    @Test
    fun installedEngineBenchmarkUsesTheSameTrustedPluginAndPayloads(): Unit = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sourceEngineBenchmark") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "engine-bench")
        val plugin = File(directory, "plugin.js").readText()
        val fixture = File(directory, "fixture.js").readText()
        val connectionStart = android.os.SystemClock.elapsedRealtimeNanos()
        QuickJsSandbox.createConnectedInstanceAsync(context).get(10, java.util.concurrent.TimeUnit.SECONDS).use { sandbox ->
            val bindingMs = (android.os.SystemClock.elapsedRealtimeNanos() - connectionStart) / 1_000_000.0
            repeat(3) { sample ->
                val setupStart = android.os.SystemClock.elapsedRealtimeNanos()
                val settings = QuickJsIsolateParameters().apply {
                    maxHeapSizeBytes = ScriptRuntime.MAX_HEAP_BYTES
                    maxEvaluationReturnSizeBytes = ScriptRuntime.MAX_RESULT_BYTES
                }
                sandbox.createIsolate(settings).use { isolate ->
                    val setupMs = (android.os.SystemClock.elapsedRealtimeNanos() - setupStart) / 1_000_000.0
                    val loadStart = android.os.SystemClock.elapsedRealtimeNanos()
                    isolate.evaluateJavaScriptAsync(plugin + "\n;'loaded';").get(10, java.util.concurrent.TimeUnit.SECONDS)
                    val loadMs = (android.os.SystemClock.elapsedRealtimeNanos() - loadStart) / 1_000_000.0
                    val result = isolate.evaluateJavaScriptAsync(fixture).get(20, java.util.concurrent.TimeUnit.SECONDS)
                    InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                        putString("stream", "Engine benchmark sample=$sample bindingMs=$bindingMs isolateMs=$setupMs pluginLoadMs=$loadMs result=$result\n")
                    })
                }
            }
        }
    }

    @Test
    fun slowArtworkCannotBlockSourceApiRequests() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "source-network-lanes-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val policy = ScriptNetworkPolicy(listOf("api.example.com", "images.example.com"))
        val entered = java.util.concurrent.CountDownLatch(2)
        val release = java.util.concurrent.CountDownLatch(1)
        val field = ScriptNetworkPolicy::class.java.getDeclaredField("client").apply { isAccessible = true }
        val original = field.get(policy) as okhttp3.OkHttpClient
        field.set(policy, original.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            if (request.url.host == "images.example.com") {
                entered.countDown()
                check(release.await(15, java.util.concurrent.TimeUnit.SECONDS))
            }
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                .body("fixture".toResponseBody()).build()
        }.build())
        val artwork = (1..4).map { index ->
            async(Dispatchers.IO) { policy.artwork("https://images.example.com/$index", directory) }
        }
        try {
            assertTrue("Both slow artwork requests must be in flight", entered.await(10, java.util.concurrent.TimeUnit.SECONDS))
            val start = android.os.SystemClock.elapsedRealtime()
            val response = kotlinx.coroutines.withTimeoutOrNull(3_000) {
                policy.request(JsonObject().apply { addProperty("url", "https://api.example.com/feed") })
            }
            val elapsed = android.os.SystemClock.elapsedRealtime() - start
            InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
                putString("stream", "Source API with two stalled covers elapsedMs=$elapsed completed=${response != null}\n")
            })
            assertNotNull("Slow covers must not occupy source API admission", response)
            assertEquals("fixture", response!!.get("body").asString)
        } finally {
            release.countDown()
            artwork.forEach { it.cancelAndJoin() }
            field.set(policy, original)
            directory.deleteRecursively()
        }
    }

    @Test
    fun catalogFirstPagesReuseCompleteIndexesWithoutWholeCollectionWarmup() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.cacheDir, "catalog-first-page-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val manifest = PluginManifest.parse("""{"id":"org.meilox.first-page-fixture","name":"Catalog fixture","author":"Tests",
            "version":"1","apiVersion":2,"catalogBatchSize":1000,
            "capabilities":["catalog.track","catalog.tracks","playlist.get","playlist.tracks","album.get","album.tracks","account.get","library.likedTracks"],
            "permissions":{"network":["api.example.com"]}}""")
        File(directory, "index.js").writeText("""var plugin={onResponse:function(op,r){return JSON.parse(r.body);}};
            ['catalog.track','catalog.tracks','playlist.get','playlist.tracks','album.get','album.tracks','account.get','library.likedTracks'].forEach(function(op){
                plugin[op]=function(p){return {request:{url:'https://api.example.com/'+op,method:'POST',body:JSON.stringify(p)}};};
            });globalThis.sourcePlugin=plugin;""")
        val provider = ScriptMusicProvider(manifest, directory, ScriptRuntime(context), true, emptyMap(), { true },
            { emptyMap() }, { emptyMap() }, {}, { fail("A valid catalog operation must not disable its source") }, 0)
        val calls = mutableListOf<Pair<String, JsonObject>>()
        val gson = com.google.gson.Gson()
        fun track(id: String) = mapOf("trackId" to id, "title" to "Track $id", "artists" to listOf("Fixture"), "durationMs" to 1000)
        val policy = ScriptMusicProvider::class.java.getDeclaredField("network").apply { isAccessible = true }.get(provider) as ScriptNetworkPolicy
        val field = ScriptNetworkPolicy::class.java.getDeclaredField("client").apply { isAccessible = true }
        val original = field.get(policy) as okhttp3.OkHttpClient
        try {
            field.set(policy, original.newBuilder().addInterceptor { chain ->
                val request = chain.request()
                val operation = request.url.encodedPath.removePrefix("/")
                val buffer = Buffer(); checkNotNull(request.body).writeTo(buffer)
                val params = com.google.gson.JsonParser.parseString(buffer.readUtf8()).asJsonObject
                calls += operation to params
                val limit = params.get("metadataLimit")?.asInt ?: 30
                val ids = (1..3000).map { "p$it" }
                val albumIds = (1..90).map { "a$it" } + "a1"
                val result: Any = when (operation) {
                    "playlist.get", "library.likedTracks" -> mapOf("playlistId" to (params.get("playlistId")?.asString ?: "liked"),
                        "title" to "Playlist", "trackCount" to ids.size, "trackIds" to ids, "tracks" to ids.take(limit).map(::track))
                    "account.get" -> mapOf("accountId" to "fixture-account", "displayName" to "Fixture")
                    "catalog.tracks" -> params.getAsJsonArray("trackIds").map { track(it.asString) }
                    "album.get" -> when (params.get("albumId").asString) {
                        "legacy" -> mapOf("albumId" to "legacy", "title" to "Legacy", "trackCount" to 1)
                        "partial" -> mapOf("albumId" to "partial", "title" to "Invalid partial index", "trackCount" to 2, "trackIds" to listOf("a1"))
                        else -> mapOf("albumId" to "album", "title" to "Album", "trackCount" to albumIds.size,
                            "trackIds" to albumIds, "tracks" to albumIds.take(limit).map(::track))
                    }
                    "album.tracks" -> mapOf("items" to listOf(track("legacy-song")), "hasMore" to false)
                    else -> error("Unexpected catalog operation: $operation")
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                    .body(gson.toJson(result).toResponseBody()).build()
            }.build())
            withTimeout(30_000) {
                val playlist = PlaylistRef(provider.id, "playlist")
                val first = provider.playlistTracks(playlist, PageRequest(limit = 30))
                assertEquals("playlist.get", calls.first().first)
                assertEquals(1, calls.first().second.get("metadataLimit").asInt)
                assertEquals((1..30).map { "p$it" }, first.items.map { it.ref.trackId })
                assertEquals(2, calls.size)
                assertEquals("catalog.tracks", calls.last().first)
                provider.playlist(playlist)
                assertEquals(2, calls.size)
                assertEquals(3000, checkNotNull(provider.completeTrackIds("playlist")).ids.size)
                assertEquals(2, calls.size)
                val next = provider.playlistTracks(playlist, PageRequest(offset = 30, limit = 30, cursor = first.nextCursor))
                assertEquals((31..60).map { "p$it" }, next.items.map { it.ref.trackId })
                assertEquals(30, calls.last().second.getAsJsonArray("trackIds").size())
                assertEquals(2, calls.count { it.first == "catalog.tracks" })
                provider.library(LibraryCollection.LIKED_TRACKS, PageRequest(limit = 30))
                assertEquals(30, calls.last { it.first == "library.likedTracks" }.second.get("metadataLimit").asInt)
                val album = AlbumRef(provider.id, "album")
                provider.album(album)
                assertEquals(30, calls.last().second.get("metadataLimit").asInt)
                val before = calls.size
                provider.albumTracks(album, PageRequest(limit = 30))
                assertEquals(before, calls.size)
                val page2 = provider.albumTracks(album, PageRequest(offset = 30, limit = 30, cursor = "30"))
                assertEquals((31..60).map { "a$it" }, page2.items.map { it.ref.trackId })
                assertEquals("catalog.tracks", calls.last().first)
                val repeatPageCount = calls.size
                provider.albumTracks(album, PageRequest(offset = 30, limit = 30, cursor = "30"))
                assertEquals(repeatPageCount, calls.size)
                assertEquals("a1", provider.albumTracks(album, PageRequest(offset = 90, limit = 30, cursor = "90")).items.single().ref.trackId)
                provider.albumTracks(album, PageRequest(limit = 30, refresh = true))
                provider.album(album)
                assertEquals(2, calls.count { it.first == "album.get" })
                assertEquals(0, calls.count { it.first == "album.tracks" })
                val legacy = AlbumRef(provider.id, "legacy")
                provider.album(legacy)
                assertEquals("legacy-song", provider.albumTracks(legacy, PageRequest(limit = 30)).items.single().ref.trackId)
                assertEquals(1, calls.count { it.first == "album.tracks" })
                try { provider.album(AlbumRef(provider.id, "partial")); fail("Partial indexes must not truncate albums") }
                catch (error: SourceException) { assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code) }
            }
        } finally {
            field.set(policy, original)
            provider.enabled = false
            directory.deleteRecursively()
        }
    }

    @Test
    fun explicitlyEnabledLargeArtworkDownloadsAndDecodesThroughTheHostImagePath() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sourceArtworkLive") == "true")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val router = dagger.hilt.android.EntryPointAccessors.fromApplication(context,
            com.ljyh.mei.playback.DownloadSourceEntryPoint::class.java).sourceRouter()
        withTimeout(20_000) { router.registry.awaitInitialized() }
        val source = router.registry.requireProvider(ProviderIds.NETEASE) as ScriptMusicProvider
        val revision = source.accountRevision.value
        val track = checkNotNull(source.getTrack(TrackRef(source.id, "3451609995")))
        assertTrue("The installed source must return a host-owned cover", SourceArtworkRegistry.owns(track.artworkUrl))
        val uri = SourceArtworkRegistry.resolve(track.artworkUrl)
        val file = File(java.net.URI(uri))
        assertTrue("The reported original cover exceeds the former 16 MiB limit", file.length() > 16L * 1024 * 1024)
        val request = coil3.request.ImageRequest.Builder(context).data(track.artworkUrl).size(512).build()
        val result = context.imageLoader.execute(request)
        assertTrue("The player/notification image pipeline must decode the cover: $result", result is coil3.request.SuccessResult)
        assertEquals("The second load must reuse the cached file", uri, SourceArtworkRegistry.resolve(track.artworkUrl))
        assertEquals(revision, source.accountRevision.value)
        InstrumentationRegistry.getInstrumentation().sendStatus(0, android.os.Bundle().apply {
            putString("stream", "Track 3451609995 artwork bytes=${file.length()} decoded=${result.image?.width}x${result.image?.height}\n")
        })
    }

    @Test
    fun marketplaceUpdatesAuthenticateLegacyImportsAndPreserveTransactionalOwnership() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val fixture = File(base.cacheDir, "source-updates-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val suffix = java.util.UUID.randomUUID().toString().replace("-", "")
        val context = object : android.content.ContextWrapper(base) {
            override fun getFilesDir() = File(fixture, "files").apply { mkdirs() }
            override fun getCacheDir() = File(fixture, "cache").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(fixture, "private").apply { mkdirs() }
            override fun getSharedPreferences(name: String, mode: Int) = base.getSharedPreferences("$suffix-$name", mode)
        }
        val id = "org.meilox.update-$suffix"
        val providerId = "test.update-$suffix"
        val repository = "https://github.com/Tests/Source"
        fun archive(version: String, extraNetwork: Boolean = false, title: String = "Fixture"): ByteArray {
            val output = java.io.ByteArrayOutputStream()
            ZipOutputStream(output).use { zip ->
                val manifest = """{"id":"$id","providerId":"$providerId","name":"Update fixture","author":"Tests",
                    "version":"$version","apiVersion":2,"capabilities":["catalog.track"],
                    "permissions":{"network":[${if (extraNetwork) "\"api.example.com\"" else ""}]},
                    "config":[{"key":"cookie","label":"Cookie","secret":true}]}"""
                for ((name, text) in mapOf("manifest.json" to manifest,
                    "index.js" to "globalThis.sourcePlugin={'catalog.track':function(p){return {trackId:p.trackId,title:'$title'};}};")) {
                    zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry()
                }
            }
            return output.toByteArray()
        }
        fun entry(version: String, bytes: ByteArray) = com.ljyh.mei.source.update.SourceMarketEntry(id, providerId, "Update fixture", version,
            repository, "https://raw.githubusercontent.com/Tests/Source/${"a".repeat(40)}/fixture.meisource",
            java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }, 2, "fixture.meisource")
        val first = archive("1.0.0")
        val second = archive("1.1.0")
        val expanded = archive("1.2.0", extraNetwork = true)
        var marketEntry = entry("1.0.0", first)
        var marketBytes = first
        var packageTimedOut = false
        var downloads = 0
        var offline = false
        val transport = object : com.ljyh.mei.source.update.SourceUpdateTransport {
            override suspend fun index(etag: String?): com.ljyh.mei.source.update.SourceIndexResponse {
                if (offline) throw IOException("private-market-fixture-secret")
                val json = com.google.gson.Gson().toJson(mapOf("schemaVersion" to 2, "sources" to listOf(mapOf(
                    "packageId" to id, "providerId" to providerId, "name" to "Update fixture",
                    "repository" to repository, "packagePath" to "fixture.meisource", "apiVersion" to 2), mapOf(
                    "packageId" to "org.meilox.other", "providerId" to "other.music", "name" to "Offline source",
                    "repository" to "https://github.com/Tests/Offline", "packagePath" to "other.meisource", "apiVersion" to 2))))
                return com.ljyh.mei.source.update.SourceIndexResponse(json, "fixture-etag")
            }
            override suspend fun resolve(listing: com.ljyh.mei.source.update.SourceMarketListing): com.ljyh.mei.source.update.SourceMarketEntry {
                if (listing.packageId != id) throw IOException("Unavailable source")
                if (packageTimedOut) throw SourceException(SourceErrorCode.TIMEOUT)
                return marketEntry
            }
            override suspend fun download(entry: com.ljyh.mei.source.update.SourceMarketEntry, destination: File) {
                downloads++
                destination.writeBytes(marketBytes)
            }
        }
        val registry = ProviderRegistry(emptyList())
        val manager = ScriptPluginManager(context, registry, ScriptRuntime(context))
        val work = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        val updates = com.ljyh.mei.source.update.SourceUpdateManager(context, manager, registry, transport, work)
        suspend fun inspect(bytes: ByteArray): PreparedPlugin {
            val file = File.createTempFile("update-fixture-", ".meisource", context.cacheDir)
            try { file.writeBytes(bytes); return manager.inspect(Uri.fromFile(file)) }
            finally { file.delete() }
        }
        try {
            if (InstrumentationRegistry.getArguments().getString("sourceMarketLive") == "true") {
                val live = com.ljyh.mei.source.update.SourceMarketTransport()
                val entries = com.ljyh.mei.source.update.SourceMarketIndex.parse(checkNotNull(live.index(null).json))
                    .filter { it.providerId in setOf("netease", "qqmusic") }
                assertEquals("The published market must include both maintained sources", 2, entries.size)
                for (listing in entries) {
                    val download = File.createTempFile("market-live-", ".meisource", context.cacheDir)
                    var checked: PreparedPlugin? = null
                    try {
                        val entry = live.resolve(listing)
                        live.download(entry, download)
                        checked = manager.inspect(Uri.fromFile(download))
                        assertTrue(entry.matches(checked.manifest))
                    } finally {
                        checked?.let { manager.discardPrepared(it) }
                        download.delete()
                    }
                }
                val scripts = com.ljyh.mei.source.update.CompatibilityMarket(context)
                for (entry in scripts.bundled()) {
                    val prepared = manager.inspectMarketScript(entry) { scripts.download(entry, it) }
                    try {
                        assertEquals(entry.name, prepared.manifest.name)
                        assertEquals(entry.packageId, prepared.manifest.id)
                        assertEquals(entry.version, prepared.manifest.version)
                    } finally { manager.discardPrepared(prepared) }
                }
            }
            manager.install(inspect(first), approved = true)
            manager.configure(id, mapOf("cookie" to "fixture-local-only"))
            manager.setEnabled(id, false)
            // Same IDs and version alone must never transfer repository trust.
            marketBytes = archive("1.0.0", title = "Different payload")
            marketEntry = entry("1.0.0", marketBytes)
            updates.checkNow()
            assertNull(manager.updateSnapshot(id)!!.repository)
            marketBytes = first
            marketEntry = entry("1.0.0", first)
            updates.checkNow()
            assertEquals(repository, manager.updateSnapshot(id)!!.repository)
            val adoptedDownloads = downloads
            updates.checkNow()
            assertEquals("An authenticated current payload needs no repeat download", adoptedDownloads, downloads)

            marketEntry = entry("1.1.0", second); marketBytes = second
            updates.refreshMarket()
            assertEquals("Browsing the market cannot apply an update", "1.0.0", manager.updateSnapshot(id)!!.manifest.version)
            packageTimedOut = true
            val beforeTimeout = downloads
            assertTrue("An unresolved cached entry must not trigger a startup prompt", updates.checkOnStartup().isEmpty())
            assertEquals("A cached listing is available for manual retry", marketEntry, updates.state.value.items.single().entry)
            assertEquals("A stale listing cannot trigger automatic downloads", beforeTimeout, downloads)
            assertEquals("1.0.0", manager.updateSnapshot(id)!!.manifest.version)
            packageTimedOut = false
            val revoked = manager.inspect(Uri.fromFile(File(context.cacheDir, "revoked-update.meisource").apply { writeBytes(second) }))
            try {
                manager.installMarket(revoked, marketEntry, manager.updateSnapshot(id), automatic = true, authorized = { false })
                fail("An authorization revoked while waiting must be checked inside the installation transaction")
            } catch (_: com.ljyh.mei.source.update.SourceUpdateDeferred) { }
            finally { manager.discardPrepared(revoked) }
            assertEquals("1.0.0", manager.updateSnapshot(id)!!.manifest.version)
            updates.setAutoUpdates(false)
            val offered = updates.checkOnStartup().single()
            assertEquals("1.0.0", offered.installedVersion)
            assertEquals("1.1.0", offered.version)
            assertFalse(offered.automaticallyUpdated)
            assertEquals("1.0.0", manager.updateSnapshot(id)!!.manifest.version)
            updates.setAutoUpdates(true)
            assertEquals(offered.copy(automaticallyUpdated = true), updates.checkOnStartup().single())
            assertEquals("1.1.0", manager.updateSnapshot(id)!!.manifest.version)
            assertFalse(manager.updateSnapshot(id)!!.enabled)
            assertEquals(mapOf("cookie" to "fixture-local-only"), manager.configuration(id))

            marketEntry = entry("1.2.0", expanded); marketBytes = expanded
            val needsReview = updates.checkOnStartup().single()
            assertEquals("1.2.0", needsReview.version)
            assertEquals("1.1.0", needsReview.installedVersion)
            assertFalse(needsReview.automaticallyUpdated)
            assertEquals("1.1.0", manager.updateSnapshot(id)!!.manifest.version)
            assertTrue(updates.state.value.items.single().requiresReview)
            val review = updates.prepareUpdate(id)
            assertEquals(listOf(com.ljyh.mei.source.update.SourceUpdateReviewReason.NETWORK), review.reviewReasons)
            updates.installReviewed(review)
            updates.discardPrepared(review)
            assertEquals("1.2.0", manager.updateSnapshot(id)!!.manifest.version)
            assertFalse(manager.updateSnapshot(id)!!.enabled)
            assertTrue(updates.checkOnStartup().isEmpty())

            val newer = archive("1.3.0", extraNetwork = true)
            marketEntry = entry("1.3.0", newer); marketBytes = newer
            updates.refreshMarket()
            val staleReview = updates.prepareUpdate(id)
            manager.install(inspect(newer), approved = true)
            assertNull("File imports cannot retain a previous market origin", manager.updateSnapshot(id)!!.repository)
            try { updates.installReviewed(staleReview); fail("A stale review must not replace the changed installation") }
            catch (_: SourceException) { }
            finally { updates.discardPrepared(staleReview) }

            manager.uninstall(id)
            val beforeRemovedCheck = downloads
            assertTrue(updates.checkOnStartup().isEmpty())
            assertEquals(beforeRemovedCheck, downloads)
            assertNull(manager.updateSnapshot(id))
            marketBytes = first // Deliberately does not match the registry digest.
            try { updates.prepareMarketInstall(id); fail("Transport bytes need independent hash validation") }
            catch (_: SourceException) { }
            assertNull(manager.updateSnapshot(id))
            offline = true
            updates.checkNow()
            assertEquals("暂时无法连接音源市场", updates.state.value.message)
            assertFalse(updates.state.value.message.orEmpty().contains("private-market"))
            assertTrue(File(context.cacheDir, "source-import").listFiles().isNullOrEmpty())
        } finally {
            work.coroutineContext[kotlinx.coroutines.Job]?.cancelAndJoin()
            if (manager.installed.value.any { it.manifest.id == id }) manager.uninstall(id)
            base.deleteSharedPreferences("$suffix-source-update-settings")
            fixture.deleteRecursively()
        }
    }

    @Test
    fun rapidSandboxCancellationReconnectsAndOperationExceptionsKeepTheSourceAvailable() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(context)
        val manifest = PluginManifest.parse("""{"id":"org.meilox.connection-retirement","name":"Runtime lifecycle fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["catalog.track","playback.resolve"]}""")
        val script = """globalThis.sourcePlugin={'catalog.track':function(p) {
            if(p.trackId==='broken')throw new Error('private-evaluation-fixture');
            if(p.trackId==='optional-artwork')return {trackId:p.trackId,title:'Valid catalog',artworkUrl:'https://undeclared.invalid/cover'};
            return {trackId:p.trackId,title:'Healthy source'};
        },'playback.resolve':function(){return {uri:'https://undeclared.invalid/audio.mp3',quality:'standard'};}};"""
        val directory = File(context.cacheDir, "source-runtime-retirement-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            File(directory, "index.js").writeText(script)
            val parameters = JsonObject().apply { addProperty("trackId", "healthy") }
            withTimeout(90_000) {
                repeat(6) {
                    val interrupted = launch(start = CoroutineStart.UNDISPATCHED) {
                        runtime.invoke(script, manifest, "catalog.track", parameters, emptyMap(), emptyMap(), ScriptNetworkPolicy(emptyList()))
                    }
                    yield()
                    interrupted.cancelAndJoin()
                    val healthy = runtime.invoke(script, manifest, "catalog.track", parameters, emptyMap(), emptyMap(), ScriptNetworkPolicy(emptyList()))
                    assertEquals("Healthy source", healthy.result.asJsonObject["title"].asString)
                }
                val provider = ScriptMusicProvider(manifest, directory, runtime, true, emptyMap(), { true },
                    { emptyMap() }, { emptyMap() }, {}, { fail("An ordinary JS operation error must not fail the source") }, 0)
                try { provider.getTrack(TrackRef(manifest.providerId, "broken")); fail("Expected the operation error") }
                catch (error: SourceException) {
                    assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code)
                    assertFalse(error.message.orEmpty().contains("private-evaluation-fixture"))
                    assertNull(error.cause)
                }
                assertFalse(provider.failed)
                assertEquals(SourceStatus.READY, provider.status)
                assertEquals("Healthy source", provider.getTrack(TrackRef(manifest.providerId, "healthy"))?.title)
                val withoutArtwork = provider.getTrack(TrackRef(manifest.providerId, "optional-artwork"))
                assertEquals("Valid catalog", withoutArtwork?.title)
                assertEquals("", withoutArtwork?.artworkUrl)
                assertEquals(SourceStatus.READY, provider.status)
                try { provider.resolve(TrackRef(manifest.providerId, "denied-audio"), "standard"); fail("Undeclared audio must be rejected") }
                catch (error: SourceException) { assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code) }
                assertEquals(SourceStatus.READY, provider.status)
                assertEquals("Healthy source", provider.getTrack(TrackRef(manifest.providerId, "healthy"))?.title)
                try {
                    runtime.invoke("""globalThis.sourcePlugin={'catalog.track':function(){return {error:'UNAVAILABLE',outcomeUnknown:true};}};""",
                        manifest, "catalog.track", parameters, emptyMap(), emptyMap(), ScriptNetworkPolicy(emptyList()))
                    fail("Expected the explicit business failure")
                } catch (error: SourceException) {
                    assertEquals(SourceErrorCode.UNAVAILABLE, error.code)
                    assertFalse("Scripts must not set host-only mutation ambiguity metadata", error.outcomeUnknown)
                }
            }
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun lazyArtworkSurvivesStoreRestartAndSourceUpgradeWithoutExposingItsDescriptor() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val id = "org.meilox.artwork-${java.util.UUID.randomUUID()}"
        val neighbor = "$id-artwork-other"
        val directory = File(context.cacheDir, id).apply { mkdirs() }
        val artwork = File(context.cacheDir, "source-artwork/$id")
        val registry = ProviderRegistry(emptyList())
        val firstStore = SourceArtworkStore(context, registry)
        fun provider(version: String, session: String, store: SourceArtworkStore): ScriptMusicProvider {
            val manifest = PluginManifest.parse("""{"id":"$id","name":"Artwork fixture","author":"Tests",
                "version":"$version","apiVersion":2,"capabilities":["catalog.track"],"sessionKeys":["session"],
                "permissions":{"network":["cdn.example"],"storage":true}}""")
            return ScriptMusicProvider(manifest, directory, ScriptRuntime(context), true, emptyMap(), { true },
                { emptyMap() }, { mapOf("session" to session) }, {}, { fail("Artwork must not fail the source") }, 0,
                artworkDirectory = artwork, artworkStore = store).also(registry::register)
        }
        try {
            val first = provider("1", "account-a", firstStore)
            val uri = first.featureArtwork("https://cdn.example/cover.jpg?token=fixture-private-token")
            val file = File(java.net.URI(uri))
            assertFalse(uri.contains("fixture-private-token"))
            assertFalse("Catalog registration must not download its images", file.exists())
            val restored = SourceArtworkStore(context, registry)
            assertEquals(uri, restored.acceptOwned(first, uri))
            val upgraded = provider("2", "account-a", restored)
            assertEquals(uri, restored.acceptOwned(upgraded, uri))
            val switched = provider("2", "account-b", restored)
            try { restored.acceptOwned(switched, uri); fail("A missing cover cannot reuse another account's descriptor") }
            catch (_: CancellationException) { }
            file.parentFile.mkdirs(); file.writeBytes(byteArrayOf(1, 2, 3))
            val secrets = PluginSecretStore(context)
            val neighborRecord = mapOf("url" to "https://cdn.example/other.jpg", "account" to "another-owner")
            secrets.write(neighbor, "artwork-${file.name}", neighborRecord)
            secrets.delete(id)
            assertEquals("Uninstall must not delete a package with a similar name", neighborRecord,
                secrets.read(neighbor, "artwork-${file.name}"))
            registry.unregister(switched.instanceId)
            assertEquals("Downloaded covers remain available without the source or its descriptor", uri, restored.resolve(uri))
            assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
        } finally {
            PluginSecretStore(context).delete(id)
            PluginSecretStore(context).delete(neighbor)
            artwork.deleteRecursively(); directory.deleteRecursively()
        }
    }

    @Test
    fun trackArtworkRecoversFromEvictionAndAccountChangesThroughTheCurrentCatalog() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(context)
        assumeTrue(runtime.supported)
        val suffix = java.util.UUID.randomUUID()
        val directory = File(context.cacheDir, "artwork-repair-$suffix").apply { mkdirs() }
        val fixture = object : android.content.ContextWrapper(context) {
            override fun getCacheDir() = File(directory, "cache").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(directory, "private").apply { mkdirs() }
        }
        val id = "org.meilox.artwork-repair-$suffix"
        val manifest = PluginManifest.parse("""{"id":"$id","name":"Artwork repair fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["catalog.track","feature.invoke"],
            "features":{"login":["complete"]},"sessionKeys":["session"],"concurrentReadOperations":["catalog.track"],
            "permissions":{"network":["api.example.com","cdn.example.com"],"storage":true}}""")
        val registry = ProviderRegistry(emptyList())
        val store = SourceArtworkStore(fixture, registry)
        File(directory, "index.js").writeText("""globalThis.sourcePlugin={
            'catalog.track':function(p,c){return {request:{url:'https://api.example.com/track?id='+encodeURIComponent(p.trackId)+'&session='+c.storage.session}};},
            'feature.invoke':function(p){return {result:true,storage:{session:p.parameters.session}};},
            onResponse:function(op,r){return JSON.parse(r.body);}
        };""")
        val session = java.util.concurrent.atomic.AtomicReference(mapOf("session" to "first"))
        val provider = ScriptMusicProvider(manifest, directory, runtime, true, emptyMap(), { true },
            { emptyMap() }, session::get, session::set, { fail("Artwork recovery must not fail the source") }, 0,
            artworkDirectory = File(fixture.cacheDir, "source-artwork/$id"), artworkStore = store).also(registry::register)
        val policy = ScriptMusicProvider::class.java.getDeclaredField("network").apply { isAccessible = true }
            .get(provider) as ScriptNetworkPolicy
        val field = ScriptNetworkPolicy::class.java.getDeclaredField("client").apply { isAccessible = true }
        val original = field.get(policy) as okhttp3.OkHttpClient
        val catalogCalls = java.util.concurrent.atomic.AtomicInteger()
        val imagePaths = java.util.concurrent.CopyOnWriteArrayList<String>()
        val pendingCatalog = CompletableDeferred<Unit>()
        val releaseCatalog = java.util.concurrent.CountDownLatch(1)
        val image = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+ip1sAAAAASUVORK5CYII=",
        )
        try {
            field.set(policy, original.newBuilder().addInterceptor { chain ->
                val request = chain.request()
                val body = if (request.url.host == "api.example.com") {
                    val trackId = checkNotNull(request.url.queryParameter("id"))
                    val call = catalogCalls.incrementAndGet()
                    val current = request.url.queryParameter("session")
                    if (trackId == "switching" && current == "second") {
                        pendingCatalog.complete(Unit)
                        check(releaseCatalog.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    }
                    val variant = when (trackId) {
                        "rotating" -> if (call == 4) "new" else "original"
                        "private" -> if (current == "second") "new" else "original"
                        else -> "original"
                    }
                    val responseId = if (trackId == "mismatched" && current == "second") "another-track" else trackId
                    """{"trackId":"$responseId","title":"Fixture","artworkUrl":"https://cdn.example.com/$trackId/$variant?token=fixture-private-token"}"""
                        .toResponseBody()
                } else {
                    imagePaths.add(request.url.encodedPath)
                    image.toResponseBody()
                }
                Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
                    .body(body).build()
            }.build())
            withTimeout(60_000) {
                for ((index, trackId) in listOf("stable", "rotating").withIndex()) {
                    val ref = TrackRef(provider.id, trackId)
                    val stale = checkNotNull(provider.getTrack(ref)).artworkUrl
                    val file = File(java.net.URI(stale))
                    assertFalse(stale.contains("fixture-private-token"))
                    assertFalse(file.exists())
                    assertTrue(fixture.noBackupFilesDir.resolve("source-secrets/$id-artwork-${file.name}.bin").delete())
                    assertEquals(SourceErrorCode.MISSING_PROVIDER,
                        (runCatching { store.resolve(stale) }.exceptionOrNull() as? SourceException)?.code)
                    assertEquals(SourceErrorCode.MISSING_PROVIDER,
                        (runCatching { store.resolve(stale, TrackRef("other-source", trackId)) }.exceptionOrNull() as? SourceException)?.code)
                    assertEquals(stale, provider.getTrack(ref)?.artworkUrl)
                    assertEquals(index * 2 + 1, catalogCalls.get())

                    val firstRepair = async { store.resolve(stale, ref) }
                    val secondRepair = async { store.resolve(stale, ref) }
                    val repaired = firstRepair.await()
                    assertEquals(repaired, secondRepair.await())
                    assertEquals(trackId == "stable", repaired == stale)
                    assertFalse(repaired.contains("fixture-private-token"))
                    val repairedFile = File(java.net.URI(repaired))
                    assertArrayEquals(image, repairedFile.readBytes())
                    checkNotNull(android.graphics.BitmapFactory.decodeFile(repairedFile.path)).recycle()
                    assertEquals(repaired, provider.getTrack(ref)?.artworkUrl)
                    assertEquals(repaired, store.resolve(repaired))
                    assertEquals(repaired, store.resolve(stale, ref))
                    assertEquals(index * 2 + 2, catalogCalls.get())
                }
                val refs = listOf("public", "private", "mismatched", "switching").map { TrackRef(provider.id, it) }
                val old = refs.associateWith { checkNotNull(provider.getTrack(it)).artworkUrl }
                suspend fun switchTo(account: String) {
                    provider.invokeFeature("login", "complete", JsonObject().apply { addProperty("session", account) })
                    assertEquals(account, session.get()["session"])
                }
                switchTo("second")
                val beforeRepair = catalogCalls.get()
                imagePaths.clear()
                val (publicCover, privateCover, mismatched, switching) = refs
                val oldPublic = old.getValue(publicCover)
                for (ref in listOf(null, TrackRef("other-source", publicCover.trackId))) {
                    assertEquals(SourceErrorCode.PERMISSION_DENIED,
                        (runCatching { store.resolve(oldPublic, ref) }.exceptionOrNull() as? SourceException)?.code)
                }
                assertEquals(beforeRepair, catalogCalls.get())
                assertTrue(imagePaths.isEmpty())
                for (ref in listOf(publicCover, privateCover)) {
                    val uri = old.getValue(ref)
                    val first = async { store.resolve(uri, ref) }
                    val second = async { store.resolve(uri, ref) }
                    val repaired = first.await()
                    assertEquals(repaired, second.await())
                    assertEquals(ref == publicCover, uri == repaired)
                    assertEquals(repaired, store.resolve(uri, ref))
                    assertArrayEquals(image, File(java.net.URI(repaired)).readBytes())
                }
                assertEquals(beforeRepair + 2, catalogCalls.get())
                assertEquals(listOf("/public/original", "/private/new"), imagePaths.toList())
                val wrongTrack = old.getValue(mismatched)
                assertEquals(SourceErrorCode.INVALID_RESPONSE,
                    (runCatching { store.resolve(wrongTrack, mismatched) }.exceptionOrNull() as? SourceException)?.code)
                assertEquals(SourceErrorCode.PERMISSION_DENIED,
                    (runCatching { store.resolve(wrongTrack) }.exceptionOrNull() as? SourceException)?.code)
                val pending = async { store.resolve(old.getValue(switching), switching) }
                try {
                    pendingCatalog.await()
                    switchTo("third")
                    releaseCatalog.countDown()
                    assertTrue(runCatching { pending.await() }.exceptionOrNull() is CancellationException)
                    assertEquals(listOf("/public/original", "/private/new"), imagePaths.toList())
                } finally {
                    releaseCatalog.countDown()
                    pending.cancelAndJoin()
                }
            }
        } finally {
            releaseCatalog.countDown()
            field.set(policy, original)
            provider.enabled = false
            PluginSecretStore(fixture).delete(id)
            directory.deleteRecursively()
        }
    }

    @Test
    fun cancelledLoginPublishesTheAccountRevisionAfterDurableStorageCommit() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manifest = PluginManifest.parse("""{"id":"org.meilox.login-commit","name":"Login commit fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["feature.invoke","track.like"],
            "features":{"login":["complete"]},"sessionKeys":["session"],"permissions":{"storage":true}}""")
        val directory = File(context.cacheDir, "source-login-commit-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val state = java.util.concurrent.atomic.AtomicReference(mapOf("session" to "first"))
        val committed = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        try {
            File(directory, "index.js").writeText("""globalThis.sourcePlugin = {
                'feature.invoke':function() { return {result:true,storage:{session:'second'}}; },
                'track.like':function() { return {result:true,storage:{session:'second',write:'unexpected'}}; }
            };""")
            val provider = ScriptMusicProvider(manifest, directory, ScriptRuntime(context), true, emptyMap(), { true },
                { emptyMap() }, { state.get() }, { values ->
                    state.set(values.toMap()); committed.complete(Unit)
                    check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                }, { fail("Cancelling login must not fail the source") }, 0)
            val expected = provider.accountRevision.value
            withTimeout(30_000) {
                val login = async {
                    provider.invokeFeature("login", "complete", JsonObject(), expected) {
                        throw CancellationException("The caller left after its storage commit")
                    }
                }
                try {
                    committed.await()
                    login.cancel()
                    release.countDown()
                    login.join()
                    assertNotEquals(expected, provider.accountRevision.value)
                    try { provider.setLiked(TrackRef(manifest.providerId, "song"), true, expected); fail("Old account must be rejected") }
                    catch (_: CancellationException) { }
                    assertEquals(mapOf("session" to "second"), state.get())
                    assertEquals(SourceStatus.READY, provider.status)
                } finally { release.countDown(); login.cancelAndJoin() }
            }
        } finally { release.countDown(); directory.deleteRecursively() }

    }

    @Test
    fun coreMutationsResumeFreshHostProofWithoutHoldingTheSourceOperationLock() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manifest = PluginManifest.parse("""{"id":"org.meilox.core-proof","name":"Core proof fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["catalog.track","collection.save","account.get"],"collectionTypes":["playlist"],
            "permissions":{"effects":["sdk.call","web.page"],"nativeSdks":["netease.securityHeaders"]}}""")
        val directory = File(context.cacheDir, "source-core-proof-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val registry = com.ljyh.mei.source.core.ProviderRegistry(emptyList())
        val executor = com.ljyh.mei.source.core.SourceFeatureExecutor(com.ljyh.mei.source.core.SourceRouter(registry))
        lateinit var provider: ScriptMusicProvider
        var effects = 0
        try {
            File(directory, "index.js").writeText("""globalThis.sourcePlugin = {
                'catalog.track':function(p) { return {trackId:p.trackId,title:'Concurrent catalog'}; },
                'account.get':function() { return {hostEffect:{type:'web.page',parameters:{}},continuation:{}}; },
                'collection.save':function(p) {
                    if (!p['${'$'}continuation']) return {hostEffect:{type:'sdk.call',parameters:{name:'netease.securityHeaders'}},continuation:{saved:p.saved}};
                    const reply=p['${'$'}continuation'];
                    return reply.state.saved===true && reply.effect.ok===true && reply.effect.result.checkToken==='body-proof' && reply.effect.result.headerAntiCheatToken==='header-proof';
                }
            };""")
            provider = ScriptMusicProvider(manifest, directory, ScriptRuntime(context), true, emptyMap(), { true },
                { emptyMap() }, { emptyMap() }, {}, { fail("Valid core proof must not fail the source") }, 0,
                coreExecutor = executor, coreHandler = com.ljyh.mei.source.api.SourceHostEffectHandler { _, scope ->
                    effects++
                    assertEquals("core", scope.feature)
                    assertEquals("collection.save", scope.action)
                    assertEquals("Concurrent catalog", provider.getTrack(TrackRef(manifest.providerId, "other"))?.title)
                    com.ljyh.mei.source.api.SourceHostEffectResult.Success(JsonObject().apply {
                        addProperty("checkToken", "body-proof"); addProperty("headerAntiCheatToken", "header-proof")
                    })
                })
            registry.register(provider)
            withTimeout(30_000) { provider.setSaved(com.ljyh.mei.source.api.PlaylistRef(manifest.providerId, "list"), true) }
            try { provider.accountWithoutEffects(provider.accountRevision.value); fail("Bridge metadata cannot recursively open a Web effect") }
            catch (error: SourceException) { assertEquals(SourceErrorCode.UNSUPPORTED, error.code) }
            assertEquals(1, effects)
            assertEquals(SourceStatus.READY, provider.status)
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun webProfileFollowsAccountChangesAcrossPluginOperations() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(context)
        assumeTrue(runtime.supported)
        val directory = File(context.cacheDir, "web-account-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        try {
            File(directory, "index.js").writeText("""globalThis.sourcePlugin = {
                'catalog.track': function(p) {
                    return {result:{trackId:p.trackId,title:p.trackId},storage:{session:'catalog'}};
                },
                'feature.invoke': function(p) {
                    if (p.action === 'browser' && !p.parameters['${'$'}continuation']) {
                        return {hostEffect:{type:'web.auth',parameters:{}},continuation:{}};
                    }
                    return {result:{authenticated:true},storage:{session:p.action}};
                }
            };""")
            for (declared in listOf(true, false)) {
                val manifest = PluginManifest.parse("""{"id":"org.meilox.web-account-$declared","name":"Web account","author":"Tests",
                    "version":"1","apiVersion":2,"capabilities":["catalog.track","account.get","feature.invoke"],
                    "features":{"login":["webLogin","browser"]},"sessionKeys":${if (declared) """["session"]""" else "[]"},
                    "permissions":{"storage":true,"network":["example.com"],"effects":["web.auth"]}}""")
                var storage = mapOf("session" to "initial")
                val instance = ProviderInstanceId("script:${manifest.id}:default")
                fun profile() = SourceWebProfiles.name(context, manifest.providerId, instance)
                try {
                    val provider = ScriptMusicProvider(manifest, directory, runtime, true, emptyMap(), { true },
                        { emptyMap() }, { storage }, { storage = it.toMap() }, { fail("Valid fixture must stay enabled") }, 0,
                        retireWebSession = { SourceWebProfiles.retire(context, manifest.providerId, instance) })
                    val initial = profile()
                    provider.getTrack(TrackRef(manifest.providerId, "one"))
                    val catalog = profile()
                    assertNotEquals(initial, catalog)
                    provider.getTrack(TrackRef(manifest.providerId, "two"))
                    assertEquals(catalog, profile())

                    provider.invokeFeature("login", "webLogin", JsonObject())
                    val native = profile()
                    assertNotEquals(catalog, native)
                    val registry = ProviderRegistry(listOf(provider))
                    val executor = com.ljyh.mei.source.core.SourceFeatureExecutor(com.ljyh.mei.source.core.SourceRouter(registry))
                    val login = executor.execute(provider.id, "login", "browser", allowSessionChange = true,
                        handler = SourceHostEffectHandler { effect, _ ->
                            assertEquals("web.auth", effect.type)
                            SourceHostEffectResult.Success(JsonObject())
                        })
                    assertTrue(login.asJsonObject.get("authenticated").asBoolean)
                    assertEquals("browser", storage["session"])
                    assertEquals(native, profile())
                    try {
                        executor.execute(provider.id, "login", "browser", allowSessionChange = true,
                            handler = SourceHostEffectHandler { _, _ ->
                                val browserProfile = profile()
                                provider.invokeFeature("login", "webLogin", JsonObject())
                                SourceHostEffectResult.Success(JsonObject()) {
                                    if (!SourceWebProfiles.active(context, browserProfile)) throw CancellationException()
                                }
                            })
                        fail("A completed browser request cannot reinstate a retired session")
                    } catch (_: CancellationException) { }
                    assertEquals("webLogin", storage["session"])
                } finally { SourceWebProfiles.retire(context, manifest.providerId, instance) }
            }
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun migratedNetEaseAccountStaysSignedOutAfterEditingDeviceConfiguration() = runBlocking {
        val base = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(base)
        assumeTrue(runtime.supported)
        val root = File(base.cacheDir, "account-upgrade-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val context = object : android.content.ContextWrapper(base) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
        }
        try {
            val secrets = PluginSecretStore(context)
            val id = BundledSourceProvisioner.NETEASE_ID
            secrets.write(id, "config", mapOf("cookie" to "MUSIC_U=fixture-account", "sessionType" to "web"))
            val archive = File(root, "netease.meisource")
            base.assets.open("music-sources/netease.meisource").use { input ->
                archive.outputStream().use { input.copyTo(it) }
            }
            val registry = ProviderRegistry(emptyList())
            val manager = ScriptPluginManager(context, registry, runtime)
            manager.install(manager.inspect(Uri.fromFile(archive)), approved = true)
            fun source() = registry.requireProvider(ProviderIds.NETEASE) as ScriptMusicProvider
            suspend fun authenticated() = source().invokeFeature("login", "sessionState", JsonObject())
                .asJsonObject.get("authenticated").asBoolean
            assertTrue(authenticated())
            assertFalse("cookie" in secrets.read(id, "config"))
            manager.configure(id, mapOf("deviceId" to "first-device"))
            assertTrue(authenticated())
            val profile = SourceWebProfiles.name(context, source().id, source().instanceId)
            assertTrue(source().invokeFeature("login", "logout", JsonObject()).asBoolean)
            assertFalse(SourceWebProfiles.active(context, profile))
            manager.configure(id, mapOf("deviceId" to "second-device"))
            assertFalse(authenticated())
            assertEquals("", secrets.read(id, "storage")["cookie"])

            manager.configure(id, mapOf("deviceId" to "second-device", "cookie" to "MUSIC_U=another-account"))
            val owner = source()
            val fallbackProfile = SourceWebProfiles.name(context, owner.id, owner.instanceId)
            manager.clearSession(owner, owner.accountRevision.value)
            assertFalse(authenticated())
            assertFalse(SourceWebProfiles.active(context, fallbackProfile))
            assertEquals(mapOf("deviceId" to "second-device"), manager.configuration(id))
        } finally { root.deleteRecursively() }
    }

    @Test
    fun removableDefaultSourcePreservesHostDataAndDoesNotReinstallItself() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = (context.applicationContext as AppContext).sourcePlugins
        manager.loadInstalled()
        val id = BundledSourceProvisioner.NETEASE_ID
        val original = manager.installed.value.firstOrNull { it.manifest.id == id }
        assumeTrue("The reviewed default source must be installed", original != null)
        val root = File(context.filesDir, "music-sources")
        val marker = File(root, ".netease-default-v1")
        val markerBefore = marker.takeIf { it.isFile }?.readBytes()
        val configuration = manager.configuration(id)
        val secrets = PluginSecretStore(context)
        val storage = secrets.read(id, "storage")
        val preferences = context.dataStore.data.first()
        val hostBefore = sourceHostDataFingerprint(context)
        val packageFile = File.createTempFile("default-source-restore-", ".meisource", context.cacheDir)
        context.assets.open("music-sources/netease.meisource").use { input -> packageFile.outputStream().use { output -> input.copyTo(output) } }
        assertTrue(BundledSourceProvisioner.matches(packageFile.readBytes()))
        val reviewedEntry = java.util.zip.ZipInputStream(packageFile.inputStream()).use { zip ->
            var script: ByteArray? = null
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "index.js") script = zip.readBytes()
            }
            script
        }
        assumeTrue("Preserve independently installed source versions", reviewedEntry != null &&
            reviewedEntry.contentEquals(File(root, "$id/index.js").readBytes()))
        var removed = false
        try {
            manager.uninstall(id)
            removed = true
            assertTrue("Default source must be removable", manager.installed.value.none { it.manifest.id == id })
            manager.loadInstalled()
            assertTrue("An explicit uninstall must survive initialization", manager.installed.value.none { it.manifest.id == id })
            assertTrue("Host preferences and queue must survive source removal", preferences == context.dataStore.data.first())
            assertTrue("Host database rows must survive source removal", hostBefore.contentEquals(sourceHostDataFingerprint(context)))
        } finally {
            if (removed) {
                // Restore the exact private session without exposing it to assertion output.
                secrets.write(id, "config", configuration)
                secrets.write(id, "storage", storage)
                val prepared = manager.inspect(Uri.fromFile(packageFile))
                try { manager.install(prepared, approved = true) }
                finally { prepared.directory.deleteRecursively() }
                if (original?.enabled == false) manager.setEnabled(id, false)
                if (markerBefore == null) marker.delete() else marker.writeBytes(markerBefore)
                assertTrue("The private source configuration must be restored", configuration == manager.configuration(id))
                assertTrue("The private source storage must be restored", storage == secrets.read(id, "storage"))
            }
            packageFile.delete()
        }
    }

    private fun sourceHostDataFingerprint(context: android.content.Context): ByteArray {
        val database = com.ljyh.mei.di.AppDatabase.getDatabase(context).openHelper.readableDatabase
        val digest = java.security.MessageDigest.getInstance("SHA-256")
        val tables = database.query("SELECT name FROM sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' ORDER BY name").use { cursor ->
            buildList { while (cursor.moveToNext()) add(cursor.getString(0)) }
        }
        for (table in tables) {
            digest.update(table.toByteArray())
            database.query("""SELECT * FROM "$table" ORDER BY rowid""").use { cursor ->
                while (cursor.moveToNext()) for (column in 0 until cursor.columnCount) {
                    val kind = cursor.getType(column)
                    val bytes = if (kind == android.database.Cursor.FIELD_TYPE_NULL) byteArrayOf()
                        else if (kind == android.database.Cursor.FIELD_TYPE_BLOB) cursor.getBlob(column)
                        else cursor.getString(column).toByteArray()
                    digest.update(kind.toByte())
                    digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array())
                    digest.update(bytes)
                }
            }
        }
        return digest.digest()
    }

    @Test
    fun malformedFavoriteResponsesKeepOtherCapabilitiesButPermissionViolationsFailClosed() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manifest = PluginManifest.parse("""{"id":"org.meilox.favorite-errors","name":"Favorite fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["catalog.track","track.like"],"permissions":{"network":["api.example.com"]}}""")
        val directory = File(context.cacheDir, "source-favorite-errors-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val failures = mutableListOf<SourceErrorCode>()
        try {
            File(directory, "index.js").writeText("""globalThis.sourcePlugin = {
                'catalog.track':function(params) {
                    if(params.trackId === 'denied') return {request:{url:'https://undeclared.example.com/private'}};
                    return {trackId:params.trackId,title:'Healthy catalog'};
                },
                'track.like':function() { return {accepted:true}; }
            };""".trimIndent())
            val provider = ScriptMusicProvider(manifest, directory, ScriptRuntime(context), enabled = true,
                configurationSnapshot = emptyMap(), isCurrent = { true }, config = { emptyMap() }, storage = { emptyMap() },
                saveStorage = {}, onFailure = { failures += it }, configurationVersion = 0)
            try { provider.setLiked(TrackRef(manifest.providerId, "song"), true); fail("Expected a malformed operation result") }
            catch (error: SourceException) { assertEquals(SourceErrorCode.INVALID_RESPONSE, error.code) }
            assertEquals(SourceStatus.READY, provider.status)
            assertFalse(provider.failed)
            assertEquals("Healthy catalog", provider.getTrack(TrackRef(manifest.providerId, "healthy"))?.title)
            assertTrue(failures.isEmpty())
            try { provider.getTrack(TrackRef(manifest.providerId, "denied")); fail("Expected a network permission rejection") }
            catch (error: SourceException) { assertEquals(SourceErrorCode.PLUGIN, error.code) }
            assertTrue(provider.failed)
            assertEquals(listOf(SourceErrorCode.PLUGIN), failures)
        } finally { directory.deleteRecursively() }
    }

    @Test
    fun queuedMutationsCheckTheAccountAfterThePreviousStorageCommit() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manifest = PluginManifest.parse("""{"id":"org.meilox.favorite-account","name":"Account fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["catalog.track","track.like","feature.invoke"],
            "features":{"login":["logout"]},"sessionKeys":["session"],"permissions":{"storage":true}}""")
        val directory = File(context.cacheDir, "source-favorite-account-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val state = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(mapOf("session" to "first"))
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        try {
            File(directory, "index.js").writeText("""globalThis.sourcePlugin = {
                'catalog.track':function(params) { return {result:{trackId:params.trackId,title:'Changed account'},storage:{session:'second'}}; },
                'track.like':function(params,context) { return {result:true,storage:{session:context.storage.session,write:'unexpected'}}; },
                'feature.invoke':function(params,context) { return {result:true,storage:{session:'',write:'unexpected'}}; }
            };""".trimIndent())
            val provider = ScriptMusicProvider(manifest, directory, ScriptRuntime(context), enabled = true,
                configurationSnapshot = emptyMap(), isCurrent = { true }, config = { emptyMap() }, storage = { state.get() },
                saveStorage = { values ->
                    entered.complete(Unit)
                    check(release.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    state.set(values.toMap())
                }, onFailure = { fail("An account replacement must not fail the provider") }, configurationVersion = 0)
            val expected = provider.accountRevision.value
            withTimeout(30_000) {
                val changingAccount = async { provider.getTrack(TrackRef(manifest.providerId, "seed")) }
                try {
                    entered.await()
                    val mutation = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                        provider.setLiked(TrackRef(manifest.providerId, "song"), true, expected)
                    }
                    val feature = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                        provider.invokeFeature("login", "logout", JsonObject(), expected, null)
                    }
                    try {
                        release.countDown()
                        assertNotNull(changingAccount.await())
                        try { mutation.await(); fail("Expected the queued mutation to cancel") }
                        catch (_: CancellationException) { }
                        try { feature.await(); fail("Expected the queued session mutation to cancel") }
                        catch (_: CancellationException) { }
                        assertNotEquals(expected, provider.accountRevision.value)
                        assertEquals(mapOf("session" to "second"), state.get())
                        assertEquals(SourceStatus.READY, provider.status)
                    } finally { mutation.cancelAndJoin(); feature.cancelAndJoin() }
                } finally { release.countDown(); changingAccount.cancelAndJoin() }
            }
        } finally { release.countDown(); directory.deleteRecursively() }
        val rotatedManifest = PluginManifest.parse("""{"id":"org.meilox.read-account","name":"Read account fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["account.get","library.createdPlaylists","playlist.get","playlist.tracks"],
            "sessionKeys":["session"],"permissions":{"storage":true}}""")
        val rotatedDirectory = File(context.cacheDir, "source-read-account-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val rotatedStorage = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(mapOf("session" to "first"))
        try {
            File(rotatedDirectory, "index.js").writeText("""globalThis.sourcePlugin = {
                'account.get':function() { return {result:{accountId:'verified',displayName:'Verified'},storage:{session:'second'}}; },
                'library.createdPlaylists':function() { return {error:'AUTH_EXPIRED'}; },
                'playlist.get':function() { return {result:{playlistId:'playlist',title:'Playlist',trackIds:['one','two'],
                    tracks:[{trackId:'one',title:'First'}]}}; },
                'playlist.tracks':function() { return {result:{items:[{trackId:'two',title:'Paged second'}],hasMore:false}}; }
            };""".trimIndent())
            val provider = ScriptMusicProvider(rotatedManifest, rotatedDirectory, ScriptRuntime(context), enabled = true,
                configurationSnapshot = emptyMap(), isCurrent = { true }, config = { emptyMap() }, storage = { rotatedStorage.get() },
                saveStorage = { rotatedStorage.set(it.toMap()) }, onFailure = { fail("A rejected account must not fail the provider") }, configurationVersion = 0)
            val expected = provider.accountRevision.value
            try { provider.library(LibraryCollection.CREATED_PLAYLISTS, PageRequest()); fail("Expected authentication failure") }
            catch (error: SourceException) { assertEquals(SourceErrorCode.AUTH_EXPIRED, error.code) }
            assertNotEquals(expected, provider.accountRevision.value)
            assertNull(provider.platformConfiguration()["userId"])
            val playlist = PlaylistRef(rotatedManifest.providerId, "playlist")
            assertEquals(listOf("one", "two"), provider.completeTrackIds(playlist.playlistId)?.ids?.map { it.trackId })
            assertEquals("Paged second", provider.playlistTracks(playlist, PageRequest(offset = 1, limit = 1)).items.single().title)
            assertEquals(SourceStatus.READY, provider.status)
        } finally { rotatedDirectory.deleteRecursively() }

    }

    @Test
    fun concurrentOperationsReadStorageOnlyAfterThePreviousCommit() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manifest = PluginManifest.parse("""{"id":"org.meilox.storage-test","name":"Storage fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["catalog.track"],"permissions":{"storage":true}}""")
        val directory = File(context.cacheDir, "source-storage-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val state = java.util.concurrent.atomic.AtomicReference<Map<String, String>>(emptyMap())
        val firstCommit = java.util.concurrent.atomic.AtomicBoolean(true)
        val commitEntered = CompletableDeferred<Unit>()
        val releaseCommit = java.util.concurrent.CountDownLatch(1)
        try {
            File(directory, "index.js").writeText("""globalThis.sourcePlugin = {'catalog.track':function(params, context) {
                return {result:{trackId:params.trackId,title:'Storage fixture'},
                    storage:{counter:String(Number(context.storage.counter || '0') + 1)}};
            }};""".trimIndent())
            val provider = ScriptMusicProvider(manifest, directory, ScriptRuntime(context), enabled = true,
                configurationSnapshot = emptyMap(), isCurrent = { true }, config = { emptyMap() }, storage = { state.get() },
                saveStorage = { values ->
                    if (firstCommit.compareAndSet(true, false)) {
                        commitEntered.complete(Unit)
                        check(releaseCommit.await(10, java.util.concurrent.TimeUnit.SECONDS))
                    }
                    state.set(values.toMap())
                }, onFailure = { fail("Valid storage updates must not fail") }, configurationVersion = 0)
            withTimeout(30_000) {
                val first = async { provider.getTrack(TrackRef(manifest.providerId, "first")) }
                try {
                    commitEntered.await()
                    // Start inside the provider's dispatcher so this call reaches its first suspension
                    // before the earlier commit is released, without timing a JavaScript busy loop.
                    val second = async(Dispatchers.IO, start = CoroutineStart.UNDISPATCHED) {
                        provider.getTrack(TrackRef(manifest.providerId, "second"))
                    }
                    try {
                        releaseCommit.countDown()
                        assertEquals("first", first.await()?.ref?.trackId)
                        assertEquals("second", second.await()?.ref?.trackId)
                        assertEquals("2", state.get()["counter"])
                    } finally { second.cancelAndJoin() }
                } finally {
                    releaseCommit.countDown()
                    first.cancelAndJoin()
                }
            }
        } finally { releaseCommit.countDown(); directory.deleteRecursively() }
    }

    @Test
    fun revokedInvocationsCannotSendAnotherRequestOrStartAfterWaitingForTheSandbox() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(context)
        val manifest = PluginManifest.parse("""{"id":"org.meilox.revision-test","name":"Revision fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["track.like"],"permissions":{"network":["api.example.com"]}}""")
        val network = ScriptNetworkPolicy(manifest.permissions.network)
        val script = """globalThis.sourcePlugin = {
            'track.like': function() { return {request:{url:'https://api.example.com/session'}}; },
            onResponse: function() { return {request:{url:'https://api.example.com/like',method:'POST',body:'liked=true'}}; }
        };""".trimIndent()
        val gate = PluginRevisionGate()
        val revision = gate.change { it }
        val sentMethods = mutableListOf<String>()
        try {
            runtime.invoke(script, manifest, "track.like", JsonObject(), emptyMap(), emptyMap(), request = { request ->
                network.validateUrl(request["url"].asString)
                sentMethods += request["method"]?.asString ?: "GET"
                gate.change { }
                JsonObject().apply { addProperty("status", 200); addProperty("body", "session ready") }
            }, ensureCurrent = { gate.read(revision) { } })
            fail("Expected the revoked request to cancel")
        } catch (_: CancellationException) { }
        assertEquals(listOf("GET"), sentMethods)

        withTimeout(30_000) {
            val entered = List(if (runtime.concurrentExecutionSupported == true) ScriptRuntime.MAX_CONCURRENT_INVOCATIONS else 1) { CompletableDeferred<Unit>() }
            val release = CompletableDeferred<Unit>()
            val holders = entered.map { signal -> async {
                runtime.invoke(script.replace("return {request:{url:'https://api.example.com/like',method:'POST',body:'liked=true'}};", "return true;"),
                    manifest, "track.like", JsonObject(), emptyMap(), emptyMap(), request = { request ->
                        network.validateUrl(request["url"].asString)
                        signal.complete(Unit)
                        release.await()
                        JsonObject().apply { addProperty("status", 200); addProperty("body", "ready") }
                    })
            } }
            try {
                entered.forEach { it.await() }
                val queuedRevision = gate.change { it }
                var queuedRequests = 0
                val queued = async(start = CoroutineStart.UNDISPATCHED) {
                    runtime.invoke(script, manifest, "track.like", JsonObject(), emptyMap(), emptyMap(), request = {
                        queuedRequests++
                        fail("A revoked queued operation must not perform networking")
                        JsonObject()
                    }, ensureCurrent = { gate.read(queuedRevision) { } })
                }
                gate.change { }
                release.complete(Unit)
                holders.forEach { assertTrue(it.await().result.asBoolean) }
                try { queued.await(); fail("Expected the queued operation to cancel") }
                catch (_: CancellationException) { }
                assertEquals(0, queuedRequests)
            } finally {
                release.complete(Unit)
                holders.forEach { it.cancelAndJoin() }
            }
        }
    }

    @Test
    fun transportBodyErrorsKeepTheirTypeAndTheProviderCanImmediatelyRecover() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(context)
        val manifest = PluginManifest.parse("""{"id":"org.meilox.transport-test","name":"Transport fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["catalog.track"],"permissions":{"network":["api.example.com"],"storage":true}}""")
        val policy = ScriptNetworkPolicy(manifest.permissions.network)
        val failures = listOf(IOException("private source URL") to SourceErrorCode.NETWORK,
            SocketTimeoutException("private source timeout") to SourceErrorCode.TIMEOUT)
        val requestScript = """globalThis.sourcePlugin = {'catalog.track':function() {
            return {request:{url:'https://api.example.com/binary',responseEncoding:'base64'}};
        }};""".trimIndent()
        for ((failure, expected) in failures) {
            try {
                runtime.invoke(requestScript, manifest, "catalog.track", JsonObject(), emptyMap(), emptyMap(), request = { request ->
                    policy.validateUrl(request["url"].asString)
                    failingResponse(failure).use { policy.responsePayload(it, policy.responseEncoding(request)) }
                })
                fail("Expected a typed body read failure")
            } catch (error: SourceException) { assertEquals(expected, error.code) }
        }
        val directory = File(context.cacheDir, "source-transport-${java.util.UUID.randomUUID()}").apply { mkdirs() }
        val failureCodes = mutableListOf<SourceErrorCode>()
        try {
            File(directory, "index.js").writeText("""globalThis.sourcePlugin = {'catalog.track':function(params) {
                if(params.trackId === 'oversized') return {trackId:'oversized',title:'x'.repeat(300000)};
                if(params.trackId === 'storage') return {result:{trackId:'storage',title:'Fixture'},storage:{large:'x'.repeat(65536)}};
                if(params.trackId !== 'healthy') return {error:params.trackId};
                return {trackId:'healthy',title:'Recovered source'};
            }};""".trimIndent())
            val provider = ScriptMusicProvider(manifest, directory, runtime, enabled = true,
                configurationSnapshot = emptyMap(), isCurrent = { true }, config = { emptyMap() }, storage = { emptyMap() },
                saveStorage = {}, onFailure = { failureCodes += it }, configurationVersion = 0)
            val cases = failures.map { it.second.name to it.second } + listOf(
                "oversized" to SourceErrorCode.INVALID_RESPONSE, "storage" to SourceErrorCode.INVALID_RESPONSE)
            for ((trackId, expected) in cases) {
                try { provider.getTrack(TrackRef(manifest.providerId, trackId)); fail("Expected a bounded operation failure") }
                catch (error: SourceException) { assertEquals(expected, error.code) }
                assertEquals(SourceStatus.READY, provider.status)
                assertFalse(provider.failed)
                assertEquals("Recovered source", provider.getTrack(TrackRef(manifest.providerId, "healthy"))?.title)
            }
            assertTrue(failureCodes.isEmpty())
        } finally { directory.deleteRecursively() }
    }

    private fun failingResponse(failure: Exception): Response {
        val source = object : Source {
            override fun read(sink: Buffer, byteCount: Long): Long = throw failure
            override fun timeout(): Timeout = Timeout.NONE
            override fun close() = Unit
        }.buffer()
        return Response.Builder().request(Request.Builder().url("https://api.example.com/binary").build())
            .protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(object : ResponseBody() {
                override fun contentType(): okhttp3.MediaType? = null
                override fun contentLength() = -1L
                override fun source() = source
            }).build()
    }

    @Test
    fun isolatedEvaluationsReceiveFreshEntropyAndBinaryResponsesWithoutAnObjectBridge() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(context)
        val manifest = PluginManifest.parse("""{"id":"org.meilox.entropy-test","name":"Entropy fixture","author":"Tests",
            "version":"1","apiVersion":2,"capabilities":["catalog.track"],"permissions":{"network":["api.example.com"]}}""")
        val bytes = byteArrayOf(0, 0xff.toByte(), 0xc3.toByte(), 0x28)
        val network = ScriptNetworkPolicy(manifest.permissions.network)
        val script = """globalThis.sourcePlugin = {
            'catalog.track': function(params, context) {
                return {request:{url:'https://api.example.com/binary',responseEncoding:'base64'},
                    state:{pools:[context.secureRandomBase64]}};
            },
            onResponse: function(operation, response, state, context) {
                var pools = state.pools.concat([context.secureRandomBase64]);
                if (pools.length < 3) return {
                    request:{url:'https://api.example.com/binary',responseEncoding:'base64'}, state:{pools:pools}};
                return {pools:pools,body:response.body,bodyBase64:response.bodyBase64,
                    isolated:typeof Android === 'undefined' && typeof Java === 'undefined'};
            }
        };""".trimIndent()
        var responses = 0
        val result = runtime.invoke(script, manifest, "catalog.track", JsonObject(), emptyMap(), emptyMap(), request = { request ->
            responses++
            network.validateUrl(request["url"].asString)
            val encoding = network.responseEncoding(request)
            Response.Builder().request(Request.Builder().url(request["url"].asString).build())
                .protocol(Protocol.HTTP_1_1).code(200).message("Fixture").body(bytes.toResponseBody()).build().use {
                    network.responsePayload(it, encoding)
                }
        }).result.asJsonObject
        val pools = result["pools"].asJsonArray.map { it.asString }
        assertEquals(2, responses)
        assertEquals(3, pools.distinct().size)
        pools.forEach { assertEquals(256, Base64.getDecoder().decode(it).size) }
        assertEquals("", result["body"].asString)
        assertArrayEquals(bytes, Base64.getDecoder().decode(result["bodyBase64"].asString))
        assertTrue(result["isolated"].asBoolean)
    }

    @Test
    fun packageInspectionAcceptsOnlyBoundedRootLegalText() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val manager = ScriptPluginManager(context, ProviderRegistry(emptyList()), ScriptRuntime(context))
        val manifest = """{"id":"org.meilox.legal-test","name":"Legal fixture","author":"Tests",
            "version":"1","apiVersion":1,"capabilities":["catalog.track"]}""".toByteArray()
        val script = "globalThis.sourcePlugin={'catalog.track':function(){return null;}};".toByteArray()
        val legal = mapOf("LICENSE" to "MIT License\n".toByteArray(), "NOTICE" to "Cryptography notices\n".toByteArray())
        suspend fun inspect(extra: Map<String, ByteArray>): PreparedPlugin {
            val file = File.createTempFile("source-legal-", ".meisource", context.cacheDir)
            try {
                ZipOutputStream(file.outputStream()).use { zip ->
                    (mapOf("manifest.json" to manifest, "index.js" to script) + extra).forEach { (name, value) ->
                        zip.putNextEntry(ZipEntry(name)); zip.write(value); zip.closeEntry()
                    }
                }
                return manager.inspect(Uri.fromFile(file))
            } finally { file.delete() }
        }
        val prepared = inspect(legal)
        try {
            assertEquals("MIT License\n", File(prepared.directory, "LICENSE").readText())
            assertEquals("index.js", prepared.manifest.entry)
        } finally { prepared.directory.deleteRecursively() }
        for (invalid in listOf(mapOf("helper.js" to script), mapOf("nested/LICENSE" to legal.getValue("LICENSE")),
            mapOf("LICENSE" to byteArrayOf(0xff.toByte())), mapOf("NOTICE" to ByteArray(64 * 1024 + 1)))) {
            try { inspect(invalid).directory.deleteRecursively(); fail("Expected package rejection") }
            catch (error: SourceException) { assertEquals(SourceErrorCode.PLUGIN, error.code) }
        }
    }

    @Test
    fun runawayCodeAndUndeclaredNetworkCannotEscapeTheSandbox() = runBlocking {
        assumeTrue(com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val runtime = ScriptRuntime(context)
        val manifest = PluginManifest.parse("""{"id":"org.meilox.runtime-test","name":"Runtime fixture","author":"Tests",
            "version":"1","apiVersion":1,"capabilities":["catalog.track"]}""")
        val params = com.google.gson.JsonObject().apply { addProperty("trackId", "fixture") }
        val network = ScriptNetworkPolicy(emptyList())
        try {
            runtime.invoke("while (true) {}", manifest, "catalog.track", params, emptyMap(), emptyMap(), network)
            fail("Expected runaway code to be terminated")
        } catch (error: SourceException) { assertEquals(SourceErrorCode.TIMEOUT, error.code) }
        try {
            runtime.invoke("""globalThis.sourcePlugin = {'catalog.track': function () {
                return {request: {url: 'https://127.0.0.1/private'}};
            }};""", manifest, "catalog.track", params, emptyMap(), emptyMap(), network)
            fail("Expected undeclared network rejection")
        } catch (error: SourceException) { assertEquals(SourceErrorCode.PLUGIN, error.code) }
        val healthy = runtime.invoke("globalThis.sourcePlugin = {'catalog.track': function () { return null; }};",
            manifest, "catalog.track", params, emptyMap(), emptyMap(), network)
        assertTrue(healthy.result.isJsonNull)
    }

    @Test
    fun importedScriptSearchDetailsFallbackAndAudioUseTheRealSandbox() = runBlocking {
        assumeTrue("The bundled QuickJS engine must be available", com.ljyh.mei.source.script.ScriptRuntime(InstrumentationRegistry.getInstrumentation().targetContext).supported)
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val origin = object : MusicProvider, PlaybackCapability {
            override val id = "test.unavailable-origin"
            override val displayName = "Unavailable fixture"
            override val capabilities = setOf(SourceCapability.PLAYBACK)
            override suspend fun resolve(ref: TrackRef, requestedQuality: String): AudioResource = throw SourceException(SourceErrorCode.UNAVAILABLE)
        }
        val registry = ProviderRegistry(listOf(origin))
        val manager = ScriptPluginManager(context, registry, ScriptRuntime(context))
        manager.loadInstalled()
        assumeTrue("Keep any existing user-installed fixture intact", manager.installed.value.none { it.manifest.id == "org.meilox.mock" })
        val packageFile = File(context.cacheDir, "offline-mock.meisource")
        instrumentation.context.assets.open("source-plugin/offline-mock.meisource").use { input -> packageFile.outputStream().use { output -> input.copyTo(output) } }
        try {
            val prepared = manager.inspect(Uri.fromFile(packageFile))
            assertTrue(prepared.manifest.permissions.network.isEmpty())
            val installed = manager.install(prepared, approved = true)
            assertEquals(SourceStatus.READY, installed.status)
            val plugin = registry.requireProvider(installed.manifest.providerId)
            val catalog = plugin as CatalogCapability
            val track = catalog.search("Mock Recording MeiloX SDK").items.single()
            assertEquals("demo:offline/中文 1", track.ref.trackId)
            assertEquals(track, catalog.getTrack(track.ref))
            val settings = SourceSettings(autoFallbackEnabled = true, fallbackOrder = listOf(plugin.instanceId.value))
            val resolver = PlaybackResolver(registry, { settings }, attemptTimeoutMs = 30_000)
            val originTrack = track.copy(ref = TrackRef(origin.id, "same-recording"))
            val result = resolver.resolve(originTrack, "hires")
            assertEquals(originTrack.ref, result.originTrackRef)
            assertEquals(track.ref, result.resolvedTrackRef)
            assertEquals(plugin.id, result.actualAudioProviderId)
            assertEquals("standard", result.resource.quality)
            assertTrue(result.resource.uri.startsWith("mei-source://"))
            assertTrue(result.resource.headers.isEmpty())
            val source = ScriptAudioDataSource.Factory(context).createDataSource()
            try {
                source.open(DataSpec(Uri.parse(result.resource.uri)))
                val header = ByteArray(12)
                assertEquals(12, source.read(header, 0, header.size))
                assertEquals("RIFF", header.copyOfRange(0, 4).toString(Charsets.US_ASCII))
                assertEquals("WAVE", header.copyOfRange(8, 12).toString(Charsets.US_ASCII))
                assertEquals(result.resource.uri, source.uri.toString())
            } finally { source.close() }
            manager.setEnabled(installed.manifest.id, false)
            assertNull(registry.provider(installed.manifest.providerId))
            manager.setEnabled(installed.manifest.id, true)
            assertNotNull(registry.provider(installed.manifest.providerId))
            val restored = ScriptPluginManager(context, ProviderRegistry(emptyList()), ScriptRuntime(context))
            restored.loadInstalled()
            assertTrue(restored.installed.value.any { it.manifest.id == installed.manifest.id && it.enabled })
        } finally {
            if (manager.installed.value.any { it.manifest.id == "org.meilox.mock" }) manager.uninstall("org.meilox.mock")
            packageFile.delete()
        }
    }
}
