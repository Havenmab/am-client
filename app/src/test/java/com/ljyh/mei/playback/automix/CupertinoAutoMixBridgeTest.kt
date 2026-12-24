package com.ljyh.mei.playback.automix

import com.ljyh.mei.playback.AutoMixFilterState
import com.ljyh.mei.playback.AutoMixStyleGains
import com.ljyh.mei.playback.AutoMixWindowSignals
import com.ljyh.mei.playback.BeatNetTrackAnalysis
import com.ljyh.mei.playback.autoMixEffectAt
import com.ljyh.mei.playback.autoMixFilterAt
import com.ljyh.mei.playback.autoMixStyleGainsAt
import com.ljyh.mei.source.apple.web.AppleAudioAnalysis
import com.ljyh.mei.source.apple.web.AppleVocalRegion
import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.render.PureDataRenderer
import dev.amautomix.automix.render.RenderRequest
import dev.amautomix.automix.render.TimeRegion
import dev.amautomix.automix.model.LoudnessSample
import dev.amautomix.automix.model.Tonality
import dev.amautomix.automix.model.TonalityMode
import dev.amautomix.automix.model.TonalityTonic
import dev.amautomix.automix.planner.PlannerCore
import dev.amautomix.automix.planner.StrategyFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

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
        // Target 26B131 computes tonalityTag from TahoeMusicalInput.eligibleWith
        // (TransitionDiagnostics 4907-4910): a missing key is ABSENT tonality (incompatible
        // relationship), so without an out-of-band melodicness the tag is -1, not "missing".
        assertEquals(-1, CupertinoAutoMixBridge.tonalityTag(dMinor, absent))
        assertEquals(-1, CupertinoAutoMixBridge.tonalityTag(absent, dMinor))
        // With the analysis object absent the music input is unresolved -> tag 0.
        assertEquals(0, CupertinoAutoMixBridge.tonalityTag(null, dMajor))
        assertEquals(0, CupertinoAutoMixBridge.tonalityTag(dMinor, null))
        // An unreadable key string makes TahoeMusicalInput.read return null -> unresolved (0).
        assertEquals(
            0,
            CupertinoAutoMixBridge.tonalityTag(dMinor, AppleAudioAnalysis(bpm = 120.0, key = "No Key")),
        )
        // eligibleWith = compatible key OR melodicness outside the inclusive [0.25, 1.0] band.
        assertEquals(
            1,
            CupertinoAutoMixBridge.tonalityTag(dMinor, eMinor.copy(melodicness = 1.5)),
        )
        assertEquals(
            1,
            CupertinoAutoMixBridge.tonalityTag(dMinor.copy(melodicness = 0.2), absent),
        )
        // inside the band does not rescue an incompatible/absent key
        assertEquals(
            -1,
            CupertinoAutoMixBridge.tonalityTag(dMinor.copy(melodicness = 0.5), absent.copy(melodicness = 0.8)),
        )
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
        // Target weighted selection (DJB2 seed over 120/118 s) draws style 17 out of the
        // {17,19,8,9} winners; a 90 s incoming cannot host the 16-bar style 17 recipe and selects 9.
        val decision = CupertinoAutoMixBridge.plan(
            outgoing = track(120_000L),
            incoming = track(118_000L),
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
    fun unknownGenrePairFallsBackInsteadOfInventingAFamily() {
        // A genre outside every 26B131 family (Soundtrack 16) must not enter a beat-matched
        // family. Target And-Mix declines Beat and lets the next tier win; with no loudness/Smart
        // evidence that is the A1 constant-power crossfade, not an invented filtered family.
        val outgoing = track(120_000L, genres = setOf(16))
        val incoming = track(90_000L, genres = setOf(16))

        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!

        assertTrue(decision.fallback)
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, decision.source)
    }

    @Test
    fun repeatOneLoopPairPlansTheSongIntoItsOwnHead() {
        // Repeat-one hands the controller the current item as the next one. The bridge must plan
        // that (song, song) pair like any other: target selection draws style 8 over the tail
        // 96..112 s and the head 0..16 s. The A1 fallback covers the same pair when no genre family
        // matches.
        val outgoing = track(120_000L)
        val incoming = track(120_000L).copy(windowStartMs = 0L)

        val decision = CupertinoAutoMixBridge.plan(outgoing, incoming, catalog)!!
        // Target weighted selection over the {17,19,8,9} winners of the 120/120 s pair draws
        // style 8 (score 20.096); its 8-bar recipe covers outgoing 96..112 s and incoming 0..16 s.
        assertEquals(8, decision.styleId)
        assertEquals("BM - Filter high to low", decision.styleName)
        assertEquals(16_000L, decision.plan.durationMs)
        assertEquals(96_000L, decision.plan.outgoingStartMs)
        assertEquals(0L, decision.plan.incomingStartMs)

        val noGenres = track(120_000L, genres = emptySet())
        val fallback = CupertinoAutoMixBridge.planWithFallback(
            noGenres,
            noGenres.copy(windowStartMs = 0L),
            catalog,
        )!!
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, fallback.source)
        assertEquals(118_000L, fallback.plan.outgoingStartMs)
        assertEquals(0L, fallback.plan.incomingStartMs)
        assertEquals(2_000L, fallback.plan.durationMs)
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
        val decision = CupertinoAutoMixBridge.plan(track(120_000L), track(118_000L), catalog)!!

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
        // 20000 -> 20 Hz) on the outgoing lane. 120/118 s is a target pair that selects style 17.
        val decision = CupertinoAutoMixBridge.plan(track(120_000L), track(118_000L), catalog)!!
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
        val decision = CupertinoAutoMixBridge.plan(track(120_000L), track(118_000L), catalog)!!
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
        // The incoming lane of style 17 has REMIX_FX with remixfx_beats_per_minute (the filters live
        // in styleFilters), so the effect lane is non-empty but inert: bpm only, no switches/wet.
        val incomingSettings = autoMixEffectAt(1f, effects, effects.incoming)
        assertNotNull(incomingSettings)
        assertFalse(incomingSettings!!.repeaterOn)
        assertFalse(incomingSettings.flangerOn)
        assertFalse(incomingSettings.gaterOn)
        assertFalse(incomingSettings.reverbOn)
        assertFalse(incomingSettings.wetBranchEnabled)
        assertTrue(incomingSettings.remixFxEnabled == true)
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

    /** A 50 fps loudness window; [loudnessDb] receives song seconds and returns dB. */
    private fun trackWithLoudness(
        durationMs: Long,
        windowStartMs: Long,
        genres: Set<Int> = setOf(17),
        loudnessDb: (Double) -> Float,
    ): CupertinoTrack {
        val base = track(durationMs, genres)
        val frames = 1600
        return base.copy(
            windowStartMs = windowStartMs,
            analysis = base.analysis.copy(
                signals = AutoMixWindowSignals(
                    regionStartMs = windowStartMs,
                    energy = FloatArray(frames),
                    loudnessDb = FloatArray(frames) { index ->
                        loudnessDb(windowStartMs / 1000.0 + index / 50.0)
                    },
                    low = FloatArray(frames),
                    mid = FloatArray(frames),
                    high = FloatArray(frames),
                    novelty = FloatArray(frames),
                ),
            ),
        )
    }

    /** The sampled fallback gain pair at [seconds] (the native 0.02 s render grid). */
    private fun gainAt(gains: AutoMixStyleGains, seconds: Double): Pair<Double, Double> {
        val point = gains.points.minByOrNull { abs(it.timeSec - seconds) } ?: error("no gain points")
        assertTrue("no gain point on the 0.02 s grid near " + seconds, abs(point.timeSec - seconds) < 0.011)
        return point.outgoingGain to point.incomingGain
    }

    /** A whole-song 50 fps loudness curve: sample i is at i * 0.02 s. */
    private fun loudnessCurve(durationMs: Long, level: (Double) -> Float): List<LoudnessSample> {
        val frames = (durationMs / 1000.0 / 0.02).toInt()
        return List(frames) { index -> LoudnessSample(level(index * 0.02).toDouble(), index * 0.02) }
    }

    @Test
    fun noBeatMatchedWinnerFallsBackToTheConstantPowerCrossfade() {
        val outgoing = track(120_000L, genres = emptySet())
        val incoming = track(90_000L)
        // without genres the beat-matched families cannot match ...
        assertNull(CupertinoAutoMixBridge.plan(outgoing, incoming, catalog))
        // ... and the A1 fallback candidate stands in
        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!

        assertTrue(decision.fallback)
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, decision.source)
        assertEquals(1, decision.styleId)
        assertEquals("constant-power cross-fade", decision.styleName)
        assertNull(decision.family)
        assertEquals(0, decision.matchedBars)
        assertEquals(1.0, decision.relationship, 1e-12)
        // TahoeLowerPolicyScore: base 1.0 + 0.001 * (leadEnd - followEnd) = 1 + 0.001 * (120 - 2)
        assertEquals(1.118, decision.score, 1e-12)

        val plan = decision.plan
        // FallbackStyle.fallbackRegions: outgoing [D - 2, D], incoming [0, 2], 2 s transition
        assertEquals(118_000L, plan.outgoingStartMs)
        assertEquals(0L, plan.incomingStartMs)
        assertEquals(2_000L, plan.durationMs)
        assertEquals(1, plan.styleId)
        assertEquals("constant-power cross-fade", plan.styleName)
        // no tempo ride, filters or effects: the fallback is pure cross-fade gain ramps
        assertEquals(1.0f, plan.outgoingEndRate, 1e-6f)
        assertEquals(1.0f, plan.incomingStartRate, 1e-6f)
        assertNull(plan.outgoingRateLane)
        assertNull(plan.incomingRateLane)
        assertNull(plan.styleFilters)
        assertNull(plan.styleEffects)

        val gains = plan.styleGains!!
        assertTrue(gains.usesOutgoing)
        assertTrue(gains.usesIncoming)
        assertEquals(0.0, gains.points.first().timeSec, 1e-12)
        assertEquals(2.0, gains.points.last().timeSec, 1e-12)
        // Target playback gain (TahoeNativeWindowBridge.gain, FALLBACK): raw equal-power
        // cos/sin over the outgoing region window (angle = x * pi/2), not the sqrt tags of the
        // FallbackStyle model (those feed the native fallbackGain helper).
        assertEquals(1.0, gainAt(gains, 0.0).first, 1e-12)
        assertEquals(0.0, gainAt(gains, 0.0).second, 1e-12)
        assertEquals(0.0, gainAt(gains, 2.0).first, 1e-9)
        assertEquals(1.0, gainAt(gains, 2.0).second, 1e-12)
        assertEquals(sqrt(0.5), gainAt(gains, 1.0).first, 1e-9)
        assertEquals(sqrt(0.5), gainAt(gains, 1.0).second, 1e-9)
        assertEquals(kotlin.math.cos(kotlin.math.PI / 8.0), gainAt(gains, 0.5).first, 1e-9)
        assertEquals(kotlin.math.sin(kotlin.math.PI / 8.0), gainAt(gains, 0.5).second, 1e-9)
        // the controller samples the envelope by transition progress
        val (outgoingMid, incomingMid) = autoMixStyleGainsAt(0.5f, 1f, 0f, gains)
        assertEquals(sqrt(0.5).toFloat(), outgoingMid, 1e-5f)
        assertEquals(sqrt(0.5).toFloat(), incomingMid, 1e-5f)
    }

    @Test
    fun beatMatchedWinnerStillWinsOverTheFallback() {
        val beatMatched = CupertinoAutoMixBridge.planWithFallback(track(120_000L), track(118_000L), catalog)!!

        assertFalse(beatMatched.fallback)
        assertEquals(CupertinoAutoMixSource.BeatMatched, beatMatched.source)
        assertEquals(17, beatMatched.styleId)
        assertEquals(32_000L, beatMatched.plan.durationMs)
        // the fallback-aware entry is exactly the beat-matched plan when there is a winner
        assertEquals(beatMatched, CupertinoAutoMixBridge.plan(track(120_000L), track(118_000L), catalog))
    }

    @Test
    fun noBeatGridStillGetsTheFallbackCandidate() {
        val empty = CupertinoTrack(quietAnalysis(), null, setOf(17), 120_000L, 88_000L)
        val incoming = track(90_000L)
        // no downbeats: the beat-matched chain has nothing to plan
        assertNull(CupertinoAutoMixBridge.plan(empty, incoming, catalog))

        val decision = CupertinoAutoMixBridge.planWithFallback(empty, incoming, catalog)!!

        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, decision.source)
        assertEquals(118_000L, decision.plan.outgoingStartMs)
        assertEquals(0L, decision.plan.incomingStartMs)
        assertEquals(2_000L, decision.plan.durationMs)
    }

    @Test
    fun fallbackNeedsTwoSecondsOnBothTracks() {
        // FallbackStyle.fallbackRegions rejects either track below 2 s
        assertNull(
            CupertinoAutoMixBridge.planWithFallback(track(1_500L, genres = emptySet()), track(90_000L), catalog)
        )
        assertNull(
            CupertinoAutoMixBridge.planWithFallback(track(120_000L, genres = emptySet()), track(1_900L), catalog)
        )
        // exactly 2 s still qualifies, with the outgoing region starting at 0
        val edge = CupertinoAutoMixBridge.planWithFallback(
            track(2_000L, genres = emptySet()), track(90_000L), catalog
        )!!
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, edge.source)
        assertEquals(0L, edge.plan.outgoingStartMs)
        assertEquals(0L, edge.plan.incomingStartMs)
        assertEquals(2_000L, edge.plan.durationMs)
    }

    @Test
    fun deadAirFallbackBecomesTheGaplessPlan() {
        // outgoing: loud until 117 s, then a 3 s quiet tail (50 fps window covers 88..120 s)
        val outgoing = trackWithLoudness(120_000L, 88_000L, genres = emptySet()) { seconds ->
            if (seconds < 117.0) -20f else -60f
        }
        // incoming: 1.5 s of quiet head, then loud (window covers 0..32 s)
        val incoming = trackWithLoudness(90_000L, 0L) { seconds ->
            if (seconds < 1.5) -60f else -20f
        }

        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!

        assertTrue(decision.fallback)
        assertEquals(CupertinoAutoMixSource.FallbackDeadAir, decision.source)
        assertEquals(0, decision.styleId)
        assertEquals("Gapless", decision.styleName)
        // TahoeLowerPolicyScore: base 2.0 + 0.001 * (leadEnd - followEnd) = 2 + 0.001 * (120 - 4.52)
        assertEquals(2.11548, decision.score, 1e-12)
        assertNull(decision.family)
        assertEquals(1.0, decision.relationship, 1e-12)
        val plan = decision.plan
        // FallbackStyle.deadAirRegions: last sample > -30 dB at 116.98 s and first sample >= -50 dB
        // at 1.5 s; both remaining spans allow 3.02 s -> outgoing [116.98, 120], incoming [1.5, 4.52]
        assertEquals(116_980L, plan.outgoingStartMs)
        assertEquals(1_500L, plan.incomingStartMs)
        assertEquals(3_020L, plan.durationMs)
        assertEquals(0, plan.styleId)
        assertEquals("Gapless", plan.styleName)
        assertNull(plan.outgoingRateLane)
        assertNull(plan.incomingRateLane)
        assertNull(plan.styleFilters)
        assertNull(plan.styleEffects)

        val gains = plan.styleGains!!
        assertTrue(gains.usesOutgoing)
        assertTrue(gains.usesIncoming)
        assertEquals(3.02, gains.points.last().timeSec, 1e-12)
        // Target TahoeTransitionPlans.deadAir converts the gapless outgoing ramp to the shared
        // linear GainRamp: outgoing 1 -> 0 over the last 0.3 s (relative 2.72..3.02), incoming
        // 1 -> 1 (constant) over its first 0.3 s.
        assertEquals(1.0, gainAt(gains, 0.0).first, 1e-12)
        assertEquals(1.0, gainAt(gains, 0.0).second, 1e-12)
        assertEquals(1.0, gainAt(gains, 2.72).first, 1e-12)
        assertEquals(0.6, gainAt(gains, 2.84).first, 1e-12)
        assertEquals(0.0, gainAt(gains, 3.02).first, 1e-12)
        assertTrue(gains.points.all { it.incomingGain == 1.0 })
        // controller sampling: the incoming stays at unity over the whole dead-air window while
        // the outgoing is still at 1 until the 0.3 s fade-out
        val (outgoingMid, incomingMid) = autoMixStyleGainsAt(0.5f, 0f, 0f, gains)
        assertEquals(1f, outgoingMid, 1e-5f)
        assertEquals(1f, incomingMid, 1e-5f)
        val (outgoingEnd, incomingEnd) = autoMixStyleGainsAt(1f, 0f, 0f, gains)
        assertEquals(0f, outgoingEnd, 1e-5f)
        assertEquals(1f, incomingEnd, 1e-5f)
    }

    @Test
    fun shortDeadAirStillSelectsGaplessLikeTheTarget() {
        // Both tracks are loud to the end / from the start: deadAirRegions finds the 20 ms sample
        // gap at the outgoing tail. Target DeadAir has no minimum region length and precedes
        // Fallback in OUTER_ORDER, so the gapless candidate is selected over the 2 s cross-fade.
        val outgoing = trackWithLoudness(120_000L, 88_000L, genres = emptySet()) { -20f }
        val incoming = trackWithLoudness(90_000L, 0L) { -20f }

        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!

        assertEquals(CupertinoAutoMixSource.FallbackDeadAir, decision.source)
        assertEquals(0, decision.styleId)
        assertEquals(119_980L, decision.plan.outgoingStartMs)
        assertEquals(0L, decision.plan.incomingStartMs)
        assertEquals(20L, decision.plan.durationMs)
        assertEquals(1.0f, decision.plan.outgoingEndRate, 1e-6f)
        // gapless fade-out clamped to the 20 ms region, incoming unity
        val gains = decision.plan.styleGains!!
        assertEquals(0.02, gains.points.last().timeSec, 1e-12)
        assertTrue(gains.points.all { it.incomingGain == 1.0 })
        assertEquals(1.0, gainAt(gains, 0.0).first, 1e-12)
        assertEquals(0.0, gainAt(gains, 0.02).first, 1e-12)
    }

    @Test
    fun deadAirNeedsBothLoudnessCurves() {
        // outgoing has a quiet tail, but the incoming analysis carries no loudness curve: dead air
        // is a pair property (native prerequisite leadLoudness && followLoudness), so the pair
        // keeps the 2 s cross-fade.
        val outgoing = trackWithLoudness(120_000L, 88_000L, genres = emptySet()) { seconds ->
            if (seconds < 117.0) -20f else -60f
        }
        val incoming = track(90_000L)

        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!

        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, decision.source)
        assertEquals(118_000L, decision.plan.outgoingStartMs)
        assertEquals(0L, decision.plan.incomingStartMs)
        assertEquals(2_000L, decision.plan.durationMs)
    }

    @Test
    fun deadAirAtOrAboveTheFadeWindowRunsAtItsRealLength() {
        // outgoing quiet tail from 119.5 s -> last audible sample at 119.48 s: 0.52 s dead air.
        // That is above the 0.3 s gapless fade-out window, so the gapless plan keeps its real
        // 0.52 s duration (the controller's plan floor is 0.3 s; no 2 s stretch).
        val outgoing = trackWithLoudness(120_000L, 88_000L, genres = emptySet()) { seconds ->
            if (seconds < 119.5) -20f else -60f
        }
        val incoming = trackWithLoudness(90_000L, 0L) { -20f }

        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!

        assertEquals(CupertinoAutoMixSource.FallbackDeadAir, decision.source)
        assertEquals(0, decision.styleId)
        val plan = decision.plan
        assertEquals(119_480L, plan.outgoingStartMs)
        assertEquals(0L, plan.incomingStartMs)
        assertEquals(520L, plan.durationMs)

        val gains = plan.styleGains!!
        assertEquals(0.52, gains.points.last().timeSec, 1e-12)
        // target plan GainRamp is linear: outgoing holds 1 until 0.22 s, then fades linearly
        // over the last 0.3 s; incoming holds unity for the whole dead-air window
        assertEquals(1.0, gainAt(gains, 0.0).first, 1e-12)
        assertEquals(1.0, gainAt(gains, 0.2).first, 1e-12)
        assertEquals(0.4666666666666667, gainAt(gains, 0.38).first, 1e-9)
        assertEquals(0.0, gainAt(gains, 0.52).first, 1e-12)
        assertTrue(gains.points.all { it.incomingGain == 1.0 })
        val (outgoingMid, incomingMid) = autoMixStyleGainsAt(0.5f, 1f, 0f, gains)
        assertEquals(0.8666666666666667f, outgoingMid, 1e-3f)
        assertEquals(1f, incomingMid, 1e-5f)
    }

    @Test
    fun deadAirBelowTheFadeWindowIsStillDeadAir() {
        // outgoing quiet tail from 119.88 s -> last audible sample at 119.86 s: 0.14 s dead air.
        // Target DeadAir has no 0.3 s threshold; the gapless fade window clamps to the region
        // (am_apple_resolve_rate_ramp clamps each relative point into the region).
        val outgoing = trackWithLoudness(120_000L, 88_000L, genres = emptySet()) { seconds ->
            if (seconds < 119.88) -20f else -60f
        }
        val incoming = trackWithLoudness(90_000L, 0L) { -20f }

        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!

        assertEquals(CupertinoAutoMixSource.FallbackDeadAir, decision.source)
        assertEquals(0, decision.styleId)
        assertEquals(119_860L, decision.plan.outgoingStartMs)
        assertEquals(0L, decision.plan.incomingStartMs)
        assertEquals(140L, decision.plan.durationMs)
    }

    @Test
    fun fallbackRegionsUseTheObservedAssetDurationWhenKnown() {
        // Target fallbackCandidateDurations -> am_apple_fallback_duration: observed asset when
        // known, else catalog. Catalog 200 s / observed 180 s -> fallback outgoing [178,180].
        val outgoing = track(200_000L, genres = emptySet()).copy(observedAssetDurationMs = 180_000L)
        val incoming = track(90_000L).copy(observedAssetDurationMs = 90_000L)

        val decision = CupertinoAutoMixBridge.planWithFallback(
            outgoing, incoming, catalog, currentOutgoingPositionMs = 0L
        )!!

        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, decision.source)
        assertEquals(178_000L, decision.plan.outgoingStartMs)
        assertEquals(180_000L, decision.outgoingEndMs)
        assertEquals(0L, decision.plan.incomingStartMs)
        assertEquals(2_000L, decision.plan.durationMs)
        // 1.0 + 0.001 * (leadEnd - followEnd) on the actual fallback regions.
        assertEquals(1.178, decision.score, 1e-12)
    }

    @Test
    fun fallbackPlacementCanRejectALatePlan() {
        // Target candidateBounds -> outgoingAfter: region start/end must be >= the current
        // playhead. Fallback outgoing [118,120] is eligible at 118 s, rejected at 119 s.
        val outgoing = track(120_000L, genres = emptySet())
        val incoming = track(90_000L)

        assertNull(
            CupertinoAutoMixBridge.planWithFallback(
                outgoing, incoming, catalog, currentOutgoingPositionMs = 119_000L
            )
        )
        val edge = CupertinoAutoMixBridge.planWithFallback(
            outgoing, incoming, catalog, currentOutgoingPositionMs = 118_000L
        )!!
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, edge.source)
        // Smart declines (no loudness/sections); only the fallback tier is involved.
        val early = CupertinoAutoMixBridge.planWithFallback(
            outgoing, incoming, catalog, currentOutgoingPositionMs = 0L
        )!!
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, early.source)
    }

    @Test
    fun deadAirFallsBackToCrossfadeWhenTheDeadAirRegionIsBehindThePlayhead() {
        // Outgoing quiet tail from 117 s -> dead-air region [116.98,120]; fallback [118,120].
        // At 117.5 s the dead-air candidate is INELIGIBLE (start 116.98 < current) but the
        // fallback candidate [118,120] is still eligible, so target policy selects Fallback.
        val outgoing = trackWithLoudness(120_000L, 88_000L, genres = emptySet()) { seconds ->
            if (seconds < 117.0) -20f else -60f
        }
        val incoming = trackWithLoudness(90_000L, 0L) { seconds ->
            if (seconds < 1.5) -60f else -20f
        }

        val fallback = CupertinoAutoMixBridge.planWithFallback(
            outgoing, incoming, catalog, currentOutgoingPositionMs = 117_500L
        )!!
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, fallback.source)
        assertEquals(1, fallback.styleId)
        assertEquals(118_000L, fallback.plan.outgoingStartMs)
        assertEquals(2_000L, fallback.plan.durationMs)

        // Before the dead-air start both candidates are eligible and DeadAir wins outer order.
        val deadAir = CupertinoAutoMixBridge.planWithFallback(
            outgoing, incoming, catalog, currentOutgoingPositionMs = 116_000L
        )!!
        assertEquals(CupertinoAutoMixSource.FallbackDeadAir, deadAir.source)
        assertEquals(0, deadAir.styleId)
        assertEquals(116_980L, deadAir.plan.outgoingStartMs)
    }

    @Test
    fun deadAirFallsBackToCrossfadeWhenIncomingEndExceedsObservedIncomingAsset() {
        // Dead-air incoming end is 4.52 s; the observed incoming asset is 4.0 s -> the DeadAir
        // candidate is INELIGIBLE, while Fallback incoming end 2.0 s fits -> Fallback is selected.
        val outgoing = trackWithLoudness(120_000L, 88_000L, genres = emptySet()) { seconds ->
            if (seconds < 117.0) -20f else -60f
        }.copy(observedAssetDurationMs = 120_000L)
        val incoming = trackWithLoudness(90_000L, 0L) { seconds ->
            if (seconds < 1.5) -60f else -20f
        }.copy(observedAssetDurationMs = 4_000L)

        val decision = CupertinoAutoMixBridge.planWithFallback(
            outgoing, incoming, catalog, currentOutgoingPositionMs = 0L
        )!!
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, decision.source)
        assertEquals(1, decision.styleId)
        assertEquals(2_000L, decision.plan.durationMs)
    }

    @Test
    fun deadAirSurvivesWhenTheObservedFallbackDurationIsBelowTwoSeconds() {
        // Target publishes DeadAir and Fallback as separate providers. An observed outgoing asset
        // below the 2 s fallback minimum rejects the Fallback candidate (fallbackSeconds -> observed),
        // but DeadAir uses the catalog millis for deadAirRegions and stays selectable.
        val outgoing = trackWithLoudness(120_000L, 88_000L, genres = emptySet()) { seconds ->
            if (seconds < 117.0) -20f else -60f
        }.copy(observedAssetDurationMs = 1_500L)
        val incoming = trackWithLoudness(90_000L, 0L) { seconds ->
            if (seconds < 1.5) -60f else -20f
        }.copy(observedAssetDurationMs = 90_000L)

        val decision = CupertinoAutoMixBridge.planWithFallback(
            outgoing, incoming, catalog, currentOutgoingPositionMs = 0L
        )!!
        assertEquals(CupertinoAutoMixSource.FallbackDeadAir, decision.source)
        assertEquals(0, decision.styleId)
        assertEquals(116_980L, decision.plan.outgoingStartMs)
        assertEquals(1_500L, decision.plan.incomingStartMs)
        assertEquals(3_020L, decision.plan.durationMs)
    }

    @Test
    fun hipHopScheduleDrivesWallClockAndRateLanes() {
        // 120/120 bpm on the HipHop last-section grid: the winning 4-bar style yields two equal
        // 8 s lane spans. alignedBeatSchedule27's outExitRate is 1, so the wall-clock transition
        // duration is the 8 s outgoing span and both rate lanes run at 1x.
        val decision = CupertinoAutoMixBridge.plan(
            outgoing = track(120_000L, genres = setOf(15)),
            incoming = track(120_000L, genres = setOf(15)),
            catalog = catalog,
            core = PlannerCore.CORE27,
        )!!
        assertTrue("winner style " + decision.styleId, decision.styleId == 15 || decision.styleId == 18)
        assertEquals(8_000L, decision.plan.outgoingSpanMs)
        assertEquals(8_000L, decision.plan.durationMs)
        assertEquals(1.0f, decision.plan.outgoingEndRate, 1e-6f)
        assertEquals(1.0f, decision.plan.incomingStartRate, 1e-6f)
        val outgoingLane = decision.plan.outgoingRateLane!!
        val incomingLane = decision.plan.incomingRateLane!!
        val start = decision.plan.outgoingStartMs / 1000.0
        assertEquals(start, outgoingLane.steps.first().songStartSec, 1e-6)
        assertEquals(start + 8.0, outgoingLane.steps.last().songEndSec, 1e-6)
        assertTrue(outgoingLane.steps.all { kotlin.math.abs(it.rate - 1f) < 1e-6f })
        assertTrue(incomingLane.steps.all { kotlin.math.abs(it.rate - 1f) < 1e-6f })
    }

    @Test
    fun structureLoudnessFeedsTheOutgoingGate() {
        // The 32 s window says -20 dB (gate passes), the whole-song structure curve says -50 dB
        // (gate rejects every candidate). The whole-song curve wins: plan() declines and
        // planWithFallback hands the pair to the A1 fallback.
        val outgoing = trackWithLoudness(120_000L, 88_000L) { -20f }
        val quietStructure = AutoMixStructure(
            emptyList(), emptyList(), 120.0,
            loudness = loudnessCurve(120_000L) { -50f },
        )
        val incoming = track(90_000L)

        assertNotNull(CupertinoAutoMixBridge.plan(outgoing, incoming, catalog))
        assertNull(CupertinoAutoMixBridge.plan(outgoing.copy(structure = quietStructure), incoming, catalog))

        val decision = CupertinoAutoMixBridge.planWithFallback(
            outgoing.copy(structure = quietStructure), incoming, catalog
        )!!
        assertTrue(decision.fallback)
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, decision.source)
    }

    @Test
    fun structureLoudnessDrivesDeadAirWithoutBeatNetSignals() {
        // No BeatNet loudness windows at all (signals == null): the whole-song curves that rode on
        // the structure scan alone drive the dead-air regions, with the same result as the window
        // curves in deadAirFallbackBecomesTheGaplessPlan.
        val outgoing = track(120_000L, genres = emptySet()).copy(
            structure = AutoMixStructure(
                emptyList(), emptyList(), 120.0,
                loudness = loudnessCurve(120_000L) { seconds -> if (seconds < 117.0) -20f else -60f },
            ),
        )
        val incoming = track(90_000L).copy(
            structure = AutoMixStructure(
                emptyList(), emptyList(), 90.0,
                loudness = loudnessCurve(90_000L) { seconds -> if (seconds < 1.5) -60f else -20f },
            ),
        )

        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!

        assertEquals(CupertinoAutoMixSource.FallbackDeadAir, decision.source)
        assertEquals(116_980L, decision.plan.outgoingStartMs)
        assertEquals(1_500L, decision.plan.incomingStartMs)
        assertEquals(3_020L, decision.plan.durationMs)
    }

    @Test
    fun nonSubscriptionPairIsFallbackOnly() {
        // 27.2.1 transition-complexity downgrade: both items not subscription -> .fallback. Only
        // Apple catalog tracks carry Apple analysis and genres here, so a pair without them can
        // never enter the beat-matched families: plan() declines, planWithFallback takes A1.
        val outgoing = CupertinoTrack(quietAnalysis(), null, emptySet(), 120_000L, 88_000L)
        val incoming = CupertinoTrack(quietAnalysis(), null, emptySet(), 90_000L, 0L)

        assertNull(CupertinoAutoMixBridge.plan(outgoing, incoming, catalog))
        val decision = CupertinoAutoMixBridge.planWithFallback(outgoing, incoming, catalog)!!
        assertTrue(decision.fallback)
        assertEquals(CupertinoAutoMixSource.FallbackCrossfade, decision.source)
        assertEquals(118_000L, decision.plan.outgoingStartMs)
        assertEquals(2_000L, decision.plan.durationMs)
    }

    @Test
    fun inputSummaryReportsStructureAndVocalSources() {
        val plain = track(120_000L)
        assertTrue(
            "plain: " + CupertinoAutoMixBridge.inputSummary(plain, plain),
            CupertinoAutoMixBridge.inputSummary(plain, plain)
                .startsWith("struct=derived/derived vocals=none/none"),
        )
        val withVocals = track(
            120_000L,
            apple = appleGrid(120_000L).copy(
                vocalActivity = listOf(AppleVocalRegion(5_000L, 9_000L, "high")),
            ),
        )
        assertTrue(
            "vocals: " + CupertinoAutoMixBridge.inputSummary(withVocals, plain),
            CupertinoAutoMixBridge.inputSummary(withVocals, plain)
                .startsWith("struct=derived/derived vocals=apple/none"),
        )
        val structured = plain.copy(
            structure = AutoMixStructure(
                phrases = listOf(0.0, 8.0),
                sections = listOf(0.0, 16.0),
                durationSeconds = 120.0,
            ),
        )
        assertTrue(
            "model: " + CupertinoAutoMixBridge.inputSummary(structured, plain),
            CupertinoAutoMixBridge.inputSummary(structured, plain)
                .startsWith("struct=model/derived vocals=none/none instr=none/none"),
        )
    }

    @Test
    fun beatsPerBarComesFromTheAnalysisInsteadOfFour() {
        val beatMs = 500L
        val beats = (0 until 240).map { it * beatMs }
        val bars = (0 until 80).map { it * 3 * beatMs }
        val threeFour = AppleAudioAnalysis(
            bpm = 120.0,
            bpmBeginning = 120.0,
            bpmEnding = 120.0,
            beatsMs = beats.toLongArray(),
            barsMs = bars.toLongArray(),
            key = "D minor",
        )
        assertEquals(3, CupertinoAutoMixBridge.transitionInfo(track(120_000L, apple = threeFour)).beatsPerBar)
        assertEquals(4, CupertinoAutoMixBridge.transitionInfo(track(120_000L)).beatsPerBar)
    }

    @Test
    fun modelSectionsSnapToTheFourBarPhraseGrid() {
        // 120 s at 120 bpm -> bars every 2 s. A raw section at 25.5 s is nearest downbeat 26 s
        // (bar 13, off the 4-bar phrase grid); the native snap moves it to the phrase-grid bar 12
        // (24 s), where the old +/-1 s rule kept bar 13.
        val structure = AutoMixStructure(
            phrases = listOf(0.0, 20.0),
            sections = listOf(0.0, 25.5, 48.0),
            durationSeconds = 120.0,
        )
        val info = CupertinoAutoMixBridge.transitionInfo(track(120_000L).copy(structure = structure))
        assertTrue(info.downbeats[0].sectionBoundary)
        assertTrue(info.downbeats[12].sectionBoundary)
        assertFalse(info.downbeats[13].sectionBoundary)
        assertTrue(info.downbeats[24].sectionBoundary)
        assertEquals(3, info.downbeats.count { it.sectionBoundary })
    }

    @Test
    fun decisionCarriesTheEffectiveWindowEnds() {
        val decision = CupertinoAutoMixBridge.plan(track(120_000L), track(95_000L), catalog)!!
        assertEquals(decision.plan.outgoingStartMs + decision.plan.durationMs, decision.outgoingEndMs)
        assertTrue(decision.incomingEndMs > decision.plan.incomingStartMs)
    }
}
