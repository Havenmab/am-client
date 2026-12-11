package com.ljyh.mei.ui.component.player.component

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ljyh.mei.R
import com.ljyh.mei.constants.LyricRomanizationEnabledKey
import com.ljyh.mei.constants.LyricTranslationEnabledKey
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import io.github.neoruaa.glasmio.ui.GlasmioMenuItem
import io.github.zennmn.lyrickt.LyricSong

internal val LyricToolButtonSize = 36.dp

private val ToolIconSize = 19.dp
private val KaraokeSliderWidth = 30.dp
private val KaraokeSliderHeight = 190.dp

internal const val KaraokeMinValue = 0.05f

internal fun LyricSong?.hasTranslation(): Boolean =
    this?.lines?.any { line ->
        line.main.translation.isNotBlank() || line.background.translation.isNotBlank()
    } == true

internal fun LyricSong?.hasPronunciation(): Boolean =
    this?.lines?.any { line ->
        listOf(line.main, line.background).any { voice ->
            voice.pronunciation.isNotBlank() || voice.tokens.any { it.pronunciation.isNotBlank() }
        }
    } == true

@Composable
internal fun PlayerLyricAnnotationButton(
    translationEnabled: Boolean,
    romanizationEnabled: Boolean,
    translationAvailable: Boolean,
    romanizationAvailable: Boolean,
    onTranslationChange: (Boolean) -> Unit,
    onRomanizationChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    menuOpensDownward: Boolean = false,
    viewportBounds: Rect? = null,
) {
    if (!translationAvailable && !romanizationAvailable) return

    var expanded by remember { mutableStateOf(false) }
    val active = (translationEnabled && translationAvailable) ||
        (romanizationEnabled && romanizationAvailable)
    GlasmioMenu(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        itemCount = 2,
        fullScreen = false,
        morphFromAnchor = false,
        centerHorizontally = true,
        forceBelowAnchor = menuOpensDownward,
        viewportBounds = viewportBounds,
        anchor = { openMenu ->
            Box(
                modifier = modifier
                    .size(LyricToolButtonSize)
                    .clip(CircleShape)
                    .background(if (active) Color.White else Color.White.copy(alpha = 0.12f))
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        role = Role.Button,
                        onClick = openMenu,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                SfIcon(
                    systemName = if (active) "character.bubble.fill" else "character.bubble",
                    contentDescription = stringResource(R.string.player_lyrics_annotations),
                    tint = if (active) Color.Black else Color.White,
                    size = ToolIconSize,
                )
            }
        },
    ) { childBackdrop, close ->
        GlasmioMenuItem(
            title = stringResource(
                if (romanizationEnabled) {
                    R.string.player_hide_pronunciation
                } else {
                    R.string.player_show_pronunciation
                },
            ),
            systemName = "character.bubble",
            enabled = romanizationAvailable,
            backdrop = childBackdrop,
            onClick = {
                onRomanizationChange(!romanizationEnabled)
                close()
            },
        )
        GlasmioMenuItem(
            title = stringResource(
                if (translationEnabled) {
                    R.string.player_hide_translation
                } else {
                    R.string.player_show_translation
                },
            ),
            systemName = "character.bubble.fill",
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
internal fun PlayerKaraokeButton(
    value: Float,
    onValueChange: (Float) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    growDownward: Boolean = false,
) {
    val density = LocalDensity.current
    var heightPx by remember { mutableFloatStateOf(0f) }
    var pressed by remember { mutableStateOf(false) }
    var stretch by remember { mutableFloatStateOf(0f) }
    var stretchAtLowValue by remember { mutableStateOf(false) }
    val collapsedPx = with(density) { LyricToolButtonSize.toPx() }
    val expandedPx = with(density) { KaraokeSliderHeight.toPx() }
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
    val level = value.coerceIn(KaraokeMinValue, 1f)
    val currentLevel by rememberUpdatedState(level)
    val currentHeightPx by rememberUpdatedState(heightPx)
    val currentExpanded by rememberUpdatedState(expanded)
    val currentOnExpandedChange by rememberUpdatedState(onExpandedChange)
    val currentOnValueChange by rememberUpdatedState(onValueChange)
    val capsuleHeight = collapsedPx + (expandedPx - collapsedPx) * expansion + animatedStretch
    val lowEndOffset = if (stretchAtLowValue) {
        if (growDownward) -animatedStretch else animatedStretch
    } else {
        0f
    }
    val container = if (growDownward) {
        modifier.width(KaraokeSliderWidth)
    } else {
        modifier.size(LyricToolButtonSize)
            .wrapContentSize(Alignment.BottomCenter, unbounded = true)
    }
    Box(
        modifier = container,
        contentAlignment = if (growDownward) Alignment.TopCenter else Alignment.BottomCenter,
    ) {
        Box(
            modifier = Modifier
                .width(KaraokeSliderWidth)
                .height(with(density) { capsuleHeight.coerceAtLeast(collapsedPx).toDp() })
                .onSizeChanged { heightPx = it.height.toFloat() }
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                    translationY = lowEndOffset
                }
                .clip(CircleShape)
                .background(if (expanded) Color.White.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.12f))
                .pointerInput(growDownward) {
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                        pressed = true
                        var moved = false
                        var verticalDrag = false
                        var dragBase = currentLevel
                        var dragAccumulated = 0f
                        var lastY = down.position.y
                        try {
                            while (true) {
                                val event = awaitPointerEvent(PointerEventPass.Initial)
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val deltaY = change.position.y - lastY
                                if (!change.pressed) {
                                    if (!moved) currentOnExpandedChange(!currentExpanded)
                                    break
                                }
                                if (!moved) {
                                    val displacement = change.position - down.position
                                    if (displacement.getDistance() > viewConfiguration.touchSlop) {
                                        moved = true
                                        verticalDrag = kotlin.math.abs(displacement.y) > kotlin.math.abs(displacement.x)
                                        if (verticalDrag) {
                                            currentOnExpandedChange(true)
                                            dragBase = currentLevel
                                            dragAccumulated = 0f
                                        }
                                    }
                                }
                                if (verticalDrag) {
                                    change.consume()
                                    val span = if (currentHeightPx > 0f) currentHeightPx else expandedPx
                                    val delta = if (growDownward) -deltaY / span else deltaY / span
                                    dragAccumulated += delta
                                    val next = dragBase - dragAccumulated
                                    currentOnValueChange(next.coerceIn(KaraokeMinValue, 1f))
                                    val beyondHigh = (next - 1f).coerceAtLeast(0f)
                                    val beyondLow = (KaraokeMinValue - next).coerceAtLeast(0f)
                                    stretchAtLowValue = beyondLow > 0f
                                    stretch = maxOf(beyondHigh, beyondLow) * span * 0.35f
                                }
                                lastY = change.position.y
                            }
                        } finally {
                            pressed = false
                            stretch = 0f
                            stretchAtLowValue = false
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            if (expanded) {
                Box(
                    modifier = Modifier
                        .align(if (growDownward) Alignment.TopCenter else Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(with(density) { (heightPx * level).toDp() })
                        .background(Color.White.copy(alpha = 0.85f)),
                )
            }
            KaraokeGlyph(expanded = expanded)
        }
    }
}

@Composable
private fun KaraokeGlyph(expanded: Boolean) {
    val sparkleAlpha = rememberKaraokeSparkles(expanded)
    val tint = if (expanded) Color.Black.copy(alpha = 0.8f) else Color.White
    Box(modifier = Modifier.size(ToolIconSize), contentAlignment = Alignment.Center) {
        SfIcon(
            systemName = "music.mic",
            contentDescription = stringResource(R.string.player_karaoke),
            tint = tint,
            size = if (expanded) 16.dp else ToolIconSize,
        )
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 1.dp),
            horizontalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            sparkleAlpha.forEach { alpha ->
                SfIcon(
                    systemName = "sparkle",
                    contentDescription = null,
                    tint = tint.copy(alpha = tint.alpha * alpha),
                    size = 6.dp,
                )
            }
        }
    }
}

@Composable
private fun rememberKaraokeSparkles(active: Boolean): List<Float> {
    if (!active) return listOf(1f, 1f, 1f)
    val transition = rememberInfiniteTransition(label = "karaoke sparkles")
    val first by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(520, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "sparkle one",
    )
    val second by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(520, delayMillis = 170, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "sparkle two",
    )
    val third by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(520, delayMillis = 340, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "sparkle three",
    )
    return listOf(first, second, third)
}

@Composable
internal fun PlayerLyricTools(
    playerConnection: PlayerConnection,
    modifier: Modifier = Modifier,
    stackVertically: Boolean = false,
    menuOpensDownward: Boolean = false,
    growDownward: Boolean = false,
    viewportBounds: Rect? = null,
) {
    val lyricState by playerConnection.service.lyricManager.state.collectAsStateWithLifecycle()
    val translationAvailable = lyricState.song.hasTranslation()
    val pronunciationAvailable = lyricState.song.hasPronunciation()
    val translation = rememberPreference(LyricTranslationEnabledKey, true)
    val romanization = rememberPreference(LyricRomanizationEnabledKey, true)
    var karaokeExpanded by remember { mutableStateOf(false) }
    var karaokeValue by remember { mutableFloatStateOf(0.6f) }

    val annotationButton: @Composable () -> Unit = {
        PlayerLyricAnnotationButton(
            translationEnabled = translation.value,
            romanizationEnabled = romanization.value,
            translationAvailable = translationAvailable,
            romanizationAvailable = pronunciationAvailable,
            onTranslationChange = { translation.value = it },
            onRomanizationChange = { romanization.value = it },
            menuOpensDownward = menuOpensDownward,
            viewportBounds = viewportBounds,
        )
    }
    val karaokeButton: @Composable () -> Unit = {
        PlayerKaraokeButton(
            value = karaokeValue,
            onValueChange = { karaokeValue = it },
            expanded = karaokeExpanded,
            onExpandedChange = { karaokeExpanded = it },
            growDownward = growDownward,
        )
    }
    if (stackVertically) {
        Column(
            modifier = modifier,
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            karaokeButton()
            annotationButton()
        }
    } else {
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            if (translationAvailable || pronunciationAvailable) {
                annotationButton()
            } else {
                Box(Modifier.weight(1f))
            }
            karaokeButton()
        }
    }
}
