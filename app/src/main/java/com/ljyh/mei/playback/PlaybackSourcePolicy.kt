package com.ljyh.mei.playback

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.datasource.HttpDataSource
import com.ljyh.mei.constants.AudioQuality
import java.util.Locale
import java.util.Base64
import com.ljyh.mei.source.api.PlaybackResolution
import com.ljyh.mei.source.api.TrackRefCodec
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.ProviderInstanceId
import com.ljyh.mei.source.api.AudioResource
import com.ljyh.mei.source.api.MusicProvider
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceRuntimeUnavailableException
import com.ljyh.mei.source.core.audioResourceIdentity
import com.ljyh.mei.source.core.PlaybackResolutionException

private const val PLAYBACK_CACHE_KEY_VERSION = "meilox-media-v3"

/** Initial bindings and selecting another source do not revoke work for the newly selected track. */
internal fun shouldInvalidatePlaybackOwner(
    previous: MusicProvider?, previousRevision: String?, current: MusicProvider?, currentRevision: String?, sameSource: Boolean,
): Boolean = sameSource && previous != null && (previous !== current || previousRevision != currentRevision)

/** How spatial audio is asked for: off, the Dolby Atmos mix itself, or Apple's binaural render of it. */
internal enum class SpatialMode(val suffix: String) {
    Off(""),
    Atmos("+atmos"),
    Binaural("+spatial"),
}

/** The name a source is asked for: the chosen rung, plus how spatial audio is wanted. */
internal fun playbackQualityRequest(quality: AudioQuality, spatial: SpatialMode): String =
    quality.text + spatial.suffix

/**
 * Normalizes a quality name from preferences, the database or an older build onto the current
 * vocabulary: a rung (`high`, `lossless`, `hires`) and an optional spatial suffix.
 */
internal fun normalizePlaybackQuality(quality: String): String {
    val parts = quality.trim().lowercase(Locale.ROOT).split('+')
    val rung = when (parts.first()) {
        "efficient", "low", "aac64" -> AudioQuality.EFFICIENT.text
        "", "standard", "exhigh", "higher", "aac" -> AudioQuality.HIGH.text
        "lossless", "jyeffect", "sky" -> AudioQuality.LOSSLESS.text
        "hires", "jymaster", "dolby", "atmos" -> AudioQuality.HIRES.text
        else -> parts.first()
    }
    val spatial = when {
        parts.size < 2 -> ""
        parts[1] == "spatial" -> SpatialMode.Binaural.suffix
        else -> SpatialMode.Atmos.suffix
    }
    return rung + spatial
}

/** A name is supported when it is a rung a source can be asked for, or a rendition it reported. */
internal fun isSupportedPlaybackQuality(quality: String?): Boolean {
    if (quality.isNullOrBlank()) return false
    if (StreamQuality.parse(quality) != null) return true
    val normalized = normalizePlaybackQuality(quality)
    val rung = normalized.substringBefore('+')
    val suffix = normalized.substringAfter('+', "")
    return AudioQuality.entries.any { it.text == rung } &&
        (suffix.isEmpty() || suffix == SpatialMode.Atmos.suffix.drop(1) || suffix == SpatialMode.Binaural.suffix.drop(1))
}

/** Uses the source-reported rendition when available, otherwise the attempted name. */
internal fun effectivePlaybackQuality(sourceQuality: String?, attemptedQuality: String): String =
    sourceQuality
        ?.takeIf(String::isNotBlank)
        ?.let(::normalizePlaybackQuality)
        ?: normalizePlaybackQuality(attemptedQuality)

/**
 * What to ask for after the rendition [served] could not be decoded: the chosen rung's stereo mix for a
 * spatial rendition, the next rung down for a lossless one. Null when there is nothing lower to try.
 */
internal fun lowerPlaybackQualityRequest(served: String?, chosen: String): String? {
    val quality = StreamQuality.parse(served) ?: return null
    return when (quality.tier) {
        StreamQuality.Tier.ATMOS, StreamQuality.Tier.SPATIAL ->
            normalizePlaybackQuality(chosen).substringBefore('+')
        StreamQuality.Tier.HIRES -> AudioQuality.LOSSLESS.text
        StreamQuality.Tier.LOSSLESS -> AudioQuality.HIGH.text
        StreamQuality.Tier.HIGH -> AudioQuality.EFFICIENT.text
        StreamQuality.Tier.EFFICIENT -> null
    }
}

/**
 * The next request to try when the source could not serve [requested] at all: the same rung without
 * its spatial mix, then the next rung down. Null when nothing lower is left.
 */
internal fun nextLowerPlaybackQualityRequest(requested: String): String? {
    val normalized = normalizePlaybackQuality(requested)
    val rung = normalized.substringBefore('+')
    val spatial = normalized.substringAfter('+', "")
    return when {
        spatial.isNotEmpty() -> rung
        rung == AudioQuality.HIRES.text -> AudioQuality.LOSSLESS.text
        rung == AudioQuality.LOSSLESS.text -> AudioQuality.HIGH.text
        rung == AudioQuality.HIGH.text -> AudioQuality.EFFICIENT.text
        else -> null
    }
}

/**
 * One attempt. A source serves the highest rendition at or below what was asked for, and reports the
 * one it served, so the host does not walk a ladder of its own.
 */
internal fun playbackQualityFallbacks(requestedQuality: String): List<String> =
    listOf(normalizePlaybackQuality(requestedQuality))

/** Identifies the exact media bytes returned for a logical quality. */
internal fun playbackSourceIdentity(sourceMd5: String?, sourceSize: Long?): String =
    sourceMd5
        ?.trim()
        ?.lowercase(Locale.ROOT)
        ?.takeIf(String::isNotEmpty)
        ?: "size-${sourceSize?.takeIf { it > 0L } ?: 0L}"

/** Prefix shared by every source revision cached for one song and quality. */
internal fun playbackCacheKeyPrefix(mediaId: String, quality: String): String =
    "$PLAYBACK_CACHE_KEY_VERSION:${mediaId.trim()}:${normalizePlaybackQuality(quality)}:"

/** Prefix shared by every playback cache entry for one song. */
internal fun playbackCacheKeyPrefix(mediaId: String): String =
    "$PLAYBACK_CACHE_KEY_VERSION:${mediaId.trim()}:"

/** Reads a supported level from this song's current cache-key format without trusting its alias. */
internal fun cachedPlaybackQuality(mediaId: String, cacheKey: String): String? {
    val prefix = playbackCacheKeyPrefix(mediaId)
    if (!cacheKey.startsWith(prefix)) return null
    val source = cacheKey.removePrefix(prefix)
    val quality = source.substringBefore(':', missingDelimiterValue = "")
    if (source.substringAfter(':', missingDelimiterValue = "").isBlank()) return null
    return quality.takeIf(::isSupportedPlaybackQuality)?.let(::normalizePlaybackQuality)
}

/**
 * Builds a disk cache key for the exact server-returned source.
 *
 * Quality alone is insufficient because NetEase may replace the underlying file while keeping
 * the same logical level. Mixing an old partial cache span with that new file can make a later
 * range request start beyond the new resource boundary.
 */
internal fun playbackCacheKey(
    mediaId: String,
    quality: String,
    sourceMd5: String?,
    sourceSize: Long?,
): String = playbackCacheKeyPrefix(mediaId, quality) +
    playbackSourceIdentity(sourceMd5, sourceSize)

/** Exact resolved bytes use their own platform and instance, independently of origin metadata. */
internal fun resolvedPlaybackCacheKey(resolution: PlaybackResolution): String {
    val resource = resolution.resource
    fun component(value: String) = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(value.toByteArray(Charsets.UTF_8))
    return "meilox-media-v4:" + listOf(
        TrackRefCodec.encode(resolution.originTrackRef),
        resource.quality,
        resolution.instanceId.value,
        TrackRefCodec.encode(resolution.resolvedTrackRef),
        audioResourceIdentity(resolution),
    ).joinToString(":", transform = ::component)
}

internal fun resolvedPlaybackCacheKeyPrefix(mediaId: String, quality: String? = null): String? {
    val origin = TrackRefCodec.decode(mediaId) ?: return null
    fun component(value: String) = Base64.getUrlEncoder().withoutPadding()
        .encodeToString(value.toByteArray(Charsets.UTF_8))
    return "meilox-media-v4:${component(TrackRefCodec.encode(origin))}:" +
        (quality?.let { "${component(normalizePlaybackQuality(it))}:" } ?: "")
}

/** Only the original recording can confirm an online choice for this catalog track. */
internal fun PlaybackResolution?.suppliesOriginalTrack(ref: TrackRef?): Boolean =
    this != null && ref != null && originTrackRef == ref && resolvedTrackRef == ref && actualAudioProviderId == ref.providerId

/** Only called for a complete disk cache hit, which needs no expired remote credentials. */
internal fun cachedPlaybackResolution(mediaId: String, cacheKey: String, uri: String): PlaybackResolution? {
    if (!cacheKey.startsWith("meilox-media-v4:")) return null
    val fields = cacheKey.removePrefix("meilox-media-v4:").split(':')
    if (fields.size != 5) return null
    return runCatching {
        fun decode(value: String) = String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)
        val origin = TrackRefCodec.decode(decode(fields[0])) ?: return null
        if (origin != TrackRefCodec.decode(mediaId)) return null
        val resolved = TrackRefCodec.decode(decode(fields[3])) ?: return null
        PlaybackResolution(origin, resolved, resolved.providerId, ProviderInstanceId(decode(fields[2])),
            AudioResource(uri, decode(fields[1])), emptyList())
    }.getOrNull()
}

internal fun resolvedCacheQuality(mediaId: String, cacheKey: String): String? {
    if (!cacheKey.startsWith("meilox-media-v4:")) return cachedPlaybackQuality(mediaId, cacheKey)
    val fields = cacheKey.removePrefix("meilox-media-v4:").split(':')
    if (fields.size != 5) return null
    return runCatching {
        fun decode(value: String) = String(Base64.getUrlDecoder().decode(value), Charsets.UTF_8)
        val origin = TrackRefCodec.decode(decode(fields[0])) ?: return null
        if (origin != TrackRefCodec.decode(mediaId)) return null
        decode(fields[1]).takeIf(String::isNotBlank)
    }.getOrNull()
}

/** Returns whether the current source should be invalidated and retried in place. */
internal fun shouldRefreshPlaybackSource(errorCode: Int): Boolean =
    errorCode == PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE

/** Resource transport failures get bounded refresh and source fallback before queue skipping. */
internal fun shouldRetryOnlinePlaybackSource(errorCode: Int): Boolean = when (errorCode) {
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND -> true
    else -> false
}

/** Shared runtime and network outages must not reject resources or advance the queue. */
internal fun isTemporaryPlaybackFailure(errorCode: Int, cause: Throwable?): Boolean {
    // Script audio wraps HTTP failures as NETWORK while retaining the HTTP cause.
    if (generateSequence(cause) { it.cause }.take(16).any { it is HttpDataSource.InvalidResponseCodeException }) {
        return false
    }
    if (errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
        errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
    ) return true
    return generateSequence(cause) { it.cause }.take(16).any {
        it is SourceRuntimeUnavailableException ||
            it is SourceException && it.code in setOf(SourceErrorCode.NETWORK, SourceErrorCode.TIMEOUT) ||
            it is PlaybackResolutionException && it.attempts.any { attempt ->
                attempt.error == SourceErrorCode.NETWORK || attempt.error == SourceErrorCode.TIMEOUT
            }
    }
}

internal fun playbackAccountFailure(cause: Throwable?, origin: TrackRef): SourceErrorCode? {
    val causes = generateSequence(cause) { it.cause }.take(16)
    val resolution = causes.filterIsInstance<PlaybackResolutionException>().firstOrNull()
    val error = if (resolution == null || resolution.attempts.isEmpty()) {
        causes.filterIsInstance<SourceException>().firstOrNull { it !is SourceNotFoundException }?.code
    } else resolution.attempts.firstOrNull { it.trackRef == origin }?.error
    return when (val code = error) {
        SourceErrorCode.AUTH_REQUIRED, SourceErrorCode.AUTH_EXPIRED,
        SourceErrorCode.VERIFICATION_REQUIRED, SourceErrorCode.PERMISSION_DENIED -> code
        else -> null
    }
}

/** Recovers only Media3's confirmed loading or playback stalls, not generic runtime failures. */
internal fun shouldRecoverStalledPlayback(errorCode: Int, cause: Throwable?): Boolean {
    if (errorCode != PlaybackException.ERROR_CODE_TIMEOUT &&
        errorCode != PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK
    ) return false
    val stuck = generateSequence(cause) { it.cause }
        .take(16)
        .filterIsInstance<StuckPlayerException>()
        .firstOrNull()
        ?: return false
    return when (stuck.stuckType) {
        StuckPlayerException.STUCK_BUFFERING_NOT_LOADING,
        StuckPlayerException.STUCK_BUFFERING_NO_PROGRESS,
        StuckPlayerException.STUCK_PLAYING_NO_PROGRESS -> true
        else -> false
    }
}

/** Retries a different full source when the device cannot decode or render these bytes. */
internal fun shouldTryLowerPlaybackQuality(errorCode: Int): Boolean = when (errorCode) {
    PlaybackException.ERROR_CODE_DECODER_INIT_FAILED,
    PlaybackException.ERROR_CODE_DECODER_QUERY_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FAILED,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES,
    PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED,
    PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED,
    PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED,
    PlaybackException.ERROR_CODE_AUDIO_TRACK_WRITE_FAILED -> true
    else -> false
}

/** Keeps automatic source failures bounded until playback has actually made sustained progress. */
internal class PlaybackFailureTracker(
    private val maximumFailures: Int = 5,
    private val healthyPlaybackDurationMs: Long = 2_000L,
) {
    var consecutiveFailures: Int = 0
        private set
    private var progressEntryId: String? = null
    private var progressStartedAtMs = 0L
    private var previousPositionMs = 0L
    private var automaticSkipEntryId: String? = null
    private var currentEntryId: String? = null

    fun recordFailure(): Boolean {
        resetProgress()
        consecutiveFailures++
        return consecutiveFailures >= maximumFailures
    }

    fun reset() {
        consecutiveFailures = 0
        automaticSkipEntryId = null
        resetProgress()
    }

    fun expectAutomaticSkip(entryId: String) {
        automaticSkipEntryId = entryId
    }

    fun onMediaItemTransition(entryId: String?, reason: Int) {
        val entryChanged = entryId != currentEntryId
        currentEntryId = entryId
        val isAutomaticSkip = reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK &&
            automaticSkipEntryId != null && automaticSkipEntryId == entryId
        // Metadata hydration can replace the current MediaItem without changing its identity.
        if (entryChanged || reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) {
            automaticSkipEntryId = null
        }
        resetProgress()
        if ((reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK && !isAutomaticSkip) ||
            (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && entryChanged)
        ) {
            reset()
        }
    }

    fun resetProgress() {
        progressEntryId = null
    }

    fun recordProgress(entryId: String?, positionMs: Long, realtimeMs: Long, isPlaying: Boolean) {
        if (!isPlaying || entryId == null || consecutiveFailures == 0) {
            resetProgress()
            return
        }
        if (progressEntryId != entryId || positionMs <= previousPositionMs) {
            progressEntryId = entryId
            progressStartedAtMs = realtimeMs
        } else if (realtimeMs - progressStartedAtMs >= healthyPlaybackDurationMs) {
            reset()
        }
        previousPositionMs = positionMs
    }
}

/** Limits automatic restarts of one live item when its manifest, DRM, or media request stalls. */
internal class StationRecoveryTracker(private val maximumRetries: Int = 1) {
    private var mediaId: String? = null
    private var retries = 0

    fun onMediaItem(mediaId: String?) {
        if (this.mediaId != mediaId) {
            this.mediaId = mediaId
            retries = 0
        }
    }

    fun shouldRetry(mediaId: String?, retryable: Boolean): Boolean {
        if (!retryable || mediaId == null || this.mediaId != mediaId || retries >= maximumRetries) return false
        retries++
        return true
    }
}
