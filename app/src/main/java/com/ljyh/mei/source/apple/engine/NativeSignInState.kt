package com.ljyh.mei.source.apple.engine

import com.ljyh.mei.source.api.SourceErrorCode

/**
 * Where the native Apple ID sign-in currently is, for the account screen to render.
 *
 * The flow needs three steps in sequence (credentials, a second-factor code, the account token), and it
 * runs for tens of seconds, so the screen cannot derive its state from [com.ljyh.mei.source.apple.AppleMusicSessionState]
 * alone: that one only says signed in or out.
 */
sealed interface NativeSignInState {
    /** Nothing started, or the last attempt was abandoned. */
    data object Idle : NativeSignInState

    /** Apple ID and password are being exchanged with StoreServices. */
    data object SigningIn : NativeSignInState

    /** Apple asked for the six-digit code sent to a trusted device. */
    data object AwaitingCode : NativeSignInState

    /** The account token was minted and the session is signed in. */
    data object SignedIn : NativeSignInState

    /** The attempt ended; [code] is the host error the screen should show. */
    data class Failed(val code: SourceErrorCode) : NativeSignInState
}
