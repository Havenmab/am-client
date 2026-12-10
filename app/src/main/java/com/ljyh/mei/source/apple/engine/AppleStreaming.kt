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
import app.cadence.backend.engine.media.MasterPlaylist
import app.cadence.backend.engine.media.WrapperKeyClient
import app.cadence.backend.engine.stream.ClearStream
import app.cadence.backend.engine.stream.ClearStreamReader
import app.cadence.backend.engine.stream.HlsMedia
import app.cadence.backend.engine.stream.HlsMediaParser
import app.cadence.backend.engine.stream.NativeSegmentSource
import app.cadence.backend.engine.stream.StreamCache
import app.cadence.backend.engine.stream.StreamConfig
import app.cadence.backend.engine.stream.StreamResolver
import com.google.gson.JsonObject
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.apple.web.AppleMusicHttp
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.concurrent.Callable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * Full-track playback straight from the CDN: each HLS segment is fetched and decrypted as it is first
 * read, so playback starts after the first segment instead of after the whole track.
 *
 * The player is handed a [SCHEME] URI for one track and reads it through [AppleStreamDataSource], which
 * serves the clear fragmented MP4 the engine's stream cache assembles
 * (`[clear init][sidx][segment…]`). [setWindow] tells the same cache which tracks surround the playing
 * one, so the opening of the next track and the rest of the current one are fetched before the player
 * asks for them.
 */
@Singleton
class AppleStreaming @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: CadenceEngine,
    private val http: AppleMusicHttp,
) {
    /** The quality the window prefetch resolves for; the host declares it together with the window. */
    @Volatile private var windowQuality: String = DEFAULT_QUALITY

    /** One native bridge for this cache: it owns the FairPlay contexts and the shared prefetch key. */
    private val segments = NativeSegmentSource(context.applicationContext)

    /**
     * The cache playback reads and the window prefetch fills. It is this class's own instance rather than
     * the engine's shared one because a stream is keyed by the rendition name its resolver reports, and
     * the prefetch has to resolve the one the host's quality names.
     */
    private val cache = StreamCache(
        root = File(context.cacheDir, "apple-stream"),
        resolver = object : StreamResolver {
            override val variant: String get() = windowQuality
            override fun media(trackId: String): HlsMedia = resolver(windowQuality).media(trackId)
        },
        source = segments,
        log = { Timber.tag(TAG).d(it) },
    )

    /** The catalogue lookup a preparation already made, so opening the stream does not repeat it. */
    private val catalog = ConcurrentHashMap<String, CatalogEntry>()

    /** The master a preparation already read, for the same reason. */
    private val masters = ConcurrentHashMap<String, MasterEntry>()

    /** Tracks this storefront cannot stream at all: logged once instead of once per attempt. */
    private val unstreamable = ConcurrentHashMap.newKeySet<String>()

    /** What a preparation resolved: the URI the player reads, and the rendition it will really get. */
    data class Prepared(val uri: String, val quality: String)

    /** Whether [uri] is a streaming resource this class produced. */
    fun isStreaming(uri: String): Boolean = trackIdOf(uri) != null

    /**
     * Confirms the track has an encrypted master, and picks the rendition [quality] asks for. The
     * answer names the rendition the track will really be served — a track without the asked-for
     * quality gets the next lower one — so the player announces the bytes, not the wish.
     */
    suspend fun prepare(trackId: String, quality: String): Prepared {
        if (!engine.ensureStarted()) {
            throw SourceException(SourceErrorCode.UNAVAILABLE, "The Apple Music engine did not start")
        }
        val attributes = AppleCatalog.attributes(http, trackId)
        rememberCatalog(trackId, attributes)
        val hls = AppleCatalog.enhancedHls(attributes)
        if (hls == null) {
            // Apple serves a few tracks as plain lossy AAC only; the landed-file path plays those, so it
            // still gets the chance to. Without either asset the track cannot be played at all, and every
            // retry only rebuilds the queue and skips (2026-12-10: an album's tracks had neither).
            val lossy = AppleCatalog.lossyUrl(attributes) != null
            if (!lossy && unstreamable.add(trackId)) {
                Timber.tag(TAG).w(
                    "track %s is not streamable in this storefront: no encrypted master and no lossy asset",
                    trackId,
                )
            }
            throw SourceException(
                if (lossy) SourceErrorCode.UNAVAILABLE else SourceErrorCode.UNSUPPORTED,
                if (lossy) "Track has no encrypted master" else "Track is not streamable in this storefront",
            )
        }
        // The master is read here, once, and kept for the open: choosing the rendition and opening the
        // stream must not each fetch it.
        val master = try {
            withContext(Dispatchers.IO) { WrapperKeyClient.readMaster(hls) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failed: Exception) {
            throw SourceException(SourceErrorCode.UNAVAILABLE, "The encrypted master could not be read")
                .apply { initCause(failed) }
        }
        rememberMaster(trackId, master)
        val rendition = try {
            AppleCatalog.preview(master, quality)
        } catch (failed: IOException) {
            throw SourceException(SourceErrorCode.UNAVAILABLE, "The master offers no usable rendition")
                .apply { initCause(failed) }
        }
        val actual = AppleCatalog.actual(rendition)
        // Every track's first segment is protected by one shared prefetch key; fetching it in the
        // background here keeps the first read from waiting on a licence round trip.
        segments.warmUp()
        Timber.tag(TAG).d(
            "streaming %s asked for %s, serving %s (%s: %s)",
            trackId, quality, actual, rendition.kind, rendition.reason,
        )
        return Prepared(uriFor(trackId, quality), actual)
    }

    /**
     * Declares the tracks around the playback position. The cache then fetches, in this order and off the
     * player's loader thread, the first segment of the current track, the opening of the next one, the
     * rest of the current track and the opening of the previous one, and trims what no longer fits.
     */
    fun setWindow(current: String?, next: String?, previous: String?, quality: String) {
        // The engine's libraries are 4 KB aligned: on a 16 KB page device nothing can be fetched.
        if (devicePageSizeBytes() >= LARGE_PAGE_BYTES) return
        windowQuality = quality
        cache.setWindow(current, next, previous, StreamConfig())
    }

    /**
     * Forgets everything cached for [trackId]. The player calls this after a decoder rejected the bytes
     * it was served: a wrongly decrypted segment keeps its length, so leaving it on disk makes the same
     * sample fail again at the same position, including after a restart.
     */
    fun discardCachedPlayback(trackId: String) {
        cache.discard(trackId)
    }

    /** A factory whose data source serves streaming URIs and hands every other URI to [standard]. */
    fun route(standard: DataSource.Factory): DataSource.Factory = DataSource.Factory {
        SchemeRoutingDataSource(streamDataSource(), standard.createDataSource())
    }

    /** The data source for one reader. [verbose] logs its opens and first reads; an analysis reads quietly. */
    fun streamDataSource(verbose: Boolean = true): DataSource =
        AppleStreamDataSource(cache, { quality -> resolver(quality) }, verbose)

    private fun resolver(quality: String): StreamResolver =
        AppleStreamResolver(context, http, quality, ::knownCatalog, ::knownMaster)

    /** The lookup is reused only while it is fresh: the master URL it carries is tokenised and expires. */
    private fun knownCatalog(trackId: String): JsonObject? =
        catalog[trackId]?.takeIf { System.currentTimeMillis() - it.fetchedAtMs < CATALOG_TTL_MS }?.attributes

    private fun rememberCatalog(trackId: String, attributes: JsonObject) {
        if (catalog.size >= MAX_CATALOG_ENTRIES) catalog.clear()
        catalog[trackId] = CatalogEntry(attributes, System.currentTimeMillis())
    }

    private fun knownMaster(trackId: String): MasterPlaylist? =
        masters[trackId]?.takeIf { System.currentTimeMillis() - it.fetchedAtMs < MASTER_TTL_MS }?.playlist

    private fun rememberMaster(trackId: String, playlist: MasterPlaylist) {
        if (masters.size >= MAX_CATALOG_ENTRIES) masters.clear()
        masters[trackId] = MasterEntry(playlist, System.currentTimeMillis())
    }

    private data class CatalogEntry(val attributes: JsonObject, val fetchedAtMs: Long)

    private data class MasterEntry(val playlist: MasterPlaylist, val fetchedAtMs: Long)

    companion object {
        private const val TAG = "AppleMusicEngine"
        const val SCHEME = "mei-apple-stream"
        private const val PREFIX = "$SCHEME://track/"
        private const val QUALITY_PARAM = "q"
        private const val DEFAULT_QUALITY = AppleCatalog.RUNG_HIGH
        private const val CATALOG_TTL_MS = 30_000L

        /** A master read for a preparation is reused by the open that follows it, never for long. */
        private const val MASTER_TTL_MS = 30_000L
        private const val MAX_CATALOG_ENTRIES = 16

        /**
         * The quality is percent-encoded: `Uri.getQueryParameter` reads a bare `+` as a space, and a
         * request that comes back changed resolves a different rendition than the one that was prepared.
         */
        fun uriFor(trackId: String, quality: String): String =
            "$PREFIX$trackId?$QUALITY_PARAM=" + Uri.encode(quality)

        fun trackIdOf(uri: String): String? {
            if (!uri.startsWith(PREFIX)) return null
            return Uri.parse(uri).lastPathSegment?.takeIf(String::isNotBlank)
        }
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
    private val knownAttributes: (String) -> JsonObject? = { null },
    private val knownMaster: (String) -> MasterPlaylist? = { null },
) : StreamResolver {
    override val variant: String get() = quality

    override fun media(trackId: String): HlsMedia = runBlocking {
        // A preparation already looked the track up, so the stream opens without a second request. A
        // master that stopped working is answered by asking again, the way the engine's own resolver does.
        val known = knownAttributes(trackId)
        val fromKnown = known?.let { attributes -> runCatching { resolve(trackId, attributes) }.getOrNull() }
        fromKnown ?: resolve(trackId, AppleCatalog.attributes(http, trackId))
    }

    private suspend fun resolve(trackId: String, attributes: JsonObject): HlsMedia {
        val hls = AppleCatalog.enhancedHls(attributes)
            ?: throw IOException("Track $trackId has no encrypted master")
        // A preparation already read the master to name the rendition; reading it again here would
        // only add a request to the start path.
        val master = knownMaster(trackId) ?: withContext(Dispatchers.IO) { WrapperKeyClient.readMaster(hls) }
        val plan = WrapperKeyClient.resolve(
            AppleCatalog.track(attributes, trackId, hls),
            AppleCatalog.policy(quality),
            master,
        )
        val playlist = plan.mediaPlaylist.ifBlank { Http.text(plan.mediaUrl) }
        return HlsMediaParser.parse(playlist, plan.mediaUrl).copy(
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
    private val verbose: Boolean = true,
) : BaseDataSource(/* isNetwork = */ true) {
    private var uri: Uri? = null
    private var stream: ClearStream? = null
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
        val quality = dataSpec.uri.getQueryParameter("q").orEmpty().ifBlank { AppleCatalog.RUNG_HIGH }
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
        this.stream = stream
        trackId = id
        position = dataSpec.position
        reads = 0
        opened = true
        transferStarted(dataSpec)
        if (verbose) Timber.tag(STREAM_TAG).d(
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
            readWithRetry(reader, buffer, offset, want)
        } catch (failed: IOException) {
            Timber.tag(STREAM_TAG).w(
                failed, "stream read failed track=%s position=%d segment=%d want=%d",
                trackId, position, segmentIndex(position), want,
            )
            throw failed
        }
        if (count < 0) return C.RESULT_END_OF_INPUT
        // Zero bytes for a non-zero request makes the extractor retry forever without progress.
        if (count == 0) throw IOException("Stream reader returned no bytes at $position for $want requested")
        if (verbose && reads < LOGGED_READS) {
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

    /**
     * Reads [want] bytes, retrying once from a fresh reader when the first attempt outran its bound.
     * A segment that is still being fetched or decrypted is not a dead stream: the licence round trip
     * and the download both happen behind this read, so a second attempt resumes where it stopped.
     * Handing the timeout straight to the player turns a slow segment into a stall instead — 2026-12-09
     * the reads timed out at the second segment boundary, the player then reported "no progress for 30 s"
     * and skipped the track.
     */
    private fun readWithRetry(reader: ClearStreamReader, buffer: ByteArray, offset: Int, want: Int): Int =
        try {
            bounded(READ_TIMEOUT_SECONDS, "read") { reader.read(buffer, offset, want) }
        } catch (timedOut: IOException) {
            val current = stream ?: throw timedOut
            Timber.tag(STREAM_TAG).d(
                "stream read timed out track=%s position=%d segment=%d; retrying",
                trackId, position, segmentIndex(position),
            )
            runCatching { reader.close() }
            val retried = ClearStreamReader(current, position)
            this.reader = retried
            bounded(READ_TIMEOUT_SECONDS, "read") { retried.read(buffer, offset, want) }
        }

    /** The segment [byte] falls in, or -1 while the reader is still in the clear init. */
    private fun segmentIndex(byte: Long): Int {
        val current = stream ?: return -1
        return if (byte < current.layout.head.size) -1 else current.layout.segmentAt(byte)
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        reader?.close()
        reader = null
        stream = null
        if (opened) {
            opened = false
            transferEnded()
            if (verbose) Timber.tag(STREAM_TAG).d("stream close track=%s reads=%d position=%d", trackId, reads, position)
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
