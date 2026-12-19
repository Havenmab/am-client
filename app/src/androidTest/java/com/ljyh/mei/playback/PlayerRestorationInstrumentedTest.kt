package com.ljyh.mei.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.graphics.Bitmap
import android.net.Uri
import android.os.IBinder
import android.view.WindowInsets
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.Lifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ljyh.mei.MainActivity
import com.ljyh.mei.R
import com.ljyh.mei.constants.AllowConcurrentPlaybackKey
import com.ljyh.mei.data.model.room.Song
import com.ljyh.mei.data.model.room.SourceType
import com.ljyh.mei.data.model.toMediaItem
import com.ljyh.mei.data.model.toMediaMetadata
import com.ljyh.mei.utils.dataStore
import com.ljyh.mei.utils.get
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.ClassRule
import org.junit.Rule
import org.junit.rules.TestRule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement

/** Real playback and UI checks restricted to an explicitly opted-in, isolated application. */
@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(AndroidJUnit4::class)
class PlayerRestorationInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private lateinit var service: MusicService
    private lateinit var item: MediaItem
    private var connection: ServiceConnection? = null
    private var silence: File? = null

    @Before
    fun prepareIsolatedPausedPlayback() {
        val connected = CountDownLatch(1)
        val reference = AtomicReference<MusicService?>()
        val binding = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                reference.set((binder as? MusicService.MusicBinder)?.service)
                connected.countDown()
            }

            override fun onServiceDisconnected(name: ComponentName?) = Unit
        }
        assertTrue(context.bindService(Intent(context, MusicService::class.java), binding, Context.BIND_AUTO_CREATE))
        connection = binding
        assertTrue("The real music service must bind", connected.await(10, TimeUnit.SECONDS))
        service = checkNotNull(reference.get())

        val dataSize = 30 * 16_000
        val file = File.createTempFile("issue62-", ".wav", context.cacheDir)
        silence = file
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            .put("RIFF".toByteArray()).putInt(dataSize + 36).put("WAVEfmt ".toByteArray())
            .putInt(16).putShort(1).putShort(1).putInt(8_000).putInt(16_000)
            .putShort(2).putShort(16).put("data".toByteArray()).putInt(dataSize).array()
        file.writeBytes(header + ByteArray(dataSize))
        val song = Song(
            id = FIXTURE_ID, title = TITLE, artist = listOf("Local regression fixture"),
            album = "Playback restoration", cover = "", duration = 30_000,
            path = file.absolutePath, sourceType = SourceType.LOCAL,
        )
        runBlocking(Dispatchers.IO) { service.songRepository.insertSong(song) }
        item = song.toMediaMetadata().toMediaItem()
        onMain {
            service.queueTitle = "Issue 62 restoration"
            service.player.repeatMode = Player.REPEAT_MODE_OFF
            service.player.shuffleModeEnabled = false
            service.player.playWhenReady = false
            service.player.setMediaItem(item, 2_000)
            service.player.prepare()
        }
        awaitReady()
        assertMiniPlayer()
    }

    @After
    fun removeOnlyTheIsolatedFixture() {
        compose.mainClock.autoAdvance = true
        val keepFixture = ::service.isInitialized &&
            InstrumentationRegistry.getArguments().getString("keepRestorationFixture") == "true"
        try {
            if (::service.isInitialized) {
                onMain {
                    service.player.pause()
                    if (!keepFixture) service.player.clearMediaItems()
                }
                if (keepFixture) {
                    val persistence = PlaybackPersistence(context)
                    val snapshot = onMain { persistence.capture(service.player, service.queueTitle) }
                    runBlocking(Dispatchers.IO) { persistence.save(snapshot) }
                } else {
                    runBlocking(Dispatchers.IO) { service.songRepository.deleteById(FIXTURE_ID) }
                }
            }
        } finally {
            connection?.let(context::unbindService)
            if (!keepFixture) silence?.delete()
        }
    }

    @Test
    fun bufferingCanBePausedAndRecoversAcrossPlayerSizes() {
        val allowRead = CountDownLatch(1)
        val fileUri = Uri.fromFile(checkNotNull(silence))
        val dataSource = ResolvingDataSource.Factory(FileDataSource.Factory()) { request ->
            if (!allowRead.await(60, TimeUnit.SECONDS)) throw IOException("Timed out waiting for playback to resume")
            request.withUri(fileUri)
        }
        val source = ProgressiveMediaSource.Factory(dataSource).createMediaSource(item)
        val buffering = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.player_buffering))
        val pause = hasContentDescription(context.getString(R.string.player_pause))
        val mini = hasTestTag("MeiloXMiniPlayerSurface") or hasTestTag("MeiloXLandscapeMiniPlayer")
        val player = service.player
        val originalVolume = onMain { player.volume }
        val handlesFocus = !context.dataStore.get(AllowConcurrentPlaybackKey, false)
        try {
            onMain {
                player.setHandleAudioFocus(false)
                player.volume = 0f
                player.activeDeck.setMediaSource(source)
                player.prepare()
                player.play()
            }
            compose.waitUntil(10_000) { onMain { player.playbackState == Player.STATE_BUFFERING && player.playWhenReady } }
            compose.onNode(pause and buffering).assertIsDisplayed()
            saveScreenshot("buffering-mini-player.png")

            compose.onNode(pause and buffering).performClick()
            compose.waitUntil(5_000) { onMain { !player.playWhenReady && player.playbackState == Player.STATE_BUFFERING } }
            compose.onNode(buffering).assertDoesNotExist()
            compose.onNodeWithContentDescription(context.getString(R.string.player_play)).performClick()
            compose.onNode(pause and buffering).assertIsDisplayed()

            compose.onNodeWithText(TITLE).performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodes(mini).fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodes(pause and buffering).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(pause and buffering).assertIsDisplayed()
            saveScreenshot("buffering-full-player.png")

            allowRead.countDown()
            awaitReady()
            compose.waitUntil(5_000) { onMain { player.isPlaying } }
            compose.onNode(buffering).assertDoesNotExist()
            compose.onNode(pause).assertIsDisplayed()
            onMain { compose.activity.onBackPressedDispatcher.onBackPressed() }
            compose.waitUntil(10_000) { compose.onAllNodes(mini).fetchSemanticsNodes().isNotEmpty() }
            compose.onNode(pause).assertIsDisplayed()
        } finally {
            allowRead.countDown()
            onMain {
                player.pause()
                player.setHandleAudioFocus(handlesFocus)
                player.volume = originalVolume
            }
        }
    }

    @Test
    fun openingPlayerFromSearchDismissesKeyboardAndPreservesQuery() {
        val query = "Unsubmitted playback query"
        val searchInput = compose.onNode(hasSetTextAction())
        fun awaitKeyboard(visible: Boolean) {
            compose.waitUntil(5_000) {
                onMain {
                    compose.activity.window.decorView.rootWindowInsets
                        ?.isVisible(WindowInsets.Type.ime()) == visible
                }
            }
        }

        compose.onNodeWithContentDescription(context.getString(R.string.app_tab_search)).performClick()
        searchInput.performTextInput(query)
        searchInput.assertIsFocused()
        awaitKeyboard(true)

        compose.onNodeWithText(TITLE).performClick()

        awaitKeyboard(false)
        searchInput.assertIsNotFocused()
        onMain { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        searchInput.assertIsDisplayed().assertIsNotFocused().assertTextEquals(query)
        awaitKeyboard(false)
        // Editing remains available when the user explicitly focuses search again.
        searchInput.performClick().assertIsFocused()
        awaitKeyboard(true)
    }

    @Test
    fun landscapePlayerRestoresStatusBarAfterCollapseRotationAndBackgroundReturn() {
        val originalOrientation = onMain { compose.activity.requestedOrientation }
        fun rotate(orientation: Int, configuration: Int) {
            onMain { compose.activity.requestedOrientation = orientation }
            compose.waitUntil(10_000) {
                onMain { compose.activity.resources.configuration.orientation == configuration }
            }
        }
        fun awaitStatusBar(visible: Boolean) {
            compose.waitUntil(10_000) {
                onMain {
                    compose.activity.window.decorView.rootWindowInsets
                        ?.isVisible(WindowInsets.Type.statusBars()) == visible
                }
            }
        }
        try {
            rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
            awaitStatusBar(true)
            compose.onNodeWithText(TITLE).performClick()
            compose.waitForIdle()
            awaitStatusBar(true)

            rotate(ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE, Configuration.ORIENTATION_LANDSCAPE)
            awaitStatusBar(false)
            onMain {
                assertFalse(service.player.playWhenReady)
                assertTrue(compose.activity.window.decorView.rootWindowInsets
                    .isVisible(WindowInsets.Type.navigationBars()))
            }
            saveScreenshot("issue66-landscape-player.png", contentOnly = true)

            onMain { compose.activity.onBackPressedDispatcher.onBackPressed() }
            awaitStatusBar(true)
            assertMiniPlayer()
            saveScreenshot("issue66-landscape-collapsed.png", contentOnly = true)

            compose.onNodeWithText(TITLE).performClick()
            awaitStatusBar(false)
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            awaitStatusBar(false)

            rotate(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, Configuration.ORIENTATION_PORTRAIT)
            awaitStatusBar(true)
            onMain { compose.activity.onBackPressedDispatcher.onBackPressed() }
            assertMiniPlayer()
        } finally {
            onMain { compose.activity.requestedOrientation = originalOrientation }
        }
    }

    @Test
    fun restoredQueueReappearsDuringAndAfterDismissalAndCanResumeFromTheMiniPlayer() {
        for (restoreDelayMs in listOf(0L, 64L, 1_200L)) {
            compose.mainClock.autoAdvance = false
            val emptyTimeline = CountDownLatch(1)
            val restoredTimeline = CountDownLatch(1)
            val listener = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (events.contains(Player.EVENT_TIMELINE_CHANGED)) {
                        if (player.currentMediaItem == null) emptyTimeline.countDown()
                        else restoredTimeline.countDown()
                    }
                }
            }
            try {
                onMain {
                    service.player.addListener(listener)
                    service.player.clearMediaItems()
                }
                // Drain the real player event without allowing Compose to finish the animation.
                assertTrue("Clearing the queue must publish its timeline", emptyTimeline.await(10, TimeUnit.SECONDS))
                if (restoreDelayMs > 0) compose.mainClock.advanceTimeBy(restoreDelayMs)
                onMain {
                    assertEquals(null, service.player.currentMediaItem)
                    service.player.setMediaItem(item, 2_000)
                    service.player.prepare()
                }
                assertTrue("Restoration must publish before animation resumes", restoredTimeline.await(10, TimeUnit.SECONDS))
                compose.mainClock.advanceTimeBy(2_000)
            } finally {
                onMain { service.player.removeListener(listener) }
                compose.mainClock.autoAdvance = true
            }
            awaitReady()
            assertMiniPlayer()
            onMain {
                assertEquals(item.mediaId, service.player.currentMediaItem?.mediaId)
                assertFalse(service.player.playWhenReady)
            }
        }
        resumeAndPauseThroughUi()
        saveScreenshot("issue62-restored-mini-player.png")
    }

    @Test
    fun restoredFirstTrackShowsArtworkWithoutSkipping() {
        val cover = File.createTempFile("restored-artwork-", ".png", context.cacheDir)
        try {
            val bitmap = Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(android.graphics.Color.BLUE)
            cover.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            bitmap.recycle()

            val persistence = PlaybackPersistence(context)
            val snapshot = onMain { persistence.capture(service.player, service.queueTitle) }
            val savedTrack = snapshot.items.single().copy(artworkUri = Uri.fromFile(cover).toString())
            val restoredTrack = persistence.restoreItems(snapshot.copy(items = listOf(savedTrack))).single()
            onMain { service.player.clearMediaItems() }
            compose.activityRule.scenario.recreate()
            onMain {
                service.player.setMediaItem(restoredTrack, snapshot.positionMs)
                service.player.prepare()
            }

            val artwork = hasTestTag("MeiloXMiniPlayerArtwork") or hasTestTag("LandscapeMiniArtwork")
            compose.waitUntil(10_000) {
                compose.onAllNodes(artwork, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNode(artwork, useUnmergedTree = true).assertIsDisplayed()
            assertEquals(restoredTrack.mediaId, onMain { service.player.currentMediaItem?.mediaId })
        } finally {
            cover.delete()
        }
    }

    @Test
    fun pausedPlaybackSurvivesBackgroundReturnAndActivityRecreation() {
        val originalPosition = onMain { service.player.currentPosition }
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertMiniPlayer()
        compose.activityRule.scenario.recreate()
        assertMiniPlayer()
        onMain {
            assertEquals(item.mediaId, service.player.currentMediaItem?.mediaId)
            assertEquals(originalPosition, service.player.currentPosition)
            assertFalse(service.player.playWhenReady)
        }
        resumeAndPauseThroughUi()
        saveScreenshot("issue62-recreated-mini-player.png")
    }

    private fun awaitReady() {
        compose.waitUntil(10_000) {
            onMain { service.player.playbackState == Player.STATE_READY && service.player.playerError == null }
        }
    }

    private fun assertMiniPlayer() {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(TITLE).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(TITLE).assertIsDisplayed()
        compose.onNodeWithContentDescription(context.getString(R.string.player_play)).assertIsDisplayed()
    }

    private fun resumeAndPauseThroughUi() {
        val before = onMain { service.player.currentPosition }
        compose.onNodeWithContentDescription(context.getString(R.string.player_play)).performClick()
        compose.waitUntil(10_000) {
            onMain { service.player.isPlaying && service.player.currentPosition > before + 200 }
        }
        compose.onNodeWithContentDescription(context.getString(R.string.player_pause))
            .assertIsDisplayed().performClick()
        compose.waitUntil(5_000) { onMain { !service.player.playWhenReady } }
        assertMiniPlayer()
    }

    private fun saveScreenshot(name: String, contentOnly: Boolean = false) {
        val bitmap = if (contentOnly) compose.onRoot().captureToImage().asAndroidBitmap()
        else checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        try {
            File(context.getExternalFilesDir(null), name).outputStream().use {
                assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun <T> onMain(block: () -> T): T {
        val result = AtomicReference<T>()
        instrumentation.runOnMainSync { result.set(block()) }
        return result.get()
    }

    companion object {
        // 先于 Activity 规则判定 opt-in：不满足时整个类直接跳过，不会在别的包上启动 MainActivity。
        @JvmField @ClassRule val optIn = OptInRule()

        private const val FIXTURE_ID = "local_620001"
        private const val TITLE = "Issue 62 recovery"
    }
}

class OptInRule : TestRule {
    override fun apply(base: Statement, description: Description): Statement = object : Statement() {
        override fun evaluate() {
            assumeTrue(InstrumentationRegistry.getArguments().getString("issue62Restoration") == "true")
            assumeTrue(
                InstrumentationRegistry.getInstrumentation().targetContext.packageName == "com.neoruaa.meilox.issue62"
            )
            base.evaluate()
        }
    }
}
