package com.ljyh.mei.ui.component.player.component

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin

private const val DotCount = 3
private const val FirstDotDelayMillis = 1_000f
private const val DotFadeSpacingMillis = 100f
private const val ExitLeadMillis = 1_800f
private const val ExitScaleUpMillis = 1_000f
private const val ExitFadeMillis = 300f
private const val ExitScaleDownMillis = 500f
private const val BreathDelayMillis = 200f
private const val SlotSettlingMillis = 892f
private const val SlotAngularFrequency = 4.358898943540674 // sqrt(100 - 9²)

private val DotDiameter = 12.dp
private val DotSpacing = 8.dp
private val DotInset = 16.dp
private val WaitingDotSlotHeight = 40.dp
private val DotEaseOut = CubicBezierEasing(0f, 0f, 0.58f, 1f)
private val DotEaseIn = CubicBezierEasing(0.42f, 0f, 1f, 1f)
private val DotExitPreparation = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)

@Composable
internal fun LyricWaitingDots(
    interval: IntRange,
    currentTime: () -> Int,
    alignment: KaraokeAlignment,
    centerOffset: Dp,
    color: Color = Color.White,
    lineSpacing: Dp = 0.dp,
) {
    val timing = remember(interval) { WaitingDotsTiming(interval) }
    val expandedHeight = with(LocalDensity.current) { (WaitingDotSlotHeight + lineSpacing.coerceAtLeast(0.dp)).toPx() }
    val slotHeight = remember(timing, currentTime, expandedHeight) {
        derivedStateOf { (expandedHeight * timing.slotProgress(currentTime())).roundToInt() }
    }
    Canvas(
        Modifier
            .fillMaxWidth()
            .clipToBounds()
            .layout { measurable, constraints ->
                val height = constraints.constrainHeight(slotHeight.value)
                val dots = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                layout(dots.width, dots.height) { dots.place(0, 0) }
            },
    ) {
        val elapsed = timing.elapsed(currentTime())
        if (elapsed < FirstDotDelayMillis || size.height <= 0f) return@Canvas
        val exitOpacity = timing.exitOpacity(elapsed)
        if (exitOpacity <= 0f) return@Canvas
        val diameter = DotDiameter.toPx()
        val step = diameter + DotSpacing.toPx()
        val width = diameter + (DotCount - 1) * step
        val left = if (alignment == KaraokeAlignment.End) size.width - DotInset.toPx() - width else DotInset.toPx()
        val centerY = size.height / 2f + centerOffset.toPx()
        val radius = timing.scale(elapsed) * diameter / 2f
        repeat(DotCount) { index ->
            val alpha = timing.entryOpacity(index, elapsed) * exitOpacity
            if (alpha > 0f) {
                drawCircle(
                    color = color,
                    radius = radius,
                    center = Offset(left + diameter / 2f + index * step, centerY),
                    alpha = alpha,
                )
            }
        }
    }
}

// iOS cues individual layer animations from playback time. Sampling that schedule directly
// approximates steady playback while allowing seeks and pauses without retaining old animations.
private class WaitingDotsTiming(interval: IntRange) {
    private val start = interval.first
    private val duration = (interval.last.toLong() - start + 1).coerceAtLeast(0).toFloat()
    private val exitCue = duration - ExitLeadMillis
    private val dotPeriod = ((exitCue - FirstDotDelayMillis) / DotCount).coerceAtLeast(1f)
    private val fadeInDuration = (dotPeriod - DotFadeSpacingMillis).coerceAtLeast(1f)
    private val breathStep = exitCue.coerceAtLeast(1f) /
        (2 * floor(exitCue / 4_000f).coerceAtLeast(1f))
    private val breathDuration = (breathStep - 2 * BreathDelayMillis).coerceAtLeast(1f)

    fun elapsed(position: Int): Float = (position.toLong() - start).toFloat()

    fun slotProgress(position: Int): Float {
        val elapsed = elapsed(position)
        if (elapsed <= 0f || elapsed >= duration) return 0f
        val collapseElapsed = elapsed - (exitCue + ExitScaleUpMillis + ExitFadeMillis)
        // The glyph fade and the row reflow have independent clocks. Reflow the
        // measured slot as a group so the neighbors stay ordered at every frame.
        return if (collapseElapsed > 0f) 1f - slotSpring(collapseElapsed) else slotSpring(elapsed)
    }

    private fun slotSpring(elapsed: Float): Float {
        if (elapsed >= SlotSettlingMillis) return 1f
        val seconds = elapsed / 1_000.0
        val phase = SlotAngularFrequency * seconds
        val remaining = exp(-9 * seconds) * (cos(phase) + 9 / SlotAngularFrequency * sin(phase))
        return (1.0 - remaining).toFloat().coerceIn(0f, 1f)
    }

    fun entryOpacity(index: Int, elapsed: Float): Float =
        progress(elapsed - FirstDotDelayMillis - index * dotPeriod, fadeInDuration)

    fun exitOpacity(elapsed: Float): Float =
        1f - DotEaseIn.transform(progress(elapsed - exitCue - ExitScaleUpMillis, ExitFadeMillis))

    fun scale(elapsed: Float): Float {
        val exitTime = elapsed - exitCue
        return when {
            exitTime <= 0f -> breathScale(elapsed)
            exitTime < ExitScaleUpMillis -> lerp(
                breathScale(exitCue), 1.2f,
                DotExitPreparation.transform(progress(exitTime, ExitScaleUpMillis)),
            )
            else -> lerp(
                1.2f, 0.2f,
                DotEaseIn.transform(progress(exitTime - ExitScaleUpMillis, ExitScaleDownMillis)),
            )
        }
    }

    private fun breathScale(elapsed: Float): Float {
        val firstBreath = FirstDotDelayMillis + BreathDelayMillis
        val secondBreath = breathStep + BreathDelayMillis
        if (elapsed <= secondBreath) return firstBreathScale(elapsed - firstBreath)

        val phase = ((elapsed - BreathDelayMillis) / breathStep).toInt()
        val target = if (phase % 2 == 0) 1.2f else 0.9f
        val start = when {
            phase == 1 -> firstBreathScale(secondBreath - firstBreath)
            phase % 2 == 0 -> 0.9f
            else -> 1.2f
        }
        val elapsedInPhase = elapsed - phase * breathStep - BreathDelayMillis
        return lerp(start, target, DotEaseOut.transform(progress(elapsedInPhase, breathDuration)))
    }

    private fun firstBreathScale(elapsed: Float): Float =
        lerp(1f, 1.2f, DotEaseOut.transform(progress(elapsed, breathDuration)))

    private fun progress(elapsed: Float, duration: Float): Float = (elapsed / duration).coerceIn(0f, 1f)
}
