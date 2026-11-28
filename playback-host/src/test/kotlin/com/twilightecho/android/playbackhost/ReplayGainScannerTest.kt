package com.twilightecho.android.playbackhost

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.adapters.db.LocalLibraryRepository
import com.twilightecho.android.adapters.db.TwilightLocalDatabase
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.coreclient.CueRange
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ReplayGainScannerTest {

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

    @Test
    fun albumModeGroupsTracksChunksOver256SegmentsAndCachesInRoom() = runBlocking {
        // 260 tracks in same album -> must split into 256 + 4 batches (<= 256 limit)
        val tracks = (1..260).map { idx ->
            CoreTrackView(
                id = "t-$idx",
                title = "Track $idx",
                artist = "Ensemble",
                albumArtist = "Ensemble",
                album = "Grand Symphony",
                source = "/music/symphony_$idx.flac",
                size = 10_000L + idx,
                addedAt = 1000L + idx
            )
        }
        repo.syncScanResults(tracks)

        val batchSizes = mutableListOf<Int>()
        var updatedNotifications = 0
        val scanner = ReplayGainScanner(
            repository = repo,
            analyzeLoudness = { _, optionsJson ->
                val opts = Json.parseToJsonElement(optionsJson).jsonObject
                assertEquals(true, opts["album"]?.jsonPrimitive?.booleanOrNull)
                val segs = opts["segments"]!!.jsonArray
                batchSizes += segs.size
                buildJsonObject {
                    put("available", JsonPrimitive(true))
                    put("tracks", buildJsonArray {
                        repeat(segs.size) { i ->
                            add(buildJsonObject {
                                put("integratedLufs", JsonPrimitive(-14.0 - (i % 3)))
                                put("truePeakDb", JsonPrimitive(-0.5))
                            })
                        }
                    })
                    put("album", buildJsonObject {
                        put("integratedLufs", JsonPrimitive(-15.5))
                        put("truePeakDb", JsonPrimitive(-0.2))
                    })
                }.toString()
            },
            scope = scope,
            onUpdated = { updatedNotifications++ }
        )

        scanner.runScan(albumMode = true)
        assertEquals(listOf(256, 4), batchSizes)
        assertEquals(1, updatedNotifications)

        val progress = scanner.progress.value
        assertFalse(progress.running)
        assertEquals(260, progress.completed)
        assertEquals(260, progress.succeeded)
        assertEquals(0, progress.failed)

        val loaded = repo.getTrackById("t-1")!!
        assertEquals(-4.0, loaded.replayGainTrackGainDb!!, 0.001) // -18.0 - (-14.0)
        assertEquals(-2.5, loaded.replayGainAlbumGainDb!!, 0.001) // -18.0 - (-15.5)
        assertEquals(-14.0, loaded.measuredIntegratedLufs!!, 0.001)
        assertEquals(-0.5, loaded.measuredTruePeakDb!!, 0.001)
    }

    @Test
    fun albumBatchFailureFallsBackToPerTrackAndCueTrackForwardsRange() = runBlocking {
        val cue1 = CoreTrackView(
            id = "local:cue:1",
            title = "Cue Part 1",
            artist = "Artist",
            album = "Live Album",
            source = "/music/live.flac",
            cueRange = CueRange(0.0, 120.0)
        )
        val cue2 = CoreTrackView(
            id = "local:cue:2",
            title = "Cue Part 2",
            artist = "Artist",
            album = "Live Album",
            source = "/music/live.flac",
            cueRange = CueRange(120.0, 240.0)
        )
        repo.syncScanResults(listOf(cue1, cue2))

        val seenOptions = mutableListOf<String>()
        val scanner = ReplayGainScanner(
            repository = repo,
            analyzeLoudness = { _, optionsJson ->
                seenOptions += optionsJson
                val opts = Json.parseToJsonElement(optionsJson).jsonObject
                if ("segments" in opts) {
                    """{"available":false,"error":"batch failed"}"""
                } else {
                    val start = opts["startSeconds"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                    val lufs = if (start < 10.0) -12.0 else -16.0
                    """{"available":true,"integratedLufs":$lufs,"truePeakDb":-1.0}"""
                }
            },
            scope = scope
        )

        scanner.runScan(albumMode = true)
        assertEquals(3, seenOptions.size) // 1 failed batch + 2 single fallbacks
        assertEquals(2, scanner.progress.value.succeeded)

        val t1 = repo.getTrackById("local:cue:1")!!
        val t2 = repo.getTrackById("local:cue:2")!!
        assertEquals(-6.0, t1.replayGainTrackGainDb!!, 0.001)
        assertEquals(-2.0, t2.replayGainTrackGainDb!!, 0.001)

        // Single track analysis API
        val singleRes = scanner.analyzeTrack(cue1)
        assertTrue(singleRes.isSuccess)
        assertNotNull(singleRes.getOrNull())
        assertEquals(-6.0, singleRes.getOrThrow().replayGainTrackGainDb, 0.001)
    }

    @Test
    fun cueSubTracksHitCacheOnRescanAndPreserveReplayGainAcrossSyncScanResults() = runBlocking {
        val cue1 = CoreTrackView(
            id = "local:cue:1",
            title = "Cue Part 1",
            artist = "Artist",
            albumArtist = "Artist",
            album = "Live Album",
            source = "/music/live.flac",
            cueRange = CueRange(0.0, 120.0),
            size = 50_000L,
            addedAt = 1_000L
        )
        val cue2 = CoreTrackView(
            id = "local:cue:2",
            title = "Cue Part 2",
            artist = "Artist",
            albumArtist = "Artist",
            album = "Live Album",
            source = "/music/live.flac",
            cueRange = CueRange(120.0, 240.0),
            size = 50_000L,
            addedAt = 1_000L
        )
        repo.syncScanResults(listOf(cue1, cue2))

        var analyzeInvocations = 0
        val scanner = ReplayGainScanner(
            repository = repo,
            analyzeLoudness = { _, optionsJson ->
                analyzeInvocations++
                val opts = Json.parseToJsonElement(optionsJson).jsonObject
                assertEquals(true, opts["album"]?.jsonPrimitive?.booleanOrNull)
                buildJsonObject {
                    put("available", JsonPrimitive(true))
                    put("tracks", buildJsonArray {
                        add(buildJsonObject {
                            put("integratedLufs", JsonPrimitive(-12.0))
                            put("truePeakDb", JsonPrimitive(-0.4))
                        })
                        add(buildJsonObject {
                            put("integratedLufs", JsonPrimitive(-16.0))
                            put("truePeakDb", JsonPrimitive(-0.8))
                        })
                    })
                    put("album", buildJsonObject {
                        put("integratedLufs", JsonPrimitive(-14.5))
                        put("truePeakDb", JsonPrimitive(-0.2))
                    })
                }.toString()
            },
            scope = scope
        )

        // First scan computes & caches per-CUE-track gains
        scanner.runScan(albumMode = true)
        assertEquals(1, analyzeInvocations)
        assertEquals(2, scanner.progress.value.succeeded)

        // (a) Second scan (album mode and track mode) hits replay_gain_cache for CUE sub-tracks
        scanner.runScan(albumMode = true)
        assertEquals(1, analyzeInvocations)
        assertEquals(2, scanner.progress.value.succeeded)

        scanner.runScan(albumMode = false)
        assertEquals(1, analyzeInvocations)
        assertEquals(2, scanner.progress.value.succeeded)

        // (b) Re-syncing fresh CUE CoreTrackViews (with null ReplayGain) preserves per-CUE-track ReplayGain
        repo.syncScanResults(listOf(cue1, cue2))
        val byId1 = repo.getTrackById("local:cue:1")!!
        val byId2 = repo.getTrackById("local:cue:2")!!
        assertEquals(-6.0, byId1.replayGainTrackGainDb!!, 0.001)
        assertEquals(-3.5, byId1.replayGainAlbumGainDb!!, 0.001)
        assertEquals(-2.0, byId2.replayGainTrackGainDb!!, 0.001)
        assertEquals(-3.5, byId2.replayGainAlbumGainDb!!, 0.001)

        val allTracks = repo.getAllTracks().associateBy { it.id }
        assertEquals(-6.0, allTracks["local:cue:1"]!!.replayGainTrackGainDb!!, 0.001)
        assertEquals(-2.0, allTracks["local:cue:2"]!!.replayGainTrackGainDb!!, 0.001)
    }
}
