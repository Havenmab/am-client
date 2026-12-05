package com.ljyh.mei.source.lyrics

import com.ljyh.mei.playback.readDownloadResponse
import com.ljyh.mei.utils.lyric.LyricQuery
import com.ljyh.mei.utils.lyric.LyricSource
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import timber.log.Timber

private const val AMLL_TTML_DB_BASE =
    "https://raw.githubusercontent.com/amll-dev/amll-ttml-db/refs/heads/main/am-lyrics/"
private const val FETCH_TIMEOUT_MS = 8_000L
private const val MAX_RESPONSE_BYTES = 1_048_576L

/** amll-ttml-db 的 CC0 TTML 歌词，按 Apple Music Adam ID 索引。 */
class AmllTtmlDbSource @Inject constructor() : LyricSource {
    override val id: String = "amll-ttml-db"
    override val priority: Int = 10

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(8, TimeUnit.SECONDS)
        .build()

    override suspend fun fetch(query: LyricQuery): String? {
        val url = amllTtmlUrl(query.trackId) ?: return null
        return withTimeoutOrNull(FETCH_TIMEOUT_MS) {
            try {
                readDownloadResponse<String?>(client, Request.Builder().url(url).build()) { response ->
                    val body = response.body
                    if (!response.isSuccessful || body == null) return@readDownloadResponse null
                    val source = body.source()
                    source.request(MAX_RESPONSE_BYTES + 1L)
                    if (source.buffer.size > MAX_RESPONSE_BYTES) null else source.readUtf8()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Timber.tag("AmllTtmlDbSource").w(error, "TTML fetch failed")
                null
            }
        }
    }
}

/** 只有正整数 id 在数据库里有对应文件。 */
internal fun amllTtmlUrl(trackId: String): String? {
    val id = trackId.toLongOrNull()?.takeIf { it > 0L } ?: return null
    return "$AMLL_TTML_DB_BASE$id.ttml"
}
