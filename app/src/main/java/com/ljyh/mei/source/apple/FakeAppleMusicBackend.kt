package com.ljyh.mei.source.apple

import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.ArtistRef
import com.ljyh.mei.source.api.AudioResource
import com.ljyh.mei.source.api.ContentRef
import com.ljyh.mei.source.api.ContentType
import com.ljyh.mei.source.api.FeedKind
import com.ljyh.mei.source.api.LibraryCollection
import com.ljyh.mei.source.api.PageRequest
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.ProviderAccountId
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.ProviderInstanceId
import com.ljyh.mei.source.api.SourceAccount
import com.ljyh.mei.source.api.SourceAccountRef
import com.ljyh.mei.source.api.SourceAlbum
import com.ljyh.mei.source.api.SourceAlbumInfo
import com.ljyh.mei.source.api.SourceArtist
import com.ljyh.mei.source.api.SourceArtistInfo
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceFeedCard
import com.ljyh.mei.source.api.SourceFeedLayout
import com.ljyh.mei.source.api.SourceFeedPage
import com.ljyh.mei.source.api.SourceFeedSection
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.SourcePage
import com.ljyh.mei.source.api.SourcePlaylist
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Deterministic, in-memory, network- and Android-free stand-in for the Apple Music seam.
 *
 * Temporary M1 substitute: once the seam owner ships the real backend, replace the single
 * [AppleMusicBackend] binding in `di/SourceModule.kt` and nothing above the seam changes. The fake
 * exists so host wiring, paging and the settings entry can be exercised before real credentials.
 */
@Singleton
class FakeAppleMusicBackend @Inject constructor() : AppleMusicBackend {
    /** The one session instance DI must reuse; a second one would split login state from the host. */
    override val session: AppleMusicSession = FakeAppleMusicSession()

    private val likedTracks = ConcurrentHashMap<TrackRef, Boolean>().apply {
        this[TrackRef(ProviderIds.APPLE_MUSIC, "3001")] = true
        this[TrackRef(ProviderIds.APPLE_MUSIC, "3008")] = true
    }

    private val artists = listOf(
        artist("1001", "Aurora Vale", trackCount = 6, albumCount = 2),
        artist("1002", "Blue Harbor", trackCount = 3, albumCount = 1),
        artist("1003", "Kite & Ember", trackCount = 3, albumCount = 1),
    )

    private val albums = listOf(
        album("2001", "Midnight Ferry", "1001", trackCount = 4),
        album("2002", "Paper Lanterns", "1002", trackCount = 3),
        album("2003", "Glass Gardens", "1003", trackCount = 3),
        album("2004", "Slow Motion", "1001", trackCount = 2),
    )

    private val catalogTracks = listOf(
        track("3001", "Harbor Lights", "1001", "2001", 214_000),
        track("3002", "Night Bus", "1001", "2001", 187_000),
        track("3003", "Paper Boats", "1001", "2001", 201_000),
        track("3004", "Ferry Bell", "1001", "2001", 245_000),
        track("3005", "Lantern Street", "1002", "2002", 198_000),
        track("3006", "Rain on Tin", "1002", "2002", 223_000),
        track("3007", "Low Tide", "1002", "2002", 176_000),
        track("3008", "Glass Gardens", "1003", "2003", 232_000),
        track("3009", "Kite Strings", "1003", "2003", 205_000),
        track("3010", "Ember Waltz", "1003", "2003", 268_000),
        track("3011", "Slow Motion", "1001", "2004", 251_000),
        track("3012", "Afterglow", "1001", "2004", 194_000),
    )

    private val playlistTrackIds = linkedMapOf(
        "4001" to listOf("3001", "3005", "3008", "3011"),
        "4002" to listOf("3002", "3006", "3009", "3003", "3012"),
    )

    private val playlists = listOf(
        SourcePlaylist(
            ref = PlaylistRef(ProviderIds.APPLE_MUSIC, "4001"),
            title = "Morning Drift",
            creatorName = "Fake Listener",
            trackCount = playlistTrackIds.getValue("4001").size,
            subtitle = "Easy start",
        ),
        SourcePlaylist(
            ref = PlaylistRef(ProviderIds.APPLE_MUSIC, "4002"),
            title = "Deep Focus",
            creatorName = "Fake Listener",
            trackCount = playlistTrackIds.getValue("4002").size,
            subtitle = "Long sessions",
        ),
    )

    override suspend fun search(query: String, type: ContentType, page: PageRequest): SourcePage<SourceItem> {
        requireSignedIn()
        val text = query.trim().lowercase()
        val items: List<SourceItem> = when (type) {
            ContentType.TRACK -> catalogTracks.filter { matches(it, text) }.map { SourceItem.TrackItem(it) }
            ContentType.ALBUM -> albums.filter { matches(it, text) }.map { SourceItem.AlbumItem(it) }
            ContentType.ARTIST -> artists.filter { matches(it.name, text) }.map { SourceItem.ArtistItem(it) }
            ContentType.PLAYLIST -> playlists.filter { matches(it.title, text) }.map { SourceItem.PlaylistItem(it) }
        }
        return items.paged(page)
    }

    override suspend fun track(ref: TrackRef): Track? {
        requireSignedIn()
        return catalogTracks.firstOrNull { it.ref == ref }
    }

    override suspend fun tracks(refs: List<TrackRef>): List<Track> {
        requireSignedIn()
        val index = catalogTracks.associateBy { it.ref }
        return refs.mapNotNull { index[it] }
    }

    override suspend fun album(ref: AlbumRef): SourceAlbumInfo {
        requireSignedIn()
        return albums.firstOrNull { it.ref == ref } ?: throw SourceException(SourceErrorCode.NOT_FOUND)
    }

    override suspend fun albumTracks(ref: AlbumRef, page: PageRequest): SourcePage<Track> {
        requireSignedIn()
        return catalogTracks.filter { it.album.ref == ref }.paged(page)
    }

    override suspend fun artist(ref: ArtistRef): SourceArtistInfo {
        requireSignedIn()
        return artists.firstOrNull { it.ref == ref } ?: throw SourceException(SourceErrorCode.NOT_FOUND)
    }

    override suspend fun artistTracks(ref: ArtistRef, page: PageRequest): SourcePage<Track> {
        requireSignedIn()
        return catalogTracks.filter { track -> track.artists.any { it.ref == ref } }.paged(page)
    }

    override suspend fun artistAlbums(ref: ArtistRef, page: PageRequest): SourcePage<SourceAlbumInfo> {
        requireSignedIn()
        return albums.filter { album -> album.artists.any { it.ref == ref } }.paged(page)
    }

    override suspend fun playlist(ref: PlaylistRef): SourcePlaylist {
        requireSignedIn()
        return playlists.firstOrNull { it.ref == ref } ?: throw SourceException(SourceErrorCode.NOT_FOUND)
    }

    override suspend fun playlistTracks(ref: PlaylistRef, page: PageRequest): SourcePage<Track> {
        requireSignedIn()
        val index = catalogTracks.associateBy { it.ref.trackId }
        return playlistTrackIds[ref.playlistId].orEmpty().mapNotNull { index[it] }.paged(page)
    }

    override suspend fun feed(kind: FeedKind, categoryId: String?, page: PageRequest): SourceFeedPage {
        requireSignedIn()
        // The fake has no real categories, so every categoryId yields the same surfaced sections.
        return when (kind) {
            FeedKind.HOME -> SourceFeedPage(listOf(homeRecent(), homeReleases()))
            FeedKind.DISCOVER -> SourceFeedPage(listOf(discoverMixes(), discoverArtists()))
            FeedKind.RADIO -> SourceFeedPage(listOf(radioStations(), radioHighlights()))
        }
    }

    override suspend fun library(collection: LibraryCollection, page: PageRequest): SourcePage<SourceItem> {
        requireSignedIn()
        val items: List<SourceItem> = when (collection) {
            LibraryCollection.LIKED_TRACKS ->
                catalogTracks.filter { likedTracks[it.ref] == true }.map { SourceItem.TrackItem(it) }
            LibraryCollection.SAVED_ALBUMS -> albums.map { SourceItem.AlbumItem(it) }
            LibraryCollection.SAVED_PLAYLISTS -> playlists.map { SourceItem.PlaylistItem(it) }
            LibraryCollection.CREATED_PLAYLISTS -> playlists.take(1).map { SourceItem.PlaylistItem(it) }
            LibraryCollection.FOLLOWED_ARTISTS -> artists.map { SourceItem.ArtistItem(it) }
        }
        return items.paged(page)
    }

    override suspend fun account(): SourceAccount? {
        val state = session.current
        if (state !is AppleMusicSessionState.SignedIn) return null
        return SourceAccount(
            ref = SourceAccountRef(ProviderInstanceId(ProviderIds.APPLE_MUSIC), ProviderAccountId("fake-listener")),
            displayName = "Fake Listener",
            sessionRevision = state.revision,
        )
    }

    override suspend fun liked(refs: List<TrackRef>): Map<TrackRef, Boolean> {
        requireSignedIn()
        return refs.associateWith { likedTracks[it] == true }
    }

    override suspend fun setLiked(ref: TrackRef, liked: Boolean) {
        requireSignedIn()
        if (catalogTracks.none { it.ref == ref }) throw SourceException(SourceErrorCode.NOT_FOUND)
        likedTracks[ref] = liked
    }

    override suspend fun setSaved(ref: ContentRef, saved: Boolean) {
        requireSignedIn()
        if (ref.providerId != ProviderIds.APPLE_MUSIC) throw SourceException(SourceErrorCode.NOT_FOUND)
        // M1 has no seam method that reads a saved state back, so the fake only validates identity.
    }

    override suspend fun availableQualities(ref: TrackRef): List<String> {
        requireSignedIn()
        if (catalogTracks.none { it.ref == ref }) throw SourceException(SourceErrorCode.NOT_FOUND)
        // The fake produces no audio; these names only let the host UI list the quality choices.
        return QUALITY_NAMES
    }

    override suspend fun prepare(ref: TrackRef, quality: String, onProgress: (Float) -> Unit): AudioResource {
        requireSignedIn()
        // M1 proves navigation and host wiring, not real playback; a playable asset is seam-owner work.
        throw SourceException(SourceErrorCode.UNAVAILABLE, "The fake backend has no audio")
    }

    override fun accepts(resource: AudioResource): Boolean = false

    private fun artist(id: String, name: String, trackCount: Int, albumCount: Int) = SourceArtistInfo(
        ref = ArtistRef(ProviderIds.APPLE_MUSIC, id),
        name = name,
        trackCount = trackCount,
        albumCount = albumCount,
    )

    private fun album(id: String, title: String, artistId: String, trackCount: Int) = SourceAlbumInfo(
        ref = AlbumRef(ProviderIds.APPLE_MUSIC, id),
        title = title,
        artists = listOf(sourceArtist(artistId)),
        trackCount = trackCount,
    )

    private fun track(
        id: String,
        title: String,
        artistId: String,
        albumId: String,
        durationMs: Long,
    ): Track {
        val release = albums.first { it.ref.albumId == albumId }
        return Track(
            ref = TrackRef(ProviderIds.APPLE_MUSIC, id),
            title = title,
            artists = listOf(sourceArtist(artistId)),
            album = SourceAlbum(release.title, release.ref),
            durationMs = durationMs,
        )
    }

    private fun sourceArtist(artistId: String): SourceArtist {
        val info = artists.first { it.ref.artistId == artistId }
        return SourceArtist(info.name, info.ref)
    }

    private fun matches(track: Track, text: String): Boolean =
        matches(track.title, text) || matches(track.album.title, text) ||
            track.artists.any { matches(it.name, text) }

    private fun matches(album: SourceAlbumInfo, text: String): Boolean =
        matches(album.title, text) || album.artists.any { matches(it.name, text) }

    private fun matches(value: String, text: String): Boolean =
        text.isEmpty() || value.lowercase().contains(text)

    private fun <T> List<T>.paged(page: PageRequest): SourcePage<T> {
        val slice = drop(page.offset).take(page.limit)
        return SourcePage(slice, hasMore = size > page.offset + slice.size)
    }

    private fun requireSignedIn() {
        if (session.current !is AppleMusicSessionState.SignedIn) {
            throw SourceException(SourceErrorCode.AUTH_REQUIRED, "Fake Apple Music session is not signed in")
        }
    }

    private fun homeRecent() = SourceFeedSection(
        id = "fake-home-recent",
        title = "Recently Played",
        layout = SourceFeedLayout.TRACKS,
        items = catalogTracks.take(4).map { SourceItem.TrackItem(it) },
        cards = catalogTracks.take(4).map { track ->
            SourceFeedCard(
                id = "fake-home-recent-" + track.ref.trackId,
                title = track.title,
                artworkUrl = track.artworkUrl,
                subtitle = track.artists.joinToString { it.name },
                target = SourceFeedTarget.Content(track.ref),
            )
        },
    )

    private fun homeReleases() = SourceFeedSection(
        id = "fake-home-releases",
        title = "New Releases",
        layout = SourceFeedLayout.ALBUMS,
        items = albums.map { SourceItem.AlbumItem(it) },
        cards = albums.map { album ->
            SourceFeedCard(
                id = "fake-home-release-" + album.ref.albumId,
                title = album.title,
                artworkUrl = album.artworkUrl,
                subtitle = album.artists.joinToString { it.name },
                target = SourceFeedTarget.Content(album.ref),
            )
        },
    )

    private fun discoverMixes() = SourceFeedSection(
        id = "fake-discover-mixes",
        title = "Made For You",
        layout = SourceFeedLayout.PLAYLISTS,
        items = playlists.map { SourceItem.PlaylistItem(it) },
        cards = playlists.map { playlist ->
            SourceFeedCard(
                id = "fake-discover-mix-" + playlist.ref.playlistId,
                title = playlist.title,
                artworkUrl = playlist.artworkUrl,
                subtitle = playlist.creatorName,
                target = SourceFeedTarget.Content(playlist.ref),
            )
        },
    )

    private fun discoverArtists() = SourceFeedSection(
        id = "fake-discover-artists",
        title = "Artists to Watch",
        layout = SourceFeedLayout.ARTISTS,
        items = artists.map { SourceItem.ArtistItem(it) },
        cards = artists.map { artist ->
            SourceFeedCard(
                id = "fake-discover-artist-" + artist.ref.artistId,
                title = artist.name,
                artworkUrl = artist.artworkUrl,
                target = SourceFeedTarget.Content(artist.ref),
            )
        },
    )

    private fun radioStations() = SourceFeedSection(
        id = "fake-radio-stations",
        title = "Stations",
        layout = SourceFeedLayout.PLAYLISTS,
        items = playlists.map { SourceItem.PlaylistItem(it) },
        cards = playlists.map { playlist ->
            SourceFeedCard(
                id = "fake-radio-station-" + playlist.ref.playlistId,
                title = playlist.title,
                artworkUrl = playlist.artworkUrl,
                subtitle = playlist.subtitle.orEmpty(),
                target = SourceFeedTarget.Content(playlist.ref),
            )
        },
    )

    private fun radioHighlights() = SourceFeedSection(
        id = "fake-radio-highlights",
        title = "Live Radio Picks",
        layout = SourceFeedLayout.ALBUMS,
        items = albums.map { SourceItem.AlbumItem(it) },
        cards = albums.map { album ->
            SourceFeedCard(
                id = "fake-radio-highlight-" + album.ref.albumId,
                title = album.title,
                artworkUrl = album.artworkUrl,
                subtitle = album.artists.joinToString { it.name },
                target = SourceFeedTarget.Content(album.ref),
            )
        },
    )

    private companion object {
        val QUALITY_NAMES = listOf("standard", "lossless", "hires")
    }
}
