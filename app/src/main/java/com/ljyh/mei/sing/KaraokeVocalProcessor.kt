package com.ljyh.mei.sing

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.nio.ByteBuffer
import timber.log.Timber

/** 唱歌（人声分离）的设置快照；只读，热路径每次比较不分配。 */
internal data class KaraokeSettings(
    val enabled: Boolean = false,
    val level: Float = DEFAULT_LEVEL,
) {
    companion object {
        const val DEFAULT_LEVEL = 1f
    }
}

/**
 * 实时人声分离处理器：把 Band-SCNet 接进 Media3 的音频处理链。
 *
 * 只有「启用 + 模型可加载 + 输入是立体声 16bit/float」时才工作，其余情况 [isActive] 为 false，
 * 由 DefaultAudioSink 整段旁路——处理器链里常驻一格不应该改变任何现有播放行为。
 *
 * 模型固定 48 kHz，其它采样率在这里线性重采样；每块 4096 帧，模型推理完成后进 FIFO，
 * 每次 queueInput 取出与输入等长的帧数，启动阶段 FIFO 不足的部分补静音（就是模型的固有延迟）。
 */
@UnstableApi
internal class KaraokeVocalProcessor(
    private val settings: () -> KaraokeSettings,
    private val modelFile: () -> File,
) : BaseAudioProcessor() {
    private var processing = false
    private var inputRate = BandscnetDsp.SAMPLE_RATE
    private var outputRate = BandscnetDsp.SAMPLE_RATE
    private var encoder = 0
    private var level = KaraokeSettings.DEFAULT_LEVEL

    private var dsp: BandscnetDsp? = null
    private var model: BandscnetModel? = null
    private var failed = false

    private var resamplePhase = 0.0
    private val block = FloatArray(BandscnetDsp.BLOCK * 2)
    private var blockFrames = 0
    private val spectralIn = FloatArray(BandscnetDsp.INPUT_SIZE)
    private val spectralOut = FloatArray(BandscnetDsp.OUTPUT_SIZE)
    private val vocals = FloatArray(BandscnetDsp.BLOCK * 2)
    private val accompaniment = FloatArray(BandscnetDsp.BLOCK * 2)

    /** 已完成、等待写出的 48 kHz 帧（交织立体声）。 */
    private val fifo = FloatArray(FIFO_FRAMES * 2)
    private var fifoFrames = 0

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val state = settings()
        val file = modelFile()
        val supported = inputAudioFormat.channelCount == CHANNELS &&
            (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT || inputAudioFormat.encoding == C.ENCODING_PCM_16BIT)
        if (!state.enabled || !supported || !file.isFile) {
            processing = false
            return inputAudioFormat
        }
        val engine = ensureEngine(file) ?: run {
            processing = false
            return inputAudioFormat
        }
        level = state.level.coerceIn(0f, 1f)
        encoder = inputAudioFormat.encoding
        inputRate = inputAudioFormat.sampleRate
        outputRate = BandscnetDsp.SAMPLE_RATE
        processing = true
        engine.reset()
        model?.reset()
        resetStreamState()
        Timber.tag(TAG).d("karaoke on: %d Hz -> %d Hz, level=%.2f", inputRate, outputRate, level)
        return AudioProcessor.AudioFormat(outputRate, inputAudioFormat.channelCount, inputAudioFormat.encoding)
    }

    override fun isActive(): Boolean = processing

    override fun queueInput(inputBuffer: ByteBuffer) {
        if (!processing) return
        val engine = dsp ?: return
        val stem = model ?: return
        val bytesPerFrame = CHANNELS * bytesPerSample(encoder)
        val frames = inputBuffer.remaining() / bytesPerFrame
        if (frames <= 0) return
        val source = readInput(inputBuffer, frames)
        val resampled = resample(source, frames)
        val outFrames = resampled.size / CHANNELS
        val out = replaceOutputBuffer(outFrames * bytesPerFrame)
        var frame = 0
        while (frame < outFrames) {
            val copies = minOf(BandscnetDsp.BLOCK - blockFrames, outFrames - frame)
            System.arraycopy(resampled, frame * CHANNELS, block, blockFrames * CHANNELS, copies * CHANNELS)
            blockFrames += copies
            frame += copies
            if (blockFrames == BandscnetDsp.BLOCK) {
                processBlock(engine, stem)
                pushToFifo()
            }
        }
        drainTo(out, outFrames)
        out.flip()
    }

    override fun onFlush() {
        dsp?.reset()
        model?.reset()
        resetStreamState()
    }

    override fun onReset() {
        processing = false
        releaseEngine()
        resetStreamState()
    }

    private fun processBlock(engine: BandscnetDsp, stem: BandscnetModel) {
        engine.analyze(block, spectralIn)
        stem.process(spectralIn, spectralOut)
        engine.synthesize(spectralOut, vocals, accompaniment)
        // 人声按档位线性衰减、伴奏保持：两者相加约等于原声，能量不忽大忽小。
        val vocalGain = 1f - level
        for (index in block.indices) {
            block[index] = accompaniment[index] + vocals[index] * vocalGain
        }
        blockFrames = 0
    }

    private fun pushToFifo() {
        if (fifoFrames + BandscnetDsp.BLOCK > FIFO_FRAMES) {
            // 输出侧被卡住时丢最旧的一块，宁可少一段也不要越界。
            val shift = BandscnetDsp.BLOCK * CHANNELS
            System.arraycopy(fifo, shift, fifo, 0, (fifoFrames * CHANNELS) - shift)
            fifoFrames -= BandscnetDsp.BLOCK
        }
        System.arraycopy(block, 0, fifo, fifoFrames * CHANNELS, BandscnetDsp.BLOCK * CHANNELS)
        fifoFrames += BandscnetDsp.BLOCK
    }

    private fun drainTo(out: ByteBuffer, frames: Int) {
        val available = minOf(frames, fifoFrames)
        writeFrames(out, fifo, 0, available)
        if (available > 0) {
            System.arraycopy(fifo, available * CHANNELS, fifo, 0, (fifoFrames - available) * CHANNELS)
            fifoFrames -= available
        }
        var silent = frames - available
        while (silent > 0) {
            writeSilence(out)
            silent -= 1
        }
    }

    private fun writeFrames(out: ByteBuffer, source: FloatArray, offsetFrames: Int, frames: Int) {
        if (frames <= 0) return
        val from = offsetFrames * CHANNELS
        val count = frames * CHANNELS
        if (encoder == C.ENCODING_PCM_FLOAT) {
            for (index in from until from + count) out.putFloat(source[index])
        } else {
            for (index in from until from + count) out.putShort(shortOf(source[index]))
        }
    }

    private fun writeSilence(out: ByteBuffer) {
        if (encoder == C.ENCODING_PCM_FLOAT) {
            out.putFloat(0f)
            out.putFloat(0f)
        } else {
            out.putShort(0)
            out.putShort(0)
        }
    }

    private fun shortOf(value: Float): Short =
        (value.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()

    private fun readInput(inputBuffer: ByteBuffer, frames: Int): FloatArray {
        val out = FloatArray(frames * CHANNELS)
        if (encoder == C.ENCODING_PCM_FLOAT) {
            val floats = inputBuffer.asFloatBuffer()
            floats.get(out, 0, out.size)
        } else {
            val shorts = inputBuffer.asShortBuffer()
            for (index in out.indices) out[index] = shorts.get(index) / 32768f
        }
        inputBuffer.position(inputBuffer.position() + out.size * bytesPerSample(encoder))
        return out
    }

    /** 线性插值重采样到 48 kHz：卡拉 OK 场景够用，且不引入额外依赖。 */
    private fun resample(source: FloatArray, frames: Int): FloatArray {
        if (inputRate == outputRate) return source
        val step = inputRate.toDouble() / outputRate
        val outFrames = (frames / step).toInt() + 1
        val out = FloatArray(outFrames * CHANNELS)
        var position = resamplePhase
        var written = 0
        while (written < outFrames) {
            val index = position.toInt()
            if (index + 1 >= frames) break
            val fraction = (position - index).toFloat()
            for (channel in 0 until CHANNELS) {
                val left = source[index * CHANNELS + channel]
                val right = source[(index + 1) * CHANNELS + channel]
                out[written * CHANNELS + channel] = left + (right - left) * fraction
            }
            written += 1
            position += step
        }
        resamplePhase = (position - frames).coerceAtLeast(0.0)
        return if (written == outFrames) out else out.copyOf(written * CHANNELS)
    }

    private fun ensureEngine(file: File): BandscnetDsp? {
        if (failed) return null
        dsp?.let { if (model != null) return it }
        return try {
            val createdDsp = BandscnetDsp()
            val createdModel = BandscnetModel(file)
            dsp = createdDsp
            model = createdModel
            createdDsp
        } catch (error: IllegalStateException) {
            failed = true
            Timber.tag(TAG).w(error, "karaoke engine unavailable; staying bypassed")
            releaseEngine()
            null
        }
    }

    private fun releaseEngine() {
        runCatching { model?.close() }
        runCatching { dsp?.close() }
        model = null
        dsp = null
    }

    private fun resetStreamState() {
        blockFrames = 0
        fifoFrames = 0
        resamplePhase = 0.0
        java.util.Arrays.fill(block, 0f)
        java.util.Arrays.fill(fifo, 0f)
    }

    private fun bytesPerSample(encoding: Int): Int =
        if (encoding == C.ENCODING_PCM_FLOAT) Float.SIZE_BYTES else Short.SIZE_BYTES

    private companion object {
        const val TAG = "KaraokeProcessor"
        const val CHANNELS = 2

        /** 输出 FIFO 的容量（帧）：两块以上，够跨一次 GC 抖动。 */
        const val FIFO_FRAMES = 16_384
    }
}
