package com.twilightecho.android.mediasession

import com.twilightecho.android.coreclient.*
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

class DesktopLyricsTest {
    private val lines = CoreLyricsView("song", lines = listOf(CoreLyricLine(1000, "one", "一"), CoreLyricLine(2000, "two")))
    private val snapshot = CoreSnapshot(epoch = "test", sequence = 1, track = CoreTrackView("song", title = "Test"),
        currentLyrics = lines, playback = CorePlaybackView(state = "playing", position = 0.5, playbackRate = 2.0))

    @Test fun translationOffsetAndPlaybackRateUseTheSameClock() {
        assertNull(overlayLine(snapshot, 249, LyricsPreferences()))
        assertEquals("one" to "一", overlayLine(snapshot, 250, LyricsPreferences()))
        assertEquals("one" to null, overlayLine(snapshot, 0, LyricsPreferences(showTranslation = false, lyricOffsetMs = 500)))
        assertEquals("two" to null, overlayLine(snapshot, 750, LyricsPreferences()))
        assertEquals("one" to "一", overlayLine(snapshot, 750, LyricsPreferences(lyricOffsetMs = -500)))
    }

    @Test fun neverShowPreviousTrackOrAdvanceWhenPaused() {
        assertNull(overlayLine(snapshot.copy(currentLyrics = lines.copy(trackId = "old")), 500, LyricsPreferences()))
        assertNull(overlayLine(snapshot.copy(currentLyrics = lines.copy(synced = false)), 500, LyricsPreferences()))
        assertNull(overlayLine(snapshot.copy(playback = CorePlaybackView(state = "paused", position = 1.0)), 500, LyricsPreferences()))
    }

    @Test fun leavingForegroundReadsLiveStateEvenIfTheLastBroadcastWasScreenOff() = runTest {
        var awake = false
        val screen = OverlayScreen({ awake }, { false })
        screen.changed()
        delay(600_000)
        awake = true // No wake broadcast reached the service while the app was visible.
        withTimeout(100) { screen.awaitUnlocked { fail("Stale screen state hid the overlay") } }
    }

    @Test fun earlyUnlockBroadcastDoesNotLeaveTheOverlayHidden() = runTest {
        var awake = false
        var locked = true
        var hidden = false
        val screen = OverlayScreen({ awake }, { locked })
        val ready = async { screen.awaitUnlocked { hidden = true } }
        delay(100)
        assertTrue(hidden)
        awake = true
        screen.changed()
        delay(100)
        assertFalse(ready.isCompleted)
        locked = false // The keyguard clears later, without another event or playback snapshot.
        withTimeout(1000) { ready.await() }
    }
}
