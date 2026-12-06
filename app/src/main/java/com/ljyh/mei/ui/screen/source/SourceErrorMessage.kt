package com.ljyh.mei.ui.screen.source

import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.ljyh.mei.R
import com.ljyh.mei.source.api.SourceErrorCode

/** Maps a source error code to the message shown in list rows and dialogs. */
@Composable
internal fun sourceErrorMessage(code: SourceErrorCode?): String = stringResource(sourceErrorResource(code))

@StringRes
internal fun sourceErrorResource(code: SourceErrorCode?): Int = when (code) {
    SourceErrorCode.AUTH_REQUIRED, SourceErrorCode.AUTH_EXPIRED -> R.string.source_auth_error
    SourceErrorCode.TIMEOUT -> R.string.source_timeout_error
    SourceErrorCode.UNSUPPORTED -> R.string.source_unsupported_error
    SourceErrorCode.INCOMPATIBLE_DEVICE -> R.string.source_incompatible_device_error
    SourceErrorCode.MISSING_PROVIDER -> R.string.source_missing_error
    SourceErrorCode.NOT_FOUND, SourceErrorCode.UNAVAILABLE -> R.string.source_no_audio_error
    SourceErrorCode.AMBIGUOUS_MATCH -> R.string.source_ambiguous_error
    SourceErrorCode.INVALID_RESPONSE, SourceErrorCode.PLUGIN -> R.string.source_invalid_error
    else -> R.string.source_generic_error
}
