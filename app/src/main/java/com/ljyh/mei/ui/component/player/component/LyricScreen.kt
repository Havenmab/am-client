package com.ljyh.mei.ui.component.player.component

import android.widget.Toast
import androidx.annotation.OptIn
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.ljyh.mei.R
import com.ljyh.mei.constants.AccompanimentLyricTextSizeKey
import com.ljyh.mei.constants.LyricDistanceBlurEnabledKey
import com.ljyh.mei.constants.LyricLightweightModeKey
import com.ljyh.mei.constants.LyricRomanizationEnabledKey
import com.ljyh.mei.constants.LyricTextSize
import com.ljyh.mei.constants.LyricTranslationEnabledKey
import com.ljyh.mei.constants.NormalLyricTextSizeKey
import com.ljyh.mei.constants.NormalLyricTextWeightKey
import com.ljyh.mei.constants.TranslationLyricTextWeightKey
import com.ljyh.mei.playback.PlayerConnection
import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.component.sheet.LocalPlayerSheet
import com.ljyh.mei.ui.component.utils.LifecycleStartedEffect
import com.ljyh.mei.utils.rememberEnumPreference
import com.ljyh.mei.utils.rememberPreference
import com.ljyh.mei.utils.setClipboard
import io.github.zennmn.lyrickt.LyricLine
import io.github.zennmn.lyrickt.LyricSong
import io.github.zennmn.lyrickt.LyricTypography
import io.github.zennmn.lyrickt.NativeLyricsView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber

/** 歌词页现在能不能展开：来源判定没歌词时收起，加载中先让页面准备好。 */
@Composable
internal fun rememberLyricsAvailable(playerConnection: PlayerConnection): Boolean {
    val state by playerConnection.service.lyricManager.state.collectAsStateWithLifecycle()
    return state.available
}

private const val SeekConfirmTimeoutMs = 1_000L
private const val HostSeekConfirmTimeoutMs = 400L
private val DefaultMainTextSize = LyricTextSize.Size28.text

/** One accepted or pending jump; the id lets a stale callback drop itself. */
private data class LyricSeekRequest(val id: Long, val targetMs: Long)

private class LyricSeekRequests {
    private var sequence = 0L
    var pending: LyricSeekRequest? = null

    fun next(targetMs: Long): LyricSeekRequest =
        LyricSeekRequest(++sequence, targetMs).also { pending = it }
}

/**
 * Lyrics page hosting LyricKt's [NativeLyricsView].
 *
 * The host owns the playback clock, seek confirmation and the control chrome; the view owns
 * rendering, focus scrolling and row gestures. Playback samples follow `lyrics/README.md`.
 */
@OptIn(UnstableApi::class)
@Composable
fun LyricScreen(
    playerConnection: PlayerConnection,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    controlsVisible: Boolean = false,
    onToggleControls: ((Boolean) -> Unit)? = null,
    controlsTapContainer: () -> LayoutCoordinates? = { null },
    controlsHeightPx: Float = 0f,
    controlsAutoHideBlocked: Boolean = false,
    seekPreviewMs: Long? = null,
    bottomObstructionPx: Float = 0f,
    focusCenterPx: Float? = null,
    typography: LyricTypography = LyricTypography(),
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sheet = LocalPlayerSheet.current
    val expanded by remember(sheet) { derivedStateOf { sheet == null || sheet.state.isExpanded } }
    val isPlaying by playerConnection.isPlaying.collectAsStateWithLifecycle()
    val player = playerConnection.player
    val loadState by playerConnection.service.lyricManager.state.collectAsStateWithLifecycle()
    val song = loadState.song
    val latestSong by rememberUpdatedState(song)

    val translationEnabled by rememberPreference(LyricTranslationEnabledKey, true)
    val romanizationEnabled by rememberPreference(LyricRomanizationEnabledKey, true)
    val distanceBlurEnabled by rememberPreference(LyricDistanceBlurEnabledKey, true)
    val lightweightMode by rememberPreference(LyricLightweightModeKey, false)
    val mainTextSize = rememberEnumPreference(NormalLyricTextSizeKey, LyricTextSize.Size28).value.text
    val translationTextSize = rememberEnumPreference(AccompanimentLyricTextSizeKey, LyricTextSize.Size18).value.text
    val (mainWeight, _) = rememberPreference(NormalLyricTextWeightKey, 700)
    val (translationWeight, _) = rememberPreference(TranslationLyricTextWeightKey, 700)
    // A host-supplied main size is layout driven; the user setting then scales it proportionally.
    val resolvedTypography = remember(typography, mainTextSize, translationTextSize, translationWeight) {
        val annotationTextWeight = translationWeight.coerceIn(100, 900)
        if (typography.mainTextSizeSp == null) {
            typography.copy(
                mainTextSizeSp = mainTextSize.toFloat(),
                translationTextSizeSp = translationTextSize.toFloat(),
                annotationTextWeight = annotationTextWeight,
            )
        } else {
            typography.copy(
                textSizeOffsetSp = typography.textSizeOffsetSp + (mainTextSize - DefaultMainTextSize).toFloat(),
                annotationTextWeight = annotationTextWeight,
            )
        }
    }

    var lyricsView by remember { mutableStateOf<NativeLyricsView?>(null) }
    var hostCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    var hostSeekTarget by remember { mutableStateOf<Long?>(null) }
    val seeks = remember { LyricSeekRequests() }

    if (onToggleControls != null) {
        PlayerLyricsControlsAutoHide(
            controlsVisible, expanded, active, isPlaying, controlsAutoHideBlocked,
            onHide = { onToggleControls(false) },
        )
    }

    fun requestSeek(targetMs: Long) {
        val view = lyricsView ?: return
        val request = seeks.next(targetMs)
        player.seekTo(targetMs)
        scope.launch {
            delay(SeekConfirmTimeoutMs)
            if (seeks.pending?.id != request.id) return@launch
            seeks.pending = null
            view.confirmSeek(player.currentPosition.coerceAtLeast(0L), player.isPlaying)
        }
    }

    fun copyLine(targetMs: Long): Boolean {
        val line = song?.lineStartingAt(targetMs) ?: return false
        val text = listOfNotNull(
            line.main.text.takeIf(String::isNotBlank),
            line.main.translation.takeIf(String::isNotBlank),
        ).joinToString("\n")
        if (text.isBlank()) return false
        return try {
            setClipboard(context, text, "lyric")
            true
        } catch (error: Exception) {
            Timber.tag("LyricScreen").w(error, "Copy lyric failed")
            Toast.makeText(context, R.string.lyric_copy_failed, Toast.LENGTH_SHORT).show()
            true
        }
    }

    val currentTapContainer by rememberUpdatedState(controlsTapContainer)
    val currentControlsHeightPx by rememberUpdatedState(controlsHeightPx)
    val sheetLayers = LocalPlayerSheet.current
    val controlsGesture = if (active && onToggleControls != null) {
        Modifier.pointerInput(controlsVisible, onToggleControls, sheetLayers) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                // From here until the finger lifts the gesture belongs to the lyrics. The player's
                // sheet watches this and leaves the drag alone instead of collapsing itself, so the
                // flag must stay set for the whole touch: never leave this block early.
                sheetLayers?.lyricsGestureActive = true
                try {
                    val container = currentTapContainer()?.takeIf { it.isAttached }
                    val host = hostCoordinates?.takeIf { it.isAttached }
                    val tapAreaTop = container?.let { (it.size.height - currentControlsHeightPx).coerceAtLeast(0f) }
                    val downY = if (container != null && host != null) {
                        container.localPositionOf(host, down.position).y
                    } else {
                        Float.NEGATIVE_INFINITY
                    }
                    val inControlsArea = tapAreaTop != null && downY >= tapAreaTop
                    var moved = false
                    var scrollDecided = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.singleOrNull() ?: break
                        if (change.id != down.id) break
                        val drag = change.position - down.position
                        if (drag.getDistance() > viewConfiguration.touchSlop) moved = true
                        // MeiloX paired the lyrics' drag direction with the controls: dragging up tucks
                        // them away, dragging down brings them back. One decision per gesture, and only
                        // for a drag that started on the lyrics (a seek must not hide the rail it uses).
                        if (!scrollDecided && !inControlsArea && kotlin.math.abs(drag.y) > viewConfiguration.touchSlop &&
                            kotlin.math.abs(drag.y) > kotlin.math.abs(drag.x)
                        ) {
                            scrollDecided = true
                            if (drag.y < 0f) {
                                if (controlsVisible) onToggleControls(false)
                            } else if (!controlsVisible) {
                                onToggleControls(true)
                            }
                        }
                        val held = change.uptimeMillis - down.uptimeMillis >= viewConfiguration.longPressTimeoutMillis
                        if (change.changedToUpIgnoreConsumed()) {
                            if (inControlsArea && !moved && !held && !change.isConsumed) {
                                onToggleControls(!controlsVisible)
                            }
                            break
                        }
                    }
                } finally {
                    sheetLayers?.lyricsGestureActive = false
                }
            }
        }
    } else Modifier

    // A layout without a controls toggle (the tablet panes) still has to keep the player's sheet
    // from claiming a drag that started on the lyrics.
    val lyricsOwnership = if (active && onToggleControls == null) {
        Modifier.pointerInput(sheetLayers) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                sheetLayers?.lyricsGestureActive = true
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                    } while (event.changes.any { it.pressed })
                } finally {
                    sheetLayers?.lyricsGestureActive = false
                }
            }
        }
    } else Modifier

    Box(
        modifier.fillMaxSize()
            .onGloballyPositioned { hostCoordinates = it }
            .then(lyricsOwnership)
            .then(controlsGesture),
    ) {
        AndroidView(
            factory = { viewContext -> NativeLyricsView(viewContext, AppLyricInkTheme) },
            modifier = Modifier.fillMaxSize(),
            update = { view ->
                lyricsView = view
                view.onSeek = ::requestSeek
                view.onLyricLongPress = ::copyLine
            },
            onRelease = { view ->
                view.playbackPositionReader = null
                view.onSeek = null
                view.onLyricLongPress = null
                lyricsView = null
            },
        )
        // A page that is being prepared shows a spinner; a track without lyrics is never opened, so
        // there is nothing to say in the other states.
        if (song == null && loadState.loading) {
            MeiloXProgressIndicator(
                modifier = Modifier.align(Alignment.Center),
                color = Color.White,
                size = 28.dp,
            )
        }
    }

    LaunchedEffect(lyricsView, focusCenterPx, resolvedTypography) {
        lyricsView?.setViewport(focusCenterPx, resolvedTypography)
    }
    LaunchedEffect(lyricsView, translationEnabled, romanizationEnabled) {
        lyricsView?.showAnnotations(translationEnabled, romanizationEnabled)
    }
    LaunchedEffect(lyricsView, distanceBlurEnabled, lightweightMode) {
        lyricsView?.setLightweightMode(lightweightMode)
        lyricsView?.setDistanceBlur(distanceBlurEnabled, 0)
    }
    LaunchedEffect(lyricsView, mainWeight) {
        lyricsView?.setFontWeight(mainWeight.coerceIn(100, 900))
    }
    LaunchedEffect(lyricsView, bottomObstructionPx) {
        lyricsView?.setBottomObstruction(bottomObstructionPx)
    }

    LaunchedEffect(lyricsView, song) {
        val view = lyricsView ?: return@LaunchedEffect
        if (song == null) {
            view.setSong(null)
            return@LaunchedEffect
        }
        val prepared = withContext(Dispatchers.Default) { NativeLyricsView.prepareSong(song) }
        // A newer song cancels this effect; the identity check also drops a stale prepared song.
        if (latestSong !== song) return@LaunchedEffect
        view.setPreparedSong(prepared, player.currentPosition.coerceAtLeast(0L), player.isPlaying)
    }

    LaunchedEffect(lyricsView, seekPreviewMs) {
        val view = lyricsView ?: return@LaunchedEffect
        if (seekPreviewMs != null) {
            hostSeekTarget = seekPreviewMs
            view.previewSeek(seekPreviewMs)
            return@LaunchedEffect
        }
        val target = hostSeekTarget ?: return@LaunchedEffect
        hostSeekTarget = null
        // The slider already issued its seek. The player's discontinuity confirms it; a drag
        // that never reached the player is cancelled back to the actual position.
        val request = seeks.next(target)
        delay(HostSeekConfirmTimeoutMs)
        if (seeks.pending?.id != request.id) return@LaunchedEffect
        seeks.pending = null
        view.confirmSeek(player.currentPosition.coerceAtLeast(0L), player.isPlaying)
    }

    DisposableEffect(lyricsView, active, player) {
        val view = lyricsView ?: return@DisposableEffect onDispose {}
        view.playbackPositionReader = { if (player.isPlaying) player.currentPosition else null }
        val listener = object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                view.syncPlayback(player.currentPosition.coerceAtLeast(0L), isPlaying)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                view.syncPlayback(player.currentPosition.coerceAtLeast(0L), player.isPlaying)
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                // 单曲循环或自动切歌都是外部跳转
                view.syncPlayback(player.currentPosition.coerceAtLeast(0L), player.isPlaying, discontinuity = true)
            }

            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                val actual = player.currentPosition.coerceAtLeast(0L)
                val requested = if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                    seeks.pending?.also { seeks.pending = null }?.targetMs ?: hostSeekTarget?.also { hostSeekTarget = null }
                } else null
                if (requested != null) {
                    view.confirmSeek(actual, player.isPlaying, requestedPositionMs = requested)
                } else {
                    view.syncPlayback(actual, player.isPlaying, discontinuity = true)
                }
            }
        }
        player.addListener(listener)
        view.syncPlayback(player.currentPosition.coerceAtLeast(0L), player.isPlaying)
        onDispose {
            player.removeListener(listener)
            view.playbackPositionReader = null
        }
    }
}

@Composable
internal fun PlayerLyricsControlsAutoHide(
    controlsVisible: Boolean,
    expanded: Boolean,
    active: Boolean,
    isPlaying: Boolean,
    blocked: Boolean,
    onHide: () -> Unit,
) {
    LifecycleStartedEffect(controlsVisible, expanded, active, isPlaying, blocked) {
        if (controlsVisible && expanded && active && isPlaying && !blocked) {
            delay(5_000)
            onHide()
        }
    }
}

private fun LyricSong.lineStartingAt(targetMs: Long): LyricLine? =
    lines.firstOrNull { it.begin == targetMs } ?: lines.lastOrNull { it.begin <= targetMs }
