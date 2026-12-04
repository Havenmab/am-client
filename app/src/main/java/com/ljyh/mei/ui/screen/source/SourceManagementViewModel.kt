package com.ljyh.mei.ui.screen.source

import com.ljyh.mei.R
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.ljyh.mei.source.api.*
import com.ljyh.mei.source.core.*
import com.ljyh.mei.source.script.*
import com.ljyh.mei.source.update.CompatibilityMarket
import com.ljyh.mei.source.update.PreparedSourceUpdate
import com.ljyh.mei.source.update.SourceUpdateManager
import com.ljyh.mei.source.update.compatibilityMarketItems
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject

@HiltViewModel
class SourceManagementViewModel @Inject constructor(
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    val registry: ProviderRegistry,
    val preferences: SourcePreferences,
    private val manager: ScriptPluginManager,
    val resolver: PlaybackResolver,
    private val updates: SourceUpdateManager,
    internal val features: SourceFeatureClient,
    private val compatibleSources: CompatibilityMarket,
) : ViewModel() {
    val settings = preferences.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SourceSettings())
    val providers = registry.providers
    val plugins = manager.installed
    val startupError = manager.startupError
    val pending = MutableStateFlow<PreparedPlugin?>(null)
    val pendingUpdate = MutableStateFlow<PreparedSourceUpdate?>(null)
    val updateState = updates.state
    val message = MutableStateFlow<String?>(null)
    val busy = MutableStateFlow(false)
    val linkImportFailed = MutableStateFlow(false)
    val invalidImportDomains = MutableStateFlow(false)
    val invalidCompatibilityDomains = MutableStateFlow(false)
    val editing = MutableStateFlow<InstalledPlugin?>(null)
    val configuration = MutableStateFlow<Map<String, String>>(emptyMap())
    private val bundledCompatibility = flow { emit(compatibleSources.bundled()) }
        .flowOn(Dispatchers.IO).catch { emit(emptyList()) }
    val compatibilityMarket = combine(bundledCompatibility, compatibleSources.remoteEntries, plugins, ::compatibilityMarketItems)
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    private val mutableFallbackOrder = MutableStateFlow<List<String>?>(null)
    val fallbackOrder = mutableFallbackOrder.asStateFlow()
    private var savedFallbackOrder = emptyList<String>()
    private var pendingFallbackOrder: List<String>? = null
    private var pendingPersistedOrder: List<String>? = null
    private var fallbackOrderVersion = 0L
    private val fallbackOrderMutex = Mutex()
    private val actionMutex = Mutex()
    private var linkInspection: Job? = null
    private var marketRefresh: Job? = null
    val refreshingCompatibilityMarket = MutableStateFlow(false)
    val marketRefreshFailed = MutableStateFlow(false)
    val preparingCompatibilityId = MutableStateFlow<String?>(null)

    init {
        viewModelScope.launch {
            try { awaitCancellation() }
            finally { withContext(NonCancellable) { runCatching { discardPending() } } }
        }
        viewModelScope.launch {
            combine(preferences.settings, registry.revision) { settings, _ -> settings.fallbackOrder }
                .collect { order ->
                    savedFallbackOrder = order
                    if (pendingPersistedOrder == order) {
                        pendingFallbackOrder = null
                        pendingPersistedOrder = null
                    }
                    refreshFallbackOrder()
                }
        }
        action { manager.loadInstalled() }
    }
    private fun action(block: suspend () -> Unit) {
        launchAction(::showSourceError, block)
    }

    private fun launchAction(onFailure: (Exception) -> Unit, block: suspend () -> Unit): Job = viewModelScope.launch {
        actionMutex.withLock {
            busy.value = true
            try { block() } catch (cancelled: CancellationException) { throw cancelled }
            catch (error: Exception) { onFailure(error) }
            finally { busy.value = false }
        }
    }
    private fun showSourceError(error: Exception) {
        message.value = context.getString(sourceErrorResource((error as? SourceException)?.code))
    }
    fun reload() { action { manager.loadInstalled() } }

    fun inspect(uri: Uri, replacingId: String? = null) = action {
        discardPending()
        showPreparedImport(manager.inspectFile(uri, replacingId), replacingId)
    }
    fun inspectLink(url: String, replacingId: String? = null) {
        if (linkInspection?.isActive == true) return
        linkInspection = launchAction(onFailure = { linkImportFailed.value = true }) {
            discardPending()
            linkImportFailed.value = false
            showPreparedImport(manager.inspectLink(url, replacingId = replacingId), replacingId)
        }
    }
    private suspend fun showPreparedImport(prepared: PreparedPlugin, replacingId: String?) {
        val previous = replacingId?.let { id -> plugins.value.find { it.manifest.id == id } }
        if (replacingId != null && (previous == null || prepared.manifest.id != replacingId ||
                prepared.manifest.compatibility != previous.manifest.compatibility)) {
            withContext(NonCancellable) { manager.discardPrepared(prepared) }
            throw SourceException(SourceErrorCode.INVALID_RESPONSE)
        }
        pending.value = prepared
    }
    fun refreshMarket() {
        if (marketRefresh?.isActive == true) return
        marketRefresh = viewModelScope.launch {
            marketRefreshFailed.value = false
            launch {
                refreshingCompatibilityMarket.value = true
                try { compatibleSources.refresh() }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { marketRefreshFailed.value = true }
                finally { refreshingCompatibilityMarket.value = false }
            }
            try {
                if (!updates.refreshMarket()) marketRefreshFailed.value = true
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { marketRefreshFailed.value = true }
        }
    }
    fun checkUpdates() = action {
        updates.checkNow()
        message.value = updates.state.value.message
    }
    fun setAutoUpdates(enabled: Boolean) = action { updates.setAutoUpdates(enabled) }
    fun prepareMarketInstall(packageId: String) = action {
        discardPending()
        val prepared = updates.prepareMarketInstall(packageId)
        pendingUpdate.value = prepared
        pending.value = prepared.plugin
    }
    fun prepareUpdate(packageId: String) = action {
        discardPending()
        val prepared = updates.prepareUpdate(packageId)
        pendingUpdate.value = prepared
        pending.value = prepared.plugin
    }
    fun prepareCompatibilityMarketInstall(id: String) = action {
        discardPending()
        val item = compatibilityMarket.value.firstOrNull { it.entry.id == id }
            ?: throw SourceException(SourceErrorCode.UNAVAILABLE)
        val entry = item.entry
        preparingCompatibilityId.value = id
        try {
            val prepared = manager.inspectMarketScript(entry, item.installedManifest) { compatibleSources.download(entry, it) }
            showPreparedImport(prepared, item.installedPackageId)
        } finally {
            preparingCompatibilityId.value = null
        }
    }
    fun cancelImport() {
        linkInspection?.cancel()
        linkInspection = null
        viewModelScope.launch { withContext(NonCancellable) { discardPending() } }
    }
    private suspend fun discardPending() {
        val prepared = pending.value
        val update = pendingUpdate.value
        pending.value = null
        pendingUpdate.value = null
        invalidImportDomains.value = false
        if (update != null) updates.discardPrepared(update)
        else if (prepared != null) manager.discardPrepared(prepared)
    }
    fun install(compatibilityDomains: List<String>? = null, onInstalled: (InstalledPlugin) -> Unit = {}) = action {
        var prepared = pending.value ?: return@action
        if (compatibilityDomains != null) {
            val reviewed = try {
                manager.withCompatibilityDomains(prepared, compatibilityDomains)
            } catch (error: SourceException) {
                if (error.code != SourceErrorCode.PERMISSION_DENIED) throw error
                invalidImportDomains.value = true
                return@action
            }
            if (pending.value !== prepared) {
                if (reviewed !== prepared) manager.discardPrepared(reviewed)
                return@action
            }
            if (reviewed !== prepared) {
                pending.value = reviewed
                withContext(NonCancellable) { manager.discardPrepared(prepared) }
                prepared = reviewed
            }
        }
        val installed = pendingUpdate.value?.let { updates.installReviewed(it) }
            ?: manager.install(prepared, approved = true)
        includePlayableFallbacks()
        pending.value = null
        pendingUpdate.value = null
        invalidImportDomains.value = false
        editing.value?.takeIf { it.manifest.id == prepared.manifest.id }?.let {
            editing.value = manager.installed.value.find { installed -> installed.manifest.id == it.manifest.id }
        }
        resolver.invalidate()
        onInstalled(installed)
    }
    fun enabled(plugin: InstalledPlugin, enabled: Boolean) = action {
        manager.setEnabled(plugin.manifest.id, enabled)
        includePlayableFallbacks()
        if (editing.value?.manifest?.id == plugin.manifest.id) {
            editing.value = manager.installed.value.find { it.manifest.id == plugin.manifest.id }
        }
        resolver.invalidate()
    }
    fun uninstall(plugin: InstalledPlugin, onRemoved: () -> Unit = {}) = action {
        manager.uninstall(plugin.manifest.id)
        resolver.invalidate()
        onRemoved()
    }
    fun edit(plugin: InstalledPlugin) = action {
        configuration.value = manager.configuration(plugin.manifest.id)
        editing.value = plugin
    }
    fun saveConfiguration(onSaved: () -> Unit = {}) = action {
        val plugin = editing.value ?: return@action
        val values = if (plugin.manifest.compatibility == null) configuration.value.toMap() else {
            val declaredKeys = plugin.manifest.config.map { it.key }.toSet()
            configuration.value.filterKeys { it in declaredKeys }
        }
        if (values != manager.configuration(plugin.manifest.id)) manager.configure(plugin.manifest.id, values)
        includePlayableFallbacks()
        resolver.invalidate()
        onSaved()
    }
    fun saveCompatibilityDomains(plugin: InstalledPlugin, domains: List<String>, onSaved: () -> Unit) = action {
        invalidCompatibilityDomains.value = false
        val configured = try { manager.configureCompatibilityDomains(plugin, domains) }
        catch (error: SourceException) {
            if (error.code != SourceErrorCode.PERMISSION_DENIED) throw error
            invalidCompatibilityDomains.value = true
            return@action
        }
        if (editing.value?.manifest?.id == configured.manifest.id) editing.value = configured
        resolver.invalidate()
        onSaved()
    }
    fun useMusicFreeForSearch(plugin: InstalledPlugin) = action {
        val provider = registry.provider(plugin.manifest.providerId) as? ScriptMusicProvider
        if (provider == null || provider.manifest.compatibility != "musicfree" || SourceCapability.SEARCH !in provider.capabilities) {
            throw SourceException(SourceErrorCode.UNAVAILABLE)
        }
        preferences.update { it.copy(preferredSearchProvider = provider.id) }
    }
    fun login(providerId: String, method: String, unavailableMessage: String? = null) = action {
        try {
            features.bind(providerId, "source-login:${java.util.UUID.randomUUID()}").login(method)
        } catch (error: SourceException) {
            if (error.code != SourceErrorCode.UNAVAILABLE || unavailableMessage == null) throw error
            message.value = unavailableMessage
            return@action
        }
        includePlayableFallbacks()
        resolver.invalidate()
    }
    private suspend fun includePlayableFallbacks() {
        preferences.update { settings ->
            settings.copy(fallbackOrder = (settings.fallbackOrder + registry.playable().map { it.instanceId.value }).distinct())
        }
    }
    fun update(transform: (SourceSettings) -> SourceSettings) = action { preferences.update(transform) }
    /** Glasmio calls this once a drag settles, with every visible instance in its new position. */
    fun reorderFallbackOrder(instanceIds: List<String>) {
        val reordered = orderedPlayableInstances(instanceIds, registry.playable().map { it.instanceId.value })
        if (reordered == mutableFallbackOrder.value) return
        pendingFallbackOrder = reordered
        pendingPersistedOrder = null
        mutableFallbackOrder.value = reordered
        val version = ++fallbackOrderVersion
        viewModelScope.launch {
            var stored: List<String>? = null
            var changed = false
            var committed = false
            try {
                fallbackOrderMutex.withLock {
                    if (version != fallbackOrderVersion) return@withLock
                    preferences.update { settings ->
                        val completeOrder = mergeFallbackOrder(settings.fallbackOrder, reordered)
                        stored = completeOrder
                        changed = completeOrder != settings.fallbackOrder
                        if (version == fallbackOrderVersion) pendingPersistedOrder = completeOrder
                        settings.copy(fallbackOrder = completeOrder)
                    }
                    committed = true
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                if (version == fallbackOrderVersion) message.value = context.getString(sourceErrorResource((error as? SourceException)?.code))
            } finally {
                if (version == fallbackOrderVersion) {
                    if (committed) stored?.let { savedFallbackOrder = it }
                    if (!committed || !changed) {
                        pendingFallbackOrder = null
                        pendingPersistedOrder = null
                    }
                    refreshFallbackOrder()
                }
            }
        }
    }

    private fun refreshFallbackOrder() {
        mutableFallbackOrder.value = orderedPlayableInstances(
            pendingFallbackOrder ?: savedFallbackOrder,
            registry.playable().map { it.instanceId.value },
        )
    }
    fun chooseMatch(pending: PendingSourceMatch, candidate: MatchCandidate) = action {
        preferences.bind(pending.origin, candidate.track.ref)
        resolver.invalidate()
        message.value = context.getString(R.string.source_match_saved)
    }
}

internal fun orderedPlayableInstances(order: List<String>, playable: List<String>): List<String> {
    val available = playable.toSet()
    return (order.filter { it in available } + playable).distinct()
}

/** Preserve unavailable instances so disabling or reinstalling a source does not discard its slot. */
internal fun mergeFallbackOrder(saved: List<String>, reordered: List<String>): List<String> {
    val visible = reordered.distinct()
    val visibleIds = visible.toSet()
    var next = 0
    return (saved.distinct().map { id -> if (id in visibleIds) visible[next++] else id } + visible.drop(next)).distinct()
}

@androidx.compose.runtime.Composable
internal fun sourceErrorMessage(code: SourceErrorCode?): String =
    androidx.compose.ui.res.stringResource(sourceErrorResource(code))

@androidx.annotation.StringRes
internal fun sourceErrorResource(code: SourceErrorCode?): Int = when (code) {
    SourceErrorCode.AUTH_REQUIRED, SourceErrorCode.AUTH_EXPIRED -> R.string.source_auth_error
    SourceErrorCode.TIMEOUT -> R.string.source_timeout_error
    SourceErrorCode.UNSUPPORTED -> R.string.source_unsupported_error
    SourceErrorCode.MISSING_PROVIDER -> R.string.source_missing_error
    SourceErrorCode.NOT_FOUND, SourceErrorCode.UNAVAILABLE -> R.string.source_no_audio_error
    SourceErrorCode.AMBIGUOUS_MATCH -> R.string.source_ambiguous_error
    SourceErrorCode.INVALID_RESPONSE, SourceErrorCode.PLUGIN -> R.string.source_invalid_error
    else -> R.string.source_generic_error
}
