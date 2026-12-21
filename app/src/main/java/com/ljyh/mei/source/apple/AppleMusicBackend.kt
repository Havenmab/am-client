package com.ljyh.mei.source.apple

import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.ArtistRef
import com.ljyh.mei.source.api.ArtistShelfKind
import com.ljyh.mei.source.api.AudioResource
import com.ljyh.mei.source.api.ContentRef
import com.ljyh.mei.source.api.ContentType
import com.ljyh.mei.source.api.FeedKind
import com.ljyh.mei.source.api.LibraryCollection
import com.ljyh.mei.source.api.PageRequest
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.SourceAccount
import com.ljyh.mei.source.api.SourceAlbumInfo
import com.ljyh.mei.source.api.SourceAlbumShelf
import com.ljyh.mei.source.api.SourceArtistInfo
import com.ljyh.mei.source.api.SourceArtistShelf
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceFeedPage
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.SourcePage
import com.ljyh.mei.source.api.SourcePlaylist
import com.ljyh.mei.source.api.StationPlayback
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.QueueAutoplayResult

/**
 * The Apple Music seam: the host provider above it stays source-neutral, the implementation below it
 * owns login, catalog requests, library mirroring and audio preparation (integration doc §5.1).
 *
 * Every method hands back host models instead of remote payloads and reports failure with
 * [SourceException], so the host maps error codes to its own copy and never parses private shapes.
 */
interface AppleMusicBackend {
    val session: AppleMusicSession

    // Catalog.
    suspend fun search(query: String, type: ContentType, page: PageRequest): SourcePage<SourceItem>

    suspend fun track(ref: TrackRef): Track?
    suspend fun tracks(refs: List<TrackRef>): List<Track>
    suspend fun album(ref: AlbumRef): SourceAlbumInfo
    suspend fun albumTracks(ref: AlbumRef, page: PageRequest): SourcePage<Track>
    suspend fun artist(ref: ArtistRef): SourceArtistInfo
    suspend fun artistTracks(ref: ArtistRef, page: PageRequest): SourcePage<Track>
    suspend fun artistAlbums(ref: ArtistRef, page: PageRequest): SourcePage<SourceAlbumInfo>

    /** The artist page's editorial shelves; a backend without them keeps this default. */
    suspend fun artistShelves(ref: ArtistRef): List<SourceArtistShelf> =
        throw SourceException(SourceErrorCode.UNSUPPORTED, "Artist shelves are not available")

    /** The shelves under an album; a backend without them answers an empty list. */
    suspend fun albumShelves(ref: AlbumRef): List<SourceAlbumShelf> = emptyList()

    /** The album's other editions; an album with none answers an empty list. */
    suspend fun albumVersions(ref: AlbumRef): List<SourceAlbumInfo> = emptyList()

    /** One shelf's full list, paged. Same default as [artistShelves]. */
    suspend fun artistWorks(ref: ArtistRef, kind: ArtistShelfKind, page: PageRequest): SourcePage<SourceItem> =
        throw SourceException(SourceErrorCode.UNSUPPORTED, "Artist works are not available")
    suspend fun playlist(ref: PlaylistRef): SourcePlaylist
    suspend fun playlistTracks(ref: PlaylistRef, page: PageRequest): SourcePage<Track>
    suspend fun openStation(target: SourceFeedTarget.Station): StationPlayback =
        throw SourceException(SourceErrorCode.UNSUPPORTED)

    suspend fun nextStationTracks(stationId: String): List<Track> =
        throw SourceException(SourceErrorCode.UNSUPPORTED)

    suspend fun startQueueAutoplay(seed: List<TrackRef>): QueueAutoplayResult =
        throw SourceException(SourceErrorCode.UNSUPPORTED)

    suspend fun nextQueueAutoplayTracks(stationId: String): List<Track> =
        throw SourceException(SourceErrorCode.UNSUPPORTED)

    suspend fun feed(kind: FeedKind, categoryId: String?, page: PageRequest): SourceFeedPage

    // Library and account.
    suspend fun library(collection: LibraryCollection, page: PageRequest): SourcePage<SourceItem>
    suspend fun account(): SourceAccount?
    suspend fun liked(refs: List<TrackRef>): Map<TrackRef, Boolean>
    suspend fun setLiked(ref: TrackRef, liked: Boolean)
    suspend fun setSaved(ref: ContentRef, saved: Boolean)

    // Playback. Preparation is long running; the host keeps it off the playback start path.
    suspend fun availableQualities(ref: TrackRef): List<String>

    /**
     * Drops the decrypted bytes this backend cached for [ref] after the player rejected them. A backend
     * that caches nothing keeps this default.
     */
    suspend fun discardCachedPlayback(ref: TrackRef) = Unit

    /**
     * Maps a ref onto the id playback is keyed by. A library song is keyed by its own id ("i.…") while
     * playback needs the catalog id, so a backend that serves library rows answers the catalog twin
     * here; one that needs no mapping returns the ref unchanged.
     */
    suspend fun playableRef(ref: TrackRef): TrackRef = ref
    suspend fun prepare(ref: TrackRef, quality: String, onProgress: (Float) -> Unit): AudioResource

    // Only the implementation knows which URIs its own preparation produced (integration doc §7.2).
    fun accepts(resource: AudioResource): Boolean
}
