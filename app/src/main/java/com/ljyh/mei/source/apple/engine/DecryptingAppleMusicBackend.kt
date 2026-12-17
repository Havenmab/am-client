package com.ljyh.mei.source.apple.engine

import android.net.Uri
import com.ljyh.mei.source.api.AudioResource
import com.ljyh.mei.source.api.CachePolicy
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.apple.AppleMusicBackend
import com.ljyh.mei.source.apple.web.WebAppleMusicBackend
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The Apple Music seam with its catalogue half unchanged and its playback half served by the engine.
 *
 * Playback is streamed: one HLS segment is fetched and decrypted at a time, so a track starts after its
 * first segment instead of after a whole download (docs/cadence-engine-integration.md §7). The landed-file
 * path stays as the fallback for a track the stream cache cannot open.
 */
@Singleton
class DecryptingAppleMusicBackend @Inject constructor(
    private val catalog: WebAppleMusicBackend,
    private val streaming: AppleStreaming,
    private val download: CadencePlayback,
) : AppleMusicBackend by catalog {
    /**
     * The rungs a person can ask for. Which of them a track really has is the master playlist's
     * business: the engine serves the highest one at or below what was asked for, and the resource
     * reports the rendition it chose.
     */
    override suspend fun availableQualities(ref: TrackRef): List<String> = QUALITIES

    /**
     * A decoder rejection means the bytes themselves are unusable; the same segments must not be served
     * again, before or after a restart. The landed-file path keeps nothing that matters here.
     */
    override suspend fun discardCachedPlayback(ref: TrackRef) {
        if (!STREAMING_ENABLED) return
        streaming.discardCachedPlayback(playableRef(ref).trackId)
    }

    override suspend fun prepare(
        ref: TrackRef,
        quality: String,
        onProgress: (Float) -> Unit,
    ): AudioResource {
        // The engine's libraries are 4 KB aligned: on a 16 KB page device they cannot load at all, so
        // the caller gets a code it can explain instead of a native failure.
        if (devicePageSizeBytes() >= LARGE_PAGE_BYTES) {
            throw SourceException(
                SourceErrorCode.INCOMPATIBLE_DEVICE, "Apple Music engine needs a 4 KB page device",
            )
        }
        if (!STREAMING_ENABLED) {
            val prepared = download.prepare(ref.trackId, quality, onProgress)
            return AudioResource(
                uri = prepared.uri,
                quality = prepared.quality,
                contentId = ref.trackId,
                mimeType = prepared.codec.toMimeType(),
                cachePolicy = CachePolicy.NO_STORE,
            )
        }
        val prepared = try {
            onProgress(0f)
            streaming.prepare(ref.trackId, quality)
        } catch (failed: SourceException) {
            // Bring-up fallback: if the stream cache cannot be pointed at the track, decrypt it to a file
            // as before. Slower, but it keeps a track playable while streaming is being validated.
            if (failed.code != SourceErrorCode.UNAVAILABLE) throw failed
            val prepared = download.prepare(ref.trackId, quality, onProgress)
            return AudioResource(
                uri = prepared.uri,
                quality = prepared.quality,
                contentId = ref.trackId,
                mimeType = prepared.codec.toMimeType(),
                cachePolicy = CachePolicy.NO_STORE,
            )
        }
        onProgress(1f)
        return AudioResource(
            uri = prepared.uri,
            quality = prepared.quality,
            contentId = ref.trackId,
            // The container is sniffed from the bytes; a guess here would only mislead the extractor.
            mimeType = null,
            cachePolicy = CachePolicy.NO_STORE,
        )
    }

    /** Only the URIs this engine produced are accepted; any other URI stays subject to the host's checks. */
    override fun accepts(resource: AudioResource): Boolean {
        if (streaming.isStreaming(resource.uri)) return true
        val uri = runCatching { Uri.parse(resource.uri) }.getOrNull() ?: return false
        if (uri.scheme != SCHEME_FILE) return false
        val path = uri.path ?: return false
        return download.owns(path)
    }

    private fun String.toMimeType(): String = when (this) {
        AppleCatalog.CODEC_ALAC -> MIME_ALAC
        "ec-3" -> MIME_EAC3
        else -> MIME_AAC
    }

    private companion object {
        /**
         * Streaming is on again for validation: the device was signed in anew, and `AppleStreaming` now
         * bounds its open and logs its first reads, so a stall shows where it stops. The landed-file path
         * stays as the fallback for a track the stream cache cannot open.
         */
        const val STREAMING_ENABLED = true
        val QUALITIES = listOf(AppleCatalog.RUNG_HIGH, AppleCatalog.RUNG_LOSSLESS, AppleCatalog.RUNG_HIRES)
        const val SCHEME_FILE = "file"
        const val MIME_ALAC = "audio/mp4; codecs=alac"
        const val MIME_AAC = "audio/mp4; codecs=mp4a.40.2"
        const val MIME_EAC3 = "audio/mp4; codecs=ec-3"
    }
}
