package com.ljyh.mei.ui.component.player.state

import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Player.STATE_READY
import androidx.media3.common.util.UnstableApi
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.metadata
import com.ljyh.mei.data.model.room.Playlist
import com.ljyh.mei.data.network.Resource
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.playback.nextPlaybackMediaItemIndex
import com.ljyh.mei.sing.KaraokeRuntimeState
import com.ljyh.mei.ui.component.player.PlayerViewModel
import com.ljyh.mei.ui.component.player.component.applemusic.AppleMusicPlayerPage
import com.ljyh.mei.ui.component.utils.LifecycleStartedEffect
import com.ljyh.mei.utils.rememberPreference
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private val KARAOKE_RESUME_LEVEL_KEY = floatPreferencesKey("karaoke.resumeLevel")
private const val DEFAULT_KARAOKE_RESUME_LEVEL = 0.1f

@UnstableApi
class PlayerStateContainer internal constructor(
    val playerViewModel: PlayerViewModel,
    val playerConnection: PlayerConnection,
    private val detailVisibilityOverride: MutableState<Boolean?>,
    internal val queueSelected: MutableState<Boolean>,
    private val karaokeResumePreference: MutableState<Float>,
) {
    internal var tabletDetailVisible: Boolean
        get() = detailVisibilityOverride.value ?: true
        set(visible) { detailVisibilityOverride.value = visible }

    internal var phonePage: AppleMusicPlayerPage
        get() = when {
            detailVisibilityOverride.value != true -> AppleMusicPlayerPage.Artwork
            queueSelected.value -> AppleMusicPlayerPage.Queue
            else -> AppleMusicPlayerPage.Lyrics
        }
        set(page) {
            if (page == AppleMusicPlayerPage.Artwork) {
                detailVisibilityOverride.value = null
            } else {
                queueSelected.value = page == AppleMusicPlayerPage.Queue
                detailVisibilityOverride.value = true
            }
        }

    var sliderPosition by mutableFloatStateOf(playerConnection.player.currentPosition.coerceAtLeast(0L).toFloat())
        internal set

    var duration by mutableLongStateOf(
        playerConnection.player.currentMediaItem?.let {
            playerProgressDuration(playerConnection.player.duration, it.metadata?.duration)
        } ?: 0L
    )
        internal set

    var isDragging by mutableStateOf(false)
        internal set

    /** 宿主进度条拖动中的预览位置；null 表示没有在拖动。 */
    var seekPreviewMs by mutableStateOf<Long?>(null)
        internal set

    lateinit var playbackState: State<Int>
        internal set

    lateinit var isPlaying: State<Boolean>
        internal set

    lateinit var mediaMetadata: State<MediaMetadata?>
        internal set

    lateinit var checkSongLike: State<Resource<Boolean>>
        internal set

    lateinit var isLiked: State<Boolean>
        internal set

    lateinit var canLike: State<Boolean>
        internal set

    lateinit var allPlaylist: State<List<Playlist>>
        internal set

    lateinit var myPlaylist: State<List<Playlist>>
        internal set

    lateinit var canSkipPrevious: State<Boolean>
        internal set

    lateinit var canSkipNext: State<Boolean>
        internal set

    var controlsVisible by mutableStateOf(true)
        internal set

    var qualityMenuVisible by mutableStateOf(false)
        internal set

    internal var karaokeLevel by mutableFloatStateOf(1f)
        private set

    private var karaokeSessionLevel by mutableStateOf<Float?>(null)
    internal val karaokeResumeLevel: Float
        get() = karaokeSessionLevel ?: karaokeResumePreference.value

    internal fun updateKaraokeLevel(level: Float) {
        if (level < 1f && level != karaokeResumeLevel) {
            karaokeSessionLevel = level
            karaokeResumePreference.value = level
        }
        karaokeLevel = level
    }

    /**
     * 拖动中的强度预览：直接把新强度推给音频线程，**不落盘、不重建**。
     *
     * 松手才走 [updateKaraokeLevel] 去写偏好；拖动过程只求"手上动，耳朵跟着动"。
     */
    internal fun previewKaraokeLevel(level: Float) {
        KaraokeRuntimeState.previewLevel(level)
    }

    internal fun refreshProgress() {
        val player = playerConnection.player
        val currentItem = player.currentMediaItem
        duration = if (currentItem == null) 0L else {
            playerProgressDuration(player.duration, currentItem.metadata?.duration)
        }
        if (!isDragging) {
            sliderPosition = if (currentItem == null) 0f else player.currentPosition.coerceAtLeast(0L).toFloat()
        }
    }
}

internal fun playerProgressDuration(playerDuration: Long, metadataDuration: Long?): Long =
    playerDuration.takeIf { it > 0L } ?: metadataDuration?.takeIf { it > 0L } ?: 0L

@Composable
internal fun rememberPlayerLikeState(result: Resource<Boolean>): State<Boolean> {
    val liked = remember { mutableStateOf(false) }
    if (result != Resource.Loading) liked.value = result is Resource.Success && result.data
    return liked
}

@Composable
@UnstableApi
fun rememberPlayerStateContainer(
    playerViewModel: PlayerViewModel = hiltViewModel(),
    playerConnection: PlayerConnection,
    progressUpdatesEnabled: Boolean = true,
): PlayerStateContainer {
    val detailVisibilityOverride = rememberSaveable { mutableStateOf<Boolean?>(null) }
    val queueSelected = rememberSaveable { mutableStateOf(false) }
    val karaokeResumePreference = rememberPreference(KARAOKE_RESUME_LEVEL_KEY, DEFAULT_KARAOKE_RESUME_LEVEL)
    val container = remember(playerConnection, karaokeResumePreference) {
        PlayerStateContainer(
            playerViewModel = playerViewModel,
            playerConnection = playerConnection,
            detailVisibilityOverride = detailVisibilityOverride,
            queueSelected = queueSelected,
            karaokeResumePreference = karaokeResumePreference,
        )
    }

    container.playbackState = playerConnection.playbackState.collectAsStateWithLifecycle()
    container.isPlaying = playerConnection.isPlaying.collectAsStateWithLifecycle()
    val currentMediaItem = remember(playerConnection) { mutableStateOf(playerConnection.player.currentMediaItem) }
    container.mediaMetadata = remember(playerConnection) { derivedStateOf { currentMediaItem.value?.metadata } }
    var nextMediaItem by remember(playerConnection) { mutableStateOf<MediaItem?>(null) }
    container.canSkipPrevious = playerConnection.canSkipPrevious.collectAsStateWithLifecycle()
    container.canSkipNext = playerConnection.canSkipNext.collectAsStateWithLifecycle()

    container.checkSongLike = playerViewModel.like.collectAsStateWithLifecycle()
    container.canLike = playerViewModel.canLike.collectAsStateWithLifecycle()
    container.allPlaylist = playerViewModel.localPlaylists.collectAsStateWithLifecycle()
    container.myPlaylist = playerViewModel.myPlaylists.collectAsStateWithLifecycle()

    // Loading a new track's status must not briefly display an unliked star.
    container.isLiked = rememberPlayerLikeState(container.checkSongLike.value)

    DisposableEffect(playerConnection) {
        val player = playerConnection.player
        fun refreshItems() {
            currentMediaItem.value = player.currentMediaItem
            val nextIndex = player.nextPlaybackMediaItemIndex()
            nextMediaItem = if (nextIndex in 0 until player.mediaItemCount && nextIndex != player.currentMediaItemIndex) {
                player.getMediaItemAt(nextIndex)
            } else null
        }
        val listener = object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_MEDIA_METADATA_CHANGED,
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY,
                        Player.EVENT_PLAYBACK_STATE_CHANGED,
                    )
                ) {
                    container.refreshProgress()
                }
                if (events.containsAny(
                        Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_MEDIA_METADATA_CHANGED,
                        Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                        Player.EVENT_REPEAT_MODE_CHANGED,
                    )
                ) {
                    refreshItems()
                }
            }
        }
        player.addListener(listener)
        // Event updates keep paused seeks and new metadata current without a timer.
        container.refreshProgress()
        refreshItems()
        onDispose { player.removeListener(listener) }
    }

    LaunchedEffect(container.mediaMetadata.value) {
        playerViewModel.mediaMetadata = container.mediaMetadata.value
    }

    LaunchedEffect(container.mediaMetadata.value?.trackRef) {
        playerViewModel.getLike(container.mediaMetadata.value)
    }

    // Refresh as soon as sheet motion begins, before the full foreground fades in.
    // Keep the same clock during collapse; stop only when the player is fully hidden.
    LifecycleStartedEffect(
        container.playbackState.value,
        container.isPlaying.value,
        container.isDragging,
        progressUpdatesEnabled,
    ) {
        if (!progressUpdatesEnabled) return@LifecycleStartedEffect

        val playbackState = container.playbackState.value
        val isPlaying = container.isPlaying.value
        val isDragging = container.isDragging

        if (playbackState == STATE_READY && isPlaying && !isDragging) {
            while (isActive) {
                container.refreshProgress()
                // Progress needs four updates per second; lyrics and audio response
                // use their own faster clocks.
                delay(250)
            }
        } else if (!isDragging) {
            container.refreshProgress()
        }
    }

    val lyricManager = playerViewModel.lyricManager
    val lyricMetadata = container.mediaMetadata.value
    LifecycleStartedEffect(container, lyricManager, lyricMetadata) {
        if (lyricMetadata == null) return@LifecycleStartedEffect
        lyricManager.loadLyrics(lyricMetadata)
    }

    LaunchedEffect(nextMediaItem) {
        // MediaItem includes queue-entry identity and metadata, so same-sized queue
        // edits and metadata hydration also refresh the intended preload target.
        nextMediaItem?.metadata?.let(playerViewModel.lyricManager::preloadLyrics)
    }

    return container
}
