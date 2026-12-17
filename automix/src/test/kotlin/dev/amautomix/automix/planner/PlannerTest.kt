package dev.amautomix.automix.planner

import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.model.Beat
import dev.amautomix.automix.model.Downbeat
import dev.amautomix.automix.model.Phrase
import dev.amautomix.automix.model.Section
import dev.amautomix.automix.model.StableRange
import dev.amautomix.automix.model.TempoSegment
import dev.amautomix.automix.model.TransitionInfo
import dev.amautomix.automix.model.VocalActivityRegion
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlannerTest {
    private val tolerance = 1e-9

    private fun makeSong(durationSeconds: Double = 120.0, bpm: Double = 120.0): TransitionInfo {
        val barSeconds = 60.0 / bpm * 4.0
        val barCount = (durationSeconds / barSeconds).toInt()
        // Eight-bar sections: the native incoming grids need a section boundary in the first
        // ten bars (last-section families) and one at or after bar 16 (Dance/Filtered).
        val downbeats = (0..barCount).map { index ->
            Downbeat(
                time = index * barSeconds,
                barIndex = index,
                sectionBoundary = index % 8 == 0
            )
        }
        val sections = (0..barCount step 8).map { index ->
            Section(index * barSeconds, minOf((index + 8) * barSeconds, durationSeconds), index / 8)
        }
        return TransitionInfo(
            beats = (0 until (durationSeconds / (barSeconds / 4)).toInt()).map { index ->
                Beat(time = index * (barSeconds / 4), index = index)
            },
            downbeats = downbeats,
            phrases = listOf(Phrase(0.0, durationSeconds, 0)),
            sections = sections,
            averageTempo = bpm,
            beatsPerBar = 4,
            expectedStereoDuration = durationSeconds,
            tempoSegments = listOf(TempoSegment(0.0, durationSeconds, bpm))
        )
    }

    private fun danceInput(tonalityTag: Int = 1): PlannerInput = PlannerInput(
        outgoing = makeSong(),
        incoming = makeSong(),
        outgoingGenres = setOf(17),
        incomingGenres = setOf(17),
        tonalityTag = tonalityTag
    )

    @Test
    fun danceFamilyProducesADanceStyle() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val winners = planner.evaluate(danceInput())
        val danceWinners = winners.filter { it.family == StrategyFamily.BEAT_MATCHED_DANCE }
        assertTrue(danceWinners.any { it.styleId == 17 || it.styleId == 19 })
        assertTrue(danceWinners.all { it.score > 0.0 })

        val plan = planner.plan(danceInput())
        assertNotNull(plan)
        assertTrue(plan!!.styleId in setOf(8, 9, 12, 17, 19))
    }

    @Test
    fun presentationBoundsRestrictOutgoingStart() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val plan = planner.plan(danceInput())!!
        // native minimumOutgoingStart = D - preferred = 120 - 45
        assertTrue(plan.outgoing.startSec >= 75.0 - tolerance)
        assertTrue(plan.outgoing.endSec <= 120.0 + tolerance)
        assertTrue(plan.incoming.endSec <= 120.0 + tolerance)
    }

    @Test
    fun tonalityZeroEliminatesStylesNineAndSeventeen() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val winners = planner.evaluate(danceInput(tonalityTag = 0))
        assertTrue(winners.none { it.styleId == 17 })
        assertTrue(winners.any { it.family == StrategyFamily.BEAT_MATCHED_DANCE && it.styleId == 19 })
        assertTrue(planner.plan(danceInput(tonalityTag = 0))!!.styleId != 17)
    }

    @Test
    fun emptyGenresProduceNoPlan() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val input = danceInput().copy(outgoingGenres = emptySet(), incomingGenres = emptySet())
        assertNull(planner.plan(input))
        assertTrue(planner.evaluate(input).isEmpty())
    }

    @Test
    fun hipHopFamilyUsesLastSectionGrid() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val input = PlannerInput(
            outgoing = makeSong(),
            incoming = makeSong(),
            outgoingGenres = setOf(15),
            incomingGenres = setOf(15),
            tonalityTag = 1
        )
        val winners = planner.evaluate(input)
        assertTrue(winners.any { it.family == StrategyFamily.BEAT_MATCHED_HIPHOP })
        val candidates = planner.generateCandidates(input.outgoing, StrategyFamily.BEAT_MATCHED_HIPHOP, 4)
        assertTrue(candidates.isNotEmpty())
        // last section boundary is bar 56 of 60 (eight-bar sections)
        assertEquals(56, planner.anchorIndex(input.outgoing.downbeatList, input.outgoing, StrategyFamily.BEAT_MATCHED_HIPHOP))
        // outgoingCandidatesLastSection: four-bar phase from 0.4 * 120 = 48 s, 16-bar windows
        assertEquals(8, candidates.first().firstIndex)
        assertEquals(24, candidates.first().lastIndex)
    }

    @Test
    fun popFamilyWinsWhenBothSongsArePop() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val input = PlannerInput(
            outgoing = makeSong(),
            incoming = makeSong(),
            outgoingGenres = setOf(14),
            incomingGenres = setOf(14),
            tonalityTag = 1
        )
        val families = planner.evaluate(input).map { it.family }.toSet()
        assertTrue(families.contains(StrategyFamily.BEAT_MATCHED_POP))
        assertFalse(families.contains(StrategyFamily.BEAT_MATCHED_FILTERED_CROSSFADE))
    }

    @Test
    fun injectedGatesCanRejectEverything() {
        val rejectingTempo = AutoMixPlanner(
            catalog = StyleCatalog.EMPTY,
            tempoCompatibility = TempoCompatibility { _, _, _, _ -> false }
        )
        assertNull(rejectingTempo.plan(danceInput()))

        val rejectingStability = AutoMixPlanner(
            catalog = StyleCatalog.EMPTY,
            stability = StabilityFilter { _, _, _ -> false }
        )
        assertNull(rejectingStability.plan(danceInput()))
    }

    @Test
    fun injectedLoudnessChangesStyleSeventeenScore() {
        val provider = object : LoudnessProvider {
            override fun trailingLoudnessRatio(
                incoming: TransitionInfo,
                startSec: Double,
                endSec: Double,
                leadingVocals: Boolean
            ): Double = 0.5
        }
        val planner = AutoMixPlanner(StyleCatalog.EMPTY, loudness = provider)
        val winner = planner.evaluate(danceInput()).first { it.styleId == 17 }
        val expected = 75.0 * 0.5 + 0.001 * winner.endpointDifference
        assertEquals(expected, winner.score, tolerance)
    }

    @Test
    fun selectionIsDeterministic() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val first = planner.plan(danceInput())!!
        val second = planner.plan(danceInput())!!
        assertEquals(first.styleId, second.styleId)
        assertEquals(first.score, second.score, tolerance)
        assertEquals(first.outgoing, second.outgoing)
        assertEquals(first.incoming, second.incoming)
        assertEquals(first.relationship, second.relationship, tolerance)
    }

    @Test
    fun noDownbeatsMeansNoPlan() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val emptySong = TransitionInfo(expectedStereoDuration = 100.0, averageTempo = 120.0)
        val input = PlannerInput(
            outgoing = emptySong,
            incoming = emptySong,
            outgoingGenres = setOf(17),
            incomingGenres = setOf(17),
            tonalityTag = 1
        )
        assertNull(planner.plan(input))
    }

    @Test
    fun nativeCandidateGridsFollowTheCReference() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val song = makeSong() // 120 s at 120 bpm: 60 bars of 2 s, sections every 8 bars

        // am_apple_outgoing_end_downbeats: same four-bar phase as the first phrase, at or after
        // minimumOutgoingStart = D - preferred = 75 s; windows start 16 bars before the end.
        val outgoing = planner.generateCandidates(song, StrategyFamily.BEAT_MATCHED_DANCE, 16)
        assertTrue(outgoing.isNotEmpty())
        assertTrue(outgoing.all { it.endSec >= 75.0 - tolerance })
        assertTrue(outgoing.all { it.lastIndex % 4 == 0 })
        assertTrue(outgoing.all { it.lastIndex - it.firstIndex == 16 })

        // am_apple_incoming_end_downbeats: section boundaries <= maximumIncomingEnd 45 s; the very
        // first section (bar 0) is dropped because it sits before bar 16, the later ones stay.
        val incoming = planner.generateCandidates(song, StrategyFamily.BEAT_MATCHED_DANCE, 16, incoming = true)
        assertEquals(listOf(8, 16), incoming.map { it.lastIndex })
        assertEquals(0, incoming.first().firstIndex)
        assertEquals(16, incoming.last().lastIndex - incoming.last().firstIndex)

        // last-section families: four-bar phase of the last section (bar 56) from 0.4 * 120 = 48 s,
        // and an incoming section boundary inside bars 1..10 (bar 8) with a 16-bar lookback.
        val hipHopOutgoing = planner.generateCandidates(song, StrategyFamily.BEAT_MATCHED_HIPHOP, 4)
        assertTrue(hipHopOutgoing.isNotEmpty())
        assertTrue(hipHopOutgoing.all { it.lastIndex % 4 == 0 && it.endSec >= 48.0 - tolerance })
        val popIncoming = planner.generateCandidates(song, StrategyFamily.BEAT_MATCHED_POP, 4, incoming = true)
        assertEquals(listOf(8), popIncoming.map { it.lastIndex })
        assertEquals(0, popIncoming.first().firstIndex)
    }

    @Test
    fun missingSectionStructureFallsBackToTheOldGrid() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val sections = makeSong().downbeatList.map { it.copy(sectionBoundary = false) }.let { list ->
            // no section boundaries at all: the native incoming grid has no end to work with
            list
        }
        val song = makeSong().copy(downbeats = sections)
        assertTrue(planner.nativeCandidates(song, StrategyFamily.BEAT_MATCHED_DANCE, true, 120.0).isEmpty())
        // the old anchor grid still produces candidates so the pair can plan
        val fallback = planner.generateCandidates(song, StrategyFamily.BEAT_MATCHED_DANCE, 16, incoming = true)
        assertTrue(fallback.isNotEmpty())
        assertTrue(fallback.any { it.lastIndex - it.firstIndex == 16 })
    }

    @Test
    fun prepareTrimsOutgoingToTheRecipeAndIncomingToTheRelationshipSpan() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val song = makeSong()
        val downbeats = song.downbeatList
        val outgoing = Candidate(24, 40, downbeats[24].time, downbeats[40].time) // 16 bars
        val trimmed = planner.trimOutgoing(outgoing, recipeBars = 8, info = song)!!
        assertEquals(32, trimmed.firstIndex)
        assertEquals(40, trimmed.lastIndex)

        val incoming = Candidate(0, 16, downbeats[0].time, downbeats[16].time)
        // relationship 1 (same): the incoming keeps the outgoing's bar span
        val same = planner.trimIncoming(trimmed, incoming, 1, song)!!
        assertEquals(8, same.firstIndex)
        assertEquals(16, same.lastIndex)
        // relationship index 0 (half): requested span doubles, clamped by the 16-bar window
        val half = planner.trimIncoming(trimmed, incoming, 0, song)!!
        assertEquals(0, half.firstIndex)
        // relationship index 2 (double): requested span halves -> the last 4 bars only
        val doubled = planner.trimIncoming(trimmed, incoming, 2, song)!!
        assertEquals(12, doubled.firstIndex)
        assertEquals(16, doubled.lastIndex)
    }

    @Test
    fun styleShiftsAndStyleTwelveSpanMoveTheRecipeBars() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val song = makeSong()
        val downbeats = song.downbeatList
        val candidate = Candidate(20, 24, downbeats[20].time, downbeats[24].time)
        // TahoePlanner27.shiftBars: styles 15/16/20 shift by +1/+1/+2 bars
        val shifted = planner.shiftBars(candidate, 2, song)!!
        assertEquals(22, shifted.firstIndex)
        assertEquals(26, shifted.lastIndex)
        // TahoePlanner27.styleTwelveIncoming: span = outgoing bars, shift 4 (same tempo)
        val outgoing = Candidate(20, 36, downbeats[20].time, downbeats[36].time) // 16 bars
        val incoming = Candidate(0, 16, downbeats[0].time, downbeats[16].time)
        val twelve = planner.styleTwelveIncoming(outgoing, incoming, 1, song)!!
        assertEquals(4, twelve.firstIndex)
        assertEquals(20, twelve.lastIndex)
    }

    @Test
    fun outgoingLoudnessGateCanRejectCandidates() {
        val rejecting = object : LoudnessProvider {
            override fun trailingLoudnessRatio(
                incoming: TransitionInfo, startSec: Double, endSec: Double, leadingVocals: Boolean
            ): Double? = null

            override fun outgoingLoudnessPasses(
                info: TransitionInfo, startSec: Double, endSec: Double
            ): Boolean = false
        }
        val planner = AutoMixPlanner(StyleCatalog.EMPTY, loudness = rejecting)
        assertTrue(planner.evaluate(danceInput()).isEmpty())
        assertNull(planner.plan(danceInput()))

        // only windows starting at or after 80 s pass: the survivors all start there
        val seeing = object : LoudnessProvider {
            override fun trailingLoudnessRatio(
                incoming: TransitionInfo, startSec: Double, endSec: Double, leadingVocals: Boolean
            ): Double? = null

            override fun outgoingLoudnessPasses(
                info: TransitionInfo, startSec: Double, endSec: Double
            ): Boolean = startSec >= 80.0 - 1e-9
        }
        val gated = AutoMixPlanner(StyleCatalog.EMPTY, loudness = seeing).evaluate(danceInput())
        assertTrue(gated.isNotEmpty())
        assertTrue(gated.all { it.outgoing.startSec >= 80.0 - 1e-9 })
    }

    @Test
    fun scaledIncomingSnapsTheStartToTheRelationshipBoundary() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val song = makeSong()
        val downbeats = song.downbeatList
        val incoming = Candidate(8, 24, downbeats[8].time, downbeats[24].time) // 16 bars, 16..48 s
        // same tempo: the scaled candidate is the prepared one
        assertEquals(incoming, planner.scaledIncoming(incoming, 1, song))
        // half: start bar = endBar - min(2 * bars, endBar) -> bar 0 here
        val half = planner.scaledIncoming(incoming, 0, song)!!
        assertEquals(0, half.firstIndex)
        assertEquals(24, half.lastIndex)
        assertEquals(downbeats[0].time, half.startSec, tolerance)
        // double: start beat = endBeat - span / 2 -> beat at 32 s -> bar 16
        val doubled = planner.scaledIncoming(incoming, 2, song)!!
        assertEquals(16, doubled.firstIndex)
        assertEquals(24, doubled.lastIndex)
        assertEquals(downbeats[16].time, doubled.startSec, tolerance)
    }

    @Test
    fun stabilityMapKeepsStableWindowsAndDropsUnstableOnes() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        val stable = makeSong().copy(beatStabilityMap = listOf(StableRange(0.0, 120.0)))
        val kept = planner.generateCandidates(stable, StrategyFamily.BEAT_MATCHED_DANCE, 16)
        assertTrue(kept.isNotEmpty())
        assertEquals(planner.generateCandidates(makeSong(), StrategyFamily.BEAT_MATCHED_DANCE, 16), kept)

        // a hole in the beat grid (missing beats around 60..110 s) breaks the 0.031 s interval
        // tolerance inside every outgoing window, so the native grid drops all of them
        val holes = setOf(60.0, 70.0, 80.0, 90.0, 100.0, 110.0)
        val holey = stable.copy(beats = stable.beats.filter { beat -> holes.none { kotlin.math.abs(beat.time - it) < 1e-9 } })
        assertTrue(planner.nativeCandidates(holey, StrategyFamily.BEAT_MATCHED_DANCE, false, 120.0).isEmpty())

        // a stability map that does not cover the candidate end bars drops them as well
        val narrow = makeSong().copy(beatStabilityMap = listOf(StableRange(0.0, 10.0)))
        assertTrue(planner.nativeCandidates(narrow, StrategyFamily.BEAT_MATCHED_DANCE, false, 120.0).isEmpty())
    }

    @Test
    fun styleNineVocalCrossingZeroesTheScore() {
        val planner = AutoMixPlanner(StyleCatalog.EMPTY)
        // no vocal map: the crossing factor stays at 1.0 (style 9 keeps its score)
        assertTrue(planner.evaluate(danceInput()).any { it.styleId == 9 })
        // significant vocals on both sides across every beat -> crossing -> style 9 scores 0
        val regions = listOf(VocalActivityRegion(0.0, 120.0, 3))
        val input = danceInput().copy(leadVocals = regions, followVocals = regions)
        assertTrue(planner.evaluate(input).none { it.styleId == 9 })
    }

    @Test
    fun leadingVocalsAreEvaluatedAtTheIncomingCandidateStart() {
        val seen = ArrayList<Pair<Double, Boolean>>()
        val recorder = object : LoudnessProvider {
            override fun trailingLoudnessRatio(
                incoming: TransitionInfo,
                startSec: Double,
                endSec: Double,
                leadingVocals: Boolean
            ): Double? {
                seen.add(startSec to leadingVocals)
                return 1.0
            }
        }
        val planner = AutoMixPlanner(StyleCatalog.EMPTY, loudness = recorder)
        // one significant vocal interval only at the song start: candidates starting within the
        // first four beats cannot have a leading vocal, later ones do
        val input = danceInput().copy(followVocals = listOf(VocalActivityRegion(0.0, 1.0, 3)))
        assertTrue(planner.evaluate(input).isNotEmpty())
        assertTrue(seen.any { it.first > 5.0 && it.second })
        assertTrue(seen.any { it.first < 1e-9 })
        assertTrue(seen.filter { it.first < 1e-9 }.all { !it.second })

        // without a vocal map the pair-level flag is used unchanged
        seen.clear()
        AutoMixPlanner(StyleCatalog.EMPTY, loudness = recorder)
            .evaluate(danceInput().copy(leadingVocals = true))
        assertTrue(seen.isNotEmpty() && seen.all { it.second })
    }
}
