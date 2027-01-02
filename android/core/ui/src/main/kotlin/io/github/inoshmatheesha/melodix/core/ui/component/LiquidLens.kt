package io.github.inoshmatheesha.melodix.core.ui.component

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.AccentColors
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixPalette
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.exp

/**
 * The shape of the tab bar's lens, the same as in the Windows app's sidebar. At rest it is
 * a round bubble of coloured glass behind the selected tab's icon; touched, it lifts into a
 * slightly bigger round of clear glass, and keeps its shape while it slides (glass, not a
 * drop: it hardly stretches).
 */
internal object LiquidLens {
    /** The bar's inner margin: the lens never rests closer to its edge, in dp. */
    const val INSET = 4f

    /** The resting bubble and the lifted lens, in dp. In a lower bar both get smaller. */
    const val REST = 55f
    const val LIFTED = 63f

    /** What is under the lifted lens looks this much bigger. */
    const val ZOOM = 1.15f

    /** How strongly the edge bends what is under it, sideways and up and down. */
    val Bend = Offset(0.88f, 0.70f)

    /** The most it stretches sideways, at [FULL_SPEED] tabs a second. */
    const val STRETCH = 0.06f
    const val FULL_SPEED = 14f

    /**
     * @param position where it is, in tabs (1.5f = half way between the second and third).
     * @param lift 0 = resting, 1 = lifted. @param speed in tabs a second.
     * @param pop the bounce as it lands: above 0 wider and flatter, below 0 the other way.
     * @param tab a tab's width. @param inset the bar's inner margin.
     * @param barHeight the bar's height now. @param dp the size of one dp.
     * @param fold 1 = the bar is folded into a circle: the lens stays down.
     */
    fun frame(
        position: Float,
        lift: Float,
        speed: Float,
        pop: Float,
        tab: Float,
        inset: Float,
        barHeight: Float,
        dp: Float,
        fold: Float,
    ): Frame {
        val up = lift.coerceIn(0f, 1f) * (1f - fold)
        val bounce = pop * (1f - up)
        val rest = minOf(REST * dp, barHeight - inset * 2f, tab)
        val size = rest * (1f + (LIFTED / REST - 1f) * up)
        val stretch = STRETCH * (abs(speed) / FULL_SPEED).coerceIn(0f, 1f) * up
        return Frame(
            centerX = inset + (position + 0.5f) * tab,
            centerY = barHeight / 2f,
            halfWidth = size * (1f + stretch) * (1f + bounce) / 2f,
            halfHeight = size * (1f - stretch / 2f) * (1f - bounce * 0.8f) / 2f,
            lift = up,
            bend = Bend,
            pop = bounce,
        )
    }

    /**
     * How far the lens is over tab [index], 0..1. That tab's label makes room: only the
     * icon fits into the round glass.
     */
    fun over(position: Float, index: Int): Float {
        val t = ((0.78f - abs(position - index)) / 0.5f).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    /**
     * @property magnify how much bigger things look under it when lifted.
     * @property bend how strongly its edge bends them, sideways and up and down.
     */
    data class Frame(
        val centerX: Float,
        val centerY: Float,
        val halfWidth: Float,
        val halfHeight: Float,
        val lift: Float,
        val magnify: Float = ZOOM,
        val bend: Offset = Offset(0.8f, 0.36f),
        val pop: Float = 0f,
    ) {
        val center get() = Offset(centerX, centerY)
        val topLeft get() = Offset(centerX - halfWidth, centerY - halfHeight)
        val size get() = Size(halfWidth * 2f, halfHeight * 2f)
        val corner get() = CornerRadius(minOf(halfWidth, halfHeight))
        val zoom get() = 1f + (magnify - 1f) * lift + (pop * 0.9f).coerceAtLeast(0f)
    }
}

/**
 * The colours of the tab bar's glass: Melodix blue, or made from the user's own accent.
 *
 * @property lifted the icon under the lifted glass (at rest it is white).
 */
@Immutable
internal data class LensColors(val top: Color, val bottom: Color, val glow: Color) {
    val lifted = lerp(top, Color.White, 0.45f)
    val halo = lerp(top, Color(0xFF2E8CFF), 0.25f)

    companion object {
        private val Blue = LensColors(Color(0xFF3380FF), Color(0xFF215CF5), Color(0xFF4C8CCC))

        fun of(accent: Color): LensColors {
            if (accent == MelodixPalette.Primary) return Blue
            val hue = AccentColors.hueOf(accent) ?: return Blue
            return LensColors(
                top = Color.hsl(hue, 0.9f, 0.58f),
                bottom = Color.hsl((hue + 5f).mod(360f), 0.8f, 0.50f),
                glow = Color.hsl((hue - 7f).mod(360f), 0.5f, 0.55f),
            )
        }
    }
}

/** Where the lens is and how it moves. Positions are in tabs. */
@Stable
internal class LiquidLensState(start: Int, private val scope: CoroutineScope) {
    val position = Glide(start.toFloat(), scope)
    val lift = Glide(0f, scope)

    /** The bounce as it lands. */
    val pop = Glide(0f, scope)

    /** The flash of light that crosses it as it lands: 0..1, none at the ends. */
    var sweep by mutableFloatStateOf(0f)
        private set

    /** Where it rests, or is on its way to. */
    val target get() = position.target
    var held = false
        private set
    var reduced = false

    private var sinkJob: Job? = null

    /** A finger came down on [tab]: the lens lifts at once and goes there. */
    fun press(tab: Int) {
        held = true
        raise()
        move(tab.toFloat(), Travel)
    }

    /** The finger moves: the lens stays right under it. */
    fun follow(to: Float) = move(to, Follow)

    /** Let go (or the page changed by itself): slide to [tab], then sink back into the bar. */
    fun settle(tab: Int) {
        val fromRest = !held && lift.value < 0.5f
        held = false
        val to = tab.toFloat()
        if (fromRest) raise()
        move(to, Travel)
        sinkJob?.cancel()
        sinkJob = scope.launch {
            // Even a quick tap shows the glass: up first, down only once it has arrived.
            snapshotFlow { abs(position.value - to) < 0.06f && lift.value > lift.target - 0.05f }.first { it }
            if (reduced) {
                lift.jumpTo(0f)
                return@launch
            }
            lift.to(0f, Sink)
            delay(LAND_MS)
            pop.kick(POP_SPEED, Pop)
            animate(0f, 1f, animationSpec = tween(FLASH_MS, easing = LinearEasing)) { now, _ -> sweep = now }
            sweep = 0f
        }
    }

    /**
     * Waits until the lens has all but reached [tab], or [ARRIVE_MS] have gone by. Building
     * a page can hold up a few frames: by then there is no slide left for that to interrupt.
     */
    suspend fun arrive(tab: Int) {
        withTimeoutOrNull(ARRIVE_MS) { snapshotFlow { abs(position.value - tab) < 0.3f }.first { it } }
    }

    private fun raise() {
        sinkJob?.cancel()
        sweep = 0f
        if (!reduced) lift.to(1f, Raise)
    }

    private fun move(to: Float, spring: FloatSpringSpec) {
        if (reduced) position.jumpTo(to) else position.to(to, spring)
    }

    private companion object {
        const val ARRIVE_MS = 120L

        /** From sinking to the bounce, and how long the flash takes. */
        const val LAND_MS = 100L
        const val FLASH_MS = 620
        const val POP_SPEED = 3.4f

        /** From tab to tab: about a quarter of a second, no visible bounce. */
        val Travel = FloatSpringSpec(dampingRatio = 0.88f, stiffness = 420f)
        val Follow = FloatSpringSpec(dampingRatio = 0.95f, stiffness = 2600f)
        val Raise = FloatSpringSpec(dampingRatio = 0.85f, stiffness = 1500f)
        val Sink = FloatSpringSpec(dampingRatio = 1f, stiffness = 700f)
        val Pop = FloatSpringSpec(dampingRatio = 0.32f, stiffness = 520f)
    }
}

/** The lens for a bar whose selected tab is [selected]; it also follows changes made elsewhere (Back). */
@Composable
internal fun rememberLiquidLens(selected: Int): LiquidLensState {
    val scope = rememberCoroutineScope()
    val lens = remember { LiquidLensState(selected, scope) }
    val reduced = MelodixTheme.motion.reduced
    SideEffect { lens.reduced = reduced }
    LaunchedEffect(selected) {
        if (!lens.held && lens.target != selected.toFloat()) lens.settle(selected)
    }
    return lens
}

/** After a tap that changed nothing, the lens goes back to the tab that is really selected. */
internal suspend fun LiquidLensState.returnIfUnselected(selected: () -> Int) {
    delay(600)
    if (!held && target != selected().toFloat()) settle(selected())
}

private fun Path.lens(frame: LiquidLens.Frame) {
    rewind()
    addRoundRect(RoundRect(Rect(frame.topLeft, frame.size), frame.corner))
}

/** The resting bubble of coloured glass and its glow. It clears away as the lens lifts. */
internal fun Modifier.lensRest(frame: () -> LiquidLens.Frame, colors: LensColors): Modifier {
    val path = Path()
    return drawBehind {
        val f = frame()
        val rest = 1f - f.lift
        // A coloured glow around the bubble, a soft shadow under the lifted glass.
        halo(f, colors.halo, (0.42f + 1.4f * f.pop.coerceAtLeast(0f)) * rest, 13.dp.toPx(), 0f)
        halo(f, Color.Black, 0.32f * f.lift, 14.dp.toPx(), 5.dp.toPx())
        drawRoundRect(Color.White.copy(alpha = 0.035f * f.lift), f.topLeft, f.size, f.corner)
        if (rest <= SEEN) return@drawBehind
        drawRoundRect(
            Brush.verticalGradient(
                listOf(colors.top.copy(alpha = 0.52f * rest), colors.bottom.copy(alpha = 0.68f * rest)),
                startY = f.topLeft.y,
                endY = f.topLeft.y + f.size.height,
            ),
            f.topLeft, f.size, f.corner,
        )
        path.lens(f)
        clipPath(path) {
            // Light gathers at the bottom of the glass and shines on its top.
            spot(f, Offset(0f, 0.95f), Size(1.15f, 1.15f), colors.glow, 0.75f * rest) { (1f - it) * (1f - it) }
            spot(f, Offset(0f, -0.72f), Size(0.78f, 0.42f), Color.White, 0.26f * rest) { 1f - it * it * (3f - 2f * it) }
        }
    }
}

/** A soft ring of [color] around the lens, [reach] wide and [fall] lower; nothing under the glass itself. */
private fun DrawScope.halo(f: LiquidLens.Frame, color: Color, strength: Float, reach: Float, fall: Float) {
    if (strength <= SEEN) return
    val radius = f.halfHeight + reach
    val edge = f.halfHeight / radius
    val center = Offset(f.centerX, f.centerY + fall)
    val brush = Brush.radialGradient(
        0f to color.copy(alpha = strength),
        2f * edge - 1f to color.copy(alpha = strength),
        edge to color.copy(alpha = strength * 0.5f),
        edge + (1f - edge) * 0.5f to color.copy(alpha = strength * 0.156f),
        1f to color.copy(alpha = 0f),
        center = center,
        radius = radius,
    )
    val glass = Path().apply { lens(f) }
    clipPath(glass, ClipOp.Difference) {
        scale(f.halfWidth / f.halfHeight, 1f, center) { drawCircle(brush, radius, center) }
    }
}

/** Adds light inside the lens: an oval at [at] with radii [reach], both in half lens sizes, fading out by [fade]. */
private fun DrawScope.spot(f: LiquidLens.Frame, at: Offset, reach: Size, color: Color, strength: Float, fade: (Float) -> Float) {
    val center = Offset(f.centerX + at.x * f.halfWidth, f.centerY + at.y * f.halfHeight)
    val radius = reach.height * f.halfHeight
    val stops = Array(6) { (it / 5f) to color.copy(alpha = strength * fade(it / 5f)) }
    scale(reach.width * f.halfWidth / radius, 1f, center) {
        drawCircle(Brush.radialGradient(*stops, center = center, radius = radius), radius, center, blendMode = BlendMode.Plus)
    }
}

/** Colours what the lens shows: white on the resting bubble, the accent under the lifted glass. */
internal fun Modifier.lensInk(frame: () -> LiquidLens.Frame, colors: LensColors): Modifier {
    val paint = Paint()
    return drawWithContent {
        val f = frame()
        paint.colorFilter = ColorFilter.tint(lerp(Color.White, colors.lifted, f.lift))
        val canvas = drawContext.canvas
        canvas.saveLayer(Rect(f.topLeft, f.size), paint)
        drawContent()
        canvas.restore()
    }
}

/** What lies on top of the resting bubble: its bright edge, and the flash of light as it lands. */
internal fun Modifier.lensShine(frame: () -> LiquidLens.Frame, sweep: () -> Float): Modifier {
    val path = Path()
    return drawBehind {
        val f = frame()
        val flash = sweep()
        if (flash > 0f && flash < 1f) {
            // A slanted band of light from the top left to the bottom right.
            val slope = Offset(0.75f, 1f) * (1.15f / (f.halfWidth + f.halfHeight))
            val along = slope / slope.getDistanceSquared()
            val middle = -1.5f + 3f * flash
            val stops = Array(9) {
                val s = (it / 8f - 0.5f) * 0.7f
                (it / 8f) to Color(0xFF8CADCC).copy(alpha = if (it == 0 || it == 8) 0f else exp(-26f * s * s))
            }
            path.lens(f)
            clipPath(path) {
                drawRect(
                    Brush.linearGradient(*stops, start = f.center + along * (middle - 0.35f), end = f.center + along * (middle + 0.35f)),
                    f.topLeft, f.size,
                    blendMode = BlendMode.Plus,
                )
            }
        }
        val rest = 1f - f.lift
        if (rest <= SEEN) return@drawBehind
        val line = 1.dp.toPx()
        val ice = Color(0xFFE0F2FF)
        drawRoundRect(
            brush = Brush.linearGradient(
                0f to ice.copy(alpha = 0.85f * rest),
                0.3f to ice.copy(alpha = 0.24f * rest),
                0.7f to ice.copy(alpha = 0.24f * rest),
                1f to ice.copy(alpha = 0.75f * rest),
                start = f.topLeft + Offset(f.halfWidth * 0.65f, 0f),
                end = f.topLeft + Offset(f.halfWidth * 1.35f, f.size.height),
            ),
            topLeft = f.topLeft + Offset(line / 2f, line / 2f),
            size = Size(f.size.width - line, f.size.height - line),
            cornerRadius = CornerRadius(f.corner.x - line / 2f),
            style = Stroke(line),
        )
    }
}

/** Leaves out what the lens covers: the lens shows its own copy there. */
internal fun Modifier.lensHole(frame: () -> LiquidLens.Frame): Modifier {
    val path = Path()
    return drawWithContent {
        path.lens(frame())
        clipPath(path, ClipOp.Difference) { this@drawWithContent.drawContent() }
    }
}

/**
 * Shows this content only through the lens: enlarged, and on Android 13+ bent at the
 * edge with colour fringes, like real glass. Older phones get the enlarged part only.
 *
 * @param frost how much the lifted glass blurs what is under it (Android 12+). Above 0 the
 * glass is not clear, so it needs [frostVeil] over it.
 */
@Composable
internal fun Modifier.throughLens(frame: () -> LiquidLens.Frame, frost: Dp = 0.dp): Modifier =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        val shader = remember { RuntimeShader(LensShader) }
        graphicsLayer { renderEffect = lensEffect(shader, frame(), frost.toPx()) }
    } else {
        val path = remember { Path() }
        drawWithContent {
            val f = frame()
            path.lens(f)
            clipPath(path) {
                scale(f.zoom, Offset(f.centerX, f.centerY)) { this@drawWithContent.drawContent() }
            }
        }.graphicsLayer {
            val blurs = frost > 0.dp && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && frame().lift > SEEN
            renderEffect = if (blurs) BlurEffect(frost.toPx(), frost.toPx(), TileMode.Decal) else null
        }
    }

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private fun lensEffect(shader: RuntimeShader, f: LiquidLens.Frame, blur: Float): androidx.compose.ui.graphics.RenderEffect {
    shader.setFloatUniform("center", f.centerX, f.centerY)
    shader.setFloatUniform("halfSize", f.halfWidth, f.halfHeight)
    shader.setFloatUniform("zoom", f.zoom)
    shader.setFloatUniform("lift", f.lift)
    shader.setFloatUniform("bend", f.bend.x, f.bend.y)
    val lens = RenderEffect.createRuntimeShaderEffect(shader, "content")
    // At rest the lens is covered, so there is nothing to blur.
    if (blur <= 0f || f.lift <= SEEN) return lens.asComposeRenderEffect()
    val frosted = RenderEffect.createBlurEffect(blur, blur, Shader.TileMode.DECAL)
    return RenderEffect.createChainEffect(lens, frosted).asComposeRenderEffect()
}

/**
 * The milky white of frosted glass, with a little of [tint] or it looks grey on a dark page.
 * Phones that cannot blur (before Android 12) get a solid knob: a sharp track would show through.
 */
internal fun Modifier.frostVeil(frame: () -> LiquidLens.Frame, tint: Color): Modifier = drawBehind {
    val f = frame()
    if (f.lift <= SEEN) return@drawBehind
    val (top, bottom) = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) 0.62f to 0.44f else 1f to 1f
    val y = f.centerY - f.halfHeight
    drawRoundRect(
        Brush.verticalGradient(
            listOf(
                lerp(Color.White, tint, 0.3f).copy(alpha = top * f.lift),
                lerp(Color.White, tint, 0.6f).copy(alpha = bottom * f.lift),
            ),
            startY = y,
            endY = y + f.size.height,
        ),
        f.topLeft, f.size, f.corner,
    )
}

/** Lifted less than this, the glass cannot be seen yet. */
private const val SEEN = 0.01f

/** The bright edge of the lifted glass; with [fringe] a little blue on one side and warm on the other. */
internal fun Modifier.lensRim(frame: () -> LiquidLens.Frame, fringe: Boolean = true): Modifier = drawBehind {
    val f = frame()
    if (f.lift <= SEEN) return@drawBehind
    val left = f.centerX - f.halfWidth
    val top = f.centerY - f.halfHeight
    drawRoundRect(
        brush = Brush.verticalGradient(
            0f to Color.White.copy(alpha = 0.42f * f.lift),
            0.3f to Color.White.copy(alpha = 0.10f * f.lift),
            0.7f to Color.White.copy(alpha = 0.08f * f.lift),
            1f to Color.White.copy(alpha = 0.34f * f.lift),
            startY = top,
            endY = top + f.size.height,
        ),
        topLeft = f.topLeft, size = f.size, cornerRadius = f.corner,
        style = Stroke(1.dp.toPx()),
    )
    if (!fringe) return@drawBehind
    drawRoundRect(
        brush = Brush.horizontalGradient(
            0f to Color(0xFF5AA8FF).copy(alpha = 0.26f * f.lift),
            0.35f to Color.Transparent,
            0.65f to Color.Transparent,
            1f to Color(0xFFFFA45A).copy(alpha = 0.20f * f.lift),
            startX = left,
            endX = left + f.size.width,
        ),
        topLeft = f.topLeft, size = f.size, cornerRadius = f.corner,
        style = Stroke(1.5.dp.toPx()),
    )
}

/**
 * A pill of glass with a rounded edge. In the middle it only enlarges; near the edge the
 * surface curves away, so light comes from further in, more for blue than for red.
 */
private const val LensShader = """
uniform shader content;
uniform float2 center;
uniform float2 halfSize;
uniform float zoom;
uniform float lift;
uniform float2 bend;

half4 main(float2 xy) {
    float2 p = xy - center;
    float r = min(halfSize.x, halfSize.y);
    float2 core = halfSize - r;
    float2 v = p - clamp(p, -core, core);
    float len = length(v);
    float d = len - r;
    float cover = clamp(0.5 - d, 0.0, 1.0);
    if (cover <= 0.0) return half4(0.0);

    float band = r * 0.36;
    float t = clamp(1.0 + d / band, 0.0, 1.0);
    // How far in the light comes from. Less up and down than sideways, or words would
    // mirror along the bottom edge.
    float2 in_ = v / max(len, 0.001) * bend * (1.0 - sqrt(max(1.0 - t * t, 0.0))) * band * lift;

    half4 red   = content.eval(center + (p - in_ * 0.96) / zoom);
    half4 green = content.eval(center + (p - in_) / zoom);
    half4 blue  = content.eval(center + (p - in_ * 1.04) / zoom);
    half a = max(red.a, max(green.a, blue.a));
    return half4(red.r, green.g, blue.b, a) * half(cover);
}
"""
