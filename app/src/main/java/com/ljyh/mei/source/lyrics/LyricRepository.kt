package com.ljyh.mei.source.lyrics

import com.google.gson.Gson
import com.google.gson.JsonParser
import com.ljyh.mei.data.model.Lyric
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.isNeteasePlaceholder
import com.ljyh.mei.data.model.qq.u.LyricResult
import com.ljyh.mei.data.model.qq.u.SearchResult
import com.ljyh.mei.data.model.toSourceTrack
import com.ljyh.mei.data.network.QQMusicUApiService
import com.ljyh.mei.data.network.Resource
import com.ljyh.mei.playback.readDownloadResponse
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceAlbum
import com.ljyh.mei.source.api.SourceArtist
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.core.SourceFeatureClient
import com.ljyh.mei.source.core.SourceRouter
import com.ljyh.mei.source.core.TrackMatcher
import com.ljyh.mei.source.script.ScriptMusicProvider
import com.ljyh.mei.source.shared.whileCurrent
import com.ljyh.mei.utils.lyric.TTMLParser
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request

private const val MaxLyricResponseBytes = 1_048_576L
private const val AmlMirrorTimeoutMillis = 3_000L

/** Public lyrics are available across sources. Private lyrics belong to the active NetEase account. */
@Singleton
class LyricRepository @Inject constructor(
    qqApi: QQMusicUApiService,
    private val sourceRouter: SourceRouter,
    private val features: SourceFeatureClient,
) {
    private val qq = QQLyricsExtension(qqApi)
    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .build()
    private val gson = Gson()
    private val matches = LinkedHashMap<TrackRef, Pair<Track, String?>>()
    private val matchMutex = Mutex()

    suspend fun searchNew(keyword: String): Resource<SearchResult> = qq.search(keyword)
    suspend fun getLyricNew(title: String, album: String, artist: String, duration: Long, id: Long): Resource<LyricResult> =
        qq.getLyrics(title, album, artist, duration, id, wordTimed = true)
    suspend fun getLyricLrc(title: String, album: String, artist: String, duration: Long, id: Long): Resource<LyricResult> =
        qq.getLyrics(title, album, artist, duration, id, wordTimed = false)

    /** Foreign numeric IDs are never sent to a lyric service as NetEase IDs. */
    suspend fun neteaseId(metadata: MediaMetadata): String? {
        nativeLyricIdentity(metadata)?.let { return it }
        val track = metadata.toSourceTrack()
        if (track.title.isBlank() || track.durationMs <= 0 || track.artists.none { it.name.isNotBlank() }) return null
        return matchMutex.withLock {
            matches[track.ref]?.takeIf { it.first == track }?.let { return@withLock it.second }
            var result: String? = null
            val artist = track.artists.joinToString(" ") { it.name }
            val queries = listOf("${track.title} $artist".trim(), track.title).distinct()
            for (query in queries) {
                val response = request(Request.Builder().url("https://interface.music.163.com/api/search/get/")
                    .post(FormBody.Builder().add("s", query).add("type", "1").add("limit", "30").add("offset", "0").build())
                    .header("Referer", "https://music.163.com/").build())
                if (response !is Resource.Success) continue
                result = matchingLyricIdentity(track, parseLyricMatches(response.data))
                if (result != null) break
            }
            if (result != null) matches[track.ref] = track to result
            while (matches.size > 32) matches.remove(matches.entries.first().key)
            result
        }
    }

    suspend fun getLyricV1(id: String, allowPrivate: Boolean): Resource<Lyric> {
        if (!positiveLyricId(id)) return Resource.Error("No lyric identity")
        val body = FormBody.Builder().add("id", id).add("cp", "false").add("tv", "0")
            .add("lv", "0").add("rv", "0").add("kv", "0").add("yv", "0").add("ytv", "0").add("yrv", "0").build()
        return when (val response = request(Request.Builder().url("https://interface.music.163.com/api/song/lyric/v1")
            .post(body).header("Referer", "https://music.163.com/").build())) {
            is Resource.Success -> {
                val lyric = try { gson.fromJson(response.data, Lyric::class.java) } catch (_: Exception) { null }
                if (lyric == null) Resource.Error("Invalid lyric response")
                else if (lyric.code != 200) Resource.Error("Lyrics unavailable")
                else if (allowPrivate && lyric.isNeteasePlaceholder()) Resource.Success(privateCloudLyric(id) ?: lyric)
                else Resource.Success(lyric)
            }
            is Resource.Error -> response
            Resource.Loading -> Resource.Loading
        }
    }

    private suspend fun privateCloudLyric(id: String): Lyric? {
        return try {
            sourceRouter.registry.awaitInitialized()
            val provider = sourceRouter.registry.provider(ProviderIds.NETEASE) as? ScriptMusicProvider ?: return null
            if (provider.localSession?.value?.authenticated != true) return null
            val revision = provider.accountRevision.value
            val bound = features.bind(provider.id, "cloud-lyrics:$id", expectedProvider = provider,
                expectedAccountRevision = revision)
            bound.whileCurrent {
                val uid = sourceRouter.account(provider.id)?.ref?.accountId?.value ?: return@whileCurrent null
                provider.cloudLyric(id, uid, revision)?.also { it.privateSession = bound }
            }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } catch (_: Exception) {
            null
        }
    }

    suspend fun getAMLLyric(id: String): Resource<String> = fetchAmlLyric(id, client)

    private suspend fun request(request: Request): Resource<String> = requestLyricText(client, request)
}

internal suspend fun fetchAmlLyric(id: String, client: OkHttpClient): Resource<String> {
    if (!positiveLyricId(id)) return Resource.Error("No lyric identity")
    suspend fun fetch(url: String): Resource<String> {
        val response = requestLyricText(client, Request.Builder().url(url).build())
        if (response !is Resource.Success) return response
        return withContext(Dispatchers.Default) {
            val parser = TTMLParser()
            val valid = parser.canParse(response.data) && runCatching {
                parser.parse(response.data).lines.any { it.end > it.start }
            }.getOrDefault(false)
            if (valid) response else Resource.Error("Invalid TTML lyric response")
        }
    }

    // Leave time for the upstream request on the preloader's shorter deadline.
    val mirror = withTimeoutOrNull(AmlMirrorTimeoutMillis) {
        fetch("https://amlldb.bikonoo.com/ncm-lyrics/$id.ttml")
    }
    return if (mirror is Resource.Success) mirror
    else fetch("https://raw.githubusercontent.com/amll-dev/amll-ttml-db/main/ncm-lyrics/$id.ttml")
}

private suspend fun requestLyricText(client: OkHttpClient, request: Request): Resource<String> =
    withContext(Dispatchers.IO) {
        try {
            readDownloadResponse(client, request) { response ->
                val body = response.body
                if (!response.isSuccessful || body == null) Resource.Error("Lyrics unavailable")
                else {
                    val source = body.source()
                    source.request(MaxLyricResponseBytes + 1L)
                    if (source.buffer.size > MaxLyricResponseBytes) Resource.Error("Invalid lyric response")
                    else Resource.Success(source.readUtf8())
                }
            }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (_: Exception) { Resource.Error("Lyric request failed") }
    }

internal fun positiveLyricId(id: String): Boolean = id.toLongOrNull()?.let { it > 0 } == true
internal fun nativeLyricIdentity(metadata: MediaMetadata): String? = metadata.trackRef
    .takeIf { it.providerId == ProviderIds.NETEASE && positiveLyricId(it.trackId) }?.trackId

internal fun matchingLyricIdentity(origin: Track, candidates: List<Track>): String? {
    if (origin.title.isBlank() || origin.artists.none { it.name.isNotBlank() } || origin.durationMs <= 0) return null
    val matcher = TrackMatcher()
    return matcher.automatic(matcher.rank(origin, candidates))?.track?.ref?.trackId
}

/** Only the public fields needed to identify a recording cross the lyric boundary. */
internal fun parseLyricMatches(json: String): List<Track> = runCatching {
    val response = JsonParser.parseString(json).asJsonObject
    if (response.get("code")?.asInt != 200) return@runCatching emptyList()
    response.getAsJsonObject("result")?.getAsJsonArray("songs")?.take(30).orEmpty().mapNotNull { element ->
        runCatching {
            val song = element.asJsonObject
            val id = song.get("id").asString.takeIf(::positiveLyricId) ?: return@runCatching null
            val artists = (song.getAsJsonArray("artists") ?: song.getAsJsonArray("ar"))?.mapNotNull { value ->
                value.asJsonObject.get("name")?.asString?.takeIf(String::isNotBlank)?.let(::SourceArtist)
            }.orEmpty()
            val title = song.get("name").asString.takeIf(String::isNotBlank) ?: return@runCatching null
            Track(TrackRef(ProviderIds.NETEASE, id), title, artists,
                SourceAlbum((song.getAsJsonObject("album") ?: song.getAsJsonObject("al"))?.get("name")?.asString.orEmpty()),
                durationMs = (song.get("duration") ?: song.get("dt"))?.asLong ?: 0)
        }.getOrNull()
    }
}.getOrDefault(emptyList())
