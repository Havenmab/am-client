package com.ljyh.mei.playback

import android.media.MediaDataSource
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec

/**
 * Presents a Media3 [DataSource] to `MediaExtractor` as a random-access source, so an analysis can
 * decode a streamed track the same way it decodes a file.
 *
 * The engine's stream data source reads forward from one position, so a read that starts somewhere
 * else reopens it there. The stream itself stays open in the cache, so a reopen costs no request.
 */
@OptIn(UnstableApi::class)
internal class StreamingMediaDataSource(
    private val uri: Uri,
    private val open: () -> DataSource,
) : MediaDataSource() {
    private var source: DataSource? = null
    private var position = 0L
    private var size = -1L

    @Synchronized
    override fun readAt(readPosition: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (readPosition < 0) return -1
        var current = source
        if (current == null || readPosition != position) {
            current?.close()
            current = openAt(readPosition)
        }
        val read = current.read(buffer, offset, length)
        if (read > 0) position += read
        return read
    }

    @Synchronized
    override fun getSize(): Long {
        if (size < 0) openAt(0)
        return size
    }

    @Synchronized
    override fun close() {
        source?.close()
        source = null
    }

    private fun openAt(start: Long): DataSource {
        val next = open()
        val length = next.open(DataSpec.Builder().setUri(uri).setPosition(start).build())
        source = next
        position = start
        if (start == 0L) size = length
        return next
    }
}
