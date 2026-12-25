package com.ljyh.mei.playback.automix

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import app.cadence.backend.api.AlacDecoderSession
import app.cadence.backend.api.Eac3DecoderSession
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import timber.log.Timber
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.coroutines.CoroutineContext

/**
 * Decodes a slice of a local/downloaded audio file into mono 22.05 kHz PCM.
 *
 * [decode] returns only the samples actually decoded for `[startMs, startMs + durationMs)`; the
 * tail is not padded. A slice near the end of the file may therefore be shorter than requested.
 */
internal interface LocalPcmDecoder {
    suspend fun decode(uri: Uri, startMs: Long, durationMs: Long): FloatArray
}

/**
 * MediaExtractor/MediaCodec decoder for local audio files (`content://` and `file://`).
 *
 * ALAC and AC-3/E-AC-3 use the app's native decoder sessions (some devices lack or ship a broken
 * platform decoder for those); everything else goes through the platform MediaCodec decoder.
 * Streaming and cache data sources are intentionally not handled here: the loudness analyzer only
 * reads files that already live on the device.
 */
internal class AndroidLocalPcmDecoder(
    private val context: Context,
) : LocalPcmDecoder {
    override suspend fun decode(uri: Uri, startMs: Long, durationMs: Long): FloatArray {
        val coroutineContext = currentCoroutineContext()
        return try {
            runInterruptible(Dispatchers.IO) {
                decodeBlocking(uri, startMs, durationMs, coroutineContext)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // Native extractors can translate a cancelled callback into IOException.
            coroutineContext.ensureActive()
            Timber.tag(DECODE_TAG).w(
                error,
                "Local analysis decode failed: scheme=" + uri.scheme + " startMs=" + startMs +
                    " durationMs=" + durationMs,
            )
            throw error
        }
    }

    private fun decodeBlocking(
        uri: Uri,
        startMs: Long,
        durationMs: Long,
        coroutineContext: CoroutineContext,
    ): FloatArray {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            // Local files only: content:// goes through the ContentResolver, file:// through its
            // path. Streaming/cache sources are deliberately not decoded here.
            val scheme = uri.scheme
            check(scheme == null || scheme == "content" || scheme == "file") {
                "Local loudness analysis only supports content:// and file:// URIs (scheme=" + scheme + ")"
            }
            extractor.setDataSource(context, uri, emptyMap())
            val trackIndex = (0 until extractor.trackCount).firstOrNull { index ->
                extractor.getTrackFormat(index).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: error("No audio track is available for loudness analysis")
            val inputFormat = extractor.getTrackFormat(trackIndex)
            // Analysis is background work, not a real-time playback decoder.
            inputFormat.setInteger(MediaFormat.KEY_PRIORITY, 1)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: error("Audio codec is unknown")
            extractor.selectTrack(trackIndex)
            val startUs = startMs * 1_000L
            val endUs = (startMs + durationMs) * 1_000L
            extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            // Many devices ship no ALAC decoder of their own (playback uses this app's), so
            // lossless is decoded by the same decoder playback uses.
            if (mime.equals(ALAC_MIME, ignoreCase = true)) {
                return decodeAlac(extractor, inputFormat, startUs, endUs, durationMs, coroutineContext)
            }
            // AC-3 / E-AC-3 (Dolby Atmos): the platform MediaCodec path produced no PCM for
            // Apple's atmos:768 tracks (the extractor hands the ec-3 track over as audio/eac3, so
            // MediaCodec could pick a decoder that emits nothing), while the player's own Dolby
            // decoder plays them fine. Decode with the app's cadence-eac3 decoder instead: it
            // parses the E-AC-3 syncframe itself, ignores the JOC object layer and BS.775-downmixes
            // the independent 5.1 bed to stereo, which AnalysisPcmBuffer then folds to mono.
            if (isEac3Mime(mime)) {
                decodeEac3(extractor, inputFormat, startUs, endUs, durationMs, coroutineContext)
                    ?.let { return it }
                // The native decoder could not use the packets: rewind for the platform path.
                extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            }
            val decoder = MediaCodec.createDecoderByType(mime)
            codec = decoder
            decoder.configure(inputFormat, null, null, 0)
            decoder.start()

            val pcm = AnalysisPcmBuffer(durationMs)
            var outputSampleRate = inputFormat.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
            var outputChannels = inputFormat.integerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            var inputEnded = false
            var outputEnded = false
            val info = MediaCodec.BufferInfo()
            while (!outputEnded) {
                coroutineContext.ensureActive()
                if (!inputEnded) {
                    val inputIndex = decoder.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val buffer = decoder.getInputBuffer(inputIndex) ?: error("Audio decoder input is unavailable")
                        val sampleTime = extractor.sampleTime
                        // Negative presentation times are the edit-list / encoder-delay pre-roll of
                        // the track (the E-AC-3 Atmos tracks start at -51 ms); only -1 means "no
                        // sample". AnalysisPcmBuffer skips the frames before the requested window,
                        // so feed them like any other sample.
                        val size = if (sampleTime == NO_SAMPLE_TIME || sampleTime >= endUs) {
                            -1
                        } else {
                            extractor.readSampleData(buffer, 0)
                        }
                        if (size < 0) {
                            decoder.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            decoder.queueInputBuffer(inputIndex, 0, size, sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                when (val outputIndex = decoder.dequeueOutputBuffer(info, 10_000)) {
                    MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val format = decoder.outputFormat
                        outputSampleRate = format.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, outputSampleRate)
                        outputChannels = format.integerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, outputChannels)
                        pcmEncoding = format.integerOrDefault(
                            MediaFormat.KEY_PCM_ENCODING,
                            AudioFormat.ENCODING_PCM_16BIT,
                        )
                    }
                    MediaCodec.INFO_TRY_AGAIN_LATER -> Unit
                    else -> if (outputIndex >= 0) {
                        if (info.size > 0 && info.presentationTimeUs < endUs) {
                            val output = decoder.getOutputBuffer(outputIndex)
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
                        decoder.releaseOutputBuffer(outputIndex, false)
                    }
                }
            }
            pcm.finish()
            check(pcm.sampleCount > 0) {
                "Audio decoder returned no samples (mime=" + mime + ", channels=" + outputChannels +
                    ", rate=" + outputSampleRate + ")"
            }
            return pcm.actualSamples()
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }
}

/**
 * Decodes an AC-3 / E-AC-3 track packet by packet with the app's own cadence-eac3 decoder
 * ([Eac3DecoderSession], the one Eac3AudioRenderer uses when the platform has no Dolby decoder).
 *
 * Each extractor sample is one AC-3 / E-AC-3 access unit: the decoder parses its first (independent)
 * syncframe, ignores any JOC dependent substreams and BS.775-downmixes the 5.1 bed to stereo PCM,
 * which AnalysisPcmBuffer then folds to the mono analysis input like any stereo source. Returns
 * null when the native decoder is unavailable or the packets decode to nothing, so the caller can
 * fall back to MediaCodec.
 */
private fun decodeEac3(
    extractor: MediaExtractor,
    inputFormat: MediaFormat,
    startUs: Long,
    endUs: Long,
    durationMs: Long,
    coroutineContext: CoroutineContext,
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
        val pcm = AnalysisPcmBuffer(durationMs)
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
            // with AnalysisPcmBuffer dropping the frames before the requested window.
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
        return pcm.actualSamples()
    } finally {
        session.close()
    }
}

/**
 * Decodes an ALAC track packet by packet with the app's own decoder. [coroutineContext] is only
 * read, so the caller's cancellation is honoured between packets.
 */
private fun decodeAlac(
    extractor: MediaExtractor,
    inputFormat: MediaFormat,
    startUs: Long,
    endUs: Long,
    durationMs: Long,
    coroutineContext: CoroutineContext,
): FloatArray {
    val cookie = alacCookie(inputFormat) ?: error("ALAC track exposes no magic cookie")
    // A native library that is not loaded makes this an analysis miss, never a crash.
    val session = try {
        AlacDecoderSession.open(cookie, false)
    } catch (failed: Throwable) {
        null
    } ?: error("ALAC decoder could not be opened")
    try {
        val pcm = AnalysisPcmBuffer(durationMs)
        val channels = inputFormat.integerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
        val sampleRate = inputFormat.integerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 44_100)
        val packet = ByteBuffer.allocateDirect(ALAC_PACKET_CAPACITY)
        val output = ByteBuffer.allocateDirect(session.maxOutputBytes).order(ByteOrder.LITTLE_ENDIAN)
        while (true) {
            coroutineContext.ensureActive()
            val sampleTime = extractor.sampleTime
            if (sampleTime == NO_SAMPLE_TIME || sampleTime >= endUs) break
            packet.clear()
            val size = extractor.readSampleData(packet, 0)
            if (size < 0) break
            output.clear()
            val written = session.decode(packet, 0, size, output, false)
            if (written < 0) error("ALAC analysis decode failed (" + written + ")")
            pcm.append(
                buffer = output,
                offset = 0,
                size = written,
                presentationTimeUs = sampleTime,
                channels = channels,
                encoding = AudioFormat.ENCODING_PCM_16BIT,
                sampleRate = sampleRate,
                requestedStartUs = startUs,
                requestedEndUs = endUs,
            )
            extractor.advance()
        }
        pcm.finish()
        check(pcm.sampleCount > 0) { "Audio decoder returned no samples" }
        return pcm.actualSamples()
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

private const val ALAC_MIME = "audio/alac"

private const val ALAC_CODEC_SPECIFIC_DATA_KEY = "csd-0"

/** Box header (size and type) plus version and flags: what stands before the configuration in the atom. */
private const val ALAC_ATOM_PREFIX_SIZE = 12
private const val ALAC_CONFIG_SIZE = 24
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
 * E-AC-3 Atmos streams start at about -51 ms, the ALAC ones at 0). A "< 0" test would treat that
 * pre-roll as end-of-stream and return no PCM for every Atmos track.
 */
private const val NO_SAMPLE_TIME = -1L
private const val DECODE_TAG = "LocalAudioDecoder"

/**
 * Resamples decoded PCM into a bounded mono analysis window without retaining source-rate PCM.
 *
 * Stereo is averaged; multichannel PCM (Dolby Atmos 7.1.4 from the platform decoder) is folded to
 * mono with the BS.775 weights (FL FR FC LFE BL BR SL SR TFL TFR TBL TBR; centre -3 dB, surround
 * -6 dB, height -9 dB, LFE left out, overall 0.5) and then folded like stereo. The resampler is
 * linear and keeps its interpolation phase across codec buffers. One buffer covers at most
 * [MAX_DURATION_MS] (32 s), the old decoder window cap.
 */
internal class AnalysisPcmBuffer(durationMs: Long) {
    init {
        require(durationMs in 1L..MAX_DURATION_MS)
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
            else -> error("Unsupported analysis PCM encoding: " + encoding)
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
                // Dolby Atmos (E-AC-3 JOC) is 7.1.4 PCM on the platform decoder: apply the
                // BS.775 downmix (FL FR FC LFE BL BR SL SR TFL TFR TBL TBR; centre -3 dB,
                // surround -6 dB, height -9 dB, LFE left out) and fold the stereo result to mono.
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

    /** The resampled samples actually produced; the backing array's tail is not returned. */
    fun actualSamples(): FloatArray = samples.copyOf(sampleCount)

    companion object {
        const val SAMPLE_RATE = 22_050
        const val MAX_DURATION_MS = 32_000L

        /** BS.775 downmix weights for multichannel (Atmos 7.1.4) PCM. */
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
    else -> error("Unsupported analysis PCM encoding: " + encoding)
}

private fun MediaFormat.integerOrDefault(key: String, default: Int): Int =
    if (containsKey(key)) getInteger(key) else default
