package com.ljyh.mei.playback.automix

import com.ljyh.mei.playback.AutoMixFilterState
import com.ljyh.mei.playback.AutoMixWindowSignals
import com.ljyh.mei.playback.BeatNetTrackAnalysis
import com.ljyh.mei.playback.autoMixEffectAt
import com.ljyh.mei.playback.autoMixFilterAt
import com.ljyh.mei.source.apple.web.AppleAudioAnalysis
import com.ljyh.mei.source.apple.web.AppleVocalRegion
import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.render.PureDataRenderer
import dev.amautomix.automix.render.RenderRequest
import dev.amautomix.automix.render.TimeRegion
import dev.amautomix.automix.model.Tonality
import dev.amautomix.automix.model.TonalityMode
import dev.amautomix.automix.model.TonalityTonic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The bridge turns Apple's audio-analysis (or the local window as a fallback) into the structure the
 * cupertino-mix planner consumes, then converts its decision into the SmartAutoMixPlan the controller
 * already plays. These tests pin the mapping and the end-to-end planning path.
 */
class CupertinoAutoMixBridgeTest {

    private val catalog: StyleCatalog by lazy {
        val stream = javaClass.classLoader!!.getResourceAsStream("automix/TransitionStyles.json")
            ?: error("test resource automix/TransitionStyles.json is missing")
        stream.bufferedReader(Charsets.UTF_8).use { StyleCatalog.parse(it.readText()) }
    }

    private fun quietAnalysis(bpm: Double = 120.0) =
        BeatNetTrackAnalysis(bpm = bpm, confidence = 0.9, beatsMs = LongArray(0), downbeatsMs = LongArray(0))

    private fun appleGrid(durationMs: Long, bpm: Double = 120.0, key: String? = "D minor"): AppleAudioAnalysis {
        val beatStep = (60_000.0 / bpm).toLong()
        val barStep = beatStep * 4
        val beats = (0 until (durationMs / beatStep).toInt()).map { it * beatStep }
        val bars = (0 until (durationMs / barStep).toInt()).map { it * barStep }
        return AppleAudioAnalysis(
            bpm = bpm,
            bpmBeginning = bpm,
            bpmEnding = bpm,
            beatsMs = beats.toLongArray(),
            barsMs = bars.toLongArray(),
            key = key,
        )
    }

    private fun track(
        durationMs: Long,
        genres: Set<Int> = setOf(17),
        apple: AppleAudioAnalysis? = appleGrid(durationMs),
    ) = CupertinoTrack(
        analysis = quietAnalysis(),
        apple = apple,
        genreIds = genres,
        durationMs = durationMs,
        windowStartMs = (durationMs - 32_000L).coerceAtLeast(0L),
    )

    /** InstrumentActivity rows for a track: vocals 0.7 inside [intervals] (seconds), 0.1 elsewhere. */
    private fun instrumentVocals(
        durationMs: Long,
        intervals: List<Pair<Double, Double>>,
    ): AutoMixInstrumentActivity {
        val frames = (durationMs / 1000.0 / AutoMixMelFrontend.FRAME_SECONDS).toInt()
        val vocals = FloatArray(frames) { 0.1f }
        for ((start, end) in intervals) {
            val from = (start / AutoMixMelFrontend.FRAME_SECONDS).toInt().coerceAtLeast(0)
            val to = (end / AutoMixMelFrontend.FRAME_SECONDS).toInt().coerceAtMost(frames)
            for (index in from until to) vocals[index] = 0.7f
        }
        return AutoMixInstrumentActivity(
            vocals = vocals,
            drums = FloatArray(frames) { 0.2f },
            bass = FloatArray(frames) { 0.2f },
            others = FloatArray(frames) { 0.1f },
        )
    }

    @Test
    fun instrumentActivitySuppliesVocalRegionsWhenAppleVocalActivityIsMissing() {
        // Apple's audio-analysis answered without vocalActivity; the model's significant-vocal
        // intervals stand in as region strength 3 ("high").
        val activity = instrumentVocals(120_000L, listOf(10.0 to 20.0))
        val expected = activity.vocalIntervals()
        assertEquals(1, expected.size)
        val track = track(120_000L).copy(
            structure = AutoMixStructure(emptyList(), emptyList(), 120.0, instrument = activity),
        )
        val regions = CupertinoAutoMixBridge.vocalRegions(track)

        assertEquals(1, regions.size)
        assertTrue(regions[0].isSignificant)
        assertEquals(3, regions[0].strength)
        assertEquals(expected[0].startSeconds, regions[0].start, 1e-12)
        assertEquals(expected[0].endSeconds, regions[0].end, 1e-12)
        // the 0.5 s moving average trims the plateau edges: 10.05 .. 19.95 s for a 10..20 s plateau
        assertEquals(10.05, regions[0].start, 0.1)
        assertEquals(19.95, regions[0].end, 0.1)
    }

    @Test
    fun appleVocalActivityWinsOverTheInstrumentModel() {
        val apple = appleGrid(120_000L).copy(
            vocalActivity = listOf(AppleVocalRegion(startMs = 0L, endMs = 4_000L, strength = "high")),
        )
        val model = instrumentVocals(120_000L, listOf(10.0 to 20.0))
        val track = track(120_000L, apple = apple).copy(
            structure = AutoMixStructure(emptyList(), emptyList(), 120.0, instrument = model),
        )

        val regions = CupertinoAutoMixBridge.vocalRegions(track)

        assertEquals(1, regions.size)
        assertEquals(0.0, regions[0].start, 1e-12)
        assertEquals(4.0, regions[0].end, 1e-12)
        assertEquals(3, regions[0].strength)
    }

    @Test
    fun leadingVocalsFallsBackToTheInstrumentActivityModel() {
        val info = CupertinoAutoMixBridge.transitionInfo(track(120_000L))
        fun trackWithVocals(intervals: List<Pair<Double, Double>>) = track(120_000L).copy(
            structure = AutoMixStructure(
                emptyList(), emptyList(), 120.0,
                instrument = instrumentVocals(120_000L, intervals),
            ),
        )
        // a significant vocal interval starting at 0 s -> leading vocals
        assertTrue(CupertinoAutoMixBridge.leadingVocals(trackWithVocals(listOf(0.0 to 6.0)), info))
        // a vocal interval in the middle of the song does not start at the reference time
        assertFalse(CupertinoAutoMixBridge.leadingVocals(trackWithVocals(listOf(10.0 to 20.0)), info))
        // without any vocal data (Apple's vocalActivity is empty here) the flag stays false
        assertFalse(CupertinoAutoMixBridge.leadingVocals(track(120_000L), info))
    }

    @Test
    fun structureComesFromTheAppleGridWithDerivedPhrasesAndSections() {
        val info = CupertinoAutoMixBridge.transitionInfo(track(120_000L))

        assertEquals(60, info.downbeats.size)
        assertEquals(240, info.beats.size)
        assertTrue(info.downbeats[0].sectionBoundary)
        assertTrue(info.downbeats[8].sectionBoundary)
        assertTrue(info.downbeats[16].sectionBoundary)
        assertTrue(info.downbeats[32].sectionBoundary)
        assertFalse(info.downbeats[4].sectionBoundary)
        // 60 bars -> phrases start at 0, 8, ..., 56 (8); sections every 8 bars too (8)
        assertEquals(8, info.phrases.size)
        assertEquals(8, info.sections.size)
        // the tempo segments (one constant bpm) become the beat stability map: one full range
        assertEquals(1, info.beatStabilityMap.size)
        assertEquals(0.0, info.beatStabilityMap[0].startTime, 1e-9)
        assertEquals(120.0, info.beatStabilityMap[0].endTime, 1e-9)
        assertEquals(120.0, info.averageTempo, 1e-9)
        assertEquals(120.0, info.planningDurationSeconds, 1e-9)
    }

    @Test
    fun missingAppleGridStillBuildsFromTheLocalWindow() {
        val analysis = BeatNetTrackAnalysis(
            bpm = 120.0,
            confidence = 0.8,
            beatsMs = (0 until 8).map { 4_000L + it * 500L }.toLongArray(),
            downbeatsMs = longArrayOf(4_000L, 6_000L, 8_000L),
        )
        val info = CupertinoAutoMixBridge.transitionInfo(
            CupertinoTrack(analysis, null, emptySet(), 60_000L, 28_000L)
        )

        assertEquals(3, info.downbeats.size)
        assertEquals(4.0, info.downbeats[0].time, 1e-9)
        assertEquals(8, info.beats.size)
        assertEquals(120.0, info.averageTempo, 1e-9)
    }

    @Test
    fun tonalityTagFollowsTheCircleOfFifthsRules() {
        val dMinor = AppleAudioAnalysis(bpm = 120.0, key = "D minor")
        val aMinor = AppleAudioAnalysis(bpm = 120.0, key = "A minor")
        val eMinor = AppleAudioAnalysis(bpm = 120.0, key = "E minor")
        val dMajor = AppleAudioAnalysis(bpm = 120.0, key = "D major")
        val absent = AppleAudioAnalysis(bpm = 120.0)

        assertEquals(1, CupertinoAutoMixBridge.tonalityTag(dMinor, dMinor))
        assertEquals(1, CupertinoAutoMixBridge.tonalityTag(dMinor, aMinor))
        assertEquals(-1, CupertinoAutoMixBridge.tonalityTag(dMinor, eMinor))
        // parallel major/minor is incompatible in this model
        assertEquals(-1, CupertinoAutoMixBridge.tonalityTag(dMinor, dMajor))
        assertEquals(0, CupertinoAutoMixBridge.tonalityTag(dMinor, absent))
        assertEquals(0, CupertinoAutoMixBridge.tonalityTag(absent, dMinor))
    }

    @Test
    fun tonalityParsesEnharmonicKeyNames() {
        assertEquals(
            Tonality(TonalityTonic.D_FLAT, TonalityMode.MAJOR),
            CupertinoAutoMixBridge.tonalityOf("C# major"),
        )
        assertEquals(
            Tonality(TonalityTonic.E_FLAT, TonalityMode.MINOR),
            CupertinoAutoMixBridge.tonalityOf("D# minor"),
        )
        assertNull(CupertinoAutoMixBridge.tonalityOf("No Key"))
        assertNull(CupertinoAutoMixBridge.tonalityOf(null))
    }

    @Test
    fun plannerPicksTheBeatMatchedDanceStyleForMatchingTempos() {
        val decision = CupertinoAutoMixBridge.plan(
            outgoing = track(120_000L),
            incoming = track(90_000L),
            catalog = catalog,
        )

        assertNotNull(decision)
        decision!!
        assertEquals(17, decision.styleId)
        assertEquals("Dance - Repeater", decision.styleName)
        assertEquals(32_000L, decision.plan.durationMs)
        assertTrue(decision.plan.outgoingStartMs >= 75_000L)
        assertTrue(decision.plan.outgoingStartMs < 120_000L)
        assertEquals(0L, decision.plan.incomingStartMs)
        assertTrue(decision.plan.incomingStartMs + decision.plan.durationMs <= 60_000L)
        assertEquals(1.0f, decision.plan.outgoingEndRate, 1e-6f)
        assertEquals(1.0f, decision.plan.incomingStartRate, 1e-6f)
        assertTrue(decision.score > 70.0)
    }

    @Test
    fun plannerIsDeterministicForTheSamePair() {
        val first = CupertinoAutoMixBridge.plan(track(120_000L), track(90_000L), catalog)
        val second = CupertinoAutoMixBridge.plan(track(120_000L), track(90_000L), catalog)

        assertEquals(first?.plan, second?.plan)
        assertEquals(first?.styleId, second?.styleId)
    }

    @Test
    fun noGenresMeansNoBeatMatchedFamilyAndTheBridgeDeclines() {
        assertNull(
            CupertinoAutoMixBridge.plan(
                track(120_000L, genres = emptySet()),
                track(90_000L),
                catalog,
            )
        )
    }

    @Test
    fun noBeatGridMeansNoPlan() {
        val empty = CupertinoTrack(quietAnalysis(), null, setOf(17), 120_000L, 88_000L)
        assertNull(CupertinoAutoMixBridge.plan(empty, track(90_000L), catalog))
    }

    @Test
    fun tempoRideRatesFollowTheRegionSpans() {
        // am_apple_beat_matched_rates (tempo_relationship.c):
        //   ratio = multiplier * inIntervals / outIntervals; adjustedSpan = inSpan / ratio;
        //   outgoingEnd = outSpan / adjustedSpan;
        //   incomingStart = ramp(adjustedSpan/outSpan -> 1) at the incoming region start.
        // Equal spans and equal beat densities -> no ride at all.
        val (sameOut, sameIn) = CupertinoAutoMixBridge.tempoRideRates(
            outgoingIntervals = 64.0, incomingIntervals = 64.0,
            outgoingSpan = 32.0, incomingSpan = 32.0,
            incomingStartSec = 10.0, incomingEndSec = 42.0, multiplier = 1.0,
        )
        assertEquals(1.0, sameOut, 1e-9)
        assertEquals(1.0, sameIn, 1e-9)

        // Incoming region: 28 s holding 48 beats against an outgoing region of 32 s / 64 beats.
        val (out, inc) = CupertinoAutoMixBridge.tempoRideRates(
            outgoingIntervals = 64.0, incomingIntervals = 48.0,
            outgoingSpan = 32.0, incomingSpan = 28.0,
            incomingStartSec = 10.0, incomingEndSec = 38.0, multiplier = 1.0,
        )
        val ratio = 48.0 / 64.0
        val adjustedSpan = 28.0 / ratio
        assertEquals(32.0 / adjustedSpan, out, 1e-9)
        val initial = adjustedSpan / 32.0
        val progress = adjustedSpan / (adjustedSpan + 28.0)
        assertEquals(initial + (1.0 - initial) * progress, inc, 1e-9)
    }

    @Test
    fun tempoRideLeavesEqualisedRegionsAtOne() {
        // 90 bpm outgoing against 180 bpm incoming: the candidates are trimmed so their spans and
        // beat spans match (multiplier 0.5 * 2x beats), so am_apple_beat_matched_rates gives 1x on
        // both lanes. (The old 1/m, m mapping was wrong.)
        val decision = CupertinoAutoMixBridge.plan(
            outgoing = track(120_000L, apple = appleGrid(120_000L, bpm = 90.0)),
            incoming = track(90_000L, apple = appleGrid(90_000L, bpm = 180.0)),
            catalog = catalog,
        )

        assertNotNull(decision)
        decision!!
        assertEquals(1.0f, decision.plan.outgoingEndRate, 1e-3f)
        assertEquals(1.0f, decision.plan.incomingStartRate, 1e-3f)
    }

    @Test
    fun styleGainEnvelopeComesFromTheChosenStyle() {
        // Both pop styles (16, 20) carry out_gain ramps on both lanes.
        val decision = CupertinoAutoMixBridge.plan(
            outgoing = track(120_000L, genres = setOf(14)),
            incoming = track(95_000L, genres = setOf(14)),
            catalog = catalog,
        )

        assertNotNull(decision)
        val gains = decision!!.plan.styleGains
        assertNotNull(gains)
        assertTrue(gains!!.usesOutgoing)
        assertTrue(gains.usesIncoming)
        val last = gains.points.last()
        assertEquals(1.0, last.incomingGain, 0.05)
        assertEquals(0.0, last.outgoingGain, 0.05)
    }

    @Test
    fun danceStyleLeavesTheOutgoingTurnToTheCrossfadeCurve() {
        // Style 17 has no outgoing out_gain ramp: only the incoming envelope is taken from the style.
        val decision = CupertinoAutoMixBridge.plan(track(120_000L), track(90_000L), catalog)!!

        val gains = decision.plan.styleGains
        assertNotNull(gains)
        assertFalse(gains!!.usesOutgoing)
        assertTrue(gains.usesIncoming)
        assertEquals(1.0, gains.points.last().incomingGain, 0.05)
        // the transition plan also carries the style identity for the UI/log
        assertEquals(17, decision.plan.styleId)
        assertEquals("Dance - Repeater", decision.plan.styleName)
    }

    @Test
    fun filteredStyleCarriesLowPassAndHighPassFilters() {
        // Genre 8 only matches the filtered-crossfade family; its styles filter at least one lane.
        val decision = CupertinoAutoMixBridge.plan(
            outgoing = track(120_000L, genres = setOf(8)),
            incoming = track(90_000L, genres = setOf(8)),
            catalog = catalog,
        )

        assertNotNull(decision)
        val filters = decision!!.plan.styleFilters
        assertNotNull(filters)
        filters!!
        val outgoingLowPass = filters.outgoing.lowPassHz
        assertNotNull(outgoingLowPass)
        assertTrue(outgoingLowPass!!.valueAt(0.0) > 10_000.0)
        assertTrue(outgoingLowPass.valueAt(filters.durationSeconds) < 3_000.0)
        val incomingLowPass = filters.incoming.lowPassHz
        assertNotNull(incomingLowPass)
        assertTrue(incomingLowPass!!.valueAt(filters.durationSeconds) > 10_000.0)
    }

    @Test
    fun popReverbStyleCarriesTheRemixReverb() {
        // The pop family's winner here is style 20 (reverb): its REMIX_FX opens a reverb on the
        // outgoing lane from 0.3125 on, but it has no AUX_DELAY.
        val decision = CupertinoAutoMixBridge.plan(
            outgoing = track(120_000L, genres = setOf(14)),
            incoming = track(95_000L, genres = setOf(14)),
            catalog = catalog,
        )

        assertNotNull(decision)
        assertEquals(20, decision!!.styleId)
        val effects = decision.plan.styleEffects
        assertNotNull(effects)
        assertTrue(effects!!.outgoing.hasReverb)
        assertFalse(effects.outgoing.hasDelay)

        val start = autoMixEffectAt(0f, effects, effects.outgoing)!!
        assertFalse(start.reverbOn)
        assertEquals(0f, start.reverbSend, 1e-4f)
        val end = autoMixEffectAt(1f, effects, effects.outgoing)!!
        assertTrue(end.reverbOn)
        assertTrue(end.reverbSend > 0.5f)
        assertTrue(end.reverbWet > 0.5f)
    }

    @Test
    fun hipHopFamilyCarriesItsRemixChain() {
        // 120 vs 142 bpm sits outside the tight (0.16) gate but inside the expanded (0.287) one, so
        // the filtered family (tight gate) cannot take the pair and a Hiphop style wins:
        // 15 (delay out) or 18 (looping).
        val decision = CupertinoAutoMixBridge.plan(
            outgoing = track(120_000L, genres = setOf(15)),
            incoming = track(90_000L, genres = setOf(15), apple = appleGrid(90_000L, bpm = 142.0)),
            catalog = catalog,
        )

        assertNotNull(decision)
        decision!!
        assertTrue("winner style " + decision.styleId, decision.styleId == 15 || decision.styleId == 18)
        val effects = decision.plan.styleEffects
        if (decision.styleId == 15) {
            assertNotNull(effects)
            assertTrue(effects!!.outgoing.hasDelay)
            assertNotNull(effects.outgoing.delayDryWet)
            assertTrue(effects.incoming.isEmpty)
        } else {
            assertNotNull("looping style should carry the repeater chain", effects)
            assertNotNull(effects!!.outgoing.repeaterOn)
        }
    }

    @Test
    fun danceStyleCarriesRemixFilters() {
        // Style 17's REMIX_FX sweeps filter A (high-pass 20 -> 1000 Hz) and filter B (low-pass
        // 20000 -> 20 Hz) on the outgoing lane.
        val decision = CupertinoAutoMixBridge.plan(track(120_000L), track(90_000L), catalog)!!
        assertEquals(17, decision.styleId)
        val filters = decision.plan.styleFilters!!
        assertNotNull(filters.outgoing.remixFilterACutoff)
        assertNotNull(filters.outgoing.remixFilterBCutoff)

        val end = autoMixFilterAt(1f, filters, filters.outgoing)!!
        assertEquals(1_000f, end.remixFilterAHz, 5f)
        assertTrue(end.remixFilterAHighPass)
        assertEquals(20f, end.remixFilterBHz, 5f)
        org.junit.Assert.assertFalse(end.remixFilterBHighPass)
        // the lane's plain LP/HP stay untouched by style 17; the remix sweep does the filtering
        assertEquals(AutoMixFilterState.DEFAULT_LOW_PASS_HZ, end.lowPassHz, 1f)
    }

    @Test
    fun danceStyleCarriesReverbAndFlanger() {
        // Style 17's REMIX_FX also opens a reverb (from 0.72) and a flanger (mix 0 -> 0.45).
        val decision = CupertinoAutoMixBridge.plan(track(120_000L), track(90_000L), catalog)!!
        assertEquals(17, decision.styleId)
        val effects = decision.plan.styleEffects
        assertNotNull(effects)
        assertTrue(effects!!.outgoing.hasReverb)
        assertNotNull(effects.outgoing.flangerOn)
        assertNotNull(effects.outgoing.flangerMix)

        assertNotNull(effects.outgoing.repeaterOn)
        // repeater opens at the halfway point (0.5), rate steps 1..5 near the end, mix stays 1
        val beforeRepeater = autoMixEffectAt(0.25f, effects, effects.outgoing)!!
        assertFalse(beforeRepeater.repeaterOn)
        val late = autoMixEffectAt(0.9f, effects, effects.outgoing)!!
        assertTrue(late.repeaterOn)
        assertEquals(1f, late.repeaterMix, 1e-3f)
        assertTrue(late.repeaterRate >= 3f)
        assertTrue(late.beatsPerMinute > 60f)

        val end = autoMixEffectAt(1f, effects, effects.outgoing)!!
        assertTrue(end.reverbOn)
        assertTrue(end.flangerOn)
        assertTrue(end.flangerMix > 0.1f)
        // the incoming lane of style 17 only sweeps filters, so it has no effect chain
        assertTrue(effects.incoming.isEmpty)
    }

    @Test
    fun structureFromTheModelReplacesTheDerivedPhrasesAndSections() {
        // 120 bpm, 120 s: 60 bars of 2 s. The StructuralFeatures model reports phrase/section
        // boundaries that need not sit on the 8/16-bar grid.
        val structure = AutoMixStructure(
            phrases = listOf(0.0, 8.0, 24.0, 40.0),
            sections = listOf(0.0, 24.0, 48.0),
            durationSeconds = 120.0,
        )
        val info = CupertinoAutoMixBridge.transitionInfo(
            track(120_000L).copy(structure = structure),
        )

        assertEquals(4, info.phrases.size)
        assertEquals(0.0, info.phrases[0].startTime, 1e-9)
        assertEquals(8.0, info.phrases[0].endTime, 1e-9)
        assertEquals(24.0, info.phrases[1].endTime, 1e-9)
        assertEquals(120.0, info.phrases.last().endTime, 1e-9)
        assertEquals(3, info.sections.size)
        assertEquals(24.0, info.sections[0].endTime, 1e-9)
        assertEquals(48.0, info.sections[1].endTime, 1e-9)

        // section boundaries mark the downbeats nearest the model's section starts (bars 0, 12, 24)
        assertTrue(info.downbeats[0].sectionBoundary)
        assertTrue(info.downbeats[12].sectionBoundary)
        assertTrue(info.downbeats[24].sectionBoundary)
        assertFalse(info.downbeats[16].sectionBoundary)
        assertEquals(3, info.downbeats.count { it.sectionBoundary })
    }

    @Test
    fun outgoingLoudnessGateUsesTheBeatNetLoudnessCurve() {
        fun withLoudness(durationMs: Long, level: Float): CupertinoTrack {
            val base = track(durationMs)
            return base.copy(
                analysis = base.analysis.copy(
                    signals = AutoMixWindowSignals(
                        regionStartMs = base.windowStartMs,
                        energy = FloatArray(1600),
                        loudnessDb = FloatArray(1600) { level },
                        low = FloatArray(1600),
                        mid = FloatArray(1600),
                        high = FloatArray(1600),
                        novelty = FloatArray(1600),
                    )
                )
            )
        }

        // -20 dB across the outgoing tail window: the gate passes and the pair still plans
        assertNotNull(CupertinoAutoMixBridge.plan(withLoudness(120_000L, -20f), withLoudness(90_000L, -20f), catalog))
        // -50 dB: below the -30 dB average floor, every outgoing candidate is rejected
        assertNull(CupertinoAutoMixBridge.plan(withLoudness(120_000L, -50f), withLoudness(90_000L, -20f), catalog))
    }

    @Test
    fun rateRampWindowFollowsTheStyleTsRateAnchors() {
        // am_apple_resolve_style_rate_ramp: TIME_STRETCHING placement first, then ts_rate anchors.
        // The 27.2.1 reachable styles place TIME_STRETCHING over the whole region.
        val style8 = CupertinoAutoMixBridge.tsRampWindow(catalog.byId(8)!!, 10.0, 30.0, 2.0)
        assertEquals(0f, style8.first, 1e-6f)
        assertEquals(1f, style8.second, 1e-6f)
        // styles 15 / 16 finish the tempo ride early (ts_rate end 0.75 / 0.5)
        assertEquals(0.75f, CupertinoAutoMixBridge.tsRampWindow(catalog.byId(15)!!, 10.0, 30.0, 2.0).second, 1e-6f)
        assertEquals(0.5f, CupertinoAutoMixBridge.tsRampWindow(catalog.byId(16)!!, 10.0, 30.0, 2.0).second, 1e-6f)
        // style 10 places TIME_STRETCHING at 0.75..1: the window starts there, not at 0
        val style10 = CupertinoAutoMixBridge.tsRampWindow(catalog.byId(10)!!, 4.0, 12.0, 2.0)
        assertEquals(0.75f, style10.first, 1e-6f)
        assertEquals(1f, style10.second, 1e-6f)
    }

    @Test
    fun planCarriesTheNativeRateSchedulePerLane() {
        val decision = CupertinoAutoMixBridge.plan(track(120_000L), track(90_000L), catalog)!!
        val outgoing = decision.plan.outgoingRateLane
        val incoming = decision.plan.incomingRateLane
        assertNotNull(outgoing)
        assertNotNull(incoming)
        outgoing!!
        incoming!!
        // outgoing ramps 1x -> outgoingEndRate over the outgoing candidate region (song time)
        assertEquals(1.0, outgoing.startRate, 1e-6)
        assertEquals(decision.plan.outgoingEndRate.toDouble(), outgoing.endRate, 1e-6)
        val regionStart = decision.plan.outgoingStartMs / 1000.0
        val regionEnd = regionStart + decision.plan.durationMs / 1000.0
        assertEquals(regionStart, outgoing.steps.first().songStartSec, 1e-6)
        assertEquals(regionEnd, outgoing.steps.last().songEndSec, 1e-6)
        assertTrue(outgoing.steps.all { it.rate > 0f && it.songEndSec > it.songStartSec })
        // incoming starts at incomingStartRate and settles at 1x
        assertEquals(decision.plan.incomingStartRate.toDouble(), incoming.startRate, 1e-6)
        assertEquals(1.0, incoming.endRate, 1e-6)
        assertTrue(incoming.steps.isNotEmpty())
        // the controller sampler resolves a rate for a content position inside the table
        val sampled = com.ljyh.mei.playback.autoMixTempoRate(outgoing, regionStart + 1.0, -1f)
        assertTrue(sampled > 0f)
    }

    @Test
    fun inputGainAndLfoPhaseSyncTracksComeFromTheStyleProgram() {
        fun program(styleId: Int) = PureDataRenderer().render(
            RenderRequest(
                style = catalog.byId(styleId)!!,
                outgoingRegion = TimeRegion(40.0, 60.0),
                incomingRegion = TimeRegion(0.0, 20.0),
                outgoingBpm = 120.0,
                incomingBpm = 120.0,
                transitionSeconds = 20.0,
            ),
        )
        // Style 16 (Pop - Delay out) carries INPUT_GAIN player_gain 1 -> 0: collected as the lane
        // input gain (Gain1, before AURemixFX).
        val pop = program(16)
        val popEffect = CupertinoAutoMixBridge.laneEffect(pop.outgoing)
        assertNotNull(popEffect.playerGain)
        // Style 17 (Dance - Repeater) has remixfx_lfo_phase_sync 1 -> 1: collected for the LFO reset.
        val dance = program(17)
        assertNotNull(CupertinoAutoMixBridge.laneEffect(dance.outgoing).lfoPhaseSync)
        // Style 19 has the gater noise pair (both 0 there): collected for the noise layer.
        val anyKey = program(19)
        val noiseEffect = CupertinoAutoMixBridge.laneEffect(anyKey.outgoing)
        assertNotNull(noiseEffect.gaterNoiseLevel)
        assertNotNull(noiseEffect.gaterNoiseCutoff)
        // No current style carries hp_reso (HIGH_PASS only has hp_cutoff_freq), so the lane filter
        // track stays null and the high-pass keeps Q = 1.
        assertNull(CupertinoAutoMixBridge.laneFilter(dance.outgoing).highPassResonance)
    }
}
