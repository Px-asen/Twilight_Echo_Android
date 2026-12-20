package com.twilightecho.android.nativeintegration

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.MediaDataSource
import android.media.audiofx.Equalizer
import android.net.Uri
import android.content.res.AssetFileDescriptor
import com.twilightecho.android.coreclient.CoreErrorCode
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.coreclient.CueSource
import com.twilightecho.android.coreclient.SacdTrackSource
import com.twilightecho.android.coreclient.DefaultCoreClient
import com.twilightecho.android.coreclient.PlayMode
import com.twilightecho.android.coreclient.CoreEqConfigView
import com.twilightecho.android.coreclient.CoreDspStatus
import com.twilightecho.android.coreclient.DesktopMediaReference
import com.twilightecho.android.nativeintegration.usb.AndroidUsbDirectHost
import com.twilightecho.android.nativeintegration.usb.UsbDirectOutputDevice
import com.twilightecho.android.nativeintegration.usb.UsbAudioVolumeSnapshot
import com.twilightecho.android.nativeintegration.usb.UsbHardwareControlId
import com.twilightecho.android.nativeintegration.usb.UsbHardwareVolumeSnapshot
import com.twilightecho.android.runtimehost.AudioEnginePort
import com.twilightecho.android.runtimehost.AudioEvent
import com.twilightecho.android.runtimehost.AudioSnapshot
import com.twilightecho.android.runtimehost.AudioSourceDescriptor
import com.twilightecho.android.runtimehost.CancelHandle
import com.twilightecho.android.runtimehost.ResourceAccessPort
import com.twilightecho.android.runtimehost.ResourceAccessResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

internal interface NativeEngineGateway {
    val isNativeLibraryLoaded: Boolean
    val isExtNativeLibraryLoaded: Boolean

    fun nativeCreateEngine(): Long
    fun nativeDestroyEngine(handle: Long)
    fun nativeSetEventListener(handle: Long, listener: TwilightAudioEventListener?)
    fun nativeSetStateEventsEnabled(handle: Long, enabled: Boolean): Int
    fun nativeSetUsbPcmPolicy(handle: Long, policy: AndroidUsbPcmPolicy): Int
    fun nativeSetUsbDirectHost(handle: Long, host: AndroidUsbDirectHost): Int
    fun nativeSetInputProvider(handle: Long, provider: NativeAudioInputProvider): Int

    fun nativePlay(handle: Long, source: String, startTimeSeconds: Double): Int
    fun nativeLoad(handle: Long, source: String, startTimeSeconds: Double): Int
    fun nativeSetPaused(handle: Long, paused: Boolean): Int
    fun nativeSetPauseAtTrackEnd(handle: Long, enabled: Boolean): Int
    fun nativeStop(handle: Long): Int
    fun nativeSeek(handle: Long, positionSeconds: Double): Int
    fun nativeSetVolume(handle: Long, volume: Double): Int
    fun nativeSetPlaybackRate(handle: Long, rate: Double): Int
    fun nativeSetPlayMode(handle: Long, mode: String): Int

    fun nativeLoadQueue(handle: Long, queueJson: String, startIndex: Int): Int
    fun nativeSelectQueueIndex(handle: Long, index: Int): Int

    fun nativeSetOutputConfig(handle: Long, outputConfigJson: String): Int
    fun nativeSetDspConfig(handle: Long, dspConfigJson: String): Int
    fun nativeApplyDspState(handle: Long, revision: Long, stateJson: String): Int
    fun nativeGetDspGraphStatusJson(handle: Long): String
    fun nativeSetVisualizationDemand(handle: Long, enabled: Boolean): Int
    fun nativeGetVisualizationDataJson(handle: Long, optionsJson: String): String
    fun nativeSetOutputDevice(handle: Long, deviceId: String): Int
    fun nativeSetOutputBackend(handle: Long, backendId: String): Int

    fun nativeGetPlaybackInfoJson(handle: Long): String
    fun nativeGetLastErrorJson(handle: Long): String
    fun nativeSetAutoMixMode(handle: Long, mode: String): Int
    fun nativeSelectAutoMix(handle: Long, requestJson: String): String
    fun nativePrepareAutoMix(handle: Long, requestJson: String): Int
    fun nativeSubmitAutoMix(handle: Long, planId: Long): Int
    fun nativeCancelAutoMix(handle: Long): Int
    fun nativeCreateAutoMixCancel(timeoutMs: Int): Long
    fun nativeCancelAutoMixAnalysis(token: Long)
    fun nativeDestroyAutoMixCancel(token: Long)
    fun nativeAnalyzeAutoMix(handle: Long, source: String, optionsJson: String, token: Long): String
    fun nativeIdentifyAutoMixSource(handle: Long, source: String, token: Long): String

    fun nativeGetDiagnosticLogJson(handle: Long, sinceSequence: Long, maxEntries: Int): String
    fun nativeAnalyzeLoudnessJson(handle: Long, source: String, optionsJson: String): String
    fun nativeCreateOpenSlBridge(engineHandle: Long): Long
    fun nativeStartOpenSlBridge(bridgeHandle: Long, sampleRate: Int): Int
    fun nativeStopOpenSlBridge(bridgeHandle: Long)
    fun nativeDestroyOpenSlBridge(bridgeHandle: Long)
}

internal class JniNativeEngineGateway(
    private val delegate: TwilightAudioEngineJni = TwilightAudioEngineJni()
) : NativeEngineGateway {
    override val isNativeLibraryLoaded: Boolean get() = delegate.isNativeLibraryLoaded
    override val isExtNativeLibraryLoaded: Boolean get() = delegate.isExtNativeLibraryLoaded
    override fun nativeCreateEngine(): Long = delegate.nativeCreateEngine()
    override fun nativeDestroyEngine(handle: Long) = delegate.nativeDestroyEngine(handle)
    override fun nativeSetEventListener(handle: Long, listener: TwilightAudioEventListener?) =
        delegate.nativeSetEventListener(handle, listener)
    override fun nativeSetStateEventsEnabled(handle: Long, enabled: Boolean): Int =
        delegate.nativeSetStateEventsEnabled(handle, enabled)
    override fun nativeSetUsbPcmPolicy(handle: Long, policy: AndroidUsbPcmPolicy): Int =
        delegate.nativeSetUsbPcmPolicy(handle, policy)
    override fun nativeSetUsbDirectHost(handle: Long, host: AndroidUsbDirectHost): Int =
        delegate.nativeSetUsbDirectHost(handle, host)
    override fun nativeSetInputProvider(handle: Long, provider: NativeAudioInputProvider): Int =
        delegate.nativeSetInputProvider(handle, provider)
    override fun nativePlay(handle: Long, source: String, startTimeSeconds: Double): Int =
        delegate.nativePlay(handle, source, startTimeSeconds)
    override fun nativeLoad(handle: Long, source: String, startTimeSeconds: Double): Int =
        delegate.nativeLoad(handle, source, startTimeSeconds)
    override fun nativeSetPaused(handle: Long, paused: Boolean): Int =
        delegate.nativeSetPaused(handle, paused)
    override fun nativeSetPauseAtTrackEnd(handle: Long, enabled: Boolean): Int =
        delegate.nativeSetPauseAtTrackEnd(handle, enabled)
    override fun nativeStop(handle: Long): Int = delegate.nativeStop(handle)
    override fun nativeSeek(handle: Long, positionSeconds: Double): Int =
        delegate.nativeSeek(handle, positionSeconds)
    override fun nativeSetVolume(handle: Long, volume: Double): Int =
        delegate.nativeSetVolume(handle, volume)
    override fun nativeSetPlaybackRate(handle: Long, rate: Double): Int =
        delegate.nativeSetPlaybackRate(handle, rate)
    override fun nativeSetPlayMode(handle: Long, mode: String): Int =
        delegate.nativeSetPlayMode(handle, mode)
    override fun nativeLoadQueue(handle: Long, queueJson: String, startIndex: Int): Int =
        delegate.nativeLoadQueue(handle, queueJson, startIndex)
    override fun nativeSelectQueueIndex(handle: Long, index: Int): Int =
        delegate.nativeSelectQueueIndex(handle, index)
    override fun nativeSetOutputConfig(handle: Long, outputConfigJson: String): Int =
        delegate.nativeSetOutputConfig(handle, outputConfigJson)
    override fun nativeSetDspConfig(handle: Long, dspConfigJson: String): Int =
        delegate.nativeSetDspConfig(handle, dspConfigJson)
    override fun nativeApplyDspState(handle: Long, revision: Long, stateJson: String): Int =
        delegate.nativeApplyDspState(handle, revision, stateJson)
    override fun nativeGetDspGraphStatusJson(handle: Long): String =
        delegate.nativeGetDspGraphStatusJson(handle)
    override fun nativeSetVisualizationDemand(handle: Long, enabled: Boolean): Int =
        delegate.nativeSetVisualizationDemand(handle, enabled)
    override fun nativeGetVisualizationDataJson(handle: Long, optionsJson: String): String =
        delegate.nativeGetVisualizationDataJson(handle, optionsJson)
    override fun nativeSetOutputDevice(handle: Long, deviceId: String): Int =
        delegate.nativeSetOutputDevice(handle, deviceId)
    override fun nativeSetOutputBackend(handle: Long, backendId: String): Int =
        delegate.nativeSetOutputBackend(handle, backendId)
    override fun nativeGetPlaybackInfoJson(handle: Long): String =
        delegate.nativeGetPlaybackInfoJson(handle)
    override fun nativeGetLastErrorJson(handle: Long): String =
        delegate.nativeGetLastErrorJson(handle)
    override fun nativeSetAutoMixMode(handle: Long, mode: String): Int =
        delegate.nativeSetAutoMixMode(handle, mode)
    override fun nativeSelectAutoMix(handle: Long, requestJson: String): String =
        delegate.nativeSelectAutoMix(handle, requestJson)
    override fun nativePrepareAutoMix(handle: Long, requestJson: String): Int =
        delegate.nativePrepareAutoMix(handle, requestJson)
    override fun nativeSubmitAutoMix(handle: Long, planId: Long): Int =
        delegate.nativeSubmitAutoMix(handle, planId)
    override fun nativeCancelAutoMix(handle: Long): Int = delegate.nativeCancelAutoMix(handle)
    override fun nativeCreateAutoMixCancel(timeoutMs: Int): Long =
        delegate.nativeCreateAutoMixCancel(timeoutMs)
    override fun nativeCancelAutoMixAnalysis(token: Long) =
        delegate.nativeCancelAutoMixAnalysis(token)
    override fun nativeDestroyAutoMixCancel(token: Long) =
        delegate.nativeDestroyAutoMixCancel(token)
    override fun nativeAnalyzeAutoMix(handle: Long, source: String, optionsJson: String, token: Long): String =
        delegate.nativeAnalyzeAutoMix(handle, source, optionsJson, token)
    override fun nativeIdentifyAutoMixSource(handle: Long, source: String, token: Long): String =
        delegate.nativeIdentifyAutoMixSource(handle, source, token)
    override fun nativeGetDiagnosticLogJson(handle: Long, sinceSequence: Long, maxEntries: Int): String =
        delegate.nativeGetDiagnosticLogJson(handle, sinceSequence, maxEntries)
    override fun nativeAnalyzeLoudnessJson(handle: Long, source: String, optionsJson: String): String =
        delegate.nativeAnalyzeLoudnessJson(handle, source, optionsJson)
    override fun nativeCreateOpenSlBridge(engineHandle: Long): Long =
        delegate.nativeCreateOpenSlBridge(engineHandle)
    override fun nativeStartOpenSlBridge(bridgeHandle: Long, sampleRate: Int): Int =
        delegate.nativeStartOpenSlBridge(bridgeHandle, sampleRate)
    override fun nativeStopOpenSlBridge(bridgeHandle: Long) =
        delegate.nativeStopOpenSlBridge(bridgeHandle)
    override fun nativeDestroyOpenSlBridge(bridgeHandle: Long) =
        delegate.nativeDestroyOpenSlBridge(bridgeHandle)
}

/** Native-only suffix distinguishes adjacent occurrences of the same preloaded provider song. */
private const val QUEUE_SUFFIX = "#te-entry="
class ProviderQueuePlayback(
    val open: (String, CoreTrackView?) -> MediaDataSource,
    val naturalEnd: (CoreTrackView) -> Unit
)

/**
 * Implements `AudioEnginePort` over `TwilightAudioEngineJni` (`twilight_audio_engine.h`) with a
 * shared FFmpeg -> C++ DSP -> AAudio path for local files and authenticated desktop bytes.
 * MediaPlayer is retained only for explicitly JNI-disabled development builds.
 *
 * Non-RT Event Dispatch (Section 13.5):
 * `TAE_SetEventCallback` and hardware completion notifications arrive on worker threads and are
 * offered into a lock-free bounded `Channel` (`nonRtEventQueue`) drained by a dedicated non-RT
 * control dispatcher before notifying `runtime-host` subscribers.
 */
class NativeAudioEngineAdapter internal constructor(
    private val jni: NativeEngineGateway,
    private val resourceAccess: ResourceAccessPort? = null,
    private val appContext: Context? = null,
    private val json: Json = DefaultCoreClient.DefaultJson,
    private val desktopStream: ((String) -> MediaDataSource)? = null,
    private val providerStream: ((String) -> MediaDataSource)? = null,
    private val onUserPause: () -> Unit = {},
    private val deviceSampleRates: (String) -> List<Int> = { emptyList() },
    private val providerQueue: ProviderQueuePlayback? = null
) : AudioEnginePort {

    constructor(
        jni: TwilightAudioEngineJni = TwilightAudioEngineJni(),
        resourceAccess: ResourceAccessPort? = null,
        appContext: Context? = null,
        json: Json = DefaultCoreClient.DefaultJson,
        desktopStream: ((String) -> MediaDataSource)? = null,
        providerStream: ((String) -> MediaDataSource)? = null,
        onUserPause: () -> Unit = {},
        deviceSampleRates: (String) -> List<Int> = { emptyList() },
        providerQueue: ProviderQueuePlayback? = null
    ) : this(
        jni = JniNativeEngineGateway(jni),
        resourceAccess = resourceAccess,
        appContext = appContext,
        json = json,
        desktopStream = desktopStream,
        providerStream = providerStream,
        onUserPause = onUserPause,
        deviceSampleRates = deviceSampleRates,
        providerQueue = providerQueue
    )

    private val closed = AtomicBoolean(false)
    private val listeners = CopyOnWriteArraySet<(AudioEvent) -> Unit>()

    private val controlExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "TwilightAudio-NonRtControl").apply {
            isDaemon = true
        }
    }
    private val controlDispatcher = controlExecutor.asCoroutineDispatcher()
    private val controlScope = CoroutineScope(SupervisorJob() + controlDispatcher)

    private data class RawNativeEvent(val eventType: String, val payloadJson: String, val fromNative: Boolean = false) {
        val refreshesSnapshot: Boolean get() = fromNative && when (eventType) {
            "property-change", "playback-info", "start-file", "queue-change", "config-applied" -> true
            else -> false
        }
    }

    private val nonRtEventQueue = Channel<RawNativeEvent>(capacity = 256)
    private val nativeSnapshotRefreshPending = AtomicBoolean(false)
    private var lastBroadcastSnapshot: AudioSnapshot? = null

    @Volatile
    private var engineHandle: Long = 0L

    // MediaPlayer + Equalizer for explicitly JNI-disabled development builds.
    private var platformMediaPlayer: MediaPlayer? = null
    @Volatile private var platformDataSource: MediaDataSource? = null
    private var platformPreparationError: Throwable? = null
    private var platformEqualizer: Equalizer? = null
    private var loadedMediaSourceKey: String? = null
    private var progressTickerJob: Job? = null

    // Cached state updated by C++ engine or Android hardware MediaPlayer
    @Volatile
    private var cachedSnapshot = AudioSnapshot(
        engineSessionId = "tae-android-session",
        state = "idle",
        positionMs = 0L,
        durationMs = null,
        volume = 1.0,
        playbackRate = 1.0,
        playMode = "sequence",
        queueIndex = -1,
        outputBackend = "oboe",
        outputPerfect = false
    )

    @Volatile private var queuedTracks: List<CoreTrackView> = emptyList()
    /** Core generation of [queuedTracks]; stamped on every snapshot this adapter reports. */
    @Volatile private var queueGeneration = 0L
    private val gain = PlaybackGain()
    val isPlaying: Boolean get() = cachedSnapshot.state in setOf("playing", "buffering")
    private var activeResourceId: String? = null
    private var lastResolvedNativePath: String? = null
    private var lastDspConfigJson: String = "{}"
    private var lastAppliedConfig: CoreEqConfigView? = null
    private var lastOutputConfigJson: String? = null
    private var dspRevision = 0L
    @Volatile private var preparingNative = false
    @Volatile private var nativePlaybackEventsEnabled = false
    private var nativeSourceLoaded = false
    private var nativePlayMode = "sequential"
    private val usbPcmPolicy = appContext?.let(::AndroidUsbPcmPolicy)
    private val usbRemovalListeners = CopyOnWriteArraySet<(UsbDirectOutputDevice) -> Unit>()
    private val usbDirectHost = appContext?.let { context -> AndroidUsbDirectHost(context) { device ->
        usbRemovalListeners.forEach { it(device) }
    } }
    @Volatile var isUsbDirectOutputSelected: Boolean = false
        private set
    @Volatile private var useOpenSlEsFallback: Boolean = false
    @Volatile private var isOpenSlEsRouteActive: Boolean = false
    @Volatile private var openSlBridgeHandle: Long = 0L
    @Volatile private var isOpenSlBridgeStarted: Boolean = false
    private var openSlSampleRate: Int = 48000

    fun usbDirectOutputs(): List<UsbDirectOutputDevice> =
        if (engineHandle == 0L) emptyList() else usbDirectHost?.devices().orEmpty()

    fun subscribeUsbDirectRemovals(listener: (UsbDirectOutputDevice) -> Unit): CancelHandle {
        usbRemovalListeners.add(listener)
        return CancelHandle { usbRemovalListeners.remove(listener) }
    }

    private fun declaredSampleRates(deviceId: String): List<Int> =
        if (AndroidUsbDirectHost.isDirect(deviceId)) emptyList() else deviceSampleRates(deviceId)

    /** Only explicit user output selection calls this; restoring settings never opens a permission dialog. */
    suspend fun authorizeUsbDirectOutput(deviceId: String): Boolean {
        if (!AndroidUsbDirectHost.isDirect(deviceId)) return true
        check(engineHandle != 0L) { "USB 直连需要包含共享原生引擎的版本" }
        return checkNotNull(usbDirectHost).requestPermission(deviceId)
    }

    /** On-demand controls use the existing lease; opening settings never acquires or claims a DAC. */
    suspend fun readUsbHardwareVolume(deviceId: String): UsbHardwareVolumeSnapshot = withContext(controlDispatcher) {
        checkNotNull(usbDirectHost) { "USB 直连不可用" }.readHardwareVolume(deviceId)
    }

    suspend fun setUsbHardwareVolume(id: UsbHardwareControlId, db256: Int): UsbAudioVolumeSnapshot = withContext(controlDispatcher) {
        checkNotNull(usbDirectHost) { "USB 直连不可用" }.setHardwareVolume(id, db256)
    }

    suspend fun setUsbHardwareMute(id: UsbHardwareControlId, muted: Boolean): Boolean = withContext(controlDispatcher) {
        checkNotNull(usbDirectHost) { "USB 直连不可用" }.setHardwareMute(id, muted)
    }
    private val autoMixWorker = AutoMixAnalysisWorker(object : AutoMixCancellationTokens {
        override fun create() = jni.nativeCreateAutoMixCancel(120_000)
        override fun cancel(token: Long) = jni.nativeCancelAutoMixAnalysis(token)
        override fun destroy(token: Long) = jni.nativeDestroyAutoMixCancel(token)
    })
    private var trackSerial = 0L
    private val inputProvider = NativeAudioInputProvider { source ->
        when {
            source.startsWith("provider://") && providerQueue != null -> {
                val original = source.substringBeforeLast(QUEUE_SUFFIX, source)
                val occurrence = source.substringAfterLast(QUEUE_SUFFIX, "")
                val track = queuedTracks.firstOrNull {
                    (it.source ?: it.id) == original && it.queueEntryId.orEmpty() == occurrence
                }
                providerQueue.open(original, track)
            }
            source.startsWith("provider://") -> providerStream?.invoke(source)
                ?: throw java.io.IOException("流媒体插件尚未启用")
            source.startsWith(DesktopMediaReference.PREFIX) -> desktopStream?.invoke(source)
                ?: throw java.io.IOException("电脑串流尚未连接")
            source.startsWith("content://", ignoreCase = true) -> ContentAudioDataSource(
                appContext ?: throw java.io.IOException("无法访问音频文件"), source)
            else -> null // FFmpeg's ordinary file IO remains unchanged.
        }
    }

    val currentResolvedNativePath: String?
        get() = lastResolvedNativePath

    private suspend fun resolveAndLeasePlayablePath(rawSource: String): String {
        val prevId = activeResourceId
        if (prevId != null && prevId != rawSource) {
            resourceAccess?.releasePlayableResource(prevId)
        }
        activeResourceId = rawSource
        if (rawSource.startsWith(DesktopMediaReference.PREFIX) || rawSource.startsWith("provider://")) return rawSource
        if (appContext != null && engineHandle != 0L && rawSource.startsWith("content://")) {
            return rawSource.also { lastResolvedNativePath = it }
        }
        val access = resourceAccess ?: return rawSource.also { lastResolvedNativePath = it }
        return when (val res = access.acquirePlayableResource(rawSource)) {
            is ResourceAccessResult.Ok -> res.value.nativePath.also { lastResolvedNativePath = it }
            is ResourceAccessResult.Error -> {
                if (res.code == CoreErrorCode.PERMISSION_EXPIRED) {
                    broadcastEvent(
                        AudioEvent.EngineError(
                            code = res.code.name,
                            message = res.message,
                            recoverable = res.retryable
                        )
                    )
                }
                rawSource.also { lastResolvedNativePath = it }
            }
        }
    }

    private suspend fun releaseActivePlayableLease() {
        val prevId = activeResourceId
        activeResourceId = null
        if (prevId != null) {
            resourceAccess?.releasePlayableResource(prevId)
        }
    }

    private val jniEventListener = TwilightAudioEventListener { eventType, payloadJson ->
        val event = RawNativeEvent(eventType, payloadJson, fromNative = true)
        // Several native notifications describe the same completed transport operation.
        // Read its latest state once; error and end-of-track edges remain separate events.
        if (!event.refreshesSnapshot || nativeSnapshotRefreshPending.compareAndSet(false, true)) {
            if (nonRtEventQueue.trySend(event).isFailure && event.refreshesSnapshot) {
                nativeSnapshotRefreshPending.set(false)
            }
        }
    }

    init {
        if (jni.isNativeLibraryLoaded) {
            engineHandle = runCatching { jni.nativeCreateEngine() }.getOrDefault(0L)
            if (engineHandle != 0L) {
                check(jni.nativeSetInputProvider(engineHandle, inputProvider) == 0)
                usbPcmPolicy?.let { check(jni.nativeSetUsbPcmPolicy(engineHandle, it) == 0) }
                usbDirectHost?.let { check(jni.nativeSetUsbDirectHost(engineHandle, it) == 0) }
                jni.nativeSetEventListener(engineHandle, jniEventListener)
                jni.nativeSetStateEventsEnabled(engineHandle, true)
            }
        }

        controlScope.launch {
            for (raw in nonRtEventQueue) {
                processNativeEventOnControlThread(raw)
            }
        }
    }

    /**
     * Immediate synchronous safety brake entrypoint callable by `AndroidPlaybackHost` when
     * `AUDIOFOCUS_LOSS`, `ACTION_AUDIO_BECOMING_NOISY`, or physical headset disconnect occurs (Section 5.4).
     */
    fun emergencyBrakePause() {
        if (closed.get()) return
        if (preparingNative) inputProvider.cancelAll()
        if (platformMediaPlayer == null) platformDataSource?.close()
        val handle = engineHandle
        if (jni.isNativeLibraryLoaded && handle != 0L) {
            runCatching { jni.nativeSetPaused(handle, true) }
        }
        runCatching {
            platformMediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.pause()
            }
        }
        cachedSnapshot = cachedSnapshot.copy(state = "paused")
        nonRtEventQueue.trySend(
            RawNativeEvent(
                eventType = "safety-brake",
                payloadJson = "{}"
            )
        )
    }

    override suspend fun load(source: AudioSourceDescriptor) = withContext(controlDispatcher) {
        requireNativeAvailable()
        refreshOutputCapabilities()
        nativeSourceLoaded = false
        cachedSnapshot = cachedSnapshot.withoutOutputFacts()
        val raw = CueSource.audio(source.resourceId.ifBlank { source.nativeUri })
        val resolved = resolveAndLeasePlayablePath(raw)
        val current = queuedTracks.getOrNull(cachedSnapshot.queueIndex)?.takeIf { (it.source ?: it.id) == raw }
        val playablePath = if (raw.startsWith("provider://")) nativeSource(resolved, current) else resolved
        inputProvider.resume()
        nativePlaybackEventsEnabled = true
        val handle = engineHandle
        if (jni.isNativeLibraryLoaded && handle != 0L) {
            preparingNative = true
            try { requireNativeSuccess(jni.nativeLoad(handle, playablePath, source.startTimeSeconds)) }
            finally { preparingNative = false }
            nativeSourceLoaded = true
        }
        cachedSnapshot = cachedSnapshot.copy(
            state = "paused",
            positionMs = (source.startTimeSeconds * 1000.0).toLong()
        )
        if (nativeSourceLoaded) nativeSnapshot()?.let { cachedSnapshot = it }
        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
    }

    override suspend fun play(startTimeSeconds: Double?) = withContext(controlDispatcher) {
        requireNativeAvailable()
        refreshOutputCapabilities()
        inputProvider.resume()
        nativePlaybackEventsEnabled = true
        val handle = engineHandle
        // Play is also the Core's resume operation. Reopening the source here discards the
        // decoder, stream connection and lookahead on every pause/play tap.
        if (nativeSourceLoaded && jni.isNativeLibraryLoaded && handle != 0L) {
            val prepared = nativeSnapshot()
            if (prepared != null && prepared.state in setOf("paused", "playing", "buffering")) {
                if (startTimeSeconds != null) {
                    val targetMs = (startTimeSeconds * 1000.0).toLong().coerceAtLeast(0L)
                    if (targetMs != prepared.positionMs) {
                        requireNativeSuccess(jni.nativeSeek(handle, targetMs / 1000.0))
                    }
                }
                requireNativeSuccess(jni.nativeSetPaused(handle, false))
                if (isOpenSlEsRouteActive) ensureOpenSlBridgeStarted(openSlSampleRate)
                cachedSnapshot = nativeSnapshot() ?: prepared.copy(state = "playing")
                broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
                return@withContext
            }
        }
        val currentTrack = queuedTracks.getOrNull(cachedSnapshot.queueIndex.coerceAtLeast(0))
        val rawUri = currentTrack?.let { CueSource.audio(it.source ?: it.id) } ?: activeResourceId ?: ""
        val playablePath = if (rawUri.isNotBlank()) nativeSource(resolveAndLeasePlayablePath(rawUri), currentTrack) else ""

        var nativeHandled = false
        if (jni.isNativeLibraryLoaded && handle != 0L && playablePath.isNotBlank()) {
            preparingNative = true
            try {
                requireNativeSuccess(jni.nativePlay(handle, playablePath, startTimeSeconds ?: (cachedSnapshot.positionMs / 1000.0)))
            } finally { preparingNative = false }
            if (isOpenSlEsRouteActive) ensureOpenSlBridgeStarted(openSlSampleRate)
            nativeHandled = true
            nativeSourceLoaded = true
        }

        var actualDurationMs = currentTrack?.let { (it.duration * 1000.0).toLong() } ?: cachedSnapshot.durationMs
        var actualPositionMs = startTimeSeconds?.let { (it * 1000.0).toLong() } ?: cachedSnapshot.positionMs

        if (!nativeHandled && appContext != null) {
            val mpResult = startOrResumePlatformMediaPlayer(
                context = appContext,
                track = currentTrack,
                rawUri = rawUri,
                playablePath = playablePath,
                startTimeSeconds = startTimeSeconds
            )
            if (mpResult != null) {
                actualPositionMs = mpResult.first
                if (mpResult.second > 0L) {
                    actualDurationMs = mpResult.second
                }
                cachedSnapshot = cachedSnapshot.copy(outputBackend = "Android MediaPlayer",
                    codec = currentTrack?.format, sampleRate = currentTrack?.sampleRate,
                    bitDepth = currentTrack?.bitDepth, actualSampleRate = null, actualBitDepth = null,
                    outputPerfect = false)
            } else {
                stopProgressTicker()
                releasePlatformMediaPlayer()
                val message = platformPreparationError?.message ?: "音频无法打开，请检查文件或访问权限"
                cachedSnapshot = cachedSnapshot.withoutOutputFacts().copy(state = "error", errorMessage = message)
                broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
                broadcastEvent(AudioEvent.EngineError("SOURCE_UNAVAILABLE", message, true))
                throw java.io.IOException(message)
            }
        } else if (nativeHandled) {
            releasePlatformMediaPlayer()
            cachedSnapshot = nativeSnapshot() ?: cachedSnapshot
            broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
            return@withContext
        }

        cachedSnapshot = cachedSnapshot.copy(
            state = "playing",
            errorMessage = null,
            positionMs = actualPositionMs,
            durationMs = actualDurationMs
        )
        ensureProgressTickerRunning()
        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
    }

    override suspend fun pause() {
        onUserPause()
        withContext(controlDispatcher) {
            val handle = engineHandle
            if (jni.isNativeLibraryLoaded && handle != 0L) {
                requireNativeSuccess(jni.nativeSetPaused(handle, true))
            }
            if (isOpenSlEsRouteActive) stopOpenSlBridge()
            runCatching {
                platformMediaPlayer?.let { mp ->
                    if (mp.isPlaying) {
                        cachedSnapshot = cachedSnapshot.copy(positionMs = mp.currentPosition.toLong())
                        mp.pause()
                    }
                }
            }
            stopProgressTicker()
            cachedSnapshot = cachedSnapshot.copy(state = "paused")
            broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
        }
    }

    override suspend fun stop() {
        onUserPause()
        nativePlaybackEventsEnabled = false
        // Unblock decoder preparation/reads before waiting for the serial control dispatcher.
        platformDataSource?.close()
        inputProvider.cancelAll()
        withContext(controlDispatcher) {
            nativeSourceLoaded = false
            stopOpenSlBridge()
            val handle = engineHandle
            if (jni.isNativeLibraryLoaded && handle != 0L) {
                jni.nativeStop(handle)
            }
            stopProgressTicker()
            releasePlatformMediaPlayer()
            releaseActivePlayableLease()
            cachedSnapshot = cachedSnapshot.withoutOutputFacts().copy(state = "idle", positionMs = 0L)
            broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
        }
    }

    override suspend fun seek(positionMs: Long) = withContext(controlDispatcher) {
        val clampedMs = positionMs.coerceAtLeast(0L)
        val handle = engineHandle
        val wasBridgeRunning = isOpenSlEsRouteActive && isOpenSlBridgeStarted
        if (wasBridgeRunning) {
            stopOpenSlBridge()
        }
        if (nativeSourceLoaded && jni.isNativeLibraryLoaded && handle != 0L) {
            requireNativeSuccess(jni.nativeSeek(handle, clampedMs / 1000.0))
        }
        runCatching {
            platformMediaPlayer?.seekTo(clampedMs.toInt())
        }
        // The engine keeps a seek inside the song, which for a CUE song ends where its part of the file does.
        val latestSnapshot = (if (nativeSourceLoaded) nativeSnapshot() else null)
            ?: cachedSnapshot.copy(positionMs = clampedMs)
        if (isOpenSlEsRouteActive && latestSnapshot.state == "playing") {
            ensureOpenSlBridgeStarted(openSlSampleRate)
        }
        cachedSnapshot = latestSnapshot
        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
    }

    override suspend fun setVolume(volume: Double) = withContext(controlDispatcher) {
        gain.volume = volume
        applyGain()
        cachedSnapshot = cachedSnapshot.copy(volume = gain.volume)
        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
    }

    suspend fun setDucked(ducked: Boolean) = withContext(controlDispatcher) {
        gain.ducked = ducked
        applyGain()
    }

    override suspend fun setPauseAtTrackEnd(enabled: Boolean): Boolean = withContext(controlDispatcher) {
        if (engineHandle != 0L && (nativeSourceLoaded || !enabled)) {
            requireNativeSuccess(jni.nativeSetPauseAtTrackEnd(engineHandle, enabled))
            true
        } else platformMediaPlayer != null
    }

    private fun applyGain() {
        val handle = engineHandle
        if (jni.isNativeLibraryLoaded && handle != 0L) {
            jni.nativeSetVolume(handle, gain.effective)
        }
        runCatching {
            val v = gain.effective.toFloat()
            platformMediaPlayer?.setVolume(v, v)
        }
    }

    override suspend fun setPlayMode(mode: PlayMode) = withContext(controlDispatcher) {
        val wire = mode.toWireValue()
        val handle = engineHandle
        if (jni.isNativeLibraryLoaded && handle != 0L) {
            nativePlayMode = when (mode) {
                PlayMode.SINGLE -> "repeat"
                PlayMode.LOOP -> "listLoop"
                PlayMode.SHUFFLE -> "shuffle"
                else -> "sequential"
            }
            jni.nativeSetPlayMode(handle, nativePlayMode)
        }
        cachedSnapshot = cachedSnapshot.copy(playMode = wire)
        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
    }

    override suspend fun loadQueue(tracks: List<CoreTrackView>, startIndex: Int, queueGeneration: Long) =
        replaceQueue(tracks, startIndex, queueGeneration)

    override suspend fun loadQueue(tracks: List<CoreTrackView>, startIndex: Int) =
        replaceQueue(tracks, startIndex, null)

    private suspend fun replaceQueue(tracks: List<CoreTrackView>, startIndex: Int, generation: Long?) =
        withContext(controlDispatcher) {
            val previous = queuedTracks.getOrNull(cachedSnapshot.queueIndex)
            val safeIndex = if (tracks.isEmpty()) -1 else startIndex.coerceIn(0, tracks.lastIndex)
            val selected = tracks.getOrNull(safeIndex)
            val changedSource = previous?.id != selected?.id || previous?.source != selected?.source ||
                previous?.queueEntryId != selected?.queueEntryId || previous?.cueRange != selected?.cueRange
            val unchangedQueue = queuedTracks == tracks && cachedSnapshot.queueIndex == safeIndex
            val handle = engineHandle
            // Validate segment metadata before replacing the queue or stopping its decoder.
            val queueJson = if (!unchangedQueue && jni.isNativeLibraryLoaded && handle != 0L)
                nativeQueueJson(tracks, ::nativeSource) else null
            if (queueJson != null) {
                if (changedSource) {
                    if (nativeSourceLoaded) jni.nativeStop(handle)
                    stopOpenSlBridge()
                    nativeSourceLoaded = false
                }
                requireNativeSuccess(jni.nativeLoadQueue(handle, queueJson, safeIndex.coerceAtLeast(0)))
                // A new queue leaves the engine's lookahead as it was. Sending the play mode again makes the engine
                // preload the new next song, as its own queue handoff does, so the current song runs into it.
                if (!changedSource && nativeSourceLoaded) jni.nativeSetPlayMode(handle, nativePlayMode)
            }
            // A snapshot must never pair the previous cursor with a new queue generation.
            queuedTracks = tracks
            if (generation != null) queueGeneration = generation
            if (changedSource) {
                onUserPause()
                stopOpenSlBridge()
                nativeSourceLoaded = false
                cachedSnapshot = cachedSnapshot.withoutOutputFacts()
                releasePlatformMediaPlayer()
                stopProgressTicker()
            }
            cachedSnapshot = cachedSnapshot.copy(
                state = if (changedSource) "paused" else cachedSnapshot.state,
                errorMessage = if (changedSource) null else cachedSnapshot.errorMessage,
                queueIndex = safeIndex,
                positionMs = if (changedSource) 0L else cachedSnapshot.positionMs,
                durationMs = selected?.let { (it.duration * 1000.0).toLong() },
                codec = selected?.format,
                sampleRate = selected?.sampleRate,
                bitDepth = selected?.bitDepth,
                outputPerfect = false
            )
            broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
        }

    override suspend fun selectQueueIndex(index: Int) = withContext(controlDispatcher) {
        if (index !in queuedTracks.indices) return@withContext
        onUserPause()
        val wasPlaying = isPlaying
        val selected = queuedTracks[index]
        val rawUri = CueSource.audio(selected.source ?: selected.id)
        resolveAndLeasePlayablePath(rawUri)
        val handle = engineHandle
        if (jni.isNativeLibraryLoaded && handle != 0L) {
            if (!wasPlaying) {
                jni.nativeStop(handle)
            }
            requireNativeSuccess(jni.nativeSelectQueueIndex(handle, index))
            // Selecting changes the native cursor, not the decoder. The next Play must load
            // this occurrence even when its file is the same as the previous CUE song's.
            nativeSourceLoaded = false
        }
        loadedMediaSourceKey = null
        cachedSnapshot = cachedSnapshot.withoutOutputFacts().copy(
            queueIndex = index,
            positionMs = 0L,
            durationMs = (selected.duration * 1000.0).toLong(),
            codec = selected.format,
            sampleRate = selected.sampleRate,
            bitDepth = selected.bitDepth,
            outputPerfect = false
        )
        releasePlatformMediaPlayer()
        if (wasPlaying && appContext != null) play(0.0)
        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
    }

    override suspend fun setDspConfig(configJson: String) = withContext(controlDispatcher) {
        val obj = json.parseToJsonElement(configJson).jsonObject
        val requestedFallback = obj["useOpenSlEsFallback"]?.jsonPrimitive?.booleanOrNull
        val previousFallback = useOpenSlEsFallback
        val candidateFallback = requestedFallback ?: previousFallback
        // Existing native JSON entry points remain usable for hosts without phone EQ controls.
        val phoneConfig = if ("bandsDb" in obj || "bitPerfect" in obj || "dsp" in obj)
            json.decodeFromJsonElement<CoreEqConfigView>(obj) else null
        // Validate request constraints before applying DSP or replacing the current output.
        val outputConfig = phoneConfig?.let { nativeOutputConfig(it, declaredSampleRates(it.dsp.outputDeviceId)) }
        if (phoneConfig != null && lastAppliedConfig?.copy(scenes = emptyList()) == phoneConfig.copy(scenes = emptyList()) &&
            lastOutputConfigJson == outputConfig && candidateFallback == previousFallback) {
            lastDspConfigJson = configJson
            lastAppliedConfig = phoneConfig
            return@withContext
        }
        require(phoneConfig?.dsp?.usbPcmPassthrough != true || gain.effective == 1.0) {
            "USB 原样 PCM 需要应用增益为 1 且没有焦点衰减；请先调低 DAC 硬件音量，再自行调整应用音量"
        }
        val state = phoneConfig?.let { nativeDspState(it, json, dspRevision + 1L, outputConfig) }
        val handle = engineHandle
        if (phoneConfig != null) {
            // Validate OpenSL ES fallback route constraints even on JVM / JNI-disabled paths.
            nativeOutputRoute(phoneConfig, candidateFallback)
        }
        if (jni.isNativeLibraryLoaded && handle != 0L) {
            fun applied(result: Int) {
                if (result != 0) {
                    val error = json.parseToJsonElement(jni.nativeGetLastErrorJson(handle)).jsonObject
                    throw java.io.IOException(error["message"]?.jsonPrimitive?.contentOrNull ?: "音频设置应用失败 ($result)")
                }
            }
            if (phoneConfig != null && state != null) {
                val previous = lastAppliedConfig
                val route = nativeOutputRoute(phoneConfig, candidateFallback)
                val previousRoute = previous?.let { nativeOutputRoute(it, previousFallback) }
                    ?: if (previousFallback) NativeOutputRoute("bridge-pcm", "48000/2") else NativeOutputRoute("oboe", "auto")
                val routeChanged = route != previousRoute
                val previousDopKey = previous?.dsp?.dopConfirmedDeviceKey.orEmpty()
                usbDirectHost?.dopConfirmedDeviceKey = phoneConfig.dsp.dopConfirmedDeviceKey
                try {
                    applyNativeOutputRoute(previousRoute, route,
                        pause = {
                            applied(jni.nativeSetPaused(handle, true))
                            stopOpenSlBridge()
                        },
                        select = { selected ->
                            if (selected.backend != "bridge-pcm" || selected != previousRoute) {
                                stopOpenSlBridge()
                            }
                            applied(jni.nativeSetOutputBackend(handle, selected.backend))
                            applied(jni.nativeSetOutputDevice(handle, selected.device))
                            isUsbDirectOutputSelected = selected.backend == "usb-direct"
                            isOpenSlEsRouteActive = selected.backend == "bridge-pcm"
                            if (isOpenSlEsRouteActive) {
                                openSlSampleRate = selected.device.substringBefore('/').toIntOrNull() ?: 48000
                            }
                        },
                        apply = {
                            applied(jni.nativeApplyDspState(handle, ++dspRevision, state))
                            if (previous == null || previous.dsp.playbackRate != phoneConfig.dsp.playbackRate)
                                applied(jni.nativeSetPlaybackRate(handle, phoneConfig.dsp.playbackRate))
                            // Device/backend setters prepare a route; commit even when the graph/policy was unchanged.
                            if (routeChanged && outputConfig != null) applied(jni.nativeSetOutputConfig(handle, outputConfig))
                            if (isOpenSlEsRouteActive && (routeChanged || !isOpenSlBridgeStarted) &&
                                (nativeSnapshot()?.state ?: cachedSnapshot.state) == "playing") {
                                ensureOpenSlBridgeStarted(openSlSampleRate)
                            }
                        },
                        restore = {
                            useOpenSlEsFallback = previousFallback
                            isUsbDirectOutputSelected = previousRoute.backend == "usb-direct"
                            isOpenSlEsRouteActive = previousRoute.backend == "bridge-pcm"
                            if (!isOpenSlEsRouteActive) stopOpenSlBridge()
                            else openSlSampleRate = previousRoute.device.substringBefore('/').toIntOrNull() ?: 48000
                            usbDirectHost?.dopConfirmedDeviceKey = previousDopKey
                            if (previous != null) {
                                val revision = ++dspRevision
                                applied(jni.nativeApplyDspState(handle, revision,
                                    nativeDspState(previous, json, revision, lastOutputConfigJson)))
                            } else applied(jni.nativeSetDspConfig(handle, lastDspConfigJson))
                            applied(jni.nativeSetPlaybackRate(handle, previous?.dsp?.playbackRate ?: cachedSnapshot.playbackRate))
                            applied(jni.nativeSetOutputConfig(handle, lastOutputConfigJson ?: "{}"))
                        })
                } catch (error: Exception) {
                    useOpenSlEsFallback = previousFallback
                    usbDirectHost?.dopConfirmedDeviceKey = previousDopKey
                    nativeSnapshot()?.let { cachedSnapshot = it }
                    broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
                    throw error
                }
                useOpenSlEsFallback = candidateFallback
                lastOutputConfigJson = outputConfig
            } else applied(jni.nativeSetDspConfig(handle, configJson))
        } else if (phoneConfig != null && (phoneConfig.dsp.nodes.any { it.enabled } || phoneConfig.dsp.eqMode != "graphic" ||
                phoneConfig.dsp.playbackRate != 1.0 || phoneConfig.dsp.outputStage.targetSampleRate != 0 || phoneConfig.dsp.crossfadeSeconds > 0 ||
                phoneConfig.dsp.usbPcmPassthrough || phoneConfig.dsp.sampleRateFamilySync || phoneConfig.dsp.allowedSampleRates.isNotEmpty() ||
                phoneConfig.dsp.dsdOutputMode != "pcm" ||
                AndroidUsbDirectHost.isDirect(phoneConfig.dsp.outputDeviceId))) {
            throw java.io.IOException("这些 DSP 功能需要包含共享原生引擎的版本")
        } else {
            useOpenSlEsFallback = candidateFallback
        }
        lastDspConfigJson = configJson
        lastAppliedConfig = phoneConfig
        applyDspConfigToPlatformEqualizer(obj)
        if (nativeSourceLoaded) nativeSnapshot()?.let { cachedSnapshot = it }
        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
    }

    suspend fun setOpenSlEsFallback(enabled: Boolean) = withContext(controlDispatcher) {
        val previousFallback = useOpenSlEsFallback
        if (previousFallback == enabled) return@withContext
        val config = lastAppliedConfig ?: CoreEqConfigView()
        val previousRoute = nativeOutputRoute(config, previousFallback)
        val nextRoute = nativeOutputRoute(config, enabled)
        val effectiveOutputConfig = lastOutputConfigJson
            ?: nativeOutputConfig(config, declaredSampleRates(config.dsp.outputDeviceId))
        useOpenSlEsFallback = enabled
        val handle = engineHandle
        if (jni.isNativeLibraryLoaded && handle != 0L && nextRoute != previousRoute) {
            fun applied(result: Int) {
                if (result != 0) {
                    val error = json.parseToJsonElement(jni.nativeGetLastErrorJson(handle)).jsonObject
                    throw java.io.IOException(error["message"]?.jsonPrimitive?.contentOrNull ?: "音频输出切换失败 ($result)")
                }
            }
            try {
                applyNativeOutputRoute(
                    previousRoute,
                    nextRoute,
                    pause = {
                        applied(jni.nativeSetPaused(handle, true))
                        stopOpenSlBridge()
                    },
                    select = { selected ->
                        if (selected.backend != "bridge-pcm" || selected != previousRoute) stopOpenSlBridge()
                        applied(jni.nativeSetOutputBackend(handle, selected.backend))
                        applied(jni.nativeSetOutputDevice(handle, selected.device))
                        isUsbDirectOutputSelected = selected.backend == "usb-direct"
                        isOpenSlEsRouteActive = selected.backend == "bridge-pcm"
                        if (isOpenSlEsRouteActive) {
                            openSlSampleRate = selected.device.substringBefore('/').toIntOrNull() ?: 48000
                        }
                    },
                    apply = {
                        applied(jni.nativeSetOutputConfig(handle, effectiveOutputConfig))
                        if (isOpenSlEsRouteActive && (nativeSnapshot()?.state ?: cachedSnapshot.state) == "playing") {
                            ensureOpenSlBridgeStarted(openSlSampleRate)
                        }
                    },
                    restore = {
                        useOpenSlEsFallback = previousFallback
                        isUsbDirectOutputSelected = previousRoute.backend == "usb-direct"
                        isOpenSlEsRouteActive = previousRoute.backend == "bridge-pcm"
                        if (!isOpenSlEsRouteActive) stopOpenSlBridge()
                        else openSlSampleRate = previousRoute.device.substringBefore('/').toIntOrNull() ?: 48000
                        applied(jni.nativeSetOutputConfig(handle, effectiveOutputConfig))
                    }
                )
                if (lastOutputConfigJson == null) {
                    lastOutputConfigJson = effectiveOutputConfig
                }
            } catch (error: Exception) {
                useOpenSlEsFallback = previousFallback
                nativeSnapshot()?.let { cachedSnapshot = it }
                broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
                throw error
            }
        } else {
            isOpenSlEsRouteActive = nextRoute.backend == "bridge-pcm"
            if (!isOpenSlEsRouteActive) stopOpenSlBridge()
            else {
                openSlSampleRate = nextRoute.device.substringBefore('/').toIntOrNull() ?: 48000
                if ((nativeSnapshot()?.state ?: cachedSnapshot.state) == "playing") {
                    ensureOpenSlBridgeStarted(openSlSampleRate)
                }
            }
        }
        if (nativeSourceLoaded) nativeSnapshot()?.let { cachedSnapshot = it }
        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
    }

    suspend fun getDiagnosticLogJson(sinceSequence: Long = 0L, maxEntries: Int = 128): String =
        withContext(controlDispatcher) {
            val handle = engineHandle
            if (!jni.isNativeLibraryLoaded || !jni.isExtNativeLibraryLoaded || handle == 0L) {
                """{"nextSequence":0,"entries":[]}"""
            } else {
                jni.nativeGetDiagnosticLogJson(handle, sinceSequence, maxEntries)
            }
        }

    suspend fun analyzeLoudness(source: String, optionsJson: String = "{}"): String =
        withContext(Dispatchers.IO) {
            val handle = engineHandle
            if (closed.get() || !jni.isNativeLibraryLoaded || !jni.isExtNativeLibraryLoaded || handle == 0L) {
                return@withContext """{"available":false,"error":"native_engine_unavailable"}"""
            }
            val openHandles = mutableListOf<java.io.Closeable>()
            try {
                val resolver = appContext?.contentResolver
                val (mappedSource, mappedOptions) = rewriteLoudnessContentUris(
                    source = source,
                    optionsJson = optionsJson,
                    json = json
                ) { contentUri ->
                    val cr = resolver ?: throw java.io.IOException("无法访问 content:// 音频文件")
                    val afd: AssetFileDescriptor = cr.openAssetFileDescriptor(Uri.parse(contentUri), "r")
                        ?: throw java.io.IOException("无法打开音频文件：$contentUri")
                    if (afd.startOffset != 0L) {
                        afd.close()
                        throw java.io.IOException("不支持偏移分片文件的响度分析：$contentUri")
                    }
                    openHandles.add(afd)
                    "/proc/self/fd/${afd.parcelFileDescriptor.fd}"
                }
                jni.nativeAnalyzeLoudnessJson(handle, mappedSource, mappedOptions)
            } catch (error: Exception) {
                buildJsonObject {
                    put("available", JsonPrimitive(false))
                    put("error", JsonPrimitive(error.message ?: "loudness_analysis_failed"))
                }.toString()
            } finally {
                openHandles.forEach { handleToClose -> runCatching { handleToClose.close() } }
            }
        }

    private fun ensureOpenSlBridgeStarted(sampleRate: Int) {
        val handle = engineHandle
        if (!jni.isNativeLibraryLoaded || !jni.isExtNativeLibraryLoaded || handle == 0L) return
        if (openSlBridgeHandle == 0L) {
            openSlBridgeHandle = jni.nativeCreateOpenSlBridge(handle)
        }
        val bridge = openSlBridgeHandle
        if (bridge == 0L) {
            throw java.io.IOException("无法初始化 OpenSL ES 兼容输出")
        }
        openSlSampleRate = sampleRate
        val rc = jni.nativeStartOpenSlBridge(bridge, sampleRate)
        if (rc != 0) {
            isOpenSlBridgeStarted = false
            throw java.io.IOException("OpenSL ES 输出启动失败 ($rc)")
        }
        isOpenSlBridgeStarted = true
    }

    private fun stopOpenSlBridge() {
        isOpenSlBridgeStarted = false
        val bridge = openSlBridgeHandle
        if (bridge != 0L && jni.isExtNativeLibraryLoaded) {
            runCatching { jni.nativeStopOpenSlBridge(bridge) }
        }
    }

    private fun destroyOpenSlBridge() {
        isOpenSlBridgeStarted = false
        val bridge = openSlBridgeHandle
        openSlBridgeHandle = 0L
        if (bridge != 0L && jni.isExtNativeLibraryLoaded) {
            runCatching { jni.nativeDestroyOpenSlBridge(bridge) }
        }
    }

    suspend fun getDspStatus(): CoreDspStatus = withContext(controlDispatcher) {
        if (engineHandle == 0L) CoreDspStatus() else
            json.decodeFromString<CoreDspStatus>(jni.nativeGetDspGraphStatusJson(engineHandle))
    }

    override suspend fun setAutoMixMode(mode: String): Boolean = withContext(controlDispatcher) {
        require(mode in setOf("off", "natural", "dj")) { "invalid_auto_mix_mode" }
        if (engineHandle == 0L) return@withContext mode == "off"
        // Rejected optional preparation must not turn ordinary playback into an error.
        val result = jni.nativeSetAutoMixMode(engineHandle, mode)
        if (result != 0) {
            val error = json.parseToJsonElement(jni.nativeGetLastErrorJson(engineHandle)).jsonObject
            throw java.io.IOException(error["message"]?.jsonPrimitive?.contentOrNull ?: "AutoMix 模式未被接受")
        }
        nativeSnapshot()?.let { cachedSnapshot = it }
        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
        true
    }
    private fun autoMixRequest(requestJson: String): String {
        val request = json.parseToJsonElement(requestJson).jsonObject.toMutableMap()
        for (key in listOf("currentSource", "nextSource")) {
            val source = request[key]?.jsonPrimitive?.contentOrNull ?: continue
            request[key] = JsonPrimitive(autoMixSource(source))
        }
        return JsonObject(request).toString()
    }
    private fun autoMixSource(source: String): String = nativeSource(source,
        queuedTracks.firstOrNull { CueSource.audio(it.source ?: it.id) == source })
    override suspend fun selectAutoMix(requestJson: String): String = withContext(controlDispatcher) {
        if (engineHandle == 0L) """{"ok":false,"reason":"analysis_service_unavailable"}"""
        else jni.nativeSelectAutoMix(engineHandle, autoMixRequest(requestJson))
    }
    override suspend fun prepareAutoMix(requestJson: String): Boolean = withContext(controlDispatcher) {
        engineHandle != 0L && jni.nativePrepareAutoMix(engineHandle, autoMixRequest(requestJson)) == 0
    }
    override suspend fun submitAutoMix(planId: Long): Boolean = withContext(controlDispatcher) {
        engineHandle != 0L && jni.nativeSubmitAutoMix(engineHandle, planId) == 0
    }
    override suspend fun cancelAutoMix(): Boolean = withContext(controlDispatcher) {
        engineHandle == 0L || jni.nativeCancelAutoMix(engineHandle) == 0
    }
    override suspend fun identifyAutoMixSource(source: String, requestId: String): String = autoMixWorker.execute(requestId) { token ->
        check(!closed.get() && engineHandle != 0L) { "analysis_service_unavailable" }
        jni.nativeIdentifyAutoMixSource(engineHandle, autoMixSource(source), token)
    }
    override suspend fun analyzeAutoMix(source: String, optionsJson: String, requestId: String): String = autoMixWorker.execute(requestId) { token ->
        check(!closed.get() && engineHandle != 0L) { "analysis_service_unavailable" }
        val context = appContext ?: throw java.io.IOException("public_assets_unavailable")
        val options = json.parseToJsonElement(optionsJson).jsonObject.toMutableMap()
        options["assetDirectory"] = JsonPrimitive(AutoMixAssets.directory(context))
        jni.nativeAnalyzeAutoMix(engineHandle, autoMixSource(source), JsonObject(options).toString(), token)
    }
    override fun cancelAutoMixAnalysis(requestId: String) { autoMixWorker.cancel(requestId) }
    override suspend fun readAutoMixCache(): String? = autoMixWorker.execute("cache-read") {
        val file = appContext?.let { File(it.cacheDir, "automix-windows.json") } ?: return@execute null
        if (!file.isFile || file.length() > 16 * 1024 * 1024) null else file.readText()
    }
    override suspend fun writeAutoMixCache(text: String?) { autoMixWorker.execute("cache-write") {
        val context = appContext ?: return@execute
        val file = android.util.AtomicFile(File(context.cacheDir, "automix-windows.json"))
        if (text == null) file.delete() else {
            val bytes = text.toByteArray(Charsets.UTF_8)
            require(bytes.size <= 16 * 1024 * 1024) { "AutoMix cache budget exceeded" }
            val stream = file.startWrite()
            try { stream.write(bytes); file.finishWrite(stream) }
            catch (error: Throwable) { file.failWrite(stream); throw error }
        }
    } }

    /** Route capabilities are live host facts, never saved into an EQ scene or session. */
    suspend fun refreshOutputCapabilities() = withContext(controlDispatcher) {
        val config = lastAppliedConfig ?: return@withContext
        val output = try { nativeOutputConfig(config, declaredSampleRates(config.dsp.outputDeviceId)) }
        catch (error: IllegalArgumentException) {
            // A new route cannot silently drop a saved constraint. Keep its clock
            // paused and give the user a way to repair the set in audio settings.
            if (nativeSourceLoaded && jni.isNativeLibraryLoaded && engineHandle != 0L) {
                requireNativeSuccess(jni.nativeSetPaused(engineHandle, true))
                nativeSnapshot()?.let { cachedSnapshot = it }
                broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
            }
            val message = error.message ?: "当前设备不支持允许的采样率，请调整音频设置"
            broadcastEvent(AudioEvent.EngineError("PCM_SAMPLE_RATE_UNAVAILABLE", message, true))
            throw java.io.IOException(message, error)
        }
        if (output != lastOutputConfigJson && jni.isNativeLibraryLoaded && engineHandle != 0L) {
            requireNativeSuccess(jni.nativeSetOutputConfig(engineHandle, output))
            lastOutputConfigJson = output
            nativeSnapshot()?.let { cachedSnapshot = it }
            broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
        }
    }

    suspend fun setVisualizationDemand(enabled: Boolean) = withContext(controlDispatcher) {
        if (engineHandle != 0L) jni.nativeSetVisualizationDemand(engineHandle, enabled)
        Unit
    }

    suspend fun getVisualization(): JsonObject = withContext(controlDispatcher) {
        if (engineHandle == 0L) JsonObject(emptyMap()) else json.parseToJsonElement(
            jni.nativeGetVisualizationDataJson(engineHandle,
                AUDIO_MONITOR_VISUALIZATION_OPTIONS)
        ).jsonObject
    }

    override suspend fun next() = withContext(controlDispatcher) {
        if (queuedTracks.isEmpty()) return@withContext
        val nextIdx = (cachedSnapshot.queueIndex + 1) % queuedTracks.size
        selectQueueIndex(nextIdx)
    }

    override suspend fun previous() = withContext(controlDispatcher) {
        if (queuedTracks.isEmpty()) return@withContext
        val prevIdx = if (cachedSnapshot.queueIndex - 1 < 0) {
            queuedTracks.lastIndex
        } else {
            cachedSnapshot.queueIndex - 1
        }
        selectQueueIndex(prevIdx)
    }

    override suspend fun getSnapshot(): AudioSnapshot = withContext(controlDispatcher) {
        val handle = engineHandle
        if (nativeSourceLoaded && platformMediaPlayer == null && jni.isNativeLibraryLoaded && handle != 0L && cachedSnapshot.state != "error") {
            val rawJson = runCatching { jni.nativeGetPlaybackInfoJson(handle) }.getOrNull()
            if (!rawJson.isNullOrBlank() && rawJson != "{}") {
                parsePlaybackInfoSnapshot(rawJson)?.let { parsed ->
                    cachedSnapshot = parsed
                }
            }
        }
        runCatching {
            platformMediaPlayer?.let { mp ->
                cachedSnapshot = cachedSnapshot.copy(
                    state = if (mp.isPlaying) "playing" else cachedSnapshot.state,
                    positionMs = mp.currentPosition.toLong().coerceAtLeast(0L),
                    durationMs = mp.duration.toLong().coerceAtLeast(0L),
                    outputBackend = "Android MediaPlayer", actualSampleRate = null,
                    actualBitDepth = null, outputPerfect = false
                )
            }
        }
        cachedSnapshot.copy(queueGeneration = queueGeneration)
    }

    override fun subscribe(listener: (AudioEvent) -> Unit): CancelHandle {
        listeners.add(listener)
        return CancelHandle {
            listeners.remove(listener)
        }
    }

    private fun startOrResumePlatformMediaPlayer(
        context: Context,
        track: CoreTrackView?,
        rawUri: String,
        playablePath: String,
        startTimeSeconds: Double?
    ): Pair<Long, Long>? = runCatching {
        // MediaPlayer cannot stop at a CUE song's end; playing the whole file instead would be wrong.
        if (track?.cueRange != null || track?.source?.let { CueSource.decode(it).second } != null) {
            throw java.io.IOException("这个版本没有原生音频引擎，无法播放 CUE 分轨")
        }
        if (SacdTrackSource.decode(rawUri) != null) {
            throw java.io.IOException("这个版本没有原生音频引擎，无法播放 SACD 音轨")
        }
        val sourceKey = "${track?.id ?: rawUri}|$playablePath"
        val existing = platformMediaPlayer
        if (existing != null && loadedMediaSourceKey == sourceKey) {
            if (startTimeSeconds != null) {
                existing.seekTo((startTimeSeconds * 1000.0).toInt().coerceAtLeast(0))
            }
            val vol = gain.effective.toFloat()
            existing.setVolume(vol, vol)
            if (!existing.isPlaying) {
                existing.start()
            }
            return@runCatching Pair(
                existing.currentPosition.toLong().coerceAtLeast(0L),
                existing.duration.toLong().coerceAtLeast(0L)
            )
        }

        releasePlatformMediaPlayer()

        val mp = MediaPlayer()
        mp.setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        )

        val configured = configureMediaPlayerDataSource(context, mp, track, rawUri, playablePath)
        if (!configured) {
            mp.release()
            return@runCatching null
        }

        try { mp.prepare() } catch (error: Throwable) { mp.release(); platformDataSource?.close(); platformDataSource = null; throw error }
        val startMs = startTimeSeconds?.let { (it * 1000.0).toInt().coerceAtLeast(0) }
            ?: cachedSnapshot.positionMs.toInt().coerceAtLeast(0)
        if (startMs > 0 && startMs < mp.duration) {
            mp.seekTo(startMs)
        }
        val vol = gain.effective.toFloat()
        mp.setVolume(vol, vol)

        mp.setOnCompletionListener {
            if (platformMediaPlayer === mp) nonRtEventQueue.trySend(RawNativeEvent("end-file", """{"reason":"eof"}"""))
        }
        mp.setOnErrorListener { _, _, _ ->
            controlScope.launch {
                if (platformMediaPlayer !== mp) return@launch
                val message = "音频读取中断，请检查电脑连接后重试"
                cachedSnapshot = cachedSnapshot.withoutOutputFacts().copy(state = "error", errorMessage = message)
                stopProgressTicker()
                releasePlatformMediaPlayer()
                broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
                broadcastEvent(AudioEvent.EngineError("SOURCE_UNAVAILABLE", message, true))
            }
            true
        }

        platformMediaPlayer = mp
        loadedMediaSourceKey = sourceKey

        // Bind hardware Equalizer to MediaPlayer's audioSessionId
        runCatching {
            val eq = Equalizer(0, mp.audioSessionId)
            platformEqualizer = eq
            val dspObj = runCatching { json.parseToJsonElement(lastDspConfigJson) as? JsonObject }.getOrNull()
            applyDspConfigToPlatformEqualizer(dspObj)
        }

        mp.start()
        Pair(mp.currentPosition.toLong().coerceAtLeast(0L), mp.duration.toLong().coerceAtLeast(0L))
    }.onFailure { platformPreparationError = it }.getOrNull()

    private fun configureMediaPlayerDataSource(
        context: Context,
        mp: MediaPlayer,
        track: CoreTrackView?,
        rawUri: String,
        playablePath: String
    ): Boolean {
        if (rawUri.startsWith(DesktopMediaReference.PREFIX)) {
            val source = desktopStream?.invoke(rawUri) ?: throw java.io.IOException("电脑串流尚未连接")
            platformDataSource = source
            mp.setDataSource(source)
            return true
        }
        // 1. Try resolved local or /proc/self/fd/<fd> path
        if (playablePath.startsWith("/")) {
            val f = File(playablePath)
            if (f.exists() && f.canRead()) {
                val ok = runCatching {
                    mp.setDataSource(playablePath)
                    true
                }.getOrDefault(false)
                if (ok) return true
            }
        }

        // 2. Try Android content:// URI directly via ContentResolver
        if (rawUri.startsWith("content://", ignoreCase = true)) {
            val ok = runCatching {
                mp.setDataSource(context, Uri.parse(rawUri))
                true
            }.getOrDefault(false)
            if (ok) return true
        }

        // 3. Fallback to synthesized real harmonic stereo WAV for built-in demo tracks
        val demoId = track?.id ?: return false
        if (demoId !in setOf("track-twilight-overture", "track-nocturne-in-cobalt", "track-solstice-drift")) return false
        return runCatching {
            val wavFile = DemoAudioSynthesizer.ensureDemoWavFile(context, demoId)
            mp.setDataSource(wavFile.absolutePath)
            true
        }.getOrDefault(false)
    }

    private fun applyDspConfigToPlatformEqualizer(dspObj: JsonObject?) {
        val eq = platformEqualizer ?: return
        if (dspObj == null) {
            runCatching { eq.enabled = false }
            return
        }
        runCatching {
            val enabled = dspObj["enabled"]?.jsonPrimitive?.contentOrNull?.toBooleanStrictOrNull() ?: false
            val preampDb = dspObj["preampDb"]?.jsonPrimitive?.doubleOrNull ?: 0.0
            val bandsDb = dspObj["bandsDb"]?.jsonArray?.mapNotNull { it.jsonPrimitive.doubleOrNull }.orEmpty()
            eq.enabled = enabled
            if (enabled && bandsDb.isNotEmpty()) {
                val numBands = eq.numberOfBands.toInt()
                val range = eq.bandLevelRange
                val minMb = range.getOrElse(0) { -1200 }.toInt()
                val maxMb = range.getOrElse(1) { 1200 }.toInt()
                for (bandIdx in 0 until numBands) {
                    val mappedIdx = ((bandIdx.toDouble() / numBands.coerceAtLeast(1)) * bandsDb.size)
                        .toInt()
                        .coerceIn(0, bandsDb.lastIndex)
                    val totalDb = (bandsDb[mappedIdx] + preampDb).coerceIn(-12.0, 12.0)
                    val targetMb = (totalDb * 100.0).roundToInt().coerceIn(minMb, maxMb).toShort()
                    eq.setBandLevel(bandIdx.toShort(), targetMb)
                }
            }
        }
    }

    private fun ensureProgressTickerRunning() {
        if (appContext == null) return
        if (progressTickerJob?.isActive == true) return
        progressTickerJob = controlScope.launch {
            while (isActive && cachedSnapshot.state == "playing") {
                delay(250L)
                if (cachedSnapshot.state != "playing") break
                val mp = platformMediaPlayer
                if (mp != null) {
                    val isPlaying = runCatching { mp.isPlaying }.getOrDefault(false)
                    if (isPlaying) {
                        val posMs = runCatching { mp.currentPosition.toLong() }.getOrDefault(cachedSnapshot.positionMs)
                        val durMs = runCatching { mp.duration.toLong() }.getOrDefault(cachedSnapshot.durationMs ?: 0L)
                        cachedSnapshot = cachedSnapshot.copy(
                            positionMs = posMs.coerceAtLeast(0L),
                            durationMs = if (durMs > 0L) durMs else cachedSnapshot.durationMs
                        )
                        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
                    }
                }
            }
        }
    }

    private fun stopProgressTicker() {
        progressTickerJob?.cancel()
        progressTickerJob = null
    }

    private fun releasePlatformMediaPlayer() {
        loadedMediaSourceKey = null
        platformDataSource?.close()
        platformDataSource = null
        runCatching {
            platformEqualizer?.release()
        }
        platformEqualizer = null
        runCatching {
            platformMediaPlayer?.stop()
        }
        runCatching {
            platformMediaPlayer?.release()
        }
        platformMediaPlayer = null
    }

    private fun processNativeEventOnControlThread(raw: RawNativeEvent) {
        // Clear before reading so a notification arriving during the read schedules another.
        if (raw.refreshesSnapshot) nativeSnapshotRefreshPending.set(false)
        if (raw.fromNative && platformMediaPlayer != null) return
        when (raw.eventType) {
            "safety-brake" -> {
                if (isOpenSlEsRouteActive) stopOpenSlBridge()
                if (nativeSourceLoaded) nativeSnapshot()?.let { cachedSnapshot = it }
                broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
            }
            "property-change", "playback-info", "start-file", "queue-change", "config-applied" -> {
                if (raw.fromNative && !nativeSourceLoaded) return
                // The inactive native backend must not overwrite the platform player's clock/state.
                if (platformMediaPlayer != null) return
                nativeSnapshot()?.let { parsed ->
                    if (cachedSnapshot.state == "error" && parsed.state == "idle") return
                    cachedSnapshot = parsed
                    broadcastEvent(AudioEvent.SnapshotUpdated(parsed))
                }
            }
            "end-file" -> {
                val obj = runCatching {
                    json.parseToJsonElement(raw.payloadJson) as? JsonObject
                }.getOrNull()
                val reason = obj?.get("reason")?.jsonPrimitive?.contentOrNull ?: "eof"
                if (reason == "eof") {
                    if (!raw.fromNative && platformMediaPlayer != null) {
                        // MediaPlayer stays "playing"-shaped after completion; the Core must see an
                        // ended engine when it re-reads the snapshot for this track end.
                        stopProgressTicker()
                        cachedSnapshot = cachedSnapshot.copy(
                            state = "ended",
                            positionMs = cachedSnapshot.durationMs ?: cachedSnapshot.positionMs
                        )
                        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
                    }
                    broadcastEvent(AudioEvent.TrackEnded(cachedSnapshot.queueIndex, reason))
                }
            }
            "error" -> {
                if (raw.fromNative && !nativePlaybackEventsEnabled) return
                val obj = runCatching {
                    json.parseToJsonElement(raw.payloadJson) as? JsonObject
                }.getOrNull()
                // Rejected graph edits leave the live graph and playback intact. The command
                // response reports the error; it must not turn a playing track into an error.
                val context = obj?.get("context")?.jsonPrimitive?.contentOrNull.orEmpty()
                if (context in setOf("dsp-state", "dsp-config", "output-config") || context.contains("auto-mix")) return
                val code = obj?.get("code")?.jsonPrimitive?.contentOrNull ?: "TAE_INTERNAL_ERROR"
                val message = inputFailure(obj, currentInputSource())?.message
                    ?: obj?.get("message")?.jsonPrimitive?.contentOrNull ?: "Audio engine error"
                // A successful platform fallback supersedes the native decoder's availability error.
                // If fallback setup failed, keep reporting the native failure to the caller.
                if (platformMediaPlayer != null && code == "TAE_RESULT_BACKEND_UNAVAILABLE") return
                val usbPaused = obj?.get("context")?.jsonPrimitive?.contentOrNull in setOf("usb-pcm", "usb-direct")
                cachedSnapshot = (if (usbPaused) nativeSnapshot() ?: cachedSnapshot else cachedSnapshot)
                    .withoutOutputFacts().copy(state = if (usbPaused) "paused" else "error", errorMessage = message)
                broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
                broadcastEvent(
                    AudioEvent.EngineError(
                        code = code,
                        message = message,
                        recoverable = true
                    )
                )
            }
        }
    }

    private fun parsePlaybackInfoSnapshot(payloadJson: String): AudioSnapshot? =
        parseNativePlaybackSnapshot(payloadJson, cachedSnapshot, gain.volume, json, openSlEsActive = isOpenSlEsRouteActive) { serial ->
            // Gapless promotion emits start-file, not end-file. Only natural ends advance this serial.
            // Before replacing cachedSnapshot the old cursor still identifies the outgoing occurrence.
            val previous = trackSerial
            trackSerial = serial
            if (serial == previous + 1 && providerQueue != null) {
                queuedTracks.getOrNull(cachedSnapshot.queueIndex)?.let(providerQueue.naturalEnd)
            }
        }

    private fun broadcastEvent(raw: AudioEvent) {
        val event = if (raw is AudioEvent.SnapshotUpdated) {
            val snapshot = raw.snapshot.copy(queueGeneration = queueGeneration)
            if (snapshot == lastBroadcastSnapshot) return
            lastBroadcastSnapshot = snapshot
            AudioEvent.SnapshotUpdated(snapshot)
        } else raw
        for (listener in listeners) {
            runCatching { listener(event) }
        }
    }

    private fun nativeSource(source: String, track: CoreTrackView?): String =
        if (appContext != null && track?.id in setOf("track-twilight-overture", "track-nocturne-in-cobalt", "track-solstice-drift"))
            DemoAudioSynthesizer.ensureDemoWavFile(appContext, track!!.id).absolutePath
        else if (source.startsWith("provider://") && providerQueue != null && track?.queueEntryId != null)
            source + QUEUE_SUFFIX + track.queueEntryId
        else if (source.startsWith("file://")) Uri.parse(source).path ?: source else source

    private fun nativeSnapshot(): AudioSnapshot? =
        if (engineHandle == 0L) null else runCatching {
            parsePlaybackInfoSnapshot(jni.nativeGetPlaybackInfoJson(engineHandle))
        }.getOrNull()

    private fun requireNativeSuccess(result: Int) {
        if (result == 0) return
        val error = runCatching { json.parseToJsonElement(jni.nativeGetLastErrorJson(engineHandle)).jsonObject }.getOrNull()
        val source = if (error?.get("context")?.jsonPrimitive?.contentOrNull == "seek") currentInputSource() else activeResourceId
        val message = inputFailure(error, source)?.message
            ?: error?.get("message")?.jsonPrimitive?.contentOrNull ?: "原生音频操作失败 ($result)"
        val usbPaused = error?.get("context")?.jsonPrimitive?.contentOrNull in setOf("usb-pcm", "usb-direct")
        if (usbPaused) nativeSourceLoaded = true
        cachedSnapshot = (if (usbPaused) nativeSnapshot() ?: cachedSnapshot else cachedSnapshot)
            .withoutOutputFacts().copy(state = if (usbPaused) "paused" else "error", errorMessage = message)
        broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
        broadcastEvent(AudioEvent.EngineError("NATIVE_AUDIO_$result", message, true))
        throw java.io.IOException(message)
    }

    private fun inputFailure(error: JsonObject?, source: String?): Exception? =
        if (error?.get("context")?.jsonPrimitive?.contentOrNull in setOf("play", "load", "seek", "decode"))
            inputProvider.failure(source) ?: queuedTracks.getOrNull(cachedSnapshot.queueIndex)?.let { track ->
                if (source?.startsWith("provider://") == true) inputProvider.failure(nativeSource(source, track)) else null
            } else null

    private fun currentInputSource(): String? =
        queuedTracks.getOrNull(nativeSnapshot()?.queueIndex ?: cachedSnapshot.queueIndex)
            ?.let { CueSource.audio(it.source ?: it.id) } ?: activeResourceId

    private fun requireNativeAvailable() {
        if (appContext != null && BuildConfig.NATIVE_AUDIO_ENABLED && engineHandle == 0L) {
            val message = "共享音频引擎加载失败，请安装包含对应架构原生库的版本"
            cachedSnapshot = cachedSnapshot.withoutOutputFacts().copy(state = "error", errorMessage = message)
            broadcastEvent(AudioEvent.SnapshotUpdated(cachedSnapshot))
            broadcastEvent(AudioEvent.EngineError("NATIVE_AUDIO_UNAVAILABLE", message, false))
            throw java.io.IOException(message)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            inputProvider.cancelAll()
            stopProgressTicker()
            listeners.clear()
            nonRtEventQueue.close()
            controlScope.cancel()
            // Cleanup follows the in-flight native operation on the same serial executor.
            // cancelAll above unblocks its IO; never destroy a handle still in nativePlay.
            autoMixWorker.close { controlExecutor.execute {
                destroyOpenSlBridge()
                releasePlatformMediaPlayer()
                val handle = engineHandle
                engineHandle = 0L
                if (jni.isNativeLibraryLoaded && handle != 0L) {
                    runCatching {
                        jni.nativeSetEventListener(handle, null)
                        jni.nativeDestroyEngine(handle)
                        usbPcmPolicy?.close()
                    }
                }
                usbDirectHost?.close()
                usbRemovalListeners.clear()
            }; controlExecutor.shutdown() }
        }
    }
}

/**
 * Shared queue format, with legacy fragment sources accepted for saved P1 sessions.
 */
internal fun nativeQueueJson(tracks: List<CoreTrackView>, source: (String, CoreTrackView) -> String): String =
    buildJsonArray {
        tracks.forEachIndexed { index, track ->
            val (audio, legacyRange) = CueSource.decode(track.source ?: track.id)
            val range = track.cueRange ?: legacyRange
            require(range == null || range.isValid) { "CUE 分轨范围无效：${track.id}" }
            require(track.cueRange == null || legacyRange == null || track.cueRange == legacyRange) {
                "CUE 分轨范围与音源不一致：${track.id}"
            }
            add(buildJsonObject {
                put("id", JsonPrimitive(track.id))
                put("queueEntryId", JsonPrimitive(track.queueEntryId ?: "occ-$index"))
                put("source", JsonPrimitive(source(audio, track)))
                put("title", JsonPrimitive(track.title))
                put("artist", JsonPrimitive(track.artist))
                put("album", JsonPrimitive(track.album))
                put("duration", JsonPrimitive(track.duration))
                track.measuredIntegratedLufs?.takeIf { it.isFinite() }?.let { put("measuredIntegratedLufs", JsonPrimitive(it)) }
                track.measuredTruePeakDb?.takeIf { it.isFinite() }?.let { put("measuredTruePeakDb", JsonPrimitive(it)) }
                track.replayGainTrackGainDb?.takeIf { it.isFinite() }?.let { put("replayGainTrackGainDb", JsonPrimitive(it)) }
                track.replayGainAlbumGainDb?.takeIf { it.isFinite() }?.let { put("replayGainAlbumGainDb", JsonPrimitive(it)) }
                track.r128TrackGainDb?.takeIf { it.isFinite() }?.let { put("r128TrackGainDb", JsonPrimitive(it)) }
                track.r128AlbumGainDb?.takeIf { it.isFinite() }?.let { put("r128AlbumGainDb", JsonPrimitive(it)) }
                if (range != null) put("cueRange", buildJsonObject {
                    put("startSeconds", JsonPrimitive(range.startSeconds))
                    put("endSeconds", JsonPrimitive(range.endSeconds))
                    put("pregapSeconds", JsonPrimitive(range.pregapSeconds))
                    put("virtualPregapSeconds", JsonPrimitive(range.virtualPregapSeconds))
                    put("sourcePregapSeconds", JsonPrimitive(range.sourcePregapSeconds))
                })
            })
        }
    }.toString()

internal fun rewriteLoudnessContentUris(
    source: String,
    optionsJson: String,
    json: Json,
    mapContentUri: (String) -> String
): Pair<String, String> {
    val resolvedByUri = LinkedHashMap<String, String>()
    fun resolveUri(value: String): String {
        if (!value.startsWith("content://", ignoreCase = true)) return value
        return resolvedByUri.getOrPut(value) { mapContentUri(value) }
    }
    val mappedSource = resolveUri(source)
    val trimmedOpts = optionsJson.trim()
    if (trimmedOpts.isEmpty() || trimmedOpts == "{}") return mappedSource to optionsJson
    val rootObj = runCatching { json.parseToJsonElement(trimmedOpts) as? JsonObject }.getOrNull()
        ?: return mappedSource to optionsJson
    val segments = rootObj["segments"] as? JsonArray ?: return mappedSource to optionsJson
    val mappedSegments = JsonArray(segments.map { elem ->
        val segObj = elem as? JsonObject ?: return@map elem
        val segSource = segObj["source"]?.jsonPrimitive?.contentOrNull ?: return@map elem
        val mappedSegSource = resolveUri(segSource)
        if (mappedSegSource == segSource) segObj
        else JsonObject(segObj.toMutableMap().apply { put("source", JsonPrimitive(mappedSegSource)) })
    })
    val mappedOptsObj = JsonObject(rootObj.toMutableMap().apply { put("segments", mappedSegments) })
    return mappedSource to mappedOptsObj.toString()
}
