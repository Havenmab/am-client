package com.ljyh.mei.source.apple.web

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.google.gson.JsonParser
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.core.publicAddressDns
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.io.InterruptedIOException
import java.net.Proxy
import java.util.Base64
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import timber.log.Timber

/**
 * Owns the developer token amp-api requires. Apple publishes it only inside the music.apple.com web
 * bundle, so it is scraped from the page's own script (integration plan §2) and cached like a session
 * cookie: in memory for fast reads and on disk so a cold launch does not re-download the bundle.
 *
 * The token is refreshed ahead of expiry, one caller at a time: the mutex is deliberately held across
 * the download so a fan-out of hundred requests turns into a single fetch instead of a stampede. Its
 * lifetime is read from the token itself (Apple's current web token is good for weeks), and a fetch is
 * never repeated within [MIN_REFRESH_INTERVAL_MS] even when the token looks expiring, so a wrong guess
 * about the lifetime cannot turn every request into a page download.
 */
@Singleton
class AppleMusicDeveloperToken @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val mutex = Mutex()
    private val client = OkHttpClient.Builder()
        .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .readTimeout(READ_TIMEOUT_SECONDS, TimeUnit.SECONDS)
        .proxy(Proxy.NO_PROXY)
        .dns(publicAddressDns)
        .retryOnConnectionFailure(false)
        // A redirect is a new socket: the allow-list must be enforced per hop, not per call.
        .addNetworkInterceptor { chain ->
            val url = chain.request().url
            if (url.scheme != "https" || url.host != APPLE_MUSIC_HOST) {
                throw SourceException(SourceErrorCode.PERMISSION_DENIED, "Apple Music host is not allowed")
            }
            chain.proceed(chain.request())
        }
        .build()

    private var cached: CachedToken? = null
    private var restored = false

    /** Returns a token that is not about to expire, downloading one when the cache cannot serve. */
    suspend fun token(): String = mutex.withLock {
        val now = System.currentTimeMillis()
        usable(now)?.let { return@withLock it }
        if (!restored) {
            cached = readStored()
            restored = true
            usable(now)?.let { return@withLock it }
        }
        fetch().value
    }

    /** Forces one download; used when amp-api rejects the cached token with 401. */
    suspend fun refresh(): String = mutex.withLock { fetch().value }

    private fun usable(now: Long): String? =
        cached?.takeIf { !it.isExpiring(now) || now - it.fetchedAt < MIN_REFRESH_INTERVAL_MS }?.value

    private suspend fun fetch(): CachedToken {
        val previous = cached
        return try {
            val value = download()
            val now = System.currentTimeMillis()
            val token = CachedToken(value, jwtExpiryMs(value) ?: (now + FALLBACK_TTL_MS), now)
            cached = token
            persist(token)
            Timber.tag(TAG).d("Apple developer token refreshed (%s)", tokenPresence(value))
            token
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            // A stale-but-present token is a better answer than failing every request while offline.
            val fallback = previous
            if (fallback != null) {
                Timber.tag(TAG).w(
                    "Apple developer token refresh failed (%s); reusing the cached one",
                    error.javaClass.simpleName,
                )
                fallback
            } else {
                if (error is SourceException) throw error
                throw SourceException(SourceErrorCode.UNAVAILABLE, "Apple developer token is unavailable")
            }
        }
    }

    private suspend fun download(): String {
        val page = fetchText(APPLE_MUSIC_ORIGIN + "/", HTML_BYTE_LIMIT)
        // A token inlined into the document is the cheapest win; the bundles are only needed otherwise.
        firstToken(page)?.let { return it }
        val script = scriptUrl(page) ?: throw SourceException(
            SourceErrorCode.UNAVAILABLE,
            "Apple Music page exposed no script bundle",
        )
        val javascript = fetchText(script, SCRIPT_BYTE_LIMIT)
        return firstToken(javascript) ?: throw SourceException(
            SourceErrorCode.UNAVAILABLE,
            "Apple Music script exposed no developer token",
        )
    }

    private fun firstToken(source: String): String? {
        val candidates = JWT.findAll(source).map { it.value }
            .filter { it.length >= MIN_TOKEN_LENGTH && TOKEN_SHAPE.matches(it) }
            .toList()
        // The web page bundle carries several JWTs; the first is the short-lived AMPWebPlay
        // player token, which amp-api rejects with 401. Prefer the first non-player (developer)
        // token, falling back to the original order when no issuer can be decoded.
        return candidates.firstOrNull { jwtIssuer(it) != PLAYER_TOKEN_ISSUER }
            ?: candidates.firstOrNull()
    }

    /**
     * The page names one entry bundle. Apple has already renamed it once (`index-legacy~hash.js` became
     * `index~hash.js`), so the whole `index*` family is matched instead of one spelling; a name change
     * used to break every request with an "invalid response" the user could not act on.
     */
    private fun scriptUrl(page: String): String? {
        val path = SCRIPT_PATHS.firstNotNullOfOrNull { it.find(page)?.value } ?: return null
        return when {
            path.startsWith("https://") -> path
            path.startsWith("/") -> APPLE_MUSIC_ORIGIN + path
            else -> APPLE_MUSIC_ORIGIN + "/" + path
        }
    }

    private suspend fun fetchText(url: String, byteLimit: Long): String {
        val parsed = url.toHttpUrlOrNull()
            ?.takeIf { it.scheme == "https" && it.host == APPLE_MUSIC_HOST }
            ?: throw SourceException(SourceErrorCode.PERMISSION_DENIED, "Apple Music host is not allowed")
        val request = Request.Builder()
            .url(parsed)
            .header("User-Agent", APPLE_MUSIC_USER_AGENT)
            .header("Accept", "text/html,application/xhtml+xml,application/javascript;q=0.9,*/*;q=0.8")
            .header("Accept-Language", "en-US")
            .get()
            .build()
        return exchange(client.newCall(request), byteLimit)
    }

    /** Cancellation owns the socket until the body has been consumed. */
    private suspend fun exchange(call: Call, byteLimit: Long): String = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, error: IOException) {
                if (continuation.isActive) continuation.resumeWithException(failure(error))
            }

            override fun onResponse(call: Call, response: Response) {
                try {
                    val text = response.use { active ->
                        if (!continuation.isActive) throw CancellationException("Apple Music token ended")
                        if (!active.isSuccessful) throw statusFailure(active.code)
                        val body = active.body
                        val source = body.source()
                        if (body.contentLength() > byteLimit || source.request(byteLimit + 1L)) {
                            throw SourceException(
                                SourceErrorCode.INVALID_RESPONSE,
                                "Apple Music token response exceeded its size limit",
                            )
                        }
                        source.readUtf8()
                    }
                    continuation.resume(text) { _, _, _ -> }
                } catch (error: Throwable) {
                    if (continuation.isActive) continuation.resumeWithException(
                        if (error is IOException && error !is SourceException) failure(error) else error,
                    )
                }
            }
        })
    }

    private fun failure(error: IOException): SourceException = SourceException(
        if (error is InterruptedIOException) SourceErrorCode.TIMEOUT else SourceErrorCode.NETWORK,
    )

    /** Neither message ever carries the response body; only the status code is host-safe. */
    private fun statusFailure(code: Int): SourceException = SourceException(
        when (code) {
            404, 410 -> SourceErrorCode.NOT_FOUND
            else -> SourceErrorCode.UNAVAILABLE
        },
        "Apple Music token request failed ($code)",
    )

    /**
     * The JWT payload is the only trustworthy source for expiry. When it cannot be decoded the token
     * is treated as short lived instead of being trusted for the rest of the day.
     */
    private fun jwtExpiryMs(token: String): Long? {
        val claims = jwtClaims(token) ?: return null
        val exp = claims.get("exp")?.takeIf { it.isJsonPrimitive }?.asLong ?: return null
        val expiresAt = exp * 1000L
        val now = System.currentTimeMillis()
        return expiresAt.takeIf { it > now && it < now + MAX_TTL_MS }
    }

    private fun jwtIssuer(token: String): String? =
        jwtClaims(token)?.get("iss")?.takeIf { it.isJsonPrimitive }?.asString

    private fun jwtClaims(token: String): com.google.gson.JsonObject? {
        val payload = token.split('.').getOrNull(1) ?: return null
        val json = try {
            String(Base64.getUrlDecoder().decode(payload), Charsets.UTF_8)
        } catch (error: IllegalArgumentException) {
            return null
        }
        return try {
            JsonParser.parseString(json).takeIf { it.isJsonObject }?.asJsonObject
        } catch (error: RuntimeException) {
            null
        }
    }

    private suspend fun readStored(): CachedToken? = try {
        val preferences = context.appleDeveloperTokenStore.data.first()
        val token = preferences[TOKEN_KEY]?.takeIf { TOKEN_SHAPE.matches(it) }
        val expiresAt = preferences[EXPIRES_AT_KEY] ?: 0L
        token?.let { CachedToken(it, expiresAt, fetchedAt = 0L) }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: IOException) {
        // A cache miss only costs one download, so it must never fail the caller.
        null
    }

    private suspend fun persist(token: CachedToken) {
        try {
            context.appleDeveloperTokenStore.edit {
                it[TOKEN_KEY] = token.value
                it[EXPIRES_AT_KEY] = token.expiresAt
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: IOException) {
            Timber.tag(TAG).d("Apple developer token cache write failed (%s)", error.javaClass.simpleName)
        }
    }

    private companion object {
        const val TAG = "AppleMusic"
        val TOKEN_KEY = stringPreferencesKey("apple_music_developer_token")
        val EXPIRES_AT_KEY = longPreferencesKey("apple_music_developer_token_expires_at")
    }
}

private data class CachedToken(val value: String, val expiresAt: Long, val fetchedAt: Long) {
    fun isExpiring(now: Long): Boolean = expiresAt - now <= REFRESH_SKEW_MS
}

private val Context.appleDeveloperTokenStore by preferencesDataStore(name = "apple_music_developer_token")

private const val CONNECT_TIMEOUT_SECONDS = 10L
private const val READ_TIMEOUT_SECONDS = 20L
private const val REFRESH_SKEW_MS = 60L * 60L * 1000L

/** Used when the token carries no readable expiry; comfortably longer than the skew, so it is not refetched at once. */
private const val FALLBACK_TTL_MS = 6L * 60L * 60L * 1000L

/** An expiry further away than this is not believed; Apple's own token is good for a couple of months. */
private const val MAX_TTL_MS = 366L * 24L * 60L * 60L * 1000L

/** The shortest time between two downloads, whatever the expiry says. */
private const val MIN_REFRESH_INTERVAL_MS = 5L * 60L * 1000L
private const val HTML_BYTE_LIMIT = 8L * 1024L * 1024L
private const val SCRIPT_BYTE_LIMIT = 16L * 1024L * 1024L
private val SCRIPT_PATHS = listOf(
    Regex("/assets/index-legacy[^/\"]*\\.js"),
    Regex("/assets/index[^/\"]*\\.js"),
)
private val JWT = Regex("eyJ[A-Za-z0-9_-]{20,}\\.[A-Za-z0-9_-]{20,}\\.[A-Za-z0-9_-]{20,}")
private val TOKEN_SHAPE = Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+")
private const val MIN_TOKEN_LENGTH = 100
/** The web player token's issuer; amp-api expects the separate developer JWT. */
private const val PLAYER_TOKEN_ISSUER = "AMPWebPlay"
