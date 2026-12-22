package com.ljyh.mei.source.apple.web

import com.google.gson.JsonObject
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.source.api.StationCapability
import com.ljyh.mei.source.api.StationPlayback
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.QueueAutoplayCapability
import com.ljyh.mei.source.api.QueueAutoplayResult
import com.ljyh.mei.source.apple.AppleMusicSession
import com.ljyh.mei.source.apple.AppleMusicSessionState
import java.util.Base64
import javax.inject.Inject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal fun stationStreamFormat(attributes: JsonObject?): Boolean? = when {
    attributes.flag("isLive") == true -> true
    attributes.child("playParams").text("format") == "stream" -> true
    attributes.child("playParams").text("format") == "tracks" -> false
    attributes.text("streamingRadioSubType") == "Episode" -> true
    else -> null
}

internal fun stationPathId(value: String): String = value.removePrefix("st:")
    .takeIf { APPLE_CONTENT_ID.matches(it) && it != "." && it != ".." }
    ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE)

internal fun stationSongs(body: JsonObject, mapper: AppleMusicMapper): List<Track> =
    body.children("data").mapNotNull { row ->
        if (row.text("type") !in setOf(null, "songs", "library-songs")) return@mapNotNull null
        mapper.track(row)?.takeIf { it.ref.trackId.toLongOrNull()?.let { id -> id > 0 } == true }
    }.distinctBy { it.ref }

internal fun stationAssetParams(attributes: JsonObject, stationId: String): Map<String, String> {
    val params = attributes.child("playParams")
    if (params.text("mediaKind") == "video") throw SourceException(SourceErrorCode.UNSUPPORTED)
    return buildMap {
        put("id", stationId)
        put("kind", "radioStation")
        put("format", "stream")
        params?.entrySet()?.forEach { (key, value) ->
            if (value.isJsonPrimitive && key.length in 1..64 && value.asString.length <= 2048) {
                put(key, value.asString)
            }
        }
        put("keyFormat", "web")
    }
}

internal fun stationMediaUrl(raw: String?): String? = raw?.toHttpUrlOrNull()
    ?.takeIf { it.isHttps && it.port == 443 && it.username.isEmpty() && it.password.isEmpty() }
    ?.toString()

internal fun stationLicenseBytes(response: JsonObject): ByteArray {
    val result = response.child("streaming-response").children("streaming-keys").firstOrNull()
        ?: response.children("license-responses").firstOrNull()
        ?: response
    if (listOf(response, result).any { it.text("status")?.let { status -> status != "0" } == true }) {
        throw SourceException(SourceErrorCode.PERMISSION_DENIED)
    }
    val license = result.text("license") ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE)
    return try {
        Base64.getDecoder().decode(license)
    } catch (_: IllegalArgumentException) {
        throw SourceException(SourceErrorCode.INVALID_RESPONSE)
    }
}

internal interface StationTransport {
    suspend fun stationAttributes(id: String): JsonObject?
    suspend fun stationBatch(id: String): JsonObject
    suspend fun queueAutoplay(seedIds: List<String>): JsonObject =
        throw SourceException(SourceErrorCode.UNSUPPORTED)
    suspend fun stationAssets(params: Map<String, String>, revision: String): JsonObject
    suspend fun stationLicense(server: String, body: JsonObject, revision: String): JsonObject
}

class AppleMusicStations internal constructor(
    private val http: StationTransport,
    private val mapper: AppleMusicMapper,
    private val session: AppleMusicSession,
) : StationCapability, QueueAutoplayCapability {
    @Inject constructor(http: AppleMusicHttp, mapper: AppleMusicMapper, session: AppleMusicSession) :
        this(http as StationTransport, mapper, session)

    override suspend fun nextStationTracks(stationId: String): List<Track> {
        val id = stationPathId(stationId)
        return stationSongs(http.stationBatch(id), mapper)
    }

    override suspend fun startQueueAutoplay(seed: List<TrackRef>): QueueAutoplayResult {
        val ids = seed.asSequence()
            .filter { it.providerId == ProviderIds.APPLE_MUSIC }
            .map { it.trackId }
            .filter { APPLE_CONTENT_ID.matches(it) }
            .distinct().take(10).toList()
        if (ids.isEmpty()) throw SourceException(SourceErrorCode.UNAVAILABLE)
        val results = http.queueAutoplay(ids).child("results")
        val stationId = results.child("station").text("id")
            ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        val tracks = results.children("tracks").mapNotNull { row ->
            mapper.track(row)?.takeUnless { it.isMusicVideo }
        }.distinctBy { it.ref }
        return QueueAutoplayResult(stationId, tracks)
    }

    override suspend fun nextQueueAutoplayTracks(stationId: String): List<Track> = nextStationTracks(stationId)

    override suspend fun openStation(target: SourceFeedTarget.Station): StationPlayback {
        val id = stationPathId(target.stationId)
        val owner = session.current as? AppleMusicSessionState.SignedIn
            ?: throw SourceException(SourceErrorCode.AUTH_REQUIRED)
        suspend fun songs() = StationPlayback.Songs(nextStationTracks(id).ifEmpty {
            throw SourceException(SourceErrorCode.UNAVAILABLE)
        })
        // Personal stations may only exist in the account feed.
        if (target.stream == false) return songs()
        val attributes = try {
            http.stationAttributes(id)
        } catch (error: SourceException) {
            if (error.code != SourceErrorCode.NOT_FOUND) throw error
            null
        }
        if (attributes == null) {
            if (target.stream == true) throw SourceException(SourceErrorCode.NOT_FOUND)
            return songs()
        }
        if (stationStreamFormat(attributes) != true && target.stream != true) return songs()
        val live = attributes.flag("isLive") ?: (attributes.text("streamingRadioSubType") != "Episode")
        val direct = stationMediaUrl(attributes.text("assetUrl"))
            ?: attributes.children("offers").firstNotNullOfOrNull { stationMediaUrl(it.text("hlsUrl")) }
        // Live catalog URLs do not carry the playback license endpoint. Ask the playback
        // service for the signed asset even when the catalog already exposes an HLS URL.
        // Episodes remain on their catalog URL because they use the ordinary public stream.
        val asset = if (live || direct == null) {
            try {
                val assets = http.stationAssets(stationAssetParams(attributes, id), owner.revision)
                    .child("results").children("assets")
                    .filter { stationMediaUrl(it.text("url")) != null }
                assets.firstOrNull { it.text("keyServerUrl") != null } ?: assets.firstOrNull()
            } catch (error: SourceException) {
                // A catalog URL is still useful for an unencrypted stream. Keep it as a
                // fallback for transport failures, while authentication and permission
                // failures remain visible to the caller.
                if (direct == null || error.code in setOf(
                        SourceErrorCode.AUTH_REQUIRED,
                        SourceErrorCode.AUTH_EXPIRED,
                        SourceErrorCode.PERMISSION_DENIED,
                    )
                ) throw error
                null
            }
        } else null
        val url = stationMediaUrl(asset.text("url")) ?: direct
            ?: throw SourceException(SourceErrorCode.UNAVAILABLE)
        val server = asset.text("keyServerUrl")
        return StationPlayback.Stream(
            url, live, attributes.text("name").orEmpty(), attributes.artworkUrl(1000),
            refresh = if (!live) null else suspend {
                if (session.current != owner) null else {
                    val updated = openStation(SourceFeedTarget.Station(id, true)) as? StationPlayback.Stream
                    updated?.takeIf { it.live && session.current == owner }
                }
            },
            license = if (server == null) null else { uri, challenge ->
                val body = JsonObject().apply {
                    addProperty("challenge", Base64.getEncoder().encodeToString(challenge))
                    addProperty("uri", uri)
                    addProperty("key-system", "com.widevine.alpha")
                    if (live) addProperty("event", "beats1") else addProperty("adamId", id)
                }
                stationLicenseBytes(http.stationLicense(server, body, owner.revision))
            },
        )
    }
}
