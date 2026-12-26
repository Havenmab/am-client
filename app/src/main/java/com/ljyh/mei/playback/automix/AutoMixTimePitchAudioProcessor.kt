package com.ljyh.mei.playback.automix

import androidx.media3.common.C
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.AudioProcessorChain
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import com.ljyh.mei.playback.AutoMixEffectState
import com.ljyh.mei.playback.autoMixTempoRate
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.min

/**
 * Media3 AudioProcessor around [AutoMixTimePitch] (the ported AUNewTimePitch).
 *
 * Media3 normally time-stretches through AudioTrack playback parameters or its Sonic processor.
 * And-Mix's 26/27 chains always use Apple's AUNewTimePitch; this processor is the host-side
 * substitute. It is deliberately transparent while no tempo change has occurred: the first
 * non-unity speed creates the pitch engine, and the engine stays engaged afterwards (at rate 1
 * the AUNewTimePitch route is transparent but still carries its window latency). That avoids the
 * 40 ms audio skip that an immediate read-through bypass would cause when the outgoing rate ramps
 * back to 1. The next flush (track/seek) releases it.
 *
 * Pitch shifting is not used by this app (PlaybackParameters is always created with pitch 1); if
 * a non-unity pitch ever arrives, the processor still runs the rate route and logs nothing. The
 * two supported PCM encodings are 16-bit and float, which are the two Media3's audio sink can
 * hand to its processor chain.
 */
@OptIn(UnstableApi::class)
class AutoMixTimePitchAudioProcessor(
    /** Same per-deck state the effect processor uses; supplies the song-time rate plan. */
    private val state: AutoMixEffectState? = null,
) : AudioProcessor {
    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var frameBytes = 0
    private var windowLength = AutoMixTimePitch.DEFAULT_WINDOW_LENGTH
    private var speed = 1f
    private var pitch = 1f
    private var engine: AutoMixTimePitch? = null
    private var inputEnded = false
    private val output = ByteArrayOutputStream()
    // Last 7/8 window of pass-through input, used to prime the stretcher exactly like
    // TahoePcmProcessor.prime. Without this the first pitch block waits a full window (~43 ms)
    // of silence before producing output. The history's own overlap output is dropped so the
    // first live block starts at the current song position.
    private var history = ByteArray(0)
    private var historyFrames = 0
    private var primingDropFrames = 0L
    private var passthroughOnly = false
    private var streamContentOffsetUs = C.TIME_UNSET
    private var inputFramesSinceFlush = 0L
    private var lastRate = 1.0
    // Clock accounting for the output segment produced since the last flush. DefaultAudioSink
    // flushes active processors right after installing each playback-parameter checkpoint, so
    // output emitted after flush() is the segment described by that checkpoint. Counting raw
    // 1:1 output frames and hop-exact live engine input/output pairs (excluding re-primed
    // history) keeps checkpoint speed estimates and getMediaDuration aligned with playout.
    private var rawOutputFramesEmitted = 0L
    private var engineOutputFramesEmitted = 0L
    private var engineLiveHopInputFrames = 0L
    private var engineLiveHopOutputFrames = 0L
    private var primingInputFramesRemaining = 0L

    /** Last rate applied by the sink; exposed for the chain's duration mapping/diagnostics. */
    val currentSpeed: Float get() = speed
    val isEngaged: Boolean get() = engine != null

    /** True when PCM cannot enter AUNewTimePitch and queueInput passes it through unchanged. */
    val isPassthroughOnly: Boolean get() = passthroughOnly

    /**
     * True when queued audio is currently routed through the AUNewTimePitch engine instead of
     * raw pass-through. Warmup and pre-stretch intervals are 1:1 even at non-unity speed.
     */
    val isStretchingActive: Boolean get() = !passthroughOnly && engine != null

    fun setSpeed(speed: Float) {
        this.speed = speed.coerceIn(0.25f, 4f)
    }

    fun setPitch(pitch: Float) {
        this.pitch = pitch.coerceIn(0.1f, 8f)
    }

    /**
     * Applies the requested parameters and returns the speed Media3's position model should use
     * for this segment. While audio is passing through 1:1 (passthroughOnly, pre-stretch, or
     * warmup history accumulation) or the target speed is unity (DefaultAudioSink flushes and
     * runs this processor 1:1 at speed 1), this is DEFAULT so sink position matches the PCM.
     * When the engine is actively stretching a non-unity speed, the sink speed tracks lane rate.
     */
    fun applyPlaybackParameters(parameters: PlaybackParameters): PlaybackParameters {
        setSpeed(parameters.speed)
        setPitch(parameters.pitch)
        // The rate source of truth during AutoMix is the deck's pitchRateLane/pitchFallbackRate
        // (state), so the lane can stretch audio while PlaybackParameters stays DEFAULT without
        // forcing Media3 to EOS-drain/flush the engine on every 20 ms envelope tick.
        val currentRate = rateAt(inputFramesSinceFlush).toFloat()
        if (!isStretchingActive || abs(currentRate - 1f) < 1e-4f) return PlaybackParameters.DEFAULT
        val sinkSpeed = if (currentRate.isFinite() && currentRate > 0.2 && currentRate < 5.0) {
            currentRate.toFloat()
        } else {
            speed
        }
        return PlaybackParameters(sinkSpeed, parameters.pitch)
    }

    /**
     * Media duration corresponding to a given playout duration of output emitted since the last
     * flush (AudioProcessorChain.getMediaDuration: playout duration -> source media duration).
     */
    fun mediaDurationForPlayoutUs(playoutDurationUs: Long): Long {
        if (passthroughOnly || playoutDurationUs == 0L) return playoutDurationUs
        return Math.round(playoutDurationUs.toDouble() * mediaPerPlayoutRatio())
    }

    /** Source media duration -> playout duration after this processor (inverse direction). */
    override fun getDurationAfterProcessorApplied(durationUs: Long): Long {
        if (passthroughOnly || durationUs == 0L) return durationUs
        return Math.round(durationUs.toDouble() / mediaPerPlayoutRatio())
    }

    /** Ratio of source media frames to emitted playout frames (rate > 1 means faster playback). */
    private fun mediaPerPlayoutRatio(): Double {
        if (passthroughOnly) return 1.0
        measuredMediaPerPlayoutRatio()?.let { return it }
        if (!isStretchingActive) return 1.0
        val currentRate = rateAt(inputFramesSinceFlush)
        return if (currentRate.isFinite() && currentRate > 0.2 && currentRate < 5.0) currentRate else speed.toDouble()
    }

    private fun measuredMediaPerPlayoutRatio(): Double? {
        val outputFrames = rawOutputFramesEmitted + engineOutputFramesEmitted
        if (outputFrames < MIN_RATIO_OUTPUT_FRAMES) return null
        // Attribute engine-emitted frames using the exact hop input/output ratio of live (non-
        // priming) hops, avoiding engine ring-buffer backlog skew in input-consumed counters.
        val engineRatio = engineLiveMediaPerPlayoutRatio() ?: rateAt(inputFramesSinceFlush)
        val inputFrames = rawOutputFramesEmitted + engineOutputFramesEmitted * engineRatio
        val ratio = inputFrames / outputFrames.toDouble()
        return if (ratio.isFinite() && ratio in MIN_MEDIA_PER_PLAYOUT_RATIO..MAX_MEDIA_PER_PLAYOUT_RATIO) {
            ratio
        } else {
            null
        }
    }

    private fun engineLiveMediaPerPlayoutRatio(): Double? {
        if (engineLiveHopOutputFrames <= 0L) return null
        val ratio = engineLiveHopInputFrames.toDouble() / engineLiveHopOutputFrames.toDouble()
        return if (ratio.isFinite() && ratio in MIN_MEDIA_PER_PLAYOUT_RATIO..MAX_MEDIA_PER_PLAYOUT_RATIO) {
            ratio
        } else {
            null
        }
    }

    private companion object {
        const val MIN_RATIO_OUTPUT_FRAMES = 1024L
        const val MIN_MEDIA_PER_PLAYOUT_RATIO = 0.2
        const val MAX_MEDIA_PER_PLAYOUT_RATIO = 5.0
    }

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        frameBytes = inputAudioFormat.bytesPerFrame
        windowLength = targetWindowLength(sampleRate)
        // AUNewTimePitch in And-Mix is stereo; a multichannel/high-bit stream must never make
        // playback fail. Those formats pass through raw instead (the rate then stays with the
        // untouched sink/source, matching the previous safe behavior).
        passthroughOnly = inputAudioFormat.channelCount !in 1..2 ||
            (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT &&
                inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT)
        engine = null
        inputEnded = false
        output.reset()
        history = ByteArray(0)
        historyFrames = 0
        primingDropFrames = 0L
        streamContentOffsetUs = C.TIME_UNSET
        inputFramesSinceFlush = 0L
        lastRate = 1.0
        rawOutputFramesEmitted = 0L
        engineOutputFramesEmitted = 0L
        engineLiveHopInputFrames = 0L
        engineLiveHopOutputFrames = 0L
        primingInputFramesRemaining = 0L
        return inputAudioFormat
    }

    override fun isActive(): Boolean = true

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        inputBuffer.order(ByteOrder.nativeOrder())
        val inputFrames = inputBuffer.remaining() / frameBytes
        if (passthroughOnly) {
            appendRaw(inputBuffer)
            inputFramesSinceFlush += inputFrames
            return
        }
        // Before the first non-unity speed the processor is a strict pass-through. Once the pitch
        // route has been used, keep using it at rate 1 too: an immediate bypass would drop the
        // window of audio already inside AUNewTimePitch and skip ~40 ms of the incoming song at
        // the hand-off. The next flush() releases the engine.
        if (engine == null) {
            if (abs(rateAt(inputFramesSinceFlush) - 1.0) < 1e-4) {
                rememberHistory(inputBuffer)
                appendRaw(inputBuffer)
                inputFramesSinceFlush += inputFrames
                return
            }
            val prefixFrames = windowLength * 7 / 8
            if (historyFrames < prefixFrames) {
                // TahoePitchWarmup: do not start the stretcher until 7/8 window of past audio is
                // available; pass this block through and keep accumulating history.
                rememberHistory(inputBuffer)
                appendRaw(inputBuffer)
                inputFramesSinceFlush += inputFrames
                return
            }
        }
        val target = engine ?: AutoMixTimePitch(
            sampleRate = sampleRate,
            channelCount = channelCount,
            windowLength = windowLength,
        ).also {
            prime(it, rateAt(inputFramesSinceFlush))
            engine = it
        }
        val frames = inputBuffer.remaining() / frameBytes
        if (frames <= 0) {
            appendRaw(inputBuffer)
            return
        }
        when (encoding) {
            C.ENCODING_PCM_16BIT -> {
                val samples = ShortArray(frames * channelCount)
                inputBuffer.asShortBuffer().get(samples)
                inputBuffer.position(inputBuffer.position() + frames * frameBytes)
                feed(target, samples, frames, inputFramesSinceFlush, inputFrames)
            }
            C.ENCODING_PCM_FLOAT -> {
                val samples = FloatArray(frames * channelCount)
                inputBuffer.asFloatBuffer().get(samples)
                inputBuffer.position(inputBuffer.position() + frames * frameBytes)
                feed(target, samples, frames, inputFramesSinceFlush, inputFrames)
            }
        }
        if (inputBuffer.hasRemaining()) appendRaw(inputBuffer)
        inputFramesSinceFlush += inputFrames
    }

    override fun queueEndOfStream() {
        inputEnded = true
        val target = engine
        if (target != null) {
            target.finish()
            pump(target, rateAt(inputFramesSinceFlush))
        }
    }

    override fun getOutput(): ByteBuffer {
        if (output.size() == 0) return AudioProcessor.EMPTY_BUFFER
        val bytes = output.toByteArray()
        output.reset()
        val buffer = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
        buffer.put(bytes)
        buffer.flip()
        return buffer
    }

    override fun isEnded(): Boolean = inputEnded && output.size() == 0

    override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        flush()
        streamContentOffsetUs = streamMetadata.positionOffsetUs
    }

    override fun flush() {
        engine = null
        inputEnded = false
        output.reset()
        history = ByteArray(0)
        historyFrames = 0
        primingDropFrames = 0L
        streamContentOffsetUs = C.TIME_UNSET
        inputFramesSinceFlush = 0L
        lastRate = 1.0
        rawOutputFramesEmitted = 0L
        engineOutputFramesEmitted = 0L
        engineLiveHopInputFrames = 0L
        engineLiveHopOutputFrames = 0L
        primingInputFramesRemaining = 0L
    }

    override fun reset() {
        flush()
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        frameBytes = 0
    }

    /** Appends PCM bytes for a raw pass-through range. */
    private fun appendRaw(buffer: ByteBuffer) {
        val remaining = buffer.remaining()
        if (remaining <= 0) return
        if (frameBytes > 0) {
            rawOutputFramesEmitted += (remaining / frameBytes).toLong()
        }
        val bytes = ByteArray(remaining)
        buffer.get(bytes)
        output.write(bytes)
    }

    /** Keeps the last 7/8 window of pass-through PCM for the next stretch start. */
    private fun rememberHistory(buffer: ByteBuffer) {
        if (frameBytes <= 0) return
        val capacity = (windowLength * 7 / 8) * frameBytes
        if (capacity <= 0) return
        val remaining = buffer.remaining()
        if (remaining <= 0) return
        val take = min(remaining, capacity)
        val incoming = ByteArray(take)
        val source = buffer.duplicate()
        source.position(source.limit() - take)
        source.get(incoming)
        if (history.size + take <= capacity) {
            val joined = ByteArray(history.size + take)
            System.arraycopy(history, 0, joined, 0, history.size)
            System.arraycopy(incoming, 0, joined, history.size, take)
            history = joined
        } else {
            val keepFromOld = (capacity - take).coerceAtLeast(0)
            val joined = ByteArray(keepFromOld + take)
            System.arraycopy(history, history.size - keepFromOld, joined, 0, keepFromOld)
            System.arraycopy(incoming, 0, joined, keepFromOld, take)
            history = joined
        }
        historyFrames = history.size / frameBytes
    }

    /** Primes a newly created engine with the pass-through history and marks its replay for drop. */
    private fun prime(target: AutoMixTimePitch, rate: Double) {
        val bytes = history
        history = ByteArray(0)
        historyFrames = 0
        primingInputFramesRemaining = 0L
        if (bytes.isEmpty()) return
        val frames = bytes.size / frameBytes
        if (frames <= 0) return
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder())
        val accepted = if (encoding == C.ENCODING_PCM_FLOAT) {
            val samples = FloatArray(frames * channelCount)
            buffer.asFloatBuffer().get(samples)
            target.queueFloat(samples, frames)
        } else {
            val samples = ShortArray(frames * channelCount)
            buffer.asShortBuffer().get(samples)
            target.queue(samples, frames)
        }
        if (accepted > 0) {
            primingInputFramesRemaining = accepted.toLong()
            primingDropFrames = Math.round(accepted.toDouble() / rate.coerceAtLeast(0.2))
        }
    }

    private fun feed(
        target: AutoMixTimePitch,
        samples: ShortArray,
        frames: Int,
        startFrame: Long,
        totalInputFrames: Int,
    ) {
        // Target updates the rate on 512-frame hops; sample our per-deck rate plan with the same
        // granularity so a ts_rate ramp is smooth instead of stepping once per Media3 buffer.
        val chunkFrames = min(frames, 512)
        var offset = 0
        while (offset < frames) {
            val want = min(frames - offset, chunkFrames)
            val chunkRate = rateAt(startFrame + offset)
            val chunk = samples.copyOfRange(
                offset * channelCount, (offset + want) * channelCount
            )
            val accepted = target.queue(chunk, want)
            if (accepted == 0) {
                pump(target, chunkRate)
                pump(target, chunkRate)
                if (target.outputPublishedFrames > target.outputReadFrames) continue
                // The engine should always make room after two drains. Avoid an infinite loop if
                // an unsupported format reached this point; the remaining input would otherwise
                // be lost silently.
                break
            }
            offset += accepted
            pump(target, chunkRate)
        }
        pump(target, rateAt(startFrame + frames))
    }

    /** Floats use the float variant; both variants share the pump loop. */
    private fun feed(
        target: AutoMixTimePitch,
        samples: FloatArray,
        frames: Int,
        startFrame: Long,
        totalInputFrames: Int,
    ) {
        val chunkFrames = min(frames, 512)
        var offset = 0
        while (offset < frames) {
            val want = min(frames - offset, chunkFrames)
            val chunkRate = rateAt(startFrame + offset)
            val chunk = samples.copyOfRange(
                offset * channelCount, (offset + want) * channelCount
            )
            val accepted = target.queueFloat(chunk, want)
            if (accepted == 0) {
                pump(target, chunkRate)
                pump(target, chunkRate)
                if (target.outputPublishedFrames > target.outputReadFrames) continue
                break
            }
            offset += accepted
            pump(target, chunkRate)
        }
        pump(target, rateAt(startFrame + frames))
    }

    /** Runs hops and drains every available output frame into [output]. */
    private fun pump(target: AutoMixTimePitch, rate: Double = speed.toDouble()) {
        lastRate = rate
        var guard = 0
        while (guard++ < 100_000) {
            val publishedBefore = target.outputPublishedFrames
            val consumed = target.process(rate)
            val produced = target.outputPublishedFrames - publishedBefore
            if (consumed > 0) {
                val fromPriming = min(primingInputFramesRemaining, consumed.toLong())
                primingInputFramesRemaining -= fromPriming
                if (fromPriming == 0L && produced > 0L) {
                    engineLiveHopInputFrames += consumed.toLong()
                    engineLiveHopOutputFrames += produced
                }
            }
            val drained = drain(target)
            if (consumed == 0 && drained == 0) break
        }
    }

    private fun drain(target: AutoMixTimePitch): Int {
        var total = 0
        while (target.outputPublishedFrames > target.outputReadFrames) {
            val pending = target.outputPublishedFrames - target.outputReadFrames
            val want = min(pending, 4096L).toInt()
            if (encoding == C.ENCODING_PCM_FLOAT) {
                val buffer = FloatArray(want * channelCount)
                val got = target.drain(buffer, want)
                if (got <= 0) break
                val skip = min(primingDropFrames, got.toLong()).toInt()
                primingDropFrames -= skip
                engineOutputFramesEmitted += (got - skip).toLong()
                for (index in skip * channelCount until got * channelCount) {
                    putFloat(buffer[index])
                }
                total += got - skip
            } else {
                val buffer = ShortArray(want * channelCount)
                val got = target.drain16(buffer, want)
                if (got <= 0) break
                val skip = min(primingDropFrames, got.toLong()).toInt()
                primingDropFrames -= skip
                engineOutputFramesEmitted += (got - skip).toLong()
                for (index in skip * channelCount until got * channelCount) {
                    putShort(buffer[index])
                }
                total += got - skip
            }
        }
        return total
    }

    /** Song position (seconds) of a source frame since the last flush. */
    private fun songSeconds(frame: Long): Double {
        val offset = if (streamContentOffsetUs == C.TIME_UNSET) 0.0 else streamContentOffsetUs / 1_000_000.0
        return offset + frame.toDouble() / sampleRate.toDouble()
    }

    /** Rate at an input frame: the deck's RateSchedule when published, else PlaybackParameters. */
    private fun rateAt(frame: Long): Double {
        if (sampleRate <= 0) return speed.toDouble()
        val song = songSeconds(frame)
        val lane = state?.pitchRateLane
        val hasLane = lane != null && lane.steps.isNotEmpty()
        val fallback = state?.pitchFallbackRate ?: speed
        val rate = if (hasLane) {
            autoMixTempoRate(lane, song, fallback)
        } else {
            fallback
        }
        return if (rate.isFinite() && rate > 0.2f && rate < 5f) rate.toDouble() else speed.toDouble()
    }

    /** TahoePcmStream.windowFrames: 512/1024/2048/4096/8192 by sample-rate band. */
    private fun targetWindowLength(sampleRate: Int): Int = when {
        sampleRate < 8_192 -> 512
        sampleRate < 16_384 -> 1_024
        sampleRate < 32_768 -> 2_048
        sampleRate < 65_536 -> 4_096
        else -> 8_192
    }

    private fun putFloat(value: Float) {
        // ByteArrayOutputStream: write a little-endian 32-bit float.
        val bits = java.lang.Float.floatToRawIntBits(value)
        output.write(bits and 0xFF)
        output.write(bits ushr 8 and 0xFF)
        output.write(bits ushr 16 and 0xFF)
        output.write(bits ushr 24 and 0xFF)
    }

    private fun putShort(value: Short) {
        val bits = value.toInt()
        output.write(bits and 0xFF)
        output.write(bits ushr 8 and 0xFF)
    }
}

/**
 * Processor chain with [AutoMixTimePitchAudioProcessor] in place of Media3's Sonic processor.
 * Mirrors DefaultAudioSink.DefaultAudioProcessorChain: the extra processors keep their order,
 * silence skipping stays, and playback parameters are applied to the Apple pitch route.
 */
@OptIn(UnstableApi::class)
class AutoMixAudioProcessorChain(
    private val processors: Array<AudioProcessor>,
    private val silenceSkipping: SilenceSkippingAudioProcessor,
    private val pitch: AutoMixTimePitchAudioProcessor,
    private val smartPcm: AutoMixSmartPcmProcessor? = null,
) : AudioProcessorChain {
    private val all: Array<AudioProcessor> = if (smartPcm == null) {
        processors + silenceSkipping + pitch
    } else {
        processors + silenceSkipping + pitch + smartPcm
    }

    override fun getAudioProcessors(): Array<AudioProcessor> = all

    override fun applyPlaybackParameters(parameters: PlaybackParameters): PlaybackParameters =
        pitch.applyPlaybackParameters(parameters)

    override fun applySkipSilenceEnabled(enabled: Boolean): Boolean {
        silenceSkipping.setEnabled(enabled)
        return enabled
    }

    override fun getMediaDuration(playoutDurationUs: Long): Long =
        pitch.mediaDurationForPlayoutUs(playoutDurationUs)

    override fun getSkippedOutputFrameCount(): Long = silenceSkipping.skippedFrames
}
