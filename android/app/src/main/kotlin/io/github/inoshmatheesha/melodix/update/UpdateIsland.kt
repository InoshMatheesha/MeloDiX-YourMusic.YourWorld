package io.github.inoshmatheesha.melodix.update

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.min
import io.github.inoshmatheesha.melodix.R
import io.github.inoshmatheesha.melodix.core.data.update.AppRelease
import io.github.inoshmatheesha.melodix.core.ui.component.MelodixLoader
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * The update island: when a new Melodix is found, a small black drop falls out of the
 * top of the screen (where the camera is), spreads into a wide pill like water,
 * says "Melodix 3.0.1 is here" for about five seconds, then pulls back into the drop
 * and slips away. Tap it to open Updates; swipe it up to send it away sooner.
 *
 * [release] is the version to tell about (null: nothing to show). [onShown] is called
 * as it starts, so each version is shown only once. With reduce motion it just fades.
 *
 * @param cameraTop where the drop appears (in the status bar, where the camera is).
 * @param top where the spread-out island sits (just under the status bar, so the
 *   clock and battery, which Android draws over the app, stay clear of it).
 */
@Composable
fun UpdateIsland(
    release: AppRelease?,
    cameraTop: Dp,
    top: Dp,
    onShown: (AppRelease) -> Unit,
    onOpen: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var showing by remember { mutableStateOf<AppRelease?>(null) }
    val shown by rememberUpdatedState(onShown)
    LaunchedEffect(release) {
        if (release != null && showing == null) {
            showing = release
            shown(release)
        }
    }
    val current = showing ?: return
    IslandBody(
        release = current,
        cameraTop = cameraTop,
        top = top,
        onOpen = onOpen,
        onGone = { showing = null },
        modifier = modifier,
    )
}

/**
 * The island's moving parts. Sizes are in pixels; [y] is how far it has dripped down
 * from the camera; [content] and [timer] go 0 to 1.
 */
@Stable
private class IslandMotion {
    val y = Animatable(0f)
    val width = Animatable(0f)
    val height = Animatable(0f)
    val content = Animatable(0f)
    val timer = Animatable(1f)

    /** The five seconds of showing; cancelled to send the island away sooner. */
    var hold: Job? = null
}

@Composable
private fun IslandBody(
    release: AppRelease,
    cameraTop: Dp,
    top: Dp,
    onOpen: () -> Unit,
    onGone: () -> Unit,
    modifier: Modifier,
) {
    val reduced = MelodixTheme.motion.reduced
    val accent = MaterialTheme.colorScheme.primary
    val onAccent = MaterialTheme.colorScheme.onPrimary
    val density = LocalDensity.current
    val gone by rememberUpdatedState(onGone)
    val motion = remember(release) { IslandMotion() }

    // How far the drop drips down, from the camera to under the status bar.
    val travel = (top - cameraTop).coerceAtLeast(0.dp)
    BoxWithConstraints(modifier = modifier.fillMaxWidth().padding(top = cameraTop)) {
        val fullWidth = min(maxWidth - 24.dp, MaxWidth)
        val down = with(density) { travel.toPx() }
        val fullW = with(density) { fullWidth.toPx() }
        val fullH = with(density) { FullHeight.toPx() }
        val drop = with(density) { DropSize.toPx() }

        LaunchedEffect(motion) {
            if (reduced) {
                // Reduce motion: the full pill fades in, stays, and fades out.
                motion.y.snapTo(down)
                motion.width.snapTo(fullW)
                motion.height.snapTo(fullH)
                motion.content.animateTo(1f, tween(FADE_MS))
                motion.hold = launch { motion.timer.animateTo(0f, tween(HOLD_MS, easing = LinearEasing)) }
                motion.hold?.join()
                motion.content.animateTo(0f, tween(FADE_MS))
                gone()
                return@LaunchedEffect
            }
            // 1. A drop falls out of the top edge: long at first, then round, with a wobble.
            launch { motion.height.animateTo(drop, DropFall) }
            delay(40)
            motion.width.animateTo(drop, DropRound)
            delay(90)
            // 2. It drips down below the status bar and spreads sideways like water:
            //    thin first, then it fills out.
            launch { motion.y.animateTo(down, Drip) }
            launch { motion.width.animateTo(fullW, Spread) }
            launch {
                delay(90)
                motion.height.animateTo(fullH, Fill)
            }
            delay(230)
            launch { motion.content.animateTo(1f, tween(280)) }
            delay(300)
            // 3. About five seconds to read it; a thin line runs out along the bottom.
            motion.hold = launch { motion.timer.animateTo(0f, tween(HOLD_MS, easing = LinearEasing)) }
            motion.hold?.join()
            // 4. It pulls back together into the drop, rises to the camera and slips away.
            motion.content.animateTo(0f, tween(150))
            launch { motion.y.animateTo(0f, Rise) }
            launch { motion.height.animateTo(drop, PullBack) }
            motion.width.animateTo(drop, PullBackWide)
            launch { motion.width.animateTo(0f, tween(200)) }
            motion.height.animateTo(0f, tween(220))
            gone()
        }

        val dismiss = { motion.hold?.cancel() }
        val press = remember { MutableInteractionSource() }
        val pressed by press.collectIsPressedAsState()
        // A soft squeeze while a finger is on it, like pressing a water balloon.
        val squeeze by animateFloatAsState(if (pressed && !reduced) 0.96f else 1f, spring(0.5f, 600f), label = "squeeze")
        val title = stringResource(R.string.update_island_title, release.version)
        val description = stringResource(R.string.update_island_description, release.version)

        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .size(fullWidth, FullHeight + travel)
                .graphicsLayer {
                    scaleX = squeeze
                    scaleY = squeeze
                    transformOrigin = TransformOrigin(0.5f, 0f)
                }
                .drawBehind { drawIsland(motion, accent) }
                .pointerInput(motion) {
                    detectVerticalDragGestures { change, amount ->
                        if (amount < -SwipeAwayPx) {
                            change.consume()
                            dismiss()
                        }
                    }
                }
                .clickable(interactionSource = press, indication = null) {
                    onOpen()
                    dismiss()
                }
                .clearAndSetSemantics {
                    contentDescription = description
                    role = Role.Button
                    liveRegion = LiveRegionMode.Polite
                    testTag = "update_island"
                    onClick {
                        onOpen()
                        dismiss()
                        true
                    }
                },
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(FullHeight)
                    // The words only show inside the island's shape, and only once it has spread.
                    .graphicsLayer {
                        translationY = motion.y.value
                        clip = true
                        // Read here, so the outline follows the island as it changes size.
                        this.shape = IslandShape(motion.width.value, motion.height.value)
                        alpha = motion.content.value
                        val grow = 0.92f + 0.08f * motion.content.value
                        scaleX = grow
                        scaleY = grow
                    }
                    .padding(start = 12.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                // The Melodix logo, its bars bouncing, glowing in the accent on dark glass.
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Brush.verticalGradient(listOf(accent.copy(alpha = 0.30f), accent.copy(alpha = 0.12f)))),
                    contentAlignment = Alignment.Center,
                ) {
                    MelodixLoader(color = accent, modifier = Modifier.width(26.dp), description = "")
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        stringResource(R.string.update_island_text),
                        style = MaterialTheme.typography.bodySmall,
                        color = Color.White.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(CircleShape)
                        .background(accent)
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                ) {
                    Text(
                        stringResource(R.string.update_island_button),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = onAccent,
                    )
                }
            }
        }
    }
}

/** Where an island of [width] x [height] is drawn in its box: centred, [y] below the top edge. */
private fun islandRect(width: Float, height: Float, boxWidth: Float, y: Float = 0f): Rect {
    val w = width.coerceAtLeast(0f)
    val h = height.coerceAtLeast(0f)
    val left = (boxWidth - w) / 2f
    return Rect(left, y, left + w, y + h)
}

/** The island's outline at one size, for clipping the words to it. */
private data class IslandShape(val width: Float, val height: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val r = islandRect(width, height, size.width)
        val radius = minOf(r.width, r.height) / 2f
        return Outline.Rounded(RoundRect(r, CornerRadius(radius)))
    }
}

/**
 * The island: a glow of the accent around it, the black body, light on its rim
 * (strongest at the top left, like the tab bar's drop), a shine spot, and the line
 * that counts down the time left.
 */
private fun DrawScope.drawIsland(motion: IslandMotion, accent: Color) {
    val r = islandRect(motion.width.value, motion.height.value, size.width, motion.y.value)
    if (r.width <= 0.5f || r.height <= 0.5f) return
    val radius = minOf(r.width, r.height) / 2f
    val shown = motion.content.value
    // The glow: two soft rings of the accent, only once it has spread.
    if (shown > 0f) {
        for ((grow, alpha) in GlowRings) {
            val g = grow.dp.toPx()
            drawRoundRect(
                color = accent.copy(alpha = alpha * shown),
                topLeft = Offset(r.left - g, r.top - g),
                size = Size(r.width + 2 * g, r.height + 2 * g),
                cornerRadius = CornerRadius(radius + g),
            )
        }
    }
    // The body: black like the camera's island, a touch lighter at the top.
    drawRoundRect(
        brush = Brush.verticalGradient(listOf(Color(0xFF16161A), Color(0xFF050506)), startY = r.top, endY = r.bottom),
        topLeft = r.topLeft,
        size = r.size,
        cornerRadius = CornerRadius(radius),
    )
    // The rim.
    drawRoundRect(
        brush = Brush.linearGradient(
            0f to Color.White.copy(alpha = 0.40f),
            0.45f to Color.White.copy(alpha = 0.05f),
            1f to Color.White.copy(alpha = 0.18f),
            start = r.topLeft,
            end = r.bottomRight,
        ),
        topLeft = r.topLeft,
        size = r.size,
        cornerRadius = CornerRadius(radius),
        style = Stroke(width = 1.dp.toPx()),
    )
    // The shine spot near the top left.
    drawRoundRect(
        brush = Brush.radialGradient(
            0f to Color.White.copy(alpha = 0.10f),
            1f to Color.Transparent,
            center = Offset(r.left + r.width * 0.25f, r.top + r.height * 0.2f),
            radius = r.height,
        ),
        topLeft = r.topLeft,
        size = r.size,
        cornerRadius = CornerRadius(radius),
    )
    // The time left: a thin accent line along the bottom, shrinking toward the middle.
    if (shown > 0f) {
        val inset = radius * 0.9f
        val full = r.width - 2 * inset
        val len = full * motion.timer.value
        val y = r.bottom - 3.dp.toPx()
        drawLine(
            color = accent.copy(alpha = 0.85f * shown),
            start = Offset(r.center.x - len / 2f, y),
            end = Offset(r.center.x + len / 2f, y),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
        )
    }
}

/** The drop's size while it is round. */
private val DropSize = 30.dp

/** The spread-out island. */
private val FullHeight = 64.dp
private val MaxWidth = 400.dp

/** How long it stays spread out (ms). */
private const val HOLD_MS = 5_000

/** Fade in and out with reduce motion (ms). */
private const val FADE_MS = 220

/** An upward drag this long (px per move) sends it away. */
private const val SwipeAwayPx = 6f

/** The accent glow: how far out each ring reaches (dp) and how strong it is. */
private val GlowRings = listOf(7f to 0.07f, 3.5f to 0.14f)

/** Falling out of the top: fast, bouncy. */
private val DropFall = spring<Float>(dampingRatio = 0.45f, stiffness = 520f)

/** Rounding off a moment later, softer, so it wobbles like a drop. */
private val DropRound = spring<Float>(dampingRatio = 0.5f, stiffness = 320f)

/** Dripping down from the camera: soft, settling with a small bounce. */
private val Drip = spring<Float>(dampingRatio = 0.6f, stiffness = 200f)

/** Rising back to the camera: quick and firm. */
private val Rise = spring<Float>(dampingRatio = 0.85f, stiffness = 380f)

/** Spreading sideways: quick, a little overshoot. */
private val Spread = spring<Float>(dampingRatio = 0.62f, stiffness = 190f)

/** Filling out after it: slower, with a jelly bounce. */
private val Fill = spring<Float>(dampingRatio = 0.5f, stiffness = 170f)

/** Pulling back: firm. */
private val PullBack = spring<Float>(dampingRatio = 0.8f, stiffness = 420f)
private val PullBackWide = spring<Float>(dampingRatio = 0.72f, stiffness = 260f)
