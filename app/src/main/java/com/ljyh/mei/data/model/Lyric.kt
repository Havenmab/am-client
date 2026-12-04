package com.ljyh.mei.data.model

import com.google.gson.annotations.SerializedName
import com.ljyh.mei.source.core.BoundSourceFeatures

data class Lyric(
    @SerializedName("code")
    val code: Int,
    @SerializedName("klyric")
    val klyric: Klyric?,
    @SerializedName("lrc")
    val lrc: Lrc?,
    @SerializedName("qfy")
    val qfy: Boolean,
    @SerializedName("romalrc")
    val romalrc: Romalrc?,
    @SerializedName("sfy")
    val sfy: Boolean,
    @SerializedName("sgc")
    val sgc: Boolean,
    @SerializedName("tlyric")
    val tlyric: Tlyric?,
    @SerializedName("ytlrc")
    val ytlrc: Tlyric?,
    @SerializedName("yrc")
    val yrc: Yrc?,
    @SerializedName("pureMusic")
    val pureMusic: Boolean?,
    @SerializedName("uncollected")
    val uncollected: Boolean? = null,
    @SerializedName("yromalrc")
    val yromalrc: Romalrc? = null,
) {
    @Transient
    internal var privateSession: BoundSourceFeatures? = null

    data class Klyric(
        @SerializedName("lyric")
        val lyric: String?,
        @SerializedName("version")
        val version: Int
    )

    data class Lrc(
        @SerializedName("lyric")
        val lyric: String?,
        @SerializedName("version")
        val version: Int
    )

    data class Romalrc(
        @SerializedName("lyric")
        val lyric: String?,
        @SerializedName("version")
        val version: Int
    )

    data class Tlyric(
        @SerializedName("lyric")
        val lyric: String?,
        @SerializedName("version")
        val version: Int
    )

    data class Yrc(
        @SerializedName("lyric")
        val lyric: String?,
        @SerializedName("version")
        val version: Int
    )
}

private val noLyricsLine = Regex("""(?:\[0{1,2}:00(?:[.:]0{1,3})?]\s*)?暂无歌词""")
private val lrcMetadata = Regex("""\[[a-zA-Z]+:[^]]*]""")

internal fun isNeteasePlaceholderLrc(text: String?): Boolean {
    if (text == null || !text.contains("暂无歌词")) return false
    val line = text.lineSequence().map(String::trim).filterNot {
        it.isEmpty() || it.startsWith("{\"t\":") || lrcMetadata.matches(it)
    }.singleOrNull() ?: return false
    return noLyricsLine.matches(line)
}

internal val Lyric.availableLrc: String?
    get() = lrc?.lyric?.takeUnless(::isNeteasePlaceholderLrc)

internal val Lyric.wordTimedTranslation: String?
    get() = ytlrc?.lyric?.takeIf(String::isNotBlank) ?: tlyric?.lyric

internal val Lyric.wordTimedRomanization: String?
    get() = yromalrc?.lyric?.takeIf(String::isNotBlank) ?: romalrc?.lyric

internal fun Lyric.isNeteasePlaceholder(): Boolean = pureMusic != true && yrc?.lyric.isNullOrBlank() &&
    (isNeteasePlaceholderLrc(lrc?.lyric) || uncollected == true && lrc?.lyric.isNullOrBlank())
