package io.github.inoshmatheesha.melodix.core.data.wrapped

import io.github.inoshmatheesha.melodix.core.data.db.DailyStatsDao
import io.github.inoshmatheesha.melodix.core.data.db.SongColumns
import io.github.inoshmatheesha.melodix.core.data.db.TrackTotal
import io.github.inoshmatheesha.melodix.core.data.sync.SyncStore
import io.github.inoshmatheesha.melodix.core.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The daily listening stats: plays and time heard, per song per day. The player adds
 * to them as music plays; Wrapped reads them (and updates live as they change).
 */
@Singleton
class ListeningStats internal constructor(
    private val dao: DailyStatsDao,
    private val sync: SyncStore,
    private val scope: CoroutineScope,
    private val zone: () -> ZoneId,
    private val today: () -> LocalDate,
) {
    @Inject
    constructor(dao: DailyStatsDao, sync: SyncStore) : this(
        dao,
        sync,
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        ZoneId::systemDefault,
        { LocalDate.now() },
    )

    /** One more play of [track], on the day it started ([atMs]). */
    fun addPlay(track: Track, atMs: Long) {
        scope.launch { dao.add(WrappedStats.dayOf(atMs, zone()), SongColumns.of(track), plays = 1, listenedMs = 0) }
    }

    /** [heardMs] more of [track] was heard, up to [atMs]. */
    fun addTime(track: Track, heardMs: Long, atMs: Long) {
        if (heardMs <= 0) return
        scope.launch { dao.add(WrappedStats.dayOf(atMs, zone()), SongColumns.of(track), plays = 0, listenedMs = heardMs) }
    }

    /** A tab's summary, kept up to date as music plays. */
    fun summary(period: WrappedPeriod): Flow<WrappedSummary> = flow {
        val days = WrappedStats.days(period, today())
        emitAll(
            combine(dao.totals(days.first, days.last), dao.otherTotals(days.first, days.last)) { own, others ->
                WrappedStats.summarize(WrappedStats.together(own.map(::stat), others.map(::stat)))
            },
        )
    }

    private fun stat(row: TrackTotal) = TrackStat(row.song.toTrack(), row.plays, row.listenedMs)

    /** Time heard this year on each device, by device id ("" is this phone). */
    fun yearByDevice(): Flow<Map<String, Long>> = flow {
        val days = WrappedStats.days(WrappedPeriod.Year, today())
        emitAll(dao.perDevice(days.first, days.last).map { rows -> rows.associate { it.device to it.listenedMs } })
    }

    /** The first day anything was heard (for "Since March 2026"). */
    val firstDay: Flow<LocalDate?> = dao.firstDay().map { day -> day?.let { LocalDate.ofEpochDay(it.toLong()) } }

    /** Wrapped's "Reset stats": every play and minute counted so far is forgotten, on your other devices too when signed in. */
    suspend fun reset() {
        sync.statsReset()
        dao.clear()
    }
}
