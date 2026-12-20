package io.github.inoshmatheesha.melodix.core.data.update

import org.junit.Assert.assertEquals
import org.junit.Test

/** How a release's notes become the short list on the Updates page. */
class ReleaseHighlightsTest {

    @Test
    fun onePointBecomesItsBoldLeadUnderItsHeading() {
        val notes = """
            ## Melodix for Android 3.1.2

            ### Improved
            - **Going back slides like an iPhone.** Going back from a page now slides it away.

            ### Fixed
            - **The update notice on Home shows new versions sooner.** It now looks every few hours.

            ### Install
            Already on Melodix 3? Open **Settings → Updates**.
            - APK SHA-256: `078cfe1a`
        """.trimIndent()
        assertEquals(
            listOf(
                ReleaseChange(ChangeKind.Improved, "Going back slides like an iPhone"),
                ReleaseChange(ChangeKind.Fixed, "The update notice on Home shows new versions sooner"),
            ),
            ReleaseHighlights.from(notes),
        )
    }

    @Test
    fun aPointWithoutBoldKeepsItsFirstSentence() {
        val notes = "### New\n- Lyrics scroll with the song. They also glow.\n* Shows `code` and [links](https://x.y)"
        assertEquals(
            listOf(
                ReleaseChange(ChangeKind.New, "Lyrics scroll with the song"),
                ReleaseChange(ChangeKind.New, "Shows code and links"),
            ),
            ReleaseHighlights.from(notes),
        )
    }

    @Test
    fun headingsPickTheKind() {
        assertEquals(ChangeKind.Fixed, ReleaseHighlights.kindOf("Bug fixes"))
        assertEquals(ChangeKind.Faster, ReleaseHighlights.kindOf("Faster"))
        assertEquals(ChangeKind.Improved, ReleaseHighlights.kindOf("Polish"))
        assertEquals(ChangeKind.New, ReleaseHighlights.kindOf("What's new"))
    }

    @Test
    fun notesWithoutPointsStillSaySomething() {
        assertEquals(
            listOf(ReleaseChange(ChangeKind.Improved, "Bug fixes and improvements")),
            ReleaseHighlights.from("Just a paragraph.\n\n---\n- sha: abc"),
        )
    }

    @Test
    fun theReleaseDateIsRead() {
        assertEquals(1_766_132_066_000L, GitHubReleases.epochMs("2025-12-19T08:14:26Z"))
        assertEquals(0L, GitHubReleases.epochMs(null))
        assertEquals(0L, GitHubReleases.epochMs("soon"))
    }
}
