package io.github.inoshmatheesha.melodix.core.ui.component

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixChrome

/**
 * The glass search pill at the top of the app ("Search tracks, artists, or albums...").
 *
 * With [onClick] it is a button that opens Search. Without it, [content] replaces the
 * hint: the Search screen puts its text field there, so the pill seems to come alive.
 */
@Composable
fun SearchPill(
    hint: String,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    blurBackdrop: Boolean = true,
    content: (@Composable RowScope.() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    // Centred, and never wider than SearchBarMaxWidth (a phone held sideways).
    Box(modifier = modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
        GlassSurface(
            modifier = Modifier
                .widthIn(max = MelodixChrome.SearchBarMaxWidth + MelodixChrome.SideInset * 2)
                .fillMaxWidth()
                .padding(horizontal = MelodixChrome.SideInset)
                .then(if (onClick != null) Modifier.pressScale(interaction, pressedScale = 0.98f) else Modifier)
                .height(MelodixChrome.SearchBarHeight)
                .clip(CircleShape)
                .then(
                    if (onClick != null) {
                        Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
                    } else {
                        Modifier
                    },
                ),
            blurBackdrop = blurBackdrop,
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 18.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Icon(Icons.Rounded.Search, contentDescription = null, tint = colors.onSurface, modifier = Modifier.size(24.dp))
                if (content != null) {
                    content()
                } else {
                    Text(
                        text = hint,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}
