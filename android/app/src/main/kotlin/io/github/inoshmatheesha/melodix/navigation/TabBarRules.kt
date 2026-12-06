package io.github.inoshmatheesha.melodix.navigation

/**
 * The tab bar rules from the old Melodix: Home is always first and More always
 * last; you pick up to [MAX_CHOSEN_TABS] tabs between them. Every page the bar
 * does not show is in the More sheet, so each one stays a tap or two away.
 */
const val MAX_CHOSEN_TABS = 4

/**
 * Cleans a saved tab choice: keeps only pages from [pool], drops repeats, keeps at
 * most [max]. If nothing valid is left, returns [default].
 */
fun <T> chosenTabs(saved: List<T>?, pool: List<T>, default: List<T>, max: Int = MAX_CHOSEN_TABS): List<T> {
    val cleaned = saved.orEmpty().filter { it in pool }.distinct().take(max)
    return cleaned.ifEmpty { default.take(max) }
}

/** The pages for the More sheet: the pool minus the chosen tabs, in pool order. */
fun <T> morePages(chosen: List<T>, pool: List<T>): List<T> = pool.filter { it !in chosen }
