package com.ljyh.mei.source.apple

import androidx.media3.datasource.DataSpec
import com.ljyh.mei.source.apple.engine.AppleStreaming
import com.ljyh.mei.source.apple.engine.LARGE_PAGE_BYTES
import com.ljyh.mei.source.apple.engine.devicePageSizeBytes
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber

/**
 * Opens Apple Music tracks in the engine's stream cache before the player asks for them.
 *
 * Left alone, a track is resolved when the player's data source opens it: the media playlist, the init
 * segment, the keys and then the first segment, one after the other. Starting that work when the track
 * becomes current, and for the next one while the current plays, leaves the player's own open with
 * nothing to wait for; the official client does the same by preparing the next period ahead of time.
 *
 * Only the opening is warmed. The engine's cache is shared with the player's data source, so the two
 * never download the same segment twice, and the player's loader keeps reading ahead on its own.
 */
@Singleton
class AppleStreamWarmer @Inject constructor(
    private val streaming: AppleStreaming,
) {
    private val executor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "apple-stream-warm").apply { isDaemon = true }
    }
    private val jobs = ConcurrentHashMap<String, Future<*>>()

    /**
     * Declares the tracks around the playback position, nearest first. A track that left the window is
     * dropped, and one that is already warming is not started twice.
     */
    fun setWindow(current: String?, next: String?, previous: String?, quality: String) {
        if (devicePageSizeBytes() >= LARGE_PAGE_BYTES) return
        val wanted = listOfNotNull(current, next, previous)
        jobs.entries.removeAll { (trackId, job) ->
            if (trackId in wanted) false else { job.cancel(false); true }
        }
        for (trackId in wanted) {
            if (jobs.containsKey(trackId)) continue
            jobs[trackId] = executor.submit { warm(trackId, quality) }
        }
    }

    fun cancelAll() {
        jobs.values.forEach { it.cancel(false) }
        jobs.clear()
    }

    private fun warm(trackId: String, quality: String) {
        val startedAt = System.currentTimeMillis()
        val source = streaming.streamDataSource()
        try {
            source.open(DataSpec.Builder().setUri(AppleStreaming.uriFor(trackId, quality)).build())
            // The first read blocks until the first segment is fetched and decrypted; what it returns
            // afterwards is the opening the player will read.
            val buffer = ByteArray(WARM_BYTES)
            var total = 0
            while (total < WARM_BYTES) {
                val read = source.read(buffer, 0, buffer.size)
                if (read <= 0) break
                total += read
            }
            Timber.tag(TAG).d("warmed %s with %d bytes in %dms", trackId, total, System.currentTimeMillis() - startedAt)
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (error: Exception) {
            Timber.tag(TAG).d("warm %s failed (%s)", trackId, error.javaClass.simpleName)
        } finally {
            runCatching { source.close() }
            jobs.remove(trackId)
        }
    }

    private companion object {
        const val TAG = "AppleMusicEngine"
        const val WARM_BYTES = 64 * 1024
    }
}
