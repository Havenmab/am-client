package com.ljyh.mei.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.ljyh.mei.R
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.navigation.meiloxHeaderAction
import com.ljyh.mei.ui.screen.Screen
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.scaffold.GlasmioHeaderAction

/**
 * Host-side account entry for the primary tabs' title bar. The signed-in profile belongs to the
 * source seam, so this button only opens the settings page and reads no account state.
 */
@Composable
internal fun accountHeaderAction(): GlasmioHeaderAction {
    val nav = LocalNavController.current
    return meiloxHeaderAction(
        key = "account",
        contentDescription = stringResource(R.string.settings_account),
        onClick = { Screen.Setting.navigate(nav) },
        overflowSystemName = "person.crop.circle",
    ) { SfIcon("person.crop.circle", null) }
}
