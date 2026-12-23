package com.twilightecho.android.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.twilightecho.android.adapters.AndroidAudioDeviceAdapter
import com.twilightecho.android.adapters.AndroidResourceAccessAdapter
import com.twilightecho.android.adapters.AndroidSessionStoreAdapter
import com.twilightecho.android.coreclient.*
import com.twilightecho.android.nativeintegration.NativeAudioEngineAdapter
import com.twilightecho.android.plugins.providerLyricsResult
import com.twilightecho.android.plugins.providerTrackView
import com.twilightecho.android.runtimehost.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Real QuickJS -> session store -> JNI reconstruction, isolated from the user's saved session. */
@RunWith(AndroidJUnit4::class)
class P0SessionRecoveryTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext

    private inner class Session(directory: File) : AutoCloseable {
        val audio = NativeAudioEngineAdapter(appContext = context)
        val devices = AndroidAudioDeviceAdapter(context)
        val resources = AndroidResourceAccessAdapter(context)
        private val output = audio.subscribe { if (it is AudioEvent.SnapshotUpdated) devices.reportPlaybackOutput(it.snapshot) }
        private val clock = object : ClockPort {
            override fun nowUnixMs() = System.currentTimeMillis()
            override fun nowMonotonicMs() = android.os.SystemClock.elapsedRealtime()
        }
        val host = QuickJsRuntimeHost(context, CoreHostPorts(clock, object : SchedulerPort {
            override fun schedule(delayMs: Long, task: () -> Unit) = CancelHandle {}
        }, AndroidSessionStoreAdapter(directory), resources, audio, audioDevice = devices))
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val client = DefaultCoreClient(CoreClientIdentity.androidPrimaryClient("p0-recovery"), host, scope)
        suspend fun start() { host.start(); check(client.reconcileState().isSuccess) }
        suspend fun command(command: CoreTypedCommand) { check(client.executeCommand(command).isSuccess) }
        override fun close() {
            // A restart stops the Core cleanly so its last session save lands first.
            runBlocking { host.shutdown() }; scope.cancel(); output.cancel(); devices.close(); audio.close(); resources.close()
        }
    }

    @Test fun repeatedPlaylistSelectionsAndOversizedLegacySessionRestoreOnlyTheActivePage() = runBlocking {
        val directory = File(context.cacheDir, "playlist-restart-${System.nanoTime()}").apply { mkdirs() }
        try {
            val source = File(directory, "source.flac")
            instrumentation.context.assets.open("music/01-Golden-Hour.flac").use { input ->
                source.outputStream().use { input.copyTo(it) }
            }
            val tracks = List(100) { i ->
                val id = if (i == 7) 1 else i
                CoreTrackView("song-$id", title = "歌曲 $id · 春が灯り", artist = "歌手", album = "夜航",
                    source = source.absolutePath, duration = 42.0)
            }
            val store = AndroidSessionStoreAdapter(directory)
            Session(directory).use { first ->
                first.start()
                for (index in listOf(1, 85, 0, 7)) {
                    first.command(CoreTypedCommand.ReplaceQueue(tracks = tracks, startIndex = index, play = false))
                }
                first.command(CoreTypedCommand.Play(3.0))
                await { first.audio.getSnapshot().positionMs > 3100 }
                first.command(CoreTypedCommand.Pause)
                first.command(CoreTypedCommand.Seek(12.75))
            }
            val stored = requireNotNull(store.load())
            val payload = Json.parseToJsonElement(stored.payloadJson).jsonObject
            val active = payload.getValue("queues").jsonArray.single().jsonObject
            val occurrence = active.getValue("selectedEntryId").jsonPrimitive.content
            val file = File(directory, "twilight_core_session.json")
            // Stream the old double-encoded format; the fixture must not itself need a large heap.
            fun escaped(value: String) = JsonPrimitive(value).toString().drop(1).dropLast(1)
            val obsolete = JsonObject(active + ("id" to JsonPrimitive("retired")))
            val oldPage = escaped("$obsolete,")
            val suffix = JsonObject(payload - "queues").toString().drop(1)
            file.bufferedWriter().use { writer ->
                writer.write("{\"revision\":\"${stored.revision}\",\"payloadJson\":\"")
                writer.write(escaped("{\"queues\":["))
                repeat(32 * 1024 * 1024 / oldPage.length + 1) { writer.write(oldPage) }
                writer.write(escaped("$active],$suffix"))
                writer.write("\"}")
            }
            assertTrue(file.length() > 32L * 1024 * 1024)
            Session(directory).use { restored ->
                restored.start()
                val snapshot = requireNotNull(restored.client.snapshot.value)
                assertEquals(100, snapshot.queue?.total)
                assertEquals(7, snapshot.queue?.index)
                assertEquals(occurrence, snapshot.queue?.occurrenceId)
                assertEquals("song-1", snapshot.track?.id)
                assertEquals("paused", snapshot.playback?.state)
                assertEquals(12.75, snapshot.playback!!.position, 0.025)
            }
            assertTrue(file.length() < 1024 * 1024)
        } finally { directory.deleteRecursively() }
    }

    @Test fun oversizedSessionKeepsHeartBaseAndUserDataUntilAValidSave() = runBlocking {
        val directory = File(context.cacheDir, "heart-restart-${System.nanoTime()}").apply { mkdirs() }
        try {
            val store = AndroidSessionStoreAdapter(directory)
            val file = File(directory, "twilight_core_session.json")
            val base = Json.parseToJsonElement("""{"id":"base","rows":[{"trackId":"1"}]}""")
            val active = Json.parseToJsonElement("""{"id":"live","rows":[{"trackId":"2"}]}""")
            val row = Json.parseToJsonElement("""{"trackId":"3","snapshot":{"title":"退役曲目","filePath":"/music/3.flac"}}""")
            val obsolete = buildJsonObject {
                put("id", "old")
                put("rows", JsonArray(List(16000) { row }))
            }
            val input = buildJsonObject {
                put("queues", JsonArray(listOf(base, obsolete, active)))
                put("schema", "portable-core/1")
                putJsonObject("session") {
                    putJsonObject("libraryQueue") { put("id", "live") }
                    putJsonObject("heart") { putJsonObject("baseQueue") { put("id", "base") } }
                }
                putJsonArray("playlists") { addJsonObject { put("name", "雷霆"); put("cover", JsonNull) } }
                putJsonObject("settings") { put("playbackResumeMode", "trackAndPosition") }
                putJsonObject("bookmarks") { put("positionMs", 12750) }
                putJsonObject("lyricsManagement") { put("lrc", "[00:01]春が灯り\n[00:02]\"第二行\"".repeat(500)) }
                putJsonObject("eqConfig") { put("enabled", true); put("preampDb", -2.5) }
            }
            assertEquals(SaveSessionResult.Ok("rev-1"), store.save(input.toString(), null))
            assertTrue(file.length() > 1024 * 1024)
            val original = file.readBytes()
            val loaded = requireNotNull(store.load())
            assertEquals("rev-1", loaded.revision)
            val expected = JsonObject(input + ("queues" to JsonArray(listOf(base, active))))
            assertEquals(expected, Json.parseToJsonElement(loaded.payloadJson))
            assertEquals(SaveSessionResult.Conflict("rev-1"), store.save("{}", "rev-0"))
            assertArrayEquals(original, file.readBytes())
            assertEquals(SaveSessionResult.Ok("rev-2"), store.save(loaded.payloadJson, loaded.revision))
            assertEquals(loaded.copy(revision = "rev-2"), store.load())
            assertEquals(listOf(file), directory.listFiles()!!.toList())
        } finally { directory.deleteRecursively() }
    }

    @Test fun realQuickJsPublishesSparseTranslatedLyricsAlongsideOriginalLines() = runBlocking {
        val directory = File(context.cacheDir, "lyric-translation-${System.nanoTime()}").apply { mkdirs() }
        try {
            Session(directory).use { session ->
                session.start()
                val track = providerTrackView("qq", buildJsonObject {
                    put("id", "qq:lyrics-fixture"); put("title", "Lyrics fixture"); put("duration", 42)
                })
                session.command(CoreTypedCommand.ReplaceQueue(tracks = listOf(track), play = false))
                val providerLyrics = requireNotNull(providerLyricsResult(buildJsonObject {
                    put("lyrics", "[00:01.250]First line\n[00:05.000]Second line\n[00:09.000]Third line")
                    put("translatedLyrics", "[00:09.10]第三句\n[00:01.25]第一句")
                }))
                session.client.importLrcLyrics(
                    track.id,
                    providerLyrics.original,
                    providerLyrics.translation
                ).getOrThrow()
                assertTrue(session.client.reconcileState().isSuccess)

                val lyrics = requireNotNull(session.client.snapshot.value?.currentLyrics)
                assertEquals(track.id, lyrics.trackId)
                assertTrue(lyrics.synced)
                assertEquals(listOf(
                    CoreLyricLine(1250L, "First line", "第一句"),
                    CoreLyricLine(5000L, "Second line"),
                    CoreLyricLine(9000L, "Third line", "第三句")
                ), lyrics.lines)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun realQuickJsRestoresPositionVolumeAndAudioSettingsPaused() = runBlocking {
        val directory = File(context.cacheDir, "p0-session-${System.nanoTime()}").apply { mkdirs() }
        val file = File(directory, "source.flac")
        instrumentation.context.assets.open("music/01-Golden-Hour.flac").use { input -> file.outputStream().use { input.copyTo(it) } }
        try {
            Session(directory).use { first ->
                first.start()
                first.command(CoreTypedCommand.ReplaceQueue(tracks = listOf(
                    CoreTrackView("p0-source", title = "P0 test", source = file.absolutePath, duration = 42.0)), play = false))
                first.command(CoreTypedCommand.SetVolume(0.42))
                first.command(CoreTypedCommand.SetPlayMode(PlayMode.LOOP))
                check(first.client.setEqConfig(CoreEqConfigView(enabled = true, preampDb = -2.0)).isSuccess)
                first.command(CoreTypedCommand.Play(12.75))
                await { first.audio.getSnapshot().positionMs > 13000 }
                first.command(CoreTypedCommand.Pause)
                first.command(CoreTypedCommand.Seek(12750.0 / 1000))
                first.client.reconcileState()
                val p = first.client.snapshot.value!!.playback!!
                assertEquals("float32", p.actualSampleFormat)
                assertEquals(44100, p.requestedSampleRate)
                assertFalse(p.outputPerfect)
                assertEquals(first.devices.getActiveRoute().deviceName, p.actualDeviceName)
                assertTrue(p.eqActive)
            }
            Session(directory).use { restored ->
                restored.start()
                val snapshot = restored.client.snapshot.value!!
                val p = snapshot.playback!!
                assertEquals("p0-source", snapshot.track!!.id)
                assertEquals("paused", p.state)
                assertEquals(12.75, p.position, 0.025)
                assertEquals(0.42, p.volume, 0.0)
                assertEquals("loop", p.playMode)
                assertTrue(snapshot.eqConfig!!.enabled)
                assertEquals(-2.0, snapshot.eqConfig!!.preampDb, 0.0)
                assertNull(p.actualSampleRate)
                assertNull(p.actualDeviceId)
                restored.command(CoreTypedCommand.Play(null))
                await { restored.audio.getSnapshot().positionMs > 13000 }
                restored.command(CoreTypedCommand.Stop)
                restored.client.reconcileState()
                assertNull(restored.client.snapshot.value!!.playback!!.actualSampleRate)
                assertNull(restored.client.snapshot.value!!.playback!!.hardwareSampleRate)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun realQuickJsRestoresCueRangeAndRelativeClockPaused() = runBlocking {
        val directory = File(context.cacheDir, "p1-cue-session-${System.nanoTime()}").apply { mkdirs() }
        val file = File(directory, "source.flac")
        val ranges = listOf(CueRange(0.0, 20.0), CueRange(20.0, 40.0, virtualPregapSeconds = 2.0))
        val tracks = ranges.mapIndexed { index, range -> CoreTrackView("cue-session-$index", title = "Part $index",
            source = file.absolutePath, duration = range.durationSeconds, cueRange = range) }
        instrumentation.context.assets.open("music/01-Golden-Hour.flac").use { input -> file.outputStream().use { input.copyTo(it) } }
        try {
            Session(directory).use { first ->
                first.start()
                first.command(CoreTypedCommand.ReplaceQueue(tracks = tracks, startIndex = 1, play = false))
                first.command(CoreTypedCommand.Play(12.75))
                await { first.audio.getSnapshot().positionMs > 13000 }
                assertEquals(22000L, first.audio.getSnapshot().durationMs)
                first.command(CoreTypedCommand.Pause)
                first.command(CoreTypedCommand.Seek(12.75))
                first.client.reconcileState()
                assertEquals(ranges[1], first.client.snapshot.value!!.track!!.cueRange)
            }
            Session(directory).use { restored ->
                restored.start()
                val snapshot = restored.client.snapshot.value!!
                assertEquals("cue-session-1", snapshot.track!!.id)
                assertEquals(file.absolutePath, snapshot.track!!.source)
                assertEquals(ranges[1], snapshot.track!!.cueRange)
                assertEquals("paused", snapshot.playback!!.state)
                assertEquals(12.75, snapshot.playback!!.position, 0.025)
                val window = restored.client.queryQueueWindow(0, 10)
                check(window is CoreResult.Success)
                assertEquals(ranges, window.value.items.map { it.track!!.cueRange })
                restored.command(CoreTypedCommand.Play(null))
                await { restored.audio.getSnapshot().positionMs > 13000 }
                assertEquals(22000L, restored.audio.getSnapshot().durationMs)
                restored.command(CoreTypedCommand.Pause)
                restored.command(CoreTypedCommand.Seek(21.875))
                assertEquals(21875.0, restored.audio.getSnapshot().positionMs.toDouble(), 2.0)
                restored.command(CoreTypedCommand.Seek(22.0))
                assertEquals("paused", restored.audio.getSnapshot().state)
                assertEquals(22000.0, restored.audio.getSnapshot().positionMs.toDouble(), 2.0)
                restored.command(CoreTypedCommand.Play(null))
                try { await { restored.audio.getSnapshot().state == "idle" } }
                catch (error: TimeoutCancellationException) {
                    throw AssertionError("CUE queue did not end: ${restored.audio.getSnapshot()}; core=${restored.client.snapshot.value}", error)
                }
                assertEquals(22000.0, restored.audio.getSnapshot().positionMs.toDouble(), 2.0)
            }
        } finally { directory.deleteRecursively() }
    }

    @Test fun queueClearRemovesTheNativeSelectionAndCannotRestoreItsDeletedFixture() = runBlocking {
        val directory = File(context.cacheDir, "p1-empty-session-${System.nanoTime()}").apply { mkdirs() }
        val file = File(directory, "source.flac")
        instrumentation.context.assets.open("music/01-Golden-Hour.flac").use { input -> file.outputStream().use { input.copyTo(it) } }
        try {
            Session(directory).use { first ->
                first.start()
                first.command(CoreTypedCommand.ReplaceQueue(tracks = listOf(
                    CoreTrackView("clear-session-source", title = "Queue cleanup", source = file.absolutePath, duration = 42.0)), play = false))
                first.command(CoreTypedCommand.Play(1.0))
                await { first.audio.getSnapshot().positionMs > 1100 }
                clearTestPlaybackQueue(first.client)
                assertEquals(-1, first.audio.getSnapshot().queueIndex)
                assertEquals(0L, first.audio.getSnapshot().durationMs ?: 0L)
            }
            assertTrue(file.delete())
            Session(directory).use { restored ->
                restored.start()
                val snapshot = restored.client.snapshot.value!!
                assertNull(snapshot.track)
                assertEquals(0, snapshot.queue?.total ?: 0)
                assertEquals(-1, restored.audio.getSnapshot().queueIndex)
                assertNull(snapshot.error)
            }
        } finally { directory.deleteRecursively() }
    }

    private suspend fun await(condition: suspend () -> Boolean) {
        withTimeout(15000) { while (!condition()) delay(50) }
    }
}
