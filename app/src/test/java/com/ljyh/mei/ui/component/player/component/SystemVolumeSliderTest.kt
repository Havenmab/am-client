package com.ljyh.mei.ui.component.player.component

import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Test

class SystemVolumeSliderTest {
    @Test
    fun fractionIsClampedToTheSupportedVolumeRange() {
        assertEquals(0f, systemVolumeFraction(3, 3, 15), 0f)
        assertEquals(0.5f, systemVolumeFraction(9, 3, 15), 0f)
        assertEquals(1f, systemVolumeFraction(18, 3, 15), 0f)
        assertEquals(0f, systemVolumeFraction(8, 8, 8), 0f)
    }

    @Test
    fun requestedFractionMapsToVolumeStepsAndClampsAtBothEnds() {
        assertEquals(3, systemVolumeLevel(-0.5f, 3, 15))
        assertEquals(9, systemVolumeLevel(0.5f, 3, 15))
        assertEquals(15, systemVolumeLevel(1.5f, 3, 15))
        assertEquals(7, systemVolumeLevel(0.5f, 7, 7))
    }

    @Test
    fun leftSpeakerUsesTheRightSpeakerBaseWithoutWaves() {
        assertEquals("speaker.wave.3.fill", SystemVolumeSpeakerSymbol)
        assertEquals(8.59f, speakerInkWidth(22f, waves = false), .01f)
        assertEquals(19.36f, speakerInkWidth(22f, waves = true), .01f)
    }

    @Test
    fun visibleSpeakerEdgesAlignAndLeaveEqualTrackGapsAcrossDensities() {
        for (density in listOf(1f, 1.5f, 2f, 2.625f, 3f, 3.5f, 4f)) {
            val slot = 22 * density
            val full = speakerInkWidth(slot, waves = true)
            val base = speakerInkWidth(slot, waves = false)
            val bearing = (slot.roundToInt() - full) / 2
            val leftEdge = bearing + speakerTranslation(slot, base.roundToInt(), waves = false)
            val rightStart = bearing + speakerTranslation(slot, full.roundToInt(), waves = true)
            val rightEdge = rightStart + full - full.roundToInt()
            assertEquals(0f, leftEdge, .25f)
            assertEquals(0f, rightEdge, .25f)
            val gap = (12 * density).roundToInt()
            val leftGap = gap + base.roundToInt() - (leftEdge + base)
            val rightGap = gap + rightStart
            assertEquals(leftGap, rightGap, .5f)
        }
    }
}
