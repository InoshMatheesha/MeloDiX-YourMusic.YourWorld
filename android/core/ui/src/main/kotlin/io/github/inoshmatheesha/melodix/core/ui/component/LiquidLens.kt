package io.github.inoshmatheesha.melodix.core.ui.component

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.animation.core.FloatSpringSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.inoshmatheesha.melodix.core.ui.theme.MelodixTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.max

/**
 * The shape of the tab bar's lens. At rest it is a flat dark pill under the selected tab;
 * touched, it lifts into clear glass a little bigger than the bar, and keeps its shape
 * while it slides (glass, not a drop: it hardly stretches).
 */
internal object LiquidLens {
    /** Space between the resting pill and the edge of the bar, in dp. */
    const val INSET = 4f

    /** Lifted, the lens is this much taller than the bar... */
    const val TALL = 1.16f

    /** ...this much wider than its tab... */
    const val WIDE = 1.22f

    /** ...and never narrower than this many times its height, so it stays a lying pill. */
    const val MIN_RATIO = 1.25f

    /** What is under the lifted lens looks this much bigger. */
    const val ZOOM = 1.2f

    /** The most it stretches sideways, at [FULL_SPEED] tabs a second. */
    const val STRETCH = 0.06f
    const val FULL_SPEED = 14f

    /**
     * @param position where it is, in tabs (1.5f = half way between the second and third).
     * @param lift 0 = resting, 1 = lifted. @param speed in tabs a second.
     * @param tab a tab's width. @param inset the bar's inner margin.
     * @param barHeight the bar's height now.
     * @param fold 1 = the bar is folded into a circle: a round dot fills it.
     */
    fun frame(position: Float, lift: Float, speed: Float, tab: Float, inset: Float, barHeight: Float, fold: Float): Frame {
        val up = lift.coerceIn(0f, 1f) * (1f - fold)
        val restHeight = barHeight - inset * 2f
        val restWidth = tab + (restHeight - tab) * fold
        val tall = barHeight * TALL
        val wide = max(tab * WIDE, tall * MIN_RATIO)
        val stretch = STRETCH * (abs(speed) / FULL_SPEED).coerceIn(0f, 1f) * up
        return Frame(
            centerX = inset + (position + 0.5f) * tab,
            centerY = barHeight / 2f,
            halfWidth = (restWidth + (wide - restWidth) * up) * (1f + stretch) / 2f,
            halfHeight = (restHeight + (tall - restHeight) * up) * (1f - stretch / 2f) / 2f,
            lift = up,
        )
    }

    /** @property magnify how much bigger things look under it when lifted. */
    data class Frame(
        val centerX: Float,
        val centerY: Float,
        val halfWidth: Float,
        val halfHeight: Float,
        val lift: Float,
        val magnify: Float = ZOOM,
    ) {
        val topLeft get() = Offset(centerX - halfWidth, centerY - halfHeight)
        val size get() = Size(halfWidth * 2f, halfHeight * 2f)
        val corner get() = CornerRadius(minOf(halfWidth, halfHeight))
        val zoom get() = 1f + (magnify - 1f) * lift
    }
}

/** Where the lens is and how it moves. Positions are in tabs. */
@Stable
internal class LiquidLensState(start: Int, private val scope: CoroutineScope) {
    val position = Glide(start.toFloat(), scope)
    val lift = Glide(0f, scope)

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
            if (reduced) lift.jumpTo(0f) else lift.to(0f, Sink)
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
        if (!reduced) lift.to(1f, Raise)
    }

    private fun move(to: Float, spring: FloatSpringSpec) {
        if (reduced) position.jumpTo(to) else position.to(to, spring)
    }

    private companion object {
        const val ARRIVE_MS = 120L

        /** From tab to tab: about a quarter of a second, no visible bounce. */
        val Travel = FloatSpringSpec(dampingRatio = 0.88f, stiffness = 420f)
        val Follow = FloatSpringSpec(dampingRatio = 0.95f, stiffness = 2600f)
        val Raise = FloatSpringSpec(dampingRatio = 0.85f, stiffness = 1500f)
        val Sink = FloatSpringSpec(dampingRatio = 1f, stiffness = 700f)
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
    addRoundRect(RoundRect(androidx.compose.ui.geometry.Rect(frame.topLeft, frame.size), frame.corner))
}

/** The dark resting pill. It clears away as the lens lifts, leaving glass. */
internal fun Modifier.lensRest(frame: () -> LiquidLens.Frame): Modifier = drawBehind {
    val f = frame()
    drawRoundRect(Color.Black.copy(alpha = 0.40f * (1f - f.lift)), f.topLeft, f.size, f.corner)
    drawRoundRect(Color.White.copy(alpha = 0.035f * f.lift), f.topLeft, f.size, f.corner)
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
    float bend = (1.0 - sqrt(max(1.0 - t * t, 0.0))) * band * 0.8 * lift;
    // Less up and down than sideways, or the label would mirror along the bottom edge.
    float2 n = v / max(len, 0.001) * float2(1.0, 0.45);

    half4 red   = content.eval(center + (p - n * bend * 0.96) / zoom);
    half4 green = content.eval(center + (p - n * bend) / zoom);
    half4 blue  = content.eval(center + (p - n * bend * 1.04) / zoom);
    half a = max(red.a, max(green.a, blue.a));
    return half4(red.r, green.g, blue.b, a) * half(cover);
}
"""
