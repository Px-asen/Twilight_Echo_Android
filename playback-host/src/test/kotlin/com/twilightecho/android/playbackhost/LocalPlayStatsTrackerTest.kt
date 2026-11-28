package com.twilightecho.android.playbackhost

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.adapters.db.LocalLibraryRepository
import com.twilightecho.android.adapters.db.TwilightLocalDatabase
import com.twilightecho.android.coreclient.CorePhase
import com.twilightecho.android.coreclient.CorePlaybackView
import com.twilightecho.android.coreclient.CoreQueueReference
import com.twilightecho.android.coreclient.CoreSnapshot
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.runtimehost.AudioEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalPlayStatsTrackerTest {

    private lateinit var db: TwilightLocalDatabase
    private lateinit var repo: LocalLibraryRepository
    private lateinit var scope: CoroutineScope

    @Before
    fun setUp() {
        db = TwilightLocalDatabase.createInMemory(ApplicationProvider.getApplicationContext())
        repo = LocalLibraryRepository(db)
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    @After
    fun tearDown() {
        scope.cancel()
        db.close()
    }

    private fun snapshot(
        track: CoreTrackView,
        occId: String,
        state: String,
        positionSec: Double,
        durationSec: Double = 180.0
    ) = CoreSnapshot(
        epoch = "epoch-1",
        sequence = 1L,
        phase = CorePhase.READY,
        track = track,
        playback = CorePlaybackView(state = state, position = positionSec, duration = durationSec),
        queue = CoreQueueReference(id = "default", revision = 1L, total = 2, index = 0, occurrenceId = occId)
    )

    @Test
    fun recordsPlayAfterThresholdQuickSkipAndSmartGroups() = runBlocking {
        val t1 = CoreTrackView(id = "t1", title = "Song One", source = "/music/1.flac", duration = 180.0)
        val t2 = CoreTrackView(id = "t2", title = "Song Two", source = "/music/2.flac", duration = 180.0)
        val t3 = CoreTrackView(id = "t3", title = "Song Three", source = "/music/3.flac", duration = 8.0)
        repo.syncScanResults(listOf(t1, t2, t3))

        var nowMs = 1_000_000L
        val tracker = LocalPlayStatsTracker(repo, scope, clockMs = { nowMs })

        // 1. t1 plays for 32 seconds in ticks -> records 1 play
        tracker.onSnapshot(snapshot(t1, "occ-1", "playing", 0.0))
        repeat(8) { step ->
            nowMs += 4_000L
            tracker.onSnapshot(snapshot(t1, "occ-1", "playing", (step + 1) * 4.0))
        }
        assertEquals(1, tracker.playStats.value["t1"]?.playCount)

        // 2. Switch to t2, play only 3 seconds, then switch to t3 -> t2 records 1 skip
        tracker.onSnapshot(snapshot(t2, "occ-2", "playing", 0.0))
        nowMs += 3_000L
        tracker.onSnapshot(snapshot(t2, "occ-2", "playing", 3.0))
        nowMs += 500L
        tracker.onSnapshot(snapshot(t3, "occ-3", "playing", 0.0, durationSec = 8.0))
        assertEquals(1, tracker.playStats.value["t2"]?.skipCount)
        assertEquals(0, tracker.playStats.value["t2"]?.playCount ?: 0)

        // 3. t3 finishes naturally via TrackEnded("eof") -> records play once without double count
        nowMs += 2_000L
        tracker.onTrackEnded("eof")
        assertEquals(1, tracker.playStats.value["t3"]?.playCount)

        // 4. Ratings and manual play/skip
        tracker.setRating("t2", 4.5)
        tracker.recordPlay("t1")
        assertEquals(2, tracker.playStats.value["t1"]?.playCount)
        assertEquals(9, tracker.playStats.value["t2"]?.ratingHalfStars)

        assertEquals(listOf("t1", "t3"), tracker.mostPlayedTracks.value.map { it.id })
        assertTrue(tracker.recentlyPlayedTracks.value.isNotEmpty())
        assertEquals(listOf("t2"), tracker.topRatedTracks.value.map { it.id })
    }

    @Test
    fun lateTrackEndedDoesNotFalselyCreditNewlyTransitionedTrack() = runBlocking {
        val t1 = CoreTrackView(id = "t1", title = "Song One", source = "/music/1.flac", duration = 8.0)
        val t2 = CoreTrackView(id = "t2", title = "Song Two", source = "/music/2.flac", duration = 180.0)
        repo.syncScanResults(listOf(t1, t2))

        var nowMs = 2_000_000L
        val tracker = LocalPlayStatsTracker(repo, scope, clockMs = { nowMs })

        // 1. t1 plays for 2s at queueIndex=0, then CoreSnapshot transitions to t2 at queueIndex=1
        tracker.onSnapshot(
            CoreSnapshot(
                epoch = "epoch-1",
                sequence = 1L,
                phase = CorePhase.READY,
                track = t1,
                playback = CorePlaybackView(state = "playing", position = 0.0, duration = 8.0),
                queue = CoreQueueReference(id = "default", revision = 1L, total = 2, index = 0, occurrenceId = "occ-1")
            )
        )
        nowMs += 2_000L
        tracker.onSnapshot(
            CoreSnapshot(
                epoch = "epoch-1",
                sequence = 2L,
                phase = CorePhase.READY,
                track = t2,
                playback = CorePlaybackView(state = "playing", position = 0.0, duration = 180.0),
                queue = CoreQueueReference(id = "default", revision = 1L, total = 2, index = 1, occurrenceId = "occ-2")
            )
        )

        // Late TrackEnded("eof") dispatched for occ-1:t1 / queueIndex=0 must credit t1, NEVER t2
        tracker.onTrackEnded("eof", expectedOccurrenceKey = "occ-1:t1", queueIndex = 0)
        assertEquals(1, tracker.playStats.value["t1"]?.playCount)
        assertEquals(0, tracker.playStats.value["t2"]?.playCount ?: 0)

        // Even if occKey wasn't captured before snapshot transitioned, queueIndex mismatch (0 vs 1) rejects t2
        tracker.onTrackEnded("eof", expectedOccurrenceKey = "occ-2:t2", queueIndex = 0)
        assertEquals(0, tracker.playStats.value["t2"]?.playCount ?: 0)

        // End-to-end observe(): captured occKey at event dispatch prevents async race
        val snapshots = MutableSharedFlow<CoreSnapshot?>(extraBufferCapacity = 8)
        var listener: ((AudioEvent) -> Unit)? = null
        tracker.observe(snapshots) { cb ->
            listener = cb
            Unit
        }
        val t3 = CoreTrackView(id = "t3", title = "Song Three", source = "/music/3.flac", duration = 10.0)
        val t4 = CoreTrackView(id = "t4", title = "Song Four", source = "/music/4.flac", duration = 180.0)
        repo.syncScanResults(listOf(t1, t2, t3, t4))

        tracker.onSnapshot(
            CoreSnapshot(
                epoch = "epoch-1",
                sequence = 3L,
                phase = CorePhase.READY,
                track = t3,
                playback = CorePlaybackView(state = "playing", position = 0.0, duration = 10.0),
                queue = CoreQueueReference(id = "default", revision = 1L, total = 4, index = 2, occurrenceId = "occ-3")
            )
        )
        // Fire TrackEnded for t3, then synchronously advance activeSession to t4 before async coroutine executes
        listener!!.invoke(AudioEvent.TrackEnded(queueIndex = 2, reason = "eof"))
        tracker.onSnapshot(
            CoreSnapshot(
                epoch = "epoch-1",
                sequence = 4L,
                phase = CorePhase.READY,
                track = t4,
                playback = CorePlaybackView(state = "playing", position = 0.0, duration = 180.0),
                queue = CoreQueueReference(id = "default", revision = 1L, total = 4, index = 3, occurrenceId = "occ-4")
            )
        )
        delay(100)
        assertEquals(1, tracker.playStats.value["t3"]?.playCount)
        assertEquals(0, tracker.playStats.value["t4"]?.playCount ?: 0)
    }
}
