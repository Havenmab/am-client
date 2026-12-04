/*
 * Copyright 2025 6xingyv
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 *
 * Adapted from KaraokeLyricsView and LyricsLineItem in com.mocharealm.accompanist:lyrics-ui:1.0.19.
 * Upstream: https://github.com/6xingyv/accompanist-lyrics-ui
 * Modified for Mei: scrolling is owned by the player, which supplies manual
 * browsing state, while karaoke rendering can use a separate display clock.
 */

package com.ljyh.mei.ui.component.player.component

import android.text.TextDirectionHeuristics
import androidx.compose.animation.Crossfade
import androidx.compose.animation.ExperimentalAnimationApi
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.utils.lyric.KaraokeRenderTimeWindow
import com.ljyh.mei.utils.lyric.karaokeRenderTimeWindow
import com.mocharealm.accompanist.lyrics.core.model.ISyncedLine
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import com.mocharealm.accompanist.lyrics.ui.composable.lyrics.SyncedLineText
import com.mocharealm.accompanist.lyrics.ui.preparation.PreparedLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private data class FocusState(
    val firstIndex: Int,
    val allIndices: List<Int>,
    val quietInterval: IntRange?,
    val upcomingIndex: Int?,
)

private const val DimLyricBrightness = 0.4f
private const val BrowsingLyricBrightness = 0.72f
private const val LyricBrightnessSteps = 96
private const val MaxLyricBlurDistance = 4
private val LyricRowSeparation = 1.dp
private const val LyricBlurStepsPerPx = 2
private const val MaxCachedLyricBlurPx = 24
// Brightness and blur share the native row-focus timing curve.
private val lyricFocusTransition = tween<Float>(120, easing = CubicBezierEasing(0.33f, 0f, 0.20f, 0.10f))
private val lyricRowShape = ContinuousRoundedRectangle(8.dp)

private val lyricBrightnessFilters by lazy {
    Array(LyricBrightnessSteps) { index ->
        val gain = DimLyricBrightness + (1f - DimLyricBrightness) * index / LyricBrightnessSteps
        ColorFilter.colorMatrix(ColorMatrix().apply { setToScale(gain, gain, gain, 1f) })
    }
}

private val lyricBlurEffects by lazy {
    Array(MaxCachedLyricBlurPx * LyricBlurStepsPerPx) { index ->
        val radius = (index + 1).toFloat() / LyricBlurStepsPerPx
        BlurEffect(radius, radius, TileMode.Clamp)
    }
}

private fun cachedLyricBlurEffect(radius: Float): BlurEffect? {
    if (radius <= 0f) return null
    val step = (radius * LyricBlurStepsPerPx).roundToInt()
    if (step <= 0) return null
    return if (step <= lyricBlurEffects.size) {
        lyricBlurEffects[step - 1]
    } else {
        val quantized = step.toFloat() / LyricBlurStepsPerPx
        BlurEffect(quantized, quantized, TileMode.Clamp)
    }
}

internal fun lyricEdgeFadeBrush(height: Float, top: Float, bottom: Float): Brush? {
    if (height <= 0f || (top <= 0f && bottom <= 0f)) return null
    val topFraction = (top / height).coerceIn(0f, 1f)
    val bottomFraction = (bottom / height).coerceIn(0f, 1f - topFraction)
    return Brush.verticalGradient(
        0f to if (topFraction > 0f) Color.Transparent else Color.Black,
        topFraction to Color.Black,
        1f - bottomFraction to Color.Black,
        1f to if (bottomFraction > 0f) Color.Transparent else Color.Black,
        endY = height,
    )
}

internal fun lyricControlsFadeBrush(
    height: Float,
    fadeRange: (Float) -> ClosedFloatingPointRange<Float>?,
): Brush? {
    val range = fadeRange(height) ?: return null
    if (range.start >= height || range.endInclusive <= range.start) return null
    return Brush.verticalGradient(
        colors = listOf(Color.Black, Color.Transparent),
        startY = range.start,
        endY = range.endInclusive,
    )
}

/**
 * Renders lyrics while the caller owns automatic scrolling and manual browsing state.
 * A non-null [showUpcomingLine] limits the floating window to the focused rows and optionally one upcoming row.
 */
@OptIn(ExperimentalAnimationApi::class)
@Composable
internal fun PlayerLyricsView(
    listState: LazyListState,
    lyrics: SyncedLyrics,
    currentPosition: () -> Int,
    onLineClicked: (ISyncedLine) -> Unit,
    onLinePressed: (ISyncedLine) -> Unit,
    isManualScrolling: Boolean,
    modifier: Modifier = Modifier,
    listModifier: Modifier = modifier,
    normalLineTextStyle: TextStyle = LocalTextStyle.current.copy(
        fontSize = 34.sp,
        fontWeight = FontWeight.Bold,
        textMotion = TextMotion.Animated,
    ),
    accompanimentLineTextStyle: TextStyle = LocalTextStyle.current.copy(
        fontSize = 20.sp,
        fontWeight = FontWeight.Bold,
        textMotion = TextMotion.Animated,
    ),
    textColor: Color = Color.White,
    phoneticTextStyle: TextStyle = lyricPhoneticStyle(normalLineTextStyle),
    blendMode: BlendMode = BlendMode.Plus,
    useBlurEffect: Boolean = true,
    showTranslation: Boolean = true,
    showPhonetic: Boolean = true,
    isVerbatim: Boolean = true,
    offset: Dp = 32.dp,
    keepAliveZone: Dp = 100.dp,
    blurDelta: Float = 3f,
    showDebugRectangles: Boolean = false,
    placementGeneration: Int = 0,
    rowStagger: () -> LyricRowStagger? = { null },
    translationLineTextStyle: TextStyle = LocalTextStyle.current,
    topFadeHeight: Dp = 20.dp,
    bottomFadeHeight: Dp = 100.dp,
    contentModifier: Modifier = Modifier,
    controlsFadeRange: (Float) -> ClosedFloatingPointRange<Float>? = { null },
    isInteractive: Boolean = true,
    precomputeLineLayouts: Boolean = true,
    onPreparedLayouts: (Map<Int, PreparedLine>) -> Unit = {},
    isolateFadeLayer: Boolean = true,
    renderPosition: () -> Int = currentPosition,
    quietIntervals: List<IntRange> = remember(lyrics.lines) { lyricQuietIntervals(lyrics.lines) },
    glowEnabled: Boolean = true,
    liftEnabled: Boolean = true,
    longToneEnabled: Boolean = true,
    isBrowsing: () -> Boolean = { false },
    hdrAccent: PlayerLyricHdrAccent? = null,
    renderWindows: List<KaraokeRenderTimeWindow?>? = null,
    showUpcomingLine: Boolean? = null,
    regularLyricsLayout: Boolean = false,
) {
    val stableNormalTextStyle = remember(normalLineTextStyle) { normalLineTextStyle }
    val stableAccompanimentTextStyle =
        remember(accompanimentLineTextStyle) { accompanimentLineTextStyle }
    val stablePhoneticTextStyle = remember(phoneticTextStyle) { phoneticTextStyle }
    // Theme line heights are fixed in sp and can be smaller than the selected font.
    val translationTextStyle = translationLineTextStyle.copy(lineHeight = 1.2.em)
    val stableOffset = remember(offset) { offset }
    val stableBlendMode = remember(blendMode) { blendMode }
    val browsing = isBrowsing()
    val inactiveRowBrightness = if (browsing) BrowsingLyricBrightness else DimLyricBrightness
    val interludeSpacing = if (regularLyricsLayout) 40.dp else 25.dp
    val accompanimentSpacing = if (regularLyricsLayout) 30.dp else 15.dp

    val textMeasurer = rememberTextMeasurer()
    val warmupTextMeasurer = rememberTextMeasurer(cacheSize = 0)
    val density = LocalDensity.current
    val flingBehavior = remember(density) { LyricFlingBehavior(with(density) { 5.dp.toPx() }) }
    var listWidth by remember { mutableStateOf(0) }
    val publishPreparedLayouts by rememberUpdatedState(onPreparedLayouts)
    val layoutCache = remember(
        lyrics,
        isVerbatim,
        stableNormalTextStyle,
        stableAccompanimentTextStyle,
        stablePhoneticTextStyle,
        translationTextStyle,
        showPhonetic,
        warmupTextMeasurer,
        density,
        listWidth,
        precomputeLineLayouts,
    ) { mutableStateOf(emptyMap<Int, PreparedLine>()) }

    LaunchedEffect(layoutCache, listState) {
        // The incoming mix layer only measures the rows it needs to show.
        if (!isVerbatim || !precomputeLineLayouts || listWidth <= 0) return@LaunchedEffect
        val width = with(density) { (listWidth - 2 * 16.dp.roundToPx()).coerceAtLeast(1).toFloat() }
        snapshotFlow { listState.firstVisibleItemIndex / 8 * 8 }.collectLatest { start ->
            val previous = layoutCache.value
            val next = withContext(Dispatchers.Default) {
                buildMap {
                    val end = (start + 23).coerceAtMost(lyrics.lines.lastIndex)
                    for (index in (start - 8).coerceAtLeast(0)..end) {
                        ensureActive()
                        val line = lyrics.lines[index] as? KaraokeLine.MainKaraokeLine ?: continue
                        put(
                            index,
                            previous[index] ?: preparePlayerKaraokeLine(
                                line, warmupTextMeasurer, stableNormalTextStyle, stableAccompanimentTextStyle,
                                stablePhoneticTextStyle, translationTextStyle, width, density.density,
                                showPhonetic, density.fontScale,
                            ),
                        )
                    }
                }
            }
            layoutCache.value = next
            publishPreparedLayouts(next)
        }
    }

    val focusPosition by rememberUpdatedState(currentPosition)
    val drawPosition by rememberUpdatedState(renderPosition)
    val timeProvider = remember { { focusPosition() } }
    val renderTimeProvider = remember { { drawPosition() } }

    val accompanimentToMainMap = remember(lyrics.lines) {
        lyricAccompanimentOwners(lyrics.lines)
    }

    val lyricsFocusState = remember(lyrics, accompanimentToMainMap, quietIntervals, showUpcomingLine) {
        derivedStateOf {
            val time = timeProvider()
            val activeIndices = activeMainLyricLineIndices(lyrics.lines, time, accompanimentToMainMap)
            val first = activeIndices.firstOrNull() ?: upcomingMainLyricLineIndex(lyrics.lines, time)
            val upcoming = if (showUpcomingLine == true) {
                val last = activeIndices.lastOrNull() ?: first
                (last + 1 until lyrics.lines.size).firstOrNull {
                    lyrics.lines[it] !is KaraokeLine.AccompanimentKaraokeLine
                }
            } else null
            FocusState(first, activeIndices, lyricQuietIntervalAt(quietIntervals, time), upcoming)
        }
    }

    val currentLyrics = lyrics to isVerbatim
    val lyricsTransition = updateTransition(currentLyrics, label = "Lyrics content")
    val settledAccent = hdrAccent?.takeIf {
        !lyricsTransition.isRunning && lyricsTransition.currentState == lyricsTransition.targetState
    }
    lyricsTransition.Crossfade { (lyrics, isVerbatim) ->
        Box(modifier = modifier.clipToBounds()) {
            val motionScope = key(placementGeneration) { rememberCoroutineScope() }
            val rowMotion = remember(motionScope) { LyricRowsMotion(motionScope) }
            val isCurrentLyrics = lyrics == currentLyrics.first && isVerbatim == currentLyrics.second
            LazyColumn(
                state = listState,
                flingBehavior = flingBehavior,
                userScrollEnabled = isInteractive,
                modifier = listModifier
                    .fillMaxSize()
                    .then(contentModifier)
                    .onSizeChanged { listWidth = it.width }
                    .then(
                        if (settledAccent != null) {
                            Modifier.onGloballyPositioned(settledAccent::positionViewport)
                        } else Modifier,
                    )
                    .then(
                        if (isolateFadeLayer) Modifier.graphicsLayer {
                            compositingStrategy = CompositingStrategy.Offscreen
                        } else Modifier,
                    )
                    .drawWithCache {
                        val edgeBrush = lyricEdgeFadeBrush(
                            size.height, topFadeHeight.toPx(), bottomFadeHeight.toPx(),
                        )
                        var cachedControlsStops = Offset.Unspecified
                        var cachedControlsBrush: Brush? = null
                        onDrawWithContent {
                            if (size.width <= 0f || size.height <= 0f) return@onDrawWithContent
                            // Bound keep-alive rows to the fade rect even when reusing an ancestor
                            // offscreen layer so contentModifier translations cannot expose unmasked rows.
                            clipRect {
                                this@onDrawWithContent.drawContent()
                                if (edgeBrush != null) {
                                    drawRect(
                                        brush = edgeBrush,
                                        blendMode = BlendMode.DstIn
                                    )
                                }
                                val controlsRange = controlsFadeRange(size.height)
                                if (controlsRange != null && controlsRange.start < size.height &&
                                    controlsRange.endInclusive > controlsRange.start
                                ) {
                                    val stops = Offset(controlsRange.start, controlsRange.endInclusive)
                                    if (cachedControlsStops != stops) {
                                        cachedControlsStops = stops
                                        cachedControlsBrush = Brush.verticalGradient(
                                            colors = listOf(Color.Black, Color.Transparent),
                                            startY = controlsRange.start,
                                            endY = controlsRange.endInclusive,
                                        )
                                    }
                                    cachedControlsBrush?.let { brush ->
                                        drawRect(brush = brush, blendMode = BlendMode.DstIn)
                                    }
                                }
                            }
                        }
                    }
                    .layout { measurable, constraints ->
                        val extraHeightPx = (keepAliveZone * 2).roundToPx()

                        val placeable = measurable.measure(
                            constraints.copy(
                                maxHeight = constraints.maxHeight + extraHeightPx
                            )
                        )

                        layout(constraints.maxWidth, constraints.maxHeight) {
                            placeable.place(0, -(keepAliveZone.roundToPx()))
                        }
                    },
                contentPadding = PaddingValues(vertical = stableOffset + keepAliveZone)
            ) {
                itemsIndexed(
                    items = lyrics.lines,
                    key = { index, line -> "${line.start}-${line.end}-$index" }
                ) { index, line ->
                    val isCurrentFocusLine by remember(lyricsFocusState, index) {
                        derivedStateOf { index in lyricsFocusState.value.allIndices }
                    }
                    val visibleInFloatingWindow = if (showUpcomingLine == null) true else {
                        val visible by remember(lyricsFocusState, index) {
                            derivedStateOf {
                                val focus = lyricsFocusState.value
                                index == focus.firstIndex || index in focus.allIndices || index == focus.upcomingIndex
                            }
                        }
                        visible
                    }
                    val isLineRtl =
                        when (line) {
                            is KaraokeLine -> {
                                remember(line.syllables) {
                                    line.syllables.joinToString("") { it.content }.isLyricRtl()
                                }
                            }

                            else -> false
                        }
                    val isLineRightAligned = when (line) {
                        is KaraokeLine -> {
                            remember { line.alignment == KaraokeAlignment.End }
                        }

                        else -> false
                    }
                    val isVisualRightAligned = remember(isLineRightAligned, isLineRtl) {
                        if (isLineRightAligned) !isLineRtl
                        else isLineRtl
                    }

                    val distanceWeightState = remember(lyricsFocusState, index) {
                        derivedStateOf {
                            val focus = lyricsFocusState.value
                            val start = focus.allIndices.firstOrNull() ?: focus.firstIndex
                            val end = focus.allIndices.lastOrNull() ?: focus.firstIndex
                            maxOf(0, start - index, index - end)
                        }
                    }

                    val blurDistance by remember(distanceWeightState) {
                        derivedStateOf {
                            distanceWeightState.value.coerceAtMost(MaxLyricBlurDistance)
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .layout { measurable, constraints ->
                                val row = measurable.measure(constraints)
                                layout(row.width, row.height) {
                                    val y = if (isCurrentLyrics) rowMotion.offset(
                                        index, listState.layoutInfo, lyrics.lines.size,
                                        isBrowsing() || isManualScrolling, rowStagger(),
                                    ) else 0
                                    row.place(0, y)
                                }
                            }
                            .padding(bottom = if (line is KaraokeLine.AccompanimentKaraokeLine) 0.dp else LyricRowSeparation)
                            // Preserve row measurements so revealing a line cannot shift the scroll target.
                            .then(
                                if (visibleInFloatingWindow) Modifier
                                else Modifier.drawWithContent {}.clearAndSetSemantics { hideFromAccessibility() },
                            ),
                        horizontalAlignment = if (isVisualRightAligned) Alignment.End else Alignment.Start
                    ) {
                        val quietInterval by remember(lyricsFocusState, index, lyrics, isCurrentLyrics) {
                            derivedStateOf {
                                val focus = lyricsFocusState.value
                                focus.quietInterval.takeIf { index == focus.firstIndex && isCurrentLyrics }
                            }
                        }
                        quietInterval?.let { interval ->
                            val previousTextLine = remember(lyrics.lines, index) {
                                (index - 1 downTo 0).firstNotNullOfOrNull { previousIndex ->
                                    lyrics.lines[previousIndex].takeUnless { it is KaraokeLine.AccompanimentKaraokeLine }
                                }
                            }
                            val trailingTextPadding = (if (previousTextLine is SyncedLine) 12.dp else 8.dp) + LyricRowSeparation
                            val leadingTextPadding = if (line is SyncedLine) 12.dp else 8.dp
                            val centerOffset = if (previousTextLine == null) 0.dp
                                else (leadingTextPadding - trailingTextPadding) / 2
                            LyricWaitingDots(
                                interval = interval,
                                currentTime = renderTimeProvider,
                                alignment = when (val alignmentLine = previousTextLine ?: line) {
                                    is KaraokeLine -> alignmentLine.alignment
                                    is SyncedLine -> if (alignmentLine.content.isLyricRtl()) KaraokeAlignment.End
                                        else KaraokeAlignment.Start
                                    else -> KaraokeAlignment.Start
                                },
                                centerOffset = centerOffset,
                                lineSpacing = interludeSpacing,
                            )
                        }


                        val targetBlurRadius = if (useBlurEffect && !browsing && !isManualScrolling) {
                            blurDistance * blurDelta
                        } else 0f

                        when (line) {
                            is KaraokeLine -> {
                                if (line is KaraokeLine.MainKaraokeLine) {
                                    PlayerLyricsLineItem(
                                        isFocused = isCurrentFocusLine,
                                        isRightAligned = isVisualRightAligned,
                                        onLineClicked = { onLineClicked(line) },
                                        onLinePressed = { onLinePressed(line) },
                                        blurRadius = targetBlurRadius,
                                        inactiveBrightness = inactiveRowBrightness,
                                        blendMode = stableBlendMode,
                                        isInteractive = isInteractive,
                                    ) {
                                        if (!isVerbatim) {
                                            // Pronunciation wraps LRC in KaraokeLine without adding word timing.
                                            LineSyncedPhoneticText(
                                                line = line,
                                                isRightAligned = isVisualRightAligned,
                                                textStyle = stableNormalTextStyle,
                                                translationTextStyle = translationTextStyle,
                                                phoneticTextStyle = stablePhoneticTextStyle,
                                                textColor = textColor,
                                                blendMode = stableBlendMode,
                                                showTranslation = showTranslation,
                                                showPhonetic = showPhonetic,
                                            )
                                        } else {
                                            val window = remember(line, renderWindows, isCurrentLyrics) {
                                                if (renderWindows != null && isCurrentLyrics) {
                                                    renderWindows.getOrNull(index)
                                                } else karaokeRenderTimeWindow(line)
                                            }
                                            val lineTimeProvider = remember(window, renderTimeProvider) {
                                                if (window == null) renderTimeProvider else {
                                                    // Reuse static row pixels; every active animation
                                                    // still receives the original playback clock.
                                                    val renderTime = derivedStateOf { window.sample(renderTimeProvider()) }
                                                    val provider: () -> Int = { renderTime.value }
                                                    provider
                                                }
                                            }
                                            // Each row keeps the layout it entered with. Warmup supplies
                                            // future rows instead of remeasuring already-visible text.
                                            val precalculatedLayout = remember(layoutCache, isCurrentLyrics, index) {
                                                if (isCurrentLyrics) {
                                                    Snapshot.withoutReadObservation { layoutCache.value[index] }
                                                } else null
                                            }
                                            CompositionLocalProvider(LocalTextStyle provides translationTextStyle) {
                                                PlayerKaraokeLineText(
                                                    line = line,
                                                    currentTimeProvider = lineTimeProvider,
                                                    normalLineTextStyle = stableNormalTextStyle,
                                                    accompanimentLineTextStyle = stableAccompanimentTextStyle,
                                                    phoneticTextStyle = stablePhoneticTextStyle,
                                                    activeColor = textColor,
                                                    blendMode = stableBlendMode,
                                                    showDebugRectangles = showDebugRectangles,
                                                    showTranslation = showTranslation,
                                                    showPhonetic = showPhonetic,
                                                    glowEnabled = glowEnabled,
                                                    liftEnabled = liftEnabled,
                                                    longToneEnabled = longToneEnabled,
                                                    precalculatedLayout = precalculatedLayout,
                                                    translationTextStyle = translationTextStyle,
                                                    textMeasurer = textMeasurer,
                                                    hdrAccent = settledAccent?.takeIf {
                                                        isCurrentFocusLine && isCurrentLyrics
                                                    },
                                                    isSelected = isCurrentFocusLine,
                                                    accompanimentSpacing = accompanimentSpacing,
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            is SyncedLine -> {
                                val isLineRtl = remember(line.content) { line.content.isLyricRtl() }
                                val displayLine = remember(line) {
                                    line.copy(
                                        content = line.content.withSfProLyricDigits(),
                                        translation = line.translation?.withSfProLyricDigits(),
                                    )
                                }
                                PlayerLyricsLineItem(
                                    isFocused = isCurrentFocusLine,
                                    isRightAligned = isLineRtl,
                                    onLineClicked = { onLineClicked(line) },
                                    onLinePressed = { onLinePressed(line) },
                                    blurRadius = targetBlurRadius,
                                    inactiveBrightness = inactiveRowBrightness,
                                    blendMode = stableBlendMode,
                                    isInteractive = isInteractive,
                                ) {
                                    // Translation Text inherits this style; primary and phonetic text use explicit styles.
                                    CompositionLocalProvider(LocalTextStyle provides translationTextStyle) {
                                        SyncedLineText(
                                            line = displayLine,
                                            isLineRtl = isLineRtl,
                                            textStyle = stableNormalTextStyle.copy(lineHeight = 1.2.em),
                                            textColor = textColor,
                                            showTranslation = showTranslation,
                                            translationTextStyle = translationTextStyle,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                item("BottomSpacing") {
                    Spacer(
                        modifier = Modifier.fillMaxWidth().height(2000.dp)
                    )
                }
            }
        }
    }
}

internal fun String.isLyricRtl(): Boolean =
    TextDirectionHeuristics.FIRSTSTRONG_LTR.isRtl(this, 0, length)

internal fun String.withSfProLyricDigits(): String {
    // SF Pro covers ASCII digits. Keep other characters in the source typography.
    val firstDigit = indexOfFirst { it in '０'..'９' }
    if (firstDigit < 0) return this
    return buildString(length) {
        append(this@withSfProLyricDigits, 0, firstDigit)
        for (index in firstDigit until this@withSfProLyricDigits.length) {
            val character = this@withSfProLyricDigits[index]
            append(if (character in '０'..'９') '0' + (character - '０') else character)
        }
    }
}

internal fun lyricPhoneticStyle(style: TextStyle): TextStyle = style.copy(
    fontSize = if (style.fontSize == androidx.compose.ui.unit.TextUnit.Unspecified) 13.sp
        else (style.fontSize.value * 0.5f).coerceAtLeast(12f).sp,
    fontWeight = FontWeight.Normal,
)

@Composable
private fun PlayerLyricsLineItem(
    isFocused: Boolean,
    isRightAligned: Boolean,
    onLineClicked: () -> Unit,
    onLinePressed: () -> Unit,
    blurRadius: Float,
    inactiveBrightness: Float,
    blendMode: BlendMode,
    isInteractive: Boolean,
    content: @Composable () -> Unit,
) {
    val scale by animateFloatAsState(
        if (isFocused) 1f else 0.98f,
        if (isFocused) tween(600, easing = LinearOutSlowInEasing) else tween(300, easing = EaseInOut),
        label = "Lyric row scale",
    )
    val brightness by animateFloatAsState(
        if (isFocused) 1f else inactiveBrightness,
        lyricFocusTransition,
        label = "Lyric row brightness",
    )
    val blur = animateFloatAsState(blurRadius, lyricFocusTransition, label = "Lyric row blur")
    Box(
        modifier = Modifier.fillMaxWidth()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(if (isRightAligned) 1f else 0f, 1f)
                this.blendMode = blendMode
                compositingStrategy = CompositingStrategy.Offscreen
                renderEffect = cachedLyricBlurEffect(blur.value)
                // Attenuate neutral RGB after rendering the row and its karaoke mask.
                // Coverage stays intact, and gains never exceed the original source.
                val step = ((brightness - DimLyricBrightness) * LyricBrightnessSteps /
                    (1f - DimLyricBrightness)).roundToInt()
                colorFilter = if (step >= LyricBrightnessSteps) null
                    else lyricBrightnessFilters[step.coerceAtLeast(0)]
            }
            .then(
                if (isInteractive) Modifier.clip(lyricRowShape).combinedClickable(
                    onClick = onLineClicked,
                    onLongClick = onLinePressed,
                ) else Modifier,
            )
    ) {
        content()
    }
}

@Composable
private fun LineSyncedPhoneticText(
    line: KaraokeLine.MainKaraokeLine,
    isRightAligned: Boolean,
    textStyle: TextStyle,
    translationTextStyle: TextStyle,
    phoneticTextStyle: TextStyle,
    textColor: Color,
    blendMode: BlendMode,
    showTranslation: Boolean,
    showPhonetic: Boolean,
) {
    val content = remember(line.syllables) { line.syllables.joinToString("") { it.content }.withSfProLyricDigits() }
    val translation = remember(line.translation) { line.translation?.withSfProLyricDigits() }
    val phonetic = remember(line.phonetic) { line.phonetic?.withSfProLyricDigits() }
    val textAlign = if (isRightAligned) TextAlign.End else TextAlign.Start
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp, horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
        horizontalAlignment = if (isRightAligned) Alignment.End else Alignment.Start,
    ) {
        Text(
            text = content,
            style = textStyle.copy(lineHeight = 1.2.em),
            color = textColor,
            textAlign = textAlign,
        )
        if (showTranslation) {
            translation?.let {
                Text(
                    text = it,
                    style = translationTextStyle,
                    color = textColor.copy(alpha = 0.4f),
                    textAlign = textAlign,
                )
            }
        }
        if (showPhonetic) {
            phonetic?.let {
                Text(
                    text = it,
                    style = phoneticTextStyle.copy(lineHeight = 1.2.em),
                    color = textColor.copy(alpha = 0.6f),
                    textAlign = textAlign,
                )
            }
        }
    }
}
