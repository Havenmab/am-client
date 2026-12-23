package com.ljyh.mei.playback.automix

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.util.UnstableApi
import dev.amautomix.diagnostics.TahoeSmartPcm
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.min
import kotlin.math.roundToLong

/** Shared per-deck Smart 33/44 request; the controller arms it, the audio thread consumes it. */
class AutoMixSmartState {
    @Volatile var generation: Long = 0L
    @Volatile var style: Int = 0
    @Volatile var outgoingStartSec: Double = 0.0
    @Volatile var outgoingEndSec: Double = 0.0
    @Volatile var incomingStartSec: Double = 0.0
    @Volatile var incomingEndSec: Double = 0.0
    @Volatile var tailFinished: Boolean = true

    val active: Boolean get() = style == 33 || style == 44

    fun activate(
        style: Int,
        outgoingStartSec: Double,
        outgoingEndSec: Double,
        incomingStartSec: Double,
        incomingEndSec: Double,
    ) {
        this.style = style
        this.outgoingStartSec = outgoingStartSec
        this.outgoingEndSec = outgoingEndSec
        this.incomingStartSec = incomingStartSec
        this.incomingEndSec = incomingEndSec
        tailFinished = false
        generation++
    }

    fun clear() {
        style = 0
        tailFinished = true
        generation++
    }
}

/**
 * Applies the And-Mix Smart 33/44 outgoing reverb to one deck and synthesizes its tail after the
 * input ends. It uses the native `TahoeSmartPcm` when available, otherwise the pure-Kotlin
 * [KotlinSmartPcm] fallback (same extracted parameters; 6.5 s tail). The Smart styles are handled
 * here in both cases, so the bridge no longer runs the JSON AUX_REVERB chain for 33/44.
 *
 * Audio-processor order: it sits after the pitch processor. Smart 33/44 carry no tempo ramp, so
 * the echo of the target's DSP→pitch order is irrelevant; putting it last also lets it drain the
 * tail after every upstream processor has ended, exactly like TahoeAudioProcessor's
 * `drainSmartTailBlock`.
 */
@OptIn(UnstableApi::class)
class AutoMixSmartPcmProcessor(
    private val state: AutoMixSmartState,
) : AudioProcessor {
    private var sampleRate = 0
    private var channelCount = 0
    private var encoding = C.ENCODING_INVALID
    private var sampleBytes = 0
    private var frameBytes = 0
    private var supported = false
    private var smart: SmartPcmEffect? = null
    private var engineGeneration = -1L
    private var processedFrames = 0L
    private var streamContentOffsetUs = C.TIME_UNSET
    private var inputEnded = false
    private val output = ByteArrayOutputStream()

    override fun configure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        sampleRate = inputAudioFormat.sampleRate
        channelCount = inputAudioFormat.channelCount
        encoding = inputAudioFormat.encoding
        sampleBytes = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
        frameBytes = inputAudioFormat.bytesPerFrame
        supported = channelCount == 2 && sampleBytes != 0
        smart = null
        engineGeneration = -1L
        processedFrames = 0L
        inputEnded = false
        output.reset()
        streamContentOffsetUs = C.TIME_UNSET
        return inputAudioFormat
    }

    override fun isActive(): Boolean = true

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!inputBuffer.hasRemaining()) return
        inputBuffer.order(ByteOrder.nativeOrder())
        val frames = inputBuffer.remaining() / frameBytes
        if (!supported || !state.active || frames <= 0) {
            appendRaw(inputBuffer)
            processedFrames += frames
            return
        }
        val effect = ensureEffect()
        if (effect == null) {
            appendRaw(inputBuffer)
            processedFrames += frames
            return
        }
        val songFrame = frameAt(processedFrames)
        if (songFrame >= effect.tailEndFrame() && effect.tailFinished()) {
            // Tail already finished but the outgoing deck is still being held. Target suppresses
            // the outgoing dry path after the tail; emit silence until the controller stops it.
            appendZeros(frames)
            inputBuffer.position(inputBuffer.limit())
            processedFrames += frames
            state.tailFinished = true
            return
        }
        val byteCount = frames * frameBytes
        val original = ByteArray(byteCount)
        inputBuffer.duplicate().get(original)
        val work = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
        work.put(original)
        work.flip()
        val ok = try {
            effect.process(work, frames, sampleBytes, songFrame)
        } catch (_: Throwable) {
            false
        }
        if (!ok) {
            output.write(original)
            inputBuffer.position(inputBuffer.limit())
            processedFrames += frames
            return
        }
        work.rewind()
        val processed = ByteArray(byteCount)
        work.get(processed)
        output.write(processed)
        inputBuffer.position(inputBuffer.limit())
        processedFrames += frames
        if (effect.tailFinished()) state.tailFinished = true
    }

    override fun queueEndOfStream() {
        inputEnded = true
    }

    override fun getOutput(): ByteBuffer {
        if (output.size() > 0) return takeOutput()
        val effect = smart
        if (inputEnded && effect != null && !effect.tailFinished()) {
            val next = effect.processedThroughFrame()
            val remaining = effect.tailEndFrame() - next
            if (next <= effect.startFrame() || remaining <= 0) {
                state.tailFinished = true
                smart = null
                return AudioProcessor.EMPTY_BUFFER
            }
            val chunk = min(2048L, remaining).toInt()
            val byteCount = chunk * frameBytes
            val work = ByteBuffer.allocateDirect(byteCount).order(ByteOrder.nativeOrder())
            for (index in 0 until byteCount) work.put(0)
            work.flip()
            val ok = try {
                effect.process(work, chunk, sampleBytes, next)
            } catch (_: Throwable) {
                false
            }
            if (!ok) {
                state.tailFinished = true
                smart = null
                return AudioProcessor.EMPTY_BUFFER
            }
            work.rewind()
            val processed = ByteArray(byteCount)
            work.get(processed)
            output.write(processed)
            if (effect.tailFinished()) state.tailFinished = true
            return takeOutput()
        }
        return AudioProcessor.EMPTY_BUFFER
    }

    override fun isEnded(): Boolean =
        inputEnded && output.size() == 0 && (smart == null || smart!!.tailFinished())

    override fun flush(streamMetadata: AudioProcessor.StreamMetadata) {
        flush()
        streamContentOffsetUs = streamMetadata.positionOffsetUs
    }

    override fun flush() {
        smart = null
        engineGeneration = -1L
        processedFrames = 0L
        inputEnded = false
        output.reset()
        streamContentOffsetUs = C.TIME_UNSET
    }

    override fun reset() {
        flush()
        sampleRate = 0
        channelCount = 0
        encoding = C.ENCODING_INVALID
        sampleBytes = 0
        frameBytes = 0
        supported = false
    }

    private fun ensureEffect(): SmartPcmEffect? {
        val current = smart
        if (current != null && engineGeneration == state.generation) return current
        if (!state.active) return null
        val created = try {
            if (TahoeSmartPcm.NATIVE_AVAILABLE) {
                NativeSmartPcm(
                    TahoeSmartPcm(
                        state.style,
                        sampleRate,
                        state.outgoingStartSec,
                        state.outgoingEndSec,
                        state.incomingStartSec,
                        state.incomingEndSec,
                    )
                )
            } else {
                KotlinSmartPcm(
                    state.style,
                    sampleRate,
                    state.outgoingStartSec,
                    state.outgoingEndSec,
                    state.incomingStartSec,
                    state.incomingEndSec,
                )
            }
        } catch (_: Throwable) {
            null
        }
        smart = created
        engineGeneration = if (created == null) -1L else state.generation
        return created
    }

    /** Adapts the JNI wrapper to the shared SmartPcmEffect surface. */
    private class NativeSmartPcm(private val native: TahoeSmartPcm) : SmartPcmEffect {
        override fun process(pcm: ByteBuffer, frames: Int, sampleBytes: Int, songFrame: Long): Boolean =
            native.process(pcm, frames, sampleBytes, songFrame)

        override fun processedThroughFrame(): Long = native.processedThroughFrame()
        override fun startFrame(): Long = native.startFrame()
        override fun tailEndFrame(): Long = native.tailEndFrame()
        override fun tailFinished(): Boolean = native.tailFinished()
        override fun reset() = native.reset()
    }

    private fun frameAt(processed: Long): Long {
        val offset = if (streamContentOffsetUs == C.TIME_UNSET) 0L else {
            (streamContentOffsetUs.toDouble() * sampleRate / 1_000_000.0).roundToLong()
        }
        return offset + processed
    }

    private fun appendRaw(buffer: ByteBuffer) {
        if (!buffer.hasRemaining()) return
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        output.write(bytes)
    }

    private fun appendZeros(frames: Int) {
        val bytes = ByteArray(frames * frameBytes)
        output.write(bytes)
    }

    private fun takeOutput(): ByteBuffer {
        if (output.size() == 0) return AudioProcessor.EMPTY_BUFFER
        val bytes = output.toByteArray()
        output.reset()
        return ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder()).apply {
            put(bytes)
            flip()
        }
    }
}
