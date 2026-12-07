package com.ljyh.mei.playback

import com.ljyh.mei.data.model.MediaMetadata
import io.github.proify.lyricon.lyric.model.LyricWord
import io.github.proify.lyricon.lyric.model.RichLyricLine
import io.github.proify.lyricon.lyric.model.Song
import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.LyricVoice
import org.json.JSONObject
import java.util.Locale

/** 把 LyricKt 的歌词模型摊平成共享服务要的行时间线。 */
internal fun MediaMetadata.toSystemLyricSong(song: LyricSong?): Song {
    val lines = song?.lines.orEmpty().sortedBy { it.begin }
    val richLines = lines.mapIndexedNotNull { index, line ->
        // Expired negative-time credits must not expand into song-long overlapping lines.
        if (line.begin < 0L && line.end <= 0L) return@mapIndexedNotNull null
        val text = line.main.displayText()
        if (text.isBlank()) return@mapIndexedNotNull null
        val begin = line.begin.coerceAtLeast(0L)
        val end = line.end.takeIf { it > begin }
            ?: lines.getOrNull(index + 1)?.begin?.takeIf { it > begin }
            ?: duration.takeIf { it > begin }
            ?: (begin + 3_000L)
        // A line-timed song has no word times; inventing one-millisecond words for it would only
        // make every consumer announce a word that never moves.
        val words = line.main.tokens.mapNotNull { token ->
            if (token.text.isEmpty() || !token.isTimed) return@mapNotNull null
            val wordBegin = token.begin.coerceIn(begin, end - 1L)
            val wordEnd = token.end.coerceIn(wordBegin + 1L, end)
            LyricWord(
                begin = wordBegin,
                end = wordEnd,
                duration = wordEnd - wordBegin,
                text = token.text,
            )
        }.sortedBy { it.begin }.takeIf { it.isNotEmpty() }
        RichLyricLine(
            begin = begin,
            end = end,
            duration = end - begin,
            text = text,
            words = words,
            translation = line.main.translation.takeIf { it.isNotBlank() },
            roma = line.main.pronunciation.takeIf { it.isNotBlank() }
                ?: line.main.tokens.mapNotNull { it.pronunciation.takeIf(String::isNotBlank) }
                    .takeIf { it.isNotEmpty() }?.joinToString(""),
            isAlignedRight = line.duetRightAligned == true,
            secondary = line.background.displayText().takeIf { it.isNotBlank() },
        )
    }
    return Song(
        id = id.toString(),
        name = title,
        artist = artists.joinToString(" / ") { it.name },
        duration = duration.coerceAtLeast(0L),
        lyrics = richLines,
    )
}

private fun LyricVoice.displayText(): String = text.ifBlank { tokens.joinToString("") { it.text } }

/** Player-owned ColorOS metadata contract; no Bridge broadcasts or extra media session. */
internal fun Song.toColorOsLyricInfo(packageName: String, generation: Long): String? {
    val lines = lyrics.orEmpty()
    val lrc = buildString {
        lines.forEach { line ->
            append('[').append(timestamp(line.begin)).append(']')
            appendLine(singleLine(line.text))
        }
    }
    val raw = if (lines.any { !it.words.isNullOrEmpty() }) buildString {
        lines.forEach { line ->
            append('[').append(timestamp(line.begin)).append(']')
            val words = line.words
            if (words.isNullOrEmpty()) {
                appendLine(singleLine(line.text))
            } else {
                words.forEach { word ->
                    append('<').append(timestamp(word.begin)).append('>')
                    append(singleLine(word.text))
                }
                append('<').append(timestamp(words.last().end)).appendLine('>')
            }
        }
    } else null
    val translation = buildString {
        lines.forEach { line ->
            if (!line.translation.isNullOrBlank()) {
                append('[').append(timestamp(line.begin)).append(']')
                appendLine(singleLine(line.translation))
            }
        }
    }
    val payload = JSONObject()
        .put("songName", name)
        .put("artist", artist)
        .put("songId", id)
        .put("lyricType", 0)
        .put("lyric", lrc)
        .put("noLyric", lines.isEmpty())
        .put("provider", packageName)
        .put("sessionGeneration", generation)
        .apply {
            if (raw != null) put("rawLyric", raw)
            if (translation.isNotEmpty()) put("translationLyric", translation)
        }.toString()
    // Leave ample Binder headroom for the host metadata and artwork.
    return payload.takeIf { it.length <= 128 * 1024 }
}

private fun timestamp(timeMs: Long): String = String.format(
    Locale.ROOT, "%02d:%02d.%03d", timeMs / 60_000L, timeMs / 1_000L % 60L, timeMs % 1_000L,
)

private fun singleLine(text: String?): String = text.orEmpty().replace('\r', ' ').replace('\n', ' ')
