package com.twilightecho.android.ui.components

import android.graphics.Bitmap
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import com.twilightecho.android.ui.theme.Echo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/** Ink coverage on a coarse grid, 0 to 1 per cell: a cover read as a halftone screen. */
@Immutable
class EchoScreen(val n: Int, val ink: FloatArray, val invertInDark: Boolean) {
    /** Bilinear coverage at [u], [v] (0..1 across the image); outside it, the nearest edge. */
    fun at(u: Float, v: Float, dark: Boolean): Float {
        val last = (n - 1).toFloat()
        val fx = (u * n - 0.5f).coerceIn(0f, last)
        val fy = (v * n - 0.5f).coerceIn(0f, last)
        val x0 = fx.toInt(); val y0 = fy.toInt()
        val x1 = (x0 + 1).coerceAtMost(n - 1); val y1 = (y0 + 1).coerceAtMost(n - 1)
        val tx = fx - x0; val ty = fy - y0
        val top = ink[y0 * n + x0] + (ink[y0 * n + x1] - ink[y0 * n + x0]) * tx
        val bottom = ink[y1 * n + x0] + (ink[y1 * n + x1] - ink[y1 * n + x0]) * tx
        val v2 = top + (bottom - top) * ty
        return if (dark && invertInDark) 1f - v2 else v2
    }
}

/** What a page reads from a cover: its hues, strongest first (empty for grey covers), and its screen. */
@Immutable
class EchoPrint(val hues: List<FloatArray>, val screen: EchoScreen?)

object EchoPrints {
    private val cache = LruCache<String, EchoPrint>(96)

    /** A soft round spot, printed where there is no cover to screen. */
    val Spot: EchoScreen by lazy {
        val n = 48
        EchoScreen(n, FloatArray(n * n) { i ->
            val x = ((i % n) + 0.5f) / n; val y = ((i / n) + 0.5f) / n
            val d = sqrt((x - 0.56f) * (x - 0.56f) + (y - 0.44f) * (y - 0.44f))
            val t = ((d - 0.08f) / 0.34f).coerceIn(0f, 1f)
            1f - t * t * (3f - 2f * t)
        }, invertInDark = false)
    }

    fun cached(key: String): EchoPrint? = synchronized(cache) { cache.get(key) }

    /** Reads hues and a 48×48 screen from a bitmap; safe on any thread. */
    fun read(key: String, source: Bitmap): EchoPrint {
        cached(key)?.let { return it }
        val side = 144
        val soft = if (source.config == Bitmap.Config.HARDWARE) source.copy(Bitmap.Config.ARGB_8888, false) else source
        val scaled = Bitmap.createScaledBitmap(soft, side, side, true)
        val px = IntArray(side * side)
        scaled.getPixels(px, 0, side, 0, 0, side, side)
        if (scaled !== soft) scaled.recycle()
        if (soft !== source) soft.recycle()
        val print = EchoPrint(paletteOf(px, side), screenOf(px, side))
        synchronized(cache) { cache.put(key, print) }
        return print
    }

    private fun labOf(argb: Int): FloatArray =
        Echo.rgbToLab(((argb shr 16) and 0xFF) / 255f, ((argb shr 8) and 0xFF) / 255f, (argb and 0xFF) / 255f)

    /** The tones of the image as ink coverage, auto-levelled so every cover prints the full run of dots. */
    internal fun screenOf(px: IntArray, side: Int): EchoScreen? {
        val n = 48
        val s = side / n
        if (s < 1) return null
        val light = FloatArray(n * n)
        for (j in 0 until n) for (i in 0 until n) {
            var sum = 0f
            for (sj in 0 until s) for (si in 0 until s) {
                val p = px[(j * s + sj) * side + i * s + si]
                val a = ((p ushr 24) and 0xFF) / 255f
                sum += labOf(p)[0] * a + (1f - a)
            }
            light[j * n + i] = sum / (s * s)
        }
        val sorted = light.sortedArray()
        var lo = sorted[sorted.size * 4 / 100]
        var hi = sorted[sorted.size * 96 / 100]
        // A nearly flat cover prints as an even mid tone rather than noise stretched to full range.
        if (hi - lo < 0.12f) { val mid = (lo + hi) / 2; lo = mid - 0.06f; hi = mid + 0.06f }
        return EchoScreen(n, FloatArray(n * n) { (1f - (light[it] - lo) / (hi - lo)).coerceIn(0f, 1f) }, invertInDark = true)
    }

    /**
     * Up to three distinct hues, strongest first: a chroma-weighted hue histogram over a sample grid,
     * taking peaks at least 45° apart. Grey images give none.
     */
    internal fun paletteOf(px: IntArray, side: Int): List<FloatArray> {
        val n = 40; val bins = 24
        val acc = Array(bins) { FloatArray(4) }
        var count = 0f
        for (j in 0 until n) for (i in 0 until n) {
            val x = ((i * 2 + 1) * side / (n * 2)).coerceAtMost(side - 1)
            val y = ((j * 2 + 1) * side / (n * 2)).coerceAtMost(side - 1)
            val p = px[y * side + x]
            if (((p ushr 24) and 0xFF) < 128) continue
            val v = labOf(p)
            count += 1f
            val c = sqrt(v[1] * v[1] + v[2] * v[2])
            if (v[0] !in 0.16f..0.96f || c < 0.03f) continue
            val w = c * (1.1f - abs(v[0] - 0.6f))
            val turn = ((atan2(v[2], v[1]) / (2 * PI.toFloat())) % 1f + 1f) % 1f
            val bin = (turn * bins).toInt() % bins
            acc[bin][0] += w; acc[bin][1] += v[0] * w; acc[bin][2] += v[1] * w; acc[bin][3] += v[2] * w
        }
        if (count < 1f) return emptyList()
        val total = acc.sumOf { it[0].toDouble() }.toFloat()
        if (total < count * 0.006f) return emptyList()
        fun score(k: Int) = acc[k][0] + 0.5f * (acc[(k + bins - 1) % bins][0] + acc[(k + 1) % bins][0])
        fun apart(x: Int, y: Int): Boolean { val d = abs(x - y); return minOf(d, bins - d) >= 3 }
        val picked = mutableListOf<Int>()
        var top = 0f
        while (picked.size < 3) {
            val k = (0 until bins).filter { k -> picked.all { apart(k, it) } }.maxByOrNull(::score) ?: break
            val s = score(k)
            if (picked.isEmpty()) top = s else if (s <= 0f || s < top * 0.12f) break
            picked += k
        }
        return picked.mapNotNull { best ->
            val sum = FloatArray(4)
            for (k in intArrayOf((best + bins - 1) % bins, best, (best + 1) % bins)) for (q in 0..3) sum[q] += acc[k][q]
            if (sum[0] > 0f) floatArrayOf(sum[1] / sum[0], sum[2] / sum[0], sum[3] / sum[0]) else null
        }
    }
}

/**
 * The print of [artwork]: its hues and halftone screen, read once off the main thread and cached.
 * Placeholder art prints nothing, so pages fall back to their stock hue and the soft spot.
 */
@Composable
fun rememberEchoPrint(artwork: TrackArtworkVisual?): EchoPrint? {
    val real = artwork?.takeIf { it.isRealEmbeddedArt } ?: return null
    var print by remember(real.cacheKey) { mutableStateOf(EchoPrints.cached(real.cacheKey)) }
    LaunchedEffect(real.cacheKey) {
        if (print == null) print = withContext(Dispatchers.Default) {
            runCatching { EchoPrints.read(real.cacheKey, real.imageBitmap.asAndroidBitmap()) }.getOrNull()
        }
    }
    return print
}
