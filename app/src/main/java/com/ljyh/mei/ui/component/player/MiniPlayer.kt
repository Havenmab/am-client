package com.ljyh.mei.ui.component.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.drawWithContent
import com.ljyh.mei.ui.component.sheet.LocalPlayerSheet
import com.ljyh.mei.ui.component.sheet.recordPlayerContent
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.sp
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import io.github.neoruaa.glasmio.glass.render.Backdrop
import coil3.compose.AsyncImagePainter
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.Capsule
import com.ljyh.mei.R
import com.ljyh.mei.constants.BottomBarHorizontalPadding
import com.ljyh.mei.constants.MiniPlayerHeight
import com.ljyh.mei.constants.MiniPlayerInlineHeight
import com.ljyh.mei.constants.MiniPlayerInlineHorizontalPadding
import com.ljyh.mei.constants.MiniPlayerInlineVerticalTravel
import com.ljyh.mei.constants.MiniPlayerArtworkCornerRadius
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.extensions.togglePlayPause
import com.ljyh.mei.ui.component.player.component.applemusic.AppleMusicPlayPauseMotionContent
import com.ljyh.mei.ui.component.player.component.applemusic.AppleMusicSkipIcon
import com.ljyh.mei.ui.component.player.component.applemusic.AppleMusicMarqueeText
import com.ljyh.mei.ui.component.player.component.applemusic.playbackControlSymbol
import io.github.neoruaa.glasmio.glass.GlassSurface
import io.github.neoruaa.glasmio.glass.GlassSurfaceStyle
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.core.defaultGlassColors
import com.ljyh.mei.ui.local.LocalPlayerConnection
import com.ljyh.mei.ui.theme.LocalAccentSeedColor
import com.ljyh.mei.ui.theme.MusicTheme
import com.ljyh.mei.ui.component.sheet.LocalMiniPlayerAccessoryLayout
import com.ljyh.mei.ui.component.sheet.LocalMiniPlayerChromeHint
import com.ljyh.mei.ui.component.sheet.LocalMiniPlayerChromeMotion
import com.ljyh.mei.ui.component.sheet.MiniPlayerChromeHint
import com.ljyh.mei.ui.component.sheet.MiniPlayerAccessoryLayout
import io.github.neoruaa.glasmio.scaffold.glasmioNavigationScrollHint
import io.github.neoruaa.glasmio.scaffold.glasmioAdaptiveContent
import kotlin.math.roundToInt

internal data class MiniPlayerActions(
    val onClick: (() -> Unit)? = null,
    val onMoreClick: (() -> Unit)? = null,
    val onLyricsClick: (() -> Unit)? = null,
    val onQueueClick: (() -> Unit)? = null,
)

internal val LocalMiniPlayerAppearance = staticCompositionLocalOf<Boolean?> { null }

private fun Modifier.miniPlayerHorizontalPadding(
    compactProgress: State<Float>,
    accessoryLayout: MiniPlayerAccessoryLayout?,
): Modifier = layout { measurable, constraints ->
    val (start, end) = if (accessoryLayout != null) {
        accessoryLayout.horizontalInsets(this, constraints.maxWidth, compactProgress.value)
    } else {
        val horizontalPadding = (BottomBarHorizontalPadding +
            (MiniPlayerInlineHorizontalPadding - BottomBarHorizontalPadding) * compactProgress.value).roundToPx()
        horizontalPadding to horizontalPadding
    }
    val totalPadding = start + end
    if (accessoryLayout?.inline == true && totalPadding >= constraints.maxWidth) {
        return@layout layout(constraints.maxWidth, constraints.minHeight) {}
    }
    val childConstraints = constraints.copy(
        minWidth = (constraints.minWidth - totalPadding).coerceAtLeast(0),
        maxWidth = (constraints.maxWidth - totalPadding).coerceAtLeast(0),
    )
    val placeable = measurable.measure(childConstraints)
    val width = (placeable.width + totalPadding)
        .coerceIn(constraints.minWidth, constraints.maxWidth)
    val height = placeable.height.coerceIn(constraints.minHeight, constraints.maxHeight)
    layout(width, height) {
        placeable.placeRelative(start, 0)
    }
}

private fun Modifier.compactMiniPlayerHeight(compactProgress: State<Float>): Modifier =
    layout { measurable, constraints ->
        val progress = compactProgress.value
        val height = constraints.constrainHeight(
            (MiniPlayerHeight + (MiniPlayerInlineHeight - MiniPlayerHeight) * progress).roundToPx(),
        )
        val placeable = measurable.measure(constraints.copy(minHeight = height, maxHeight = height))
        layout(placeable.width, height) { placeable.placeRelative(0, 0) }
    }

private fun Modifier.miniPlayerChromeHint(hint: MiniPlayerChromeHint?): Modifier =
    if (hint == null) this else glasmioNavigationScrollHint(hint.progress) {
        TransformOrigin(
            0.5f,
            if (size.height > 0f) hint.pivotFromTop().toPx() / size.height else 0.5f,
        )
    }

private fun Modifier.nextButtonWidth(
    visibility: State<Float>,
): Modifier = layout { measurable, constraints ->
    val width = (40.dp.toPx() * visibility.value).roundToInt()
        .coerceIn(constraints.minWidth, constraints.maxWidth)
    val placeable = measurable.measure(
        constraints.copy(minWidth = width, maxWidth = width),
    )
    layout(width, placeable.height) {
        placeable.placeRelative(0, 0)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun MiniPlayer(
    modifier: Modifier = Modifier,
    backdrop: Backdrop = LocalGlassBackdrop.current,
    compactProgress: State<Float>,
    restoring: Boolean,
    artwork: Pair<String, Painter>?,
    actions: MiniPlayerActions,
    gestureModifier: Modifier = Modifier,
) {
    val firstArtworkReady = rememberFirstMiniPlayerArtwork(artwork?.second)
    val appearance = LocalMiniPlayerAppearance.current
    val contentModifier = modifier.glasmioAdaptiveContent()
    if (appearance == null) {
        MiniPlayerContent(
            contentModifier, backdrop, compactProgress, restoring, artwork, firstArtworkReady, actions, gestureModifier,
        )
    } else {
        MusicTheme(
            seedColor = LocalAccentSeedColor.current ?: defaultGlassColors(appearance).accent,
            isDark = appearance,
        ) {
            CompositionLocalProvider(
                LocalGlassColors provides defaultGlassColors(appearance, MaterialTheme.colorScheme.primary),
            ) {
                MiniPlayerContent(
                    contentModifier, backdrop, compactProgress, restoring, artwork, firstArtworkReady, actions, gestureModifier,
                )
            }
        }
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
private fun MiniPlayerContent(
    modifier: Modifier,
    backdrop: Backdrop,
    compactProgress: State<Float>,
    restoring: Boolean,
    artwork: Pair<String, Painter>?,
    firstArtworkReady: Boolean,
    actions: MiniPlayerActions,
    gestureModifier: Modifier,
) {
    val accessoryLayout = LocalMiniPlayerAccessoryLayout.current
    if (accessoryLayout == null && com.ljyh.mei.ui.component.utils.rememberDeviceInfo().usesWideLayout) {
        LandscapeMiniPlayer(
            modifier, backdrop, restoring, artwork, firstArtworkReady, actions, gestureModifier,
        )
        return
    }
    val sheet = LocalPlayerSheet.current
    val chromeMotion = LocalMiniPlayerChromeMotion.current
    val horizontalProgress = chromeMotion?.horizontalProgress ?: compactProgress
    val verticalProgress = chromeMotion?.verticalProgress ?: compactProgress
    val contentProgress = chromeMotion?.contentProgress ?: compactProgress
    val chromeHint = LocalMiniPlayerChromeHint.current
    val inline = accessoryLayout?.inline == true
    val sheetTransitioning by remember(sheet) {
        derivedStateOf { sheet?.isTransitioning == true }
    }
    val playerConnection = LocalPlayerConnection.current
    val isPlaying = playerConnection?.isPlaying?.collectAsState()?.value == true
    val playbackState = playerConnection?.playbackState?.collectAsState()?.value ?: Player.STATE_IDLE
    val error = playerConnection?.error?.collectAsState()?.value
    val mediaMetadata = playerConnection?.mediaMetadata?.collectAsState()?.value
    val live = mediaMetadata?.isLiveRadio == true
    val hasTrack = mediaMetadata != null && !restoring
    val canSkipNext = hasTrack && playerConnection?.canSkipNext?.collectAsState()?.value == true
    var nextClickCount by remember { mutableIntStateOf(0) }
    val playPauseDescription = stringResource(if (live && isPlaying) R.string.player_radio_stop else if (isPlaying) R.string.player_pause else R.string.player_play)
    val nextDescription = stringResource(R.string.player_next)
    val inlineNavigationProgress = accessoryLayout?.takeIf { it.inline }?.navigationProgress
    val nextButtonVisibility = remember(compactProgress, inlineNavigationProgress) {
        derivedStateOf {
            inlineNavigationProgress?.value?.coerceIn(0f, 1f)
                ?: (1f - compactProgress.value.coerceIn(0f, 1f))
        }
    }
    val showNextButton by remember(nextButtonVisibility) {
        derivedStateOf { nextButtonVisibility.value > 0.001f }
    }
    GlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .compactMiniPlayerHeight(verticalProgress)
            // The inline row scales around the same viewport center as both nav controls.
            .miniPlayerChromeHint(chromeHint.takeIf { inline })
            .miniPlayerHorizontalPadding(horizontalProgress, accessoryLayout)
            .miniPlayerChromeHint(chromeHint.takeUnless { inline })
            .then(if (hasTrack) gestureModifier else Modifier)
            .testTag("MeiloXMiniPlayerSurface")
            .onGloballyPositioned {
                // This modifier is outside GlassSurface's press layer. Avoid boundsInRoot,
                // which can clip the hidden mini player against the moving sheet outline.
                sheet?.miniBounds = Rect(
                    it.localToRoot(Offset.Zero),
                    it.localToRoot(Offset(it.size.width.toFloat(), it.size.height.toFloat())),
                )
            },
        backdrop = backdrop,
        shape = Capsule(),
        onVisualBoundsChanged = { bounds, light -> sheet?.updateMiniPressHighlight(bounds, light) },
        cancelPressFeedback = sheetTransitioning,
        pressHighlight = remember(sheet) { { sheet?.collapsedPressHighlight } },
        morphProgress = contentProgress,
        morphVerticalTravel = accessoryLayout?.verticalTravel ?: MiniPlayerInlineVerticalTravel,
        style = GlassSurfaceStyle.Navigation,
        onClick = actions.onClick?.takeIf { hasTrack }?.let { expand ->
            {
                sheet?.prepareTransition()
                sheet?.releasePressHighlight()
                expand()
            }
        },
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxSize()
                .onGloballyPositioned { sheet?.miniLayoutCoordinates = it }
                .padding(horizontal = 4.dp)
                .onGloballyPositioned {
                    sheet?.miniContentCoordinates = it
                    sheet?.miniLayoutBounds(it)?.let { bounds -> sheet.miniContentBounds = bounds }
                }
                .then(
                    if (sheet != null) {
                        Modifier.recordPlayerContent(sheet, sheet.miniContent, warmWhileVisible = true) {
                            !sheet.isTransitioning || sheet.portraitTransition
                        }
                    } else Modifier,
                ),
        ) {
            Box(Modifier.weight(1f)) {
                MiniMediaInfo(
                    mediaMetadata = mediaMetadata,
                    restoring = restoring,
                    artwork = artwork,
                    showArtworkPlaceholder = !firstArtworkReady || mediaMetadata == null,
                    error = error,
                    modifier = Modifier.padding(horizontal = 2.dp),
                )
            }

            CompositionLocalProvider(LocalRippleConfiguration provides null) {
                Row(
                    modifier = Modifier.offset(x = (-4).dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        modifier = Modifier.size(40.dp).semantics { contentDescription = playPauseDescription },
                        enabled = hasTrack,
                        onClick = {
                            playerConnection?.player?.let { player ->
                                if (playbackState == Player.STATE_ENDED) {
                                    if (live) player.seekToDefaultPosition() else player.seekTo(0, 0)
                                    player.playWhenReady = true
                                } else {
                                    player.togglePlayPause()
                                }
                            }
                        },
                    ) {
                        AppleMusicPlayPauseMotionContent(
                            systemName = playbackControlSymbol(playbackState, isPlaying, live = live, endedSymbol = "arrow.clockwise"),
                            size = 22.dp,
                            tint = MaterialTheme.colorScheme.onSurface,
                        ) { icon ->
                            SfIcon(
                                systemName = icon,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface,
                                size = when (icon) {
                                    "pause.fill" -> 18.dp
                                    "play.fill" -> 16.dp
                                    else -> 22.dp
                                },
                                modifier = if (icon == "play.fill") Modifier.offset(x = 1.dp) else Modifier,
                                weight = FontWeight.SemiBold,
                            )
                        }
                    }

                    if (showNextButton && !live) {
                        Box(
                            modifier = Modifier
                                .nextButtonWidth(nextButtonVisibility)
                                .graphicsLayer {
                                    val nextVisibility = nextButtonVisibility.value
                                    alpha = nextVisibility
                                    val scale = 0.82f + 0.18f * nextVisibility
                                    scaleX = scale
                                    scaleY = scale
                                    clip = true
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            IconButton(
                                modifier = Modifier.size(40.dp).semantics { contentDescription = nextDescription },
                                enabled = canSkipNext,
                                onClick = {
                                    nextClickCount++
                                    playerConnection?.seekToNext()
                                },
                            ) {
                                AppleMusicSkipIcon(
                                    forward = true,
                                    clickCount = nextClickCount,
                                    tint = MaterialTheme.colorScheme.onSurface,
                                    size = 26.dp,
                                    weight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MiniMediaInfo(
    mediaMetadata: MediaMetadata?,
    restoring: Boolean,
    artwork: Pair<String, Painter>?,
    showArtworkPlaceholder: Boolean,
    error: PlaybackException?,
    modifier: Modifier = Modifier,
) {
    val sheet = LocalPlayerSheet.current
    SideEffect { sheet?.miniArtworkCornerRadius = MiniPlayerArtworkCornerRadius }
    val marqueeEnabled by remember(sheet) {
        derivedStateOf { sheet == null || sheet.state.isCollapsed }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier.padding(start = 4.dp),
    ) {
        Box(modifier = Modifier.padding(4.dp)) {
            Spacer(modifier = Modifier.size(28.dp))
            MiniPlayerCover(
                artwork = artwork,
                showPlaceholder = showArtworkPlaceholder,
                modifier = Modifier.size(28.dp)
                    .onGloballyPositioned { coordinates ->
                        sheet?.miniArtworkCoordinates = coordinates
                        sheet?.miniLayoutBounds(coordinates)?.let { layoutBounds ->
                            sheet.miniArtworkBounds = layoutBounds
                        }
                    }
                    .drawWithContent { if (sheet?.sharesArtwork != true) drawContent() }
                    .clip(ContinuousRoundedRectangle(MiniPlayerArtworkCornerRadius)),
            )
            androidx.compose.animation.AnimatedVisibility(
                visible = error != null && !restoring,
                enter = fadeIn(),
                exit = fadeOut(),
            ) {
                Box(
                    Modifier
                        .size(28.dp)
                        .background(
                            color = Color.Black.copy(alpha = 0.6f),
                            shape = ContinuousRoundedRectangle(MiniPlayerArtworkCornerRadius),
                        ),
                ) {
                    SfIcon(
                        symbol = SfSymbol.Warning,
                        contentDescription = stringResource(R.string.player_playback_error),
                        tint = MaterialTheme.colorScheme.error,
                        size = 22.dp,
                        modifier = Modifier.align(Alignment.Center),
                    )
                }
            }
        }

        MiniPlayerTitles(
            metadata = mediaMetadata,
            restoring = restoring,
            titleStyle = LocalTextStyle.current.copy(
                fontSize = 13.sp,
                letterSpacing = 0.sp,
                fontWeight = FontWeight.SemiBold,
            ),
            artistStyle = LocalTextStyle.current.copy(fontSize = 11.sp),
            marqueeEnabled = marqueeEnabled,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).padding(start = 4.dp, end = 6.dp),
        )
    }
}

@Composable
private fun rememberFirstMiniPlayerArtwork(painter: Painter?): Boolean {
    var hasLoadedArtwork by remember { mutableStateOf(false) }
    if (hasLoadedArtwork) return true
    val ready = when (painter) {
        is AsyncImagePainter -> key(painter) {
            painter.state.collectAsState().value is AsyncImagePainter.State.Success
        }
        else -> painter != null
    }
    SideEffect { if (ready) hasLoadedArtwork = true }
    return ready
}

@Composable
private fun MiniPlayerCover(
    artwork: Pair<String, Painter>?,
    showPlaceholder: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedContent(
        targetState = if (showPlaceholder) null to true else artwork to false,
        transitionSpec = {
            (fadeIn(tween(400)) + scaleIn(initialScale = 0.92f, animationSpec = tween(400)))
                .togetherWith(fadeOut(tween(400)))
        },
        label = "MiniCoverTransition",
        modifier = modifier,
    ) { (cover, placeholder) ->
        if (placeholder) {
            MiniPlayerArtworkPlaceholder()
        } else if (cover != null) {
            Image(
                painter = cover.second,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize().testTag("MeiloXMiniPlayerArtwork"),
            )
        }
    }
}

@Composable
internal fun MiniPlayerArtworkPlaceholder() {
    val colors = LocalGlassColors.current
    Box(
        Modifier.fillMaxSize().background(colors.content.copy(alpha = 0.12f)),
        contentAlignment = Alignment.Center,
    ) {
        SfIcon("music.note", contentDescription = null, size = 16.dp, tint = colors.secondaryContent)
    }
}

@Composable
internal fun MiniPlayerTitles(
    metadata: MediaMetadata?,
    restoring: Boolean,
    titleStyle: TextStyle,
    artistStyle: TextStyle,
    marqueeEnabled: Boolean,
    color: Color,
    modifier: Modifier = Modifier,
    lineSpacing: Dp = (-1).dp,
) {
    val connection = LocalPlayerConnection.current
    AnimatedContent(
        targetState = if (restoring) null to true else metadata to false,
        contentKey = { (track, loading) -> if (track != null) "track" else if (loading) "loading" else "idle" },
        contentAlignment = Alignment.CenterStart,
        transitionSpec = { (fadeIn(tween(180)) togetherWith fadeOut(tween(180))).using(null) },
        modifier = modifier,
        label = "MiniPlayerTitles",
    ) { (track, loading) ->
        if (track != null && connection != null) {
            MiniPlayerTrackSwipe(connection, track, Modifier.fillMaxWidth()) { visibleTrack, allowMarquee ->
                Column(verticalArrangement = Arrangement.spacedBy(lineSpacing)) {
                    AppleMusicMarqueeText(
                        text = visibleTrack.title, style = titleStyle, color = color,
                        edgeWidth = if (allowMarquee) 8.dp else 0.dp,
                        enabled = marqueeEnabled && allowMarquee,
                    )
                    val artists = visibleTrack.artists.joinToString { it.name }
                    if (artists.isNotBlank()) {
                        AppleMusicMarqueeText(
                            text = artists, style = artistStyle, color = color,
                            edgeWidth = if (allowMarquee) 8.dp else 0.dp,
                            enabled = marqueeEnabled && allowMarquee,
                        )
                    }
                }
            }
        } else {
            Text(
                stringResource(if (loading) R.string.mini_player_restoring else R.string.landscape_player_not_playing),
                style = titleStyle, color = color, maxLines = 1,
            )
        }
    }
}
