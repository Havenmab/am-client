package com.ljyh.mei.source.apple.web

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.ljyh.mei.source.api.SourceArtistMotion
import com.ljyh.mei.source.api.SourceMotionArtwork

/**
 * Tolerant readers for amp-api payloads.
 *
 * The web API is undocumented and its shapes drift between surfaces, so every read here degrades to
 * null/empty instead of throwing: a missing field must not turn a whole page into an error.
 */

internal fun JsonElement?.objectOrNull(): JsonObject? = this?.takeIf { it.isJsonObject }?.asJsonObject

internal fun JsonElement?.arrayOrNull(): JsonArray? = this?.takeIf { it.isJsonArray }?.asJsonArray

internal fun JsonObject?.child(name: String): JsonObject? = this?.get(name).objectOrNull()

internal fun JsonObject?.children(name: String): List<JsonObject> =
    this?.get(name).arrayOrNull()?.mapNotNull { it.objectOrNull() }.orEmpty()

internal fun JsonObject?.text(name: String): String? =
    this?.get(name)?.takeIf { it.isJsonPrimitive }?.asString?.takeIf(String::isNotEmpty)

/** A string array, such as a title's `contentIds`; non-string entries are dropped, not fatal. */
internal fun JsonObject?.strings(name: String): List<String> =
    this?.get(name).arrayOrNull()?.mapNotNull { element ->
        element.takeIf { it.isJsonPrimitive }?.asString
    }.orEmpty()

internal fun JsonObject?.wholeNumber(name: String): Long? =
    this?.get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong

internal fun JsonObject?.integerNumber(name: String): Int? = wholeNumber(name)?.toInt()

/** A fractional number, such as a tempo or a loudness value. */
internal fun JsonObject?.doubleNumber(name: String): Double? =
    this?.get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asDouble

/** A number array, such as beat times in milliseconds; entries that are not numbers are dropped. */
internal fun JsonObject?.longs(name: String): List<Long> =
    this?.get(name).arrayOrNull()?.mapNotNull { element ->
        element.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asLong
    }.orEmpty()

internal fun JsonObject?.flag(name: String): Boolean? =
    this?.get(name)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean

/** Walks a dotted path, for example "attributes.artwork.url". */
internal fun JsonObject?.path(vararg names: String): String? {
    var cursor: JsonObject? = this
    for (name in names.dropLast(1)) {
        cursor = cursor.child(name)
    }
    return cursor.text(names.last())
}

internal fun JsonObject?.relationship(name: String): List<JsonObject> =
    child("relationships")?.child(name)?.children("data").orEmpty()

internal fun JsonObject?.relationshipTotal(name: String): Int? =
    child("relationships")?.child(name)?.child("meta")?.integerNumber("total")

/** The id shape every ref handed to the host must have: safe to interpolate into a URL path. */
internal val APPLE_CONTENT_ID = Regex("[A-Za-z0-9._-]{1,120}")

/**
 * The catalog (Adam) id a library row points at, or null when the payload carries none.
 *
 * amp-api keys a library row by its own id ("i.…", "p.…", "l.…") while catalog endpoints answer only the
 * Adam id, and the payload offers that identity in three places: the `catalog` relationship that
 * `include=catalog` adds, `attributes.playParams`, and the row's `meta`.
 */
internal fun JsonObject?.appleCatalogId(): String? {
    val related = relationship("catalog").firstNotNullOfOrNull { it.text("id") }
    if (related != null && APPLE_CONTENT_ID.matches(related)) return related
    val playParams = child("attributes").child("playParams")
    val meta = child("meta")
    return playParams.text("catalogId")?.takeIf(APPLE_CONTENT_ID::matches)
        // A library row the account made itself only carries its catalog identity as globalId.
        ?: playParams.text("globalId")?.takeIf(APPLE_CONTENT_ID::matches)
        ?: meta.text("catalogId")?.takeIf(APPLE_CONTENT_ID::matches)
        ?: meta.strings("catalogIds").firstOrNull(APPLE_CONTENT_ID::matches)
}

/**
 * Whether [id] keys a library row instead of a catalog resource.
 *
 * A library key is a one-letter prefix ("i.…", "p.…", "l.…") that a catalog path answers with 404.
 * Catalog ids are numeric and catalog playlists are the one prefixed kind ("pl.…"), so a single letter
 * before the dot tells the two apart.
 */
internal fun isAppleLibraryKey(id: String): Boolean =
    id.length > 2 && id[1] == '.' && id[0].isLetter()

/**
 * amp-api artwork URLs are templates such as "…/{w}x{h}bb.jpg". The server rejects an unresolved
 * template, so every URL handed to the host is filled in here.
 */
internal fun artworkTemplate(url: String?, edgePx: Int = DEFAULT_ARTWORK_EDGE): String {
    val template = url?.takeIf(String::isNotBlank) ?: return ""
    val edge = edgePx.coerceIn(MIN_ARTWORK_EDGE, MAX_ARTWORK_EDGE).toString()
    return template.replace("{w}", edge).replace("{h}", edge).replace("{f}", "jpg")
}

/**
 * The editorial motion clips of a cover, read from a resource's `attributes.editorialVideo`. Apple
 * publishes the same clip under two names for each shape; the tall 3:4 one and the square one are
 * what a page uses by its size.
 */
internal fun JsonObject?.motionArtwork(): SourceMotionArtwork? {
    val video = this?.child("editorialVideo") ?: return null
    val tall = video.child("motionTallVideo3x4") ?: video.child("motionDetailTall")
    val square = video.child("motionSquareVideo1x1") ?: video.child("motionDetailSquare")
    return SourceMotionArtwork(
        tallUrl = tall.motionClip(),
        squareUrl = square.motionClip(),
        tallBgColor = tall.motionBackground(),
        squareBgColor = square.motionBackground(),
        tallPreviewUrl = tall.motionPreview(),
    ).takeUnless(SourceMotionArtwork::isEmpty)
}

internal fun JsonObject?.artistMotion(wide: Boolean): SourceArtistMotion? {
    val clip = child("editorialVideo").child(if (wide) "motionArtistWide16x9" else "motionArtistSquare1x1")
    val videoUrl = AppleMusicFeedCards.httpsUrl(clip.text("video")) ?: return null
    val preview = clip.child("previewFrame")
    val editorial = child("editorialArtwork").child(if (wide) "centeredFullscreenBackground" else "vipSquare")
    val hero = child("hero") ?: children("hero").firstNotNullOfOrNull { entry ->
        entry.children("content").firstNotNullOfOrNull { it.child("artwork") }
    }
    val pictures = listOf(preview, editorial, hero)
    return SourceArtistMotion(
        videoUrl = videoUrl,
        previewUrl = pictures.firstNotNullOfOrNull {
            val url = AppleMusicFeedCards.templateUrl(it, 3840, if (wide) 2160 else 3840)
            AppleMusicFeedCards.httpsUrl(url.replace("{c}", "bb"))
        },
        backgroundRgb = pictures.firstNotNullOfOrNull { it.backgroundHex()?.toInt(16) },
    )
}

private fun JsonObject?.motionClip(): String? = this?.text("video")?.takeIf { it.startsWith("https://") }

/** The clip's still frame at the size a full-screen cover is shown at. */
private fun JsonObject?.motionPreview(): String? = this?.child("previewFrame")?.text("url")
    ?.takeIf { it.startsWith("https://") }
    ?.let { artworkTemplate(it, 1600) }

/** The colour a page tints its background from; Apple publishes it beside the clip's preview frame. */
private fun JsonObject?.motionBackground(): String? = child("previewFrame").backgroundHex()

private val BACKGROUND_HEX = Regex("[0-9a-fA-F]{6}")
private fun JsonObject?.backgroundHex(): String? = text("bgColor")?.removePrefix("#")?.takeIf(BACKGROUND_HEX::matches)

/** Callers pass a resource's `attributes` object, which carries `artwork` directly. */
internal fun JsonObject?.artworkUrl(edgePx: Int = DEFAULT_ARTWORK_EDGE): String =
    artworkTemplate(path("artwork", "url"), edgePx)

/** Release dates arrive as "2001", "2001-05" or a full timestamp depending on the resource. */
internal fun releaseDateEpochMs(value: String?): Long? {
    val text = value?.trim()?.takeIf(String::isNotEmpty) ?: return null
    return runCatching { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }
        .recoverCatching { java.time.LocalDateTime.parse(text).toInstant(java.time.ZoneOffset.UTC).toEpochMilli() }
        .recoverCatching {
            when (text.length) {
                4 -> java.time.LocalDate.of(text.toInt(), 1, 1)
                7 -> java.time.LocalDate.parse(text + "-01")
                else -> java.time.LocalDate.parse(text)
            }.atStartOfDay().toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
        }
        .getOrNull()
}

/**
 * Apple joins several artists with ", ". Only that separator is split on purpose: "&" is part of many
 * single artist names (Simon & Garfunkel) and a wrong split corrupts matching and artwork lookups.
 */
internal fun splitArtistNames(artistName: String?): List<String> =
    artistName?.split(", ")
        ?.map(String::trim)
        ?.filter(String::isNotBlank)
        .orEmpty()

// Cards render around 140-160dp, so 300px is already oversampled on a 2x display; the 600px variant was
// four times the bytes over a CDN that is measurably slow from some networks.
private const val DEFAULT_ARTWORK_EDGE = 300
private const val MIN_ARTWORK_EDGE = 64
private const val MAX_ARTWORK_EDGE = 3000
