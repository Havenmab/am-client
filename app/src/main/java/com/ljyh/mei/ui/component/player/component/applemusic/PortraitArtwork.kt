package com.ljyh.mei.ui.component.player.component.applemusic

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.ljyh.mei.ui.component.MotionArtwork
import com.ljyh.mei.ui.component.player.LocalPlayerArtwork
import com.ljyh.mei.ui.component.sheet.LocalPlayerSheet
import com.ljyh.mei.ui.component.sheet.isUsable
import com.ljyh.mei.ui.component.sheet.playerPortraitReveal
import io.github.neoruaa.glasmio.glass.createProgressiveBackdropBlurRenderEffect
import kotlin.math.roundToInt

private const val PORTRAIT_RATIO = 3f / 4f

internal data class PortraitArtworkBand(
    val videoHeight: Float,
    val blurTop: Float,
    val opaqueTop: Float,
    val blurEnd: Float,
)

internal fun portraitArtworkBand(width: Float, height: Float, titleTop: Float): PortraitArtworkBand {
    val videoHeight = (width / PORTRAIT_RATIO).roundToInt().toFloat()
    // Keep the join inside the fully blended area even on very tall displays.
    val focus = minOf(titleTop, height * 0.63f, videoHeight * 0.91f)
    val top = (focus - width * 0.24f).coerceAtLeast(0f)
    return PortraitArtworkBand(
        videoHeight, top,
        minOf(top + width * 0.14f, focus),
        minOf(top + width * 0.64f, height),
    )
}

@Composable
internal fun PortraitArtwork(
    url: String,
    preview: String?,
    titleTop: Float,
    progress: State<Float>,
    visible: Boolean,
    artworkFrame: () -> AppleMusicArtworkFrame,
) {
    // Keep a decoded frame for the return gesture. A track change offscreen can wait.
    val hasFrame = remember(url) { mutableStateOf(false) }
    if (!visible && !hasFrame.value) return

    val sheet = checkNotNull(LocalPlayerSheet.current)
    val still = LocalPlayerArtwork.current?.second
    val source = rememberGraphicsLayer()
    val blurred = rememberGraphicsLayer()
    val band = rememberGraphicsLayer()
    Box(
        Modifier.fillMaxSize()
            .graphicsLayer {
                val p = progress.value.coerceIn(0f, 1f)
                val target = if (sheet.isTransitioning) sheet.targetPortrait else null
                val moving = target != null && sheet.sourceArtwork.isUsable()
                // The parent already applies the vertical displacement of the sheet.
                val bounds = if (moving) sheet.movingArtwork(target)
                    else portraitArtworkBounds(size, artworkFrame().bounds, p)
                val scale = bounds.width / size.width.coerceAtLeast(1f)
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = bounds.left
                translationY = bounds.top
                scaleX = scale
                scaleY = scale
                val reveal = when {
                    !sheet.isTransitioning -> 1f
                    target == null -> 0f
                    else -> playerPortraitReveal(sheet.motionProgress)
                }
                alpha = reveal * (1f - portraitCardAlpha(p))
                val lyricRadius = 36.dp.toPx() * (p * 8f).coerceAtMost(1f)
                val radius = if (moving) {
                    val mini = sheet.miniArtworkCornerRadius.toPx()
                    val distance = sheet.containerBounds.top - sheet.hostBounds.top
                    val edge = minOf(16.dp.toPx(), distance.coerceAtLeast(0f))
                    mini + (maxOf(edge, lyricRadius) - mini) * sheet.motionProgress
                } else lyricRadius
                // The moving page already clips all four corners at the visible cover height.
                clip = radius > 0f && !sheet.portraitFillsPage
                if (clip) shape = RoundedCornerShape(radius / scale.coerceAtLeast(0.01f))
            }
            .drawWithCache {
                if (size.isEmpty()) return@drawWithCache onDrawWithContent { }
                val (videoHeight, top, opaqueTop, end) = portraitArtworkBand(size.width, size.height, titleTop)
                val height = size.height - top
                val fillHeight = size.height - videoHeight
                val stretch = maxOf(2f, fillHeight / videoHeight)
                // Only the lower strip needs a blur pass. Reuse the same display list for both samples.
                val widthPx = size.width.roundToInt().coerceIn(1, 160)
                val sx = widthPx / size.width
                val heightPx = (height * sx).roundToInt().coerceAtLeast(1)
                val sy = heightPx / height
                val small = IntSize(widthPx, heightPx)
                blurred.clip = true
                blurred.renderEffect = createProgressiveBackdropBlurRenderEffect(
                    size = Size(widthPx.toFloat(), heightPx.toFloat()),
                    maxRadius = widthPx * 0.32f,
                    startYFraction = 0f,
                    endYFraction = (end - top) / height,
                    startIntensity = 0f,
                    endIntensity = 1f,
                )
                band.compositingStrategy = CompositingStrategy.Offscreen
                val mask = Brush.verticalGradient(
                    listOf(Color.Transparent, Color.Black),
                    startY = 0f, endY = ((opaqueTop - top) * sy).coerceAtLeast(1f),
                )
                val shade = Brush.verticalGradient(
                    0f to Color.Transparent,
                    0.45f to Color.Black.copy(alpha = 0.23f),
                    1f to Color.Black.copy(alpha = 0.5f),
                    startY = top, endY = size.height,
                )
                onDrawWithContent {
                    source.record { this@onDrawWithContent.drawContent() }
                    drawLayer(source)
                    blurred.record(size = small) {
                        scale(sx, sy, Offset.Zero) {
                            translate(top = -top) {
                                if (fillHeight > 0f) {
                                    // Overlap one sample to keep bilinear filtering from exposing the join.
                                    val edge = videoHeight - 1f / sy / (stretch + 1f)
                                    scale(1f, -stretch, Offset(0f, edge)) { drawLayer(source) }
                                }
                                drawLayer(source)
                            }
                        }
                    }
                    band.record(size = small) {
                        drawLayer(blurred)
                        drawRect(mask, blendMode = BlendMode.DstIn)
                    }
                    translate(top = top) {
                        scale(1f / sx, 1f / sy, Offset.Zero) { drawLayer(band) }
                    }
                    drawRect(shade)
                }
            },
    ) {
        Box(Modifier.fillMaxWidth().wrapContentHeight(Alignment.Top, unbounded = true).aspectRatio(PORTRAIT_RATIO)) {
            AsyncImage(
                model = preview,
                placeholder = still,
                error = still,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            key(url) {
                MotionArtwork(
                    url = url,
                    modifier = Modifier.fillMaxSize(),
                    play = visible,
                    onRevealed = { hasFrame.value = true },
                )
            }
        }
    }
}
