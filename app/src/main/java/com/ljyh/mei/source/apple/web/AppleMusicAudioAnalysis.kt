package com.ljyh.mei.source.apple.web

import com.google.gson.JsonObject
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.TrackRef
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Apple Music's own audio analysis of a catalog song: tempo, beat and bar times, key, loudness and mood.
 *
 * The resource is public catalog data, so it answers with the developer token alone; a song Apple has no
 * analysis for is an ordinary miss, and the caller falls back to its own beat detection.
 */
data class AppleAudioAnalysis(
    val bpm: Double,
    val bpmBeginning: Double? = null,
    val bpmEnding: Double? = null,
    val percentDeviation: Double? = null,
    val beatsMs: LongArray = LongArray(0),
    val barsMs: LongArray = LongArray(0),
    /** Tonic and mode of the main section, for example "C minor". */
    val key: String? = null,
    val loudness: Double? = null,
    val energy: Double? = null,
    val danceability: Double? = null,
    val acousticness: Double? = null,
    val melodicness: Double? = null,
    val valence: Double? = null,
    /** Tonic and mode of the opening / closing section; Apple reports three key snapshots. */
    val keyBeginning: String? = null,
    val keyEnding: String? = null,
    val loudnessBeginning: Double? = null,
    val loudnessEnding: Double? = null,
    /** Vocal-activity regions; Apple publishes these alongside the beat grid. */
    val vocalActivity: List<AppleVocalRegion> = emptyList(),
    /**
     * Real flexml-analysis videoEvents (scale 0 beat, 1 bar, 2 segment, 3 section), when the
     * optional flexml endpoint answered. Empty means callers must use the beats/bars fallback.
     */
    val flexEvents: List<AppleFlexEvent> = emptyList(),
    /** Host AudioAnalysis.loudnessCurve (Float[] values), available with extend=loudnessCurve. */
    val loudnessCurve: List<Double> = emptyList(),
)

/** One decoded flexml-analysis videoEvents marker. */
data class AppleFlexEvent(
    val time: Double,
    val scale: Int,
    val amplitude: Double = 0.0,
)

/** One vocal-activity region from Apple's analysis (times in ms, strength bucket as published). */
data class AppleVocalRegion(
    val startMs: Long,
    val endMs: Long,
    val strength: String?,
) {
    /** 0..4 for very-low..very-high; null for a bucket this build does not know. */
    val strengthRank: Int?
        get() = when (strength?.lowercase()) {
            "very-low" -> 0
            "low" -> 1
            "medium" -> 2
            "high" -> 3
            "very-high" -> 4
            else -> null
        }
}

@Singleton
class AppleMusicAudioAnalysisSource @Inject constructor(
    private val http: AppleMusicHttp,
) {
    /** A song's analysis never changes, so a miss is remembered as well as a hit. */
    private val cache = ConcurrentHashMap<String, AppleAudioAnalysis?>()
    private val missing = ConcurrentHashMap.newKeySet<String>()
    private val genreCache = ConcurrentHashMap<String, Set<Int>>()
    private val genreMissing = ConcurrentHashMap.newKeySet<String>()
    private val spatialCache = ConcurrentHashMap<String, AppleSongSpatialInfo>()

    /** The analysis of [ref], or null when it is not a catalog song or Apple publishes none. */
    suspend fun analysis(ref: TrackRef?, cacheMiss: Boolean = true): AppleAudioAnalysis? {
        val id = ref?.takeIf { it.providerId == ProviderIds.APPLE_MUSIC }?.trackId?.takeIf(::isCatalogSongId)
            ?: return null
        cache[id]?.let { return it }
        if (missing.contains(id)) return null
        val base = fetch(
            "/v1/catalog/%s/songs/%s/audio-analysis".format(http.storefront(), id),
            id,
            mapOf("extend" to "loudnessCurve"),
        )?.children("data")?.firstOrNull()?.child("attributes")?.let(::parse)
        if (base == null) {
            // A prefetch runs a whole track ahead; a transient failure must not turn into a
            // permanent miss, so only the plan-time call remembers a miss.
            if (cacheMiss) {
                if (missing.size >= MAX_CACHED) missing.clear()
                missing += id
            }
        }
        var analysis = base
        if (base != null && base.flexEvents.isEmpty()) {
            // flexml is a separate catalog resource; the app's audio-analysis model does not
            // contain its event scores. It is public catalog data and answers with the same
            // developer token; a miss leaves the beats/bars/structure fallback in place.
            val flex = fetch(
                "/v1/catalog/%s/songs/%s/flexml-analysis".format(http.storefront(), id),
                id + ":flexml",
            )
            if (flex != null) analysis = base.copy(flexEvents = parseFlexEvents(flex))
        }
        if (analysis != null) {
            if (cache.size >= MAX_CACHED) cache.clear()
            cache[id] = analysis
        }
        return analysis
    }

    /**
     * The already-cached analysis for [ref], without starting a request. The controller's
     * emergency A1 fallback runs synchronously (main thread) when analysis has been skipped or
     * failed, so it can only use what the prefetch/plan path already fetched.
     */
    fun cachedAnalysis(ref: TrackRef?): AppleAudioAnalysis? {
        val id = ref?.takeIf { it.providerId == ProviderIds.APPLE_MUSIC }?.trackId?.takeIf(::isCatalogSongId)
            ?: return null
        return cache[id]
    }

    /** The already-cached catalog genre ids for [ref]; empty when not fetched yet. */
    fun cachedGenreIds(ref: TrackRef?): Set<Int> {
        val id = ref?.takeIf { it.providerId == ProviderIds.APPLE_MUSIC }?.trackId?.takeIf(::isCatalogSongId)
            ?: return emptySet()
        return genreCache[id].orEmpty()
    }

    /** Spatial timing and smart-transition support for a catalog song, or null when unavailable. */
    @Suppress("UNUSED_PARAMETER")
    suspend fun spatialInfo(ref: TrackRef?, cacheMiss: Boolean = true): AppleSongSpatialInfo? {
        val id = ref?.takeIf { it.providerId == ProviderIds.APPLE_MUSIC }?.trackId?.takeIf(::isCatalogSongId)
            ?: return null
        spatialCache[id]?.let { return it }
        val body = fetch(
            "/v1/catalog/%s/songs/%s".format(http.storefront(), id),
            id,
            mapOf("extend" to "spatialOffsets,supportsSmartTransitions"),
        )
        val attributes = body.children("data").firstOrNull()?.child("attributes") ?: return null
        val info = parseSongSpatialAttributes(attributes)
        // Never cache transport failures (a single transient error must neither bypass a cached
        // supportsSmartTransitions=false nor block later retries) and never cache empty shells
        // where the server ignored extend. Real supportsSmartTransitions=false IS non-null here
        // and is cached like a hit.
        if (info.supportsSmartTransitions == null && info.spatialOffsets == null) return null
        if (spatialCache.size >= MAX_CACHED) spatialCache.clear()
        spatialCache[id] = info
        return info
    }

    /** The already-cached spatial info for [ref], without starting a request. */
    fun cachedSpatialInfo(ref: TrackRef?): AppleSongSpatialInfo? {
        val id = ref?.takeIf { it.providerId == ProviderIds.APPLE_MUSIC }?.trackId?.takeIf(::isCatalogSongId)
            ?: return null
        return spatialCache[id]
    }

    /**
     * Warms the analysis and genre caches for [ref] so planning does not wait on the network.
     * A failed prefetch is not remembered as a miss, so the plan-time lookup retries it.
     */
    suspend fun prefetch(ref: TrackRef?) {
        if (ref?.providerId != ProviderIds.APPLE_MUSIC) return
        analysis(ref, cacheMiss = false)
        genreIds(ref, cacheMiss = false)
        spatialInfo(ref, cacheMiss = false)
    }

    /**
     * The song's catalog genre ids (relationships.genres), which the beat-matched transition gates
     * compare against. Cached like the analysis; a miss is remembered too.
     */
    suspend fun genreIds(ref: TrackRef?, cacheMiss: Boolean = true): Set<Int> {
        val id = ref?.takeIf { it.providerId == ProviderIds.APPLE_MUSIC }?.trackId?.takeIf(::isCatalogSongId)
            ?: return emptySet()
        genreCache[id]?.let { return it }
        if (genreMissing.contains(id)) return emptySet()
        val song = fetch("/v1/catalog/%s/songs/%s".format(http.storefront(), id), id, mapOf("include" to "genres"))
            ?.children("data")?.firstOrNull()
        val relationshipIds = song?.child("relationships")?.child("genres")?.children("data")
            ?.mapNotNull { it.text("id")?.toIntOrNull() }
            ?.filterNot { it == GENRE_ROOT_ID }
            ?.toSet()
            .orEmpty()
        // The genre relationship normally lists the song's genre chain up to the root "Music",
        // but some storefront tracks answer only that root (2026-12-17 device log: J-Pop / Anime
        // songs came back as [34] alone, leaving every BeatMatched family unmatched). Their
        // attributes still carry genre names, so map those to catalog genre ids as a fallback.
        val ids = if (relationshipIds.isNotEmpty()) {
            relationshipIds
        } else {
            song?.child("attributes").strings("genreNames")
                .mapNotNull { GENRE_IDS_BY_NAME[it] }
                .toSet()
        }
        if (ids.isEmpty()) {
            if (cacheMiss) {
                if (genreMissing.size >= MAX_CACHED) genreMissing.clear()
                genreMissing += id
            }
        } else {
            if (genreCache.size >= MAX_CACHED) genreCache.clear()
            genreCache[id] = ids
        }
        return ids
    }

    /** One request for up to [IDS_PER_REQUEST] catalog ids; ids without an analysis are simply absent. */
    suspend fun analyses(refs: List<TrackRef>): Map<String, AppleAudioAnalysis> {
        val ids = refs.mapNotNull { ref ->
            ref.takeIf { it.providerId == ProviderIds.APPLE_MUSIC }?.trackId?.takeIf(::isCatalogSongId)
        }.distinct().filterNot { missing.contains(it) || cache.containsKey(it) }
        if (ids.isEmpty()) return emptyMap()
        val storefront = http.storefront()
        val result = LinkedHashMap<String, AppleAudioAnalysis>()
        for (chunk in ids.chunked(IDS_PER_REQUEST)) {
            val body = fetch(
                "/v1/catalog/%s/audio-analysis".format(storefront),
                chunk.first(),
                mapOf("extend" to "loudnessCurve"),
            ) ?: continue
            for (row in body.children("data")) {
                val id = row.text("id") ?: continue
                val analysis = row.child("attributes")?.let(::parse) ?: continue
                result[id] = analysis
                if (cache.size >= MAX_CACHED) cache.clear()
                cache[id] = analysis
            }
        }
        return result
    }

    private suspend fun fetch(
        path: String,
        label: String,
        params: Map<String, String> = emptyMap(),
    ): JsonObject? = try {
        http.get(path, params)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: Exception) {
        Timber.tag(TAG).d("audio analysis unavailable for %s (%s)", label, failed.javaClass.simpleName)
        null
    }

    private fun parse(attributes: JsonObject): AppleAudioAnalysis? {
        val beats = attributes.child("beats") ?: return null
        val beatTimes = beats.longs("beatsInMilliseconds")
        if (beatTimes.isEmpty()) return null
        val bpm = attributes.child("bpm") ?: return null
        val main = bpm.doubleNumber("main")?.takeIf { it > 0 } ?: return null
        fun keyOf(section: String): String? = attributes.child("key")?.child(section)
            ?.let { part -> listOfNotNull(part.text("tonic"), part.text("mode")).joinToString(" ") }
            ?.takeIf(String::isNotBlank)
        val key = keyOf("main")
        return AppleAudioAnalysis(
            bpm = main,
            bpmBeginning = bpm.doubleNumber("beginning"),
            bpmEnding = bpm.doubleNumber("ending"),
            percentDeviation = bpm.doubleNumber("percentDeviation"),
            beatsMs = beatTimes.toLongArray(),
            barsMs = beats.longs("barsInMilliseconds").toLongArray(),
            key = key,
            loudness = attributes.child("loudness")?.child("main")?.doubleNumber("value"),
            energy = attributes.child("energy")?.doubleNumber("main"),
            danceability = attributes.child("danceability")?.doubleNumber("main"),
            acousticness = attributes.child("acousticness")?.doubleNumber("main"),
            melodicness = attributes.child("melodicness")?.doubleNumber("main"),
            valence = attributes.child("valence")?.doubleNumber("main"),
            keyBeginning = keyOf("beginning"),
            keyEnding = keyOf("ending"),
            loudnessBeginning = attributes.child("loudness")?.child("beginning")?.doubleNumber("value"),
            loudnessEnding = attributes.child("loudness")?.child("ending")?.doubleNumber("value"),
            vocalActivity = (
                attributes.children("vocalActivity") + attributes.children("vocalActivities")
            ).mapNotNull { row ->
                val start = row.wholeNumber("startInMilliseconds") ?: return@mapNotNull null
                val end = row.wholeNumber("endInMilliseconds") ?: return@mapNotNull null
                AppleVocalRegion(start, end, row.text("strength"))
            }.sortedBy(AppleVocalRegion::startMs),
            loudnessCurve = attributes.child("loudnessCurve")?.get("value").arrayOrNull()
                ?.mapNotNull { element ->
                    element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble
                }.orEmpty(),
        )
    }

    /** Library rows carry their own ids; only the numeric Adam id addresses a catalog song. */
    private fun isCatalogSongId(value: String): Boolean =
        value.isNotEmpty() && value.length <= MAX_ID_LENGTH && value.all { it in '0'..'9' }

    private companion object {
        const val TAG = "AppleMusic"
        const val MAX_ID_LENGTH = 32
        const val IDS_PER_REQUEST = 50
        const val MAX_CACHED = 256

        /** The catalog genre tree root ("Music"): every song's genre chain ends there. */
        const val GENRE_ROOT_ID = 34

        /**
         * Genre names -> catalog genre ids, for the song attributes fallback when the genre
         * relationship lists only the root. The names are the storefront (en-US) names of the
         * ids the BeatMatched family tables use (StrategyFamily), plus the common top-level ones.
         */
        val GENRE_IDS_BY_NAME: Map<String, Int> = mapOf(
            "Blues" to 2, "Children's Music" to 4, "Classical" to 5, "Country" to 6,
            "Electronic" to 7, "Holiday" to 8, "Jazz" to 11, "Latin" to 12, "New Age" to 13,
            "Pop" to 14, "R&B/Soul" to 15, "Soundtrack" to 16, "Dance" to 17,
            "Hip-Hop/Rap" to 18, "Worldwide" to 19, "Alternative" to 20, "Rock" to 21,
            "Christian" to 22, "Vocal" to 23, "Reggae" to 24, "J-Pop" to 27, "Anime" to 29,
            "Alte" to 41, "Amapiano" to 42, "Afro-fusion" to 44, "African Dancehall" to 45,
            "Fitness & Workout" to 50, "Karaoke" to 52, "Instrumental" to 53,
            "Wedding Music" to 1032, "House" to 1048, "Lounge" to 1054,
            "Christian Pop" to 1096, "Christian Rap" to 1097, "Contemporary Gospel" to 1100,
            "Contemporary Latin" to 1116, "Pop Latino" to 1117, "Urbano latino" to 1119,
            "Traditional Pop" to 1174, "Vocal Pop" to 1176, "Afro-Beat" to 1177,
            "Afro-Pop" to 1178, "Indian Pop" to 1185, "Baile Funk" to 1229,
            "Arabic Pop" to 1286, "Inspirational" to 100000, "EMO" to 100018,
            "Pop Punk" to 100019, "Indie Pop" to 100020, "Punjabi Pop" to 100033,
            "Malayalam" to 100035, "Kannada" to 100036, "Assamese" to 100039,
            "Bhojpuri" to 100040, "Haryanvi" to 100041, "Odia" to 100042,
            "Afro House" to 100049, "Afro Soul" to 100050, "Afrobeats" to 100051,
            "Bongo-Flava" to 100053, "Coupé-Décalé" to 100054, "Gqom" to 100055,
        )
    }
}

/** Decodes flexml-analysis videoEvents; invalid score/time entries are skipped like the target. */
internal fun parseFlexEvents(body: JsonObject): List<AppleFlexEvent> {
    val resource = body.children("data").firstOrNull { it.text("type") == "flexml-analysis" }
        ?: return emptyList()
    val video = resource.child("attributes")?.child("videoEvents") ?: return emptyList()
    val times = video.get("timeInSeconds").arrayOrNull() ?: return emptyList()
    val scores = video.get("score").arrayOrNull() ?: return emptyList()
    val count = minOf(times.size(), scores.size())
    val result = ArrayList<AppleFlexEvent>(count)
    for (index in 0 until count) {
        val timeElement = times.get(index)
        val scoreElement = scores.get(index)
        if (!timeElement.isJsonPrimitive || !timeElement.asJsonPrimitive.isNumber) continue
        if (!scoreElement.isJsonPrimitive || !scoreElement.asJsonPrimitive.isNumber) continue
        val time = timeElement.asDouble
        val score = scoreElement.asLong
        if (!time.isFinite() || score < 200L || score >= 900L || (score / 100L) % 2L != 0L) continue
        val scale = ((score / 100L - 2L) / 2L).toInt()
        val amplitude = (score % 100L) / 100.0
        result.add(AppleFlexEvent(time, scale, amplitude))
    }
    return result
}

