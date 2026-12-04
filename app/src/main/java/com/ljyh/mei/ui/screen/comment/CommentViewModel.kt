package com.ljyh.mei.ui.screen.comment

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.ljyh.mei.data.model.api.CommentResourceType
import com.ljyh.mei.data.model.api.CommentSortType
import com.ljyh.mei.source.shared.OnlineComment as CommentX
import com.ljyh.mei.source.shared.OnlineComment as FComment
import com.ljyh.mei.data.network.Resource
import com.ljyh.mei.source.shared.SharedOnlineRepository
import com.ljyh.mei.source.shared.SharedOnlineSession
import com.ljyh.mei.source.shared.guard
import com.ljyh.mei.source.api.SourceException
import kotlinx.coroutines.CancellationException
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

internal fun commentRouteType(contentType: String?): CommentResourceType? = when (contentType) {
    null, "track" -> CommentResourceType.SONG
    "album" -> CommentResourceType.ALBUM
    "playlist" -> CommentResourceType.PLAYLIST
    else -> null
}

internal data class CommentTarget(val id: String, val type: CommentResourceType)
private data class CommentThread(val target: CommentTarget, val repository: SharedOnlineSession)

/** Rebinding after login keeps the original music provider, including on legacy routes without providerId. */
internal class CommentSessions<T : Any>(initialProviderId: String?, private val open: (String?) -> T) {
    var providerId = initialProviderId
        private set
    var current = open(providerId)
        private set

    fun confirm(session: T, owner: String): Boolean {
        if (session !== current || providerId != null && providerId != owner) return false
        providerId = owner
        return true
    }

    fun retire(session: T): Boolean {
        if (session !== current) return false
        current = open(providerId)
        return true
    }
}

data class CommentReplyTarget(
    val commentId: String,
    val parentCommentId: String,
    val nickname: String,
    val content: String,
)

data class CommentLikeState(val liked: Boolean, val count: Int) {
    fun toggled() = CommentLikeState(!liked, (count + if (liked) -1 else 1).coerceAtLeast(0))
}

data class CommentComposerState(
    val draft: String = "",
    val replyTarget: CommentReplyTarget? = null,
    val isSending: Boolean = false,
    val error: String? = null,
) {
    val canSend: Boolean get() = draft.isNotBlank() && !isSending
}

sealed interface CommentEvent {
    data object Published : CommentEvent
    data class LikeFailed(val message: String) : CommentEvent
}

@HiltViewModel
class CommentViewModel @Inject constructor(
    onlineRepository: SharedOnlineRepository,
    savedStateHandle: androidx.lifecycle.SavedStateHandle,
) : ViewModel() {
    private val sessions = CommentSessions(savedStateHandle.get<String>("providerId")) { owner ->
        onlineRepository.screen("comments", owner)
    }
    private var watched: SharedOnlineSession? = null
    private var requestedTarget: CommentTarget? = null
    private var openAttempt = 0
    private val _signedInUserId = MutableStateFlow<String?>(null)
    val signedInUserId: StateFlow<String?> = _signedInUserId
    private val _providerId = MutableStateFlow<String?>(savedStateHandle["providerId"])
    val providerId: StateFlow<String?> = _providerId
    private val thread = MutableStateFlow<CommentThread?>(null)
    private var accountId: String? = null
    private var contextVersion = 0
    private var publishJob: Job? = null
    private var floorJob: Job? = null
    private val likeJobs = mutableMapOf<String, Job>()
    private val refreshVersion = MutableStateFlow(0)
    private val _sortType = MutableStateFlow(CommentSortType.RECOMMEND)
    val sortType: StateFlow<CommentSortType> = _sortType
    private val _total = MutableStateFlow(0)
    val total: StateFlow<Int> = _total
    private val _composer = MutableStateFlow(CommentComposerState())
    val composer: StateFlow<CommentComposerState> = _composer
    private val _likes = MutableStateFlow<Map<String, CommentLikeState>>(emptyMap())
    val likes: StateFlow<Map<String, CommentLikeState>> = _likes
    private val _pendingLikes = MutableStateFlow<Set<String>>(emptySet())
    val pendingLikes: StateFlow<Set<String>> = _pendingLikes
    private val eventChannel = Channel<Pair<Int, CommentEvent>>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow().mapNotNull { (version, event) -> event.takeIf { version == contextVersion } }

    val pagingData: Flow<PagingData<CommentX>> = combine(
        thread, _sortType, refreshVersion,
    ) { active, sort, version -> Triple(active, sort, version) }
        .flatMapLatest { (active, sort, refresh) ->
            if (active == null) return@flatMapLatest if (refresh == 0) emptyFlow() else flowOf(PagingData.empty<CommentX>())
            val (resource, repository) = active
            val version = contextVersion
            Pager(
                config = PagingConfig(pageSize = 20, initialLoadSize = 20, enablePlaceholders = false),
                pagingSourceFactory = {
                    CommentPagingSource(
                        sortType = sort,
                        loadPage = { pageNo, pageSize, cursor ->
                            repository.getComment(resource.id, resource.type, sortType = sort, pageNo = pageNo, pageSize = pageSize, cursor = cursor)
                        },
                        onTotalReceived = { if (version == contextVersion) _total.value = it },
                    )
                },
            ).flow
        }.cachedIn(viewModelScope)

    internal suspend fun openContext(resource: CommentTarget) {
        requestedTarget = resource
        val attempt = ++openAttempt
        val repository = sessions.current
        val accountId = try {
            val source = repository.features()
            if (!sessions.confirm(repository, source.providerId)) return
            _providerId.value = source.providerId
            if (watched !== repository) {
                watched = repository
                source.guard(viewModelScope) {
                    if (sessions.retire(repository)) {
                        watched = null
                        setContext(null, null)
                        viewModelScope.launch { requestedTarget?.let { openContext(it) } }
                    }
                }
            }
            val id = repository.accountProfileRecord().id
            source.ensureCurrent()
            id
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: SourceException) {
            null
        }
        if (attempt == openAttempt && repository === sessions.current) {
            setContext(CommentThread(resource, repository), accountId)
        }
    }

    private fun setContext(active: CommentThread?, signedInUserId: String?) {
        if (thread.value == active && accountId == signedInUserId) return
        contextVersion++
        publishJob?.cancel()
        floorJob?.cancel()
        likeJobs.values.forEach { it.cancel() }
        likeJobs.clear()
        _composer.value = CommentComposerState()
        _likes.value = emptyMap()
        _pendingLikes.value = emptySet()
        _expandedCommentId.value = null
        _expandedFloorCount.value = 0
        _floorComments.value = Resource.Loading
        _total.value = 0
        accountId = signedInUserId
        _signedInUserId.value = signedInUserId
        thread.value = active
        refreshVersion.value++
    }

    fun setSortType(type: CommentSortType) { _sortType.value = type }

    fun updateDraft(draft: String) {
        if (!_composer.value.isSending) _composer.update { it.copy(draft = draft, error = null) }
    }

    fun replyTo(target: CommentReplyTarget) {
        if (accountId == null || _composer.value.isSending) return
        _composer.update { it.copy(replyTarget = target, error = null) }
    }

    fun cancelReply() {
        if (!_composer.value.isSending) _composer.update { it.copy(replyTarget = null, error = null) }
    }

    fun publish() {
        val state = _composer.value
        if (accountId == null || !state.canSend) return
        val version = contextVersion
        val (resource, repository) = thread.value ?: return
        _composer.value = state.copy(isSending = true, error = null)
        publishJob = viewModelScope.launch {
            val result = repository.publishComment(
                resource.id,
                state.draft,
                state.replyTarget?.commentId,
                resource.type,
            )
            if (version != contextVersion) return@launch
            when (result) {
                is Resource.Success -> {
                    _composer.value = CommentComposerState()
                    if (state.replyTarget == null) _sortType.value = CommentSortType.TIME
                    refreshVersion.value++
                    state.replyTarget?.let { target ->
                        _expandedCommentId.value = target.parentCommentId
                        val count = (_expandedFloorCount.value + 1).coerceAtLeast(20)
                        _expandedFloorCount.value = count
                        loadFloorComments(target.parentCommentId, count)
                    }
                    eventChannel.send(version to CommentEvent.Published)
                }
                is Resource.Error -> _composer.update { it.copy(isSending = false, error = result.message) }
                Resource.Loading -> _composer.update { it.copy(isSending = false) }
            }
        }
    }

    fun toggleLike(commentId: String, liked: Boolean, count: Int) {
        if (accountId == null || commentId in _pendingLikes.value) return
        val version = contextVersion
        val (resource, repository) = thread.value ?: return
        val previous = _likes.value[commentId] ?: CommentLikeState(liked, count)
        val next = previous.toggled()
        _pendingLikes.update { it + commentId }
        likeJobs[commentId] = viewModelScope.launch {
            val result = repository.setCommentLiked(resource.id, commentId, next.liked, resource.type)
            if (version != contextVersion) return@launch
            _pendingLikes.update { it - commentId }
            likeJobs.remove(commentId)
            when (result) {
                is Resource.Success -> _likes.update { it + (commentId to next) }
                is Resource.Error -> eventChannel.send(version to CommentEvent.LikeFailed(result.message))
                Resource.Loading -> Unit
            }
        }
    }

    private val _floorComments = MutableStateFlow<Resource<List<FComment>>>(Resource.Loading)
    val floorComments: StateFlow<Resource<List<FComment>>> = _floorComments
    private val _expandedCommentId = MutableStateFlow<String?>(null)
    val expandedCommentId: StateFlow<String?> = _expandedCommentId
    private val _expandedFloorCount = MutableStateFlow(0)
    val expandedFloorCount: StateFlow<Int> = _expandedFloorCount

    fun toggleFloorComments(commentId: String, floorCount: Int) {
        floorJob?.cancel()
        if (_expandedCommentId.value == commentId) {
            _expandedCommentId.value = null
            _expandedFloorCount.value = 0
            return
        }
        _expandedCommentId.value = commentId
        _expandedFloorCount.value = floorCount
        loadFloorComments(commentId, floorCount)
    }

    fun retryFloorComments() {
        _expandedCommentId.value?.let { loadFloorComments(it, _expandedFloorCount.value) }
    }

    private fun loadFloorComments(parentCommentId: String, limit: Int) {
        floorJob?.cancel()
        val version = contextVersion
        val (resource, repository) = thread.value ?: return
        floorJob = viewModelScope.launch {
            _floorComments.value = Resource.Loading
            val result = repository.getFloorComment(
                parentCommentId = parentCommentId,
                id = resource.id,
                resourceType = resource.type,
                limit = limit.coerceAtLeast(20),
            )
            if (version != contextVersion || _expandedCommentId.value != parentCommentId) return@launch
            _floorComments.value = when (result) {
                is Resource.Success -> Resource.Success(result.data.comments)
                is Resource.Error -> Resource.Error(result.message)
                Resource.Loading -> Resource.Loading
            }
        }
    }
}
