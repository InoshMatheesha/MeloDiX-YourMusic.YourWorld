package io.github.inoshmatheesha.melodix.core.data.lyrics

import io.github.inoshmatheesha.melodix.core.data.db.LyricsEntity
import io.github.inoshmatheesha.melodix.core.data.lyrics.LyricsRepository.Companion.toLyrics
import io.github.inoshmatheesha.melodix.core.model.LyricLine
import io.github.inoshmatheesha.melodix.core.model.Lyrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {

    @Test
    fun readsTimesWithAnyNumberOfDecimals() {
        val lines = LrcParser.parse(
            """
            [ar: Someone]
            [00:01]One
            [00:02.5]Two
            [00:03.25]Three
            [01:04.125]Four
            """.trimIndent(),
        )
        assertEquals(
            listOf(LyricLine(1_000, "One"), LyricLine(2_500, "Two"), LyricLine(3_250, "Three"), LyricLine(64_125, "Four")),
            lines,
        )
    }

    @Test
    fun aLineWithTwoTimesIsSungTwiceAndAllAreSorted() {
        val lines = LrcParser.parse("[00:20.00][00:05.00]Chorus\n[00:10.00]Verse")
        assertEquals(listOf(5_000L, 10_000L, 20_000L), lines.map { it.timeMs })
        assertEquals(listOf("Chorus", "Verse", "Chorus"), lines.map { it.text })
    }

    @Test
    fun offsetMovesEveryLineAndWordTimesAreDropped() {
        val lines = LrcParser.parse("[offset:+500]\n[00:02.00]<00:02.00>Hello <00:02.50>world")
        assertEquals(listOf(LyricLine(1_500, "Hello world")), lines)
    }

    @Test
    fun breaksStayButNotAtTheStart() {
        val lines = LrcParser.parse("[00:00.00]\n[00:03.00]Sing\n[00:06.00]\n[00:09.00]Again")
        assertEquals(listOf("Sing", "", "Again"), lines.map { it.text })
    }

    @Test
    fun keepsEveryScript() {
        val lines = LrcParser.parse("[00:01.00]මගේ ආදරේ")
        assertEquals("මගේ ආදරේ", lines.single().text)
    }

    @Test
    fun activeLineIsTheLastThatStarted() {
        val lines = listOf(LyricLine(1_000, "a"), LyricLine(5_000, "b"), LyricLine(9_000, "c"))
        assertEquals(-1, LrcParser.activeIndex(lines, 500))
        assertEquals(0, LrcParser.activeIndex(lines, 1_000))
        assertEquals(1, LrcParser.activeIndex(lines, 8_999))
        assertEquals(2, LrcParser.activeIndex(lines, 60_000))
        assertEquals(-1, LrcParser.activeIndex(emptyList(), 1_000))
    }

    @Test
    fun savedRowsBecomeLyrics() {
        fun row(synced: String? = null, plain: String? = null, instrumental: Boolean = false) =
            LyricsEntity("yt:1", synced, plain, instrumental, 0).toLyrics()
        assertTrue(row(synced = "[00:01.00]Hi") is Lyrics.Synced)
        assertEquals(Lyrics.Plain(listOf("Hi", "", "There")), row(plain = "\nHi\n\nThere\n"))
        // Synced text with no words: fall back to the plain words.
        assertEquals(Lyrics.Plain(listOf("Words")), row(synced = "[00:01.00]", plain = "Words"))
        assertEquals(Lyrics.Instrumental, row(instrumental = true))
        assertEquals(Lyrics.None, row())
    }
}
