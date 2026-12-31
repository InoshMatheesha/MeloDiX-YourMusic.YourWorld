package io.github.inoshmatheesha.melodix

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Checks the app shell, laid out like the old Melodix: search pill at the top,
 * tab bar Home / Playlists / Queue / Wrapped / More, and the More sheet.
 */
@RunWith(AndroidJUnit4::class)
class AppShellTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun startsOnHome() {
        compose.onNodeWithTag("screen_home").assertIsDisplayed()
        compose.onNodeWithTag("tab_home").assertIsSelected()
        compose.onNodeWithTag("search_bar").assertIsDisplayed()
    }

    @Test
    fun tabsSwitchPages() {
        compose.onNodeWithTag("tab_playlists").performClick()
        compose.onNodeWithTag("screen_playlists").assertIsDisplayed()
        compose.onNodeWithTag("tab_playlists").assertIsSelected()

        compose.onNodeWithTag("tab_queue").performClick()
        compose.onNodeWithTag("screen_queue").assertIsDisplayed()

        compose.onNodeWithTag("tab_wrapped").performClick()
        compose.onNodeWithTag("screen_wrapped").assertIsDisplayed()

        compose.onNodeWithTag("tab_home").performClick()
        compose.onNodeWithTag("screen_home").assertIsDisplayed()
    }

    @Test
    fun tappingHomeFadesLikeTheOtherTabs() {
        compose.onNodeWithTag("tab_playlists").performClick()
        compose.onNodeWithTag("screen_playlists").assertIsDisplayed()

        val slid = homeSlidWhile { compose.onNodeWithTag("tab_home").performClick() }
        compose.onNodeWithTag("screen_home").assertIsDisplayed()
        assertTrue("Home came in from $slid of its width to the left", slid < 0.02f)
    }

    @Test
    fun backStillSlidesHomeIn() {
        compose.onNodeWithTag("tab_playlists").performClick()
        compose.onNodeWithTag("screen_playlists").assertIsDisplayed()

        val slid = homeSlidWhile {
            compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        }
        compose.onNodeWithTag("screen_home").assertIsDisplayed()
        assertTrue("Home only came from $slid of its width to the left", slid > 0.1f)
    }

    /** Plays the change frame by frame; how far left of its place Home was at most, as a part of the screen's width. */
    private fun homeSlidWhile(change: () -> Unit): Float {
        val width = compose.activity.window.decorView.width
        var furthest = 0f
        compose.mainClock.autoAdvance = false
        try {
            change()
            repeat(60) {
                compose.mainClock.advanceTimeByFrame()
                compose.onAllNodesWithTag("screen_home").fetchSemanticsNodes(atLeastOneRootRequired = false)
                    .forEach { furthest = maxOf(furthest, -it.positionInRoot.x / width) }
            }
        } finally {
            compose.mainClock.autoAdvance = true
        }
        return furthest
    }

    @Test
    fun searchPillOpensSearchWithKeyboardFocus() {
        compose.onNodeWithTag("search_bar").performClick()
        compose.onNodeWithTag("screen_search").assertIsDisplayed()
        compose.onNodeWithTag("search_field").assertIsFocused()
    }

    @Test
    fun moreSheetOpensPagesNotInTheBar() {
        compose.onNodeWithTag("tab_more").performClick()
        compose.onNodeWithTag("more_sheet").assertIsDisplayed()

        compose.onNodeWithTag("more_settings").performClick()
        compose.onNodeWithTag("screen_settings").assertIsDisplayed()
        // A page from the More sheet highlights More.
        compose.onNodeWithTag("tab_more").assertIsSelected()

        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.onNodeWithTag("screen_home").assertIsDisplayed()
    }

    @Test
    fun crossfadeIsSetByDraggingThePicture() {
        compose.onNodeWithTag("tab_more").performClick()
        compose.onNodeWithTag("more_settings").performClick()
        // Down to the last row, so the picture is clear of the tab bar.
        compose.onNodeWithTag("screen_settings").performScrollToNode(hasTestTag("settings_updates"))
        val picture = compose.onNodeWithTag("settings_crossfade")
        val before = picture.seconds()
        try {
            // A tap at the far left is Off, a drag to the far right the longest overlap.
            picture.performTouchInput { click(percentOffset(0.05f, 0.5f)) }
            assertEquals(0f, picture.seconds(), 0f)
            picture.performTouchInput { swipe(percentOffset(0.15f, 0.5f), percentOffset(0.97f, 0.5f), durationMillis = 400) }
            assertEquals(12f, picture.seconds(), 0f)
            // Up and down scrolls the page and leaves it alone.
            picture.performTouchInput { swipe(percentOffset(0.4f, 0.9f), percentOffset(0.4f, -1f), durationMillis = 300) }
            assertEquals(12f, picture.seconds(), 0f)
        } finally {
            picture.performSemanticsAction(SemanticsActions.SetProgress) { it(before) }
        }
        assertEquals(before, picture.seconds(), 0f)
    }

    private fun SemanticsNodeInteraction.seconds(): Float =
        fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current

    @Test
    fun likedSongsTileOpensLiked() {
        compose.onNodeWithTag("home_liked").performClick()
        compose.onNodeWithTag("screen_liked").assertIsDisplayed()
    }
}
