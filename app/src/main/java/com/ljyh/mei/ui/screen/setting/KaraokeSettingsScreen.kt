package com.ljyh.mei.ui.screen.setting

import android.content.Context
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.sing.KARAOKE_MODEL_FILE
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import java.io.File
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 唱歌的模型管理。
 *
 * 开关与档位都在播放器里（歌词页那颗唱歌按钮），这一页只管「导入/移除分离模型」：模型不打包进 APK，
 * 用户自己选一个 Band-SCNet 的 ONNX 文件，复制到应用私有目录后由音频处理器在起播时加载。
 */
@Composable
fun KaraokeSettingsScreen() {
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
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
        title = stringResource(R.string.karaoke_group_model),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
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
