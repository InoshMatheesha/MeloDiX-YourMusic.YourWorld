package io.github.inoshmatheesha.melodix.feature.home

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.data.radio.Station
import io.github.inoshmatheesha.melodix.core.ui.component.rememberGreeting
import io.github.inoshmatheesha.melodix.feature.home.radio.OnAirButton
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/** How far Home scrolls before the big greeting has faded away completely. */
private val GreetingFadeDistance = 72.dp

/**
 * The top of Home, under the search pill: a big "Good morning" and "Top picks for you",
 * with the radio's On-air button at the end of the line.
 *
 * The greeting follows the scroll (not a timer): as Home scrolls down it fades and
 * moves up a little, and scrolling back reverses it. The small centred title that
 * takes over at the top is drawn by the shell, over the blurred page.
 */
@Composable
internal fun GreetingHeader(listState: LazyListState, onAir: Station?, live: Boolean, onRadio: () -> Unit) {
    val spacing = MelodixTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.page)
            .padding(top = spacing.s, bottom = spacing.s)
            .graphicsLayer {
                // Read while drawing: scrolling only redraws this.
                val p = greetingProgress(listState, GreetingFadeDistance.toPx())
                alpha = 1f - p
                translationY = -p * 20.dp.toPx()
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = rememberGreeting(),
                style = MaterialTheme.typography.headlineLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .semantics { heading() }
                    .testTag("home_greeting"),
            )
            Text(
                text = stringResource(R.string.home_top_picks),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        OnAirButton(onAir = onAir, live = live, onClick = onRadio, modifier = Modifier.padding(start = spacing.s))
    }
}

/** 0 at the top of Home, 1 once it scrolled [distancePx] (or further). */
private fun greetingProgress(state: LazyListState, distancePx: Float): Float =
    if (state.firstVisibleItemIndex > 0) 1f else (state.firstVisibleItemScrollOffset / distancePx).coerceIn(0f, 1f)
