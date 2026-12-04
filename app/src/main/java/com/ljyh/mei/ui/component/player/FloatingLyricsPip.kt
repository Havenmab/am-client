package com.ljyh.mei.ui.component.player

import android.app.Activity
import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.util.Rational
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ljyh.mei.R
import com.ljyh.mei.data.model.metadata
import com.ljyh.mei.playback.MusicService
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.ui.component.player.component.FluidBackground
import com.ljyh.mei.ui.component.player.component.LyricScreen
import com.ljyh.mei.ui.model.LyricSource
import com.ljyh.mei.utils.lyric.createDefaultLyricData
import com.ljyh.mei.utils.lyric.lyricStorageKey
import com.ljyh.mei.widget.MusicWidgets
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop

fun enterFloatingLyricsPip(context: Context, isPlaying: Boolean) {
    val activity = context as? Activity ?: return
    activity.enterPictureInPictureMode(floatingLyricsPipParams(activity, isPlaying))
}

fun floatingLyricsPipParams(context: Context, isPlaying: Boolean): PictureInPictureParams {
    fun action(
        requestCode: Int,
        serviceAction: String,
        iconRes: Int,
        titleRes: Int,
    ): RemoteAction {
        val title = context.getString(titleRes)
        val intent = MusicWidgets.authorize(context, Intent(context, MusicService::class.java).setAction(serviceAction))
        val pendingIntent = PendingIntent.getService(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return RemoteAction(Icon.createWithResource(context, iconRes), title, title, pendingIntent)
    }
    return PictureInPictureParams.Builder()
        .setAspectRatio(Rational(16, 9))
        .setSeamlessResizeEnabled(true)
        .setActions(
            listOf(
                action(701, MusicService.ACTION_PREVIOUS, android.R.drawable.ic_media_previous, R.string.pip_previous),
                action(
                    702,
                    MusicService.ACTION_TOGGLE_PLAYBACK,
                    if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play,
                    if (isPlaying) R.string.pip_pause else R.string.pip_play,
                ),
                action(703, MusicService.ACTION_NEXT, android.R.drawable.ic_media_next, R.string.pip_next),
            ),
        )
        .build()
}

@Composable
fun FloatingLyricsPipScreen(playerConnection: PlayerConnection) {
    val context = LocalContext.current
    val metadata by playerConnection.mediaMetadata.collectAsStateWithLifecycle()
    val isPlaying by playerConnection.isPlaying.collectAsStateWithLifecycle()
    val lyricManager = playerConnection.service.lyricManager
    val lyrics by lyricManager.lyricData.collectAsStateWithLifecycle()
    val track = metadata
    val lyricKey = track?.lyricStorageKey()
    LaunchedEffect(lyricManager, lyricKey) {
        if (track != null && playerConnection.player.currentMediaItem?.metadata?.lyricStorageKey() == lyricKey) {
            lyricManager.loadLyrics(track)
        }
    }
    LaunchedEffect(context, isPlaying) {
        (context as? Activity)?.setPictureInPictureParams(floatingLyricsPipParams(context, isPlaying))
    }
    val waiting = stringResource(R.string.lyrics_waiting)
    val loading = remember(waiting) { createDefaultLyricData(waiting, source = LyricSource.Loading) }
    val lyricData = lyrics.takeIf { lyricKey != null && lyricManager.songId == lyricKey } ?: loading

    val backdrop = rememberLayerBackdrop()
    Box(Modifier.fillMaxSize()) {
        FluidBackground(
            imageUrl = track?.coverUrl,
            trackRef = track?.trackRef,
            beatMeter = playerConnection.service.beatMeter,
            isPlaying = isPlaying,
            backdrop = backdrop,
            behindLyrics = true,
        )
        LyricScreen(
            lyricData = lyricData,
            modifier = Modifier.fillMaxSize(),
            playerConnection = playerConnection,
            onClick = {},
            onLongClick = {},
            controlsVisible = false,
            floatingLyrics = true,
        )
    }
}
