package com.ljyh.mei.ui.screen.source

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import com.ljyh.mei.R
import com.ljyh.mei.source.script.ScriptMusicProvider
import com.ljyh.mei.source.script.supportsSourceQrLogin
import com.ljyh.mei.source.api.*
import com.ljyh.mei.source.core.*
import com.ljyh.mei.source.script.InstalledPlugin
import com.ljyh.mei.source.script.PluginManifest
import com.ljyh.mei.source.script.ScriptNetworkPolicy
import com.ljyh.mei.source.update.SourceMarketItem
import com.ljyh.mei.source.update.SourceUpdateReviewReason
import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.component.MeiloXSwitch
import com.ljyh.mei.ui.component.utils.rememberAlertContent
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.navigation.meiloxHeaderAction
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.ui.screen.search.browsableProviders
import com.ljyh.mei.ui.screen.search.searchableProviders
import io.github.neoruaa.glasmio.ui.*
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.LocalGlassColors
import android.content.res.Resources
import androidx.compose.ui.platform.LocalResources
import java.util.Locale

@Composable
fun SourceManagementScreen(
    viewModel: SourceManagementViewModel = hiltViewModel(),
    pluginId: String? = null,
    market: Boolean = false,
) {
    val resources = LocalResources.current
    val settings by viewModel.settings.collectAsState()
    val providers by viewModel.providers.collectAsState()
    val plugins by viewModel.plugins.collectAsState()
    val startupError by viewModel.startupError.collectAsState()
    val pending by viewModel.pending.collectAsState()
    val pendingUpdate by viewModel.pendingUpdate.collectAsState()
    val updateState by viewModel.updateState.collectAsState()
    val compatibilityMarket by viewModel.compatibilityMarket.collectAsState()
    val preparingCompatibilityId by viewModel.preparingCompatibilityId.collectAsState()
    val refreshingCompatibilityMarket by viewModel.refreshingCompatibilityMarket.collectAsState()
    val marketRefreshFailed by viewModel.marketRefreshFailed.collectAsState()
    val message by viewModel.message.collectAsState()
    val busy by viewModel.busy.collectAsState()
    val linkImportFailed by viewModel.linkImportFailed.collectAsState()
    val invalidImportDomains by viewModel.invalidImportDomains.collectAsState()
    val invalidCompatibilityDomains by viewModel.invalidCompatibilityDomains.collectAsState()
    val editing by viewModel.editing.collectAsState()
    val configuration by viewModel.configuration.collectAsState()
    val pendingMatch by viewModel.resolver.pendingMatch.collectAsState()
    val attempts by viewModel.resolver.lastAttempts.collectAsState()
    val displayedOrder by viewModel.fallbackOrder.collectAsState()
    val nav = LocalNavController.current
    val padding = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { viewModel.inspect(it, replacingId = pluginId) }
    }
    val ready = searchableProviders(providers)
    val browseReady = browsableProviders(providers)
    val providersByInstance = providers.associateBy { it.instanceId.value }
    val availablePlugin = plugins.firstOrNull { it.manifest.id == pluginId }
    val plugin = availablePlugin
    val configurationReady = editing?.manifest?.id == pluginId
    var removing by remember { mutableStateOf(false) }
    var showLinkImport by remember { mutableStateOf(false) }
    var importLink by remember { mutableStateOf(TextFieldValue()) }
    var networkReview by remember(pluginId, plugin?.revision, plugin?.manifest) { mutableStateOf<InstalledPlugin?>(null) }
    var networkDraft by remember(pluginId) { mutableStateOf(TextFieldValue()) }
    val update = updateState.items.firstOrNull { it.entry.packageId == pluginId && it.updateAvailable }
    val working = busy || updateState.checking || updateState.busyPackageId != null
    val refreshing = updateState.checking || (market && refreshingCompatibilityMarket)
    val reviewHeight = (LocalConfiguration.current.screenHeightDp.dp * 0.4f).coerceAtMost(360.dp)
    val openLinkImport = {
        importLink = TextFieldValue()
        viewModel.linkImportFailed.value = false
        showLinkImport = true
    }
    val marketTitle = stringResource(R.string.source_market_title)
    LaunchedEffect(pluginId, availablePlugin?.manifest?.id) {
        if (pluginId != null && availablePlugin != null) viewModel.edit(availablePlugin)
    }
    LaunchedEffect(market) { if (market) viewModel.refreshMarket() }
    LaunchedEffect(pending != null) { if (pending != null) showLinkImport = false }

    MeiloXPinnedListPage(
        title = if (market) marketTitle else plugin?.manifest?.name ?: resources.getString(R.string.source_management),
        onNavigateBack = nav::navigateUp,
        bottomPadding = padding.calculateBottomPadding(),
        actions = {
            if (pluginId == null) listOf(meiloxHeaderAction(
                key = if (market) "source-market-refresh" else "source-check-updates",
                contentDescription = if (market) stringResource(R.string.source_market_refresh) else resources.getString(R.string.about_check_updates),
                onClick = if (market) viewModel::refreshMarket else viewModel::checkUpdates,
                enabled = !working && !refreshing,
            ) {
                if (refreshing) MeiloXProgressIndicator(size = 18.dp)
                else SfIcon("arrow.clockwise", null)
            }) else emptyList()
        },
    ) {
        if (!market && pluginId == null && startupError != null) item("source-startup-error") {
            GlasmioGroupedList { GlasmioListRow(startupError!!, onClick = viewModel::reload) }
        }
        if (market) {
            if (marketRefreshFailed && !refreshing) item("source-market-load-error") {
                GlasmioGroupedList {
                    GlasmioListRow(stringResource(R.string.source_market_partial), showDisclosure = false, onClick = viewModel::refreshMarket)
                }
            } else if (updateState.items.isEmpty() && compatibilityMarket.isEmpty()) item("source-market-empty") {
                if (working || refreshing) Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    MeiloXProgressIndicator()
                } else GlasmioGroupedList {
                    GlasmioListRow(stringResource(R.string.source_market_empty), showDisclosure = false)
                }
            }
            val packaged = updateState.items.groupBy { it.entry.isOfficial }
            val compatible = compatibilityMarket.groupBy { it.entry.isOfficial }
            for (official in listOf(true, false)) {
                val sources = packaged[official].orEmpty()
                val scripts = compatible[official].orEmpty()
                if (sources.isEmpty() && scripts.isEmpty()) continue
                item(if (official) "source-market-official" else "source-market-third-party") {
                    SourceMarketGroup(stringResource(if (official) R.string.source_market_official else R.string.source_market_third_party)) {
                        sources.forEach { item ->
                            PackagedSourceMarketRow(item, updateState.busyPackageId, working, viewModel)
                        }
                        scripts.forEach { item ->
                            val entry = item.entry
                            val installedId = item.installedPackageId
                            SourceMarketRow(
                                title = entry.name,
                                subtitle = listOfNotNull(compatibilityBrand(entry.format), entry.version).joinToString(" · "),
                                installed = installedId != null,
                                updateAvailable = item.updateAvailable,
                                enabled = !busy,
                                processing = preparingCompatibilityId == entry.id,
                                onClick = {
                                    if (item.updateAvailable || installedId == null) viewModel.prepareCompatibilityMarketInstall(entry.id)
                                    else Screen.SourcePluginSettings.navigate(nav) { addPath(Uri.encode(installedId)) }
                                },
                            )
                        }
                    }
                }
            }
        } else if (pluginId != null) {
            if (plugin != null && configurationReady) {
                item {
                    val isCompatible = plugin.manifest.compatibility != null
                    val isMusicFree = plugin.manifest.compatibility == "musicfree"
                    val configurationFields: @Composable () -> Unit = {
                        plugin.manifest.config.forEach { field ->
                            GlasmioTextField(
                                value = configuration[field.key].orEmpty(),
                                onValueChange = { viewModel.configuration.value = configuration + (field.key to it) },
                                modifier = Modifier.semantics { contentDescription = field.label },
                                placeholder = field.label,
                                enabled = !working,
                                visualTransformation = if (field.secret) PasswordVisualTransformation() else VisualTransformation.None,
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = if (field.secret) KeyboardType.Password else KeyboardType.Text,
                                    autoCorrectEnabled = false,
                                ),
                            )
                        }
                        GlasmioListRow(
                            title = stringResource(R.string.source_plugin_save_configuration),
                            enabled = !working,
                            showDisclosure = !isCompatible,
                            onClick = { viewModel.saveConfiguration { if (!isCompatible) nav.navigateUp() } },
                        )
                    }
                    val packageActions: @Composable () -> Unit = {
                        GlasmioListRow(title = resources.getString(R.string.source_update_file), enabled = !working, onClick = { importer.launch(arrayOf("*/*")) })
                        GlasmioListRow(title = stringResource(R.string.source_update_from_link), enabled = !working, onClick = openLinkImport)
                        GlasmioListRow(title = resources.getString(R.string.source_remove_source), enabled = !working, onClick = { removing = true })
                    }
                    Column {
                        GlasmioGroupedList {
                            GlasmioListRow(title = resources.getString(R.string.source_version), subtitle = plugin.manifest.version, showDisclosure = false)
                            update?.let { available ->
                                GlasmioListRow(title = resources.getString(R.string.source_update_version, available.entry.version), enabled = !working,
                                    onClick = { viewModel.prepareUpdate(available.entry.packageId) })
                            }
                            GlasmioListRow(title = resources.getString(R.string.source_status), subtitle = if (plugin.status == SourceStatus.FAILED) resources.getString(R.string.source_execution_failed) else resources.statusLabel(plugin.status), showDisclosure = false)
                            GlasmioListRow(
                                title = resources.getString(R.string.source_capabilities),
                                subtitle = compatibilityLabel(plugin.manifest) ?: resources.capabilityLabel(plugin.manifest.capabilities),
                                showDisclosure = false,
                            )
                            val isLx = plugin.manifest.compatibility == "lx"
                            val enableLabel = stringResource(if (isLx) R.string.source_enable_lx else R.string.source_plugin_enable)
                            GlasmioListRow(
                                title = enableLabel,
                                subtitle = if (isLx && !settings.autoFallbackEnabled) stringResource(R.string.source_enable_lx_detail) else null,
                                showDisclosure = false,
                                trailing = {
                                    MeiloXSwitch(plugin.enabled, { viewModel.enabled(plugin, it) },
                                        Modifier.semantics { contentDescription = enableLabel }, enabled = !working)
                                },
                            )
                            if (isMusicFree && plugin.status == SourceStatus.READY) {
                                val isDefault = settings.preferredSearchProvider == plugin.manifest.providerId
                                GlasmioListRow(
                                    title = stringResource(if (isDefault) R.string.source_search_default_current else R.string.source_search_set_default),
                                    systemName = "magnifyingglass",
                                    enabled = !working,
                                    showDisclosure = false,
                                    onClick = if (isDefault) null else ({ viewModel.useMusicFreeForSearch(plugin) }),
                                )
                            }
                            if (isCompatible) {
                                GlasmioListRow(
                                    title = stringResource(R.string.source_network_permissions),
                                    subtitle = plugin.requestedDomain?.let { stringResource(R.string.source_network_requested_domain, it) }
                                        ?: plugin.manifest.permissions.network.joinToString().ifEmpty {
                                        stringResource(R.string.source_network_domains_none)
                                    },
                                    systemName = "network",
                                    enabled = !working,
                                    onClick = {
                                        networkDraft = TextFieldValue((plugin.manifest.permissions.network +
                                            listOfNotNull(plugin.requestedDomain?.let(ScriptNetworkPolicy::suggestedCompatibilityGrant))).distinct().joinToString())
                                        viewModel.invalidCompatibilityDomains.value = false
                                        networkReview = plugin
                                    },
                                )
                            }
                            val loginActions = plugin.manifest.features["login"].orEmpty()
                            val wechat = "wechatWebLogin" in loginActions
                            val loginEnabled = !working && plugin.status == SourceStatus.READY
                            if ("appQrLogin" in loginActions) {
                                val failureMessage = stringResource(R.string.qq_music_login_qr_failed)
                                GlasmioListRow(title = stringResource(R.string.source_login_qr), systemName = "qrcode", enabled = loginEnabled,
                                    onClick = { viewModel.login(plugin.manifest.providerId, "appQrLogin", failureMessage) })
                            } else if (supportsSourceQrLogin(loginActions)) {
                                val provider = providers.firstOrNull { it.id == plugin.manifest.providerId } as? ScriptMusicProvider
                                SourceQrLoginRow(provider, viewModel.features, loginEnabled, onAuthenticated = viewModel.resolver::invalidate)
                            }
                            if ("webLogin" in loginActions) {
                                GlasmioListRow(title = if (wechat) stringResource(R.string.source_login_qq) else resources.getString(R.string.source_web_login),
                                    systemName = "globe", enabled = loginEnabled,
                                    onClick = { viewModel.login(plugin.manifest.providerId, "webLogin") })
                            }
                            if (wechat) {
                                GlasmioListRow(title = stringResource(R.string.source_login_wechat),
                                    systemName = "qrcode", enabled = loginEnabled,
                                    onClick = { viewModel.login(plugin.manifest.providerId, "wechatWebLogin") })
                            }
                            if (!isCompatible) {
                                configurationFields()
                                packageActions()
                            }
                        }
                        if (isCompatible && plugin.manifest.config.isNotEmpty()) {
                            GlasmioSectionTitle(stringResource(R.string.source_plugin_configuration), Modifier.semantics { heading() })
                            GlasmioGroupedList { configurationFields() }
                        } else if (isMusicFree) {
                            GlasmioGroupedTableFooter(stringResource(R.string.source_musicfree_no_configuration))
                        }
                        plugin.manifest.description?.takeIf(String::isNotBlank)?.let { GlasmioGroupedTableFooter(it) }
                        if (isCompatible) {
                            Spacer(Modifier.height(20.dp))
                            GlasmioGroupedList { packageActions() }
                        }
                    }
                }
            } else {
                item {
                    if (busy) {
                        Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                            MeiloXProgressIndicator()
                        }
                    } else GlasmioGroupedList {
                        GlasmioListRow(
                            title = if (plugin == null) resources.getString(R.string.source_missing) else resources.getString(R.string.source_reload_config),
                            showDisclosure = false,
                            onClick = plugin?.let { installed -> { viewModel.edit(installed) } },
                        )
                    }
                }
            }
        } else {
            item { GlasmioGroupedList {
                GlasmioListRow(title = marketTitle, systemName = "square.grid.2x2", enabled = !working,
                    onClick = { Screen.SourceMarket.navigate(nav) })
                GlasmioListRow(title = resources.getString(R.string.source_import_file), systemName = "square.and.arrow.down", enabled = !working, onClick = { importer.launch(arrayOf("*/*")) })
                GlasmioListRow(title = stringResource(R.string.source_import_from_link), systemName = "link", enabled = !working, onClick = openLinkImport)
                plugins.forEach { installed ->
                    GlasmioListRow(
                        title = installed.manifest.name,
                        subtitle = listOfNotNull(compatibilityBrand(installed.manifest.compatibility), installed.manifest.version,
                            resources.statusLabel(installed.status)).joinToString(" · "),
                        onClick = { Screen.SourcePluginSettings.navigate(nav) { addPath(Uri.encode(installed.manifest.id)) } },
                    )
                }
            } }
            item { GlasmioGroupedList {
                ProviderSetting(resources.getString(R.string.source_default_browse), settings.preferredBrowseProvider, browseReady) { id -> viewModel.update { it.copy(preferredBrowseProvider = id) } }
                ProviderSetting(resources.getString(R.string.source_default_search), settings.preferredSearchProvider, ready) { id -> viewModel.update { it.copy(preferredSearchProvider = id) } }
            } }
            item { GlasmioGroupedList {
                GlasmioListRow(title = resources.getString(R.string.source_auto_update), showDisclosure = false, trailing = {
                    MeiloXSwitch(updateState.autoUpdates, viewModel::setAutoUpdates, enabled = !working)
                })
                GlasmioListRow(title = resources.getString(R.string.source_auto_switch), showDisclosure = false, trailing = {
                    MeiloXSwitch(settings.autoFallbackEnabled, { checked -> viewModel.update { it.copy(autoFallbackEnabled = checked) } })
                })
                GlasmioListRow(title = resources.getString(R.string.source_prefer_original), showDisclosure = false, trailing = {
                    MeiloXSwitch(settings.preferOriginalProvider, { checked -> viewModel.update { it.copy(preferOriginalProvider = checked) } })
                })
                GlasmioListRow(
                    title = stringResource(R.string.source_allow_alternate_versions),
                    subtitle = stringResource(R.string.source_allow_alternate_versions_detail),
                    showDisclosure = false,
                    trailing = {
                        MeiloXSwitch(settings.allowAlternateVersions, { checked ->
                            viewModel.update { it.copy(allowAlternateVersions = checked) }
                        })
                    },
                )
            } }
            displayedOrder?.takeIf { it.isNotEmpty() }?.let { order ->
                item {
                    val title = when {
                        !settings.autoFallbackEnabled -> R.string.source_order_when_enabled
                        settings.preferOriginalProvider -> R.string.source_order_after_original
                        else -> R.string.source_playback_order
                    }
                    Text(stringResource(title), Modifier.padding(start = 16.dp, top = 12.dp))
                }
                item {
                    GlasmioReorderableGroup(
                        items = order,
                        onReorder = viewModel::reorderFallbackOrder,
                        dragHandleContentDescription = stringResource(R.string.reorder_drag_handle),
                        moveUpLabel = stringResource(R.string.move_up),
                        moveDownLabel = stringResource(R.string.move_down),
                    ) { instanceId ->
                        Text(providersByInstance[instanceId]?.displayName ?: instanceId, modifier = Modifier.weight(1f))
                    }
                }
            }
            pendingMatch?.let { match ->
                item { Text(resources.getString(R.string.source_confirm_match, match.originTitle.ifBlank { match.origin.trackId }), Modifier.padding(start = 16.dp, top = 12.dp)) }
                item { GlasmioGroupedList {
                    match.candidates.forEach { candidate ->
                        GlasmioListRow(
                            title = candidate.track.title,
                            subtitle = candidate.track.artists.joinToString { it.name } + " · " + candidate.track.album.title,
                            onClick = { viewModel.chooseMatch(match, candidate) },
                        )
                    }
                    GlasmioListRow(title = resources.getString(R.string.source_defer_match), onClick = viewModel.resolver::dismissPendingMatch)
                } }
            }
            if (attempts.isNotEmpty()) {
                item { Text(resources.getString(R.string.source_recent_attempts), Modifier.padding(start = 16.dp, top = 12.dp)) }
                item { GlasmioGroupedList {
                    attempts.forEach { attempt ->
                        GlasmioListRow(
                            title = providers.find { it.instanceId == attempt.instanceId }?.displayName ?: attempt.instanceId.value,
                            subtitle = attempt.error?.let { sourceErrorMessage(it) } ?: resources.getString(R.string.source_playable),
                            showDisclosure = false,
                        )
                    }
                } }
            }
        }
    }
    val displayedReview = rememberAlertContent(pending?.let { it to pendingUpdate })
    val showingReview = rememberAlertContent(if (pending != null) true else if (showLinkImport) false else null) == true
    val reviewing = pending != null
    val manifest = displayedReview?.first?.manifest?.takeIf { showingReview }
    val compatibility = manifest?.compatibility != null
    val importBusy = if (reviewing && compatibility) busy else working
    val updating = manifest != null && plugins.any { it.manifest.id == manifest.id }
    var domains by remember(manifest) { mutableStateOf(TextFieldValue(manifest?.permissions?.network.orEmpty().joinToString())) }
    val url = importLink.text.trim()
    val validLink = url.length in 8..8192 && (url.startsWith("https://", ignoreCase = true) || url.startsWith("http://", ignoreCase = true))
    fun dismissImport() {
        if (reviewing && busy) return
        showLinkImport = false
        viewModel.cancelImport()
    }
    fun inspectLink() {
        if (showLinkImport && !working && validLink) viewModel.inspectLink(url, replacingId = pluginId)
    }
    GlasmioAlertDialog(
        visible = reviewing || showLinkImport,
        onDismissRequest = ::dismissImport,
        title = manifest?.name ?: stringResource(if (pluginId == null) R.string.source_import_from_link else R.string.source_update_from_link),
        message = if (!showingReview && linkImportFailed) stringResource(R.string.source_import_link_failed) else null,
        buttons = listOf(
            GlasmioAlertButtonSpec(stringResource(R.string.cancel), role = GlasmioAlertButtonRole.Cancel, enabled = !reviewing || !busy, onClick = ::dismissImport),
            GlasmioAlertButtonSpec(
                label = stringResource(when {
                    working && !showingReview -> R.string.source_import_checking
                    !showingReview -> R.string.source_import_review
                    updating -> R.string.source_import_update
                    else -> R.string.source_import_install
                }),
                enabled = !importBusy && (reviewing || showLinkImport && validLink),
                onClick = {
                    if (reviewing) {
                        viewModel.install(if (compatibility) parseCompatibilityDomains(domains.text) else null) { installed ->
                            val configure = installed.status == SourceStatus.NEEDS_CONFIGURATION ||
                                !updating && installed.manifest.compatibility != null
                            if (configure && pluginId != installed.manifest.id) {
                                Screen.SourcePluginSettings.navigate(nav) { addPath(Uri.encode(installed.manifest.id)) }
                            }
                        }
                    } else inspectLink()
                },
            ),
        ),
    ) {
        val focus = LocalFocusManager.current
        LaunchedEffect(showingReview, busy) { focus.clearFocus() }
        if (manifest == null) {
            val linkFieldLabel = stringResource(R.string.source_import_link_field)
            GlasmioAlertFieldGroup {
                GlasmioAlertTextField(
                    value = importLink,
                    onValueChange = {
                        if (!working && it.text.length <= 8192) {
                            importLink = it
                            viewModel.linkImportFailed.value = false
                        }
                    },
                    placeholder = "https://",
                    modifier = Modifier.semantics { contentDescription = linkFieldLabel },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go, autoCorrectEnabled = false),
                    keyboardActions = KeyboardActions(onGo = { if (validLink && !working) { focus.clearFocus(); inspectLink() } }),
                )
            }
        } else {
            Column(Modifier.fillMaxWidth().heightIn(max = reviewHeight).verticalScroll(rememberScrollState())) {
                Text(
                    resources.pluginReviewText(manifest, displayedReview?.second?.reviewReasons.orEmpty(),
                        displayedReview?.second?.entry?.repository ?: displayedReview?.first?.marketRepository,
                        compatibilityLabel(manifest)),
                    style = IosTypography.body,
                    color = LocalGlassColors.current.content,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                )
                if (compatibility) {
                    Spacer(Modifier.height(12.dp))
                    SourceDomainField(domains, importBusy, invalidImportDomains) {
                        domains = it
                        viewModel.invalidImportDomains.value = false
                    }
                } else Spacer(Modifier.height(24.dp))
            }
        }
    }
    val dismissNetwork = { if (!busy) networkReview = null }
    GlasmioAlertDialog(
        visible = networkReview != null,
        onDismissRequest = dismissNetwork,
        title = stringResource(R.string.source_network_permissions),
        message = networkReview?.requestedDomain?.let { stringResource(R.string.source_network_requested_domain, it) },
        buttons = listOf(
            GlasmioAlertButtonSpec(stringResource(R.string.cancel), role = GlasmioAlertButtonRole.Cancel, enabled = !busy, onClick = dismissNetwork),
            GlasmioAlertButtonSpec(
                stringResource(R.string.source_network_save),
                enabled = !working,
                onClick = {
                    networkReview?.let { installed ->
                        viewModel.saveCompatibilityDomains(installed, parseCompatibilityDomains(networkDraft.text)) { networkReview = null }
                    }
                },
            ),
        ),
    ) {
        SourceDomainField(networkDraft, working, invalidCompatibilityDomains) {
            networkDraft = it
            viewModel.invalidCompatibilityDomains.value = false
        }
    }
    GlasmioAlertDialog(
        visible = removing && plugin != null,
        onDismissRequest = { removing = false },
        title = resources.getString(R.string.source_remove_prompt),
        message = resources.getString(R.string.source_remove_detail),
        buttons = listOf(
            GlasmioAlertButtonSpec(resources.getString(R.string.cancel), role = GlasmioAlertButtonRole.Cancel, onClick = { removing = false }),
            GlasmioAlertButtonSpec(resources.getString(R.string.source_remove), onClick = {
                removing = false
                plugin?.let { installed -> viewModel.uninstall(installed) { nav.navigateUp() } }
            }),
        ),
    )
    GlasmioAlertDialog(
        visible = message != null,
        onDismissRequest = { viewModel.message.value = null },
        title = resources.getString(R.string.source_management), message = message.orEmpty(),
        buttons = listOf(GlasmioAlertButtonSpec(resources.getString(R.string.source_ok), onClick = { viewModel.message.value = null })),
    )
}

@Composable
private fun SourceMarketGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        GlasmioSectionTitle(title, Modifier.semantics { heading() })
        GlasmioGroupedList(content = content)
    }
}

@Composable
private fun PackagedSourceMarketRow(
    item: SourceMarketItem,
    busyPackageId: String?,
    working: Boolean,
    viewModel: SourceManagementViewModel,
) {
    val nav = LocalNavController.current
    val installed = item.installedVersion != null
    val packageId = item.entry.packageId
    SourceMarketRow(
        title = item.entry.name,
        subtitle = item.entry.version,
        installed = installed,
        updateAvailable = item.updateAvailable,
        enabled = !working,
        processing = busyPackageId == packageId,
        onClick = {
            when {
                item.updateAvailable -> viewModel.prepareUpdate(packageId)
                !installed -> viewModel.prepareMarketInstall(packageId)
                else -> Screen.SourcePluginSettings.navigate(nav) { addPath(Uri.encode(packageId)) }
            }
        },
    )
}

@Composable
private fun SourceMarketRow(
    title: String,
    subtitle: String,
    installed: Boolean,
    updateAvailable: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    processing: Boolean = false,
) {
    GlasmioListRow(
        title = title,
        subtitle = subtitle,
        enabled = enabled,
        trailing = {
            GlasmioListRowText(stringResource(when {
                processing -> R.string.source_import_checking
                updateAvailable -> R.string.source_import_update
                installed -> R.string.source_market_installed
                else -> R.string.source_import_install
            }), secondary = true)
        },
        onClick = onClick,
    )
}

@Composable
private fun SourceDomainField(value: TextFieldValue, working: Boolean, invalid: Boolean, onChange: (TextFieldValue) -> Unit) {
    val label = stringResource(R.string.source_import_domains)
    Text(label, style = IosTypography.footnote, color = LocalGlassColors.current.secondaryContent,
        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp))
    GlasmioAlertFieldGroup {
        GlasmioAlertTextField(
            value = value,
            onValueChange = { if (!working && it.text.length <= 8192) onChange(it) },
            placeholder = "api.example.com, audio.example.com",
            modifier = Modifier.semantics { contentDescription = label },
            singleLine = false,
            maxLines = 2,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        )
    }
    if (invalid) Text(
        stringResource(R.string.source_import_domains_invalid), style = IosTypography.footnote,
        color = LocalGlassColors.current.destructive, modifier = Modifier.padding(horizontal = 8.dp),
    )
}

private fun compatibilityBrand(format: String?): String? = when (format) {
    "lx" -> "LX"
    "musicfree" -> "MusicFree"
    else -> null
}

private fun parseCompatibilityDomains(text: String): List<String> = text.split(Regex("[\\s,，、;；]+"))
    .filter(String::isNotBlank).map { it.lowercase(Locale.ROOT) }.distinct()

@Composable
private fun compatibilityLabel(manifest: PluginManifest): String? = when (manifest.compatibility) {
    "lx" -> stringResource(R.string.source_format_lx)
    "musicfree" -> stringResource(R.string.source_format_musicfree)
    else -> null
}

@Composable
private fun ProviderSetting(title: String, selected: String, providers: List<MusicProvider>, onSelected: (String) -> Unit) {
    val resources = LocalResources.current
    GlasmioListRow(title = title, showDisclosure = false, trailing = {
        GlasmioPopUpButton(selected, providers.map { it.id }, onSelected, label = { id -> providers.find { it.id == id }?.displayName ?: resources.getString(R.string.source_unavailable) })
    })
}
private fun Resources.pluginReviewText(manifest: PluginManifest, reasons: List<SourceUpdateReviewReason>, repository: String?, compatibilityLabel: String?): String = buildList {
    add("${manifest.author} · ${manifest.version}")
    repository?.let { add(getString(R.string.source_repository, it)) }
    add(compatibilityLabel ?: capabilityLabel(manifest.capabilities))
    if (reasons.isNotEmpty()) add(getString(R.string.source_review_changes, reasons.distinct().joinToString(getString(R.string.source_list_separator)) { reason -> when (reason) {
        SourceUpdateReviewReason.UNKNOWN_ORIGIN -> getString(R.string.source_unknown_origin)
        SourceUpdateReviewReason.REPOSITORY_CHANGED -> getString(R.string.source_repo_changed)
        SourceUpdateReviewReason.NETWORK -> getString(R.string.source_net_changed)
        SourceUpdateReviewReason.STORAGE -> getString(R.string.source_storage_changed)
        SourceUpdateReviewReason.NATIVE_SDK -> getString(R.string.source_sdk_changed)
        SourceUpdateReviewReason.EFFECTS -> getString(R.string.source_effects_changed)
        SourceUpdateReviewReason.LINKS -> getString(R.string.source_links_changed)
        SourceUpdateReviewReason.SESSION -> getString(R.string.source_session_changed)
        SourceUpdateReviewReason.CAPABILITIES -> getString(R.string.source_features_changed)
        SourceUpdateReviewReason.REQUIRED_CONFIGURATION -> getString(R.string.source_required_changed)
    } }))
    if (compatibilityLabel == null) add(if (manifest.permissions.network.isEmpty()) getString(R.string.source_no_network) else getString(R.string.source_network, manifest.permissions.network.joinToString()))
    if (manifest.permissions.storage) add(getString(R.string.source_storage))
    if (manifest.permissions.nativeSdks.isNotEmpty()) add(getString(R.string.source_sdk, manifest.permissions.nativeSdks.map { when (it) {
        "netease.transport" -> getString(R.string.source_transport)
        "netease.urs" -> getString(R.string.source_urs)
        "netease.securityHeaders" -> getString(R.string.source_headers)
        "netease.ursPuzzle", "netease.ursCaptcha" -> getString(R.string.source_puzzle)
        "netease.accountCaptcha" -> getString(R.string.source_captcha)
        "netease.history" -> getString(R.string.source_history)
        "qqmusic.qrLogin" -> getString(R.string.source_qq_qr)
        else -> it
    } }.distinct().joinToString(getString(R.string.source_list_separator))))
    if (manifest.permissions.effects.isNotEmpty()) add(getString(R.string.source_effects, manifest.permissions.effects.map { when (it) {
        "files.pick" -> getString(R.string.source_pick)
        "files.upload" -> getString(R.string.source_upload)
        "sdk.call" -> getString(R.string.source_call_sdk)
        "web.auth" -> getString(R.string.source_web_login)
        "web.page" -> getString(R.string.source_web_page)
        "qr.scan" -> getString(R.string.source_scan)
        "audio.capture" -> getString(R.string.source_record)
        "audio.fingerprint" -> getString(R.string.source_recognize)
        "sms.compose" -> getString(R.string.source_sms)
        else -> it
    } }.distinct().joinToString(getString(R.string.source_list_separator))))
    if (manifest.linkHosts.isNotEmpty()) add(getString(R.string.source_links, manifest.linkHosts.joinToString()))
    if (manifest.sessionKeys.isNotEmpty()) add(getString(R.string.source_store_session))
    if (manifest.sessionCookieNames.isNotEmpty()) add(getString(R.string.source_cookies, manifest.sessionCookieNames.values.flatten().distinct().joinToString()))
    manifest.config.filter { it.required }.takeIf { it.isNotEmpty() }?.let { fields -> add(getString(R.string.source_config, fields.joinToString { it.label })) }
    add(getString(R.string.source_trusted))
}.filter(String::isNotBlank).joinToString("\n")

private fun Resources.statusLabel(status: SourceStatus): String = when (status) {
    SourceStatus.READY -> getString(R.string.source_ready)
    SourceStatus.DISABLED -> getString(R.string.source_disabled)
    SourceStatus.NEEDS_CONFIGURATION -> getString(R.string.source_needs_config)
    SourceStatus.INCOMPATIBLE -> getString(R.string.source_incompatible)
    SourceStatus.FAILED -> getString(R.string.source_failed)
}
private fun Resources.capabilityLabel(capabilities: Set<String>): String = buildSet {
    if ("feed.home" in capabilities) add(getString(R.string.app_tab_home))
    if ("feed.discover" in capabilities) add(getString(R.string.podcast_discover))
    if ("catalog.search" in capabilities) add(getString(R.string.search_bar_search))
    if ("catalog.track" in capabilities) add(getString(R.string.library_page_songs))
    if ("album.get" in capabilities) add(getString(R.string.artist_albums))
    if ("artist.get" in capabilities) add(getString(R.string.search_type_artist))
    if ("playlist.get" in capabilities) add(getString(R.string.appearance_playlist))
    if ("account.get" in capabilities) add(getString(R.string.settings_account))
    if (capabilities.any { it.startsWith("library.") }) add(getString(R.string.app_tab_library))
    if ("track.like" in capabilities || "collection.save" in capabilities) add(getString(R.string.source_favorites))
    if (capabilities.any { it in PlaylistEditAction.entries.map(PlaylistEditAction::operation) }) add(getString(R.string.source_manage_playlists))
    if ("playback.resolve" in capabilities) add(getString(R.string.pip_play))
    if ("lyrics.get" in capabilities) add(getString(R.string.player_action_lyrics))
    if ("feature.invoke" in capabilities) add(getString(R.string.source_features))
}.joinToString(" · ")
