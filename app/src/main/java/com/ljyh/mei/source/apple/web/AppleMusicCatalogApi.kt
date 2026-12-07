package com.ljyh.mei.source.apple.web

import com.google.gson.JsonObject
import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.ArtistRef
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
            http.get("/v1/catalog/$storefront/songs/$id", mapOf("include" to "artists,albums"))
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

    private suspend fun catalogAlbum(id: String): JsonObject {
        val storefront = http.storefront()
        return single(http.get("/v1/catalog/$storefront/albums/$id",
            mapOf("include" to "tracks,artists", "extend" to "editorialVideo")))
    }

    suspend fun artist(ref: ArtistRef): SourceArtistInfo {
        val id = resourceId(ref)
        val storefront = http.storefront()
        val body = http.get("/v1/catalog/$storefront/artists/$id", mapOf("include" to "albums"))
        return mapper.artist(single(body)) ?: throw unmappable("artist")
    }

    suspend fun artistTracks(ref: ArtistRef, page: PageRequest): SourcePage<Track> {
        val id = resourceId(ref)
        val storefront = http.storefront()
        val body = fetchPaged("/v1/catalog/$storefront/artists/$id/songs", page)
        return flatPage(body) { mapper.tracks(it) }
    }

    suspend fun artistAlbums(ref: ArtistRef, page: PageRequest): SourcePage<SourceAlbumInfo> {
        val id = resourceId(ref)
        val storefront = http.storefront()
        val body = fetchPaged("/v1/catalog/$storefront/artists/$id/albums", page)
        return flatPage(body) { mapper.albums(it) }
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
    ): JsonObject {
        val cursor = page.cursor
        if (cursor != null) return http.get(cursor)
        val window = mapOf("offset" to page.offset.toString(), "limit" to page.limit.toString())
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
