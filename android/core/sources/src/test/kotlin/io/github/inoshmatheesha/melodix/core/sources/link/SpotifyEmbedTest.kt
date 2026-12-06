package io.github.inoshmatheesha.melodix.core.sources.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SpotifyEmbedTest {

    /** A cut-down copy of the public page's data. */
    private val page = """
        <html><body><div id="__next"></div>
        <script id="__NEXT_DATA__" type="application/json">{"props":{"pageProps":{"state":{"data":{"entity":{
          "type":"playlist","name":"Today’s Top Hits","title":"Today’s Top Hits",
          "coverArt":{"sources":[{"url":"https://image-cdn/cover.jpg","width":300}]},
          "trackList":[
            {"uri":"spotify:track:1","title":"DtMF","subtitle":"Bad Bunny","duration":237117},
            {"uri":"spotify:track:2","title":"Flower In A Hurricane","subtitle":"Justice, Tame Impala, SZA","duration":224877},
            {"uri":"spotify:track:3","title":"","subtitle":"Nobody","duration":1000}
          ]}},"settings":{"session":{"accessToken":"secret"}}}}}}</script>
        </body></html>
    """.trimIndent()

    @Test
    fun readsNameCoverAndSongs() {
        val parsed = SpotifyEmbed.parse(page)!!
        assertEquals("Today’s Top Hits", parsed.name)
        assertEquals("https://image-cdn/cover.jpg", parsed.coverUrl)
        assertEquals(2, parsed.songs.size)
        assertEquals(WantedSong("DtMF", listOf("Bad Bunny"), 237_117), parsed.songs[0])
        assertEquals(listOf("Justice", "Tame Impala", "SZA"), parsed.songs[1].artists)
    }

    @Test
    fun aPageWithoutPlaylistDataIsNothing() {
        assertNull(SpotifyEmbed.parse("<html><body>This playlist is private</body></html>"))
        assertNull(SpotifyEmbed.parse("""<script id="__NEXT_DATA__">{"props":{"pageProps":{"status":404}}}</script>"""))
    }
}
