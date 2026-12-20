package com.twilightecho.android.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * The Echo colour language, shared with the desktop's default look.
 *
 * Everything is built in OkLab. A cover gives up to three hues; each is set to a fixed lightness
 * step (a mid, a deep and a light colour) so every record prints with the same rhythm whatever
 * its own contrast. Paper is the page tinted a little towards the first hue, and the accent is
 * that hue tuned for marks on the page. Yellows and greens turn muddy when deep, so they take
 * the light step instead.
 */
object Echo {
    /** The stock accent hue when nothing is playing or the cover is grey (a print blue). */
    val StockHue: FloatArray = floatArrayOf(0.6f, -0.03f, -0.12f)

    // ---- OkLab ---------------------------------------------------------------------------------

    private fun lin(c: Float): Float = if (c <= 0.04045f) c / 12.92f else ((c + 0.055f) / 1.055f).pow(2.4f)
    private fun gam(c: Float): Float = if (c <= 0.0031308f) c * 12.92f else 1.055f * c.pow(1f / 2.4f) - 0.055f

    fun toLab(color: Color): FloatArray = rgbToLab(color.red, color.green, color.blue)

    fun rgbToLab(red: Float, green: Float, blue: Float): FloatArray {
        val r = lin(red); val g = lin(green); val b = lin(blue)
        val l = cbrt(0.4122214708f * r + 0.5363325363f * g + 0.0514459929f * b)
        val m = cbrt(0.2119034982f * r + 0.6806995451f * g + 0.1073969566f * b)
        val s = cbrt(0.0883024619f * r + 0.2817188376f * g + 0.6299787005f * b)
        return floatArrayOf(
            0.2104542553f * l + 0.7936177850f * m - 0.0040720468f * s,
            1.9779984951f * l - 2.4285922050f * m + 0.4505937099f * s,
            0.0259040371f * l + 0.7827717662f * m - 0.8086757660f * s
        )
    }

    private fun labToLinear(lv: Float, a: Float, b: Float): FloatArray {
        val l = (lv + 0.3963377774f * a + 0.2158037573f * b).let { it * it * it }
        val m = (lv - 0.1055613458f * a - 0.0638541728f * b).let { it * it * it }
        val s = (lv - 0.0894841775f * a - 1.2914855480f * b).let { it * it * it }
        return floatArrayOf(
            4.0767416621f * l - 3.3077115913f * m + 0.2309699292f * s,
            -1.2684380046f * l + 2.6097574011f * m - 0.3413193965f * s,
            -0.0041960863f * l - 0.7034186147f * m + 1.7076147010f * s
        )
    }

    private fun inGamut(v: FloatArray) = v.all { it in -0.0005f..1.0005f }

    /** An OkLab colour mapped into sRGB by lowering chroma, so the hue and lightness hold. */
    fun lab(l: Float, a: Float, b: Float): Color {
        var rgb = labToLinear(l, a, b)
        if (!inGamut(rgb)) {
            var lo = 0f
            var hi = 1f
            repeat(16) {
                val mid = (lo + hi) / 2
                if (inGamut(labToLinear(l, a * mid, b * mid))) lo = mid else hi = mid
            }
            rgb = labToLinear(l, a * lo, b * lo)
        }
        return Color(gam(rgb[0].coerceIn(0f, 1f)), gam(rgb[1].coerceIn(0f, 1f)), gam(rgb[2].coerceIn(0f, 1f)))
    }

    // ---- Hue geometry --------------------------------------------------------------------------

    fun chroma(v: FloatArray): Float = sqrt(v[1] * v[1] + v[2] * v[2])

    fun hueDeg(v: FloatArray): Float = ((Math.toDegrees(atan2(v[2], v[1]).toDouble()) + 360.0) % 360.0).toFloat()

    fun vivid(v: FloatArray): Boolean = chroma(v) >= 0.03f

    /** Yellows and greens turn muddy when deep, so they take the light step. */
    fun sunny(v: FloatArray): Boolean = hueDeg(v) in 70f..165f

    fun rotate(v: FloatArray, deg: Float): FloatArray {
        val r = Math.toRadians(deg.toDouble())
        val s = sin(r).toFloat(); val c = cos(r).toFloat()
        return floatArrayOf(v[0], v[1] * c - v[2] * s, v[1] * s + v[2] * c)
    }

    /** OkLab colour of hue [v] at lightness [l] and chroma [c]; a grey hue stays grey. */
    fun at(v: FloatArray, l: Float, c: Float): Color {
        val raw = chroma(v)
        if (raw < 0.03f) return lab(l, 0f, 0f)
        return lab(l, v[1] / raw * c, v[2] / raw * c)
    }

    fun mix(a: Color, b: Color, t: Float): Color {
        val k = t.coerceIn(0f, 1f)
        return Color(a.red + (b.red - a.red) * k, a.green + (b.green - a.green) * k,
            a.blue + (b.blue - a.blue) * k, a.alpha + (b.alpha - a.alpha) * k)
    }

    /** Three hues to build a palette from: the cover's own, topped up with harmonies of the strongest. */
    fun hueSet(found: List<FloatArray>, fallback: FloatArray = StockHue): List<FloatArray> {
        val first = found.firstOrNull()?.takeIf(::vivid) ?: fallback.takeIf(::vivid) ?: StockHue
        val second = found.getOrNull(1) ?: rotate(first, 40f)
        val third = found.getOrNull(2) ?: rotate(first, 160f)
        return listOf(first, second, third)
    }

    fun hueSetFromSeed(seed: Color?): List<FloatArray> = hueSet(emptyList(), seed?.let(::toLab) ?: StockHue)

    /** Blends two hue sets around the hue circle, so a crossfade never passes through grey. */
    fun blendHues(from: List<FloatArray>, to: List<FloatArray>, t: Float): List<FloatArray> = List(3) { i ->
        val f = from[i]; val g = to[i]
        val fa = atan2(f[2], f[1]); val ga = atan2(g[2], g[1])
        var d = (ga - fa) % (2 * PI.toFloat())
        if (d < 0) d += 2 * PI.toFloat()
        if (d > PI) d -= 2 * PI.toFloat()
        val angle = fa + d * t
        val c = chroma(f) + (chroma(g) - chroma(f)) * t
        floatArrayOf(f[0] + (g[0] - f[0]) * t, c * cos(angle), c * sin(angle))
    }

    /** Readable ink on a colour: near-black on light colours, near-white on the rest. */
    fun on(color: Color): Color = if (toLab(color)[0] > 0.66f) Color(0xFF17171B) else Color(0xFFFBFBFA)

    /** The accent for marks on the page, from one hue. */
    fun accent(hue: FloatArray, dark: Boolean): Color {
        val h = hue.takeIf(::vivid) ?: StockHue
        val lift = if (sunny(h)) 0.06f else 0f
        return at(h, (if (dark) 0.76f else 0.52f) + if (dark) lift else 0f, chroma(h).coerceIn(0.1f, 0.16f))
    }

    // ---- The palette ---------------------------------------------------------------------------

    /** Builds the page palette with fixed lightness steps on [page]. */
    fun tone(hues: List<FloatArray>, page: Color, ink: Color, dark: Boolean, tint: Float = 1f): EchoTone {
        var h1 = hues[0]; var h2 = hues.getOrElse(1) { rotate(h1, 40f) }; var h3 = hues.getOrElse(2) { rotate(h1, 160f) }
        if (!vivid(h1)) h1 = StockHue
        if (sunny(h2) && !sunny(h3)) { val t = h2; h2 = h3; h3 = t }
        val lift = { v: FloatArray, by: Float -> if (sunny(v)) by else 0f }
        val c1 = chroma(h1)
        val a = at(h1, (if (dark) 0.68f else 0.6f) + lift(h1, 0.08f), c1.coerceIn(0.11f, 0.16f))
        val b = at(h2, (if (dark) 0.5f else 0.43f) + lift(h2, 0.15f), 0.12f)
        val c = at(h3, (if (dark) 0.8f else 0.84f) + lift(h3, 0.03f), 0.1f)
        val accent = accent(h1, dark)
        val wash = accent.copy(alpha = (if (dark) 0.14f else 0.1f) * tint.coerceIn(0.25f, 1.6f))
        val mute = mix(ink, page, if (dark) 0.42f else 0.36f)
        return EchoTone(
            dark = dark,
            page = page,
            paper = mix(page, a, (if (dark) 0.1f else 0.08f) * tint),
            ink = ink,
            mute = mute,
            hair = ink.copy(alpha = if (dark) 0.12f else 0.1f),
            faint = ink.copy(alpha = if (dark) 0.07f else 0.05f),
            a = a, b = b, c = c,
            onA = on(a), onB = on(b), onC = on(c),
            accent = accent, onAccent = on(accent), wash = wash,
            field = field(listOf(h1, h2, h3), dark)
        )
    }

    /** A bold colour field from the hues, with the colours that read on it. */
    fun field(hues: List<FloatArray>, dark: Boolean): EchoField {
        val k = hues.indexOfFirst { vivid(it) && !sunny(it) }.coerceAtLeast(0)
        val pick = hues[k]
        val rest = hues.filterIndexed { i, _ -> i != k }
        val h2 = rest.getOrElse(0) { pick }; val h3 = rest.getOrElse(1) { pick }
        val c = chroma(pick)
        val light = sunny(pick) && !dark
        return if (light) {
            val bg = at(pick, 0.9f, c.coerceIn(0.07f, 0.1f))
            val text = at(pick, 0.25f, 0.045f)
            EchoField(bg, text, text.copy(alpha = 0.66f), text.copy(alpha = 0.12f),
                ink = at(h2, 0.47f + if (sunny(h2)) 0.08f else 0f, 0.13f), ink2 = at(h3, 0.62f, 0.11f),
                pill = text, onPill = bg, light = true)
        } else {
            val chroma = if (sunny(pick)) c.coerceIn(0.06f, 0.08f) else c.coerceIn(0.09f, 0.14f)
            val bg = at(pick, if (dark) 0.31f else 0.38f, chroma)
            val text = at(pick, 0.975f, 0.012f)
            EchoField(bg, text, text.copy(alpha = 0.7f), text.copy(alpha = 0.14f),
                ink = at(h2, 0.85f, 0.12f), ink2 = at(h3, 0.7f, 0.12f),
                pill = at(h2, 0.89f, 0.09f), onPill = at(pick, 0.26f, chroma.coerceAtMost(0.1f)), light = false)
        }
    }

    /** Distance between two colours, used to skip needless crossfades. */
    internal fun near(a: FloatArray, b: FloatArray): Boolean =
        abs(a[0] - b[0]) + abs(a[1] - b[1]) + abs(a[2] - b[2]) < 0.004f
}

/**
 * The cover-derived palette for one page. [a], [b] and [c] are three hues of the cover at a mid,
 * a deep and a light step; [paper] is a pale tint of [a]; [accent] is the first hue tuned for marks.
 */
@Immutable
data class EchoTone(
    val dark: Boolean,
    val page: Color,
    val paper: Color,
    val ink: Color,
    val mute: Color,
    val hair: Color,
    val faint: Color,
    val a: Color,
    val b: Color,
    val c: Color,
    val onA: Color,
    val onB: Color,
    val onC: Color,
    val accent: Color,
    val onAccent: Color,
    val wash: Color,
    val field: EchoField
) {
    /** The three composition colours, each with the colour that reads on it. */
    val set: List<Pair<Color, Color>> get() = listOf(a to onA, b to onB, c to onC)

    fun set(i: Int): Pair<Color, Color> = set[((i % 3) + 3) % 3]
}

/** A bold colour field: deep and saturated for most covers, pale for yellows and greens. */
@Immutable
data class EchoField(
    val bg: Color,
    val text: Color,
    val soft: Color,
    val faint: Color,
    val ink: Color,
    val ink2: Color,
    val pill: Color,
    val onPill: Color,
    val light: Boolean
)
