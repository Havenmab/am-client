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
            // A previous preparation of the same track and quality is already playable.
            if (landed.isFile && landed.length() > 0L) {
                onProgress(1f)
                return@withContext Prepared(landed.absolutePath, quality, AppleCatalog.codec(quality))
            }
            if (!engine.ensureStarted()) {
                throw SourceException(SourceErrorCode.UNAVAILABLE, "The Apple Music engine did not start")
            }
            val attributes = AppleCatalog.attributes(http, trackId)
            val hlsUrl = AppleCatalog.enhancedHls(attributes)
                ?: throw SourceException(SourceErrorCode.UNAVAILABLE, "Track has no encrypted HLS asset")
            val track = AppleCatalog.track(attributes, trackId, hlsUrl)
            // The master lists the AAC variant before the lossless one, so the rendition is chosen
            // explicitly instead of letting the downloader take the first variant it sees.
            val plan = WrapperKeyClient.resolve(
                track,
                codec = AppleCatalog.codec(quality),
                atmos = AppleCatalog.atmos(quality),
            )
            Timber.tag(TAG).d(
                "resolved %s -> %s (%s %dbit %dHz) for %s",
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
                Prepared(landed.absolutePath, quality, plan.codec)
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
        const val SONG_PATH = "/v1/catalog/%s/songs/%s"
        const val LOSSELESS = "lossless"
        const val HIRES = "hires"
        const val DOLBY = "dolby"
        const val CODEC_ALAC = "alac"
        const val CODEC_AAC = "aac"
        const val KEY_TIMEOUT_MS = 45_000L
        const val PROGRESS_PLANNED = 0.02f
        const val PROGRESS_DOWNLOADED = 0.75f
        const val PROGRESS_KEYS = 0.8f
    }
}
