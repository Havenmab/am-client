package com.ljyh.mei.ui.screen.source

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ljyh.mei.R
import com.ljyh.mei.constants.HomeRowHorizontalPadding
import com.ljyh.mei.constants.HomeSectionSpacing
import com.ljyh.mei.source.api.FeedKind
import com.ljyh.mei.source.api.SourceFeedCard
import com.ljyh.mei.source.api.SourceFeedLayout
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.type
import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.component.home.HomeCoverImage
import com.ljyh.mei.ui.component.home.homeArtworkBorder
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.MeiloXPinnedPage
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors

/**
 * The full view of one shelf.
 *
 * The feed already published every card it knows about, so the page reads the same request again and picks
 * the section by id instead of adding a second endpoint. Each card keeps the tap behaviour of the feed.
 */
@Composable
internal fun SourceShelfScreen(
    providerId: String,
    kind: FeedKind,
    categoryId: String?,
    sectionId: String,
    viewModel: SourceContentViewModel = hiltViewModel(
        key = "source-shelf:${providerId}:${kind.name}:${sectionId}",
    ),
) {
    val state by viewModel.state.collectAsState()
    val nav = LocalNavController.current
    val context = LocalContext.current
    val device = rememberDeviceInfo()
    val glassColors = LocalGlassColors.current
    val bottom = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()
    val request = remember(kind, categoryId, providerId) {
        SourceContentRequest.Feed(kind, categoryId, providerId)
    }
    LaunchedEffect(request) { viewModel.open(request) }
    val section = remember(state.sections, sectionId) {
        state.sections.firstOrNull { it.id == sectionId }
    }
    val gridState = rememberLazyGridState()
    val listState = rememberLazyListState()
    // Episode shelves read as a list in the original too, so they keep their row shape when expanded.
    val showsRows = section?.layout == SourceFeedLayout.ROWS
    val emptyText = stringResource(R.string.source_shelf_empty)
    val openShelf: (String) -> Unit = remember(nav, providerId, kind, categoryId) {
        { id -> navigateSourceShelf(nav, providerId, kind, categoryId, id) }
    }
    val openCard: (SourceFeedCard) -> Unit = remember(nav, providerId, context, openShelf) {
        { card -> openSourceFeedTarget(card.target, providerId, context, nav, openShelf) }
    }
    MeiloXPinnedPage(
        title = section?.title?.takeIf(String::isNotBlank) ?: stringResource(R.string.source_shelf_title),
        scrollBarState = if (showsRows) listState else gridState,
        onNavigateBack = { nav.navigateUp() },
        bottomPadding = bottom,
        backgroundColor = if (glassColors.isDark) glassColors.groupedBackground else Color.White,
    ) { padding ->
        val error = state.error
        when {
            section != null -> {
                val cards = remember(section) {
                    if (section.cards.isNotEmpty()) section.cards else section.items.map { it.shelfCard() }
                }
                val wide = section.layout == SourceFeedLayout.WIDE ||
                    section.layout == SourceFeedLayout.EDITORIAL ||
                    section.layout == SourceFeedLayout.FEATURE
                if (showsRows) LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = padding.calculateTopPadding() + 8.dp,
                        bottom = padding.calculateBottomPadding() + HomeSectionSpacing,
                    ),
                ) {
                    if (section.title.isNotBlank()) item { SourceShelfHeader(section.title) }
                    item {
                        SourceFeedRowList(
                            cards = cards,
                            columns = sourceRowColumns(device.isTablet, device.isLandscape),
                            onOpen = openCard,
                            onMore = openCard,
                        )
                    }
                } else LazyVerticalGrid(
                    columns = GridCells.Fixed(sourceShelfColumns(device.isTablet)),
                    state = gridState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        start = HomeRowHorizontalPadding,
                        end = HomeRowHorizontalPadding,
                        top = padding.calculateTopPadding() + 8.dp,
                        bottom = padding.calculateBottomPadding() + HomeSectionSpacing,
                    ),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    if (section.title.isNotBlank()) {
                        item(span = { GridItemSpan(maxLineSpan) }) { SourceShelfHeader(section.title) }
                    }
                    items(cards, key = { it.id }) { card ->
                        SourceShelfCell(card, wide, onClick = { openCard(card) })
                    }
                }
            }
            error != null -> SourceShelfMessage(sourceBrowseErrorText(error), padding)
            state.loading -> Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) { MeiloXProgressIndicator(size = 24.dp, color = glassColors.accent) }
            else -> SourceShelfMessage(emptyText, padding)
        }
    }
}

/** The pinned page only names itself once its list scrolls under the bar, so the shelf says it here. */
@Composable
private fun SourceShelfHeader(title: String) {
    Text(
        title,
        style = IosTypography.largeTitle,
        color = LocalGlassColors.current.content,
        modifier = Modifier.padding(bottom = 4.dp),
    )
}

@Composable
private fun SourceShelfMessage(text: String, padding: PaddingValues) {
    Box(
        modifier = Modifier.fillMaxSize().padding(padding).padding(24.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 15.sp)
    }
}

/** One grid cell: artwork, title and the item's second line, sized by the grid rather than by a card width. */
@Composable
private fun SourceShelfCell(card: SourceFeedCard, wide: Boolean, onClick: () -> Unit) {
    val stationKind = stringResource(R.string.source_station_kind)
    val subtitle = card.subtitle.takeIf(String::isNotBlank)
        ?: stationKind.takeIf { card.target is SourceFeedTarget.Station }
    Column(Modifier.fillMaxWidth().clickable { onClick() }) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (wide) { 16f / 9f } else { 1f })) {
            HomeCoverImage(
                model = card.artworkUrl.takeIf(String::isNotBlank),
                modifier = Modifier
                    .matchParentSize()
                    .clip(ShelfCardShape)
                    .homeArtworkBorder(ShelfCardShape),
            )
        }
        Spacer(Modifier.height(6.dp))
        Text(
            card.title,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(
                subtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Legacy shelves publish items instead of cards; the grid needs one identity for both. */
private fun SourceItem.shelfCard(): SourceFeedCard = SourceFeedCard(
    id = "${ref.providerId}:${ref.type.wireName}:${ref.contentId}",
    title = title,
    artworkUrl = artworkUrl,
    subtitle = when (this) {
        is SourceItem.TrackItem -> track.artists.joinToString(" / ") { it.name }
        is SourceItem.PlaylistItem -> playlist.creatorName
        is SourceItem.AlbumItem -> album.artists.joinToString(" / ") { it.name }
        is SourceItem.ArtistItem -> ""
    },
    target = SourceFeedTarget.Content(ref),
)
