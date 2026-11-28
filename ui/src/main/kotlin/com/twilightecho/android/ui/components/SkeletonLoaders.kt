package com.twilightecho.android.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

/**
 * Theme-adaptive shimmer brush for loading skeletons, respecting Reduce Motion ([rememberMotionEnabled]).
 */
@Composable
fun rememberSkeletonBrush(): Brush {
    val onSurface = MaterialTheme.colorScheme.onSurface
    val base = onSurface.copy(alpha = 0.08f)
    val highlight = onSurface.copy(alpha = 0.16f)
    if (!rememberMotionEnabled()) {
        return SolidColor(base)
    }
    val transition = rememberInfiniteTransition(label = "skeletonShimmer")
    val shift by transition.animateFloat(
        initialValue = -300f,
        targetValue = 900f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1200, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "skeletonOffset"
    )
    return Brush.linearGradient(
        colors = listOf(base, highlight, base),
        start = Offset(shift, 0f),
        end = Offset(shift + 320f, 160f)
    )
}

@Composable
fun SkeletonPlaceholder(
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(8.dp),
    brush: Brush = rememberSkeletonBrush()
) {
    Box(modifier.clip(shape).background(brush))
}

@Composable
fun SkeletonTrackRow(
    modifier: Modifier = Modifier,
    brush: Brush = rememberSkeletonBrush()
) {
    Row(
        modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SkeletonPlaceholder(Modifier.size(48.dp), RoundedCornerShape(10.dp), brush)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            SkeletonPlaceholder(Modifier.fillMaxWidth(0.68f).height(15.dp), RoundedCornerShape(6.dp), brush)
            SkeletonPlaceholder(Modifier.fillMaxWidth(0.42f).height(12.dp), RoundedCornerShape(6.dp), brush)
        }
        SkeletonPlaceholder(Modifier.size(width = 36.dp, height = 12.dp), RoundedCornerShape(6.dp), brush)
    }
}

@Composable
fun SkeletonArtworkTile(
    modifier: Modifier = Modifier,
    brush: Brush = rememberSkeletonBrush()
) {
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SkeletonPlaceholder(Modifier.fillMaxWidth().aspectRatio(1f), RoundedCornerShape(16.dp), brush)
        SkeletonPlaceholder(Modifier.fillMaxWidth(0.75f).height(14.dp), RoundedCornerShape(6.dp), brush)
        SkeletonPlaceholder(Modifier.fillMaxWidth(0.48f).height(12.dp), RoundedCornerShape(6.dp), brush)
    }
}

@Composable
fun SkeletonCard(
    modifier: Modifier = Modifier,
    brush: Brush = rememberSkeletonBrush()
) {
    GlassCard(modifier.fillMaxWidth().testTag("skeletonLoader")) {
        Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SkeletonPlaceholder(Modifier.fillMaxWidth(0.45f).height(16.dp), RoundedCornerShape(6.dp), brush)
            SkeletonPlaceholder(Modifier.fillMaxWidth(0.88f).height(13.dp), RoundedCornerShape(6.dp), brush)
            SkeletonPlaceholder(Modifier.fillMaxWidth(0.65f).height(13.dp), RoundedCornerShape(6.dp), brush)
        }
    }
}

@Composable
fun SkeletonTrackList(
    count: Int = 6,
    modifier: Modifier = Modifier
) {
    val brush = rememberSkeletonBrush()
    Column(modifier.fillMaxWidth().testTag("skeletonLoader")) {
        repeat(count.coerceAtLeast(1)) {
            SkeletonTrackRow(brush = brush)
        }
    }
}

@Composable
fun SkeletonArtworkGrid(
    columns: Int = 2,
    rows: Int = 2,
    modifier: Modifier = Modifier
) {
    val brush = rememberSkeletonBrush()
    val cols = columns.coerceAtLeast(1)
    Column(
        modifier.fillMaxWidth().padding(horizontal = 20.dp).testTag("skeletonLoader"),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        repeat(rows.coerceAtLeast(1)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                repeat(cols) {
                    SkeletonArtworkTile(Modifier.weight(1f), brush)
                }
            }
        }
    }
}
