package com.ljyh.mei.ui.component.item

import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol

import androidx.compose.ui.geometry.Rect

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.R
import com.ljyh.mei.constants.CommonImageRadius
import com.ljyh.mei.constants.TrackThumbnailSize
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.ui.component.copyNameActions
import com.ljyh.mei.ui.component.playlist.PlayingImageView
import com.ljyh.mei.utils.TimeUtils.formatDuration
import com.ljyh.mei.utils.smallImage
@Composable
fun Track(
    track: MediaMetadata,
    index: Int? = null,
    isTablet: Boolean = false,
    isPlaying: Boolean = false,
    onClick: () -> Unit,
    selected: Boolean? = null,
    onMoreClick: ((Rect) -> Unit)?,
    detailInkBlend: Boolean = false,
    showPressIndication: Boolean = false,
    menuAnchorState: TrackMenuAnchorState? = null,
) {
    val indication = if (showPressIndication) LocalIndication.current else trackRowPressIndication()
    val artist = track.artists.joinToString(" / ") { it.name }
    val copyNamesOnLongPress = selected == null
    val alternateVersionAction = trackAlternateVersionAction(track.trackRef, track.title, track.hasAlternateVersion)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(if (isPlaying) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.3f) else Color.Transparent)
            .copyNameActions(
                trackName = track.title,
                artistName = artist,
                enabled = copyNamesOnLongPress,
            )
            .then(
                if (selected == null) Modifier.clickable(
                    interactionSource = null, indication = indication, onClick = alternateVersionAction?.onRowClick ?: onClick,
                )
                else Modifier.selectable(
                    selected = selected, interactionSource = null, indication = indication,
                    role = Role.Checkbox, onClick = onClick,
                )
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selected != null) {
            io.github.neoruaa.glasmio.icons.SfIcon(
                if (selected) "checkmark.circle.fill" else "circle", null,
                modifier = Modifier.trackDetailInkBlend(detailInkBlend),
                size = 24.dp, tint = io.github.neoruaa.glasmio.core.LocalGlassColors.current.content,
            )
            Spacer(Modifier.width(12.dp))
        }
        // --- 1. 序号 (仅平板) ---
        if (isTablet && index != null) {
            Text(
                text = (index + 1).toString(),
                modifier = Modifier.width(36.dp).trackDetailInkBlend(detailInkBlend),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                textAlign = TextAlign.Center
            )
        }

        // --- 2. 封面与标题 ---
        // 手机端不使用 weight(4f)，而是占据剩余空间 weight(1f)
        Row(
            modifier = Modifier.weight(if (isTablet) 4f else 1f),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PlayingImageView(
                imageUrl = track.coverUrl.smallImage(),
                isPlaying = isPlaying,
                trackRef = track.trackRef,
                modifier = Modifier
                    .size(if (isTablet) 40.dp else 48.dp)
                    .clip(ContinuousRoundedRectangle(CommonImageRadius))
            )

            Column(
                modifier = Modifier.padding(start = 16.dp).fillMaxWidth().trackDetailInkBlend(detailInkBlend),
                verticalArrangement = Arrangement.Center
            ) {
                MediaRowName(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = if (isPlaying) FontWeight.Bold else FontWeight.Medium,
                        fontSize = if (isTablet) 15.sp else 16.sp
                    ),
                    color = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    copyAction = R.string.track_action_copy_name.takeIf { copyNamesOnLongPress },
                )

                val subtitleColor = MaterialTheme.colorScheme.onSurfaceVariant
                AlternateVersionSubtitle(
                    showBadge = alternateVersionAction != null,
                    color = subtitleColor,
                    onBadgeClick = alternateVersionAction?.onBadgeClick,
                ) {
                    MediaRowName(
                        text = artist,
                        style = MaterialTheme.typography.bodySmall,
                        color = subtitleColor,
                        copyAction = R.string.artist_action_copy_name.takeIf { copyNamesOnLongPress },
                    )
                }
            }
        }

        // --- 3. 专辑列 (仅平板) ---
        if (isTablet) {
            Text(
                text = track.album.title,
                modifier = Modifier.weight(3f).padding(horizontal = 8.dp).trackDetailInkBlend(detailInkBlend),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // --- 4. 时长列 (仅平板) ---
        if (isTablet) {
            Text(
                text = formatDuration(track.duration),
                modifier = Modifier.width(60.dp).trackDetailInkBlend(detailInkBlend),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.End
            )
        }

        // --- 5. 更多按钮 ---
        onMoreClick?.let {
            Box(
                modifier = Modifier.padding(start = 8.dp)
                    .size(44.dp),
                contentAlignment = Alignment.Center,
            ) {
                val ripple = LocalRippleConfiguration.current.takeIf { showPressIndication }
                CompositionLocalProvider(LocalRippleConfiguration provides ripple) {
                    TrackMenuTrigger(menuAnchorState, it) { trigger, openMenu ->
                        IconButton(
                            onClick = openMenu,
                            modifier = Modifier.size(44.dp)
                                .then(if (detailInkBlend) Modifier.offset(x = 13.dp) else Modifier)
                                .then(trigger),
                        ) {
                            SfIcon(
                                symbol = SfSymbol.Ellipsis,
                                contentDescription = androidx.compose.ui.res.stringResource(com.ljyh.mei.R.string.more_actions_title),
                                modifier = Modifier.trackDetailInkBlend(detailInkBlend),
                                tint = LocalGlassColors.current.content,
                                size = 18.dp,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun Modifier.trackDetailInkBlend(enabled: Boolean): Modifier =
    if (enabled) graphicsLayer {
        blendMode = BlendMode.Luminosity
        compositingStrategy = CompositingStrategy.Offscreen
    } else this
