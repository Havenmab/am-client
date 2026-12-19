package com.ljyh.mei.ui.component.item

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.kyant.capsule.ContinuousRoundedRectangle
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.LocalGroupedListIconColor
import io.github.neoruaa.glasmio.ui.glasmioGroupedListRowBackground

internal fun <T> LazyListScope.framedMediaItems(
    entries: List<T>,
    key: (T) -> Any,
    contentType: String,
    firstItemTopPadding: Dp = 0.dp,
    horizontalPadding: Dp = 0.dp,
    content: @Composable (T, Int) -> Unit,
) {
    itemsIndexed(entries, key = { _, entry -> key(entry) }, contentType = { _, _ -> contentType }) { index, entry ->
        val colors = LocalGlassColors.current
        CompositionLocalProvider(
            LocalGroupedListIconColor provides colors.accent,
            LocalContentColor provides colors.content,
        ) {
            Box(
                Modifier.fillMaxWidth()
                    .padding(start = horizontalPadding, end = horizontalPadding,
                        top = if (index == 0) firstItemTopPadding else 0.dp)
                    .glasmioGroupedListRowBackground(first = index == 0, last = index == entries.lastIndex),
            ) {
                content(entry, index)
            }
        }
    }
}

@Composable
internal fun FramedMediaArtwork(coverUrl: String?) {
    // Glasmio's leading slot starts at 20 dp and is followed by an 8 dp gap.
    // Shift the artwork 4 dp toward the start for 16 dp before it and 12 dp after it.
    AsyncImage(
        model = coverUrl,
        contentDescription = null,
        modifier = Modifier.offset(x = (-4).dp)
            .size(44.dp).clip(ContinuousRoundedRectangle(10.dp)),
        contentScale = ContentScale.Crop,
    )
}
