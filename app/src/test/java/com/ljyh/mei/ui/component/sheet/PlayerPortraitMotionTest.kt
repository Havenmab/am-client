package com.ljyh.mei.ui.component.sheet

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import com.ljyh.mei.ui.component.player.component.applemusic.portraitArtworkBounds
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerPortraitMotionTest {
    private val host = Rect(25f, 30f, 425f, 830f)
    private val bar = Rect(90f, 750f, 360f, 798f)
    private val mini = Rect(104f, 760f, 132f, 788f)
    private val card = Rect(60f, 130f, 390f, 460f)

    private fun artwork(frame: PlayerSheetMotionFrame, target: Rect): Rect {
        val p = frame.morphProgress
        val offset = frame.bounds.top - playerContainerRect(bar, host, p).top
        return playerContainerAnchoredArtworkRect(mini, target, bar, host, p).translate(Offset(0f, offset))
    }

    @Test fun openingReachesTheRightEdgeAndTheTopTogether() {
        for (step in 0..100) {
            val p = step / 100f
            val frame = playerSheetTransitionFrame(bar, host, p)
            val video = artwork(frame, host)
            assertEquals(mix(mini.right, host.right, p), video.right, 0.001f)
            assertEquals(mix(mini.top, host.top, p), video.top, 0.001f)
            if (step < 100) {
                assertTrue(video.right < host.right)
                assertTrue(video.top > host.top)
            }
        }
    }

    @Test fun dragKeepsTheWholeVideoAttachedToThePageUntilRelease() {
        val travel = host.height - 64f
        for (step in 100 downTo 0) {
            val p = step / 100f
            val frame = playerClosingDragFrame(host, p, travel)
            val video = artwork(frame, host)
            assertEquals(host.left, video.left, 0.001f)
            assertEquals(host.top + (1f - p) * travel, video.top, 0.001f)
            assertEquals(host.width, video.width, 0.001f)
            assertEquals(host.height, video.height, 0.001f)
            assertEquals(1f, playerPortraitReveal(frame.morphProgress), 0f)
            val released = playerReleaseFrame(frame, bar, false, 1f, frame.bounds.top)
            assertEquals(video, artwork(released, host))
        }
    }

    @Test fun fastReleaseCarriesBothCoversPastTheBarThenSettlesAtTheMeasuredInset() = runBlocking {
        val start = playerClosingDragFrame(host, 0.10f, host.height - 64f)
        val peaks = listOf(1200f, 3600f).map { velocity ->
            val clock = BroadcastFrameClock()
            val release = PlayerSheetRelease()
            val job = launch(clock, start = CoroutineStart.UNDISPATCHED) {
                release.settle(start, bar, false, velocity)
            }
            try {
                assertEquals(start, release.frame)
                var peak = 0f
                repeat(120) { step ->
                    yield()
                    clock.sendFrame(step * 16_666_667L)
                    yield()
                    val frame = checkNotNull(release.frame)
                    val p = frame.morphProgress
                    val video = artwork(frame, host)
                    val still = artwork(frame, playerPortraitCardTarget(host, card, 0f, p))
                    assertEquals(video.topLeft, still.topLeft)
                    assertEquals(video.width, still.width, 0.001f)
                    assertEquals(frame.bounds.top + (mini.top - bar.top) * (1f - p), video.top, 0.001f)
                    assertEquals(frame.bounds.bottom - (bar.bottom - mini.bottom) * (1f - p), video.bottom, 0.001f)
                    if (playerPortraitReveal(p) < 1f) peak = maxOf(peak, video.top - mini.top)
                }
                assertTrue(job.isCompleted)
                assertEquals(mini, artwork(checkNotNull(release.frame), host))
                peak
            } finally { job.cancelAndJoin() }
        }
        assertTrue(peaks.last() > peaks.first() && peaks.last() > 0f)
    }

    @Test fun reversingAClosingDragReturnsTheFullSizeVideoToTheTop() {
        val start = playerClosingDragFrame(host, 0.4f, host.height - 64f)
        val first = playerReleaseFrame(start, host, true, 1f, start.bounds.top)
        assertEquals(artwork(start, host), artwork(first, host))
        var previous = artwork(first, host)
        for (step in 1..100) {
            val remaining = 1f - step / 100f
            val top = mix(host.top, start.bounds.top, remaining)
            val frame = playerReleaseFrame(start, host, true, remaining, top)
            val current = artwork(frame, host)
            assertEquals(host.width, current.width, 0.001f)
            assertEquals(host.height, current.height, 0.001f)
            assertTrue(current.top <= previous.top)
            previous = current
        }
        assertEquals(host, previous)
    }

    @Test fun staticCoverAndVideoShareAnOriginAndWidthThroughoutTheFade() {
        for (i in 0..20) {
            val frame = playerSheetTransitionFrame(bar, host, i / 100f)
            val target = playerPortraitCardTarget(host, card, 0f, frame.morphProgress)
            val still = artwork(frame, target)
            val video = artwork(frame, host)
            assertEquals(video.topLeft, still.topLeft)
            assertEquals(video.width, still.width, 0.001f)
            assertEquals(still.width, still.height, 0.001f)
        }
    }

    @Test fun barIsFullyVisibleBeforeTheTransitionReleasesIt() {
        assertEquals(0f, playerPortraitReveal(0f), 0f)
        assertEquals(0f, playerPortraitReveal(0.02f), 0f)
        assertEquals(0.5f, playerPortraitReveal(0.1f), 0.001f)
        assertEquals(1f, playerPortraitReveal(0.18f), 0f)
        assertEquals(1f, playerPortraitReveal(1f), 0f)
        for (i in 0..100) {
            val p = i / 100f
            val reveal = playerPortraitReveal(p)
            val still = playerArtworkOpacity(0f, reveal)
            assertEquals(1f, still + reveal, 0.001f)
            if (reveal < 1f) assertEquals(0f, playerContentAlpha(p), 0f)
        }
    }

    @Test fun exposedCornersRemainRoundedEvenWhenThePageIsStillFullWidth() {
        assertEquals(24f, playerPortraitCornerRadius(24f, 16f, 0f, 720f), 0f)
        assertEquals(20f, playerPortraitCornerRadius(24f, 16f, 0.5f, 432f), 0f)
        assertEquals(16f, playerPortraitCornerRadius(24f, 16f, 1f, 72f), 0f)
        assertEquals(3f, playerPortraitCornerRadius(24f, 16f, 1f, 3f), 0f)
        assertEquals(0f, playerPortraitCornerRadius(24f, 16f, 1f, 0f), 0f)
    }

    @Test fun interruptedLyricMotionPreservesBothTargetsInAnOffsetWindow() {
        val localCard = card.translate(-host.topLeft)
        val localPortrait = portraitArtworkBounds(host.size, localCard, 0.75f)
        val geometry = playerArtworkTargetGeometry(
            PlayerArtworkGeometry(localCard, IntSize(330, 330), 0.5f, portraitBounds = localPortrait), host,
        ) { error("Expected explicit geometry") }
        val target = checkNotNull(geometry.portraitBounds)
        val start = playerSheetTransitionFrame(bar, host, 0f)
        val end = playerSheetTransitionFrame(bar, host, 1f)
        assertEquals(mini, artwork(start, target))
        assertEquals(localPortrait.translate(host.topLeft), artwork(end, target))
        assertEquals(card, playerPortraitCardTarget(target, geometry.bounds, geometry.opacity, 1f))
        assertEquals(geometry.opacity, playerArtworkOpacity(geometry.opacity, playerPortraitReveal(1f)), 0f)
    }
}
