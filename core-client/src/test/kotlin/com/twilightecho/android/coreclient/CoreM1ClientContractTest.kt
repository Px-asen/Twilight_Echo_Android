package com.twilightecho.android.coreclient

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CoreM1ClientContractTest {

    @Test
    fun `CoreLyricLine words and romanization round-trip while staying compatible with legacy JSON`() {
        val json = DefaultCoreClient.DefaultJson
        val legacy = json.decodeFromString<CoreLyricLine>("""{"timeMs":1200,"text":"Hello"}""")
        assertTrue(legacy.words.isEmpty())
        assertEquals(null, legacy.romanization)

        val rich = CoreLyricLine(
            timeMs = 2400L,
            text = "夜に駆ける",
            translation = "向夜晚奔去",
            words = listOf(
                CoreLyricWord(2400L, 2700L, "夜に"),
                CoreLyricWord(2700L, 3200L, "駆ける")
            ),
            romanization = "yoru ni kakeru"
        )
        val encoded = json.encodeToString(rich)
        val decoded = json.decodeFromString<CoreLyricLine>(encoded)
        assertEquals(rich, decoded)
    }

    @Test
    fun `DefaultCoreClient preserves loaded queue span across queueRevision updates and resets on queue change`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val events = MutableSharedFlow<CoreEventMessage>(extraBufferCapacity = 8)
        val windowQueries = mutableListOf<Pair<Int, Int>>()
        var currentQueueId = "default"
        var currentRev = 1L

        val fakeTransport = object : CoreTransport {
            override val stateEvents = events
            override suspend fun sendRequest(envelope: CoreRequestEnvelope): CoreResponseEnvelope {
                return when (envelope.name) {
                    "core.getSnapshot" -> CoreResponseEnvelope(
                        requestId = envelope.requestId,
                        epoch = "epoch-1",
                        ok = true,
                        value = DefaultCoreClient.DefaultJson.encodeToJsonElement(
                            CoreSnapshot(
                                epoch = "epoch-1",
                                sequence = 1L,
                                queue = CoreQueueReference(id = currentQueueId, revision = currentRev, total = 150)
                            )
                        )
                    )
                    "playback.getQueueWindow" -> {
                        val offset = envelope.payload["offset"]!!.jsonPrimitive.int
                        val limit = envelope.payload["limit"]!!.jsonPrimitive.int
                        windowQueries += offset to limit
                        val end = minOf(150, offset + limit)
                        val items = (offset until end).map { idx ->
                            CoreQueueEntryView(
                                occurrenceId = "occ-$idx",
                                index = idx,
                                track = CoreTrackView(id = "t-$idx", title = "Track $idx")
                            )
                        }
                        val view = CoreQueueWindowView(
                            queueId = currentQueueId,
                            revision = currentRev,
                            total = 150,
                            offset = offset,
                            limit = limit,
                            items = items
                        )
                        CoreResponseEnvelope(
                            requestId = envelope.requestId,
                            epoch = "epoch-1",
                            ok = true,
                            value = DefaultCoreClient.DefaultJson.encodeToJsonElement(view)
                        )
                    }
                    else -> CoreResponseEnvelope(requestId = envelope.requestId, epoch = "epoch-1", ok = true)
                }
            }
            override suspend fun cancelRequest(envelope: CoreCancelEnvelope) = Unit
        }

        val client = DefaultCoreClient(
            identity = CoreClientIdentity.androidPrimaryClient(),
            transport = fakeTransport,
            scope = scope,
            processingDispatcher = dispatcher
        )
        advanceUntilIdle()
        client.reconcileState()
        assertEquals(listOf(0 to 50), windowQueries)

        // Load second and third pages (span expands to 120)
        client.queryQueueWindow(offset = 50, limit = 50)
        client.queryQueueWindow(offset = 100, limit = 20)
        assertEquals(20, client.queueWindow.value.items.size)

        // Emit queue revision bump on same queueId -> client refreshes 0..120 instead of resetting to 50
        currentRev = 2L
        events.emit(
            CoreEventMessage(
                epoch = "epoch-1",
                sequence = 2L,
                snapshot = CoreSnapshot(
                    epoch = "epoch-1",
                    sequence = 2L,
                    queue = CoreQueueReference(id = "default", revision = 2L, total = 150)
                )
            )
        )
        advanceUntilIdle()
        assertEquals(0 to 120, windowQueries.last())
        assertEquals(120, client.queueWindow.value.items.size)

        // Switching to a new queueId resets span back to 50
        currentQueueId = "queue-2"
        currentRev = 1L
        events.emit(
            CoreEventMessage(
                epoch = "epoch-1",
                sequence = 3L,
                snapshot = CoreSnapshot(
                    epoch = "epoch-1",
                    sequence = 3L,
                    queue = CoreQueueReference(id = "queue-2", revision = 1L, total = 150)
                )
            )
        )
        advanceUntilIdle()
        assertEquals(0 to 50, windowQueries.last())
        assertEquals(50, client.queueWindow.value.items.size)
    }

    @Test
    fun `DefaultCoreClient clamps loadedQueueSpanEnd when queue shrinks while keeping floor 50`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val events = MutableSharedFlow<CoreEventMessage>(extraBufferCapacity = 16)
        val windowQueries = mutableListOf<Pair<Int, Int>>()
        var total = 150
        var rev = 1L

        val fakeTransport = object : CoreTransport {
            override val stateEvents = events
            override suspend fun sendRequest(envelope: CoreRequestEnvelope): CoreResponseEnvelope {
                return when (envelope.name) {
                    "core.getSnapshot" -> CoreResponseEnvelope(
                        requestId = envelope.requestId,
                        epoch = "epoch-1",
                        ok = true,
                        value = DefaultCoreClient.DefaultJson.encodeToJsonElement(
                            CoreSnapshot(
                                epoch = "epoch-1",
                                sequence = 1L,
                                queue = CoreQueueReference(id = "default", revision = rev, total = total)
                            )
                        )
                    )
                    "playback.getQueueWindow" -> {
                        val offset = envelope.payload["offset"]!!.jsonPrimitive.int
                        val limit = envelope.payload["limit"]!!.jsonPrimitive.int
                        windowQueries += offset to limit
                        val end = minOf(total, offset + limit)
                        val items = if (offset >= end) emptyList() else (offset until end).map { idx ->
                            CoreQueueEntryView(
                                occurrenceId = "occ-$idx",
                                index = idx,
                                track = CoreTrackView(id = "t-$idx", title = "Track $idx")
                            )
                        }
                        CoreResponseEnvelope(
                            requestId = envelope.requestId,
                            epoch = "epoch-1",
                            ok = true,
                            value = DefaultCoreClient.DefaultJson.encodeToJsonElement(
                                CoreQueueWindowView(
                                    queueId = "default",
                                    revision = rev,
                                    total = total,
                                    offset = offset,
                                    limit = limit,
                                    items = items
                                )
                            )
                        )
                    }
                    else -> CoreResponseEnvelope(requestId = envelope.requestId, epoch = "epoch-1", ok = true)
                }
            }
            override suspend fun cancelRequest(envelope: CoreCancelEnvelope) = Unit
        }

        val client = DefaultCoreClient(
            identity = CoreClientIdentity.androidPrimaryClient(),
            transport = fakeTransport,
            scope = scope,
            processingDispatcher = dispatcher
        )
        advanceUntilIdle()
        client.reconcileState()

        // Expand span to 120
        client.queryQueueWindow(offset = 100, limit = 20)
        assertEquals(0 to 50, windowQueries.first())

        // Queue shrinks to 70 -> span clamps to 70
        total = 70
        rev = 2L
        events.emit(
            CoreEventMessage(
                epoch = "epoch-1",
                sequence = 2L,
                snapshot = CoreSnapshot(
                    epoch = "epoch-1",
                    sequence = 2L,
                    queue = CoreQueueReference(id = "default", revision = rev, total = total)
                )
            )
        )
        advanceUntilIdle()
        assertEquals(0 to 70, windowQueries.last())

        // Queue grows back to 150 -> clamped span 70 does not snap back to stale 120
        total = 150
        rev = 3L
        events.emit(
            CoreEventMessage(
                epoch = "epoch-1",
                sequence = 3L,
                snapshot = CoreSnapshot(
                    epoch = "epoch-1",
                    sequence = 3L,
                    queue = CoreQueueReference(id = "default", revision = rev, total = total)
                )
            )
        )
        advanceUntilIdle()
        assertEquals(0 to 70, windowQueries.last())

        // Queue shrinks below 50 (e.g., 12) -> span keeps minimum floor 50
        total = 12
        rev = 4L
        events.emit(
            CoreEventMessage(
                epoch = "epoch-1",
                sequence = 4L,
                snapshot = CoreSnapshot(
                    epoch = "epoch-1",
                    sequence = 4L,
                    queue = CoreQueueReference(id = "default", revision = rev, total = total)
                )
            )
        )
        advanceUntilIdle()
        assertEquals(0 to 50, windowQueries.last())
        assertEquals(12, client.queueWindow.value.items.size)
    }

    @Test
    fun `exportPlaylist, importPlaylistDocument, syncLocalTracks persist flag, and inline snapshots dispatch cleanly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val sent = mutableListOf<CoreRequestEnvelope>()

        val fakeTransport = object : CoreTransport {
            override val stateEvents = MutableSharedFlow<CoreEventMessage>()
            override suspend fun sendRequest(envelope: CoreRequestEnvelope): CoreResponseEnvelope {
                sent += envelope
                return when (envelope.name) {
                    "playlists.export" -> CoreResponseEnvelope(
                        requestId = envelope.requestId,
                        epoch = "epoch-1",
                        ok = true,
                        value = buildJsonObject {
                            put("revision", JsonPrimitive(4L))
                            put("contents", JsonPrimitive("#EXTM3U\r\nMusic/a.flac\r\n"))
                        }
                    )
                    "playlists.importDocument" -> CoreResponseEnvelope(
                        requestId = envelope.requestId,
                        epoch = "epoch-1",
                        ok = true,
                        value = buildJsonObject {
                            put("playlistId", JsonPrimitive("pl-9"))
                            put("importedCount", JsonPrimitive(1))
                            put("unresolvedEntries", JsonPrimitive(0))
                            put("warnings", JsonArray(emptyList()))
                            put(
                                "snapshot",
                                DefaultCoreClient.DefaultJson.encodeToJsonElement(
                                    CoreSnapshot(
                                        epoch = "epoch-1",
                                        sequence = 5L,
                                        playlists = listOf(CorePlaylistView("pl-9", "Imported", listOf("t-1"), 1))
                                    )
                                )
                            )
                        }
                    )
                    else -> CoreResponseEnvelope(
                        requestId = envelope.requestId,
                        epoch = "epoch-1",
                        ok = true,
                        value = buildJsonObject { put("ok", JsonPrimitive(true)) }
                    )
                }
            }
            override suspend fun cancelRequest(envelope: CoreCancelEnvelope) = Unit
        }

        val client = DefaultCoreClient(
            identity = CoreClientIdentity.androidPrimaryClient(),
            transport = fakeTransport,
            scope = scope,
            processingDispatcher = dispatcher
        )
        advanceUntilIdle()
        val sampleTrack = CoreTrackView(id = "t-1", title = "Song A", relativePath = "Music/a.flac")

        val exported = client.exportPlaylist("pl-1", "m3u8")
        assertTrue(exported.isSuccess)
        assertTrue(exported.getOrThrow().contains("#EXTM3U"))
        assertEquals("query", sent.last().kind)
        assertEquals("playlists.export", sent.last().name)

        val imported = client.importPlaylistDocument(
            playlistId = null,
            fileName = "favorites.m3u8",
            contents = "#EXTM3U\nMusic/a.flac",
            resolvedTracks = listOf(sampleTrack)
        )
        assertTrue(imported.isSuccess)
        assertEquals("pl-9", imported.getOrThrow().playlistId)
        assertEquals(1, imported.getOrThrow().importedCount)
        assertEquals(1, client.snapshot.value?.playlists?.size)
        assertEquals(1, sent.last().payload["resolvedTracks"]?.jsonArray?.size)

        assertTrue(client.syncLocalTracks(listOf(sampleTrack), merge = false, persist = false).isSuccess)
        assertFalse(sent.last().payload["persist"]!!.jsonPrimitive.boolean)

        assertTrue(client.toggleFavorite(sampleTrack).isSuccess)
        assertEquals("t-1", sent.last().payload["track"]!!.jsonObject["id"]!!.jsonPrimitive.content)

        assertTrue(client.createPlaylistWithTracks("Mix", listOf(sampleTrack)).isSuccess)
        assertEquals(1, sent.last().payload["tracks"]!!.jsonArray.size)

        assertTrue(client.addTracksToPlaylistWithSnapshots("pl-9", listOf(sampleTrack)).isSuccess)
        assertEquals(1, sent.last().payload["tracks"]!!.jsonArray.size)
    }
}
