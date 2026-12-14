package dev.amautomix.automix.planner

/**
 * Planner knobs. Defaults follow automix-impl.md / TahoePlanner27.
 *
 * maximumCandidateBars = 16 is the observed catalog maximum
 * (styles 12 and 17 have duration 16).
 */
data class PlannerConfig(
    val maximumCandidateBars: Int = 16,
    val minimumOutgoingStart: Double = 0.0,
    val maximumIncomingEnd: Double = Double.MAX_VALUE,
    val rateMultipliers: List<Double> = listOf(0.5, 1.0, 2.0),
    val minimumMatchedBarRatio: Double = 0.75,
    val minimumMatchedBars: Int = 4
)

/**
 * Song-time validity bounds derived from the planned duration.
 *
 * Evidenced part (And-Mix TahoeSongTimingBounds.fromPlanningDuration):
 *   D >= 60 -> minimumOutgoingStart = max(0, D - 30) * 0.5
 *   D <  60 -> minimumOutgoingStart = min(D, 2.0)
 *
 * The refiner values (minimumOutgoingEnd / maximumIncomingEnd) are not exposed
 * by the Java layer; we symmetrically reuse the same value and cap the incoming
 * end at the song duration. This is marked as an inference in README.
 */
data class SongTimingBounds(
    val minimumOutgoingStart: Double,
    val minimumOutgoingEnd: Double,
    val maximumIncomingEnd: Double
) {
    companion object {
        fun fromPlanningDuration(durationSeconds: Double): SongTimingBounds {
            if (!durationSeconds.isFinite() || durationSeconds <= 0.0) {
                return SongTimingBounds(0.0, 0.0, Double.MAX_VALUE)
            }
            return if (durationSeconds >= 60.0) {
                val minimumStart = maxOf(0.0, durationSeconds - 30.0) * 0.5
                SongTimingBounds(minimumStart, minimumStart, durationSeconds)
            } else {
                val minimumStart = minOf(durationSeconds, 2.0)
                SongTimingBounds(minimumStart, minimumStart, durationSeconds)
            }
        }
    }
}
