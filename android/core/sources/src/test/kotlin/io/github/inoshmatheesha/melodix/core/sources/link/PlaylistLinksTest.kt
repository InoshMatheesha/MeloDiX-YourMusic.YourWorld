package io.github.inoshmatheesha.melodix.core.sources.link

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlaylistLinksTest {

    @Test
    fun spotifyLinks() {
        val id = "37i9dQZF1DXcBWIGoYBM5M"
        listOf(
            "https://open.spotify.com/playlist/$id?si=abc123",
            "open.spotify.com/intl-de/playlist/$id",
            "https://open.spotify.com/embed/playlist/$id",
            "spotify:playlist:$id",
            "Check this out! https://open.spotify.com/playlist/$id",
        ).forEach { assertEquals(it, PlaylistLink.Spotify(id), PlaylistLinks.parse(it)) }
    }

    @Test
    fun youTubeAndYouTubeMusicLinks() {
        val id = "PLFgquLnL59alCl_2TQvOiD5Vgm1hCaGSI"
        listOf(
            "https://music.youtube.com/playlist?list=$id",
            "https://www.youtube.com/playlist?list=$id&si=x",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ&list=$id&index=2",
            "https://youtu.be/dQw4w9WgXcQ?list=$id",
        ).forEach { assertEquals(it, PlaylistLink.YouTube(id), PlaylistLinks.parse(it)) }
    }

    @Test
    fun otherTextIsNotAPlaylist() {
        listOf(
            "",
            "lofi beats",
            "https://open.spotify.com/track/3sK8wGT43QFpWrvNQsrQya",
            "https://www.youtube.com/watch?v=dQw4w9WgXcQ",
            "https://open.spotify.com/playlist/tooShort",
        ).forEach { assertNull(it, PlaylistLinks.parse(it)) }
    }
}
