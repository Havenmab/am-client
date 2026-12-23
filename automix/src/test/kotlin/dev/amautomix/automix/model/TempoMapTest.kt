package dev.amautomix.automix.model

import dev.amautomix.automix.model.Downbeat
import dev.amautomix.automix.model.TempoMap
import dev.amautomix.automix.model.TempoSegment
import dev.amautomix.automix.model.TransitionInfo
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TempoMapTest {
    private val variable = TransitionInfo(
        downbeats = listOf(
            Downbeat(0.0, 0),
            Downbeat(2.0, 1),
            Downbeat(4.0, 2),
            Downbeat(5.5, 3),
            Downbeat(7.0, 4),
        ),
        averageTempo = 130.0,
        beatsPerBar = 4,
        tempoSegments = listOf(TempoSegment(0.0, 7.0, 130.0)),
    )

    @Test
    fun candidateMeanBpmAveragesOnlyFullyContainedBarSpans() {
        // Bar spans: 0..2 = 120, 2..4 = 120, 4..5.5 = 160, 5.5..7 = 114.285...
        assertEquals((120.0 + 120.0 + 160.0) / 3.0, TempoMap.candidateMeanBpm(variable, 0.0, 5.5), 1e-9)
        assertEquals((120.0 + 160.0) / 2.0, TempoMap.candidateMeanBpm(variable, 2.0, 5.5), 1e-9)
        assertEquals(160.0, TempoMap.candidateMeanBpm(variable, 4.0, 5.5), 1e-9)
        // No complete span inside the candidate: target falls back to the first BPM, not the
        // overlapping bar's 120 value or the song average 130.
        assertEquals(120.0, TempoMap.candidateMeanBpm(variable, 0.5, 1.5), 1e-9)
    }

    @Test
    fun stableRangeBpmWinsWhenTheTempoMapIsPublished() {
        // The bridge publishes beatStabilityMap 1:1 with tempoSegments; target candidateTempos
        // resolves the stable range containing the candidate anchor, not the local bar span.
        val tabulated = variable.copy(
            beatStabilityMap = listOf(StableRange(0.0, 7.0)),
            tempoSegments = listOf(TempoSegment(0.0, 7.0, 130.0)),
        )
        assertEquals(130.0, TempoMap.candidateBpm(tabulated, 4.5), 1e-9)
        assertEquals(130.0, TempoMap.firstBpm(tabulated), 1e-9)
        // Candidate mean still averages the fully-contained bar spans.
        assertEquals((120.0 + 160.0) / 2.0, TempoMap.candidateMeanBpm(tabulated, 2.0, 5.5), 1e-9)
    }

    @Test
    fun candidateBpmUsesTheBarSpanAtTheCandidateStart() {
        assertEquals(120.0, TempoMap.candidateBpm(variable, 0.0), 1e-9)
        assertEquals(120.0, TempoMap.candidateBpm(variable, 2.5), 1e-9)
        assertEquals(160.0, TempoMap.candidateBpm(variable, 4.5), 1e-9)
        assertEquals(120.0, TempoMap.firstBpm(variable), 1e-9)
    }
}
