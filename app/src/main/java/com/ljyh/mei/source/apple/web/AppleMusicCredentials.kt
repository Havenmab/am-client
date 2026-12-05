package com.ljyh.mei.source.apple.web

import android.content.Context
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.IOException
import java.net.URLDecoder
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import timber.log.Timber

/**
 * The single owner of the media user token the web sign-in produces, plus the two profile fields that
 * give the host something to label the account with.
 *
 * The token is written to an app-private DataStore file in plain text and protected only by the
 * Android app sandbox, which is the same guarantee every other piece of local state here relies on.
 * Two follow-ups are still owed outside this class: keep the file out of cloud backup and device
 * transfer, and wrap the value behind an AndroidKeyStore key. Neither changes this API.
 *
 * Nothing in here may be logged: [tokenPresence] is the only thing callers may print, and it reports
 * presence and length instead of the value.
 */
@Singleton
class AppleMusicCredentials @Inject constructor(
    @ApplicationContext private val context: Context,
) {
    private val mutex = Mutex()
    private var snapshot: Snapshot? = null

    suspend fun mediaUserToken(): String? = cached().mediaUserToken

    suspend fun displayName(): String? = cached().displayName

    /** The storefront the account is registered in, for example "us". */
    suspend fun storefront(): String? = cached().storefront

    /** Persists the token produced by the in-app sign-in together with what the account endpoint said. */
    suspend fun store(token: String, displayName: String? = null, storefront: String? = null) {
        val normalized = normalizeMediaUserToken(token)
            ?: throw IllegalArgumentException("Apple Music media user token is malformed")
        mutex.withLock {
            val updated = Snapshot(
                mediaUserToken = normalized,
                displayName = displayName?.takeIf(String::isNotBlank),
                storefront = normalizeStorefront(storefront),
            )
            persist(updated)
            snapshot = updated
        }
        // Length only: the token itself must never reach a log line or a crash report.
        Timber.tag(TAG).d("Apple Music media user token stored (%s)", tokenPresence(normalized))
    }

    /** A refreshed profile must never resurrect a signed-out token, so it is a no-op without one. */
    suspend fun updateProfile(displayName: String?, storefront: String?) {
        mutex.withLock {
            val current = snapshot ?: load().also { snapshot = it }
            val token = current.mediaUserToken ?: return
            val updated = Snapshot(
                mediaUserToken = token,
                displayName = displayName?.takeIf(String::isNotBlank) ?: current.displayName,
                storefront = normalizeStorefront(storefront) ?: current.storefront,
            )
            persist(updated)
            snapshot = updated
        }
    }

    suspend fun clear() {
        mutex.withLock {
            io {
                context.appleMusicAccountStore.edit { preferences ->
                    for (key in PREFS_KEYS) preferences.remove(key)
                }
            }
            snapshot = Snapshot()
        }
        Timber.tag(TAG).d("Apple Music credentials cleared")
    }

    private suspend fun cached(): Snapshot = mutex.withLock {
        snapshot ?: load().also { snapshot = it }
    }

    private suspend fun load(): Snapshot = io {
        val preferences = context.appleMusicAccountStore.data.first()
        Snapshot(
            mediaUserToken = normalizeMediaUserToken(preferences[MEDIA_USER_TOKEN_KEY]),
            displayName = preferences[DISPLAY_NAME_KEY]?.takeIf(String::isNotBlank),
            storefront = normalizeStorefront(preferences[STOREFRONT_KEY]),
        )
    }

    private suspend fun persist(updated: Snapshot) {
        io { context.appleMusicAccountStore.edit { preferences -> preferences.write(updated) } }
    }

    private fun MutablePreferences.write(updated: Snapshot) {
        val token = updated.mediaUserToken
        if (token == null) remove(MEDIA_USER_TOKEN_KEY) else set(MEDIA_USER_TOKEN_KEY, token)
        putOrRemove(DISPLAY_NAME_KEY, updated.displayName)
        putOrRemove(STOREFRONT_KEY, updated.storefront)
    }

    private fun MutablePreferences.putOrRemove(key: Preferences.Key<String>, value: String?) {
        if (value == null) remove(key) else set(key, value)
    }

    /** DataStore failures are I/O failures; they must not surface as parse errors to the host. */
    private suspend fun <T> io(block: suspend () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: IOException) {
        throw SourceException(SourceErrorCode.NETWORK, "Apple Music credential store is unavailable")
    }

    private data class Snapshot(
        val mediaUserToken: String? = null,
        val displayName: String? = null,
        val storefront: String? = null,
    )

    private companion object {
        const val TAG = "AppleMusic"
        val MEDIA_USER_TOKEN_KEY = stringPreferencesKey("apple_music_media_user_token")
        val DISPLAY_NAME_KEY = stringPreferencesKey("apple_music_display_name")
        val STOREFRONT_KEY = stringPreferencesKey("apple_music_storefront")
        val PREFS_KEYS = listOf(MEDIA_USER_TOKEN_KEY, DISPLAY_NAME_KEY, STOREFRONT_KEY)
    }
}

/**
 * A cookie value is percent-encoded often enough that the header is decoded before validation instead
 * of storing an unusable credential.
 */
internal fun appleMediaUserToken(cookieHeader: String?): String? {
    val header = cookieHeader ?: return null
    for (entry in header.split(';')) {
        val cookie = entry.trim()
        if (!cookie.startsWith(MEDIA_USER_TOKEN_COOKIE + "=")) continue
        val raw = cookie.substringAfter('=').trim()
        val value = if ('%' in raw) {
            runCatching { URLDecoder.decode(raw, Charsets.UTF_8.name()) }.getOrDefault(raw)
        } else {
            raw
        }
        normalizeMediaUserToken(value)?.let { return it }
    }
    return null
}

/**
 * The cookie is attacker-influenced input as far as this app is concerned: anything that is not a
 * plausible token is rejected here instead of being persisted and replayed against amp-api.
 */
internal fun normalizeMediaUserToken(value: String?): String? {
    val token = value?.trim()?.takeIf { it.length in TOKEN_MIN_LENGTH..TOKEN_MAX_LENGTH } ?: return null
    return token.takeIf { TOKEN_SHAPE.matches(it) }
}

internal fun normalizeStorefront(value: String?): String? =
    value?.trim()?.lowercase()?.takeIf { STOREFRONT_SHAPE.matches(it) }

/** Log-safe credential metadata: never the token itself. */
internal fun tokenPresence(token: String?): String =
    if (token == null) "absent" else "present (len=${token.length})"

/**
 * The session revision changes whenever the account changes but is never the token itself, because it
 * travels into host caches and provider revisions that end up in diagnostics.
 */
internal fun credentialRevision(token: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.UTF_8))
    return digest.take(REVISION_BYTES).joinToString("") { (it.toInt() and 0xFF).toString(16).padStart(2, '0') }
}

private val Context.appleMusicAccountStore by preferencesDataStore(name = "apple_music_account")

private const val MEDIA_USER_TOKEN_COOKIE = "media-user-token"
private const val TOKEN_MIN_LENGTH = 40
private const val TOKEN_MAX_LENGTH = 4096
private const val REVISION_BYTES = 8
private val TOKEN_SHAPE = Regex("[A-Za-z0-9+/=_.-]+")
private val STOREFRONT_SHAPE = Regex("[a-z]{2}")
