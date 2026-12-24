package com.ljyh.mei.playback.automix

import com.ljyh.mei.playback.AutoMixStyleGains
import com.ljyh.mei.source.apple.web.AppleAudioAnalysis
import com.ljyh.mei.source.apple.web.AppleFlexEvent
import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.planner.PlannerCore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

/**
 * The two planner cores (And-Mix "26 core" / "27 core") and the Smart crossfade tier at the bridge.
 * Pure bridge tests: they do not touch the player; playout is covered by AutoMixController tests.
 */
class CupertinoAutoMixCoreTest {
    private val catalog: StyleCatalog by lazy {
        val stream = javaClass.classLoader!!.getResourceAsStream("automix/TransitionStyles.json")
            ?: error("test resource automix/TransitionStyles.json is missing")
        stream.bufferedReader(Charsets.UTF_8).use { StyleCatalog.parse(it.readText()) }
    }

    private fun appleGrid(durationMs: Long, bpm: Double = 120.0): AppleAudioAnalysis {
        val beatStep = (60_000.0 / bpm).toLong()
        val barStep = beatStep * 4
        return AppleAudioAnalysis(
            bpm = bpm,
            bpmBeginning = bpm,
            bpmEnding = bpm,
            beatsMs = (0 until (durationMs / beatStep).toInt()).map { it * beatStep }.toLongArray(),
            barsMs = (0 until (durationMs / barStep).toInt()).map { it * barStep }.toLongArray(),
            key = "D minor",
        )
    }

    /**
     * Apple analysis with real flexml events: beats (scale 0), bars (scale 1) and raw scale-3
     * section markers every 8 bars, matching the target's regular 8-bar phrase grid.
     */
    private fun appleFlexGrid(durationMs: Long, bpm: Double = 120.0): AppleAudioAnalysis {
        val grid = appleGrid(durationMs, bpm)
        val barIndexByMs = grid.barsMs.withIndex().associate { (index, ms) -> ms to index }
        val events = grid.beatsMs.map { beat ->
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
        return grid.copy(flexEvents = events)
    }

    private fun track(durationMs: Long, genres: Set<Int>): CupertinoTrack = CupertinoTrack(
        apple = appleFlexGrid(durationMs),
        genreIds = genres,
        durationMs = durationMs,
    )

    /** A whole-song 50 fps loudness curve: sample i is at i * 0.02 s. */
    private fun loudnessCurve(durationMs: Long, level: (Double) -> Float): List<Double> {
        val frames = (durationMs / 1000.0 / 0.02).toInt()
        return List(frames) { index -> level(index * 0.02).toDouble() }
    }

    /**
     * Apple-only Smart fixture: the Apple grid plus real flexml section markers (scale 3 at each
     * section start) and the 50 fps loudnessCurve. The bridge rebuilds Smart's sections from the
     * raw scale-3 markers, exactly like the target songStructure view.
     */
    private fun smartTrack(
        durationMs: Long,
        sections: List<Double>,
        loudness: List<Double>,
    ): CupertinoTrack = track(durationMs, emptySet()).copy(
        apple = appleFlexGrid(durationMs).copy(
            // The section starts are exactly the flex scale-3 marker times (every 8 bars).
            flexEvents = sections.map { start -> AppleFlexEvent(time = start, scale = 3) },
            loudnessCurve = loudness,
        ),
    )

    @Test
    fun core26DoesNotRunTheCore27PopFamily() {
        val outgoing = track(120_000L, setOf(14))
        val incoming = track(120_000L, setOf(14))

        // 26B131 Pop family (styles 16/20) is only reachable from the 27 core.
        val core27 = CupertinoAutoMixBridge.plan(outgoing, incoming, catalog, PlannerCore.CORE27)
        assertNotNull(core27)
        assertTrue(core27!!.styleId in setOf(16, 20))

        // 25G83 recipe ranking is genre-independent: it still plans this pair via 8/9/12.
        val core26 = CupertinoAutoMixBridge.plan(outgoing, incoming, catalog, PlannerCore.CORE26)
        assertNotNull(core26)
        assertTrue(core26!!.styleId in setOf(8, 9, 12))
    }

    @Test
    fun currentPositionGateDiffersBetweenCores() {
        val outgoing = track(120_000L, setOf(17))
        val incoming = track(120_000L, setOf(17))
        // 26B131: minOutgoingStart = current + 10.5 s. At 90 s the 96 s candidate start is too
        // early for Core27 (needs >= 100.5 s), but 25G83 only requires start >= current, so
        // Core26 still plans it.
        assertNull(
            CupertinoAutoMixBridge.plan(
                outgoing, incoming, catalog, PlannerCore.CORE27,
                currentOutgoingPositionMs = 90_000L,
            )
        )
        val core26 = CupertinoAutoMixBridge.plan(
            outgoing, incoming, catalog, PlannerCore.CORE26,
            currentOutgoingPositionMs = 90_000L,
        )
        assertNotNull(core26)
        assertTrue(core26!!.styleId in setOf(8, 9, 12))
    }

    @Test
    fun core26PlansLocalPairWithoutGenresWhileCore27DoesNot() {
        val outgoing = track(120_000L, emptySet())
        val incoming = track(120_000L, emptySet())

        val core26 = CupertinoAutoMixBridge.plan(outgoing, incoming, catalog, PlannerCore.CORE26)
        assertNotNull(core26)
        assertTrue(core26!!.styleId in setOf(8, 9, 12))
        // 26B131 requires Apple genres on both sides; no beat-matched family for a local pair.
        assertNull(CupertinoAutoMixBridge.plan(outgoing, incoming, catalog, PlannerCore.CORE27))
    }

    @Test
    fun core26OnlyPlansThe25G83FilteredStyles() {
        val outgoing = track(120_000L, setOf(17))
        val incoming = track(120_000L, setOf(17))

        val core26 = CupertinoAutoMixBridge.plan(outgoing, incoming, catalog, PlannerCore.CORE26)
        assertNotNull(core26)
        assertTrue("26 core must only emit styles 8/9/12, got " + core26!!.styleId, core26.styleId in setOf(8, 9, 12))
    }

    @Test
    fun smartCrossfadeWinsBeforeFallbackAndCarriesTheSmartGains() {
        // Outgoing 120 s: last derived section [96, 112], a loud tail until 116 s and a -60 dB fade
        // after. The 1 s slope window sees the fade at 115 s -> 3 s stable prefix, so the region is
        // [115, 120]. Incoming 90 s starts loud; style 44 wins (non-silent tail 3.98 s < 5 s).
        val outgoing = smartTrack(
            120_000L,
            listOf(0.0, 16.0, 32.0, 48.0, 64.0, 80.0, 96.0, 112.0),
            loudnessCurve(120_000L) { t -> if (t < 116.0) -20f else -60f },
        )
        val incoming = smartTrack(
            90_000L,
            listOf(0.0, 16.0, 32.0, 48.0, 64.0, 80.0),
            loudnessCurve(90_000L) { -20f },
        )

        val decision = CupertinoAutoMixBridge.planWithFallback(
            outgoing = outgoing,
            incoming = incoming,
            catalog = catalog,
            core = PlannerCore.CORE27,
            currentOutgoingPositionMs = 0L,
        )
        assertNotNull(decision)
        decision!!
        assertEquals(CupertinoAutoMixSource.Smart, decision.source)
        assertEquals(44, decision.styleId)
        assertEquals(115_000L, decision.plan.outgoingStartMs)
        assertEquals(0L, decision.plan.incomingStartMs)
        assertEquals(5_000L, decision.plan.durationMs)
        assertEquals(1.0f, decision.plan.outgoingEndRate, 1e-6f)
        assertEquals(1.0f, decision.plan.incomingStartRate, 1e-6f)

        // Smart keeps the outgoing at unity and rings 4/44 in over 2 s. Target
        // TahoeNativeWindowBridge.gain (SMART) interpolates the out_gain automation linearly, so
        // the incoming gain is 0.5 at 1 s; it must not fall back to the controller's equal-power
        // crossfade.
        val gains: AutoMixStyleGains = decision.plan.styleGains!!
        assertTrue(gains.usesOutgoing)
        assertTrue(gains.usesIncoming)
        val atStart = gains.points.first()
        assertEquals(1.0, atStart.outgoingGain, 1e-12)
        assertEquals(0.0, atStart.incomingGain, 1e-12)
        val atTwo = gains.points.minByOrNull { kotlin.math.abs(it.timeSec - 2.0) }!!
        assertEquals(1.0, atTwo.outgoingGain, 1e-12)
        assertEquals(1.0, atTwo.incomingGain, 1e-12)
        // Target bridge linear interpolation: 0.5 at 1 s.
        val atOne = gains.points.minByOrNull { kotlin.math.abs(it.timeSec - 1.0) }!!
        assertEquals(0.5, atOne.incomingGain, 1e-12)
        assertTrue(gains.points.all { it.outgoingGain == 1.0 })
    }

    @Test
    fun smartIsRejectedOnceTheOutgoingPositionHasPassedTheRegion() {
        val outgoing = smartTrack(
            120_000L,
            listOf(0.0, 16.0, 32.0, 48.0, 64.0, 80.0, 96.0, 112.0),
            loudnessCurve(120_000L) { t -> if (t < 116.0) -20f else -60f },
        )
        val incoming = smartTrack(
            90_000L,
            listOf(0.0, 16.0, 32.0, 48.0, 64.0, 80.0),
            loudnessCurve(90_000L) { -20f },
        )

        // Placement is too late: outgoingStart (115 s) is already behind the playhead (117 s).
        val late = CupertinoAutoMixBridge.planWithFallback(
            outgoing, incoming, catalog, PlannerCore.CORE27, currentOutgoingPositionMs = 117_000L,
        )
        assertNotNull(late)
        assertTrue(late!!.source != CupertinoAutoMixSource.Smart)
    }
}
