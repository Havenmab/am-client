package dev.amautomix.automix.planner

import dev.amautomix.automix.catalog.StyleCatalog

/**
 * Bars per transition style.
 *
 * Priority (automix-impl.md Stage 2):
 *   1. the style's JSON duration field,
 *   2. the And-Mix fallback table.
 */
object RecipeBars {
    fun fallback(styleId: Int): Int = when (styleId) {
        5 -> 2
        15, 16, 18, 20 -> 4
        13, 14 -> 10
        12, 17 -> 16
        else -> 8
    }

    fun forStyle(styleId: Int, catalog: StyleCatalog?): Int {
        val fromCatalog = catalog?.byId(styleId)?.durationBars
        return if (fromCatalog != null && fromCatalog > 0) fromCatalog else fallback(styleId)
    }
}
