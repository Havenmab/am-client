package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.source.apple.engine.NativeSignInState

/**
 * The Apple ID form the native sign-in needs: StoreServices exchanges the account's own credentials for
 * the session that FairPlay keys are issued against (docs/cadence-engine-integration.md §4), and asks for
 * a six-digit code when the account has a second factor.
 *
 * Stateless apart from the fields it owns: the phase and the callbacks come from the view model.
 */
@Composable
internal fun AppleMusicSignInForm(
    phase: NativeSignInState,
    enabled: Boolean,
    onSignIn: (String, String) -> Unit,
    onSubmitCode: (String) -> Unit,
) {
    var appleId by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    val awaitingCode = phase == NativeSignInState.AwaitingCode

    Column(modifier = Modifier.padding(horizontal = 16.dp)) {
        if (awaitingCode) {
            Text(
                stringResource(R.string.apple_music_account_awaiting_code),
                style = MaterialTheme.typography.bodySmall,
            )
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.filter(Char::isDigit).take(CODE_LENGTH) },
                label = { Text(stringResource(R.string.apple_music_account_verification_code)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(
                onClick = { onSubmitCode(code) },
                enabled = enabled && code.length == CODE_LENGTH,
            ) {
                Text(stringResource(R.string.apple_music_account_verify))
            }
        } else {
            OutlinedTextField(
                value = appleId,
                onValueChange = { appleId = it },
                label = { Text(stringResource(R.string.apple_music_account_apple_id)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text(stringResource(R.string.apple_music_account_password)) },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth(),
            )
            TextButton(
                onClick = { onSignIn(appleId, password) },
                enabled = enabled && appleId.isNotBlank() && password.isNotEmpty() &&
                    phase != NativeSignInState.SigningIn,
            ) {
                Text(
                    stringResource(
                        if (phase == NativeSignInState.SigningIn) R.string.apple_music_account_signing_in
                        else R.string.apple_music_account_sign_in,
                    ),
                )
            }
        }
    }
}

/** Apple's second factor is six digits; the field keeps the rest of the input out. */
private const val CODE_LENGTH = 6
