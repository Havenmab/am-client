package com.ljyh.mei.source.apple.web

import com.google.gson.JsonObject
import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.ArtistRef
import com.ljyh.mei.source.api.AlbumShelfKind
import com.ljyh.mei.source.api.ArtistShelfKind
import com.ljyh.mei.source.api.SourceAlbumShelf
import com.ljyh.mei.source.api.SourceArtistShelf
import com.ljyh.mei.source.api.ContentRef
import com.ljyh.mei.source.api.ContentType
import com.ljyh.mei.source.api.PageRequest
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.SourceAlbumInfo
import com.ljyh.mei.source.api.SourceArtistInfo
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.SourcePage
import com.ljyh.mei.source.api.SourcePlaylist
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/**
 * Catalog reads over amp-api: search plus the four detail resources.
 *
 * A ref whose id is a library key ("p.…", "i.…") is served from /v1/me/library instead: the catalog
 * paths answer 404 for such a key, and a library row must still open.
 *
 * Only transport and paging live here; every payload shape is decoded by [AppleMusicMapper] so the
 * host never sees Apple's JSON (integration doc §5.3). Nothing is cached on purpose: M2 puts the small
 * cache above this class, and a second cache here would keep serving a page after sign-out.
 */
@Singleton
class AppleMusicCatalogApi @Inject constructor(
    private val http: AppleMusicHttp,
    private val mapper: AppleMusicMapper,
) {
    suspend fun search(query: String, type: ContentType, page: PageRequest): SourcePage<SourceItem> {
        // A blank term is answered locally: amp-api rejects it with a 400, which would reach the UI as
        // UNAVAILABLE, while "nothing typed yet" honestly has no results.
        val term = query.trim().take(MAX_TERM_CHARS)
        if (term.isEmpty()) return SourcePage(emptyList())
        val storefront = http.storefront()
        val group = type.searchGroup()
        val body = fetchPaged("/v1/catalog/$storefront/search", page, mapOf("term" to term, "types" to group))
        val bucket = body.child("results")?.child(group)
        // Search nests one group per requested type, so this page's `next` belongs to the group, not
        // to the body: reading it at the top level would always report "no more pages".
        val next = bucket.text("next")
        return SourcePage(searchItems(type, bucket.children("data")), hasMore = next != null, nextCursor = next)
    }

    suspend fun track(ref: TrackRef): Track? {
        val body = try {
            // An unusable ref is "no such song" as well: the seam allows null here, so only auth,
            // network and server trouble should reach the caller as an error.
            val id = resourceId(ref)
            if (isAppleLibraryKey(id)) return libraryTrack(ref, id)
            val storefront = http.storefront()
            http.get("/v1/catalog/$storefront/songs/$id", TRACK_INCLUDE)
        } catch (error: SourceException) {
            if (error.code == SourceErrorCode.NOT_FOUND) return null
            throw error
        }
        return body.children("data").firstOrNull()?.let { mapper.track(it) }
    }

    /**
     * The id a track plays under: a library key resolves through its library row to the catalog twin,
     * and null means the row has no twin to play.
     */
    suspend fun playableId(ref: TrackRef): String? {
        val id = resourceId(ref)
        if (!isAppleLibraryKey(id)) return id
        val row = try {
            libraryRow("/v1/me/library/songs/$id")
        } catch (error: SourceException) {
            if (error.code == SourceErrorCode.NOT_FOUND) return null
            throw error
        }
        return row.appleCatalogId()
    }

    /** A library song has no catalog row under its own key, so the library row itself is the answer. */
    private suspend fun libraryTrack(ref: TrackRef, id: String): Track? {
        val row = try {
            libraryRow("/v1/me/library/songs/$id")
        } catch (error: SourceException) {
            if (error.code == SourceErrorCode.NOT_FOUND) return null
            throw error
        }
        // The row itself never carries album/artist relationships; its catalog twin does, and the
        // player's "go to artist / album" menu needs those ids.
        val twin = row.appleCatalogId()
        if (twin != null) {
            val catalog = try {
                http.get("/v1/catalog/${http.storefront()}/songs/$twin", TRACK_INCLUDE)
            } catch (error: SourceException) {
                if (error.code != SourceErrorCode.NOT_FOUND) throw error
                null
            }
            catalog?.children("data")?.firstOrNull()?.let { mapper.track(it) }?.let { return it.copy(ref = ref) }
        }
        return mapper.track(row)?.copy(ref = ref)
    }

    suspend fun tracks(refs: List<TrackRef>): List<Track> {
        if (refs.isEmpty()) return emptyList()
        val ids = refs.asSequence()
            .filter { it.providerId == ProviderIds.APPLE_MUSIC }
            .map { it.contentId }
            .filter { isSafeId(it) && !isAppleLibraryKey(it) }
            .distinct()
            .toList()
        if (ids.isEmpty()) {
            // Refusing the whole batch over one stale id would empty the queue; the valid rows win.
            Timber.tag(TAG).d("batch songs request skipped: none of %d refs is a catalog id", refs.size)
            return emptyList()
        }
        val storefront = http.storefront()
        return ids.chunked(IDS_PER_REQUEST).flatMap { chunk ->
            // No `include` here: the batch endpoint is only verified with `ids`, and a rejected
            // parameter would fail the whole page instead of merely thinning the metadata.
            val body = http.get("/v1/catalog/$storefront/songs", mapOf("ids" to chunk.joinToString(",")))
            // Unknown ids are simply absent from the answer, so a batch never fails over one of them.
            mapper.tracks(body.children("data"))
        }
    }

    suspend fun album(ref: AlbumRef): SourceAlbumInfo {
        val id = resourceId(ref)
        if (isAppleLibraryKey(id)) {
            val row = libraryRow("/v1/me/library/albums/$id")
            // The catalog twin describes the same album with the track count its catalog tracks match;
            // a row without one is described by itself.
            val resource = row.appleCatalogId()?.let { twin -> catalogOrNull { catalogAlbum(twin) } } ?: row
            return mapper.album(resource)?.copy(ref = ref) ?: throw unmappable("album")
        }
        return mapper.album(catalogAlbum(id)) ?: throw unmappable("album")
    }

    /**
     * The album's other editions. The view never includes the album being asked about, and an album
     * without siblings answers 404 rather than an empty shelf — both are just "no other versions".
     * Its offset paging is unreliable, so the whole shelf is read in one page.
     */
    suspend fun albumVersions(ref: AlbumRef): List<SourceAlbumInfo> {
        // A library row is keyed by its own id; its catalog twin carries the view the page needs.
        val id = catalogAlbumId(resourceId(ref)) ?: return emptyList()
        val storefront = http.storefront()
        val body = try {
            http.get("/v1/catalog/$storefront/albums/$id", mapOf(
                "views" to "other-versions",
                "limit[view.other-versions]" to ARTIST_VIEW_PAGE_LIMIT.toString(),
            ))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SourceException) {
            if (error.code == SourceErrorCode.NOT_FOUND) return emptyList()
            throw error
        }
        val versions = mapper.albums(body.child("views").child("other-versions").children("data"))
        return versions.filterNot { it.ref.contentId == id }
    }

    suspend fun albumTracks(ref: AlbumRef, page: PageRequest): SourcePage<Track> {
        val id = resourceId(ref)
        if (isAppleLibraryKey(id)) {
            val catalogId = libraryRow("/v1/me/library/albums/$id").appleCatalogId()
            val body = catalogId?.let { twin ->
                catalogOrNull { fetchPaged("/v1/catalog/${http.storefront()}/albums/$twin/tracks", page) }
            } ?: fetchLibraryPaged("/v1/me/library/albums/$id/tracks", page)
            return flatPage(body) { mapper.tracks(it) }
        }
        val storefront = http.storefront()
        val body = fetchPaged("/v1/catalog/$storefront/albums/$id/tracks", page)
        return flatPage(body) { mapper.tracks(it) }
    }

    /**
     * An artist row the account follows is keyed by a library id, while every catalog path needs the
     * Adam id; the library row carries that identity. A row without a catalog twin has no artist page.
     */
    private suspend fun catalogArtistId(ref: ArtistRef): String {
        val id = resourceId(ref)
        if (!isAppleLibraryKey(id)) return id
        return libraryRow("/v1/me/library/artists/$id").appleCatalogId()
            ?: throw SourceException(SourceErrorCode.NOT_FOUND)
    }

    /** The catalog id an album page is read under; a library row answers its own twin. */
    private suspend fun catalogAlbumId(id: String): String? =
        if (isAppleLibraryKey(id)) libraryRow("/v1/me/library/albums/$id").appleCatalogId() else id

    private suspend fun catalogAlbum(id: String): JsonObject {
        val storefront = http.storefront()
        return single(http.get("/v1/catalog/$storefront/albums/$id",
            mapOf("include" to "tracks,artists", "extend" to "editorialVideo")))
    }

    suspend fun artist(ref: ArtistRef): SourceArtistInfo {
        val id = catalogArtistId(ref)
        val storefront = http.storefront()
        // No relationship is worth its ~80 KiB here: the artist page asks for shelves separately, and
        // amp-api never publishes a relationship total for a relationship to count rows by.
        val body = http.get(
            "/v1/catalog/$storefront/artists/$id",
            mapOf("extend" to "editorialArtwork,editorialVideo,hero"),
        )
        // The ref stays the one that was asked for: a library row opens under its own key.
        return mapper.artist(single(body))?.copy(ref = ref) ?: throw unmappable("artist")
    }

    /** amp-api answers 400 above ARTIST_SONGS_LIMIT; asking for the host page size fails the request. */
    suspend fun artistTracks(ref: ArtistRef, page: PageRequest): SourcePage<Track> {
        val id = catalogArtistId(ref)
        val storefront = http.storefront()
        val body = fetchPaged("/v1/catalog/$storefront/artists/$id/songs", page, maxLimit = ARTIST_SONGS_LIMIT)
        return flatPage(body) { mapper.tracks(it) }
    }

    suspend fun artistAlbums(ref: ArtistRef, page: PageRequest): SourcePage<SourceAlbumInfo> {
        val id = catalogArtistId(ref)
        val storefront = http.storefront()
        val body = fetchPaged("/v1/catalog/$storefront/artists/$id/albums", page, maxLimit = ARTIST_ALBUMS_LIMIT)
        return flatPage(body) { mapper.albums(it) }
    }

    /**
     * Every editorial shelf of an artist page in one request.
     *
     * amp-api exposes the page the client shows as `views` of the artist resource: one entry per shelf,
     * each with its own page size. A storefront without a shelf answers no `views` entry for it, so an
     * absent shelf is a normal answer rather than an error; only an unknown view name fails the request.
     * The page size has to be given per view, because a bare `limit` is rejected on this request.
     */
    suspend fun artistShelves(ref: ArtistRef): List<SourceArtistShelf> {
        val id = catalogArtistId(ref)
        val storefront = http.storefront()
        val params = buildMap {
            put("views", ARTIST_SHELF_VIEWS.joinToString(",") { it.second })
            ARTIST_SHELF_VIEWS.forEach { (_, view) ->
                put("limit[view.$view]", ARTIST_SHELF_LIMITS.getOrDefault(view, ARTIST_SHELF_LIMIT).toString())
            }
        }
        val views = single(http.get("/v1/catalog/$storefront/artists/$id", params)).child("views")
        return ARTIST_SHELF_VIEWS.mapNotNull { (kind, view) ->
            val shelf = views.child(view)
            // A shelf that comes back empty is one this artist does not have, so the page omits it.
            mapper.items(shelf.children("data")).takeIf { it.isNotEmpty() }
                ?.let { SourceArtistShelf(kind, it, hasMore = shelf.text("next") != null) }
        }
    }

    /**
     * One shelf of an artist page, paged: this is what the chevron on the page opens. The view names
     * match the ones [artistShelves] reads, so both surfaces always show the same set.
     */
    suspend fun artistWorks(
        ref: ArtistRef,
        kind: ArtistShelfKind,
        page: PageRequest,
    ): SourcePage<SourceItem> {
        val view = ARTIST_SHELF_VIEWS.firstOrNull { it.first == kind }?.second
            ?: throw SourceException(SourceErrorCode.UNSUPPORTED)
        // This endpoint pages by offset and refuses more than one row for a release view, so the
        // shelves that hold a single release have no list to open.
        if (view in ARTIST_SINGLE_ROW_VIEWS) throw SourceException(SourceErrorCode.UNSUPPORTED)
        val id = catalogArtistId(ref)
        val storefront = http.storefront()
        val body = try {
            fetchPaged("/v1/catalog/$storefront/artists/$id/view/$view", page,
                maxLimit = ARTIST_VIEW_PAGE_LIMIT)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SourceException) {
            // A view answers 404 both for "this artist has no such shelf" and for an offset past the
            // end, so an empty page is the honest answer and the page shows its empty state.
            if (error.code == SourceErrorCode.NOT_FOUND) return SourcePage(emptyList())
            throw error
        }
        // The pagination cursor is replayed verbatim by fetchPaged, but a view's `next` carries only
        // the offset: replaying it would drop this view's limit. The host re-requests by offset instead.
        return SourcePage(mapper.items(body.children("data")), hasMore = body.text("next") != null)
    }

    /**
     * The shelves under an album: its other editions, more by the artist, playlists it appears on and
     * related albums. One request covers all four; a storefront without a shelf simply omits the view.
     */
    suspend fun albumShelves(ref: AlbumRef): List<SourceAlbumShelf> {
        // Same as the versions shelf: a library row resolves to its catalog twin first.
        val id = catalogAlbumId(resourceId(ref)) ?: return emptyList()
        val storefront = http.storefront()
        val params = buildMap {
            put("views", ALBUM_SHELF_VIEWS.joinToString(",") { it.second })
            ALBUM_SHELF_VIEWS.forEach { (_, view) ->
                put("limit[view.$view]", ALBUM_SHELF_LIMIT.toString())
            }
        }
        val views = single(http.get("/v1/catalog/$storefront/albums/$id", params)).child("views")
        return ALBUM_SHELF_VIEWS.mapNotNull { (kind, view) ->
            val shelf = views.child(view)
            val items = mapper.items(shelf.children("data"))
            items.takeIf(List<SourceItem>::isNotEmpty)
                ?.let { SourceAlbumShelf(kind, it, hasMore = shelf.text("next") != null) }
        }
    }

    suspend fun playlist(ref: PlaylistRef): SourcePlaylist {
        val id = resourceId(ref)
        if (isAppleLibraryKey(id)) {
            val row = libraryRow("/v1/me/library/playlists/$id")
            return mapper.playlist(row)?.copy(ref = ref) ?: throw unmappable("playlist")
        }
        val storefront = http.storefront()
        val body = http.get("/v1/catalog/$storefront/playlists/$id", mapOf("extend" to "editorialVideo"))
        return mapper.playlist(single(body)) ?: throw unmappable("playlist")
    }

    suspend fun liked(refs: List<TrackRef>): Map<TrackRef, Boolean> = buildMap {
        for ((kind, tracks) in refs.distinct().groupBy { ratingKind(resourceId(it)) }) {
            for (batch in tracks.chunked(25)) {
                val response = http.get("/v1/me/ratings/$kind", mapOf("ids" to batch.joinToString(",") { it.trackId }))
                putAll(songRatings(batch, response))
            }
        }
    }

    suspend fun setLiked(ref: TrackRef, liked: Boolean) {
        val id = resourceId(ref)
        val path = "/v1/me/ratings/${ratingKind(id)}/$id"
        if (liked) {
            http.put(path, JsonObject().apply {
                addProperty("type", "rating")
                add("attributes", JsonObject().apply { addProperty("value", 1) })
            })
        } else {
            http.delete(path)
        }
    }

    suspend fun playlistTracks(ref: PlaylistRef, page: PageRequest): SourcePage<Track> {
        val id = resourceId(ref)
        val body = if (isAppleLibraryKey(id)) {
            fetchLibraryPaged("/v1/me/library/playlists/$id/tracks", page)
        } else {
            fetchPaged("/v1/catalog/${http.storefront()}/playlists/$id/tracks", page)
        }
        return flatPage(body) { rows ->
            // A playlist owned by the signed-in user interleaves library-songs with catalog songs, so
            // rows are classified by their own type instead of being assumed to be catalog songs.
            mapper.items(rows).filterIsInstance<SourceItem.TrackItem>().map { it.track }
        }
    }

    /**
     * A cursor is the `next` link of the previous page, replayed verbatim: it already carries the
     * term, type and offset that produced that page. Re-deriving them from offset arithmetic drifts as
     * soon as amp-api reorders or drops rows between two requests.
     */
    private suspend fun fetchPaged(
        path: String,
        page: PageRequest,
        params: Map<String, String> = emptyMap(),
        maxLimit: Int = Int.MAX_VALUE,
    ): JsonObject {
        val cursor = page.cursor
        if (cursor != null) return http.get(cursor)
        // Paging is driven by the offset the host accumulates from the rows it actually received, so
        // lowering a limit here only shrinks a page; it never skips rows.
        val window = mapOf(
            "offset" to page.offset.toString(),
            "limit" to page.limit.coerceAtMost(maxLimit).toString(),
        )
        return http.get(path, params + window)
    }

    /**
     * One library row, with its catalog twin when the endpoint honours `include=catalog`: an include the
     * endpoint rejects must not cost the row itself.
     */
    private suspend fun libraryRow(path: String): JsonObject = single(libraryBody(path, emptyMap()))

    private suspend fun fetchLibraryPaged(path: String, page: PageRequest): JsonObject {
        val cursor = page.cursor
        if (cursor != null) return http.get(cursor)
        val window = mapOf("offset" to page.offset.toString(), "limit" to page.limit.toString())
        return libraryBody(path, window)
    }

    private suspend fun libraryBody(path: String, params: Map<String, String>): JsonObject = try {
        http.get(path, params + LIBRARY_INCLUDE)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: SourceException) {
        if (error.code != SourceErrorCode.UNAVAILABLE) throw error
        Timber.tag(TAG).d("library include=catalog rejected, retrying bare (%s)", path)
        http.get(path, params)
    }

    /** A catalog read that answers "gone" instead of failing, for the twin a library row points at. */
    private suspend fun catalogOrNull(read: suspend () -> JsonObject): JsonObject? = try {
        read()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: SourceException) {
        if (error.code == SourceErrorCode.NOT_FOUND) null else throw error
    }

    /** Item-list endpoints answer `data` plus a top-level `next`; `next == null` means the last page. */
    private fun <T> flatPage(body: JsonObject, map: (List<JsonObject>) -> List<T>): SourcePage<T> {
        val next = body.text("next")
        return SourcePage(map(body.children("data")), hasMore = next != null, nextCursor = next)
    }

    private fun searchItems(type: ContentType, resources: List<JsonObject>): List<SourceItem> = when (type) {
        ContentType.TRACK -> mapper.tracks(resources).map { SourceItem.TrackItem(it) }
        ContentType.ALBUM -> mapper.albums(resources).map { SourceItem.AlbumItem(it) }
        ContentType.ARTIST -> mapper.artists(resources).map { SourceItem.ArtistItem(it) }
        ContentType.PLAYLIST -> mapper.playlists(resources).map { SourceItem.PlaylistItem(it) }
    }

    private fun ContentType.searchGroup(): String = when (this) {
        ContentType.TRACK -> "songs"
        ContentType.ALBUM -> "albums"
        ContentType.ARTIST -> "artists"
        ContentType.PLAYLIST -> "playlists"
    }

    /**
     * Single-resource endpoints answer one row in `data`. An empty list means the id is gone, and
     * throwing here keeps the host from mistaking "no album" for a successful empty response.
     */
    private fun single(body: JsonObject): JsonObject =
        body.children("data").firstOrNull() ?: throw SourceException(SourceErrorCode.NOT_FOUND)

    /** A resource that parsed but lost its id or title is upstream drift, not a missing resource. */
    private fun unmappable(kind: String): SourceException {
        Timber.tag(TAG).d("amp-api %s resource did not match the expected shape", kind)
        return SourceException(SourceErrorCode.INVALID_RESPONSE)
    }

    /**
     * Ids are interpolated into URL paths, so they are checked first: a slash or query mark smuggled
     * into a ref would otherwise redirect the request to a different endpoint.
     */
    private fun resourceId(ref: ContentRef): String {
        // Another provider's ref must never become an Apple URL; it would address an unrelated resource.
        if (ref.providerId != ProviderIds.APPLE_MUSIC) throw SourceException(SourceErrorCode.NOT_FOUND)
        return ref.contentId.takeIf { isSafeId(it) } ?: throw SourceException(SourceErrorCode.NOT_FOUND)
    }

    private fun isSafeId(value: String): Boolean =
        value.isNotEmpty() && value.length <= MAX_ID_LENGTH && value.all { isIdChar(it) }

    /** Covers numeric song/album/artist ids and prefixed ids (`pl.`/`p.`/`i.`), nothing else. */
    private fun isIdChar(char: Char): Boolean =
        char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char == '.' || char == '_' || char == '-'

    private companion object {
        const val TAG = "AppleMusic"

        /**
         * A song read only needs the album and artist ids the player's navigation menu opens; the
         * untrimmed includes carry about 100 KB of artwork and editorial notes per song.
         */
        val TRACK_INCLUDE = mapOf(
            "include" to "artists,albums",
            "fields[albums]" to "name",
            "fields[artists]" to "name",
        )

        /**
         * amp-api clamps an artist song list to 20 rows and answers 400 above it, so the host page size
         * is capped here instead of a rejected request turning into an empty "unavailable" page.
         */
        const val ARTIST_SONGS_LIMIT = 20
        const val ARTIST_ALBUMS_LIMIT = 30

        /** Shelf order of the original artist page, one view per shelf. */
        val ARTIST_SHELF_VIEWS = listOf(
            ArtistShelfKind.LATEST_RELEASE to "latest-release",
            ArtistShelfKind.TOP_SONGS to "top-songs",
            ArtistShelfKind.ESSENTIAL_ALBUMS to "featured-albums",
            ArtistShelfKind.ALBUMS to "full-albums",
            ArtistShelfKind.SINGLES_EPS to "singles",
            ArtistShelfKind.MUSIC_VIDEOS to "music-videos",
            ArtistShelfKind.LIVE_ALBUMS to "live-albums",
            ArtistShelfKind.COMPILATIONS to "compilation-albums",
            ArtistShelfKind.APPEARS_ON to "appears-on-albums",
            // "More To See" is the artist playlist shelf in the client; the view of the same name
            // answers uploaded videos and movies, which this host can neither render nor play.
            ArtistShelfKind.MORE_TO_SEE to "playlists",
            ArtistShelfKind.SIMILAR_ARTISTS to "similar-artists",
        )

        /**
         * Rows per shelf. The page shows 13 square cards and 10 videos, but a shelf is asked for more:
         * versions of one album collapse into one entry, so the cut has to happen after that merge.
         * latest-release refuses anything above 1 and fails the whole request.
         */
        const val ARTIST_SHELF_LIMIT = 24

        /** Album shelves, in the order the album page shows them. */
        val ALBUM_SHELF_VIEWS = listOf(
            AlbumShelfKind.OTHER_VERSIONS to "other-versions",
            AlbumShelfKind.MORE_BY_ARTIST to "more-by-artist",
            AlbumShelfKind.FEATURED_ON to "appears-on",
            AlbumShelfKind.YOU_MIGHT_ALSO_LIKE to "you-might-also-like",
        )
        const val ALBUM_SHELF_LIMIT = 20

        /** amp-api caps a single view page at 100 rows. */
        const val ARTIST_VIEW_PAGE_LIMIT = 100

        /** Release views hold exactly one row and answer 400 above it, so they have no list page. */
        val ARTIST_SINGLE_ROW_VIEWS = setOf("latest-release", "featured-release")
        val ARTIST_SHELF_LIMITS = mapOf(
            "latest-release" to 1,
            "top-songs" to 10,
            "featured-albums" to 12,
            "full-albums" to 40,
            "singles" to 40,
            "music-videos" to 12,
        )
        /** amp-api accepts a comma separated id list; small chunks keep the query string well bounded. */
        const val IDS_PER_REQUEST = 50
        const val MAX_ID_LENGTH = 128
        /**
         * Clamped below AppleMusicHttp's query-value limit: a pasted paragraph would otherwise turn
         * a plausible search into INVALID_RESPONSE, while no term this long changes the results.
         */
        const val MAX_TERM_CHARS = 200
        val LIBRARY_INCLUDE = mapOf("include" to "catalog")
    }
}

internal fun ratingKind(id: String) = if (isAppleLibraryKey(id)) "library-songs" else "songs"

internal fun songRatings(refs: List<TrackRef>, response: JsonObject): Map<TrackRef, Boolean> {
    val rows = response.get("data").arrayOrNull() ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE)
    val ratings = rows.associate { row ->
        val rating = row.objectOrNull()
        val id = rating.text("id") ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        val value = rating.child("attributes").doubleNumber("value")
        if (value != 1.0 && value != -1.0) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        id to (value == 1.0)
    }
    return refs.associateWith { ratings[it.trackId] == true }
}
