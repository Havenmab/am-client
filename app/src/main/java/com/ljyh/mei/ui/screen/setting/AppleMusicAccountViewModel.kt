package com.ljyh.mei.ui.screen.setting

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.apple.AppleMusicSessionState
import com.ljyh.mei.source.apple.engine.NativeAppleMusicSession
import com.ljyh.mei.source.apple.engine.NativeSignInState
import com.ljyh.mei.source.core.ProviderRegistry
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import timber.log.Timber

/**
 * Public because [AppleMusicAccountViewModel] surfaces it through a public property; Compose reads it.
 *
 * [phase] drives the form: the native sign-in needs an Apple ID and a password, then maybe a six-digit
 * code, and the screen cannot infer which step it is on from the signed-in flag alone.
 */
data class AppleMusicAccountState(
    val signedIn: Boolean = false,
    val phase: NativeSignInState = NativeSignInState.Idle,
    val isBusy: Boolean = false,
    val error: SourceErrorCode? = null,
)

@HiltViewModel
class AppleMusicAccountViewModel @Inject constructor(
    private val session: NativeAppleMusicSession,
    private val registry: ProviderRegistry,
) : ViewModel() {
    private val busy = MutableStateFlow(false)
    private val failure = MutableStateFlow<SourceErrorCode?>(null)

    val state: StateFlow<AppleMusicAccountState> =
        combine(session.state, session.signInState, busy, failure) { sessionState, phase, isBusy, error ->
            AppleMusicAccountState(
                signedIn = sessionState is AppleMusicSessionState.SignedIn,
                phase = phase,
                isBusy = isBusy,
                // A failed attempt is reported by the flow itself; the extra slot covers a thrown call.
                error = if (phase is NativeSignInState.Failed) phase.code else error,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), currentState())

    /**
     * The provider reports its status from the session, so the registry is republished from the session
     * itself rather than from each call: a native sign-in finishes on a worker thread.
     */
    init {
        viewModelScope.launch {
            session.state.drop(1).collect { registry.refresh() }
        }
    }

    /** Starts the native sign-in; it returns when Apple either asks for a code or the attempt is over. */
    fun signIn(email: String, password: String) = changeSession { session.startSignIn(email, password) }

    fun submitCode(code: String) = changeSession { session.submitCode(code) }

    fun signOut() = changeSession { session.signOut() }

    /** Drops a finished attempt so the form can be used again after a rejection. */
    fun dismissFailure() {
        failure.value = null
    }

    private fun changeSession(block: suspend () -> Unit) {
        if (busy.value) return
        viewModelScope.launch {
            busy.value = true
            failure.value = null
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Timber.tag("AppleMusicAccount").d(failed, "Apple Music session change failed")
            } finally {
                busy.value = false
                registry.refresh()
            }
        }
    }

    private fun currentState() = AppleMusicAccountState(
        signedIn = session.current is AppleMusicSessionState.SignedIn,
        phase = session.signInState.value,
        isBusy = busy.value,
        error = failure.value,
    )
}
