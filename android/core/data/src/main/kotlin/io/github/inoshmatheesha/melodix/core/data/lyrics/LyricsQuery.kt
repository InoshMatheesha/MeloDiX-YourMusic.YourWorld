package io.github.inoshmatheesha.melodix.core.data.lyrics

/**
 * Turns a song's title and artist into what a lyrics site knows them as:
 * "Daft Punk - Get Lucky (Official Audio) ft. Pharrell" by "Daft Punk - Topic"
 * becomes "Get Lucky" by "Daft Punk". Letters of every script are kept (Sinhala too).
 */
object LyricsQuery {

    /** Bracketed bits that are about the upload, not the song. */
    private val NOISE = Regex(
        """\s*[(\[][^)\]]*\b(official|video|audio|lyrics?|lyrical|visuali[sz]er|hd|4k|remaster(ed)?|mv|m/v|clip|feat\.?|ft\.?|prod\.?)\b[^)\]]*[)\]]""",
        RegexOption.IGNORE_CASE,
    )
    private val ANY_BRACKETS = Regex("""\s*[(\[][^)\]]*[)\]]""")
    private val FEATURING = Regex("""\s+(feat\.?|ft\.?|featuring)\s+.*$""", RegexOption.IGNORE_CASE)
    private val ARTIST_NOISE = Regex("""\s*-\s*topic$|\bvevo\b|\bofficial\b""", RegexOption.IGNORE_CASE)

    /** The title, without upload words, "feat." parts and a leading "Artist - ". Keeps "(Remix)". */
    fun title(title: String, artist: String): String {
        var clean = title.replace(NOISE, " ")
        // "Song | Artist | Official Video" (common for Sinhala uploads): keep the first part.
        clean = clean.substringBefore(" | ")
        clean = clean.replace(FEATURING, "")
        val dash = clean.indexOf(" - ")
        if (dash > 0) {
            val left = clean.substring(0, dash).trim()
            val right = clean.substring(dash + 3).trim()
            // "Artist - Song": drop the artist. ("Song - Live" stays.)
            if (right.isNotEmpty() && sameName(left, artist)) clean = right
        }
        return tidy(clean).ifEmpty { tidy(title) }
    }

    /** The title with every bracket removed: a looser second try. */
    fun bareTitle(title: String, artist: String): String = tidy(title(title, artist).replace(ANY_BRACKETS, " "))

    /** The main artist, without "- Topic", "VEVO" and the like. */
    fun artist(artist: String): String = tidy(artist.replace(ARTIST_NOISE, " ")).ifEmpty { tidy(artist) }

    private fun sameName(a: String, b: String): Boolean {
        val x = a.lowercase().filter { it.isLetterOrDigit() }
        val y = b.lowercase().filter { it.isLetterOrDigit() }
        return x.isNotEmpty() && y.isNotEmpty() && (x == y || x.startsWith(y) || y.startsWith(x))
    }

    private fun tidy(text: String): String = text.replace(Regex("\\s+"), " ").trim().trim('-', '|', '·', ' ')
}
