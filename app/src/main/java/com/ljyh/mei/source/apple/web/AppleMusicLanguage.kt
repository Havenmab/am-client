package com.ljyh.mei.source.apple.web

import java.util.Locale

/**
 * The language tag the feed requests send.
 *
 * Apple localizes a response by this tag, and only these four change the copy the app shows; every other
 * language falls back to en-US, which is what the web player sends when it has nothing better. Editorial
 * groupings ignore the tag entirely — their titles are the storefront editor own copy — so this is only
 * used where it really changes a response.
 */
internal fun feedLanguage(locale: Locale = Locale.getDefault()): String =
    when (locale.language.lowercase(Locale.ROOT)) {
        "zh" -> if (locale.script == "Hant" || locale.country in TRADITIONAL_CHINESE_REGIONS) "zh-TW" else "zh-CN"
        "ja" -> "ja-JP"
        else -> "en-US"
    }

/**
 * The language lyrics ask a translation for, as the tag Apple answers to: the device's language, with
 * Chinese split by script. The same tag is what the parser prefers when a document offers several.
 */
internal fun lyricTranslationLanguage(locale: Locale = Locale.getDefault()): String {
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

private const val FALLBACK_LANGUAGE = "en-US"

private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")

/** Regions for a language the device reports without one. */
private val DEFAULT_REGIONS = mapOf(
    "en" to "US", "ja" to "JP", "ko" to "KR", "pt" to "BR", "es" to "ES", "fr" to "FR",
    "de" to "DE", "it" to "IT", "ru" to "RU", "nl" to "NL", "pl" to "PL", "sv" to "SE",
    "tr" to "TR", "ar" to "SA", "hi" to "IN", "id" to "ID", "vi" to "VN", "th" to "TH",
    "uk" to "UA", "ms" to "MY", "fil" to "PH",
)
