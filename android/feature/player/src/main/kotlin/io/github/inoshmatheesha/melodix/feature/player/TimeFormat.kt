package io.github.inoshmatheesha.melodix.feature.player

/** "3:21", or "1:02:03" for an hour or more. Negative or unknown times show as "0:00". */
internal fun formatClock(ms: Long): String {
    val total = (ms.coerceAtLeast(0) / 1000)
    val h = total / 3600
    val m = total % 3600 / 60
    val s = total % 60
    return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%d:%02d".format(m, s)
}

/** Whole minutes and hours, rounded, for the "x left" text: "45 min", "2 hr 29 min". */
internal fun minutesAndHours(ms: Long): Pair<Long, Long> {
    val minutes = Math.round(ms.coerceAtLeast(0) / 60_000.0)
    return minutes / 60 to minutes % 60
}
