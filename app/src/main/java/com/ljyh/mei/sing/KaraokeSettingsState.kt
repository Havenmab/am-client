package com.ljyh.mei.sing

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import com.ljyh.mei.utils.dataStore
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import timber.log.Timber

/** 唱歌开关（默认关闭）。 */
internal val KaraokeEnabledKey = booleanPreferencesKey("karaoke.enabled")

/** 人声保留比例 0…1：1 = 原声，0 = 只剩伴奏（由播放器的唱歌按钮写入）。 */
internal val KaraokeLevelKey = floatPreferencesKey("karaoke.level")

/** 模型文件名：放在应用私有目录 karaoke/ 下，由用户自行导入。 */
internal const val KARAOKE_MODEL_FILE = "karaoke/band_scnet.onnx"

/**
 * 把 DataStore 里的唱歌设置镜像成一份只读快照，供音频线程无锁读取。
 *
 * 处理器跑在播放线程上，不能在那里挂起读 DataStore，所以这里用 [AtomicReference] 复制最近一次取值。
 * 开关与强度都只是处理器内部的运行时状态：输出格式**不随开关变化**（模型采样率的差异由
 * PolyphaseResampler 在处理器内部消化），音频管线不需要重新协商，因此 [changes] 只用于界面与日志，
 * 不再触发 sink 重建。
 */
internal class KaraokeSettingsState(
    context: Context,
    scope: CoroutineScope,
) {
    private val current = AtomicReference(KaraokeSettings())
    private val mutableChanges = MutableStateFlow(KaraokeSettings())

    /** 每次设置变化都会发一条（处理器自己按块读 [snapshot]，这里给界面和日志用）。 */
    val changes: StateFlow<KaraokeSettings> = mutableChanges.asStateFlow()
    private val observation: Job = scope.launch {
        context.dataStore.data.collectLatest { preferences ->
            val settings = KaraokeSettings(
                enabled = preferences[KaraokeEnabledKey] ?: false,
                level = (preferences[KaraokeLevelKey] ?: KaraokeSettings.DEFAULT_LEVEL)
                    .coerceIn(0f, 1f),
            )
            current.set(settings)
            mutableChanges.value = settings
            // 同步给音频线程的实时快照（处理器读的是它）。
            KaraokeRuntimeState.publish(settings)
        }
    }

    fun snapshot(): KaraokeSettings = current.get()

    fun release() {
        observation.cancel()
    }
}

/**
 * 音频线程用的实时快照。
 *
 * 界面拖动滑块时**逐帧**写这里，不等 DataStore：一次 DataStore 写入要落盘、再经 Flow 回到快照，
 * 拖动时会有几百毫秒的滞后，听感就是"松手才生效"。开关跳变（强度越过 1.0）时回调播放端，
 * 用来 flush 掉已经排队进 AudioTrack 的旧音频——那是这颗机器上"开关慢"的真正原因（硬件缓冲
 * 176400 帧 ≈ 4 秒，现在压到 76800 帧 ≈ 1.6 秒，仍有下限）。
 */
internal object KaraokeRuntimeState {
    private val current = AtomicReference(KaraokeSettings())

    private val mutableEnabled = MutableStateFlow(false)

    /** 供界面观察的开关状态（拖动强度的逐帧更新不会触发重组，只有开关跳变才发）。 */
    val enabled: StateFlow<Boolean> = mutableEnabled.asStateFlow()

    /** 开关跳变回调：参数是新的 enabled。播放端在这里做一次输出重建来冲掉缓冲。 */
    @Volatile
    var onEnabledTransition: ((Boolean) -> Unit)? = null

    fun snapshot(): KaraokeSettings = current.get()

    /** DataStore 侧的权威值（启动、异步落盘后同步过来）。不触发跳变回调时也要对齐开关。 */
    fun publish(settings: KaraokeSettings) = apply(settings)

    /** 为节流日志记住上一个已打印的强度。 */
    private var previewLogged = 1f

    /** 界面拖动中的预览强度：只更新实时快照，不落盘。 */
    fun previewLevel(level: Float) {
        val bounded = level.coerceIn(0f, 1f)
        // 留一点滞回：拖到顶时手指抖动会让开关在 1.0 附近反复跳变，每次都 flush 就是一顿一顿的。
        apply(KaraokeSettings(enabled = bounded < 0.999f, level = bounded))
        // 这条链路是"界面线程 → 原子引用 → 音频线程"，中间没有 await；打一条节流日志便于真机核对。
        if (kotlin.math.abs(bounded - previewLogged) >= 0.05f) {
            previewLogged = bounded
            Timber.tag("KaraokeRuntime").d("level preview %.2f", bounded)
        }
    }

    private fun apply(settings: KaraokeSettings) {
        val previous = current.getAndSet(settings)
        // StateFlow 只在值真正变化时发：拖动强度时不会反复通知界面。
        mutableEnabled.value = settings.enabled
        if (previous.enabled != settings.enabled) {
            onEnabledTransition?.invoke(settings.enabled)
        }
    }
}
