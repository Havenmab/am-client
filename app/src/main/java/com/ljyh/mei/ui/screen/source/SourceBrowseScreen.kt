package com.ljyh.mei.ui.screen.source

import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.component.item.TrackMenuAnchorState
import com.ljyh.mei.ui.component.item.rememberTrackMenuAnchorState
import com.ljyh.mei.ui.component.item.trackPressViewport
import com.ljyh.mei.ui.component.home.homeArtworkBorder
import android.graphics.RenderEffect as AndroidRenderEffect
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.ljyh.mei.source.api.AccountRevisionCapability
import com.ljyh.mei.source.api.AccountCapability
import com.ljyh.mei.source.api.SourceCapability
import com.ljyh.mei.source.api.SourceStatus
import com.ljyh.mei.ui.screen.history.HistoryViewModel
import com.ljyh.mei.ui.screen.history.HistoryUiState
import com.ljyh.mei.ui.screen.main.library.component.LibraryCollectionRefresh
import com.ljyh.mei.ui.screen.main.library.component.EmptyState
import com.ljyh.mei.ui.screen.main.library.component.libraryHistoryItems
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.DisposableEffect
import androidx.media3.common.util.UnstableApi
import com.ljyh.mei.data.model.toMediaItem
import com.ljyh.mei.playback.queue.ListQueue
import com.ljyh.mei.source.api.SourceFeedCard
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.ui.local.LocalPlayerConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.structuralEqualityPolicy
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.animation.core.Animatable
import com.kyant.capsule.ContinuousRoundedRectangle
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.geometry.Rect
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
import com.ljyh.mei.R
import com.ljyh.mei.constants.LibraryStyle
import com.ljyh.mei.constants.LibraryStyleKey
import com.ljyh.mei.constants.LibraryDefaultPageKey
import com.ljyh.mei.constants.DownloadsEnabledKey
import com.ljyh.mei.source.api.FeatureContribution
import com.ljyh.mei.constants.ListeningHistoryEnabledKey
import com.ljyh.mei.constants.LandscapeSearchTopAdjustment
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.source.api.ContentType
import com.ljyh.mei.ui.navigation.LibraryPage
import com.ljyh.mei.ui.navigation.MeiloXLoadingPage
import com.ljyh.mei.ui.navigation.MeiloXPinnedPage
import com.ljyh.mei.ui.navigation.registerMeiloXNavigationViewport
import com.ljyh.mei.ui.screen.main.library.component.LibraryDownloadsPage
import com.ljyh.mei.ui.screen.main.library.component.LibraryGridItem
import com.ljyh.mei.ui.component.item.LandscapeMediaRow
import com.ljyh.mei.utils.dataStore
import com.ljyh.mei.utils.toEnum
import com.ljyh.mei.utils.TimeUtils.formatDuration
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.ui.GlasmioSearchBar
import io.github.neoruaa.glasmio.ui.GlasmioSegmentedControl
import kotlinx.coroutines.delay
import com.ljyh.mei.constants.HomeRowHorizontalPadding
import com.ljyh.mei.constants.HomeSectionSpacing
import com.ljyh.mei.constants.HomeSongNextPagePeek
import com.ljyh.mei.constants.PortraitRecommendCardHeight
import com.ljyh.mei.constants.PortraitRecommendCardWidth
import com.ljyh.mei.constants.RecommendCardHeight
import com.ljyh.mei.constants.RecommendCardWidth
import com.ljyh.mei.constants.homeCardSpacing
import com.ljyh.mei.constants.homePlaylistCardSize
import com.ljyh.mei.constants.songListCoverSize
import com.ljyh.mei.source.api.ContentRef
import com.ljyh.mei.source.api.FeedKind
import com.ljyh.mei.source.api.LibraryCapability
import com.ljyh.mei.source.api.LibraryCollection
import com.ljyh.mei.source.api.PlaylistEditAction
import com.ljyh.mei.source.api.PlaylistEditCapability
import com.ljyh.mei.source.api.CatalogIndexCapability
import com.ljyh.mei.source.api.SourceCategory
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceFeedLayout
import com.ljyh.mei.source.api.SourceFeedSection
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.type
import com.ljyh.mei.ui.component.home.CardExtInfo
import com.ljyh.mei.ui.component.home.PlaylistCard
import com.ljyh.mei.ui.component.home.RecommendCard
import com.ljyh.mei.ui.component.home.HomeRecommendationRow
import com.ljyh.mei.ui.component.home.rememberHomeRowFlingBehavior
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.platform.testTag
import com.ljyh.mei.ui.component.playlist.rememberFavoriteTrackIds
import com.ljyh.mei.ui.component.playlist.songListDividerColor
import com.ljyh.mei.ui.component.playlist.FavoriteTrackStar
import com.ljyh.mei.source.api.TrackRefCodec
import com.ljyh.mei.ui.component.item.AlternateVersionBadge
import com.ljyh.mei.ui.component.item.HomeSongListRow
import com.ljyh.mei.ui.component.item.ThreeRowSongList
import com.ljyh.mei.ui.component.item.trackAlternateVersionAction
import com.ljyh.mei.ui.component.shimmer.ShimmerHost
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalContentPadding
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalEdgeToEdge
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.navigation.meiloxHeaderAction
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.ui.screen.playlist.component.TrackItemShimmer
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.swipeBackExcluded
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.scaffold.GlasmioPullToRefreshBox
import io.github.neoruaa.glasmio.ui.GlasmioAlertButtonSpec
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioCard
import com.ljyh.mei.ui.navigation.meiloxLargeTitleMotion
import com.ljyh.mei.ui.navigation.rememberMeiloXTitleCollapseState
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioHeaderScrollEdgeState
import com.ljyh.mei.ui.screen.main.home.HomeShimmer

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun SourceFeedScreen(
    title: String,
    kind: FeedKind,
    initialCategory: String? = null,
    isNavigationTab: Boolean = true,
    providerId: String? = null,
    viewModel: SourceContentViewModel = hiltViewModel(key = "source-feed:${kind.name}:${providerId.orEmpty()}"),
) {
    val glassColors = LocalGlassColors.current
    val emptyFeedText = stringResource(
        when (kind) {
            FeedKind.HOME -> R.string.source_empty_home
            FeedKind.DISCOVER -> R.string.source_empty_discover
            FeedKind.RADIO -> R.string.source_empty_radio
        },
    )
    val context = LocalContext.current
    val player = LocalPlayerConnection.current
    val scope = rememberCoroutineScope()
    val state by viewModel.state.collectAsState()
    val preferredId by viewModel.selectedProviderId.collectAsState()
    val selectedId = providerId ?: preferredId
    val providers by viewModel.providers.collectAsState()
    var categoryId by rememberSaveable(kind, selectedId) { mutableStateOf(initialCategory) }
    val selection = remember(selectedId) { mutableStateOf<Pair<Track, Rect>?>(null) }
    val trackMenuAnchor = rememberTrackMenuAnchorState()
    val listState = rememberSaveable(kind, selectedId, categoryId, saver = LazyListState.Saver) { LazyListState() }
    val nav = LocalNavController.current
    val bottom = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()
    val play = rememberSourceQueuePlayer("source-feed:$selectedId:${kind.name}", title)
    val categories = state.categories.takeIf { state.providerId == selectedId }.orEmpty()
    var loadingCard by remember(selectedId, categoryId) { mutableStateOf<String?>(null) }
    var cardJob by remember { mutableStateOf<Job?>(null) }
    var actionGeneration by remember { mutableStateOf(0L) }
    DisposableEffect(selectedId, state.providerVersion, state.accountRevision, categoryId) {
        onDispose { actionGeneration++; cardJob?.cancel(); cardJob = null; loadingCard = null }
    }
    fun openTarget(target: SourceFeedTarget) {
        openSourceFeedTarget(target, selectedId, context, nav) { sectionId ->
            navigateSourceShelf(nav, selectedId, kind, categoryId, sectionId)
        }
    }
    fun openCard(card: SourceFeedCard) {
        if (state.providerId != selectedId || loadingCard == card.id) return
        val generation = ++actionGeneration
        cardJob?.cancel()
        loadingCard = null
        val target = card.target
        // Every target but the queue is shared with the shelf page, so a card behaves the same there.
        if (target !is SourceFeedTarget.Queue) {
            openTarget(target)
        } else cardJob = scope.launch {
            loadingCard = card.id
            try {
                val (tracks, episode) = viewModel.feedQueue(card)
                val items = tracks.map { track ->
                    track.toMediaMetadata().copy(isPodcast = episode).toMediaItem().let { it.mediaId to it }
                }
                player?.playQueue(
                    ListQueue(
                        id = "source-home:$selectedId:${card.id}",
                        title = card.title,
                        items = items,
                        startIndex = 0,
                    ),
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, R.string.load_failed, Toast.LENGTH_SHORT).show()
            } finally {
                if (generation == actionGeneration) loadingCard = null
            }
        }
    }
    SourceBrowseScrollRequests(listState)
    val feedRequest = remember(kind, categoryId, providerId) { SourceContentRequest.Feed(kind, categoryId, providerId) }
    LaunchedEffect(feedRequest) { viewModel.open(feedRequest) }

    val onOpenContent = remember(nav) { { ref: ContentRef -> navigateSourceContent(nav, ref) } }
    val onMoreTrack = remember(selection) { { track: Track, anchor: Rect -> selection.value = track to anchor } }
    // Local function references can compare equal even when their captured source or player changes.
    val currentOpenCard = rememberUpdatedState<(SourceFeedCard) -> Unit> { card -> openCard(card) }
    val onActionCard = remember { { card: SourceFeedCard -> currentOpenCard.value(card) } }
    val currentOpenTarget = rememberUpdatedState<(SourceFeedTarget) -> Unit> { target -> openTarget(target) }
    val onSeeAllTarget = remember { { target: SourceFeedTarget -> currentOpenTarget.value(target) } }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val feedMaxWidth = maxWidth
        val device = rememberDeviceInfo()
        val discoverColumns = if (device.isTablet) ((maxWidth - 20.dp) / 176.dp).toInt().coerceIn(2, 6) else 2
        val refreshing = state.providerId == selectedId && state.refreshing
        // Radio shares the home skeleton: the shimmer only needs padding, never HOME feed data.
        val showsFeedShimmer = (kind == FeedKind.HOME || kind == FeedKind.RADIO) &&
            (state.providerId != selectedId || state.loading && state.sections.isEmpty())
        val showsLargeTitle = !device.isLandscape
        val collapseState = rememberMeiloXTitleCollapseState(listState, showsLargeTitle)
        val scrollEdgeState = rememberGlasmioHeaderScrollEdgeState(listState)
        val collapseProvider = remember(collapseState) { { collapseState.value } }
        val scrollEdgeProvider = remember(scrollEdgeState) { { scrollEdgeState.value } }
        registerMeiloXNavigationViewport(listState)
        MeiloXPinnedPage(
            title = title,
            scrollBarState = if (showsFeedShimmer) null else listState,
            onNavigateBack = if (isNavigationTab) null else ({ nav.navigateUp() }),
            bottomPadding = bottom,
            collapseProgressProvider = collapseProvider,
            topBarBlurProgressProvider = scrollEdgeProvider,
            backgroundColor = if (glassColors.isDark) glassColors.groupedBackground else Color.White,
            actions = {
                listOfNotNull(
                    if (kind != FeedKind.DISCOVER && categories.isNotEmpty()) sourceOptionsHeaderAction(
                        "source-feed-category", "line.3.horizontal.decrease", stringResource(R.string.source_feed_categories), categoryId ?: categories.first().id,
                        categories.map { it.id to it.title },
                        { categoryId = it.takeIf(String::isNotEmpty) },
                    ) else null,
                )
            },
        ) { padding ->
            GlasmioPullToRefreshBox(
                modifier = Modifier.fillMaxSize().glasmioHorizontalEdgeToEdge(),
                isRefreshing = refreshing,
                indicatorPadding = glasmioHorizontalContentPadding(PaddingValues(top = padding.calculateTopPadding())),
                onRefresh = { viewModel.refreshOnPull(feedRequest, selectedId) },
            ) {
                if (showsFeedShimmer) {
                    HomeShimmer(PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding() + HomeSectionSpacing))
                } else LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = glasmioHorizontalContentPadding(PaddingValues(
                        top = padding.calculateTopPadding() - if (kind == FeedKind.HOME) 4.dp else 0.dp,
                        bottom = padding.calculateBottomPadding() + if (kind == FeedKind.HOME) HomeSectionSpacing else 0.dp,
                    )),
                    verticalArrangement = Arrangement.spacedBy(if (kind == FeedKind.DISCOVER) 16.dp else HomeSectionSpacing),
                ) {
                    if (showsLargeTitle) item("source-feed-title") {
                        val titlePlacement = if (kind == FeedKind.HOME) Modifier.padding(horizontal = 16.dp)
                            else Modifier.offset(y = (-10).dp).padding(horizontal = 16.dp, vertical = 6.dp)
                        Text(
                            title, style = IosTypography.largeTitle, color = glassColors.content,
                            modifier = Modifier.meiloxLargeTitleMotion(collapseState).then(titlePlacement),
                        )
                    }
                    // Browse leads with its editorial tiles, then the genre grid, then the rest.
                    if (kind == FeedKind.DISCOVER && state.providerId == selectedId) {
                        state.sections.filter { it.layout == SourceFeedLayout.EDITORIAL }.forEach { section ->
                            item(key = "source-discover-editorial:${section.id}") {
                                SourceFeedSectionContent(
                                    section,
                                    onOpen = onOpenContent,
                                    onPlay = play,
                                    onMore = onMoreTrack,
                                    onAction = onActionCard,
                                    onSeeAll = onSeeAllTarget,
                                    loadingCard = loadingCard,
                                    menuAnchorState = trackMenuAnchor,
                                    availableWidth = feedMaxWidth,
                                )
                            }
                        }
                    }
                    if (kind == FeedKind.DISCOVER && categories.isNotEmpty()) item("source-feed-categories") {
                        sourceDiscoverCategoryGrid(
                            categories = categories,
                            selectedId = categoryId.orEmpty(),
                            columns = discoverColumns,
                            onSelect = { categoryId = it.takeIf(String::isNotEmpty) },
                        )
                    }
                    if (state.providerId == selectedId) {
                        if (kind == FeedKind.DISCOVER) {
                            val sections = state.sections.filter { it.layout != SourceFeedLayout.EDITORIAL }
                            sourceDiscoverItems(sections, discoverColumns, !device.isTablet, { navigateSourceContent(nav, it) }, play,
                                { track, anchor -> selection.value = track to anchor }, onActionCard, onSeeAllTarget,
                                loadingCard, trackMenuAnchor)
                        } else state.sections.forEach { section ->
                            item(key = "source-feed:${state.providerId}:${section.id}") {
                                SourceFeedSectionContent(
                                    section,
                                    onOpen = onOpenContent,
                                    onPlay = play,
                                    onMore = onMoreTrack,
                                    onAction = onActionCard,
                                    onSeeAll = onSeeAllTarget,
                                    loadingCard = loadingCard,
                                    homeTrackRows = kind == FeedKind.HOME,
                                    menuAnchorState = trackMenuAnchor,
                                    availableWidth = feedMaxWidth,
                                )
                            }
                        }
                        sourceBrowseStatus(state, state.sections.sumOf { if (it.cards.isNotEmpty()) it.cards.size else it.items.size },
                            emptyText = emptyFeedText,
                            horizontalPadding = HomeRowHorizontalPadding,
                            onRetry = viewModel::refresh, onLoadMore = viewModel::loadMore,
                            onConfigure = { },
                        )
                    } else item("source-feed-switching") { SourceBrowseLoading() }
                }
            }
        }
    }
    SourceTrackActions(selection, viewModel, menuAnchorState = trackMenuAnchor)
}

/** Uses the native home-feed card and song-row primitives for every provider. */
@Composable
internal fun SourceFeedSectionContent(
    section: SourceFeedSection,
    onOpen: (ContentRef) -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    onMore: (Track, Rect) -> Unit,
    onAction: (SourceFeedCard) -> Unit = {},
    onSeeAll: (SourceFeedTarget) -> Unit = {},
    loadingCard: String? = null,
    homeTrackRows: Boolean = false,
    menuAnchorState: TrackMenuAnchorState? = null,
    availableWidth: Dp = Dp.Unspecified,
) {
    val device = rememberDeviceInfo()
    val landscape = device.isLandscape
    val spacing = homeCardSpacing(landscape)
    val tracks = remember(section.items) { section.items.filterIsInstance<SourceItem.TrackItem>().map { it.track } }
    Column(Modifier.fillMaxWidth()) {
        SourceFeedSectionHeader(section, onSeeAll)
        if (section.layout == SourceFeedLayout.HERO && section.cards.isNotEmpty()) {
            val cardKeys = remember(section.cards) { section.cards.map { it.id } }
            HomeRecommendationRow(cardKeys) { index ->
                val card = section.cards[index]
                val ref = (card.target as? SourceFeedTarget.Content)?.ref
                val track = ref?.let { tracks.firstOrNull { track -> track.ref == it } }
                val alternateVersion = trackAlternateVersionAction(
                    track?.ref,
                    card.title.ifBlank { track?.title.orEmpty() },
                    track?.hasAlternateVersion == true,
                )
                val cardClick = remember(onAction, card) { { onAction(card) } }
                val heroWidth = if (landscape) RecommendCardWidth else PortraitRecommendCardWidth
                val heroHeight = if (landscape) RecommendCardHeight else PortraitRecommendCardHeight
                // The recommendation shelves write their badge, title and description onto the artwork.
                if (!card.eyebrow.isNullOrBlank() || !card.detail.isNullOrBlank()) {
                    SourceFeedNoteCard(
                        card = card,
                        cardWidth = heroWidth,
                        cardHeight = heroHeight,
                        loading = loadingCard == card.id,
                        onClick = cardClick,
                    )
                } else {
                    SourceFeedHeroCard(
                        cover = card.artworkUrl,
                        title = card.title,
                        subtitle = card.subtitle,
                        iconUrl = card.iconUrl,
                        cardWidth = heroWidth,
                        cardHeight = heroHeight,
                        loading = loadingCard == card.id,
                        showAlternateVersion = alternateVersion != null,
                        onAlternateVersionClick = alternateVersion?.onBadgeClick,
                        onClick = alternateVersion?.onRowClick ?: cardClick,
                    )
                }
            }
        } else if (section.layout == SourceFeedLayout.HERO) {
            val itemKeys = remember(section.items) {
                section.items.map { "${it.ref.providerId}:${it.ref.type.wireName}:${it.ref.contentId}" }
            }
            HomeRecommendationRow(itemKeys) { index ->
                val value = section.items[index]
                val track = (value as? SourceItem.TrackItem)?.track
                val alternateVersion = trackAlternateVersionAction(track?.ref, value.title, track?.hasAlternateVersion == true)
                val subtitle = remember(value) {
                    when (value) {
                        is SourceItem.TrackItem -> value.track.artists.joinToString(" / ") { it.name }
                        is SourceItem.PlaylistItem -> value.playlist.creatorName
                        is SourceItem.AlbumItem -> value.album.artists.joinToString(" / ") { it.name }
                        is SourceItem.ArtistItem -> ""
                    }
                }
                val onItemClick = remember(value, tracks, onPlay, onOpen) {
                    { if (value is SourceItem.TrackItem) onPlay(tracks, tracks.indexOf(value.track)) else onOpen(value.ref) }
                }
                SourceFeedHeroCard(
                    cover = value.artworkUrl,
                    title = value.title,
                    subtitle = subtitle,
                    iconUrl = "",
                    cardWidth = if (landscape) RecommendCardWidth else PortraitRecommendCardWidth,
                    cardHeight = if (landscape) RecommendCardHeight else PortraitRecommendCardHeight,
                    showPlay = value is SourceItem.TrackItem,
                    showAlternateVersion = alternateVersion != null,
                    onAlternateVersionClick = alternateVersion?.onBadgeClick,
                    onClick = alternateVersion?.onRowClick ?: onItemClick,
                )
            }
        } else if (section.layout == SourceFeedLayout.TRACKS && tracks.isNotEmpty()) {
            val favoriteIds = rememberFavoriteTrackIds(remember(tracks) { tracks.map { it.toMediaMetadata() } })
            val player = if (homeTrackRows) LocalPlayerConnection.current else null
            val playingTrack = if (player?.isPlaying?.collectAsState()?.value == true) {
                player.mediaMetadata.collectAsState().value?.trackRef
            } else null
            val requestedWidth = homePlaylistCardSize(landscape) * 2 + spacing
            val resolvedMaxWidth = if (availableWidth != Dp.Unspecified) availableWidth else device.screenWidthDp.dp
            val columnWidth = if (landscape) minOf(requestedWidth,
                (resolvedMaxWidth - HomeRowHorizontalPadding * 2 - HomeSongNextPagePeek).coerceAtLeast(220.dp)) else requestedWidth
            ThreeRowSongList(
                itemCount = tracks.size,
                columnWidth = columnWidth,
                columnSpacing = spacing,
                contentPadding = PaddingValues(horizontal = HomeRowHorizontalPadding),
                coverSize = songListCoverSize(landscape),
                modifier = Modifier.swipeBackExcluded(),
            ) { index ->
                val track = tracks[index]
                val subtitle = remember(track.artists) { track.artists.joinToString(" / ") { it.name } }
                val onTrackPlay = remember(onPlay, tracks, index) { { onPlay(tracks, index) } }
                val onTrackMore = remember(onMore, track) { { rect: Rect -> onMore(track, rect) } }
                Box {
                    if (TrackRefCodec.mediaId(track.ref) in favoriteIds) FavoriteTrackStar(
                        Modifier.align(Alignment.CenterStart).offset(x = (-14).dp).testTag("HomeSongFavorite:${track.ref.trackId}"),
                        tint = LocalGlassColors.current.secondaryContent,
                        luminosityBlend = false)
                    HomeSongListRow(
                        coverUrl = track.artworkUrl,
                        title = track.title,
                        subtitle = subtitle,
                        coverSize = songListCoverSize(landscape),
                        onClick = onTrackPlay,
                        isPlaying = playingTrack == track.ref,
                        moreModifier = Modifier.testTag("HomeSongMore:${track.ref.trackId}"),
                        onMore = onTrackMore,
                        menuAnchorState = menuAnchorState,
                        trackRef = track.ref,
                        hasAlternateVersion = track.hasAlternateVersion,
                    )
                }
            }
        } else if (section.layout == SourceFeedLayout.TILES && section.cards.isNotEmpty()) {
            SourceFeedTileRow(section.cards, availableWidth, device.isTablet, onAction)
        } else if (section.layout == SourceFeedLayout.FEATURE && section.cards.isNotEmpty()) {
            SourceFeedFeatureRow(section.cards, availableWidth, onAction)
        } else if (section.layout == SourceFeedLayout.WIDE && section.cards.isNotEmpty()) {
            SourceFeedWideRow(section.cards, device.isTablet, onAction)
        } else if (section.layout == SourceFeedLayout.EDITORIAL && section.cards.isNotEmpty()) {
            SourceFeedEditorialRow(section.cards, availableWidth, device.isTablet, onAction)
        } else if (section.layout == SourceFeedLayout.ROWS && section.cards.isNotEmpty()) {
            SourceFeedRowList(
                cards = section.cards,
                columns = sourceRowColumns(device.isTablet, landscape),
                onOpen = onAction,
                onMore = onAction,
            )
        } else if (section.layout == SourceFeedLayout.LINKS && section.cards.isNotEmpty()) {
            SourceFeedLinkList(section.cards, onAction)
        } else {
            val rowState = rememberLazyListState()
            val cardSize = if (device.isTablet) HomeShelfCardWidthTablet else HomeShelfCardWidth
            LazyRow(
                state = rowState,
                flingBehavior = rememberHomeRowFlingBehavior(rowState),
                modifier = Modifier.fillMaxWidth().glasmioHorizontalEdgeToEdge().swipeBackExcluded(),
                contentPadding = glasmioHorizontalContentPadding(PaddingValues(horizontal = HomeRowHorizontalPadding)),
                horizontalArrangement = Arrangement.spacedBy(spacing),
            ) {
                if (section.cards.isNotEmpty()) items(section.cards, key = { it.id }) { card ->
                    val ref = (card.target as? SourceFeedTarget.Content)?.ref
                    val track = ref?.let { tracks.firstOrNull { track -> track.ref == it } }
                    val alternateVersion = trackAlternateVersionAction(
                        track?.ref,
                        card.title.ifBlank { track?.title.orEmpty() },
                        track?.hasAlternateVersion == true,
                    )
                    val onCardClick = remember(onAction, card) { { onAction(card) } }
                    val stationKind = stringResource(R.string.source_station_kind)
                    val secondaryTitle = card.subtitle.takeIf(String::isNotBlank)
                        ?: stationKind.takeIf { card.target is SourceFeedTarget.Station }
                    if (card.target is SourceFeedTarget.Station && card.artworkUrl.isBlank()) {
                        // A live station without artwork keeps its identity in a stable gradient tile.
                        SourceFeedStationCard(card, secondaryTitle, cardSize, onCardClick)
                    } else PlaylistCard(id = card.id, title = card.title, coverImg = card.artworkUrl,
                        subTitle = card.coverCaptions.takeIf { it.isNotEmpty() }, extInfo = card.detail,
                        imageSize = false, cardSize = cardSize,
                        titleMaxLines = 1, secondaryTitle = secondaryTitle,
                        showAlternateVersion = alternateVersion != null,
                        onAlternateVersionClick = alternateVersion?.onBadgeClick,
                        onClick = alternateVersion?.onRowClick ?: onCardClick)
                } else items(section.items, key = { "${it.ref.providerId}:${it.ref.type.wireName}:${it.ref.contentId}" }) { value ->
                    val track = (value as? SourceItem.TrackItem)?.track
                    val alternateVersion = trackAlternateVersionAction(track?.ref, value.title, track?.hasAlternateVersion == true)
                    val subtitle = remember(value) {
                        when (value) {
                            is SourceItem.TrackItem -> value.track.artists.joinToString(" / ") { it.name }
                            is SourceItem.PlaylistItem -> value.playlist.creatorName
                            is SourceItem.AlbumItem -> value.album.artists.joinToString(" / ") { it.name }
                            is SourceItem.ArtistItem -> ""
                        }
                    }
                    val open = remember(value, tracks, onPlay, onOpen) {
                        {
                            if (value is SourceItem.TrackItem) onPlay(tracks, tracks.indexOfFirst { it.ref == value.ref }.coerceAtLeast(0))
                            else onOpen(value.ref)
                        }
                    }
                    PlaylistCard(
                        id = "${value.ref.providerId}:${value.ref.contentId}",
                        title = value.title,
                        coverImg = value.artworkUrl,
                        cardSize = cardSize,
                        secondaryTitle = subtitle.takeIf(String::isNotBlank),
                        imageSize = false,
                        showAlternateVersion = alternateVersion != null,
                        onAlternateVersionClick = alternateVersion?.onBadgeClick,
                        onClick = alternateVersion?.onRowClick ?: open,
                    )
                }
            }
        }
    }
}

/** Shelf cards are one square cover per device class, matching the original home rows. */
private val HomeShelfCardWidth = 150.dp
private val HomeShelfCardWidthTablet = 176.dp

/**
 * The featured shelf card.
 *
 * The artwork carries its own white title pair inside a bottom scrim, and the caption below repeats title
 * and creator the way the original home page does. The row that hosts these cards reserves whatever height
 * the caption needs, so both lines stay readable at any font scale instead of being clipped by the card.
 */
@Composable
private fun SourceFeedHeroCard(
    cover: String,
    title: String,
    subtitle: String,
    iconUrl: String,
    cardWidth: Dp,
    cardHeight: Dp,
    loading: Boolean = false,
    showPlay: Boolean = false,
    showAlternateVersion: Boolean = false,
    onAlternateVersionClick: (() -> Unit)? = null,
    onClick: () -> Unit,
) {
    val extInfo = remember(iconUrl, subtitle) {
        CardExtInfo(icon = iconUrl.takeIf(String::isNotEmpty), text = subtitle)
    }
    Column(Modifier.width(cardWidth)) {
        RecommendCard(
            cover = cover, title = title, extInfo = extInfo, showPlay = showPlay, isLoading = loading,
            cardWidth = cardWidth, cardHeight = cardHeight,
            showAlternateVersion = showAlternateVersion,
            onAlternateVersionClick = onAlternateVersionClick, onClick = onClick,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            title,
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 14.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            subtitle,
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 13.sp,
            lineHeight = 17.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private fun LazyListScope.sourceDiscoverItems(
    sections: List<SourceFeedSection>, columns: Int, featured: Boolean,
    onOpen: (ContentRef) -> Unit, onPlay: (List<Track>, Int) -> Unit, onMore: (Track, Rect) -> Unit,
    onAction: (SourceFeedCard) -> Unit, onSeeAll: (SourceFeedTarget) -> Unit, loadingCard: String?,
    menuAnchorState: TrackMenuAnchorState,
) {
    sections.forEachIndexed { sectionIndex, section ->
        if (section.cards.isNotEmpty()) {
            item("source-discover-cards:${section.id}") {
                SourceFeedSectionContent(section, onOpen, onPlay, onMore, onAction, onSeeAll, loadingCard,
                    menuAnchorState = menuAnchorState)
            }
        } else if (section.layout == SourceFeedLayout.TRACKS) {
            item("source-discover-tracks:${section.id}") {
                SourceFeedSectionContent(section, onOpen, onPlay, onMore, onAction, onSeeAll,
                    menuAnchorState = menuAnchorState)
            }
        } else {
            val hero = section.items.firstOrNull()?.takeIf { featured && sectionIndex == 0 && it is SourceItem.PlaylistItem }
            if (sections.size > 1 && section.title.isNotBlank()) item("source-discover-heading:${section.id}") {
                Text(section.title, style = IosTypography.title2, modifier = Modifier.padding(horizontal = 16.dp))
            }
            hero?.let { value -> item("source-discover-featured:${value.ref}") {
                Box(Modifier.padding(horizontal = 16.dp)) { SourceDiscoverCard(value, true) { onOpen(value.ref) } }
            } }
            val entries = if (hero == null) section.items else section.items.drop(1)
            items(entries.chunked(columns), key = { row -> "source-discover-grid:${section.id}:${row.first().ref}" }) { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    row.forEach { value -> Box(Modifier.weight(1f)) { SourceDiscoverCard(value, false) { onOpen(value.ref) } } }
                    repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** The empty id of the leading "All" tile: it is the page's unfiltered state. */
private const val DISCOVER_ALL_CATEGORY_ID = ""

/** About 1.5:1, like the original genre tiles. */
private const val DiscoverCategoryTileAspect = 1.5f

private val DiscoverCategoryTileCorner = 12.dp
private val DiscoverCategoryTileSpacing = 10.dp
private val DiscoverCategoryTileBorder = 2.dp

/**
 * Fixed dark pairs: white tile names stay readable and one genre keeps one colour across refreshes.
 * These are the source's own brand-free surfaces, so nothing here is sampled from album artwork.
 */
private val DiscoverCategoryGradients = listOf(
    Color(0xFF35355F) to Color(0xFF6E3F63),
    Color(0xFF1B3446) to Color(0xFF2E6E7A),
    Color(0xFF47202C) to Color(0xFF8A3B44),
    Color(0xFF23331F) to Color(0xFF4E6B3F),
    Color(0xFF3F2B14) to Color(0xFF8A5A2B),
    Color(0xFF2B1E4A) to Color(0xFF4B3E8C),
    Color(0xFF123340) to Color(0xFF2C6373),
    Color(0xFF44204A) to Color(0xFF7A2E63),
    Color(0xFF2F2F35) to Color(0xFF5A5A66),
    Color(0xFF1E3A5F) to Color(0xFF3C6E9F),
)

/**
 * The discover tab's genre tiles.
 *
 * A grid nested in the page would be a second scrolling layout, so the tiles are chunked into plain rows
 * that share the page's own scroll.
 */
@Composable
private fun sourceDiscoverCategoryGrid(
    categories: List<SourceCategory>,
    selectedId: String,
    columns: Int,
    onSelect: (String) -> Unit,
) {
    val allLabel = stringResource(R.string.source_feed_all_genres)
    // "All" leads the grid and carries the empty id, so tapping it drops the genre filter again.
    val tiles = remember(categories, allLabel) {
        listOf(SourceCategory(DISCOVER_ALL_CATEGORY_ID, allLabel)) + categories
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(DiscoverCategoryTileSpacing)) {
        tiles.chunked(columns).forEach { row ->
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(DiscoverCategoryTileSpacing),
            ) {
                row.forEach { category ->
                    Box(Modifier.weight(1f)) {
                        DiscoverCategoryTile(
                            category = category,
                            selected = category.id == selectedId,
                            onClick = { onSelect(category.id) },
                        )
                    }
                }
                // A short last row keeps every tile as wide as a full row's.
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun DiscoverCategoryTile(category: SourceCategory, selected: Boolean, onClick: () -> Unit) {
    val brush = remember(category.id, category.title) { discoverCategoryBrush(category) }
    val shape = remember { ContinuousRoundedRectangle(DiscoverCategoryTileCorner) }
    val selectionBorder = if (selected) {
        Modifier.border(DiscoverCategoryTileBorder, Color.White.copy(alpha = 0.9f), shape)
    } else Modifier
    Box(
        modifier = Modifier.fillMaxWidth()
            .aspectRatio(DiscoverCategoryTileAspect)
            .clip(shape)
            .background(brush)
            .then(selectionBorder)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.BottomStart,
    ) {
        Text(
            text = category.title,
            color = Color.White,
            style = IosTypography.headline,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * The same genre always gets the same pair of colours: the palette is picked by a hash of the id (the name
 * for the "All" tile), so a refresh never reshuffles the grid.
 */
private fun discoverCategoryBrush(category: SourceCategory): Brush {
    val seed = category.id.ifEmpty { category.title }
        .fold(0) { hash, character -> hash * 31 + character.code }
    val index = (seed and Int.MAX_VALUE) % DiscoverCategoryGradients.size
    val (start, end) = DiscoverCategoryGradients[index]
    return Brush.linearGradient(listOf(start, end))
}

@Composable
private fun SourceDiscoverCard(item: SourceItem, featured: Boolean, onClick: () -> Unit) {
    if (featured) {
        Box(Modifier.fillMaxWidth().aspectRatio(1.12f).clip(ContinuousRoundedRectangle(22.dp)).clickable(onClick = onClick)) {
            AsyncImage(item.artworkUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .72f)), startY = 280f)))
            SfIcon("music.note", null, Modifier.align(Alignment.TopStart).padding(18.dp), tint = Color.White, size = 38.dp, weight = FontWeight.Bold)
            Column(Modifier.align(Alignment.BottomStart).padding(18.dp)) {
                val playlist = (item as? SourceItem.PlaylistItem)?.playlist
                Text(playlist?.subtitle.orEmpty().ifBlank { stringResource(R.string.app_tab_explore) },
                    style = IosTypography.caption, color = Color.White.copy(alpha = .82f))
                Text(item.title, style = IosTypography.title2, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
                playlist?.playCount?.let { count ->
                    Text("▶  ${sourcePlaylistPlayCount(count)}", style = IosTypography.subheadline,
                        color = Color.White.copy(alpha = .82f), modifier = Modifier.padding(top = 6.dp))
                }
            }
        }
    } else {
        val track = (item as? SourceItem.TrackItem)?.track
        val alternateVersion = trackAlternateVersionAction(track?.ref, item.title, track?.hasAlternateVersion == true)
        Column(Modifier.fillMaxWidth().clickable(onClick = alternateVersion?.onRowClick ?: onClick)) {
            val shape = ContinuousRoundedRectangle(16.dp)
            Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape).homeArtworkBorder(shape)) {
                AsyncImage(item.artworkUrl, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                (item as? SourceItem.PlaylistItem)?.playlist?.playCount?.let { count ->
                    Row(Modifier.align(Alignment.TopEnd).padding(6.dp)
                        .background(Color.Black.copy(alpha = 0.42f), ContinuousRoundedRectangle(50))
                        .padding(horizontal = 7.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                        SfIcon("play.fill", null, tint = Color.White, size = 11.dp)
                        Spacer(Modifier.width(3.dp))
                        Text(sourcePlaylistPlayCount(count), style = IosTypography.caption, color = Color.White, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Spacer(Modifier.height(7.dp))
            Text(item.title, style = IosTypography.subheadline, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (alternateVersion != null) AlternateVersionBadge(onClick = alternateVersion.onBadgeClick)
        }
    }
}


private fun sourcePlaylistPlayCount(count: Long): String = when {
    count >= 100_000_000L -> String.format(java.util.Locale.getDefault(), "%.1f亿", count / 100_000_000.0)
    count >= 10_000L -> String.format(java.util.Locale.getDefault(), "%.1f万", count / 10_000.0)
    else -> count.toString()
}

internal fun sourceLibraryPages(collections: Set<LibraryCollection>, downloads: Boolean): List<LibraryPage> = buildList {
    if (LibraryCollection.LIKED_TRACKS in collections) add(LibraryPage.Songs)
    if (LibraryCollection.CREATED_PLAYLISTS in collections || LibraryCollection.SAVED_PLAYLISTS in collections) add(LibraryPage.Playlists)
    if (LibraryCollection.SAVED_ALBUMS in collections) add(LibraryPage.Albums)
    if (downloads) add(LibraryPage.Downloads)
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun sourceLibrarySearchQueue(id: String, title: String, tracks: List<Track>, index: Int): ListQueue? {
    if (index !in tracks.indices) return null
    return ListQueue(id, title, tracks.map { track ->
        val item = track.toMediaMetadata().toMediaItem()
        item.mediaId to item
    }, startIndex = index)
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun SourceLibraryScreen(
    isNavigationTab: Boolean = true,
    initialCollection: LibraryCollection? = null,
    category: LibraryPage? = null,
    viewModel: SourceContentViewModel = hiltViewModel(key = "source-library:${category?.name ?: initialCollection?.name ?: "main"}"),
    createdViewModel: SourceContentViewModel? = null,
) {
    val context = LocalContext.current
    val localPreferences = com.ljyh.mei.ui.local.LocalAppPreferences.current
    val preferences = localPreferences ?: context.dataStore.data.collectAsState(initial = null).value
    if (preferences == null) { MeiloXLoadingPage(stringResource(category?.titleRes ?: R.string.app_tab_library)); return }
    val style = preferences?.get(LibraryStyleKey).toEnum(LibraryStyle.Default)
    val state by viewModel.state.collectAsState()
    val selectedId by viewModel.selectedProviderId.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val provider = providers.firstOrNull { it.id == selectedId }
    val available = (provider as? LibraryCapability)?.collections.orEmpty()
    val corePages = sourceLibraryPages(available, preferences?.get(DownloadsEnabledKey) != false)
    val featureRoutes = (provider as? FeatureContribution)?.featureRoutes.orEmpty()
    val hasHistory = preferences?.get(ListeningHistoryEnabledKey) != false
    val player = LocalPlayerConnection.current
    val overviewPages = remember(corePages, hasHistory) {
        LibraryPage.entries.filter { it in corePages || it == LibraryPage.History && hasHistory }
    }
    val pages = remember(overviewPages) { overviewPages }
    val savedDefault = LibraryPage.entries.firstOrNull { it.name == preferences?.get(LibraryDefaultPageKey) }
    val defaultPage = savedDefault
    val initialPage = category ?: when (initialCollection) {
        LibraryCollection.CREATED_PLAYLISTS, LibraryCollection.SAVED_PLAYLISTS -> LibraryPage.Playlists
        LibraryCollection.SAVED_ALBUMS -> LibraryPage.Albums
        else -> defaultPage?.takeIf { it in pages } ?: pages.firstOrNull() ?: LibraryPage.Songs
    }
    var selectedPage by rememberSaveable(selectedId, category, initialCollection) { mutableStateOf(initialPage) }
    val page = category ?: selectedPage.takeIf { it in pages } ?: pages.firstOrNull() ?: LibraryPage.Songs
    var showArtists by rememberSaveable(selectedId) { mutableStateOf(initialCollection == LibraryCollection.FOLLOWED_ARTISTS) }
    var playlistFilter by rememberSaveable(selectedId) { mutableStateOf("all") }
    val collection = when {
        showArtists -> LibraryCollection.FOLLOWED_ARTISTS
        page == LibraryPage.Playlists -> if (LibraryCollection.SAVED_PLAYLISTS in available) LibraryCollection.SAVED_PLAYLISTS else LibraryCollection.CREATED_PLAYLISTS
        page == LibraryPage.Albums -> LibraryCollection.SAVED_ALBUMS
        else -> LibraryCollection.LIKED_TRACKS
    }
    val needsCreated = page == LibraryPage.Playlists && collection != LibraryCollection.CREATED_PLAYLISTS && LibraryCollection.CREATED_PLAYLISTS in available
    val resolvedCreatedViewModel: SourceContentViewModel? = createdViewModel
        ?: if (needsCreated) hiltViewModel(key = "source-library-created:${category?.name ?: "main"}") else null
    val createdState = resolvedCreatedViewModel?.state?.collectAsState()?.value
    val listState = rememberSaveable(selectedId, page, showArtists, saver = LazyListState.Saver) { LazyListState() }
    val nav = LocalNavController.current
    val openPage: (LibraryPage) -> Unit = { value ->
        if (style == LibraryStyle.Default && category == null) selectedPage = value
        else Screen.LibraryCategory.navigate(nav) { addPath(value.name) }
    }
    val bottom = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()
    val landscape = rememberDeviceInfo().isLandscape
    val colors = LocalGlassColors.current
    val tabPosition = remember { Animatable(pages.indexOf(page).coerceAtLeast(0).toFloat(), 0.001f) }
    val title = stringResource(if (category == null) R.string.app_tab_library else page.titleRes)
    var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var searchActive by rememberSaveable { mutableStateOf(false) }
    val selection = remember(selectedId, collection) { mutableStateOf<Pair<Track, Rect>?>(null) }
    val trackMenuAnchor = rememberTrackMenuAnchorState()
    val focus = LocalFocusManager.current
    val play = rememberSourceQueuePlayer("source-library:$selectedId:${collection.name}", libraryCollectionTitle(collection))
    val playAll = rememberSourceQueuePlayer("source-library:$selectedId:${collection.name}", libraryCollectionTitle(collection),
        randomStart = true)
    fun playVisible(tracks: List<Track>, index: Int, randomStart: Boolean = false) {
        if (query.text.isNotBlank()) {
            sourceLibrarySearchQueue("source-library-search:$selectedId:${collection.name}", libraryCollectionTitle(collection), tracks, index)
                ?.let { player?.playQueue(it, randomStart = randomStart) }
        } else if (randomStart) playAll(tracks, index) else play(tracks, index)
    }
    SourceBrowseScrollRequests(listState)
    val categoryOverview = style == LibraryStyle.AppleMusic && category == null && initialCollection == null && !showArtists
    val hasCoreCollection = collection in available && page !in setOf(LibraryPage.History, LibraryPage.Downloads)
    val libraryRequest = remember(collection) { SourceContentRequest.Library(collection) }
    val createdLibraryRequest = remember { SourceContentRequest.Library(LibraryCollection.CREATED_PLAYLISTS) }
    LaunchedEffect(collection, page, selectedId, categoryOverview, hasCoreCollection, resolvedCreatedViewModel) {
        if (!categoryOverview && hasCoreCollection) viewModel.open(libraryRequest)
        if (!categoryOverview && needsCreated) resolvedCreatedViewModel?.open(createdLibraryRequest)
    }
    var appliedDefault by rememberSaveable { mutableStateOf(false) }
    val needsDefaultRedirect = !appliedDefault && category == null && initialCollection == null &&
        (defaultPage != null && defaultPage in overviewPages && (style == LibraryStyle.AppleMusic || selectedPage != defaultPage) ||
            defaultPage == LibraryPage.History && preferences?.get(ListeningHistoryEnabledKey) != false)
    LaunchedEffect(preferences, selectedId, provider, needsDefaultRedirect) {
        if (!needsDefaultRedirect || preferences == null || selectedId.isBlank() || provider == null) return@LaunchedEffect
        appliedDefault = true
        if (defaultPage != null && defaultPage in overviewPages) {
            if (style == LibraryStyle.AppleMusic) Screen.LibraryCategory.navigate(nav) { addPath(defaultPage!!.name) }
            else openPage(defaultPage!!)
        } else if (defaultPage == LibraryPage.History && preferences?.get(ListeningHistoryEnabledKey) != false) Screen.History.navigate(nav)
    }
    if (categoryOverview) {
        MeiloXPinnedListPage(title = stringResource(R.string.app_tab_library), bottomPadding = bottom,
            horizontalContentPadding = 6.dp, largeTitleHorizontalPadding = 14.dp,
            verticalArrangement = Arrangement.spacedBy(0.dp), backgroundColor = if (colors.isDark) colors.groupedBackground else Color.White,
            onNavigateBack = if (isNavigationTab) null else ({ nav.navigateUp() })) {
            overviewPages.forEachIndexed { index, pageItem -> item("source-library-category:${pageItem.name}") {
                GlasmioListRow(title = stringResource(pageItem.titleRes), leading = { SfIcon(pageItem.symbol, null, tint = colors.accent) },
                    showTopSeparator = index > 0, onClick = { Screen.LibraryCategory.navigate(nav) { addPath(pageItem.name) } })
            } }
            if (LibraryCollection.FOLLOWED_ARTISTS in available) item("source-library-artists") {
                GlasmioListRow(title = "关注歌手", systemName = "person.2", onClick = { showArtists = true })
            }
        }
        return
    }
    if (page == LibraryPage.Downloads && !showArtists) {
        LibraryDownloadsPage(isNavigationTab, category != null, pages, openPage, listState, tabPosition)
        return
    }
    val revisionFlow = (provider as? AccountRevisionCapability)?.accountRevision
    val accountRevision = revisionFlow.observedAccountRevision()
    val requiresSignIn = provider?.status == SourceStatus.NEEDS_CONFIGURATION ||
        listOfNotNull(state.takeIf { hasCoreCollection }, createdState?.takeIf { needsCreated }).any { loaded ->
            loaded.providerId == selectedId && loaded.providerVersion == provider?.version &&
                (revisionFlow == null || loaded.accountRevision == accountRevision) && !loaded.loading &&
                (loaded.error == SourceErrorCode.AUTH_REQUIRED || loaded.error == SourceErrorCode.AUTH_EXPIRED ||
                    loaded.error == null && !loaded.cachedSnapshot &&
                    SourceCapability.ACCOUNT in provider?.capabilities.orEmpty() && loaded.account == null)
        }
    if (requiresSignIn) {
        MeiloXPinnedListPage(title = title, bottomPadding = bottom,
            onNavigateBack = if (isNavigationTab) null else ({ nav.navigateUp() }),
            ) {
            if (category == null) item("signed-out-downloads") {
                GlasmioGroupedList {
                    GlasmioListRow(title = stringResource(R.string.app_tab_library_downloads),
                        leading = { SfIcon(LibraryPage.Downloads.symbol, null, tint = colors.accent) },
                        showTopSeparator = false,
                        onClick = { Screen.LibraryCategory.navigate(nav) { addPath(LibraryPage.Downloads.name) } })
                }
            }
            item("source-library-sign-in") {
                Box(Modifier.fillParentMaxSize(), contentAlignment = Alignment.Center) {
                    GlasmioCard(modifier = Modifier.padding(24.dp), onClick = { }) {
                        Column(Modifier.padding(horizontal = 28.dp, vertical = 24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            SfIcon("person.crop.circle", null, size = 42.dp)
                            Text(stringResource(R.string.library_sign_in), modifier = Modifier.padding(top = 12.dp))
                        }
                    }
                }
            }
        }
        return
    }
    val featureOwner = "$selectedId:${System.identityHashCode(provider)}:${provider?.version.orEmpty()}:${accountRevision.orEmpty()}"
    val online = remember(context) { dagger.hilt.android.EntryPointAccessors.fromApplication(context, SourceLibraryOnlineEntryPoint::class.java) }
    val historyViewModel: HistoryViewModel? = if (page == LibraryPage.History && !showArtists) sourceLibraryFeatureViewModel("library-history:$featureOwner") {
        HistoryViewModel(online.history())
    } else null
    val historyState = historyViewModel?.state?.collectAsState()?.value ?: HistoryUiState()
    val ownState = if (!hasCoreCollection) SourceContentState(providerId = selectedId)
        else state.takeIf { it.providerId == selectedId } ?: SourceContentState(providerId = selectedId, loading = true)
    // Locating needs the provider to enumerate the whole collection; a provider without that index
    // cannot answer the question, so the control stays hidden instead of failing on tap.
    val canLocateLikedTrack = hasCoreCollection && page == LibraryPage.Songs && !showArtists &&
        provider?.status == SourceStatus.READY && provider is CatalogIndexCapability
    val extra = createdState?.takeIf { needsCreated && it.providerId == selectedId }
    val displayed = remember(page, showArtists, playlistFilter, collection, ownState.items, extra?.items) {
        if (page == LibraryPage.Playlists && !showArtists) when (playlistFilter) {
            "created" -> if (collection == LibraryCollection.CREATED_PLAYLISTS) ownState.items else extra?.items.orEmpty()
            "saved" -> if (collection == LibraryCollection.SAVED_PLAYLISTS) ownState.items else emptyList()
            else -> (extra?.items.orEmpty() + ownState.items).distinctBy { it.ref }
        } else ownState.items
    }
    val filtered = remember(displayed, query.text) {
        val needle = query.text.trim()
        if (needle.isEmpty()) displayed
        else displayed.filter { item -> item.title.contains(needle, true) || when (item) {
            is SourceItem.TrackItem -> item.track.artists.any { it.name.contains(needle, true) } || item.track.album.title.contains(needle, true)
            is SourceItem.PlaylistItem -> item.playlist.creatorName.contains(needle, true)
            is SourceItem.AlbumItem -> item.album.artists.any { it.name.contains(needle, true) }
            is SourceItem.ArtistItem -> item.artist.name.contains(needle, true)
        } }
    }
    val filteredTracks = remember(filtered) {
        filtered.mapNotNull { (it as? SourceItem.TrackItem)?.track }
    }
    val currentFilteredTracks = rememberUpdatedState(filteredTracks)
    val playingMetadata = player?.mediaMetadata?.collectAsStateWithLifecycle()
    val playingTrack = remember(playingMetadata) {
        derivedStateOf(structuralEqualityPolicy()) { playingMetadata?.value?.trackRef }
    }
    // Local function references can compare equal even when their captured source queue changes.
    val currentPlayVisible = rememberUpdatedState<(List<Track>, Int, Boolean) -> Unit> { tracks, index, randomStart ->
        playVisible(tracks, index, randomStart)
    }
    val rowPaddingModifier = remember(landscape) { Modifier.padding(horizontal = if (landscape) 0.dp else 4.dp) }
    val lastFilteredRef = filtered.lastOrNull()?.ref
    val combined = ownState.copy(items = displayed, loading = ownState.loading || extra?.loading == true,
        hasMore = ownState.hasMore || extra?.hasMore == true, error = ownState.error ?: extra?.error)
    fun refresh(fromPull: Boolean = false): Boolean {
        fun refreshCollection(owner: SourceContentViewModel, request: SourceContentRequest.Library): Boolean {
            if (fromPull) return owner.refreshOnPull(request, selectedId)
            owner.refresh()
            return false
        }
        return when (page) {
            LibraryPage.History -> false
            else -> {
                val coreRefreshing = hasCoreCollection && refreshCollection(viewModel, libraryRequest)
                val createdRefreshing = needsCreated && resolvedCreatedViewModel != null &&
                    refreshCollection(resolvedCreatedViewModel, createdLibraryRequest)
                coreRefreshing || createdRefreshing
            }
        }
    }
    fun more() {
        val pageSize = if (query.text.isBlank()) 30 else 100
        if (ownState.hasMore) viewModel.loadMore(pageSize)
        if (extra?.hasMore == true) resolvedCreatedViewModel?.loadMore(pageSize)
    }
    LaunchedEffect(query.text, ownState.nextCursor, extra?.nextCursor, combined.loading) {
        if (query.text.isNotBlank() && !combined.loading && combined.error == null && combined.hasMore) { delay(250); more() }
    }
    val showsLargeTitle = !landscape
    val collapseState = rememberMeiloXTitleCollapseState(listState, showsLargeTitle)
    val scrollEdgeState = rememberGlasmioHeaderScrollEdgeState(listState)
    val collapseProvider = remember(collapseState) { { collapseState.value } }
    val scrollEdgeProvider = remember(scrollEdgeState) { { scrollEdgeState.value } }
    val collectionLoading = combined.loading || ownState.refreshing || extra?.refreshing == true || historyState.isRefreshing
    var pullRefreshing by remember(page, collection, featureOwner) { mutableStateOf(false) }
    LaunchedEffect(pullRefreshing, collectionLoading) {
        if (!collectionLoading) pullRefreshing = false
    }
    val emptyText = if (query.text.isNotBlank()) stringResource(R.string.no_search_results) else libraryCollectionEmpty(collection, playlistFilter)
    val shareContent = if (
        LocalLibrarySharePresenter.current != null && !landscape &&
        page == LibraryPage.Songs && !showArtists && hasCoreCollection
    ) remember(listState) { LibraryShareContent() } else null
    val sharePageStable = rememberUpdatedState(!collectionLoading && combined.error == null)
    val shareContentStable = remember(shareContent, listState, isNavigationTab) {
        derivedStateOf {
            if (shareContent == null || shareContent.mayHaveNativeContent ||
                (isNavigationTab && shareContent.mountedProfileImages == 0) ||
                !sharePageStable.value || pullRefreshing || searchActive || query.text.isNotEmpty() ||
                listState.isScrollInProgress || tabPosition.isRunning
            ) return@derivedStateOf false
            if (shareContent.requests.any { !it.stablePixels }) return@derivedStateOf false
            val activeArtworks = shareContent.requests.mapTo(HashSet()) { it.key }
            val visibleItems = listState.layoutInfo.visibleItemsInfo
            visibleItems.any { val key = it.key; key is String && key in activeArtworks } && visibleItems.all {
                when (val key = it.key) {
                    "source-library-large-title", "source-library-search", "source-library-pages",
                    "source-library-play-all", "source-library-top-divider" -> true
                    else -> key is String && key in activeArtworks
                }
            }
        }
    }
    registerMeiloXNavigationViewport(listState)
    MeiloXPinnedPage(title = title, bottomPadding = bottom, collapseProgressProvider = collapseProvider,
        scrollBarState = listState,
        topBarBlurProgressProvider = scrollEdgeProvider,
        onNavigateBack = if (isNavigationTab) null else ({ nav.navigateUp() }),
        actions = { listOfNotNull(
            if (page == LibraryPage.Playlists && PlaylistEditAction.CREATE in (provider as? PlaylistEditCapability)?.playlistEditActions.orEmpty()) meiloxHeaderAction("source-library-create", "新建歌单", { navigateSourcePlaylistEditor(nav, selectedId) }) { SfIcon("plus", null) } else null,
            if (page == LibraryPage.History && historyState.canClearLocalHistory && historyViewModel != null)
                meiloxHeaderAction("source-library-clear-history", stringResource(R.string.clear_history), historyViewModel::clearHistory) { SfIcon("trash", null) } else null,
        ) }) { contentPadding ->
        Box(Modifier.fillMaxSize()) {
            val columns = (rememberDeviceInfo().screenWidthDp.dp / 180.dp).toInt().coerceAtLeast(2)
            LibraryCollectionRefresh(
                enabled = hasCoreCollection || historyViewModel != null,
                isRefreshing = pullRefreshing && collectionLoading,
                topPadding = contentPadding.calculateTopPadding(),
                onRefresh = {
                    if (!collectionLoading) {
                        pullRefreshing = refresh(fromPull = true)
                    }
                },
            ) {
                LazyColumn(state = listState,
                    modifier = Modifier.fillMaxSize().trackPressViewport(),
                    contentPadding = glasmioHorizontalContentPadding(PaddingValues(
                    start = if (landscape) 32.dp else 16.dp, end = if (landscape) 32.dp else 16.dp,
                    top = contentPadding.calculateTopPadding() + if (landscape) LandscapeSearchTopAdjustment else 0.dp,
                    bottom = contentPadding.calculateBottomPadding())), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    if (showsLargeTitle) item("source-library-large-title") {
                        Text(
                            title, style = IosTypography.largeTitle, color = colors.content,
                            modifier = Modifier.meiloxLargeTitleMotion(collapseState)
                                .offset(y = (-10).dp).padding(vertical = 6.dp).padding(bottom = 12.dp),
                        )
                    }
                    item("source-library-search") { GlasmioSearchBar(query = query, onQueryChange = { query = it }, active = searchActive,
                        onActiveChange = { searchActive = it }, onClose = { query = TextFieldValue(); searchActive = false },
                        placeholder = stringResource(R.string.search_bar_search), closeContentDescription = stringResource(R.string.cancel),
                        onSearch = { focus.clearFocus() }, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) }
                    if (category == null && !showArtists) item("source-library-pages") { GlasmioSegmentedControl(
                        items = pages.map { it to stringResource(it.titleRes) }, selected = page, onSelected = openPage,
                        positionAnimation = tabPosition, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) }
                    if (page == LibraryPage.Playlists && !showArtists) item("source-library-filter") { GlasmioSegmentedControl(
                        items = listOf("all" to stringResource(R.string.library_filter_all), "created" to stringResource(R.string.library_filter_created), "saved" to stringResource(R.string.library_filter_subscribed)),
                        selected = playlistFilter, onSelected = { playlistFilter = it }, modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)) }
                    if (page == LibraryPage.Songs && !showArtists && filtered.isNotEmpty()) item("source-library-play-all") {
                        LibraryShareIndication(shareContent) {
                            GlasmioGroupedList(Modifier.padding(bottom = 12.dp)) {
                                GlasmioListRow(title = stringResource(R.string.library_play_all), systemName = "play.fill", showTopSeparator = false,
                                    onClick = { playVisible(filteredTracks, 0, randomStart = true) })
                            }
                        }
                    }
                    if (page == LibraryPage.History && !showArtists) {
                        libraryHistoryItems(historyState, player, query.text.trim())
                    } else {
                    if (page in setOf(LibraryPage.Playlists, LibraryPage.Songs) && !showArtists && filtered.isNotEmpty()) item("source-library-top-divider") {
                        HorizontalDivider(Modifier.padding(horizontal = if (landscape) 0.dp else 4.dp),
                            thickness = 0.5.dp, color = songListDividerColor())
                    }
                    if (page == LibraryPage.Albums || showArtists) {
                        items(filtered.chunked(columns), key = { row -> "source-library-grid:${row.first().ref}" }) { row ->
                            Row(Modifier.fillMaxWidth().padding(bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                row.forEach { item -> LibraryGridItem(title = item.title, subtitle = when (item) {
                                    is SourceItem.AlbumItem -> item.album.artists.joinToString(" / ") { it.name }
                                    else -> ""
                                }, cover = item.artworkUrl, onClick = { navigateSourceContent(nav, item.ref) }, modifier = Modifier.weight(1f),
                                    captionSpacing = 8.dp, titleStyle = IosTypography.body.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)) }
                                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
                            }
                        }
                    } else items(filtered, key = { "source-library-row:${it.ref}" }) { item ->
                        when (item) {
                            is SourceItem.TrackItem -> {
                                val artwork = remember(shareContent, item.ref) {
                                    shareContent?.let { LibraryShareArtwork(it, "source-library-row:${item.ref}") }
                                }
                                val artistText = remember(item.track.artists) {
                                    item.track.artists.joinToString(" / ") { it.name }
                                }
                                val detailText = remember(landscape, item.track.durationMs) {
                                    if (landscape) formatDuration(item.track.durationMs) else ""
                                }
                                val trackRef = item.ref
                                val onTrackClick = remember(trackRef) {
                                    {
                                        val tracks = currentFilteredTracks.value
                                        val idx = tracks.indexOfFirst { it.ref == trackRef }
                                        if (idx >= 0) currentPlayVisible.value(tracks, idx, false)
                                    }
                                }
                                val onTrackMore = remember(item.track, selection) {
                                    { rect: Rect -> selection.value = item.track to rect }
                                }
                                val isCurrentTrack by remember(playingTrack, trackRef) {
                                    derivedStateOf(structuralEqualityPolicy()) { playingTrack.value == trackRef }
                                }
                                CompositionLocalProvider(LocalLibraryShareArtwork provides artwork) {
                                    LandscapeMediaRow(modifier = rowPaddingModifier, landscape = landscape,
                                        image = item.artworkUrl, title = item.title, artist = artistText,
                                        detail = detailText, album = item.track.album.title,
                                        isCurrentTrack = isCurrentTrack, fullWidthTrackPress = true,
                                        favorite = true, showDivider = item.ref != lastFilteredRef,
                                        copyNamesOnLongPress = true,
                                        onClick = onTrackClick,
                                        onMore = onTrackMore, menuAnchorState = trackMenuAnchor, trackRef = item.ref,
                                        hasAlternateVersion = item.track.hasAlternateVersion)
                                }
                            }
                            is SourceItem.PlaylistItem -> {
                                val onPlaylistClick = remember(nav, item.ref) {
                                    { navigateSourceContent(nav, item.ref) }
                                }
                                LandscapeMediaRow(modifier = rowPaddingModifier, image = item.artworkUrl,
                                    title = item.title, artist = item.playlist.creatorName, detail = stringResource(R.string.playlist_song_count, item.playlist.trackCount),
                                    onClick = onPlaylistClick, navigationArrow = true,
                                    showPressIndication = true, showDivider = item.ref != lastFilteredRef)
                            }
                            else -> Unit
                        }
                    }
                        if (hasCoreCollection) sourceBrowseStatus(combined, filtered.size, emptyText,
                            emptySymbol = if (showArtists) SfSymbol.PersonFilled else page.symbol,
                            trackSkeleton = page == LibraryPage.Songs && !showArtists,
                            onRetry = { refresh() }, onLoadMore = ::more, onConfigure = { })
                    }

                }
            }
            if (canLocateLikedTrack && !searchActive && query.text.isBlank() && filtered.isNotEmpty()) {
                SourceTrackLocateButton(
                    viewModel, libraryRequest, ownState, listState,
                    // Search, play actions, divider, and the optional title and page tabs.
                    leadingItems = 3 + (if (landscape) 0 else 1) + (if (category == null) 1 else 0),
                    modifier = Modifier.align(Alignment.BottomEnd),
                )
            }
        }
    }
    SourceTrackActions(
        selection, viewModel, menuAnchorState = trackMenuAnchor,
        canDetachShareBackdrop = shareContent?.let { { shareContentStable.value } },
    )
}


@dagger.hilt.EntryPoint
@dagger.hilt.InstallIn(dagger.hilt.components.SingletonComponent::class)
internal interface SourceLibraryOnlineEntryPoint {
    fun history(): com.ljyh.mei.di.repository.HistoryRepository
}

@Composable
private inline fun <reified T : ViewModel> sourceLibraryFeatureViewModel(key: String, noinline instantiate: () -> T): T {
    val factory = remember(key) {
        object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <V : ViewModel> create(modelClass: Class<V>): V = instantiate() as V
        }
    }
    return androidx.lifecycle.viewmodel.compose.viewModel(key = key, factory = factory)
}

private fun LazyListScope.sourceBrowseStatus(
    state: SourceContentState,
    itemCount: Int,
    emptyText: String,
    horizontalPadding: Dp = 0.dp,
    emptySymbol: SfSymbol? = null,
    trackSkeleton: Boolean = false,
    onRetry: () -> Unit,
    onLoadMore: () -> Unit,
    onConfigure: () -> Unit,
) {
    if (state.loading) item("source-content-loading") {
        if (trackSkeleton) SourceTrackBrowseLoading() else SourceBrowseLoading()
    }
    state.error?.let { error ->
        item("source-content-error") {
            GlasmioGroupedList(Modifier.padding(horizontal = horizontalPadding, vertical = 10.dp)) {
                GlasmioListRow(title = sourceBrowseErrorText(error), trailing = { Text("重试") },
                    showTopSeparator = false, showDisclosure = false, onClick = onRetry)
                if (error == SourceErrorCode.AUTH_REQUIRED || error == SourceErrorCode.AUTH_EXPIRED) {
                    GlasmioListRow(title = "配置音源", onClick = onConfigure)
                }
            }
        }
    }
    if (!state.loading && state.error == null && !state.hasMore && itemCount == 0) item("source-content-empty") {
        if (emptySymbol != null) EmptyState(emptyText, emptySymbol)
        else GlasmioGroupedList(Modifier.padding(horizontal = horizontalPadding, vertical = 10.dp)) {
            GlasmioListRow(title = emptyText, showTopSeparator = false, showDisclosure = false)
        }
    }
    if (!state.loading && state.hasMore && state.error == null) item("source-content-next:${state.nextOffset}") {
        LaunchedEffect(state.providerId, state.providerVersion, state.accountRevision, state.nextOffset, state.nextCursor) {
            onLoadMore()
        }
        if (trackSkeleton) SourceTrackBrowseLoading() else SourceBrowseLoading()
    }
}

@Composable
private fun SourceBrowseLoading() {
    Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
        MeiloXProgressIndicator(size = 24.dp, color = LocalGlassColors.current.accent)
    }
}

@Composable
private fun SourceTrackBrowseLoading() {
    ShimmerHost {
        repeat(3) {
            TrackItemShimmer(isTablet = false, flatDetailStyle = true, showArtwork = true)
        }
    }
}

@Composable
private fun SourceBrowseScrollRequests(listState: LazyListState) {
    val nav = LocalNavController.current
    val entry = com.ljyh.mei.ui.navigation.LocalMeiRoute.current?.let(nav::backStackEntry)
        ?: nav.currentBackStackEntry
    val scrollToTop by entry?.savedStateHandle?.getStateFlow("scrollToTop", false)?.collectAsState(initial = false)
        ?: remember { mutableStateOf(false) }
    LaunchedEffect(scrollToTop, listState) {
        if (scrollToTop) {
            listState.animateScrollToItem(0)
            entry?.savedStateHandle?.set("scrollToTop", false)
        }
    }
}

private fun libraryCollectionTitle(collection: LibraryCollection): String = when (collection) {
    LibraryCollection.LIKED_TRACKS -> "收藏歌曲"
    LibraryCollection.CREATED_PLAYLISTS -> "自建歌单"
    LibraryCollection.SAVED_PLAYLISTS -> "收藏歌单"
    LibraryCollection.SAVED_ALBUMS -> "收藏专辑"
    LibraryCollection.FOLLOWED_ARTISTS -> "关注歌手"
}

@Composable
private fun libraryCollectionEmpty(collection: LibraryCollection, playlistFilter: String): String = when (collection) {
    LibraryCollection.LIKED_TRACKS -> stringResource(R.string.library_empty_songs)
    LibraryCollection.CREATED_PLAYLISTS, LibraryCollection.SAVED_PLAYLISTS -> stringResource(when (playlistFilter) {
        "created" -> R.string.library_empty_created_playlists
        "saved" -> R.string.library_empty_subscribed_playlists
        else -> R.string.library_empty_collected
    })
    LibraryCollection.SAVED_ALBUMS -> stringResource(R.string.library_empty_albums)
    LibraryCollection.FOLLOWED_ARTISTS -> "暂无关注歌手"
}

internal fun sourceBrowseErrorText(code: SourceErrorCode): String = when (code) {
    SourceErrorCode.AUTH_REQUIRED -> "请先登录此音源"
    SourceErrorCode.AUTH_EXPIRED -> "登录已失效，请更新音源配置"
    SourceErrorCode.MISSING_PROVIDER -> "此音源已移除或停用"
    SourceErrorCode.UNSUPPORTED -> "此音源暂不支持这项功能"
    SourceErrorCode.NOT_FOUND -> "内容已不可用"
    SourceErrorCode.TIMEOUT -> "加载超时"
    SourceErrorCode.PLUGIN, SourceErrorCode.INVALID_RESPONSE -> "音源返回异常"
    SourceErrorCode.NETWORK -> "网络连接失败"
    else -> "内容暂不可用"
}
