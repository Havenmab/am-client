package com.ljyh.mei.ui.screen.source

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalWindowInfo
import com.ljyh.mei.ui.component.utils.horizontalBleed
import com.ljyh.mei.ui.local.LocalDetailContentInset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import com.ljyh.mei.data.model.mediaId
import com.ljyh.mei.ui.screen.playlist.SongListDetailData
import com.ljyh.mei.ui.screen.playlist.SongListDetailScreen
import com.ljyh.mei.ui.screen.playlist.SongListLandscapeLayout
import com.ljyh.mei.ui.screen.playlist.DetailSelectionToolbar
import com.ljyh.mei.ui.screen.playlist.PlaylistOrderError
import com.ljyh.mei.ui.screen.playlist.PlaylistOrderItem
import com.ljyh.mei.ui.screen.playlist.PlaylistOrderSheet
import com.ljyh.mei.ui.screen.playlist.PlaylistOrderState
import com.ljyh.mei.ui.screen.playlist.detailMenuItems
import com.ljyh.mei.ui.screen.playlist.rememberDetailSelection
import com.ljyh.mei.ui.screen.artist.*
import com.ljyh.mei.ui.screen.playlist.component.DetailTrackRow
import com.ljyh.mei.ui.screen.playlist.component.DetailTrackDivider
import com.ljyh.mei.ui.screen.playlist.component.TrackItemShimmer
import com.ljyh.mei.ui.component.shimmer.ShimmerHost
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.ui.component.playlist.AddToPlaylistSheet
import com.ljyh.mei.ui.component.playlist.CreatePlaylistSheet
import com.ljyh.mei.ui.component.playlist.rememberFavoriteTrackIds
import com.ljyh.mei.ui.component.sheet.MeiloXBottomSheet
import com.ljyh.mei.ui.component.sheet.rememberMeiloXSheetDismissal
import com.ljyh.mei.ui.component.item.TrackMenuAnchorState
import com.ljyh.mei.ui.component.item.rememberTrackMenuAnchorState
import com.ljyh.mei.ui.component.item.GroupedSongRow
import com.ljyh.mei.ui.component.item.LandscapeMediaRow
import com.ljyh.mei.utils.color.ColorExtractionUtils
import io.github.neoruaa.glasmio.core.IosTypography
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.media3.common.util.UnstableApi
import coil3.compose.AsyncImage
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.R
import com.ljyh.mei.constants.DownloadPathKey
import com.ljyh.mei.constants.DownloadQualityKey
import com.ljyh.mei.constants.AudioQuality
import com.ljyh.mei.data.model.toMediaItem
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.playback.queue.ListQueue
import com.ljyh.mei.playback.SongDownloadInfo
import com.ljyh.mei.source.api.*
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalContentPadding
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalEdgeToEdge
import com.ljyh.mei.ui.local.LocalPlayerConnection
import com.ljyh.mei.ui.navigation.MeiNavigator
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.navigation.meiloxHeaderAction
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.ui.screen.main.library.component.groupedLazyItems
import com.ljyh.mei.ui.screen.search.LoadingView
import com.ljyh.mei.ui.component.AutomaticPagination
import com.ljyh.mei.ui.component.DownloadConfirmDialog
import com.ljyh.mei.utils.DownloadManager
import com.ljyh.mei.utils.image.saveImageToGallery
import com.ljyh.mei.utils.rememberEnumPreference
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.core.swipeBackExcluded
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.glass.rememberGlasmioMenuAnchorState
import com.ljyh.mei.ui.component.item.TrackMenuTrigger
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioHeaderAction
import io.github.neoruaa.glasmio.ui.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun navigateSourceContent(nav: MeiNavigator, ref: ContentRef) {
    Screen.SourceContent.navigate(nav) {
        addPath(Uri.encode(ref.providerId)); addPath(ref.type.wireName); addPath(Uri.encode(ref.contentId))
    }
}

/** The full list behind an artist shelf's chevron. */
internal fun navigateSourceArtistWorks(nav: MeiNavigator, ref: ArtistRef, kind: ArtistShelfKind) {
    Screen.SourceArtistWorks.navigate(nav) {
        addPath(Uri.encode(ref.providerId)); addPath(Uri.encode(ref.artistId)); addPath(kind.name)
    }
}

internal fun navigateSourcePlaylistEditor(nav: MeiNavigator, providerId: String, ref: PlaylistRef? = null) {
    if (ref == null) Screen.SourcePlaylistCreate.navigate(nav) { addPath(Uri.encode(providerId)) }
    else Screen.SourcePlaylistEdit.navigate(nav) { addPath(Uri.encode(providerId)); addPath(Uri.encode(ref.playlistId)) }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun rememberSourceQueuePlayer(
    id: String,
    title: String,
    shuffle: Boolean? = null,
    preserveRepeatMode: Boolean = true,
    randomStart: Boolean = false,
): (List<Track>, Int) -> Unit {
    val player = LocalPlayerConnection.current
    return remember(player, id, title, shuffle, preserveRepeatMode, randomStart) {
        { tracks, index ->
            if (tracks.isNotEmpty() && index in tracks.indices && player != null) {
                val queue = ListQueue(
                    id = id, title = title,
                    items = tracks.map { track -> track.toMediaMetadata().toMediaItem().let { it.mediaId to it } },
                    startIndex = index, position = 0,
                )
                if (preserveRepeatMode) player.playQueue(queue, shuffle = shuffle,
                    repeatMode = player.player.repeatMode, randomStart = randomStart)
                else player.playQueue(queue, shuffle = shuffle, randomStart = randomStart)
            }
        }
    }
}

internal fun LazyListScope.sourceContentItems(
    items: List<SourceItem>,
    providers: List<MusicProvider>,
    onOpen: (ContentRef) -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    onMore: (Track, Rect) -> Unit,
    keyPrefix: String = "source",
    firstItemTopPadding: Dp = 10.dp,
    menuAnchorState: TrackMenuAnchorState,
    subtitle: @Composable (SourceItem) -> String = { sourceItemSubtitle(it) },
) {
    val tracks = items.filterIsInstance<SourceItem.TrackItem>().map { it.track }
    var trackIndex = 0
    val trackIndices = items.map { if (it is SourceItem.TrackItem) trackIndex++ else -1 }
    groupedLazyItems(items.withIndex().toList(),
        key = { "$keyPrefix-${it.index}-${it.value.ref.type.wireName}-${Uri.encode(it.value.ref.providerId)}-${Uri.encode(it.value.ref.contentId)}" },
        firstItemTopPadding = firstItemTopPadding, contentType = "source-content") { indexed, index ->
        val item = indexed.value
        val leading: @Composable () -> Unit = {
            AsyncImage(item.artworkUrl, null, contentScale = ContentScale.Crop,
                modifier = Modifier.size(44.dp).clip(if (item is SourceItem.ArtistItem) CircleShape else ContinuousRoundedRectangle(10.dp)))
        }
        val subtitleText = subtitle(item).takeIf(String::isNotBlank)
        if (item is SourceItem.TrackItem) {
            GroupedSongRow(
                title = item.title,
                artist = item.track.artists.joinToString(" / ") { it.name },
                subtitle = subtitleText,
                showTopSeparator = index > 0,
                leading = leading,
                trailing = {
                    TrackMenuTrigger(menuAnchorState, { onMore(item.track, it) }) { trigger, openMenu ->
                        Box(
                            Modifier.size(40.dp).then(trigger)
                                .clickable(interactionSource = null, indication = null, onClick = openMenu),
                            contentAlignment = Alignment.Center,
                        ) {
                            SfIcon("ellipsis", stringResource(R.string.more_actions_title), size = 18.dp)
                        }
                    }
                },
                onClick = { onPlay(tracks, trackIndices[indexed.index]) },
                trackRef = item.track.ref,
                hasAlternateVersion = item.track.hasAlternateVersion,
            )
        } else {
            GlasmioListRow(
                title = item.title,
                subtitle = subtitleText,
                showTopSeparator = index > 0,
                leading = leading,
                onClick = { onOpen(item.ref) },
            )
        }
    }
}

/** The moving clips of a page's cover, when the source published any. */
internal fun sourceItemMotion(item: SourceItem): SourceMotionArtwork? = when (item) {
    is SourceItem.AlbumItem -> item.album.motion
    is SourceItem.PlaylistItem -> item.playlist.motion
    else -> null
}

internal fun sourceItemSubtitle(item: SourceItem): String = when (item) {
    is SourceItem.TrackItem -> item.track.artists.joinToString(" / ") { it.name }
    is SourceItem.PlaylistItem -> item.playlist.creatorName
    is SourceItem.AlbumItem -> item.album.artists.joinToString(" / ") { it.name }
    is SourceItem.ArtistItem -> ""
}

@Composable
internal fun sourceOptionsHeaderAction(
    key: String, icon: String, description: String, selected: String,
    options: List<Pair<String, String>>, onSelect: (String) -> Unit,
): GlasmioHeaderAction {
    var expanded by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    val anchor = rememberGlasmioMenuAnchorState()
    GlasmioMenu(expanded = expanded, onExpandedChange = { expanded = it }, itemCount = options.size.coerceAtLeast(1),
        menuAnchorState = anchor, externalAnchorBounds = anchor.liveBounds,
        onClosed = { val next = pending; pending = null; next?.let(onSelect) }, anchor = {}) { backdrop, close ->
        options.forEach { (id, title) ->
            GlasmioMenuItem(title, systemName = if (id == selected) "checkmark" else null, backdrop = backdrop,
                onClick = { pending = id.takeUnless { it == selected }; close() })
        }
        if (options.isEmpty()) GlasmioMenuItem("暂无内容", enabled = false, backdrop = backdrop, onClick = {})
    }
    return meiloxHeaderAction(key, description, onClick = { expanded = true }, enabled = options.isNotEmpty(), menuAnchor = anchor) {
        SfIcon(icon, null, size = 22.dp)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun SourceContentScreen(ref: ContentRef, viewModel: SourceContentViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val contentRevision by viewModel.contentRevision.collectAsState()
    val nav = LocalNavController.current
    var menu by remember(ref) { mutableStateOf<Pair<Track, Rect>?>(null) }
    val trackMenuAnchor = rememberTrackMenuAnchorState()
    val savedResetRevision = contentRevision.takeUnless { ref is ArtistRef }
    var saved by remember(ref, state.providerVersion, state.accountRevision, savedResetRevision) { mutableStateOf<Boolean?>(null) }
    var savedLoading by remember(ref, state.providerVersion, state.accountRevision, contentRevision) { mutableStateOf(false) }
    var savedError by remember(ref, state.providerVersion, state.accountRevision, contentRevision) { mutableStateOf<SourceErrorCode?>(null) }
    var savedAttempt by remember(ref) { mutableIntStateOf(0) }
    var query by rememberSaveable(ref) { mutableStateOf("") }
    var searchActive by rememberSaveable(ref) { mutableStateOf(false) }
    val play = rememberSourceQueuePlayer("source-${ref.providerId}-${ref.type.wireName}-${ref.contentId}", state.title)
    val playAll = rememberSourceQueuePlayer("source-${ref.providerId}-${ref.type.wireName}-${ref.contentId}", state.title,
        preserveRepeatMode = false)
    val shuffle = rememberSourceQueuePlayer("source-${ref.providerId}-${ref.type.wireName}-${ref.contentId}", state.title,
        shuffle = true, preserveRepeatMode = false, randomStart = true)
    LaunchedEffect(ref) {
        viewModel.open(SourceContentRequest.Detail(ref), artistLogo = ref is ArtistRef,
            artistShelves = ref is ArtistRef)
    }
    val provider = providers.firstOrNull { it.id == ref.providerId && it.status == SourceStatus.READY }
    val collections = (provider as? CollectionCapability)?.takeIf {
        SourceCapability.COLLECTIONS in provider.capabilities && ref.type in it.collectionTypes
    }
    LaunchedEffect(ref, state.detail, provider, state.accountRevision, contentRevision, savedAttempt) {
        if (ref !is ArtistRef) saved = null
        savedError = null
        val canReadCollection = collections?.canReadCollections == true
        savedLoading = canReadCollection && saved == null
        if (canReadCollection) try { saved = viewModel.saved(ref) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            saved = null
            savedError = error.sourceCode()
        }
        finally { savedLoading = false }
    }
    val toggleCollection: () -> Unit = {
        when {
            saved != null -> viewModel.setSaved(ref, saved != true)
            else -> savedAttempt++
        }
    }
    val playlist = (state.detail as? SourceItem.PlaylistItem)?.playlist
    val album = (state.detail as? SourceItem.AlbumItem)?.album
    // The client captions an album with its genre, year and shipping qualities, above the tracks.
    val albumHeaderMetadata = if (ref is AlbumRef) albumHeaderCaption(album) else null
    val albumNotes = if (ref is AlbumRef) album?.description?.let(::plainEditorialText) else null
    var notesExpanded by rememberSaveable(ref) { mutableStateOf(false) }
    val albumArtistRef = album?.artists?.firstNotNullOfOrNull { it.ref }
    val albumCreatorClick: (() -> Unit)? = albumArtistRef?.let { artist -> { navigateSourceContent(nav, artist) } }
    val tracks = state.items.filterIsInstance<SourceItem.TrackItem>().map { it.track }
    val actions = state.playlistEditActions(ref, provider)
    val canReorder = PlaylistEditAction.REORDER_TRACKS in actions
    val title = state.title.ifBlank {
        stringResource(when (ref) {
            is PlaylistRef -> R.string.library_page_playlists
            is AlbumRef -> R.string.playlist_table_album
            is ArtistRef -> R.string.local_library_sort_artist
            is TrackRef -> R.string.share_kind_song
        })
    }
    if (ref is ArtistRef) {
        SourceArtistDetail(ref, state, provider, savedLoading, saved, viewModel,
            onFollow = { if (!busy) toggleCollection() }, selection = menu, onDismissMenu = { menu = null },
            onInformation = { Screen.ArtistInfo.navigate(nav) { addPath(Uri.encode(ref.contentId)); addQuery("providerId", ref.providerId) } }, onPlay = play,
            onMore = { track, anchor -> menu = track to anchor }, menuAnchorState = trackMenuAnchor)
    } else {
        val context = LocalContext.current
        val resources = LocalResources.current
        val scope = rememberCoroutineScope()
        val ownerKey = Triple(ref, provider, state.accountRevision)
        var confirmDelete by remember(ownerKey) { mutableStateOf(false) }
        val selection = rememberDetailSelection(ownerKey)
        var pendingDownload by remember(ownerKey) { mutableStateOf<SourceDetailTracks?>(null) }
        var bulkJob by remember(ownerKey) { mutableStateOf<Job?>(null) }
        var orderJob by remember(ownerKey) { mutableStateOf<Job?>(null) }
        var orderGeneration by remember(ownerKey) { mutableIntStateOf(0) }
        var order by remember(ownerKey) { mutableStateOf<PlaylistOrderState<TrackRef>?>(null) }
        var orderTracks by remember(ownerKey) { mutableStateOf<SourceDetailTracks?>(null) }
        var searchTracks by remember(ownerKey, contentRevision) { mutableStateOf<SourceDetailTracks?>(null) }
        var searchError by remember(ownerKey, contentRevision) { mutableStateOf<SourceErrorCode?>(null) }
        var searching by remember(ownerKey, contentRevision) { mutableStateOf(false) }
        var searchAttempt by remember(ownerKey) { mutableIntStateOf(0) }
        val detailPageMode = rememberArtistPageMode()
        val playSearch = rememberSourceQueuePlayer("source-${ref.providerId}-${ref.type.wireName}-${ref.contentId}", state.title)
        val shuffleSearch = rememberSourceQueuePlayer("source-search-${ref.providerId}-${ref.type.wireName}-${ref.contentId}",
            state.title, shuffle = true, preserveRepeatMode = false, randomStart = true)
        LaunchedEffect(ownerKey, query, contentRevision, state.detail?.ref, state.loading, state.refreshing, searchAttempt) {
            searchError = null
            searching = false
            if (query.isBlank() || state.detail?.ref != ref || state.loading || state.refreshing) return@LaunchedEffect
            searching = true
            try {
                delay(80)
                searchTracks = viewModel.detailTracks(ref, pageSize = 100) { progress -> searchTracks = progress }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) { searchError = error.sourceCode()
            } finally { searching = false }
        }
        val downloadPath by rememberPreference(DownloadPathKey, DownloadManager.getDefaultDownloadPath())
        val downloadQuality by rememberEnumPreference(DownloadQualityKey, AudioQuality.HIGH)
        DisposableEffect(ownerKey) {
            onDispose { bulkJob?.cancel(); orderJob?.cancel(); selection.finish() }
        }
        suspend fun download(snapshot: SourceDetailTracks, quality: AudioQuality) {
            val songs = snapshot.tracks.distinctBy { it.ref }.map { track ->
                SongDownloadInfo(songId = TrackRefCodec.storageKey(track.ref), url = null,
                    songTitle = track.title, songArtist = track.artists.map { it.name }, songAlbum = track.album.title,
                    songCover = track.artworkUrl, duration = track.durationMs, quality = quality.text,
                    originTrackRef = track.ref)
            }
            viewModel.ensureDetailCurrent(snapshot)
            val queued = DownloadManager.enqueue(context, songs, snapshot.title,
                playlistId = "source:${Uri.encode(ref.providerId)}:${ref.type.wireName}:${Uri.encode(ref.contentId)}", downloadPath = downloadPath)
            Toast.makeText(context, resources.getString(R.string.detail_download_queued, queued), Toast.LENGTH_SHORT).show()
        }
        fun prepareDownload(quality: AudioQuality? = null, ids: Set<String>? = null, prepared: SourceDetailTracks? = null) {
            if (bulkJob?.isActive == true) return
            bulkJob = scope.launch {
                try {
                    val snapshot = prepared ?: if (ids == null) viewModel.detailTracks(ref)
                        else viewModel.selectedDetailTracks(ref, ids)
                    viewModel.ensureDetailCurrent(snapshot)
                    if (snapshot.tracks.isEmpty()) return@launch
                    if (quality == null) pendingDownload = snapshot else download(snapshot, quality)
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (_: Exception) { Toast.makeText(context, R.string.load_failed, Toast.LENGTH_SHORT).show() }
            }
        }
        fun openOrder() {
            selection.finish()
            val token = ++orderGeneration
            orderJob?.cancel()
            orderTracks = null
            order = PlaylistOrderState(ref.contentId)
            orderJob = scope.launch {
                try {
                    val snapshot = viewModel.detailTracks(ref, reload = true)
                    val refs = snapshot.tracks.map { it.ref }
                    if (refs.distinct().size != refs.size) throw SourceException(SourceErrorCode.UNSUPPORTED)
                    if (token != orderGeneration) return@launch
                    orderTracks = snapshot
                    order = PlaylistOrderState(ref.contentId,
                        items = snapshot.tracks.map { PlaylistOrderItem(it.ref, it.toMediaMetadata()) },
                        originalIds = refs, loading = false)
                } catch (cancelled: CancellationException) {
                    if (token == orderGeneration) order = null
                    throw cancelled
                } catch (_: Exception) {
                    if (token == orderGeneration) order = order?.copy(loading = false, error = PlaylistOrderError.LoadFailed)
                }
            }
        }
        fun saveOrder() {
            val current = order ?: return
            val snapshot = orderTracks ?: return
            if (current.loading || current.saving) return
            val token = orderGeneration
            order = current.copy(saving = true, error = null)
            orderJob = scope.launch {
                try {
                    val saved = viewModel.saveTrackOrder(snapshot, current.items.map { it.id })
                    if (token == orderGeneration) order = if (saved) null else current.copy(error = PlaylistOrderError.PlaylistChanged)
                } catch (cancelled: CancellationException) {
                    if (token == orderGeneration) order = null
                    throw cancelled
                } catch (_: Exception) {
                    if (token == orderGeneration) order = current.copy(error = PlaylistOrderError.SaveFailed)
                }
            }
        }
        DetailSelectionToolbar(selection,
            onSelectAll = {
                val selectedQuery = query
                sourceDetailMatches(viewModel.detailTracks(ref).tracks, selectedQuery)
                    .map { TrackRefCodec.mediaId(it.value.ref) }.toSet()
            },
            onDownload = { prepareDownload(ids = selection.ids) })
        val searchSnapshot = searchTracks?.takeIf { it.contentRevision == contentRevision }
        val matchingTracks = if (query.isBlank()) tracks else {
            searchSnapshot?.tracks?.takeIf { it.size > tracks.size } ?: tracks
        }
        val displayed = remember(matchingTracks, query) { sourceDetailMatches(matchingTracks, query) }
        val displayedMetadata = remember(displayed) { displayed.map { it.value.toMediaMetadata() } }
        val favoriteIds = rememberFavoriteTrackIds(displayedMetadata)
        val listState = rememberLazyListState()
        // Same rule as the library list: only a provider that can enumerate the full track index
        // may claim the "locate current track" control.
        val canLocateTrack = ref is PlaylistRef && provider is CatalogIndexCapability &&
            state.detail?.ref == ref && !searchActive && query.isBlank() && !selection.active
        val detailRequest = remember(ref) { SourceContentRequest.Detail(ref) }
        val bottomPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding()
        val declaredCount = playlist?.trackCount ?: album?.trackCount ?: 0
        val count = maxOf(declaredCount, tracks.size)
        val searchResultsLoading = query.isNotBlank() && (state.error != null || searchError != null ||
            searchSnapshot?.isComplete != true && (state.loading || state.hasMore || searching))
        // Unknown metadata belongs to the collection, not to the filtered result count.
        val pendingTrackCount = when {
            state.detail?.ref != ref || state.error != null -> 0
            query.isBlank() && ref is PlaylistRef && (state.loading || state.hasMore) ->
                (count - tracks.size).coerceAtLeast(0)
            query.isBlank() && state.loading ->
                (count - tracks.size).coerceIn(0, 30)
            query.isNotBlank() && (state.loading || state.hasMore) &&
                searchSnapshot?.isComplete != true && searchError == null ->
                if (declaredCount > 0) (declaredCount - matchingTracks.size).coerceAtLeast(0) else 4
            else -> 0
        }
        val showCollectionAction = collections?.canWriteCollections == true && collections.canReadCollections &&
            savedError != SourceErrorCode.UNSUPPORTED
        val detailMenu = detailMenuItems(
            downloadTitle = stringResource(R.string.album_download_all, count),
            subscriptionTitle = stringResource(if (ref is PlaylistRef) {
                if (saved == true) R.string.detail_playlist_unsubscribe else R.string.detail_playlist_subscribe
            } else if (saved == true) R.string.album_unsubscribe else R.string.album_subscribe),
            subscribed = saved == true,
            showSubscriptionAction = showCollectionAction,
            subscriptionEnabled = !busy && !savedLoading,
            onDownload = { prepareDownload(it) }, onSelect = selection::start,
            onSubscribe = toggleCollection,
            onRefresh = { selection.finish(); viewModel.refresh() },
        ).toMutableList().apply {
            if (canReorder) add(2, GlasmioCascadingMenuItem(stringResource(R.string.playlist_order_title), "line.3.horizontal",
                enabled = !busy && order == null, onClick = { openOrder() }))
            if (ref is PlaylistRef && PlaylistEditAction.UPDATE in actions) {
                add(GlasmioCascadingMenuItem(stringResource(R.string.detail_playlist_edit), "pencil",
                    enabled = !busy, onClick = { navigateSourcePlaylistEditor(nav, ref.providerId, ref) }))
            }
            if (state.detail?.ref == ref) {
                val cover = state.artworkUrl
                if (cover.isNotBlank()) add(GlasmioCascadingMenuItem(
                    title = stringResource(R.string.detail_save_cover),
                    systemName = "square.and.arrow.down",
                    onClick = { scope.launch { saveImageToGallery(context, cover) } },
                ))
                add(GlasmioCascadingMenuItem(
                    title = stringResource(R.string.system_share),
                    systemName = "square.and.arrow.up",
                    onClick = {
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, title)
                            putExtra(Intent.EXTRA_TEXT, title)
                        }
                        context.startActivity(Intent.createChooser(intent, resources.getString(R.string.system_share)))
                    },
                ))
            }
            if (ref is PlaylistRef && PlaylistEditAction.DELETE in actions) {
                add(GlasmioCascadingMenuItem(stringResource(R.string.detail_playlist_delete), "trash",
                    destructive = true, separatorBefore = true, enabled = !busy, onClick = { confirmDelete = true }))
            }
        }
        SongListDetailScreen(
            uiData = SongListDetailData(title = title, count = count,
                cover = state.artworkUrl, creatorName = state.detail?.let(::sourceItemSubtitle).orEmpty(),
                tracks = displayedMetadata, isSubscribed = saved == true, playCount = playlist?.playCount,
                motion = state.detail?.let(::sourceItemMotion)),
            isLoading = state.loading && state.detail == null,
            onPlayAll = {
                val selectedQuery = query
                if (selectedQuery.isBlank()) {
                    if (tracks.isNotEmpty()) playAll(tracks, 0)
                } else scope.launch {
                    try {
                        val snapshot = viewModel.detailTracks(ref, pageSize = 100)
                        val matches = sourceDetailMatches(snapshot.tracks, selectedQuery).map { it.value }
                        if (matches.isNotEmpty()) playSearch(matches, 0)
                    } catch (cancelled: CancellationException) { throw cancelled
                    } catch (_: Exception) { Toast.makeText(context, R.string.load_failed, Toast.LENGTH_SHORT).show() }
                }
            },
            onShufflePlay = {
                val selectedQuery = query
                if (selectedQuery.isNotBlank()) {
                    scope.launch {
                        try {
                            val snapshot = viewModel.detailTracks(ref, pageSize = 100)
                            val matches = sourceDetailMatches(snapshot.tracks, selectedQuery).map { it.value }
                            if (matches.isNotEmpty()) shuffleSearch(matches, 0)
                        } catch (cancelled: CancellationException) { throw cancelled
                        } catch (_: Exception) { Toast.makeText(context, R.string.load_failed, Toast.LENGTH_SHORT).show() }
                    }
                } else if (tracks.isNotEmpty()) shuffle(tracks, 0)
            },
            onHeaderAction = toggleCollection,
            headerActionIcon = if (saved == true) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
            headerActionLabel = if (savedError != null) "重试" else if (saved == true) "取消收藏" else "收藏",
            showHeaderAction = showCollectionAction,
            headerActionPending = busy || savedLoading, isSubscribed = saved == true,
            onTrackClick = { metadata, index ->
                if (selection.active) selection.toggle(metadata.mediaId)
                else displayed.getOrNull(index)?.let { selected ->
                    val selectedQuery = query
                    if (selectedQuery.isBlank()) play(tracks, selected.index)
                    else scope.launch {
                        try {
                            val complete = viewModel.detailTracks(ref, pageSize = 100)
                            val matches = sourceDetailMatches(complete.tracks, selectedQuery).map { it.value }
                            val queueIndex = matches.indexOfFirst { it.ref == selected.value.ref }
                            if (queueIndex >= 0) playSearch(matches, queueIndex)
                        } catch (cancelled: CancellationException) { throw cancelled
                        } catch (_: Exception) { Toast.makeText(context, R.string.load_failed, Toast.LENGTH_SHORT).show() }
                    }
                }
            },
            onTrackMore = { metadata, anchor ->
                matchingTracks.firstOrNull { it.ref == metadata.trackRef }?.let { menu = it to anchor }
            },
            trackMenuAnchorState = trackMenuAnchor,
            onBack = nav::navigateUp, detailMenu = detailMenu,
            selectionMode = selection.active, selectedTrackIds = selection.ids, onSelectionDone = selection::finish,
            detailMenuTitle = stringResource(if (ref is PlaylistRef) R.string.detail_playlist_menu else R.string.album_menu_title),
            playlistSearchQuery = query, isPlaylistSearchActive = searchActive,
            onPlaylistSearchQueryChange = { query = it }, onPlaylistSearchActiveChange = { searchActive = it; if (!it) query = "" },
            copyTitle = ref is AlbumRef && state.title.isNotBlank(),
            headerMetadata = if (ref is AlbumRef) albumHeaderMetadata else null,
            onCreatorClick = if (ref is AlbumRef) albumCreatorClick else null,
            albumDescription = if (ref is AlbumRef) albumNotes else null,
            onAlbumDescriptionMore = if (ref is AlbumRef && !albumNotes.isNullOrBlank()) {
                { notesExpanded = true }
            } else null,
            useCoverBackground = true, usePlaylistPortraitHeader = ref is PlaylistRef,
            landscapeLayout = if (ref is PlaylistRef) SongListLandscapeLayout.Split else SongListLandscapeLayout.AlbumHeader,
            showTrackArtwork = ref !is AlbumRef, hasLoadedContent = state.detail != null,
            listState = listState,
            favoriteTrackIds = favoriteIds,
            loadingTrackCount = pendingTrackCount,
            searchResultsLoading = searchResultsLoading,
            trackNumber = { _, index -> (displayed.getOrNull(index)?.index ?: index) + 1 },
            footer = {
                // The label line the client prints under the tracks, before its shelves.
                if (ref is AlbumRef && query.isBlank()) {
                    item(key = "album-credits") {
                        AlbumCredits(album, tracks.sumOf { it.durationMs })
                    }
                }
                // Every shelf under the tracks shares one band of the page background, the way the
                // official page splits the track list from the shelves below it.
                if (ref is AlbumRef && query.isBlank()) {
                    val shelves = state.albumShelves
                    fun shelfAlbums(kind: AlbumShelfKind) = shelves.firstOrNull { it.kind == kind }
                        ?.items?.filterIsInstance<SourceItem.AlbumItem>()?.map { it.album }.orEmpty()
                    fun shelfPlaylists(kind: AlbumShelfKind) = shelves.firstOrNull { it.kind == kind }
                        ?.items?.filterIsInstance<SourceItem.PlaylistItem>()?.map { it.playlist }.orEmpty()
                    // The editions also arrive in the same request as the other shelves, so that copy is the
                    // fallback when the dedicated read comes back empty.
                    val versions = shelves.firstOrNull { it.kind == AlbumShelfKind.OTHER_VERSIONS }
                        ?.items?.filterIsInstance<SourceItem.AlbumItem>()?.map { it.album }.orEmpty()
                        .ifEmpty { state.albumVersions }
                        .filterNot { it.ref == ref }
                    val albumArtist = (state.detail as? SourceItem.AlbumItem)?.album?.artists
                        ?.joinToString(" / ") { it.name }.orEmpty()
                    val moreBy = shelfAlbums(AlbumShelfKind.MORE_BY_ARTIST)
                    val featuredOn = shelfPlaylists(AlbumShelfKind.FEATURED_ON)
                    val related = shelfAlbums(AlbumShelfKind.YOU_MIGHT_ALSO_LIKE)
                    val hasShelves = versions.isNotEmpty() || moreBy.isNotEmpty() ||
                        featuredOn.isNotEmpty() || related.isNotEmpty()
                    if (hasShelves) item(key = "album-shelves") {
                        AlbumShelfSection { inset ->
                            if (versions.isNotEmpty()) {
                                SectionTitle(stringResource(R.string.album_other_versions),
                                    landscape = detailPageMode.wide, topPadding = 18.dp,
                                    horizontalPadding = inset)
                                ArtistAlbumShelf(versions, detailPageMode, horizontalPadding = inset,
                                    caption = ArtistAlbumCaption.TRACKS) {
                                    navigateSourceContent(nav, it.ref)
                                }
                            }
                            if (moreBy.isNotEmpty()) {
                                SectionTitle(stringResource(R.string.album_shelf_more_by, albumArtist),
                                    landscape = detailPageMode.wide, topPadding = 28.dp,
                                    horizontalPadding = inset)
                                ArtistAlbumShelf(moreBy.take(13), detailPageMode, horizontalPadding = inset) {
                                    navigateSourceContent(nav, it.ref)
                                }
                            }
                            if (featuredOn.isNotEmpty()) {
                                SectionTitle(stringResource(R.string.album_shelf_featured_on),
                                    landscape = detailPageMode.wide, topPadding = 28.dp,
                                    horizontalPadding = inset)
                                ArtistPlaylistShelf(featuredOn.take(13), detailPageMode,
                                    horizontalPadding = inset) {
                                    navigateSourceContent(nav, it.ref)
                                }
                            }
                            if (related.isNotEmpty()) {
                                SectionTitle(stringResource(R.string.album_shelf_you_might_also_like),
                                    landscape = detailPageMode.wide, topPadding = 28.dp,
                                    horizontalPadding = inset)
                                ArtistAlbumShelf(related.take(13), detailPageMode, horizontalPadding = inset) {
                                    navigateSourceContent(nav, it.ref)
                                }
                            }
                        }
                    }
                }
                if (query.isBlank()) sourceDetailPagingStatus(
                    state = state,
                    onRetry = if (state.items.isNotEmpty() && state.hasMore) viewModel::loadMore else viewModel::refresh,
                    onMore = viewModel::loadMore,
                    showLoading = pendingTrackCount == 0,
                )
                else {
                    searchError?.let { error -> item("source-detail-search-error") {
                        GlasmioListRow(sourceErrorMessage(error), trailing = { Text("重试") }, onClick = { searchAttempt++ })
                    } }
                }
            },
            overlayContent = {
                if (canLocateTrack) {
                    SourceTrackLocateButton(
                        viewModel, detailRequest, state, listState,
                        leadingItems = 1, // Both layouts reserve a slot for the playlist hero.
                        modifier = Modifier.align(Alignment.BottomEnd),
                    )
                }
                SourceTrackActions(menu, { menu = null }, viewModel, playlist = playlist, menuAnchorState = trackMenuAnchor)
            },
        )
        if (ref is AlbumRef && notesExpanded) {
            // A scrollable Glasmio sheet: the note is far longer than a dialog could show at once, and
            // dragging inside it must scroll the text instead of moving the panel.
            val notesDismissal = rememberMeiloXSheetDismissal({ notesExpanded = false })
            MeiloXBottomSheet(
                onDismissRequest = notesDismissal::onDismissed,
                sheetState = notesDismissal.state,
                title = state.title,
                topBar = { GlasmioSheetTopToolbar(title = state.title) },
            ) {
                // The sheet's own top inset keeps the scrollable text clear of the title above it.
                val sheetPadding = LocalGlasmioSheetContentPadding.current
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(
                        start = 20.dp,
                        end = 20.dp,
                        top = sheetPadding.calculateTopPadding() + 8.dp,
                        bottom = sheetPadding.calculateBottomPadding() + 16.dp,
                    ),
                ) {
                    Text(
                        text = albumNotes.orEmpty(),
                        style = IosTypography.body,
                        color = LocalGlassColors.current.content,
                    )
                }
            }
        }
        if (ref is PlaylistRef) {
            GlasmioAlertDialog(
                visible = confirmDelete && PlaylistEditAction.DELETE in actions,
                onDismissRequest = { confirmDelete = false },
                title = stringResource(R.string.detail_playlist_delete),
                message = stringResource(R.string.detail_playlist_delete_confirmation, title),
                buttons = listOf(
                    GlasmioAlertButtonSpec(stringResource(R.string.cancel), { confirmDelete = false }, GlasmioAlertButtonRole.Cancel),
                    GlasmioAlertButtonSpec(stringResource(R.string.delete), {
                        confirmDelete = false
                        viewModel.deletePlaylist(ref) { nav.navigateUp() }
                    }, GlasmioAlertButtonRole.Destructive, enabled = !busy),
                ),
            )
        }
        var retainedOrder by remember(ownerKey) { mutableStateOf<PlaylistOrderState<TrackRef>?>(null) }
        order?.let { current -> SideEffect { retainedOrder = current } }
        (order ?: retainedOrder)?.let { current ->
            PlaylistOrderSheet(current, visible = order != null, trackKey = TrackRefCodec::encode,
                onMove = { from, to ->
                    val active = order
                    if (active != null && !active.loading && !active.saving && from in active.items.indices && to in active.items.indices) {
                        order = active.copy(items = active.items.toMutableList().apply { add(to, removeAt(from)) })
                    }
                }, onVisibleTracks = {}, onSave = { saveOrder() }, onReload = { openOrder() },
                onDismiss = { orderGeneration++; orderJob?.cancel(); order = null; orderTracks = null })
        }
        DownloadConfirmDialog(visible = pendingDownload != null, currentQuality = downloadQuality, downloadPath = downloadPath,
            onDismiss = { pendingDownload = null },
            onConfirm = { val selected = pendingDownload; pendingDownload = null; selected?.let { prepareDownload(downloadQuality, prepared = it) } },
            onGoToSettings = { pendingDownload = null; Screen.DownloadSettings.navigate(nav) },
            onGoToDownloadManage = { pendingDownload = null; Screen.DownloadManage.navigate(nav) })
    }
}

internal fun sourceDetailMatches(tracks: List<Track>, query: String): List<IndexedValue<Track>> {
    val terms = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
    return tracks.withIndex().filter { (_, track) ->
        terms.all { term ->
            track.title.contains(term, ignoreCase = true) ||
                track.artists.any { it.name.contains(term, ignoreCase = true) } ||
                track.album.title.contains(term, ignoreCase = true)
        }
    }
}

internal fun LazyListScope.sourceDetailPagingStatus(
    state: SourceContentState,
    onRetry: () -> Unit,
    onMore: () -> Unit,
    pagingEnabled: Boolean = true,
    showLoading: Boolean = true,
    horizontalPadding: Dp = 0.dp,
) {
    if (showLoading && state.loading && state.items.isEmpty() && !state.hasMore && state.error == null) {
        sourceTrackSkeletons(state, "source-detail-first-page-loading", horizontalPadding)
    }
    if (state.error != null) item("source-detail-retry") {
        GlasmioListRow(sourceErrorMessage(state.error), trailing = { Text(stringResource(R.string.retry)) }, onClick = onRetry)
    }
    if (state.hasMore && state.error == null && !state.refreshing) {
        if (pagingEnabled && !state.loading) item("source-detail-append") {
            val page = listOf(state.detail?.ref, state.providerVersion, state.accountRevision, state.nextOffset, state.nextCursor)
            AutomaticPagination(page, onMore)
        }
        if (showLoading && state.loading) {
            sourceTrackSkeletons(state, "source-detail-append-loading", horizontalPadding)
        }
    }
}

private fun LazyListScope.sourceTrackSkeletons(
    state: SourceContentState,
    key: String,
    horizontalPadding: Dp = 0.dp,
) {
    val total = when (val detail = state.detail) {
        is SourceItem.PlaylistItem -> detail.playlist.trackCount
        is SourceItem.AlbumItem -> detail.album.trackCount
        is SourceItem.ArtistItem -> detail.artist.trackCount
        is SourceItem.TrackItem -> 1
        null -> null
    }
    val loadedCount = state.items.count { it is SourceItem.TrackItem }
    val count = total?.takeIf { it > 0 }?.let { (it - loadedCount).coerceAtLeast(0) } ?: 4
    items(count = count, key = { index -> "$key:$index" }, contentType = { "track-skeleton" }) {
        ShimmerHost(Modifier.padding(horizontal = horizontalPadding)) {
            TrackItemShimmer(isTablet = false, flatDetailStyle = true)
        }
    }
}
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun SourceArtistDetail(
    ref: ArtistRef,
    state: SourceContentState,
    provider: MusicProvider?,
    followLoading: Boolean,
    followed: Boolean?,
    viewModel: SourceContentViewModel,
    onInformation: () -> Unit,
    selection: Pair<Track, Rect>?,
    onDismissMenu: () -> Unit,
    onFollow: () -> Unit,
    onPlay: (List<Track>, Int) -> Unit,
    onMore: (Track, Rect) -> Unit,
    menuAnchorState: TrackMenuAnchorState,
) {
    val nav = LocalNavController.current
    val player = LocalPlayerConnection.current
    val currentId = player?.mediaMetadata?.collectAsState()?.value?.mediaId
    val playing = player?.isPlaying?.collectAsState()?.value == true
    val tracks = state.items.filterIsInstance<SourceItem.TrackItem>().map { it.track }
    val favoriteIds = rememberFavoriteTrackIds(remember(tracks) { tracks.map { it.toMediaMetadata() } })
    val albums = state.sections.flatMap { it.items }.filterIsInstance<SourceItem.AlbumItem>().map { it.album }
    val artist = (state.detail as? SourceItem.ArtistItem)?.artist
    val subtitle = remember(artist) { artist?.alternateNames.orEmpty().map(String::trim)
        .filter { it.isNotEmpty() && !it.equals(state.title, true) }.distinct().joinToString(" · ") }
    val mode = rememberArtistPageMode()
    val wide = mode.wide
    val motion = artist?.takeIf { it.ref == ref }?.let { if (wide) it.wideMotion else it.squareMotion }
    val shelves = remember(state.artistShelves) { state.artistShelves.associateBy { it.kind } }
    val scroll = rememberLazyListState()
    val canFollow = provider is CollectionCapability && SourceCapability.COLLECTIONS in provider.capabilities &&
        ContentType.ARTIST in provider.collectionTypes && provider.canWriteCollections && provider.canReadCollections
    val onAllSongs = {
        Screen.SourceArtistSongs.navigate(nav) { addPath(Uri.encode(ref.providerId)); addPath(Uri.encode(ref.artistId)) }
    }
    val onAllAlbums = { navigateSourceArtistWorks(nav, ref, ArtistShelfKind.ALBUMS) }
    val route = Screen.SourceContent.route + "/" + Uri.encode(ref.providerId) + "/artist/" +
        Uri.encode(ref.artistId)
    ArtistDetailTheme(
        route = route,
        coverUrl = motion?.previewUrl ?: state.artworkUrl,
        motionColor = motion?.backgroundRgb?.let { Color(it or 0xFF000000.toInt()) },
    ) { background ->
        val accent = remember(background) { ColorExtractionUtils.detailAccentColor(
            background.seedColor ?: Color.Gray, background.color, background.endColor) }
        // The shelf the source published is the newest release by definition; the catalogue page is the
        // fallback for sources that publish no shelves.
        val latestAlbum = remember(albums, shelves) {
            shelves.albums(ArtistShelfKind.LATEST_RELEASE).firstOrNull()
                ?: albums.maxByOrNull { it.publishedAtMs ?: Long.MIN_VALUE }
        }
        val songRows: @Composable () -> Unit = {
            if (tracks.isNotEmpty()) {
                // The client caps the shelf at three rows and scrolls sideways for the rest.
                SectionTitle(stringResource(R.string.artist_hot_songs), onClick = onAllSongs,
                    topPadding = ArtistShelfSectionSpacing)
                ArtistTopSongsShelf(
                    tracks = tracks.take(ArtistTopSongsShown).map { it.toMediaMetadata() },
                    favoriteIds = favoriteIds,
                    currentId = currentId,
                    playing = playing,
                    mode = ArtistPageMode.PHONE,
                    visibleColumns = 1,
                    onPlay = { index -> onPlay(tracks, index) },
                    onMore = { metadata, bounds ->
                        tracks.firstOrNull { it.ref == metadata.trackRef }?.let { onMore(it, bounds) }
                    },
                    menuAnchorState = menuAnchorState,
                )
            }
        }
        // Every album shelf is the same shape; only its kind and title differ.
        fun androidx.compose.foundation.lazy.LazyListScope.albumShelf(
            key: String,
            kind: ArtistShelfKind,
            title: Int,
        ) {
            // The client runs a work shelf newest first; featured albums keep their curated order.
            val list = shelves.albums(kind).sortedByDescending { it.publishedAtMs ?: 0L }
            if (list.isEmpty()) return
            // A shelf shows 13 cards; the chevron means there is more than that behind it.
            val canSeeAll = list.size > ArtistSquareShelfShown || shelves.hasMore(kind)
            item(key = key) {
                SectionTitle(stringResource(title), landscape = wide,
                    onClick = if (canSeeAll) { { navigateSourceArtistWorks(nav, ref, kind) } } else null,
                    topPadding = ArtistShelfSectionSpacing)
                ArtistAlbumShelf(list.take(ArtistSquareShelfShown), mode,
                    caption = if (kind == ArtistShelfKind.APPEARS_ON) ArtistAlbumCaption.ARTIST
                    else ArtistAlbumCaption.YEAR) {
                    navigateSourceContent(nav, it.ref)
                }
            }
        }
        val showHeaderShimmer = state.detail == null && state.loading
        ArtistDetailPageLayout(title = state.title, background = background, scrollState = scroll,
            coverUrl = state.artworkUrl.takeUnless { showHeaderShimmer }.orEmpty(),
            mode = mode, motion = motion, onBack = nav::navigateUp,
            header = { titleModifier, motionHeight ->
                if (showHeaderShimmer) ArtistHeaderShimmer(wide, titleModifier) else ArtistDetailHeader(
                    name = state.title, subtitle = subtitle, cover = state.artworkUrl, accent = accent,
                    canPlayHotSongs = tracks.isNotEmpty() && player != null,
                    isFollowed = followed == true, isFollowLoading = followLoading,
                    onInfoClick = onInformation,
                    onPlayHotSongs = { if (tracks.isNotEmpty()) onPlay(tracks, 0) },
                    onFollowClick = onFollow,
                    landscape = wide, canFollow = canFollow,
                    motionHeight = motionHeight,
                    artistLogo = state.artistLogo.takeIf { artist?.ref == ref },
                    titleModifier = titleModifier)
            },
            body = {
                if (wide) {
                    latestAlbum?.let { album ->
                        item(key = "artist-featured") {
                            ArtistFeaturedBlock(
                                album = album,
                                tracks = tracks.map { it.toMediaMetadata() },
                                favoriteIds = favoriteIds,
                                onOpenAlbum = { navigateSourceContent(nav, album.ref) },
                                onPlaySong = { index -> onPlay(tracks, index) },
                                onMoreSong = { metadata, bounds ->
                                    tracks.firstOrNull { it.ref == metadata.trackRef }
                                        ?.let { onMore(it, bounds) }
                                },
                                onAllSongs = onAllSongs,
                                menuAnchorState = menuAnchorState,
                            )
                        }
                    }
                } else {
                    latestAlbum?.let { album ->
                        item(key = "artist-latest") {
                            SectionTitle(stringResource(R.string.artist_latest_release),
                                onClick = { navigateSourceContent(nav, album.ref) },
                                topPadding = ArtistShelfSectionSpacing)
                            SourceArtistFeaturedAlbum(album, provider, state.accountRevision, viewModel,
                                ArtistPhoneFeaturedArtworkHeight, landscape = false,
                                onOpen = { navigateSourceContent(nav, album.ref) })
                        }
                    }
                    if (tracks.isNotEmpty()) item(key = "artist-songs") { songRows() }
                }
                val essentials = shelves.albums(ArtistShelfKind.ESSENTIAL_ALBUMS)
                if (essentials.isNotEmpty()) item(key = "artist-essentials") {
                    SectionTitle(stringResource(R.string.artist_shelf_essential_albums),
                        landscape = wide, topPadding = ArtistShelfSectionSpacing)
                    ArtistEssentialShelf(essentials.take(ArtistSquareShelfShown), mode) {
                        navigateSourceContent(nav, it.ref)
                    }
                }
                albumShelf("artist-albums", ArtistShelfKind.ALBUMS, R.string.artist_albums)
                albumShelf("artist-singles", ArtistShelfKind.SINGLES_EPS, R.string.artist_shelf_singles_eps)
                albumShelf("artist-live", ArtistShelfKind.LIVE_ALBUMS, R.string.artist_shelf_live_albums)
                albumShelf("artist-compilations", ArtistShelfKind.COMPILATIONS,
                    R.string.artist_shelf_compilations)
                albumShelf("artist-appears-on", ArtistShelfKind.APPEARS_ON, R.string.artist_shelf_appears_on)
                val videos = shelves.videos(ArtistShelfKind.MUSIC_VIDEOS)
                if (videos.isNotEmpty()) item(key = "artist-videos") {
                    val canSeeAllVideos = videos.size > ArtistVideoShelfShown ||
                        shelves.hasMore(ArtistShelfKind.MUSIC_VIDEOS)
                    SectionTitle(stringResource(R.string.artist_shelf_music_videos), landscape = wide,
                        onClick = if (canSeeAllVideos) {
                            { navigateSourceArtistWorks(nav, ref, ArtistShelfKind.MUSIC_VIDEOS) }
                        } else null,
                        topPadding = ArtistShelfSectionSpacing)
                    ArtistVideoShelf(videos.take(ArtistVideoShelfShown), mode) {
                        navigateSourceContent(nav, it.ref)
                    }
                }
                val playlists = shelves.playlists(ArtistShelfKind.MORE_TO_SEE)
                if (playlists.isNotEmpty()) item(key = "artist-more-to-see") {
                    val canSeeAllPlaylists = playlists.size > ArtistSquareShelfShown ||
                        shelves.hasMore(ArtistShelfKind.MORE_TO_SEE)
                    SectionTitle(stringResource(R.string.artist_shelf_more_to_see), landscape = wide,
                        onClick = if (canSeeAllPlaylists) {
                            { navigateSourceArtistWorks(nav, ref, ArtistShelfKind.MORE_TO_SEE) }
                        } else null,
                        topPadding = ArtistShelfSectionSpacing)
                    ArtistPlaylistShelf(playlists.take(ArtistSquareShelfShown), mode) {
                        navigateSourceContent(nav, it.ref)
                    }
                }
                val similar = shelves.artists(ArtistShelfKind.SIMILAR_ARTISTS)
                if (similar.isNotEmpty()) item(key = "artist-similar") {
                    SectionTitle(stringResource(R.string.artist_shelf_similar_artists), landscape = wide,
                        topPadding = ArtistShelfSectionSpacing)
                    ArtistSimilarShelf(similar, mode) { navigateSourceContent(nav, it.ref) }
                }
                if (state.artistShelvesError != null) item(key = "artist-shelves-error") {
                    GlasmioListRow(sourceErrorMessage(state.artistShelvesError),
                        trailing = { Text("重试") }, onClick = viewModel::reloadArtistShelves)
                }
            },
            footer = {
                state.error?.let { error -> item("artist-error") {
                    GlasmioListRow(sourceErrorMessage(error), trailing = { Text("重试") },
                        onClick = viewModel::refresh)
                } }
            })
        SourceTrackActions(selection, onDismissMenu, viewModel, menuAnchorState = menuAnchorState)
    }
}

private val ArtistPhoneFeaturedArtworkHeight = 88.dp

/** "Pop · 2014 · Dolby Atmos · 无损", the line the client puts under an album's artist. */
@Composable
private fun albumHeaderCaption(album: SourceAlbumInfo?): String? {
    if (album == null) return null
    val lossless = stringResource(R.string.album_lossless_quality)
    val parts = buildList {
        album.genreNames.firstOrNull { it != "Music" }?.let { add(it) }
        album.publishedAtMs?.takeIf { it > 0 }?.let {
            add(java.text.SimpleDateFormat("yyyy", java.util.Locale.getDefault()).format(java.util.Date(it)))
        }
        if ("atmos" in album.audioTraits) add("Dolby Atmos")
        if ("lossless" in album.audioTraits) add(lossless)
    }
    return parts.joinToString(" · ").takeIf { it.isNotBlank() }
}

/** Editorial notes arrive as HTML; the page shows them as plain paragraphs. */
private fun plainEditorialText(html: String): String = html
    .replace(Regex("<[^>]+>"), "")
    .replace("&amp;", "&")
    .replace("&quot;", "\"")
    .replace("&#39;", "'")
    .replace("&lt;", "<")
    .replace("&gt;", ">")
    .replace("&nbsp;", " ")
    .trim()

/** The label block the client prints under an album's tracks. */
/**
 * The band the album's shelves sit on.
 *
 * The official client (7.0.3, reversed from the APK) keeps an iOS-style palette: `systemBackground`,
 * `secondarySystemBackground`, `systemGroupedBackground`… and the shelves under the tracks go on the
 * grouped tier rather than the page colour itself. Its static light palette carries the iOS values —
 * systemBackground `#FFFFFF` against systemGroupedBackground `#F2F2F7` — a step of about 5%, which is
 * what the official screenshot shows as well (page 223 against shelves 213). In a dark palette the
 * same tiers step the other way (systemBackground `#000000` → secondarySystemBackground `#1C1C1E`),
 * so the band is lightened instead.
 *
 * The band is a page band, not a card: it reaches both screen edges, starts on a hard edge above the
 * first shelf title and runs on to the page's bottom.
 */
@Composable
private fun AlbumShelfSection(content: @Composable (inset: Dp) -> Unit) {
    val colors = LocalGlassColors.current
    val inset = LocalDetailContentInset.current
    val tone = if (colors.isDark) {
        Color.White.copy(alpha = ShelfBandDarkAlpha)
    } else {
        Color.Black.copy(alpha = ShelfBandLightAlpha)
    }
    val windowHeightPx = with(LocalDensity.current) {
        LocalWindowInfo.current.containerSize.height.toFloat()
    }
    var belowViewportPx by remember { mutableFloatStateOf(0f) }
    Box(
        Modifier
            .fillMaxWidth()
            // A page band: it widens through the list's own inset to reach both screen edges.
            .then(if (inset > 0.dp) Modifier.horizontalBleed(inset) else Modifier)
            .onGloballyPositioned { coordinates ->
                // Whatever the band leaves below itself still belongs to it, down to the page's bottom.
                belowViewportPx =
                    (windowHeightPx - coordinates.positionInWindow().y - coordinates.size.height)
                        .coerceAtLeast(0f)
            }
            .drawBehind {
                drawRect(tone, size = Size(size.width, size.height + belowViewportPx))
            },
    ) {
        // The shelves already sit on the band, so their rows only lay their own inset out.
        CompositionLocalProvider(LocalDetailContentInset provides 0.dp) {
            Column(Modifier.fillMaxWidth()) { content(inset) }
        }
    }
}

/** The grouped tier against the page colour: 255 -> 242 in the official light palette. */
private const val ShelfBandLightAlpha = 0.05f

/** The dark palette steps the tiers the other way: 0 -> 28 in the official dark palette. */
private const val ShelfBandDarkAlpha = 0.11f

/** The label block the client prints under an album's tracks. */
@Composable
private fun AlbumCredits(album: SourceAlbumInfo?, totalDurationMs: Long) {
    if (album == null) return
    val colors = LocalGlassColors.current
    val minutes = (totalDurationMs / 60_000L).toInt()
    val date = album.publishedAtMs?.takeIf { it > 0 }?.let {
        java.text.DateFormat.getDateInstance(java.text.DateFormat.LONG)
            .format(java.util.Date(it))
    }
    Column(Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 14.dp)) {
        if (album.isMasteredForItunes) {
            Text(
                text = stringResource(R.string.album_digital_master),
                style = IosTypography.caption,
                color = colors.secondaryContent,
            )
            Spacer(Modifier.height(8.dp))
        }
        date?.let {
            Text(it, style = IosTypography.subheadline, color = colors.secondaryContent)
            Spacer(Modifier.height(4.dp))
        }
        if (album.trackCount > 0 && minutes > 0) {
            Text(
                text = stringResource(R.string.album_songs_minutes, album.trackCount, minutes),
                style = IosTypography.subheadline,
                color = colors.secondaryContent,
            )
            Spacer(Modifier.height(4.dp))
        }
        album.copyright?.takeIf(String::isNotBlank)?.let {
            Text(it, style = IosTypography.subheadline, color = colors.secondaryContent)
        }
    }
}

@Composable
private fun AlbumNotes(text: String) {
    var expanded by remember(text) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Text(
            text = text,
            style = IosTypography.body,
            color = LocalGlassColors.current.content,
            maxLines = if (expanded) Int.MAX_VALUE else 4,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = stringResource(if (expanded) R.string.album_notes_less else R.string.album_notes_more),
            style = IosTypography.caption,
            color = LocalGlassColors.current.secondaryContent,
            modifier = Modifier.padding(top = 6.dp).clickable(
                interactionSource = null, indication = null,
            ) { expanded = !expanded },
        )
    }
}

/** Space above every shelf: the client separates sections a little more than our first pass did. */
private val ArtistShelfSectionSpacing = 28.dp
private const val ArtistSquareShelfShown = 13
private const val ArtistVideoShelfShown = 10
private const val ArtistTopSongsShown = 10

private fun Map<ArtistShelfKind, SourceArtistShelf>.hasMore(kind: ArtistShelfKind): Boolean =
    get(kind)?.hasMore == true

private fun Map<ArtistShelfKind, SourceArtistShelf>.albums(kind: ArtistShelfKind): List<SourceAlbumInfo> =
    get(kind)?.items?.filterIsInstance<SourceItem.AlbumItem>()?.map { it.album }.orEmpty()

private fun Map<ArtistShelfKind, SourceArtistShelf>.songs(kind: ArtistShelfKind): List<Track> =
    get(kind)?.items?.filterIsInstance<SourceItem.TrackItem>()?.map { it.track }
        ?.filterNot { it.isMusicVideo }.orEmpty()

private fun Map<ArtistShelfKind, SourceArtistShelf>.videos(kind: ArtistShelfKind): List<Track> =
    get(kind)?.items?.filterIsInstance<SourceItem.TrackItem>()?.map { it.track }
        ?.filter { it.isMusicVideo }.orEmpty()

private fun Map<ArtistShelfKind, SourceArtistShelf>.playlists(kind: ArtistShelfKind): List<SourcePlaylist> =
    get(kind)?.items?.filterIsInstance<SourceItem.PlaylistItem>()?.map { it.playlist }.orEmpty()

private fun Map<ArtistShelfKind, SourceArtistShelf>.artists(kind: ArtistShelfKind): List<SourceArtistInfo> =
    get(kind)?.items?.filterIsInstance<SourceItem.ArtistItem>()?.map { it.artist }.orEmpty()

@Composable
private fun SourceArtistFeaturedAlbum(
    album: SourceAlbumInfo, provider: MusicProvider?, revision: String?,
    viewModel: SourceContentViewModel, artworkHeight: Dp, landscape: Boolean, onOpen: () -> Unit,
) {
    val canSave = provider is CollectionCapability && SourceCapability.COLLECTIONS in provider.capabilities &&
        ContentType.ALBUM in provider.collectionTypes && provider.canWriteCollections && provider.canReadCollections
    val contentRevision by viewModel.contentRevision.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val nav = LocalNavController.current
    var loading by remember(album.ref, provider, revision, contentRevision) { mutableStateOf(false) }
    var error by remember(album.ref, provider, revision, contentRevision) { mutableStateOf<SourceErrorCode?>(null) }
    var attempt by remember(album.ref) { mutableIntStateOf(0) }
    var saved by remember(album.ref, provider, revision) { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(album.ref, provider, revision, contentRevision, attempt) {
        loading = canSave
        error = null
        if (canSave) try { saved = viewModel.saved(album.ref) }
        catch (cancelled: CancellationException) { throw cancelled }
        catch (cause: Exception) { error = cause.sourceCode() }
        finally { loading = false }
    }
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val releaseDate = remember(album.publishedAtMs, configuration) {
        album.publishedAtMs?.takeIf { it > 0 }?.let {
            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(it))
        }
    }
    ArtistFeaturedAlbumLayout(landscape, artworkHeight,
        artwork = { modifier -> AsyncImage(album.artworkUrl, album.title, modifier, contentScale = ContentScale.Crop) },
        information = {
            ArtistFeaturedAlbumInformation(album.title, album.trackCount, releaseDate, landscape)
        }, action = {
            if (canSave) Box(Modifier.size(44.dp).clickable(
                interactionSource = null, indication = null, enabled = !busy && !loading,
                role = androidx.compose.ui.semantics.Role.Button,
            ) {
                when {
                    saved != null -> viewModel.setSaved(album.ref, saved != true)
                    else -> attempt++
                }
            }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(if (landscape) 36.dp else 32.dp).clip(CircleShape)
                    .background(LocalGlassColors.current.content.copy(alpha = 0.10f)), contentAlignment = Alignment.Center) {
                    SfIcon(if (saved == true) "checkmark" else "plus", if (saved == true) "取消收藏" else "收藏",
                        size = if (landscape) 18.dp else 16.dp, weight = FontWeight.SemiBold,
                        tint = LocalGlassColors.current.content)
                }
            }
        }, onClick = onOpen)
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun SourceArtistCatalogScreen(ref: ArtistRef, albums: Boolean, viewModel: SourceContentViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsState()
    val contentRevision by viewModel.contentRevision.collectAsState()
    val nav = LocalNavController.current
    val landscape = rememberDeviceInfo().isLandscape
    val focus = androidx.compose.ui.platform.LocalFocusManager.current
    var query by rememberSaveable(ref, albums, stateSaver = androidx.compose.ui.text.input.TextFieldValue.Saver) { mutableStateOf(androidx.compose.ui.text.input.TextFieldValue()) }
    var searchActive by remember(ref, albums) { mutableStateOf(false) }
    var menu by remember(ref) { mutableStateOf<Pair<Track, Rect>?>(null) }
    val trackMenuAnchor = rememberTrackMenuAnchorState()
    val tracks = state.items.filterIsInstance<SourceItem.TrackItem>().map { it.track }
    val records = state.sections.flatMap { it.items }.filterIsInstance<SourceItem.AlbumItem>().map { it.album }
    val visibleTracks = remember(tracks, query.text) { sourceDetailMatches(tracks, query.text) }
    val favoriteIds = rememberFavoriteTrackIds(remember(tracks) { tracks.map { it.toMediaMetadata() } }, enabled = !albums)
    val visibleAlbums = remember(records, query.text) { records.filter { album ->
        listOf(album.title, album.artists.joinToString(" ") { it.name }).joinToString(" ").contains(query.text.trim(), true)
    } }
    val play = rememberSourceQueuePlayer("source-artist:${ref.providerId}:${ref.artistId}", state.title)
    val searchQuery = query.text.trim()
    val listState = rememberLazyListState()
    var searchSettled by remember(ref, albums, searchQuery) { mutableStateOf(searchQuery.isEmpty()) }
    LaunchedEffect(ref) { viewModel.open(SourceContentRequest.Detail(ref)) }
    LaunchedEffect(ref, albums, searchQuery) {
        if (searchQuery.isEmpty()) {
            viewModel.updateArtistCatalogSearch(ref, albums, "")
            searchSettled = true
        } else {
            viewModel.updateArtistCatalogSearch(ref, albums, searchQuery)?.join()
            searchSettled = true
        }
    }
    val listScrollable by remember(listState) {
        derivedStateOf { listState.canScrollForward || listState.canScrollBackward }
    }
    val pagingEnabled = searchQuery.isEmpty() || (searchSettled && listScrollable)
    val overscrollThresholdPx = with(LocalDensity.current) { 24.dp.toPx() }
    val currentState by rememberUpdatedState(state)
    val overscrollLoadMore = remember(ref, albums, searchQuery, overscrollThresholdPx, viewModel) {
        object : NestedScrollConnection {
            private var draggedUpPx = 0f
            private var triggered = false

            override fun onPostScroll(
                consumed: Offset,
                available: Offset,
                source: NestedScrollSource,
            ): Offset {
                if (searchQuery.isEmpty() || !searchSettled || source != NestedScrollSource.UserInput) return Offset.Zero
                if (available.y < 0f) {
                    draggedUpPx += -available.y
                    if (!triggered && draggedUpPx >= overscrollThresholdPx) {
                        val latest = currentState
                        val canLoad = if (albums) {
                            latest.albumsHasMore && !latest.albumsLoading && !latest.loading && !latest.refreshing &&
                                latest.albumsError == null && latest.error == null
                        } else {
                            latest.hasMore && !latest.loading && !latest.refreshing && latest.error == null
                        }
                        if (canLoad) {
                            triggered = true
                            if (albums) viewModel.loadMoreArtistAlbums() else viewModel.loadMore()
                        }
                    }
                } else if (available.y > 0f) {
                    draggedUpPx = 0f
                }
                return Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                draggedUpPx = 0f
                triggered = false
                return Velocity.Zero
            }
        }
    }
    MeiloXPinnedListPage(stringResource(if (albums) R.string.artist_all_albums else R.string.artist_all_songs),
        bottomPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding(),
        modifier = Modifier.nestedScroll(overscrollLoadMore),
        listState = listState,
        horizontalContentPadding = 0.dp, largeTitleHorizontalPadding = 20.dp,
        verticalArrangement = Arrangement.spacedBy(0.dp), onNavigateBack = nav::navigateUp) {
        item("catalog-search") {
            GlasmioSearchBar(query, { query = it }, searchActive, { searchActive = it },
                onClose = { query = androidx.compose.ui.text.input.TextFieldValue(); searchActive = false },
                placeholder = stringResource(if (albums) R.string.artist_albums_search else R.string.artist_songs_search),
                closeContentDescription = stringResource(R.string.cancel), onSearch = { focus.clearFocus() },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(bottom = 12.dp))
        }
        if (searchQuery.isNotEmpty() && state.error == null && (!albums || state.albumsError == null)) item("catalog-search-status") {
            ArtistCatalogSearchStatus(if (albums) records.size else tracks.size,
                if (albums) visibleAlbums.size else visibleTracks.size,
                state.loading || state.albumsLoading, if (albums) state.albumsHasMore else state.hasMore)
        }
        if (albums) {
            items(visibleAlbums, key = { it.ref.albumId }) { album ->
                var saved by remember(album.ref, state.providerVersion, state.accountRevision) { mutableStateOf(false) }
                LaunchedEffect(album.ref, state.providerVersion, state.accountRevision, contentRevision) {
                    saved = try { viewModel.saved(album.ref) }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { false }
                }
                LandscapeMediaRow(image = album.artworkUrl, title = album.title,
                    artist = album.artists.joinToString(" / ") { it.name },
                    detail = stringResource(R.string.playlist_song_count, album.trackCount),
                    onClick = { navigateSourceContent(nav, album.ref) },
                    modifier = Modifier.padding(horizontal = if (landscape) 32.dp else 20.dp),
                    album = "", favorite = saved, showDivider = album != visibleAlbums.lastOrNull(),
                    prioritizeDetail = true)
            }
            state.albumsError?.let { error -> item("catalog-albums-error") {
                GlasmioListRow(sourceErrorMessage(error), trailing = { Text(stringResource(R.string.retry)) },
                    onClick = if (state.albumsHasMore) viewModel::loadMoreArtistAlbums else viewModel::refresh)
            } }
            if (state.albumsLoading || state.albumsHasMore && state.albumsError == null && state.error == null && pagingEnabled) {
                item("catalog-albums-pagination") {
                    if (!state.albumsLoading && !state.loading && !state.refreshing) {
                        val page = listOf(ref, state.providerVersion, state.accountRevision, state.albumsNextOffset, state.albumsNextCursor)
                        AutomaticPagination(page, viewModel::loadMoreArtistAlbums)
                    }
                    LoadingView()
                }
            }
        } else {
            items(visibleTracks, key = { "${it.index}:${TrackRefCodec.encode(it.value.ref)}" }) { indexed ->
                val track = indexed.value
                LandscapeMediaRow(image = track.artworkUrl, title = track.title,
                    artist = track.artists.joinToString(" / ") { it.name },
                    detail = if (landscape) com.ljyh.mei.utils.TimeUtils.formatDuration(track.durationMs) else "",
                    onClick = { play(tracks, indexed.index) },
                    modifier = Modifier.padding(horizontal = if (landscape) 32.dp else 20.dp),
                    album = track.album.title, favorite = track.toMediaMetadata().mediaId in favoriteIds,
                    showDivider = indexed != visibleTracks.lastOrNull(), fullWidthTrackPress = true,
                    copyNamesOnLongPress = true,
                    onMore = { menu = track to it }, menuAnchorState = trackMenuAnchor, trackRef = track.ref,
                    hasAlternateVersion = track.hasAlternateVersion)
            }
            sourceDetailPagingStatus(
                state = state,
                onRetry = if (state.items.isNotEmpty() && state.hasMore) viewModel::loadMore else viewModel::refresh,
                onMore = viewModel::loadMore,
                pagingEnabled = pagingEnabled,
                horizontalPadding = if (landscape) 32.dp else 20.dp,
            )
        }
        if (!state.loading && state.error == null && (if (albums) records.isEmpty() && !state.albumsHasMore else tracks.isEmpty() && !state.hasMore)) {
            item("artist-catalog-empty") {
                Text(stringResource(if (albums) R.string.artist_albums_empty else R.string.artist_songs_empty),
                    modifier = Modifier.padding(20.dp), color = LocalGlassColors.current.secondaryContent)
            }
        }
        if (albums && state.loading && !state.albumsLoading) item("artist-catalog-loading") { LoadingView() }
        if (albums && state.error != null) item("artist-catalog-error") {
            GlasmioListRow(sourceErrorMessage(state.error!!), onClick = viewModel::refresh)
        }
    }
    SourceTrackActions(menu, { menu = null }, viewModel, menuAnchorState = trackMenuAnchor)
}

internal fun LazyListScope.sourceContentStatus(
    state: SourceContentState,
    onRetry: () -> Unit,
    onMore: () -> Unit,
    trackRows: Boolean = state.items.any { it is SourceItem.TrackItem } || state.detail is SourceItem.TrackItem,
) {
    if (state.loading) {
        if (trackRows) sourceTrackSkeletons(state, "source-content-loading")
        else item("source-content-loading") { LoadingView() }
    }
    state.error?.let { error -> item("source-content-error") { GlasmioGroupedList(Modifier.padding(top = 10.dp)) {
        GlasmioListRow(sourceErrorMessage(error), trailing = { Text("重试") }, onClick = onRetry)
    } } }
    if (!state.loading && !state.hasMore && !state.albumsHasMore && state.error == null && state.items.isEmpty() && state.sections.isEmpty()) item("source-content-empty") {
        GlasmioGroupedList(Modifier.padding(top = 10.dp)) { GlasmioListRow("暂无内容", showTopSeparator = false, showDisclosure = false) }
    }
    if (!state.loading && state.hasMore && state.error == null) {
        item("source-content-more:${state.nextOffset}") {
            LaunchedEffect(state.providerId, state.providerVersion, state.accountRevision, state.nextOffset, state.nextCursor) {
                onMore()
            }
            if (!trackRows) LoadingView()
        }
        if (trackRows) sourceTrackSkeletons(state, "source-content-more-loading")
    }
}

@Composable
fun SourcePlaylistEditorScreen(providerId: String, playlistId: String? = null, viewModel: SourceContentViewModel = hiltViewModel()) {
    val nav = LocalNavController.current
    val state by viewModel.state.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val message by viewModel.message.collectAsState()
    var title by rememberSaveable(providerId, playlistId) { mutableStateOf("") }
    var description by rememberSaveable(providerId, playlistId) { mutableStateOf("") }
    var initialized by rememberSaveable(providerId, playlistId) { mutableStateOf(false) }
    var draftOwner by rememberSaveable(providerId, playlistId) { mutableStateOf<String?>(null) }
    val ref = playlistId?.let { PlaylistRef(providerId, it) }
    val provider = providers.firstOrNull { it.id == providerId && it.status == SourceStatus.READY }
    val editor = (provider as? PlaylistEditCapability)?.takeIf { SourceCapability.PLAYLIST_EDIT in provider.capabilities }
    val playlist = (state.detail as? SourceItem.PlaylistItem)?.playlist?.takeIf { it.ref == ref }
    val owner = "${state.providerVersion}|${state.accountRevision.orEmpty()}"
    val matchingSource = state.providerId == providerId && state.providerVersion.isNotBlank() && state.providerVersion == provider?.version
    LaunchedEffect(providerId, playlistId) {
        if (ref == null) viewModel.prepareEditor(providerId) else viewModel.open(SourceContentRequest.Detail(ref))
    }
    LaunchedEffect(matchingSource, owner, playlist) {
        if (matchingSource) {
            if (draftOwner != owner) {
                title = ""; description = ""; initialized = false; draftOwner = owner
            }
            if (!initialized && playlist != null) {
                title = playlist.title; description = playlist.description.orEmpty(); initialized = true
            }
        }
    }
    val allowed = if (ref == null) PlaylistEditAction.CREATE in editor?.playlistEditActions.orEmpty()
        else PlaylistEditAction.UPDATE in editor?.playlistEditActions.orEmpty() && PlaylistEditAction.UPDATE in playlist?.editableActions.orEmpty()
    val formReady = matchingSource && draftOwner == owner && (ref == null || initialized && playlist != null)
    MeiloXPinnedListPage(title = if (ref == null) "新建歌单" else "编辑歌单", onNavigateBack = nav::navigateUp,
        bottomPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding(), actions = {
            listOf(meiloxHeaderAction("save-playlist", "保存", enabled = !busy && !state.loading && state.error == null &&
                formReady && allowed && title.isNotBlank(), onClick = {
                if (ref == null) viewModel.createPlaylist(title.trim(), description) { nav.navigateUp() }
                else viewModel.updatePlaylist(ref, title.trim(), description) { nav.navigateUp() }
            }) { SfIcon("checkmark", null, size = 22.dp) })
        }) {
        if (formReady) item("playlist-form") { GlasmioGroupedList {
            GlasmioTextField(value = title, onValueChange = { title = it }, placeholder = "歌单名称")
            GlasmioTextField(value = description, onValueChange = { description = it }, placeholder = "简介")
        } }
        if (state.loading || !matchingSource && state.error == null) item("playlist-form-loading") { LoadingView() }
        if (matchingSource && !allowed && !state.loading && state.error == null) item("playlist-form-unavailable") {
            GlasmioGroupedList { GlasmioListRow(if (ref == null) "此音源不支持创建歌单" else "此歌单不支持编辑", showTopSeparator = false, showDisclosure = false) }
        }
        state.error?.let { error -> item("playlist-form-error") {
            GlasmioGroupedList { GlasmioListRow(sourceErrorMessage(error), onClick = viewModel::refresh) }
        } }
    }
    GlasmioAlertDialog(visible = message != null, onDismissRequest = viewModel::dismissMessage, title = "操作失败",
        message = message?.let { sourceErrorMessage(it) }.orEmpty(), buttons = listOf(GlasmioAlertButtonSpec("好", onClick = viewModel::dismissMessage)))
}

@Composable
fun SourcePlaylistPickerScreen(track: TrackRef, viewModel: SourceContentViewModel = hiltViewModel()) {
    // Retain the destination for navigation stacks saved before the picker moved to a sheet.
    val nav = LocalNavController.current
    SourcePlaylistPicker(track, viewModel, onDismiss = { nav.navigateUp() }, asSheet = false)
}

@Composable
internal fun SourcePlaylistPickerSheet(
    track: TrackRef,
    onDismiss: () -> Unit,
    viewModel: SourceContentViewModel = hiltViewModel(key = "playlist-picker"),
) {
    SourcePlaylistPicker(track, viewModel, onDismiss, asSheet = true)
}

@Composable
private fun SourcePlaylistPicker(
    track: TrackRef,
    viewModel: SourceContentViewModel,
    onDismiss: () -> Unit,
    asSheet: Boolean,
) {
    val state by viewModel.state.collectAsState()
    val message by viewModel.message.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val provider = providers.firstOrNull { it.id == track.providerId && it.status == SourceStatus.READY }
    var showCreate by remember(track.providerId, provider, state.accountRevision) { mutableStateOf(false) }
    val canCreate = SourceCapability.PLAYLIST_EDIT in provider?.capabilities.orEmpty() &&
        PlaylistEditAction.CREATE in (provider as? PlaylistEditCapability)?.playlistEditActions.orEmpty()
    val currentAccountRevision = (provider as? AccountRevisionCapability)?.accountRevision.observedAccountRevision()
    LaunchedEffect(track) {
        if (asSheet) viewModel.dismissMessage()
        viewModel.open(SourceContentRequest.Library(
            LibraryCollection.CREATED_PLAYLISTS, track.providerId, includeLikedPlaylist = true,
        ))
    }
    if (asSheet) {
        DisposableEffect(viewModel) {
            onDispose { viewModel.close() }
        }
    }
    // A sheet can reopen for another source or account while its previous library is still loaded.
    val pickerState = if (asSheet && (state.providerId != track.providerId ||
            provider != null && (state.providerVersion != provider.version || state.accountRevision != currentAccountRevision))) {
        SourceContentState(loading = true)
    } else state
    val likedPlaylist = pickerState.likedPlaylist
    val playlists = buildList {
        likedPlaylist?.let { add(SourceItem.PlaylistItem(it)) }
        addAll(pickerState.items.filterIsInstance<SourceItem.PlaylistItem>().filter {
            it.ref != likedPlaylist?.ref && PlaylistEditAction.ADD_TRACKS in it.playlist.editableActions
        })
    }
    val dismissal = if (asSheet) rememberMeiloXSheetDismissal(onDismiss) else null
    val onAdded: () -> Unit = if (dismissal != null) {
        { dismissal.requestDismiss() }
    } else onDismiss
    val rows: LazyListScope.() -> Unit = {
        if (canCreate) item("create-playlist") {
            GlasmioGroupedList(Modifier.padding(top = if (asSheet) 0.dp else 10.dp, bottom = 24.dp)) {
                GlasmioListRow(stringResource(R.string.create_playlist_title), systemName = "plus.circle",
                    showTopSeparator = false, enabled = !busy && !pickerState.loading && pickerState.account != null,
                    onClick = { showCreate = true })
            }
        }
        groupedLazyItems(playlists, key = { it.ref.playlistId }, firstItemTopPadding = if (asSheet || canCreate) 0.dp else 10.dp) { item, index ->
            GlasmioListRow(item.title, showTopSeparator = index > 0, enabled = !busy && dismissal?.isDismissing != true,
                onClick = { viewModel.addTrackToPlaylist(item.ref, track, onAdded) })
        }
        sourceContentStatus(pickerState.copy(items = playlists), viewModel::refresh, viewModel::loadMore)
    }
    val title = stringResource(R.string.add_to_playlist_title)
    if (dismissal != null) {
        AddToPlaylistSheet(title, dismissal, content = rows)
    } else {
        MeiloXPinnedListPage(
            title,
            onNavigateBack = onDismiss,
            bottomPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding(),
            verticalArrangement = Arrangement.spacedBy(0.dp),
            content = rows,
        )
    }
    if (showCreate && canCreate) CreatePlaylistSheet(
        onDismiss = { showCreate = false },
        onConfirm = { name, privacy ->
            showCreate = false
            viewModel.createPlaylist(name, privacy = privacy, expectedProvider = provider,
                expectedAccountRevision = state.accountRevision)
        },
    )
    GlasmioAlertDialog(visible = message != null, onDismissRequest = viewModel::dismissMessage, title = "操作失败",
        message = message?.let { sourceErrorMessage(it) }.orEmpty(), buttons = listOf(GlasmioAlertButtonSpec("好", onClick = viewModel::dismissMessage)))
}
