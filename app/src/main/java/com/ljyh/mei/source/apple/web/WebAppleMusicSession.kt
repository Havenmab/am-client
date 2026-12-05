package com.ljyh.mei.source.apple.web

import android.content.Intent
import android.webkit.CookieManager
import androidx.activity.ComponentActivity
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.apple.AppleMusicSession
import com.ljyh.mei.source.apple.AppleMusicSessionState
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/**
 * The real web sign-in: an in-app WebView session against music.apple.com, whose media user token is
 * the only credential the host ever ends up holding — and it stays inside this seam.
 *
 * [state] starts at [AppleMusicSessionState.SignedOut] because it is read synchronously from
 * [com.ljyh.mei.source.apple.AppleMusicProvider.status]; the stored token is restored right after
 * construction on an IO scope, so a cold launch flips to signed-in without blocking the main thread.
 */
@Singleton
class WebAppleMusicSession @Inject constructor(
    private val credentials: AppleMusicCredentials,
    private val http: AppleMusicHttp,
) : AppleMusicSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow<AppleMusicSessionState>(AppleMusicSessionState.SignedOut)

    /** Bumped by every explicit change, so a slow restore cannot flip the state behind the user. */
    private val generation = AtomicInteger()

    override val state: StateFlow<AppleMusicSessionState> = mutableState.asStateFlow()

    override val current: AppleMusicSessionState get() = mutableState.value

    init {
        scope.launch { restore() }
    }

    /** Hands the WebView to the login page and returns: the host keys everything off [state] instead. */
    override suspend fun signIn(host: ComponentActivity) {
        host.startActivity(Intent(host, AppleMusicLoginActivity::class.java))
    }

    /** Nothing about the account may survive a sign-out: token, cached profile and the WebView cookies. */
    override suspend fun signOut() {
        generation.incrementAndGet()
        try {
            // A failed clear must not leave the WebView logged in as well, so the cookies go regardless.
            credentials.clear()
        } finally {
            clearAppleCookies()
        }
        mutableState.value = AppleMusicSessionState.SignedOut
        Timber.tag(TAG).d("Apple Music signed out")
    }

    /** Called by the login page once the WebView holds a media user token. */
    suspend fun completeSignIn(mediaUserToken: String) {
        generation.incrementAndGet()
        val token = normalizeMediaUserToken(mediaUserToken) ?: throw SourceException(
            SourceErrorCode.INVALID_RESPONSE,
            "Apple Music sign-in produced no usable token",
        )
        credentials.store(token)
        // The revision is a digest: host caches get a stable account key without seeing the token.
        mutableState.value = AppleMusicSessionState.SignedIn(credentialRevision(token))
        // The account lookup only labels the screen; losing it must never undo a successful sign-in.
        val summary = try {
            http.accountSummary()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).d("Apple Music account lookup failed (%s)", error.javaClass.simpleName)
            null
        } ?: return
        credentials.updateProfile(summary.displayName, summary.storefront)
        Timber.tag(TAG).d(
            "Apple Music signed in (storefront=%s, subscription=%s)",
            summary.storefront,
            summary.subscriptionActive,
        )
    }

    suspend fun isSignedIn(): Boolean = current is AppleMusicSessionState.SignedIn

    /** Catalog reads need a storefront even before the account lookup lands. */
    suspend fun storefront(): String = http.storefront()

    private suspend fun restore() {
        val started = generation.get()
        val token = try {
            credentials.mediaUserToken()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).d("Apple Music credentials could not be read (%s)", error.javaClass.simpleName)
            null
        } ?: return
        // A sign-out or a newer sign-in that landed while the store was being read wins over the restore.
        if (generation.get() != started) return
        mutableState.value = AppleMusicSessionState.SignedIn(credentialRevision(token))
        Timber.tag(TAG).d("Apple Music session restored (%s)", tokenPresence(token))
    }

    /**
     * CookieManager has no cross-version "delete all" API, so every cookie is expired by name, which
     * is the documented way to drop the web session the WebView would otherwise resume.
     */
    private suspend fun clearAppleCookies() = withContext(Dispatchers.IO) {
        val manager = CookieManager.getInstance()
        manager.setAcceptCookie(true)
        for (entry in manager.getCookie(APPLE_MUSIC_ORIGIN).orEmpty().split(';')) {
            val name = entry.trim().substringBefore('=', "").trim()
            if (name.isEmpty()) continue
            manager.setCookie(APPLE_MUSIC_ORIGIN, name + "=; Max-Age=0; Path=/")
        }
        manager.flush()
    }

    private companion object {
        const val TAG = "AppleMusic"
    }
}
