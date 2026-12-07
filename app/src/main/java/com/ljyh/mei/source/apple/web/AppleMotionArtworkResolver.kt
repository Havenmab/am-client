package com.ljyh.mei.source.apple.web

import com.ljyh.mei.source.api.SourceMotionArtwork
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException

/**
 * The moving clips of an album's cover, looked up by album id for a player that only knows the song.
 *
 * A song carries its album's identity but not its editorial video, so the playing track's cover asks
 * here. An album's clips never change, so a miss is remembered as well as a hit.
 */
@Singleton
class AppleMotionArtworkResolver @Inject constructor(
    private val http: AppleMusicHttp,
) {
    private val cache = ConcurrentHashMap<String, SourceMotionArtwork?>()
    private val songCache = ConcurrentHashMap<String, SourceMotionArtwork?>()

    /**
     * The clips of the album a song belongs to. A song resource on its own names its album only by
     * title, so the album is asked for along with the song and its clips in the same response.
     */
    suspend fun resolveSong(songId: String): SourceMotionArtwork? {
        if (songId.isBlank()) return null
        songCache[songId]?.let { return it }
        val motion = try {
            http.get(
                "/v1/catalog/%s/songs/%s".format(http.storefront(), songId),
                mapOf("include" to "albums", "extend[albums]" to "editorialVideo"),
            )
                .children("data").firstOrNull()
                ?.child("relationships")?.child("albums")
                ?.children("data")?.firstOrNull()
                ?.child("attributes")
                ?.motionArtwork()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A lookup that failed may succeed later, so it is not remembered.
            return null
        }
        // A ConcurrentHashMap holds no null, and most songs have no moving cover.
        return motion?.also { songCache[songId] = it }
    }

    suspend fun resolve(albumId: String): SourceMotionArtwork? {
        if (albumId.isBlank()) return null
        cache[albumId]?.let { return it }
        val motion = try {
            http.get("/v1/catalog/%s/albums/%s".format(http.storefront(), albumId), mapOf("extend" to "editorialVideo"))
                .children("data").firstOrNull()
                ?.child("attributes")
                ?.motionArtwork()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // A lookup that failed may succeed later, so it is not remembered.
            return null
        }
        return motion?.also { cache[albumId] = it }
    }
}
