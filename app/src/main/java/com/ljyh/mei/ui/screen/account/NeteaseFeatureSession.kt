package com.ljyh.mei.ui.screen.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ljyh.mei.source.api.AccountRevisionCapability
import com.ljyh.mei.source.api.SourceErrorCode
import com.ljyh.mei.source.api.SourceException
import com.ljyh.mei.source.api.SourceFeatureCapability
import com.ljyh.mei.source.core.SourcePreferences
import com.ljyh.mei.source.core.SourceRouter
import com.ljyh.mei.source.script.ScriptMusicProvider
import com.ljyh.mei.source.shared.OnlineSessionKind
import com.ljyh.mei.source.shared.OnlineSessionState
import com.ljyh.mei.source.shared.SharedOnlineRepository
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface SourceSessionEntryPoint {
    fun onlineRepository(): SharedOnlineRepository
    fun sourcePreferences(): SourcePreferences
    fun sourceRouter(): SourceRouter
}

@Composable
internal fun Flow<String?>?.observedAccountRevision(): String? = key(this) {
    when (this) {
        is StateFlow<String?> -> collectAsStateWithLifecycle().value
        null -> null
        else -> collectAsStateWithLifecycle(initialValue = null).value
    }
}

/** Account status observes source-owned revisions. Screen actions keep their separate pinned bindings. */
@OptIn(ExperimentalCoroutinesApi::class)
@Composable
internal fun rememberSourceSessionState(providerId: String? = null): OnlineSessionState? {
    val context = LocalContext.current.applicationContext
    val dependencies = remember(context) {
        EntryPointAccessors.fromApplication(context, SourceSessionEntryPoint::class.java)
    }
    val registry = dependencies.sourceRouter().registry
    val preferences = dependencies.sourcePreferences()
    val preferredId = remember(preferences) { preferences.settings.map { it.preferredBrowseProvider }.distinctUntilChanged() }
    val id = providerId ?: preferredId.collectAsStateWithLifecycle(initialValue = preferences.latest?.preferredBrowseProvider).value
        ?: return null
    val noSession = OnlineSessionState(id, false, OnlineSessionKind.None)
    val initialized = registry.initialized.collectAsStateWithLifecycle().value
    val owners = remember(registry, id) { registry.revision.map { registry.provider(id) }.distinctUntilChanged() }
    val provider = key(owners) {
        owners.collectAsStateWithLifecycle(initialValue = registry.provider(id)).value
    } ?: return noSession.takeIf { initialized }
    return key(provider) {
        val local = (provider as? ScriptMusicProvider)?.localSession
        if (local != null) {
            local.collectAsStateWithLifecycle().value
        } else if ("sessionState" in (provider as? SourceFeatureCapability)?.features?.get("login").orEmpty()) {
            val revisions = (provider as? AccountRevisionCapability)?.accountRevision
            val revision = revisions.observedAccountRevision()
            key(revision) {
                val sessions = remember(provider) {
                    suspend fun readSession(): OnlineSessionState? =
                        try { dependencies.onlineRepository().screen("source-session-status", id).sessionState() }
                        catch (_: CancellationException) {
                            currentCoroutineContext().ensureActive()
                            null
                        }
                        catch (error: SourceException) {
                            if (error.code == SourceErrorCode.AUTH_REQUIRED || error.code == SourceErrorCode.AUTH_EXPIRED) noSession else null
                        }
                        catch (_: Exception) { null }

                    registry.revision.transformLatest {
                        // An inconclusive read leaves this account revision's last result visible.
                        val session = readSession()
                        if (session != null) {
                            emit(session)
                        } else {
                            delay(750)
                            readSession()?.let { emit(it) }
                        }
                    }
                }
                sessions.collectAsStateWithLifecycle(initialValue = null).value
            }
        } else {
            noSession
        }
    }
}
