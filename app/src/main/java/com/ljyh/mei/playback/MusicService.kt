package com.ljyh.mei.playback

import android.app.PendingIntent
import android.app.NotificationChannel
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.audiofx.AudioEffect
import android.net.ConnectivityManager
import android.os.Binder
import android.os.Bundle
import android.os.PowerManager
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.ui.text.toLowerCase
import androidx.core.net.toUri
import androidx.datastore.preferences.core.edit
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Player.EVENT_POSITION_DISCONTINUITY
import androidx.media3.common.Player.EVENT_TIMELINE_CHANGED
import androidx.media3.common.Timeline
import androidx.media3.common.audio.SonicAudioProcessor
import com.ljyh.mei.playback.automix.AutoMixAudioProcessorChain
import com.ljyh.mei.playback.automix.AutoMixSmartPcmProcessor
import com.ljyh.mei.playback.automix.AutoMixSmartState
import com.ljyh.mei.playback.automix.AutoMixTimePitchAudioProcessor
import com.ljyh.mei.playback.automix.LocalLoudnessAnalyzer
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import com.ljyh.mei.source.api.*
import com.ljyh.mei.source.core.AppleArtistLogoResolver
import com.ljyh.mei.source.core.PlaybackResolutionException
import com.ljyh.mei.source.api.TrackRefCodec
import com.ljyh.mei.source.core.SourceRouter
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import app.cadence.playback.Eac3AudioRenderer
import app.cadence.playback.AlacAudioRenderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import android.os.Handler
import androidx.media3.exoplayer.mediacodec.MediaCodecUtil
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlaybackStats
import androidx.media3.exoplayer.analytics.PlaybackStatsListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.AudioOutputProvider
import androidx.media3.exoplayer.audio.AudioTrackAudioOutputProvider
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.SilenceSkippingAudioProcessor
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaConstants
import androidx.media3.session.CommandButton
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionError
import androidx.media3.session.SessionResult
import androidx.media3.session.MediaController
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionToken
import coil3.SingletonImageLoader
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import com.ljyh.mei.MainActivity
import com.ljyh.mei.ui.component.player.floatingLyricsPipParams
import com.ljyh.mei.ui.component.player.hasFloatingLyricsBackgroundPermission
import androidx.lifecycle.Lifecycle
import com.ljyh.mei.R
import com.ljyh.mei.constants.AllowConcurrentPlaybackKey
import com.ljyh.mei.constants.AudioOutputMode
import com.ljyh.mei.constants.AudioOutputModeKey
import com.ljyh.mei.constants.IsShuffleModeKey
import com.ljyh.mei.constants.PreviousPlaybackKey
import com.ljyh.mei.constants.LoopPlaybackKey
import com.ljyh.mei.constants.NotificationAction
import com.ljyh.mei.constants.NotificationLeftActionKey
import com.ljyh.mei.constants.NotificationRightActionKey
import com.ljyh.mei.constants.AudioQuality
import com.ljyh.mei.constants.AudioQualityKey
import com.ljyh.mei.constants.SpatialAudioKey
import com.ljyh.mei.constants.NoAudioSourceKey
import com.ljyh.mei.constants.RepeatModeKey
import com.ljyh.mei.constants.UserAgent
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.metadata
import com.ljyh.mei.data.model.room.PlaylistType
import com.ljyh.mei.data.model.room.Song
import com.ljyh.mei.data.model.toMediaItem
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.data.model.toSourceTrack
import com.ljyh.mei.di.repository.HistoryRepository
import com.ljyh.mei.di.repository.LocalPlaylistRepository
import com.ljyh.mei.di.repository.PlaylistSongCrossRefRepository
import com.ljyh.mei.di.repository.SongRepository
import com.ljyh.mei.extensions.currentMetadata
import com.ljyh.mei.extensions.mediaItems
import com.ljyh.mei.extensions.togglePlayPause
import com.ljyh.mei.playback.CacheManager.getCacheDataSourceFactory
import com.ljyh.mei.playback.CacheManager.findFullyCachedPlaybackKey
import com.ljyh.mei.playback.CacheManager.removePlaybackEntries
import com.ljyh.mei.playback.queue.ListQueue
import com.ljyh.mei.playback.queue.Queue
import com.ljyh.mei.sing.KaraokeVocalProcessor
import com.ljyh.mei.sing.KaraokeSettingsState
import com.ljyh.mei.sing.KaraokeRuntimeState
import com.ljyh.mei.sing.KARAOKE_MODEL_FILE
import com.ljyh.mei.utils.CoilBitmapLoader
import com.ljyh.mei.utils.dataStore
import com.ljyh.mei.utils.get
import com.ljyh.mei.utils.toEnum
import com.ljyh.mei.widget.MusicWidgets
import com.ljyh.mei.widget.WidgetLyrics
import dagger.hilt.android.AndroidEntryPoint
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import timber.log.Timber
import java.lang.ref.WeakReference
import java.util.Locale.getDefault
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject


@UnstableApi
@AndroidEntryPoint
class MusicService : MediaLibraryService(),
    Player.Listener,
    PlaybackStatsListener.Callback {

    lateinit var player: StableDeckPlayer
    val beatMeter = PlaybackBeatMeter()
    private lateinit var audioPlayer: AudioPlayer
    private lateinit var flymeLyricsPublisher: FlymeStatusBarLyricsPublisher
    private lateinit var flymeNotificationProvider: FlymeLyricsNotificationProvider
    private lateinit var systemLyricsBridge: SystemLyricsBridge

    @Inject
    lateinit var lyricManager: com.ljyh.mei.utils.lyric.LyricManager
    private lateinit var autoMixController: AutoMixController
    internal val autoMixStatus get() = autoMixController.status
    internal val upcomingAutoMixTrack get() = autoMixController.upcoming
    internal val autoMixTracks get() = autoMixController.mixTracks
    internal fun incomingMixPositionMs() = autoMixController.incomingVisualPositionMs()
    private lateinit var equalizerConfigurationState: EqualizerConfigurationState

    /** 唱歌：设置快照 + 每个 deck 一个处理器（未启用时整段直通）。强度走实时快照，拖动滑块不必等 DataStore。 */
    private lateinit var karaokeSettingsState: KaraokeSettingsState

    /**
     * 唱歌处理器按 deck 各建一个。Media3 的 AudioProcessor 内部带着输出缓冲与待处理队列，
     * 两个 sink 共用一个实例时，一边 configure/flush 会清掉另一边正在写的 buffer：播放线程
     * 随后拿到的 ByteBuffer 位置/上限全乱，AutoMix 备用 deck 起播时就会报
     * `newPosition > limit` 和 `getBuffer(index, limit=0)`，整首歌被判失败。
     * 处理器本身很轻，模型是懒加载的。
     */
    private val karaokeProcessors = arrayOfNulls<KaraokeVocalProcessor>(2)

    /** Per-deck AutoMix filter states (LOW_PASS / HI_PASS of the chosen style); one per deck slot. */
    private val autoMixFilterStates = listOf(AutoMixFilterState(), AutoMixFilterState())

    /** Per-deck AutoMix send/delay states (AUX_DELAY lanes of the chosen style); one per deck slot. */
    private val autoMixEffectStates = listOf(AutoMixEffectState(), AutoMixEffectState())
    private val autoMixSmartStates = listOf(AutoMixSmartState(), AutoMixSmartState())

    private fun createKaraokeProcessor(deckSlot: Int): KaraokeVocalProcessor =
        karaokeProcessors[deckSlot] ?: KaraokeVocalProcessor(
            settings = { KaraokeRuntimeState.snapshot() },
            modelFile = { File(filesDir, KARAOKE_MODEL_FILE) },
        ).also { karaokeProcessors[deckSlot] = it }
    private lateinit var usbAudioOutput: UsbAudioOutput
    val audioOutputStatus get() = usbAudioOutput.status
    internal lateinit var outputDevices: PlaybackOutputDevices
        private set
    private var audioOutputMode = AudioOutputMode.AudioTrack
    val context = this
    private lateinit var mediaSession: MediaLibrarySession
    private var notificationLeftAction = NotificationAction.PlayMode
    private var notificationRightAction = NotificationAction.Like
    private var skipUnavailableTracks = true
    private var notificationSignedIn = false
    private var notificationLikeOwner: MusicProvider? = null
    private var notificationLikeRef: TrackRef? = null
    private var notificationLiked: Boolean? = null
    private var notificationLikeGeneration = 0L
    private var notificationLikeMutation: Job? = null
    private var notificationLikeJob: Job? = null
    private var notificationButtons: List<CommandButton> = emptyList()
    private var floatingLyricsActivity = WeakReference<MainActivity>(null)
    private var floatingLyricsEnabled = false

    lateinit var sleepTimer: SleepTimer
    lateinit var sleepTimerNotification: SleepTimerNotification
        private set
    private val serviceJob = SupervisorJob()
    private val serviceExceptionHandler = CoroutineExceptionHandler { _, error ->
        if (error !is CancellationException) {
            Timber.tag("MusicService").e(error, "Unhandled playback coroutine failure")
        }
    }
    var scope = CoroutineScope(Dispatchers.Main + serviceJob + serviceExceptionHandler)
    private val automaticCachePlayback = AutomaticCachePlaybackTracker(scope)
    private val stationNowPlaying by lazy { StationNowPlaying(player, sourceRouter, scope) }
    private var historySessionMediaId: String? = null
    private var historySessionStartedAtMs: Long? = null
    private var playbackSnapshotJob: Job? = null
    private var periodicSnapshotJob: Job? = null
    private var playbackRestoreJob: Job? = null
    private var artistLogoPrefetchTarget: ContentRef? = null
    private var artistLogoPrefetchJob: Job? = null
    private var widgetLyricsJob: Job? = null
    private var widgetProgressJob: Job? = null
    private var widgetQueueCommandJob: Job? = null
    private var widgetLyricTrack: String? = null
    private val widgetLyricClock = MutableStateFlow(0L)
    private lateinit var playbackPersistence: PlaybackPersistence
    private var isRestoringPlayback = true
    private var deferredRestorePrepare = false
    val currentMediaMetadata = MutableStateFlow<MediaMetadata?>(null)
    /** The rendition the current track is really being served, once its source has resolved. */
    val currentStreamQuality = MutableStateFlow<StreamQuality?>(null)

    /** Whether the playing track's source can like it; without one the notification's like button is dead. */
    val notificationLikeSupported = MutableStateFlow(false)
    val currentPlaybackResolution = MutableStateFlow<com.ljyh.mei.source.api.PlaybackResolution?>(null)
    val localPlaybackInfo = MutableStateFlow<LocalPlaybackInfo?>(null)
    val isPlayingLocalSource = MutableStateFlow(false)
    private var qualityMediaId: String? = null
    private var qualityGeneration = 0L
    private var isRefreshingPlaybackSource = false
    private val supportsDolby by lazy {
        runCatching {
            MediaCodecUtil.getDecoderInfos(MimeTypes.AUDIO_E_AC3_JOC, false, false).isNotEmpty() ||
                MediaCodecUtil.getDecoderInfos(MimeTypes.AUDIO_E_AC3, false, false).isNotEmpty()
        }.getOrDefault(false)
    }

    @Inject
    lateinit var mediaUriProvider: MediaUriProvider

    /** Serves Apple Music tracks from the engine's stream cache, one decrypted segment at a time. */
    @Inject
    lateinit var appleStreaming: com.ljyh.mei.source.apple.engine.AppleStreaming

    /** Apple Music's own beat and tempo analysis, used instead of the local model when it has one. */
    @Inject
    lateinit var appleAudioAnalysis: com.ljyh.mei.source.apple.web.AppleMusicAudioAnalysisSource

    /** Looks up the moving clips of the playing track's album cover. */
    @Inject
    lateinit var motionArtworkResolver: com.ljyh.mei.source.apple.web.AppleMotionArtworkResolver

    /** The moving clips of the playing track's cover, once they have been looked up. */
    val currentMotionArtwork = MutableStateFlow<com.ljyh.mei.source.api.SourceMotionArtwork?>(null)
    private var motionArtworkSongId: String? = null

    private val playbackFailures = PlaybackFailureTracker()
    private var failureProgressJob: Job? = null
    private var sourceRecoveryJob: Job? = null
    private var sourceRecoveryMediaId: String? = null

    /** The item whose finished preparation already rebuilt the source; one rebuild per item is enough. */
    private var preparedRefreshMediaId: String? = null
    private var sourceRecoveryEntryId: String? = null
    private var sourceRecoveryAttempts = 0
    private var rangeRecoveryAttempts = 0
    private var stallRecoveryAttempts = 0
    private var temporaryRecoveryAttempts = 0
    private val stationRecovery = StationRecoveryTracker()

    private val binder = MusicBinder()

    lateinit var queueManager: PlaybackQueueManager
    var queueTitle: String? = null
    private var openedAudioEffectSessionId = C.AUDIO_SESSION_ID_UNSET

    @Inject
    lateinit var historyRepository: HistoryRepository

    @Inject
    lateinit var songRepository: SongRepository
    @Inject
    lateinit var widgetPlaylistRepository: LocalPlaylistRepository
    @Inject
    lateinit var widgetPlaylistTracks: PlaylistSongCrossRefRepository
    @Inject
    lateinit var automaticCacheController: AutomaticCacheController
    @Inject
    lateinit var sourceRouter: SourceRouter

    @Inject
    lateinit var artistLogoResolver: AppleArtistLogoResolver

    @androidx.annotation.OptIn(androidx.media3.common.util.ExperimentalApi::class)
    override fun onCreate() {
        super.onCreate()
        mediaUriProvider.clearQualityState()
        mediaUriProvider.onSourceResolved = { mediaId, source ->
            scope.launch {
                if (::player.isInitialized && player.currentMediaItem?.mediaId == mediaId &&
                    mediaUriProvider.resolvedMediaSource(mediaId) == source
                ) {
                    publishResolvedQuality(source)
                }
            }
        }
        equalizerConfigurationState = EqualizerConfigurationState(this, scope)
        karaokeSettingsState = KaraokeSettingsState(this, scope)
        // 开关跳变（强度越过 1.0）由实时快照直接通知：界面拖动时逐帧生效，不再等 DataStore。
        // 强度变化处理器每块都会读，开关还需要一次 flush 才听得到（见 onKaraokeSwitch）。
        KaraokeRuntimeState.onEnabledTransition = { enabled -> onKaraokeSwitch(enabled) }
        usbAudioOutput = UsbAudioOutput(this) {
            scope.launch {
                if (::player.isInitialized && audioOutputMode == AudioOutputMode.UsbBitPerfect) {
                    applyAudioOutputMode(audioOutputMode, force = true)
                }
            }
        }
        usbAudioOutput.setEnabled(audioOutputMode == AudioOutputMode.UsbBitPerfect)
        flymeNotificationProvider = FlymeLyricsNotificationProvider(
            PlaybackNotificationProvider(this, NOTIFICATION_ID, CHANNEL_ID),
            ::triggerNotificationUpdate,
        )
        setMediaNotificationProvider(flymeNotificationProvider)

        val playbackAudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()
        // Media3 1.11 dynamic scheduling batches position updates. Both decks need
        // continuous timestamps for karaoke highlighting and beat synchronization.
        val firstDeck = ExoPlayer.Builder(this)
            .experimentalSetDynamicSchedulingEnabled(false)
            .setStuckBufferingDetectionTimeoutMs(STUCK_BUFFERING_TIMEOUT_MS)
            // Keep next-period loading on the deck that will consume those bytes.
            .setMediaSourceFactory(
                StationMediaSourceFactory(DefaultMediaSourceFactory(createDataSourceFactory(0))
                    .setLoadErrorHandlingPolicy(MusicLoadErrorHandlingPolicy())),
            )
            //渲染器工厂
            .setRenderersFactory(createRenderersFactory(deckSlot = 0))
            //处理音频焦点变化和音频播放行为
            .setHandleAudioBecomingNoisy(true)
            //设置音频的唤醒模式，保证设备在网络连接上不进入休眠状态。
            //它并不会阻止屏幕变暗或关闭；它主要是为了防止CPU进入睡眠状态以及确保网络连接的活跃，从而避免播放中断。
            .setWakeMode(C.WAKE_MODE_NETWORK)
            //音频属性
            .setAudioAttributes(playbackAudioAttributes, true)
            //快进快退时间
            .setSeekBackIncrementMs(5000)
            .setSeekForwardIncrementMs(5000)
            .build()
        val secondDeck = ExoPlayer.Builder(this)
            .experimentalSetDynamicSchedulingEnabled(false)
            .setStuckBufferingDetectionTimeoutMs(STUCK_BUFFERING_TIMEOUT_MS)
            .setMediaSourceFactory(
                StationMediaSourceFactory(DefaultMediaSourceFactory(createDataSourceFactory(1))
                    .setLoadErrorHandlingPolicy(MusicLoadErrorHandlingPolicy())),
            )
            .setRenderersFactory(createRenderersFactory(deckSlot = 1))
            .setHandleAudioBecomingNoisy(false)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .setAudioAttributes(playbackAudioAttributes, false)
            .setSeekBackIncrementMs(5000)
            .setSeekForwardIncrementMs(5000)
            .build()
        player = StableDeckPlayer(firstDeck, secondDeck, playbackAudioAttributes)
        outputDevices = PlaybackOutputDevices(this, player, scope) { audioOutputMode }
        listOf(firstDeck, secondDeck).forEachIndexed { index, deck ->
            deck.addAnalyticsListener(object : AnalyticsListener {
                override fun onAudioDecoderInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    decoderName: String,
                    initializedTimestampMs: Long,
                    initializationDurationMs: Long,
                ) {
                    Timber.tag("PlaybackAudio").i("deck=%s decoder=%s initMs=%s", index, decoderName, initializationDurationMs)
                }

                override fun onAudioInputFormatChanged(
                    eventTime: AnalyticsListener.EventTime,
                    format: Format,
                    decoderReuseEvaluation: DecoderReuseEvaluation?,
                ) {
                    Timber.tag("PlaybackAudio").i(
                        "deck=%s mime=%s sampleRate=%s channels=%s pcm=%s",
                        index, format.sampleMimeType, format.sampleRate, format.channelCount, format.pcmEncoding,
                    )
                }

                override fun onAudioTrackInitialized(
                    eventTime: AnalyticsListener.EventTime,
                    audioTrackConfig: AudioSink.AudioTrackConfig,
                ) {
                    Timber.tag("PlaybackAudio").i(
                        "deck=%s outputRate=%s encoding=%s channels=%s buffer=%s offload=%s",
                        index, audioTrackConfig.sampleRate, audioTrackConfig.encoding,
                        audioTrackConfig.channelConfig, audioTrackConfig.bufferSize, audioTrackConfig.offload,
                    )
                }
            })
        }
        player.addListener(this)
        sleepTimerNotification = SleepTimerNotification(this)
        sleepTimer = SleepTimer(scope, player, onStateChanged = sleepTimerNotification::update)
        player.addListener(sleepTimer)
        player.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (isRefreshingPlaybackSource) return
                if (::playbackPersistence.isInitialized) {
                    playbackPersistence.invalidateQueue()
                    schedulePlaybackSnapshot()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (isRefreshingPlaybackSource) return
                automaticCachePlayback.reset()
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                schedulePlaybackSnapshot()
                scope.launch {
                    context.dataStore.edit { preferences ->
                        preferences[IsShuffleModeKey] = shuffleModeEnabled
                    }
                }
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                schedulePlaybackSnapshot()
                scope.launch {
                    context.dataStore.edit { preferences ->
                        preferences[RepeatModeKey] = repeatMode
                    }
                }
            }
        })

        queueManager = PlaybackQueueManager(player, scope, sourceRouter = sourceRouter)
        playbackPersistence = PlaybackPersistence(this)
        autoMixController = AutoMixController(
            context = this,
            player = player,
            scope = scope,
            appleAudioAnalysis = appleAudioAnalysis,
            localLoudness = LocalLoudnessAnalyzer(
                this,
                { mediaId -> mediaUriProvider.resolveLocalSource(mediaId) },
            ),
            autoMixFilters = autoMixFilterStates,
            autoMixEffects = autoMixEffectStates,
            autoMixSmart = autoMixSmartStates,
            variantSourceProvider = variantBridgeSourceProvider,
        )
        // 唱歌开着的时候自动混音必须停（关掉唱歌会自动恢复，不改用户的设置）。
        autoMixController.setKaraokeActive(KaraokeRuntimeState.snapshot().enabled)
        audioPlayer = AudioPlayer(player) {
            autoMixController.isTransitioning || audioOutputMode == AudioOutputMode.UsbBitPerfect
        }
        val singletonImageLoader = SingletonImageLoader.get(this)
        mediaSession = MediaLibrarySession.Builder(this, ExternalMediaPlayer(player), LibrarySessionCallback())
            .setSessionExtras(Bundle().apply {
                putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_PREV, true)
                putBoolean(MediaConstants.EXTRAS_KEY_SLOT_RESERVATION_SEEK_TO_NEXT, true)
            })
            .setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    Intent(this, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE
                )
            )
            .setBitmapLoader(CoilBitmapLoader(this, singletonImageLoader))
            .build()
        player.isExternalMediaRequest = {
            mediaSession.controllerForCurrentRequest?.let {
                it.packageName != packageName || it.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION
            } == true
        }


        scope.launch {
            context.dataStore.data.map { it[AudioOutputModeKey].toEnum(AudioOutputMode.AudioTrack) }
                .distinctUntilChanged()
                .collect { applyAudioOutputMode(it) }
        }
        scope.launch {
            context.dataStore.data.map { it[PreviousPlaybackKey] ?: true }.distinctUntilChanged()
                .collect { player.restartOnPreviousAfterThreeSeconds = it }
        }
        scope.launch {
            context.dataStore.data.map { it[AllowConcurrentPlaybackKey] ?: false }
                .distinctUntilChanged()
                .collect { allowConcurrentPlayback ->
                    player.setHandleAudioFocus(!allowConcurrentPlayback)
                }
        }
        scope.launch {
            context.dataStore.data
                .map { it[NoAudioSourceKey] ?: true }
                .distinctUntilChanged()
                .collect { skipUnavailableTracks = it }
        }
        scope.launch {
            context.dataStore.data.map { preferences ->
                NotificationAction.fromPreference(preferences[NotificationLeftActionKey], NotificationAction.PlayMode) to
                    NotificationAction.fromPreference(preferences[NotificationRightActionKey], NotificationAction.None)
            }.distinctUntilChanged().collect { (left, right) ->
                notificationLeftAction = left
                notificationRightAction = right
                refreshNotificationLike(force = true)
                updateNotificationButtons()
            }
        }
        scope.launch {
            sourceRouter.contentRevision.collect { refreshNotificationLike(force = true) }
        }
        systemLyricsBridge = SystemLyricsBridge(this, player, lyricManager, mediaSession)
        flymeLyricsPublisher = FlymeStatusBarLyricsPublisher(this, player, lyricManager, flymeNotificationProvider)
        scope.launch {
            var previousSourceId: String? = null
            var previousOwner: MusicProvider? = null
            var previousRevision: String? = null
            combine(sourceRouter.registry.revision,
                currentMediaMetadata.map { it?.trackRef?.providerId }.distinctUntilChanged()) { _, id ->
                id to id?.let(sourceRouter.registry::provider)
            }.distinctUntilChanged { before, after -> before.first == after.first && before.second === after.second }
                .collectLatest { (id, provider) ->
                val revision = (provider as? AccountRevisionCapability)?.accountRevision ?: flowOf(null)
                revision.collect { account ->
                    val ownerBecameAvailable = previousOwner == null && provider != null && id != null
                    val revisionChanged = previousOwner === provider && previousRevision != account
                    if (revisionChanged && notificationLikeOwner === provider) {
                        notificationLikeMutation?.cancel()
                        notificationLiked = null
                        notificationSignedIn = false
                    }
                    val invalidate = shouldInvalidatePlaybackOwner(previousOwner, previousRevision, provider, account,
                        sameSource = previousSourceId == id)
                    previousSourceId = id
                    previousOwner = provider
                    previousRevision = account
                    if (!invalidate) {
                        if (ownerBecameAvailable || revisionChanged) {
                            refreshNotificationLike(force = true)
                        }
                        return@collect
                    }
                    val mediaId = player.currentMediaItem?.mediaId
                    if (player.currentMetadata?.stationStream != null) {
                        player.pause()
                        player.clearMediaItems()
                    }
                    val hasOpenedSource = player.playbackState == Player.STATE_READY
                    val playingQuality = currentStreamQuality.value
                    val playingLocal = isPlayingLocalSource.value
                    val localInfo = localPlaybackInfo.value
                    mediaUriProvider.clearQualityState()
                    resetCurrentQualityState(mediaId)
                    // Prepared bytes keep playing while new requests use the replacement owner.
                    if (hasOpenedSource && player.currentMediaItem?.mediaId == mediaId) {
                        currentStreamQuality.value = playingQuality
                        isPlayingLocalSource.value = playingLocal
                        localPlaybackInfo.value = localInfo
                    }
                    refreshNotificationLike(force = true)
                }
            }
        }
        restorePlayerState()
        MusicWidgets.onRefresh = {
            if (!isRestoringPlayback) refreshWidgets()
        }
        periodicSnapshotJob = scope.launch {
            while (true) {
                delay(PLAYBACK_SNAPSHOT_INTERVAL_MS)
                persistPlaybackSnapshot()
            }
        }
        val sessionToken = SessionToken(this, ComponentName(this, MusicService::class.java))
        val controllerFuture = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture.addListener({ controllerFuture.get() }, MoreExecutors.directExecutor())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Any app can send these exported actions, so each one requires the widget command token.
        when (intent?.action) {
            ACTION_CANCEL_SLEEP_TIMER -> if (MusicWidgets.isWidgetCommand(this, intent)) sleepTimer.clear()
            ACTION_TOGGLE_PLAYBACK -> if (MusicWidgets.isWidgetCommand(this, intent)) {
                if (player.isPlaying) player.pause() else player.play()
            }
            ACTION_PREVIOUS -> if (MusicWidgets.isWidgetCommand(this, intent)) {
                if (player.hasPreviousMediaItem()) player.seekToPreviousMediaItem() else player.seekTo(0L)
            }
            ACTION_NEXT -> if (MusicWidgets.isWidgetCommand(this, intent) && player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
            }
        }
        return super.onStartCommand(intent, flags, startId)
    }

    internal suspend fun awaitPlaybackRestore() {
        playbackRestoreJob?.join()
    }

    internal fun runWidgetCommand(intent: Intent): Job {
        val replacesQueue = when (intent.action) {
            MusicWidgets.ACTION_PLAY_RECENT, MusicWidgets.ACTION_PLAY_COLLECTION -> true
            else -> false
        }
        if (replacesQueue) widgetQueueCommandJob?.cancel()
        return scope.launch {
            awaitPlaybackRestore()
            try {
                handleWidgetCommand(intent)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.w(error, "Unable to perform music widget action")
            }
        }.also { if (replacesQueue) widgetQueueCommandJob = it }
    }

    private suspend fun handleWidgetCommand(intent: Intent) {
        val mediaId = intent.getStringExtra(MusicWidgets.EXTRA_MEDIA_ID)
        when (intent.action) {
            MusicWidgets.ACTION_PLAY_PAUSE -> if (player.currentMediaItem != null) {
                if (player.playbackState == Player.STATE_ENDED) {
                    player.seekToDefaultPosition()
                    player.play()
                } else {
                    player.togglePlayPause()
                }
            }
            MusicWidgets.ACTION_PREVIOUS -> if (player.currentMediaItem != null) {
                player.seekToPrevious()
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
            MusicWidgets.ACTION_NEXT -> if (player.hasNextMediaItem()) {
                player.seekToNextMediaItem()
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.play()
            }
            MusicWidgets.ACTION_LIKE -> if (mediaId == null || player.currentMediaItem?.mediaId == mediaId) {
                toggleCurrentFavorite()
                notificationLikeMutation?.join()
            }
            MusicWidgets.ACTION_PLAY_MODE -> switchPlayMode()
            MusicWidgets.ACTION_PLAY_RECENT -> {
                val song = mediaId?.let { songRepository.getSong(it).firstOrNull() } ?: return
                val item = song.toMediaMetadata().toMediaItem()
                playWidgetQueue(ListQueue(
                    id = "widget-recent",
                    title = song.title,
                    items = listOf(item.mediaId to item),
                ))
            }
            MusicWidgets.ACTION_PLAY_COLLECTION -> if (mediaId != null) playWidgetCollection(mediaId)
        }
    }

    private suspend fun playWidgetCollection(playlistId: String) {
        val playlist = widgetPlaylistRepository.getPlaylist(playlistId) ?: return
        if (playlist.type !in setOf(PlaylistType.USER, PlaylistType.FOLDER)) return
        val ids = widgetPlaylistTracks.getSongIdsByPlaylist(playlistId).firstOrNull().orEmpty()
        val items = ids.mapNotNull { id ->
            TrackRefCodec.decode(id)?.let { TrackRefCodec.mediaId(it) to null }
        }
        if (items.isEmpty()) return
        playWidgetQueue(ListQueue(id = "widget-playlist:$playlistId", title = playlist.title, items = items))
    }

    private suspend fun playWidgetQueue(queue: Queue) {
        queueManager.playQueue(queue, onQueueReady = { queueTitle = queue.title }).awaitWidgetQueue()
    }

    private suspend fun Job.awaitWidgetQueue() {
        try {
            join()
        } catch (cancelled: CancellationException) {
            cancel()
            throw cancelled
        }
    }

    private fun refreshWidgets() {
        publishWidgetPlayback()
        syncWidgetProgress()
        syncWidgetLyrics()
        if (MusicWidgets.hasLikeWidgets(this)) refreshNotificationLike()
    }

    private fun publishWidgetPlayback() {
        if (!::queueManager.isInitialized) return
        MusicWidgets.publish(this, player)
    }

    private fun syncWidgetProgress() {
        MusicWidgets.publishProgress(player)
        if (!MusicWidgets.hasProgressWidgets() || !player.isPlaying) {
            widgetProgressJob?.cancel()
            widgetProgressJob = null
        } else if (widgetProgressJob?.isActive != true) {
            val power = getSystemService(PowerManager::class.java)
            widgetProgressJob = scope.launch {
                while (MusicWidgets.hasProgressWidgets() && player.isPlaying) {
                    if (power.isInteractive) MusicWidgets.publishProgress(player)
                    delay(if (power.isInteractive) 2_000L else 15_000L)
                }
            }
        }
    }

    private fun syncWidgetLyrics() {
        val item = player.currentMediaItem
        val track = item?.metadata
        val key = if (item != null && track != null && MusicWidgets.hasLyricsWidgets(this)) item.mediaId else null
        if (key != widgetLyricTrack) {
            widgetLyricsJob?.cancel()
            widgetLyricsJob = null
            widgetLyricTrack = key
            if (key != null && track != null) {
                lyricManager.loadLyrics(track)
                val lines = lyricManager.state.map { state ->
                    track.toSystemLyricSong(state.song).lyrics.orEmpty()
                }
                widgetLyricsJob = scope.launch {
                    combine(lines, widgetLyricClock) { currentLines, _ -> currentLines }.collectLatest { currentLines ->
                        while (player.currentMediaItem?.mediaId == key) {
                            val position = player.currentPosition.coerceAtLeast(0L)
                            val line = currentLines.indexOfLast { it.begin <= position }
                            MusicWidgets.publishLyrics(
                                this@MusicService, key,
                                WidgetLyrics(
                                    currentLines.getOrNull(line - 1)?.text?.take(300),
                                    currentLines.getOrNull(line)?.text?.take(300),
                                    currentLines.getOrNull(line + 1)?.text?.take(300),
                                ),
                            )
                            if (!player.isPlaying) break
                            val next = currentLines.getOrNull(line + 1) ?: break
                            val waitMs = ((next.begin - position) / player.playbackParameters.speed.toDouble()).toLong()
                            delay(waitMs.coerceAtLeast(20L))
                        }
                    }
                }
            }
        }
        if (key != null) widgetLyricClock.value++
    }

    private fun restorePlayerState() {
        playbackRestoreJob = scope.launch {
            try {
                val (preferences, restoredState) = withContext(Dispatchers.IO) {
                    val preferences = context.dataStore.data.firstOrNull() ?: return@withContext null
                    val restored = playbackPersistence.load()?.withRestorePreferences(preferences)?.let { snapshot ->
                        val items = playbackPersistence.restoreItems(snapshot)
                        val current = items.getOrNull(snapshot.currentIndex.coerceIn(0, items.lastIndex.coerceAtLeast(0)))
                        val online = getSystemService(ConnectivityManager::class.java)?.let { it.activeNetwork != null } ?: true
                        val prepare = current != null && (online || mediaUriProvider.hasLocalSource(current.mediaId) ||
                            fullyCachedPlaybackKey(CacheManager.getSimpleCache(context), current.mediaId,
                                normalizePlaybackQuality(preferences[AudioQualityKey] ?: AudioQuality.HIGH.text)) != null)
                        Triple(snapshot, items, prepare)
                    }
                    preferences to restored
                } ?: return@launch
                // The service is already usable while disk data loads. A new queue wins.
                if (player.mediaItemCount > 0 || queueTitle != null) return@launch
                applyAudioOutputMode(preferences[AudioOutputModeKey].toEnum(AudioOutputMode.AudioTrack))
                player.setHandleAudioFocus(!(preferences[AllowConcurrentPlaybackKey] ?: false))
                val snapshot = restoredState?.first
                if (snapshot != null && snapshot.items.isNotEmpty()) {
                    val restoredItems = restoredState.second
                    val restoredIndex = snapshot.currentIndex.coerceIn(restoredItems.indices)
                    queueTitle = snapshot.queueTitle
                    player.shuffleModeEnabled = false
                    player.setMediaItems(
                        restoredItems,
                        restoredIndex,
                        snapshot.positionMs.coerceAtLeast(0L),
                    )
                    player.repeatMode = snapshot.repeatMode.coerceIn(
                        Player.REPEAT_MODE_OFF,
                        Player.REPEAT_MODE_ALL,
                    )
                    snapshot.shuffleOrder?.takeIf { it.isPlaybackPermutation(restoredItems.size) }
                        ?.let { player.setPlaybackOrder(it) }
                    player.shuffleModeEnabled = snapshot.shuffleModeEnabled
                    queueManager.restorePlaylistSource(snapshot.playlistSource)
                    if (restoredState.third) {
                        player.playWhenReady = snapshot.playWhenReady
                        player.prepare()
                    } else {
                        deferredRestorePrepare = true
                    }
                    Timber.tag("MusicService").d(
                        "Restored playback snapshot -> items: ${restoredItems.size}, " +
                            "index: $restoredIndex, position: ${snapshot.positionMs}, " +
                            "source: ${snapshot.sourceType}",
                    )
                } else {
                    val savedShuffleMode = preferences[IsShuffleModeKey] ?: true
                    val savedRepeatMode = preferences[RepeatModeKey] ?: Player.REPEAT_MODE_ALL
                    player.shuffleModeEnabled = savedShuffleMode
                    player.repeatMode = savedRepeatMode
                    Timber.tag("MusicService").d(
                        "Restored legacy state -> shuffle: $savedShuffleMode, repeat: $savedRepeatMode",
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag("MusicService").e(error, "Unable to restore playback snapshot")
            } finally {
                isRestoringPlayback = false
                // Save a queue selected during loading, but never replace disk data
                // with an empty queue after a failed or cancelled startup read.
                if (currentCoroutineContext().isActive) {
                    if (player.mediaItemCount > 0) schedulePlaybackSnapshot()
                    refreshWidgets()
                }
            }
        }
    }

    internal fun schedulePlaybackSnapshot() {
        if (isRestoringPlayback || !::playbackPersistence.isInitialized) return
        playbackSnapshotJob?.cancel()
        playbackSnapshotJob = scope.launch {
            delay(PLAYBACK_SNAPSHOT_DEBOUNCE_MS)
            persistPlaybackSnapshot()
        }
    }

    private suspend fun persistPlaybackSnapshot() {
        if (isRestoringPlayback || !::playbackPersistence.isInitialized) return
        val snapshot = playbackPersistence.capture(
            player = player,
            queueTitle = queueTitle,
            playlistSource = queueManager.playlistSource,
        )
        withContext(NonCancellable) {
            runCatching { playbackPersistence.save(snapshot) }
                .onFailure { Timber.tag("MusicService").w(it, "Unable to save playback snapshot") }
        }
    }

    private fun persistPlaybackSnapshotBlocking() {
        if (isRestoringPlayback || !::playbackPersistence.isInitialized) return
        val snapshot = playbackPersistence.capture(player, queueTitle, queueManager.playlistSource)
        runCatching {
            runBlocking(Dispatchers.IO) { playbackPersistence.save(snapshot) }
        }.onFailure { Timber.tag("MusicService").w(it, "Unable to save final playback snapshot") }
    }

    /** Clears sources tied to the previous quality while keeping the player playlist intact. */
    fun resetPlaybackSourcesForQualityChange() {
        if (::autoMixController.isInitialized) {
            autoMixController.resetForQualityChange()
        }
        // The window prefetch is keyed by the quality it resolves for, so a new choice has to be declared.
        if (::player.isInitialized) prepareAppleStreamWindow()
    }

    /** Recreates prepared sources while preserving the current entry, position, and queue order. */
    internal fun refreshPlaybackSource(
        index: Int,
        positionMs: Long,
        resumePlayback: Boolean,
        refreshQueuedSources: Boolean = false,
    ) {
        resetPlaybackSourcesForQualityChange()
        isRefreshingPlaybackSource = true
        try {
            player.refreshMediaItemSource(index, refreshQueuedSources)
            player.seekTo(index, positionMs)
            player.prepare()
            player.playWhenReady = resumePlayback
        } finally {
            isRefreshingPlaybackSource = false
        }
    }

    fun resetRejectedPlaybackSources() {
        sourceRecoveryJob?.cancel()
        sourceRecoveryJob = null
        sourceRecoveryAttempts = 0
        rangeRecoveryAttempts = 0
        stallRecoveryAttempts = 0
        temporaryRecoveryAttempts = 0
        mediaUriProvider.resetRejectedSources()
        resetCurrentQualityState(player.currentMediaItem?.mediaId)
    }

    private fun publishResolvedQuality(source: ResolvedMediaSource) {
        val mediaId = player.currentMediaItem?.mediaId ?: return
        if (source.cacheKey?.let { mediaUriProvider.isRejectedCachedSource(mediaId, it) } == true) return
        val isLocal = source.localPlaybackInfo != null
        currentPlaybackResolution.value = source.resolution
        isPlayingLocalSource.value = isLocal
        if (isLocal) localPlaybackInfo.value = source.localPlaybackInfo ?: LocalPlaybackInfo()
        // What the source reported it served, never what was asked for.
        currentStreamQuality.value = source.actualQuality.takeIf { !isLocal }?.let(StreamQuality::parse)
    }

    private fun resetCurrentQualityState(mediaId: String?) {
        qualityGeneration++
        qualityMediaId = mediaId
        currentStreamQuality.value = null
        currentPlaybackResolution.value = null
        localPlaybackInfo.value = null
        isPlayingLocalSource.value = false
        if (mediaId != null) {
            mediaUriProvider.resolvedMediaSource(mediaId)?.let(::publishResolvedQuality)
        }
    }

    /**
     * What playback asks sources for right now: the chosen rung, plus spatial audio when it is on. A
     * device that cannot decode the Dolby Atmos mix itself gets Apple's binaural render of it instead.
     */
    private suspend fun chosenQualityRequest(): String {
        val preferences = context.dataStore.data.first()
        val quality = AudioQuality.fromStored(preferences[AudioQualityKey]) ?: AudioQuality.HIGH
        val mode = when {
            preferences[SpatialAudioKey] != true -> SpatialMode.Off
            supportsDolby -> SpatialMode.Atmos
            else -> SpatialMode.Binaural
        }
        return playbackQualityRequest(quality, mode)
    }

    /** The request for one track: what was chosen, or what it was stepped down to after a decode failure. */
    private suspend fun qualityRequestFor(mediaId: String): String =
        mediaUriProvider.requestedQuality(mediaId, chosenQualityRequest())


    private fun openAudioEffectSession() {
        val currentSessionId = player.audioSessionId
        if (currentSessionId == C.AUDIO_SESSION_ID_UNSET ||
            openedAudioEffectSessionId == currentSessionId
        ) {
            return
        }
        closeAudioEffectSession()
        sendBroadcast(
            Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, currentSessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            }
        )
        openedAudioEffectSessionId = currentSessionId
        val bridgeDiag = if (::autoMixController.isInitialized) autoMixController.isVariantBridgeActive else false
        Timber.tag("AutoMixBridge").d("AudioEffect OPEN session=" + currentSessionId + " bridgeTransitioning=" + bridgeDiag)
    }

    private fun closeAudioEffectSession() {
        val sessionId = openedAudioEffectSessionId
        if (sessionId == C.AUDIO_SESSION_ID_UNSET) return
        val bridgeDiagClose = if (::autoMixController.isInitialized) autoMixController.isVariantBridgeActive else false
        Timber.tag("AutoMixBridge").d("AudioEffect CLOSE session=" + sessionId + " bridgeTransitioning=" + bridgeDiagClose)
        openedAudioEffectSessionId = C.AUDIO_SESSION_ID_UNSET
        sendBroadcast(
            Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            }
        )
    }

    private fun updateAudioEffectSession() {
        if (audioOutputMode != AudioOutputMode.AudioTrack) {
            closeAudioEffectSession()
            return
        }
        val isBufferingOrReady =
            player.playbackState == Player.STATE_BUFFERING || player.playbackState == Player.STATE_READY
        if (isBufferingOrReady && player.playWhenReady) {
            openAudioEffectSession()
        } else {
            closeAudioEffectSession()
        }
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (playWhenReady && deferredRestorePrepare && player.mediaItemCount > 0) {
            deferredRestorePrepare = false
            if (player.playbackState == Player.STATE_IDLE) player.prepare()
        }
        if (playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST) {
            playbackFailures.reset()
            if (!isRefreshingPlaybackSource) {
                temporaryRecoveryAttempts = 0
                stallRecoveryAttempts = 0
            }
        }
        updateAudioEffectSession()
        if (!::audioPlayer.isInitialized) return
        if (audioOutputMode == AudioOutputMode.UsbBitPerfect) return
        if (
            ::autoMixController.isInitialized &&
            autoMixController.isTransitioning
        ) {
            return
        }
        if (playWhenReady) {
            audioPlayer.startSmooth()
        } else {
            audioPlayer.pauseSmooth()
        }
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState != Player.STATE_IDLE) deferredRestorePrepare = false
        if (playbackState == Player.STATE_IDLE || playbackState == Player.STATE_ENDED) {
            historySessionStartedAtMs = null
        }
    }

    override fun onEvents(player: Player, events: Player.Events) {
        if (events.containsAny(
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_TIMELINE_CHANGED,
            )
        ) {
        }
        if (events.contains(Player.EVENT_POSITION_DISCONTINUITY)) playbackFailures.resetProgress()
        if (events.containsAny(Player.EVENT_IS_PLAYING_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
            monitorFailureRecovery()
        }
        if (!isRestoringPlayback && events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_MEDIA_METADATA_CHANGED,
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
            )
        ) {
            publishWidgetPlayback()
        }
        if (!isRestoringPlayback && events.containsAny(
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
            )
        ) syncWidgetProgress()
        if (!isRestoringPlayback && events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_MEDIA_METADATA_CHANGED,
                Player.EVENT_TIMELINE_CHANGED,
                Player.EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAYBACK_PARAMETERS_CHANGED,
            )
        ) {
            syncWidgetLyrics()
        }
        if (events.containsAny(Player.EVENT_REPEAT_MODE_CHANGED, Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
                Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED)) {
            updateNotificationButtons()
        }
        if (events.containsAny(Player.EVENT_MEDIA_ITEM_TRANSITION, Player.EVENT_MEDIA_METADATA_CHANGED)) {
            refreshNotificationLike()
        }
        // Playback state changes only maintain the audio-effect session. They are not
        // playback intent and must not restart the 500ms volume animations.
        if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
            events.contains(Player.EVENT_AUDIO_SESSION_ID)
        ) {
            updateAudioEffectSession()
        }
        if (events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_MEDIA_METADATA_CHANGED,
                Player.EVENT_IS_PLAYING_CHANGED,
            )
        ) {
            updateArtistLogoPrefetch()
        }
        if (events.containsAny(
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_IS_PLAYING_CHANGED,
                Player.EVENT_PLAYBACK_STATE_CHANGED,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
            )
        ) {
            val mediaItem = player.currentMediaItem
            automaticCachePlayback.update(player.isPlaying && mediaItem != null && mediaItem.metadata?.stationStream == null) {
                try {
                    automaticCacheController.recordPlayback(checkNotNull(mediaItem))
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    Timber.tag("MusicService").e(error, "record automatic cache playback error")
                }
            }
            if (player.isPlaying && mediaItem != null && mediaItem.metadata?.stationStream == null) {
                if (historySessionMediaId != mediaItem.mediaId) {
                    historySessionMediaId = mediaItem.mediaId
                    historySessionStartedAtMs = null
                }
                if (historySessionStartedAtMs == null) {
                    val startedAt = System.currentTimeMillis()
                    historySessionStartedAtMs = startedAt
                    recordPlaybackStart(mediaItem, startedAt)
                }
            }
        }
        if (events.containsAny(EVENT_TIMELINE_CHANGED, EVENT_POSITION_DISCONTINUITY)) {
            currentMediaMetadata.value = player.currentMetadata
            resolveMotionArtwork(player.currentMetadata)
        }
        if (events.containsAny(
                EVENT_TIMELINE_CHANGED,
                EVENT_POSITION_DISCONTINUITY,
                Player.EVENT_MEDIA_ITEM_TRANSITION,
                Player.EVENT_PLAY_WHEN_READY_CHANGED,
                Player.EVENT_REPEAT_MODE_CHANGED,
                Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED,
            )
        ) {
            schedulePlaybackSnapshot()
        }
    }

    private fun updateArtistLogoPrefetch() {
        val target = player.currentMetadata?.takeIf { player.isPlaying }?.artistLogoTarget()
        if (target == artistLogoPrefetchTarget) return
        artistLogoPrefetchTarget = target
        artistLogoPrefetchJob?.cancel()
        artistLogoPrefetchJob = if (target == null) null else scope.launch {
            delay(2_500)
            withTimeoutOrNull(10_000L) {
                sourceRouter.registry.awaitInitialized()
                val playing = player.currentMetadata?.takeIf {
                    player.isPlaying && it.artistLogoTarget() == target
                } ?: return@withTimeoutOrNull
                val owner = sourceRouter.registry.provider(playing.trackRef.providerId) ?: return@withTimeoutOrNull
                if (owner !is ArtistCapability || SourceCapability.ARTIST !in owner.capabilities) return@withTimeoutOrNull
                try {
                    val track = if (target is ArtistRef) playing.toSourceTrack() else {
                        sourceRouter.getTrack(playing.trackRef) ?: return@withTimeoutOrNull
                    }
                    val artist = target as? ArtistRef ?: track.artists.firstNotNullOfOrNull {
                        it.ref?.takeIf { ref -> ref.providerId == track.ref.providerId }
                    } ?: return@withTimeoutOrNull
                    artistLogoResolver.prefetch(
                        ref = artist,
                        artist = { sourceRouter.artist(artist) },
                        tracks = { sourceRouter.artistTracks(artist).items + track },
                        nameHint = track.artists.firstOrNull { it.ref == artist }?.name,
                    )
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    // Artist artwork is optional and must not interrupt playback.
                }
            }
        }
    }

    private fun MediaMetadata.artistLogoTarget(): ContentRef? {
        if (isLocal || isPodcast || stationStream != null || trackRef.providerId == ProviderIds.LOCAL) return null
        return artists.firstNotNullOfOrNull {
            it.ref?.takeIf { ref -> ref.providerId == trackRef.providerId }
        } ?: trackRef
    }

    private fun monitorFailureRecovery() {
        failureProgressJob?.cancel()
        failureProgressJob = null
        playbackFailures.resetProgress()
        if (!player.isPlaying || playbackFailures.consecutiveFailures == 0) return
        failureProgressJob = scope.launch {
            while (player.isPlaying && playbackFailures.consecutiveFailures > 0) {
                val item = player.currentMediaItem
                playbackFailures.recordProgress(
                    entryId = item?.queueEntryId ?: item?.mediaId,
                    positionMs = player.currentPosition,
                    realtimeMs = SystemClock.elapsedRealtime(),
                    isPlaying = player.isPlaying,
                )
                delay(FAILURE_PROGRESS_SAMPLE_MS)
            }
        }
    }


    private suspend fun recordHistory(mediaItem: MediaItem, playedAt: Long) {
        val trackMetadata = mediaItem.metadata
        if (trackMetadata?.isPodcast == true) return
        val metadata = mediaItem.mediaMetadata
        val artistList = metadata.extras?.getStringArrayList("artist_list")
            ?.filter { it.isNotBlank() }
            ?.takeIf { it.isNotEmpty() }
            ?: metadata.artist?.toString()
                ?.split(Regex("""\s*[/,&、]\s*"""))
                ?.map(String::trim)
                ?.filter(String::isNotBlank)
                ?.takeIf(List<String>::isNotEmpty)
            ?: listOf("未知歌手")
        val storageId = localHistoryStorageId(mediaItem.mediaId, trackMetadata?.isLocal == true)
        val storedSong = songRepository.getSong(storageId).firstOrNull()
        val title = metadata.title?.toString().orEmpty().ifBlank {
            storedSong?.title ?: "未知标题"
        }
        val album = metadata.albumTitle?.toString().orEmpty().ifBlank {
            storedSong?.album ?: "未知专辑"
        }
        val cover = metadata.artworkUri?.toString().orEmpty().ifBlank {
            storedSong?.cover.orEmpty()
        }
        val song = storedSong?.copy(
            title = title,
            artist = artistList,
            album = album,
            cover = cover,
            duration = metadata.durationMs?.takeIf { it > 0 } ?: storedSong.duration,
            updatedAt = System.currentTimeMillis(),
        ) ?: Song(
            id = storageId,
            title = title,
            artist = artistList,
            album = album,
            cover = cover,
            duration = metadata.durationMs ?: 0,
            sourceType = if (trackMetadata?.isLocal == true) com.ljyh.mei.data.model.room.SourceType.LOCAL
                else com.ljyh.mei.data.model.room.SourceType.STREAM,
        )
        historyRepository.addToHistory(song, playedAt)
    }

    /** Device-library media IDs use a negative number while Room retains its local_ identity. */
    private fun localHistoryStorageId(mediaId: String, isLocal: Boolean): String {
        val number = mediaId.toLongOrNull()
        return if (isLocal && number != null && number < 0 && number != Long.MIN_VALUE) {
            "local_${-number}"
        } else mediaId
    }

    private fun recordPlaybackStart(mediaItem: MediaItem, startedAtMs: Long) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            withContext(Dispatchers.IO + NonCancellable) {
                try { recordHistory(mediaItem, startedAtMs) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (error: Exception) { Timber.tag("MusicService").e(error, "add history record error") }
            }
        }
    }

    private fun notificationLikeTrack(): TrackRef? {
        val metadata = player.currentMetadata ?: return null
        if (metadata.isLocal || metadata.isPodcast || metadata.stationStream != null) return null
        val owner = sourceRouter.registry.provider(metadata.trackRef.providerId) ?: return null
        val likes = owner as? LikeCapability ?: return null
        return metadata.trackRef.takeIf { SourceCapability.LIKE in owner.capabilities && likes.canReadLikes && likes.canWriteLikes }
    }

    private fun refreshNotificationLike(force: Boolean = false) {
        notificationLikeJob?.cancel()
        val mediaId = player.currentMediaItem?.mediaId
        val ref = notificationLikeTrack()
        val owner = ref?.let { sourceRouter.registry.provider(it.providerId) }
        val previousOwner = notificationLikeOwner
        if (notificationLikeRef != ref || previousOwner !== owner) {
            notificationLikeMutation?.cancel()
            notificationLiked = null
        }
        notificationLikeRef = ref
        notificationLikeOwner = owner
        notificationLikeSupported.value = ref != null
        val generation = ++notificationLikeGeneration
        if (owner == null || previousOwner !== owner) {
            notificationSignedIn = false
        }
        val updateWidget = !isRestoringPlayback && mediaId != null && MusicWidgets.hasLikeWidgets(this)
        if (updateWidget) MusicWidgets.publishLiked(this, checkNotNull(mediaId), notificationLiked)
        updateNotificationButtons()
        if (ref == null || owner == null || (!force && notificationLeftAction != NotificationAction.Like &&
            notificationRightAction != NotificationAction.Like && !updateWidget)) return
        notificationLikeJob = scope.launch {
            try {
                val liked = sourceRouter.liked(ref)
                if (generation == notificationLikeGeneration && notificationLikeTrack() == ref &&
                    sourceRouter.registry.provider(ref.providerId) === owner) {
                    notificationLiked = liked
                    notificationSignedIn = true
                }
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: Exception) {
                if (generation == notificationLikeGeneration && notificationLikeTrack() == ref) {
                    notificationSignedIn = (error as? SourceException)?.code !in setOf(SourceErrorCode.AUTH_REQUIRED, SourceErrorCode.AUTH_EXPIRED)
                    if (!notificationSignedIn) notificationLiked = null
                }
            } finally {
                if (generation == notificationLikeGeneration) {
                    if (updateWidget && mediaId != null && player.currentMediaItem?.mediaId == mediaId) {
                        MusicWidgets.publishLiked(this@MusicService, mediaId, notificationLiked)
                    }
                    updateNotificationButtons()
                }
            }
        }
    }

    private fun toggleCurrentFavorite(): ListenableFuture<SessionResult> {
        val ref = notificationLikeTrack()
            ?: return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        if (notificationLikeMutation?.isActive == true) {
            return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
        }
        val owner = sourceRouter.registry.provider(ref.providerId)
        val future = SettableFuture.create<SessionResult>()
        notificationLikeMutation = scope.launch {
            try {
                val account = (owner as? AccountRevisionCapability)?.accountRevision?.firstOrNull()
                if (notificationLikeTrack() != ref || sourceRouter.registry.provider(ref.providerId) !== owner ||
                    (owner as? AccountRevisionCapability)?.accountRevision?.firstOrNull() != account
                ) {
                    throw CancellationException("Source changed before updating the favorite")
                }
                sourceRouter.toggleLike(ref, account, owner)
                refreshNotificationLike(force = true)
                future.set(SessionResult(SessionResult.RESULT_SUCCESS))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val authRequired = (error as? SourceException)?.code in
                    setOf(SourceErrorCode.AUTH_REQUIRED, SourceErrorCode.AUTH_EXPIRED)
                Toast.makeText(
                    this@MusicService,
                    if (authRequired) R.string.notification_like_login_required else R.string.notification_like_failed,
                    Toast.LENGTH_SHORT,
                ).show()
                future.set(SessionResult(
                    if (authRequired) SessionError.ERROR_PERMISSION_DENIED else SessionError.ERROR_UNKNOWN,
                ))
            }
        }.also { task ->
            task.invokeOnCompletion { error ->
                if (error != null) future.set(SessionResult(SessionError.ERROR_UNKNOWN))
            }
        }
        return future
    }

    fun attachFloatingLyricsActivity(activity: MainActivity) {
        floatingLyricsActivity = WeakReference(activity)
        NotificationManagerCompat.from(this).cancel(FLOATING_LYRICS_NOTIFICATION_ID)
        updateFloatingLyricsState(activity)
    }

    fun detachFloatingLyricsActivity(activity: MainActivity) {
        if (floatingLyricsActivity.get() !== activity) return
        floatingLyricsActivity.clear()
        floatingLyricsEnabled = false
        updateNotificationButtons()
    }

    fun updateFloatingLyricsState(activity: MainActivity) {
        if (floatingLyricsActivity.get() !== activity) return
        floatingLyricsEnabled = activity.isInPictureInPictureMode
        if (floatingLyricsEnabled) NotificationManagerCompat.from(this).cancel(FLOATING_LYRICS_NOTIFICATION_ID)
        updateNotificationButtons()
    }

    private fun toggleFloatingLyrics(): Boolean {
        val activity = floatingLyricsActivity.get()
        if (activity?.isInPictureInPictureMode == true) return activity.moveTaskToBack(true)
        if (activity != null && activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            return activity.enterPictureInPictureMode(floatingLyricsPipParams(activity, player.isPlaying))
        }
        if (hasFloatingLyricsBackgroundPermission(this)) {
            try {
                startActivity(floatingLyricsIntent(this, true))
                return true
            } catch (error: Exception) {
                Timber.w(error, "Unable to open floating lyrics from the background")
            }
        }
        val manager = NotificationManagerCompat.from(this)
        if (!manager.areNotificationsEnabled()) {
            Toast.makeText(this, R.string.notification_floating_lyrics_open_app, Toast.LENGTH_LONG).show()
            return false
        }
        manager.createNotificationChannel(NotificationChannel(
            "floating_lyrics", getString(R.string.more_action_floating_lyrics), NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            setSound(null, null)
            enableVibration(false)
        })
        // System media commands cannot launch an activity from the background. Let System UI
        // send the activity PendingIntent directly when the user taps this short-lived entry.
        val notification = NotificationCompat.Builder(this, "floating_lyrics")
            .setSmallIcon(R.drawable.ic_notification_sf_text_rectangle)
            .setContentTitle(getString(R.string.notification_enable_floating_lyrics))
            .setContentText(getString(R.string.notification_floating_lyrics_open_hint))
            .setContentIntent(floatingLyricsPendingIntent(this, true))
            .setAutoCancel(true)
            .setSilent(true)
            .setTimeoutAfter(15_000L)
            .build()
        return try {
            manager.notify(FLOATING_LYRICS_NOTIFICATION_ID, notification)
            true
        } catch (error: SecurityException) {
            Toast.makeText(this, R.string.notification_floating_lyrics_open_app, Toast.LENGTH_LONG).show()
            false
        }
    }

    private fun updateNotificationButtons() {
        if (!::mediaSession.isInitialized) return
        val songId = notificationLikeTrack()
        val liked = notificationLiked == true
        // A source that cannot like offers no like button at all, rather than a dead one.
        val left = notificationLeftAction.takeUnless { it == NotificationAction.Like && songId == null }
            ?: NotificationAction.None
        val right = notificationRightAction.takeUnless { it == NotificationAction.Like && songId == null }
            ?: NotificationAction.None
        val buttons = listOfNotNull(
            notificationButton(
                this, left, true, player.repeatMode, player.shuffleModeEnabled, liked,
                if (left == NotificationAction.Like) notificationSignedIn
                else player.currentMediaItem != null,
                floatingLyricsEnabled = floatingLyricsEnabled,
            ),
            notificationButton(
                this, right, false, player.repeatMode, player.shuffleModeEnabled, liked,
                if (right == NotificationAction.Like) notificationSignedIn
                else player.currentMediaItem != null,
                floatingLyricsEnabled = floatingLyricsEnabled,
            ),
        )
        if (buttons != notificationButtons) {
            notificationButtons = buttons
            mediaSession.setMediaButtonPreferences(buttons)
        }
    }

    /** Shares the same mode cycle between the player UI and system media controls. */
    fun switchPlayMode() {
        val loopMode = if (dataStore[LoopPlaybackKey] ?: true) Player.REPEAT_MODE_ALL else Player.REPEAT_MODE_OFF
        when {
            player.shuffleModeEnabled || queueManager.shuffleModeIntent.value -> {
                setShuffleModeEnabled(false)
                player.repeatMode = Player.REPEAT_MODE_ONE
            }
            player.repeatMode == Player.REPEAT_MODE_ONE -> {
                setShuffleModeEnabled(false)
                player.repeatMode = loopMode
            }
            else -> {
                setShuffleModeEnabled(true)
                player.repeatMode = loopMode
            }
        }
    }

    private inner class LibrarySessionCallback : MediaLibrarySession.Callback {
        override fun onConnectAsync(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
        ): ListenableFuture<MediaSession.ConnectionResult> {
            val result = MediaSession.ConnectionResult.AcceptedResultBuilder(session, controller).apply {
                setAvailablePlayerCommands(externalTransportCommands(build().availablePlayerCommands))
            }
            if (!controller.isTrusted && controller.packageName != packageName) {
                return Futures.immediateFuture(result.build())
            }
            val commands = result.build().availableSessionCommands.buildUpon()
                .add(SessionCommand(NOTIFICATION_LEFT_COMMAND, Bundle.EMPTY))
                .add(SessionCommand(NOTIFICATION_RIGHT_COMMAND, Bundle.EMPTY))
                .build()
            return Futures.immediateFuture(result.setAvailableSessionCommands(commands).build())
        }

        override fun onSetMediaItems(
            mediaSession: MediaSession,
            controller: MediaSession.ControllerInfo,
            mediaItems: List<MediaItem>,
            startIndex: Int,
            startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            if (controller.packageName != packageName ||
                controller.controllerVersion == MediaSession.ControllerInfo.LEGACY_CONTROLLER_VERSION
            ) {
                externalQueueSelection(player, mediaItems, startPositionMs)?.let {
                    return Futures.immediateFuture(it)
                }
            }
            if (!controller.isTrusted && controller.packageName != packageName) {
                return Futures.immediateFailedFuture(UnsupportedOperationException("Only existing queue items may be selected"))
            }
            return super.onSetMediaItems(mediaSession, controller, mediaItems, startIndex, startPositionMs)
        }

        override fun onCustomCommand(
            session: MediaSession,
            controller: MediaSession.ControllerInfo,
            customCommand: SessionCommand,
            args: Bundle,
        ): ListenableFuture<SessionResult> {
            val action = when (customCommand.customAction) {
                NOTIFICATION_LEFT_COMMAND -> notificationLeftAction
                NOTIFICATION_RIGHT_COMMAND -> notificationRightAction
                else -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
            }
            when (action) {
                NotificationAction.None -> return Futures.immediateFuture(SessionResult(SessionError.ERROR_NOT_SUPPORTED))
                NotificationAction.PlayMode -> {
                    if (player.currentMediaItem == null) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
                    }
                    switchPlayMode()
                    return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
                }
                NotificationAction.FloatingLyrics -> {
                    val success = player.currentMediaItem != null && toggleFloatingLyrics()
                    return Futures.immediateFuture(SessionResult(
                        if (success) SessionResult.RESULT_SUCCESS else SessionError.ERROR_INVALID_STATE,
                    ))
                }
                NotificationAction.Like -> {
                    if (notificationLikeTrack() == null) {
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_INVALID_STATE))
                    }
                    if (!notificationSignedIn) {
                        Toast.makeText(this@MusicService, R.string.notification_like_login_required, Toast.LENGTH_SHORT).show()
                        return Futures.immediateFuture(SessionResult(SessionError.ERROR_PERMISSION_DENIED))
                    }
                    return toggleCurrentFavorite()
                }
            }
        }
    }

    fun playNext(items: List<MediaItem>) {
        scope.launch {
            queueManager.playNext(items)
        }
    }

    fun addToQueue(items: List<MediaItem>) {
        scope.launch {
            queueManager.addToQueue(items)
        }
    }

    fun setShuffleModeEnabled(isShuffle: Boolean) {
        queueManager.setShuffleModeEnabled(isShuffle)
    }

    override fun onDestroy() {
        MusicWidgets.onRefresh = null
        widgetLyricsJob?.cancel()
        widgetProgressJob?.cancel()
        if (::flymeLyricsPublisher.isInitialized) flymeLyricsPublisher.release()
        NotificationManagerCompat.from(this).cancel(FLOATING_LYRICS_NOTIFICATION_ID)
        if (::systemLyricsBridge.isInitialized) systemLyricsBridge.release()
        mediaUriProvider.onSourceResolved = null
        sourceRecoveryJob?.cancel()
        periodicSnapshotJob?.cancel()
        playbackRestoreJob?.cancel()
        playbackSnapshotJob?.cancel()
        artistLogoPrefetchJob?.cancel()
        automaticCachePlayback.reset()
        persistPlaybackSnapshotBlocking()
        CacheManager.release()
        outputDevices.release()
        mediaSession.release()
        player.removeListener(this)
        sleepTimer.clear()
        player.removeListener(sleepTimer)
        queueManager.release()
        autoMixController.release()
        if (::audioPlayer.isInitialized) audioPlayer.release()
        equalizerConfigurationState.release()
        karaokeSettingsState.release()

        closeAudioEffectSession()
        player.release()
        usbAudioOutput.release()
        serviceJob.cancel()
        super.onDestroy()
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistPlaybackSnapshotBlocking()
        super.onTaskRemoved(rootIntent)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = mediaSession
    override fun onPlaybackStatsReady(
        eventTime: AnalyticsListener.EventTime,
        playbackStats: PlaybackStats
    ) {

    }

    private class DeckBridgeVariantContext {
        @Volatile var currentSpatialToken: String? = null
    }

    private val deckBridgeVariantContexts = listOf(DeckBridgeVariantContext(), DeckBridgeVariantContext())

    private fun createDataSourceFactory(deckSlot: Int): DataSource.Factory = DataSource.Factory {
        // Immutable snapshot captured when this DataSource is created: reopens of this DataSource
        // keep reading the same original variant even after mutable context token is cleared.
        val capturedSpatialMediaId = deckBridgeVariantContexts[deckSlot].currentSpatialToken
        val simpleCache = CacheManager.getSimpleCache(context)

        // The resolve step rewrites the spec to whatever provider produced it, so the routing wrapper sits
        // under it: streaming URIs are served by the engine's per-segment decrypting data source, and every
        // other URI (a landed file, an https preview) keeps the existing cache/network stack.
        val standard = CacheManager.getPlaybackDataSourceFactory(context, simpleCache)
        ResolvingDataSource.Factory(appleStreaming.route(standard)) { dataSpec ->
            val mediaId = dataSpec.key ?: error("No media key")
            if (capturedSpatialMediaId != null && capturedSpatialMediaId == mediaId) {
                // Local per-physical-deck DataSource resolution context; MediaItem URI and Timeline untouched.
                val spatialRequest = runBlocking { spatialVariantQualityRequest(qualityRequestFor(mediaId)) }
                val resolved = runBlocking {
                    mediaUriProvider.resolveSpatialBridgeVariantSource(mediaId, spatialRequest)
                }
                return@Factory resolvedMediaDataSpec(dataSpec, resolved)
            }
            val quality = runBlocking { qualityRequestFor(mediaId) }
            val localSource = runBlocking { mediaUriProvider.resolveLocalSource(mediaId) }
            if (localSource != null) {
                Timber.tag("ResolvingDataSource").d("Using local source for mediaId: %s", mediaId)
                return@Factory dataSpec.buildUpon()
                    .setUri(localSource.uri)
                    .setKey(null)
                    .build()
            }
            val fullyCachedKey = fullyCachedPlaybackKey(simpleCache, mediaId, quality)
            if (fullyCachedKey != null) {
                Timber.tag("ResolvingDataSource").d("Fully cached on disk: $mediaId")
                mediaUriProvider.rememberCachedSource(mediaId, quality, fullyCachedKey, dataSpec.uri)
                return@Factory dataSpec.buildUpon()
                    .setKey(fullyCachedKey)
                    .build()
            }

            // Start the provider's preparation before asking it to resolve: resolving is what the player
            // waits on here, so the request and the work must not serialize.
            prepareFullTrack(mediaId)
            runBlocking {
                val resolved = mediaUriProvider.resolveMediaSource(mediaId, quality)
                resolvedMediaDataSpec(dataSpec, resolved)
            }
        }.createDataSource()
    }

    /**
     * Full-track preparation, keyed by media id. Switching tracks must not cancel the work for the track
     * the user lands on, so a few preparations stay in flight together and only the oldest is dropped at
     * the cap; each takes a download plus a decrypt, far longer than a resolver attempt.
     */
    private val preparations = LinkedHashMap<String, Job>()

    /** The request each preparation was started for, so a changed one replaces it. */
    private val preparationQualities = HashMap<String, String>()

    /**
     * Full-track playback is a download plus a decrypt, which neither the resolver's attempt timeout nor
     * the media data source may hold (integration doc §7.1), so it starts as soon as a track becomes
     * current and reports through the provider's in-memory ready table. The next entry is prepared too,
     * so advancing the queue does not wait for a download.
     */
    private fun startFullTrackPreparation(mediaItem: MediaItem?) {
        val mediaId = mediaItem?.mediaId ?: return
        if (mediaItem.metadata?.stationStream == null) prepareFullTrack(mediaId)
        val next = player.currentMediaItemIndex + 1
        if (next in 0 until player.mediaItemCount) {
            player.getMediaItemAt(next).takeIf { it.metadata?.stationStream == null }?.mediaId?.let(::prepareFullTrack)
        }
        prepareAppleStreamWindow()
    }

    /** The cover's moving clips come from the album, which a song usually names only by title. */
    private fun resolveMotionArtwork(metadata: MediaMetadata?) {
        val songId = metadata?.takeIf { it.stationStream == null }?.trackRef?.takeIf { it.providerId == ProviderIds.APPLE_MUSIC }?.trackId
        if (songId == motionArtworkSongId) return
        motionArtworkSongId = songId
        currentMotionArtwork.value = null
        if (songId == null) return
        scope.launch {
            val artwork = motionArtworkResolver.resolveSong(songId)
            if (motionArtworkSongId == songId) currentMotionArtwork.value = artwork
        }
    }

    /**
     * Declares the current, next and previous Apple Music tracks to the engine's stream cache, so the
     * player's own open finds the playlist, the keys and the first segment already there.
     */
    private fun prepareAppleStreamWindow() {
        scope.launch {
            val chosen = chosenQualityRequest()
            val index = player.currentMediaItemIndex
            fun appleTrackAt(offset: Int): Pair<String, String>? = (index + offset)
                .takeIf { it in 0 until player.mediaItemCount }
                ?.let { player.getMediaItemAt(it)?.mediaId }
                ?.let { mediaId ->
                    TrackRefCodec.decode(mediaId)
                        ?.takeIf { ref ->
                            ref.providerId == ProviderIds.APPLE_MUSIC && ref.trackId.all { it in '0'..'9' }
                        }
                        ?.let { ref -> mediaId to ref.trackId }
                }
            // A track whose request was stepped down after a decode failure is not prefetched in a
            // rendition it will not play; it is fetched when the player asks for it.
            fun inWindow(offset: Int): String? = appleTrackAt(offset)
                ?.takeIf { (mediaId, _) -> mediaUriProvider.requestedQuality(mediaId, chosen) == chosen }
                ?.second
            appleStreaming.setWindow(inWindow(0), inWindow(1), inWindow(-1), chosen)
        }
    }

    private fun prepareFullTrack(mediaId: String) {
        val ref = TrackRefCodec.decode(mediaId) ?: return
        val owner = sourceRouter.registry.provider(ref.providerId) ?: return
        val capability = owner as? PreparedPlaybackCapability ?: return
        val quality = runBlocking { qualityRequestFor(mediaId) }
        val existing = preparations[mediaId]
        if (existing != null) {
            if (preparationQualities[mediaId] == quality) return
            // The request changed (a rendition the device could not decode was stepped down), so the
            // preparation still running for the old one is no longer what this track is waiting for.
            existing.cancel()
            preparations.remove(mediaId)
        }
        while (preparations.size >= MAX_PREPARATIONS) {
            val oldest = preparations.entries.firstOrNull() ?: break
            oldest.value.cancel()
            preparations.remove(oldest.key)
        }
        preparationQualities[mediaId] = quality
        val job = scope.launch {
            try {
                val startedAt = System.nanoTime()
                capability.preparePlayback(ref, quality) { }
                Timber.tag("MusicService").d("full-track preparation ready for %s in %dms", ref.trackId,
                    (System.nanoTime() - startedAt) / 1_000_000L)
                // The start path may have given up before the download finished. Once the resource is ready
                // the same entry is playable, so the source is rebuilt instead of leaving the error on screen.
                // Once per item only: a track whose source never becomes playable would otherwise rebuild the
                // queue on every preparation and spin through the whole album (2026-12-10).
                if (player.currentMediaItem?.mediaId == mediaId && player.playerError != null &&
                    preparedRefreshMediaId != mediaId
                ) {
                    preparedRefreshMediaId = mediaId
                    refreshPlaybackSource(player.currentMediaItemIndex, player.currentPosition, player.playWhenReady)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failed: Exception) {
                Timber.tag("MusicService").d(failed, "full-track preparation failed for %s", ref.trackId)
            } finally {
                // A replaced preparation must not take the entry of the one that replaced it.
                if (preparations[mediaId] === coroutineContext[Job]) {
                    preparations.remove(mediaId)
                    preparationQualities.remove(mediaId)
                }
            }
        }
        preparations[mediaId] = job
    }

    private fun fullyCachedPlaybackKey(cache: androidx.media3.datasource.cache.Cache, mediaId: String, quality: String): String? =
        findFullyCachedPlaybackKey(cache, mediaId, quality)
            ?.takeUnless { mediaUriProvider.isRejectedCachedSource(mediaId, it) }

    /** Isolated variant prefetch provider passed to AutoMixController for three-stage variant bridge. */
    private val variantBridgeSourceProvider = object : VariantBridgeSourceProvider {
        override fun setSpatialVariantTargetForPhysicalDeck(deckSlot: Int, mediaId: String?) {
            if (deckSlot in deckBridgeVariantContexts.indices) {
                deckBridgeVariantContexts[deckSlot].currentSpatialToken = mediaId
            }
        }

        override suspend fun prefetchVariant(mediaId: String, variant: BridgeSourceVariant): Boolean {
            if (variant == BridgeSourceVariant.Spatial) {
                // Reject non-Apple providers and plain stereo (aac:/high:/alac:) fallbacks: must serve spatial:<kbps>.
                val ref = TrackRefCodec.decode(mediaId) ?: return false
                val owner = sourceRouter.registry.provider(ref.providerId) ?: return false
                if (owner.id != com.ljyh.mei.source.api.ProviderIds.APPLE_MUSIC) return false
                val quality = spatialVariantQualityRequest(qualityRequestFor(mediaId))
                val resource = prefetchVariantResource(mediaId, quality) ?: return false
                return isBinauralSpatialActualQuality(resource.quality)
            }
            val defaultRequest = qualityRequestFor(mediaId)
            val local = withContext(Dispatchers.IO) {
                mediaUriProvider.resolveLocalSource(mediaId, publishGlobal = false)
            }
            if (local != null) return true
            val cachedKey = withContext(Dispatchers.IO) {
                fullyCachedPlaybackKey(CacheManager.getSimpleCache(context), mediaId, defaultRequest)
            }
            if (cachedKey != null) return true
            return prefetchVariantResource(mediaId, defaultRequest) != null
        }

        override suspend fun isCurrentDefaultSourceAtmos(mediaId: String): Boolean? {
            val local = withContext(Dispatchers.IO) {
                mediaUriProvider.resolveLocalSource(mediaId, publishGlobal = false)
            }
            if (local != null) {
                return bridgeDefaultServesAtmosByPriority(
                    localAvailable = true,
                    localMimeType = local.localPlaybackInfo?.mimeType,
                    localQuality = local.resolution?.resource?.quality,
                )
            }
            val cached = mediaUriProvider.resolvedMediaSource(mediaId)
            if (cached != null && cached.actualQuality.isNotBlank()) {
                val classified = bridgeDefaultServesAtmosByPriority(
                    localAvailable = false, localMimeType = null, localQuality = null,
                    onlineActualQuality = cached.actualQuality,
                )
                if (classified != null) return classified
            }
            return probeOnlineDefaultAtmos(mediaId)
        }

        override suspend fun defaultVariantServesAtmos(mediaId: String): Boolean? {
            // Mirror default createDataSourceFactory priority without writing global resolvedSources/UI.
            val local = withContext(Dispatchers.IO) {
                mediaUriProvider.resolveLocalSource(mediaId, publishGlobal = false)
            }
            if (local != null) {
                // Null for unknown local MIME: caller skips bridge rather than guessing non-Atmos.
                return bridgeDefaultServesAtmosByPriority(
                    localAvailable = true,
                    localMimeType = local.localPlaybackInfo?.mimeType,
                    localQuality = local.resolution?.resource?.quality,
                )
            }
            val defaultRequest = qualityRequestFor(mediaId)
            val cachedActual = withContext(Dispatchers.IO) {
                fullyCachedPlaybackKey(CacheManager.getSimpleCache(context), mediaId, defaultRequest)
                    ?.let { key -> resolvedCacheQuality(mediaId, key) }
            }
            if (cachedActual != null) {
                return bridgeDefaultServesAtmosByPriority(
                    localAvailable = false,
                    localMimeType = null,
                    localQuality = null,
                    cachedDiskActualQuality = cachedActual,
                )
            }
            return probeOnlineDefaultAtmos(mediaId, defaultRequest)
        }

        private suspend fun probeOnlineDefaultAtmos(mediaId: String, knownRequest: String? = null): Boolean? {
            val quality = knownRequest ?: qualityRequestFor(mediaId)
            return try {
                withContext(Dispatchers.IO) {
                    val resolved = mediaUriProvider.resolveOnlineDefaultSourceWithoutPublishing(mediaId, quality)
                    bridgeDefaultServesAtmosByPriority(
                        localAvailable = false,
                        localMimeType = null,
                        localQuality = null,
                        onlineActualQuality = resolved.actualQuality,
                    )
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                throw ce
            } catch (_: Exception) {
                null
            }
        }
    }

    private suspend fun prefetchVariantResource(mediaId: String, quality: String): com.ljyh.mei.source.api.AudioResource? {
        val ref = TrackRefCodec.decode(mediaId) ?: return null
        val owner = sourceRouter.registry.provider(ref.providerId) ?: return null
        val capability = owner as? PreparedPlaybackCapability ?: return null
        return try {
            withContext(Dispatchers.IO) {
                val resource = capability.preparePlayback(ref, quality) {}
                resource.takeIf { it.uri.isNotBlank() && it.quality.isNotBlank() }
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            throw ce
        } catch (e: Exception) {
            Timber.tag("AutoMixBridge").w(e, "variant prefetch failed: id=" + mediaId + " quality=" + quality)
            null
        }
    }

    private fun createAudioOutputProvider(mode: AudioOutputMode, deckSlot: Int): AudioOutputProvider =
        ProfileAudioOutputProvider(mode, when (mode) {
            AudioOutputMode.AAudio -> NativeAudioOutputProvider(this, useOpenSles = false)
            AudioOutputMode.OpenSLES -> NativeAudioOutputProvider(this, useOpenSles = true)
            // 实测这台机器的 AudioTrack 拿到 176400 帧 = 44.1 kHz 下 4.0 秒的缓冲（日志
            // `AudioTrack: set() ... frameCount 176400`）。缓冲越深，写进去的音频被听到得越晚：
            // 唱歌开关、seek、切歌的响应全被它拖着走。Media3 默认目标只有 500 ms，所以这里显式
            // 压到 ~320 ms 并关掉自适应放大。HAL 仍可能向上取整（会自动放大），日志里的
            // frameCount 是唯一权威。
            else -> AudioTrackAudioOutputProvider.Builder(this)
                .setAudioTrackBufferSizeProvider(
                    DefaultAudioTrackBufferSizeProvider.Builder()
                        .setMinPcmBufferDurationUs(200_000)
                        .setTargetPcmBufferDurationUs(320_000)
                        .setMaxPcmBufferDurationUs(480_000)
                        .setPcmBufferMultiplicationFactor(1)
                        .build(),
                )
                .build()
        }) { track -> outputDevices.trackCreated(deckSlot, track) }

    /**
     * 唱歌开关是纯运行时开关：处理器始终以**输入格式**挂在音频链上，开关只改它内部的标志
     * （推理线程暂停/恢复、强度从 1 渐变到目标值），因此不需要重建 sink，也不需要暂停播放。
     *
     * 但"写进 sink 的音频"和"现在听到的音频"之间隔着一整个 AudioTrack 缓冲——这颗机器的
     * AudioTrack 是 176400 帧（44.1 kHz 下 4 秒），不处理的话开关要好几秒后才听到（实测日志）。
     * 所以在原位置 seek 一次：这是 Media3 里唯一能让 sink flush、把缓冲区丢掉的手段，
     * 解码器会从当前播放位置重新起播，代价是几十毫秒的重新解码，而不是重建管线那种一秒停顿。
     *
     * 早期实现是"淡出 → 暂停 → 重建 sink → 停一秒 → 恢复"：那既慢（重建 + 模型启步）
     * 又在波形中间截断出爆音。现在 44.1k/96k/192k 的差异都在处理器内部用 PolyphaseResampler
     * 双向重采样消化，格式永远不变。
     */
    private fun onKaraokeSwitch(enabled: Boolean) {
        if (!::player.isInitialized) return
        // 唱歌期间禁用自动混音：交叉淡入淡出要同时驱动两路音频，会和人声分离抢 CPU，
        // 切换时的 flush/静音遮掩也会破坏淡入淡出包络。关掉唱歌后自动恢复。
        if (::autoMixController.isInitialized) {
            autoMixController.setKaraokeActive(enabled)
        }
        // 先把模型加载起来（约 130 ms），别让第一次开启时先安静一大截。只预热当前 deck 的
        // 处理器：唱歌期间自动混音是停的，另一路不会出声，预热它只会白占一份模型内存。
        if (enabled) karaokeProcessors[player.activeDeckSlot]?.preload()
        val deck = player.activeDeck
        if (deck.playbackState == Player.STATE_IDLE) return
        // seek 之后解码器常从更早的 sync/segment 位置重新起播，那一小截会被重放一遍。
        // 让处理器在 flush 后先出一段静音再淡入，把这段重放盖掉（是静音，不是暂停）。
        karaokeProcessors.forEach { it?.requestSwitchMask() }
        // 用"重开输出提供者"来 flush，而不是 seek：`seekTo(当前位置±1ms)` 会被 ExoPlayer 当成
        // 同一位置而不触发 flush（实测 21:01 两次开关都没有 `karaoke: flush`），只有在某些缓冲
        // 状态下才会真的重建管线。重建输出提供者是确定性的，代价是 ~240 ms 的一次性停顿，
        // 正好也就是用户能接受、并且要求我们补上的那个"停顿"。
        applyAudioOutputMode(audioOutputMode, force = true)
        Timber.tag("MusicService").d("karaoke enabled=%s, rebuilt the audio output to flush", enabled)
    }

    /**
     * 重开物理输出（换音频输出模式用）：不替换播放队列，也不改条目身份，但会重建 sink。
     *
     * 唱歌开关**不**走这里——处理器以输入格式常驻，切换不需要重新协商。
     */
    private fun applyAudioOutputMode(mode: AudioOutputMode, force: Boolean = false) {
        if (!force && audioOutputMode == mode) return
        if (audioOutputMode != mode) outputDevices.clearPreference()
        audioOutputMode = mode
        autoMixController.resetForQualityChange()
        audioPlayer.reset()
        val deck = player.activeDeck
        val index = deck.currentMediaItemIndex
        val position = deck.currentPosition
        val prepared = deck.playbackState != Player.STATE_IDLE
        val resumePlayback = deck.playWhenReady
        usbAudioOutput.setEnabled(mode == AudioOutputMode.UsbBitPerfect)
        closeAudioEffectSession()
        player.deckPlayers.forEachIndexed { deckSlot, physicalDeck ->
            // Re-negotiate the decoder too: the old output may use passthrough or a
            // different PCM depth that the newly selected engine cannot consume.
            physicalDeck.stop()
            physicalDeck.volume = 1f
            physicalDeck.playbackParameters = PlaybackParameters.DEFAULT
            physicalDeck.skipSilenceEnabled = false
            for (rendererIndex in 0 until physicalDeck.rendererCount) {
                if (physicalDeck.getRendererType(rendererIndex) == C.TRACK_TYPE_AUDIO) {
                    physicalDeck.createMessage(physicalDeck.getRenderer(rendererIndex))
                        .setType(Renderer.MSG_SET_AUDIO_OUTPUT_PROVIDER)
                        .setPayload(createAudioOutputProvider(mode, deckSlot))
                        .send()
                }
            }
        }
        if (prepared && index in 0 until deck.mediaItemCount) {
            deck.seekTo(index, position)
            deck.prepare()
            deck.playWhenReady = resumePlayback
        }
        updateAudioEffectSession()
    }

    /**
     * Diagnostic switch (2026-12-06): build the stock media3 audio path to isolate whether the custom
     * sink stack (ModeAudioSink, the beat meter wrapper, the equalizer chain, the buffer cap) is what
     * wedges the device's audioserver. Flip back to false once the culprit is known.
     */
    private val vanillaAudioForDiagnosis = false

    private fun createRenderersFactory(deckSlot: Int): DefaultRenderersFactory {
        // 每个 deck 一个唱歌处理器实例，理由见 karaokeProcessors 的注释。
        val karaokeProcessor = createKaraokeProcessor(deckSlot)
        return object : DefaultRenderersFactory(this) {
            /**
             * Android ships no ALAC decoder, so Apple Music's lossless rendition is decoded by the engine's
             * native decoder; Dolby Atmos (E-AC-3) is added after the platform renderers, which cannot take it.
             */
            override fun buildAudioRenderers(
                context: Context,
                extensionRendererMode: Int,
                mediaCodecSelector: MediaCodecSelector,
                enableDecoderFallback: Boolean,
                audioSink: AudioSink,
                eventHandler: Handler,
                eventListener: AudioRendererEventListener,
                out: ArrayList<Renderer>,
            ) {
                out += AlacAudioRenderer(eventHandler, eventListener, audioSink)
                super.buildAudioRenderers(
                    context, extensionRendererMode, mediaCodecSelector,
                    enableDecoderFallback, audioSink, eventHandler, eventListener, out,
                )
                out += Eac3AudioRenderer(eventHandler, eventListener, audioSink)
            }

            override fun buildAudioSink(
                context: Context,
                enableFloatOutput: Boolean,
                enableAudioTrackPlaybackParams: Boolean,
            ): AudioSink = if (vanillaAudioForDiagnosis) {
                DefaultAudioSink.Builder(this@MusicService)
                    .setAudioOutputProvider(AudioTrackAudioOutputProvider.Builder(this@MusicService).build())
                    .build()
            } else ModeAudioSink(createAudioOutputProvider(audioOutputMode, deckSlot)) { provider ->
                val mode = (provider as ProfileAudioOutputProvider).mode
                val usbBitPerfect = mode == AudioOutputMode.UsbBitPerfect
                val audioProcessors: Array<androidx.media3.common.audio.AudioProcessor> =
                    if (usbBitPerfect) emptyArray()
                    else arrayOf(
                        TenBandEqualizerProcessor(equalizerConfigurationState),
                        // AutoMixFilterProcessor is not inserted any more (task-38): the main
                        // LP/HP and remix Filter A/B run inside AutoMixEffectProcessor at
                        // their native nodes (after the repeater / after the remix section),
                        // keeping Gain1 -> AURemixFX -> main filters in one circuit.
                        AutoMixEffectProcessor(autoMixEffectStates[deckSlot], autoMixFilterStates[deckSlot]),
                        karaokeProcessor,
                    )
                val silenceSkipping = SilenceSkippingAudioProcessor(2_000_000, 0.01f, 2_000_000, 0, 256)
                // And-Mix time-stretches with Apple's AUNewTimePitch. Use the ported pitch
                // processor on the normal output path and disable AudioTrack's own playback
                // parameters so the rate reaches exactly one time-stretch implementation.  USB
                // bit-perfect keeps the untouched Media3/Sonic chain (out of AutoMix scope).
                val chain = if (usbBitPerfect) {
                    DefaultAudioSink.DefaultAudioProcessorChain(
                        audioProcessors,
                        silenceSkipping,
                        SonicAudioProcessor(),
                    )
                } else {
                    AutoMixAudioProcessorChain(
                        audioProcessors,
                        silenceSkipping,
                        AutoMixTimePitchAudioProcessor(autoMixEffectStates[deckSlot]),
                        AutoMixSmartPcmProcessor(autoMixSmartStates[deckSlot]),
                    )
                }
                val fallback = DefaultAudioSink.Builder(this@MusicService)
                    .setAudioOutputProvider(beatMeter.wrap(provider))
                    .setEnableFloatOutput(enableFloatOutput)
                    .setEnableAudioOutputPlaybackParameters(usbBitPerfect)
                    .setAudioProcessorChain(chain)
                    .build()
                if (mode == AudioOutputMode.UsbBitPerfect) {
                    UsbBitPerfectAudioSink(this@MusicService, usbAudioOutput, fallback)
                } else fallback
            }
        }.setEnableDecoderFallback(true)
    }

    inner class MusicBinder : Binder() {
        val service: MusicService
            get() = this@MusicService
    }

    override fun onBind(intent: Intent?) = super.onBind(intent) ?: binder
    override fun onPlayerError(error: PlaybackException) {
        failureProgressJob?.cancel()
        failureProgressJob = null
        playbackFailures.resetProgress()
        val stream = player.currentMetadata?.stationStream
        if (stream != null) {
            Timber.tag("MusicService").w(
                "Station playback failed (%s), causes=%s", error.errorCodeName, stationFailureSummary(error),
            )
            val retryable = stream.live && error.errorCode in setOf(
                PlaybackException.ERROR_CODE_TIMEOUT,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW,
            )
            if (player.playWhenReady && stationRecovery.shouldRetry(player.currentMediaItem?.mediaId, retryable)) {
                retryLiveStream(stream)
            } else {
                val message = when (error.errorCode) {
                    PlaybackException.ERROR_CODE_DRM_PROVISIONING_FAILED -> R.string.station_provision_failed
                    PlaybackException.ERROR_CODE_DRM_LICENSE_ACQUISITION_FAILED -> R.string.station_license_failed
                    else -> R.string.source_station_unavailable
                }
                pauseFailedPlayback(getString(message))
            }
            return
        }
        val causes = generateSequence(error.cause) { it.cause }.take(16).toList()
        val causeTypes = causes.joinToString(" -> ") { cause ->
            val message = cause.message
                ?.replace(Regex("https?://\\S+"), "<url>")
                ?.take(240)
                ?.takeIf(String::isNotBlank)
            buildString {
                append(cause.javaClass.simpleName)
                if (message != null) append(":").append(message)
            }
        }
        val resolution = currentPlaybackResolution.value
        val resource = resolution?.resource
        Timber.tag("MusicService").e(
            "Player Error: %s, %s, mediaId=%s, causes=%s, originProvider=%s, actualProvider=%s, " +
                "instance=%s, quality=%s, cachePolicy=%s, resourceScheme=%s, resourceHost=%s",
            error.errorCodeName,
            error.message?.replace(Regex("https?://\\S+"), "<url>")?.take(240),
            player.currentMediaItem?.mediaId,
            causeTypes,
            resolution?.originTrackRef?.providerId,
            resolution?.actualAudioProviderId,
            resolution?.instanceId?.value,
            resource?.quality,
            resource?.cachePolicy,
            resource?.uri?.toUri()?.scheme,
            resource?.uri?.toUri()?.host,
        )

        val stalled = shouldRecoverStalledPlayback(error.errorCode, error.cause)
        if (stalled) {
            val stuck = generateSequence(error.cause) { it.cause }.take(16)
                .filterIsInstance<StuckPlayerException>().first()
            Timber.tag("PlaybackAudio").w(
                "Playback stalled: id=%s quality=%s position=%s buffered=%s type=%s timeoutMs=%s",
                player.currentMediaItem?.mediaId, currentStreamQuality.value,
                player.currentPosition, player.bufferedPosition, stuck.stuckType, stuck.timeoutMs,
            )
        }
        val origin = player.currentMetadata?.trackRef ?: player.currentMediaItem?.mediaId?.let { TrackRefCodec.decode(it) }
        if (origin != null) {
            val message = when (playbackAccountFailure(error.cause, origin)) {
                SourceErrorCode.AUTH_REQUIRED -> R.string.source_playback_login_required
                SourceErrorCode.AUTH_EXPIRED -> R.string.source_playback_login_expired
                SourceErrorCode.VERIFICATION_REQUIRED -> R.string.source_playback_verification_required
                SourceErrorCode.PERMISSION_DENIED -> R.string.source_playback_restricted
                else -> null
            }
            if (message != null) {
                val source = sourceRouter.registry.provider(origin.providerId)?.displayName ?: origin.providerId
                playbackFailures.reset()
                pauseFailedPlayback(context.getString(message, source))
                return
            }
        }
        val temporaryFailure = isTemporaryPlaybackFailure(error.errorCode, error.cause)
        if (temporaryFailure && scheduleSourceRecovery(preserveCache = true, temporaryFailure = true)) return
        if (origin == null && causes.any { it is SourceException && it.code == SourceErrorCode.PERMISSION_DENIED }) {
            pauseFailedPlayback(context.getString(R.string.source_playback_permission_denied))
            return
        }
        if (temporaryFailure) {
            pauseFailedPlayback("播放源暂时不可用，请稍后重试")
            return
        }
        if (stalled) {
            if (!scheduleSourceRecovery(preserveCache = true)) {
                pauseFailedPlayback("播放暂时卡住，请重试")
            }
            return
        }

        if (shouldRefreshPlaybackSource(error.errorCode)) {
            if (!scheduleSourceRecovery()) {
                Toast.makeText(context, "播放源刷新失败，请稍后重试", Toast.LENGTH_SHORT).show()
            }
            return
        }

        if (shouldTryLowerPlaybackQuality(error.errorCode)) {
            val mediaId = player.currentMediaItem?.mediaId
            val failedSource = mediaId?.let { mediaUriProvider.resolvedMediaSource(it) }
            val failedCacheKey = failedSource?.cacheKey
            if (mediaId != null && mediaUriProvider.rejectCurrentSource(mediaId)) {
                qualityGeneration++
                currentStreamQuality.value = null
                // The device could not decode what it was served, and asking for the same bytes again
                // would fail the same way. The track is stepped down to the next rendition instead.
                mediaUriProvider.lowerQualityAfterDecodeFailure(
                    mediaId, failedSource?.actualQuality, runBlocking { chosenQualityRequest() },
                )
                Timber.tag("MusicService").w(
                    "Decoder rejected %s for %s; asking for %s instead",
                    failedSource?.actualQuality, mediaId, mediaUriProvider.requestedQuality(mediaId, ""),
                )
                if (scheduleSourceRecovery(
                        qualityFallback = true,
                        failedCacheKey = failedCacheKey,
                        discardCached = true,
                    )
                ) return
            }
        }

        if (error.errorCode == PlaybackException.ERROR_CODE_DECODING_RESOURCES_RECLAIMED) {
            // The system took the decoder away (another app, or a second decoder of our own). A fresh
            // one usually comes back when the source is prepared again; after that the track gives up
            // its spatial rendition through the step-down below.
            if (scheduleSourceRecovery(preserveCache = true)) return
        }

        val isSourceError = shouldRetryOnlinePlaybackSource(error.errorCode) || causes.any { it is SourceException }

        if (isSourceError) {
            val mediaId = player.currentMediaItem?.mediaId
            if (mediaId != null && causes.any { it is PlaybackResolutionException } &&
                mediaUriProvider.lowerQualityAfterUnavailable(mediaId, runBlocking { chosenQualityRequest() })
            ) {
                // The source had nothing for the request at all; the next rendition down may exist.
                qualityGeneration++
                currentStreamQuality.value = null
                Timber.tag("MusicService").w(
                    "No source for %s; asking for %s instead",
                    mediaId, mediaUriProvider.requestedQuality(mediaId, ""),
                )
                if (scheduleSourceRecovery(qualityFallback = true)) return
            }
            // A completed resolution already tried the configured sources and quality ladders.
            // Refresh only when an actual audio resource failed while opening or playing.
            if (mediaId != null && causes.none { it is PlaybackResolutionException }) {
                if (scheduleSourceRecovery(preserveCache = true)) return
                if (mediaUriProvider.rejectCurrentSource(mediaId) && scheduleSourceRecovery(qualityFallback = true)) return
            }
            if (!skipUnavailableTracks) {
                pauseFailedPlayback("当前歌曲暂无可用音源")
                return
            }
            val limitReached = playbackFailures.recordFailure()
            Timber.tag("MusicService").e("Play failure detected. Count: %s", playbackFailures.consecutiveFailures)
            if (limitReached) {
                Toast.makeText(context, "播放失败，已连续跳过多首歌曲", Toast.LENGTH_LONG).show()
                player.pause()
                player.stop()
                return
            }
            val nextIndex = player.nextMediaItemIndex
            if (nextIndex in 0 until player.mediaItemCount && nextIndex != player.currentMediaItemIndex) {
                val nextItem = player.getMediaItemAt(nextIndex)
                playbackFailures.expectAutomaticSkip(nextItem.queueEntryId ?: nextItem.mediaId)
                player.seekToDefaultPosition(nextIndex)
                player.prepare()
            } else {
                player.pause()
                player.stop()
                Toast.makeText(context, "播放结束，部分歌曲无法加载", Toast.LENGTH_SHORT).show()
            }
        } else {
            Toast.makeText(context, "播放出错: ${error.errorCodeName}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun retryLiveStream(stream: StationPlayback.Stream) {
        val entry = player.currentMediaItem?.queueEntryId
        fun stillWaiting() = player.playWhenReady && player.playbackState == Player.STATE_IDLE &&
            player.currentMediaItem?.queueEntryId == entry && player.currentMetadata?.stationStream === stream
        scope.launch {
            kotlinx.coroutines.delay(750)
            if (!stillWaiting()) return@launch
            val refreshed = try {
                withTimeoutOrNull(12_000) { stream.refresh?.invoke() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.tag("Station").w("Refresh failed (%s)", stationFailureSummary(error))
                null
            }
            if (!stillWaiting()) return@launch
            if (refreshed == null) {
                pauseFailedPlayback(getString(R.string.source_station_unavailable))
                return@launch
            }
            val item = player.currentMediaItem ?: return@launch
            val metadata = item.metadata ?: return@launch
            stationNowPlaying.reset()
            Timber.tag("Station").i("Retrying live stream with refreshed asset")
            player.withInternalQueueUpdate {
                player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon()
                    .setUri(refreshed.url).setTag(metadata.copy(stationStream = refreshed)).build())
                player.seekToDefaultPosition()
                player.prepare()
            }
        }
    }

    private fun pauseFailedPlayback(message: String) {
        qualityGeneration++
        player.pause()
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    private fun scheduleSourceRecovery(
        qualityFallback: Boolean = false,
        failedCacheKey: String? = null,
        preserveCache: Boolean = false,
        temporaryFailure: Boolean = false,
        discardCached: Boolean = false,
    ): Boolean {
        val mediaItem = player.currentMediaItem ?: return false
        val mediaId = mediaItem.mediaId.takeIf(String::isNotBlank) ?: return false
        val entryId = mediaItem.queueEntryId
        val index = player.currentMediaItemIndex
        if (sourceRecoveryMediaId != mediaId || sourceRecoveryEntryId != entryId) {
            sourceRecoveryMediaId = mediaId
            sourceRecoveryEntryId = entryId
            sourceRecoveryAttempts = 0
            rangeRecoveryAttempts = 0
            stallRecoveryAttempts = 0
            temporaryRecoveryAttempts = 0
        }
        if (sourceRecoveryJob?.isActive == true) return true
        val attemptLimit = when {
            temporaryFailure -> MAX_TEMPORARY_RECOVERY_ATTEMPTS
            qualityFallback -> MAX_QUALITY_FALLBACK_ATTEMPTS
            else -> MAX_SOURCE_RECOVERY_ATTEMPTS
        }
        val attempts = when {
            temporaryFailure -> temporaryRecoveryAttempts
            qualityFallback -> sourceRecoveryAttempts
            preserveCache -> stallRecoveryAttempts
            else -> rangeRecoveryAttempts
        }
        if (attempts >= attemptLimit) return false

        when {
            temporaryFailure -> temporaryRecoveryAttempts++
            qualityFallback -> sourceRecoveryAttempts++
            preserveCache -> stallRecoveryAttempts++
            else -> rangeRecoveryAttempts++
        }
        val recoveryPositionMs = player.currentPosition.coerceAtLeast(0L)
        sourceRecoveryJob = scope.launch {
            try {
                Timber.tag("MusicService").w(
                    "Refreshing playback source: id=%s position=%s attempt=%s qualityFallback=%s preserveCache=%s temporaryFailure=%s",
                    mediaId,
                    recoveryPositionMs,
                    attempts + 1,
                    qualityFallback,
                    preserveCache,
                    temporaryFailure,
                )
                if (temporaryFailure) delay(TEMPORARY_RECOVERY_DELAY_MS * (attempts + 1))
                if (player.currentMediaItem?.mediaId != mediaId ||
                    player.currentMediaItem?.queueEntryId != entryId ||
                    player.currentMediaItemIndex != index
                ) return@launch
                mediaUriProvider.invalidate(mediaId)
                resetPlaybackSourcesForQualityChange()
                // A decoder rejected these bytes, not this attempt: the source has to fetch them again,
                // or the replay fails at the same sample and a restart reproduces it from the cache.
                if (discardCached) mediaUriProvider.discardCachedPlayback(mediaId)
                // Runtime, transport, and output stalls do not prove that cached media is corrupt.
                val removedEntries = if (preserveCache) 0 else withContext(Dispatchers.IO) {
                    val cache = CacheManager.getSimpleCache(context)
                    if (qualityFallback) {
                        failedCacheKey?.let(cache::removeResource)
                        if (failedCacheKey == null) 0 else 1
                    } else {
                        removePlaybackEntries(cache, mediaId)
                    }
                }
                if (player.currentMediaItem?.mediaId != mediaId ||
                    player.currentMediaItem?.queueEntryId != entryId ||
                    player.currentMediaItemIndex != index
                ) return@launch

                Timber.tag("MusicService").d(
                    "Retrying refreshed source: id=%s removedCacheEntries=%s",
                    mediaId,
                    removedEntries,
                )
                // Honor seeking and playback intent received during asynchronous cache cleanup.
                refreshPlaybackSource(index, player.currentPosition.coerceAtLeast(0L), player.playWhenReady)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag("MusicService").e(error, "Unable to refresh source for %s", mediaId)
                Toast.makeText(context, "播放源刷新失败，请稍后重试", Toast.LENGTH_SHORT).show()
            }
        }
        return true
    }

    override fun onMetadata(metadata: androidx.media3.common.Metadata) {
        if (player.currentMetadata?.isLiveRadio == true) stationNowPlaying.update(metadata)
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        stationNowPlaying.reset()
        stationRecovery.onMediaItem(mediaItem?.mediaId)
        if (isRefreshingPlaybackSource) return
        // Which item the player moved to, and why: a skip with no preceding error is otherwise invisible.
        Timber.tag("MusicService").d(
            "media item %s (reason=%s, state=%s, duration=%s, position=%s)",
            mediaItem?.mediaId, reason, player.playbackState, player.duration, player.currentPosition,
        )
        mediaItem?.metadata?.takeIf { it.stationStream == null }?.let { mediaUriProvider.rememberTrack(it, mediaItem.mediaId) }
        // A different item may refresh once more; the same one must not.
        if (mediaItem?.mediaId != preparedRefreshMediaId) preparedRefreshMediaId = null
        resolveMotionArtwork(mediaItem?.metadata)
        startFullTrackPreparation(mediaItem)
        playbackFailures.onMediaItemTransition(mediaItem?.queueEntryId ?: mediaItem?.mediaId, reason)
        if (mediaItem?.mediaId != qualityMediaId) resetCurrentQualityState(mediaItem?.mediaId)
        val startsNewHistorySession = mediaItem?.mediaId != historySessionMediaId || reason in NEW_HISTORY_SESSION_REASONS
        historySessionMediaId = mediaItem?.mediaId
        if (startsNewHistorySession) historySessionStartedAtMs = null
        if (mediaItem?.mediaId != sourceRecoveryMediaId || mediaItem?.queueEntryId != sourceRecoveryEntryId) {
            sourceRecoveryJob?.cancel()
            sourceRecoveryJob = null
            sourceRecoveryMediaId = mediaItem?.mediaId
            sourceRecoveryEntryId = mediaItem?.queueEntryId
            sourceRecoveryAttempts = 0
            rangeRecoveryAttempts = 0
            stallRecoveryAttempts = 0
            temporaryRecoveryAttempts = 0
        } else if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
            // A completed loop allows one fresh retry without reopening rejected source bytes.
            stallRecoveryAttempts = 0
            temporaryRecoveryAttempts = 0
        }
    }

    companion object {
        const val CHANNEL_ID = "music_channel_01"
        const val NOTIFICATION_ID = 888
        private const val FLOATING_LYRICS_NOTIFICATION_ID = 889
        private const val PLAYBACK_SNAPSHOT_DEBOUNCE_MS = 500L
        private const val MAX_SOURCE_RECOVERY_ATTEMPTS = 1
        private const val MAX_TEMPORARY_RECOVERY_ATTEMPTS = 2

        /** A decoder that rejected one rendition gets a few more tries before the track is given up on. */
        private const val MAX_QUALITY_FALLBACK_ATTEMPTS = 3
        /**
         * How many tracks may be preparing at once. One was not enough: preparing the next track cancelled
         * the current one, and the player's own open then cancelled the next one, so neither ever finished
         * ahead of time. Three leaves room for the current track, the next one and the previous one.
         */
        private const val MAX_PREPARATIONS = 3
        private const val TEMPORARY_RECOVERY_DELAY_MS = 1_000L
        private const val STUCK_BUFFERING_TIMEOUT_MS = 30_000
        private const val PLAYBACK_SNAPSHOT_INTERVAL_MS = 5_000L
        private const val FAILURE_PROGRESS_SAMPLE_MS = 500L
        private val NEW_HISTORY_SESSION_REASONS = setOf(
            Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
            Player.MEDIA_ITEM_TRANSITION_REASON_SEEK,
            Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT,
        )
        const val ACTION_CANCEL_SLEEP_TIMER = "com.ljyh.mei.action.CANCEL_SLEEP_TIMER"
        const val ACTION_TOGGLE_PLAYBACK = "com.ljyh.mei.action.TOGGLE_PLAYBACK"
        const val ACTION_PREVIOUS = "com.ljyh.mei.action.PREVIOUS"
        const val ACTION_NEXT = "com.ljyh.mei.action.NEXT"
    }
}

/** Companion devices may control transport without gaining queue-edit or account commands. */
internal fun externalTransportCommands(defaults: Player.Commands): Player.Commands = defaults.buildUpon()
    .addAll(
        Player.COMMAND_PLAY_PAUSE,
        Player.COMMAND_PREPARE,
        Player.COMMAND_STOP,
        Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_PREVIOUS,
        Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        Player.COMMAND_SEEK_TO_NEXT,
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
        Player.COMMAND_SET_MEDIA_ITEM,
    ).build()

internal fun externalQueueSelection(
    player: Player,
    requested: List<MediaItem>,
    startPositionMs: Long,
): MediaSession.MediaItemsWithStartPosition? {
    if (requested.size != 1) return null
    val index = (0 until player.mediaItemCount).firstOrNull {
        player.getMediaItemAt(it).mediaId == requested.single().mediaId
    } ?: return null
    return MediaSession.MediaItemsWithStartPosition(
        List(player.mediaItemCount, player::getMediaItemAt), index, startPositionMs,
    )
}
