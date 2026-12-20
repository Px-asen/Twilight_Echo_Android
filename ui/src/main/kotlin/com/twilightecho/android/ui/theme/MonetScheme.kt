package com.twilightecho.android.ui.theme

import android.graphics.Bitmap
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlin.math.*

/**
 * Monet-style dynamic color derived from cover art.
 *
 * Material's HCT space is approximated with CIE LCh(ab): hue and chroma come from the seed, tone is L*.
 * Colors outside sRGB are pulled back by lowering chroma, so every tone keeps its hue.
 */
object Monet {
    /** The desktop print blue, used as the accent when nothing is playing or the cover has no usable colour. */
    val FallbackSeed = Color(0xFF315AC6)

    /** Picks the most representative vivid hue of a bitmap, like Material's Score. */
    fun seedFromBitmap(bitmap: Bitmap): Color? {
        val step = max(1, min(bitmap.width, bitmap.height) / 64)
        val bins = 36
        val weight = DoubleArray(bins)
        val sumL = DoubleArray(bins); val sumA = DoubleArray(bins); val sumB = DoubleArray(bins)
        val count = IntArray(bins)
        var total = 0
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                val px = bitmap.getPixel(x, y)
                if ((px ushr 24) > 200) {
                    total++
                    val lab = argbToLab(px)
                    val chroma = hypot(lab[1], lab[2])
                    if (chroma >= 12 && lab[0] in 18.0..92.0) {
                        val hue = (Math.toDegrees(atan2(lab[2], lab[1])) + 360) % 360
                        val bin = (hue / (360.0 / bins)).toInt().coerceIn(0, bins - 1)
                        // Favor colorful, mid-tone pixels; large flat areas still win through count.
                        weight[bin] += chroma.coerceAtMost(70.0) * (1 - abs(lab[0] - 55) / 80)
                        sumL[bin] += lab[0]; sumA[bin] += lab[1]; sumB[bin] += lab[2]; count[bin]++
                    }
                }
                x += step
            }
            y += step
        }
        if (total == 0) return null
        // Smooth across neighbouring bins so a hue split over a boundary is not under-counted.
        val smoothed = DoubleArray(bins) { i -> weight[i] + 0.5 * (weight[(i + 1) % bins] + weight[(i + bins - 1) % bins]) }
        val best = smoothed.indices.maxByOrNull { smoothed[it] } ?: return null
        if (count[best] < total * 0.01) return null
        val n = count[best].toDouble()
        return Color(labToArgb(sumL[best] / n, sumA[best] / n, sumB[best] / n))
    }

    fun hueChroma(color: Color): Pair<Double, Double> {
        val lab = argbToLab(colorToArgb(color))
        return ((Math.toDegrees(atan2(lab[2], lab[1])) + 360) % 360) to hypot(lab[1], lab[2])
    }

    /** One tone of a palette: L* = tone, chroma reduced until the color fits in sRGB. */
    fun tone(hue: Double, chroma: Double, tone: Double): Color {
        if (tone <= 0.5) return Color.Black
        if (tone >= 99.5) return Color.White
        var low = 0.0
        var high = chroma
        var best = lch(tone, 0.0, hue) ?: return Color(labToArgb(tone, 0.0, 0.0))
        if (lch(tone, chroma, hue)?.let { best = it; true } == true) return Color(best)
        repeat(14) {
            val mid = (low + high) / 2
            val candidate = lch(tone, mid, hue)
            if (candidate != null) { best = candidate; low = mid } else high = mid
        }
        return Color(best)
    }

    class Palette(val hue: Double, val chroma: Double) {
        fun tone(t: Int): Color = Monet.tone(hue, chroma, t.toDouble())
    }

    /**
     * The page accent for [seed], tuned in OkLab like the desktop's print accent: a mid-light mark
     * on night paper, a deeper one on day paper. Grey seeds take the stock print blue.
     */
    fun accentFor(seed: Color, dark: Boolean): Color {
        val lab = Echo.toLab(seed)
        return Echo.accent(if (Echo.vivid(lab)) lab else Echo.StockHue, dark)
    }

    /**
     * Night paper: a flat, faintly warm charcoal page with lifted sheets for cards. The cover's colour
     * reaches only the accent and the washes behind selected marks; surfaces never pick up a tint.
     */
    fun darkScheme(seed: Color): ColorScheme = nightScheme(seed, AppleGrey.Base, AppleGrey.Elevated,
        lowest = Color(0xFF0A0B0C), low = Color(0xFF151619), high = Color(0xFF25262A), highest = Color(0xFF2E2F34),
        separator = AppleGrey.Separator)

    /** Pure black AMOLED paper: #000000 canvas and lowest surface with deep neutral sheets. */
    fun amoledScheme(seed: Color): ColorScheme = nightScheme(seed, AmoledGrey.Base, AmoledGrey.Elevated,
        lowest = AmoledGrey.Base, low = Color(0xFF0A0A0C), high = Color(0xFF1A1A1D), highest = Color(0xFF222226),
        separator = AmoledGrey.Separator)

    private fun nightScheme(seed: Color, base: Color, elevated: Color, lowest: Color, low: Color, high: Color,
        highest: Color, separator: Color): ColorScheme {
        val accent = accentFor(seed, dark = true)
        val onAccent = Echo.on(accent)
        val wash = Echo.mix(elevated, accent, 0.18f)
        return darkColorScheme(
            primary = accent, onPrimary = onAccent,
            primaryContainer = wash, onPrimaryContainer = accent,
            inversePrimary = accent,
            secondary = accent, onSecondary = onAccent,
            secondaryContainer = wash, onSecondaryContainer = AppleGrey.Label,
            tertiary = accent, onTertiary = onAccent,
            tertiaryContainer = wash, onTertiaryContainer = accent,
            background = base, onBackground = AppleGrey.Label,
            surface = base, onSurface = AppleGrey.Label,
            surfaceVariant = elevated, onSurfaceVariant = AppleGrey.Secondary,
            surfaceTint = Color.Transparent,
            inverseSurface = AppleGrey.Label, inverseOnSurface = base,
            error = Color(0xFFFF7A6E), onError = Color(0xFF2A0B08),
            errorContainer = Color(0xFF4A1B17), onErrorContainer = Color(0xFFFFDAD6),
            outline = Color(0xFF5A5B60), outlineVariant = separator,
            scrim = Color.Black,
            surfaceBright = highest, surfaceDim = base,
            surfaceContainerLowest = lowest, surfaceContainerLow = low,
            surfaceContainer = elevated, surfaceContainerHigh = high,
            surfaceContainerHighest = highest
        )
    }

    /**
     * Day paper: a bright, faintly warm sheet with white cards, near-black ink and a deep cover
     * accent that keeps WCAG AA contrast against white type.
     */
    fun lightScheme(seed: Color): ColorScheme {
        val accent = accentFor(seed, dark = false)
        val wash = Echo.mix(Color.White, accent, 0.12f)
        return lightColorScheme(
            primary = accent, onPrimary = Color(0xFFFBFBFA),
            primaryContainer = wash, onPrimaryContainer = accent,
            inversePrimary = accent,
            secondary = accent, onSecondary = Color(0xFFFBFBFA),
            secondaryContainer = wash, onSecondaryContainer = LightGrey.Label,
            tertiary = accent, onTertiary = Color(0xFFFBFBFA),
            tertiaryContainer = wash, onTertiaryContainer = accent,
            background = LightGrey.Base, onBackground = LightGrey.Label,
            surface = LightGrey.Base, onSurface = LightGrey.Label,
            surfaceVariant = Color(0xFFEAE9E4), onSurfaceVariant = LightGrey.Secondary,
            surfaceTint = Color.Transparent,
            inverseSurface = LightGrey.Label, inverseOnSurface = AppleGrey.Label,
            error = Color(0xFFC8102E), onError = Color.White,
            errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
            outline = Color(0xFF8C8B86), outlineVariant = LightGrey.Separator,
            scrim = Color.Black,
            surfaceBright = Color.White, surfaceDim = Color(0xFFEAE9E4),
            surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFFBFAF8),
            surfaceContainer = LightGrey.Elevated, surfaceContainerHigh = Color(0xFFF0EFEB),
            surfaceContainerHighest = Color(0xFFE8E7E2)
        )
    }
    /** WCAG relative luminance contrast ratio in [1.0, 21.0]. */
    fun contrastRatio(foreground: Color, background: Color): Double {
        val fgLum = foreground.luminance().toDouble()
        val bgLum = background.luminance().toDouble()
        val lighter = max(fgLum, bgLum)
        val darker = min(fgLum, bgLum)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** Former glow and gradient accents, now neutral: depth comes from greys, not from coloured light. */
    fun accents(seed: Color): TwilightAccents = TwilightAccents(
        glow = Color(0xFF000000), glowSoft = AppleGrey.Elevated, companion = AppleGrey.Elevated,
        deep = Color(0xFF121214), seed = seed)

    // --- CIE Lab conversions (D65) ---

    private fun lch(l: Double, c: Double, hDeg: Double): Int? {
        val h = Math.toRadians(hDeg)
        return labToArgbOrNull(l, c * cos(h), c * sin(h))
    }

    private fun colorToArgb(color: Color): Int {
        fun ch(v: Float) = (v.coerceIn(0f, 1f) * 255 + 0.5f).toInt()
        return (0xFF shl 24) or (ch(color.red) shl 16) or (ch(color.green) shl 8) or ch(color.blue)
    }

    private fun linearize(c: Int): Double { val v = c / 255.0; return if (v <= 0.04045) v / 12.92 else ((v + 0.055) / 1.055).pow(2.4) }
    private fun delinearize(v: Double): Double = if (v <= 0.0031308) v * 12.92 else 1.055 * v.pow(1 / 2.4) - 0.055

    private const val XN = 0.95047; private const val YN = 1.0; private const val ZN = 1.08883

    internal fun argbToLab(argb: Int): DoubleArray {
        val r = linearize((argb shr 16) and 0xFF); val g = linearize((argb shr 8) and 0xFF); val b = linearize(argb and 0xFF)
        val x = (0.4124564 * r + 0.3575761 * g + 0.1804375 * b) / XN
        val y = (0.2126729 * r + 0.7151522 * g + 0.0721750 * b) / YN
        val z = (0.0193339 * r + 0.1191920 * g + 0.9503041 * b) / ZN
        fun f(t: Double) = if (t > 216.0 / 24389) cbrt(t) else (24389.0 / 27 * t + 16) / 116
        val fx = f(x); val fy = f(y); val fz = f(z)
        return doubleArrayOf(116 * fy - 16, 500 * (fx - fy), 200 * (fy - fz))
    }

    private fun labToLinear(l: Double, a: Double, b: Double): DoubleArray {
        val fy = (l + 16) / 116; val fx = fy + a / 500; val fz = fy - b / 200
        fun inv(t: Double) = if (t * t * t > 216.0 / 24389) t * t * t else (116 * t - 16) / (24389.0 / 27)
        val x = inv(fx) * XN; val y = inv(fy) * YN; val z = inv(fz) * ZN
        return doubleArrayOf(
            3.2404542 * x - 1.5371385 * y - 0.4985314 * z,
            -0.9692660 * x + 1.8760108 * y + 0.0415560 * z,
            0.0556434 * x - 0.2040259 * y + 1.0572252 * z)
    }

    private fun pack(rgb: DoubleArray): Int {
        fun ch(v: Double) = (delinearize(v.coerceIn(0.0, 1.0)) * 255 + 0.5).toInt().coerceIn(0, 255)
        return (0xFF shl 24) or (ch(rgb[0]) shl 16) or (ch(rgb[1]) shl 8) or ch(rgb[2])
    }

    private fun labToArgbOrNull(l: Double, a: Double, b: Double): Int? {
        val rgb = labToLinear(l, a, b)
        return if (rgb.all { it in -0.0001..1.0001 }) pack(rgb) else null
    }

    internal fun labToArgb(l: Double, a: Double, b: Double): Int = pack(labToLinear(l, a, b))
}

data class TwilightAccents(val glow: Color, val glowSoft: Color, val companion: Color, val deep: Color, val seed: Color)

/**
 * Night paper, shared with the desktop's dark look: a flat charcoal page, lifted sheets and warm white ink.
 * (The name is kept for existing call sites.)
 */
object AppleGrey {
    val Base = Color(0xFF0F1012)
    val Elevated = Color(0xFF1B1C1F)
    val Separator = Color(0xFF2A2B30)
    val Label = Color(0xFFF5F5F2)
    val Secondary = Color(0xFF9B9B98)
}

/** Day paper: a faintly warm sheet, white cards and near-black ink. */
object LightGrey {
    val Base = Color(0xFFF5F4F1)
    val Elevated = Color(0xFFFFFFFF)
    val Separator = Color(0xFFE3E2DD)
    val Label = Color(0xFF141417)
    val Secondary = Color(0xFF66655F)
}

/** Pure black AMOLED surface tokens. */
object AmoledGrey {
    val Base = Color.Black
    val Elevated = Color(0xFF121214)
    val Separator = Color(0xFF26262A)
}