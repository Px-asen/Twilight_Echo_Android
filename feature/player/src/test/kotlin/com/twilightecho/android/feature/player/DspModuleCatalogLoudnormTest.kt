package com.twilightecho.android.feature.player

import com.twilightecho.android.coreclient.CollectionSort
import com.twilightecho.android.coreclient.CollectionSortField
import com.twilightecho.android.coreclient.CoreTrackView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DspModuleCatalogLoudnormTest {

    @Test
    fun replayGainModuleExposesLoudnormModeOption() {
        val replayGain = dspModules.single { it.type == "replayGain" }
        val mode = replayGain.controls.filterIsInstance<DspControl.Choice>().single { it.key == "mode" }
        assertTrue(mode.options.any { it.first == "loudnorm" && it.second.isNotBlank() })
        assertEquals(listOf("off", "track", "album", "loudnorm"), mode.options.map { it.first })
    }

    @Test
    fun browseCollectionSupportsYearAddedAtAndTrackNumberSorts() {
        val tracks = listOf(
            CoreTrackView("a", title = "A", releaseDate = "2024", addedAt = 300L, discNumber = 2, trackNumber = 1),
            CoreTrackView("b", title = "B", releaseDate = "2020", addedAt = 100L, discNumber = 1, trackNumber = 5),
            CoreTrackView("c", title = "C", releaseDate = "2022", addedAt = 200L, discNumber = 1, trackNumber = 2)
        )
        assertEquals(
            listOf("b", "c", "a"),
            browseCollection(tracks, "", CollectionSort(CollectionSortField.YEAR)).map { it.id }
        )
        assertEquals(
            listOf("a", "c", "b"),
            browseCollection(tracks, "", CollectionSort(CollectionSortField.ADDED_AT, descending = true)).map { it.id }
        )
        assertEquals(
            listOf("c", "b", "a"),
            browseCollection(tracks, "", CollectionSort(CollectionSortField.TRACK_NUMBER)).map { it.id }
        )
    }
}
