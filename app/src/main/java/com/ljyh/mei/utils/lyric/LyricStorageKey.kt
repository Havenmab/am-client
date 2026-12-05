package com.ljyh.mei.utils.lyric

import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.api.TrackRefCodec

/** Keep old native/local lyric keys readable while namespacing all third-party identities. */
internal fun MediaMetadata.lyricStorageKey(): String =
    if (trackRef.providerId == ProviderIds.LOCAL && id < 0L) id.toString()
    else TrackRefCodec.storageKey(trackRef)

internal fun MediaMetadata.toLyricQuery(): LyricQuery = LyricQuery(
    trackId = trackRef.trackId,
    title = title,
    artist = artists.joinToString(" / ") { it.name },
    album = album.title.takeIf { it.isNotBlank() },
    durationMs = duration,
    isrc = isrc,
)
