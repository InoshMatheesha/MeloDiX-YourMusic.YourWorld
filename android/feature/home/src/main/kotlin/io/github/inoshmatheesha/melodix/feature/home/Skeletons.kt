package io.github.inoshmatheesha.melodix.feature.home

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.component.SkeletonBox
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/** A sideways row of placeholder cards (cover + two text lines); round for artists. */
@Composable
internal fun CardRowSkeleton(
    cardSize: Dp,
    round: Boolean = false,
    count: Int = 6,
    state: LazyListState = rememberLazyListState(),
) {
    val spacing = MelodixTheme.spacing
    LazyRow(
        state = state,
        contentPadding = PaddingValues(horizontal = spacing.page),
        horizontalArrangement = Arrangement.spacedBy(spacing.l),
    ) {
        items(count) {
            Column(
                modifier = Modifier.width(cardSize),
                horizontalAlignment = if (round) Alignment.CenterHorizontally else Alignment.Start,
            ) {
                SkeletonBox(
                    modifier = Modifier.size(cardSize),
                    shape = if (round) CircleShape else RoundedCornerShape(MelodixCorners.Large),
                )
                SkeletonBox(
                    modifier = Modifier
                        .padding(top = spacing.m)
                        .width(cardSize * 0.72f)
                        .height(14.dp),
                    shape = CircleShape,
                )
                if (!round) {
                    SkeletonBox(
                        modifier = Modifier
                            .padding(top = 6.dp)
                            .width(cardSize * 0.46f)
                            .height(12.dp),
                        shape = CircleShape,
                    )
                }
            }
        }
    }
}
