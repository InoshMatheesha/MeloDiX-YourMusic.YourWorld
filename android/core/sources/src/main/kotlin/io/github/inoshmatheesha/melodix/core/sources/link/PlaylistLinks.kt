package io.github.inoshmatheesha.melodix.core.sources.link

/** A playlist link someone pasted. */
sealed interface PlaylistLink {
    /** A Spotify playlist: its 22-character id. */
    data class Spotify(val id: String) : PlaylistLink

    /** A YouTube or YouTube Music playlist: its list id ("PL...", "OLAK5uy_...", ...). */
    data class YouTube(val listId: String) : PlaylistLink
}

/** Reads the playlist out of a pasted link, or text with a link somewhere in it. */
object PlaylistLinks {

    // open.spotify.com/playlist/ID, open.spotify.com/intl-de/playlist/ID, .../embed/playlist/ID, spotify:playlist:ID
    private val spotify = Regex("""(?:open\.spotify\.com/(?:intl-[a-z-]+/)?(?:embed/)?playlist/|spotify:playlist:)([A-Za-z0-9]{22})(?![A-Za-z0-9])""")

    // youtube.com/playlist?list=ID, music.youtube.com/playlist?list=ID, a watch link with &list=ID, youtu.be/x?list=ID
    private val youTube = Regex("""(?:youtube\.com|youtu\.be)/\S*?[?&]list=([A-Za-z0-9_-]{10,})""")

    fun parse(text: String): PlaylistLink? {
        val t = text.trim()
        spotify.find(t)?.let { return PlaylistLink.Spotify(it.groupValues[1]) }
        youTube.find(t)?.let { return PlaylistLink.YouTube(it.groupValues[1]) }
        return null
    }
}
