package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixCorners
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/** A calm card for a page with nothing in it yet: icon tile, title and one line of help. */
@Composable
fun EmptyState(
    icon: ImageVector,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
) {
    val spacing = MelodixTheme.spacing
    GlassSurface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = spacing.page, vertical = spacing.l),
        shape = RoundedCornerShape(MelodixCorners.ExtraLarge),
        blurBackdrop = false,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(spacing.xxl),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(spacing.m),
        ) {
            IconTile(icon, size = 56.dp)
            Text(title, style = MaterialTheme.typography.headlineSmall, textAlign = TextAlign.Center)
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
