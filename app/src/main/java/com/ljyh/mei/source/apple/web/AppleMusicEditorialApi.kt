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
class AppleMusicEditorialApi @Inject constructor(private val http: AppleMusicHttp) {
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
     * The child nodes of one grouping tab.
     *
     * The radio grouping publishes the same page four times, once per audience; the subscriber variant is
     * the one the paid app shows, so it wins and the others are only fallbacks for a storefront that does
     * not serve it.
     */
    private suspend fun groupingChildren(name: String, tabOrder: List<String>): List<JsonObject> {
        val response = http.get(
            GROUPINGS_PATH.format(http.storefront()),
            EDITORIAL_PARAMS + mapOf("name" to name),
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
                artworkUrl = AppleMusicFeedCards.templateUrl(attributes.child("artwork")),
                iconUrl = AppleMusicFeedCards.templateUrl(tile.child("attributes").child("stationGlyph"), GLYPH_EDGE),
                target = SourceFeedTarget.Station(stationId),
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
            else -> {
                Timber.tag(TAG).d("radio shelf %s skipped: contents of %s", id, type)
                return null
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
        const val RADIO_SECTION_PREFIX = "radio-"
        const val ELEMENT_TILES = "316"
        const val ELEMENT_ON_AIR = "488"
        const val ELEMENT_SHELF = "326"
        const val ELEMENT_LINKS = "391"
        const val TYPE_STATIONS = "stations"
        const val TYPE_MUSIC_VIDEOS = "music-videos"
        const val TYPE_ALBUMS = "albums"
        const val TYPE_CURATORS = "apple-curators"
        const val SESSIONS_SHELF = "Apple Music Sessions"
        /** The glyph is a 136x88 mark drawn at roughly 40dp; twice that is already sharp. */
        const val GLYPH_EDGE = 240
        val RADIO_TAB_ORDER = listOf("subscriber", "nonsubscriber", "optout", "legacy")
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
