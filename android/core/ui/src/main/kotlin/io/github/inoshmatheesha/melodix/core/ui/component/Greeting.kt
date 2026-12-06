package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import io.github.inoshmatheesha.melodix.core.ui.R
import java.time.LocalTime

/**
 * "Good morning", "Good afternoon" or "Good evening" for the time of day. Home's big
 * title and the small sticky one use the same words.
 */
@Composable
fun rememberGreeting(): String {
    val hour = remember { LocalTime.now().hour }
    return stringResource(greetingFor(hour))
}

/** Morning 5–11, afternoon 12–16, evening the rest. */
fun greetingFor(hour: Int): Int = when (hour) {
    in 5..11 -> R.string.core_ui_good_morning
    in 12..16 -> R.string.core_ui_good_afternoon
    else -> R.string.core_ui_good_evening
}
