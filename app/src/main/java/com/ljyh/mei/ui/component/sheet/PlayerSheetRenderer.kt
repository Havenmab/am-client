package com.ljyh.mei.ui.component.sheet

import io.github.neoruaa.glasmio.scaffold.GlasmioBottomSheetState
import io.github.neoruaa.glasmio.scaffold.HorizontalSwipeDirection

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.RoundedCorner
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.registerOnLayoutRectChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.layout.layout
import androidx.compose.ui.node.DelegatableNode.RegistrationHandle
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.UnplacedAwareModifierNode
import androidx.compose.ui.node.requireLayoutCoordinates
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.github.neoruaa.glasmio.glass.render.Backdrop
import com.kyant.capsule.ContinuousRoundedRectangle
import com.kyant.capsule.Continuity
import com.kyant.capsule.continuities.G1Continuity
import io.github.neoruaa.glasmio.glass.GlassPressHighlight
import io.github.neoruaa.glasmio.core.LocalGlassColors
import com.ljyh.mei.ui.component.player.AutoMixIncomingArtwork
import com.ljyh.mei.ui.component.player.LocalMiniPlayerAppearance
import com.ljyh.mei.ui.component.player.LocalPlayerArtwork
import com.ljyh.mei.ui.component.player.component.usesLegacyPlayerBlendClamp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal val LocalPlayerSheet = staticCompositionLocalOf<PlayerSheetLayers?> { null }

@Stable
internal class PlayerSheetLayers(
    val state: GlasmioBottomSheetState,
    val miniHost: GraphicsLayer,
    val miniContent: GraphicsLayer,
    val miniTrailingContent: GraphicsLayer,
    val fullContent: GraphicsLayer,
    private val scope: CoroutineScope,
    val fixedSizeContent: Boolean,
) {
    val trackSwipe = com.ljyh.mei.ui.component.player.PlayerTrackSwipeState(scope)
    val hdrArtworkBounds = mutableStateMapOf<Modifier.Node, Rect>()
    private val motionPath = PlayerSheetMotionPath(state.isExpanded)
    var coverSwipeEnabled by mutableStateOf(false)
    var metadataSwipeActive by mutableStateOf(false)

    /**
     * True while a finger rests on the lyrics view. The lyrics scroll themselves, and an embedded
     * view hands its drag to a Compose gesture that claims it, so the player's own drag has to stand
     * back or it would collapse the player instead of letting the lyrics move.
     */
    @Volatile var lyricsGestureActive: Boolean = false
    private var hostDensity by mutableStateOf(1f)
    private var closingDrag by mutableStateOf(false)
    private val release = PlayerSheetRelease()
    private var releaseJob: Job? = null

    fun expand() {
        if (!isTransitioning && state.isCollapsed) state.expand(playerSheetSpring())
    }

    fun collapse() {
        if (!isTransitioning && state.isExpanded) state.collapse(playerSheetSpring())
    }

    fun beginClosingDrag() {
        if (state.isExpanded) {
            closingDrag = true
            trailingAnchor.anchorsRight(1f)
            motionPath.reset(true, state.progress)
        }
    }

    fun endDrag(velocityY: Float) {
        if (!closingDrag) return
        val start = motionFrame
        val returning = state.targetAnchor == io.github.neoruaa.glasmio.scaffold.expandedAnchor
        val target = if (returning) hostBounds else sourceContainer
        closingDrag = false
        releaseJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            release.settle(start, target, returning, velocityY)
        }
    }

    fun dispose() {
        releaseJob?.cancel()
        trackSwipe.dispose()
    }

    private fun baseMotionFrame(progress: Float, closing: Boolean) = PlayerSheetMotionFrame(
        playerContainerRect(sourceContainer, hostBounds, progress), progress,
    )
    private var motionGeometryVersion by mutableIntStateOf(0)
    private val cachedMotionFrame = derivedStateOf(structuralEqualityPolicy()) {
        motionGeometryVersion
        // The sheet state clamps at its anchors. Keep the released top free to pass them.
        release.frame ?: when {
            portraitTransition && sourceContainer.isUsable() ->
                playerPortraitMotionFrame(sourceContainer, hostBounds, state.progress)
            closingDrag -> playerClosingDragFrame(hostBounds, state.progress,
                (state.expandedBound.value - state.collapsedBound.value) * hostDensity)
            else -> motionPath.frame(state.progress, ::baseMotionFrame)
        }
    }
    private val motionFrame get() = cachedMotionFrame.value
    val backgroundOffset get() = if (fixedSizeContent) {
        containerBounds.topLeft - hostBounds.topLeft
    } else motionOffset
    val motionProgress get() = motionFrame.morphProgress
    val containerBounds get() = motionFrame.bounds
    val motionOffset get(): Offset {
        val frame = motionFrame
        val linear = playerContainerRect(sourceContainer, hostBounds, frame.morphProgress)
        return Offset(0f, frame.bounds.top - linear.top)
    }
    fun containerCornerRadius(screenRadius: Float): Float = if (portraitTransition) {
        playerPortraitCornerRadius(
            if (portraitFillsPage) miniArtworkCornerRadius.value * hostDensity else sourceContainer.height / 2f,
            maxOf(screenRadius, 16f * hostDensity),
            motionProgress, containerBounds.top - hostBounds.top,
        )
    } else if (motionPath.closing && isTransitioning) {
        playerClosingCornerRadius(sourceContainer.height / 2f, screenRadius, motionProgress)
    } else playerContainerCornerRadius(sourceContainer.height / 2f, screenRadius, motionProgress)

    val portraitBarTranslationY: Float get() =
        if ((closingDrag || release.isRunning) && portraitTransition) containerBounds.top - sourceContainer.top
        else 0f

    private val transitioning = derivedStateOf { closingDrag || state.isTransitioning || release.isRunning }
    val isTransitioning get() = transitioning.value
    var hostBounds by mutableStateOf(Rect.Zero)
        private set
    var miniBounds by mutableStateOf(Rect.Zero)
    var miniContentBounds by mutableStateOf(Rect.Zero)
    var miniTrailingBounds by mutableStateOf(Rect.Zero)
    var miniArtworkBounds by mutableStateOf(Rect.Zero)
    var miniArtworkCornerRadius by mutableStateOf(com.ljyh.mei.constants.MiniPlayerArtworkCornerRadius)
    var fullArtworkBounds by mutableStateOf(Rect.Zero)
    var fullArtworkLayoutSize by mutableStateOf(IntSize.Zero)
    var fullArtworkGeometry by mutableStateOf<(() -> PlayerArtworkGeometry)?>(null)
    var artworkPlaybackScale by mutableStateOf<(() -> Float)?>(null)
    var artworkCornerRadius by mutableStateOf<() -> Dp>({ 12.dp })
    var artworkShadowElevation by mutableStateOf<() -> Dp>({ 16.dp })
    var artworkBackgroundColor by mutableStateOf(Color.Transparent)
    var artworkSourceAvailable by mutableStateOf(false)
    var sharedArtworkEnabled by mutableStateOf(true)
    var circularArtwork by mutableStateOf(false)
    var miniLayoutCoordinates: LayoutCoordinates? = null
    private var frozenMiniContent: Rect? = null
    private var frozenMiniArtwork: Rect? = null
    private var frozenContainer: Rect? = null
    private var miniPressedBounds = Rect.Zero
    private var openingPressedContainer: Rect? = null
    private val pressRelease = PlayerPressRelease()
    private val pressLight = PlayerPressLight(scope)
    private val pressFraction get() = pressRelease.fraction(state.progress)
    private var pressHighlightSize = Size.Zero

    private var miniPressHighlight = GlassPressHighlight()
    val transitionPressHighlight get() = pressLight.current(state.progress, transitionPressHighlightBounds)
    val transitionPressHighlightBounds get() = playerPressHighlightRect(
        pressHighlightSize,
        containerBounds,
    )
    val transitionPressLayoutSize get() = (frozenContainer ?: sourceContainer).size
    val collapsedPressHighlight get() =
        if (state.isCollapsed && pressLight.hasCapture) transitionPressHighlight else null

    fun updatePressHighlightPointer(rootPosition: Offset) = pressLight.updatePointer(rootPosition)

    fun updateMiniPressHighlight(bounds: Rect, highlight: GlassPressHighlight) {
        if (!isTransitioning) {
            if (highlight.progress > 0f && pressLight.hasCapture) pressLight.clear()
            miniPressedBounds = bounds
            miniPressHighlight = highlight
        }
    }

    var miniContentCoordinates: LayoutCoordinates? = null
    var miniTrailingCoordinates: LayoutCoordinates? = null
    var miniArtworkCoordinates: LayoutCoordinates? = null
    var fullArtworkCoordinates: LayoutCoordinates? = null
    val sourceMiniContent get() = openingBounds(
        frozenMiniContent,
        miniLayoutBounds(miniContentCoordinates) ?: miniContentBounds,
    )
    val miniScaleX get() = sourceMiniContent.width / miniContent.size.width.coerceAtLeast(1)
    val miniScaleY get() = sourceMiniContent.height / miniContent.size.height.coerceAtLeast(1)
    private var frozenMiniTrailing: Rect? = null
    val sourceMiniTrailing get() = openingBounds(
        frozenMiniTrailing,
        miniLayoutBounds(miniTrailingCoordinates) ?: miniTrailingBounds,
    )
    val miniTrailingScaleX get() = sourceMiniTrailing.width / miniTrailingContent.size.width.coerceAtLeast(1)
    val miniTrailingScaleY get() = sourceMiniTrailing.height / miniTrailingContent.size.height.coerceAtLeast(1)
    private var frozenTargetArtwork by mutableStateOf<PlayerArtworkGeometry?>(null)
    private val recordedTransitionLayers = PlayerSheetCaptures<GraphicsLayer>()
    private var transitionCaptureActive = false
    private val trailingAnchor = PlayerMiniTrailingAnchor()

    fun trailingAnchorsRight() = trailingAnchor.anchorsRight(state.progress)

    val sourceContainer get() = openingBounds(frozenContainer, miniBounds)
    val sourceArtwork get() = openingBounds(
        frozenMiniArtwork,
        miniLayoutBounds(miniArtworkCoordinates) ?: miniArtworkBounds,
    )
    private val targetArtworkGeometry get() = frozenTargetArtwork ?: playerArtworkTargetGeometry(
        fullArtworkGeometry?.invoke(),
        hostBounds,
        artworkPlaybackScale?.invoke(),
    ) {
        PlayerArtworkGeometry(fullArtworkCoordinates.visualBounds() ?: fullArtworkBounds, fullArtworkLayoutSize)
    }
    val targetPortrait get() = targetArtworkGeometry.portraitBounds
    val portraitTransition get() = isTransitioning && targetPortrait != null
    val targetArtwork get() = targetArtworkGeometry.bounds

    // Both images use the same top edge and width through the handoff.
    fun movingArtwork(target: Rect): Rect = playerContainerAnchoredArtworkRect(
        sourceArtwork, target, sourceContainer, hostBounds, motionProgress,
    ).translate(-hostBounds.topLeft)

    // The video scales uniformly. Its visible height shrinks to the square cover independently
    // of the glass bar, so the background and controls must both clip at the cover's bottom.
    val portraitFillsPage get() = isTransitioning && targetPortrait == hostBounds && sourceArtwork.isUsable()
    val pageBounds by derivedStateOf(structuralEqualityPolicy()) {
        if (portraitFillsPage) movingArtwork(hostBounds).translate(motionOffset)
        else containerBounds.translate(-hostBounds.topLeft)
    }

    fun movingCard(): Rect {
        val portrait = targetPortrait ?: return movingArtwork(targetArtwork)
        return movingArtwork(playerPortraitCardTarget(portrait, targetArtwork, targetArtworkOpacity, motionProgress))
    }

    val targetArtworkLayoutSize get() = targetArtworkGeometry.layoutSize
    val targetArtworkOpacity get() = targetArtworkGeometry.opacity
    val targetArtworkClipBounds get() = targetArtworkGeometry.clipBounds
    val visibleArtworkBounds: Rect
        get() {
            val artwork = targetArtworkGeometry
            if (artwork.opacity <= 0f) return Rect.Zero
            return artwork.clipBounds?.let(artwork.bounds::intersect) ?: artwork.bounds
        }
    // Ownership only changes when eligibility changes. Its geometry may read the
    // press-release progress, but endpoint display lists need no per-frame invalidation.
    private val artworkOwnership = derivedStateOf(structuralEqualityPolicy()) {
        isTransitioning && playerSharesArtwork(
            true, sharedArtworkEnabled, artworkSourceAvailable,
            sourceArtwork, targetArtwork, hostBounds,
        )
    }
    val sharesArtwork get() = artworkOwnership.value

    private fun openingBounds(capturedBounds: Rect?, currentBounds: Rect): Rect = playerMiniTransitionBounds(
        capturedBounds ?: currentBounds,
        frozenContainer,
        openingPressedContainer,
        currentBounds,
        pressFraction,
        state.progress,
    )

    // Both coordinates are inside the same press-transformed glass layer. Relative
    // coordinates cancel that transform; layout sizes never include its scale.
    fun miniLayoutBounds(child: LayoutCoordinates?, container: Rect = miniBounds): Rect? {
        val layout = miniLayoutCoordinates ?: return null
        if (!layout.isAttached || child == null || !child.isAttached) return null
        val offset = layout.localPositionOf(child, Offset.Zero)
        val scaleX = container.width / layout.size.width.coerceAtLeast(1)
        val scaleY = container.height / layout.size.height.coerceAtLeast(1)
        return Rect(
            container.topLeft + Offset(offset.x * scaleX, offset.y * scaleY),
            Size(child.size.width * scaleX, child.size.height * scaleY),
        )
    }

    /** Capture the live pressed geometry before either gesture owner resets its layer. */
    fun prepareTransition() {
        if (frozenContainer != null || !miniBounds.isUsable()) return
        val visualContainer = miniLayoutCoordinates.visualBounds()
        val rawContainer = playerMiniLayoutRect(
            visualContainer,
            miniPressedBounds,
            miniLayoutCoordinates?.size ?: IntSize(miniBounds.width.roundToInt(), miniBounds.height.roundToInt()),
            miniBounds,
        )
        frozenMiniContent = miniLayoutBounds(miniContentCoordinates, rawContainer) ?: miniContentBounds
        frozenMiniTrailing = miniLayoutBounds(miniTrailingCoordinates, rawContainer) ?: miniTrailingBounds
        frozenMiniArtwork = miniLayoutBounds(miniArtworkCoordinates, rawContainer) ?: miniArtworkBounds
        frozenContainer = rawContainer
        openingPressedContainer = if (miniPressedBounds.isUsable()) {
            visualContainer ?: miniPressedBounds.translate(rawContainer.topLeft)
        } else null
        pressRelease.reset()
        pressHighlightSize = (openingPressedContainer ?: rawContainer).size
        pressLight.capture(miniPressHighlight)
        motionGeometryVersion++
    }

    fun releasePressHighlight() = pressLight.release(state.progress, transitionPressHighlightBounds)

    fun updateHost(bounds: Rect, density: Float = 1f) {
        hostDensity = density
        if (bounds == hostBounds) return
        hostBounds = bounds
        frozenContainer = null
        openingPressedContainer = null
        frozenTargetArtwork = null
        frozenMiniContent = null
        frozenMiniTrailing = null
        frozenMiniArtwork = null
    }

    fun updateFrozenBounds() {
        if (!isTransitioning) {
            closingDrag = false
            release.reset()
            motionPath.reset(state.isExpanded, state.progress)
            if (transitionCaptureActive) motionGeometryVersion++
            transitionCaptureActive = false
            trailingAnchor.reset()
            recordedTransitionLayers.clear()
            if (state.isExpanded) {
                pressLight.clear()
                miniPressHighlight = GlassPressHighlight()
                miniPressedBounds = Rect.Zero
                openingPressedContainer = null
            }
            frozenTargetArtwork = null
            // Retain the opening capture only for continuity during an early reversal.
            // A full-player return uses the settled mini-player layout directly.
            if (state.isCollapsed || state.isDismissed) {
                frozenContainer = null
                openingPressedContainer = null
                frozenMiniContent = null
                frozenMiniTrailing = null
                frozenMiniArtwork = null
            }
            pressRelease.reset()
            if (state.isExpanded) pressRelease.update(1f)
        } else {
            if (!transitionCaptureActive) {
                transitionCaptureActive = true
                recordedTransitionLayers.clear()
            }
            pressRelease.update(state.progress)
            prepareTransition()
            val target = targetArtworkGeometry
            if (frozenTargetArtwork == null && target.bounds.isUsable()) {
                frozenTargetArtwork = target
            }
        }
    }

    fun shouldCapture(layer: GraphicsLayer): Boolean =
        // Lyrics keep updating in the full foreground; mini snapshots retain ownership.
        isTransitioning && !(layer === miniHost && portraitTransition) &&
            recordedTransitionLayers.shouldCapture(layer, sharesArtwork, live = layer === fullContent)

    fun updateTransitionFrame() {
        pressRelease.update(state.progress)
    }

    fun markCaptured(layer: GraphicsLayer) {
        recordedTransitionLayers.markCaptured(layer, sharesArtwork)
    }
}

/** Root-space child bounds already contain the Backdrop graphics-layer transform. */
private fun LayoutCoordinates?.visualBounds(): Rect? {
    if (this == null || !isAttached) return null
    return Rect(localToRoot(Offset.Zero), localToRoot(Offset(size.width.toFloat(), size.height.toFloat())))
}

@Composable
internal fun rememberPlayerSheetLayers(state: GlasmioBottomSheetState): PlayerSheetLayers {
    val scope = rememberCoroutineScope()
    val miniHost = rememberGraphicsLayer()
    val mini = rememberGraphicsLayer()
    val miniTrailing = rememberGraphicsLayer()
    val full = rememberGraphicsLayer()
    val wide = com.ljyh.mei.ui.component.utils.rememberDeviceInfo().usesWideLayout
    val layers = remember(state, miniHost, mini, miniTrailing, full, scope, wide) {
        PlayerSheetLayers(state, miniHost, mini, miniTrailing, full, scope, fixedSizeContent = wide)
    }
    DisposableEffect(layers) { onDispose { layers.dispose() } }
    return layers
}

/** Always draw live at rest. Recording is only a source for the shared transition. */
internal fun Modifier.recordPlayerContent(
    layers: PlayerSheetLayers,
    layer: GraphicsLayer,
    warmWhileVisible: Boolean = false,
    warmWhileHidden: Boolean = false,
    drawInPlace: () -> Boolean,
): Modifier = drawWithContent {
    val visible = drawInPlace()
    if ((warmWhileVisible && visible) ||
        (warmWhileHidden && !visible && !layers.isTransitioning) || layers.shouldCapture(layer)) {
        layer.record { this@drawWithContent.drawContent() }
        layers.markCaptured(layer)
    }
    if (visible) {
        if (warmWhileVisible) {
            // The mini player and its first moving frame use the same current display list.
            layer.alpha = 1f
            drawLayer(layer)
        } else {
            drawContent()
        }
    }
}

@Composable
internal fun Modifier.playerArtwork(
    cornerRadius: () -> Dp = { 12.dp },
    circle: Boolean = false,
    shared: Boolean = true,
    shadowElevation: () -> Dp = { 16.dp },
    backgroundColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    geometry: (() -> PlayerArtworkGeometry)? = null,
    playbackScale: (() -> Float)? = null,
): Modifier {
    val layers = LocalPlayerSheet.current ?: return this
    SideEffect {
        layers.sharedArtworkEnabled = shared
        layers.artworkCornerRadius = cornerRadius
        layers.circularArtwork = circle
        layers.artworkShadowElevation = shadowElevation
        layers.artworkBackgroundColor = backgroundColor
        layers.fullArtworkGeometry = geometry
        layers.artworkPlaybackScale = playbackScale
    }
    DisposableEffect(layers) {
        onDispose {
            layers.fullArtworkGeometry = null
            layers.artworkPlaybackScale = null
            layers.fullArtworkCoordinates = null
            layers.fullArtworkBounds = Rect.Zero
            layers.fullArtworkLayoutSize = IntSize.Zero
        }
    }
    return onGloballyPositioned {
        layers.fullArtworkCoordinates = it
        // Preserve the full size and offscreen position of a paged-out cover.
        layers.fullArtworkBounds = it.visualBounds() ?: Rect.Zero
        layers.fullArtworkLayoutSize = it.size
    }
        .drawWithContent {
            // The resident Image owns the painter independently of this draw callback.
            // Endpoint drawing never records a second copy for the shared artwork.
            if (!shared || !layers.sharesArtwork) drawContent()
        }
}

@Composable
internal fun Modifier.preservePlayerArtworkHdr(
    clipBounds: (() -> Rect?)? = null,
): Modifier {
    if (!usesLegacyPlayerBlendClamp()) return this
    val layers = LocalPlayerSheet.current ?: return this
    return this then PreservePlayerArtworkHdrElement(layers, clipBounds)
}

private data class PreservePlayerArtworkHdrElement(
    val layers: PlayerSheetLayers,
    val clipBounds: (() -> Rect?)?,
) : ModifierNodeElement<PreservePlayerArtworkHdrNode>() {
    override fun create() = PreservePlayerArtworkHdrNode(layers, clipBounds)

    override fun update(node: PreservePlayerArtworkHdrNode) {
        node.updateSheet(layers, clipBounds)
    }
}

private class PreservePlayerArtworkHdrNode(
    private var layers: PlayerSheetLayers,
    private var clipBounds: (() -> Rect?)?,
) : Modifier.Node(), UnplacedAwareModifierNode {
    private var registration: RegistrationHandle? = null

    override fun onAttach() {
        registration = registerOnLayoutRectChanged(throttleMillis = 0, debounceMillis = 0) { rect ->
            val bounds = rect.boundsInRoot
            val raw = Rect(
                bounds.left.toFloat(),
                bounds.top.toFloat(),
                bounds.right.toFloat(),
                bounds.bottom.toFloat(),
            )
            val clipped = clipBounds?.invoke()?.let(raw::intersect) ?: raw
            if (clipped.isUsable()) {
                if (layers.hdrArtworkBounds[this] != clipped) {
                    layers.hdrArtworkBounds[this] = clipped
                }
            } else {
                layers.hdrArtworkBounds.remove(this)
            }
        }
    }

    override fun onUnplaced() {
        layers.hdrArtworkBounds.remove(this)
    }

    override fun onDetach() {
        registration?.unregister()
        registration = null
        onUnplaced()
    }

    fun updateSheet(sheet: PlayerSheetLayers, nextClipBounds: (() -> Rect?)?) {
        clipBounds = nextClipBounds
        if (layers === sheet) return
        layers.hdrArtworkBounds.remove(this)?.let { sheet.hdrArtworkBounds[this] = it }
        layers = sheet
    }
}

@Composable
private fun Modifier.observePressHighlight(layers: PlayerSheetLayers): Modifier {
    val coordinates = remember { mutableStateOf<LayoutCoordinates?>(null) }
    return onGloballyPositioned { coordinates.value = it }
        .pointerInput(layers) {
            // Observe consumed moves on the existing hit path without claiming the page.
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                var pointer = down.id
                try {
                    do {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == pointer } ?: break
                        coordinates.value?.takeIf { it.isAttached }?.let {
                            layers.updatePressHighlightPointer(it.localToRoot(change.position))
                        }
                        val next = event.changes.firstOrNull { it.pressed } ?: break
                        if (!change.pressed) pointer = next.id
                    } while (true)
                } finally {
                    layers.releasePressHighlight()
                }
            }
        }
}

@Composable
private fun Modifier.sheetGestures(
    state: GlasmioBottomSheetState,
    layers: PlayerSheetLayers,
    onHorizontalSwipe: ((HorizontalSwipeDirection) -> Unit)?,
): Modifier {
    val connection = com.ljyh.mei.ui.local.LocalPlayerConnection.current
    val haptics = LocalHapticFeedback.current
    val coordinates = remember { mutableStateOf<LayoutCoordinates?>(null) }
    return onGloballyPositioned { coordinates.value = it }.observePressHighlight(layers)
        .pointerInput(state, onHorizontalSwipe, connection, layers.coverSwipeEnabled, haptics) {
        if (onHorizontalSwipe == null || !layers.coverSwipeEnabled || connection == null) return@pointerInput
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            fun rootPosition(position: Offset) = coordinates.value?.takeIf { it.isAttached }?.localToRoot(position)
            val origin = rootPosition(down.position) ?: return@awaitEachGesture
            if (layers.metadataSwipeActive || layers.isTransitioning || !playerCoverSwipeStartsInside(
                    layers.coverSwipeEnabled, origin, layers.targetArtwork,
                    layers.targetArtworkClipBounds, layers.targetArtworkOpacity,
                )) return@awaitEachGesture
            val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, _ ->
                if (!layers.metadataSwipeActive && !layers.isTransitioning && !layers.lyricsGestureActive) {
                    change.consume()
                }
            } ?: return@awaitEachGesture
            if (layers.lyricsGestureActive) return@awaitEachGesture
            val metadata = connection.mediaMetadata.value ?: return@awaitEachGesture
            val width = layers.targetArtwork.width.roundToInt().coerceAtLeast(1)
            val tracker = VelocityTracker()
            tracker.addPosition(down.uptimeMillis, origin)
            val startPosition = rootPosition(start.position) ?: return@awaitEachGesture
            tracker.addPosition(start.uptimeMillis, startPosition)
            var distance = startPosition.x - origin.x
            layers.trackSwipe.begin(connection, metadata)
            var thresholdReached = false
            fun updateSwipe() {
                layers.trackSwipe.drag(distance / width)
                val direction = if (distance < 0f) 1 else -1
                val reached = kotlin.math.abs(layers.trackSwipe.fraction) >= 0.5f &&
                    layers.trackSwipe.captured?.getOrNull(direction + 1) != null
                if (reached && !thresholdReached) {
                    haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                }
                thresholdReached = reached
            }
            updateSwipe()
            var completed = false
            try {
                val released = horizontalDrag(start.id) { change ->
                    val position = rootPosition(change.position) ?: return@horizontalDrag
                    tracker.addPosition(change.uptimeMillis, position)
                    distance = position.x - origin.x
                    updateSwipe()
                    change.consume()
                }
                if (released) {
                    completed = true
                    layers.trackSwipe.settle(connection, com.ljyh.mei.ui.component.player.miniPlayerSwipeDirection(
                        distance, width, tracker.calculateVelocity().x,
                    ))
                }
            } finally {
                if (!completed) layers.trackSwipe.settle(connection, 0)
            }
        }
}.pointerInput(state, layers.metadataSwipeActive) {
    if (layers.metadataSwipeActive) return@pointerInput
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        var firstDelta = 0f
        val start = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
            // A horizontal child keeps events available to native glass feedback.
            // Claim vertical slop only while the sheet still owns this gesture.
            if (!layers.metadataSwipeActive && !layers.isTransitioning && !layers.lyricsGestureActive) {
                firstDelta = overSlop
                change.consume()
            }
        } ?: return@awaitEachGesture
        // The finger went down on the lyrics: they scroll, the player stays where it is.
        if (layers.lyricsGestureActive) return@awaitEachGesture
        val tracker = VelocityTracker()
        tracker.addPointerInputChange(start)
        layers.prepareTransition()
        layers.beginClosingDrag()
        state.beginDrag()
        state.dispatchRawDelta(firstDelta)
        var completed = false
        try {
            val released = verticalDrag(start.id) { change ->
                tracker.addPointerInputChange(change)
                state.dispatchRawDelta(change.positionChange().y)
                change.consume()
            }
            if (released) {
                completed = true
                layers.releasePressHighlight()
                val velocityY = tracker.calculateVelocity().y
                state.performFling(-velocityY, null)
                layers.endDrag(velocityY)
            }
        } finally {
            if (!completed) {
                layers.releasePressHighlight()
                state.cancelDrag()
                layers.endDrag(0f)
            }
        }
    }
}

}

/** Clip hidden controls' hit testing as well as their drawing; consuming a down is too late
 * to pass it to a sibling page underneath the player. Existing drag streams stay attached.
 */
@Composable
private fun Modifier.clipPlayerRecordingHost(
    layers: PlayerSheetLayers,
    expandedCornerRadius: Float,
    mini: Boolean = false,
): Modifier {
    val origin = remember { mutableStateOf(Offset.Zero) }
    // Translate the rendered bar outside its alpha layer. Its measured anchor must stay fixed.
    val barMotion = if (mini) Modifier.drawWithContent {
        val dy = layers.portraitBarTranslationY
        if (dy == 0f) drawContent() else withTransform({ translate(0f, dy) }) {
            this@drawWithContent.drawContent()
        }
    } else Modifier
    return onGloballyPositioned { origin.value = it.positionInRoot() }
        .then(barMotion)
        .graphicsLayer {
            val keepBar = mini && layers.portraitTransition
            alpha = if (keepBar) 1f - playerPortraitReveal(layers.motionProgress) else 1f
            clip = layers.isTransitioning && (!keepBar || alpha == 0f)
            if (keepBar && clip) {
                shape = PlayerHitShape(Rect.Zero, 0f)
            } else if (clip) {
                val bounds = layers.pageBounds.translate(layers.hostBounds.topLeft - origin.value)
                val radius = layers.containerCornerRadius(expandedCornerRadius)
                // The visible shell keeps its continuous corners in its draw clip.
                // A native rounded outline avoids a full-screen path mask while keeping
                // hidden controls from intercepting touches in the exposed page corners.
                shape = object : Shape {
                    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
                        Outline.Rounded(RoundRect(bounds, CornerRadius(radius)))
                }
            }
        }
}

private class PlayerHitShape(private val bounds: Rect, private val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        if (bounds.isEmpty) return Outline.Rectangle(Rect.Zero)
        val outline = ContinuousRoundedRectangle(with(density) { radius.toDp() })
            .createOutline(bounds.size, layoutDirection, density)
        return Outline.Generic(Path().apply {
            when (outline) {
                is Outline.Rectangle -> addRect(outline.rect)
                is Outline.Rounded -> addRoundRect(outline.roundRect)
                is Outline.Generic -> addPath(outline.path)
            }
            translate(bounds.topLeft)
        })
    }
}

/** Clip the retained mesh background to the moving player shell. */
private fun Modifier.clipPlayerBackground(
    layers: PlayerSheetLayers,
    expandedCornerRadius: Float,
    translateContent: Boolean = true,
): Modifier = graphicsLayer {
    // Bound the full-screen background layer to the visible shell during motion.
    // The draw clip below applies the exact continuous outline.
    val offset = if (translateContent) layers.backgroundOffset else Offset.Zero
    translationX = offset.x
    translationY = offset.y
    clip = layers.isTransitioning
    if (clip) {
        val bounds = layers.pageBounds.translate(-offset)
        shape = object : Shape {
            override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
                Outline.Rectangle(bounds)
        }
    }
}.drawWithCache {
    if (!layers.isTransitioning) {
        onDrawWithContent { drawContent() }
    } else {
        val offset = if (translateContent) layers.backgroundOffset else Offset.Zero
        val bounds = layers.pageBounds.translate(-offset)
        val radius = layers.containerCornerRadius(expandedCornerRadius)
        val outline = PlayerHitShape(bounds, radius).createOutline(size, layoutDirection, this)
        val path = (outline as? Outline.Generic)?.path
        onDrawWithContent {
            if (path != null) {
                clipPath(path) { this@onDrawWithContent.drawContent() }
            }
        }
    }
}

@Composable
fun BottomSheet(
    state: GlasmioBottomSheetState,
    modifier: Modifier = Modifier,
    collapsedDragOffset: () -> Dp = { 0.dp },
    collapsedDragHeight: Dp = 0.dp,
    topDragHeight: Dp = 0.dp,
    transitionBackdrop: Backdrop,
    onDismiss: (() -> Unit)? = null,
    onHorizontalSwipe: ((HorizontalSwipeDirection) -> Unit)? = null,
    backgroundContent: @Composable BoxScope.() -> Unit = {},
    collapsedContent: @Composable BoxScope.(Modifier) -> Unit,
    content: @Composable BoxScope.() -> Unit,
) {
    val layers = checkNotNull(LocalPlayerSheet.current)
    val usesLandscapeMiniPlayer = layers.fixedSizeContent && LocalMiniPlayerAccessoryLayout.current == null
    val active by remember(layers) { derivedStateOf { layers.isTransitioning } }
    val expanded by remember(layers) { derivedStateOf { state.isExpanded && !layers.isTransitioning } }
    val collapsed by remember(state) { derivedStateOf { state.isCollapsed } }
    val dismissed by remember(state) { derivedStateOf { state.isDismissed } }
    // The hidden mini host stays at the collapsed anchor through normal player
    // motion. Preserve live relocation/dismiss offsets without placing it every frame.
    val miniAnchor by remember(state) {
        derivedStateOf(structuralEqualityPolicy()) {
            if (state.progress == 0f && !state.isDragging) state.value else state.collapsedBound
        }
    }
    val transitionGeometryReady by remember(layers) {
        derivedStateOf { layers.hostBounds.isUsable() && layers.sourceContainer.isUsable() }
    }
    val materialDark = LocalMiniPlayerAppearance.current ?: LocalGlassColors.current.isDark
    val portraitTransition by remember(layers) {
        derivedStateOf { layers.portraitTransition }
    }
    val transitionGlassRenderer = rememberPlayerTransitionGlassRenderer(
        backdrop = transitionBackdrop,
        active = active && transitionGeometryReady && !portraitTransition,
        isDark = materialDark,
    )
    val expandedCornerRadius = rememberPlayerScreenCornerRadius(layers.hostBounds)
    SideEffect { layers.updateFrozenBounds() }
    BackHandler(enabled = active || (!collapsed && !dismissed), onBack = layers::collapse)

    val hostDensity = LocalDensity.current.density
    val brightnessLimit = if (usesLegacyPlayerBlendClamp()) {
        Modifier.drawWithContent {
            drawContent()
            // Once the glass hands off to the opaque player, clamp the completed Plus result in place.
            if (!expanded) return@drawWithContent
            val origin = layers.hostBounds.topLeft
            val canvas = drawContext.canvas
            canvas.save()
            try {
                val visibleArtwork = layers.visibleArtworkBounds
                if (visibleArtwork.isUsable()) {
                    canvas.clipRect(visibleArtwork.translate(-origin), ClipOp.Difference)
                }
                for (bounds in layers.hdrArtworkBounds.values) {
                    canvas.clipRect(bounds.translate(-origin), ClipOp.Difference)
                }
                drawRect(Color.White, blendMode = BlendMode.Darken)
            } finally {
                canvas.restore()
            }
        }
    } else Modifier
    Box(modifier.fillMaxSize()
        .onGloballyPositioned { layers.updateHost(it.boundsInRoot(), hostDensity) }
        .then(brightnessLimit)
    ) {
        if (!dismissed || onDismiss == null) {
            Box(
                Modifier.align(Alignment.TopCenter)
                    .height(if (collapsedDragHeight > 0.dp) collapsedDragHeight else state.collapsedBound)
                    .offset {
                        IntOffset(0, (state.expandedBound - miniAnchor + collapsedDragOffset()).roundToPx())
                    }
                    .clipPlayerRecordingHost(layers, expandedCornerRadius, mini = true)
                    .then(if (active || expanded) Modifier.clearAndSetSemantics { } else Modifier)
                    .recordPlayerContent(layers, layers.miniHost) { portraitTransition || !active && !expanded },
            ) {
                // Bind input to the glass itself so its empty margins stay transparent
                // to navigation hits without clipping press deformation or shadows.
                collapsedContent(Modifier.sheetGestures(state, layers, onHorizontalSwipe))
            }
        }
        // Keep the live glass through the portrait handoff, including the release spring.
        if (!portraitTransition && (active || collapsed) && transitionGeometryReady) {
            PlayerTransitionGlass(
                layers = layers,
                renderer = transitionGlassRenderer,
                expandedCornerRadius = expandedCornerRadius,
                active = active,
            )
        }
        // Place both endpoints before takeover so the first drag does not own their
        // initial layout and display-list preparation. Hidden mesh frames stay stopped.
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer {
                    alpha = if (active || expanded) 1f else 0f
                }
                .clipPlayerBackground(layers, expandedCornerRadius)
                .clearAndSetSemantics { },
        ) {
            backgroundContent()
        }
        run {
            val visible = active || expanded
            Box(Modifier.fillMaxSize().graphicsLayer {
                alpha = if (visible) 1f else 0f
                clip = !visible
                if (!visible) {
                    // Alpha alone leaves pointer targets active. An empty outline
                    // excludes the placed endpoint from hit testing while warming it.
                    shape = PlayerHitShape(Rect.Zero, 0f)
                }
            }) {
                BoxWithConstraints(
                    Modifier.fillMaxSize()
                        .clipPlayerRecordingHost(layers, expandedCornerRadius)
                        .sheetGestures(state, layers, onHorizontalSwipe)
                        .then(if (!expanded) Modifier.clearAndSetSemantics { } else Modifier)
                        .recordPlayerContent(layers, layers.fullContent, warmWhileHidden = true) { expanded },
                    content = content,
                )
            }
        }
        if (topDragHeight > 0.dp && (expanded || state.isDragging)) {
            Box(
                Modifier
                    .align(Alignment.TopCenter)
                    .fillMaxWidth()
                    .height(topDragHeight)
                    .sheetGestures(state, layers, onHorizontalSwipe)
                    .clearAndSetSemantics { },
            )
        }
        if (active && transitionGeometryReady) {
            Canvas(
                Modifier.fillMaxSize().then(
                    if (layers.fixedSizeContent || portraitTransition) {
                        Modifier.clipPlayerBackground(layers, expandedCornerRadius, translateContent = false)
                    } else Modifier,
                ),
            ) {
                if (portraitTransition) layers.updateTransitionFrame()
                val p = layers.motionProgress
                val trailingAnchorsRight = usesLandscapeMiniPlayer && layers.trailingAnchorsRight()
                val globalBounds = layers.containerBounds
                val bounds = layers.pageBounds
                clipRect(bounds.left, bounds.top, bounds.right, bounds.bottom) {
                    val portrait = layers.targetPortrait
                    val miniAlpha = if (portrait != null) 0f else playerMiniContentAlpha(p)
                    if (miniAlpha > 0f && layers.miniContent.size.width > 0) {
                        layers.miniContent.alpha = miniAlpha
                        val offset = playerMiniContentOrigin(
                            layers.sourceMiniContent, layers.sourceContainer,
                            globalBounds,
                        ) - layers.hostBounds.topLeft
                        withTransform({
                            translate(offset.x, offset.y)
                            scale(layers.miniScaleX, layers.miniScaleY, Offset.Zero)
                        }) { drawLayer(layers.miniContent) }
                    }
                    if (usesLandscapeMiniPlayer && miniAlpha > 0f && layers.miniTrailingContent.size.width > 0) {
                        layers.miniTrailingContent.alpha = miniAlpha
                        val source = layers.sourceMiniTrailing
                        val origin = playerMiniTrailingOrigin(
                            source, layers.sourceContainer, globalBounds,
                            rightAnchored = trailingAnchorsRight,
                        ) - layers.hostBounds.topLeft
                        withTransform({
                            translate(origin.x, origin.y)
                            scale(layers.miniTrailingScaleX, layers.miniTrailingScaleY, Offset.Zero)
                        }) { drawLayer(layers.miniTrailingContent) }
                    }

                    val fullAlpha = playerContentAlpha(p)
                    if (fullAlpha > 0f && layers.fullContent.size.width > 0) {
                        layers.fullContent.compositingStrategy = CompositingStrategy.ModulateAlpha
                        layers.fullContent.alpha = fullAlpha
                        withTransform({
                            val contentBounds = playerFullContentRect(bounds, layers.hostBounds, layers.fixedSizeContent)
                            translate(contentBounds.left, contentBounds.top)
                            val contentScale = if (layers.fixedSizeContent) 1f
                                else contentBounds.width / size.width.coerceAtLeast(1f)
                            scale(contentScale, contentScale, Offset.Zero)
                        }) { drawLayer(layers.fullContent) }
                    }
                }
            }
        }
        if (active) {
            // Keep the active hit surface full-sized and clip hit testing in the graphics layer,
            // avoiding per-frame re-measurement and path allocation while preserving exact shell bounds.
            Box(Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val bounds = layers.pageBounds
                    val radius = layers.containerCornerRadius(expandedCornerRadius)
                    clip = true
                    shape = object : Shape {
                        override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
                            Outline.Rounded(RoundRect(bounds, CornerRadius(radius)))
                    }
                }
                .sheetGestures(state, layers, null)
                .clearAndSetSemantics { })
        }
    }
}

@Composable
internal fun PlayerSheetArtworkOverlay(layers: PlayerSheetLayers) {
    val artwork = LocalPlayerArtwork.current
    val painter = artwork?.second
    SideEffect { layers.artworkSourceAvailable = painter != null }
    DisposableEffect(layers) {
        onDispose { layers.artworkSourceAvailable = false }
    }
    if (painter == null) return

    // A stable, non-zero image host exists before the first transition frame.
    // The same Coil painter supplies mini/full/overlay rendering without another
    // request, bitmap copy or endpoint draw-time recording.
    BoxWithConstraints(
        Modifier.fillMaxSize()
            .drawWithContent {
                if (!layers.sharesArtwork) {
                    drawContent()
                    return@drawWithContent
                }
                val targetClip = layers.targetArtworkClipBounds
                if (targetClip != null) {
                    val clip = playerArtworkClipRect(targetClip, layers.hostBounds, layers.motionProgress)
                        .translate(layers.motionOffset)
                    clipRect(clip.left, clip.top, clip.right, clip.bottom) {
                        this@drawWithContent.drawContent()
                    }
                } else drawContent()
            }
            .clearAndSetSemantics { },
    ) {
        // Native shadows must use the same logical outline size as the live endpoint.
        val density = LocalDensity.current
        val layoutSize by remember(layers) {
            derivedStateOf(structuralEqualityPolicy()) { layers.targetArtworkLayoutSize }
        }
        val imageWidth = if (layoutSize.width > 0) with(density) { layoutSize.width.toDp() } else minOf(maxWidth, maxHeight)
        val imageHeight = if (layoutSize.height > 0) with(density) { layoutSize.height.toDp() } else imageWidth
        val clipCache = remember { PlayerArtworkClipCache() }
        Box(
            modifier = Modifier.size(imageWidth, imageHeight)
                .graphicsLayer {
                    if (!layers.sharesArtwork) {
                        alpha = 0f
                        shadowElevation = 0f
                        return@graphicsLayer
                    }
                    val progress = layers.motionProgress
                    val portrait = layers.targetPortrait
                    alpha = if (portrait != null) {
                        playerArtworkOpacity(layers.targetArtworkOpacity, playerPortraitReveal(progress))
                    } else if (layers.targetArtworkOpacity <= 0.001f) 0f
                    else playerArtworkOpacity(layers.targetArtworkOpacity, progress)
                    val target = layers.targetArtwork
                    val artworkBounds = layers.movingCard()
                    val bounds = artworkBounds.translate(layers.motionOffset)
                    val imageWidthPx = size.width.coerceAtLeast(1f)
                    val logicalTargetWidth = layers.targetArtworkLayoutSize.width.coerceAtLeast(1)
                    val visualScaleX = bounds.width / imageWidthPx
                    transformOrigin = TransformOrigin(0f, 0f)
                    scaleX = visualScaleX
                    scaleY = bounds.height / size.height.coerceAtLeast(1f)
                    translationX = bounds.left
                    translationY = bounds.top
                    val sourceRadius = layers.miniArtworkCornerRadius.toPx()
                    val targetRadius = if (layers.circularArtwork) target.width / 2f else
                        layers.artworkCornerRadius().toPx() * target.width / logicalTargetWidth
                    val radius = mix(sourceRadius, targetRadius, progress) /
                        visualScaleX.coerceAtLeast(0.001f)
                    if (layers.circularArtwork) {
                        val continuity = if (progress == 1f) G1Continuity else
                            Continuity.Default.lerp(G1Continuity, progress.toDouble())
                        shape = ContinuousRoundedRectangle(radius.toDp(), continuity = continuity)
                        clip = true
                    } else {
                        // Keep the analytic elevation shadow separate from the continuous image clip.
                        shape = RoundedCornerShape(radius.toDp())
                        clip = false
                    }
                    shadowElevation = if (portrait != null && layers.targetArtworkOpacity == 0f) 0f
                    else layers.artworkShadowElevation().toPx() * progress *
                        imageWidthPx / logicalTargetWidth
                }
                .drawWithContent {
                    if (!layers.sharesArtwork) return@drawWithContent
                    if (layers.circularArtwork) {
                        drawRect(layers.artworkBackgroundColor)
                        drawContent()
                        return@drawWithContent
                    }
                    val progress = layers.motionProgress
                    val target = layers.targetArtwork
                    val artworkBounds = layers.movingCard()
                    val imageWidthPx = size.width.coerceAtLeast(1f)
                    val logicalTargetWidth = layers.targetArtworkLayoutSize.width.coerceAtLeast(1)
                    val visualScaleX = artworkBounds.width / imageWidthPx
                    val sourceRadius = layers.miniArtworkCornerRadius.toPx()
                    val targetRadius = layers.artworkCornerRadius().toPx() * target.width / logicalTargetWidth
                    val radius = (mix(sourceRadius, targetRadius, progress) /
                        visualScaleX.coerceAtLeast(0.001f)).coerceAtLeast(0f)
                    val path = clipCache.resolve(size, radius, layoutDirection, this)
                    clipPath(path) {
                        drawRect(layers.artworkBackgroundColor)
                        this@drawWithContent.drawContent()
                    }
                },
        ) {
            Image(
                painter = painter,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            AutoMixIncomingArtwork { layers.motionProgress }
        }
    }
}

private class PlayerArtworkClipCache {
    private val path = Path()
    private var size = Size.Unspecified
    private var radius = Float.NaN
    private var direction: LayoutDirection? = null

    fun resolve(
        targetSize: Size,
        targetRadius: Float,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Path {
        if (size == targetSize && radius == targetRadius && direction == layoutDirection) {
            return path
        }
        val next = ContinuousRoundedRectangle(with(density) { targetRadius.toDp() })
        path.rewind()
        when (val outline = next.createOutline(targetSize, layoutDirection, density)) {
            is Outline.Rectangle -> path.addRect(outline.rect)
            is Outline.Rounded -> path.addRoundRect(outline.roundRect)
            is Outline.Generic -> path.addPath(outline.path)
        }
        size = targetSize
        radius = targetRadius
        direction = layoutDirection
        return path
    }
}

@Composable
private fun rememberPlayerScreenCornerRadius(hostBounds: Rect): Float {
    val context = LocalContext.current
    val view = LocalView.current
    val configuration = LocalConfiguration.current
    return remember(context, view, hostBounds, configuration.screenWidthDp, configuration.screenHeightDp) {
        val activity = context.playerActivity()
        if (activity == null || activity.isInMultiWindowMode || activity.isInPictureInPictureMode) {
            0f
        } else {
            val current = activity.windowManager.currentWindowMetrics.bounds
            val maximum = activity.windowManager.maximumWindowMetrics.bounds
            if (current.width() < maximum.width() || current.height() < maximum.height()) {
                0f
            } else {
                val insets = view.rootWindowInsets
                listOf(
                    RoundedCorner.POSITION_TOP_LEFT, RoundedCorner.POSITION_TOP_RIGHT,
                    RoundedCorner.POSITION_BOTTOM_LEFT, RoundedCorner.POSITION_BOTTOM_RIGHT,
                ).mapNotNull { insets?.getRoundedCorner(it)?.radius }.maxOrNull()?.toFloat() ?: 0f
            }
        }
    }
}

private tailrec fun Context.playerActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.playerActivity()
    else -> null
}
