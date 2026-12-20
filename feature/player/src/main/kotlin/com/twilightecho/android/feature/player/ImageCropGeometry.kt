package com.twilightecho.android.feature.player

import com.twilightecho.android.playbackhost.ImageCrop

/** Zoom is relative to the smallest scale that fills the frame. Coordinates are fractions of the image. */
internal data class CropPosition(val zoom: Float = 1f, val centerX: Float = 0.5f, val centerY: Float = 0.5f) {
    fun region(frameToImageAspect: Float): ImageCrop {
        val w = minOf(1f, frameToImageAspect) / zoom
        val h = minOf(1f, 1f / frameToImageAspect) / zoom
        return ImageCrop((centerX - w / 2).coerceIn(0f, 1f - w), (centerY - h / 2).coerceIn(0f, 1f - h), w, h)
    }

    /** Keep the image point under the fingers fixed during a pinch. Pan and pivot are in frame units. */
    fun transform(frameToImageAspect: Float, newZoom: Float, panX: Float = 0f, panY: Float = 0f,
        pivotX: Float = 0.5f, pivotY: Float = 0.5f): CropPosition {
        val from = region(frameToImageAspect)
        val next = newZoom.coerceIn(1f, MAX_ZOOM)
        fun center(start: Float, extent: Float, pan: Float, pivot: Float): Float {
            val size = (extent * (zoom / next)).coerceAtMost(1f)
            val anchor = start + pivot * extent
            return (anchor + (0.5f - pivot - pan) * size).coerceIn(size / 2, 1f - size / 2)
        }
        return CropPosition(next, center(from.left, from.width, panX, pivotX), center(from.top, from.height, panY, pivotY))
    }

    companion object { const val MAX_ZOOM = 5f }
}
