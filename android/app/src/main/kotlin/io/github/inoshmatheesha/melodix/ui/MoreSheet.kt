package io.github.inoshmatheesha.melodix.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.component.GlassSheet
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixChrome
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.navigation.MelodixPage

/**
 * The More sheet: every page that is not in the tab bar. It springs up from the
 * More tab above the bar, with a dimmed backdrop; tap outside or press back to close.
 */
@Composable
fun BoxScope.MoreSheet(
    visible: Boolean,
    pages: List<MelodixPage>,
    currentPage: MelodixPage?,
    bottomOffset: Dp,
    onPick: (MelodixPage) -> Unit,
    onDismiss: () -> Unit,
) {
    val motion = MelodixTheme.motion

    AnimatedVisibility(visible = visible, enter = fadeIn(motion.effects()), exit = fadeOut(motion.effects())) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.45f))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = stringResource(io.github.inoshmatheesha.melodix.R.string.more_close),
                    onClick = onDismiss,
                ),
        )
    }

    AnimatedVisibility(
        visible = visible,
        modifier = Modifier
            .align(Alignment.BottomEnd)
            .padding(bottom = bottomOffset, start = MelodixChrome.SideInset, end = MelodixChrome.SideInset),
        // Grows out of the More tab (bottom right corner).
        enter = fadeIn(motion.effects()) +
            scaleIn(motion.spatial(), initialScale = 0.85f, transformOrigin = TransformOrigin(1f, 1f)) +
            slideInVertically(motion.spatial()) { it / 6 },
        exit = fadeOut(motion.effects()) +
            scaleOut(motion.spatial(), targetScale = 0.9f, transformOrigin = TransformOrigin(1f, 1f)) +
            slideOutVertically(motion.spatial()) { it / 8 },
    ) {
        GlassSheet(
            modifier = Modifier
                .width(260.dp)
                .testTag("more_sheet"),
            blurBackdrop = false,
        ) {
            // Grip, like the old sheet.
            Box(
                modifier = Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(bottom = 6.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(Color.White.copy(alpha = 0.25f)),
            )
            pages.forEach { page ->
                MoreRow(page = page, selected = page == currentPage, onClick = { onPick(page) })
            }
        }
    }
}

@Composable
private fun MoreRow(page: MelodixPage, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (selected) MelodixTheme.colors.pressed else Color.Transparent)
            .clickable(role = Role.Button, onClick = onClick)
            .height(52.dp)
            .padding(horizontal = 14.dp)
            .testTag("more_${page.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Icon(
            imageVector = if (selected) page.selectedIcon else page.icon,
            contentDescription = null,
            tint = colors.onSurface,
            modifier = Modifier.size(24.dp),
        )
        Text(stringResource(page.label), style = MaterialTheme.typography.titleMedium)
    }
}
