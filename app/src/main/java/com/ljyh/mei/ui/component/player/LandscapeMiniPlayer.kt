package com.ljyh.mei.ui.component.player

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.Capsule
import com.ljyh.mei.R
import com.ljyh.mei.constants.LoopPlaybackKey
import com.ljyh.mei.utils.rememberPreference
import com.ljyh.mei.constants.LandscapeMiniPlayerHeight
import com.ljyh.mei.extensions.togglePlayPause
import com.ljyh.mei.ui.component.player.component.applemusic.AppleMusicSkipIcon
import com.ljyh.mei.ui.component.player.component.applemusic.AppleMusicPlayPauseMotionContent
import com.ljyh.mei.ui.component.player.component.applemusic.playbackControlSymbol
import com.ljyh.mei.ui.component.player.component.PlayerTransportButton
import com.ljyh.mei.ui.component.sheet.LocalPlayerSheet
import com.ljyh.mei.ui.component.sheet.recordPlayerContent
import com.ljyh.mei.ui.local.LocalPlayerConnection
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.GlassSurfaceStyle
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun LandscapeMiniPlayer(
    modifier: Modifier,
    backdrop: Backdrop,
    restoring: Boolean,
    artwork: Pair<String, Painter>?,
    firstArtworkReady: Boolean,
    actions: MiniPlayerActions,
    gestureModifier: Modifier = Modifier,
) {
    val connection = LocalPlayerConnection.current
    val sheet = LocalPlayerSheet.current
    val sheetPresentation = rememberPlayerSheetPresentation(sheet?.state)
    SideEffect { sheet?.miniArtworkCornerRadius = 6.dp }
    val colors = LocalGlassColors.current
    val metadata = connection?.mediaMetadata?.collectAsState()?.value
    val live = metadata?.isLiveRadio == true
    val hasTrack = metadata != null && !restoring
    val showArtworkPlaceholder = !firstArtworkReady || metadata == null
    val playing = connection?.isPlaying?.collectAsState()?.value == true
    val playbackState = connection?.playbackState?.collectAsState()?.value ?: Player.STATE_IDLE
    val error = connection?.error?.collectAsState()?.value
    val previous = hasTrack && connection?.canSkipPrevious?.collectAsState()?.value == true
    val next = hasTrack && connection?.canSkipNext?.collectAsState()?.value == true
    var previousClicks by remember(connection) { mutableIntStateOf(0) }
    var nextClicks by remember(connection) { mutableIntStateOf(0) }
    val shuffle = connection?.shuffleModeEnabled?.collectAsState()?.value == true
    val (_, setLoopPlayback) = rememberPreference(LoopPlaybackKey, true)
    var repeat by remember(connection) { mutableIntStateOf(connection?.player?.repeatMode ?: Player.REPEAT_MODE_OFF) }
    DisposableEffect(connection) {
        val player = connection?.player ?: return@DisposableEffect onDispose { }
        val listener = object : Player.Listener {
            override fun onRepeatModeChanged(repeatMode: Int) {
                repeat = repeatMode
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    val stringPrevious = stringResource(R.string.pip_previous)
    val stringNext = stringResource(R.string.player_next)
    val playPauseDescription = stringResource(if (live && playing) R.string.player_radio_stop else if (playing) R.string.player_pause else R.string.player_play)
    val transitioning by remember(sheet) { derivedStateOf { sheet?.isTransitioning == true } }
    BoxWithConstraints(
        modifier.widthIn(max = 768.dp).fillMaxWidth()
            .padding(horizontal = 24.dp),
        contentAlignment = Alignment.Center,
    ) {
        val showAllActions = !live && maxWidth >= 544.dp
        val showSkipButtons = !live && maxWidth >= 368.dp
        GlassSurface(
            modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().height(LandscapeMiniPlayerHeight)
                .then(if (hasTrack) gestureModifier else Modifier)
                .testTag("MeiloXLandscapeMiniPlayer")
                .onGloballyPositioned {
                    sheet?.miniBounds = Rect(it.localToRoot(Offset.Zero),
                        it.localToRoot(Offset(it.size.width.toFloat(), it.size.height.toFloat())))
                },
            backdrop = backdrop,
            shape = Capsule(),
            style = GlassSurfaceStyle.Navigation,
            onVisualBoundsChanged = { bounds, light -> sheet?.updateMiniPressHighlight(bounds, light) },
            cancelPressFeedback = transitioning,
            pressHighlight = remember(sheet) { { sheet?.collapsedPressHighlight } },
            onClick = actions.onClick?.takeIf { hasTrack }?.let { expand ->
                {
                    sheet?.prepareTransition()
                    sheet?.releasePressHighlight()
                    expand()
                }
            },
        ) {
            Row(
                Modifier.fillMaxSize()
                    .onGloballyPositioned { sheet?.miniLayoutCoordinates = it }
                    .padding(start = 12.dp, end = 20.dp)
                    .onGloballyPositioned {
                        sheet?.miniContentCoordinates = it
                        sheet?.miniLayoutBounds(it)?.let { bounds -> sheet.miniContentBounds = bounds }
                    }
                    .then(if (sheet != null) Modifier.recordPlayerContent(sheet, sheet.miniContent,
                        warmWhileVisible = true) { !sheet.isTransitioning } else Modifier),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (showAllActions) LandscapePlayerButton("shuffle", stringResource(R.string.notification_mode_shuffle),
                    iconSize = 20.dp, selected = shuffle, toggle = true, enabled = hasTrack,
                    onClick = { connection?.service?.setShuffleModeEnabled(!shuffle) })
                if (showSkipButtons) PlayerTransportButton(
                    onClick = { previousClicks++; connection?.seekToPrevious() },
                    enabled = previous,
                    modifier = Modifier.size(44.dp).semantics {
                        contentDescription = stringPrevious
                    },
                ) {
                    AppleMusicSkipIcon(forward = false, clickCount = previousClicks, size = 30.dp,
                        tint = colors.content.copy(alpha = if (previous) 1f else .3f),
                        weight = FontWeight.SemiBold)
                }
                PlayerTransportButton(
                    enabled = hasTrack,
                    onClick = {
                        connection?.player?.let { player ->
                            if (playbackState == Player.STATE_ENDED) {
                                if (live) player.seekToDefaultPosition() else player.seekTo(0, 0)
                                player.playWhenReady = true
                            } else player.togglePlayPause()
                        }
                    },
                    modifier = Modifier.size(44.dp).semantics {
                        contentDescription = playPauseDescription
                    },
                ) {
                    AppleMusicPlayPauseMotionContent(
                        systemName = playbackControlSymbol(playbackState, playing, live = live, endedSymbol = "play.fill"),
                        size = 32.dp,
                        tint = colors.content,
                    ) { symbol ->
                        SfIcon(symbol, null, tint = colors.content, size = 32.dp, weight = FontWeight.Bold,
                            modifier = Modifier.absoluteOffset(x = if (symbol == "play.fill") 2.dp else 0.dp))
                    }
                }
                if (showSkipButtons) PlayerTransportButton(
                    onClick = { nextClicks++; connection?.seekToNext() },
                    enabled = next,
                    modifier = Modifier.size(44.dp).semantics {
                        contentDescription = stringNext
                    },
                ) {
                    AppleMusicSkipIcon(forward = true, clickCount = nextClicks, size = 30.dp,
                        tint = colors.content.copy(alpha = if (next) 1f else .3f),
                        weight = FontWeight.SemiBold)
                }
                if (showAllActions) LandscapePlayerButton(if (repeat == Player.REPEAT_MODE_ONE) "repeat.1" else "repeat",
                    stringResource(R.string.loop_playback), iconSize = 20.dp, selected = repeat != Player.REPEAT_MODE_OFF, toggle = true,
                    enabled = hasTrack,
                    onClick = {
                        val nextMode = when (repeat) {
                            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                            else -> Player.REPEAT_MODE_OFF
                        }
                        connection?.player?.repeatMode = nextMode
                        setLoopPlayback(nextMode != Player.REPEAT_MODE_OFF)
                    })
                Spacer(Modifier.width(8.dp))
                Box(Modifier.size(46.dp)
                    .onGloballyPositioned { coordinates ->
                        sheet?.miniArtworkCoordinates = coordinates
                        sheet?.miniLayoutBounds(coordinates)?.let { bounds ->
                            sheet.miniArtworkBounds = bounds
                        }
                    }
                    .drawWithContent { if (sheet?.sharesArtwork != true) drawContent() }
                    .clip(ContinuousRoundedRectangle(6.dp))
                    .then(if (showArtworkPlaceholder) Modifier else Modifier.background(colors.content.copy(alpha = 0.08f))),
                    contentAlignment = Alignment.Center,
                ) {
                    if (showArtworkPlaceholder) {
                        MiniPlayerArtworkPlaceholder()
                    } else if (artwork != null) {
                        Image(artwork.second, null, contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize().testTag("LandscapeMiniArtwork"))
                    } else {
                        SfIcon("music.note", null, tint = colors.secondaryContent, size = 24.dp)
                    }
                    if (error != null && !restoring) Box(
                        Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.6f)),
                        contentAlignment = Alignment.Center,
                    ) {
                        SfIcon(SfSymbol.Warning, stringResource(R.string.player_playback_error),
                            tint = androidx.compose.material3.MaterialTheme.colorScheme.error, size = 24.dp)
                    }
                }
                MiniPlayerTitles(
                    metadata = metadata,
                    restoring = restoring,
                    titleStyle = IosTypography.body.copy(fontSize = 15.sp, fontWeight = FontWeight.Medium),
                    artistStyle = IosTypography.body.copy(fontSize = 14.sp, fontWeight = FontWeight.Normal),
                    marqueeEnabled = sheetPresentation.isCollapsed,
                    color = colors.content,
                    modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                    lineSpacing = 0.dp,
                )
                Row(Modifier
                    .onGloballyPositioned { coordinates ->
                        sheet?.miniTrailingCoordinates = coordinates
                        sheet?.miniLayoutBounds(coordinates)?.let { sheet.miniTrailingBounds = it }
                    }
                    .then(if (sheet != null) Modifier.recordPlayerContent(
                        sheet, sheet.miniTrailingContent, warmWhileVisible = true,
                    ) { !sheet.isTransitioning } else Modifier),
                ) {
                    if (showAllActions) {
                        LandscapePlayerButton("ellipsis", stringResource(R.string.more_actions_title),
                            targetSize = 48.dp, iconSize = 24.dp, enabled = hasTrack, onClick = { actions.onMoreClick?.invoke() })
                        LandscapePlayerButton("quote.bubble", stringResource(R.string.player_action_lyrics),
                            targetSize = 48.dp, iconSize = 24.dp, enabled = hasTrack, onClick = { actions.onLyricsClick?.invoke() })
                    }
                    LandscapePlayerButton("list.bullet", stringResource(R.string.player_action_queue),
                        targetSize = 48.dp, iconSize = 24.dp, enabled = hasTrack, onClick = { actions.onQueueClick?.invoke() })
                }
            }
        }
    }
}

@Composable
private fun LandscapePlayerButton(
    symbol: String,
    description: String,
    targetSize: Dp = 44.dp,
    iconSize: Dp = 22.dp,
    enabled: Boolean = true,
    selected: Boolean = false,
    toggle: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = LocalGlassColors.current
    PlayerTransportButton(onClick = onClick, enabled = enabled,
        modifier = Modifier.size(targetSize).semantics {
        contentDescription = description
        this.selected = selected
    }) {
        SfIcon(symbol, null, tint = colors.content
            .copy(alpha = when {
                !enabled -> 0.3f
                toggle && !selected -> 0.5f
                else -> 1f
            }), size = iconSize, weight = FontWeight.SemiBold)
    }
}
