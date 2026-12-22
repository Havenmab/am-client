package com.ljyh.mei.ui.component.player.component

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath

/** Paint the shared capsule track with the same inactive and active glass levels. */
internal fun DrawScope.drawPlayerTrack(fraction: Float, height: Float, isRtl: Boolean) {
    val trackHeight = height.coerceIn(0f, size.height)
    val top = (size.height - trackHeight) / 2f
    val radius = trackHeight / 2f
    val activeWidth = size.width * fraction.coerceIn(0f, 1f)
    val activeLeft = if (isRtl) size.width - activeWidth else 0f
    val outline = Path().apply {
        addRoundRect(RoundRect(Rect(0f, top, size.width, top + trackHeight), CornerRadius(radius)))
    }
    clipPath(outline) {
        drawRect(Color.White.copy(alpha = .5f), Offset(0f, top), size.copy(height = trackHeight))
        if (activeWidth > 0f) {
            drawRect(Color.White, Offset(activeLeft, top), size.copy(width = activeWidth, height = trackHeight))
        }
    }
}
