package com.ljyh.mei.source.api

/** Content identity remains separate from an account and the plugin instance serving it. */
sealed interface ContentRef {
    val providerId: String
    val contentId: String
}

enum class ContentType(val wireName: String) { TRACK("track"), ALBUM("album"), ARTIST("artist"), PLAYLIST("playlist") }

val ContentRef.type: ContentType get() = when (this) {
    is TrackRef -> ContentType.TRACK
    is AlbumRef -> ContentType.ALBUM
    is ArtistRef -> ContentType.ARTIST
    is PlaylistRef -> ContentType.PLAYLIST
}

/**
 * The moving clips a cover can come with: a tall 3:4 one for a phone-sized page and a square one for a
 * tablet-sized page. Either may be missing; a source that publishes none has no motion cover.
 */
data class SourceMotionArtwork(
    val tallUrl: String? = null,
    val squareUrl: String? = null,
    /** The colour the source publishes for each clip's preview frame, as six hex digits ("a1a08a"). */
    val tallBgColor: String? = null,
    val squareBgColor: String? = null,
    /** The still frame of the tall clip, shown until the clip's first frame is drawn. */
    val tallPreviewUrl: String? = null,
) {
    val isEmpty: Boolean get() = tallUrl == null && squareUrl == null
}

data class SourcePlaylist(
    val ref: PlaylistRef,
    val title: String,
    val artworkUrl: String = "",
    val creatorName: String = "",
    val trackCount: Int = 0,
    val description: String? = null,
    val editableActions: Set<PlaylistEditAction> = emptySet(),
    val playCount: Long? = null,
    val subtitle: String? = null,
    val supportsComments: Boolean = false,
    val motion: SourceMotionArtwork? = null,
)

data class SourceAlbumInfo(
    val ref: AlbumRef,
    val title: String,
    val artworkUrl: String = "",
    val artists: List<SourceArtist> = emptyList(),
    val trackCount: Int = 0,
    val description: String? = null,
    val publishedAtMs: Long? = null,
    val supportsComments: Boolean = false,
    val motion: SourceMotionArtwork? = null,
    /** The one-line editorial summary; the client captions a featured album with it. */
    val summary: String? = null,
    /** The album's genres, most specific first; the page shows the first one. */
    val genreNames: List<String> = emptyList(),
    /** What the album ships as (atmos / lossless / lossy-stereo / spatial), for the header caption. */
    val audioTraits: List<String> = emptyList(),
    /** The line the label publishes, shown at the bottom of the page ("℗ 2023 Taylor Swift"). */
    val copyright: String? = null,
    /** Apple's own badge: the album was mastered for iTunes / Apple Digital Masters. */
    val isMasteredForItunes: Boolean = false,
)

data class SourceArtistInfo(
    val ref: ArtistRef,
    val name: String,
    val artworkUrl: String = "",
    val description: String? = null,
    val alternateNames: List<String> = emptyList(),
    val trackCount: Int? = null,
    val albumCount: Int? = null,
    val musicVideoCount: Int? = null,
    val identities: List<String> = emptyList(),
    val expertise: List<SourceArtistExpertise> = emptyList(),
    val translatedNames: List<String> = emptyList(),
    val aliases: List<String> = emptyList(),
    val squareMotion: SourceArtistMotion? = null,
    val wideMotion: SourceArtistMotion? = null,
)

data class SourceArtistMotion(
    val videoUrl: String,
    val previewUrl: String?,
    val backgroundRgb: Int?,
)

data class SourceArtistExpertise(val name: String, val count: Int? = null)

sealed interface SourceItem {
    val ref: ContentRef
    val title: String
    val artworkUrl: String

    data class TrackItem(val track: Track) : SourceItem {
        override val ref: TrackRef get() = track.ref
        override val title: String get() = track.title
        override val artworkUrl: String get() = track.artworkUrl
    }
    data class PlaylistItem(val playlist: SourcePlaylist) : SourceItem {
        override val ref: PlaylistRef get() = playlist.ref
        override val title: String get() = playlist.title
        override val artworkUrl: String get() = playlist.artworkUrl
    }
    data class AlbumItem(val album: SourceAlbumInfo) : SourceItem {
        override val ref: AlbumRef get() = album.ref
        override val title: String get() = album.title
        override val artworkUrl: String get() = album.artworkUrl
    }
    data class ArtistItem(val artist: SourceArtistInfo) : SourceItem {
        override val ref: ArtistRef get() = artist.ref
        override val title: String get() = artist.name
        override val artworkUrl: String get() = artist.artworkUrl
    }
}

enum class FeedKind(val operation: String) { HOME("feed.home"), DISCOVER("feed.discover"), RADIO("feed.radio") }
enum class SourceFeedLayout {
    HERO, PLAYLISTS, TRACKS, ALBUMS, ARTISTS, GRID,
    /** Square logo tiles without captions, for live station logos. */
    TILES,
    /** Row list: thumbnail, title, subtitle and an overflow affordance. */
    ROWS,
    /** 16:9 cards with the caption under the artwork. */
    WIDE,
    /** One large wide card per item: logo, schedule line, name and description. */
    FEATURE,
    /** Eyebrow, title and subtitle above a 16:9 card carrying one overlaid line. */
    EDITORIAL,
    /** Text-only link list. */
    LINKS,
}
data class SourceCategory(val id: String, val title: String)
/** Source-owned card actions use shared navigation and playback, never platform resource codes. */
sealed interface SourceFeedTarget {
    data class Content(val ref: ContentRef) : SourceFeedTarget
    data class Route(val route: String, val parameters: Map<String, String> = emptyMap()) : SourceFeedTarget
    data class Radio(val seedIds: List<String>, val similar: Boolean = false) : SourceFeedTarget
    data class Queue(val feature: String, val action: String, val parameters: com.google.gson.JsonObject) : SourceFeedTarget
    /** A missing format (including older cached cards) is resolved at playback time. */
    data class Station(val stationId: String, val stream: Boolean? = null) : SourceFeedTarget
    /** A page outside the app, always https, opened in the browser. */
    data class ExternalUrl(val url: String) : SourceFeedTarget
    /** The full view of a shelf the same feed published, addressed by its section id. */
    data class Shelf(val sectionId: String) : SourceFeedTarget
}
data class SourceFeedCard(
    val id: String,
    val title: String,
    val artworkUrl: String,
    val subtitle: String = "",
    val iconUrl: String = "",
    val target: SourceFeedTarget,
    val coverCaptions: List<String> = emptyList(),
    val detail: String? = null,
    val titleMaxLines: Int = 2,
    /** Small label above the title: a design badge, or the schedule line of a live station. */
    val eyebrow: String? = null,
    /** One line overlaid on the artwork. */
    val tagline: String? = null,
    /** Width ÷ height of the image at [artworkUrl]; null when the source did not publish one. */
    val artworkAspect: Float? = null,
    /** A short clip that plays over the artwork, always https; null when the source has none. */
    val motionUrl: String? = null,
)
data class SourceFeedSection(
    val id: String, val title: String, val layout: SourceFeedLayout, val items: List<SourceItem>,
    val cards: List<SourceFeedCard> = emptyList(),
    /** Where the title's chevron leads; null hides the chevron. */
    val seeAll: SourceFeedTarget? = null,
    /** Artwork of the item the title refers to, for a shelf introduced by a link row. */
    val titleArtworkUrl: String = "",
    /** True when the title names another item ("more like …"), so the host labels the row itself. */
    val titleReferencesItem: Boolean = false,
)
data class SourceFeedPage(
    val sections: List<SourceFeedSection>,
    val categories: List<SourceCategory> = emptyList(),
    val hasMore: Boolean = false,
    val nextCursor: String? = null,
)

data class SourceMembership(val label: String, val iconUrl: String? = null)

data class SourceAccountRef(val instanceId: ProviderInstanceId, val accountId: ProviderAccountId)
data class SourceAccount(
    val ref: SourceAccountRef,
    val displayName: String,
    val avatarUrl: String = "",
    val sessionRevision: String = "",
    val membership: SourceMembership? = null,
)

enum class LibraryCollection(val operation: String, val type: ContentType) {
    @com.google.gson.annotations.SerializedName("LIKED_TRACKS")
    LIKED_TRACKS("library.likedTracks", ContentType.TRACK),
    CREATED_PLAYLISTS("library.createdPlaylists", ContentType.PLAYLIST),
    SAVED_PLAYLISTS("library.savedPlaylists", ContentType.PLAYLIST),
    SAVED_ALBUMS("library.savedAlbums", ContentType.ALBUM),
    FOLLOWED_ARTISTS("library.followedArtists", ContentType.ARTIST),
}

enum class PlaylistEditAction(val wireName: String, val operation: String) {
    CREATE("create", "playlist.create"), UPDATE("update", "playlist.update"), DELETE("delete", "playlist.delete"),
    ADD_TRACKS("addTracks", "playlist.addTracks"), REMOVE_TRACKS("removeTracks", "playlist.removeTracks"),
    REORDER_TRACKS("reorderTracks", "playlist.reorderTracks"),
}

interface FeedCapability {
    val feedKinds: Set<FeedKind>
    suspend fun getFeed(kind: FeedKind, categoryId: String? = null, page: PageRequest = PageRequest()): SourceFeedPage
}

interface TypedSearchCapability {
    val searchTypes: Set<ContentType>
    suspend fun search(query: String, type: ContentType, page: PageRequest = PageRequest()): SourcePage<SourceItem>
}

interface AlbumCapability {
    suspend fun album(ref: AlbumRef): SourceAlbumInfo
    suspend fun albumTracks(ref: AlbumRef, page: PageRequest = PageRequest()): SourcePage<Track>
}

interface ArtistCapability {
    suspend fun artist(ref: ArtistRef): SourceArtistInfo
    suspend fun artistTracks(ref: ArtistRef, page: PageRequest = PageRequest()): SourcePage<Track>
    suspend fun artistAlbums(ref: ArtistRef, page: PageRequest = PageRequest()): SourcePage<SourceAlbumInfo>
}

/**
 * The shelves an artist page publishes, in the order the original client shows them. A shelf the
 * source cannot serve is simply absent from the answer, so the page following this order is also the
 * only place that decides what a storefront without a shelf looks like.
 */
enum class ArtistShelfKind {
    LATEST_RELEASE,
    TOP_SONGS,
    ESSENTIAL_ALBUMS,
    ALBUMS,
    SINGLES_EPS,
    MUSIC_VIDEOS,
    LIVE_ALBUMS,
    COMPILATIONS,
    APPEARS_ON,
    MORE_TO_SEE,
    SIMILAR_ARTISTS,
}

/** One artist-page shelf: albums, songs, videos, playlists and artists all arrive as [SourceItem]. */
data class SourceArtistShelf(
    val kind: ArtistShelfKind,
    val items: List<SourceItem>,
    val hasMore: Boolean = false,
)

/**
 * Editorial shelves above the plain catalogue: "Essential Albums", "Appears On" and "Similar Artists"
 * are curation the source either publishes or does not. Without this capability the artist page keeps
 * its catalogue-only layout instead of showing empty sections.
 */
interface ArtistShelvesCapability {
    suspend fun artistShelves(ref: ArtistRef): List<SourceArtistShelf>
}

/**
 * The full list behind a shelf's chevron: one artist work category, paged. A source that publishes
 * shelves but cannot page one answers [SourceErrorCode.UNSUPPORTED] and the page falls back to the
 * shelf it already has.
 */
/** The other editions of an album: the "Other Versions" shelf of an album page. */
/** The shelves an album page publishes under its track list. */
enum class AlbumShelfKind { OTHER_VERSIONS, MORE_BY_ARTIST, FEATURED_ON, YOU_MIGHT_ALSO_LIKE }

data class SourceAlbumShelf(val kind: AlbumShelfKind, val items: List<SourceItem>, val hasMore: Boolean = false)

/** One request covers every shelf under an album; a shelf the storefront lacks is simply absent. */
interface AlbumShelvesCapability {
    suspend fun albumShelves(ref: AlbumRef): List<SourceAlbumShelf>
}

interface AlbumVersionsCapability {
    /** Editions other than the one asked for; an album without siblings answers an empty list. */
    suspend fun albumVersions(ref: AlbumRef): List<SourceAlbumInfo>
}

interface ArtistWorksCapability {
    suspend fun artistWorks(
        ref: ArtistRef,
        kind: ArtistShelfKind,
        page: PageRequest = PageRequest(),
    ): SourcePage<SourceItem>
}

interface PlaylistCapability {
    suspend fun playlist(ref: PlaylistRef): SourcePlaylist
    suspend fun playlistTracks(ref: PlaylistRef, page: PageRequest = PageRequest()): SourcePage<Track>
}

interface AccountCapability { suspend fun account(): SourceAccount? }
interface LibraryCapability {
    val collections: Set<LibraryCollection>
    suspend fun library(collection: LibraryCollection, page: PageRequest = PageRequest()): SourcePage<SourceItem>

    /** The account's built-in playlist, when its liked tracks have a playlist identity. */
    suspend fun likedPlaylist(): SourcePlaylist? = null
}
interface LikeCapability {
    val canReadLikes: Boolean get() = true
    val canWriteLikes: Boolean get() = true
    suspend fun liked(ref: TrackRef): Boolean
    suspend fun setLiked(ref: TrackRef, liked: Boolean)
}
/** The expected account is checked under the same lock that starts a remote mutation. */
interface AccountScopedLikeCapability {
    suspend fun setLiked(ref: TrackRef, liked: Boolean, expectedAccountRevision: String?)
}
interface BatchLikeCapability {
    suspend fun liked(refs: List<TrackRef>): Map<TrackRef, Boolean>
}
interface CollectionCapability {
    val collectionTypes: Set<ContentType>
    val canReadCollections: Boolean get() = true
    val canWriteCollections: Boolean get() = true
    suspend fun saved(ref: ContentRef): Boolean
    suspend fun setSaved(ref: ContentRef, saved: Boolean)
}
interface PlaylistEditCapability {
    val playlistEditActions: Set<PlaylistEditAction>
    suspend fun createPlaylist(title: String, description: String? = null): SourcePlaylist = unsupportedSourceOperation()
    suspend fun createPlaylist(title: String, description: String?, privacy: Boolean, type: String): SourcePlaylist {
        if (privacy || type != "NORMAL") unsupportedSourceOperation()
        return createPlaylist(title, description)
    }
    suspend fun updatePlaylist(ref: PlaylistRef, title: String? = null, description: String? = null): Unit = unsupportedSourceOperation()
    suspend fun deletePlaylist(ref: PlaylistRef): Unit = unsupportedSourceOperation()
    suspend fun addTracks(ref: PlaylistRef, tracks: List<TrackRef>): Unit = unsupportedSourceOperation()
    suspend fun removeTracks(ref: PlaylistRef, tracks: List<TrackRef>): Unit = unsupportedSourceOperation()
    suspend fun reorderTracks(ref: PlaylistRef, tracks: List<TrackRef>): Unit = unsupportedSourceOperation()
}

private fun unsupportedSourceOperation(): Nothing = throw SourceException(SourceErrorCode.UNSUPPORTED)

/** Opaque revisions let host pages cancel account-owned work without receiving credentials. */
interface AccountRevisionCapability { val accountRevision: kotlinx.coroutines.flow.Flow<String?> }
