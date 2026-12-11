package com.ljyh.mei.ui.component.player.component

import androidx.compose.animation.core.InfiniteTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ljyh.mei.R
import com.ljyh.mei.constants.LyricRomanizationEnabledKey
import com.ljyh.mei.constants.LyricTranslationEnabledKey
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.ui.component.sheet.LocalPlayerSheet
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import io.github.neoruaa.glasmio.ui.GlasmioMenuItem
import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.LyricVoice
import kotlin.math.abs

private val ToolButtonSize = 36.dp
private val ToolIconSize = 19.dp
private val KaraokeSliderHeight = 152.dp
private val AnnotationMenuGap = 8.dp

private const val KARAOKE_MIN_VALUE = 0.05f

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
                    .size(ToolButtonSize)
                    .background(if (active) Color.White else Color.White.copy(alpha = 0.12f), CircleShape)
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
                    tint = if (active) Color.Black else Color.White,
                    size = ToolIconSize,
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
    value: Float,
    onValueChange: (Float) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    onPressedChanged: (Boolean) -> Unit,
    growDownward: Boolean,
) {
    val density = LocalDensity.current
    val sheet = LocalPlayerSheet.current
    var pressed by remember { mutableStateOf(false) }
    var stretch by remember { mutableFloatStateOf(0f) }
    val sliderTravel = with(density) { (KaraokeSliderHeight - ToolButtonSize).toPx() }
    val stretchLimit = with(density) { 24.dp.toPx() }
    val expansion by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 320f),
        label = "karaoke expansion",
    )
    val pressScale by animateFloatAsState(
        targetValue = if (pressed) 1.06f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 420f),
        label = "karaoke press",
    )
    val animatedStretch by animateFloatAsState(
        targetValue = stretch,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = 480f),
        label = "karaoke stretch",
    )
    val level = value.coerceIn(KARAOKE_MIN_VALUE, 1f)
    val currentLevel by rememberUpdatedState(level)
    val currentExpanded by rememberUpdatedState(expanded)
    val currentOnExpandedChange by rememberUpdatedState(onExpandedChange)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val currentOnPressedChanged by rememberUpdatedState(onPressedChanged)
    val label = stringResource(R.string.player_karaoke)
    val fraction = expansion.coerceIn(0f, 1f)
    val capsuleHeight = ToolButtonSize + (KaraokeSliderHeight - ToolButtonSize) * fraction
    val height = capsuleHeight + with(density) { abs(animatedStretch).toDp() }
    val container = if (growDownward) {
        Modifier.width(ToolButtonSize)
    } else {
        Modifier.size(ToolButtonSize)
            .wrapContentSize(Alignment.BottomCenter, unbounded = true)
    }
    Box(
        modifier = container,
        contentAlignment = if (growDownward) Alignment.TopCenter else Alignment.BottomCenter,
    ) {
        Box(
            modifier = Modifier
                .width(ToolButtonSize)
                .height(height)
                .semantics {
                    contentDescription = label
                    role = Role.Button
                    onClick {
                        onExpandedChange(!expanded)
                        true
                    }
                    if (expanded) {
                        progressBarRangeInfo = ProgressBarRangeInfo(level, KARAOKE_MIN_VALUE..1f)
                        setProgress { requested ->
                            onValueChange(requested.coerceIn(KARAOKE_MIN_VALUE, 1f))
                            true
                        }
                    }
                }
                .pointerInput(sheet, sliderTravel, stretchLimit) {
                    awaitEachGesture {
                        val down = awaitFirstDown(pass = PointerEventPass.Main)
                        sheet?.lyricsGestureActive = true
                        currentOnPressedChanged(true)
                        pressed = true
                        var moved = false
                        var verticalDrag = false
                        val dragBase = currentLevel
                        var displacement = Offset.Zero
                        try {
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                if (change.isConsumed) break
                                displacement += change.positionChange()
                                if (!moved && displacement.getDistance() > viewConfiguration.touchSlop) {
                                    moved = true
                                    verticalDrag = abs(displacement.y) > abs(displacement.x)
                                    if (verticalDrag) currentOnExpandedChange(true)
                                }
                                if (!change.pressed) {
                                    if (!moved) {
                                        change.consume()
                                        currentOnExpandedChange(!currentExpanded)
                                    }
                                    break
                                }
                                if (verticalDrag) {
                                    change.consume()
                                    val next = dragBase - displacement.y / sliderTravel
                                    val bounded = next.coerceIn(KARAOKE_MIN_VALUE, 1f)
                                    currentOnValueChange(bounded)
                                    val excess = (next - bounded) * sliderTravel
                                    stretch = stretchLimit * excess / (abs(excess) + stretchLimit)
                                }
                            }
                        } finally {
                            sheet?.lyricsGestureActive = false
                            currentOnPressedChanged(false)
                            pressed = false
                            stretch = 0f
                        }
                    }
                }
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                    transformOrigin = TransformOrigin(0.5f, if (growDownward) 0f else 1f)
                    translationY = if (growDownward) {
                        -animatedStretch.coerceAtLeast(0f)
                    } else {
                        -animatedStretch.coerceAtMost(0f)
                    }
                }
                .clip(CircleShape)
                .background(Color.White.copy(alpha = 0.12f + 0.16f * fraction)),
            contentAlignment = Alignment.BottomCenter,
        ) {
            if (fraction > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(height * level)
                        .background(Color.White.copy(alpha = 0.85f * fraction)),
                )
            }
            Box(Modifier.size(ToolButtonSize), contentAlignment = Alignment.Center) {
                KaraokeGlyph(
                    active = expanded,
                    tint = if (fraction > 0.5f && height * level >= ToolButtonSize / 2) {
                        Color.Black.copy(alpha = 0.8f)
                    } else {
                        Color.White
                    },
                )
            }
        }
    }
}

@Composable
private fun KaraokeGlyph(active: Boolean, tint: Color) {
    val transition = if (active) rememberInfiniteTransition(label = "Karaoke sparkles") else null
    Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) {
        SfIcon(
            systemName = "music.mic",
            contentDescription = null,
            tint = tint,
            size = ToolIconSize,
        )
        KaraokeSparkle(transition, 0, tint, Modifier.align(Alignment.TopStart).offset(y = 2.dp))
        KaraokeSparkle(transition, 1, tint, Modifier.align(Alignment.BottomEnd).offset(y = (-4).dp))
        KaraokeSparkle(transition, 2, tint, Modifier.align(Alignment.BottomCenter).offset(x = 1.dp))
    }
}

@Composable
private fun KaraokeSparkle(
    transition: InfiniteTransition?,
    index: Int,
    tint: Color,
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
    SfIcon(
        systemName = "sparkle",
        contentDescription = null,
        tint = tint,
        size = if (index == 1) 7.dp else 5.dp,
        modifier = modifier.graphicsLayer { alpha = opacity?.value ?: 1f },
    )
}

@Composable
internal fun PlayerLyricTools(
    playerConnection: PlayerConnection,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
    onInteractionChanged: (Boolean) -> Unit = {},
) {
    val lyricState by playerConnection.service.lyricManager.state.collectAsStateWithLifecycle()
    val song = lyricState.song
    val translationAvailable = remember(song) { song.hasTranslation() }
    val pronunciationAvailable = remember(song) { song.hasPronunciation() }
    val translation = rememberPreference(LyricTranslationEnabledKey, true)
    val romanization = rememberPreference(LyricRomanizationEnabledKey, true)
    var karaokeExpanded by remember { mutableStateOf(false) }
    var karaokeValue by remember { mutableFloatStateOf(1f) }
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
            value = karaokeValue,
            onValueChange = { karaokeValue = it },
            expanded = karaokeExpanded,
            onExpandedChange = { karaokeExpanded = it },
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
            Box(Modifier.align(Alignment.BottomEnd)) {
                karaokeButton()
            }
        }
    }
}
