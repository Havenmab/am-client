package com.ljyh.mei.playback

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.HttpMediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.hls.playlist.DefaultHlsPlaylistParserFactory
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParserFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.upstream.ParsingLoadable
import com.ljyh.mei.data.model.metadata
import com.ljyh.mei.source.core.publicAddressDns
import java.io.IOException
import java.net.Proxy
import java.util.UUID
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient

/** Live manifests and their segments have no song cache key. No account headers go to media hosts. */
@UnstableApi
internal class StationMediaSourceFactory(
    private val songs: MediaSource.Factory,
) : MediaSource.Factory by songs {
    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val stream = mediaItem.metadata?.stationStream ?: return songs.createMediaSource(mediaItem)
        val data = OkHttpDataSource.Factory(client)
        val hls = HlsMediaSource.Factory(data)
            .setMetadataType(HlsMediaSource.METADATA_TYPE_ID3)
            .setUseSessionKeys(true)
        stream.license?.let { acquire ->
            val callback = StationLicense(data, acquire)
            hls.setPlaylistParserFactory(callback)
            hls.setDrmSessionManagerProvider {
                DefaultDrmSessionManager.Builder()
                    .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
                    .setMultiSession(true)
                    .build(callback)
            }
        }
        return hls.createMediaSource(mediaItem)
    }

    private companion object {
        val client = OkHttpClient.Builder()
            .dns(publicAddressDns)
            .proxy(Proxy.NO_PROXY)
            .connectTimeout(15, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(45, java.util.concurrent.TimeUnit.SECONDS)
            .followSslRedirects(true)
            .addNetworkInterceptor { chain ->
                val request = chain.request()
                if (!request.url.isHttps) throw IOException("Insecure radio URL")
                chain.proceed(request.newBuilder()
                    .header("User-Agent", RADIO_USER_AGENT)
                    .header("Origin", "https://music.apple.com")
                    .header("Referer", "https://music.apple.com/")
                    .header("Accept", "*/*")
                    .build())
            }.build()

        const val RADIO_USER_AGENT =
            "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36"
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
    data: OkHttpDataSource.Factory,
    private val acquire: suspend (String, ByteArray) -> ByteArray,
) : MediaDrmCallback by HttpMediaDrmCallback(null, data), HlsPlaylistParserFactory {
    private val parsers = DefaultHlsPlaylistParserFactory()
    @Volatile private var uri: String? = null

    override fun createPlaylistParser() = observe(parsers.createPlaylistParser())

    override fun createPlaylistParser(master: HlsMultivariantPlaylist, previous: HlsMediaPlaylist?) =
        observe(parsers.createPlaylistParser(master, previous))

    private fun observe(parser: ParsingLoadable.Parser<HlsPlaylist>) =
        ParsingLoadable.Parser<HlsPlaylist> { url, input ->
            parser.parse(url, input).also { playlist ->
                stationLicenseUri(playlist.tags)?.let { uri = it }
            }
        }

    override fun executeKeyRequest(uuid: UUID, request: ExoMediaDrm.KeyRequest): MediaDrmCallback.Response {
        try {
            val identifier = uri ?: throw IOException("Missing station license identifier")
            return MediaDrmCallback.Response(runBlocking { acquire(identifier, request.data) })
        } catch (error: Exception) {
            val spec = DataSpec.Builder().setUri("mei:radio").build()
            throw MediaDrmCallbackException(spec, spec.uri, emptyMap(), 0L, error)
        }
    }
}
