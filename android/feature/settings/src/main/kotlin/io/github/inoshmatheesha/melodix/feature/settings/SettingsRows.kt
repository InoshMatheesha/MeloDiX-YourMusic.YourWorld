package io.github.inoshmatheesha.melodix.feature.settings

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.model.Accent
import io.github.inoshmatheesha.melodix.core.ui.component.IconTile
import io.github.inoshmatheesha.melodix.core.ui.theme.AccentColors
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme

/** A setting that is on or off: icon tile, title, subtitle and a switch. The whole row toggles. */
@Composable
internal fun SwitchRow(
    title: String,
    icon: ImageVector,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    tag: String,
    subtitle: String? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .testTag(tag)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        IconTile(icon = icon)
        RowText(title, subtitle, Modifier.weight(1f))
        // The row does the toggling, so the switch itself only shows the state.
        Switch(checked = checked, onCheckedChange = null)
    }
}

/** A slider with its title and current value, under the row above it. */
@Composable
internal fun SliderRow(
    title: String,
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    tag: String,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(start = TEXT_START, end = 18.dp, top = 6.dp, bottom = 8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Text(valueText, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        }
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            modifier = Modifier.fillMaxWidth().testTag(tag),
        )
    }
}

/** A slider with its value at the right (inside a [BlockRow]). */
@Composable
internal fun InlineSlider(
    valueText: String,
    value: Float,
    onValueChange: (Float) -> Unit,
    tag: String,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Slider(
            value = value,
            onValueChange = onValueChange,
            valueRange = valueRange,
            steps = steps,
            onValueChangeFinished = onValueChangeFinished,
            modifier = Modifier.weight(1f).testTag(tag),
        )
        Text(
            valueText,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End,
            modifier = Modifier.widthIn(min = 52.dp),
        )
    }
}

/** A title and subtitle above a full-width control (a choice of pills, colours, ...). */
@Composable
internal fun BlockRow(
    title: String,
    icon: ImageVector,
    subtitle: String? = null,
    content: @Composable () -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            IconTile(icon = icon)
            RowText(title, subtitle, Modifier.weight(1f))
        }
        Box(modifier = Modifier.padding(start = TEXT_START, end = 14.dp, top = 10.dp)) { content() }
    }
}

/** The fixed accent colours as a row of round swatches; the chosen one has a ring and a tick. */
@Composable
internal fun AccentPicker(selected: Accent, onSelect: (Accent) -> Unit) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Accent.entries.forEach { accent ->
            val isSelected = accent == selected
            val motion = MelodixTheme.motion
            val ring by animateColorAsState(if (isSelected) Color.White else Color.Transparent, motion.effects(), label = "ring")
            val tick by animateFloatAsState(if (isSelected) 1f else 0f, motion.bouncy(), label = "tick")
            val name = stringResource(accentName(accent))
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .border(2.dp, ring, CircleShape)
                    .padding(4.dp)
                    .clip(CircleShape)
                    .background(AccentColors.primaryFor(accent.hue))
                    .selectable(selected = isSelected, role = Role.RadioButton, onClick = { onSelect(accent) })
                    .semantics { contentDescription = name }
                    .testTag("settings_accent_${accent.name.lowercase()}"),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.Check,
                    contentDescription = null,
                    tint = Color.Black.copy(alpha = 0.75f),
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer {
                            alpha = tick.coerceIn(0f, 1f)
                            scaleX = tick
                            scaleY = tick
                        },
                )
            }
        }
    }
}

private fun accentName(accent: Accent): Int = when (accent) {
    Accent.Blue -> R.string.settings_accent_blue
    Accent.Purple -> R.string.settings_accent_purple
    Accent.Pink -> R.string.settings_accent_pink
    Accent.Red -> R.string.settings_accent_red
    Accent.Orange -> R.string.settings_accent_orange
    Accent.Green -> R.string.settings_accent_green
    Accent.Teal -> R.string.settings_accent_teal
}

@Composable
private fun RowText(title: String, subtitle: String?, modifier: Modifier) {
    Column(modifier = modifier) {
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The section title above a card group. */
@Composable
internal fun GroupTitle(text: String) {
    val spacing = MelodixTheme.spacing
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(start = spacing.page + spacing.xs, top = spacing.xl, bottom = spacing.s),
    )
}

/** "12.4 MB" */
internal fun formatBytes(bytes: Long): String = when {
    bytes >= 1024L * 1024 * 1024 -> "%.1f GB".format(bytes / (1024.0 * 1024 * 1024))
    bytes >= 1024L * 1024 -> "%.1f MB".format(bytes / (1024.0 * 1024))
    bytes >= 1024L -> "%d KB".format(bytes / 1024)
    else -> "$bytes B"
}

/** Text under a row's icon tile lines up with the row titles (14 + 40 + 14). */
internal val TEXT_START = 68.dp
