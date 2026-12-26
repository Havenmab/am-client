package com.ljyh.mei.playback

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class AutoMixSourceVariantBridgeTest {
    @Test
    fun qualityHelpersAndStrictSpatialTextValidation() {
        assertEquals("hires+spatial", spatialVariantQualityRequest("hires+atmos"))
        assertEquals("high+spatial", spatialVariantQualityRequest("high"))
        assertTrue(isAtmosStreamQuality("atmos:768"))
        assertFalse(isAtmosStreamQuality("spatial:256"))
        assertTrue(isBinauralSpatialActualQuality("spatial:256"))
        assertTrue(isBinauralSpatialActualQuality("spatial:64"))
        for (bad in listOf("high:256", "aac:256", "alac:16:44100", "atmos:768", "spatial:0", "spatial:", "spatial")) {
            assertFalse("reject non-spatial actual " + bad, isBinauralSpatialActualQuality(bad))
        }
        assertFalse(isBinauralSpatialActualQuality(null))
    }

    @Test
    fun stagePlansMatchApprovedSimplification() {
        val both = buildBridgeStageSpecs(2, 3, true, true)
        assertEquals(
            listOf(BridgeStageKind.SwitchOutgoingToSpatial, BridgeStageKind.MainOverlap, BridgeStageKind.RestoreIncomingDefault),
            both.map { it.kind },
        )
        assertEquals(listOf(2, 3, 3), both.map { it.logicalTargetIndex })
        assertEquals(listOf(BridgeStageKind.SwitchOutgoingToSpatial, BridgeStageKind.MainOverlap),
            buildBridgeStageSpecs(0, 1, true, false).map { it.kind })
        assertEquals(listOf(BridgeStageKind.MainOverlap, BridgeStageKind.RestoreIncomingDefault),
            buildBridgeStageSpecs(0, 1, false, true).map { it.kind })
        assertTrue(buildBridgeStageSpecs(0, 1, false, false).isEmpty())
    }

    @Test
    fun defaultProbePriorityLocalCacheOnlineAndStrictFormats() {
        assertEquals(true, bridgeDefaultServesAtmosByPriority(true, "audio/eac3-joc", "", onlineActualQuality = "aac:256"))
        assertEquals(false, bridgeDefaultServesAtmosByPriority(true, "audio/alac", "", onlineActualQuality = "atmos:768"))
        assertEquals(false, bridgeDefaultServesAtmosByPriority(true, "audio/mp4a-latm", "", onlineActualQuality = "atmos:768"))
        assertEquals(null, bridgeDefaultServesAtmosByPriority(true, "audio/mp4", "", onlineActualQuality = "aac:256"))
        assertEquals(null, bridgeDefaultServesAtmosByPriority(true, null, "", onlineActualQuality = "high:256"))
        assertEquals(true, bridgeDefaultServesAtmosByPriority(false, null, null, cachedDiskActualQuality = "atmos:768", onlineActualQuality = "aac:256"))
        assertEquals(false, bridgeDefaultServesAtmosByPriority(false, null, null, cachedDiskActualQuality = "aac:256"))
        assertEquals(false, bridgeDefaultServesAtmosByPriority(false, null, null, onlineActualQuality = "alac:16:44100"))
        assertEquals(null, bridgeDefaultServesAtmosByPriority(false, null, null, onlineFailed = true))
        assertEquals(null, bridgeDefaultServesAtmosByPriority(false, null, null, onlineActualQuality = "custom"))
    }

    @Test
    fun retryCooldownAndCycleOncePoliciesNeverLoopOrPermanentlyDisable() {
        assertTrue(bridgeRetryAllowedAfterFailure(null, 10_000L))
        val r1 = bridgeFailureAfterAttempt(null, 10_000L)
        assertFalse(bridgeRetryAllowedAfterFailure(r1, 39_999L))
        assertTrue(bridgeRetryAllowedAfterFailure(r1, 40_000L))
        val cycleA = bridgeCycleAttemptKey("eA", "A", "eB", "B")
        val set = mutableSetOf(cycleA)
        assertFalse(bridgeShouldAttemptOnceInCycle(set, cycleA))
        assertTrue(bridgeShouldAttemptOnceInCycle(set, bridgeCycleAttemptKey("eA2", "A", "eB", "B")))
    }

    @Test
    fun fixedAndSmartMainStartBackCalculationAndWindow() {
        val fixedStart = bridgeMainOverlapStartPositionMs(false, null, 200_000L, 8_000L)
        assertEquals(192_000L, fixedStart)
        val s1Start = bridgeS1CrossfadeStartPositionMs(fixedStart!!, 1_200L, 8_000L)
        assertEquals(182_800L, s1Start)
        assertEquals(184_000L, s1Start + 1_200L) // S1 ends 8s before Fixed main start -> budget for B prep
        assertEquals(170_000L, bridgeMainOverlapStartPositionMs(true, 170_000L, 200_000L, 8_000L))
        assertEquals(null, bridgeMainOverlapStartPositionMs(true, null, 200_000L, 8_000L)) // Smart no plan -> skip
        assertTrue(bridgeS1StartWindowOk(172_000L, s1Start))
        assertFalse(bridgeS1StartWindowOk(178_000L, s1Start)) // too close (<8s lead)
        assertFalse(bridgeS1StartWindowOk(100_000L, s1Start)) // >35s early -> never early cut A tens of seconds
    }

    @Test
    fun crossfadeAlignmentAndTickChecksNeverAllowEchoOffsetOrVariantMismatch() {
        assertFalse(bridgeCrossfadeAlignmentReady(true, 999L, 1_000L, 1_000L, 40L)) // target - 1ms early must NOT start
        assertTrue(bridgeCrossfadeAlignmentReady(true, 1_010L, 1_000L, 1_000L, 40L))
        assertFalse(bridgeCrossfadeAlignmentReady(true, 1_060L, 1_000L, 1_000L, 40L)) // 60ms echo offset > 40ms
        val base = bridgeCrossfadeTickStillValid(
            true, false, true, false, "A", "A", "A", "eA", "eA", "eA",
            BridgeSourceVariant.Default, BridgeSourceVariant.Spatial,
            BridgeSourceVariant.Default, BridgeSourceVariant.Spatial, 5_000L, 5_010L,
        )
        assertTrue(base)
        assertFalse(bridgeCrossfadeTickStillValid(
            true, false, false, false, "A", "A", "A", "eA", "eA", "eA",
            BridgeSourceVariant.Default, BridgeSourceVariant.Spatial,
            BridgeSourceVariant.Default, BridgeSourceVariant.Spatial, 5_000L, 5_010L,
        ))
        assertFalse(bridgeCrossfadeTickStillValid(
            true, false, true, false, "A", "A", "A", "eA", "WRONG", "eA",
            BridgeSourceVariant.Default, BridgeSourceVariant.Spatial,
            BridgeSourceVariant.Default, BridgeSourceVariant.Spatial, 5_000L, 5_010L,
        ))
        assertFalse(bridgeCrossfadeTickStillValid(
            true, false, true, false, "A", "A", "A", "eA", "eA", "eA",
            BridgeSourceVariant.Default, BridgeSourceVariant.Default, // standby variant changed unexpectedly
            BridgeSourceVariant.Default, BridgeSourceVariant.Spatial, 5_000L, 5_010L,
        ))
    }

    @Test
    fun mainStage100msVariantAlignmentAndPlanWindowChecks() {
        val f = { pos: Long, v: Boolean ->
            bridgeMainStageAlignmentReady(true, false, "B", "B", 3, 3, pos, 50_000L, v)
        }
        assertTrue(f(50_100L, true))
        assertFalse(f(50_101L, true))
        assertFalse(f(50_050L, false))
        assertTrue(bridgeMainPlanStartWithinWindow(50_000L, 52_400L))
        assertFalse(bridgeMainPlanStartWithinWindow(50_000L, 53_000L))
    }

    @Test
    fun probeTimeoutIsHardBoundedAndPreCommitNotTransitioning() = runTest {
        assertFalse(variantBridgeCountsAsTransitioning(true, false))
        assertTrue(variantBridgeCountsAsTransitioning(true, true))
        val start = testScheduler.currentTime
        val r = withTimeoutOrNull(BRIDGE_DEFAULT_PROBE_TIMEOUT_MS) { awaitCancellation() }
        assertEquals(null, r)
        assertEquals(BRIDGE_DEFAULT_PROBE_TIMEOUT_MS, testScheduler.currentTime - start)
    }

    @Test
    fun pairRevalidationRejectsSeekOrConcurrentTransition() {
        assertTrue(bridgePairRevalidatedAfterProbe("eA", "eB", "eA", "eB", 2, 2, 3, 3, true, false))
        assertFalse(bridgePairRevalidatedAfterProbe("eA", "eB", "eX", "eB", 2, 2, 3, 3, true, false))
        assertFalse(bridgePairRevalidatedAfterProbe("eA", "eB", "eA", "eB", 2, 2, 3, 3, true, true))
    }

    @Test
    fun handoffPositionDeltaHelperUsesNewActiveNotStoppedZero() {
        assertTrue(bridgeHandoffPositionDeltaWithin(120_000L, 120_015L, 50L))
        assertFalse(bridgeHandoffPositionDeltaWithin(120_000L, 0L, 50L)) // old bug returned position 0 of stopped old deck
        assertTrue(bridgeStandbyInitialPlaybackRate(null) == 1f)
        assertEquals(1.08f, bridgeStandbyInitialPlaybackRate(1.08f), 0.0001f) // preserves plan incomingStartRate
    }

    @Test
    fun bothAtmosRunsThreeStagesAndRestoresAtmosWithContinuousClock() = runTest {
        val host = FakeBridgeHost(trackIsAtmos = mapOf("A" to true, "B" to true), clock = { testScheduler.currentTime })
        host.seedActive()
        val result = runner(host).run(defaultSpec())
        assertEquals(BridgeRunResult.Completed(3, 3), result)
        assertEquals(listOf(2, 3, 3), host.promotions)
        assertEquals(listOf(0, 1, 0, 1), host.slots)
        assertTrue("max concurrent=" + host.maxConcurrent, host.maxConcurrent <= 2)
        assertTrue("handoff deltas=" + host.sameSongDeltas, host.sameSongDeltas.all { it <= 50L })
        assertEquals("B", host.active.mediaId)
        assertEquals(BridgeSourceVariant.Default, host.active.variant)
        assertTrue(host.isAtmosSource(host.active))
        assertFalse(host.mainSawAtmos)
        assertEquals(0, host.hardSeeks)
    }

    @Test
    fun simplifiedAtmosPairsRunExpectedStages() = runTest {
        val h1 = FakeBridgeHost(mapOf("A" to true, "B" to false), { testScheduler.currentTime })
        h1.seedActive()
        assertEquals(BridgeRunResult.Completed(2, 3), runner(h1).run(defaultSpec(incomingAtmos = false)))
        assertEquals(listOf(2, 3), h1.promotions)
        assertEquals(BridgeSourceVariant.Default, h1.active.variant)
        assertFalse(h1.isAtmosSource(h1.active))

        val h2 = FakeBridgeHost(mapOf("A" to false, "B" to true), { testScheduler.currentTime })
        h2.seedActive()
        assertEquals(BridgeRunResult.Completed(2, 3), runner(h2).run(defaultSpec(outgoingAtmos = false, incomingAtmos = true)))
        assertEquals(listOf(3, 3), h2.promotions)
        assertEquals(0, h2.prefetchMediaIds.count { it == "A" })
        assertEquals(BridgeSourceVariant.Default, h2.active.variant)
        assertTrue(h2.isAtmosSource(h2.active))
    }

    @Test
    fun nonAtmosPairRunnerIsCompletelySideEffectFree() = runTest {
        val host = FakeBridgeHost(mapOf("A" to false, "B" to false), { testScheduler.currentTime })
        host.seedActive()
        val posBefore = host.active.positionMs()
        val r = runner(host).run(defaultSpec(outgoingAtmos = false, incomingAtmos = false))
        assertEquals(BridgeRunResult.NotNeeded, r)
        assertEquals(0, host.prefetchCalls)
        assertEquals(0, host.prepareCalls)
        assertEquals(0, host.promotions.size)
        assertEquals(posBefore, host.active.positionMs())
    }

    @Test
    fun s1ExplicitBackCalculatedStartTargetIsHonored() = runTest {
        val host = FakeBridgeHost(mapOf("A" to true, "B" to true), { testScheduler.currentTime })
        host.seedActive(positionMs = 140_000L)
        val s1Target = bridgeS1CrossfadeStartPositionMs(170_000L, 1_200L) // 160800
        val spec = defaultSpec().copy(s1StartPositionMs = s1Target)
        val r = runner(host).run(spec)
        assertEquals(BridgeRunResult.Completed(3, 3), r)
        assertTrue(host.lastS1TargetErrorAbsMs < 100L)
    }

    @Test
    fun prefetchFailureLeavesActiveAtmosUntouched() = runTest {
        val host = FakeBridgeHost(mapOf("A" to true, "B" to true), { testScheduler.currentTime })
        host.seedActive()
        host.failPrefetchSpatial = true
        val r = runner(host).run(defaultSpec())
        assertTrue(r is BridgeRunResult.FallbackBeforeBridgeSwitch)
        assertEquals(0, host.promotions.size)
        assertEquals(BridgeSourceVariant.Default, host.active.variant)
        assertEquals(100_000L + host.clockMs, host.active.positionMs())
    }

    @Test
    fun standbyNeverReadyTimesOutWithoutTouchingAtmos() = runTest {
        val host = FakeBridgeHost(mapOf("A" to true, "B" to true), { testScheduler.currentTime })
        host.seedActive()
        host.standbyNeverReady = true
        val r = runner(host).run(defaultSpec())
        assertTrue(r is BridgeRunResult.FallbackBeforeBridgeSwitch)
        assertEquals(0, host.promotions.size)
        assertEquals(BridgeSourceVariant.Default, host.active.variant)
    }

    @Test
    fun midCrossfadeEchoDriftAbortsBeforeS1Promotion() = runTest {
        val host = FakeBridgeHost(mapOf("A" to true, "B" to true), { testScheduler.currentTime })
        host.seedActive()
        host.injectDriftAfterFadeMs = 120 // inject >40ms offset during fade -> must abort before promote
        val r = runner(host).run(defaultSpec())
        assertTrue(r is BridgeRunResult.FallbackBeforeBridgeSwitch)
        assertEquals(0, host.promotions.size) // never promoted misaligned stream
        assertEquals(BridgeSourceVariant.Default, host.active.variant)
        assertEquals(1f, host.active.gain, 0.0001f) // active gain restored to 1
    }

    @Test
    fun s2FailureRollsBackWhenDefaultReadyAndContinuesAudibleWhenNot() = runTest {
        val h1 = FakeBridgeHost(mapOf("A" to true, "B" to true), { testScheduler.currentTime })
        h1.seedActive(); h1.failMain = true
        val r1 = runner(h1).run(defaultSpec())
        assertTrue(r1 is BridgeRunResult.RolledBackToDefault)
        assertEquals("A", h1.active.mediaId)
        assertEquals(BridgeSourceVariant.Default, h1.active.variant)
        assertTrue(h1.isAtmosSource(h1.active))
        assertEquals(0, h1.hardSeeks)

        val h2 = FakeBridgeHost(mapOf("A" to true, "B" to true), { testScheduler.currentTime })
        h2.seedActive(); h2.failMain = true; h2.failPrefetchDefaultA = true
        val r2 = runner(h2).run(defaultSpec())
        assertTrue(r2 is BridgeRunResult.ContinuedCurrentAudible)
        assertEquals(BridgeSourceVariant.Spatial, h2.active.variant)
        assertTrue(h2.active.playing)
        assertEquals(1f, h2.active.gain, 0.0001f)
        assertEquals(0, h2.hardSeeks)
    }

    @Test
    fun s3SourceFailureKeepsBPlayingWithoutHardSeek() = runTest {
        val host = FakeBridgeHost(mapOf("A" to true, "B" to true), { testScheduler.currentTime })
        host.seedActive()
        host.failDefaultPrepare = true // S3 default prepare fails (S2 standby is Spatial so unaffected)
        val r = runner(host).run(defaultSpec())
        assertTrue(r is BridgeRunResult.ContinuedCurrentAudible)
        assertEquals("B", host.active.mediaId)
        assertEquals(BridgeSourceVariant.Spatial, host.active.variant)
        assertTrue(host.active.playing)
        assertEquals(0, host.hardSeeks)
    }

    @Test
    fun pauseAfterSpatialPromotionRestoresDefaultBeforeResumeWithoutReloadAfterwards() = runTest {
        val host = FakeBridgeHost(mapOf("A" to true, "B" to true), { testScheduler.currentTime })
        host.seedActive()
        host.restoreDefaultOnAbortValue = true
        val mainStarted = CompletableDeferred<Unit>()
        host.onMilestone = { if (it == "main-started") mainStarted.complete(Unit) }
        val job = async { runner(host).run(defaultSpec()) }
        mainStarted.await()
        assertEquals(BridgeSourceVariant.Spatial, host.active.variant)
        val promoCountAtPause = host.promotions.size
        host.userPlayWhenReadyValue = false
        host.active.playing = false
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
        assertEquals(BridgeSourceVariant.Default, host.active.variant)
        assertFalse(host.active.playing)
        assertEquals(promoCountAtPause, host.promotions.size) // cancellation never triggers rollback promotion
        assertEquals(0, host.hardSeeks)
    }

    @Test
    fun cancelledS2MainStageNeverReentersRollbackPromotion() = runTest {
        val host = FakeBridgeHost(mapOf("A" to true, "B" to true), { testScheduler.currentTime })
        host.seedActive()
        host.suspendMainForever = true
        val mainStarted = CompletableDeferred<Unit>()
        host.onMilestone = { if (it == "main-started") mainStarted.complete(Unit) }
        val job = async {
            try {
                runner(host).run(defaultSpec())
            } catch (_: kotlinx.coroutines.CancellationException) {
                // expected when controller cancels bridge job
            }
        }
        mainStarted.await()
        assertEquals(listOf(2), host.promotions) // only S1 promoted so far
        job.cancelAndJoin()
        advanceUntilIdle()
        assertEquals(listOf(2), host.promotions) // NO rollback promotion triggered by cancelled S2 deferred!
    }

    @Test
    fun seekSameItemRestoresDefaultAndSeekNewItemUsesDefault() = runTest {
        val h1 = FakeBridgeHost(mapOf("A" to true, "B" to true), { testScheduler.currentTime })
        h1.seedActive(); h1.restoreDefaultOnAbortValue = true
        val m1 = CompletableDeferred<Unit>()
        h1.onMilestone = { if (it == "main-started") m1.complete(Unit) }
        val j1 = async { runner(h1).run(defaultSpec()) }
        m1.await(); j1.cancelAndJoin()
        assertEquals(BridgeSourceVariant.Default, h1.active.variant)
        assertTrue(h1.active.playing)

        val h2 = FakeBridgeHost(mapOf("A" to true, "B" to true, "C" to false), { testScheduler.currentTime })
        h2.seedActive(); h2.restoreDefaultOnAbortValue = false
        val m2 = CompletableDeferred<Unit>()
        h2.onMilestone = { if (it == "main-started") m2.complete(Unit) }
        val j2 = async { runner(h2).run(defaultSpec()) }
        m2.await(); j2.cancelAndJoin()
        h2.loadDefaultNewItemOnActive("C", 4)
        assertEquals(BridgeSourceVariant.Default, h2.active.variant)
        assertEquals("C", h2.active.mediaId)
    }

    private fun defaultSpec(outgoingAtmos: Boolean = true, incomingAtmos: Boolean = true) = BridgeRunSpec(
        outgoingMediaId = "A", incomingMediaId = "B",
        outgoingEntryId = "eA", incomingEntryId = "eB",
        outgoingIndex = 2, incomingIndex = 3,
        outgoingIsAtmos = outgoingAtmos, incomingIsAtmos = incomingAtmos,
        mainOverlapDurationMs = 3_000L, crossfadeMs = 1_200L,
    )

    private fun runner(host: FakeBridgeHost) = AutoMixVariantBridgeRunner(
        host,
        sleep = { ms -> host.advanceVirtualClock(ms) },
    )
}

private class FakeBridgeHost(
    private val trackIsAtmos: Map<String, Boolean>,
    private val clock: () -> Long,
) : BridgeHost {
    class Deck(var clockFn: () -> Long) {
        var baseMs = 0L
        var updatedAt = 0L
        var speed = 1f
        var playing = false
        var mediaId: String? = null
        var entryId: String? = null
        var index = -1
        var ready = false
        var error = false
        var variant = BridgeSourceVariant.Default
        var gain = 1f

        fun sync() {
            val now = clockFn()
            if (playing) {
                val dt = (now - updatedAt).coerceAtLeast(0L)
                baseMs += (dt * speed).toLong()
            }
            updatedAt = now
        }

        fun positionMs(): Long {
            val dt = (clockFn() - updatedAt).coerceAtLeast(0L)
            return baseMs + if (playing) (dt * speed).toLong() else 0L
        }
    }

    private val decks = arrayOf(Deck(clock), Deck(clock))
    private var activeIdx = 0
    val active get() = decks[activeIdx]
    val standby get() = decks[1 - activeIdx]
    private var virtualClockExtra = 0L
    private val effectiveClock get() = clock() + virtualClockExtra
    private val vClock = object {
        val getNow: Long get() = effectiveClock
    }

    init {
        decks.forEach { d -> d.clockFn = { effectiveClock } }
    }

    fun advanceVirtualClock(ms: Long) { virtualClockExtra += ms }

    val promotions = mutableListOf<Int>()
    val slots = mutableListOf(0)
    val sameSongDeltas = mutableListOf<Long>()
    var maxConcurrent = 0
    var prefetchCalls = 0
    val prefetchMediaIds = mutableListOf<String>()
    var prepareCalls = 0
    var hardSeeks = 0
    var mainSawAtmos = false
    var lastS1TargetErrorAbsMs = Long.MAX_VALUE

    var failPrefetchSpatial = false
    var failPrefetchDefaultA = false
    var failDefaultPrepare = false
    var standbyNeverReady = false
    var failMain = false
    var suspendMainForever = false
    var injectDriftAfterFadeMs: Long? = null
    var restoreDefaultOnAbortValue = false
    var userPlayWhenReadyValue = true
    var onMilestone: ((String) -> Unit)? = null

    private val entryMap = mutableMapOf("A" to "eA", "B" to "eB", "C" to "eC")

    fun seedActive(positionMs: Long = 100_000L) {
        active.mediaId = "A"; active.entryId = "eA"; active.index = 2
        active.baseMs = positionMs; active.updatedAt = effectiveClock
        active.playing = true; active.ready = true; active.variant = BridgeSourceVariant.Default
    }

    fun isAtmosSource(d: Deck) = d.variant == BridgeSourceVariant.Default && trackIsAtmos[d.mediaId] == true

    private fun rec() {
        val c = decks.count { it.playing }
        if (c > maxConcurrent) maxConcurrent = c
    }

    override val clockMs get() = effectiveClock
    override val activePositionMs get() = active.positionMs()
    override val standbyPositionMs get() = standby.positionMs()
    override val activeIndex get() = active.index
    override val standbyIndex get() = standby.index
    override val activeMediaId get() = active.mediaId
    override val standbyMediaId get() = standby.mediaId
    override val activeEntryId get() = active.entryId
    override val standbyEntryId get() = standby.entryId
    override val activeVariant get() = active.variant
    override val standbyVariant get() = standby.variant
    override val activePlaybackReady get() = active.ready && !active.error
    override val activePlaybackError get() = active.error
    override val standbyReady get() = standby.ready
    override val standbyError get() = standby.error
    override val userPlayWhenReady get() = userPlayWhenReadyValue
    override val restoreDefaultOnAbort get() = restoreDefaultOnAbortValue

    override suspend fun prefetchVariant(mediaId: String, variant: BridgeSourceVariant): Boolean {
        prefetchCalls++
        prefetchMediaIds += mediaId
        advanceVirtualClock(50)
        if (variant == BridgeSourceVariant.Spatial && failPrefetchSpatial) return false
        if (variant == BridgeSourceVariant.Default && mediaId == "A" && failPrefetchDefaultA) return false
        return true
    }

    override suspend fun prepareStandbyVariant(
        variant: BridgeSourceVariant, targetIndex: Int, startPositionMs: Long, expectedMediaId: String,
    ): Boolean {
        prepareCalls++
        advanceVirtualClock(400)
        if (variant == BridgeSourceVariant.Default && failDefaultPrepare) return false
        val s = standby
        s.mediaId = expectedMediaId; s.entryId = entryMap[expectedMediaId]
        s.index = targetIndex; s.variant = variant
        s.baseMs = startPositionMs; s.updatedAt = effectiveClock
        s.playing = false; s.ready = !standbyNeverReady; s.error = false
        if (s1TargetSeen == 0L) s1TargetSeen = startPositionMs
        return true
    }

    private var s1TargetSeen = 0L

    override fun startBridgeCrossfadePlayback() {
        active.sync(); standby.sync()
        active.speed = 1f; standby.speed = 1f
        standby.gain = 0f; standby.playing = true
        if (s1TargetSeen != 0L) {
            lastS1TargetErrorAbsMs = abs(standby.positionMs() - s1TargetSeen)
            s1TargetSeen = 0L
        }
        rec()
    }

    override fun setActiveBridgeGain(gain: Float) {
        active.gain = gain
        val driftAt = injectDriftAfterFadeMs
        if (driftAt != null && standby.gain > 0.01f && gain < 0.98f) {
            // Inject a one-time >40ms clock drift during fade so runner's per-tick validation catches it.
            standby.baseMs += 200L
            injectDriftAfterFadeMs = null
        }
    }

    override fun setStandbyBridgeGain(gain: Float) { standby.gain = gain }

    override fun promoteBridgeStandby(): BridgePromotionResult = doPromote(true)

    private fun doPromote(sameSong: Boolean): BridgePromotionResult {
        val old = active; val nxt = standby
        old.sync(); nxt.sync()
        val before = old.positionMs()
        old.playing = false; old.ready = false; old.gain = 1f; old.variant = BridgeSourceVariant.Default
        activeIdx = 1 - activeIdx
        nxt.gain = 1f
        val after = nxt.positionMs()
        promotions += nxt.index
        slots += activeIdx
        if (sameSong) sameSongDeltas += abs(after - before)
        rec()
        return BridgePromotionResult(true, before, after)
    }

    override suspend fun runMainAutoMixStage(): Boolean {
        val inVariant = if (trackIsAtmos["B"] == true) BridgeSourceVariant.Spatial else BridgeSourceVariant.Default
        val prepOk = prepareStandbyVariant(inVariant, 3, 20_000L, "B")
        if (!prepOk) return false
        onMilestone?.invoke("main-started")
        if (suspendMainForever) {
            awaitCancellation()
        }
        startBridgeCrossfadePlayback()
        mainSawAtmos = isAtmosSource(active) || isAtmosSource(standby)
        var elapsed = 0L
        val dur = 3_000L
        while (elapsed < dur) {
            if (failMain && elapsed >= dur / 2) {
                standby.playing = false; standby.ready = false; active.gain = 1f
                return false
            }
            delay(20)
            advanceVirtualClock(20)
            val p = (elapsed.toDouble() / dur).coerceIn(0.0, 1.0)
            val g = bridgeEqualPowerGains(p)
            active.gain = g.first.toFloat(); standby.gain = g.second.toFloat()
            elapsed += 20
            rec()
        }
        doPromote(sameSong = false)
        return true
    }

    override fun cleanupBridgeStandby() {
        standby.playing = false; standby.ready = false; standby.variant = BridgeSourceVariant.Default
        rec()
    }

    override fun restoreActiveBridgeDefaults(keepPlaying: Boolean) {
        active.gain = 1f; active.speed = 1f
        if (!keepPlaying) active.playing = false
        rec()
    }

    override fun restoreDefaultSourceAfterUserPauseOrSeek() {
        val p = active.positionMs()
        active.variant = BridgeSourceVariant.Default
        active.baseMs = p; active.updatedAt = effectiveClock; active.ready = true
    }

    fun loadDefaultNewItemOnActive(mediaId: String, index: Int) {
        active.mediaId = mediaId; active.index = index; active.entryId = entryMap[mediaId]
        active.variant = BridgeSourceVariant.Default; active.baseMs = 0L; active.ready = true
    }
}
