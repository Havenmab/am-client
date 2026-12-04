package com.ljyh.mei.source.script

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.google.gson.JsonPrimitive
import com.ljyh.mei.data.model.Lyric
import com.ljyh.mei.source.api.*
import com.ljyh.mei.source.core.SourceContentParser
import com.ljyh.mei.source.lyrics.NeteaseCloudLyricClient
import com.ljyh.mei.source.shared.OnlineSessionState
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/** Cache refreshes can be retried while retaining the original private account owner. */
internal class SourceCatalogInvalidatedException(
    val retryContext: CoroutineContext = EmptyCoroutineContext,
) : CancellationException("Source catalog changed")

/** Only capability adapters and JSON values cross the isolated runtime boundary. */
internal class ScriptMusicProvider(
    val manifest: PluginManifest,
    private val directory: File,
    private val runtime: ScriptRuntime,
    enabled: Boolean,
    private val configurationSnapshot: Map<String, String>,
    private val isCurrent: () -> Boolean,
    private val config: () -> Map<String, String>,
    private val storage: () -> Map<String, String>,
    private val saveStorage: (Map<String, String>) -> Unit,
    private val onFailure: (SourceErrorCode) -> Unit,
    configurationVersion: Long,
    private val artworkDirectory: File = directory,
    private val coreExecutor: com.ljyh.mei.source.core.SourceFeatureExecutor? = null,
    private val coreHandler: SourceHostEffectHandler = SourceHostEffectHandler.Unsupported,
    private val artworkStore: SourceArtworkStore? = null,
    private val compatibilityTracks: CompatibilityTrackStore? = null,
    private val commitCompatibilityTracks: ((() -> Unit) -> Unit) = { it() },
    private val onDomainRequest: () -> Unit = {},
    private val useBundledNetEaseSession: Boolean = false,
    private val retireWebSession: () -> Unit = {},
) : MusicProvider, CatalogCapability, PlaybackCapability, LyricsCapability, ResourceValidationCapability,
    FeedCapability, TypedSearchCapability, AlbumCapability, ArtistCapability, PlaylistCapability,
    AccountCapability, LibraryCapability, LikeCapability, CollectionCapability, PlaylistEditCapability,
    SourceFeatureCapability, FeatureContribution, QualityCapability, AccountRevisionCapability, SourceLinkCapability, SourceFeatureContentCapability,
    AccountScopedLikeCapability, AccountScopedFeatureCapability, SourceCoreEffectCapability, BatchLikeCapability, BatchCatalogCapability,
    CatalogIndexCapability, OriginalTrackPlaybackCapability {
    override val id = manifest.providerId
    override val instanceId = ProviderInstanceId("script:${manifest.id}:default")
    override val displayName = manifest.name
    override val version = "${manifest.version}+$configurationVersion"
    override val capabilities = manifest.sourceCapabilities
    override val canSupplyFallback: Boolean = manifest.compatibility != "musicfree"
    override val originalTrackPlaybackOnly: Boolean = manifest.compatibility == "lx"
    override val supportsBatchTrackRequests: Boolean get() = "catalog.tracks" in manifest.capabilities
    override val featureRoutes = manifest.featureRoutes
    override val features = manifest.features
    override val linkHosts = manifest.linkHosts
    private val mutableLocalSession = if (useBundledNetEaseSession) {
        MutableStateFlow(BundledSourceProvisioner.sessionState(configurationSnapshot, storage()))
    } else null
    internal val localSession = mutableLocalSession?.asStateFlow()
    private val sessionRevision = MutableStateFlow(sessionFingerprint(storage()))
    private var accountGeneration = 0L
    private val catalog = runtime.catalogCache
    @Volatile private var catalogOwner = catalog.bind(instanceId.value, version, sessionRevision.value)
    override val accountRevision = sessionRevision.asStateFlow()
    override val feedKinds = FeedKind.entries.filter { it.operation in manifest.capabilities }.toSet()
    override val searchTypes = ContentType.entries.filter { it.wireName in manifest.searchTypes }.toSet()
    override val collections = LibraryCollection.entries.filter { it.operation in manifest.capabilities }.toSet()
    override val collectionTypes = ContentType.entries.filter { it.wireName in manifest.collectionTypes }.toSet()
    override val playlistEditActions = PlaylistEditAction.entries.filter { it.operation in manifest.capabilities }.toSet()
    override val canReadLikes get() = "track.liked" in manifest.capabilities
    override val canWriteLikes get() = "track.like" in manifest.capabilities
    override val canReadCollections get() = "collection.saved" in manifest.capabilities
    override val canWriteCollections get() = "collection.save" in manifest.capabilities
    @Volatile var enabled = enabled
        set(value) { field = value; if (!value) catalog.release(catalogOwner) }
    @Volatile var failed = false
        set(value) { field = value; if (value) catalog.release(catalogOwner) }
    override val status: SourceStatus get() = when {
        !enabled || !isCurrent() -> SourceStatus.DISABLED.also { catalog.release(catalogOwner) }
        !manifest.supported || !runtime.supported -> SourceStatus.INCOMPATIBLE
        failed -> SourceStatus.FAILED
        manifest.config.any { it.required && configurationSnapshot[it.key].isNullOrBlank() } -> SourceStatus.NEEDS_CONFIGURATION
        else -> SourceStatus.READY
    }
    internal fun platformConfiguration(): Map<String, String> {
        ensureCurrent()
        val verified = catalog.account(catalogOwner, ::ensureCurrent).second?.ref?.accountId?.value
        return config() + storage().filterKeys {
            it in setOf("cookie", "sessionType", "ursAppId", "deviceId", "sDeviceId", "musicA", "csrf")
        } + ("sdkInstance" to instanceId.value) + if (verified == null) emptyMap() else mapOf("userId" to verified)
    }
    @Volatile var requestedDomain: String? = null
        private set
    private val network = ScriptNetworkPolicy(
        manifest.permissions.network, manifest.permissions.nativeSdks, strictRedirects = manifest.compatibility != null,
        configuration = ::platformConfiguration,
        onMissingDomain = { host ->
            if (isCurrent() && requestedDomain != host) {
                requestedDomain = host
                onDomainRequest()
            }
        },
    )
    private val cloudLyrics by lazy { NeteaseCloudLyricClient(network) }

    internal suspend fun cloudLyric(songId: String, userId: String, revision: String?): Lyric? {
        if (localSession?.value?.authenticated != true) return null
        fun currentToken(): String? {
            ensureCurrent()
            if (status != SourceStatus.READY || sessionRevision.value != revision) return null
            return BundledSourceProvisioner.verifiedAccountToken(storage(), userId)
        }
        val token = currentToken() ?: return null
        return cloudLyrics.fetch(songId, userId, token) {
            if (currentToken() != token) throw CancellationException("Cloud lyric account changed")
        }
    }

    private val operations = Mutex()
    private val gson = Gson()
    private val parser = SourceContentParser(id, playlistEditActions, features, featureRoutes) { featureArtwork(it) }

    private class CatalogRead(val provider: ScriptMusicProvider, var owner: SourceCatalogCache.Owner, var generation: Long) :
        AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<CatalogRead>
    }
    private class InvocationOwner(val provider: ScriptMusicProvider, var owner: SourceCatalogCache.Owner) :
        AbstractCoroutineContextElement(Key) {
        companion object Key : CoroutineContext.Key<InvocationOwner>
    }

    private fun ensureCatalog(read: CatalogRead) {
        ensureCurrent()
        catalog.ensureOwner(read.owner) {
            if (catalogOwner !== read.owner || sessionRevision.value != read.owner.account) {
                throw CancellationException("Source catalog owner changed")
            }
            if (catalog.generation(read.owner) != read.generation) {
                throw SourceCatalogInvalidatedException(InvocationOwner(this, read.owner))
            }
        }
    }

    private suspend fun <T> catalogRead(block: suspend (CatalogRead) -> T): T {
        val inherited = currentCoroutineContext()[CatalogRead]?.takeIf { it.provider === this }
        if (inherited != null) {
            ensureCatalog(inherited)
            return block(inherited).also { ensureCatalog(inherited) }
        }
        val owner = catalogOwner
        val read = CatalogRead(this, owner, catalog.generation(owner))
        return withContext(read) { ensureCatalog(read); block(read).also { ensureCatalog(read) } }
    }

    private fun invalidateCatalog(read: CatalogRead? = null) {
        read?.let(::ensureCatalog)
        val owner = read?.owner ?: catalogOwner
        val generation = catalog.invalidateCatalog(owner) { ensureCurrent(); read?.let(::ensureCatalog) }
        if (read?.owner === owner) read.generation = generation
    }

    override suspend fun resolveLink(url: String): SourceLinkTarget? = validated {
        val uri = java.net.URI(url)
        if (uri.scheme !in setOf("https", "http") || uri.host?.lowercase() !in linkHosts || uri.userInfo != null || url.length > 8192) {
            throw SourceException(SourceErrorCode.UNSUPPORTED)
        }
        val result = invoke("links.resolve", JsonObject().apply { addProperty("url", url) })
        if (result.isJsonNull) return@validated null
        val value = result.asJsonObject
        if (value.has("contentRef")) {
            if (value.has("featureRoute")) invalid()
            val content = value.getAsJsonObject("contentRef")
            if (content.get("providerId")?.asString != id) invalid()
            val identity = content.get("contentId")?.asString ?: invalid()
            val ref = when (content.get("type")?.asString) {
                "track" -> TrackRef(id, identity)
                "album" -> AlbumRef(id, identity)
                "artist" -> ArtistRef(id, identity)
                "playlist" -> PlaylistRef(id, identity)
                else -> invalid()
            }
            SourceLinkTarget.Content(ref)
        } else {
            val route = value.get("featureRoute")?.asString?.takeIf { it in featureRoutes } ?: invalid()
            SourceLinkTarget.Feature(route, value.getAsJsonObject("parameters") ?: JsonObject())
        }
    }

    override suspend fun parseFeatureTrack(value: JsonObject): Track = validated { parser.track(value) }
    override suspend fun featureArtwork(url: String): String = validated {
        val artworkIdentity = artworkAccountIdentity()
        currentCoroutineContext()[InvocationOwner]?.takeIf { it.provider === this }?.let {
            catalog.ensureOwner(it.owner)
        }
        if (url.isNotBlank() && !SourceArtworkRegistry.isLegacy(url) && artworkStore?.owns(url) != true) {
            if (!canLoadArtwork(url)) return@validated ""
        }
        when {
            url.isBlank() -> ""
            SourceArtworkRegistry.isLegacy(url) -> SourceArtworkRegistry.resolve(url)
            artworkStore?.owns(url) == true -> artworkStore.acceptOwned(this, url)
            artworkStore != null -> artworkStore.register(this, url, artworkIdentity)
            else -> try { network.artwork(url, artworkDirectory) { ensureArtworkCurrent(artworkIdentity) } }
                catch (error: SourceException) {
                    if (error.code == SourceErrorCode.PERMISSION_DENIED) "" else throw error
                }
        }
    }

    internal fun artworkAccountIdentity(): String = sessionFingerprint(storage(), includeVersion = false) ?: "anonymous"
    internal fun ensureArtworkCurrent(identity: String) {
        ensureCurrent()
        if (status != SourceStatus.READY || artworkAccountIdentity() != identity) throw CancellationException("Source artwork owner changed")
    }
    internal fun validateArtworkUrl(url: String) { network.validateCandidateUrl(url) }

    private fun canLoadArtwork(url: String): Boolean = try {
        validateArtworkUrl(url)
        true
    } catch (error: SourceException) {
        if (error.code !in setOf(SourceErrorCode.PLUGIN, SourceErrorCode.PERMISSION_DENIED)) throw error
        false
    }
    internal suspend fun downloadArtwork(url: String, identity: String): String =
        network.artwork(url, artworkDirectory) { ensureArtworkCurrent(identity) }

    override suspend fun invokeFeature(feature: String, action: String, parameters: JsonObject): com.google.gson.JsonElement =
        invokeFeature(feature, action, parameters, sessionRevision.value, null)

    override suspend fun invokeFeature(feature: String, action: String, parameters: JsonObject,
        expectedAccountRevision: String?, onSessionCommitted: ((String?) -> Unit)?): com.google.gson.JsonElement = validated {
        if (action !in features[feature].orEmpty()) throw SourceException(SourceErrorCode.UNSUPPORTED)
        val readOnlyStorage = onSessionCommitted == null && action in manifest.concurrentReadFeatures[feature].orEmpty()
        val result = serialized(readOnlyStorage) {
            if (sessionRevision.value != expectedAccountRevision) throw CancellationException("Source account changed before feature operation")
            invokeLocked("feature.invoke", JsonObject().apply {
                addProperty("feature", feature); addProperty("action", action); add("parameters", parameters.deepCopy())
            }, onSessionCommitted, readOnlyStorage)
        }
        if (result.isJsonObject) {
            val response = result.asJsonObject
            if (response.has("hostEffect")) return@validated result
            if (response.get("status") == JsonPrimitive("failed")) {
                when (response.get("code")) {
                    JsonPrimitive(SourceErrorCode.AUTH_REQUIRED.name) -> throw SourceException(SourceErrorCode.AUTH_REQUIRED)
                    JsonPrimitive(SourceErrorCode.AUTH_EXPIRED.name) -> throw SourceException(SourceErrorCode.AUTH_EXPIRED)
                }
            }
        }
        sanitizeFeatureArtwork(result)
    }

    private suspend fun sanitizeFeatureArtwork(value: com.google.gson.JsonElement): com.google.gson.JsonElement {
        val revision = sessionRevision.value
        val imageKeys = setOf("avatarUrl", "backgroundUrl", "coverUrl", "picUrl", "artworkUrl", "avatarBadgeUrl", "imageUrl")
        suspend fun copy(element: com.google.gson.JsonElement, depth: Int = 0, membership: Boolean = false): com.google.gson.JsonElement {
            if (depth > 64) invalid()
            if (element.isJsonArray) return com.google.gson.JsonArray().apply { element.asJsonArray.forEach { add(copy(it, depth + 1)) } }
            if (!element.isJsonObject) return element.deepCopy()
            return JsonObject().apply { element.asJsonObject.entrySet().forEach { (key, child) ->
                val badgeIcon = membership && key == "iconUrl"
                if (badgeIcon && (!child.isJsonPrimitive || !child.asJsonPrimitive.isString || child.asString.length > 8192)) return@forEach
                if ((badgeIcon || key in imageKeys) && !child.isJsonNull) {
                    if (!child.isJsonPrimitive || !child.asJsonPrimitive.isString) invalid()
                    val url = child.asString
                    if (url.isBlank()) addProperty(key, "") else if (artworkStore != null) {
                        addProperty(key, featureArtwork(url))
                    } else {
                        if (!canLoadArtwork(url)) {
                            addProperty(key, "")
                            return@forEach
                        }
                        val handle = SourceArtworkRegistry.register("${instanceId.value}:$version:$revision", url) {
                            ensureCurrent()
                            if (sessionRevision.value != revision) throw CancellationException("Source account changed")
                            network.artwork(url, artworkDirectory) {
                                ensureCurrent()
                                if (sessionRevision.value != revision) throw CancellationException("Source account changed")
                            }
                        }
                        addProperty(key, handle)
                    }
                } else add(key, copy(child, depth + 1, membership = key == "membership"))
            } }
        }
        return copy(value)
    }

    override suspend fun availableQualities(ref: TrackRef): List<String> = validated {
        requireRef(ref)
        if ("playback.qualities" !in manifest.capabilities) return@validated emptyList()
        val collected = linkedSetOf<String>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        repeat(3) {
            val response = invoke("playback.qualities", refParams("trackId", ref).apply {
                cursor?.let { addProperty("cursor", it) }
            })
            val values = if (response.isJsonArray) response.asJsonArray else response.asJsonObject.getAsJsonArray("items") ?: invalid()
            if (values.size() > 32) invalid()
            values.forEach { value -> collected += value.asString.also { if (it.length !in 1..64) invalid() } }
            if (collected.size > 32) invalid()
            val next = if (response.isJsonArray) null else response.asJsonObject.get("nextCursor")?.takeUnless { it.isJsonNull }?.asString
            if (next == null) return@validated collected.toList()
            if (next.length !in 1..128 || !cursors.add(next)) invalid()
            cursor = next
        }
        invalid()
    }

    override suspend fun search(query: String, page: PageRequest): SourcePage<Track> = validated {
        if (manifest.apiVersion >= 2) {
            val result = search(query, ContentType.TRACK, page)
            return@validated SourcePage(result.items.map { (it as? SourceItem.TrackItem)?.track ?: invalid() }, result.hasMore, result.nextCursor)
        }
        val result = invoke("catalog.search", pageParams(page).apply { addProperty("query", query) }).asJsonObject
        val tracks = result.getAsJsonArray("items")?.take(page.limit)?.map { parseTrack(it.asJsonObject) }.orEmpty()
        SourcePage(tracks, result.get("hasMore")?.asBoolean ?: false)
    }

    override suspend fun search(query: String, type: ContentType, page: PageRequest): SourcePage<SourceItem> = validated {
        if (type !in searchTypes) throw SourceException(SourceErrorCode.UNSUPPORTED)
        if (manifest.compatibility == "musicfree") return@validated searchMusicFree(query, page)
        if (manifest.apiVersion == 1) {
            val result = search(query, page)
            return@validated SourcePage<SourceItem>(result.items.map { SourceItem.TrackItem(it) }, result.hasMore, result.nextCursor)
        }
        val result = invoke("catalog.search", pageParams(page).apply {
            addProperty("query", query)
            addProperty("type", type.wireName)
        }).asJsonObject
        parsePage(result, page) { parseItem(it, type) }
    }

    private suspend fun searchMusicFree(query: String, page: PageRequest): SourcePage<SourceItem> = catalogRead { read ->
        val store = compatibilityTracks ?: invalid()
        val start = page.cursor?.let { cursor ->
            val parts = cursor.split(':', limit = 2)
            val pageNumber = parts.getOrNull(0)?.toIntOrNull()?.takeIf { it in 1..10_000 } ?: invalid()
            val offset = parts.getOrNull(1)?.toIntOrNull()?.takeIf { it in 0..499 } ?: invalid()
            pageNumber to offset
        } ?: ((page.offset / page.limit + 1).coerceAtMost(10_000) to 0)
        val result = compatibilityCall("catalog.search", JsonObject().apply {
            addProperty("query", query.take(1_000))
            addProperty("page", start.first)
            addProperty("itemOffset", start.second)
            addProperty("limit", page.limit)
        }).takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
        val rows = result.get("items")?.takeIf { it.isJsonArray }?.asJsonArray ?: invalid()
        if (rows.size() > page.limit) invalid()
        val originals = LinkedHashMap<String, CompatibilityTrackStore.Stored>()
        val items = rows.mapNotNull { row ->
            val item = row.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
            val data = item.get("track")?.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
            val media = item.get("media")?.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
            val track = parseCatalogTrack(data)
            val stored = CompatibilityTrackStore.Stored(track.ref.trackId, data, media)
            if (originals.putIfAbsent(stored.trackId, stored) != null) return@mapNotNull null
            SourceItem.TrackItem(track)
        }
        withContext(Dispatchers.IO) {
            commitCompatibilityTracks { store.put(originals.values.toList()) { ensureCatalog(read) } }
        }
        catalog.putTracks(read.owner, items.map { it.track }) { ensureCatalog(read) }
        val next = if (result.get("hasMore")?.asBoolean == true) {
            val number = result.get("nextPage")?.asInt ?: invalid()
            val offset = result.get("nextItemOffset")?.asInt ?: invalid()
            val advances = number == start.first && offset > start.second || number == start.first + 1 && offset == 0
            if (!advances || offset !in 0..499 || number !in 1..10_000) invalid()
            "$number:$offset"
        } else null
        SourcePage(items, next != null, next)
    }

    override suspend fun getFeed(kind: FeedKind, categoryId: String?, page: PageRequest): SourceFeedPage = validated {
        parser.feed(invoke(kind.operation, pageParams(page).apply { categoryId?.let { addProperty("categoryId", it) } }).asJsonObject, page)
    }

    override suspend fun album(ref: AlbumRef): SourceAlbumInfo = validated {
        requireRef(ref)
        catalogRead { read ->
            (catalog.albumSnapshot(read.owner, ref.albumId) { ensureCatalog(read) } ?: loadAlbum(ref, read)).album
        }
    }
    override suspend fun albumTracks(ref: AlbumRef, page: PageRequest): SourcePage<Track> = validated {
        requireRef(ref)
        catalogRead { read ->
            if (page.refresh) invalidateCatalog(read)
            val snapshot = catalog.albumSnapshot(read.owner, ref.albumId) { ensureCatalog(read) }
                ?: if (page.refresh && "album.get" in manifest.capabilities) loadAlbum(ref, read, page.limit) else null
            snapshot?.ids?.let { indexedPage(it, page, read) } ?: cachedPage("album.tracks", ref.albumId, page, read) {
                parsePage(invoke("album.tracks", refParams("albumId", ref, page)).asJsonObject, page) {
                    SourceItem.TrackItem(parseCatalogTrack(it))
                }
            }.let { values -> SourcePage(values.items.map { (it as? SourceItem.TrackItem)?.track ?: invalid() }, values.hasMore, values.nextCursor) }
        }
    }
    override suspend fun artist(ref: ArtistRef): SourceArtistInfo = validated {
        requireRef(ref)
        parseArtist(invoke("artist.get", refParams("artistId", ref)).asJsonObject).also { if (it.ref != ref) invalid() }
    }
    override suspend fun artistTracks(ref: ArtistRef, page: PageRequest): SourcePage<Track> = trackPage("artist.tracks", "artistId", ref, page)
    override suspend fun artistAlbums(ref: ArtistRef, page: PageRequest): SourcePage<SourceAlbumInfo> = validated {
        requireRef(ref)
        parsePage(invoke("artist.albums", refParams("artistId", ref, page)).asJsonObject, page, ::parseAlbum)
    }
    override suspend fun playlist(ref: PlaylistRef): SourcePlaylist = validated {
        requireRef(ref)
        catalogRead { read ->
            val cached = catalog.snapshot(read.owner, ref.playlistId) { ensureCatalog(read) }
            val snapshot = cached ?: loadPlaylist(ref, read)
            snapshot.playlist
        }
    }
    override suspend fun playlistTracks(ref: PlaylistRef, page: PageRequest): SourcePage<Track> = validated {
        requireRef(ref)
        catalogRead { read ->
            if (page.refresh) invalidateCatalog(read)
            val cached = catalog.snapshot(read.owner, ref.playlistId) { ensureCatalog(read) }
            val snapshot = cached ?: if ("playlist.get" in manifest.capabilities)
                // The complete index is enough to hydrate the requested page through catalog.tracks.
                // Never couple the first page size to playlist metadata: large lists would make
                // the initial playlist.get response unnecessarily expensive and race the header load.
                loadPlaylist(ref, read, metadataLimit = 1) else null
            snapshot?.ids?.let { indexedPage(it, page, read) } ?: cachedPage("playlist.tracks", ref.playlistId, page, read) {
                parsePage(invoke("playlist.tracks", refParams("playlistId", ref, page)).asJsonObject, page) {
                    SourceItem.TrackItem(parseCatalogTrack(it))
                }
            }.let { values -> SourcePage(values.items.map { (it as? SourceItem.TrackItem)?.track ?: invalid() }, values.hasMore, values.nextCursor) }
        }
    }

    override suspend fun completeTrackIds(playlistId: String, collection: LibraryCollection?): SourceTrackIndex? = validated {
        catalogRead { read ->
            val snapshot = when (collection) {
                null -> {
                    val ref = PlaylistRef(id, playlistId).also(::requireRef)
                    catalog.snapshot(read.owner, playlistId) { ensureCatalog(read) }
                        ?: if ("playlist.get" in manifest.capabilities) loadPlaylist(ref, read, metadataLimit = 1) else return@catalogRead null
                }
                LibraryCollection.LIKED_TRACKS -> likedSnapshot(read, metadataLimit = 1) ?: return@catalogRead null
                else -> return@catalogRead null
            }
            snapshot.ids?.let { SourceTrackIndex(snapshot.playlist.ref.playlistId, it) }
        }
    }

    override suspend fun account(): SourceAccount? = validated {
        catalogRead { read ->
            val result = invoke("account.get", JsonObject())
            val account = if (result.isJsonNull) null else parser.account(result.asJsonObject, instanceId, version)
            catalog.putAccount(read.owner, account) { ensureCatalog(read) }
            account
        }
    }

    /** Web bridge metadata must never recursively launch another interactive host effect. */
    internal suspend fun accountWithoutEffects(expectedAccountRevision: String?): SourceAccount? = validated {
        val result = invokeCoreOperation("account.get", JsonObject(), expectedAccountRevision)
        if (result.isJsonObject && result.asJsonObject.has("hostEffect")) throw SourceException(SourceErrorCode.UNSUPPORTED)
        if (sessionRevision.value != expectedAccountRevision) throw CancellationException("Source account changed")
        (if (result.isJsonNull) null else parser.account(result.asJsonObject, instanceId, version)).also {
            catalog.putAccount(catalogOwner, it, ::ensureCurrent)
        }
    }
    override suspend fun library(collection: LibraryCollection, page: PageRequest): SourcePage<SourceItem> = validated {
        catalogRead { read ->
            if (page.refresh) invalidateCatalog(read)
            ensureVerifiedAccount(read)
            if (collection == LibraryCollection.LIKED_TRACKS) {
                val snapshot = likedSnapshot(read, page, if (page.offset == 0 && page.cursor == null) page.limit.coerceIn(1, 5000) else 1)
                if (snapshot?.ids != null) {
                    val values = indexedPage(snapshot.ids, page, read)
                    if (values != null) return@catalogRead SourcePage(values.items.map { SourceItem.TrackItem(it) }, values.hasMore, values.nextCursor)
                }
            }
            cachedPage(collection.operation, "", page, read) {
                ensureVerifiedAccount(read)
                parsePage(invoke(collection.operation, pageParams(page)).asJsonObject, page) { parseItem(it, collection.type) }
            }
        }
    }
    override suspend fun likedPlaylist(): SourcePlaylist? = validated {
        if (LibraryCollection.LIKED_TRACKS !in collections) return@validated null
        catalogRead { read -> likedSnapshot(read, metadataLimit = 1)?.playlist }
    }
    override suspend fun liked(ref: TrackRef): Boolean = validated {
        requireRef(ref)
        boolean(invoke("track.liked", refParams("trackId", ref)))
    }
    override suspend fun liked(refs: List<TrackRef>): Map<TrackRef, Boolean> = validated {
        if (refs.isEmpty()) return@validated emptyMap()
        if (refs.size > 100) invalid()
        refs.forEach(::requireRef)
        val unique = refs.distinct()
        val value = invoke("track.liked", JsonObject().apply {
            addProperty("trackId", unique.first().trackId)
            add("trackIds", com.google.gson.JsonArray().apply { unique.forEach { add(it.trackId) } })
        })
        if (value.isJsonPrimitive && value.asJsonPrimitive.isBoolean) {
            // API 1/2 sources that only implement a singular read retain their contract.
            return@validated unique.associateWith { ref -> if (ref == unique.first()) value.asBoolean else liked(ref) }
        }
        val rows = value.takeIf { it.isJsonObject }?.asJsonObject?.get("items")?.takeIf { it.isJsonArray }?.asJsonArray ?: invalid()
        if (rows.size() != unique.size) invalid()
        val result = linkedMapOf<TrackRef, Boolean>()
        rows.forEach { element ->
            val row = element.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
            val key = row.get("trackId")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: invalid()
            val ref = TrackRef(id, key)
            if (ref !in unique || result.put(ref, boolean(row.get("liked") ?: invalid())) != null) invalid()
        }
        result
    }
    override suspend fun setLiked(ref: TrackRef, liked: Boolean) = validated {
        requireRef(ref)
        confirm(invoke("track.like", refParams("trackId", ref).apply { addProperty("liked", liked) }))
    }
    override suspend fun setLiked(ref: TrackRef, liked: Boolean, expectedAccountRevision: String?) = validated {
        requireRef(ref)
        val parameters = refParams("trackId", ref).apply { addProperty("liked", liked) }
        if (coreExecutor != null) {
            confirm(coreExecutor.executeCore(this, "track.like", parameters, coreHandler, expectedAccountRevision))
        } else serialized {
            ensureCurrent()
            if (sessionRevision.value != expectedAccountRevision) {
                throw CancellationException("Source account changed before updating a favorite")
            }
            confirm(invokeLocked("track.like", parameters))
        }
    }
    override suspend fun saved(ref: ContentRef): Boolean = validated {
        requireCollectionRef(ref)
        boolean(invoke("collection.saved", collectionParams(ref)))
    }
    override suspend fun setSaved(ref: ContentRef, saved: Boolean) = validated {
        requireCollectionRef(ref)
        confirm(invoke("collection.save", collectionParams(ref).apply { addProperty("saved", saved) }))
    }
    override suspend fun createPlaylist(title: String, description: String?): SourcePlaylist = validated {
        requireTitle(title)
        parsePlaylist(invoke("playlist.create", JsonObject().apply {
            addProperty("title", title)
            description?.let { requireDescription(it); addProperty("description", it) }
        }).asJsonObject)
    }
    override suspend fun createPlaylist(title: String, description: String?, privacy: Boolean, type: String): SourcePlaylist = validated {
        requireTitle(title)
        if (type !in setOf("NORMAL", "VIDEO", "SHARED")) throw SourceException(SourceErrorCode.UNSUPPORTED)
        parsePlaylist(invoke("playlist.create", JsonObject().apply {
            addProperty("title", title); addProperty("privacy", privacy); addProperty("type", type)
            description?.let { requireDescription(it); addProperty("description", it) }
        }).asJsonObject)
    }
    override suspend fun updatePlaylist(ref: PlaylistRef, title: String?, description: String?) = validated {
        requireRef(ref)
        if (title == null && description == null) throw SourceException(SourceErrorCode.UNSUPPORTED)
        confirm(invoke("playlist.update", refParams("playlistId", ref).apply {
            title?.let { requireTitle(it); addProperty("title", it) }
            description?.let { requireDescription(it); addProperty("description", it) }
        }))
    }
    override suspend fun deletePlaylist(ref: PlaylistRef) = validated {
        requireRef(ref)
        confirm(invoke("playlist.delete", refParams("playlistId", ref)))
    }
    override suspend fun addTracks(ref: PlaylistRef, tracks: List<TrackRef>) = editTracks("playlist.addTracks", ref, tracks)
    override suspend fun removeTracks(ref: PlaylistRef, tracks: List<TrackRef>) = editTracks("playlist.removeTracks", ref, tracks)
    override suspend fun reorderTracks(ref: PlaylistRef, tracks: List<TrackRef>) = editTracks("playlist.reorderTracks", ref, tracks)

    private suspend fun parseCatalogTrack(value: JsonObject): Track {
        if (artworkStore != null) return parser.track(value)
        val lazyArtwork = SourceContentParser(id, playlistEditActions, features, featureRoutes) { url ->
            try {
                sanitizeFeatureArtwork(JsonObject().apply { addProperty("artworkUrl", url) })
                    .asJsonObject.get("artworkUrl").asString
            } catch (error: SourceException) {
                if (error.code == SourceErrorCode.PLUGIN) "" else throw error
            }
        }
        return lazyArtwork.track(value)
    }

    private suspend fun loadAlbum(ref: AlbumRef, read: CatalogRead, metadataLimit: Int = 30): SourceCatalogCache.AlbumSnapshot {
        val params = refParams("albumId", ref)
        val value = try {
            metadataResult("album.get", params, metadataLimit.coerceIn(1, 5000)).asJsonObject
        } catch (error: SourceResponseSizeException) {
            // Optional indexes must not make an otherwise usable legacy album unavailable.
            invoke("album.get", params.deepCopy().apply { addProperty("includeTracks", false) }).asJsonObject
        }
        val album = parseAlbum(value).also { if (it.ref != ref) invalid() }
        val canHydrate = "catalog.track" in manifest.capabilities
        val ids = if (canHydrate) catalogIds(value) else null
        if (ids != null && album.trackCount > ids.size) invalid()
        if (canHydrate) storeCatalogRows(value, ids, read)
        val snapshot = SourceCatalogCache.AlbumSnapshot(album, ids)
        catalog.putAlbumSnapshot(read.owner, snapshot) { ensureCatalog(read) }
        return snapshot
    }

    private suspend fun loadPlaylist(ref: PlaylistRef, read: CatalogRead, metadataLimit: Int = 1): SourceCatalogCache.Snapshot {
        val value = metadataResult("playlist.get", refParams("playlistId", ref), metadataLimit).asJsonObject
        if (value.get("playlistId")?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString != ref.playlistId) invalid()
        return storeSnapshot(value, read, metadataLimit)
    }

    private suspend fun metadataResult(operation: String, params: JsonObject, metadataLimit: Int): com.google.gson.JsonElement = try {
        invoke(operation, params.deepCopy().apply { addProperty("metadataLimit", metadataLimit) })
    } catch (error: SourceResponseSizeException) {
        if (metadataLimit == 1) throw error
        invoke(operation, params.deepCopy().apply { addProperty("metadataLimit", 1) })
    }

    private suspend fun storeSnapshot(value: JsonObject, read: CatalogRead, metadataLimit: Int): SourceCatalogCache.Snapshot {
        val playlist = parsePlaylist(value)
        val ids = catalogIds(value)
        storeCatalogRows(value, ids, read)
        val snapshot = SourceCatalogCache.Snapshot(playlist, ids, metadataLimit)
        catalog.putSnapshot(read.owner, snapshot) { ensureCatalog(read) }
        return snapshot
    }

    private fun catalogIds(value: JsonObject): List<TrackRef>? =
        value.get("trackIds")?.takeUnless { it.isJsonNull }?.let { rows ->
            if (!rows.isJsonArray || rows.asJsonArray.size() > 100_000) invalid()
            rows.asJsonArray.map { row ->
                if (!row.isJsonPrimitive || !row.asJsonPrimitive.isString) invalid()
                TrackRef(id, row.asString).also(::requireRef)
            }
        }

    private suspend fun storeCatalogRows(value: JsonObject, ids: List<TrackRef>?, read: CatalogRead) {
        val allowedIds = ids?.toHashSet()
        val rows = value.get("tracks")?.takeUnless { it.isJsonNull }
        if (rows != null && (!rows.isJsonArray || rows.asJsonArray.size() > 5000)) invalid()
        val tracks = rows?.asJsonArray?.mapNotNull { row ->
            ensureCatalog(read)
            try {
                if (!row.isJsonObject) null else parseCatalogTrack(row.asJsonObject).also { track ->
                    if (allowedIds != null && track.ref !in allowedIds) invalid()
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: SourceException) {
                if (error.code !in setOf(SourceErrorCode.INVALID_RESPONSE, SourceErrorCode.NOT_FOUND)) throw error
                null
            }
        }.orEmpty()
        catalog.putTracks(read.owner, tracks) { ensureCatalog(read) }
    }

    private suspend fun ensureVerifiedAccount(read: CatalogRead) {
        if (SourceCapability.ACCOUNT !in capabilities) return
        val (known, value) = catalog.account(read.owner) { ensureCatalog(read) }
        val account = if (known) value else account()
        if (account == null) throw SourceException(SourceErrorCode.AUTH_REQUIRED)
    }

    private suspend fun likedSnapshot(read: CatalogRead, page: PageRequest = PageRequest(), metadataLimit: Int = 30): SourceCatalogCache.Snapshot? {
        ensureVerifiedAccount(read)
        catalog.likedPlaylist(read.owner) { ensureCatalog(read) }?.let { playlistId ->
            catalog.snapshot(read.owner, playlistId) { ensureCatalog(read) }?.let { return it }
        }
        val key = SourceCatalogCache.PageKey(LibraryCollection.LIKED_TRACKS.operation, "", page.copy(refresh = false))
        if (catalog.page(read.owner, key) { ensureCatalog(read) } != null) return null
        val result = metadataResult(LibraryCollection.LIKED_TRACKS.operation, pageParams(page).apply { addProperty("metadataOnly", true) }, metadataLimit).asJsonObject
        if (result.has("items")) {
            val legacy = parsePage(result, page) { parseItem(it, ContentType.TRACK) }
            catalog.putPage(read.owner, key, legacy) { ensureCatalog(read) }
            return null
        }
        return storeSnapshot(result, read, metadataLimit).also { snapshot ->
            catalog.putLikedPlaylist(read.owner, snapshot.playlist.ref.playlistId) { ensureCatalog(read) }
        }
    }

    private suspend fun indexedPage(ids: List<TrackRef>, page: PageRequest, read: CatalogRead): SourcePage<Track>? {
        val offset = page.cursor?.toIntOrNull()?.takeIf { it >= 0 } ?: page.offset
        val end = (offset.toLong() + page.limit).coerceAtMost(ids.size.toLong()).toInt()
        if (offset > ids.size) return SourcePage(emptyList())
        val refs = ids.subList(offset, end)
        if ("catalog.track" !in manifest.capabilities && catalog.tracks(read.owner, refs) { ensureCatalog(read) }.size < refs.distinct().size) return null
        val tracks = getTracks(refs)
        ensureCatalog(read)
        return SourcePage(tracks, end < ids.size, if (end < ids.size) end.toString() else null)
    }

    private suspend fun cachedPage(operation: String, identity: String, page: PageRequest, read: CatalogRead,
        load: suspend () -> SourcePage<SourceItem>): SourcePage<SourceItem> {
        val key = SourceCatalogCache.PageKey(operation, identity, page.copy(refresh = false))
        return catalog.page(read.owner, key) { ensureCatalog(read) } ?: load().also { value ->
            catalog.putTracks(read.owner, value.items.mapNotNull { (it as? SourceItem.TrackItem)?.track }) { ensureCatalog(read) }
            catalog.putPage(read.owner, key, value) { ensureCatalog(read) }
        }
    }

    private suspend fun trackPage(operation: String, key: String, ref: ContentRef, page: PageRequest): SourcePage<Track> = validated {
        requireRef(ref)
        parsePage(invoke(operation, refParams(key, ref, page)).asJsonObject, page, ::parseTrack)
    }
    private suspend fun editTracks(operation: String, ref: PlaylistRef, tracks: List<TrackRef>) = validated {
        requireRef(ref)
        if (tracks.size > 1000) throw SourceException(SourceErrorCode.UNSUPPORTED)
        tracks.forEach(::requireRef)
        confirm(invoke(operation, refParams("playlistId", ref).apply { add("trackIds", gson.toJsonTree(tracks.map { it.trackId })) }))
    }

    override suspend fun getTrack(ref: TrackRef): Track? = validated {
        requireRef(ref)
        catalogRead { read ->
            catalog.tracks(read.owner, listOf(ref)) { ensureCatalog(read) }[ref] ?: fetchTrack(ref, read)
        }
    }

    internal suspend fun refreshTrackArtwork(
        ref: TrackRef,
        identity: String,
        revision: String?,
        isAvailable: (String) -> Boolean,
    ): String? = validated {
        requireRef(ref)
        if ("catalog.track" !in manifest.capabilities) return@validated null
        catalogRead { read ->
            if (read.owner.account != revision) throw CancellationException("Source artwork owner changed")
            ensureArtworkCurrent(identity)
            val cached = catalog.tracks(read.owner, listOf(ref)) { ensureCatalog(read) }[ref]?.artworkUrl
            cached?.takeIf(isAvailable) ?: fetchTrack(ref, read)?.artworkUrl?.takeIf(String::isNotBlank)
        }
    }

    private suspend fun fetchTrack(ref: TrackRef, read: CatalogRead): Track? {
        val owner = read.owner
        val result = if (manifest.compatibility == "musicfree") {
            withContext(Dispatchers.IO) { compatibilityTracks?.get(ref.trackId)?.track } ?: return null
        } else invoke("catalog.track", JsonObject().apply { addProperty("trackId", ref.trackId) })
        if (result.isJsonNull) return null
        // Parsing registers the cover for the current account, so validate ownership and the track first.
        catalog.ensureOwner(owner) { ensureCatalog(read) }
        val value = result.asJsonObject
        if (value.get("trackId")?.takeIf { it.isJsonPrimitive }?.asString != ref.trackId) invalid()
        return parseCatalogTrack(value).also {
            catalog.putTracks(read.owner, listOf(it)) { ensureCatalog(read) }
        }
    }

    override suspend fun getTracks(refs: List<TrackRef>): List<Track> = validated {
        refs.forEach(::requireRef)
        catalogRead { read ->
            val tracks = catalog.tracks(read.owner, refs) { ensureCatalog(read) }.toMutableMap()
            val missing = refs.distinct().filterNot(tracks::containsKey)
            if ("catalog.tracks" !in manifest.capabilities) {
                missing.mapNotNull { getTrack(it) }.forEach { tracks[it.ref] = it }
            } else missing.chunked(manifest.catalogBatchSize).forEach { batch ->
                val result = invoke("catalog.tracks", JsonObject().apply { add("trackIds", gson.toJsonTree(batch.map { it.trackId })) })
                if (!result.isJsonArray || result.asJsonArray.size() > batch.size) invalid()
                val requested = batch.toSet()
                val values = result.asJsonArray.map { value ->
                    if (!value.isJsonObject) invalid()
                    parseCatalogTrack(value.asJsonObject).also { if (it.ref !in requested) invalid() }
                }
                if (values.map { it.ref }.distinct().size != values.size) invalid()
                catalog.putTracks(read.owner, values) { ensureCatalog(read) }
                values.forEach { tracks[it.ref] = it }
            }
            refs.mapNotNull(tracks::get)
        }
    }

    override suspend fun resolve(ref: TrackRef, requestedQuality: String): AudioResource = validated {
        requireRef(ref)
        val result = if (manifest.compatibility == "musicfree") {
            val media = withContext(Dispatchers.IO) { compatibilityTracks?.get(ref.trackId)?.media }
                ?: throw SourceException(SourceErrorCode.NOT_FOUND)
            val value = compatibilityCall("playback.resolve", JsonObject().apply {
                add("media", media)
                addProperty("quality", requestedQuality)
            })
            if (value.isJsonNull) throw SourceException(SourceErrorCode.UNAVAILABLE)
            value.takeIf { it.isJsonObject }?.asJsonObject ?: invalid()
        } else playbackResponse(ref, requestedQuality)
        val quality = result.get("quality")?.asString?.takeIf { it.isNotBlank() && it.length <= 50 } ?: invalid()
        val headers = result.getAsJsonObject("headers")?.entrySet()?.associate { it.key to it.value.asString }.orEmpty()
        val uri = result.get("uri")?.asString ?: invalid()
        val resource = AudioResource(
            uri = if (manifest.compatibility == "musicfree") ScriptNetworkPolicy.compatibilityUrl(uri) else uri,
            quality = quality,
            headers = headers,
            expiresAtMs = result.get("expiresAtMs")?.takeUnless { it.isJsonNull }?.asLong,
            contentLength = result.get("contentLength")?.takeUnless { it.isJsonNull }?.asLong,
            contentId = result.get("contentId")?.takeUnless { it.isJsonNull }?.asString?.take(256),
            mimeType = result.get("mimeType")?.takeUnless { it.isJsonNull }?.asString?.take(100),
            cachePolicy = if (result.get("cachePolicy")?.asString == "NO_STORE") CachePolicy.NO_STORE else CachePolicy.ALLOW,
        )
        if (resource.expiresAtMs?.let { it <= System.currentTimeMillis() } == true || resource.contentLength?.let { it <= 0 } == true) invalid()
        registerAudio(resource)
    }

    // Older installations only recorded wy in the manifest. Inspect the installed bytes once
    // per provider revision to recover the actual platforms and supported quality ladders.
    private val lxCapabilitiesLock = Mutex()
    private var lxCapabilities: Map<String, Set<String>>? = null

    private suspend fun lxPlaybackQualities(): Map<String, Set<String>> = lxCapabilitiesLock.withLock {
        lxCapabilities ?: compatibilityCall("inspect", JsonObject()).asJsonObject.getAsJsonObject("qualities")
            .entrySet().associate { (platform, levels) -> platform to levels.asJsonArray.map { it.asString }.toSet() }
            .also { lxCapabilities = it }
    }

    override fun supportsOriginalTrack(ref: TrackRef): Boolean = originalTrackPlaybackOnly && when (ref.providerId) {
        ProviderIds.NETEASE -> ref.trackId.toLongOrNull()?.let { it > 0 } == true
        "qqmusic" -> ref.trackId.length <= 80 && ref.trackId.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
        else -> false
    }

    override suspend fun resolveOriginalTrack(
        track: Track,
        requestedQuality: String,
        acceptsResource: (AudioResource) -> Boolean,
    ): AudioResource = validated {
        if (!supportsOriginalTrack(track.ref) || track.durationMs <= 0) throw SourceException(SourceErrorCode.UNSUPPORTED)
        val levels = when (requestedQuality) {
            "standard", "128k" -> listOf("128k")
            "higher", "exhigh", "320k" -> listOf("320k", "128k")
            "lossless", "flac" -> listOf("flac", "320k", "128k")
            else -> listOf("flac24bit", "flac", "320k", "128k")
        }
        val capabilities = lxPlaybackQualities()
        val origin = if (track.ref.providerId == ProviderIds.NETEASE) "wy" else "tx"
        val attemptedUrls = mutableSetOf<String>()
        var failure: SourceException? = null
        for (platform in capabilities.keys.sortedBy { it != origin }) {
            val qualities = levels.filter { it in capabilities.getValue(platform) }
            if (qualities.isEmpty()) continue
            val candidates = try {
                LxPlaybackCatalog.candidates(track, platform)
            } catch (error: SourceException) {
                if (failure == null) failure = error
                continue
            }
            for (candidate in candidates) {
                for (quality in qualities) {
                    if (platform == "kg" && candidate.getAsJsonObject("_types")?.has(quality) != true) continue
                    try {
                        val result = compatibilityCall("playback.resolve", JsonObject().apply {
                            addProperty("platform", platform)
                            addProperty("quality", quality)
                            add("musicInfo", candidate)
                        })
                        val uri = result.takeIf { it.isJsonObject }?.asJsonObject?.get("uri")?.asString ?: continue
                        val url = ScriptNetworkPolicy.compatibilityUrl(uri)
                        if (!attemptedUrls.add(url)) continue
                        network.validateCandidateUrl(url)
                        val info = probeCompatibilityAudio(url, network, ::ensureCurrent) ?: continue
                        if (!info.matches(track.durationMs)) continue
                        val resource = AudioResource(url, info.quality, headers = mapOf("User-Agent" to LX_AUDIO_USER_AGENT),
                            contentLength = info.length, contentId = info.contentId, mimeType = info.format.sampleMimeType,
                            cachePolicy = CachePolicy.NO_STORE)
                        if (acceptsResource(resource)) {
                            return@validated registerAudio(resource, info.contentId)
                        }
                    } catch (error: SourceRuntimeUnavailableException) {
                        throw error
                    } catch (error: SourceException) {
                        failure = ScriptNetworkPolicy.preferredCompatibilityFailure(failure, error)
                    }
                }
            }
        }
        throw failure ?: SourceException(SourceErrorCode.UNAVAILABLE)
    }

    private suspend fun compatibilityCall(operation: String, parameters: JsonObject): com.google.gson.JsonElement =
        withContext(Dispatchers.IO) {
            ensureCurrent()
            if (status == SourceStatus.NEEDS_CONFIGURATION) throw SourceException(SourceErrorCode.AUTH_REQUIRED)
            if (status != SourceStatus.READY) throw SourceException(SourceErrorCode.UNAVAILABLE)
            val format = manifest.compatibility ?: throw SourceException(SourceErrorCode.UNSUPPORTED)
            val read = currentCoroutineContext()[CatalogRead]?.takeIf { it.provider === this@ScriptMusicProvider }
            val job = currentCoroutineContext()[kotlinx.coroutines.Job]
            val check = { job?.ensureActive(); ensureCurrent(); read?.let(::ensureCatalog); Unit }
            val fields = manifest.config.mapTo(hashSetOf()) { it.key }
            val variables = config().filterKeys { it in fields }
            if (format == "lx") parameters.addProperty("scriptName", manifest.name)
            runtime.invokeCompatibility(File(directory, manifest.entry).readText(), format, operation, parameters, variables,
                request = { network.deferredRequest(it, check) }, ensureCurrent = check).also { check() }
        }

    private fun registerAudio(resource: AudioResource, hostContentId: String? = null): AudioResource {
        ensureCurrent()
        val compatible = manifest.compatibility != null
        val identified = if (compatible) resource.copy(contentId = hostContentId ?: compatibilityContentId(resource)) else resource
        return try {
            ScriptAudioResources.register(manifest.id, identified, network, directory,
                isCurrent = if (compatible) ({ enabled && isCurrent() }) else null)
        }
        catch (error: SourceException) {
            // Rejected metadata never opens a connection. Keep other source operations usable;
            // a script that actively requests an undeclared host still fails at the network bridge.
            if (error.code == SourceErrorCode.PLUGIN) {
                throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Source returned an invalid audio resource")
            }
            throw error
        }
    }

    private fun compatibilityContentId(resource: AudioResource): String {
        val headers = resource.headers.entries.groupBy { it.key.lowercase(Locale.ROOT) }
        if (headers.values.any { it.size != 1 }) invalid()
        val fields = buildList {
            add(resource.uri)
            headers.toSortedMap().forEach { (key, entries) ->
                add(key)
                add(entries.single().value)
            }
        }
        val framed = fields.joinToString("") { "${it.length}:$it" }
        return MessageDigest.getInstance("SHA-256").digest(framed.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
    }

    private suspend fun playbackResponse(ref: TrackRef, quality: String): JsonObject {
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        repeat(3) {
            val result = invoke("playback.resolve", JsonObject().apply {
                addProperty("trackId", ref.trackId); addProperty("quality", quality)
                cursor?.let { addProperty("cursor", it) }
            }).asJsonObject
            if (result.has("uri")) return result
            val next = result.get("nextCursor")?.takeUnless { it.isJsonNull }?.asString ?: invalid()
            if (next.length !in 1..128 || !cursors.add(next)) invalid()
            cursor = next
        }
        invalid()
    }

    override suspend fun getLyrics(ref: TrackRef): SourceLyrics? = validated {
        requireRef(ref)
        val result = invoke("lyrics.get", JsonObject().apply { addProperty("trackId", ref.trackId) })
        if (result.isJsonNull) return@validated null
        val row = result.asJsonObject
        fun decodedQrc(field: String): String? {
            val encoded = row.get(field)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString ?: return null
            if (encoded.length !in 16..262144 || encoded.length % 16 != 0 || encoded.any { it.digitToIntOrNull(16) == null }) return null
            return com.ljyh.mei.utils.encrypt.QRCUtils.decodeLyric(encoded).takeIf(String::isNotBlank)
        }
        SourceLyrics(row.get("text")?.asString ?: invalid(), row.get("translation")?.asString, decodedQrc("encodedQrc"),
            row.get("romanization")?.asString ?: decodedQrc("encodedRomanization"))
    }

    override fun acceptsResource(resource: AudioResource): Boolean = ScriptAudioResources.isRegistered(resource.uri)

    private suspend fun <T> validated(block: suspend () -> T): T {
        val owner = currentCoroutineContext()[InvocationOwner]?.takeIf { it.provider === this }
            ?: return withContext(InvocationOwner(this, catalogOwner)) { validated(block) }
        return try {
            ensureCurrent()
            catalog.ensureOwner(owner.owner)
            block().also { ensureCurrent(); catalog.ensureOwner(owner.owner) }
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: SourceException) {
            ensureCurrent()
            network.reportMissingDomain(error)
            if (error.code == SourceErrorCode.AUTH_REQUIRED || error.code == SourceErrorCode.AUTH_EXPIRED) {
                catalog.ensureOwner(owner.owner) {
                    ensureCurrent()
                    if (catalogOwner !== owner.owner) throw CancellationException("Source account changed")
                }
                val read = currentCoroutineContext()[CatalogRead]?.takeIf { it.provider === this }
                invalidateCatalog(read)
                catalog.putAccount(owner.owner, null, ::ensureCurrent)
            }
            throw error
        } catch (_: Exception) {
            ensureCurrent()
            // A malformed operation result does not revoke unrelated provider capabilities.
            invalid()
        }
    }

    private suspend fun invoke(operation: String, params: JsonObject): com.google.gson.JsonElement {
        val read = currentCoroutineContext()[CatalogRead]?.takeIf { it.provider === this }
        read?.let(::ensureCatalog)
        val pin = kotlinx.coroutines.currentCoroutineContext()[com.ljyh.mei.source.core.SourceMutationContext]?.owner
        if (pin != null && (pin.provider !== this || pin.version != version)) throw CancellationException("Source mutation owner changed")
        val revision = if (pin != null) pin.revision else read?.owner?.account ?: sessionRevision.value
        val readOnlyStorage = isConcurrentRead(operation)
        return coreExecutor?.executeCore(this, operation, params, coreHandler, revision) ?: serialized(readOnlyStorage) {
            read?.let(::ensureCatalog)
            if (sessionRevision.value != revision) throw CancellationException("Source account changed before core operation")
            invokeLocked(operation, params, readOnlyStorage = readOnlyStorage)
        }
    }

    override suspend fun invokeCoreOperation(operation: String, parameters: JsonObject,
        expectedAccountRevision: String?): com.google.gson.JsonElement = serialized(isConcurrentRead(operation)) {
        if (operation == "feature.invoke") throw SourceException(SourceErrorCode.UNSUPPORTED)
        if (sessionRevision.value != expectedAccountRevision) throw CancellationException("Source account changed before core operation")
        invokeLocked(operation, parameters, readOnlyStorage = isConcurrentRead(operation))
    }

    private fun isConcurrentRead(operation: String): Boolean = operation in manifest.concurrentReadOperations ||
        !manifest.permissions.storage && operation in PluginManifest.CONCURRENT_READ_OPERATIONS

    private suspend fun <T> serialized(readOnlyStorage: Boolean = false, block: suspend () -> T): T = withContext(Dispatchers.IO) {
        try {
            if (readOnlyStorage) withTimeout(20_000) { block() }
            else operations.withScriptOperationTimeout(20_000, block)
        }
        catch (_: TimeoutCancellationException) {
            currentCoroutineContext().ensureActive()
            ensureCurrent()
            throw SourceException(SourceErrorCode.TIMEOUT)
        }
    }

    private suspend fun invokeLocked(operation: String, params: JsonObject,
        onSessionCommitted: ((String?) -> Unit)? = null, readOnlyStorage: Boolean = false): com.google.gson.JsonElement {
        ensureCurrent()
        val read = currentCoroutineContext()[CatalogRead]?.takeIf { it.provider === this }
        read?.let(::ensureCatalog)
        kotlinx.coroutines.currentCoroutineContext()[com.ljyh.mei.source.core.SourceMutationContext]?.owner?.let { pin ->
            if (pin.provider !== this || pin.version != version || sessionRevision.value != pin.revision) {
                throw CancellationException("Source account changed while a mutation was queued")
            }
        }
        if (operation !in manifest.capabilities) throw SourceException(SourceErrorCode.UNSUPPORTED)
        if (status != SourceStatus.READY) throw SourceException(when (status) {
            SourceStatus.NEEDS_CONFIGURATION -> SourceErrorCode.AUTH_REQUIRED
            SourceStatus.INCOMPATIBLE -> SourceErrorCode.UNSUPPORTED
            else -> SourceErrorCode.MISSING_PROVIDER
        })
        val authorization = currentCoroutineContext()[com.ljyh.mei.source.core.SourceMutationAuthorization]
        val webAuth = currentCoroutineContext()[com.ljyh.mei.source.core.CompletedWebAuthentication]?.takeIf { auth ->
            auth.provider === this && operation == "feature.invoke" && params.get("feature") == JsonPrimitive("login") &&
                params.get("action") == JsonPrimitive(auth.action)
        }
        authorization?.check?.invoke()
        webAuth?.ensureCurrent?.invoke()
        val mutationOwner = read?.owner ?: catalogOwner
        val mutation = if (operation in CATALOG_MUTATIONS) {
            catalog.beginMutation(mutationOwner) { ensureCurrent(); read?.let(::ensureCatalog) }.also {
                if (read?.owner === mutationOwner) read.generation = it.generation
            }
        } else null
        val readOwner = catalogOwner.takeIf { readOnlyStorage }
        val phoneBindingCookies = currentCoroutineContext()[NeteasePhoneBindingCookies]?.takeIf {
            localSession != null && phoneBindingTraceAction(manifest.id, operation, params) != null
        }
        try {
            var parameters = params
            repeat(9) { segment ->
                val callOwner = catalogOwner
                if (readOwner != null && callOwner !== readOwner) throw CancellationException("Source account changed during a read")
                val originalStorage = storage().toMap()
                val inputStorage = originalStorage.filterKeys { it !in manifest.discardStorageKeys }
                if (!readOnlyStorage && inputStorage != originalStorage) saveStorage(inputStorage)
                val verifiedUserId = catalog.account(callOwner, ::ensureCurrent).second?.ref?.accountId?.value
                val call = runtime.invoke(File(directory, manifest.entry).readText(), manifest, operation, parameters, config(), inputStorage, network,
                    verifiedUserId = verifiedUserId, readOnlyStorage = readOnlyStorage,
                    phoneBindingCookies = phoneBindingCookies, ensureCurrent = {
                        authorization?.check?.invoke()
                        ensureCurrent()
                        catalog.ensureOwner(callOwner)
                        read?.let(::ensureCatalog)
                    })
                ensureCurrent()
                webAuth?.ensureCurrent?.invoke()
                val loginAction = if (operation == "feature.invoke" && params.get("feature") == JsonPrimitive("login"))
                    params.get("action")?.asString else null
                if (loginAction != null && loginAction in qrLoginActions) {
                    currentCoroutineContext().ensureActive()
                    verifySourceQrStorage(loginAction, call.result, inputStorage, call.storage ?: inputStorage,
                        manifest.sessionKeys, allowSessionChange = onSessionCommitted != null)
                }
                val logout = loginAction == "logout" && call.result == JsonPrimitive(true)
                if (logout) retireWebSession()
                call.storage?.let { values ->
                    if (readOnlyStorage) {
                        if (values != inputStorage) invalid()
                        return@let
                    }
                    val nextStorage = values.filterKeys { it !in manifest.discardStorageKeys }
                    // A verified NetEase UID can change without a new MUSIC_U. Revoke existing bindings
                    // on replacement or removal, while letting restored credentials verify for the first time.
                    val uidChanged = localSession != null && BundledSourceProvisioner.verifiedAccountChanged(inputStorage, nextStorage)
                    val nextGeneration = if (uidChanged) accountGeneration + 1 else accountGeneration
                    val next = sessionFingerprint(nextStorage)?.let { if (nextGeneration == 0L) it else "$it.$nextGeneration" }
                    val unknownAccountChanged = manifest.sessionKeys.isEmpty() && nextStorage != inputStorage &&
                        (SourceCapability.ACCOUNT in capabilities || "login" in features ||
                            manifest.permissions.effects.any { it == "web.page" || it == "web.auth" })
                    val accountChanged = next != callOwner.account || unknownAccountChanged
                    val verifiedWebLogin = webAuth != null && call.result.isJsonObject &&
                        call.result.asJsonObject.get("authenticated") == JsonPrimitive(true)
                    val isolatedLogin = verifiedWebLogin && BundledSourceProvisioner.isNeteaseWebLogin(id, instanceId, "login", loginAction)
                    val changedWebCredentials = manifest.id == BundledSourceProvisioner.NETEASE_ID &&
                        id == ProviderIds.NETEASE && BundledSourceProvisioner.webCredentialsChanged(inputStorage, nextStorage)
                    if (!logout && (isolatedLogin || changedWebCredentials || accountChanged && !verifiedWebLogin)) {
                        // A verified isolated login never established the new account in the persistent WebView.
                        retireWebSession()
                    }
                    saveStorage(nextStorage)
                    try {
                        if (!(call.result.isJsonObject && call.result.asJsonObject.has("hostEffect"))) onSessionCommitted?.invoke(next)
                    } finally {
                        // Durable credentials and their revision must remain in sync even if the caller was cancelled.
                        if (accountChanged) {
                            val rebound = catalog.rebind(callOwner, next)
                            catalogOwner = rebound
                            val generation = 0L // A newly rebound cache owner starts at generation zero.
                            if (read?.owner === callOwner) {
                                read.owner = rebound
                                read.generation = generation
                            }
                            currentCoroutineContext()[InvocationOwner]?.takeIf { it.provider === this && it.owner === callOwner }?.owner = rebound
                        }
                        accountGeneration = nextGeneration
                        sessionRevision.value = next
                        mutableLocalSession?.value = BundledSourceProvisioner.sessionState(configurationSnapshot, nextStorage)
                    }
                }
                ensureCurrent()
                readOwner?.let { catalog.ensureOwner(it) }
                val value = call.result.takeIf { it.isJsonObject }?.asJsonObject
                val control = value?.get("hostEffect")?.takeIf { it.isJsonObject }?.asJsonObject
                if (operation == "feature.invoke" || control?.get("type")?.asString != "source.continue") return call.result
                if (segment == 8 || control.getAsJsonObject("parameters")?.size()?.let { it > 0 } == true) invalid()
                val state = value.get("continuation") ?: invalid()
                if (state.toString().toByteArray(Charsets.UTF_8).size > 65_536) invalid()
                val token = ByteArray(64).also(java.security.SecureRandom()::nextBytes)
                parameters = params.deepCopy().apply { add("\$continuation", JsonObject().apply {
                    add("state", state.deepCopy())
                    add("effect", JsonObject().apply { addProperty("ok", true); add("result", com.google.gson.JsonNull.INSTANCE) })
                    addProperty("token", java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(token))
                }) }
                if (parameters.toString().toByteArray(Charsets.UTF_8).size > 262_144) invalid()
            }
            invalid()
        } catch (cancelled: CancellationException) { throw cancelled
        } catch (error: SourceException) {
            ensureCurrent()
            if (error.code == SourceErrorCode.PLUGIN) {
                failed = true
                onFailure(error.code)
            }
            throw error
        } catch (_: Exception) {
            ensureCurrent()
            failed = true
            onFailure(SourceErrorCode.PLUGIN)
            throw SourceException(SourceErrorCode.PLUGIN, "Source execution failed")
        } finally {
            mutation?.close()
            mutation?.completedGeneration?.let { generation ->
                if (read?.owner === mutationOwner) read.generation = generation
            }
        }
    }

    private fun sessionFingerprint(values: Map<String, String>, includeVersion: Boolean = true): String? =
        manifest.sessionFingerprint(values, configurationSnapshot, version.takeIf { includeVersion }, useBundledNetEaseSession)

    private fun ensureCurrent() {
        if (!enabled || !isCurrent()) {
            catalog.release(catalogOwner)
            throw CancellationException("Source revision changed")
        }
    }

    private suspend fun parseTrack(value: JsonObject): Track = parser.track(value)
    private suspend fun parseAlbum(value: JsonObject): SourceAlbumInfo = parser.album(value)
    private suspend fun parseArtist(value: JsonObject): SourceArtistInfo = parser.artist(value)
    private suspend fun parsePlaylist(value: JsonObject): SourcePlaylist = parser.playlist(value)
    private suspend fun parseItem(value: JsonObject, expected: ContentType? = null): SourceItem = parser.item(value, expected)
    private suspend fun <T> parsePage(value: JsonObject, request: PageRequest, parse: suspend (JsonObject) -> T): SourcePage<T> =
        parser.page(value, request, parse)
    private fun boolean(value: com.google.gson.JsonElement): Boolean = parser.boolean(value)
    private fun confirm(value: com.google.gson.JsonElement) {
        if (!boolean(value)) throw SourceException(SourceErrorCode.UNAVAILABLE)
    }
    private fun pageParams(page: PageRequest) = JsonObject().apply {
        addProperty("offset", page.offset)
        addProperty("limit", page.limit)
        addProperty("refresh", page.refresh)
        page.cursor?.let { addProperty("cursor", it) }
    }
    private fun refParams(key: String, ref: ContentRef, page: PageRequest? = null) = (page?.let(::pageParams) ?: JsonObject()).apply {
        addProperty(key, ref.contentId)
    }
    private fun collectionParams(ref: ContentRef) = JsonObject().apply {
        addProperty("type", ref.type.wireName)
        addProperty("id", ref.contentId)
    }
    private fun requireCollectionRef(ref: ContentRef) {
        requireRef(ref)
        if (ref.type !in collectionTypes) throw SourceException(SourceErrorCode.UNSUPPORTED)
    }
    private fun requireRef(ref: ContentRef) {
        if (ref.providerId != id || ref.contentId.isEmpty() || ref.contentId.length > 2048) throw SourceException(SourceErrorCode.NOT_FOUND)
    }
    private fun requireTitle(title: String) {
        if (title.isBlank() || title.length > 1000) throw SourceException(SourceErrorCode.UNSUPPORTED)
    }
    private fun requireDescription(description: String) {
        if (description.length > 10_000) throw SourceException(SourceErrorCode.UNSUPPORTED)
    }
    private fun invalid(): Nothing = throw SourceException(SourceErrorCode.INVALID_RESPONSE, "Source returned invalid data")

    private companion object {
        val CATALOG_MUTATIONS = setOf("track.like", "collection.save", "playlist.create", "playlist.update", "playlist.delete",
            "playlist.addTracks", "playlist.removeTracks", "playlist.reorderTracks")
    }
}

internal fun PluginManifest.sessionFingerprint(values: Map<String, String>, configuration: Map<String, String>,
    version: String?, bundledNetEase: Boolean): String? {
    if (sessionKeys.isEmpty()) return null
    val digest = java.security.MessageDigest.getInstance("SHA-256")
    if (version != null) digest.update(version.toByteArray(Charsets.UTF_8))
    sessionKeys.sorted().forEach { key ->
        val value = (values[key] ?: configuration[key]).orEmpty()
        val identity = sessionCookieNames[key]?.let { names ->
            val cookies = linkedMapOf<String, String>()
            value.split(';').forEach { part ->
                val split = part.indexOf('=')
                if (split > 0) cookies.putIfAbsent(part.substring(0, split).trim(), part.substring(split + 1).trim())
            }
            if (names.size == 1 && ';' !in value && names.none { value.trim().startsWith("$it=") }) {
                cookies[names.single()] = value.trim()
            }
            names.sorted().joinToString(";") { name -> "$name=${cookies[name].orEmpty()}" }
        } ?: if (bundledNetEase && key == "sessionType") {
            // The bundled source restores a missing type as Web on its first account read.
            BundledSourceProvisioner.authenticatedSessionKind(value).name.lowercase()
        } else value
        val bytes = identity.toByteArray(Charsets.UTF_8)
        digest.update(key.toByteArray(Charsets.UTF_8)); digest.update(0)
        digest.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array()); digest.update(bytes)
    }
    return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest.digest())
}

/** Queue admission and execution share one bounded operation deadline. */
internal suspend fun <T> Mutex.withScriptOperationTimeout(timeoutMillis: Long, block: suspend () -> T): T =
    withTimeout(timeoutMillis) { withLock { block() } }
