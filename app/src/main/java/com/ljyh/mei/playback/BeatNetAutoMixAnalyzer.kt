package com.ljyh.mei.playback

import android.content.Context
import android.media.AudioFormat
import app.cadence.backend.api.AlacDecoderSession
import app.cadence.backend.api.Eac3DecoderSession
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaDataSource
import android.net.Uri
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import com.ljyh.mei.source.api.TrackRefCodec
import com.ljyh.mei.source.apple.engine.AppleStreaming
import com.ljyh.mei.source.apple.web.AppleMusicAudioAnalysisSource
import com.ljyh.mei.playback.automix.AutoMixInstrumentActivity
import com.ljyh.mei.playback.automix.AutoMixInstrumentAnalyzer
import com.ljyh.mei.playback.automix.AutoMixLoudnessCurve
import com.ljyh.mei.playback.automix.AutoMixMelFrontend
import com.ljyh.mei.playback.automix.AutoMixStructure
import com.ljyh.mei.playback.automix.AutoMixStructureAnalyzer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import timber.log.Timber
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.LinkedHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

internal object BeatNetNative {
    init {
        System.loadLibrary("beatnet_native")
    }

    @JvmStatic
    external fun predict(features: FloatArray): FloatArray?
}

/**
 * Android port of MeloX's BeatNet feature, inference, and temporal-decoding pipeline.
 *
 * [providerAnalysis] replaces the model for a track the source already analysed: its beats, bars and
 * tempo are used as they are, and only the window's signals are still measured here.
 *
 * [streaming] opens the engine's stream data source, so a track that is only streamed is decoded for
 * analysis exactly like a file.
 */
class BeatNetAutoMixAnalyzer(
    private val context: Context,
    private val providerAnalysis: AppleMusicAudioAnalysisSource? = null,
    private val streaming: (() -> DataSource)? = null,
) : AutoCloseable {
    private data class CacheKey(val mediaId: String, val sourceKey: String, val startMs: Long)

    private val audioDecoder = AndroidAudioDecoder(context, streaming = streaming)
    private val featureExtractor = BeatNetFeatureExtractor()
    private val analysisMutex = Mutex()
    /** One structure scan at a time: decoding and ONNX must not compete for the CPU. */
    private val structureMutex = Mutex()
    /** Owns structure scans so a caller timing out only cancels its await, not the scan. */
    private val structureScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    /** In-flight structure scans by media id; structureScans guards itself. */
    private val structureScans = LinkedHashMap<String, Deferred<AutoMixStructure?>>()
    @Volatile
    private var closed = false
    private val cache = object : LinkedHashMap<CacheKey, BeatNetTrackAnalysis>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<CacheKey, BeatNetTrackAnalysis>?) = size > 8
    }
    private val structureCache = object : LinkedHashMap<String, AutoMixStructure?>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AutoMixStructure?>?) = size > 8
    }
    private val instrumentCache = object : LinkedHashMap<String, AutoMixInstrumentActivity?>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AutoMixInstrumentActivity?>?) = size > 8
    }
    private var structureAnalyzerInstance: AutoMixStructureAnalyzer? = null
    private var instrumentAnalyzerInstance: AutoMixInstrumentAnalyzer? = null

    private fun structureAnalyzer(): AutoMixStructureAnalyzer =
        structureAnalyzerInstance ?: AutoMixStructureAnalyzer(context).also { structureAnalyzerInstance = it }

    private fun instrumentAnalyzer(): AutoMixInstrumentAnalyzer =
        instrumentAnalyzerInstance ?: AutoMixInstrumentAnalyzer(context).also { instrumentAnalyzerInstance = it }

    /**
     * Decodes a song into the 24 kHz mono PCM both MusicUnderstanding models read, capped at
     * [MAX_STRUCTURE_FRAMES] frames. The decoder only yields 32 s windows, so the song is decoded
     * in [STRUCTURE_CHUNK_MS] pieces and the 22.05 kHz result is resampled to 24 kHz.
     */
    private suspend fun decodeModelAudio(source: ResolvedMediaSource, durationMs: Long): FloatArray? {
        val totalMs = durationMs.coerceAtMost(STRUCTURE_DURATION_MS)
        if (totalMs < MIN_STRUCTURE_DURATION_MS) return null
        val chunks = ArrayList<FloatArray>()
        var positionMs = 0L
        while (positionMs < totalMs) {
            val step = minOf(STRUCTURE_CHUNK_MS, totalMs - positionMs)
            val decoded = try {
                withContext(Dispatchers.IO) { audioDecoder.decode(source, positionMs, step) }
            } catch (error: Exception) {
                if (positionMs == 0L) throw error
                break
            }
            chunks.add(decoded)
            positionMs += step
        }
        currentCoroutineContext().ensureActive()
        var audio = FloatArray(chunks.sumOf { it.size })
        var offset = 0
        for (chunk in chunks) {
            chunk.copyInto(audio, offset)
            offset += chunk.size
        }
        chunks.clear()
        audio = AutoMixMelFrontend.resample(audio, BeatNetPcmBuffer.SAMPLE_RATE, AutoMixMelFrontend.SAMPLE_RATE)
        val maxSamples = (MAX_STRUCTURE_FRAMES - 1) * AutoMixMelFrontend.HOP
        if (audio.size > maxSamples) audio = audio.copyOf(maxSamples)
        return audio
    }

    /**
     * Runs the InstrumentActivity model over the first [frames] frames of 24 kHz [audio]
     * (128 mel bins, unlike StructuralFeatures' 256). Null when it declines or throws.
     */
    private fun analyzeInstrument(audio: FloatArray, frames: Int): AutoMixInstrumentActivity? {
        if (frames < AutoMixInstrumentAnalyzer.MIN_FRAMES) return null
        val total = AutoMixMelFrontend.frameCount(audio.size)
        val samples = (frames - 1) * AutoMixMelFrontend.HOP
        val slice = if (frames >= total) audio else audio.copyOf(samples)
        val mel = AutoMixMelFrontend.mel(slice, AutoMixInstrumentAnalyzer.MEL_BINS)
        return instrumentAnalyzer().analyze(mel, minOf(frames, AutoMixMelFrontend.frameCount(slice.size)))
    }

    /**
     * Runs the InstrumentActivity model over a song (whole song, capped at 6000 frames) and
     * returns its per-frame vocals/drums/bass/others rows; cached per media id. Not on the
     * structure path - [structure] includes a budgeted scan of its own.
     */
    internal suspend fun instrument(
        mediaId: String,
        source: ResolvedMediaSource,
        durationMs: Long,
    ): AutoMixInstrumentActivity? {
        synchronized(instrumentCache) { instrumentCache[mediaId] }?.let { return it }
        val result = try {
            withContext(Dispatchers.Default) {
                val audio = decodeModelAudio(source, durationMs) ?: return@withContext null
                val frames = AutoMixMelFrontend.frameCount(audio.size)
                analyzeInstrument(audio, frames)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).w(error, "InstrumentActivity analysis failed for " + mediaId)
            null
        }
        synchronized(instrumentCache) { instrumentCache[mediaId] = result }
        return result
    }

    /**
     * Runs the StructuralFeatures model over a song (the first [STRUCTURE_DURATION_MS]) and returns
     * its phrase / section boundaries in song-local seconds. Null when the model declines or the
     * audio cannot be decoded; the result is cached per media id.
     *
     * Concurrent calls for the same media id share one in-flight scan. Scans themselves run one at
     * a time on [structureScope], so a caller timing out only stops waiting; the scan still
     * finishes and fills the cache for the next call.
     *
     * The decoder only yields 32 s windows, so the song is decoded in [STRUCTURE_CHUNK_MS] pieces
     * and the 22.05 kHz mono result is resampled to the model's 24 kHz.
     */
    internal suspend fun structure(
        mediaId: String,
        source: ResolvedMediaSource,
        durationMs: Long,
    ): AutoMixStructure? {
        synchronized(structureCache) { structureCache[mediaId] }?.let { return it }
        if (closed) return null
        var joined = false
        // Same-media callers await the shared Deferred; they never queue on structureMutex.
        val scan = synchronized(structureScans) {
            val existing = structureScans[mediaId]
            if (existing != null) {
                joined = true
                existing
            } else if (closed) {
                null
            } else {
                // A scan may have filled the cache while this caller waited for the map lock.
                synchronized(structureCache) { structureCache[mediaId] }?.let { return it }
                structureScope.async { scanStructure(mediaId, source, durationMs) }.also { created ->
                    structureScans[mediaId] = created
                    created.invokeOnCompletion {
                        synchronized(structureScans) {
                            if (structureScans[mediaId] === created) structureScans.remove(mediaId)
                        }
                    }
                }
            }
        } ?: return null
        if (joined) {
            Timber.tag(TAG).d("structure join: mediaId=" + mediaId)
        }
        return try {
            scan.await()
        } catch (cancelled: CancellationException) {
            // Only a cancelled caller rethrows; a cancelled shared scan reads as a miss.
            currentCoroutineContext().ensureActive()
            null
        }
    }

    /**
     * One single-flight structure scan, run on [structureScope]. [structureMutex] serialises the
     * decode/ONNX work; the cache is filled here rather than in [structure], so the result survives
     * a caller timing out. A scan cancelled by [cancelStructure], [cancelAllStructures] or [close]
     * never writes the cache.
     */
    private suspend fun scanStructure(
        mediaId: String,
        source: ResolvedMediaSource,
        durationMs: Long,
    ): AutoMixStructure? {
        val scanContext = currentCoroutineContext()
        val scanJob = checkNotNull(scanContext[Job]) { "Structure scan has no Job" }
        val waitStart = System.nanoTime()
        val result = try {
            structureMutex.withLock {
                val waitedMs = (System.nanoTime() - waitStart) / 1_000_000L
                Timber.tag(TAG).d(
                    "structure start: mediaId=" + mediaId + " durationMs=" + durationMs +
                        " waitedMs=" + waitedMs,
                )
                withContext(Dispatchers.Default) {
                    val startedAt = System.nanoTime()
                    val audio = decodeModelAudio(source, durationMs) ?: return@withContext null
                    // Whole-song loudness rides on the decode this scan already paid for (zero extra
                    // I/O); it rides back on the structure result like the instrument rows below.
                    val loudness = AutoMixLoudnessCurve.samples(audio)
                    val frames = AutoMixMelFrontend.frameCount(audio.size)
                    val mel = AutoMixMelFrontend.mel(audio, 256)
                    currentCoroutineContext().ensureActive()
                    val bpm = providerAnalysis?.analysis(TrackRefCodec.decode(mediaId))?.bpm ?: 120.0
                    val structure = structureAnalyzer().analyze(mel, frames, bpm)
                    // A scan cancelled while the model ran stops here instead of logging success
                    // and spending the instrument budget on a result that will not be cached.
                    currentCoroutineContext().ensureActive()
                    // InstrumentActivity rides along when the structural part left room inside the
                    // controller's 15 s budget (aarch64 server: 6000-frame structural ~1.1 s, the
                    // instrument model ~0.8 s; a phone is several times slower). A slow structural
                    // scan only gets the first 60 s of instrument rows, an even slower one none - the
                    // structure result is never put at risk by the extra scan.
                    if (structure == null) return@withContext null
                    // Success used to be silent, so a missing failure line could not tell "the model ran"
                    // from "decode miss / timeout"; field logs need this line.
                    Timber.tag(TAG).d(
                        "structure ok: mediaId=" + mediaId + " frames=" + frames +
                            " phrases=" + structure.phrases.size + " sections=" + structure.sections.size +
                            " sectionTimes=" + structure.sections.joinToString(",") {
                                (kotlin.math.round(it * 100.0) / 100.0).toString()
                            } +
                            " ms=" + ((System.nanoTime() - startedAt) / 1_000_000L),
                    )
                    val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
                    val instrumentFrames = when {
                        elapsedMs <= INSTRUMENT_FAST_BUDGET_MS -> minOf(frames, MAX_STRUCTURE_FRAMES)
                        elapsedMs <= INSTRUMENT_SLOW_BUDGET_MS -> minOf(frames, INSTRUMENT_PARTIAL_FRAMES)
                        else -> 0
                    }
                    val instrument = if (instrumentFrames > 0) {
                        val instrumentStart = System.nanoTime()
                        val rows = try {
                            analyzeInstrument(audio, instrumentFrames)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Timber.tag(TAG).w(error, "InstrumentActivity scan failed for " + mediaId)
                            null
                        }
                        Timber.tag(TAG).d(
                            "instrument ok: mediaId=" + mediaId + " frames=" + instrumentFrames +
                                " mode=" + (if (instrumentFrames >= frames) "full" else "partial") +
                                " ms=" + ((System.nanoTime() - instrumentStart) / 1_000_000L) +
                                " rows=" + (rows != null),
                        )
                        rows
                    } else {
                        Timber.tag(TAG).d(
                            "instrument skipped: mediaId=" + mediaId + " structureMs=" + elapsedMs +
                                " budgets=" + INSTRUMENT_FAST_BUDGET_MS + "/" + INSTRUMENT_SLOW_BUDGET_MS,
                        )
                        null
                    }
                    structure.copy(instrument = instrument, loudness = loudness)
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).w(error, "StructuralFeatures analysis failed for " + mediaId)
            null
        }
        synchronized(structureScans) {
            // Checked under the map lock: cancelStructure/cancelAllStructures/close remove the
            // mapping first, so a cancelled scan must not write the cache (not even a null).
            scanContext.ensureActive()
            if (structureScans[mediaId] !== scanJob) {
                throw CancellationException("Structure scan for " + mediaId + " was cancelled")
            }
            synchronized(structureCache) { structureCache[mediaId] = result }
        }
        return result
    }

    /** Cancels the in-flight structure scan for [mediaId]; its result will not be cached. */
    internal fun cancelStructure(mediaId: String) {
        val scan = synchronized(structureScans) { structureScans.remove(mediaId) }
        scan?.cancel()
    }

    /** Cancels every in-flight structure scan; their results will not be cached. */
    internal fun cancelAllStructures() {
        val scans = synchronized(structureScans) {
            structureScans.values.toList().also { structureScans.clear() }
        }
        scans.forEach { it.cancel() }
    }

    internal suspend fun analyzePair(
        outgoingId: String,
        outgoingSource: ResolvedMediaSource,
        outgoingDurationMs: Long,
        incomingId: String,
        incomingSource: ResolvedMediaSource,
    ): BeatNetPairAnalysis = withContext(Dispatchers.Default) {
        analysisMutex.withLock {
            val outgoingStart = (outgoingDurationMs - WINDOW_DURATION_MS).coerceAtLeast(0)
            // Fill the incoming head before waiting for the current deck's future tail bytes.
            val incoming = analyze(incomingId, incomingSource, 0)
            val outgoing = analyze(outgoingId, outgoingSource, outgoingStart)
            BeatNetPairAnalysis(outgoing, incoming)
        }
    }

    private suspend fun analyze(mediaId: String, source: ResolvedMediaSource, startMs: Long): BeatNetTrackAnalysis {
        val key = CacheKey(mediaId, source.cacheKey ?: source.uri.toString(), startMs)
        synchronized(cache) { cache[key] }?.let { return it }
        val decoded = withContext(Dispatchers.IO) {
            audioDecoder.decode(source, startMs, WINDOW_DURATION_MS)
        }
        // A silent or partial window decode leaves the pair without BeatNet signals; log the count
        // next to the source so a decline can be told apart from a gate rejection.
        Timber.tag(TAG).d(
            "pair audio: mediaId=" + mediaId + " startMs=" + startMs + " samples=" + decoded.size +
                " expected=" + (WINDOW_DURATION_MS * BeatNetPcmBuffer.SAMPLE_RATE / 1000) +
                " uri=" + source.uri.scheme + " quality=" + source.actualQuality +
                " cacheKey=" + (source.cacheKey != null),
        )
        val features = featureExtractor.extract(decoded, startMs)
        currentCoroutineContext().ensureActive()
        val provided = providerAnalysis?.analysis(TrackRefCodec.decode(mediaId))
        val analysis = if (provided != null) {
            BeatNetTrackAnalysis(
                bpm = provided.bpm,
                // Apple's own analysis is trusted, but how much it says is not the same thing: a full
                // beat grid with bar lines is the strongest answer, a bare tempo the weakest.
                confidence = when {
                    provided.beatsMs.size >= MIN_TRUSTED_BEATS && provided.barsMs.isNotEmpty() -> 0.9
                    provided.beatsMs.isNotEmpty() -> 0.7
                    else -> 0.4
                },
                beatsMs = provided.beatsMs,
                downbeatsMs = provided.barsMs,
                signals = features.signals,
                fromProvider = true,
            )
        } else {
            val activations = predict(features.values)
            currentCoroutineContext().ensureActive()
            BeatNetTemporalDecoder.decode(activations, startMs, features.signals)
        }
        Timber.tag(TAG).d(
            "pair analysis: mediaId=" + mediaId + " startMs=" + startMs +
                " provider=" + (provided != null) +
                " appleBeats=" + (provided?.beatsMs?.size ?: 0) +
                " appleBars=" + (provided?.barsMs?.size ?: 0) +
                " beats=" + analysis.beatsMs.size + " downbeats=" + analysis.downbeatsMs.size +
                " bpm=" + analysis.bpm + " signals=" + (analysis.signals != null),
        )
        return analysis.also { synchronized(cache) { cache[key] = it } }
    }

    private fun predict(features: FloatArray): Array<FloatArray> {
        require(features.size == BeatNetFeatureExtractor.FRAME_COUNT * BeatNetFeatureExtractor.FEATURE_COUNT)
        val flattened = checkNotNull(BeatNetNative.predict(features)) {
            "Native BeatNet inference failed"
        }
        check(flattened.size == BeatNetFeatureExtractor.FRAME_COUNT * 2) {
            "Native BeatNet returned ${flattened.size} values"
        }
        return Array(BeatNetFeatureExtractor.FRAME_COUNT) { frame ->
            floatArrayOf(flattened[frame * 2], flattened[frame * 2 + 1])
        }
    }

    override fun close() {
        closed = true
        val scans = synchronized(structureScans) {
            structureScans.values.toList().also { structureScans.clear() }
        }
        scans.forEach { it.cancel() }
        structureScope.cancel()
        synchronized(cache) { cache.clear() }
        synchronized(structureCache) { structureCache.clear() }
        synchronized(instrumentCache) { instrumentCache.clear() }
        structureAnalyzerInstance?.close()
        structureAnalyzerInstance = null
        instrumentAnalyzerInstance?.close()
        instrumentAnalyzerInstance = null
    }

    companion object {
        const val WINDOW_DURATION_MS = 32_000L
        /** StructuralFeatures scans at most the first 299 s (6000 frames at 24 kHz). */
        internal const val STRUCTURE_DURATION_MS = 299_000L
        internal const val MIN_STRUCTURE_DURATION_MS = 20_000L
        private const val STRUCTURE_CHUNK_MS = 30_000L

        /** Structural time after which only the first [INSTRUMENT_PARTIAL_FRAMES] get instrument rows. */
        private const val INSTRUMENT_FAST_BUDGET_MS = 2_500L
        private const val INSTRUMENT_SLOW_BUDGET_MS = 6_000L
        private const val INSTRUMENT_PARTIAL_FRAMES = 1_200
        private const val MAX_STRUCTURE_FRAMES = 6_000
        private const val TAG = "BeatNetAutoMixAnalyzer"
        private const val MIN_TRUSTED_BEATS = 8
    }
}

internal class AndroidAudioDecoder(
    private val context: Context,
    cache: Cache? = null,
    private val cacheDataSourceFactory: (Cache) -> CacheDataSource.Factory = {
        // Analysis closes each bounded read itself, so no smaller sink fragments are needed.
        CacheManager.getCacheDataSourceFactory(context, it, CacheDataSink.DEFAULT_FRAGMENT_SIZE)
    },
    private val streaming: (() -> DataSource)? = null,
) {
    private val sourceCache by lazy { cache ?: CacheManager.getSimpleCache(context) }

    suspend fun decode(uri: Uri, startMs: Long, durationMs: Long): FloatArray {
        return decode(ResolvedMediaSource(uri, actualQuality = "", cacheKey = null), startMs, durationMs)
    }

    suspend fun decode(source: ResolvedMediaSource, startMs: Long, durationMs: Long): FloatArray {
        val coroutineContext = currentCoroutineContext()
        return try {
            runInterruptible(Dispatchers.IO) {
                val extractor = MediaExtractor()
                var codec: MediaCodec? = null
                var dataSource: MediaDataSource? = null
                var streamSource: MediaDataSource? = null
                try {
                    val uri = source.uri
                    val stream = streaming
                    when {
                        source.cacheKey != null || uri.scheme in setOf("http", "https") -> {
                            dataSource = CacheMediaDataSource(source, sourceCache, cacheDataSourceFactory,
                                CacheManager.getUpstreamDataSourceFactory(context)) { coroutineContext.ensureActive() }
                            extractor.setDataSource(dataSource)
                        }
                        // A track that is only streamed has no file to point the extractor at; it is
                        // read through the engine's data source instead.
                        uri.scheme == AppleStreaming.SCHEME && stream != null -> {
                            streamSource = StreamingMediaDataSource(uri, stream)
                            extractor.setDataSource(streamSource)
                        }
                        else -> extractor.setDataSource(context, uri, emptyMap())
                    }
                    val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                        extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
                    } ?: error("No audio track is available for BeatNet analysis")
                    val inputFormat = extractor.getTrackFormat(trackIndex)
                    // Analysis is background work, not a real-time playback decoder.
                    inputFormat.setInteger(MediaFormat.KEY_PRIORITY, 1)
                    val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: error("Audio codec is unknown")
                    extractor.selectTrack(trackIndex)
                    val startUs = startMs * 1_000
                    val endUs = (startMs + durationMs) * 1_000
                    extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    // Many devices ship no ALAC decoder of their own (playback uses this app's), so
                    // lossless is decoded by the same decoder playback uses.
                    if (mime.equals(ALAC_MIME, ignoreCase = true)) {
                        return@runInterruptible decodeAlac(
                            extractor, inputFormat, startUs, endUs, durationMs, coroutineContext, streamSource,
                        )
                    }
                    // AC-3 / E-AC-3 (Dolby Atmos): the platform MediaCodec path produced no PCM for
                    // the Apple atmos:768 tracks (the extractor hands the ec-3 track over as
                    // audio/eac3, so MediaCodec could pick a decoder that emits nothing - 8x
                    // "Audio decoder returned no samples" in the 2026-12-15 log, only for Atmos
                    // tracks, while the player's own Dolby decoder plays them fine). Decode with the
                    // app's cadence-eac3 decoder instead: the same one Eac3AudioRenderer falls back
                    // to, which parses the E-AC-3 syncframe itself, ignores the JOC object layer and
                    // BS.775-downmixes the independent 5.1 bed to stereo - exactly the model input.
                    if (isEac3Mime(mime)) {
                        decodeEac3(
                            extractor, inputFormat, startUs, endUs, durationMs, coroutineContext,
                        )?.let { return@runInterruptible it }
                        // The native decoder could not use the packets: rewind for the platform path.
                        extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                    }
                    codec = MediaCodec.createDecoderByType(mime).apply {
                        configure(inputFormat, null, null, 0)
                        start()
                    }

                    val pcm = BeatNetPcmBuffer(durationMs)
                    var outputSampleRate = inputFormat.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
                    var outputChannels = inputFormat.integerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
                    var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
                    var inputEnded = false
                    var outputEnded = false
                    val info = MediaCodec.BufferInfo()
                    while (!outputEnded) {
                        coroutineContext.ensureActive()
                        if (!inputEnded) {
                            val inputIndex = codec.dequeueInputBuffer(10_000)
                            if (inputIndex >= 0) {
                                val buffer = codec.getInputBuffer(inputIndex) ?: error("Audio decoder input is unavailable")
                                val sampleTime = extractor.sampleTime
                                // Negative presentation times are the edit-list / encoder-delay
                                // pre-roll of the track (the E-AC-3 Atmos tracks start at -51 ms);
                                // only -1 means "no sample". BeatNetPcmBuffer skips the frames
                                // before the requested window, so feed them like any other sample.
                                val size = if (sampleTime == NO_SAMPLE_TIME || sampleTime >= endUs) {
                                    -1
                                } else {
                                    extractor.readSampleData(buffer, 0)
                                }
                                if (size < 0) {
                                    codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    inputEnded = true
                                } else {
                                    codec.queueInputBuffer(inputIndex, 0, size, sampleTime, 0)
                                    extractor.advance()
                                }
                            }
                        }
                        when (val outputIndex = codec.dequeueOutputBuffer(info, 10_000)) {
                            MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                                val format = codec.outputFormat
                                outputSampleRate = format.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, outputSampleRate)
                                outputChannels = format.integerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, outputChannels)
                                pcmEncoding = format.integerOrDefault(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
                            }
                            MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                            else -> if (outputIndex >= 0) {
                                if (info.size > 0 && info.presentationTimeUs < endUs) {
                                    val output = codec.getOutputBuffer(outputIndex)
                                    if (output != null) {
                                        pcm.append(
                                            buffer = output,
                                            offset = info.offset,
                                            size = info.size,
                                            presentationTimeUs = info.presentationTimeUs,
                                            channels = outputChannels,
                                            encoding = pcmEncoding,
                                            sampleRate = outputSampleRate,
                                            requestedStartUs = startUs,
                                            requestedEndUs = endUs,
                                        )
                                    }
                                }
                                outputEnded = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                                codec.releaseOutputBuffer(outputIndex, false)
                            }
                        }
                    }
                    pcm.finish()
                    check(pcm.sampleCount > 0) {
                        "Audio decoder returned no samples (mime=" + mime + ", channels=" + outputChannels +
                            ", rate=" + outputSampleRate + ")"
                    }
                    pcm.samples
                } finally {
                    runCatching { codec?.stop() }
                    runCatching { codec?.release() }
                    runCatching { extractor.release() }
                    runCatching { dataSource?.close() }
                    runCatching { streamSource?.close() }
                }
            }
        } catch (error: Exception) {
            // Native extractors can translate a cancelled callback into IOException.
            coroutineContext.ensureActive()
            throw error
        }
    }
}

/**
 * Decodes an AC-3 / E-AC-3 track packet by packet with the app's own cadence-eac3 decoder
 * ([Eac3DecoderSession], the one Eac3AudioRenderer uses when the platform has no Dolby decoder).
 *
 * Each extractor sample is one AC-3 / E-AC-3 access unit: the decoder parses its first (independent)
 * syncframe, ignores any JOC dependent substreams and BS.775-downmixes the 5.1 bed to stereo PCM,
 * which BeatNetPcmBuffer then folds to the mono model input like any stereo source. This is the
 * Atmos path the platform MediaCodec decoder never produced PCM for. Returns null when the native
 * decoder is unavailable or the packets decode to nothing, so the caller can fall back to MediaCodec.
 */
private fun decodeEac3(
    extractor: MediaExtractor,
    inputFormat: MediaFormat,
    startUs: Long,
    endUs: Long,
    durationMs: Long,
    coroutineContext: kotlin.coroutines.CoroutineContext,
): FloatArray? {
    val mime = inputFormat.getString(MediaFormat.KEY_MIME).orEmpty()
    val sampleRate = inputFormat.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 48_000)
    // The native session always outputs stereo (its channels argument is clamped to 1..2 and only
    // kept for compatibility), so ask for the stereo mix we feed to the mono analysis buffer.
    val session = try {
        Eac3DecoderSession.open(sampleRate, 2, false)
    } catch (failed: Throwable) {
        Timber.tag(DECODE_TAG).w(failed, "eac3: native decoder unavailable for " + mime)
        null
    } ?: return null
    try {
        val pcm = BeatNetPcmBuffer(durationMs)
        val packet = ByteBuffer.allocateDirect(EAC3_PACKET_CAPACITY)
        val output = ByteBuffer.allocateDirect(session.maxOutputBytes).order(ByteOrder.LITTLE_ENDIAN)
        var packets = 0
        var decoded = 0
        var failed = 0
        var consecutiveFailed = 0
        var firstPts: Long? = null
        var firstSync = -1
        val initialSampleTime = extractor.sampleTime
        while (true) {
            coroutineContext.ensureActive()
            val sampleTime = extractor.sampleTime
            // -1 is MediaExtractor's "no sample"; the negative values before it are the
            // edit-list pre-roll (Apple's Atmos streams start at about -51 ms) and must be decoded,
            // with BeatNetPcmBuffer dropping the frames before the requested window.
            if (sampleTime == NO_SAMPLE_TIME || sampleTime >= endUs) break
            packet.clear()
            val size = extractor.readSampleData(packet, 0)
            if (size < 0) break
            if (size == 0) {
                extractor.advance()
                continue
            }
            val sync = if (size >= 2) {
                ((packet.get(0).toInt() and 0xFF) shl 8) or (packet.get(1).toInt() and 0xFF)
            } else {
                -1
            }
            val streamType = if (size >= 3) (packet.get(2).toInt() shr 6) and 0x03 else -1
            val bsid = if (size >= 5) (packet.get(4).toInt() shr 3) and 0x1F else -1
            if (packets == 0) firstSync = sync
            packets++
            output.clear()
            val written = try {
                session.decode(packet, 0, size, output, false)
            } catch (error: Exception) {
                failed++
                consecutiveFailed++
                if (failed <= 2) {
                    Timber.tag(DECODE_TAG).w(
                        error, "eac3: native decode threw: mime=" + mime + " size=" + size +
                            " sync=" + Integer.toHexString(sync),
                    )
                }
                if (consecutiveFailed >= EAC3_MAX_CONSECUTIVE_FAILURES) {
                    Timber.tag(DECODE_TAG).w(
                        "eac3: aborting the native decode: " + consecutiveFailed + " packets in a row failed" +
                            " (mime=" + mime + " sampleTime=" + sampleTime + ")",
                    )
                    return null
                }
                extractor.advance()
                continue
            }
            if (written < 0) {
                // JOC streams carry dependent substreams (strmtyp=1) in their own access units; the
                // cadence-eac3 decoder only decodes independent ones. Skip a rejected packet and keep
                // going: the independent substreams still cover the timeline (an access unit that
                // contains both decodes its independent frame first). Two log lines are enough.
                failed++
                consecutiveFailed++
                if (failed <= 2) {
                    Timber.tag(DECODE_TAG).w(
                        "eac3: native decoder rejected a packet: mime=" + mime + " size=" + size +
                            " sync=" + Integer.toHexString(sync) + " strmtyp=" + streamType + " bsid=" + bsid +
                            " err=" + written + " decoded=" + decoded,
                    )
                }
                // A rejected dependent-substream AU is expected (one or two in a row); a long run of
                // rejected packets means the independent audio itself is not decodable here, and the
                // timeline would silently compress if we kept going: hand the window back to the
                // platform decoder instead.
                if (consecutiveFailed >= EAC3_MAX_CONSECUTIVE_FAILURES) {
                    Timber.tag(DECODE_TAG).w(
                        "eac3: aborting the native decode: " + consecutiveFailed + " packets in a row rejected" +
                            " (mime=" + mime + " sampleTime=" + sampleTime + " strmtyp=" + streamType +
                            " bsid=" + bsid + ")",
                    )
                    return null
                }
                extractor.advance()
                continue
            }
            if (written > 0) {
                consecutiveFailed = 0
                if (firstPts == null) firstPts = sampleTime
                pcm.append(
                    buffer = output,
                    offset = 0,
                    size = written,
                    presentationTimeUs = sampleTime,
                    channels = 2,
                    encoding = AudioFormat.ENCODING_PCM_16BIT,
                    sampleRate = sampleRate,
                    requestedStartUs = startUs,
                    requestedEndUs = endUs,
                )
                decoded++
            }
            extractor.advance()
        }
        pcm.finish()
        if (pcm.sampleCount == 0) {
            Timber.tag(DECODE_TAG).w(
                "eac3: native decoder produced no PCM: mime=" + mime + " packets=" + packets +
                    " decoded=" + decoded + " failed=" + failed + " firstSync=" + Integer.toHexString(firstSync) +
                    " firstPts=" + firstPts + " initialSampleTime=" + initialSampleTime +
                    " windowUs=" + startUs + ".." + endUs,
            )
            return null
        }
        Timber.tag(DECODE_TAG).d(
            "eac3: native decode ok: mime=" + mime + " packets=" + packets + " decoded=" + decoded +
                " failed=" + failed + " pcm=" + pcm.sampleCount + " firstPts=" + firstPts,
        )
        return pcm.samples
    } finally {
        session.close()
    }
}

/**
 * Decodes an ALAC track packet by packet with the app's own decoder. [coroutineContext] is only read,
 * so the caller's cancellation is honoured between packets.
 */
private fun decodeAlac(
    extractor: MediaExtractor,
    inputFormat: MediaFormat,
    startUs: Long,
    endUs: Long,
    durationMs: Long,
    coroutineContext: kotlin.coroutines.CoroutineContext,
    stream: MediaDataSource?,
): FloatArray {
    val cookie = alacCookie(inputFormat) ?: stream?.let(::alacCookieFromStream)
        ?: error("ALAC track exposes no magic cookie")
    // A native library that is not loaded makes this an analysis miss, never a crash.
    val session = try {
        AlacDecoderSession.open(cookie, false)
    } catch (failed: Throwable) {
        null
    } ?: error("ALAC decoder could not be opened")
    try {
        val pcm = BeatNetPcmBuffer(durationMs)
        val channels = inputFormat.integerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
        val sampleRate = inputFormat.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
        val packet = ByteBuffer.allocateDirect(ALAC_PACKET_CAPACITY)
        val output = ByteBuffer.allocateDirect(session.maxOutputBytes)
        while (true) {
            coroutineContext.ensureActive()
            val sampleTime = extractor.sampleTime
            if (sampleTime == NO_SAMPLE_TIME || sampleTime >= endUs) break
            packet.clear()
            val size = extractor.readSampleData(packet, 0)
            if (size < 0) break
            val written = session.decode(packet, 0, size, output, false)
            if (written < 0) error("ALAC analysis decode failed ($written)")
            pcm.append(output, 0, written, sampleTime, channels, AudioFormat.ENCODING_PCM_16BIT, sampleRate, startUs, endUs)
            extractor.advance()
        }
        pcm.finish()
        check(pcm.sampleCount > 0) { "Audio decoder returned no samples" }
        return pcm.samples
    } finally {
        session.close()
    }
}

/**
 * The ALAC magic cookie the extractor exposes for an MP4 track: the 24 byte ALACSpecificConfig. An
 * extractor may hand over just that, the atom payload behind its version and flags, or the whole
 * `alac` atom; in every case the configuration is what the bytes end with.
 */
private fun alacCookie(format: MediaFormat): ByteArray? {
    val specific = format.getByteBuffer(ALAC_CODEC_SPECIFIC_DATA_KEY) ?: return null
    val bytes = ByteArray(specific.remaining())
    specific.duplicate().get(bytes)
    if (bytes.size == ALAC_CONFIG_SIZE) return bytes
    if (bytes.size < ALAC_CONFIG_SIZE + ALAC_ATOM_PREFIX_SIZE) return null
    return bytes.copyOfRange(bytes.size - ALAC_CONFIG_SIZE, bytes.size)
}

/**
 * The ALAC configuration inside a stream's own header, for an extractor that exposes none. The stream
 * is read at its start, where the clear initialisation segment carries the sample entry.
 */
private fun alacCookieFromStream(source: MediaDataSource): ByteArray? = try {
    val head = ByteArray(ALAC_HEADER_SEARCH_BYTES)
    var length = 0
    while (length < head.size) {
        val read = source.readAt(length.toLong(), head, length, head.size - length)
        if (read <= 0) break
        length += read
    }
    var index = 4
    var found: ByteArray? = null
    while (index + ALAC_ATOM_SIZE <= length) {
        val size = ((head[index].toInt() and 0xFF) shl 24) or ((head[index + 1].toInt() and 0xFF) shl 16) or
            ((head[index + 2].toInt() and 0xFF) shl 8) or (head[index + 3].toInt() and 0xFF)
        val isAlac = size == ALAC_ATOM_SIZE && ALAC_ATOM_TYPE.indices.all { offset ->
            head[index + 4 + offset] == ALAC_ATOM_TYPE[offset]
        }
        if (isAlac) {
            found = head.copyOfRange(index + ALAC_ATOM_PREFIX_SIZE, index + ALAC_ATOM_SIZE)
            break
        }
        index++
    }
    found
} catch (_: IOException) {
    null
}

private const val ALAC_MIME = "audio/alac"
private val ALAC_ATOM_TYPE = byteArrayOf('a'.code.toByte(), 'l'.code.toByte(), 'a'.code.toByte(), 'c'.code.toByte())

/** How far into a stream the `alac` sample entry is looked for. */
private const val ALAC_HEADER_SEARCH_BYTES = 64 * 1024
private const val ALAC_CODEC_SPECIFIC_DATA_KEY = "csd-0"

/** Box header (size and type) plus version and flags: what stands before the configuration in the atom. */
private const val ALAC_ATOM_PREFIX_SIZE = 12
private const val ALAC_CONFIG_SIZE = 24

/** The whole `alac` atom: its header, the version and flags, and the configuration. */
private const val ALAC_ATOM_SIZE = ALAC_ATOM_PREFIX_SIZE + ALAC_CONFIG_SIZE
private const val ALAC_PACKET_CAPACITY = 4 * 1024 * 1024

/**
 * One MP4 access unit (one extractor sample) can hold the independent syncframe plus JOC dependent
 * substreams (up to a few syncframes, 4 KiB each in E-AC-3); 64 KiB is far above the largest one.
 * The cadence-eac3 decoder decodes the first (independent) syncframe and ignores the rest.
 */
private const val EAC3_PACKET_CAPACITY = 64 * 1024

/** A run this long of rejected packets means the independent audio itself is not decodable. */
private const val EAC3_MAX_CONSECUTIVE_FAILURES = 8

/**
 * MediaExtractor.sampleTime's "no current sample" value. Negative presentation times other than
 * -1 are real: the first samples of an edit-listed track carry the encoder-delay pre-roll (Apple's
 * E-AC-3 Atmos streams start at about -51 ms, the ALAC ones at 0). The old "< 0" test treated that
 * pre-roll as end-of-stream and returned no PCM for every Atmos track.
 */
private const val NO_SAMPLE_TIME = -1L
private const val DECODE_TAG = "BeatNetAutoMixAnalyzer"

/** Resamples directly into the model's bounded window without retaining source-rate PCM. */
internal class BeatNetPcmBuffer(durationMs: Long) {
    init {
        require(durationMs in 1..BeatNetAutoMixAnalyzer.WINDOW_DURATION_MS)
    }

    val samples = FloatArray(((durationMs * SAMPLE_RATE + 999) / 1_000).toInt())
    var sampleCount = 0
        private set
    private var sourceRate = 0
    private var sourceFrames = 0L
    private var previousSample = 0f

    fun append(
        buffer: ByteBuffer,
        offset: Int,
        size: Int,
        presentationTimeUs: Long,
        channels: Int,
        encoding: Int,
        sampleRate: Int,
        requestedStartUs: Long,
        requestedEndUs: Long,
    ) {
        require(sampleRate > 0 && channels > 0)
        if (sourceRate > 0 && sourceFrames * SAMPLE_RATE / sourceRate >= samples.size) return
        val bytesPerSample = when (encoding) {
            AudioFormat.ENCODING_PCM_FLOAT, AudioFormat.ENCODING_PCM_32BIT -> 4
            AudioFormat.ENCODING_PCM_24BIT_PACKED -> 3
            AudioFormat.ENCODING_PCM_8BIT -> 1
            AudioFormat.ENCODING_PCM_16BIT -> 2
            else -> error("Unsupported analysis PCM encoding: $encoding")
        }
        val frameSize = bytesPerSample * channels
        val frameCount = size / frameSize
        val skipFrames = ((requestedStartUs - presentationTimeUs).coerceAtLeast(0) * sampleRate / 1_000_000)
            .coerceAtMost(frameCount.toLong()).toInt()
        val endFrames = ((requestedEndUs - presentationTimeUs).coerceAtLeast(0) * sampleRate / 1_000_000)
            .coerceIn(skipFrames.toLong(), frameCount.toLong()).toInt()
        if (skipFrames == endFrames) return
        check(sourceRate == 0 || sourceRate == sampleRate) { "Analysis sample rate changed while decoding" }
        sourceRate = sampleRate
        val source = buffer.duplicate().order(ByteOrder.LITTLE_ENDIAN).apply {
            limit(offset + endFrames * frameSize)
            position(offset + skipFrames * frameSize)
        }
        val frame = if (channels > 2) FloatArray(channels) else null
        repeat(endFrames - skipFrames) {
            val mono = if (frame == null) {
                var sum = 0f
                repeat(channels) { sum += source.readAnalysisPcmSample(encoding) }
                sum / channels
            } else {
                // Dolby Atmos (E-AC-3 JOC) is 7.1.4 PCM on the platform decoder: apply the same
                // BS.775 downmix the karaoke processor feeds its model (FL FR FC LFE BL BR SL SR
                // TFL TFR TBL TBR; centre -3 dB, surround -6 dB, height -9 dB, LFE left out) and
                // fold the stereo result to mono.
                for (channel in 0 until channels) frame[channel] = source.readAnalysisPcmSample(encoding)
                var left = 0f
                var right = 0f
                for (channel in 0 until channels) {
                    val sample = frame[channel]
                    when (channel) {
                        0 -> left += sample
                        1 -> right += sample
                        2 -> {
                            left += CENTER_WEIGHT * sample
                            right += CENTER_WEIGHT * sample
                        }
                        3 -> Unit
                        else -> {
                            val weight = if (channel >= 8) HEIGHT_WEIGHT else SURROUND_WEIGHT
                            if (channel % 2 == 0) left += weight * sample else right += weight * sample
                        }
                    }
                }
                (left + right) * 0.5f * DOWNMIX_SCALE
            }
            // Keep interpolation phase across codec buffers, including the previous mono frame.
            while (sampleCount < samples.size && sampleCount.toLong() * sourceRate <= sourceFrames * SAMPLE_RATE) {
                val fraction = if (sourceFrames == 0L) 1f else {
                    (sampleCount.toLong() * sourceRate - (sourceFrames - 1) * SAMPLE_RATE).toFloat() / SAMPLE_RATE
                }
                samples[sampleCount++] = previousSample * (1 - fraction) + mono * fraction
            }
            previousSample = mono
            sourceFrames++
            if (sourceFrames * SAMPLE_RATE / sourceRate >= samples.size) return
        }
    }

    fun finish() {
        if (sourceRate == 0) return
        val count = (sourceFrames * SAMPLE_RATE / sourceRate).coerceAtMost(samples.size.toLong()).toInt()
        // Match the original linear resampler's length and final-frame extension for short inputs.
        if (sampleCount > count) samples.fill(0f, count, sampleCount)
        while (sampleCount < count) samples[sampleCount++] = previousSample
        sampleCount = count
    }

    companion object {
        const val SAMPLE_RATE = 22_050

        /** BS.775 downmix weights for the multichannel (Atmos 7.1.4) PCM, matching karaoke's. */
        const val CENTER_WEIGHT = 0.707f
        const val SURROUND_WEIGHT = 0.5f
        const val HEIGHT_WEIGHT = 0.35f
        const val DOWNMIX_SCALE = 0.5f
    }
}

/// The MIME types the cadence-eac3 decoder (or the platform Dolby decoder) handles.
internal fun isEac3Mime(mime: String): Boolean = when {
    mime.equals("audio/eac3-joc", ignoreCase = true) -> true
    mime.equals("audio/eac3", ignoreCase = true) -> true
    mime.equals("audio/eac-3", ignoreCase = true) -> true
    mime.equals("audio/ac3", ignoreCase = true) -> true
    mime.equals("audio/ac-3", ignoreCase = true) -> true
    else -> false
}

internal fun ByteBuffer.readAnalysisPcmSample(encoding: Int): Float = when (encoding) {
    AudioFormat.ENCODING_PCM_FLOAT -> float.let { if (it.isFinite()) it.coerceIn(-1f, 1f) else 0f }
    AudioFormat.ENCODING_PCM_8BIT -> (get().toInt() and 0xff).minus(128) / 128f
    AudioFormat.ENCODING_PCM_16BIT -> short / 32768f
    AudioFormat.ENCODING_PCM_32BIT -> int / 2147483648f
    AudioFormat.ENCODING_PCM_24BIT_PACKED -> {
        val sample = (get().toInt() and 0xff) or
            ((get().toInt() and 0xff) shl 8) or (get().toInt() shl 16)
        sample / 8388608f
    }
    else -> error("Unsupported analysis PCM encoding: $encoding")
}

private fun MediaFormat.integerOrDefault(key: String, default: Int): Int =
    if (containsKey(key)) getInteger(key) else default

/** The model's input plus the per-frame signals a transition is scored with. */
private class BeatNetFeatures(val values: FloatArray, val signals: AutoMixWindowSignals)

private class BeatNetFeatureExtractor {
    private data class WeightedBin(val index: Int, val weight: Float)

    private val window = FloatArray(FRAME_SIZE) { index ->
        (0.5 - 0.5 * cos(2 * PI * index / FRAME_SIZE)).toFloat()
    }
    private val filterBank = makeFilters()
    private val filters = filterBank.first
    private val centerFrequencies = filterBank.second

    fun extract(samples: FloatArray, regionStartMs: Long): BeatNetFeatures {
        require(samples.size == SAMPLE_RATE * WINDOW_SECONDS)
        val values = FloatArray(FRAME_COUNT * FEATURE_COUNT)
        val rawEnergy = FloatArray(FRAME_COUNT)
        val lowRatios = FloatArray(FRAME_COUNT)
        val midRatios = FloatArray(FRAME_COUNT)
        val highRatios = FloatArray(FRAME_COUNT)
        val spectralFlux = FloatArray(FRAME_COUNT)
        val previousBands = FloatArray(BAND_COUNT)
        val real = DoubleArray(FFT_SIZE)
        val imaginary = DoubleArray(FFT_SIZE)
        for (frameIndex in 0 until FRAME_COUNT) {
            real.fill(0.0)
            imaginary.fill(0.0)
            val start = frameIndex * HOP_SIZE - FRAME_SIZE / 2
            var energy = 0.0
            for (windowIndex in 0 until FRAME_SIZE) {
                val sampleIndex = start + windowIndex
                if (sampleIndex in samples.indices) {
                    val sample = samples[sampleIndex]
                    real[windowIndex] = (sample * window[windowIndex]).toDouble()
                    energy += sample.toDouble() * sample
                }
            }
            // The energy a frame carries is measured before the window, the way MeloX measures it.
            rawEnergy[frameIndex] = sqrt(energy / FRAME_SIZE).toFloat()
            fft(real, imaginary)
            val magnitudes = DoubleArray(FFT_BIN_COUNT) { index ->
                sqrt(real[index] * real[index] + imaginary[index] * imaginary[index]) * 0.5
            }
            val offset = frameIndex * FEATURE_COUNT
            var lowMagnitude = 0f
            var midMagnitude = 0f
            var highMagnitude = 0f
            var lowCount = 0
            var midCount = 0
            var highCount = 0
            var flux = 0f
            for (bandIndex in 0 until BAND_COUNT) {
                var magnitude = 0.0
                for (weighted in filters[bandIndex]) magnitude += magnitudes[weighted.index] * weighted.weight
                val logarithmic = log10(magnitude + 1).toFloat()
                val positiveDelta = max(logarithmic - previousBands[bandIndex], 0f)
                values[offset + bandIndex] = logarithmic
                values[offset + BAND_COUNT + bandIndex] = positiveDelta
                previousBands[bandIndex] = logarithmic
                flux += positiveDelta
                when (centerFrequencies[bandIndex]) {
                    in 0.0..<250.0 -> {
                        lowMagnitude += logarithmic
                        lowCount++
                    }
                    in 250.0..<4_000.0 -> {
                        midMagnitude += logarithmic
                        midCount++
                    }
                    else -> {
                        highMagnitude += logarithmic
                        highCount++
                    }
                }
            }
            val lowAverage = lowMagnitude / max(lowCount, 1)
            val midAverage = midMagnitude / max(midCount, 1)
            val highAverage = highMagnitude / max(highCount, 1)
            val spectralTotal = max(lowAverage + midAverage + highAverage, Float.MIN_VALUE)
            lowRatios[frameIndex] = lowAverage / spectralTotal
            midRatios[frameIndex] = midAverage / spectralTotal
            highRatios[frameIndex] = highAverage / spectralTotal
            spectralFlux[frameIndex] = if (frameIndex == 0) 0f else flux
        }
        val normalizedEnergy = normalizeEnergy(rawEnergy)
        return BeatNetFeatures(
            values = values,
            signals = AutoMixWindowSignals(
                regionStartMs = regionStartMs,
                energy = normalizedEnergy,
                loudnessDb = FloatArray(FRAME_COUNT) { index -> decibels(rawEnergy[index]) },
                low = lowRatios,
                mid = midRatios,
                high = highRatios,
                novelty = makeSpectralNovelty(spectralFlux, normalizedEnergy),
            ),
        )
    }

    /** 0..1 against a reference that keeps a quiet passage quiet instead of stretching it to full scale. */
    private fun normalizeEnergy(values: FloatArray): FloatArray {
        val sorted = values.sortedArray()
        val maximum = sorted.lastOrNull() ?: return values
        if (maximum <= 0f) return values
        val highIndex = min(((sorted.size - 1) * 0.9).toInt(), sorted.size - 1)
        val reference = max(max(sorted[highIndex], maximum * 0.25f), Float.MIN_VALUE)
        return FloatArray(values.size) { index -> (values[index] / reference).coerceIn(0f, 1f) }
    }

    private fun makeSpectralNovelty(spectralFlux: FloatArray, normalizedEnergy: FloatArray): FloatArray {
        val normalizedFlux = normalizeEnergy(spectralFlux)
        val smoothedEnergy = movingAverage(normalizedEnergy, radius = 10)
        val combined = FloatArray(normalizedFlux.size) { index ->
            val previousIndex = max(index - 25, 0)
            normalizedFlux[index] * 0.72f + abs(smoothedEnergy[index] - smoothedEnergy[previousIndex]) * 0.28f
        }
        return normalizeEnergy(combined)
    }

    private fun movingAverage(values: FloatArray, radius: Int): FloatArray {
        if (values.isEmpty()) return values
        val prefix = FloatArray(values.size + 1)
        for (index in values.indices) prefix[index + 1] = prefix[index] + values[index]
        return FloatArray(values.size) { index ->
            val lower = max(index - radius, 0)
            val upper = min(index + radius + 1, values.size)
            (prefix[upper] - prefix[lower]) / max(upper - lower, 1)
        }
    }

    private fun decibels(rootMeanSquare: Float): Float = max(20 * log10(max(rootMeanSquare, 1e-6f)), -120f)

    private fun makeFilters(): Pair<List<List<WeightedBin>>, DoubleArray> {
        val originalBinCount = 705
        val originalSpacing = SAMPLE_RATE.toDouble() / (originalBinCount * 2)
        val left = floor(log2(30.0 / 440.0) * 24).toInt()
        val right = ceil(log2(17_000.0 / 440.0) * 24).toInt()
        val originalBins = ArrayList<Int>()
        for (exponent in left until right) {
            val frequency = 440 * 2.0.pow(exponent / 24.0)
            if (frequency !in 30.0..17_000.0) continue
            val bin = (frequency / originalSpacing).roundToInt().coerceIn(1, originalBinCount - 1)
            if (originalBins.lastOrNull() != bin) originalBins += bin
        }
        val fftSpacing = SAMPLE_RATE.toDouble() / FFT_SIZE
        val result = (0 until originalBins.size - 2).map { index ->
            val start = (originalBins[index] * originalSpacing / fftSpacing).roundToInt()
            val center = (originalBins[index + 1] * originalSpacing / fftSpacing).roundToInt()
            val stop = (originalBins[index + 2] * originalSpacing / fftSpacing).roundToInt()
            val raw = (start until min(stop, FFT_BIN_COUNT)).mapNotNull { bin ->
                val weight = if (bin < center) (bin - start).toFloat() / max(center - start, 1)
                else (stop - bin).toFloat() / max(stop - center, 1)
                weight.takeIf { it > 0 }?.let { WeightedBin(bin, it) }
            }
            val sum = raw.sumOf { it.weight.toDouble() }.toFloat().coerceAtLeast(Float.MIN_VALUE)
            raw.map { WeightedBin(it.index, it.weight / sum) }
        }
        check(result.size == BAND_COUNT) { "BeatNet filter bank has ${result.size} bands instead of $BAND_COUNT" }
        // Each filter spans three neighbouring original bins, so its centre is the middle one.
        val centers = DoubleArray(result.size) { index -> originalBins[index + 1] * originalSpacing }
        return result to centers
    }

    private fun fft(real: DoubleArray, imaginary: DoubleArray) {
        var j = 0
        for (i in 1 until FFT_SIZE) {
            var bit = FFT_SIZE shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imaginary[i]; imaginary[i] = imaginary[j]; imaginary[j] = ti
            }
        }
        var length = 2
        while (length <= FFT_SIZE) {
            val angle = -2 * PI / length
            val wLengthReal = cos(angle)
            val wLengthImaginary = sin(angle)
            var start = 0
            while (start < FFT_SIZE) {
                var wr = 1.0
                var wi = 0.0
                for (offset in 0 until length / 2) {
                    val even = start + offset
                    val odd = even + length / 2
                    val oddReal = real[odd] * wr - imaginary[odd] * wi
                    val oddImaginary = real[odd] * wi + imaginary[odd] * wr
                    real[odd] = real[even] - oddReal
                    imaginary[odd] = imaginary[even] - oddImaginary
                    real[even] += oddReal
                    imaginary[even] += oddImaginary
                    val nextWr = wr * wLengthReal - wi * wLengthImaginary
                    wi = wr * wLengthImaginary + wi * wLengthReal
                    wr = nextWr
                }
                start += length
            }
            length = length shl 1
        }
    }

    companion object {
        const val SAMPLE_RATE = BeatNetPcmBuffer.SAMPLE_RATE
        const val FRAME_COUNT = 1_600
        const val FEATURE_COUNT = 272
        private const val WINDOW_SECONDS = 32
        private const val FRAME_SIZE = 1_411
        private const val HOP_SIZE = 441
        private const val FFT_SIZE = 2_048
        private const val FFT_BIN_COUNT = FFT_SIZE / 2
        private const val BAND_COUNT = FEATURE_COUNT / 2
        private fun log2(value: Double) = ln(value) / ln(2.0)
    }
}

private object BeatNetTemporalDecoder {
    private const val FRAMES_PER_SECOND = 50.0

    fun decode(activations: Array<FloatArray>, regionStartMs: Long, signals: AutoMixWindowSignals): BeatNetTrackAnalysis {
        require(activations.size == BeatNetFeatureExtractor.FRAME_COUNT)
        val beats = FloatArray(activations.size) { activations[it][0] }
        val downbeats = FloatArray(activations.size) { activations[it][1] }
        val lags = 12..55
        val scores = FloatArray(lags.count()) { autocorrelation(beats, lags.first + it) }
        var bestLag = lags.first + scores.indices.maxBy { scores[it] }
        val bpm = FRAMES_PER_SECOND * 60 / bestLag
        if (bpm > 180 && bestLag * 2 in lags && score(scores, bestLag * 2, lags) >= score(scores, bestLag, lags) * 0.86f) {
            bestLag *= 2
        } else if (bpm < 75 && bestLag / 2 in lags && score(scores, bestLag / 2, lags) >= score(scores, bestLag, lags) * 0.9f) {
            bestLag /= 2
        }
        val phase = (0 until bestLag).maxBy { candidate ->
            var sum = 0f
            var frame = candidate
            while (frame < beats.size) { sum += beats[frame]; frame += bestLag }
            sum
        }
        val beatFrames = ArrayList<Int>()
        var nominal = phase
        while (nominal < beats.size) {
            val frame = ((nominal - 2).coerceAtLeast(0)..(nominal + 2).coerceAtMost(beats.lastIndex)).maxBy { beats[it] }
            if (beatFrames.lastOrNull() != frame) beatFrames += frame
            nominal += bestLag
        }
        val downbeatPhase = (0 until 4).maxBy { candidate ->
            var sum = 0f
            var index = candidate
            while (index < beatFrames.size) { sum += downbeats[beatFrames[index]]; index += 4 }
            sum
        }
        val downbeatFrames = beatFrames.filterIndexed { index, _ -> index % 4 == downbeatPhase }
        val background = beats.average().toFloat()
        val beatMean = beatFrames.sumOf { beats[it].toDouble() }.toFloat() / beatFrames.size.coerceAtLeast(1)
        val downbeatMean = downbeatFrames.sumOf { downbeats[it].toDouble() }.toFloat() / downbeatFrames.size.coerceAtLeast(1)
        val contrast = max((beatMean - background) / max(1 - background, 0.01f), 0f)
        val correlation = score(scores, bestLag, lags).coerceAtLeast(0f)
        val confidence = (contrast * 0.5f + correlation * 0.35f + downbeatMean * 0.15f).coerceIn(0f, 1f).toDouble()
        fun frameToMs(frame: Int) = regionStartMs + (frame * 1_000 / FRAMES_PER_SECOND).roundToInt()
        return BeatNetTrackAnalysis(
            bpm = FRAMES_PER_SECOND * 60 / bestLag,
            confidence = confidence,
            beatsMs = beatFrames.map(::frameToMs).toLongArray(),
            downbeatsMs = downbeatFrames.map(::frameToMs).toLongArray(),
            signals = signals,
        )
    }

    private fun autocorrelation(values: FloatArray, lag: Int): Float {
        var numerator = 0f
        var leftEnergy = 0f
        var rightEnergy = 0f
        for (index in lag until values.size) {
            val left = values[index]
            val right = values[index - lag]
            numerator += left * right
            leftEnergy += left * left
            rightEnergy += right * right
        }
        return numerator / max(sqrt(leftEnergy * rightEnergy), Float.MIN_VALUE)
    }

    private fun score(scores: FloatArray, lag: Int, range: IntRange) = scores[lag - range.first]
}
