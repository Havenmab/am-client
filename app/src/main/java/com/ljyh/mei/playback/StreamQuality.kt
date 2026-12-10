package com.ljyh.mei.playback

/**
 * The rendition a source actually served, as opposed to the one that was asked for: the tier plus the
 * numbers behind it. A source reports it with every resource, so the player shows what is really
 * playing and never the wish.
 */
data class StreamQuality(
    val tier: Tier,
    val bitDepth: Int = 0,
    val sampleRate: Int = 0,
    val kbps: Int = 0,
) {
    enum class Tier { EFFICIENT, HIGH, LOSSLESS, HIRES, ATMOS, SPATIAL }

    /** Lossless renditions carry a bit depth; the lossy ones only a bit rate. */
    val isLossless: Boolean get() = tier == Tier.LOSSLESS || tier == Tier.HIRES

    /** A lossy stream is not worth a badge: only lossless and spatial renditions are announced. */
    val showsBadge: Boolean get() = tier != Tier.HIGH && tier != Tier.EFFICIENT

    /** The wire form sources and the database use (`hires:24:192000`, `high:256`, `atmos:768`). */
    fun format(): String = when (tier) {
        Tier.EFFICIENT -> "efficient:$kbps"
        Tier.HIGH -> "high:$kbps"
        Tier.LOSSLESS, Tier.HIRES -> "${tier.name.lowercase()}:$bitDepth:$sampleRate"
        Tier.ATMOS -> "atmos:$kbps"
        Tier.SPATIAL -> "spatial:$kbps"
    }

    companion object {
        /** Parses [format]; null for anything that is not a served rendition (a request, a legacy name). */
        fun parse(text: String?): StreamQuality? {
            val parts = text?.trim()?.lowercase()?.split(':') ?: return null
            val numbers = parts.drop(1).map { it.toIntOrNull() ?: return null }
            return when {
                parts[0] == "efficient" && numbers.size == 1 ->
                    StreamQuality(Tier.EFFICIENT, kbps = numbers[0])
                parts[0] == "high" && numbers.size == 1 -> StreamQuality(Tier.HIGH, kbps = numbers[0])
                parts[0] == "lossless" && numbers.size == 2 ->
                    StreamQuality(Tier.LOSSLESS, bitDepth = numbers[0], sampleRate = numbers[1])
                parts[0] == "hires" && numbers.size == 2 ->
                    StreamQuality(Tier.HIRES, bitDepth = numbers[0], sampleRate = numbers[1])
                parts[0] == "atmos" && numbers.size == 1 -> StreamQuality(Tier.ATMOS, kbps = numbers[0])
                parts[0] == "spatial" && numbers.size == 1 -> StreamQuality(Tier.SPATIAL, kbps = numbers[0])
                else -> null
            }
        }
    }
}
