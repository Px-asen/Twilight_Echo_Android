package com.twilightecho.android.nativeintegration

import com.twilightecho.android.coreclient.CoreDspConfig
import com.twilightecho.android.coreclient.CoreDspOutputStage
import com.twilightecho.android.coreclient.CoreEqConfigView
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.coreclient.CueRange
import com.twilightecho.android.coreclient.DefaultCoreClient
import com.twilightecho.android.nativeintegration.usb.AndroidUsbDirectHost
import com.twilightecho.android.runtimehost.AudioEvent
import com.twilightecho.android.runtimehost.AudioSnapshot
import com.twilightecho.android.runtimehost.AudioSourceDescriptor
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeM1ExtensionsTest {

    @Test
    fun `nativeQueueJson forwards ReplayGain R128 and measured LUFS fields when finite`() {
        val track = CoreTrackView(
            id = "track-rg",
            title = "Loudness Track",
            source = "/music/rg.flac",
            replayGainTrackGainDb = -4.5,
            replayGainAlbumGainDb = -5.2,
            r128TrackGainDb = -1.25,
            r128AlbumGainDb = -2.0,
            measuredIntegratedLufs = -13.6,
            measuredTruePeakDb = -0.8
        )
        val plain = CoreTrackView(id = "track-plain", title = "Plain", source = "/music/plain.flac")
        val queue = Json.parseToJsonElement(nativeQueueJson(listOf(track, plain)) { src, _ -> src }).jsonArray

        val first = queue[0].jsonObject
        assertEquals(-13.6, first["measuredIntegratedLufs"]!!.jsonPrimitive.double, 0.0001)
        assertEquals(-0.8, first["measuredTruePeakDb"]!!.jsonPrimitive.double, 0.0001)
        assertEquals(-4.5, first["replayGainTrackGainDb"]!!.jsonPrimitive.double, 0.0001)
        assertEquals(-5.2, first["replayGainAlbumGainDb"]!!.jsonPrimitive.double, 0.0001)
        assertEquals(-1.25, first["r128TrackGainDb"]!!.jsonPrimitive.double, 0.0001)
        assertEquals(-2.0, first["r128AlbumGainDb"]!!.jsonPrimitive.double, 0.0001)

        val second = queue[1].jsonObject
        assertFalse("measuredIntegratedLufs" in second)
        assertFalse("replayGainTrackGainDb" in second)
    }

    @Test
    fun `parseNativePlaybackSnapshot extracts diagnostic counters and maps bridge-pcm to opensles when active`() {
        val jsonPayload = """{
            "state":"playing",
            "outputBackend":"bridge-pcm",
            "actualSampleRate":48000,
            "actualBitDepth":32,
            "actualChannels":2,
            "outputPerfect":false,
            "outputInfo":{
                "exclusive":false,
                "actualDeviceId":"bridge",
                "actualDeviceName":"Twilight Bridge · network audio",
                "diagnostics":{
                    "lastError":"AAUDIO_ERROR_TIMEOUT",
                    "deviceLostCount":2,
                    "sessionUnderrunCount":3,
                    "lifetimeUnderrunCount":11
                }
            }
        }"""

        val opensl = parseNativePlaybackSnapshot(
            payloadJson = jsonPayload,
            current = AudioSnapshot(),
            userVolume = 0.8,
            json = DefaultCoreClient.DefaultJson,
            openSlEsActive = true
        )!!
        assertEquals("opensles", opensl.outputBackend)
        assertEquals("Android OpenSL ES", opensl.actualDeviceName)
        assertNull(opensl.actualDeviceId)
        assertFalse(opensl.exclusive)
        assertFalse(opensl.outputPerfect)
        assertEquals("AAUDIO_ERROR_TIMEOUT", opensl.diagnosticLastError)
        assertEquals(2L, opensl.deviceLostCount)
        assertEquals(3L, opensl.sessionUnderrunCount)
        assertEquals(11L, opensl.lifetimeUnderrunCount)

        val cleared = opensl.withoutOutputFacts()
        assertNull(cleared.diagnosticLastError)
        assertEquals(0L, cleared.sessionUnderrunCount)
        assertEquals(2L, cleared.deviceLostCount)
        assertEquals(11L, cleared.lifetimeUnderrunCount)
    }

    @Test
    fun `nativeOutputRoute switches to bridge-pcm for OpenSL ES fallback while preserving usb-direct and rejecting usbPcmPassthrough`() {
        val base = CoreEqConfigView()
        assertEquals(NativeOutputRoute("bridge-pcm", "48000/2"), nativeOutputRoute(base, useOpenSlEsFallback = true))

        val fixed96 = base.copy(dsp = base.dsp.copy(outputStage = CoreDspOutputStage(targetSampleRate = 96000)))
        assertEquals(NativeOutputRoute("bridge-pcm", "96000/2"), nativeOutputRoute(fixed96, useOpenSlEsFallback = true))

        val constrained = base.copy(dsp = base.dsp.copy(allowedSampleRates = listOf(44100, 88200)))
        assertEquals(NativeOutputRoute("bridge-pcm", "44100/2"), nativeOutputRoute(constrained, useOpenSlEsFallback = true))

        val usbDirect = base.copy(dsp = base.dsp.copy(outputDeviceId = "usb-direct:/dev/bus/usb/001/002"))
        assertEquals(NativeOutputRoute("usb-direct", "usb-direct:/dev/bus/usb/001/002"), nativeOutputRoute(usbDirect, useOpenSlEsFallback = true))

        val passthrough = base.copy(dsp = base.dsp.copy(usbPcmPassthrough = true))
        assertThrows(IllegalArgumentException::class.java) {
            nativeOutputRoute(passthrough, useOpenSlEsFallback = true)
        }
    }

    @Test
    fun `rewriteLoudnessContentUris maps source and album segments content URIs with deduplication`() {
        val opened = mutableListOf<String>()
        var nextFd = 40
        val opts = """{"album":true,"segments":[
            {"source":"content://media/external/audio/media/10","startSeconds":0.0,"endSeconds":120.0},
            {"source":"/storage/emulated/0/Music/track2.flac"},
            {"source":"content://media/external/audio/media/10","startSeconds":120.0,"endSeconds":240.0}
        ]}"""

        val (mappedSource, mappedOptions) = rewriteLoudnessContentUris(
            source = "content://media/external/audio/media/10",
            optionsJson = opts,
            json = DefaultCoreClient.DefaultJson
        ) { uri ->
            opened += uri
            "/proc/self/fd/${nextFd++}"
        }

        assertEquals("/proc/self/fd/40", mappedSource)
        assertEquals(listOf("content://media/external/audio/media/10"), opened)
        val segs = Json.parseToJsonElement(mappedOptions).jsonObject["segments"]!!.jsonArray
        assertEquals("/proc/self/fd/40", segs[0].jsonObject["source"]!!.jsonPrimitive.content)
        assertEquals("/storage/emulated/0/Music/track2.flac", segs[1].jsonObject["source"]!!.jsonPrimitive.content)
        assertEquals("/proc/self/fd/40", segs[2].jsonObject["source"]!!.jsonPrimitive.content)
    }

    @Test
    fun `adapter diagnosticLog and analyzeLoudness degrade cleanly when native library is absent`() = runBlocking {
        val adapter = NativeAudioEngineAdapter()
        try {
            val diag = Json.parseToJsonElement(adapter.getDiagnosticLogJson()).jsonObject
            assertEquals(0, diag["entries"]!!.jsonArray.size)

            val loud = Json.parseToJsonElement(adapter.analyzeLoudness("/tmp/a.flac")).jsonObject
            assertFalse(loud["available"]!!.jsonPrimitive.content.toBooleanStrict())
            assertTrue(loud["error"]!!.jsonPrimitive.content.isNotBlank())

            adapter.setOpenSlEsFallback(true)
            adapter.setOpenSlEsFallback(false)
        } finally {
            adapter.close()
        }
    }

    @Test
    fun `OpenSL ES bridge lifecycle handles live fallback toggle, sample-rate change, seek, and loadQueue`() = runBlocking {
        val fake = FakeNativeEngineGateway()
        val adapter = NativeAudioEngineAdapter(jni = fake)
        try {
            adapter.loadQueue(listOf(CoreTrackView(id = "t1", title = "T1", source = "/music/t1.flac", duration = 120.0)), 0)
            adapter.play(0.0)
            assertEquals("playing", adapter.getSnapshot().state)
            assertTrue(fake.bridgeStarts.isEmpty())

            // 1. Live setOpenSlEsFallback(true) before any setDspConfig (lastOutputConfigJson == null)
            fake.events.clear()
            adapter.setOpenSlEsFallback(true)
            assertEquals(listOf("bridge-pcm"), fake.selectedBackends)
            assertEquals(listOf("48000/2"), fake.selectedDevices)
            assertTrue("nativeSetOutputConfig must be committed even when lastOutputConfigJson was null", fake.outputConfigs.isNotEmpty())
            assertEquals(listOf(48000), fake.bridgeStarts)
            assertEquals("opensles", adapter.getSnapshot().outputBackend)

            // 2. Live bridge-pcm sample-rate change (48000 -> 96000) stops old bridge and restarts at 96000
            fake.events.clear()
            val config96 = CoreEqConfigView(
                dsp = CoreDspConfig(outputStage = CoreDspOutputStage(targetSampleRate = 96000))
            )
            adapter.setDspConfig(DefaultCoreClient.DefaultJson.encodeToString(config96))
            assertEquals(listOf("stopBridge", "backend:bridge-pcm", "device:96000/2", "outputConfig", "startBridge:96000"),
                fake.events.filter { it == "stopBridge" || it.startsWith("backend:") || it.startsWith("device:") || it == "outputConfig" || it.startsWith("startBridge:") })

            // 3. Seek while playing flushes/restarts bridge at 96000
            fake.events.clear()
            adapter.seek(15_000L)
            assertEquals(listOf("stopBridge", "seek:15.0", "startBridge:96000"),
                fake.events.filter { it == "stopBridge" || it.startsWith("seek:") || it.startsWith("startBridge:") })

            // 4. Seek while paused stops bridge without restarting
            adapter.pause()
            fake.events.clear()
            adapter.seek(30_000L)
            assertEquals(listOf("seek:30.0"),
                fake.events.filter { it == "stopBridge" || it.startsWith("seek:") || it.startsWith("startBridge:") })

            // Resume on OpenSL ES, then verify loadQueue(changedSource) stops bridge
            adapter.play(null)
            fake.events.clear()
            adapter.loadQueue(listOf(CoreTrackView(id = "t2", title = "T2", source = "/music/t2.flac", duration = 90.0)), 0)
            assertTrue(fake.events.contains("stop"))
            assertTrue(fake.events.contains("stopBridge"))

            // 5. Play new track on bridge-pcm, then live switch back to oboe stops bridge cleanly
            adapter.play(0.0)
            fake.events.clear()
            adapter.setOpenSlEsFallback(false)
            assertEquals(listOf("stopBridge", "backend:oboe", "device:auto", "outputConfig"),
                fake.events.filter { it == "stopBridge" || it.startsWith("backend:") || it.startsWith("device:") || it == "outputConfig" || it.startsWith("startBridge:") })
        } finally {
            adapter.close()
        }
    }

    @Test
    fun `a rejected queue never publishes its generation with the old cursor`() = runBlocking {
        val fake = FakeNativeEngineGateway()
        val adapter = NativeAudioEngineAdapter(jni = fake)
        val snapshots = mutableListOf<AudioSnapshot>()
        adapter.subscribe { if (it is AudioEvent.SnapshotUpdated) snapshots.add(it.snapshot) }
        val a = CoreTrackView("a", title = "A", source = "/a.flac")
        val b = CoreTrackView("b", title = "B", source = "/b.flac")
        try {
            adapter.loadQueue(listOf(a, b), 1, 7L)
            val invalid = a.copy(cueRange = CueRange(20.0, 10.0))
            assertTrue(runCatching { adapter.loadQueue(listOf(invalid), 0, 8L) }.exceptionOrNull() is IllegalArgumentException)
            assertEquals(7L, adapter.getSnapshot().queueGeneration)
            fake.loadResult = -1
            assertTrue(runCatching { adapter.loadQueue(listOf(a), 0, 9L) }.exceptionOrNull() is java.io.IOException)
            assertEquals(7L, adapter.getSnapshot().queueGeneration)
            assertTrue(snapshots.all { it.queueGeneration == 7L && it.queueIndex == 1 })
            fake.loadResult = 0
            adapter.loadQueue(listOf(a), 0, 10L)
            assertEquals(10L, snapshots.last().queueGeneration)
            assertEquals(0, snapshots.last().queueIndex)
        } finally {
            adapter.close()
        }
    }

    private class FakeNativeEngineGateway : NativeEngineGateway {
        override val isNativeLibraryLoaded: Boolean = true
        override val isExtNativeLibraryLoaded: Boolean = true

        val events = mutableListOf<String>()
        val selectedBackends = mutableListOf<String>()
        val selectedDevices = mutableListOf<String>()
        val outputConfigs = mutableListOf<String>()
        val bridgeStarts = mutableListOf<Int>()
        var loadResult = 0

        private var state = "idle"
        private var backend = "oboe"
        private var positionSec = 0.0
        private var sampleRate = 48000

        override fun nativeCreateEngine(): Long = 100L
        override fun nativeDestroyEngine(handle: Long) { events += "destroyEngine" }
        override fun nativeSetEventListener(handle: Long, listener: TwilightAudioEventListener?) = Unit
        override fun nativeSetStateEventsEnabled(handle: Long, enabled: Boolean): Int = 0
        override fun nativeSetUsbPcmPolicy(handle: Long, policy: AndroidUsbPcmPolicy): Int = 0
        override fun nativeSetUsbDirectHost(handle: Long, host: AndroidUsbDirectHost): Int = 0
        override fun nativeSetInputProvider(handle: Long, provider: NativeAudioInputProvider): Int = 0

        override fun nativePlay(handle: Long, source: String, startTimeSeconds: Double): Int {
            state = "playing"
            positionSec = startTimeSeconds
            events += "play"
            return 0
        }

        override fun nativeLoad(handle: Long, source: String, startTimeSeconds: Double): Int {
            state = "paused"
            positionSec = startTimeSeconds
            events += "load"
            return 0
        }

        override fun nativeSetPaused(handle: Long, paused: Boolean): Int {
            state = if (paused) "paused" else "playing"
            events += "paused:$paused"
            return 0
        }

        override fun nativeSetPauseAtTrackEnd(handle: Long, enabled: Boolean): Int = 0

        override fun nativeStop(handle: Long): Int {
            state = "idle"
            events += "stop"
            return 0
        }

        override fun nativeSeek(handle: Long, positionSeconds: Double): Int {
            positionSec = positionSeconds
            events += "seek:$positionSeconds"
            return 0
        }

        override fun nativeSetVolume(handle: Long, volume: Double): Int = 0
        override fun nativeSetPlaybackRate(handle: Long, rate: Double): Int = 0
        override fun nativeSetPlayMode(handle: Long, mode: String): Int = 0
        override fun nativeLoadQueue(handle: Long, queueJson: String, startIndex: Int): Int {
            events += "loadQueue"
            return loadResult
        }
        override fun nativeSelectQueueIndex(handle: Long, index: Int): Int = 0

        override fun nativeSetOutputConfig(handle: Long, outputConfigJson: String): Int {
            outputConfigs += outputConfigJson
            events += "outputConfig"
            return 0
        }

        override fun nativeSetDspConfig(handle: Long, dspConfigJson: String): Int = 0
        override fun nativeApplyDspState(handle: Long, revision: Long, stateJson: String): Int = 0
        override fun nativeGetDspGraphStatusJson(handle: Long): String = "{}"
        override fun nativeSetVisualizationDemand(handle: Long, enabled: Boolean): Int = 0
        override fun nativeGetVisualizationDataJson(handle: Long, optionsJson: String): String = "{}"

        override fun nativeSetOutputDevice(handle: Long, deviceId: String): Int {
            selectedDevices += deviceId
            deviceId.substringBefore('/').toIntOrNull()?.let { sampleRate = it }
            events += "device:$deviceId"
            return 0
        }

        override fun nativeSetOutputBackend(handle: Long, backendId: String): Int {
            backend = backendId
            selectedBackends += backendId
            events += "backend:$backendId"
            return 0
        }

        override fun nativeGetPlaybackInfoJson(handle: Long): String = """{
            "state":"$state",
            "position":$positionSec,
            "duration":120.0,
            "volume":1.0,
            "playbackRate":1.0,
            "playMode":"sequential",
            "queueIndex":0,
            "outputBackend":"$backend",
            "actualSampleRate":$sampleRate,
            "actualBitDepth":32,
            "actualChannels":2,
            "outputPerfect":false
        }"""

        override fun nativeGetLastErrorJson(handle: Long): String = """{"message":"ok"}"""
        override fun nativeSetAutoMixMode(handle: Long, mode: String): Int = 0
        override fun nativeSelectAutoMix(handle: Long, requestJson: String): String = "{}"
        override fun nativePrepareAutoMix(handle: Long, requestJson: String): Int = 0
        override fun nativeSubmitAutoMix(handle: Long, planId: Long): Int = 0
        override fun nativeCancelAutoMix(handle: Long): Int = 0
        override fun nativeCreateAutoMixCancel(timeoutMs: Int): Long = 1L
        override fun nativeCancelAutoMixAnalysis(token: Long) = Unit
        override fun nativeDestroyAutoMixCancel(token: Long) = Unit
        override fun nativeAnalyzeAutoMix(handle: Long, source: String, optionsJson: String, token: Long): String = "{}"
        override fun nativeIdentifyAutoMixSource(handle: Long, source: String, token: Long): String = "{}"
        override fun nativeGetDiagnosticLogJson(handle: Long, sinceSequence: Long, maxEntries: Int): String =
            """{"nextSequence":0,"entries":[]}"""
        override fun nativeAnalyzeLoudnessJson(handle: Long, source: String, optionsJson: String): String =
            """{"available":false}"""

        override fun nativeCreateOpenSlBridge(engineHandle: Long): Long {
            events += "createBridge"
            return 200L
        }

        override fun nativeStartOpenSlBridge(bridgeHandle: Long, sampleRate: Int): Int {
            bridgeStarts += sampleRate
            events += "startBridge:$sampleRate"
            return 0
        }

        override fun nativeStopOpenSlBridge(bridgeHandle: Long) {
            events += "stopBridge"
        }

        override fun nativeDestroyOpenSlBridge(bridgeHandle: Long) {
            events += "destroyBridge"
        }
    }
}
