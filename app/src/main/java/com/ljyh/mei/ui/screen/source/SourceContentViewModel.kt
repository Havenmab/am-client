package com.ljyh.mei.ui.screen.source

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ljyh.mei.source.api.*
import com.ljyh.mei.source.core.AppleArtistLogo
import com.ljyh.mei.source.core.AppleArtistLogoResolver
import com.ljyh.mei.source.core.ProviderRegistry
import com.ljyh.mei.source.core.SourcePreferences
import com.ljyh.mei.source.core.SourceRouter
import com.ljyh.mei.source.core.SourceFeatureClient
import com.ljyh.mei.source.core.SourceHomeFeedCache
import com.ljyh.mei.source.core.SourceHomeCacheOwner
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import com.ljyh.mei.ui.screen.artist.ArtistCatalogSearchPageBudget
import com.ljyh.mei.ui.screen.artist.ArtistCatalogSearchDebounceMillis

sealed interface SourceContentRequest {
    data class Feed(val kind: FeedKind, val categoryId: String? = null, val providerId: String? = null) : SourceContentRequest
    data class Library(val collection: LibraryCollection, val providerId: String? = null,
        val includeLikedPlaylist: Boolean = false) : SourceContentRequest
    data class Detail(val ref: ContentRef) : SourceContentRequest
    data class ArtistInformation(val ref: ArtistRef) : SourceContentRequest
    /** One artist work shelf, paged: the page behind a shelf's chevron. */
    data class ArtistWorks(val ref: ArtistRef, val kind: ArtistShelfKind) : SourceContentRequest
    data class Account(val providerId: String) : SourceContentRequest
    data class Editor(val providerId: String) : SourceContentRequest
}

internal data class SourceDetailTracks(
    val ref: ContentRef,
    val title: String,
    val tracks: List<Track>,
    val provider: MusicProvider,
    val providerVersion: String,
    val accountRevision: String?,
    val account: SourceAccount?,
    val generation: Long,
    val contentRevision: Long,
    val editableActions: Set<PlaylistEditAction> = emptySet(),
    val isComplete: Boolean = true,
)

data class SourceContentState(
    val providerId: String = "",
    val providerVersion: String = "",
    val accountRevision: String? = null,
    val title: String = "",
    val artworkUrl: String = "",
    val description: String? = null,
    val detail: SourceItem? = null,
    val account: SourceAccount? = null,
    val items: List<SourceItem> = emptyList(),
    val sections: List<SourceFeedSection> = emptyList(),
    val categories: List<SourceCategory> = emptyList(),
    val loading: Boolean = false,
    val refreshing: Boolean = false,
    val hasMore: Boolean = false,
    val nextCursor: String? = null,
    val nextOffset: Int = 0,
    val error: SourceErrorCode? = null,
    val cachedSnapshot: Boolean = false,
    val hasSnapshotContent: Boolean = false,
    val albumsHasMore: Boolean = false,
    val albumsNextCursor: String? = null,
    val albumsNextOffset: Int = 0,
    val albumsLoading: Boolean = false,
    val albumsError: SourceErrorCode? = null,
    val artistLogo: AppleArtistLogo? = null,
    /** The artist page's editorial shelves, in the order the page shows them. */
    val artistShelves: List<SourceArtistShelf> = emptyList(),
    /** The shelves under the album being viewed (more by the artist, featured on, related). */
    val albumShelves: List<SourceAlbumShelf> = emptyList(),
    /** Other editions of the album being viewed, for its "Other Versions" shelf. */
    val albumVersions: List<SourceAlbumInfo> = emptyList(),
    val artistShelvesLoading: Boolean = false,
    val artistShelvesError: SourceErrorCode? = null,
    val likedPlaylist: SourcePlaylist? = null,
)

internal fun SourceContentState.playlistEditActions(ref: ContentRef, provider: MusicProvider?): Set<PlaylistEditAction> {
    val playlist = (detail as? SourceItem.PlaylistItem)?.playlist ?: return emptySet()
    val editor = provider as? PlaylistEditCapability ?: return emptySet()
    if (playlist.ref != ref || providerId != ref.providerId || provider.id != providerId || provider.version != providerVersion ||
        provider.status != SourceStatus.READY || SourceCapability.PLAYLIST_EDIT !in provider.capabilities || cachedSnapshot) return emptySet()
    return playlist.editableActions.intersect(editor.playlistEditActions)
}

/** Every page is pinned to its provider and account; stale work cannot refill a replacement page. */
@HiltViewModel
class SourceContentViewModel @Inject constructor(
    private val router: SourceRouter,
    private val preferences: SourcePreferences,
    private val registry: ProviderRegistry,
    internal val features: SourceFeatureClient? = null,
    private val homeCache: SourceHomeFeedCache? = null,
    private val artistLogos: AppleArtistLogoResolver? = null,
) : ViewModel() {
    val providers = registry.providers
    val contentRevision = router.contentRevision
    val selectedProviderId = preferences.settings.map { it.preferredBrowseProvider }
        .stateIn(viewModelScope, SharingStarted.Eagerly, preferences.latest?.preferredBrowseProvider.orEmpty())
    private val request = MutableStateFlow<SourceContentRequest?>(null)
    private var artistLogoRequested = false
    private var artistShelvesRequested = false
    private val refreshVersion = MutableStateFlow(0L)
    private var consumedRefreshVersion = 0L
    private val mutableState = MutableStateFlow(SourceContentState(loading = true))
    val state = mutableState.asStateFlow()
    private val mutableBusy = MutableStateFlow(false)
    val busy = mutableBusy.asStateFlow()
    private val mutableMessage = MutableStateFlow<SourceErrorCode?>(null)
    val message = mutableMessage.asStateFlow()
    private var generation = 0L
    private var displayedRequest: SourceContentRequest? = null
    private var displayedProvider: MusicProvider? = null
    private var pagination: Job? = null
    private var albumPagination: Job? = null
    private var artistLogoJob: Job? = null
    private val navigationTracks = Collections.synchronizedMap(HashMap<TrackRef, Track>())
    private val navigationMisses: MutableSet<TrackRef> =
        Collections.newSetFromMap(ConcurrentHashMap<TrackRef, Boolean>())
    private var artistShelvesJob: Job? = null
    private var albumShelvesJob: Job? = null
    private var albumVersionsJob: Job? = null
    private var artistSearchJob: Job? = null
    private var artistSearchPage: Job? = null
    private var artistSearchSelection: Triple<ArtistRef, Boolean, String>? = null
    private val seenPages = mutableSetOf<List<ContentRef>>()
    private val seenCursors = mutableSetOf<String>()
    private val detailTracksMutex = Mutex()
    private var detailTracksCache: SourceDetailTracks? = null
    private var playlistPreload: Job? = null

    init {
        viewModelScope.launch {
            combine(request, selectedProviderId, registry.revision, router.contentRevision, refreshVersion) {
                    requested, preferred, registryRevision, contentRevision, refresh ->
                val catalog = requested is SourceContentRequest.ArtistInformation ||
                    requested is SourceContentRequest.ArtistWorks ||
                    requested is SourceContentRequest.Detail && requested.ref is ArtistRef
                // A like or a saved collection changes no feed, so a feed does not reload for one.
                val feed = requested is SourceContentRequest.Feed
                PageSelection(requested, requested.providerId(preferred), registryRevision,
                    if (catalog || feed) 0L else contentRevision, refresh)
            }.distinctUntilChanged().collectLatest { selection ->
                val explicitRefresh = selection.refresh > consumedRefreshVersion
                consumedRefreshVersion = maxOf(consumedRefreshVersion, selection.refresh)
                invalidatePage()
                val requested = selection.request ?: return@collectLatest
                val id = selection.providerId.takeIf(String::isNotBlank) ?: return@collectLatest
                registry.awaitInitialized()
                val provider = registry.provider(id)
                val revisionFlow: Flow<String?> = (provider as? AccountRevisionCapability)?.accountRevision ?: flowOf(null)
                var refreshPending = explicitRefresh
                try {
                    revisionFlow.distinctUntilChanged().collectLatest account@{ accountRevision ->
                        invalidatePage()
                        val token = generation
                        val refreshing = refreshPending
                        refreshPending = false
                        val previous = state.value
                        val sameSource = displayedProvider === provider && previous.providerId == id && previous.providerVersion == provider?.version.orEmpty() &&
                            previous.accountRevision == accountRevision
                        val sameOwner = displayedRequest == requested && sameSource
                        val retainedCategories = previous.categories.takeIf {
                            sameSource && requested is SourceContentRequest.Feed &&
                                (displayedRequest as? SourceContentRequest.Feed)?.kind == requested.kind
                        }.orEmpty()
                        if (!sameOwner) mutableMessage.value = null
                        mutableState.value = if (sameOwner) previous.copy(loading = true, refreshing = refreshing, error = null,
                            albumsLoading = false, albumsError = null) else SourceContentState(providerId = id,
                            providerVersion = provider?.version.orEmpty(), accountRevision = accountRevision,
                            account = previous.account.takeIf { sameSource }, categories = retainedCategories, loading = true,
                            refreshing = refreshing)
                        displayedRequest = requested
                        displayedProvider = provider
                        val home = requested is SourceContentRequest.Feed && requested.kind == FeedKind.HOME && requested.categoryId == null
                        val owner = provider?.takeIf { requested.canCacheSnapshot() }
                            ?.let { SourceHomeCacheOwner(id, it.instanceId, it.version, accountRevision) }
                        val cacheGuard: suspend () -> Unit = {
                            currentCoroutineContext().ensureActive()
                            if (token != generation || provider == null || !sameOwner(provider, state.value)) throw CancellationException("Home cache owner changed")
                        }
                        // A feed snapshot written today needs no request at all; an older one is shown
                        // first and refreshed underneath.
                        val cached = if (requested is SourceContentRequest.Feed && !refreshing && owner != null && provider != null)
                            homeCache?.readSnapshot(owner, provider, allowStale = false,
                                snapshot = requested.librarySnapshotKey(), ensureCurrent = cacheGuard) else null
                        if (cached != null) {
                            mutableState.value = state.value.copy(sections = cached.sections, categories = cached.categories, loading = false,
                                hasMore = cached.hasMore, nextCursor = cached.nextCursor, error = null, cachedSnapshot = false,
                                hasSnapshotContent = true)
                            return@account
                        }
                        if (requested.canCacheSnapshot() && provider?.status == SourceStatus.READY &&
                            homeCache?.isOffline() == true) {
                            if (!retainSnapshotContent(state.value) && !restoreCachedPage(requested, provider, token)) {
                                mutableState.value = state.value.copy(loading = false, refreshing = false,
                                    error = SourceErrorCode.NETWORK)
                            }
                            return@account
                        }
                        // A first visit shows the cached page and refreshes underneath; a pull to refresh or a
                        // reload after an edit goes straight to the network so the stale copy never flashes back.
                        // It is the same snapshot the offline path restores, so only the timing changes: the
                        // first paint no longer waits for the network, and a failed refresh keeps the page.
                        if (!sameOwner && !refreshing && requested.canCacheSnapshot() && provider?.status == SourceStatus.READY) {
                            restoreCachedPage(requested, provider, token)
                        }
                        load(requested, id, token, append = false, refresh = refreshing, forceAccountRefresh = refreshing)
                        // Home originally publishes the complete recommendation feed, including later modules.
                        if (requested is SourceContentRequest.Feed && requested.kind == FeedKind.HOME) {
                            var pages = 1
                            while (token == generation && state.value.error == null && !state.value.cachedSnapshot &&
                                state.value.hasMore && pages < 10) {
                                mutableState.value = state.value.copy(loading = true)
                                load(requested, id, token, append = true)
                                pages++
                            }
                            val current = state.value
                            if (token == generation && home && current.error?.isSnapshotTransportFailure() == true) {
                                // Prefer the previous complete feed when a new stream stops between pages.
                                val retained = sameOwner && !previous.hasMore && retainSnapshotContent(previous)
                                if (!retained && provider != null) {
                                    restoreCachedPage(requested, provider, token)
                                }
                            }
                            if (token == generation && state.value.error == null && !state.value.cachedSnapshot && state.value.hasMore) {
                                mutableState.value = state.value.copy(loading = false, hasMore = false, error = SourceErrorCode.INVALID_RESPONSE)
                            }
                            if (token == generation && state.value.error == null && !state.value.cachedSnapshot &&
                                !state.value.hasMore && owner != null) {
                                homeCache?.write(owner, SourceFeedPage(state.value.sections, state.value.categories), cacheGuard)
                            }
                        }
                        if (token == generation) {
                            mutableState.value = state.value.copy(refreshing = false)
                            // Only a complete index can hydrate rows without a second traversal of the cursors.
                            if (requested is SourceContentRequest.Detail && requested.ref is PlaylistRef &&
                                provider is CatalogIndexCapability && provider is BatchCatalogCapability &&
                                provider.supportsBatchTrackRequests && SourceCapability.TRACK in provider.capabilities &&
                                state.value.error == null && !state.value.cachedSnapshot) {
                                warmPlaylist(requested.ref, token)
                            }
                        }
                    }
                } catch (cancelled: CancellationException) { throw cancelled
                } catch (error: Exception) {
                    invalidatePage()
                    mutableState.value = SourceContentState(providerId = id, providerVersion = provider?.version.orEmpty(), error = error.sourceCode())
                }
            }
        }
    }

    private fun invalidatePage() {
        generation++
        detailTracksCache = null
        playlistPreload?.cancel()
        playlistPreload = null
        pagination?.cancel()
        albumPagination?.cancel()
        artistLogoJob?.cancel()
        artistLogoJob = null
        artistShelvesJob?.cancel()
        artistShelvesJob = null
        albumShelvesJob?.cancel()
        albumShelvesJob = null
        albumVersionsJob?.cancel()
        albumVersionsJob = null
        artistSearchJob?.cancel()
        seenPages.clear()
        seenCursors.clear()
    }
    /**
     * [artistShelves] stays off for the artist's see-all lists: those open the same detail request but
     * only list one catalogue page, so the editorial shelves would be a request nobody reads.
     */
    fun open(value: SourceContentRequest, artistLogo: Boolean = false, artistShelves: Boolean = false) {
        artistLogoRequested = artistLogo
        artistShelvesRequested = artistShelves
        request.value = value
    }
    internal fun close() {
        request.value = null
        invalidatePage()
    }
    fun prepareEditor(providerId: String) { request.value = SourceContentRequest.Editor(providerId) }
    fun refresh() { refreshVersion.value++ }

    internal fun refreshOnPull(expected: SourceContentRequest, providerId: String): Boolean {
        val current = mutableState.value
        if (request.value != expected || displayedRequest != expected ||
            providerId.isBlank() || providerId != current.providerId ||
            providerId != expected.providerId(selectedProviderId.value) ||
            current.loading || current.refreshing
        ) return false

        // Hold the pull indicator open while the request flow starts the refresh.
        mutableState.value = current.copy(refreshing = true)
        refresh()
        return true
    }

    fun dismissMessage() { mutableMessage.value = null }
    fun provider(id: String = state.value.providerId): MusicProvider? = registry.provider(id)

    /**
     * Resolves the catalog row behind a queue item for the player's "go to artist / album" menu.
     * Album and playlist track lists only carry display names, and rows restored from the local
     * table keep no refs at all, so the menu has nothing to navigate with until this lookup runs.
     * One request per track; hits and misses are both cached so a row is never re-requested.
     */
    internal suspend fun navigationTrack(ref: TrackRef): Track? {
        navigationTracks[ref]?.let { return it }
        if (navigationMisses.contains(ref)) return null
        val catalog = registry.provider(ref.providerId) as? CatalogCapability
        val track = catalog?.let { provider ->
            try {
                provider.getTrack(ref)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }
        if (track == null) navigationMisses += ref else navigationTracks[ref] = track
        return track
    }

    fun loadMore() = loadMore(DEFAULT_PAGE_SIZE)

    internal fun loadMore(limit: Int) {
        val current = mutableState.value
        val requested = request.value ?: return
        if (requested != displayedRequest || !current.hasMore || current.loading || current.refreshing || pagination?.isActive == true || playlistPreload?.isActive == true) return
        val token = generation
        val pageLimit = limit.coerceIn(1, MAX_PAGE_SIZE)
        mutableState.value = current.copy(loading = true, error = null)
        pagination = viewModelScope.launch { load(requested, current.providerId, token, append = true, pageLimit = pageLimit) }
    }

    internal sealed interface IndexedTrackSet {
        data class Unsupported(val providerId: String) : IndexedTrackSet
        data object Unavailable : IndexedTrackSet
        data class Ids(val providerId: String, val ids: Set<TrackRef>) : IndexedTrackSet
    }

    internal suspend fun indexedTrackIds(requested: SourceContentRequest): IndexedTrackSet {
        val owner = displayedProvider ?: return IndexedTrackSet.Unavailable
        if (requested != displayedRequest || requested != request.value) return IndexedTrackSet.Unavailable
        val catalog = owner as? CatalogIndexCapability ?: return IndexedTrackSet.Unsupported(owner.id)
        val playlistId = ((requested as? SourceContentRequest.Detail)?.ref as? PlaylistRef)?.playlistId
        val collection = (requested as? SourceContentRequest.Library)?.collection
        if (playlistId == null && collection != LibraryCollection.LIKED_TRACKS) return IndexedTrackSet.Unavailable
        val token = generation
        val revision = contentRevision.value
        val index = try {
            catalog.completeTrackIds(playlistId.orEmpty(), collection)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            return IndexedTrackSet.Unavailable
        }
        if (token != generation || revision != contentRevision.value || requested != request.value ||
            registry.provider(owner.id) !== owner) return IndexedTrackSet.Unavailable
        if (index == null) return IndexedTrackSet.Unsupported(owner.id)
        if (playlistId != null && index.playlistId != playlistId) return IndexedTrackSet.Unavailable
        return IndexedTrackSet.Ids(owner.id, index.ids.toHashSet())
    }

    internal suspend fun indexedTrackMembership(requested: SourceContentRequest, track: TrackRef): Boolean? =
        when (val result = indexedTrackIds(requested)) {
            is IndexedTrackSet.Unsupported -> if (track.providerId == result.providerId) null else false
            IndexedTrackSet.Unavailable -> false
            is IndexedTrackSet.Ids -> track.providerId == result.providerId && track in result.ids
        }

    internal suspend fun locateTrack(requested: SourceContentRequest, track: TrackRef): Int? {
        val token = generation
        val revision = contentRevision.value
        var retried = false
        while (token == generation && revision == contentRevision.value && requested == displayedRequest &&
            requested == request.value && track.providerId == displayedProvider?.id) {
            val current = state.value
            val index = current.items.indexOfFirst { it.ref == track }
            if (index >= 0) return index
            if (current.refreshing || !current.hasMore) return null

            val pending = playlistPreload?.takeIf { it.isActive } ?: pagination?.takeIf { it.isActive } ?: run {
                if (current.loading || current.error != null && retried) return null
                if (current.error != null) retried = true
                loadMore()
                if (state.value == current) return null
                pagination ?: return null
            }
            if (withTimeoutOrNull(10_000L) { pending.join() } == null) return null
        }
        return null
    }

    private suspend fun load(requested: SourceContentRequest, id: String, token: Long, append: Boolean, refresh: Boolean = false,
        pageLimit: Int = DEFAULT_PAGE_SIZE,
        forceAccountRefresh: Boolean = false, retryCancellation: Boolean = true) {
        val previous = mutableState.value
        val page = PageRequest(if (append) previous.nextOffset else 0, pageLimit.coerceIn(1, MAX_PAGE_SIZE),
            if (append) previous.nextCursor else null, refresh = refresh && !append)
        var received = 0
        var incomingRefs = emptyList<ContentRef>()
        var loadingProvider: MusicProvider? = null
        suspend fun ownsActivePage(): Boolean {
            currentCoroutineContext().ensureActive()
            val owner = loadingProvider ?: return false
            return token == generation && request.value == requested && displayedRequest == requested &&
                displayedProvider === owner && sameOwner(owner, previous)
        }
        try {
            val boundProvider = registry.requireProvider(id)
            loadingProvider = boundProvider
            if (boundProvider.version != previous.providerVersion) throw CancellationException("Source changed before loading")
            val result = when (requested) {
                is SourceContentRequest.Feed -> {
                    val feed = router.getFeed(id, requested.kind, requested.categoryId, page)
                    received = page.limit
                    incomingRefs = feed.sections.flatMap { section -> section.items.map { it.ref } }
                    previous.copy(sections = mergeSections(if (append) previous.sections else emptyList(), feed.sections),
                        categories = feed.categories.ifEmpty { previous.categories },
                        hasMore = feed.hasMore, nextCursor = feed.nextCursor)
                }
                is SourceContentRequest.Library -> {
                    val account = if (append) previous.account else if (SourceCapability.ACCOUNT in router.registry.requireProvider(id).capabilities)
                        router.account(id, refresh = forceAccountRefresh) else null
                    currentCoroutineContext().ensureActive()
                    if (token != generation || !sameOwner(boundProvider, previous)) return
                    mutableState.value = state.value.copy(account = account)
                    val collection = router.library(id, requested.collection, page)
                    received = collection.items.size
                    incomingRefs = collection.items.map { it.ref }
                    val likedPlaylist = if (requested.includeLikedPlaylist && !append) {
                        try {
                            router.likedPlaylist(boundProvider, previous.accountRevision)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: SourceException) {
                            if (error.code == SourceErrorCode.AUTH_REQUIRED || error.code == SourceErrorCode.AUTH_EXPIRED) throw error
                            timber.log.Timber.tag("SourceContent").w(error, "Liked playlist unavailable")
                            previous.likedPlaylist
                        }
                    } else previous.likedPlaylist
                    previous.copy(account = account, items = mergeItems(previous.items, collection.items, append),
                        hasMore = collection.hasMore, nextCursor = collection.nextCursor, likedPlaylist = likedPlaylist)
                }
                is SourceContentRequest.Detail -> when (val ref = requested.ref) {
                    is PlaylistRef -> coroutineScope {
                        // A refresh updates the collection revision used by the header. First visits can read both concurrently.
                        val pendingTracks = async { router.playlistTracks(ref, page) }
                        if (page.refresh) pendingTracks.await()
                        val info = if (append) (previous.detail as? SourceItem.PlaylistItem)?.playlist ?: router.playlist(ref) else router.playlist(ref)
                        currentCoroutineContext().ensureActive()
                        if (token != generation || !sameOwner(boundProvider, previous)) {
                            pendingTracks.cancel()
                            // The page check after this block drops the result; the tracks read is not awaited.
                            return@coroutineScope previous
                        }
                        if (!append) mutableState.value = state.value.copy(title = info.title, artworkUrl = info.artworkUrl,
                            description = info.description, detail = SourceItem.PlaylistItem(info))
                        val tracks = pendingTracks.await()
                        received = tracks.items.size
                        incomingRefs = tracks.items.map { it.ref }
                        previous.copy(title = info.title, artworkUrl = info.artworkUrl, description = info.description,
                            detail = SourceItem.PlaylistItem(info), items = mergeTrackItems(previous.items, tracks.items, append),
                            hasMore = tracks.hasMore, nextCursor = tracks.nextCursor)
                    }
                    is AlbumRef -> coroutineScope {
                        // A refresh updates the collection revision used by the header. First visits can read both concurrently.
                        val pendingTracks = async { router.albumTracks(ref, page) }
                        if (page.refresh) pendingTracks.await()
                        val info = if (append) (previous.detail as? SourceItem.AlbumItem)?.album ?: router.album(ref) else router.album(ref)
                        currentCoroutineContext().ensureActive()
                        if (token != generation || !sameOwner(boundProvider, previous)) {
                            pendingTracks.cancel()
                            // The page check after this block drops the result; the tracks read is not awaited.
                            return@coroutineScope previous
                        }
                        if (!append) loadAlbumVersions(ref, boundProvider, previous, token)
                        if (!append) loadAlbumShelves(ref, boundProvider, previous, token)
                        if (!append) mutableState.value = state.value.copy(title = info.title, artworkUrl = info.artworkUrl,
                            description = info.description, detail = SourceItem.AlbumItem(info))
                        val tracks = pendingTracks.await()
                        received = tracks.items.size
                        incomingRefs = tracks.items.map { it.ref }
                        previous.copy(title = info.title, artworkUrl = info.artworkUrl, description = info.description,
                            detail = SourceItem.AlbumItem(info), items = mergeTrackItems(previous.items, tracks.items, append),
                            hasMore = tracks.hasMore, nextCursor = tracks.nextCursor)
                    }
                    is ArtistRef -> supervisorScope {
                        val pendingInfo = if (!append && artistLogoRequested && artistLogos != null) {
                            async(start = CoroutineStart.UNDISPATCHED) { router.artist(ref) }
                        } else null
                        val pendingTracks = if (pendingInfo != null) {
                            async(start = CoroutineStart.LAZY) { router.artistTracks(ref, page) }.also { tracks ->
                                loadArtistLogo(requested, ref, boundProvider, previous, token,
                                    artist = { pendingInfo.await() }, tracks = { tracks.await().items })
                            }
                        } else null
                        // A source with shelves already publishes the album view the page shows, so the
                        // relationship read would only add a request (and the versions it does not group).
                        if (!append && boundProvider !is ArtistShelvesCapability) {
                            loadInitialArtistAlbums(ref, boundProvider, previous, token)
                        }
                        if (!append && artistShelvesRequested) loadArtistShelves(ref, boundProvider, previous, token)
                        val retained = (previous.detail as? SourceItem.ArtistItem)?.artist?.takeIf { append }
                        val info = pendingInfo?.await() ?: retained ?: router.artist(ref)
                        if (!ownsActivePage()) {
                            pendingTracks?.cancel()
                            return@supervisorScope null
                        }
                        if (!append) mutableState.value = state.value.copy(title = info.name, artworkUrl = info.artworkUrl,
                            description = info.description, detail = SourceItem.ArtistItem(info))
                        val tracks = pendingTracks?.await() ?: router.artistTracks(ref, page)
                        received = tracks.items.size
                        incomingRefs = tracks.items.map { it.ref }
                        previous.copy(title = info.name, artworkUrl = info.artworkUrl, description = info.description,
                            detail = SourceItem.ArtistItem(info), items = mergeTrackItems(previous.items, tracks.items, append),
                            hasMore = tracks.hasMore, nextCursor = tracks.nextCursor)
                    } ?: return
                    is TrackRef -> {
                        val track = router.getTrack(ref) ?: throw SourceException(SourceErrorCode.NOT_FOUND)
                        received = 1
                        previous.copy(title = track.title, artworkUrl = track.artworkUrl,
                            detail = SourceItem.TrackItem(track), items = listOf(SourceItem.TrackItem(track)), hasMore = false, nextCursor = null)
                    }
                }
                is SourceContentRequest.ArtistInformation -> router.artist(requested.ref).let { info ->
                    previous.copy(title = info.name, artworkUrl = info.artworkUrl, description = info.description,
                        detail = SourceItem.ArtistItem(info), hasMore = false, nextCursor = null)
                }
                is SourceContentRequest.ArtistWorks -> {
                    val works = boundProvider as? ArtistWorksCapability
                        ?: throw SourceException(SourceErrorCode.UNSUPPORTED)
                    val worksPage = works.artistWorks(requested.ref, requested.kind, page)
                    received = worksPage.items.size
                    incomingRefs = worksPage.items.map { it.ref }
                    previous.copy(items = mergeItems(previous.items, worksPage.items, append),
                        hasMore = worksPage.hasMore, nextCursor = worksPage.nextCursor)
                }
                is SourceContentRequest.Account -> previous.copy(account = router.account(id, refresh = forceAccountRefresh))
                is SourceContentRequest.Editor -> {
                    val editor = boundProvider as? PlaylistEditCapability
                    if (SourceCapability.PLAYLIST_EDIT !in boundProvider.capabilities ||
                        PlaylistEditAction.CREATE !in editor?.playlistEditActions.orEmpty()) throw SourceException(SourceErrorCode.UNSUPPORTED)
                    previous
                }
            }
            currentCoroutineContext().ensureActive()
            if (token != generation || !sameOwner(boundProvider, previous)) return
            val progressed = if (requested is SourceContentRequest.Feed) {
                val grew = result.sections.sumOf { it.items.size + it.cards.size } >
                    previous.sections.sumOf { it.items.size + it.cards.size }
                if (result.hasMore && (result.nextCursor == null || result.nextCursor == page.cursor ||
                        result.nextCursor in seenCursors || append && !grew)) {
                    throw SourceException(SourceErrorCode.INVALID_RESPONSE)
                }
                result
            } else validateSourceContentPage(result, page, incomingRefs, received, append, seenPages, seenCursors)
            if (incomingRefs.isNotEmpty()) seenPages += incomingRefs
            result.nextCursor?.let(seenCursors::add)
            val latest = state.value
            val updated = if (requested is SourceContentRequest.Detail && requested.ref is ArtistRef) progressed.copy(
                sections = latest.sections, albumsHasMore = latest.albumsHasMore, albumsNextCursor = latest.albumsNextCursor,
                albumsNextOffset = latest.albumsNextOffset, albumsLoading = latest.albumsLoading, albumsError = latest.albumsError,
                artistLogo = latest.artistLogo, artistShelves = latest.artistShelves,
                artistShelvesLoading = latest.artistShelvesLoading, artistShelvesError = latest.artistShelvesError,
            ) else if (requested is SourceContentRequest.Detail && requested.ref is AlbumRef) progressed.copy(
                // The album's shelves load alongside this page, so the page publish must not drop them.
                albumVersions = latest.albumVersions, albumShelves = latest.albumShelves,
            ) else progressed
            val published = updated.copy(providerId = id, loading = false, error = null, cachedSnapshot = false,
                hasSnapshotContent = requested.canCacheSnapshot(), nextOffset = page.offset + received)
            mutableState.value = published
            cacheLibraryContent(requested, boundProvider, token, published)
        } catch (cancelled: CancellationException) {
            if (!ownsActivePage()) throw cancelled
            mutableState.value = state.value.copy(loading = false, refreshing = false, error = SourceErrorCode.UNAVAILABLE)
        } catch (error: Exception) {
            timber.log.Timber.tag("SourceContent").w(error, "Source content unavailable")
            val code = error.sourceCode()
            val owner = loadingProvider
            val authFailure = code == SourceErrorCode.AUTH_REQUIRED || code == SourceErrorCode.AUTH_EXPIRED
            if (owner != null && requested.canCacheSnapshot() && ownsActivePage()) {
                if (authFailure) {
                    val cacheOwner = SourceHomeCacheOwner(id, owner.instanceId, owner.version, previous.accountRevision)
                    homeCache?.invalidate(cacheOwner, requested.librarySnapshotKey())
                    if (!ownsActivePage()) return
                    mutableState.value = SourceContentState(
                        providerId = id,
                        providerVersion = owner.version,
                        accountRevision = previous.accountRevision,
                        error = code,
                    )
                    return
                }
                if (!append && code.isSnapshotTransportFailure()) {
                    val retainedError = code.takeUnless { requested is SourceContentRequest.Feed || previous.cachedSnapshot && !refresh }
                    if (retainSnapshotContent(previous.copy(account = state.value.account), retainedError) ||
                        restoreCachedPage(requested, owner, token)) return
                }
            }
            if (token == generation) mutableState.value = state.value.copy(loading = false, refreshing = false, error = code,
                account = state.value.account.takeUnless { authFailure },
                hasMore = state.value.hasMore && code != SourceErrorCode.INVALID_RESPONSE)
        }
    }

    private fun loadArtistLogo(
        requested: SourceContentRequest.Detail,
        ref: ArtistRef,
        provider: MusicProvider,
        snapshot: SourceContentState,
        token: Long,
        artist: suspend () -> SourceArtistInfo,
        tracks: suspend () -> List<Track>,
    ) {
        val resolver = artistLogos ?: return
        artistLogoJob?.cancel()
        artistLogoJob = viewModelScope.launch {
            val logo = try {
                resolver.resolve(ref, artist, tracks, nameHint = router.artistNameHint(ref))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
            if (sameOwner(provider, snapshot) && token == generation &&
                request.value == requested && displayedRequest == requested && displayedProvider === provider
            ) {
                mutableState.update { it.copy(artistLogo = logo) }
            }
        }
    }

    private fun retainSnapshotContent(previous: SourceContentState, error: SourceErrorCode? = null): Boolean {
        if (!previous.hasSnapshotContent) return false
        mutableState.value = previous.copy(loading = false, refreshing = false, cachedSnapshot = true, error = error)
        return true
    }

    private suspend fun restoreCachedPage(requested: SourceContentRequest, provider: MusicProvider, token: Long): Boolean {
        val before = state.value
        val snapshotKey = requested.librarySnapshotKey()
        val home = requested is SourceContentRequest.Feed && requested.kind == FeedKind.HOME && requested.categoryId == null
        if (!home && snapshotKey == null || snapshotKey != null && SourceCapability.ACCOUNT in provider.capabilities &&
            before.accountRevision == null) return false
        val owner = SourceHomeCacheOwner(provider.id, provider.instanceId, provider.version, before.accountRevision)
        val cached = homeCache?.readSnapshot(owner, provider, allowStale = true, snapshot = snapshotKey) {
            ensureSnapshotOwner(requested, provider, token, before)
        } ?: return false
        ensureSnapshotOwner(requested, provider, token, before)
        val current = state.value
        val restored = when (requested) {
            is SourceContentRequest.Feed -> current.copy(sections = cached.sections, categories = cached.categories)
            is SourceContentRequest.Library -> {
                val items = cached.sections.singleOrNull()?.items ?: return false
                if (items.any { it.ref.type != requested.collection.type }) return false
                current.copy(items = items)
            }
            is SourceContentRequest.Detail -> {
                val detail = cached.sections.firstOrNull()?.items?.singleOrNull() ?: return false
                val tracks = cached.sections.getOrNull(1)?.items ?: return false
                if (detail.ref != requested.ref || tracks.any { it !is SourceItem.TrackItem }) return false
                val description = when (detail) {
                    is SourceItem.PlaylistItem -> detail.playlist.description
                    is SourceItem.AlbumItem -> detail.album.description
                    else -> return false
                }
                current.copy(title = detail.title, artworkUrl = detail.artworkUrl, description = description,
                    detail = detail, items = tracks)
            }
            else -> return false
        }
        val feed = requested is SourceContentRequest.Feed
        mutableState.value = restored.copy(loading = false, refreshing = false, cachedSnapshot = true,
            hasMore = if (feed) cached.hasMore else false,
            nextCursor = if (feed) cached.nextCursor else null,
            hasSnapshotContent = true, error = null, nextOffset = restored.items.size)
        return true
    }

    private suspend fun cacheLibraryContent(requested: SourceContentRequest, provider: MusicProvider, token: Long,
        state: SourceContentState) {
        val cache = homeCache ?: return
        val key = requested.librarySnapshotKey()
        if (key == null && requested !is SourceContentRequest.Feed) return
        if (SourceCapability.ACCOUNT in provider.capabilities && state.accountRevision == null) return
        val page = if (requested is SourceContentRequest.Feed) {
            SourceFeedPage(state.sections, state.categories, state.hasMore, state.nextCursor)
        } else SourceFeedPage(listOfNotNull(
            // A shelf is read back with the item type its layout names, so an album's header shelf is an
            // album shelf; a playlist's is a playlist shelf.
            state.detail?.let { detail ->
                val layout = when (detail) {
                    is SourceItem.AlbumItem -> SourceFeedLayout.ALBUMS
                    is SourceItem.PlaylistItem -> SourceFeedLayout.PLAYLISTS
                    else -> SourceFeedLayout.GRID
                }
                SourceFeedSection("playlist", detail.title, layout, listOf(detail))
            },
            SourceFeedSection("items", "Library", SourceFeedLayout.GRID, state.items.take(1000)),
        ))
        val owner = SourceHomeCacheOwner(provider.id, provider.instanceId, provider.version, state.accountRevision)
        cache.writeSnapshot(owner, page, snapshot = key, keepLarger = state.hasMore) {
            ensureSnapshotOwner(requested, provider, token, state)
        }
    }

    private suspend fun ensureSnapshotOwner(requested: SourceContentRequest, provider: MusicProvider, token: Long,
        snapshot: SourceContentState) {
        currentCoroutineContext().ensureActive()
        if (token != generation || request.value != requested || displayedRequest != requested ||
            displayedProvider !== provider || !sameOwner(provider, snapshot)) {
            throw CancellationException("Source snapshot owner changed")
        }
    }

    /**
     * Editorial shelves are one request of their own: they never gate the header or the songs, and a
     * source that publishes none simply leaves the page with its catalogue sections.
     */
    private fun loadArtistShelves(ref: ArtistRef, provider: MusicProvider, snapshot: SourceContentState, token: Long) {
        artistShelvesJob?.cancel()
        val shelves = provider as? ArtistShelvesCapability ?: return
        mutableState.value = state.value.copy(artistShelvesLoading = true, artistShelvesError = null)
        artistShelvesJob = viewModelScope.launch {
            try {
                val page = shelves.artistShelves(ref)
                currentCoroutineContext().ensureActive()
                if (token != generation || !sameOwner(provider, snapshot)) return@launch
                mutableState.value = state.value.copy(artistShelves = page, artistShelvesLoading = false,
                    artistShelvesError = null)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (token == generation) mutableState.value = state.value.copy(artistShelvesLoading = false,
                    artistShelvesError = error.sourceCode())
            }
        }
    }

    /** The album's other editions: one shelf of its own, so a slow list never delays the track list. */
    private fun loadAlbumVersions(ref: AlbumRef, provider: MusicProvider, snapshot: SourceContentState, token: Long) {
        albumVersionsJob?.cancel()
        val versions = provider as? AlbumVersionsCapability ?: return
        albumVersionsJob = viewModelScope.launch {
            val list = try {
                versions.albumVersions(ref)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            currentCoroutineContext().ensureActive()
            if (token != generation || !sameOwner(provider, snapshot)) return@launch
            mutableState.value = state.value.copy(albumVersions = list)
        }
    }

    /** The shelves under an album: one request, never gating the track list. */
    private fun loadAlbumShelves(ref: AlbumRef, provider: MusicProvider, snapshot: SourceContentState, token: Long) {
        albumShelvesJob?.cancel()
        val shelves = provider as? AlbumShelvesCapability ?: return
        albumShelvesJob = viewModelScope.launch {
            val list = try {
                shelves.albumShelves(ref)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
            currentCoroutineContext().ensureActive()
            if (token != generation || !sameOwner(provider, snapshot)) return@launch
            mutableState.value = state.value.copy(albumShelves = list)
        }
    }

    /** Retries the shelves alone, for the retry row under a failed artist page. */
    fun reloadArtistShelves() {
        val ref = ((request.value as? SourceContentRequest.Detail)?.ref as? ArtistRef) ?: return
        val provider = provider(ref.providerId) ?: return
        loadArtistShelves(ref, provider, state.value, generation)
    }

    private suspend fun optionalArtistAlbums(ref: ArtistRef): SourcePage<SourceAlbumInfo>? = try {
        router.artistAlbums(ref, PageRequest(limit = 30))
    } catch (error: SourceException) {
        if (error.code == SourceErrorCode.UNSUPPORTED) null else throw error
    }

    /** Albums and the artist header can publish before the song request completes. */
    private fun loadInitialArtistAlbums(ref: ArtistRef, provider: MusicProvider, snapshot: SourceContentState, token: Long) {
        albumPagination?.cancel()
        mutableState.value = state.value.copy(albumsLoading = true, albumsError = null)
        albumPagination = viewModelScope.launch {
            try {
                val albums = optionalArtistAlbums(ref)
                currentCoroutineContext().ensureActive()
                if (token != generation || !sameOwner(provider, snapshot)) return@launch
                mutableState.value = state.value.copy(sections = albumSections(albums?.items.orEmpty()),
                    albumsLoading = false, albumsHasMore = albums?.hasMore == true, albumsError = null,
                    albumsNextCursor = albums?.nextCursor, albumsNextOffset = albums?.items?.size ?: 0)
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                if (token == generation) mutableState.value = state.value.copy(albumsError = error.sourceCode(), albumsHasMore = true)
            } finally {
                if (token == generation) mutableState.value = state.value.copy(albumsLoading = false)
            }
        }
    }

    fun loadMoreArtistAlbums() {
        val ref = ((request.value as? SourceContentRequest.Detail)?.ref as? ArtistRef) ?: return
        val current = state.value
        if (request.value != displayedRequest || !current.albumsHasMore || current.albumsLoading || current.loading || current.refreshing) return
        val token = generation
        val boundProvider = provider(ref.providerId) ?: return
        mutableState.value = current.copy(albumsLoading = true, albumsError = null)
        albumPagination = viewModelScope.launch {
            try {
                val page = PageRequest(current.albumsNextOffset, 30, current.albumsNextCursor)
                val albums = router.artistAlbums(ref, page)
                currentCoroutineContext().ensureActive()
                if (token != generation || !sameOwner(boundProvider, current)) return@launch
                val latest = state.value
                val merged = mergeSections(latest.sections, albumSections(albums.items))
                if (albums.hasMore && merged == latest.sections) {
                    throw SourceException(SourceErrorCode.INVALID_RESPONSE)
                }
                mutableState.value = latest.copy(sections = merged, albumsLoading = false, albumsError = null,
                    albumsHasMore = albums.hasMore, albumsNextCursor = albums.nextCursor,
                    albumsNextOffset = page.offset + albums.items.size)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (token == generation) mutableState.value = state.value.copy(albumsLoading = false, albumsError = error.sourceCode(),
                    albumsHasMore = state.value.albumsHasMore && error.sourceCode() != SourceErrorCode.INVALID_RESPONSE)
            } finally {
                if (token == generation) mutableState.value = state.value.copy(albumsLoading = false)
            }
        }
    }

    internal fun updateArtistCatalogSearch(ref: ArtistRef, albums: Boolean, query: String): Job? {
        val selection = Triple(ref, albums, query.trim())
        if (selection == artistSearchSelection) return artistSearchJob
        artistSearchSelection = selection
        artistSearchJob?.cancel()
        artistSearchPage?.takeIf { it.isActive }?.let {
            generation++
            it.cancel()
            mutableState.value = state.value.copy(loading = false, albumsLoading = false)
        }
        artistSearchPage = null
        if (selection.third.isEmpty()) {
            artistSearchJob = null
            return null
        }
        artistSearchJob = viewModelScope.launch {
            delay(ArtistCatalogSearchDebounceMillis)
            state.first { !it.loading && (!albums || !it.albumsLoading) && it.providerId == ref.providerId }
            repeat(ArtistCatalogSearchPageBudget) {
                if (artistSearchSelection != selection || (request.value as? SourceContentRequest.Detail)?.ref != ref) return@launch
                val current = state.value
                if (current.error != null) return@launch
                if (albums) {
                    if (!current.albumsHasMore || current.albumsError != null) return@launch
                    loadMoreArtistAlbums()
                } else {
                    if (!current.hasMore) return@launch
                    loadMore()
                }
                val pending = if (albums) albumPagination else pagination
                artistSearchPage = pending
                try { pending?.join() }
                finally { if (!currentCoroutineContext().isActive) pending?.cancel() }
            }
        }
        return artistSearchJob
    }

    private companion object {
        const val DEFAULT_PAGE_SIZE = 30
        const val MAX_PAGE_SIZE = 100
    }

    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    internal suspend fun feedStation(card: SourceFeedCard): com.ljyh.mei.playback.queue.ListQueue {
        val displayed = state.value
        val token = generation
        val target = card.target as? SourceFeedTarget.Station ?: throw SourceException(SourceErrorCode.UNSUPPORTED)
        if (displayed.sections.none { card in it.cards }) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        val owner = provider(displayed.providerId) ?: throw SourceException(SourceErrorCode.MISSING_PROVIDER)
        if (!sameOwner(owner, displayed)) throw CancellationException("Station owner changed")
        val stations = owner as? StationCapability ?: throw SourceException(SourceErrorCode.UNSUPPORTED)
        val playback = stations.openStation(target)
        currentCoroutineContext().ensureActive()
        if (token != generation || !sameOwner(owner, displayed)) throw CancellationException("Station owner changed")
        return com.ljyh.mei.playback.stationQueue(card, owner, displayed.accountRevision, playback)
    }

    /** A pending card remains pinned to the displayed source and account until playback commits. */
    suspend fun feedQueue(card: SourceFeedCard): Pair<List<Track>, Boolean> {
        val displayed = state.value
        val token = generation
        if (displayed.sections.none { card in it.cards }) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        val target = card.target as? SourceFeedTarget.Queue ?: throw SourceException(SourceErrorCode.UNSUPPORTED)
        val owner = (features ?: throw SourceException(SourceErrorCode.UNSUPPORTED))
            .bind(displayed.providerId, "feed-card:${displayed.providerId}")
        val expected = provider(displayed.providerId) ?: throw SourceException(SourceErrorCode.MISSING_PROVIDER)
        if (!sameOwner(expected, displayed)) throw CancellationException("Feed card owner changed")
        owner.ensureCurrent()
        val result = owner.invoke(target.feature, target.action, target.parameters)
            .takeIf { it.isJsonObject }?.asJsonObject ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        val rows = result.get("tracks")?.takeIf { it.isJsonArray }?.asJsonArray
            ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        if (rows.isEmpty()) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        val tracks = rows.map { owner.track(it.takeIf { value -> value.isJsonObject }?.asJsonObject
            ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE)) }
        val mediaType = result.get("mediaType")?.takeUnless { it.isJsonNull }?.asString ?: "music"
        if (mediaType !in setOf("music", "episode")) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        owner.ensureCurrent()
        if (token != generation || !sameOwner(expected, displayed)) throw CancellationException("Feed card owner changed")
        return tracks to (mediaType == "episode")
    }

    fun canReorder(playlist: SourcePlaylist): Boolean {
        val current = state.value
        val editor = provider(playlist.ref.providerId) as? PlaylistEditCapability
        val tracks = current.items.filterIsInstance<SourceItem.TrackItem>()
        return current.detail?.ref == playlist.ref && !current.loading && !current.cachedSnapshot && !current.hasMore && current.error == null &&
            tracks.size == current.items.size && tracks.size == playlist.trackCount && tracks.isNotEmpty() &&
            tracks.map { it.ref }.distinct().size == tracks.size &&
            PlaylistEditAction.REORDER_TRACKS in playlist.editableActions &&
            PlaylistEditAction.REORDER_TRACKS in editor?.playlistEditActions.orEmpty()
    }

    /** Explicit selections already have metadata in the visible page or a completed Select All snapshot. */
    internal suspend fun selectedDetailTracks(ref: ContentRef, ids: Set<String>): SourceDetailTracks = detailTracksMutex.withLock {
        val displayed = state.value
        val snapshot = detailTracksCache?.takeIf { it.ref == ref }?.also { ensureDetailCurrent(it) }
            ?: detailSnapshot(ref, displayed).copy(tracks = displayed.items.filterIsInstance<SourceItem.TrackItem>().map { it.track })
        val selected = snapshot.tracks.filter { TrackRefCodec.mediaId(it.ref) in ids }
        if (ids.isEmpty() || selected.map { TrackRefCodec.mediaId(it.ref) }.toSet() != ids) {
            throw SourceException(SourceErrorCode.NOT_FOUND)
        }
        ensureDetailCurrent(snapshot)
        snapshot.copy(tracks = selected)
    }

    private suspend fun detailSnapshot(ref: ContentRef, displayed: SourceContentState): SourceDetailTracks {
        val owner = registry.requireProvider(ref.providerId)
        val token = generation
        val revision = router.contentRevision.value
        val account = if (owner !is AccountRevisionCapability && SourceCapability.ACCOUNT in owner.capabilities)
            router.account(ref.providerId) else displayed.account
        return SourceDetailTracks(ref, displayed.title, emptyList(), owner, displayed.providerVersion,
            displayed.accountRevision, account, token, revision).also { ensureDetailCurrent(it) }
    }

    /** Browsing warms the same collection snapshot used by search and bulk actions. */
    private fun warmPlaylist(ref: PlaylistRef, token: Long) {
        val browsing = state.value
        playlistPreload?.cancel()
        playlistPreload = viewModelScope.launch {
            try {
                val complete = detailTracks(ref, pageSize = MAX_PAGE_SIZE)
                ensureDetailCurrent(complete)
                if (token == generation) {
                    mutableState.value = state.value.copy(items = complete.tracks.map(SourceItem::TrackItem),
                        hasMore = false, nextCursor = null, nextOffset = complete.tracks.size, error = null)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) {
                timber.log.Timber.tag("SourceContent").w(error, "Playlist cache warmup failed")
                if (token == generation) {
                    if (error.sourceCode() == SourceErrorCode.INVALID_RESPONSE) {
                        continuePlaylistBrowsing(ref, browsing, token)
                    } else mutableState.value = state.value.copy(error = error.sourceCode())
                }
            }
        }
    }

    /** Missing metadata must not discard a provider's valid browsing cursor. */
    private suspend fun continuePlaylistBrowsing(ref: PlaylistRef, browsing: SourceContentState, token: Long) {
        if (token != generation) return
        try {
            mutableState.value = state.value.copy(items = browsing.items, hasMore = browsing.hasMore,
                nextCursor = browsing.nextCursor, nextOffset = browsing.nextOffset, loading = false, error = null)
            while (token == generation && state.value.hasMore && state.value.error == null) {
                mutableState.value = state.value.copy(loading = true)
                load(SourceContentRequest.Detail(ref), ref.providerId, token, append = true, pageLimit = MAX_PAGE_SIZE)
            }
            if (token != generation || state.value.error != null) return
            val current = state.value
            val tracks = current.items.filterIsInstance<SourceItem.TrackItem>().map { it.track }
            detailTracksCache = detailSnapshot(ref, current).copy(tracks = tracks,
                editableActions = (current.detail as? SourceItem.PlaylistItem)?.playlist?.editableActions.orEmpty())
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: Exception) {
            if (token == generation) mutableState.value = state.value.copy(error = error.sourceCode())
        }
    }

    /** All callers share one complete collection load, independently of the current query. */
    internal suspend fun detailTracks(
        ref: ContentRef,
        reload: Boolean = false,
        pageSize: Int = DEFAULT_PAGE_SIZE,
        onProgress: suspend (SourceDetailTracks) -> Unit = {},
    ): SourceDetailTracks {
        if (!reload) detailTracksCache?.takeIf { it.ref == ref }?.let {
            ensureDetailCurrent(it)
            onProgress(it)
            return it
        }
        return detailTracksMutex.withLock {
            if (!reload) detailTracksCache?.takeIf { it.ref == ref }?.let {
                ensureDetailCurrent(it)
                onProgress(it)
                return@withLock it
            }
            val displayed = state.first { !it.loading }
            if (!reload) detailTracksCache?.takeIf { it.ref == ref }?.let {
                ensureDetailCurrent(it)
                onProgress(it)
                return@withLock it
            }
            val reloadDetail = reload || displayed.error != null || displayed.cachedSnapshot
            val snapshot = detailSnapshot(ref, displayed)
            val refreshedPage = if (reload && ref is PlaylistRef)
                router.playlistTracks(ref, PageRequest(limit = pageSize.coerceIn(1, MAX_PAGE_SIZE), refresh = true)) else null
            val detail = if (reloadDetail) when (ref) {
                is PlaylistRef -> SourceItem.PlaylistItem(router.playlist(ref))
                is AlbumRef -> SourceItem.AlbumItem(router.album(ref))
                is TrackRef -> SourceItem.TrackItem(router.getTrack(ref) ?: throw SourceException(SourceErrorCode.NOT_FOUND))
                else -> displayed.detail
            } else displayed.detail
            ensureDetailCurrent(snapshot)
            val total = when (detail) {
                is SourceItem.PlaylistItem -> detail.playlist.trackCount
                is SourceItem.AlbumItem -> detail.album.trackCount
                else -> null
            }?.takeIf { it > 0 }
            val initialTracks = refreshedPage?.items ?: if (reloadDetail) emptyList() else displayed.items.filterIsInstance<SourceItem.TrackItem>().map { it.track }
            val base = snapshot.copy(title = detail?.title ?: displayed.title,
                editableActions = (detail as? SourceItem.PlaylistItem)?.playlist?.editableActions.orEmpty())
            val canonicalIds = if (ref is PlaylistRef) playlistTrackIds(ref, snapshot.provider, total) else null
            ensureDetailCurrent(base)
            val canHydrateIds = canonicalIds != null && SourceCapability.TRACK in snapshot.provider.capabilities &&
                (snapshot.provider as? BatchCatalogCapability)?.supportsBatchTrackRequests == true
            val expectedCount = canonicalIds?.size ?: total
            suspend fun publishProgress(loaded: List<Track>, complete: Boolean = false, nextPage: PageRequest? = null) {
                ensureDetailCurrent(base)
                onProgress(base.copy(tracks = loaded, isComplete = complete))
                if (ref is PlaylistRef && playlistPreload?.isActive == true && generation == base.generation &&
                    loaded.size >= state.value.items.size) {
                    mutableState.value = state.value.copy(items = loaded.map(SourceItem::TrackItem),
                        hasMore = !complete, nextCursor = nextPage?.cursor, nextOffset = nextPage?.offset ?: loaded.size)
                }
            }
            if (canonicalIds != null && initialTracks.map(Track::ref) != canonicalIds.take(initialTracks.size)) {
                throw SourceException(SourceErrorCode.INVALID_RESPONSE)
            }
            publishProgress(initialTracks, nextPage = PageRequest(displayed.nextOffset, pageSize.coerceIn(1, MAX_PAGE_SIZE), displayed.nextCursor))
            val tracks = if (canHydrateIds && canonicalIds != null) {
                val loaded = initialTracks.toMutableList()
                canonicalIds.drop(initialTracks.size).chunked(pageSize.coerceIn(1, MAX_PAGE_SIZE)).chunked(3).forEach { batches ->
                    coroutineScope {
                        val pending = batches.map { refs -> async {
                            try {
                                ensureDetailCurrent(base)
                                val page = router.getTracks(refs)
                                ensureDetailCurrent(base)
                                if (page.map(Track::ref) != refs) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
                                Result.success(page)
                            } catch (cancelled: CancellationException) { throw cancelled }
                            catch (error: Exception) { Result.failure(error) }
                        } }
                        pending.forEach { request ->
                            loaded.addAll(request.await().getOrThrow())
                            publishProgress(loaded.toList())
                        }
                    }
                }
                loaded.toList()
            } else if (ref is TrackRef) listOf((detail as? SourceItem.TrackItem)?.track
                ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE)) else {
                val limit = pageSize.coerceIn(1, MAX_PAGE_SIZE)
                val loaded = initialTracks.toMutableList()
                var hasMore = refreshedPage?.hasMore ?: (reloadDetail || displayed.hasMore)
                var cursor = refreshedPage?.nextCursor ?: if (reloadDetail) null else displayed.nextCursor
                var offset = refreshedPage?.items?.size ?: if (reloadDetail) 0 else displayed.nextOffset
                val seenCursors = mutableSetOf<String>()
                while (hasMore) {
                    ensureDetailCurrent(base)
                    val page = when (ref) {
                        is AlbumRef -> router.albumTracks(ref, PageRequest(offset, limit, cursor))
                        is ArtistRef -> router.artistTracks(ref, PageRequest(offset, limit, cursor))
                        is PlaylistRef -> router.playlistTracks(ref, PageRequest(offset, limit, cursor))
                        else -> throw SourceException(SourceErrorCode.UNSUPPORTED)
                    }
                    if (page.hasMore && (page.items.isEmpty() || page.nextCursor != null && !seenCursors.add(page.nextCursor))) {
                        throw SourceException(SourceErrorCode.INVALID_RESPONSE)
                    }
                    loaded.addAll(page.items)
                    offset += page.items.size
                    cursor = page.nextCursor
                    hasMore = page.hasMore && page.items.isNotEmpty() &&
                        (cursor != null || total == null || loaded.size < total)
                    publishProgress(loaded.toList(), !hasMore, PageRequest(offset, limit, cursor))
                }
                loaded.toList()
            }
            ensureDetailCurrent(base)
            if (expectedCount != null && tracks.size != expectedCount ||
                canonicalIds != null && tracks.map(Track::ref) != canonicalIds) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
            base.copy(tracks = tracks).also {
                detailTracksCache = it
                onProgress(it)
            }
        }
    }

    private suspend fun playlistTrackIds(ref: PlaylistRef, owner: MusicProvider, total: Int?): List<TrackRef>? {
        val index = owner as? CatalogIndexCapability ?: return null
        return try {
            index.completeTrackIds(ref.playlistId)?.takeIf { it.playlistId == ref.playlistId }?.ids?.takeIf { ids ->
                (total == null || ids.size == total) && ids.all { it.providerId == ref.providerId }
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (error: SourceException) {
            if (error.code != SourceErrorCode.UNSUPPORTED) throw error
            null
        }
    }

    internal suspend fun ensureDetailCurrent(snapshot: SourceDetailTracks, includeContent: Boolean = true) {
        currentCoroutineContext().ensureActive()
        val revision = (snapshot.provider as? AccountRevisionCapability)?.accountRevision?.first()
        val account = if (snapshot.provider !is AccountRevisionCapability && SourceCapability.ACCOUNT in snapshot.provider.capabilities)
            router.account(snapshot.ref.providerId) else snapshot.account
        if (request.value != SourceContentRequest.Detail(snapshot.ref) || state.value.detail?.ref != snapshot.ref ||
            displayedProvider !== snapshot.provider || registry.provider(snapshot.ref.providerId) !== snapshot.provider || snapshot.provider.status != SourceStatus.READY ||
            snapshot.provider.version != snapshot.providerVersion || revision != snapshot.accountRevision ||
            account?.ref != snapshot.account?.ref || account?.sessionRevision != snapshot.account?.sessionRevision ||
            includeContent && (generation != snapshot.generation || router.contentRevision.value != snapshot.contentRevision)) {
            throw CancellationException("Detail source changed")
        }
    }

    internal suspend fun saveTrackOrder(snapshot: SourceDetailTracks, orderedRefs: List<TrackRef>): Boolean {
        ensureDetailCurrent(snapshot)
        val ref = snapshot.ref as? PlaylistRef ?: throw SourceException(SourceErrorCode.UNSUPPORTED)
        val original = snapshot.tracks.map { it.ref }
        if (orderedRefs.size != original.size || orderedRefs.toSet().size != orderedRefs.size || orderedRefs.toSet() != original.toSet()) {
            throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        }
        if (orderedRefs == original) return true
        val latest = detailTracks(ref, reload = true)
        if (latest.tracks.map { it.ref } != original) return false
        if (PlaylistEditAction.REORDER_TRACKS !in latest.editableActions) throw SourceException(SourceErrorCode.UNSUPPORTED)
        ensureDetailCurrent(snapshot)
        try {
            router.reorderTracks(ref, orderedRefs, snapshot.accountRevision, snapshot.provider,
                expectedContentRevision = snapshot.contentRevision)
        } catch (error: SourceException) {
            if (error.code == SourceErrorCode.CANCELLED && router.contentRevision.value != snapshot.contentRevision) return false
            throw error
        }
        ensureDetailCurrent(snapshot, includeContent = false)
        return true
    }

    internal val trackFavorites get() = router.trackFavorites

    fun setLiked(track: TrackRef, liked: Boolean, expectedProvider: MusicProvider? = null, expectedAccountRevision: String? = null) =
        mutate(track.providerId, expectedProvider = expectedProvider, expectedAccountRevision = expectedAccountRevision, refreshPage = false) { owner, revision ->
            router.setLiked(track, liked, revision, owner, optimistic = true)
        }
    fun setSaved(ref: ContentRef, saved: Boolean) = mutate(ref.providerId, refreshPage = false) { owner, revision -> router.setSaved(ref, saved, revision, owner) }
    suspend fun liked(
        ref: TrackRef,
        expectedProvider: MusicProvider? = null,
        expectedAccountRevision: String? = null,
    ): Boolean = router.liked(ref, expectedAccountRevision, expectedProvider)
    suspend fun saved(ref: ContentRef): Boolean = router.saved(ref)
    fun createPlaylist(title: String, description: String? = null, privacy: Boolean = false, type: String = "NORMAL",
        expectedProvider: MusicProvider? = null, expectedAccountRevision: String? = null,
        onCreated: (SourcePlaylist) -> Unit = {}) {
        val id = state.value.providerId
        mutate(id, onCreated, expectedProvider, expectedAccountRevision) { owner, revision ->
            router.createPlaylist(id, title, description, privacy, type, revision, owner)
        }
    }
    fun updatePlaylist(ref: PlaylistRef, title: String, description: String?, onUpdated: () -> Unit = {}) =
        editCurrentPlaylist(ref, PlaylistEditAction.UPDATE, onUpdated) { owner, revision ->
            router.updatePlaylist(ref, title, description, revision, owner)
        }
    fun deletePlaylist(ref: PlaylistRef, onDeleted: () -> Unit) =
        editCurrentPlaylist(ref, PlaylistEditAction.DELETE, onDeleted) { owner, revision ->
            router.deletePlaylist(ref, revision, owner)
        }
    private fun editCurrentPlaylist(ref: PlaylistRef, action: PlaylistEditAction, onSuccess: () -> Unit,
        edit: suspend (MusicProvider, String?) -> Unit) {
        val displayed = state.value
        val owner = displayedProvider ?: return
        if (request.value != SourceContentRequest.Detail(ref) || action !in displayed.playlistEditActions(ref, owner)) return
        mutate(ref.providerId, { _: Unit -> onSuccess() }, owner, displayed.accountRevision, action = edit)
    }
    internal fun addTrackToPlaylist(ref: PlaylistRef, track: TrackRef, onAdded: () -> Unit) {
        val requested = request.value as? SourceContentRequest.Library ?: return
        val provider = displayedProvider ?: return
        val current = state.value
        if (!requested.includeLikedPlaylist || requested != displayedRequest ||
            track.providerId != ref.providerId || provider.id != ref.providerId) return
        val likedPlaylist = current.likedPlaylist?.ref == ref
        if (!likedPlaylist && current.items.none { item ->
                item is SourceItem.PlaylistItem && item.ref == ref && PlaylistEditAction.ADD_TRACKS in item.playlist.editableActions
            }) return
        mutate(ref.providerId, { _: Unit -> onAdded() }, provider, current.accountRevision) { owner, revision ->
            if (likedPlaylist) router.setLiked(track, true, revision, owner)
            else router.addTracks(ref, listOf(track), revision, owner)
        }
    }
    fun removeTrack(ref: PlaylistRef, track: TrackRef) {
        val playlist = (state.value.detail as? SourceItem.PlaylistItem)?.playlist
        if (playlist == null || playlist.ref != ref || PlaylistEditAction.REMOVE_TRACKS !in playlist.editableActions) {
            mutableMessage.value = SourceErrorCode.UNSUPPORTED
            return
        }
        mutate(ref.providerId) { owner, revision -> router.removeTracks(ref, listOf(track), revision, owner) }
    }
    fun reorderTracks(ref: PlaylistRef, tracks: List<TrackRef>, onReordered: () -> Unit = {}) {
        val playlist = (state.value.detail as? SourceItem.PlaylistItem)?.playlist
        val original = state.value.items.map { it.ref }
        if (playlist == null || playlist.ref != ref || !canReorder(playlist) ||
            tracks.size != original.size || tracks.toSet().size != tracks.size || tracks.toSet() != original.toSet()) {
            mutableMessage.value = SourceErrorCode.UNSUPPORTED
            return
        }
        mutate(ref.providerId, { _: Unit -> onReordered() }) { owner, revision -> router.reorderTracks(ref, tracks, revision, owner) }
    }
    fun login(providerId: String, action: String) {
        if (mutableBusy.value) return
        val requested = request.value
        val owner = registry.provider(providerId) ?: run { mutableMessage.value = SourceErrorCode.MISSING_PROVIDER; return }
        mutableBusy.value = true
        viewModelScope.launch {
            try {
                if (registry.provider(providerId) !== owner) throw CancellationException("Source changed before login")
                val bound = (features ?: throw SourceException(SourceErrorCode.UNSUPPORTED))
                    .bind(providerId, "source-login:${java.util.UUID.randomUUID()}")
                if (registry.provider(providerId) !== owner) throw CancellationException("Source changed while opening login")
                bound.login(action)
                if (request.value == requested && registry.provider(providerId) === owner) refresh()
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (request.value == requested && registry.provider(providerId) === owner) mutableMessage.value = error.sourceCode()
            } finally { mutableBusy.value = false }
        }
    }

    fun signOut(providerId: String) = mutate(providerId) { owner, revision ->
        if ("logout" in (owner as? SourceFeatureCapability)?.features?.get("login").orEmpty()) {
            val version = owner.version
            val bound = (features ?: throw SourceException(SourceErrorCode.UNSUPPORTED))
                .bind(providerId, "source-logout:${java.util.UUID.randomUUID()}")
            if (registry.provider(providerId) !== owner || owner.version != version ||
                (owner as? AccountRevisionCapability)?.accountRevision?.first() != revision) {
                throw CancellationException("Source changed while opening logout")
            }
            bound.logout()
        } else {
            }
    }

    private fun <T> mutate(id: String, onSuccess: (T) -> Unit = {}, expectedProvider: MusicProvider? = null,
        expectedAccountRevision: String? = null, refreshPage: Boolean = true, action: suspend (MusicProvider, String?) -> T) {
        if (mutableBusy.value) return
        val requested = request.value
        val provider = provider(id) ?: run { mutableMessage.value = SourceErrorCode.MISSING_PROVIDER; return }
        if (expectedProvider != null && provider !== expectedProvider) return
        val version = provider.version
        val displayed = state.value
        if (expectedProvider == null && displayed.providerId == id && displayed.providerVersion != version) return
        val loadedRevision = if (expectedProvider != null) expectedAccountRevision else if (displayed.providerId == id)
            displayed.accountRevision else ((provider as? AccountRevisionCapability)?.accountRevision as? kotlinx.coroutines.flow.StateFlow<String?>)?.value
        val pageProvider = state.value.providerId
        val contentRevision = router.contentRevision.value
        val registryRevision = registry.revision.value
        mutableBusy.value = true
        viewModelScope.launch {
            val revisionCapability = provider as? AccountRevisionCapability
            try {
                val revision = revisionCapability?.accountRevision?.first()
                if (revision != loadedRevision || request.value != requested ||
                    registry.provider(id) !== provider || provider.version != version) throw CancellationException("Source changed before editing")
                val result = action(provider, loadedRevision)
                currentCoroutineContext().ensureActive()
                if (request.value == requested && state.value.providerId == pageProvider && registry.provider(id) === provider &&
                    provider.version == version && (revisionCapability == null || revisionCapability.accountRevision.first() == revision)) {
                    onSuccess(result)
                    if (refreshPage && router.contentRevision.value == contentRevision && registry.revision.value == registryRevision) refresh()
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                val sameAccount = revisionCapability == null || revisionCapability.accountRevision.first() == loadedRevision
                if (request.value == requested && state.value.providerId == pageProvider && registry.provider(id) === provider &&
                    provider.version == version && sameAccount &&
                    (expectedProvider != null || loadedRevision == null || state.value.accountRevision == loadedRevision)) {
                    mutableMessage.value = error.sourceCode()
                }
            } finally { mutableBusy.value = false }
        }
    }

    private suspend fun sameOwner(provider: MusicProvider, snapshot: SourceContentState): Boolean =
        registry.provider(snapshot.providerId) === provider && provider.version == snapshot.providerVersion &&
            ((provider as? AccountRevisionCapability)?.accountRevision?.first() == snapshot.accountRevision)

    private data class PageSelection(val request: SourceContentRequest?, val providerId: String, val registryRevision: Long,
        val contentRevision: Long, val refresh: Long)
}

internal fun Throwable.sourceCode(): SourceErrorCode = (this as? SourceException)?.code ?: SourceErrorCode.NETWORK

/** Repeated recordings remain valid when a cursor or a finite declared total advances the page. */
internal fun validateSourceContentPage(
    result: SourceContentState,
    requested: PageRequest,
    incomingRefs: List<ContentRef>,
    received: Int,
    append: Boolean,
    seenPages: Set<List<ContentRef>>,
    seenCursors: Set<String>,
): SourceContentState {
    if (!result.hasMore) return result
    val total = when (val detail = result.detail) {
        is SourceItem.PlaylistItem -> detail.playlist.trackCount
        is SourceItem.AlbumItem -> detail.album.trackCount
        else -> null
    }?.takeIf { it > 0 }
    val repeatedOffsetPage = append && result.nextCursor == null && total == null && incomingRefs in seenPages
    val repeatedCursor = result.nextCursor != null &&
        (result.nextCursor == requested.cursor || result.nextCursor in seenCursors)
    if (received == 0 || incomingRefs.isEmpty() || repeatedOffsetPage || repeatedCursor) {
        throw SourceException(SourceErrorCode.INVALID_RESPONSE)
    }
    return if (total != null && result.items.size >= total) result.copy(hasMore = false) else result
}

private fun SourceContentRequest?.providerId(preferred: String): String = when (this) {
    is SourceContentRequest.Feed -> providerId ?: preferred
    is SourceContentRequest.Detail -> ref.providerId
    is SourceContentRequest.ArtistInformation -> ref.providerId
    is SourceContentRequest.ArtistWorks -> ref.providerId
    is SourceContentRequest.Account -> providerId
    is SourceContentRequest.Library -> providerId ?: preferred
    is SourceContentRequest.Editor -> providerId
    else -> preferred
}

private fun SourceContentRequest.librarySnapshotKey(): String? = when (this) {
    // Home keeps the unkeyed record its artwork lookup reads; every other feed has its own.
    is SourceContentRequest.Feed ->
        if (kind == FeedKind.HOME && categoryId == null) null
        else SourceHomeFeedCache.FEED_SNAPSHOT_PREFIX + "${kind.name}:${categoryId.orEmpty()}"
    is SourceContentRequest.Library -> collection.operation
    is SourceContentRequest.Detail -> when (val ref = ref) {
        is PlaylistRef -> "playlist:${ref.playlistId}"
        is AlbumRef -> "album:${ref.albumId}"
        else -> null
    }
    else -> null
}

private fun SourceContentRequest.canCacheSnapshot(): Boolean =
    this is SourceContentRequest.Feed || librarySnapshotKey() != null

private fun SourceErrorCode.isSnapshotTransportFailure(): Boolean =
    this == SourceErrorCode.NETWORK || this == SourceErrorCode.TIMEOUT || this == SourceErrorCode.UNAVAILABLE

private fun albumSections(albums: List<SourceAlbumInfo>): List<SourceFeedSection> =
    if (albums.isEmpty()) emptyList() else listOf(SourceFeedSection("artist-albums", "专辑", SourceFeedLayout.ALBUMS,
        albums.distinctBy { it.ref }.map { SourceItem.AlbumItem(it) }))
private fun mergeTrackItems(previous: List<SourceItem>, incoming: List<Track>, append: Boolean): List<SourceItem> =
    (if (append) previous else emptyList()) + incoming.map { SourceItem.TrackItem(it) }
private fun mergeItems(previous: List<SourceItem>, incoming: List<SourceItem>, append: Boolean): List<SourceItem> =
    ((if (append) previous else emptyList()) + incoming).distinctBy { it.ref }
private fun mergeSections(previous: List<SourceFeedSection>, incoming: List<SourceFeedSection>): List<SourceFeedSection> {
    val merged = previous.toMutableList()
    incoming.forEach { section ->
        val index = merged.indexOfFirst { it.id == section.id }
        if (index < 0) merged += section
        else merged[index] = section.copy(items = (merged[index].items + section.items).distinctBy { it.ref },
            cards = (merged[index].cards + section.cards).distinctBy { it.id })
    }
    return merged
}
