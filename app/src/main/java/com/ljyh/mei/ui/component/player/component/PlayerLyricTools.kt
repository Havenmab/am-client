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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.R
import com.ljyh.mei.constants.LyricRomanizationEnabledKey
import com.ljyh.mei.constants.LyricTranslationEnabledKey
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.zennmn.lyrickt.LyricSong

/** 歌词里是否有可用翻译：任一行（含背景声部）带翻译文本即算。 */
internal fun LyricSong?.hasTranslation(): Boolean =
    this?.lines?.any { line -> line.main.translation.isNotBlank() || line.background.translation.isNotBlank() } == true

/** 歌词里是否有可用发音（罗马音）：判断方式同翻译。 */
internal fun LyricSong?.hasPronunciation(): Boolean =
    this?.lines?.any { line -> line.main.pronunciation.isNotBlank() || line.background.pronunciation.isNotBlank() } == true

internal val LyricToolButtonSize = 36.dp
private val ToolIconSize = 19.dp
private val KaraokeWidth = 30.dp
private val KaraokeHeight = 190.dp
private val MenuGap = 8.dp

/** 唱歌滑块允许的最低值：不能真的调到 0，最少留 5%。 */
internal const val KaraokeMinValue = 0.05f

/**
 * 显示翻译/发音的圆形按钮。两项都不可用时调用方不放置它；一项不可用时该项在菜单里变灰。
 * 有任意一项开启时按钮底色由近乎透明变为填充、图标反相。
 *
 * 菜单由这里自己定位：库的锚定弹窗只能把面板贴在锚点上下边缘，要么盖住按钮，要么跑到屏幕另一头；
 * 它的全屏形变弹窗又会接管整屏触摸。这里用一个盖在按钮正上方的小 Popup，位置与按钮一一对应。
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
    Box(modifier = modifier.size(LyricToolButtonSize)) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .clip(CircleShape)
                .background(if (active) Color.White else Color.White.copy(alpha = 0.12f))
                .clickable(
                    interactionSource = null,
                    indication = null,
                    role = androidx.compose.ui.semantics.Role.Button,
                    onClick = { expanded = !expanded },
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
        if (expanded) {
            LyricAnnotationMenuPopup(
                opensDownward = menuOpensDownward,
                viewportBounds = viewportBounds,
                onDismiss = { expanded = false },
                entries = listOf(
                    LyricAnnotationMenuEntry(
                        label = stringResource(
                            if (romanizationEnabled) R.string.player_hide_pronunciation else R.string.player_show_pronunciation,
                        ),
                        systemName = "character.bubble",
                        enabled = romanizationAvailable,
                        onClick = { onRomanizationChange(!romanizationEnabled) },
                    ),
                    LyricAnnotationMenuEntry(
                        label = stringResource(
                            if (translationEnabled) R.string.player_hide_translation else R.string.player_show_translation,
                        ),
                        systemName = "character.bubble.fill",
                        enabled = translationAvailable,
                        onClick = { onTranslationChange(!translationEnabled) },
                    ),
                ),
            )
        }
    }
}

private class LyricAnnotationMenuEntry(
    val label: String,
    val systemName: String,
    val enabled: Boolean,
    val onClick: () -> Unit,
)

/** 在按钮正上方（或平板的正下方）展开的小面板，不覆盖按钮本身。 */
@Composable
private fun LyricAnnotationMenuPopup(
    opensDownward: Boolean,
    viewportBounds: Rect?,
    onDismiss: () -> Unit,
    entries: List<LyricAnnotationMenuEntry>,
) {
    val density = LocalDensity.current
    val gapPx = with(density) { MenuGap.toPx() }
    val provider = remember(opensDownward, gapPx, viewportBounds) {
        object : androidx.compose.ui.window.PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: androidx.compose.ui.unit.IntRect,
                windowSize: androidx.compose.ui.unit.IntSize,
                layoutDirection: androidx.compose.ui.unit.LayoutDirection,
                popupContentSize: androidx.compose.ui.unit.IntSize,
            ): androidx.compose.ui.unit.IntOffset {
                val left = anchorBounds.left
                    .coerceIn(0, (windowSize.width - popupContentSize.width).coerceAtLeast(0))
                val top = if (opensDownward) {
                    anchorBounds.bottom + gapPx.toInt()
                } else {
                    anchorBounds.top - popupContentSize.height - gapPx.toInt()
                }.coerceIn(0, (windowSize.height - popupContentSize.height).coerceAtLeast(0))
                return androidx.compose.ui.unit.IntOffset(left, top)
            }
        }
    }
    androidx.compose.ui.window.Popup(
        popupPositionProvider = provider,
        onDismissRequest = onDismiss,
        properties = androidx.compose.ui.window.PopupProperties(
            focusable = true,
            dismissOnBackPress = true,
            dismissOnClickOutside = true,
            clippingEnabled = false,
        ),
    ) {
        Column(
            modifier = Modifier
                .clip(ContinuousRoundedRectangle(20.dp))
                .background(Color(0xF21C1C1F))
                .padding(vertical = 6.dp, horizontal = 4.dp),
        ) {
            entries.forEach { entry ->
                Row(
                    modifier = Modifier
                        .then(
                            if (entry.enabled) {
                                Modifier.clickable(
                                    interactionSource = null,
                                    indication = null,
                                    role = androidx.compose.ui.semantics.Role.Button,
                                ) {
                                    entry.onClick()
                                    onDismiss()
                                }
                            } else {
                                Modifier
                            },
                        )
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    SfIcon(
                        systemName = entry.systemName,
                        contentDescription = null,
                        tint = Color.White.copy(alpha = if (entry.enabled) 0.95f else 0.35f),
                        size = 18.dp,
                    )
                    Text(
                        text = entry.label,
                        color = Color.White.copy(alpha = if (entry.enabled) 0.95f else 0.35f),
                        fontSize = 16.sp,
                    )
                }
            }
        }
    }
}

/**
 * 唱歌按钮：点击后整颗按钮变成一根两端都是圆头的细长滑块，从按钮位置向上长出来，不影响同一行里其他按钮的
 * 位置。按住略放大，拖出两端会拉伸，松手复原；数值最低 5%。本版只做界面。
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
    val collapsedPx = with(density) { LyricToolButtonSize.toPx() }
    val expandedPx = with(density) { KaraokeHeight.toPx() }
    val expand by animateFloatAsState(
        if (expanded) 1f else 0f,
        spring(dampingRatio = 0.8f, stiffness = 340f),
        label = "karaoke expand",
    )
    val pressScale by animateFloatAsState(
        if (pressed) 1.06f else 1f,
        spring(dampingRatio = 0.6f, stiffness = 420f),
        label = "karaoke press",
    )
    val sparkles = rememberKaraokeSparkles(expanded)
    val level = value.coerceIn(KaraokeMinValue, 1f)
    val currentLevel by rememberUpdatedState(level)
    val capsuleHeightPx = collapsedPx + (expandedPx - collapsedPx) * expand + stretch
    // 固定 36 dp 的占位：滑块按不受约束的尺寸绘制，长大时不会把同一行的其他控件顶走。
    val container = if (growDownward) {
        modifier.width(KaraokeWidth)
    } else {
        modifier.size(LyricToolButtonSize).wrapContentSize(Alignment.BottomCenter, unbounded = true)
    }
    Box(
        modifier = container,
        contentAlignment = if (growDownward) Alignment.TopCenter else Alignment.BottomCenter,
    ) {
        Box(
            modifier = Modifier
                .width(KaraokeWidth)
                .height(with(density) { capsuleHeightPx.coerceAtLeast(collapsedPx).toDp() })
                .onSizeChanged { heightPx = it.height.toFloat() }
                .graphicsLayer {
                    scaleX = pressScale
                    scaleY = pressScale
                }
                .clip(ContinuousRoundedRectangle(KaraokeWidth / 2))
                .background(if (expanded) Color.White.copy(alpha = 0.18f) else Color.White.copy(alpha = 0.12f))
                .pointerInput(expanded, growDownward, heightPx) {
                    if (!expanded) {
                        detectTapGestures(
                            onPress = { pressed = true; try { awaitRelease() } finally { pressed = false } },
                            onTap = { onExpandedChange(true) },
                        )
                    } else {
                        var base = 0f
                        var accumulated = 0f
                        detectVerticalDragGestures(
                            onDragStart = {
                                pressed = true
                                base = currentLevel
                                accumulated = 0f
                            },
                            onDragCancel = { pressed = false; stretch = 0f },
                            onDragEnd = { pressed = false; stretch = 0f },
                            onVerticalDrag = { change, dragAmount ->
                                change.consume()
                                val span = if (heightPx > 0f) heightPx else expandedPx
                                val delta = if (growDownward) -dragAmount / span else dragAmount / span
                                accumulated += delta
                                val next = base - accumulated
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
            contentAlignment = when {
                !expanded -> Alignment.Center
                growDownward -> Alignment.TopCenter
                else -> Alignment.BottomCenter
            },
        ) {
            if (expanded) {
                // 强度：白色从滑块底部往上长。
                Box(
                    modifier = Modifier
                        .align(if (growDownward) Alignment.TopCenter else Alignment.BottomCenter)
                        .fillMaxWidth()
                        .height(with(density) { (heightPx * level).toDp() })
                        .background(Color.White.copy(alpha = 0.9f)),
                )
            }
            KaraokeGlyph(expanded = expanded, sparkleAlpha = sparkles)
        }
    }
}

/** 三颗菱形星星的错峰闪烁：展开（激活）时依次渐隐渐显，未激活时保持常亮。 */
@Composable
private fun rememberKaraokeSparkles(active: Boolean): List<Float> {
    val transition = rememberInfiniteTransition(label = "karaoke sparkles")
    val alphas = (0..2).map { index ->
        val alpha by transition.animateFloat(
            initialValue = 1f,
            targetValue = 0.2f,
            animationSpec = infiniteRepeatable(
                animation = tween(520, delayMillis = index * 170, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "sparkle " + index,
        )
        alpha
    }
    return if (active) alphas else listOf(1f, 1f, 1f)
}

/** 麦克风 + 三颗 SF 菱形星星（sparkle）；展开时星星排在麦克风上方并错峰闪烁。 */
@Composable
private fun KaraokeGlyph(expanded: Boolean, sparkleAlpha: List<Float>) {
    val tint = if (expanded) Color.Black.copy(alpha = 0.8f) else Color.White
    Column(
        modifier = Modifier.padding(bottom = if (expanded) 10.dp else 0.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        if (expanded) {
            sparkleAlpha.forEach { alpha ->
                SfIcon(
                    systemName = "sparkle",
                    contentDescription = null,
                    tint = tint.copy(alpha = tint.alpha * alpha),
                    size = 7.dp,
                )
            }
        }
        SfIcon(
            systemName = "music.mic",
            contentDescription = stringResource(R.string.player_karaoke),
            tint = tint,
            size = if (expanded) 16.dp else ToolIconSize,
        )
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
