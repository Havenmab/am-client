package com.ljyh.mei.source.apple

import com.ljyh.mei.source.api.AccountCapability
import com.ljyh.mei.source.api.AccountRevisionCapability
import com.ljyh.mei.source.api.AlbumCapability
import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.AlbumShelvesCapability
import com.ljyh.mei.source.api.AlbumVersionsCapability
import com.ljyh.mei.source.api.SourceAlbumShelf
import com.ljyh.mei.source.api.ArtistCapability
import com.ljyh.mei.source.api.ArtistRef
import com.ljyh.mei.source.api.ArtistShelfKind
import com.ljyh.mei.source.api.ArtistShelvesCapability
import com.ljyh.mei.source.api.ArtistWorksCapability
import com.ljyh.mei.source.api.AudioResource
import com.ljyh.mei.source.api.BatchCatalogCapability
import com.ljyh.mei.source.api.BatchLikeCapability
import com.ljyh.mei.source.api.CatalogCapability
import com.ljyh.mei.source.api.CollectionCapability
import com.ljyh.mei.source.api.ContentRef
import com.ljyh.mei.source.api.ContentType
import com.ljyh.mei.source.api.FeedCapability
import com.ljyh.mei.source.api.FeedKind
import com.ljyh.mei.source.api.LibraryCapability
import com.ljyh.mei.source.api.LibraryCollection
import com.ljyh.mei.source.api.LikeCapability
import com.ljyh.mei.source.api.MusicProvider
import com.ljyh.mei.source.api.PageRequest
import com.ljyh.mei.source.api.PlaybackCacheCapability
import com.ljyh.mei.source.api.PlaybackCapability
import com.ljyh.mei.source.api.PlaylistCapability
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.PreparedPlaybackCapability
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.QualityCapability
import com.ljyh.mei.source.api.ResourceValidationCapability
import com.ljyh.mei.source.api.SourceAccount
import com.ljyh.mei.source.api.SourceAlbumInfo
import com.ljyh.mei.source.api.SourceArtistInfo
import com.ljyh.mei.source.api.SourceArtistShelf
import com.ljyh.mei.source.api.SourceCapability
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceFeedPage
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.SourcePage
import com.ljyh.mei.source.api.SourcePlaylist
import com.ljyh.mei.source.api.SourceStatus
import com.ljyh.mei.source.api.StationCapability
import com.ljyh.mei.source.api.StationPlayback
import com.ljyh.mei.source.api.QueueAutoplayCapability
import com.ljyh.mei.source.api.QueueAutoplayResult
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.TypedSearchCapability
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Host-side adapter for the Apple Music seam: it declares host capabilities, maps seam failures onto
 * host error codes, and keeps playback resolution inside the in-memory ready table.
 *
 * Public because DI and the settings screens bind it across packages, and deliberately free of
 * Android APIs so the host logic stays testable in plain JVM tests.
 */
@Singleton
class AppleMusicProvider @Inject constructor(private val backend: AppleMusicBackend) :
    MusicProvider, TypedSearchCapability, CatalogCapability, BatchCatalogCapability, AlbumCapability,
    ArtistCapability, ArtistShelvesCapability, ArtistWorksCapability, AlbumVersionsCapability,
    AlbumShelvesCapability,
    PlaylistCapability, FeedCapability, StationCapability, QueueAutoplayCapability,
    LibraryCapability, AccountCapability,
    LikeCapability, BatchLikeCapability, CollectionCapability, QualityCapability, PlaybackCapability,
    ResourceValidationCapability, AccountRevisionCapability, PreparedPlaybackCapability,
    PlaybackCacheCapability {

    override val id = ProviderIds.APPLE_MUSIC
    override val displayName = DISPLAY_NAME
    override val isBuiltIn = false
    override val capabilities = setOf(
        SourceCapability.SEARCH, SourceCapability.TRACK, SourceCapability.ALBUM, SourceCapability.ARTIST,
        SourceCapability.PLAYLIST, SourceCapability.FEED, SourceCapability.LIBRARY, SourceCapability.ACCOUNT,
        SourceCapability.PLAYBACK, SourceCapability.LIKE,
    )

    /** The registry resolves by status, so a signed-out source must advertise a configuration gap. */
    override val status: SourceStatus
        get() = when (backend.session.current) {
            is AppleMusicSessionState.SignedIn -> SourceStatus.READY
            is AppleMusicSessionState.SignedOut -> SourceStatus.NEEDS_CONFIGURATION
        }

    override val searchTypes: Set<ContentType> = setOf(
        ContentType.TRACK, ContentType.ALBUM, ContentType.ARTIST, ContentType.PLAYLIST,
    )
    override val feedKinds: Set<FeedKind> = setOf(FeedKind.HOME, FeedKind.DISCOVER, FeedKind.RADIO)
    override val collections: Set<LibraryCollection> = setOf(
        LibraryCollection.LIKED_TRACKS, LibraryCollection.SAVED_ALBUMS, LibraryCollection.SAVED_PLAYLISTS,
        LibraryCollection.CREATED_PLAYLISTS, LibraryCollection.FOLLOWED_ARTISTS,
    )
    override val collectionTypes: Set<ContentType> = setOf(ContentType.ALBUM, ContentType.PLAYLIST)

    /** No verified saved-state read yet, so claiming one would make the UI guess. */
    override val canReadCollections = false

    override val accountRevision: Flow<String?> = backend.session.state.map { state ->
        (state as? AppleMusicSessionState.SignedIn)?.revision
    }

    private val sessionLock = Any()
    private var lastSession: AppleMusicSessionState? = null
    private val ready = ConcurrentHashMap<TrackRef, ConcurrentHashMap<String, AudioResource>>()

    /** Tracks whose preparation is in flight, so [resolve] knows whether waiting can pay off. */
    private val preparing: MutableSet<TrackRef> = ConcurrentHashMap.newKeySet()
    private val preparationGates = HashMap<PreparationKey, PreparationGate>()
    private val preparationGatesLock = Any()

    // Catalog.

    override suspend fun search(query: String, type: ContentType, page: PageRequest): SourcePage<SourceItem> =
        online { backend.search(query, type, page) }

    /** Alternate-recording matching reads track pages without declaring a typed search. */
    override suspend fun search(query: String, page: PageRequest): SourcePage<Track> = online {
        val result = backend.search(query, ContentType.TRACK, page)
        val tracks = result.items.map { item ->
            (item as? SourceItem.TrackItem)?.track ?: invalidResponse()
        }
        SourcePage(tracks, result.hasMore, result.nextCursor)
    }

    override suspend fun getTrack(ref: TrackRef): Track? = online { backend.track(ref) }

    override suspend fun getTracks(refs: List<TrackRef>): List<Track> = online { backend.tracks(refs) }

    override suspend fun album(ref: AlbumRef): SourceAlbumInfo = online { backend.album(ref) }

    override suspend fun albumTracks(ref: AlbumRef, page: PageRequest): SourcePage<Track> =
        online { backend.albumTracks(ref, page) }

    override suspend fun albumShelves(ref: AlbumRef): List<SourceAlbumShelf> =
        online { backend.albumShelves(ref) }

    override suspend fun albumVersions(ref: AlbumRef): List<SourceAlbumInfo> =
        online { backend.albumVersions(ref) }

    override suspend fun artist(ref: ArtistRef): SourceArtistInfo = online { backend.artist(ref) }

    override suspend fun artistTracks(ref: ArtistRef, page: PageRequest): SourcePage<Track> =
        online { backend.artistTracks(ref, page) }

    override suspend fun artistAlbums(ref: ArtistRef, page: PageRequest): SourcePage<SourceAlbumInfo> =
        online { backend.artistAlbums(ref, page) }

    override suspend fun artistShelves(ref: ArtistRef): List<SourceArtistShelf> =
        online { backend.artistShelves(ref) }

    override suspend fun artistWorks(ref: ArtistRef, kind: ArtistShelfKind, page: PageRequest):
        SourcePage<SourceItem> = online { backend.artistWorks(ref, kind, page) }

    override suspend fun playlist(ref: PlaylistRef): SourcePlaylist = online { backend.playlist(ref) }

    override suspend fun playlistTracks(ref: PlaylistRef, page: PageRequest): SourcePage<Track> =
        online { backend.playlistTracks(ref, page) }

    override suspend fun openStation(target: SourceFeedTarget.Station): StationPlayback =
        online { backend.openStation(target) }

    override suspend fun nextStationTracks(stationId: String): List<Track> =
        online { backend.nextStationTracks(stationId) }

    override suspend fun startQueueAutoplay(seed: List<TrackRef>): QueueAutoplayResult = online {
        backend.startQueueAutoplay(seed.map { backend.playableRef(it) })
    }

    override suspend fun nextQueueAutoplayTracks(stationId: String): List<Track> = online {
        backend.nextQueueAutoplayTracks(stationId)
    }

    override suspend fun getFeed(kind: FeedKind, categoryId: String?, page: PageRequest): SourceFeedPage =
        online { backend.feed(kind, categoryId, page) }

    // Library, account and interactions.

    override suspend fun library(collection: LibraryCollection, page: PageRequest): SourcePage<SourceItem> =
        online { backend.library(collection, page) }

    override suspend fun account(): SourceAccount? = online { backend.account() }

    override suspend fun liked(ref: TrackRef): Boolean =
        online { backend.liked(listOf(ref))[ref] ?: invalidResponse() }

    override suspend fun liked(refs: List<TrackRef>): Map<TrackRef, Boolean> = online { backend.liked(refs) }

    override suspend fun setLiked(ref: TrackRef, liked: Boolean) {
        online { backend.setLiked(ref, liked) }
    }

    /** [canReadCollections] is false, so the router refuses reads before reaching this method. */
    override suspend fun saved(ref: ContentRef): Boolean = unsupported()

    override suspend fun setSaved(ref: ContentRef, saved: Boolean) {
        online { backend.setSaved(ref, saved) }
    }

    // Playback.

    override suspend fun availableQualities(ref: TrackRef): List<String> =
        online { backend.availableQualities(ref) }

    /** After a decoder rejection the cached bytes must go: replaying them fails at the same sample. */
    override suspend fun discardCachedPlayback(ref: TrackRef) {
        syncSession()
        requireOwnRef(ref)
        backend.discardCachedPlayback(backend.playableRef(ref))
    }

    /**
     * The playback start path must not touch the network or the disk, so this only reads resources
     * that [preparePlayback] already published (CODE_STYLE §7).
     */
    override suspend fun resolve(ref: TrackRef, requestedQuality: String): AudioResource {
        syncSession()
        requireOwnRef(ref)
        // Only what was prepared for this request answers. A resource prepared for another request is
        // another rendition: handing it over here would play bytes nobody asked for.
        readyExact(ref, requestedQuality)?.let { return it }
        // Preparation starts as the data source asks for the track, so the resource can land moments after
        // this call. Failing immediately would make the host skip the track ("unavailable"), and the skip
        // would race the next preparation into another skip, so wait here instead — nothing is downloaded
        // on this path, and the resolver's attempt timeout still bounds it (§7.1).
        var waited = 0L
        while (waited < PREPARE_WAIT_MS) {
            delay(PREPARE_POLL_MS)
            waited += PREPARE_POLL_MS
            readyExact(ref, requestedQuality)?.let { return it }
            // Nothing is being prepared any more: waiting cannot make a resource appear. While one is
            // still running, the caller's own timeout decides, and a timeout is retried rather than
            // taken as proof that the track has no source.
            if (ref !in preparing) break
        }
        // Nothing was prepared for this request and nothing is preparing it: a request that changed (a
        // rendition stepped down) or a track outside the prepared window has no preparation of its own,
        // so it is made here rather than reported as unavailable.
        return preparePlayback(ref, requestedQuality) {}
    }

    override suspend fun preparePlayback(
        ref: TrackRef,
        quality: String,
        onProgress: (Float) -> Unit,
    ): AudioResource {
        syncSession()
        requireOwnRef(ref)
        requireSignedIn()
        readyExact(ref, quality)?.let { return it }
        val key = PreparationKey(ref, quality)
        val gate = enterPreparation(key)
        preparing.add(ref)
        try {
            return gate.mutex.withLock {
                readyExact(ref, quality)?.let { return@withLock it }
                // Playback is keyed on the catalog id, while the ready table stays keyed on the ref the
                // host asked for, so a library song resolves to its twin without changing its identity.
                val resource = call { backend.prepare(backend.playableRef(ref), quality, onProgress) }
                // A logout while preparing must not publish a file the account may no longer own.
                requireSignedIn()
                ready.computeIfAbsent(ref) { ConcurrentHashMap<String, AudioResource>() }[quality] = resource
                resource
            }
        } finally {
            leavePreparation(key, gate)
            preparing.remove(ref)
        }
    }

    override fun discardPrepared(ref: TrackRef) {
        ready.remove(ref)
    }

    override fun acceptsResource(resource: AudioResource): Boolean {
        syncSession()
        // The provider is not built in, so the resolver only passes on what was prepared here (§7.2).
        val prepared = ready.values.any { byQuality -> byQuality.values.any { it.uri == resource.uri } }
        return prepared && backend.accepts(resource)
    }

    private fun readyExact(ref: TrackRef, quality: String): AudioResource? = ready[ref]?.get(quality)

    /** The lock only guards map bookkeeping, so a cancelled preparation can still release its gate. */
    private fun enterPreparation(key: PreparationKey): PreparationGate = synchronized(preparationGatesLock) {
        val gate = preparationGates.getOrPut(key) { PreparationGate() }
        gate.users++
        gate
    }

    /** Gates are reference counted so a long running preparation never leaks one entry per track. */
    private fun leavePreparation(key: PreparationKey, gate: PreparationGate) {
        synchronized(preparationGatesLock) {
            gate.users--
            if (gate.users == 0) preparationGates.remove(key)
        }
    }

    // Session and failure mapping.

    /**
     * Prepared files belong to the account that produced them. The provider owns no scope to collect
     * [AppleMusicSession.state] in, so every entry point reconciles once: the first call after a
     * logout or an account replacement empties the ready table.
     */
    private fun syncSession() {
        val current = backend.session.current
        synchronized(sessionLock) {
            if (current != lastSession) {
                ready.clear()
                lastSession = current
            }
        }
    }

    private fun requireSignedIn() {
        if (backend.session.current !is AppleMusicSessionState.SignedIn) {
            throw SourceException(SourceErrorCode.AUTH_REQUIRED, "Apple Music session is not signed in")
        }
    }

    private fun requireOwnRef(ref: TrackRef) {
        if (ref.providerId != id) throw SourceException(SourceErrorCode.NOT_FOUND)
    }

    private suspend fun <T> online(block: suspend () -> T): T {
        requireSignedIn()
        return call(block)
    }

    /**
     * Seam failures stay typed and cancellation keeps propagating. Anything else is a seam bug: the
     * contract promises host models, so a non-IO runtime failure means it produced a value the host
     * cannot use; INVALID_RESPONSE lets the UI degrade instead of reporting a fake network outage.
     */
    private suspend fun <T> call(block: suspend () -> T): T =
        try {
            block()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SourceException) {
            throw error
        } catch (_: IOException) {
            throw SourceException(SourceErrorCode.NETWORK)
        } catch (_: Exception) {
            throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        }

    private fun unsupported(): Nothing = throw SourceException(SourceErrorCode.UNSUPPORTED)

    private fun invalidResponse(): Nothing = throw SourceException(SourceErrorCode.INVALID_RESPONSE)

    private data class PreparationKey(val ref: TrackRef, val quality: String)

    private class PreparationGate {
        val mutex = Mutex()
        var users = 0
    }

    companion object {
        /** The brand name is not translated, so no Context or string resource is needed here. */
        const val DISPLAY_NAME = "Apple Music"

        /** How long a resolve may wait for a preparation that is already running. */
        const val PREPARE_WAIT_MS = 15_000L
        const val PREPARE_POLL_MS = 100L
    }
}
