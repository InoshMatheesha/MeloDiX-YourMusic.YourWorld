package io.github.inoshmatheesha.melodix.core.data.update

/**
 * Compares app versions like "3.0.0", "v3.0.1" and "3.0.0-m6". Numbers are compared
 * part by part; a version with a label ("-m6", "-beta2") comes before the same version
 * without one, and labels compare in natural order ("m6" < "m7" < "m10").
 */
object Versions {

    fun compare(a: String, b: String): Int {
        val (coreA, labelA) = split(a)
        val (coreB, labelB) = split(b)
        for (i in 0 until maxOf(coreA.size, coreB.size)) {
            val c = coreA.getOrElse(i) { 0 }.compareTo(coreB.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return when {
            labelA == null && labelB == null -> 0
            labelA == null -> 1
            labelB == null -> -1
            else -> naturalCompare(labelA, labelB)
        }
    }

    fun isNewer(candidate: String, current: String): Boolean = compare(candidate, current) > 0

    /** True for a test build ("3.0.0-m6"). */
    fun isPreRelease(version: String): Boolean = split(version).second != null

    /**
     * Just the version: no "v" or "android-v" in front (release tags), no "-debug" ending
     * (debug builds). Like the 2.x app, everything before the first digit is dropped.
     */
    fun clean(version: String): String = version.trim().dropWhile { !it.isDigit() }.removeSuffix("-debug")

    private fun split(version: String): Pair<List<Int>, String?> {
        val v = clean(version)
        val dash = v.indexOf('-')
        val core = if (dash >= 0) v.substring(0, dash) else v
        val label = if (dash >= 0) v.substring(dash + 1).lowercase().ifBlank { null } else null
        val numbers = core.split('.').map { part -> part.takeWhile(Char::isDigit).toIntOrNull() ?: 0 }
        return numbers to label
    }

    private fun naturalCompare(a: String, b: String): Int {
        val chunksA = CHUNK.findAll(a).map { it.value }.toList()
        val chunksB = CHUNK.findAll(b).map { it.value }.toList()
        for (i in 0 until minOf(chunksA.size, chunksB.size)) {
            val x = chunksA[i]
            val y = chunksB[i]
            val c = if (x[0].isDigit() && y[0].isDigit()) {
                (x.toLongOrNull() ?: 0).compareTo(y.toLongOrNull() ?: 0)
            } else {
                x.compareTo(y)
            }
            if (c != 0) return c
        }
        return chunksA.size.compareTo(chunksB.size)
    }

    private val CHUNK = Regex("""\d+|[^\d]+""")
}
