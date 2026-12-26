package com.ljyh.mei.playback

import com.ljyh.mei.playback.automix.CupertinoAutoMixSource
import com.ljyh.mei.playback.automix.CupertinoTrack
import com.ljyh.mei.source.apple.web.AppleAudioAnalysis
import com.ljyh.mei.source.apple.web.AppleFlexEvent
import com.ljyh.mei.source.apple.web.AppleSpatialOffsetPoint
import com.ljyh.mei.source.apple.web.AppleSpatialOffsets
import com.ljyh.mei.source.apple.web.AppleSongSpatialInfo
import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.planner.PlannerCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class AutoMixSpatialPolicyTest {
    private val catalog: StyleCatalog by lazy {
        val file = File("app/src/main/assets/automix/TransitionStyles.json")
        assertTrue("TransitionStyles.json must exist at " + file.absolutePath, file.isFile)
        StyleCatalog.parse(file.readText(Charsets.UTF_8))
    }

    private fun blindingInfo(supportsSmart: Boolean? = true): AppleSongSpatialInfo = AppleSongSpatialInfo(
        supportsSmartTransitions = supportsSmart,
        spatialOffsets = AppleSpatialOffsets(
            alignmentDurationLimitMs = 1_200_000L,
            endOffsetMs = 1115L,
            isCloseMatch = true,
            isLongAudio = false,
            startOffsetMs = 1115L,
            spatialLeadingSilenceMs = 1257L,
            spatialTrailingSilenceMs = 1577L,
            stereoLeadingSilenceMs = 171L,
            stereoTrailingSilenceMs = 4197L,
            timeDriftMs = 15.0,
            version = 4,
            offsets = listOf(AppleSpatialOffsetPoint(0L, 1115L), AppleSpatialOffsetPoint(201618L, 1115L)),
        ),
    )

    private fun appleGrid(durationMs: Long, bpm: Double = 120.0): AppleAudioAnalysis {
        val beatStep = (60_000.0 / bpm).toLong()
        val barStep = beatStep * 4
        val beats = (0 until (durationMs / beatStep).toInt()).map { it * beatStep }.toLongArray()
        val bars = (0 until (durationMs / barStep).toInt()).map { it * barStep }.toLongArray()
        val barIndexByMs = bars.withIndex().associate { (index, ms) -> ms to index }
        val events = beats.map { beat ->
            val barIndex = barIndexByMs[beat]
            AppleFlexEvent(
                time = beat / 1000.0,
                scale = when {
                    barIndex == null -> 0
                    barIndex % 8 == 0 -> 3
                    else -> 1
                },
            )
        }
        val curveFrames = (durationMs / 20L).toInt()
        // Dead air near the very start/end so DeadAir fallback is a real candidate when allowed.
        val curve = List(curveFrames) { i ->
            if (i < 15 || i > curveFrames - 15) 0.0 else -8.0
        }
        return AppleAudioAnalysis(
            bpm = bpm,
            bpmBeginning = bpm,
            bpmEnding = bpm,
            beatsMs = beats,
            barsMs = bars,
            key = "D minor",
            loudnessCurve = curve,
            flexEvents = events,
        )
    }

    private fun track(durationMs: Long): CupertinoTrack = CupertinoTrack(
        apple = appleGrid(durationMs),
        genreIds = setOf(14),
        durationMs = durationMs,
    )

    @Test
    fun atmosMimeDetection() {
        assertTrue(isAtmosSpatialMime("audio/eac3-joc"))
        assertTrue(isAtmosSpatialMime("audio/eac3"))
        assertFalse(isAtmosSpatialMime("audio/mp4a-latm"))
        assertFalse(isAtmosSpatialMime("audio/alac"))
        assertFalse(isAtmosSpatialMime(null))
    }

    @Test
    fun timingInputSurvivesNullSpatialOffsetsToEnforceSupportsFlag() {
        val info = AppleSongSpatialInfo(supportsSmartTransitions = false, spatialOffsets = null)
        val input = appleSpatialTimingInput(info)
        assertNotNull(input)
        assertEquals(false, input!!.supportsSmartTransitions)
        val policy = spatialSidePolicy(isSpatialized = false, stereoDurationMs = 200_000L, timing = input)
        assertEquals(SpatialTransitionComplexity.NO_TRANSITION, policy.complexity)
        assertNull(appleSpatialTimingInput(null))
    }

    @Test
    fun candidateMatrixMatchesIosComplexity() {
        assertFalse(spatialCandidateAllowedForPair(SpatialCandidateKind.BEAT_MATCHED, SpatialTransitionComplexity.NO_TRANSITION, false))
        assertFalse(spatialCandidateAllowedForPair(SpatialCandidateKind.FALLBACK_CROSSFADE, SpatialTransitionComplexity.NO_TRANSITION, false))
        assertTrue(spatialCandidateAllowedForPair(SpatialCandidateKind.BEAT_MATCHED, SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK, false))
        assertFalse(spatialCandidateAllowedForPair(SpatialCandidateKind.SMART_STYLE, SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK, false))
        assertFalse(spatialCandidateAllowedForPair(SpatialCandidateKind.BEAT_MATCHED, SpatialTransitionComplexity.FALLBACK_ONLY, false))
        assertTrue(spatialCandidateAllowedForPair(SpatialCandidateKind.FALLBACK_DEADAIR, SpatialTransitionComplexity.FALLBACK_ONLY, false))
        assertFalse(spatialCandidateAllowedForPair(SpatialCandidateKind.FALLBACK_DEADAIR, SpatialTransitionComplexity.FALLBACK_ONLY, true))
        assertTrue(spatialCandidateAllowedForPair(SpatialCandidateKind.FALLBACK_CROSSFADE, SpatialTransitionComplexity.FALLBACK_ONLY, true))
        assertTrue(spatialCandidateAllowedForPair(SpatialCandidateKind.SMART_STYLE, SpatialTransitionComplexity.ALL, false))
    }

    @Test
    fun positionRoundTripBetweenPlaybackAndStereo() {
        val input = appleSpatialTimingInput(blindingInfo())!!
        val policy = spatialSidePolicy(isSpatialized = true, stereoDurationMs = 203_000L, timing = input)
        assertEquals(171L, playbackPositionToStereoMs(1286L, policy))
        assertEquals(1286L, policy.timeMap!!.stereoToSpatialMs(171.0).toLong())
        val stereoPolicy = spatialSidePolicy(false, 203_000L, input)
        assertEquals(1286L, playbackPositionToStereoMs(1286L, stereoPolicy))
    }

    @Test
    fun fallbackOnlySelectionReturnsOnlyFallbackEvenWithDeadAir() {
        val decision = selectSpatialAwareCupertinoDecision(
            outgoing = track(120_000L),
            incoming = track(120_000L),
            catalog = catalog,
            core = PlannerCore.CORE27,
            currentOutgoingPositionMs = 80_000L,
            pairComplexity = SpatialTransitionComplexity.FALLBACK_ONLY,
            forceCrossfade = false,
        )
        assertNotNull(decision)
        assertTrue(decision!!.fallback)
        assertTrue(decision.source == CupertinoAutoMixSource.FallbackCrossfade || decision.source == CupertinoAutoMixSource.FallbackDeadAir)
    }

    @Test
    fun forceCrossfadeSuppressesDeadAirAndBeats() {
        val decision = selectSpatialAwareCupertinoDecision(
            outgoing = track(120_000L),
            incoming = track(120_000L),
            catalog = catalog,
            core = PlannerCore.CORE27,
            currentOutgoingPositionMs = 80_000L,
            pairComplexity = SpatialTransitionComplexity.FALLBACK_ONLY,
            forceCrossfade = true,
        )
        assertNotNull(decision)
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, decision!!.source)
        assertEquals(1, decision.styleId)
    }

    @Test
    fun beatMatchedOrFallbackNeverReturnsSmartStyle() {
        for (pos in listOf<Long?>(null, 40_000L, 85_000L, 95_000L)) {
            val decision = selectSpatialAwareCupertinoDecision(
                outgoing = track(120_000L),
                incoming = track(120_000L),
                catalog = catalog,
                core = PlannerCore.CORE27,
                currentOutgoingPositionMs = pos,
                pairComplexity = SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK,
                forceCrossfade = false,
            )
            assertNotNull(decision)
            assertTrue("unexpected Smart style at pos=" + pos + ": " + decision!!.styleId, decision.source != CupertinoAutoMixSource.Smart)
            assertTrue(spatialCandidateAllowedForPair(spatialCandidateKind(decision.source), SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK, false))
        }
        assertNull(
            selectSpatialAwareCupertinoDecision(
                outgoing = track(120_000L),
                incoming = track(120_000L),
                catalog = catalog,
                core = PlannerCore.CORE27,
                currentOutgoingPositionMs = null,
                pairComplexity = SpatialTransitionComplexity.NO_TRANSITION,
                forceCrossfade = false,
            )
        )
    }

    @Test
    fun stereoDecisionMapsCleanlyOntoSpatialAssetTimelines() {
        val outPolicy = spatialSidePolicy(true, 203_000L, appleSpatialTimingInput(blindingInfo()))
        val inPolicy = spatialSidePolicy(true, 203_000L, appleSpatialTimingInput(blindingInfo()))
        val stereo = selectSpatialAwareCupertinoDecision(
            outgoing = track(203_000L),
            incoming = track(203_000L),
            catalog = catalog,
            core = PlannerCore.CORE27,
            currentOutgoingPositionMs = 170_000L,
            pairComplexity = SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK,
            forceCrossfade = false,
        )
        assertNotNull(stereo)
        val mapped = convertStereoPlanToPlaybackTimeline(
            plan = stereo!!.plan,
            outgoingPolicy = outPolicy,
            incomingPolicy = inPolicy,
            outgoingExpectedStereoMs = 203_000L,
            outgoingActualMs = 201_500L,
            incomingExpectedStereoMs = 203_000L,
            incomingActualMs = 201_500L,
        )
        assertNotNull(mapped)
        assertEquals(stereo.plan.outgoingStartMs + 1115L, mapped!!.plan.outgoingStartMs)
        assertEquals(stereo.plan.incomingStartMs + 1115L, mapped.plan.incomingStartMs)
    }

    @Test
    fun blindingLightsTailCrossfadeAnchorsInsideSpatialAssetEnd() {
        // Stereo catalog 204_000 ms -> expected spatial 202_466 ms (-1_534 ms); start offset +1_115.
        val timingIn = appleSpatialTimingInput(blindingInfo())!!
        val outPolicy = spatialSidePolicy(true, 204_000L, timingIn)
        val inPolicy = spatialSidePolicy(true, 204_000L, timingIn)
        val outcome = planSpatialAwareDecision(
            outgoing = track(204_000L),
            incoming = track(204_000L),
            catalog = catalog,
            core = PlannerCore.CORE27,
            currentOutgoingPositionMs = 195_000L,
            outgoingPolicy = outPolicy,
            incomingPolicy = inPolicy,
            outgoingExpectedStereoMs = 204_000L,
            outgoingActualMs = 202_466L,
            incomingExpectedStereoMs = 204_000L,
            incomingActualMs = 0L,
        )
        assertNotNull(outcome)
        val p = outcome!!.playbackPlan
        // Incoming seek lands at spatial leading offset (+1115 ms), not raw stereo 0.
        assertTrue("incoming spatial start expected near 1115, got " + p.incomingStartMs, p.incomingStartMs in 1_000L..1_300L)
        // Outgoing region must be a real crossfade window inside the spatial asset (<= 202_466),
        // never pushed past EOF by mapping [D_s-2s, D_s] with a constant +1115 offset.
        assertTrue("outgoing start must be inside spatial asset, got " + p.outgoingStartMs, p.outgoingStartMs in 199_000L..202_000L)
        assertTrue(p.outgoingStartMs < 202_466L)
        assertTrue(p.durationMs >= 1_900L)
        assertTrue(outcome.outgoingIsSpatial && outcome.incomingIsSpatial)
    }

    @Test
    fun supportsSmartFalseBlocksBothFullAndEmergencySpatialPlans() {
        val timingIn = appleSpatialTimingInput(blindingInfo(supportsSmart = false))!!
        val blocked = spatialSidePolicy(true, 204_000L, timingIn)
        val normal = spatialSidePolicy(false, 204_000L, timingIn)
        assertNull(
            planSpatialAwareDecision(
                outgoing = track(204_000L), incoming = track(204_000L),
                catalog = catalog, core = PlannerCore.CORE27, currentOutgoingPositionMs = 190_000L,
                outgoingPolicy = blocked, incomingPolicy = normal,
                outgoingExpectedStereoMs = 204_000L, outgoingActualMs = 202_466L,
                incomingExpectedStereoMs = 204_000L, incomingActualMs = 0L,
            )
        )
        assertNull(
            planSpatialEmergencyFallback(
                outgoing = track(204_000L), incoming = track(204_000L),
                catalog = catalog, currentOutgoingPositionMs = 198_000L,
                outgoingPolicy = normal, incomingPolicy = blocked,
                outgoingExpectedStereoMs = 204_000L, outgoingActualMs = 202_466L,
                incomingExpectedStereoMs = 204_000L, incomingActualMs = 0L,
                allowUnknownIncoming = true,
            )
        )
    }

    @Test
    fun emergencyFallbackMapsOntoSpatialPositions() {
        val outPolicy = spatialSidePolicy(true, 204_000L, appleSpatialTimingInput(blindingInfo()))
        val inPolicy = spatialSidePolicy(false, 204_000L, null)
        val outcome = planSpatialEmergencyFallback(
            outgoing = track(204_000L), incoming = track(204_000L),
            catalog = catalog, currentOutgoingPositionMs = 196_000L,
            outgoingPolicy = outPolicy, incomingPolicy = inPolicy,
            outgoingExpectedStereoMs = 204_000L, outgoingActualMs = 202_466L,
            incomingExpectedStereoMs = 204_000L, incomingActualMs = 0L,
            allowUnknownIncoming = true,
        )
        assertNotNull(outcome)
        assertTrue(outcome!!.outgoingIsSpatial)
        assertFalse(outcome.incomingIsSpatial)
        assertTrue(outcome.playbackPlan.outgoingStartMs < 202_466L)
        assertEquals(0L, outcome.playbackPlan.incomingStartMs)
    }

    @Test
    fun spatialMappingShiftsAbsoluteDspRampSongSecondsOnlyForSpatialSide() {
        val outPolicy = spatialSidePolicy(true, 204_000L, appleSpatialTimingInput(blindingInfo()))
        val inPolicy = spatialSidePolicy(false, 204_000L, null)
        val curve = dev.amautomix.automix.catalog.Curve.values().first()
        val filters = AutoMixStyleFilters(
            durationSeconds = 4.0,
            outgoing = AutoMixLaneFilter(),
            incoming = AutoMixLaneFilter(),
            outgoingRamps = listOf(
                dev.amautomix.automix.scheduler.ResolvedRamp("LOW_PASS", "lp_cutoff_freq", 10.0, 12.0, 20000.0, 1000.0, curve)
            ),
            incomingRamps = listOf(
                dev.amautomix.automix.scheduler.ResolvedRamp("LOW_PASS", "lp_cutoff_freq", 1.0, 3.0, 20000.0, 1000.0, curve)
            ),
        )
        val base = SmartAutoMixPlan(
            outgoingStartMs = 10_000L, incomingStartMs = 1_000L, durationMs = 4_000L,
            outgoingEndRate = 1f, incomingStartRate = 1f, confidence = 0.9,
            styleFilters = filters,
        )
        val mapped = convertStereoPlanToPlaybackTimeline(
            plan = base, outgoingPolicy = outPolicy, incomingPolicy = inPolicy,
            outgoingExpectedStereoMs = 204_000L, outgoingActualMs = 202_466L,
            incomingExpectedStereoMs = 204_000L, incomingActualMs = 0L,
        )!!
        val rOut = mapped.plan.styleFilters!!.outgoingRamps.single()
        val rIn = mapped.plan.styleFilters!!.incomingRamps.single()
        assertEquals(11.115, rOut.startSec, 1e-6)
        assertEquals(13.115, rOut.endSec, 1e-6)
        assertEquals(20000.0, rOut.startValue, 0.0)
        assertEquals(1.0, rIn.startSec, 1e-9) // stereo incoming side untouched
        assertEquals(10_000L + 1115L, mapped.plan.outgoingStartMs)
    }

    @Test
    fun eightSecondTailCrossfadeKeepsFullSpanWithoutEndTrimming() {
        // Reviewer High-2 numeric case: stereo duration 200_040, spatial asset duration 198_506 (-1534).
        val outPolicy = spatialSidePolicy(true, 200_040L, appleSpatialTimingInput(blindingInfo()))
        val inPolicy = spatialSidePolicy(true, 200_040L, appleSpatialTimingInput(blindingInfo()))
        val plan = SmartAutoMixPlan(
            outgoingStartMs = 192_040L, incomingStartMs = 0L, durationMs = 8_000L,
            outgoingEndRate = 1f, incomingStartRate = 1f, confidence = 0.9,
        )
        val mapped = convertStereoPlanToPlaybackTimeline(
            plan = plan, outgoingPolicy = outPolicy, incomingPolicy = inPolicy,
            outgoingExpectedStereoMs = 200_040L, outgoingActualMs = 198_506L,
            incomingExpectedStereoMs = 200_040L, incomingActualMs = 0L,
        )!!
        assertEquals(198_506L - 8_000L, mapped.plan.outgoingStartMs)
        assertEquals(0L, mapped.plan.outgoingSpanMs) // unclipped span=0 keeps inheriting durationMs=8000
        assertEquals(8_000L, mapped.plan.durationMs)
    }
}
