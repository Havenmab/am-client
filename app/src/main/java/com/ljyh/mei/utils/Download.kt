package com.ljyh.mei.utils

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import androidx.room.withTransaction
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.google.gson.Gson
import com.ljyh.mei.AppContext
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.source.api.TrackRefCodec
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.data.model.room.DownloadStatus
import com.ljyh.mei.data.model.room.DownloadTask
import com.ljyh.mei.data.model.room.Song
import com.ljyh.mei.data.model.room.SourceType
import com.ljyh.mei.di.AppDatabase
import com.ljyh.mei.playback.DownloadWorker
import com.ljyh.mei.playback.SongDownloadInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import timber.log.Timber
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Serializes MediaStore publication with scanner database reconciliation. */
internal val localAudioPublicationMutex = Mutex()

private fun downloadedArtworkFile(context: Context, audioPath: String): File {
    val key = MessageDigest.getInstance("SHA-256").digest(audioPath.toByteArray(Charsets.UTF_8))
        .joinToString("") { "%02x".format(it) }
    return File(context.filesDir, "download-artwork/$key.img")
}

internal fun saveDownloadedArtwork(context: Context, audioPath: String, bytes: ByteArray): String? {
    if (bytes.isEmpty() || bytes.size > ImageUtils.MAX_COVER_BYTES) return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
    val target = downloadedArtworkFile(context, audioPath)
    return runCatching {
        val parent = checkNotNull(target.parentFile)
        check(parent.isDirectory || parent.mkdirs())
        val temporary = File.createTempFile(".cover-", ".tmp", parent)
        try {
            temporary.writeBytes(bytes)
            Files.move(temporary.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            Uri.fromFile(target).toString()
        } finally {
            temporary.delete()
        }
    }.getOrElse { error ->
        Timber.w(error, "Unable to retain downloaded artwork")
        null
    }
}

internal fun deleteDownloadedArtwork(context: Context, audioPath: String?) {
    audioPath?.let { downloadedArtworkFile(context, it).delete() }
}

/** Older databases defaulted existing rows to STREAM, including files of unknown ownership. */
internal fun canPublishDownload(song: Song?, origin: TrackRef?): Boolean =
    origin?.providerId != ProviderIds.LOCAL && song?.providerId != ProviderIds.LOCAL &&
        song?.sourceType != SourceType.LOCAL && (song?.path.isNullOrBlank() || song?.sourceType == SourceType.DOWNLOAD)

internal fun Song.withoutDownload(context: Context, fallbackArtwork: String): Song {
    val localCover = path?.let { Uri.fromFile(downloadedArtworkFile(context, it)).toString() }
    return copy(path = null, cover = if (cover == localCover) fallbackArtwork else cover)
}

object DownloadManager {
    private const val SONG_WORK_NAME_PREFIX = "download_song_"
    private val operations = Mutex()
    private val managementScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun getDefaultDownloadPath(): String {
        return "Music/Mei"
    }

    suspend fun enqueue(
        context: Context,
        songs: List<SongDownloadInfo>,
        playlistName: String,
        playlistId: String = "",
        downloadPath: String = getDefaultDownloadPath()
    ): Int = withContext(Dispatchers.IO) { operations.withLock {
        enqueueLocked(context, songs, playlistName, playlistId, downloadPath)
    } }

    private suspend fun enqueueLocked(
        context: Context,
        songs: List<SongDownloadInfo>,
        playlistName: String,
        playlistId: String,
        downloadPath: String,
    ): Int {
        DownloadWorker.createNotificationChannel(context)

        val db = AppDatabase.getDatabase(context)

        val uniqueSongs = songs.distinctBy(SongDownloadInfo::songId)
        val requests = uniqueSongs.associate { info -> info.songId to UUID.randomUUID() }
        val admitted = db.withTransaction {
            val eligible = uniqueSongs.filter { info ->
                val origin = info.originTrackRef ?: TrackRefCodec.decode(info.songId, isPodcast = true)
                canPublishDownload(db.songDao().getById(info.songId), origin)
            }
            val tasks = eligible.map { info ->
                val published = db.downloadDao().getBySongId(info.songId)
                val origin = info.originTrackRef ?: TrackRefCodec.decode(info.songId, isPodcast = true)
                // Until the worker publishes a resolution the only known provenance is this song's own
                // origin track; the instance id equals the provider id for every provider so far. A song
                // id that carries no identity keeps the legacy netease marker, which fails closed later.
                val audioProviderId = published?.actualAudioProviderId ?: origin?.providerId ?: ProviderIds.NETEASE
                val audioInstanceId = published?.actualProviderInstanceId ?: origin?.providerId ?: ProviderIds.NETEASE
                DownloadTask(
                    songId = info.songId,
                    url = info.url.orEmpty(),
                    fileName = published?.fileName.orEmpty(),
                    fileType = published?.fileType.orEmpty(),
                    status = DownloadStatus.PENDING,
                    progress = 0,
                    songTitle = info.songTitle,
                    songArtist = info.songArtist.joinToString("/"),
                    songAlbum = info.songAlbum,
                    songCover = info.songCover,
                    quality = info.quality,
                    originTrackRef = origin?.let(TrackRefCodec::encode),
                    // Only a successfully published replacement can change the provenance of the file on disk.
                    resolvedTrackRef = published?.resolvedTrackRef,
                    actualAudioProviderId = audioProviderId,
                    actualProviderInstanceId = audioInstanceId,
                    actualQuality = published?.actualQuality,
                    requestId = requests.getValue(info.songId).toString(),
                )
            }
            db.downloadDao().insertAll(tasks)
            eligible
        }

        val wm = WorkManager.getInstance(context)
        admitted.forEach { song ->
            val uniqueWorkName = SONG_WORK_NAME_PREFIX + song.songId
            val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
                .setId(requests.getValue(song.songId))
                .addTag("download")
                .addTag(uniqueWorkName)
                .setInputData(
                    androidx.work.Data.Builder()
                        .putString(DownloadWorker.KEY_SONG_IDS, Gson().toJson(listOf(song.songId)))
                        .putString(DownloadWorker.KEY_PLAYLIST_NAME, playlistName)
                        .putString(DownloadWorker.KEY_DOWNLOAD_PATH, downloadPath)
                        .build()
                )
                .build()
            wm.enqueueUniqueWork(uniqueWorkName, ExistingWorkPolicy.REPLACE, workRequest)
        }
        Timber.tag("DownloadManager").d("Song work enqueued: playlist=$playlistId, songs=${admitted.size}")
        return admitted.size
    }

    fun pauseSong(context: Context, songId: String) {
        managementScope.launch { operations.withLock {
            val db = AppDatabase.getDatabase(context)
            pauseRequest(context, db, songId)
        } }
    }

    suspend fun resumeSong(
        context: Context,
        songId: String,
        playlistName: String,
        downloadPath: String = getDefaultDownloadPath()
    ): Unit = withContext(Dispatchers.IO) { operations.withLock {
        val db = AppDatabase.getDatabase(context)
        val task = db.downloadDao().getBySongId(songId) ?: return@withLock
        enqueueLocked(
            context = context,
            songs = listOf(
                SongDownloadInfo(
                    songId = task.songId,
                    url = task.url,
                    songTitle = task.songTitle,
                    songArtist = task.songArtist.split("/").map { it.trim() }.filter { it.isNotBlank() },
                    songAlbum = task.songAlbum,
                    songCover = task.songCover,
                    duration = 0,
                    quality = task.quality,
                    originTrackRef = task.originTrackRef?.let(TrackRefCodec::decode),
                )
            ),
            playlistName = playlistName,
            playlistId = "resume_${System.currentTimeMillis()}",
            downloadPath = downloadPath
        )
    } }

    fun deleteTask(context: Context, songId: String, onComplete: ((Boolean) -> Unit)? = null) {
        managementScope.launch {
            val removed = operations.withLock { deleteTaskLocked(context, AppDatabase.getDatabase(context), songId) }
            withContext(Dispatchers.Main.immediate) { onComplete?.invoke(removed) }
        }
    }

    private suspend fun deleteTaskLocked(context: Context, db: AppDatabase, songId: String): Boolean {
        try {
            val snapshot = db.withTransaction {
                val task = db.downloadDao().getBySongId(songId) ?: return@withTransaction null
                db.downloadDao().pauseActive(songId, task.requestId)
                task to db.songDao().getById(songId)?.takeIf { it.sourceType == SourceType.DOWNLOAD }?.path
            } ?: return true
            val (task, path) = snapshot
            cancelRequest(context, task)
            return localAudioPublicationMutex.withLock {
                var removeArtwork = false
                val removed = db.withTransaction {
                    val current = db.downloadDao().getBySongId(songId) ?: return@withTransaction true
                    val song = db.songDao().getById(songId)?.takeIf { it.sourceType == SourceType.DOWNLOAD }
                    if (current.requestId != task.requestId || song?.path != path) return@withTransaction false
                    removeArtwork = path != null && !db.songDao().hasOtherSongAtPath(songId, path)
                    if (removeArtwork && !removeDownloadedPath(context, path)) return@withTransaction false
                    song?.let { db.songDao().updateSong(it.withoutDownload(context, task.songCover)) }
                    db.downloadDao().delete(songId)
                    true
                }
                if (removed && removeArtwork) deleteDownloadedArtwork(context, path)
                removed
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Timber.w(error, "Unable to remove downloaded file for %s", songId)
            return false
        }
    }

    internal fun removeDownloadedPath(context: Context, path: String?): Boolean {
        if (path.isNullOrBlank()) return true
        val uri = Uri.parse(path)
        if (uri.scheme == "content") {
            if (context.contentResolver.delete(uri, null, null) > 0) return true
            // A missing MediaStore row is already removed; zero affected rows alone does
            // not prove removal because a provider may refuse to delete an existing row.
            return context.contentResolver.query(
                uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null,
            )?.use { !it.moveToFirst() } == true
        }
        val file = when (uri.scheme) {
            null -> File(path)
            "file" -> File(uri.path ?: return false)
            else -> return false
        }
        Files.deleteIfExists(file.toPath())
        return true
    }

    internal fun deleteAll(context: Context, db: AppDatabase = AppDatabase.getDatabase(context)) = managementScope.async {
        operations.withLock {
            var allRemoved = true
            db.downloadDao().getAll().first().forEach { task ->
                if (!deleteTaskLocked(context, db, task.songId)) allRemoved = false
            }
            allRemoved
        }
    }

    fun cancelAll(context: Context) {
        managementScope.launch { operations.withLock {
            val db = AppDatabase.getDatabase(context)
            db.downloadDao().getAll().first()
                .filter { it.status == DownloadStatus.PENDING || it.status == DownloadStatus.DOWNLOADING }
                .forEach { task -> pauseRequest(context, db, task.songId) }
        } }
    }

    private suspend fun pauseRequest(context: Context, db: AppDatabase, songId: String) {
        val dao = db.downloadDao()
        val paused = db.withTransaction {
            dao.getBySongId(songId)?.takeIf { dao.pauseActive(songId, it.requestId) != 0 }
        }
        if (paused != null) cancelRequest(context, paused)
    }

    private fun cancelRequest(context: Context, task: DownloadTask) {
        val manager = WorkManager.getInstance(context)
        val request = runCatching { UUID.fromString(task.requestId) }.getOrNull()
        if (request != null) manager.cancelWorkById(request)
        else manager.cancelUniqueWork(SONG_WORK_NAME_PREFIX + task.songId)
    }

    fun isSongDownloaded(songId: String): Boolean {
        val db = AppDatabase.getDatabase(AppContext.instance)
        val song = kotlinx.coroutines.runBlocking { db.songDao().getSong(songId).first() }
        val path = song?.path ?: return false
        if (path.startsWith("content://")) return true
        return File(path).exists()
    }

    suspend fun isSongDownloading(songId: String): Boolean {
        val db = AppDatabase.getDatabase(AppContext.instance)
        val task = db.downloadDao().getBySongId(songId)
        return task?.status == DownloadStatus.DOWNLOADING || task?.status == DownloadStatus.PENDING
    }
}
