package com.ljyh.mei.source.apple.web

import com.ljyh.mei.utils.lyric.LyricQuery
import com.ljyh.mei.utils.lyric.LyricSource
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import timber.log.Timber

/**
 * Apple Music's own lyrics for a catalog song, as the TTML its web player renders.
 *
 * Word-timed lyrics are their own resource: `syllable-lyrics` answers `itunes:timing="Word"` with one
 * span per word, `lyrics` answers line timing. A song can have either, so both are asked at once and the
 * word-timed document wins.
 *
 * The endpoints answer only for a signed-in account and only for songs Apple publishes lyrics for, so a
 * refusal or a missing document is an ordinary miss: the repository moves on to the next source.
 */
@Singleton
class AppleMusicLyricsSource @Inject constructor(
    private val http: AppleMusicHttp,
) : LyricSource {
    override val id: String = "apple-music"
    override val priority: Int = 0

    override suspend fun fetch(query: LyricQuery): String? {
        val trackId = query.trackId.takeIf(::isCatalogSongId) ?: return null
        val storefront = http.storefront()
        return supervisorScope {
            val wordTimed = async { document(SYLLABLE_LYRICS_PATH.format(storefront, trackId), trackId) }
            val lineTimed = async { document(LYRICS_PATH.format(storefront, trackId), trackId) }
            wordTimed.await() ?: lineTimed.await()
        }
    }

    private suspend fun document(path: String, trackId: String): String? = try {
        http.get(path)
            .children("data").firstOrNull()
            ?.child("attributes")?.text("ttml")
            ?.takeIf(String::isNotBlank)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: Exception) {
        Timber.tag(TAG).d("lyrics unavailable for %s at %s (%s)", trackId, path, failed.javaClass.simpleName)
        null
    }

    /** Library rows carry their own ids; only the numeric Adam id addresses a catalog song. */
    private fun isCatalogSongId(value: String): Boolean =
        value.isNotEmpty() && value.length <= MAX_ID_LENGTH && value.all { it in '0'..'9' }

    private companion object {
        const val TAG = "AppleMusic"
        const val LYRICS_PATH = "/v1/catalog/%s/songs/%s/lyrics"
        const val SYLLABLE_LYRICS_PATH = "/v1/catalog/%s/songs/%s/syllable-lyrics"
        const val MAX_ID_LENGTH = 32
    }
}
