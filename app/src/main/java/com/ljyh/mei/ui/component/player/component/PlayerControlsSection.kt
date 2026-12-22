package com.ljyh.mei.ui.component.player.component

import androidx.annotation.OptIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.ljyh.mei.R
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.util.UnstableApi
import com.ljyh.mei.constants.PlayerHorizontalPadding
import com.ljyh.mei.constants.ProgressBarStyle
import com.ljyh.mei.constants.ProgressBarStyleKey
import com.ljyh.mei.ui.component.player.component.applemusic.AppleMusicDimensions
import com.ljyh.mei.ui.component.player.component.applemusic.AppleMusicProgressSlider
import com.ljyh.mei.ui.component.player.component.applemusic.playerAdditiveBlend
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.utils.rememberEnumPreference

@OptIn(UnstableApi::class)
@Composable
fun PlayerControlsSection(
    position: () -> Long,
    duration: () -> Long,
    isPlaying: Boolean,
    playbackState: Int,
    playerConnection: PlayerConnection,
    lyricsVisible: Boolean,
    queueVisible: Boolean,
    onLyricClick: () -> Unit,
    onPlaylistClick: () -> Unit,
    onSleepTimerClick: () -> Unit,
    onAddToPlaylistClick: () -> Unit,
    onDownloadClick: () -> Unit,
    onMoreClick: () -> Unit,
    modifier: Modifier = Modifier,
    isCompact: Boolean = false,
    controlSpacing: Dp? = null,
    onProgressTrackTopChanged: ((Float) -> Unit)? = null,
    onQualityMenuVisibilityChanged: (Boolean) -> Unit = {},
    onSeekPreviewChanged: (Long?) -> Unit = {},
    viewportBounds: Rect? = null,
) {
    val spacerHeight = controlSpacing ?: if (isCompact) 8.dp else AppleMusicDimensions.controlsGap

    Column(
        modifier = modifier.fillMaxWidth(),
    ) {
        PlayerProgressSection(position, duration, isPlaying, playerConnection, onProgressTrackTopChanged,
            onQualityMenuVisibilityChanged, onSeekPreviewChanged, viewportBounds = viewportBounds)

        Spacer(Modifier.height(spacerHeight))

        Box(
            modifier = Modifier
                .fillMaxWidth()
        ) {
            PlayerControls(
                playerConnection = playerConnection,
                canSkipPrevious = playerConnection.player.hasPreviousMediaItem(),
                canSkipNext = playerConnection.player.hasNextMediaItem(),
                isPlaying = isPlaying,
                playbackState = playbackState,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Keep both adaptive gaps in the height measured by AppleMusicPlayer.
        Spacer(Modifier.height(if (isCompact) spacerHeight else spacerHeight + 16.dp))
        SystemVolumeSlider(
            modifier = Modifier.playerAdditiveBlend(),
            horizontalPadding = AppleMusicDimensions.progressInset,
        )

        // 紧凑模式下可能需要隐藏底部 Toolbar 或者减小间距
        if (!isCompact) {
            Spacer(Modifier.height(6.dp))
            PlayerActionToolbar(
                modifier = Modifier.padding(horizontal = PlayerHorizontalPadding).playerAdditiveBlend(),
                lyricsVisible = lyricsVisible,
                queueVisible = queueVisible,
                onLyricClick = onLyricClick,
                onPlaylistClick = onPlaylistClick,
                onSleepTimerClick = onSleepTimerClick,
                onAddToPlaylistClick = onAddToPlaylistClick,
                onDownloadClick = onDownloadClick,
                onMoreClick = onMoreClick
            )
            Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
            Spacer(Modifier.height(18.dp))
        } else {
            // 紧凑模式底部留白少一点
            Spacer(Modifier.height(16.dp))
        }
    }
}

private val ProgressAdditiveOutsets: Density.(Size) -> LayerOutsets = { size ->
    // Keep the portrait blend while allowing the pressed rail and labels to grow.
    val horizontalOutset = (size.width * 0.05f).toDp()
    LayerOutsets(
        left = horizontalOutset, right = horizontalOutset,
        top = 8.dp, bottom = 8.dp,
    )
}

@OptIn(UnstableApi::class)
@Composable
internal fun PlayerProgressSection(
    position: () -> Long,
    duration: () -> Long,
    isPlaying: Boolean,
    playerConnection: PlayerConnection,
    onProgressTrackTopChanged: ((Float) -> Unit)? = null,
    onQualityMenuVisibilityChanged: (Boolean) -> Unit = {},
    onSeekPreviewChanged: (Long?) -> Unit = {},
    horizontalPadding: Dp? = null,
    viewportBounds: Rect? = null,
) {
    if (playerConnection.mediaMetadata.collectAsState().value?.isLiveRadio == true) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = horizontalPadding ?: AppleMusicDimensions.progressInset)
                .height(42.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val rail = Modifier.weight(1f).height(5.dp).background(Color.White.copy(alpha = 0.35f), CircleShape)
            Spacer(rail.onGloballyPositioned { onProgressTrackTopChanged?.invoke(it.positionInRoot().y) })
            Text(stringResource(R.string.player_radio_live), Modifier.padding(horizontal = 12.dp),
                color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(rail)
        }
        return
    }
    // Read the ticking position here so only progress recomposes, leaving the
    // title, sheet and glass playback controls outside this update boundary.
    val progressBarStyle = rememberEnumPreference(
        key = ProgressBarStyleKey,
        defaultValue = ProgressBarStyle.LINEAR,
    ).value
    val currentPosition = position()
    val currentDuration = duration()
    val progressPadding = horizontalPadding ?: if (progressBarStyle == ProgressBarStyle.LINEAR) {
        AppleMusicDimensions.progressInset
    } else PlayerHorizontalPadding + 8.dp
    val modifier = Modifier
        .fillMaxWidth()
        .playerAdditiveLayer(layerOutsets = ProgressAdditiveOutsets)
        .padding(horizontal = progressPadding)
    val seek: (Long) -> Unit = { playerConnection.player.seekTo(it) }
    if (progressBarStyle == ProgressBarStyle.LINEAR) {
        AppleMusicProgressSlider(currentPosition, currentDuration, seek, modifier, onProgressTrackTopChanged,
            onQualityMenuVisibilityChanged, onSeekPreviewChanged, viewportBounds = viewportBounds)
    } else {
        PlayerProgressSlider(currentPosition, currentDuration, isPlaying, seek, modifier,
            onQualityMenuVisibilityChanged, onSeekPreviewChanged, edgeToEdgeTrack = horizontalPadding != null,
            onTrackTopChanged = onProgressTrackTopChanged, viewportBounds = viewportBounds)
    }
}
