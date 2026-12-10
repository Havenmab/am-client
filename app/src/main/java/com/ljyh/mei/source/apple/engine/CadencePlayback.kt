package com.ljyh.mei.source.apple.engine

import android.content.Context
import android.net.Uri
import app.cadence.backend.engine.media.Album
import app.cadence.backend.engine.media.AppSettings
import app.cadence.backend.engine.media.HlsDownloader
import app.cadence.backend.engine.media.HlsVariants
import app.cadence.backend.engine.media.KdResolver
import app.cadence.backend.engine.media.KeyPlan
import app.cadence.backend.engine.media.NativeDrm
import app.cadence.backend.engine.media.Track
import app.cadence.backend.engine.media.WrapperKeyClient
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.apple.web.AppleMusicHttp
import com.google.gson.JsonObject
import com.ljyh.mei.source.apple.web.child
import com.ljyh.mei.source.apple.web.children
import com.ljyh.mei.source.apple.web.integerNumber
import com.ljyh.mei.source.apple.web.text
import com.ljyh.mei.source.apple.web.wholeNumber
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Full-track playback through the vendored Cadence engine: resolve the track's encrypted HLS rendition,
 * download it, exchange the FairPlay key, decrypt every sample and land one playable `.m4a`.
 *
 * The decrypt itself never happens in this app: `libcadence_android_drm.so` rewrites the container and
 * hands each protected range to Apple's own `Nfc…` entry point through `libcadence-native.so`, which is
 * the only way the content key is usable (docs/cadence-engine-integration.md §3).
 *
 * This runs off the playback start path by design: it downloads a whole track, so the host calls it from
 * `PreparedPlaybackCapability.preparePlayback`, never from `PlaybackCapability.resolve`.
 */
@Singleton
class CadencePlayback @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: CadenceEngine,
    private val http: AppleMusicHttp,
) {
    /** The landed file and what it turned out to be, for the host's `AudioResource`. */
    data class Prepared(val path: String, val quality: String, val codec: String) {
        val uri: String get() = Uri.fromFile(File(path)).toString()
    }

    suspend fun prepare(trackId: String, quality: String, onProgress: (Float) -> Unit): Prepared =
        withContext(Dispatchers.IO) {
            val landed = outputFile(trackId, quality)
            if (!engine.ensureStarted()) {
                throw SourceException(SourceErrorCode.UNAVAILABLE, "The Apple Music engine did not start")
            }
            val attributes = AppleCatalog.attributes(http, trackId)
            val hlsUrl = AppleCatalog.enhancedHls(attributes)
            if (hlsUrl == null) {
                // A track Apple serves as lossy stereo only has no encrypted master; its plain AAC
                // rendition is downloaded and played as it is.
                return@withContext prepareLossy(trackId, quality, attributes, landed, onProgress)
            }
            val track = AppleCatalog.track(attributes, trackId, hlsUrl)
            // The rendition is chosen from the master by the quality that was asked for, so the landed
            // file is named for what it really is and not for the request.
            val plan = WrapperKeyClient.resolve(track, AppleCatalog.policy(quality))
            val actual = AppleCatalog.actual(plan)
            // A previous preparation of the same track and quality is already playable — but only when it
            // finished: a decrypt interrupted by a crash leaves a truncated file that plays for a moment
            // and ends, which the player reads as "the track is over" and skips (2026-12-10).
            if (isComplete(landed)) {
                onProgress(1f)
                Timber.tag(TAG).d("reusing landed %s (%d bytes)", landed.name, landed.length())
                return@withContext Prepared(landed.absolutePath, actual, plan.codec)
            }
            forgetLanded(landed)
            Timber.tag(TAG).d(
                "resolved %s -> %s (%s %dbit %dHz) asked for %s",
                trackId, plan.kind, plan.codec, plan.bitDepth, plan.sampleRate, quality,
            )
            onProgress(PROGRESS_PLANNED)
            val album = Album(id = trackId, title = track.title, artist = track.artist, artworkUrl = null)
            val settings = AppSettings(saveTreeUri = null, namingTemplate = AppSettings.DEFAULT_TEMPLATE)
            // The downloader stages the encrypted package in the cache and records the per-segment key plan;
            // naming and tagging are not used here, because the host only needs a playable file.
            val staged = HlsDownloader(context).download(
                track = track,
                album = album,
                settings = settings,
                sourceUrl = plan.mediaUrl,
                onState = { onProgress(PROGRESS_PLANNED + it.progress * (PROGRESS_DOWNLOADED - PROGRESS_PLANNED)) },
                knownPlaylist = plan.mediaPlaylist,
            )
            val packageFile = Uri.parse(staged).path?.let(::File)
                ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE, "The download produced no package")
            try {
                onProgress(PROGRESS_DOWNLOADED)
                val keyPlan = KeyPlan.load(context, trackId)
                    ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE, "The download wrote no key plan")
                val kds = KdResolver.resolveWithTimeout(keyPlan, KEY_TIMEOUT_MS)
                onProgress(PROGRESS_KEYS)
                landed.parentFile?.mkdirs()
                val rc = NativeDrm.decryptFileWithKdPlanMeta(
                    kds,
                    packageFile.absolutePath,
                    landed.absolutePath,
                    "{}",
                    null,
                    null,
                    1,
                )
                if (rc != 0 || !landed.isFile || landed.length() == 0L) {
                    landed.delete()
                    throw SourceException(SourceErrorCode.UNAVAILABLE, "Decryption failed ($rc)")
                }
                onProgress(1f)
                Timber.tag(TAG).d("landed %s (%d bytes, %s)", landed.name, landed.length(), plan.codec)
                markComplete(landed)
                Prepared(landed.absolutePath, actual, plan.codec)
            } catch (cancelled: CancellationException) {
                landed.delete()
                throw cancelled
            } catch (failed: Exception) {
                landed.delete()
                throw failed
            } finally {
                packageFile.delete()
                // The plan file only describes this download; a stale one would be picked up next time.
                File(context.filesDir, "keyplans/${sanitize(trackId)}.json").delete()
            }
        }

    private suspend fun prepareLossy(
        trackId: String,
        quality: String,
        attributes: JsonObject,
        landed: File,
        onProgress: (Float) -> Unit,
    ): Prepared {
        val url = AppleCatalog.lossyUrl(attributes)
            ?: throw SourceException(SourceErrorCode.UNAVAILABLE, "Track has no encrypted HLS asset and no lossy asset")
        // The lossy asset Apple publishes for an AAC-only track is iTunes-DRM protected ("sinf"/"itun").
        // This engine decrypts FairPlay Streaming, not that, so handing the file to the player ends the
        // track after a few milliseconds and the host answers by skipping — repeatedly (2026-12-10).
        // The protection box sits in the file's head, so one small range request settles it.
        if (isItunesProtected(url)) {
            forgetLanded(landed)
            Timber.tag(TAG).w(
                "track %s is iTunes-DRM protected AAC; this engine cannot decrypt it", trackId,
            )
            throw SourceException(
                SourceErrorCode.UNSUPPORTED, "Track is iTunes-DRM protected AAC and cannot be decrypted",
            )
        }
        if (isComplete(landed)) {
            onProgress(1f)
            Timber.tag(TAG).d("reusing landed %s (%d bytes)", landed.name, landed.length())
            return Prepared(landed.absolutePath, LOSSY_QUALITY, "aac")
        }
        forgetLanded(landed)
        Timber.tag(TAG).d("resolved %s -> lossy AAC (asked for %s)", trackId, quality)
        val partial = File(landed.absolutePath + ".part")
        partial.delete()
        try {
            val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                requestMethod = "GET"
                setRequestProperty("User-Agent", BROWSER_USER_AGENT)
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
            }
            if (connection.responseCode !in 200..299) {
                throw SourceException(SourceErrorCode.UNAVAILABLE, "The lossy asset answered ${connection.responseCode}")
            }
            val total = connection.contentLengthLong
            connection.inputStream.use { input ->
                partial.outputStream().use { output ->
                    val buffer = ByteArray(DOWNLOAD_BUFFER_BYTES)
                    var copied = 0L
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read < 0) break
                        output.write(buffer, 0, read)
                        copied += read
                        if (total > 0L) onProgress((copied.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
            if (!partial.renameTo(landed)) {
                partial.copyTo(landed, overwrite = true)
                partial.delete()
            }
        } catch (cancelled: CancellationException) {
            partial.delete()
            throw cancelled
        } catch (failed: Exception) {
            partial.delete()
            throw failed
        }
        onProgress(1f)
        Timber.tag(TAG).d("landed %s (%d bytes, aac)", landed.name, landed.length())
        markComplete(landed)
        return Prepared(landed.absolutePath, LOSSY_QUALITY, "aac")
    }

    /**
     * Whether the asset behind [url] carries iTunes DRM: the head of an `.m4p` holds `sinf` with an
     * `itun` scheme, while a clear AAC file has no `sinf` at all.
     */
    private fun isItunesProtected(url: String): Boolean = try {
        val connection = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", BROWSER_USER_AGENT)
            setRequestProperty("Range", "bytes=0-" + (PROTECTION_PROBE_BYTES - 1))
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = READ_TIMEOUT_MS
        }
        val head = ByteArray(PROTECTION_PROBE_BYTES)
        // readNBytes is API 33; minSdk is 31, so the head is read by hand.
        val count = connection.inputStream.use { stream ->
            var filled = 0
            while (filled < head.size) {
                val read = stream.read(head, filled, head.size - filled)
                if (read < 0) break
                filled += read
            }
            filled
        }
        connection.disconnect()
        val text = String(head, 0, count, Charsets.ISO_8859_1)
        text.contains("sinf") && text.contains("itun")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        // An unreadable head is not proof of protection; the download itself still gets its chance.
        false
    }


    /**
     * Whether [landed] was written to the end. The marker records the length the finished file had, so an
     * interrupted write (or a file left by an older build) is never mistaken for a playable track: playing a
     * truncated file ends after a few milliseconds, and the player answers that by skipping to the next song.
     */
    private fun isComplete(landed: File): Boolean {
        if (!landed.isFile || landed.length() <= 0L) return false
        val marker = File(landed.absolutePath + COMPLETE_MARKER)
        val recorded = runCatching { marker.readText().trim().toLong() }.getOrNull() ?: return false
        return recorded == landed.length()
    }

    private fun markComplete(landed: File) {
        runCatching {
            File(landed.absolutePath + COMPLETE_MARKER).writeText(landed.length().toString())
        }
    }

    private fun forgetLanded(landed: File) {
        if (!landed.isFile) return
        Timber.tag(TAG).d("dropping unusable landed %s (%d bytes)", landed.name, landed.length())
        landed.delete()
        File(landed.absolutePath + COMPLETE_MARKER).delete()
    }

    /** Only files this class landed in its own directory are valid playback resources (§7.2). */
    fun owns(path: String): Boolean {
        val file = File(path)
        return file.isFile && file.parentFile?.absolutePath == outputDir().absolutePath
    }

    private fun outputFile(trackId: String, quality: String): File =
        File(outputDir(), "${sanitize(trackId)}_${sanitize(quality)}.m4a")

    private fun outputDir(): File = File(context.cacheDir, PLAYBACK_DIR).apply { mkdirs() }

    private fun sanitize(value: String): String = value.replace(Regex("[^A-Za-z0-9._-]"), "_")

    private companion object {
        const val TAG = "AppleMusicEngine"
        const val PLAYBACK_DIR = "apple-playback"
        const val KEY_TIMEOUT_MS = 45_000L
        const val LOSSY_QUALITY = "high:256"
        const val BROWSER_USER_AGENT =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15"
        const val CONNECT_TIMEOUT_MS = 15_000
        const val READ_TIMEOUT_MS = 60_000
        const val DOWNLOAD_BUFFER_BYTES = 64 * 1024
        const val PROGRESS_PLANNED = 0.02f
        const val PROGRESS_DOWNLOADED = 0.75f
        const val PROGRESS_KEYS = 0.8f

        /** Suffix of the marker holding the length a finished landed file had. */
        const val COMPLETE_MARKER = ".ok"

        /** The head read to tell an iTunes-DRM m4p from a clear AAC file. */
        const val PROTECTION_PROBE_BYTES = 64 * 1024
    }
}
