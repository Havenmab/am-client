package com.ljyh.mei.ui.screen.setting

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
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
    // The session seam resumes the web sign-in on this activity's task.
    val activity = LocalActivity.current as? ComponentActivity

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
        item {
            SettingsGroupedList {
                GlasmioListRow(
                    title = stringResource(
                        if (state.signedIn) R.string.apple_music_account_sign_out
                        else R.string.apple_music_account_sign_in,
                    ),
                    systemName = "person.crop.circle",
                    enabled = !state.isBusy && (state.signedIn || activity != null),
                    showDisclosure = false,
                    onClick = {
                        if (state.signedIn) viewModel.signOut() else activity?.let(viewModel::signIn)
                    },
                )
            }
        }
        if (state.error != null) {
            item {
                Text(
                    stringResource(R.string.apple_music_account_error),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
            }
        }
    }
}
