package com.ljyh.mei.sing

/**
 * 多声道人声掩码：把 Band-SCNet 对"立体声下混"估出的人声占比，套用到**每一个**声道上。
 *
 * 杜比全景声（E-AC-3 JOC）在平台解码器上是 7.1.4 的 12 声道 PCM，人声分散在 C、前置和
 * 高度/对象声道里；模型只吃立体声，所以我们先用 12 → 2 的下混让模型估出人声，再把这个
 * 每帧每 bin 的占比（0…1）交给原生侧，对 12 个声道各自做同样的 STFT、乘掩码、逆变换、
 * 重叠相加 —— 结果是每个声道的"人声分量"，混音时按强度减掉。空间信息（其它声道）原样保留。
 *
 * 网格与 [BandscnetDsp] 完全一致：48 kHz、FFT 2048、hop 512、每块 4096 帧、1536 帧历史。
 */
internal class MaskDsp(channels: Int) : AutoCloseable {
    private var handle: Long = nativeCreate(channels)

    /** `pcm` / `out` 是交织的 [BLOCK] * [channels] 帧；`mask` 是 [MASK_SIZE]，索引 `bin * FRAMES + frame`。 */
    fun apply(pcm: FloatArray, mask: FloatArray, out: FloatArray) {
        val h = handle
        if (h == 0L) return
        nativeApply(h, pcm, mask, out)
    }

    fun reset() {
        val h = handle
        if (h != 0L) nativeReset(h)
    }

    override fun close() {
        val h = handle
        handle = 0L
        if (h != 0L) nativeDestroy(h)
    }

    private external fun nativeCreate(channels: Int): Long
    private external fun nativeDestroy(handle: Long)
    private external fun nativeReset(handle: Long)
    private external fun nativeApply(handle: Long, pcm: FloatArray, mask: FloatArray, out: FloatArray)

    internal companion object {
        /** 掩码长度：1024 bin × 8 帧。 */
        const val MASK_SIZE = 1_024 * 8

        init {
            System.loadLibrary("bandscnet_dsp")
        }
    }
}
