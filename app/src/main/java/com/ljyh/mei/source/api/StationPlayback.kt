package com.ljyh.mei.source.api

interface StationCapability {
    suspend fun openStation(target: SourceFeedTarget.Station): StationPlayback
    suspend fun nextStationTracks(stationId: String): List<Track>
}

data class QueueAutoplayResult(val stationId: String, val tracks: List<Track>)

interface QueueAutoplayCapability {
    suspend fun startQueueAutoplay(seed: List<TrackRef>): QueueAutoplayResult
    suspend fun nextQueueAutoplayTracks(stationId: String): List<Track>
}

sealed interface StationPlayback {
    data class Songs(val tracks: List<Track>) : StationPlayback

    /** The media URL and license callback are scoped to the signed-in playback session. */
    class Stream(
        val url: String,
        val live: Boolean,
        val title: String,
        val artworkUrl: String,
        val refresh: (suspend () -> Stream?)? = null,
        val license: (suspend (uri: String, challenge: ByteArray) -> ByteArray)? = null,
    ) : StationPlayback
}
