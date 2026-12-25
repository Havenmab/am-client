package com.ljyh.mei.playback.automix

import android.content.Context
import android.net.Uri
import com.ljyh.mei.playback.ResolvedMediaSource
import dev.amautomix.automix.model.LoudnessSample
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import timber.log.Timber

/** One decoded whole-song loudness map and the duration it actually covers. */
internal data class LocalLoudness(
    val samples: List<LoudnessSample>,
    val durationMs: Long,
)

/**
 * On-device whole-song loudness for local/downloaded tracks.
 *
 * Apple's audio analysis supplies a loudness curve for catalog tracks, but a local or downloaded
 * file has none, so its outgoing loudness gate and DeadAir/Gapless decisions would never see
 * loudness data. This analyzer resolves the local file URI for a media id, decodes its PCM (in
 * 30 s windows, capped at 299 s), builds the 50 fps RMS-dB curve with [AutoMixLoudnessCurve] and
 * caches the result.
 *
 * [resolver] supplies the local file URI for a media id (the controller wires it to the same
 * local/downloaded source lookup the player uses); [decoder] reads that file. Decoding is
 * single-flight per media id and serialized across tracks, so a prefetch and the planning pass
 * never decode the same song twice; a shared decode uses the first caller's duration hint.
 * Failures are not cached: a later retry can succeed.
 *
 * The analyzer owns an internal IO scope. [close] cancels it; [clear] cancels in-flight work but
 * leaves the analyzer usable. Caller cancellation stops waiting for a shared decode without
 * cancelling it. The cache/single-flight core is [LocalLoudnessEngine], which keeps the Android
 * URI and decoder wiring out of the pure-JVM tests.
 */
internal class LocalLoudnessAnalyzer(
    context: Context,
    resolver: suspend (String) -> ResolvedMediaSource?,
    decoder: LocalPcmDecoder = AndroidLocalPcmDecoder(context),
) : AutoCloseable {
    private val engine = LocalLoudnessEngine<Uri>(
        resolve = { mediaId -> resolver(mediaId)?.uri },
        decode = { uri, startMs, durationMs -> decoder.decode(uri, startMs, durationMs) },
    )

    /** The cached curve for [mediaId], or null when it has not been analysed (or was evicted). */
    fun cached(mediaId: String): LocalLoudness? = engine.cached(mediaId)

    /**
     * Returns the whole-song curve for [mediaId], decoding the local file on first use.
     *
     * Joins a prefetch or another caller's in-flight decode for the same media id. A caller that
     * is cancelled stops waiting without cancelling the shared decode, so the work still fills
     * the cache for the next plan. A decode failure reads as a miss and is not cached.
     */
    suspend fun curve(mediaId: String, durationHintMs: Long = 0L): LocalLoudness? =
        engine.curve(mediaId, durationHintMs)

    /**
     * Starts analysing [mediaId] in the background. Non-blocking and single-flight: a cached
     * result or an already-running decode is reused, so a prefetch followed by [curve] decodes
     * the file once. Failures are logged and leave nothing cached.
     */
    fun prefetch(mediaId: String, durationHintMs: Long = 0L) {
        engine.prefetch(mediaId, durationHintMs)
    }

    /** Cancels in-flight analyses and drops every cached curve; the analyzer stays usable. */
    fun clear() {
        engine.clear()
    }

    /** Clears the analyzer and cancels its internal scope; later calls become misses. */
    override fun close() {
        engine.close()
    }
}

/**
 * Cache/single-flight core of [LocalLoudnessAnalyzer], parameterised by the resolved source handle
 * so it can be exercised without Android's Uri/Context. [LocalLoudnessAnalyzer] supplies the
 * production URI resolver and decoder; tests supply fake source handles and a fake decoder.
 *
 * Decoding is single-flight per media id (the [inFlight] map holds the shared [Deferred]) and
 * serialized across tracks by [decodeMutex]. The first caller's duration hint sets the cap of a
 * shared decode. Resolving a missing/non-local track happens outside the decode mutex, so it
 * misses immediately instead of queueing behind another track's decode.
 */
internal class LocalLoudnessEngine<S>(
    private val resolve: suspend (String) -> S?,
    private val decode: suspend (S, Long, Long) -> FloatArray,
) : AutoCloseable {
    private val lock = Any()

    /** Access-ordered so reads count as use; guarded by [lock]. */
    private val cache = object : LinkedHashMap<String, LocalLoudness>(CACHE_CAPACITY, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LocalLoudness>?): Boolean =
            size > CACHE_CAPACITY
    }

    /** In-flight single-flight jobs by media id; guarded by [lock]. */
    private val inFlight = HashMap<String, Deferred<LocalLoudness?>>()

    /** One decode at a time: decoding is CPU and codec heavy, prefetches should not race. */
    private val decodeMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile
    private var closed = false

    /** The cached curve for [mediaId], or null when it has not been analysed (or was evicted). */
    fun cached(mediaId: String): LocalLoudness? = synchronized(lock) { cache[mediaId] }

    /**
     * Returns the whole-song curve for [mediaId], decoding the local file on first use.
     *
     * Joins a prefetch or another caller's in-flight decode for the same media id. A caller that
     * is cancelled stops waiting without cancelling the shared decode, so the work still fills
     * the cache for the next plan. A decode failure reads as a miss and is not cached.
     */
    suspend fun curve(mediaId: String, durationHintMs: Long = 0L): LocalLoudness? {
        cached(mediaId)?.let { return it }
        if (closed) return null
        val deferred = start(mediaId, durationHintMs) ?: return null
        return try {
            deferred.await()
        } catch (cancelled: CancellationException) {
            // Only the caller is cancelled: the shared decode keeps running on [scope]. If the
            // shared decode itself was cancelled by clear()/close(), the caller is still active
            // and simply sees a miss.
            currentCoroutineContext().ensureActive()
            null
        }
    }

    /**
     * Starts analysing [mediaId] in the background. Non-blocking and single-flight: a cached
     * result or an already-running decode is reused, so a prefetch followed by [curve] decodes
     * the file once. Failures are logged and leave nothing cached.
     */
    fun prefetch(mediaId: String, durationHintMs: Long = 0L) {
        if (closed || cached(mediaId) != null) return
        start(mediaId, durationHintMs)
    }

    /** Cancels in-flight analyses and drops every cached curve; the engine stays usable. */
    fun clear() {
        val jobs = synchronized(lock) {
            val pending = inFlight.values.toList()
            inFlight.clear()
            cache.clear()
            pending
        }
        jobs.forEach { it.cancel() }
    }

    /** Clears the engine and cancels its internal scope; later calls become misses. */
    override fun close() {
        val jobs = synchronized(lock) {
            closed = true
            val pending = inFlight.values.toList()
            inFlight.clear()
            cache.clear()
            pending
        }
        jobs.forEach { it.cancel() }
        scope.cancel()
    }

    private fun start(mediaId: String, durationHintMs: Long): Deferred<LocalLoudness?>? {
        synchronized(lock) {
            if (closed) return null
            inFlight[mediaId]?.let { return it }
            val job = scope.async { load(mediaId, durationHintMs) }
            inFlight[mediaId] = job
            job.invokeOnCompletion { cause ->
                synchronized(lock) {
                    if (inFlight[mediaId] === job) inFlight.remove(mediaId)
                }
                // Exceptions (including cancellation) are handled by load(); only Errors reach here.
                if (cause != null && cause !is Exception) {
                    Timber.tag(TAG).w(cause, "Local loudness job failed: mediaId=" + mediaId)
                }
            }
            return job
        }
    }

    private suspend fun load(mediaId: String, durationHintMs: Long): LocalLoudness? {
        synchronized(lock) { cache[mediaId] }?.let { return it }
        if (closed) return null
        // Resolve outside the decode mutex: a non-local track (or a missing file) should miss
        // immediately instead of queueing behind another track's decode.
        val source = try {
            resolve(mediaId)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).w(error, "Local loudness resolve failed: mediaId=" + mediaId)
            null
        }
        if (source == null) return null
        return decodeMutex.withLock {
            loadSerialized(mediaId, source, durationHintMs)
        }
    }

    private suspend fun loadSerialized(
        mediaId: String,
        source: S,
        durationHintMs: Long,
    ): LocalLoudness? {
        if (closed) return null
        // A previous job may have filled the cache while this one waited for the mutex.
        synchronized(lock) { cache[mediaId] }?.let { return it }
        val loudness = try {
            withContext(Dispatchers.IO) {
                analyzeLocalLoudness(durationHintMs) { startMs, durationMs ->
                    decode(source, startMs, durationMs)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).w(error, "Local loudness analysis failed: mediaId=" + mediaId)
            null
        }
        if (loudness == null) return null
        currentCoroutineContext().ensureActive()
        val job = currentCoroutineContext()[Job]
        return synchronized(lock) {
            // clear()/close() remove the in-flight entry before cancelling it: a cancelled decode
            // must never refill the cache, even if it was already past its last cancellation check.
            if (closed || inFlight[mediaId] !== job) {
                null
            } else {
                cache[mediaId] = loudness
                loudness
            }
        }
    }

    companion object {
        private const val TAG = "LocalLoudnessAnalyzer"
        private const val CACHE_CAPACITY = 8
    }
}

/**
 * Decodes a local file in [CHUNK_DURATION_MS] windows and builds its 50 fps loudness curve.
 *
 * [durationHintMs] > 0 caps the decode at `min(hint, MAX_ANALYSIS_DURATION_MS)`; a non-positive
 * hint decodes until EOF or the cap. Decoding stops early when a window comes back short (EOF),
 * and a decode failure after the first window keeps the audio already decoded so a truncated file
 * still yields a partial curve. The first window's failure is rethrown for the caller to report.
 * [decodeChunk] returns actual mono 22.05 kHz samples (no trailing padding) for the requested
 * `[startMs, startMs + durationMs)` slice.
 */
internal suspend fun analyzeLocalLoudness(
    durationHintMs: Long,
    decodeChunk: suspend (startMs: Long, durationMs: Long) -> FloatArray,
): LocalLoudness? {
    val capMs = if (durationHintMs > 0L) {
        minOf(durationHintMs, MAX_ANALYSIS_DURATION_MS)
    } else {
        MAX_ANALYSIS_DURATION_MS
    }
    if (capMs <= 0L) return null
    val chunks = ArrayList<FloatArray>()
    var totalSamples = 0
    var positionMs = 0L
    while (positionMs < capMs) {
        val stepMs = minOf(CHUNK_DURATION_MS, capMs - positionMs)
        val decoded = try {
            decodeChunk(positionMs, stepMs)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (positionMs == 0L) throw error
            // A later window failing (EOF at a chunk boundary, a truncated tail) ends the decode
            // with the prefix already collected instead of losing the whole curve.
            FloatArray(0)
        }
        currentCoroutineContext().ensureActive()
        if (decoded.isEmpty()) break
        chunks.add(decoded)
        totalSamples += decoded.size
        positionMs += stepMs
        // A short window means EOF (or a truncated tail); stop instead of asking past the end.
        val expected = (stepMs * AnalysisPcmBuffer.SAMPLE_RATE / 1_000L).toInt()
        if (decoded.size + CHUNK_TOLERANCE_SAMPLES < expected) break
    }
    if (totalSamples == 0) return null
    val mono = FloatArray(totalSamples)
    var offset = 0
    for (chunk in chunks) {
        chunk.copyInto(mono, offset)
        offset += chunk.size
    }
    chunks.clear()
    val samples = AutoMixLoudnessCurve.samples(mono, AnalysisPcmBuffer.SAMPLE_RATE)
    if (samples.isEmpty()) return null
    return LocalLoudness(samples, totalSamples.toLong() * 1_000L / AnalysisPcmBuffer.SAMPLE_RATE)
}

private const val CHUNK_DURATION_MS = 30_000L
private const val MAX_ANALYSIS_DURATION_MS = 299_000L

/** Samples at 22.05 kHz that count as "the window came back short" (100 ms of slack). */
private const val CHUNK_TOLERANCE_SAMPLES = 2_205
