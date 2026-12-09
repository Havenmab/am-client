package com.ljyh.mei.ui.screen.playlist.component

import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.component.MotionArtwork
import com.ljyh.mei.ui.component.MotionPlayerCache
import com.ljyh.mei.utils.appleArtworkEdge
import com.ljyh.mei.ui.component.home.homeArtworkBorder
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import coil3.compose.AsyncImage
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.Capsule
import com.ljyh.mei.R
import com.ljyh.mei.constants.PlaylistCoverStyle
import com.ljyh.mei.constants.PlaylistCoverStyleKey
import com.ljyh.mei.ui.component.CopyNamePopover
import com.ljyh.mei.ui.component.playlist.FinalPerfectCollage
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.utils.rememberEnumPreference
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.LocalGlassDimensions
import io.github.neoruaa.glasmio.core.LocalGroupedListBackgroundAlpha
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.glass.GlassSurfaceStyle
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioIconButton

/**
 * iOS-style playlist hero. The cover and actions intentionally stay self-contained so the playlist
 * page can be hosted by [MeiloXPinnedListPage] without a second app bar or card system.
 */
@Composable
fun PlaylistHeader(
    title: String,
    count: Int,
    playCount: Long,
    subscribeCount: Long,
    cover: String,
    coverList: List<String>,
    creator: String,
    /** Opens the artist page when the creator is a catalogue artist. */
    onCreatorClick: (() -> Unit)? = null,
    /** The album's editorial note, shown above the action row like the client does. */
    description: String? = null,
    /** Opens the full note in a sheet. */
    onDescriptionMore: (() -> Unit)? = null,
    isSubscribed: Boolean,
    onPlayAll: () -> Unit,
    onSubscribed: (Boolean) -> Unit,
    onDownload: (() -> Unit)? = null,
    actionIcon: ImageVector,
    actionLabel: String,
    metadata: String? = null,
    onShufflePlay: () -> Unit = onPlayAll,
    isSubscriptionPending: Boolean = false,
    showSubscriptionAction: Boolean = true,
    detailAction: Boolean = false,
    horizontal: Boolean = false,
    isLoading: Boolean = false,
    allowActionScroll: Boolean = false,
    playlistPortrait: Boolean = false,
    portrait: Boolean = false,
    topPadding: Dp = 16.dp,
    copyTitle: Boolean = false,
    titleModifier: Modifier = Modifier,
    modifier: Modifier = Modifier,
    /** A moving clip to draw over the still cover; null keeps the cover still. */
    motionUrl: String? = null,
    /** The clip is the tall one, so the cover takes its shape. */
    tallMotion: Boolean = false,
    /** The page's own colour, which a full-bleed tall cover dissolves into at its lower edge. */
    motionBackground: Color? = null,
    /** The still frame of the tall clip, shown until the clip's first frame is drawn. */
    motionPreviewUrl: String? = null,
    /**
     * How far the full-bleed hero has to grow past the slot it is given to reach the screen's edges:
     * the page's horizontal content padding plus any side inset the header itself would apply.
     */
    heroBleed: Dp = 0.dp,
    /**
     * The list that hosts the hero, when it is the list's first item. It only exists so the hero can turn
     * its first layout into a scroll-independent top inset instead of trusting a single measurement.
     */
    heroListState: LazyListState? = null,
    /**
     * Hands the full-bleed frame to the page's underlay. The list's overscroll layer clips at its own
     * translated bounds, so a hero drawn inside the list cannot stretch past the pulled-down edge; the
     * frame is therefore drawn by the page, which the stretch cannot clip.
     */
    heroFrameState: MotionHeroFrameState? = null,
    /** The page has already shown this clip once: a re-created player must not fade in again. */
    motionRevealed: Boolean = false,
    onMotionRevealed: () -> Unit = {},
    /** The page's player for the clip, reused so a returning cover is already moving. */
    motionPlayerCache: MotionPlayerCache? = null,
) {
    val colors = LocalGlassColors.current
    // A tall moving cover on a phone is a hero: full-bleed, titled on the cover, with no card around it.
    val motionHero = !horizontal && tallMotion && motionUrl != null && motionBackground != null
    val actionHeight = if (horizontal) 54.dp else 44.dp
    val actionSpacing = if (portrait) 12.dp else if (horizontal) 16.dp else 14.dp
    val canScrollActions = horizontal || allowActionScroll
    val preferredPlayWidth = if (horizontal) 180.dp else 148.dp
    val playLabel = stringResource(R.string.pip_play)
    val playTextStyle = if (horizontal) IosTypography.headline.copy(fontSize = 20.sp, lineHeight = 24.sp)
        else IosTypography.headline
    val playIconSize = if (horizontal) 18.dp else 16.dp
    val playIconSpacing = 6.dp
    // One place for the caption line: the hero renders it on the cover, the card header below.
    val metadataText = metadata ?: buildPlaylistMetadata(count, playCount, subscribeCount)
    val groupedListBackgroundAlpha = LocalGroupedListBackgroundAlpha.current.coerceIn(0f, 1f)
    val useGroupedListButtonBackground = groupedListBackgroundAlpha < 1f
    val regularButtonBackground =
        colors.elevatedBackground.copy(alpha = groupedListBackgroundAlpha).takeIf {
            useGroupedListButtonBackground && !detailAction
        }
    val playlistCoverStyle by
        rememberEnumPreference(PlaylistCoverStyleKey, defaultValue = PlaylistCoverStyle.Combination)

    BoxWithConstraints(
        modifier.fillMaxWidth()
            .padding(horizontal = if (detailAction || motionHero) 0.dp else 4.dp)
            .padding(top = if (motionHero) 0.dp else topPadding, bottom = when {
                horizontal -> 40.dp
                playlistPortrait || (detailAction && !allowActionScroll) -> 24.dp
                else -> 16.dp
            })
    ) {
        val coverSpacing = 32.dp
        val coverSize = minOf(maxWidth * 0.30f, 300.dp)
        val playWidth = if (detailAction && canScrollActions) {
            val labelWidth = rememberTextMeasurer().measure(playLabel, style = playTextStyle).size.width
            val downloadSize = LocalGlassDimensions.current.iconButtonSize
            with(LocalDensity.current) {
                val informationWidth = maxWidth.roundToPx() -
                    if (horizontal) coverSize.roundToPx() + coverSpacing.roundToPx() else 0
                val iconFootprint = actionHeight.roundToPx() + actionSpacing.roundToPx()
                val subscriptionFootprint = if (showSubscriptionAction) iconFootprint else 0
                val downloadFootprint = if (onDownload != null) downloadSize.roundToPx() + actionSpacing.roundToPx() else 0
                val availableWidth = informationWidth - iconFootprint - subscriptionFootprint - downloadFootprint
                val minimumWidth = labelWidth + playIconSize.roundToPx() + playIconSpacing.roundToPx() + 2 * 8.dp.roundToPx()
                minOf(preferredPlayWidth.roundToPx(), availableWidth).coerceAtLeast(minimumWidth).toDp()
            }
        } else preferredPlayWidth
        val information: @Composable (Boolean) -> Unit = { showTitle ->
            Column(
                modifier =
                    (if (horizontal) Modifier.heightIn(min = coverSize) else Modifier)
                        .testTag("DetailHeaderInformation"),
                horizontalAlignment =
                    if (horizontal) Alignment.Start else Alignment.CenterHorizontally,
                verticalArrangement = if (horizontal) Arrangement.SpaceBetween else Arrangement.Top,
            ) {
                if (showTitle) Column(
                    modifier = Modifier.padding(top = if (horizontal) coverSize * 0.30f else 0.dp),
                    horizontalAlignment =
                        if (horizontal) Alignment.Start else Alignment.CenterHorizontally,
                ) {
                    CopyNamePopover(
                        name = title,
                        actionLabel = R.string.album_action_copy_name,
                        enabled = copyTitle && !isLoading,
                        modifier =
                            Modifier.padding(top = if (horizontal) 0.dp else 22.dp)
                                .padding(horizontal = if (detailAction) 0.dp else 20.dp)
                                .then(titleModifier),
                    ) { copyModifier, _ ->
                        Text(
                            text = if (isLoading) title.ifBlank { "MMMMMMMMMMMM" } else title,
                            style = when {
                                horizontal -> IosTypography.title2.copy(fontSize = 22.sp, lineHeight = 24.sp)
                                portrait -> IosTypography.title2.copy(fontSize = 20.sp, lineHeight = 22.sp)
                                playlistPortrait -> IosTypography.title2.copy(fontSize = 20.sp, lineHeight = 25.sp)
                                else -> IosTypography.title2
                            },
                            color = colors.content,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = if (horizontal) TextAlign.Start else TextAlign.Center,
                            modifier = copyModifier.headerPlaceholder(isLoading),
                        )
                    }
                    if (creator.isNotBlank() || isLoading) {
                        Text(
                            text = if (isLoading) creator.ifBlank { "MMMMMMMM" } else creator,
                            style =
                                IosTypography.title2.copy(
                                    fontWeight = if (horizontal) FontWeight.W300 else FontWeight.W400,
                                    fontSize = if (horizontal) 22.sp else if (portrait) 18.sp else IosTypography.subheadline.fontSize,
                                    lineHeight = if (horizontal) 24.sp else IosTypography.subheadline.lineHeight,
                                ),
                            color = colors.content,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = if (horizontal) 0.dp else if (portrait) 2.dp else 7.dp)
                                .headerPlaceholder(isLoading)
                                .then(
                                    if (onCreatorClick != null) Modifier.clickable(
                                        interactionSource = null, indication = null, onClick = onCreatorClick,
                                    ) else Modifier,
                                ),
                        )
                    }

                    Text(
                        text = if (isLoading) "MMMMMMMMMMMMMM" else metadataText,
                        style = if (portrait) IosTypography.subheadline.copy(fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold)
                            else IosTypography.subheadline.copy(fontWeight = FontWeight.Medium),
                        color = colors.secondaryContent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = if (horizontal) 0.dp else if (portrait) 2.dp else 7.dp).headerPlaceholder(isLoading),
                    )
                }

                if (!description.isNullOrBlank() && !isLoading) {
                    Row(
                        Modifier.padding(top = if (portrait) 8.dp else 12.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Text(
                            text = description.orEmpty(),
                            style = if (portrait) IosTypography.subheadline.copy(fontSize = 13.sp, lineHeight = 18.sp)
                                else IosTypography.body.copy(fontSize = 15.sp, lineHeight = 20.sp),
                            color = colors.secondaryContent,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (onDescriptionMore != null) {
                            Text(
                                text = stringResource(com.ljyh.mei.R.string.album_notes_more),
                                style = IosTypography.subheadline,
                                color = colors.accent,
                                modifier = Modifier.padding(start = 8.dp).clickable(
                                    interactionSource = null, indication = null, onClick = onDescriptionMore,
                                ),
                            )
                        }
                    }
                }

                Row(
                    modifier =
                        Modifier.padding(
                            top = when {
                                motionHero -> HERO_ACTION_GAP
                                portrait -> 12.dp
                                else -> 18.dp
                            }
                        )
                            .testTag("DetailHeaderActions")
                            .then(
                                if (canScrollActions) Modifier.horizontalScroll(rememberScrollState())
                                else Modifier
                            ),
                    horizontalArrangement = Arrangement.spacedBy(actionSpacing),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (isLoading) {
                        listOfNotNull(actionHeight, playWidth, actionHeight.takeIf { showSubscriptionAction }).forEach { width ->
                            Spacer(
                                Modifier.size(width = width, height = actionHeight)
                                    .clip(Capsule())
                                    .background(colors.content.copy(alpha = 0.15f))
                            )
                        }
                    } else if (detailAction) {
                        FlatDetailIconButton(
                            systemName = "shuffle",
                            label = stringResource(R.string.notification_mode_shuffle),
                            onClick = onShufflePlay,
                            enabled = count > 0,
                            size = actionHeight,
                        )
                        Box(
                            modifier =
                                Modifier.size(width = playWidth, height = actionHeight)
                                    .graphicsLayer {
                                        // Isolate the cutout from the cover-derived page
                                        // background.
                                        compositingStrategy = CompositingStrategy.Offscreen
                                        alpha = if (count > 0) 1f else 0.38f
                                    }
                                    .clip(Capsule())
                                    .background(colors.content)
                                    .clickable(
                                        enabled = count > 0,
                                        role = Role.Button,
                                        onClick = onPlayAll,
                                    ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                modifier =
                                    Modifier.graphicsLayer {
                                        blendMode = BlendMode.DstOut
                                        compositingStrategy = CompositingStrategy.Offscreen
                                    },
                                horizontalArrangement = Arrangement.spacedBy(playIconSpacing),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                SfIcon("play.fill", null, tint = Color.White, size = playIconSize)
                                Text(
                                    text = playLabel,
                                    style = playTextStyle,
                                    color = Color.White,
                                )
                            }
                        }
                        if (showSubscriptionAction) FlatDetailIconButton(
                            systemName = if (isSubscribed) "checkmark" else "plus",
                            label = actionLabel,
                            onClick = { onSubscribed(isSubscribed) },
                            enabled = !isSubscriptionPending,
                            pending = isSubscriptionPending,
                            size = actionHeight,
                        )
                    } else {
                        GlasmioIconButton(
                            onClick = onShufflePlay,
                            enabled = count > 0,
                            style = GlassSurfaceStyle.Navigation,
                            detailAction = detailAction,
                            navigationSurfaceColor = regularButtonBackground,
                            navigationSurfaceAlphaMultiplier =
                                if (useGroupedListButtonBackground && !detailAction) 1f else 1.25f,
                            sampleBackdrop = detailAction || !useGroupedListButtonBackground,
                        ) {
                            SfIcon("shuffle", null, size = 24.dp, weight = FontWeight.SemiBold)
                        }
                        GlasmioButton(
                            onClick = onPlayAll,
                            style = GlassSurfaceStyle.Navigation,
                            detailAction = detailAction,
                            enabled = count > 0,
                            emphasis = GlassEmphasis.Prominent,
                        ) {
                            SfIcon("play.fill", null, size = 18.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(playLabel, style = playTextStyle)
                        }
                        if (showSubscriptionAction) GlasmioIconButton(
                            onClick = { onSubscribed(isSubscribed) },
                            enabled = !isSubscriptionPending,
                            style = GlassSurfaceStyle.Navigation,
                            detailAction = detailAction,
                            navigationSurfaceColor =
                                regularButtonBackground.takeUnless { isSubscribed },
                            navigationSurfaceAlphaMultiplier =
                                if (
                                    useGroupedListButtonBackground && !detailAction && !isSubscribed
                                )
                                    1f
                                else 1.25f,
                            emphasis =
                                if (isSubscribed) GlassEmphasis.Prominent
                                else GlassEmphasis.Regular,
                            sampleBackdrop =
                                detailAction || !useGroupedListButtonBackground || isSubscribed,
                        ) {
                            if (isSubscriptionPending) {
                                MeiloXProgressIndicator(
                                    modifier =
                                        Modifier.semantics {
                                            contentDescription = actionLabel
                                        },
                                    size = 24.dp,
                                    color = LocalContentColor.current,
                                )
                            } else {
                                SfIcon(
                                    if (isSubscribed) "checkmark" else "plus",
                                    actionLabel,
                                    size = 24.dp,
                                    weight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }
                    onDownload
                        ?.takeUnless { isLoading }
                        ?.let { download ->
                            GlasmioIconButton(onClick = download) {
                                SfIcon(
                                    "arrow.down.circle",
                                    stringResource(R.string.track_action_download),
                                    size = 22.dp,
                                )
                            }
                        }
                }
            }
        }
        // The hero carries the action row inside its frame (official playback_buttons_uber sits right
        // under the caption line), so it is handed the same row the card header renders below the cover.
        val coverContent: @Composable () -> Unit = {
            if (motionHero) {
                MotionHeroCover(
                    cover = motionPreviewUrl ?: cover.appleArtworkEdge(HERO_COVER_EDGE),
                    motionUrl = motionUrl!!,
                    background = motionBackground!!,
                    title = title,
                    creator = creator,
                    onCreatorClick = onCreatorClick,
                    metadata = metadataText,
                    coverWidth = maxWidth,
                    bleed = heroBleed,
                    listState = heroListState,
                    frameState = heroFrameState,
                    revealed = motionRevealed,
                    onRevealed = onMotionRevealed,
                    playerCache = motionPlayerCache,
                    copyTitle = copyTitle,
                    titleModifier = titleModifier,
                    actions = { information(false) },
                )
            } else PlaylistCover(
                style = playlistCoverStyle,
                portrait = portrait,
                cover = cover,
                coverList = coverList,
                size = when {
                    horizontal -> coverSize
                    else -> null
                },
                isLoading = isLoading,
                motionUrl = motionUrl,
                tallMotion = tallMotion,
                motionRevealed = motionRevealed,
                onMotionRevealed = onMotionRevealed,
                motionPlayerCache = motionPlayerCache,
            )
        }
        if (horizontal) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(coverSpacing),
            ) {
                coverContent()
                Box(Modifier.weight(1f)) { information(true) }
            }
        } else {
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                coverContent()
                // The hero already drew the title, the caption and the actions inside its frame.
                if (!motionHero) information(true)
            }
        }
    }
}

private fun Modifier.headerPlaceholder(loading: Boolean): Modifier =
    if (!loading) this
    else
        clearAndSetSemantics {}
            .drawWithContent {
                drawRoundRect(
                    Color.Gray.copy(alpha = 0.25f),
                    cornerRadius = CornerRadius(4.dp.toPx()),
                )
            }

@Composable
private fun FlatDetailIconButton(
    systemName: String,
    label: String,
    onClick: () -> Unit,
    enabled: Boolean,
    pending: Boolean = false,
    size: Dp = 44.dp,
) {
    val colors = LocalGlassColors.current
    Box(
        modifier = Modifier
            .size(size)
            .graphicsLayer {
                blendMode = BlendMode.Luminosity
                compositingStrategy = CompositingStrategy.Offscreen
                alpha = if (enabled || pending) 1f else 0.38f
            }
            .clip(Capsule())
            .background(colors.content.copy(alpha = 0.12f))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (pending) {
            MeiloXProgressIndicator(
                modifier = Modifier.semantics { contentDescription = label },
                size = 22.dp,
                color = colors.content,
            )
        } else {
            SfIcon(
                systemName = systemName,
                contentDescription = label,
                tint = colors.content,
                size = 23.dp,
                weight = FontWeight.Medium,
            )
        }
    }
}

/**
 * A tall moving cover laid out like the official "uber" header: a full-bleed 3:4 frame that starts at
 * the screen's top, a 120dp scrim under the status bar, a fixed 250dp band that carries the page's own
 * colour up into the frame, and the title / artist / caption block sitting one 1:1 cover-height plus
 * 15dp below the frame's top — i.e. on the frame's lower quarter, not glued to its bottom edge.
 */
@Composable
private fun MotionHeroCover(
    cover: String,
    motionUrl: String,
    background: Color,
    title: String,
    creator: String,
    /** Opens the artist page from the hero's caption, like the card header does. */
    onCreatorClick: (() -> Unit)? = null,
    metadata: String,
    coverWidth: Dp,
    /** Extra width to add on each side so the frame reaches the screen's edges. */
    bleed: Dp,
    /** The list that hosts this hero, used to keep the measured top inset independent of scrolling. */
    listState: LazyListState?,
    /** When set, the page draws the frame from under the list and the hero only reserves its slot. */
    frameState: MotionHeroFrameState? = null,
    revealed: Boolean = false,
    onRevealed: () -> Unit = {},
    playerCache: MotionPlayerCache? = null,
    copyTitle: Boolean,
    titleModifier: Modifier,
    /** The action row (shuffle / play / download); official keeps it inside the frame under the caption. */
    actions: @Composable () -> Unit,
) {
    // How far below the window's top the hero's slot starts, i.e. how far the frame has to be drawn
    // upward to sit against the screen's top edge. It is seeded from the status bar (deterministic) and
    // then kept exact from the layout: the hero is the list's first item, so its window position plus the
    // list's scroll offset is constant — the value cannot latch on a bad first measurement and does not
    // move while the page scrolls.
    val density = LocalDensity.current
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val statusBarTopPx = with(density) { statusBarTop.toPx() }
    // The slot's unscrolled top is the smallest window position the hero ever reports: scrolling keeps
    // that sum constant and pulling the page down only adds to it, so a running minimum cannot latch an
    // overscroll stretch as page padding (which is what made the frame pin itself on small pulls).
    var topInsetPx by remember(statusBarTopPx) { mutableFloatStateOf(statusBarTopPx) }
    var topInsetMeasured by remember(statusBarTopPx) { mutableStateOf(false) }
    // The frame is the screen's width. The list hands this item a slot narrowed by the page's horizontal
    // content padding, so the frame is measured [bleed] wider on each side; the centre-aligned parent
    // Column places the extra width equally outside, which is what makes the clip reach both edges.
    val frameWidth = coverWidth + bleed * 2
    // Official uber frame: exactly 3:4 at the screen's width, with no screen-height cap — the header is
    // allowed to grow, the caption block and the actions flow inside the frame and past it if needed.
    val frameHeight = frameWidth * 4f / 3f
    // The frame is drawn by the page. When this hero goes away (the window turns wide, the item is
    // recycled) the page's underlay has to stop drawing it, or the stale portrait frame keeps showing
    // over the wide layout.
    DisposableEffect(frameState) {
        onDispose {
            frameState?.let {
                it.visible = false
                it.motionUrl = ""
            }
        }
    }
    // Official text anchor: one 1:1 cover-height plus 15dp below the frame's top, i.e. the block starts
    // inside the frame's lower quarter where the 250dp band already carries the page colour up.
    val textTop = frameWidth + HERO_TEXT_TOP_GAP
    Box(
        modifier = Modifier
            .requiredWidth(frameWidth)
            .onGloballyPositioned { coordinates ->
                // Only while the hero is still the list's first visible item: its window position plus the
                // list's own scroll offset is then the slot's unscrolled top, whatever the scroll position.
                val scrollPx = if (listState == null || listState.firstVisibleItemIndex == 0) {
                    listState?.firstVisibleItemScrollOffset?.toFloat() ?: 0f
                } else {
                    null
                }
                val windowTop = coordinates.positionInWindow().y
                if (scrollPx != null) {
                    val measured = windowTop + scrollPx
                    if (measured > 0f && (!topInsetMeasured || measured < topInsetPx)) {
                        topInsetPx = measured
                        topInsetMeasured = true
                    }
                    // The frame's drawn top: zero at rest, positive while the page is pulled down and
                    // negative once the list scrolls the hero away.
                    frameState?.let {
                        it.frameTopPx = windowTop - topInsetPx
                        it.visible = true
                    }
                } else {
                    frameState?.let { it.visible = false }
                }
            }
            // The frame is drawn [inset] higher than the page content starts, and the space it takes in
            // the page is only what it shows: the content below it follows its visible bottom edge.
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                val inset = topInsetPx.roundToInt()
                layout(placeable.width, (placeable.height - inset).coerceAtLeast(0)) {
                    placeable.place(0, -inset)
                }
            },
    ) {
        if (frameState == null) {
            MotionHeroFrame(
                cover = cover,
                motionUrl = motionUrl,
                background = background,
                revealed = revealed,
                onRevealed = onRevealed,
                playerCache = playerCache,
                modifier = Modifier.fillMaxWidth().height(frameHeight),
            )
        } else {
            // The page's underlay draws the frame, so the list's overscroll clip cannot cut the stretch;
            // the hero keeps only the slot the caption block and the tracks are measured against.
            Spacer(Modifier.fillMaxWidth().height(frameHeight))
            SideEffect {
                frameState.cover = cover
                frameState.motionUrl = motionUrl
                frameState.background = background
                frameState.frameWidth = frameWidth
                frameState.frameHeight = frameHeight
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = textTop)
                .padding(horizontal = HERO_TEXT_PADDING),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CopyNamePopover(
                name = title,
                actionLabel = R.string.album_action_copy_name,
                enabled = copyTitle,
                modifier = titleModifier,
            ) { copyModifier, _ ->
                // Official Title2Medium: 20sp, medium weight, no shadow. The official header paints the
                // block white over the frame (verified against the 7.0.3 screenshot): the page's own label
                // colour would be dark-on-dark in a light theme.
                Text(
                    text = title,
                    style = IosTypography.title2.copy(
                        fontSize = 20.sp,
                        lineHeight = 25.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = HeroPrimaryText,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = copyModifier,
                )
            }
            if (creator.isNotBlank()) {
                // Official Title3: 20sp, regular weight, same white as the title.
                Text(
                    text = creator,
                    style = IosTypography.title2.copy(
                        fontSize = 20.sp,
                        lineHeight = 25.sp,
                        fontWeight = FontWeight.Normal,
                    ),
                    color = HeroPrimaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.then(
                        if (onCreatorClick != null) Modifier.clickable(
                            interactionSource = null, indication = null, onClick = onCreatorClick,
                        ) else Modifier,
                    ),
                )
            }
            if (metadata.isNotBlank()) {
                // Official Caption2Emphasized: 11sp medium, 4dp above.
                Text(
                    text = metadata,
                    style = IosTypography.subheadline.copy(
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = HeroSecondaryText,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 4.dp),
                )
            }
            // Official playback_buttons_uber: right under the caption, 16dp above and below.
            Box(Modifier.padding(bottom = HERO_ACTION_GAP)) { actions() }
        }
    }
}

/** The hero frame's own drawing: the still cover, its clip, the page-colour band and the status-bar scrim. */
@Composable
private fun MotionHeroFrame(
    cover: String,
    motionUrl: String,
    background: Color,
    revealed: Boolean = false,
    onRevealed: () -> Unit = {},
    playerCache: MotionPlayerCache? = null,
    modifier: Modifier = Modifier,
) {
    // Clipped to its own bounds so no layer can paint a strip past the frame's edges.
    Box(modifier.clipToBounds()) {
        AsyncImage(
            model = cover,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
        // The still cover stays underneath until the first frame of the clip is drawn.
        MotionArtwork(
            url = motionUrl,
            modifier = Modifier.matchParentSize(),
            revealed = revealed,
            onRevealed = onRevealed,
            playerCache = playerCache,
        )
        // Official extend_color_gradient: a fixed 250dp band at the bottom edge, carrying the page's own
        // colour into the frame so the clip has no visible bottom edge.
        Box(
            Modifier
                .fillMaxWidth()
                .height(HERO_BOTTOM_FADE)
                .align(Alignment.BottomCenter)
                .background(Brush.verticalGradient(0f to Color.Transparent, 1f to background))
        )
        // Official collection_header_uber_toolbar_gradient: 120dp of 25% black under the status bar.
        Box(
            Modifier
                .fillMaxWidth()
                .height(HERO_TOP_SCRIM)
                .align(Alignment.TopCenter)
                .background(Brush.verticalGradient(0f to Color(0x40000000), 1f to Color.Transparent))
        )
    }
}

/**
 * The frame a phone hero hands to the page. The list's overscroll effect moves its own layer and clips
 * to the moved bounds, so a frame drawn inside the list would be cut at the pulled-down edge; the page
 * draws it instead, following the hero's slot through [frameTopPx].
 */
@Stable
class MotionHeroFrameState {
    var cover by mutableStateOf("")
    var motionUrl by mutableStateOf("")
    /** The tall clip's published frame colour; the frame fades into it at its lower edge. */
    var background by mutableStateOf(Color.Black)
    /** The frame's top edge in window coordinates: zero at rest, positive while the page is pulled down. */
    var frameTopPx by mutableFloatStateOf(0f)
    /** The frame the hero measured for itself: the screen's width and its 3:4 height. */
    var frameWidth by mutableStateOf(0.dp)
    var frameHeight by mutableStateOf(0.dp)
    var visible by mutableStateOf(false)
}

/**
 * Draws the hero's frame under the page content and stretches it the way the artist page stretches its
 * cover: anchored on the frame's own bottom edge, pulling the page down keeps the artwork's top against
 * the screen's top edge and grows the picture downward instead of exposing the page's background.
 */
@Composable
fun MotionHeroFrameUnderlay(
    state: MotionHeroFrameState,
    revealed: Boolean = false,
    onRevealed: () -> Unit = {},
    playerCache: MotionPlayerCache? = null,
    modifier: Modifier = Modifier,
) {
    var viewportTopPx by remember { mutableFloatStateOf(0f) }
    Box(
        modifier = modifier.clipToBounds().onGloballyPositioned {
            viewportTopPx = it.positionInRoot().y
        },
        contentAlignment = Alignment.TopCenter,
    ) {
        if (state.visible && state.frameWidth > 0.dp) {
            // The frame sits at the screen's top edge at rest; its window position minus this layer's is
            // what a page inset below the window's top would otherwise hide.
            val drawnTop = state.frameTopPx - viewportTopPx
            MotionHeroFrame(
                cover = state.cover,
                motionUrl = state.motionUrl,
                background = state.background,
                revealed = revealed,
                onRevealed = onRevealed,
                playerCache = playerCache,
                modifier = Modifier
                    .requiredWidth(state.frameWidth)
                    .height(state.frameHeight)
                    .graphicsLayer {
                        translationY = drawnTop
                        // Scale about the bottom edge, so the top edge stays put and the frame follows
                        // the pull: the same stretch the artist page uses on its portrait cover.
                        transformOrigin = TransformOrigin(0.5f, 1f)
                        val scale = 1f + drawnTop.coerceAtLeast(0f) / size.height.coerceAtLeast(1f)
                        scaleX = scale
                        scaleY = scale
                    },
            )
        }
    }
}

@Composable
private fun PlaylistCover(
    style: PlaylistCoverStyle,
    portrait: Boolean,
    cover: String,
    coverList: List<String>,
    size: Dp? = null,
    isLoading: Boolean = false,
    motionUrl: String? = null,
    tallMotion: Boolean = false,
    /** The page has already shown this clip once; a re-created player must not fade again. */
    motionRevealed: Boolean = false,
    onMotionRevealed: () -> Unit = {},
    motionPlayerCache: MotionPlayerCache? = null,
) {
    val shape = ContinuousRoundedRectangle(if (portrait) 12.dp else 14.dp)
    androidx.compose.foundation.layout.Box(
        modifier =
            Modifier.testTag("DetailHeaderCover")
                .then(
                    if (size != null) Modifier.width(size)
                    else Modifier.fillMaxWidth(if (portrait) 0.8f else 0.68f).widthIn(max = 300.dp)
                )
                .aspectRatio(if (tallMotion && motionUrl != null) 3f / 4f else 1f)
                .dropShadow(
                    shape = shape,
                    shadow =
                        Shadow(
                            radius = 18.dp,
                            color = Color.Black.copy(alpha = 0.16f),
                            offset = DpOffset.Zero,
                        ),
                )
                .clip(shape)
                .homeArtworkBorder(shape)
    ) {
        if (isLoading) {
            Box(
                Modifier.fillMaxSize()
                    .background(LocalGlassColors.current.content.copy(alpha = 0.15f))
            )
        } else
            when (style) {
                PlaylistCoverStyle.Cover ->
                    AsyncImage(
                        model = cover.appleArtworkEdge(DETAIL_COVER_EDGE),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )

                PlaylistCoverStyle.FirstSongImage ->
                    AsyncImage(
                        model = (coverList.firstOrNull() ?: cover).appleArtworkEdge(DETAIL_COVER_EDGE),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )

                PlaylistCoverStyle.Combination -> {
                    if (coverList.size < 5) {
                        AsyncImage(
                            model = cover.appleArtworkEdge(DETAIL_COVER_EDGE),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize(),
                        )
                    } else {
                        FinalPerfectCollage(
                            imageUrls = coverList,
                            modifier = Modifier.matchParentSize(),
                        )
                    }
                }
            }
        // The still cover stays underneath until the first frame of the clip is drawn.
        MotionArtwork(
            url = motionUrl,
            modifier = Modifier.matchParentSize(),
            revealed = motionRevealed,
            onRevealed = onMotionRevealed,
            playerCache = motionPlayerCache,
        )
    }
}

/** Official uber header: the text block starts one 1:1 cover-height plus 15dp below the frame's top. */
private val HERO_TEXT_TOP_GAP = 15.dp

/** The official header paints its caption block white over the frame, in both themes. */
private val HeroPrimaryText = Color.White

/** The caption line is a touch dimmer than the title and the artist. */
private val HeroSecondaryText = Color.White.copy(alpha = 0.85f)

/** Official text column inset (default_padding). */
private val HERO_TEXT_PADDING = 16.dp

/** Official extend_color_gradient height: a fixed 250dp band at the frame's bottom edge. */
private val HERO_BOTTOM_FADE = 250.dp

/** Official collection_header_uber_toolbar_gradient height: 120dp under the status bar. */
private val HERO_TOP_SCRIM = 120.dp

/** Official playback_buttons_uber margin: 16dp above and below. */
private val HERO_ACTION_GAP = 16.dp

/** A full-bleed hero is fetched at this many pixels on its long side; a card cover at a little less. */
private const val HERO_COVER_EDGE = 1600

private const val DETAIL_COVER_EDGE = 1200

@Composable
private fun buildPlaylistMetadata(
    count: Int,
    playCount: Long,
    subscribeCount: Long,
): String {
    val songs = stringResource(R.string.playlist_song_count, count)
    val played = if (playCount >= 0) {
        stringResource(R.string.song_wiki_play_count, formatCompactCount(playCount))
    } else {
        null
    }
    return listOfNotNull(songs, played).joinToString(" · ")
}

internal fun formatCompactCount(value: Long): String = when {
    value >= 100_000_000L ->
        String.format(java.util.Locale.getDefault(), "%.1f亿", value / 100_000_000.0)
    value >= 10_000L ->
        String.format(java.util.Locale.getDefault(), "%.1f万", value / 10_000.0)
    else -> value.toString()
}
