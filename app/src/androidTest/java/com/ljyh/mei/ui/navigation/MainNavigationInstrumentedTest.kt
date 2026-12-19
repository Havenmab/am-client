package com.ljyh.mei.ui.navigation

import com.ljyh.mei.constants.KeepBottomBarExpandedKey
import android.os.Build
import androidx.activity.compose.setContent
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigation3.runtime.NavEntry
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.ljyh.mei.MainActivity
import com.ljyh.mei.PlayerPageHost
import com.ljyh.mei.R
import com.ljyh.mei.constants.AllowConcurrentPlaybackKey
import com.ljyh.mei.constants.DownloadsEnabledKey
import com.ljyh.mei.constants.DownloadsTabEnabledKey
import com.ljyh.mei.constants.FindMusicTabEnabledKey
import com.ljyh.mei.constants.LastSelectedTabKey
import com.ljyh.mei.constants.LibraryDefaultPageKey
import com.ljyh.mei.constants.LibraryStyle
import com.ljyh.mei.constants.LibraryStyleKey
import com.ljyh.mei.constants.LibraryTabEnabledKey
import com.ljyh.mei.constants.ListeningHistoryEnabledKey
import com.ljyh.mei.constants.ListeningHistoryTabEnabledKey
import com.ljyh.mei.ui.screen.Index
import com.ljyh.mei.ui.screen.Screen
import com.ljyh.mei.ui.screen.about.StartupUpdate
import com.ljyh.mei.ui.screen.about.StartupUpdateViewModel
import com.ljyh.mei.utils.dataStore
import io.github.neoruaa.glasmio.core.swipeBackExcluded
import io.github.neoruaa.glasmio.scaffold.GlasmioOverscrollHost
import io.github.neoruaa.glasmio.scaffold.navigation.GlasmioNavDisplay
import io.github.neoruaa.glasmio.scaffold.navigation.GlasmioNavHeaderMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.runner.RunWith
import kotlin.math.abs

/** Exercises retained navigation entries and restores every preference changed by the tests. */
@RunWith(AndroidJUnit4::class)
class MainNavigationInstrumentedTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val optionalTabs = linkedMapOf(
        Index.FindMusic to FindMusicTabEnabledKey,
        Index.Library to LibraryTabEnabledKey,
        Index.Downloads to DownloadsTabEnabledKey,
        Index.History to ListeningHistoryTabEnabledKey,
    )
    private val contentKeys = listOf(
        DownloadsEnabledKey, ListeningHistoryEnabledKey,
    )
    @Test
    fun listTitleHandoffUsesBothThresholdsAndCompactOnlyStartsVisible() {
        val showsLargeTitle = mutableStateOf(true)
        lateinit var titleProgress: State<Float>
        lateinit var listState: LazyListState
        lateinit var scope: CoroutineScope
        compose.runOnUiThread {
            compose.activity.setContent {
                listState = rememberLazyListState()
                scope = rememberCoroutineScope()
                titleProgress = rememberMeiloXTitleCollapseState(listState, showsLargeTitle.value)
                LazyColumn(state = listState) {
                    item { Box(Modifier.fillMaxWidth().height(160.dp)) }
                    items(30) { Box(Modifier.fillMaxWidth().height(56.dp)) }
                }
            }
        }
        compose.waitForIdle()
        val density = compose.activity.resources.displayMetrics.density
        fun assertProgressAt(offset: Int, expected: Float) {
            compose.runOnIdle { scope.launch { listState.scrollToItem(0, (offset * density).toInt()) } }
            compose.runOnIdle { assertEquals(expected, titleProgress.value, .001f) }
        }

        assertProgressAt(40, 0f)
        assertProgressAt(60, 1f)
        assertProgressAt(40, 1f)
        assertProgressAt(20, 0f)
        compose.runOnIdle { showsLargeTitle.value = false }
        compose.runOnIdle { assertEquals(1f, titleProgress.value, .001f) }
    }

    @Test
    fun backHistoryKeepsTapBehaviorAndPopsDirectlyToAnAncestor() = withNavigationPreferences {
        assumeTrue(SupportsNavigationBackHistory)
        openTab(Index.Home)
        openSettings()
        clickListItem(Screen.Setting.route, R.string.general_settings)
        clickListItem(Screen.GeneralSettings.route, R.string.mcp_title)
        val back = compose.onNodeWithContentDescription(text(R.string.navigation_back))
        back.performClick()
        compose.onNode(page(Screen.GeneralSettings.route), useUnmergedTree = true).assertIsDisplayed()

        clickListItem(Screen.GeneralSettings.route, R.string.mcp_title)
        back.performTouchInput { longClick() }
        val parent = hasText(text(R.string.general_settings)) and hasClickAction()
        val root = hasText(text(R.string.settings)) and hasClickAction()
        compose.waitUntil(5_000) { exists(parent) && exists(root) }
        compose.onNode(root).performClick()

        assertDestinationChrome(Screen.Setting.route, topLevel = false)
        compose.onNode(page(Screen.GeneralSettings.route), useUnmergedTree = true).assertDoesNotExist()
        compose.onNode(page(Screen.LocalMcpSettings.route), useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun centerSwipesCancelAndPopOnlyPushedPages() = withNavigationPreferences {
        openTab(Index.Home)
        openSettings()
        clickListItem(Screen.Setting.route, R.string.general_settings)
        compose.waitForIdle()
        val page = compose.onNodeWithTag("MeiloXPage:${Screen.GeneralSettings.route}", useUnmergedTree = true)
        val rtl = compose.activity.resources.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val startFraction = if (rtl) .68f else .32f
        val middleFraction = if (rtl) .38f else .62f
        val endFraction = if (rtl) .08f else .92f
        page.assertIsDisplayed()
        page.performTouchInput {
            val start = Offset(width * startFraction, height * .26f)
            val turnaround = Offset(width * middleFraction, start.y)
            down(start)
            repeat(10) { step ->
                val fraction = (step + 1) / 10f
                moveTo(Offset(start.x + (turnaround.x - start.x) * fraction, start.y), delayMillis = 20)
            }
            repeat(15) { step ->
                val fraction = (step + 1) / 15f
                moveTo(Offset(turnaround.x + (start.x - turnaround.x) * fraction, start.y), delayMillis = 20)
            }
            up()
        }
        compose.waitForIdle()
        page.assertIsDisplayed()
        val density = compose.activity.resources.displayMetrics.density
        assertEquals("A cancelled drag returns the current page to its resting frame", 0f,
            page.fetchSemanticsNode().boundsInRoot.left, density)
        page.performTouchInput {
            swipe(Offset(width * startFraction, height * .26f), Offset(width * endFraction, height * .26f), 600)
        }
        assertDestinationChrome(Screen.Setting.route, topLevel = false)
        val settingsRow = compose.onNode(hasText(text(R.string.general_settings)) and hasClickAction())
        settingsRow.performTouchInput {
            swipe(Offset(width * startFraction, center.y), Offset(width * endFraction, center.y), 600)
        }
        // Settings is a pushed page, so the same gesture pops it back to the tab root.
        assertDestinationChrome(Index.Home, topLevel = true)
        val homePage = compose.onNodeWithTag("MeiloXPage:${Index.Home.route}", useUnmergedTree = true)
        homePage.performTouchInput {
            swipe(Offset(width * startFraction, center.y), Offset(width * endFraction, center.y), 600)
        }
        // A tab root still ignores the centre swipe.
        assertDestinationChrome(Index.Home, topLevel = true)
        openSettings()
        clickListItem(Screen.Setting.route, R.string.general_settings)
        page.assertIsDisplayed()
    }

    @Test
    fun rtlCenterSwipeRespectsHorizontalExclusionsAtBothScrollBoundaries() {
        val stack = mutableStateListOf("root", "detail")
        val motion = GlasmioNavHeaderMotion("detail")
        val scroll = ScrollState(0)
        compose.runOnUiThread {
            compose.activity.setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                        GlasmioNavDisplay(
                            backStack = stack,
                            motion = motion,
                            modifier = Modifier.fillMaxSize(),
                            onBack = { stack.removeAt(stack.lastIndex) },
                        ) { key ->
                            NavEntry(key = key, contentKey = key) {
                                Column(Modifier.fillMaxSize().background(Color.White).testTag("swipe:$key")) {
                                    if (key == "detail") {
                                        Row(Modifier.fillMaxWidth().height(96.dp)
                                            .testTag("horizontal-swipe-content")
                                            .swipeBackExcluded().horizontalScroll(scroll)) {
                                            repeat(8) { Text("Item $it", Modifier.width(160.dp)) }
                                        }
                                    }
                                    Box(Modifier.fillMaxWidth().weight(1f).testTag("plain-swipe-content")) {
                                        Text(key)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
        assertTrue("The fixture contains actual horizontal scroll range", scroll.maxValue > 0)
        for (end in listOf(false, true)) {
            compose.runOnIdle {
                scroll.dispatchRawDelta(if (end) scroll.maxValue.toFloat() else -scroll.value.toFloat())
            }
            compose.onNodeWithTag("horizontal-swipe-content").performTouchInput {
                swipe(Offset(width * .75f, center.y), Offset(width * .1f, center.y), 600)
            }
            compose.waitForIdle()
            assertEquals("A horizontal surface keeps the page at either scroll boundary", listOf("root", "detail"), stack.toList())
        }
        compose.onNodeWithTag("plain-swipe-content").performTouchInput {
            swipe(Offset(width * .75f, height * .35f), Offset(width * .1f, height * .35f), 600)
        }
        compose.waitForIdle()
        assertEquals("RTL content returns with the logical back direction", listOf("root"), stack.toList())
    }

    @Test
    fun coveringThePageMidDragReleasesTheListWithoutResettingIt() {
        val visible = mutableStateOf(true)
        val transitioning = mutableStateOf(true)
        val list = LazyListState()
        compose.runOnUiThread {
            compose.activity.setContent {
                PlayerPageHost(visible, transitioning) {
                    GlasmioOverscrollHost {
                        LazyColumn(Modifier.fillMaxSize(), state = list) {
                            items(100) { Box(Modifier.fillMaxWidth().height(56.dp)) }
                        }
                    }
                }
            }
        }
        val page = compose.onRoot()
        page.performTouchInput {
            down(center)
            moveBy(Offset(0f, -height * .25f))
        }
        val position = compose.runOnIdle {
            assertTrue(list.isScrollInProgress && list.canScrollBackward && list.canScrollForward)
            visible.value = false
            transitioning.value = false
            list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset
        }
        compose.waitForIdle()
        page.performTouchInput { up() }
        compose.runOnIdle {
            assertTrue("The hidden page must release the active drag", !list.isScrollInProgress)
            visible.value = true
        }
        compose.runOnIdle { assertEquals(position, list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset) }
        page.performTouchInput { swipeUp(durationMillis = 600) }
        compose.runOnIdle { assertTrue(list.firstVisibleItemIndex > position.first) }
    }

    @Test
    fun reverseScrollingRevealsNavigationBeforeThePageReachesItsTop() = withNavigationPreferences {
        openTab(Index.Home)
        openSettings()
        setPreference(KeepBottomBarExpandedKey, false)
        compose.waitForIdle()
        // The tabs live in the top row now, so scrolling never hides and re-reveals them.
        val pageTag = "MeiloXPage:${Screen.Setting.route}"
        val list = compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(hasTestTag(pageTag)))
        val homeTab = navigationTab(Index.Home)
        list.performTouchInput { swipeUp(durationMillis = 700L) }
        val range = list.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        assertTrue("The gesture starts inside the page", range.value() > 0f)
        compose.onNode(homeTab).assertIsDisplayed()
    }


    @Test
    fun concurrentPlaybackSettingPersistsAcrossRecreation() = withNavigationPreferences {
        setPreference(AllowConcurrentPlaybackKey, false)
        openSettings()
        clickListItem(Screen.Setting.route, R.string.settings_playback)
        clickListItem(Screen.PlaySettings.route, R.string.allow_concurrent_playback)
        compose.waitUntil(5_000) {
            runBlocking(Dispatchers.IO) {
                compose.activity.dataStore.data.first()[AllowConcurrentPlaybackKey] == true
            }
        }
        compose.activityRule.scenario.recreate()
        val enabledToggle = isToggleable() and
            hasAnyAncestor(hasText(text(R.string.allow_concurrent_playback))) and
            SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On)
        compose.waitUntil(5_000) {
            compose.onAllNodes(enabledToggle).fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        compose.onNodeWithText(text(R.string.allow_concurrent_playback)).assertIsDisplayed().performClick()
        compose.waitUntil(5_000) {
            runBlocking(Dispatchers.IO) {
                compose.activity.dataStore.data.first()[AllowConcurrentPlaybackKey] == false
            }
        }
    }

    @Test
    fun primaryDestinationsRemainTopLevelAfterRecreation() = withNavigationPreferences {
        (listOf(Index.Home, Index.Radio) + optionalTabs.keys).forEach { destination ->
            openTab(Index.Home)
            showOnlyOptionalTab(destination)
            openTab(destination)
            assertDestinationChrome(destination, topLevel = true)

            // System appearance changes recreate MainActivity while keeping its navigation stack.
            compose.activityRule.scenario.recreate()

            assertDestinationChrome(destination, topLevel = true)
        }
    }

    @Test
    fun optionalTabChangesUpdateCurrentDestinationAcrossRecreation() = withNavigationPreferences {
        optionalTabs.forEach { (destination, key) ->
            showOnlyOptionalTab(destination)
            openTab(destination)
            assertDestinationChrome(destination, topLevel = true)

            setPreference(key, false)
            assertDestinationChrome(destination, topLevel = false)
            compose.activityRule.scenario.recreate()
            assertDestinationChrome(destination, topLevel = false)
            setPreference(key, true)
            assertDestinationChrome(destination, topLevel = true)
            openTab(Index.Home)
        }
    }

    @Test
    fun closingSearchRootRestoresThePreviousTabsDetailAfterRecreation() = withNavigationPreferences {
        openTab(Index.Home)
        openSettings()
        clickListItem(Screen.Setting.route, R.string.general_settings)
        val detail = compose.onNodeWithTag("MeiloXPage:${Screen.GeneralSettings.route}", useUnmergedTree = true)
        detail.assertIsDisplayed()

        compose.onNodeWithContentDescription(text(R.string.app_tab_search)).performClick()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.navigation_back)).assertDoesNotExist()

        compose.activityRule.scenario.recreate()
        compose.onNode(hasSetTextAction()).assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.cancel)).performClick()
        detail.assertIsDisplayed()
    }

    @Test
    fun tappingTabsRestoresTheirDetailStacksAndReselectionReturnsToRoot() = withNavigationPreferences {
        openTab(Index.Home)
        openSettings()
        clickListItem(Screen.Setting.route, R.string.general_settings)
        val detail = compose.onNodeWithTag("MeiloXPage:${Screen.GeneralSettings.route}", useUnmergedTree = true)
        detail.assertIsDisplayed()
        openTab(Index.Radio)
        assertDestinationChrome(Index.Radio, topLevel = true)

        compose.activityRule.scenario.recreate()
        openTab(Index.Home)
        detail.assertIsDisplayed()
        compose.onNodeWithContentDescription(text(R.string.app_tab_search)).assertIsDisplayed()

        openTab(Index.Home)
        assertDestinationChrome(Index.Home, topLevel = true)
        detail.assertDoesNotExist()
    }

    @Test
    fun settingsTitlesFollowTheirPagesWhileBackButtonRemainsShared() = withNavigationPreferences {
        openSettings()
        val settingsPage = "MeiloXPage:${Screen.Setting.route}"
        val appearancePage = "MeiloXPage:${Screen.AppearanceSettings.route}"
        val settingsTitle = "MeiloXPageTitle:${Screen.Setting.route}"
        val appearanceTitle = "MeiloXPageTitle:${Screen.AppearanceSettings.route}"
        val hasSidebar = hasDescription(R.string.show_sidebar)
        if (hasSidebar) {
            compose.onNodeWithTag(settingsTitle, useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithContentDescription(text(R.string.show_sidebar)).performClick()
        }
        compose.waitUntil(10_000) { exists(hasTestTag(settingsTitle), unmerged = true) }
        compose.onNode(hasScrollToNodeAction() and hasAnyAncestor(hasTestTag(settingsPage)))
            .performScrollToNode(hasText(text(R.string.settings_appearance)))

        val density = compose.activity.resources.displayMetrics.density
        fun pageAndTitleX(page: String, title: String): Float {
            compose.onNodeWithTag(title, useUnmergedTree = true)
                .assert(hasAnyAncestor(hasTestTag(page)))
            val pageX = compose.onNodeWithTag(page, useUnmergedTree = true)
                .fetchSemanticsNode().positionInRoot.x
            val titleX = compose.onNodeWithTag(title, useUnmergedTree = true)
                .fetchSemanticsNode().positionInRoot.x
            assertEquals("The title must use its own page transform", pageX, titleX, density)
            return pageX
        }

        compose.mainClock.autoAdvance = false
        try {
            compose.onNodeWithText(text(R.string.settings_appearance))
                .performSemanticsAction(SemanticsActions.OnClick) { it() }
            compose.mainClock.advanceTimeBy(96)
            pageAndTitleX(settingsPage, settingsTitle)
            val incomingX = pageAndTitleX(appearancePage, appearanceTitle)
            val sharedBack = compose.onNodeWithContentDescription(text(R.string.navigation_back))
            sharedBack.assert(!hasAnyAncestor(hasTestTag(settingsPage)))
                .assert(!hasAnyAncestor(hasTestTag(appearancePage)))
            val backX = sharedBack.fetchSemanticsNode().boundsInRoot.center.x

            compose.mainClock.advanceTimeBy(96)
            pageAndTitleX(settingsPage, settingsTitle)
            val nextIncomingX = pageAndTitleX(appearancePage, appearanceTitle)
            assertTrue("The incoming page must still be moving", abs(incomingX - nextIncomingX) > 4f * density)
            assertEquals(
                "The shared back button must retain its screen anchor while its appearance scales",
                backX,
                sharedBack.fetchSemanticsNode().boundsInRoot.center.x,
                density,
            )
        } finally {
            compose.mainClock.autoAdvance = true
        }
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription(text(R.string.navigation_back)).assertCountEquals(1)
        compose.onNodeWithTag(appearanceTitle, useUnmergedTree = true)
            .assert(hasAnyAncestor(hasTestTag(appearancePage)))

        compose.onNodeWithContentDescription(text(R.string.navigation_back)).performClick()
        compose.waitUntil(10_000) { exists(hasTestTag(settingsTitle), unmerged = true) }
        if (hasSidebar) compose.onNodeWithContentDescription(text(R.string.hide_sidebar)).performClick()
        // Settings is a pushed page now, so the shared back button stays on screen.
        assertDestinationChrome(Screen.Setting.route, topLevel = false)
        compose.waitForIdle()
        compose.onAllNodesWithContentDescription(text(R.string.navigation_back)).assertCountEquals(1)
        // One more back leaves the pushed settings page for the tab root, where the shared back
        // button disappears again.
        compose.onNodeWithContentDescription(text(R.string.navigation_back)).performClick()
        assertDestinationChrome(Index.Home, topLevel = true)
        compose.onAllNodesWithContentDescription(text(R.string.navigation_back)).assertCountEquals(0)
    }

    private fun withNavigationPreferences(block: () -> Unit) {
        val dataStore = compose.activity.dataStore
        val original = runBlocking(Dispatchers.IO) { dataStore.data.first() }
        val booleanKeys = optionalTabs.values + contentKeys + AllowConcurrentPlaybackKey
        try {
            runBlocking(Dispatchers.IO) {
                dataStore.edit { preferences ->
                    contentKeys.forEach { preferences[it] = true }
                    preferences[LibraryStyleKey] = LibraryStyle.Default.name
                    preferences[LibraryDefaultPageKey] = ""
                }
            }
            showOnlyOptionalTab(null)
            openTab(Index.Home)
            assertDestinationChrome(Index.Home, topLevel = true)
            block()
        } finally {
            runBlocking(Dispatchers.IO) {
                dataStore.edit { preferences ->
                    booleanKeys.forEach { preferences.restore(it, original) }
                    preferences.restore(LibraryStyleKey, original)
                    preferences.restore(LibraryDefaultPageKey, original)
                    preferences.restore(LastSelectedTabKey, original)
                }
            }
        }
    }

    private fun showOnlyOptionalTab(destination: Index?) {
        runBlocking(Dispatchers.IO) {
            compose.activity.dataStore.edit { preferences ->
                optionalTabs.forEach { (tab, key) -> preferences[key] = tab == destination }
            }
        }
        compose.waitUntil(timeoutMillis = 10_000) {
            exists(navigationTab(Index.Home)) && optionalTabs.keys.all { tab ->
                exists(navigationTab(tab)) == (tab == destination)
            }
        }
    }

    private fun openTab(destination: Index) {
        compose.onNode(navigationTab(destination)).performClick()
        compose.waitForIdle()
    }

    /** Settings is no longer a tab: the account icon in the tab's title bar pushes it. */
    private fun openSettings() {
        val account = hasContentDescription(text(R.string.settings_account)) and hasClickAction()
        compose.waitUntil(timeoutMillis = 10_000) { exists(account) }
        compose.onNode(account).performClick()
        compose.waitForIdle()
    }

    private fun clickListItem(route: String, resource: Int) {
        val list = hasScrollToNodeAction() and hasAnyAncestor(page(route)) and
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange)
        val row = hasText(text(resource)) and hasClickAction()
        compose.waitUntil(20_000) {
            if (!exists(list)) false
            else try {
                compose.onNode(list).performScrollToNode(row)
                true
            } catch (_: AssertionError) {
                // Source-backed lists can publish their rows after the page itself is mounted.
                false
            }
        }
        compose.onNode(row and hasAnyAncestor(page(route))).performSemanticsAction(SemanticsActions.OnClick) { it() }
    }

    private fun navigationTab(destination: Index) = hasContentDescription(text(destination.labelRes)) and
        SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Tab)

    private fun page(route: String) = SemanticsMatcher("Page for route $route") {
        it.config.getOrNull(SemanticsProperties.TestTag)?.substringBefore('?') == "MeiloXPage:$route"
    }

    private fun exists(matcher: SemanticsMatcher, unmerged: Boolean = false) =
        compose.onAllNodes(matcher, useUnmergedTree = unmerged)
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private fun assertDestinationChrome(destination: Index, topLevel: Boolean) =
        assertDestinationChrome(destination.route, topLevel)

    private fun assertDestinationChrome(route: String, topLevel: Boolean) {
        val entry = page(route)
        val back = hasContentDescription(text(R.string.navigation_back)) and hasClickAction()
        val search = hasContentDescription(text(R.string.app_tab_search)) and hasClickAction()
        compose.waitUntil(timeoutMillis = 10_000) {
            exists(entry, unmerged = true) && exists(search) && exists(back) == !topLevel
        }
        compose.onNode(entry, useUnmergedTree = true).assertIsDisplayed()
        compose.onNode(search).assertIsDisplayed()
        if (topLevel) compose.onNode(back).assertDoesNotExist()
        else compose.onNode(back).assertIsDisplayed()
    }

    private fun setPreference(key: Preferences.Key<Boolean>, enabled: Boolean) = runBlocking<Unit>(Dispatchers.IO) {
        compose.activity.dataStore.edit { it[key] = enabled }
    }

    private fun hasDescription(resource: Int) = compose.onAllNodesWithContentDescription(text(resource))
        .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()

    private fun text(resource: Int) = compose.activity.getString(resource)

    private fun <T> MutablePreferences.restore(key: Preferences.Key<T>, original: Preferences) {
        original[key]?.let { this[key] = it } ?: remove(key)
    }
}
