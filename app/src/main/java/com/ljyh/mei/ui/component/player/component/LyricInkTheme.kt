package com.ljyh.mei.ui.component.player.component

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import com.ljyh.mei.ui.theme.sfProTextTypeface
import io.github.zennmn.lyrickt.DefaultLyricInkTheme
import io.github.zennmn.lyrickt.LyricInkTheme

/** 歌词行复用应用字体；按压背景沿用 LyricKt 默认的 250ms 过渡。 */
internal object AppLyricInkTheme : LyricInkTheme {
    override fun typeface(
        context: Context,
        sizeSp: Float,
        weight: Int,
        exactWeight: Boolean,
    ): Typeface = sfProTextTypeface(context, weight)

    override fun rowPressBackground(context: Context): Drawable =
        DefaultLyricInkTheme.rowPressBackground(context)

    override fun attributionBadge(context: Context): Drawable? = null
}
