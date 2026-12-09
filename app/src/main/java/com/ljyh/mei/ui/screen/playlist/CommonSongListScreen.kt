package com.ljyh.mei.ui.screen.playlist

import com.ljyh.mei.source.api.SourceMotionArtwork
import com.ljyh.mei.ui.component.item.TrackMenuAnchorState
import com.ljyh.mei.ui.component.item.trackPressViewport
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.paging.compose.LazyPagingItems
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCanvasBackdrop
import com.ljyh.mei.constants.DetailPageHorizontalPadding
import com.ljyh.mei.constants.PlaylistCoverStyle
import com.ljyh.mei.constants.PlaylistCoverStyleKey
import com.ljyh.mei.constants.PlaylistTrackTableHeaderKey
import com.ljyh.mei.data.model.mediaId
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.ui.component.playlist.rememberCoverBackground
import com.ljyh.mei.ui.component.shimmer.ShimmerHost
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.local.LocalPlayerConnection
import com.ljyh.mei.ui.navigation.MeiloXDetailTitlePosition
import com.ljyh.mei.ui.navigation.MeiloXVerticalScrollBar
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.navigation.MeiloXPinnedPage
import com.ljyh.mei.ui.navigation.meiloxHeaderAction
import com.ljyh.mei.ui.navigation.rememberMeiloXDetailTitleProgress
import com.ljyh.mei.ui.component.MotionPlayerCache
import com.ljyh.mei.ui.screen.playlist.component.MotionHeroFrameState
import com.ljyh.mei.ui.screen.playlist.component.MotionHeroFrameUnderlay
import com.ljyh.mei.ui.screen.playlist.component.PlaylistHeader
import com.ljyh.mei.ui.screen.playlist.component.TrackItemShimmer
import com.ljyh.mei.ui.screen.playlist.component.playlistTrackItems
import com.ljyh.mei.utils.rememberEnumPreference
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.LocalGroupedListBackgroundAlpha
import io.github.neoruaa.glasmio.core.SheetGroupedListBackgroundAlpha
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.rememberGlasmioMenuAnchorState
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.scaffold.GlasmioHeaderAction
import io.github.neoruaa.glasmio.scaffold.GlasmioHeaderCollapseDefaults
import io.github.neoruaa.glasmio.scaffold.GlasmioHeaderSearchState
import io.github.neoruaa.glasmio.scaffold.rememberGlasmioHeaderSearch
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioCascadingMenu
import io.github.neoruaa.glasmio.ui.GlasmioCascadingMenuItem

enum class SongListLandscapeLayout {
    Stacked,
    Split,
    AlbumHeader,
}

/** Original song-list presentation shared by every source; identity belongs to callbacks. */
data class SongListDetailData(
    val title: String,
    val count: Int,
    val subscriberCount: Long = 0,
    val cover: String = "",
    val coverList: List<String> = emptyList(),
    val creatorName: String = "",
    val tracks: List<MediaMetadata> = emptyList(),
    val playCount: Long? = null,
    val isSubscribed: Boolean = false,
    /** The moving clips of the cover, when the source published any. */
    val motion: SourceMotionArtwork? = null,
)

@dagger.hilt.android.lifecycle.HiltViewModel
class DetailArtworkViewModel @javax.inject.Inject constructor(
    private val colors: com.ljyh.mei.di.repository.ColorRepository,
) : androidx.lifecycle.ViewModel() {
    fun getCachedColor(url: String) = colors.getFromMemory(url)
    suspend fun getOrExtractColor(url: String) = colors.getColorOrExtract(com.ljyh.mei.AppContext.instance, url)
    fun getCachedCoverIsDark(url: String) = colors.getCachedCoverIsDark(url)
    suspend fun getCoverIsDarkOrExtract(url: String) = colors.getCoverIsDarkOrExtract(com.ljyh.mei.AppContext.instance, url)
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun SongListDetailScreen(
    uiData: SongListDetailData,
    pagingItems: LazyPagingItems<MediaMetadata>? = null,
    isLoading: Boolean,
    onPlayAll: () -> Unit,
    onHeaderAction: () -> Unit,
    onDownload: (() -> Unit)? = null,
    headerActionIcon: ImageVector,
    headerActionLabel: String,
    isSubscribed: Boolean = uiData.isSubscribed,
    headerActionPending: Boolean = false,
    showHeaderAction: Boolean = true,
    onTrackClick: (MediaMetadata, Int) -> Unit,
    onBack: () -> Unit,
    playlistSearchQuery: String = "",
    isPlaylistSearchActive: Boolean = false,
    onPlaylistSearchQueryChange: ((String) -> Unit)? = null,
    onPlaylistSearchActiveChange: (Boolean) -> Unit = {},
    detailSearchLabel: String? = null,
    onShufflePlay: () -> Unit = onPlayAll,
    detailMenu: List<io.github.neoruaa.glasmio.ui.GlasmioCascadingMenuItem>? = null,
    selectionMode: Boolean = false,
    selectedTrackIds: Set<String> = emptySet(),
    onSelectionDone: () -> Unit = {},
    detailMenuTitle: String =
        androidx.compose.ui.res.stringResource(com.ljyh.mei.R.string.album_menu_title),
    listState: androidx.compose.foundation.lazy.LazyListState =
        androidx.compose.foundation.lazy.rememberLazyListState(),
    headerMetadata: String? = null,
    copyTitle: Boolean = false,
    footer: (androidx.compose.foundation.lazy.LazyListScope.() -> Unit)? = null,
    /** Items that belong under the header but above the first track, such as an album's note. */
    aboveTracks: (androidx.compose.foundation.lazy.LazyListScope.() -> Unit)? = null,
    /** Opens the creator's page (an album's artist). */
    onCreatorClick: (() -> Unit)? = null,
    /** The album's editorial note, shown above the action row. */
    albumDescription: String? = null,
    /** Opens the full note. */
    onAlbumDescriptionMore: (() -> Unit)? = null,
    loadingTrackCount: Int = 0,
    searchResultsLoading: Boolean = false,
    useCoverBackground: Boolean = false,
    usePlaylistTrackStyle: Boolean = useCoverBackground,
    showTrackArtwork: Boolean = true,
    hasLoadedContent: Boolean = true,
    trackNumber: (MediaMetadata, Int) -> Int = { _, index -> index + 1 },
    landscapeLayout: SongListLandscapeLayout = SongListLandscapeLayout.Stacked,
    usePlaylistPortraitHeader: Boolean = false,
    favoriteTrackIds: Set<String> = emptySet(),
    onTrackMore: (MediaMetadata, Rect) -> Unit,
    overlayContent: @Composable BoxScope.() -> Unit = {},
    artwork: DetailArtworkViewModel = hiltViewModel(),
    trackMenuAnchorState: TrackMenuAnchorState? = null,
) {
    val playerConnection = LocalPlayerConnection.current
    val currentTrackId = playerConnection?.mediaMetadata?.collectAsState()?.value?.mediaId
    val isPlaying = playerConnection?.isPlaying?.collectAsState()?.value == true
    var detailMenuOpen by remember { mutableStateOf(false) }
    val detailMenuAnchor = rememberGlasmioMenuAnchorState()
    val device = rememberDeviceInfo()
    val adaptiveLandscape = device.isLandscape && landscapeLayout != SongListLandscapeLayout.Stacked
    val horizontalHeader = adaptiveLandscape && landscapeLayout == SongListLandscapeLayout.AlbumHeader
    val bottomPadding =
        LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()
    val playlistTrackTableHeader by rememberPreference(PlaylistTrackTableHeaderKey, false)
    val actionSearch = onPlaylistSearchQueryChange?.let { onQueryChange ->
        rememberGlasmioHeaderSearch(
            active = isPlaylistSearchActive,
            initialQuery = TextFieldValue(playlistSearchQuery),
            onQueryChange = { onQueryChange(it.text) },
            onSearch = {},
            onDismiss = { onPlaylistSearchActiveChange(false) },
            placeholder = detailSearchLabel ?: "搜索歌名、歌手或专辑",
            cancelLabel = "关闭搜索",
        )
    }
    // A phone page is tall, so it takes the tall clip; a tablet page is square and takes the square one.
    val tallMotion = !device.isLandscape && !device.isTablet
    val motion = uiData.motion
    val motionUrl = motion?.let { if (tallMotion) it.tallUrl ?: it.squareUrl else it.squareUrl ?: it.tallUrl }
    // A moving cover tints the page from the colour Apple publishes for its preview frame: the tall clip's
    // on a phone, the square one's on a tablet.
    val motionColor = remember(motion, tallMotion) {
        (if (tallMotion) motion?.tallBgColor else motion?.squareBgColor)
            ?.let { Color(android.graphics.Color.parseColor("#$it")) }
    }
    // The same condition the header lays a full-bleed hero out with.
    val motionHero = tallMotion && motion?.tallUrl != null && motionColor != null
    // The full-bleed frame is drawn by the page rather than the list: the list's overscroll layer clips
    // to its own moved bounds, which would cut the stretch at the pulled-down edge.
    val motionHeroFrame = remember { MotionHeroFrameState() }
    // The static-to-moving transition belongs to the page, not to the cover: scrolling the cover out and
    // back must not replay it with a fresh player.
    val motionRevealed = remember(motionUrl) { mutableStateOf(false) }
    // The clip's player outlives the cover item, so a cover that scrolls back is already moving.
    val motionPlayerCache = remember { MotionPlayerCache() }
    val pageLifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(motionPlayerCache, pageLifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                androidx.lifecycle.Lifecycle.Event.ON_PAUSE -> motionPlayerCache.pause()
                androidx.lifecycle.Lifecycle.Event.ON_RESUME -> motionPlayerCache.play()
                else -> Unit
            }
        }
        pageLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            pageLifecycleOwner.lifecycle.removeObserver(observer)
            motionPlayerCache.release()
        }
    }
    // The frame layer only exists for the phone hero, so a window that turns wide drops it instead of
    // leaving the portrait frame behind over the wide layout.
    val motionHeroUnderlay: (@Composable BoxScope.() -> Unit)? = if (motionHero) {
        {
            MotionHeroFrameUnderlay(
                state = motionHeroFrame,
                revealed = motionRevealed.value,
                onRevealed = { motionRevealed.value = true },
                playerCache = motionPlayerCache,
                modifier = Modifier.matchParentSize(),
            )
        }
    } else {
        null
    }
    val coverStyle by rememberEnumPreference(PlaylistCoverStyleKey, PlaylistCoverStyle.Combination)
    val backgroundCover =
        if (useCoverBackground) {
            when (coverStyle) {
                PlaylistCoverStyle.FirstSongImage -> uiData.coverList.firstOrNull() ?: uiData.cover
                else -> uiData.cover
            }
        } else ""
    val coverBackground =
        rememberCoverBackground(
            coverUrl = backgroundCover,
            getCachedColor = artwork::getCachedColor,
            getOrExtractColor = artwork::getOrExtractColor,
            ownerKey = artwork,
            motionColor = motionColor,
        )
    val headerBackdropBrush = rememberUpdatedState(coverBackground.brush)
    val headerBackdrop =
        if (useCoverBackground) {
            // Observe the animation during sampling so its changes invalidate the glass layer.
            rememberCanvasBackdrop { drawRect(brush = headerBackdropBrush.value) }
        } else null
    val listBackgroundAlpha =
        if (useCoverBackground) {
            SheetGroupedListBackgroundAlpha
        } else LocalGroupedListBackgroundAlpha.current
    val layoutState =
        rememberSongListLayoutState(listState, isContentReady = !isLoading && hasLoadedContent)

    // The page's horizontal content padding. The list applies it to every item, so a full-bleed hero has
    // to grow past exactly this much on both sides to reach the screen's edges.
    val horizontalContentPadding =
        if (horizontalHeader) 32.dp
        else if (usePlaylistTrackStyle) {
            if (device.isLandscape) DetailPageHorizontalPadding else 20.dp
        } else 16.dp

    CompositionLocalProvider(LocalGroupedListBackgroundAlpha provides listBackgroundAlpha) {
        Box(Modifier.fillMaxSize()) {
            val hero: @Composable (Modifier) -> Unit = { titleModifier ->
                val headerContent: @Composable () -> Unit = {
                    PlaylistHeader(
                        // A full-bleed hero reaches the screen's edges, so it takes no side inset.
                        modifier = Modifier.padding(
                            horizontal = if (!device.isLandscape && usePlaylistTrackStyle && !motionHero) 4.dp else 0.dp
                        ),
                        title = uiData.title,
                        titleModifier = titleModifier,
                        copyTitle = copyTitle,
                        metadata = headerMetadata,
                        cover = uiData.cover,
                        coverList = uiData.coverList,
                        creator = uiData.creatorName,
                        onCreatorClick = onCreatorClick,
                        description = albumDescription,
                        onDescriptionMore = onAlbumDescriptionMore,
                        onPlayAll = onPlayAll,
                        onShufflePlay = onShufflePlay,
                        onDownload = onDownload,
                        actionIcon = headerActionIcon,
                        actionLabel = headerActionLabel,
                        count = uiData.count,
                        playCount = uiData.playCount ?: -1L,
                        subscribeCount = uiData.subscriberCount,
                        isSubscribed = isSubscribed,
                        isSubscriptionPending = headerActionPending,
                        showSubscriptionAction = showHeaderAction,
                        onSubscribed = { onHeaderAction() },
                        detailAction = useCoverBackground,
                        horizontal = horizontalHeader,
                        isLoading = isLoading,
                        allowActionScroll = adaptiveLandscape,
                        topPadding = if (!device.isLandscape) 12.dp else if (adaptiveLandscape && landscapeLayout == SongListLandscapeLayout.Split) 0.dp else 16.dp,
                        portrait = !device.isLandscape,
                        playlistPortrait = usePlaylistPortraitHeader && !device.isLandscape,
                        motionUrl = motionUrl,
                        tallMotion = tallMotion && motion?.tallUrl != null,
                        motionBackground = coverBackground.color.takeIf { motionColor != null },
                        motionPreviewUrl = motion?.tallPreviewUrl,
                        heroBleed = horizontalContentPadding,
                        heroListState = layoutState,
                        heroFrameState = motionHeroFrame,
                        motionRevealed = motionRevealed.value,
                        onMotionRevealed = { motionRevealed.value = true },
                        motionPlayerCache = motionPlayerCache,
                    )
                }
                if (isLoading) {
                    ShimmerHost { headerContent() }
                } else if (headerBackdrop != null) {
                    CompositionLocalProvider(LocalGlassBackdrop provides headerBackdrop) {
                        headerContent()
                    }
                } else {
                    headerContent()
                }
            }
            SongListDetailPage(
                aboveTracks = aboveTracks,
                title = uiData.title,
                subtitle = uiData.creatorName.takeIf { it.isNotBlank() },
                listState = layoutState,
                backgroundColor = coverBackground.color,
                backgroundBrush = coverBackground.brush.takeIf { useCoverBackground },
                bottomPadding = if (selectionMode) 84.dp else bottomPadding,
                horizontalContentPadding = horizontalContentPadding,
                splitHeader = adaptiveLandscape && landscapeLayout == SongListLandscapeLayout.Split,
                heroTitleBelowCover = !horizontalHeader,
                hero = hero,
                // The full-bleed frame is drawn by the page, under the list: the list's overscroll layer
                // clips to its own moved bounds, which would cut the stretch at the pulled-down edge.
                underlay = motionHeroUnderlay,
                onNavigateBack = if (selectionMode) onSelectionDone else onBack,
                actionSearch = actionSearch,
                actions = {
                    val searchAction =
                        if (onPlaylistSearchQueryChange != null) {
                            listOf(
                                meiloxHeaderAction(
                                    "search",
                                    detailSearchLabel ?: "搜索歌单",
                                    { onPlaylistSearchActiveChange(true) },
                                ) {
                                    SfIcon(SfSymbol.Search, null)
                                }
                            )
                        } else emptyList()
                    val detailAction =
                        when {
                            selectionMode ->
                                listOf(
                                    meiloxHeaderAction(
                                        "done",
                                        androidx.compose.ui.res.stringResource(
                                            com.ljyh.mei.R.string.done
                                        ),
                                        onSelectionDone,
                                    ) {
                                        Text(
                                            androidx.compose.ui.res.stringResource(
                                                com.ljyh.mei.R.string.done
                                            ),
                                            color = LocalGlassColors.current.accent,
                                        )
                                    }
                                )
                            detailMenu != null ->
                                listOf(
                                    meiloxHeaderAction(
                                        "detail-menu",
                                        detailMenuTitle,
                                        { detailMenuOpen = true },
                                        enabled = !isLoading,
                                        menuAnchor = detailMenuAnchor,
                                    ) {
                                        SfIcon(SfSymbol.Ellipsis, null)
                                    }
                                )
                            else -> emptyList()
                        }
                    searchAction + detailAction
                },
            ) {
                if (!isLoading) {
                    playlistTrackItems(
                        pagingItems = pagingItems,
                        staticTracks = uiData.tracks,
                        isTablet = device.isTablet && device.isLandscape,
                        showTableHeader = playlistTrackTableHeader,
                        onTrackClick = onTrackClick,
                        selectionMode = selectionMode,
                        selectedTrackIds = selectedTrackIds,
                        flatDetailStyle = usePlaylistTrackStyle,
                        showArtwork = showTrackArtwork,
                        showDuration = adaptiveLandscape &&
                            landscapeLayout == SongListLandscapeLayout.AlbumHeader,
                        currentTrackId = currentTrackId,
                        isPlaying = isPlaying,
                        favoriteTrackIds = favoriteTrackIds,
                        showLeadingDivider = useCoverBackground,
                        trackNumber = trackNumber,
                        onMoreClick = onTrackMore,
                        menuAnchorState = trackMenuAnchorState,
                        emptyMessage =
                            playlistSearchQuery.takeIf { it.isNotBlank() && !searchResultsLoading }
                                ?.let { "未找到匹配的歌曲" },
                    )
                    // Request the next page at the end of the loaded tracks, before any placeholders.
                    footer?.invoke(this)
                }
                val pendingTrackCount = if (isLoading) maxOf(uiData.count, loadingTrackCount) else loadingTrackCount
                if (pendingTrackCount > 0) {
                    items(
                        count = pendingTrackCount,
                        key = { index -> "playlist-loading-track:$index" },
                        contentType = { "track-skeleton" },
                    ) {
                        ShimmerHost {
                            TrackItemShimmer(
                                isTablet = device.isTablet && device.isLandscape,
                                flatDetailStyle = usePlaylistTrackStyle,
                                showArtwork = showTrackArtwork,
                                showDuration = adaptiveLandscape &&
                                    landscapeLayout == SongListLandscapeLayout.AlbumHeader,
                            )
                        }
                    }
                }
            }

            if (detailMenuOpen && detailMenu != null) {
                io.github.neoruaa.glasmio.ui.GlasmioCascadingMenu(
                    anchorBounds = detailMenuAnchor.bounds,
                    items = detailMenu,
                    menuAnchorState = detailMenuAnchor,
                    title = detailMenuTitle,
                    expandedDescription =
                        androidx.compose.ui.res.stringResource(com.ljyh.mei.R.string.menu_expanded),
                    collapsedDescription =
                        androidx.compose.ui.res.stringResource(
                            com.ljyh.mei.R.string.menu_collapsed
                        ),
                    onDismiss = { detailMenuOpen = false },
                )
            }

            overlayContent()
        }
    }
}

@Composable
internal fun rememberSongListLayoutState(
    contentState: LazyListState,
    isContentReady: Boolean,
): LazyListState {
    // Measuring a single placeholder with restored content state would clamp its saved position.
    val loadingState = remember { LazyListState() }
    return if (isContentReady) contentState else loadingState
}

/** Small reusable iOS action used by callers that still expose a text action. */
@Composable
fun ActionButton(
    icon: ImageVector,
    text: String,
    onClick: () -> Unit,
    color: androidx.compose.ui.graphics.Color = LocalGlassColors.current.secondaryContent,
) {
    GlasmioButton(onClick = onClick) {
        SfIcon(SfSymbol.Ellipsis, text, size = 18.dp, tint = color)
        Text(
            text,
            style = IosTypography.caption,
            color = color,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

@Composable
internal fun SongListDetailPage(
    title: String,
    subtitle: String?,
    listState: LazyListState,
    backgroundColor: Color,
    backgroundBrush: Brush?,
    bottomPadding: Dp,
    horizontalContentPadding: Dp,
    splitHeader: Boolean,
    hero: (@Composable (Modifier) -> Unit)?,
    /** Drawn under the list, for a full-bleed hero that has to stretch past the pulled-down edge. */
    underlay: (@Composable BoxScope.() -> Unit)? = null,
    onNavigateBack: () -> Unit,
    heroTitleBelowCover: Boolean = true,
    actionSearch: GlasmioHeaderSearchState? = null,
    actions: @Composable () -> List<GlasmioHeaderAction>,
    /** Items that belong under the header but above the first track, such as an album's note. */
    aboveTracks: (LazyListScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    val titlePosition = if (heroTitleBelowCover && hero != null) {
        remember(listState, splitHeader) { MeiloXDetailTitlePosition() }
    } else null
    val titleProgress = titlePosition?.let {
        rememberMeiloXDetailTitleProgress(it) { !splitHeader && listState.firstVisibleItemIndex > 0 }
    }
    val titleProgressProvider = titleProgress?.let { progress -> { progress.value } }
    val pageModifier = titlePosition?.pageModifier ?: Modifier
    val titleModifier = titlePosition?.titleModifier ?: Modifier
    if (!splitHeader) {
        MeiloXPinnedListPage(
            title = title,
            subtitle = subtitle,
            listState = listState,
            backgroundColor = backgroundColor,
            backgroundBrush = backgroundBrush,
            bottomPadding = bottomPadding,
            horizontalContentPadding = horizontalContentPadding,
            showsLargeTitle = false,
            modifier = pageModifier,
            underlay = underlay,
            collapseProgressProvider = titleProgressProvider,
            verticalArrangement = Arrangement.spacedBy(0.dp),
            onNavigateBack = onNavigateBack,
            actionSearch = actionSearch,
            actions = actions,
        ) {
            if (hero != null) item(key = "playlist-hero") { hero(titleModifier) }
            aboveTracks?.invoke(this)
            content()
        }
        return
    }
    val heroScrollState = rememberScrollState()
    val blurDistancePx = with(LocalDensity.current) {
        GlasmioHeaderCollapseDefaults.EnterBreakpoint.toPx().coerceAtLeast(1f)
    }
    val topBarBlurProgress by remember(heroScrollState, listState, blurDistancePx) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0) 1f
            else (heroScrollState.value / blurDistancePx).coerceAtMost(1f)
        }
    }
    MeiloXPinnedPage(
        title = title,
        scrollBarState = listState,
        modifier = pageModifier,
        subtitle = subtitle,
        backgroundColor = backgroundColor,
        backgroundBrush = backgroundBrush,
        bottomPadding = bottomPadding,
        onNavigateBack = onNavigateBack,
        actionSearch = actionSearch,
        actions = actions,
        topBarBlurProgress = topBarBlurProgress,
        collapseProgressProvider = titleProgressProvider,
    ) { padding ->
        val panePadding = remember(padding, horizontalContentPadding) {
            object : PaddingValues by padding {
                override fun calculateLeftPadding(layoutDirection: LayoutDirection) = horizontalContentPadding
                override fun calculateRightPadding(layoutDirection: LayoutDirection) = horizontalContentPadding
            }
        }
        // Keep the opaque cover gradient available to button blending inside the scroll-edge fade layer.
        val blendBackground = backgroundBrush?.takeIf { topBarBlurProgress > 0f }
        Row(Modifier.fillMaxSize().then(blendBackground?.let { Modifier.background(it) } ?: Modifier)) {
            Box(Modifier.weight(1f).fillMaxHeight()) {
                Column(
                    Modifier.fillMaxSize()
                        .testTag("DetailHeroPane")
                        .verticalScroll(heroScrollState)
                        .padding(panePadding),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    hero?.invoke(titleModifier)
                }
                MeiloXVerticalScrollBar(
                    heroScrollState,
                    Modifier.align(Alignment.CenterEnd),
                    trackPadding = PaddingValues(top = padding.calculateTopPadding(), bottom = padding.calculateBottomPadding()),
                )
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.weight(1f).fillMaxHeight().testTag("DetailTrackPane").trackPressViewport(),
                contentPadding = panePadding,
            ) {
                // Preserve the hero slot so list indices survive orientation changes.
                item(key = "playlist-hero") {}
                aboveTracks?.invoke(this)
                content()
            }
        }
    }
}
