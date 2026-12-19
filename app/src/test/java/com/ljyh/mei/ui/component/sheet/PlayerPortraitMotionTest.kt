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

    @Test fun dragFollowsTheFingerBeforeTheCoverShrinksIntoTheMeasuredBar() {
        val opening = (0..100).map { playerPortraitMotionFrame(bar, host, it / 100f) }
        assertEquals(bar, opening.first().bounds)
        assertEquals(host, opening.last().bounds)
        assertEquals(mini, artwork(opening.first(), host))
        assertEquals(host, artwork(opening.last(), host))
        assertEquals(host.width, artwork(opening[90], host).width, 0.001f)
        assertEquals(host.top + 72f, artwork(opening[90], host).top, 0.001f)
        assertEquals(214f, artwork(opening[40], host).width, 0.001f)
        var last = host
        for (i in 100 downTo 0) {
            val current = artwork(playerPortraitMotionFrame(bar, host, i / 100f), host)
            assertEquals(artwork(opening[i], host), current)
            assertTrue(current.left >= last.left && current.top >= last.top)
            assertTrue(current.width <= last.width + 0.001f)
            last = current
        }
    }

    @Test fun fastReleaseCarriesBothCoversPastTheBarThenSettlesAtTheMeasuredInset() = runBlocking {
        val start = playerPortraitMotionFrame(bar, host, 0.10f)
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

    @Test fun reversingAPartialShrinkRestoresTheWholePortraitWithoutASizeJump() {
        val start = playerPortraitMotionFrame(bar, host, 0.4f)
        val first = playerReleaseFrame(start, host, true, 1f, start.bounds.top)
        assertEquals(artwork(start, host), artwork(first, host))
        var previous = artwork(first, host)
        for (step in 1..100) {
            val remaining = 1f - step / 100f
            val top = mix(host.top, start.bounds.top, remaining)
            val frame = playerReleaseFrame(start, host, true, remaining, top)
            val current = artwork(frame, host)
            assertTrue(current.width >= previous.width && current.height >= previous.height)
            assertTrue(current.top <= previous.top)
            previous = current
        }
        assertEquals(host, previous)
    }

    @Test fun staticCoverAndVideoShareAnOriginAndWidthThroughoutTheFade() {
        for (i in 0..20) {
            val frame = playerPortraitMotionFrame(bar, host, i / 100f)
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
        val start = playerPortraitMotionFrame(bar, host, 0f)
        val end = playerPortraitMotionFrame(bar, host, 1f)
        assertEquals(mini, artwork(start, target))
        assertEquals(localPortrait.translate(host.topLeft), artwork(end, target))
        assertEquals(card, playerPortraitCardTarget(target, geometry.bounds, geometry.opacity, 1f))
        assertEquals(geometry.opacity, playerArtworkOpacity(geometry.opacity, playerPortraitReveal(1f)), 0f)
    }
}
