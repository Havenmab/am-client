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
            publishedAtMs = releaseDateEpochMs(attributes.text("releaseDate")),
        )
    }

    fun albums(resources: List<JsonObject>): List<SourceAlbumInfo> = resources.mapNotNull(::album)

    fun artist(resource: JsonObject): SourceArtistInfo? {
        val id = resource.contentId() ?: return null
        val attributes = resource.child("attributes")
        val name = attributes.text("name")?.takeIf(String::isNotBlank) ?: return null
        return SourceArtistInfo(
            ref = ArtistRef(ProviderIds.APPLE_MUSIC, id),
            name = name,
            artworkUrl = attributes.artworkUrl(),
            description = attributes.child("editorialNotes").text("standard"),
            albumCount = resource.relationshipTotal("albums"),
        )
    }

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
     * Adam id. playParams.catalogId carries the catalog identity when the row came from a library, so it
     * wins; the raw id is accepted as a fallback so a library-only row still renders instead of vanishing.
     */
    private fun JsonObject.contentId(): String? {
        val playParams = child("attributes").child("playParams")
        return playParams.text("catalogId")?.takeIf(CONTENT_ID::matches)
            // A library row the account made itself only carries its catalog identity as globalId.
            ?: playParams.text("globalId")?.takeIf(CONTENT_ID::matches)
            ?: text("id")?.takeIf(CONTENT_ID::matches)
    }

    private companion object {
        val CONTENT_ID = Regex("[A-Za-z0-9._-]{1,120}")
        const val EXPLICIT = "explicit"
    }
}
