package com.ljyh.mei.ui.component

import android.graphics.Matrix
import android.view.TextureView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import kotlin.math.max

/**
 * A moving cover: a muted, looping clip drawn over the still artwork.
 *
 * The still artwork stays underneath until the first frame is drawn, so the cover never flashes black.
 * The clip is drawn into a TextureView (a SurfaceView would be composited above everything the page
 * draws over it) and is centre-cropped to the space it is given, whatever shape that is. The player
 * is released the moment the composable leaves, and pauses while the app is in the background.
 */
@Composable
fun MotionArtwork(
    url: String?,
    modifier: Modifier = Modifier,
    alignTop: Boolean = false,
    /**
     * The clip has already faded in once on this page. A cover that leaves the viewport and comes back
     * gets a fresh player, and it must not cross-fade over the still artwork again: only the page's
     * first reveal is a transition, every later one is just the clip being there.
     */
    revealed: Boolean = false,
    /** Reports the clip's first frame, so the page can remember that reveal. */
    onRevealed: () -> Unit = {},
) {
    if (url.isNullOrBlank()) return
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val player = remember(url) {
        // A clip is a few seconds long and loops: a few seconds of buffer is all it needs, and its audio
        // track is switched off, so a decorative clip costs next to nothing in memory.
        ExoPlayer.Builder(context)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(MOTION_MIN_BUFFER_MS, MOTION_MAX_BUFFER_MS, 500, 1_000)
                    .build()
            )
            .build().apply {
                setMediaItem(MediaItem.Builder().setUri(url).setMimeType(MimeTypes.APPLICATION_M3U8).build())
                repeatMode = Player.REPEAT_MODE_ALL
                trackSelectionParameters = trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
                playWhenReady = true
                prepare()
            }
    }
    var rendered by remember(url) { mutableStateOf(false) }
    val videoSize = remember(url) { mutableStateOf(IntSize.Zero) }
    val currentOnRevealed by rememberUpdatedState(onRevealed)
    // The clip fades in over the still artwork once its first frame is ready (official: the preview
    // frame fades out while the clip fades in, ~300ms).
    val fadeAlpha by animateFloatAsState(
        targetValue = if (rendered) 1f else 0f,
        animationSpec = tween(durationMillis = MOTION_FADE_MILLIS),
        label = "motionArtworkFade",
    )
    // A later player snaps in on its first frame instead: the still artwork still holds the space until
    // then, so the cover never flashes, but there is no second static-to-moving transition.
    val clipAlpha = if (revealed) (if (rendered) 1f else 0f) else fadeAlpha
    DisposableEffect(player, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                rendered = true
                currentOnRevealed()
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
    AndroidView(
        factory = { viewContext ->
            TextureView(viewContext).also { view ->
                player.setVideoTextureView(view)
                view.addOnLayoutChangeListener { changed, _, _, _, _, _, _, _, _ ->
                    centerCrop(changed as TextureView, videoSize.value, alignTop)
                }
            }
        },
        update = { view -> centerCrop(view, videoSize.value, alignTop) },
        onRelease = { player.clearVideoTextureView(it) },
        // The clip is a picture, not a control: its view is left out of pointer hit testing so a drag
        // that starts on it still reaches the page's own scrolling and gestures.
        modifier = modifier.graphicsLayer { shape = NotHit }.alpha(clipAlpha),
    )
}

/** Cross-fade length from the still artwork to the first frame of the clip. */
private const val MOTION_FADE_MILLIS = 300

/** A decorative clip only buffers a few seconds; the default player buffers up to fifty. */
private const val MOTION_MIN_BUFFER_MS = 1_500
private const val MOTION_MAX_BUFFER_MS = 4_000

/** An outline no pointer is inside: a layer that carries it is skipped by hit testing. */
private val NotHit = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rectangle(Rect.Zero)
}

/**
 * A TextureView stretches its video to its own bounds; this scales that stretched picture about the
 * centre so the video's own proportions are kept and the space is filled.
 */
private fun centerCrop(view: TextureView, video: IntSize, alignTop: Boolean) {
    val viewWidth = view.width.toFloat()
    val viewHeight = view.height.toFloat()
    if (viewWidth <= 0f || viewHeight <= 0f || video.width <= 0 || video.height <= 0) return
    val scale = max(viewWidth / video.width, viewHeight / video.height)
    // A clip taller than its space is cropped at the bottom when the top is what should stay in view.
    val overflow = (video.height * scale - viewHeight).coerceAtLeast(0f)
    view.setTransform(Matrix().apply {
        setScale(
            scale * video.width / viewWidth,
            scale * video.height / viewHeight,
            viewWidth / 2f,
            viewHeight / 2f,
        )
        if (alignTop && overflow > 0f) postTranslate(0f, -overflow / 2f)
    })
}
