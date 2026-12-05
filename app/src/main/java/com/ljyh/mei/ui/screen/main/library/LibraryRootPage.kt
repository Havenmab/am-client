package com.ljyh.mei.ui.screen.main.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ljyh.mei.R
import com.ljyh.mei.constants.DownloadsEnabledKey
import com.ljyh.mei.constants.ListeningHistoryEnabledKey
import com.ljyh.mei.source.api.LibraryCapability
import com.ljyh.mei.source.api.LibraryCollection
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.SourceStatus
import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.LibraryPage
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.ui.screen.main.library.component.EmptyState
import com.ljyh.mei.ui.screen.main.library.component.LibraryGridItem
import com.ljyh.mei.ui.screen.source.SourceContentRequest
import com.ljyh.mei.ui.screen.source.SourceContentViewModel
import com.ljyh.mei.ui.screen.source.navigateSourceContent
import com.ljyh.mei.ui.screen.source.sourceLibraryPages
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow

/** The library root keeps Apple Music's shape: category rows, then the most recently added albums. */
@Composable
internal fun LibraryRootPage(
    isNavigationTab: Boolean,
    recentViewModel: SourceContentViewModel = hiltViewModel(key = "source-library-recent"),
) {
    val nav = LocalNavController.current
    val colors = LocalGlassColors.current
    val downloadsEnabled by rememberPreference(DownloadsEnabledKey, true)
    val historyEnabled by rememberPreference(ListeningHistoryEnabledKey, true)
    val providers by recentViewModel.providers.collectAsStateWithLifecycle()
    val selectedProviderId by recentViewModel.selectedProviderId.collectAsStateWithLifecycle()
    val recent by recentViewModel.state.collectAsStateWithLifecycle()
    val provider = providers.firstOrNull { it.id == selectedProviderId }
    val collections = (provider as? LibraryCapability)?.collections.orEmpty()
    val albumsSupported = LibraryCollection.SAVED_ALBUMS in collections
    val pages = libraryRootCategoryPages(
        corePages = sourceLibraryPages(collections, downloadsEnabled),
        followedArtists = LibraryCollection.FOLLOWED_ARTISTS in collections,
        historyEnabled = historyEnabled,
    )
    // A category only becomes part of the page when its source can enumerate it; the root never
    // reads a collection the provider cannot answer for.
    LaunchedEffect(selectedProviderId, albumsSupported) {
        if (selectedProviderId.isNotBlank() && albumsSupported) {
            recentViewModel.open(SourceContentRequest.Library(LibraryCollection.SAVED_ALBUMS))
        }
    }
    val signedOut = provider?.status == SourceStatus.NEEDS_CONFIGURATION ||
        recent.error == SourceErrorCode.AUTH_REQUIRED || recent.error == SourceErrorCode.AUTH_EXPIRED
    val recentSection = when {
        provider == null -> LibraryRootRecentSection.Loading
        !albumsSupported -> LibraryRootRecentSection.Empty
        signedOut -> LibraryRootRecentSection.SignedOut
        recent.loading -> LibraryRootRecentSection.Loading
        recent.error != null -> LibraryRootRecentSection.Failed
        recent.items.isEmpty() -> LibraryRootRecentSection.Empty
        else -> LibraryRootRecentSection.Ready
    }
    val columns = ((rememberDeviceInfo().screenWidthDp - 32) / 176).coerceIn(2, 6)
    MeiloXPinnedListPage(
        title = stringResource(R.string.app_tab_library),
        bottomPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding(),
        horizontalContentPadding = 16.dp,
        showsLargeTitle = false,
        verticalArrangement = Arrangement.spacedBy(0.dp),
        onNavigateBack = if (isNavigationTab) null else ({ nav.navigateUp() }),
    ) {
        item("library-root-categories") {
            GlasmioGroupedList {
                pages.forEachIndexed { index, page ->
                    GlasmioListRow(
                        title = stringResource(page.titleRes),
                        leading = { SfIcon(page.symbol, null, tint = colors.accent) },
                        showTopSeparator = index > 0,
                        onClick = { Screen.LibraryCategory.navigate(nav) { addPath(page.name) } },
                    )
                }
            }
        }
        item("library-root-recently-added") {
            Text(
                text = stringResource(R.string.library_recently_added),
                style = IosTypography.title2,
                color = colors.content,
                modifier = Modifier.padding(top = 24.dp, bottom = 12.dp),
            )
        }
        libraryRootRecentlyAdded(
            section = recentSection,
            albums = recent.items,
            columns = columns,
            onRetry = recentViewModel::refresh,
            onOpen = { album -> navigateSourceContent(nav, album.ref) },
        )
    }
}

private enum class LibraryRootRecentSection { Loading, SignedOut, Failed, Empty, Ready }

/** Apple Music's order; a category is skipped when the source cannot list it. */
private val LIBRARY_ROOT_CATEGORY_ORDER = listOf(
    LibraryPage.Playlists,
    LibraryPage.Artists,
    LibraryPage.Albums,
    LibraryPage.Songs,
    LibraryPage.Downloads,
)

private fun libraryRootCategoryPages(
    corePages: List<LibraryPage>,
    followedArtists: Boolean,
    historyEnabled: Boolean,
): List<LibraryPage> = buildList {
    LIBRARY_ROOT_CATEGORY_ORDER.forEach { page ->
        when (page) {
            LibraryPage.Artists -> if (followedArtists) add(page)
            else -> if (page in corePages) add(page)
        }
    }
    // Listening history lives on this device, so the preference decides instead of the source.
    if (historyEnabled) add(LibraryPage.History)
}

private fun LazyListScope.libraryRootRecentlyAdded(
    section: LibraryRootRecentSection,
    albums: List<SourceItem>,
    columns: Int,
    onRetry: () -> Unit,
    onOpen: (SourceItem) -> Unit,
) {
    when (section) {
        LibraryRootRecentSection.Loading -> item("library-root-recent-loading") {
            Box(Modifier.fillMaxWidth().padding(vertical = 24.dp), contentAlignment = Alignment.Center) {
                MeiloXProgressIndicator(size = 24.dp, color = LocalGlassColors.current.accent)
            }
        }
        LibraryRootRecentSection.SignedOut -> item("library-root-recent-sign-in") {
            EmptyState(stringResource(R.string.library_sign_in), SfSymbol.PersonFilled)
        }
        LibraryRootRecentSection.Failed -> item("library-root-recent-failed") {
            GlasmioGroupedList {
                GlasmioListRow(
                    title = stringResource(R.string.load_failed),
                    subtitle = stringResource(R.string.library_collection_load_failed),
                    systemName = "arrow.clockwise",
                    showTopSeparator = false,
                    showDisclosure = false,
                    onClick = onRetry,
                )
            }
        }
        LibraryRootRecentSection.Empty -> item("library-root-recent-empty") {
            EmptyState(stringResource(R.string.library_empty_albums), SfSymbol.MusicNoteSquareStackFilled)
        }
        LibraryRootRecentSection.Ready -> items(
            items = albums.chunked(columns),
            key = { row -> "library-root-recent:${row.first().ref}" },
        ) { row ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                row.forEach { album ->
                    LibraryGridItem(
                        title = album.title,
                        subtitle = albumArtistNames(album),
                        cover = album.artworkUrl,
                        onClick = { onOpen(album) },
                        modifier = Modifier.weight(1f),
                        captionSpacing = 8.dp,
                    )
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

private fun albumArtistNames(item: SourceItem): String = when (item) {
    is SourceItem.AlbumItem -> item.album.artists.joinToString(" / ") { it.name }
    else -> ""
}
