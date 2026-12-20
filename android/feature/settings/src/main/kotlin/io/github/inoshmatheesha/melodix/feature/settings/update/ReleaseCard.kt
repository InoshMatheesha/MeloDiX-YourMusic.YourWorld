package io.github.inoshmatheesha.melodix.feature.settings.update

import android.content.Intent
import android.net.Uri
import android.text.format.DateUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.automirrored.rounded.TrendingUp
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.data.update.AppRelease
import io.github.inoshmatheesha.melodix.core.data.update.ChangeKind
import io.github.inoshmatheesha.melodix.core.data.update.ReleaseChange
import io.github.inoshmatheesha.melodix.core.data.update.UpdateState
import io.github.inoshmatheesha.melodix.core.ui.component.CardGroup
import io.github.inoshmatheesha.melodix.core.ui.component.MelodixLogo
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.feature.settings.R
import io.github.inoshmatheesha.melodix.feature.settings.formatBytes

/*
 * A new version, shown like the Windows app does: who and when at the top, then up to
 * five highlights (one short line per change, under a coloured tag), "+N more", one big
 * button for what to do now, and a link to the full notes on GitHub. Never the whole
 * release notes.
 */

/** How many changes are listed; the rest are counted ("+3 more in the full notes"). */
private const val SHOWN = 5

@Composable
internal fun ReleaseCard(
    release: AppRelease,
    currentVersion: String,
    state: UpdateState,
    installFailed: Boolean,
    canInstall: Boolean,
    onCheck: () -> Unit,
    onDownload: (AppRelease) -> Unit,
    onCancel: () -> Unit,
    onAllow: () -> Unit,
    onInstall: (UpdateState.Ready) -> Unit,
) {
    val changes = release.changes.ifEmpty { listOf(ReleaseChange(ChangeKind.Improved, stringResource(R.string.updates_fallback_change))) }
    val shown = changes.take(SHOWN)
    val more = changes.size - shown.size
    CardGroup(modifier = Modifier.testTag("updates_release")) {
        Column(modifier = Modifier.padding(18.dp)) {
            Header(release, currentVersion, ready = state is UpdateState.Ready)

            // "HIGHLIGHTS ──── 1 fix · 1 improvement"
            Row(
                modifier = Modifier.padding(top = 22.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    stringResource(R.string.updates_highlights).uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                HorizontalDivider(modifier = Modifier.weight(1f), color = MelodixTheme.colors.card)
                Text(
                    counts(changes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                shown.forEachIndexed { index, change -> ChangeRow(change, index, release.version) }
            }
            if (more > 0) {
                Text(
                    pluralStringResource(R.plurals.updates_more, more, more),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 44.dp, top = 10.dp),
                )
            }

            // What happens now: a word when needed, then the one big button.
            val note = when {
                state is UpdateState.Ready && installFailed -> stringResource(R.string.updates_failed_install)
                state is UpdateState.Ready && canInstall -> stringResource(R.string.updates_ready)
                state is UpdateState.Ready -> stringResource(R.string.updates_allow_text)
                state is UpdateState.Failed -> stringResource(R.string.updates_failed_download)
                else -> null
            }
            if (note != null) {
                Text(
                    note,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 18.dp),
                )
            }
            Box(modifier = Modifier.padding(top = 18.dp)) {
                when (state) {
                    is UpdateState.Downloading -> ProgressButton(state.progress)
                    is UpdateState.Ready ->
                        if (canInstall) BigButton(stringResource(R.string.updates_install_now), Icons.Rounded.CheckCircle, "updates_install") { onInstall(state) }
                        else BigButton(stringResource(R.string.updates_allow), null, "updates_allow", onAllow)
                    is UpdateState.Failed ->
                        BigButton(stringResource(R.string.updates_try_again), null, "updates_retry") {
                            if (state.reason == UpdateState.Reason.Download) onDownload(release) else onCheck()
                        }
                    else -> {
                        val size = release.sizeBytes
                        BigButton(
                            if (size > 0) stringResource(R.string.updates_update_now_size, formatBytes(size)) else stringResource(R.string.updates_update_now),
                            Icons.Rounded.Download,
                            "updates_download",
                        ) { onDownload(release) }
                    }
                }
            }

            // Under the button: Cancel while downloading, else the full notes on GitHub.
            if (state is UpdateState.Downloading) {
                LinkRow(stringResource(R.string.updates_cancel), null, "updates_cancel", onCancel)
            } else {
                val context = LocalContext.current
                val page = release.pageUrl.ifBlank { "https://github.com/InoshMatheesha/MeloDiX-YourMusic.YourWorld/releases" }
                LinkRow(stringResource(R.string.updates_full_notes), Icons.AutoMirrored.Rounded.OpenInNew, "updates_full_notes") {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(page)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                }
            }
        }
    }
}

/** The app's icon with a badge, its new version, and when it came out. */
@Composable
private fun Header(release: AppRelease, currentVersion: String, ready: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Box {
            MelodixLogo(size = 52.dp)
            // Ready: a green tick. Otherwise a download arrow.
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .offset(x = 5.dp, y = 5.dp)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.background)
                    .padding(2.dp)
                    .clip(CircleShape)
                    .background(if (ready) FixedGreen else MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (ready) Icons.Rounded.Check else Icons.Rounded.Download,
                    contentDescription = null,
                    tint = if (ready) Color(0xFF04210D) else MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(13.dp),
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(R.string.updates_release_name, release.version),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.testTag("updates_available"),
            )
            val released = if (release.publishedAtMs > 0) {
                val ago = DateUtils.getRelativeTimeSpanString(
                    release.publishedAtMs, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
                ).toString()
                stringResource(R.string.updates_released, ago)
            } else {
                stringResource(R.string.updates_new_release)
            }
            Text(
                stringResource(R.string.updates_released_line, released, currentVersion),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** One change: a tinted icon, its tag, and the line. Rows come in one after another. */
@Composable
private fun ChangeRow(change: ReleaseChange, index: Int, version: String) {
    val reduced = MelodixTheme.motion.reduced
    val shown = remember(version) { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(version, reduced) {
        if (reduced) shown.snapTo(1f)
        else shown.animateTo(1f, tween(280, delayMillis = 120 + index * 60, easing = FastOutSlowInEasing))
    }
    val color = change.kind.color()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 32.dp)
            .graphicsLayer {
                alpha = shown.value
                translationX = (1f - shown.value) * 10.dp.toPx()
            },
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .padding(top = 2.dp)
                .size(32.dp)
                .clip(CircleShape)
                .background(color.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(change.kind.icon(), contentDescription = null, tint = color, modifier = Modifier.size(17.dp))
        }
        // The tag sits above the line, so the line keeps the whole width on small phones.
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                stringResource(change.kind.tag()).uppercase(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = color,
            )
            Text(
                change.text,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** The main action, full width. */
@Composable
private fun BigButton(text: String, icon: ImageVector?, tag: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(CircleShape)
            .background(colors.primary)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 18.dp)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = colors.onPrimary, modifier = Modifier.size(20.dp))
        Text(text, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold, color = colors.onPrimary, maxLines = 1)
    }
}

/** The button turned into a progress bar while the update downloads. */
@Composable
private fun ProgressButton(progress: Float) {
    val colors = MaterialTheme.colorScheme
    val reduced = MelodixTheme.motion.reduced
    val fill by animateFloatAsState(progress.coerceIn(0f, 1f), if (reduced) tween(0) else tween(300), label = "download")
    val percent = (progress * 100).toInt()
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(CircleShape)
            .background(MelodixTheme.colors.tile)
            .testTag("updates_progress"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .fillMaxWidth(fill)
                .fillMaxHeight()
                .clip(CircleShape)
                .background(colors.primary.copy(alpha = 0.85f)),
        )
        Text(
            if (progress > 0f) stringResource(R.string.updates_downloading, percent) else stringResource(R.string.updates_downloading_plain),
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
            color = if (fill > 0.5f) colors.onPrimary else colors.onSurface,
            modifier = Modifier.padding(vertical = 15.dp),
        )
    }
}

/** A quiet text link under the button. */
@Composable
private fun LinkRow(text: String, icon: ImageVector?, tag: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
            .heightIn(min = 44.dp)
            .clip(RoundedCornerShape(12.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        val color = MaterialTheme.colorScheme.onSurfaceVariant
        Text(text, style = MaterialTheme.typography.labelLarge, color = color)
        if (icon != null) Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(15.dp))
    }
}

/** "1 new feature · 2 fixes". */
@Composable
private fun counts(changes: List<ReleaseChange>): String {
    val parts = mutableListOf<String>()
    for ((kind, plural) in listOf(
        ChangeKind.New to R.plurals.updates_count_new,
        ChangeKind.Fixed to R.plurals.updates_count_fixed,
        ChangeKind.Faster to R.plurals.updates_count_faster,
        ChangeKind.Improved to R.plurals.updates_count_improved,
    )) {
        val n = changes.count { it.kind == kind }
        if (n > 0) parts += pluralStringResource(plural, n, n)
    }
    return parts.joinToString(" · ")
}

private val FixedGreen = Color(0xFF34D27B)

@Composable
private fun ChangeKind.color(): Color = when (this) {
    ChangeKind.New -> MaterialTheme.colorScheme.primary
    ChangeKind.Improved -> Color(0xFF64D2FF)
    ChangeKind.Faster -> Color(0xFFFFB340)
    ChangeKind.Fixed -> FixedGreen
}

private fun ChangeKind.icon(): ImageVector = when (this) {
    ChangeKind.New -> Icons.Rounded.AutoAwesome
    ChangeKind.Improved -> Icons.AutoMirrored.Rounded.TrendingUp
    ChangeKind.Faster -> Icons.Rounded.Speed
    ChangeKind.Fixed -> Icons.Rounded.Check
}

private fun ChangeKind.tag(): Int = when (this) {
    ChangeKind.New -> R.string.updates_tag_new
    ChangeKind.Improved -> R.string.updates_tag_improved
    ChangeKind.Faster -> R.string.updates_tag_faster
    ChangeKind.Fixed -> R.string.updates_tag_fixed
}
