package com.ljyh.mei.source.apple

import androidx.activity.ComponentActivity
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-memory session for M1. The real login (web credentials, token isolation) belongs to the seam
 * owner; this stand-in only has to drive [AppleMusicProvider.status] and cache invalidation.
 *
 * Exactly one instance is owned by [FakeAppleMusicBackend]: DI must derive the bound
 * [AppleMusicSession] from that backend's [AppleMusicBackend.session] instead of creating a second
 * one, otherwise the settings screen would sign in a session the provider never reads.
 */
class FakeAppleMusicSession : AppleMusicSession {
    private val mutableState =
        MutableStateFlow<AppleMusicSessionState>(AppleMusicSessionState.SignedIn(REVISION))

    override val state: StateFlow<AppleMusicSessionState> = mutableState.asStateFlow()

    override val current: AppleMusicSessionState get() = mutableState.value

    override suspend fun signIn(host: ComponentActivity) {
        mutableState.value = AppleMusicSessionState.SignedIn(REVISION)
    }

    override suspend fun signOut() {
        mutableState.value = AppleMusicSessionState.SignedOut
    }

    private companion object {
        /** A constant revision keeps fake accounts and their caches deterministic across launches. */
        const val REVISION = "fake-revision-1"
    }
}
