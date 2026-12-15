package dev.amautomix.automix.planner

import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.model.Downbeat
import dev.amautomix.automix.model.TransitionInfo

/**
 * Everything the planner needs for one outgoing/incoming pair.
 *
 * Genres are Apple Music genre ids; empty sets mean "unknown" and therefore no
 * beat-matched family can match (TahoePlanner27.matchesAllowedDenied requires
 * both sides non-empty).
 */
data class PlannerInput(
    val outgoing: TransitionInfo,
    val incoming: TransitionInfo,
    val outgoingGenres: Set<Int> = emptySet(),
    val incomingGenres: Set<Int> = emptySet(),
    val tonalityTag: Int = 0,
    val leadingVocals: Boolean = false,
    val trailingLoudnessRatio: Double? = null,
    val outgoingPlanningSeconds: Double? = null,
    val incomingPlanningSeconds: Double? = null
)

/**
 * Pure JVM implementation of the beat-matched half of the 27.2.1 AutoMix
 * decision chain:
 *
 *   four family genre gates
 *     -> downbeat-grid candidate generation (firstPhraseStartDownbeat /
 *        lastSection, max 16 bars, recipe bars per style)
 *     -> tempo gate (tight 0.16 / expanded 0.287)
 *     -> matched-bar constraints
 *     -> placement bounds
 *     -> score
 *     -> best candidate per style
 *     -> DJB2-seeded millipoint weighted selection
 *
 * Simplifications are listed in README.md. Not modelled here: styling strategy
 * fallbacks (dead-air removal, fallback cross-fade), complexity limits, and the
 * live playback state machine.
 */
class AutoMixPlanner(
    private val catalog: StyleCatalog,
    private val tempoCompatibility: TempoCompatibility = NaturalLogTempoCompatibility(),
    private val tonality: TonalityGate = TonalityGate.REQUIRE_POSITIVE,
    private val loudness: LoudnessProvider = LoudnessProvider.NONE,
    private val stability: StabilityFilter = StabilityFilter.ALLOW_ALL,
    private val config: PlannerConfig = PlannerConfig()
) {
    private val scorer = Scorer(tonality)

    /** Runs selection and returns the winning transition, or null. */
    fun plan(input: PlannerInput): PlannedTransition? {
        val winners = evaluate(input)
        if (winners.isEmpty()) return null
        val outgoingSeconds = planningDuration(input.outgoing, input.outgoingPlanningSeconds)
        val incomingSeconds = planningDuration(input.incoming, input.incomingPlanningSeconds)
        val seed = Selector.pairSelectorSeed(seedSeconds(outgoingSeconds), seedSeconds(incomingSeconds))
        return Selector.select(seed, winners)
    }

    /**
     * Returns the best candidate for every matching (family, style) pair, in a
     * deterministic order. Useful for diagnostics and selection tests.
     */
    fun evaluate(input: PlannerInput): List<PlannedTransition> {
        val outgoingDuration = planningDuration(input.outgoing, input.outgoingPlanningSeconds)
        val incomingDuration = planningDuration(input.incoming, input.incomingPlanningSeconds)
        val winners = ArrayList<PlannedTransition>()

        for (family in StrategyFamily.values()) {
            if (!StrategyFamily.matches(family, input.outgoingGenres, input.incomingGenres)) continue
            for (styleId in family.styleIds) {
                val styleDef = catalog.byId(styleId)
                val styleName = styleDef?.name ?: ("style-" + styleId)
                val recipeBars = RecipeBars.forStyle(styleId, catalog)
                val outgoingCandidates = generateCandidates(input.outgoing, family, recipeBars)
                val incomingCandidates = generateCandidates(input.incoming, family, recipeBars, incoming = true)
                if (outgoingCandidates.isEmpty() || incomingCandidates.isEmpty()) continue

                var best: PlannedTransition? = null
                for (outgoing in outgoingCandidates) {
                    if (!stability.isUsable(input.outgoing, outgoing.startSec, outgoing.endSec)) continue
                    val outgoingBpm = input.outgoing.meanBpm(outgoing.startSec, outgoing.endSec)
                    for (incoming in incomingCandidates) {
                        if (!stability.isUsable(input.incoming, incoming.startSec, incoming.endSec)) continue
                        val incomingBpm = input.incoming.meanBpm(incoming.startSec, incoming.endSec)
                        val gateMode = gateModeFor(family, styleId)
                        for (multiplier in config.rateMultipliers) {
                            if (!(multiplier > 0.0)) continue
                            // Style 12 (0x2c0b71200..): the pre-transform tempo must be
                            // incompatible and the transformed one compatible.
                            val tempoOk = if (styleId == 12) {
                                !tempoCompatibility.isCompatible(
                                    outgoingBpm, incomingBpm, multiplier, TempoGateMode.TIGHT
                                ) && tempoCompatibility.isCompatible(
                                    outgoingBpm, incomingBpm, multiplier, TempoGateMode.EXPANDED
                                )
                            } else {
                                tempoCompatibility.isCompatible(
                                    outgoingBpm, incomingBpm, multiplier, gateMode
                                )
                            }
                            if (!tempoOk) {
                                continue
                            }
                            val matchedBars = matchedBars(outgoing, incoming, multiplier)
                            if (!satisfiesMatchedBars(family, recipeBars, outgoing, matchedBars)) continue
                            if (!fitsPlacement(
                                    outgoing,
                                    incoming,
                                    input,
                                    outgoingDuration,
                                    incomingDuration
                                )
                            ) {
                                continue
                            }
                            val loudnessRatio = loudness.trailingLoudnessRatio(
                                incoming = input.incoming,
                                startSec = incoming.startSec,
                                endSec = incoming.endSec,
                                leadingVocals = input.leadingVocals
                            ) ?: input.trailingLoudnessRatio
                            val relationshipIndex = when {
                                multiplier < 1.0 -> 0
                                multiplier > 1.0 -> 2
                                else -> 1
                            }
                            val bars = scorer.candidateBars(outgoing.bars, incoming.bars, relationshipIndex)
                            val score = scorer.score(
                                styleId = styleId,
                                leadingVocals = input.leadingVocals,
                                trailingLoudnessRatio = loudnessRatio,
                                endpointDifference = outgoing.endSec - incoming.endSec,
                                tonalityTag = input.tonalityTag,
                                matchedBars = matchedBars,
                                barCount = bars.barCount
                            )
                            if (!score.isFinite() || score <= 0.0) continue
                            if (best == null || score > best.score) {
                                best = PlannedTransition(
                                    family = family,
                                    styleId = styleId,
                                    styleName = styleName,
                                    score = score,
                                    outgoing = outgoing,
                                    incoming = incoming,
                                    relationship = multiplier,
                                    recipeBars = recipeBars,
                                    matchedBars = matchedBars,
                                    outgoingBpm = outgoingBpm,
                                    incomingBpm = incomingBpm
                                )
                            }
                        }
                    }
                }
                if (best != null) winners.add(best)
            }
        }
        return winners
    }

    /**
     * Generates downbeat-aligned windows of exactly [recipeBars] bars (clamped
     * to PlannerConfig.maximumCandidateBars), ending on every downbeat after
     * the family grid anchor. Windows are shortened only when fewer bars than
     * recipeBars precede the end downbeat; the grid anchor constrains the end
     * index, not the start index (matching TahoePlanner27's lastSection loop).
     */
    fun generateCandidates(
        info: TransitionInfo,
        family: StrategyFamily,
        recipeBars: Int,
        incoming: Boolean = false
    ): List<Candidate> {
        val downbeats = info.downbeatList
        if (downbeats.size < 2) return emptyList()
        val span = recipeBars.coerceIn(1, config.maximumCandidateBars)
        if (incoming && !family.usesLastSection) {
            // The native incoming grid only ends on section boundaries (TahoeDuration.candidates
            // with outgoing=false enumerates the section boundaries); the last-section families
            // have their own generator that this model does not cover yet. Fall back to every
            // downbeat when the structure carries no section boundary at all.
            val boundaries = sectionBoundaryCandidates(info, downbeats, span)
            if (boundaries.isNotEmpty()) return boundaries
        }
        val anchor = anchorIndex(downbeats, info, family)
        val result = ArrayList<Candidate>()
        for (end in (anchor + 1) until downbeats.size) {
            val start = (end - span).coerceAtLeast(0)
            if (start >= end) continue
            val startSec = downbeats[start].time
            val endSec = downbeats[end].time
            if (!(endSec > startSec)) continue
            result.add(Candidate(start, end, startSec, endSec))
        }
        return result
    }

    /** Incoming windows ending on a section boundary, at most [span] bars long. */
    private fun sectionBoundaryCandidates(
        info: TransitionInfo,
        downbeats: List<Downbeat>,
        span: Int
    ): List<Candidate> {
        val duration = info.planningDurationSeconds
        val limit = if (duration.isFinite() && duration > 0.0) duration + 1e-9 else Double.MAX_VALUE
        val result = ArrayList<Candidate>()
        for (end in 1 until downbeats.size) {
            if (!downbeats[end].sectionBoundary) continue
            if (downbeats[end].time > limit) continue
            val start = (end - span).coerceAtLeast(0)
            if (start >= end) continue
            val startSec = downbeats[start].time
            val endSec = downbeats[end].time
            if (!(endSec > startSec)) continue
            result.add(Candidate(start, end, startSec, endSec))
        }
        return result
    }

    /** firstPhraseStartDownbeat for Dance/Filtered, lastSection for HipHop/Pop. */
    fun anchorIndex(
        downbeats: List<Downbeat>,
        info: TransitionInfo,
        family: StrategyFamily
    ): Int {
        if (downbeats.isEmpty()) return 0
        if (family.usesLastSection) {
            val boundary = downbeats.indexOfLast { it.sectionBoundary }
            if (boundary >= 0) return boundary
            val sectionStart = info.lastSectionStartTime
            if (sectionStart != null) {
                val index = downbeats.indexOfFirst { it.time >= sectionStart - 1e-9 }
                if (index >= 0) return index
            }
            return 0
        }
        val phraseStart = info.firstPhraseStartTime ?: return 0
        val index = downbeats.indexOfFirst { it.time >= phraseStart - 1e-9 }
        return if (index >= 0) index else 0
    }

    private fun gateModeFor(family: StrategyFamily, styleId: Int): TempoGateMode =
        if (family == StrategyFamily.BEAT_MATCHED_HIPHOP ||
            family == StrategyFamily.BEAT_MATCHED_POP
        ) {
            TempoGateMode.EXPANDED
        } else {
            TempoGateMode.TIGHT
        }

    /** TahoeDuration.matchedBarCount: integer scaling (half -> /2, double -> *2), min with outgoing. */
    private fun matchedBars(outgoing: Candidate, incoming: Candidate, multiplier: Double): Int {
        val follow = when {
            multiplier < 1.0 -> incoming.bars / 2
            multiplier > 1.0 -> incoming.bars * 2
            else -> incoming.bars
        }
        return minOf(outgoing.bars, follow).coerceAtLeast(0)
    }

    private fun satisfiesMatchedBars(
        family: StrategyFamily,
        recipeBars: Int,
        outgoing: Candidate,
        matchedBars: Int
    ): Boolean {
        if (family == StrategyFamily.BEAT_MATCHED_HIPHOP ||
            family == StrategyFamily.BEAT_MATCHED_POP
        ) {
            if (outgoing.bars <= 0) return false
            return matchedBars.toDouble() / outgoing.bars >= config.minimumMatchedBarRatio
        }
        return matchedBars >= minOf(recipeBars, config.minimumMatchedBars)
    }

    private fun fitsPlacement(
        outgoing: Candidate,
        incoming: Candidate,
        input: PlannerInput,
        outgoingDuration: Double,
        incomingDuration: Double
    ): Boolean {
        val outgoingBounds = SongTimingBounds.fromPlanningDuration(outgoingDuration)
        val incomingBounds = SongTimingBounds.fromPlanningDuration(incomingDuration)
        val minimumStart = maxOf(config.minimumOutgoingStart, outgoingBounds.minimumOutgoingStart)
        if (outgoing.startSec < minimumStart - 1e-9) return false
        if (outgoing.endSec < outgoingBounds.minimumOutgoingEnd - 1e-9) return false
        if (outgoing.endSec > outgoingDuration + 1e-9) return false
        if (incoming.startSec < -1e-9) return false
        val maximumEnd = minOf(
            incomingDuration,
            incomingBounds.maximumIncomingEnd,
            config.maximumIncomingEnd
        )
        return incoming.endSec <= maximumEnd + 1e-9
    }

    private fun planningDuration(info: TransitionInfo, override: Double?): Double {
        val value = override ?: info.planningDurationSeconds
        return if (value.isFinite() && value > 0.0) value else Double.MAX_VALUE
    }

    private fun seedSeconds(durationSeconds: Double): Double =
        if (durationSeconds == Double.MAX_VALUE) 0.0 else durationSeconds
}
