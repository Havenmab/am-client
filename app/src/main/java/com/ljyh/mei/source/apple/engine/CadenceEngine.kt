package com.ljyh.mei.source.apple.engine

import android.content.Context
import android.system.Os
import android.system.OsConstants
import app.cadence.backend.engine.SecretFiles
import app.cadence.backend.engine.media.EngineDownloader
import app.cadence.backend.engine.media.NativeWrapper
import app.cadence.backend.engine.media.ProcessNetwork
import app.cadence.backend.real.NativeAuth
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber

/**
 * The one place the vendored Cadence engine is started and its native state is read from.
 *
 * The engine drives Apple's own StoreServices/FairPlay libraries through `libcadence-native.so`; it owns
 * a request context, a device identity and a DNS resolver inside the process, so exactly one thread may
 * bring it up and every later call shares that state. [ensureStarted] is therefore idempotent and runs
 * the initialisation on the dedicated thread upstream requires, then joins it.
 *
 * Nothing here logs credentials: the files it reads hold the account's music token and identity, so only
 * presence and length may reach a log line (docs/CODE_STYLE.md §9).
 */
@Singleton
class CadenceEngine @Inject constructor(@ApplicationContext private val context: Context) {
    @Volatile private var started = false

    /** First caller initialises the native wrapper; later callers get the result of that first attempt. */
    fun ensureStarted(): Boolean {
        if (started) return true
        val pageSize = devicePageSizeBytes()
        if (pageSize >= LARGE_PAGE_BYTES) {
            Timber.tag(TAG).w("cadence engine disabled: device page size is %d bytes", pageSize)
            return false
        }
        started = engineStart()
        Timber.tag(TAG).d("cadence engine started=%s", started)
        return started
    }

    /**
     * The native resolver holds the DNS servers of the network seen at start-up, which stop answering as
     * soon as the device changes network; a sign-in that runs on a stale list never reaches Apple.
     */
    fun followNetwork(reason: String) {
        if (!started) return
        runCatching { ProcessNetwork.refresh(context, reason) }
            .onFailure { Timber.tag(TAG).d(it, "native dns refresh failed (%s)", reason) }
    }

    /**
     * A file Apple's libraries wrote into the app's private directory. `MUSIC_TOKEN` is sealed at rest by
     * the vendored `SecretFiles`, every other name is plain; a missing or unreadable file reads as empty.
     */
    fun readNativeText(name: String): String = runCatching {
        val file = File(context.filesDir, name)
        val value = if (name == MUSIC_TOKEN) SecretFiles.read(file) else file.readText()
        value.orEmpty().trim()
    }.getOrDefault("")

    /** Apple mints the account's media-user-token after a successful sign-in; this asks for it again. */
    fun mintMediaUserToken(): String? = runCatching { NativeWrapper.mintMusicToken() }
        .onFailure { Timber.tag(TAG).d(it, "media user token mint failed") }
        .getOrNull()
        ?.takeIf(String::isNotBlank)

    /** Drops the account state the engine caches for this install; the keys stop working afterwards. */
    fun resetAccountState() {
        runCatching { NativeAuth.reset(context.filesDir.absolutePath) }
            .onFailure { Timber.tag(TAG).d(it, "native account reset failed") }
        // The libraries leave the token behind as a file; the credentials store is cleared by the caller.
        runCatching { File(context.filesDir, MUSIC_TOKEN).delete() }
    }

    private fun engineStart(): Boolean = runCatching { EngineDownloader.initNative(context) }
        .onFailure { Timber.tag(TAG).d(it, "cadence engine init failed") }
        .getOrDefault(false)

    private companion object {
        const val TAG = "AppleMusicEngine"
        const val MUSIC_TOKEN = "MUSIC_TOKEN"
    }
}

/** The device's page size, or the classic 4 KB when it cannot be read. */
internal fun devicePageSizeBytes(): Long = runCatching { Os.sysconf(OsConstants._SC_PAGESIZE) }.getOrDefault(4_096L)

/** Apple's prebuilt libraries are 4 KB aligned, so a 16 KB page device cannot load them. */
internal const val LARGE_PAGE_BYTES = 16_384L
