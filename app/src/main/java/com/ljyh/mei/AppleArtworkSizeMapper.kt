package com.ljyh.mei

import coil3.map.Mapper
import coil3.request.Options
import coil3.size.pxOrElse
import com.ljyh.mei.utils.appleArtworkEdge
import kotlin.math.roundToInt

/**
 * Apple publishes every cover as a template whose size is part of its address, and the host models
 * carry a small one (300 px) because that is all a list row needs. An image request asks for the edge
 * its own layout measured, so a large cover is fetched large and a small one stays small.
 *
 * Only Apple's artwork hosts are rewritten, and only the size already in the address: a cover that is
 * not a size template is left alone.
 */
internal object AppleArtworkSizeMapper : Mapper<String, String> {
    private val sizeInPath = Regex("""/(\d+)x(\d+)(?=[^/]*$)""")

    override fun map(data: String, options: Options): String? {
        if (!data.contains(ARTWORK_HOST)) return null
        val requested = maxOf(options.size.width.pxOrElse { 0 }, options.size.height.pxOrElse { 0 })
        if (requested <= 0) return null
        val match = sizeInPath.find(data) ?: return null
        val width = match.groupValues[1].toIntOrNull() ?: return null
        val height = match.groupValues[2].toIntOrNull() ?: return null
        val longest = maxOf(width, height)
        if (longest <= 0) return null
        // Preserve the extra detail of large previews while keeping ordinary covers capped.
        val limit = longest.coerceIn(MAX_EDGE, MAX_PREVIEW_EDGE)
        val edge = (requested * OVERSAMPLE).roundToInt().coerceIn(MIN_EDGE, limit)
        return data.appleArtworkEdge(edge)
    }

    private const val ARTWORK_HOST = "mzstatic.com/"
    private const val OVERSAMPLE = 1.25f
    private const val MIN_EDGE = 64
    private const val MAX_EDGE = 3000
    private const val MAX_PREVIEW_EDGE = 3840
}
