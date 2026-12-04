package com.ljyh.mei.ui.screen.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.source.api.MusicProvider
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRefCodec
import com.ljyh.mei.ui.component.item.GroupedSongRow
import com.ljyh.mei.ui.component.item.TrackMenuAnchorState
import com.ljyh.mei.ui.component.item.TrackMenuTrigger
import com.ljyh.mei.ui.component.shimmer.ShimmerHost
import com.ljyh.mei.ui.screen.main.library.component.groupedLazyItems
import com.ljyh.mei.ui.screen.playlist.component.TrackItemShimmer
import com.ljyh.mei.utils.smallImage
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow

/** Song results of a source search, with loading, empty, error and load-more rows. */
fun LazyListScope.SourceTrackResults(
    state: SourceSearchState,
    providers: List<MusicProvider>,
    onPlay: (List<Track>, Int) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    onSongMore: ((MediaMetadata, Rect) -> Unit)? = null,
    showProviderName: Boolean = true,
    menuAnchorState: TrackMenuAnchorState? = null,
) {
    val firstItemTopPadding = 10.dp
    groupedLazyItems(
        state.tracks,
        key = { "source-track-${TrackRefCodec.encode(it.ref)}" },
        contentType = "source-track",
        firstItemTopPadding = firstItemTopPadding,
    ) { track, index ->
        val artist = track.artists.joinToString(" / ") { it.name }
        GroupedSongRow(
            title = track.title,
            artist = artist,
            subtitle = artist.takeIf(String::isNotBlank),
            trackRef = track.ref,
            hasAlternateVersion = track.hasAlternateVersion,
            showTopSeparator = index > 0,
            leading = { SearchTrackArtwork(track) },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (showProviderName) {
                        val sourceName = providers.firstOrNull { it.id == track.ref.providerId }?.displayName
                            ?: track.ref.providerId
                        Text(sourceName, style = MaterialTheme.typography.labelSmall, color = LocalGlassColors.current.secondaryContent)
                    }
                    if (onSongMore != null) {
                        TrackMenuTrigger(menuAnchorState, { onSongMore(track.toMediaMetadata(), it) }) { trigger, openMenu ->
                            Box(
                                Modifier.size(40.dp).then(trigger)
                                    .clickable(interactionSource = null, indication = null, onClick = openMenu),
                                contentAlignment = Alignment.Center,
                            ) {
                                SfIcon("ellipsis", "更多操作", size = 18.dp)
                            }
                        }
                    }
                }
            },
            onClick = { onPlay(state.tracks, index) },
        )
    }
    if (state.error != null) item("source-error") {
        GlasmioGroupedList(Modifier.padding(top = 10.dp)) {
            GlasmioListRow(title = sourceSearchErrorText(state.error), trailing = { Text("重试") }, onClick = onRetry)
        }
    }
    if (state.query.isNotEmpty() && !state.loading && state.error == null && state.tracks.isEmpty()) {
        item("source-empty") { GlasmioGroupedList(Modifier.padding(top = 10.dp)) { EmptyView() } }
    }
    if (state.hasMore && !state.loading && state.error == null) item("source-next") {
        LaunchedEffect(state.query, state.tracks.firstOrNull()?.ref?.providerId, state.tracks.size, state.nextCursor) {
            onLoadMore()
        }
    }
    if (!state.refreshing && (state.loading || state.hasMore) && state.error == null) {
        items(4, key = { "source-track-loading:$it" }) { index ->
            val topPadding = if (index == 0 && state.tracks.isEmpty()) firstItemTopPadding else 0.dp
            ShimmerHost(Modifier.padding(top = topPadding)) {
                TrackItemShimmer(isTablet = false, flatDetailStyle = true, showArtwork = true)
            }
        }
    }
}

@Composable
private fun SearchTrackArtwork(track: Track) {
    val context = LocalContext.current
    val request = remember(context, track.ref, track.artworkUrl) {
        ImageRequest.Builder(context).data(track.artworkUrl.smallImage()).build()
    }
    AsyncImage(request, null, contentScale = ContentScale.Crop,
        modifier = Modifier.size(44.dp).clip(ContinuousRoundedRectangle(10.dp)))
}

private fun sourceSearchErrorText(code: SourceErrorCode): String = when (code) {
    SourceErrorCode.AUTH_REQUIRED, SourceErrorCode.AUTH_EXPIRED -> "请在音源管理中更新登录状态"
    SourceErrorCode.MISSING_PROVIDER -> "来源未安装或已停用"
    SourceErrorCode.UNSUPPORTED -> "此音源不支持搜索"
    SourceErrorCode.TIMEOUT -> "搜索超时"
    SourceErrorCode.PLUGIN, SourceErrorCode.INVALID_RESPONSE -> "音源返回异常"
    else -> "搜索失败"
}
