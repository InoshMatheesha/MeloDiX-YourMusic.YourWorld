package io.github.inoshmatheesha.melodix.core.data.home

import android.util.Log
import io.github.inoshmatheesha.melodix.core.data.db.ShelfDao
import io.github.inoshmatheesha.melodix.core.data.db.ShelfEntity
import io.github.inoshmatheesha.melodix.core.data.history.PlayCount
import io.github.inoshmatheesha.melodix.core.data.history.PlayHistory
import io.github.inoshmatheesha.melodix.core.model.Collection
import io.github.inoshmatheesha.melodix.core.model.Track
import io.github.inoshmatheesha.melodix.core.sources.MusicSources
import io.github.inoshmatheesha.melodix.core.sources.home.HomeFeedSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.Json
import java.time.LocalDate
import javax.inject.Inject
import javax.inject.Singleton

/** A Daily Mix, ready to show and play. */
data class Mix(val title: String, val artists: List<String>, val tracks: List<Track>) {
    /** Up to four covers for the collage. */
    val covers: List<String> get() = tracks.mapNotNull { it.artworkUrl }.distinct().take(4)
}

/** An artist circle: name and photo (or a cover of theirs until the photo is found). */
data class ArtistCard(val name: String, val imageUrl: String?)

/** The genre and chart rows under the personal ones, same as the old app. */
enum class DiscoveryRow(val key: String) {
    TopIndia("india"),
    Tamil("tamil"),
    FreshSinhala("fresh"),
    GlobalTop("global"),
    Bollywood("bollywood"),
    Chill("chill"),
    Ghazal("ghazal"),
}

/**
 * Everything Home shows. For the rows fetched from the internet, null means "not
 * fetched yet" (show a skeleton while [refreshing]); a row with too little stays hidden.
 */
data class HomeFeed(
    val mixes: List<Mix> = emptyList(),
    val quickPicks: List<Track> = emptyList(),
    /** The song "Because you listened to…" is about. */
    val becauseOf: Track? = null,
    val because: List<Track>? = null,
    val topArtists: List<ArtistCard> = emptyList(),
    val similarArtists: List<ArtistCard>? = null,
    val onRepeat: List<Track> = emptyList(),
    val newReleases: List<Collection>? = null,
    val trending: List<Track>? = null,
    val discovery: Map<DiscoveryRow, List<Track>?> = emptyMap(),
    val refreshing: Boolean = false,
)

/**
 * Home's data, like the old app: personal rows from your play history, discovery rows
 * from YouTube. Every row is saved after it is fetched, so Home opens full and
 * instant, then [refresh] brings in only what is stale, in the background.
 */
@Singleton
class HomeRepository @Inject constructor(
    private val history: PlayHistory,
    private val shelves: ShelfDao,
    private val source: HomeFeedSource,
    private val sources: MusicSources,
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val refreshing = MutableStateFlow(false)

    val feed: Flow<HomeFeed> = combine(history.recent, history.mostPlayed, shelves.all(), refreshing) { recent, counts, rows, busy ->
        build(recent, counts, rows.associate { it.key to it }, busy)
    }.flowOn(Dispatchers.Default)

    private fun build(recent: List<Track>, counts: List<PlayCount>, rows: Map<String, ShelfEntity>, busy: Boolean): HomeFeed {
        fun row(key: String): ShelfJson? = rows[key]?.let { runCatching { json.decodeFromString<ShelfJson>(it.json) }.getOrNull() }
        fun photo(name: String) = row(artistKey(name))?.imageUrl

        val becauseOf = recent.firstOrNull()
        val because = row(BECAUSE)?.takeIf { it.seed == becauseOf?.id }
        val similar = row(SIMILAR)
        return HomeFeed(
            mixes = row(MIXES)?.mixes.orEmpty().map { mix -> Mix(mix.title, mix.artists, mix.tracks.map { it.toTrack() }) },
            quickPicks = HomeRules.quickPicks(recent),
            becauseOf = becauseOf,
            because = because?.tracks?.map { it.toTrack() },
            topArtists = HomeRules.topArtists(counts).map { ArtistCard(it.name, photo(it.name) ?: it.cover) },
            similarArtists = similar?.artists?.map { ArtistCard(it, photo(it)) },
            onRepeat = HomeRules.onRepeat(counts),
            newReleases = row(NEW_RELEASES)?.albums?.map { it.toCollection() },
            trending = row(TRENDING)?.tracks?.map { it.toTrack() },
            discovery = DiscoveryRow.entries.associateWith { d -> row(discoveryKey(d))?.tracks?.map { it.toTrack() } },
            refreshing = busy,
        )
    }

    /**
     * Fetches the rows that are stale (or all of them when [force]). Rows fill in one by
     * one as they arrive; a failed row keeps what it had.
     */
    suspend fun refresh(force: Boolean = false) {
        if (refreshing.value) return
        refreshing.value = true
        try {
            coroutineScope {
                val gate = Semaphore(PARALLEL)
                val now = System.currentTimeMillis()
                val recent = history.recent.first()
                val counts = history.mostPlayed.first()
                suspend fun stale(key: String, maxAge: Long) =
                    force || shelves.get(key)?.let { !HomeRules.isFresh(it.savedAt, now, maxAge) } ?: true

                // Personal rows first: they matter most.
                val personal = launch {
                    val radios = mutableListOf<Track>()
                    recent.firstOrNull()?.let { seed ->
                        val saved = shelves.get(BECAUSE)?.let { decode(it) }
                        if (force || saved?.seed != seed.id || stale(BECAUSE, THREE_HOURS)) {
                            gate.withPermit {
                                fetch(BECAUSE) {
                                    val related = sources.forItem(seed.id).related(seed.id).take(18)
                                    ShelfJson(seed = seed.id, tracks = related.map { it.toJson() }).takeIf { related.size >= HomeRules.MIN_ROW }
                                }
                            }
                        }
                        shelves.get(BECAUSE)?.let { decode(it) }?.tracks?.mapTo(radios) { it.toTrack() }
                    }
                    radios += refreshMixes(counts, force, gate)
                    refreshArtists(counts, radios, now, force, gate)
                }

                launch {
                    if (stale(TRENDING, THREE_HOURS)) {
                        gate.withPermit {
                            fetch(TRENDING) {
                                val songs = source.sriLankaTrending(LocalDate.now().year)
                                ShelfJson(tracks = songs.map { it.toJson() }).takeIf { songs.size >= HomeRules.MIN_ROW }
                            }
                        }
                    }
                }
                launch {
                    if (stale(NEW_RELEASES, SIX_HOURS)) {
                        gate.withPermit {
                            fetch(NEW_RELEASES) {
                                val year = LocalDate.now().year
                                val albums = HomeSources.interleave(
                                    listOf(source.albums("new albums $year"), source.albums("new album release $year")),
                                ) { it.id }.take(20)
                                ShelfJson(albums = albums.map { it.toJson() }).takeIf { albums.size >= HomeRules.MIN_ROW }
                            }
                        }
                    }
                }
                DiscoveryRow.entries.forEach { row ->
                    launch {
                        val key = discoveryKey(row)
                        if (!stale(key, SIX_HOURS)) return@launch
                        gate.withPermit {
                            fetch(key) {
                                val songs = discoverySongs(row)
                                ShelfJson(tracks = songs.map { it.toJson() }).takeIf { songs.size >= HomeRules.MIN_ROW }
                            }
                        }
                    }
                }
                personal.join()
            }
            // Keep the cache small: rows nobody has refreshed for a month are gone.
            shelves.deleteOlderThan(System.currentTimeMillis() - MONTH)
        } finally {
            refreshing.value = false
        }
    }

    /** Today's Daily Mixes: planned from the history, filled with each plan's radios. */
    private suspend fun refreshMixes(counts: List<PlayCount>, force: Boolean, gate: Semaphore): List<Track> {
        val today = HomeRules.dayOf(System.currentTimeMillis())
        val saved = shelves.get(MIXES)?.let { decode(it) }
        if (!force && saved?.seed == today) return saved.mixes.flatMap { mix -> mix.tracks.map { it.toTrack() } }

        val plans = HomeRules.planMixes(counts, seed = today.hashCode().toLong())
        if (plans.isEmpty()) return emptyList()
        val mixes = coroutineScope {
            plans.map { plan ->
                async {
                    val radios = plan.seeds.take(2).map { seed ->
                        gate.withPermit { runCatching { sources.forItem(seed.id).related(seed.id) }.getOrDefault(emptyList()) }
                    }
                    // The mix opens with your own songs, then the ones like them.
                    HomeRules.mergeRadios(listOf(plan.seeds) + radios, max = 30)
                }
            }.awaitAll()
        }.mapIndexedNotNull { i, tracks ->
            if (tracks.size < MIN_MIX) null else MixJson("Daily Mix ${i + 1}", plans[i].artists, tracks.map { it.toJson() })
        }.mapIndexed { i, mix -> mix.copy(title = "Daily Mix ${i + 1}") }
        if (mixes.isNotEmpty()) save(MIXES, ShelfJson(seed = today, mixes = mixes))
        return mixes.flatMap { mix -> mix.tracks.map { it.toTrack() } }
    }

    /** Photos for the top artists and "Artists you might like" (from the radios). */
    private suspend fun refreshArtists(counts: List<PlayCount>, radios: List<Track>, now: Long, force: Boolean, gate: Semaphore) {
        val top = HomeRules.topArtists(counts).map { it.name }
        if (radios.isNotEmpty() && (force || shelves.get(SIMILAR)?.let { !HomeRules.isFresh(it.savedAt, now, DAY) } != false)) {
            val similar = HomeRules.similarArtists(radios, known = top.toSet())
            if (similar.size >= HomeRules.MIN_ROW) save(SIMILAR, ShelfJson(artists = similar))
        }
        val similar = shelves.get(SIMILAR)?.let { decode(it) }?.artists.orEmpty()
        coroutineScope {
            (top + similar).distinctBy { it.lowercase() }.forEach { name ->
                launch {
                    val key = artistKey(name)
                    val saved = shelves.get(key)
                    if (saved != null && HomeRules.isFresh(saved.savedAt, now, TWO_WEEKS)) return@launch
                    gate.withPermit {
                        fetch(key) { source.artistImage(name)?.let { ShelfJson(imageUrl = it) } }
                    }
                }
            }
        }
    }

    private suspend fun discoverySongs(row: DiscoveryRow): List<Track> {
        val year = LocalDate.now().year
        return when (row) {
            DiscoveryRow.TopIndia -> source.chart("IN")
            DiscoveryRow.GlobalTop -> source.chart("US")
            DiscoveryRow.Tamil -> source.songs("tamil hit songs")
            DiscoveryRow.FreshSinhala -> source.songs("new sinhala songs $year")
            DiscoveryRow.Bollywood -> source.songs("bollywood romantic songs")
            DiscoveryRow.Chill -> source.songs("lofi chill songs")
            DiscoveryRow.Ghazal -> source.songs("ghazal sufi songs")
        }
    }

    /** Songs by the artist called [name], for tapping an artist circle. */
    suspend fun artistSongs(name: String): List<Track> {
        val songs = source.songs(name, limit = 30)
        val theirs = songs.filter { track -> track.artists.any { it.contains(name, ignoreCase = true) } }
        return theirs.ifEmpty { songs }
    }

    /** Runs [load] and saves what it returns. A failure or null keeps the old row. */
    private suspend fun fetch(key: String, load: suspend () -> ShelfJson?) {
        try {
            load()?.let { save(key, it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Home row $key failed: ${e.message}")
        }
    }

    private suspend fun save(key: String, shelf: ShelfJson) =
        shelves.save(ShelfEntity(key, json.encodeToString(ShelfJson.serializer(), shelf), System.currentTimeMillis()))

    private fun decode(entity: ShelfEntity): ShelfJson? = runCatching { json.decodeFromString<ShelfJson>(entity.json) }.getOrNull()

    private companion object {
        const val TAG = "MelodixHome"
        const val BECAUSE = "because"
        const val MIXES = "mixes"
        const val SIMILAR = "similar"
        // "trending" held music videos; the new key makes phones fetch the song versions now.
        const val TRENDING = "trending_songs"
        const val NEW_RELEASES = "new_releases"
        fun discoveryKey(row: DiscoveryRow) = "discovery:${row.key}"
        fun artistKey(name: String) = "artist:${name.lowercase()}"

        const val PARALLEL = 3
        const val MIN_MIX = 8
        const val THREE_HOURS = 3 * 3_600_000L
        const val SIX_HOURS = 6 * 3_600_000L
        const val DAY = 24 * 3_600_000L
        const val TWO_WEEKS = 14 * DAY
        const val MONTH = 30 * DAY
    }
}

/** Small list helpers for the discovery rows. */
internal object HomeSources {
    /** Lists taking turns, each item once (by [keyOf]). */
    fun <T> interleave(lists: List<List<T>>, keyOf: (T) -> Any): List<T> {
        val seen = HashSet<Any>()
        val out = ArrayList<T>()
        val longest = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until longest) for (list in lists) list.getOrNull(i)?.let { if (seen.add(keyOf(it))) out += it }
        return out
    }
}
