package com.ljyh.mei.source.core

import com.ljyh.mei.source.api.AccountRevisionCapability
import com.ljyh.mei.source.api.LikeCapability
import com.ljyh.mei.source.api.SourceCapability
import com.ljyh.mei.source.api.TrackRef
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** The displayed favorite state is shared by all pages using the same source account. */
internal class SourceTrackFavorites(private val router: SourceRouter, scope: CoroutineScope) {
    class Preview(val liked: Boolean)

    data class Snapshot(
        val confirmed: Map<TrackRef, Boolean> = emptyMap(),
        val previews: Map<TrackRef, Preview> = emptyMap(),
        val fresh: Set<TrackRef> = emptySet(),
        val generation: Long = 0,
    ) {
        operator fun get(ref: TrackRef): Boolean? = previews[ref]?.liked ?: confirmed[ref]
    }

    private val mutableState = MutableStateFlow(Snapshot())
    val state = mutableState.asStateFlow()
    private val reads = Mutex()

    init {
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            router.registry.revision.drop(1).collect {
                mutableState.update { Snapshot(generation = it.generation + 1) }
            }
        }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            router.registry.providers.collectLatest { providers ->
                coroutineScope {
                    providers.forEach { provider ->
                        val account = (provider as? AccountRevisionCapability)?.accountRevision ?: return@forEach
                        launch(start = CoroutineStart.UNDISPATCHED) {
                            account.distinctUntilChanged().drop(1).collect {
                                mutableState.update { current ->
                                    Snapshot(
                                        confirmed = current.confirmed.filterKeys { it.providerId != provider.id },
                                        previews = current.previews.filterKeys { it.providerId != provider.id },
                                        fresh = current.fresh.filterTo(mutableSetOf()) { it.providerId != provider.id },
                                        generation = current.generation + 1,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    fun preview(ref: TrackRef, liked: Boolean): Preview {
        val preview = Preview(liked)
        mutableState.update { it.copy(previews = it.previews + (ref to preview)) }
        return preview
    }

    fun confirm(ref: TrackRef, liked: Boolean) {
        mutableState.update { it.copy(confirmed = it.confirmed + (ref to liked), fresh = it.fresh + ref, generation = it.generation + 1) }
    }

    fun invalidate(ref: TrackRef?) {
        mutableState.update {
            it.copy(fresh = if (ref == null) emptySet() else it.fresh - ref, generation = it.generation + 1)
        }
    }

    fun finish(ref: TrackRef, preview: Preview) {
        mutableState.update { if (it.previews[ref] === preview) it.copy(previews = it.previews - ref) else it }
    }

    suspend fun load(refs: Collection<TrackRef>) = reads.withLock {
        val snapshot = state.value
        val groups = refs.asSequence().distinct().filter { it !in snapshot.fresh }.groupBy(TrackRef::providerId)
        for ((providerId, tracks) in groups) {
            val provider = router.registry.provider(providerId) ?: continue
            if (SourceCapability.LIKE !in provider.capabilities || provider !is LikeCapability || !provider.canReadLikes) continue
            for (batch in tracks.chunked(100)) {
                if (state.value.generation != snapshot.generation) return@withLock
                val values = try {
                    router.liked(batch)
                } catch (_: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    break
                } catch (_: Exception) {
                    break
                }
                mutableState.update { current ->
                    if (current.generation != snapshot.generation) current else current.copy(
                        confirmed = current.confirmed + values,
                        fresh = current.fresh + values.keys,
                    )
                }
            }
        }
    }
}
