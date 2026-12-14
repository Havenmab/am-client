package dev.amautomix.automix.planner

import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.model.Downbeat
import dev.amautomix.automix.model.Phrase
import dev.amautomix.automix.model.Section
import dev.amautomix.automix.model.TempoSegment
import dev.amautomix.automix.model.TransitionInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PlannerTest {
    private val tolerance = 1e-9

    private fun makeSong(durationSeconds: Double = 100.0, bpm: Double = 120.0): TransitionInfo {
        val barSeconds = 60.0 / bpm * 4.0
        val barCount = (durationSeconds / barSeconds).toInt()
        val downbeats = (0..barCount).map { index ->
            Downbeat(
                time = index * barSeconds,
                barIndex = index,
                sectionBoundary = index == 0 || index == barCount / 2
            )
        }
        val sections = listOf(
            Section(0.0, durationSeconds / 2.0, 0),
            Section(durationSeconds / 2.0, durationSeconds, 1)
        )
        return TransitionInfo(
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
        assertTrue(plan.outgoing.startSec >= 35.0 - tolerance)
        assertTrue(plan.outgoing.endSec <= 100.0 + tolerance)
        assertTrue(plan.incoming.endSec <= 100.0 + tolerance)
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
        assertEquals(25, planner.anchorIndex(input.outgoing.downbeatList, input.outgoing, StrategyFamily.BEAT_MATCHED_HIPHOP))
        assertEquals(22, candidates.first().firstIndex)
        assertEquals(26, candidates.first().lastIndex)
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
}
