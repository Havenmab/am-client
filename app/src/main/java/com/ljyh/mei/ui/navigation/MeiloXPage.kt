package com.ljyh.mei.ui.navigation

import com.ljyh.mei.ui.component.MeiloXProgressIndicator
import com.ljyh.mei.ui.component.item.trackPressViewport
import android.graphics.RenderEffect as AndroidRenderEffect
import android.graphics.Shader
import android.os.Build
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.CompositionLocalProvider
import com.ljyh.mei.ui.local.LocalDetailContentInset
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.*
import com.ljyh.mei.ui.component.utils.rememberDeviceInfo
import com.ljyh.mei.R
import io.github.neoruaa.glasmio.core.*
import io.github.neoruaa.glasmio.glass.*
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.scaffold.*
import io.github.neoruaa.glasmio.ui.GlasmioIconButton
import io.github.neoruaa.glasmio.ui.GlasmioToolbarDefaults
import com.ljyh.mei.ui.component.accountHeaderAction
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.ui.screen.playlist.component.LocalPlaylistLocateHost
import com.ljyh.mei.ui.screen.playlist.component.LocalPlaylistLocateOwner

/** A mounted entry publishes chrome; the navigation host owns only its button surfaces. */
internal class MeiloXPageHeader {
    var spec by mutableStateOf(GlasmioHeaderSpec(""))
    var viewport by mutableStateOf<BottomNavigationViewport?>(null)
    var mounted = 0
}

internal class MeiloXPageHeaders {
    private val entries = mutableMapOf<Any, MeiloXPageHeader>()
    private var retained = emptySet<Any>()
    fun entry(key: Any): MeiloXPageHeader = entries.getOrPut(key) { MeiloXPageHeader() }
    fun retain(keys: Set<Any>) {
        retained = keys
        prune()
    }
    fun unmount(header: MeiloXPageHeader) { header.mounted--; prune() }
    private fun prune() { entries.entries.removeAll { (key, value) -> key !in retained && value.mounted == 0 } }
}

internal val LocalMeiloXSearchTopPadding = compositionLocalOf { 0.dp }
private val LocalMeiloXPageHeader = staticCompositionLocalOf<MeiloXPageHeader?> { null }

/** Distance from the safe-area top to the first row of page content below the title row. */
private val MeiloXPageTopInset = 72.dp

@Composable
private fun pageBottomPadding(): Dp {
    val insets = if (LocalMeiRoute.current != null) LocalPlayerAwareWindowInsets.current
        else WindowInsets.navigationBars
    return insets.asPaddingValues().calculateBottomPadding()
}

/** Detach full-screen dialog pages from the underlying route's navigation header and sidebar state. */
@Composable
fun MeiloXStandalonePageScope(content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalMeiloXPageHeader provides null,
        LocalMeiRoute provides null,
        LocalMeiloXSearchTopPadding provides 0.dp,
        LocalGlasmioSidebarExpanded provides false,
        content = content,
    )
}

@Composable
internal fun registerMeiloXNavigationViewport(listState: LazyListState) {
    val viewport = remember(listState) {
        object : BottomNavigationViewport {
            override val rangePx: Float get() = listState.scrollIndicatorState?.let {
                (it.contentSize - it.viewportSize).coerceAtLeast(0).toFloat()
            } ?: 0f
            override val distanceToStartPx: Float get() =
                if (listState.firstVisibleItemIndex == 0) listState.firstVisibleItemScrollOffset.toFloat()
                else Float.POSITIVE_INFINITY
            override val atStart: Boolean get() = !listState.canScrollBackward
            override val atEnd: Boolean get() = !listState.canScrollForward
            override val isScrolling: Boolean get() = listState.isScrollInProgress
        }
    }
    registerMeiloXNavigationViewport(viewport)
}

@Composable
internal fun registerMeiloXNavigationViewport(gridState: LazyGridState) {
    val viewport = remember(gridState) {
        object : BottomNavigationViewport {
            override val rangePx: Float get() = gridState.scrollIndicatorState?.let {
                (it.contentSize - it.viewportSize).coerceAtLeast(0).toFloat()
            } ?: 0f
            override val distanceToStartPx: Float get() =
                if (gridState.firstVisibleItemIndex == 0) gridState.firstVisibleItemScrollOffset.toFloat()
                else Float.POSITIVE_INFINITY
            override val atStart: Boolean get() = !gridState.canScrollBackward
            override val atEnd: Boolean get() = !gridState.canScrollForward
            override val isScrolling: Boolean get() = gridState.isScrollInProgress
        }
    }
    registerMeiloXNavigationViewport(viewport)
}

@Composable
private fun registerMeiloXNavigationViewport(viewport: BottomNavigationViewport) {
    val header = LocalMeiloXPageHeader.current
    DisposableEffect(header, viewport) {
        header?.viewport = viewport
        onDispose {
            if (header != null && header.viewport === viewport) header.viewport = null
        }
    }
}

@Composable
internal fun MeiloXPageEntry(
    key: MeiRoute,
    headers: MeiloXPageHeaders,
    contentKey: String? = null,
    content: @Composable () -> Unit,
) {
    val headerKey = contentKey ?: key.route
    val header = remember(headers, headerKey) { headers.entry(headerKey) }
    DisposableEffect(header) {
        header.mounted++
        onDispose { headers.unmount(header) }
    }
    CompositionLocalProvider(
        LocalMeiloXPageHeader provides header,
        LocalMeiRoute provides key.takeIf { contentKey != null },
        LocalPlaylistLocateOwner provides headerKey,
    ) {
        Box(Modifier.fillMaxSize().testTag("MeiloXPage:${key.route}")) {
            content()
            if (!rememberDeviceInfo().isLandscape || LocalGlasmioSidebarExpanded.current) {
                GlasmioPageTitle(headerKey, Modifier.testTag("MeiloXPageTitle:${key.route}"))
            }
        }
    }
}

/** Capture page typography/colors without replacing the shared host's backdrop or menu context. */
@Composable
fun meiloxHeaderAction(
    key: Any,
    contentDescription: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    visualKey: Any = key,
    menuAnchor: GlasmioMenuAnchorState? = null,
    overflowSystemName: String? = null,
    content: @Composable () -> Unit,
): GlasmioHeaderAction {
    val colors = LocalGlassColors.current
    val scheme = MaterialTheme.colorScheme
    val typography = MaterialTheme.typography
    val shapes = MaterialTheme.shapes
    return GlasmioHeaderAction(
        key = key,
        visualKey = visualKey,
        contentDescription = contentDescription,
        onClick = onClick,
        enabled = enabled,
        menuAnchor = menuAnchor,
        overflowSystemName = overflowSystemName,
    ) {
        MaterialTheme(colorScheme = scheme, typography = typography, shapes = shapes) {
            CompositionLocalProvider(
                LocalGlassColors provides colors,
                LocalGlassContentColor provides colors.content,
                LocalContentColor provides colors.content,
            ) { content() }
        }
    }
}

@Composable
fun MeiloXPinnedPage(
    title: String,
    bottomPadding: Dp = pageBottomPadding(),
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    onNavigateBack: (() -> Unit)? = null,
    navigateBackContentDescription: String = stringResource(R.string.navigation_back),
    actions: @Composable () -> List<GlasmioHeaderAction> = { emptyList() },
    actionsStyle: GlasmioToolbarActionStyle = GlasmioToolbarActionStyle.Merged,
    actionsSeparationProgress: Float? = null,
    actionSearch: GlasmioHeaderSearchState? = null,
    collapseProgress: Float = 1f,
    collapseProgressProvider: (() -> Float)? = null,
    backgroundColor: Color? = null,
    topBarBlurProgress: Float = 0f,
    topBarBlurProgressProvider: (() -> Float)? = null,
    backgroundBrush: Brush? = null,
    background: (@Composable BoxScope.() -> Unit)? = null,
    scrollBarState: ScrollableState? = null,
    content: @Composable BoxScope.(PaddingValues) -> Unit,
) {
    val header = LocalMeiloXPageHeader.current
    val colors = LocalGlassColors.current
    val currentCollapse = rememberUpdatedState(collapseProgress)
    val currentEdge = rememberUpdatedState(topBarBlurProgress)
    val currentCollapseProvider = rememberUpdatedState(collapseProgressProvider)
    val currentEdgeProvider = rememberUpdatedState(topBarBlurProgressProvider)
    val resolvedCollapseProvider = remember {
        { currentCollapseProvider.value?.invoke() ?: currentCollapse.value }
    }
    val resolvedEdgeProvider = remember {
        { currentEdgeProvider.value?.invoke() ?: currentEdge.value }
    }
    val scrollState = remember {
        GlasmioHeaderScrollState(resolvedCollapseProvider, resolvedEdgeProvider)
    }
    val leading = onNavigateBack?.let { navigateBack ->
        listOf(GlasmioHeaderGroup("navigation", listOf(meiloxHeaderAction(
            key = "back",
            contentDescription = navigateBackContentDescription,
            onClick = navigateBack,
        ) { SfIcon(SfSymbol.ChevronBack, null, mirrored = true) })))
    }.orEmpty()
    val isLandscape = rememberDeviceInfo().isLandscape
    val hidesHeading = header != null && isLandscape && !LocalGlasmioSidebarExpanded.current
    // Primary tab roots carry the account entry in their title bar; detail pages keep only their own actions.
    val route = LocalMeiRoute.current
    val accountAction = if (route != null && route.isTabRoot && route.route != Screen.Search.route) {
        accountHeaderAction()
    } else null
    val ownActions = actions()
    val trailingActions = if (accountAction == null) ownActions else ownActions + accountAction
    val locatorHost = LocalPlaylistLocateHost.current
    val locatorRegistration = if (isLandscape) {
        locatorHost?.registrationFor(LocalPlaylistLocateOwner.current)
    } else null
    val locatorAction = if (isLandscape && locatorRegistration?.shouldShow == true) {
            meiloxHeaderAction(
                key = "playlist-locate",
                contentDescription = stringResource(R.string.playlist_locate_current_track),
                onClick = { locatorRegistration.locating = true },
                enabled = locatorRegistration.available && !locatorRegistration.locating,
                overflowSystemName = "scope",
            ) {
                if (locatorRegistration.locating) {
                    MeiloXProgressIndicator(size = 18.dp)
                } else {
                    SfIcon("scope", null)
                }
            }
        } else null
    val trailingGroups = buildList {
        locatorAction?.let {
            add(GlasmioHeaderGroup("playlist-locate", listOf(it), GlasmioToolbarActionStyle.Separated))
        }
        if (trailingActions.isNotEmpty()) {
            add(GlasmioHeaderGroup("actions", trailingActions, actionsStyle, search = actionSearch))
        }
    }
    val spec = GlasmioHeaderSpec(
        title = if (hidesHeading) "" else title,
        subtitle = subtitle.takeUnless { hidesHeading },
        leading = leading,
        trailing = trailingGroups,
        scrollState = scrollState,
        colors = colors,
    )
    SideEffect {
        if (header != null) {
            header.spec = spec
        }
    }
    val pageContent: @Composable BoxScope.(PaddingValues) -> Unit = { padding ->
        content(padding)
        if (scrollBarState != null) PageScrollBar(scrollBarState, padding)
    }
    if (header == null && actionSearch == null) {
        // Standalone previews and isolated component tests keep a local toolbar.
        GlasmioPinnedPage(
            title = if (hidesHeading) "" else title, subtitle = subtitle.takeUnless { hidesHeading }, bottomPadding = bottomPadding, modifier = modifier,
            onNavigateBack = onNavigateBack, navigateBackContentDescription = navigateBackContentDescription,
            actions = {
                trailingActions.forEach { action ->
                    key(action.key) {
                        GlasmioIconButton(action.onClick, enabled = action.enabled,
                            modifier = action.menuAnchor?.let {
                                Modifier.glasmioMenuAnchor(it, action.onClick.takeIf { action.enabled })
                            } ?: Modifier,
                        ) { action.content() }
                    }
                }
            },
            actionsStyle = actionsStyle, actionsSeparationProgress = actionsSeparationProgress,
            collapseProgress = collapseProgress, collapseProgressProvider = resolvedCollapseProvider,
            backgroundColor = backgroundColor,
            topBarBlurProgress = topBarBlurProgress, topBarBlurProgressProvider = resolvedEdgeProvider,
            backgroundBrush = backgroundBrush,
            background = background, content = { padding ->
                val extra = LocalMeiloXSearchTopPadding.current
                pageContent(PaddingValues(start = padding.calculateStartPadding(LocalLayoutDirection.current),
                    top = padding.calculateTopPadding() + extra,
                    end = padding.calculateEndPadding(LocalLayoutDirection.current),
                    bottom = padding.calculateBottomPadding()))
            },
        )
        return
    }
    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val padding = PaddingValues(
        start = IosPageHorizontalPadding,
        top = status + MeiloXPageTopInset + LocalMeiloXSearchTopPadding.current,
        end = IosPageHorizontalPadding, bottom = bottomPadding + 24.dp,
    )
    val contentPadding = remember(padding, actionSearch) {
        object : PaddingValues by padding {
            override fun calculateTopPadding(): Dp = padding.calculateTopPadding() +
                56.dp * (actionSearch?.progress?.value ?: 0f)
        }
    }
    val body: @Composable () -> Unit = {
        GlasmioPageBody(
            contentPadding = contentPadding,
            topBarBlurProgress = resolvedEdgeProvider,
            modifier = modifier,
            backgroundColor = backgroundColor ?: colors.groupedBackground,
            backgroundBrush = backgroundBrush, background = background,
            content = pageContent,
        )
    }
    if (header == null) {
        val standaloneMotion = remember {
            object : GlasmioHeaderMotion {
                override val frame = mutableStateOf(GlasmioNavigationFrame(0, "standalone", "standalone"))
            }
        }
        GlasmioNavigationScaffold(standaloneMotion, header = { spec }) {
            body()
            GlasmioPageTitle("standalone")
        }
    } else {
        body()
    }
}

@Composable
private fun BoxScope.PageScrollBar(state: ScrollableState, contentPadding: PaddingValues) {
    val trackPadding = remember(contentPadding) {
        object : PaddingValues by PaddingValues(0.dp) {
            override fun calculateTopPadding() = contentPadding.calculateTopPadding()
            override fun calculateBottomPadding() = contentPadding.calculateBottomPadding()
        }
    }
    MeiloXVerticalScrollBar(state, Modifier.align(Alignment.CenterEnd), trackPadding)
}

/** The same page chrome remains available while a retained route reconnects to its service. */
@Composable
fun MeiloXLoadingPage(title: String, onNavigateBack: (() -> Unit)? = null) {
    MeiloXPinnedPage(title = title, onNavigateBack = onNavigateBack) { padding ->
        Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.Center) {
            MeiloXProgressIndicator(color = LocalGlassColors.current.accent)
        }
    }
}

@Composable
internal fun rememberMeiloXTitleCollapseState(
    listState: LazyListState,
    showsLargeTitle: Boolean,
    enterBreakpoint: Dp = GlasmioHeaderCollapseDefaults.EnterBreakpoint,
    exitBreakpoint: Dp = GlasmioHeaderCollapseDefaults.ExitBreakpoint,
    animationSpec: AnimationSpec<Float> = GlasmioHeaderCollapseDefaults.Spring,
): State<Float> {
    return if (showsLargeTitle) {
        rememberGlasmioHeaderCollapseState(listState, enterBreakpoint, exitBreakpoint, animationSpec)
    } else {
        remember { mutableFloatStateOf(1f) }
    }
}

internal class MeiloXDetailTitlePosition {
    var pageTop by mutableStateOf<Int?>(null)
        private set
    var titleTop by mutableStateOf<Int?>(null)
        private set

    val pageModifier = Modifier.onLayoutRectChanged(throttleMillis = 0, debounceMillis = 0) {
        pageTop = it.positionInRoot.y
    }
    val titleModifier = Modifier.onLayoutRectChanged(throttleMillis = 0, debounceMillis = 0) {
        titleTop = it.positionInRoot.y
    }
}

@Composable
internal fun rememberMeiloXDetailTitleProgress(
    position: MeiloXDetailTitlePosition,
    titleItemPassed: () -> Boolean,
): State<Float> {
    val insets = WindowInsets.statusBars.union(WindowInsets.captionBar)
    val density = LocalDensity.current
    val currentTitleItemPassed = rememberUpdatedState(titleItemPassed)
    val reachedToolbar by remember(position, insets, density) {
        derivedStateOf {
            val pageTop = position.pageTop
            val titleTop = position.titleTop
            currentTitleItemPassed.value() ||
                (pageTop != null && titleTop != null &&
                    titleTop - pageTop <= insets.getTop(density) +
                    with(density) { GlasmioToolbarDefaults.Height.roundToPx() })
        }
    }
    return animateFloatAsState(
        targetValue = if (reachedToolbar) 1f else 0f,
        animationSpec = GlasmioHeaderCollapseDefaults.Spring,
        label = "Detail toolbar title",
    )
}

internal fun Modifier.meiloxLargeTitleMotion(collapseState: State<Float>): Modifier =
    graphicsLayer {
        val collapse = collapseState.value.coerceIn(0f, 1f)
        alpha = 1f - collapse
        scaleX = 1f - .04f * collapse
        scaleY = scaleX
        transformOrigin = TransformOrigin(0f, .5f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val blurPx = 6.dp.toPx() * collapse
            clip = blurPx >= 0.5f
            renderEffect = if (clip) createAnimatedBlurComposeRenderEffect(blurPx, Shader.TileMode.CLAMP, size)
                else null
        }
    }

@Composable
fun MeiloXPinnedListPage(
    title: String,
    bottomPadding: Dp = pageBottomPadding(),
    horizontalContentPadding: Dp = IosPageHorizontalPadding,
    topContentPaddingAdjustment: Dp = 0.dp,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    listState: LazyListState = rememberLazyListState(),
    showsLargeTitle: Boolean = true,
    collapseEnterBreakpoint: Dp = GlasmioHeaderCollapseDefaults.EnterBreakpoint,
    collapseExitBreakpoint: Dp = GlasmioHeaderCollapseDefaults.ExitBreakpoint,
    collapseAnimationSpec: AnimationSpec<Float> = GlasmioHeaderCollapseDefaults.Spring,
    collapseProgressProvider: (() -> Float)? = null,
    largeTitleHorizontalPadding: Dp = 4.dp,
    verticalArrangement: Arrangement.Vertical = Arrangement.spacedBy(10.dp),
    onNavigateBack: (() -> Unit)? = null,
    navigateBackContentDescription: String = stringResource(R.string.navigation_back),
    actions: @Composable () -> List<GlasmioHeaderAction> = { emptyList() },
    actionsStyle: GlasmioToolbarActionStyle = GlasmioToolbarActionStyle.Merged,
    actionsSeparationProgress: Float? = null,
    actionSearch: GlasmioHeaderSearchState? = null,
    backgroundColor: Color? = null,
    backgroundBrush: Brush? = null,
    bottomPaddingValues: PaddingValues? = null,
    isRefreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    /**
     * Drawn under the list, inside the page's content box: a page-level layer the list's own overscroll
     * clip cannot reach, for artwork that has to stretch past the pulled-down edge.
     */
    underlay: (@Composable BoxScope.() -> Unit)? = null,
    content: LazyListScope.() -> Unit,
) {
    registerMeiloXNavigationViewport(listState)
    val showTitle = showsLargeTitle && (!rememberDeviceInfo().isLandscape || LocalGlasmioSidebarExpanded.current)
    val collapseState = rememberMeiloXTitleCollapseState(
        listState, showTitle, collapseEnterBreakpoint, collapseExitBreakpoint, collapseAnimationSpec,
    )
    val scrollEdgeState = rememberGlasmioHeaderScrollEdgeState(listState, collapseEnterBreakpoint)
    val collapseProvider = remember(collapseState) { { collapseState.value } }
    val edgeProvider = remember(scrollEdgeState) { { scrollEdgeState.value } }
    MeiloXPinnedPage(
        title = title, subtitle = subtitle, bottomPadding = bottomPadding, modifier = modifier,
        onNavigateBack = onNavigateBack, navigateBackContentDescription = navigateBackContentDescription,
        actions = actions, actionsStyle = actionsStyle, actionsSeparationProgress = actionsSeparationProgress,
        actionSearch = actionSearch,
        collapseProgressProvider = collapseProgressProvider ?: collapseProvider, topBarBlurProgressProvider = edgeProvider,
        backgroundColor = backgroundColor, backgroundBrush = backgroundBrush,
    ) { padding ->
        underlay?.invoke(this)
        val listPadding = remember(padding, horizontalContentPadding, bottomPaddingValues, topContentPaddingAdjustment) {
            object : PaddingValues by padding {
                override fun calculateTopPadding() = padding.calculateTopPadding() + topContentPaddingAdjustment
                override fun calculateLeftPadding(layoutDirection: LayoutDirection) = horizontalContentPadding
                override fun calculateRightPadding(layoutDirection: LayoutDirection) = horizontalContentPadding
                override fun calculateBottomPadding() = padding.calculateBottomPadding() +
                    (bottomPaddingValues?.calculateBottomPadding() ?: 0.dp)
            }
        }
        val listContent: @Composable (Boolean) -> Unit = { parentProvidesEdgeToEdge ->
            // The list pads every item by this much, so a shelf row inside it can widen through the inset
            // and reach the screen's edges instead of being cut off at it.
            CompositionLocalProvider(LocalDetailContentInset provides horizontalContentPadding) {
                key(listState) {
                    LazyColumn(state = listState,
                        // Expose cross-axis space for nested full-width horizontal rows; regular list
                        // content keeps the safe area through contentPadding below.
                        modifier = Modifier.fillMaxSize().then(
                            if (parentProvidesEdgeToEdge) Modifier
                            else Modifier.glasmioHorizontalEdgeToEdge(),
                        ).trackPressViewport(),
                        contentPadding = glasmioHorizontalContentPadding(listPadding),
                        verticalArrangement = verticalArrangement,
                    ) {
                        if (showTitle) item(key = "ios-large-title:$title") {
                            Column(
                                Modifier.fillMaxWidth().meiloxLargeTitleMotion(collapseState)
                                    .offset(y = (-10).dp)
                                    .padding(horizontal = largeTitleHorizontalPadding, vertical = 6.dp),
                            ) {
                                Text(title, style = IosTypography.largeTitle, fontWeight = FontWeight.Bold,
                                    color = LocalGlassColors.current.content)
                                subtitle?.let { Text(it, style = IosTypography.subheadline,
                                    color = LocalGlassColors.current.secondaryContent, modifier = Modifier.padding(top = 3.dp)) }
                            }
                        }
                        content()
                    }
                }
            }
        }
        if (onRefresh == null) {
            listContent(false)
        } else {
            GlasmioPullToRefreshBox(
                modifier = Modifier.fillMaxSize().glasmioHorizontalEdgeToEdge(),
                isRefreshing = isRefreshing,
                onRefresh = onRefresh,
                indicatorPadding = glasmioHorizontalContentPadding(
                    PaddingValues(top = padding.calculateTopPadding()),
                ),
            ) {
                listContent(true)
            }
        }
        PageScrollBar(listState, listPadding)
    }
}
