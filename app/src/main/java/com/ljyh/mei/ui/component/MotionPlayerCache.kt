package com.ljyh.mei.ui.component

import android.content.Context
import androidx.compose.runtime.Stable
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer

/** A decorative clip only buffers a few seconds; the default player buffers up to fifty. */
private const val MOTION_MIN_BUFFER_MS = 1_500
private const val MOTION_MAX_BUFFER_MS = 4_000

/**
 * Builds a muted, looping player for one decorative clip: a few seconds of buffer is all it needs, its
 * audio track is switched off, so it costs next to nothing in memory.
 */
internal fun motionPlayer(context: Context, url: String): ExoPlayer =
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

/**
 * Keeps one clip's player alive for as long as the page is.
 *
 * A cover that leaves the list is disposed and comes back as a new composable. Building a player there
 * shows the still artwork until the clip produces its first frame, and the page then has to cut into
 * the clip: the still-to-moving transition replays every time the cover scrolls back. The page keeps
 * the player instead, so a returning cover is already moving.
 */
@Stable
class MotionPlayerCache {
    private var url: String? = null
    private var player: ExoPlayer? = null
    private var rendered = false

    /** The page has already shown this clip's first frame. */
    fun isRendered(url: String?): Boolean = url != null && url == this.url && rendered

    /** The clip's first frame has been drawn; the next player for it can start opaque. */
    fun markRendered(url: String?) {
        if (url != null && url == this.url) rendered = true
    }

    /** The player for [url]: the one already running, or a fresh one that replaces it. */
    internal fun playerFor(url: String, context: Context): ExoPlayer {
        val existing = player
        if (existing != null && this.url == url) return existing
        existing?.release()
        rendered = false
        this.url = url
        return motionPlayer(context, url).also { player = it }
    }

    /** Whether this player belongs to the page rather than to one cover composable. */
    internal fun owns(candidate: ExoPlayer): Boolean = player === candidate

    fun pause() {
        player?.pause()
    }

    fun play() {
        player?.play()
    }

    /** The page is leaving: the clip has no owner any more. */
    fun release() {
        player?.release()
        player = null
        url = null
        rendered = false
    }
}
