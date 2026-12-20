package com.ljyh.mei.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.drm.ExoMediaDrm
import com.ljyh.mei.source.core.publicAddressDns
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.net.SocketException
import java.net.UnknownHostException
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

internal const val STATION_DRM_TIMEOUT_SECONDS = 12L

// The platform supplies the provisioning endpoint. Use Android's proxy selection and
// keep all media request headers and connection settings off this client.
internal fun stationProvisionClient(): OkHttpClient = OkHttpClient.Builder()
    .connectTimeout(4, TimeUnit.SECONDS)
    .callTimeout(STATION_DRM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    .followSslRedirects(false)
    .addInterceptor { chain ->
        val request = chain.request()
        if (!request.url.isHttps) throw IOException("Insecure provisioning URL")
        chain.proceed(request)
    }
    .build()

private const val PROVISION_PATH = "/certificateprovisioning/v1/devicecertificates/create"

internal fun mainlandProvisioningRegion(
    country: String = Locale.getDefault().country,
    zone: String = TimeZone.getDefault().id,
): Boolean = country == "CN" || zone in setOf("Asia/Shanghai", "Asia/Urumqi", "Asia/Chongqing", "PRC")

/** Media3 retries the same request object once. Keep the decision local to this stream. */
@UnstableApi
internal class StationProvisionRoute(private val mainland: Boolean = mainlandProvisioningRegion()) {
    private val retry = AtomicReference<ExoMediaDrm.ProvisionRequest?>()

    fun <T> execute(request: ExoMediaDrm.ProvisionRequest, send: (ExoMediaDrm.ProvisionRequest, String) -> T): T {
        val url = request.defaultUrl.toHttpUrlOrNull()
        if (url == null || !url.isHttps || url.port != 443 || url.host != "www.googleapis.com" ||
            url.encodedPath != PROVISION_PATH || url.username.isNotEmpty() || url.password.isNotEmpty()
        ) return send(request, "platform")

        if (retry.compareAndSet(request, null)) {
            val regional = url.newBuilder().host("www.googleapis.cn").build()
            return send(ExoMediaDrm.ProvisionRequest(request.data, regional.toString()), "google-cn")
        }
        try {
            return send(request, "google")
        } catch (error: IOException) {
            val causes = generateSequence<Throwable>(error) { it.cause }.take(8).toList()
            if (mainland && causes.none { it is SSLException } &&
                causes.any { it is InterruptedIOException || it is SocketException || it is UnknownHostException }
            ) retry.set(request)
            throw error
        }
    }
}

internal fun stationMediaHeaders(): Map<String, String> = mapOf(
    "User-Agent" to "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/120.0 Mobile Safari/537.36",
    "Origin" to "https://music.apple.com",
    "Referer" to "https://music.apple.com/",
    "Accept" to "*/*",
    "Accept-Language" to Locale.getDefault().toLanguageTag(),
    "X-Playback-Session-Id" to UUID.randomUUID().toString(),
)

internal val stationMediaClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .dns(publicAddressDns)
        .proxy(Proxy.NO_PROXY)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .followSslRedirects(false)
        .addNetworkInterceptor { chain ->
            val request = chain.request()
            if (!request.url.isHttps) throw IOException("Insecure radio URL")
            chain.proceed(request)
        }.build()
}
