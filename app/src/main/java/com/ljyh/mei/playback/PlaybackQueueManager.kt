package com.ljyh.mei.playback

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import com.ljyh.mei.data.model.PLACEHOLDER_URI
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.createPlaceholder
import com.ljyh.mei.data.model.metadata
import com.ljyh.mei.data.model.toMediaItem
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.source.api.AlbumRef
import com.ljyh.mei.source.api.PlaylistRef
import com.ljyh.mei.source.api.TrackRefCodec
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.QueueAutoplayCapability
import com.ljyh.mei.source.api.ProviderInstanceId
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.AccountRevisionCapability
import com.ljyh.mei.source.api.SourceCapability
import com.ljyh.mei.source.api.SourceStatus
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.core.SourceRouter
import com.ljyh.mei.playback.queue.ListQueue
import com.ljyh.mei.playback.queue.Queue
import com.ljyh.mei.playback.queue.PlaylistQueueSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import timber.log.Timber
import kotlin.random.Random

@OptIn(UnstableApi::class)
class PlaybackQueueManager(
    private val player: Player,
    private val scope: CoroutineScope,
    private val sourceRouter: SourceRouter? = null,
    private val shuffleRandom: Random = Random.Default,
) : Player.Listener {

    private val TAG = "QueueManager"
    private val _queueState = MutableStateFlow<QueueState>(QueueState.Idle)
    private val loadingIds = mutableMapOf<String, Long>()
    private val artworkRepairAttempts = object : LinkedHashMap<TrackRef, QueueArtworkRepairKey>(32, .75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<TrackRef, QueueArtworkRepairKey>?) = size > 256
    }
    private var released = false
    private var activeQueueBuildJob: Job? = null
    private var queueBuildGeneration = 0L
    var playlistSource: PlaylistQueueSource? = null
        private set
    private var localShuffleJob: Job? = null
    private val cancelledLocalShuffleJobs = mutableListOf<Job>()
    private var localShuffleGeneration = 0L
    private var localShufflePreviousState: QueueState? = null
    private var queueSelectionJob: Job? = null
    private var queueAutoplayJob: Job? = null
    private var queueAutoplay: QueueAutoplay? = null
    private val _queueAutoplayEntryIds = MutableStateFlow<Set<String>>(emptySet())
    val queueAutoplayEntryIds = _queueAutoplayEntryIds.asStateFlow()
    private val _queueAutoplayEnabled = MutableStateFlow(false)
    val queueAutoplayEnabled = _queueAutoplayEnabled.asStateFlow()

    private val _isShuffleModeEnabled = MutableStateFlow(false)
    val shuffleModeIntent = _isShuffleModeEnabled.asStateFlow()


    init {
        player.addListener(this)
        (player as? StableDeckPlayer)?.onQueueEdited = { replaced ->
            cancelLocalShuffle()
            queueSelectionJob?.cancel()
            detachPaging()
            if (replaced) playlistSource = null
            if (replaced) clearQueueAutoplay()
            else if (_queueAutoplayEnabled.value) scope.launch(Dispatchers.Main) { refillQueueAutoplay() }
        }
        (player as? StableDeckPlayer)?.onQueueItemsAdded = {
            detachPaging()
            cancelLocalShuffle()
            queueSelectionJob?.cancel()
        }
        (player as? StableDeckPlayer)?.onSeekRequested = {
            queueSelectionJob?.cancel()
        }
    }

    fun seekToQueueEntry(entryId: String) {
        queueSelectionJob?.cancel()
        queueSelectionJob = scope.launch(Dispatchers.Main) {
            val index = (0 until player.mediaItemCount).firstOrNull {
                player.getMediaItemAt(it).queueEntryId == entryId
            } ?: return@launch
            val item = player.getMediaItemAt(index)
            val hydrated = hydrateQueueItem(item.mediaId to item) ?: return@launch
            currentCoroutineContext().ensureActive()
            val latestIndex = (0 until player.mediaItemCount).firstOrNull {
                player.getMediaItemAt(it).queueEntryId == entryId
            } ?: return@launch
            val stablePlayer = player as? StableDeckPlayer ?: return@launch
            stablePlayer.withInternalQueueUpdate {
                if (needsMetadataHydration(player.getMediaItemAt(latestIndex))) {
                    player.replaceMediaItem(latestIndex, hydrated)
                }
                player.seekToDefaultPosition(latestIndex)
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.playWhenReady = true
            }
            refillQueueAutoplay()
        }
    }

    fun replaceQueueEntryAndPlay(entryId: String, replacement: MediaItem) {
        queueSelectionJob?.cancel()
        queueSelectionJob = scope.launch(Dispatchers.Main) {
            val index = (0 until player.mediaItemCount).firstOrNull {
                player.getMediaItemAt(it).queueEntryId == entryId
            } ?: return@launch
            val stablePlayer = player as? StableDeckPlayer ?: return@launch
            stablePlayer.withInternalQueueUpdate {
                player.replaceMediaItem(index, replacement.withQueueEntryId(entryId))
                player.seekToDefaultPosition(index)
                if (player.playbackState == Player.STATE_IDLE) player.prepare()
                player.playWhenReady = true
            }
        }
    }

    private fun cancelLocalShuffle() {
        localShuffleGeneration++
        cancelledLocalShuffleJobs.removeAll { it.isCompleted }
        localShuffleJob?.let {
            it.cancel()
            cancelledLocalShuffleJobs += it
        }
        localShuffleJob = null
        localShufflePreviousState?.let { _queueState.value = it }
        localShufflePreviousState = null
        _isShuffleModeEnabled.value = player.shuffleModeEnabled
    }

    private var pageJob: Job? = null

    private var station: StationSource? = null

    private fun detachPaging() {
        station = null
        pageJob?.cancel()
        pageJob = null
        playlistSource = playlistSource?.copy(continuation = null)
    }

    private fun clearQueueAutoplay() {
        queueAutoplayJob?.cancel()
        queueAutoplayJob = null
        queueAutoplay = null
        _queueAutoplayEntryIds.value = emptySet()
        _queueAutoplayEnabled.value = false
    }

    fun setQueueAutoplayEnabled(enabled: Boolean): Boolean {
        if (enabled == _queueAutoplayEnabled.value) return true
        val deck = player as? StableDeckPlayer ?: return false
        if (!enabled) {
            val ids = _queueAutoplayEntryIds.value
            clearQueueAutoplay()
            val order = deck.playbackOrderIndices()
            val current = order.indexOf(deck.currentMediaItemIndex)
            if (current >= 0 && ids.isNotEmpty()) {
                cancelLocalShuffle()
                val pending = order.drop(current + 1).filter { deck.getMediaItemAt(it).queueEntryId in ids }
                deck.withInternalQueueUpdate {
                    pending.sortedDescending().forEach(deck::removeMediaItem)
                }
            }
            return true
        }
        val current = player.currentMediaItem ?: return false
        if (station != null || current.metadata?.isLiveRadio == true) return false
        val providerId = current.metadata?.trackRef?.providerId ?: TrackRefCodec.decode(current.mediaId)?.providerId
            ?: return false
        val capability = sourceRouter?.registry?.provider(providerId) as? QueueAutoplayCapability ?: return false
        queueAutoplay = QueueAutoplay(capability)
        _queueAutoplayEnabled.value = true
        refillQueueAutoplay(initial = true)
        return true
    }

    private fun queueTrackRef(index: Int): TrackRef? {
        val item = player.getMediaItemAt(index)
        return item.metadata?.trackRef ?: TrackRefCodec.decode(item.mediaId)
    }

    private fun refillQueueAutoplay(initial: Boolean = false) {
        val session = queueAutoplay ?: return
        val deck = player as? StableDeckPlayer ?: return
        if (released || queueAutoplayJob?.isActive == true) return
        if (!initial && !needsAutoplayRefill(deck.playbackOrderIndices(), deck.currentMediaItemIndex)) return
        queueAutoplayJob = scope.launch(Dispatchers.Main) {
            try {
                pageJob?.join()
                localShuffleJob?.join()
                if (!initial && !needsAutoplayRefill(deck.playbackOrderIndices(), deck.currentMediaItemIndex)) return@launch
                val added = session.load(
                    seed = { deck.playbackOrderIndices().takeLast(10).mapNotNull(::queueTrackRef) },
                ) { tracks ->
                    localShuffleJob?.join()
                    currentCoroutineContext().ensureActive()
                    val existing = (0 until deck.mediaItemCount).mapNotNull(::queueTrackRef).toSet()
                    val additions = freshStationTracks(tracks, existing).map { it.toMediaMetadata().toMediaItem() }
                    if (additions.isEmpty()) return@load false
                    appendPlaylistPage(deck, additions, autoplay = true)
                    true
                }
                if (!added) Timber.tag(TAG).w("Queue autoplay returned no new tracks")
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                currentCoroutineContext().ensureActive()
                Timber.tag(TAG).w("Queue autoplay unavailable: %s", (error as? SourceException)?.code)
                if (initial) clearQueueAutoplay()
            }
        }
    }

    private fun refillStation() {
        val source = station ?: return
        val registry = sourceRouter?.registry ?: return
        val deck = player as? StableDeckPlayer ?: return
        if (pageJob?.isActive == true || deck.mediaItemCount - deck.currentMediaItemIndex > 2) return
        pageJob = scope.launch(Dispatchers.Main) {
            // Only a bounded refill near the tail. Empty or repeated batches must not spin.
            for (attempt in 0..2) {
                try {
                    if (attempt > 0) kotlinx.coroutines.delay(1000L * attempt)
                    if (station !== source || !source.current(registry)) return@launch
                    val batch = source.next()
                    if (!source.current(registry) || station !== source) return@launch
                    currentCoroutineContext().ensureActive()
                    val recent = (maxOf(0, deck.mediaItemCount - 8) until deck.mediaItemCount)
                        .mapNotNull { deck.getMediaItemAt(it).metadata?.trackRef }.toSet()
                    val additions = freshStationTracks(batch, recent).map { it.toMediaMetadata().toMediaItem() }
                    if (additions.isNotEmpty()) {
                        appendPlaylistPage(deck, additions)
                        return@launch
                    }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    val code = (error as? SourceException)?.code
                    Timber.tag(TAG).w("Station refill failed (%s)", code)
                    if (code != SourceErrorCode.NETWORK && code != SourceErrorCode.TIMEOUT) return@launch
                }
            }
        }
    }

    private fun startPaging() {
        val router = sourceRouter ?: return
        val source = playlistSource ?: return
        val pending = source.continuation ?: return
        val providerId = source.providerId ?: return
        val album = pending.albumId?.let { AlbumRef(providerId, it) }
        val playlist = source.sourcePlaylistId?.let { PlaylistRef(providerId, it) }
        if (playlist == null && album == null) return
        val deck = player as? StableDeckPlayer ?: return
        val prefix = List(deck.mediaItemCount) { index ->
            TrackRefCodec.decode(deck.getMediaItemAt(index).mediaId) ?: return
        }
        val paging = PlaylistPaging(prefix, pending.filter, pending.nextPage)
        pageJob = scope.launch(Dispatchers.Main) {
            val provider = router.registry.playlistOwner(providerId, pending.accountRevision) ?: return@launch
            suspend fun isCurrent(): Boolean {
                val revision = (provider as? AccountRevisionCapability)?.accountRevision?.first()
                currentCoroutineContext().ensureActive()
                return !released && playlistSource === source && revision == pending.accountRevision &&
                    router.registry.provider(providerId) === provider
            }
            try {
                while (true) {
                    val page = paging.fetchNext(::isCurrent) { request ->
                        withContext(Dispatchers.IO) {
                            if (album != null) router.albumTracks(album, request)
                            else router.playlistTracks(checkNotNull(playlist), request)
                        }
                    } ?: break
                    val additions = withContext(Dispatchers.Default) {
                        paging.accept(page).map { it.toMediaMetadata().toMediaItem() }
                    }
                    localShuffleJob?.join()
                    if (!isCurrent()) return@launch
                    if (additions.isNotEmpty()) appendPlaylistPage(deck, additions)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                Timber.tag(TAG).w("Playlist continuation stopped: %s", (error as? SourceException)?.code)
            }
            if (playlistSource === source) playlistSource = source.copy(continuation = null)
        }
    }

    private fun appendPlaylistPage(deck: StableDeckPlayer, additions: List<MediaItem>, autoplay: Boolean = false) {
        val size = deck.mediaItemCount
        val order = deck.playbackOrderIndices()
        val resume = deck.playbackState == Player.STATE_ENDED && deck.playWhenReady &&
            deck.currentMediaItemIndex == order.lastOrNull()
        val extended = when {
            autoplay -> appendAutoplayOrder(order, additions.size)
            deck.shuffleModeEnabled -> extendPlaylistOrder(order, deck.currentMediaItemIndex, additions.size, shuffleRandom)
            else -> null
        }
        deck.withInternalQueueUpdate {
            deck.addMediaItems(additions)
            if (extended != null) deck.setPlaybackOrder(extended)
            if (autoplay) {
                _queueAutoplayEntryIds.value += (size until deck.mediaItemCount).mapNotNull {
                    deck.getMediaItemAt(it).queueEntryId
                }
                Timber.tag(TAG).d("Queue autoplay appended %d tracks at %d, resume=%s", additions.size, size, resume)
            }
            if (resume) {
                deck.seekToDefaultPosition(extended?.get(size) ?: size)
                deck.prepare()
            }
        }
        _queueState.value = QueueState.ItemsAdded(additions.size)
        checkAndLoadMetadata()
    }

    fun restorePlaylistSource(source: PlaylistQueueSource?) {
        cancelLocalShuffle()
        detachPaging()
        playlistSource = source?.takeIf { it.supportsShuffle }
        startPaging()
    }


    override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
        if (shuffleModeEnabled != player.shuffleModeEnabled) return
        // A queue that already committed its own playback order must not be reshuffled again.
        if (shuffleModeEnabled && _isShuffleModeEnabled.value) return
        _isShuffleModeEnabled.value = shuffleModeEnabled
        if (shuffleModeEnabled) requestLocalShuffle() else {
            cancelLocalShuffle()
            refillQueueAutoplay()
        }
    }

    override fun onTimelineChanged(timeline: Timeline, reason: Int) {
        checkAndLoadMetadata()
    }


    private class ShufflePlan(val entries: MutableList<MediaItem>, val order: MutableList<Int>,
        val unavailable: Set<String>, val metadata: MutableMap<String, MediaItem>)


    /** Preserve the frozen pending sequence while rebasing history onto the current local playback. */
    private fun shufflePlanOrder(plan: ShufflePlan, previousOrder: List<String>, previousPrefix: List<String>): List<Int> {
        val protected = protectedPlaybackEntries(previousOrder, previousPrefix)
        if (protected.isEmpty()) return emptyList()
        val protectedEntries = protected.toSet()
        val byEntry = plan.entries.indices.mapNotNull { index -> plan.entries[index].queueEntryId?.let { it to index } }.toMap().toMutableMap()
        val additions = plan.entries.indices.filter { plan.entries[it].queueEntryId == null }.associateBy { plan.entries[it].mediaId }.toMutableMap()
        for (index in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(index)
            if (item.mediaId in plan.unavailable && item.queueEntryId !in protectedEntries && item.metadata?.isLocal != true) continue
            if (!needsMetadataHydration(item)) plan.metadata[item.mediaId] = item
            val entry = item.queueEntryId ?: continue
            val existing = byEntry[entry]
            if (existing != null) plan.entries[existing] = item else {
                val target = additions.remove(item.mediaId) ?: plan.entries.size.also { plan.order += it }
                if (target == plan.entries.size) plan.entries += item else plan.entries[target] = item
                byEntry[entry] = target
            }
        }
        val prefix = protected.mapNotNull { byEntry[it] }
        val prefixSet = prefix.toSet()
        val pending = plan.order.filter { index -> index !in prefixSet &&
            (plan.entries[index].mediaId !in plan.unavailable || plan.entries[index].metadata?.isLocal == true) }
        val ids = _queueAutoplayEntryIds.value
        return prefix + if (ids.isEmpty()) pending else autoplayLast(pending) { plan.entries[it].queueEntryId in ids }
    }

    private suspend fun hydrateShufflePlan(plan: ShufflePlan, previousOrder: List<String>, previousPrefix: List<String>,
        preview: Boolean = false,
        ensureCurrent: suspend () -> Unit): List<Int> {
        val attempted = mutableSetOf<String>()
        var batches = 0
        while (true) {
            ensureCurrent()
            val order = shufflePlanOrder(plan, previousOrder, previousPrefix)
            val currentEntry = player.currentMediaItem?.queueEntryId
            val position = order.indexOfFirst { plan.entries[it].queueEntryId == currentEntry }
            if (position < 0) return emptyList()
            val missing = order.drop(position).take(13).map { plan.entries[it] }.filter {
                needsMetadataHydration(plan.metadata[it.mediaId] ?: it) && it.mediaId !in attempted
            }.mapNotNull { TrackRefCodec.decode(it.mediaId) }.distinct()
            if (missing.isEmpty() || preview && (batches >= 2 || attempted.size >= 30)) return order
            val requested = if (preview) missing.take(30 - attempted.size) else missing
            attempted += requested.map(TrackRefCodec::mediaId)
            batches++
            try {
                val omitted = loadShufflePlanMetadata(plan, requested, ensureCurrent)
                if (preview) moveMissingPreviewEntries(plan, omitted, protectedPlaybackEntries(previousOrder, previousPrefix).toSet())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (preview || error is SourceException && error.code in setOf(SourceErrorCode.AUTH_REQUIRED, SourceErrorCode.AUTH_EXPIRED)) throw error
                ensureCurrent()
                Timber.tag("SourceShuffle").w("Final order metadata unavailable")
            }
        }
    }

    private suspend fun loadShufflePlanMetadata(plan: ShufflePlan, refs: List<TrackRef>,
        ensureCurrent: suspend () -> Unit): Set<String> {
        val tracks = withContext(Dispatchers.IO) { sourceRouter?.getTracks(refs).orEmpty() }
        ensureCurrent()
        val requested = refs.toSet()
        tracks.filter { it.ref in requested }.forEach { track ->
            plan.metadata[TrackRefCodec.mediaId(track.ref)] = track.toMediaMetadata().toMediaItem()
        }
        return refs.map(TrackRefCodec::mediaId).filter { plan.metadata[it]?.let(::isPlayableMediaItem) != true }.toSet()
    }

    private fun moveMissingPreviewEntries(plan: ShufflePlan, omitted: Set<String>, protected: Set<String> = emptySet()) {
        if (omitted.isEmpty()) return
        val moved = plan.order.filter { plan.entries[it].mediaId in omitted && plan.entries[it].queueEntryId !in protected }.toSet()
        val next = plan.order.filterNot { it in moved } + plan.order.filter { it in moved }
        plan.order.clear()
        plan.order += next
    }

    private fun applyShufflePlan(stablePlayer: StableDeckPlayer, plan: ShufflePlan, order: List<Int>): Boolean {
        if (order.isEmpty() || player.mediaItemCount == 0) return false
        val retained = order.mapNotNull { plan.entries[it].queueEntryId }.toSet()
        for (index in player.mediaItemCount - 1 downTo 0) {
            val item = player.getMediaItemAt(index)
            if (item.queueEntryId !in retained && item.mediaId in plan.unavailable && item.metadata?.isLocal != true) player.removeMediaItem(index)
        }
        for (index in 0 until player.mediaItemCount) {
            val item = player.getMediaItemAt(index)
            if (needsMetadataHydration(item)) plan.metadata[item.mediaId]?.let { metadata ->
                player.replaceMediaItem(index, item.queueEntryId?.let(metadata::withQueueEntryId) ?: metadata)
            }
        }
        // Preserve the source list when shuffle is disabled; only the playback order is random.
        val additions = order.filter { plan.entries[it].queueEntryId == null }.sorted()
        val firstAddition = player.mediaItemCount
        if (additions.isNotEmpty()) player.addMediaItems(additions.map { plan.metadata[plan.entries[it].mediaId] ?: plan.entries[it] })
        val indices = (0 until player.mediaItemCount).associateBy { player.getMediaItemAt(it).queueEntryId }
        val additionIndices = additions.withIndex().associate { it.value to firstAddition + it.index }
        stablePlayer.setPlaybackOrder(order.mapNotNull { additionIndices[it] ?: indices[plan.entries[it].queueEntryId] })
        _isShuffleModeEnabled.value = true
        player.shuffleModeEnabled = true
        return true
    }

    /** Linear positions before the current track do not prove that those entries were played. */
    private fun currentShuffleOrderEntries(): List<String> = if (player.shuffleModeEnabled) {
        player.playbackOrderIndices().mapNotNull { player.getMediaItemAt(it).queueEntryId }
    } else emptyList()

    private fun protectedPlaybackEntries(order: List<String>, previousPrefix: List<String> = emptyList()): List<String> {
        val current = player.currentMediaItem?.queueEntryId ?: return emptyList()
        if (order.isEmpty()) {
            if (current in _queueAutoplayEntryIds.value) {
                return (0..player.currentMediaItemIndex).mapNotNull { player.getMediaItemAt(it).queueEntryId }
            }
            return listOf(current)
        }
        val position = order.indexOf(current)
        if (position < 0) return (previousPrefix + current).distinct()
        return order.take(position + 1)
    }


    @OptIn(UnstableApi::class)
    fun playQueue(
        queue: Queue,
        startInShuffleMode: Boolean = false,
        playWhenReady: Boolean = true,
        repeatMode: Int = Player.REPEAT_MODE_ALL,
        randomStart: Boolean = false,
        onQueueReady: () -> Unit = {},
    ): Job {
        cancelLocalShuffle()
        queueSelectionJob?.cancel()
        activeQueueBuildJob?.cancel()
        val generation = ++queueBuildGeneration
        val build = scope.launch(Dispatchers.Main) {
            val previousState = _queueState.value
            try {
                if (generation != queueBuildGeneration) return@launch
                _queueState.value = QueueState.Loading(queue.title ?: "加载中")

                val status = queue.getInitialStatus()
                val allIds = status.ids

                if (allIds.isEmpty()) {
                    _queueState.value = QueueState.Empty
                    return@launch
                }

                val startIndex = if (startInShuffleMode && randomStart) shuffleRandom.nextInt(allIds.size) else status.mediaItemIndex
                if (startIndex !in allIds.indices) {
                    _queueState.value = QueueState.Error("播放位置无效")
                    return@launch
                }

                val initialOrder = if (startInShuffleMode) {
                    listOf(startIndex) + allIds.indices.filterNot { it == startIndex }.shuffled(shuffleRandom)
                } else emptyList()

                // The selected item must be hydrated before prepare(). A placeholder can fail
                // immediately in the player, and MusicService handles that failure by seeking
                // to the next item (which is random when shuffle is enabled).
                val selectedItem = hydrateQueueItem(allIds[startIndex])
                if (selectedItem == null) {
                    Timber.tag(TAG).e("Unable to hydrate selected item %s", allIds[startIndex].first)
                    if (generation == queueBuildGeneration) {
                        _queueState.value = QueueState.Error("当前歌曲加载失败")
                    }
                    return@launch
                }

                currentCoroutineContext().ensureActive()
                if (generation != queueBuildGeneration) return@launch

                val mediaItems = allIds.mapIndexed { index, item ->
                    val cached = when {
                        index == startIndex -> selectedItem
                        item.second != null -> item.second
                        else -> null
                    }
                    cached ?: createPlaceholder(item.first)
                }

                val stationSource = (queue as? ListQueue)?.stationSource
                if (stationSource != null && (sourceRouter == null || !stationSource.current(sourceRouter.registry))) {
                    _queueState.value = previousState
                    return@launch
                }
                currentCoroutineContext().ensureActive()
                if (generation != queueBuildGeneration) return@launch
                detachPaging()
                onQueueReady()
                // 2. 停止并重置
                player.stop()
                player.clearMediaItems()

                // 强制先关闭随机模式 必须先关掉，才能保证 setMediaItems 里的 index 是线性的、准确的
                player.shuffleModeEnabled = false
                _isShuffleModeEnabled.value = false

                // 设置列表并直接跳转 此时 shuffle 是 false，所以 status.mediaItemIndex 绝对对应 list 里的第 N 个
                val startPosition = if (selectedItem.metadata?.isLiveRadio == true) C.TIME_UNSET else status.position.toLong()
                player.setMediaItems(mediaItems, startIndex, startPosition)
                station = stationSource?.takeIf { selectedItem.metadata?.stationStream == null }
                playlistSource = queue.playlistSource

                player.repeatMode = repeatMode
                player.prepare()

                // 如果需要，再开启随机 此时当前播放的歌曲已经定下来了，ExoPlayer 只会打乱"后面"的歌
                if (startInShuffleMode) {
                    _isShuffleModeEnabled.value = true
                    (player as? StableDeckPlayer)?.setPlaybackOrder(initialOrder)
                    player.shuffleModeEnabled = true
                }

                player.playWhenReady = playWhenReady
                startPaging()
                refillStation()

                _queueState.value = QueueState.Playing(queue.title ?: "播放列表", allIds.size)

                // 6. 触发懒加载
                // 因为当前歌曲已经是 RealItem 了，这个方法会自动跳过当前歌曲，去加载下一首
                checkAndLoadMetadata()

            } catch (e: CancellationException) {
                if (generation == queueBuildGeneration) {
                    _queueState.value = previousState
                }
                throw e
            } catch (e: Exception) {
                if (generation != queueBuildGeneration) return@launch
                Timber.tag(TAG).e(e, "playQueue Error")
                _isShuffleModeEnabled.value = player.shuffleModeEnabled
                _queueState.value = QueueState.Error(e.message ?: "播放错误")
            } finally {
                if (generation == queueBuildGeneration) {
                    activeQueueBuildJob = null
                }
            }
        }
        activeQueueBuildJob = build
        return build
    }

    override fun onPlaybackStateChanged(playbackState: Int) {
        if (playbackState == Player.STATE_ENDED && player.playWhenReady) refillStation()
        if (playbackState == Player.STATE_ENDED && player.playWhenReady) refillQueueAutoplay()
        if (playbackState == Player.STATE_IDLE && player.playerError != null) {
            _queueState.value = QueueState.Error(player.playerError?.message ?: "播放错误")
        }
    }


    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
        if (mediaItem == null) return
        refillStation()
        refillQueueAutoplay()
        // 基础元数据加载逻辑
        checkAndLoadMetadata()
    }

    fun setShuffleModeEnabled(enabled: Boolean) {
        scope.launch(Dispatchers.Main) {
            if (!enabled) {
                cancelLocalShuffle()
                _isShuffleModeEnabled.value = false
                player.shuffleModeEnabled = false
            } else {
                requestLocalShuffle()
            }
        }
    }

    /** The old queue keeps playing until the complete shuffle order is ready for one commit. */
    private fun requestLocalShuffle(previousOrder: List<String>? = null, previousPrefix: List<String>? = null) {
        if (released || localShuffleJob?.isActive == true) return
        val orderBeforeRequest = previousOrder ?: currentShuffleOrderEntries()
        val prefixBeforeRequest = previousPrefix ?: protectedPlaybackEntries(orderBeforeRequest)
        val stablePlayer = player as? StableDeckPlayer
        if (stablePlayer == null) {
            _isShuffleModeEnabled.value = true
            player.shuffleModeEnabled = true
            return
        }
        val cancelledLoads = cancelledLocalShuffleJobs.toList()
        val generation = ++localShuffleGeneration
        val buildGeneration = queueBuildGeneration
        localShufflePreviousState = _queueState.value
        _isShuffleModeEnabled.value = true
        localShuffleJob = scope.launch(Dispatchers.Main, start = CoroutineStart.LAZY) {
            try {
                _queueState.value = QueueState.Loading("加载中")
                cancelledLoads.forEach { it.join() }
                cancelledLocalShuffleJobs.removeAll { it.isCompleted }
                currentCoroutineContext().ensureActive()
                if (released || generation != localShuffleGeneration || buildGeneration != queueBuildGeneration) return@launch
                applyLocalShuffle(stablePlayer, orderBeforeRequest, prefixBeforeRequest) {
                    currentCoroutineContext().ensureActive()
                    if (released || generation != localShuffleGeneration || buildGeneration != queueBuildGeneration) {
                        throw CancellationException("Local shuffle changed")
                    }
                }
                _queueState.value = QueueState.Playing("播放列表", player.mediaItemCount)
                checkAndLoadMetadata()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (generation == localShuffleGeneration && buildGeneration == queueBuildGeneration) {
                    Timber.tag(TAG).w(error, "Complete shuffle queue unavailable")
                    _queueState.value = QueueState.Error("完整歌单加载失败")
                }
            } finally {
                if (generation == localShuffleGeneration) {
                    localShuffleJob = null
                    localShufflePreviousState = null
                    _isShuffleModeEnabled.value = player.shuffleModeEnabled
                }
            }
        }
        localShuffleJob?.start()
    }

    private suspend fun applyLocalShuffle(stablePlayer: StableDeckPlayer, orderBeforeRequest: List<String>,
        prefixBeforeRequest: List<String>, ensureCurrent: suspend () -> Unit): Boolean {
        val currentCount = player.mediaItemCount
        if (currentCount == 0) return false
        val protectedEntries = protectedPlaybackEntries(orderBeforeRequest, prefixBeforeRequest)
        if (protectedEntries.isEmpty()) return false
        val entries = (0 until currentCount).map { player.getMediaItemAt(it) }.toMutableList()
        val indexByEntry = entries.indices.associateBy { entries[it].queueEntryId }
        val prefix = protectedEntries.mapNotNull { indexByEntry[it] }
        val protected = prefix.toSet()
        val pending = entries.indices.filterNot { it in protected }
        val ids = _queueAutoplayEntryIds.value
        val (autoplay, playlist) = pending.partition { entries[it].queueEntryId in ids }
        val order = prefix + playlist.shuffled(shuffleRandom) + autoplay
        val metadata = entries.filterNot(::needsMetadataHydration).associateBy(MediaItem::mediaId).toMutableMap()
        val plan = ShufflePlan(entries, order.toMutableList(), emptySet(), metadata)
        val finalOrder = hydrateShufflePlan(plan, orderBeforeRequest, prefixBeforeRequest, preview = true, ensureCurrent = ensureCurrent)
        val applied = stablePlayer.withInternalQueueUpdate { applyShufflePlan(stablePlayer, plan, finalOrder) }
        if (!applied) return false
        refillQueueAutoplay()
        _queueState.value = QueueState.Playing("播放列表", player.mediaItemCount)
        return true
    }



    private fun checkAndLoadMetadata(windowSize: Int = 12) {
        scope.launch(Dispatchers.Main) {
            // 基础状态检查 确保线程存活且列表不为空
            if (released || player.mediaItemCount == 0) return@launch

            val timeline = player.currentTimeline
            if (timeline.isEmpty) return@launch
            if (!player.applicationLooper.thread.isAlive) return@launch

            val currentIndex = player.currentMediaItemIndex
            if (currentIndex !in 0 until player.mediaItemCount) return@launch
            val indicesToCheck = mutableSetOf<Int>()
            indicesToCheck.add(currentIndex)

            // 计算窗口索引 必须在获取到 INDEX_UNSET 时立即 break，不能把 -1 传给下一次调用

            // 向后找 (Next)
            var next = currentIndex
            for (i in 0 until windowSize) {
                // 如果当前已经是最后一个，next 会变成 INDEX_UNSET (-1)
                if (next == C.INDEX_UNSET) break

                next =
                    timeline.getNextWindowIndex(next, player.repeatMode, player.shuffleModeEnabled)
                if (next != C.INDEX_UNSET) {
                    indicesToCheck.add(next)
                }
            }

            // 向前找 (Previous)
            var prev = currentIndex
            for (i in 0 until windowSize) {
                // 如果当前已经是第一个，prev 会变成 INDEX_UNSET (-1)
                if (prev == C.INDEX_UNSET) break

                prev = timeline.getPreviousWindowIndex(
                    prev,
                    player.repeatMode,
                    player.shuffleModeEnabled
                )
                if (prev != C.INDEX_UNSET) {
                    indicesToCheck.add(prev)
                }
            }

            loadMetadataForIndices(indicesToCheck)
        }
    }

    /** Visible rows identify queue entries, not raw indices or decorative section headers. */
    fun loadMetadataForQueueEntries(entryIds: List<String>): Job {
        val requestedEntries = entryIds.toSet()
        return scope.launch(Dispatchers.Main) {
            if (released || requestedEntries.isEmpty()) return@launch
            loadMetadataForIndices((0 until player.mediaItemCount).filter { index ->
                player.getMediaItemAt(index).queueEntryId in requestedEntries
            })
        }
    }

    private suspend fun loadMetadataForIndices(indices: Collection<Int>) {
        if (released) return
        val generation = queueBuildGeneration
        val ids = mutableListOf<String>()
        val artworkRepairs = mutableMapOf<String, QueueArtworkRepairKey>()
        var completedArtworkIds = emptySet<String>()
        try {
            for (index in indices) {
                if (index !in 0 until player.mediaItemCount) continue
                val item = player.getMediaItemAt(index)
                if (loadingIds[item.mediaId] == generation) continue
                if (!needsMetadataHydration(item)) {
                    val repair = artworkRepairKey(item) ?: continue
                    if (artworkRepairAttempts[repair.ref] == repair) continue
                    artworkRepairs[item.mediaId] = repair
                    artworkRepairAttempts[repair.ref] = repair
                }
                if (released || generation != queueBuildGeneration) return
                loadingIds[item.mediaId] = generation
                ids += item.mediaId
            }
            if (ids.isEmpty()) return
            val loadedById = loadSongDetails(ids).associateBy(MediaItem::mediaId)
            val currentArtworkRepairs = artworkRepairs.filterValues { artworkRepairOwnerIsCurrent(it) }
            currentCoroutineContext().ensureActive()
            if (released || generation != queueBuildGeneration) return
            completedArtworkIds = currentArtworkRepairs.keys.filter { loadedById[it]?.metadata != null }.toSet()

            // Reordering can happen while the request runs. Match current IDs and resolve
            // duplicate occurrences together, preserving each entry's independent identity.
            for (index in 0 until player.mediaItemCount) {
                val currentItem = player.getMediaItemAt(index)
                val loaded = loadedById[currentItem.mediaId] ?: continue
                if (needsMetadataHydration(currentItem)) {
                    val entryId = currentItem.queueEntryId
                    player.replaceMediaItem(index, if (entryId == null) loaded else loaded.withQueueEntryId(entryId))
                } else {
                    val repair = currentArtworkRepairs[currentItem.mediaId] ?: continue
                    val metadata = currentItem.metadata ?: continue
                    if (metadata.trackRef != repair.ref || metadata.coverUrl != repair.artwork) continue
                    val updated = repairQueueArtworkMetadata(metadata, loaded.metadata ?: continue)
                    if (updated === metadata) continue
                    player.replaceMediaItem(index, currentItem.buildUpon().setTag(updated).setMediaMetadata(
                        currentItem.mediaMetadata.buildUpon().setArtworkUri(loaded.mediaMetadata.artworkUri).build(),
                    ).build())
                }
            }
        } finally {
            // Partial responses must remain retryable. A stale request must not clear a
            // newer queue's in-flight request for the same song.
            ids.forEach { if (loadingIds[it] == generation) loadingIds.remove(it) }
            artworkRepairs.forEach { (id, repair) ->
                if (id !in completedArtworkIds && artworkRepairAttempts[repair.ref] == repair) artworkRepairAttempts.remove(repair.ref)
            }
        }
    }

    private suspend fun artworkRepairKey(item: MediaItem): QueueArtworkRepairKey? {
        val metadata = item.metadata ?: return null
        if (metadata.isLocal || metadata.isPodcast || metadata.stationStream != null || metadata.trackRef.providerId == ProviderIds.LOCAL) return null
        val registry = sourceRouter?.registry ?: return null
        registry.awaitInitialized()
        val provider = registry.provider(metadata.trackRef.providerId) ?: return null
        if (provider.status != SourceStatus.READY || SourceCapability.TRACK !in provider.capabilities) return null
        val revision = (provider as? AccountRevisionCapability)?.accountRevision?.first()
        val key = QueueArtworkRepairKey(metadata.trackRef, metadata.coverUrl, provider.instanceId, provider.version, revision)
        if (artworkRepairAttempts[key.ref] == key) return null
        if (metadata.coverUrl.isNotBlank()) return null
        return key.takeIf { artworkRepairOwnerIsCurrent(it) }
    }

    private suspend fun artworkRepairOwnerIsCurrent(key: QueueArtworkRepairKey): Boolean {
        val provider = sourceRouter?.registry?.provider(key.ref.providerId) ?: return false
        return provider.status == SourceStatus.READY && provider.instanceId == key.instanceId && provider.version == key.version &&
            (provider as? AccountRevisionCapability)?.accountRevision?.first() == key.accountRevision
    }

    /**
     * 添加到队列末尾
     */
    fun addToQueue(items: List<MediaItem>) {
        scope.launch(Dispatchers.Main) {
            val ids = _queueAutoplayEntryIds.value
            val order = player.playbackOrderIndices()
            val current = order.indexOf(player.currentMediaItemIndex)
            val boundary = if (ids.isEmpty()) order.size else order.indices.firstOrNull {
                it > current && player.getMediaItemAt(order[it]).queueEntryId in ids
            } ?: order.size
            insertQueueItems(items, order, boundary, order.getOrNull(boundary) ?: order.size)
        }
    }

    /**
     * 在下一首播放 (插队)
     */
    fun playNext(items: List<MediaItem>) {
        scope.launch(Dispatchers.Main) {
            val order = player.playbackOrderIndices()
            val position = order.indexOf(player.currentMediaItemIndex) + 1
            val index = if (order.isEmpty()) 0 else player.currentMediaItemIndex + 1
            insertQueueItems(items, order, position, index)
        }
    }

    private fun insertQueueItems(items: List<MediaItem>, order: List<Int>, position: Int, index: Int) {
        player.addMediaItems(index, items)
        val remapped = order.map { if (it >= index) it + items.size else it }.toMutableList()
        remapped.addAll(position, (index until index + items.size).toList())
        (player as? StableDeckPlayer)?.setPlaybackOrder(remapped)
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
    }

    private suspend fun loadSongDetails(ids: List<String>): List<MediaItem> {
        return withContext(Dispatchers.IO) {
            try {
                ids.mapNotNull { id -> TrackRefCodec.decode(id) }
                    .groupBy { it.providerId }.values.flatMap { refs ->
                    try { sourceRouter?.getTracks(refs).orEmpty().map { it.toMediaMetadata().toMediaItem() } }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: SourceException) { emptyList() }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Timber.tag(TAG).e(e, "Failed to load song details")
                emptyList()
            }
        }
    }

    /**
     * Resolve a queue entry used as the current item before the player is prepared.
     * Playable entries start immediately; the metadata window repairs missing artwork
     * in the background. Unresolved entries reuse the same catalog request.
     */
    private suspend fun hydrateQueueItem(item: Pair<String, MediaItem?>): MediaItem? {
        val existing = item.second
        if (existing != null && isPlayableMediaItem(existing)) return existing

        return loadSongDetails(listOf(item.first))
            .firstOrNull { it.mediaId == item.first }
    }

    fun release() {
        released = true
        cancelActiveQueueBuild()
        (player as? StableDeckPlayer)?.onQueueEdited = null
        (player as? StableDeckPlayer)?.onQueueItemsAdded = null
        (player as? StableDeckPlayer)?.onSeekRequested = null
        player.removeListener(this)
        loadingIds.clear()
        artworkRepairAttempts.clear()
        queueAutoplayJob?.cancel()
        // 不要 cancel scope，因为它是由外部 Service 传进来的
    }

    private fun cancelActiveQueueBuild(clearPlaylistSource: Boolean = true) {
        cancelLocalShuffle()
        queueSelectionJob?.cancel()
        detachPaging()
        if (clearPlaylistSource) playlistSource = null
        activeQueueBuildJob?.cancel()
        activeQueueBuildJob = null
        queueBuildGeneration++
    }


    sealed class QueueState {
        object Idle : QueueState()
        data class Loading(val queueName: String) : QueueState()
        data class Playing(val queueName: String, val itemCount: Int) : QueueState()
        data class ItemsAdded(val count: Int) : QueueState()
        data class Error(val message: String) : QueueState()
        object Completed : QueueState()
        object Empty : QueueState()
    }
}



internal fun isPlaceholderMediaItem(item: MediaItem): Boolean =
    item.localConfiguration?.uri?.toString() == PLACEHOLDER_URI

internal fun isPlayableMediaItem(item: MediaItem): Boolean =
    item.localConfiguration != null && !isPlaceholderMediaItem(item)

private fun needsMetadataHydration(item: MediaItem): Boolean =
    !isPlayableMediaItem(item)

private data class QueueArtworkRepairKey(
    val ref: TrackRef,
    val artwork: String,
    val instanceId: ProviderInstanceId,
    val version: String,
    val accountRevision: String?,
)

internal fun repairQueueArtworkMetadata(existing: MediaMetadata, refreshed: MediaMetadata): MediaMetadata =
    if (existing.isLocal || existing.isPodcast || existing.trackRef != refreshed.trackRef ||
        refreshed.coverUrl.isBlank() || existing.coverUrl == refreshed.coverUrl) existing
    else existing.copy(coverUrl = refreshed.coverUrl)

