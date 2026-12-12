package com.ljyh.mei.ui.screen.setting

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.sing.KARAOKE_MODEL_FILE
import com.ljyh.mei.sing.KaraokeEnabledKey
import com.ljyh.mei.sing.KaraokeLevelKey
import com.ljyh.mei.ui.component.MeiloXSwitch
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.ui.GlasmioSlider
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 唱歌（人声分离）设置。
 *
 * 模型不随应用分发：用户自己把 Band-SCNet 的 ONNX 文件导入到应用私有目录，之后处理器从这里读取。
 * 这一页只做「开关 / 强度 / 模型管理」三件事；模型能否真正加载由处理器在起播时判断，这里只显示文件状态。
 */
@Composable
fun KaraokeSettingsScreen() {
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (enabled, onEnabledChange) = rememberPreference(KaraokeEnabledKey, false)
    val (level, onLevelChange) = rememberPreference(KaraokeLevelKey, 1f)
    val modelFile = remember(context) { File(context.filesDir, KARAOKE_MODEL_FILE) }
    var modelBytes by remember(modelFile) { mutableLongStateOf(if (modelFile.isFile) modelFile.length() else 0L) }

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = importModel(context, uri, modelFile)
            modelBytes = if (modelFile.isFile) modelFile.length() else 0L
            val message = result.fold(
                onSuccess = { context.getString(R.string.karaoke_import_done) },
                onFailure = { error -> error.message ?: context.getString(R.string.karaoke_import_failed) },
            )
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }

    MeiloXPinnedListPage(
        title = stringResource(R.string.settings_karaoke),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            SettingsGroup(stringResource(R.string.karaoke_group_playback)) {
                SettingsCard(Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.karaoke_enable))
                            Text(
                                text = stringResource(R.string.karaoke_enable_detail),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        MeiloXSwitch(enabled, onEnabledChange)
                    }
                }
                SettingsCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(stringResource(R.string.karaoke_level))
                        Text(
                            text = stringResource(R.string.karaoke_level_value, (level * 100).toInt()),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        GlasmioSlider(
                            level,
                            { onLevelChange(it.coerceIn(0f, 1f)) },
                            modifier = Modifier.fillMaxWidth(),
                            valueRange = 0f..1f,
                            onValueChangeFinished = {},
                        )
                    }
                }
            }
        }
        item {
            SettingsGroup(stringResource(R.string.karaoke_group_model)) {
                SettingsCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        Text(stringResource(R.string.karaoke_model_status, formatMegabytes(modelBytes)))
                        Text(
                            text = stringResource(R.string.karaoke_model_hint),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                SettingsCard(
                    Modifier.fillMaxWidth(),
                    onClick = { importer.launch(arrayOf("*/*")) },
                ) {
                    Text(
                        text = stringResource(R.string.karaoke_import),
                        modifier = Modifier.padding(14.dp),
                    )
                }
                if (modelBytes > 0L) {
                    SettingsCard(
                        Modifier.fillMaxWidth(),
                        onClick = {
                            modelFile.delete()
                            modelBytes = 0L
                        },
                    ) {
                        Text(
                            text = stringResource(R.string.karaoke_remove_model),
                            modifier = Modifier.padding(14.dp),
                        )
                    }
                }
            }
        }
        item {
            Text(
                text = stringResource(R.string.karaoke_note),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

private fun formatMegabytes(bytes: Long): String =
    if (bytes <= 0L) "-" else String.format(Locale.ROOT, "%.1f", bytes / (1024.0 * 1024.0))

/**
 * 把选中的文件复制成处理器读取的那一份。先写 .part 再改名：中途失败不会留下半截的模型文件，
 * 否则下一次启动会拿它去建 session。
 */
private suspend fun importModel(context: Context, uri: Uri, target: File): Result<Unit> =
    withContext(Dispatchers.IO) {
        runCatching {
            target.parentFile?.mkdirs()
            val partial = File(target.absolutePath + ".part")
            partial.delete()
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                partial.outputStream().use { output -> input.copyTo(output) }
            } ?: error(context.getString(R.string.karaoke_import_failed))
            check(copied > MIN_MODEL_BYTES) { context.getString(R.string.karaoke_import_too_small) }
            check(partial.renameTo(target)) { context.getString(R.string.karaoke_import_failed) }
        }
    }

/** 模型是几十 MB 的 ONNX 图，小于这个量级的一定不是。 */
private const val MIN_MODEL_BYTES = 1L * 1024 * 1024
