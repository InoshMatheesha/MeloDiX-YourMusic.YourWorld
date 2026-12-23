package io.github.inoshmatheesha.melodix.core.player

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Finds a short piece of sound in a longer one by comparing the samples.
 *
 * First roughly, on every [STEP]th sample (averaged), then exactly around the best places.
 */
internal object SongMatch {
    private const val STEP = 8
    /** Rough places that are looked at exactly. */
    private const val CANDIDATES = 12
    /** How alike the sound must be (1 = the same). */
    private const val ALIKE = 0.9
    /** The same for sound with effects. */
    private const val ALIKE_CHANGED = 0.5
    private const val AS_GOOD_CHANGED = 0.05
    /** Places this close to the best one are as good: music that repeats itself. */
    private const val AS_GOOD = 0.003
    /** For [findStretched]: how alike the bits must be, on average. */
    private const val ALIKE_STRETCHED = 0.35
    private const val AS_GOOD_STRETCHED = 0.02
    private const val BIT_STEP = 2
    /** How far a bit may be from where the others say it is. */
    private const val LOOSE_MS = 15
    /** Two players know their place at least this well. */
    private const val REACH_MS = 500
    /** Quieter than this there is nothing to compare. */
    private const val MIN_LOUDNESS = 4.0

    /**
     * Where [piece] starts in [sound], or null when it is not there. When it is there more
     * than once (a loop), the place nearest to [expected] is taken.
     *
     * With [within], the two went through effects and are less alike: less is asked of them,
     * but only this near to [expected].
     */
    fun find(piece: ShortArray, sound: ShortArray, expected: Int, within: Int? = null): Int? {
        if (piece.size < STEP * 2 || sound.size < piece.size || loudness(piece) < MIN_LOUDNESS) return null
        val rough = alike(thin(piece), thin(sound))
        val tops = rough.indices
            .filter { i -> rough[i] > 0 && rough[i] >= (rough.getOrNull(i - 1) ?: 0.0) && rough[i] >= (rough.getOrNull(i + 1) ?: 0.0) }
            .sortedByDescending { rough[it] }
            .take(CANDIDATES)
        val exact = tops.mapNotNull { top ->
            val from = (top * STEP - STEP).coerceAtLeast(0)
            val to = (top * STEP + STEP + piece.size).coerceAtMost(sound.size)
            if (to - from < piece.size) return@mapNotNull null
            val near = alike(piece.toFloats(), sound.copyOfRange(from, to).toFloats())
            val best = near.indices.maxBy { near[it] }
            (from + best) to near[best]
        }.filter { within == null || abs(it.first - expected) <= within }
        val best = exact.maxOfOrNull { it.second } ?: return null
        if (best < if (within == null) ALIKE else ALIKE_CHANGED) return null
        val asGood = if (within == null) AS_GOOD else AS_GOOD_CHANGED
        return exact.filter { it.second >= best - asGood }.minBy { abs(it.first - expected) }.first
    }

    /**
     * The same for sound whose tempo was changed at the same pitch. It is cut and joined
     * again all the time, and in other places in [piece] than in [sound]. So [piece] is
     * looked for in bits: they must all be near the same place, not exactly there.
     */
    fun findStretched(piece: ShortArray, sound: ShortArray, expected: Int, rate: Int): Int? {
        if (loudness(piece) < MIN_LOUDNESS) return null
        val bit = rate / 50 / BIT_STEP
        val loose = rate * LOOSE_MS / 1000 / BIT_STEP
        val reach = rate * REACH_MS / 1000 / BIT_STEP
        val small = thin(piece, BIT_STEP)
        val big = thin(sound, BIT_STEP)
        val bits = small.size / bit
        // The places looked at, for the first bit.
        val from = (expected / BIT_STEP - reach).coerceAtLeast(loose)
        val to = (expected / BIT_STEP + reach).coerceAtMost(big.size - small.size - loose)
        if (bits == 0 || to <= from) return null
        // Per bit, how alike it is at every place from (from - loose) on.
        val maps = List(bits) { n ->
            val at = from - loose + n * bit
            alike(small.copyOfRange(n * bit, (n + 1) * bit), big.copyOfRange(at, at + (to - from) + 2 * loose + bit))
        }
        fun bestNear(map: DoubleArray, place: Int) = (place..place + 2 * loose).maxBy { map[it] }
        val places = (0..(to - from) step loose / 4).toList()
        val scores = places.map { place -> maps.sumOf { it[bestNear(it, place)] } / bits }
        val top = scores.max()
        if (top < ALIKE_STRETCHED) return null
        val nearest = places.filterIndexed { n, _ -> scores[n] >= top - AS_GOOD_STRETCHED }
            .minBy { abs(from + it - expected / BIT_STEP) }
        // The bits agree on a stretch of places: its middle is where the sound is.
        val close = places.indices.filter { abs(places[it] - nearest) <= 2 * loose }
        val best = close.maxOf { scores[it] }
        val good = close.filter { scores[it] >= best - AS_GOOD_STRETCHED / 4 }
        val middle = places[good[good.size / 2]]
        val place = (maps.map { bestNear(it, middle) }.sorted()[bits / 2] - loose).coerceIn(0, to - from)
        return (from + place) * BIT_STEP
    }

    /** How alike [piece] and [sound] are at every place of [sound], from -1 to 1. */
    private fun alike(piece: FloatArray, sound: FloatArray): DoubleArray {
        val pieceEnergy = piece.sumOf { it.toDouble() * it }
        var energy = 0.0
        for (i in piece.indices) energy += sound[i].toDouble() * sound[i]
        return DoubleArray(sound.size - piece.size + 1) { at ->
            var sum = 0f
            for (i in piece.indices) sum += piece[i] * sound[at + i]
            val both = sqrt(pieceEnergy * energy)
            if (at + piece.size < sound.size) {
                energy += sound[at + piece.size].toDouble() * sound[at + piece.size] - sound[at].toDouble() * sound[at]
            }
            if (both > 0) sum / both else 0.0
        }
    }

    private fun thin(sound: ShortArray, step: Int = STEP) = FloatArray(sound.size / step) { at ->
        var sum = 0
        for (i in 0 until step) sum += sound[at * step + i]
        sum.toFloat() / step
    }

    private fun ShortArray.toFloats() = FloatArray(size) { this[it].toFloat() }

    private fun loudness(sound: ShortArray) = sqrt(sound.sumOf { it.toDouble() * it } / sound.size)
}
