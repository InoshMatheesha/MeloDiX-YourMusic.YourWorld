package io.github.inoshmatheesha.melodix.core.data.lyrics

import io.github.inoshmatheesha.melodix.core.model.LyricLine

/**
 * Reads LRC, the usual synced-lyrics format:
 * ```
 * [ar: Artist]
 * [offset: +200]
 * [00:12.34]First line
 * [00:15.10][01:20.00]A line sung twice
 * ```
 * Times may have 1–3 decimals (or none). Word timings (`<00:12.50>`) are dropped:
 * the screen fills each line on its own. `[offset]` moves every line (positive = earlier).
 */
object LrcParser {

    private val TIME = Regex("""\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?]""")
    private val OFFSET = Regex("""\[offset:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val WORD_TIME = Regex("""<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>""")

    /** The lines in time order. Empty when [lrc] has no timed lines. */
    fun parse(lrc: String): List<LyricLine> {
        val offset = OFFSET.find(lrc)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        val lines = ArrayList<LyricLine>()
        for (raw in lrc.lineSequence()) {
            var rest = raw.trim()
            val times = ArrayList<Long>(1)
            // One or more time tags at the start of the line.
            while (true) {
                val match = TIME.matchAt(rest, 0) ?: break
                times += toMs(match)
                rest = rest.substring(match.range.last + 1).trimStart()
            }
            if (times.isEmpty()) continue
            val text = rest.replace(WORD_TIME, "").replace(Regex("\\s+"), " ").trim()
            for (time in times) lines += LyricLine((time - offset).coerceAtLeast(0), text)
        }
        lines.sortBy { it.timeMs }
        return lines.dropWhileBlankStart()
    }

    /**
     * The line being sung at [positionMs]: the last line that has started, or -1 before
     * the first one.
     */
    fun activeIndex(lines: List<LyricLine>, positionMs: Long): Int {
        var low = 0
        var high = lines.size - 1
        var found = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= positionMs) {
                found = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return found
    }

    /** Whether some line has words (a file of only time tags is no lyrics). */
    fun hasWords(lines: List<LyricLine>): Boolean = lines.any { it.text.isNotBlank() }

    private fun toMs(match: MatchResult): Long {
        val (minutes, seconds, fraction) = match.destructured
        val fractionMs = when (fraction.length) {
            0 -> 0L
            1 -> fraction.toLong() * 100
            2 -> fraction.toLong() * 10
            else -> fraction.toLong()
        }
        return minutes.toLong() * 60_000 + seconds.toLong() * 1_000 + fractionMs
    }

    /** Leading blank lines (an intro tag at 0:00) say nothing: drop them. */
    private fun List<LyricLine>.dropWhileBlankStart(): List<LyricLine> = dropWhile { it.text.isBlank() }
}
