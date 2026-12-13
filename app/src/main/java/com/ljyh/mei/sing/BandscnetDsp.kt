package com.ljyh.mei.sing

/**
 * JNI 侧的 Band-SCNet 流式 STFT 前后端（48 kHz 立体声）。
 *
 * 契约来自 sing-for-android（GPL-3.0）的 bandscnet_dsp.h：FFT 2048、hop 512、
 * 每块 4096 帧、1024 bin、保留 1536 样本历史；输入张量 1024×8×4，输出 1024×8×16。
 * 神经网络推理不在这里，模型由 Kotlin 侧的 ONNX 运行时
 * 负责，本地库只保证前后端与模型文件一致。
 *
 * 一个实例对应一条播放流：seek / 换歌时必须 [reset]，否则状态会带着上一段音频。
 */
internal class BandscnetDsp : AutoCloseable {
    private var handle: Long = nativeCreate()

    /** 清空历史与重叠相加缓冲：seek、切歌、flush 时调用。 */
    fun reset() {
        if (handle != 0L) nativeReset(handle)
    }

    /** 4096 帧交织立体声 PCM → 模型输入张量（[INPUT_SIZE] 个 float）。 */
    fun analyze(pcm: FloatArray, tensor: FloatArray) {
        if (handle == 0L) return
        nativeAnalyze(handle, pcm, tensor)
    }

    /**
     * 模型输出张量 → 4096 帧的人声与伴奏。两者都是交织立体声，长度 [BLOCK] * 2；
     * 不需要伴奏时传 null，本地库会跳过第三组求和。
     */
    fun synthesize(tensor: FloatArray, vocals: FloatArray, accompaniment: FloatArray?) {
        if (handle == 0L) return
        nativeSynthesize(handle, tensor, vocals, accompaniment)
    }

    override fun close() {
        if (handle != 0L) {
            nativeDestroy(handle)
            handle = 0L
        }
    }

    private external fun nativeCreate(): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeReset(handle: Long)
    private external fun nativeAnalyze(handle: Long, pcm: FloatArray, tensor: FloatArray)
    private external fun nativeSynthesize(
        handle: Long,
        tensor: FloatArray,
        vocals: FloatArray,
        accompaniment: FloatArray?,
    )

    internal companion object {
        /** 模型要求的采样率：48 kHz，与 Apple Music 的 44.1 kHz 目录需要重采样。 */
        const val SAMPLE_RATE = 48_000

        /** 每次分析/合成的立体声帧数。 */
        const val BLOCK = 4_096

        /** 一块里的 STFT 帧数与频点数（FFT 2048 → 1024 个 bin，Nyquist 丢弃）。 */
        const val FRAMES = 8
        const val BINS = 1_024

        /** 模型输入的 float 数：1024 bin × 8 帧 × 4 平面。 */
        const val INPUT_SIZE = 32_768

        /** 模型输出的 float 数：1024 bin × 8 帧 × 16 平面（4 组）。 */
        const val OUTPUT_SIZE = 131_072

        /** 模型固有延迟（样本数，约 32 ms）。 */
        const val LATENCY_SAMPLES = 1_536

        init {
            System.loadLibrary("bandscnet_dsp")
        }
    }
}
