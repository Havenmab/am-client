package com.ljyh.mei.ui.component.playlist

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.TrackRefCodec
import com.ljyh.mei.ui.component.player.PlayerViewModel
import io.github.neoruaa.glasmio.icons.SfIcon

@Composable
internal fun rememberFavoriteTrackIds(
    tracks: List<MediaMetadata>,
    enabled: Boolean = true,
): Set<String> {
    if (!enabled) return emptySet()
    val refs = remember(tracks) {
        tracks.asSequence().filter { !it.isLocal && !it.isPodcast }.map { it.trackRef }.toSet()
    }
    return rememberSourceFavoriteTrackIds(refs)
}

@Composable
internal fun rememberFavoriteTrackIds(ids: Set<Long>, enabled: Boolean = true): Set<String> {
    if (!enabled) return emptySet()
    val refs = remember(ids) { ids.filter { it > 0L }.mapNotNull { TrackRefCodec.decode(it.toString()) }.toSet() }
    return rememberSourceFavoriteTrackIds(refs)
}

@Composable
private fun rememberSourceFavoriteTrackIds(refs: Set<TrackRef>): Set<String> {
    val favorites = hiltViewModel<PlayerViewModel>().trackFavorites
    val likes by favorites.state.collectAsStateWithLifecycle()
    LaunchedEffect(favorites, refs, likes.generation) {
        if (refs.isNotEmpty()) favorites.load(refs)
    }
    return remember(likes, refs) {
        refs.filter { likes[it] == true }.mapTo(mutableSetOf(), TrackRefCodec::mediaId)
    }
}

@Composable
internal fun FavoriteTrackStar(
    modifier: Modifier = Modifier,
) {
    SfIcon(
        systemName = "star.fill",
        contentDescription = null,
        modifier = modifier,
        tint = Color(0xFFFFD500),
        size = 11.dp,
    )
}
