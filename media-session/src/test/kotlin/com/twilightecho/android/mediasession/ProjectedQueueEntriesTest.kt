package com.twilightecho.android.mediasession

import com.twilightecho.android.coreclient.CorePlaybackView
import com.twilightecho.android.coreclient.CoreQueueEntryView
import com.twilightecho.android.coreclient.CoreQueueReference
import com.twilightecho.android.coreclient.CoreQueueWindowView
import com.twilightecho.android.coreclient.CoreSnapshot
import com.twilightecho.android.coreclient.CoreTrackView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProjectedQueueEntriesTest {
    private fun track(id: String) = CoreTrackView(id = id, title = "Track $id")

    @Test
    fun returnsEmptyWhenNoWindowMatchesAndNoActiveTrack() {
        assertTrue(projectedQueueEntries(null, CoreQueueWindowView()).isEmpty())
    }

    @Test
    fun filtersNullTracksAndAppendsMissingActiveTrackInIndexOrder() {
        val t1 = track("t1")
        val t3 = track("t3")
        val active = track("t2")
        val snapshot = CoreSnapshot(
            epoch = "ep-1",
            sequence = 10L,
            track = active,
            queue = CoreQueueReference(id = "q1", revision = 5L, total = 3, index = 1, occurrenceId = "occ-2"),
            playback = CorePlaybackView(queueIndex = 1, queueRevision = 5L)
        )
        val window = CoreQueueWindowView(
            queueId = "q1",
            revision = 5L,
            items = listOf(
                CoreQueueEntryView("occ-1", 0, t1),
                CoreQueueEntryView("occ-null", 5, null),
                CoreQueueEntryView("occ-3", 2, t3)
            )
        )

        val projected = projectedQueueEntries(snapshot, window)
        assertEquals(listOf(0, 1, 2), projected.map { it.index })
        assertEquals(listOf("occ-1", "occ-2", "occ-3"), projected.map { it.occurrenceId })
        assertEquals(listOf("t1", "t2", "t3"), projected.map { it.track?.id })
    }

    @Test
    fun ignoresStaleQueueWindowAndFallsBackToActiveTrack() {
        val active = track("t9")
        val snapshot = CoreSnapshot(
            epoch = "ep-1",
            sequence = 11L,
            track = active,
            queue = CoreQueueReference(id = "q1", revision = 7L, total = 1, index = 0, occurrenceId = "occ-9")
        )
        val staleWindow = CoreQueueWindowView(
            queueId = "q1",
            revision = 6L,
            items = listOf(CoreQueueEntryView("old", 0, track("old")))
        )

        val projected = projectedQueueEntries(snapshot, staleWindow)
        assertEquals(1, projected.size)
        assertEquals("t9", projected.single().track?.id)
        assertEquals("occ-9", projected.single().occurrenceId)
    }
}
