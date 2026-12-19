package com.ljyh.mei.ui.component.playlist

import android.widget.Toast
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.constants.AudioQuality
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.toMediaItem
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.glass.GlasmioMenuAnchorState
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.ui.GlasmioCascadingMenu
import io.github.neoruaa.glasmio.ui.GlasmioCascadingMenuItem
import com.ljyh.mei.ui.local.LocalPlayerConnection
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ljyh.mei.ui.component.player.PlayerViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

@Composable
fun TrackActionMenu(
    targetTrack: MediaMetadata?,
    isCreator: Boolean = false,
    onDismiss: () -> Unit,
    onAddToPlaylist: (() -> Unit)? = null,
    onDownloadTrack: ((AudioQuality) -> Unit)? = null,
    onDelete: () -> Unit = {},
    favoriteAction: GlasmioCascadingMenuItem? = null,
    artistActions: List<Pair<String, () -> Unit>> = emptyList(),
    onOpenAlbum: (() -> Unit)? = null,
    anchorBounds: Rect? = null,
    onShare: (() -> Unit)? = null,
    deleteEnabled: Boolean = true,
    playerViewModel: PlayerViewModel? = null,
    menuAnchorState: GlasmioMenuAnchorState? = null,
) {
    if (targetTrack == null) return
    val context = LocalContext.current
    val connection = LocalPlayerConnection.current
    val canDownload = onDownloadTrack != null && !targetTrack.isLocal && !targetTrack.isPodcast
    val downloadViewModel = if (canDownload) playerViewModel ?: hiltViewModel<PlayerViewModel>() else null
    var downloadQualities by remember(targetTrack.trackRef, downloadViewModel) {
        mutableStateOf<List<AudioQuality>?>(null)
    }
    LaunchedEffect(targetTrack.trackRef, downloadViewModel) {
        if (downloadViewModel == null) return@LaunchedEffect
        val qualities = try {
            downloadViewModel.getAvailableDownloadQualities(targetTrack)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptyList()
        }
        currentCoroutineContext().ensureActive()
        downloadQualities = qualities
    }
    val items = mutableListOf<GlasmioCascadingMenuItem>()
    if (connection != null) {
        items += GlasmioCascadingMenuItem(
            title = stringResource(R.string.download_play_next),
            systemName = "text.line.first.and.arrowtriangle.forward",
            onClick = {
                connection.playNext(targetTrack.toMediaItem())
                Toast.makeText(context, R.string.download_added_next, Toast.LENGTH_SHORT).show()
            },
        )
        items += GlasmioCascadingMenuItem(
            title = stringResource(R.string.download_add_to_queue),
            systemName = "text.badge.plus",
            onClick = {
                connection.addToQueue(targetTrack.toMediaItem())
                Toast.makeText(context, R.string.download_added_to_queue, Toast.LENGTH_SHORT).show()
            },
        )
    }
    val headerActions = mutableListOf<GlasmioCascadingMenuItem>()
    onAddToPlaylist?.let {
        headerActions += GlasmioCascadingMenuItem(
            title = stringResource(R.string.track_action_add_playlist),
            systemName = "plus.circle.fill",
            onClick = it,
        )
    }
    favoriteAction?.let(headerActions::add)
    onShare?.let {
        headerActions += GlasmioCascadingMenuItem(
            title = stringResource(R.string.track_action_share),
            systemName = "square.and.arrow.up.fill",
            onClick = it,
        )
    }

    onDownloadTrack?.takeIf { canDownload }?.let { download ->
        val qualityOptions = downloadQualities
        val children = if (qualityOptions.isNullOrEmpty()) {
            listOf(GlasmioCascadingMenuItem(
                title = stringResource(
                    if (qualityOptions == null) R.string.track_quality_loading
                    else R.string.track_quality_unavailable,
                ),
                enabled = false,
            ))
        } else {
            qualityOptions.map { quality ->
                GlasmioCascadingMenuItem(stringResource(quality.labelRes), onClick = { download(quality) })
            }
        }
        items += GlasmioCascadingMenuItem(
            title = stringResource(R.string.track_action_download_song),
            systemName = "arrow.down.circle",
            children = children,
        )
    }
    if (isCreator) {
        items += GlasmioCascadingMenuItem(
            title = stringResource(R.string.track_action_delete),
            systemName = "trash",
            destructive = true,
            enabled = deleteEnabled,
            onClick = { onDelete() },
        )
    }
    onOpenAlbum?.let { open ->
        items += GlasmioCascadingMenuItem(
            title = stringResource(R.string.player_navigation_album),
            subtitle = targetTrack.album.title,
            icon = {
                val tint = LocalGlassColors.current.content
                Box(
                    Modifier.size(16.dp).border(1.5.dp, tint, RoundedCornerShape(2.5.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    SfIcon(SfSymbol.MusicNote, null, tint = tint, size = 10.dp)
                }
            },
            onClick = open,
        )
    }
    if (artistActions.isNotEmpty()) {
        items += GlasmioCascadingMenuItem(
            title = stringResource(R.string.player_navigation_artist),
            systemName = "microphone.dynamic.on.stand",
            children = if (artistActions.size > 1) artistActions.map { (name, open) ->
                GlasmioCascadingMenuItem(title = name, onClick = open)
            } else emptyList(),
            onClick = artistActions.first().second,
        )
    }
    GlasmioCascadingMenu(
        anchorBounds = anchorBounds,
        menuAnchorState = menuAnchorState,
        items = items,
        headerActions = headerActions,
        useAccentIcons = false,
        title = targetTrack.title,
        expandedDescription = stringResource(R.string.menu_expanded),
        collapsedDescription = stringResource(R.string.menu_collapsed),
        onDismiss = onDismiss,
    )
}
