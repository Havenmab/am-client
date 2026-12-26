package com.ljyh.mei.playback

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

private const val SPATIAL_BRIDGE_QUALITY_SUFFIX = "+spatial"
private val BINAURAL_SPATIAL_ACTUAL_REGEX = Regex("^spatial:[1-9][0-9]*$")

/** Bridge-only spatial variant of a base request, keeping its rung and never touching loweredRequests. */
internal fun spatialVariantQualityRequest(baseRequest: String): String {
    val rung = baseRequest.substringBefore('+').trim().ifBlank { "high" }
    return rung + SPATIAL_BRIDGE_QUALITY_SUFFIX
}

internal fun isSpatialVariantQualityRequest(quality: String): Boolean =
    quality.trim().lowercase(java.util.Locale.ROOT).substringAfter('+', "") == "spatial"

internal fun isAtmosStreamQuality(actualQuality: String?): Boolean =
    StreamQuality.parse(actualQuality)?.tier == StreamQuality.Tier.ATMOS

/** Strict Apple binaural actual quality form (spatial:<kbps>); rejects stereo aac:/high:/alac: fallbacks. */
internal fun isBinauralSpatialActualQuality(actualQuality: String?): Boolean =
    actualQuality != null && BINAURAL_SPATIAL_ACTUAL_REGEX.matches(actualQuality.trim())

internal fun isBridgeAtmosMime(mimeType: String?): Boolean =
    mimeType?.trim()?.lowercase(java.util.Locale.ROOT) in setOf(
        "audio/eac3-joc", "audio/eac3", "audio/eac-3", "audio/ac3", "audio/ac-3",
    )

private val KNOWN_PCM_LOCAL_MIMES = setOf("audio/alac", "audio/mp4a-latm", "audio/aac")
private val KNOWN_NON_ATMOS_STREAM_PREFIXES = listOf(
    "spatial:", "lossless:", "hires:", "high:", "efficient:", "aac:", "alac:",
)

private fun classifyKnownStream(q: String): Boolean? {
    if (isAtmosStreamQuality(q)) return true
    val n = q.trim().lowercase(java.util.Locale.ROOT)
    val known = KNOWN_NON_ATMOS_STREAM_PREFIXES.any { p ->
        if (!n.startsWith(p)) return@any false
        n.removePrefix(p).substringBefore(':').toIntOrNull() != null
    }
    return if (known) false else null
}

/**
 * Pure default-source Atmos probe mirroring createDataSourceFactory priority:
 * local file first -> fully cached default rendition -> online default resolution.
 * Null means UNKNOWN (unknown local MIME, unknown format, or failed probe) and must skip bridge.
 */
internal fun bridgeDefaultServesAtmosByPriority(
    localAvailable: Boolean,
    localMimeType: String?,
    localQuality: String?,
    cachedDiskActualQuality: String? = null,
    onlineActualQuality: String? = null,
    onlineFailed: Boolean = false,
): Boolean? {
    if (localAvailable) {
        val qt = localQuality?.trim()?.lowercase(java.util.Locale.ROOT)
        if (isBridgeAtmosMime(localMimeType) || isAtmosStreamQuality(localQuality) ||
            qt == "atmos" || qt?.endsWith("+atmos") == true
        ) return true
        if (localMimeType?.trim()?.lowercase(java.util.Locale.ROOT) in KNOWN_PCM_LOCAL_MIMES) return false
        return null
    }
    if (cachedDiskActualQuality != null) return classifyKnownStream(cachedDiskActualQuality)
    if (onlineFailed || onlineActualQuality == null) return null
    return classifyKnownStream(onlineActualQuality)
}

/** Variant of a track's rendition used on one bridge lane; Default = normal chosenQualityRequest source. */
internal enum class BridgeSourceVariant { Default, Spatial }

internal enum class BridgeStageKind {
    SwitchOutgoingToSpatial,
    MainOverlap,
    RestoreIncomingDefault,
}

internal data class BridgeStageSpec(
    val kind: BridgeStageKind,
    val nextDeckVariant: BridgeSourceVariant,
    val logicalTargetIndex: Int,
    val crossfadeMs: Long,
)

internal const val DEFAULT_BRIDGE_CROSSFADE_MS = 1_200L
internal const val DEFAULT_BRIDGE_MIN_LEAD_MS = 5_000L
internal const val BRIDGE_S2_PREP_BUDGET_MS = 8_000L
internal const val BRIDGE_S1_PREP_MIN_LEAD_MS = 8_000L
internal const val BRIDGE_S1_PREP_MAX_LEAD_MS = 35_000L
internal const val BRIDGE_CROSSFADE_ALIGN_TOLERANCE_MS = 40L
internal const val BRIDGE_MUTE_CHECK_MS = 100L
internal const val BRIDGE_MAIN_STAGE_POSITION_TOLERANCE_MS = 100L
internal const val BRIDGE_PLAN_START_MAX_OVERSHOOT_MS = 2_500L
internal const val BRIDGE_DEFAULT_PROBE_TIMEOUT_MS = 3_000L
internal const val BRIDGE_FAILURE_RETRY_COOLDOWN_MS = 30_000L
internal const val BRIDGE_FAILURE_MAX_FAILURES = 2
internal const val BRIDGE_FAILURE_CACHE_MAX_ENTRIES = 16
internal const val BRIDGE_CYCLE_ATTEMPT_CACHE_MAX = 16

internal fun buildBridgeStageSpecs(
    outgoingLogicalIndex: Int,
    incomingLogicalIndex: Int,
    outgoingIsAtmos: Boolean,
    incomingIsAtmos: Boolean,
    crossfadeMs: Long = DEFAULT_BRIDGE_CROSSFADE_MS,
): List<BridgeStageSpec> {
    if (!outgoingIsAtmos && !incomingIsAtmos) return emptyList()
    val stages = ArrayList<BridgeStageSpec>(3)
    if (outgoingIsAtmos) {
        stages += BridgeStageSpec(
            BridgeStageKind.SwitchOutgoingToSpatial,
            BridgeSourceVariant.Spatial,
            outgoingLogicalIndex,
            crossfadeMs.coerceAtLeast(1L),
        )
    }
    stages += BridgeStageSpec(
        BridgeStageKind.MainOverlap,
        if (incomingIsAtmos) BridgeSourceVariant.Spatial else BridgeSourceVariant.Default,
        incomingLogicalIndex,
        0L,
    )
    if (incomingIsAtmos) {
        stages += BridgeStageSpec(
            BridgeStageKind.RestoreIncomingDefault,
            BridgeSourceVariant.Default,
            incomingLogicalIndex,
            crossfadeMs.coerceAtLeast(1L),
        )
    }
    return stages
}

internal fun bridgeWindowFeasible(
    remainingMs: Long,
    mainOverlapDurationMs: Long,
    crossfadeMs: Long,
    stages: List<BridgeStageSpec>,
): Boolean {
    val crossfadeStages = stages.count { it.kind != BridgeStageKind.MainOverlap }
    val needed = mainOverlapDurationMs.coerceAtLeast(1_000L) +
        crossfadeStages * (crossfadeMs.coerceAtLeast(1L) + DEFAULT_BRIDGE_MIN_LEAD_MS) + 3_000L
    return remainingMs >= needed
}

/** Real main overlap start on A: Smart plan outgoingStart or Fixed (duration - fixed duration). */
internal fun bridgeMainOverlapStartPositionMs(
    smartMode: Boolean,
    planOutgoingStartMs: Long?,
    outgoingDurationMs: Long,
    fixedDurationMs: Long,
): Long? {
    if (smartMode) return planOutgoingStartMs
    if (outgoingDurationMs <= 0L) return null
    return (outgoingDurationMs - fixedDurationMs).coerceAtLeast(0L)
}

/** S1 crossfade start on A so S1 ends with [s2PrepareBudgetMs] left before the real main overlap start. */
internal fun bridgeS1CrossfadeStartPositionMs(
    mainOverlapStartPositionMs: Long,
    crossfadeMs: Long,
    s2PrepareBudgetMs: Long = BRIDGE_S2_PREP_BUDGET_MS,
): Long = (mainOverlapStartPositionMs - s2PrepareBudgetMs - crossfadeMs).coerceAtLeast(0L)

internal fun bridgeS1StartWindowOk(
    currentActivePositionMs: Long,
    s1StartPositionMs: Long,
    minLeadMs: Long = BRIDGE_S1_PREP_MIN_LEAD_MS,
    maxLeadMs: Long = BRIDGE_S1_PREP_MAX_LEAD_MS,
): Boolean = (s1StartPositionMs - currentActivePositionMs) in minLeadMs..maxLeadMs

internal fun bridgeRendezvousTargetPositionMs(
    currentPositionMs: Long,
    crossfadeMs: Long,
    minLeadMs: Long = DEFAULT_BRIDGE_MIN_LEAD_MS,
): Long = (currentPositionMs + max(minLeadMs, crossfadeMs + 2_000L)).coerceAtLeast(0L)

/** No early start at target - tolerance: active must have actually reached target and match standby tightly. */
internal fun bridgeCrossfadeAlignmentReady(
    standbyReady: Boolean,
    activePositionMs: Long,
    standbyPositionMs: Long,
    targetPositionMs: Long,
    toleranceMs: Long = BRIDGE_CROSSFADE_ALIGN_TOLERANCE_MS,
): Boolean =
    standbyReady && activePositionMs >= targetPositionMs && abs(standbyPositionMs - activePositionMs) <= toleranceMs

/** Shared validation during mute warm-up, every fade tick, and immediately before promotion. */
internal fun bridgeCrossfadeTickStillValid(
    activeReady: Boolean,
    activeError: Boolean,
    standbyReady: Boolean,
    standbyError: Boolean,
    activeMediaId: String?,
    standbyMediaId: String?,
    expectedMediaId: String,
    activeEntryId: String?,
    standbyEntryId: String?,
    expectedEntryId: String?,
    activeVariant: BridgeSourceVariant,
    standbyVariant: BridgeSourceVariant,
    expectedOutgoingVariant: BridgeSourceVariant,
    expectedIncomingVariant: BridgeSourceVariant,
    activePosMs: Long,
    standbyPosMs: Long,
    alignToleranceMs: Long = BRIDGE_CROSSFADE_ALIGN_TOLERANCE_MS,
): Boolean {
    if (!activeReady || activeError || !standbyReady || standbyError) return false
    if (activeMediaId != expectedMediaId || standbyMediaId != expectedMediaId) return false
    if (expectedEntryId != null && (activeEntryId != expectedEntryId || standbyEntryId != expectedEntryId)) {
        return false
    }
    if (activeVariant != expectedOutgoingVariant || standbyVariant != expectedIncomingVariant) return false
    return abs(standbyPosMs - activePosMs) <= alignToleranceMs
}

internal fun bridgeMainStageAlignmentReady(
    playbackStateReady: Boolean,
    hasPlayerError: Boolean,
    currentMediaId: String?,
    expectedMediaId: String,
    currentIndex: Int,
    expectedIndex: Int,
    currentPositionMs: Long,
    expectedPositionMs: Long,
    variantMatchesExpected: Boolean,
    toleranceMs: Long = BRIDGE_MAIN_STAGE_POSITION_TOLERANCE_MS,
): Boolean =
    playbackStateReady && !hasPlayerError && variantMatchesExpected &&
        currentMediaId == expectedMediaId && currentIndex == expectedIndex &&
        abs(currentPositionMs - expectedPositionMs) <= toleranceMs

internal fun bridgeMainPlanStartWithinWindow(
    planOutgoingStartMs: Long?,
    currentPositionMs: Long,
    maxOvershootMs: Long = BRIDGE_PLAN_START_MAX_OVERSHOOT_MS,
): Boolean = planOutgoingStartMs == null || currentPositionMs - planOutgoingStartMs <= maxOvershootMs

internal fun bridgePairRevalidatedAfterProbe(
    expectedOutgoingEntryId: String?,
    expectedIncomingEntryId: String?,
    actualOutgoingEntryId: String?,
    actualIncomingEntryId: String?,
    expectedOutgoingIndex: Int,
    actualOutgoingIndex: Int,
    expectedNextIndex: Int,
    actualNextIndex: Int,
    isPlaying: Boolean,
    hasActiveTransition: Boolean,
): Boolean {
    val outIdOk = expectedOutgoingEntryId == null || actualOutgoingEntryId == expectedOutgoingEntryId
    val inIdOk = expectedIncomingEntryId == null || actualIncomingEntryId == expectedIncomingEntryId
    return isPlaying && !hasActiveTransition && outIdOk && inIdOk &&
        actualOutgoingIndex == expectedOutgoingIndex && actualNextIndex == expectedNextIndex
}

internal fun bridgeCycleAttemptKey(
    outgoingEntryId: String?,
    outgoingMediaId: String,
    incomingEntryId: String?,
    incomingMediaId: String,
): String = (outgoingEntryId ?: outgoingMediaId) + ">" + (incomingEntryId ?: incomingMediaId)

internal fun bridgeShouldAttemptOnceInCycle(attemptedKeys: Set<String>, cycleKey: String): Boolean =
    cycleKey !in attemptedKeys

internal data class BridgeFailureRecord(val failureCount: Int, val lastFailureMs: Long)

internal fun bridgeRetryAllowedAfterFailure(
    record: BridgeFailureRecord?,
    nowMs: Long,
    cooldownMs: Long = BRIDGE_FAILURE_RETRY_COOLDOWN_MS,
    maxFailures: Int = BRIDGE_FAILURE_MAX_FAILURES,
): Boolean {
    if (record == null) return true
    if (nowMs - record.lastFailureMs >= cooldownMs) return record.failureCount < maxFailures
    return false
}

internal fun bridgeFailureAfterAttempt(record: BridgeFailureRecord?, nowMs: Long): BridgeFailureRecord {
    val nextCount = if (record != null && nowMs - record.lastFailureMs < BRIDGE_FAILURE_RETRY_COOLDOWN_MS) {
        record.failureCount + 1
    } else {
        1
    }
    return BridgeFailureRecord(nextCount, nowMs)
}

internal fun bridgeHandoffPositionDeltaWithin(beforeMs: Long, afterMs: Long, maxDeltaMs: Long): Boolean =
    abs(afterMs - beforeMs) <= maxDeltaMs

internal fun bridgeStandbyInitialPlaybackRate(planIncomingStartRate: Float?): Float {
    val r = planIncomingStartRate ?: 1f
    return if (r.isFinite() && r > 0f) r else 1f
}

internal fun bridgeEqualPowerGains(progress: Double): Pair<Double, Double> {
    val clamped = progress.coerceIn(0.0, 1.0)
    val smoothed = clamped * clamped * (3.0 - 2.0 * clamped)
    return cos(smoothed * PI / 2.0) to sin(smoothed * PI / 2.0)
}

internal interface VariantBridgeSourceProvider {
    suspend fun prefetchVariant(mediaId: String, variant: BridgeSourceVariant): Boolean
    suspend fun isCurrentDefaultSourceAtmos(mediaId: String): Boolean?
    suspend fun defaultVariantServesAtmos(mediaId: String): Boolean?
    fun setSpatialVariantTargetForPhysicalDeck(deckSlot: Int, mediaId: String?)
}

internal fun variantBridgeCountsAsTransitioning(jobActive: Boolean, stagesCommitted: Boolean): Boolean =
    jobActive && stagesCommitted

internal data class BridgeRunnerConfig(
    val tickMs: Long = 20L,
    val minLeadMs: Long = DEFAULT_BRIDGE_MIN_LEAD_MS,
    val crossfadeAlignToleranceMs: Long = BRIDGE_CROSSFADE_ALIGN_TOLERANCE_MS,
    val muteCheckMs: Long = BRIDGE_MUTE_CHECK_MS,
    val maxHandoffPositionDeltaMs: Long = 100L,
    val prefetchTimeoutMs: Long = 20_000L,
    val prepareTimeoutMs: Long = 15_000L,
    val rendezvousTimeoutMs: Long = 20_000L,
    val mainStageTimeoutMarginMs: Long = 15_000L,
    val mainStageBudgetLeadMs: Long = BRIDGE_S2_PREP_BUDGET_MS,
    val mainStageMinTimeoutMs: Long = 35_000L,
)

internal data class BridgeRunSpec(
    val outgoingMediaId: String,
    val incomingMediaId: String,
    val outgoingEntryId: String?,
    val incomingEntryId: String?,
    val outgoingIndex: Int,
    val incomingIndex: Int,
    val outgoingIsAtmos: Boolean,
    val incomingIsAtmos: Boolean,
    val mainOverlapDurationMs: Long,
    val crossfadeMs: Long = DEFAULT_BRIDGE_CROSSFADE_MS,
    val s1StartPositionMs: Long? = null,
)

internal data class BridgePromotionResult(
    val promoted: Boolean,
    val positionBeforeMs: Long,
    val positionAfterMs: Long,
)

internal interface BridgeHost {
    val clockMs: Long
    val activePositionMs: Long
    val standbyPositionMs: Long
    val activeIndex: Int
    val standbyIndex: Int
    val activeMediaId: String?
    val standbyMediaId: String?
    val activeEntryId: String?
    val standbyEntryId: String?
    val activeVariant: BridgeSourceVariant
    val standbyVariant: BridgeSourceVariant
    val activePlaybackReady: Boolean
    val activePlaybackError: Boolean
    val standbyReady: Boolean
    val standbyError: Boolean
    val userPlayWhenReady: Boolean
    val restoreDefaultOnAbort: Boolean

    suspend fun prefetchVariant(mediaId: String, variant: BridgeSourceVariant): Boolean
    suspend fun prepareStandbyVariant(
        variant: BridgeSourceVariant,
        targetIndex: Int,
        startPositionMs: Long,
        expectedMediaId: String,
    ): Boolean
    fun startBridgeCrossfadePlayback()
    fun setActiveBridgeGain(gain: Float)
    fun setStandbyBridgeGain(gain: Float)
    fun promoteBridgeStandby(): BridgePromotionResult
    suspend fun runMainAutoMixStage(): Boolean
    fun cleanupBridgeStandby()
    fun restoreActiveBridgeDefaults(keepPlaying: Boolean)
    fun restoreDefaultSourceAfterUserPauseOrSeek()
}

internal sealed class BridgeRunResult {
    object NotNeeded : BridgeRunResult()
    data class Completed(val promotions: Int, val finalIndex: Int) : BridgeRunResult()
    data class FallbackBeforeBridgeSwitch(val reason: String) : BridgeRunResult()
    data class RolledBackToDefault(val reason: String, val promotions: Int) : BridgeRunResult()
    data class ContinuedCurrentAudible(val reason: String, val currentVariantIsSpatial: Boolean) : BridgeRunResult()
}

internal class AutoMixVariantBridgeRunner(
    private val host: BridgeHost,
    private val config: BridgeRunnerConfig = BridgeRunnerConfig(),
    private val sleep: suspend (Long) -> Unit = { ms -> delay(ms) },
) {
    private data class CrossfadeFailed(val reason: String)
    private data class CrossfadePromoted(val result: BridgePromotionResult)

    suspend fun run(spec: BridgeRunSpec): BridgeRunResult {
        val stages = buildBridgeStageSpecs(
            spec.outgoingIndex, spec.incomingIndex, spec.outgoingIsAtmos, spec.incomingIsAtmos, spec.crossfadeMs,
        )
        // Non-Atmos pairs are completely side-effect free (no prefetch, no prepare, no prepareNext).
        if (stages.isEmpty()) return BridgeRunResult.NotNeeded
        var promotions = 0
        var s1PromotedSpatial = false

        try {
            val needed = linkedSetOf<Pair<String, BridgeSourceVariant>>()
            for (stage in stages) {
                when (stage.kind) {
                    BridgeStageKind.SwitchOutgoingToSpatial ->
                        needed += spec.outgoingMediaId to BridgeSourceVariant.Spatial
                    BridgeStageKind.MainOverlap ->
                        if (stage.nextDeckVariant == BridgeSourceVariant.Spatial) {
                            needed += spec.incomingMediaId to BridgeSourceVariant.Spatial
                        }
                    BridgeStageKind.RestoreIncomingDefault ->
                        needed += spec.incomingMediaId to BridgeSourceVariant.Default
                }
            }
            for ((mediaId, variant) in needed) {
                val ok = try {
                    withTimeoutOrNull(config.prefetchTimeoutMs) { host.prefetchVariant(mediaId, variant) } ?: false
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    false
                }
                if (!ok) return fallbackBeforeSwitch("prefetch-failed:" + variant.name)
            }

            for (stage in stages) {
                currentCoroutineContext().ensureActive()
                when (stage.kind) {
                    BridgeStageKind.SwitchOutgoingToSpatial -> {
                        when (val outcome = runSameSongCrossfade(
                            nextDeckVariant = BridgeSourceVariant.Spatial,
                            expectedOutgoingVariant = BridgeSourceVariant.Default,
                            targetIndex = spec.outgoingIndex,
                            targetMediaId = spec.outgoingMediaId,
                            targetEntryId = spec.outgoingEntryId,
                            crossfadeMs = spec.crossfadeMs,
                            explicitTargetPositionMs = spec.s1StartPositionMs,
                        )) {
                            is CrossfadeFailed -> return fallbackBeforeSwitch("s1:" + outcome.reason)
                            is CrossfadePromoted -> {
                                promotions++
                                s1PromotedSpatial = true
                            }
                        }
                    }

                    BridgeStageKind.MainOverlap -> {
                        val timeoutMs = max(
                            config.mainStageMinTimeoutMs,
                            spec.mainOverlapDurationMs + config.mainStageBudgetLeadMs + config.mainStageTimeoutMarginMs,
                        )
                        val ok = try {
                            withTimeoutOrNull(timeoutMs) { host.runMainAutoMixStage() } ?: false
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (_: Exception) {
                            false
                        }
                        // If the bridge job itself was cancelled (or S2 deferred was cancelled by cancel), never rollback.
                        currentCoroutineContext().ensureActive()
                        if (!ok) {
                            host.cleanupBridgeStandby()
                            if (!s1PromotedSpatial) {
                                host.restoreActiveBridgeDefaults(keepPlaying = host.userPlayWhenReady)
                                return BridgeRunResult.FallbackBeforeBridgeSwitch("s2-failed-without-s1")
                            }
                            return rollbackS1OrKeepAudible(spec, promotions, "s2-failed-after-s1")
                        }
                        promotions++
                    }

                    BridgeStageKind.RestoreIncomingDefault -> {
                        when (val outcome = runSameSongCrossfade(
                            nextDeckVariant = BridgeSourceVariant.Default,
                            expectedOutgoingVariant = BridgeSourceVariant.Spatial,
                            targetIndex = spec.incomingIndex,
                            targetMediaId = spec.incomingMediaId,
                            targetEntryId = spec.incomingEntryId,
                            crossfadeMs = spec.crossfadeMs,
                        )) {
                            is CrossfadeFailed -> return finishContinuedCurrentAudible("s3:" + outcome.reason)
                            is CrossfadePromoted -> promotions++
                        }
                    }
                }
            }
            host.cleanupBridgeStandby()
            host.restoreActiveBridgeDefaults(keepPlaying = host.userPlayWhenReady)
            return BridgeRunResult.Completed(promotions = promotions, finalIndex = host.activeIndex)
        } catch (ce: CancellationException) {
            host.cleanupBridgeStandby()
            if (host.restoreDefaultOnAbort) host.restoreDefaultSourceAfterUserPauseOrSeek()
            host.restoreActiveBridgeDefaults(keepPlaying = host.userPlayWhenReady)
            throw ce
        } catch (t: Throwable) {
            return finishContinuedCurrentAudible("exception:" + t.javaClass.simpleName)
        }
    }

    private fun fallbackBeforeSwitch(reason: String): BridgeRunResult {
        host.cleanupBridgeStandby()
        if (host.restoreDefaultOnAbort) host.restoreDefaultSourceAfterUserPauseOrSeek()
        host.restoreActiveBridgeDefaults(keepPlaying = host.userPlayWhenReady)
        return BridgeRunResult.FallbackBeforeBridgeSwitch(reason)
    }

    private fun finishContinuedCurrentAudible(reason: String): BridgeRunResult {
        host.cleanupBridgeStandby()
        if (host.restoreDefaultOnAbort) host.restoreDefaultSourceAfterUserPauseOrSeek()
        host.restoreActiveBridgeDefaults(keepPlaying = host.userPlayWhenReady)
        return BridgeRunResult.ContinuedCurrentAudible(
            reason = reason,
            currentVariantIsSpatial = host.activeVariant == BridgeSourceVariant.Spatial,
        )
    }

    private suspend fun rollbackS1OrKeepAudible(
        spec: BridgeRunSpec,
        promotionsSoFar: Int,
        reason: String,
    ): BridgeRunResult {
        currentCoroutineContext().ensureActive()
        val prefetched = try {
            withTimeoutOrNull(config.prefetchTimeoutMs) {
                host.prefetchVariant(spec.outgoingMediaId, BridgeSourceVariant.Default)
            } ?: false
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
        if (!prefetched) return finishContinuedCurrentAudible(reason + "-rollback-prefetch-failed")
        currentCoroutineContext().ensureActive()
        val outcome = runSameSongCrossfade(
            nextDeckVariant = BridgeSourceVariant.Default,
            expectedOutgoingVariant = BridgeSourceVariant.Spatial,
            targetIndex = spec.outgoingIndex,
            targetMediaId = spec.outgoingMediaId,
            targetEntryId = spec.outgoingEntryId,
            crossfadeMs = spec.crossfadeMs,
        )
        return if (outcome is CrossfadePromoted) {
            host.cleanupBridgeStandby()
            host.restoreActiveBridgeDefaults(keepPlaying = host.userPlayWhenReady)
            BridgeRunResult.RolledBackToDefault(reason, promotionsSoFar + 1)
        } else {
            finishContinuedCurrentAudible(reason + "-rollback-source-failed")
        }
    }

    private fun abortCrossfadeBeforePromote(reason: String): CrossfadeFailed {
        host.cleanupBridgeStandby()
        host.restoreActiveBridgeDefaults(keepPlaying = host.userPlayWhenReady)
        return CrossfadeFailed(reason)
    }

    private fun tickValid(
        targetMediaId: String,
        targetEntryId: String?,
        nextDeckVariant: BridgeSourceVariant,
        expectedOutgoingVariant: BridgeSourceVariant,
    ): Boolean = bridgeCrossfadeTickStillValid(
        activeReady = host.activePlaybackReady,
        activeError = host.activePlaybackError,
        standbyReady = host.standbyReady,
        standbyError = host.standbyError,
        activeMediaId = host.activeMediaId,
        standbyMediaId = host.standbyMediaId,
        expectedMediaId = targetMediaId,
        activeEntryId = host.activeEntryId,
        standbyEntryId = host.standbyEntryId,
        expectedEntryId = targetEntryId,
        activeVariant = host.activeVariant,
        standbyVariant = host.standbyVariant,
        expectedOutgoingVariant = expectedOutgoingVariant,
        expectedIncomingVariant = nextDeckVariant,
        activePosMs = host.activePositionMs,
        standbyPosMs = host.standbyPositionMs,
        alignToleranceMs = config.crossfadeAlignToleranceMs,
    )

    private suspend fun runSameSongCrossfade(
        nextDeckVariant: BridgeSourceVariant,
        expectedOutgoingVariant: BridgeSourceVariant,
        targetIndex: Int,
        targetMediaId: String,
        targetEntryId: String?,
        crossfadeMs: Long,
        explicitTargetPositionMs: Long? = null,
    ): Any {
        currentCoroutineContext().ensureActive()
        val targetPosition = explicitTargetPositionMs ?: bridgeRendezvousTargetPositionMs(
            host.activePositionMs, crossfadeMs, config.minLeadMs,
        )
        val prepared = try {
            withTimeoutOrNull(config.prepareTimeoutMs) {
                host.prepareStandbyVariant(nextDeckVariant, targetIndex, targetPosition, targetMediaId)
            } ?: false
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            false
        }
        if (!prepared) return CrossfadeFailed("standby-prepare-failed")

        val activeLeadMs = (targetPosition - host.activePositionMs).coerceAtLeast(0L)
        val rendezvousTimeoutMs = max(config.rendezvousTimeoutMs, activeLeadMs + config.muteCheckMs + 5_000L)
        val rendezvousDeadline = host.clockMs + rendezvousTimeoutMs
        var aligned = false
        while (host.clockMs < rendezvousDeadline) {
            currentCoroutineContext().ensureActive()
            if (!host.userPlayWhenReady) return CrossfadeFailed("user-paused")
            if (host.activeIndex != targetIndex || host.standbyIndex != targetIndex ||
                host.activeMediaId != targetMediaId || host.standbyMediaId != targetMediaId
            ) {
                return CrossfadeFailed("track-or-index-changed")
            }
            if (bridgeCrossfadeAlignmentReady(
                    standbyReady = host.standbyReady && tickValid(targetMediaId, targetEntryId, nextDeckVariant, expectedOutgoingVariant),
                    activePositionMs = host.activePositionMs,
                    standbyPositionMs = host.standbyPositionMs,
                    targetPositionMs = targetPosition,
                    toleranceMs = config.crossfadeAlignToleranceMs,
                )
            ) {
                aligned = true
                break
            }
            sleep(config.tickMs)
        }
        if (!aligned) return CrossfadeFailed("rendezvous-timeout-or-misaligned")

        host.startBridgeCrossfadePlayback()
        // Mute warm-up: verify standby clock actually advances and stays aligned before opening fade.
        val muteStartClock = host.clockMs
        val standbyAtMuteStart = host.standbyPositionMs
        while (host.clockMs - muteStartClock < config.muteCheckMs) {
            currentCoroutineContext().ensureActive()
            if (!host.userPlayWhenReady ||
                !tickValid(targetMediaId, targetEntryId, nextDeckVariant, expectedOutgoingVariant)
            ) {
                return abortCrossfadeBeforePromote("mute-check-tick-failed")
            }
            sleep(config.tickMs)
        }
        if (host.standbyPositionMs <= standbyAtMuteStart) {
            return abortCrossfadeBeforePromote("standby-position-did-not-advance")
        }

        val startedAt = host.clockMs
        val duration = crossfadeMs.coerceAtLeast(1L)
        while (true) {
            currentCoroutineContext().ensureActive()
            if (!host.userPlayWhenReady ||
                !tickValid(targetMediaId, targetEntryId, nextDeckVariant, expectedOutgoingVariant)
            ) {
                return abortCrossfadeBeforePromote("fade-tick-check-failed")
            }
            val progress = ((host.clockMs - startedAt).toDouble() / duration.toDouble()).coerceIn(0.0, 1.0)
            val gains = bridgeEqualPowerGains(progress)
            host.setActiveBridgeGain(gains.first.toFloat())
            host.setStandbyBridgeGain(gains.second.toFloat())
            if (progress >= 1.0) break
            sleep(config.tickMs)
        }
        if (!tickValid(targetMediaId, targetEntryId, nextDeckVariant, expectedOutgoingVariant)) {
            return abortCrossfadeBeforePromote("pre-promote-check-failed")
        }
        val result = host.promoteBridgeStandby()
        return if (result.promoted &&
            bridgeHandoffPositionDeltaWithin(result.positionBeforeMs, result.positionAfterMs, config.maxHandoffPositionDeltaMs)
        ) {
            CrossfadePromoted(result)
        } else {
            CrossfadeFailed("handoff-delta-out-of-bounds")
        }
    }
}
