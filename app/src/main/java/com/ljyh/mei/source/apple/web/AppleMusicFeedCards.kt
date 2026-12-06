package com.ljyh.mei.source.apple.web

import com.google.gson.JsonObject
import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceFeedCard
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.source.api.TrackRef
import java.net.URI
import java.net.URISyntaxException

/**
 * Card builders shared by the editorial shelves and the home recommendations.
 *
 * Every builder answers null when the payload cannot produce a card the host can act on: a tile without
 * a usable target renders as a dead spot, and the router rejects a blank station id or a non-https link
 * outright, which would fail the whole feed instead of one tile.
 */
internal object AppleMusicFeedCards {
    /**
     * Station and content ids travel into host targets, so only the shape the mapper emits is accepted.
     *
     * A library row is keyed by its own id ("l.…", "p.…") while the catalog endpoints need the Adam id, so
     * the catalog identity the payload carries wins and the raw id is the fallback for catalog resources.
     */
    internal fun contentId(resource: JsonObject): String? =
        catalogId(resource) ?: resource.text("id")?.takeIf { ID_SHAPE.matches(it) }

    private fun catalogId(resource: JsonObject): String? {
        val playParams = resource.child("attributes").child("playParams")
        return playParams.text("catalogId")?.takeIf { ID_SHAPE.matches(it) }
            // A library row the account made itself only carries its catalog identity as globalId.
            ?: playParams.text("globalId")?.takeIf { ID_SHAPE.matches(it) }
            ?: resource.child("meta").strings("catalogIds").firstOrNull { ID_SHAPE.matches(it) }
    }

    /**
     * A station card: the cover, the name, and the one line the payload prints under it (the provider, or a
     * short description). The logo tiles read only the artwork; the name and the line are for the grid.
     */
    internal fun station(resource: JsonObject): SourceFeedCard? {
        val id = contentId(resource) ?: return null
        val attributes = resource.child("attributes")
        val name = attributes.text("name") ?: return null
        return SourceFeedCard(
            id = id,
            title = name,
            artworkUrl = attributes.artworkUrl(SQUARE_ARTWORK_EDGE),
            subtitle = attributes.child("editorialNotes").text("short").orEmpty(),
            target = SourceFeedTarget.Station(id),
        )
    }

    /** A radio episode: its own title on top, the show it belongs to underneath, the blurb as a third line. */
    internal fun episode(resource: JsonObject): SourceFeedCard? {
        val id = contentId(resource) ?: return null
        val attributes = resource.child("attributes")
        val title = attributes.text("name") ?: return null
        val notes = attributes.child("editorialNotes")
        return SourceFeedCard(
            id = id,
            title = title,
            artworkUrl = attributes.artworkUrl(SQUARE_ARTWORK_EDGE),
            subtitle = notes.text("standard") ?: notes.text("tagline") ?: notes.text("short").orEmpty(),
            detail = notes.text("short"),
            target = SourceFeedTarget.Station(id),
        )
    }

    /** A music video: the only station shelf whose cards open catalog content instead of a stream. */
    internal fun video(resource: JsonObject): SourceFeedCard? {
        val id = contentId(resource) ?: return null
        val attributes = resource.child("attributes")
        val title = attributes.text("name") ?: return null
        return SourceFeedCard(
            id = id,
            title = title,
            artworkUrl = templateUrl(attributes.child("artwork"), WIDE_ARTWORK_EDGE),
            subtitle = attributes.child("editorialNotes").text("standard")
                ?: attributes.text("artistName").orEmpty(),
            target = SourceFeedTarget.Content(TrackRef(ProviderIds.APPLE_MUSIC, id)),
        )
    }

    /** A square album card; [coverCaption] is the line the original page prints over the cover. */
    internal fun album(resource: JsonObject, coverCaption: String? = null): SourceFeedCard? {
        val id = contentId(resource) ?: return null
        val attributes = resource.child("attributes")
        val title = attributes.text("name") ?: return null
        return SourceFeedCard(
            id = id,
            title = title,
            artworkUrl = attributes.artworkUrl(SQUARE_ARTWORK_EDGE),
            subtitle = attributes.text("artistName").orEmpty(),
            target = SourceFeedTarget.Content(AlbumRef(ProviderIds.APPLE_MUSIC, id)),
            coverCaptions = listOfNotNull(coverCaption),
        )
    }

    /** A radio show or host card; the payload only offers a web page to open, never a playable stream. */
    internal fun curator(resource: JsonObject): SourceFeedCard? {
        val id = contentId(resource) ?: return null
        val attributes = resource.child("attributes")
        val title = attributes.text("name") ?: attributes.text("shortName") ?: return null
        val url = httpsUrl(attributes.text("url")) ?: return null
        return SourceFeedCard(
            id = id,
            title = title,
            artworkUrl = attributes.artworkUrl(SQUARE_ARTWORK_EDGE),
            subtitle = attributes.text("showHostName").orEmpty(),
            target = SourceFeedTarget.ExternalUrl(url),
        )
    }

    /**
     * One home recommendation card, for any resource kind that feed publishes.
     *
     * [artwork] overrides the square cover for the hero shelves, which print a tall editorial image;
     * [reason] and [detail] are the payload's own label and one-line description for the same card.
     */
    internal fun recommendation(
        resource: JsonObject,
        artwork: JsonObject? = null,
        reason: String? = null,
        detail: String? = null,
        tagline: String? = null,
        coverUrl: String? = null,
        aspect: Float? = null,
        motionUrl: String? = null,
    ): SourceFeedCard? {
        val id = contentId(resource) ?: return null
        val type = resource.text("type")
        // A library row with no catalog identity has no page the host can open, so it is not published.
        if (type in LIBRARY_TYPES && catalogId(resource) == null) return null
        val attributes = resource.child("attributes")
        val notes = attributes.child("editorialNotes")
        val cover = coverUrl?.takeIf(String::isNotBlank)
            ?: artwork?.let { templateUrl(it) }
            ?: attributes.artworkUrl(SQUARE_ARTWORK_EDGE)
        return when (type) {
            TYPE_STATIONS -> SourceFeedCard(
                id = id,
                title = attributes.text("name") ?: return null,
                artworkUrl = cover,
                target = SourceFeedTarget.Station(id),
                detail = detail,
                eyebrow = reason,
                tagline = tagline,
                artworkAspect = aspect,
                motionUrl = httpsUrl(motionUrl),
            )
            TYPE_ALBUMS, TYPE_LIBRARY_ALBUMS -> SourceFeedCard(
                id = id,
                title = attributes.text("name") ?: return null,
                artworkUrl = cover,
                subtitle = attributes.text("artistName").orEmpty(),
                target = SourceFeedTarget.Content(AlbumRef(ProviderIds.APPLE_MUSIC, id)),
                detail = detail,
                eyebrow = reason,
                tagline = tagline,
                artworkAspect = aspect,
                motionUrl = httpsUrl(motionUrl),
            )
            TYPE_PLAYLISTS, TYPE_LIBRARY_PLAYLISTS -> SourceFeedCard(
                id = id,
                title = attributes.text("name") ?: return null,
                artworkUrl = cover,
                subtitle = attributes.text("curatorName").orEmpty(),
                target = SourceFeedTarget.Content(PlaylistRef(ProviderIds.APPLE_MUSIC, id)),
                detail = detail,
                eyebrow = reason,
                tagline = tagline,
                artworkAspect = aspect,
                motionUrl = httpsUrl(motionUrl),
            )
            // An editorial item is a marketing card: it has no playable resource, only a web page.
            TYPE_EDITORIAL_ITEMS -> SourceFeedCard(
                id = id,
                title = notes.text("name") ?: attributes.text("name") ?: return null,
                artworkUrl = cover,
                target = httpsUrl(attributes.child("link").text("url"))?.let(SourceFeedTarget::ExternalUrl)
                    ?: return null,
                detail = detail ?: notes.text("short"),
                eyebrow = reason ?: notes.text("tagline"),
                tagline = tagline,
                artworkAspect = aspect,
                motionUrl = httpsUrl(motionUrl),
            )
            else -> null
        }
    }

    /** A text-only link row such as the genre list that closes the radio page. */
    internal fun link(id: String, label: String, url: String?): SourceFeedCard? {
        val page = httpsUrl(url) ?: return null
        return SourceFeedCard(id = id, title = label, artworkUrl = "", target = SourceFeedTarget.ExternalUrl(page))
    }

    /**
     * Fills an artwork template while keeping the resource's own aspect ratio.
     *
     * [artworkTemplate] forces one edge into both slots, which squares every image; the feed publishes
     * 16:9 videos, 4:1 editorial tiles and 136x88 station glyphs, and stretching them is visible.
     */
    internal fun templateUrl(artwork: JsonObject?, longEdgePx: Int = WIDE_ARTWORK_EDGE): String {
        val template = artwork.text("url") ?: return ""
        val width = artwork.integerNumber("width") ?: 0
        val height = artwork.integerNumber("height") ?: 0
        if (width <= 0 || height <= 0) return artworkTemplate(template, longEdgePx)
        val edge = longEdgePx.coerceIn(MIN_ARTWORK_EDGE, MAX_ARTWORK_EDGE)
        val scaledWidth: Int
        val scaledHeight: Int
        if (width >= height) {
            scaledWidth = edge
            scaledHeight = (edge.toLong() * height / width).toInt().coerceAtLeast(1)
        } else {
            scaledWidth = (edge.toLong() * width / height).toInt().coerceAtLeast(1)
            scaledHeight = edge
        }
        return template.replace("{w}", scaledWidth.toString())
            .replace("{h}", scaledHeight.toString())
            .replace("{f}", "jpg")
    }

    /** Width ÷ height of an artwork template, or null when the payload does not publish its size. */
    internal fun aspectOf(artwork: JsonObject?): Float? {
        val width = artwork.integerNumber("width") ?: return null
        val height = artwork.integerNumber("height") ?: return null
        if (width <= 0 || height <= 0) return null
        return width.toFloat() / height.toFloat()
    }

    /** Fills a template with an exact box, so the server crops a wide cover down to that shape. */
    internal fun templateUrl(artwork: JsonObject?, widthPx: Int, heightPx: Int): String {
        val template = artwork.text("url") ?: return ""
        return template.replace("{w}", widthPx.toString())
            .replace("{h}", heightPx.toString())
            .replace("{f}", "jpg")
    }

    /** The router accepts only an https page with a host, so a store link that fails that is dropped. */
    internal fun httpsUrl(value: String?): String? {
        val text = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
        val uri = try {
            URI(text)
        } catch (_: URISyntaxException) {
            null
        } ?: return null
        return text.takeIf { uri.scheme == HTTPS_SCHEME && !uri.host.isNullOrEmpty() }
    }

    private const val HTTPS_SCHEME = "https"
    private const val TYPE_STATIONS = "stations"
    private const val TYPE_ALBUMS = "albums"
    private const val TYPE_LIBRARY_ALBUMS = "library-albums"
    private const val TYPE_PLAYLISTS = "playlists"
    private const val TYPE_LIBRARY_PLAYLISTS = "library-playlists"
    private const val TYPE_EDITORIAL_ITEMS = "editorial-items"
    private val ID_SHAPE = Regex("[A-Za-z0-9._-]{1,120}")
    private val LIBRARY_TYPES = setOf("library-albums", "library-playlists")
    /** Album and episode covers stay small: they are drawn at roughly 160dp on the densest display. */
    private const val SQUARE_ARTWORK_EDGE = 600
    /** Wide cards and the feature card span the whole row, so they need a larger raster. */
    private const val WIDE_ARTWORK_EDGE = 1200
    private const val MIN_ARTWORK_EDGE = 64
    private const val MAX_ARTWORK_EDGE = 3000
}
