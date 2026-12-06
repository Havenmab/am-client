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
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ljyh.mei.R
import com.ljyh.mei.constants.FloatingLyricsFontScaleKey
import com.ljyh.mei.playback.MusicService
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.ui.component.player.component.FluidBackground
import com.ljyh.mei.utils.rememberPreference
import com.ljyh.mei.widget.MusicWidgets
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberLayerBackdrop
import io.github.zennmn.lyrickt.LyricSong
import kotlinx.coroutines.delay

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

/** PiP 只显示当前一行歌词；完整歌词页由 [com.ljyh.mei.ui.component.player.component.LyricScreen] 承担。 */
@Composable
fun FloatingLyricsPipScreen(playerConnection: PlayerConnection) {
    val context = LocalContext.current
    val metadata by playerConnection.mediaMetadata.collectAsStateWithLifecycle()
    val isPlaying by playerConnection.isPlaying.collectAsStateWithLifecycle()
    val lyricManager = playerConnection.service.lyricManager
    val loadState by lyricManager.state.collectAsStateWithLifecycle()
    val song = loadState.song
    val fontScale by rememberPreference(FloatingLyricsFontScaleKey, 1f)
    LaunchedEffect(lyricManager, metadata) {
        metadata?.let(lyricManager::loadLyrics)
    }
    LaunchedEffect(context, isPlaying) {
        (context as? Activity)?.setPictureInPictureParams(floatingLyricsPipParams(context, isPlaying))
    }
    val positionMs by produceState(0L, playerConnection.player, isPlaying) {
        while (true) {
            value = playerConnection.player.currentPosition.coerceAtLeast(0L)
            delay(if (isPlaying) 100L else 500L)
        }
    }
    val line = song?.currentLineText(positionMs)

    val backdrop = rememberLayerBackdrop()
    Box(Modifier.fillMaxSize()) {
        FluidBackground(
            imageUrl = metadata?.coverUrl,
            trackRef = metadata?.trackRef,
            beatMeter = playerConnection.service.beatMeter,
            isPlaying = isPlaying,
            backdrop = backdrop,
            behindLyrics = true,
        )
        Text(
            // 没有歌词的曲目不再一直显示「等待歌词」：只有还在加载或确实有歌词时才提示。
            text = line?.takeIf(String::isNotBlank)
                ?: stringResource(R.string.lyrics_waiting).takeIf { loadState.available }.orEmpty(),
            color = Color.White,
            fontSize = (18f * fontScale.coerceIn(.75f, 1.35f)).sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
        )
    }
}

private fun LyricSong.currentLineText(positionMs: Long): String? =
    lines.lastOrNull { it.begin <= positionMs }
        ?.main
        ?.let { voice -> voice.text.ifBlank { voice.tokens.joinToString("") { it.text } } }
        ?.takeIf(String::isNotBlank)
