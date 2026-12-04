package com.ljyh.mei.ui.component

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import com.ljyh.mei.source.api.SourceMembership
import io.github.neoruaa.glasmio.ui.GlasmioListRowText

@Composable
internal fun AccountNameWithMembership(
    name: String,
    membership: SourceMembership?,
    nameContent: @Composable (String, Modifier) -> Unit = { text, modifier -> GlasmioListRowText(text, modifier) },
) {
    if (membership == null) {
        nameContent(name, Modifier)
        return
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        nameContent(name, Modifier.weight(1f, fill = false))
        MembershipBadge(membership)
    }
}

@Composable
private fun MembershipBadge(membership: SourceMembership) {
    val icon = membership.iconUrl?.let { url ->
        key(url) {
            val painter = rememberAsyncImagePainter(url, contentScale = ContentScale.Fit)
            val state by painter.state.collectAsState()
            (state as? AsyncImagePainter.State.Success)?.painter
        }
    }
    if (icon != null && icon.intrinsicSize.width > 0 && icon.intrinsicSize.height > 0) {
        val height = with(LocalDensity.current) { MaterialTheme.typography.labelSmall.lineHeight.toDp() }
        val width = height * (icon.intrinsicSize.width / icon.intrinsicSize.height)
        Image(icon, membership.label, Modifier.size(width.coerceAtMost(128.dp), height), contentScale = ContentScale.Fit)
    } else {
        OutlinedTextBadge(membership.label, Modifier.widthIn(max = 144.dp))
    }
}
