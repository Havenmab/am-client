package com.ljyh.mei.ui.screen.account

import io.github.neoruaa.glasmio.core.*
import io.github.neoruaa.glasmio.glass.*
import io.github.neoruaa.glasmio.icons.*
import io.github.neoruaa.glasmio.ui.*
import io.github.neoruaa.glasmio.scaffold.*

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.media3.common.util.UnstableApi
import coil3.compose.AsyncImage
import com.kyant.capsule.ContinuousRoundedRectangle
import com.ljyh.mei.R
import com.ljyh.mei.source.api.ProviderIds
import com.ljyh.mei.source.shared.OnlineAccountDetail as AccountDetail
import com.ljyh.mei.data.model.melox.AccountConnectionType
import com.ljyh.mei.source.shared.OnlineAccountPlaylist as AccountPlaylist
import com.ljyh.mei.source.shared.OnlineAccountProfile as AccountProfile
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.data.model.toMediaItem
import com.ljyh.mei.data.model.melox.ListeningStatsSummary
import com.ljyh.mei.source.shared.OnlineUserPlayRecord as UserPlayRecord
import com.ljyh.mei.source.shared.OnlineUserPlayRecordPage
import com.ljyh.mei.source.shared.SharedOnlineRepository
import com.ljyh.mei.source.shared.lostAccountAccess
import com.ljyh.mei.playback.queue.ListQueue
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioCard
import io.github.neoruaa.glasmio.glass.GlassEmphasis
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioSegmentedControl
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import com.ljyh.mei.ui.component.AccountNameWithMembership
import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.component.home.HomeCoverImage
import com.ljyh.mei.ui.component.item.GroupedSongRow
import com.ljyh.mei.ui.navigation.meiloxHeaderAction
import com.ljyh.mei.ui.navigation.MeiloXPinnedListPage
import com.ljyh.mei.ui.navigation.MeiloXPinnedPage
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.glass.InteractiveHighlight
import com.ljyh.mei.ui.local.LocalNavController
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.local.LocalPlayerConnection
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.ui.screen.main.library.component.groupedLazyItems
import io.github.neoruaa.glasmio.scaffold.GlasmioPullToRefreshBox
import dagger.hilt.android.lifecycle.HiltViewModel
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

data class AccountHomeState(
    val profile: AccountProfile? = null,
    val detail: AccountDetail? = null,
    val playlists: List<AccountPlaylist> = emptyList(),
    val loading: Boolean = true,
    val error: String? = null,
    val listeningSummary: ListeningStatsSummary? = null,
    val summaryLoading: Boolean = false,
    val hasListeningSummary: Boolean = false,
    val hasPlaylists: Boolean = false,
    val destinations: Set<Screen> = emptySet(),
)

internal fun accountDestinations(
    providerId: String,
    featureRoutes: Set<String>,
    features: Map<String, Set<String>>,
): Set<Screen> = buildSet {
    val account = features["account"].orEmpty()
    val security = features["security"].orEmpty()
    val stats = features["stats"].orEmpty()
    if (Screen.AccountHome.route in featureRoutes && "accountProfile" in account) add(Screen.AccountHome)
    if (Screen.AccountConnections.route in featureRoutes && "accountConnections" in account) add(Screen.AccountConnections)
    if (Screen.AccountSecurity.route in featureRoutes && "summary" in security) add(Screen.AccountSecurity)
    // Earlier NetEase manifests expose the musician action through account/security.
    if ("musician" in security && (Screen.NeteaseMusician.route in featureRoutes ||
            providerId == ProviderIds.NETEASE && Screen.AccountSecurity.route in featureRoutes)) add(Screen.NeteaseMusician)
    if (Screen.AccountListeningRank.route in featureRoutes && "userPlayRecords" in stats) add(Screen.AccountListeningRank)
    if (Screen.ListeningStats.route in featureRoutes && "listeningStatsReport" in stats) add(Screen.ListeningStats)
}

@HiltViewModel
class AccountHomeViewModel @Inject constructor(
    onlineRepository: SharedOnlineRepository,
    savedStateHandle: androidx.lifecycle.SavedStateHandle,
) : ViewModel() {
    private val repository = onlineRepository.screen("account-home", savedStateHandle["providerId"])
    val providerId: String? get() = repository.providerId
    private val _state = MutableStateFlow(AccountHomeState())
    val state: StateFlow<AccountHomeState> = _state

    private var refreshJob: Job? = null

    init {
        viewModelScope.launch { repository.sessionChanges.collect { owner ->
            if (owner.isNotBlank()) refresh() else {
                refreshJob?.cancel()
                _state.value = AccountHomeState(loading = false, summaryLoading = false)
            }
        } }
    }

    fun refresh() {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            _state.value = _state.value.copy(loading = true, summaryLoading = _state.value.hasListeningSummary, error = null)
            try {
                val source = repository.features()
                val profile = repository.accountProfile()
                val hasPlaylists = source.supports("account", "accountPlaylists")
                val hasListeningSummary = source.supports("stats", "listeningStatsSummary")
                coroutineScope {
                    val detail = if (source.supports("account", "accountDetail")) async {
                        runCatching { repository.accountDetail(profile.id) }.getOrNull()
                    } else null
                    val playlists = if (hasPlaylists) async {
                        runCatching { repository.accountPlaylists(profile.id) }.getOrDefault(emptyList())
                    } else null
                    val listeningSummary = if (hasListeningSummary) async {
                        runCatching { repository.listeningStatsSummary() }.getOrNull()
                    } else null
                    val account = AccountHomeState(
                        profile = profile,
                        detail = detail?.await(),
                        playlists = playlists?.await().orEmpty(),
                        loading = false,
                        listeningSummary = _state.value.listeningSummary.takeIf { _state.value.profile?.id == profile.id },
                        summaryLoading = hasListeningSummary,
                        hasListeningSummary = hasListeningSummary,
                        hasPlaylists = hasPlaylists,
                        destinations = accountDestinations(source.providerId, source.featureRoutes, source.features),
                    )
                    ensureActive()
                    source.ensureCurrent()
                    _state.value = account
                    if (listeningSummary == null) return@coroutineScope
                    val summary = listeningSummary.await()
                    source.ensureCurrent()
                    _state.value = account.copy(
                        listeningSummary = summary ?: account.listeningSummary,
                        summaryLoading = false,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                ensureActive()
                val previous = if (error.lostAccountAccess()) AccountHomeState() else _state.value
                _state.value = previous.copy(loading = false, summaryLoading = false, error = error.message)
            }
        }
    }

}

@Composable
fun AccountHomeScreen(viewModel: AccountHomeViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsState()
    val navController = LocalNavController.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    MeiloXPinnedListPage(
        title = stringResource(R.string.account_home),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
        verticalArrangement = Arrangement.spacedBy(0.dp),
        actions = {
            listOf(meiloxHeaderAction("refresh", stringResource(R.string.refresh), viewModel::refresh) {
                SfIcon(SfSymbol.ArrowClockwise, null)
            })
        },
    ) {
        state.profile?.let { profile ->
            val displayedProfile = profile.withDetail(state.detail?.profile)
            item {
                Box(Modifier.padding(top = 10.dp)) {
                    AccountHero(
                        profile = displayedProfile,
                        state = state,
                        onListeningStats = { Screen.ListeningStats.navigate(navController) { addQuery("providerId", displayedProfile.providerId) } },
                        onConnections = { type ->
                            Screen.AccountConnections.navigate(navController) {
                                addPath(android.net.Uri.encode(displayedProfile.id))
                                addQuery("providerId", displayedProfile.providerId)
                                addPath(type.name)
                            }
                        },
                        onRankings = {
                            Screen.AccountListeningRank.navigate(navController) {
                                addPath(android.net.Uri.encode(displayedProfile.id))
                                addQuery("providerId", displayedProfile.providerId)
                            }
                        },
                    )
                }
            }
            val hasMusician = Screen.NeteaseMusician in state.destinations
            val hasSecurity = Screen.AccountSecurity in state.destinations
            if (hasMusician || hasSecurity) item {
                GlasmioGroupedList(Modifier.padding(top = 10.dp)) {
                    if (hasMusician) GlasmioListRow(
                        title = stringResource(R.string.netease_musician),
                        systemName = "mic",
                        onClick = { Screen.NeteaseMusician.navigate(navController) { addQuery("providerId", displayedProfile.providerId) } },
                    )
                    if (hasSecurity) GlasmioListRow(
                        title = stringResource(R.string.account_security),
                        systemName = "shield",
                        showTopSeparator = hasMusician,
                        onClick = { Screen.AccountSecurity.navigate(navController) { addQuery("providerId", displayedProfile.providerId) } },
                    )
                }
            }
            if (state.hasPlaylists) item {
                Text(
                    stringResource(R.string.account_playlists, state.playlists.size),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.padding(top = 18.dp, start = 4.dp),
                )
            }
        }
        if (state.loading && state.profile == null) {
            item {
                Box(
                    Modifier.fillMaxWidth().padding(top = 10.dp).padding(64.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    MeiloXProgressIndicator()
                }
            }
        }
        state.error?.let { message ->
            item {
                GlasmioCard(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                ) {
                    Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(message, color = MaterialTheme.colorScheme.error)
                        GlasmioButton(viewModel::refresh, emphasis = GlassEmphasis.Prominent) {
                            Text(stringResource(R.string.retry))
                        }
                    }
                }
            }
        }
        if (state.playlists.isNotEmpty()) {
            groupedLazyItems(
                items = state.playlists,
                key = { "account-playlist-${it.id}" },
                contentType = "account-playlist",
                firstItemTopPadding = 10.dp,
            ) { playlist, index ->
                GlasmioListRow(
                    title = playlist.name,
                    subtitle = stringResource(R.string.account_track_count, playlist.trackCount),
                    showTopSeparator = index > 0,
                    leading = {
                        val artwork = Modifier.size(44.dp).clip(ContinuousRoundedRectangle(10.dp))
                        if (playlist.isLikedPlaylist) HomeCoverImage(
                            model = playlist.coverUrl,
                            modifier = artwork,
                            placeholder = { iconModifier ->
                                SfIcon("heart.fill", null, iconModifier, tint = LocalGlassColors.current.accent, size = 24.dp)
                            },
                        ) else AsyncImage(
                            model = playlist.coverUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = artwork,
                        )
                    },
                    onClick = {
                        com.ljyh.mei.ui.screen.source.navigateSourceContent(navController, playlist.ref)
                    },
                )
            }
        }
    }
}

@Composable
private fun AccountHero(
    profile: AccountProfile,
    state: AccountHomeState,
    onListeningStats: () -> Unit,
    onConnections: (AccountConnectionType) -> Unit,
    onRankings: () -> Unit,
) {
    GlasmioCard(Modifier.fillMaxWidth()) {
        Column(Modifier.fillMaxWidth()) {
            Column(
                Modifier.fillMaxWidth()
                    .padding(horizontal = 18.dp)
                    .padding(top = 24.dp, bottom = 9.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                AsyncImage(
                    model = profile.avatarUrl,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(132.dp).clip(CircleShape),
                )
                AccountNameWithMembership(profile.nickname, profile.membership) { name, modifier ->
                    Text(
                        name,
                        modifier = modifier,
                        style = MaterialTheme.typography.headlineSmall,
                        color = LocalGlassColors.current.content,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                profile.signature?.takeIf(String::isNotBlank)?.let {
                    Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 3)
                }
                state.detail?.let { detail ->
                    val songs = detail.listenSongs?.let { NumberFormat.getIntegerInstance().format(it) }
                    val text = when {
                        detail.level != null -> stringResource(R.string.listening_account_level_summary, detail.level, songs ?: "—")
                        songs != null -> stringResource(R.string.listening_stats_year_songs, songs)
                        else -> null
                    }
                    if (text != null) Text(
                        text,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (state.hasListeningSummary) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SfIcon(SfSymbol.Clock, null, size = 14.dp, tint = LocalGlassColors.current.secondaryContent)
                    Text(
                        stringResource(R.string.listening_stats_total) + " " +
                            (state.listeningSummary?.let { listeningDuration(it.totalSeconds / 60, it.totalSeconds > 0) }
                                ?: if (state.summaryLoading) "—" else stringResource(R.string.listening_stats_load_failed)),
                        style = MaterialTheme.typography.bodyMedium,
                        color = LocalGlassColors.current.secondaryContent,
                    )
                }
                Text(
                    stringResource(R.string.account_user_id, profile.id),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Row(Modifier.fillMaxWidth()) {
                AccountMetric(
                    profile.follows,
                    stringResource(R.string.account_follows),
                    Modifier.weight(1f),
                    onClick = if (Screen.AccountConnections in state.destinations) ({ onConnections(AccountConnectionType.Following) }) else null,
                )
                AccountMetric(
                    profile.followers,
                    stringResource(R.string.account_followers),
                    Modifier.weight(1f),
                    onClick = if (Screen.AccountConnections in state.destinations) ({ onConnections(AccountConnectionType.Followers) }) else null,
                )
                AccountMetric(
                    profile.playlistCount ?: state.playlists.size.takeIf { state.hasPlaylists },
                    stringResource(R.string.account_playlist_metric),
                    Modifier.weight(1f),
                )
            }
            if (Screen.ListeningStats in state.destinations) GlasmioListRow(
                title = stringResource(R.string.listening_stats_entry),
                systemName = "clock",
                onClick = onListeningStats,
            )
            if (Screen.AccountListeningRank in state.destinations) GlasmioListRow(
                title = stringResource(R.string.account_listening_rank),
                systemName = "chart.bar.xaxis",
                onClick = onRankings,
            )
        }
    }
}

@Composable
private fun AccountMetric(value: Int?, label: String, modifier: Modifier = Modifier, onClick: (() -> Unit)? = null) {
    val colors = LocalGlassColors.current
    val scope = rememberCoroutineScope()
    val highlight = remember(scope) { InteractiveHighlight(scope) }
    val shape = ContinuousRoundedRectangle(24.dp)
    Column(
        modifier
            .heightIn(min = 76.dp)
            .clip(shape)
            .background(Color.Black.copy(alpha = 0.15f * highlight.pressProgress), shape)
            .then(
                if (onClick != null) Modifier.clickable(
                    interactionSource = null,
                    indication = null,
                    role = Role.Button,
                    onClick = onClick,
                ).then(highlight.gestureModifier) else Modifier,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(value?.toString() ?: "—", style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold, color = colors.content)
        Spacer(Modifier.height(6.dp))
        Text(label, style = IosTypography.subheadline, color = colors.content,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

enum class ListeningPeriod(val wireName: String) { Week("week"), Month("month"), AllTime("allTime") }

data class ListeningRankState(
    val period: ListeningPeriod = ListeningPeriod.Week,
    val periods: List<ListeningPeriod> = emptyList(),
    val records: List<UserPlayRecord> = emptyList(),
    val date: String? = null,
    val availableDates: List<String> = emptyList(),
    val totalSongsListened: Int? = null,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: String? = null,
)

@HiltViewModel
class ListeningRankViewModel @Inject constructor(
    onlineRepository: SharedOnlineRepository,
    savedStateHandle: androidx.lifecycle.SavedStateHandle,
) : ViewModel() {
    private val repository = onlineRepository.screen("listening-rank", savedStateHandle["providerId"])
    val providerId: String? get() = repository.providerId
    private data class RankKey(val userId: String, val period: ListeningPeriod, val date: String?)
    private val cache = mutableMapOf<RankKey, OnlineUserPlayRecordPage>()
    private var availablePeriods: List<ListeningPeriod>? = null
    private val totalSongsCache = mutableMapOf<String, Int?>()
    private var loadJob: Job? = null
    private var currentUserId: String? = null
    private val _state = MutableStateFlow(ListeningRankState())
    val state: StateFlow<ListeningRankState> = _state

    init {
        viewModelScope.launch {
            repository.sessionChanges.collect { owner ->
                    loadJob?.cancel()
                    cache.clear()
                    totalSongsCache.clear()
                    availablePeriods = null
                    val period = _state.value.period
                    _state.value = ListeningRankState(period = period)
                    if (owner.isNotBlank()) currentUserId?.let { userId -> load(userId, period, force = true) }
                }
        }
    }

    fun load(userId: String, period: ListeningPeriod, date: String? = null, force: Boolean = false) {
        currentUserId = userId
        loadJob?.cancel()
        val key = RankKey(userId, period, date)
        val cached = cache[key]
        val knownDates = cache[key.copy(date = null)]?.availableDates.orEmpty()
        _state.value = ListeningRankState(
            period = period,
            periods = availablePeriods.orEmpty(),
            records = cached?.records.orEmpty(),
            date = cached?.date ?: date,
            availableDates = knownDates,
            totalSongsListened = totalSongsCache[userId],
            loading = force || cached == null || !totalSongsCache.containsKey(userId),
            refreshing = force,
        )
        if (!_state.value.loading) return
        loadJob = viewModelScope.launch {
            val summary = async {
                runCatching {
                    if (!force && totalSongsCache.containsKey(userId)) totalSongsCache[userId]
                    else if (repository.features().supports("account", "accountDetail")) repository.accountDetail(userId).listenSongs
                    else null
                }
            }
            val page = runCatching {
                val periods = availablePeriods ?: repository.userPlayRecordPeriods().mapNotNull { wire ->
                    ListeningPeriod.entries.firstOrNull { it.wireName == wire }
                }.distinct().also { availablePeriods = it }
                check(period in periods)
                if (!force && cached != null) cached
                else repository.userPlayRecordPage(userId, period.wireName, date)
            }
            val totalSongs = summary.await()
            ensureActive()
            repository.features().ensureCurrent()
            totalSongs.onSuccess { totalSongsCache[userId] = it }
            page.onSuccess { result ->
                cache[key] = result
                if (result.date != null) cache[key.copy(date = result.date)] = result
            }.onFailure { error ->
                if (error is CancellationException) throw error
                if (error is Exception && error.lostAccountAccess()) {
                    cache.clear()
                    totalSongsCache.clear()
                }
            }
            val displayed = cache[key]
            _state.value = _state.value.copy(
                periods = availablePeriods.orEmpty(),
                records = displayed?.records.orEmpty(),
                date = displayed?.date ?: date,
                availableDates = displayed?.availableDates ?: cache[key.copy(date = null)]?.availableDates.orEmpty(),
                totalSongsListened = totalSongsCache[userId],
                loading = false,
                refreshing = false,
                error = page.exceptionOrNull()?.let { it.message.orEmpty() },
            )
        }
    }
}

@OptIn(UnstableApi::class)
@Composable
fun ListeningRankScreen(userId: String, viewModel: ListeningRankViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsState()
    val isNetease = viewModel.providerId == ProviderIds.NETEASE
    val periods = state.periods.ifEmpty {
        if (isNetease) listOf(ListeningPeriod.Week, ListeningPeriod.AllTime) else emptyList()
    }
    val navController = LocalNavController.current
    val playerConnection = LocalPlayerConnection.current
    val insets = LocalPlayerAwareWindowInsets.current.asPaddingValues()
    val listState = rememberLazyListState()
    val collapseDistancePx = with(LocalDensity.current) { 56.dp.toPx() }
    val collapseProgress by remember(listState, collapseDistancePx) {
        derivedStateOf {
            if (listState.firstVisibleItemIndex > 0) 1f
            else (listState.firstVisibleItemScrollOffset / collapseDistancePx).coerceIn(0f, 1f)
        }
    }
    LaunchedEffect(userId) { viewModel.load(userId, ListeningPeriod.Week) }
    MeiloXPinnedPage(
        title = stringResource(R.string.account_listening_rank),
        onNavigateBack = navController::navigateUp,
        bottomPadding = insets.calculateBottomPadding(),
        scrollBarState = listState,
        collapseProgress = collapseProgress,
        topBarBlurProgress = collapseProgress,
    ) { contentPadding ->
        GlasmioPullToRefreshBox(
            isRefreshing = state.refreshing,
            onRefresh = {
                val current = viewModel.state.value
                if (!current.loading) {
                    val historicalDate = current.date?.takeUnless { it == current.availableDates.firstOrNull() }
                    viewModel.load(userId, current.period, historicalDate, force = true)
                }
            },
            modifier = Modifier.fillMaxSize(),
            indicatorPadding = PaddingValues(top = contentPadding.calculateTopPadding()),
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = contentPadding,
                verticalArrangement = Arrangement.spacedBy(0.dp),
            ) {
                item(key = "rank-summary") {
                    if (isNetease || state.totalSongsListened != null) ListeningSummary(state.totalSongsListened, isNetease) else Text(
                        stringResource(R.string.account_listening_rank),
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                if (periods.size > 1) item(key = "rank-period") {
                    GlasmioSegmentedControl(
                        items = periods.map { period -> period to stringResource(when (period) {
                            ListeningPeriod.Week -> if (isNetease) R.string.account_week else R.string.listening_stats_week
                            ListeningPeriod.Month -> R.string.listening_stats_month
                            ListeningPeriod.AllTime -> R.string.account_all_time
                        }) },
                        selected = state.period,
                        onSelected = { viewModel.load(userId, it) },
                        modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    )
                }
                val selectedDate = state.date
                if (selectedDate != null && selectedDate in state.availableDates) item(key = "rank-date") {
                    val index = state.availableDates.indexOf(selectedDate)
                    val locale = LocalConfiguration.current.locales[0]
                    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        val previous = state.availableDates.getOrNull(index + 1)
                        GlasmioIconButton({ previous?.let { viewModel.load(userId, state.period, it) } },
                            enabled = previous != null && !state.loading) {
                            SfIcon("chevron.left", stringResource(R.string.listening_stats_previous))
                        }
                        Text(
                            remember(selectedDate, state.period, locale) { rankDateLabel(state.period, selectedDate, locale) },
                            modifier = Modifier.weight(1f), textAlign = TextAlign.Center, style = IosTypography.headline,
                        )
                        val next = state.availableDates.getOrNull(index - 1)
                        GlasmioIconButton({ next?.let { viewModel.load(userId, state.period, it) } },
                            enabled = next != null && !state.loading) {
                            SfIcon("chevron.right", stringResource(R.string.listening_stats_next))
                        }
                    }
                }
                if (ListeningPeriod.AllTime in periods && state.period != ListeningPeriod.Month) item(key = "rank-context") {
                    Text(
                        stringResource(
                            if (state.period == ListeningPeriod.Week) R.string.listening_rank_week_context
                            else R.string.listening_rank_all_time_context,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp),
                    )
                }
                if (state.loading && !state.refreshing && state.records.isEmpty()) {
                    item(key = "rank-loading") {
                        Box(
                            Modifier.fillMaxWidth().padding(top = 10.dp).padding(64.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            MeiloXProgressIndicator()
                        }
                    }
                } else {
                    state.error?.let {
                        item {
                            Text(
                                it.ifBlank { stringResource(R.string.listening_stats_error) },
                                modifier = Modifier.padding(top = 10.dp),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                    if (!state.loading && state.error == null && state.records.isEmpty()) {
                        item {
                            Text(
                                stringResource(if (selectedDate != null) R.string.listening_rank_period_empty else R.string.account_no_listening_records),
                                modifier = Modifier.fillMaxWidth().padding(top = 10.dp).padding(48.dp),
                                textAlign = TextAlign.Center,
                            )
                        }
                    } else if (state.records.isNotEmpty()) {
                        groupedLazyItems(
                            items = state.records,
                            key = { "account-rank-${state.period.name}-${it.song.id}" },
                            contentType = "account-rank-record",
                            firstItemTopPadding = 10.dp,
                        ) { record, index ->
                            GroupedSongRow(
                                title = record.song.name,
                                artist = record.song.artists.joinToString(" / "),
                                trackRef = record.song.track.ref,
                                hasAlternateVersion = record.song.track.hasAlternateVersion,
                                detail = record.playCount?.let {
                                    stringResource(R.string.listening_rank_play_count, NumberFormat.getIntegerInstance().format(it))
                                } ?: stringResource(R.string.listening_count_unavailable),
                                showTopSeparator = index > 0,
                                leading = {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            "${index + 1}",
                                            modifier = Modifier.width(28.dp).offset(x = (-4).dp),
                                            textAlign = TextAlign.Center,
                                            fontWeight = FontWeight.Bold,
                                        )
                                        AsyncImage(
                                            model = record.song.coverUrl,
                                            contentDescription = null,
                                            contentScale = ContentScale.Crop,
                                            modifier = Modifier.size(44.dp).clip(ContinuousRoundedRectangle(10.dp)),
                                        )
                                    }
                                },
                                onClick = {
                                    playerConnection?.playQueue(
                                        ListQueue(
                                            id = "account-rank-${state.period.name}",
                                            title = navController.context.getString(R.string.account_listening_rank),
                                            items = state.records.map { val item = it.song.track.toMediaMetadata().toMediaItem(); item.mediaId to item },
                                            startIndex = index,
                                        ),
                                    )
                                },
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun rankDateLabel(period: ListeningPeriod, date: String, locale: Locale): String {
    val monthly = period == ListeningPeriod.Month
    val start = LocalDate.parse(if (monthly) date + "01" else date, DateTimeFormatter.BASIC_ISO_DATE)
    val skeleton = if (monthly) "yMMMM" else "yMMMd"
    val formatter = DateTimeFormatter.ofPattern(android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton), locale)
    return if (monthly) start.format(formatter) else "${start.format(formatter)} – ${start.plusDays(6).format(formatter)}"
}

@Composable
private fun ListeningSummary(totalSongsListened: Int?, isNetease: Boolean) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp).offset( y = (-6).dp ),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            stringResource(R.string.listening_cumulative_songs),
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            totalSongsListened?.let {
                stringResource(R.string.listening_song_count, NumberFormat.getIntegerInstance().format(it))
            } ?: stringResource(R.string.listening_count_unavailable),
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
        )
        if (isNetease) Text(
            stringResource(R.string.listening_account_total_context),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
