package com.ljyh.mei.ui.screen.podcast

import android.net.Uri
import com.ljyh.mei.ui.component.AutomaticPagination
import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.component.home.homeArtworkBorder
import com.ljyh.mei.ui.component.item.rememberTrackMenuAnchorState
import com.ljyh.mei.ui.component.item.FixedCardCaption
import io.github.neoruaa.glasmio.core.swipeBackExcluded
import com.ljyh.mei.ui.component.utils.rememberAlertContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import com.ljyh.mei.ui.screen.playlist.rememberDetailSelection
import com.ljyh.mei.ui.screen.playlist.DetailSelectionToolbar
import com.ljyh.mei.ui.screen.playlist.detailMenuItems
import com.ljyh.mei.ui.screen.playlist.matchesPlaylistSearch
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import coil3.compose.AsyncImage
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.R
import com.ljyh.mei.constants.HomeRowHorizontalPadding
import com.ljyh.mei.constants.homeCardSpacing
import com.ljyh.mei.constants.homePlaylistCardSize
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.mediaId
import com.ljyh.mei.data.model.toSourceTrack
import com.ljyh.mei.source.shared.OnlinePodcast as Podcast
import com.ljyh.mei.source.shared.VOICE_COLLECTION_KIND
import com.ljyh.mei.data.model.toMediaItem
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.playback.queue.ListQueue
import com.ljyh.mei.ui.component.globalProfileHeaderAction
import com.ljyh.mei.ui.component.item.Track
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioSegmentedControl
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.navigation.MeiNavigator
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalContentPadding
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalEdgeToEdge
import com.ljyh.mei.ui.local.LocalPlayerConnection
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.ui.screen.main.library.component.groupedLazyItems
import com.ljyh.mei.ui.screen.playlist.component.PlaylistHeader
import com.ljyh.mei.ui.screen.playlist.component.PlaylistShimmer
import com.ljyh.mei.ui.screen.playlist.component.PlaylistSurface
import com.ljyh.mei.ui.screen.playlist.component.formatCompactCount
import com.ljyh.mei.utils.rememberPreference

private const val MaxAutomaticRestorationPages = 3

internal fun Podcast.navigateToPodcastDetail(navigator: MeiNavigator) {
    Screen.PodcastDetail.navigate(navigator) {
        addPath(Uri.encode(id))
        addQuery("providerId", Uri.encode(providerId))
        if (isVoiceCollection) addQuery("kind", VOICE_COLLECTION_KIND)
    }
}

@Composable
internal fun Podcast.personalPodcastSubtitle(): String? = when {
    isPrivate -> stringResource(R.string.private_playlist_only_me)
    !host?.nickname.isNullOrBlank() -> host?.nickname
    isVoiceCollection -> stringResource(R.string.library_filter_created)
    else -> category
}

@Composable
fun PodcastScreen(
    viewModel: PodcastViewModel = hiltViewModel(),
    isNavigationTab: Boolean = false,
) {
    val state by viewModel.state.collectAsState()
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current
    val bottomPadding = insets.asPaddingValues().calculateBottomPadding()
    val isVisitor = !state.isSignedIn
    val listState = rememberLazyListState()
    val personalLoading = state.isSubscriptionsLoading || state.isCreatedPodcastsLoading
    var pullRefreshing by remember { mutableStateOf(false) }
    LaunchedEffect(personalLoading) {
        if (!personalLoading) pullRefreshing = false
    }
    val colors = LocalGlassColors.current
    val pageBackground = if (state.selectedTab == PodcastTab.Subscriptions || colors.isDark) {
        colors.groupedBackground
    } else {
        Color.White
    }

    LaunchedEffect(state.selectedTab, isVisitor) {
        if (state.selectedTab == PodcastTab.Subscriptions && !isVisitor) {
            viewModel.ensureSubscriptionsLoaded()
        }
    }

    MeiloXPinnedListPage(
        title = stringResource(R.string.podcasts),
        bottomPadding = bottomPadding,
        listState = listState,
        horizontalContentPadding = 0.dp,
        largeTitleHorizontalPadding = 16.dp,
        verticalArrangement = Arrangement.spacedBy(0.dp),
        onNavigateBack = if (isNavigationTab) null else ({ navController.navigateUp() }),
        actions = { listOfNotNull(if (isNavigationTab) globalProfileHeaderAction() else null) },
        backgroundColor = pageBackground,
        isRefreshing = pullRefreshing && personalLoading,
        onRefresh = if (state.selectedTab == PodcastTab.Subscriptions && !isVisitor) ({
            if (!personalLoading) {
                viewModel.refresh()
                val refreshed = viewModel.state.value
                pullRefreshing = refreshed.isSubscriptionsLoading || refreshed.isCreatedPodcastsLoading
            }
        }) else null,
    ) {
        item(key = "podcast-tabs") {
            Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(bottom = 22.dp)) {
                GlasmioSegmentedControl(
                    items = listOf(
                        PodcastTab.Discover to stringResource(R.string.podcast_discover),
                        PodcastTab.Subscriptions to stringResource(
                            if (state.supportsCreatedPodcasts) R.string.podcast_my_podcasts else R.string.podcast_my_subscriptions,
                        ),
                    ),
                    selected = state.selectedTab,
                    onSelected = viewModel::selectTab,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        if (state.selectedTab == PodcastTab.Discover) {
            if (state.isLoading && state.home == null) {
                item(key = "podcast-loading") { InlineLoadingState() }
            } else if (state.error != null && state.home == null) {
                item(key = "podcast-error") { InlineErrorState(state.error, viewModel::refresh) }
            }
            state.home?.categories?.takeIf(List<*>::isNotEmpty)?.let { categories ->
                item {
                    Box(Modifier.fillMaxWidth().padding(bottom = 22.dp)) {
                        PodcastCategorySelector(
                            categories = categories,
                            selectedCategoryId = state.selectedCategoryId,
                            onCategorySelected = viewModel::selectCategory,
                        )
                    }
                }
            }
            val visible = state.categoryPodcasts.takeIf { state.selectedCategoryId != null }
                ?: state.home?.personalized.orEmpty()
            item {
                Box(Modifier.fillMaxWidth().padding(bottom = 22.dp)) {
                    PodcastSection(
                        title = stringResource(
                            if (state.selectedCategoryId == null) R.string.podcast_for_you else R.string.podcast_category,
                        ),
                        podcasts = visible,
                        onClick = { it.navigateToPodcastDetail(navController) },
                    )
                }
            }
            state.home?.featured?.takeIf(List<*>::isNotEmpty)?.let { featured ->
                item {
                    PodcastSection(
                        title = stringResource(R.string.podcast_featured),
                        podcasts = featured,
                        onClick = { it.navigateToPodcastDetail(navController) },
                    )
                }
            }
        } else if (isVisitor) {
            item(key = "podcast-subscriptions-sign-in") {
                PodcastSubscriptionsEmptyState(
                    title = stringResource(
                        if (state.supportsCreatedPodcasts) R.string.podcast_personal_sign_in else R.string.podcast_subscriptions_sign_in,
                    ),
                    description = if (state.supportsCreatedPodcasts) null else stringResource(R.string.podcast_subscriptions_sign_in_description),
                    actionLabel = stringResource(R.string.library_sign_in),
                    onAction = { Screen.NeteaseLogin.navigate(navController) { viewModel.providerId?.let { addQuery("providerId", it) } } },
                )
            }
        } else {
            personalPodcastItems(state, viewModel, navController)
        }
    }
}

private fun LazyListScope.personalPodcastItems(
    state: PodcastUiState,
    viewModel: PodcastViewModel,
    navigator: MeiNavigator,
) {
    val subscriptionsError = state.subscriptionsError ?: state.subscriptionsLoadMoreError
    val initialSubscriptionLoad = !state.subscriptionsLoaded && subscriptionsError == null
    val loadingSubscriptions = state.isSubscriptionsLoading || state.isLoadingMoreSubscriptions
    val podcasts = state.personalPodcasts
    podcastRows(podcasts, navigator)
    if (state.hasCreatedPodcastFooter) {
        item("podcast-created-pagination") { CreatedPodcastFooter(state, viewModel) }
    }
    when {
        initialSubscriptionLoad -> item("podcast-subscriptions-loading") { InlineLoadingState() }
        state.subscriptionsError != null && !state.subscriptionsLoaded -> {
            item("podcast-subscriptions-error") { InlineErrorState(state.subscriptionsError, viewModel::refresh) }
        }
        state.hasMoreSubscriptions || loadingSubscriptions || subscriptionsError != null -> {
            item("podcast-subscriptions-pagination") {
                if (state.hasMoreSubscriptions && !loadingSubscriptions && subscriptionsError == null) {
                    AutomaticPagination(state.subscriptionOffset, viewModel::loadMoreSubscriptions)
                }
                PodcastPaginationFooter(
                    failureMessage = subscriptionsError,
                    onLoadMore = if (state.subscriptionsError != null) viewModel::refresh else viewModel::loadMoreSubscriptions,
                )
            }
        }
        podcasts.isEmpty() && !state.hasCreatedPodcastFooter -> item("podcast-subscriptions-empty") {
            PodcastSubscriptionsEmptyState(
                title = stringResource(
                    if (state.supportsCreatedPodcasts) R.string.podcast_empty_personal else R.string.podcast_empty_subscriptions,
                ),
                description = if (state.supportsCreatedPodcasts) null else stringResource(R.string.podcast_empty_subscriptions_description),
            )
        }
    }
}

private fun LazyListScope.podcastRows(podcasts: List<Podcast>, navigator: MeiNavigator) {
    groupedLazyItems(
        items = podcasts,
        key = { "personal-podcast:${it.providerId}:${it.id}" },
        contentType = "personal-podcast",
        horizontalPadding = 16.dp,
    ) { podcast, index ->
        GlasmioListRow(
            title = podcast.name,
            subtitle = podcast.personalPodcastSubtitle(),
            detail = stringResource(R.string.podcast_program_count, podcast.programCount),
            showTopSeparator = index > 0,
            leading = {
                AsyncImage(
                    model = podcast.picUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(44.dp).clip(ContinuousRoundedRectangle(10.dp)),
                )
            },
            showDisclosure = true,
            onClick = { podcast.navigateToPodcastDetail(navigator) },
        )
    }
}

@Composable
private fun PodcastCategorySelector(
    categories: List<com.ljyh.mei.source.shared.OnlinePodcastCategory>,
    selectedCategoryId: String?,
    onCategorySelected: (String?) -> Unit,
) {
    LazyRow(
        modifier = Modifier.fillMaxWidth().glasmioHorizontalEdgeToEdge().swipeBackExcluded(),
        contentPadding = glasmioHorizontalContentPadding(PaddingValues(horizontal = 16.dp)),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "podcast-category-recommended") {
            PodcastCategoryTab(
                title = stringResource(R.string.podcast_for_you),
                selected = selectedCategoryId == null,
                onClick = { onCategorySelected(null) },
            )
        }
        items(categories, key = { it.id }) { category ->
            PodcastCategoryTab(
                title = category.name,
                selected = selectedCategoryId == category.id,
                onClick = { onCategorySelected(category.id) },
            )
        }
    }
}

@Composable
private fun PodcastCategoryTab(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Text(
        text = title,
        color = if (selected) Color.White else LocalGlassColors.current.content,
        style = IosTypography.subheadline,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        maxLines = 1,
        modifier = Modifier
            .clip(ContinuousRoundedRectangle(50))
            .background(
                if (selected) MaterialTheme.colorScheme.primary
                else LocalGlassColors.current.groupedBackground,
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 15.dp, vertical = 7.dp),
    )
}

@Composable
private fun PodcastSection(
    title: String,
    podcasts: List<Podcast>,
    onClick: (Podcast) -> Unit,
) {
    val colors = LocalGlassColors.current
    val isLandscape = rememberDeviceInfo().isLandscape
    val cardSize = homePlaylistCardSize(isLandscape)
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = title,
            style = IosTypography.title2,
            fontWeight = FontWeight.Bold,
            color = colors.content,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth().glasmioHorizontalEdgeToEdge().swipeBackExcluded(),
            contentPadding = glasmioHorizontalContentPadding(PaddingValues(horizontal = HomeRowHorizontalPadding)),
            horizontalArrangement = Arrangement.spacedBy(homeCardSpacing(isLandscape)),
        ) {
            items(podcasts, key = { it.id }) { podcast ->
                PodcastRecommendationCard(podcast, cardSize, onClick)
            }
        }
    }
}

@Composable
private fun PodcastRecommendationCard(
    podcast: Podcast,
    cardSize: Dp,
    onClick: (Podcast) -> Unit,
) {
    val coverShape = ContinuousRoundedRectangle(8.dp)
    Column(
        modifier = Modifier.width(cardSize).clickable { onClick(podcast) },
    ) {
        AsyncImage(
            model = podcast.picUrl,
            contentDescription = podcast.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(coverShape).homeArtworkBorder(coverShape),
        )
        val subtitle = podcast.recommendation?.takeIf(String::isNotBlank)
            ?: podcast.host?.nickname?.takeIf(String::isNotBlank)
        FixedCardCaption(
            title = podcast.name,
            subtitle = subtitle.orEmpty(),
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
fun PodcastDetailScreen(
    id: String,
    viewModel: PodcastDetailViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsState()
    val navController = LocalNavController.current
    val playerConnection = LocalPlayerConnection.current
    val context = androidx.compose.ui.platform.LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val sourceViewModel: com.ljyh.mei.ui.screen.source.SourceContentViewModel = hiltViewModel()
    val detail = state.detail
    val hasDetail = detail != null
    val isVoiceCollection = detail?.podcast?.isVoiceCollection == true
    val showSubscription = hasDetail && state.canSubscribe && !isVoiceCollection && detail?.podcast?.isPrivate != true
    val queueId = if (isVoiceCollection) "voice_collection_$id" else "podcast_$id"
    var trackMenu by remember(id, hasDetail) { mutableStateOf<Pair<com.ljyh.mei.source.api.Track, androidx.compose.ui.geometry.Rect>?>(null) }
    val trackMenuAnchor = rememberTrackMenuAnchorState()
    val selection = rememberDetailSelection(id to hasDetail)
    val listState = rememberLazyListState()
    var restoredListIndex by remember(id, listState) { androidx.compose.runtime.mutableIntStateOf(listState.firstVisibleItemIndex) }
    var restorationRequests by remember(id) { androidx.compose.runtime.mutableIntStateOf(0) }
    var waitingForRestorationPage by remember(id) { mutableStateOf(false) }
    var restorationStopped by remember(id) { mutableStateOf(false) }
    val restorationTarget = detail?.let {
        minOf(restoredListIndex, maxOf(it.totalCount, it.podcast.programCount, it.programs.size))
    } ?: restoredListIndex
    val needsRestorationPage = detail != null && detail.hasMore && detail.programs.size < restorationTarget
    val restoringPrograms = needsRestorationPage && !restorationStopped &&
        (restorationRequests < MaxAutomaticRestorationPages || waitingForRestorationPage)
    var searchActive by rememberSaveable(id) { mutableStateOf(false) }
    var query by rememberSaveable(id) { mutableStateOf("") }
    var searchResults by remember(id, hasDetail) { mutableStateOf<List<com.ljyh.mei.source.shared.OnlinePodcastProgram>>(emptyList()) }
    var searching by remember(id, hasDetail) { mutableStateOf(false) }
    var searchError by remember(id, hasDetail) { mutableStateOf<String?>(null) }
    var pendingDownload by remember(id, hasDetail) { mutableStateOf<List<MediaMetadata>?>(null) }
    var preparingDownload by remember(id, hasDetail) { mutableStateOf(false) }
    val downloadPath by rememberPreference(com.ljyh.mei.constants.DownloadPathKey, com.ljyh.mei.utils.DownloadManager.getDefaultDownloadPath())
    val downloadQuality by com.ljyh.mei.utils.rememberEnumPreference(com.ljyh.mei.constants.DownloadQualityKey, com.ljyh.mei.constants.DownloadQuality.EXHIGH)
    LaunchedEffect(id) { viewModel.load(id) }
    LaunchedEffect(id, query, restoringPrograms, detail?.nextOffset, state.isLoading, state.isLoadingMore, state.loadMoreError) {
        if (query.isNotBlank() || !restoringPrograms || state.isLoading || state.isLoadingMore) return@LaunchedEffect
        waitingForRestorationPage = false
        if (state.loadMoreError != null || restorationRequests >= MaxAutomaticRestorationPages) {
            // A stale position or flaky page must not hide the episodes already loaded.
            listState.requestScrollToItem(0)
            restorationStopped = true
        } else {
            restorationRequests++
            waitingForRestorationPage = true
            viewModel.loadMore()
        }
    }
    LaunchedEffect(id, query, state.isLoading, hasDetail) {
        searchError = null
        if (!hasDetail && !state.isLoading) {
            searchActive = false
            query = ""
        }
        if (query.isBlank() || state.isLoading || detail == null) {
            searching = false
            return@LaunchedEffect
        }
        searching = true
        try {
            kotlinx.coroutines.delay(200)
            searchResults = viewModel.allPrograms(id).filter { it.toMediaMetadata().matchesPlaylistSearch(query) }
        } catch (error: kotlinx.coroutines.CancellationException) {
            throw error
        } catch (error: Exception) { searchError = error.message }
        finally { searching = false }
    }
    val displayedPrograms = if (query.isBlank()) detail?.programs.orEmpty() else searchResults
    val tracks = remember(displayedPrograms) { displayedPrograms.map { it.toMediaMetadata() } }
    val count = maxOf(detail?.totalCount ?: 0, detail?.podcast?.programCount ?: 0, detail?.programs?.size ?: 0)

    fun download(tracks: List<MediaMetadata>, quality: com.ljyh.mei.constants.MusicQuality) {
        scope.launch {
            try {
                val songs = tracks.map { track ->
                    val resolution = viewModel.resolveDownload(track, quality)
                    check(resolution.resource.cachePolicy != com.ljyh.mei.source.api.CachePolicy.NO_STORE)
                    com.ljyh.mei.playback.SongDownloadInfo(
                        songId = com.ljyh.mei.source.api.TrackRefCodec.storageKey(track.trackRef), url = resolution.resource.uri,
                        songTitle = track.title, songArtist = track.artists.map { it.name }, songAlbum = track.album.title,
                        songCover = track.coverUrl, duration = track.duration, quality = quality.text,
                        originTrackRef = track.trackRef, resolution = resolution,
                    )
                }
                check(songs.isNotEmpty()) { "No downloadable programs" }
                val queued = com.ljyh.mei.utils.DownloadManager.enqueue(
                    context = context, songs = songs, playlistName = detail?.podcast?.name.orEmpty(),
                    playlistId = queueId, downloadPath = downloadPath,
                )
                android.widget.Toast.makeText(context, resources.getString(R.string.detail_download_queued, queued), android.widget.Toast.LENGTH_SHORT).show()
            } catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (_: Exception) { android.widget.Toast.makeText(context, R.string.load_failed, android.widget.Toast.LENGTH_SHORT).show() }
        }
    }
    fun prepareDownload(quality: com.ljyh.mei.constants.MusicQuality? = null, ids: Set<String>? = null) {
        if (preparingDownload) return
        preparingDownload = true
        scope.launch {
            try {
                val selected = viewModel.allPrograms(id).filter { it.mainSongId != null }.map { it.toMediaMetadata() }
                    .filter { ids == null || it.mediaId in ids }
                if (selected.isEmpty()) {
                    android.widget.Toast.makeText(context, R.string.load_failed, android.widget.Toast.LENGTH_SHORT).show()
                } else if (quality == null) pendingDownload = selected else download(selected, quality)
            } catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (_: Exception) { android.widget.Toast.makeText(context, R.string.load_failed, android.widget.Toast.LENGTH_SHORT).show() }
            finally { preparingDownload = false }
        }
    }
    DetailSelectionToolbar(selection,
        onSelectAll = {
            viewModel.allPrograms(id).filter { it.mainSongId != null }.map { it.toMediaMetadata() }
                .filter { it.matchesPlaylistSearch(query) }.map { it.mediaId }.toSet()
        },
        onDownload = { prepareDownload(ids = selection.ids) },
    )
    fun refreshDetail() {
        restoredListIndex = listState.firstVisibleItemIndex
        restorationRequests = 0
        waitingForRestorationPage = false
        restorationStopped = false
        viewModel.load(id, true)
    }
    val menu = detailMenuItems(
        downloadTitle = stringResource(R.string.detail_podcast_download_all, count),
        subscriptionTitle = stringResource(if (detail?.podcast?.isSubscribed == true) R.string.detail_podcast_unsubscribe else R.string.podcast_subscribe),
        subscribed = detail?.podcast?.isSubscribed == true,
        onDownload = { prepareDownload(it) }, onSelect = selection::start,
        onSubscribe = viewModel::toggleSubscription,
        onRefresh = { selection.finish(); refreshDetail() },
        showSubscriptionAction = showSubscription,
    )
    fun play(trackId: String? = null, shuffle: Boolean = false) {
        val playable = detail?.programs.orEmpty().filter { it.mainSongId != null }
        val items = playable.map { it.toMediaMetadata().toMediaItem().let { song -> song.mediaId to song } }
        if (items.isEmpty()) return
        val index = if (shuffle) items.indices.random() else playable.indexOfFirst { it.mainSongId == trackId }.coerceAtLeast(0)
        playerConnection?.playQueue(ListQueue(queueId, detail?.podcast?.name.orEmpty(), items, index), shuffle = shuffle)
    }
    com.ljyh.mei.ui.screen.playlist.SongListDetailScreen(
        useCoverBackground = true,
        landscapeLayout = com.ljyh.mei.ui.screen.playlist.SongListLandscapeLayout.Split,
        uiData = com.ljyh.mei.ui.screen.playlist.SongListDetailData(
             title = detail?.podcast?.name.orEmpty(), count = count,
            subscriberCount = detail?.podcast?.subscriberCount ?: 0,
            cover = detail?.podcast?.picUrl.orEmpty(), coverList = emptyList(),
            creatorName = detail?.podcast?.host?.nickname.orEmpty(), tracks = tracks,
            playCount = detail?.podcast?.playCount, isSubscribed = detail?.podcast?.isSubscribed == true,
        ),
        isLoading = (state.isLoading && detail == null) || searching || (query.isBlank() && restoringPrograms),
        hasLoadedContent = detail != null,
        listState = listState,
        headerMetadata = listOfNotNull(
            stringResource(R.string.podcast_program_count, count),
            if (detail?.podcast?.isPrivate == true) stringResource(R.string.private_playlist_only_me) else null,
            detail?.podcast?.playCount?.takeUnless { isVoiceCollection }?.let { stringResource(R.string.song_wiki_play_count, formatCompactCount(it)) },
        ).joinToString(" · "),
        onPlayAll = { play() }, onShufflePlay = { play(shuffle = true) },
        headerActionIcon = Icons.Default.Add,
        headerActionLabel = stringResource(if (detail?.podcast?.isSubscribed == true) R.string.detail_podcast_unsubscribe else R.string.podcast_subscribe),
        onHeaderAction = viewModel::toggleSubscription,
        showHeaderAction = showSubscription,
        onTrackClick = { track, index ->
            if (displayedPrograms.getOrNull(index)?.mainTrackRef != null) {
                if (selection.active) selection.toggle(track.mediaId)
                else {
                    val items = displayedPrograms.filter { it.mainTrackRef != null }.map { it.toMediaMetadata().toMediaItem().let { song -> song.mediaId to song } }
                    val start = items.indexOfFirst { it.first == track.mediaId }.coerceAtLeast(0)
                    playerConnection?.playQueue(ListQueue(queueId, detail?.podcast?.name.orEmpty(), items, start))
                }
            }
        },
        onTrackMore = { track, anchor ->
            val index = tracks.indexOfFirst { it === track }
            if (displayedPrograms.getOrNull(index)?.mainTrackRef != null) trackMenu = track.toSourceTrack() to anchor
        },
        trackMenuAnchorState = trackMenuAnchor,
        overlayContent = {
            com.ljyh.mei.ui.screen.source.SourceTrackActions(
                trackMenu, { trackMenu = null }, sourceViewModel, menuAnchorState = trackMenuAnchor,
            )
        },
        detailMenu = menu, detailMenuTitle = stringResource(R.string.detail_podcast_menu),
        selectionMode = selection.active, selectedTrackIds = selection.ids, onSelectionDone = selection::finish,
        playlistSearchQuery = query, isPlaylistSearchActive = searchActive,
        detailSearchLabel = stringResource(R.string.detail_podcast_search),
        onPlaylistSearchQueryChange = { query = it },
        onPlaylistSearchActiveChange = { searchActive = it; if (!it) query = "" },
        onBack = { navController.navigateUp() },
        footer = {
            (searchError ?: state.error)?.let { error ->
                item(key = "podcast-detail-error") { InlineErrorState(error, ::refreshDetail) }
            }
            if (query.isBlank() && !restoringPrograms && (detail?.hasMore == true || state.isLoadingMore || state.loadMoreError != null)) {
                item(key = "podcast-program-pagination") {
                    if (detail?.hasMore == true && !state.isLoading && !state.isLoadingMore && state.loadMoreError == null) {
                        AutomaticPagination(id to detail.nextOffset, viewModel::loadMore)
                    }
                    PodcastPaginationFooter(state.loadMoreError, viewModel::loadMore)
                }
            }
        },
    )
    (if (hasDetail) rememberAlertContent(pendingDownload) else null)?.let { selected ->
        com.ljyh.mei.ui.component.DownloadConfirmDialog(
            visible = pendingDownload != null,
            currentQuality = downloadQuality, downloadPath = downloadPath,
            onDismiss = { pendingDownload = null },
            onConfirm = { pendingDownload = null; download(selected, downloadQuality.toMusicQuality()) },
            onGoToSettings = { pendingDownload = null; Screen.DownloadSettings.navigate(navController) },
            onGoToDownloadManage = { pendingDownload = null; Screen.DownloadManage.navigate(navController) },
        )
    }
}

@Composable
private fun InlineLoadingState() {
    Box(Modifier.fillMaxWidth().height(160.dp), contentAlignment = Alignment.Center) {
        MeiloXProgressIndicator()
    }
}

@Composable
private fun InlineErrorState(message: String?, retry: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 40.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            message ?: stringResource(R.string.load_failed),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        GlasmioButton(onClick = retry) { Text(stringResource(R.string.retry)) }
    }
}

@Composable
private fun PodcastSubscriptionsEmptyState(
    title: String,
    description: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 48.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        SfIcon(SfSymbol.Microphone, null, size = 42.dp, tint = LocalGlassColors.current.tertiaryContent)
        Text(
            title,
            style = IosTypography.headline,
            color = LocalGlassColors.current.content,
            modifier = Modifier.padding(top = 12.dp),
        )
        if (description != null) {
            Text(
                description,
                style = IosTypography.subheadline,
                color = LocalGlassColors.current.secondaryContent,
                modifier = Modifier.padding(top = 5.dp),
            )
        }
        if (actionLabel != null && onAction != null) {
            GlasmioButton(onClick = onAction, modifier = Modifier.padding(top = 16.dp)) {
                Text(actionLabel)
            }
        }
    }
}

internal val PodcastUiState.hasCreatedPodcastFooter: Boolean
    get() = isCreatedPodcastsLoading && (subscriptionsLoaded || subscriptionsError != null) ||
        isLoadingMoreCreatedPodcasts || hasMoreCreatedPodcasts ||
        createdPodcastsError != null || createdPodcastsLoadMoreError != null

@Composable
internal fun CreatedPodcastFooter(state: PodcastUiState, viewModel: PodcastViewModel) {
    if (state.isCreatedPodcastsLoading && state.createdPodcasts.isEmpty()) {
        InlineLoadingState()
    } else {
        PodcastPaginationFooter(
            failureMessage = if (state.createdPodcastsError != null || state.createdPodcastsLoadMoreError != null) {
                stringResource(R.string.load_failed)
            } else null,
            onLoadMore = if (state.createdPodcastsError != null) viewModel::retryCreatedPodcasts else viewModel::loadMoreCreatedPodcasts,
            canLoadMore = state.hasMoreCreatedPodcasts && !state.isCreatedPodcastsLoading && !state.isLoadingMoreCreatedPodcasts,
        )
    }
}

@Composable
fun PodcastPaginationFooter(
    failureMessage: String?,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    canLoadMore: Boolean = false,
) {
    Column(
        modifier.fillMaxWidth().padding(vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        if (failureMessage != null) {
            Text(
                failureMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            GlasmioButton(onClick = onLoadMore) { Text(stringResource(R.string.retry)) }
        } else if (canLoadMore) {
            GlasmioButton(onClick = onLoadMore) { Text(stringResource(R.string.podcast_load_more)) }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                MeiloXProgressIndicator(size = 18.dp)
                Spacer(Modifier.width(9.dp))
                Text(
                    stringResource(R.string.podcast_loading_more),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}
