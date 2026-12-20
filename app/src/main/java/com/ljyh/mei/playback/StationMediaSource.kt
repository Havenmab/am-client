package com.ljyh.mei.playback

import android.os.Handler
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionEventListener
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.KeyRequestInfo
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import androidx.media3.exoplayer.hls.HlsDataSourceFactory
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MediaSourceEventListener
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.ParsingLoadable
import com.ljyh.mei.data.model.metadata
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.UUID
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/** Live manifests and their segments have no song cache key. No account headers go to media hosts. */
@UnstableApi
internal class StationMediaSourceFactory(
    private val songs: MediaSource.Factory,
) : MediaSource.Factory by songs {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val stream = mediaItem.metadata?.stationStream ?: return songs.createMediaSource(mediaItem)
        val headers = stationMediaHeaders()
        val hls = if (stream.live) {
            val clients = StationLiveClients()
            val playlists = OkHttpDataSource.Factory(clients.manifest).setDefaultRequestProperties(headers)
            val segments = OkHttpDataSource.Factory(clients.media).setDefaultRequestProperties(headers)
            HlsMediaSource.Factory(HlsDataSourceFactory { type ->
                (if (type == C.DATA_TYPE_MANIFEST) playlists else segments).createDataSource()
            }).setLoadErrorHandlingPolicy(StationLiveRetryPolicy())
        } else {
            HlsMediaSource.Factory(OkHttpDataSource.Factory(stationMediaClient).setDefaultRequestProperties(headers))
        }
        hls.setMetadataType(HlsMediaSource.METADATA_TYPE_ID3)
            .setUseSessionKeys(true)
        stream.license?.let { acquire ->
            val callback = StationLicense(provision, acquire)
            hls.setPlaylistParserFactory(callback)
            hls.setDrmSessionManagerProvider {
                DefaultDrmSessionManager.Builder()
                    .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .setMultiSession(true)
                    // One retry within the player's 30 s buffering watchdog.
                    .setLoadErrorHandlingPolicy(StationDrmRetryPolicy())
                    .build(callback)
            }
        }
        val source = hls.createMediaSource(mediaItem)
        val events = StationEvents()
        val handler = Handler(Looper.getMainLooper())
        source.addEventListener(handler, events)
        source.addDrmEventListener(handler, events)
        // Title updates retain the session. A refreshed asset can carry a new license
        // callback even when its manifest URL is unchanged.
        return object : WrappingMediaSource(source) {
            override fun canUpdateMediaItem(mediaItem: MediaItem): Boolean =
                mediaItem.metadata?.stationStream === stream && source.canUpdateMediaItem(mediaItem)
        }
    }

    private companion object {
        val provision by lazy { HttpMediaDrmCallback(null, OkHttpDataSource.Factory(stationProvisionClient())) }
    }
}

@UnstableApi
internal class StationLiveRetryPolicy : DefaultLoadErrorHandlingPolicy(1) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        // Return control to the stream refresh logic after one retry of the same URL.
        if (loadErrorInfo.errorCount > 1) return C.TIME_UNSET
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}

@UnstableApi
private class StationDrmRetryPolicy : DefaultLoadErrorHandlingPolicy(1) {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        val error = loadErrorInfo.exception
        if (error is SourceException && error.code !in setOf(SourceErrorCode.NETWORK, SourceErrorCode.TIMEOUT)) {
            return C.TIME_UNSET
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }
}

@UnstableApi
private class StationEvents : MediaSourceEventListener, DrmSessionEventListener {
    private val seen = mutableSetOf<Int>()
    private var manifestStarts = 0

    override fun onLoadStarted(
        windowIndex: Int, mediaPeriodId: MediaSource.MediaPeriodId?, loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData, retryCount: Int,
    ) {
        if (mediaLoadData.dataType == C.DATA_TYPE_MANIFEST && retryCount == 0 && manifestStarts < 2) {
            Timber.tag("Station").i("HLS manifest load started #%d", ++manifestStarts)
        }
    }

    override fun onLoadCompleted(
        windowIndex: Int, mediaPeriodId: MediaSource.MediaPeriodId?, loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData,
    ) {
        if (!seen.add(mediaLoadData.dataType)) return
        val kind = when (mediaLoadData.dataType) {
            C.DATA_TYPE_MANIFEST -> "manifest"
            C.DATA_TYPE_MEDIA -> "segment"
            C.DATA_TYPE_MEDIA_INITIALIZATION -> "init"
            else -> "other"
        }
        Timber.tag("Station").i("First %s loaded bytes=%d elapsedMs=%d",
            kind, loadEventInfo.bytesLoaded, loadEventInfo.loadDurationMs)
    }

    override fun onLoadError(
        windowIndex: Int, mediaPeriodId: MediaSource.MediaPeriodId?, loadEventInfo: LoadEventInfo,
        mediaLoadData: MediaLoadData, error: IOException, wasCanceled: Boolean,
    ) {
        Timber.tag("Station").w("Load failed type=%d elapsedMs=%d (%s)",
            mediaLoadData.dataType, loadEventInfo.loadDurationMs, stationFailureSummary(error))
    }

    override fun onDrmKeysLoaded(
        windowIndex: Int, mediaPeriodId: MediaSource.MediaPeriodId?, keyRequestInfo: KeyRequestInfo,
    ) {
        Timber.tag("Station").i("Platform keys loaded")
    }

    override fun onDrmSessionManagerError(
        windowIndex: Int, mediaPeriodId: MediaSource.MediaPeriodId?, error: Exception,
    ) {
        Timber.tag("Station").w("Platform DRM failed (%s)", stationFailureSummary(error))
    }
}

private val licenseUriAttribute = Regex("""URI="([^"]+)"""")
internal fun stationLicenseUri(tags: List<String>): String? = tags.lastOrNull {
    (it.startsWith("#EXT-X-KEY:") || it.startsWith("#EXT-X-SESSION-KEY:")) &&
        (it.contains("edef8ba9-79d6-4ace-a3c8-27dcd51d21ed", ignoreCase = true) || it.contains("com.widevine"))
}?.let { licenseUriAttribute.find(it)?.groupValues?.get(1) }

/** MediaDrm owns the session. The service needs the HLS URI alongside the opaque platform request. */
@UnstableApi
private class StationLicense(
    private val provision: MediaDrmCallback,
    private val acquire: suspend (String, ByteArray) -> ByteArray,
) : MediaDrmCallback, HlsPlaylistParserFactory {
    private val parsers = DefaultHlsPlaylistParserFactory()
    private val provisionRoute = StationProvisionRoute()
    private var loggedMedia = false
    @Volatile private var uri: String? = null

    override fun createPlaylistParser() = observe(parsers.createPlaylistParser())

    override fun createPlaylistParser(master: HlsMultivariantPlaylist, previous: HlsMediaPlaylist?) =
        observe(parsers.createPlaylistParser(master, previous))

    private fun observe(parser: ParsingLoadable.Parser<HlsPlaylist>) =
        ParsingLoadable.Parser<HlsPlaylist> { url, input ->
            parser.parse(url, input).also { playlist ->
                val identifier = stationLicenseUri(playlist.tags)
                if (identifier != null) uri = identifier
                if (playlist is HlsMultivariantPlaylist || !loggedMedia) {
                    Timber.tag("Station").i("manifest=%s identifier=%s",
                        if (playlist is HlsMediaPlaylist) "media" else "master", uri != null)
                    if (playlist is HlsMediaPlaylist) loggedMedia = true
                }
            }
        }

    override fun executeProvisionRequest(uuid: UUID, request: ExoMediaDrm.ProvisionRequest) =
        provisionRoute.execute(request) { routed, endpoint ->
            trace("provision endpoint=$endpoint") { provision.executeProvisionRequest(uuid, routed) }
        }

    override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest) = trace("license") {
        val identifier = uri ?: throw IOException("Missing station license identifier")
        val response = runBlocking {
            withTimeoutOrNull(STATION_DRM_TIMEOUT_SECONDS * 1000) { acquire(identifier, request.data) }
        } ?: throw SocketTimeoutException("Station license timed out")
        MediaDrmCallback.Response(response)
    }

    private inline fun trace(stage: String, request: () -> MediaDrmCallback.Response): MediaDrmCallback.Response {
        val start = System.nanoTime()
        Timber.tag("Station").i("%s started", stage)
        try {
            return request().also {
                Timber.tag("Station").i("%s completed in %dms", stage, (System.nanoTime() - start) / 1_000_000)
            }
        } catch (error: Exception) {
            Timber.tag("Station").w("%s failed in %dms (%s)", stage,
                (System.nanoTime() - start) / 1_000_000, stationFailureSummary(error))
            if (error is MediaDrmCallbackException) throw error
            val spec = DataSpec.Builder().setUri("mei:radio").build()
            throw MediaDrmCallbackException(spec, spec.uri, emptyMap(), 0L, error)
        }
    }
}

internal fun stationFailureSummary(error: Throwable): String =
    generateSequence(error) { it.cause }.take(8).joinToString(" -> ") {
        when (it) {
            is HttpDataSource.InvalidResponseCodeException -> "HTTP ${it.responseCode}"
            is SourceException -> it.code.name
            else -> it.javaClass.simpleName
        }
    }
