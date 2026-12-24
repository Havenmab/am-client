package com.ljyh.mei.playback

import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.ljyh.mei.constants.AudioOutputMode
import com.ljyh.mei.constants.AudioOutputModeKey
import com.ljyh.mei.constants.AutoMixCore
import com.ljyh.mei.constants.AutoMixCoreKey
import com.ljyh.mei.constants.AutoMixDurationKey
import com.ljyh.mei.constants.AutoMixEnabledKey
import com.ljyh.mei.constants.AutoMixFadeCurve
import com.ljyh.mei.constants.AutoMixFadeCurveKey
import com.ljyh.mei.constants.AutoMixMode
import com.ljyh.mei.constants.AutoMixModeKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sqrt

class AutoMixDecisionTest {
    @Test
    fun bitPerfectSuspendsAutoMixWithoutChangingTheStoredPreference() {
        val preferences = mutablePreferencesOf(AutoMixEnabledKey to true)
        AudioOutputMode.entries.forEach { mode ->
            preferences[AudioOutputModeKey] = mode.name
            assertEquals(mode != AudioOutputMode.UsbBitPerfect, preferences.toAutoMixConfiguration().enabled)
            assertTrue(preferences[AutoMixEnabledKey] == true)
        }
        preferences[AudioOutputModeKey] = "unknown-future-output"
        assertTrue(preferences.toAutoMixConfiguration().enabled)
        preferences[AutoMixEnabledKey] = false
        assertFalse(preferences.toAutoMixConfiguration().enabled)
    }

    @Test
    fun autoMixCoreDefaultsTo26AndStoresTheSelectedCore() {
        val preferences = mutablePreferencesOf()
        val defaults = preferences.toAutoMixConfiguration()
        assertEquals(AutoMixCore.Core26, defaults.core)
        // Smart (automatic transition) with the equal-power crossfade curve is the default mode.
        assertEquals(AutoMixMode.Smart, defaults.mode)
        assertEquals(AutoMixFadeCurve.EqualPower, defaults.fadeCurve)
        assertEquals(8_000L, defaults.durationMs)
        assertFalse(defaults.enabled)

        preferences[AutoMixCoreKey] = AutoMixCore.Core27.name
        assertEquals(AutoMixCore.Core27, preferences.toAutoMixConfiguration().core)
    }

    @Test
    fun autoMixModeAndFadeCurvePreferencesDriveTheConfiguration() {
        val preferences = mutablePreferencesOf()
        // Unset keys fall back to Smart / EqualPower.
        assertEquals(AutoMixMode.Smart, preferences.toAutoMixConfiguration().mode)
        assertEquals(AutoMixFadeCurve.EqualPower, preferences.toAutoMixConfiguration().fadeCurve)

        // 自动过渡 (Smart) and 交叉淡入淡出 (Fixed) round-trip through AutoMixModeKey.
        for (mode in AutoMixMode.entries) {
            preferences[AutoMixModeKey] = mode.name
            assertEquals(mode, preferences.toAutoMixConfiguration().mode)
        }
        // An unknown stored value degrades to the Smart default instead of crashing.
        preferences[AutoMixModeKey] = "unknown-future-mode"
        assertEquals(AutoMixMode.Smart, preferences.toAutoMixConfiguration().mode)

        // 等功率 / 平滑 / 线性 round-trip through AutoMixFadeCurveKey.
        for (curve in AutoMixFadeCurve.entries) {
            preferences[AutoMixFadeCurveKey] = curve.name
            assertEquals(curve, preferences.toAutoMixConfiguration().fadeCurve)
        }
        preferences[AutoMixFadeCurveKey] = "unknown-future-curve"
        assertEquals(AutoMixFadeCurve.EqualPower, preferences.toAutoMixConfiguration().fadeCurve)
    }

    @Test
    fun fixedCrossfadeDurationIsClampedToTheSliderRange() {
        val preferences = mutablePreferencesOf()
        assertEquals(8_000L, preferences.toAutoMixConfiguration().durationMs)
        preferences[AutoMixDurationKey] = 0f
        assertEquals(1_000L, preferences.toAutoMixConfiguration().durationMs)
        preferences[AutoMixDurationKey] = 20f
        assertEquals(12_000L, preferences.toAutoMixConfiguration().durationMs)
        preferences[AutoMixDurationKey] = 5.5f
        assertEquals(5_500L, preferences.toAutoMixConfiguration().durationMs)
    }

    @Test
    fun fixedCrossfadeStartsInsideTheConfiguredWindow() {
        // 交叉淡入淡出 (Fixed): no plan is used; the configured duration owns the trigger window
        // (remainingMs in 1..durationMs). The controller passes smartMode = (mode == Smart).
        val configuration = mutablePreferencesOf(
            AutoMixEnabledKey to true,
            AutoMixModeKey to AutoMixMode.Fixed.name,
            AutoMixDurationKey to 6f,
        ).toAutoMixConfiguration()
        assertEquals(AutoMixMode.Fixed, configuration.mode)
        assertEquals(6_000L, configuration.durationMs)
        fun begin(remaining: Long, plan: SmartAutoMixPlan? = null) = autoMixShouldBeginTransition(
            smartMode = configuration.mode == AutoMixMode.Smart,
            plan = plan,
            planResolved = true,
            fallbackBehavior = AutoMixFallbackBehavior.Normal,
            currentPositionMs = 0L,
            remainingMs = remaining,
            durationMs = configuration.durationMs,
            shortFallbackDurationMs = 3_000L,
        )
        assertFalse(begin(6_001L))
        assertTrue(begin(6_000L))
        assertTrue(begin(1L))
        assertFalse(begin(0L))
        assertFalse(begin(-500L))
        // Fixed ignores any resolved plan: even a plan that would wait until 118 s starts the
        // fixed crossfade as soon as the 6 s window opens.
        val plan = SmartAutoMixPlan(
            outgoingStartMs = 118_000L,
            incomingStartMs = 0L,
            durationMs = 2_000L,
            outgoingEndRate = 1f,
            incomingStartRate = 1f,
            confidence = 1.0,
        )
        assertTrue(begin(5_000L, plan))
    }

    @Test
    fun automaticModeWaitsForAPlanAndNeverUsesTheFixedWindow() {
        // 自动过渡 (Smart): production always passes AutoMixFallbackBehavior.Normal, so the fixed
        // crossfade window never starts a transition before the decision arrives or after every
        // tier declined; only a resolved plan owns its outgoing start.
        val configuration = mutablePreferencesOf(
            AutoMixEnabledKey to true,
            AutoMixModeKey to AutoMixMode.Smart.name,
        ).toAutoMixConfiguration()
        assertEquals(AutoMixMode.Smart, configuration.mode)
        fun begin(plan: SmartAutoMixPlan?, planResolved: Boolean, current: Long, remaining: Long) =
            autoMixShouldBeginTransition(
                smartMode = configuration.mode == AutoMixMode.Smart,
                plan = plan,
                planResolved = planResolved,
                fallbackBehavior = AutoMixFallbackBehavior.Normal,
                currentPositionMs = current,
                remainingMs = remaining,
                durationMs = configuration.durationMs,
                shortFallbackDurationMs = 3_000L,
            )
        // Pending analysis: even inside the fixed window nothing starts.
        assertFalse(begin(plan = null, planResolved = false, current = 116_000L, remaining = 1_000L))
        // Analysis settled without a plan: still no timer fallback.
        assertFalse(begin(plan = null, planResolved = true, current = 116_000L, remaining = 1_000L))
        assertFalse(begin(plan = null, planResolved = true, current = 119_000L, remaining = 1_000L))

        val plan = SmartAutoMixPlan(
            outgoingStartMs = 118_000L,
            incomingStartMs = 0L,
            durationMs = 2_000L,
            outgoingEndRate = 1f,
            incomingStartRate = 1f,
            confidence = 1.0,
        )
        // The plan's outgoing start owns the trigger: before it the controller waits even though
        // the fixed 8 s window would already allow starting (remaining 2.001 s).
        assertFalse(begin(plan, planResolved = true, current = 117_999L, remaining = 2_001L))
        // At the planned start the plan begins the transition even when the fixed window is
        // shorter than the remaining time.
        assertTrue(begin(plan, planResolved = true, current = 118_000L, remaining = 2_000L))
    }

    @Test
    fun standbyWithoutASmartPlanWaitsUntilTheFixedTransitionNeedsPreparation() {
        fun defer(
            hasPlan: Boolean = false,
            remaining: Long = 60_000L,
            duration: Long = 8_000L,
        ) = shouldDeferAutoMixStandby(hasPlan, remaining, duration)

        assertTrue(defer())
        assertFalse(defer(hasPlan = true))
        assertTrue(defer(remaining = 13_001L))
        assertFalse(defer(remaining = 13_000L))
        assertFalse(defer(remaining = 8_000L))
        assertTrue(defer(remaining = 35_001L, duration = 30_000L))
        assertFalse(defer(remaining = 35_000L, duration = 30_000L))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun fixedFallbackCancelsAnalysisAndPreventsRestartingItBehindTheStandbyLoader() = runTest {
        val analysis = SmartAutoMixAnalysisTask(this)
        val pair = "outgoing" to "incoming"
        var cancelled = false
        assertTrue(analysis.start(pair) {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        })
        runCurrent()
        analysis.skip(pair)
        runCurrent()
        assertTrue(cancelled)
        assertFalse(analysis.isPending)
        analysis.cancelPending()
        assertFalse(analysis.start(pair) {})
        assertTrue(analysis.start("incoming" to "next") {})
        runCurrent()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun pendingSmartAnalysisStopsForPauseAndCanRetryWithoutRepeatingCompletedWork() = runTest {
        val analysis = SmartAutoMixAnalysisTask(this)
        val pair = "outgoing" to "incoming"
        var cancelled = false
        assertTrue(analysis.start(pair) {
            try {
                awaitCancellation()
            } finally {
                cancelled = true
            }
        })
        runCurrent()
        analysis.cancelPending()
        runCurrent()
        assertTrue(cancelled)

        var completed = 0
        assertTrue(analysis.start(pair) { completed++ })
        runCurrent()
        analysis.cancelPending()
        assertFalse(analysis.start(pair) { completed++ })
        assertEquals(1, completed)

        analysis.reset()
        assertTrue(analysis.start(pair) { completed++ })
        runCurrent()
        assertEquals(2, completed)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancelledAnalysisFinishingLateCannotClearOrRepeatItsReplacement() = runTest {
        val analysis = SmartAutoMixAnalysisTask(this)
        val pair = "outgoing" to "incoming"
        val releasePrevious = CompletableDeferred<Unit>()
        val completeReplacement = CompletableDeferred<Unit>()
        assertTrue(analysis.start(pair) {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { releasePrevious.await() }
                analysis.allowRetry(pair)
            }
        })
        runCurrent()
        analysis.cancelPending()
        assertTrue(analysis.start(pair) { completeReplacement.await() })
        runCurrent()
        releasePrevious.complete(Unit)
        runCurrent()

        assertEquals(pair, analysis.attempt)
        assertFalse(analysis.start("another" to "pair") {})
        completeReplacement.complete(Unit)
        runCurrent()
        assertFalse(analysis.start(pair) {})
        assertTrue(analysis.start("another" to "pair") {})
        runCurrent()
    }

    @Test
    fun failedMixRecoversOnlyOneDelayedInternalEndPauseOnTheSameEntry() {
        val recovery = AutoMixEndPauseRecovery()
        recovery.arm("song", "outgoing")
        assertTrue(recovery.consume("song", "outgoing", false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM))
        assertFalse(recovery.consume("song", "outgoing", false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM))
        recovery.arm("song", "outgoing")
        assertFalse(recovery.consume("song", "duplicate", false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM))
    }

    @Test
    fun userPlaybackIntentAndQueueOrSeekCancellationRevokeEndPauseRecovery() {
        val recovery = AutoMixEndPauseRecovery()
        for (playWhenReady in listOf(false, true)) {
            recovery.arm("song", "outgoing")
            assertFalse(recovery.consume("song", "outgoing", playWhenReady, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST))
            assertFalse(recovery.consume("song", "outgoing", false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM))
        }
        recovery.arm("song", "outgoing")
        recovery.cancel()
        assertFalse(recovery.consume("song", "outgoing", false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM))
        recovery.arm("song", "outgoing")
        assertFalse(recovery.consume("song", "outgoing", false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS))
        assertFalse(recovery.consume("song", "outgoing", false, Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM))
    }

    @Test
    fun promotionRequiresTheExactReadyIncomingEntry() {
        fun canPromote(
            mediaId: String = "song",
            entryId: String = "incoming",
            index: Int = 2,
            state: Int = Player.STATE_READY,
            failed: Boolean = false,
        ) = isAutoMixPromotionReady(
            expectedMediaId = "song",
            expectedEntryId = "incoming",
            expectedIndex = 2,
            currentMediaId = mediaId,
            currentEntryId = entryId,
            currentIndex = index,
            playbackState = state,
            hasPlayerError = failed,
        )

        assertTrue(canPromote())
        assertFalse(canPromote(mediaId = "other"))
        assertFalse(canPromote(entryId = "duplicate-song"))
        assertFalse(canPromote(index = 3))
        assertFalse(canPromote(state = Player.STATE_BUFFERING))
        assertFalse(canPromote(state = Player.STATE_ENDED))
        assertFalse(canPromote(failed = true))
    }

    @Test
    fun audioAnimationStartsAtCurrentVolumeAndIsIdempotentAtTarget() {
        val range = audioVolumeAnimationRange(0.37f, 1f)
        assertEquals(0.37f, range.first, 0.0001f)
        assertEquals(1f, range.second, 0.0001f)
        assertTrue(audioVolumeAnimationNeeded(range.first, range.second))
        assertFalse(audioVolumeAnimationNeeded(1f, 1f))
    }

    @Test
    fun secondaryRetryIsBounded() {
        assertTrue(shouldRetryAutoMixSecondary(attempts = 0, maxAttempts = 1))
        assertFalse(shouldRetryAutoMixSecondary(attempts = 1, maxAttempts = 1))
        assertFalse(shouldRetryAutoMixSecondary(attempts = 0, maxAttempts = 0))
    }

    @Test
    fun exhaustedRetryBlocksOrdinaryReprepareButAllowsTheScheduledAttempt() {
        assertTrue(
            shouldBlockAutoMixSecondaryPreparation(
                sameRetryTarget = true,
                retryJobActive = false,
                retryAttempts = 1,
                maxRetryAttempts = 1,
                isScheduledRetry = false,
            ),
        )
        assertFalse(
            shouldBlockAutoMixSecondaryPreparation(
                sameRetryTarget = true,
                retryJobActive = false,
                retryAttempts = 1,
                maxRetryAttempts = 1,
                isScheduledRetry = true,
            ),
        )
        assertFalse(
            shouldBlockAutoMixSecondaryPreparation(
                sameRetryTarget = false,
                retryJobActive = false,
                retryAttempts = 1,
                maxRetryAttempts = 1,
                isScheduledRetry = false,
            ),
        )
    }

    @Test
    fun standbyReadinessRequiresThePreparedIdentityIndexAndPosition() {
        val ready = isAutoMixStandbyReady(
            preparedMediaId = "incoming",
            preparedTargetIndex = 4,
            preparedPositionMs = 3_200L,
            currentMediaId = "incoming",
            currentMediaItemIndex = 4,
            currentPositionMs = 3_250L,
            playbackState = Player.STATE_READY,
            hasPlayerError = false,
        )
        assertTrue(ready)
        assertFalse(
            isAutoMixStandbyReady(
                preparedMediaId = "incoming",
                preparedTargetIndex = 4,
                preparedPositionMs = 0L,
                currentMediaId = "stale",
                currentMediaItemIndex = 4,
                currentPositionMs = 0L,
                playbackState = Player.STATE_READY,
                hasPlayerError = false,
            ),
        )
        assertFalse(
            isAutoMixStandbyReady(
                preparedMediaId = "incoming",
                preparedTargetIndex = 4,
                preparedPositionMs = 3_200L,
                currentMediaId = "incoming",
                currentMediaItemIndex = 3,
                currentPositionMs = 3_200L,
                playbackState = Player.STATE_READY,
                hasPlayerError = false,
            ),
        )
        assertFalse(
            isAutoMixStandbyReady(
                preparedMediaId = "incoming",
                preparedTargetIndex = 4,
                preparedPositionMs = 3_200L,
                currentMediaId = "incoming",
                currentMediaItemIndex = 4,
                currentPositionMs = 3_200L,
                playbackState = Player.STATE_BUFFERING,
                hasPlayerError = false,
            ),
        )
    }

    @Test
    fun transitionProgressUsesBothDeckPositionsAndNeverMovesBackward() {
        val waitingForIncoming = autoMixTransitionProgress(
            lastProgress = 0f,
            outgoingPositionMs = 4_000L,
            incomingPositionMs = 0L,
            outgoingStartPositionMs = 0L,
            incomingStartPositionMs = 0L,
            durationMs = 8_000L,
            outgoingEndRate = 1f,
            incomingStartRate = 1f,
        )
        assertEquals(0f, waitingForIncoming, 0.0001f)

        val bothAdvanced = autoMixTransitionProgress(
            lastProgress = waitingForIncoming,
            outgoingPositionMs = 4_000L,
            incomingPositionMs = 4_000L,
            outgoingStartPositionMs = 0L,
            incomingStartPositionMs = 0L,
            durationMs = 8_000L,
            outgoingEndRate = 1f,
            incomingStartRate = 1f,
        )
        assertEquals(0.5f, bothAdvanced, 0.001f)

        val monotonic = autoMixTransitionProgress(
            lastProgress = 0.7f,
            outgoingPositionMs = 2_000L,
            incomingPositionMs = 2_000L,
            outgoingStartPositionMs = 0L,
            incomingStartPositionMs = 0L,
            durationMs = 8_000L,
            outgoingEndRate = 1f,
            incomingStartRate = 1f,
        )
        assertEquals(0.7f, monotonic, 0.0001f)
    }

    @Test
    fun tempoAndFadeEnvelopesMatchMeloXShape() {
        assertEquals(
            7_680.0,
            autoMixTempoContentDuration(
                wallClockDurationMs = 8_000L,
                startRate = 0.92f,
                endRate = 1f,
            ),
            0.01,
        )
        assertEquals(
            0.5f,
            autoMixTempoProgress(
                contentDurationMs = 4_000L,
                wallClockDurationMs = 8_000L,
                startRate = 1f,
                endRate = 1f,
            ),
            0.001f,
        )
        val (outgoing, incoming) = autoMixGains(0.5f, AutoMixFadeCurve.EqualPower)
        val midpointGain = (sqrt(2.0) / 2.0).toFloat()
        assertEquals(midpointGain, outgoing, 0.0001f)
        assertEquals(midpointGain, incoming, 0.0001f)
    }

    @Test
    fun repeatOneLoopsTheCurrentItemWhileOtherModesFollowTheNavigationNextItem() {
        // Player.nextMediaItemIndex is Media3's navigation index: it maps repeat-one to repeat-off,
        // so on a multi-song queue it returns the FOLLOWING song even though the transport loops
        // the current one. The automatic transition must follow the transport: repeat-one loops
        // the current item into its own head (the old repeat-one gate is why single-song repeat
        // never transitioned); repeat-all over a one-song queue also loops, and repeat-all /
        // repeat-off keep the navigation next item.
        fun target(repeatMode: Int, current: Int, next: Int, count: Int) =
            autoMixTargetIndex(repeatMode = repeatMode, currentMediaItemIndex = current,
                nextMediaItemIndex = next, mediaItemCount = count)

        assertEquals(2, target(Player.REPEAT_MODE_ONE, current = 2, next = 3, count = 5))
        assertEquals(4, target(Player.REPEAT_MODE_ONE, current = 4, next = C.INDEX_UNSET, count = 5))
        assertEquals(0, target(Player.REPEAT_MODE_ONE, current = 0, next = C.INDEX_UNSET, count = 1))
        assertEquals(0, target(Player.REPEAT_MODE_ALL, current = 0, next = 0, count = 1))
        assertEquals(0, target(Player.REPEAT_MODE_ALL, current = 2, next = 0, count = 3))
        assertEquals(3, target(Player.REPEAT_MODE_OFF, current = 2, next = 3, count = 5))
        assertEquals(C.INDEX_UNSET, target(Player.REPEAT_MODE_OFF, current = 4, next = C.INDEX_UNSET, count = 5))
        assertEquals(C.INDEX_UNSET, target(Player.REPEAT_MODE_ONE, current = C.INDEX_UNSET, next = 0, count = 0))
    }

    @Test
    fun loopTransitionProgressMeasuresEachDeckFromItsOwnStart() {
        // A loop transition plays the same song on both decks: the outgoing one at its tail, the
        // incoming one restarted at its head. Progress only compares each deck with its own start,
        // so the shared media id and overlapping song positions need no special case.
        val progress = autoMixTransitionProgress(
            lastProgress = 0f,
            outgoingPositionMs = 104_000L,
            incomingPositionMs = 4_000L,
            outgoingStartPositionMs = 100_000L,
            incomingStartPositionMs = 0L,
            durationMs = 8_000L,
            outgoingEndRate = 1f,
            incomingStartRate = 1f,
        )
        assertEquals(0.5f, progress, 0.001f)
    }
}
