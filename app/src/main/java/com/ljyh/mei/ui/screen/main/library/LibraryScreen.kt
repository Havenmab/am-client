package com.ljyh.mei.ui.screen.main.library

import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ljyh.mei.R
import com.ljyh.mei.source.api.LibraryCapability
import com.ljyh.mei.source.api.LibraryCollection
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.ContentFeature
import com.ljyh.mei.ui.navigation.LibraryPage
import com.ljyh.mei.ui.navigation.MeiloXLoadingPage
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.screen.search.SourceSearchViewModel
import com.ljyh.mei.ui.screen.source.SourceLibraryScreen
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow

internal fun resolveLibraryDefaultPage(
    value: String,
    enabledFeatures: Set<ContentFeature>,
): LibraryPage? {
    val page = LibraryPage.entries.firstOrNull { it.name == value } ?: return null
    return page.takeIf { it.requiredFeature == null || it.requiredFeature in enabledFeatures }
}

@Composable
fun LibraryScreen(
    isNavigationTab: Boolean = false,
    category: LibraryPage? = null,
    sourceViewModel: SourceSearchViewModel = hiltViewModel(key = "source-browse-choice"),
) {
    val providerId by sourceViewModel.browseProviderId.collectAsState()
    val providers by sourceViewModel.providers.collectAsState()
    // The artists page reads LibraryCollection.FOLLOWED_ARTISTS, which the router rejects unless the
    // current source declares it; without the collection the page would have nothing to show.
    val artistsSupported = (providers.firstOrNull { it.id == providerId } as? LibraryCapability)
        ?.collections?.contains(LibraryCollection.FOLLOWED_ARTISTS) == true
    val nav = LocalNavController.current
    when {
        providerId.isBlank() -> MeiloXLoadingPage(
            title = stringResource(category?.titleRes ?: R.string.app_tab_library),
            onNavigateBack = if (isNavigationTab) null else ({ nav.navigateUp() }),
        )
        category == null -> LibraryRootPage(isNavigationTab = isNavigationTab)
        category == LibraryPage.Downloads -> SourceLibraryScreen(isNavigationTab = isNavigationTab, category = category)
        category == LibraryPage.Artists && artistsSupported -> SourceLibraryScreen(
            isNavigationTab = isNavigationTab,
            initialCollection = LibraryCollection.FOLLOWED_ARTISTS,
            category = category,
        )
        category == LibraryPage.Songs || category == LibraryPage.Playlists || category == LibraryPage.Albums -> {
            SourceLibraryScreen(isNavigationTab = isNavigationTab, initialCollection = when (category) {
                LibraryPage.Songs -> LibraryCollection.LIKED_TRACKS
                LibraryPage.Playlists -> LibraryCollection.SAVED_PLAYLISTS
                LibraryPage.Albums -> LibraryCollection.SAVED_ALBUMS
                else -> null
            }, category = category)
        }
        category == LibraryPage.History -> com.ljyh.mei.ui.screen.history.HistoryScreen(isNavigationTab = isNavigationTab)
        else -> MeiloXPinnedListPage(
            title = stringResource(category?.titleRes ?: R.string.app_tab_library),
            bottomPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding(),
            onNavigateBack = if (isNavigationTab) null else ({ nav.navigateUp() }),
        ) {
            item("source-library-unsupported") { GlasmioGroupedList {
                GlasmioListRow(title = "此音源暂不支持这项功能", showTopSeparator = false, showDisclosure = false)
            } }
        }
    }
}
