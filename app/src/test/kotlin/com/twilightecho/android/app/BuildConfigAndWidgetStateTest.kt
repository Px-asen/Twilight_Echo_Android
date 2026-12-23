package com.twilightecho.android.app

import com.twilightecho.android.app.widget.WidgetFavoriteRefresh
import com.twilightecho.android.app.widget.WidgetPlaybackState
import com.twilightecho.android.coreclient.CorePlaybackView
import com.twilightecho.android.coreclient.CoreSnapshot
import com.twilightecho.android.coreclient.CoreTrackView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BuildConfigAndWidgetStateTest {
    @Test
    fun buildConfigExposesDynamicAppVersionAndId() {
        assertEquals("com.twilightecho.android", BuildConfig.APPLICATION_ID)
        assertEquals(System.getProperty("app.versionName"), BuildConfig.VERSION_NAME)
        assertEquals(System.getProperty("app.versionCode"), BuildConfig.VERSION_CODE.toString())
    }

    @Test
    fun widgetStateHandlesEmptySnapshotSafely() {
        val state = WidgetPlaybackState.fromSnapshot(
            snapshot = null,
            defaultTitle = "Not Playing",
            defaultSubtitle = "Tap to open"
        )
        assertFalse(state.hasTrack)
        assertFalse(state.isPlaying)
        assertFalse(state.isFavorite)
        assertNull(state.trackId)
        assertEquals("Not Playing", state.title)
        assertEquals("Tap to open", state.artist)

        val noTrackPlayingSnap = CoreSnapshot(
            epoch = "ep-0",
            sequence = 0L,
            track = null,
            playback = CorePlaybackView(state = "playing")
        )
        val noTrackState = WidgetPlaybackState.fromSnapshot(noTrackPlayingSnap)
        assertFalse(noTrackState.hasTrack)
        assertFalse(noTrackState.isPlaying)
    }

    @Test
    fun widgetStateMapsPlayingFavoriteAndNcmTracks() {
        val localTrack = CoreTrackView(
            id = "local-1",
            title = "Golden Hour",
            artist = "Twilight",
            album = "Echoes",
            source = "/music/golden.flac"
        )
        val localSnap = CoreSnapshot(
            epoch = "ep-1",
            sequence = 1L,
            track = localTrack,
            playback = CorePlaybackView(state = "playing"),
            favoriteTrackIds = listOf("local-1")
        )
        val localState = WidgetPlaybackState.fromSnapshot(localSnap)
        assertTrue(localState.hasTrack)
        assertTrue(localState.isPlaying)
        assertTrue(localState.isFavorite)
        assertFalse(localState.isNcmTrack)
        assertEquals("Golden Hour", localState.title)
        assertEquals("Twilight · Echoes", localState.artist)

        val ncmTrack = CoreTrackView(
            id = "ncm-1",
            title = "Yozora",
            artist = "Artist",
            source = "provider://ncm/12345"
        )
        val ncmSnap = CoreSnapshot(
            epoch = "ep-1",
            sequence = 2L,
            track = ncmTrack,
            playback = CorePlaybackView(state = "paused"),
            favoriteTrackIds = emptyList()
        )
        val ncmState = WidgetPlaybackState.fromSnapshot(ncmSnap, cloudLikedOverride = true)
        assertTrue(ncmState.hasTrack)
        assertFalse(ncmState.isPlaying)
        assertTrue(ncmState.isNcmTrack)
        assertTrue(ncmState.isFavorite)
    }

    @Test fun widgetStateUsesOnlyQqAccountLikesEvenForCachedSongs() {
        val id = "provider://qq/qq%3Ademo"
        for (source in listOf(id, "provider://~cache/demo")) {
            val snapshot = CoreSnapshot(epoch = "qq", sequence = 1L,
                track = CoreTrackView(id, title = "测试", source = source), favoriteTrackIds = listOf(id))
            assertFalse(WidgetPlaybackState.fromSnapshot(snapshot).isFavorite)
            assertFalse(WidgetPlaybackState.fromSnapshot(snapshot, cloudLikedOverride = false).isFavorite)
            assertTrue(WidgetPlaybackState.fromSnapshot(snapshot.copy(favoriteTrackIds = emptyList()), cloudLikedOverride = true).isFavorite)
        }
    }

    @Test
    fun widgetStateHandlesBufferingBlankFieldsAndNcmOverrideEdgeCases() {
        val ncmFallbackSnap = CoreSnapshot(
            epoch = "ep-2",
            sequence = 3L,
            track = CoreTrackView(
                id = "ncm-fb",
                title = "   ",
                artist = "",
                album = " ",
                source = "provider://ncm/fallback?id=999"
            ),
            playback = CorePlaybackView(state = "buffering"),
            favoriteTrackIds = listOf("ncm-fb")
        )
        val overriddenFalse = WidgetPlaybackState.fromSnapshot(
            snapshot = ncmFallbackSnap,
            cloudLikedOverride = false,
            defaultTitle = "No Track",
            defaultSubtitle = "Open App"
        )
        assertTrue(overriddenFalse.isPlaying)
        assertTrue(overriddenFalse.isNcmTrack)
        assertFalse(overriddenFalse.isFavorite)
        assertEquals("No Track", overriddenFalse.title)
        assertEquals("Open App", overriddenFalse.artist)

        val fallbackToSnapshotFavorites = WidgetPlaybackState.fromSnapshot(
            snapshot = ncmFallbackSnap,
            cloudLikedOverride = null
        )
        assertTrue(fallbackToSnapshotFavorites.isFavorite)

        val subsonicSnap = CoreSnapshot(
            epoch = "ep-3",
            sequence = 4L,
            track = CoreTrackView(
                id = "sub-99",
                title = "Subsonic Track",
                artist = "Navidrome",
                source = "provider://subsonic/99"
            ),
            playback = CorePlaybackView(state = "loading"),
            favoriteTrackIds = listOf("sub-99")
        )
        val subsonicState = WidgetPlaybackState.fromSnapshot(subsonicSnap, cloudLikedOverride = false)
        assertFalse(subsonicState.isNcmTrack)
        assertFalse(subsonicState.isPlaying)
        assertTrue(subsonicState.isFavorite)
    }

    @Test
    fun widgetFavoriteRefreshIncrementsMonotonically() {
        val initial = WidgetFavoriteRefresh.revision.value
        val first = WidgetFavoriteRefresh.bump()
        val second = WidgetFavoriteRefresh.bump()
        assertEquals(initial + 1L, first)
        assertEquals(first + 1L, second)
        assertEquals(second, WidgetFavoriteRefresh.revision.value)
    }
}
