package com.ljyh.mei.ui.screen.setting

import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.apple.AppleMusicSession
import com.ljyh.mei.source.apple.AppleMusicSessionState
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
 */
data class AppleMusicAccountState(
    val signedIn: Boolean = false,
    val isBusy: Boolean = false,
    val error: SourceErrorCode? = null,
)

@HiltViewModel
class AppleMusicAccountViewModel @Inject constructor(
    private val session: AppleMusicSession,
    private val registry: ProviderRegistry,
) : ViewModel() {
    private val busy = MutableStateFlow(false)
    private val failure = MutableStateFlow<SourceErrorCode?>(null)

    val state: StateFlow<AppleMusicAccountState> =
        combine(session.state, busy, failure) { sessionState, isBusy, error ->
            AppleMusicAccountState(
                signedIn = sessionState is AppleMusicSessionState.SignedIn,
                isBusy = isBusy,
                error = error,
            )
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), currentState())

    /**
     * The web sign-in finishes on another activity, so signIn returns before the session flips. Every
     * screen keys off ProviderRegistry.revision, therefore the registry is republished from the
     * session itself rather than from this call.
     */
    init {
        viewModelScope.launch {
            session.state.drop(1).collect { registry.refresh() }
        }
    }

    fun signIn(host: ComponentActivity) = changeSession { session.signIn(host) }

    fun signOut() = changeSession { session.signOut() }

    /** The provider reports its status from the session, so the registry must republish after every change. */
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
                failure.value = (failed as? SourceException)?.code ?: SourceErrorCode.UNAVAILABLE
                Timber.tag("AppleMusicAccount").d(failed, "Apple Music session change failed")
            } finally {
                busy.value = false
                registry.refresh()
            }
        }
    }

    private fun currentState() = AppleMusicAccountState(
        signedIn = session.current is AppleMusicSessionState.SignedIn,
        isBusy = busy.value,
        error = failure.value,
    )
}
