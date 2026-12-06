package io.github.inoshmatheesha.melodix.core.sources.home

import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.OriginalFirst

/** One YouTube search result, before it is judged. */
data class VideoCandidate(
    val videoId: String,
    val title: String,
    val channel: String,
    val durationSec: Long,
    val views: Long,
)

/**
 * "Trending in Sri Lanka", like the old app: Sinhala songs found by a few YouTube
 * searches, with everything that is not a single new Sri Lankan song left out
 * (Hindi and other foreign songs, collections, nonstops, covers, old songs...).
 * The iTunes Sri Lanka chart is mostly English and Hindi, so it is not used.
 *
 * Ported from the old sidecar (fetchSriLankaTrending and slCleanTitle).
 */
object SriLankaTrending {

    /** The searches, for this [year]. */
    fun queries(year: Int): List<String> = listOf(
        "trending sinhala songs this week",
        "sinhala new songs $year",
        "new sinhala song official music video $year",
        "sinhala hit songs $year viral",
    )

    private val sinhala = Regex("""[඀-෿]""")
    private val tamil = Regex("""[஀-௿]""")
    private val devanagari = Regex("""[ऀ-ॿ]""")
    private val notASong = Regex(
        """collection|non\s*-?stop|playlist|mashup|jukebox|medley|\bvol\.?\s*\d|\bep\s*\d|episode|teledrama|""" +
            """karaoke|without voice|8d audio|slowed|reverb|\bshorts?\b|#shorts|පැයක්|""" +
            """එක\s*දිගට|tiktok|reaction|live show|full show|interview|""" +
            """පාඩම|lesson|tutorial|chords|guitar|cover version""",
        RegexOption.IGNORE_CASE,
    )
    private val hint = Regex("""sinhala|sri\s*lanka|lankan|\bsl\b|sindu|sinduwa|manoparakata""", RegexOption.IGNORE_CASE)
    private val foreign = Regex(
        """hindi|bollywood|punjabi|tamil nadu|kollywood|telugu|malayalam|bhojpuri|arijit|k-?pop""",
        RegexOption.IGNORE_CASE,
    )
    private val genericTitle = Regex("""^\s*(?:new|best|top|latest)?\s*sinhala\s+(?:rap\s+)?songs?\b[\s\d]*$""", RegexOption.IGNORE_CASE)
    private val vlog = Regex("""vlog""", RegexOption.IGNORE_CASE)
    private val yearIn = Regex("""\b(20\d\d)\b""")
    private val notLetters = Regex("""[^\p{L}\p{N}]+""")

    /**
     * The trending list from the results of [queries] (one list per search): the
     * searches take turns so none decides the order alone, then the most viewed go first.
     */
    fun pick(lists: List<List<VideoCandidate>>, year: Int, max: Int = 30): List<Track> {
        val seenIds = HashSet<String>()
        val seenNames = HashSet<String>()
        val picked = ArrayList<Pair<Track, Long>>()
        val longest = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until longest) {
            for (list in lists) {
                val item = list.getOrNull(i) ?: continue
                if (item.videoId in seenIds || !isTrendingSong(item, year)) continue
                seenIds += item.videoId
                val (title, artist) = cleanTitle(item.title, item.channel)
                val nameKey = title.lowercase().replace(notLetters, "")
                if (nameKey.isEmpty() || !seenNames.add(nameKey)) continue
                picked += Track(
                    id = "yt:${item.videoId}",
                    title = title,
                    artists = listOf(artist),
                    durationMs = item.durationSec * 1000,
                    artworkUrl = "https://i.ytimg.com/vi/${item.videoId}/hqdefault.jpg",
                ) to item.views
            }
        }
        // Views when known (search results sometimes leave them out), search order otherwise.
        return picked.withIndex()
            .sortedWith(compareByDescending<IndexedValue<Pair<Track, Long>>> { it.value.second }.thenBy { it.index })
            .map { it.value.first }
            .take(max)
    }

    /**
     * The song version of a trending [video]: the plain audio track on YouTube Music,
     * picked from [songs] (a YouTube Music song search for the video's title and artist).
     *
     * Music videos often open with a story, talking or a long silent intro before the
     * music starts. The song version is just the music, so the row plays that instead.
     * Null when no song matches: that video is left out of the row.
     *
     * A song matches when its title is the video's title (or one of its spellings, as in
     * "Mal Pipila (මල් පිපිලා)"). A title that only contains the other one also needs
     * the same artist. Remixes, covers and slowed edits never count, and a song much
     * longer than the video is a different recording.
     */
    fun songVersion(video: Track, songs: List<Track>): Track? {
        val videoNames = names(video.title)
        if (videoNames.isEmpty()) return null
        val videoArtists = video.artists.map(::key).filter { it.length >= MIN_KEY }
        var best: Track? = null
        var bestScore = 0
        for (song in songs) {
            if (OriginalFirst.isUnwantedVariant(song, video.title)) continue
            if (video.durationMs > 0 && song.durationMs > video.durationMs + LONGER_MS) continue
            if (song.durationMs in 1 until MIN_SONG_MS) continue
            val songNames = names(song.title)
            val sameTitle = songNames.any { it in videoNames }
            val nearTitle = sameTitle || songNames.any { s -> videoNames.any { v -> contains(s, v) } }
            val sameArtist = song.artists.map(::key).any { a ->
                a.length >= MIN_KEY && videoArtists.any { v -> a.contains(v) || v.contains(a) }
            }
            val score = when {
                sameTitle && sameArtist -> 3
                sameTitle -> 2
                nearTitle && sameArtist -> 1
                else -> 0
            }
            // Search order breaks ties: the first result is usually the right one.
            if (score > bestScore) {
                best = song
                bestScore = score
            }
        }
        return best
    }

    /** The ways a title can be written: whole, without brackets, inside them, each side of a dash. */
    private fun names(title: String): Set<String> {
        val outside = title.replace(Regex("""\([^)]*\)|\[[^\]]*]"""), " ")
        val inside = Regex("""[(\[]([^)\]]+)[)\]]""").findAll(title).map { it.groupValues[1] }
        val sides = outside.split(Regex("""\s[-–|]\s"""))
        return (sequenceOf(title, outside) + inside + sides)
            .map(::key)
            .filter { it.length >= MIN_KEY }
            .toSet()
    }

    /** One title holds the whole other one, and the shorter is long enough to mean something. */
    private fun contains(a: String, b: String): Boolean {
        val (short, long) = if (a.length <= b.length) a to b else b to a
        return short.length >= MIN_CONTAINED && long.contains(short)
    }

    /** Lower case, letters and numbers only (Sinhala vowel signs are kept: they are part of the word). */
    private fun key(text: String): String = text.lowercase().replace(notWordChars, "")

    private val notWordChars = Regex("""[^\p{L}\p{M}\p{N}]+""")

    /** Shorter keys than this say too little to compare. */
    private const val MIN_KEY = 3

    /** "Contains" needs at least this many letters, or "sa" would match half the songs. */
    private const val MIN_CONTAINED = 5

    /** A song this much longer than its video is another recording (a remix, a live take). */
    private const val LONGER_MS = 30_000L

    /** Shorter than this is a snippet, not the song. */
    private const val MIN_SONG_MS = 60_000L

    /** Whether a search result is a new Sri Lankan song (not a mix, not foreign, not old). */
    fun isTrendingSong(item: VideoCandidate, year: Int): Boolean {
        val title = item.title
        val both = title + " " + item.channel
        if (item.durationSec > 0 && (item.durationSec < 100 || item.durationSec > 480)) return false
        if (devanagari.containsMatchIn(title) || foreign.containsMatchIn(both)) return false
        if (notASong.containsMatchIn(title)) return false
        val songYear = yearIn.find(title)?.groupValues?.get(1)?.toInt()
        if (songYear != null && songYear < year - 1) return false
        if (genericTitle.matches(title) || vlog.containsMatchIn(item.channel)) return false
        return sinhala.containsMatchIn(title) || hint.containsMatchIn(both) || tamil.containsMatchIn(title)
    }

    /**
     * Song title and artist from a video title like "Artist - Song | Official Music Video"
     * and its channel name.
     */
    fun cleanTitle(raw: String, channel: String): Pair<String, String> {
        var title = raw.replace(Regex("""\s+"""), " ").trim()
        var artist = channel
            .replace(Regex("""\s+and \d+ more$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+and\s+.+$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*-\s*Topic$""", RegexOption.IGNORE_CASE), "")
            .trim()
        val channelKey = artist.lowercase().replace(Regex("""[^a-z0-9]"""), "").take(6)
        fun isChannel(x: String) = channelKey.isNotEmpty() && x.lowercase().replace(Regex("""[^a-z0-9]"""), "").contains(channelKey)
        fun songish(x: String) = sinhala.containsMatchIn(x) || tamil.containsMatchIn(x) ||
            Regex("""\((?!\s*\d{4}\s*\))[^)]+\)""").containsMatchIn(x)
        fun personish(x: String) = Regex("""\b(?:ft|feat)\.?\s|\s[x&]\s|,""", RegexOption.IGNORE_CASE).containsMatchIn(x)

        // "Song | Artist | Official Music Video": keep the part that is the song.
        val parts = title.split('|').map { it.trim() }
            .filter { it.isNotEmpty() && !Regex("""^(?:official|lyric|music video|audio|video|new song|hd)\b""", RegexOption.IGNORE_CASE).containsMatchIn(it) }
        if (parts.size > 1) {
            title = parts.firstOrNull { Regex("""\s[-–]\s""").containsMatchIn(it) }
                ?: parts.firstOrNull(::songish)
                ?: parts.firstOrNull { !isChannel(it) }
                ?: parts[0]
        }
        val others = parts.filter { it != title }.map { it.lowercase() }

        title = title
            .replace(Regex("""\((?:official|lyric|music|audio|video)[^)]*\)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\[(?:official|lyric|music|audio|video)[^\]]*]""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\bofficial\s+(?:music\s+)?(?:video|audio|lyric(?:s)?\s*video)\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\blyric(?:s)?\s*video\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\bnew\s+(?:sinhala\s+)?(?:rap\s+)?song\s*\d{0,4}\b""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s*\[[^\]]*]\s*"""), " ")
            .replace(Regex("""\(\s*\d{4}\s*\)|\b20\d\d\b"""), "")
            .replace(Regex("""\s+ft\.?\s+@\S+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""@\S+"""), "")
            .replace(Regex("""\s{2,}"""), " ")
            .replace(Regex("""[\s\-–|]+$"""), "")
            .trim()

        val dash = Regex("""^(.{2,80}?)\s+[-–]\s+(.{2,})$""").find(title)
        if (dash != null) {
            val left = dash.groupValues[1].trim()
            val right = dash.groupValues[2].trim()
            val songLeft = songish(left)
            val songRight = songish(right)
            fun inOthers(x: String) = others.any { it.contains(x.lowercase()) }
            when {
                songLeft && songRight -> Unit // "Name - සිංහල නම": one song, two spellings
                Regex("""^\(\s*[^)]*\)$""").matches(right) -> title = "$left $right"
                songRight && !songLeft -> { artist = left; title = right }
                songLeft && !songRight -> { title = left; artist = right }
                inOthers(right) && !inOthers(left) -> { title = left; artist = right }
                inOthers(left) && !inOthers(right) -> { artist = left; title = right }
                personish(right) && !personish(left) -> { title = left; artist = right }
                personish(left) && !personish(right) -> { artist = left; title = right }
                isChannel(right) && !isChannel(left) -> { title = left; artist = right }
                else -> { artist = left; title = right }
            }
        }
        artist = artist.split('|')[0]
            .replace(Regex("""\[[^\]]*]"""), "")
            .replace(Regex("""\s+ft\.?\s+@\S+""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""@\S+"""), "")
            .trim()
        return title.ifEmpty { raw } to artist.ifEmpty { "Sri Lankan artist" }
    }
}
