package com.ljyh.mei.playback

import com.ljyh.mei.source.api.QueueAutoplayCapability
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

internal fun needsAutoplayRefill(order: List<Int>, current: Int): Boolean =
    current in order.takeLast(3)

internal fun appendAutoplayOrder(order: List<Int>, count: Int): List<Int> =
    order + (order.size until order.size + count)

internal fun autoplayLast(order: List<Int>, isAutoplay: (Int) -> Boolean): List<Int> {
    val (recommendations, playlist) = order.partition(isAutoplay)
    return playlist + recommendations
}

/** One continuous station per enabled queue. Only the queue manager starts a load. */
internal class QueueAutoplay(private val provider: QueueAutoplayCapability) {
    private var stationId: String? = null

    suspend fun load(seed: () -> List<TrackRef>, append: suspend (List<Track>) -> Boolean): Boolean {
        // Bound retries even when every track in a batch is already in the playlist.
        repeat(3) { attempt ->
            if (attempt > 0) delay(500L * attempt)
            val id = stationId
            val tracks = try {
                if (id == null) {
                    val result = provider.startQueueAutoplay(seed())
                    stationId = result.stationId
                    result.tracks
                } else {
                    provider.nextQueueAutoplayTracks(id)
                }
            } catch (error: SourceException) {
                currentCoroutineContext().ensureActive()
                when (error.code) {
                    SourceErrorCode.NETWORK, SourceErrorCode.TIMEOUT -> Unit
                    SourceErrorCode.NOT_FOUND, SourceErrorCode.INVALID_RESPONSE, SourceErrorCode.UNAVAILABLE ->
                        if (id != null) stationId = null else throw error
                    else -> throw error
                }
                if (attempt == 2) throw error
                return@repeat
            }
            currentCoroutineContext().ensureActive()
            if (tracks.isNotEmpty() && append(tracks)) return true
            if (id != null && attempt > 0) stationId = null
        }
        return false
    }
}
