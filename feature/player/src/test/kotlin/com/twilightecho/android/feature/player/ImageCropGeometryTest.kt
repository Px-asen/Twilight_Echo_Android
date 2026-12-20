package com.twilightecho.android.feature.player

import com.twilightecho.android.playbackhost.ImageCrop
import org.junit.Assert.*
import org.junit.Test

class ImageCropGeometryTest {
    @Test fun fitAndPanClampToTheUprightImage() {
        val start = CropPosition()
        assertEquals(ImageCrop(0.25f, 0f, 0.5f, 1f), start.region(0.5f))
        assertEquals(ImageCrop(0f, 0.25f, 1f, 0.5f), start.region(2f))
        assertEquals(ImageCrop(0f, 0f, 0.5f, 1f), start.transform(0.5f, 0.1f, 10f, 5f).region(0.5f))
        assertEquals(ImageCrop(0f, 0.5f, 1f, 0.5f), start.transform(2f, 1f, -3f, -7f).region(2f))
    }

    @Test fun zoomTracksThePinchCenterAndCannotExposeEmptyPixels() {
        val start = CropPosition()
        val zoomed = start.transform(1f, 2f, pivotX = 0.25f, pivotY = 0.75f)
        assertEquals(ImageCrop(0.125f, 0.375f, 0.5f, 0.5f), zoomed.region(1f))
        assertEquals(start, zoomed.transform(1f, 1f))
        val panned = zoomed.transform(1f, 50f, -2f, 3f)
        assertEquals(CropPosition.MAX_ZOOM, panned.zoom)
        assertEquals(0.875f, panned.region(1f).let { it.left + it.width }, 0.00001f)
        val edge = panned.transform(1f, panned.zoom, -1f)
        assertEquals(1f, edge.region(1f).let { it.left + it.width }, 0.00001f)
        assertEquals(0f, edge.region(1f).top, 0.00001f)
    }
}
