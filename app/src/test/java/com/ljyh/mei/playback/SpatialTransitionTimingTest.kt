package com.ljyh.mei.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpatialTransitionTimingTest {

    private fun timing(
        startOffsetMs: Long? = 1115L,
        endOffsetMs: Long? = 1115L,
        stereoLeadingSilenceMs: Long? = 171L,
        spatialLeadingSilenceMs: Long? = 1257L,
        stereoTrailingSilenceMs: Long? = 4197L,
        spatialTrailingSilenceMs: Long? = 1577L,
        alignmentDurationLimitMs: Long? = null,
        timeDriftMs: Double? = 15.0,
        isCloseMatch: Boolean? = true,
        isLongAudio: Boolean? = false,
        version: Int? = 4,
        offsetPoints: List<Pair<Long, Long>> = listOf(0L to 1115L, 201618L to 1115L),
        supportsSmartTransitions: Boolean? = true,
        isMissingEditList: Boolean = false,
    ) = SpatialTimingInput(
        startOffsetMs = startOffsetMs,
        endOffsetMs = endOffsetMs,
        stereoLeadingSilenceMs = stereoLeadingSilenceMs,
        spatialLeadingSilenceMs = spatialLeadingSilenceMs,
        stereoTrailingSilenceMs = stereoTrailingSilenceMs,
        spatialTrailingSilenceMs = spatialTrailingSilenceMs,
        alignmentDurationLimitMs = alignmentDurationLimitMs,
        timeDriftMs = timeDriftMs,
        isCloseMatch = isCloseMatch,
        isLongAudio = isLongAudio,
        version = version,
        offsetPoints = offsetPoints,
        supportsSmartTransitions = supportsSmartTransitions,
        isMissingEditList = isMissingEditList,
    )

    private fun constantOffsetTiming(offsetMs: Long) = timing(
        startOffsetMs = offsetMs,
        endOffsetMs = offsetMs,
        stereoLeadingSilenceMs = null,
        spatialLeadingSilenceMs = null,
        stereoTrailingSilenceMs = null,
        spatialTrailingSilenceMs = null,
        offsetPoints = listOf(0L to offsetMs),
    )

    private fun basePlan() = SmartAutoMixPlan(
        outgoingStartMs = 20_000L,
        incomingStartMs = 30_000L,
        durationMs = 8_000L,
        outgoingEndRate = 1.0f,
        incomingStartRate = 1.0f,
        confidence = 0.9,
        outgoingSpanMs = 8_000L,
        incomingSpanMs = 8_000L,
    )

    @Test
    fun blindingLightsConstantOffsetMatchesSpatialLeadingSilenceWithinTolerance() {
        val t = timing()
        val map = SpatialTimeMap.create(t)
        assertNotNull(map)
        map!!
        assertEquals(1115.0, map.offsetAtStereoMs(171.0), 0.0001)
        assertEquals(1115.0, map.offsetAtStereoMs(-50.0), 0.0001)
        assertEquals(1115.0, map.offsetAtStereoMs(300_000.0), 0.0001)
        assertEquals(1286.0, map.stereoToSpatialMs(171.0), 0.0001)
        assertEquals(1257.0, map.stereoToSpatialMs(171.0), 29.0)
        assertEquals(198_466L, expectedSpatialDurationMs(200_000L, t))
        assertEquals(198_466L, spatialEffectiveDurationMs(200_000L, t, 0L))
        assertEquals(197_123L, spatialEffectiveDurationMs(200_000L, t, 197_123L))

        val policy = spatialSidePolicy(true, 200_000L, t)
        assertEquals(SpatialTransitionComplexity.ALL, policy.complexity)
        assertEquals(198_466L, policy.expectedSpatialDurationMs)
        assertNotNull(policy.timeMap)
    }

    @Test
    fun interpolatedOffsetsBetweenCustomPointsAndBeforeAfterBounds() {
        val t = timing(
            startOffsetMs = 50L,
            endOffsetMs = 700L,
            offsetPoints = listOf(3000L to 500L, 1000L to 100L),
        )
        val map = SpatialTimeMap.create(t)!!
        assertEquals(50.0, map.offsetAtStereoMs(500.0), 1e-6)
        assertEquals(100.0, map.offsetAtStereoMs(1000.0), 1e-6)
        assertEquals(300.0, map.offsetAtStereoMs(2000.0), 1e-6)
        assertEquals(500.0, map.offsetAtStereoMs(3000.0), 1e-6)
        assertEquals(700.0, map.offsetAtStereoMs(4000.0), 1e-6)
        assertEquals(2300.0, map.stereoToSpatialMs(2000.0), 1e-6)

        val noBounds = SpatialTimeMap.create(
            t.copy(startOffsetMs = null, endOffsetMs = null)
        )!!
        assertEquals(100.0, noBounds.offsetAtStereoMs(0.0), 1e-6)
        assertEquals(500.0, noBounds.offsetAtStereoMs(10_000.0), 1e-6)
    }

    @Test
    fun roundTripConversionErrorBelowHalfMillisecondForVariableOffsets() {
        val map = SpatialTimeMap.create(
            timing(
                startOffsetMs = 0L,
                endOffsetMs = -500L,
                offsetPoints = listOf(0L to 0L, 10_000L to 2000L, 20_000L to -500L),
            )
        )!!
        val stereoSamples = listOf(0.0, 50.0, 2500.0, 12345.6, 19_999.0, 25_000.0, 50_000.0)
        for (s in stereoSamples) {
            val back = map.spatialToStereoMs(map.stereoToSpatialMs(s))
            assertEquals(s, back, 0.5)
        }
        for (spatial in listOf(1000.0, 15_000.0, 19_876.3, 30_000.0)) {
            val stereo = map.spatialToStereoMs(spatial)
            assertEquals(spatial, map.stereoToSpatialMs(stereo), 0.5)
        }
    }

    @Test
    fun expectedSpatialDurationFallbackAndMissingMap() {
        val partial = timing(
            stereoLeadingSilenceMs = null,
            startOffsetMs = 1200L,
        )
        assertEquals(201_200L, expectedSpatialDurationMs(200_000L, partial))

        val noInfo = timing(
            stereoLeadingSilenceMs = null,
            startOffsetMs = null,
            offsetPoints = emptyList(),
        )
        assertNull(expectedSpatialDurationMs(200_000L, noInfo))
        assertNull(SpatialTimeMap.create(noInfo))
        assertNull(expectedSpatialDurationMs(200_000L, null))
        assertEquals(200_000L, spatialEffectiveDurationMs(200_000L, noInfo, 0L))

        val policy = spatialSidePolicy(true, 200_000L, noInfo)
        assertNull(policy.timeMap)
        assertEquals(SpatialTransitionComplexity.FALLBACK_ONLY, policy.complexity)
    }

    @Test
    fun mixedSpatialAndStereoPlanMapsOnlySpatialSide() {
        val outPolicy = spatialSidePolicy(true, 200_000L, constantOffsetTiming(1000L))
        val inPolicy = spatialSidePolicy(false, 200_000L, timing())
        assertEquals(SpatialTransitionComplexity.ALL, inPolicy.complexity)
        assertNull(inPolicy.timeMap)
        assertFalse(inPolicy.forceCrossfadeFallback)

        val plan = basePlan().copy(outgoingSpanMs = 6000L, incomingSpanMs = 0L)
        val result = convertStereoPlanToPlaybackTimeline(
            plan = plan,
            outgoingPolicy = outPolicy,
            incomingPolicy = inPolicy,
            outgoingExpectedStereoMs = 200_000L,
            outgoingActualMs = 0L,
            incomingExpectedStereoMs = 100_000L,
            incomingActualMs = 0L,
        )
        assertNotNull(result)
        result!!
        assertTrue(result.outgoingIsSpatial)
        assertFalse(result.incomingIsSpatial)
        assertEquals(20_000L, result.stereoOutgoingStartMs)
        assertEquals(30_000L, result.stereoIncomingStartMs)
        assertEquals(21_000L, result.plan.outgoingStartMs)
        assertEquals(6000L, result.plan.outgoingSpanMs)
        assertEquals(30_000L, result.plan.incomingStartMs)
        assertEquals(0L, result.plan.incomingSpanMs)
        assertEquals(8000L, result.plan.durationMs)
    }

    @Test
    fun overLongRegionIsClippedToEffectiveDurationAndShortRegionRejected() {
        val outPolicy = spatialSidePolicy(true, 100_000L, constantOffsetTiming(10_000L))
        val inPolicy = spatialSidePolicy(false, 200_000L, null)
        val longPlan = basePlan().copy(outgoingStartMs = 90_000L, outgoingSpanMs = 20_000L)
        val clipped = convertStereoPlanToPlaybackTimeline(
            plan = longPlan,
            outgoingPolicy = outPolicy,
            incomingPolicy = inPolicy,
            outgoingExpectedStereoMs = 100_000L,
            outgoingActualMs = 110_000L,
            incomingExpectedStereoMs = 200_000L,
            incomingActualMs = 0L,
        )
        assertNotNull(clipped)
        // Tail-authored window keeps its full mapped length anchored to the actual asset end.
        assertEquals(90_000L, clipped!!.plan.outgoingStartMs)
        assertEquals(20_000L, clipped.plan.outgoingSpanMs)

        // Explicit-span BeatMatched region with tiny span below min duration is rejected; crossfade span=0 is kept.
        val tinyBeatPlan = basePlan().copy(outgoingStartMs = 50_000L, outgoingSpanMs = 200L)
        assertNull(
            convertStereoPlanToPlaybackTimeline(
                plan = tinyBeatPlan,
                outgoingPolicy = outPolicy,
                incomingPolicy = inPolicy,
                outgoingExpectedStereoMs = 100_000L,
                outgoingActualMs = 110_000L,
                incomingExpectedStereoMs = 200_000L,
                incomingActualMs = 0L,
            )
        )
        assertNotNull(
            convertStereoPlanToPlaybackTimeline(
                plan = tinyBeatPlan.copy(outgoingSpanMs = 0L, durationMs = 2_000L),
                outgoingPolicy = outPolicy,
                incomingPolicy = inPolicy,
                outgoingExpectedStereoMs = 100_000L,
                outgoingActualMs = 110_000L,
                incomingExpectedStereoMs = 200_000L,
                incomingActualMs = 0L,
            )
        )
    }

    @Test
    fun regionStartingBeyondEffectiveDurationReturnsNull() {
        val outPolicy = spatialSidePolicy(true, 100_000L, constantOffsetTiming(10_000L))
        val inPolicy = spatialSidePolicy(false, 200_000L, null)
        val plan = basePlan().copy(outgoingStartMs = 105_000L, outgoingSpanMs = 2000L)
        assertNull(
            convertStereoPlanToPlaybackTimeline(
                plan = plan,
                outgoingPolicy = outPolicy,
                incomingPolicy = inPolicy,
                outgoingExpectedStereoMs = 100_000L,
                outgoingActualMs = 110_000L,
                incomingExpectedStereoMs = 200_000L,
                incomingActualMs = 0L,
            )
        )
    }

    @Test
    fun zeroSpanStaysZeroWhenUnclippedButFilledWhenClipped() {
        val outPolicy = spatialSidePolicy(true, 100_000L, constantOffsetTiming(10_000L))
        val inPolicy = spatialSidePolicy(false, 200_000L, null)
        val zeroSpanPlan = basePlan().copy(outgoingStartMs = 90_000L, outgoingSpanMs = 0L, durationMs = 30_000L)
        val result = convertStereoPlanToPlaybackTimeline(
            plan = zeroSpanPlan,
            outgoingPolicy = outPolicy,
            incomingPolicy = inPolicy,
            outgoingExpectedStereoMs = 100_000L,
            outgoingActualMs = 110_000L,
            incomingExpectedStereoMs = 200_000L,
            incomingActualMs = 0L,
        )!!
        assertEquals(80_000L, result.plan.outgoingStartMs)
        assertEquals(0L, result.plan.outgoingSpanMs)
        assertEquals(30_000L, result.plan.durationMs)
    }

    @Test
    fun supportsSmartTransitionsFalseIsHardGateOnEitherSide() {
        val stereoBlocked = spatialSidePolicy(false, 200_000L, timing(supportsSmartTransitions = false))
        assertEquals(SpatialTransitionComplexity.NO_TRANSITION, stereoBlocked.complexity)
        assertFalse(stereoBlocked.forceCrossfadeFallback)
        assertNull(stereoBlocked.timeMap)

        val spatialBlocked = spatialSidePolicy(true, 200_000L, timing(supportsSmartTransitions = false))
        assertEquals(SpatialTransitionComplexity.NO_TRANSITION, spatialBlocked.complexity)
        assertFalse(spatialBlocked.forceCrossfadeFallback)

        val good = spatialSidePolicy(true, 200_000L, timing())
        assertEquals(SpatialTransitionComplexity.NO_TRANSITION, spatialComplexityForPair(spatialBlocked, good))
        assertEquals(SpatialTransitionComplexity.NO_TRANSITION, spatialComplexityForPair(good, stereoBlocked))
        assertTrue(spatialPairForbidsSmartTransition(good, spatialBlocked))
        assertFalse(spatialPairForbidsSmartTransition(good, good))
        for (kind in SpatialCandidateKind.values()) {
            assertFalse(spatialCandidateAllowed(kind, spatialBlocked, SpatialTransitionComplexity.NO_TRANSITION))
        }
    }

    @Test
    fun complexityFollowsTimeDriftConfidenceAndCloseMatch() {
        assertEquals(25.0, HIGH_CONFIDENCE_TIME_DRIFT_MS, 0.0)
        assertEquals(SpatialTransitionComplexity.ALL, spatialSidePolicy(true, 200_000L, timing(timeDriftMs = 15.0, isCloseMatch = true)).complexity)
        assertEquals(SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK, spatialSidePolicy(true, 200_000L, timing(timeDriftMs = 15.0, isCloseMatch = false)).complexity)
        assertEquals(SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK, spatialSidePolicy(true, 200_000L, timing(timeDriftMs = 15.0, isCloseMatch = null)).complexity)
        assertEquals(SpatialTransitionComplexity.ALL, spatialSidePolicy(true, 200_000L, timing(timeDriftMs = 25.0, isCloseMatch = true)).complexity)
        assertEquals(SpatialTransitionComplexity.ALL, spatialSidePolicy(true, 200_000L, timing(timeDriftMs = -25.0, isCloseMatch = true)).complexity)
        assertEquals(SpatialTransitionComplexity.FALLBACK_ONLY, spatialSidePolicy(true, 200_000L, timing(timeDriftMs = 25.01, isCloseMatch = true)).complexity)
        assertEquals(SpatialTransitionComplexity.FALLBACK_ONLY, spatialSidePolicy(true, 200_000L, timing(timeDriftMs = Double.NaN, isCloseMatch = true)).complexity)
        assertEquals(SpatialTransitionComplexity.FALLBACK_ONLY, spatialSidePolicy(true, 200_000L, timing(timeDriftMs = null, isCloseMatch = true)).complexity)
    }

    @Test
    fun severeTimingVersionMissingEditListAndMapCaps() {
        val longOverLimit = timing(isLongAudio = true, alignmentDurationLimitMs = 180_000L, timeDriftMs = 10.0, isCloseMatch = true)
        assertEquals(SpatialTransitionComplexity.FALLBACK_ONLY, spatialSidePolicy(true, 200_000L, longOverLimit).complexity)
        assertEquals(SpatialTransitionComplexity.ALL, spatialSidePolicy(false, 200_000L, longOverLimit).complexity)
        assertEquals(SpatialTransitionComplexity.ALL, spatialSidePolicy(true, 180_000L, longOverLimit).complexity)

        val newVersion = spatialSidePolicy(true, 200_000L, timing(version = 5))
        assertEquals(SpatialTransitionComplexity.FALLBACK_ONLY, newVersion.complexity)
        assertFalse(newVersion.forceCrossfadeFallback)
        assertEquals(SpatialTransitionComplexity.ALL, spatialSidePolicy(true, 200_000L, timing(version = 4)).complexity)

        val missingEdit = spatialSidePolicy(true, 200_000L, timing(isMissingEditList = true))
        assertTrue(missingEdit.forceCrossfadeFallback)
        assertEquals(SpatialTransitionComplexity.FALLBACK_ONLY, missingEdit.complexity)

        val noMap = spatialSidePolicy(true, 200_000L, timing(startOffsetMs = null, offsetPoints = emptyList()))
        assertNull(noMap.timeMap)
        assertEquals(SpatialTransitionComplexity.FALLBACK_ONLY, noMap.complexity)
    }

    @Test
    fun pairComplexityIsMostConservativeIntersection() {
        val all = spatialSidePolicy(false, 200_000L, null)
        val beat = spatialSidePolicy(true, 200_000L, timing(isCloseMatch = false))
        val fallback = spatialSidePolicy(true, 200_000L, timing(timeDriftMs = null))
        assertEquals(SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK, spatialComplexityForPair(all, beat))
        assertEquals(SpatialTransitionComplexity.FALLBACK_ONLY, spatialComplexityForPair(beat, fallback))
        assertEquals(SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK, spatialComplexityForPair(beat, all))
    }

    @Test
    fun candidateFilteringHonorsComplexityForceCrossfadeAndPair() {
        val all = spatialSidePolicy(false, 200_000L, null)
        for (kind in SpatialCandidateKind.values()) {
            assertTrue(spatialCandidateAllowed(kind, all, SpatialTransitionComplexity.ALL))
        }

        val beatPolicy = spatialSidePolicy(true, 200_000L, timing(isCloseMatch = false))
        assertTrue(spatialCandidateAllowed(SpatialCandidateKind.BEAT_MATCHED, beatPolicy, SpatialTransitionComplexity.ALL))
        assertFalse(spatialCandidateAllowed(SpatialCandidateKind.SMART_STYLE, beatPolicy, SpatialTransitionComplexity.ALL))
        assertTrue(spatialCandidateAllowed(SpatialCandidateKind.FALLBACK_CROSSFADE, beatPolicy, SpatialTransitionComplexity.ALL))
        assertTrue(spatialCandidateAllowed(SpatialCandidateKind.FALLBACK_DEADAIR, beatPolicy, SpatialTransitionComplexity.ALL))

        val fallbackPolicy = spatialSidePolicy(true, 200_000L, timing(timeDriftMs = null))
        assertFalse(spatialCandidateAllowed(SpatialCandidateKind.BEAT_MATCHED, fallbackPolicy, SpatialTransitionComplexity.ALL))
        assertFalse(spatialCandidateAllowed(SpatialCandidateKind.SMART_STYLE, fallbackPolicy, SpatialTransitionComplexity.ALL))
        assertTrue(spatialCandidateAllowed(SpatialCandidateKind.FALLBACK_CROSSFADE, fallbackPolicy, SpatialTransitionComplexity.ALL))
        assertTrue(spatialCandidateAllowed(SpatialCandidateKind.FALLBACK_DEADAIR, fallbackPolicy, SpatialTransitionComplexity.ALL))

        // Policy complexity intersects with looser pair complexity; looser pair does not relax FALLBACK_ONLY.
        assertTrue(spatialCandidateAllowed(SpatialCandidateKind.BEAT_MATCHED, fallbackPolicy, SpatialTransitionComplexity.ALL) == false)
        assertFalse(spatialCandidateAllowed(SpatialCandidateKind.BEAT_MATCHED, beatPolicy, SpatialTransitionComplexity.FALLBACK_ONLY))
        assertFalse(spatialCandidateAllowed(SpatialCandidateKind.SMART_STYLE, all, SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK))

        val forceCross = spatialSidePolicy(true, 200_000L, timing(isMissingEditList = true))
        assertTrue(spatialCandidateAllowed(SpatialCandidateKind.FALLBACK_CROSSFADE, forceCross, SpatialTransitionComplexity.FALLBACK_ONLY))
        assertFalse(spatialCandidateAllowed(SpatialCandidateKind.FALLBACK_DEADAIR, forceCross, SpatialTransitionComplexity.FALLBACK_ONLY))
        assertFalse(spatialCandidateAllowed(SpatialCandidateKind.BEAT_MATCHED, forceCross, SpatialTransitionComplexity.FALLBACK_ONLY))
        assertFalse(spatialCandidateAllowed(SpatialCandidateKind.SMART_STYLE, forceCross, SpatialTransitionComplexity.FALLBACK_ONLY))
    }

    @Test
    fun rateLaneSongSecondsMapWhileTransitionSecondsAndProgressStayFixed() {
        val outPolicy = spatialSidePolicy(true, 200_000L, constantOffsetTiming(1000L))
        val inPolicy = spatialSidePolicy(false, 200_000L, null)
        val outLane = AutoMixRateLane(
            songStartSec = 19.0,
            songEndSec = 27.0,
            startRate = 1.0,
            endRate = 0.9,
            steps = listOf(
                AutoMixRateStep(
                    songStartSec = 19.0,
                    songEndSec = 20.0,
                    rate = 0.95f,
                    transitionStartSec = 2.5,
                    transitionEndSec = 3.5,
                )
            ),
        )
        val inLane = outLane.copy(songStartSec = 29.0)
        val plan = basePlan().copy(
            outgoingRateLane = outLane,
            incomingRateLane = inLane,
            rateRampStart = 0.2f,
            rateRampEnd = 0.8f,
        )
        val result = convertStereoPlanToPlaybackTimeline(
            plan = plan,
            outgoingPolicy = outPolicy,
            incomingPolicy = inPolicy,
            outgoingExpectedStereoMs = 200_000L,
            outgoingActualMs = 0L,
            incomingExpectedStereoMs = 200_000L,
            incomingActualMs = 0L,
        )!!
        val mappedOut = result.plan.outgoingRateLane!!
        assertEquals(20.0, mappedOut.songStartSec, 1e-6)
        assertEquals(28.0, mappedOut.songEndSec, 1e-6)
        assertEquals(20.0, mappedOut.steps[0].songStartSec, 1e-6)
        assertEquals(21.0, mappedOut.steps[0].songEndSec, 1e-6)
        assertEquals(2.5, mappedOut.steps[0].transitionStartSec, 0.0)
        assertEquals(3.5, mappedOut.steps[0].transitionEndSec, 0.0)
        assertEquals(0.95f, mappedOut.steps[0].rate, 0.0f)
        assertEquals(0.9, mappedOut.endRate, 0.0)

        assertEquals(29.0, result.plan.incomingRateLane!!.songStartSec, 1e-6)
        assertEquals(0.2f, result.plan.rateRampStart, 0.0f)
        assertEquals(0.8f, result.plan.rateRampEnd, 0.0f)
        assertEquals(8000L, result.plan.durationMs)
    }

    @Test
    fun convertPlaybackPositionToStereoMsUsesInverseOnlyForSpatial() {
        val policy = spatialSidePolicy(true, 200_000L, timing())
        assertEquals(2000L, convertPlaybackPositionToStereoMs(3115L, true, policy))
        assertEquals(3115L, convertPlaybackPositionToStereoMs(3115L, false, policy))

        val noMapPolicy = spatialSidePolicy(true, 200_000L, timing(startOffsetMs = null, offsetPoints = emptyList()))
        assertEquals(3115L, convertPlaybackPositionToStereoMs(3115L, true, noMapPolicy))
    }

    @Test
    fun bothSpatialSidesMapIndependentlyWithDifferentOffsets() {
        val outPolicy = spatialSidePolicy(true, 200_000L, constantOffsetTiming(1500L))
        val inPolicy = spatialSidePolicy(true, 200_000L, constantOffsetTiming(-200L))
        val plan = basePlan()
        val result = convertStereoPlanToPlaybackTimeline(
            plan = plan,
            outgoingPolicy = outPolicy,
            incomingPolicy = inPolicy,
            outgoingExpectedStereoMs = 200_000L,
            outgoingActualMs = 0L,
            incomingExpectedStereoMs = 200_000L,
            incomingActualMs = 0L,
        )!!
        assertTrue(result.outgoingIsSpatial)
        assertTrue(result.incomingIsSpatial)
        assertEquals(21_500L, result.plan.outgoingStartMs)
        assertEquals(29_800L, result.plan.incomingStartMs)
        assertEquals(20_000L, result.stereoOutgoingStartMs)
        assertEquals(30_000L, result.stereoIncomingStartMs)
        assertEquals(20_000L, convertPlaybackPositionToStereoMs(21_500L, true, outPolicy))
    }
}
