package com.ljyh.mei.source.apple.engine

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import app.cadence.backend.engine.media.Http
import app.cadence.backend.engine.media.WrapperKeyClient
import app.cadence.backend.engine.stream.ClearStreamReader
import app.cadence.backend.engine.stream.HlsMedia
import app.cadence.backend.engine.stream.HlsMediaParser
import app.cadence.backend.engine.stream.StreamCache
import app.cadence.backend.engine.stream.StreamPlayback
import app.cadence.backend.engine.stream.StreamResolver
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.apple.web.AppleMusicHttp
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.runBlocking
import timber.log.Timber

/**
 * Full-track playback straight from the CDN: each HLS segment is fetched and decrypted as it is first
 * read, so playback starts after the first segment instead of after the whole track.
 *
 * The player is handed a [SCHEME] URI for one track and reads it through [AppleStreamDataSource], which
 * serves the clear fragmented MP4 the engine's stream cache assembles
 * (`[clear init][sidx][segment…]`). Nothing is downloaded ahead of the read position except the window
 * the cache keeps; a seek into an unread part blocks that read until the segment lands.
 */
@Singleton
class AppleStreaming @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: CadenceEngine,
    private val http: AppleMusicHttp,
) {
    /** Whether [uri] is a streaming resource this class produced. */
    fun isStreaming(uri: String): Boolean = trackIdOf(uri) != null

    /** Confirms the track has an encrypted master before the player is pointed at it. */
    suspend fun prepare(trackId: String, quality: String): String {
        if (!engine.ensureStarted()) {
            throw SourceException(SourceErrorCode.UNAVAILABLE, "The Apple Music engine did not start")
        }
        val attributes = AppleCatalog.attributes(http, trackId)
        val hls = AppleCatalog.enhancedHls(attributes)
            ?: throw SourceException(SourceErrorCode.UNAVAILABLE, "Track has no encrypted HLS asset")
        // Every track's first segment is protected by one shared prefetch key; fetching it in the
        // background here keeps the first read from waiting on a licence round trip.
        StreamPlayback.warmUp(context)
        Timber.tag(TAG).d("streaming %s at %s (%d chars of master URL)", trackId, quality, hls.length)
        return uriFor(trackId, quality)
    }

    /** A factory whose data source serves streaming URIs and hands every other URI to [standard]. */
    fun route(standard: DataSource.Factory): DataSource.Factory = DataSource.Factory {
        SchemeRoutingDataSource(streamDataSource(), standard.createDataSource())
    }

    fun streamDataSource(): DataSource =
        AppleStreamDataSource(StreamPlayback.cache(context)) { quality ->
            AppleStreamResolver(context, http, quality)
        }

    companion object {
        private const val TAG = "AppleMusicEngine"
        const val SCHEME = "mei-apple-stream"
        private const val PREFIX = "$SCHEME://track/"
        private const val QUALITY_PARAM = "q"

        fun uriFor(trackId: String, quality: String): String =
            "$PREFIX$trackId?$QUALITY_PARAM=$quality"

        fun trackIdOf(uri: String): String? {
            if (!uri.startsWith(PREFIX)) return null
            return Uri.parse(uri).lastPathSegment?.takeIf(String::isNotBlank)
        }

        private fun qualityOf(uri: String): String =
            Uri.parse(uri).getQueryParameter(QUALITY_PARAM).orEmpty().ifBlank { "exhigh" }
    }
}

/** The audio route the app is playing into, as far as it constrains what may be decoded. */
internal object AudioRoute {
    /** Whether the active output is a Bluetooth link, which advertises 44.1 kHz/16-bit PCM only. */
    fun isBluetooth(context: Context): Boolean = runCatching {
        val manager = context.getSystemService(AudioManager::class.java) ?: return false
        manager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
            device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_BLE_SPEAKER
        }
    }.getOrDefault(false)
}

/**
 * Resolves a track for the stream cache at one quality: the rendition from the master, then its media
 * playlist. The cache keys its streams by [variant], so the same track streamed at two qualities does
 * not mix.
 */
internal class AppleStreamResolver(
    private val context: Context,
    private val http: AppleMusicHttp,
    private val quality: String,
) : StreamResolver {
    override val variant: String get() = quality

    override fun media(trackId: String): HlsMedia = runBlocking {
        val attributes = AppleCatalog.attributes(http, trackId)
        val hls = AppleCatalog.enhancedHls(attributes)
            ?: throw IOException("Track $trackId has no encrypted master")
        // A Bluetooth link advertises 44.1 kHz/16-bit only; asking for the 48 kHz 24-bit master makes the
        // mixer resample on a path where this device's audio HAL has wedged, so the rendition follows the
        // route instead (docs/cadence-engine-integration.md §8.1).
        val plan = WrapperKeyClient.resolve(
            AppleCatalog.track(attributes, trackId, hls),
            codec = AppleCatalog.codec(quality),
            atmos = AppleCatalog.atmos(quality),
        )
        val playlist = plan.mediaPlaylist.ifBlank { Http.text(plan.mediaUrl) }
        HlsMediaParser.parse(playlist, plan.mediaUrl).copy(
            declaredBitDepth = plan.bitDepth,
            declaredSampleRate = plan.sampleRate,
            declaredSpatial = plan.kind == "spatial" || plan.kind == "atmos",
        )
    }
}

/**
 * Reads one track as a single clear fragmented MP4 out of the engine's stream cache. Opening a track
 * that is not open yet resolves it; reading into a part that has not been fetched blocks the loader
 * thread until that segment is decrypted and stored (the player reads on its own thread, so this is
 * where streaming gets its back-pressure).
 */
/** Runs a blocking segment read so it can be bounded; one thread per open data source is plenty. */
private val READ_EXECUTOR = java.util.concurrent.Executors.newCachedThreadPool { runnable ->
    Thread(runnable, "apple-stream-read").apply { isDaemon = true }
}
private const val READ_TIMEOUT_SECONDS = 20L

@OptIn(UnstableApi::class)
internal class AppleStreamDataSource(
    private val cache: StreamCache,
    private val resolverFor: (String) -> StreamResolver,
) : BaseDataSource(/* isNetwork = */ true) {
    private var uri: Uri? = null
    private var reader: ClearStreamReader? = null
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val text = dataSpec.uri.toString()
        val trackId = AppleStreaming.trackIdOf(text)
            ?: throw IOException("Not a streaming URI: $text")
        val quality = dataSpec.uri.getQueryParameter("q").orEmpty().ifBlank { "exhigh" }
        val stream = cache.stream(trackId, using = resolverFor(quality))
        val total = stream.layout.totalSize
        if (dataSpec.position > total) {
            throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        }
        val available = total - dataSpec.position
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
            available
        } else {
            minOf(dataSpec.length, available)
        }
        reader = ClearStreamReader(stream, dataSpec.position)
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val reader = reader ?: return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        // A read that needs an unseen segment fetches and decrypts it right here. When that work wedges
        // (a licence exchange that never answers, a segment that never arrives) the loader thread would
        // block forever and the player only reports "stuck", so the read itself is bounded and fails.
        val task = READ_EXECUTOR.submit(Callable { reader.read(buffer, offset, want) })
        val count = try {
            task.get(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        } catch (timeout: TimeoutException) {
            task.cancel(true)
            throw IOException("Segment read timed out after ${READ_TIMEOUT_SECONDS}s")
        } catch (failed: ExecutionException) {
            throw (failed.cause as? IOException) ?: IOException("Segment read failed", failed.cause)
        }
        if (count < 0) return C.RESULT_END_OF_INPUT
        remaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        reader?.close()
        reader = null
        if (opened) {
            opened = false
            transferEnded()
        }
    }
}

/** Picks the streaming source for [AppleStreaming.SCHEME] URIs and the ordinary one for everything else. */
@OptIn(UnstableApi::class)
internal class SchemeRoutingDataSource(
    private val streaming: DataSource,
    private val standard: DataSource,
) : DataSource {
    private var active: DataSource? = null

    override fun open(dataSpec: DataSpec): Long {
        val target = if (AppleStreaming.trackIdOf(dataSpec.uri.toString()) != null) streaming else standard
        active = target
        return target.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        active?.read(buffer, offset, length) ?: C.RESULT_END_OF_INPUT

    override fun getUri(): Uri? = active?.uri

    override fun close() {
        active?.close()
        active = null
    }

    override fun addTransferListener(transferListener: TransferListener) {
        streaming.addTransferListener(transferListener)
        standard.addTransferListener(transferListener)
    }
}
