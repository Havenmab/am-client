package com.ljyh.mei.utils.lyric

/**
 * 歌词来源。按 [priority] 升序尝试，取第一个命中的。
 *
 * 默认集合是 Apple Music 官方源（priority 0）和 amll-ttml-db（priority 10）。再加一个来源：
 * 实现本接口后，在 `LyricSourceModule` 里加一个 `@IntoSet` 绑定即可。
 */
interface LyricSource {
    /** 稳定标识，同时是原始 TTML 缓存的分区键。 */
    val id: String

    /** 小的先试；Apple Music 官方源用 0，amll-ttml-db 用 10。 */
    val priority: Int

    /** 返回 TTML 文本，没有就返回 null。实现必须响应协程取消。 */
    suspend fun fetch(query: LyricQuery): String?
}

data class LyricQuery(
    /** 宿主曲目 id；Apple Music 曲目就是 Adam ID（纯数字）。 */
    val trackId: String,
    val title: String,
    val artist: String,
    val album: String?,
    val durationMs: Long,
    val isrc: String?,
)
