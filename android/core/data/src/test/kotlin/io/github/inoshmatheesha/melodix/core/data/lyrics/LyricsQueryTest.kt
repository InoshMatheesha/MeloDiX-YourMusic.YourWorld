package io.github.inoshmatheesha.melodix.core.data.lyrics

import org.junit.Assert.assertEquals
import org.junit.Test

class LyricsQueryTest {

    @Test
    fun dropsUploadWordsAndTheArtistPrefix() {
        assertEquals("Get Lucky", LyricsQuery.title("Daft Punk - Get Lucky (Official Audio) ft. Pharrell Williams", "Daft Punk"))
        assertEquals("Numb", LyricsQuery.title("Numb [Official Music Video] [4K UPGRADE]", "Linkin Park"))
        assertEquals("Starboy", LyricsQuery.title("Starboy (feat. Daft Punk)", "The Weeknd"))
    }

    @Test
    fun keepsWhatIsPartOfTheSong() {
        assertEquals("KALYANI (Remix)", LyricsQuery.title("KALYANI (Remix)", "ARJN"))
        // "Song - Live" is not "Artist - Song".
        assertEquals("Yellow - Live", LyricsQuery.title("Yellow - Live", "Coldplay"))
        assertEquals("KALYANI", LyricsQuery.bareTitle("KALYANI (Remix)", "ARJN"))
    }

    @Test
    fun keepsSinhalaAndTakesTheFirstPartOfBarTitles() {
        assertEquals("බෝ මල්", LyricsQuery.title("බෝ මල් | Janana | Official Music Video", "JANANA"))
        assertEquals("Mandaaram Handaa", LyricsQuery.title("Channuka - Mandaaram Handaa (Official Lyric Video)", "Channuka"))
    }

    @Test
    fun cleansArtists() {
        assertEquals("Coldplay", LyricsQuery.artist("Coldplay - Topic"))
        assertEquals("Linkin Park", LyricsQuery.artist("Linkin Park VEVO"))
    }
}
