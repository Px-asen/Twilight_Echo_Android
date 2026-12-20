package com.twilightecho.android.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.twilightecho.android.ui.theme.Echo
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/*
 * The Dusk shape and motion vocabulary. Every sheet, cover and card is a rounded rectangle with
 * continuous corners; the one ornament the app allows itself is the echo: concentric rings, the
 * shape a sound makes as it travels.
 */

/**
 * A rounded rectangle with continuous corners. Each corner leaves its straight edges along a cubic
 * before it bends into the arc, so curvature never jumps where an edge meets a corner: the soft,
 * squircle-like profile of a well-made object rather than a pill pressed onto a box. [smoothing] 0
 * is a plain rounded rectangle; 0.6 is the familiar continuous corner.
 */
@Immutable
class SmoothCornerShape(
    private val topStart: Dp,
    private val topEnd: Dp = topStart,
    private val bottomEnd: Dp = topStart,
    private val bottomStart: Dp = topStart,
    private val smoothing: Float = 0.6f
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val rtl = layoutDirection == LayoutDirection.Rtl
        val tl = with(density) { (if (rtl) topEnd else topStart).toPx() }
        val tr = with(density) { (if (rtl) topStart else topEnd).toPx() }
        val br = with(density) { (if (rtl) bottomStart else bottomEnd).toPx() }
        val bl = with(density) { (if (rtl) bottomEnd else bottomStart).toPx() }
        if (size.width <= 0f || size.height <= 0f || tl + tr + br + bl <= 0f) return Outline.Rectangle(size.toRect())
        return Outline.Generic(smoothRectPath(size.width, size.height, tl, tr, br, bl, smoothing))
    }

    override fun equals(other: Any?): Boolean = other is SmoothCornerShape && other.topStart == topStart &&
        other.topEnd == topEnd && other.bottomEnd == bottomEnd && other.bottomStart == bottomStart && other.smoothing == smoothing

    override fun hashCode(): Int =
        (((topStart.hashCode() * 31 + topEnd.hashCode()) * 31 + bottomEnd.hashCode()) * 31 + bottomStart.hashCode()) * 31 +
            smoothing.hashCode()

    override fun toString(): String = "SmoothCornerShape($topStart, $topEnd, $bottomEnd, $bottomStart, $smoothing)"
}

/** One corner's geometry, after Figma's corner smoothing: the run [p] along each edge, cubic handles and the arc. */
private class CornerGeometry(val r: Float, val p: Float, val a: Float, val b: Float, val c: Float, val d: Float, val arc: Float)

private val NoCorner = CornerGeometry(0f, 0f, 0f, 0f, 0f, 0f, 0f)

private fun rad(deg: Float): Float = (deg * PI / 180.0).toFloat()

private fun cornerGeometry(radius: Float, smoothing: Float, budget: Float): CornerGeometry {
    val r = radius.coerceIn(0f, budget)
    if (r <= 0.5f) return NoCorner
    // A corner may not run further than half the shorter side; give up smoothing before radius.
    val s = smoothing.coerceIn(0f, 1f).coerceAtMost((budget / r - 1f).coerceAtLeast(0f))
    val p = (1f + s) * r
    val arcMeasure = 90f * (1f - s)
    val arcLength = sin(rad(arcMeasure / 2f)) * r * sqrt(2f)
    val alpha = (90f - arcMeasure) / 2f
    val p3ToP4 = r * tan(rad(alpha / 2f))
    val beta = 45f * s
    val c = p3ToP4 * cos(rad(beta))
    val d = c * tan(rad(beta))
    val b = ((p - arcLength - c - d) / 3f).coerceAtLeast(0f)
    return CornerGeometry(r, p, 2f * b, b, c, d, rad(arcMeasure))
}

/**
 * Draws one corner in its own frame: [sx], [sy] is where the corner leaves the incoming edge, ([ux], [uy])
 * the incoming edge's direction and ([vx], [vy]) the outgoing one. The arc is a single cubic, exact to
 * well under a pixel for the short arcs a smoothed corner keeps.
 */
private fun Path.corner(g: CornerGeometry, sx: Float, sy: Float, ux: Float, uy: Float, vx: Float, vy: Float) {
    if (g.p <= 0f) return
    fun x(i: Float, j: Float) = sx + i * ux + j * vx
    fun y(i: Float, j: Float) = sy + i * uy + j * vy
    val ai = g.a + g.b + g.c; val aj = g.d
    cubicTo(x(g.a, 0f), y(g.a, 0f), x(g.a + g.b, 0f), y(g.a + g.b, 0f), x(ai, aj), y(ai, aj))
    val ei = g.p - g.d; val ej = g.p - g.a - g.b - g.c
    // Circle centre of the arc, in the corner's frame.
    val ci = g.p - g.r; val cj = g.r
    val k = 4f / 3f * tan(g.arc / 4f) * g.r
    // Tangents run clockwise: the radius vector turned a quarter.
    val rai = ai - ci; val raj = aj - cj
    val rei = ei - ci; val rej = ej - cj
    val la = sqrt(rai * rai + raj * raj).coerceAtLeast(1e-3f)
    val le = sqrt(rei * rei + rej * rej).coerceAtLeast(1e-3f)
    val tai = -raj / la; val taj = rai / la
    val tei = -rej / le; val tej = rei / le
    cubicTo(x(ai + k * tai, aj + k * taj), y(ai + k * tai, aj + k * taj),
        x(ei - k * tei, ej - k * tej), y(ei - k * tei, ej - k * tej), x(ei, ej), y(ei, ej))
    cubicTo(x(g.p, g.p - g.a - g.b), y(g.p, g.p - g.a - g.b), x(g.p, g.p - g.a), y(g.p, g.p - g.a), x(g.p, g.p), y(g.p, g.p))
}

/** The outline of a continuous-cornered rectangle [w] by [h]; each corner keeps its own radius. */
fun smoothRectPath(w: Float, h: Float, tl: Float, tr: Float, br: Float, bl: Float, smoothing: Float = 0.6f,
    path: Path = Path()): Path {
    path.reset()
    val budget = minOf(w, h) / 2f
    val gTl = cornerGeometry(tl, smoothing, budget)
    val gTr = cornerGeometry(tr, smoothing, budget)
    val gBr = cornerGeometry(br, smoothing, budget)
    val gBl = cornerGeometry(bl, smoothing, budget)
    path.moveTo(gTl.p, 0f)
    path.lineTo(w - gTr.p, 0f)
    path.corner(gTr, w - gTr.p, 0f, 1f, 0f, 0f, 1f)
    path.lineTo(w, h - gBr.p)
    path.corner(gBr, w, h - gBr.p, 0f, 1f, -1f, 0f)
    path.lineTo(gBl.p, h)
    path.corner(gBl, gBl.p, h, -1f, 0f, 0f, -1f)
    path.lineTo(0f, gTl.p)
    path.corner(gTl, 0f, gTl.p, 0f, -1f, 1f, 0f)
    path.close()
    return path
}

/** The shape tokens: one family of continuous corners from the smallest thumbnail to the sheet. */
object EchoShapes {
    val Thumb = SmoothCornerShape(9.dp)
    val CoverSmall = SmoothCornerShape(11.dp)
    val Cover = SmoothCornerShape(16.dp)
    val CoverLarge = SmoothCornerShape(24.dp)
    val Field = SmoothCornerShape(18.dp)
    val Card = SmoothCornerShape(22.dp)
    val CardLarge = SmoothCornerShape(30.dp)
    val Dock = SmoothCornerShape(26.dp)
    val Sheet = SmoothCornerShape(topStart = 30.dp, topEnd = 30.dp, bottomEnd = 0.dp, bottomStart = 0.dp)
    val Dialog = SmoothCornerShape(32.dp)
    val Pill = RoundedCornerShape(50)
}

/** The springs everything lands on: quick and firm under the finger, softer for things that travel. */
object EchoSpring {
    /** Presses and toggles: firm, with no visible wobble. */
    fun <T> press(): SpringSpec<T> = spring(dampingRatio = 0.72f, stiffness = 900f)
    /** Things that pop into place: a heart, a badge, a selected tab. */
    fun <T> pop(): SpringSpec<T> = spring(dampingRatio = 0.52f, stiffness = 520f)
    /** Layout that travels: indicators, sizes, offsets. */
    fun <T> travel(): SpringSpec<T> = spring(dampingRatio = 0.82f, stiffness = 380f)
    /** Large surfaces settling: covers, sheets. */
    fun <T> settle(): SpringSpec<T> = spring(dampingRatio = 0.86f, stiffness = Spring.StiffnessLow)
}

/**
 * A small curated set of vivid colours, equal in lightness and chroma so a row of them reads as one
 * family. Used where a list needs to tell its rows apart at a glance, as the settings do.
 */
object EchoSwatch {
    const val Coral = 0
    const val Amber = 1
    const val Lime = 2
    const val Teal = 3
    const val Sky = 4
    const val Indigo = 5
    const val Violet = 6
    const val Rose = 7
    const val Slate = 8

    private val hueDegrees = floatArrayOf(28f, 62f, 132f, 190f, 238f, 268f, 302f, 350f, 250f)

    /** The swatch's fill. [dark] lifts it a step so it holds on night paper. */
    fun color(index: Int, dark: Boolean): Color {
        val i = ((index % hueDegrees.size) + hueDegrees.size) % hueDegrees.size
        val h = rad(hueDegrees[i])
        val v = floatArrayOf(0.6f, cos(h) * 0.12f, sin(h) * 0.12f)
        if (i == Slate) return Echo.at(v, if (dark) 0.56f else 0.58f, 0.03f)
        val sunny = hueDegrees[i] in 70f..165f
        val l = (if (dark) 0.66f else 0.62f) + if (sunny) 0.06f else 0f
        return Echo.at(v, l, if (sunny) 0.15f else 0.16f)
    }
}

/**
 * The echo: [count] concentric rings round [center], thinning outwards. A [phase] from 0 to 1 sends
 * them one step outwards, the innermost appearing as the outermost fades, so a looping phase reads as
 * sound travelling away.
 */
fun DrawScope.drawEchoRings(center: Offset, innerRadius: Float, spacing: Float, count: Int, color: Color,
    strokeWidth: Float, phase: Float = 0f, travelling: Boolean = false) {
    for (i in 0 until count) {
        val step = i + if (travelling) phase else 0f
        val radius = innerRadius + step * spacing
        if (radius <= 0f) continue
        // Outer rings are fainter; a travelling innermost ring fades in as it leaves the centre.
        val fade = (1f - step / count).coerceIn(0f, 1f)
        val enter = if (travelling && i == 0) phase.coerceIn(0f, 1f) else 1f
        val alpha = color.alpha * fade * enter
        if (alpha <= 0.004f) continue
        drawCircle(color.copy(alpha = alpha), radius, center, style = Stroke(strokeWidth))
    }
}

/**
 * Rings breathing out from the middle of [modifier]'s box, looping slowly while [running]. Rings
 * stay within the box; give it room.
 */
@Composable
fun EchoRings(color: Color, modifier: Modifier = Modifier, count: Int = 4, running: Boolean = true,
    strokeWidth: Dp = 1.5.dp, periodMillis: Int = 3200, innerFraction: Float = 0.18f) {
    val travelling = rememberMotionEnabled() && running
    val phase = if (travelling) rememberInfiniteTransition(label = "echoRings").animateFloat(0f, 1f,
        infiniteRepeatable(tween(periodMillis, easing = LinearEasing), RepeatMode.Restart), label = "echoRingsPhase") else null
    Canvas(modifier) {
        val r = size.minDimension / 2f
        val inner = r * innerFraction
        drawEchoRings(Offset(size.width / 2f, size.height / 2f), inner, (r - inner) / count, count, color,
            strokeWidth.toPx(), phase?.value ?: 0f, travelling)
    }
}

/**
 * A one-shot echo: each time [trigger] changes, two rings leave the box's edge and fade as they
 * travel outwards. Wrap a play button in it; the rings draw outside the content.
 */
@Composable
fun EchoBurst(trigger: Any?, color: Color, modifier: Modifier = Modifier, enabled: Boolean = true,
    reach: Float = 0.75f, content: @Composable BoxScope.() -> Unit) {
    val motion = rememberMotionEnabled()
    val first = remember { Animatable(1f) }
    val second = remember { Animatable(1f) }
    val armed = remember { booleanArrayOf(false) }
    LaunchedEffect(trigger) {
        // The first value is where the control starts, not a change; stay quiet for it.
        if (!armed[0]) { armed[0] = true; return@LaunchedEffect }
        if (!motion || !enabled) return@LaunchedEffect
        launch { first.snapTo(0f); first.animateTo(1f, tween(900, easing = EchoEase.Expo)) }
        launch { second.snapTo(0f); kotlinx.coroutines.delay(140); second.animateTo(1f, tween(1000, easing = EchoEase.Expo)) }
    }
    Box(modifier.drawBehind {
        val base = size.minDimension / 2f
        val c = Offset(size.width / 2f, size.height / 2f)
        for (k in floatArrayOf(first.value, second.value)) {
            if (k >= 0.999f) continue
            drawCircle(color.copy(alpha = color.alpha * 0.55f * (1f - k)), base * (1f + reach * k), c,
                style = Stroke(2.dp.toPx() * (1f - k * 0.6f)))
        }
    }, content = content)
}
