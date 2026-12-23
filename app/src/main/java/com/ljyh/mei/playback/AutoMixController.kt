package com.ljyh.mei.playback

import android.content.Context
import android.os.SystemClock
import androidx.datastore.preferences.core.Preferences
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import com.ljyh.mei.constants.AutoMixCore
import com.ljyh.mei.constants.AutoMixCoreKey
import com.ljyh.mei.constants.AutoMixDurationKey
import com.ljyh.mei.constants.AutoMixEnabledKey
import com.ljyh.mei.constants.AutoMixFadeCurve
import com.ljyh.mei.constants.AutoMixEngine
import com.ljyh.mei.constants.AutoMixEngineKey
import com.ljyh.mei.constants.AutoMixMode
import com.ljyh.mei.constants.AudioOutputMode
import com.ljyh.mei.constants.AudioOutputModeKey
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.metadata
import com.ljyh.mei.playback.automix.AutoMixSmartState
import com.ljyh.mei.playback.automix.CupertinoAutoMixBridge
import com.ljyh.mei.playback.automix.CupertinoAutoMixDecision
import com.ljyh.mei.playback.automix.CupertinoTrack
import com.ljyh.mei.playback.automix.AutoMixStructure
import com.ljyh.mei.source.api.TrackRefCodec
import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.planner.PlannerCore
import com.ljyh.mei.utils.dataStore
import com.ljyh.mei.utils.toEnum
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import timber.log.Timber
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

data class AutoMixRuntimeConfiguration(
    val enabled: Boolean = false,
    val mode: AutoMixMode = AutoMixMode.Smart,
    val engine: AutoMixEngine = AutoMixEngine.Cupertino,
    val core: AutoMixCore = AutoMixCore.Core26,
    val durationMs: Long = 8_000,
    val fadeCurve: AutoMixFadeCurve = AutoMixFadeCurve.EqualPower,
    val tempoMatching: Boolean = true,
    val maximumTempoAdjustmentPercent: Float = 8f,
    val transitionBars: Int = 8,
    val tailCutBars: Int = 0,
    val skipsQuietOpening: Boolean = true,
    val minimumAnalysisConfidence: Float = 0.42f,
    val fallbackBehavior: AutoMixFallbackBehavior = AutoMixFallbackBehavior.Normal,
)

internal data class AutoMixStatus(
    val active: Boolean = false,
    val incomingTitle: String? = null,
    /** The iOS style planning the running transition, shown in the badge when known. */
    val styleName: String? = null,
    val progress: Float = 0f,
)

internal data class AutoMixTracks(
    val outgoing: MediaMetadata?,
    val incoming: MediaMetadata,
    val durationMs: Long,
    val completed: Boolean = false,
)

/**
 * Coordinates two physical ExoPlayer decks behind one stable application player.
 *
 * The standby deck owns the complete playlist, seeks to the incoming start while paused, and is
 * promoted in place after the overlap. Promotion never pauses or seeks the incoming audio.
 * Repeat-one (and a one-song queue with repeat-all) targets the current item as the next
 * transition, so the same mechanism loops a song into its own head with the usual planned
 * transition.
 */
class AutoMixController internal constructor(
    context: Context,
    private val player: StableDeckPlayer,
    private val scope: CoroutineScope,
    private val sourceResolver: suspend (MediaItem) -> ResolvedMediaSource,
    private val appleAudioAnalysis: com.ljyh.mei.source.apple.web.AppleMusicAudioAnalysisSource? = null,
    /** Opens the engine's stream data source, so Smart mode can analyse a track that is only streamed. */
    streaming: (() -> androidx.media3.datasource.DataSource)? = null,
    /** Per-deck AutoMix filter states, indexed by deck slot; null when filters are unavailable. */
    private val autoMixFilters: List<AutoMixFilterState>? = null,
    /** Per-deck AutoMix send/delay states, indexed by deck slot; null when unavailable. */
    private val autoMixEffects: List<AutoMixEffectState>? = null,
    /** Per-deck Smart 33/44 effect states, indexed by deck slot. */
    private val autoMixSmart: List<AutoMixSmartState>? = null,
) : Player.Listener {
    private data class ActiveTransition(
        val outgoingDeck: ExoPlayer,
        val incomingDeck: ExoPlayer,
        val outgoingMediaId: String,
        val outgoingEntryId: String?,
        val incomingMediaId: String,
        val incomingEntryId: String?,
        val incomingTargetIndex: Int,
        val outgoingStartPositionMs: Long,
        val incomingStartPositionMs: Long,
        val durationMs: Long,
        /** The incoming lane's own song-time region length; 0 keeps progress-based sampling. */
        val incomingSpanMs: Long = 0L,
        /** The outgoing lane's song-time region; 0 keeps [durationMs] for legacy plans. */
        val outgoingSpanMs: Long = 0L,
        val fadeCurve: AutoMixFadeCurve,
        val outgoingEndRate: Float,
        val incomingStartRate: Float,
        val outgoingSlot: Int,
        val incomingSlot: Int,
        val styleGains: AutoMixStyleGains? = null,
        val styleFilters: AutoMixStyleFilters? = null,
        val styleEffects: AutoMixStyleEffects? = null,
        val rateRampStart: Float = 0f,
        val rateRampEnd: Float = 1f,
        val outgoingRateLane: AutoMixRateLane? = null,
        val incomingRateLane: AutoMixRateLane? = null,
        val styleId: Int? = null,
        var wantsPlayback: Boolean,
        var lastProgress: Float = 0f,
    )

    val isTransitioning: Boolean
        get() = activeTransition != null || recoveryJob != null

    private val _status = MutableStateFlow(AutoMixStatus())
    internal val status = _status.asStateFlow()
    private val _upcoming = MutableStateFlow<MediaMetadata?>(null)
    internal val upcoming = _upcoming.asStateFlow()
    private val _mixTracks = MutableStateFlow<AutoMixTracks?>(null)
    internal val mixTracks = _mixTracks.asStateFlow()

    internal fun incomingVisualPositionMs(): Long =
        activeTransition?.incomingDeck?.currentPosition ?: player.activeDeck.currentPosition

    private var configuration = AutoMixRuntimeConfiguration()

    /** Outgoing deck kept alive for the Smart 33/44 reverb tail. */
    private var smartTailDeck: ExoPlayer? = null
    private var smartTailSlot: Int = -1
    private var smartTailJob: Job? = null

    /**
     * 唱歌（人声分离）是否正在启用。启用期间自动混音整条链路停摆：
     * 预取待机 deck、智能分析、监视循环都不再跑，已经在进行的过渡会被取消。
     */
    @Volatile private var karaokeActive = false
    private var preparedMediaId: String? = null
    private var preparedTargetIndex = C.INDEX_UNSET
    private var preparedIncomingStartMs = 0L
    private var preparedPreRollSongMs = 0L
    private var preparedPreRollWallMs = 0L
    private var incomingPreRollStarted = false
    private var preRollJob: Job? = null
    /** In-flight structure prefetches by media id, so a track is scanned once and early. */
    private val structurePrefetchJobs = HashMap<String, Job>()
    /**
     * Signature of the incoming-start DSP state already written to the standby deck's slot. A
     * changed signature re-prepares the standby so its pre-buffer is rendered with the new state.
     */
    private var incomingStartStateKey: String? = null
    private var preparationGeneration = 0L
    private var activeTransition: ActiveTransition? = null
    private var transitionJob: Job? = null
    private var recoveryJob: Job? = null
    private var recoveryDeck: ExoPlayer? = null
    private val endPauseRecovery = AutoMixEndPauseRecovery()
    private val analysisTask = SmartAutoMixAnalysisTask(scope)
    private var smartPlan: SmartAutoMixPlan? = null
    /** True once the analysis of the current pair has answered, with or without a plan. */
    private var smartPlanResolved = false
    private var sourceGeneration = 0L
    private var monitorJob: Job? = null
    private var preferenceJob: Job? = null
    private var retryJob: Job? = null
    private var retryTargetMediaId: String? = null
    private var retryTargetIndex = C.INDEX_UNSET
    private var retryAttempts = 0
    private var isPromotingDeck = false
    private var released = false
    private val analyzer = BeatNetAutoMixAnalyzer(context.applicationContext, appleAudioAnalysis, streaming)

    private val appContext = context.applicationContext

    /** The iOS 27.2.1 style catalog; loaded once from assets, null when the asset is missing. */
    private val styleCatalog: StyleCatalog? by lazy {
        runCatching {
            appContext.assets.open("automix/TransitionStyles.json").use(StyleCatalog::load)
        }.onFailure { Timber.tag(TAG).w(it, "automix style catalog unavailable") }.getOrNull()
    }

    private val deckListeners = player.deckPlayers.associateWith { deck ->
        object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                handleDeckError(deck, error)
            }
        }.also(deck::addListener)
    }

    init {
        player.addListener(this)
        preferenceJob = scope.launch {
            context.dataStore.data.map { it.toAutoMixConfiguration() }.distinctUntilChanged().collectLatest { updated ->
                val previous = configuration
                configuration = updated
                if (configuration != previous) {
                    analysisTask.reset()
                    smartPlan = null
                    smartPlanResolved = false
                }
                applyEffectiveState(previous)
            }
        }
    }

    /**
     * 唱歌（人声分离）启用期间禁用自动混音；关掉唱歌后自动恢复（不改用户的自动混音设置）。
     *
     * 交叉淡入淡出要同时驱动两路音频，而人声分离是一条线性处理器链 + 一个推理线程：两首歌叠在
     * 一起会让模型争 CPU 掉帧，切换那一刻的 flush/静音遮掩也会直接破坏淡入淡出的包络。
     * 所以唱歌期间只做单曲播放。
     */
    internal fun setKaraokeActive(active: Boolean) {
        if (karaokeActive == active) return
        karaokeActive = active
        Timber.tag("AutoMix").d("karaoke active=%s, auto mix %s", active, if (active) "suspended" else "resumed")
        applyEffectiveState(previous = configuration)
    }

    /** 用户开关 + 非 USB 独占 + 当前没有在唱歌，才是真的启用。 */
    private val effectiveEnabled: Boolean get() = configuration.enabled && !karaokeActive

    /** 按"当前是否真的启用"重新安排预取、智能分析与监视循环。 */
    private fun applyEffectiveState(previous: AutoMixRuntimeConfiguration) {
        monitorJob?.cancel()
        monitorJob = null
        if (!effectiveEnabled) {
            resetRetryState()
            cancelTransition(prepareAfterCancel = false)
        } else if (configuration != previous) {
            if (isTransitioning) {
                cancelTransition(prepareAfterCancel = true)
            } else {
                prepareNext(force = true)
            }
        } else {
            prepareNext()
        }
        if (effectiveEnabled) {
            monitorJob = scope.launch {
                while (isActive) {
                    monitorPosition()
                    delay(autoMixMonitorInterval(player.duration - player.currentPosition, player.isPlaying, isTransitioning))
                }
            }
        }
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) endPauseRecovery.cancel()
        if (isPromotingDeck) return
        if (isTransitioning) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                cancelTransition(prepareAfterCancel = true)
            }
            return
        }
        prefetchStructureWindow()
        prepareNext(force = reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        endPauseRecovery.cancel()
        if (isPromotingDeck) return
        val transition = activeTransition
        if (transition == null) {
            val committedMix = _mixTracks.value?.takeIf { it.completed }
            if (committedMix != null && mediaItem?.metadata?.trackRef != committedMix.incoming.trackRef) {
                _mixTracks.value = null
            }
            if (recoveryJob != null) cancelTransition(prepareAfterCancel = false)
            prefetchStructureWindow()
            prepareNext()
            return
        }
        when {
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO &&
                mediaItem?.mediaId == transition.incomingMediaId &&
                mediaItem.queueEntryId == transition.incomingEntryId -> finishTransition(transition.wantsPlayback)
            reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ||
                reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED ||
                mediaItem?.mediaId != transition.outgoingMediaId -> cancelTransition(prepareAfterCancel = true)
        }
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason != Player.DISCONTINUITY_REASON_INTERNAL) endPauseRecovery.cancel()
        if (isPromotingDeck) return
        if (recoveryJob != null && reason != Player.DISCONTINUITY_REASON_INTERNAL) {
            cancelTransition(prepareAfterCancel = true)
        }
        val transition = activeTransition ?: return
        if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION &&
            newPosition.mediaItem?.mediaId == transition.incomingMediaId &&
            newPosition.mediaItem?.queueEntryId == transition.incomingEntryId
        ) {
            finishTransition(transition.wantsPlayback)
        } else if (reason != Player.DISCONTINUITY_REASON_INTERNAL) {
            cancelTransition(prepareAfterCancel = true)
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        // Disabling pause-at-end crosses the playback thread. Its already queued pause can
        // arrive after the failed transition and even after the gain recovery has finished.
        val resumeCancelledEndPause = endPauseRecovery.consume(
            mediaId = player.currentMediaItem?.mediaId,
            entryId = player.currentMediaItem?.queueEntryId,
            playWhenReady = playWhenReady,
            reason = reason,
        )
        if (recoveryJob != null) cancelTransition(prepareAfterCancel = true)
        val transition = activeTransition
        if (transition == null) {
            if (resumeCancelledEndPause) player.activeDeck.playWhenReady = true
            return
        }
        if (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM) {
            finishTransition(transition.wantsPlayback)
            if (player.activeDeck === transition.outgoingDeck && transition.wantsPlayback) {
                // If the incoming deck is not ready, let the normal playlist advance past
                // our pause-at-end boundary. User pause/seek callbacks never resume playback.
                transition.outgoingDeck.playWhenReady = true
            }
            return
        }
        transition.wantsPlayback = playWhenReady
        transition.incomingDeck.playWhenReady = playWhenReady
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (!isPlaying) analysisTask.cancelPending()
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        endPauseRecovery.cancel()
        if (isPromotingDeck) return
        if (isTransitioning) {
            cancelTransition(prepareAfterCancel = true)
        } else {
            prepareNext(force = true)
        }
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        endPauseRecovery.cancel()
        if (isPromotingDeck) return
        if (isTransitioning) {
            cancelTransition(prepareAfterCancel = true)
        } else {
            prepareNext(force = true)
        }
    }

    fun release() {
        if (released) return
        released = true
        endPauseRecovery.cancel()
        preparationGeneration++
        stopRecovery()
        transitionJob?.cancel()
        resetAutoMixFilters()
        analysisTask.reset()
        monitorJob?.cancel()
        preferenceJob?.cancel()
        retryJob?.cancel()
        player.removeListener(this)
        deckListeners.forEach { (deck, listener) -> deck.removeListener(listener) }
        activeTransition?.outgoingDeck?.setPauseAtEndOfMediaItems(false)
        activeTransition = null
        _status.value = AutoMixStatus()
        _mixTracks.value = null
        _upcoming.value = null
        val prefetches = synchronized(structurePrefetchJobs) {
            structurePrefetchJobs.values.toList().also { structurePrefetchJobs.clear() }
        }
        prefetches.forEach { it.cancel() }
        analyzer.cancelAllStructures()
        analyzer.close()
    }

    /** Drops deck state so neither player can reuse a source resolved for the old quality. */
    fun resetForQualityChange() {
        sourceGeneration++
        analysisTask.reset()
        smartPlan = null
        smartPlanResolved = false
        resetRetryState()
        cancelTransition(prepareAfterCancel = false)
    }

    /** The loop-aware next AutoMix target index; see [autoMixTargetIndex]. */
    private fun nextAutoMixTargetIndex(): Int = autoMixTargetIndex(
        repeatMode = player.repeatMode,
        currentMediaItemIndex = player.currentMediaItemIndex,
        nextMediaItemIndex = player.nextMediaItemIndex,
        mediaItemCount = player.mediaItemCount,
    )

    private fun prepareNext(
        force: Boolean = false,
        isScheduledRetry: Boolean = false,
    ) {
        if (smartTailDeck != null) return
        if (released || !effectiveEnabled || isTransitioning) {
            if (!isTransitioning) clearStandby(resetRetry = true)
            return
        }
        val remainingMs = player.duration - player.currentPosition
        if (player.duration == C.TIME_UNSET || remainingMs > SMART_ANALYSIS_WINDOW_MS + 5_000L) {
            if (preparedMediaId != null) clearStandby(resetRetry = true)
            return
        }
        // Repeat-one resolves the target to the current item (see nextAutoMixTargetIndex): that
        // is a loop transition, not a missing target. The standby deck starts the same song at the
        // plan's incoming start so the outgoing tail overlaps the new loop.
        val nextIndex = nextAutoMixTargetIndex()
        if (nextIndex == C.INDEX_UNSET) {
            clearStandby(resetRetry = true)
            return
        }
        val nextItem = player.getMediaItemAt(nextIndex)
        // A live source has no finite song boundary and must stay on the primary deck.
        // Preparing it on the standby deck can create a second DRM session and turn a
        // transient source failure into a service-wide playback failure.
        if (player.currentMediaItem?.metadata?.stationStream != null ||
            nextItem.metadata?.stationStream != null
        ) {
            clearStandby(resetRetry = true)
            return
        }
        // A resolved pair with no plan and no crossfade to fall back to needs no second deck at all.
        if (configuration.mode == AutoMixMode.Smart && smartPlanResolved && smartPlan == null &&
            configuration.fallbackBehavior == AutoMixFallbackBehavior.Normal
        ) {
            if (preparedMediaId != null) clearStandby(resetRetry = true)
            return
        }
        updateRetryTarget(nextItem.mediaId, nextIndex)
        val hasPreparedTarget = preparedMediaId == nextItem.mediaId &&
            preparedTargetIndex == nextIndex
        if (shouldBlockAutoMixSecondaryPreparation(
                sameRetryTarget = retryTargetMediaId == nextItem.mediaId && retryTargetIndex == nextIndex,
                retryJobActive = retryJob?.isActive == true,
                retryAttempts = retryAttempts,
                maxRetryAttempts = MAX_STANDBY_RETRY_ATTEMPTS,
                isScheduledRetry = isScheduledRetry,
            )
            && !hasPreparedTarget
        ) {
            return
        }

        val targetChanged = preparedMediaId != nextItem.mediaId || preparedTargetIndex != nextIndex
        if (targetChanged) {
            clearStandby(resetRetry = false)
            analysisTask.reset()
            smartPlan = null
            smartPlanResolved = false
            preparedMediaId = nextItem.mediaId
            preparedTargetIndex = nextIndex
        }
        _upcoming.value = nextItem.metadata
        // Keep the logical target on paused restoration without starting another audio loader.
        if (!player.isPlaying) return

        val outgoingId = player.currentMediaItem?.mediaId ?: return
        val attempt = outgoingId to nextItem.mediaId
        val planMatchesTarget = analysisTask.attempt == attempt
        val matchedPlan = smartPlan?.takeIf { planMatchesTarget }
        val incomingStartMs = matchedPlan
            ?.incomingStartMs
            ?.coerceAtLeast(0L)
            ?: 0L
        val (preRollSongMs, preRollWallMs) = incomingPreRoll(matchedPlan)
        val standby = player.standbyDeck
        // The paused standby deck already renders its PCM through the AutoMix processors, so the
        // DSP state written here is baked into that pre-buffer. Without the incoming lane's
        // progress-0 state (style 8: high-pass 20 kHz / low-pass 1.2 kHz) the pre-buffer stays
        // unfiltered and the next song bursts at full level for the first ~0.5 s of the transition
        // before the loop's filtered audio replaces it. A changed signature re-prepares the
        // standby, which drops the pre-buffer rendered under the old state.
        val startStateChanged = applyIncomingStartState(
            slot = 1 - player.activeDeckSlot,
            plan = matchedPlan,
        )
        if (!force && preparedMediaId == nextItem.mediaId &&
            preparedTargetIndex == nextIndex && preparedIncomingStartMs == incomingStartMs &&
            preparedPreRollSongMs == preRollSongMs && preparedPreRollWallMs == preRollWallMs &&
            !startStateChanged &&
            standby.mediaItemCount == player.mediaItemCount && standby.playbackState != Player.STATE_IDLE
        ) {
            return
        }
        if (shouldDeferAutoMixStandby(
                hasPlan = smartPlan != null && planMatchesTarget,
                remainingMs = remainingMs,
                fixedTransitionDurationMs = configuration.durationMs,
            )
        ) {
            // Keep a separate loader out of normal playback until its transition needs the bytes.
            if (standby.mediaItemCount != 0 || standby.playbackState != Player.STATE_IDLE) {
                preparationGeneration++
                standby.stop()
                standby.clearMediaItems()
                preparedIncomingStartMs = 0L
            }
            return
        }
        if (configuration.mode == AutoMixMode.Smart && smartPlan == null) {
            analysisTask.skip(attempt)
            smartPlanResolved = true
        }
        preparationGeneration++
        val items = List(player.mediaItemCount, player::getMediaItemAt)
        standby.stop()
        standby.clearMediaItems()
        standby.setPauseAtEndOfMediaItems(false)
        standby.playWhenReady = false
        standby.volume = 0f
        standby.playbackParameters = PlaybackParameters(
            smartPlan?.takeIf { planMatchesTarget }?.incomingStartRate ?: 1f,
        )
        standby.repeatMode = player.repeatMode
        standby.playlistMetadata = player.playlistMetadata
        standby.trackSelectionParameters = player.trackSelectionParameters
        val prepareStartMs = (incomingStartMs - preRollSongMs).coerceAtLeast(0L)
        standby.setMediaItems(items, nextIndex, prepareStartMs)
        standby.setShuffleOrder(player.activeDeck.shuffleOrder)
        standby.shuffleModeEnabled = player.shuffleModeEnabled
        preparedMediaId = nextItem.mediaId
        preparedTargetIndex = nextIndex
        preparedIncomingStartMs = incomingStartMs
        preparedPreRollSongMs = preRollSongMs
        preparedPreRollWallMs = preRollWallMs
        incomingPreRollStarted = false
        standby.prepare()
    }

    private fun monitorPosition() {
        if (released || !effectiveEnabled || isTransitioning || !player.isPlaying) return
        val duration = player.duration
        if (duration <= 0L || duration == C.TIME_UNSET) return
        val remaining = duration - player.currentPosition
        prepareNext()
        if (configuration.mode == AutoMixMode.Smart && remaining <= SMART_ANALYSIS_WINDOW_MS) {
            ensureSmartPlan(duration)
        }
        val plan = smartPlan
        maybeStartIncomingPreRoll(plan, duration, remaining)
        // A plan owns its outgoing start: the beat-matched winner, and also the A1 fallback
        // candidate (constant-power cross-fade or dead-air/gapless) when the beat-matched
        // families declined. The fixed-duration fallbacks stand in only while the analysis has
        // not answered, and the Normal fallback still refuses to transition without a plan.
        val shouldBegin = autoMixShouldBeginTransition(
            smartMode = configuration.mode == AutoMixMode.Smart,
            plan = plan,
            planResolved = smartPlanResolved,
            fallbackBehavior = configuration.fallbackBehavior,
            currentPositionMs = player.currentPosition,
            remainingMs = remaining,
            durationMs = configuration.durationMs,
            shortFallbackDurationMs = SHORT_FALLBACK_DURATION_MS,
        )
        if (shouldBegin && standbyReadyForTransition(plan)) {
            beginTransition(plan)
        }
    }

    /**
     * Runs the cupertino-mix decision chain for one pair when the enabled engine is Cupertino:
     * the beat-matched planner first, then the A1 fallback candidate (constant-power cross-fade,
     * or the dead-air/gapless variant when both BeatNet loudness curves show dead air). Null means
     * neither pass could plan the pair, so the caller keeps the MeloX planner as its last resort.
     *
     * Apple's analysis is optional here: without it no beat-matched family can match, but the A1
     * fallback only needs the track durations and the BeatNet loudness curves.
     */
    private suspend fun cupertinoPlan(
        outgoing: MediaItem,
        incoming: MediaItem,
        pair: BeatNetPairAnalysis,
        outgoingDurationMs: Long,
        incomingDurationMs: Long,
    ): CupertinoAutoMixDecision? {
        if (configuration.engine != AutoMixEngine.Cupertino) return null
        if (incomingDurationMs <= 1_000L) return null
        val catalog = styleCatalog ?: return null
        val outgoingRef = TrackRefCodec.decode(outgoing.mediaId)
        val incomingRef = TrackRefCodec.decode(incoming.mediaId)
        val outgoingApple = appleAudioAnalysis?.analysis(outgoingRef)
        val incomingApple = appleAudioAnalysis?.analysis(incomingRef)
        val outgoingGenres = appleAudioAnalysis?.genreIds(outgoingRef).orEmpty()
        val incomingGenres = appleAudioAnalysis?.genreIds(incomingRef).orEmpty()
        // Native planningSeconds come from the catalog durations (TahoeSongTimingBounds and the
        // selector seed both key off them); the parsed media duration is the local fallback.
        val outgoingPlanningMs = outgoing.metadata?.duration?.takeIf { it > 1_000L } ?: outgoingDurationMs
        val incomingPlanningMs = incoming.metadata?.duration?.takeIf { it > 1_000L } ?: incomingDurationMs
        val outgoingWindowStartMs = (outgoingDurationMs - BeatNetAutoMixAnalyzer.WINDOW_DURATION_MS).coerceAtLeast(0L)
        // The structure/instrument scan feeds the 26B131 Beat families, the 25G83 recipes and
        // the Smart tier. Smart and 25G83 need no genres, so a local pair without Apple genres
        // must still run it instead of falling back to a bar-grid approximation.
        val beatMatchPossible = configuration.core == AutoMixCore.Core26 ||
            (outgoingGenres.isNotEmpty() && incomingGenres.isNotEmpty())
        if (configuration.core == AutoMixCore.Core27 && !beatMatchPossible) {
            Timber.tag(TAG).d("cupertino: genres missing out=" + outgoingGenres + " in=" + incomingGenres)
        }
        val outgoingStructure = structureOf(outgoing, outgoingDurationMs)
        val incomingStructure = structureOf(incoming, incomingDurationMs)
        val decision = CupertinoAutoMixBridge.planWithFallback(
            outgoing = CupertinoTrack(
                analysis = pair.outgoing,
                apple = outgoingApple,
                genreIds = outgoingGenres,
                durationMs = outgoingPlanningMs,
                windowStartMs = outgoingWindowStartMs,
                observedAssetDurationMs = outgoingDurationMs,
                structure = outgoingStructure,
            ),
            incoming = CupertinoTrack(
                analysis = pair.incoming,
                apple = incomingApple,
                genreIds = incomingGenres,
                durationMs = incomingPlanningMs,
                windowStartMs = 0L,
                observedAssetDurationMs = incomingDurationMs,
                structure = incomingStructure,
            ),
            catalog = catalog,
            core = if (configuration.core == AutoMixCore.Core27) PlannerCore.CORE27 else PlannerCore.CORE26,
            currentOutgoingPositionMs = player.activeDeck.currentPosition.coerceAtLeast(0L),
        )
        if (decision != null) {
            if (decision.fallback) {
                Timber.tag(TAG).d(
                    "cupertino fallback plan: core=" + configuration.core + " source=" + decision.source + " style=" + decision.styleId +
                        " (" + decision.styleName + ") outgoingStartMs=" + decision.plan.outgoingStartMs +
                        " incomingStartMs=" + decision.plan.incomingStartMs + " durationMs=" + decision.plan.durationMs +
                        " outEndMs=" + decision.outgoingEndMs + " inEndMs=" + decision.incomingEndMs +
                        " " + decision.inputSummary,
                )
            } else {
                Timber.tag(TAG).d(
                    "cupertino plan: core=" + configuration.core + " style=" + decision.styleId + " (" + decision.styleName + ") family=" +
                        decision.family + " score=" + decision.score + " relationship=" + decision.relationship +
                        " bars=" + decision.matchedBars + " outgoingStartMs=" + decision.plan.outgoingStartMs +
                        " incomingStartMs=" + decision.plan.incomingStartMs + " durationMs=" + decision.plan.durationMs +
                        " outEndMs=" + decision.outgoingEndMs + " inEndMs=" + decision.incomingEndMs +
                        " " + decision.inputSummary,
                )
            }
        }
        return decision
    }

    /**
     * StructuralFeatures phrases/sections for one side of the pair. Bounded so a slow scan cannot
     * push the plan past the outgoing transition; null leaves the derived bar grid in place.
     */
    private suspend fun structureOf(item: MediaItem, durationMs: Long): AutoMixStructure? {
        if (item.metadata?.stationStream != null) return null
        val startedAt = System.nanoTime()
        val result = try {
            withTimeoutOrNull(STRUCTURE_TIMEOUT_MS) {
                analyzer.structure(item.mediaId, sourceResolver(item), durationMs)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Timber.tag(TAG).w(error, "Structure source unavailable for %s", item.mediaId)
            null
        }
        if (result == null) {
            val elapsedMs = (System.nanoTime() - startedAt) / 1_000_000L
            Timber.tag(TAG).d(
                "structure null: mediaId=" + item.mediaId + " elapsedMs=" + elapsedMs +
                    (if (elapsedMs >= STRUCTURE_TIMEOUT_MS - 100L) " (timeout)" else " (failed or empty)"),
            )
        }
        return result
    }

    /**
     * Prefetches the structure of the current and the next track. The outgoing structure is ready
     * long before its pair is planned; the incoming scan used to start only at plan time (60 s
     * before the end), so on a track still being streamed its first 30 MB download outran the
     * 15 s structure timeout and the pair fell back to the derived bar grid. Starting it a whole
     * track ahead keeps the incoming scan out of the decision path.
     */
    private fun prefetchStructureWindow() {
        val current = player.currentMediaItem
        val nextIndex = nextAutoMixTargetIndex()
        val next = if (nextIndex != C.INDEX_UNSET && nextIndex in 0 until player.mediaItemCount) {
            player.getMediaItemAt(nextIndex)
        } else {
            null
        }
        val keep = setOfNotNull(current?.mediaId, next?.mediaId)
        pruneStructurePrefetches(keep)
        prefetchStructure(current)
        prefetchStructure(next, after = current?.mediaId)
    }

    /**
     * Starts the StructuralFeatures scan for one item as soon as it is known (at most once).
     * [after] delays the scan until the prefetch of that track is done: a structure scan decodes
     * the whole track through the stream cache, and the next track's download must not compete
     * with the current track's (the analyzer serialises scans, this makes the order deterministic).
     */
    private fun prefetchStructure(mediaItem: MediaItem?, after: String? = null) {
        if (mediaItem == null || mediaItem.metadata?.stationStream != null ||
            !effectiveEnabled || configuration.engine != AutoMixEngine.Cupertino
        ) return
        val durationMs = mediaItem.metadata?.duration ?: 0L
        if (durationMs <= 1_000L) return
        val mediaId = mediaItem.mediaId
        synchronized(structurePrefetchJobs) {
            if (structurePrefetchJobs[mediaId]?.isActive == true) return
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (after != null && after != mediaId) {
                    val previous = synchronized(structurePrefetchJobs) { structurePrefetchJobs[after] }
                    previous?.join()
                }
                try {
                    withTimeoutOrNull(STRUCTURE_PREFETCH_TIMEOUT_MS) {
                        analyzer.structure(mediaId, sourceResolver(mediaItem), durationMs)
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Timber.tag(TAG).w(error, "Structure prefetch source unavailable for %s", mediaId)
                }
            } finally {
                synchronized(structurePrefetchJobs) {
                    if (structurePrefetchJobs[mediaId] === coroutineContext[Job]) {
                        structurePrefetchJobs.remove(mediaId)
                    }
                }
            }
        }
        synchronized(structurePrefetchJobs) { structurePrefetchJobs[mediaId] = job }
        job.start()
    }

    /** Cancels prefetches for tracks that are neither the current nor the next one. */
    private fun pruneStructurePrefetches(keep: Set<String>) {
        val stale = synchronized(structurePrefetchJobs) {
            structurePrefetchJobs.keys.filter { it !in keep }.mapNotNull { mediaId ->
                structurePrefetchJobs.remove(mediaId)?.let { mediaId to it }
            }
        }
        for ((mediaId, job) in stale) {
            job.cancel()
            analyzer.cancelStructure(mediaId)
        }
    }

    /**
     * Writes the incoming lane's progress-0 DSP state into the standby deck's slot and returns true
     * when that state changed. Called from prepareNext before the standby is (re)prepared, so its
     * pre-buffer is rendered with the transition's opening filters/effects.
     */
    private fun applyIncomingStartState(slot: Int, plan: SmartAutoMixPlan?): Boolean {
        val key = autoMixIncomingStartStateKey(plan)
        if (incomingStartStateKey == key) return false
        incomingStartStateKey = key
        val (filterSettings, effectSettings) = autoMixIncomingStartState(plan)
        autoMixFilters?.getOrNull(slot)?.apply(filterSettings)
        autoMixEffects?.getOrNull(slot)?.apply(effectSettings)
        Timber.tag(TAG).d(
            "incoming start state: slot=" + slot + " " + key +
                " lp=" + filterSettings.lowPassHz + " hp=" + filterSettings.highPassHz +
                " inputGain=" + effectSettings.inputGain,
        )
        return true
    }

    private fun ensureSmartPlan(outgoingDurationMs: Long) {
        if (!effectiveEnabled || configuration.mode != AutoMixMode.Smart || !player.isPlaying ||
            smartPlan != null || smartPlanResolved || preparedTargetIndex < 0
        ) return
        val outgoing = player.currentMediaItem ?: return
        val incomingIndex = preparedTargetIndex
        val incoming = player.getMediaItemAt(incomingIndex)
        val attempt = outgoing.mediaId to incoming.mediaId
        val generation = sourceGeneration
        val preparation = preparationGeneration
        analysisTask.start(attempt) {
            var analysisAccepted = false
            try {
                val pair = analyzer.analyzePair(
                    outgoingId = outgoing.mediaId,
                    outgoingSource = sourceResolver(outgoing),
                    outgoingDurationMs = outgoingDurationMs,
                    incomingId = incoming.mediaId,
                    incomingSource = sourceResolver(incoming),
                )
                val incomingDurationMs = player.getMediaItemAtOrNull(incomingIndex)?.metadata?.duration ?: 0L
                // Cupertino (both 26 and 27 cores) is the And-Mix decision chain: Beat -> Smart ->
                // DeadAir -> Fallback, and nothing else. When every tier declines we intentionally
                // do not run the old MeloX planner, otherwise our audible behavior would diverge
                // from And-Mix. The legacy planner only remains for the explicit Legacy engine.
                val cupertino = cupertinoPlan(outgoing, incoming, pair, outgoingDurationMs, incomingDurationMs)
                val plan = cupertino?.plan ?: if (configuration.engine == AutoMixEngine.Legacy) {
                    AutoMixTransitionPlanner.plan(
                        options = AutoMixTransitionOptions(
                            transitionBars = configuration.transitionBars,
                            tailCutBars = configuration.tailCutBars,
                            tempoMatching = configuration.tempoMatching,
                            maximumTempoAdjustmentPercent = configuration.maximumTempoAdjustmentPercent,
                            skipsQuietOpening = configuration.skipsQuietOpening,
                            minimumAnalysisConfidence = configuration.minimumAnalysisConfidence,
                        ),
                        outgoingDurationMs = outgoingDurationMs,
                        incomingDurationMs = incomingDurationMs,
                        pair = pair,
                    )
                } else {
                    null
                }
                currentCoroutineContext().ensureActive()
                if (effectiveEnabled && configuration.mode == AutoMixMode.Smart && player.isPlaying &&
                    generation == sourceGeneration && preparation == preparationGeneration &&
                    preparedMediaId == incoming.mediaId &&
                    preparedTargetIndex == incomingIndex &&
                    player.getMediaItemAtOrNull(incomingIndex)?.queueEntryId == incoming.queueEntryId &&
                    player.currentMediaItem?.mediaId == outgoing.mediaId &&
                    player.currentMediaItem?.queueEntryId == outgoing.queueEntryId
                ) {
                    analysisAccepted = true
                    smartPlan = plan
                    smartPlanResolved = true
                    if (plan != null) prepareNext(force = true)
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Timber.tag(TAG).w(error, "BeatNet analysis failed; using the fallback")
            } catch (error: OutOfMemoryError) {
                Timber.tag(TAG).w(error, "BeatNet analysis ran out of memory; using the fallback")
            } finally {
                // A failure settles the pair that is still on screen; one for a pair that moved on does not.
                if (!analysisAccepted && generation == sourceGeneration && preparation == preparationGeneration &&
                    preparedMediaId == incoming.mediaId && player.currentMediaItem?.mediaId == outgoing.mediaId
                ) {
                    smartPlanResolved = true
                }
                if (generation == sourceGeneration) {
                    if (!analysisAccepted && preparation != preparationGeneration &&
                        preparedMediaId == incoming.mediaId &&
                        player.currentMediaItem?.mediaId == outgoing.mediaId
                    ) {
                        analysisTask.allowRetry(attempt)
                    }
                }
            }
        }
    }

    /**
     * Target TahoePreRoll: the incoming deck is prepared one pitch window earlier in song time and
     * started muted one output window / initialRate before the outgoing planned start. The pitch
     * processor then enters the transition with a full history instead of its first ~85 ms at unity.
     * The window is the 48 kHz target window (4096 frames); other rates differ by < 8 ms.
     */
    private fun incomingPreRoll(plan: SmartAutoMixPlan?): Pair<Long, Long> {
        if (plan == null) return 0L to 0L
        val rate = plan.incomingStartRate.toDouble().coerceAtLeast(0.1)
        val hasIncomingRate = kotlin.math.abs(plan.incomingStartRate - 1f) >= 1e-3f ||
            plan.incomingRateLane?.steps?.isNotEmpty() == true
        if (!hasIncomingRate) return 0L to 0L
        val windowMs = 4096.0 / 48_000.0 * 1_000.0
        if (plan.incomingStartMs < windowMs) return 0L to 0L
        return windowMs.toLong() to (windowMs / rate).toLong()
    }

    private fun maybeStartIncomingPreRoll(plan: SmartAutoMixPlan?, durationMs: Long, remainingMs: Long) {
        if (plan == null || preparedMediaId == null || incomingPreRollStarted) return
        val wallMs = preparedPreRollWallMs
        if (wallMs <= 0L) return
        if (remainingMs <= durationMs - plan.outgoingStartMs) {
            startIncomingPreRoll(plan)
            return
        }
        if (preRollJob?.isActive == true) return
        // A 40 ms monitor is too coarse for an 85 ms pre-roll. This short-lived poll starts the
        // standby when the planned outgoing start is exactly one pre-roll away.
        preRollJob = scope.launch {
            while (isActive && !incomingPreRollStarted && smartPlan === plan && preparedMediaId != null) {
                val untilStart = plan.outgoingStartMs - player.currentPosition
                if (untilStart <= wallMs) {
                    startIncomingPreRoll(plan)
                    break
                }
                delay((untilStart - wallMs).coerceIn(1L, 20L))
            }
        }
    }

    private fun startIncomingPreRoll(plan: SmartAutoMixPlan) {
        if (incomingPreRollStarted) return
        val standby = player.standbyDeck
        if (standby.mediaItemCount == 0 || standby.playbackState != Player.STATE_READY) return
        if (!standby.playWhenReady) {
            standby.volume = 0f
            standby.playbackParameters = PlaybackParameters(plan.incomingStartRate)
            standby.playWhenReady = true
            incomingPreRollStarted = true
            Timber.tag(TAG).d(
                "incoming pre-roll: mediaId=" + preparedMediaId + " songMs=" + preparedPreRollSongMs +
                    " wallMs=" + preparedPreRollWallMs + " rate=" + plan.incomingStartRate,
            )
        }
    }

    private fun standbyReadyForTransition(plan: SmartAutoMixPlan?): Boolean {
        val targetId = preparedMediaId ?: return false
        val targetPosition = plan?.incomingStartMs ?: 0L
        val standby = player.standbyDeck
        return preparedTargetIndex == nextAutoMixTargetIndex() &&
            preparedIncomingStartMs == targetPosition &&
            isAutoMixStandbyReady(
                preparedMediaId = targetId,
                preparedTargetIndex = preparedTargetIndex,
                preparedPositionMs = preparedIncomingStartMs,
                currentMediaId = standby.currentMediaItem?.mediaId,
                currentMediaItemIndex = standby.currentMediaItemIndex,
                currentPositionMs = standby.currentPosition,
                playbackState = standby.playbackState,
                hasPlayerError = standby.playerError != null,
            )
    }

    private fun beginTransition(plan: SmartAutoMixPlan?) {
        if (activeTransition != null || transitionJob != null) return
        val targetId = preparedMediaId ?: return
        val targetIndex = preparedTargetIndex
        if (targetIndex != nextAutoMixTargetIndex() || !standbyReadyForTransition(plan)) return
        val outgoing = player.activeDeck
        val incoming = player.standbyDeck
        val outgoingSlot = player.activeDeckSlot
        val incomingSlot = 1 - outgoingSlot
        val outgoingId = outgoing.currentMediaItem?.mediaId ?: return
        val fallbackDurationMs = if (configuration.mode == AutoMixMode.Smart && smartPlanResolved &&
            configuration.fallbackBehavior == AutoMixFallbackBehavior.ShortCrossfade
        ) {
            SHORT_FALLBACK_DURATION_MS
        } else {
            configuration.durationMs
        }
        val durationMs = autoMixTransitionDurationMs(plan?.durationMs, fallbackDurationMs)
        val outgoingSpanMs = plan?.outgoingSpanMs?.takeIf { it > 0L } ?: durationMs
        val wantsPlayback = player.playWhenReady
        endPauseRecovery.cancel()
        val transition = ActiveTransition(
            outgoingDeck = outgoing,
            incomingDeck = incoming,
            outgoingMediaId = outgoingId,
            outgoingEntryId = outgoing.currentMediaItem?.queueEntryId,
            incomingMediaId = targetId,
            incomingEntryId = incoming.currentMediaItem?.queueEntryId,
            incomingTargetIndex = targetIndex,
            outgoingStartPositionMs = outgoing.currentPosition.coerceAtLeast(0L),
            incomingStartPositionMs = plan?.incomingStartMs?.coerceAtLeast(0L)
                ?: incoming.currentPosition.coerceAtLeast(0L),
            durationMs = durationMs,
            outgoingSpanMs = outgoingSpanMs,
            incomingSpanMs = plan?.incomingSpanMs ?: 0L,
            fadeCurve = configuration.fadeCurve,
            outgoingEndRate = plan?.outgoingEndRate ?: 1f,
            incomingStartRate = plan?.incomingStartRate ?: 1f,
            outgoingSlot = outgoingSlot,
            incomingSlot = incomingSlot,
            styleGains = plan?.styleGains,
            styleFilters = plan?.styleFilters,
            styleEffects = plan?.styleEffects,
            rateRampStart = plan?.rateRampStart ?: 0f,
            rateRampEnd = plan?.rateRampEnd ?: 1f,
            outgoingRateLane = plan?.outgoingRateLane,
            incomingRateLane = plan?.incomingRateLane,
            styleId = plan?.styleId,
            wantsPlayback = wantsPlayback,
        )
        if (targetIndex == outgoing.currentMediaItemIndex) {
            Timber.tag(TAG).d(
                "loop transition: mediaId=" + targetId + " index=" + targetIndex +
                    " outgoingStartMs=" + transition.outgoingStartPositionMs +
                    " incomingStartMs=" + transition.incomingStartPositionMs +
                    " durationMs=" + transition.durationMs,
            )
        }
        preRollJob?.cancel()
        preRollJob = null
        activeTransition = transition
        // The pitch processor samples the same song-time RateSchedule as the controller, at
        // 512-frame hops. Publish both lanes before the first non-unity speed reaches the sink.
        autoMixEffects?.getOrNull(outgoingSlot)?.publishPitchPlan(transition.outgoingRateLane, 1f)
        autoMixEffects?.getOrNull(incomingSlot)?.publishPitchPlan(transition.incomingRateLane, 1f)
        val smartStyle = plan?.styleId
        val smartPlan = plan
        if (smartPlan != null && (smartStyle == 33 || smartStyle == 44)) {
            val outgoingStartSec = smartPlan.outgoingStartMs / 1_000.0
            val outgoingEndSec = outgoingStartSec + smartPlan.durationMs / 1_000.0
            val incomingStartSec = smartPlan.incomingStartMs / 1_000.0
            val incomingSpanSec = (if (smartPlan.incomingSpanMs > 0L) smartPlan.incomingSpanMs else smartPlan.durationMs) / 1_000.0
            autoMixSmart?.getOrNull(outgoingSlot)?.activate(
                smartStyle, outgoingStartSec, outgoingEndSec,
                incomingStartSec, incomingStartSec + incomingSpanSec,
            )
        } else {
            autoMixSmart?.getOrNull(outgoingSlot)?.clear()
        }
        autoMixSmart?.getOrNull(incomingSlot)?.clear()
        outgoing.setPauseAtEndOfMediaItems(true)
        outgoing.volume = 1f
        outgoing.playbackParameters = PlaybackParameters.DEFAULT
        incoming.volume = 0f
        if (incoming.playbackParameters.speed != transition.incomingStartRate) {
            incoming.playbackParameters = PlaybackParameters(transition.incomingStartRate)
        }
        // Defensive: prepareNext already wrote the incoming lane's progress-0 DSP state before the
        // standby pre-buffered; this only covers a transition that begins without a new prepare.
        applyIncomingStartState(incomingSlot, plan)
        incoming.playWhenReady = wantsPlayback
        val incomingMetadata = incoming.currentMediaItem?.metadata
        _mixTracks.value = incomingMetadata?.let { AutoMixTracks(outgoing.currentMediaItem?.metadata, it, durationMs) }
        _status.value = AutoMixStatus(
            active = true,
            incomingTitle = incomingMetadata?.title ?: incoming.currentMediaItem?.mediaMetadata?.title?.toString(),
            styleName = plan?.styleName,
        )
        transitionJob = scope.launch {
            while (isActive && activeTransition === transition) {
                val outgoingPositionMs = transition.outgoingDeck.currentPosition
                val incomingPositionMs = transition.incomingDeck.currentPosition
                val outgoingPositionSec = outgoingPositionMs / 1000.0
                val incomingPositionSec = incomingPositionMs / 1000.0
                // Target alignedBeatSchedule27: map each deck's content position to the
                // schedule's wall-clock transition seconds and take the shared progress. The
                // legacy linear formula remains for lanes without target transition bounds.
                val outgoingTransitionSec = autoMixRateLaneTransitionSec(
                    transition.outgoingRateLane, outgoingPositionSec
                )
                val incomingTransitionSec = autoMixRateLaneTransitionSec(
                    transition.incomingRateLane, incomingPositionSec
                )
                val progress = if (outgoingTransitionSec != null && incomingTransitionSec != null &&
                    transition.durationMs > 0L
                ) {
                    max(
                        transition.lastProgress,
                        (min(outgoingTransitionSec, incomingTransitionSec) /
                            (transition.durationMs / 1_000.0)).toFloat(),
                    ).coerceIn(0f, 1f)
                } else {
                    autoMixTransitionProgress(
                        lastProgress = transition.lastProgress,
                        outgoingPositionMs = outgoingPositionMs,
                        incomingPositionMs = incomingPositionMs,
                        outgoingStartPositionMs = transition.outgoingStartPositionMs,
                        incomingStartPositionMs = transition.incomingStartPositionMs,
                        durationMs = transition.durationMs,
                        outgoingEndRate = transition.outgoingEndRate,
                        incomingStartRate = transition.incomingStartRate,
                        rateRampStart = transition.rateRampStart,
                        rateRampEnd = transition.rateRampEnd,
                    )
                }
                transition.lastProgress = progress
                // The style automation is anchored in each lane's own song-time region
                // (TahoeDsp27 samples its ramps at song seconds), not in the outgoing region's
                // transition clock: a shorter incoming region (styles 16/20) reaches its gain and
                // filter endpoints earlier, as it does natively. Equal regions equal progress.
                val outgoingLaneProgress = autoMixLaneProgress(
                    outgoingPositionMs, transition.outgoingStartPositionMs, transition.outgoingSpanMs, progress,
                )
                val incomingLaneProgress = autoMixLaneProgress(
                    incomingPositionMs, transition.incomingStartPositionMs, transition.incomingSpanMs, progress,
                )
                val (baseOutgoingGain, baseIncomingGain) = autoMixGains(progress, transition.fadeCurve)
                // The chosen iOS style carries its own two-lane gain envelope; a lane the style
                // leaves alone keeps the crossfade curve above.
                val (outgoingGain, incomingGain) = autoMixStyleGainsAt(
                    outgoingLaneProgress,
                    incomingLaneProgress,
                    baseOutgoingGain,
                    baseIncomingGain,
                    transition.styleGains,
                )
                transition.outgoingDeck.volume = outgoingGain
                transition.incomingDeck.volume = incomingGain
                // Native rate schedule (RateSchedule step table) sampled at each deck's content
                // position; the progress-driven linear ramp stays as the fallback when the lane is
                // missing (legacy planner plans) or the position leaves the table.
                val outgoingRate = autoMixTempoRate(
                    transition.outgoingRateLane,
                    outgoingPositionSec,
                    autoMixTempoPlaybackRate(progress, 1f, transition.outgoingEndRate, transition.rateRampStart, transition.rateRampEnd),
                )
                val incomingRate = autoMixTempoRate(
                    transition.incomingRateLane,
                    incomingPositionSec,
                    autoMixTempoPlaybackRate(progress, transition.incomingStartRate, 1f, transition.rateRampStart, transition.rateRampEnd),
                )
                updateTempo(transition.outgoingDeck, outgoingRate)
                updateTempo(transition.incomingDeck, incomingRate)
                autoMixEffects?.getOrNull(transition.outgoingSlot)?.updatePitchFallback(outgoingRate)
                autoMixEffects?.getOrNull(transition.incomingSlot)?.updatePitchFallback(incomingRate)
                // Filters/effects are baked into the PCM the decks are about to play, while the
                // gain envelope is applied to deck.volume at playback time. On this device the
                // AudioTrack buffer is 1.6 s, so the DSP state must be sampled at each deck's
                // write-cursor content position to land at the same audible moment as the gains.
                val outgoingDspProgress = autoMixDspProgress(
                    transition,
                    transition.outgoingSlot,
                    transition.outgoingStartPositionMs,
                    transition.outgoingSpanMs,
                    outgoingLaneProgress,
                )
                val incomingDspProgress = autoMixDspProgress(
                    transition,
                    transition.incomingSlot,
                    transition.incomingStartPositionMs,
                    transition.incomingSpanMs,
                    incomingLaneProgress,
                )
                applyStyleFilters(transition, outgoingDspProgress, incomingDspProgress)
                if (progress >= 1f || transition.outgoingDeck.playbackState == Player.STATE_ENDED) {
                    finishTransition(transition.wantsPlayback)
                    return@launch
                }
                val status = _status.value
                if (progress != status.progress) _status.value = status.copy(progress = progress)
                delay(ENVELOPE_INTERVAL_MS)
            }
        }
    }

    /**
     * Progress for the DSP write side: the write-cursor content position of the deck's effect
     * processor, falling back to the audible lane progress when the processor has not reported a
     * position yet. The write cursor is ahead of the audible playhead by the sink buffer, which is
     * what makes this land the filters/effects at the audible gain envelope's time.
     */
    private fun autoMixDspProgress(
        transition: ActiveTransition,
        slot: Int,
        startPositionMs: Long,
        spanMs: Long,
        audibleProgress: Float,
    ): Float {
        val writeMs = autoMixEffects?.getOrNull(slot)?.writtenContentMs() ?: Long.MIN_VALUE
        if (writeMs == Long.MIN_VALUE) return audibleProgress
        return autoMixLaneProgress(writeMs, startPositionMs, spanMs, audibleProgress)
    }

    /**
     * Writes the style's LP/HP cutoffs for the two lanes' own progress onto the two deck
     * processors. Effects are applied even when the style has no filter lane (a style can use
     * only AUX_DELAY / REMIX_FX parameters).
     */
    private fun applyStyleFilters(transition: ActiveTransition, outgoingProgress: Float, incomingProgress: Float) {
        val filters = transition.styleFilters
        if (filters != null) {
            val states = autoMixFilters
            if (states != null) {
                autoMixFilterAt(outgoingProgress, filters, filters.outgoing)?.let { settings ->
                    states.getOrNull(transition.outgoingSlot)?.apply(settings)
                }
                autoMixFilterAt(incomingProgress, filters, filters.incoming)?.let { settings ->
                    states.getOrNull(transition.incomingSlot)?.apply(settings)
                }
            }
        }
        applyStyleEffects(transition, outgoingProgress, incomingProgress)
    }

    /** Writes the style's send/delay chain onto the deck processors, one progress per lane. */
    private fun applyStyleEffects(transition: ActiveTransition, outgoingProgress: Float, incomingProgress: Float) {
        val effects = transition.styleEffects ?: return
        val states = autoMixEffects ?: return
        autoMixEffectAt(outgoingProgress, effects, effects.outgoing)?.let { settings ->
            states.getOrNull(transition.outgoingSlot)?.apply(settings)
        }
        autoMixEffectAt(incomingProgress, effects, effects.incoming)?.let { settings ->
            states.getOrNull(transition.incomingSlot)?.apply(settings)
        }
    }

    private fun clearPitchPlans() {
        autoMixEffects?.forEach { it.clearPitchPlan() }
    }

    private fun resetAutoMixFilters() {
        autoMixFilters?.forEach { it.reset() }
        autoMixEffects?.forEach { it.reset() }
        incomingStartStateKey = null
    }

    private fun finishTransition(wantsPlayback: Boolean) {
        val transition = activeTransition ?: return
        preRollJob?.cancel()
        preRollJob = null
        incomingPreRollStarted = false
        clearPitchPlans()
        resetAutoMixFilters()
        if (player.activeDeck !== transition.outgoingDeck ||
            player.standbyDeck !== transition.incomingDeck ||
            !isAutoMixPromotionReady(
                expectedMediaId = transition.incomingMediaId,
                expectedEntryId = transition.incomingEntryId,
                expectedIndex = transition.incomingTargetIndex,
                currentMediaId = transition.incomingDeck.currentMediaItem?.mediaId,
                currentEntryId = transition.incomingDeck.currentMediaItem?.queueEntryId,
                currentIndex = transition.incomingDeck.currentMediaItemIndex,
                playbackState = transition.incomingDeck.playbackState,
                hasPlayerError = transition.incomingDeck.playerError != null,
            )
        ) {
            cancelTransition(prepareAfterCancel = true, smoothRecovery = true)
            return
        }
        transitionJob?.cancel()
        transitionJob = null
        activeTransition = null
        transition.outgoingDeck.setPauseAtEndOfMediaItems(false)
        transition.incomingDeck.volume = 1f
        transition.incomingDeck.playbackParameters = PlaybackParameters.DEFAULT
        transition.incomingDeck.playWhenReady = wantsPlayback

        isPromotingDeck = true
        val oldActive = try {
            player.promoteStandby()
        } finally {
            isPromotingDeck = false
        }
        _status.value = _status.value.copy(active = false, progress = 1f, styleName = null)
        _mixTracks.value = _mixTracks.value?.copy(completed = true)
        val smartTail = transition.styleId != null &&
            (transition.styleId == 33 || transition.styleId == 44) &&
            autoMixSmart?.getOrNull(transition.outgoingSlot)?.active == true &&
            wantsPlayback
        if (smartTail) {
            // SmartPcm (KotlinSmartPcm) emits its 5-6 s reverb tail after the outgoing PCM ends.
            // Keep the old deck (now standby) playing until the processor reports tailFinished,
            // and do not prepare the next song on that deck until then.
            oldActive.setPauseAtEndOfMediaItems(false)
            oldActive.playWhenReady = wantsPlayback
            oldActive.volume = 1f
            smartTailDeck = oldActive
            smartTailSlot = transition.outgoingSlot
            smartTailJob?.cancel()
            smartTailJob = scope.launch {
                val deadline = SystemClock.elapsedRealtime() + SMART_TAIL_HOLD_MS
                while (isActive && smartTailDeck === oldActive) {
                    val state = autoMixSmart?.getOrNull(transition.outgoingSlot)
                    if (state == null || state.tailFinished ||
                        SystemClock.elapsedRealtime() >= deadline
                    ) break
                    delay(50)
                }
                if (smartTailDeck === oldActive) {
                    oldActive.stop()
                    oldActive.clearMediaItems()
                    oldActive.playWhenReady = false
                    oldActive.volume = 0f
                    oldActive.playbackParameters = PlaybackParameters.DEFAULT
                    oldActive.setPauseAtEndOfMediaItems(false)
                    autoMixSmart?.getOrNull(transition.outgoingSlot)?.clear()
                    smartTailDeck = null
                    smartTailSlot = -1
                    smartTailJob = null
                    clearPreparedState(resetRetry = true)
                    prepareNext(force = true)
                }
            }
            clearPreparedState(resetRetry = true)
            return
        }
        autoMixSmart?.getOrNull(transition.outgoingSlot)?.clear()
        autoMixSmart?.getOrNull(transition.incomingSlot)?.clear()
        oldActive.stop()
        oldActive.clearMediaItems()
        oldActive.volume = 0f
        oldActive.playbackParameters = PlaybackParameters.DEFAULT
        oldActive.setPauseAtEndOfMediaItems(false)
        clearPreparedState(resetRetry = true)
        prepareNext(force = true)
    }

    private fun cancelTransition(prepareAfterCancel: Boolean, smoothRecovery: Boolean = false) {
        endPauseRecovery.cancel()
        stopRecovery()
        preRollJob?.cancel()
        preRollJob = null
        incomingPreRollStarted = false
        clearPitchPlans()
        resetAutoMixFilters()
        autoMixSmart?.forEach { it.clear() }
        val transition = activeTransition
        transitionJob?.cancel()
        transitionJob = null
        activeTransition = null
        if (transition != null) {
            // Retain the last progress while the indicator fades out.
            _status.value = _status.value.copy(active = false, styleName = null)
            _mixTracks.value = null
            if (smoothRecovery && transition.wantsPlayback &&
                player.activeDeck === transition.outgoingDeck &&
                player.currentMediaItem?.mediaId == transition.outgoingMediaId &&
                player.currentMediaItem?.queueEntryId == transition.outgoingEntryId
            ) {
                endPauseRecovery.arm(transition.outgoingMediaId, transition.outgoingEntryId)
            }
            transition.outgoingDeck.setPauseAtEndOfMediaItems(false)
            transition.incomingDeck.playWhenReady = false
        }
        clearStandby(resetRetry = false)
        if (smoothRecovery && transition != null &&
            player.activeDeck === transition.outgoingDeck && transition.outgoingDeck.isPlaying
        ) {
            recoverOutgoingDeck(transition.outgoingDeck, prepareAfterCancel)
            return
        }
        transition?.outgoingDeck?.let {
            it.volume = 1f
            it.playbackParameters = PlaybackParameters.DEFAULT
        }
        if (prepareAfterCancel) prepareNext(force = true)
    }

    private fun recoverOutgoingDeck(deck: ExoPlayer, prepareAfterCancel: Boolean) {
        val startingGain = deck.volume
        val startingRate = deck.playbackParameters.speed
        val entryId = deck.currentMediaItem?.queueEntryId
        val mediaId = deck.currentMediaItem?.mediaId
        recoveryDeck = deck
        recoveryJob = scope.launch {
            val startedAt = SystemClock.elapsedRealtime()
            while (isActive && player.activeDeck === deck &&
                deck.currentMediaItem?.mediaId == mediaId && deck.currentMediaItem?.queueEntryId == entryId
            ) {
                val progress = ((SystemClock.elapsedRealtime() - startedAt).toFloat() / RECOVERY_DURATION_MS)
                    .coerceIn(0f, 1f)
                val fraction = autoMixSmoothstep(progress)
                deck.volume = startingGain + (1f - startingGain) * fraction
                updateTempo(deck, startingRate + (1f - startingRate) * fraction)
                if (progress >= 1f) break
                delay(ENVELOPE_INTERVAL_MS)
            }
            recoveryJob = null
            recoveryDeck = null
            if (prepareAfterCancel) prepareNext(force = true)
        }
    }

    private fun stopRecovery() {
        recoveryJob?.cancel()
        recoveryJob = null
        recoveryDeck?.takeIf { it === player.activeDeck }?.let {
            it.volume = 1f
            it.playbackParameters = PlaybackParameters.DEFAULT
        }
        recoveryDeck = null
    }

    private fun clearStandby(resetRetry: Boolean) {
        if (isTransitioning) return
        preparationGeneration++
        val standby = player.standbyDeck
        if (standby.mediaItemCount == 0 && standby.playbackState == Player.STATE_IDLE) {
            clearPreparedState(resetRetry)
            return
        }
        standby.stop()
        standby.clearMediaItems()
        standby.playWhenReady = false
        standby.volume = 0f
        standby.playbackParameters = PlaybackParameters.DEFAULT
        standby.setPauseAtEndOfMediaItems(false)
        preparedPreRollSongMs = 0L
        preparedPreRollWallMs = 0L
        incomingPreRollStarted = false
        clearPreparedState(resetRetry)
    }

    private fun clearPreparedState(resetRetry: Boolean) {
        preRollJob?.cancel()
        preRollJob = null
        analysisTask.cancelPending()
        incomingPreRollStarted = false
        preparedPreRollSongMs = 0L
        preparedPreRollWallMs = 0L
        preparedMediaId = null
        _upcoming.value = null
        preparedTargetIndex = C.INDEX_UNSET
        preparedIncomingStartMs = 0L
        if (resetRetry) resetRetryState()
    }

    private fun handleDeckError(deck: ExoPlayer, error: PlaybackException) {
        if (released || deck !== player.standbyDeck) return
        val targetId = preparedMediaId ?: return
        val targetIndex = preparedTargetIndex
        if (deck.currentMediaItem?.mediaId != targetId || deck.currentMediaItemIndex != targetIndex) return
        Timber.tag(TAG).w(error, "Standby deck failed for %s", targetId)
        if (isTransitioning) {
            cancelTransition(prepareAfterCancel = false, smoothRecovery = true)
        } else {
            clearStandby(resetRetry = false)
        }
        scheduleStandbyRetry(targetId, targetIndex)
    }

    private fun scheduleStandbyRetry(mediaId: String, targetIndex: Int) {
        updateRetryTarget(mediaId, targetIndex)
        if (!shouldRetryAutoMixSecondary(retryAttempts, MAX_STANDBY_RETRY_ATTEMPTS)) return
        retryAttempts++
        retryJob?.cancel()
        retryJob = scope.launch {
            delay(STANDBY_RETRY_DELAY_MS)
            retryJob = null
            if (nextAutoMixTargetIndex() == targetIndex &&
                player.getMediaItemAtOrNull(targetIndex)?.mediaId == mediaId
            ) {
                prepareNext(force = true, isScheduledRetry = true)
            }
        }
    }

    private fun updateRetryTarget(mediaId: String, targetIndex: Int) {
        if (retryTargetMediaId == mediaId && retryTargetIndex == targetIndex) return
        resetRetryState()
        retryTargetMediaId = mediaId
        retryTargetIndex = targetIndex
    }

    private fun resetRetryState() {
        retryJob?.cancel()
        retryJob = null
        retryTargetMediaId = null
        retryTargetIndex = C.INDEX_UNSET
        retryAttempts = 0
    }

    private fun Player.getMediaItemAtOrNull(index: Int): MediaItem? =
        if (index in 0 until mediaItemCount) getMediaItemAt(index) else null

    private fun updateTempo(deck: ExoPlayer, speed: Float) {
        if (deck.playbackParameters.speed != speed) {
            deck.playbackParameters = PlaybackParameters(speed)
        }
    }

    companion object {
        private const val TAG = "AutoMix"
        private const val ENVELOPE_INTERVAL_MS = 20L
        private const val SHORT_FALLBACK_DURATION_MS = 3_000L
        private const val SMART_TAIL_HOLD_MS = 8_000L
        private const val SMART_ANALYSIS_WINDOW_MS = 60_000L
        private const val STRUCTURE_TIMEOUT_MS = 15_000L
        private const val STRUCTURE_PREFETCH_TIMEOUT_MS = 120_000L
        private const val MAX_STANDBY_RETRY_ATTEMPTS = 1
        private const val STANDBY_RETRY_DELAY_MS = 750L
        private const val RECOVERY_DURATION_MS = 200L
    }
}

/** Owns one pending analysis without letting a cancelled predecessor clear its replacement. */
internal class SmartAutoMixAnalysisTask(private val scope: CoroutineScope) {
    private var job: Job? = null
    val isPending: Boolean get() = job != null
    var attempt: Pair<String, String>? = null
        private set

    fun start(attempt: Pair<String, String>, action: suspend CoroutineScope.() -> Unit): Boolean {
        if (job != null || this.attempt == attempt) return false
        this.attempt = attempt
        val pending = scope.launch(start = CoroutineStart.LAZY) {
            try {
                action()
            } finally {
                if (job === currentCoroutineContext()[Job]) job = null
            }
        }
        job = pending
        pending.start()
        return true
    }

    fun cancelPending() {
        if (job != null) reset()
    }

    fun reset() {
        job?.cancel()
        job = null
        attempt = null
    }

    fun skip(attempt: Pair<String, String>) {
        reset()
        this.attempt = attempt
    }

    suspend fun allowRetry(attempt: Pair<String, String>) {
        if (job === currentCoroutineContext()[Job] && this.attempt == attempt) this.attempt = null
    }
}

/** A completed Smart plan reuses its analyzed head; other modes load near their fixed transition. */
internal fun shouldDeferAutoMixStandby(
    hasPlan: Boolean,
    remainingMs: Long,
    fixedTransitionDurationMs: Long,
): Boolean = !hasPlan &&
    remainingMs > fixedTransitionDurationMs.coerceAtLeast(1_000L) + 5_000L

/** A failed mix may leave one already queued internal pause, never a user playback request. */
internal class AutoMixEndPauseRecovery {
    private var pendingMediaId: String? = null
    private var pendingEntryId: String? = null

    fun arm(mediaId: String, entryId: String?) {
        pendingMediaId = mediaId
        pendingEntryId = entryId
    }

    fun cancel() {
        pendingMediaId = null
        pendingEntryId = null
    }

    fun consume(mediaId: String?, entryId: String?, playWhenReady: Boolean, reason: Int): Boolean {
        val shouldResume = pendingMediaId != null && pendingMediaId == mediaId &&
            pendingEntryId == entryId && !playWhenReady &&
            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
        cancel()
        return shouldResume
    }
}

internal fun isAutoMixPromotionReady(
    expectedMediaId: String,
    expectedEntryId: String?,
    expectedIndex: Int,
    currentMediaId: String?,
    currentEntryId: String?,
    currentIndex: Int,
    playbackState: Int,
    hasPlayerError: Boolean,
): Boolean = !hasPlayerError && playbackState == Player.STATE_READY &&
    currentMediaId == expectedMediaId && currentEntryId == expectedEntryId && currentIndex == expectedIndex

internal fun isAutoMixStandbyReady(
    preparedMediaId: String,
    preparedTargetIndex: Int,
    preparedPositionMs: Long,
    currentMediaId: String?,
    currentMediaItemIndex: Int,
    currentPositionMs: Long,
    playbackState: Int,
    hasPlayerError: Boolean,
): Boolean = !hasPlayerError && playbackState == Player.STATE_READY &&
    currentMediaId == preparedMediaId && currentMediaItemIndex == preparedTargetIndex &&
    abs(currentPositionMs - preparedPositionMs) <= 1_000L

/**
 * The queue index the next AutoMix transition plays into, or [C.INDEX_UNSET] when there is none.
 *
 * [Player.nextMediaItemIndex] is the navigation index: Media3 maps repeat-one to repeat-off for
 * navigation (BasePlayer.getRepeatModeForNavigation), so on a multi-song queue it points at the
 * song after the current one even though the transport itself loops the current one. AutoMix must
 * follow the transport: repeat-one loops the current item into its own head, so that index is the
 * target; every other repeat mode keeps the navigation next index (a one-song queue with
 * repeat-all already resolves to the current item). Mirrors PlaybackOrder.nextPlaybackMediaItemIndex.
 */
internal fun autoMixTargetIndex(
    repeatMode: Int,
    currentMediaItemIndex: Int,
    nextMediaItemIndex: Int,
    mediaItemCount: Int,
): Int {
    if (currentMediaItemIndex !in 0 until mediaItemCount) return C.INDEX_UNSET
    if (repeatMode == Player.REPEAT_MODE_ONE) return currentMediaItemIndex
    return if (nextMediaItemIndex in 0 until mediaItemCount) nextMediaItemIndex else C.INDEX_UNSET
}

/** Shortest transition window a planned (beat-matched winner / A1 fallback) transition may run. */
internal const val AUTO_MIX_MIN_PLAN_TRANSITION_MS: Long = 300L

/** Shortest fixed-duration fallback transition (no plan resolved). */
internal const val AUTO_MIX_MIN_FALLBACK_TRANSITION_MS: Long = 1_000L

/**
 * The transition window [AutoMixController.beginTransition] runs with. A plan carries its own
 * duration: the A1 dead-air/gapless plan uses its real dead-air length (from 0.3 s up, the native
 * 0.3 s fade-out window) so a short dead-air region is no longer stretched or replaced; the
 * fixed-duration fallbacks keep the historical 1 s floor. 0.3 s is ~7 monitor ticks (40 ms near
 * the song end) and 15 envelope ticks (20 ms).
 */
internal fun autoMixTransitionDurationMs(
    planDurationMs: Long?,
    fallbackDurationMs: Long,
): Long = if (planDurationMs != null) {
    planDurationMs.coerceAtLeast(AUTO_MIX_MIN_PLAN_TRANSITION_MS)
} else {
    fallbackDurationMs.coerceAtLeast(AUTO_MIX_MIN_FALLBACK_TRANSITION_MS)
}

/**
 * Whether the monitor should start the transition now. A plan owns its outgoing start: the
 * beat-matched winner, and also the A1 fallback candidate (constant-power cross-fade, or the
 * dead-air/gapless variant) when the beat-matched families declined. The fixed-duration
 * fallbacks apply only while no plan has been resolved; [AutoMixFallbackBehavior.Normal] keeps
 * refusing any transition when the analysis settled without a plan.
 */
internal fun autoMixShouldBeginTransition(
    smartMode: Boolean,
    plan: SmartAutoMixPlan?,
    planResolved: Boolean,
    fallbackBehavior: AutoMixFallbackBehavior,
    currentPositionMs: Long,
    remainingMs: Long,
    durationMs: Long,
    shortFallbackDurationMs: Long,
): Boolean = when {
    !smartMode -> remainingMs in 1..durationMs
    plan != null -> currentPositionMs >= plan.outgoingStartMs
    // The analysis has not answered yet, so the fixed crossfade still stands in for it —
    // unless the fallback says no transition at all, which must hold while waiting too.
    !planResolved && fallbackBehavior != AutoMixFallbackBehavior.Normal -> remainingMs in 1..durationMs
    fallbackBehavior == AutoMixFallbackBehavior.Normal -> false
    fallbackBehavior == AutoMixFallbackBehavior.ShortCrossfade -> remainingMs in 1..shortFallbackDurationMs
    else -> remainingMs in 1..durationMs
}

/**
 * Signature of the incoming-start DSP state a plan asks for. The state only changes when the style
 * (its filter/effect lanes) changes, so the standby pre-buffer is rebuilt only then.
 */
internal fun autoMixIncomingStartStateKey(plan: SmartAutoMixPlan?): String {
    if (plan == null) return "none"
    return "style=" + (plan.styleId ?: -1) + " dur=" + plan.durationMs +
        " filters=" + (plan.styleFilters != null) + " effects=" + (plan.styleEffects != null)
}

/**
 * The incoming lane's progress-0 filter and effect settings. The standby deck must be prepared
 * with these BEFORE it pre-buffers: the DSP chain runs on write, so a pre-buffer rendered with the
 * default (bypassed) state plays the next song unfiltered at full level for the first ~0.5 s of the
 * transition (style 8/9 rely on the incoming high-pass/low-pass to keep it quiet at the start).
 * A style without an incoming filter/effect lane gets the DSPGraph defaults (bypassed).
 */
internal fun autoMixIncomingStartState(
    plan: SmartAutoMixPlan?,
): Pair<AutoMixFilterSettings, AutoMixEffectSettings> {
    val filters = plan?.styleFilters?.let { autoMixFilterAt(0f, it, it.incoming) }
    val effects = plan?.styleEffects?.let { autoMixEffectAt(0f, it, it.incoming) }
    return (filters ?: AutoMixFilterSettings()) to (effects ?: AutoMixEffectSettings())
}

internal fun autoMixTransitionProgress(
    lastProgress: Float,
    outgoingPositionMs: Long,
    incomingPositionMs: Long,
    outgoingStartPositionMs: Long,
    incomingStartPositionMs: Long,
    durationMs: Long,
    outgoingEndRate: Float,
    incomingStartRate: Float,
    rateRampStart: Float = 0f,
    rateRampEnd: Float = 1f,
): Float {
    val outgoingProgress = autoMixTempoProgress(
        contentDurationMs = (outgoingPositionMs - outgoingStartPositionMs).coerceAtLeast(0L),
        wallClockDurationMs = durationMs,
        startRate = 1f,
        endRate = outgoingEndRate,
        rampStart = rateRampStart,
        rampEnd = rateRampEnd,
    )
    val incomingProgress = autoMixTempoProgress(
        contentDurationMs = (incomingPositionMs - incomingStartPositionMs).coerceAtLeast(0L),
        wallClockDurationMs = durationMs,
        startRate = incomingStartRate,
        endRate = 1f,
        rampStart = rateRampStart,
        rampEnd = rateRampEnd,
    )
    return max(lastProgress, min(outgoingProgress, incomingProgress)).coerceIn(0f, 1f)
}

/** The style's ts_rate ramp window, normalised to transition progress; a full ramp by default. */
internal fun autoMixRateWindow(rampStart: Float, rampEnd: Float): Pair<Float, Float> {
    val start = rampStart.coerceIn(0f, 1f)
    val end = rampEnd.coerceIn(start, 1f)
    return start to end
}

internal fun autoMixTempoPlaybackRate(
    progress: Float,
    startRate: Float,
    endRate: Float,
    rampStart: Float = 0f,
    rampEnd: Float = 1f,
): Float {
    val (start, end) = autoMixRateWindow(rampStart, rampEnd)
    val local = if (end - start <= 1e-6f) {
        if (progress < end) 0f else 1f
    } else {
        ((progress - start) / (end - start)).coerceIn(0f, 1f)
    }
    // Linear rate curve: every style ts_rate automation uses the JSON "linear" interpolation,
    // which is Apple automation curve tag 128 (apple-automation-ramp.md); no smoothstep here.
    return max(startRate + (endRate - startRate) * local, 0.01f)
}

/**
 * Native rate schedule sampling for one deck: the song-time step table (RateSchedule steps,
 * each rate = song span / stretched span, am_apple_playback_rate) gives the rate at the deck's
 * content position. A missing lane, an empty table or a position outside keeps the
 * progress-driven linear ramp [fallback] in charge (legacy planner plans, or styles without
 * ts_rate anchors).
 */
internal fun autoMixTempoRate(
    lane: AutoMixRateLane?,
    songPositionSec: Double,
    fallback: Float,
): Float {
    if (lane == null || lane.steps.isEmpty() || !songPositionSec.isFinite()) return fallback
    val step = lane.steps.firstOrNull {
        songPositionSec >= it.songStartSec - 1e-9 && songPositionSec < it.songEndSec - 1e-9
    } ?: return fallback
    return if (step.rate.isFinite() && step.rate > 0f) step.rate else fallback
}

/**
 * Maps a deck's song-time content position to wall-clock transition seconds using the target
 * alignedBeatSchedule27 step bounds. Returns null for the legacy 0.5 s rate-lane fallback (whose
 * steps carry no transition bounds), so callers keep [autoMixTransitionProgress].
 */
internal fun autoMixRateLaneTransitionSec(
    lane: AutoMixRateLane?,
    songPositionSec: Double,
): Double? {
    if (lane == null || lane.steps.isEmpty() || !songPositionSec.isFinite()) return null
    val first = lane.steps.first()
    val last = lane.steps.last()
    if (!first.transitionStartSec.isFinite() || !last.transitionEndSec.isFinite()) return null
    if (songPositionSec <= first.songStartSec) return first.transitionStartSec
    for (step in lane.steps) {
        if (!step.transitionStartSec.isFinite() || !step.transitionEndSec.isFinite()) return null
        if (songPositionSec < step.songEndSec - 1e-9) {
            val span = step.songEndSec - step.songStartSec
            if (!(span > 0.0)) return step.transitionStartSec
            val u = ((songPositionSec - step.songStartSec) / span).coerceIn(0.0, 1.0)
            return step.transitionStartSec + (step.transitionEndSec - step.transitionStartSec) * u
        }
    }
    return last.transitionEndSec
}

/**
 * Content consumed by [throughProgress] of the transition. The rate holds at [startRate] up to
 * [rampStart], rises linearly to [endRate] by [rampEnd] and holds there for the rest - the iOS
 * ts_rate ramp window (styles may finish their tempo ride at 50% or 75% of the transition).
 * The curve is linear: the ts_rate automations in TransitionStyles.json all use the JSON
 * "linear" interpolation, which is Apple automation curve tag 128 (apple-automation-ramp.md).
 */
internal fun autoMixTempoContentDuration(
    wallClockDurationMs: Long,
    startRate: Float,
    endRate: Float,
    throughProgress: Float = 1f,
    rampStart: Float = 0f,
    rampEnd: Float = 1f,
): Double {
    val progress = throughProgress.coerceIn(0f, 1f).toDouble()
    val start = max(startRate, 0.01f).toDouble()
    val end = max(endRate, 0.01f).toDouble()
    val (windowStart, windowEnd) = autoMixRateWindow(rampStart, rampEnd)
    val a = windowStart.toDouble()
    val b = windowEnd.toDouble()
    val span = b - a
    val rampIntegral = when {
        span <= 1e-6 -> 0.0
        progress <= a -> 0.0
        progress <= b -> {
            val u = (progress - a) / span
            span * (u * u / 2.0) // linear ramp: integral of u over the window
        }
        else -> span * 0.5 + (progress - b)
    }
    return wallClockDurationMs.coerceAtLeast(0L) * (start * progress + (end - start) * rampIntegral)
}

internal fun autoMixTempoProgress(
    contentDurationMs: Long,
    wallClockDurationMs: Long,
    startRate: Float,
    endRate: Float,
    rampStart: Float = 0f,
    rampEnd: Float = 1f,
): Float {
    val elapsedContent = contentDurationMs.coerceAtLeast(0L).toDouble()
    val totalContent = autoMixTempoContentDuration(
        wallClockDurationMs,
        startRate,
        endRate,
        rampStart = rampStart,
        rampEnd = rampEnd,
    )
    if (totalContent <= 0.0 || elapsedContent >= totalContent) return 1f
    var lowerBound = 0f
    var upperBound = 1f
    repeat(18) {
        val midpoint = (lowerBound + upperBound) / 2f
        val consumed = autoMixTempoContentDuration(
            wallClockDurationMs,
            startRate,
            endRate,
            midpoint,
            rampStart,
            rampEnd,
        )
        if (consumed < elapsedContent) lowerBound = midpoint else upperBound = midpoint
    }
    return (lowerBound + upperBound) / 2f
}

internal fun autoMixGains(
    rawProgress: Float,
    curve: AutoMixFadeCurve,
): Pair<Float, Float> {
    val progress = rawProgress.coerceIn(0f, 1f)
    return when (curve) {
        AutoMixFadeCurve.EqualPower -> {
            val smoothed = autoMixSmoothstep(progress)
            val angle = smoothed * (PI / 2.0)
            cos(angle).toFloat() to sin(angle).toFloat()
        }
        AutoMixFadeCurve.Smooth -> {
            val smoothed = autoMixSmoothstep(progress)
            (1f - smoothed) to smoothed
        }
        AutoMixFadeCurve.Linear -> (1f - progress) to progress
    }
}

internal fun autoMixSmoothstep(value: Float): Float {
    val clamped = value.coerceIn(0f, 1f)
    return clamped * clamped * (3f - 2f * clamped)
}

internal fun autoMixMonitorInterval(remainingMs: Long, playing: Boolean, transitioning: Boolean): Long = when {
    !playing || transitioning -> 1_000L
    remainingMs > 65_000L -> 1_000L
    remainingMs > 35_000L -> 250L
    else -> 40L
}

internal fun shouldRetryAutoMixSecondary(attempts: Int, maxAttempts: Int): Boolean =
    maxAttempts > 0 && attempts < maxAttempts

internal fun shouldBlockAutoMixSecondaryPreparation(
    sameRetryTarget: Boolean,
    retryJobActive: Boolean,
    retryAttempts: Int,
    maxRetryAttempts: Int,
    isScheduledRetry: Boolean,
): Boolean = sameRetryTarget && !isScheduledRetry &&
    (retryJobActive || retryAttempts >= maxRetryAttempts)

internal fun Preferences.toAutoMixConfiguration() = AutoMixRuntimeConfiguration(
    enabled = (this[AutoMixEnabledKey] ?: false) &&
        this[AudioOutputModeKey].toEnum(AudioOutputMode.AudioTrack) != AudioOutputMode.UsbBitPerfect,
    // The iOS AutoMix exposes no per-song knobs: the decision chain picks the overlap, and the only
    // user setting that survives is the crossfade length (used when a pair falls back to a plain fade).
    mode = AutoMixMode.Smart,
    engine = this[AutoMixEngineKey].toEnum(AutoMixEngine.Cupertino),
    core = this[AutoMixCoreKey].toEnum(AutoMixCore.Core26),
    durationMs = (((this[AutoMixDurationKey] ?: 8f).coerceIn(1f, 12f)) * 1_000).toLong(),
    fadeCurve = AutoMixFadeCurve.EqualPower,
    tempoMatching = true,
    maximumTempoAdjustmentPercent = 8f,
    transitionBars = 8,
    tailCutBars = 0,
    skipsQuietOpening = true,
    minimumAnalysisConfidence = 0.42f,
    // And-Mix waits for Beat/Smart/DeadAir/Fallback; it never starts a timer crossfade
    // before the decision arrives or after every tier declined. Only the legacy engine keeps
    // the old fixed-duration fallback.
    fallbackBehavior = if (this[AutoMixEngineKey].toEnum(AutoMixEngine.Cupertino) == AutoMixEngine.Legacy) {
        AutoMixFallbackBehavior.Crossfade
    } else {
        AutoMixFallbackBehavior.Normal
    },
)
