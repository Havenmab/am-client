package com.ljyh.mei.ui.component

import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.ljyh.mei.R
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.ui.component.sheet.MeiloXBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioGroupedList
import io.github.neoruaa.glasmio.ui.GlasmioListRow

/** Host-owned system share. Service-specific share targets stay out of the app. */
@Composable
fun SystemShareSheet(metadata: MediaMetadata, onDismiss: () -> Unit) {
    val context = LocalContext.current
    MeiloXBottomSheet(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.more_action_share),
    ) {
        GlasmioGroupedList {
            GlasmioListRow(
                title = stringResource(R.string.system_share),
                systemName = "square.and.arrow.up",
                showTopSeparator = false,
                onClick = {
                    val artists = metadata.artists.map { it.name }.filter(String::isNotBlank).joinToString(", ")
                    val text = if (artists.isBlank()) metadata.title else "${metadata.title} — $artists"
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_SUBJECT, metadata.title)
                        putExtra(Intent.EXTRA_TEXT, text)
                    }
                    context.startActivity(Intent.createChooser(intent, null))
                    onDismiss()
                },
            )
        }
    }
}
