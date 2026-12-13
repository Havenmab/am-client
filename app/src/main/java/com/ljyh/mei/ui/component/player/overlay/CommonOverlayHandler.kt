package com.ljyh.mei.ui.component.player.overlay

import com.ljyh.mei.ui.component.SystemShareSheet
import com.ljyh.mei.ui.component.sheet.LocalPlayerSheet
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.util.UnstableApi
import com.ljyh.mei.playback.suppliesOriginalTrack
import com.ljyh.mei.ui.component.player.OverlayState
import com.ljyh.mei.ui.component.player.PlayerViewModel
import com.ljyh.mei.ui.component.player.component.localPlaybackQualityTitle
import com.ljyh.mei.ui.component.player.component.PlayerNavigationMenu
import com.ljyh.mei.ui.component.player.component.sheet.AlbumArtistBottomSheet
import com.ljyh.mei.ui.component.player.component.sheet.MoreActionsSheet
import com.ljyh.mei.ui.component.player.component.sheet.PlayerActionSettingsSheet
import com.ljyh.mei.ui.component.player.component.sheet.PlaylistBottomSheet
import com.ljyh.mei.ui.component.player.component.sheet.SleepTimerSheet
import com.ljyh.mei.ui.component.player.component.sheet.SongInfoSheet
import com.ljyh.mei.ui.component.player.state.PlayerStateContainer
import com.ljyh.mei.ui.component.playlist.CreatePlaylistSheet
import io.github.neoruaa.glasmio.scaffold.GlasmioBottomSheetState
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.model.MoreAction
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.ui.screen.source.SourceContentViewModel
import com.ljyh.mei.ui.screen.source.SourcePlaylistPickerSheet
import com.ljyh.mei.ui.screen.source.SourceTrackActions
import com.ljyh.mei.ui.screen.source.SourceTrackActionMessage
import com.ljyh.mei.ui.screen.source.navigateSourceContent
import com.ljyh.mei.ui.screen.source.sourceContentSupported
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.R
import io.github.neoruaa.glasmio.ui.GlasmioAlertDialog
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import com.ljyh.mei.ui.local.LocalPlayerConnection
import timber.log.Timber

/**
 * 公共弹窗处理器 UI
 * 统一渲染所有弹窗组件，提取约150行重复代码
 */
@UnstableApi
@Composable
fun CommonOverlayHandler(
    overlayHandler: PlayerOverlayHandler,
    stateContainer: PlayerStateContainer,
    sheetState: GlasmioBottomSheetState? = null,
    modifier: Modifier = Modifier
) {
    val sheetLayers = LocalPlayerSheet.current
    val collapsePlayer: () -> Unit = {
        if (sheetLayers?.isTransitioning != true && sheetState?.isExpanded == true) {
            sheetState.collapse(spring(stiffness = Spring.StiffnessVeryLow))
        }
    }
    val context = LocalContext.current
    val navController = LocalNavController.current
    val playerViewModel = stateContainer.playerViewModel
    val sourceViewModel: SourceContentViewModel = hiltViewModel()
    val sourceProviders by sourceViewModel.providers.collectAsStateWithLifecycle()
    val currentMetadata = stateContainer.mediaMetadata.value
    when (val overlay = overlayHandler.currentOverlayValue) {
        OverlayState.None -> {}

        OverlayState.Playlist -> {
            PlaylistBottomSheet(
                onDismiss = { overlayHandler.dismiss() }
            )
        }

        is OverlayState.AlbumArtist -> {
            val onAlbumClick: (Long) -> Unit = { id ->
                Screen.Album.navigate(navController) { addPath(id.toString()) }
                collapsePlayer()
            }
            val onArtistClick: (Long) -> Unit = { id ->
                Screen.Artist.navigate(navController) { addPath(id.toString()) }
                collapsePlayer()
            }
            // Album and playlist listings only carry display names, and rows restored from the local
            // table carry no refs at all; resolve the catalog ids before the menu can offer them.
            val resolved by produceState(initialValue = overlay, overlay) {
                value = overlay
                val ref = overlay.trackRef ?: return@produceState
                if (overlay.album.ref != null && overlay.artists.all { it.ref != null }) return@produceState
                val track = sourceViewModel.navigationTrack(ref) ?: return@produceState
                value = overlay.copy(
                    album = if (overlay.album.ref != null) overlay.album else overlay.album.copy(ref = track.album.ref),
                    artists = overlay.artists.map { artist ->
                        artist.takeIf { it.ref != null } ?: artist.copy(
                            ref = track.artists.firstOrNull { it.name.equals(artist.name, ignoreCase = true) }?.ref
                                ?: track.artists.singleOrNull()?.ref,
                        )
                    },
                )
            }
            val anchor = overlay.anchorBounds
            if (anchor != null) {
                PlayerNavigationMenu(
                    album = resolved.album,
                    artists = resolved.artists,
                    playlistTitle = overlay.playlistTitle,
                    anchorBounds = anchor,
                    menuAnchorState = overlayHandler.navigationMenuAnchor,
                    viewportBounds = overlay.viewportBounds,
                    onAlbumClick = onAlbumClick,
                    onArtistClick = onArtistClick,
                    onPlaylistClick = {
                        val playlistId = overlay.playlistId
                        if (playlistId != null && playlistId > 0) {
                            Screen.PlayList.navigate(navController) { addPath(playlistId.toString()) }
                            collapsePlayer()
                        } else {
                            overlayHandler.showPlaylist()
                        }
                    },
                    onDismiss = overlayHandler::dismiss,
                    canOpenSourceContent = { sourceContentSupported(it, sourceProviders) },
                    onSourceContentClick = {
                        navigateSourceContent(navController, it)
                        collapsePlayer()
                    },
                )
            } else {
                AlbumArtistBottomSheet(
                    coverUrl = overlay.cover,
                    albumInfo = resolved.album,
                    artistList = resolved.artists,
                    onAlbumClick = onAlbumClick,
                    onArtistClick = onArtistClick,
                    onDismissRequest = overlayHandler::dismiss,
                    canOpenSourceContent = { sourceContentSupported(it, sourceProviders) },
                    onSourceContentClick = {
                        navigateSourceContent(navController, it)
                        collapsePlayer()
                    },
                )
            }
        }

        is OverlayState.SongInfo -> SongInfoSheet(
            metadata = overlay.metadata,
            onDismissRequest = { overlayHandler.dismiss() }
        )

        OverlayState.SleepTimer -> {
            SleepTimerSheet(
                playerConnection = stateContainer.playerConnection,
                onDismiss = { overlayHandler.dismiss() }
            )
        }

        is OverlayState.AddToPlaylist -> SourcePlaylistPickerSheet(
            track = overlay.track,
            onDismiss = overlayHandler::dismiss,
        )

        OverlayState.CreatePlaylist -> {
            CreatePlaylistSheet(
                onDismiss = { overlayHandler.dismiss() },
                onConfirm = { name, privacy ->
                    overlayHandler.createPlaylist(name, privacy)
                }
            )
        }

        OverlayState.BottomAction -> {
            PlayerActionSettingsSheet(onDismiss = { overlayHandler.dismiss() })
        }

        OverlayState.MoreAction -> {
            // MoreActionsSheet queues this callback until its dismissal finishes. Capture
            // the displayed track now so an automatic advance cannot retarget that action.
            val actionMetadata = currentMetadata
            MoreActionsSheet(
                metadata = actionMetadata,
                onDismissRequest = {
                    overlayHandler.dismiss()
                },
                onActionClick = { action -> overlayHandler.handleMoreAction(action, actionMetadata) },
                viewModel = playerViewModel,
            )
        }

        is OverlayState.Share -> {
            SystemShareSheet(
                metadata = overlay.metadata,
                onDismiss = overlayHandler::dismiss,
            )
        }

        is OverlayState.TrackActionMenu -> {
            SourceTrackActions(
                metadata = overlay.track,
                anchorBounds = overlay.anchorBounds,
                menuAnchorState = overlay.menuAnchorState,
                onDismiss = overlayHandler::dismiss,
                viewModel = sourceViewModel,
                playerViewModel = playerViewModel,
                onAddToPlaylist = { overlayHandler.showAddToPlaylist(overlay.track) },
                onShare = { overlayHandler.showShare(overlay.track) },
                onDownloadTrack = { quality -> playerViewModel.downloadSong(overlay.track, context, quality) },
                onNavigate = collapsePlayer,
            )
        }
    }
    SourceTrackActionMessage(sourceViewModel)
}
