package com.ljyh.mei.ui.component.player.component.applemusic

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PortraitArtworkTest {
    @Test fun videoUsesFullWidthAndTheJoinIsCoveredBeforeTheControls() {
        for ((width, height, title) in listOf(
            Triple(1080f, 1920f, 1200f),
            Triple(1080f, 2400f, 1560f),
            Triple(1179f, 2556f, 1600f),
            Triple(800f, 960f, 420f),
        )) {
            val band = portraitArtworkBand(width, height, title)
            assertEquals(width * 4f / 3f, band.videoHeight, 0.5f)
            assertTrue(band.blurTop > 0f && band.blurTop < band.opaqueTop)
            assertTrue(band.opaqueTop < minOf(title, band.videoHeight))
            assertTrue(band.blurEnd > band.opaqueTop && band.blurEnd <= height)
        }
    }

    @Test fun theCardFadesInOnlyDuringTheSecondHalf() {
        assertEquals(0f, portraitCardAlpha(-0.1f), 0f)
        assertEquals(0f, portraitCardAlpha(0.5f), 0f)
        assertEquals(0.5f, portraitCardAlpha(0.75f), 0f)
        assertEquals(1f, portraitCardAlpha(1.1f), 0f)
    }

    @Test fun portraitKeepsItsAspectAndTracksTheMovingCardInBothDirections() {
        val viewport = Size(400f, 880f)
        val album = Rect(26f, 108f, 374f, 456f)
        val header = Rect(28f, 72f, 96f, 140f)
        fun frame(p: Float): Rect {
            val square = appleMusicArtworkFrame(album, header, 12f, 10f, 16f, 1f, p)
            return portraitArtworkBounds(viewport, square.bounds, p)
        }
        assertEquals(Rect(0f, 0f, 400f, 880f), frame(0f))
        val middle = frame(0.5f)
        assertEquals(13.5f, middle.left, 0.001f)
        assertEquals(45f, middle.top, 0.001f)
        assertEquals(304f, middle.width, 0.001f)
        assertEquals(header.topLeft, frame(1f).topLeft)
        assertEquals(header.width, frame(1f).width, 0.001f)
        for (i in 0..100) {
            val p = i / 100f
            val rect = frame(p)
            assertEquals(viewport.height / viewport.width, rect.height / rect.width, 0.001f)
            assertTrue(rect.width >= frame((p + 0.01f).coerceAtMost(1f)).width)
        }
    }
}
