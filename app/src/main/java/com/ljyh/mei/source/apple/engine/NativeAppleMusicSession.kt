package com.ljyh.mei.source.apple.engine

import androidx.activity.ComponentActivity
import app.cadence.backend.engine.media.NativeWrapper
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.apple.AppleMusicSession
import com.ljyh.mei.source.apple.AppleMusicSessionState
import com.ljyh.mei.source.apple.web.AppleMusicCredentials
import com.ljyh.mei.source.apple.web.AppleMusicHttp
import com.ljyh.mei.source.apple.web.credentialRevision
import com.ljyh.mei.source.apple.web.normalizeMediaUserToken
import com.ljyh.mei.source.apple.web.tokenPresence
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber

/**
 * Apple Music sign-in through Apple's own StoreServices libraries, which is the only credential the
 * FairPlay key exchange accepts (docs/cadence-engine-integration.md §4): the account session they keep
 * in the app's private directory is what `/music/fps` authenticates, and the media user token the host
 * needs for amp-api is minted from that session afterwards.
 *
 * The flow takes three steps and tens of seconds, so it cannot be a host activity: the account screen
 * collects the Apple ID, the password and the second-factor code, and this class owns the state machine
 * around the blocking native calls. Only one attempt may be in flight, which [singleFlight] enforces.
 */
@Singleton
class NativeAppleMusicSession @Inject constructor(
    private val engine: CadenceEngine,
    private val credentials: AppleMusicCredentials,
    private val http: AppleMusicHttp,
) : AppleMusicSession {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val singleFlight = Mutex()
    private val mutableSession = MutableStateFlow<AppleMusicSessionState>(AppleMusicSessionState.SignedOut)
    private val mutableSignIn = MutableStateFlow<NativeSignInState>(NativeSignInState.Idle)

    /** The blocking `NativeWrapper.login()` call, held so a submitted code can wait for its answer. */
    private var loginJob: Deferred<Boolean>? = null

    override val state: StateFlow<AppleMusicSessionState> = mutableSession.asStateFlow()

    override val current: AppleMusicSessionState get() = mutableSession.value

    /** What the account screen renders: idle, signing in, waiting for a code, done or failed. */
    val signInState: StateFlow<NativeSignInState> = mutableSignIn.asStateFlow()

    init {
        // The engine's own files outlive a process, so a cold launch can report the session before the
        // account screen is ever opened. It reads a file, never the network, and never blocks the main thread.
        scope.launch { restore() }
    }

    /**
     * The seam's activity-based entry point does not apply: StoreServices needs an Apple ID and a
     * password, which only the account screen can collect, so [startSignIn] is the real entry point.
     */
    override suspend fun signIn(host: ComponentActivity) {
        throw SourceException(SourceErrorCode.UNAVAILABLE, "Use the Apple Music account screen to sign in")
    }

    /**
     * Exchanges the credentials for a StoreServices session. Returns once the attempt either needs a
     * second-factor code ([signInState] becomes [NativeSignInState.AwaitingCode]) or is done; the outcome
     * is reported through [signInState], not an exception, because the screen is the only caller.
     */
    suspend fun startSignIn(email: String, password: String) = locked {
        if (mutableSignIn.value == NativeSignInState.SigningIn ||
            mutableSignIn.value == NativeSignInState.AwaitingCode
        ) {
            return@locked
        }
        val appleId = email.trim()
        if (appleId.isEmpty() || password.isEmpty()) {
            mutableSignIn.value = NativeSignInState.Failed(SourceErrorCode.AUTH_REQUIRED)
            return@locked
        }
        mutableSignIn.value = NativeSignInState.SigningIn
        withContext(Dispatchers.IO) {
            try {
                if (!engine.ensureStarted()) {
                    Timber.tag(TAG).d("sign-in refused: the engine did not start")
                    mutableSignIn.value = NativeSignInState.Failed(SourceErrorCode.UNAVAILABLE)
                    return@withContext
                }
                engine.followNetwork("sign-in")
                NativeWrapper.setCredentials(appleId, password)
                // login() blocks in Apple's credential handler until the code is submitted, or returns
                // straight away when this account needs no second factor. Run it detached.
                val login = scope.async { runCatching { NativeWrapper.login() }.getOrDefault(false) }
                loginJob = login
                val deadline = System.currentTimeMillis() + SIGN_IN_TIMEOUT_MS
                while (System.currentTimeMillis() < deadline &&
                    !NativeWrapper.awaitingCode() && !login.isCompleted
                ) {
                    delay(POLL_MS)
                }
                when {
                    NativeWrapper.awaitingCode() -> mutableSignIn.value = NativeSignInState.AwaitingCode
                    login.isCompleted && login.await() -> finishSignIn()
                    else -> {
                        // Neither a prompt nor an answer: the attempt hung, which is a timeout, not a bad password.
                        loginJob = null
                        Timber.tag(TAG).d("sign-in got no answer from StoreServices")
                        mutableSignIn.value = NativeSignInState.Failed(SourceErrorCode.TIMEOUT)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                loginJob = null
                mutableSignIn.value = NativeSignInState.Failed(classify(failed))
                Timber.tag(TAG).d(failed, "Apple Music sign-in failed")
            }
        }
    }

    /** Hands the six-digit second-factor code to the pending native sign-in and waits for its answer. */
    suspend fun submitCode(code: String) = locked {
        if (mutableSignIn.value != NativeSignInState.AwaitingCode) return@locked
        val pending = loginJob ?: run {
            mutableSignIn.value = NativeSignInState.Failed(SourceErrorCode.AUTH_REQUIRED)
            return@locked
        }
        val digits = code.filter(Char::isDigit)
        if (digits.length != CODE_LENGTH) {
            mutableSignIn.value = NativeSignInState.Failed(SourceErrorCode.VERIFICATION_REQUIRED)
            return@locked
        }
        withContext(Dispatchers.IO) {
            NativeWrapper.submitCode(digits)
            val accepted = withTimeoutOrNull(CODE_TIMEOUT_MS) { pending.await() } ?: false
            // Apple's handler clears its flag once the exchange is over; a rejected code leaves it set.
            val deadline = System.currentTimeMillis() + TOKEN_WAIT_MS
            while (System.currentTimeMillis() < deadline && NativeWrapper.awaitingCode()) delay(POLL_MS)
            loginJob = null
            if (accepted) {
                finishSignIn()
            } else {
                mutableSignIn.value = NativeSignInState.Failed(SourceErrorCode.AUTH_REQUIRED)
                Timber.tag(TAG).d("StoreServices rejected the verification code")
            }
        }
    }

    /** Clears the account on this install: the engine's cached account state and the stored token. */
    override suspend fun signOut() = withContext(Dispatchers.IO) {
        locked {
            engine.resetAccountState()
            credentials.clear()
            loginJob = null
            mutableSignIn.value = NativeSignInState.Idle
            mutableSession.value = AppleMusicSessionState.SignedOut
            Timber.tag(TAG).d("Apple Music signed out")
        }
    }

    /** Reads the token Apple leaves behind after a successful sign-in and publishes the host session. */
    private suspend fun finishSignIn() {
        engine.followNetwork("after sign-in")
        val token = normalizeMediaUserToken(engine.readNativeText(MUSIC_TOKEN))
            ?: engine.mintMediaUserToken()?.let(::normalizeMediaUserToken)
        if (token == null) {
            // The account signed in but the token mint has not landed yet; asking again later is safe.
            mutableSignIn.value = NativeSignInState.Failed(SourceErrorCode.AUTH_EXPIRED)
            Timber.tag(TAG).d("sign-in completed without a media user token")
            return
        }
        val storefront = engine.readNativeText(STOREFRONT_ID).takeIf(String::isNotBlank)
        credentials.store(token, storefront = storefront)
        mutableSession.value = AppleMusicSessionState.SignedIn(credentialRevision(token))
        mutableSignIn.value = NativeSignInState.SignedIn
        // The profile only labels the account screen; losing it must never undo a successful sign-in.
        runCatching { http.accountSummary() }.onSuccess { summary ->
            credentials.updateProfile(summary.displayName, summary.storefront)
        }
        Timber.tag(TAG).d("Apple Music signed in natively (storefront=%s)", storefront ?: "unknown")
    }

    private suspend fun restore() {
        val token = normalizeMediaUserToken(engine.readNativeText(MUSIC_TOKEN)) ?: return
        credentials.store(token, storefront = engine.readNativeText(STOREFRONT_ID).takeIf(String::isNotBlank))
        mutableSession.value = AppleMusicSessionState.SignedIn(credentialRevision(token))
        Timber.tag(TAG).d("Apple Music native session restored (%s)", tokenPresence(token))
    }

    /** Runs [block] with the single-flight lock held; the block suspends, so `withLock` cannot be used. */
    private suspend fun <T> locked(block: suspend () -> T): T {
        singleFlight.lock()
        try {
            return block()
        } finally {
            singleFlight.unlock()
        }
    }

    private fun classify(failed: Throwable): SourceErrorCode = when (failed) {
        is SourceException -> failed.code
        is TimeoutCancellationException -> SourceErrorCode.TIMEOUT
        else -> SourceErrorCode.UNAVAILABLE
    }

    private companion object {
        const val TAG = "AppleMusic"
        const val MUSIC_TOKEN = "MUSIC_TOKEN"
        const val STOREFRONT_ID = "STOREFRONT_ID"
        const val CODE_LENGTH = 6
        const val POLL_MS = 200L
        const val SIGN_IN_TIMEOUT_MS = 45_000L
        const val CODE_TIMEOUT_MS = 90_000L
        const val TOKEN_WAIT_MS = 20_000L
    }
}
