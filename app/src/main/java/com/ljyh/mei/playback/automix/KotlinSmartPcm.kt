package com.ljyh.mei.playback.automix

import java.nio.ByteBuffer
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min

/** Common surface used by [com.ljyh.mei.playback.automix.AutoMixSmartPcmProcessor] for the native
 * TahoeSmartPcm and the pure-Kotlin fallback. */
interface SmartPcmEffect {
    fun process(pcm: ByteBuffer, frames: Int, sampleBytes: Int, songFrame: Long): Boolean
    fun processedThroughFrame(): Long
    fun startFrame(): Long
    fun tailEndFrame(): Long
    fun tailFinished(): Boolean
    fun reset()
}

/**
 * Pure-Kotlin Smart 33/44 outgoing engine, used when `libam_apple_schedule.so` is not packaged.
 *
 * The beta34 table extraction (agent-notes/andmix-tables.*, scripts/extract-andmix-tables.py) shows
 * that styles 33 and 44 use the same outgoing reverb parameters: high decay 6 s, low decay 5 s,
 * minimum delay 0.9 s, maximum delay 0.05 s, dry/wet 100 %, gain 1 dB, seed 1, and the return/wet
 * gain 1. Their only outgoing animation is the send gain 0 -> 0.75 over the first 2 s of the
 * outgoing region. The engine renders 128-frame blocks on the song clock and, after effectEnd,
 * emits the natural reverb tail for 6.5 s (max decay 6 s + 0.5 s safety margin).
 *
 * The reverb/return math is shared with [AutoMixSmartReverbReturn], the port of
 * `smart_reverb_return.c`; this class adds the target's dynamic send ramp, effect boundaries and
 * post-EOF tail drain. It is a fallback, not a byte-for-byte port of the target's delay-line
 * storage; all PCM stays on the audio thread and uses preallocated 128-frame buffers.
 */
class KotlinSmartPcm(
    style: Int,
    sampleRate: Int,
    private val outgoingStart: Double,
    private val outgoingEnd: Double,
    incomingStart: Double,
    incomingEnd: Double,
) : SmartPcmEffect {
    private val rate = sampleRate.toDouble()
    private val regionStart = max(0.0, outgoingStart)
    private val regionEnd = max(outgoingEnd, regionStart)
    private val startFrameValue = ceil(regionStart * rate).toLong()
    private val endFrameValue = ceil(regionEnd * rate).toLong()
    // max decay endpoint (6 s) + 0.5 s safety margin; capped at 8 s in the native helper.
    private val tailEndFrameValue = endFrameValue + ceil(6.5 * rate).toLong()
    private val dryOutgoing = style != 33 && style != 44

    private val reverb = AutoMixSmartReverbReturn(rate)
    private val sample = AutoMixSmartReverbSample(
        reverb = AutoMixSmartReverbDefaults(
            wetPercent = 100.0f,
            gainDb = 1.0f,
            minimumDelay = 0.9f,
            maximumDelay = 0.05f,
            lowDecay = 5.0f,
            highDecay = 6.0f,
            seed = 1.0f,
            sendGain = 0.75f,
            returnGain = 1.0f,
        ),
        sendGain = 0.75f,
        returnGain = 1.0f,
    )

    private var nextEffectFrame = -1L
    private var tailEntered = false
    private var tailFinished = false

    // 128-frame block scratch: input/dry/send/output are planar stereo.
    private val inputLeft = FloatArray(BLOCK_FRAMES)
    private val inputRight = FloatArray(BLOCK_FRAMES)
    private val dryLeft = FloatArray(BLOCK_FRAMES)
    private val dryRight = FloatArray(BLOCK_FRAMES)
    private val outLeft = FloatArray(BLOCK_FRAMES)
    private val outRight = FloatArray(BLOCK_FRAMES)
    private val zeros = FloatArray(BLOCK_FRAMES)

    init {
        require(sampleRate in 8000..192000) { "Invalid Smart PCM sample rate" }
        require(regionStart.isFinite() && regionEnd.isFinite() && regionEnd > regionStart) {
            "Invalid Smart PCM outgoing region"
        }
        require(incomingStart.isFinite() && incomingEnd.isFinite()) { "Invalid Smart PCM incoming region" }
    }

    override fun startFrame(): Long = startFrameValue
    override fun tailEndFrame(): Long = tailEndFrameValue
    override fun processedThroughFrame(): Long = nextEffectFrame
    override fun tailFinished(): Boolean = tailFinished

    override fun reset() {
        reverb.reset()
        nextEffectFrame = -1L
        tailEntered = false
        tailFinished = false
        zeros.fill(0f)
    }

    override fun process(pcm: ByteBuffer, frames: Int, sampleBytes: Int, songFrame: Long): Boolean {
        if (pcm.isReadOnly || (sampleBytes != 2 && sampleBytes != 4) || frames < 0 || songFrame < 0 ||
            songFrame > Long.MAX_VALUE - frames || frames * 2 * sampleBytes > pcm.remaining()
        ) return false
        if (dryOutgoing) return true

        var first = max(songFrame, startFrameValue)
        val end = min(songFrame + frames, tailEndFrameValue)
        if (first >= end) return true
        if (nextEffectFrame >= 0) {
            if (nextEffectFrame >= end) return true
            if (first < nextEffectFrame) first = nextEffectFrame
        }
        val skip = (first - songFrame).toInt()
        val offset = pcm.position() + skip * 2 * sampleBytes
        var position = first
        while (position < end) {
            var count = min(BLOCK_FRAMES.toLong(), end - position).toInt()
            val tail = position >= endFrameValue
            if (!tail && position + count > endFrameValue) count = (endFrameValue - position).toInt()
            val time = position / rate
            if (tail) {
                zeros.fill(0f, 0, count)
                if (!reverb.processReturn(
                        sample,
                        zeros, zeros, zeros, zeros, outLeft, outRight, count,
                    )
                ) return false
            } else {
                decode(pcm, offset + (position - first).toInt() * 2 * sampleBytes, count, sampleBytes)
                val sendEnd = min(regionStart + SEND_RAMP_SECONDS, regionEnd)
                if (!reverb.process(
                        sample = sample,
                        inputLeft = inputLeft,
                        inputRight = inputRight,
                        outputLeft = outLeft,
                        outputRight = outRight,
                        frames = count,
                        songTime = time,
                        sendGainAt = { t ->
                            AppleAutomationRamp.value(
                                0.0, SEND_GAIN_END,
                                regionStart, sendEnd, AppleAutomationRamp.LINEAR, t,
                            ).toFloat()
                        },
                        dryLeftOut = dryLeft,
                        dryRightOut = dryRight,
                    )
                ) return false
            }
            encode(pcm, offset + (position - first).toInt() * 2 * sampleBytes, count, sampleBytes)
            position += count
        }
        nextEffectFrame = end
        if (end > endFrameValue) tailEntered = true
        if (end >= tailEndFrameValue) tailFinished = true
        return true
    }

    private fun decode(pcm: ByteBuffer, start: Int, frames: Int, sampleBytes: Int) {
        if (sampleBytes == 2) {
            var index = start
            for (frame in 0 until frames) {
                inputLeft[frame] = pcm.getShort(index) / 32768.0f
                inputRight[frame] = pcm.getShort(index + 2) / 32768.0f
                index += 4
            }
        } else {
            var index = start
            for (frame in 0 until frames) {
                inputLeft[frame] = pcm.getFloat(index)
                inputRight[frame] = pcm.getFloat(index + 4)
                index += 8
            }
        }
    }

    private fun encode(pcm: ByteBuffer, start: Int, frames: Int, sampleBytes: Int) {
        if (sampleBytes == 2) {
            var index = start
            for (frame in 0 until frames) {
                pcm.putShort(index, (outLeft[frame].coerceIn(-1f, 1f) * 32767.0f).toInt().toShort())
                pcm.putShort(index + 2, (outRight[frame].coerceIn(-1f, 1f) * 32767.0f).toInt().toShort())
                index += 4
            }
        } else {
            var index = start
            for (frame in 0 until frames) {
                pcm.putFloat(index, outLeft[frame])
                pcm.putFloat(index + 4, outRight[frame])
                index += 8
            }
        }
    }

    private companion object {
        const val BLOCK_FRAMES = 128
        const val SEND_RAMP_SECONDS = 2.0
        const val SEND_GAIN_END = 0.75
    }
}
