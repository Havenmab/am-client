package dev.amautomix.automix.model

/**
 * Tempo lookup helper. The native planner samples tempo per candidate
 * (And-Mix TahoeDuration.candidateTempos); with our reduced TransitionInfo we
 * approximate it by the overlap-weighted mean of TransitionInfo.tempoSegments.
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

    fun fallbackBpm(info: TransitionInfo): Double =
        if (info.averageTempo > 0.0 && info.averageTempo.isFinite()) info.averageTempo else DEFAULT_BPM
}
