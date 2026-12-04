package com.ljyh.mei.ui.screen.source

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/** Reads a source-owned account revision without owning any account session state. */
@Composable
internal fun Flow<String?>?.observedAccountRevision(): String? = key(this) {
    when (this) {
        is StateFlow<String?> -> collectAsStateWithLifecycle().value
        null -> null
        else -> collectAsStateWithLifecycle(initialValue = null).value
    }
}
