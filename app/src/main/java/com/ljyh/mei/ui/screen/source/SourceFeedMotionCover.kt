package com.ljyh.mei.ui.screen.source

import android.view.TextureView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer

/**
 * The moving cover of a featured card: a muted, looping clip that only runs while this card is the one the
 * reader is looking at and the app is in the foreground.
 *
 * The still artwork stays underneath until the first frame is drawn, so the card never flashes black, and
 * the player is released the moment the card stops being the active one. The clip is drawn into a
 * TextureView rather than a SurfaceView: a SurfaceView is composited above its whole window, which would
 * hide the caption the card draws over the clip.
 */
@Composable
internal fun SourceFeedMotionCover(url: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val player = remember(url) {
        // A clip is a few seconds long and loops: a few seconds of buffer is all it needs, and its audio
        // track is switched off, so a decorative clip costs next to nothing in memory.
        ExoPlayer.Builder(context)
            .setLoadControl(
                DefaultLoadControl.Builder()
                    .setBufferDurationsMs(1_500, 4_000, 500, 1_000)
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
    DisposableEffect(player, lifecycleOwner) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() {
                rendered = true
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
        factory = { viewContext -> TextureView(viewContext).also(player::setVideoTextureView) },
        modifier = modifier.alpha(if (rendered) 1f else 0f),
        onRelease = { player.clearVideoTextureView(it) },
    )
}
