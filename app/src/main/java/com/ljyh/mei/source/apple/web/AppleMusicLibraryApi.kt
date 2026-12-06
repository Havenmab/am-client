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
import com.ljyh.mei.source.api.SourceFeedCard
import com.ljyh.mei.source.api.SourceFeedLayout
import com.ljyh.mei.source.api.SourceFeedPage
import com.ljyh.mei.source.api.SourceFeedSection
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.source.api.SourceItem
import com.ljyh.mei.source.api.SourcePage
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.type
import com.ljyh.mei.source.apple.AppleMusicSession
import com.ljyh.mei.source.apple.AppleMusicSessionState
import java.security.MessageDigest
import java.time.OffsetDateTime
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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
    private val session: AppleMusicSession,
    private val editorial: AppleMusicEditorialApi,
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
        val rows = response.children("data")
        val items = mapper.items(rows).filter { it.ref.type == collection.type }
        val next = response.text("next")
        // The catalog-id count says whether the page can open its rows through the catalog at all.
        Timber.tag(TAG).d("library %s: %d items, %d of %d rows carry a catalog id, next=%s",
            collection.operation, items.size, rows.count { it.appleCatalogId() != null }, rows.size, next != null)
        return SourcePage(items, hasMore = next != null, nextCursor = next)
    }

    /**
     * The three surfaces the web backend serves: recommendations, genres over charts, and the editorial
     * radio tab.
     *
     * [categoryId] is a catalog genre id on [FeedKind.DISCOVER] and is ignored elsewhere: the web
     * surface exposes no per-category variant of the home recommendations, and radio has one fixed tree.
     */
    suspend fun feed(kind: FeedKind, categoryId: String?, page: PageRequest): SourceFeedPage = when (kind) {
        FeedKind.HOME -> homeFeed(page)
        FeedKind.DISCOVER -> discoverFeed(categoryId, page)
        // The radio tree is curated per storefront and arrives whole, so it ignores the page window.
        FeedKind.RADIO -> editorial.radioFeed()
    }

    /**
     * Discover is the editorial strip over the storefront curated shelves.
     *
     * The curated shelves are best effort: a storefront that publishes no browse grouping, or a read that
     * fails, falls back to the charts, because a generic discover tab beats an error page. A genre
     * selection keeps that surface too, since it is the only part with a per-genre variant.
     */
    private suspend fun discoverFeed(categoryId: String?, page: PageRequest): SourceFeedPage = coroutineScope {
        val curated = if (page.offset == 0 && categoryId == null) async { discoverSections() } else null
        val sections = curated?.await().orEmpty()
        if (sections.isEmpty()) {
            chartFeed(DISCOVER_CHART_TYPES, DISCOVER_PREFIX, page, genreId = categoryId)
        } else {
            SourceFeedPage(sections)
        }
    }

    /**
     * The curated half of the discover page: the editorial strip, then the shelves of the music grouping.
     * A read that fails is logged once and leaves an empty list, which routes the caller to the charts.
     */
    private suspend fun discoverSections(): List<SourceFeedSection> = coroutineScope {
        val tiles = async { bestEffort<List<SourceFeedCard>>(emptyList()) { editorial.browseEditorialCards() } }
        val shelves = async { bestEffort<List<SourceFeedSection>>(emptyList()) { editorial.musicShelves() } }
        listOfNotNull(editorialSection(tiles.await())) + shelves.await()
    }

    /** The editorial strip prints no header of its own: the badge on each card is its only title. */
    private fun editorialSection(cards: List<SourceFeedCard>): SourceFeedSection? =
        cards.takeIf { it.isNotEmpty() }?.let {
            SourceFeedSection(DISCOVER_EDITORIAL_ID, "", SourceFeedLayout.EDITORIAL, emptyList(), cards = it)
        }

    private suspend fun <T> bestEffort(fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.tag(TAG).d("discover editorial unavailable (%s)", degradeReason(error))
        fallback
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

    /**
     * The home page is the listen-now variant of the recommendations feed.
     *
     * The bare request answers only thirteen summary groups; the listen-now view is the one the original
     * app shows, and it adds the featured, replay, mood and concerts shelves. It insists on a UTC offset
     * in +HH:MM form, so the device's own zone travels with every request.
     */
    private suspend fun recommendationFeed(page: PageRequest): SourceFeedPage {
        val response = page.cursor?.let { cursor -> http.get(cursor) }
            ?: http.get(RECOMMENDATIONS_PATH, recommendationParams(page))
        // Home is a curated single page: the host eagerly walks every page the feed advertises (up to ten
        // requests) before it shows anything, which is what made the first screen feel slow. One page of
        // thirty recommendations is the whole surface, so no cursor is advertised at all.
        return SourceFeedPage(recommendationSections(response))
    }

    private fun recommendationParams(page: PageRequest): Map<String, String> = mapOf(
        "platform" to PLATFORM_WEB,
        "name" to LISTEN_NOW,
        "timezone" to deviceUtcOffset(),
        "offset" to page.offset.toString(),
        "limit" to page.limit.toString(),
        // The seed of a "more like ..." shelf arrives inline, saving one catalog round trip per shelf.
        "include[personal-recommendation]" to PRIMARY_CONTENT,
        // Only this endpoint localizes its titles; the editorial pills come from the storefront editors.
        "l" to feedLanguage(),
        // Without this the featured shelf only carries each resource's own cover; with it every station,
        // playlist and album brings the tall artwork the shelf is designed around, and stations also bring
        // the moving version of it.
        "extend" to "$EDITORIAL_ARTWORK,$EDITORIAL_VIDEO",
    )

    /** This endpoint accepts only the +HH:MM form here; minutes or a zone name are rejected. */
    private fun deviceUtcOffset(): String {
        val totalSeconds = OffsetDateTime.now().offset.totalSeconds
        val absolute = kotlin.math.abs(totalSeconds)
        return String.format(
            Locale.ROOT,
            "%s%02d:%02d",
            if (totalSeconds < 0) "-" else "+",
            absolute / SECONDS_PER_HOUR,
            absolute % SECONDS_PER_HOUR / SECONDS_PER_MINUTE,
        )
    }

    /**
     * Each recommendation is one shelf: its own title plus whatever shape its contents imply.
     *
     * A shelf is never identified by position: the group count and order change between refreshes, so the
     * display kind and the resource kind decide the layout. A group that cannot be read is skipped, so one
     * drifting entry cannot blank the whole home screen.
     */
    private suspend fun recommendationSections(response: JsonObject): List<SourceFeedSection> {
        val groups = response.children("data")
        val seeds = recommendationSeeds(groups)
        val usedIds = mutableSetOf<String>()
        return groups.mapIndexedNotNull { index, group ->
            val title = group.child("attributes").child("title")
            val printedTitle = title.text("stringForDisplay") ?: return@mapIndexedNotNull null
            val contentIds = title.strings("contentIds")
            val seed = contentIds.firstNotNullOfOrNull { id -> seeds[id] }
            // The payload id is stable across refreshes; the index is only a last-resort discriminator.
            val baseId = "home-" + (group.text("id") ?: "rec-$index")
            homeSection(
                id = uniqueId(baseId, usedIds),
                title = seed?.name ?: printedTitle,
                seedArtwork = seed?.artworkUrl.orEmpty(),
                titleReferencesItem = contentIds.isNotEmpty(),
                group = group,
            )
        }
    }

    private fun homeSection(
        id: String,
        title: String,
        seedArtwork: String,
        titleReferencesItem: Boolean,
        group: JsonObject,
    ): SourceFeedSection? {
        val contents = group.relationship("contents")
        if (contents.isEmpty()) return null
        val attributes = group.child("attributes")
        val section = when {
            // The concerts shelf is a call to action, not a resource shelf, whatever its display kind says.
            attributes.text("kind") == KIND_CONCERTS -> concertSection(id, title, contents)
            attributes.child("display").text("kind") == DISPLAY_NOTES_HERO -> heroSection(id, title, contents)
            contents.any { it.text("type") == TYPE_STATIONS } -> cardSection(id, title, contents)
            else -> itemSection(id, title, contents)
        } ?: return null
        return section.copy(
            // Only a hasSeeAll shelf prints the chevron; the list behind it is this same shelf for now.
            seeAll = if (attributes.flag("hasSeeAll") == true) SourceFeedTarget.Shelf(id) else null,
            titleArtworkUrl = seedArtwork,
            titleReferencesItem = titleReferencesItem,
        )
    }

    /** The featured shelves print one tall card per resource, with the payload own label and blurb. */
    private fun heroSection(id: String, title: String, contents: List<JsonObject>): SourceFeedSection? {
        val cards = contents.mapNotNull { resource ->
            val meta = resource.child("meta")
            val attributes = resource.child("attributes")
            val editorial = heroArtwork(resource)
            val source = attributes.child("artwork")
            // The shelf is designed around the tall editorial image, so that wins whenever the source
            // published one. Without it a square cover stays whole on top of the card and the strip under
            // it is filled from its own bottom edge; a wide banner is cropped to the card's shape.
            val sourceAspect = AppleMusicFeedCards.aspectOf(source)
            val square = editorial == null && sourceAspect != null && sourceAspect in HERO_SQUARE_ASPECT
            val artwork = editorial ?: source
            AppleMusicFeedCards.recommendation(
                resource = resource,
                coverUrl = if (square) {
                    AppleMusicFeedCards.templateUrl(artwork, HERO_SQUARE_EDGE)
                } else {
                    AppleMusicFeedCards.templateUrl(artwork, HERO_CARD_WIDTH_PX, HERO_CARD_HEIGHT_PX)
                },
                aspect = if (square) 1f else HERO_CARD_ASPECT,
                motionUrl = if (square) null else attributes.child("editorialVideo")
                    .child("motionTallVideo3x4").text("video"),
                reason = meta.child("reason").text("stringForDisplay"),
                detail = meta.child("subtitle").text("stringForDisplay"),
            )
        }
        if (cards.isEmpty()) return null
        return SourceFeedSection(id, title, SourceFeedLayout.HERO, emptyList(), cards = cards)
    }

    /**
     * The tall editorial image the featured shelf is designed around, or null when the source published
     * none. Station and playlist covers are wide banners, and only this image has the card's shape.
     */
    private fun heroArtwork(resource: JsonObject): JsonObject? {
        val attributes = resource.child("attributes")
        val editorial = attributes.child("editorialArtwork")
        val motion = attributes.child("editorialVideo")
        return editorial?.get("superHeroTall").objectOrNull()
            ?: editorial?.get("staticDetailTall").objectOrNull()
            ?: motion?.get("motionTallVideo3x4").objectOrNull()?.child("previewFrame")
            ?: motion?.get("motionDetailTall").objectOrNull()?.child("previewFrame")
            ?: editorial?.get("superHeroWide").objectOrNull()
    }

    /**
     * A shelf holding stations cannot be a typed item shelf: AppleMusicMapper knows four resource kinds and
     * a station is none of them, so the whole shelf is published as cards and nothing is dropped.
     */
    private fun cardSection(id: String, title: String, contents: List<JsonObject>): SourceFeedSection? {
        val cards = contents.mapNotNull { resource -> AppleMusicFeedCards.recommendation(resource) }
        if (cards.isEmpty()) return null
        return SourceFeedSection(id, title, SourceFeedLayout.GRID, emptyList(), cards = cards)
    }

    /** The square shelves keep their item rows: cards would only rebuild what the mapper already knows. */
    private fun itemSection(id: String, title: String, contents: List<JsonObject>): SourceFeedSection? {
        val items = mapper.items(contents).distinctBy { it.ref }.take(MAX_SECTION_ITEMS)
        if (items.isEmpty()) return null
        return SourceFeedSection(id, title, layoutFor(items), items)
    }

    /**
     * The concerts shelf is one "Find Concerts Nearby" card with no playable resource, so the card opens the
     * concert page in the browser instead of pretending this source can play a concert.
     */
    private fun concertSection(id: String, title: String, contents: List<JsonObject>): SourceFeedSection? {
        val cards = contents.mapNotNull { item ->
            val attributes = item.child("attributes")
            val notes = attributes.child("editorialNotes")
            val artwork = attributes.child("editorialArtwork")
            val cardId = AppleMusicFeedCards.contentId(item) ?: return@mapNotNull null
            val url = AppleMusicFeedCards.httpsUrl(attributes.child("link").text("url")) ?: return@mapNotNull null
            SourceFeedCard(
                id = cardId,
                title = notes.text("name") ?: attributes.text("name") ?: return@mapNotNull null,
                artworkUrl = AppleMusicFeedCards.templateUrl(artwork?.get("subscriptionHero").objectOrNull()),
                iconUrl = AppleMusicFeedCards.templateUrl(artwork?.get("brandLogo").objectOrNull()),
                target = SourceFeedTarget.ExternalUrl(url),
                detail = notes.text("short"),
                eyebrow = notes.text("tagline"),
            )
        }
        if (cards.isEmpty()) return null
        return SourceFeedSection(id, title, SourceFeedLayout.FEATURE, emptyList(), cards = cards)
    }

    /**
     * The item a shelf title refers to ("more like ..."), keyed by content id.
     *
     * The listen-now request inlines it as primary-content, so this normally costs no extra request; a
     * storefront that does not inline it falls back to catalog lookups for the ids it could not answer.
     */
    private suspend fun recommendationSeeds(groups: List<JsonObject>): Map<String, FeedSeed> {
        val seeds = mutableMapOf<String, FeedSeed>()
        val unresolved = linkedSetOf<String>()
        for (group in groups) {
            val inline = group.relationship("primary-content")
            for (id in group.child("attributes").child("title").strings("contentIds")) {
                if (!isSafeCatalogId(id)) continue
                val seed = inline.firstOrNull { it.text("id") == id }?.let(::seedOf)
                if (seed != null) seeds[id] = seed else unresolved += id
            }
        }
        if (unresolved.isNotEmpty()) seeds.putAll(catalogSeeds(unresolved))
        return seeds
    }

    private fun seedOf(resource: JsonObject): FeedSeed? {
        val attributes = resource.child("attributes")
        return FeedSeed(attributes.text("name") ?: return null, attributes.artworkUrl())
    }

    /**
     * Best effort for a payload that does not inline the seed: an id does not encode its resource type, so
     * every candidate type is asked in turn and the loop stops once each id has an answer.
     */
    private suspend fun catalogSeeds(ids: Set<String>): Map<String, FeedSeed> {
        val resolved = mutableMapOf<String, FeedSeed>()
        val query = ids.joinToString(",")
        for (type in SEED_TYPES) {
            val response = try {
                http.get(CATALOG_IDS_PATH.format(http.storefront(), type), mapOf("ids" to query))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.tag(TAG).d("recommendation seed lookup %s failed (%s)", type, degradeReason(error))
                continue
            }
            response.children("data").forEach { resource ->
                val id = resource.text("id") ?: return@forEach
                if (id in ids) seedOf(resource)?.let { resolved[id] = it }
            }
            if (resolved.keys.containsAll(ids)) break
        }
        return resolved
    }

    /** The name and cover of the item a shelf title refers to. */
    private data class FeedSeed(val name: String, val artworkUrl: String)

    /**
     * Storefront charts, one section per requested resource type.
     *
     * Charts are a single fixed list per storefront, so a later offset returns nothing instead of repeating
     * the same rows forever. [genreId] narrows every section to one catalog genre.
     */
    private suspend fun chartFeed(
        types: List<ChartType>,
        prefix: String,
        page: PageRequest,
        genreId: String? = null,
    ): SourceFeedPage {
        if (page.offset > 0) return SourceFeedPage(emptyList())
        val storefront = http.storefront()
        val path = CHARTS_PATH.format(storefront)
        val params = mapOf("types" to types.joinToString(",") { it.wire }, "limit" to CHART_LIMIT)
        val genre = genreId?.takeIf(::isSafeCatalogId)
        val response = if (genre == null) http.get(path, params) else chartsForGenre(path, params, genre)
        return SourceFeedPage(chartSections(response.child("results"), types, prefix))
    }

    /**
     * The genre filter is undocumented on this endpoint, so it is tried first and never trusted: a
     * rejected parameter falls back to the bare charts request plus one log line, exactly the way
     * [libraryPage] treats `include=catalog`. Losing the filter must not cost the whole page.
     */
    private suspend fun chartsForGenre(path: String, params: Map<String, String>, genreId: String): JsonObject =
        try {
            http.get(path, params + ("genre" to genreId))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: SourceException) {
            Timber.tag(TAG).d("charts genre=%s rejected (%s), retrying bare", genreId, error.code.name)
            http.get(path, params)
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

    /**
     * A genre id ends up in a query value, so only the catalog id shape may travel: the check keeps a
     * hostile or drifting payload from injecting a second parameter.
     */
    private fun isSafeCatalogId(value: String): Boolean =
        value.isNotEmpty() && value.length <= MAX_ID_LENGTH && value.all { character -> isIdChar(character) }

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
        /** The listen-now view is the shelf set the original home page draws; the bare one loses nine. */
        const val LISTEN_NOW = "listen-now"
        /** The featured card is three units wide and four tall; a wider cover is cropped to that shape. */
        const val HERO_CARD_ASPECT = 0.75f
        const val HERO_CARD_WIDTH_PX = 900
        const val HERO_CARD_HEIGHT_PX = 1200
        const val HERO_SQUARE_EDGE = 1200
        val HERO_SQUARE_ASPECT = 0.9f..1.1f
        const val PLATFORM_WEB = "web"
        const val PRIMARY_CONTENT = "primary-content"
        const val EDITORIAL_ARTWORK = "editorialArtwork"
        const val EDITORIAL_VIDEO = "editorialVideo"
        const val KIND_CONCERTS = "concerts-for-you"
        const val DISPLAY_NOTES_HERO = "MusicNotesHeroShelf"
        const val TYPE_STATIONS = "stations"
        const val CATALOG_IDS_PATH = "/v1/catalog/%s/%s"
        const val SECONDS_PER_HOUR = 3600
        const val SECONDS_PER_MINUTE = 60
        const val HOME_PREFIX = "home"
        const val DISCOVER_PREFIX = "discover"
        /** The editorial strip is addressed by a fixed id: it has no payload id of its own. */
        const val DISCOVER_EDITORIAL_ID = "discover-editorial"
        const val HEX_DIGITS = "0123456789abcdef"
        const val MAX_ID_LENGTH = 128
        val LIBRARY_INCLUDE = mapOf("include" to "catalog")
        val PREVIEW_ASSET_SUFFIXES = listOf(".m4a", ".mp3", ".aac")
        /** A seed id does not name its resource type, so these are tried in order of likelihood. */
        val SEED_TYPES = listOf("albums", "playlists", "songs", "artists")
        val HOME_CHART_TYPES = listOf(ChartType.ALBUMS, ChartType.PLAYLISTS)
        val DISCOVER_CHART_TYPES = listOf(ChartType.ALBUMS, ChartType.PLAYLISTS, ChartType.SONGS)
    }
}
