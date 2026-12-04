package com.havenmab.amclient.core.source

import com.havenmab.amclient.core.model.Track
import kotlinx.coroutines.flow.Flow

/** 曲目的来源：现在是本地文件，之后是 Apple Music。 */
interface MusicSource {
    val id: String

    fun tracks(): Flow<List<Track>>
}
