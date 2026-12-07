package com.ljyh.mei.ui.component

import android.graphics.Bitmap
import android.graphics.Matrix
import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.max
import kotlinx.coroutines.delay

/**
 * A moving cover: a muted, looping clip drawn over the still artwork.
 *
 * The still artwork stays underneath until the first frame is drawn, so the cover never flashes black.
 * The clip is drawn into a TextureView (a SurfaceView would be composited above everything the page
 * draws over it) and is centre-cropped to the space it is given, whatever shape that is. The player
 * is released the moment the composable leaves, and pauses while the app is in the background.
 *
 * [onColor] is told the clip's [MotionColorSample] colour once frames are available; a page tints its
 * background from it. A tall cover is read at its bottom edge, which is what meets the content below
 * it; a square one is read as a whole.
 */
@Composable
fun MotionArtwork(
    url: String?,
    modifier: Modifier = Modifier,
    region: MotionColorSample = MotionColorSample.Whole,
    onColor: ((Color) -> Unit)? = null,
) {
    if (url.isNullOrBlank()) return
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val player = remember(url) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
            repeatMode = Player.REPEAT_MODE_ALL
            // The clip is decoration: it never takes audio focus and never makes a sound.
            volume = 0f
            playWhenReady = true
            prepare()
        }
    }
    var rendered by remember(url) { mutableStateOf(false) }
    val videoSize = remember(url) { mutableStateOf(IntSize.Zero) }
    val surface = remember(url) { mutableStateOf<TextureView?>(null) }
    DisposableEffect(player, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                rendered = true
            }

            override fun onVideoSizeChanged(size: VideoSize) {
                videoSize.value = IntSize(size.width, size.height)
            }
        }
        player.addListener(listener)
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> player.pause()
                Lifecycle.Event.ON_RESUME -> player.play()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            player.removeListener(listener)
            player.release()
        }
    }
    if (onColor != null) {
        // A clip often opens on a fade, so the first frame is not the one to judge; later frames are.
        LaunchedEffect(url, rendered, region) {
            if (!rendered) return@LaunchedEffect
            for (waitMs in COLOR_SAMPLE_DELAYS_MS) {
                delay(waitMs)
                val color = surface.value?.let { view -> sampledColor(view, region) } ?: continue
                onColor(color)
            }
        }
    }
    AndroidView(
        factory = { viewContext ->
            TextureView(viewContext).also { view ->
                surface.value = view
                player.setVideoTextureView(view)
                view.addOnLayoutChangeListener { changed, _, _, _, _, _, _, _, _ ->
                    centerCrop(changed as TextureView, videoSize.value)
                }
            }
        },
        update = { view -> centerCrop(view, videoSize.value) },
        onRelease = { player.clearVideoTextureView(it) },
        modifier = modifier.alpha(if (rendered) 1f else 0f),
    )
}

/** Which part of a moving cover a page reads its background colour from. */
enum class MotionColorSample { Bottom, Whole }

private val COLOR_SAMPLE_DELAYS_MS = longArrayOf(0L, 1_200L, 3_000L)

/**
 * The colour [view]'s picture shows in the sampled part: its most common hue, or the plain average
 * when that part has no colour of its own.
 */
private fun sampledColor(view: TextureView, region: MotionColorSample): Color? {
    val picture = view.bitmap ?: return null
    return try {
        sampledColor(picture, region)
    } finally {
        picture.recycle()
    }
}

private fun sampledColor(picture: Bitmap, region: MotionColorSample): Color? {
    if (picture.width <= 0 || picture.height <= 0) return null
    val hsv = FloatArray(3)
    val weights = FloatArray(HUE_BINS)
    val counts = IntArray(HUE_BINS)
    val sums = LongArray(HUE_BINS * 3)
    val plain = LongArray(3)
    var plainCount = 0
    val firstRow = if (region == MotionColorSample.Bottom) picture.height * 3 / 4 else 0
    for (row in 0 until SAMPLE_ROWS) {
        val y = sample(firstRow, picture.height, row, SAMPLE_ROWS)
        for (column in 0 until SAMPLE_COLUMNS) {
            val x = sample(0, picture.width, column, SAMPLE_COLUMNS)
            val argb = picture.getPixel(x, y)
            plain[0] += android.graphics.Color.red(argb)
            plain[1] += android.graphics.Color.green(argb)
            plain[2] += android.graphics.Color.blue(argb)
            plainCount++
            android.graphics.Color.colorToHSV(argb, hsv)
            val weight = hsv[1] * hsv[2]
            if (weight < MIN_CHROMA_WEIGHT) continue
            val bin = (hsv[0] / (360f / HUE_BINS)).toInt().coerceIn(0, HUE_BINS - 1)
            weights[bin] += weight
            counts[bin]++
            sums[bin * 3] += android.graphics.Color.red(argb)
            sums[bin * 3 + 1] += android.graphics.Color.green(argb)
            sums[bin * 3 + 2] += android.graphics.Color.blue(argb)
        }
    }
    val bin = weights.indices.maxByOrNull { weights[it] }?.takeIf { weights[it] > 0f }
        ?: return if (plainCount == 0) null else rgb(plain[0] / plainCount, plain[1] / plainCount, plain[2] / plainCount)
    val count = counts[bin]
    return rgb(sums[bin * 3] / count, sums[bin * 3 + 1] / count, sums[bin * 3 + 2] / count)
}

/** The middle of the [index]-th of [steps] equal parts between [from] and [to], as a pixel coordinate. */
private fun sample(from: Int, to: Int, index: Int, steps: Int): Int =
    (from + (to - from).toLong() * (2 * index + 1) / (2 * steps)).toInt().coerceIn(from, (to - 1).coerceAtLeast(from))

private fun rgb(red: Long, green: Long, blue: Long): Color =
    Color(android.graphics.Color.rgb(red.toInt(), green.toInt(), blue.toInt()))

private const val HUE_BINS = 18
private const val SAMPLE_COLUMNS = 24
private const val SAMPLE_ROWS = 8

/** Below this saturation × value a pixel is grey or black and says nothing about the picture's hue. */
private const val MIN_CHROMA_WEIGHT = 0.05f

/**
 * A TextureView stretches its video to its own bounds; this scales that stretched picture about the
 * centre so the video's own proportions are kept and the space is filled.
 */
private fun centerCrop(view: TextureView, video: IntSize) {
    val viewWidth = view.width.toFloat()
    val viewHeight = view.height.toFloat()
    if (viewWidth <= 0f || viewHeight <= 0f || video.width <= 0 || video.height <= 0) return
    val scale = max(viewWidth / video.width, viewHeight / video.height)
    view.setTransform(Matrix().apply {
        setScale(
            scale * video.width / viewWidth,
            scale * video.height / viewHeight,
            viewWidth / 2f,
            viewHeight / 2f,
        )
    })
}
