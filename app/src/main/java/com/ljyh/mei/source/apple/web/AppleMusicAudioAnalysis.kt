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

    /** The analysis of [ref], or null when it is not a catalog song or Apple publishes none. */
    suspend fun analysis(ref: TrackRef?): AppleAudioAnalysis? {
        val id = ref?.takeIf { it.providerId == ProviderIds.APPLE_MUSIC }?.trackId?.takeIf(::isCatalogSongId)
            ?: return null
        cache[id]?.let { return it }
        if (missing.contains(id)) return null
        val analysis = fetch("/v1/catalog/%s/songs/%s/audio-analysis".format(http.storefront(), id), id)
            ?.children("data")?.firstOrNull()?.child("attributes")?.let(::parse)
        if (analysis == null) {
            if (missing.size >= MAX_CACHED) missing.clear()
            missing += id
        } else {
            if (cache.size >= MAX_CACHED) cache.clear()
            cache[id] = analysis
        }
        return analysis
    }

    /**
     * The song's catalog genre ids (relationships.genres), which the beat-matched transition gates
     * compare against. Cached like the analysis; a miss is remembered too.
     */
    suspend fun genreIds(ref: TrackRef?): Set<Int> {
        val id = ref?.takeIf { it.providerId == ProviderIds.APPLE_MUSIC }?.trackId?.takeIf(::isCatalogSongId)
            ?: return emptySet()
        genreCache[id]?.let { return it }
        if (genreMissing.contains(id)) return emptySet()
        val ids = fetch("/v1/catalog/%s/songs/%s".format(http.storefront(), id), id, mapOf("include" to "genres"))
            ?.children("data")?.firstOrNull()
            ?.child("relationships")?.child("genres")?.children("data")
            ?.mapNotNull { it.text("id")?.toIntOrNull() }
            ?.toSet()
            .orEmpty()
        if (ids.isEmpty()) {
            if (genreMissing.size >= MAX_CACHED) genreMissing.clear()
            genreMissing += id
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
            val body = fetch("/v1/catalog/%s/audio-analysis".format(storefront), chunk.first())
                ?: continue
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
            vocalActivity = attributes.children("vocalActivity").mapNotNull { row ->
                val start = row.wholeNumber("startInMilliseconds") ?: return@mapNotNull null
                val end = row.wholeNumber("endInMilliseconds") ?: return@mapNotNull null
                AppleVocalRegion(start, end, row.text("strength"))
            }.sortedBy(AppleVocalRegion::startMs),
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
    }
}
