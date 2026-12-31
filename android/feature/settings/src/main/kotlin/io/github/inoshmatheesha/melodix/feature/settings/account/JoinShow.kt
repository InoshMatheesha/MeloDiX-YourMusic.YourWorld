package io.github.inoshmatheesha.melodix.feature.settings.account

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.data.sync.JoinReport
import io.github.inoshmatheesha.melodix.core.data.sync.SyncDevice
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import io.github.inoshmatheesha.melodix.feature.settings.R
import kotlin.math.roundToInt

private val PhoneLabel = Color(0xFFAED8FF)
private val PcLabel = Color(0xFFFFB59C)

/**
 * The first sync as a small show: this phone's record and the other device's slide into
 * one, then the numbers count up to prove that nothing was lost. [report] is null while
 * it is still working.
 */
@Composable
internal fun JoinShow(report: JoinReport?, onDone: () -> Unit) {
    val spacing = MelodixTheme.spacing
    val reduced = MelodixTheme.motion.reduced
    val alone = report != null && report.others.isEmpty()
    // 0: side by side, 1: one record.
    val together = remember { Animatable(0f) }
    LaunchedEffect(report != null, reduced) {
        if (report == null) return@LaunchedEffect
        if (reduced) together.snapTo(1f) else together.animateTo(1f, tween(1_100, delayMillis = 350, easing = FastOutSlowInEasing))
    }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = spacing.page).testTag("join_show"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(
                when {
                    report == null -> R.string.account_join_title
                    alone -> R.string.account_join_first
                    else -> R.string.account_join_done
                },
            ),
            style = MaterialTheme.typography.headlineMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = spacing.l),
        )
        Records(together = { together.value }, single = alone, spinning = !reduced)
        if (report == null) {
            Text(stringResource(R.string.account_join_safe), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            return@Column
        }
        AnimatedVisibility(visible = together.value > 0.6f, enter = fadeIn() + slideInVertically { it / 6 }) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (alone) {
                    Text(
                        stringResource(R.string.account_join_first_text),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                } else {
                    Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        CountCard(report.likedHere, stringResource(R.string.account_join_here), PhoneLabel, Modifier.weight(1f).fillMaxHeight())
                        val there = if (report.others.all { it == SyncDevice.PC } && report.others.size == 1) R.string.account_join_pc else R.string.account_join_there
                        CountCard(report.likedThere, stringResource(there), PcLabel, Modifier.weight(1f).fillMaxHeight())
                    }
                    Card(Modifier.fillMaxWidth()) {
                        CountUp(report.likedNow, MaterialTheme.typography.headlineSmall) { pluralStringResource(R.plurals.account_join_total, it, it) }
                        if (report.likedOnBoth > 0) {
                            Text(pluralStringResource(R.plurals.account_join_both, report.likedOnBoth, report.likedOnBoth), style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                        }
                        if (report.listsNow > 0) {
                            Text(
                                pluralStringResource(R.plurals.account_join_lists, report.listsNow, report.listsNow),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                    Text(stringResource(R.string.account_join_safe), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(4.dp))
                WideButton(
                    text = stringResource(R.string.account_join_continue),
                    fill = MaterialTheme.colorScheme.primary,
                    ink = MaterialTheme.colorScheme.onPrimary,
                    onClick = onDone,
                    modifier = Modifier.testTag("join_continue"),
                )
            }
        }
    }
}

@Composable
private fun Card(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Column(
        modifier = modifier.clip(RoundedCornerShape(20.dp)).background(MelodixTheme.colors.card).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) { content() }
}

@Composable
private fun CountCard(count: Int, label: String, color: Color, modifier: Modifier) {
    Card(modifier) {
        CountUp(count, MaterialTheme.typography.headlineSmall, color) { it.toString() }
        Text(label, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
    }
}

@Composable
private fun CountUp(to: Int, style: TextStyle, color: Color = Color.Unspecified, text: @Composable (Int) -> String) {
    val reduced = MelodixTheme.motion.reduced
    val shown = remember { Animatable(0f) }
    LaunchedEffect(to, reduced) { if (reduced) shown.snapTo(to.toFloat()) else shown.animateTo(to.toFloat(), tween(900, easing = FastOutSlowInEasing)) }
    Text(text(shown.value.roundToInt()), style = style.copy(fontWeight = FontWeight.Bold, fontFeatureSettings = "tnum"), color = color, maxLines = 1)
}

/** Two turning records: blue is this phone, peach is the other device. */
@Composable
private fun Records(together: () -> Float, single: Boolean, spinning: Boolean) {
    val turn = if (spinning) {
        rememberInfiniteTransition(label = "records").animateFloat(0f, 360f, infiniteRepeatable(tween(2_600, easing = LinearEasing)), label = "turn")
    } else {
        null
    }
    Canvas(Modifier.fillMaxWidth().height(190.dp)) {
        val radius = size.height * 0.44f
        val p = together()
        val apart = radius * 0.62f * (1f - p)
        val angle = turn?.value ?: 0f
        val middle = center
        if (single) {
            record(middle, radius, angle, PhoneLabel, PhoneLabel)
        } else {
            record(middle - Offset(apart, 0f), radius, angle, PhoneLabel, if (p > 0.98f) PcLabel else PhoneLabel)
            if (p <= 0.98f) record(middle + Offset(apart, 0f), radius, angle + 40f, PcLabel, PcLabel, alpha = 1f - p * 0.5f)
        }
    }
}

private fun DrawScope.record(at: Offset, radius: Float, angle: Float, left: Color, right: Color, alpha: Float = 1f) {
    drawCircle(Color(0xFF070708), radius, at, alpha)
    drawCircle(Color.White.copy(alpha = 0.10f * alpha), radius, at, style = Stroke(1.dp.toPx()))
    for (i in 0..4) drawCircle(Color.White.copy(alpha = 0.08f * alpha), radius * (0.52f + i * 0.095f), at, style = Stroke(1.dp.toPx()))
    rotate(angle, at) {
        val box = Size(radius * 2, radius * 2)
        val corner = at - Offset(radius, radius)
        for (from in listOf(-20f, 160f)) drawArc(Color.White.copy(alpha = 0.07f * alpha), from, 34f, true, corner, box)
        val label = radius * 0.38f
        val small = Size(label * 2, label * 2)
        drawArc(left, 90f, 180f, true, at - Offset(label, label), small, alpha)
        drawArc(right, 270f, 180f, true, at - Offset(label, label), small, alpha)
        drawCircle(Color.White.copy(alpha = 0.6f * alpha), radius * 0.045f, at + Offset(label * 0.55f, 0f))
    }
    drawCircle(Color(0xFF121214), radius * 0.06f, at, alpha)
}
