package com.ljyh.mei.ui.component.player.component.applemusic

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.zIndex
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import com.kyant.shapes.Capsule
import com.ljyh.mei.R
import com.ljyh.mei.constants.LoopPlaybackKey
import com.ljyh.mei.ui.component.player.component.LyricScreen
import com.ljyh.mei.ui.component.player.component.KARAOKE_DRAG_WIDTH
import com.ljyh.mei.ui.component.player.component.PLAYER_ACTION_BUTTON_SIZE
import com.ljyh.mei.ui.component.player.component.PLAYER_ACTION_OPACITY
import com.ljyh.mei.ui.component.player.component.rememberLyricsAvailable
import io.github.zennmn.lyrickt.LyricTypography
import com.ljyh.mei.ui.component.player.component.AudioOutputButton
import com.ljyh.mei.ui.component.player.component.PlayerControls
import com.ljyh.mei.ui.component.player.component.PlayerPageActionButton
import com.ljyh.mei.ui.component.player.component.PlayerProgressSection
import com.ljyh.mei.ui.component.player.component.SystemVolumeSlider
import com.ljyh.mei.sing.KaraokeEnabledKey
import com.ljyh.mei.sing.KaraokeLevelKey
import com.ljyh.mei.ui.component.player.component.PlayerLyricTools
import com.ljyh.mei.ui.component.player.overlay.PlayerOverlayHandler
import com.ljyh.mei.ui.component.player.state.PlayerStateContainer
import com.ljyh.mei.ui.component.sheet.LocalPlayerSheet
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.utils.rememberPreference
import io.github.neoruaa.glasmio.glass.LocalBlurBackdrop
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.render.Backdrop

@Composable
fun AppleMusicTabletLayout(
    stateContainer: PlayerStateContainer,
    overlayHandler: PlayerOverlayHandler,
    queueBackdrop: Backdrop,
) {
    var controlPaneBounds by remember { mutableStateOf<Rect?>(null) }
    var headerTextCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var headerRowCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val mediaMetadata by stateContainer.mediaMetadata
    val isPlaying by stateContainer.isPlaying
    val playbackState by stateContainer.playbackState
    val isLiked by stateContainer.isLiked
    val canLike by stateContainer.canLike

    var isShowingPlaylist by stateContainer.queueSelected
    var showDetail by stateContainer::tabletDetailVisible
    val lyricsAvailable = rememberLyricsAvailable(stateContainer.playerConnection)
    var footerHeightPx by remember { mutableIntStateOf(0) }
    var albumActionsHeightPx by remember { mutableIntStateOf(0) }
    val shuffleEnabled by stateContainer.playerConnection.shuffleModeEnabled.collectAsState()
    val player = stateContainer.playerConnection.player
    var repeatMode by remember(player) { mutableIntStateOf(player.repeatMode) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRepeatModeChanged(mode: Int) {
                repeatMode = mode
            }
        }
        player.addListener(listener)
        onDispose { player.removeListener(listener) }
    }
    val (_, setLoopPlayback) = rememberPreference(LoopPlaybackKey, true)
    val sheet = LocalPlayerSheet.current
    val sheetExpanded by remember(sheet) { derivedStateOf { sheet?.state?.isExpanded != false } }
    val sheetContentVisible by remember(sheet) { derivedStateOf { sheet?.state?.isContentVisible != false } }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val layoutDirection = LocalLayoutDirection.current
        val safePadding = WindowInsets.displayCutout.asPaddingValues()
        val lyricStart = maxWidth / 2 - 58.dp / 2
        val footerHeight = with(density) { footerHeightPx.toDp() }.takeIf { it > 0.dp } ?: 220.dp
        val actionEnd = maxOf(
            40.dp, safePadding.calculateStartPadding(layoutDirection), safePadding.calculateEndPadding(layoutDirection),
        )
        val actionBottom = maxOf(24.dp, safePadding.calculateBottomPadding())
        val tabletMargin = maxOf(
            maxWidth / 16,
            32.dp,
            safePadding.calculateTopPadding(),
            safePadding.calculateStartPadding(layoutDirection),
            safePadding.calculateEndPadding(layoutDirection),
        ).coerceAtMost(lyricStart / 2)
        val tabletHandleTopInset = AppleMusicDimensions.handleTopInset
        val tabletQueueTopInset = tabletHandleTopInset + 24.dp
        val nearSquare = rememberDeviceInfo().isNearSquare
        // Reserve the entire action row across both panes.
        val controlsBottom = maxHeight - actionBottom - PLAYER_ACTION_BUTTON_SIZE - 32.dp
        val minPaneWidth = if (nearSquare) {
            val halfContentWidth = (maxWidth - tabletMargin * 3) / 2
            val controlsWidth = 48.dp * 2 + 64.dp * 3
            minOf(halfContentWidth, controlsWidth)
        } else 0.dp
        val paneWidth = (lyricStart - tabletMargin * 2).coerceAtLeast(minPaneWidth)
        val tabletMainTextSize = ((maxWidth - tabletMargin - paneWidth).value / 15f).coerceIn(28f, 40f)
        val topInset = safePadding.calculateTopPadding() + tabletHandleTopInset + AppleMusicDimensions.handleHeight + 8.dp
        val paneTop = maxOf(topInset, if (nearSquare) {
            (controlsBottom - paneWidth - footerHeight) / 2
        } else {
            tabletMargin - 24.dp
        })
        val coverSize = (controlsBottom - paneTop - footerHeight).coerceIn(0.dp, paneWidth)
        val paneMotion = tween<androidx.compose.ui.unit.Dp>(300, easing = FastOutSlowInEasing)
        val paneOffsetTarget = if (!showDetail) {
            (maxWidth - paneWidth) / 2 - tabletMargin
        } else 0.dp
        val animatedPaneOffset = animateDpAsState(
            targetValue = paneOffsetTarget,
            animationSpec = if (sheetExpanded) paneMotion else snap(),
            label = "tabletPlayerPaneOffset",
        )

        Box(
            Modifier.align(Alignment.TopCenter)
                .padding(top = safePadding.calculateTopPadding() + tabletHandleTopInset)
                .size(width = 58.dp, height = 4.dp)
                .playerAdditiveBlend()
                .background(Color.White.copy(alpha = 0.3f), Capsule()),
        )

        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(start = tabletMargin)
        ) {
            Column(
                modifier = Modifier
                    .width(paneWidth)
                    .fillMaxHeight()
                    .offset {
                        val offset = if (sheetExpanded) animatedPaneOffset.value else paneOffsetTarget
                        IntOffset(offset.roundToPx(), 0)
                    }
                    .onGloballyPositioned { controlPaneBounds = it.boundsInWindow() }
                    .padding(top = paneTop),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Top
            ) {
                mediaMetadata?.let {
                    Cover(
                        playerConnection = stateContainer.playerConnection,
                        mediaMetadata = it,
                        isPlaying = isPlaying,
                        modifier = Modifier.size(coverSize)
                    )
                }

                Column(
                    modifier = Modifier.fillMaxWidth()
                        .wrapContentHeight(unbounded = true)
                        .onSizeChanged { footerHeightPx = it.height },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.height(if (nearSquare) 8.dp else 16.dp))
                    mediaMetadata?.let {
                        val albumTitleStyle = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 18.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold,
                        )
                        val albumArtistStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal,
                        )
                        // Match portrait: fallback glyph metrics must not resize the row.
                        val albumInfoHeight = with(density) {
                            maxOf(
                                albumTitleStyle.lineHeight.toDp() + albumArtistStyle.lineHeight.toDp(),
                                albumActionsHeightPx.toDp(),
                            )
                        }
                        Box(
                            modifier = Modifier.fillMaxWidth().height(albumInfoHeight),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Title(
                                title = it.title,
                                subTitle = it.artists.joinToString { artist -> artist.name },
                                isLiked = isLiked,
                                showLikeButton = canLike,
                                onLikeClick = { stateContainer.playerViewModel.like(it) },
                                onMoreClick = { overlayHandler.showMoreAction() },
                                onTitleClick = {
                                    overlayHandler.showAlbumArtist(
                                        it.album, it.artists, it.coverUrl,
                                        anchorBounds = playerMetadataAnchorBounds(headerTextCoordinates, headerRowCoordinates),
                                        viewportBounds = controlPaneBounds,
                                        trackRef = it.trackRef,
                                    )
                                },
                                titleStyle = albumTitleStyle,
                                subTitleStyle = albumArtistStyle,
                                onActionsSizeChanged = { albumActionsHeightPx = it.height },
                                needShadow = false,
                                enabled = sheetExpanded,
                                marqueeEnabled = sheetExpanded,
                                onTextPositioned = { headerTextCoordinates = it },
                                onRowPositioned = { headerRowCoordinates = it },
                                modifier = Modifier.fillMaxWidth().wrapContentHeight(unbounded = true),
                            )
                        }
                    }

                    Spacer(Modifier.height(20.dp))

                    PlayerProgressSection(
                        position = { stateContainer.sliderPosition.toLong() },
                        duration = { stateContainer.duration },
                        isPlaying = isPlaying,
                        playerConnection = stateContainer.playerConnection,
                        onSeekPreviewChanged = { stateContainer.seekPreviewMs = it },
                        horizontalPadding = 0.dp,
                        viewportBounds = controlPaneBounds,
                    )

                    Spacer(Modifier.height(16.dp))

                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (mediaMetadata?.isLiveRadio != true) PlayerPageActionButton(
                            systemName = "shuffle",
                            contentDescription = stringResource(R.string.notification_mode_shuffle),
                            isSelected = shuffleEnabled,
                            iconSize = 22.dp,
                            pressedAlpha = 0.6f,
                            showSelectedBackground = false,
                            modifier = Modifier.playerAdditiveBlend()
                                .alpha(if (shuffleEnabled) 0.5f else 0.2f),
                            onClick = {
                                stateContainer.playerConnection.service.setShuffleModeEnabled(!shuffleEnabled)
                            },
                        )
                        PlayerControls(
                            playerConnection = stateContainer.playerConnection,
                            canSkipPrevious = stateContainer.canSkipPrevious.value,
                            canSkipNext = stateContainer.canSkipNext.value,
                            isPlaying = isPlaying,
                            playbackState = playbackState,
                            showSideSpacers = false,
                            modifier = Modifier.weight(1f),
                        )
                        if (mediaMetadata?.isLiveRadio != true) PlayerPageActionButton(
                            systemName = if (repeatMode == Player.REPEAT_MODE_ONE) "repeat.1" else "repeat",
                            contentDescription = stringResource(R.string.loop_playback),
                            isSelected = repeatMode != Player.REPEAT_MODE_OFF,
                            iconSize = 22.dp,
                            pressedAlpha = 0.6f,
                            showSelectedBackground = false,
                            modifier = Modifier.playerAdditiveBlend()
                                .alpha(if (repeatMode == Player.REPEAT_MODE_OFF) 0.2f else 0.5f),
                            onClick = {
                                val nextMode = when (player.repeatMode) {
                                    Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
                                    Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
                                    else -> Player.REPEAT_MODE_OFF
                                }
                                player.repeatMode = nextMode
                                setLoopPlayback(nextMode != Player.REPEAT_MODE_OFF)
                            },
                        )
                    }
                    Spacer(Modifier.height(16.dp))
                    SystemVolumeSlider(horizontalPadding = 0.dp)
                }
            }

            Spacer(Modifier.width(tabletMargin - AppleMusicDimensions.lyricRendererInset))

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                val queueTop = safePadding.calculateTopPadding() +
                    tabletQueueTopInset + AppleMusicDimensions.handleHeight + 24.dp
                val queueBottom = actionBottom + 42.dp
                // Retain measured pages across hide/show instead of rebuilding them on entry.
                val detailTransition = updateTransition(showDetail, label = "tabletDetailVisibility")
                val detailOpacity = detailTransition.animateFloat(
                    transitionSpec = {
                        if (!sheetExpanded) snap()
                        else if (targetState) tween(250, delayMillis = 50) else tween(250)
                    },
                    label = "tabletDetailOpacity",
                ) { visible -> if (visible) 1f else 0f }
                Box(
                    modifier = Modifier.fillMaxSize()
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            layout(placeable.width, placeable.height) {
                                if (detailOpacity.value > 0f || showDetail) {
                                    placeable.place(0, 0)
                                }
                            }
                        }
                        .graphicsLayer {
                            // The sheet expands an already configured destination layout.
                            alpha = if (sheetExpanded) detailOpacity.value
                            else if (showDetail) 1f else 0f
                            scaleX = 0.92f + 0.08f * alpha
                            scaleY = scaleX
                            compositingStrategy = CompositingStrategy.ModulateAlpha
                        },
                ) {
                    AppleMusicDetailPages(
                        queueSelected = isShowingPlaylist,
                        active = sheetContentVisible && showDetail,
                        animate = sheetExpanded && detailTransition.currentState && detailTransition.targetState,
                        preloadQueue = sheetExpanded,
                        modifier = Modifier.fillMaxSize(),
                        lyrics = { active ->
                            LyricScreen(
                                playerConnection = stateContainer.playerConnection,
                                active = active,
                                modifier = Modifier.fillMaxSize(),
                                seekPreviewMs = stateContainer.seekPreviewMs,
                                // 对齐左侧封面的垂直中心
                                focusCenterPx = with(density) { (paneTop + coverSize / 2).toPx() },
                                typography = LyricTypography(
                                    mainTextSizeSp = tabletMainTextSize,
                                    backgroundTextSizeSp = tabletMainTextSize * 0.65f,
                                    translationTextSizeSp = tabletMainTextSize * 0.6f,
                                    pronunciationTextSizeSp = tabletMainTextSize * 0.6f,
                                    lineSpacingDp = 24f,
                                    leftContentInsetDp = tabletMargin.value,
                                    rightContentInsetDp = tabletMargin.value,
                                ),
                                controlsVisible = stateContainer.controlsVisible,
                            )
                        },
                        queue = { active ->
                            CompositionLocalProvider(
                                LocalGlassBackdrop provides queueBackdrop,
                                LocalBlurBackdrop provides queueBackdrop,
                            ) {
                                PlayerQueuePage(
                                    playerConnection = stateContainer.playerConnection,
                                    modifier = Modifier.fillMaxSize().padding(
                                        start = AppleMusicDimensions.lyricRendererInset,
                                        top = queueTop,
                                        end = tabletMargin - 24.dp,
                                        bottom = queueBottom,
                                    ),
                                    horizontalPadding = 24.dp,
                                    contentEndPadding = 24.dp,
                                    active = active,
                                    selected = isShowingPlaylist,
                                    landscapeHeader = true,
                                    currentHeader = {},
                                )
                            }
                        },
                    )
                }
                if (lyricsAvailable && showDetail && !isShowingPlaylist) {
                    // 唱歌按钮就是开关与档位：写进偏好，音频处理器按快照生效。
                    val karaokeEnabledPreference = rememberPreference(KaraokeEnabledKey, false)
                    val karaokeLevelPreference = rememberPreference(KaraokeLevelKey, 1f)
                    LaunchedEffect(stateContainer.karaokeLevel) {
                        val level = stateContainer.karaokeLevel
                        karaokeLevelPreference.value = level
                        karaokeEnabledPreference.value = level < 1f
                    }
                    PlayerLyricTools(
                        playerConnection = stateContainer.playerConnection,
                        karaokeLevel = stateContainer.karaokeLevel,
                        karaokeResumeLevel = stateContainer.karaokeResumeLevel,
                        onKaraokeLevelChange = stateContainer::updateKaraokeLevel,
                        onKaraokeLevelPreview = stateContainer::previewKaraokeLevel,
                        modifier = Modifier
                            .zIndex(2f)
                            .align(Alignment.TopEnd)
                            .padding(
                                top = tabletMargin + 12.dp,
                                end = actionEnd - (KARAOKE_DRAG_WIDTH - PLAYER_ACTION_BUTTON_SIZE) / 2,
                            )
                            .width(KARAOKE_DRAG_WIDTH),
                        vertical = true,
                    )
                }
                Row(
                    Modifier.align(Alignment.BottomEnd)
                        .padding(end = actionEnd, bottom = actionBottom)
                        .playerAdditiveBlend().alpha(PLAYER_ACTION_OPACITY),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    PlayerPageActionButton(
                        systemName = if (showDetail && !isShowingPlaylist) "quote.bubble.fill" else "quote.bubble",
                        contentDescription = stringResource(R.string.player_action_lyrics),
                        isSelected = showDetail && !isShowingPlaylist,
                        enabled = lyricsAvailable,
                        onClick = {
                            if (showDetail && !isShowingPlaylist) {
                                showDetail = false
                            } else {
                                isShowingPlaylist = false
                                showDetail = true
                            }
                        },
                        iconSize = 22.dp,
                        pressedAlpha = 0.6f,
                    )
                    PlayerPageActionButton(
                        systemName = "list.bullet",
                        contentDescription = stringResource(R.string.player_action_queue),
                        isSelected = showDetail && isShowingPlaylist,
                        onClick = {
                            if (showDetail && isShowingPlaylist) {
                                showDetail = false
                            } else {
                                isShowingPlaylist = true
                                showDetail = true
                            }
                        },
                        iconSize = 22.dp,
                        iconWeight = FontWeight.SemiBold,
                        pressedAlpha = 0.6f,
                    )
                }
            }
        }
        AudioOutputButton(
            onClick = overlayHandler::showAudioOutput,
            modifier = Modifier.align(Alignment.BottomStart)
                .padding(start = actionEnd, bottom = actionBottom)
                .playerAdditiveBlend().alpha(PLAYER_ACTION_OPACITY),
        )
    }
}
