package com.ljyh.mei.ui.component.player.component

import android.view.ViewConfiguration
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.InfiniteTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.capsule.ContinuousCapsule
import com.ljyh.mei.R
import com.ljyh.mei.constants.LyricRomanizationEnabledKey
import com.ljyh.mei.constants.LyricTranslationEnabledKey
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.sing.KaraokeSettings
import com.ljyh.mei.ui.component.sheet.LocalPlayerSheet
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import io.github.neoruaa.glasmio.ui.GlasmioMenuItem
import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.LyricVoice
import kotlin.math.abs
import kotlinx.coroutines.delay

private const val KARAOKE_PRESS_SCALE = 1.5f
internal val LYRIC_TOOL_BUTTON_SIZE = 36.dp
internal val KARAOKE_DRAG_WIDTH = LYRIC_TOOL_BUTTON_SIZE * KARAOKE_PRESS_SCALE
private val KARAOKE_SLIDER_HEIGHT = LYRIC_TOOL_BUTTON_SIZE * 2.5f
private val KARAOKE_DRAG_HEIGHT = KARAOKE_SLIDER_HEIGHT * KARAOKE_PRESS_SCALE
private val ANNOTATION_ICON_SIZE = 28.dp
private val AnnotationMenuGap = 8.dp

private val KARAOKE_MIN_VALUE = KaraokeSettings.MIN_LEVEL
private const val INACTIVE_TOOL_OPACITY = 0.12f

private fun Modifier.activeLyricToolLayer(active: Boolean): Modifier =
    if (active) playerAdditiveLayer().graphicsLayer {
        // Match the toolbar: cut out the glyph before fading and adding the surface to the backdrop.
        alpha = PLAYER_ACTION_OPACITY
        compositingStrategy = CompositingStrategy.Offscreen
    } else this

internal fun LyricSong?.hasTranslation(): Boolean =
    this?.lines?.any { line ->
        line.main.translation.isNotBlank() || line.background.translation.isNotBlank()
    } == true

internal fun LyricSong?.hasPronunciation(): Boolean =
    this?.lines?.any { it.main.hasPronunciation() || it.background.hasPronunciation() } == true

private fun LyricVoice.hasPronunciation(): Boolean =
    pronunciation.isNotBlank() || tokens.any { it.pronunciation.isNotBlank() }

@Composable
private fun PlayerLyricAnnotationButton(
    translationEnabled: Boolean,
    romanizationEnabled: Boolean,
    translationAvailable: Boolean,
    romanizationAvailable: Boolean,
    onTranslationChange: (Boolean) -> Unit,
    onRomanizationChange: (Boolean) -> Unit,
    onMenuOpenChanged: (Boolean) -> Unit,
    menuOpensDownward: Boolean = false,
) {
    if (!translationAvailable && !romanizationAvailable) return

    var expanded by remember { mutableStateOf(false) }
    var anchorTop by remember { mutableFloatStateOf(0f) }
    val window = LocalWindowInfo.current.containerSize
    val gap = with(LocalDensity.current) { AnnotationMenuGap.toPx() }
    // Glasmio's above placement normally aligns to the anchor's bottom edge.
    val viewport = if (!menuOpensDownward && anchorTop > gap) {
        Rect(0f, 0f, window.width.toFloat(), anchorTop - gap)
    } else null
    val showPronunciation = romanizationAvailable && romanizationEnabled
    val showTranslation = translationAvailable && translationEnabled
    val active = showPronunciation || showTranslation
    val currentOnMenuOpenChanged by rememberUpdatedState(onMenuOpenChanged)
    DisposableEffect(Unit) {
        onDispose { currentOnMenuOpenChanged(false) }
    }
    GlasmioMenu(
        expanded = expanded,
        onExpandedChange = {
            expanded = it
            if (it) onMenuOpenChanged(true)
        },
        onClosed = { onMenuOpenChanged(false) },
        itemCount = 2,
        morphFromAnchor = false,
        keepAnchorVisible = true,
        alignToAnchorStart = !menuOpensDownward,
        expandFromAnchor = Alignment.CenterHorizontally,
        forceBelowAnchor = menuOpensDownward,
        viewportBounds = viewport,
        modifier = Modifier.onGloballyPositioned { coordinates ->
            if (!menuOpensDownward) anchorTop = coordinates.boundsInWindow().top
        },
        anchor = { openMenu ->
            Box(
                modifier = Modifier
                    .size(LYRIC_TOOL_BUTTON_SIZE)
                    .activeLyricToolLayer(active)
                    .background(Color.White.copy(alpha = if (active) 1f else INACTIVE_TOOL_OPACITY), CircleShape)
                    .semantics { selected = active }
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                        onClick = openMenu,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                SfIcon(
                    systemName = "translate",
                    contentDescription = stringResource(R.string.player_lyrics_annotations),
                    modifier = Modifier.playerIconCutout(active),
                    tint = Color.White,
                    size = ANNOTATION_ICON_SIZE,
                    weight = FontWeight.Black,
                )
            }
        },
    ) { childBackdrop, close ->
        GlasmioMenuItem(
            title = stringResource(
                if (showPronunciation) {
                    R.string.player_hide_pronunciation
                } else {
                    R.string.player_show_pronunciation
                },
            ),
            systemName = "text.bubble",
            enabled = romanizationAvailable,
            backdrop = childBackdrop,
            onClick = {
                onRomanizationChange(!romanizationEnabled)
                close()
            },
        )
        GlasmioMenuItem(
            title = stringResource(
                if (showTranslation) {
                    R.string.player_hide_translation
                } else {
                    R.string.player_show_translation
                },
            ),
            systemName = "character.bubble",
            enabled = translationAvailable,
            backdrop = childBackdrop,
            onClick = {
                onTranslationChange(!translationEnabled)
                close()
            },
        )
    }
}

@Composable
private fun PlayerKaraokeButton(
    level: Float,
    resumeLevel: Float,
    onValueChange: (Float) -> Unit,
    onLevelPreview: (Float) -> Unit,
    onPressedChanged: (Boolean) -> Unit,
    growDownward: Boolean,
) {
    val expanded = level < 1f
    val density = LocalDensity.current
    val sheet = LocalPlayerSheet.current
    var holding by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }
    var stretch by remember { mutableFloatStateOf(0f) }
    // A full drag preview stays expanded until the finger is lifted.
    var dragLevel by remember { mutableStateOf<Float?>(null) }
    val sliderTravel = with(density) { KARAOKE_DRAG_HEIGHT.toPx() }
    val stretchDistance = with(density) { 300.dp.toPx() }
    val tapTimeout = ViewConfiguration.getTapTimeout().toLong()
    LaunchedEffect(holding, tapTimeout) {
        if (holding) {
            delay(tapTimeout)
            if (holding) pressed = true
        }
    }
    val expansion by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.86f, stiffness = 350f),
        label = "karaoke expansion",
    )
    val pressProgress by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 450f),
        label = "karaoke press",
    )
    val animatedStretch by animateFloatAsState(
        targetValue = stretch,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 480f),
        label = "karaoke stretch",
    )
    val stretchProgress = animatedStretch.coerceIn(-1f, 1f)
    val displayedLevel = dragLevel ?: level
    val animatedLevel = animateFloatAsState(
        targetValue = displayedLevel,
        animationSpec = if (pressed) snap() else tween(
            durationMillis = 850,
            delayMillis = if (expanded) 350 else 0,
            easing = CubicBezierEasing(0.75f, 0f, 0.25f, 1f),
        ),
        label = "karaoke level",
    )
    val currentLevel by rememberUpdatedState(level)
    val currentResumeLevel by rememberUpdatedState(resumeLevel)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnLevelPreview by rememberUpdatedState(onLevelPreview)
    val currentOnPressedChanged by rememberUpdatedState(onPressedChanged)
    val label = stringResource(R.string.player_karaoke)
    val fraction = expansion.coerceIn(0f, 1f)
    val press = pressProgress.coerceIn(0f, 1f)
    val capsuleHeight = lerp(LYRIC_TOOL_BUTTON_SIZE, KARAOKE_SLIDER_HEIGHT, fraction)
    val extraHeight = 25.dp * abs(stretchProgress)
    val baseHeight = lerp(capsuleHeight, KARAOKE_DRAG_HEIGHT, press)
    val glyphSlot = lerp(LYRIC_TOOL_BUTTON_SIZE, KARAOKE_DRAG_WIDTH, press)
    val width = glyphSlot - 4.dp * abs(stretchProgress)
    val stretchesAbove = growDownward && stretchProgress > 0f
    val cutout = fraction > 0f
    Box(
        modifier = Modifier
            .width(width)
            .layout { measurable, constraints ->
                val height = constraints.constrainHeight((baseHeight + extraHeight).roundToPx())
                val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
                // An upward stretch keeps the slider bottom and the menu below it in place.
                val occupiedHeight = if (stretchesAbove) constraints.constrainHeight(baseHeight.roundToPx()) else height
                layout(placeable.width, occupiedHeight) {
                    placeable.placeRelative(0, occupiedHeight - height)
                }
            }
            .semantics {
                contentDescription = label
                role = Role.Button
                selected = expanded
                onClick {
                    onValueChange(if (expanded) 1f else resumeLevel)
                    true
                }
                if (expanded) {
                    progressBarRangeInfo = ProgressBarRangeInfo(displayedLevel, KARAOKE_MIN_VALUE..1f)
                    setProgress { requested ->
                        onValueChange(requested.coerceIn(KARAOKE_MIN_VALUE, 1f))
                        true
                    }
                }
            }
            .pointerInput(sheet, sliderTravel, stretchDistance, tapTimeout) {
                awaitEachGesture {
                    val down = awaitFirstDown(pass = PointerEventPass.Main)
                    val dragBase = currentLevel
                    val wasExpanded = dragBase < 1f
                    currentOnPressedChanged(true)
                    holding = wasExpanded
                    var dragging = false
                    var displacement = Offset.Zero
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed) break
                            displacement += change.positionChange()
                            val next = dragBase - displacement.y / sliderTravel
                            val bounded = next.coerceIn(KARAOKE_MIN_VALUE, 1f)
                            if (change.changedToUp()) {
                                if (dragging) {
                                    change.consume()
                                    currentOnValueChange(bounded)
                                } else if (displacement.getDistance() <= viewConfiguration.touchSlop) {
                                    change.consume()
                                    val held = wasExpanded && change.uptimeMillis - down.uptimeMillis >= tapTimeout
                                    if (!held) currentOnValueChange(if (wasExpanded) 1f else currentResumeLevel)
                                }
                                break
                            }
                            if (!dragging) {
                                if (displacement.getDistance() <= viewConfiguration.touchSlop) continue
                                if (!wasExpanded || abs(displacement.y) <= abs(displacement.x)) break
                                dragging = true
                                pressed = true
                                sheet?.lyricsGestureActive = true
                            }
                            change.consume()
                            dragLevel = bounded
                            // 拖动过程中就把强度推给音频线程：松手才生效会明显"跟手"不良。
                            currentOnLevelPreview(bounded)
                            val excess = (next - bounded) * sliderTravel
                            stretch = (excess / stretchDistance).coerceIn(-1f, 1f)
                        }
                    } finally {
                        if (dragging) sheet?.lyricsGestureActive = false
                        currentOnPressedChanged(false)
                        holding = false
                        pressed = false
                        dragLevel = null
                        stretch = 0f
                    }
                }
            }
            .graphicsLayer {
                translationY = if (!growDownward && stretchProgress < 0f) extraHeight.toPx() else 0f
            }
            .activeLyricToolLayer(cutout)
            .drawWithCache {
                val capsule = ContinuousCapsule.createOutline(size, layoutDirection, this)
                val layerOpacity = if (cutout) PLAYER_ACTION_OPACITY else 1f
                val trackOpacity = 0.18f
                val fillOpacity = 0.18f + fraction * (PLAYER_ACTION_OPACITY - 0.18f)
                val trackColor = Color.White.copy(alpha = trackOpacity / layerOpacity)
                val fillColor = Color.White.copy(alpha = fillOpacity / layerOpacity)
                onDrawBehind {
                    val fillTop = size.height * (1f - animatedLevel.value)
                    // Use the same outline so both portions share the curve through the end caps.
                    if (fraction == 0f || fillTop == 0f) {
                        drawOutline(capsule, fillColor)
                    } else {
                        clipRect(bottom = fillTop) {
                            drawOutline(capsule, trackColor)
                        }
                        clipRect(top = fillTop) {
                            drawOutline(capsule, fillColor)
                        }
                    }
                }
            },
        contentAlignment = Alignment.BottomCenter,
    ) {
        KaraokeGlyph(
            active = expanded,
            modifier = Modifier.size(glyphSlot).playerIconCutout(cutout),
        )
    }
}

@Composable
private fun KaraokeGlyph(active: Boolean, modifier: Modifier = Modifier) {
    val transition = if (active) rememberInfiniteTransition(label = "Karaoke sparkles") else null
    Box(modifier) {
        Image(
            painter = painterResource(R.drawable.player_sing_microphone),
            contentDescription = null,
            modifier = Modifier.matchParentSize(),
        )
        KaraokeSparkle(R.drawable.player_sing_sparkle_top, transition, 0, Modifier.matchParentSize())
        KaraokeSparkle(R.drawable.player_sing_sparkle_right, transition, 1, Modifier.matchParentSize())
        KaraokeSparkle(R.drawable.player_sing_sparkle_bottom, transition, 2, Modifier.matchParentSize())
    }
}

@Composable
private fun KaraokeSparkle(
    drawableId: Int,
    transition: InfiniteTransition?,
    index: Int,
    modifier: Modifier = Modifier,
) {
    val opacity = transition?.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(520, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
            initialStartOffset = StartOffset(index * 170),
        ),
        label = "Sparkle ${index + 1}",
    )
    Image(
        painter = painterResource(drawableId),
        contentDescription = null,
        modifier = modifier.graphicsLayer { alpha = opacity?.value ?: 1f },
    )
}

@Composable
internal fun PlayerLyricTools(
    playerConnection: PlayerConnection,
    karaokeLevel: Float,
    karaokeResumeLevel: Float,
    onKaraokeLevelChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
    onInteractionChanged: (Boolean) -> Unit = {},
    onKaraokeLevelPreview: (Float) -> Unit = {},
) {
    val lyricState by playerConnection.service.lyricManager.state.collectAsStateWithLifecycle()
    val song = lyricState.song
    val translationAvailable = remember(song) { song.hasTranslation() }
    val pronunciationAvailable = remember(song) { song.hasPronunciation() }
    val translation = rememberPreference(LyricTranslationEnabledKey, true)
    val romanization = rememberPreference(LyricRomanizationEnabledKey, true)
    var karaokePressed by remember { mutableStateOf(false) }
    var menuOpen by remember { mutableStateOf(false) }
    val currentOnInteractionChanged by rememberUpdatedState(onInteractionChanged)
    SideEffect { currentOnInteractionChanged(menuOpen || karaokePressed) }
    DisposableEffect(Unit) {
        onDispose { currentOnInteractionChanged(false) }
    }

    val annotationButton: @Composable () -> Unit = {
        PlayerLyricAnnotationButton(
            translationEnabled = translation.value,
            romanizationEnabled = romanization.value,
            translationAvailable = translationAvailable,
            romanizationAvailable = pronunciationAvailable,
            onTranslationChange = { translation.value = it },
            onRomanizationChange = { romanization.value = it },
            onMenuOpenChanged = { menuOpen = it },
            menuOpensDownward = vertical,
        )
    }
    val karaokeButton: @Composable () -> Unit = {
        PlayerKaraokeButton(
            level = karaokeLevel,
            resumeLevel = karaokeResumeLevel,
            onValueChange = onKaraokeLevelChange,
            onLevelPreview = onKaraokeLevelPreview,
            onPressedChanged = { karaokePressed = it },
            growDownward = vertical,
        )
    }
    if (vertical) {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            karaokeButton()
            annotationButton()
        }
    } else {
        Box(modifier) {
            Box(Modifier.align(Alignment.BottomStart)) {
                annotationButton()
            }
            Box(
                modifier = Modifier.align(Alignment.BottomEnd).width(KARAOKE_DRAG_WIDTH),
                contentAlignment = Alignment.BottomCenter,
            ) {
                karaokeButton()
            }
        }
    }
}
