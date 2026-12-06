package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.QueueMusic
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * A playlist's cover: one cover when it has one song's art, a 2×2 grid of the first
 * four covers otherwise, and a calm tile with [placeholder] when it is empty.
 */
@Composable
fun CoverCollage(
    covers: List<String>,
    modifier: Modifier = Modifier,
    cornerRadius: Dp,
    placeholder: ImageVector = Icons.AutoMirrored.Rounded.QueueMusic,
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        contentAlignment = Alignment.Center,
    ) {
        when {
            covers.isEmpty() -> Icon(
                placeholder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.fillMaxSize(0.42f),
            )
            covers.size < 4 -> CoverImage(covers.first(), null, Modifier.fillMaxSize(), cornerRadius = cornerRadius)
            else -> Column(Modifier.fillMaxSize()) {
                for (row in 0 until 2) {
                    Row(Modifier.fillMaxWidth().weight(1f)) {
                        for (col in 0 until 2) {
                            CoverImage(
                                model = covers[row * 2 + col],
                                contentDescription = null,
                                cornerRadius = 0.dp,
                                modifier = Modifier.weight(1f).fillMaxSize(),
                            )
                        }
                    }
                }
            }
        }
    }
}
