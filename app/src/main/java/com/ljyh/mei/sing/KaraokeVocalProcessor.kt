package com.ljyh.mei.sing

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import timber.log.Timber

/** 唱歌（人声分离）的设置快照。level 是"人声保留比例"：1 = 原声，0 = 只剩伴奏。 */
internal data class KaraokeSettings(
    val enabled: Boolean = false,
    val level: Float = DEFAULT_LEVEL,
) {
    companion object {
        const val DEFAULT_LEVEL = 1f

        /** 滑块视觉上的最低位置（约 6.4%）。音频侧把"到底"当成 0，见 vocalGainFor。 */
        const val MIN_LEVEL = 10f / 156f
    }
}

/**
 * 实时人声分离，常驻在 Media3 的 AudioProcessor 链里。
 *
 * 处理策略逐条对齐参考实现 sing-for-android（SingAudioProcessor + AiStemSeparationEngine，
 * 模型同为 Oppo Band-SCNet）；差别只在于它是 LSPosed 模块、这是我们自己的播放器：
 *
 * 1. **输出格式永远等于输入格式**。模型吃 48 kHz，其它采样率由 [PolyphaseResampler] 在内部双向
 *    重采样，而不是把输出报成 48 kHz 交给 Media3。这条是"只能切歌生效 / 切换时顿一下"的根因：
 *    一旦 onConfigure 报出不同的采样率，DefaultAudioSink 必须重建（新 AudioTrack + seek +
 *    prepare），那是几十到几百毫秒的硬停顿，而且必然在波形中间截断出爆音。
 * 2. **推理在独立线程**。queueInput 只做「把输入压进 ring + 取出已经算好的帧」；一块 4096 帧
 *    （85 ms）的推理压在播放线程上，就是用户听到的"掉帧"。
 * 3. **块间天然连续**。[BandscnetDsp] 自带 1536 样本分析历史与 11 帧重叠相加，相邻块无缝衔接。
 *    混音用 `in - (1-level) * vocal`：level=1 时逐样本等于原声，所以开关与强度变化都只是增益
 *    变化，不存在阶跃爆音。
 * 4. **只输出人声轨已经算到的帧**。读取游标的上限是 `min(已写入原声, 人声轨已就绪)`，
 *    等不到就先少给 sink 一点数据（AudioTrack 里的存量盖住这几十毫秒），**绝不补静音或原声**——
 *    补原声会让消人声"一抽一抽地漏"，这正是参考实现踩过的坑。只有模型持续落后
 *    [STARVE_LIMIT_MS] 才退回原声。
 * 5. **跟不上就淡出到原声**。模型来不及的地方输出原声，重新进入分离时用 [WET_FADE_FRAMES]
 *    淡入，边界不会有台阶。
 * 6. **关闭后不回退到直通**。同一条流里一旦分离过，就继续走"延迟 + 增益"的路径（level 拉回 1
 *    等于逐样本原声），这样再打开是毫秒级生效，也不会因为跳过一段音频而出一声咔哒；
 *    只有 flush（seek/换歌/换格式）才回到直通。
 */
@UnstableApi
internal class KaraokeVocalProcessor(
    private val settings: () -> KaraokeSettings,
    private val modelFile: () -> File,
) : BaseAudioProcessor() {

    // ---- 配置：onConfigure 决定 ----
    private var encoder = C.ENCODING_PCM_16BIT
    private var inputRate = BandscnetDsp.SAMPLE_RATE
    private var frameBytes = CHANNELS * Short.SIZE_BYTES

    // ---- 48 kHz 引擎状态：全部由 lock 保护 ----
    private val lock = ReentrantLock()
    private val work = lock.newCondition()
    private val inferenceLock = ReentrantLock(true)

    private var inRing = FloatArray(RING_FRAMES * CHANNELS)
    private var stemRing = FloatArray(RING_FRAMES * CHANNELS)
    private var inWrite = 0L
    private var inProcessed = 0L
    private var stemReadyEnd = 0L
    private var outRead = 0L
    private var generation = 0L

    @Volatile private var running = false
    @Volatile private var active = false
    @Volatile private var engaged = false
    @Volatile private var endOfStream = false

    /** 人声轨是否已经和读取游标对上：false 时输出原声，等 worker 从 `outRead` 重新对齐。 */
    @Volatile private var stemArmed = false
    private var armRequested = false
    private var worker: Thread? = null

    private var dsp: BandscnetDsp? = null
    private var model: BandscnetModel? = null
    @Volatile private var engineLoading = false
    @Volatile private var engineFailed = false

    /** 设备采样率下的帧计数：进多少吐多少，长曲不漂。 */
    private var sourceFrames = 0L
    private var outputFrames = 0L

    private var down: PolyphaseResampler? = null
    private var up: PolyphaseResampler? = null

    private var gain = 1f
    private var wetFadeStart = Long.MIN_VALUE

    // ---- 播放线程独占的缓冲 ----
    private var source = FloatArray(0)
    private var buf48 = FloatArray(0)
    private var devMix = FloatArray(0)

    /** 当前流的声道数：2 = 立体声直通模型；>2 = 杜比全景声那类多声道 PCM。 */
    private var channels = CHANNELS

    /** ring 的帧容量与掩码按声道数变化（多声道时压缩到 2^17 控制内存）。 */
    private var ringFrames = RING_FRAMES
    private var ringMask = (RING_FRAMES * CHANNELS - 1).toLong()

    private var mix48 = FloatArray(MAX_OUT_FRAMES * CHANNELS)
    private var block = FloatArray(BandscnetDsp.BLOCK * CHANNELS)
    private var vocal = FloatArray(BandscnetDsp.BLOCK * CHANNELS)
    private val spectralIn = FloatArray(BandscnetDsp.INPUT_SIZE)
    private val spectralOut = FloatArray(BandscnetDsp.OUTPUT_SIZE)

    /** 多声道：模型只看下混出来的立体声，掩码再套回每个声道。 */
    private var maskDsp: MaskDsp? = null
    private var downmix = FloatArray(BandscnetDsp.BLOCK * CHANNELS)
    private val maskScratch = FloatArray(MaskDsp.MASK_SIZE)

    private var eosTail: ByteBuffer? = null

    /** 等不到人声轨的起始时刻（lock 保护）：超过 [STARVE_LIMIT_MS] 才退回原声。 */
    private var starveSinceMs = 0L

    /** 上一次 flush/configure 的时刻，用来量"多久之后才重新有输出"（诊断开关延迟）。 */
    private var flushAtMs = 0L
    private var outputLogged = true

    /**
     * 切换遮掩：开关时要 flush 掉 AudioTrack 里已排队的音频，而 seek 之后解码器往往从更早的
     * sync/segment 位置重新起播，那一小段会被重放一遍。这里用一段静音把它盖住，随后淡入，
     * 听感是"一个很短的停顿"，而不是"同一句话说了两遍"。
     */
    @Volatile private var maskRequested = false
    private var maskFrames = 0L
    private var entryFadeFrames = 0L

    // ---- 诊断 ----
    @Volatile private var inferenceNanos = 0L
    @Volatile private var inferenceBlocks = 0L
    @Volatile private var dryFrames = 0L

    /** 人声估计与输入的能量累计，用来算"模型在这段素材上找到了多少人声"。 */
    @Volatile private var vocalEnergyAccumulator = 0.0
    @Volatile private var inputEnergyAccumulator = 0.0

    // ---- 输出连续性诊断：定位"偶尔卡一下 + 爆音"到底出在哪一步 ----
    @Volatile private var emptyOutputCalls = 0L
    @Volatile private var trimmedCalls = 0L
    @Volatile private var dryReentries = 0L
    @Volatile private var minReadableFrames = Long.MAX_VALUE
    @Volatile private var flowWindowStartMs = 0L

    /**
     * 预加载模型：拨开关时先调一次，把 ORT 会话的建立（实测约 130 ms）挪到用户开始听之前，
     * 免得第一次开启时先安静一大截。
     */
    fun preload() {
        ensureEngineAsync()
    }

    /**
     * 请一次切换遮掩：开关时由播放服务在 seek 之前调用，flush 之后先出 [MASK_MS] 毫秒静音，
     * 再 [ENTRY_FADE_MS] 毫秒淡入，用来盖掉 seek 重解码导致的那一小段重放。
     */
    fun requestSwitchMask() {
        maskRequested = true
    }

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val inputChannels = inputAudioFormat.channelCount
        val multichannel = inputChannels > CHANNELS
        val supported = inputChannels in CHANNELS..MAX_CHANNELS &&
            (inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT ||
                inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) &&
            inputAudioFormat.sampleRate in MIN_RATE..MAX_RATE &&
            // 多声道只在模型采样率上支持：重采样器是立体声专用的，Atmos 也永远是 48 kHz。
            (!multichannel || inputAudioFormat.sampleRate == BandscnetDsp.SAMPLE_RATE)
        val file = modelFile()
        if (!supported || !file.isFile) {
            // 没有模型/格式不支持：整段旁路，链路里等于没这个节点。
            // 这里必须打一行：杜比全景声（E-AC-3 JOC）被平台解码器解成多声道 PCM 时，
            // 处理器就是因为声道数不受支持而整段旁路的——日志是唯一能看出这件事的地方。
            Timber.tag(TAG).d(
                "karaoke bypassed: %d Hz %d ch enc=%d model=%s",
                inputAudioFormat.sampleRate,
                inputChannels,
                inputAudioFormat.encoding,
                if (file.isFile) "present" else "missing",
            )
            releaseEngine()
            return AudioProcessor.AudioFormat.NOT_SET
        }
        encoder = inputAudioFormat.encoding
        inputRate = inputAudioFormat.sampleRate
        channels = inputChannels
        ringFrames = if (multichannel) MULTICHANNEL_RING_FRAMES else RING_FRAMES
        ringMask = (ringFrames * channels - 1).toLong()
        frameBytes = channels * if (encoder == C.ENCODING_PCM_FLOAT) Float.SIZE_BYTES else Short.SIZE_BYTES
        // 换了格式/换了曲目：允许重新尝试加载模型（用户可能刚导入文件）。
        engineFailed = false
        try {
            inRing = FloatArray(ringFrames * channels)
            stemRing = FloatArray(ringFrames * channels)
            mix48 = FloatArray(MAX_OUT_FRAMES * channels)
            block = FloatArray(BandscnetDsp.BLOCK * channels)
            vocal = FloatArray(BandscnetDsp.BLOCK * channels)
            downmix = FloatArray(BandscnetDsp.BLOCK * CHANNELS)
            maskDsp?.close()
            maskDsp = if (multichannel) MaskDsp(channels) else null
            down = if (!multichannel && inputRate != BandscnetDsp.SAMPLE_RATE) {
                PolyphaseResampler(inputRate, BandscnetDsp.SAMPLE_RATE)
            } else {
                null
            }
            up = if (!multichannel && inputRate != BandscnetDsp.SAMPLE_RATE) {
                PolyphaseResampler(BandscnetDsp.SAMPLE_RATE, inputRate)
            } else {
                null
            }
            resetStreamState()
        } catch (error: Throwable) {
            // onConfigure 抛异常会让 ExoPlayer 直接报播放错误：唱歌出问题绝不能拖垮播放。
            Timber.tag(TAG).e(error, "karaoke configure failed; bypassing")
            down = null
            up = null
            maskDsp?.close()
            maskDsp = null
            releaseEngine()
            return AudioProcessor.AudioFormat.NOT_SET
        }
        // 关键：原样返回输入格式。sink 因此永远不需要为唱歌重建。
        Timber.tag(TAG).d(
            "karaoke ready: %d Hz %d ch enc=%d (%s)",
            inputRate,
            channels,
            encoder,
            if (multichannel) "multichannel mask" else "stereo",
        )
        return AudioProcessor.AudioFormat(inputRate, channels, encoder)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val framesIn = inputBuffer.remaining() / frameBytes
        if (framesIn <= 0) {
            inputBuffer.position(inputBuffer.limit())
            replaceOutputBuffer(0).flip()
            return
        }
        try {
            processInputBuffer(inputBuffer, framesIn)
        } catch (error: Throwable) {
            // 同样的理由：这里是播放线程，异常逃出去等于播放失败。降级成直通并记录一次。
            Timber.tag(TAG).e(error, "karaoke queueInput failed; falling back to pass-through")
            active = false
            engaged = false
            inputBuffer.position(inputBuffer.limit())
            replaceOutputBuffer(0).flip()
        }
    }

    private fun processInputBuffer(inputBuffer: ByteBuffer, framesIn: Int) {
        val state = settings()
        val wasActive = active
        active = state.enabled
        if (active) {
            engaged = true
            ensureEngineAsync()
            // 人声轨没对齐就请求重新对齐：首播、重新打开、换歌后都走这一条。
            lock.withLock {
                if (!stemArmed && !armRequested) {
                    armRequested = true
                    work.signalAll()
                }
                // 重新打开时从"原声"开始渐变，避免一上来就按目标强度切进湿声。
                if (!wasActive) {
                    gain = 1f
                    flushAtMs = SystemClock.elapsedRealtime()
                    outputLogged = false
                }
            }
        } else if (wasActive) {
            // 关掉推理后模型状态与音频时间轴就脱节了：下次打开必须重新对齐，
            // 否则会读到旧的人声块（听感上是左一下右一下的漏音）。
            lock.withLock { stemArmed = false }
        }
        if (active != wasActive) {
            Timber.tag(TAG).d(
                "karaoke: enabled=%s engaged=%s read=%d write=%d stem=%d",
                active, engaged, outRead, inWrite, stemReadyEnd,
            )
        }
        if (!engaged && maskFrames <= 0L && entryFadeFrames <= 0L) {
            // 本条流从没开过唱歌：逐字节直通，格式与长度都不动。
            copyThrough(inputBuffer)
            return
        }
        // 遮掩期间要能自己产出静音帧，所以走 ring 这条路（关闭状态下它等于原声直通）。
        engaged = true

        val pcm = readInput(inputBuffer, framesIn)
        sourceFrames += framesIn

        val downsampler = down
        val pushPcm: FloatArray
        val frames48: Int
        if (downsampler == null) {
            pushPcm = pcm
            frames48 = framesIn
        } else {
            ensureBuf48(framesIn)
            frames48 = downsampler.process(pcm, framesIn, buf48)
            pushPcm = buf48
        }

        val framesOut48: Int
        lock.withLock {
            pushInputLocked(pushPcm, frames48)
            // 只输出**人声轨已经算到**的帧。人声轨是每 85 ms 一整块（4096 帧）算出来的，
            // 而 sink 大约每 20–50 ms 来要一次数据；如果把可用的都一次抽干，下一次调用就会
            // 没有数据可给（实测每秒 20 次空输出），听感就是"一跳一跳 + 恢复时爆音"。
            // 所以每次只吐"刚推进来的量"的 1.5 倍，靠 ring 里的积压吸收块边界；积压超过 4 秒
            // （暂停恢复/seek 之后）才放开快速排空。
            val limit = if (!active || !stemArmed) inWrite else minOf(inWrite, stemReadyEnd)
            var readable = limit - outRead
            if (readable <= 0L && active) {
                // 模型真的跟不上（正常一块 ~18 ms，留 250 ms 余量）：退回原声，别把 sink 饿死。
                val now = SystemClock.elapsedRealtime()
                if (starveSinceMs == 0L) starveSinceMs = now
                if (now - starveSinceMs >= STARVE_LIMIT_MS) {
                    readable = inWrite - outRead
                    starveSinceMs = 0L
                }
            } else {
                starveSinceMs = 0L
            }
            // 多声道一次给 8192 帧就够：12 声道 × 32768 帧的输出缓冲对 sink 太大。
            val hardCap = if (channels > CHANNELS) MULTICHANNEL_OUT_FRAMES.toLong() else MAX_OUT_FRAMES.toLong()
            // 关键：一次最多只产出"这一拍真正能写进 sink 的量"。
            // 高解析度曲目（96/192 kHz）下，48 kHz 域的 32768 帧等于 2~4 倍的设备帧；
            // 如果先产出再按 `sourceFrames - outputFrames` 截断，多出来的处理结果会被丢掉，
            // 输出游标和重采样器的状态从此对不上——听感就是不停欠载、暂停/播放抽搐。
            val budgetDev = (sourceFrames - outputFrames).coerceAtLeast(0L)
            val budget48 = if (down == null && up == null) {
                budgetDev
            } else {
                budgetDev * BandscnetDsp.SAMPLE_RATE / inputRate
            }
            val backlog = inWrite - outRead
            val smoothCap = frames48.toLong() + frames48 / 2
            val cap = if (backlog > DRAIN_THRESHOLD_FRAMES) hardCap else minOf(smoothCap, hardCap)
            val wanted = minOf(readable, cap, budget48).coerceAtLeast(0L).toInt()
            framesOut48 = wanted
            if (wanted > 0) {
                renderMixLocked(wanted)
                applyMaskLocked(wanted)
                outRead += wanted
            }
            if (wanted == 0) emptyOutputCalls++
            if (readable < minReadableFrames) minReadableFrames = readable
        }
        // 每秒一条：只在真的出现空输出/被截断/掉回原声时才打，用来定位"卡一下 + 爆音"。
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - flowWindowStartMs >= 1_000L) {
            flowWindowStartMs = nowMs
            if (emptyOutputCalls > 0L || trimmedCalls > 0L || dryReentries > 0L) {
                Timber.tag(TAG).d(
                    "karaoke flow: empty=%d trimmed=%d dryReentry=%d minReadable=%d backlog=%d procLag=%d stemLag=%d",
                    emptyOutputCalls,
                    trimmedCalls,
                    dryReentries,
                    if (minReadableFrames == Long.MAX_VALUE) 0L else minReadableFrames,
                    inWrite - outRead,
                    inWrite - inProcessed,
                    inWrite - stemReadyEnd,
                )
                emptyOutputCalls = 0L
                trimmedCalls = 0L
                dryReentries = 0L
                minReadableFrames = Long.MAX_VALUE
            }
        }
        if (framesOut48 == 0) {
            // 这一拍没有可输出的人声轨（在攒第一块，或模型恰好还没算完）：先不给 sink 数据，
            // AudioTrack 里的存量会盖过这几十毫秒，比塞原声好得多。
            replaceOutputBuffer(0).flip()
            return
        }
        if (!outputLogged) {
            outputLogged = true
            Timber.tag(TAG).d(
                "karaoke: output resumed %d ms after flush/configure",
                SystemClock.elapsedRealtime() - flushAtMs,
            )
        }

        val upsampler = up
        val outPcm: FloatArray
        val produced: Int
        if (upsampler == null) {
            outPcm = mix48
            produced = framesOut48
        } else {
            ensureDevMix(framesOut48)
            produced = upsampler.process(mix48, framesOut48, devMix)
            outPcm = devMix
        }
        // 输出帧数不超过已消费的源帧数：累计不漂移，段的末尾也不会多吐。
        val allowed = minOf((sourceFrames - outputFrames).coerceAtLeast(0L), produced.toLong()).toInt()
        if (allowed < produced) trimmedCalls++
        writeOutput(outPcm, allowed)
        outputFrames += allowed
    }

    override fun onQueueEndOfStream() {
        if (!engaged) return
        lock.withLock {
            endOfStream = true
            work.signalAll()
        }
        // 模型有 1536 样本的前视，收尾要让它把最后一块算完，否则段尾会被截掉。
        val deadline = SystemClock.elapsedRealtime() + EOS_WAIT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            val done = lock.withLock {
                !active || dsp == null || (inProcessed >= inWrite && stemReadyEnd >= inWrite)
            }
            if (done) break
            try {
                Thread.sleep(4L)
            } catch (ignored: InterruptedException) {
                Thread.currentThread().interrupt()
                break
            }
        }
        eosTail = buildTail()
    }

    override fun getOutput(): ByteBuffer {
        val tail = eosTail
        if (tail != null) {
            eosTail = null
            return tail
        }
        return super.getOutput()
    }

    override fun isEnded(): Boolean = eosTail == null && super.isEnded()

    override fun onFlush(streamMetadata: AudioProcessor.StreamMetadata) {
        val wasEngaged = engaged
        val readBefore = outRead
        flushAtMs = SystemClock.elapsedRealtime()
        outputLogged = false
        Timber.tag(TAG).d("karaoke: flush (engaged=%s, read=%d)", wasEngaged, readBefore)
        lock.withLock {
            generation++
            engaged = false
            endOfStream = false
            inWrite = 0L
            inProcessed = 0L
            stemReadyEnd = 0L
            outRead = 0L
            sourceFrames = 0L
            outputFrames = 0L
            stemArmed = false
            armRequested = false
            gain = 1f
            wetFadeStart = Long.MIN_VALUE
            work.signalAll()
        }
        down?.reset()
        up?.reset()
        eosTail = null
        armMaskIfRequested()
        if (wasEngaged) {
            // 只有这里会和推理抢 dsp/model 的状态，用推理锁对齐。
            inferenceLock.withLock {
                dsp?.reset()
                model?.reset()
            }
            Timber.tag(TAG).d("karaoke: flushed after engaged stream")
        }
    }

    override fun onReset() {
        releaseEngine()
        maskDsp?.close()
        maskDsp = null
        lock.withLock {
            generation++
            engaged = false
            active = false
            endOfStream = false
            inWrite = 0L
            inProcessed = 0L
            stemReadyEnd = 0L
            outRead = 0L
            sourceFrames = 0L
            outputFrames = 0L
            gain = 1f
            wetFadeStart = Long.MIN_VALUE
        }
        down?.reset()
        up?.reset()
        eosTail = null
    }

    // ------------------------------------------------------------------
    // 混音与 IO
    // ------------------------------------------------------------------

    /**
     * 从 [outRead] 起渲染 [frames] 帧 48 kHz 输出。
     *
     * `out = in - (1 - level) * vocal`：level=1 时逐样本等于原声，所以强度/开关都只是增益变化。
     * 模型还没算到的位置输出原声；从"原声"重新进入"分离"时按 [WET_FADE_FRAMES] 淡入。
     */
    private fun renderMixLocked(frames: Int) {
        val target = vocalGainFor(settings().level)
        val step = 1f / GAIN_RAMP_FRAMES
        val canSeparate = active && stemArmed && dsp != null && model != null
        val stemEnd = stemReadyEnd
        val channelCount = channels
        var position = outRead
        var current = gain
        var dry = 0L
        for (index in 0 until frames) {
            val outBase = index * channelCount
            if (canSeparate && position < stemEnd) {
                if (wetFadeStart == Long.MIN_VALUE) wetFadeStart = position
                val fade = ((position - wetFadeStart + 1).toFloat() / WET_FADE_FRAMES).coerceIn(0f, 1f)
                val amount = (1f - current) * fade
                for (channel in 0 until channelCount) {
                    val slot = ((position * channelCount + channel) and ringMask).toInt()
                    mix48[outBase + channel] = inRing[slot] - amount * stemRing[slot]
                }
            } else {
                // 没算到（或已关闭）：原声。重新进入分离时要重新淡入。
                if (canSeparate && wetFadeStart != Long.MIN_VALUE) dryReentries++
                wetFadeStart = Long.MIN_VALUE
                for (channel in 0 until channelCount) {
                    val slot = ((position * channelCount + channel) and ringMask).toInt()
                    mix48[outBase + channel] = inRing[slot]
                }
                if (canSeparate) dry++
            }
            current += if (target > current) minOf(step, target - current) else -minOf(step, current - target)
            position++
        }
        gain = current
        if (dry > 0L) dryFrames += dry
    }

    /**
     * 滑块位置 → 实际的人声保留比例。
     *
     * **测试改动**：滑块视觉上留了一点余量（最底部是 [KaraokeSettings.MIN_LEVEL]，约 6.4%），
     * 但音频侧把"到底"当成 0 —— 也就是拖到底就是完全消除人声，其它位置仍是原来的线性关系。
     */
    private fun vocalGainFor(level: Float): Float {
        val bounded = level.coerceIn(0f, 1f)
        return if (bounded <= KaraokeSettings.MIN_LEVEL + 1e-4f) 0f else bounded
    }

    /**
     * 把切换处的这一小段换成静音 + 淡入。
     *
     * 只在 flush/configure 之后的那一次请求里生效，长度由 [MASK_MS] 决定：这段静音正好覆盖
     * seek 后解码器重放的那一小截，用户听到的是"停了一下"，而不是"同一段又唱了一遍"。
     */
    private fun applyMaskLocked(frames: Int) {
        if (maskFrames <= 0L && entryFadeFrames <= 0L) return
        val channelCount = channels
        for (index in 0 until frames) {
            val base = index * channelCount
            if (maskFrames > 0L) {
                for (channel in 0 until channelCount) mix48[base + channel] = 0f
                maskFrames--
            } else if (entryFadeFrames > 0L) {
                val factor = 1f - entryFadeFrames / ENTRY_FADE_FRAMES.toFloat()
                for (channel in 0 until channelCount) mix48[base + channel] *= factor
                entryFadeFrames--
            }
        }
    }

    private fun armMaskIfRequested() {
        if (!maskRequested) return
        maskRequested = false
        maskFrames = MASK_FRAMES
        entryFadeFrames = ENTRY_FADE_FRAMES
        Timber.tag(TAG).d(
            "karaoke: masking %d ms + %d ms fade-in after the switch",
            MASK_FRAMES * 1000 / BandscnetDsp.SAMPLE_RATE,
            ENTRY_FADE_FRAMES * 1000 / BandscnetDsp.SAMPLE_RATE,
        )
    }

    private fun pushInputLocked(pcm: FloatArray, frames: Int) {
        if (frames <= 0) return
        val used = inWrite - outRead
        val room = (ringFrames - used).coerceAtLeast(0L)
        val count = minOf(frames.toLong(), room).toInt()
        if (count < frames) {
            Timber.tag(TAG).w("karaoke ring full: dropping %d of %d frames", frames - count, frames)
        }
        val channelCount = channels
        for (i in 0 until count * channelCount) {
            inRing[((inWrite * channelCount + i) and ringMask).toInt()] = pcm[i]
        }
        inWrite += count
        work.signalAll()
    }

    private fun readInput(inputBuffer: ByteBuffer, frames: Int): FloatArray {
        val count = frames * channels
        if (source.size < count) source = FloatArray(count)
        inputBuffer.order(ByteOrder.nativeOrder())
        if (encoder == C.ENCODING_PCM_FLOAT) {
            inputBuffer.asFloatBuffer().get(source, 0, count)
            inputBuffer.position(inputBuffer.position() + count * Float.SIZE_BYTES)
        } else {
            val shorts = inputBuffer.asShortBuffer()
            for (index in 0 until count) source[index] = shorts.get(index) * SHORT_TO_FLOAT
            inputBuffer.position(inputBuffer.position() + count * Short.SIZE_BYTES)
        }
        return source
    }

    private fun copyThrough(inputBuffer: ByteBuffer) {
        val out = replaceOutputBuffer(inputBuffer.remaining())
        out.put(inputBuffer)
        inputBuffer.position(inputBuffer.limit())
        out.flip()
    }

    private fun writeOutput(pcm: FloatArray, frames: Int) {
        if (frames <= 0) {
            replaceOutputBuffer(0).flip()
            return
        }
        val out = replaceOutputBuffer(frames * frameBytes)
        putSamples(out, pcm, frames)
        out.flip()
    }

    private fun putSamples(out: ByteBuffer, pcm: FloatArray, frames: Int) {
        out.order(ByteOrder.nativeOrder())
        val count = frames * channels
        if (encoder == C.ENCODING_PCM_FLOAT) {
            for (index in 0 until count) out.putFloat(pcm[index])
        } else {
            for (index in 0 until count) out.putShort(sampleOf(pcm[index]))
        }
    }

    private fun sampleOf(value: Float): Short =
        (value.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort()

    private fun ensureBuf48(framesIn: Int) {
        val needed = framesIn * BandscnetDsp.SAMPLE_RATE / inputRate + TAIL_SLACK_FRAMES
        if (buf48.size < needed * CHANNELS) buf48 = FloatArray(needed * CHANNELS)
    }

    private fun ensureDevMix(frames48: Int) {
        val needed = frames48 * inputRate / BandscnetDsp.SAMPLE_RATE + TAIL_SLACK_FRAMES
        if (devMix.size < needed * CHANNELS) devMix = FloatArray(needed * CHANNELS)
    }

    /** 流结束时把 ring 里剩下的帧（含重采样器尾巴）全部挤出来，别让曲尾少几十毫秒。 */
    private fun buildTail(): ByteBuffer? {
        down?.let { downsampler ->
            ensureBuf48(0)
            val tail = downsampler.finish(buf48)
            if (tail > 0) lock.withLock { pushInputLocked(buf48, tail) }
        }
        var remaining = lock.withLock { (inWrite - outRead).coerceAtLeast(0L).toInt() }
        if (remaining <= 0) return null
        val out = ByteBuffer
            .allocateDirect((remaining + TAIL_SLACK_FRAMES * 2) * frameBytes)
            .order(ByteOrder.nativeOrder())
        while (remaining > 0) {
            val frames = minOf(remaining, MAX_OUT_FRAMES)
            lock.withLock {
                renderMixLocked(frames)
                outRead += frames
            }
            val upsampler = up
            val pcm: FloatArray
            val produced: Int
            if (upsampler == null) {
                pcm = mix48
                produced = frames
            } else {
                ensureDevMix(frames)
                produced = upsampler.process(mix48, frames, devMix)
                pcm = devMix
            }
            val allowed = minOf((sourceFrames - outputFrames).coerceAtLeast(0L), produced.toLong()).toInt()
            if (allowed > 0) {
                putSamples(out, pcm, allowed)
                outputFrames += allowed
            }
            remaining -= frames
        }
        up?.let { upsampler ->
            ensureDevMix(0)
            val tail = upsampler.finish(devMix)
            val allowed = minOf((sourceFrames - outputFrames).coerceAtLeast(0L), tail.toLong()).toInt()
            if (allowed > 0) {
                putSamples(out, devMix, allowed)
                outputFrames += allowed
            }
        }
        out.flip()
        return if (out.hasRemaining()) out else null
    }

    // ------------------------------------------------------------------
    // 推理线程
    // ------------------------------------------------------------------

    private fun ensureEngineAsync() {
        lock.withLock {
            if (dsp != null && model != null) return
            if (engineLoading || engineFailed) return
            engineLoading = true
        }
        val file = modelFile()
        Thread({
            try {
                val createdDsp = BandscnetDsp()
                val createdModel = BandscnetModel(file)
                lock.withLock {
                    dsp = createdDsp
                    model = createdModel
                    engineLoading = false
                    startWorkerLocked()
                }
                Timber.tag(TAG).d("karaoke engine ready: %s", file.name)
            } catch (error: Throwable) {
                lock.withLock {
                    engineLoading = false
                    engineFailed = true
                    active = false
                }
                Timber.tag(TAG).w(error, "karaoke engine unavailable; staying bypassed")
            }
        }, "karaoke-engine").apply {
            isDaemon = true
            start()
        }
    }

    private fun startWorkerLocked() {
        if (running) return
        running = true
        val thread = Thread({ workerLoop() }, "karaoke-stem")
        thread.isDaemon = true
        worker = thread
        thread.start()
    }

    private fun stopWorker() {
        lock.withLock {
            running = false
            work.signalAll()
        }
        worker?.let { thread ->
            try {
                thread.join(STOP_JOIN_MS)
            } catch (ignored: InterruptedException) {
                Thread.currentThread().interrupt()
            }
        }
        worker = null
        // 推理可能还在跑（join 超时）：等它出来再让调用方关闭 dsp/model。
        inferenceLock.withLock { /* 对齐到推理边界 */ }
    }

    private fun releaseEngine() {
        stopWorker()
        val oldDsp = dsp
        val oldModel = model
        dsp = null
        model = null
        oldModel?.let { model -> closeQuietly { model.close() } }
        oldDsp?.let { engine -> closeQuietly { engine.close() } }
    }

    private inline fun closeQuietly(block: () -> Unit) {
        try {
            block()
        } catch (_: Throwable) {
            // 关闭失败没有补救动作：进程/流结束时会一起回收。
        }
    }

    private fun workerLoop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO)
        Timber.tag(TAG).i("karaoke worker started")
        while (true) {
            var start = Long.MIN_VALUE
            var blockGeneration = -1L
            var arm = false
            lock.withLock {
                while (running) {
                    if (armRequested) {
                        arm = true
                        break
                    }
                    val available = inWrite - inProcessed
                    val ready = active && stemArmed && dsp != null && model != null
                    val needsBlock = ready &&
                        (available >= BandscnetDsp.BLOCK || (endOfStream && stemReadyEnd < inWrite))
                    if (needsBlock) {
                        start = inProcessed
                        blockGeneration = generation
                        inProcessed = start + BandscnetDsp.BLOCK
                        break
                    }
                    try {
                        work.await()
                    } catch (ignored: InterruptedException) {
                        running = false
                    }
                }
            }
            if (!running) break
            if (arm) {
                armStems()
                continue
            }
            if (start == Long.MIN_VALUE) continue
            if (!runInference(start, blockGeneration)) continue
            lock.withLock {
                if (running && blockGeneration == generation) {
                    writeStemsLocked(start)
                    stemReadyEnd = maxOf(
                        stemReadyEnd,
                        start - BandscnetDsp.LATENCY_SAMPLES + BandscnetDsp.BLOCK,
                    )
                    work.signalAll()
                }
            }
        }
        Timber.tag(TAG).i("karaoke worker stopped")
    }

    /**
     * 让模型从**当前读取位置**重新开始，块序列与读取游标严格对齐。
     *
     * 重新打开唱歌、换歌之后都走这里：先把 dsp/model 的循环状态清零（否则上一段音频会以残响
     * 形式漏进来），再令 `inProcessed = stemReadyEnd = outRead`。这样第一块覆盖
     * `[outRead, outRead + 2560)`，后续块依次接上，不会出现"跳过一段没写过的人声轨"。
     */
    private fun armStems() {
        inferenceLock.withLock {
            closeQuietly { dsp?.reset() }
            closeQuietly { model?.reset() }
            // 多声道的掩码前端也有重叠相加历史，重新对齐时要一起清掉，否则开头会带上一段的残留。
            closeQuietly { maskDsp?.reset() }
        }
        lock.withLock {
            if (running) {
                inProcessed = outRead
                stemReadyEnd = outRead
                armRequested = false
                stemArmed = true
                work.signalAll()
                Timber.tag(TAG).d("karaoke stems armed at %d (write=%d)", outRead, inWrite)
            }
        }
    }

    /** 复制一块输入（不足补零）并跑一次推理。返回 false 表示引擎不可用。 */
    private fun runInference(start: Long, blockGeneration: Long): Boolean {
        val engine = dsp ?: return false
        val model = model ?: return false
        val channelCount = channels
        val multichannel = channelCount > CHANNELS
        lock.withLock {
            if (!running || blockGeneration != generation) return false
            val available = ((inWrite - start).coerceAtLeast(0L))
                .coerceAtMost(BandscnetDsp.BLOCK.toLong()).toInt()
            for (index in 0 until available) {
                val base = index * channelCount
                for (channel in 0 until channelCount) {
                    val slot = (((start + index) * channelCount + channel) and ringMask).toInt()
                    block[base + channel] = inRing[slot]
                }
            }
            var index = available * channelCount
            while (index < block.size) {
                block[index] = 0f
                index++
            }
            if (multichannel) downmixBlockLocked(BandscnetDsp.BLOCK)
        }
        val startedAt = System.nanoTime()
        try {
            inferenceLock.withLock {
                if (multichannel) {
                    // 模型只吃立体声：喂下混，拿回来的是"下混里有多少人声"。
                    engine.analyze(downmix, spectralIn)
                    model.process(spectralIn, spectralOut)
                    computeMaskLocked()
                    maskDsp?.apply(block, maskScratch, vocal)
                } else {
                    engine.analyze(block, spectralIn)
                    model.process(spectralIn, spectralOut)
                    engine.synthesize(spectralOut, vocal, null)
                }
            }
        } catch (error: Throwable) {
            Timber.tag(TAG).e(error, "karaoke inference failed; bypassing")
            engineFailed = true
            active = false
            return false
        }
        val elapsed = System.nanoTime() - startedAt
        inferenceNanos += elapsed
        inferenceBlocks += 1
        // 人声估计相对输入的能量：模型在这段素材上"能不能找到人声"的唯一客观指标。
        // 杜比全景声的 5.1 下混如果落在这里只有 -40 dB 之类，就说明问题在素材而不在链路。
        var inputEnergy = 0.0
        var vocalEnergy = 0.0
        for (index in block.indices) {
            val sample = block[index]
            inputEnergy += sample.toDouble() * sample
            val estimate = vocal[index]
            vocalEnergy += estimate.toDouble() * estimate
        }
        vocalEnergyAccumulator += vocalEnergy
        inputEnergyAccumulator += inputEnergy
        if (inferenceBlocks % 64L == 0L) {
            val averageMs = inferenceNanos / 1e6 / inferenceBlocks
            val budgetMs = BandscnetDsp.BLOCK * 1000.0 / BandscnetDsp.SAMPLE_RATE
            val vocalDb = 10.0 * kotlin.math.log10(
                (vocalEnergyAccumulator / inputEnergyAccumulator.coerceAtLeast(1e-12)).coerceAtLeast(1e-12),
            )
            Timber.tag(TAG).d(
                "karaoke timing: inference=%.1f ms/block (budget %.1f ms), dry=%.0f%%, vocal=%+.1f dB",
                averageMs,
                budgetMs,
                dryFrames * 100.0 / (64.0 * BandscnetDsp.BLOCK),
                vocalDb,
            )
            vocalEnergyAccumulator = 0.0
            inputEnergyAccumulator = 0.0
            inferenceNanos = 0L
            inferenceBlocks = 0L
            dryFrames = 0L
        }
        return true
    }

    /**
     * 多声道 → 立体声下混，只给模型看（模型只认立体声）。
     *
     * 声道顺序按 Android/Dolby 解码器的惯例：FL, FR, FC, LFE, BL, BR, [SL, SR], [TFL, TFR, TBL, TBR]。
     * 权重用 BS.775 那一套（中置 −3 dB、环绕 −6 dB、高度 −9 dB，LFE 不进下混），整体再乘
     * [DOWNMIX_SCALE]，让模型看到的电平接近普通立体声。
     */
    private fun downmixBlockLocked(frames: Int) {
        val channelCount = channels
        for (index in 0 until frames) {
            var left = 0f
            var right = 0f
            val base = index * channelCount
            for (channel in 0 until channelCount) {
                val sample = block[base + channel]
                when (channel) {
                    0 -> left += sample
                    1 -> right += sample
                    2 -> {
                        left += CENTER_WEIGHT * sample
                        right += CENTER_WEIGHT * sample
                    }
                    3 -> Unit // LFE 不参与下混
                    else -> {
                        val weight = if (channel >= 8) HEIGHT_WEIGHT else SURROUND_WEIGHT
                        if (channel % 2 == 0) left += weight * sample else right += weight * sample
                    }
                }
            }
            downmix[index * 2] = left * DOWNMIX_SCALE
            downmix[index * 2 + 1] = right * DOWNMIX_SCALE
        }
    }

    /**
     * 从模型输出的频谱算"每个 bin、每一帧里人声占多少"（0…1）。
     *
     * 张量布局和 [BandscnetDsp] 一致：`index = bin * (FRAMES * 16) + frame * 16 + plane`，
     * plane = group * 4 + channel * 2 + (0 = 实部, 1 = 虚部)；group 0 是人声，group 1…3 是伴奏。
     */
    private fun computeMaskLocked() {
        val stride = BandscnetDsp.FRAMES * MASK_PLANES
        var index = 0
        for (bin in 0 until BandscnetDsp.BINS) {
            for (frame in 0 until BandscnetDsp.FRAMES) {
                val base = bin * stride + frame * MASK_PLANES
                val vocal = magnitudeAt(base) + magnitudeAt(base + 2)
                var accompaniment = 0f
                for (group in 1..3) {
                    accompaniment += magnitudeAt(base + group * 4) + magnitudeAt(base + group * 4 + 2)
                }
                maskScratch[index++] = vocal / (vocal + accompaniment + 1e-6f)
            }
        }
    }

    private fun magnitudeAt(offset: Int): Float {
        val re = spectralOut[offset]
        val im = spectralOut[offset + 1]
        return kotlin.math.sqrt(re * re + im * im)
    }

    /**
     * 把这一块的人声写进 [stemRing] 的**绝对位置**。
     *
     * 模型一块覆盖 `[start - 1536, start + 2560)`：前 1536 帧是重叠相加的历史，正好抵掉模型的
     * 前视延迟，所以写入位置要减 [BandscnetDsp.LATENCY_SAMPLES]，读取时不需要再做偏移。
     */
    private fun writeStemsLocked(start: Long) {
        val first = start - BandscnetDsp.LATENCY_SAMPLES
        val channelCount = channels
        for (index in 0 until BandscnetDsp.BLOCK) {
            val position = first + index
            if (position < 0L || position < stemReadyEnd) continue
            val base = index * channelCount
            for (channel in 0 until channelCount) {
                val slot = ((position * channelCount + channel) and ringMask).toInt()
                stemRing[slot] = vocal[base + channel]
            }
        }
    }

    private fun resetStreamState() {
        flushAtMs = SystemClock.elapsedRealtime()
        outputLogged = false
        lock.withLock {
            generation++
            inWrite = 0L
            inProcessed = 0L
            stemReadyEnd = 0L
            outRead = 0L
            sourceFrames = 0L
            outputFrames = 0L
            engaged = false
            endOfStream = false
            stemArmed = false
            armRequested = false
            gain = 1f
            wetFadeStart = Long.MIN_VALUE
            work.signalAll()
        }
        down?.reset()
        up?.reset()
        maskDsp?.reset()
        eosTail = null
        armMaskIfRequested()
    }

    private companion object {
        const val TAG = "KaraokeProcessor"
        const val CHANNELS = 2

        /** 多声道上限：Atmos 是 7.1.4 的 12 声道，留一点余量给 16 声道的变体。 */
        const val MAX_CHANNELS = 16

        /** 模型输出张量的每个 (bin, frame) 有 4 组 × 4 个平面。 */
        const val MASK_PLANES = 16

        /** 多声道下混权重（BS.775）与整体缩放，只影响喂给模型的立体声。 */
        const val CENTER_WEIGHT = 0.707f
        const val SURROUND_WEIGHT = 0.5f
        const val HEIGHT_WEIGHT = 0.35f
        const val DOWNMIX_SCALE = 0.5f

        const val MIN_RATE = 8_000
        const val MAX_RATE = 192_000
        const val SHORT_TO_FLOAT = 1f / 32768f

        /** 读游标上限由人声轨决定，不再人为落后：见 renderMixLocked 上方的说明。 */

        /** ring 容量（帧）：2^18 ≈ 5.5 s，够吸收一次上游大块突发（暂停恢复/seek 之后）。 */
        const val RING_FRAMES = 1 shl 18

        /** 多声道时的 ring 容量（帧）：2^17 ≈ 2.7 s，12 声道下内存减半。 */
        const val MULTICHANNEL_RING_FRAMES = 1 shl 17

        /** 多声道单次输出上限（帧）：12 声道 × 32768 帧的缓冲对 sink 太大。 */
        const val MULTICHANNEL_OUT_FRAMES = 8_192

        /** 模型跟不上时，允许 sink 靠存量撑多久才退回原声。一块 ≈ 18 ms，留足余量。 */
        const val STARVE_LIMIT_MS = 250L

        /**
         * 积压超过这个量（48 kHz 下 4 秒）就放开快速排空：暂停恢复、seek 之后 ring 里可能堆着
         * 好几秒音频，平滑输出会追不上，需要一次性吐出去。
         */
        const val DRAIN_THRESHOLD_FRAMES = 4L * BandscnetDsp.SAMPLE_RATE

        /** 单次最多输出多少帧：要能一次吃下上游的大块（几十秒缓冲恢复时会出现），否则 ring 会积压。 */
        const val MAX_OUT_FRAMES = 32_768

        /** 强度变化与"重新进入分离"的渐变长度（48 kHz 下 20 ms）。 */
        const val WET_FADE_FRAMES = 960f

        /** 强度一阶渐变的帧数（48 kHz 下 60 ms）：拖动滑块时够平滑，又不会明显跟不上手。 */
        const val GAIN_RAMP_FRAMES = 2_880f

        /** 重采样器尾巴与余量。 */
        const val TAIL_SLACK_FRAMES = 256

        /**
         * 切换遮掩：静音长度与随后的淡入长度（48 kHz 下的帧数）。
         * 只盖住"seek 重解码重放的那一小截"，太长会让开关听起来像一次明显停顿。
         */
        const val MASK_MS = 300L
        val MASK_FRAMES = MASK_MS * BandscnetDsp.SAMPLE_RATE / 1000
        const val ENTRY_FADE_MS = 80L
        val ENTRY_FADE_FRAMES = ENTRY_FADE_MS * BandscnetDsp.SAMPLE_RATE / 1000

        const val EOS_WAIT_MS = 1_500L
        const val STOP_JOIN_MS = 400L
    }
}
