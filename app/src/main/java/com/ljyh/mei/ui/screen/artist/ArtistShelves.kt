package com.ljyh.mei.ui.screen.artist

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.R
import com.ljyh.mei.constants.DetailPageHorizontalPadding
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.mediaId
import com.ljyh.mei.source.api.SourceAlbumInfo
import com.ljyh.mei.source.api.SourceArtistInfo
import com.ljyh.mei.source.api.SourcePlaylist
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.ui.component.home.homeArtworkBorder
import com.ljyh.mei.ui.component.item.FixedCardCaption
import com.ljyh.mei.ui.component.item.HomeSongColumn
import com.ljyh.mei.ui.component.item.HomeSongListRow
import com.ljyh.mei.ui.component.item.TrackMenuAnchorState
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.ui.component.playlist.FavoriteTrackStar
import com.ljyh.mei.ui.screen.playlist.component.DetailTrackRow
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.core.swipeBackExcluded
import com.ljyh.mei.ui.component.home.rememberHomeRowFlingBehavior
import com.ljyh.mei.ui.component.utils.horizontalBleed
import com.ljyh.mei.ui.local.LocalDetailContentInset
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalContentPadding
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalEdgeToEdge
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Which artist page a screen draws: the phone sheet (one column of full-width rows) or the regular
 * page the original client uses on a tablet and in landscape, where shelves sit in fixed columns.
 */
internal enum class ArtistPageMode { PHONE, WIDE }

internal val ArtistPageMode.wide: Boolean get() = this == ArtistPageMode.WIDE

/** A tablet page is the regular layout in both orientations, so the switch is the window, not rotation. */
@Composable
internal fun rememberArtistPageMode(): ArtistPageMode {
    val device = rememberDeviceInfo()
    return remember(device.isTablet, device.isLandscape) {
        if (device.isTablet || device.isLandscape) ArtistPageMode.WIDE else ArtistPageMode.PHONE
    }
}

private val ArtistShelfShape: Shape = ContinuousRoundedRectangle(8.dp)
private val ArtistShelfCardGap = 12.dp
private val ArtistWideCardGap = 16.dp
private val ArtistShelfMinCard = 132.dp
private val ArtistShelfMaxCard = 240.dp
private const val ArtistShelfMaxColumns = 6
private val ArtistShelfStrokeWidth = 0.5.dp

internal fun artistShelfPadding(mode: ArtistPageMode): Dp =
    if (mode.wide) DetailPageHorizontalPadding else 20.dp

internal fun artistShelfGap(mode: ArtistPageMode): Dp =
    if (mode.wide) ArtistWideCardGap else ArtistShelfCardGap

/** How many cards fit in a shelf row before it starts scrolling. */
internal fun shelfColumns(width: Dp, mode: ArtistPageMode, minCard: Dp = ArtistShelfMinCard): Int {
    val gap = artistShelfGap(mode)
    return ((width - artistShelfPadding(mode) * 2 + gap) / (minCard + gap)).toInt()
        .coerceIn(2, ArtistShelfMaxColumns)
}

private fun shelfCardWidth(width: Dp, mode: ArtistPageMode, columns: Int): Dp {
    val available = width - artistShelfPadding(mode) * 2 - artistShelfGap(mode) * (columns - 1).toFloat()
    return (available / columns.toFloat()).coerceIn(ArtistShelfMinCard, ArtistShelfMaxCard)
}

/** The year an album came out, for the caption under its cover. */
@Composable
internal fun albumReleaseYear(album: SourceAlbumInfo): String {
    val published = album.publishedAtMs?.takeIf { it > 0 } ?: return ""
    return remember(published) { SimpleDateFormat("yyyy", Locale.getDefault()).format(Date(published)) }
}

/** A shelf title without the page's horizontal padding, for blocks that already sit in a column. */
@Composable
internal fun ArtistSectionLabel(title: String, onClick: (() -> Unit)? = null, topPadding: Dp = 8.dp) {
    val colors = LocalGlassColors.current
    Row(
        Modifier.fillMaxWidth().padding(top = topPadding, bottom = 8.dp).then(
            if (onClick != null) Modifier.clickable(interactionSource = null, indication = null, onClick = onClick)
            else Modifier,
        ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, lineHeight = 24.sp),
            fontWeight = FontWeight.Bold,
            color = colors.content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (onClick != null) {
            Spacer(Modifier.width(6.dp))
            SfIcon("chevron.forward", null, size = 18.dp, weight = FontWeight.SemiBold,
                tint = colors.secondaryContent)
        }
    }
}

/** What an album card says under its cover: the release year, or the artist on a mixed shelf. */
internal enum class ArtistAlbumCaption { YEAR, ARTIST, TRACKS }

@Composable
private fun albumCaption(album: SourceAlbumInfo, year: String, caption: ArtistAlbumCaption): String =
    when (caption) {
        ArtistAlbumCaption.YEAR -> year
        ArtistAlbumCaption.ARTIST -> album.artists.joinToString(" / ") { it.name }
        // The client captions an "Other Versions" card with its track count.
        ArtistAlbumCaption.TRACKS -> stringResource(R.string.playlist_song_count, album.trackCount)
    }

private fun durationLabel(durationMs: Long): String {
    if (durationMs <= 0) return ""
    val seconds = durationMs / 1000
    return "%d:%02d".format(seconds / 60, seconds % 60)
}

/** A shelf row that shares its width among the cards, and scrolls when there are more than fit. */
@Composable
private fun ArtistShelfRow(
    mode: ArtistPageMode,
    minCard: Dp = ArtistShelfMinCard,
    /** Overrides the shelf inset, for pages whose list already carries its own padding. */
    horizontalPadding: Dp? = null,
    content: LazyListScope.(cardWidth: Dp) -> Unit,
) {
    // A page that pads its own list hands that padding to the row: the row widens through it so its cards
    // can pass the inset and reach the screen's edges, instead of being cut off at it.
    val bleed = LocalDetailContentInset.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val inset = horizontalPadding ?: bleed.takeIf { it > 0.dp } ?: artistShelfPadding(mode)
        val cardWidth = shelfCardWidth(maxWidth, mode, shelfColumns(maxWidth, mode, minCard))
        val state = rememberLazyListState()
        LazyRow(
            state = state,
            // One card per fling, with a drag that stops short springing back, the way the home rows go.
            flingBehavior = rememberHomeRowFlingBehavior(state),
            modifier = Modifier.fillMaxWidth().glasmioHorizontalEdgeToEdge().swipeBackExcluded()
                .horizontalBleed(bleed),
            contentPadding = glasmioHorizontalContentPadding(
                PaddingValues(horizontal = inset),
            ),
            horizontalArrangement = Arrangement.spacedBy(artistShelfGap(mode)),
        ) {
            content(cardWidth)
        }
    }
}

@Composable
private fun ArtistCoverCard(
    title: String,
    subtitle: String,
    artworkUrl: String,
    width: Dp,
    onClick: () -> Unit,
) {
    Column(Modifier.width(width).clickable(interactionSource = null, indication = null, onClick = onClick)) {
        AsyncImage(
            model = artworkUrl,
            contentDescription = title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(width).clip(ArtistShelfShape).homeArtworkBorder(ArtistShelfShape)
                .background(MaterialTheme.colorScheme.surfaceVariant),
        )
        Spacer(Modifier.height(6.dp))
        FixedCardCaption(title = title, subtitle = subtitle)
    }
}

/** Cover, title, artist and year: the unit an album shelf is made of. */
@Composable
private fun ArtistAlbumCard(
    album: SourceAlbumInfo,
    width: Dp,
    caption: ArtistAlbumCaption,
    onClick: () -> Unit,
) {
    ArtistCoverCard(
        title = album.title,
        subtitle = albumCaption(album, albumReleaseYear(album), caption),
        artworkUrl = album.artworkUrl,
        width = width,
        onClick = onClick,
    )
}

/** "Essential Albums": the cover with Apple's editorial note under it, so the row carries the text. */
@Composable
internal fun ArtistEssentialShelf(
    albums: List<SourceAlbumInfo>,
    mode: ArtistPageMode,
    onOpen: (SourceAlbumInfo) -> Unit,
) {
    // Four across on a tablet, matching the client's grid, rather than as many as would fit.
    ArtistShelfRow(mode, minCard = 200.dp) { cardWidth ->
        items(albums, key = { it.ref.albumId }) { album ->
            Column(
                Modifier.width(cardWidth).clickable(interactionSource = null, indication = null) {
                    onOpen(album)
                },
            ) {
                AsyncImage(
                    model = album.artworkUrl,
                    contentDescription = album.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(cardWidth).clip(ArtistShelfShape)
                        .homeArtworkBorder(ArtistShelfShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = album.title,
                    style = IosTypography.body.copy(fontSize = 13.sp, fontWeight = FontWeight.Medium),
                    color = LocalGlassColors.current.content,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                (album.summary ?: album.description)?.takeIf(String::isNotBlank)?.let { note ->
                    Spacer(Modifier.height(3.dp))
                    Text(
                        text = note,
                        style = IosTypography.caption,
                        color = LocalGlassColors.current.secondaryContent,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun ArtistAlbumShelf(
    albums: List<SourceAlbumInfo>,
    mode: ArtistPageMode,
    caption: ArtistAlbumCaption = ArtistAlbumCaption.YEAR,
    horizontalPadding: Dp? = null,
    onOpen: (SourceAlbumInfo) -> Unit,
) {
    ArtistShelfRow(mode, horizontalPadding = horizontalPadding) { cardWidth ->
        items(albums, key = { it.ref.albumId }) { album ->
            ArtistAlbumCard(album, cardWidth, caption) { onOpen(album) }
        }
    }
}

@Composable
internal fun ArtistPlaylistShelf(
    playlists: List<SourcePlaylist>,
    mode: ArtistPageMode,
    horizontalPadding: Dp? = null,
    onOpen: (SourcePlaylist) -> Unit,
) {
    ArtistShelfRow(mode, minCard = 150.dp, horizontalPadding = horizontalPadding) { cardWidth ->
        items(playlists, key = { it.ref.playlistId }) { playlist ->
            ArtistCoverCard(
                title = playlist.title,
                subtitle = playlist.creatorName.ifBlank { "" },
                artworkUrl = playlist.artworkUrl,
                width = cardWidth,
            ) { onOpen(playlist) }
        }
    }
}

/** Music videos are 16:9 clips, so they keep their own card instead of the square album unit. */
@Composable
internal fun ArtistVideoShelf(
    videos: List<Track>,
    mode: ArtistPageMode,
    onOpen: (Track) -> Unit,
) {
    ArtistShelfRow(mode, minCard = 200.dp) { cardWidth ->
        items(videos, key = { it.ref.trackId }) { video ->
            Column(
                Modifier.width(cardWidth).clickable(interactionSource = null, indication = null) {
                    onOpen(video)
                },
            ) {
                Box(
                    Modifier.width(cardWidth).aspectRatio(16f / 9f).clip(ArtistShelfShape)
                        .homeArtworkBorder(ArtistShelfShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                ) {
                    AsyncImage(
                        model = video.artworkUrl,
                        contentDescription = video.title,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                Spacer(Modifier.height(6.dp))
                FixedCardCaption(title = video.title, subtitle = durationLabel(video.durationMs))
            }
        }
    }
}

/** Similar artists: the round faces the client shows at the bottom of the page. */
@Composable
internal fun ArtistSimilarShelf(
    artists: List<SourceArtistInfo>,
    mode: ArtistPageMode,
    onOpen: (SourceArtistInfo) -> Unit,
) {
    ArtistShelfRow(mode, minCard = 108.dp) { cardWidth ->
        items(artists, key = { it.ref.artistId }) { similar ->
            Column(
                Modifier.width(cardWidth).clickable(interactionSource = null, indication = null) {
                    onOpen(similar)
                },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                AsyncImage(
                    model = similar.artworkUrl,
                    contentDescription = similar.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(cardWidth).clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceVariant),
                )
                Spacer(Modifier.height(8.dp))
                Text(
                    text = similar.name,
                    style = IosTypography.body.copy(fontSize = 13.sp),
                    color = LocalGlassColors.current.content,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * The "Latest Release" block of the regular page: cover beside its date, title and note. The client
 * puts it straight on the page background, so no panel is drawn behind it.
 */
@Composable
internal fun ArtistLatestReleaseCard(album: SourceAlbumInfo, paneWidth: Dp, onOpen: () -> Unit) {
    val colors = LocalGlassColors.current
    val coverWidth = (paneWidth * 0.42f).coerceIn(88.dp, 168.dp)
    Row(
        modifier = Modifier.width(paneWidth)
            .clickable(interactionSource = null, indication = null, onClick = onOpen),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        AsyncImage(
            model = album.artworkUrl,
            contentDescription = album.title,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(coverWidth).clip(ArtistShelfShape).homeArtworkBorder(ArtistShelfShape),
        )
        Column(Modifier.weight(1f)) {
            val date = remember(album.publishedAtMs) {
                album.publishedAtMs?.takeIf { it > 0 }
                    ?.let { DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(it)) }
            }
            date?.let {
                Text(it, style = IosTypography.caption, color = colors.secondaryContent)
                Spacer(Modifier.height(2.dp))
            }
            Text(
                text = album.title,
                style = IosTypography.headline.copy(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
                color = colors.content,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(R.string.playlist_song_count, album.trackCount),
                style = IosTypography.caption,
                color = colors.secondaryContent,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            album.description?.takeIf(String::isNotBlank)?.let { note ->
                Spacer(Modifier.height(6.dp))
                Text(
                    text = note,
                    style = IosTypography.caption,
                    color = colors.secondaryContent,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * Top songs: three rows of rows per column, with as many columns as fit scrolling sideways. The client
 * shows the same shelf on a phone and on a tablet, only the number of columns that fit changes.
 */
@Composable
internal fun ArtistTopSongsShelf(
    tracks: List<MediaMetadata>,
    favoriteIds: Set<String>,
    currentId: String?,
    playing: Boolean,
    mode: ArtistPageMode,
    visibleColumns: Int,
    onPlay: (Int) -> Unit,
    onMore: (MediaMetadata, Rect) -> Unit,
    menuAnchorState: TrackMenuAnchorState?,
) {
    if (tracks.isEmpty()) return
    val columns = visibleColumns.coerceAtLeast(1)
    val columnCount = (tracks.size + ArtistTopSongRows - 1) / ArtistTopSongRows
    val bleed = LocalDetailContentInset.current
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = ((maxWidth - ArtistTopSongColumnsGap * (columns - 1)) / columns)
            .coerceIn(ArtistTopSongMinColumn, ArtistTopSongMaxColumn)
        val state = rememberLazyListState()
        LazyRow(
            state = state,
            flingBehavior = rememberHomeRowFlingBehavior(state),
            modifier = Modifier.fillMaxWidth()
                .then(if (mode.wide) Modifier else Modifier.glasmioHorizontalEdgeToEdge().swipeBackExcluded())
                .horizontalBleed(bleed),
            contentPadding = if (mode.wide) PaddingValues(0.dp) else glasmioHorizontalContentPadding(
                PaddingValues(horizontal = artistShelfPadding(mode)),
            ),
            horizontalArrangement = Arrangement.spacedBy(ArtistTopSongColumnsGap),
        ) {
            items(columnCount) { column ->
                HomeSongColumn(
                    itemCount = minOf(ArtistTopSongRows, tracks.size - column * ArtistTopSongRows),
                    modifier = Modifier.width(width),
                    coverSize = ArtistTopSongCoverSize,
                ) { row ->
                    val index = column * ArtistTopSongRows + row
                    val track = tracks[index]
                    Box {
                        if (track.mediaId in favoriteIds) {
                            FavoriteTrackStar(Modifier.align(Alignment.CenterStart).offset(x = (-14).dp))
                        }
                        HomeSongListRow(
                            coverUrl = track.coverUrl,
                            title = track.title,
                            subtitle = track.artists.joinToString(" / ") { it.name },
                            onClick = { onPlay(index) },
                            onMore = { onMore(track, it) },
                            coverSize = ArtistTopSongCoverSize,
                            isPlaying = playing && track.mediaId == currentId,
                            menuAnchorState = menuAnchorState,
                            trackRef = track.trackRef,
                            hasAlternateVersion = track.hasAlternateVersion,
                        )
                    }
                }
            }
        }
    }
}

private val ArtistTopSongColumnsGap = 16.dp
private val ArtistTopSongMinColumn = 240.dp
private val ArtistTopSongMaxColumn = 520.dp
private const val ArtistTopSongRows = 3
private val ArtistTopSongCoverSize = com.ljyh.mei.constants.LandscapeSongCoverSize

/**
 * The first block of the regular page, laid out the way the original client does it: the latest release
 * and the top-songs columns share one horizontally scrolling row, so browsing the songs carries the
 * release card along with them instead of each block scrolling on its own.
 */
@Composable
internal fun ArtistFeaturedBlock(
    album: SourceAlbumInfo,
    tracks: List<MediaMetadata>,
    favoriteIds: Set<String>,
    onOpenAlbum: () -> Unit,
    onPlaySong: (Int) -> Unit,
    onMoreSong: (MediaMetadata, Rect) -> Unit,
    onAllSongs: () -> Unit,
    menuAnchorState: TrackMenuAnchorState?,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val latestPaneWidth = (maxWidth * 0.34f).coerceIn(240.dp, 420.dp)
        val songsWidth = (maxWidth - latestPaneWidth - ArtistFeaturedGap).coerceAtLeast(320.dp)
        Row(
            Modifier.fillMaxWidth().glasmioHorizontalEdgeToEdge().swipeBackExcluded()
                .horizontalScroll(rememberScrollState())
                .padding(glasmioHorizontalContentPadding(PaddingValues(horizontal = DetailPageHorizontalPadding))),
            verticalAlignment = Alignment.Top,
        ) {
            Column(Modifier.width(latestPaneWidth)) {
                ArtistSectionLabel(stringResource(R.string.artist_latest_release), topPadding = 0.dp)
                ArtistLatestReleaseCard(album, latestPaneWidth, onOpenAlbum)
            }
            Spacer(Modifier.width(ArtistFeaturedGap))
            Column(Modifier.width(songsWidth)) {
                ArtistSectionLabel(stringResource(R.string.artist_hot_songs), onClick = onAllSongs,
                    topPadding = 0.dp)
                ArtistPopularSongs(
                    tracks = tracks.take(10),
                    favoriteIds = favoriteIds,
                    viewportWidth = songsWidth,
                    onClick = onPlaySong,
                    onMore = onMoreSong,
                    onHeightChanged = {},
                    menuAnchorState = menuAnchorState,
                )
            }
        }
    }
}

private val ArtistFeaturedGap = 24.dp
