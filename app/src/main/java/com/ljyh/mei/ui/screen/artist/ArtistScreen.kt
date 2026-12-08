package com.ljyh.mei.ui.screen.artist

import com.ljyh.mei.ui.component.item.TrackMenuAnchorState
import com.ljyh.mei.ui.component.item.trackPressViewport
import com.ljyh.mei.ui.component.home.homeArtworkBorder
import com.ljyh.mei.ui.component.item.FixedCardCaption
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onSizeChanged
import com.ljyh.mei.ui.component.item.HomeSongColumn
import com.ljyh.mei.constants.HomeSongRowSpacing
import com.ljyh.mei.ui.component.item.HomeSongListRow
import com.ljyh.mei.constants.homePlaylistCardSize
import com.ljyh.mei.constants.homeCardSpacing
import com.ljyh.mei.constants.HomeSongNextPagePeek
import com.ljyh.mei.data.model.mediaId
import com.ljyh.mei.data.model.MediaMetadata
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.nativePaint
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onLayoutRectChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import coil3.compose.rememberAsyncImagePainter
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Precision
import coil3.size.Scale
import io.github.neoruaa.glasmio.glass.render.backdrops.rememberCanvasBackdrop
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.shapes.Capsule
import com.ljyh.mei.AppContext
import com.ljyh.mei.R
import com.ljyh.mei.constants.DetailPageHorizontalPadding
import com.ljyh.mei.source.api.SourceArtistMotion
import com.ljyh.mei.source.core.AppleArtistLogo
import com.ljyh.mei.source.core.displayUrl
import com.ljyh.mei.ui.component.CopyNamePopover
import com.ljyh.mei.ui.component.MotionArtwork
import com.ljyh.mei.ui.component.playlist.CoverBackground
import com.ljyh.mei.ui.component.playlist.readableBackground
import com.ljyh.mei.ui.component.playlist.FavoriteTrackStar
import com.ljyh.mei.ui.component.playlist.rememberCoverBackground
import com.ljyh.mei.ui.component.shimmer.ShimmerHost
import com.ljyh.mei.ui.component.shimmer.TextPlaceholder
import com.ljyh.mei.ui.local.LocalColorfulPageBackgrounds
import com.ljyh.mei.ui.local.LocalPageAppearance
import com.ljyh.mei.ui.local.LocalPlayerAwareWindowInsets
import com.ljyh.mei.ui.navigation.MeiloXDetailTitlePosition
import com.ljyh.mei.ui.navigation.MeiloXPinnedPage
import com.ljyh.mei.ui.navigation.registerMeiloXNavigationViewport
import com.ljyh.mei.ui.navigation.rememberMeiloXDetailTitleProgress
import com.ljyh.mei.ui.theme.LocalAccentSeedColor
import com.ljyh.mei.ui.theme.MusicTheme
import io.github.neoruaa.glasmio.core.IosTypography
import io.github.neoruaa.glasmio.core.swipeBackExcluded
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalEdgeToEdge
import io.github.neoruaa.glasmio.scaffold.glasmioHorizontalContentPadding
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.defaultGlassColors
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.icons.SfIcon
import io.github.neoruaa.glasmio.icons.SfSymbol
import io.github.neoruaa.glasmio.ui.GlasmioButton
import io.github.neoruaa.glasmio.ui.GlasmioTooltip
import kotlinx.coroutines.CancellationException

private val ArtistSongCoverSize = com.ljyh.mei.constants.LandscapeSongCoverSize
private val ArtistPopularSongsHeight = ArtistSongCoverSize * 3 + HomeSongRowSpacing * 2
private val ArtistCardStrokeWidth = 0.5.dp
private val ArtistCardStrokeColor = Color.White.copy(alpha = 0.15f)
private val ArtistLogoMaxWidth = 288.dp
private val ArtistLogoMaxHeight = 96.dp
/** The wide hero is a banner, not a 16:9 frame: the client's hero block is about a third of its width tall. */
private const val ArtistWideHeroRatio = 0.32f
/** How much of the hero the fade to the page colour covers. */
private const val ArtistHeroFadeRatio = 0.30f

/** The artist detail layout: the phone sheet and the regular page share the chrome, not the body. */
@Composable
internal fun ArtistDetailPageLayout(
    title: String,
    background: CoverBackground,
    coverUrl: String,
    scrollState: androidx.compose.foundation.lazy.LazyListState,
    mode: ArtistPageMode,
    /** The artist's moving portrait, played over the phone sheet's full-bleed cover. */
    motion: SourceArtistMotion? = null,
    onBack: () -> Unit,
    header: @Composable (Modifier) -> Unit,
    body: androidx.compose.foundation.lazy.LazyListScope.() -> Unit,
    isArtistUnavailable: Boolean = false,
    footer: androidx.compose.foundation.lazy.LazyListScope.() -> Unit = {},
) {
    if (!isArtistUnavailable) registerMeiloXNavigationViewport(scrollState)
    val wide = mode.wide
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val titlePosition = remember(scrollState, wide) { MeiloXDetailTitlePosition() }
        val titleProgress = rememberMeiloXDetailTitleProgress(titlePosition) {
            scrollState.firstVisibleItemIndex > 0
        }
        val blurDistancePx = with(LocalDensity.current) { 56.dp.toPx() }
        val topBarBlurProgress by remember(scrollState, blurDistancePx) { derivedStateOf {
            if (scrollState.firstVisibleItemIndex > 0) 1f else
                (scrollState.firstVisibleItemScrollOffset / blurDistancePx).coerceIn(0f, 1f)
        } }
        // Only the phone sheet keeps a cover behind the title; the regular page starts with its header.
        val showPortraitCover = !wide && coverUrl.isNotBlank() && !isArtistUnavailable
        // Captured here: inside the nested Box scopes the constraint receiver is no longer implicit.
        val coverWidth = maxWidth
        var viewportTop by remember { mutableIntStateOf(0) }
        var headerTop by remember { mutableIntStateOf(0) }
        MeiloXPinnedPage(
            title = title,
            scrollBarState = if (isArtistUnavailable) null else scrollState,
            modifier = titlePosition.pageModifier,
            bottomPadding = LocalPlayerAwareWindowInsets.current.asPaddingValues().calculateBottomPadding(),
            collapseProgressProvider = { titleProgress.value },
            topBarBlurProgress = topBarBlurProgress,
            onNavigateBack = onBack,
            backgroundColor = background.color,
            backgroundBrush = background.brush,
        ) { contentPadding ->
            if (isArtistUnavailable) {
                ArtistUnavailableState(
                    onNavigateBack = onBack,
                    modifier = Modifier.fillMaxSize()
                        .padding(
                            top = contentPadding.calculateTopPadding(),
                            bottom = contentPadding.calculateBottomPadding(),
                        ),
                )
            } else {
                if (topBarBlurProgress > 0f) {
                    // The scroll-edge fade isolates the foreground in an offscreen layer.
                    // Give the header buttons the same gradient to blend against there.
                    Box(Modifier.matchParentSize().background(background.brush))
                }
                // Keep the portrait artwork full bleed, including behind the window caption.
                val listPadding = PaddingValues(
                    top = if (wide) contentPadding.calculateTopPadding() else 0.dp,
                    bottom = contentPadding.calculateBottomPadding(),
                )
                if (showPortraitCover) {
                    // The list's overscroll layer clips at its translated edges.
                    Box(
                        Modifier.matchParentSize().clipToBounds()
                            .onLayoutRectChanged(throttleMillis = 0, debounceMillis = 0) {
                                viewportTop = it.positionInRoot.y
                            },
                    ) {
                        val coverTransform = Modifier.graphicsLayer {
                            val offset = (headerTop - viewportTop).toFloat()
                            alpha = if (scrollState.firstVisibleItemIndex == 0) 1f else 0f
                            translationY = offset
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            val scale = 1f + offset.coerceAtLeast(0f) / size.height.coerceAtLeast(1f)
                            scaleX = scale
                            scaleY = scale
                        }
                        ArtistPortraitCover(cover = coverUrl, modifier = coverTransform)
                        // The same clip the tablet plays fills the phone sheet's cover.
                        MotionArtwork(motion?.squareUrl, Modifier.matchParentSize().then(coverTransform))
                        // The cover's bottom edge fades into the page colour instead of ending abruptly.
                        Box(Modifier.fillMaxWidth().height(coverWidth).then(coverTransform)) {
                            ArtistHeroBottomFade(
                                background = background.color,
                                height = coverWidth * ArtistHeroFadeRatio,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                        }
                    }
                }
                LazyColumn(
                    state = scrollState,
                    // Keep the vertical list's cross-axis clip at the screen edges too.
                    modifier = (if (wide) Modifier.fillMaxSize().glasmioHorizontalEdgeToEdge()
                        else Modifier.fillMaxSize()).trackPressViewport(),
                    contentPadding = if (wide) glasmioHorizontalContentPadding(listPadding) else listPadding,
                ) {
                    // --- Hero ---
                    item(key = "artist-header") {
                        if (showPortraitCover) {
                            Box(
                                Modifier.onLayoutRectChanged(throttleMillis = 0, debounceMillis = 0) {
                                    headerTop = it.positionInRoot.y
                                },
                            ) { header(titlePosition.titleModifier) }
                        } else {
                            header(titlePosition.titleModifier)
                        }
                    }
                    body()
                    footer()
                }
            }
        }
    }
}

@Composable
internal fun ArtistDetailTheme(
    route: String,
    coverUrl: String,
    /** The colour the source publishes for this artist's page, if it publishes one. */
    backgroundRgb: String? = null,
    artwork: com.ljyh.mei.ui.screen.playlist.DetailArtworkViewModel = hiltViewModel(),
    content: @Composable (CoverBackground) -> Unit,
) {
    val serverBase = remember(backgroundRgb) { artistServerBackground(backgroundRgb) }
    // The client paints the hero area with the hero colour and the page below it darker (see the docs).
    val serverBackground = remember(serverBase) { serverBase?.let(::artistPageBackground) }
    val colorfulBackgrounds = LocalColorfulPageBackgrounds.current
    var coverIsDark by remember(artwork, coverUrl) {
        mutableStateOf(artwork.getCachedCoverIsDark(coverUrl))
    }
    LaunchedEffect(artwork, coverUrl, colorfulBackgrounds) {
        if (!colorfulBackgrounds || coverUrl.isBlank()) return@LaunchedEffect
        try {
            artwork.getCoverIsDarkOrExtract(coverUrl)?.let { coverIsDark = it }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Keep the app appearance while artwork brightness is unavailable.
        }
    }

    // A published page colour states its own brightness (the client switches at 0.43).
    val isDark = serverBackground?.let { it.luminance() < 0.43f }
        ?: (if (colorfulBackgrounds) coverIsDark else null) ?: LocalGlassColors.current.isDark
    val setPageAppearance = LocalPageAppearance.current
    val appearanceOwner = remember(artwork, route) { Any() }
    DisposableEffect(route, appearanceOwner, isDark, setPageAppearance) {
        setPageAppearance(route, appearanceOwner, isDark)
        onDispose { setPageAppearance(route, appearanceOwner, null) }
    }

    val accentSeed = LocalAccentSeedColor.current ?: defaultGlassColors(isDark).accent
    MusicTheme(seedColor = accentSeed, isDark = isDark) {
        val colors = defaultGlassColors(isDark, MaterialTheme.colorScheme.primary)
        CompositionLocalProvider(LocalGlassColors provides colors) {
            val background = if (serverBackground != null) {
                // The source's own page colour wins over cover extraction; it is only moved along its
                // own hue as far as the theme's text colour needs to stay readable.
                remember(serverBase, serverBackground, isDark) {
                    val page = serverBackground
                    val base = serverBase ?: page
                    CoverBackground(
                        color = page,
                        endColor = page,
                        // The hero area keeps the published colour; the page below runs to its darker form.
                        brush = Brush.verticalGradient(listOf(base, page)),
                        seedColor = page,
                    )
                }
            } else rememberCoverBackground(
                coverUrl = coverUrl,
                getCachedColor = artwork::getCachedColor,
                getOrExtractColor = artwork::getOrExtractColor,
                ownerKey = artwork,
            )
            // Body controls use the cover-local surface. Menus inherit the rendered page backdrop.
            val backdropBrush = rememberUpdatedState(background.brush)
            val backdropPaint = remember { Paint() }
            val backdrop = rememberCanvasBackdrop {
                backdropBrush.value.applyTo(size, backdropPaint, 1f)
                // Fill the blur outsets too, including negative coordinates at the top and left.
                drawContext.canvas.nativeCanvas.drawPaint(backdropPaint.nativePaint)
            }
            CompositionLocalProvider(
                LocalGlassBackdrop provides backdrop,
            ) {
                content(background)
            }
        }
    }
}

@Composable
private fun ArtistUnavailableState(
    onNavigateBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(horizontal = DetailPageHorizontalPadding),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        SfIcon(
            symbol = SfSymbol.PersonFilled,
            contentDescription = null,
            size = 48.dp,
            tint = LocalGlassColors.current.tertiaryContent,
        )
        Text(
            text = stringResource(R.string.artist_unavailable_title),
            style = IosTypography.title2,
            color = LocalGlassColors.current.content,
            modifier = Modifier.padding(top = 16.dp),
        )
        Text(
            text = stringResource(R.string.artist_unavailable_description),
            style = IosTypography.subheadline,
            color = LocalGlassColors.current.secondaryContent,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp),
        )
        GlasmioButton(
            onClick = onNavigateBack,
            modifier = Modifier.padding(top = 20.dp),
        ) {
            Text(stringResource(R.string.navigation_back))
        }
    }
}

/** Parses a source-published six-digit colour; anything else leaves the page on its cover colour. */
internal fun artistServerBackground(rgb: String?): Color? {
    val value = rgb?.trim()?.takeIf { it.length == 6 } ?: return null
    val packed = value.toIntOrNull(16) ?: return null
    return Color(packed or 0xFF000000.toInt())
}

/**
 * The page colour under a hero: the client keeps very dark colours as they are and otherwise takes
 * 60% of their brightness, which is what makes the scrolled page read one shade darker than the hero.
 */
internal fun artistPageBackground(base: Color): Color {
    if (base.luminance() <= 0.1f) return base
    // sRGB channels are non-linear: a 0.78 scale lands near 0.6 of the linear luminance.
    val scale = 0.78f
    return Color(base.red * scale, base.green * scale, base.blue * scale, 1f)
}

// ─── Artist Hero ─────────────────────────────────────────────────────────────

@Composable
private fun ArtistPortraitCover(cover: String, modifier: Modifier) {
    AsyncImage(
        model = cover,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxWidth().aspectRatio(1f)
            .then(modifier)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                // Fade into the same artwork-derived gradient as the rest of the page.
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to Color.Black,
                        0.45f to Color.Black,
                        0.70f to Color.Black.copy(alpha = 0.45f),
                        1f to Color.Transparent,
                    ),
                    blendMode = BlendMode.DstIn,
                )
            },
    )
}

@Composable
internal fun ArtistDetailHeader(
    name: String,
    subtitle: String = "",
    cover: String,
    accent: Color,
    canPlayHotSongs: Boolean,
    isFollowed: Boolean,
    isFollowLoading: Boolean,
    onInfoClick: () -> Unit,
    onPlayHotSongs: () -> Unit,
    onFollowClick: () -> Unit,
    landscape: Boolean = false,
    canFollow: Boolean = true,
    artistLogo: AppleArtistLogo? = null,
    /** Print-sized header art; the phone sheet keeps using the square cover. */
    heroArtwork: String = "",
    /** The artist's moving portrait, when the source publishes one. */
    motion: SourceArtistMotion? = null,
    /** The page colour behind the hero, so the hero's reflection can fade into it. */
    heroBackground: Color = Color.Black,
    titleModifier: Modifier = Modifier,
) {
    val colors = LocalGlassColors.current
    val playHotSongsLabel = stringResource(R.string.artist_play_hot_songs)

    ArtistHeroLayout(
        landscape = landscape,
        stillUrl = heroArtwork.ifBlank { cover },
        avatarUrl = heroArtwork.ifBlank { cover },
        motion = motion,
        background = heroBackground,
        information = { heroWidth ->
            val availableWidth = heroWidth - DetailPageHorizontalPadding * 2
            val logo = artistLogo?.takeIf { it.width > 0 && it.height > 0 && availableWidth > 0.dp }
            val logoAspect = logo?.let { it.width.toFloat() / it.height } ?: 1f
            val logoWidth = minOf(availableWidth, ArtistLogoMaxWidth, ArtistLogoMaxHeight * logoAspect)
            val logoHeight = logoWidth / logoAspect
            val logoState = logo?.let { rememberArtistLogoState(it, logoWidth, logoHeight) }
            val logoPainter = (logoState as? AsyncImagePainter.State.Success)?.painter
            val appleAccent = logo?.keyColorRgb?.takeIf { logoPainter != null }?.let {
                Color(it or 0xFF000000.toInt())
            }
            val buttonAccent = appleAccent ?: accent
            val titlePadding = Modifier.padding(horizontal = DetailPageHorizontalPadding)
                .padding(top = if (landscape) 8.dp else 12.dp)
                .then(titleModifier)
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                if (logoPainter != null) {
                    CopyNamePopover(
                        name = name,
                        actionLabel = R.string.artist_action_copy_name,
                        modifier = titlePadding,
                        openOnClick = subtitle.isNotBlank(),
                    ) { copyModifier, _ ->
                        GlasmioTooltip(text = subtitle, modifier = copyModifier) {
                            Image(
                                painter = logoPainter,
                                contentDescription = name,
                                modifier = Modifier.size(logoWidth, logoHeight),
                                contentScale = ContentScale.Fit,
                            )
                        }
                    }
                } else if (logoState != null && logoState !is AsyncImagePainter.State.Error) {
                    ShimmerHost(modifier = titlePadding.semantics { contentDescription = name }) {
                        Spacer(
                            Modifier.size(logoWidth, logoHeight)
                                .clip(ContinuousRoundedRectangle(8.dp))
                                .background(colors.content)
                        )
                    }
                } else {
                    CopyNamePopover(
                        name = name,
                        actionLabel = R.string.artist_action_copy_name,
                        modifier = titlePadding,
                    ) { copyModifier, _ ->
                        Text(
                            text = name,
                            style = if (landscape) IosTypography.title2.copy(fontSize = 32.sp, lineHeight = 36.sp)
                            else IosTypography.title2.copy(fontSize = 28.sp, lineHeight = 30.sp),
                            color = colors.content,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = copyModifier,
                        )
                    }
                    if (subtitle.isNotBlank()) {
                        Text(
                            text = subtitle,
                            style = if (landscape) IosTypography.subheadline else IosTypography.subheadline.copy(fontSize = 11.sp, lineHeight = 13.sp, fontWeight = FontWeight.SemiBold),
                            color = colors.secondaryContent,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = DetailPageHorizontalPadding).padding(top = 4.dp),
                        )
                    }
                }

                Row(
                    modifier = Modifier.padding(top = if (landscape) 18.dp else 16.dp, bottom = if (landscape) 8.dp else 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(24.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ArtistActionButton(
                        onClick = onInfoClick,
                        accent = buttonAccent,
                        useAppleAccent = appleAccent != null,
                        landscape = landscape,
                    ) {
                        SfIcon(
                            "info",
                            stringResource(R.string.artist_info_title),
                            size = if (landscape) 28.dp else 24.dp,
                            weight = FontWeight.SemiBold,
                            tint = buttonAccent,
                        )
                    }
                    ArtistActionButton(
                        onClick = onPlayHotSongs,
                        modifier = Modifier.semantics { contentDescription = playHotSongsLabel },
                        accent = buttonAccent,
                        useAppleAccent = appleAccent != null,
                        enabled = canPlayHotSongs,
                        prominent = true,
                        landscape = landscape,
                    ) {
                        SfIcon(
                            "play.fill",
                            null,
                            modifier =
                                Modifier.graphicsLayer {
                                    translationX = 2.dp.toPx()
                                    blendMode = BlendMode.DstOut
                                    compositingStrategy = CompositingStrategy.Offscreen
                                },
                            size = if (landscape) 36.dp else 28.dp,
                            tint = Color.Black,
                        )
                    }
                    if (canFollow) ArtistActionButton(
                        onClick = onFollowClick,
                        accent = buttonAccent,
                        useAppleAccent = appleAccent != null,
                        enabled = !isFollowLoading,
                        landscape = landscape,
                    ) {
                        SfIcon(
                            if (isFollowed) "star.fill" else "star",
                            stringResource(
                                if (isFollowed) R.string.artist_following
                                else R.string.artist_follow
                            ),
                            size = if (landscape) 28.dp else 24.dp,
                            weight = FontWeight.SemiBold,
                            tint = buttonAccent,
                        )
                    }
                }
            }
        },
    )
}

@Composable
private fun rememberArtistLogoState(logo: AppleArtistLogo, width: Dp, height: Dp): AsyncImagePainter.State {
    val context = LocalContext.current
    val density = LocalDensity.current
    val widthPx = with(density) { width.roundToPx().coerceAtLeast(1) }
    val heightPx = with(density) { height.roundToPx().coerceAtLeast(1) }
    val displayUrl = remember(logo, widthPx, heightPx) { logo.displayUrl(maxOf(widthPx, heightPx)) }
    val primaryUrl = if (displayUrl == logo.url) logo.url else {
        key(logo.url, displayUrl) {
            val cachedUrl by produceState<String?>(null) {
                value = if (AppContext.instance.hasCachedImage(logo.url)) logo.url else displayUrl
            }
            cachedUrl
        }
    }
    if (primaryUrl == null) return AsyncImagePainter.State.Empty
    return key(logo.url, displayUrl, primaryUrl) {
        var tryAlternate by remember { mutableStateOf(false) }
        val alternateUrl = (if (primaryUrl == logo.url) displayUrl else logo.url)
            .takeIf { it != primaryUrl }
        val url = if (tryAlternate) alternateUrl ?: primaryUrl else primaryUrl
        val request = remember(context, url, widthPx, heightPx) {
            ImageRequest.Builder(context)
                .data(url)
                .size(widthPx, heightPx)
                .scale(Scale.FIT)
                .precision(Precision.INEXACT)
                .crossfade(false)
                .build()
        }
        val state by key(url) {
            rememberAsyncImagePainter(request, contentScale = ContentScale.Fit)
                .state.collectAsStateWithLifecycle()
        }
        if (state is AsyncImagePainter.State.Error && alternateUrl != null && !tryAlternate) {
            LaunchedEffect(url) { tryAlternate = true }
            AsyncImagePainter.State.Empty
        } else state
    }
}

@Composable
private fun ArtistActionButton(
    onClick: () -> Unit,
    accent: Color,
    useAppleAccent: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    prominent: Boolean = false,
    landscape: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = LocalGlassColors.current
    Box(
        modifier = modifier
            .size(if (landscape) { if (prominent) 72.dp else 48.dp } else { if (prominent) 68.dp else 44.dp })
            .graphicsLayer {
                blendMode = if (useAppleAccent) BlendMode.SrcOver else BlendMode.Luminosity
                compositingStrategy = if (useAppleAccent && !prominent) {
                    CompositingStrategy.Auto
                } else {
                    CompositingStrategy.Offscreen
                }
                alpha = if (enabled) 1f else 0.4f
            }
            .clip(Capsule())
            .then(if (prominent) Modifier else Modifier.border(ArtistCardStrokeWidth, ArtistCardStrokeColor, Capsule()))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        if (prominent) {
            Box(Modifier.fillMaxSize().background(accent))
        } else {
            Box(Modifier.fillMaxSize().background(colors.content.copy(alpha = 0.10f)))
        }
        content()
    }
}

// ─── Album Card ───────────────────────────────────────────────────────────────

@Composable
internal fun ArtistAlbumCard(title: String, cover: String, trackCount: Int, artworkSize: Dp = 116.dp, onClick: () -> Unit) {
    val coverShape = ContinuousRoundedRectangle(8.dp)
    Column(modifier = Modifier.width(artworkSize).clickable(interactionSource = null, indication = null, onClick = onClick)) {
        AsyncImage(
            model = cover,
            contentDescription = title,
            modifier =
                Modifier.size(artworkSize)
                    .clip(coverShape)
                    .homeArtworkBorder(coverShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant),
            contentScale = ContentScale.Crop,
        )
        Spacer(modifier = Modifier.height(6.dp))
        FixedCardCaption(
            title = title,
            subtitle = "$trackCount 首",
        )
    }
}

@Composable
fun AlbumCardShimmer(artworkSize: Dp = 116.dp) {
    Column(modifier = Modifier.width(artworkSize)) {
        Spacer(
            modifier =
                Modifier.size(artworkSize)
                    .clip(ContinuousRoundedRectangle(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
        )
        Spacer(modifier = Modifier.height(6.dp))
        TextPlaceholder(Modifier.width(96.dp).height(14.dp))
        Spacer(modifier = Modifier.height(4.dp))
        TextPlaceholder(Modifier.width(56.dp).height(12.dp))
    }
}

// ─── Header Shimmer ───────────────────────────────────────────────────────────

// ─── Header Shimmer ───────────────────────────────────────────────────────────

@Composable
fun ArtistHeaderShimmer(landscape: Boolean = false, titleModifier: Modifier = Modifier) {
    ShimmerHost {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val heroHeight = if (landscape) maxWidth * ArtistWideHeroRatio else maxWidth
            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                Spacer(
                    Modifier.fillMaxWidth().height(heroHeight)
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.18f)),
                )
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    TextPlaceholder(
                        Modifier.padding(top = if (landscape) 8.dp else 12.dp)
                            .then(titleModifier).width(180.dp)
                            .height(if (landscape) 22.dp else 22.dp),
                        verticalPadding = if (landscape) 0.dp else 4.dp,
                    )
                    TextPlaceholder(
                        Modifier.padding(top = 4.dp).width(120.dp).height(16.dp),
                        verticalPadding = if (landscape) 0.dp else 4.dp,
                    )
                    Row(
                        Modifier.padding(top = if (landscape) 18.dp else 16.dp, bottom = if (landscape) 8.dp else 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        (if (landscape) listOf(48.dp, 72.dp, 48.dp) else listOf(44.dp, 68.dp, 44.dp)).forEach { size ->
                            Spacer(
                                Modifier.size(size).clip(Capsule())
                                    .background(MaterialTheme.colorScheme.surfaceVariant),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistHeroLayout(
    landscape: Boolean,
    stillUrl: String,
    avatarUrl: String,
    motion: SourceArtistMotion?,
    background: Color,
    information: @Composable (Dp) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val heroWidth = maxWidth
        val avatarSize = if (landscape) minOf(heroWidth * 0.18f, 192.dp) else minOf(heroWidth * 0.42f, 220.dp)
        if (landscape && motion != null) {
            // Only artists that publish a moving hero get the wide banner; the rest keep the ring.
            Column(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                // The client paints the hero with the clip's own still frame, not the artist portrait.
                val wideStill = motion?.widePreviewUrl?.takeIf(String::isNotBlank) ?: stillUrl
                Box(Modifier.fillMaxWidth().height(heroWidth * ArtistWideHeroRatio).clipToBounds()) {
                    AsyncImage(
                        model = wideStill,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.matchParentSize(),
                    )
                    MotionArtwork(motion?.wideUrl, Modifier.matchParentSize())
                    // The circle is a window onto the same shoot: it plays the square clip, and its still
                    // frame is that clip's preview, not the artist portrait the hero art happens to be.
                    ArtistCircleAvatar(
                        url = motion?.squarePreviewUrl?.takeIf(String::isNotBlank) ?: avatarUrl,
                        size = avatarSize,
                        motionUrl = motion?.squareUrl,
                        modifier = Modifier.align(Alignment.Center),
                    )
                    ArtistHeroBottomFade(
                        background = background,
                        height = heroWidth * ArtistWideHeroRatio * ArtistHeroFadeRatio,
                        modifier = Modifier.align(Alignment.BottomStart),
                    )
                }
                Box(Modifier.fillMaxWidth()) { information(heroWidth) }
            }
        } else if (landscape) {
            Column(
                Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                ArtistCircleAvatar(avatarUrl, avatarSize)
                Spacer(Modifier.height(24.dp))
                information(heroWidth)
            }
        } else {
            // The page draws the portrait cover behind this block; the title/actions overlap its bottom.
            Box(Modifier.fillMaxWidth()) {
                Spacer(Modifier.fillMaxWidth().height(heroWidth))
                Box(Modifier.fillMaxWidth().padding(top = (heroWidth - 64.dp).coerceAtLeast(0.dp))) {
                    information(heroWidth)
                }
            }
        }
    }
}

/** The artist portrait inside a thin ring; a moving artist plays the square clip there. */
@Composable
private fun ArtistCircleAvatar(
    url: String,
    size: Dp,
    motionUrl: String? = null,
    modifier: Modifier = Modifier,
) {
    // The client frames the portrait with the circle alone: no stroke, no plate.
    Box(modifier.size(size).clip(CircleShape)) {
        AsyncImage(
            model = url,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.matchParentSize(),
        )
        MotionArtwork(motionUrl, Modifier.matchParentSize())
    }
}

/** The hero's bottom edge fades straight into the page colour. */
@Composable
private fun ArtistHeroBottomFade(background: Color, height: Dp, modifier: Modifier = Modifier) {
    if (height <= 0.dp) return
    Box(
        modifier.fillMaxWidth().height(height).background(
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.45f to background.copy(alpha = 0.55f),
                1f to background,
            ),
        ),
    )
}



@Composable
internal fun ArtistFeaturedAlbumInformation(title: String, trackCount: Int, releaseDate: String? = null, landscape: Boolean) {
    val metadataStyle = if (landscape) IosTypography.subheadline
        else IosTypography.subheadline.copy(fontSize = 13.sp, lineHeight = 18.sp)
    releaseDate?.takeIf(String::isNotBlank)?.let {
        Text(it, style = metadataStyle, color = LocalGlassColors.current.secondaryContent)
    }
    Text(title, style = if (landscape) IosTypography.headline else IosTypography.headline.copy(
        fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold),
        maxLines = if (landscape) 3 else 2, overflow = TextOverflow.Ellipsis,
        color = LocalGlassColors.current.content)
    Text(stringResource(R.string.playlist_song_count, trackCount), style = metadataStyle,
        color = LocalGlassColors.current.secondaryContent)
}

@Composable
internal fun ArtistFeaturedAlbumLayout(
    landscape: Boolean,
    artworkHeight: Dp,
    artwork: @Composable (Modifier) -> Unit,
    information: @Composable () -> Unit,
    action: @Composable () -> Unit,
    onClick: (() -> Unit)? = null,
) {
    val colors = LocalGlassColors.current
    val shape = ContinuousRoundedRectangle(24.dp)
    val coverSize = if (landscape) artworkHeight else 88.dp
    Row(
        Modifier.fillMaxWidth().padding(horizontal = if (landscape) DetailPageHorizontalPadding else 20.dp)
            .padding(top = if (landscape) 0.dp else 8.dp, bottom = if (landscape) 0.dp else 8.dp)
            .then(if (landscape) Modifier else Modifier.clip(shape)
                .background(colors.content.copy(alpha = 0.10f))
                .border(ArtistCardStrokeWidth, ArtistCardStrokeColor, shape))
            .then(if (onClick != null) Modifier.clickable(interactionSource = null, indication = null, onClick = onClick) else Modifier)
            .then(if (landscape) Modifier else Modifier.padding(12.dp)),
        horizontalArrangement = Arrangement.spacedBy(if (landscape) 16.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val coverShape = ContinuousRoundedRectangle(if (landscape) 8.dp else 10.dp)
        artwork(Modifier.size(coverSize).clip(coverShape).homeArtworkBorder(coverShape))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (landscape) 4.dp else 0.dp)) {
            information()
            if (landscape) Box(Modifier.padding(top = 4.dp)) { action() }
        }
        if (!landscape) action()
    }
}

@Composable
private fun ArtistFeaturedAlbumPlaceholder(artworkHeight: Dp = ArtistPopularSongsHeight, landscape: Boolean = true) {
    ArtistFeaturedAlbumLayout(landscape, artworkHeight,
        artwork = { Spacer(it.background(MaterialTheme.colorScheme.surfaceVariant)) },
        information = { repeat(3) { TextPlaceholder() } },
        action = {
            Box(Modifier.size(44.dp), contentAlignment = Alignment.Center) {
                Spacer(Modifier.size(if (landscape) 36.dp else 32.dp).clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant))
            }
        },
    )
}

@Composable
internal fun ArtistPopularSongs(
    tracks: List<MediaMetadata>,
    favoriteIds: Set<String>,
    viewportWidth: Dp,
    onClick: (Int) -> Unit,
    onMore: (MediaMetadata, Rect) -> Unit,
    onHeightChanged: (Int) -> Unit,
    menuAnchorState: TrackMenuAnchorState? = null,
) {
    val spacing = homeCardSpacing(true)
    val columnWidth = minOf(
        homePlaylistCardSize(true) * 2 + spacing,
        (viewportWidth - DetailPageHorizontalPadding * 2 - HomeSongNextPagePeek).coerceAtLeast(220.dp),
    )
    Row(
        Modifier.padding(horizontal = DetailPageHorizontalPadding)
            .onSizeChanged { onHeightChanged(it.height) },
        horizontalArrangement = Arrangement.spacedBy(spacing),
    ) {
        repeat((tracks.size + 2) / 3) { column ->
            val start = column * 3
            HomeSongColumn(minOf(3, tracks.size - start), Modifier.width(columnWidth), ArtistSongCoverSize) { row ->
                val index = start + row
                val track = tracks[index]
                Box {
                    if (track.mediaId in favoriteIds) {
                        FavoriteTrackStar(Modifier.align(Alignment.CenterStart).offset(x = (-14).dp)
                            .testTag("ArtistSongFavorite:${track.id}"))
                    }
                    HomeSongListRow(
                        track.coverUrl,
                        track.title,
                        track.artists.joinToString(" / ") { it.name },
                        onClick = { onClick(index) },
                        onMore = { onMore(track, it) },
                        moreModifier = Modifier.testTag("ArtistSongMore:${track.id}"),
                        coverSize = ArtistSongCoverSize,
                        menuAnchorState = menuAnchorState,
                        trackRef = track.trackRef,
                        hasAlternateVersion = track.hasAlternateVersion,
                    )
                }
            }
        }
    }
}

// ─── Shared ───────────────────────────────────────────────────────────────────

@Composable
fun SectionTitle(
    title: String,
    onClick: (() -> Unit)? = null,
    // A shelf without a chevron used to leave only 4dp between its title and its cards.
    bottomPadding: Dp = 12.dp,
    landscape: Boolean = false,
    topPadding: Dp = 20.dp,
) {
    Box(
        Modifier.fillMaxWidth().padding(
            start = if (landscape) DetailPageHorizontalPadding else 20.dp,
            end = if (landscape) DetailPageHorizontalPadding else 20.dp,
            top = topPadding,
            bottom = bottomPadding,
        ),
    ) {
        Row(
            if (onClick != null) Modifier.clickable(interactionSource = null, indication = null, onClick = onClick)
            else Modifier,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                title,
                style = if (landscape) MaterialTheme.typography.titleMedium.copy(fontSize = 20.sp, lineHeight = 24.sp)
                    else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
            )
            if (onClick != null) {
                SfIcon(
                    "chevron.forward", null, size = if (landscape) 18.dp else 16.dp,
                    weight = FontWeight.SemiBold, tint = LocalGlassColors.current.secondaryContent,
                )
            }
        }
    }
}

@Composable
fun ErrorItem(message: String) {
    Text(
        text = message,
        modifier = Modifier.padding(horizontal = DetailPageHorizontalPadding, vertical = 20.dp),
        color = MaterialTheme.colorScheme.error
    )
}
