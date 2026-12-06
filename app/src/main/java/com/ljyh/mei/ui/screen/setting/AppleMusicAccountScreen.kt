package com.ljyh.mei.ui.screen.setting

import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ljyh.mei.R
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import io.github.neoruaa.glasmio.ui.GlasmioListRow

/** Public because the navigation tables live in [com.ljyh.mei.ui.screen.NavigationBuilder]. */
@Composable
fun AppleMusicAccountScreen(viewModel: AppleMusicAccountViewModel = hiltViewModel()) {
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val state by viewModel.state.collectAsStateWithLifecycle()

    MeiloXPinnedListPage(
        title = stringResource(R.string.apple_music_account),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
    ) {
        item {
            SettingsGroupedList {
                GlasmioListRow(
                    title = stringResource(R.string.apple_music_account_status),
                    detail = stringResource(
                        if (state.signedIn) R.string.apple_music_account_signed_in
                        else R.string.apple_music_account_signed_out,
                    ),
                    showDisclosure = false,
                )
                GlasmioListRow(
                    title = stringResource(R.string.apple_music_account_profile),
                    subtitle = stringResource(
                        if (state.signedIn) R.string.apple_music_account_profile_pending
                        else R.string.apple_music_account_profile_unavailable,
                    ),
                    showDisclosure = false,
                )
            }
        }
        if (state.signedIn) {
            item {
                SettingsGroupedList {
                    GlasmioListRow(
                        title = stringResource(R.string.apple_music_account_sign_out),
                        systemName = "person.crop.circle",
                        enabled = !state.isBusy,
                        showDisclosure = false,
                        onClick = viewModel::signOut,
                    )
                }
            }
        } else {
            // The native sign-in owns its own steps, so the form is shown instead of an activity launch.
            item {
                AppleMusicSignInForm(
                    phase = state.phase,
                    enabled = !state.isBusy,
                    onSignIn = viewModel::signIn,
                    onSubmitCode = viewModel::submitCode,
                )
            }
        }
        if (state.error != null) {
            item {
                Text(
                    stringResource(state.error.messageRes()),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
    }
}

/** Only the codes the sign-in flow can produce are named; anything else uses the generic copy. */
private fun SourceErrorCode?.messageRes(): Int = when (this) {
    SourceErrorCode.AUTH_REQUIRED -> R.string.apple_music_account_error_auth
    SourceErrorCode.VERIFICATION_REQUIRED -> R.string.apple_music_account_error_code
    SourceErrorCode.NETWORK, SourceErrorCode.TIMEOUT -> R.string.apple_music_account_error_network
    SourceErrorCode.UNAVAILABLE -> R.string.apple_music_account_error_engine
    SourceErrorCode.AUTH_EXPIRED -> R.string.apple_music_account_error_token
    else -> R.string.apple_music_account_error
}
