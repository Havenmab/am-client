package com.ljyh.mei.source.core

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.ArtistRef
import com.ljyh.mei.source.api.ContentType
import com.ljyh.mei.source.api.PageRequest
import com.ljyh.mei.source.api.PlaylistEditAction
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.SourceAlbum
import com.ljyh.mei.source.api.SourceAlbumInfo
import com.ljyh.mei.source.api.SourceArtist
import com.ljyh.mei.source.api.SourceArtistExpertise
import com.ljyh.mei.source.api.SourceArtistInfo
import com.ljyh.mei.source.api.SourceCategory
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
import com.ljyh.mei.source.api.type

/** Validates untrusted catalog values before the UI, database, or navigation can consume them. */
internal class SourceContentParser(
    private val providerId: String,
    private val playlistActions: Set<PlaylistEditAction>,
    private val features: Map<String, Set<String>> = emptyMap(),
    private val featureRoutes: Set<String> = emptySet(),
    private val resolveArtwork: suspend (String) -> String,
) {
    suspend fun track(value: JsonObject): Track {
        val artists = optionalArray(value, "artists", 50).map { element ->
            if (element.isJsonPrimitive) SourceArtist(string(element, 1000)) else {
                val artist = element.asJsonObject
                SourceArtist(text(artist, "name", 1000), optionalId(artist, "artistId")?.let { ArtistRef(providerId, it) })
            }
        }
        val album = value.get("album")?.takeUnless { it.isJsonNull }?.let { element ->
            if (element.isJsonPrimitive) SourceAlbum(string(element, 1000, allowEmpty = true)) else {
                val info = element.asJsonObject
                SourceAlbum(text(info, "title", 1000, allowEmpty = true), optionalId(info, "albumId")?.let { AlbumRef(providerId, it) })
            }
        } ?: SourceAlbum("")
        return Track(TrackRef(providerId, text(value, "trackId", 2048)), text(value, "title", 1000), artists, album,
            optionalLong(value, "durationMs") ?: 0L, artwork(value), optionalText(value, "isrc", 100),
            optionalText(value, "version", 1000), optionalBoolean(value, "explicit") ?: false,
            hasAlternateVersion = optionalBoolean(value, "hasAlternateVersion") ?: false)
    }

    suspend fun album(value: JsonObject): SourceAlbumInfo = SourceAlbumInfo(
        AlbumRef(providerId, text(value, "albumId", 2048)), text(value, "title", 1000), artwork(value),
        optionalArray(value, "artists", 50).map { element ->
            if (element.isJsonPrimitive) SourceArtist(string(element, 1000)) else {
                val artist = element.asJsonObject
                SourceArtist(text(artist, "name", 1000), optionalId(artist, "artistId")?.let { ArtistRef(providerId, it) })
            }
        }, count(value, "trackCount"), optionalText(value, "description", 10_000),
        value.get("publishedAtMs")?.takeUnless { it.isJsonNull }?.asLong?.also { if (it < 0) invalid() },
        supportsComments = optionalBoolean(value, "supportsComments") ?: false,
    )

    suspend fun artist(value: JsonObject): SourceArtistInfo = SourceArtistInfo(
        ArtistRef(providerId, text(value, "artistId", 2048)), text(value, "name", 1000), artwork(value), optionalText(value, "description", 10_000),
        optionalArray(value, "alternateNames", 20).map { string(it, 1000) },
        optionalInt(value, "trackCount"), optionalInt(value, "albumCount"), optionalInt(value, "musicVideoCount"),
        optionalArray(value, "identities", 50).map { string(it, 1000) },
        optionalArray(value, "expertise", 50).map { element ->
            val item = element.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
            SourceArtistExpertise(text(item, "name", 1000), optionalInt(item, "count"))
        },
        optionalArray(value, "translatedNames", 20).map { string(it, 1000) },
        optionalArray(value, "aliases", 50).map { string(it, 1000) },
    )

    private fun optionalInt(value: JsonObject, key: String): Int? = optionalLong(value, key)?.let {
        if (it > Int.MAX_VALUE) invalid()
        it.toInt()
    }

    suspend fun playlist(value: JsonObject): SourcePlaylist {
        val actions = optionalArray(value, "editableActions", PlaylistEditAction.entries.size).map { element ->
            PlaylistEditAction.entries.firstOrNull { it.wireName == string(element, 50) } ?: invalid()
        }.toSet()
        if (!playlistActions.containsAll(actions)) invalid()
        return SourcePlaylist(PlaylistRef(providerId, text(value, "playlistId", 2048)), text(value, "title", 1000), artwork(value),
            optionalText(value, "creatorName", 1000).orEmpty(), count(value, "trackCount"), optionalText(value, "description", 10_000), actions,
            optionalLong(value, "playCount"), optionalText(value, "subtitle", 1000),
            supportsComments = optionalBoolean(value, "supportsComments") ?: false)
    }

    suspend fun item(value: JsonObject, expected: ContentType? = null): SourceItem {
        val type = ContentType.entries.firstOrNull { it.wireName == text(value, "type", 30) } ?: invalid()
        if (expected != null && type != expected) invalid()
        val payload = value.get(type.wireName)?.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
        return when (type) {
            ContentType.TRACK -> SourceItem.TrackItem(track(payload))
            ContentType.PLAYLIST -> SourceItem.PlaylistItem(playlist(payload))
            ContentType.ALBUM -> SourceItem.AlbumItem(album(payload))
            ContentType.ARTIST -> SourceItem.ArtistItem(artist(payload))
        }
    }

    suspend fun feed(value: JsonObject, request: PageRequest = PageRequest()): SourceFeedPage {
        val sections = array(value, "sections", 30).map { element ->
            val section = element.asJsonObject
            val layout = SourceFeedLayout.entries.firstOrNull { it.name.equals(text(section, "layout", 30), true) } ?: invalid()
            val expected = when (layout) {
                SourceFeedLayout.PLAYLISTS -> ContentType.PLAYLIST
                SourceFeedLayout.TRACKS -> ContentType.TRACK
                SourceFeedLayout.ALBUMS -> ContentType.ALBUM
                SourceFeedLayout.ARTISTS -> ContentType.ARTIST
                else -> null
            }
            SourceFeedSection(text(section, "id", 2048), text(section, "title", 1000, allowEmpty = true), layout,
                array(section, "items", 100).map { item(it.asJsonObject, expected) },
                optionalArray(section, "cards", if (layout == SourceFeedLayout.HERO) 30 else 100)
                    .map { card(it.asJsonObject, layout, expected) }.also { cards ->
                        if (cards.isNotEmpty() && layout == SourceFeedLayout.TRACKS || cards.map { it.id }.distinct().size != cards.size) invalid()
                    },
                seeAll = section.get("seeAll")?.takeIf { it.isJsonObject }?.asJsonObject?.let(::targetOf),
                // The title thumbnail stays a remote URL: it is decoration, not a cover the cache mirrors.
                titleArtworkUrl = optionalText(section, "titleArtworkUrl", 8192).orEmpty(),
                titleReferencesItem = optionalBoolean(section, "titleReferencesItem") ?: false)
        }
        if (sections.map { it.id }.distinct().size != sections.size) invalid()
        val categories = optionalArray(value, "categories", 100).map { element ->
            val category = element.asJsonObject
            SourceCategory(text(category, "id", 2048), text(category, "title", 1000))
        }
        if (categories.map { it.id }.distinct().size != categories.size) invalid()
        val hasMore = optionalBoolean(value, "hasMore") ?: false
        val cursor = cursor(value)
        if (hasMore && (cursor == request.cursor || cursor == null && sections.isEmpty())) invalid()
        return SourceFeedPage(sections, categories, hasMore, cursor)
    }

    private suspend fun card(value: JsonObject, layout: SourceFeedLayout, expected: ContentType?): SourceFeedCard {
        val target = targetOf(value.get("target")?.takeIf { it.isJsonObject }?.asJsonObject ?: invalid())
        // Only the typed item shelves are restricted to a content target; the other layouts carry whatever
        // destination the source published (a station, an outside page).
        if (expected != null) {
            val ref = (target as? SourceFeedTarget.Content)?.ref ?: invalid()
            if (ref.type != expected) invalid()
        }
        val titleMaxLines = (optionalLong(value, "titleMaxLines") ?: 2L).also { if (it !in 1L..2L) invalid() }.toInt()
        return SourceFeedCard(text(value, "id", 2048), text(value, "title", 1000, allowEmpty = layout != SourceFeedLayout.HERO), artwork(value),
            optionalText(value, "subtitle", 1000).orEmpty(), artwork(value, "iconUrl"), target,
            optionalArray(value, "coverCaptions", 10).map { string(it, 1000, allowEmpty = true) },
            optionalText(value, "detail", 1000), titleMaxLines,
            optionalText(value, "eyebrow", 1000), optionalText(value, "tagline", 1000),
            optionalFloat(value, "artworkAspect"), motionUrl(value))
    }

    /** A clip is only ever fetched from an https page, so the payload cannot point one anywhere else. */
    private fun motionUrl(value: JsonObject): String? = optionalText(value, "motionUrl", 8192)?.takeIf { url ->
        val uri = try { java.net.URI(url) } catch (_: java.net.URISyntaxException) { invalid() }
        uri.scheme == "https" && !uri.host.isNullOrEmpty()
    }

    private fun targetOf(raw: JsonObject): SourceFeedTarget = when (text(raw, "kind", 30)) {
        "content" -> {
            val ref = raw.get("contentRef")?.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
            if (ref.has("providerId") && text(ref, "providerId", 2048) != providerId) invalid()
            val type = ContentType.entries.firstOrNull { it.wireName == text(ref, "type", 30) } ?: invalid()
            val key = text(ref, "contentId", 2048)
            SourceFeedTarget.Content(when (type) {
                ContentType.TRACK -> TrackRef(providerId, key)
                ContentType.ALBUM -> AlbumRef(providerId, key)
                ContentType.ARTIST -> ArtistRef(providerId, key)
                ContentType.PLAYLIST -> PlaylistRef(providerId, key)
            })
        }
        "route" -> {
            val route = text(raw, "route", 200).also { if (it !in featureRoutes) invalid() }
            val fields = parameters(raw)
            if (fields.size() > 10) invalid()
            SourceFeedTarget.Route(route, fields.entrySet().associate { (key, entry) ->
                if (!key.matches(Regex("[A-Za-z][A-Za-z0-9_]{0,39}")) || key == "providerId") invalid()
                key to string(entry, 2048, allowEmpty = true)
            })
        }
        "radio" -> {
            if ("personalRadio" !in features["discovery"].orEmpty()) invalid()
            val seeds = optionalArray(raw, "seedIds", 100).map { string(it, 2048) }
            if (seeds.distinct().size != seeds.size) invalid()
            val similar = optionalBoolean(raw, "similar") ?: false
            if (similar && seeds.isEmpty()) invalid()
            SourceFeedTarget.Radio(seeds, similar)
        }
        "queue" -> {
            val feature = text(raw, "feature", 80)
            val action = text(raw, "action", 80)
            if (action !in features[feature].orEmpty()) invalid()
            SourceFeedTarget.Queue(feature, action, parameters(raw))
        }
        "station" -> SourceFeedTarget.Station(text(raw, "stationId", 2048), optionalBoolean(raw, "stream"))
        "externalUrl" -> {
            val url = text(raw, "url", 8192)
            val uri = try { java.net.URI(url) } catch (_: java.net.URISyntaxException) { invalid() }
            if (uri.scheme != "https" || uri.host.isNullOrEmpty()) invalid()
            SourceFeedTarget.ExternalUrl(url)
        }
        "shelf" -> SourceFeedTarget.Shelf(text(raw, "sectionId", 2048))
        else -> invalid()
    }

    private fun parameters(value: JsonObject): JsonObject = value.get("parameters")?.takeUnless { it.isJsonNull }?.let {
        if (!it.isJsonObject || it.toString().length > 32_768 || it.asJsonObject.has("$" + "continuation")) invalid()
        it.asJsonObject.deepCopy()
    } ?: JsonObject()

    suspend fun <T> page(value: JsonObject, request: PageRequest, parse: suspend (JsonObject) -> T): SourcePage<T> {
        val values = array(value, "items", request.limit)
        val hasMore = optionalBoolean(value, "hasMore") ?: false
        val cursor = cursor(value)
        if (hasMore && (values.size() == 0 || cursor != null && cursor == request.cursor)) invalid()
        return SourcePage(values.map { parse(it.asJsonObject) }, hasMore, cursor)
    }

    fun boolean(value: JsonElement): Boolean = value.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean ?: invalid()

    private suspend fun artwork(value: JsonObject, key: String = "artworkUrl"): String {
        val url = optionalText(value, key, 8192).orEmpty()
        return if (url.isEmpty()) "" else resolveOptionalArtwork(url)
    }
    private suspend fun resolveOptionalArtwork(url: String): String = try {
        resolveArtwork(url)
    } catch (error: SourceException) {
        if (error.code in setOf(SourceErrorCode.NOT_FOUND, SourceErrorCode.NETWORK, SourceErrorCode.TIMEOUT)) ""
        else throw error
    }
    private fun cursor(value: JsonObject): String? = optionalText(value, "nextCursor", 4096)?.also { if (it.isEmpty()) invalid() }
    private fun count(value: JsonObject, key: String): Int = (optionalLong(value, key) ?: 0L).also { if (it > Int.MAX_VALUE) invalid() }.toInt()
    private fun optionalLong(value: JsonObject, key: String): Long? = value.get(key)?.takeUnless { it.isJsonNull }?.let {
        if (!it.isJsonPrimitive || !it.asJsonPrimitive.isNumber) invalid()
        try { it.asBigDecimal.toBigIntegerExact().longValueExact().also { number -> if (number < 0) invalid() } }
        catch (_: ArithmeticException) { invalid() }
    }
    private fun optionalBoolean(value: JsonObject, key: String): Boolean? = value.get(key)?.takeUnless { it.isJsonNull }?.let(::boolean)
    private fun optionalFloat(value: JsonObject, key: String): Float? = value.get(key)?.takeUnless { it.isJsonNull }?.let {
        if (!it.isJsonPrimitive || !it.asJsonPrimitive.isNumber) invalid()
        val number = it.asFloat
        if (!number.isFinite() || number < 0.1f || number > 10f) invalid()
        number
    }
    private fun text(value: JsonObject, key: String, max: Int, allowEmpty: Boolean = false): String = string(value.get(key) ?: invalid(), max, allowEmpty)
    private fun optionalText(value: JsonObject, key: String, max: Int): String? = value.get(key)?.takeUnless { it.isJsonNull }?.let { string(it, max, allowEmpty = true) }
    private fun optionalId(value: JsonObject, key: String): String? = optionalText(value, key, 2048)?.also { if (it.isBlank()) invalid() }
    private fun string(value: JsonElement, max: Int, allowEmpty: Boolean = false): String {
        if (!value.isJsonPrimitive || !value.asJsonPrimitive.isString) invalid()
        return value.asString.also { if (it.length > max || !allowEmpty && it.isBlank()) invalid() }
    }
    private fun array(value: JsonObject, key: String, max: Int): JsonArray =
        value.get(key)?.takeIf { it.isJsonArray }?.asJsonArray?.also { if (it.size() > max) invalid() } ?: invalid()
    private fun optionalArray(value: JsonObject, key: String, max: Int): JsonArray =
        if (value.get(key)?.isJsonNull != false) JsonArray() else array(value, key, max)
    private fun invalid(): Nothing = throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Source returned invalid data")
}
