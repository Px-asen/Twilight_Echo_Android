package com.twilightecho.android.ui.components

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class BackgroundVisuals(val useCover: Boolean = true, val imagePath: String? = null,
    val transparency: MutableIntState = mutableIntStateOf(50))
val LocalBackgroundVisuals = staticCompositionLocalOf { BackgroundVisuals() }

/** Vary only the backdrop veil. The midpoint is the original color; keep contrast at either extreme. */
@Composable
internal fun BackgroundVeil(normal: Color, light: Boolean) {
    val delta = (LocalBackgroundVisuals.current.transparency.intValue - 50) / 50f
    val target = when {
        light && delta > 0 -> Color.White
        light -> Color.White.copy(alpha = 0.5f)
        delta < 0 -> Color.Black
        normal.alpha > 0.48f -> Color.Black.copy(alpha = 0.48f)
        else -> Color.White.copy(alpha = 0.1f)
    }
    val color = if (delta == 0f) normal else lerp(normal, target, kotlin.math.abs(delta))
    if (color.alpha > 0f) Box(Modifier.fillMaxSize().background(color))
}
private object BackgroundImageCache {
    private val images = android.util.LruCache<String, ImageBitmap>(2)
    fun get(path: String?) = path?.let(images::get)
    fun put(path: String, image: ImageBitmap) { images.put(path, image) }
}

@Composable
fun rememberBackgroundImage(path: String?): ImageBitmap? {
    val image by key(path) { produceState(BackgroundImageCache.get(path), path) {
        value = if (path == null) null else BackgroundImageCache.get(path) ?: withContext(Dispatchers.IO) {
            BitmapFactory.decodeFile(path)?.asImageBitmap()?.also { BackgroundImageCache.put(path, it) }
        }
    } }
    return image
}

/** Shared by browsing, plugin pages and the full-screen player. User images keep their detail. */
@Composable
fun CustomBackgroundBackdrop(modifier: Modifier = Modifier) {
    val visuals = LocalBackgroundVisuals.current
    val image = rememberBackgroundImage(visuals.imagePath)
    Box(modifier.background(MaterialTheme.colorScheme.background)
        .testTag(if (visuals.imagePath != null) "customImageBackground" else "solidBackground")) {
        image?.let {
            Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            val isLight = MaterialTheme.colorScheme.background.luminance() > 0.18f
            val veil = if (isLight) Color.White.copy(alpha = 0.72f) else Color.Black.copy(alpha = 0.64f)
            BackgroundVeil(veil, isLight)
        }
    }
}
