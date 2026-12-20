package com.twilightecho.android.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Echo motion language, shared with the desktop's default look: long exponential landings,
 * a small overshoot for marks that pop into place, and entrances that rise and settle in a wave.
 */
object EchoEase {
    val Expo = Easing { t -> if (t >= 1f) 1f else 1f - 2f.pow(-10f * t) }
    val Quart = Easing { t -> 1f - (1f - t).pow(4) }
    val CubicInOut = Easing { t -> if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).pow(3) / 2f }
    /** Ease-out with a small overshoot, for dots and chips that pop into place. */
    val Back = Easing { t ->
        val c1 = 1.70158f; val c3 = 2.70158f
        1f + c3 * (t - 1f).pow(3) + c1 * (t - 1f).pow(2)
    }

    fun expo(t: Float) = Expo.transform(t.coerceIn(0f, 1f))
    fun back(t: Float) = Back.transform(t.coerceIn(0f, 1f))
    fun cubicInOut(t: Float) = CubicInOut.transform(t.coerceIn(0f, 1f))
}

/**
 * Fade-and-rise entrance. Items rise in a wave by [index]; once played the entrance does not replay
 * when a lazy list brings the item back, so scrolling stays calm.
 */
fun Modifier.echoRise(index: Int = 0, distance: Dp = 18.dp, stagger: Int = 70, duration: Int = 900): Modifier = composed {
    val motion = rememberMotionEnabled()
    var played by rememberSaveable { mutableStateOf(!motion) }
    val k = remember { Animatable(if (played) 1f else 0f) }
    LaunchedEffect(Unit) {
        if (!played) {
            delay((index.coerceIn(0, 12) * stagger).toLong())
            k.animateTo(1f, tween(duration, easing = EchoEase.Expo))
            played = true
        }
    }
    val lift = with(LocalDensity.current) { distance.toPx() }
    graphicsLayer {
        val v = k.value
        alpha = v
        translationY = lift * (1f - v)
    }
}

/**
 * Seconds that only run while [running], for ambient loops: the halftone swell, a spinning record.
 * A pause freezes the loop where it is, so it picks up from the same place.
 */
@Composable
fun rememberEchoClock(running: Boolean): State<Float> {
    val motion = rememberMotionEnabled()
    val clock = remember { mutableFloatStateOf(0f) }
    val run by rememberUpdatedState(running && motion)
    LaunchedEffect(running && motion) {
        if (!run) return@LaunchedEffect
        // An infinite loop: test clocks and other infinite-animation policies may pause or cancel it.
        var last = withInfiniteAnimationFrameNanos { it }
        while (true) {
            val now = withInfiniteAnimationFrameNanos { it }
            clock.floatValue += ((now - last) / 1e9f).coerceAtMost(0.1f)
            last = now
        }
    }
    return clock
}

// ---------------------------------------------------------------------------------------------
// Marks
// ---------------------------------------------------------------------------------------------

/** The page's small marks, one shape per role: a disc, a half disc, a quarter disc and a ring. */
@Composable
fun EchoGlyph(kind: Int, color: Color, modifier: Modifier = Modifier, size: Dp = 12.dp) {
    Canvas(modifier.size(size)) { drawGlyph(kind, color) }
}

fun DrawScope.drawGlyph(kind: Int, color: Color) {
    val s = size.minDimension
    when (((kind % 4) + 4) % 4) {
        0 -> drawCircle(color, s / 2, Offset(s / 2, s / 2))
        1 -> drawArc(color, 180f, 180f, true, Offset(0f, s * 0.28f), Size(s, s))
        2 -> drawArc(color, 270f, 90f, true, Offset(-s, 0f), Size(s * 2, s * 2))
        else -> drawCircle(color, s / 2 - s * 0.12f, Offset(s / 2, s / 2), style = Stroke(s * 0.22f))
    }
}

/** A small halftone ramp, dots thinning from left to right: the page's mark. */
@Composable
fun EchoDotsMark(color: Color, modifier: Modifier = Modifier, size: Dp = 22.dp) {
    Canvas(modifier.size(size)) {
        val side = this.size.minDimension
        val p = side / 4
        for (row in 0..2) for (col in 0..3) {
            val x = p * (col + 0.5f + if (row == 1) 0.5f else 0f)
            val y = side / 2 + (row - 1) * p * 0.866f
            val r = p * 0.5f * sqrt(max(0f, 1f - x / side))
            if (r >= 0.5f) drawCircle(color, r, Offset(x, y))
        }
    }
}

/** A thin arrow pointing right: a hairline shaft and an open head. */
@Composable
fun EchoArrow(color: Color, modifier: Modifier = Modifier, stroke: Dp = 1.4.dp) {
    Canvas(modifier) {
        val w = stroke.toPx()
        val y = size.height / 2
        val head = size.height * 0.42f
        val end = size.width - w / 2
        drawLine(color, Offset(w / 2, y), Offset(end, y), w, StrokeCap.Round)
        val path = Path().apply { moveTo(end - head, y - head); lineTo(end, y); lineTo(end - head, y + head) }
        drawPath(path, color, style = Stroke(w, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * A play triangle that folds into two pause bars as [pause] goes from 0 to 1. The triangle is cut
 * down the middle and each half eases onto one bar, so the change reads as one shape.
 */
@Composable
fun PlayPauseMark(color: Color, pause: Float, modifier: Modifier = Modifier) {
    Canvas(modifier) { drawPlayPause(color, pause) }
}

fun DrawScope.drawPlayPause(color: Color, pause: Float) {
    val k = EchoEase.cubicInOut(pause)
    val s = size.minDimension
    val ox = (size.width - s) / 2; val oy = (size.height - s) / 2
    // Both halves go into one path, so their shared edge is filled once and never shows a seam.
    val path = Path()
    fun poly(p: Array<FloatArray>, q: Array<FloatArray>) = path.apply {
        p.indices.forEach { i ->
            val x = ox + (p[i][0] + (q[i][0] - p[i][0]) * k) * s
            val y = oy + (p[i][1] + (q[i][1] - p[i][1]) * k) * s
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
    poly(
        arrayOf(floatArrayOf(0.2f, 0.06f), floatArrayOf(0.58f, 0.28f), floatArrayOf(0.58f, 0.72f), floatArrayOf(0.2f, 0.94f)),
        arrayOf(floatArrayOf(0.18f, 0.1f), floatArrayOf(0.4f, 0.1f), floatArrayOf(0.4f, 0.9f), floatArrayOf(0.18f, 0.9f)))
    poly(
        arrayOf(floatArrayOf(0.58f, 0.28f), floatArrayOf(0.96f, 0.5f), floatArrayOf(0.96f, 0.5f), floatArrayOf(0.58f, 0.72f)),
        arrayOf(floatArrayOf(0.6f, 0.1f), floatArrayOf(0.82f, 0.1f), floatArrayOf(0.82f, 0.9f), floatArrayOf(0.6f, 0.9f)))
    drawPath(path, color)
}

/** A tick that draws itself from its short arm to its long arm as [k] goes from 0 to 1. */
@Composable
fun TickMark(color: Color, k: Float, modifier: Modifier = Modifier, stroke: Dp = 2.dp) {
    Canvas(modifier) {
        val t = k.coerceIn(0f, 1f)
        if (t <= 0.001f) return@Canvas
        val s = size.minDimension
        val p = arrayOf(Offset(s * 0.2f, s * 0.52f), Offset(s * 0.42f, s * 0.74f), Offset(s * 0.82f, s * 0.3f))
        val l1 = (p[1] - p[0]).getDistance(); val l2 = (p[2] - p[1]).getDistance()
        val d = t * (l1 + l2)
        val path = Path().apply {
            moveTo(p[0].x, p[0].y)
            if (d <= l1) { val f = d / l1; lineTo(p[0].x + (p[1].x - p[0].x) * f, p[0].y + (p[1].y - p[0].y) * f) }
            else { lineTo(p[1].x, p[1].y); val f = (d - l1) / l2; lineTo(p[1].x + (p[2].x - p[1].x) * f, p[1].y + (p[2].y - p[1].y) * f) }
        }
        drawPath(path, color, style = Stroke(stroke.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/** An open chevron pointing down; [flip] turns it to point up. */
@Composable
fun ChevronMark(color: Color, flip: Float, modifier: Modifier = Modifier, stroke: Dp = 1.8.dp) {
    Canvas(modifier) {
        val s = size.minDimension
        val k = EchoEase.cubicInOut(flip)
        val edge = s * (0.36f + 0.28f * k); val tip = s * (0.64f - 0.28f * k)
        val path = Path().apply { moveTo(s * 0.2f, edge); lineTo(s / 2, tip); lineTo(s * 0.8f, edge) }
        drawPath(path, color, style = Stroke(stroke.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

// ---------------------------------------------------------------------------------------------
// Halftone
// ---------------------------------------------------------------------------------------------

/**
 * Prints [screen] as a square dot screen inside [area]: one dot per cell, its area following the
 * cell's tone. Dots never quite touch, so the grid always shows.
 *
 * [fade] maps a dot's x to how much ink it may carry (thinning towards the words); [skip] hides dots
 * wholly under something opaque; [grow] is the entrance, printing outwards from [growFrom]; a
 * non-zero [swell] rolls a slow wave through the dots at [phase], away from [growFrom].
 */
fun DrawScope.printScreen(
    screen: EchoScreen?,
    from: EchoScreen?,
    morph: Float,
    area: Rect,
    cells: Int,
    color: Color,
    dark: Boolean,
    fade: (Float) -> Float = { 1f },
    skip: (Float, Float, Float) -> Boolean = { _, _, _ -> false },
    grow: Float = 1f,
    growFrom: Float = area.right,
    reach: Float = area.width,
    swell: Float = 0f,
    phase: Float = 0f,
    wave: Float = 210f,
    dotScale: Float = 1f
) {
    if (screen == null && from == null) return
    val p = area.width / cells
    for (j in 0 until cells) for (i in 0 until cells) {
        val u = (i + 0.5f) / cells; val v = (j + 0.5f) / cells
        val x = area.left + u * area.width; val y = area.top + v * area.height
        if (skip(x, y, p * 0.5f)) continue
        val f = fade(x)
        if (f <= 0.002f) continue
        val a = from?.at(u, v, dark) ?: 0f
        val b = screen?.at(u, v, dark) ?: 0f
        val ink = a + (b - a) * morph
        if (ink <= 0.002f) continue
        val away = growFrom - x
        val e = EchoEase.expo(grow * 1.9f - max(away, 0f) / max(reach, 1f) * 0.9f)
        val roll = 1f + swell * sin(2f * PI.toFloat() * (away - phase) / wave)
        val areaK = ((ink * f).coerceIn(0f, 1f) * 0.86f * roll).coerceAtMost(1f) * e
        val r = p * 0.5f * sqrt(max(areaK, 0f)) * dotScale
        if (r < 0.45f) continue
        drawCircle(color, r, Offset(x, y))
    }
}

/** Smoothstep 0..1 between [from] and [to]. */
fun smooth(x: Float, from: Float, to: Float): Float {
    val t = ((x - from) / max(to - from, 1f)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** A flat record: black disc, two grooves and the cover as its label. Spins while it plays. */
@Composable
fun EchoVinyl(artwork: TrackArtworkVisual?, spinning: Boolean, modifier: Modifier = Modifier) {
    val clock by rememberEchoClock(spinning)
    Box(modifier) {
        Canvas(Modifier.fillMaxSize()) {
            val d = size.minDimension
            val c = Offset(size.width / 2, size.height / 2)
            drawCircle(Color(0xFF131315), d / 2, c)
            val shine = if (spinning) 0.5f + 0.5f * sin(clock * 3f) else 0.5f
            val groove = Color(0xFF2C2C31).copy(alpha = 0.7f + 0.3f * shine)
            for (f in floatArrayOf(0.86f, 0.7f)) drawCircle(groove, d * f / 2, c, style = Stroke(1.dp.toPx()))
            // A faint highlight sweeping round with the record.
            val angle = clock * 2.2f
            drawArc(Color.White.copy(alpha = 0.05f), Math.toDegrees(angle.toDouble()).toFloat(), 28f, true,
                Offset(c.x - d * 0.47f, c.y - d * 0.47f), Size(d * 0.94f, d * 0.94f))
            val label = d * 0.36f
            drawCircle(Color(0xFF3A3A40), label / 2, c)
            if (artwork != null) {
                val rotation = Math.toDegrees(clock * 1.6).toFloat()
                drawContext.canvas.save()
                val clip = Path().apply { addOval(Rect(c, label / 2)) }
                drawContext.canvas.clipPath(clip)
                drawContext.transform.rotate(rotation, c)
                drawImage(artwork.imageBitmap, dstOffset = androidx.compose.ui.unit.IntOffset((c.x - label / 2).toInt(), (c.y - label / 2).toInt()),
                    dstSize = androidx.compose.ui.unit.IntSize(label.toInt(), label.toInt()),
                    srcSize = androidx.compose.ui.unit.IntSize(artwork.imageBitmap.width, artwork.imageBitmap.height))
                drawContext.canvas.restore()
            }
            drawCircle(Color(0xFF131315), 3.dp.toPx(), c)
        }
    }
}
