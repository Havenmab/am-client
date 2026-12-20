package com.ljyh.mei.playback

import com.ljyh.mei.source.core.publicAddressDns
import java.io.IOException
import java.net.Proxy
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient

internal const val STATION_DRM_TIMEOUT_SECONDS = 12L

// The platform supplies the provisioning endpoint. Use Android's proxy selection and
// keep all media request headers and connection settings off this client.
internal fun stationProvisionClient(): OkHttpClient = OkHttpClient.Builder()
    .callTimeout(STATION_DRM_TIMEOUT_SECONDS, TimeUnit.SECONDS)
    .followSslRedirects(false)
    .addInterceptor { chain ->
        val request = chain.request()
        if (!request.url.isHttps) throw IOException("Insecure provisioning URL")
        chain.proceed(request)
    }
    .build()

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
