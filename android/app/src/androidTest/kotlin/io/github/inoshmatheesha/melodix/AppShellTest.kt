package io.github.inoshmatheesha.melodix

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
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
    fun likedSongsTileOpensLiked() {
        compose.onNodeWithTag("home_liked").performClick()
        compose.onNodeWithTag("screen_liked").assertIsDisplayed()
    }
}
