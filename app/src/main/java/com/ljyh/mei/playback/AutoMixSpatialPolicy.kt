package com.ljyh.mei.playback

import com.ljyh.mei.playback.automix.CupertinoAutoMixBridge
import com.ljyh.mei.playback.automix.CupertinoAutoMixDecision
import com.ljyh.mei.playback.automix.CupertinoAutoMixSource
import com.ljyh.mei.playback.automix.CupertinoTrack
import com.ljyh.mei.source.apple.web.AppleSongSpatialInfo
import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.planner.PlannerCore
import kotlin.math.roundToLong

/**
 * Pure adapter between Apple's catalog `spatialOffsets` JSON model and the playback-independent
 * spatial mapping policy. No Android types so the decision rules can be unit-tested on the JVM.
 */

/** Atmos asset check on the actually selected ExoPlayer audio track MIME. */
internal fun isAtmosSpatialMime(mimeType: String?): Boolean =
    mimeType == "audio/eac3-joc" || mimeType == "audio/eac3"

/**
 * Builds a [SpatialTimingInput] even when `spatialOffsets` itself was null: a song can publish
 * `supportsSmartTransitions=false` without spatial offsets, and that hard gate must survive.
 */
internal fun appleSpatialTimingInput(
    info: AppleSongSpatialInfo?,
    isMissingEditList: Boolean = false,
): SpatialTimingInput? {
    if (info == null) return null
    val offsets = info.spatialOffsets
    return SpatialTimingInput(
        startOffsetMs = offsets?.startOffsetMs,
        endOffsetMs = offsets?.endOffsetMs,
        stereoLeadingSilenceMs = offsets?.stereoLeadingSilenceMs,
        spatialLeadingSilenceMs = offsets?.spatialLeadingSilenceMs,
        stereoTrailingSilenceMs = offsets?.stereoTrailingSilenceMs,
        spatialTrailingSilenceMs = offsets?.spatialTrailingSilenceMs,
        alignmentDurationLimitMs = offsets?.alignmentDurationLimitMs,
        timeDriftMs = offsets?.timeDriftMs,
        isCloseMatch = offsets?.isCloseMatch,
        isLongAudio = offsets?.isLongAudio,
        version = offsets?.version,
        offsetPoints = offsets?.offsets.orEmpty().map { it.timeStampMs to it.offsetInMs },
        supportsSmartTransitions = info.supportsSmartTransitions,
        isMissingEditList = isMissingEditList,
    )
}

internal fun spatialCandidateKind(source: CupertinoAutoMixSource): SpatialCandidateKind = when (source) {
    CupertinoAutoMixSource.BeatMatched -> SpatialCandidateKind.BEAT_MATCHED
    CupertinoAutoMixSource.Smart -> SpatialCandidateKind.SMART_STYLE
    CupertinoAutoMixSource.FallbackCrossfade -> SpatialCandidateKind.FALLBACK_CROSSFADE
    CupertinoAutoMixSource.FallbackDeadAir -> SpatialCandidateKind.FALLBACK_DEADAIR
}

internal fun spatialCandidateAllowedForPair(
    kind: SpatialCandidateKind,
    pairComplexity: SpatialTransitionComplexity,
    forceCrossfade: Boolean,
): Boolean {
    if (pairComplexity == SpatialTransitionComplexity.NO_TRANSITION) return false
    if (forceCrossfade) return kind == SpatialCandidateKind.FALLBACK_CROSSFADE
    return when (pairComplexity) {
        SpatialTransitionComplexity.ALL -> true
        SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK ->
            kind != SpatialCandidateKind.SMART_STYLE
        SpatialTransitionComplexity.FALLBACK_ONLY ->
            kind == SpatialCandidateKind.FALLBACK_CROSSFADE ||
                kind == SpatialCandidateKind.FALLBACK_DEADAIR
        SpatialTransitionComplexity.NO_TRANSITION -> false
    }
}

/**
 * Runs the iOS-complexity-filtered stereo-domain planner pass (Beat/Smart/Fallback tiers restricted
 * per the spatial confidence gate). The returned plan is still on the **stereo analysis** timeline;
 * callers convert it with [convertStereoPlanToPlaybackTimeline] before seeking/preparing decks.
 */
internal fun selectSpatialAwareCupertinoDecision(
    outgoing: CupertinoTrack,
    incoming: CupertinoTrack,
    catalog: StyleCatalog,
    core: PlannerCore,
    currentOutgoingPositionMs: Long?,
    pairComplexity: SpatialTransitionComplexity,
    forceCrossfade: Boolean,
): CupertinoAutoMixDecision? {
    if (pairComplexity == SpatialTransitionComplexity.NO_TRANSITION) return null
    val raw: CupertinoAutoMixDecision? = when (pairComplexity) {
        SpatialTransitionComplexity.NO_TRANSITION -> null
        SpatialTransitionComplexity.FALLBACK_ONLY ->
            CupertinoAutoMixBridge.fallbackPlan(
                outgoing = outgoing,
                incoming = incoming,
                catalog = catalog,
                currentOutgoingPositionMs = currentOutgoingPositionMs,
                allowDeadAir = !forceCrossfade,
            )
        SpatialTransitionComplexity.BEAT_MATCHED_OR_FALLBACK ->
            CupertinoAutoMixBridge.plan(
                outgoing = outgoing,
                incoming = incoming,
                catalog = catalog,
                core = core,
                currentOutgoingPositionMs = currentOutgoingPositionMs,
            ) ?: CupertinoAutoMixBridge.fallbackPlan(
                outgoing = outgoing,
                incoming = incoming,
                catalog = catalog,
                currentOutgoingPositionMs = currentOutgoingPositionMs,
                allowDeadAir = !forceCrossfade,
            )
        SpatialTransitionComplexity.ALL ->
            CupertinoAutoMixBridge.planWithFallback(
                outgoing = outgoing,
                incoming = incoming,
                catalog = catalog,
                core = core,
                currentOutgoingPositionMs = currentOutgoingPositionMs,
            )
    }
    if (raw != null &&
        spatialCandidateAllowedForPair(spatialCandidateKind(raw.source), pairComplexity, forceCrossfade)
    ) {
        return raw
    }
    // Only re-plan a pure crossfade when the chosen candidate is barred (e.g. forceCrossfade or
    // a pair-cap downgrade). ALL that already passed returns above.
    if (pairComplexity == SpatialTransitionComplexity.ALL && !forceCrossfade) return raw
    return CupertinoAutoMixBridge.fallbackPlan(
        outgoing = outgoing,
        incoming = incoming,
        catalog = catalog,
        currentOutgoingPositionMs = currentOutgoingPositionMs,
        allowDeadAir = false,
    )
}

/** Converts a deck playback position (in the asset's own timeline) back to stereo analysis ms. */
internal fun playbackPositionToStereoMs(positionMs: Long, policy: SpatialSidePolicy): Long {
    val map = policy.timeMap ?: return positionMs
    val mapped = map.spatialToStereoMs(positionMs.toDouble())
    return if (mapped.isFinite()) mapped.roundToLong().coerceAtLeast(0L) else positionMs
}

/** Result of stereo-domain selection plus playback-asset conversion. */
internal data class SpatialPlannedOutcome(
    val stereoDecision: CupertinoAutoMixDecision,
    val playbackPlan: SmartAutoMixPlan,
    val outgoingIsSpatial: Boolean,
    val incomingIsSpatial: Boolean,
)

/**
 * Plans on the stereo analysis timeline with spatial complexity restrictions, then maps and
 * clips the winning regions onto each side's own asset timeline. If a candidate's spatial region
 * cannot be validated (or lands past EOF after trailing-silence differences), a pure constant-power
 * crossfade (style 1) is tried in the target timeline. Returns null for NO_TRANSITION or when no
 * region survives validation.
 */
internal fun planSpatialAwareDecision(
    outgoing: CupertinoTrack,
    incoming: CupertinoTrack,
    catalog: StyleCatalog,
    core: PlannerCore,
    currentOutgoingPositionMs: Long?,
    outgoingPolicy: SpatialSidePolicy,
    incomingPolicy: SpatialSidePolicy,
    outgoingExpectedStereoMs: Long,
    outgoingActualMs: Long,
    incomingExpectedStereoMs: Long,
    incomingActualMs: Long,
    allowLegacyTailFallback: Boolean = true,
): SpatialPlannedOutcome? {
    val pairComplexity = spatialComplexityForPair(outgoingPolicy, incomingPolicy)
    if (pairComplexity == SpatialTransitionComplexity.NO_TRANSITION) return null
    val forceCrossfade = outgoingPolicy.forceCrossfadeFallback || incomingPolicy.forceCrossfadeFallback
    val rawDecision = selectSpatialAwareCupertinoDecision(
        outgoing = outgoing,
        incoming = incoming,
        catalog = catalog,
        core = core,
        currentOutgoingPositionMs = currentOutgoingPositionMs,
        pairComplexity = pairComplexity,
        forceCrossfade = forceCrossfade,
    ) ?: if (pairComplexity == SpatialTransitionComplexity.ALL && allowLegacyTailFallback && !forceCrossfade) {
        CupertinoAutoMixBridge.fallbackPlan(
            outgoing = outgoing,
            incoming = incoming,
            catalog = catalog,
            currentOutgoingPositionMs = currentOutgoingPositionMs,
            allowUnknownIncoming = incoming.durationMs <= 0L,
            allowLateStart = true,
            allowDeadAir = true,
        )
    } else {
        null
    }

    // Pure stereo pair: keep the exact planner plan untouched (no span/duration rewrites).
    if (outgoingPolicy.timeMap == null && incomingPolicy.timeMap == null) {
        return rawDecision?.let { SpatialPlannedOutcome(it, it.plan, false, false) }
    }

    fun convert(stereoPlan: SmartAutoMixPlan): SpatialPlanConversion? =
        convertStereoPlanToPlaybackTimeline(
            plan = stereoPlan,
            outgoingPolicy = outgoingPolicy,
            incomingPolicy = incomingPolicy,
            outgoingExpectedStereoMs = outgoingExpectedStereoMs,
            outgoingActualMs = outgoingActualMs,
            incomingExpectedStereoMs = incomingExpectedStereoMs,
            incomingActualMs = incomingActualMs,
        )

    rawDecision?.let { candidate ->
        if (spatialCandidateAllowedForPair(spatialCandidateKind(candidate.source), pairComplexity, forceCrossfade)) {
            convert(candidate.plan)?.let { mapped ->
                return SpatialPlannedOutcome(candidate, mapped.plan, outgoingPolicy.timeMap != null, incomingPolicy.timeMap != null)
            }
        }
    }

    // Spatial region invalid/too short/out of bounds -> fall back to style 1 crossfade at song bounds.
    val crossfade = CupertinoAutoMixBridge.fallbackPlan(
        outgoing = outgoing,
        incoming = incoming,
        catalog = catalog,
        currentOutgoingPositionMs = currentOutgoingPositionMs,
        allowUnknownIncoming = true,
        allowLateStart = true,
        allowDeadAir = false,
    ) ?: return null
    val mappedFallback = convert(crossfade.plan) ?: return null
    return SpatialPlannedOutcome(crossfade, mappedFallback.plan, outgoingPolicy.timeMap != null, incomingPolicy.timeMap != null)
}

/**
 * Synchronous cache-only counterpart for the controller's emergency fallback path. Never performs
 * network I/O; uses policies already resolved from cached `spatialInfo`.
 */
internal fun planSpatialEmergencyFallback(
    outgoing: CupertinoTrack,
    incoming: CupertinoTrack,
    catalog: StyleCatalog,
    currentOutgoingPositionMs: Long?,
    outgoingPolicy: SpatialSidePolicy,
    incomingPolicy: SpatialSidePolicy,
    outgoingExpectedStereoMs: Long,
    outgoingActualMs: Long,
    incomingExpectedStereoMs: Long,
    incomingActualMs: Long,
    allowUnknownIncoming: Boolean,
): SpatialPlannedOutcome? {
    val pairComplexity = spatialComplexityForPair(outgoingPolicy, incomingPolicy)
    if (pairComplexity == SpatialTransitionComplexity.NO_TRANSITION) return null
    val forceCrossfade = outgoingPolicy.forceCrossfadeFallback || incomingPolicy.forceCrossfadeFallback
    fun convert(stereoPlan: SmartAutoMixPlan): SpatialPlanConversion? =
        convertStereoPlanToPlaybackTimeline(
            plan = stereoPlan,
            outgoingPolicy = outgoingPolicy,
            incomingPolicy = incomingPolicy,
            outgoingExpectedStereoMs = outgoingExpectedStereoMs,
            outgoingActualMs = outgoingActualMs,
            incomingExpectedStereoMs = incomingExpectedStereoMs,
            incomingActualMs = incomingActualMs,
        )
    val candidate = CupertinoAutoMixBridge.fallbackPlan(
        outgoing = outgoing,
        incoming = incoming,
        catalog = catalog,
        currentOutgoingPositionMs = currentOutgoingPositionMs,
        allowUnknownIncoming = allowUnknownIncoming,
        allowLateStart = true,
        allowDeadAir = !forceCrossfade,
    )
    if (outgoingPolicy.timeMap == null && incomingPolicy.timeMap == null) {
        return candidate?.let { SpatialPlannedOutcome(it, it.plan, false, false) }
    }
    if (candidate != null &&
        spatialCandidateAllowedForPair(spatialCandidateKind(candidate.source), pairComplexity, forceCrossfade)
    ) {
        convert(candidate.plan)?.let { mapped ->
            return SpatialPlannedOutcome(candidate, mapped.plan, outgoingPolicy.timeMap != null, incomingPolicy.timeMap != null)
        }
    }
    if (pairComplexity != SpatialTransitionComplexity.FALLBACK_ONLY || forceCrossfade) {
        val crossfade = CupertinoAutoMixBridge.fallbackPlan(
            outgoing = outgoing,
            incoming = incoming,
            catalog = catalog,
            currentOutgoingPositionMs = currentOutgoingPositionMs,
            allowUnknownIncoming = allowUnknownIncoming,
            allowLateStart = true,
            allowDeadAir = false,
        ) ?: return null
        convert(crossfade.plan)?.let { mapped ->
            return SpatialPlannedOutcome(crossfade, mapped.plan, outgoingPolicy.timeMap != null, incomingPolicy.timeMap != null)
        }
    }
    return null
}
