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
    /** Places this close to the best one are as good: music that repeats itself. */
    private const val AS_GOOD = 0.003
    /** Quieter than this there is nothing to compare. */
    private const val MIN_LOUDNESS = 4.0

    /**
     * Where [piece] starts in [sound], or null when it is not there. When it is there more
     * than once (a loop), the place nearest to [expected] is taken.
     */
    fun find(piece: ShortArray, sound: ShortArray, expected: Int): Int? {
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
        }
        val best = exact.maxOfOrNull { it.second } ?: return null
        if (best < ALIKE) return null
        return exact.filter { it.second >= best - AS_GOOD }.minBy { abs(it.first - expected) }.first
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

    private fun thin(sound: ShortArray) = FloatArray(sound.size / STEP) { at ->
        var sum = 0
        for (i in 0 until STEP) sum += sound[at * STEP + i]
        sum.toFloat() / STEP
    }

    private fun ShortArray.toFloats() = FloatArray(size) { this[it].toFloat() }

    private fun loudness(sound: ShortArray) = sqrt(sound.sumOf { it.toDouble() * it } / sound.size)
}
