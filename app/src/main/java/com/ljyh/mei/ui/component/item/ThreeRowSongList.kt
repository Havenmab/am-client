package com.ljyh.mei.ui.component.item

import com.ljyh.mei.ui.component.playlist.songListDividerColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PageSize
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.foundation.layout.offset
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import com.ljyh.mei.R
import io.github.neoruaa.glasmio.icons.SfIcon
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.constants.songListCoverSize
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.constants.HomeSongActionSize
import com.ljyh.mei.constants.songListCoverCornerRadius
import com.ljyh.mei.constants.HomeSongCoverSize
import com.ljyh.mei.constants.HomeSongRowSpacing
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.ui.component.copyNameActions
import com.ljyh.mei.ui.component.home.homeArtworkBorder
import com.ljyh.mei.ui.component.playlist.PlayingImageView
import com.ljyh.mei.ui.component.playlist.TrackPlaybackWave
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.glass.GlasmioMenuAnchorState
import io.github.neoruaa.glasmio.glass.glasmioMenuAnchor
import io.github.neoruaa.glasmio.glass.rememberGlasmioMenuAnchorState
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalContentPadding
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalEdgeToEdge

internal val ThreeRowSongListHeight: Dp
    get() = HomeSongCoverSize * 3 + HomeSongRowSpacing * 2

/** The home feed and artist catalog share row dimensions and separator placement. */
@Composable
internal fun HomeSongColumn(
    itemCount: Int,
    modifier: Modifier = Modifier,
    coverSize: Dp = songListCoverSize(rememberDeviceInfo().usesWideLayout),
    itemContent: @Composable (Int) -> Unit,
) {
    Column(modifier) {
        repeat(itemCount) { index ->
            itemContent(index)
            if (index < itemCount - 1) {
                Box(Modifier.fillMaxWidth().height(HomeSongRowSpacing)) {
                    HorizontalDivider(
                        modifier =
                            Modifier.align(Alignment.Center)
                                .padding(start = coverSize + 12.dp),
                        thickness = 0.5.dp,
                        color = songListDividerColor(),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ThreeRowSongList(
    itemCount: Int,
    columnWidth: Dp,
    columnSpacing: Dp,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
    coverSize: Dp = songListCoverSize(rememberDeviceInfo().usesWideLayout),
    itemContent: @Composable (Int) -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { (itemCount + 2) / 3 })
    HorizontalPager(
        state = pagerState,
        modifier = modifier.glasmioHorizontalEdgeToEdge().fillMaxWidth(),
        pageSize = PageSize.Fixed(columnWidth),
        contentPadding = glasmioHorizontalContentPadding(contentPadding),
        pageSpacing = columnSpacing,
        verticalAlignment = Alignment.Top,
    ) { column ->
        HomeSongColumn(minOf(3, itemCount - column * 3), Modifier.width(columnWidth), coverSize) { row ->
            itemContent(column * 3 + row)
        }
    }
}

@Composable
internal fun HomeSongListRow(
    coverUrl: String,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    onMore: (Rect) -> Unit,
    moreModifier: Modifier = Modifier,
    coverSize: Dp = songListCoverSize(rememberDeviceInfo().usesWideLayout),
    isPlaying: Boolean = false,
    menuAnchorState: TrackMenuAnchorState? = null,
    trackRef: TrackRef? = null,
    hasAlternateVersion: Boolean = false,
) {
    val landscape = rememberDeviceInfo().usesWideLayout
    val shape = remember(landscape) { ContinuousRoundedRectangle(songListCoverCornerRadius(landscape)) }
    val moreLabel = stringResource(R.string.more_actions_title)
    val alternateVersion = trackAlternateVersionAction(trackRef, title, hasAlternateVersion)
    val configuration = LocalViewConfiguration.current
    val actionConfiguration =
        remember(configuration) {
            object : ViewConfiguration by configuration {
                override val minimumTouchTargetSize = DpSize(HomeSongActionSize, HomeSongActionSize)
            }
        }
    Row(
        Modifier.fillMaxWidth()
            .copyNameActions(
                trackName = title,
                artistName = subtitle,
                enabled = true,
            )
            .clickable(interactionSource = null, indication = null, onClick = alternateVersion?.onRowClick ?: onClick),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(coverSize)
                // Cache the static squircle-clipped artwork + border tile in a GPU layer to avoid
                // per-frame SW path mask texture uploads while scrolling the home feed.
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .clip(shape)
                .homeArtworkBorder(shape),
        ) {
            PlayingImageView(imageUrl = coverUrl, isPlaying = false, modifier = Modifier.matchParentSize())
            if (isPlaying) {
                Box(
                    Modifier.matchParentSize().background(Color.Black.copy(alpha = 0.35f)),
                    contentAlignment = Alignment.Center,
                ) {
                    TrackPlaybackWave(Color.White)
                }
            }
        }
        Column(Modifier.weight(1f)) {
            MediaRowName(
                text = title,
                color = MaterialTheme.colorScheme.onSurface,
                style = LocalTextStyle.current.copy(
                    fontSize = if (landscape) 16.sp else 14.sp,
                    lineHeight = if (landscape) LocalTextStyle.current.lineHeight else 19.sp,
                    fontWeight = FontWeight.Normal,
                ),
                copyAction = R.string.track_action_copy_name,
            )
            val subtitleColor = MaterialTheme.colorScheme.onSurfaceVariant
            AlternateVersionSubtitle(
                showBadge = alternateVersion != null,
                color = subtitleColor,
                onBadgeClick = alternateVersion?.onBadgeClick,
            ) {
                MediaRowName(
                    text = subtitle,
                    color = subtitleColor,
                    style = LocalTextStyle.current.copy(
                        fontSize = if (landscape) 13.sp else 12.sp,
                        lineHeight = if (landscape) LocalTextStyle.current.lineHeight else 17.sp,
                    ),
                    copyAction = R.string.artist_action_copy_name,
                )
            }
        }
        CompositionLocalProvider(LocalViewConfiguration provides actionConfiguration) {
            TrackMenuTrigger(menuAnchorState, onMore) { trigger, openMenu ->
                Box(
                    modifier = moreModifier.size(HomeSongActionSize).offset(x = (-6).dp)
                        .clip(CircleShape)
                        .then(trigger)
                        .clickable(
                            interactionSource = null, indication = null, role = Role.Button,
                            onClick = openMenu,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    SfIcon("ellipsis", moreLabel, size = 18.dp, tint = LocalGlassColors.current.secondaryContent)
                }
            }
        }
    }
}

/** Each row records its own button. The popup uses only the source that opened it. */
class TrackMenuAnchorState internal constructor() {
    private var selection by mutableStateOf<Pair<Rect, GlasmioMenuAnchorState>?>(null)

    internal fun select(bounds: Rect, source: GlasmioMenuAnchorState) {
        selection = bounds to source
    }

    internal fun sourceFor(bounds: Rect?): GlasmioMenuAnchorState? =
        selection?.takeIf { it.first == bounds }?.second
}

@Composable
internal fun rememberTrackMenuAnchorState(): TrackMenuAnchorState =
    remember { TrackMenuAnchorState() }

@Composable
internal fun TrackMenuTrigger(
    menuAnchorState: TrackMenuAnchorState?,
    onMore: (Rect) -> Unit,
    content: @Composable (Modifier, () -> Unit) -> Unit,
) {
    val source = if (menuAnchorState != null) rememberGlasmioMenuAnchorState() else null
    var bounds by remember { mutableStateOf(Rect.Zero) }
    val openMenu: () -> Unit = {
        val anchor = bounds
        if (!anchor.isEmpty) {
            if (source != null) menuAnchorState?.select(anchor, source)
            onMore(anchor)
        }
    }
    val position = Modifier.onGloballyPositioned { bounds = it.boundsInWindow() }
    val trigger = if (source == null) position else {
        position.glasmioMenuAnchor(source, openMenu)
    }
    content(trigger, openMenu)
}
