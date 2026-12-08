package com.ljyh.mei.ui.screen.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.R
import com.ljyh.mei.source.api.ArtistRef
import com.ljyh.mei.source.api.ArtistShelfKind
import com.ljyh.mei.source.api.SourceAlbumInfo
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.ui.component.AutomaticPagination
import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.component.home.homeArtworkBorder
import com.ljyh.mei.ui.component.item.FixedCardCaption
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.MeiloXPinnedPage
import com.ljyh.mei.ui.screen.source.SourceContentRequest
import com.ljyh.mei.ui.screen.source.SourceContentState
import com.ljyh.mei.ui.screen.source.SourceContentViewModel
import com.ljyh.mei.ui.screen.source.navigateSourceContent
import com.ljyh.mei.ui.screen.source.sourceErrorMessage
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.ui.GlasmioListRow

/** The section title each work category is known by, shared with the artist page's shelves. */
internal fun artistShelfTitle(kind: ArtistShelfKind): Int = when (kind) {
    ArtistShelfKind.LATEST_RELEASE -> R.string.artist_latest_release
    ArtistShelfKind.TOP_SONGS -> R.string.artist_hot_songs
    ArtistShelfKind.ESSENTIAL_ALBUMS -> R.string.artist_shelf_essential_albums
    ArtistShelfKind.ALBUMS -> R.string.artist_albums
    ArtistShelfKind.SINGLES_EPS -> R.string.artist_shelf_singles_eps
    ArtistShelfKind.MUSIC_VIDEOS -> R.string.artist_shelf_music_videos
    ArtistShelfKind.LIVE_ALBUMS -> R.string.artist_shelf_live_albums
    ArtistShelfKind.COMPILATIONS -> R.string.artist_shelf_compilations
    ArtistShelfKind.APPEARS_ON -> R.string.artist_shelf_appears_on
    ArtistShelfKind.MORE_TO_SEE -> R.string.artist_shelf_more_to_see
    ArtistShelfKind.SIMILAR_ARTISTS -> R.string.artist_shelf_similar_artists
}

private val ArtistWorkCardShape = ContinuousRoundedRectangle(8.dp)
private val ArtistWorkSquareCardWidth = 150.dp
private val ArtistWorkVideoCardWidth = 220.dp
private val ArtistWorkCaptionSpacing = 6.dp

/**
 * One artist work category, full list.
 *
 * The page behind a shelf's chevron: the same section the artist page previews, paged with the source's
 * own offset paging and drawn as a card grid instead of a horizontal shelf.
 */
@Composable
internal fun SourceArtistWorksScreen(
    ref: ArtistRef,
    kind: ArtistShelfKind,
    viewModel: SourceContentViewModel = hiltViewModel(
        key = "artist-works:" + ref.providerId + ":" + ref.artistId + ":" + kind.name,
    ),
) {
    val nav = LocalNavController.current
    val state by viewModel.state.collectAsState()
    val gridState = rememberLazyGridState()
    val mode = rememberArtistPageMode()
    val bottomPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()
    val request = remember(ref, kind) { SourceContentRequest.ArtistWorks(ref, kind) }
    LaunchedEffect(request) { viewModel.open(request) }
    val items = state.items
    val colors = LocalGlassColors.current
    MeiloXPinnedPage(
        title = stringResource(artistShelfTitle(kind)),
        scrollBarState = gridState,
        onNavigateBack = nav::navigateUp,
        bottomPadding = bottomPadding,
        backgroundColor = if (colors.isDark) colors.groupedBackground else Color.White,
    ) { padding ->
        when {
            items.isEmpty() && state.loading -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                MeiloXProgressIndicator(color = colors.accent)
            }
            items.isEmpty() && state.error != null -> Column(Modifier.fillMaxSize().padding(20.dp)) {
                GlasmioListRow(sourceErrorMessage(state.error),
                    trailing = { Text(stringResource(R.string.retry)) }, onClick = viewModel::refresh)
            }
            items.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.artist_works_empty), style = IosTypography.body,
                    color = colors.secondaryContent)
            }
            else -> ArtistWorksGrid(
                works = items,
                kind = kind,
                mode = mode,
                state = state,
                topPadding = padding.calculateTopPadding(),
                bottomPadding = padding.calculateBottomPadding(),
                gridState = gridState,
                onOpen = { navigateSourceContent(nav, it.ref) },
                onLoadMore = viewModel::loadMore,
                onRetry = viewModel::loadMore,
            )
        }
    }
}

@Composable
private fun ArtistWorksGrid(
    works: List<SourceItem>,
    kind: ArtistShelfKind,
    mode: ArtistPageMode,
    state: SourceContentState,
    gridState: androidx.compose.foundation.lazy.grid.LazyGridState,
    topPadding: Dp,
    bottomPadding: Dp,
    onOpen: (SourceItem) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
) {
    val horizontalPadding = artistShelfPadding(mode)
    val minCard = if (kind == ArtistShelfKind.MUSIC_VIDEOS) ArtistWorkVideoCardWidth
        else ArtistWorkSquareCardWidth
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // The grid follows the same column maths as the shelves on the page that opens it.
        val columns = shelfColumns(maxWidth, mode, minCard)
            .coerceIn(if (mode.wide) 3 else 2, if (mode.wide) 6 else 4)
        LazyVerticalGrid(
            columns = GridCells.Fixed(columns),
            state = gridState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(
                start = horizontalPadding,
                end = horizontalPadding,
                top = topPadding + 8.dp,
                bottom = bottomPadding + 24.dp,
            ),
            horizontalArrangement = Arrangement.spacedBy(if (mode.wide) 16.dp else 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (mode.wide) 22.dp else 18.dp),
        ) {
            items(works, key = { item -> item.ref.providerId + ":" + item.ref.contentId }) { item ->
                ArtistWorkCard(item) { onOpen(item) }
            }
            if (state.hasMore) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    AutomaticPagination(works.size, onLoadMore)
                }
            }
            state.error?.let { error ->
                item(span = { GridItemSpan(maxLineSpan) }) {
                    GlasmioListRow(sourceErrorMessage(error),
                        trailing = { Text(stringResource(R.string.retry)) }, onClick = onRetry)
                }
            }
        }
    }
}

@Composable
private fun ArtistWorkCard(item: SourceItem, onClick: () -> Unit) {
    when (item) {
        is SourceItem.AlbumItem -> ArtistWorkCoverCard(
            title = item.album.title,
            subtitle = workSubtitle(item.album),
            artworkUrl = item.album.artworkUrl,
            onClick = onClick,
        )
        is SourceItem.PlaylistItem -> ArtistWorkCoverCard(
            title = item.playlist.title,
            subtitle = item.playlist.creatorName,
            artworkUrl = item.playlist.artworkUrl,
            onClick = onClick,
        )
        is SourceItem.TrackItem -> ArtistWorkVideoCard(item, onClick)
        is SourceItem.ArtistItem -> ArtistWorkCoverCard(
            title = item.artist.name,
            subtitle = "",
            artworkUrl = item.artist.artworkUrl,
            onClick = onClick,
        )
    }
}

@Composable
private fun ArtistWorkCoverCard(title: String, subtitle: String, artworkUrl: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxWidth().clickable(interactionSource = null, indication = null, onClick = onClick)) {
        AsyncImage(
            model = artworkUrl,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f).clip(ArtistWorkCardShape)
                .homeArtworkBorder(ArtistWorkCardShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.height(ArtistWorkCaptionSpacing))
        FixedCardCaption(title = title, subtitle = subtitle)
    }
}

@Composable
private fun ArtistWorkVideoCard(item: SourceItem.TrackItem, onClick: () -> Unit) {
    val track = item.track
    Column(Modifier.fillMaxWidth().clickable(interactionSource = null, indication = null, onClick = onClick)) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(ArtistWorkCardShape)
                .homeArtworkBorder(ArtistWorkCardShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        ) {
            AsyncImage(
                model = track.artworkUrl,
                contentDescription = track.title,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Spacer(Modifier.height(ArtistWorkCaptionSpacing))
        Text(
            text = track.title,
            style = IosTypography.body.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
            color = LocalGlassColors.current.content,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun workSubtitle(album: SourceAlbumInfo): String {
    val year = album.publishedAtMs?.takeIf { it > 0 }
        ?.let { java.text.SimpleDateFormat("yyyy", java.util.Locale.getDefault()).format(java.util.Date(it)) }
        .orEmpty()
    val artists = album.artists.joinToString(" / ") { it.name }
    return listOf(artists, year).filter(String::isNotBlank).joinToString(" · ")
}
