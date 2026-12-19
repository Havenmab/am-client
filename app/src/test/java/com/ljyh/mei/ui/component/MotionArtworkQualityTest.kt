package com.ljyh.mei.ui.component

import androidx.media3.common.C
import androidx.media3.common.TrackSelectionParameters
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionArtworkQualityTest {
    private val defaults = TrackSelectionParameters.Builder().setViewportSize(1080, 720, true).build()

    @Test fun highQualityUsesTheBestSupportedTrackEvenInASmallWindow() {
        val params = defaults.forMotionArtwork(preferHighestQuality = true)
        assertTrue(params.forceHighestSupportedBitrate)
        assertEquals(Int.MAX_VALUE, params.viewportWidth)
        assertEquals(Int.MAX_VALUE, params.viewportHeight)
        assertFalse(params.isViewportSizeLimitedByPhysicalDisplaySize)
        assertTrue(C.TRACK_TYPE_AUDIO in params.disabledTrackTypes)
    }

    @Test fun adaptivePlaybackRetainsViewportLimitsAndStaysMuted() {
        val params = defaults.forMotionArtwork(preferHighestQuality = false)
        assertFalse(params.forceHighestSupportedBitrate)
        assertEquals(1080, params.viewportWidth)
        assertEquals(720, params.viewportHeight)
        assertTrue(C.TRACK_TYPE_AUDIO in params.disabledTrackTypes)
    }
}
