package com.twilightecho.android.ui.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.twilightecho.android.ui.theme.LocalContentSurfaceOpacity
import com.twilightecho.android.ui.theme.sanitizeSurfaceOpacity

/** Returns true when Android 12+ RenderEffect real-time GPU blur is supported. */
fun isRealtimeBlurSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * Applies API 31+ [BlurEffect] strictly for background-only layers (never directly on a container
 * holding foreground text or icons). No-op on API 26–30.
 */
fun Modifier.twilightBackdropBlur(radius: Dp = 20.dp): Modifier = composed {
    if (!isRealtimeBlurSupported() || !radius.isSpecified || radius <= 0.dp) return@composed this
    val radiusPx = with(LocalDensity.current) { radius.toPx() }
    if (!radiusPx.isFinite() || radiusPx <= 0f) return@composed this
    graphicsLayer {
        renderEffect = BlurEffect(radiusPx, radiusPx, TileMode.Clamp)
    }
}

/**
 * Translucent glass surface backed by [LocalContentSurfaceOpacity] and a subtle specular hairline
 * border derived from `onSurface` so it adapts cleanly across Dark, AMOLED, and Light modes.
 */
fun Modifier.twilightGlass(
    shape: Shape = RoundedCornerShape(16.dp),
    containerColor: Color? = null,
    contentOpacity: Float? = null,
    applyAlpha: Boolean = true,
    borderAlpha: Float = 0.10f
): Modifier = composed {
    val colors = MaterialTheme.colorScheme
    val opacity = sanitizeSurfaceOpacity(contentOpacity ?: LocalContentSurfaceOpacity.current)
    val base = containerColor ?: colors.surfaceContainerHigh
    val fill = if (applyAlpha) base.copy(alpha = opacity) else base
    val borderBrush = Brush.verticalGradient(
        listOf(
            colors.onSurface.copy(alpha = borderAlpha),
            colors.onSurface.copy(alpha = borderAlpha * 0.25f)
        )
    )
    this.clip(shape)
        .background(fill)
        .border(0.75.dp, borderBrush, shape)
}

/**
 * Layered glass container: renders an optional [backdrop] inside an API 31+ blurred background layer
 * beneath a crisp [twilightGlass] foreground surface, falling back gracefully to [contentOpacity]
 * translucency on API 26–30.
 */
@Composable
fun TwilightGlassSurface(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp),
    containerColor: Color = MaterialTheme.colorScheme.surfaceContainerHigh,
    contentOpacity: Float = LocalContentSurfaceOpacity.current,
    blurRadius: Dp = 20.dp,
    backdrop: (@Composable BoxScope.() -> Unit)? = null,
    content: @Composable BoxScope.() -> Unit
) {
    Box(modifier.clip(shape)) {
        if (backdrop != null) {
            Box(
                Modifier.matchParentSize()
                    .then(if (isRealtimeBlurSupported()) Modifier.twilightBackdropBlur(blurRadius) else Modifier)
            ) {
                backdrop()
            }
        }
        Box(
            Modifier.matchParentSize().twilightGlass(
                shape = shape,
                containerColor = containerColor,
                contentOpacity = contentOpacity
            )
        )
        content()
    }
}
