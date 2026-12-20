package com.ljyh.mei.playback

import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.drm.ExoMediaDrm
import com.ljyh.mei.source.core.publicAddressDns
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketException
import java.net.UnknownHostException
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutionException
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException
import okhttp3.Call
import okhttp3.Connection
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import timber.log.Timber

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
        .addInterceptor { chain ->
            val request = chain.request()
            if (!request.url.isHttps) throw IOException("Insecure radio URL")
            chain.proceed(request)
        }.build()
}

// Android's blocking resolver can outlive an OkHttp call. Cap both its wait and the number
// of workers retained when the system resolver is stalled.
private val stationDnsWorkers = ThreadPoolExecutor(
    0, 4, 30, TimeUnit.SECONDS, SynchronousQueue(),
) { task -> Thread(task, "station-dns").apply { isDaemon = true } }

internal class StationLiveDns(
    private val resolver: Dns = publicAddressDns,
    private val timeoutMs: Long = 3_000,
) : Dns {
    private val failedHosts = ConcurrentHashMap<String, Boolean>()

    fun failed(host: String) {
        failedHosts[host] = true
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val task = try {
            stationDnsWorkers.submit<List<InetAddress>> { resolver.lookup(hostname) }
        } catch (_: RejectedExecutionException) {
            throw UnknownHostException("Radio resolver busy")
        }
        val addresses = try {
            task.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            task.cancel(true)
            throw UnknownHostException("Radio DNS timeout")
        } catch (_: InterruptedException) {
            task.cancel(true)
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Radio DNS interrupted")
        } catch (error: ExecutionException) {
            throw error.cause as? IOException ?: UnknownHostException("Radio DNS failure")
        }
        // Give a different edge a chance after a stall, keeping IPv6-only networks usable.
        if (failedHosts.remove(hostname) != null) {
            return addresses.filterIsInstance<Inet4Address>().ifEmpty { addresses }.asReversed()
        }
        return addresses
    }
}

private class StationCallEvents(private val dns: StationLiveDns, private val kind: String) : EventListener() {
    @Volatile private var stage = "queue"
    @Volatile private var host: String? = null
    private val started = System.nanoTime()

    override fun dnsStart(call: Call, domainName: String) {
        host = domainName
        stage = "dns"
    }
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) {
        stage = if (inetSocketAddress.address is Inet4Address) "connect-v4" else "connect-v6"
    }
    override fun secureConnectStart(call: Call) { stage = "tls" }
    override fun connectionAcquired(call: Call, connection: Connection) {
        host = connection.route().address.url.host
    }
    override fun requestHeadersStart(call: Call) { stage = "headers" }
    override fun responseBodyStart(call: Call) { stage = "body" }

    override fun callFailed(call: Call, ioe: IOException) {
        if (ioe is InterruptedIOException || ioe is SocketException) dns.failed(host ?: call.request().url.host)
        Timber.tag("Station").w("HLS %s failed stage=%s elapsedMs=%d (%s)",
            kind, stage, (System.nanoTime() - started) / 1_000_000, stationFailureSummary(ioe))
    }
}

internal class StationLiveClients {
    private val dns = StationLiveDns()
    val media = stationMediaClient.newBuilder()
        .dns(dns)
        .fastFallback(true)
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(9, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .eventListenerFactory { StationCallEvents(dns, "media") }
        .build()
    val manifest = media.newBuilder()
        .readTimeout(5, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .eventListenerFactory { StationCallEvents(dns, "manifest") }
        .build()
}
