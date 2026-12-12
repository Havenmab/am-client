package com.ljyh.mei.sing

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.floatPreferencesKey
import com.ljyh.mei.utils.dataStore
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/** 唱歌开关（默认关闭）。 */
internal val KaraokeEnabledKey = booleanPreferencesKey("karaoke.enabled")

/** 人声保留比例 0…1：1 = 原声，0 = 只剩伴奏（由播放器的唱歌按钮写入）。 */
internal val KaraokeLevelKey = floatPreferencesKey("karaoke.level")

/** 模型文件名：放在应用私有目录 karaoke/ 下，由用户自行导入。 */
internal const val KARAOKE_MODEL_FILE = "karaoke/band_scnet.onnx"

/**
 * 把 DataStore 里的唱歌设置镜像成一份只读快照，供音频线程无锁读取。
 *
 * 处理器运行在播放线程上，不能在那里挂起读 DataStore，所以这里用 [AtomicReference]
 * 复制最近一次取值；改动要等下一次 configure/flush 才生效（切歌、seek 就会触发）。
 */
internal class KaraokeSettingsState(
    context: Context,
    scope: CoroutineScope,
) {
    private val current = AtomicReference(KaraokeSettings())
    private val observation: Job = scope.launch {
        context.dataStore.data.collectLatest { preferences ->
            current.set(
                KaraokeSettings(
                    enabled = preferences[KaraokeEnabledKey] ?: false,
                    level = (preferences[KaraokeLevelKey] ?: KaraokeSettings.DEFAULT_LEVEL)
                        .coerceIn(0f, 1f),
                ),
            )
        }
    }

    fun snapshot(): KaraokeSettings = current.get()

    fun release() {
        observation.cancel()
    }
}
