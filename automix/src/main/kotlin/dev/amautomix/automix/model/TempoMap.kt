package dev.amautomix.automix.model

/**
 * Tempo lookup helper. And-Mix samples tempo per candidate (candidateTempos) and averages the
 * fully-contained tempo spans for meanTempoMultiplier (candidateMeanBpms). With our reduced
 * TransitionInfo we build bar spans from the downbeat grid and keep the old duration-weighted
 * meanBpm for callers that still need a region mean.
 */
object TempoMap {
    const val DEFAULT_BPM: Double = 120.0

    fun meanBpm(info: TransitionInfo, startSec: Double, endSec: Double): Double {
        if (!startSec.isFinite() || !endSec.isFinite() || endSec <= startSec) {
            return fallbackBpm(info)
        }
        var weighted = 0.0
        var weight = 0.0
        for (segment in info.tempoSegments) {
            if (!(segment.bpm > 0.0) || !segment.bpm.isFinite()) continue
            val overlapStart = maxOf(segment.startTime, startSec)
            val overlapEnd = minOf(segment.endTime, endSec)
            val overlap = overlapEnd - overlapStart
            if (overlap <= 0.0) continue
            weighted += segment.bpm * overlap
            weight += overlap
        }
        if (weight > 0.0) return weighted / weight
        return fallbackBpm(info)
    }

    /**
     * 25G83/26B131 candidateMeanBpm: average of the BPMs of tempo spans **fully contained** in
     * the candidate (not a duration-weighted overlap), then fall back to the first song BPM.
     */
    fun candidateMeanBpm(info: TransitionInfo, startSec: Double, endSec: Double): Double {
        if (!startSec.isFinite() || !endSec.isFinite() || endSec <= startSec) return firstBpm(info)
        var sum = 0.0
        var count = 0
        val spans = barTempoSpans(info)
        if (spans.isNotEmpty()) {
            for (span in spans) {
                if (span.start < startSec - 1e-9 || span.end > endSec + 1e-9) continue
                sum += span.bpm
                count++
            }
        } else {
            for (segment in info.tempoSegments) {
                if (!(segment.bpm > 0.0) || !segment.bpm.isFinite()) continue
                if (segment.startTime < startSec - 1e-9 || segment.endTime > endSec + 1e-9) continue
                sum += segment.bpm
                count++
            }
        }
        return if (count > 0) sum / count else firstBpm(info)
    }

    /** Target leadBpm: the first tempo segment's BPM, or the analysis average when absent. */
    fun firstBpm(info: TransitionInfo): Double {
        barTempoSpans(info).firstOrNull()?.let { return it.bpm }
        for (segment in info.tempoSegments) {
            if (segment.bpm > 0.0 && segment.bpm.isFinite()) return segment.bpm
        }
        return fallbackBpm(info)
    }

    private data class BpmSpan(val start: Double, val end: Double, val bpm: Double)

    /**
     * One span per consecutive pair of non-short (bar/section) events, mirroring
     * TahoeFlexEvent.tempoSpans. BPM = 60 * beatIntervals / elapsed; beatIntervals comes from the
     * downbeat bar distance times beats-per-bar. Target candidateMeanBpm averages these spans
     * (unweighted) for the spans fully inside the candidate.
     */
    private fun barTempoSpans(info: TransitionInfo): List<BpmSpan> {
        val downbeats = info.downbeatList
        if (downbeats.size < 2) return emptyList()
        val beatsPerBar = info.beatsPerBar.coerceAtLeast(1)
        val spans = ArrayList<BpmSpan>()
        for (index in 0 until downbeats.size - 1) {
            val first = downbeats[index]
            val second = downbeats[index + 1]
            val elapsed = second.time - first.time
            val bars = (second.barIndex - first.barIndex).coerceAtLeast(1)
            if (!(elapsed > 0.0) || !elapsed.isFinite()) continue
            val bpm = 60.0 * (bars * beatsPerBar) / elapsed
            if (bpm > 0.0 && bpm.isFinite()) spans.add(BpmSpan(first.time, second.time, bpm))
        }
        return spans
    }

    /**
     * BPM of the bar tempo span covering a candidate's first beat. And-Mix's
     * TahoeDuration.candidateTempos resolves candidate BPM from the stable range that contains
     * the candidate anchor; our bar span with the same start is the substitute.
     */
    fun candidateBpm(info: TransitionInfo, atSec: Double): Double {
        for (span in barTempoSpans(info)) {
            if (atSec >= span.start - 1e-9 && atSec < span.end + 1e-9) return span.bpm
        }
        for (segment in info.tempoSegments) {
            if (!(segment.bpm > 0.0) || !segment.bpm.isFinite()) continue
            if (atSec >= segment.startTime - 1e-9 && atSec < segment.endTime + 1e-9) return segment.bpm
        }
        // Target candidateTempos.at may be 0; the planner then falls back to candidateMeanBpm
        // and finally the song's first BPM. Returning 0 lets that chain run.
        return 0.0
    }

    fun fallbackBpm(info: TransitionInfo): Double =
        if (info.averageTempo > 0.0 && info.averageTempo.isFinite()) info.averageTempo else DEFAULT_BPM
}
