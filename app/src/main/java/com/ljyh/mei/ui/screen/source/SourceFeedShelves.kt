package com.ljyh.mei.ui.screen.source

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.R
import com.ljyh.mei.constants.HomeRowHorizontalPadding
import com.ljyh.mei.constants.HomeSectionTitlePadding
import com.ljyh.mei.constants.homeCardSpacing
import com.ljyh.mei.source.api.SourceFeedCard
import com.ljyh.mei.source.api.SourceFeedSection
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.ui.component.home.HomeCoverImage
import com.ljyh.mei.ui.component.home.homeArtworkBorder
import com.ljyh.mei.ui.component.home.rememberHomeRowFlingBehavior
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.swipeBackExcluded
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalContentPadding
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalEdgeToEdge

/** Square shelf cards keep the artwork radius of the home cards they sit next to. */
internal val ShelfCardShape = ContinuousRoundedRectangle(6.dp)

/** Wide (16:9) shelf cards read as one block, so their radius is a little larger. */
internal val ShelfWideShape = ContinuousRoundedRectangle(10.dp)

/** Line colour of the row and link lists; the original separates every entry by one hairline. */
@Composable
internal fun shelfDividerColor(): Color =
    MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)

/**
 * The section header.
 *
 * The chevron only appears when the feed published a see-all target, and the whole row is the button for it.
 * A shelf that borrows another item's title ("more like …") carries a thumbnail and a small label instead,
 * following the original home page.
 */
@Composable
internal fun SourceFeedSectionHeader(
    section: SourceFeedSection,
    onSeeAll: (SourceFeedTarget) -> Unit,
) {
    if (section.title.isBlank()) return
    val seeAll = section.seeAll
    val chevron = LocalGlassColors.current.tertiaryContent
    val open: (() -> Unit)? = remember(seeAll, onSeeAll) {
        if (seeAll == null) null else ({ onSeeAll(seeAll) })
    }
    val rowModifier = Modifier
        .fillMaxWidth()
        .then(if (open != null) Modifier.clickable(onClick = open) else Modifier)
        .padding(horizontal = HomeRowHorizontalPadding, vertical = HomeSectionTitlePadding)
    if (section.titleReferencesItem) {
        Row(modifier = rowModifier, verticalAlignment = Alignment.CenterVertically) {
            if (section.titleArtworkUrl.isNotBlank()) {
                Box(Modifier.size(30.dp).clip(ShelfCardShape).homeArtworkBorder(ShelfCardShape)) {
                    HomeCoverImage(section.titleArtworkUrl, Modifier.matchParentSize().clip(ShelfCardShape))
                }
                Spacer(Modifier.width(10.dp))
            }
            Column {
                Text(
                    stringResource(R.string.source_feed_more_like),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    maxLines = 1,
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        section.title,
                        modifier = Modifier.weight(1f, fill = false),
                        color = MaterialTheme.colorScheme.onBackground,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (seeAll != null) {
                        Spacer(Modifier.width(6.dp))
                        SfIcon("chevron.forward", null, size = 14.dp, tint = chevron)
                    }
                }
            }
        }
    } else {
        Row(modifier = rowModifier, verticalAlignment = Alignment.CenterVertically) {
            Text(
                section.title,
                modifier = Modifier.weight(1f, fill = false),
                color = MaterialTheme.colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (seeAll != null) {
                Spacer(Modifier.width(6.dp))
                SfIcon("chevron.forward", null, size = 14.dp, tint = chevron)
            }
        }
    }
}

/** Square logo tiles: six across on a tablet, three on a phone, never captioned. */
@Composable
internal fun SourceFeedTileRow(
    cards: List<SourceFeedCard>,
    availableWidth: Dp,
    isTablet: Boolean,
    onOpen: (SourceFeedCard) -> Unit,
) {
    val perRow = if (isTablet) { 6 } else { 3 }
    val gap = 12.dp
    val tileSize = if (availableWidth == Dp.Unspecified) {
        150.dp
    } else {
        ((availableWidth - HomeRowHorizontalPadding * 2 - gap * (perRow - 1)) / perRow).coerceIn(72.dp, 190.dp)
    }
    val state = rememberLazyListState()
    LazyRow(
        state = state,
        flingBehavior = rememberHomeRowFlingBehavior(state),
        modifier = Modifier.fillMaxWidth().glasmioHorizontalEdgeToEdge().swipeBackExcluded(),
        contentPadding = glasmioHorizontalContentPadding(PaddingValues(horizontal = HomeRowHorizontalPadding)),
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        items(cards, key = { it.id }) { card -> SourceFeedLogoTile(card, tileSize, onOpen) }
    }
}

@Composable
private fun SourceFeedLogoTile(card: SourceFeedCard, size: Dp, onOpen: (SourceFeedCard) -> Unit) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(ShelfCardShape)
            .homeArtworkBorder(ShelfCardShape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .clickable(interactionSource = null, indication = null) { onOpen(card) }
            .padding(10.dp),
    ) {
        // Station logos are drawn with a transparent margin, so they are fitted, never cropped.
        AsyncImage(
            model = card.artworkUrl.takeIf(String::isNotBlank),
            contentDescription = card.title.ifBlank { null },
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
        )
    }
}

/**
 * One large card per station: the logo sits on the card's own surface, the schedule line, name and
 * description read in the panel below it. Sized so a landscape tablet shows three cards and a peek.
 */
@Composable
internal fun SourceFeedFeatureRow(
    cards: List<SourceFeedCard>,
    availableWidth: Dp,
    onOpen: (SourceFeedCard) -> Unit,
) {
    val gap = 16.dp
    val cardWidth = if (availableWidth == Dp.Unspecified) {
        320.dp
    } else {
        ((availableWidth - HomeRowHorizontalPadding * 2 - gap) / 3).coerceIn(240.dp, 400.dp)
    }
    val state = rememberLazyListState()
    LazyRow(
        state = state,
        flingBehavior = rememberHomeRowFlingBehavior(state),
        modifier = Modifier.fillMaxWidth().glasmioHorizontalEdgeToEdge().swipeBackExcluded(),
        contentPadding = glasmioHorizontalContentPadding(PaddingValues(horizontal = HomeRowHorizontalPadding)),
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        items(cards, key = { it.id }) { card ->
            Column(
                modifier = Modifier
                    .width(cardWidth)
                    .clip(ShelfWideShape)
                    .homeArtworkBorder(ShelfWideShape)
                    .background(MaterialTheme.colorScheme.surface)
                    .clickable(interactionSource = null, indication = null) { onOpen(card) },
            ) {
                // Station logos are drawn on white, so the artwork area stays on the card surface.
                Box(Modifier.fillMaxWidth().aspectRatio(1.5f).padding(16.dp)) {
                    AsyncImage(
                        // The station glyph is a white mark meant for a dark surface, so the cover wins
                        // whenever the station published one.
                        model = card.artworkUrl.takeIf(String::isNotBlank)
                            ?: card.iconUrl.takeIf(String::isNotBlank),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        // A station cover is a wide banner with its logo in the middle: cropping its sides
                        // is what makes the logo fill the card the way the original does.
                        contentScale = if (card.target is SourceFeedTarget.Station) ContentScale.Crop else ContentScale.Fit,
                    )
                }
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                ) {
                    card.eyebrow?.takeIf(String::isNotBlank)?.let { eyebrow ->
                        Text(
                            eyebrow,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    Text(
                        card.title,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    card.detail?.takeIf(String::isNotBlank)?.let { detail ->
                        Text(
                            detail,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                            lineHeight = 17.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** 16:9 cards (interviews, videos) with the title and its show under the artwork. */
@Composable
internal fun SourceFeedWideRow(
    cards: List<SourceFeedCard>,
    isTablet: Boolean,
    onOpen: (SourceFeedCard) -> Unit,
) {
    val cardWidth = if (isTablet) { 184.dp } else { 160.dp }
    val state = rememberLazyListState()
    LazyRow(
        state = state,
        flingBehavior = rememberHomeRowFlingBehavior(state),
        modifier = Modifier.fillMaxWidth().glasmioHorizontalEdgeToEdge().swipeBackExcluded(),
        contentPadding = glasmioHorizontalContentPadding(PaddingValues(horizontal = HomeRowHorizontalPadding)),
        horizontalArrangement = Arrangement.spacedBy(homeCardSpacing(isTablet)),
    ) {
        items(cards, key = { it.id }) { card ->
            Column(Modifier.width(cardWidth).clickable { onOpen(card) }) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                    HomeCoverImage(
                        model = card.artworkUrl.takeIf(String::isNotBlank),
                        modifier = Modifier
                            .matchParentSize()
                            .clip(ShelfWideShape)
                            .homeArtworkBorder(ShelfWideShape),
                    )
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    card.title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (card.subtitle.isNotBlank()) {
                    Text(
                        card.subtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

/**
 * The editorial tiles the original Browse page leads with: badge, title and curator above a 16:9 card,
 * one recommended line written over the artwork's bottom edge.
 */
@Composable
internal fun SourceFeedEditorialRow(
    cards: List<SourceFeedCard>,
    availableWidth: Dp,
    isTablet: Boolean,
    onOpen: (SourceFeedCard) -> Unit,
) {
    val gap = 16.dp
    val cardWidth = when {
        availableWidth == Dp.Unspecified -> 320.dp
        isTablet -> ((availableWidth - HomeRowHorizontalPadding * 2 - gap * 2) / 3).coerceIn(240.dp, 440.dp)
        else -> availableWidth - HomeRowHorizontalPadding * 2
    }
    val state = rememberLazyListState()
    LazyRow(
        state = state,
        flingBehavior = rememberHomeRowFlingBehavior(state),
        modifier = Modifier.fillMaxWidth().glasmioHorizontalEdgeToEdge().swipeBackExcluded(),
        contentPadding = glasmioHorizontalContentPadding(PaddingValues(horizontal = HomeRowHorizontalPadding)),
        horizontalArrangement = Arrangement.spacedBy(gap),
    ) {
        items(cards, key = { it.id }) { card ->
            Column(Modifier.width(cardWidth).clickable { onOpen(card) }) {
                card.eyebrow?.takeIf(String::isNotBlank)?.let { eyebrow ->
                    Text(
                        eyebrow.uppercase(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        letterSpacing = 0.6.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    card.title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (card.subtitle.isNotBlank()) {
                    Text(
                        card.subtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 14.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                    HomeCoverImage(
                        model = card.artworkUrl.takeIf(String::isNotBlank),
                        modifier = Modifier
                            .matchParentSize()
                            .clip(ShelfWideShape)
                            .homeArtworkBorder(ShelfWideShape),
                    )
                    card.tagline?.takeIf(String::isNotBlank)?.let { tagline ->
                        Box(
                            Modifier
                                .matchParentSize()
                                .background(
                                    Brush.verticalGradient(
                                        0.45f to Color.Transparent,
                                        1f to Color.Black.copy(alpha = 0.62f),
                                    ),
                                ),
                        )
                        Text(
                            tagline,
                            modifier = Modifier.align(Alignment.BottomStart).padding(12.dp),
                            color = Color.White,
                            fontSize = 13.sp,
                            lineHeight = 17.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
