package com.ljyh.mei.ui.screen.artist

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistMotionCoverTest {
    @Test fun phoneUsesSquareAndWideCoverFitsTheViewport() {
        assertEquals(400.dp, artistMotionHeight(400.dp, 820.dp, wide = false))
        assertEquals(600.dp, artistMotionHeight(1200.dp, 800.dp, wide = true))
        assertEquals(320.dp, artistMotionHeight(940.dp, 320.dp, wide = true))
    }

    @Test fun pullingTheListKeepsTheTopCoveredAndStretchesTheBottom() {
        val frame = artistMotionTransform(120f, 960f, 2f)
        assertEquals(0f, frame.translation, 0f)
        assertEquals(1080f, frame.scale * 960f, 0.01f)
        assertEquals(1f, frame.alpha, 0f)
        assertEquals(0f, frame.blur, 0f)
    }

    @Test fun scrollFadesMonotonicallyAndBlursAfter100Dp() {
        val frames = (0..1000 step 10).map { artistMotionTransform(-it.toFloat(), 1000f, 2f) }
        assertEquals(1f, frames.first().alpha, 0f)
        assertEquals(-80f, frames[20].translation, 0.01f)
        assertEquals(0f, frames[20].blur, 0f)
        assertTrue(frames[21].blur > 0f)
        assertTrue(frames.zipWithNext().all { (a, b) -> a.alpha >= b.alpha && a.blur <= b.blur })
        assertTrue(frames.all { it.scale in 1f..1.05f && it.alpha in 0f..1f })
        assertEquals(0f, frames.last().alpha, 0f)
    }

    @Test fun backgroundKeepsDarkColorsAndReducesBrightLuminance() {
        val dark = Color(0xFF070706)
        assertEquals(dark, artistPageColor(dark))
        val bright = Color(0xFF8FCDD2)
        assertEquals(bright.luminance() * 0.6f, artistPageColor(bright).luminance(), 0.005f)
    }
}
