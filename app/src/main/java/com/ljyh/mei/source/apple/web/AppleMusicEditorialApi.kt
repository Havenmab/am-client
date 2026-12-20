package com.ljyh.mei.source.apple.web

import com.google.gson.JsonObject
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceFeedCard
import com.ljyh.mei.source.api.SourceFeedLayout
import com.ljyh.mei.source.api.SourceFeedPage
import com.ljyh.mei.source.api.SourceFeedSection
import com.ljyh.mei.source.api.SourceFeedTarget
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber

/**
 * The editorial groupings the web player builds its radio and browse tabs from.
 *
 * These pages are hand-curated trees of `editorial-elements`, not catalog resources: every shelf kind
 * carries a different shape, which is why they are read here instead of through [AppleMusicMapper].
 * Ids keep the grouping's own element ids so a shelf stays addressable across refreshes.
 */
@Singleton
class AppleMusicEditorialApi @Inject constructor(
    private val http: AppleMusicHttp,
    private val mapper: AppleMusicMapper,
) {
    /**
     * One page of the radio tab, in payload order.
     *
     * The whole tab arrives in one response, so there is no cursor and no second page. Nothing is caught
     * here: a failed request must reach the host, which owns the error state and the retry affordance.
     */
    suspend fun radioFeed(): SourceFeedPage {
        val usedIds = mutableSetOf<String>()
        val sections = groupingChildren(RADIO_NAME, RADIO_TAB_ORDER).mapNotNull { node ->
            radioShelf(node, usedIds)
        }
        Timber.tag(TAG).d("radio feed: %d shelves", sections.size)
        return SourceFeedPage(sections)
    }

    /**
     * The editorial strip that opens the discover page: wide tiles with a badge and one overlaid line.
     *
     * A storefront without a browse grouping answers an empty list, which is how Apple ships the page in
     * the stores it has not curated; the caller then keeps its chart fallback.
     */
    suspend fun browseEditorialCards(): List<SourceFeedCard> {
        val node = groupingChildren(BROWSE_NAME, NO_TAB_ORDER, BROWSE_EXTEND).firstOrNull() ?: return emptyList()
        return node.relationship("children").mapNotNull(::editorialCard)
    }

    /**
     * The shelves of the storefront music grouping, in payload order.
     *
     * These are the rows the original discover page draws under the editorial strip: song lists, square
     * shelves, station episodes and one strip of category doorways. Nothing is caught here.
     */
    suspend fun musicShelves(): List<SourceFeedSection> {
        val usedIds = mutableSetOf<String>()
        return groupingChildren(MUSIC_NAME, NO_TAB_ORDER).mapNotNull { node -> musicShelf(node, usedIds) }
    }

    /**
     * One editorial tile.
     *
     * Only a tile that opens a playlist is published: the original page shows no tile whose only
     * destination is an iTunes Store page. The badge is the label above the title and the playlist
     * publishes one short line that the original page prints over the artwork.
     *
     * The cover is a wide banner, never the playlist's square cover: most tiles carry their own, and the
     * rest take the playlist's hero banner. Either way it is asked for at the card's 16:9 shape so the
     * server crops it to fit instead of the card cropping the middle out of a square.
     */
    private fun editorialCard(tile: JsonObject): SourceFeedCard? {
        val tileId = tile.text("id") ?: return null
        val attributes = tile.child("attributes")
        val content = tile.relationship("contents").firstOrNull() ?: return null
        val contentAttributes = content.child("attributes")
        val banner = attributes.child("artwork")
            ?: contentAttributes.child("editorialArtwork").child("subscriptionHero")
            ?: contentAttributes.child("artwork")
        val card = AppleMusicFeedCards.recommendation(
            resource = content,
            coverUrl = AppleMusicFeedCards.templateUrl(banner, TILE_WIDTH_PX, TILE_HEIGHT_PX),
            reason = attributes.text("designBadge") ?: attributes.text("designTag"),
            tagline = contentAttributes.child("editorialNotes").text("short"),
        ) ?: return null
        return card.copy(id = tileId)
    }

    private fun musicShelf(node: JsonObject, usedIds: MutableSet<String>): SourceFeedSection? {
        val attributes = node.child("attributes")
        val title = attributes.text("name") ?: attributes.text("title").orEmpty()
        val nodeId = node.text("id") ?: return null
        val id = uniqueId(DISCOVER_SECTION_PREFIX + nodeId, usedIds)
        val section = when (attributes.text("editorialElementKind")) {
            ELEMENT_TILES -> musicTileSection(id, title, node)
            ELEMENT_CATEGORY_TILES -> categoryTilesSection(id, title, node)
            ELEMENT_SONGS -> songSection(id, title, node)
            ELEMENT_LINKS -> linksSection(id, title, node)
            ELEMENT_SHELF -> shelfSection(id, title, node)
            else -> null
        }
        if (section == null) {
            Timber.tag(TAG).d("music shelf %s skipped: shape not understood", nodeId)
        }
        return section
    }

    /** The playlist tile strip: square covers whose badge is the only label the payload prints. */
    private fun musicTileSection(id: String, title: String, node: JsonObject): SourceFeedSection? {
        val cards = node.relationship("children").mapNotNull { tile ->
            val content = tile.relationship("contents").firstOrNull() ?: return@mapNotNull null
            AppleMusicFeedCards.recommendation(
                resource = content,
                reason = tile.child("attributes").text("designBadge"),
            )
        }
        if (cards.isEmpty()) return null
        return SourceFeedSection(id, title, SourceFeedLayout.GRID, emptyList(), cards = cards)
    }

    /**
     * The seasonal category strip.
     *
     * These elements are doorways rather than resources, and their ids are literals ("1".."8"), so the
     * card is assembled from the element itself and its id is prefixed to stay unique on the page.
     */
    private fun categoryTilesSection(id: String, title: String, node: JsonObject): SourceFeedSection? {
        val cards = node.relationship("children").mapNotNull { tile ->
            val attributes = tile.child("attributes")
            val tileId = tile.text("id") ?: return@mapNotNull null
            val content = tile.relationship("contents").firstOrNull()
            val contentAttributes = content?.child("attributes")
            val contentType = content?.text("type")
            val link = AppleMusicFeedCards.httpsUrl(attributes.child("link").text("url"))
            val contentTarget = when {
                contentType == TYPE_CURATORS -> content?.let(AppleMusicFeedCards::curator)?.target
                contentType == TYPE_STATIONS -> content?.let(AppleMusicFeedCards::contentId)
                    ?.let { SourceFeedTarget.Station(it, stationStreamFormat(contentAttributes)) }
                else -> null
            }
            // A doorway with both a resource and a store page still prefers the resource the host can open.
            val target = contentTarget ?: link?.let(SourceFeedTarget::ExternalUrl) ?: return@mapNotNull null
            val name = attributes.text("designTag") ?: contentAttributes?.text("name") ?: return@mapNotNull null
            SourceFeedCard(
                id = CATEGORY_CARD_PREFIX + tileId,
                title = name,
                artworkUrl = AppleMusicFeedCards.templateUrl(
                    attributes.child("artwork") ?: contentAttributes?.child("artwork"),
                ),
                subtitle = contentAttributes?.text("showHostName").orEmpty(),
                target = target,
            )
        }
        if (cards.isEmpty()) return null
        return SourceFeedSection(id, title, SourceFeedLayout.GRID, emptyList(), cards = cards)
    }

    /** A song shelf stays a typed row list: cards would hide the artist line the rows already print. */
    private fun songSection(id: String, title: String, node: JsonObject): SourceFeedSection? {
        val items = mapper.items(node.relationship("contents")).distinctBy { it.ref }.take(MAX_SHELF_ITEMS)
        if (items.isEmpty()) return null
        return SourceFeedSection(id, title, SourceFeedLayout.TRACKS, items)
    }

    /**
     * The child nodes of one grouping tab.
     *
     * The radio grouping publishes the same page four times, once per audience; the subscriber variant is
     * the one the paid app shows, so it wins and the others are only fallbacks for a storefront that does
     * not serve it.
     */
    private suspend fun groupingChildren(
        name: String,
        tabOrder: List<String>,
        extra: Map<String, String> = emptyMap(),
    ): List<JsonObject> {
        val response = http.get(
            GROUPINGS_PATH.format(http.storefront()),
            EDITORIAL_PARAMS + mapOf("name" to name) + extra,
        )
        val grouping = response.children("data").firstOrNull()
            ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Apple Music returned no editorial grouping")
        val tabs = grouping.relationship("tabs")
        val ordered = tabOrder.mapNotNull { token ->
            tabs.firstOrNull { tab -> tab.child("attributes").text("token") == token }
        }
        // A grouping with no token on its tabs still has one tab worth reading.
        val tab = ordered.firstOrNull() ?: tabs.firstOrNull()
            ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Apple Music returned no editorial tab")
        return tab.relationship("children")
    }

    private fun radioShelf(node: JsonObject, usedIds: MutableSet<String>): SourceFeedSection? {
        val attributes = node.child("attributes")
        // Shelves name themselves inconsistently: `name` on most of them, `title` on the schedule shelves.
        val title = attributes.text("name") ?: attributes.text("title").orEmpty()
        val nodeId = node.text("id") ?: return null
        val id = uniqueId(RADIO_SECTION_PREFIX + nodeId, usedIds)
        val section = when (attributes.text("editorialElementKind")) {
            ELEMENT_TILES -> tilesSection(id, node)
            ELEMENT_ON_AIR -> onAirSection(id, title, node)
            ELEMENT_LINKS -> linksSection(id, title, node)
            ELEMENT_SHELF -> shelfSection(id, title, node)
            else -> null
        }
        if (section == null) {
            Timber.tag(TAG).d("radio shelf %s skipped: shape not understood", nodeId)
        }
        return section
    }

    /** Six square station logos with no caption: the host draws the artwork and nothing else. */
    private fun tilesSection(id: String, node: JsonObject): SourceFeedSection? {
        val cards = node.relationship("children").mapNotNull { tile ->
            tile.relationship("contents").firstOrNull()?.let(AppleMusicFeedCards::station)
        }
        if (cards.isEmpty()) return null
        return SourceFeedSection(id, "", SourceFeedLayout.TILES, emptyList(), cards = cards)
    }

    /**
     * The live stations, one wide card each.
     *
     * A live station publishes no `airTime` of its own: its schedule lives in `events`, and the entry that
     * covers the current hour also carries the show title and the one-line description the card prints.
     */
    private fun onAirSection(id: String, title: String, node: JsonObject): SourceFeedSection? {
        val now = Instant.now()
        val cards = node.relationship("children").mapNotNull { tile ->
            val station = tile.relationship("contents").firstOrNull() ?: return@mapNotNull null
            val stationId = AppleMusicFeedCards.contentId(station) ?: return@mapNotNull null
            val attributes = station.child("attributes")
            val stationName = attributes.text("name") ?: return@mapNotNull null
            val onAir = currentEvent(station, now).child("attributes")
            val notes = attributes.child("editorialNotes")
            SourceFeedCard(
                id = stationId,
                // A station that plays one continuous programme titles every event after itself.
                title = onAir.text("title")?.takeIf { it != stationName } ?: stationName,
                artworkUrl = AppleMusicFeedCards.templateUrl(attributes.child("artwork"), ON_AIR_ARTWORK_EDGE),
                iconUrl = AppleMusicFeedCards.templateUrl(tile.child("attributes").child("stationGlyph"), GLYPH_EDGE),
                target = SourceFeedTarget.Station(stationId, stream = true),
                detail = onAir.child("description").text("standard")
                    ?: notes.text("standard")
                    ?: notes.text("tagline")
                    ?: notes.text("short"),
                eyebrow = scheduleEyebrow(stationName, onAir),
            )
        }
        if (cards.isEmpty()) return null
        return SourceFeedSection(id, title, SourceFeedLayout.FEATURE, emptyList(), cards = cards)
    }

    /** "Apple Music 1 · 21:00–23:00", in the device's own zone, which is what the original app shows. */
    private fun scheduleEyebrow(stationName: String, event: JsonObject?): String {
        val start = clock(event.text("startTime")) ?: return stationName
        val end = clock(event.text("endTime")) ?: return stationName
        return "$stationName · $start–$end"
    }

    private fun clock(value: String?): String? = try {
        value?.let { Instant.parse(it).atZone(ZoneId.systemDefault()).format(CLOCK) }
    } catch (_: DateTimeParseException) {
        null
    }

    private fun currentEvent(station: JsonObject, now: Instant): JsonObject? {
        val events = station.relationship("events")
        val current = events.firstOrNull { event ->
            val start = instant(event.child("attributes").text("startTime"))
            val end = instant(event.child("attributes").text("endTime"))
            start != null && end != null && !now.isBefore(start) && now.isBefore(end)
        }
        return current ?: events.firstOrNull()
    }

    private fun instant(value: String?): Instant? = try {
        value?.let(Instant::parse)
    } catch (_: DateTimeParseException) {
        null
    }

    /**
     * The remaining shelves share one element kind and differ only in what they hold, so the resource type
     * of the contents decides both the card shape and the layout.
     */
    private fun shelfSection(id: String, title: String, node: JsonObject): SourceFeedSection? {
        val contents = node.relationship("contents")
        if (contents.isEmpty()) return null
        val type = contents.mapNotNull { it.text("type") }.distinct().singleOrNull()
        // The room behind "see all" is its own endpoint we do not walk yet, so the chevron reopens this shelf.
        val seeAll = if (node.relationship("room").isNotEmpty()) SourceFeedTarget.Shelf(id) else null
        val layout: SourceFeedLayout
        val cards: List<SourceFeedCard>
        when (type) {
            TYPE_STATIONS -> if (contents.any { it.child("attributes").child("airTime") != null }) {
                // An episode is scheduled at a fixed hour; a station that is not is a continuous stream.
                layout = SourceFeedLayout.ROWS
                cards = contents.mapNotNull(AppleMusicFeedCards::episode)
            } else {
                layout = SourceFeedLayout.GRID
                cards = contents.mapNotNull(AppleMusicFeedCards::station)
            }
            TYPE_MUSIC_VIDEOS -> {
                layout = SourceFeedLayout.WIDE
                cards = contents.mapNotNull(AppleMusicFeedCards::video)
            }
            TYPE_ALBUMS -> {
                layout = SourceFeedLayout.GRID
                cards = albumCards(contents, title)
            }
            TYPE_CURATORS -> {
                layout = SourceFeedLayout.GRID
                cards = contents.mapNotNull(AppleMusicFeedCards::curator)
            }
            TYPE_PLAYLISTS -> {
                layout = SourceFeedLayout.GRID
                cards = contents.mapNotNull { resource -> AppleMusicFeedCards.recommendation(resource) }
            }
            else -> {
                // A shelf that mixes albums and playlists has no single card shape, so each card is built
                // from its own resource; the grid is the only layout that holds every one of them.
                if (type != null) {
                    Timber.tag(TAG).d("shelf %s skipped: contents of %s", id, type)
                    return null
                }
                layout = SourceFeedLayout.GRID
                cards = contents.mapNotNull { resource -> AppleMusicFeedCards.recommendation(resource) }
            }
        }
        if (cards.isEmpty()) return null
        return SourceFeedSection(id, title, layout, emptyList(), cards = cards, seeAll = seeAll)
    }

    /**
     * The Sessions shelf prints "<artist> Sessions" over every cover, which the payload does not encode:
     * those albums are all titled "Sessions", so the shelf name has to supply the missing half.
     */
    private fun albumCards(contents: List<JsonObject>, shelfTitle: String): List<SourceFeedCard> {
        val sessions = shelfTitle.equals(SESSIONS_SHELF, ignoreCase = true)
        return contents.mapNotNull { album ->
            val artist = album.child("attributes").text("artistName")
            if (sessions && artist != null) {
                AppleMusicFeedCards.album(album, "$artist Sessions")
            } else {
                AppleMusicFeedCards.album(album)
            }
        }
    }

    /** The closing genre list: a label and a store link, no artwork. */
    private fun linksSection(id: String, title: String, node: JsonObject): SourceFeedSection? {
        val links = node.child("attributes")?.get("links")?.arrayOrNull()?.mapNotNull { it.objectOrNull() }.orEmpty()
        val cards = links.mapIndexedNotNull { index, link ->
            val label = link.text("label") ?: return@mapIndexedNotNull null
            AppleMusicFeedCards.link("$id-$index", label, link.text("url"))
        }
        if (cards.isEmpty()) return null
        return SourceFeedSection(id, title, SourceFeedLayout.LINKS, emptyList(), cards = cards)
    }

    /** A duplicate section id is a protocol error for the router, so repeats are disambiguated by position. */
    private fun uniqueId(base: String, usedIds: MutableSet<String>): String {
        var candidate = base
        var suffix = 1
        while (!usedIds.add(candidate)) {
            suffix += 1
            candidate = "$base-$suffix"
        }
        return candidate
    }

    private companion object {
        const val TAG = "AppleMusic"
        const val GROUPINGS_PATH = "/v1/editorial/%s/groupings"
        const val RADIO_NAME = "radio"
        const val BROWSE_NAME = "browse"
        const val MUSIC_NAME = "music"
        const val RADIO_SECTION_PREFIX = "radio-"
        const val DISCOVER_SECTION_PREFIX = "discover-"
        /** The category strip keys its elements "1".."8", so the card ids need their own prefix. */
        const val CATEGORY_CARD_PREFIX = "category-"
        const val ELEMENT_TILES = "316"
        const val ELEMENT_ON_AIR = "488"
        const val ELEMENT_SHELF = "326"
        const val ELEMENT_SONGS = "327"
        const val ELEMENT_CATEGORY_TILES = "385"
        const val ELEMENT_LINKS = "391"
        const val TYPE_STATIONS = "stations"
        const val TYPE_MUSIC_VIDEOS = "music-videos"
        const val TYPE_ALBUMS = "albums"
        const val TYPE_CURATORS = "apple-curators"
        const val TYPE_PLAYLISTS = "playlists"
        const val SESSIONS_SHELF = "Apple Music Sessions"
        /** The glyph is a 136x88 mark drawn at roughly 40dp; twice that is already sharp. */
        const val GLYPH_EDGE = 240
        /** The card crops a 4:1 cover down to 1.5:1, so the cover is fetched wide enough to stay sharp. */
        const val ON_AIR_ARTWORK_EDGE = 2400
        val RADIO_TAB_ORDER = listOf("subscriber", "nonsubscriber", "optout", "legacy")
        /** The browse and music groupings publish one untokened tab, so any tab is the right one. */
        val NO_TAB_ORDER = emptyList<String>()
        /** Without this a tile's playlist only carries its square cover, not the banner the tile shows. */
        val BROWSE_EXTEND = mapOf("extend" to "editorialArtwork")
        /** The discover tile is 16:9, so the banner is fetched at that shape and cropped by the server. */
        const val TILE_WIDTH_PX = 1280
        const val TILE_HEIGHT_PX = 720
        /** No shelf prints more than a row's worth of cards; the payloads ship exactly twenty. */
        const val MAX_SHELF_ITEMS = 30
        val CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

        /** Exactly what the web player sends; without `platform` the endpoint answers 400. */
        val EDITORIAL_PARAMS = mapOf(
            "platform" to "web",
            "omit[resource:artists]" to "autos",
            "relate[songs]" to "albums",
            "include[albums]" to "artists",
            "include[songs]" to "artists",
            "include[music-videos]" to "artists",
            "include[stations]" to "events,radio-show",
            "extend[station-events]" to "editorialVideo",
        )
    }
}
