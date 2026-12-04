package com.havenmab.amclient.core.player

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerStateTest {
    @Test
    fun progressIsZeroWhenDurationIsUnknown() {
        assertEquals(0f, PlayerState(positionMs = 5_000L).progress, 0f)
    }

    @Test
    fun progressIsFractionOfDuration() {
        assertEquals(0.25f, PlayerState(positionMs = 30_000L, durationMs = 120_000L).progress, 1e-6f)
    }

    @Test
    fun progressIsClampedToOne() {
        assertEquals(1f, PlayerState(positionMs = 130_000L, durationMs = 120_000L).progress, 0f)
    }
}
