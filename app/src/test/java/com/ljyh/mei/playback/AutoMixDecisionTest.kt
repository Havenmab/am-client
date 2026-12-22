package com.ljyh.mei.playback

import android.media.AudioFormat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.datastore.preferences.core.mutablePreferencesOf
import com.ljyh.mei.constants.AudioOutputMode
import com.ljyh.mei.constants.AudioOutputModeKey
import com.ljyh.mei.constants.AutoMixCore
import com.ljyh.mei.constants.AutoMixCoreKey
import com.ljyh.mei.constants.AutoMixEngine
import com.ljyh.mei.constants.AutoMixEnabledKey
import com.ljyh.mei.constants.AutoMixFadeCurve
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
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
        assertEquals(AutoMixCore.Core26, preferences.toAutoMixConfiguration().core)

        preferences[AutoMixCoreKey] = AutoMixCore.Core27.name
        assertEquals(AutoMixCore.Core27, preferences.toAutoMixConfiguration().core)
        // AutoMix core is independent from the legacy engine switch.
        assertTrue(preferences.toAutoMixConfiguration().engine == AutoMixEngine.Cupertino)
    }

    @Test
    fun cupertinoDoesNotStartATimerFallbackWhileThePlanIsPending() {
        // And-Mix waits for its Beat/Smart/DeadAir/Fallback decision; the Cupertino engine
        // must not let the old fixed-duration timer start a transition before the plan arrives
        // or after every tier declined.
        val configuration = mutablePreferencesOf().toAutoMixConfiguration()
        assertEquals(AutoMixFallbackBehavior.Normal, configuration.fallbackBehavior)
        assertFalse(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = null,
                planResolved = false,
                fallbackBehavior = configuration.fallbackBehavior,
                currentPositionMs = 100_000L,
                remainingMs = 3_000L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
        assertFalse(
            autoMixShouldBeginTransition(
                smartMode = true,
                plan = null,
                planResolved = true,
                fallbackBehavior = configuration.fallbackBehavior,
                currentPositionMs = 116_000L,
                remainingMs = 1_000L,
                durationMs = 8_000L,
                shortFallbackDurationMs = 3_000L,
            )
        )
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
    fun beatNetPcmBufferBoundsHighRateWindowAndIgnoresMorePcm() {
        val pcm = BeatNetPcmBuffer(durationMs = 32_000L)
        val samples = pcm.samples
        val source = ByteBuffer.allocate(1_920 * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(1_920) { putFloat(0.25f) }
        }
        repeat(3_200) { block ->
            pcm.append(
                buffer = source,
                offset = 0,
                size = source.capacity(),
                presentationTimeUs = block * 10_000L,
                channels = 1,
                encoding = AudioFormat.ENCODING_PCM_FLOAT,
                sampleRate = 192_000,
                requestedStartUs = 0L,
                requestedEndUs = 32_000_000L,
            )
        }
        pcm.finish()

        assertEquals(705_600, samples.size)
        assertEquals(samples.size, pcm.sampleCount)
        assertTrue(samples.all { it == 0.25f })

        pcm.append(
            buffer = source,
            offset = 0,
            size = source.capacity(),
            presentationTimeUs = 32_000_000L,
            channels = 1,
            encoding = AudioFormat.ENCODING_PCM_FLOAT,
            sampleRate = 192_000,
            requestedStartUs = 0L,
            requestedEndUs = 33_000_000L,
        )
        pcm.finish()
        assertTrue(samples === pcm.samples)
        assertEquals(samples.size, pcm.sampleCount)
        assertTrue(samples.all { it == 0.25f })
    }

    @Test
    fun beatNetPcmBufferPreservesLinearResamplingAcrossChunksAndPadsShortInput() {
        val frameCount = 53
        val source = ByteBuffer.allocate(frameCount * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply {
            repeat(frameCount) { putFloat(it / 64f) }
        }
        for (sampleRate in listOf(11_025, 22_050, 44_100, 48_000, 192_000)) {
            val whole = BeatNetPcmBuffer(durationMs = 10L)
            val chunked = BeatNetPcmBuffer(durationMs = 10L)
            whole.append(
                buffer = source,
                offset = 0,
                size = source.capacity(),
                presentationTimeUs = 0L,
                channels = 1,
                encoding = AudioFormat.ENCODING_PCM_FLOAT,
                sampleRate = sampleRate,
                requestedStartUs = 0L,
                requestedEndUs = 10_000L,
            )
            var frameOffset = 0
            for (chunkFrames in listOf(1, 3, 8, 1, 13, 2, 7, 18)) {
                chunked.append(
                    buffer = source,
                    offset = frameOffset * Float.SIZE_BYTES,
                    size = chunkFrames * Float.SIZE_BYTES,
                    presentationTimeUs = frameOffset * 1_000_000L / sampleRate,
                    channels = 1,
                    encoding = AudioFormat.ENCODING_PCM_FLOAT,
                    sampleRate = sampleRate,
                    requestedStartUs = 0L,
                    requestedEndUs = 10_000L,
                )
                frameOffset += chunkFrames
            }
            whole.finish()
            chunked.finish()

            val expectedCount = frameCount * BeatNetPcmBuffer.SAMPLE_RATE / sampleRate
            val expected = FloatArray(221) { index ->
                if (index < expectedCount) {
                    // A linear ramp remains linear between samples and holds its last value at EOF.
                    (index.toDouble() * sampleRate / BeatNetPcmBuffer.SAMPLE_RATE)
                        .coerceAtMost((frameCount - 1).toDouble()).toFloat() / 64f
                } else 0f
            }
            assertEquals("sample rate $sampleRate", expectedCount, chunked.sampleCount)
            assertArrayEquals("sample rate $sampleRate", expected, whole.samples, 0.000001f)
            assertArrayEquals("sample rate $sampleRate", whole.samples, chunked.samples, 0.000001f)
        }
    }

    @Test
    fun beatNetPcmBufferMixesStereoAndClipsSeekWindow() {
        val byteOffset = 7
        val frameCount = 400
        val source = ByteBuffer.allocate(byteOffset + frameCount * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            position(byteOffset)
            repeat(frameCount) { frame ->
                putShort(((frame % 10) * 1_024).toShort())
                putShort((-(frame % 7) * 1_024).toShort())
            }
        }
        val pcm = BeatNetPcmBuffer(durationMs = 6L)
        pcm.append(
            buffer = source,
            offset = byteOffset,
            size = frameCount * 4,
            presentationTimeUs = 1_000_000L,
            channels = 2,
            encoding = AudioFormat.ENCODING_PCM_16BIT,
            sampleRate = 22_050,
            requestedStartUs = 1_004_000L,
            requestedEndUs = 1_010_000L,
        )
        pcm.finish()

        assertEquals(132, pcm.sampleCount)
        val expected = FloatArray(133) { index ->
            if (index < 132) {
                val sourceFrame = index + 88
                ((sourceFrame % 10) - (sourceFrame % 7)) / 64f
            } else 0f
        }
        assertArrayEquals(expected, pcm.samples, 0f)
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
