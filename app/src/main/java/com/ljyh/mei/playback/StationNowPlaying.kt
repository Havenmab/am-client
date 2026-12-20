package com.ljyh.mei.playback

import androidx.core.net.toUri
import androidx.media3.common.Metadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.metadata.id3.PrivFrame
import androidx.media3.extractor.metadata.id3.TextInformationFrame
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.metadata
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.core.SourceRouter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun stationSongIds(value: String): List<String> = value.trimEnd('\u0000').split(',')
    .mapNotNull { pair ->
        pair.substringAfter(':', "").trim().takeIf { (it.toLongOrNull() ?: 0L) > 0L }
    }.distinct().take(3)

/** Keep the same queue entry and HLS source as the programme changes. */
@UnstableApi
internal class StationNowPlaying(
    private val player: StableDeckPlayer,
    private val router: SourceRouter,
    private val scope: CoroutineScope,
) {
    private var fetch: Job? = null
    private data class Update(val title: String?, val artist: String?, val ids: List<String>)
    private var lastUpdate: Update? = null

    fun reset() {
        fetch?.cancel()
        lastUpdate = null
    }

    fun update(metadata: Metadata) {
        val item = player.currentMediaItem ?: return
        val current = item.metadata ?: return
        val station = current.stationStream ?: return
        if (!station.live) return
        val frames = metadata.getEntriesOfType(TextInformationFrame::class.java)
        fun text(id: String) = frames.firstOrNull { it.id == id }?.values?.firstOrNull()?.takeIf { it.isNotBlank() }
        val ids = metadata.getEntriesOfType(PrivFrame::class.java).firstOrNull {
            it.owner == "com.apple.radio.adamid" && it.privateData.size <= 4096
        }?.let { stationSongIds(it.privateData.toString(Charsets.UTF_8)) }.orEmpty()
        val title = text("TIT2")
        val artist = text("TPE1")
        if (title == null && ids.isEmpty()) return
        val update = Update(title, artist, ids)
        if (lastUpdate == update) return
        lastUpdate = update
        fetch?.cancel()
        fun publish(name: String, performer: String, cover: String) {
            if (player.currentMediaItem?.queueEntryId != item.queueEntryId || lastUpdate != update) return
            val next = current.copy(title = name, artists = listOf(MediaMetadata.Artist(0, performer)), coverUrl = cover)
            val media = item.mediaMetadata.buildUpon().setTitle(name).setArtist(performer)
                .setSubtitle(performer).setArtworkUri(cover.toUri()).build()
            player.withInternalQueueUpdate {
                player.replaceMediaItem(player.currentMediaItemIndex, item.buildUpon().setTag(next).setMediaMetadata(media).build())
            }
        }
        val defaultCover = station.artworkUrl.ifBlank { current.coverUrl }
        if (title != null) publish(title, artist ?: station.title, defaultCover)
        if (ids.isEmpty()) return
        fetch = scope.launch {
            try {
                val songs = router.getTracks(ids.map { TrackRef(current.trackRef.providerId, it) })
                val song = songs.firstOrNull() ?: return@launch
                publish(title ?: song.title, artist ?: song.artists.joinToString { it.name },
                    song.artworkUrl.ifBlank { defaultCover })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The timed title is usable even if the catalog does not carry the recording.
            }
        }
    }
}
