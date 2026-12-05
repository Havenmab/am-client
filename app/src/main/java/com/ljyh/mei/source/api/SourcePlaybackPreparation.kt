package com.ljyh.mei.source.api

/**
 * Long-running playback preparation, deliberately split from [PlaybackCapability.resolve].
 *
 * Resolving sits on the playback start path, where the resolver's attempt timeout and the media data
 * source forbid network and disk IO, while preparing downloads a whole track. Host callers therefore
 * start preparation ahead of time and resolve only once a resource is ready.
 */
interface PreparedPlaybackCapability {
    suspend fun preparePlayback(ref: TrackRef, quality: String, onProgress: (Float) -> Unit = {}): AudioResource

    /** Drops a prepared resource, for example when a prefetched queue is abandoned. */
    fun discardPrepared(ref: TrackRef) {}
}
