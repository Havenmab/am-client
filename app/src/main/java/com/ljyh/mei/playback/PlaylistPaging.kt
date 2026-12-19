package com.ljyh.mei.playback

import com.ljyh.mei.source.api.AccountRevisionCapability
import com.ljyh.mei.source.api.MusicProvider
import com.ljyh.mei.source.api.PageRequest
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourcePage
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.SourceStatus
import com.ljyh.mei.source.core.ProviderRegistry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlin.random.Random

internal fun Track.matchesPlaylistQuery(terms: List<String>): Boolean = terms.all { term ->
    title.contains(term, ignoreCase = true) ||
        artists.any { it.name.contains(term, ignoreCase = true) } ||
        album.title.contains(term, ignoreCase = true)
}

internal fun playlistTerms(query: String) = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)

/** Session restoration can finish after Media3 has already restored the queue. */
internal suspend fun ProviderRegistry.playlistOwner(id: String, revision: String?): MusicProvider? {
    awaitInitialized()
    provider(id)?.let { return it }
    if (revision == null) return null
    val restoring = providers.value.firstOrNull { it.id == id && it.status == SourceStatus.NEEDS_CONFIGURATION }
        as? AccountRevisionCapability ?: return null
    val restored = restoring.accountRevision.first { it != null }
    return provider(id)?.takeIf { it === restoring && restored == revision }
}

/** A restored queue has no live cursor. Compare occurrences in order, including repeated songs. */
internal class PlaylistPaging(
    private val prefix: List<TrackRef>,
    query: String,
    initialPage: PageRequest? = null,
) {
    private val terms = playlistTerms(query)
    private val seenCursors = mutableSetOf<String>().apply { initialPage?.cursor?.let(::add) }
    private var matched = if (initialPage == null) 0 else prefix.size
    var request: PageRequest? = initialPage ?: PageRequest(limit = 100)
        private set

    suspend fun fetchNext(
        isCurrent: suspend () -> Boolean,
        fetch: suspend (PageRequest) -> SourcePage<Track>,
    ): SourcePage<Track>? {
        val current = request ?: return null
        var backoff = 1_000L
        while (isCurrent()) {
            try {
                val page = fetch(current)
                return page.takeIf { isCurrent() }
            } catch (error: SourceException) {
                if (error.code != SourceErrorCode.NETWORK && error.code != SourceErrorCode.TIMEOUT) throw error
                delay(backoff)
                backoff = minOf(backoff * 2, 60_000L)
            }
        }
        return null
    }

    fun accept(page: SourcePage<Track>): List<Track> {
        val current = checkNotNull(request)
        val next = page.nextCursor
        if (page.hasMore && (next.isNullOrBlank() || next == current.cursor || !seenCursors.add(next))) {
            throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        }
        val additions = mutableListOf<Track>()
        for (track in page.items) {
            if (!track.matchesPlaylistQuery(terms)) continue
            if (matched < prefix.size) {
                if (prefix[matched] != track.ref) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
                matched++
            } else additions += track
        }
        if (!page.hasMore && matched < prefix.size) throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        request = if (page.hasMore) PageRequest(current.offset + page.items.size, 100, next) else null
        return additions
    }
}

/** Keep the played prefix and the next deck stable. Interleave additions without reordering old entries. */
internal fun extendPlaylistOrder(order: List<Int>, current: Int, count: Int, random: Random): List<Int> {
    val protected = (order.indexOf(current) + 2).coerceAtMost(order.size)
    val additions = (order.size until order.size + count).shuffled(random)
    val result = order.take(protected).toMutableList()
    var old = protected
    var added = 0
    while (old < order.size || added < count) {
        if (random.nextInt(order.size - old + count - added) < count - added) {
            result += additions[added++]
        } else result += order[old++]
    }
    return result
}
