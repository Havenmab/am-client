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
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ljyh.mei.constants.LyricRomanizationEnabledKey
import com.ljyh.mei.constants.LyricTranslationEnabledKey
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.utils.rememberPreference
import androidx.compose.ui.unit.dp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.R
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioMenu
import io.github.neoruaa.glasmio.ui.GlasmioMenuItem
import io.github.zennmn.lyrickt.LyricSong

/** 歌词里是否有可用翻译：任一行（含背景声部）带翻译文本即算。 */
internal fun LyricSong?.hasTranslation(): Boolean =
    this?.lines?.any { line -> line.main.translation.isNotBlank() || line.background.translation.isNotBlank() } == true

/** 歌词里是否有可用发音（罗马音）：判断方式同翻译。 */
internal fun LyricSong?.hasPronunciation(): Boolean =
    this?.lines?.any { line -> line.main.pronunciation.isNotBlank() || line.background.pronunciation.isNotBlank() } == true

private val ToolButtonSize = 36.dp
private val ToolIconSize = 19.dp
private val KaraokeSliderWidth = 34.dp
private val KaraokeSliderHeight = 168.dp

/** 唱歌滑块允许的最低值：按钮不能真的调到 0，最少留 5%。 */
internal const val KaraokeMinValue = 0.05f

/**
 * 显示翻译/发音的圆形按钮。两项都不可用时调用方不放置它；一项不可用时该项在菜单里变灰。
 * 有任意一项正在显示时按钮底色由近乎透明变为填充，图标随之反相（与播放器其他圆形按钮一致）。
 */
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
    val active = (translationEnabled && translationAvailable) || (romanizationEnabled && romanizationAvailable)
    GlasmioMenu(
        expanded = expanded,
        onExpandedChange = { expanded = it },
        itemCount = 2,
        // 这颗按钮是新加的，用锚定弹窗即可：全屏形变弹窗会把整屏触摸一起接管。
        fullScreen = false,
        morphFromAnchor = false,
        centerHorizontally = true,
        forceBelowAnchor = menuOpensDownward,
        viewportBounds = viewportBounds,
        anchor = { openMenu ->
            Box(
                modifier = modifier
                    .size(ToolButtonSize)
                    .clip(CircleShape)
                    .background(if (active) Color.White else Color.White.copy(alpha = 0.12f))
                    .clickable(
                        interactionSource = null,
                        indication = null,
                        role = androidx.compose.ui.semantics.Role.Button,
                        onClick = openMenu,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                SfIcon(
                    systemName = "character.bubble",
                    contentDescription = stringResource(R.string.player_lyrics_annotations),
                    tint = if (active) Color.Black else Color.White,
                    size = ToolIconSize,
                )
            }
        },
    ) { childBackdrop, close ->
        GlasmioMenuItem(
            title = stringResource(R.string.player_show_pronunciation),
            onClick = {
                onRomanizationChange(!romanizationEnabled)
                close()
            },
            systemName = "character.bubble",
            enabled = romanizationAvailable,
            backdrop = childBackdrop,
        )
        GlasmioMenuItem(
            title = stringResource(R.string.player_show_translation),
            onClick = {
                onTranslationChange(!translationEnabled)
                close()
            },
            systemName = "character.bubble.fill",
            enabled = translationAvailable,
            backdrop = childBackdrop,
        )
    }
}

/**
 * 唱歌按钮：点击后整颗按钮变成一根两端都是圆头的滑块。按住时略放大，拖出两端会有拉伸变形，松手复原；
 * 数值最低 5%。本版只做界面，唱歌功能后续接入。
 */
@Composable
internal fun PlayerKaraokeButton(
    value: Float,
    onValueChange: (Float) -> Unit,
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    growDownward: Boolean = false,
    viewportBounds: Rect? = null,
) {
    val density = LocalDensity.current
    var heightPx by remember { mutableFloatStateOf(0f) }
    var pressed by remember { mutableStateOf(false) }
    var stretch by remember { mutableFloatStateOf(0f) }
    val collapsedPx = with(density) { ToolButtonSize.toPx() }
    val expandedPx = with(density) { KaraokeSliderHeight.toPx() }
    val targetPx = if (expanded) expandedPx else collapsedPx
    val heightFraction by animateFloatAsState(
        if (expanded) 1f else 0f,
        spring(dampingRatio = 0.78f, stiffness = 320f),
        label = "karaoke expand",
    )
    val pressScale by animateFloatAsState(
        if (pressed) 1.06f else 1f,
        spring(dampingRatio = 0.6f, stiffness = 420f),
        label = "karaoke press",
    )
    val sparkleAlpha = rememberKaraokeSparkles(expanded)
    val level = value.coerceIn(KaraokeMinValue, 1f)
    val currentLevel by rememberUpdatedState(level)
    Box(
        modifier = modifier
            .width(KaraokeSliderWidth)
            .height(with(density) {
                (collapsedPx + (targetPx - collapsedPx) * heightFraction + stretch).coerceAtLeast(collapsedPx).toDp()
            })
            .onSizeChanged { heightPx = it.height.toFloat() }
            .graphicsLayer {
                scaleX = pressScale
                scaleY = pressScale
            }
            .clip(ContinuousRoundedRectangle(KaraokeSliderWidth / 2))
            .background(if (expanded) Color.White.copy(alpha = 0.16f) else Color.White.copy(alpha = 0.12f))
            .pointerInput(expanded, growDownward, heightPx) {
                if (!expanded) {
                    detectTapGestures(onPress = { pressed = true; try { awaitRelease() } finally { pressed = false } }, onTap = { onExpandedChange(true) })
                } else {
                    var dragBase = 0f
                    var dragAccumulated = 0f
                    detectVerticalDragGestures(
                        onDragStart = {
                            pressed = true
                            dragBase = currentLevel
                            dragAccumulated = 0f
                        },
                        onDragCancel = { pressed = false; stretch = 0f },
                        onDragEnd = { pressed = false; stretch = 0f },
                        onVerticalDrag = { change, dragAmount ->
                            change.consume()
                            val span = if (heightPx > 0f) heightPx else expandedPx
                            // 上滑增大（竖屏从按钮往上长），下滑减小；越界时按超出比例做纵向拉伸。
                            val delta = if (growDownward) -dragAmount / span else dragAmount / span
                            dragAccumulated += delta
                            val next = dragBase - dragAccumulated
                            onValueChange(next.coerceIn(KaraokeMinValue, 1f))
                            val outside = when {
                                next > 1f -> next - 1f
                                next < KaraokeMinValue -> next - KaraokeMinValue
                                else -> 0f
                            }
                            stretch = outside * span * 0.35f
                        },
                    )
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (expanded) {
            // 数值条：从底部长到当前唱歌强度。
            Box(
                modifier = Modifier
                    .align(if (growDownward) Alignment.TopCenter else Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(with(density) { (heightPx * level).toDp() })
                    .background(Color.White.copy(alpha = 0.85f)),
            )
        }
        KaraokeGlyph(expanded = expanded, sparkleAlpha = sparkleAlpha)
    }
}

/** 三颗菱形星星的错峰闪烁：展开（激活）时依次渐隐渐显，未激活时保持常亮。 */
@Composable
private fun rememberKaraokeSparkles(active: Boolean): List<Float> {
    val transition = rememberInfiniteTransition(label = "karaoke sparkles")
    val first by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 520, delayMillis = 0, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "sparkle 1",
    )
    val second by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 520, delayMillis = 170, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "sparkle 2",
    )
    val third by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.2f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 520, delayMillis = 340, easing = LinearEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "sparkle 3",
    )
    return if (active) listOf(first, second, third) else listOf(1f, 1f, 1f)
}

/** 麦克风 + 三颗菱形星星：激活时星星错峰闪烁。 */
@Composable
private fun KaraokeGlyph(expanded: Boolean, sparkleAlpha: List<Float>) {
    Box(modifier = Modifier.size(ToolIconSize), contentAlignment = Alignment.Center) {
        SfIcon(
            systemName = "music.mic",
            contentDescription = stringResource(R.string.player_karaoke),
            tint = if (expanded) Color.Black.copy(alpha = 0.8f) else Color.White,
            size = 18.dp,
        )
        Row(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(top = 1.dp),
            horizontalArrangement = Arrangement.spacedBy(1.dp),
        ) {
            sparkleAlpha.forEach { alpha ->
                Box(
                    modifier = Modifier
                        .size(3.dp)
                        .graphicsLayer { this.alpha = alpha }
                        .background(if (expanded) Color.Black.copy(alpha = 0.7f) else Color.White, CircleShape),
                )
            }
        }
    }
}

/**
 * 播放器上的两枚歌词工具按钮：翻译/发音在左、唱歌在右（竖屏），或竖排时唱歌在上（平板右上角）。
 * 翻译/发音真正改写歌词偏好；唱歌目前只有界面，数值保存在本地状态里。
 */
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
    val song = lyricState.song
    val translationAvailable = song.hasTranslation()
    val pronunciationAvailable = song.hasPronunciation()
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
            viewportBounds = viewportBounds,
        )
    }
    if (stackVertically) {
        Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            karaokeButton()
            annotationButton()
        }
    } else {
        Row(
            modifier = modifier,
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Bottom,
        ) {
            annotationButton()
            karaokeButton()
        }
    }
}
