package com.ljyh.mei.source.core

import com.ljyh.mei.source.api.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import timber.log.Timber

fun audioResourceIdentity(instanceId: ProviderInstanceId, ref: TrackRef, resource: AudioResource): String {
    val fields = listOf(instanceId.value, ref.providerId, ref.trackId, resource.quality, resource.contentId ?: resource.uri, resource.contentLength?.toString().orEmpty())
    val encoded = fields.joinToString("") { "${it.length}:$it" }
    return MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
}
fun audioResourceIdentity(resolution: PlaybackResolution): String = audioResourceIdentity(resolution.instanceId, resolution.resolvedTrackRef, resolution.resource)

class PlaybackResolutionException(
    val attempts: List<ResolutionAttempt>,
    cause: SourceException? = null,
) : SourceException(cause?.code ?: attempts.lastOrNull()?.error ?: SourceErrorCode.UNAVAILABLE,
    outcomeUnknown = cause?.outcomeUnknown ?: false) {
    init { if (cause != null) initCause(cause) }
}

@Singleton
class PlaybackResolver(
    private val registry: ProviderRegistry,
    private val settingsProvider: suspend () -> SourceSettings,
    private val attemptTimeoutMs: Long = 12_000,
) {
    @Inject constructor(registry: ProviderRegistry, preferences: SourcePreferences) : this(registry, { preferences.snapshot() })

    private val matcher = TrackMatcher()
    private val gates = Array(64) { Mutex() }
    private val stateVersion = AtomicLong()
    private val publicationLock = Any()
    private val concurrency = Semaphore(3)
    private data class CachedResolution(val expires: Long, val resolution: PlaybackResolution)
    private val resolved = ConcurrentHashMap<String, CachedResolution>()
    private val mutableLastResolution = MutableStateFlow<PlaybackResolution?>(null)
    val lastResolution: StateFlow<PlaybackResolution?> = mutableLastResolution
    private val mutableAttempts = MutableStateFlow<List<ResolutionAttempt>>(emptyList())
    val lastAttempts: StateFlow<List<ResolutionAttempt>> = mutableAttempts

    fun invalidate() = synchronized(publicationLock) {
        stateVersion.incrementAndGet()
        resolved.clear()
        mutableLastResolution.value = null
        mutableAttempts.value = emptyList()
    }

    suspend fun resolve(
        track: Track,
        quality: String,
        excludedResources: Set<String> = emptySet(),
        allowAlternateVersion: Boolean = true,
        originalResolver: (suspend () -> AudioResource)? = null,
    ): PlaybackResolution {
        registry.awaitInitialized()
        val version = stateVersion.get()
        val settings = settingsProvider().let { if (allowAlternateVersion) it else it.copy(allowAlternateVersions = false) }
        val generation = registry.providers.value.joinToString { "${it.instanceId.value}:${it.version}:${it.status}" }
        val requestKey = listOf(version.toString(), TrackRefCodec.encode(track.ref), quality, settings.toString(), generation,
            excludedResources.sorted().joinToString()).joinToString("|")
        val key = MessageDigest.getInstance("SHA-256").digest(requestKey.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return gates[key.take(2).toInt(16) % gates.size].withLock {
            ensureCurrent(version)
            if (originalResolver == null) resolved[key]?.takeIf { it.expires > System.currentTimeMillis() }?.resolution?.let { return@withLock it }
            val resolution = try {
                concurrency.withPermit { perform(track, quality, settings, excludedResources, originalResolver, version) }
            }
                catch (error: PlaybackResolutionException) {
                    synchronized(publicationLock) { ensureCurrent(version); mutableAttempts.value = error.attempts }
                    throw error
                }
            currentCoroutineContext().ensureActive()
            synchronized(publicationLock) {
                ensureCurrent(version)
                val expires = minOf(System.currentTimeMillis() + 2_000, resolution.resource.expiresAtMs ?: Long.MAX_VALUE)
                resolved[key] = CachedResolution(expires, resolution)
                if (resolved.size > 128) resolved.entries.sortedBy { it.value.expires }.take(resolved.size - 128).forEach { resolved.remove(it.key, it.value) }
                mutableLastResolution.value = resolution
                mutableAttempts.value = resolution.attempts
            }
            resolution
        }
    }

    /** Only the original provider resolves audio; an opted-in alternate version stays inside it. */
    private suspend fun perform(
        track: Track, quality: String, settings: SourceSettings, excluded: Set<String>,
        originalResolver: (suspend () -> AudioResource)?, version: Long,
    ): PlaybackResolution {
        val attempts = mutableListOf<ResolutionAttempt>()
        var lastFailure: SourceException? = null
        var configurationFailure: SourceException? = null
        val original = registry.provider(track.ref.providerId)
        if (original == null) attempts += ResolutionAttempt(ProviderInstanceId(track.ref.providerId), track.ref, SourceErrorCode.MISSING_PROVIDER)
        val alternateAllowed = settings.allowAlternateVersions && original is CatalogCapability &&
            original is PlaybackCapability && original.status == SourceStatus.READY &&
            SourceCapability.SEARCH in original.capabilities
        var hydratedTrack: Track? = null
        var hydrationFailure: SourceException? = null
        var originalUnavailable = false
        for (alternate in listOf(false, true)) {
            if (alternate && (!alternateAllowed || !originalUnavailable)) continue
            val provider = original ?: break
            ensureCurrent(version)
            var candidate: Track? = null
            try {
                return withTimeout(attemptTimeoutMs) {
                    val needsMetadata = track.title.isBlank() || track.durationMs <= 0 || track.artists.isEmpty()
                    val matchOrigin = if (needsMetadata && alternate) {
                        if (hydratedTrack == null && hydrationFailure == null) {
                            try {
                                hydratedTrack = (original as? CatalogCapability)?.getTrack(track.ref)
                                    ?.takeIf { it.ref == track.ref } ?: track
                            } catch (error: SourceException) {
                                hydrationFailure = error
                            }
                        }
                        hydrationFailure?.let { throw it }
                        hydratedTrack ?: track
                    } else track
                    candidate = if (alternate) matchAlternate(matchOrigin, provider as CatalogCapability, provider.id) else track
                    val target = candidate ?: throw SourceException(SourceErrorCode.NOT_FOUND)
                    if (target.ref.providerId != provider.id) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
                    val resource = if (!alternate && originalResolver != null) originalResolver()
                        else (provider as? PlaybackCapability ?: throw SourceException(SourceErrorCode.UNSUPPORTED)).resolve(target.ref, quality)
                    validateResource(provider, resource)
                    if (audioResourceIdentity(provider.instanceId, target.ref, resource) in excluded) throw SourceException(SourceErrorCode.UNAVAILABLE)
                    attempts += ResolutionAttempt(provider.instanceId, target.ref)
                    // An opted-in alternate recording must not become an offline hit for the
                    // original recording after the setting is turned off.
                    val resolvedResource = if (alternate) resource.copy(cachePolicy = CachePolicy.NO_STORE) else resource
                    PlaybackResolution(track.ref, target.ref, provider.id, provider.instanceId, resolvedResource,
                        attempts.toList(), alternateVersion = alternate)
                }
            } catch (_: TimeoutCancellationException) {
                currentCoroutineContext().ensureActive()
                ensureCurrent(version)
                val failure = SourceException(SourceErrorCode.TIMEOUT)
                lastFailure = failure
                attempts += ResolutionAttempt(provider.instanceId, candidate?.ref, SourceErrorCode.TIMEOUT)
                logResolutionFailure(provider, candidate?.ref ?: track.ref, quality, failure)
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                ensureCurrent(version)
                val failure = error as? SourceException ?: SourceException(SourceErrorCode.NETWORK)
                if (!alternate &&
                    (failure.code == SourceErrorCode.UNAVAILABLE || failure.code == SourceErrorCode.NOT_FOUND)) {
                    originalUnavailable = true
                }
                lastFailure = failure
                attempts += ResolutionAttempt(provider.instanceId, candidate?.ref, failure.code)
                if (failure.code == SourceErrorCode.PERMISSION_DENIED ||
                    failure.code == SourceErrorCode.PLUGIN && configurationFailure == null) {
                    configurationFailure = failure
                }
                logResolutionFailure(provider, candidate?.ref ?: track.ref, quality, failure)
                // A host runtime failure does not establish that the recording is unavailable.
                if (failure is SourceRuntimeUnavailableException) throw PlaybackResolutionException(attempts.toList(), failure)
            }
        }
        throw PlaybackResolutionException(attempts, configurationFailure ?: lastFailure)
    }

    private suspend fun matchAlternate(origin: Track, catalog: CatalogCapability, providerId: String): Track? {
        val title = matcher.alternateTitle(origin.title)
        val artists = origin.artists.joinToString(" ") { it.name }.trim()
        if (title.isBlank() || artists.isEmpty()) return null
        val candidates = catalog.search("$title $artists", PageRequest(limit = 20)).items
        return matcher.alternate(origin, candidates.filter { it.ref.providerId == providerId })
    }

    private fun logResolutionFailure(provider: MusicProvider, ref: TrackRef, quality: String, error: SourceException) {
        // The attempt's own message is what says *which* UNAVAILABLE fired; without it a failure only
        // names the exception class, and every rung looks the same in the log (2026-12-09).
        val reason = with(error) { message ?: cause?.message }
            ?.replace(Regex("https?://\\S+"), "<url>")
            ?.take(160)
        Timber.tag("PlaybackResolver").w(
            "Playback resolution failed provider=%s instance=%s track=%s quality=%s code=%s exceptionType=%s reason=%s",
            provider.id, provider.instanceId.value, TrackRefCodec.encode(ref).take(512), quality, error.code,
            error.javaClass.simpleName, reason,
        )
    }

    private fun ensureCurrent(version: Long) {
        if (stateVersion.get() != version) throw CancellationException("Source resolution state changed")
    }

    private fun validateResource(provider: MusicProvider, resource: AudioResource) {
        val uri = runCatching { URI(resource.uri) }.getOrNull() ?: throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        val mediated = provider is ResourceValidationCapability && provider.acceptsResource(resource)
        val allowed = if (provider.isBuiltIn) setOf("https", "http", "file", "content") else setOf("https")
        if ((!mediated && uri.scheme !in allowed) || resource.quality.isBlank() ||
            resource.expiresAtMs?.let { it <= System.currentTimeMillis() } == true ||
            resource.contentLength?.let { it <= 0 } == true ||
            resource.headers.any { (key, value) -> key.contains('\n') || key.contains('\r') || value.contains('\n') || value.contains('\r') }
        ) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
    }
}
