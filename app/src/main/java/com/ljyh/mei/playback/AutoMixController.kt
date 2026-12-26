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
import com.ljyh.mei.constants.AutoMixFadeCurveKey
import com.ljyh.mei.constants.AutoMixMode
import com.ljyh.mei.constants.AutoMixModeKey
import com.ljyh.mei.constants.AudioOutputMode
import com.ljyh.mei.constants.AudioOutputModeKey
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.metadata
import com.ljyh.mei.playback.automix.AutoMixSmartState
import com.ljyh.mei.playback.automix.CupertinoAutoMixBridge
import com.ljyh.mei.playback.automix.CupertinoAutoMixDecision
import com.ljyh.mei.playback.automix.CupertinoTrack
import com.ljyh.mei.playback.automix.LocalLoudnessAnalyzer
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.apple.web.AppleAudioAnalysis
import com.ljyh.mei.source.api.TrackRefCodec
import dev.amautomix.automix.catalog.StyleCatalog
import dev.amautomix.automix.planner.PlannerCore
import com.ljyh.mei.utils.dataStore
import com.ljyh.mei.utils.toEnum
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

data class AutoMixRuntimeConfiguration(
    val enabled: Boolean = false,
    /** Smart = 自动过渡 (And-Mix/Cupertino); Fixed = 交叉淡入淡出 (fixed duration + fade curve). */
    val mode: AutoMixMode = AutoMixMode.Smart,
    val core: AutoMixCore = AutoMixCore.Core26,
    val durationMs: Long = 8_000,
    val fadeCurve: AutoMixFadeCurve = AutoMixFadeCurve.EqualPower,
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
    private val appleAudioAnalysis: com.ljyh.mei.source.apple.web.AppleMusicAudioAnalysisSource? = null,
    /** On-device loudness curves for local/downloaded tracks that have no Apple curve. */
    private val localLoudness: LocalLoudnessAnalyzer? = null,
    /** Per-deck AutoMix filter states, indexed by deck slot; null when filters are unavailable. */
    private val autoMixFilters: List<AutoMixFilterState>? = null,
    /** Per-deck AutoMix send/delay states, indexed by deck slot; null when unavailable. */
    private val autoMixEffects: List<AutoMixEffectState>? = null,
    /** Per-deck Smart 33/44 effect states, indexed by deck slot. */
    private val autoMixSmart: List<AutoMixSmartState>? = null,
    private val variantSourceProvider: VariantBridgeSourceProvider? = null,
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
        /** BeatMatched DSP27: out_gain is baked into the PCM; deck volumes stay at 1. */
        val outGainInDsp: Boolean = false,
        val rateRampStart: Float = 0f,
        val rateRampEnd: Float = 1f,
        val outgoingRateLane: AutoMixRateLane? = null,
        val incomingRateLane: AutoMixRateLane? = null,
        val styleId: Int? = null,
        var wantsPlayback: Boolean,
        var lastProgress: Float = 0f,
    )

    val isTransitioning: Boolean
        get() = activeTransition != null || recoveryJob != null ||
            variantBridgeCountsAsTransitioning(variantBridgeJob?.isActive == true, bridgeStagesCommitted)
    internal val isVariantBridgeActive: Boolean
        get() = bridgeStagesCommitted || variantBridgeJob?.isActive == true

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
    /** The outgoing/incoming pair [smartPlan] was planned for; stale plans never drive a transition. */
    private var smartPlanPair: Pair<String, String>? = null
    /**
     * The outgoing item the current plan/analysis state belongs to. A repeat-one loop keeps the
     * same target media id, so the target identity alone cannot tell that a new playback cycle
     * started; the outgoing item can.
     */
    private var analysisOutgoingId: String? = null
    /** True once the analysis of the current pair has answered, with or without a plan. */
    private var smartPlanResolved = false
    /** True once the emergency fallback was attempted for the current pair. */
    private var fallbackAttempted = false
    /** In-flight Apple analysis + local loudness prefetches, keyed by media id. */
    private val prefetchJobs = ConcurrentHashMap<String, Job>()
    private var sourceGeneration = 0L
    private var monitorJob: Job? = null
    private var preferenceJob: Job? = null
    private var retryJob: Job? = null
    private var retryTargetMediaId: String? = null
    private var retryTargetIndex = C.INDEX_UNSET
    private var retryAttempts = 0
    private var isPromotingDeck = false
    private var variantBridgeJob: Job? = null
    private var bridgeStagesCommitted = false
    private var bridgeGeneration = 0L
    private var bridgeExpectedActiveMediaId: String? = null
    private val bridgeAttemptedCycleKeys = LinkedHashSet<String>()
    private var bridgeMainStageDeferred: CompletableDeferred<Boolean>? = null
    private var bridgeMainStageActive = false
    private var bridgeRestoreDefaultOnAbort = false
    private val bridgeFailureRecords = mutableMapOf<String, BridgeFailureRecord>()
    private val bridgeBoundVariantByDeck = java.util.IdentityHashMap<ExoPlayer, BridgeSourceVariant>()
    private var bridgeOutgoingMediaId: String? = null
    private var activeBridgeSpec: BridgeRunSpec? = null
    private var activeBridgePlan: SmartAutoMixPlan? = null
    private var released = false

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
                    // Invalidate an in-flight analysis of the old configuration so its finally
                    // block cannot settle the new pair's resolved state.
                    preparationGeneration++
                    analysisTask.reset()
                    smartPlan = null
                    smartPlanPair = null
                    smartPlanResolved = false
                    fallbackAttempted = false
                    analysisOutgoingId = null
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
        if (!effectiveEnabled || configuration != previous) {
            cancelVariantBridge(restoreDefault = false)
        }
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
        if (effectiveEnabled && configuration.mode == AutoMixMode.Smart) {
            prefetchAutoMixWindow()
        } else {
            cancelPrefetchJobs()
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
        prefetchAutoMixWindow()
        if (isTransitioning) {
            if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                if (bridgeStagesCommitted) {
                    cancelVariantBridge()
                    return
                }
                cancelTransition(prepareAfterCancel = true)
            }
            return
        }
        prepareNext(force = reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        endPauseRecovery.cancel()
        if (isPromotingDeck) return
        if (bridgeStagesCommitted) {
            bridgeRestoreDefaultOnAbort =
                mediaItem?.mediaId != null && mediaItem.mediaId == bridgeExpectedActiveMediaId
            cancelVariantBridge()
            return
        }
        val transition = activeTransition
        if (transition == null) {
            val committedMix = _mixTracks.value?.takeIf { it.completed }
            if (committedMix != null && mediaItem?.metadata?.trackRef != committedMix.incoming.trackRef) {
                _mixTracks.value = null
            }
            if (recoveryJob != null) cancelTransition(prepareAfterCancel = false)
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                // A repeat/loop starts a new playback cycle for the same item. The previous
                // cycle's resolved-null/fallback state must not suppress analysis of the new
                // loop (the target identity is unchanged, so targetChanged alone would miss it).
                clearStandby(resetRetry = true)
                analysisTask.reset()
                smartPlan = null
                smartPlanPair = null
                smartPlanResolved = false
                fallbackAttempted = false
                analysisOutgoingId = null
            }
            prepareNext()
            // A natural advance to a long track returns before prepareNext's target reset; the
            // prefetch window still has to follow the new current/next pair.
            prefetchAutoMixWindow()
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
        // A seek/cancel during the overlap moves the current item without a null-transition
        // callback; keep the prefetch window on the new current/next pair.
        prefetchAutoMixWindow()
    }

    override fun onPositionDiscontinuity(
        oldPosition: Player.PositionInfo,
        newPosition: Player.PositionInfo,
        reason: Int,
    ) {
        if (reason != Player.DISCONTINUITY_REASON_INTERNAL) endPauseRecovery.cancel()
        if (isPromotingDeck) return
        if (variantBridgeJob?.isActive == true && reason != Player.DISCONTINUITY_REASON_INTERNAL) {
            bridgeRestoreDefaultOnAbort =
                player.currentMediaItem?.mediaId != null &&
                    player.currentMediaItem?.mediaId == bridgeExpectedActiveMediaId
            cancelVariantBridge()
            return
        }
        if (reason == Player.DISCONTINUITY_REASON_SEEK && smartPlanResolved && smartPlan == null) {
            // A seek can give a pair that settled without a plan a fresh attempt (e.g. seeking
            // back into the track); without this the resolved-null state would suppress it.
            smartPlanResolved = false
            fallbackAttempted = false
        }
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
        if (variantBridgeJob?.isActive == true && !playWhenReady &&
            reason != Player.PLAY_WHEN_READY_CHANGE_REASON_END_OF_MEDIA_ITEM
        ) {
            bridgeRestoreDefaultOnAbort = true
            cancelVariantBridge()
            return
        }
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
        if (!isPlaying) {
            // Pausing cancels the pending analysis without settling the pair: invalidate its
            // acceptance/finally snapshot so resuming starts the full analysis again.
            preparationGeneration++
            analysisTask.cancelPending()
        } else if (smartPlanResolved && smartPlan == null) {
            // A pair that settled without a plan while paused/buffering gets another attempt on
            // resume; a real plan (including an emergency fallback) is kept.
            smartPlanResolved = false
            fallbackAttempted = false
        }
    }

    override fun onRepeatModeChanged(repeatMode: Int) {
        endPauseRecovery.cancel()
        if (isPromotingDeck) return
        if (isTransitioning) {
            if (variantBridgeJob?.isActive == true) {
                bridgeRestoreDefaultOnAbort = true
                cancelVariantBridge()
            } else {
                cancelTransition(prepareAfterCancel = true)
            }
        } else {
            prepareNext(force = true)
        }
        prefetchAutoMixWindow()
    }

    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        endPauseRecovery.cancel()
        if (isPromotingDeck) return
        if (isTransitioning) {
            if (variantBridgeJob?.isActive == true) {
                bridgeRestoreDefaultOnAbort = true
                cancelVariantBridge()
            } else {
                cancelTransition(prepareAfterCancel = true)
            }
        } else {
            prepareNext(force = true)
        }
        prefetchAutoMixWindow()
    }

    fun release() {
        if (released) return
        released = true
        cancelVariantBridge(restoreDefault = false)
        endPauseRecovery.cancel()
        preparationGeneration++
        stopRecovery()
        transitionJob?.cancel()
        resetAutoMixFilters()
        analysisTask.reset()
        smartPlan = null
        smartPlanPair = null
        smartPlanResolved = false
        fallbackAttempted = false
        analysisOutgoingId = null
        cancelPrefetchJobs()
        localLoudness?.close()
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
    }

    /** Drops deck state so neither player can reuse a source resolved for the old quality. */
    fun resetForQualityChange() {
        bridgeFailureRecords.clear()
        bridgeAttemptedCycleKeys.clear()
        cancelVariantBridge(restoreDefault = false)
        sourceGeneration++
        analysisTask.reset()
        smartPlan = null
        smartPlanPair = null
        smartPlanResolved = false
        fallbackAttempted = false
        analysisOutgoingId = null
        // A different quality can mean different bytes for a downloaded track; do not let an
        // in-flight prefetch or a cached curve from the old rendition drive the new one.
        cancelPrefetchJobs()
        localLoudness?.clear()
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

        val outgoingItem = player.currentMediaItem
        val outgoingId = outgoingItem?.mediaId
        // A new target (or a plan for another outgoing pair) resets the pair's analysis/plan
        // state before any early return below: a pair that resolved without a plan must never keep
        // the next pair from being analyzed. A natural track advance leaves preparedMediaId on the
        // just-promoted item, so this reset has to run before the resolved-null guard.
        val targetChanged = autoMixPairChanged(
            analysisOutgoingId = analysisOutgoingId,
            outgoingMediaId = outgoingId,
            preparedMediaId = preparedMediaId,
            preparedTargetIndex = preparedTargetIndex,
            nextTargetMediaId = nextItem.mediaId,
            nextTargetIndex = nextIndex,
            planPair = smartPlanPair,
        )
        if (targetChanged) {
            clearStandby(resetRetry = false)
            analysisTask.reset()
            smartPlan = null
            smartPlanPair = null
            smartPlanResolved = false
            fallbackAttempted = false
            analysisOutgoingId = outgoingId
            preparedMediaId = nextItem.mediaId
            preparedTargetIndex = nextIndex
            prefetchAutoMixWindow()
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
        _upcoming.value = nextItem.metadata
        // Keep the logical target on paused restoration without starting another audio loader.
        if (!player.isPlaying) return

        val outgoing = outgoingItem ?: return
        val outgoingMediaId = outgoing.mediaId
        val attempt = outgoingMediaId to nextItem.mediaId
        val smartMode = configuration.mode == AutoMixMode.Smart
        val outgoingDurationMs = player.duration
        val incomingDurationMs = nextItem.metadata?.duration ?: 0L
        val fallbackWindowMs = autoMixFallbackWindowMs(configuration.durationMs)

        // A resolved Smart pair with no plan needs no second deck. At the standby deadline the
        // emergency fallback gets one attempt (the analysis may have been skipped or failed before
        // its cached inputs were ready); if it still declines, the pair is unplannable and plays
        // out without a transition. Its standby loader is released while the logical target stays
        // in place, so the same unplannable pair does not restart its analysis on every monitor
        // tick; the targetChanged reset above guarantees the next pair starts clean.
        if (smartMode && smartPlanResolved && smartPlan == null) {
            if (!fallbackAttempted && autoMixShouldInstallEmergencyFallback(
                    smartMode = true,
                    plan = smartPlan,
                    remainingMs = remainingMs,
                    durationMs = configuration.durationMs,
                )
            ) {
                fallbackAttempted = true
                installEmergencyFallback(
                    outgoing = outgoing,
                    incoming = nextItem,
                    outgoingDurationMs = outgoingDurationMs,
                    incomingDurationMs = incomingDurationMs,
                    reason = "resolved-null",
                )
            }
            if (smartPlan == null) {
                releaseStandbyForResolvedPair()
                return
            }
            // An emergency plan was installed: fall through and prepare the standby at its
            // incoming start (a DeadAir plan starts the incoming after 0 ms).
        }

        // At the final standby window an unresolved pair gets the emergency fallback before the
        // standby is prepared, so a DeadAir plan's incoming start is honored by the standby.
        if (smartMode && smartPlan == null && !fallbackAttempted && autoMixShouldInstallEmergencyFallback(
                smartMode = true,
                plan = null,
                remainingMs = remainingMs,
                durationMs = configuration.durationMs,
            )
        ) {
            fallbackAttempted = true
            installEmergencyFallback(
                outgoing = outgoing,
                incoming = nextItem,
                outgoingDurationMs = outgoingDurationMs,
                incomingDurationMs = incomingDurationMs,
                reason = "standby-deadline",
            )
        }

        // A plan only matches the pair it was planned for: emergency fallback plans are created
        // without an analysisTask attempt, so the pair (not analysisTask.attempt) is authoritative.
        // Fixed mode ignores plans entirely (its fixed window owns the transition).
        val matchedPlan = if (smartMode) {
            smartPlan?.takeIf {
                autoMixPlanPairMatches(smartPlanPair, outgoingMediaId, nextItem.mediaId)
            }
        } else {
            null
        }
        if (smartMode && matchedPlan != null && remainingMs <= fallbackWindowMs) {
            // A plan exists by the standby deadline (analysis or emergency): stop any pending
            // analysis and settle the pair. Plans accepted before the deadline already settled
            // their analysis in ensureSmartPlan.
            if (analysisTask.isPending) analysisTask.skip(attempt)
            smartPlanResolved = true
        }
        // Arm the incoming lane's filter/out_gain schedule and pitch plan before the standby
        // pre-buffer is rendered. The outgoing lane is pre-armed only once the standby is actually
        // ready: if the standby is late or never becomes ready, arming the outgoing lane would
        // filter/fade/stretch the outgoing song with no incoming audio to overlap it. beginTransition
        // re-arms both decks when the overlap really starts.
        val outgoingSlot = player.activeDeckSlot
        val incomingSlot = 1 - outgoingSlot
        val outgoingReady = matchedPlan != null && standbyReadyForTransition(matchedPlan)
        armFilterSchedule(incomingSlot, matchedPlan, outgoing = false)
        autoMixEffects?.getOrNull(incomingSlot)?.publishPitchPlan(
            matchedPlan?.incomingRateLane,
            matchedPlan?.incomingStartRate ?: 1f,
        )
        if (outgoingReady) {
            armFilterSchedule(outgoingSlot, matchedPlan, outgoing = true)
            autoMixEffects?.getOrNull(outgoingSlot)?.publishPitchPlan(matchedPlan?.outgoingRateLane, 1f)
        } else {
            armFilterSchedule(outgoingSlot, null, outgoing = true)
            autoMixEffects?.getOrNull(outgoingSlot)?.clearPitchPlan()
        }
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
                hasPlan = matchedPlan != null,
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
        if (smartMode && matchedPlan == null) {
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
        standby.playbackParameters = PlaybackParameters(matchedPlan?.incomingStartRate ?: 1f)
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
        startVariantBridgeIfAppropriate(remaining)
        prepareNext()
        if (configuration.mode == AutoMixMode.Smart && remaining <= SMART_ANALYSIS_WINDOW_MS) {
            ensureSmartPlan(duration)
        }
        // Only a plan planned for the current outgoing and prepared target may drive the
        // transition: a stale plan left by an earlier pair must never start or pre-roll. Fixed
        // mode never consumes a Smart plan.
        val plan = if (configuration.mode == AutoMixMode.Smart) {
            smartPlan?.takeIf {
                preparedTargetIndex == nextAutoMixTargetIndex() &&
                    autoMixPlanPairMatches(smartPlanPair, player.currentMediaItem?.mediaId, preparedMediaId)
            }
        } else {
            null
        }
        maybeStartIncomingPreRoll(plan, duration, remaining)
        // A plan owns its outgoing start: the beat-matched winner, and also the A1 fallback
        // candidate (constant-power cross-fade or dead-air/gapless) when the beat-matched
        // families declined. The fixed-duration fallbacks stand in only while the analysis has
        // not answered, and the Normal fallback still refuses to transition without a plan.
        val shouldBegin = autoMixShouldBeginTransition(
            smartMode = configuration.mode == AutoMixMode.Smart,
            plan = plan,
            planResolved = smartPlanResolved,
            fallbackBehavior = AutoMixFallbackBehavior.Normal,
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
     * Runs the cupertino-mix decision chain for one pair from Apple's server analysis: the
     * beat-matched planner first, then Smart, then the A1 fallback candidate (constant-power
     * cross-fade, or the dead-air/gapless variant when both loudness maps show dead air).
     *
     * Apple's analysis is optional: a local/non-catalog track or a song without audio-analysis has
     * no beat grid or structure, so Beat/Smart decline. When Apple has no usable loudness curve
     * for a side (missing, non-finite or unmappable without a duration), the on-device curve of
     * its local/downloaded file stands in. When even the target parity path declines, the
     * emergency fallback (late start / unknown incoming allowed) is tried so a pair still gets a
     * style 1 crossfade or a DeadAir plan.
     */
    private suspend fun cupertinoPlan(
        outgoing: MediaItem,
        incoming: MediaItem,
        outgoingDurationMs: Long,
        incomingDurationMs: Long,
    ): CupertinoAutoMixDecision? {
        val catalog = styleCatalog ?: return null
        val outgoingRef = TrackRefCodec.decode(outgoing.mediaId)
        val incomingRef = TrackRefCodec.decode(incoming.mediaId)
        val outgoingApple = appleAudioAnalysis?.analysis(outgoingRef)
        val incomingApple = appleAudioAnalysis?.analysis(incomingRef)
        val outgoingGenres = appleAudioAnalysis?.genreIds(outgoingRef).orEmpty()
        val incomingGenres = appleAudioAnalysis?.genreIds(incomingRef).orEmpty()
        val outgoingMetadataMs = outgoing.metadata?.duration?.takeIf { it > 1_000L } ?: 0L
        val incomingMetadataMs = incoming.metadata?.duration?.takeIf { it > 1_000L } ?: 0L
        val outgoingObservedMs = outgoingDurationMs.takeIf { it > 0L }
        val incomingObservedMs = incomingDurationMs.takeIf { it > 0L }
        // The on-device curve stands in for a missing/invalid Apple loudness map, or when no
        // planning duration is known yet (the bridge cannot map an Apple curve without one).
        val outgoingKnownMs = autoMixPlanningDurationMs(outgoingMetadataMs, 0L, outgoingDurationMs)
        val incomingKnownMs = autoMixPlanningDurationMs(incomingMetadataMs, 0L, incomingDurationMs)
        val outgoingLocal = if (autoMixShouldUseLocalLoudness(outgoingApple, outgoingKnownMs)) {
            localLoudness?.curve(
                outgoing.mediaId,
                autoMixPlanningDurationMs(outgoingMetadataMs, 0L, outgoingDurationMs),
            )
        } else {
            null
        }
        val incomingLocal = if (autoMixShouldUseLocalLoudness(incomingApple, incomingKnownMs)) {
            localLoudness?.curve(
                incoming.mediaId,
                autoMixPlanningDurationMs(incomingMetadataMs, 0L, incomingDurationMs),
            )
        } else {
            null
        }
        // Native planningSeconds come from the catalog durations (TahoeSongTimingBounds and the
        // selector seed both key off them); the parsed media duration is the local fallback. The
        // incoming duration may be unknown (metadata missing, no local file): the emergency
        // fallback then uses a nominal 2 s incoming window for the style 1 crossfade instead of
        // declining the whole pair. A decoded local curve supplies the incoming duration.
        // The outgoing observed duration is the player's actual asset, so it precedes a cached
        // local curve when the metadata is missing; the incoming side has no loaded asset yet, so
        // its decoded local curve fills a missing metadata duration instead.
        val outgoingPlanningMs = outgoing.metadata?.duration?.takeIf { it > 1_000L }
            ?: outgoingDurationMs.takeIf { it > 1_000L }
            ?: outgoingLocal?.durationMs?.takeIf { it > 1_000L }
            ?: 0L
        val incomingPlanningMs = autoMixPlanningDurationMs(
            metadataDurationMs = incomingMetadataMs,
            localDurationMs = incomingLocal?.durationMs ?: 0L,
            observedDurationMs = incomingDurationMs,
        )
        val outgoingTrack = CupertinoTrack(
            apple = outgoingApple,
            genreIds = outgoingGenres,
            durationMs = outgoingPlanningMs,
            observedAssetDurationMs = outgoingObservedMs,
            localLoudness = outgoingLocal?.samples,
        )
        val incomingTrack = CupertinoTrack(
            apple = incomingApple,
            genreIds = incomingGenres,
            durationMs = incomingPlanningMs,
            observedAssetDurationMs = incomingObservedMs,
            localLoudness = incomingLocal?.samples,
        )
        val currentPositionMs = player.activeDeck.currentPosition.coerceAtLeast(0L)
        val core = if (configuration.core == AutoMixCore.Core27) PlannerCore.CORE27 else PlannerCore.CORE26
        val decision = CupertinoAutoMixBridge.planWithFallback(
            outgoing = outgoingTrack,
            incoming = incomingTrack,
            catalog = catalog,
            core = core,
            currentOutgoingPositionMs = currentPositionMs,
        ) ?: CupertinoAutoMixBridge.fallbackPlan(
            outgoing = outgoingTrack,
            incoming = incomingTrack,
            catalog = catalog,
            currentOutgoingPositionMs = currentPositionMs,
            allowUnknownIncoming = incomingPlanningMs <= 0L,
            allowLateStart = true,
        )?.also { fallback ->
            Timber.tag(TAG).d(
                "cupertino emergency fallback plan: reason=planWithFallback-null core=" + configuration.core +
                    " source=" + fallback.source + " style=" + fallback.styleId + " (" + fallback.styleName + ")" +
                    " outgoingStartMs=" + fallback.plan.outgoingStartMs +
                    " incomingStartMs=" + fallback.plan.incomingStartMs +
                    " durationMs=" + fallback.plan.durationMs +
                    " outEndMs=" + fallback.outgoingEndMs + " inEndMs=" + fallback.incomingEndMs +
                    " " + fallback.inputSummary,
            )
        }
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
     * The synchronous, cache-only emergency A1 fallback. Called when the full analysis chain
     * returns null or throws/OOM, and when the analysis is skipped or still pending at the standby
     * deadline. It never performs network or decode work: it only uses the Apple analysis/genres
     * and local loudness curves that the prefetch window already cached, so it is safe to run on
     * the main thread. A late playhead is truncated to the current position and an unknown
     * incoming duration is planned with the nominal 2 s style 1 window. Only a pair with no
     * usable fallback candidate (style 1 needs both sides >= 2 s; DeadAir needs both loudness
     * maps and a positive region; or the playhead is already past the outgoing end) declines.
     */
    private fun installEmergencyFallback(
        outgoing: MediaItem,
        incoming: MediaItem,
        outgoingDurationMs: Long,
        incomingDurationMs: Long,
        reason: String,
    ): Boolean {
        if (released || !effectiveEnabled || configuration.mode != AutoMixMode.Smart) return false
        if (smartPlan != null) return false
        val catalog = styleCatalog ?: return false
        // The emergency path runs on the main thread (and from ensureSmartPlan's catch handlers),
        // so an unexpected failure here must only decline the fallback, never break the monitor.
        return try {
            val outgoingRef = TrackRefCodec.decode(outgoing.mediaId)
            val incomingRef = TrackRefCodec.decode(incoming.mediaId)
            val outgoingApple = appleAudioAnalysis?.cachedAnalysis(outgoingRef)
            val incomingApple = appleAudioAnalysis?.cachedAnalysis(incomingRef)
            val outgoingGenres = appleAudioAnalysis?.cachedGenreIds(outgoingRef).orEmpty()
            val incomingGenres = appleAudioAnalysis?.cachedGenreIds(incomingRef).orEmpty()
            // Mirror cupertinoPlan: the cached local curve fills in a missing/invalid Apple curve,
            // or an Apple curve that cannot be mapped because no duration is known yet.
            val outgoingKnownMs = autoMixPlanningDurationMs(
                metadataDurationMs = outgoing.metadata?.duration ?: 0L,
                localDurationMs = 0L,
                observedDurationMs = outgoingDurationMs,
            )
            val incomingKnownMs = autoMixPlanningDurationMs(
                metadataDurationMs = incoming.metadata?.duration ?: 0L,
                localDurationMs = 0L,
                observedDurationMs = incomingDurationMs,
            )
            val outgoingLocal = if (autoMixShouldUseLocalLoudness(outgoingApple, outgoingKnownMs)) {
                localLoudness?.cached(outgoing.mediaId)
            } else {
                null
            }
            val incomingLocal = if (autoMixShouldUseLocalLoudness(incomingApple, incomingKnownMs)) {
                localLoudness?.cached(incoming.mediaId)
            } else {
                null
            }
            // Match cupertinoPlan: the outgoing observed asset duration precedes a cached local
            // curve, while the incoming side uses its decoded local curve to fill a missing
            // metadata duration.
            val outgoingPlanningMs = outgoing.metadata?.duration?.takeIf { it > 1_000L }
                ?: outgoingDurationMs.takeIf { it > 1_000L }
                ?: outgoingLocal?.durationMs?.takeIf { it > 1_000L }
                ?: 0L
            val incomingPlanningMs = autoMixPlanningDurationMs(
                metadataDurationMs = incoming.metadata?.duration ?: 0L,
                localDurationMs = incomingLocal?.durationMs ?: 0L,
                observedDurationMs = incomingDurationMs,
            )
            val outgoingTrack = CupertinoTrack(
                apple = outgoingApple,
                genreIds = outgoingGenres,
                durationMs = outgoingPlanningMs,
                observedAssetDurationMs = outgoingDurationMs.takeIf { it > 0L },
                localLoudness = outgoingLocal?.samples,
            )
            val incomingTrack = CupertinoTrack(
                apple = incomingApple,
                genreIds = incomingGenres,
                durationMs = incomingPlanningMs,
                observedAssetDurationMs = incomingDurationMs.takeIf { it > 0L },
                localLoudness = incomingLocal?.samples,
            )
            val currentPositionMs = player.activeDeck.currentPosition.coerceAtLeast(0L)
            val decision = CupertinoAutoMixBridge.fallbackPlan(
                outgoing = outgoingTrack,
                incoming = incomingTrack,
                catalog = catalog,
                currentOutgoingPositionMs = currentPositionMs,
                allowUnknownIncoming = incomingPlanningMs <= 0L,
                allowLateStart = true,
            )
            if (decision == null) {
                Timber.tag(TAG).d(
                    "cupertino emergency fallback declined: reason=" + reason +
                        " currentPositionMs=" + currentPositionMs +
                        " outgoingDurationMs=" + outgoingDurationMs +
                        " incomingDurationMs=" + incomingDurationMs +
                        " incomingDurationUnknown=" + (incomingPlanningMs <= 0L) +
                        " " + CupertinoAutoMixBridge.inputSummary(outgoingTrack, incomingTrack),
                )
                return false
            }
            smartPlan = decision.plan
            smartPlanPair = outgoing.mediaId to incoming.mediaId
            smartPlanResolved = true
            Timber.tag(TAG).i(
                "cupertino emergency fallback plan: reason=" + reason +
                    " source=" + decision.source + " style=" + decision.styleId + " (" + decision.styleName + ")" +
                    " outgoingStartMs=" + decision.plan.outgoingStartMs +
                    " incomingStartMs=" + decision.plan.incomingStartMs +
                    " durationMs=" + decision.plan.durationMs +
                    " outEndMs=" + decision.outgoingEndMs + " inEndMs=" + decision.incomingEndMs +
                    " incomingDurationUnknown=" + (incomingPlanningMs <= 0L) +
                    " " + decision.inputSummary,
            )
            true
        } catch (error: Exception) {
            Timber.tag(TAG).w(error, "cupertino emergency fallback failed: reason=" + reason)
            false
        } catch (error: OutOfMemoryError) {
            Timber.tag(TAG).w(error, "cupertino emergency fallback ran out of memory: reason=" + reason)
            false
        }
    }

    /**
     * Arms one deck's target-aligned filter/out_gain schedule. CORE26 follows the 25G83
     * TahoeLaneDsp timeline (filters at sub-block start, per-frame gain ramp to the sub-block-end
     * out_gain); CORE27 follows TahoeDsp27 (midpoint values). The audio thread applies the outgoing
     * filters/gain as the outgoing song enters the transition window - including audio pre-buffered
     * before the transition starts - and the incoming filters/gain at the pre-buffered incoming
     * song position instead of a static progress-0 state. A plan without a DSP recipe clears the
     * schedule so no stale filter is left armed.
     */
    private fun armFilterSchedule(slot: Int, plan: SmartAutoMixPlan?, outgoing: Boolean) {
        val state = autoMixFilters?.getOrNull(slot) ?: return
        val filters = plan?.styleFilters
        if (plan == null || filters == null || !plan.filtersInDsp) {
            // Recovery is a no-op when the last baked gain was 1; it avoids a step when a schedule
            // is disarmed mid-fade (standby lost, target changed, or plan withdrawn).
            state.clearSchedule(recoverOutGain = true)
            return
        }
        val span = (if (outgoing) plan.outgoingSpanMs else plan.incomingSpanMs).takeIf { it > 0L } ?: plan.durationMs
        val start = if (outgoing) plan.outgoingStartMs else plan.incomingStartMs
        state.armSchedule(
            filters = filters,
            lane = if (outgoing) filters.outgoing else filters.incoming,
            ramps = if (outgoing) filters.outgoingRamps else filters.incomingRamps,
            startMs = start,
            endMs = start + span,
            outGainInDsp = plan.outGainInDsp,
            gainRampPerFrame = plan.gainRampPerFrame,
        )
    }

    /** Arms both decks (transition start / already-ready standby). */
    private fun armFilterSchedules(plan: SmartAutoMixPlan?) {
        val outgoingSlot = player.activeDeckSlot
        armFilterSchedule(outgoingSlot, plan, outgoing = true)
        armFilterSchedule(1 - outgoingSlot, plan, outgoing = false)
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
            smartPlanResolved || preparedTargetIndex < 0
        ) return
        val outgoing = player.currentMediaItem ?: return
        val incomingIndex = preparedTargetIndex
        val incoming = player.getMediaItemAt(incomingIndex)
        val attempt = outgoing.mediaId to incoming.mediaId
        if (smartPlan != null && autoMixPlanPairMatches(smartPlanPair, outgoing.mediaId, incoming.mediaId)) return
        val generation = sourceGeneration
        val preparation = preparationGeneration
        analysisTask.start(attempt) {
            var analysisAccepted = false
            fun targetStillCurrent(): Boolean =
                effectiveEnabled && configuration.mode == AutoMixMode.Smart && player.isPlaying &&
                    generation == sourceGeneration && preparation == preparationGeneration &&
                    preparedMediaId == incoming.mediaId &&
                    preparedTargetIndex == incomingIndex &&
                    player.getMediaItemAtOrNull(incomingIndex)?.queueEntryId == incoming.queueEntryId &&
                    player.currentMediaItem?.mediaId == outgoing.mediaId &&
                    player.currentMediaItem?.queueEntryId == outgoing.queueEntryId

            fun acceptEmergency(reason: String): Boolean {
                if (!targetStillCurrent()) return false
                val incomingDurationMs = player.getMediaItemAtOrNull(incomingIndex)?.metadata?.duration ?: 0L
                if (!installEmergencyFallback(
                        outgoing = outgoing,
                        incoming = incoming,
                        outgoingDurationMs = outgoingDurationMs,
                        incomingDurationMs = incomingDurationMs,
                        reason = reason,
                    )
                ) return false
                analysisAccepted = true
                prepareNext(force = true)
                return true
            }

            try {
                val incomingDurationMs = player.getMediaItemAtOrNull(incomingIndex)?.metadata?.duration ?: 0L
                // Cupertino (both 26 and 27 cores) is the And-Mix decision chain: Beat -> Smart ->
                // DeadAir -> Fallback, and nothing else. When every tier declines we intentionally
                // do not run the old MeloX planner, otherwise our audible behavior would diverge
                // from And-Mix. Apple's server analysis is the only analysis input.
                val plan = cupertinoPlan(outgoing, incoming, outgoingDurationMs, incomingDurationMs)?.plan
                currentCoroutineContext().ensureActive()
                if (targetStillCurrent()) {
                    if (plan != null) {
                        analysisAccepted = true
                        smartPlan = plan
                        smartPlanPair = attempt
                        smartPlanResolved = true
                        prepareNext(force = true)
                    } else if (!acceptEmergency("analysis-null")) {
                        // The full chain declined and no emergency plan could be installed (or an
                        // emergency plan installed while the analysis was in flight still stands).
                        // Either way the pair is settled; a null analysis never clears a plan that
                        // was already installed for it.
                        analysisAccepted = true
                        smartPlanResolved = true
                    }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                Timber.tag(TAG).w(error, "AutoMix analysis failed; trying the emergency fallback")
                acceptEmergency("exception")
            } catch (error: OutOfMemoryError) {
                Timber.tag(TAG).w(error, "AutoMix analysis ran out of memory; trying the emergency fallback")
                acceptEmergency("oom")
            } finally {
                // A failure settles the pair that is still on screen; one for a pair that moved on
                // does not. A pause cancels the pending analysis without settling the pair, so the
                // resumed playback can start the full analysis again.
                if (!analysisAccepted && player.isPlaying && generation == sourceGeneration &&
                    preparation == preparationGeneration &&
                    preparedMediaId == incoming.mediaId &&
                    preparedTargetIndex == incomingIndex &&
                    player.getMediaItemAtOrNull(incomingIndex)?.queueEntryId == incoming.queueEntryId &&
                    player.currentMediaItem?.mediaId == outgoing.mediaId &&
                    player.currentMediaItem?.queueEntryId == outgoing.queueEntryId
                ) {
                    smartPlanResolved = true
                }
                if (generation == sourceGeneration) {
                    val targetReplaced =
                        player.getMediaItemAtOrNull(incomingIndex)?.queueEntryId != incoming.queueEntryId ||
                            player.currentMediaItem?.queueEntryId != outgoing.queueEntryId
                    if (!analysisAccepted && preparedMediaId == incoming.mediaId &&
                        (preparation != preparationGeneration || targetReplaced)
                    ) {
                        analysisTask.allowRetry(attempt)
                    }
                }
            }
        }
    }

    /**
     * Warms the inputs the Smart decision chain and its emergency fallback read from cache:
     * Apple audio-analysis + genres for Apple catalog tracks, then the on-device loudness curve
     * when Apple has no loudness curve for the side (local/downloaded files). Only the current and
     * next AutoMix targets are kept; jobs for other tracks are cancelled, station streams are
     * skipped, and non-Smart/disabled states keep no jobs alive.
     */
    private fun prefetchAutoMixWindow() {
        if (released || !effectiveEnabled || configuration.mode != AutoMixMode.Smart) {
            cancelPrefetchJobs()
            return
        }
        val currentIndex = player.currentMediaItemIndex
        val nextIndex = nextAutoMixTargetIndex()
        val indices = listOf(currentIndex, nextIndex)
            .filter { it != C.INDEX_UNSET && it in 0 until player.mediaItemCount }
            .distinct()
        val items = indices.mapNotNull { player.getMediaItemAtOrNull(it) }
        val keep = items
            .filter { it.metadata?.stationStream == null }
            .map { it.mediaId }
            .toSet()
        prefetchJobs.keys.filter { it !in keep }.forEach { mediaId ->
            prefetchJobs.remove(mediaId)?.cancel()
        }
        for (item in items) {
            if (item.metadata?.stationStream != null) continue
            val mediaId = item.mediaId
            if (prefetchJobs[mediaId]?.isActive == true) continue
            val durationHintMs = autoMixPlanningDurationMs(
                metadataDurationMs = item.metadata?.duration ?: 0L,
                localDurationMs = 0L,
                observedDurationMs = if (mediaId == player.currentMediaItem?.mediaId) player.duration else 0L,
            )
            val job = scope.launch {
                try {
                    val ref = TrackRefCodec.decode(mediaId)
                    if (ref?.providerId == ProviderIds.APPLE_MUSIC) {
                        try {
                            appleAudioAnalysis?.prefetch(ref)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Timber.tag(TAG).w(error, "AutoMix analysis prefetch failed: mediaId=" + mediaId)
                        }
                    }
                    val apple = appleAudioAnalysis?.cachedAnalysis(ref)
                    if (autoMixShouldUseLocalLoudness(apple, durationHintMs)) {
                        try {
                            localLoudness?.curve(mediaId, durationHintMs)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            Timber.tag(TAG).w(error, "AutoMix loudness prefetch failed: mediaId=" + mediaId)
                        }
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Timber.tag(TAG).w(error, "AutoMix prefetch failed: mediaId=" + mediaId)
                } catch (error: OutOfMemoryError) {
                    Timber.tag(TAG).w(error, "AutoMix prefetch ran out of memory: mediaId=" + mediaId)
                }
            }
            prefetchJobs[mediaId] = job
            job.invokeOnCompletion { cause ->
                if (prefetchJobs[mediaId] === job) prefetchJobs.remove(mediaId)
                if (cause != null && cause !is CancellationException) {
                    Timber.tag(TAG).w(cause, "AutoMix prefetch job failed: mediaId=" + mediaId)
                }
            }
        }
    }

    /**
     * Releases the standby loader for a Smart pair that resolved without a plan (or whose
     * emergency fallback declined). The logical prepared target is kept so the resolved pair does
     * not restart its analysis on every monitor tick; a real target change resets the pair state
     * in [prepareNext] and releases the target as well.
     */
    private fun releaseStandbyForResolvedPair() {
        if (isTransitioning) return
        analysisTask.cancelPending()
        preRollJob?.cancel()
        preRollJob = null
        incomingPreRollStarted = false
        preparedIncomingStartMs = 0L
        preparedPreRollSongMs = 0L
        preparedPreRollWallMs = 0L
        val standby = player.standbyDeck
        if (standby.mediaItemCount != 0 || standby.playbackState != Player.STATE_IDLE) {
            preparationGeneration++
            standby.stop()
            standby.clearMediaItems()
            standby.playWhenReady = false
            standby.volume = 0f
            standby.playbackParameters = PlaybackParameters.DEFAULT
            standby.setPauseAtEndOfMediaItems(false)
        }
    }

    /** Cancels every in-flight AutoMix prefetch (disable, Fixed mode, release). */
    private fun cancelPrefetchJobs() {
        prefetchJobs.keys.toList().forEach { mediaId ->
            prefetchJobs.remove(mediaId)?.cancel()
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
        armFilterSchedules(plan)
        val outGainInDsp = plan?.outGainInDsp == true
        val durationMs = autoMixTransitionDurationMs(plan?.durationMs, configuration.durationMs)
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
            outGainInDsp = outGainInDsp,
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
        autoMixEffects?.getOrNull(incomingSlot)?.publishPitchPlan(
            transition.incomingRateLane,
            transition.incomingStartRate,
        )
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
        // A BeatMatched DSP27 recipe bakes RECEIVE_MIXER out_gain into the PCM (starting at 0 for
        // the incoming lane); both deck volumes stay at 1. Other plans keep the controller's
        // gain envelope on the deck volume, with the incoming lane muted until the overlap.
        incoming.volume = if (outGainInDsp) 1f else 0f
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
                // A BeatMatched DSP27 recipe bakes its RECEIVE_MIXER out_gain into the PCM at each
                // 64-frame sub-block (TahoeDsp27 L543-545); its deck volumes stay at unity. Other
                // plans carry the style/fallback gain envelope on the deck volume, with a lane the
                // style leaves alone keeping the crossfade curve above.
                val (outgoingGain, incomingGain) = if (transition.outGainInDsp) {
                    1f to 1f
                } else {
                    autoMixStyleGainsAt(
                        outgoingLaneProgress,
                        incomingLaneProgress,
                        baseOutgoingGain,
                        baseIncomingGain,
                        transition.styleGains,
                    )
                }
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
                // An armed schedule is evaluated by the audio thread at every 64-frame sub-block
                // (exact song-time ramps, including the pre-buffer). Only the legacy path without
                // a schedule writes the 20 ms controller-sampled settings here.
                val outgoingState = states.getOrNull(transition.outgoingSlot)
                if (outgoingState?.currentSchedule() == null) {
                    autoMixFilterAt(outgoingProgress, filters, filters.outgoing)?.let { settings ->
                        outgoingState?.apply(settings)
                    }
                }
                val incomingState = states.getOrNull(transition.incomingSlot)
                if (incomingState?.currentSchedule() == null) {
                    autoMixFilterAt(incomingProgress, filters, filters.incoming)?.let { settings ->
                        incomingState?.apply(settings)
                    }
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

    private fun resetAutoMixFilters(recoverOutGain: Boolean = false) {
        autoMixFilters?.forEach { it.reset(recoverOutGain) }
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
        if (bridgeMainStageActive) {
            bridgeMainStageActive = false
            bridgeExpectedActiveMediaId = transition.incomingMediaId
            autoMixSmart?.getOrNull(transition.outgoingSlot)?.clear()
            autoMixSmart?.getOrNull(transition.incomingSlot)?.clear()
            oldActive.stop()
            oldActive.clearMediaItems()
            oldActive.volume = 0f
            oldActive.playbackParameters = PlaybackParameters.DEFAULT
            oldActive.setPauseAtEndOfMediaItems(false)
            clearPreparedState(resetRetry = true)
            val bridgeDeferred = bridgeMainStageDeferred
            bridgeMainStageDeferred = null
            bridgeDeferred?.complete(true)
            return
        }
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
                    prefetchAutoMixWindow()
                }
            }
            clearPreparedState(resetRetry = true)
            // The new song is already playing; prefetch its pair while the reverb tail holds the
            // standby deck, instead of waiting for the tail to finish.
            prefetchAutoMixWindow()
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
        // A transition completes via promoteStandby, where onMediaItemTransition returns early:
        // the new current/next pair still has to enter the prefetch window.
        prefetchAutoMixWindow()
    }

    private fun cancelTransition(prepareAfterCancel: Boolean, smoothRecovery: Boolean = false) {
        endPauseRecovery.cancel()
        stopRecovery()
        preRollJob?.cancel()
        preRollJob = null
        incomingPreRollStarted = false
        clearPitchPlans()
        // A cancelled BeatMatched transition has out_gain baked into the buffered PCM; let the
        // audio thread ramp the last gain back to 1 instead of stepping when the schedule clears.
        resetAutoMixFilters(recoverOutGain = true)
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
        if (bridgeMainStageActive) {
            bridgeMainStageActive = false
            bridgeMainStageDeferred?.complete(false)
            bridgeMainStageDeferred = null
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
        // A cleared standby no longer owns a transition; disarm any filter schedule/pitch plan
        // that was armed for it so the next target starts from the bypass/unity defaults. If the
        // outgoing lane was mid-fade, let the audio thread ramp the baked gain back to unity.
        autoMixFilters?.forEach { it.clearSchedule(recoverOutGain = true) }
        clearPitchPlans()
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
        if (variantBridgeJob?.isActive == true) {
            bridgeMainStageDeferred?.complete(false)
            return
        }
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

    private fun cancelVariantBridge(restoreDefault: Boolean = bridgeRestoreDefaultOnAbort) {
        bridgeRestoreDefaultOnAbort = restoreDefault
        bridgeGeneration++
        bridgeStagesCommitted = false
        bridgeMainStageActive = false
        bridgeMainStageDeferred?.cancel(CancellationException("bridge-cancelled"))
        bridgeMainStageDeferred = null
        clearBridgeVariantContexts()
        variantBridgeJob?.cancel()
        if (activeTransition != null && !isPromotingDeck) {
            cancelTransition(prepareAfterCancel = false)
        }
    }

    private fun clearBridgeVariantContexts() {
        val provider = variantSourceProvider ?: return
        provider.setSpatialVariantTargetForPhysicalDeck(0, null)
        provider.setSpatialVariantTargetForPhysicalDeck(1, null)
    }

    private fun bridgeFailureKey(outgoing: MediaItem, incoming: MediaItem): String =
        bridgeCycleAttemptKey(outgoing.queueEntryId, outgoing.mediaId, incoming.queueEntryId, incoming.mediaId)

    private fun recordBridgeFailure(key: String) {
        val now = SystemClock.elapsedRealtime()
        bridgeFailureRecords[key] = bridgeFailureAfterAttempt(bridgeFailureRecords[key], now)
        if (bridgeFailureRecords.size > BRIDGE_FAILURE_CACHE_MAX_ENTRIES) {
            val oldest = bridgeFailureRecords.minByOrNull { it.value.lastFailureMs }?.key
            if (oldest != null) bridgeFailureRecords.remove(oldest)
        }
    }

    private fun startVariantBridgeIfAppropriate(remainingMs: Long): Boolean {
        val provider = variantSourceProvider ?: return false
        if (released || !effectiveEnabled || variantBridgeJob != null || !player.isPlaying || smartTailDeck != null) {
            return false
        }
        val nextIndex = nextAutoMixTargetIndex()
        if (nextIndex == C.INDEX_UNSET || nextIndex !in 0 until player.mediaItemCount) return false
        val outgoing = player.currentMediaItem ?: return false
        val incoming = player.getMediaItemAtOrNull(nextIndex) ?: return false
        if (outgoing.metadata?.stationStream != null || incoming.metadata?.stationStream != null) return false
        val smartMode = configuration.mode == AutoMixMode.Smart
        val matchedPlan = if (smartMode) {
            smartPlan?.takeIf { autoMixPlanPairMatches(smartPlanPair, outgoing.mediaId, incoming.mediaId) }
        } else {
            null
        }
        // Smart without concrete plan must never crossfade early; style 33/44 reverb tail uses other decks.
        if (smartMode && (matchedPlan == null || matchedPlan.styleId == 33 || matchedPlan.styleId == 44)) return false
        if (!smartMode && (matchedPlan?.styleId == 33 || matchedPlan?.styleId == 44)) return false

        val outgoingIndex = player.currentMediaItemIndex
        if (outgoingIndex !in 0 until player.mediaItemCount || nextIndex == outgoingIndex) return false
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0L) return false
        val crossfadeMs = DEFAULT_BRIDGE_CROSSFADE_MS
        val mainStartMs = bridgeMainOverlapStartPositionMs(
            smartMode = smartMode,
            planOutgoingStartMs = matchedPlan?.outgoingStartMs,
            outgoingDurationMs = duration,
            fixedDurationMs = configuration.durationMs,
        ) ?: return false
        val s1StartTarget = bridgeS1CrossfadeStartPositionMs(mainStartMs, crossfadeMs)
        if (!bridgeS1StartWindowOk(player.currentPosition, s1StartTarget)) return false

        val cycleKey = bridgeFailureKey(outgoing, incoming)
        if (!bridgeShouldAttemptOnceInCycle(bridgeAttemptedCycleKeys, cycleKey)) return false
        if (!bridgeRetryAllowedAfterFailure(bridgeFailureRecords[cycleKey], SystemClock.elapsedRealtime())) return false
        bridgeAttemptedCycleKeys.add(cycleKey)
        if (bridgeAttemptedCycleKeys.size > BRIDGE_CYCLE_ATTEMPT_CACHE_MAX) {
            val firstKey = bridgeAttemptedCycleKeys.firstOrNull()
            if (firstKey != null) bridgeAttemptedCycleKeys.remove(firstKey)
        }

        bridgeGeneration++
        val myGeneration = bridgeGeneration
        bridgeOutgoingMediaId = outgoing.mediaId
        bridgeExpectedActiveMediaId = outgoing.mediaId
        bridgeRestoreDefaultOnAbort = false
        val mainDurationMs = matchedPlan?.durationMs ?: configuration.durationMs
        val baseSpec = BridgeRunSpec(
            outgoingMediaId = outgoing.mediaId,
            incomingMediaId = incoming.mediaId,
            outgoingEntryId = outgoing.queueEntryId,
            incomingEntryId = incoming.queueEntryId,
            outgoingIndex = outgoingIndex,
            incomingIndex = nextIndex,
            outgoingIsAtmos = false,
            incomingIsAtmos = false,
            mainOverlapDurationMs = mainDurationMs,
            crossfadeMs = crossfadeMs,
            s1StartPositionMs = s1StartTarget,
        )

        lateinit var jobHandle: Job
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                val probed = withTimeoutOrNull(BRIDGE_DEFAULT_PROBE_TIMEOUT_MS) {
                    val incomingAtmos = provider.defaultVariantServesAtmos(incoming.mediaId)
                        ?: return@withTimeoutOrNull null
                    val outgoingAtmos = provider.isCurrentDefaultSourceAtmos(outgoing.mediaId)
                        ?: return@withTimeoutOrNull null
                    outgoingAtmos to incomingAtmos
                }
                if (probed == null) {
                    recordBridgeFailure(cycleKey)
                    return@launch
                }
                val spec = baseSpec.copy(outgoingIsAtmos = probed.first, incomingIsAtmos = probed.second)
                val stages = buildBridgeStageSpecs(
                    spec.outgoingIndex, spec.incomingIndex, spec.outgoingIsAtmos, spec.incomingIsAtmos, spec.crossfadeMs,
                )
                val remainingNow = player.duration - player.currentPosition
                if (stages.isEmpty() ||
                    !bridgeWindowFeasible(remainingNow, spec.mainOverlapDurationMs, spec.crossfadeMs, stages) ||
                    !bridgeS1StartWindowOk(player.currentPosition, s1StartTarget, minLeadMs = 2_000L) ||
                    !bridgePairRevalidatedAfterProbe(
                        expectedOutgoingEntryId = outgoing.queueEntryId,
                        expectedIncomingEntryId = incoming.queueEntryId,
                        actualOutgoingEntryId = player.currentMediaItem?.queueEntryId,
                        actualIncomingEntryId = player.getMediaItemAtOrNull(nextIndex)?.queueEntryId,
                        expectedOutgoingIndex = outgoingIndex,
                        actualOutgoingIndex = player.currentMediaItemIndex,
                        expectedNextIndex = nextIndex,
                        actualNextIndex = nextAutoMixTargetIndex(),
                        isPlaying = player.isPlaying && player.playWhenReady,
                        hasActiveTransition = activeTransition != null,
                    )
                ) {
                    return@launch
                }
                bridgeStagesCommitted = true
                activeBridgeSpec = spec
                activeBridgePlan = matchedPlan
                val result = AutoMixVariantBridgeRunner(ExoBridgeHost(jobHandle, myGeneration)).run(spec)
                Timber.tag(TAG).i("variant bridge result=" + result.toString())
                when (result) {
                    is BridgeRunResult.Completed -> bridgeFailureRecords.remove(cycleKey)
                    is BridgeRunResult.FallbackBeforeBridgeSwitch,
                    is BridgeRunResult.RolledBackToDefault,
                    is BridgeRunResult.ContinuedCurrentAudible -> recordBridgeFailure(cycleKey)
                    BridgeRunResult.NotNeeded -> Unit
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Exception) {
                Timber.tag(TAG).w(t, "variant bridge failed unexpectedly")
                if (myGeneration == bridgeGeneration) recordBridgeFailure(cycleKey)
            } finally {
                if (variantBridgeJob === jobHandle) {
                    bridgeStagesCommitted = false
                    bridgeMainStageActive = false
                    bridgeMainStageDeferred = null
                    activeBridgeSpec = null
                    activeBridgePlan = null
                    bridgeOutgoingMediaId = null
                    bridgeRestoreDefaultOnAbort = false
                    clearBridgeVariantContexts()
                    variantBridgeJob = null
                }
                if (myGeneration == bridgeGeneration && !released && effectiveEnabled) {
                    prepareNext(force = true)
                    prefetchAutoMixWindow()
                }
            }
        }
        jobHandle = job
        variantBridgeJob = job
        job.start()
        return true
    }

    private fun prepareBridgeStandbyDeck(
        variant: BridgeSourceVariant,
        targetIndex: Int,
        startPositionMs: Long,
        expectedMediaId: String,
        initialRate: Float = 1f,
        beforePrebufferArm: (() -> Unit)? = null,
    ): Boolean {
        if (targetIndex !in 0 until player.mediaItemCount) return false
        val originalTarget = player.getMediaItemAt(targetIndex)
        if (originalTarget.mediaId != expectedMediaId) return false
        val standby = player.standbyDeck
        val standbySlot = 1 - player.activeDeckSlot

        // Reset slot DSP before any S2 arm/prebuffer (never wipe an already-armed S2 schedule).
        autoMixFilters?.getOrNull(standbySlot)?.reset()
        autoMixEffects?.getOrNull(standbySlot)?.reset()
        autoMixSmart?.getOrNull(standbySlot)?.clear()
        incomingStartStateKey = null

        // Per-physical-deck local DataSource context token; MediaItem and Timeline remain original.
        variantSourceProvider?.setSpatialVariantTargetForPhysicalDeck(
            standbySlot,
            if (variant == BridgeSourceVariant.Spatial) expectedMediaId else null,
        )
        val items = List(player.mediaItemCount, player::getMediaItemAt)
        standby.stop()
        standby.clearMediaItems()
        standby.setPauseAtEndOfMediaItems(false)
        standby.playWhenReady = false
        standby.volume = 0f
        standby.playbackParameters = PlaybackParameters(bridgeStandbyInitialPlaybackRate(initialRate))
        standby.repeatMode = player.repeatMode
        standby.playlistMetadata = player.playlistMetadata
        standby.trackSelectionParameters = player.trackSelectionParameters

        // Arm S2 DSP/pitch after reset and before prebuffer rendering (same order as original prepareNext).
        beforePrebufferArm?.invoke()

        standby.setMediaItems(items, targetIndex, startPositionMs.coerceAtLeast(0L))
        standby.setShuffleOrder(player.activeDeck.shuffleOrder)
        standby.shuffleModeEnabled = player.shuffleModeEnabled
        standby.prepare()
        bridgeBoundVariantByDeck[standby] = variant
        return true
    }

    private inner class ExoBridgeHost(
        private val myJob: Job,
        private val generation: Long,
    ) : BridgeHost {
        private fun isStageCurrent(): Boolean =
            !released && generation == bridgeGeneration && variantBridgeJob === myJob

        override val clockMs: Long get() = SystemClock.elapsedRealtime()
        override val activePositionMs: Long get() = player.activeDeck.currentPosition
        override val standbyPositionMs: Long get() = player.standbyDeck.currentPosition
        override val activeIndex: Int get() = player.activeDeck.currentMediaItemIndex
        override val standbyIndex: Int get() = player.standbyDeck.currentMediaItemIndex
        override val activeMediaId: String? get() = player.activeDeck.currentMediaItem?.mediaId
        override val standbyMediaId: String? get() = player.standbyDeck.currentMediaItem?.mediaId
        override val activeEntryId: String? get() = player.activeDeck.currentMediaItem?.queueEntryId
        override val standbyEntryId: String? get() = player.standbyDeck.currentMediaItem?.queueEntryId
        override val activeVariant: BridgeSourceVariant
            get() = bridgeBoundVariantByDeck[player.activeDeck] ?: BridgeSourceVariant.Default
        override val standbyVariant: BridgeSourceVariant
            get() = bridgeBoundVariantByDeck[player.standbyDeck] ?: BridgeSourceVariant.Default
        override val activePlaybackReady: Boolean
            get() = player.activeDeck.playbackState == Player.STATE_READY && player.activeDeck.playerError == null
        override val activePlaybackError: Boolean get() = player.activeDeck.playerError != null
        override val standbyReady: Boolean
            get() = player.standbyDeck.playbackState == Player.STATE_READY && player.standbyDeck.playerError == null
        override val standbyError: Boolean get() = player.standbyDeck.playerError != null
        override val userPlayWhenReady: Boolean get() = player.playWhenReady
        override val restoreDefaultOnAbort: Boolean get() = bridgeRestoreDefaultOnAbort

        override suspend fun prefetchVariant(mediaId: String, variant: BridgeSourceVariant): Boolean {
            if (!isStageCurrent()) return false
            return variantSourceProvider?.prefetchVariant(mediaId, variant) == true
        }

        override suspend fun prepareStandbyVariant(
            variant: BridgeSourceVariant,
            targetIndex: Int,
            startPositionMs: Long,
            expectedMediaId: String,
        ): Boolean = try {
            if (!isStageCurrent()) false
            else prepareBridgeStandbyDeck(variant, targetIndex, startPositionMs, expectedMediaId)
        } catch (_: Exception) {
            false
        }

        override fun startBridgeCrossfadePlayback() {
            if (!isStageCurrent()) return
            player.activeDeck.playbackParameters = PlaybackParameters.DEFAULT
            player.standbyDeck.playbackParameters = PlaybackParameters.DEFAULT
            player.standbyDeck.volume = 0f
            player.standbyDeck.playWhenReady = player.playWhenReady
            clearBridgeVariantContexts()
        }

        override fun setActiveBridgeGain(gain: Float) {
            if (isStageCurrent()) player.activeDeck.volume = gain
        }

        override fun setStandbyBridgeGain(gain: Float) {
            if (isStageCurrent()) player.standbyDeck.volume = gain
        }

        override fun promoteBridgeStandby(): BridgePromotionResult {
            if (!isStageCurrent()) {
                return BridgePromotionResult(false, player.activeDeck.currentPosition, player.activeDeck.currentPosition)
            }
            val oldDeck = player.activeDeck
            val before = oldDeck.currentPosition
            isPromotingDeck = true
            try {
                player.promoteStandby() // returns OLD deck; never use its position as promoted position
            } finally {
                isPromotingDeck = false
            }
            val newActive = player.activeDeck
            val after = newActive.currentPosition
            newActive.volume = 1f
            newActive.playbackParameters = PlaybackParameters.DEFAULT
            bridgeExpectedActiveMediaId = newActive.currentMediaItem?.mediaId

            // Only stop/clear the OLD deck; new active keeps playing untouched.
            oldDeck.stop()
            oldDeck.clearMediaItems()
            oldDeck.playWhenReady = false
            oldDeck.volume = 0f
            oldDeck.setPauseAtEndOfMediaItems(false)
            bridgeBoundVariantByDeck.remove(oldDeck)
            return BridgePromotionResult(true, before, after)
        }

        override suspend fun runMainAutoMixStage(): Boolean {
            val spec = activeBridgeSpec ?: return false
            val plan = if (configuration.mode == AutoMixMode.Smart) activeBridgePlan else null
            val incomingSlot = 1 - player.activeDeckSlot
            val variant = if (spec.incomingIsAtmos) BridgeSourceVariant.Spatial else BridgeSourceVariant.Default
            val startMs = plan?.incomingStartMs?.coerceAtLeast(0L) ?: 0L
            val initialRate = bridgeStandbyInitialPlaybackRate(plan?.incomingStartRate)

            if (!prepareBridgeStandbyDeck(
                    variant = variant,
                    targetIndex = spec.incomingIndex,
                    startPositionMs = startMs,
                    expectedMediaId = spec.incomingMediaId,
                    initialRate = initialRate,
                    beforePrebufferArm = {
                        applyIncomingStartState(incomingSlot, plan)
                        armFilterSchedule(incomingSlot, plan, outgoing = false)
                        autoMixEffects?.getOrNull(incomingSlot)?.publishPitchPlan(
                            plan?.incomingRateLane,
                            plan?.incomingStartRate ?: 1f,
                        )
                    },
                )
            ) return false

            preparedMediaId = spec.incomingMediaId
            preparedTargetIndex = spec.incomingIndex
            preparedIncomingStartMs = startMs
            preparedPreRollSongMs = 0L
            preparedPreRollWallMs = 0L
            incomingPreRollStarted = true

            while (true) {
                currentCoroutineContext().ensureActive()
                if (!isStageCurrent()) return false
                val s = player.standbyDeck
                val variantOk = (bridgeBoundVariantByDeck[s] ?: BridgeSourceVariant.Default) == variant
                val standbyReadyAligned = bridgeMainStageAlignmentReady(
                    playbackStateReady = s.playbackState == Player.STATE_READY,
                    hasPlayerError = s.playerError != null,
                    currentMediaId = s.currentMediaItem?.mediaId,
                    expectedMediaId = spec.incomingMediaId,
                    currentIndex = s.currentMediaItemIndex,
                    expectedIndex = spec.incomingIndex,
                    currentPositionMs = s.currentPosition,
                    expectedPositionMs = startMs,
                    variantMatchesExpected = variantOk,
                    toleranceMs = BRIDGE_MAIN_STAGE_POSITION_TOLERANCE_MS,
                )
                val outPos = player.activeDeck.currentPosition
                val outDur = player.duration
                val shouldBeginMain = autoMixShouldBeginTransition(
                    smartMode = configuration.mode == AutoMixMode.Smart,
                    plan = plan,
                    planResolved = true,
                    fallbackBehavior = AutoMixFallbackBehavior.Normal,
                    currentPositionMs = outPos,
                    remainingMs = outDur - outPos,
                    durationMs = configuration.durationMs,
                    shortFallbackDurationMs = SHORT_FALLBACK_DURATION_MS,
                )
                if (standbyReadyAligned && shouldBeginMain) {
                    if (!bridgeMainPlanStartWithinWindow(plan?.outgoingStartMs, outPos)) return false
                    break
                }
                if (s.playerError != null || s.currentMediaItem?.mediaId != spec.incomingMediaId || !player.playWhenReady) {
                    return false
                }
                delay(20L)
            }
            clearBridgeVariantContexts()

            val deferred = CompletableDeferred<Boolean>()
            bridgeMainStageDeferred = deferred
            bridgeMainStageActive = true
            beginTransition(plan)
            if (activeTransition == null) {
                bridgeMainStageActive = false
                bridgeMainStageDeferred = null
                return false
            }
            return try {
                deferred.await()
            } catch (ce: CancellationException) {
                bridgeMainStageActive = false
                bridgeMainStageDeferred = null
                if (activeTransition != null) cancelTransition(prepareAfterCancel = false)
                throw ce
            }
        }

        override fun cleanupBridgeStandby() {
            if (variantBridgeJob !== myJob) return
            clearBridgeVariantContexts()
            if (activeTransition != null) {
                cancelTransition(prepareAfterCancel = false)
            }
            val standby = player.standbyDeck
            standby.stop()
            standby.clearMediaItems()
            standby.playWhenReady = false
            standby.volume = 0f
            standby.playbackParameters = PlaybackParameters.DEFAULT
        }

        override fun restoreActiveBridgeDefaults(keepPlaying: Boolean) {
            if (variantBridgeJob !== myJob || released) return
            val active = player.activeDeck
            active.volume = 1f
            active.playbackParameters = PlaybackParameters.DEFAULT
            if (!keepPlaying) active.playWhenReady = false
        }

        override fun restoreDefaultSourceAfterUserPauseOrSeek() {
            if (variantBridgeJob !== myJob || released || !bridgeRestoreDefaultOnAbort) return
            val active = player.activeDeck
            val originalItems = List(player.mediaItemCount, player::getMediaItemAt)
            if (originalItems.isEmpty()) return
            val index = active.currentMediaItemIndex.coerceIn(0, originalItems.size - 1)
            val position = active.currentPosition.coerceAtLeast(0L)
            val wantPlay = active.playWhenReady
            val slot = player.activeDeckSlot
            variantSourceProvider?.setSpatialVariantTargetForPhysicalDeck(slot, null)
            autoMixFilters?.getOrNull(slot)?.reset()
            autoMixEffects?.getOrNull(slot)?.reset()
            autoMixSmart?.getOrNull(slot)?.clear()
            isPromotingDeck = true
            try {
                active.stop()
                active.clearMediaItems()
                active.setMediaItems(originalItems, index, position)
                active.prepare()
                active.playWhenReady = wantPlay
            } finally {
                isPromotingDeck = false
            }
        }
    }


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

/**
 * The standby deadline: at most 5 s before the configured transition window opens, the standby
 * deck must be prepared (and a Smart pair without a plan gets its emergency fallback). Shared by
 * [shouldDeferAutoMixStandby] and the emergency-fallback trigger so the two cannot drift apart.
 */
internal fun autoMixFallbackWindowMs(durationMs: Long): Long = durationMs.coerceAtLeast(1_000L) + 5_000L

/**
 * Whether a Smart pair with no plan should try the synchronous emergency A1 fallback now.
 * Only the final standby window qualifies (positive remaining time inside the deadline); a plan
 * that already exists, or a Fixed-mode pair, never triggers it.
 */
internal fun autoMixShouldInstallEmergencyFallback(
    smartMode: Boolean,
    plan: SmartAutoMixPlan?,
    remainingMs: Long,
    durationMs: Long,
): Boolean = smartMode && plan == null && remainingMs in 1..autoMixFallbackWindowMs(durationMs)

/**
 * True when Apple published a non-empty, all-finite loudness curve for this side. An empty or
 * non-finite curve is not a loudness map (the bridge treats it as absent), so the on-device curve
 * is allowed to stand in for it.
 */
internal fun autoMixAppleLoudnessUsable(apple: AppleAudioAnalysis?): Boolean {
    val curve = apple?.loudnessCurve ?: return false
    return curve.isNotEmpty() && curve.all { it.isFinite() }
}

/**
 * Whether the on-device curve should be fetched for a side. It stands in for a missing/invalid
 * Apple curve, and also when no planning duration is known yet: the bridge can only map an Apple
 * curve to song time when it has a duration, and the decoded curve carries its own duration.
 */
internal fun autoMixShouldUseLocalLoudness(apple: AppleAudioAnalysis?, knownDurationMs: Long): Boolean =
    !autoMixAppleLoudnessUsable(apple) || knownDurationMs <= 1_000L

/**
 * Whether the pair analysis state must be reset for the target about to be prepared. It changes
 * when the target or the outgoing item changes, when a non-null plan belongs to another pair, or
 * when the state was created for another outgoing item. The outgoing identity is what catches a
 * repeat-one loop where the target media id is the same as the current item.
 */
internal fun autoMixPairChanged(
    analysisOutgoingId: String?,
    outgoingMediaId: String?,
    preparedMediaId: String?,
    preparedTargetIndex: Int,
    nextTargetMediaId: String,
    nextTargetIndex: Int,
    planPair: Pair<String, String>?,
): Boolean = analysisOutgoingId != outgoingMediaId ||
    preparedMediaId != nextTargetMediaId ||
    preparedTargetIndex != nextTargetIndex ||
    (planPair != null && planPair != (outgoingMediaId to nextTargetMediaId))

/**
 * Planning duration for one side of a pair: metadata duration first, then the decoded local
 * curve duration (local/downloaded files), then the observed/player duration, and 0 when the
 * incoming duration is genuinely unknown (the emergency fallback then uses a nominal 2 s window).
 */
internal fun autoMixPlanningDurationMs(
    metadataDurationMs: Long,
    localDurationMs: Long,
    observedDurationMs: Long,
): Long = metadataDurationMs.takeIf { it > 1_000L }
    ?: localDurationMs.takeIf { it > 1_000L }
    ?: observedDurationMs.takeIf { it > 1_000L }
    ?: 0L

/**
 * Whether [planPair] belongs to the outgoing/target pair currently on screen. Emergency fallback
 * plans have no analysis attempt, so the pair is the only identity that can validate a plan.
 */
internal fun autoMixPlanPairMatches(
    planPair: Pair<String, String>?,
    outgoingMediaId: String?,
    targetMediaId: String?,
): Boolean = planPair != null && outgoingMediaId != null && targetMediaId != null &&
    planPair == (outgoingMediaId to targetMediaId)

/** A completed Smart plan reuses its analyzed head; other modes load near their fixed transition. */
internal fun shouldDeferAutoMixStandby(
    hasPlan: Boolean,
    remainingMs: Long,
    fixedTransitionDurationMs: Long,
): Boolean = !hasPlan && remainingMs > autoMixFallbackWindowMs(fixedTransitionDurationMs)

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
    // Smart = 自动过渡 (And-Mix/Cupertino decision chain); Fixed = 交叉淡入淡出 (fixed duration and
    // fade curve, no analysis). The two modes expose disjoint settings in the UI.
    mode = this[AutoMixModeKey].toEnum(AutoMixMode.Smart),
    core = this[AutoMixCoreKey].toEnum(AutoMixCore.Core26),
    durationMs = (((this[AutoMixDurationKey] ?: 8f).coerceIn(1f, 12f)) * 1_000).toLong(),
    fadeCurve = this[AutoMixFadeCurveKey].toEnum(AutoMixFadeCurve.EqualPower),
)
