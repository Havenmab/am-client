package com.ljyh.mei.source.apple.engine

import app.cadence.backend.engine.media.HlsVariants
import app.cadence.backend.engine.media.MasterPlaylist
import app.cadence.backend.engine.media.QualityFamily
import app.cadence.backend.engine.media.QualityPolicy
import app.cadence.backend.engine.media.RenditionPreview
import app.cadence.backend.engine.media.RenditionSpec
import app.cadence.backend.engine.media.Track
import app.cadence.backend.engine.media.WrapperKeyClient
import com.google.gson.JsonObject
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.apple.web.AppleMusicHttp
import com.ljyh.mei.source.apple.web.child
import com.ljyh.mei.source.apple.web.children
import com.ljyh.mei.source.apple.web.integerNumber
import com.ljyh.mei.source.apple.web.text
import com.ljyh.mei.source.apple.web.wholeNumber

/**
 * The catalogue facts the audio pipeline needs, read the same way for streaming and for a download:
 * which encrypted HLS master a track has, what a host quality name asks the engine for, and what the
 * engine's answer is called in the host's vocabulary.
 */
internal object AppleCatalog {
    private const val SONG_PATH = "/v1/catalog/%s/songs/%s"

    /**
     * The attributes of [trackId]. `enhancedHls` only comes back when the request asks for the extended
     * asset URLs, and the URL itself is read fresh every time: the catalogue's copy is tokenised and
     * expires, after which the CDN answers 403.
     */
    suspend fun attributes(http: AppleMusicHttp, trackId: String): JsonObject {
        val root = http.get(
            SONG_PATH.format(http.storefront(), trackId),
            mapOf("extend" to "extendedAssetUrls"),
        )
        return root.children("data").firstOrNull()?.child("attributes")
            ?: throw SourceException(SourceErrorCode.NOT_FOUND, "Track is missing from the catalog")
    }

    fun enhancedHls(attributes: JsonObject): String? =
        attributes.child("extendedAssetUrls")?.text("enhancedHls")

    /**
     * The plain AAC rendition of a track Apple serves as lossy stereo only: such a track has no
     * encrypted master, and this is the best it offers. Null when the track offers none.
     */
    fun lossyUrl(attributes: JsonObject): String? {
        val assets = attributes.child("extendedAssetUrls") ?: return null
        return sequenceOf("plus", "lightweightPlus", "lightweight")
            .mapNotNull { assets.text(it) }
            .firstOrNull { it.startsWith("https://") }
    }

    /** The track as the engine's key client wants it: identity, labels and the master URL. */
    fun track(attributes: JsonObject, trackId: String, hlsUrl: String): Track = Track(
        id = trackId,
        title = attributes.text("name").orEmpty(),
        artist = attributes.text("artistName").orEmpty(),
        trackNumber = attributes.integerNumber("trackNumber") ?: 0,
        discNumber = attributes.integerNumber("discNumber") ?: 0,
        durationMs = attributes.wholeNumber("durationInMillis") ?: 0L,
        hlsUrl = hlsUrl,
    )

    /**
     * What a host quality name asks the engine for. The rung is a ceiling, not a demand: a track that
     * does not offer it is served the highest rendition below it (hires -> lossless -> AAC 256 -> 128 ->
     * HE-AAC 64). The spatial part is only honoured for a track mixed in Dolby Atmos; any other track
     * keeps the rung.
     */
    fun policy(quality: String): QualityPolicy {
        val parts = quality.trim().lowercase().split('+')
        val ceiling = when (parts.first()) {
            RUNG_EFFICIENT -> RenditionSpec(QualityFamily.HE_AAC, kbps = EFFICIENT_KBPS)
            RUNG_HIGH -> RenditionSpec(QualityFamily.AAC_LC, kbps = 256)
            RUNG_LOSSLESS -> RenditionSpec(QualityFamily.LOSSLESS, bitDepth = 24, sampleRate = 48_000)
            else -> RenditionSpec(QualityFamily.LOSSLESS, bitDepth = 24, sampleRate = 192_000)
        }
        val atmos = when (parts.getOrNull(1)) {
            "atmos" -> HlsVariants.ATMOS_DOLBY
            "spatial" -> HlsVariants.ATMOS_SPATIAL
            else -> HlsVariants.ATMOS_OFF
        }
        return QualityPolicy(ceiling, atmos)
    }

    /** The rendition [quality] picks among [master]'s renditions, with nothing else fetched. */
    fun preview(master: MasterPlaylist, quality: String): RenditionPreview =
        WrapperKeyClient.preview(master, policy(quality))

    /**
     * The rendition's name in the host's vocabulary, from what the engine chose: `hires:24:192000`,
     * `lossless:16:44100`, `high:256`, `atmos:768` or `spatial:256`. This is what the player announces,
     * so it must describe the bytes and never the request.
     */
    fun actual(rendition: RenditionPreview): String = when (rendition.kind) {
        "atmos" -> "atmos:${rendition.kbps}"
        "spatial" -> "spatial:${rendition.kbps}"
        "alac" -> if (rendition.sampleRate > 48_000) {
            "hires:${rendition.bitDepth}:${rendition.sampleRate}"
        } else {
            "lossless:${rendition.bitDepth}:${rendition.sampleRate}"
        }
        else -> if (rendition.kbps <= EFFICIENT_KBPS) {
            "efficient:${rendition.kbps}"
        } else {
            "high:${rendition.kbps}"
        }
    }

    /** The same name from a finished plan (the landed-file path resolves through the engine itself). */
    fun actual(plan: app.cadence.backend.engine.media.FairPlayPlan): String = when (plan.kind) {
        "atmos" -> "atmos:${plan.kbps}"
        "spatial" -> "spatial:${plan.kbps}"
        "alac" -> if (plan.sampleRate > 48_000) "hires:${plan.bitDepth}:${plan.sampleRate}" else "lossless:${plan.bitDepth}:${plan.sampleRate}"
        else -> "high:${plan.kbps}"
    }

    const val RUNG_EFFICIENT = "efficient"

    /** Apple's "efficient" tier: HE-AAC 64 kbps, about 1.5 MB for three minutes. */
    const val EFFICIENT_KBPS = 64

    const val RUNG_HIGH = "high"
    const val RUNG_LOSSLESS = "lossless"
    const val RUNG_HIRES = "hires"
    const val CODEC_ALAC = "alac"
    const val CODEC_AAC = "aac"
}
