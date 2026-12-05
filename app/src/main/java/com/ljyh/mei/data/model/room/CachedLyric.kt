package com.ljyh.mei.data.model.room

import androidx.room.Entity

/** 一个来源返回的原始 TTML，按曲目和来源分区。 */
@Entity(tableName = "cached_lyric", primaryKeys = ["trackId", "sourceId"])
data class CachedLyric(
    val trackId: String,
    val sourceId: String,
    val ttml: String,
    val updatedAt: Long,
)
