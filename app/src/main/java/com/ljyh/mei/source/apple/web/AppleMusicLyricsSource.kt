package com.ljyh.mei.source.apple.web

import com.ljyh.mei.utils.lyric.LyricQuery
import com.ljyh.mei.utils.lyric.LyricSource
import java.util.Locale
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
 * Only the word-timed resource carries the localizations: asked with `extend=ttmlLocalizations` and a
 * language, it answers the same document with a translation of every line and a pronunciation of every
 * word in its metadata, which is what the app's translation and romanization switches display.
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
            // A localized request that is refused must not cost the song its word timing.
            val wordTimed = async {
                document(localizedPath(storefront, trackId), trackId)
                    ?: document(SYLLABLE_LYRICS_PATH.format(storefront, trackId), trackId)
            }
            val lineTimed = async { document(LYRICS_PATH.format(storefront, trackId), trackId) }
            wordTimed.await() ?: lineTimed.await()
        }
    }

    /**
     * The word-timed document, asked for a translation into the device's language and for a
     * pronunciation of Japanese, Korean and Chinese lines. The query is part of the path because the
     * script is asked for once per language.
     */
    private fun localizedPath(storefront: String, trackId: String): String {
        val language = translationLanguage()
        return SYLLABLE_LYRICS_PATH.format(storefront, trackId) + "?" + listOf(
            // The plain language tag is what every other request sends; the two bracketed ones are
            // what the localizations answer to.
            "l=$language",
            "l%5Blyrics%5D=$language",
            PRONUNCIATION_SCRIPTS.joinToString("&") { "l%5Bscript%5D=$it" },
            "extend=ttmlLocalizations",
        ).joinToString("&")
    }

    private suspend fun document(path: String, trackId: String): String? = try {
        http.get(path)
            .children("data").firstOrNull()
            ?.child("attributes")
            ?.let { attributes ->
                attributes.text("ttmlLocalizations")?.takeIf(String::isNotBlank) ?: attributes.text("ttml")
            }
            ?.takeIf(String::isNotBlank)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failed: Exception) {
        Timber.tag(TAG).d("lyrics unavailable for %s at %s (%s)", trackId, path, failed.javaClass.simpleName)
        null
    }

    /** The device's language as the tag Apple answers translations to. */
    private fun translationLanguage(locale: Locale = Locale.getDefault()): String {
        val language = locale.language.lowercase(Locale.ROOT)
        if (language.isBlank()) return FALLBACK_LANGUAGE
        if (language == "zh") {
            val traditional = locale.script.equals("Hant", ignoreCase = true) ||
                locale.country.uppercase(Locale.ROOT) in TRADITIONAL_CHINESE_REGIONS
            return if (traditional) "zh-Hant-TW" else "zh-Hans-CN"
        }
        val region = locale.country.uppercase(Locale.ROOT).ifBlank { DEFAULT_REGIONS[language] ?: "US" }
        return "$language-$region"
    }

    /** Library rows carry their own ids; only the numeric Adam id addresses a catalog song. */
    private fun isCatalogSongId(value: String): Boolean =
        value.isNotEmpty() && value.length <= MAX_ID_LENGTH && value.all { it in '0'..'9' }

    private companion object {
        const val TAG = "AppleMusic"
        const val LYRICS_PATH = "/v1/catalog/%s/songs/%s/lyrics"
        const val SYLLABLE_LYRICS_PATH = "/v1/catalog/%s/songs/%s/syllable-lyrics"
        const val MAX_ID_LENGTH = 32
        const val FALLBACK_LANGUAGE = "en-US"

        /** The scripts a pronunciation is asked for; Apple answers only the one the song is written in. */
        val PRONUNCIATION_SCRIPTS = listOf("ja-Latn", "ko-Latn", "zh-Latn")

        /** Regions for a language the device reports without one. */
        val DEFAULT_REGIONS = mapOf(
            "en" to "US", "ja" to "JP", "ko" to "KR", "pt" to "BR", "es" to "ES", "fr" to "FR",
            "de" to "DE", "it" to "IT", "ru" to "RU", "nl" to "NL", "pl" to "PL", "sv" to "SE",
            "tr" to "TR", "ar" to "SA", "hi" to "IN", "id" to "ID", "vi" to "VN", "th" to "TH",
            "uk" to "UA", "ms" to "MY", "fil" to "PH",
        )
        val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")
    }
}
