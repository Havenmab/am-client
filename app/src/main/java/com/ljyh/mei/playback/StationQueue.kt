package com.ljyh.mei.playback

import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.data.model.toMediaItem
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.playback.queue.ListQueue
import com.ljyh.mei.source.api.AccountRevisionCapability
import com.ljyh.mei.source.api.MusicProvider
import com.ljyh.mei.source.api.SourceFeedCard
import com.ljyh.mei.source.api.SourceFeedTarget
import com.ljyh.mei.source.api.StationCapability
import com.ljyh.mei.source.api.StationPlayback
import com.ljyh.mei.source.api.Track
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.core.ProviderRegistry
import kotlinx.coroutines.flow.first

class StationSource internal constructor(
    private val stationId: String,
    private val owner: MusicProvider,
    private val revision: String?,
) {
    private val version = owner.version
    private val station = requireNotNull(owner as? StationCapability)

    suspend fun current(registry: ProviderRegistry): Boolean =
        (owner as? AccountRevisionCapability)?.accountRevision?.first() == revision &&
            registry.provider(owner.id) === owner && owner.version == version

    suspend fun next(): List<Track> = station.nextStationTracks(stationId)
}

internal fun freshStationTracks(tracks: List<Track>, recent: Set<TrackRef>): List<Track> =
    tracks.filterNot { it.ref in recent }.distinctBy { it.ref }

@UnstableApi
internal fun stationQueue(
    card: SourceFeedCard,
    owner: MusicProvider,
    revision: String?,
    playback: StationPlayback,
): ListQueue {
    val stationId = (card.target as SourceFeedTarget.Station).stationId
    val items = when (playback) {
        is StationPlayback.Songs -> playback.tracks.map { it.toMediaMetadata().toMediaItem() }
        is StationPlayback.Stream -> {
            val name = playback.title.ifBlank { card.title }
            val metadata = MediaMetadata(
                id = 0, title = card.title, coverUrl = playback.artworkUrl.ifBlank { card.artworkUrl },
                artists = listOf(MediaMetadata.Artist(0, name.takeUnless { it == card.title } ?: owner.displayName)),
                duration = 0, album = MediaMetadata.Album(0, name),
                trackRef = TrackRef(owner.id, stationId), hasLyrics = false, stationStream = playback,
            )
            val item = metadata.toMediaItem()
            listOf(item.buildUpon().setUri(playback.url).setCustomCacheKey(null)
                .setMimeType(MimeTypes.APPLICATION_M3U8)
                .setMediaMetadata(item.mediaMetadata.buildUpon()
                    .setMediaType(androidx.media3.common.MediaMetadata.MEDIA_TYPE_RADIO_STATION).build())
                .build())
        }
    }
    return ListQueue(
        id = "station:${owner.id}:$stationId", title = card.title, items = items.map { it.mediaId to it },
        stationSource = StationSource(stationId, owner, revision),
    )
}
