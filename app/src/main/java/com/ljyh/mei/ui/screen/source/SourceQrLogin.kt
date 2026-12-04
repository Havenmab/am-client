package com.ljyh.mei.ui.screen.source

import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.google.gson.JsonObject
import com.ljyh.mei.R
import com.ljyh.mei.source.api.SourceHostEffectHandler
import com.ljyh.mei.source.core.SourceFeatureClient
import com.ljyh.mei.source.script.ScriptMusicProvider
import com.ljyh.mei.source.script.SourceQrChallenge
import com.ljyh.mei.source.script.SourceQrPoll
import com.ljyh.mei.source.script.parseSourceQrChallenge
import com.ljyh.mei.source.script.parseSourceQrPoll
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonRole
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.nayuki.qrcodegen.QrCode
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

// Only one source challenge can be displayed across host windows at a time.
private val activeQrLogin = Mutex()

@Composable
internal fun SourceQrLoginRow(
    provider: ScriptMusicProvider?,
    client: SourceFeatureClient?,
    enabled: Boolean,
    onAuthenticated: () -> Unit,
) = key(provider, client) {
    val scope = rememberCoroutineScope()
    val notifyAuthenticated by rememberUpdatedState(onAuthenticated)
    var job by remember { mutableStateOf<Job?>(null) }
    var visible by remember { mutableStateOf(false) }
    var image by remember { mutableStateOf<Bitmap?>(null) }
    var scanned by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<Int?>(null) }

    fun close() {
        job?.cancel()
        image = null
        visible = false
        error = null
    }

    fun start() {
        if (!enabled || provider == null || client == null || job?.isCompleted == false) return
        if (!activeQrLogin.tryLock()) {
            error = R.string.qq_music_login_qr_failed
            return
        }
        val revision = provider.accountRevision.value
        visible = true
        error = null
        image = null
        scanned = false
        job = scope.launch {
            try {
                val bound = client.bind(provider.id, "source-qr:${UUID.randomUUID()}",
                    SourceHostEffectHandler.Unsupported, expectedProvider = provider, expectedAccountRevision = revision)
                val result = coroutineScope {
                    val attempt = currentCoroutineContext().job
                    val watcher = launch {
                        try {
                            bound.awaitInvalidation()
                        } catch (cancelled: CancellationException) {
                            if (isActive) attempt.cancel(cancelled)
                        }
                    }
                    try {
                        awaitSourceQrLogin(
                            start = {
                                val value = bound.invoke("login", "startQrLogin")
                                parseSourceQrChallenge(value, provider.id, provider.manifest.permissions.network)
                            },
                            show = { url -> image = withContext(Dispatchers.Default) { encodeQr(url) } },
                            poll = { ticket ->
                                parseSourceQrPoll(bound.invoke("login", "pollQrLogin", ticketParameters(ticket), allowSessionChange = true))
                            },
                            onScanned = { scanned = true },
                            cancel = { ticket -> bound.invoke("login", "cancelQrLogin", ticketParameters(ticket)) },
                        )
                    } finally {
                        watcher.cancel()
                    }
                }
                if (result == SourceQrPoll.AUTHENTICATED) notifyAuthenticated() else error = R.string.source_qr_expired
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = R.string.qq_music_login_qr_failed
            } finally {
                image = null
                visible = false
            }
        }.also { it.invokeOnCompletion { activeQrLogin.unlock() } }
    }

    DisposableEffect(Unit) { onDispose { job?.cancel() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { close() }
    GlasmioListRow(title = stringResource(R.string.source_login_qr), systemName = "qrcode",
        enabled = enabled && provider != null && client != null, onClick = ::start)
    if (visible) {
        SourceLoginQrDialog(
            image = image,
            description = stringResource(R.string.source_qr_image),
            caption = when {
                scanned -> stringResource(R.string.qq_music_login_qr_confirm)
                image == null -> stringResource(R.string.source_qr_preparing)
                else -> stringResource(R.string.source_qr_scan, provider?.displayName.orEmpty())
            },
            close = ::close,
        )
    }
    error?.let { message ->
        GlasmioAlertDialog(visible = true, onDismissRequest = ::close, title = stringResource(R.string.source_login_qr),
            message = stringResource(message), buttons = listOf(
                GlasmioAlertButtonSpec(stringResource(R.string.cancel), role = GlasmioAlertButtonRole.Cancel, onClick = ::close),
                GlasmioAlertButtonSpec(stringResource(R.string.retry), onClick = ::start),
            ))
    }
}

internal suspend fun awaitSourceQrLogin(
    start: suspend () -> SourceQrChallenge,
    show: suspend (String) -> Unit,
    poll: suspend (String) -> SourceQrPoll,
    onScanned: () -> Unit,
    cancel: suspend (String) -> Unit,
): SourceQrPoll {
    var challenge: SourceQrChallenge? = null
    var confirmed = false
    try {
        return withTimeoutOrNull(150_000) {
            val current = start()
            challenge = current
            show(current.url)
            repeat(60) {
                delay(2_000)
                when (poll(current.ticket)) {
                    SourceQrPoll.PENDING -> Unit
                    SourceQrPoll.SCANNED -> onScanned()
                    SourceQrPoll.EXPIRED -> return@withTimeoutOrNull SourceQrPoll.EXPIRED
                    SourceQrPoll.AUTHENTICATED -> {
                        confirmed = true
                        return@withTimeoutOrNull SourceQrPoll.AUTHENTICATED
                    }
                }
            }
            SourceQrPoll.EXPIRED
        } ?: SourceQrPoll.EXPIRED
    } finally {
        val abandoned = challenge
        if (abandoned != null && !confirmed) withContext(NonCancellable) {
            try {
                withTimeoutOrNull(3_000) { cancel(abandoned.ticket) }
            } catch (_: Exception) {
                // Its source or account may have gone away. The remote challenge expires independently.
            }
        }
    }
}

private fun ticketParameters(ticket: String) = JsonObject().apply { addProperty("ticket", ticket) }

private fun encodeQr(url: String): Bitmap {
    val qr = QrCode.encodeText(url, QrCode.Ecc.MEDIUM)
    // ISO/IEC 18004 requires four clear modules around the symbol.
    val size = qr.size + 8
    val pixels = IntArray(size * size) { i ->
        if (qr.getModule(i % size - 4, i / size - 4)) Color.BLACK else Color.WHITE
    }
    return Bitmap.createBitmap(pixels, size, size, Bitmap.Config.ARGB_8888).apply { density = Bitmap.DENSITY_NONE }
}
