package com.ljyh.mei.source.apple.web

import com.google.gson.JsonObject
import com.ljyh.mei.source.api.AudioResource
import com.ljyh.mei.source.api.CachePolicy
import com.ljyh.mei.source.api.ContentType
import com.ljyh.mei.source.api.FeedKind
import com.ljyh.mei.source.api.LibraryCollection
import com.ljyh.mei.source.api.PageRequest
import com.ljyh.mei.source.api.ProviderAccountId
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.ProviderInstanceId
import com.ljyh.mei.source.api.SourceAccount
import com.ljyh.mei.source.api.SourceAccountRef
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceFeedLayout
import com.ljyh.mei.source.api.SourceFeedPage
import com.ljyh.mei.source.api.SourceFeedSection
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.SourcePage
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.type
import com.ljyh.mei.source.apple.AppleMusicSessionState
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import timber.log.Timber

/**
 * The signed-in half of the web backend: library collections, the home/discover feeds, the account row
 * and preview playback.
 *
 * Everything here returns host-neutral models through [AppleMusicMapper]; the amp-api payload shape and
 * the credentials stay inside this package. [AppleMusicHttp] already turns transport failures into
 * [SourceException], so the codes this class adds only describe its own decisions (a payload it could
 * not read, a track with no preview asset).
 */
@Singleton
class AppleMusicLibraryApi @Inject constructor(
    private val http: AppleMusicHttp,
    private val mapper: AppleMusicMapper,
    private val session: WebAppleMusicSession,
) {
    /**
     * One page of a library collection.
     *
     * No sign-in check is needed here: [AppleMusicHttp] refuses a /v1/me/ path without a media-user-token
     * and reports [SourceErrorCode.AUTH_REQUIRED], and it maps 401/403 to [SourceErrorCode.AUTH_EXPIRED]
     * after one silent token refresh.
     */
    suspend fun library(collection: LibraryCollection, page: PageRequest): SourcePage<SourceItem> {
        val response = libraryPage(collection, page)
        // The router rejects a whole page when one item's type disagrees with the collection, so a stray
        // resource kind is dropped instead of failing every other row.
        val items = mapper.items(response.children("data")).filter { it.ref.type == collection.type }
        val next = response.text("next")
        Timber.tag(TAG).d("library %s: %d items, next=%s", collection.operation, items.size, next != null)
        return SourcePage(items, hasMore = next != null, nextCursor = next)
    }

    /**
     * Home and discover feeds; radio has no source yet.
     *
     * [categoryId] is ignored on purpose: the web surface exposes no per-category variant of these
     * feeds, and the host currently has no category selector to pass one from.
     */
    suspend fun feed(kind: FeedKind, categoryId: String?, page: PageRequest): SourceFeedPage = when (kind) {
        FeedKind.HOME -> homeFeed(page)
        FeedKind.DISCOVER -> chartFeed(DISCOVER_CHART_TYPES, DISCOVER_PREFIX, page)
        // No station surface is verified yet, so the host renders its own empty state for radio.
        FeedKind.RADIO -> SourceFeedPage(emptyList())
    }

    /**
     * The signed-in account, or null when there is no Apple Music session to describe.
     *
     * The account id handed to the host is a truncated SHA-256 of the account's own identifier: the host
     * keys caches and library mirrors on it, and it must not be able to read the Apple ID back out.
     *
     * The subscription block in `meta` is deliberately unused: the account still works without an active
     * subscription, and a membership label is host-visible copy that M5 owns.
     */
    suspend fun account(): SourceAccount? {
        val signedIn = session.current as? AppleMusicSessionState.SignedIn ?: return null
        // The account row only decorates the UI; a payload this endpoint does not serve must not turn a
        // whole page into an error, so only authentication failures are allowed to escape.
        val attributes = accountAttributes() ?: return null
        val username = attributes.text("username")
        val firstName = attributes.text("firstName")
        val lastName = attributes.text("lastName")
        // Names are optional in the payload, and the profile endpoint only answers a display name, so the
        // remaining candidates are tried in order of readability; a nameless account still gets a stable
        // id from its session revision.
        val displayName = listOfNotNull(firstName, lastName).joinToString(" ").ifBlank {
            username ?: attributes.text("name") ?: attributes.text("handle").orEmpty()
        }
        return SourceAccount(
            ref = SourceAccountRef(
                ProviderInstanceId(ProviderIds.APPLE_MUSIC),
                ProviderAccountId(stableAccountId(username ?: displayName.ifBlank { signedIn.revision })),
            ),
            displayName = displayName,
            // amp-api returns no avatar for the account resource, so the host keeps its own placeholder.
            avatarUrl = "",
            sessionRevision = signedIn.revision,
        )
    }

    /**
     * Some accounts answer /v1/me/account with 404, so the profile endpoint identifies them instead of
     * losing the whole account row. Authentication failures still propagate; anything else means the row
     * stays empty, because decoration must never fail the page around it.
     */
    private suspend fun accountAttributes(): JsonObject? = try {
        accountResource(ACCOUNT_PATH, mapOf("meta" to SUBSCRIPTION_META))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: SourceException) {
        if (error.code == SourceErrorCode.AUTH_REQUIRED || error.code == SourceErrorCode.AUTH_EXPIRED) throw error
        runCatching { accountResource(PROFILE_PATH, emptyMap()) }.getOrElse { cancelled ->
            if (cancelled is CancellationException) throw cancelled
            Timber.tag(TAG).d("account profile unavailable (%s)", degradeReason(cancelled as? Exception))
            null
        }
    }

    private suspend fun accountResource(path: String, params: Map<String, String>): JsonObject? =
        http.get(path, params).children("data").firstOrNull().child("attributes")

    /**
     * Only unencrypted preview assets are obtainable today, so "standard" is the only honest answer.
     * Full-track qualities arrive with the owner's DRM path (integration doc §7.4).
     */
    suspend fun availableQualities(ref: TrackRef): List<String> = listOf(PREVIEW_QUALITY)

    /**
     * Resolves the unencrypted 30 second preview of [ref].
     *
     * Apple publishes short preview assets on the catalog song resource, and only those are handed to
     * the host: full-length playback needs the project owner's CDM path. This method must therefore never
     * reach for Widevine/FairPlay keys or any decryption routine (integration doc §2, §7.2) — it reads one
     * public preview URL and nothing else.
     *
     * [quality] is ignored: one preview exists per song, so reporting the requested quality would claim a
     * fidelity this source cannot deliver. The resource reports what it really is, and the host shows that.
     * Progress jumps straight to 1.0 because no bytes are downloaded on this path.
     */
    suspend fun prepare(ref: TrackRef, quality: String, onProgress: (Float) -> Unit): AudioResource {
        val songId = catalogSongId(ref)
        val storefront = http.storefront()
        val response = http.get(CATALOG_SONG_PATH.format(storefront, songId))
        val song = response.children("data").firstOrNull()
            ?: throw SourceException(SourceErrorCode.NOT_FOUND, "Track is missing from the catalog")
        val previewUrl = previewAssetUrl(song)
            ?: throw SourceException(SourceErrorCode.UNAVAILABLE, "No unencrypted preview asset for this track")
        // The raw string is returned untouched: it carries the CDN signature, and re-encoding a signed
        // query string can invalidate it.
        onProgress(1f)
        Timber.tag(TAG).d("preview resolved for %s from %s", ref.trackId, previewUrl.toHttpUrlOrNull()?.host.orEmpty())
        return AudioResource(
            uri = previewUrl,
            quality = PREVIEW_QUALITY,
            contentId = ref.trackId,
            mimeType = PREVIEW_MIME_TYPE,
            cachePolicy = CachePolicy.ALLOW,
        )
    }

    /**
     * Home is a recommendations feed, and it degrades to the storefront charts when that feed cannot be
     * read: a setup whose recommendations are unavailable should still show something (integration doc §7.6).
     * A missing or expired session is not degraded, because charts would only hide the re-login prompt.
     */
    private suspend fun homeFeed(page: PageRequest): SourceFeedPage = try {
        val feed = recommendationFeed(page)
        if (feed.sections.isEmpty()) degradeToCharts(page, null) else feed
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: SourceException) {
        // Only a missing session is worth surfacing: charts are public, so an expired one would otherwise
        // look identical to a broken home page.
        if (error.code == SourceErrorCode.AUTH_REQUIRED) throw error
        degradeToCharts(page, error)
    } catch (error: Exception) {
        degradeToCharts(page, error)
    }

    private suspend fun degradeToCharts(page: PageRequest, cause: Exception?): SourceFeedPage {
        Timber.tag(TAG).d("home feed degraded to charts: %s", degradeReason(cause))
        return chartFeed(HOME_CHART_TYPES, HOME_PREFIX, page)
    }

    private fun degradeReason(cause: Exception?): String = when (cause) {
        null -> "empty recommendations"
        is SourceException -> cause.code.name
        else -> cause.javaClass.simpleName
    }

    private suspend fun recommendationFeed(page: PageRequest): SourceFeedPage {
        val response = page.cursor?.let { cursor -> http.get(cursor) }
            ?: http.get(
                RECOMMENDATIONS_PATH,
                mapOf("offset" to page.offset.toString(), "limit" to page.limit.toString()),
            )
        // Home is a curated single page: the host eagerly walks every page the feed advertises (up to ten
        // requests) before it shows anything, which is what made the first screen feel slow. One page of
        // thirty recommendations is the whole surface, so no cursor is advertised at all.
        return SourceFeedPage(recommendationSections(response))
    }

    /**
     * Each recommendation is one section: its own title plus whatever mixed resources its contents carry.
     * A recommendation that cannot be read is skipped rather than failing the page, so one malformed entry
     * cannot blank the whole home screen.
     */
    private fun recommendationSections(response: JsonObject): List<SourceFeedSection> {
        val usedIds = mutableSetOf<String>()
        return response.children("data").mapIndexedNotNull { index, recommendation ->
            val title = recommendation.child("attributes").text("title") ?: return@mapIndexedNotNull null
            val items = mapper.items(recommendation.relationship("contents"))
                .distinctBy { it.ref }
                .take(MAX_SECTION_ITEMS)
            if (items.isEmpty()) return@mapIndexedNotNull null
            // The payload id is stable across refreshes; the index is only a last-resort discriminator.
            val baseId = "home-" + (recommendation.text("id") ?: "rec-$index")
            SourceFeedSection(
                id = uniqueId(baseId, usedIds),
                title = title,
                layout = layoutFor(items),
                items = items,
            )
        }
    }

    /**
     * Storefront charts, one section per requested resource type.
     *
     * Charts are a single fixed list per storefront, so a later offset returns nothing instead of repeating
     * the same rows forever.
     */
    private suspend fun chartFeed(types: List<ChartType>, prefix: String, page: PageRequest): SourceFeedPage {
        if (page.offset > 0) return SourceFeedPage(emptyList())
        val storefront = http.storefront()
        val response = http.get(
            CHARTS_PATH.format(storefront),
            mapOf("types" to types.joinToString(",") { it.wire }, "limit" to CHART_LIMIT),
        )
        return SourceFeedPage(chartSections(response.child("results"), types, prefix))
    }

    private fun chartSections(results: JsonObject?, types: List<ChartType>, prefix: String): List<SourceFeedSection> {
        val usedIds = mutableSetOf<String>()
        return types.mapNotNull { type ->
            val charts = results?.get(type.wire).arrayOrNull()?.mapNotNull { it.objectOrNull() }.orEmpty()
            val items = mapper.items(charts.flatMap { chart -> chart.children("data") })
                .distinctBy { it.ref }
                .take(MAX_SECTION_ITEMS)
            if (items.isEmpty()) return@mapNotNull null
            // The chart's own name is the only title the payload offers; the fallback covers the case where
            // Apple drops it. These fallbacks are code-side copy because the fixed constructor has no
            // Context, so res/values/strings.xml is out of reach here — see the handoff note.
            val title = charts.firstNotNullOfOrNull { chart -> chart.text("name") } ?: type.fallbackTitle
            val slug = charts.firstNotNullOfOrNull { chart -> chart.text("chart") } ?: type.wire
            SourceFeedSection(
                id = uniqueId("$prefix-charts-${type.wire}-$slug", usedIds),
                title = title,
                layout = type.layout,
                items = items,
            )
        }
    }

    /**
     * A library row is identified by its own id ("i.…", "pl.…"), so `include=catalog` is what lets
     * [AppleMusicMapper] recover the Adam id the catalog endpoints need. It is an enrichment, not a
     * requirement: a rejected parameter must not cost the whole page, so the bare request runs once more.
     */
    private suspend fun libraryPage(collection: LibraryCollection, page: PageRequest): JsonObject {
        // A cursor returned as "next" already carries the query, so it replaces offset and limit.
        val cursor = page.cursor
        if (cursor != null) return http.get(cursor)
        val path = libraryPath(collection)
        val window = mapOf("offset" to page.offset.toString(), "limit" to page.limit.toString())
        return try {
            http.get(path, window + LIBRARY_INCLUDE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SourceException) {
            if (error.code != SourceErrorCode.UNAVAILABLE) throw error
            Timber.tag(TAG).d("library include=catalog rejected, retrying bare (%s)", collection.operation)
            http.get(path, window)
        }
    }

    private fun libraryPath(collection: LibraryCollection): String = when (collection) {
        LibraryCollection.LIKED_TRACKS -> "/v1/me/library/songs"
        LibraryCollection.SAVED_ALBUMS -> "/v1/me/library/albums"
        // amp-api serves created and saved playlists from one library endpoint and offers no server-side
        // split, so both collections page the same list; the host still needs the collection identity for
        // its own mirror.
        LibraryCollection.SAVED_PLAYLISTS, LibraryCollection.CREATED_PLAYLISTS -> "/v1/me/library/playlists"
        LibraryCollection.FOLLOWED_ARTISTS -> "/v1/me/library/artists"
    }

    /**
     * Mixed recommendation contents pick their layout from what they actually hold; a section that mixes
     * kinds has no single card shape, so it falls back to the grid.
     */
    private fun layoutFor(items: List<SourceItem>): SourceFeedLayout {
        val kind = items.map { it.ref.type }.distinct().singleOrNull() ?: return SourceFeedLayout.GRID
        return when (kind) {
            ContentType.TRACK -> SourceFeedLayout.TRACKS
            ContentType.ALBUM -> SourceFeedLayout.ALBUMS
            ContentType.PLAYLIST -> SourceFeedLayout.PLAYLISTS
            ContentType.ARTIST -> SourceFeedLayout.ARTISTS
        }
    }

    /**
     * A duplicate section id is a protocol error for the router, so repeated bases are disambiguated by
     * position instead of being dropped: the payload may legitimately surface the same chart twice.
     */
    private fun uniqueId(base: String, usedIds: MutableSet<String>): String {
        var candidate = base
        var suffix = 1
        while (!usedIds.add(candidate)) {
            suffix += 1
            candidate = "$base-$suffix"
        }
        return candidate
    }

    /**
     * The preview URL must be the https audio asset the host's own resource check accepts, otherwise the
     * resolver would reject the resource later with a message that hides the real cause.
     */
    private fun previewAssetUrl(song: JsonObject): String? {
        val url = song.child("attributes")?.get("previews").arrayOrNull()
            ?.mapNotNull { it.objectOrNull() }
            ?.firstOrNull()
            ?.text("url")
            ?: return null
        val asset = url.toHttpUrlOrNull() ?: return null
        val https = asset.scheme == HTTPS_SCHEME
        return url.takeIf { https && PREVIEW_ASSET_SUFFIXES.any { suffix -> asset.encodedPath.endsWith(suffix) } }
    }

    /**
     * Ids are interpolated into a URL path, so they are checked before they can become one: a slash or a
     * query mark smuggled into a ref would otherwise redirect the request to another endpoint. The shape
     * matches the ids [AppleMusicMapper] produces; anything else is a ref this source cannot serve.
     */
    private fun catalogSongId(ref: TrackRef): String {
        if (ref.providerId != ProviderIds.APPLE_MUSIC) throw SourceException(SourceErrorCode.NOT_FOUND)
        val id = ref.trackId
        val safe = id.isNotEmpty() && id.length <= MAX_ID_LENGTH && id.all { character -> isIdChar(character) }
        if (!safe) throw SourceException(SourceErrorCode.NOT_FOUND)
        return id
    }

    /** Covers numeric song ids and the prefixed library ids the mapper can hand back, nothing else. */
    private fun isIdChar(character: Char): Boolean =
        character in 'a'..'z' || character in 'A'..'Z' || character in '0'..'9' ||
            character == '.' || character == '_' || character == '-'

    private fun stableAccountId(seed: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
        val hex = buildString(digest.size * 2) {
            for (element in digest) {
                val value = element.toInt() and 0xFF
                append(HEX_DIGITS[value ushr 4])
                append(HEX_DIGITS[value and 0x0F])
            }
        }
        return hex.take(ACCOUNT_ID_LENGTH)
    }

    /** A catalog resource type and the section shape it maps to. */
    private enum class ChartType(val wire: String, val layout: SourceFeedLayout, val fallbackTitle: String) {
        ALBUMS("albums", SourceFeedLayout.ALBUMS, "Top Albums"),
        PLAYLISTS("playlists", SourceFeedLayout.PLAYLISTS, "Top Playlists"),
        SONGS("songs", SourceFeedLayout.TRACKS, "Top Songs"),
    }

    private companion object {
        const val TAG = "AppleMusic"
        const val RECOMMENDATIONS_PATH = "/v1/me/recommendations"
        const val ACCOUNT_PATH = "/v1/me/account"
        const val PROFILE_PATH = "/v1/me"
        const val CATALOG_SONG_PATH = "/v1/catalog/%s/songs/%s"
        const val CHARTS_PATH = "/v1/catalog/%s/charts"
        const val SUBSCRIPTION_META = "subscription"
        const val CHART_LIMIT = "10"
        const val PREVIEW_QUALITY = "standard"
        const val PREVIEW_MIME_TYPE = "audio/mp4"
        const val HTTPS_SCHEME = "https"
        const val ACCOUNT_ID_LENGTH = 16
        const val MAX_SECTION_ITEMS = 30
        const val HOME_PREFIX = "home"
        const val DISCOVER_PREFIX = "discover"
        const val HEX_DIGITS = "0123456789abcdef"
        const val MAX_ID_LENGTH = 128
        val LIBRARY_INCLUDE = mapOf("include" to "catalog")
        val PREVIEW_ASSET_SUFFIXES = listOf(".m4a", ".mp3", ".aac")
        val HOME_CHART_TYPES = listOf(ChartType.ALBUMS, ChartType.PLAYLISTS)
        val DISCOVER_CHART_TYPES = listOf(ChartType.ALBUMS, ChartType.PLAYLISTS, ChartType.SONGS)
    }
}
