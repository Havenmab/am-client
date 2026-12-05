package com.ljyh.mei.source.lyrics

import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.TtmlLyricsParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

private const val PREFERRED_LANGUAGE = "zh-Hans"

/** TTML 文本到 [LyricSong] 的窄门面，解析失败一律返回 null，不影响后续来源。 */
internal fun interface LyricParser {
    suspend fun parse(ttml: String): LyricSong?
}

internal class TtmlLyricParser : LyricParser {
    override suspend fun parse(ttml: String): LyricSong? = withContext(Dispatchers.Default) {
        val song = try {
            TtmlLyricsParser.parse(ttml, preferredLanguage = PREFERRED_LANGUAGE)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag("TtmlLyricParser").w(error, "TTML parse failed")
            null
        }
        song?.takeIf { it.lines.isNotEmpty() }
    }
}
