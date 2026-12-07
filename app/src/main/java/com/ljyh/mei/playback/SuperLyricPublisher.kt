@file:Suppress("DEPRECATION")

package com.ljyh.mei.playback

import android.annotation.SuppressLint
import android.os.IBinder
import android.os.RemoteException
import androidx.media3.common.Player
import com.hchen.superlyricapi.ISuperLyricManager
import com.hchen.superlyricapi.Publisher
import com.hchen.superlyricapi.SuperLyric
import com.hchen.superlyricapi.SuperLyricData
import com.hchen.superlyricapi.SuperLyricLine
import com.hchen.superlyricapi.SuperLyricWord
import com.hchen.superlyricapi.model.Line
import com.hchen.superlyricapi.model.Lyric
import com.hchen.superlyricapi.model.Word
import io.github.proify.lyricon.lyric.model.Song
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber

/** Shares a full timeline with capable modules and schedules current lines for API 3.4. */
internal class SuperLyricPublisher(private val player: Player, private val scope: CoroutineScope) {
    private var song: Song? = null
    private var album: String? = null
    private var displayTranslation = true
    private var displayRoma = true
    private var document: Lyric? = null
    private val full = SuperLyricTimelinePublication()
    private var serviceBinder: IBinder? = null
    private var lineService: ISuperLyricManager? = null
    private var sentLine = -1
    private var lastLineDocument: Lyric? = null
    private var updateJob: Job? = null
    private var reportedFailure = false

    fun setSong(song: Song?, album: String?, translation: Boolean, roma: Boolean) {
        val current = song?.takeIf { !it.lyrics.isNullOrEmpty() && !it.name.isNullOrBlank() }
        if (this.song == current && this.album == album && displayTranslation == translation && displayRoma == roma) return
        this.song = current
        this.album = album
        displayTranslation = translation
        displayRoma = roma
        document = null
        updateJob?.cancel()
        if (current == null) clearRemote()
    }

    fun syncPlayback() {
        updateJob?.cancel()
        val current = song ?: return
        if (player.playbackState == Player.STATE_ENDED || player.playbackState == Player.STATE_IDLE) {
            // The receiver discards the document at a confirmed stop, even if the queue item stays.
            clearRemote()
            return
        }
        if (player.currentMediaItem?.mediaId != current.id) return
        if (full.published != null && serviceBinder?.isBinderAlive != true) {
            // The SDK reconnects its transport after binder death but does not replay publications.
            full.disconnected()
        }
        if (document != null && full.published === document && document?.duration == player.duration.coerceAtLeast(0L)) return
        updateJob = scope.launch {
            var retryMs = 1_000L
            while (true) {
                val waitMs = try {
                    if (!SuperLyric.isAvailable()) retryMs else {
                        val legacy = legacyLineService()
                        val duration = player.duration.coerceAtLeast(0L)
                        val lyric = document?.takeIf { it.duration == duration } ?: current.toSuperLyric(
                            album, displayTranslation, displayRoma, duration,
                        ).also { document = it } ?: break
                        if (legacy != null) {
                            publishLegacyLine(legacy, lyric) ?: break
                        } else {
                            when (val result = full.publish(SuperLyric.publisher(), lyric)) {
                                Publisher.PublishResult.OK -> break
                                Publisher.PublishResult.SERVICE_UNAVAILABLE,
                                Publisher.PublishResult.REJECTED_TRACK_MISMATCH -> retryMs
                                else -> {
                                    Timber.w("SuperLyricApi publish rejected: %s", result.name)
                                    break
                                }
                            }
                        }
                    }
                } catch (error: Exception) {
                    reportFailure(error)
                    retryMs
                } catch (error: LinkageError) {
                    reportFailure(error)
                    break
                }
                if (!player.isPlaying) break
                delay(waitMs)
                retryMs = (retryMs * 2).coerceAtMost(30_000L)
            }
        }
    }

    private fun legacyLineService(): ISuperLyricManager? {
        if (serviceBinder?.isBinderAlive == true) return lineService
        lineService = null
        lastLineDocument = null
        sentLine = -1
        if (SuperLyric.serverApiVersion() > 0) {
            // Binder identity is optional for the v4 transport. If lookup is unavailable the next
            // playback event republishes, which still restores the document after a service restart.
            serviceBinder = try {
                findServiceBinder("super_lyric.v4")
            } catch (_: ReflectiveOperationException) {
                null
            } catch (_: SecurityException) {
                null
            }
            return null
        }
        // The SDK reports zero for every legacy transport. Its AIDL version query was added in
        // 3.7, whose service already understands full timelines. The old 3.4 stub has no reply.
        val binder = findServiceBinder("super_lyric") ?: return null
        val service = ISuperLyricManager.Stub.asInterface(binder)
        val legacyVersion = try {
            service.serverApiVersion
        } catch (error: RemoteException) {
            if (!binder.isBinderAlive) throw error
            0
        } catch (_: RuntimeException) {
            0
        }
        serviceBinder = binder
        if (legacyVersion >= 37) return null
        return service.also { lineService = it }
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun findServiceBinder(name: String): IBinder? =
        Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, name) as? IBinder

    private fun publishLegacyLine(service: ISuperLyricManager, lyric: Lyric): Long? {
        if (!player.isPlaying) {
            clearRemote()
            return null
        }
        val position = player.currentPosition.coerceAtLeast(0L)
        val index = lyric.indexAt(position)
        if (index < 0) {
            clearRemote()
        } else if (index != sentLine || lastLineDocument !== lyric) {
            if (!service.isPublisherRegistered) service.registerPublisher()
            service.sendLyric(lyric.legacyLineAt(position))
            sentLine = index
            lastLineDocument = lyric
        }
        val next = lyric.lines.getOrNull(index + 1) ?: return null
        return ((next.start - position) / player.playbackParameters.speed.toDouble()).toLong().coerceAtLeast(1L)
    }

    private fun clearRemote() {
        try {
            full.clear(SuperLyric.publisher())
            if (sentLine >= 0) lineService?.sendStop(SuperLyricData())
        } catch (error: Exception) {
            reportFailure(error)
        } catch (error: LinkageError) {
            reportFailure(error)
        } finally {
            sentLine = -1
            lastLineDocument = null
        }
    }

    fun stop() {
        updateJob?.cancel()
        song = null
        document = null
        clearRemote()
        try {
            lineService?.let { if (it.isPublisherRegistered) it.unregisterPublisher() }
        } catch (error: Exception) {
            reportFailure(error)
        } finally {
            lineService = null
            serviceBinder = null
        }
    }

    private fun reportFailure(error: Throwable) {
        if (!reportedFailure) {
            reportedFailure = true
            Timber.w(error, "SuperLyricApi publication failed")
        }
    }
}

internal class SuperLyricTimelinePublication {
    var published: Lyric? = null
        private set

    fun publish(publisher: Publisher, lyric: Lyric): Publisher.PublishResult {
        if (published === lyric) return Publisher.PublishResult.OK
        var result = publisher.publish(lyric)
        if (result == Publisher.PublishResult.PAYLOAD_TOO_LARGE && lyric.lines.any { !it.words.isNullOrEmpty() }) {
            val lines = lyric.lines.map { Line(it.text, it.start, it.end, null, it.translation, it.phonetic) }
            result = publisher.publish(Lyric(lyric.id, lyric.title, lyric.artist, lyric.album, lyric.duration, lines))
        }
        if (result == Publisher.PublishResult.OK) published = lyric
        return result
    }

    fun disconnected() {
        published = null
    }

    fun clear(publisher: Publisher) {
        if (published == null) return
        published = null
        publisher.clear()
    }
}

internal fun Song.toSuperLyric(album: String?, translation: Boolean, roma: Boolean, playbackDuration: Long): Lyric? {
    val id = id?.takeIf { it.isNotBlank() } ?: return null
    val title = name?.takeIf { it.isNotBlank() } ?: return null
    // SystemLyricTimeline has already sorted the lines and clamped absolute word times.
    val lines = lyrics.orEmpty().map { line ->
        Line(
            line.text.orEmpty(), line.begin, line.end,
            line.words?.map { Word(it.text.orEmpty(), it.begin, it.end) },
            line.translation?.takeIf { translation && it.isNotBlank() },
            // The phonetic slot is for a pronunciation; a backing vocal is not one.
            line.roma?.takeIf { roma && it.isNotBlank() },
        )
    }
    if (lines.isEmpty()) return null
    return Lyric(id, title, artist.orEmpty(), album.orEmpty(), playbackDuration.coerceAtLeast(0L), lines)
}

internal fun Lyric.legacyLineAt(positionMs: Long): SuperLyricData? {
    val index = indexAt(positionMs)
    val line = lines.getOrNull(index) ?: return null
    val words = line.words?.map { SuperLyricWord(it.text, it.start, it.end) }?.toTypedArray()
    return SuperLyricData().setTitle(title).setArtist(artist).setAlbum(album)
        .setLyricId(id).setDuration(duration).setCurrentLyricIndex(index).setPosition(positionMs)
        .setLyric(SuperLyricLine(line.text, words, line.start, line.end)).apply {
            line.translation?.let { setTranslation(SuperLyricLine(it, line.start, line.end)) }
            line.phonetic?.let { setSecondary(SuperLyricLine(it, line.start, line.end)) }
        }
}
