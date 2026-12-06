package com.ljyh.mei.source.apple.engine

import app.cadence.backend.engine.media.HlsVariants
import app.cadence.backend.engine.media.Track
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
 * which encrypted HLS master a track has, and the rendition the host's quality name maps to.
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

    /** Host quality name to the rendition the engine should fetch. */
    fun codec(quality: String): String = when (quality) {
        LOSSELESS, HIRES, DOLBY -> CODEC_ALAC
        else -> CODEC_AAC
    }

    fun atmos(quality: String): String =
        if (quality == DOLBY) HlsVariants.ATMOS_DOLBY else HlsVariants.ATMOS_OFF

    const val LOSSELESS = "lossless"
    const val HIRES = "hires"
    const val DOLBY = "dolby"
    const val CODEC_ALAC = "alac"
    const val CODEC_AAC = "aac"
}
