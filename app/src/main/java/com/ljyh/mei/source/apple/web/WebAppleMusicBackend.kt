package com.ljyh.mei.source.apple.web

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
import com.ljyh.mei.source.apple.AppleMusicBackend
import com.ljyh.mei.source.apple.AppleMusicSession
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * The real Apple Music backend: an in-app web sign-in owns the credentials, amp-api supplies catalog
 * and library data, and playback is served from unencrypted preview assets until the owner's DRM path
 * exists. The seam above stays unchanged, so swapping this in replaced nothing but a DI binding.
 *
 * Song ratings use the signed-in account. Saved collections remain unsupported.
 */
@Singleton
class WebAppleMusicBackend @Inject constructor(
    private val appleSession: AppleMusicSession,
    private val catalog: AppleMusicCatalogApi,
    private val librarySource: AppleMusicLibraryApi,
    private val stations: AppleMusicStations,
) : AppleMusicBackend {
    override val session: AppleMusicSession get() = appleSession

    override suspend fun search(query: String, type: ContentType, page: PageRequest): SourcePage<SourceItem> =
        catalog.search(query, type, page)

    override suspend fun track(ref: TrackRef): Track? = catalog.track(ref)

    override suspend fun tracks(refs: List<TrackRef>): List<Track> = catalog.tracks(refs)

    override suspend fun album(ref: AlbumRef): SourceAlbumInfo = catalog.album(ref)

    override suspend fun albumTracks(ref: AlbumRef, page: PageRequest): SourcePage<Track> =
        catalog.albumTracks(ref, page)

    override suspend fun artist(ref: ArtistRef): SourceArtistInfo = catalog.artist(ref)

    override suspend fun artistTracks(ref: ArtistRef, page: PageRequest): SourcePage<Track> =
        catalog.artistTracks(ref, page)

    override suspend fun artistAlbums(ref: ArtistRef, page: PageRequest): SourcePage<SourceAlbumInfo> =
        catalog.artistAlbums(ref, page)

    override suspend fun albumVersions(ref: AlbumRef): List<SourceAlbumInfo> = catalog.albumVersions(ref)

    override suspend fun albumShelves(ref: AlbumRef): List<SourceAlbumShelf> = catalog.albumShelves(ref)

    override suspend fun artistShelves(ref: ArtistRef): List<SourceArtistShelf> = catalog.artistShelves(ref)

    override suspend fun artistWorks(ref: ArtistRef, kind: ArtistShelfKind, page: PageRequest):
        SourcePage<SourceItem> = catalog.artistWorks(ref, kind, page)

    override suspend fun playlist(ref: PlaylistRef): SourcePlaylist = catalog.playlist(ref)

    override suspend fun playlistTracks(ref: PlaylistRef, page: PageRequest): SourcePage<Track> =
        catalog.playlistTracks(ref, page)

    override suspend fun openStation(target: SourceFeedTarget.Station): StationPlayback =
        stations.openStation(target)

    override suspend fun nextStationTracks(stationId: String): List<Track> =
        stations.nextStationTracks(stationId)

    override suspend fun startQueueAutoplay(seed: List<TrackRef>): QueueAutoplayResult =
        stations.startQueueAutoplay(seed)

    override suspend fun nextQueueAutoplayTracks(stationId: String): List<Track> =
        stations.nextQueueAutoplayTracks(stationId)

    override suspend fun feed(kind: FeedKind, categoryId: String?, page: PageRequest): SourceFeedPage =
        librarySource.feed(kind, categoryId, page)

    override suspend fun library(collection: LibraryCollection, page: PageRequest): SourcePage<SourceItem> =
        librarySource.library(collection, page)

    override suspend fun account(): SourceAccount? = librarySource.account()

    override suspend fun liked(refs: List<TrackRef>): Map<TrackRef, Boolean> = catalog.liked(refs)

    override suspend fun setLiked(ref: TrackRef, liked: Boolean) = catalog.setLiked(ref, liked)

    override suspend fun setSaved(ref: ContentRef, saved: Boolean) {
        throw SourceException(SourceErrorCode.UNSUPPORTED, "Apple Music saving is not wired yet")
    }

    override suspend fun availableQualities(ref: TrackRef): List<String> = librarySource.availableQualities(ref)

    /** Both playback paths key on the catalog id, so a library song is resolved to its twin first. */
    override suspend fun playableRef(ref: TrackRef): TrackRef =
        catalog.playableId(ref)?.let { ref.copy(trackId = it) } ?: ref

    override suspend fun prepare(ref: TrackRef, quality: String, onProgress: (Float) -> Unit): AudioResource =
        librarySource.prepare(ref, quality, onProgress)

    /**
     * Only preview assets this backend can hand out are accepted (integration doc §7.2). Anything else
     * still has to pass the host resolver's own scheme check, so a mismatch fails closed.
     */
    override fun accepts(resource: AudioResource): Boolean {
        val url = resource.uri.toHttpUrlOrNull() ?: return false
        if (url.scheme != "https" || url.username.isNotEmpty() || url.password.isNotEmpty()) return false
        val host = url.host
        val appleHost = host.endsWith(".itunes.apple.com") || host.endsWith(".mzstatic.com")
        if (!appleHost) return false
        val path = url.encodedPath
        return path.endsWith(".m4a") || path.endsWith(".mp3") || path.endsWith(".aac")
    }
}
