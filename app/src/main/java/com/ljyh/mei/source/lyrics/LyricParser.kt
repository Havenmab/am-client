package com.ljyh.mei.source.lyrics

import com.ljyh.mei.source.apple.web.lyricTranslationLanguage
import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.TtmlLyricsParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import timber.log.Timber

/** TTML 文本到 [LyricSong] 的窄门面，解析失败一律返回 null，不影响后续来源。 */
fun interface LyricParser {
    suspend fun parse(ttml: String): LyricSong?
}

class TtmlLyricParser : LyricParser {
    override suspend fun parse(ttml: String): LyricSong? = withContext(Dispatchers.Default) {
        val song = try {
            // The language the lyrics source asked a translation for; a document that offers several
            // is read in the one the device speaks.
            TtmlLyricsParser.parse(ttml, preferredLanguage = lyricTranslationLanguage())
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag("TtmlLyricParser").w(error, "TTML parse failed")
            null
        }
        song?.takeIf { it.lines.isNotEmpty() }
    }
}
