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

private val TRADITIONAL_CHINESE_REGIONS = setOf("TW", "HK", "MO")
