package com.ljyh.mei.ui.screen.source

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.R
import com.ljyh.mei.constants.HomeRowHorizontalPadding
import com.ljyh.mei.source.api.FeedKind
import com.ljyh.mei.source.api.SourceFeedCard
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.ui.component.home.CardExtInfo
import com.ljyh.mei.ui.component.home.HomeCoverImage
import com.ljyh.mei.ui.component.home.RecommendCard
import com.ljyh.mei.ui.component.home.homeArtworkBorder
import com.ljyh.mei.ui.navigation.MeiNavigator
import com.ljyh.mei.ui.screen.NavigationBuilder
import com.ljyh.mei.ui.screen.Screen
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import timber.log.Timber

/** Brand gradients for stations the feed could not illustrate; chosen by id so a station keeps one colour. */
private val StationCardGradients = listOf(
    Color(0xFFD93A5C) to Color(0xFF7A2740),
    Color(0xFF3C5BD6) to Color(0xFF232F72),
    Color(0xFFB4C22E) to Color(0xFF5E6D18),
    Color(0xFFC23A22) to Color(0xFF5E2415),
    Color(0xFF2E9B72) to Color(0xFF175443),
    Color(0xFF6B4BC9) to Color(0xFF32246B),
)

/**
 * A station the feed published without artwork keeps its identity in a stable gradient tile: the name sits
 * inside the tile, the caption below repeats it like every other square shelf card.
 */
@Composable
internal fun SourceFeedStationCard(
    card: SourceFeedCard,
    subtitle: String?,
    cardSize: Dp,
    onClick: () -> Unit,
) {
    val gradient = remember(card.id) {
        val pair = StationCardGradients[(card.id.hashCode() and Int.MAX_VALUE) % StationCardGradients.size]
        Brush.verticalGradient(listOf(pair.first, pair.second))
    }
    Column(
        Modifier.width(cardSize).clickable(interactionSource = null, indication = null, onClick = onClick),
    ) {
        Box(
            modifier = Modifier
                .size(cardSize)
                .clip(ShelfCardShape)
                .homeArtworkBorder(ShelfCardShape)
                .background(gradient),
            contentAlignment = Alignment.BottomStart,
        ) {
            Text(
                card.title,
                modifier = Modifier.padding(10.dp),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            card.title,
            color = MaterialTheme.colorScheme.onSurface,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (subtitle != null) {
            Text(
                subtitle,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Episode rows: thumbnail, show name, episode title, one-line description and an overflow affordance.
 * The original fills three columns on a landscape tablet and one on a phone.
 */
@Composable
internal fun SourceFeedRowList(
    cards: List<SourceFeedCard>,
    columns: Int,
    onOpen: (SourceFeedCard) -> Unit,
    onMore: (SourceFeedCard) -> Unit,
) {
    val columnGap = 24.dp
    val dividerColor = shelfDividerColor()
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = HomeRowHorizontalPadding),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        cards.chunked(columns.coerceAtLeast(1)).forEachIndexed { rowIndex, row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(columnGap)) {
                row.forEachIndexed { index, card ->
                    Box(Modifier.weight(1f)) {
                        SourceFeedRowItem(
                            card = card,
                            showDivider = rowIndex * columns + index < cards.lastIndex,
                            dividerColor = dividerColor,
                            onOpen = onOpen,
                            onMore = onMore,
                        )
                    }
                }
                repeat(columns - row.size) { Spacer(Modifier.weight(1f)) }
            }
        }
    }
}

@Composable
private fun SourceFeedRowItem(
    card: SourceFeedCard,
    showDivider: Boolean,
    dividerColor: Color,
    onOpen: (SourceFeedCard) -> Unit,
    onMore: (SourceFeedCard) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().clickable { onOpen(card) }.padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.size(72.dp).clip(ShelfCardShape).homeArtworkBorder(ShelfCardShape)) {
                HomeCoverImage(
                    model = card.artworkUrl.takeIf(String::isNotBlank),
                    modifier = Modifier.matchParentSize().clip(ShelfCardShape),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                if (card.subtitle.isNotBlank()) {
                    Text(
                        card.subtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    card.title,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 16.sp,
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
            Spacer(Modifier.width(4.dp))
            SfIcon(
                SfSymbol.Ellipsis,
                stringResource(R.string.source_feed_row_more),
                modifier = Modifier.clip(CircleShape).clickable { onMore(card) }.padding(6.dp),
                size = 18.dp,
                tint = LocalGlassColors.current.tertiaryContent,
            )
        }
        if (showDivider) {
            HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
        }
    }
}

/** Text-only link list ("More to Explore"): a title per line, separated by hairlines. */
@Composable
internal fun SourceFeedLinkList(
    cards: List<SourceFeedCard>,
    onOpen: (SourceFeedCard) -> Unit,
) {
    val dividerColor = shelfDividerColor()
    Column(Modifier.fillMaxWidth().padding(horizontal = HomeRowHorizontalPadding)) {
        cards.forEachIndexed { index, card ->
            Text(
                card.title,
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpen(card) }
                    .padding(vertical = 14.dp),
                color = MaterialTheme.colorScheme.onSurface,
                fontSize = 16.sp,
            )
            if (index < cards.lastIndex) {
                HorizontalDivider(thickness = 0.5.dp, color = dividerColor)
            }
        }
    }
}

/**
 * The featured card of a recommendation shelf.
 *
 * A square cover keeps its shape on top of the card and the strip under it is filled from the cover's own
 * bottom edge, the way the original home card does it; a cover published at the card's shape fills it.
 */
@Composable
internal fun SourceFeedNoteCard(
    card: SourceFeedCard,
    cardWidth: Dp,
    cardHeight: Dp,
    loading: Boolean,
    active: Boolean = false,
    onClick: () -> Unit,
) {
    if (card.artworkAspect?.let { it in SQUARE_COVER_ASPECT } == true) {
        RecommendCard(
            cover = card.artworkUrl,
            extInfo = CardExtInfo(null, ""),
            isLoading = loading,
            cardWidth = cardWidth,
            cardHeight = cardHeight,
            onClick = onClick,
            caption = { SourceFeedHeroCaption(card, compact = true) },
        )
        return
    }
    val hasCaption = !card.eyebrow.isNullOrBlank() || !card.detail.isNullOrBlank()
    Box(
        modifier = Modifier
            .size(cardWidth, cardHeight)
            .clip(ContinuousRoundedRectangle(12.dp))
            .homeArtworkBorder(ContinuousRoundedRectangle(12.dp))
            .clickable(enabled = !loading, onClick = onClick),
    ) {
        HomeCoverImage(
            model = card.artworkUrl.takeIf(String::isNotBlank),
            modifier = Modifier.matchParentSize(),
        )
        val motionUrl = card.motionUrl
        if (active && motionUrl != null && !loading) {
            SourceFeedMotionCover(motionUrl, Modifier.matchParentSize())
        }
        if (hasCaption) {
            Box(
                Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            0.35f to Color.Transparent,
                            1f to Color.Black.copy(alpha = 0.72f),
                        ),
                    ),
            )
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(12.dp)) {
            SourceFeedHeroCaption(card, compact = false)
        }
    }
}

/** A cover within this range of width ÷ height is square, so the card keeps it whole on top. */
private val SQUARE_COVER_ASPECT = 0.9f..1.1f

/**
 * The badge, title and blurb of a featured card.
 *
 * [compact] is the size that fits the strip under a square cover; the full-bleed card has room for more.
 */
@Composable
private fun SourceFeedHeroCaption(card: SourceFeedCard, compact: Boolean) {
    card.eyebrow?.takeIf(String::isNotBlank)?.let { eyebrow ->
        Text(
            eyebrow,
            color = Color.White.copy(alpha = 0.9f),
            fontSize = if (compact) 11.sp else 12.sp,
            lineHeight = if (compact) 14.sp else 16.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
    Text(
        card.title,
        color = Color.White,
        fontSize = if (compact) 16.sp else 19.sp,
        lineHeight = if (compact) 19.sp else 23.sp,
        fontWeight = FontWeight.Bold,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
    )
    card.detail?.takeIf(String::isNotBlank)?.let { detail ->
        Text(
            detail,
            color = Color.White.copy(alpha = 0.88f),
            fontSize = if (compact) 12.sp else 13.sp,
            lineHeight = if (compact) 15.sp else 17.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Every feed card ends in one of six targets. The feed page and its shelf page share this so a card
 * behaves the same wherever it is opened; only the queue action stays with the page that owns it.
 */
internal fun openSourceFeedTarget(
    target: SourceFeedTarget,
    providerId: String,
    context: Context,
    nav: MeiNavigator,
    openShelf: (String) -> Unit,
) {
    when (target) {
        is SourceFeedTarget.Content -> navigateSourceContent(nav, target.ref)
        is SourceFeedTarget.Route -> nav.navigate(
            NavigationBuilder(target.route).apply {
                addQuery("providerId", Uri.encode(providerId))
                target.parameters.forEach { (key, value) -> addQuery(key, Uri.encode(value)) }
            }.build(),
        )
        // Personal and similar radio are gone with the source playback features.
        is SourceFeedTarget.Radio -> Unit
        // Station playback needs the owner's DRM path, so the tap is acknowledged instead of failing silently.
        is SourceFeedTarget.Station -> Toast.makeText(
            context,
            R.string.source_station_unavailable,
            Toast.LENGTH_SHORT,
        ).show()
        is SourceFeedTarget.ExternalUrl -> {
            val uri = Uri.parse(target.url)
            if (uri.scheme == "https") {
                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri)) }
                    .onFailure {
                        Timber.tag("SourceFeed").d("external link unavailable (%s)", it.javaClass.simpleName)
                    }
            }
        }
        is SourceFeedTarget.Shelf -> openShelf(target.sectionId)
        // Playing a queue needs the feed page's player and view model, so that page handles it before
        // it gets here; the branch only keeps this when exhaustive.
        is SourceFeedTarget.Queue -> Unit
    }
}

/** The full view of one shelf: the same feed page, addressed by its section id. */
internal fun navigateSourceShelf(
    nav: MeiNavigator,
    providerId: String,
    kind: FeedKind,
    categoryId: String?,
    sectionId: String,
) {
    Screen.SourceShelf.navigate(nav) {
        addPath(Uri.encode(providerId))
        addPath(kind.name)
        addPath(Uri.encode(sectionId))
        addQuery("categoryId", Uri.encode(categoryId.orEmpty()))
    }
}

/** Columns a shelf grid falls back to per device class; phones keep two square cells per row. */
internal fun sourceShelfColumns(isTablet: Boolean): Int = if (isTablet) { 5 } else { 2 }

/** The device class decides how many episode rows sit side by side. */
internal fun sourceRowColumns(isTablet: Boolean, landscape: Boolean): Int =
    if (isTablet && landscape) { 3 } else { 1 }
