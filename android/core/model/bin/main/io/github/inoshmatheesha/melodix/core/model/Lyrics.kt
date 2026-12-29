package io.github.inoshmatheesha.melodix.core.model

/** One line of synced lyrics: [text] is sung from [timeMs]. Blank text = a music break. */
data class LyricLine(val timeMs: Long, val text: String)

/** A song's lyrics, as found. */
sealed interface Lyrics {
    /** Lines with times: they light up and scroll along with the song. */
    data class Synced(val lines: List<LyricLine>) : Lyrics

    /** Words without times: shown as they are. */
    data class Plain(val lines: List<String>) : Lyrics

    /** The song has no words. */
    data object Instrumental : Lyrics

    /** No lyrics were found for the song. */
    data object None : Lyrics
}
