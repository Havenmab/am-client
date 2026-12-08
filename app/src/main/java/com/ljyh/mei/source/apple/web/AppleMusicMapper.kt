package com.ljyh.mei.source.apple.web

import com.google.gson.JsonObject
import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.ArtistRef
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceAlbum
import com.ljyh.mei.source.api.SourceAlbumInfo
import com.ljyh.mei.source.api.SourceArtist
import com.ljyh.mei.source.api.SourceArtistInfo
import com.ljyh.mei.source.api.SourceArtistMotion
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.SourcePlaylist
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Translates amp-api resources into host models.
 *
 * Everything private about Apple's payloads stops here: above this class the app only sees the
 * source-neutral models, and no caller ever receives a raw response body (integration doc §5.3).
 */
@Singleton
class AppleMusicMapper @Inject constructor() {
    fun track(resource: JsonObject): Track? {
        val id = resource.contentId() ?: return null
        val attributes = resource.child("attributes")
        val title = attributes.text("name")?.takeIf(String::isNotBlank) ?: return null
        val albumResource = resource.relationship("albums").firstOrNull()
        val albumTitle = attributes.text("albumName") ?: albumResource?.child("attributes").text("name").orEmpty()
        val albumId = albumResource?.contentId()
        return Track(
            ref = TrackRef(ProviderIds.APPLE_MUSIC, id),
            title = title,
            artists = artists(resource, attributes.text("artistName")),
            album = SourceAlbum(albumTitle, albumId?.let { AlbumRef(ProviderIds.APPLE_MUSIC, it) }),
            durationMs = attributes.wholeNumber("durationInMillis")?.takeIf { it > 0L } ?: 0L,
            artworkUrl = attributes.artworkUrl(),
            isrc = attributes.text("isrc"),
            explicit = attributes.text("contentRating") == EXPLICIT,
            // Apple publishes this on the song itself, so the host knows before any lookup whether a
            // lyrics page can open at all.
            hasLyrics = attributes.flag("hasLyrics"),
            // A video resource shares the song shape but is not a playable track for this host.
            isMusicVideo = resource.text("type") == MUSIC_VIDEO_TYPE,
        )
    }

    fun tracks(resources: List<JsonObject>): List<Track> = resources.mapNotNull(::track)

    fun album(resource: JsonObject): SourceAlbumInfo? {
        val id = resource.contentId() ?: return null
        val attributes = resource.child("attributes")
        val title = attributes.text("name")?.takeIf(String::isNotBlank) ?: return null
        return SourceAlbumInfo(
            ref = AlbumRef(ProviderIds.APPLE_MUSIC, id),
            title = title,
            artworkUrl = attributes.artworkUrl(),
            artists = artists(resource, attributes.text("artistName")),
            trackCount = attributes.integerNumber("trackCount") ?: resource.relationshipTotal("tracks") ?: 0,
            description = attributes.child("editorialNotes").text("standard"),
            // amp-api publishes both notes; the short one is what the client captions a shelf card with.
            summary = attributes.child("editorialNotes").text("short"),
            publishedAtMs = releaseDateEpochMs(attributes.text("releaseDate")),
            motion = attributes.motionArtwork(),
        )
    }

    fun albums(resources: List<JsonObject>): List<SourceAlbumInfo> = resources.mapNotNull(::album)

    fun artist(resource: JsonObject): SourceArtistInfo? {
        val id = resource.contentId() ?: return null
        val attributes = resource.child("attributes")
        val name = attributes.text("name")?.takeIf(String::isNotBlank) ?: return null
        val artwork = attributes.child("artwork")
        val motion = artistMotion(attributes)
        return SourceArtistInfo(
            ref = ArtistRef(ProviderIds.APPLE_MUSIC, id),
            name = name,
            artworkUrl = attributes.artworkUrl(),
            description = attributes.child("editorialNotes").text("standard"),
            albumCount = resource.relationshipTotal("albums"),
            // The header draws the portrait at print size, so it uses the hero art rather than the
            // thumbnail-sized artwork address the rest of the page shares.
            heroArtworkUrl = artistHeroArtwork(attributes).ifBlank { attributes.artworkUrl(HERO_ARTWORK_EDGE) },
            // A moving hero states the page's colour in its own preview frame; the still artwork's
            // colour is what the page keeps underneath it.
            backgroundRgb = motion?.wideBgColor ?: motion?.squareBgColor ?: hexColor(artwork.text("bgColor")),
            artworkBackgroundRgb = hexColor(artwork.text("bgColor")),
            textColorRgb = hexColor(artwork.text("textColor1")),
            motion = motion,
        )
    }

    /** The client's artist header art, when the resource publishes one. */
    private fun artistHeroArtwork(attributes: JsonObject?): String {
        val content = attributes.child("hero").children("content").firstOrNull()
        return artworkTemplate(content.child("artwork").text("url"), HERO_ARTWORK_EDGE)
    }

    /**
     * The moving portrait of an artist: a square HLS clip plus the still frame shown until it renders.
     * Most artists publish only a still, so an absent clip is the normal case.
     */
    private fun artistMotion(attributes: JsonObject?): SourceArtistMotion? {
        val editorial = attributes.child("editorialVideo")
        val square = editorial.child("motionArtistSquare1x1")
        val wide = editorial.child("motionArtistFullscreen16x9") ?: editorial.child("motionArtistWide16x9")
        val squareVideo = square.text("video")?.takeIf { it.startsWith("https://") }
        val wideVideo = wide.text("video")?.takeIf { it.startsWith("https://") }
        if (squareVideo == null && wideVideo == null) return null
        val squareFrame = square.child("previewFrame")
        val wideFrame = wide.child("previewFrame")
        return SourceArtistMotion(
            squareUrl = squareVideo,
            squarePreviewUrl = artworkTemplate(squareFrame.text("url"), HERO_ARTWORK_EDGE),
            squareBgColor = hexColor(squareFrame.text("bgColor")),
            wideUrl = wideVideo,
            wideBgColor = hexColor(wideFrame.text("bgColor")),
            widePreviewUrl = artworkTemplate(wideFrame.text("url"), HERO_ARTWORK_EDGE),
        )
    }

    private fun hexColor(value: String?): String? =
        value?.takeIf { HEX_COLOR.matches(it) }?.lowercase(java.util.Locale.ROOT)

    fun artists(resources: List<JsonObject>): List<SourceArtistInfo> = resources.mapNotNull(::artist)

    fun playlist(resource: JsonObject): SourcePlaylist? {
        val id = resource.contentId() ?: return null
        val attributes = resource.child("attributes")
        val title = attributes.text("name")?.takeIf(String::isNotBlank) ?: return null
        return SourcePlaylist(
            ref = PlaylistRef(ProviderIds.APPLE_MUSIC, id),
            title = title,
            artworkUrl = attributes.artworkUrl(),
            creatorName = attributes.text("curatorName").orEmpty(),
            trackCount = attributes.integerNumber("trackCount") ?: resource.relationshipTotal("tracks") ?: 0,
            description = attributes.child("description").text("standard"),
            motion = attributes.motionArtwork(),
        )
    }

    fun playlists(resources: List<JsonObject>): List<SourcePlaylist> = resources.mapNotNull(::playlist)

    /** Feed and library rows can carry any of the four resource kinds. */
    fun item(resource: JsonObject): SourceItem? = when (resource.typeName()) {
        "songs", "library-songs", "music-videos" -> track(resource)?.let(SourceItem::TrackItem)
        "albums", "library-albums" -> album(resource)?.let(SourceItem::AlbumItem)
        "artists", "library-artists" -> artist(resource)?.let(SourceItem::ArtistItem)
        "playlists", "library-playlists" -> playlist(resource)?.let(SourceItem::PlaylistItem)
        else -> null
    }

    fun items(resources: List<JsonObject>): List<SourceItem> = resources.mapNotNull(::item)

    /**
     * Included artist objects carry ids and therefore clickable refs; without them the host still gets
     * the display names so track rows are readable.
     */
    private fun artists(resource: JsonObject, artistName: String?): List<SourceArtist> {
        val included = resource.relationship("artists").mapNotNull { artist ->
            val name = artist.child("attributes").text("name")?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            val id = artist.contentId()
            SourceArtist(name, id?.let { ArtistRef(ProviderIds.APPLE_MUSIC, it) })
        }
        if (included.isNotEmpty()) return included
        return splitArtistNames(artistName).map { SourceArtist(it) }
    }

    private fun JsonObject.typeName(): String = text("type").orEmpty()

    /**
     * Library resources are keyed by their own ids ("i.…", "l.…", "pl.…") while catalog calls need the
     * Adam id, so the catalog identity the payload carries wins ([appleCatalogId]). The raw id is the
     * fallback, which keeps a library-only row visible instead of vanishing; its detail reads are served
     * from /v1/me/library by [AppleMusicCatalogApi].
     */
    private fun JsonObject.contentId(): String? =
        appleCatalogId() ?: text("id")?.takeIf(APPLE_CONTENT_ID::matches)

    private companion object {
        const val EXPLICIT = "explicit"
        const val MUSIC_VIDEO_TYPE = "music-videos"
        /** Artist hero art is print sized (1600+ px on the long edge); 1200 covers a 2x header. */
        const val HERO_ARTWORK_EDGE = 1200
        val HEX_COLOR = Regex("[0-9a-fA-F]{6}")
    }
}
