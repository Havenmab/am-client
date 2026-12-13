package com.ljyh.mei.ui.component.player.component.applemusic

import android.content.res.Configuration
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.MaterialTheme
import com.ljyh.mei.ui.component.sheet.LocalPlayerSheet
import com.ljyh.mei.ui.component.player.rememberPlayerSheetPresentation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.State
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.foundation.Image
import androidx.compose.ui.draw.alpha
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.graphics.Brush
import coil3.compose.AsyncImage
import com.ljyh.mei.ui.component.MotionArtwork
import com.ljyh.mei.ui.component.player.LocalPlayerArtwork
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.utils.appleArtworkEdge
import com.ljyh.mei.ui.component.player.LocalPlayerLyricsRequest
import com.ljyh.mei.ui.component.player.PlayerArtworkTransition
import com.ljyh.mei.ui.component.sheet.playerArtwork
import com.ljyh.mei.ui.component.sheet.PlayerArtworkGeometry
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.LayerOutsets
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.font.FontWeight
import androidx.media3.common.util.UnstableApi
import io.github.neoruaa.glasmio.glass.render.Backdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.LayerBackdrop
import io.github.neoruaa.glasmio.glass.render.backdrops.layerBackdrop
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.Capsule
import com.ljyh.mei.constants.MiniPlayerHeight
import com.ljyh.mei.constants.PlayerHorizontalPadding
import com.ljyh.mei.constants.ThumbnailCornerRadius
import com.ljyh.mei.ui.component.player.MiniPlayer
import com.ljyh.mei.ui.component.player.component.FluidBackground
import com.ljyh.mei.ui.component.player.component.LyricScreen
import com.ljyh.mei.ui.component.player.component.rememberLyricsAvailable
import io.github.zennmn.lyrickt.LyricTypography
import com.ljyh.mei.ui.component.player.component.LYRIC_TOOL_BUTTON_SIZE
import com.ljyh.mei.ui.component.player.component.KARAOKE_DRAG_WIDTH
import com.ljyh.mei.ui.component.player.component.PlayerControlsSection
import com.ljyh.mei.sing.KaraokeEnabledKey
import com.ljyh.mei.sing.KaraokeLevelKey
import com.ljyh.mei.utils.rememberPreference
import com.ljyh.mei.ui.component.player.component.PlayerLyricTools
import com.ljyh.mei.ui.component.player.component.playerAdditiveLayer
import com.ljyh.mei.ui.component.player.overlay.PlayerOverlayHandler
import com.ljyh.mei.ui.component.player.state.PlayerStateContainer
import com.ljyh.mei.ui.component.sheet.BottomSheet
import io.github.neoruaa.glasmio.scaffold.GlasmioBottomSheetState
import io.github.neoruaa.glasmio.scaffold.HorizontalSwipeDirection
import io.github.neoruaa.glasmio.glass.trackBackdropPosition
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

/** How far the sheet has to be open before the clip counts as on screen (dragging included). */
private const val WALLPAPER_OPEN_PROGRESS = 0.02f

internal enum class AppleMusicPlayerPage { Artwork, Lyrics, Queue }

@OptIn(UnstableApi::class)
@Composable
fun AppleMusicPlayer(
    state: GlasmioBottomSheetState,
    modifier: Modifier = Modifier,
    stateContainer: PlayerStateContainer,
    overlayHandler: PlayerOverlayHandler,
    collapsedBackdrop: Backdrop,
    playerBackgroundBackdrop: LayerBackdrop,
    playerContentBackdrop: LayerBackdrop,
    playerCoverBackdrop: LayerBackdrop,
    compactMiniPlayerProgress: State<Float>,
    miniPlayerVerticalOffset: () -> Dp,
) {
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current

    // --- Apple Music 特定状态 ---
    val lyricsRequest = LocalPlayerLyricsRequest.current
    var page by rememberSaveable {
        mutableStateOf(if (lyricsRequest?.value == true) AppleMusicPlayerPage.Lyrics else AppleMusicPlayerPage.Artwork)
    }
    val lyricsAvailable = rememberLyricsAvailable(stateContainer.playerConnection)
    LaunchedEffect(lyricsRequest?.value) {
        if (lyricsRequest?.value == true) {
            if (lyricsAvailable) page = AppleMusicPlayerPage.Lyrics
            lyricsRequest.value = false
        }
    }
    val showLyrics = page == AppleMusicPlayerPage.Lyrics
    var lyricToolsInteracting by remember { mutableStateOf(false) }
    // A track the source says has no lyrics closes the page on its own.
    LaunchedEffect(lyricsAvailable) {
        if (!lyricsAvailable && page == AppleMusicPlayerPage.Lyrics) page = AppleMusicPlayerPage.Artwork
    }
    // A phone in portrait shows a tall moving cover as a wallpaper behind the controls, as the
    // official player does; every other layout keeps the cover card.
    val playerMotion by stateContainer.playerConnection.service.currentMotionArtwork.collectAsStateWithLifecycle()
    val tallMotionWallpaper = configuration.orientation != Configuration.ORIENTATION_LANDSCAPE &&
        !rememberDeviceInfo().isTablet && playerMotion?.tallUrl != null && page == AppleMusicPlayerPage.Artwork
    val showQueue = page == AppleMusicPlayerPage.Queue
    val showDetail = page != AppleMusicPlayerPage.Artwork
    var lastDetailPage by rememberSaveable { mutableStateOf(AppleMusicPlayerPage.Lyrics) }
    var playerBoundsInRoot by remember { mutableStateOf<Rect?>(null) }
    var playerCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var albumTextCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var headerTextCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var albumRowCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var headerRowCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var queueHeaderPosition by remember { mutableStateOf<State<PlayerQueueHeaderPosition>?>(null) }
    val queueViewportHeight = remember {
        derivedStateOf { queueHeaderPosition?.value?.viewportHeight ?: 0f }
    }
    var albumTextSize by remember { mutableStateOf(IntSize.Zero) }
    var albumActionsSize by remember { mutableStateOf(IntSize.Zero) }
    var headerTextSize by remember { mutableStateOf(IntSize.Zero) }
    var queueHeaderTextHeightPx by remember { mutableIntStateOf(0) }
    var headerActionsSize by remember { mutableStateOf(IntSize.Zero) }

    LaunchedEffect(page) {
        if (showDetail) lastDetailPage = page
    }

    DisposableEffect(overlayHandler) {
        val openPlaylist: () -> Unit = { page = AppleMusicPlayerPage.Queue }
        overlayHandler.onShowPlaylist = openPlaylist
        onDispose {
            if (overlayHandler.onShowPlaylist === openPlaylist) overlayHandler.onShowPlaylist = null
        }
    }

    // --- 从状态容器获取数据 ---
    val sharedArtwork = LocalPlayerArtwork.current
    val mediaMetadata by stateContainer.mediaMetadata
    val isPlaying by stateContainer.isPlaying
    val playbackState by stateContainer.playbackState
    val isDragging by remember { derivedStateOf { stateContainer.isDragging } }
    val isLiked by stateContainer.isLiked
    val canLike by stateContainer.canLike
    val sheetLayers = LocalPlayerSheet.current
    val sheetPresentation = rememberPlayerSheetPresentation(state)
    val expandPlayer: () -> Unit = { sheetLayers?.expand() }
    val sheetExpanded by remember(state, sheetLayers) {
        derivedStateOf { state.isExpanded && sheetLayers?.isTransitioning != true }
    }
    val sheetContentVisible by remember(state, sheetLayers) {
        derivedStateOf { state.isContentVisible || sheetLayers?.isTransitioning == true }
    }
    // The wallpaper is on screen from the first pixel of the opening gesture, exactly like the official
    // burst: the panel itself rises, and the sheet clips its background content to the panel's rounded
    // bounds, so the clip grows with the panel and ends up full-bleed. It only switches off again when the
    // sheet is back to the collapsed capsule, where the mini player keeps showing its own small cover.
    val wallpaperShown by remember(state, sheetLayers, tallMotionWallpaper) {
        derivedStateOf {
            tallMotionWallpaper && (
                state.isExpanded || state.isDragging || state.isTransitioning ||
                    state.progress > WALLPAPER_OPEN_PROGRESS
                )
        }
    }
    // A very short fade so the first visible frame is not a hard cut.
    val wallpaperAlpha = remember { Animatable(0f) }
    LaunchedEffect(wallpaperShown) {
        if (wallpaperShown) wallpaperAlpha.animateTo(1f, tween(120)) else wallpaperAlpha.snapTo(0f)
    }

    // --- Apple Music 特定的 LaunchedEffect ---
    BackHandler(enabled = sheetExpanded && showDetail) {
        page = AppleMusicPlayerPage.Artwork
    }


    // --- Animation & Geometry Calculation ---
    val lyricAnimFraction = remember { Animatable(0f) }
    LaunchedEffect(showDetail, sheetExpanded) {
        // Keep the measured sheet endpoint stable while its shared artwork owns motion.
        if (sheetExpanded) {
            lyricAnimFraction.animateTo(
                if (showDetail) 1f else 0f,
                appleMusicLyricSpring(),
            )
        }
    }

    val queueEndpointSelected = if (showDetail) showQueue else lastDetailPage == AppleMusicPlayerPage.Queue
    val queueHeaderFraction = remember { Animatable(0f) }
    LaunchedEffect(queueEndpointSelected) {
        val target = if (queueEndpointSelected) 1f else 0f
        if (lyricAnimFraction.value == 0f) queueHeaderFraction.snapTo(target)
        else queueHeaderFraction.animateTo(target, appleMusicLyricSpring())
    }

    val albumInfoAlpha = remember { derivedStateOf { appleMusicAlbumInfoAlpha(lyricAnimFraction.value) } }
    val headerInfoAlpha = remember { derivedStateOf { appleMusicHeaderInfoAlpha(lyricAnimFraction.value) } }
    val albumInfoVisible by remember { derivedStateOf { albumInfoAlpha.value > 0f } }
    val headerInfoVisible by remember { derivedStateOf { headerInfoAlpha.value > 0f } }

    // Metadata travel follows the same reversible clock as the artwork.
    val lyricProgress = lyricAnimFraction.asState()
    val lyricVisibilityAlpha = remember { derivedStateOf { appleMusicLyricsAlpha(lyricAnimFraction.value) } }
    val albumInteractive by remember { derivedStateOf { lyricAnimFraction.value == 0f } }
    val headerInteractive by remember { derivedStateOf { lyricAnimFraction.value == 1f } }
    val queueHeaderSettled by remember { derivedStateOf { queueHeaderFraction.value == 1f } }
    val animateQueueEntryScroll by remember {
        derivedStateOf { lyricAnimFraction.value > 0f && queueHeaderFraction.value > 0f }
    }

    val animatedPlaybackCoverScale = rememberAppleMusicPlaybackScale(isPlaying, sheetExpanded)
    val currentPlaying = rememberUpdatedState(isPlaying)
    val currentExpanded = rememberUpdatedState(sheetExpanded)


    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .onGloballyPositioned { coordinates ->
                playerCoordinates = coordinates
                val bounds = coordinates.boundsInRoot()
                if (playerBoundsInRoot != bounds) playerBoundsInRoot = bounds
            },
    ) {
        val screenWidth = maxWidth
        val maxWidthPx = constraints.maxWidth.toFloat()
        val maxHeightPx = constraints.maxHeight.toFloat()

        // --- 响应式布局判断 ---
        val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val isCompactHeight = maxHeightPx < with(density) { 600.dp.toPx() }

        // --- 1. 定义关键尺寸参数 ---

        // B. Normal Expanded
        val statusBarTop = with(density) { WindowInsets.statusBars.getTop(this).toFloat() }
        val topSafeArea = (statusBarTop - (playerBoundsInRoot?.top ?: 0f)).coerceAtLeast(0f)

        val bottomControlsHeightDp = if (isCompactHeight || isLandscape) 220.dp else 300.dp
        val bottomControlsHeight = with(density) { bottomControlsHeightDp.toPx() }
        var controlsBaselineHeightPx by remember(screenWidth, maxHeightPx) { mutableFloatStateOf(0f) }
        var albumRowSize by remember { mutableStateOf(IntSize.Zero) }
        val isCompactControls = isCompactHeight || isLandscape
        val defaultControlGap = with(density) { AppleMusicDimensions.controlsGap.toPx() }
        val minimumControlGap = with(density) { AppleMusicDimensions.minimumControlsGap.toPx() }
        // A gap that adapts to this height must not chase its own sub-pixel measurement noise.
        val controlsBaselineHysteresisPx = with(density) { 4.dp.toPx() }
        val baselineControlsHeight = controlsBaselineHeightPx.takeIf { it > 0f } ?: bottomControlsHeight
        val albumInformationHeight = albumRowSize.height.takeIf { it > 0 }?.toFloat()
            ?: with(density) { 42.sp.toPx() }
        val showAlbumInfo = !isCompactHeight && !isLandscape
        val minTopMargin = with(density) { 16.dp.toPx() }
        val fmTopInset = 12.dp
        val artworkTopLimit = topSafeArea + with(density) {
            maxOf(fmTopInset, AppleMusicDimensions.handleTopInset +
                AppleMusicDimensions.handleHeight + AppleMusicDimensions.artworkHandleGap).toPx()
        }
        val preferredArtworkSize = (maxWidthPx - with(density) {
            AppleMusicDimensions.artworkInset.toPx() * 2f
        }).coerceAtLeast(0f)
        val metadataReservation = if (showAlbumInfo) albumInformationHeight + with(density) {
            AppleMusicDimensions.albumInfoBottomGap.toPx()
        } else 0f
        // The gap adapts to the space the controls may take, and their height contains that gap twice, so
        // the measurement below adds both back before the gap is derived from it again. Keeping the sum a
        // Float matters: rounding it to whole pixels made the block bounce by a pixel every frame
        // (2026-12-11: rail top oscillating 1316 <-> 1318 px).
        val controlGap = if (isCompactControls) minimumControlGap else appleMusicControlGap(
            preferredArtworkSize, artworkTopLimit,
            maxHeightPx - baselineControlsHeight - metadataReservation - minTopMargin,
            defaultControlGap, minimumControlGap,
        )
        val recoveredControlSpace = if (isCompactControls) 0f else (defaultControlGap - controlGap) * 2f
        val measuredControlsHeight = baselineControlsHeight - recoveredControlSpace
        val lyricToolGap = 8.dp
        val lyricControlsHeight = measuredControlsHeight + with(density) {
            (LYRIC_TOOL_BUTTON_SIZE + lyricToolGap).toPx()
        }
        // The lyrics give way as the controls slide in and take the space back when they leave.
        val lyricBottomObstruction by animateFloatAsState(
            if (stateContainer.controlsVisible) lyricControlsHeight else 0f,
            spring(stiffness = Spring.StiffnessMediumLow),
            label = "LyricBottomObstruction",
        )
        val albumTop = appleMusicAlbumInfoTop(
            maxHeightPx, measuredControlsHeight, albumInformationHeight,
            with(density) { AppleMusicDimensions.albumInfoBottomGap.toPx() }, topSafeArea,
        )
        val controlsShown = !showLyrics || stateContainer.controlsVisible
        val controlsFadeShift = animateFloatAsState(
            targetValue = if (controlsShown) 0f else 0.6f,
            animationSpec = appleMusicControlsFadeSpring(controlsShown),
            label = "LyricControlsFade",
        )
        // --- 动态计算封面大小 ---
        // Recover the existing bottom edge before changing the visible cover width.
        val normalPaddingH = with(density) { (PlayerHorizontalPadding + 24.dp).toPx() }
        val maxAvailableWidth = maxWidthPx - (normalPaddingH * 2)

        val availableVerticalSpace = maxHeightPx - bottomControlsHeight - topSafeArea - minTopMargin

        val previousSize = min(maxAvailableWidth, availableVerticalSpace.coerceAtLeast(0f)).coerceAtLeast(1f)

        val realAvailableHeight = (maxHeightPx - bottomControlsHeight - topSafeArea)
        val verticalBias = (realAvailableHeight - previousSize) / 2
        val previousTop = topSafeArea + verticalBias.coerceAtLeast(with(density) { fmTopInset.toPx() })

        val previousStart = (maxWidthPx - previousSize) / 2
        val normalBounds = appleMusicAlbumBounds(
            Rect(previousStart, previousTop, previousStart + previousSize,
                maxOf(previousTop + previousSize, artworkTopLimit + preferredArtworkSize)),
            viewportWidth = maxWidthPx,
            // Flamingo uses 15.dp outer padding plus 9.dp inner padding while playing.
            horizontalInset = with(density) { AppleMusicDimensions.artworkInset.toPx() },
            topLimit = artworkTopLimit,
            bottomLimit = if (showAlbumInfo) albumTop - minTopMargin
                else maxHeightPx - measuredControlsHeight - minTopMargin,
        )
        val normalSize = normalBounds.width

        // C. Header (Top Left Small)
        val headerSize = with(density) { AppleMusicDimensions.headerSize.toPx() }
        val headerTop = topSafeArea + with(density) { AppleMusicDimensions.headerTopInset.toPx() }
        val lyricViewportTop = headerTop + headerSize - with(density) { 2.dp.toPx() }
        val headerStart = with(density) { AppleMusicDimensions.headerInset.toPx() }
        val headerRadius = with(density) { AppleMusicDimensions.headerCorner.toPx() }
        val lyricHeaderBounds = Rect(headerStart, headerTop, headerStart + headerSize, headerTop + headerSize)
        // Keep layout reads in the consuming layer, including during cover crossfades.
        val queueTarget = {
            val position = queueHeaderPosition?.value ?: PlayerQueueHeaderPosition(0f, 0f)
            appleMusicQueueArtworkTarget(
                lyricHeaderBounds.translate(Offset(0f, position.top)),
                headerTop,
                headerTop + position.viewportHeight,
            )
        }
        val headerBounds = {
            androidx.compose.ui.geometry.lerp(
                lyricHeaderBounds, queueTarget().bounds, queueHeaderFraction.value,
            )
        }
        val headerArtworkOpacity = { 1f - (1f - queueTarget().opacity) * queueHeaderFraction.value }
        val artworkOpacity = { 1f - (1f - headerArtworkOpacity()) * lyricAnimFraction.value }
        val inlineHeaderVisible = showQueue && headerInteractive && queueHeaderSettled
        // Metadata hands off to the real row, not the artwork's clamped endpoint.
        val metadataHeaderTop = {
            headerTop + (queueHeaderPosition?.value?.top ?: 0f) * queueHeaderFraction.value
        }
        val infoRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val actionsGapPx = with(density) { 0.dp.toPx() }
        val albumInsetPx = with(density) { AppleMusicDimensions.albumInfoInset.toPx() }
        val headerTextLeft = headerStart + headerSize + with(density) { 12.dp.toPx() }
        val headerTextOrigin = {
            Offset(
                headerTextLeft + if (infoRtl) headerActionsSize.width + actionsGapPx else 0f,
                metadataHeaderTop() + (headerSize - headerTextSize.height) / 2f,
            )
        }
        val headerActionsOrigin = {
            Offset(
                if (infoRtl) headerTextLeft else maxWidthPx - headerStart - headerActionsSize.width,
                metadataHeaderTop() + (headerSize - headerActionsSize.height) / 2f,
            )
        }
        val albumTextOrigin = {
            if (showAlbumInfo) {
                Offset(albumInsetPx + if (infoRtl) albumActionsSize.width + actionsGapPx else 0f,
                    albumTop + (albumRowSize.height - albumTextSize.height) / 2f)
            } else headerTextOrigin()
        }
        val albumActionsOrigin = {
            if (showAlbumInfo) {
                Offset(if (infoRtl) albumInsetPx else maxWidthPx - albumInsetPx - albumActionsSize.width,
                    albumTop + (albumRowSize.height - albumActionsSize.height) / 2f)
            } else headerActionsOrigin()
        }
        val normalRadius = with(density) { 12.dp.toPx() }
        val normalShadow = with(density) { 16.dp.toPx() }
        // Keep image measurement stable; only layer properties observe animation frames.
        val artworkLayoutSize = normalSize.roundToInt().coerceAtLeast(1)
        val artworkFrame = {
            appleMusicArtworkFrame(
                normalBounds, headerBounds(), normalRadius, headerRadius, normalShadow,
                if (currentExpanded.value) animatedPlaybackCoverScale.value else if (currentPlaying.value) 1f else 0.75f,
                lyricAnimFraction.value,
            )
        }

        val coverUrl = mediaMetadata?.coverUrl
        // --- 3. UI Structure ---
        BottomSheet(
            state = state,
            modifier = Modifier.fillMaxSize(),
            collapsedDragOffset = miniPlayerVerticalOffset,
            collapsedDragHeight = MiniPlayerHeight,
            transitionBackdrop = collapsedBackdrop,
            onDismiss = {
                stateContainer.playerConnection.player.stop()
                stateContainer.playerConnection.player.clearMediaItems()
            },
            onHorizontalSwipe = if (sheetPresentation.isCollapsed) null else { direction ->
                if (!sheetExpanded) {
                    when (direction) {
                        HorizontalSwipeDirection.Left -> stateContainer.playerConnection.seekToNext()
                        HorizontalSwipeDirection.Right -> stateContainer.playerConnection.seekToPrevious()
                    }
                }
            },
            backgroundContent = {
                Box(Modifier.fillMaxSize()) {
                    FluidBackground(
                        imageUrl = coverUrl,
                        trackRef = mediaMetadata?.trackRef,
                        beatMeter = stateContainer.playerConnection.service.beatMeter,
                        isPlaying = isPlaying,
                        alpha = 1f,
                        backdrop = playerBackgroundBackdrop,
                        behindLyrics = showLyrics,
                    )
                    // Only after the sheet has finished expanding: during the expand gesture the cover card
                    // is the only artwork on screen, so the two can never be visible at the same time.
                    if (wallpaperShown) {
                        // The clip fills the player; its lower part is erased by a vertical gradient so the
                        // player's own background (the fluid background drawn above) shows through. No black
                        // plate and no mirrored echo — the simple treatment the user asked for.
                        val still = playerMotion?.tallPreviewUrl ?: coverUrl?.appleArtworkEdge(1600)
                        Box(
                            Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    alpha = wallpaperAlpha.value
                                    compositingStrategy = CompositingStrategy.Offscreen
                                }
                        ) {
                            still?.let { url ->
                                AsyncImage(
                                    model = url,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            // The still frame stays underneath until the clip's first frame is drawn.
                            MotionArtwork(playerMotion?.tallUrl, Modifier.fillMaxSize())
                            // Bottom fade: opaque clip on top, fully erased below ~90% so the player's own
                            // background takes over where the title and the controls sit.
                            Box(
                                Modifier.fillMaxSize().drawWithContent {
                                    drawContent()
                                    drawRect(
                                        brush = Brush.verticalGradient(
                                            0f to Color.Black,
                                            0.45f to Color.Black,
                                            0.9f to Color.Transparent,
                                            1f to Color.Transparent,
                                        ),
                                        blendMode = BlendMode.DstIn,
                                    )
                                }
                            )
                        }
                    }
                }
            },
            collapsedContent = { gestures ->
                MiniPlayer(
                    // The mini player has no progress indicator, so it does not
                    // need to subscribe to the expanded player's position clock.
                    position = 0L,
                    duration = 0L,
                    backdrop = collapsedBackdrop,
                    compactProgress = compactMiniPlayerProgress,
                    gestureModifier = gestures,
                    onClick = expandPlayer,
                )
            }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer()
                    .layerBackdrop(playerContentBackdrop)
                    .trackBackdropPosition(playerContentBackdrop),
            ) {

                Box(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = with(density) { topSafeArea.toDp() } + AppleMusicDimensions.handleTopInset)
                        .size(width = 58.dp, height = AppleMusicDimensions.handleHeight)
                        .playerAdditiveBlend()
                        .background(
                            Color.White.copy(alpha = 0.3f),
                            Capsule(),
                        ),
                )

                var progressTrackTopInRoot by remember(screenWidth, maxHeightPx) { mutableStateOf<Float?>(null) }
                val lyricEntryTranslationY = {
                    if (showAlbumInfo) {
                        appleMusicLyricsTranslationY(
                            lyricProgress.value, albumTop + albumRowSize.height, lyricViewportTop,
                        )
                    } else 0f
                }

                // Lyrics and queue share the same artwork, header and playback controls.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .layout { measurable, constraints ->
                            val placeable = measurable.measure(constraints)
                            layout(placeable.width, placeable.height) {
                                // Premeasure the resident host, but remove hidden input targets.
                                if (showDetail || lyricVisibilityAlpha.value > 0f) placeable.place(0, 0)
                            }
                        }
                        .playerContentFade(lyricVisibilityAlpha)
                        .then(if (showDetail && sheetExpanded) Modifier else Modifier.clearAndSetSemantics { }),
                ) {
                    Box(Modifier.fillMaxSize()) {
                        AppleMusicDetailPages(
                            queueSelected = if (showDetail) showQueue else lastDetailPage == AppleMusicPlayerPage.Queue,
                            active = showDetail && sheetContentVisible,
                            animate = showDetail && headerInteractive,
                            preloadQueue = sheetExpanded,
                            modifier = Modifier.fillMaxSize(),
                            queue = { active ->
                                val queueBottom = progressTrackTopInRoot
                                    ?.minus(playerBoundsInRoot?.top ?: 0f)
                                    ?: (maxHeightPx - measuredControlsHeight)
                                Box(
                                    Modifier.fillMaxWidth()
                                        .absoluteOffset(y = with(density) { headerTop.toDp() })
                                        .playerQueueViewport(with(density) {
                                            (queueBottom - headerTop).coerceAtLeast(0f).toDp()
                                        }),
                                ) {
                                    PlayerQueuePage(
                                        playerConnection = stateContainer.playerConnection,
                                        active = active,
                                        selected = showQueue,
                                        animateEntryScroll = animateQueueEntryScroll,
                                        currentHeaderTextTop = if (queueHeaderTextHeightPx > 0) {
                                            ((headerSize - queueHeaderTextHeightPx) / 2f).coerceAtLeast(0f)
                                        } else 0f,
                                        indication = null,
                                        horizontalPadding = AppleMusicDimensions.headerInset,
                                        bottomContentPadding = with(density) {
                                            val height = (queueBottom - headerTop).coerceAtLeast(0f)
                                            val fade = appleMusicLyricsControlsFadeRange(
                                                viewportHeight = maxHeightPx - headerTop,
                                                shift = 0f,
                                                translationY = 0f,
                                                controlsTop = height,
                                            )
                                            (height - fade.start).coerceAtLeast(0f).toDp()
                                        },
                                        onHeaderPositionChanged = { position ->
                                            queueHeaderPosition = position
                                        },
                                        currentHeader = { headerFade ->
                                            val titleDirection = LocalLayoutDirection.current
                                            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                                Row(
                                                    Modifier.fillMaxWidth().height(AppleMusicDimensions.headerSize),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                ) {
                                                    // The resident artwork draws over this slot; the list owns gestures.
                                                    Spacer(Modifier.size(AppleMusicDimensions.headerSize).clickable {
                                                        page = AppleMusicPlayerPage.Artwork
                                                    })
                                                    Spacer(Modifier.width(12.dp))
                                                    mediaMetadata?.let { metadata ->
                                                        CompositionLocalProvider(LocalLayoutDirection provides titleDirection) {
                                                            Title(
                                                                title = metadata.title,
                                                                subTitle = metadata.artists.joinToString { it.name },
                                                                isLiked = isLiked,
                                                                showLikeButton = canLike,
                                                                onLikeClick = { stateContainer.playerViewModel.like(metadata) },
                                                                onMoreClick = { overlayHandler.showMoreAction() },
                                                                onTitleClick = {
                                                                    overlayHandler.showAlbumArtist(
                                                                        metadata.album, metadata.artists, metadata.coverUrl,
                                                                        anchorBounds = playerMetadataAnchorBounds(headerTextCoordinates, headerRowCoordinates),
                                                                        trackRef = metadata.trackRef,
                                                                    )
                                                                },
                                                                enabled = active && inlineHeaderVisible,
                                                                marqueeEdgeWidth = AppleMusicDimensions.headerMarqueeEdgeWidth,
                                                                marqueeEnabled = active && inlineHeaderVisible,
                                                                titleStyle = MaterialTheme.typography.titleMedium.copy(
                                                                    fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold,
                                                                ),
                                                                subTitleStyle = MaterialTheme.typography.bodyMedium.copy(
                                                                    fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal,
                                                                ),
                                                                needShadow = false,
                                                                onTextSizeChanged = { queueHeaderTextHeightPx = it.height },
                                                                onTextPositioned = { if (inlineHeaderVisible) headerTextCoordinates = it },
                                                                onRowPositioned = { if (inlineHeaderVisible) headerRowCoordinates = it },
                                                                textModifier = headerFade,
                                                                actionsModifier = headerFade,
                                                                modifier = Modifier.weight(1f)
                                                                    .graphicsLayer { alpha = if (inlineHeaderVisible) 1f else 0f }
                                                                    .then(if (inlineHeaderVisible) Modifier else Modifier.clearAndSetSemantics { }),
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        controlsFadeRange = { listHeight ->
                                            appleMusicLyricsControlsFadeRange(
                                                viewportHeight = maxHeightPx - headerTop,
                                                shift = controlsFadeShift.value,
                                                translationY = lyricEntryTranslationY(),
                                                controlsTop = listHeight,
                                            )
                                        },
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer { translationY = lyricEntryTranslationY() },
                                    )
                                }
                            },
                            lyrics = { active ->
                                LyricScreen(
                                    playerConnection = stateContainer.playerConnection,
                                    active = active,
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(top = with(density) { lyricViewportTop.toDp() }),
                                    seekPreviewMs = stateContainer.seekPreviewMs,
                                    // The controls cover the bottom of the lyrics only while they are
                                    // shown; hidden, the lyrics run to the bottom of the screen.
                                    bottomObstructionPx = lyricBottomObstruction,
                                    typography = LyricTypography(
                                        leftContentInsetDp = AppleMusicDimensions.lyricTextInset.value,
                                        rightContentInsetDp = AppleMusicDimensions.lyricTextInset.value,
                                    ),
                                    controlsVisible = stateContainer.controlsVisible,
                                    onToggleControls = { stateContainer.controlsVisible = it },
                                    controlsTapContainer = { playerCoordinates },
                                    controlsHeightPx = lyricControlsHeight,
                                    controlsAutoHideBlocked =
                                        stateContainer.qualityMenuVisible || lyricToolsInteracting,
                                )
                            },
                        )
                    }
                }


                // Metadata endpoints remain resident while the queue owns its interactive row.
                mediaMetadata?.let { metadata ->
                    if (showAlbumInfo) {
                        val albumTitleStyle = MaterialTheme.typography.titleMedium.copy(
                            fontSize = 18.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold,
                        )
                        val albumArtistStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontSize = 17.sp, lineHeight = 21.sp, fontWeight = FontWeight.Normal,
                        )
                        // Anchor the row independently of fallback-font text height, like the lyric header.
                        val albumInfoHeight = with(density) {
                            maxOf(
                                albumTitleStyle.lineHeight.toDp() + albumArtistStyle.lineHeight.toDp(),
                                albumActionsSize.height.toDp(),
                            )
                        }
                        Box(
                            modifier = Modifier
                                .align(AbsoluteAlignment.TopLeft)
                                .absoluteOffset { IntOffset(albumInsetPx.roundToInt(), albumTop.roundToInt()) }
                                .width(screenWidth - AppleMusicDimensions.albumInfoInset * 2)
                                .height(albumInfoHeight)
                                .onSizeChanged { albumRowSize = it }
                                .playerInfoVisibility(albumInfoVisible),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Title(
                                title = metadata.title,
                                subTitle = metadata.artists.joinToString { it.name },
                                isLiked = isLiked,
                                showLikeButton = canLike,
                                onLikeClick = { stateContainer.playerViewModel.like(metadata) },
                                onMoreClick = { overlayHandler.showMoreAction() },
                                onTitleClick = {
                                    overlayHandler.showAlbumArtist(
                                        metadata.album,
                                        metadata.artists,
                                        metadata.coverUrl,
                                        anchorBounds = playerMetadataAnchorBounds(albumTextCoordinates, albumRowCoordinates),
                                        trackRef = metadata.trackRef,
                                    )
                                },
                                enabled = sheetExpanded && !showDetail && albumInteractive,
                                marqueeEnabled = sheetExpanded && albumInfoVisible,
                                titleStyle = albumTitleStyle,
                                subTitleStyle = albumArtistStyle,
                                needShadow = false,
                                onTextSizeChanged = { albumTextSize = it },
                                onTextPositioned = { albumTextCoordinates = it },
                                onRowPositioned = { albumRowCoordinates = it },
                                onActionsSizeChanged = { albumActionsSize = it },
                                textModifier = Modifier.playerInfoMotion(
                                    albumInfoAlpha, lyricProgress, albumTextOrigin, headerTextOrigin, true,
                                    layerOutsets = if (infoRtl) {
                                        LayerOutsets(right = AppleMusicDimensions.albumMarqueeEdgeWidth)
                                    } else LayerOutsets(left = AppleMusicDimensions.albumMarqueeEdgeWidth),
                                ),
                                actionsModifier = Modifier.playerInfoMotion(
                                    albumInfoAlpha, lyricProgress, albumActionsOrigin, headerActionsOrigin, true,
                                ),
                                modifier = Modifier.wrapContentHeight(unbounded = true),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .align(AbsoluteAlignment.TopLeft)
                            .absoluteOffset { IntOffset(headerTextLeft.roundToInt(), headerTop.roundToInt()) }
                            .width(screenWidth - with(density) { headerTextLeft.toDp() } - AppleMusicDimensions.headerInset)
                            .height(AppleMusicDimensions.headerSize)
                            .playerInfoVisibility(headerInfoVisible && !inlineHeaderVisible)
                            .graphicsLayer { alpha = headerArtworkOpacity() },
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Title(
                            title = metadata.title,
                            subTitle = metadata.artists.joinToString { it.name },
                            isLiked = isLiked,
                            showLikeButton = canLike,
                            onLikeClick = { stateContainer.playerViewModel.like(metadata) },
                            onMoreClick = { overlayHandler.showMoreAction() },
                            onTitleClick = {
                                overlayHandler.showAlbumArtist(
                                    metadata.album,
                                    metadata.artists,
                                    metadata.coverUrl,
                                    anchorBounds = playerMetadataAnchorBounds(headerTextCoordinates, headerRowCoordinates),
                                    trackRef = metadata.trackRef,
                                )
                            },
                            enabled = sheetExpanded && showDetail && headerInteractive && !showQueue,
                            marqueeEdgeWidth = AppleMusicDimensions.headerMarqueeEdgeWidth,
                            marqueeEnabled = sheetExpanded && headerInfoVisible,
                            titleStyle = MaterialTheme.typography.titleMedium.copy(
                                fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold,
                            ),
                            subTitleStyle = MaterialTheme.typography.bodyMedium.copy(
                                fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal,
                            ),
                            needShadow = false,
                            onTextSizeChanged = { headerTextSize = it },
                            onTextPositioned = { if (!inlineHeaderVisible) headerTextCoordinates = it },
                            onRowPositioned = { if (!inlineHeaderVisible) headerRowCoordinates = it },
                            onActionsSizeChanged = { headerActionsSize = it },
                            textModifier = Modifier.playerInfoMotion(
                                headerInfoAlpha, lyricProgress, albumTextOrigin, headerTextOrigin, false,
                                placementOrigin = {
                                    Offset(headerTextOrigin().x, headerTop + (headerSize - headerTextSize.height) / 2f)
                                },
                                layerOutsets = if (infoRtl) {
                                    LayerOutsets(right = AppleMusicDimensions.headerMarqueeEdgeWidth)
                                } else LayerOutsets(left = AppleMusicDimensions.headerMarqueeEdgeWidth),
                            ),
                            actionsModifier = Modifier.playerInfoMotion(
                                headerInfoAlpha, lyricProgress, albumActionsOrigin, headerActionsOrigin, false,
                                placementOrigin = {
                                    Offset(headerActionsOrigin().x, headerTop + (headerSize - headerActionsSize.height) / 2f)
                                },
                            ),
                            modifier = Modifier.wrapContentHeight(unbounded = true),
                        )
                    }
                }

                Column(
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Horizontal)),
                ) {
                    AnimatedVisibility(
                        visible = controlsShown,
                        enter = slideInVertically { it },
                        exit = slideOutVertically { it },
                    ) {
                        val controlsAlpha = transition.animateFloat(
                            transitionSpec = { spring(stiffness = Spring.StiffnessMediumLow) },
                            label = "PlayerControlsOpacity",
                        ) {
                            if (it == EnterExitState.Visible) 1f else 0f
                        }
                        DisposableEffect(Unit) {
                            onDispose { progressTrackTopInRoot = null }
                        }
                        Column(Modifier.playerContentFade(controlsAlpha)) {
                            if (showLyrics) {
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
                                    // Measure the playback controls first so the tools can grow into the lyrics.
                                    modifier = Modifier.weight(1f, fill = false).fillMaxWidth()
                                        .padding(
                                            start = AppleMusicDimensions.progressInset,
                                            end = AppleMusicDimensions.progressInset -
                                                (KARAOKE_DRAG_WIDTH - LYRIC_TOOL_BUTTON_SIZE) / 2,
                                            bottom = lyricToolGap,
                                        ),
                                    onInteractionChanged = { lyricToolsInteracting = it },
                                )
                            }
                            PlayerControlsSection(
                                position = { stateContainer.sliderPosition.toLong() },
                                duration = { stateContainer.duration },
                                isPlaying = isPlaying,
                                playbackState = playbackState,
                                playerConnection = stateContainer.playerConnection,
                                lyricsVisible = showLyrics,
                                queueVisible = showQueue,
                                onLyricClick = {
                                    page = if (showLyrics) AppleMusicPlayerPage.Artwork else AppleMusicPlayerPage.Lyrics
                                },
                                onPlaylistClick = {
                                    if (showQueue) page = AppleMusicPlayerPage.Artwork
                                    else overlayHandler.showPlaylist()
                                },
                                onSleepTimerClick = { overlayHandler.showSleepTimer() },
                                onAddToPlaylistClick = {
                                    mediaMetadata?.let { overlayHandler.showAddToPlaylist(it) }
                                },
                                onDownloadClick = {
                                    overlayHandler.handleMoreAction(com.ljyh.mei.ui.model.MoreAction.DOWNLOAD)
                                },
                                onMoreClick = { overlayHandler.showMoreAction() },
                                modifier = Modifier.onSizeChanged { measured ->
                                    val next = measured.height + recoveredControlSpace
                                    val heightChange = kotlin.math.abs(next - controlsBaselineHeightPx)
                                    if (heightChange > controlsBaselineHysteresisPx) {
                                        controlsBaselineHeightPx = next
                                    }
                                },
                                isCompact = isCompactControls,
                                controlSpacing = with(density) { controlGap.toDp() },
                                onProgressTrackTopChanged = { progressTrackTopInRoot = it },
                                onQualityMenuVisibilityChanged = { stateContainer.qualityMenuVisible = it },
                                onSeekPreviewChanged = { stateContainer.seekPreviewMs = it },
                            )
                        }
                    }
                }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer()
                    .drawWithContent {
                        // Release the viewport continuously while artwork flies back to the album.
                        val clipProgress = lyricAnimFraction.value * queueHeaderFraction.value
                        val bottom = size.height + (headerTop + queueViewportHeight.value - size.height) * clipProgress
                        clipRect(top = headerTop * clipProgress, bottom = bottom.coerceAtLeast(headerTop * clipProgress)) {
                            this@drawWithContent.drawContent()
                        }
                    }
                    .layerBackdrop(playerCoverBackdrop)
                    .trackBackdropPosition(playerCoverBackdrop),
            ) {
                PlayerArtworkTransition(
                    coverUrl = coverUrl,
                    contentDescription = "Cover",
                    transitionSpec = { appleMusicArtworkTransition() },
                    modifier = Modifier
                        .playerArtworkMotion(artworkFrame)
                        .size(with(density) { artworkLayoutSize.toDp() })
                        .playerArtwork(
                            // While the clip is on screen the sheet's shared artwork layer must not draw the
                            // card at all (it would paint the cover and its placeholder over the clip during
                            // the whole transition). With sharing off its overlay skips every layer; the mini
                            // player draws its own thumbnail instead, which is what it does when collapsed.
                            shared = !wallpaperShown,
                            // The shared overlay fills this colour at the card's rect; with the wallpaper up
                            // that would be a translucent light square over the clip.
                            backgroundColor =
                                if (wallpaperShown) Color.Transparent
                                else MaterialTheme.colorScheme.surfaceVariant,
                            geometry = {
                                PlayerArtworkGeometry(
                                    artworkFrame().bounds,
                                    IntSize(artworkLayoutSize, artworkLayoutSize),
                                    // The wallpaper replaces the card while it is shown, and the sheet's
                                    // shared overlay draws that card, so it is faded out as well.
                                    opacity = if (wallpaperShown) 0f else artworkOpacity(),
                                    clipBounds = if (queueHeaderFraction.value > 0f) {
                                        val clipProgress = lyricAnimFraction.value * queueHeaderFraction.value
                                        Rect(
                                            0f, headerTop * clipProgress, maxWidthPx,
                                            maxHeightPx + (headerTop + queueViewportHeight.value - maxHeightPx) * clipProgress,
                                        )
                                    } else null,
                                )
                            },
                            cornerRadius = {
                                val frame = artworkFrame()
                                with(density) { (frame.cornerRadius * artworkLayoutSize / frame.bounds.width.coerceAtLeast(1f)).toDp() }
                            },
                            shadowElevation = {
                                if (wallpaperShown) 0.dp else {
                                    val frame = artworkFrame()
                                    with(density) {
                                        (frame.shadowElevation * artworkLayoutSize /
                                            frame.bounds.width.coerceAtLeast(1f)).toDp()
                                    }
                                }
                            },
                        )
                        // The appearance layer owns the card's native shadow; it sits outside the faded
                        // content, so it takes the same switch as the card itself.
                        .playerArtworkAppearance(artworkFrame) {
                            if (wallpaperShown) 0f else artworkOpacity()
                        }
                        .then(
                            if (sheetExpanded && !inlineHeaderVisible) Modifier.clickable {
                                page = if (showDetail) AppleMusicPlayerPage.Artwork else AppleMusicPlayerPage.Lyrics
                            }
                            else Modifier.clearAndSetSemantics { },
                        )
                        // The wallpaper replaces the card while it is shown. The background lives outside
                        // the faded content (alpha below only fades the inner drawing), so it has to be
                        // dropped here as well or it stays as a grey rounded square over the clip.
                        .background(
                            if (wallpaperShown) Color.Transparent
                            else MaterialTheme.colorScheme.surfaceVariant
                        )
                        // The wallpaper replaces the card only once the sheet has settled, so the card is
                        // fully visible during the expand gesture and disappears in the same frame the
                        // wallpaper fades in.
                        .then(if (wallpaperShown) Modifier.alpha(0f) else Modifier)
                ) { currentCoverUrl ->
                    Box(Modifier.fillMaxSize()) {
                        if (currentCoverUrl != null) {
                            val retainedPainter = remember(currentCoverUrl) {
                                sharedArtwork?.takeIf { it.first == currentCoverUrl }?.second
                            }
                            val painter = sharedArtwork?.takeIf { it.first == currentCoverUrl }?.second
                                ?: retainedPainter
                            if (painter != null) Image(
                                painter = painter,
                                contentDescription = "Cover",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }
}

/** Fade the native shadow itself, without a fading ancestor cropping it to image bounds. */
internal fun Modifier.playerArtworkAppearance(
    frame: () -> AppleMusicArtworkFrame,
    opacity: () -> Float,
): Modifier {
    var cachedShadowHalfPx = Int.MIN_VALUE
    var cachedShadowShape: Shape = RectangleShape
    val artworkOutline = Path()
    var cachedClipHalfPx = Int.MIN_VALUE
    var cachedClipSize = Size.Unspecified
    var cachedClipDirection: LayoutDirection? = null
    return graphicsLayer {
        val current = frame()
        val scale = (current.bounds.width / size.width.coerceAtLeast(1f)).coerceAtLeast(0.001f)
        alpha = opacity()
        shadowElevation = current.shadowElevation / scale
        val cornerPx = (current.cornerRadius / scale).coerceAtLeast(0f)
        val halfPx = (cornerPx * 2f).roundToInt()
        if (halfPx != cachedShadowHalfPx) {
            cachedShadowHalfPx = halfPx
            // Analytic hardware outline avoids per-frame 1172x1511 SW shadow path uploads.
            cachedShadowShape = RoundedCornerShape(halfPx * 0.5f)
        }
        shape = cachedShadowShape
        clip = false
    }.drawWithContent {
        val current = frame()
        val scale = (current.bounds.width / size.width.coerceAtLeast(1f)).coerceAtLeast(0.001f)
        val cornerPx = (current.cornerRadius / scale).coerceAtLeast(0f)
        val halfPx = (cornerPx * 2f).roundToInt()
        if (cachedClipHalfPx != halfPx ||
            cachedClipSize != size ||
            cachedClipDirection != layoutDirection
        ) {
            val next = ContinuousRoundedRectangle(halfPx * 0.5f)
            artworkOutline.rewind()
            when (val outline = next.createOutline(size, layoutDirection, this)) {
                is Outline.Rectangle -> artworkOutline.addRect(outline.rect)
                is Outline.Rounded -> artworkOutline.addRoundRect(outline.roundRect)
                is Outline.Generic -> artworkOutline.addPath(outline.path)
            }
            cachedClipHalfPx = halfPx
            cachedClipSize = size
            cachedClipDirection = layoutDirection
        }
        // A single contour avoids seams between independently rasterized clips.
        clipPath(artworkOutline) {
            this@drawWithContent.drawContent()
        }
    }
}

/** Keep expensive page state alive; only the selected page owns input and clocks. */
@Composable
internal fun AppleMusicDetailPages(
    queueSelected: Boolean,
    active: Boolean,
    animate: Boolean,
    preloadQueue: Boolean,
    modifier: Modifier = Modifier,
    lyrics: @Composable (active: Boolean) -> Unit,
    queue: @Composable (active: Boolean) -> Unit,
) {
    var queuePrepared by remember { mutableStateOf(false) }
    LaunchedEffect(preloadQueue) {
        if (preloadQueue && !queuePrepared) {
            // Defer hidden queue composition until well after the sheet expansion settles.
            delay(750L)
            withFrameNanos { }
            queuePrepared = true
        }
    }
    LaunchedEffect(queueSelected) {
        if (queueSelected) queuePrepared = true
    }
    val queueOpacity = remember { Animatable(if (queueSelected) 1f else 0f) }
    val lyricOpacity = remember { Animatable(if (queueSelected) 0f else 1f) }
    LaunchedEffect(queueSelected, animate) {
        val incoming = if (queueSelected) queueOpacity else lyricOpacity
        val outgoing = if (queueSelected) lyricOpacity else queueOpacity
        if (animate) {
            // The fades overlap during 50..250ms within one 300ms switch.
            coroutineScope {
                launch {
                    if (outgoing.value > 0f) outgoing.animateTo(0f, tween(250))
                }
                launch {
                    if (incoming.value < 1f) {
                        incoming.animateTo(1f, tween(250, delayMillis = 50))
                    }
                }
            }
        } else {
            outgoing.snapTo(0f)
            incoming.snapTo(1f)
        }
    }
    // Non-animated destinations must render the selected page in this composition,
    // before the effect synchronizes the animation clocks for subsequent switches.
    val selectedLyricOpacity = rememberUpdatedState(if (queueSelected) 0f else 1f)
    val selectedQueueOpacity = rememberUpdatedState(if (queueSelected) 1f else 0f)
    Box(modifier) {
        val lyricsActive = active && !queueSelected
        Box(Modifier.fillMaxSize().playerDetailPage(if (animate) lyricOpacity.asState() else selectedLyricOpacity, lyricsActive)) {
            lyrics(lyricsActive)
        }
        if (queuePrepared || queueSelected) {
            val queueActive = active && queueSelected
            Box(Modifier.fillMaxSize().playerDetailPage(if (animate) queueOpacity.asState() else selectedQueueOpacity, queueActive)) {
                queue(queueActive)
            }
        }
    }
}

@Composable
private fun Modifier.playerDetailPage(opacity: State<Float>, active: Boolean): Modifier {
    val visible = remember(opacity) { derivedStateOf { opacity.value > 0f } }
    return layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            if (visible.value) placeable.place(0, 0)
        }
    }
        .graphicsLayer {
            alpha = opacity.value
            // One progress keeps fade and scale continuous when the switch reverses.
            val scale = 0.92f + 0.08f * alpha
            scaleX = scale
            scaleY = scale
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }
        .then(if (active) Modifier else Modifier.clearAndSetSemantics { })
        .pointerInput(active) {
            // Consume inactive-page gestures, including empty space, until its
            // fade finishes. Keep draw order stable when a fade reverses.
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (!active) event.changes.forEach { it.consume() }
                }
            }
        }
}

internal fun Modifier.playerQueueViewport(height: Dp): Modifier =
    // The resident host can pass a full-height minimum. Release it before measuring
    // the queue, keep the viewport top-aligned, and clip before translating content.
    wrapContentHeight(align = Alignment.Top, unbounded = true)
        .height(height)
        .clipToBounds()

internal fun Modifier.playerArtworkMotion(
    frame: () -> AppleMusicArtworkFrame,
): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, placeable.height) {
        // Keep placement subscribed across cover transitions, and let layer-only
        // updates observe the live frame instead of retaining a placement snapshot.
        frame()
        placeable.placeWithLayer(0, 0) {
            val current = frame()
            transformOrigin = TransformOrigin(0f, 0f)
            translationX = current.bounds.left
            translationY = current.bounds.top
            scaleX = current.bounds.width / size.width.coerceAtLeast(1f)
            scaleY = current.bounds.height / size.height.coerceAtLeast(1f)
        }
    }
}

internal fun Modifier.playerContentFade(alpha: State<Float>): Modifier = graphicsLayer {
    this.alpha = alpha.value
    // Keep descendant blending connected to the background during the fade.
    compositingStrategy = CompositingStrategy.ModulateAlpha
}

internal fun Modifier.playerAdditiveBlend(): Modifier = playerAdditiveLayer()

/** Unplace hidden endpoints without changing their measured geometry. */
private fun Modifier.playerInfoVisibility(visible: Boolean): Modifier =
    layout { measurable, constraints ->
        val placeable = measurable.measure(constraints)
        layout(placeable.width, placeable.height) {
            if (visible) placeable.place(0, 0)
        }
    }.then(if (visible) Modifier else Modifier.clearAndSetSemantics { })

internal fun Modifier.playerInfoMotion(
    opacity: State<Float>,
    progress: State<Float>,
    albumOrigin: () -> Offset,
    headerOrigin: () -> Offset,
    fromAlbum: Boolean,
    layerOutsets: LayerOutsets = LayerOutsets.Zero,
    placementOrigin: (() -> Offset)? = null,
): Modifier = playerAdditiveLayer(
    opacity = { opacity.value },
    translation = {
        val album = albumOrigin()
        val header = headerOrigin()
        appleMusicInfoOffset(
            album, header, progress.value, fromAlbum,
            placementOrigin = placementOrigin?.invoke() ?: if (fromAlbum) album else header,
        )
    },
    // Include the leading marquee fade in the offscreen buffer.
    layerOutsets = if (layerOutsets == LayerOutsets.Zero) null else { _ -> layerOutsets },
)
