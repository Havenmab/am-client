package com.ljyh.mei.source.apple.web

import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.core.publicAddressDns
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import timber.log.Timber

/** What the host may know about the signed-in account. Never contains a token. */
data class AppleMusicAccountSummary(
    val displayName: String,
    val storefront: String,
    val subscriptionActive: Boolean,
)

/**
 * The one HTTP path to amp-api, the private endpoint the Apple Music web player itself calls
 * (integration plan §2). It exists so every caller shares the same headers, the same retry policy and
 * the same response limits instead of each hand-rolling a request.
 *
 * Security posture:
 * - the credential headers are attached here and nowhere else;
 * - requests can only leave for Apple hosts, checked on every network hop;
 * - responses are capped, so a hostile or broken gateway cannot exhaust the heap;
 * - no logging interceptor is installed, and no log line ever contains a token, a header or a body.
 */
@Singleton
class AppleMusicHttp @Inject constructor(
    private val credentials: AppleMusicCredentials,
    private val developerToken: AppleMusicDeveloperToken,
) : StationTransport {
    private val transport = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .writeTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .proxy(Proxy.NO_PROXY)
        .dns(publicAddressDns)
        // A connect or handshake timeout on one address is retried on the next one. These are reads, and
        // a stalled edge node otherwise costs the full timeout before the request fails.
        .retryOnConnectionFailure(true)
        .build()

    // Asset and license requests have fixed destinations. Never forward their headers to a CDN.
    private val stationClient = transport.newBuilder().followRedirects(false).followSslRedirects(false).build()
    private val client = transport.newBuilder()
        // A redirect is a new socket, so the allow-list has to be enforced per hop and not per call.
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            if (url.scheme != "https" || url.host !in ALLOWED_HOSTS) {
                throw SourceException(SourceErrorCode.PERMISSION_DENIED, "Apple Music host is not allowed")
            }
            chain.proceed(chain.request())
        }
        .build()

    /**
     * [path] may be a relative path ("/v1/catalog/us/search"), a path that already carries a query
     * string, or the "next" link of a previous page verbatim: pagination tokens live in that link and
     * re-deriving them is exactly how paging silently breaks.
     */
    suspend fun get(path: String, params: Map<String, String> = emptyMap()): JsonObject =
        send(path, params, METHOD_GET, null)

    suspend fun put(path: String, body: JsonObject): JsonObject =
        send(path, emptyMap(), "PUT", body)

    suspend fun post(path: String, body: JsonObject = JsonObject()): JsonObject =
        send(path, emptyMap(), METHOD_POST, body)

    suspend fun delete(path: String, body: JsonObject = JsonObject()): JsonObject =
        send(path, emptyMap(), METHOD_DELETE, body)

    /**
     * The storefront catalog and editorial reads are keyed by, for example "tr".
     *
     * Apple keys everything to the storefront of the signed-in account, not to the region the device
     * happens to be configured for, so the account answers first and the device value is only a fallback
     * that keeps reads working when signed out or offline.
     */
    suspend fun storefront(): String {
        accountStorefront?.let { return it }
        val resolved = accountStorefront()
        if (resolved != null) accountStorefront = resolved
        return resolved ?: deviceStorefront()
    }

    /**
     * A failed lookup is deliberately not cached: the device value would otherwise stick for the whole
     * session, and Apple would keep serving the wrong catalog after a moment of bad connectivity.
     */
    private suspend fun accountStorefront(): String? {
        // A signed-out account has no storefront endpoint at all, so it is not worth a request.
        if (credentials.mediaUserToken() == null) return null
        return try {
            val id = get(STOREFRONT_PATH, mapOf("platform" to STOREFRONT_PLATFORM))
                .children("data").firstOrNull().text("id")
            id?.takeIf { STOREFRONT_SHAPE.matches(it) }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SourceException) {
            Timber.tag(TAG).d("account storefront unavailable (%s)", error.code.name)
            null
        }
    }

    private suspend fun deviceStorefront(): String =
        credentials.storefront()?.takeIf { STOREFRONT_SHAPE.matches(it) } ?: FALLBACK_STOREFRONT

    suspend fun accountSummary(): AppleMusicAccountSummary {
        val resource = try {
            get(ACCOUNT_PATH, mapOf("meta" to "subscription"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SourceException) {
            // Older accounts answer /v1/me/account with 404; the profile endpoint is enough context.
            if (error.code != SourceErrorCode.NOT_FOUND) throw error
            get(PROFILE_PATH)
        }
        val attributes = resource.children("data").firstOrNull()?.child("attributes")
        val subscription = attributes.child("subscription")
        val subscribed = subscription.flag("isSubscribed")
            ?: subscription.flag("canPlayCatalogContent")
            ?: attributes.flag("isSubscribed")
            ?: false
        return AppleMusicAccountSummary(
            displayName = attributes.text("name") ?: attributes.text("handle").orEmpty(),
            storefront = attributes.text("storefront")?.takeIf { STOREFRONT_SHAPE.matches(it) }
                ?: storefront().takeIf { STOREFRONT_SHAPE.matches(it) }
                ?: FALLBACK_STOREFRONT,
            subscriptionActive = subscribed,
        )
    }

    override suspend fun stationAttributes(id: String): JsonObject? =
        get("/v1/catalog/${storefront()}/stations/${stationPathId(id)}")
            .children("data").firstOrNull().child("attributes")

    override suspend fun stationBatch(id: String): JsonObject =
        post("/v1/me/stations/next-tracks/${stationPathId(id)}?extend=extendedAssetUrls")

    override suspend fun queueAutoplay(seedIds: List<String>): JsonObject {
        val data = com.google.gson.JsonArray().apply {
            seedIds.take(10).forEach { id ->
                add(JsonObject().apply {
                    addProperty("id", id)
                    addProperty("type", "songs")
                })
            }
        }
        return post("/v1/me/stations/continuous?with=tracks", JsonObject().apply { add("data", data) })
    }

    override suspend fun stationAssets(params: Map<String, String>, revision: String): JsonObject {
        val url = "https://api.music.apple.com/v1/play/assets".toHttpUrl().newBuilder()
        params.forEach { (key, value) -> url.addQueryParameter(key, value) }
        return stationRequest(url.build(), null, revision)
    }

    override suspend fun stationLicense(server: String, body: JsonObject, revision: String): JsonObject {
        val url = stationLicenseUrl(server)
        if (url == null) {
            Timber.tag("Station").w("License endpoint rejected locally")
            throw SourceException(SourceErrorCode.PERMISSION_DENIED)
        }
        Timber.tag("Station").i("License destination=%s source=%s", url.host,
            if (url === WEB_LICENSE_URL) "fixed" else "asset")
        return stationRequest(url, body, revision)
    }

    private suspend fun stationRequest(url: HttpUrl, body: JsonObject?, revision: String): JsonObject {
        val user = credentials.mediaUserToken()?.takeIf { credentialRevision(it) == revision }
            ?: throw SourceException(SourceErrorCode.AUTH_REQUIRED)
        val method = if (body == null) METHOD_GET else METHOD_POST
        val started = System.nanoTime()
        suspend fun request(token: String): RawResponse {
            val request = buildRequest(url, method, body, token, null).withStationHeaders(user)
            return exchange(request, stationClient)
        }
        val first = request(developerToken.token())
        val raw = if (first.code == HTTP_UNAUTHORIZED) request(developerToken.refresh()) else first
        // Asset URLs can contain signed parameters. Log only the operation and HTTP status.
        val operation = if (body == null) "assets" else "license"
        Timber.tag("Station").i("%s HTTP %d in %dms", operation, raw.code,
            (System.nanoTime() - started) / NANOS_PER_MILLI)
        if (raw.code == HTTP_FORBIDDEN) throw SourceException(SourceErrorCode.PERMISSION_DENIED)
        return interpretResponse(method, raw)
    }

    private suspend fun send(
        path: String,
        params: Map<String, String>,
        method: String,
        body: JsonObject?,
    ): JsonObject {
        val url = resolve(path, params)
        val mediaUserToken = credentials.mediaUserToken()
        // Failing before the request keeps a signed-out library call from looking like a server fault.
        if (requiresUserToken(url) && mediaUserToken == null) {
            throw SourceException(SourceErrorCode.AUTH_REQUIRED, "Apple Music sign-in is required")
        }
        val startedAt = System.nanoTime()
        var developerTokenValue = developerToken.token()
        val first = exchange(buildRequest(url, method, body, developerTokenValue, mediaUserToken))
        if (first.code != HTTP_UNAUTHORIZED) return interpret(url, method, first, startedAt)
        Timber.tag(TAG).d("Apple Music rejected the developer token; retrying once (%s)",
            tokenPresence(developerTokenValue))
        developerTokenValue = developerToken.refresh()
        return interpret(url, method, exchange(buildRequest(url, method, body, developerTokenValue, mediaUserToken)), startedAt)
    }

    private fun buildRequest(
        url: HttpUrl,
        method: String,
        body: JsonObject?,
        developerTokenValue: String,
        mediaUserToken: String?,
    ): Request {
        val builder = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer " + developerTokenValue)
            .header("Origin", APPLE_MUSIC_ORIGIN)
            .header("Referer", APPLE_MUSIC_ORIGIN + "/")
            .header("User-Agent", APPLE_MUSIC_USER_AGENT)
            .header("Accept", "application/json")
            .header("x-apple-renewal", "true")
        if (mediaUserToken != null) builder.header("Media-User-Token", mediaUserToken)
        return when (method) {
            METHOD_GET -> builder.get().build()
            // One path for writes: the explicit body form is valid for every method OkHttp allows.
            else -> builder.method(method, (body?.toString().orEmpty().ifEmpty { "{}" })
                .toRequestBody(JSON_MEDIA_TYPE)).build()
        }
    }

    /** Anything the API hands back as "next" is re-based on amp-api instead of being followed blindly. */
    private fun resolve(path: String, params: Map<String, String>): HttpUrl {
        val target = path.trim()
        if (target.isEmpty() || target.length > MAX_PATH_LENGTH) {
            throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Apple Music request path is malformed")
        }
        val absolute = when {
            target.startsWith("https://") || target.startsWith("http://") -> target
            target.startsWith("/") -> APPLE_API_ORIGIN + target
            else -> APPLE_API_ORIGIN + "/" + target
        }
        val parsed = absolute.toHttpUrlOrNull()
            ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Apple Music request path is malformed")
        val builder = parsed.newBuilder()
            .scheme("https")
            .host(API_HOST)
            .port(HTTPS_PORT)
            .fragment(null)
        for ((key, value) in params) {
            if (key.isEmpty() || key.length > MAX_QUERY_KEY_LENGTH || value.length > MAX_QUERY_VALUE_LENGTH) {
                throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Apple Music query parameter is malformed")
            }
            builder.setQueryParameter(key, value)
        }
        // The web player always sends its language; responses change shape without it.
        if ("l" !in params && parsed.queryParameter("l") == null) {
            builder.addQueryParameter("l", DEFAULT_LANGUAGE)
        }
        return builder.build()
    }

    private fun requiresUserToken(url: HttpUrl): Boolean {
        val path = url.encodedPath
        return path == ACCOUNT_ROOT_PATH || path.startsWith(ACCOUNT_ROOT_PATH + "/")
    }

    /** Cancellation owns the socket until the body has been consumed, so a killed caller stops the read. */
    private suspend fun exchange(request: Request, transport: OkHttpClient = client): RawResponse =
        suspendCancellableCoroutine { continuation ->
            val call = transport.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, error: IOException) {
                    if (continuation.isActive) continuation.resumeWithException(networkFailure(error))
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val raw = response.use { active ->
                            if (!continuation.isActive) throw CancellationException("Apple Music request ended")
                            val body = active.body
                            val source = body.source()
                            if (body.contentLength() > MAX_RESPONSE_BYTES ||
                                source.request(MAX_RESPONSE_BYTES + 1L)) {
                                throw SourceException(
                                    SourceErrorCode.INVALID_RESPONSE,
                                    "Apple Music response exceeded its size limit",
                                )
                            }
                            RawResponse(active.code, source.readUtf8())
                        }
                        continuation.resume(raw) { _, _, _ -> }
                    } catch (error: Throwable) {
                        if (continuation.isActive) continuation.resumeWithException(
                            if (error is IOException && error !is SourceException) networkFailure(error)
                            else error,
                        )
                    }
                }
            })
        }

    /** Messages carry the status code only: a response body is remote data, not host copy. */
    private fun interpret(url: HttpUrl, method: String, raw: RawResponse, startedAt: Long): JsonObject {
        // Path, query and elapsed time only: they carry no credential, and without them neither a rejected
        // endpoint nor a slow one leaves a trace in the diagnostic log.
        val elapsedMs = (System.nanoTime() - startedAt) / NANOS_PER_MILLI
        Timber.tag(TAG).d("%s %s?%s -> %d in %dms", method, url.encodedPath, url.encodedQuery, raw.code, elapsedMs)
        return interpretResponse(method, raw)
    }

    private fun interpretResponse(method: String, raw: RawResponse): JsonObject {
        return when {
            raw.code == 204 && method != METHOD_GET -> JsonObject()
            raw.code in 200..299 -> parse(raw.text)
            raw.code == HTTP_UNAUTHORIZED || raw.code == HTTP_FORBIDDEN -> throw SourceException(
                SourceErrorCode.AUTH_EXPIRED,
                "Apple Music session was rejected (${raw.code})",
            )
            raw.code == HTTP_NOT_FOUND || raw.code == HTTP_GONE -> throw SourceException(
                SourceErrorCode.NOT_FOUND,
                "Apple Music resource is gone (${raw.code})",
            )
            else -> throw SourceException(
                SourceErrorCode.UNAVAILABLE,
                "Apple Music request failed (${raw.code})",
            )
        }
    }

    private fun parse(text: String): JsonObject = try {
        JsonParser.parseString(text).takeIf { it.isJsonObject }?.asJsonObject
            ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Apple Music returned no JSON object")
    } catch (error: JsonParseException) {
        throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Apple Music returned malformed JSON")
    }

    private fun networkFailure(error: IOException): SourceException = SourceException(
        if (error is InterruptedIOException) SourceErrorCode.TIMEOUT else SourceErrorCode.NETWORK,
    )

    private data class RawResponse(val code: Int, val text: String)

    /** The first account storefront the session resolved; null until the account answers. */
    @Volatile
    private var accountStorefront: String? = null

    private companion object {
        const val TAG = "AppleMusic"
        const val STOREFRONT_PATH = "/v1/me/storefront"
        const val STOREFRONT_PLATFORM = "web"
    }
}

internal const val APPLE_MUSIC_HOST = "music.apple.com"
internal const val APPLE_MUSIC_ORIGIN = "https://music.apple.com"
internal const val APPLE_MUSIC_USER_AGENT = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) " +
    "AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.4 Safari/605.1.15"
internal const val APPLE_API_ORIGIN = "https://amp-api.music.apple.com"
/**
 * The sign-in route is storefront scoped: \"/login\" without a storefront answers 302 -> /{storefront},
 * which lands the WebView on the storefront home page with no form at all.
 */
internal fun appleMusicLoginUrl(storefront: String): String =
    APPLE_MUSIC_ORIGIN + "/" + storefront.trim().lowercase(java.util.Locale.ROOT) + "/login"

private const val API_HOST = "amp-api.music.apple.com"
private const val HTTPS_PORT = 443
private const val CONNECT_TIMEOUT_SECONDS = 10L
private const val READ_TIMEOUT_SECONDS = 20L
private const val MAX_RESPONSE_BYTES = 8L * 1024L * 1024L
private const val MAX_PATH_LENGTH = 4096
private const val MAX_QUERY_KEY_LENGTH = 64
private const val MAX_QUERY_VALUE_LENGTH = 2048
private const val NANOS_PER_MILLI = 1_000_000L
private const val HTTP_UNAUTHORIZED = 401
private const val HTTP_FORBIDDEN = 403
private const val HTTP_NOT_FOUND = 404
private const val HTTP_GONE = 410
private const val METHOD_GET = "GET"
private const val METHOD_POST = "POST"
private const val METHOD_DELETE = "DELETE"
private const val ACCOUNT_ROOT_PATH = "/v1/me"
private const val ACCOUNT_PATH = "/v1/me/account"
private const val PROFILE_PATH = "/v1/me"
private const val DEFAULT_LANGUAGE = "en-US"
internal const val FALLBACK_STOREFRONT = "us"
private val LICENSE_HOSTS = setOf(
    "play.itunes.apple.com", "play.music.apple.com", "play-edge.itunes.apple.com", "linear.tv.apple.com",
)
private val WEB_LICENSE_URL =
    "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/acquireWebPlaybackLicense".toHttpUrl()

internal fun stationLicenseUrl(server: String): HttpUrl? {
    val url = server.toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.port != HTTPS_PORT || url.username.isNotEmpty() || url.password.isNotEmpty()) return null
    return when {
        url.host in LICENSE_HOSTS -> url
        url.host == "api.music.apple.com" && url.encodedPath.startsWith("/v1/play/") -> url
        // Discard unrecognized Apple aliases entirely. Never send account headers to an alias
        // or copy its path or query into the fixed web playback endpoint.
        url.host.endsWith(".apple.com") -> WEB_LICENSE_URL
        else -> null
    }
}

internal fun Request.withStationHeaders(user: String): Request = newBuilder()
    .header(if (method == METHOD_GET) "Media-User-Token" else "X-Apple-Music-User-Token", user)
    .header("Content-Type", "application/json")
    .build()

private val ALLOWED_HOSTS = setOf(API_HOST, APPLE_MUSIC_HOST)
private val STOREFRONT_SHAPE = Regex("[a-z]{2}")
private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
