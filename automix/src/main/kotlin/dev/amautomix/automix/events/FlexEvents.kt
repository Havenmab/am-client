package dev.amautomix.automix.events

import dev.amautomix.automix.model.Downbeat
import dev.amautomix.automix.model.TempoSegment
import dev.amautomix.automix.model.TransitionInfo

/**
 * Target TahoeFlexEvent view of a TransitionInfo.
 *
 * The target host supplies one `videoEvents` stream with scale 0 beats, scale 1 bars, scale 2
 * segment markers and scale 3 section markers. Our Apple web analysis exposes separate beat and
 * bar arrays and our structure model exposes sections, so the event list is reconstructed by
 * merging unique times: a time with a downbeat becomes scale 1 (or 3 when sectionBoundary),
 * otherwise a scale 0 beat. At a shared beat/downbeat time only the downbeat event is kept.
 *
 * eventOrdinal is the index in the full event stream; nonShortOrdinal is the index among
 * scale != 0 events. barIndex is the order of the non-short event, matching the target
 * candidate grid's bar ordinal. This mapping is annotated wherever it is an approximation of
 * the host's private videoEvents data.
 */
data class FlexEvent(
    val time: Double,
    val scale: Int,
    val eventOrdinal: Int,
    val nonShortOrdinal: Int,
)

data class FlexDownbeat(
    val eventOrdinal: Int,
    val nonShortOrdinal: Int,
    val time: Double,
    val barIndex: Int,
    val sectionBoundary: Boolean,
)

data class FlexBeatPoint(val ordinal: Int, val seconds: Double)

data class FlexStableRange(
    val firstEventOrdinal: Int,
    val firstNonShortOrdinal: Int,
    val start: Double,
    val lastNonShortOrdinal: Int,
)

data class FlexTempoSegment(
    val firstBeat: Int,
    val endBeatExclusive: Int,
    val bpm: Double,
)

data class FlexSequence(
    val events: List<FlexEvent>,
    val downbeats: List<FlexDownbeat>,
    val beatPoints: List<FlexBeatPoint>,
    val stableRanges: List<FlexStableRange>,
    val tempoSegments: List<FlexTempoSegment>,
    /** Target firstPhraseDownbeat.barIndex/nonShortOrdinal, or -1 when no phrase anchor exists. */
    val firstPhraseDownbeatNonShort: Int,
    val firstPhraseEventOrdinal: Int,
)

private const val EPS = 1e-9

fun TransitionInfo.toFlexSequence(): FlexSequence {
    val events = ArrayList<FlexEvent>()
    val downbeats = ArrayList<FlexDownbeat>()
    val beatPoints = ArrayList<FlexBeatPoint>()
    var nonShort = -1
    if (flexEvents.isNotEmpty()) {
        // Real Apple flexml-analysis videoEvents: keep the decoded score order and map every
        // marker directly. scale 0 is a beat; scale >= 1 is non-short (bar/segment/section).
        for ((eventOrdinal, marker) in flexEvents.sortedBy { it.time }.withIndex()) {
            val scale = marker.scale.coerceIn(0, 3)
            if (scale != 0) {
                nonShort++
                events.add(FlexEvent(marker.time, scale, eventOrdinal, nonShort))
                downbeats.add(
                    FlexDownbeat(
                        eventOrdinal = eventOrdinal,
                        nonShortOrdinal = nonShort,
                        time = marker.time,
                        barIndex = nonShort,
                        sectionBoundary = scale == 3,
                    )
                )
            } else {
                events.add(FlexEvent(marker.time, 0, eventOrdinal, -1))
            }
            beatPoints.add(FlexBeatPoint(eventOrdinal, marker.time))
        }
    } else {
        // Reconstruction for callers without the flexml payload: merge unique beat/bar times.
        val bars = downbeatList.sortedBy { it.time }
        val barTimes = LinkedHashMap<Long, Downbeat>()
        for (bar in bars) {
            val key = (bar.time * 1_000_000.0).toLong()
            barTimes.putIfAbsent(key, bar)
        }
        val times = sortedSetOf<Long>()
        for (bar in bars) times.add((bar.time * 1_000_000.0).toLong())
        for (beat in beats) {
            val key = (beat.time * 1_000_000.0).toLong()
            if (!barTimes.containsKey(key)) times.add(key)
        }
        for ((eventOrdinal, key) in times.withIndex()) {
            val time = key / 1_000_000.0
            val bar = barTimes[key]
            if (bar != null) {
                nonShort++
                val scale = if (bar.sectionBoundary) 3 else 1
                events.add(FlexEvent(time, scale, eventOrdinal, nonShort))
                downbeats.add(
                    FlexDownbeat(
                        eventOrdinal = eventOrdinal,
                        nonShortOrdinal = nonShort,
                        time = time,
                        barIndex = nonShort,
                        sectionBoundary = bar.sectionBoundary,
                    )
                )
            } else {
                events.add(FlexEvent(time, 0, eventOrdinal, -1))
            }
            beatPoints.add(FlexBeatPoint(eventOrdinal, time))
        }
    }

    val firstPhrase = firstPhraseDownbeat(downbeats)
    val segments = tempoSegments.map { seg ->
        val firstOrdinal = eventOrdinalAtOrAfter(events, seg.startTime)
        val endOrdinal = eventOrdinalAtOrAfter(events, seg.endTime)
        FlexTempoSegment(firstOrdinal, endOrdinal, seg.bpm)
    }
    val stable = segments.mapNotNull { seg ->
        val first = seg.firstBeat
        val end = seg.endBeatExclusive
        if (first < 0 || end <= first || end >= events.size) return@mapNotNull null
        val firstNon = events[first].nonShortOrdinal
        val endNon = events[end].nonShortOrdinal
        if (firstNon < 0 || endNon < 0) return@mapNotNull null
        FlexStableRange(first, firstNon, events[first].time, endNon)
    }
    return FlexSequence(
        events = events,
        downbeats = downbeats,
        beatPoints = beatPoints,
        stableRanges = stable,
        tempoSegments = segments,
        firstPhraseDownbeatNonShort = firstPhrase?.nonShortOrdinal ?: -1,
        firstPhraseEventOrdinal = firstPhrase?.eventOrdinal ?: -1,
    )
}

private fun eventOrdinalAtOrAfter(events: List<FlexEvent>, time: Double): Int {
    val found = events.indexOfFirst { it.time >= time - EPS }
    return if (found >= 0) found else events.size
}

/** Target TahoeFlexEvent.firstPhraseDownbeat, over the reconstructed downbeats. */
fun firstPhraseDownbeat(downbeats: List<FlexDownbeat>): FlexDownbeat? {
    var firstBoundary: FlexDownbeat? = null
    var previousBoundary: FlexDownbeat? = null
    for (bar in downbeats) {
        if (!bar.sectionBoundary) continue
        if (firstBoundary == null) firstBoundary = bar
        if (previousBoundary != null &&
            (bar.nonShortOrdinal - previousBoundary.nonShortOrdinal) % 4 == 0
        ) {
            firstBoundary = previousBoundary
            break
        }
        previousBoundary = bar
    }
    val first = firstBoundary ?: return null
    val target = first.nonShortOrdinal % 4
    return downbeats.firstOrNull { it.nonShortOrdinal == target }
}
