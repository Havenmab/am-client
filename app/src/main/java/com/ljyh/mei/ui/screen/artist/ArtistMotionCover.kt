package com.ljyh.mei.ui.screen.artist

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.ljyh.mei.source.api.SourceArtistMotion
import com.ljyh.mei.ui.component.MotionArtwork
import com.ljyh.mei.ui.component.playlist.CoverBackground
import io.github.neoruaa.glasmio.glass.createProgressiveBackdropBlurRenderEffect
import kotlin.math.roundToInt

internal fun artistMotionHeight(width: Dp, height: Dp, wide: Boolean): Dp =
    if (wide) minOf(width * 0.5f, height) else width

internal fun artistPageColor(base: Color): Color {
    if (base.luminance() <= 0.1f) return base
    val linear = base.convert(ColorSpaces.LinearSrgb)
    return linear.copy(red = linear.red * 0.6f, green = linear.green * 0.6f, blue = linear.blue * 0.6f)
        .convert(ColorSpaces.Srgb)
}

@Composable
internal fun rememberArtistMotionBackground(base: Color): CoverBackground {
    val color by animateColorAsState(base, tween(250, easing = LinearOutSlowInEasing), label = "artistColor")
    return remember(color) {
        val page = artistPageColor(color)
        CoverBackground(color, page, Brush.verticalGradient(listOf(color, page)), seedColor = color)
    }
}

internal data class ArtistMotionTransform(
    val translation: Float,
    val scale: Float,
    val alpha: Float,
    val blur: Float,
)

internal fun artistMotionTransform(offsetPx: Float, heightPx: Float, density: Float): ArtistMotionTransform {
    val height = heightPx.coerceAtLeast(1f)
    val scroll = (-offsetPx).coerceAtLeast(0f)
    val progress = (scroll / height).coerceIn(0f, 1f)
    val fade = ((progress - 0.12f) / 0.55f).coerceIn(0f, 1f)
    return ArtistMotionTransform(
        translation = -scroll * 0.4f,
        scale = 1f + offsetPx.coerceAtLeast(0f) / height + minOf(0.05f, progress * 0.1f),
        alpha = 1f - fade * fade * (3f - 2f * fade),
        blur = ((scroll / density - 100f) / 6f).coerceIn(0f, 100f),
    )
}

@Composable
internal fun ArtistMotionCover(
    motion: SourceArtistMotion,
    fallback: String,
    height: Dp,
    scrollState: LazyListState,
    pullOffset: () -> Float,
) {
    val density = LocalDensity.current
    val heightPx = with(density) { height.toPx() }
    val transform = remember(scrollState, heightPx, density, pullOffset) {
        derivedStateOf {
            val offset = when {
                scrollState.firstVisibleItemIndex > 0 -> -heightPx
                scrollState.firstVisibleItemScrollOffset > 0 -> -scrollState.firstVisibleItemScrollOffset.toFloat()
                else -> pullOffset().coerceAtLeast(0f)
            }
            artistMotionTransform(offset, heightPx, density.density)
        }
    }
    val visible by remember(transform) { derivedStateOf { transform.value.alpha > 0f } }
    // A restored list can start below the header. Keep a decoded frame only after the first visit.
    var hasFrame by remember(motion.videoUrl) { mutableStateOf(false) }
    if (!visible && !hasFrame) return

    val source = rememberGraphicsLayer()
    val strip = rememberGraphicsLayer()
    val masked = rememberGraphicsLayer()
    Box(
        Modifier.fillMaxWidth().height(height)
            .graphicsLayer {
                val frame = transform.value
                transformOrigin = TransformOrigin(0.5f, 0f)
                translationY = frame.translation
                scaleX = frame.scale
                scaleY = frame.scale
                alpha = frame.alpha
                compositingStrategy = CompositingStrategy.Offscreen
                renderEffect = if (frame.blur > 0f && frame.alpha > 0f) {
                    BlurEffect(frame.blur, frame.blur, TileMode.Clamp)
                } else null
            }
            .drawWithCache {
                if (size.isEmpty()) return@drawWithCache onDrawWithContent { }
                // Sample only the lower strip. Both passes draw the same decoded frame.
                val top = size.height * 0.68f
                val width = size.width.roundToInt().coerceIn(1, 320)
                val sx = width / size.width
                val small = IntSize(width, ((size.height - top) * sx).roundToInt().coerceAtLeast(1))
                val sy = small.height / (size.height - top)
                strip.clip = true
                strip.renderEffect = createProgressiveBackdropBlurRenderEffect(
                    size = Size(width.toFloat(), small.height.toFloat()),
                    maxRadius = small.height * 0.32f,
                    startYFraction = 0f, endYFraction = 1f,
                    startIntensity = 0f, endIntensity = 1f,
                )
                masked.compositingStrategy = androidx.compose.ui.graphics.layer.CompositingStrategy.Offscreen
                val blend = Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black), endY = small.height * 0.55f,
                )
                val fade = Brush.verticalGradient(
                    0.54f to Color.Black,
                    0.76f to Color.Black.copy(alpha = 0.85f),
                    0.90f to Color.Black.copy(alpha = 0.42f),
                    1f to Color.Transparent,
                )
                onDrawWithContent {
                    source.record { this@onDrawWithContent.drawContent() }
                    drawLayer(source)
                    strip.record(size = small) {
                        scale(sx, sy, Offset.Zero) { translate(top = -top) { drawLayer(source) } }
                    }
                    masked.record(size = small) {
                        drawLayer(strip)
                        drawRect(blend, blendMode = BlendMode.DstIn)
                    }
                    translate(top = top) { scale(1f / sx, 1f / sy, Offset.Zero) { drawLayer(masked) } }
                    drawRect(fade, blendMode = BlendMode.DstIn)
                }
            },
    ) {
        var previewFailed by remember(motion.previewUrl) { mutableStateOf(false) }
        AsyncImage(
            model = if (previewFailed) fallback else motion.previewUrl ?: fallback,
            onError = { previewFailed = true },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        key(motion.videoUrl) {
            MotionArtwork(
                url = motion.videoUrl,
                modifier = Modifier.fillMaxSize(),
                play = visible,
                fadeMillis = 400,
                preferHighestQuality = true,
                onRevealed = { hasFrame = true },
            )
        }
    }
}
