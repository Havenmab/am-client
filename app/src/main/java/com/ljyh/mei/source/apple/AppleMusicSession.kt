package com.ljyh.mei.source.apple

import androidx.activity.ComponentActivity
import kotlinx.coroutines.flow.StateFlow

/**
 * The host-visible half of the login seam. The implementation owns the credentials and the actual
 * sign-in flow; the host only observes [state] and asks for [signIn] or [signOut].
 *
 * [signIn] receives the hosting activity because a login flow may need its own UI surface.
 */
interface AppleMusicSession {
    val state: StateFlow<AppleMusicSessionState>

    /** `MusicProvider.status` is read synchronously, so a collector must not be required. */
    val current: AppleMusicSessionState

    suspend fun signIn(host: ComponentActivity)

    suspend fun signOut()
}
