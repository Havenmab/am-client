package com.ljyh.mei.playback

import com.ljyh.mei.playback.automix.CupertinoAutoMixBridge
import com.ljyh.mei.playback.automix.CupertinoAutoMixSource
import com.ljyh.mei.playback.automix.CupertinoTrack
import dev.amautomix.automix.catalog.StyleCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * Controller-side wiring of the A1 fallback plan: the bridge turns "no beat-matched winner" into a
 * [SmartAutoMixPlan] whose outgoing start drives the transition trigger
 * ([autoMixShouldBeginTransition]), whose window drives the envelope progress
 * ([autoMixTransitionProgress]) and whose FallbackStyle gain ramps replace the generic fadeCurve in
 * [autoMixStyleGainsAt]. The MeloX planner / fixed-duration behavior stays the fallback when no
 * plan exists at all.
 */
class AutoMixFallbackPlanTest {

    private val catalog: StyleCatalog by lazy {
        val stream = javaClass.classLoader!!.getResourceAsStream("automix/TransitionStyles.json")
            ?: error("test resource automix/TransitionStyles.json is missing")
        stream.bufferedReader(Charsets.UTF_8).use { StyleCatalog.parse(it.readText()) }
    }

    private fun plainTrack(durationMs: Long, windowStartMs: Long) = CupertinoTrack(
        analysis = BeatNetTrackAnalysis(
            bpm = 120.0,
            confidence = 0.9,
            beatsMs = LongArray(0),
            downbeatsMs = LongArray(0),
        ),
        apple = null,
        genreIds = emptySet(),
        durationMs = durationMs,
        windowStartMs = windowStartMs,
    )

    private fun loudnessTrack(
        durationMs: Long,
        windowStartMs: Long,
        loudnessDb: (Double) -> Float,
    ): CupertinoTrack {
        val frames = 1600
        val window = windowStartMs / 1000.0
        return plainTrack(durationMs, windowStartMs).copy(
            analysis = BeatNetTrackAnalysis(
                bpm = 120.0,
                confidence = 0.9,
                beatsMs = LongArray(0),
                downbeatsMs = LongArray(0),
                signals = AutoMixWindowSignals(
                    regionStartMs = windowStartMs,
                    energy = FloatArray(frames),
                    loudnessDb = FloatArray(frames) { index -> loudnessDb(window + index / 50.0) },
                    low = FloatArray(frames),
                    mid = FloatArray(frames),
                    high = FloatArray(frames),
                    novelty = FloatArray(frames),
                ),
            ),
        )
    }

    @Test
    fun fallbackPlanDrivesTheControllerTransitionTrigger() {
        val decision = CupertinoAutoMixBridge.planWithFallback(
            outgoing = plainTrack(120_000L, 88_000L),
            incoming = plainTrack(90_000L, 0L),
            catalog = catalog,
        )!!
        assertTrue(decision.fallback)
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, decision.source)
        val plan = decision.plan
        assertEquals(118_000L, plan.outgoingStartMs)
        assertEquals(2_000L, plan.durationMs)

        // Before the planned outgoing start the controller waits, even though the fixed 8 s
        // cross-fade window would already allow starting (remaining 2.001 s <= 8 s).
        assertFalse(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = plan,
                planResolved = true,
                fallbackBehavior = AutoMixFallbackBehavior.Crossfade,
                currentPositionMs = 117_999L,
                remainingMs = 2_001L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        // At the planned outgoing start the plan begins the transition, even when the fixed
        // fallback window is shorter than the remaining time (remaining 2 s > 1 s).
        assertTrue(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = plan,
                planResolved = true,
                fallbackBehavior = AutoMixFallbackBehavior.Crossfade,
                currentPositionMs = 118_000L,
                remainingMs = 2_000L,
                durationMs = 1_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )

        // Without a plan the old fixed-duration fallbacks stay in charge...
        assertTrue(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = null,
                planResolved = true,
                fallbackBehavior = AutoMixFallbackBehavior.Crossfade,
                currentPositionMs = 0L,
                remainingMs = 8_000L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        assertFalse(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = null,
                planResolved = true,
                fallbackBehavior = AutoMixFallbackBehavior.Crossfade,
                currentPositionMs = 0L,
                remainingMs = 8_001L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        assertTrue(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = null,
                planResolved = true,
                fallbackBehavior = AutoMixFallbackBehavior.ShortCrossfade,
                currentPositionMs = 0L,
                remainingMs = 3_000L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        assertFalse(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = null,
                planResolved = true,
                fallbackBehavior = AutoMixFallbackBehavior.ShortCrossfade,
                currentPositionMs = 0L,
                remainingMs = 3_001L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        // ...and Normal still refuses a transition once the analysis settled without a plan,
        // including while the analysis has not answered yet.
        assertFalse(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = null,
                planResolved = true,
                fallbackBehavior = AutoMixFallbackBehavior.Normal,
                currentPositionMs = 0L,
                remainingMs = 1_000L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        assertFalse(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = null,
                planResolved = false,
                fallbackBehavior = AutoMixFallbackBehavior.Normal,
                currentPositionMs = 0L,
                remainingMs = 1_000L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        // A not-yet-resolved pair with a Crossfade fallback still uses the fixed window.
        assertTrue(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = null,
                planResolved = false,
                fallbackBehavior = AutoMixFallbackBehavior.Crossfade,
                currentPositionMs = 0L,
                remainingMs = 2_000L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        // Non-Smart modes ignore the plan and keep their fixed window.
        assertTrue(
            autoMixShouldBeginTransition(
                smartMode = false,
                plan = plan,
                planResolved = true,
                fallbackBehavior = AutoMixFallbackBehavior.Normal,
                currentPositionMs = 0L,
                remainingMs = 5_000L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
    }

    @Test
    fun fallbackPlanEnvelopeReplacesTheGenericFadeCurve() {
        val decision = CupertinoAutoMixBridge.planWithFallback(
            outgoing = plainTrack(120_000L, 88_000L),
            incoming = plainTrack(90_000L, 0L),
            catalog = catalog,
        )!!
        val plan = decision.plan
        val gains = plan.styleGains!!
        // The controller samples the fallback ramps over the 2 s window: at a quarter of the
        // transition the sqrt curve is sqrt(0.75) / sqrt(0.25), not the generic smoothstep
        // equal-power curve (cos(pi/2 * smoothstep(0.25)) etc.).
        val (outQuarter, inQuarter) = autoMixStyleGainsAt(0.25f, 1f, 0f, gains)
        assertEquals(sqrt(0.75).toFloat(), outQuarter, 1e-5f)
        assertEquals(sqrt(0.25).toFloat(), inQuarter, 1e-5f)
        val (outMid, inMid) = autoMixStyleGainsAt(0.5f, 1f, 0f, gains)
        assertEquals(sqrt(0.5).toFloat(), outMid, 1e-5f)
        assertEquals(sqrt(0.5).toFloat(), inMid, 1e-5f)
        val (outEnd, inEnd) = autoMixStyleGainsAt(1f, 0f, 1f, gains)
        assertEquals(0f, outEnd, 1e-5f)
        assertEquals(1f, inEnd, 1e-5f)
        // no rate lanes: the controller keeps 1x tempo
        assertEquals(1f, autoMixTempoRate(plan.outgoingRateLane, 118.5, 1f), 1e-6f)
        assertEquals(1f, autoMixTempoRate(plan.incomingRateLane, 0.5, 1f), 1e-6f)
        // 1 s into the 2 s fallback window both decks are at half progress
        val progress = autoMixTransitionProgress(
            lastProgress = 0f,
            outgoingPositionMs = 118_000L + 1_000L,
            incomingPositionMs = 1_000L,
            outgoingStartPositionMs = 118_000L,
            incomingStartPositionMs = 0L,
            durationMs = plan.durationMs,
            outgoingEndRate = plan.outgoingEndRate,
            incomingStartRate = plan.incomingStartRate,
        )
        assertEquals(0.5f, progress, 0.001f)
    }

    @Test
    fun deadAirFallbackStartsTheIncomingAtItsOnsetAtUnity() {
        val outgoing = loudnessTrack(120_000L, 88_000L) { seconds -> if (seconds < 117.0) -20f else -60f }
        val incoming = loudnessTrack(90_000L, 0L) { seconds -> if (seconds < 1.5) -60f else -20f }
        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!
        assertEquals(CupertinoAutoMixSource.FallbackDeadAir, decision.source)
        val plan = decision.plan
        assertEquals(116_980L, plan.outgoingStartMs)
        assertEquals(1_500L, plan.incomingStartMs)
        assertEquals(3_020L, plan.durationMs)
        // Halfway through the dead-air window both lanes are at unity: the incoming started at
        // its 1.5 s onset, the outgoing only fades out over the final 0.3 s.
        val (outgoingGain, incomingGain) = autoMixStyleGainsAt(0.5f, 0f, 0f, plan.styleGains)
        assertEquals(1f, outgoingGain, 1e-5f)
        assertEquals(1f, incomingGain, 1e-5f)
        // Both decks advance from their planned starts (outgoing 116.98 s, incoming 1.5 s).
        val progress = autoMixTransitionProgress(
            lastProgress = 0f,
            outgoingPositionMs = 116_980L + 1_510L,
            incomingPositionMs = 1_500L + 1_510L,
            outgoingStartPositionMs = 116_980L,
            incomingStartPositionMs = 1_500L,
            durationMs = plan.durationMs,
            outgoingEndRate = 1f,
            incomingStartRate = 1f,
        )
        assertEquals(0.5f, progress, 0.002f)
    }

    @Test
    fun shortDeadAirPlanKeepsItsRealDurationThroughTheController() {
        // 0.52 s dead air (outgoing quiet from 119.5 s): above the 0.3 s gapless fade-out window,
        // so the plan is FallbackDeadAir with duration 520 ms and the controller must not stretch
        // it to the old 1 s floor.
        val outgoing = loudnessTrack(120_000L, 88_000L) { seconds -> if (seconds < 119.5) -20f else -60f }
        val incoming = loudnessTrack(90_000L, 0L) { -20f }
        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!
        assertEquals(CupertinoAutoMixSource.FallbackDeadAir, decision.source)
        val plan = decision.plan
        assertEquals(119_480L, plan.outgoingStartMs)
        assertEquals(520L, plan.durationMs)

        // The plan's real duration survives the controller's duration floor ...
        assertEquals(520L, autoMixTransitionDurationMs(plan.durationMs, 8_000L))
        // ... and its outgoing start (119.48 s) still owns the trigger: before it the controller
        // waits even though the 8 s fixed window would allow starting; at it the plan starts even
        // when the fixed window is shorter than the remaining time.
        assertFalse(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = plan,
                planResolved = true,
                fallbackBehavior = AutoMixFallbackBehavior.Crossfade,
                currentPositionMs = 119_479L,
                remainingMs = 521L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        assertTrue(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = plan,
                planResolved = true,
                fallbackBehavior = AutoMixFallbackBehavior.Crossfade,
                currentPositionMs = 119_480L,
                remainingMs = 520L,
                durationMs = 100L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        // half of the real 520 ms window is 260 ms of content on both decks -> progress 0.5
        val progress = autoMixTransitionProgress(
            lastProgress = 0f,
            outgoingPositionMs = 119_480L + 260L,
            incomingPositionMs = 260L,
            outgoingStartPositionMs = 119_480L,
            incomingStartPositionMs = 0L,
            durationMs = plan.durationMs,
            outgoingEndRate = 1f,
            incomingStartRate = 1f,
        )
        assertEquals(0.5f, progress, 0.005f)
        // at half the window the outgoing has started its 0.3 s fade (0.26 s into 0.22..0.52)
        val (outgoingGain, incomingGain) = autoMixStyleGainsAt(0.5f, 1f, 0f, plan.styleGains)
        assertEquals(sqrt(0.8666666666666667).toFloat(), outgoingGain, 1e-3f)
        assertEquals(1f, incomingGain, 1e-5f)
    }

    @Test
    fun durationFloorAllowsShortPlansAndKeepsFixedFallbacksAtOneSecond() {
        assertEquals(520L, autoMixTransitionDurationMs(520L, 8_000L))
        assertEquals(300L, autoMixTransitionDurationMs(300L, 8_000L))
        assertEquals(300L, autoMixTransitionDurationMs(120L, 8_000L))
        assertEquals(2_000L, autoMixTransitionDurationMs(2_000L, 8_000L))
        // fixed-duration fallbacks (no plan) keep their 1 s floor
        assertEquals(8_000L, autoMixTransitionDurationMs(null, 8_000L))
        assertEquals(1_000L, autoMixTransitionDurationMs(null, 500L))
        assertEquals(1_000L, autoMixTransitionDurationMs(null, 1_000L))
        assertEquals(3_000L, autoMixTransitionDurationMs(null, 3_000L))
    }
}
