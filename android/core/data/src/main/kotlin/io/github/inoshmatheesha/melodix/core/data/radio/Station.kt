package io.github.inoshmatheesha.melodix.core.data.radio

import io.github.inoshmatheesha.melodix.core.model.Track

/**
 * A radio station, as in the desktop app: endless songs grown from a few [seeds]
 * (or, for a mood, from a search for [query]).
 *
 * The listener steers it: [mode] picks how much is new, "More like this" adds the
 * playing song to the seeds, and "Not for this station" puts its artist in [muted].
 */
data class Station(
    val id: String,
    val name: String,
    val about: String,
    val kind: StationKind,
    val seeds: List<Track> = emptyList(),
    val query: String = "",
    val mode: Int = BALANCED,
    /** Artists (lower case) this station no longer plays. */
    val muted: List<String> = emptyList(),
) {
    /** Where it sits on the dial, 87.5 to 107.9 MHz. */
    val frequency: Float get() = RadioDial.frequencyOf(id)

    companion object {
        const val FAMILIAR = 0
        const val BALANCED = 1
        const val DISCOVER = 2

        const val MAX_SEEDS = 6

        fun artist(name: String, seeds: List<Track>) = Station(
            id = "artist:" + name.trim().lowercase(),
            name = name.trim(),
            about = "",
            kind = StationKind.Artist,
            seeds = seeds,
            query = name.trim(),
        )
    }
}

/** Which row of the Radio page a station is in (and which icon it gets). */
enum class StationKind { You, Discovery, Liked, Mood, Artist }

/** The stations of the Radio page. */
data class RadioLineup(
    val madeForYou: List<Station> = emptyList(),
    val moods: List<Station> = emptyList(),
    val artists: List<Station> = emptyList(),
    /** The last stations tuned to, newest first. */
    val recent: List<Station> = emptyList(),
) {
    /** Every station once, for the dial. */
    val all: List<Station> get() = (madeForYou + moods + artists + recent).distinctBy { it.id }
}

/** The FM dial: where each station sits, and its colour. Same places as on Windows. */
object RadioDial {
    const val LOW = 87.5f
    const val HIGH = 108.0f

    /** Fixed places, spread over the band, for the stations everyone has. */
    private val FIXED = mapOf(
        "you" to 88.1f,
        "mood:chill" to 89.9f,
        "liked" to 92.5f,
        "mood:sinhala" to 94.3f,
        "mood:focus" to 97.1f,
        "mood:throwback" to 99.3f,
        "discover" to 101.7f,
        "mood:workout" to 104.5f,
        "mood:love" to 106.7f,
    )

    /** 87.5 to 107.9 in steps of 0.2; any other station gets a place from its id (FNV-1a). */
    fun frequencyOf(id: String): Float {
        FIXED[id]?.let { return it }
        var h = 2166136261u
        for (b in id.toByteArray()) h = (h xor b.toUByte().toUInt()) * 16777619u
        return round1(LOW + (h % 103u).toInt() * 0.2f)
    }

    /** "94.3" */
    fun label(frequency: Float): String = String.format(java.util.Locale.US, "%.1f", frequency)

    /** 0 at the bottom of the band, 1 at the top. */
    fun fraction(frequency: Float): Float = ((frequency - LOW) / (HIGH - LOW)).coerceIn(0f, 1f)

    fun frequencyAt(fraction: Float): Float = LOW + fraction.coerceIn(0f, 1f) * (HIGH - LOW)

    /** The station's hue (0..1), walking round the colour wheel along the band. */
    fun hue(frequency: Float): Float {
        val h = (frequency - LOW) / 20.5f * 0.85f + 0.55f
        return h - kotlin.math.floor(h)
    }

    /** The station nearest [frequency], or null when there is none. */
    fun nearest(stations: List<Station>, frequency: Float): Station? =
        stations.minByOrNull { kotlin.math.abs(it.frequency - frequency) }

    private fun round1(f: Float) = kotlin.math.round(f * 10f) / 10f
}
