package com.ljyh.mei.playback

import dev.amautomix.automix.scheduler.ResolvedRamp

import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Spatial transition capability for one side (or the intersection of a pair), mirroring the
 * iOS 27.2.1 AutoMix complexity tiers. Declared from least restrictive to most restrictive so
 * ordinal order is the conservative ranking used for pair intersection.
 */
enum class SpatialTransitionComplexity {
    ALL,
    BEAT_MATCHED_OR_FALLBACK,
    FALLBACK_ONLY,
    NO_TRANSITION,
}

/** Candidate families that can be filtered against a spatial side / pair policy. */
enum class SpatialCandidateKind {
    BEAT_MATCHED,
    SMART_STYLE,
    FALLBACK_CROSSFADE,
    FALLBACK_DEADAIR,
}

/**
 * Pure-Kotlin snapshot of the server timing / alignment metadata needed for spatial mapping.
 * Offsets are in milliseconds: spatialTimeMs = stereoTimeMs + offsetAt(stereoTimeMs).
 */
data class SpatialTimingInput(
    val startOffsetMs: Long?,
    val endOffsetMs: Long?,
    val stereoLeadingSilenceMs: Long?,
    val spatialLeadingSilenceMs: Long?,
    val stereoTrailingSilenceMs: Long?,
    val spatialTrailingSilenceMs: Long?,
    val alignmentDurationLimitMs: Long?,
    val timeDriftMs: Double?,
    val isCloseMatch: Boolean?,
    val isLongAudio: Boolean?,
    val version: Int?,
    val offsetPoints: List<Pair<Long, Long>>,
    val supportsSmartTransitions: Boolean?,
    val isMissingEditList: Boolean = false,
)

/**
 * Piecewise-linear stereo -> spatial time map derived from spatialOffsets.
 * Points are (stereo timestamp ms, offset ms); the offset is linearly interpolated between
 * points, [SpatialTimingInput.startOffsetMs] (or the first point's offset) applies before the
 * first point and [SpatialTimingInput.endOffsetMs] (or the last point's offset) after the last.
 */
class SpatialTimeMap private constructor(
    private val points: List<Pair<Double, Double>>,
    private val startOffset: Double,
    private val endOffset: Double,
) {
    fun offsetAtStereoMs(stereoMs: Double): Double {
        if (points.isEmpty()) return startOffset
        val first = points.first()
        val last = points.last()
        if (stereoMs < first.first) return startOffset
        if (stereoMs > last.first) return endOffset
        if (points.size == 1) return first.second

        var lo = 0
        var hi = points.size - 1
        while (lo < hi - 1) {
            val mid = (lo + hi) / 2
            if (points[mid].first <= stereoMs) lo = mid else hi = mid
        }
        val p0 = points[lo]
        val p1 = points[hi]
        val dt = p1.first - p0.first
        if (dt <= 0.0) return p1.second
        val fraction = ((stereoMs - p0.first) / dt).coerceIn(0.0, 1.0)
        return p0.second + (p1.second - p0.second) * fraction
    }

    fun stereoToSpatialMs(stereoMs: Double): Double =
        if (stereoMs.isNaN()) stereoMs else stereoMs + offsetAtStereoMs(stereoMs)

    /**
     * Inverse map using piecewise-monotone bracketing plus bisection on the monotone mapping.
     * Round-trip error is far below 0.5 ms (bisection runs to machine precision of the interval).
     */
    fun spatialToStereoMs(spatialMs: Double): Double {
        if (!spatialMs.isFinite()) return spatialMs
        val center = spatialMs - startOffset
        var width = 1000.0
        for (p in points) width = maxOf(width, abs(p.second - startOffset) * 2.0 + 1000.0)
        width = maxOf(width, abs(endOffset - startOffset) * 2.0 + 1000.0)
        var lo = center - width
        var hi = center + width
        var guard = 0
        while (stereoToSpatialMs(lo) > spatialMs && guard < 64) {
            width *= 2.0
            lo = center - width
            guard++
        }
        guard = 0
        while (stereoToSpatialMs(hi) < spatialMs && guard < 64) {
            width *= 2.0
            hi = center + width
            guard++
        }
        repeat(64) {
            val mid = (lo + hi) * 0.5
            if (stereoToSpatialMs(mid) < spatialMs) lo = mid else hi = mid
        }
        return (lo + hi) * 0.5
    }

    companion object {
        /**
         * Builds a map iff at least one of startOffsetMs or offsetPoints is present;
         * otherwise returns null (the spatial side then degrades to FALLBACK_ONLY).
         */
        fun create(timing: SpatialTimingInput): SpatialTimeMap? {
            val rawPoints = timing.offsetPoints
            if (timing.startOffsetMs == null && rawPoints.isEmpty()) return null
            val sorted = rawPoints
                .sortedBy { it.first }
                .distinctBy { it.first }
                .map { it.first.toDouble() to it.second.toDouble() }
            val firstOffset = sorted.firstOrNull()?.second ?: timing.startOffsetMs!!.toDouble()
            val lastOffset = sorted.lastOrNull()?.second ?: timing.endOffsetMs?.toDouble() ?: firstOffset
            val startOffset = timing.startOffsetMs?.toDouble() ?: firstOffset
            val endOffset = timing.endOffsetMs?.toDouble() ?: lastOffset
            return SpatialTimeMap(sorted, startOffset, endOffset)
        }
    }
}

/**
 * Conservative timeDrift threshold (ms) selected from the field's semantics: observed close
 * matches report ~15 ms drift, so 25 ms admits genuine close matches while rejecting larger
 * clock/alignment drift. Also checks finiteness and magnitude (abs(drift) <= threshold).
 */
const val HIGH_CONFIDENCE_TIME_DRIFT_MS: Double = 25.0
private const val TAIL_ANCHOR_TOLERANCE_MS: Long = 250L

/**
 * Expected duration of the spatial asset given stereo duration, or null when unknown.
 * With all four leading/trailing silences: stereoDuration + (spatialLeading - stereoLeading) +
 * (spatialTrailing - stereoTrailing). Otherwise stereoDuration + startOffsetMs when present.
 */
fun expectedSpatialDurationMs(stereoDurationMs: Long, timing: SpatialTimingInput?): Long? {
    if (timing == null) return null
    val stereoLeading = timing.stereoLeadingSilenceMs
    val spatialLeading = timing.spatialLeadingSilenceMs
    val stereoTrailing = timing.stereoTrailingSilenceMs
    val spatialTrailing = timing.spatialTrailingSilenceMs
    if (stereoLeading != null && spatialLeading != null &&
        stereoTrailing != null && spatialTrailing != null
    ) {
        return stereoDurationMs + (spatialLeading - stereoLeading) + (spatialTrailing - stereoTrailing)
    }
    val startOffset = timing.startOffsetMs
    return if (startOffset != null) stereoDurationMs + startOffset else null
}

/** Effective spatial asset duration: actual player duration (>0) wins over expected values. */
fun spatialEffectiveDurationMs(expectedStereoMs: Long, timing: SpatialTimingInput?, actualLoadedMs: Long): Long =
    if (actualLoadedMs > 0L) actualLoadedMs else expectedSpatialDurationMs(expectedStereoMs, timing) ?: expectedStereoMs

data class SpatialSidePolicy(
    val complexity: SpatialTransitionComplexity,
    val forceCrossfadeFallback: Boolean,
    val timeMap: SpatialTimeMap?,
    val expectedSpatialDurationMs: Long?,
    val isSpatialized: Boolean,
)

private fun moreConservativeComplexity(
    a: SpatialTransitionComplexity,
    b: SpatialTransitionComplexity,
): SpatialTransitionComplexity = if (a.ordinal >= b.ordinal) a else b

/**
 * Computes per-side policy.
 * - Non-spatialized side: ALL complexity, stereo timeline (timeMap=null), forceCrossfadeFallback=false,
 *   still hard-blocked by supportsSmartTransitions == false.
 * - Spatialized side without a buildable SpatialTimeMap: timeMap=null and FALLBACK_ONLY.
 * - Severe alignment precision problems map conservatively to FALLBACK_ONLY (rather than
 *   NO_TRANSITION, preserving overlap crossfade): long audio exceeding alignmentDurationLimitMs,
 *   or timing version > 4 (server version newer than trusted client model; rejecting trust is
 *   treated as FALLBACK_ONLY, not a hard ban).
 * - isMissingEditList sets forceCrossfadeFallback=true and caps complexity at FALLBACK_ONLY.
 * - NO_TRANSITION carries no timeMap and never installs an emergency smart fallback.
 */
fun spatialSidePolicy(
    isSpatialized: Boolean,
    stereoDurationMs: Long,
    timing: SpatialTimingInput?,
): SpatialSidePolicy {
    if (timing?.supportsSmartTransitions == false) {
        return SpatialSidePolicy(
            complexity = SpatialTransitionComplexity.NO_TRANSITION,
            forceCrossfadeFallback = false,
            timeMap = null,
            expectedSpatialDurationMs = if (isSpatialized) expectedSpatialDurationMs(stereoDurationMs, timing) else null,
            isSpatialized = isSpatialized,
        )
    }
    if (!isSpatialized) {
        return SpatialSidePolicy(
            complexity = SpatialTransitionComplexity.ALL,
            forceCrossfadeFallback = false,
            timeMap = null,
            expectedSpatialDurationMs = null,
            isSpatialized = false,
        )
    }

    val expectedSpatial = expectedSpatialDurationMs(stereoDurationMs, timing)
    val map = timing?.let { SpatialTimeMap.create(it) }
    val missingEditList = timing?.isMissingEditList == true
    val forceCrossfadeFallback = missingEditList

    val severeTiming = timing != null && (
        (timing.isLongAudio == true && timing.alignmentDurationLimitMs != null &&
            stereoDurationMs > timing.alignmentDurationLimitMs) ||
            (timing.version != null && timing.version > 4)
        )
    val highConfidenceDrift = timing?.timeDriftMs != null &&
        timing.timeDriftMs.isFinite() &&
        abs(timing.timeDriftMs) <= HIGH_CONFIDENCE_TIME_DRIFT_MS

    var complexity = when {
        severeTiming -> SpatialTransitionComplexity.FALLBACK_ONLY
        highConfidenceDrift && timing?.isCloseMatch == true -> SpatialTransitionComplexity.ALL
        highConfidenceDrift -> SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK
        else -> SpatialTransitionComplexity.FALLBACK_ONLY
    }
    if (map == null || missingEditList) {
        complexity = moreConservativeComplexity(complexity, SpatialTransitionComplexity.FALLBACK_ONLY)
    }
    return SpatialSidePolicy(complexity, forceCrossfadeFallback, map, expectedSpatial, isSpatialized)
}

/** Pair complexity is the intersection (most conservative side), NO_TRANSITION dominating. */
fun spatialComplexityForPair(
    outgoing: SpatialSidePolicy,
    incoming: SpatialSidePolicy,
): SpatialTransitionComplexity = moreConservativeComplexity(outgoing.complexity, incoming.complexity)

/** True iff the pair policy forbids any transition (pair complexity == NO_TRANSITION). */
fun spatialPairForbidsSmartTransition(
    outgoing: SpatialSidePolicy,
    incoming: SpatialSidePolicy,
): Boolean = spatialComplexityForPair(outgoing, incoming) == SpatialTransitionComplexity.NO_TRANSITION

/**
 * Filters candidate kinds by policy and pair complexity (intersected).
 * - forceCrossfadeFallback on the side allows ONLY FALLBACK_CROSSFADE.
 * - ALL: every candidate kind.
 * - BEAT_MATCHED_OR_FALLBACK: beat-matched and fallback kinds, no Smart effect styles.
 * - FALLBACK_ONLY: fallback crossfade / dead-air only (no beat-matched, no Smart style).
 * - NO_TRANSITION (either side or pair): no candidates allowed.
 */
fun spatialCandidateAllowed(
    kind: SpatialCandidateKind,
    policy: SpatialSidePolicy,
    pairComplexity: SpatialTransitionComplexity,
): Boolean {
    if (policy.complexity == SpatialTransitionComplexity.NO_TRANSITION ||
        pairComplexity == SpatialTransitionComplexity.NO_TRANSITION
    ) {
        return false
    }
    if (policy.forceCrossfadeFallback) return kind == SpatialCandidateKind.FALLBACK_CROSSFADE
    return when (moreConservativeComplexity(policy.complexity, pairComplexity)) {
        SpatialTransitionComplexity.ALL -> true
        SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK ->
            kind != SpatialCandidateKind.SMART_STYLE
        SpatialTransitionComplexity.FALLBACK_ONLY ->
            kind == SpatialCandidateKind.FALLBACK_CROSSFADE ||
                kind == SpatialCandidateKind.FALLBACK_DEADAIR
        SpatialTransitionComplexity.NO_TRANSITION -> false
    }
}

data class SpatialPlanConversion(
    val plan: SmartAutoMixPlan,
    val stereoOutgoingStartMs: Long,
    val stereoIncomingStartMs: Long,
    val outgoingIsSpatial: Boolean,
    val incomingIsSpatial: Boolean,
)

private data class MappedRegion(
    val startMs: Long,
    val spanMs: Long,
    val wasClipped: Boolean,
)

private fun mapAndClipRegion(
    stereoStartMs: Long,
    stereoSpanMs: Long,
    stereoExpectedDurationMs: Long,
    timeMap: SpatialTimeMap?,
    effectiveDurationMs: Long,
    minRegionDurationMs: Long,
): MappedRegion? {
    if (effectiveDurationMs <= 0L) return null
    val stereoEndMs = stereoStartMs + stereoSpanMs
    val mappedStart = timeMap?.stereoToSpatialMs(stereoStartMs.toDouble())?.roundToLong() ?: stereoStartMs
    val mappedEnd = timeMap?.stereoToSpatialMs(stereoEndMs.toDouble())?.roundToLong() ?: stereoEndMs
    // End-of-song fallback windows are authored against the stereo catalog duration, but the
    // spatial asset's trailing silence/duration differs (e.g. -1.53 s on Blinding Lights). Keep
    // those windows anchored to the end of the actual playback asset instead of mapping their
    // timestamps past EOF; interior beat-matched regions still use exact offset mapping.
    val tailAnchored = timeMap != null &&
        stereoExpectedDurationMs > 0L &&
        stereoStartMs < stereoExpectedDurationMs &&
        stereoEndMs >= stereoExpectedDurationMs - TAIL_ANCHOR_TOLERANCE_MS
    val start: Long
    val end: Long
    if (tailAnchored) {
        end = effectiveDurationMs
        start = (end - (mappedEnd - mappedStart)).coerceIn(0L, end)
    } else {
        if (mappedStart >= effectiveDurationMs) return null
        start = mappedStart.coerceIn(0L, effectiveDurationMs)
        end = mappedEnd.coerceIn(0L, effectiveDurationMs)
    }
    if (end <= start) return null
    val span = end - start
    if (span < minRegionDurationMs) return null
    return MappedRegion(start, span, span != (mappedEnd - mappedStart))
}

private fun mapRateLaneSongTime(lane: AutoMixRateLane?, timeMap: SpatialTimeMap?): AutoMixRateLane? {
    if (lane == null || timeMap == null) return lane
    fun mapSec(sec: Double): Double {
        if (!sec.isFinite()) return sec
        return timeMap.stereoToSpatialMs(sec * 1000.0) / 1000.0
    }
    return lane.copy(
        songStartSec = mapSec(lane.songStartSec),
        songEndSec = mapSec(lane.songEndSec),
        steps = lane.steps.map { step ->
            step.copy(
                songStartSec = mapSec(step.songStartSec),
                songEndSec = mapSec(step.songEndSec),
            )
        },
    )
}

/**
 * Audio-thread DSP filter and out_gain ramps carry absolute song seconds (ResolvedRamp.startSec/
 * endSec). For a spatial side evaluated at the deck's asset playback position they must move onto
 * the same spatial timeline as schedule.startMs/endMs, or filters/out_gain fire offset early/late.
 */
private fun mapAbsoluteSongRamps(
    ramps: List<ResolvedRamp>,
    timeMap: SpatialTimeMap?,
): List<ResolvedRamp> {
    if (timeMap == null || ramps.isEmpty()) return ramps
    fun mapSec(sec: Double): Double =
        if (!sec.isFinite()) sec else timeMap.stereoToSpatialMs(sec * 1000.0) / 1000.0
    return ramps.map { ramp ->
        ramp.copy(startSec = mapSec(ramp.startSec), endSec = mapSec(ramp.endSec))
    }
}

private fun mapStyleFilters(
    filters: com.ljyh.mei.playback.AutoMixStyleFilters?,
    outgoingMap: SpatialTimeMap?,
    incomingMap: SpatialTimeMap?,
): com.ljyh.mei.playback.AutoMixStyleFilters? {
    if (filters == null || (outgoingMap == null && incomingMap == null)) return filters
    return filters.copy(
        outgoingRamps = mapAbsoluteSongRamps(filters.outgoingRamps, outgoingMap),
        incomingRamps = mapAbsoluteSongRamps(filters.incomingRamps, incomingMap),
    )
}

/**
 * Converts a planner-produced stereo SmartAutoMixPlan into each side's playback asset timeline.
 * Spatial sides (policy.timeMap != null) map start/end via stereoToSpatialMs; non-spatial sides
 * keep their original values. Regions are clipped to [0, effectiveDuration] where effectiveDuration
 * is actual (>0) ?: expectedSpatial ?: expectedStereo. durationMs, rateRampStart/End and rate-lane
 * transitionStartSec/transitionEndSec stay wall-clock/progress values and are untouched; only
 * rateLane song seconds and step songStartSec/songEndSec are mapped.
 *
 * Span=0 semantics: when original outgoingSpanMs/incomingSpanMs is 0 (inherit durationMs), the
 * converted plan keeps 0 if the mapped region was NOT shortened by clipping, and fills the
 * explicitly clipped span when clipping shortened it (so durationMs cannot overrun the asset end).
 * When original span > 0 it is replaced by the mapped, clipped span.
 */
fun convertStereoPlanToPlaybackTimeline(
    plan: SmartAutoMixPlan,
    outgoingPolicy: SpatialSidePolicy,
    incomingPolicy: SpatialSidePolicy,
    outgoingExpectedStereoMs: Long,
    outgoingActualMs: Long,
    incomingExpectedStereoMs: Long,
    incomingActualMs: Long,
    minRegionDurationMs: Long = 300L,
): SpatialPlanConversion? {
    val outgoingMap = outgoingPolicy.timeMap
    val incomingMap = incomingPolicy.timeMap
    val outDuration = if (outgoingActualMs > 0L) {
        outgoingActualMs
    } else {
        outgoingPolicy.expectedSpatialDurationMs ?: outgoingExpectedStereoMs
    }
    val inDuration = if (incomingActualMs > 0L) {
        incomingActualMs
    } else {
        incomingPolicy.expectedSpatialDurationMs ?: incomingExpectedStereoMs
    }

    val outRegion = mapAndClipRegion(
        stereoStartMs = plan.outgoingStartMs,
        stereoSpanMs = if (plan.outgoingSpanMs > 0L) plan.outgoingSpanMs else plan.durationMs,
        stereoExpectedDurationMs = outgoingExpectedStereoMs,
        timeMap = outgoingMap,
        effectiveDurationMs = outDuration,
        minRegionDurationMs = minRegionDurationMs,
    ) ?: return null
    val inRegion = mapAndClipRegion(
        stereoStartMs = plan.incomingStartMs,
        stereoSpanMs = if (plan.incomingSpanMs > 0L) plan.incomingSpanMs else plan.durationMs,
        stereoExpectedDurationMs = incomingExpectedStereoMs,
        timeMap = incomingMap,
        effectiveDurationMs = inDuration,
        minRegionDurationMs = minRegionDurationMs,
    ) ?: return null

    // A BeatMatched region whose explicit song span had to be truncated mid-region (or fell below
    // min duration -> returned null above) loses sync with its absolute rateLane/steps; reject it
    // here so the caller falls back to a clean crossfade instead of half-truncating schedules.
    if ((plan.outgoingSpanMs > 0L && outRegion.wasClipped) ||
        (plan.incomingSpanMs > 0L && inRegion.wasClipped)
    ) {
        return null
    }
    val newOutgoingSpan = if (plan.outgoingSpanMs > 0L || outRegion.wasClipped) outRegion.spanMs else 0L
    val newIncomingSpan = if (plan.incomingSpanMs > 0L || inRegion.wasClipped) inRegion.spanMs else 0L

    val converted = plan.copy(
        outgoingStartMs = outRegion.startMs,
        incomingStartMs = inRegion.startMs,
        outgoingSpanMs = newOutgoingSpan,
        incomingSpanMs = newIncomingSpan,
        outgoingRateLane = mapRateLaneSongTime(plan.outgoingRateLane, outgoingMap),
        incomingRateLane = mapRateLaneSongTime(plan.incomingRateLane, incomingMap),
        styleFilters = mapStyleFilters(plan.styleFilters, outgoingMap, incomingMap),
    )
    return SpatialPlanConversion(
        plan = converted,
        stereoOutgoingStartMs = plan.outgoingStartMs,
        stereoIncomingStartMs = plan.incomingStartMs,
        outgoingIsSpatial = outgoingPolicy.isSpatialized,
        incomingIsSpatial = incomingPolicy.isSpatialized,
    )
}

/** Converts a playback clock position (spatial asset time) back to stereo analysis time. */
fun convertPlaybackPositionToStereoMs(
    positionMs: Long,
    isSpatial: Boolean,
    policy: SpatialSidePolicy,
): Long {
    if (!isSpatial) return positionMs
    val map = policy.timeMap ?: return positionMs
    return map.spatialToStereoMs(positionMs.toDouble()).roundToLong()
}
