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
/** Runs a blocking engine call so it can be bounded; one thread per open data source is plenty. */
private val READ_EXECUTOR = java.util.concurrent.Executors.newCachedThreadPool { runnable ->
    Thread(runnable, "apple-stream-read").apply { isDaemon = true }
}
private const val READ_TIMEOUT_SECONDS = 20L

/** Opening resolves the playlist, fetches the init segment and warms the keys, so it needs a bound too. */
private const val OPEN_TIMEOUT_SECONDS = 30L

/** The first reads are where a stall shows up, so they are logged; later ones would only be noise. */
private const val LOGGED_READS = 8

private const val STREAM_TAG = "AppleMusicEngine"

@OptIn(UnstableApi::class)
internal class AppleStreamDataSource(
    private val cache: StreamCache,
    private val resolverFor: (String) -> StreamResolver,
) : BaseDataSource(/* isNetwork = */ true) {
    private var uri: Uri? = null
    private var reader: ClearStreamReader? = null
    private var remaining = 0L
    private var opened = false
    private var trackId = ""
    private var position = 0L
    private var reads = 0

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val text = dataSpec.uri.toString()
        val id = AppleStreaming.trackIdOf(text)
            ?: throw IOException("Not a streaming URI: $text")
        val quality = dataSpec.uri.getQueryParameter("q").orEmpty().ifBlank { "exhigh" }
        val started = System.currentTimeMillis()
        // Without a bound and a log line here, a stall in the engine is invisible: the loader thread waits
        // and the player only ever reports buffered=0.
        val stream = try {
            bounded(OPEN_TIMEOUT_SECONDS, "open") { cache.stream(id, using = resolverFor(quality)) }
        } catch (failed: IOException) {
            Timber.tag(STREAM_TAG).w(failed, "stream open failed track=%s quality=%s", id, quality)
            throw failed
        }
        val total = stream.layout.totalSize
        if (total <= 0L) throw IOException("Stream layout of $id is empty")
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
        trackId = id
        position = dataSpec.position
        reads = 0
        opened = true
        transferStarted(dataSpec)
        Timber.tag(STREAM_TAG).d(
            "stream open track=%s quality=%s position=%d length=%d total=%d segments=%d cached=%d in %dms",
            id, quality, dataSpec.position, dataSpec.length, total, stream.segmentCount,
            stream.cachedSegments(), System.currentTimeMillis() - started,
        )
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val reader = reader ?: return C.RESULT_END_OF_INPUT
        val want = minOf(length.toLong(), remaining).toInt()
        val started = System.currentTimeMillis()
        // A read that needs an unseen segment fetches and decrypts it right here. When that work wedges
        // (a licence exchange that never answers, a segment that never arrives) the loader thread would
        // block forever and the player only reports "stuck", so the read itself is bounded and fails.
        val count = try {
            bounded(READ_TIMEOUT_SECONDS, "read") { reader.read(buffer, offset, want) }
        } catch (failed: IOException) {
            Timber.tag(STREAM_TAG).w(failed, "stream read failed track=%s position=%d want=%d", trackId, position, want)
            throw failed
        }
        if (count < 0) return C.RESULT_END_OF_INPUT
        // Zero bytes for a non-zero request makes the extractor retry forever without progress.
        if (count == 0) throw IOException("Stream reader returned no bytes at $position for $want requested")
        if (reads < LOGGED_READS) {
            Timber.tag(STREAM_TAG).d(
                "stream read #%d track=%s position=%d want=%d got=%d in %dms",
                reads + 1, trackId, position, want, count, System.currentTimeMillis() - started,
            )
        }
        reads++
        position += count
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
            Timber.tag(STREAM_TAG).d("stream close track=%s reads=%d position=%d", trackId, reads, position)
        }
    }
}

/** Bounds one blocking engine call and turns its failures into IO errors the player can report. */
private fun <T> bounded(timeoutSeconds: Long, what: String, block: () -> T): T {
    val task = READ_EXECUTOR.submit(Callable { block() })
    return try {
        task.get(timeoutSeconds, TimeUnit.SECONDS)
    } catch (timeout: TimeoutException) {
        task.cancel(true)
        throw IOException("Stream $what timed out after ${timeoutSeconds}s")
    } catch (failed: ExecutionException) {
        throw (failed.cause as? IOException) ?: IOException("Stream $what failed", failed.cause)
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
