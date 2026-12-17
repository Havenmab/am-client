package com.ljyh.mei.sing

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sin

/**
 * 有理比、加窗 sinc 重采样器（交织立体声 float）。
 *
 * 存在的理由：Band-SCNet 只吃 48 kHz，而播放管线通常跑在源采样率上（Apple Music 目录多是 44.1 kHz，
 * 无损还有 48/96/192）。参考实现（sing-for-android 的 SingAudioProcessor）用一对有状态的 SpeexDSP
 * 重采样器把这件事在处理器内部消化掉，于是 AudioProcessor 的输出格式**永远等于输入格式**，
 * Media3 不需要重建 sink。我们现在走同一条路：格式不变，重采样在这里做。
 *
 * 实现要点：
 * - 加窗 sinc（Blackman 窗）+ 相位表。每个输出样本落在输入的两个样本之间，用 32 抽头的
 *   sinc 核做小数延迟插值；相位量化到 [PHASES] 分之一，相邻相位之间线性插值。
 * - 每行系数归一化到 1：保证直流增益精确为 1，长时间播放不会累积电平漂移。
 * - 降采样时把截止频率压到输出奈奎斯特（`cutoff = out/in`），避免 96/192 kHz 音源混叠。
 * - 有状态：跨调用保留输入历史与小数相位，`process` 的输入可以任意分块。
 */
internal class PolyphaseResampler(
    private val inputRate: Int,
    private val outputRate: Int,
) {
    /** 已喂入的输入帧数（含 [finish] 补的零）。 */
    private var inputAbs = 0L

    /** 已产出的输出帧数。 */
    private var outputAbs = 0L

    /** 输入历史环形缓冲：只需要最近 [TAPS] 帧。 */
    private val history = FloatArray(TAPS * CHANNELS)
    private var historyStart = 0
    private var historyLen = 0
    private var historyAbsStart = 0L

    private val ratio = inputRate.toDouble() / outputRate.toDouble()

    /** [phase][tap] 系数表；相位是小数输入位置的量化。 */
    private val table = Array(PHASES + 1) { FloatArray(TAPS) }

    // 必须放在所有属性之后：Kotlin 按声明顺序初始化，init 里用到 history/table 时它们得已经就绪。
    init {
        require(inputRate > 0 && outputRate > 0) { "rates must be positive" }
        buildTable()
        primeHistory()
    }

    /**
     * 消费 [frames] 帧输入，写出最多 `output.size / 2` 帧输出，返回实际写出的帧数。
     *
     * 输出可能少于输入（降采样）或多于输入（升采样）。写不完的输入会留在历史里，
     * 下一次调用继续消费——调用方不需要对齐块边界。
     */
    fun process(input: FloatArray, frames: Int, output: FloatArray): Int {
        val capacity = output.size / CHANNELS
        var consumed = 0
        var produced = 0
        while (produced < capacity) {
            val position = outputAbs * ratio
            val base = floor(position).toLong()
            val lastNeeded = base + HALF
            while (inputAbs <= lastNeeded && consumed < frames) {
                append(input[consumed * CHANNELS], input[consumed * CHANNELS + 1])
                consumed++
                inputAbs++
            }
            if (inputAbs <= lastNeeded) break
            if (base - HALF + 1 < historyAbsStart) {
                // 输出位置已经落到输入历史之外（上游一次喂了太多，或刚刚 reset）：这一帧没有样本
                // 可用，出静音并让输出游标追上。以前这里会越界访问 history，96 kHz 曲目上崩过。
                output[produced * CHANNELS] = 0f
                output[produced * CHANNELS + 1] = 0f
                produced++
                outputAbs++
                continue
            }
            interpolate(position, base, output, produced)
            produced++
            outputAbs++
        }
        // 没算到输出的输入也要进历史：小数相位与后续块的连续性靠它。
        while (consumed < frames) {
            append(input[consumed * CHANNELS], input[consumed * CHANNELS + 1])
            consumed++
            inputAbs++
        }
        return produced
    }

    /**
     * 流结束时把滤波器尾巴吐出来：补齐到 `floor(inputFrames * out/in)` 帧，多出来的部分喂零。
     * 不调用它，一段音频的末尾会少掉几个样本（sinc 核需要"未来"的输入）。
     */
    fun finish(output: FloatArray): Int {
        val expected = floor(inputAbs.toDouble() * outputRate / inputRate).toLong()
        val capacity = output.size / CHANNELS
        var produced = 0
        while (outputAbs < expected && produced < capacity) {
            val position = outputAbs * ratio
            val base = floor(position).toLong()
            val lastNeeded = base + HALF
            while (inputAbs <= lastNeeded) {
                append(0f, 0f)
                inputAbs++
            }
            if (base - HALF + 1 < historyAbsStart) {
                output[produced * CHANNELS] = 0f
                output[produced * CHANNELS + 1] = 0f
                produced++
                outputAbs++
                continue
            }
            interpolate(position, base, output, produced)
            produced++
            outputAbs++
        }
        return produced
    }

    fun reset() {
        inputAbs = 0L
        outputAbs = 0L
        primeHistory()
    }

    /**
     * 历史缓冲先填满 [TAPS] 帧零（绝对位置 -TAPS … -1）。
     *
     * 第一个输出样本的插值点要"看"到负索引的输入；把这些位置当成数字流的静音前导，
     * 既避免越界，又和真实播放"从静音开始"的语义一致。
     */
    private fun primeHistory() {
        java.util.Arrays.fill(history, 0f)
        historyStart = 0
        historyLen = TAPS
        historyAbsStart = -TAPS.toLong()
    }

    private fun append(left: Float, right: Float) {
        if (historyLen == TAPS) {
            historyStart = (historyStart + 1) % TAPS
            historyAbsStart++
            historyLen--
        }
        val slot = (historyStart + historyLen) % TAPS
        history[slot * CHANNELS] = left
        history[slot * CHANNELS + 1] = right
        historyLen++
    }

    private fun interpolate(position: Double, base: Long, output: FloatArray, index: Int) {
        val fraction = (position - base).toFloat()
        val scaled = fraction * PHASES
        var phase = scaled.toInt()
        if (phase < 0) phase = 0
        if (phase >= PHASES) phase = PHASES - 1
        val blend = scaled - phase
        val current = table[phase]
        val next = table[phase + 1]

        var left = 0f
        var right = 0f
        val firstAbsolute = base - HALF + 1
        var slot = (historyStart + (firstAbsolute - historyAbsStart).toInt()).mod(TAPS)
        for (tap in 0 until TAPS) {
            val weight = current[tap] + (next[tap] - current[tap]) * blend
            left += history[slot * CHANNELS] * weight
            right += history[slot * CHANNELS + 1] * weight
            slot++
            if (slot == TAPS) slot = 0
        }
        output[index * CHANNELS] = left
        output[index * CHANNELS + 1] = right
    }

    private fun buildTable() {
        // 升采样时截止在输入奈奎斯特，降采样时压到输出奈奎斯特：两个方向都不混叠。
        val cutoff = minOf(1.0, outputRate.toDouble() / inputRate.toDouble())
        for (phase in 0..PHASES) {
            val fraction = phase.toDouble() / PHASES
            val row = table[phase]
            var sum = 0.0
            for (tap in 0 until TAPS) {
                // 抽头 tap 对应的输入样本离插值点的小数距离。
                val offset = fraction + (HALF - 1) - tap
                val window = if (abs(offset) <= HALF) {
                    0.42 + 0.5 * cos(PI * offset / HALF) + 0.08 * cos(2 * PI * offset / HALF)
                } else {
                    0.0
                }
                val argument = offset * cutoff * PI
                val sinc = if (abs(argument) < 1e-9) 1.0 else sin(argument) / argument
                val weight = cutoff * sinc * window
                row[tap] = weight.toFloat()
                sum += weight
            }
            if (sum != 0.0) {
                for (tap in 0 until TAPS) row[tap] = (row[tap] / sum).toFloat()
            }
        }
    }

    private companion object {
        const val CHANNELS = 2
        const val TAPS = 32
        const val HALF = TAPS / 2

        /** 相位量化级数：512 级 + 线性插值，44.1 kHz 下相位误差 < 0.02 个样本。 */
        const val PHASES = 512
    }
}
