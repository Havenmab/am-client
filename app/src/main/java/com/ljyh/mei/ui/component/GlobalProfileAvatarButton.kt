package com.ljyh.mei.ui.component

import androidx.compose.ui.res.stringResource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import android.net.Uri
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.icons.SfIcon
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.ui.navigation.meiloxHeaderAction
import io.github.neoruaa.glasmio.scaffold.GlasmioHeaderAction
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.ui.screen.account.accountDestinations
import com.ljyh.mei.ui.screen.source.SourceProfileState
import com.ljyh.mei.ui.screen.source.SourceProfileViewModel
import com.ljyh.mei.ui.screen.source.LibraryShareArtwork
import com.ljyh.mei.ui.screen.source.LibraryShareAsyncImage
import com.ljyh.mei.ui.screen.source.LibraryShareContent
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun globalProfileHeaderAction(): GlasmioHeaderAction = globalProfileHeaderAction(null)

@Composable
internal fun globalProfileHeaderAction(shareContent: LibraryShareContent?): GlasmioHeaderAction {
    val sourceViewModel: SourceProfileViewModel = hiltViewModel(LocalActivity.current as ComponentActivity)
    val profile by sourceViewModel.state.collectAsState()
    return meiloxHeaderAction(
        key = "account",
        visualKey = listOf(profile.providerId, profile.account?.ref, profile.account?.avatarUrl),
        contentDescription = profile.account?.displayName ?: profile.providerName.ifBlank { stringResource(R.string.settings_account) },
        enabled = profile.providerId.isNotBlank() && profile.providerId != ProviderIds.LOCAL,
        onClick = sourceProfileClick(sourceViewModel, profile.providerId),
        overflowSystemName = "person.crop.circle",
    ) { SourceProfileImage(profile, shareContent) }
}

/** Shared account entry shown on every primary tab's pinned navigation bar. */
@Composable
fun GlobalProfileAvatarButton(modifier: Modifier = Modifier) {
    val sourceViewModel: SourceProfileViewModel = hiltViewModel(LocalActivity.current as ComponentActivity)
    val profile by sourceViewModel.state.collectAsState()
    GlasmioIconButton(
        modifier = modifier,
        enabled = profile.providerId.isNotBlank() && profile.providerId != ProviderIds.LOCAL,
        onClick = sourceProfileClick(sourceViewModel, profile.providerId),
    ) { SourceProfileImage(profile) }
}

@Composable
internal fun sourceProfileClick(viewModel: SourceProfileViewModel, providerId: String): () -> Unit {
    val nav = LocalNavController.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var pending by remember { mutableStateOf<Job?>(null) }
    return open@{
        if (pending?.isActive == true) return@open
        val origin = nav.backStack.lastOrNull()
        pending = scope.launch {
            val feedback = launch {
                delay(300)
                if (nav.backStack.lastOrNull() === origin) {
                    android.widget.Toast.makeText(context, R.string.account_profile_loading, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
            val profile = try {
                viewModel.awaitAccountEntry(providerId)
            } finally {
                feedback.cancel()
            } ?: return@launch
            if (nav.backStack.lastOrNull() !== origin) return@launch
            if (profile.error != null) viewModel.refresh()
            val screen = sourceProfileFeatureScreen(profile)
            if (screen != null) screen.navigate(nav) { addQuery("providerId", Uri.encode(providerId)) }
            else Screen.SourceAccount.navigate(nav) { addPath(Uri.encode(providerId)) }
        }
    }
}

internal fun sourceProfileFeatureScreen(profile: SourceProfileState): Screen? = when {
    profile.account != null && Screen.AccountHome in
        accountDestinations(profile.providerId, profile.featureRoutes, profile.features) -> Screen.AccountHome
    profile.account == null && !profile.loading &&
        (profile.error == null || profile.error == SourceErrorCode.AUTH_REQUIRED || profile.error == SourceErrorCode.AUTH_EXPIRED) &&
        "account/login" in profile.featureRoutes &&
        setOf("webLogin", "loginWithMobilePassword", "requestMobileSmsCode", "loginWithMobileSms")
            .all { it in profile.features["login"].orEmpty() } -> Screen.NeteaseLogin
    else -> null
}

@Composable
private fun SourceProfileImage(profile: SourceProfileState, shareContent: LibraryShareContent? = null) {
    if (shareContent != null) DisposableEffect(shareContent) {
        shareContent.mountedProfileImages++
        onDispose { shareContent.mountedProfileImages-- }
    }
    Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        val avatar = profile.account?.avatarUrl.orEmpty()
        if (avatar.isBlank()) SfIcon("person.crop.circle", null, Modifier.requiredSize(27.dp), size = 27.dp)
        else LibraryShareAsyncImage(avatar, profile.account?.displayName,
            modifier = Modifier.requiredSize(36.dp).clip(CircleShape),
            artwork = shareContent?.let { LibraryShareArtwork(it, "profile-avatar") })
    }
}
