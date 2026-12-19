package io.github.inoshmatheesha.melodix.core.data.radio

import android.content.Context
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.inoshmatheesha.melodix.core.data.history.PlayHistory
import io.github.inoshmatheesha.melodix.core.data.home.HomeRepository
import io.github.inoshmatheesha.melodix.core.data.home.HomeRules
import io.github.inoshmatheesha.melodix.core.data.home.TrackJson
import io.github.inoshmatheesha.melodix.core.data.home.toJson
import io.github.inoshmatheesha.melodix.core.data.home.toTrack
import io.github.inoshmatheesha.melodix.core.data.library.LikedSongs
import io.github.inoshmatheesha.melodix.core.model.LOCAL_PREFIX
import io.github.inoshmatheesha.melodix.core.model.StationFeed
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.MusicSources
import io.github.inoshmatheesha.melodix.core.sources.home.HomeFeedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Radio, as in the desktop app: the stations, which one is on air, and its songs.
 *
 * Nothing is fetched until a station is tuned. Tuning fetches a first batch; after
 * that the player asks for more whenever the queue runs low ([nextSongs]).
 */
@Singleton
class RadioStations @Inject constructor(
    @ApplicationContext context: Context,
    private val history: PlayHistory,
    private val liked: LikedSongs,
    private val home: HomeRepository,
    private val homeSource: HomeFeedSource,
    private val sources: MusicSources,
) : StationFeed {

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json { ignoreUnknownKeys = true }

    private val _onAir = MutableStateFlow<Station?>(null)

    /** The station playing now, or null. */
    val onAir: StateFlow<Station?> = _onAir.asStateFlow()

    private val _tuning = MutableStateFlow<String?>(null)

    /** The id of the station whose first songs are being fetched. */
    val tuning: StateFlow<String?> = _tuning.asStateFlow()

    /** The last stations tuned to (newest first), with how the listener steered them. */
    private val saved = MutableStateFlow<List<Station>>(emptyList())

    init {
        // Read off the main thread; the Radio page fills in a moment later at most.
        scope.launch { saved.value = load() }
    }

    val lineup: Flow<RadioLineup> = combine(
        history.mostPlayed,
        history.recent,
        liked.songs,
        home.feed.map { it.trending.orEmpty() },
        saved,
    ) { counts, recent, likedSongs, trending, tuned ->
        val streamed = { t: Track -> !t.id.startsWith(LOCAL_PREFIX) }
        val seeds = (counts.map { it.track } + recent).filter(streamed).distinctBy(RadioRules::songKey).take(8)
        val made = buildList {
            if (seeds.isNotEmpty()) {
                add(Station("you", "Your Radio", "Everything you love, nonstop", StationKind.You, seeds.take(5), mode = Station.FAMILIAR))
                add(Station("discover", "Discovery", "Songs you have never played", StationKind.Discovery, seeds.drop(3).take(5).ifEmpty { seeds }, mode = Station.DISCOVER))
            }
            val fav = likedSongs.filter(streamed).take(5)
            if (fav.size >= 2) add(Station("liked", "Liked Radio", "Built from your favorites", StationKind.Liked, fav, mode = Station.FAMILIAR))
        }
        val artists = HomeRules.topArtists(counts, max = ARTISTS).mapNotNull { a ->
            val name = a.name.trim().lowercase()
            val theirs = (recent + likedSongs).filter { streamed(it) && RadioRules.artistKey(it) == name }.distinctBy(RadioRules::songKey).take(4)
            theirs.takeIf { it.isNotEmpty() }?.let { Station.artist(a.name, it).copy(about = "Artist radio") }
        }
        RadioLineup(
            madeForYou = made,
            moods = moods(trending.filter(streamed).take(5)),
            artists = artists,
            recent = tuned,
        )
    }.flowOn(Dispatchers.Default)

    /**
     * Tunes in: fetches the station's first songs. The caller plays them, then calls
     * [putOnAir] with the station returned (playing a new queue takes the old one off air).
     * Null when no songs could be found.
     */
    suspend fun tune(station: Station): Pair<Station, List<Track>>? {
        val old = saved.value.firstOrNull { it.id == station.id }
        val st = if (old == null) station else station.copy(mode = old.mode, muted = old.muted, seeds = station.seeds.ifEmpty { old.seeds })
        _tuning.value = st.id
        val started = SystemClock.elapsedRealtime()
        return try {
            val (grown, songs) = songsFor(st, emptyList(), RadioRules.FIRST, quick = true)
            Log.i(TAG, "Tuned ${st.id} in ${SystemClock.elapsedRealtime() - started} ms (${songs.size} songs first)")
            if (songs.isEmpty()) null else grown to songs
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not tune to ${st.id}", e)
            null
        } finally {
            _tuning.update { if (it == st.id) null else it }
        }
    }

    fun putOnAir(station: Station) {
        _onAir.value = station
        remember(station)
    }

    override fun onAir(): Boolean = _onAir.value != null

    override fun offAir() {
        _onAir.value = null
    }

    override suspend fun nextSongs(queue: List<Track>): List<Track> {
        val station = _onAir.value ?: return emptyList()
        return try {
            val (grown, songs) = songsFor(station, queue, RadioRules.REFILL)
            if (grown !== station) edit { if (it.id == grown.id) grown else it }
            songs
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "No songs for ${station.id}", e)
            emptyList()
        }
    }

    /** Familiar, Balanced or Discover. False when nothing changed. */
    fun setMode(mode: Int): Boolean {
        val now = _onAir.value ?: return false
        if (now.mode == mode) return false
        edit { it.copy(mode = mode) }
        return true
    }

    /** "More like this": [track] steers the station. False when it already did. */
    fun moreLike(track: Track): Boolean {
        val now = _onAir.value ?: return false
        if (track.id.startsWith(LOCAL_PREFIX) || now.seeds.any { RadioRules.songKey(it) == RadioRules.songKey(track) }) return false
        edit { RadioRules.moreLike(it, track) }
        return true
    }

    /** "Not for this station": [track]'s artist is not played here again. */
    fun lessOf(track: Track) {
        edit { RadioRules.lessOf(it, track) }
    }

    private fun edit(change: (Station) -> Station) {
        val now = _onAir.value ?: return
        val next = change(now)
        _onAir.value = next
        remember(next)
    }

    /**
     * The station (with seeds found for a mood) and its next [n] songs after [queue].
     *
     * With [quick], only the first seed radio to arrive is used, so music starts after
     * one lookup instead of the slowest of several; the others keep loading into the
     * cache, ready for the songs that follow.
     */
    private suspend fun songsFor(station: Station, queue: List<Track>, n: Int, quick: Boolean = false): Pair<Station, List<Track>> = withContext(Dispatchers.Default) {
        var st = station
        if (st.seeds.isEmpty() && st.query.isNotBlank()) {
            st = st.copy(seeds = homeSource.songs(st.query, limit = 8).take(5))
        }
        val streamed = { t: Track -> !t.id.startsWith(LOCAL_PREFIX) }
        val recent = queue.filter(streamed).takeLast(5)
        val picks = RadioRules.pickSeeds(st.mode, st.seeds.shuffled(), recent)
        val loading = picks.map(::radioOf)
        val piles = if (quick) listOf(firstFilled(loading)) else loading.awaitAll()
        val blended = RadioRules.blend(piles.map { it.shuffled() }, n * 2)

        val played = history.recent.first()
        val counts = history.mostPlayed.first()
        val heard = HashSet<String>().apply {
            (played + counts.map { it.track }).forEach { add(it.id); add(RadioRules.songKey(it)) }
        }
        val names = (st.seeds + recent).mapTo(HashSet(), RadioRules::artistKey)
        val own = (liked.songs.first() + played)
            .filter { streamed(it) && (st.kind == StationKind.Liked || RadioRules.artistKey(it) in names) }
            .distinctBy(RadioRules::songKey)
            .shuffled()
            .take(12)
        st to RadioRules.batch(st.mode, blended, queue, st.muted, heard, own, n)
    }

    /** Seed song id → when it was asked, and its radio (still loading, or loaded). */
    private val radios = LinkedHashMap<String, Pair<Long, Deferred<List<Track>>>>()

    /**
     * One song's radio, empty when it fails (the other seeds still count). Kept for a
     * while, so refills and steering (a new mode, "More like this") need no new lookup.
     * Loads in the radio's own scope: leaving the page does not throw the work away.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun radioOf(seed: Track): Deferred<List<Track>> = synchronized(radios) {
        val now = System.currentTimeMillis()
        radios[seed.id]?.let { (at, d) ->
            val failed = d.isCompleted && !d.isCancelled && d.getCompleted().isEmpty()
            if (now - at < RADIO_TTL_MS && !failed && !d.isCancelled) return d
        }
        val d = scope.async {
            try {
                sources.forItem(seed.id).related(seed.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "No radio for ${seed.id}: ${e.message}")
                emptyList()
            }
        }
        radios[seed.id] = now to d
        while (radios.size > MAX_RADIOS) radios.remove(radios.keys.first())
        d
    }

    /** The first of [loading] to arrive with songs (empty when none has any). */
    private suspend fun firstFilled(loading: List<Deferred<List<Track>>>): List<Track> {
        val left = loading.toMutableList()
        while (left.isNotEmpty()) {
            val (done, songs) = select { left.forEach { d -> d.onAwait { d to it } } }
            left.remove(done)
            if (songs.isNotEmpty()) return songs
        }
        return emptyList()
    }

    private fun remember(station: Station) {
        saved.update { list -> (listOf(station) + list.filterNot { it.id == station.id }).take(RECENT) }
        val list = saved.value
        scope.launch { prefs.edit().putString(KEY, json.encodeToString(ListSerializer(StationJson.serializer()), list.map { it.toJson() })).apply() }
    }

    private fun load(): List<Station> = try {
        prefs.getString(KEY, null)?.let { json.decodeFromString(ListSerializer(StationJson.serializer()), it) }.orEmpty().mapNotNull { it.toStation() }
    } catch (e: Exception) {
        Log.w(TAG, "Saved stations unreadable", e)
        emptyList()
    }

    private companion object {
        const val TAG = "MelodixRadio"
        const val PREFS = "melodix_radio"
        const val KEY = "stations"
        const val RECENT = 10
        const val ARTISTS = 8
        const val MAX_RADIOS = 40
        const val RADIO_TTL_MS = 30 * 60_000L

        fun moods(sinhala: List<Track>): List<Station> {
            fun m(id: String, name: String, about: String, query: String, seeds: List<Track> = emptyList()) =
                Station("mood:$id", name, about, StationKind.Mood, seeds, query, Station.BALANCED)
            return listOf(
                m("sinhala", "Sinhala Hits", "What Sri Lanka plays now", "sinhala new songs", sinhala),
                m("chill", "Chill", "Slow down, breathe out", "lofi chill beats"),
                m("focus", "Focus", "Calm music for deep work", "instrumental focus music"),
                m("workout", "Workout", "High energy to keep moving", "workout gym motivation songs"),
                m("throwback", "Throwbacks", "Hits from the 2000s", "2000s pop hits"),
                m("love", "Love Songs", "For someone special", "romantic love songs"),
            )
        }
    }
}

@Serializable
private data class StationJson(
    val id: String,
    val name: String,
    val about: String = "",
    val kind: String = StationKind.Mood.name,
    val seeds: List<TrackJson> = emptyList(),
    val query: String = "",
    val mode: Int = Station.BALANCED,
    val muted: List<String> = emptyList(),
) {
    fun toStation(): Station? {
        val k = StationKind.entries.firstOrNull { it.name == kind } ?: return null
        return Station(id, name, about, k, seeds.map { it.toTrack() }, query, mode.coerceIn(0, 2), muted)
    }
}

private fun Station.toJson() = StationJson(id, name, about, kind.name, seeds.map { it.toJson() }, query, mode, muted)
