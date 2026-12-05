package com.ljyh.mei.utils.lyric

import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.LyricVoice
import java.util.Locale

/** 音频标签需要可读的行级歌词，而不是原始 TTML。 */
internal fun LyricSong.toLrcTag(): String? {
    val records = lines.flatMap { line ->
        buildList {
            addRecord(line.begin, line.main.displayText())
            addRecord(line.begin, line.main.translation)
            addRecord(line.begin, line.background.displayText())
            addRecord(line.begin, line.background.translation)
        }
    }.sortedBy { it.first }
    return records.joinToString("\n") { "[${timestamp(it.first)}]${it.second}" }
        .takeIf { it.isNotBlank() }
}

private fun LyricVoice.displayText(): String = text.ifBlank { tokens.joinToString("") { it.text } }

private fun MutableList<Pair<Long, String>>.addRecord(time: Long, text: String) {
    val single = text.replace(Regex("\\s+"), " ").trim()
    if (single.isNotEmpty()) add(time.coerceAtLeast(0L) to single)
}

private fun timestamp(timeMs: Long): String = String.format(
    Locale.ROOT, "%02d:%02d.%03d", timeMs / 60_000L, timeMs / 1_000L % 60L, timeMs % 1_000L,
)
