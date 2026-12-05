package com.ljyh.mei.source.lyrics

import com.ljyh.mei.data.model.room.CachedLyric
import com.ljyh.mei.di.dao.CachedLyricDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 原始 TTML 文本缓存的窄门面：宿主用 Room，测试用内存实现。 */
internal interface LyricTextCache {
    suspend fun read(trackId: String, sourceId: String): String?
    suspend fun write(trackId: String, sourceId: String, ttml: String)
    suspend fun delete(trackId: String, sourceId: String)
}

internal class RoomLyricTextCache(private val dao: CachedLyricDao) : LyricTextCache {
    override suspend fun read(trackId: String, sourceId: String): String? = withContext(Dispatchers.IO) {
        dao.get(trackId, sourceId)?.ttml
    }

    override suspend fun write(trackId: String, sourceId: String, ttml: String) = withContext(Dispatchers.IO) {
        dao.insert(CachedLyric(trackId, sourceId, ttml, System.currentTimeMillis()))
    }

    override suspend fun delete(trackId: String, sourceId: String) = withContext(Dispatchers.IO) {
        dao.delete(trackId, sourceId)
    }
}
