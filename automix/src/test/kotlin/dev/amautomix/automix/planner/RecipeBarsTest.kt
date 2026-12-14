package dev.amautomix.automix.planner

import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.catalog.StyleDef
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RecipeBarsTest {
    @Test
    fun catalogDurationWins() {
        val catalog = StyleCatalog.of(
            listOf(
                StyleDef(id = 5, name = "short", durationBars = 2),
                StyleDef(id = 99, name = "custom", durationBars = 6)
            )
        )
        assertEquals(2, RecipeBars.forStyle(5, catalog))
        assertEquals(6, RecipeBars.forStyle(99, catalog))
    }

    @Test
    fun fallsBackWhenCatalogMissingOrNull() {
        val catalog = StyleCatalog.of(
            listOf(StyleDef(id = 5, name = "short", durationBars = null))
        )
        assertEquals(2, RecipeBars.forStyle(5, catalog))
        assertEquals(16, RecipeBars.forStyle(17, catalog))
        assertEquals(10, RecipeBars.forStyle(13, catalog))
        assertEquals(4, RecipeBars.forStyle(15, catalog))
        assertEquals(8, RecipeBars.forStyle(8, catalog))
        assertEquals(8, RecipeBars.forStyle(999, StyleCatalog.EMPTY))
    }

    @Test
    fun fallbackTableMatchesAndMix() {
        assertEquals(2, RecipeBars.fallback(5))
        assertEquals(4, RecipeBars.fallback(16))
        assertEquals(4, RecipeBars.fallback(18))
        assertEquals(4, RecipeBars.fallback(20))
        assertEquals(10, RecipeBars.fallback(14))
        assertEquals(16, RecipeBars.fallback(12))
        assertEquals(16, RecipeBars.fallback(17))
        assertEquals(8, RecipeBars.fallback(1))
    }
}
