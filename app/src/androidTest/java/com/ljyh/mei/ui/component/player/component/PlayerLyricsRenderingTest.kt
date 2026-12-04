package com.ljyh.mei.ui.component.player.component

import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.ColorSpace
import android.graphics.HardwareBufferRenderer
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.RuntimeXfermode
import android.graphics.Typeface
import android.graphics.fonts.Font
import android.graphics.text.TextRunShaper
import android.hardware.HardwareBuffer
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.inspector.WindowInspector

import androidx.activity.compose.LocalActivity
import androidx.annotation.RequiresApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LocalTextStyle
import io.github.neoruaa.glasmio.ui.GlasmioSheetState
import androidx.compose.material3.Text
import io.github.neoruaa.glasmio.ui.rememberGlasmioSheetState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.em
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.window.DialogWindowProvider
import androidx.datastore.preferences.core.preferencesOf
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import io.github.neoruaa.glasmio.glass.render.backdrops.emptyBackdrop
import com.ljyh.mei.R
import com.ljyh.mei.constants.AccompanimentLyricTextBoldKey
import com.ljyh.mei.constants.MusicQuality
import com.ljyh.mei.constants.NormalLyricTextBoldKey
import com.ljyh.mei.constants.NormalLyricTextWeightKey
import com.ljyh.mei.constants.TranslationLyricTextWeightKey
import com.ljyh.mei.data.model.MediaMetadata
import com.ljyh.mei.ui.component.player.AutoMixVisuals
import com.ljyh.mei.ui.component.player.component.applemusic.playerAdditiveBlend
import com.ljyh.mei.ui.component.player.component.applemusic.playerContentFade
import com.ljyh.mei.ui.component.player.component.sheet.LyricSelectionSheet
import com.ljyh.mei.ui.component.player.component.sheet.ArtistSelectionSheet
import com.ljyh.mei.ui.component.sheet.rememberMeiloXSheetDismissal
import io.github.neoruaa.glasmio.ui.GlasmioBottomSheet
import io.github.neoruaa.glasmio.ui.GlasmioListRow
import io.github.neoruaa.glasmio.ui.GlasmioSheetValue
import io.github.neoruaa.glasmio.ui.GlasmioSheetGroupedListStyle
import io.github.neoruaa.glasmio.ui.LocalGlasmioSheetGroupedListStyle
import io.github.neoruaa.glasmio.glass.LocalBlurBackdrop
import io.github.neoruaa.glasmio.glass.LocalGlassBackdrop
import io.github.neoruaa.glasmio.glass.GlasmioBackdropHost
import io.github.neoruaa.glasmio.core.GlasmioTheme
import io.github.neoruaa.glasmio.core.LocalGlassColors
import io.github.neoruaa.glasmio.core.defaultGlassColors
import com.ljyh.mei.ui.model.LyricCandidate
import com.ljyh.mei.ui.model.LyricData
import com.ljyh.mei.ui.model.LyricVariant
import com.ljyh.mei.ui.model.LyricSource
import com.ljyh.mei.ui.theme.AppFontFamily
import com.ljyh.mei.utils.LyricWeightMigration
import com.ljyh.mei.utils.lyric.LRCParser
import com.ljyh.mei.utils.lyric.attachPhonetics
import com.ljyh.mei.utils.lyric.karaokeRenderTimeWindow
import com.mocharealm.accompanist.lyrics.core.model.ISyncedLine
import com.mocharealm.accompanist.lyrics.core.model.SyncedLyrics
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeAlignment
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeLine
import com.mocharealm.accompanist.lyrics.core.model.karaoke.KaraokeSyllable
import com.mocharealm.accompanist.lyrics.core.model.synced.SyncedLine
import com.mocharealm.accompanist.lyrics.ui.composable.lyrics.SyncedLineText
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Color as AndroidColor

@OptIn(ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class PlayerLyricsRenderingTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun migratesIndependentLegacyLyricWeights() = runBlocking {
        val primaryOnly = preferencesOf(NormalLyricTextBoldKey to false)
        val updated = LyricWeightMigration.migrate(primaryOnly)
        assertEquals(400, updated[NormalLyricTextWeightKey])
        assertNull(updated[TranslationLyricTextWeightKey])
        assertFalse(LyricWeightMigration.shouldMigrate(updated))

        val mixed = preferencesOf(
            NormalLyricTextBoldKey to false,
            NormalLyricTextWeightKey to 900,
            AccompanimentLyricTextBoldKey to true,
        )
        val result = LyricWeightMigration.migrate(mixed)
        assertEquals(900, result[NormalLyricTextWeightKey])
        assertEquals(700, result[TranslationLyricTextWeightKey])
        assertFalse(LyricWeightMigration.shouldMigrate(result))
    }

    @Test
    fun heavyLyricWeightsRenderDistinctGlyphs() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fonts = createFontFamilyResolver(context)
        val bitmap = Bitmap.createBitmap(540, 100, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bitmap)
        val pixels = IntArray(bitmap.width * bitmap.height)
        fun coverage(weight: FontWeight): Long {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                typeface = fonts.resolve(AppFontFamily, weight).value as Typeface
                textSize = 72f
                color = AndroidColor.WHITE
            }
            bitmap.eraseColor(AndroidColor.TRANSPARENT)
            canvas.drawText("MeiloX", 0f, 80f, paint)
            bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            return pixels.sumOf { (it ushr 24).toLong() }
        }
        try {
            val bold = coverage(FontWeight.Bold)
            val extraBold = coverage(FontWeight.ExtraBold)
            val black = coverage(FontWeight.Black)
            assertTrue("Expected increasing glyph coverage, got $bold, $extraBold, $black",
                bold < extraBold && extraBold < black)
        } finally {
            bitmap.recycle()
        }
    }

    @Test
    fun primaryCenterMatchesWrappedTextWithoutIncludingTranslation() {
        val line = SyncedLine("Primary lyric wrapping across several lines", "Translation\nSecond translation line", 1_000, 5_000)
        var measuredCenter = 0f
        var measuredTop = 0f
        compose.setContent {
            MaterialTheme {
                val density = LocalDensity.current
                val measurer = rememberTextMeasurer()
                val style = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold)
                measuredCenter = mainLyricAnchorOffset(line, false, style, false,
                    with(density) { 180.dp.roundToPx() }, measurer, density)
                measuredTop = mainLyricAnchorOffset(line, false, style, false,
                    with(density) { 180.dp.roundToPx() }, measurer, density, anchorFraction = 0f)
                Box(Modifier.width(180.dp).testTag("CenteredLyricRow")) {
                    SyncedLineText(
                        line = line, isLineRtl = false, textStyle = style.copy(lineHeight = 1.2.em),
                        textColor = Color.White,
                        translationTextStyle = LocalTextStyle.current,
                    )
                }
            }
        }
        val row = compose.onNodeWithTag("CenteredLyricRow").fetchSemanticsNode().boundsInRoot
        val primary = compose.onNodeWithText(line.content).fetchSemanticsNode().boundsInRoot
        assertEquals(primary.center.y - row.top, measuredCenter, 1f)
        assertEquals(primary.top - row.top, measuredTop, 1f)
        assertTrue(primary.height < row.height)
    }
    private val clickedLine = AtomicReference<ISyncedLine>()

    @Test
    fun qualityMenuPausesLyricsAutoHideThroughCollapseAndRestartsTheIdleTimer() {
        val quality = mutableStateOf(MusicQuality.EXHIGH)
        val mediaId = mutableStateOf("fixture:first")
        var qualityRequests = 0
        val menuVisible = mutableStateOf(false)
        val controlsVisible = mutableStateOf(true)
        val showBadge = mutableStateOf(true)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalGlassBackdrop provides emptyBackdrop(),
                    LocalBlurBackdrop provides emptyBackdrop(),
                ) {
                    PlayerLyricsControlsAutoHide(
                        controlsVisible = controlsVisible.value,
                        expanded = true,
                        active = true,
                        isPlaying = true,
                        blocked = menuVisible.value,
                        onHide = { controlsVisible.value = false },
                    )
                    if (showBadge.value) PlayerQualityDropdown(
                        quality = quality.value,
                        mediaId = mediaId.value,
                        availableQualities = listOf(MusicQuality.EXHIGH, MusicQuality.LOSSLESS),
                        isLoading = false,
                        localPlaybackInfo = null,
                        isPlayingLocalSource = false,
                        onMenuOpened = { qualityRequests++ },
                        onQualitySelected = { quality.value = it },
                        onLocalSourceSelected = {},
                        style = MaterialTheme.typography.labelSmall,
                        color = Color.White,
                        onMenuVisibilityChanged = { menuVisible.value = it },
                    )
                }
            }
        }

        compose.onNodeWithText(context.getString(MusicQuality.EXHIGH.labelRes)).performClick()
        compose.mainClock.advanceTimeBy(10_000)
        compose.runOnIdle {
            assertTrue(menuVisible.value)
            assertTrue("The quality menu must keep playback controls visible", controlsVisible.value)
            assertEquals("Opening the menu requests qualities once", 1, qualityRequests)
            mediaId.value = "fixture:second"
        }
        compose.runOnIdle {
            assertEquals("An open menu must refresh when its source track changes", 2, qualityRequests)
            assertTrue(menuVisible.value)
        }
        try {
            compose.mainClock.autoAdvance = false
            compose.onNodeWithText(context.getString(MusicQuality.LOSSLESS.labelRes)).performClick()
            compose.runOnIdle {
                assertEquals(MusicQuality.LOSSLESS, quality.value)
                assertTrue("The collapsing popup still owns its anchor", menuVisible.value)
            }
            compose.mainClock.advanceTimeBy(1_000)
            compose.runOnIdle {
                assertFalse(menuVisible.value)
                assertTrue(controlsVisible.value)
            }
            compose.mainClock.advanceTimeBy(3_500)
            compose.runOnIdle { assertTrue("Dismissal starts a fresh idle interval", controlsVisible.value) }
            compose.mainClock.advanceTimeBy(2_000)
            compose.runOnIdle { assertFalse(controlsVisible.value) }
        } finally {
            compose.mainClock.autoAdvance = true
        }

        compose.onNodeWithText(context.getString(MusicQuality.LOSSLESS.labelRes)).performClick()
        compose.runOnIdle { assertTrue(menuVisible.value) }
        compose.runOnIdle { showBadge.value = false }
        compose.runOnIdle { assertFalse(menuVisible.value) }
    }

    @Test
    fun floatingLyricsShowOnlyTheCurrentAndOptionalUpcomingRows() {
        val currentPosition = mutableStateOf(2_000)
        val showUpcomingLine = mutableStateOf(true)
        val showTranslation = mutableStateOf(true)
        val karaokeLine = KaraokeLine.MainKaraokeLine(
            syllables = listOf(KaraokeSyllable("Current words", 1_000, 4_000)),
            translation = "Current translation",
            alignment = KaraokeAlignment.Start,
            start = 1_000,
            end = 4_000,
        )
        val lyrics = SyncedLyrics(lines = listOf(
            karaokeLine,
            SyncedLine("Upcoming lyric", null, 4_000, 7_000),
            SyncedLine("Later lyric", null, 7_000, 10_000),
        ))
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(288.dp).height(162.dp).background(Color.Black)) {
                    PlayerLyricsView(
                        listState = rememberLazyListState(),
                        lyrics = lyrics,
                        currentPosition = { currentPosition.value },
                        onLineClicked = {},
                        onLinePressed = {},
                        isManualScrolling = false,
                        isInteractive = false,
                        normalLineTextStyle = TextStyle(fontSize = 18.sp),
                        translationLineTextStyle = TextStyle(fontSize = 12.sp),
                        offset = 8.dp,
                        keepAliveZone = 0.dp,
                        topFadeHeight = 0.dp,
                        bottomFadeHeight = 0.dp,
                        useBlurEffect = false,
                        showTranslation = showTranslation.value,
                        showUpcomingLine = showUpcomingLine.value,
                    )
                }
            }
        }

        compose.onNodeWithText("Current translation").assertIsDisplayed()
        compose.onNodeWithText("Upcoming lyric").assertIsDisplayed()
        compose.onNodeWithText("Later lyric").assertDoesNotExist()

        compose.runOnIdle { showUpcomingLine.value = false }
        compose.onNodeWithText("Current translation").assertIsDisplayed()
        compose.onNodeWithText("Upcoming lyric").assertDoesNotExist()

        compose.runOnIdle { showTranslation.value = false }
        compose.onNodeWithText("Current translation").assertDoesNotExist()

        compose.runOnIdle { currentPosition.value = 5_000 }
        compose.onNodeWithText("Upcoming lyric").assertIsDisplayed()
        compose.onNodeWithText("Later lyric").assertDoesNotExist()
    }

    @Test
    fun wrappedKaraokeLyricsRenderAndSeekToTheirStart() {
        val line = KaraokeLine.MainKaraokeLine(
            syllables = listOf(
                KaraokeSyllable("Always ", 1_000, 2_000),
                KaraokeSyllable("follow ", 2_000, 3_000),
                KaraokeSyllable("your ", 3_000, 4_000),
                KaraokeSyllable("song  ", 4_000, 5_000),
            ),
            translation = "Keep singing",
            alignment = KaraokeAlignment.Start,
            start = 1_000,
            end = 5_000,
        )

        showLyrics(line)

        // Karaoke words are drawn on a Canvas. The merged translation node also
        // covers the wrapped canvas and exposes the real line's click action.
        // Trailing word spaces exercise the UI library's KaraokeSyllable.copy call.
        compose.onNodeWithText("Keep singing")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(100.dp)
            .performClick()
        compose.runOnIdle {
            assertSame(line, clickedLine.get())
            assertEquals(1_000, clickedLine.get().start)
        }
    }

    @Test
    fun syncedLyricsRenderAndSeekToTheirStart() {
        val line = SyncedLine(
            content = "３つのリズム合わさって",
            translation = "Keep singing",
            start = 2_000,
            end = 5_000,
        )

        showLyrics(line)

        compose.onNodeWithText("3つのリズム合わさって").assertIsDisplayed().performClick()
        compose.onNodeWithText("Keep singing").assertIsDisplayed()
        compose.runOnIdle {
            assertSame(line, clickedLine.get())
            assertEquals(2_000, clickedLine.get().start)
        }
    }

    @Test
    fun manualBrowsingBrightensInactiveLyricsAndSettlesBackAfterFollowing() {
        val browsing = mutableStateOf(false)
        val lyrics = SyncedLyrics(lines = listOf(
            SyncedLine("Current lyric", null, 1_000, 5_000),
            SyncedLine("Upcoming lyric", null, 5_000, 9_000),
        ))
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(300.dp).height(300.dp).background(Color.Blue)) {
                    PlayerLyricsView(
                        listState = rememberLazyListState(),
                        lyrics = lyrics,
                        currentPosition = { 2_000 },
                        onLineClicked = {},
                        onLinePressed = {},
                        isManualScrolling = false,
                        isBrowsing = { browsing.value },
                        blendMode = BlendMode.SrcOver,
                        textColor = Color.Red,
                        useBlurEffect = false,
                        normalLineTextStyle = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold),
                        topFadeHeight = 0.dp,
                        bottomFadeHeight = 0.dp,
                        keepAliveZone = 0.dp,
                    )
                }
            }
        }
        fun brightest(text: String): Color {
            val pixels = compose.onNodeWithText(text).captureToImage().toPixelMap()
            var peak = Color.Transparent
            var hasBlueBackdrop = false
            for (y in 0 until pixels.height) {
                for (x in 0 until pixels.width) {
                    val pixel = pixels[x, y]
                    if (pixel.red > peak.red) peak = pixel
                    if (pixel.blue > 0.98f) hasBlueBackdrop = true
                }
            }
            assertTrue("The capture must include the contrasting backdrop", hasBlueBackdrop)
            return peak
        }
        val current = brightest("Current lyric")
        val following = brightest("Upcoming lyric")
        assertTrue("Dimmed lyrics must still cover the backdrop inside the glyph", following.blue < 0.05f)
        compose.runOnIdle { browsing.value = true }
        val browsingGlyph = brightest("Upcoming lyric")
        assertTrue(browsingGlyph.red > following.red + 0.2f)
        assertTrue("Brightening must preserve glyph coverage", browsingGlyph.blue < 0.05f)
        assertEquals(current.red, brightest("Current lyric").red, 0.025f)
        compose.runOnIdle { browsing.value = false }
        val restored = brightest("Upcoming lyric")
        assertEquals(following.red, restored.red, 0.025f)
        assertEquals(following.blue, restored.blue, 0.025f)
    }

    @Test
    fun playbackScrollStaggersTheVerticalTravelOfFollowingRows() {
        val lyrics = SyncedLyrics(lines = List(9) { index ->
            SyncedLine("Lyric row $index", null, index * 1_000, (index + 1) * 1_000)
        })
        val position = mutableStateOf(500)
        val rowStagger = mutableStateOf<LyricRowStagger?>(null)
        lateinit var listState: LazyListState
        lateinit var scrollToRow: (Int) -> Unit
        compose.setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                listState = rememberLazyListState()
                scrollToRow = { index ->
                    rowStagger.value = lyricRowStagger(listState.layoutInfo, 0, index, 0, lyrics.lines.size)
                    scope.launch { listState.scrollToItem(index) }
                }
                Box(Modifier.width(300.dp).height(360.dp)) {
                    PlayerLyricsView(
                        listState = listState,
                        lyrics = lyrics,
                        currentPosition = { position.value },
                        onLineClicked = {},
                        onLinePressed = {},
                        isManualScrolling = false,
                        normalLineTextStyle = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold),
                        useBlurEffect = false,
                        offset = 0.dp,
                        keepAliveZone = 0.dp,
                        rowStagger = { rowStagger.value },
                        topFadeHeight = 0.dp,
                        bottomFadeHeight = 0.dp,
                    )
                }
            }
        }
        fun rowBottom(index: Int): Float =
            compose.onNodeWithText("Lyric row $index", useUnmergedTree = true)
                .getUnclippedBoundsInRoot().bottom.value

        val near = 1
        val far = 4
        val nearStart = rowBottom(near)
        val farStart = rowBottom(far)
        val rowSpacing = rowBottom(3) - rowBottom(2)
        assertTrue(rowSpacing > 20f)
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle {
                position.value = 1_500
                scrollToRow(1)
            }
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle { assertEquals(1, listState.firstVisibleItemIndex) }
            assertEquals("The nearer row keeps its opening position", nearStart, rowBottom(near), 1.5f)
            assertEquals("The farther row keeps its opening position", farStart, rowBottom(far), 1.5f)

            compose.mainClock.advanceTimeBy(96)
            val nearTravel = nearStart - rowBottom(near)
            val farTravel = farStart - rowBottom(far)
            assertTrue("The nearer row should be moving up: $nearTravel dp", nearTravel > 2f)
            assertTrue(
                "The farther row should trail: near=$nearTravel dp, far=$farTravel dp",
                farTravel >= -1f && nearTravel - farTravel > 1f,
            )

            compose.mainClock.advanceTimeBy(2_000)
            assertEquals(rowSpacing, nearStart - rowBottom(near), 1f)
            assertEquals(rowSpacing, farStart - rowBottom(far), 1f)

            val nearReverseStart = rowBottom(near)
            val farReverseStart = rowBottom(far)
            compose.runOnIdle {
                position.value = 500
                scrollToRow(0)
            }
            compose.mainClock.advanceTimeBy(160)
            val nearReverseTravel = rowBottom(near) - nearReverseStart
            val farReverseTravel = rowBottom(far) - farReverseStart
            assertTrue(
                "A backward seek moves lower rows first: upper=$nearReverseTravel dp, lower=$farReverseTravel dp",
                farReverseTravel - nearReverseTravel > 1f,
            )
            compose.mainClock.advanceTimeBy(2_000)
            assertEquals(nearStart, rowBottom(near), 1f)
            assertEquals(farStart, rowBottom(far), 1f)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun rapidKaraokeLinesKeepMovingThroughStaggerHandoffs() {
        val lyrics = SyncedLyrics(lines = List(10) { index ->
            val start = index * 100
            KaraokeLine.MainKaraokeLine(
                syllables = listOf(KaraokeSyllable("Sing", start, start + 100)),
                translation = "Karaoke row $index",
                alignment = KaraokeAlignment.Start,
                start = start,
                end = start + 100,
            )
        })
        val position = mutableStateOf(1)
        val rowStagger = mutableStateOf<LyricRowStagger?>(null)
        lateinit var followRow: (Int) -> Unit
        compose.setContent {
            MaterialTheme {
                val scope = rememberCoroutineScope()
                val listState = rememberLazyListState()
                val keepAliveZone = 48.dp
                val keepAlivePx = with(LocalDensity.current) { keepAliveZone.roundToPx() }
                followRow = { index ->
                    val line = lyrics.lines[index]
                    val gap = line.start.toLong() - lyrics.lines[index - 1].end
                    rowStagger.value = lyricRowStagger(
                        listState.layoutInfo, keepAlivePx, index, 0, lyrics.lines.size, timedWordGapMillis = gap,
                    )
                    position.value = line.start + 1
                    scope.launch { listState.scrollToItem(index) }
                }
                Box(Modifier.width(300.dp).height(420.dp)) {
                    PlayerLyricsView(
                        listState = listState,
                        lyrics = lyrics,
                        currentPosition = { position.value },
                        onLineClicked = {},
                        onLinePressed = {},
                        isManualScrolling = false,
                        normalLineTextStyle = TextStyle(fontSize = 18.sp),
                        translationLineTextStyle = TextStyle(fontSize = 12.sp),
                        useBlurEffect = false,
                        offset = 0.dp,
                        keepAliveZone = keepAliveZone,
                        rowStagger = { rowStagger.value },
                        topFadeHeight = 0.dp,
                        bottomFadeHeight = 0.dp,
                        precomputeLineLayouts = false,
                    )
                }
            }
        }
        fun rowBottom(index: Int): Float =
            compose.onNodeWithText("Karaoke row $index", useUnmergedTree = true)
                .getUnclippedBoundsInRoot().bottom.value

        val downstream = 6
        val original = rowBottom(downstream)
        val oneRow = original - rowBottom(downstream - 1)
        assertTrue(oneRow > 20f)
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { followRow(1) }
            compose.mainClock.advanceTimeBy(336)
            val beforeHandoff = rowBottom(downstream)
            assertTrue("The downstream spring should be in motion", original - beforeHandoff in 2f..(oneRow - 2f))
            compose.runOnIdle { followRow(2) }
            compose.mainClock.advanceTimeByFrame()
            assertTrue(
                "A new target should not cause the downstream row to jump",
                kotlin.math.abs(beforeHandoff - rowBottom(downstream)) < oneRow / 3,
            )
            compose.mainClock.advanceTimeBy(64)
            assertTrue("The active spring should keep moving through the new delay", beforeHandoff - rowBottom(downstream) > 2f)
            compose.runOnIdle { followRow(3) }

            compose.mainClock.advanceTimeBy(2_000)
            assertEquals(3 * oneRow, original - rowBottom(downstream), 1.5f)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun waitingAndBackingVocalsKeepAdjacentLyricRowsSeparate() {
        val backing = KaraokeLine.AccompanimentKaraokeLine(
            syllables = listOf(KaraokeSyllable(
                "Hold this softly while the other voices answer the melody",
                11_800,
                12_600,
            )),
            translation = "Backing vocal",
            alignment = KaraokeAlignment.Start,
            start = 11_800,
            end = 12_600,
        )
        val ranges = listOf(
            0 to 1_000, 1_000 to 2_000, 10_000 to 11_000,
            11_000 to 13_500, 13_500 to 15_000, 15_000 to 16_000,
        )
        val lyrics = SyncedLyrics(lines = ranges.mapIndexed { index, (start, end) ->
            KaraokeLine.MainKaraokeLine(
                syllables = listOf(KaraokeSyllable("Sing", start, end)),
                translation = "Lead $index",
                alignment = KaraokeAlignment.Start,
                start = start,
                end = end,
                accompanimentLines = if (index == 3) listOf(backing) else null,
            )
        })
        val position = mutableStateOf(1_500)
        val stagger = mutableStateOf<LyricRowStagger?>(null)
        lateinit var follow: (Int) -> Unit
        compose.setContent {
            MaterialTheme {
                val listState = rememberLazyListState(initialFirstVisibleItemIndex = 1)
                val scope = rememberCoroutineScope()
                follow = { index ->
                    stagger.value = lyricRowStagger(listState.layoutInfo, 0, index, 0, lyrics.lines.size)
                    scope.launch { listState.scrollToItem(index) }
                }
                Box(Modifier.width(276.dp).height(460.dp)) {
                    PlayerLyricsView(
                        listState = listState,
                        lyrics = lyrics,
                        currentPosition = { position.value },
                        onLineClicked = {},
                        onLinePressed = {},
                        isManualScrolling = false,
                        normalLineTextStyle = TextStyle(fontSize = 24.sp),
                        accompanimentLineTextStyle = TextStyle(fontSize = 24.sp),
                        translationLineTextStyle = TextStyle(fontSize = 14.sp),
                        offset = 48.dp,
                        keepAliveZone = 64.dp,
                        rowStagger = { stagger.value },
                        useBlurEffect = false,
                        precomputeLineLayouts = false,
                    )
                }
            }
        }

        fun row(index: Int) = compose.onNode(hasClickAction() and hasText("Lead $index"))
        val backingText = compose.onAllNodes(hasText("Backing vocal"), useUnmergedTree = true)

        fun checkFrames(startMs: Int, firstRow: Int, followingRow: Int? = null) {
            repeat(20) { frame ->
                val time = startMs + frame * 16
                compose.runOnIdle {
                    position.value = time
                    if (frame == 0 && followingRow != null) follow(followingRow)
                }
                compose.mainClock.advanceTimeByFrame()
                // The focus animation scales each row around its bottom edge.
                val rows = (firstRow..firstRow + 2).map { row(it).getBoundsInRoot() }
                assertTrue("At $time ms, all tracked rows must be visible", rows.all { it.bottom > it.top })
                rows.zipWithNext().forEachIndexed { index, (upper, lower) ->
                    assertTrue(
                        "At $time ms, row ${firstRow + index} bottom ${upper.bottom} overlaps " +
                            "the following row top ${lower.top}",
                        upper.bottom.value <= lower.top.value + 0.5f,
                    )
                }
                if (firstRow == 3) {
                    val backingBounds = backingText.fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                    val followingBounds = row(4).fetchSemanticsNode().boundsInRoot
                    if (backingBounds != null && !backingBounds.isEmpty && !followingBounds.isEmpty) {
                        assertTrue(
                            "At $time ms, the visible backing vocal overlaps the following lead",
                            backingBounds.bottom <= followingBounds.top + 1f,
                        )
                    }
                }
            }
        }

        compose.onNodeWithText("Lead 3").assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        try {
            checkFrames(startMs = 2_000, firstRow = 2, followingRow = 2)
            checkFrames(startMs = 9_780, firstRow = 2)
            checkFrames(startMs = 11_200, firstRow = 3, followingRow = 3)
            compose.mainClock.advanceTimeBy(640)
            compose.onNodeWithText("Backing vocal", useUnmergedTree = true).assertIsDisplayed()
            checkFrames(startMs = 13_500, firstRow = 3)
            compose.mainClock.advanceTimeBy(640)
            compose.onNodeWithText("Backing vocal", useUnmergedTree = true).assertDoesNotExist()
            checkFrames(startMs = 11_200, firstRow = 3, followingRow = 2)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun backingVocalFadeKeepsBothTextBandsIntact() {
        val after = KaraokeLine.AccompanimentKaraokeLine(
            syllables = listOf(KaraokeSyllable("MMMM", 1_500, 2_500)),
            translation = "MMMM",
            alignment = KaraokeAlignment.End,
            start = 1_500,
            end = 2_500,
        )
        val before = after.copy(
            syllables = listOf(KaraokeSyllable("MMMM", 500, 950)),
            alignment = KaraokeAlignment.Start,
            start = 500,
            end = 950,
        )
        val lead = KaraokeLine.MainKaraokeLine(
            syllables = listOf(KaraokeSyllable("I", 1_000, 2_000)),
            translation = null,
            alignment = KaraokeAlignment.Start,
            start = 1_000,
            end = 2_000,
            accompanimentLines = listOf(before, after),
        )
        val selected = mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                Box(
                    Modifier.width(260.dp).height(240.dp).background(Color.Black)
                        .testTag("backing-vocal-fade"),
                ) {
                    PlayerKaraokeLineText(
                        line = lead,
                        currentTimeProvider = { 4_000 },
                        normalLineTextStyle = TextStyle(fontSize = 24.sp),
                        accompanimentLineTextStyle = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold),
                        translationTextStyle = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold),
                        liftEnabled = false,
                        isSelected = selected.value,
                    )
                }
            }
        }

        data class Ink(val peak: Float, val height: Int, val bands: Int)
        fun backingInk(): List<Ink> {
            val pixels = compose.onNodeWithTag("backing-vocal-fade").captureToImage().toPixelMap()
            val width = pixels.width
            // Distinct slices capture the left and right backing text, clear of the short lead.
            val backingColumns = listOf(width / 5 until width / 3, width * 4 / 5 until width * 9 / 10)
            return backingColumns.map { columns ->
                val rowPeaks = FloatArray(pixels.height) { y -> columns.maxOf { x -> pixels[x, y].red } }
                val peak = rowPeaks.max()
                val rows = rowPeaks.indices.filter { rowPeaks[it] > maxOf(2f / 255f, peak * 0.12f) }
                if (rows.isEmpty()) Ink(peak, 0, 0)
                else Ink(peak, rows.last() - rows.first() + 1, 1 + rows.zipWithNext().count { (a, b) -> b > a + 1 })
            }
        }

        val placements = listOf("before", "after")
        val full = backingInk()
        full.forEachIndexed { index, ink ->
            assertTrue("The ${placements[index]} reference needs lyrics and translation", ink.bands >= 2)
        }

        fun checkFade(show: Boolean) {
            compose.runOnIdle { selected.value = show }
            val partialFrames = IntArray(full.size)
            for (frame in 0 until 68) {
                compose.mainClock.advanceTimeByFrame()
                val opacities = backingInk().mapIndexed { index, ink ->
                    val reference = full[index]
                    val opacity = ink.peak / reference.peak
                    if (opacity in 0.24f..0.85f) {
                        partialFrames[index]++
                        assertTrue(
                            "Backing ${placements[index]} enter=$show frame=$frame is sliced: $ink, full=$reference",
                            ink.bands >= 2 && ink.height >= reference.height * 0.86f,
                        )
                    }
                    opacity
                }
                val finished = opacities.all { if (show) it >= 0.97f else it <= 0.04f }
                if (partialFrames.all { it > 0 } && finished) break
            }
            partialFrames.forEachIndexed { index, count ->
                assertTrue("Backing ${placements[index]} enter=$show must render at an intermediate opacity", count > 0)
            }
        }

        compose.mainClock.autoAdvance = false
        try {
            checkFade(show = false)
            compose.mainClock.advanceTimeBy(800)
            assertEquals("The backing text must disappear after exit", listOf(0, 0), backingInk().map { it.height })
            checkFade(show = true)
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun waitingDotsStayCenteredBetweenLyricRows() {
        val lyrics = SyncedLyrics(lines = listOf(
            SyncedLine("MMMM", null, 1_000, 2_000),
            SyncedLine("MMMM", null, 9_000, 10_000),
        ))
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(260.dp).height(230.dp).background(Color.Black).testTag("waiting-lyrics")) {
                    PlayerLyricsView(
                        listState = rememberLazyListState(),
                        lyrics = lyrics,
                        currentPosition = { 6_500 },
                        onLineClicked = {},
                        onLinePressed = {},
                        isManualScrolling = false,
                        normalLineTextStyle = TextStyle(fontSize = 26.sp, fontWeight = FontWeight.Bold),
                        textColor = Color.Red,
                        blendMode = BlendMode.SrcOver,
                        offset = 0.dp,
                        keepAliveZone = 0.dp,
                        topFadeHeight = 0.dp,
                        bottomFadeHeight = 0.dp,
                        useBlurEffect = false,
                    )
                }
            }
        }
        val pixels = compose.onNodeWithTag("waiting-lyrics").captureToImage().toPixelMap()
        val dotRows = (0 until pixels.height).filter { y ->
            (0 until pixels.width).any { x -> pixels[x, y].green > 0.2f }
        }
        assertTrue("The waiting dots should be visible", dotRows.isNotEmpty())
        fun hasLyricInk(y: Int) = (0 until pixels.width).any { x ->
            val pixel = pixels[x, y]
            pixel.red > 0.2f && pixel.green < 0.1f
        }
        val upperEdge = (0 until dotRows.first()).last(::hasLyricInk)
        val lowerEdge = (dotRows.last() + 1 until pixels.height).first(::hasLyricInk)
        val midpoint = (upperEdge + lowerEdge) / 2f
        val dotCenter = (dotRows.first() + dotRows.last()) / 2f
        val tolerancePx = 3.5f * pixels.width / 260f
        assertEquals("The dot center should bisect the visible gap", midpoint, dotCenter, tolerancePx)
    }

    @Test
    fun lineSyncedRomanizationKeepsLongLyricsWrappedAndSeekable() {
        val primary = "3つのリズム合わさって、その花の色"
        val sourcePrimary = "３" + primary.drop(1)
        val translation = "The colors spill from my hands"
        val phonetic = "te no hi ra ko bo re o chi te i ku so no ha na no i ro"
        val lyrics = attachPhonetics(
            LRCParser.parse("[00:05.97]$sourcePrimary\n[00:12.00]Next line", "[00:05.97]$translation"),
            "[00:05.97]$phonetic",
        )
        val line = lyrics.lines.first()
        val data = LyricData(
            source = LyricSource.NetEaseCloudMusic,
            isVerbatim = false,
            lyricLine = lyrics.copy(lines = listOf(line)),
        )
        val width = mutableStateOf(320.dp)
        val fontScale = mutableStateOf(1f)
        val showPhonetic = mutableStateOf(true)
        val pressedLine = AtomicReference<ISyncedLine>()
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.value)) {
                MaterialTheme {
                    Box(Modifier.width(width.value).height(700.dp).testTag("line-lyrics-bounds")) {
                        PlayerLyricsView(
                            listState = rememberLazyListState(),
                            lyrics = data.lyricLine,
                            isVerbatim = data.isVerbatim,
                            currentPosition = { 8_000 },
                            onLineClicked = clickedLine::set,
                            onLinePressed = pressedLine::set,
                            isManualScrolling = false,
                            normalLineTextStyle = TextStyle(fontSize = 34.sp, fontWeight = FontWeight.Bold),
                            translationLineTextStyle = TextStyle(fontSize = 18.sp),
                            phoneticTextStyle = TextStyle(fontSize = 13.sp),
                            showPhonetic = showPhonetic.value,
                            useBlurEffect = false,
                            offset = 32.dp,
                            keepAliveZone = 0.dp,
                        )
                    }
                }
            }
        }

        for ((widthDp, scale) in listOf(320 to 1f, 220 to 1f, 220 to 1.5f, 320 to 1f)) {
            compose.runOnIdle { width.value = widthDp.dp; fontScale.value = scale }
            val layouts = mutableListOf<TextLayoutResult>()
            val primaryNode = compose.onNodeWithText(primary, useUnmergedTree = true)
            primaryNode.assertIsDisplayed()
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertTrue("The full primary lyric must wrap at width=$widthDp scale=$scale", layout.lineCount > 1)
            assertFalse("The primary lyric must not overflow", layout.hasVisualOverflow)
            assertEquals(primary.length, layout.getLineEnd(layout.lineCount - 1))
            val bounds = primaryNode.getUnclippedBoundsInRoot()
            val container = compose.onNodeWithTag("line-lyrics-bounds").getUnclippedBoundsInRoot()
            assertTrue(bounds.left >= container.left && bounds.right <= container.right)
            compose.onNodeWithText(translation).assertIsDisplayed()
            compose.onNodeWithText(phonetic).assertIsDisplayed()
        }

        compose.onNodeWithText(primary).performClick()
            .performSemanticsAction(SemanticsActions.OnLongClick) { it() }
        compose.runOnIdle {
            assertSame(line, clickedLine.get())
            assertSame(line, pressedLine.get())
            assertEquals(5_970, clickedLine.get().start)
            showPhonetic.value = false
        }
        compose.onNodeWithText(primary).assertIsDisplayed()
        compose.onNodeWithText(phonetic).assertDoesNotExist()
        compose.runOnIdle { showPhonetic.value = true }
        compose.onNodeWithText(phonetic).assertIsDisplayed()
    }

    @Test
    fun lyricFormatChangesPreserveOutgoingWrappingAndAccompaniment() {
        val primary = "手のひら零れ落ちていくその花の色"
        val lineSynced = attachPhonetics(
            LRCParser.parse("[00:01.00]$primary"),
            "[00:01.00]te no hi ra ko bo re o chi te i ku",
        )
        val accompaniment = KaraokeLine.AccompanimentKaraokeLine(
            syllables = listOf(KaraokeSyllable("Harmony", 1_000, 5_000)),
            translation = "Accompaniment translation",
            alignment = KaraokeAlignment.Start,
            start = 1_000,
            end = 5_000,
        )
        val verbatim = SyncedLyrics(lines = listOf(KaraokeLine.MainKaraokeLine(
            syllables = listOf(
                KaraokeSyllable("Word ", 1_000, 2_000),
                KaraokeSyllable("timing", 2_000, 5_000),
            ),
            translation = "Word-timed translation",
            alignment = KaraokeAlignment.Start,
            start = 1_000,
            end = 5_000,
            accompanimentLines = listOf(accompaniment),
        )))
        val data = mutableStateOf(lineSynced to false)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(220.dp).height(700.dp)) {
                    PlayerLyricsView(
                        listState = rememberLazyListState(),
                        lyrics = data.value.first,
                        isVerbatim = data.value.second,
                        currentPosition = { 3_000 },
                        onLineClicked = {},
                        onLinePressed = {},
                        isManualScrolling = false,
                        useBlurEffect = false,
                        offset = 32.dp,
                        keepAliveZone = 0.dp,
                    )
                }
            }
        }
        compose.onNodeWithText(primary).assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        try {
            compose.runOnIdle { data.value = verbatim to true }
            compose.mainClock.advanceTimeBy(64)
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(primary, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            assertTrue("Outgoing line-synced lyrics must keep wrapping", layouts.single().lineCount > 1)
            assertFalse(layouts.single().hasVisualOverflow)
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithText(primary).assertDoesNotExist()
            compose.onNodeWithText("Accompaniment translation").assertIsDisplayed()

            compose.runOnIdle { data.value = lineSynced to false }
            compose.mainClock.advanceTimeBy(64)
            compose.onNodeWithText("Accompaniment translation").assertIsDisplayed()
            compose.onNodeWithText(primary).assertIsDisplayed()
            compose.mainClock.advanceTimeBy(1_000)
            compose.onNodeWithText("Accompaniment translation").assertDoesNotExist()
            compose.onNodeWithText(primary).assertIsDisplayed()
        } finally {
            compose.mainClock.autoAdvance = true
        }
    }

    @Test
    fun lyricsKeepAdditiveBlendingThroughoutThePlayerFade() {
        val visibility = mutableStateOf(0.25f)
        val background = Color(0.10f, 0.25f, 0.40f)
        val line = SyncedLine(
            content = "MMMM",
            translation = "",
            start = 1_000,
            end = 5_000,
        )
        compose.setContent {
            MaterialTheme {
                Box(
                    Modifier
                        .width(260.dp)
                        .height(240.dp)
                        .background(background)
                        .testTag("lyrics-fade-background")
                ) {
                    Box(Modifier.fillMaxSize().playerContentFade(visibility)) {
                        PlayerLyricsView(
                            listState = rememberLazyListState(),
                            lyrics = SyncedLyrics(lines = listOf(line)),
                            currentPosition = { 0 },
                            onLineClicked = {},
                            onLinePressed = {},
                            isManualScrolling = false,
                            modifier = Modifier
                                .padding(vertical = 8.dp)
                                .graphicsLayer {
                                    blendMode = BlendMode.Plus
                                    compositingStrategy = CompositingStrategy.Offscreen
                                },
                            useBlurEffect = false,
                            showPhonetic = false,
                            offset = 48.dp,
                            keepAliveZone = 0.dp,
                        )
                    }
                }
            }
        }

        for (alpha in listOf(0.25f, 0.5f, 0.75f, 1f, 0.5f, 0f)) {
            compose.runOnIdle { visibility.value = alpha }
            val pixels = compose.onNodeWithTag("lyrics-fade-background")
                .captureToImage()
                .toPixelMap()
            // A solid glyph interior has the highest red channel. Capturing the
            // background too distinguishes additive blending from a flattened fade.
            var glyph = pixels[0, 0]
            for (y in 0 until pixels.height) {
                for (x in 0 until pixels.width) {
                    if (pixels[x, y].red > glyph.red) glyph = pixels[x, y]
                }
            }
            val contribution = 0.4f * alpha
            val tolerance = 0.03f
            assertEquals("Red contribution at visibility $alpha", background.red + contribution, glyph.red, tolerance)
            assertEquals("Green contribution at visibility $alpha", background.green + contribution, glyph.green, tolerance)
            assertEquals("Blue contribution at visibility $alpha", background.blue + contribution, glyph.blue, tolerance)
        }
    }

    @Test
    fun aSingleEntryLayerPreservesTheNestedLyricComposition() {
        val combined = mutableStateOf(false)
        val entryAlpha = mutableStateOf(1f)
        val playerAlpha = mutableStateOf(1f)
        val density = mutableStateOf(2.625f)
        val lyrics = SyncedLyrics(
            lines = listOf(
                SyncedLine("MMMM lyric wrapping across the viewport", "Translated first line", 1_000, 8_000),
                SyncedLine("A blurred upcoming line", "Translated upcoming line", 9_000, 14_000),
                SyncedLine("A third blurred line", null, 15_000, 20_000),
            ),
        )
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(density.value)) {
                MaterialTheme {
                    val backing = if (density.value < 3f) {
                        listOf(Color(0.05f, 0.15f, 0.35f), Color(0.25f, 0.40f, 0.15f))
                    } else {
                        listOf(Color(0.35f, 0.20f, 0.10f), Color(0.45f, 0.35f, 0.55f))
                    }
                    Box(
                        Modifier.width(246.5.dp).height(277.25.dp)
                            .background(Brush.linearGradient(backing))
                            .drawBehind {
                                assertTrue("Lyric composition parity requires GPU rendering", drawContext.canvas.nativeCanvas.isHardwareAccelerated)
                            }
                            .testTag("entry-layer-composition"),
                    ) {
                        Box(Modifier.fillMaxSize().playerContentFade(playerAlpha)) {
                            val entryModifier = Modifier.padding(vertical = 9.5.dp).graphicsLayer {
                                val fraction = entryAlpha.value
                                alpha = if (combined.value) fraction * fraction else fraction
                                blendMode = BlendMode.Plus
                                compositingStrategy = CompositingStrategy.Offscreen
                            }
                            PlayerLyricsView(
                                listState = rememberLazyListState(),
                                lyrics = lyrics,
                                currentPosition = { 3_500 },
                                onLineClicked = {}, onLinePressed = {}, isManualScrolling = false,
                                modifier = entryModifier,
                                // The reference retains the former repeated modifier. The
                                // candidate retains both insets and the inner buffer's clip.
                                listModifier = if (combined.value) {
                                    Modifier.padding(vertical = 9.5.dp).clipToBounds()
                                } else entryModifier,
                                normalLineTextStyle = TextStyle(fontSize = 25.sp, fontWeight = FontWeight.Bold),
                                translationLineTextStyle = TextStyle(fontSize = 17.sp),
                                useBlurEffect = true,
                                showPhonetic = false,
                                offset = if (playerAlpha.value < 1f) 0.dp else 32.dp,
                                keepAliveZone = 0.dp,
                                topFadeHeight = 24.dp,
                                bottomFadeHeight = 70.dp,
                                contentModifier = Modifier.graphicsLayer {
                                    translationY = if (playerAlpha.value < 1f) (-12.375).dp.toPx() else 8.5.dp.toPx()
                                },
                                controlsFadeRange = { height -> (0.58f * height)..(0.84f * height) },
                            )
                        }
                    }
                }
            }
        }
        for (scale in listOf(2.625f, 3f)) {
            for (fade in listOf(0.45f, 1f)) {
                compose.runOnIdle {
                    density.value = scale
                    playerAlpha.value = fade
                }
                // Density and translation can move the lookahead rows. Compare
                // their completed placements, not adjacent spring frames.
                compose.mainClock.advanceTimeBy(1_000)
                compose.waitForIdle()
                for (entry in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                    compose.runOnIdle {
                        entryAlpha.value = entry
                        combined.value = false
                    }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                    val reference = compose.onNodeWithTag("entry-layer-composition").captureToImage().toPixelMap()
                    compose.runOnIdle { combined.value = true }
                    compose.mainClock.advanceTimeByFrame()
                    compose.waitForIdle()
                    val actual = compose.onNodeWithTag("entry-layer-composition").captureToImage().toPixelMap()
                    assertEquals(reference.width, actual.width)
                    assertEquals(reference.height, actual.height)
                    var maximumError = 0f
                    var totalError = 0.0
                    var brightestReference = 0f
                    for (y in 0 until reference.height) {
                        for (x in 0 until reference.width) {
                            val expected = reference[x, y]
                            val observed = actual[x, y]
                            brightestReference = maxOf(brightestReference, expected.red)
                            val error = maxOf(
                                kotlin.math.abs(expected.red - observed.red),
                                kotlin.math.abs(expected.green - observed.green),
                                kotlin.math.abs(expected.blue - observed.blue),
                                kotlin.math.abs(expected.alpha - observed.alpha),
                            )
                            maximumError = maxOf(maximumError, error)
                            totalError += error
                        }
                    }
                    val label = "density=$scale player=$fade entry=$entry"
                    if (fade == 1f && entry == 1f) {
                        assertTrue("$label must compare rendered glyphs", brightestReference > 0.9f)
                    }
                    // One fewer RGBA buffer may change a channel by at most its
                    // intermediate 8-bit quantization, including the final blend.
                    assertTrue("$label maximum pixel error: $maximumError", maximumError <= 2f / 255f)
                    val meanError = totalError / (reference.width * reference.height)
                    assertTrue("$label mean pixel error: $meanError", meanError <= 0.25 / 255)
                }
            }
        }
    }

    @Test
    fun boundedKaraokeClocksPreservePixelsAcrossAnimationTailsVocalsAndSeeks() {
        val short = KaraokeLine.MainKaraokeLine(
            syllables = listOf(KaraokeSyllable("字", 1_000, 1_050, phonetic = "zi")),
            translation = "Short translation", alignment = KaraokeAlignment.Start,
            start = 1_000, end = 1_050, phonetic = "Line phonetic",
        )
        val word = short.copy(
            syllables = listOf(
                KaraokeSyllable("sing", 3_000, 4_500, phonetic = "sing"),
                KaraokeSyllable("ing ", 4_500, 6_000, phonetic = "ing"),
            ),
            start = 3_000, end = 6_000,
        )
        val early = KaraokeLine.AccompanimentKaraokeLine(
            listOf(KaraokeSyllable("先 ", 200, 900, phonetic = "early")),
            "Early translation", KaraokeAlignment.Start, 200, 900,
        )
        val late = early.copy(
            syllables = listOf(KaraokeSyllable("後 ", 2_600, 4_000, phonetic = "late")),
            translation = "Late translation", start = 2_600, end = 4_000,
        )
        val vocals = short.copy(
            syllables = listOf(KaraokeSyllable("Lead ", 1_000, 2_000, phonetic = "lead")),
            start = 1_000, end = 2_000, accompanimentLines = listOf(early, late),
        )
        val negative = short.copy(
            syllables = listOf(
                KaraokeSyllable("前 ", -500, -400, phonetic = "before"),
                KaraokeSyllable("後 ", 300, 1_000, phonetic = "after"),
            ),
            start = -500, end = 1_000,
        )
        val cases = listOf(
            Triple("short syllable and spring settling", short,
                listOf(-1_000, 1_000, 1_700, 3_343, 3_344, 3_345, 3_411, 5_000, 1_400, 0)),
            Triple("word animation and backward seek", word,
                listOf(0, 3_000, 4_500, 10_000, 4_000)),
            Triple("nested vocal visibility boundaries", vocals,
                listOf(-5_000, -401, -400, -399, 1_499, 1_500, 1_501,
                    1_999, 2_000, 2_001, 4_599, 4_600, 4_601, 10_000, 1_200, -5_000)),
            Triple("negative timing offset", negative, listOf(-5_000, -500, 300, 5_000, 0)),
        )
        val caseIndex = mutableStateOf(0)
        val time = mutableStateOf(0)
        val bounded = mutableStateOf(false)
        val backing = Color(0.08f, 0.13f, 0.20f)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            CompositionLocalProvider(
                LocalDensity provides Density(2.625f),
                LocalTextStyle provides TextStyle(fontSize = 16.sp),
            ) {
                MaterialTheme {
                    Box(
                        Modifier.width(260.dp).height(350.dp).background(backing)
                            .drawBehind {
                                assertTrue("Karaoke clock parity requires GPU rendering", drawContext.canvas.nativeCanvas.isHardwareAccelerated)
                            }
                            .testTag("bounded-karaoke-clock"),
                    ) {
                        val line = cases[caseIndex.value].second
                        key(line) {
                            val window = remember(line) { requireNotNull(karaokeRenderTimeWindow(line)) }
                            val sampled = remember(line) { derivedStateOf { window.sample(time.value) } }
                            // Nested vocal visibility remembers this provider. Keep its
                            // identity stable while switching only its observed clock.
                            val provider = remember(line) {
                                { if (bounded.value) sampled.value else time.value }
                            }
                            PlayerKaraokeLineText(
                                line = line,
                                currentTimeProvider = provider,
                                modifier = Modifier.fillMaxSize().padding(8.5.dp).playerAdditiveBlend(),
                                normalLineTextStyle = TextStyle(fontSize = 25.sp, fontWeight = FontWeight.Bold),
                                accompanimentLineTextStyle = TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Bold),
                                phoneticTextStyle = TextStyle(fontSize = 12.sp),
                                blendMode = BlendMode.Plus,
                                showTranslation = true,
                                showPhonetic = true,
                            )
                        }
                    }
                }
            }
        }
        cases.forEachIndexed { index, (name, line, times) ->
            val window = requireNotNull(karaokeRenderTimeWindow(line))
            var firstReference: PixelMap? = null
            var maximumClockChange = 0f
            for (rawTime in times) {
                if (rawTime in window.first..window.last) assertEquals(rawTime, window.sample(rawTime))
                compose.runOnIdle {
                    caseIndex.value = index
                    time.value = rawTime
                    bounded.value = false
                }
                // Vocal entry/exit uses a 600ms Compose animation. Settle the same
                // raw-time transition before comparing its unchanged sampled target.
                compose.mainClock.advanceTimeBy(750)
                compose.waitForIdle()
                val reference = compose.onNodeWithTag("bounded-karaoke-clock").captureToImage().toPixelMap()
                compose.runOnIdle { bounded.value = true }
                compose.mainClock.advanceTimeByFrame()
                compose.waitForIdle()
                val actual = compose.onNodeWithTag("bounded-karaoke-clock").captureToImage().toPixelMap()
                assertEquals(reference.width, actual.width)
                assertEquals(reference.height, actual.height)
                var maximumError = 0f
                var totalError = 0.0
                var renderedPixels = 0
                for (y in 0 until reference.height) {
                    for (x in 0 until reference.width) {
                        val expected = reference[x, y]
                        val observed = actual[x, y]
                        if (expected.red > backing.red + 0.05f) renderedPixels++
                        firstReference?.let {
                            maximumClockChange = maxOf(maximumClockChange, kotlin.math.abs(expected.red - it[x, y].red))
                        }
                        val error = maxOf(
                            kotlin.math.abs(expected.red - observed.red),
                            kotlin.math.abs(expected.green - observed.green),
                            kotlin.math.abs(expected.blue - observed.blue),
                            kotlin.math.abs(expected.alpha - observed.alpha),
                        )
                        maximumError = maxOf(maximumError, error)
                        totalError += error
                    }
                }
                if (firstReference == null) firstReference = reference
                val label = "$name raw=$rawTime sampled=${window.sample(rawTime)}"
                assertTrue("$label must compare rendered text", renderedPixels > 100)
                assertTrue("$label maximum pixel error: $maximumError", maximumError <= 2f / 255f)
                val meanError = totalError / (reference.width * reference.height)
                assertTrue("$label mean pixel error: $meanError", meanError <= 0.25 / 255)
            }
            assertTrue("$name must exercise changing karaoke pixels", maximumClockChange > 0.05f)
        }
    }

    @Test
    fun inlinePhoneticsStayOnOneBaselineWhileLyricsLiftAndScale() {
        val width = 360
        val height = 96
        val density = Density(1f)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val measurer = TextMeasurer(createFontFamilyResolver(context), density, LayoutDirection.Ltr)
        val primaryStyle = TextStyle(fontSize = 36.sp, fontWeight = FontWeight.Bold)
        val phoneticStyle = TextStyle(fontSize = 16.sp)
        val line = KaraokeLine.MainKaraokeLine(
            syllables = listOf(
                KaraokeSyllable("MMMMMM ", 1_000, 4_000, phonetic = "li"),
                KaraokeSyllable("again", 4_000, 7_000, phonetic = "li"),
            ),
            translation = null,
            alignment = KaraokeAlignment.Start,
            start = 1_000,
            end = 7_000,
        )
        val row = preparePlayerKaraokeLine(
            line = line,
            textMeasurer = measurer,
            normalLineTextStyle = primaryStyle,
            accompanimentLineTextStyle = primaryStyle,
            phoneticTextStyle = phoneticStyle,
            translationTextStyle = phoneticStyle,
            widthPx = width.toFloat(),
            density = density.density,
            showPhonetic = true,
        ).rows.single()
        val groups = row.runs.flatMap { it.groups }
        assertTrue(groups.first().effects.scale)
        val captions = groups.flatMap { it.units }.filter { it.phonetic != null }
        assertEquals(2, captions.size)

        fun render(showPhonetic: Boolean): IntArray {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                val canvas = AndroidCanvas(bitmap).apply { translate(0f, 12f) }
                CanvasDrawScope().draw(density, LayoutDirection.Ltr, Canvas(canvas), Size(width.toFloat(), height.toFloat())) {
                    drawLyricsLine(
                        rows = listOf(row),
                        currentTimeMs = 2_800,
                        color = Color.White,
                        showPhonetic = showPhonetic,
                        glowEnabled = false,
                    )
                }
                return IntArray(width * height).also {
                    bitmap.getPixels(it, 0, width, 0, 0, width, height)
                }
            } finally {
                bitmap.recycle()
            }
        }

        val withCaptions = render(true)
        val withoutCaptions = render(false)
        val occupiedRows = captions.map { caption ->
            val left = (caption.position.x + caption.phoneticPosition.x).toInt()
            val right = left + requireNotNull(caption.phonetic).size.width
            val columns = (left - 4).coerceAtLeast(0) until (right + 4).coerceAtMost(width)
            val captionRows = (0 until height).filter { y ->
                columns.any { x -> withCaptions[y * width + x] != withoutCaptions[y * width + x] }
            }
            val lyricTop = (0 until height).first { y ->
                columns.any { x -> withoutCaptions[y * width + x] ushr 24 != 0 }
            }
            val gap = lyricTop - captionRows.last() - 1
            assertTrue("The word must leave space below its inline caption while lifting", gap > 0)
            if (caption === captions.first()) {
                assertTrue("The caption must sit close to the lifting text, measured gap: $gap px", gap <= 8)
            }
            captionRows
        }
        val (lifting, upcoming) = occupiedRows
        assertTrue("Both inline captions must have visible glyphs", lifting.size > 4 && upcoming.size > 4)
        assertEquals(upcoming.first().toFloat(), lifting.first().toFloat(), 1f)
        assertEquals(upcoming.last().toFloat(), lifting.last().toFloat(), 1f)
    }

    @Test
    fun fullWidthTimedLyricDigitUsesSfProAtItsOriginalTime() {
        val density = Density(1f)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val resolver = createFontFamilyResolver(context)
        val style = TextStyle(fontFamily = AppFontFamily, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        val originalDigit = KaraokeSyllable("３", 67_910, 68_400)
        val japanese = KaraokeSyllable("つのリズム合わさって", 68_400, 69_750)
        val line = KaraokeLine.MainKaraokeLine(
            syllables = listOf(originalDigit, japanese),
            translation = null,
            alignment = KaraokeAlignment.Start,
            start = originalDigit.start,
            end = japanese.end,
        )
        val prepared = preparePlayerKaraokeLine(
            line,
            TextMeasurer(resolver, density, LayoutDirection.Ltr),
            style, style, style, style,
            widthPx = 600f,
            density = density.density,
            showPhonetic = false,
        )
        val digit = prepared.source.syllables.first()
        assertEquals(originalDigit.copy(content = "3"), digit)
        assertSame(japanese, prepared.source.syllables.last())
        val text = digit.content + japanese.content
        val paint = Paint().apply {
            textSize = 34f
            typeface = resolver.resolve(AppFontFamily, FontWeight.Bold).value as Typeface
        }
        val shaped = TextRunShaper.shapeTextRun(text, 0, 1, 0, text.length, 0f, 0f, false, paint)
        val bundledFont = Font.Builder(context.resources, R.font.sf_pro).build()
        assertEquals(bundledFont.buffer, shaped.getFont(0).buffer)
    }

    @Test
    fun trailingSilenceDoesNotIndentTheEndRoleLyricsOrTheirBackingVocals() {
        val density = Density(1f)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val measurer = TextMeasurer(createFontFamilyResolver(context), density, LayoutDirection.Ltr)
        val style = TextStyle(fontSize = 24.sp)
        val words = listOf(KaraokeSyllable("Sing", 1_000, 2_000))
        val silence = KaraokeSyllable("    ", 2_000, 2_300)
        val backing = KaraokeLine.AccompanimentKaraokeLine(
            syllables = words,
            translation = null,
            alignment = KaraokeAlignment.End,
            start = 1_000,
            end = 2_300,
        )
        val line = KaraokeLine.MainKaraokeLine(
            syllables = words,
            translation = null,
            alignment = KaraokeAlignment.End,
            start = 1_000,
            end = 2_300,
            accompanimentLines = listOf(backing),
        )
        fun prepare(lyric: KaraokeLine) = preparePlayerKaraokeLine(
            line = lyric,
            textMeasurer = measurer,
            normalLineTextStyle = style,
            accompanimentLineTextStyle = style,
            phoneticTextStyle = style,
            translationTextStyle = style,
            widthPx = 260f,
            density = density.density,
            showPhonetic = false,
        )

        val bare = prepare(line)
        val padded = prepare(line.copy(
            syllables = words + silence,
            accompanimentLines = listOf(backing.copy(syllables = words + silence)),
        ))
        assertTrue(padded.rightAligned)
        assertEquals(bare.rows.single().width, padded.rows.single().width, 0f)
        assertEquals(2_000, padded.rows.single().sweepEnd)
        assertEquals(2_300, padded.source.end)
        assertEquals(bare.after.single().rows.single().width, padded.after.single().rows.single().width, 0f)
        assertEquals(2_300, padded.after.single().source.end)
    }

    @Test
    @SdkSuppress(minSdkVersion = 36)
    fun overlappingOrdinaryKaraokeGlyphsRespectTheHdrBlendCeiling() {
        val width = 320
        val rowHeight = 72
        val density = Density(1f)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val measurer = TextMeasurer(createFontFamilyResolver(context), density, LayoutDirection.Ltr)
        val style = TextStyle(fontSize = 44.sp, fontWeight = FontWeight.Bold)
        val line = KaraokeLine.MainKaraokeLine(
            syllables = listOf(KaraokeSyllable("MMMMMM", 1_000, 3_000)),
            translation = null,
            alignment = KaraokeAlignment.Start,
            start = 1_000,
            end = 3_000,
        )
        val rows = preparePlayerKaraokeLine(
            line = line,
            textMeasurer = measurer,
            normalLineTextStyle = style,
            accompanimentLineTextStyle = style,
            phoneticTextStyle = style,
            translationTextStyle = style,
            widthPx = width.toFloat(),
            density = density.density,
            showPhonetic = false,
        ).rows
        assertTrue(
            "Exercise the sustained-glyph drawing path",
            rows.single().runs.any { run -> run.groups.any { it.effects.scale && it.units.size > 1 } },
        )

        data class Frame(val background: Float, val glyphCopies: Int, val cap: Boolean)
        val sdrBackground = 0.15f
        val hdrBackground = 1.30f
        val frames = listOf(
            Frame(background = 0f, glyphCopies = 1, cap = true),
            Frame(background = sdrBackground, glyphCopies = 1, cap = true),
            Frame(background = 0f, glyphCopies = 2, cap = false),
            Frame(background = 0f, glyphCopies = 2, cap = true),
            Frame(background = hdrBackground, glyphCopies = 2, cap = true),
        )
        val height = rowHeight * frames.size
        val space = ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)
        val capPaint = Paint().apply { xfermode = PlayerBlendApi36.additiveXfermode }
        val glyphPaint = Paint().apply {
            alpha = 179
            // Linear extended sRGB has white at 1. Native Plus saturates there.
            // Model overlap in white-relative units, where an HDR target whose
            // working-space white is below 1 can retain the same over-white sum.
            xfermode = RuntimeXfermode(
                """
                half4 main(half4 source, half4 destination) {
                    return half4(source.rgb + destination.rgb, min(source.a + destination.a, 1.0));
                }
                """.trimIndent(),
            )
        }
        withLinearFp16Pixels(
            name = "karaoke-hdr-blend",
            width = width,
            height = height,
            space = space,
            record = { canvas ->
                val drawScope = CanvasDrawScope()
                frames.forEachIndexed { index, frame ->
                    val checkpoint = canvas.save()
                    canvas.translate(0f, (index * rowHeight).toFloat())
                    canvas.clipRect(0f, 0f, width.toFloat(), rowHeight.toFloat())
                    val backingPaint = Paint().apply {
                        val value = frame.background
                        setColor(AndroidColor.pack(value, value, value, 1f, space))
                    }
                    canvas.drawRect(0f, 0f, width.toFloat(), rowHeight.toFloat(), backingPaint)
                    canvas.saveLayer(0f, 0f, width.toFloat(), rowHeight.toFloat(), capPaint.takeIf { frame.cap })
                    repeat(frame.glyphCopies) {
                        // Build the overlapping source from ordinary timed glyphs.
                        canvas.saveLayer(0f, 0f, width.toFloat(), rowHeight.toFloat(), glyphPaint)
                        drawScope.draw(density, LayoutDirection.Ltr, Canvas(canvas), Size(width.toFloat(), rowHeight.toFloat())) {
                            drawLyricsLine(
                                rows = rows,
                                currentTimeMs = 2_000,
                                color = Color.White,
                                showPhonetic = false,
                                glowEnabled = false,
                            )
                        }
                        canvas.restore()
                    }
                    canvas.restoreToCount(checkpoint)
                }
            },
        ) { pixels ->
            fun redAt(frame: Int, pixel: Int): Float =
                pixels.getColor(pixel % width, frame * rowHeight + pixel / width).red()

            val glyphPixel = (0 until width * rowHeight).maxBy { redAt(2, it) }
            val singleGlyph = redAt(0, glyphPixel)
            val uncappedOverlap = redAt(2, glyphPixel)
            assertTrue("One ordinary glyph layer is below white: $singleGlyph", singleGlyph in 0.65f..0.75f)
            assertEquals("The cap preserves addition below white", singleGlyph + sdrBackground, redAt(1, glyphPixel), 0.02f)
            assertTrue("The fixture must produce an over-white source: $uncappedOverlap", uncappedOverlap > 1.20f)
            assertEquals("The cap limits overlapping ordinary glyphs to white", 1f, redAt(3, glyphPixel), 0.02f)
            assertEquals("Capped lyrics preserve the existing HDR destination", hdrBackground, redAt(4, glyphPixel), 0.02f)
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 36)
    fun isolatedLyricHdrAccentUsesMaskCoverageAndPreservesTheDestination() {
        data class Sample(val backdrop: Float?, val coverage: Int, val expected: Float)
        val samples = listOf(
            Sample(backdrop = 1f, coverage = 0, expected = 1f),
            Sample(backdrop = 1f, coverage = 128, expected = 1.09f),
            Sample(backdrop = 1f, coverage = 255, expected = 1.18f),
            Sample(backdrop = 1.30f, coverage = 255, expected = 1.30f),
            Sample(backdrop = null, coverage = 255, expected = 0f),
        )
        val tileSize = 32
        val space = ColorSpace.get(ColorSpace.Named.LINEAR_EXTENDED_SRGB)
        val backdropPaint = Paint()
        // A colored mask verifies that its RGB does not enter the destination.
        val maskPaint = Paint().apply { color = AndroidColor.BLUE }
        val accentPaint = Paint().apply { xfermode = PlayerLyricHdrApi36.accentXfermode }
        withLinearFp16Pixels(
            name = "karaoke-hdr-accent",
            width = tileSize * samples.size,
            height = tileSize,
            space = space,
            record = { canvas ->
                samples.forEachIndexed { index, sample ->
                    val left = (index * tileSize).toFloat()
                    val right = left + tileSize
                    sample.backdrop?.let { value ->
                        backdropPaint.setColor(AndroidColor.pack(value, value, value, 1f, space))
                        canvas.drawRect(left, 0f, right, tileSize.toFloat(), backdropPaint)
                    }
                    val checkpoint = canvas.saveLayer(left, 0f, right, tileSize.toFloat(), accentPaint)
                    maskPaint.alpha = sample.coverage
                    canvas.drawRect(left + 8f, 8f, right - 8f, tileSize - 8f, maskPaint)
                    canvas.restoreToCount(checkpoint)
                }
            },
        ) { pixels ->
            samples.forEachIndexed { index, sample ->
                val left = index * tileSize
                val covered = pixels.getColor(left + tileSize / 2, tileSize / 2)
                val uncovered = pixels.getColor(left + 2, 2)
                val alpha = if (sample.backdrop == null) 0f else 1f
                val label = "coverage=${sample.coverage}, backdrop=${sample.backdrop}"
                assertEquals("$label red", sample.expected, covered.red(), 0.015f)
                assertEquals("$label green", sample.expected, covered.green(), 0.015f)
                assertEquals("$label blue", sample.expected, covered.blue(), 0.015f)
                assertEquals("$label alpha", alpha, covered.alpha(), 0.005f)
                assertEquals("$label outside mask", sample.backdrop ?: 0f, uncovered.red(), 0.015f)
            }
        }
    }

    @Test
    @SdkSuppress(minSdkVersion = 36)
    fun lyricHdrOverlayAccentsOnlyTheHeldGlyphsInAnHdrWindow() {
        val timeMs = mutableStateOf(2_000)
        val sceneTag = "lyric-hdr-overlay-scene"
        val lyrics = SyncedLyrics(lines = listOf(
            KaraokeLine.MainKaraokeLine(
                syllables = listOf(KaraokeSyllable("MMMMMM", 1_000, 3_000)),
                translation = null,
                alignment = KaraokeAlignment.Start,
                start = 1_000,
                end = 5_000,
            ),
        ))
        var testWindow: Window? = null
        compose.setContent {
            val window = requireNotNull(LocalActivity.current).window
            SideEffect { testWindow = window }
            DisposableEffect(window) {
                val previousColorMode = window.colorMode
                window.colorMode = ActivityInfo.COLOR_MODE_HDR
                onDispose { window.colorMode = previousColorMode }
            }
            MaterialTheme {
                // Compare identical content inside one frame while display headroom settles.
                Column(Modifier.testTag(sceneTag)) {
                    repeat(2) { index ->
                        val accent = if (index == 1) remember { PlayerLyricHdrAccent() } else null
                        Box(Modifier.width(320.dp).height(160.dp).background(Color(0.10f, 0.10f, 0.10f))) {
                            PlayerLyricsView(
                                listState = rememberLazyListState(),
                                lyrics = lyrics,
                                currentPosition = { timeMs.value },
                                onLineClicked = {},
                                onLinePressed = {},
                                isManualScrolling = false,
                                modifier = Modifier.playerAdditiveLayer(),
                                listModifier = Modifier,
                                normalLineTextStyle = TextStyle(fontSize = 36.sp, fontWeight = FontWeight.Bold),
                                // A midtone makes the routing visible even in an SDR readback.
                                textColor = Color(0.5f, 0.5f, 0.5f),
                                offset = 0.dp,
                                keepAliveZone = 0.dp,
                                topFadeHeight = 0.dp,
                                bottomFadeHeight = 0.dp,
                                isolateFadeLayer = false,
                                hdrAccent = accent,
                            )
                            accent?.Overlay(Modifier.matchParentSize(), 0.dp, 0.dp, { null }, isVisible = { true })
                        }
                    }
                }
            }
        }
        compose.runOnIdle { assertEquals(ActivityInfo.COLOR_MODE_HDR, testWindow?.colorMode) }

        fun capture(): PixelMap = compose.onNodeWithTag(sceneTag).captureToImage().toPixelMap()
        fun largestRedChange(frame: PixelMap, firstRow: Int = 0): Float {
            val viewportHeight = frame.height / 2
            var largest = 0f
            for (y in firstRow until viewportHeight) {
                for (x in 0 until frame.width) {
                    val change = frame[x, y + viewportHeight].red - frame[x, y].red
                    if (kotlin.math.abs(change) > kotlin.math.abs(largest)) largest = change
                }
            }
            return largest
        }

        val held = capture()
        assertTrue("The held glyphs must receive the isolated accent", largestRedChange(held) > 0.025f)
        assertEquals(
            "The blank viewport must keep its backing color",
            0f,
            largestRedChange(held, firstRow = held.height / 4),
            0.005f,
        )

        compose.runOnIdle { timeMs.value = 3_500 }
        assertEquals(
            "The finished syllable must no longer receive an accent",
            0f,
            largestRedChange(capture()),
            0.005f,
        )
    }

    @RequiresApi(36)
    private fun withLinearFp16Pixels(
        name: String,
        width: Int,
        height: Int,
        space: ColorSpace,
        record: (AndroidCanvas) -> Unit,
        inspect: (Bitmap) -> Unit,
    ) {
        val usage = HardwareBuffer.USAGE_GPU_COLOR_OUTPUT or HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE
        assumeTrue(HardwareBuffer.isSupported(width, height, HardwareBuffer.RGBA_FP16, 1, usage))
        val node = RenderNode(name).apply { setPosition(0, 0, width, height) }
        try {
            HardwareBuffer.create(width, height, HardwareBuffer.RGBA_FP16, 1, usage).use { buffer ->
                val canvas = node.beginRecording(width, height)
                try {
                    canvas.drawColor(AndroidColor.TRANSPARENT, android.graphics.BlendMode.SRC)
                    record(canvas)
                } finally {
                    node.endRecording()
                }
                HardwareBufferRenderer(buffer).use { renderer ->
                    renderer.setContentRoot(node)
                    val done = CountDownLatch(1)
                    val failure = AtomicReference<Throwable>()
                    renderer.obtainRenderRequest().setColorSpace(space).draw({ it.run() }) { result ->
                        try {
                            check(result.status == HardwareBufferRenderer.RenderResult.SUCCESS)
                            result.fence.use { if (it.isValid) check(it.await(Duration.ofSeconds(3))) }
                        } catch (error: Throwable) {
                            failure.set(error)
                        } finally {
                            done.countDown()
                        }
                    }
                    assertTrue("$name must finish rendering to FP16", done.await(5, TimeUnit.SECONDS))
                    failure.get()?.let { throw it }
                }
                val hardware = requireNotNull(Bitmap.wrapHardwareBuffer(buffer, space))
                try {
                    val pixels = requireNotNull(hardware.copy(Bitmap.Config.RGBA_F16, false))
                    try {
                        inspect(pixels)
                    } finally {
                        pixels.recycle()
                    }
                } finally {
                    hardware.recycle()
                }
            }
        } finally {
            node.discardDisplayList()
        }
    }

    @Test
    fun playerControlsKeepAdditiveBlendingThroughoutTheFade() {
        val visibility = mutableStateOf(0f)
        val background = Color(0.10f, 0.25f, 0.40f)
        compose.setContent {
            MaterialTheme {
                Box(
                    Modifier.width(96.dp).height(96.dp)
                        .background(background)
                        .testTag("controls-fade-background"),
                ) {
                    Box(Modifier.fillMaxSize().playerContentFade(visibility)) {
                        Box(
                            Modifier.fillMaxSize().playerAdditiveBlend()
                                .background(Color.White.copy(alpha = 0.4f)),
                        )
                    }
                }
            }
        }

        for (alpha in listOf(0f, 0.25f, 0.5f, 0.75f, 1f, 0.5f, 0.25f, 1f, 0f)) {
            compose.runOnIdle { visibility.value = alpha }
            val pixels = compose.onNodeWithTag("controls-fade-background")
                .captureToImage().toPixelMap()
            val center = pixels[pixels.width / 2, pixels.height / 2]
            val contribution = 0.4f * alpha
            // SrcOver would attenuate the colored background as the control fades in.
            assertEquals("Red contribution at visibility $alpha", background.red + contribution, center.red, 0.015f)
            assertEquals("Green contribution at visibility $alpha", background.green + contribution, center.green, 0.015f)
            assertEquals("Blue contribution at visibility $alpha", background.blue + contribution, center.blue, 0.015f)
        }
    }

    @Test
    fun lyricSelectionKeepsNativeCandidatesDuringSearchAndExposesTheirSources() {
        val expandSheet = mutableStateOf(false)
        val loading = mutableStateOf(true)
        val error = mutableStateOf<String?>(null)
        val candidates = listOf(
            lyricCandidate(LyricSource.NetEaseCloudMusic, "NetEase candidate"),
            lyricCandidate(LyricSource.QQMusic, "QQ candidate"),
            lyricCandidate(LyricSource.AM, "Apple candidate"),
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalGlassColors provides defaultGlassColors(false),
                    LocalGlassBackdrop provides emptyBackdrop(),
                    LocalBlurBackdrop provides emptyBackdrop(),
                ) {
                    val sheetState = rememberGlasmioSheetState(skipPartiallyExpanded = false)
                    LaunchedEffect(expandSheet.value) {
                        if (expandSheet.value) sheetState.expand()
                    }
                    LyricSelectionSheet(
                        mediaMetadata = lyricReference,
                        candidates = candidates,
                        offsetMs = 0,
                        isLoading = loading.value,
                        errorMessage = error.value,
                        onSelectCandidate = {},
                        onAdjustOffset = {},
                        onResetOffset = {},
                        onResetSource = {},
                        onDismiss = {},
                        sheetState = sheetState,
                    )
                }
            }
        }
        compose.runOnIdle { expandSheet.value = true }
        compose.waitForIdle()

        for (label in listOf(
            R.string.lyric_selection_source_netease,
            R.string.lyric_selection_source_qq,
            R.string.lyric_selection_source_am,
        )) {
            compose.onNode(hasScrollAction()).performScrollToNode(hasContentDescription(text(label)))
            compose.onNodeWithContentDescription(text(label), useUnmergedTree = true)
                .performScrollTo()
                .assertIsDisplayed()
        }
        compose.runOnIdle {
            loading.value = false
            error.value = "Search unavailable"
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Search unavailable"))
        compose.onNodeWithText("Search unavailable").assertIsDisplayed()
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(candidates.first().title))
        compose.onNodeWithText(candidates.first().title).assertIsDisplayed()
    }

    @Test
    fun lyricSelectionDistinguishesVersionsOfTheSameSongAndSelectsTheRequestedRow() {
        val expandSheet = mutableStateOf(false)
        val selected = AtomicReference<LyricCandidate>()
        val words = lyricCandidate(LyricSource.NetEaseCloudMusic, "Same song").copy(
            key = "netease-word", variant = LyricVariant.NeteaseYrc, preview = "Word timeline preview",
            isSelected = true,
        )
        val lines = words.copy(
            key = "netease-line", variant = LyricVariant.NeteaseLrc, preview = "Line timeline preview",
            isSelected = false,
        )
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalGlassColors provides defaultGlassColors(false),
                    LocalGlassBackdrop provides emptyBackdrop(),
                    LocalBlurBackdrop provides emptyBackdrop(),
                ) {
                    val sheetState = rememberGlasmioSheetState(skipPartiallyExpanded = false)
                    LaunchedEffect(expandSheet.value) { if (expandSheet.value) sheetState.expand() }
                    LyricSelectionSheet(
                        mediaMetadata = lyricReference,
                        candidates = listOf(words, lines),
                        offsetMs = 500,
                        isLoading = false,
                        errorMessage = null,
                        onSelectCandidate = selected::set,
                        onAdjustOffset = {}, onResetOffset = {}, onResetSource = {}, onDismiss = {},
                        sheetState = sheetState,
                    )
                }
            }
        }
        compose.runOnIdle { expandSheet.value = true }
        for (candidate in listOf(words, lines)) {
            val tag = "lyric-candidate-${candidate.key}"
            compose.onNodeWithTag("lyric-selection-list").performScrollToNode(hasTestTag(tag))
            compose.onNodeWithText(candidate.preview).assertIsDisplayed()
        }
        compose.onNodeWithTag("lyric-candidate-${lines.key}").performClick()
        compose.runOnIdle { assertEquals(lines, selected.get()) }
    }

    @Test
    fun lyricSelectionAdjustsTimingInHalfSecondsAndKeepsTheResetActionsSeparate() {
        val expandSheet = mutableStateOf(false)
        val offset = mutableStateOf(0)
        val adjustments = mutableListOf<Int>()
        var sourceResets = 0
        var timingResets = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalGlassColors provides defaultGlassColors(false),
                    LocalGlassBackdrop provides emptyBackdrop(),
                    LocalBlurBackdrop provides emptyBackdrop(),
                ) {
                    val sheetState = rememberGlasmioSheetState(skipPartiallyExpanded = false)
                    LaunchedEffect(expandSheet.value) {
                        if (expandSheet.value) sheetState.expand()
                    }
                    LyricSelectionSheet(
                        mediaMetadata = lyricReference,
                        candidates = emptyList(),
                        offsetMs = offset.value,
                        isLoading = false,
                        errorMessage = null,
                        onSelectCandidate = {},
                        onAdjustOffset = {
                            adjustments += it
                            offset.value += it
                        },
                        onResetOffset = { timingResets++; offset.value = 0 },
                        onResetSource = { sourceResets++ },
                        onDismiss = {},
                        sheetState = sheetState,
                    )
                }
            }
        }
        compose.runOnIdle { expandSheet.value = true }
        compose.waitForIdle()

        fun click(resource: Int) {
            compose.onNode(hasScrollAction()).performScrollToNode(hasText(text(resource)))
            compose.onNode(hasClickAction() and hasText(text(resource))).performClick()
        }
        click(R.string.lyric_selection_later)
        compose.onNodeWithTag("lyric-selection-offset")
            .assertIsDisplayed()
            .assertTextEquals(text(R.string.lyric_selection_offset, 0.5))
        click(R.string.lyric_selection_earlier)
        click(R.string.lyric_selection_earlier)
        compose.onNodeWithTag("lyric-selection-offset")
            .assertIsDisplayed()
            .assertTextEquals(text(R.string.lyric_selection_offset, -0.5))
        click(R.string.lyric_selection_reset_source)
        compose.runOnIdle { assertEquals(-500, offset.value) }
        click(R.string.lyric_selection_reset_delay)
        compose.runOnIdle {
            assertEquals(listOf(500, -500, -500), adjustments)
            assertEquals(1, sourceResets)
            assertEquals(1, timingResets)
            assertEquals(0, offset.value)
        }
    }

    @Test
    fun closingOrSelectingLyricsKeepsTheSheetComposedUntilItsHideAnimationFinishes() {
        val open = mutableStateOf(true)
        val sheet = AtomicReference<GlasmioSheetState>()
        val selected = AtomicReference<LyricCandidate>()
        val candidate = lyricCandidate(LyricSource.AM, "Apple candidate")
        var dismissed = 0
        var disposed = 0
        var selections = 0
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalGlassColors provides defaultGlassColors(false),
                    LocalGlassBackdrop provides emptyBackdrop(),
                    LocalBlurBackdrop provides emptyBackdrop(),
                ) {
                    if (open.value) {
                        val state = rememberGlasmioSheetState(skipPartiallyExpanded = false)
                        SideEffect { sheet.set(state) }
                        DisposableEffect(Unit) { onDispose { disposed++ } }
                        LyricSelectionSheet(
                            mediaMetadata = lyricReference,
                            candidates = listOf(candidate),
                            offsetMs = 0,
                            isLoading = false,
                            errorMessage = null,
                            onSelectCandidate = {
                                assertEquals(GlasmioSheetValue.Hidden, state.currentValue)
                                assertFalse("Navigation must wait until the native sheet is hidden", state.isVisible)
                                selections++
                                selected.set(it)
                            },
                            onAdjustOffset = {},
                            onResetOffset = {},
                            onResetSource = {},
                            onDismiss = { dismissed++; open.value = false },
                            sheetState = state,
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.runOnIdle { assertTrue(sheet.get().isVisible) }
        compose.mainClock.autoAdvance = false
        compose.onNodeWithContentDescription(text(R.string.lyric_selection_close)).performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertEquals(0, dismissed)
            assertEquals(0, disposed)
            assertEquals(0, selections)
            assertNull(selected.get())
            assertTrue(sheet.get().isVisible)
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle {
            assertEquals(1, dismissed)
            assertEquals(1, disposed)
            assertEquals(0, selections)
            assertNull(selected.get())
            assertFalse(sheet.get().isVisible)
        }

        compose.mainClock.autoAdvance = true
        compose.runOnIdle { open.value = true }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText(candidate.title))
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(candidate.title).performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            assertNull("Selecting must retain the source until its close animation finishes", selected.get())
            assertEquals(0, selections)
            assertEquals(1, dismissed)
            assertEquals(1, disposed)
            assertTrue(sheet.get().isVisible)
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle {
            assertEquals(2, dismissed)
            assertEquals(2, disposed)
            assertSame(candidate, selected.get())
            assertEquals(1, selections)
            assertFalse(sheet.get().isVisible)
        }
    }

    @Test
    fun deferredSheetActionKeepsTheTrackSnapshotFromItsClick() {
        val original = lyricReference
        val currentTrack = mutableStateOf(original)
        val open = mutableStateOf(true)
        val selected = AtomicReference<MediaMetadata>()
        var dismissals = 0
        var actions = 0
        compose.setContent {
            GlasmioTheme(isDark = false) {
                if (open.value) {
                    val displayedTrack = currentTrack.value
                    val dismissal = rememberMeiloXSheetDismissal({ dismissals++; open.value = false })
                    GlasmioBottomSheet(
                        sheetState = dismissal.state,
                        skipPartiallyExpanded = false,
                        backdrop = emptyBackdrop(),
                        onDismissRequest = dismissal::onDismissed,
                    ) {
                        GlasmioListRow("Use displayed track", showTopSeparator = false, onClick = {
                            dismissal.requestDismiss {
                                assertEquals(GlasmioSheetValue.Hidden, dismissal.state.currentValue)
                                actions++
                                selected.set(displayedTrack)
                            }
                        })
                    }
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText("Use displayed track").performClick()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle {
            currentTrack.value = original.copy(id = 2, title = "Next track")
            assertEquals(0, dismissals)
            assertEquals(0, actions)
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.runOnIdle {
            assertEquals(1, dismissals)
            assertEquals(1, actions)
            assertSame("Advancing playback during dismissal must not retarget the queued action", original, selected.get())
        }
    }

    @Test
    @Suppress("DEPRECATION")
    fun lyricSheetKeepsTheRealDialogNavigationBarTransparent() {
        val window = AtomicReference<Window?>()
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalGlassColors provides defaultGlassColors(false),
                    LocalGlassBackdrop provides emptyBackdrop(),
                    LocalBlurBackdrop provides emptyBackdrop(),
                ) {
                    GlasmioBottomSheet(onDismissRequest = {}) {
                        val dialogWindow = (LocalView.current.parent as? DialogWindowProvider)?.window
                        SideEffect { window.set(dialogWindow) }
                        Text("Sheet content", Modifier.padding(24.dp))
                    }
                }
            }
        }

        compose.onNodeWithText("Sheet content").assertIsDisplayed()
        compose.runOnIdle {
            assertNotNull("The sheet must expose its actual dialog window", window.get())
            val actual = requireNotNull(window.get())
            assertTrue(actual.decorView.isAttachedToWindow)
            assertFalse(actual.isNavigationBarContrastEnforced)
            assertEquals(android.graphics.Color.TRANSPARENT, actual.navigationBarColor)
            assertEquals(android.graphics.Color.TRANSPARENT, actual.navigationBarDividerColor)
        }
    }

    @Test
    fun artistSheetStartsAtMediumAndUsesOpaqueNativeTableColorsOnlyWhenExpanded() {
        val artists = List(3) { MediaMetadata.Artist(it + 1L, "Artist ${it + 1}") }
        compose.setContent {
            GlasmioTheme(isDark = false) {
                GlasmioBackdropHost(
                    modifier = Modifier.fillMaxSize(),
                    sampledContent = { Box(Modifier.fillMaxSize().background(Color(0xFF163D80))) },
                    overlayContent = {
                        ArtistSelectionSheet(artists, onDismiss = {}, onArtistClick = {})
                    },
                )
            }
        }
        val sheet = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
        fun waitForDetent(value: GlasmioSheetValue) {
            compose.waitUntil(10_000) {
                sheet.fetchSemanticsNode().config[SemanticsProperties.StateDescription] == value.name
            }
            compose.waitForIdle()
        }
        fun cellColor(): Color {
            val dialog = compose.onNode(isDialog())
            val origin = dialog.fetchSemanticsNode().boundsInRoot.topLeft
            val row = compose.onNode(hasText(artists[1].name) and hasClickAction())
                .fetchSemanticsNode().boundsInRoot
            val pixels = dialog.captureToImage().toPixelMap()
            val x = (row.left + row.width * 0.65f - origin.x).toInt()
            val y = (row.center.y - origin.y).toInt()
            return pixels[x, y]
        }
        waitForDetent(GlasmioSheetValue.Medium)
        val dialogBounds = compose.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        val mediumBounds = sheet.fetchSemanticsNode().boundsInRoot
        assertTrue("A standard sheet must initially leave the upper page visible",
            mediumBounds.top > dialogBounds.top + dialogBounds.height * 0.3f)
        val medium = cellColor()
        assertTrue("Medium grouped cells must retain the colored native backdrop", medium.blue > medium.red + 0.08f)

        sheet.performSemanticsAction(SemanticsActions.Expand) { it() }
        waitForDetent(GlasmioSheetValue.Large)
        val largeBounds = sheet.fetchSemanticsNode().boundsInRoot
        assertTrue("Expanding must use the screen-height detent rather than fit the short list",
            largeBounds.height > mediumBounds.height * 1.4f)
        val expanded = cellColor()
        assertEquals("Large grouped cells must use the native opaque white carrier", 1f, expanded.red, 2f / 255f)
        assertEquals(1f, expanded.green, 2f / 255f)
        assertEquals(1f, expanded.blue, 2f / 255f)

        sheet.performSemanticsAction(SemanticsActions.Collapse) { it() }
        waitForDetent(GlasmioSheetValue.Medium)
        val restored = cellColor()
        assertEquals("Returning to Medium must restore its vibrant carrier", medium.red, restored.red, 3f / 255f)
        assertEquals(medium.green, restored.green, 3f / 255f)
        assertEquals(medium.blue, restored.blue, 3f / 255f)
    }

    @Test
    fun playerSheetMediumCellsMatchToolbarTintWhileLargeCellsStayOpaqueInBothAppearances() {
        val artists = List(3) { MediaMetadata.Artist(it + 1L, "Artist ${it + 1}") }
        val dark = mutableStateOf(false)
        val backdropColor = mutableStateOf(Color(0xFF163D80))
        val density = AtomicReference<Density>()
        compose.setContent {
            GlasmioTheme(isDark = dark.value) {
                val currentDensity = LocalDensity.current
                SideEffect { density.set(currentDensity) }
                GlasmioBackdropHost(
                    modifier = Modifier.fillMaxSize(),
                    sampledContent = { Box(Modifier.fillMaxSize().background(backdropColor.value)) },
                    overlayContent = {
                        CompositionLocalProvider(
                            LocalGlasmioSheetGroupedListStyle provides GlasmioSheetGroupedListStyle.ToolbarTint,
                        ) {
                            key(dark.value) {
                                ArtistSelectionSheet(artists, onDismiss = {}, onArtistClick = {})
                            }
                        }
                    },
                )
            }
        }
        val sheet = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
        fun waitForDetent(value: GlasmioSheetValue) {
            compose.waitUntil(10_000) {
                sheet.fetchSemanticsNode().config[SemanticsProperties.StateDescription] == value.name
            }
            compose.waitForIdle()
        }
        fun assertColor(expected: Color, actual: Color, message: String) {
            assertEquals("$message red", expected.red, actual.red, 3f / 255f)
            assertEquals("$message green", expected.green, actual.green, 3f / 255f)
            assertEquals("$message blue", expected.blue, actual.blue, 3f / 255f)
        }
        fun sampleRegions(): Pair<Color, Color> {
            val dialog = compose.onNode(isDialog())
            val origin = dialog.fetchSemanticsNode().boundsInRoot.topLeft
            val button = compose.onNodeWithContentDescription(text(R.string.cancel))
                .fetchSemanticsNode().boundsInRoot
            val row = compose.onNode(hasText(artists[1].name) and hasClickAction())
                .fetchSemanticsNode().boundsInRoot
            val pixels = dialog.captureToImage().toPixelMap()
            // The xmark's horizontal centerline is clear six points beside its center.
            // Both samples avoid glass rims, row labels and separators.
            val buttonColor = pixels[
                (button.center.x + with(density.get()) { 6.dp.toPx() } - origin.x).toInt(),
                (button.center.y - origin.y).toInt(),
            ]
            val cellColor = pixels[
                (row.left + row.width * 0.65f - origin.x).toInt(),
                (row.center.y - origin.y).toInt(),
            ]
            return buttonColor to cellColor
        }
        for (isDark in listOf(false, true)) {
            compose.runOnIdle {
                dark.value = isDark
                backdropColor.value = Color(0xFF163D80)
            }
            waitForDetent(GlasmioSheetValue.Medium)
            val (blueButton, blueCell) = sampleRegions()
            assertColor(blueButton, blueCell, "Medium cells and toolbar buttons must share their tint")

            compose.runOnIdle { backdropColor.value = Color(0xFF945416) }
            compose.waitForIdle()
            val (warmButton, warmCell) = sampleRegions()
            assertColor(warmButton, warmCell, "Medium tint opacity must match over another live backdrop")
            val response = maxOf(kotlin.math.abs(blueCell.red - warmCell.red),
                kotlin.math.abs(blueCell.green - warmCell.green), kotlin.math.abs(blueCell.blue - warmCell.blue))
            assertTrue("Medium tint must retain visible backdrop transmission", response > 0.035f)

            sheet.performSemanticsAction(SemanticsActions.Expand) { it() }
            waitForDetent(GlasmioSheetValue.Large)
            val opaque = if (isDark) Color(0xFF2C2C2E) else Color.White
            assertColor(opaque, sampleRegions().second, "Large must retain its native opaque cell color")
            compose.runOnIdle { backdropColor.value = Color(0xFF163D80) }
            compose.waitForIdle()
            assertColor(opaque, sampleRegions().second, "Large cells must remain opaque when the backdrop changes")
        }
    }

    @Test
    fun lyricSelectionScrollsBehindNavigationWhileItsLastCandidateRemainsSafe() {
        val expandSheet = mutableStateOf(false)
        val density = AtomicReference<Density>()
        val candidates = List(30) { index ->
            lyricCandidate(LyricSource.QQMusic, "Candidate ${index + 1}")
                .copy(key = "candidate-$index")
        }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(
                    LocalGlassColors provides defaultGlassColors(false),
                    LocalGlassBackdrop provides emptyBackdrop(),
                    LocalBlurBackdrop provides emptyBackdrop(),
                ) {
                    val currentDensity = LocalDensity.current
                    SideEffect { density.set(currentDensity) }
                    val sheetState = rememberGlasmioSheetState(skipPartiallyExpanded = false)
                    LaunchedEffect(expandSheet.value) {
                        if (expandSheet.value) sheetState.expand()
                    }
                    LyricSelectionSheet(
                        mediaMetadata = lyricReference,
                        candidates = candidates,
                        offsetMs = 0,
                        isLoading = false,
                        errorMessage = null,
                        onSelectCandidate = {},
                        onAdjustOffset = {},
                        onResetOffset = {},
                        onResetSource = {},
                        onDismiss = {},
                        sheetState = sheetState,
                    )
                }
            }
        }
        compose.runOnIdle { expandSheet.value = true }
        compose.waitForIdle()

        val list = compose.onNodeWithTag("lyric-selection-list")
        val rootBounds = compose.onNode(isDialog()).fetchSemanticsNode().boundsInRoot
        val listBounds = list.fetchSemanticsNode().boundsInRoot
        assertEquals("The scrolling viewport must extend to the dialog bottom", rootBounds.bottom, listBounds.bottom, 1f)
        val toolbarBefore = compose.onNodeWithText(text(R.string.lyric_selection_title))
            .fetchSemanticsNode().boundsInRoot
        assertTrue("The scrolling viewport must extend behind the pinned header", listBounds.top <= toolbarBefore.top)
        val firstReference = compose.onNodeWithText(lyricReference.title).fetchSemanticsNode().boundsInRoot
        assertTrue("Initial content must clear the pinned header", firstReference.top >= toolbarBefore.bottom)

        // Read the real sheet window's insets; no synthetic navigation area is supplied.
        var navigationBottom = 0
        compose.runOnIdle {
            fun findDialogWindow(view: View): Window? {
                if (view is DialogWindowProvider) return view.window
                if (view is ViewGroup) {
                    for (index in 0 until view.childCount) {
                        findDialogWindow(view.getChildAt(index))?.let { return it }
                    }
                }
                return null
            }
            val actual = WindowInspector.getGlobalWindowViews().mapNotNull(::findDialogWindow).single()
            navigationBottom = actual.decorView.rootWindowInsets
                .getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
        }

        // The final production row must remain reachable independently of optional sections.
        list.performScrollToNode(hasTestTag("lyric-candidate-${candidates.last().key}"))
        val toolbarAfter = compose.onNodeWithText(text(R.string.lyric_selection_title))
            .fetchSemanticsNode().boundsInRoot
        assertEquals("Scrolling must not move the pinned header", toolbarBefore.top, toolbarAfter.top, 1f)
        assertEquals(toolbarBefore.center.x, toolbarAfter.center.x, 1f)
        val lastCandidate = compose.onNodeWithText(candidates.last().title).assertIsDisplayed()
        val lastBounds = lastCandidate.getUnclippedBoundsInRoot()
        val lastTop = with(density.get()) { lastBounds.top.toPx() }
        val lastBottom = with(density.get()) { lastBounds.bottom.toPx() }
        val expectedEndPadding = with(density.get()) { 16.dp.toPx() } + navigationBottom
        assertTrue("The complete final candidate must fit inside the viewport", lastTop >= listBounds.top - 1f)
        assertEquals(
            "The final candidate must leave the navigation safe area inside the scrolling content",
            expectedEndPadding,
            rootBounds.bottom - lastBottom,
            2f,
        )
    }

    private val lyricReference = MediaMetadata(
        id = 1,
        title = "Reference track",
        coverUrl = "",
        artists = emptyList(),
        duration = 120_000,
        album = MediaMetadata.Album(1, "Reference album"),
    )

    private fun lyricCandidate(source: LyricSource, title: String) = LyricCandidate(
        key = source.name,
        source = source,
        title = title,
        artist = "Candidate artist",
        album = "Candidate album",
        coverUrl = "",
        durationMs = 120_000,
    )

    private fun text(resource: Int, vararg args: Any): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(resource, *args)

    private fun showLyrics(line: ISyncedLine) {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(220.dp).height(480.dp)) {
                    PlayerLyricsView(
                        listState = rememberLazyListState(),
                        lyrics = SyncedLyrics(lines = listOf(line)),
                        currentPosition = { 3_500 },
                        onLineClicked = clickedLine::set,
                        onLinePressed = {},
                        isManualScrolling = false,
                        useBlurEffect = false,
                        showPhonetic = false,
                        offset = 32.dp,
                        keepAliveZone = 0.dp,
                    )
                }
            }
        }
    }

    @Test
    fun syncedTranslationSizeAndWeightUpdateIndependentlyOfPrimaryText() {
        val translationStyle = mutableStateOf(TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Normal))
        val line = SyncedLine("Primary lyric", "Translated lyric", 1_000, 5_000)
        compose.setContent { TranslationTestContent(line, translationStyle.value) }

        assertTypography("Translated lyric", 18, FontWeight.Normal)
        assertTypography("Primary lyric", 28, FontWeight.Bold)
        compose.runOnIdle {
            translationStyle.value = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold)
        }
        assertTypography("Translated lyric", 24, FontWeight.Bold)
        assertTypography("Primary lyric", 28, FontWeight.Bold)
        compose.runOnIdle {
            translationStyle.value = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Normal)
        }
        assertTypography("Translated lyric", 16, FontWeight.Normal)
    }

    @Test
    fun karaokeTranslationUpdatesWithoutChangingPhoneticText() {
        val translationStyle = mutableStateOf(TextStyle(fontSize = 18.sp, fontWeight = FontWeight.Normal))
        val line = KaraokeLine.MainKaraokeLine(
            syllables = listOf(KaraokeSyllable("Primary lyric", 1_000, 5_000)),
            translation = "Translated lyric",
            alignment = KaraokeAlignment.Start,
            start = 1_000,
            end = 5_000,
            phonetic = "Phonetic lyric",
        )
        compose.setContent { TranslationTestContent(line, translationStyle.value) }

        assertTypography("Translated lyric", 18, FontWeight.Normal)
        assertTypography("Phonetic lyric", 13, FontWeight.Normal)
        compose.runOnIdle {
            translationStyle.value = TextStyle(fontSize = 22.sp, fontWeight = FontWeight.Bold)
        }
        assertTypography("Translated lyric", 22, FontWeight.Bold)
        assertTypography("Phonetic lyric", 13, FontWeight.Normal)
    }

    @Composable
    private fun TranslationTestContent(line: ISyncedLine, translationStyle: TextStyle) {
        MaterialTheme {
            Box(Modifier.width(320.dp).height(480.dp)) {
                PlayerLyricsView(
                    listState = rememberLazyListState(),
                    lyrics = SyncedLyrics(lines = listOf(line)),
                    currentPosition = { 3_500 },
                    onLineClicked = {},
                    onLinePressed = {},
                    isManualScrolling = false,
                    normalLineTextStyle = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold),
                    phoneticTextStyle = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal),
                    translationLineTextStyle = translationStyle,
                    useBlurEffect = false,
                    offset = 32.dp,
                    keepAliveZone = 0.dp,
                )
            }
        }
    }

    @Test
    fun wrappedSyncedTranslationsKeepEnoughSpaceAtLargeFontSizes() {
        assertTranslationLineSpacing(
            SyncedLine("Primary lyric", multilineTranslation, 1_000, 5_000)
        )
    }

    @Test
    fun wrappedKaraokeTranslationsKeepEnoughSpaceAtLargeFontSizes() {
        assertTranslationLineSpacing(
            KaraokeLine.MainKaraokeLine(
                syllables = listOf(KaraokeSyllable("Primary lyric", 1_000, 5_000)),
                translation = multilineTranslation,
                alignment = KaraokeAlignment.Start,
                start = 1_000,
                end = 5_000,
            )
        )
    }

    private fun assertTranslationLineSpacing(line: ISyncedLine) {
        // Reproduce the fixed theme line height inherited by the preference caller.
        val translationStyle = mutableStateOf(TextStyle(fontSize = 18.sp, lineHeight = 24.sp))
        val fontScale = mutableStateOf(1f)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale.value)) {
                TranslationTestContent(line, translationStyle.value)
            }
        }

        for ((size, scale) in listOf(18 to 1f, 32 to 1f, 32 to 1.5f, 18 to 1f)) {
            compose.runOnIdle {
                translationStyle.value = translationStyle.value.copy(
                    fontSize = size.sp,
                    fontWeight = if (size == 32) FontWeight.Bold else FontWeight.Normal,
                )
                fontScale.value = scale
            }
            val results = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText(multilineTranslation, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
            val result = results.single()
            assertTrue("Translation must exercise both wrapping and explicit newlines", result.lineCount >= 3)
            val fontSizePx = with(result.layoutInput.density) { size.sp.toPx() }
            for (index in 1 until result.lineCount) {
                val baselineDistance = result.getLineBaseline(index) - result.getLineBaseline(index - 1)
                assertTrue(
                    "Translation baselines must fit ${size}sp glyphs at font scale $scale",
                    baselineDistance >= fontSizePx,
                )
            }
        }
    }

    private val multilineTranslation =
        "大字号翻译歌词需要自动换行，前后两行文字不应重叠。\n第二段翻译歌词也应保留足够的行距。"

    private fun assertTypography(text: String, sizeSp: Int, weight: FontWeight) {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(text, useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(results) }
        assertEquals(1, results.size)
        assertEquals(sizeSp.sp, results.single().layoutInput.style.fontSize)
        assertEquals(weight, results.single().layoutInput.style.fontWeight)
    }

    @Test
    fun zeroEdgeFadesRemoveTheMaskFromTheFirstVisibleLine() {
        val fade = mutableStateOf(70.dp)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(260.dp).height(240.dp).background(Color.Black).testTag("edge-fade")) {
                    PlayerLyricsView(
                        listState = rememberLazyListState(),
                        lyrics = SyncedLyrics(lines = listOf(SyncedLine("MMMM", null, 1_000, 5_000))),
                        currentPosition = { 3_500 },
                        onLineClicked = {}, onLinePressed = {}, isManualScrolling = false,
                        normalLineTextStyle = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold),
                        useBlurEffect = false, showPhonetic = false,
                        offset = 0.dp, keepAliveZone = 0.dp,
                        topFadeHeight = fade.value, bottomFadeHeight = fade.value,
                    )
                }
            }
        }
        fun brightestPixel(): Float {
            val pixels = compose.onNodeWithTag("edge-fade").captureToImage().toPixelMap()
            var result = 0f
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                result = maxOf(result, pixels[x, y].luminance())
            }
            return result
        }
        val masked = brightestPixel()
        compose.runOnIdle { fade.value = 0.dp }
        val unmasked = brightestPixel()
        assertTrue("Zero fades must bypass the edge mask", unmasked > masked + 0.15f)
        assertTrue("Unmasked focused text must retain its full brightness", unmasked > 0.95f)
    }

    @Test
    fun lyricEntryTranslationIsAppliedOnceToTheContent() {
        val offset = mutableStateOf(0.dp)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(260.dp).height(300.dp)) {
                    PlayerLyricsView(
                        listState = rememberLazyListState(),
                        lyrics = SyncedLyrics(lines = listOf(SyncedLine("Entry lyric", null, 1_000, 5_000))),
                        currentPosition = { 3_500 },
                        onLineClicked = {}, onLinePressed = {}, isManualScrolling = false,
                        useBlurEffect = false, showPhonetic = false,
                        offset = 0.dp, keepAliveZone = 0.dp,
                        topFadeHeight = 0.dp, bottomFadeHeight = 0.dp,
                        contentModifier = Modifier.graphicsLayer { translationY = offset.value.toPx() },
                    )
                }
            }
        }
        val initial = compose.onNodeWithText("Entry lyric", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        compose.runOnIdle { offset.value = 24.dp }
        val translated = compose.onNodeWithText("Entry lyric", useUnmergedTree = true).getUnclippedBoundsInRoot().top
        assertEquals(24f, (translated - initial).value, 0.5f)
    }

    @Test
    fun aTopOnlyFadeKeepsLyricsNearTheBottomFullyVisible() {
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(260.dp).height(240.dp).background(Color.Black).testTag("top-only-fade")) {
                    PlayerLyricsView(
                        listState = rememberLazyListState(),
                        lyrics = SyncedLyrics(lines = listOf(SyncedLine("MMMM", null, 1_000, 5_000))),
                        currentPosition = { 3_500 },
                        onLineClicked = {}, onLinePressed = {}, isManualScrolling = false,
                        normalLineTextStyle = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold),
                        useBlurEffect = false, showPhonetic = false,
                        offset = 180.dp, keepAliveZone = 0.dp,
                        topFadeHeight = 100.dp, bottomFadeHeight = 0.dp,
                    )
                }
            }
        }
        compose.onNodeWithText("MMMM", useUnmergedTree = true).assertIsDisplayed()
        val pixels = compose.onNodeWithTag("top-only-fade").captureToImage().toPixelMap()
        var brightest = 0f
        for (y in pixels.height / 2 until pixels.height) for (x in 0 until pixels.width) {
            brightest = maxOf(brightest, pixels[x, y].luminance())
        }
        assertTrue("A zero bottom fade must not dim the lower lyric line", brightest > 0.95f)
    }

    @Test
    fun controlsGradientExposesTheBackgroundAndRestoresLyricsAfterDismissal() {
        val controlsVisible = mutableStateOf(true)
        val background = Color(0.10f, 0.25f, 0.40f)
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(260.dp).height(260.dp).background(background).testTag("controls-background")) {
                    PlayerLyricsView(
                        listState = rememberLazyListState(),
                        lyrics = SyncedLyrics(lines = listOf(SyncedLine("MMMM", null, 1_000, 5_000))),
                        currentPosition = { 3_500 },
                        onLineClicked = {}, onLinePressed = {}, isManualScrolling = false,
                        normalLineTextStyle = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.Bold),
                        useBlurEffect = false, showPhonetic = false,
                        offset = 180.dp, keepAliveZone = 0.dp,
                        topFadeHeight = 0.dp, bottomFadeHeight = 0.dp,
                        controlsFadeRange = { height ->
                            val shift = if (controlsVisible.value) 0f else 0.6f
                            ((0.4f + shift) * height)..((0.55f + shift) * height)
                        },
                    )
                }
            }
        }
        fun brightestRed(): Float {
            val pixels = compose.onNodeWithTag("controls-background").captureToImage().toPixelMap()
            var result = 0f
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                result = maxOf(result, pixels[x, y].red)
                assertTrue("The mask must not clear the player's background", pixels[x, y].blue >= background.blue - 0.02f)
            }
            return result
        }
        assertEquals(background.red, brightestRed(), 0.02f)
        compose.runOnIdle { controlsVisible.value = false }
        assertTrue("Lyrics must reappear when controls leave", brightestRed() > background.red + 0.6f)
    }

    @Test
    fun incomingAutoMixLyricsCrossfadeInSyncWithArtworkWithoutBlankGap() {
        val audioProgress = mutableStateOf(0f)
        val incomingPos = mutableStateOf(1_500L)
        val outgoingLyrics = SyncedLyrics(lines = listOf(SyncedLine("MMMM", null, 1_000, 5_000)))
        val incomingLyrics = LyricData(
            lyricLine = SyncedLyrics(lines = listOf(SyncedLine("WWWW", null, 1_000, 5_000))),
            source = LyricSource.NetEaseCloudMusic,
            isVerbatim = false,
            isPureMusic = false,
        )
        val autoMix = AutoMixVisuals(
            incoming = MediaMetadata(
                id = 2L,
                title = "Next",
                coverUrl = "",
                artists = emptyList(),
                duration = 180_000,
                album = MediaMetadata.Album(2L, "Album"),
            ),
            audioProgress = { audioProgress.value },
            durationMs = 8_000L,
            incomingPositionMs = { incomingPos.value },
        )
        compose.setContent {
            MaterialTheme {
                Box(Modifier.width(280.dp).height(220.dp).background(Color.Black).testTag("automix-lyrics")) {
                    Box(Modifier.fillMaxSize()) {
                        PlayerLyricsView(
                            listState = rememberLazyListState(),
                            lyrics = outgoingLyrics,
                            currentPosition = { 2_000 },
                            onLineClicked = {}, onLinePressed = {}, isManualScrolling = false,
                            modifier = Modifier.playerAdditiveLayer(opacity = { 1f - autoMix.lyricProgress() }),
                            listModifier = Modifier.clipToBounds(),
                            normalLineTextStyle = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold),
                            useBlurEffect = false, showPhonetic = false,
                            offset = 24.dp, keepAliveZone = 0.dp,
                            topFadeHeight = 0.dp, bottomFadeHeight = 0.dp,
                            isolateFadeLayer = false,
                        )
                    }
                    Box(Modifier.fillMaxSize()) {
                        IncomingLyricLayer(
                            lyricData = incomingLyrics,
                            positionMs = autoMix.incomingPositionMs,
                            trackFocus = true,
                            animateFrames = autoMix.lyricProgress() > 0f,
                            modifier = Modifier.fillMaxSize()
                                .playerAdditiveLayer(opacity = autoMix::lyricProgress),
                            contentModifier = Modifier,
                            normalTextStyle = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.Bold),
                            translationTextStyle = TextStyle(fontSize = 18.sp),
                            translationEnabled = false,
                            romanizationEnabled = false,
                            glowEnabled = false,
                            liftEnabled = false,
                            longToneEnabled = false,
                            lyricOffset = 100.dp,
                            mainLyricAnchor = null,
                            rendererVerticalPadding = 0.dp,
                            topFadeHeight = 0.dp,
                            bottomFadeHeight = 0.dp,
                            controlsFadeRange = { null },
                        )
                    }
                }
            }
        }
        fun brightestInHalf(lowerHalf: Boolean): Float {
            val pixels = compose.onNodeWithTag("automix-lyrics").captureToImage().toPixelMap()
            val yRange = if (lowerHalf) (pixels.height / 2) until pixels.height else 0 until (pixels.height / 2)
            var peak = 0f
            for (y in yRange) for (x in 0 until pixels.width) {
                peak = maxOf(peak, pixels[x, y].luminance())
            }
            return peak
        }

        // Before pivot (0.0): outgoing visible in upper half, incoming invisible in lower half.
        assertTrue("Outgoing lyrics must be visible before pivot", brightestInHalf(lowerHalf = false) > 0.8f)
        assertTrue("Incoming lyrics must stay hidden before pivot", brightestInHalf(lowerHalf = true) < 0.05f)

        // Mid artwork crossfade (~0.75): both outgoing and incoming are visibly crossfading (never blank).
        compose.runOnIdle { audioProgress.value = 0.75f }
        assertTrue("Outgoing must still be fading mid-crossfade", brightestInHalf(lowerHalf = false) > 0.1f)
        assertTrue("Incoming must already fade in mid-crossfade", brightestInHalf(lowerHalf = true) > 0.2f)

        // End of artwork crossfade (0.95): incoming is fully visible BEFORE track promotion.
        compose.runOnIdle { audioProgress.value = 0.95f }
        assertTrue("Outgoing must be faded out at end of crossfade", brightestInHalf(lowerHalf = false) < 0.05f)
        assertTrue("Incoming lyrics must be fully visible before promotion (never blank)", brightestInHalf(lowerHalf = true) > 0.8f)
    }
}
