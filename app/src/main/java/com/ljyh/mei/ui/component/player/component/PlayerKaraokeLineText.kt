/*
 * Copyright 2025 6xingyv
 * SPDX-License-Identifier: Apache-2.0
 *
 * Adapted from Accompanist Lyrics UI's KaraokeLineText and row renderer.
 */
package com.ljyh.mei.ui.component.player.component

import android.graphics.Paint as AndroidPaint
import android.graphics.Rect as AndroidRect
import android.graphics.Typeface
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ljyh.mei.utils.lyric.KaraokeSyllableLiftSettleMs
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.ui.composable.lyrics.LyricsLineItem
import com.mocharealm.accompanist.lyrics.ui.preparation.PreparedLine
import com.mocharealm.accompanist.lyrics.ui.preparation.PreparedRow
import com.mocharealm.accompanist.lyrics.ui.preparation.prepareLyricsLine
import com.mocharealm.accompanist.lyrics.ui.profile.DefaultLyricsProfiles
import com.mocharealm.accompanist.lyrics.ui.profile.LyricsProfile
import com.mocharealm.accompanist.lyrics.ui.profile.ProfileTextUnit
import java.util.IdentityHashMap
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sin

private const val SyllableLiftPx = 4f
private const val SustainedGlyphScale = 0.1f
private const val SyllableLiftAngularFrequency = 1.3228756555322954
private const val InactiveLyricAlpha = 0.2f
private const val GlowBlurStepsPerPx = 2
private const val MaxGlowBlurPx = 10
private const val AccompanimentEnterStiffness = 30f
private const val AccompanimentEnterDampingRatio = 0.8215838f
private const val AccompanimentExitStiffness = 986.96045f
private const val AccompanimentRestScale = 0.9f
private val AccompanimentSlotSpring = spring<Float>(
    dampingRatio = 0.9f,
    stiffness = 100f,
    visibilityThreshold = 0.001f,
)
private val KaraokeCaptionSpacing = 2.dp
private val InlinePhoneticGap = 4.dp
private val AnnotatedWrapGap = 12.dp

private val defaultGlowColor = Color.White.copy(alpha = 0.4f)
private val defaultGlowShadows by lazy {
    Array(MaxGlowBlurPx * GlowBlurStepsPerPx + 1) { index ->
        if (index == 0) Shadow.None
        else Shadow(color = defaultGlowColor, offset = Offset.Zero, blurRadius = index.toFloat() / GlowBlurStepsPerPx)
    }
}

private fun glowShadow(color: Color, intensity: Float): Shadow {
    val step = (intensity * MaxGlowBlurPx * GlowBlurStepsPerPx).roundToInt()
    if (step <= 0) return Shadow.None
    if (color == defaultGlowColor && step < defaultGlowShadows.size) return defaultGlowShadows[step]
    return Shadow(color = color, offset = Offset.Zero, blurRadius = step.toFloat() / GlowBlurStepsPerPx)
}

// Sample the layer spring from media time so seeking does not retain a previous transform.
internal fun karaokeLiftOffset(progress: Float): Float {
    if (progress <= 0f) return 0f
    if (progress >= 1f) return -SyllableLiftPx

    // Unit mass, stiffness 14 and damping 7 give decay 3.5 and angular frequency sqrt(1.75).
    val seconds = progress * (KaraokeSyllableLiftSettleMs / 1000.0)
    val phase = SyllableLiftAngularFrequency * seconds
    val remaining = exp(-3.5 * seconds) *
        (cos(phase) + 3.5 / SyllableLiftAngularFrequency * sin(phase))
    return (-SyllableLiftPx * (1.0 - remaining)).toFloat()
}

internal fun preparePlayerKaraokeLine(
    line: KaraokeLine,
    textMeasurer: TextMeasurer,
    normalLineTextStyle: TextStyle,
    accompanimentLineTextStyle: TextStyle,
    phoneticTextStyle: TextStyle,
    translationTextStyle: TextStyle,
    widthPx: Float,
    density: Float,
    showPhonetic: Boolean,
    fontScale: Float = 1f,
): PreparedLine = prepareLyricsLine(
    line = line.forPlayerDisplay(),
    profiles = DefaultLyricsProfiles,
    measurer = textMeasurer,
    normalStyle = normalLineTextStyle.copy(textDirection = TextDirection.Content),
    accompanimentStyle = accompanimentLineTextStyle.copy(textDirection = TextDirection.Content),
    phoneticStyle = phoneticTextStyle.copy(textDirection = TextDirection.Content),
    width = widthPx.coerceAtLeast(1f),
    density = density,
    showPhonetic = showPhonetic,
    fontScale = fontScale,
    translationStyle = translationTextStyle,
)

private fun KaraokeLine.forPlayerDisplay(): KaraokeLine = when (this) {
    is KaraokeLine.MainKaraokeLine -> {
        val displaySyllables = playerDisplaySyllables()
        val displayTranslation = translation?.withSfProLyricDigits()
        val displayPhonetic = phonetic?.withSfProLyricDigits()
        val displayAccompaniment = accompanimentLines?.map { it.forPlayerDisplay() }
        if (displaySyllables === syllables && displayTranslation == translation &&
            displayPhonetic == phonetic && displayAccompaniment == accompanimentLines
        ) this else copy(
            syllables = displaySyllables,
            translation = displayTranslation,
            phonetic = displayPhonetic,
            accompanimentLines = displayAccompaniment,
        )
    }
    is KaraokeLine.AccompanimentKaraokeLine -> forPlayerDisplay()
}

private fun KaraokeLine.AccompanimentKaraokeLine.forPlayerDisplay(): KaraokeLine.AccompanimentKaraokeLine {
    val displaySyllables = playerDisplaySyllables()
    val displayTranslation = translation?.withSfProLyricDigits()
    val displayPhonetic = phonetic?.withSfProLyricDigits()
    return if (displaySyllables === syllables && displayTranslation == translation && displayPhonetic == phonetic) this
    else copy(syllables = displaySyllables, translation = displayTranslation, phonetic = displayPhonetic)
}

private fun KaraokeLine.playerDisplaySyllables(): List<KaraokeSyllable> {
    val words = if (alignment == KaraokeAlignment.End && syllables.lastOrNull()?.content?.isBlank() == true) {
        syllables.dropLastWhile { it.content.isBlank() }
    } else syllables
    var display: MutableList<KaraokeSyllable>? = null
    for ((index, syllable) in words.withIndex()) {
        val content = syllable.content.withSfProLyricDigits()
        val phonetic = syllable.phonetic?.withSfProLyricDigits()
        if (content == syllable.content && phonetic == syllable.phonetic) continue
        val updated = display ?: words.toMutableList().also { display = it }
        updated[index] = syllable.copy(content = content, phonetic = phonetic)
    }
    return display ?: words
}

private class PlayerKaraokeRow(
    val prepared: PreparedRow,
    liftEnabled: Boolean,
    longToneEnabled: Boolean,
    measureWrappedInk: Boolean,
    inkBounds: (TextLayoutResult) -> AndroidRect,
) {
    private class Phonetic(val layout: TextLayoutResult, val x: Float)

    private val layerPaint = Paint()
    private val sweepBrush = Brush.horizontalGradient(
        colors = if (prepared.rtl) listOf(Color.White.copy(alpha = InactiveLyricAlpha), Color.White)
            else listOf(Color.White, Color.White.copy(alpha = InactiveLyricAlpha)),
        startX = -prepared.sweepFadeWidth / 2f,
        endX = prepared.sweepFadeWidth / 2f,
    )
    val glowGroups = prepared.runs.flatMap { run -> run.groups.filter { it.effects.glow } }
    private val phonetics = buildList {
        for (run in prepared.runs) for (group in run.groups) for (unit in group.units) {
            unit.phonetic?.let { add(Phonetic(it, unit.position.x + unit.phoneticPosition.x)) }
        }
    }
    val hasPhonetics get() = phonetics.isNotEmpty()
    var offsetY = 0f
    var inkTop = prepared.top
        private set
    var inkBottom = prepared.top + prepared.height
        private set

    private val phoneticBaseline = if (hasPhonetics || measureWrappedInk) {
        var lyricTop = Float.POSITIVE_INFINITY
        var lyricBottom = Float.NEGATIVE_INFINITY
        for (run in prepared.runs) for (group in run.groups) {
            val lift = prepared.animated && liftEnabled && group.effects.lift
            val sustainedMotion = prepared.animated && longToneEnabled && group.effects.scale
            val scale = if (sustainedMotion) SustainedGlyphScale * group.intensity else 0f
            val liftRoom = if (!lift) 0f else if (sustainedMotion) 2 * SyllableLiftPx else SyllableLiftPx
            for (unit in group.units) {
                val text = unit.text
                val glyphBounds = inkBounds(text.layout)
                if (glyphBounds.isEmpty) continue
                val top = text.baseline + glyphBounds.top
                // The glyph scales around its bottom edge and may lift a second time during a held note.
                val origin = unit.position.y + prepared.phoneticHeight
                lyricTop = minOf(lyricTop, origin + top - liftRoom - scale * (text.height - top).coerceAtLeast(0f))
                val bottom = text.baseline + glyphBounds.bottom
                lyricBottom = maxOf(lyricBottom, origin + bottom + scale * (bottom - text.height).coerceAtLeast(0f))
            }
        }
        inkTop = if (lyricTop.isFinite()) lyricTop else prepared.top + prepared.phoneticHeight
        if (lyricBottom.isFinite()) inkBottom = lyricBottom
        if (hasPhonetics) {
            val captionAscent = phonetics.maxOf { -inkBounds(it.layout).top }
            val captionDescent = phonetics.maxOf { inkBounds(it.layout).bottom }
            val gap = with(phonetics.first().layout.layoutInput.density) { InlinePhoneticGap.toPx() }
            val baseline = maxOf(prepared.top + captionAscent, inkTop - captionDescent - gap)
            inkTop = minOf(inkTop, baseline - captionAscent)
            inkBottom = maxOf(inkBottom, baseline + captionDescent)
            baseline
        } else prepared.top
    } else prepared.top

    fun isGlowActive(time: Int): Boolean = glowGroups.any { time > it.start && time < it.end }

    private fun sweepCenter(time: Int): Float = with(prepared) {
        val match = sweepStarts.binarySearch(time)
        var index = if (match >= 0) match else (-match - 2).coerceAtLeast(0)
        while (index < sweepStarts.lastIndex && sweepStarts[index + 1] == time) index++
        val duration = sweepEnds[index].toLong() - sweepStarts[index]
        val progress = if (duration <= 0L) 1f
            else ((time.toLong() - sweepStarts[index]).toFloat() / duration).coerceIn(0f, 1f)
        val halfFade = sweepFadeWidth / 2f
        val direction = if (rtl) -1f else 1f
        val start = (if (rtl) sweepRight[index] else sweepLeft[index]) - if (index == 0) direction * halfFade else 0f
        val end = (if (rtl) sweepLeft[index] else sweepRight[index]) +
            if (index == sweepStarts.lastIndex) direction * halfFade else 0f
        start + (end - start) * progress
    }

    fun DrawScope.draw(
        time: Int,
        color: Color,
        debug: Boolean,
        showPhonetic: Boolean,
        glowEnabled: Boolean,
        liftEnabled: Boolean,
        longToneEnabled: Boolean,
        hdrMaskOnly: Boolean,
    ) = translate(top = offsetY) {
        val row = prepared
        if (row.runs.isEmpty()) return@translate
        val beforeSweep = time <= (row.sweepStarts.firstOrNull() ?: Int.MIN_VALUE)
        val applyMask = !beforeSweep && time < row.sweepEnd && row.sweepStarts.isNotEmpty()
        val saveLayer = applyMask && !hdrMaskOnly
        val drawColor = if (beforeSweep) color.copy(alpha = color.alpha * InactiveLyricAlpha) else color
        val captionColor = drawColor.copy(alpha = drawColor.alpha * 0.4f)
        val bounds = row.bounds
        // The HDR overlay already isolates this row in its own saveLayer.
        drawIntoCanvas { canvas ->
            if (saveLayer) canvas.saveLayer(bounds, layerPaint)
            if (showPhonetic && !hdrMaskOnly) {
                // Each wrapped row keeps one caption baseline through lift, glow and scale.
                for (phonetic in phonetics) {
                    drawText(
                        phonetic.layout,
                        captionColor,
                        topLeft = Offset(phonetic.x, phoneticBaseline - phonetic.layout.firstBaseline),
                    )
                }
            }
            for (run in row.runs) for (group in run.groups) {
                val lift = liftEnabled && group.effects.lift && row.animated
                val sustained = longToneEnabled && row.animated && time > group.start && time < group.end
                val scaleAmplitude = if (sustained && group.effects.scale) SustainedGlyphScale * group.intensity else 0f
                val staggeredLift = lift && sustained && group.effects.scale
                val glow = sustained && group.effects.glow && (glowEnabled || hdrMaskOnly)
                if (hdrMaskOnly && !glow) continue

                val sharedLift = when {
                    !lift -> 0f
                    // commonSource compares ProfileAnimationUnit, including its exact start.
                    group.commonSource -> liftOffsetAt(time, group.animationUnits.single().timing.start)
                    else -> Float.NaN
                }
                val staticText = group.staticText
                if (!hdrMaskOnly && !debug && staticText != null && !staggeredLift && scaleAmplitude == 0f && !glow) {
                    val liftOffset = when {
                        !sharedLift.isNaN() -> sharedLift
                        group.animationUnits.all { time <= it.timing.start } -> 0f
                        group.animationUnits.all {
                            time.toLong() - it.timing.start >= KaraokeSyllableLiftSettleMs
                        } -> -SyllableLiftPx
                        else -> Float.NaN
                    }
                    if (!liftOffset.isNaN()) {
                        val position = group.staticPosition.copy(
                            y = group.staticPosition.y + row.phoneticHeight + liftOffset,
                        )
                        drawProfileText(run.profile, staticText, position, drawColor)
                        continue
                    }
                }

                val animate = glow || staggeredLift || scaleAmplitude != 0f
                val elapsedMs = if (animate) (time.toLong() - group.start).toFloat() else 0f
                val staggerMs = if (animate) (0.4f * group.duration / group.units.size).coerceAtMost(400f) else 0f
                val angularRate = if (animate) 2 * PI / group.duration.coerceIn(1f, 3_000f) else 0.0
                val release = if (animate) {
                    val tail = ((elapsedMs / group.duration - 0.65f) / 0.35f).coerceIn(0f, 1f)
                    1f - tail * tail * (3f - 2f * tail)
                } else 0f
                val groupGlow = glow && group.effects.glowAsGroup
                val sharedGlow = if (groupGlow) {
                    sustainedGlyphMotion(elapsedMs, angularRate, release)
                } else 0f
                val sharedShadow = if (glowEnabled && groupGlow) glowShadow(captionColor, sharedGlow) else null
                val unitMotion = staggeredLift || scaleAmplitude != 0f || (glow && !groupGlow)
                group.units.forEachIndexed { index, unit ->
                    val motion = if (unitMotion) sustainedGlyphMotion(elapsedMs - staggerMs * index, angularRate, release) else 0f
                    val glowMotion = if (groupGlow) sharedGlow else motion
                    if (hdrMaskOnly && glowMotion <= 0f) return@forEachIndexed

                    val liftOffset = if (sharedLift.isNaN()) liftOffsetAt(time, unit.text.animation.start) else sharedLift
                    val glyphLift = if (staggeredLift) -SyllableLiftPx * motion else 0f
                    val position = unit.position.copy(y = unit.position.y + row.phoneticHeight + liftOffset + glyphLift)
                    val glyphScale = 1f + scaleAmplitude * motion
                    val shadow = if (glowEnabled && glow) sharedShadow ?: glowShadow(captionColor, glowMotion) else Shadow.None
                    scaleKaraokeGlyph(glyphScale, position, unit.width, unit.text.height) {
                        if (hdrMaskOnly) {
                            drawProfileText(run.profile, unit.text, position, Color.White.copy(alpha = glowMotion))
                        } else {
                            drawProfileText(run.profile, unit.text, position, drawColor, shadow)
                            if (debug) {
                                drawRect(Color.Green, position, Size(unit.width, unit.text.height), style = Stroke(1f))
                            }
                        }
                    }
                }
            }
            if (applyMask) {
                val center = sweepCenter(time)
                translate(left = center) {
                    drawRect(
                        brush = sweepBrush,
                        topLeft = bounds.topLeft.copy(x = bounds.left - center),
                        size = bounds.size,
                        blendMode = BlendMode.DstIn,
                    )
                }
            }
            if (saveLayer) canvas.restore()
        }
    }
}

private fun layoutPlayerKaraokeRows(
    rows: List<PreparedRow>,
    density: Density,
    liftEnabled: Boolean,
    longToneEnabled: Boolean,
): List<PlayerKaraokeRow> {
    val compactWrap = rows.size > 1 && rows.any { it.phoneticHeight > 0f }
    // Shaped text can be shared by slices on different visual rows.
    var paint: AndroidPaint? = null
    var bounds: IdentityHashMap<TextLayoutResult, AndroidRect>? = null
    fun inkBounds(text: TextLayoutResult): AndroidRect {
        val cache = bounds ?: IdentityHashMap<TextLayoutResult, AndroidRect>().also { bounds = it }
        return cache.getOrPut(text) {
            val brush = paint ?: AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).also { paint = it }
            text.inkBounds(brush)
        }
    }
    val layout = rows.map { PlayerKaraokeRow(it, liftEnabled, longToneEnabled, compactWrap, ::inkBounds) }
    if (compactWrap) {
        val gap = with(density) { AnnotatedWrapGap.toPx() }
        var offset = 0f
        for (index in 1 until layout.size) {
            val previous = layout[index - 1]
            val row = layout[index]
            if (previous.hasPhonetics || row.hasPhonetics) {
                // Collapse unused space between the visible rows, including the upstream wrap padding.
                offset -= (row.inkTop - previous.inkBottom - gap).coerceAtLeast(0f)
            }
            row.offsetY = offset
        }
    }
    return layout
}

internal fun playerKaraokePrimaryAnchor(
    rows: List<PreparedRow>,
    density: Density,
    fraction: Float,
    liftEnabled: Boolean,
    longToneEnabled: Boolean,
): Float {
    val layout = if (rows.size > 1 && rows.any { it.phoneticHeight > 0f }) {
        layoutPlayerKaraokeRows(rows, density, liftEnabled, longToneEnabled)
    } else null
    var top = Float.POSITIVE_INFINITY
    var bottom = Float.NEGATIVE_INFINITY
    for ((index, row) in rows.withIndex()) {
        val offset = layout?.get(index)?.offsetY ?: 0f
        for (run in row.runs) for (group in run.groups) for (unit in group.units) {
            val textTop = unit.position.y + row.phoneticHeight + offset
            top = minOf(top, textTop)
            bottom = maxOf(bottom, textTop + unit.text.height)
        }
    }
    return if (top.isFinite()) top + (bottom - top) * fraction else 0f
}

private fun TextLayoutResult.inkBounds(paint: AndroidPaint): AndroidRect {
    val input = layoutInput
    val style = input.style
    paint.typeface = input.fontFamilyResolver.resolve(
        style.fontFamily,
        style.fontWeight ?: FontWeight.Normal,
        style.fontStyle ?: FontStyle.Normal,
        style.fontSynthesis ?: FontSynthesis.All,
    ).value as? Typeface ?: Typeface.DEFAULT
    paint.textSize = with(input.density) {
        (style.fontSize.takeIf { it.isSp } ?: 14.sp).toPx()
    }
    val text = input.text.text
    return AndroidRect().also { bounds ->
        paint.getTextBounds(text, 0, text.length, bounds)
        bounds.bottom += ceil(lastBaseline - firstBaseline).toInt()
    }
}

private fun liftOffsetAt(time: Int, start: Int): Float =
    karaokeLiftOffset((time.toLong() - start).toFloat() / KaraokeSyllableLiftSettleMs)

private fun sustainedGlyphMotion(elapsedMs: Float, angularRate: Double, release: Float): Float {
    if (elapsedMs <= 0f || release == 0f) return 0f
    // A critically damped step supplies the gain while a smooth release returns the glyph to rest.
    val phase = (elapsedMs * angularRate).toFloat()
    return (1f - (1f + phase) * exp(-phase)) * release
}

private inline fun DrawScope.scaleKaraokeGlyph(
    factor: Float,
    position: Offset,
    width: Float,
    height: Float,
    draw: DrawScope.() -> Unit,
) {
    if (factor == 1f) draw()
    else scale(factor, Offset(position.x + width / 2f, position.y + height), block = draw)
}

private fun DrawScope.drawProfileText(
    profile: LyricsProfile,
    text: ProfileTextUnit,
    position: Offset,
    color: Color,
    shadow: Shadow = Shadow.None,
) {
    translate(position.x, position.y) {
        with(profile) { draw(text, color, shadow) }
    }
}

internal fun DrawScope.drawLyricsLine(
    rows: List<PreparedRow>,
    currentTimeMs: Int,
    color: Color,
    showDebugRectangles: Boolean = false,
    showPhonetic: Boolean = true,
    glowEnabled: Boolean = true,
    liftEnabled: Boolean = true,
    longToneEnabled: Boolean = true,
    hdrMaskOnly: Boolean = false,
) = layoutPlayerKaraokeRows(rows, this, liftEnabled, longToneEnabled).forEach { row ->
    with(row) {
        draw(currentTimeMs, color, showDebugRectangles, showPhonetic, glowEnabled, liftEnabled, longToneEnabled, hdrMaskOnly)
    }
}

@Composable
internal fun PlayerKaraokeLineText(
    line: KaraokeLine,
    currentTimeProvider: () -> Int,
    modifier: Modifier = Modifier,
    normalLineTextStyle: TextStyle = LocalTextStyle.current,
    accompanimentLineTextStyle: TextStyle = LocalTextStyle.current,
    phoneticTextStyle: TextStyle = LocalTextStyle.current,
    activeColor: Color = Color.White,
    blendMode: BlendMode = BlendMode.SrcOver,
    showDebugRectangles: Boolean = false,
    showTranslation: Boolean = true,
    showPhonetic: Boolean = true,
    precalculatedLayout: PreparedLine? = null,
    textMeasurer: TextMeasurer = rememberTextMeasurer(),
    glowEnabled: Boolean = true,
    liftEnabled: Boolean = true,
    longToneEnabled: Boolean = true,
    hdrAccent: PlayerLyricHdrAccent? = null,
    translationTextStyle: TextStyle = LocalTextStyle.current,
    isSelected: Boolean = true,
    accompanimentSpacing: Dp = 15.dp,
) {
    BoxWithConstraints(
        modifier.fillMaxWidth().padding(
            vertical = 8.dp,
            horizontal = if (line is KaraokeLine.AccompanimentKaraokeLine) 0.dp else 16.dp,
        ),
    ) {
        val density = LocalDensity.current
        val width = with(density) { maxWidth.roundToPx().coerceAtLeast(1).toFloat() }
        val prepared = remember(
            precalculatedLayout, line, textMeasurer, normalLineTextStyle, accompanimentLineTextStyle,
            phoneticTextStyle, translationTextStyle, width, density, showPhonetic,
        ) {
            precalculatedLayout?.takeIf { it.width == width }
                ?: preparePlayerKaraokeLine(
                    line, textMeasurer, normalLineTextStyle, accompanimentLineTextStyle, phoneticTextStyle,
                    translationTextStyle, width, density.density, showPhonetic, density.fontScale,
                )
        }
        PlayerPreparedKaraokeLine(
            prepared, currentTimeProvider, activeColor, blendMode, showDebugRectangles, showTranslation,
            showPhonetic, glowEnabled, liftEnabled, longToneEnabled, hdrAccent, isSelected, accompanimentSpacing,
        )
    }
}

@Composable
private fun PlayerPreparedKaraokeLine(
    prepared: PreparedLine,
    currentTimeProvider: () -> Int,
    activeColor: Color,
    blendMode: BlendMode,
    showDebugRectangles: Boolean,
    showTranslation: Boolean,
    showPhonetic: Boolean,
    glowEnabled: Boolean,
    liftEnabled: Boolean,
    longToneEnabled: Boolean,
    hdrAccent: PlayerLyricHdrAccent?,
    isSelected: Boolean,
    accompanimentSpacing: Dp,
) {
    val textAlign = if (prepared.rightAligned) TextAlign.Right else TextAlign.Left

    @Composable
    fun Accompaniments(lines: List<PreparedLine>, before: Boolean) {
        for (line in lines) key(line) {
            val visible by remember(line, prepared.source.start, currentTimeProvider, isSelected) {
                derivedStateOf {
                    isSelected || currentTimeProvider().let { time ->
                        time < prepared.source.start && time >= line.source.start && time < line.source.end
                    }
                }
            }
            AnimatedVisibility(
                visible = visible,
                enter = EnterTransition.None,
                exit = ExitTransition.None,
            ) {
                val slotProgress by transition.animateFloat(
                    transitionSpec = { AccompanimentSlotSpring },
                    label = "Accompaniment slot",
                ) { if (it == EnterExitState.Visible) 1f else 0f }
                val appearance by transition.animateFloat(
                    transitionSpec = {
                        if (targetState == EnterExitState.Visible) {
                            spring(AccompanimentEnterDampingRatio, AccompanimentEnterStiffness)
                        } else {
                            spring(stiffness = AccompanimentExitStiffness)
                        }
                    },
                    label = "Accompaniment appearance",
                ) { if (it == EnterExitState.Visible) 1f else 0f }
                val origin = TransformOrigin(if (line.rightAligned) 1f else 0f, if (before) 1f else 0f)
                LyricsLineItem(
                    isFocused = true, isRightAligned = line.rightAligned, onLineClicked = {}, onLinePressed = {},
                    blurRadius = { 0f }, blendMode = blendMode, activeAlpha = 0.6f, inactiveAlpha = 0.2f,
                    isInteractive = false,
                    modifier = Modifier.layout { measurable, constraints ->
                        val text = measurable.measure(constraints.copy(minHeight = 0))
                        val spacing = accompanimentSpacing.roundToPx().coerceAtLeast(0)
                        val fullHeight = text.height + spacing
                        // Report the changing slot height to the list, including the gap next to the main lyric.
                        val height = constraints.constrainHeight(
                            (fullHeight * slotProgress.coerceIn(0f, 1f)).roundToInt(),
                        )
                        layout(text.width, height) {
                            val progress = appearance.coerceIn(0f, 1f)
                            val scale = AccompanimentRestScale + (1f - AccompanimentRestScale) * progress
                            val clearance = height - text.height * scale
                            if (progress > 0f && clearance >= 0f) {
                                // Fade in as the complete layer fits, keeping its captions inside the slot.
                                val gap = clearance.toInt().coerceAtMost(spacing)
                                val y = if (before) height - gap - text.height else gap
                                val roomAlpha = if (spacing > 0) (2f * clearance / spacing).coerceAtMost(1f) else 1f
                                text.placeWithLayer(0, y) {
                                    alpha = minOf(progress, roomAlpha)
                                    scaleX = scale
                                    scaleY = scale
                                    transformOrigin = origin
                                }
                            }
                        }
                    },
                ) {
                    PlayerPreparedKaraokeLine(
                        line, currentTimeProvider, activeColor, blendMode, showDebugRectangles, showTranslation,
                        showPhonetic, glowEnabled, liftEnabled, longToneEnabled, hdrAccent = null, isSelected = visible,
                        accompanimentSpacing = accompanimentSpacing,
                    )
                }
            }
        }
    }

    val density = LocalDensity.current
    val rows = remember(prepared, density, liftEnabled, longToneEnabled) {
        layoutPlayerKaraokeRows(prepared.rows, density, liftEnabled, longToneEnabled)
    }
    val masks = if (hdrAccent != null && glowEnabled && longToneEnabled) {
        remember(rows, currentTimeProvider, liftEnabled) {
            rows.filter { it.glowGroups.isNotEmpty() }.map { row ->
                val active = derivedStateOf { row.isGlowActive(currentTimeProvider()) }
                PlayerLyricHdrAccent.Mask(
                    bounds = row.prepared.bounds.translate(Offset(0f, row.offsetY)),
                    isActive = { active.value },
                    draw = {
                        with(row) {
                            draw(currentTimeProvider(), Color.White, false, false, false, liftEnabled, true, true)
                        }
                    },
                )
            }
        }
    } else emptyList()
    if (hdrAccent != null && masks.isNotEmpty()) {
        DisposableEffect(hdrAccent, masks) {
            masks.forEach(hdrAccent::add)
            onDispose { masks.forEach(hdrAccent::remove) }
        }
    }

    val translation = prepared.translation.takeIf { showTranslation }
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = if (prepared.rightAligned) AbsoluteAlignment.Right else AbsoluteAlignment.Left,
    ) {
        Accompaniments(prepared.before, before = true)
        if (rows.isNotEmpty()) Canvas(
            Modifier.fillMaxWidth().height(with(density) { (prepared.height + rows.last().offsetY).toDp() })
                .then(
                    if (hdrAccent != null && masks.isNotEmpty()) {
                        Modifier.onGloballyPositioned { coordinates ->
                            masks.forEach { it.coordinates = coordinates }
                            hdrAccent.geometryChanged()
                        }.onLayoutRectChanged(throttleMillis = 0, debounceMillis = 0) {
                            hdrAccent.geometryChanged()
                        }
                    } else Modifier,
                ),
        ) {
            val time = currentTimeProvider()
            for (row in rows) with(row) {
                draw(time, activeColor, showDebugRectangles, showPhonetic, glowEnabled, liftEnabled, longToneEnabled, false)
            }
        }
        if (translation != null) {
            Text(
                prepared.source.translation.orEmpty(),
                modifier = Modifier.padding(top = if (rows.isNotEmpty()) KaraokeCaptionSpacing else 0.dp),
                color = activeColor.copy(alpha = 0.4f),
                textAlign = textAlign,
                style = translation.layoutInput.style,
            )
        }
        if (showPhonetic) prepared.phonetic?.let { phonetic ->
            val spacing = if (rows.isNotEmpty() || translation != null) KaraokeCaptionSpacing else 0.dp
            Text(
                prepared.source.phonetic.orEmpty(),
                modifier = Modifier.padding(top = spacing),
                color = activeColor.copy(alpha = 0.6f),
                textAlign = textAlign,
                style = phonetic.layoutInput.style,
            )
        }
        Accompaniments(prepared.after, before = false)
    }
}
