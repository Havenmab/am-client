package com.ljyh.mei.source.apple

/**
 * The only session facts the host may know. Credentials stay inside the seam implementation, so the
 * host can key caches and account-scoped work on [SignedIn.revision] without ever seeing secrets.
 */
sealed interface AppleMusicSessionState {
    data object SignedOut : AppleMusicSessionState

    data class SignedIn(val revision: String) : AppleMusicSessionState
}
