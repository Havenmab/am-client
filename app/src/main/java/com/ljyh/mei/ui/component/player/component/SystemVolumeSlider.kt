package com.ljyh.mei.ui.component.player.component

import android.database.ContentObserver
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import io.github.neoruaa.glasmio.icons.SfIcon
import kotlin.math.roundToInt

internal fun systemVolumeFraction(current: Int, minimum: Int, maximum: Int): Float {
    if (maximum <= minimum) return 0f
    return ((current - minimum).toFloat() / (maximum - minimum)).coerceIn(0f, 1f)
}

internal fun systemVolumeLevel(fraction: Float, minimum: Int, maximum: Int): Int {
    if (maximum <= minimum) return minimum
    return (minimum + (maximum - minimum) * fraction.coerceIn(0f, 1f)).roundToInt()
        .coerceIn(minimum, maximum)
}

internal const val SystemVolumeSpeakerSymbol = "speaker.wave.3.fill"
private val SpeakerSize = 22.dp

// Glasmio fits ink to 88% of the slot. The large regular symbol's first contour
// spans 1510 of its 3403 units. The gap before the first wave crosses the midpoint.
internal fun speakerInkWidth(slotPx: Float, waves: Boolean): Float =
    slotPx * 0.88f * if (waves) 1f else 1510f / 3403f

// Center the visible part in its rounded layout width without rounding the bearing again.
internal fun speakerTranslation(slotPx: Float, width: Int, waves: Boolean): Float {
    val bearing = (slotPx.roundToInt() - speakerInkWidth(slotPx, waves = true)) / 2f
    return (width - speakerInkWidth(slotPx, waves)) / 2f - bearing
}

@Composable
private fun VolumeSpeaker(waves: Boolean, opacity: Float) {
    SfIcon(
        systemName = SystemVolumeSpeakerSymbol,
        contentDescription = null,
        tint = Color.White,
        size = SpeakerSize,
        weight = FontWeight.Normal,
        modifier = Modifier.layout { measurable, constraints ->
            val slot = SpeakerSize.roundToPx()
            val icon = measurable.measure(Constraints.fixed(slot, slot))
            val width = speakerInkWidth(SpeakerSize.toPx(), waves).roundToInt().coerceAtMost(constraints.maxWidth)
            val offset = speakerTranslation(SpeakerSize.toPx(), width, waves)
            layout(width, slot) {
                icon.placeWithLayer(0, 0) {
                    translationX = offset
                    alpha = opacity
                }
            }
        }.drawWithContent {
            if (waves) drawContent()
            else clipRect(right = size.width / 2f) { this@drawWithContent.drawContent() }
        },
    )
}

@Composable
internal fun SystemVolumeSlider(
    modifier: Modifier = Modifier,
    horizontalPadding: Dp = 0.dp,
) {
    val context = LocalContext.current
    val audioManager = remember(context) { context.getSystemService(AudioManager::class.java) }
    val minimum = remember(audioManager) {
        audioManager?.getStreamMinVolume(AudioManager.STREAM_MUSIC) ?: 0
    }
    val maximum = remember(audioManager) {
        audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 0
    }
    val enabled = audioManager != null && !audioManager.isVolumeFixed && maximum > minimum
    fun readFraction(): Float = audioManager?.let {
        systemVolumeFraction(it.getStreamVolume(AudioManager.STREAM_MUSIC), minimum, maximum)
    } ?: 0f

    var fraction by remember(audioManager, minimum, maximum) {
        mutableFloatStateOf(readFraction())
    }
    val syncFromSystem = rememberUpdatedState<(Unit) -> Unit> {
        fraction = readFraction()
    }
    DisposableEffect(context, audioManager, minimum, maximum) {
        if (audioManager == null) return@DisposableEffect onDispose { }
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean) {
                syncFromSystem.value(Unit)
            }
        }
        context.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, observer)
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }

    val setFraction = rememberUpdatedState<(Float) -> Unit> { next ->
        if (!enabled || audioManager == null) return@rememberUpdatedState
        val level = systemVolumeLevel(next, minimum, maximum)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, level, 0)
        fraction = systemVolumeFraction(level, minimum, maximum)
    }
    val pressed = remember { mutableFloatStateOf(0f) }
    val trackScale by animateFloatAsState(
        targetValue = if (pressed.floatValue > 0f) 1.05f else 1f,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 200f),
        label = "SystemVolumeTrackScale",
    )
    val trackHeight by animateDpAsState(
        targetValue = if (pressed.floatValue > 0f) 12.dp else 7.dp,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = 200f),
        label = "SystemVolumeTrackThickness",
    )
    val iconAlpha by animateFloatAsState(
        targetValue = if (pressed.floatValue > 0f) 1f else 0.5f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        ),
        label = "SystemVolumeIconOpacity",
    )
    val layoutDirection = LocalLayoutDirection.current
    val isRtl = layoutDirection == LayoutDirection.Rtl
    val currentFraction = fraction
    val currentSetFraction = setFraction
    val currentPressed = pressed
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = horizontalPadding).graphicsLayer {
            scaleX = trackScale
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        VolumeSpeaker(waves = false, opacity = iconAlpha)
        val trackModifier = Modifier
            .weight(1f)
            .height(40.dp)
            .semantics {
                contentDescription = context.getString(R.string.player_volume)
                progressBarRangeInfo = ProgressBarRangeInfo(currentFraction, 0f..1f)
                if (enabled) {
                    setProgress { value ->
                        currentSetFraction.value(value)
                        true
                    }
                } else {
                    disabled()
                }
            }
            .pointerInput(audioManager, minimum, maximum, enabled, isRtl) {
                if (!enabled) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    currentPressed.floatValue = 1f
                    try {
                        fun update(changeX: Float) {
                            val raw = (changeX / size.width.toFloat()).coerceIn(0f, 1f)
                            currentSetFraction.value(if (isRtl) 1f - raw else raw)
                        }
                        update(down.position.x)
                        horizontalDrag(down.id) { change ->
                            change.consume()
                            update(change.position.x)
                        }
                    } finally {
                        currentPressed.floatValue = 0f
                    }
                }
            }
        Canvas(trackModifier.alpha(if (enabled) 1f else 0.35f)) {
            val height = trackHeight.toPx().coerceAtMost(size.height)
            val top = (size.height - height) / 2f
            val radius = height / 2f
            val activeWidth = size.width * currentFraction.coerceIn(0f, 1f)
            val activeLeft = if (isRtl) size.width - activeWidth else 0f
            val outline = Path().apply {
                addRoundRect(RoundRect(Rect(0f, top, size.width, top + height), CornerRadius(radius)))
            }
            clipPath(outline) {
                drawRect(Color.White.copy(alpha = 0.36f), Offset(0f, top), size.copy(height = height))
                if (activeWidth > 0f) {
                    drawRect(
                        Color.White,
                        Offset(activeLeft, top),
                        size.copy(width = activeWidth, height = height),
                    )
                }
            }
        }
        VolumeSpeaker(waves = true, opacity = iconAlpha)
    }
}
