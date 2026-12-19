package com.ljyh.mei.ui.component.item

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.ljyh.mei.R
import com.ljyh.mei.source.api.TrackRef
import com.ljyh.mei.ui.component.CopyNamePopover
import com.ljyh.mei.ui.component.LocalCopyNamePopoverHost
import com.ljyh.mei.ui.component.copyNameActions
import com.ljyh.mei.ui.component.copyNameGesture
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioListRowText

@Composable
internal fun GroupedSongRow(
    title: String,
    artist: String,
    leading: @Composable () -> Unit,
    onClick: (() -> Unit)?,
    showTopSeparator: Boolean,
    subtitle: String? = artist,
    detail: String? = null,
    trailing: (@Composable () -> Unit)? = null,
    trackRef: TrackRef? = null,
    hasAlternateVersion: Boolean = false,
    detailAsSubheadline: Boolean = false,
) {
    val alternateVersion = trackAlternateVersionAction(trackRef, title, hasAlternateVersion)
    val rowClick = alternateVersion?.onRowClick ?: onClick
    val hasHost = LocalCopyNamePopoverHost.current != null
    val subtitleContent: (@Composable () -> Unit)? = subtitle?.let { text ->
        @Composable {
            if (hasHost) {
                GlasmioListRowText(
                    text = text,
                    secondary = true,
                    modifier = Modifier.copyNameGesture(
                        name = artist,
                        actionLabel = R.string.artist_action_copy_name,
                        accessibilityOnParent = true,
                    ),
                )
            } else {
                CopyNamePopover(
                    name = artist,
                    actionLabel = R.string.artist_action_copy_name,
                    accessibilityOnParent = true,
                ) { gesture, _ ->
                    GlasmioListRowText(text = text, secondary = true, modifier = gesture)
                }
            }
        }
    }
    GlasmioListRow(
        titleContent = {
            if (hasHost) {
                GlasmioListRowText(
                    text = title,
                    modifier = Modifier.copyNameGesture(
                        name = title,
                        actionLabel = R.string.track_action_copy_name,
                        accessibilityOnParent = true,
                    ),
                )
            } else {
                CopyNamePopover(
                    name = title,
                    actionLabel = R.string.track_action_copy_name,
                    accessibilityOnParent = true,
                ) { gesture, _ ->
                    GlasmioListRowText(text = title, modifier = gesture)
                }
            }
        },
        modifier = Modifier.copyNameActions(
            trackName = title,
            artistName = artist,
            enabled = true,
        ),
        subtitleContent = if (alternateVersion == null) subtitleContent else {
            {
                AlternateVersionSubtitle(showBadge = true, onBadgeClick = alternateVersion.onBadgeClick) {
                    subtitleContent?.invoke()
                }
            }
        },
        detail = detail.takeUnless { detailAsSubheadline },
        leading = leading,
        onClick = rowClick,
        trailing = if (detailAsSubheadline && detail != null) {
            {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    GlasmioListRowText(detail, secondary = true)
                    trailing?.invoke()
                }
            }
        } else trailing,
        showDisclosure = rowClick != null && trailing == null,
        showTopSeparator = showTopSeparator,
    )
}
