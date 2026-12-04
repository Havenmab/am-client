package com.ljyh.mei.source.local

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.data.model.toSourceTrack
import com.ljyh.mei.di.repository.SongRepository
import com.ljyh.mei.source.api.*
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

@Singleton
class LocalProvider @Inject constructor(
    private val songs: SongRepository,
    @ApplicationContext private val context: Context,
) : MusicProvider, CatalogCapability, PlaybackCapability {
    override val id = ProviderIds.LOCAL
    override val displayName: String get() = context.getString(com.ljyh.mei.R.string.library_local_music)
    override val isBuiltIn = true
    override val capabilities = setOf(SourceCapability.SEARCH, SourceCapability.TRACK, SourceCapability.PLAYBACK)
    override suspend fun search(query: String, page: PageRequest): SourcePage<Track> =
        searchFiles(query, page, includeDownloads = false)

    /** The device-library UI includes downloads while retaining their original catalog identities. */
    internal suspend fun searchLibrary(query: String, page: PageRequest): SourcePage<SourceItem> {
        val tracks = searchFiles(query, page, includeDownloads = true)
        return SourcePage(tracks.items.map { SourceItem.TrackItem(it) }, tracks.hasMore)
    }

    private suspend fun searchFiles(query: String, page: PageRequest, includeDownloads: Boolean): SourcePage<Track> {
        val terms = query.trim().split(Regex("\\s+")).filter(String::isNotBlank)
        val matches = songs.getLocalSongs().first().filter { song ->
            if (!includeDownloads && song.providerId != id) return@filter false
            val text = (listOf(song.title, song.album) + song.artist).joinToString(" ")
            terms.all { text.contains(it, ignoreCase = true) }
        }
        return SourcePage(matches.drop(page.offset).take(page.limit).map { it.toMediaMetadata().toSourceTrack() }, matches.size > page.offset + page.limit)
    }
    override suspend fun getTrack(ref: TrackRef): Track? {
        if (ref.providerId != id) return null
        return findSong(ref)?.toMediaMetadata()?.toSourceTrack()
    }
    override suspend fun resolve(ref: TrackRef, requestedQuality: String): AudioResource {
        if (ref.providerId != id) throw SourceException(SourceErrorCode.NOT_FOUND)
        val song = findSong(ref)
            ?: throw SourceException(SourceErrorCode.NOT_FOUND)
        return context.contentResolver.resolveLocalAudio(song.path, song.fileHash)
    }
    private suspend fun findSong(ref: TrackRef): com.ljyh.mei.data.model.room.Song? {
        val primary = songs.getSong(TrackRefCodec.storageKey(ref)).first()
        val legacy = if (primary == null && ref.trackId.startsWith("local_")) {
            ref.trackId.removePrefix("local_").toLongOrNull()?.takeIf { it > 0 }?.let { songs.getSong((-it).toString()).first() }
        } else null
        return (primary ?: legacy)?.takeIf { it.providerId == id }
    }
}

/** Both the player and cross-source matching must verify a stored URI before choosing it. */
internal suspend fun ContentResolver.resolveLocalAudio(path: String?, contentId: String? = null): AudioResource =
    withContext(Dispatchers.IO) {
        if (path.isNullOrBlank()) throw SourceException(SourceErrorCode.NOT_FOUND)
        val stored = Uri.parse(path)
        val uri = when (stored.scheme) {
            "content" -> stored
            null, "file" -> {
                val file = File(if (stored.scheme == null) path else stored.path ?: throw SourceException(SourceErrorCode.NOT_FOUND))
                if (!file.isFile) throw SourceException(SourceErrorCode.NOT_FOUND)
                Uri.fromFile(file)
            }
            else -> throw SourceException(SourceErrorCode.NOT_FOUND)
        }
        val size = try {
            openAssetFileDescriptor(uri, "r")?.use { it.length }
        } catch (_: SecurityException) {
            throw SourceException(SourceErrorCode.PERMISSION_DENIED)
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        } ?: throw SourceException(SourceErrorCode.NOT_FOUND)
        AudioResource(uri.toString(), "local", contentLength = size.takeIf { it >= 0 },
            contentId = contentId, cachePolicy = CachePolicy.NO_STORE)
    }
