package com.ljyh.mei.source.lyrics

import com.ljyh.mei.utils.lyric.LyricQuery
import com.ljyh.mei.utils.lyric.LyricSource
import io.github.zennmn.lyrickt.LyricSong
import kotlinx.coroutines.CancellationException
import timber.log.Timber

/** 一个命中的来源及其解析结果。 */
internal data class LyricFetchResult(val song: LyricSong, val sourceId: String)

/**
 * 按 priority 升序取第一个命中的来源。
 *
 * 原始 TTML 按 trackId + sourceId 缓存：命中缓存就不再请求来源；缓存里的文本解析不了就删掉重取。
 */
class LyricRepository internal constructor(
    sources: Set<LyricSource>,
    private val cache: LyricTextCache,
    private val parser: LyricParser,
) {
    private val ordered = orderLyricSources(sources)

    internal suspend fun load(query: LyricQuery): LyricFetchResult? {
        for (source in ordered) {
            val cached = cache.read(query.trackId, source.id)
            if (cached != null) {
                parser.parse(cached)?.let { return LyricFetchResult(it, source.id) }
                cache.delete(query.trackId, source.id)
            }
            val fetched = fetch(source, query) ?: continue
            val song = parser.parse(fetched) ?: continue
            cache.write(query.trackId, source.id, fetched)
            return LyricFetchResult(song, source.id)
        }
        return null
    }

    private suspend fun fetch(source: LyricSource, query: LyricQuery): String? = try {
        source.fetch(query)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        Timber.tag("LyricRepository").w(error, "Lyric source %s failed", source.id)
        null
    }
}

/** priority 升序；同 priority 按 id 排序，保证尝试顺序确定。 */
internal fun orderLyricSources(sources: Set<LyricSource>): List<LyricSource> =
    sources.sortedWith(compareBy({ it.priority }, { it.id }))
