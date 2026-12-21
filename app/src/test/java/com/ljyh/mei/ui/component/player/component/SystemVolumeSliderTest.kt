package com.ljyh.mei.ui.component.player.component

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
        assertEquals(0.47f, SystemVolumeSpeakerBaseClipRightFraction, 0f)
    }
}
