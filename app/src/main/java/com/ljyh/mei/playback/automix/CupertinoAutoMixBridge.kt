package com.ljyh.mei.playback.automix

import com.ljyh.mei.playback.AutoMixLaneEffect
import com.ljyh.mei.playback.AutoMixLaneFilter
import com.ljyh.mei.playback.AutoMixStyleEffects
import com.ljyh.mei.playback.AutoMixStyleFilters
import com.ljyh.mei.playback.AutoMixRateLane
import com.ljyh.mei.playback.AutoMixRateStep
import com.ljyh.mei.playback.AutoMixStyleGains
import com.ljyh.mei.playback.BeatNetTrackAnalysis
import com.ljyh.mei.playback.SmartAutoMixPlan
import com.ljyh.mei.source.apple.web.AppleAudioAnalysis
import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.catalog.StyleDef
import dev.amautomix.automix.model.Beat
import dev.amautomix.automix.model.Downbeat
import dev.amautomix.automix.model.FlexMarker
import dev.amautomix.automix.model.LoudnessModel
import dev.amautomix.automix.model.LoudnessSample
import dev.amautomix.automix.model.Phrase
import dev.amautomix.automix.model.Section
import dev.amautomix.automix.model.StableRange
import dev.amautomix.automix.model.TempoSegment
import dev.amautomix.automix.model.Tonality
import dev.amautomix.automix.model.TonalityCompatibility
import dev.amautomix.automix.model.TonalityMode
import dev.amautomix.automix.model.TonalityRules
import dev.amautomix.automix.model.TonalityTonic
import dev.amautomix.automix.model.TransitionInfo
import dev.amautomix.automix.model.VocalActivityRegion
import dev.amautomix.automix.model.flexSectionIntervals
import dev.amautomix.automix.model.flexTempoSegments
import dev.amautomix.automix.model.snapSectionsToPhraseGrid
import dev.amautomix.automix.model.snappedFlexDownbeats
import dev.amautomix.automix.planner.AutoMixPlanner
import dev.amautomix.automix.planner.FallbackGainRamp
import dev.amautomix.automix.planner.FallbackStyle
import dev.amautomix.automix.planner.LoudnessProvider
import dev.amautomix.automix.planner.PlannerCore
import dev.amautomix.automix.planner.PlannerInput
import dev.amautomix.automix.planner.PlannedTransition
import dev.amautomix.automix.planner.Candidate
import dev.amautomix.automix.planner.RecipeBars
import dev.amautomix.automix.planner.ScheduleAdmission
import dev.amautomix.automix.planner.SmartCrossFadePlanner
import dev.amautomix.automix.planner.StrategyFamily
import timber.log.Timber
import dev.amautomix.automix.planner.TimeSpan
import dev.amautomix.automix.scheduler.ClockOrigin
import dev.amautomix.automix.scheduler.LaneExpander
import dev.amautomix.automix.scheduler.ResolvedRamp
import dev.amautomix.automix.scheduler.RateSchedule
import dev.amautomix.automix.render.DspParameter
import dev.amautomix.automix.render.DualLaneMixPoint
import dev.amautomix.automix.render.LaneProgram
import dev.amautomix.automix.render.PureDataRenderer
import dev.amautomix.automix.render.RenderRequest
import dev.amautomix.automix.render.TimeRegion
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToLong
import kotlin.math.sin

/**
 * One side of a planned transition: the beat analysis plus the Apple metadata the
 * cupertino decision chain needs. Times in [BeatNetTrackAnalysis] are song-local.
 *
 * [windowStartMs] is where the 50 fps BeatNet window starts; only the loudness
 * samples need it to be placed back on the song timeline.
 */
data class CupertinoTrack(
    val analysis: BeatNetTrackAnalysis,
    val apple: AppleAudioAnalysis?,
    val genreIds: Set<Int>,
    val durationMs: Long,
    val windowStartMs: Long,
    /** Observed media/asset duration when different from the catalog planning duration. */
    val observedAssetDurationMs: Long? = null,
    /** Phrase / section boundaries from the StructuralFeatures model, when it has ran. */
    val structure: AutoMixStructure? = null,
    /**
     * InstrumentActivity rows (vocals/drums/bass/others), when it has ran. The controller path
     * carries them inside [structure] (the structure scan includes a budgeted instrument scan);
     * this field lets tests and other callers pass them directly.
     */
    val instrument: AutoMixInstrumentActivity? = null,
)

/** Which pass of the A1 chain produced a [CupertinoAutoMixDecision]. */
enum class CupertinoAutoMixSource {
    /** A beat-matched style won in AutoMixPlanner.plan. */
    BeatMatched,

    /** A Smart crossfade style (3, 33, 4 or 44) won before the fallback tiers. */
    Smart,

    /**
     * No beat-matched winner: the A1 fallback candidate stands in — the constant-power cross-fade
     * over the last 2 s of the outgoing and the first 2 s of the incoming.
     */
    FallbackCrossfade,

    /**
     * No beat-matched winner and both BeatNet loudness curves describe a dead-air region: the
     * gapless variant (outgoing fades out over the last 0.3 s of dead air, incoming stays at 1).
     */
    FallbackDeadAir,
}

/**
 * The decision the iOS-27.2.1 chain made, next to the [SmartAutoMixPlan] shape the
 * controller already consumes. [styleId]/[styleName] are carried for logging/UI.
 *
 * A beat-matched decision carries its family, relationship and matched bars; the A1 fallback
 * candidate (see [CupertinoAutoMixSource.FallbackCrossfade] / [CupertinoAutoMixSource.FallbackDeadAir])
 * has no beat-matched family, keeps a 1x relationship and carries the catalog id/name of the
 * non-beat-matched style whose gain instructions its ramps match (1 "constant-power cross-fade",
 * 0 "Gapless").
 */
data class CupertinoAutoMixDecision(
    val plan: SmartAutoMixPlan,
    val styleId: Int,
    val styleName: String,
    /** The beat-matched strategy family; null for the A1 fallback candidate. */
    val family: StrategyFamily?,
    val relationship: Double,
    val matchedBars: Int,
    val score: Double,
    /** Which pass produced this decision; [CupertinoAutoMixSource.BeatMatched] by default. */
    val source: CupertinoAutoMixSource = CupertinoAutoMixSource.BeatMatched,
    /** Debug-only per-side provenance: struct=model/derived vocals=apple/model instr=ok/none. */
    val inputSummary: String = "",
    /** Debug-only: effective outgoing/incoming window ends in song-local ms. */
    val outgoingEndMs: Long = 0L,
    val incomingEndMs: Long = 0L,
) {
    /** True when the A1 fallback candidate (cross-fade or dead-air/gapless) produced this plan. */
    val fallback: Boolean
        get() = source == CupertinoAutoMixSource.FallbackCrossfade ||
            source == CupertinoAutoMixSource.FallbackDeadAir
}

/**
 * Bridges am-client's analysis to the cupertino-mix decision layer.
 *
 * What comes from where:
 *  - beats / downbeats / bpm: Apple's audio-analysis when it answered (whole song), otherwise the
 *    local BeatNet window; either way the times are already song-local.
 *  - key -> tonalityTag, bpm beginning/ending -> tempo segments; vocal activity: Apple's
 *    audio-analysis vocalActivity first, otherwise (when it is missing) the InstrumentActivity
 *    model's significant-vocal intervals (strength rank 3), for leadingVocals and the vocal
 *    crossing regions.
 *  - phrases / sections: not in Apple's public analysis, so they are derived on a bar grid
 *    (8-bar phrases, 16-bar sections) and the section starts also mark Downbeat.sectionBoundary,
 *    which is what the lastSection candidate grids anchor on.
 *  - loudness: the BeatNet 50 fps loudnessDb curves (last 32 s outgoing / first 32 s incoming)
 *    feed the trailingLoudnessRatio provider, the outgoing loudness gate and the A1 dead-air
 *    scan; the structure scan's whole-song coarse curve (AutoMixLoudnessCurve) takes precedence
 *    when it ran (A12).
 *  - genres: Apple catalog genre ids; without them no beat-matched family matches and [plan]
 *    declines. [planWithFallback] then hands the pair to the A1 fallback candidate; the legacy
 *    MeloX planner still takes over when even that cannot run (either track shorter than 2 s).
 */
object CupertinoAutoMixBridge {
    private const val TAG = "CupertinoAutoMixBridge"
    /** Fallback beats-per-bar when the beat/bar grid is unusable. */
    private const val DEFAULT_BEATS_PER_BAR = 4
    private const val PHRASE_BARS = 8
    // Eight-bar derived sections: the native incoming grids need a section boundary in the first
    // ten bars (last-section families, TahoePlanner27.incomingCandidatesLastSection) and one at
    // or after bar 16 (am_apple_incoming_end_downbeats drops the first section before bar 16).
    private const val SECTION_BARS = 8
    private const val SIGNAL_FRAMES_PER_SECOND = 50.0
    private const val MIN_RATE = 0.5
    private const val MAX_RATE = 2.0

    /** preferred_step of am_apple_build_beat_matched_steps / the smoke vectors. */
    private const val RATE_STEP_SECONDS = 0.5

    /** Strength rank for an InstrumentActivity significant-vocal interval: 3 = "high". */
    private const val MODEL_VOCAL_STRENGTH = 3

    // A1 fallback: the native fallback candidate is not one of the 27.2.1 beat-matched styles. Its
    // gain ramps (ease-in-0.5 1 -> 0 / ease-out-0.5 0 -> 1, tags 0 / 64) are exactly what catalog
    // style 1 "constant-power cross-fade" renders over the same regions, and the dead-air ramps
    // (outgoing placement [1.0, -0.3]..[1.0], incoming [0.0]..[0.0, +0.3]) are catalog style 0
    // "Gapless". Those ids/names are carried for logs/UI; no beat-matched family applies.
    private const val FALLBACK_STYLE_ID = 1
    private const val FALLBACK_STYLE_NAME = "constant-power cross-fade"
    private const val DEAD_AIR_STYLE_ID = 0
    private const val DEAD_AIR_STYLE_NAME = "Gapless"

    // 25A354 lower-policy base scores (TahoeLowerPolicyScore): dead air outranks the plain fallback
    // (25G83 outer order Beat -> Smart -> DeadAir -> Fallback). The score is
    // base + 0.001 * (leadEnd - followEnd) evaluated on the algorithm's own styling regions
    // (TahoeLowerPolicyScore 5-14; TransitionDiagnostics 479-481 and 5442-5445).
    private const val FALLBACK_POLICY_SCORE = 1.0
    private const val DEAD_AIR_POLICY_SCORE = 2.0
    private const val LOWER_POLICY_ENDPOINT_WEIGHT = 0.001

    // Dead-air selection mirrors the target policy: any positive-length regions returned by
    // am_apple_dead_air_regions are a valid DeadAir candidate and DeadAir precedes Fallback in
    // the outer order (TahoeTransitionStrategy.OUTER_ORDER; TahoeTransitionPlans.deadAir only
    // requires leadEnd > leadStart and followEnd > followStart). There is no 0.3 s minimum.
    // (The app controller still floors every planned transition to 300 ms when executed.)

    /** Native render sampling period (LaneExpander.DEFAULT_SAMPLE_PERIOD_SECONDS). */
    private const val GAIN_SAMPLE_SECONDS = 0.02

    fun plan(
        outgoing: CupertinoTrack,
        incoming: CupertinoTrack,
        catalog: StyleCatalog,
        core: PlannerCore = PlannerCore.CORE27,
        currentOutgoingPositionMs: Long? = null,
    ): CupertinoAutoMixDecision? {
        if (outgoing.durationMs <= 1_000L || incoming.durationMs <= 1_000L) {
            Timber.tag(TAG).d(
                "cupertino decline: track too short out=" + outgoing.durationMs + " in=" + incoming.durationMs,
            )
            return null
        }
        // 27.2.1 transition-complexity downgrade: both items not subscription -> .fallback
        // (oslog "Transition complexity downgraded to .fallback ..."). Only Apple catalog
        // (subscription) tracks carry Apple analysis/genres here, so a pair with a side missing
        // them cannot enter the beat-matched families and planWithFallback drops to the A1
        // fallback - the same observable outcome for our library (approximation: native allows a
        // mixed subscription/non-subscription pair, we treat any non-Apple side as fallback-only).
        // 25G83 recipe planning has no genre gate (TahoeBeatRecipeScoring takes no genres);
        // only the 26B131 TahoePlanner27 families require genres on both sides.
        if (core == PlannerCore.CORE27 &&
            (outgoing.genreIds.isEmpty() || incoming.genreIds.isEmpty())
        ) {
            Timber.tag(TAG).d(
                "cupertino decline: genres out=" + outgoing.genreIds.size + " in=" + incoming.genreIds.size,
            )
            return null
        }
        val outgoingInfo = transitionInfo(outgoing)
        val incomingInfo = transitionInfo(incoming)
        if (outgoingInfo.downbeatList.size < 2 || incomingInfo.downbeatList.size < 2) {
            Timber.tag(TAG).d(
                "cupertino decline: downbeats out=" + outgoingInfo.downbeatList.size +
                    " in=" + incomingInfo.downbeatList.size + " beats=" + outgoingInfo.beats.size +
                    "/" + incomingInfo.beats.size + " apple=" + (outgoing.apple != null) +
                    "/" + (incoming.apple != null) + " " + inputSummary(outgoing, incoming),
            )
            return null
        }

        val planner = AutoMixPlanner(
            catalog = catalog,
            loudness = loudnessProvider(outgoing, incoming),
            core = core,
        )
        val input = PlannerInput(
            outgoing = outgoingInfo,
            incoming = incomingInfo,
            outgoingGenres = outgoing.genreIds,
            incomingGenres = incoming.genreIds,
            tonalityTag = tonalityTag(outgoing.apple, incoming.apple),
            leadMelodicness = outgoing.apple?.melodicness,
            followMelodicness = incoming.apple?.melodicness,
            leadMusicKnown = outgoing.apple != null,
            followMusicKnown = incoming.apple != null,
            leadVocalMapKnown = outgoing.apple != null || instrumentOf(outgoing) != null,
            followVocalMapKnown = incoming.apple != null || instrumentOf(incoming) != null,
            leadingVocals = leadingVocals(incoming, incomingInfo),
            leadVocals = vocalRegions(outgoing),
            followVocals = vocalRegions(incoming),
            // 26B131 TahoePlanner27 passes max(0, current) + 10.5 s as its minimum outgoing
            // start; 25G83 only requires the candidate at/after the current position.
            minOutgoingStart = currentOutgoingPositionMs?.let {
                val now = it.coerceAtLeast(0L) / 1_000.0
                now + if (core == PlannerCore.CORE27) 10.5 else 0.0
            } ?: 0.0,
        )
        val diagnostics = ArrayList<String>()
        var decision = planner.plan(input, diagnostics)
        if (decision == null) {
            Timber.tag(TAG).d(
                "cupertino decline: planner " + diagnostics.joinToString(" | ") +
                    " " + inputSummary(outgoing, incoming),
            )
            return null
        }
        // Field-debug dump: the winning style's candidate grid and the effective windows the
        // planner picked (after trim/shift), so a device log can be replayed offline.
        val gridFamily = decision.family
        if (gridFamily != null) {
            val recipeBars = RecipeBars.forStyle(decision.styleId, catalog, core)
            Timber.tag(TAG).d(
                "cupertino grid: style=" + decision.styleId +
                    " out=[" + candidateSummary(planner.generateCandidates(outgoingInfo, gridFamily, recipeBars, false)) + "]" +
                    " in=[" + candidateSummary(planner.generateCandidates(incomingInfo, gridFamily, recipeBars, true)) + "]" +
                    " effOut=[" + candidateSummary(listOf(decision.outgoing)) + "]" +
                    " effIn=[" + candidateSummary(listOf(decision.incoming)) + "]",
            )
        }
        val rates = tempoRideRates(
            outgoingIntervals = beatIntervals(outgoingInfo, decision.outgoing.startSec, decision.outgoing.endSec),
            incomingIntervals = beatIntervals(incomingInfo, decision.incoming.startSec, decision.incoming.endSec),
            outgoingSpan = decision.outgoing.endSec - decision.outgoing.startSec,
            incomingSpan = decision.incoming.endSec - decision.incoming.startSec,
            incomingStartSec = decision.incoming.startSec,
            incomingEndSec = decision.incoming.endSec,
            multiplier = decision.relationship
        )
        val summary = inputSummary(outgoing, incoming)
        // Style scalars (bpm / beat_length / dynamic_beat_length) resolve against the lane's own
        // region tempo, not the whole-song average: TahoePlanner27.resolveLane computes
        // bpm = rint(120 * beatCount / regionSpan) * 0.5 and dynamic_beat_length = 60 / (bpm > 120
        // ? bpm * 0.5 : bpm) (Hiphop Delay uses half tempo above 120). The engine resolves these
        // through MappedAutomationValue at schedule time (DefaultSteppedTransitionScheduler).
        val outgoingStyleBpm = nativeRegionBpm(
            outgoingInfo, decision.outgoing.startSec, decision.outgoing.endSec, decision.outgoingBpm,
        )
        val incomingStyleBpm = nativeRegionBpm(
            incomingInfo, decision.incoming.startSec, decision.incoming.endSec, decision.incomingBpm,
        )
        return toDecision(decision, catalog.byId(decision.styleId), rates, outgoingStyleBpm, incomingStyleBpm)
            .copy(inputSummary = summary)
    }

    /**
     * The A1 ordering at the bridge: a beat-matched winner when [plan] finds one, otherwise the
     * native fallback candidate from [AutoMixPlanner.fallbackPlan] (the same "beat-matched first,
     * fallback when it declines" order AutoMixPlanner.planWithFallback models).
     *
     * Returns null only when neither pass can plan the pair: no beat-matched winner and the
     * fallback declined too, which happens when either track is shorter than the 2 s fallback
     * window. The caller then keeps its legacy MeloX planner as a last resort.
     */
    fun planWithFallback(
        outgoing: CupertinoTrack,
        incoming: CupertinoTrack,
        catalog: StyleCatalog,
        core: PlannerCore = PlannerCore.CORE27,
        currentOutgoingPositionMs: Long? = null,
    ): CupertinoAutoMixDecision? =
        plan(outgoing, incoming, catalog, core, currentOutgoingPositionMs)
            ?: smartDecision(outgoing, incoming, catalog, currentOutgoingPositionMs)
            ?: fallbackDecision(outgoing, incoming, catalog, currentOutgoingPositionMs)

    /**
     * Section intervals between consecutive markers (no final tail), as the Smart provider needs.
     *
     * With real flexml events this is the target TahoeFlexEvent.songStructure sections view:
     * intervals between consecutive raw scale-3 markers. Keeping the raw path explicit matters
     * because a two-marker stream has one valid section interval, which the starts-based
     * fallback below would drop. Without real flex events the existing start-interval
     * reconstruction is preserved.
     */
    private fun smartSections(info: TransitionInfo): TransitionInfo {
        if (info.flexEvents.isNotEmpty()) {
            return info.copy(sections = flexSectionIntervals(info.flexEvents))
        }
        val starts = info.sections.map { it.startTime }.filter { it.isFinite() }.distinct().sorted()
        if (starts.size < 2) return info.copy(sections = emptyList())
        val intervals = starts.zipWithNext().mapIndexed { index, (start, end) ->
            Section(start, end, index)
        }
        return info.copy(sections = intervals)
    }

    /**
     * Smart crossfade decision: the 25G83 styles 3/33 (overlap, optional reverb tail) and 4/44
     * (ease-in ring-out, optional reverb tail), selected before DeadAir/Fallback. The regions are
     * built from the last outgoing section's stable tail and the first incoming section's
     * non-silent/rhythmic start; the incoming lane starts silent for 4/44 and both lanes overlap
     * at unity for 3/33, exactly like TahoeSmartCrossFade / TahoeNativeWindowBridge.
     */
    private fun smartDecision(
        outgoing: CupertinoTrack,
        incoming: CupertinoTrack,
        catalog: StyleCatalog,
        currentOutgoingPositionMs: Long?,
    ): CupertinoAutoMixDecision? {
        if (outgoing.durationMs <= 1_000L || incoming.durationMs <= 1_000L) return null
        // Tahoe Smart uses the intervals between consecutive section markers (the last marker
        // ends the last section); our TransitionInfo sections normally extend the final section
        // to the track end for candidate grids. Rebuild the marker intervals for Smart so the
        // last outgoing section ends at the last marker, exactly as TahoeFlexEvent.songStructure.
        val outgoingInfo = smartSections(transitionInfo(outgoing))
        val incomingInfo = smartSections(transitionInfo(incoming))
        if (outgoingInfo.sections.isEmpty() || incomingInfo.sections.isEmpty()) {
            Timber.tag(TAG).d("cupertino smart decline: no sections")
            return null
        }
        val outgoingLoudness = songLoudnessSamples(outgoing)
        val incomingLoudness = songLoudnessSamples(incoming)
        if (outgoingLoudness.isNullOrEmpty() || incomingLoudness.isNullOrEmpty()) {
            Timber.tag(TAG).d("cupertino smart decline: no loudness map")
            return null
        }
        val smart = SmartCrossFadePlanner.plan(
            outgoing = outgoingInfo,
            outgoingLoudness = outgoingLoudness,
            outgoingDurationSeconds = outgoing.durationMs / 1_000.0,
            incoming = incomingInfo,
            incomingLoudness = incomingLoudness,
            incomingDurationSeconds = incoming.durationMs / 1_000.0,
            currentOutgoingPositionSeconds = currentOutgoingPositionMs?.let { it / 1_000.0 },
            lateToEarly = true,
            observedOutgoingDurationSeconds = outgoing.observedAssetDurationMs?.let { it / 1_000.0 },
            observedIncomingDurationSeconds = incoming.observedAssetDurationMs?.let { it / 1_000.0 },
        )
        if (smart == null) {
            Timber.tag(TAG).d("cupertino smart decline: " + inputSummary(outgoing, incoming))
            return null
        }
        val style = catalog.byId(smart.styleId) ?: return null
        val duration = smart.regions.outgoingEnd - smart.regions.outgoingStart
        if (!(duration > 0.0)) return null
        val outgoingStyleBpm = nativeRegionBpm(
            outgoingInfo, smart.regions.outgoingStart, smart.regions.outgoingEnd, outgoingInfo.averageTempo,
        )
        val incomingStyleBpm = nativeRegionBpm(
            incomingInfo, smart.regions.incomingStart, smart.regions.incomingEnd, incomingInfo.averageTempo,
        )
        val render = styleRender(
            style,
            smart.regions.outgoingStart,
            smart.regions.outgoingEnd,
            smart.regions.incomingStart,
            smart.regions.incomingEnd,
            duration,
            outgoingStyleBpm,
            incomingStyleBpm,
        )
        val gains = smartStyleGains(smart.styleId, duration)
        val summary = inputSummary(outgoing, incoming)
        Timber.tag(TAG).d(
            "cupertino smart plan: style=" + smart.styleId + " (" + style.name + ") score=" +
                smart.score + " outgoingStartMs=" + (smart.regions.outgoingStart * 1_000).roundToLong() +
                " incomingStartMs=" + (smart.regions.incomingStart * 1_000).roundToLong() +
                " durationMs=" + (duration * 1_000).roundToLong() + " tag=" + smart.incomingTag +
                " nonSilent=" + smart.outgoingNonSilentSeconds + " " + summary,
        )
        return CupertinoAutoMixDecision(
            plan = SmartAutoMixPlan(
                outgoingStartMs = (smart.regions.outgoingStart * 1_000).roundToLong(),
                incomingStartMs = (smart.regions.incomingStart * 1_000).roundToLong(),
                durationMs = (duration * 1_000).roundToLong(),
                incomingSpanMs = ((smart.regions.incomingEnd - smart.regions.incomingStart) * 1_000).roundToLong(),
                outgoingEndRate = 1f,
                incomingStartRate = 1f,
                confidence = smart.score,
                styleId = smart.styleId,
                styleName = style.name,
                styleGains = gains,
                styleFilters = render?.filters,
                rateRampStart = 0f,
                rateRampEnd = 1f,
                styleEffects = smartStyleEffects(smart.styleId, render?.effects),
                outgoingRateLane = null,
                incomingRateLane = null,
            ),
            styleId = smart.styleId,
            styleName = style.name,
            family = null,
            relationship = 1.0,
            matchedBars = 0,
            score = smart.score,
            source = CupertinoAutoMixSource.Smart,
            inputSummary = summary,
            outgoingEndMs = (smart.regions.outgoingEnd * 1_000).roundToLong(),
            incomingEndMs = (smart.regions.incomingEnd * 1_000).roundToLong(),
        )
    }

    /**
     * Smart gain envelope. Tahoe's Smart path keeps the outgoing lane at unity for the whole
     * overlap (the outgoing only stops at the region end); style 3/33 also keeps incoming at unity,
     * while style 4/44 rings the incoming in over the first 2 s with the target bridge's linear
     * 0 -> 1 interpolation of the out_gain SmartAutomation. A style gain envelope is always
     * supplied so AutoMixController does not fall back to its equal-power crossfade for Smart
     * plans.
     */
    private fun smartStyleGains(styleId: Int, durationSeconds: Double): AutoMixStyleGains {
        val points = ArrayList<DualLaneMixPoint>()
        val step = GAIN_SAMPLE_SECONDS
        var time = 0.0
        while (time < durationSeconds - 1e-9) {
            points.add(DualLaneMixPoint(time, 1.0, smartIncomingGain(styleId, time)))
            time += step
        }
        points.add(DualLaneMixPoint(durationSeconds, 1.0, smartIncomingGain(styleId, durationSeconds)))
        return AutoMixStyleGains(points = points, usesOutgoing = true, usesIncoming = true)
    }

    private fun smartIncomingGain(styleId: Int, elapsedSeconds: Double): Double {
        if (styleId != 4 && styleId != 44) return 1.0
        // Target TahoeNativeWindowBridge.gain (SMART, lane 1) interpolates the out_gain
        // SmartAutomation linearly over its 2 s incoming window:
        // clamp(first + (last - first) * x). The catalog curve tag 64 is not applied by the
        // bridge; the ring-in is a linear 0 -> 1 ramp over 2 s.
        return (elapsedSeconds / 2.0).coerceIn(0.0, 1.0)
    }

    /**
     * A1 fallback candidate for a pair the beat-matched chain declined. Everything geometric comes
     * from the pure FallbackStyle functions through [AutoMixPlanner.fallbackPlan]:
     *
     *  - DeadAir/gapless (catalog style 0): when BOTH song loudness curves are present (the native
     *    DeadAir prerequisite is leadLoudness && followLoudness; whole-song curve from the
     *    structure scan when it ran, otherwise the BeatNet 50 fps window) and the dead-air regions
     *    from FallbackStyle.deadAirRegions have positive length, the transition runs over those
     *    regions: outgoing fades 1 -> 0 (tag 0) over the last 0.3 s of dead air (clamped to the
     *    region), incoming holds 1 (tag 64) for its first 0.3 s. Target DeadAir precedes Fallback
     *    and has no minimum region length (TahoeTransitionStrategy.OUTER_ORDER;
     *    TahoeTransitionPlans.deadAir), so dead air wins whenever it yields positive regions.
     *  - Fallback cross-fade (catalog style 1): otherwise the last 2 s of the outgoing cross-fade
     *    with the first 2 s of the incoming (1 -> 0 tag 0 / 0 -> 1 tag 64 over the whole window).
     *    Target fallbackCandidateDurations -> am_apple_fallback_duration sizes this candidate from
     *    the observed asset duration when known, otherwise catalog; DeadAir regions keep the
     *    catalog durations because probeLoudnessRegions passes leadMs/followMs.
     *  - Placement: both lower algorithms are published through target candidateBounds
     *    (TahoePolicyRequest): the observed outgoing asset duration (catalog fallback when absent)
     *    must contain the current position, the region must not start before it, and the incoming
     *    end must fit the observed incoming asset duration when that is known.
     *  - Score: TahoeLowerPolicyScore = base (DeadAir 2.0, Fallback 1.0) + 0.001 * (leadEnd -
     *    followEnd) on the algorithm's own regions.
     *
     * Mapping onto [SmartAutoMixPlan]: the regions become outgoingStartMs/incomingStartMs, the
     * outgoing region length becomes durationMs, and the FallbackStyle gain ramps become
     * [AutoMixStyleGains] sampled at the native 0.02 s render period on both lanes (so the
     * controller's deck.volume envelope uses the native ramps instead of the generic fadeCurve).
     * No tempo ride (rates stay 1x, no rate lanes) and no filters/effects: styles 0/1 carry only
     * RECEIVE_MIXER out_gain instructions.
     */
    private fun fallbackDecision(
        outgoing: CupertinoTrack,
        incoming: CupertinoTrack,
        catalog: StyleCatalog,
        currentOutgoingPositionMs: Long? = null,
    ): CupertinoAutoMixDecision? {
        val catalogOutgoingSeconds = outgoing.durationMs / 1000.0
        val catalogIncomingSeconds = incoming.durationMs / 1000.0
        val observedOutgoingSeconds = outgoing.observedAssetDurationMs
            ?.takeIf { it > 0L }?.let { it / 1_000.0 }
        val observedIncomingSeconds = incoming.observedAssetDurationMs
            ?.takeIf { it > 0L }?.let { it / 1_000.0 }
        // Target fallbackCandidateDurations -> am_apple_fallback_duration: observed asset when
        // known and positive, else catalog. DeadAir keeps the catalog durations separately.
        val outgoingSeconds = FallbackStyle.fallbackDuration(
            catalogOutgoingSeconds, observedOutgoingSeconds ?: 0.0, observedOutgoingSeconds != null
        )
        val incomingSeconds = FallbackStyle.fallbackDuration(
            catalogIncomingSeconds, observedIncomingSeconds ?: 0.0, observedIncomingSeconds != null
        )
        val outgoingLoudness = songLoudnessSamples(outgoing)
        val incomingLoudness = songLoudnessSamples(incoming)
        // Dead air is a pair property: both target loudness maps must be present. Target
        // probeLoudnessRegions calls deadAirRegions(leadMap, leadMs, followMap, followMs) with the
        // catalog milliseconds (not the observed asset durations), and DeadAir/Fallback are
        // independent providers.
        val pairLoudness = !outgoingLoudness.isNullOrEmpty() && !incomingLoudness.isNullOrEmpty()
        val deadAir = if (pairLoudness &&
            catalogOutgoingSeconds.isFinite() && catalogOutgoingSeconds > 0.0 &&
            catalogIncomingSeconds.isFinite() && catalogIncomingSeconds > 0.0
        ) {
            FallbackStyle.deadAirRegions(
                outgoingLoudness.orEmpty(), catalogOutgoingSeconds,
                incomingLoudness.orEmpty(), catalogIncomingSeconds
            )
        } else {
            null
        }
        val gapless = deadAir?.let { FallbackStyle.gaplessGainRamps(it) }
        // TahoeTransitionPlans.deadAir accepts any positive regions; target DeadAir has no minimum
        // length and precedes Fallback in OUTER_ORDER, so short dead-air regions still select it.
        val deadAirChoice = if (
            deadAir != null && gapless != null && gapless.size == 2 &&
            deadAir.outgoing.end > deadAir.outgoing.start &&
            deadAir.incoming.end > deadAir.incoming.start
        ) {
            deadAir to gapless
        } else {
            null
        }
        // Fallback cross-fade candidate: target fallbackCandidateDurations -> am_apple_fallback_duration
        // (observed asset when known, else catalog) and fallbackRegions require both sides >= 2 s.
        val planner = AutoMixPlanner(catalog = catalog)
        val input = PlannerInput(
            outgoing = TransitionInfo(expectedStereoDuration = catalogOutgoingSeconds),
            incoming = TransitionInfo(expectedStereoDuration = catalogIncomingSeconds),
        )
        val fallback = if (outgoingSeconds >= 2.0 && incomingSeconds >= 2.0) {
            planner.fallbackPlan(
                input = input,
                leadSeconds = outgoingSeconds,
                followSeconds = incomingSeconds,
            )
        } else {
            null
        }
        // Target publishes DeadAir and Fallback as separate providers (publishPolicyCandidates
        // filters each by candidateBounds). DeadAir wins by outer order when its own candidate is
        // eligible; if its placement is INELIGIBLE, Fallback can still be selected.
        val deadAirCandidate = if (deadAirChoice != null) {
            val regions = deadAirChoice.first
            LowerPolicyCandidate(
                outgoingRegion = regions.outgoing,
                incomingRegion = regions.incoming,
                ramps = deadAirChoice.second,
                styleId = DEAD_AIR_STYLE_ID,
                styleName = catalog.byId(DEAD_AIR_STYLE_ID)?.name ?: DEAD_AIR_STYLE_NAME,
                source = CupertinoAutoMixSource.FallbackDeadAir,
                score = DEAD_AIR_POLICY_SCORE + LOWER_POLICY_ENDPOINT_WEIGHT *
                    (regions.outgoing.end - regions.incoming.end),
            )
        } else {
            null
        }
        val fallbackCandidate = if (fallback != null) {
            LowerPolicyCandidate(
                outgoingRegion = fallback.regions.outgoing,
                incomingRegion = fallback.regions.incoming,
                ramps = fallback.crossfadeGains,
                styleId = FALLBACK_STYLE_ID,
                styleName = catalog.byId(FALLBACK_STYLE_ID)?.name ?: FALLBACK_STYLE_NAME,
                source = CupertinoAutoMixSource.FallbackCrossfade,
                score = FALLBACK_POLICY_SCORE + LOWER_POLICY_ENDPOINT_WEIGHT *
                    (fallback.regions.outgoing.end - fallback.regions.incoming.end),
            )
        } else {
            null
        }
        val chosen = listOfNotNull(deadAirCandidate, fallbackCandidate).firstOrNull { candidate ->
            candidate.ramps.size == 2 &&
                candidate.outgoingRegion.end > candidate.outgoingRegion.start &&
                candidate.incomingRegion.end > candidate.incomingRegion.start &&
                lowerPolicyPlacementAllowed(
                    outgoingRegion = candidate.outgoingRegion,
                    incomingRegion = candidate.incomingRegion,
                    currentOutgoingPositionMs = currentOutgoingPositionMs,
                    catalogOutgoingSeconds = catalogOutgoingSeconds,
                    observedOutgoingSeconds = observedOutgoingSeconds,
                    observedIncomingSeconds = observedIncomingSeconds,
                )
        } ?: return null
        val outgoingRegion = chosen.outgoingRegion
        val incomingRegion = chosen.incomingRegion
        val ramps = chosen.ramps
        val styleId = chosen.styleId
        val styleName = chosen.styleName
        val source = chosen.source
        val score = chosen.score
        val outgoingSpan = outgoingRegion.end - outgoingRegion.start
        val incomingSpan = incomingRegion.end - incomingRegion.start
        return CupertinoAutoMixDecision(
            plan = SmartAutoMixPlan(
                // Round rather than truncate: the 50 fps song grid (0.02 s steps) is not exact
                // in binary floating point, and 4.02 * 1000 truncates to 4019 ms.
                outgoingStartMs = (outgoingRegion.start * 1_000).roundToLong(),
                incomingStartMs = (incomingRegion.start * 1_000).roundToLong(),
                durationMs = (outgoingSpan * 1_000).roundToLong(),
                // The fallback gain ramps are authored on the transition clock (elapsed within
                // each region), so they keep progress-based sampling: incomingSpanMs stays 0.
                outgoingEndRate = 1f,
                incomingStartRate = 1f,
                confidence = score,
                styleId = styleId,
                styleName = styleName,
                styleGains = lowerPolicyGains(styleId, outgoingRegion, incomingRegion, ramps),
                styleFilters = null,
                rateRampStart = 0f,
                rateRampEnd = 1f,
                styleEffects = null,
                outgoingRateLane = null,
                incomingRateLane = null,
            ),
            styleId = styleId,
            styleName = styleName,
            family = null,
            relationship = 1.0,
            matchedBars = 0,
            score = score,
            source = source,
            inputSummary = inputSummary(outgoing, incoming),
            outgoingEndMs = (outgoingRegion.end * 1_000).roundToLong(),
            incomingEndMs = (incomingRegion.end * 1_000).roundToLong(),
        )
    }

    /** One lower-policy candidate (DeadAir or Fallback) with its own regions, gains and score. */
    private data class LowerPolicyCandidate(
        val outgoingRegion: TimeSpan,
        val incomingRegion: TimeSpan,
        val ramps: List<FallbackGainRamp>,
        val styleId: Int,
        val styleName: String,
        val source: CupertinoAutoMixSource,
        val score: Double,
    )

    /**
     * Target TahoePolicyRequest.candidateBounds for the lower (DeadAir/Fallback) algorithms:
     * outgoingAfter validates the request (current inside the observed outgoing asset, catalog
     * duration when no asset is known) and requires region start/end >= current; incomingInSong
     * requires incomingEnd <= the observed incoming asset duration when that is known. The live
     * controller always supplies a current position and observed asset durations. Pure bridge
     * fixtures that provide neither a position nor an observed outgoing asset keep the legacy
     * lower-tier behaviour (no placement request), while a known asset duration with an unknown
     * position is UNKNOWN and rejected.
     */
    private fun lowerPolicyPlacementAllowed(
        outgoingRegion: TimeSpan,
        incomingRegion: TimeSpan,
        currentOutgoingPositionMs: Long?,
        catalogOutgoingSeconds: Double,
        observedOutgoingSeconds: Double?,
        observedIncomingSeconds: Double?,
    ): Boolean {
        val placementDuration = observedOutgoingSeconds ?: catalogOutgoingSeconds
        if (currentOutgoingPositionMs != null || observedOutgoingSeconds != null) {
            if (currentOutgoingPositionMs == null) return false
            val current = currentOutgoingPositionMs / 1_000.0
            if (!(current >= 0.0 && current <= placementDuration)) return false
            if (!(outgoingRegion.start >= current && outgoingRegion.end >= current)) return false
        }
        if (observedIncomingSeconds != null &&
            !(incomingRegion.end <= observedIncomingSeconds)
        ) {
            return false
        }
        return true
    }

    /**
     * The lower-policy gain envelope as transition-relative [AutoMixStyleGains], following the
     * target playback gain provider (TahoeNativeWindowBridge.gain, stage2 L97-115) rather than
     * only the raw gapless/fallback ramp values:
     *  - FallbackCrossfade (style 1): target returns raw equal-power cos/sin over the outgoing
     *    region window (angle = x * pi/2, lane 0 cos, lane 1 sin), not the sqrt tags of
     *    am_apple_fallback_gain_ramps (those remain the FallbackStyle model, used by the native
     *    fallbackGain helper).
     *  - FallbackDeadAir (style 0): target TahoeTransitionPlans.deadAir converts the gapless
     *    outgoing ramp (tag 0) and the constant incoming ramp into the shared linear GainRamp
     *    (TahoeTransitionPlans.java:29-36), so the outgoing fade is linear 1 -> 0 over the gapless
     *    window (last 0.3 s of the region, clamped by the placement) and the incoming holds 1.
     * Sampling at the native 0.02 s render period keeps the curves without a two-point shortcut;
     * the final point always lands on the transition end.
     */
    private fun lowerPolicyGains(
        styleId: Int,
        outgoingRegion: TimeSpan,
        incomingRegion: TimeSpan,
        ramps: List<FallbackGainRamp>,
    ): AutoMixStyleGains {
        val durationSeconds = outgoingRegion.end - outgoingRegion.start
        val linearOutgoing = linearGainRamp(ramps[0])
        val linearIncoming = linearGainRamp(ramps[1])
        fun point(elapsed: Double): DualLaneMixPoint {
            if (styleId == FALLBACK_STYLE_ID) {
                val x = if (durationSeconds > 0.0) (elapsed / durationSeconds).coerceIn(0.0, 1.0) else 1.0
                val angle = x * (PI / 2.0)
                return DualLaneMixPoint(elapsed, cos(angle), sin(angle))
            }
            return DualLaneMixPoint(
                timeSec = elapsed,
                outgoingGain = linearOutgoing.value(outgoingRegion.start + elapsed).coerceIn(0.0, 1.0),
                incomingGain = linearIncoming.value(incomingRegion.start + elapsed).coerceIn(0.0, 1.0),
            )
        }
        val points = ArrayList<DualLaneMixPoint>()
        var elapsed = 0.0
        while (elapsed < durationSeconds - 1e-9) {
            points.add(point(elapsed))
            elapsed += GAIN_SAMPLE_SECONDS
        }
        points.add(point(durationSeconds))
        return AutoMixStyleGains(points = points, usesOutgoing = true, usesIncoming = true)
    }

    /** Tag 128 is Apple's linear automation curve (the tag-0/64 curves are dropped by target
     *  TahoeTransitionPlans.gain, which models the shared plan GainRamp as linear). */
    private fun linearGainRamp(ramp: FallbackGainRamp): FallbackGainRamp =
        FallbackGainRamp(ramp.startValue, ramp.endValue, ramp.startTime, ramp.endTime, 128)

    /**
     * Tempo-ride rates, ported from am_apple_beat_matched_rates (tempo_relationship.c:309 and
     * now shared with the rate schedule in RateSchedule.beatMatchedRates). The native ramp is
     * Apple's continuous automation curve tag 128, i.e. linear (ramp-reverse finding).
     */
    internal fun tempoRideRates(
        outgoingIntervals: Double,
        incomingIntervals: Double,
        outgoingSpan: Double,
        incomingSpan: Double,
        incomingStartSec: Double,
        incomingEndSec: Double,
        multiplier: Double
    ): Pair<Double, Double> {
        val relationshipIndex = when {
            multiplier < 1.0 -> 0
            multiplier > 1.0 -> 2
            else -> 1
        }
        val rates = RateSchedule.beatMatchedRates(
            outgoingStart = 0.0,
            outgoingEnd = outgoingSpan,
            incomingStart = incomingStartSec,
            incomingEnd = incomingEndSec,
            outgoingIntervals = outgoingIntervals,
            incomingIntervals = incomingIntervals,
            relationshipIndex = relationshipIndex
        ) ?: return 1.0 to 1.0
        return rates.outgoingEnd to rates.incomingStart
    }

    /**
     * Beat intervals inside a candidate region. am_apple_beat_matched_rates receives the
     * candidate's full event-ordinal span (lastBeat - firstBeat); this model counts the beats
     * that fall inside [startSec, endSec), falling back to the average tempo when the analysis
     * carries no beat grid.
     */
    private fun beatIntervals(info: TransitionInfo, startSec: Double, endSec: Double): Double {
        if (!(endSec > startSec)) return 0.0
        val count = info.beats.count { it.time >= startSec - 1e-9 && it.time < endSec - 1e-9 }
        if (count > 0) return count.toDouble()
        val bpm = if (info.averageTempo > 0.0 && info.averageTempo.isFinite()) info.averageTempo else 120.0
        val beatsPerBar = info.beatsPerBar.coerceAtLeast(1)
        val barSeconds = 60.0 / bpm * beatsPerBar
        return (endSec - startSec) / barSeconds * beatsPerBar
    }

    /** Builds the song structure the planner consumes. */
    internal fun transitionInfo(track: CupertinoTrack): TransitionInfo {
        val durationSeconds = track.durationMs / 1000.0
        val apple = track.apple
        val flexMarkers = apple?.flexEvents.orEmpty().map {
            FlexMarker(it.time, it.scale, it.amplitude)
        }
        val appleGrid = apple != null && apple.beatsMs.isNotEmpty()
        val beatsMs = (if (appleGrid) apple!!.beatsMs else track.analysis.beatsMs).toList()
        if (beatsMs.isEmpty() && flexMarkers.isEmpty()) return TransitionInfo()
        val barsMs = (if (appleGrid && apple!!.barsMs.isNotEmpty()) apple.barsMs else track.analysis.downbeatsMs).toList()

        val structure = track.structure
        val modelSections = structure?.sections.orEmpty().filter { it.isFinite() && it >= 0.0 }
        val downbeats = if (flexMarkers.isNotEmpty()) {
            // Real flexml videoEvents: target TahoeFlexEvent.downbeats(events), the same snapped
            // phrase-grid view TransitionInfo.downbeatList and FlexEvents expose. The raw
            // flexEvents list stays untouched for Smart's incomingRhythmicStart scan.
            snappedFlexDownbeats(flexMarkers)
        } else {
            val sectionStarts = sectionStartBars(barsMs)
            val boundaryBars = if (modelSections.isNotEmpty()) {
                // TahoeFlexEvent.snapSectionsToPhraseGrid: raw section markers snap to the nearest
                // four-bar phrase-grid downbeat (tie goes to the later one) and are deduplicated;
                // replaces the earlier "nearest downbeat within 1 s, drop otherwise" rule.
                phraseGridBoundaryBars(barsMs, modelSections)
            } else {
                sectionStarts
            }
            barsMs.mapIndexed { index, ms ->
                Downbeat(
                    time = ms / 1000.0,
                    barIndex = index,
                    sectionBoundary = boundaryBars.contains(index),
                )
            }
        }
        val beats = beatsMs.mapIndexed { index, ms -> Beat(time = ms / 1000.0, index = index) }
        val bpm = if (appleGrid) apple!!.bpm else track.analysis.bpm
        val modelPhrases = structure?.phrases.orEmpty().filter { it.isFinite() && it >= 0.0 }
        // Target tempo segments come from consecutive non-short flex events. Only fall back to
        // the bpmBeginning/bpmEnding two-segment approximation when no real flex data exists.
        val resolvedTempoSegments = if (flexMarkers.isNotEmpty()) {
            flexTempoSegments(flexMarkers).orEmpty()
        } else {
            tempoSegments(apple, durationSeconds, bpm)
        }
        val resolvedStability = if (flexMarkers.isNotEmpty()) {
            resolvedTempoSegments.map { StableRange(startTime = it.startTime, endTime = it.endTime) }
        } else {
            beatStabilityMap(apple, durationSeconds, bpm)
        }
        return TransitionInfo(
            beats = beats,
            downbeats = downbeats,
            phrases = if (modelPhrases.isNotEmpty()) spansOf(modelPhrases, durationSeconds) { s, e, i -> Phrase(s, e, i) } else phrasesOf(barsMs, durationSeconds),
            // Target TahoeFlexEvent.songStructure.sections: intervals between consecutive raw
            // scale-3 markers, no final tail. The model/derived spans remain the fallback when
            // no real flexml payload is available.
            sections = when {
                flexMarkers.isNotEmpty() -> flexSectionIntervals(flexMarkers)
                modelSections.isNotEmpty() -> spansOf(modelSections, durationSeconds) { s, e, i -> Section(s, e, i) }
                else -> sectionsOf(barsMs, durationSeconds)
            },
            averageTempo = bpm,
            beatsPerBar = beatsPerBarOf(beatsMs, barsMs),
            expectedStereoDuration = durationSeconds,
            tempoSegments = resolvedTempoSegments,
            beatStabilityMap = resolvedStability,
            flexEvents = flexMarkers,
        )
    }

    /**
     * TahoeFlexEvent.stableRanges: the beat stability map the candidate builder runs its stable
     * suffix over comes from the song's tempo segments (each constant-tempo segment is one range).
     * Apple's analysis gives one bpm for the whole song, so this is one range over the full
     * duration; without an Apple grid the map stays empty and the planner keeps the nominal
     * window (documented deviation: the native candidate builder would yield no candidate).
     */
    private fun beatStabilityMap(
        apple: AppleAudioAnalysis?,
        durationSeconds: Double,
        bpm: Double
    ): List<StableRange> = tempoSegments(apple, durationSeconds, bpm).map { segment ->
        StableRange(startTime = segment.startTime, endTime = segment.endTime)
    }

    /**
     * Beats per bar from the analysis: Apple keeps bars as every N-th beat, so counting the beats
     * inside the first bar yields N (TahoeFlexEvent.firstTimeSignature counts beat events between
     * downbeats the same way). Falls back to 4 when the grid is unusable.
     */
    private fun beatsPerBarOf(beatsMs: List<Long>, barsMs: List<Long>): Int {
        if (barsMs.size < 2) return DEFAULT_BEATS_PER_BAR
        val from = barsMs[0]
        val to = barsMs[1]
        if (to <= from) return DEFAULT_BEATS_PER_BAR
        val count = beatsMs.count { it >= from && it < to }
        return if (count in 1..DEFAULT_BEATS_PER_BAR * 2) count else DEFAULT_BEATS_PER_BAR
    }

    /**
     * TahoeFlexEvent.snapSectionsToPhraseGrid (25G83 0x27ecb56d0 / 26B131 0x2b5e8bae8) applied to
     * the model's section times when no real flexml payload exists: first project each time to its
     * nearest downbeat (our raw marker approximation), then run the same shared phrase-grid snap
     * as the real-flex path (anchor at firstPhraseDownbeat, 1e-9 tie rule, strict dedupe).
     */
    private fun phraseGridBoundaryBars(barsMs: List<Long>, sectionTimes: List<Double>): Set<Int> {
        if (barsMs.isEmpty() || sectionTimes.isEmpty()) return emptySet()
        val rawBars = sectionTimes.map { start ->
            var best = 0
            var bestDelta = Double.MAX_VALUE
            for (index in barsMs.indices) {
                val delta = kotlin.math.abs(barsMs[index] / 1000.0 - start)
                if (delta < bestDelta) {
                    bestDelta = delta
                    best = index
                }
            }
            best
        }.toSet()
        val rawDownbeats = barsMs.mapIndexed { index, ms ->
            Downbeat(ms / 1000.0, index, sectionBoundary = rawBars.contains(index))
        }
        return snapSectionsToPhraseGrid(rawDownbeats)
            .filter { it.sectionBoundary }
            .map { it.barIndex }
            .toSet()
    }

    private fun candidateSummary(candidates: List<Candidate>): String =
        candidates.joinToString(" ") { c ->
            ((c.startSec * 10).roundToLong() / 10.0).toString() + "-" +
                ((c.endSec * 10).roundToLong() / 10.0).toString() + "s"
        }

    private fun sectionStartBars(barsMs: List<Long>): Set<Int> {
        if (barsMs.isEmpty()) return emptySet()
        val starts = HashSet<Int>()
        var index = 0
        while (index < barsMs.size) {
            starts.add(index)
            index += SECTION_BARS
        }
        return starts
    }

    /** Converts boundary start times into contiguous spans ending at the next boundary. */
    private inline fun <T> spansOf(
        times: List<Double>,
        durationSeconds: Double,
        build: (Double, Double, Int) -> T,
    ): List<T> {
        val sorted = times.sorted().distinct()
        return sorted.mapIndexed { index, start ->
            val end = sorted.getOrNull(index + 1) ?: durationSeconds
            build(start, maxOf(start, end), index)
        }
    }

    private fun phrasesOf(barsMs: List<Long>, durationSeconds: Double): List<Phrase> {
        if (barsMs.isEmpty()) return emptyList()
        val starts = ArrayList<Double>()
        var index = 0
        while (index < barsMs.size) {
            starts.add(barsMs[index] / 1000.0)
            index += PHRASE_BARS
        }
        return starts.mapIndexed { i, start ->
            val end = starts.getOrNull(i + 1) ?: durationSeconds
            Phrase(startTime = start, endTime = maxOf(start, end), index = i)
        }
    }

    private fun sectionsOf(barsMs: List<Long>, durationSeconds: Double): List<Section> {
        if (barsMs.isEmpty()) return emptyList()
        val starts = ArrayList<Double>()
        var index = 0
        while (index < barsMs.size) {
            starts.add(barsMs[index] / 1000.0)
            index += SECTION_BARS
        }
        return starts.mapIndexed { i, start ->
            val end = starts.getOrNull(i + 1) ?: durationSeconds
            Section(startTime = start, endTime = maxOf(start, end), index = i)
        }
    }

    private fun tempoSegments(apple: AppleAudioAnalysis?, durationSeconds: Double, bpm: Double): List<TempoSegment> {
        // Target always has a tempo segment map. Local/BeatNet tracks have no Apple bpm snapshots;
        // synthesize one full-song segment from the analysis BPM so the target stable-range
        // contract (empty ranges => no candidates) still has a real range.
        val beginning = apple?.bpmBeginning?.takeIf { it > 0.0 }
        val ending = apple?.bpmEnding?.takeIf { it > 0.0 }
        if (beginning == null || ending == null) {
            return if (bpm > 0.0 && bpm.isFinite() && durationSeconds > 0.0) {
                listOf(TempoSegment(0.0, durationSeconds, bpm))
            } else {
                emptyList()
            }
        }
        if (abs(beginning - ending) < 0.5) return listOf(TempoSegment(0.0, durationSeconds, bpm))
        val middle = durationSeconds * 0.5
        return listOf(
            TempoSegment(0.0, middle, beginning),
            TempoSegment(middle, durationSeconds, ending),
        )
    }

    /**
     * tonalityTag: > 0 eligible, 0 unresolved/missing music input, < 0 incompatible
     * (dig-tonality.md §4; 26B131 TransitionDiagnostics 4907-4910).
     *
     * Target computes the tag from `TahoeMusicalInput.eligibleWith`:
     *   `tag = leadMusic != null && followMusic != null
     *          ? (eligibleWith ? 1 : -1) : 0`
     * where `eligibleWith` is a non-incompatible key relationship OR melodicness outside the
     * inclusive [0.25, 1.0] band on either side, and a missing key is the ABSENT tonality
     * (relationship = incompatible) rather than an unresolved input. An unknown key string is
     * an unreadable `TahoeMusicalInput` and yields 0.
     */
    internal fun tonalityTag(outgoing: AppleAudioAnalysis?, incoming: AppleAudioAnalysis?): Int {
        if (outgoing == null || incoming == null) return 0
        val leadKey = outgoing.key
        val followKey = incoming.key
        val lead = tonalityOf(leadKey)
        val follow = tonalityOf(followKey)
        // Target TahoeMusicalInput.read returns null (unresolved -> tag 0) when a present key
        // string cannot be parsed; a missing key string is ABSENT tonality, not unresolved.
        if ((leadKey != null && lead == null) || (followKey != null && follow == null)) return 0
        val relationship = if (lead == null || follow == null) {
            TonalityCompatibility.INCOMPATIBLE
        } else {
            TonalityRules.relationship(lead, follow)
        }
        val eligible = relationship != TonalityCompatibility.INCOMPATIBLE ||
            melodicnessOutside(outgoing.melodicness) ||
            melodicnessOutside(incoming.melodicness)
        return if (eligible) 1 else -1
    }

    /** TahoeClassificationOverlap.styleNineEligibility: outside the inclusive [0.25, 1.0] band. */
    private fun melodicnessOutside(value: Double?): Boolean =
        value != null && (value < 0.25 || value > 1.0)

    internal fun tonalityOf(key: String?): Tonality? {
        val tokens = key?.replace('\u266f', '#')?.replace('\u266d', 'b')?.trim()?.split(Regex("\\s+"))
            ?: return null
        if (tokens.size != 2) return null
        val tonic = tonicOf(tokens[0]) ?: return null
        val mode = when (tokens[1].lowercase()) {
            "major" -> TonalityMode.MAJOR
            "minor" -> TonalityMode.MINOR
            else -> return null
        }
        return Tonality(tonic, mode)
    }

    private fun tonicOf(name: String): TonalityTonic? = when (name.trim().lowercase()) {
        "a" -> TonalityTonic.A
        "a#", "bb" -> TonalityTonic.B_FLAT
        "b" -> TonalityTonic.B
        "c" -> TonalityTonic.C
        "c#", "db" -> TonalityTonic.D_FLAT
        "d" -> TonalityTonic.D
        "d#", "eb" -> TonalityTonic.E_FLAT
        "e" -> TonalityTonic.E
        "f" -> TonalityTonic.F
        "f#", "gb" -> TonalityTonic.G_FLAT
        "g" -> TonalityTonic.G
        "g#", "ab" -> TonalityTonic.A_FLAT
        else -> null
    }

    /**
     * leadingVocals: a significant incoming vocal region starting at or before the reference
     * time. The native check uses the beat four beats before the candidate start; the planner
     * input carries one flag for the pair, so the first phrase boundary stands in.
     */
    internal fun leadingVocals(incoming: CupertinoTrack, info: TransitionInfo): Boolean {
        val regions = vocalRegions(incoming)
        if (regions.isEmpty()) return false
        val reference = info.firstPhraseStartTime ?: 0.0
        return LoudnessModel.leadingVocals(regions, reference)
    }

    /**
     * Vocal regions for one side of the pair. Apple's audio-analysis vocalActivity comes first;
     * only when it is empty (or the API did not answer) do the InstrumentActivity model's
     * significant-vocal intervals stand in. The model's rows are the raw activations of
     * [AutoMixInstrumentActivity]; a significant interval maps to strength rank 3 ("high"), the
     * lowest bucket [VocalActivityRegion.isSignificant] accepts. Note the model scan may cover
     * only the first part of the song when the structure scan was slow (see
     * BeatNetAutoMixAnalyzer.structure): that is the part the leading-vocal check reads, while a
     * crossing lookup past the scanned window behaves like "no vocal region" (sentinel 5).
     */
    internal fun vocalRegions(track: CupertinoTrack): List<VocalActivityRegion> {
        val apple = vocalRegions(track.apple)
        if (apple.isNotEmpty()) return apple
        val instrument = instrumentOf(track) ?: return emptyList()
        return instrument.vocalIntervals().map { interval ->
            VocalActivityRegion(
                start = interval.startSeconds,
                end = interval.endSeconds,
                strength = MODEL_VOCAL_STRENGTH,
            )
        }
    }

    private fun instrumentOf(track: CupertinoTrack): AutoMixInstrumentActivity? =
        track.instrument ?: track.structure?.instrument

    /** Field-log provenance for both sides: where structure, vocal regions and instrument rows came from. */
    internal fun inputSummary(outgoing: CupertinoTrack, incoming: CupertinoTrack): String {
        fun structureSource(track: CupertinoTrack): String =
            if (!track.structure?.sections.isNullOrEmpty()) "model" else "derived"
        fun vocalSource(track: CupertinoTrack): String = when {
            vocalRegions(track.apple).isNotEmpty() -> "apple"
            instrumentOf(track)?.vocalIntervals()?.isNotEmpty() == true -> "model"
            else -> "none"
        }
        fun instrumentSource(track: CupertinoTrack): String =
            if (instrumentOf(track) != null) "ok" else "none"
        fun gridSource(track: CupertinoTrack): String =
            if (track.apple?.beatsMs?.isNotEmpty() == true) "apple" else "model"
        fun beatsOf(track: CupertinoTrack): Int =
            if (track.apple?.beatsMs?.isNotEmpty() == true) track.apple!!.beatsMs.size
            else track.analysis.beatsMs.size
        fun barsOf(track: CupertinoTrack): Int =
            if (track.apple?.beatsMs?.isNotEmpty() == true && track.apple!!.barsMs.isNotEmpty()) {
                track.apple!!.barsMs.size
            } else {
                track.analysis.downbeatsMs.size
            }
        return "struct=" + structureSource(outgoing) + "/" + structureSource(incoming) +
            " vocals=" + vocalSource(outgoing) + "/" + vocalSource(incoming) +
            " instr=" + instrumentSource(outgoing) + "/" + instrumentSource(incoming) +
            " grid=" + gridSource(outgoing) + "/" + gridSource(incoming) +
            " genres=" + outgoing.genreIds.size + "/" + incoming.genreIds.size +
            " beats=" + beatsOf(outgoing) + "/" + beatsOf(incoming) +
            " bars=" + barsOf(outgoing) + "/" + barsOf(incoming) +
            " loud=" + (songLoudnessSamples(outgoing)?.size ?: 0) + "/" +
            (songLoudnessSamples(incoming)?.size ?: 0)
    }

    internal fun vocalRegions(apple: AppleAudioAnalysis?): List<VocalActivityRegion> =
        apple?.vocalActivity.orEmpty().mapNotNull { region ->
            val strength = region.strengthRank ?: return@mapNotNull null
            VocalActivityRegion(
                start = region.startMs / 1000.0,
                end = region.endMs / 1000.0,
                strength = strength,
            )
        }

    /**
     * The BeatNet 50 fps loudnessDb window on the song timeline: sample time is
     * windowStartMs / 1000 + frame / 50 (the outgoing window covers the last 32 s, the incoming
     * window the first 32 s). This is the A1 dead-air input (FallbackStyle.deadAirRegions) and the
     * fallback when the structure scan did not produce a whole-song curve.
     */
    private fun loudnessSamples(track: CupertinoTrack): List<LoudnessSample>? {
        val signals = track.analysis.signals ?: return null
        val windowSeconds = track.windowStartMs / 1000.0
        val samples = signals.loudnessDb.mapIndexed { index, value ->
            LoudnessSample(value.toDouble(), windowSeconds + index / SIGNAL_FRAMES_PER_SECOND)
        }.takeIf { it.isNotEmpty() } ?: return null
        // TahoeDuration.buildLoudnessMap returns null when any input sample is non-finite; the
        // whole map is then treated as absent (gate skips, trailing ratio factor is 1).
        if (samples.any { !it.value.isFinite() }) return null
        return samples
    }

    /**
     * Song loudness for the planner (A12): the whole-song 50 fps curve the structure scan derived
     * from its decoded audio ([AutoMixStructure.loudness], see AutoMixLoudnessCurve), extended by
     * any BeatNet window samples beyond its end (the scan stops at 299 s while the outgoing window
     * covers the last 32 s). Without the structure curve the 32 s window map stands alone. This
     * gives the outgoing loudness gate and the incoming trailing-loudness ratio samples for
     * candidates outside the 32 s windows; the A1 dead-air scan reads its last 10 s / first 10 s
     * from the same curve.
     */
    private fun songLoudnessSamples(track: CupertinoTrack): List<LoudnessSample>? {
        // The official host AudioAnalysis carries a full loudnessCurve (Float[]). It is exposed by
        // audio-analysis?extend=loudnessCurve and is the target's host loudness map; prefer it over
        // our local structure/BeatNet reconstruction.
        val official = track.apple?.loudnessCurve.orEmpty()
        if (official.isNotEmpty()) {
            if (official.any { !it.isFinite() }) return null
            val frequency = LoudnessModel.samplingFrequency(
                official.size, track.durationMs / 1_000.0
            )
            if (frequency != null && frequency > 0.0) {
                return official.mapIndexed { index, level ->
                    LoudnessSample(level, index / frequency)
                }
            }
        }
        val window = loudnessSamples(track)
        val full = track.structure?.loudness?.takeIf { it.isNotEmpty() }
        if (full != null && full.any { !it.value.isFinite() }) return null
        if (full == null) return window
        if (window == null) return full
        val fullEnd = full.last().songTime
        val tail = window.filter { it.songTime > fullEnd + 1e-9 }
        return if (tail.isEmpty()) full else full + tail
    }

    /**
     * Loudness inputs for the beat-matched planner: the incoming curve feeds trailingLoudnessRatio
     * and the outgoing curve feeds the outgoing loudness gate
     * (TahoeSmartCrossFade.evaluateOutgoingLoudnessGate, 25G83 0x27ecc9568). Both prefer the
     * whole-song curve from the structure scan (A12); the 32 s BeatNet window maps remain the
     * fallback.
     */
    private fun loudnessProvider(outgoing: CupertinoTrack, incoming: CupertinoTrack): LoudnessProvider {
        val incomingSamples = songLoudnessSamples(incoming)
        val outgoingSamples = songLoudnessSamples(outgoing)
        if (incomingSamples == null && outgoingSamples == null) return LoudnessProvider.NONE
        return object : LoudnessProvider {
            override fun trailingLoudnessRatio(
                incoming: TransitionInfo,
                startSec: Double,
                endSec: Double,
                leadingVocals: Boolean,
            ): Double? {
                val samples = incomingSamples ?: return null
                val times = LoudnessModel.windowTimes(startSec, endSec)
                return LoudnessModel.trailingLoudnessRatio(samples, times[0], times[1], times[1], times[2])
            }

            override fun outgoingLoudnessPasses(
                info: TransitionInfo,
                startSec: Double,
                endSec: Double
            ): Boolean {
                val samples = outgoingSamples ?: return true
                // Target evaluateOutgoingLoudnessGate: a non-null map with no sample in the
                // candidate region fails (it is not a missing map).
                return LoudnessModel.outgoingLoudnessGate(samples, startSec, endSec)
            }
        }
    }

    /**
     * The lane's region tempo as TahoePlanner27.resolveLane derives it: the beat grid interval
     * inside [startSec, endSec) scaled to 120 and rounded to half a BPM (26B131 eae75c), falling
     * back to the song tempo when no beat grid covers the region.
     */
    internal fun nativeRegionBpm(
        info: TransitionInfo,
        startSec: Double,
        endSec: Double,
        fallback: Double,
    ): Double {
        val span = endSec - startSec
        if (!(span > 0.0)) return fallback
        val beats = beatIntervals(info, startSec, endSec)
        if (!(beats > 0.0)) return fallback
        val rounded = kotlin.math.round(120.0 * beats / span) * 0.5
        return if (rounded >= 20.0 && rounded <= 300.0) rounded else fallback
    }

    /** dynamic_beat_length: half tempo above 120 BPM (Hiphop Delay, TahoePlanner27.resolveLane). */
    internal fun dynamicBeatLengthSec(bpm: Double): Double {
        val safe = if (bpm > 20.0 && bpm < 300.0) bpm else 120.0
        return 60.0 / (if (safe > 120.0) safe * 0.5 else safe)
    }

    /**
     * Smart 33/44 are handled by AutoMixSmartPcmProcessor (pure-Kotlin KotlinSmartPcm), so the JSON
     * AUX_REVERB chain must not run a second time for those styles.
     */
    private fun smartStyleEffects(styleId: Int, effects: AutoMixStyleEffects?): AutoMixStyleEffects? =
        if (styleId == 33 || styleId == 44) null else effects

    private fun toDecision(
        decision: PlannedTransition,
        style: StyleDef?,
        rates: Pair<Double, Double>,
        outgoingStyleBpm: Double,
        incomingStyleBpm: Double,
    ): CupertinoAutoMixDecision {
        val outgoingStartMs = (decision.outgoing.startSec * 1_000).toLong()
        val incomingStartMs = (decision.incoming.startSec * 1_000).toLong()
        val outgoingSpan = decision.outgoing.endSec - decision.outgoing.startSec
        val incomingSpan = (decision.incoming.endSec - decision.incoming.startSec).coerceAtLeast(0.0)
        // Target beat-matched styles carry explicit TIME_STRETCHING ts_rate endpoints in the
        // catalog (8/9/12/15..20: outgoing 1->2, incoming 2->1) and admission validates them.
        // CORE27 additionally admits an alignedBeatSchedule27 step table. Its actual clock is
        // driven by outExitRate = outSpan / inSpan (TahoeStepSchedule.java:190-207), so the plan's
        // reported rates and controller fallback must come from the admitted schedule steps, not
        // blindly from the catalog endpoints. CORE26 / fallback / undecided fixtures keep the
        // catalog endpoints via rateLane; tempoRideRates is only the no-TIME_STRETCHING fallback.
        val styleOutRate = style?.let { RateSchedule.ratePlacement(it, true) }
        val styleInRate = style?.let { RateSchedule.ratePlacement(it, false) }
        val scheduledLanes = rateLanesFromAdmission(decision.scheduleAdmission)
        val outExitRate = (
            scheduledLanes?.first?.steps?.lastOrNull()?.rate?.toDouble()
                ?: styleOutRate?.rateEndValue
                ?: rates.first
            ).coerceIn(MIN_RATE, MAX_RATE)
        val incomingStartRate = (
            scheduledLanes?.second?.steps?.firstOrNull()?.rate?.toDouble()
                ?: styleInRate?.rateStartValue
                ?: rates.second
            ).coerceIn(MIN_RATE, MAX_RATE)
        val styleRender = style?.let { def ->
            styleRender(
                def,
                decision.outgoing.startSec,
                decision.outgoing.endSec,
                decision.incoming.startSec,
                decision.incoming.endSec,
                outgoingSpan,
                outgoingStyleBpm,
                incomingStyleBpm,
            )
        }
        val ramp = style?.let { tsRampWindow(it, decision.outgoing.startSec, decision.outgoing.endSec, outExitRate) } ?: (0f to 1f)
        // CORE27 target wall-clock transition duration from alignedBeatSchedule27. It differs
        // from the outgoing song span whenever the rate ramp is non-unity (e.g. 1->2 over 16 s
        // takes 16*ln(2) = 11.09 s). Legacy/CORE26 plans keep the song span as the duration.
        val scheduledDurationMs = if (scheduledLanes != null) {
            decision.scheduleAdmission?.schedule?.durationSeconds
                ?.takeIf { it.isFinite() && it > 0.0 }
                ?.let { (it * 1_000.0).roundToLong() }
        } else {
            null
        }
        // Native rate schedule per lane: the admitted target step table when available, otherwise
        // the catalog rate ramp. The controller samples the step table at each deck's content
        // position.
        val outgoingRateLane = scheduledLanes?.first
            ?: rateLane(style, true, decision.outgoing.startSec, decision.outgoing.endSec, 1.0, outExitRate)
        val incomingRateLane = scheduledLanes?.second
            ?: rateLane(style, false, decision.incoming.startSec, decision.incoming.endSec, incomingStartRate, 1.0)
        return CupertinoAutoMixDecision(
            plan = SmartAutoMixPlan(
                outgoingStartMs = outgoingStartMs,
                incomingStartMs = incomingStartMs,
                // Wall-clock transition duration (target aligned schedule when available).
                durationMs = scheduledDurationMs ?: (outgoingSpan * 1_000.0).roundToLong(),
                // Song-time spans for style gain/filter/DSP progress, independent of the wall clock.
                outgoingSpanMs = (outgoingSpan * 1_000.0).roundToLong(),
                incomingSpanMs = (incomingSpan * 1_000.0).roundToLong(),
                outgoingEndRate = outExitRate.toFloat(),
                incomingStartRate = incomingStartRate.toFloat(),
                confidence = decision.score,
                styleId = decision.styleId,
                styleName = decision.styleName,
                styleGains = styleRender?.gains,
                styleFilters = styleRender?.filters,
                rateRampStart = ramp.first,
                rateRampEnd = ramp.second,
                styleEffects = smartStyleEffects(decision.styleId, styleRender?.effects),
                outgoingRateLane = outgoingRateLane,
                incomingRateLane = incomingRateLane,
            ),
            styleId = decision.styleId,
            styleName = decision.styleName,
            family = decision.family,
            relationship = decision.relationship,
            matchedBars = decision.matchedBars,
            score = decision.score,
            outgoingEndMs = (decision.outgoing.endSec * 1_000).roundToLong(),
            incomingEndMs = (decision.incoming.endSec * 1_000).roundToLong(),
        )
    }

    private class StyleRender(
        val gains: AutoMixStyleGains?,
        val filters: AutoMixStyleFilters?,
        val effects: AutoMixStyleEffects?,
    )

    /**
     * Renders the chosen style's two-lane gain envelope and LOW_PASS / HI_PASS automation. Null when
     * the style has neither (nothing to apply beyond the crossfade).
     */
    private fun styleRender(
        style: StyleDef,
        outgoingStartSec: Double,
        outgoingEndSec: Double,
        incomingStartSec: Double,
        incomingEndSec: Double,
        transitionSeconds: Double,
        outgoingBpm: Double,
        incomingBpm: Double,
    ): StyleRender? {
        if (transitionSeconds <= 0.0) return null
        val program = PureDataRenderer().render(
            RenderRequest(
                style = style,
                outgoingRegion = TimeRegion(outgoingStartSec, outgoingEndSec),
                incomingRegion = TimeRegion(incomingStartSec, incomingEndSec),
                outgoingBpm = outgoingBpm,
                incomingBpm = incomingBpm,
                transitionSeconds = transitionSeconds,
                outgoingDynamicBeatLengthSec = dynamicBeatLengthSec(outgoingBpm),
                incomingDynamicBeatLengthSec = dynamicBeatLengthSec(incomingBpm),
            )
        )
        val gains = if (program.dualLaneMix.isEmpty()) {
            null
        } else {
            AutoMixStyleGains(
                points = program.dualLaneMix,
                usesOutgoing = program.outgoing.gainTrack() != null,
                usesIncoming = program.incoming.gainTrack() != null,
            )
        }
        val filters = AutoMixStyleFilters(
            durationSeconds = transitionSeconds,
            outgoing = laneFilter(program.outgoing),
            incoming = laneFilter(program.incoming),
        ).takeIf { !it.outgoing.isEmpty || !it.incoming.isEmpty }
        val effects = AutoMixStyleEffects(
            durationSeconds = transitionSeconds,
            outgoing = laneEffect(program.outgoing),
            incoming = laneEffect(program.incoming),
        ).takeIf { !it.outgoing.isEmpty || !it.incoming.isEmpty }
        if (gains == null && filters == null && effects == null) return null
        return StyleRender(gains, filters, effects)
    }

    /**
     * The lane's AutoMix effect tracks: the send/delay chain, AURemixFX (filters, repeater, gater,
     * flanger, TapeDelay, reverb), the AUFilter peak EQ and INPUT_GAIN. A missing track stays null
     * and the DSP keeps its DSPGraph default; no current 27.2.1 style carries remixfx_delay_* or
     * the peak-EQ (FILTER) parameters, so those collections stay null in the catalog.
     */
    internal fun laneEffect(lane: LaneProgram): AutoMixLaneEffect {
        val delayDryWet = lane.track(DspParameter.FX_DELAY_DRY_WET)
        val delayTime = lane.track(DspParameter.FX_DELAY_DELAY_TIME)
        val delayFeedback = lane.track(DspParameter.FX_DELAY_FEEDBACK)
        val reverbOn = lane.track("remixfx_reverb_on")
        val reverbSend = lane.track("remixfx_reverb_send")
        val reverbWet = lane.track("remixfx_reverb_wet")
        val flangerOn = lane.track("remixfx_flanger_on")
        val flangerMix = lane.track("remixfx_flanger_mix")
        val gaterOn = lane.track("remixfx_gater_on")
        val repeaterOn = lane.track("remixfx_repeater_on")
        val auxReverbDryWet = lane.track("fx_reverb_dry_wet")
        val auxReverbHighDecay = lane.track("fx_reverb_high_frequency_decay_time")
        val auxReverbMinDelay = lane.track("fx_reverb_min_delay_time")
        val auxReverbMaxDelay = lane.track("fx_reverb_max_delay_time")
        val auxReverbRandomize = lane.track("fx_reverb_randomize_reflections")
        val auxReverbGainDb = lane.track("fx_reverb_gain")
        val playerGain = lane.track("player_gain")
        val lfoPhaseSync = lane.track("remixfx_lfo_phase_sync")
        val gaterNoiseLevel = lane.track("remixfx_gater_noise_level")
        val gaterNoiseCutoff = lane.track("remixfx_gater_noise_cutoff")
        // REMIX_FX TapeDelay (TahoeDsp27 L322-325); unreachable in the 24-style catalog.
        val tapeDelayOn = lane.track("remixfx_delay_on")
        val tapeDelayRate = lane.track("remixfx_delay_rate")
        val tapeDelayFeedback = lane.track("remixfx_delay_feedback")
        val tapeDelayLevel = lane.track("remixfx_delay_level")
        // AUFilter peak EQ (TahoeDsp27 L114/L239-242); unreachable in the 24-style catalog.
        val peakEqHz = lane.track("Fcf1")
        val peakEqGainDb = lane.track("Fcg1")
        val peakEqBandwidthOctaves = lane.track("Fbw1")
        // Target hasRemixFx = hasInstruction("REMIX_FX") (TahoeDsp27 L111). A REMIX_FX lane is
        // always a non-empty effect lane, even when it only carries bpm/filters (incoming 17-20);
        // the flag lets the DSP advance gater/flanger phases exactly where the target does.
        val remixFx = lane.tracks.any { it.instructionName == "REMIX_FX" }
        if (delayDryWet == null && delayTime == null && delayFeedback == null &&
            reverbOn == null && reverbSend == null && reverbWet == null &&
            flangerOn == null && flangerMix == null && gaterOn == null && repeaterOn == null &&
            auxReverbDryWet == null && auxReverbHighDecay == null && auxReverbMinDelay == null &&
            auxReverbMaxDelay == null && auxReverbRandomize == null && auxReverbGainDb == null &&
            playerGain == null && lfoPhaseSync == null &&
            lane.track("remixfx_beats_per_minute") == null &&
            gaterNoiseLevel == null && gaterNoiseCutoff == null &&
            tapeDelayOn == null && tapeDelayRate == null && tapeDelayFeedback == null &&
            tapeDelayLevel == null &&
            peakEqHz == null && peakEqGainDb == null && peakEqBandwidthOctaves == null &&
            !remixFx
        ) {
            return AutoMixLaneEffect()
        }
        return AutoMixLaneEffect(
            dryGain = lane.track(DspParameter.FX_MIXER_DRY),
            wetGain = lane.track(DspParameter.FX_MIXER_WET),
            sendGain = lane.track(DspParameter.SEND_MIXER_GAIN),
            delayDryWet = delayDryWet,
            delayTime = delayTime,
            delayFeedback = delayFeedback,
            delayLowPassHz = lane.track(DspParameter.FX_DELAY_LP_CUTOFF_FREQUENCY),
            reverbOn = reverbOn,
            reverbSend = reverbSend,
            reverbDry = lane.track("remixfx_reverb_dry"),
            reverbWet = reverbWet,
            reverbTime = lane.track("remixfx_reverb_time"),
            flangerOn = flangerOn,
            flangerRate = lane.track("remixfx_flanger_rate"),
            flangerDepth = lane.track("remixfx_flanger_depth"),
            flangerFeedback = lane.track("remixfx_flanger_feedback"),
            flangerCenter = lane.track("remixfx_flanger_center"),
            flangerMix = flangerMix,
            gaterOn = gaterOn,
            gaterRate = lane.track("remixfx_gater_rate"),
            gaterDepth = lane.track("remixfx_gater_depth"),
            repeaterOn = repeaterOn,
            repeaterRate = lane.track("remixfx_repeater_rate"),
            repeaterMix = lane.track("remixfx_repeater_mix"),
            beatsPerMinute = lane.track("remixfx_beats_per_minute"),
            tapeDelayOn = tapeDelayOn,
            tapeDelayRate = tapeDelayRate,
            tapeDelayFeedback = tapeDelayFeedback,
            tapeDelayLevel = tapeDelayLevel,
            peakEqHz = peakEqHz,
            peakEqGainDb = peakEqGainDb,
            peakEqBandwidthOctaves = peakEqBandwidthOctaves,
            auxReverbDryWet = auxReverbDryWet,
            auxReverbSeconds = lane.track("fx_reverb_low_frequency_decay_time"),
            auxReverbHighDecaySeconds = auxReverbHighDecay,
            auxReverbMinDelaySeconds = auxReverbMinDelay,
            auxReverbMaxDelaySeconds = auxReverbMaxDelay,
            auxReverbRandomize = auxReverbRandomize,
            auxReverbGainDb = auxReverbGainDb,
            playerGain = playerGain,
            lfoPhaseSync = lfoPhaseSync,
            gaterNoiseLevel = gaterNoiseLevel,
            gaterNoiseCutoff = gaterNoiseCutoff,
            remixFx = remixFx,
        )
    }

    /**
     * The style's ts_rate ramp window normalised to transition progress (the native ts_rate
     * anchors are relative to the region): some styles finish their tempo ride at 50% or 75%.
     */
    /**
     * Rate ramp window in transition progress (am_apple_resolve_style_rate_ramp, fallback_style.c:147):
     * the TIME_STRETCHING placement inside the candidate region first, then the ts_rate anchors
     * inside that window. The 27.2.1 styles place TIME_STRETCHING over the whole region, so the
     * window equals the old ts_rate relative anchors for the reachable styles; offset placements
     * (style 10: 0.75..1, style 11: 0.5..1) are now resolved correctly.
     */
    /**
     * Native rate schedule for one lane: RateSchedule.resolveStyleRateRamp gives the song-time
     * ramp (TIME_STRETCHING placement -> ts_rate anchors; fallback_style.c:147) and the grid from
     * RateSchedule.generateBoundaries(preferred_step = 0.5 s) is sampled with
     * RateSchedule.measureStretchedSpan; each step's rate = song span / stretched span
     * (am_apple_playback_rate).
     */
    private fun rateLane(
        style: StyleDef?,
        outgoing: Boolean,
        regionStartSec: Double,
        regionEndSec: Double,
        startRate: Double,
        endRate: Double,
    ): AutoMixRateLane? {
        val placement = RateSchedule.ratePlacement(style, outgoing) ?: return null
        val ramp = RateSchedule.resolveStyleRateRamp(
            placement, regionStartSec, regionEndSec,
            placement.rateStartValue ?: startRate,
            placement.rateEndValue ?: endRate,
        ) ?: return null
        val anchors = RateSchedule.prepareLaneAnchors(
            listOf(regionStartSec, ramp.songStart, ramp.songEnd, regionEndSec)
        ) ?: return null
        val boundaries = RateSchedule.generateBoundaries(anchors, RATE_STEP_SECONDS) ?: return null
        val origin = ClockOrigin(regionStartSec, regionStartSec, 0.0)
        val steps = ArrayList<AutoMixRateStep>(boundaries.size)
        for (index in 1 until boundaries.size) {
            val from = boundaries[index - 1]
            val to = boundaries[index]
            val stretched = RateSchedule.measureStretchedSpan(from, to, origin, ramp) ?: continue
            if (!(stretched > 0.0)) continue
            steps.add(AutoMixRateStep(from, to, ((to - from) / stretched).toFloat()))
        }
        return AutoMixRateLane(ramp.songStart, ramp.songEnd, ramp.startRate, ramp.endRate, steps)
    }

    /**
     * Converts CORE27's admitted target schedule into the controller's song-time rate lanes.
     * Each target ScheduleStep already carries the song span, stretched span and transition
     * bounds from alignedBeatSchedule27; the controller samples the rate at the deck's content
     * position. The lane envelope (ramp window and 1->2 / 2->1 endpoints) comes from the same
     * ResolvedRamp used by the admission, so the step table and the fallback law cannot drift.
     */
    private fun rateLanesFromAdmission(
        admission: ScheduleAdmission.Result?
    ): Pair<AutoMixRateLane, AutoMixRateLane>? {
        val schedule = admission?.schedule ?: return null
        val outgoing = scheduleLane(schedule.outgoing, LaneExpander.timeStretchRamp(admission.outgoingRamps))
            ?: return null
        val incoming = scheduleLane(schedule.incoming, LaneExpander.timeStretchRamp(admission.incomingRamps))
            ?: return null
        return outgoing to incoming
    }

    private fun scheduleLane(
        steps: List<ScheduleAdmission.Step>,
        ramp: ResolvedRamp?,
    ): AutoMixRateLane? {
        if (ramp == null || steps.isEmpty()) return null
        val mapped = ArrayList<AutoMixRateStep>(steps.size)
        for (step in steps) {
            val rate = step.rate
            if (!(step.songEnd > step.songStart) || !rate.isFinite() || !(rate > 0.0)) return null
            mapped.add(
                AutoMixRateStep(
                    step.songStart, step.songEnd, rate.toFloat(),
                    transitionStartSec = step.transitionStart,
                    transitionEndSec = step.transitionEnd,
                )
            )
        }
        // Actual schedule endpoints: for equal spans alignedBeatSchedule27 runs both lanes at 1x
        // even though the catalog ts_rate endpoints (validated during admission) are 1->2/2->1.
        return AutoMixRateLane(
            ramp.startSec, ramp.endSec,
            mapped.first().rate.toDouble(), mapped.last().rate.toDouble(), mapped,
        )
    }

    internal fun tsRampWindow(
        style: StyleDef,
        regionStartSec: Double,
        regionEndSec: Double,
        endRate: Double
    ): Pair<Float, Float> {
        val placement = RateSchedule.ratePlacement(style, outgoing = true) ?: return 0f to 1f
        val ramp = RateSchedule.resolveStyleRateRamp(placement, regionStartSec, regionEndSec, 1.0, endRate)
            ?: return 0f to 1f
        val span = regionEndSec - regionStartSec
        if (!(span > 0.0)) return 0f to 1f
        val start = ((ramp.songStart - regionStartSec) / span).toFloat().coerceIn(0f, 1f)
        val end = ((ramp.songEnd - regionStartSec) / span).toFloat().coerceIn(start, 1f)
        return start to end
    }

    internal fun laneFilter(lane: LaneProgram): AutoMixLaneFilter = AutoMixLaneFilter(
        lowPassHz = lane.track(DspParameter.LP_CUTOFF_FREQ),
        lowPassResonance = lane.track(DspParameter.LP_RESO),
        highPassHz = lane.track(DspParameter.HP_CUTOFF_FREQ),
        highPassResonance = lane.track("hp_reso"),
        remixFilterAOn = lane.track("remixfx_filter_a_on"),
        remixFilterAType = lane.track("remixfx_filter_a_type"),
        remixFilterACutoff = lane.track("remixfx_filter_a_cutoff"),
        remixFilterAResonance = lane.track("remixfx_filter_a_resonance"),
        remixFilterBOn = lane.track("remixfx_filter_b_on"),
        remixFilterBType = lane.track("remixfx_filter_b_type"),
        remixFilterBCutoff = lane.track("remixfx_filter_b_cutoff"),
        remixFilterBResonance = lane.track("remixfx_filter_b_resonance"),
    )
}
