package com.ljyh.mei.ui.screen.search

import androidx.annotation.StringRes
import com.ljyh.mei.R

//type: 搜索类型；默认为 1 即单曲 , 取值意义 : 1: 单曲, 10: 专辑, 100: 歌手, 1000: 歌单, 1002: 用户, 1004: MV, 1006: 歌词, 1009: 电台, 1014: 视频, 1018:综合, 2000:声音(搜索声音返回字段格式会不一样)

enum class SearchType(val systemName: String, val type: Int, @get:StringRes val labelRes: Int) {
    Song("music.note", 1, R.string.search_type_song),
    Artist("person", 100, R.string.search_type_artist),
    Album("square.on.square", 10, R.string.search_type_album),
    Playlist("music.note.list", 1000, R.string.search_type_playlist),
    History("clock", -1, R.string.search_type_history)
}
