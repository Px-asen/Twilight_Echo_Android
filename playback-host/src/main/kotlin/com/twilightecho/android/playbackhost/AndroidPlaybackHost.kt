package com.twilightecho.android.playbackhost

import android.content.Context
import android.net.Uri
import com.twilightecho.android.adapters.AndroidAudioDeviceAdapter
import com.twilightecho.android.adapters.AndroidClockAdapter
import com.twilightecho.android.adapters.AndroidMusicFolderScanner
import com.twilightecho.android.adapters.HybridLibraryScanner
import com.twilightecho.android.adapters.LibraryScanSummary
import com.twilightecho.android.adapters.LocalPlaylistMatcher
import com.twilightecho.android.adapters.LrcParser
import com.twilightecho.android.adapters.MediaStoreAudioScanner
import com.twilightecho.android.adapters.MusicFolder
import com.twilightecho.android.adapters.AndroidNetworkAdapter
import com.twilightecho.android.adapters.AndroidResourceAccessAdapter
import com.twilightecho.android.adapters.AndroidSessionStoreAdapter
import com.twilightecho.android.adapters.AndroidTrackMetadataProbe
import com.twilightecho.android.adapters.db.LocalLibraryRepository
import com.twilightecho.android.adapters.db.TrackPlayStats
import com.twilightecho.android.adapters.db.TwilightLocalDatabase
import com.twilightecho.android.adapters.tags.BatchCoverUpdateResult
import com.twilightecho.android.adapters.tags.EditableTrackTags
import com.twilightecho.android.adapters.tags.EncodingRepairPreview
import com.twilightecho.android.adapters.tags.LocalTagEditor
import com.twilightecho.android.adapters.tags.TagEditException
import com.twilightecho.android.adapters.tags.TagEditResult
import com.twilightecho.android.adapters.tags.TrackTagPatch
import com.twilightecho.android.coreclient.CoreClient
import com.twilightecho.android.coreclient.copyImpulseResponse
import com.twilightecho.android.coreclient.CoreClientIdentity
import com.twilightecho.android.coreclient.CoreLyricsView
import com.twilightecho.android.coreclient.CoreOperatingMode
import com.twilightecho.android.coreclient.CorePlaylistImportResult
import com.twilightecho.android.coreclient.CoreQueueEdits
import com.twilightecho.android.coreclient.CoreResponseEnvelope
import com.twilightecho.android.coreclient.CoreResult
import com.twilightecho.android.coreclient.CoreSnapshot
import com.twilightecho.android.coreclient.DesktopCertificateMismatchException
import com.twilightecho.android.coreclient.CoreTypedCommand
import com.twilightecho.android.coreclient.CueSource
import com.twilightecho.android.coreclient.DefaultCoreClient
import com.twilightecho.android.coreclient.SacdTrackSource
import com.twilightecho.android.coreclient.TrackInspectionDetails
import com.twilightecho.android.coreclient.RemoteCoreCredentials
import com.twilightecho.android.coreclient.RemoteNetworkCoreTransport
import com.twilightecho.android.coreclient.DesktopCertificatePin
import com.twilightecho.android.coreclient.SwitchableCoreTransport
import com.twilightecho.android.coreclient.DesktopLibraryClient
import com.twilightecho.android.coreclient.RemoteConnectionPhase
import com.twilightecho.android.coreclient.RemoteConnectionState
import com.twilightecho.android.coreclient.CoreRequestEnvelope
import com.twilightecho.android.coreclient.CorePhase
import com.twilightecho.android.coreclient.DesktopCoreDevice
import com.twilightecho.android.coreclient.LibrarySource
import com.twilightecho.android.coreclient.DesktopMediaReference
import com.twilightecho.android.coreclient.DesktopMediaRangeReader
import com.twilightecho.android.coreclient.AuthorizedDesktopMedia
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.coreclient.migrateLocalTrackExclusions
import com.twilightecho.android.coreclient.excludesLocalTrack
import com.twilightecho.android.coreclient.ambiguousLocalExclusions
import com.twilightecho.android.coreclient.DesktopCapabilities
import com.twilightecho.android.coreclient.TrackArtworkPage
import com.twilightecho.android.coreclient.TrackArtworkPreview
import com.twilightecho.android.coreclient.PlayMode
import com.twilightecho.android.coreclient.EntityMetadataDetail
import com.twilightecho.android.coreclient.OutputPresetCoordinator
import com.twilightecho.android.nativeintegration.NativeAudioEngineAdapter
import com.twilightecho.android.nativeintegration.DesktopStreamDataSource
import com.twilightecho.android.nativeintegration.ProviderStreamDataSource
import com.twilightecho.android.nativeintegration.ProviderQueuePlayback
import com.twilightecho.android.playbackhost.smb.SmbMusicProvider
import com.twilightecho.android.plugins.ProviderMediaHandle
import com.twilightecho.android.plugins.CachedSong
import com.twilightecho.android.plugins.parseProviderSource
import com.twilightecho.android.runtimehost.CoreHostPorts
import com.twilightecho.android.runtimehost.CoreRuntimeThreadDispatcher
import com.twilightecho.android.runtimehost.QuickJsRuntimeHost
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import java.util.UUID
import java.io.Closeable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.channels.Channel

/**
 * Singleton Android Playback Host (Architecture Plan Sections 5.4, 11.4, 11.6 + Phase 2).
 *
 * Owns the process-wide instances of:
 * - `CoreRuntimeThreadDispatcher` + `QuickJsRuntimeHost` (Music Core JS runtime)
 * - `NativeAudioEngineAdapter` (C++ Audio Core via JNI)
 * - `AndroidSessionStoreAdapter` (Atomic CAS session store)
 * - `AndroidResourceAccessAdapter` (SAF URI permission-aware resource access)
 * - `AndroidMusicFolderScanner` (User-selected SAF music folder scanner)
 * - `AudioFocusCoordinator` (System AudioFocus & `ACTION_AUDIO_BECOMING_NOISY`)
 *
 * Implements Section 5.4 **Platform Safety Brake**:
 * When `AUDIOFOCUS_LOSS`, `AUDIOFOCUS_LOSS_TRANSIENT`, or `ACTION_AUDIO_BECOMING_NOISY` occurs,
 * `AndroidPlaybackHost` immediately invokes `nativeAudioEngine.emergencyBrakePause()` so audio
 * stops without waiting for a round-trip through the JS queue, and then dispatches
 * `CoreTypedCommand.PlatformInterruption` to keep Music Core authoritative state synchronized.
 */
class AndroidPlaybackHost private constructor(
    context: Context
) : Closeable {

    private val appContext: Context = context.applicationContext
    private val hostScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val started = AtomicBoolean(false)
    private val startup = CompletableDeferred<Unit>()
    private val closed = AtomicBoolean(false)
    private val userPlaybackRevision = AtomicLong(0)
    // While Music Core applies a platform interruption, its engine pause is not the user's.
    private val platformPauses = AtomicInteger(0)
    private val focusActions = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init { hostScope.launch { for (action in focusActions) action() } }

    val runtimeDispatcher = CoreRuntimeThreadDispatcher()
    val clockAdapter = AndroidClockAdapter(CoroutineScope(SupervisorJob() + runtimeDispatcher.dispatcher))
    val sessionStoreAdapter = AndroidSessionStoreAdapter(
        storageDirectory = File(appContext.filesDir, "twilight_core_state"),
        recoveryBackup = if (StartupRecovery.safeStart) File(appContext.noBackupFilesDir, "before-recovery.json") else null
    )
    val resourceAccessAdapter = AndroidResourceAccessAdapter(appContext)
    private val nativeMetadataReader = com.twilightecho.android.nativeintegration.NativeAudioMetadataReader(appContext)
    private val musicFolderScanner = AndroidMusicFolderScanner(appContext, nativeMetadataReader::read)
    private val trackMetadataProbe = AndroidTrackMetadataProbe(appContext, nativeMetadataReader::read)
    private val localDatabase = TwilightLocalDatabase.create(appContext)
    val localLibrary = LocalLibraryRepository(localDatabase)
    val mediaStoreScanner = MediaStoreAudioScanner(appContext)
    val tagEditor = LocalTagEditor(appContext)
    private val mutableLocalTracksFlow = MutableStateFlow<List<CoreTrackView>>(emptyList())
    val localTracksFlow: StateFlow<List<CoreTrackView>> = mutableLocalTracksFlow.asStateFlow()
    private val localLibraryMutex = Mutex()
    private val mutableMusicFolders = MutableStateFlow(musicFolderScanner.folders())
    /** The music folders the user picked, oldest first. */
    val musicFolders: StateFlow<List<MusicFolder>> = mutableMusicFolders.asStateFlow()
    val networkAdapter = AndroidNetworkAdapter()
    val userPreferences = UserPreferencesStore(appContext)
    private fun authorizeMobileNetwork(download: Boolean) {
        val connectivity = appContext.getSystemService(android.net.ConnectivityManager::class.java)
        val policy = userPreferences.state.value.mobileNetwork
        check(!connectivity.isActiveNetworkMetered || if (download) policy.allowMeteredDownloads else policy.allowMeteredStreaming) {
            if (download) "已暂停：等待非计费网络，或在离线音乐中允许计费网络下载" else "计费网络串流已关闭，可在离线音乐中调整"
        }
    }
    val personalArtworkImporter = PersonalArtworkImporter(appContext.contentResolver)
    val plugins = com.twilightecho.android.plugins.AndroidPluginRepository(appContext, disableOnStartup = StartupRecovery.safeStart,
        initialCacheLimit = userPreferences.state.value.streamingCacheLimitBytes)
    private val onlineCache = OnlineCacheCoordinator(appContext, plugins, hostScope)
    val smbProvider = SmbMusicProvider(File(appContext.filesDir, "twilight_core_state"))
    private val externalAudioHelper = ExternalAudioHelper(appContext, trackMetadataProbe, nativeMetadataReader::read)
    private fun openProviderDownloadHandle(source: String, authorize: () -> Unit): ProviderMediaHandle {
        if (source.startsWith("provider://smb/")) {
            return smbProvider.openDownloadReader(source, streamingCache = plugins.streamingCache, authorize = authorize)
        }
        if (source.startsWith("provider://ncm/")) {
            val fallbackTrack = NcmFallbackUri.parse(source)
            val directSongId = NcmFallbackUri.directSongId(source)
            require(fallbackTrack != null || directSongId != null) { "音源引用无效" }
            val quality = userPreferences.state.value.ncmQuality
            val trackKey = directSongId?.let { "provider://ncm/$it" } ?: NcmFallbackUri.cacheKey(fallbackTrack!!)
            return plugins.openNcmDownloadReader(
                resolveUrl = { force ->
                    kotlinx.coroutines.runBlocking {
                        val songId = directSongId ?: resolveNcmFallbackMatch(fallbackTrack!!)?.ncmSongId
                            ?: throw java.io.IOException("网易云上没有找到「${fallbackTrack!!.title}」")
                        val result = plugins.call(
                            NCM_PROVIDER_PLUGIN,
                            "getPlaybackUrl",
                            ncmPlaybackArguments(songId, quality, force)
                        )
                        result.jsonPrimitive.content.let { if (it.startsWith("http://")) "https://" + it.removePrefix("http://") else it }
                    }
                },
                trackKey = trackKey,
                qualityKey = quality.wireValue,
                authorize = authorize
            )
        }
        return plugins.openDownloadReader(source, authorize = authorize)
    }
    val offlineDownloads = OfflineDownloads(
        root = File(appContext.filesDir, "offline-music"),
        opener = OfflineDownloadOpener { source ->
            when (source) {
                is DownloadableMediaSource.Desktop -> {
                    val reader = DesktopMediaRangeReader(source.reference, ::resolveDesktopMedia) { authorizeMobileNetwork(true) }
                    object : OfflineDownloadReader {
                        override fun size() = reader.size()
                        override fun version() = reader.sourceVersion()
                        override fun readAt(position: Long, data: ByteArray) = reader.readAt(position, data, 0, data.size)
                        override fun close() = reader.close()
                    }
                }
                is DownloadableMediaSource.Provider -> {
                    val handle = openProviderDownloadHandle(source.source) { authorizeMobileNetwork(true) }
                    object : OfflineDownloadReader {
                        override fun size() = handle.size()
                        override fun version() = handle.sourceVersion() ?: "v1"
                        override fun readAt(position: Long, data: ByteArray) = handle.readAt(position, data, 0, data.size)
                        override fun close() = handle.close()
                    }
                }
            }
        },
        quota = { userPreferences.state.value.mobileNetwork.offlineQuotaBytes },
        authorize = { authorizeMobileNetwork(true) }
    )
    val audioDeviceAdapter = AndroidAudioDeviceAdapter(
        context = appContext,
        onPhysicalDisconnectBrake = {
            handlePlatformInterruption(PlatformInterruptionReason.AUDIO_BECOMING_NOISY)
        },
        ownsUsbOutput = { nativeAudioEngine.isUsbDirectOutputSelected }
    )
    private val mutableOutputRoute = MutableStateFlow(com.twilightecho.android.runtimehost.AudioDeviceRouteInfo())
    /** The output the phone's own playback goes to; the default route while it plays nothing. */
    val outputRoute: StateFlow<com.twilightecho.android.runtimehost.AudioDeviceRouteInfo> = mutableOutputRoute.asStateFlow()
    private val outputRouteUpdates = audioDeviceAdapter.subscribeRouteChanges { mutableOutputRoute.value = it }
    val nativeAudioEngine: NativeAudioEngineAdapter = NativeAudioEngineAdapter(
        resourceAccess = resourceAccessAdapter,
        appContext = appContext,
        deviceSampleRates = audioDeviceAdapter::sampleRatesForOutput,
        onUserPause = { if (platformPauses.get() == 0) noteUserPlaybackChange() },
        desktopStream = { resourceId ->
            val reference = DesktopMediaReference.parse(resourceId) ?: error("电脑音源引用无效")
            DesktopStreamDataSource(DesktopMediaRangeReader(reference, ::resolveDesktopMedia) { authorizeMobileNetwork(false) })
        },
        providerQueue = ProviderQueuePlayback(naturalEnd = onlineCache::naturalEnd, open = { source, track ->
            when {
                source.startsWith(CachedSong.CACHE_SOURCE_PREFIX) ->
                    ProviderStreamDataSource(plugins.openCachedSong(source.removePrefix(CachedSong.CACHE_SOURCE_PREFIX)))
                source.startsWith("provider://smb/") -> {
                    ProviderStreamDataSource(
                        smbProvider.openStream(
                            source = source,
                            streamingCache = plugins.streamingCache,
                            authorize = { authorizeMobileNetwork(false) }
                        )
                    )
                }
                source.startsWith("provider://ncm/") -> {
                    val fallbackTrack = NcmFallbackUri.parse(source)
                    val directSongId = NcmFallbackUri.directSongId(source)
                    require(fallbackTrack != null || directSongId != null) { "音源引用无效" }
                    val quality = userPreferences.state.value.ncmQuality
                    val trackKey = directSongId?.let { "provider://ncm/$it" } ?: NcmFallbackUri.cacheKey(fallbackTrack!!)
                    ProviderStreamDataSource(
                        plugins.openNcmStream(
                            resolveUrl = { force ->
                                kotlinx.coroutines.runBlocking {
                                    val songId = directSongId ?: resolveNcmFallbackMatch(fallbackTrack!!)?.ncmSongId
                                        ?: throw java.io.IOException("网易云上没有找到「${fallbackTrack!!.title}」")
                                    val result = plugins.call(
                                        NCM_PROVIDER_PLUGIN,
                                        "getPlaybackUrl",
                                        ncmPlaybackArguments(songId, quality, force)
                                    )
                                    result.jsonPrimitive.content.let { if (it.startsWith("http://")) "https://" + it.removePrefix("http://") else it }
                                }
                            },
                            trackKey = trackKey,
                            qualityKey = quality.wireValue,
                            online = onlineCache.open(source, trackKey, quality.wireValue, track),
                            authorize = { authorizeMobileNetwork(false) }
                        )
                    )
                }
                else -> {
                    ProviderStreamDataSource(
                        plugins.openStream(source, onlineCache.open(source, source.substringBefore('?'), "default", track)) {
                            authorizeMobileNetwork(false)
                        }
                    )
                }
            }
        })
    )

    private val hostPorts = CoreHostPorts(
        clock = clockAdapter,
        scheduler = clockAdapter,
        sessionStore = sessionStoreAdapter,
        resourceAccess = resourceAccessAdapter,
        audioEngine = nativeAudioEngine,
        networkClient = networkAdapter,
        audioDevice = audioDeviceAdapter
    )

    private val outputRouteSubscription = nativeAudioEngine.subscribe { event ->
        if (event is com.twilightecho.android.runtimehost.AudioEvent.SnapshotUpdated) {
            audioDeviceAdapter.reportPlaybackOutput(event.snapshot)
        }
    }

    val runtimeHost = QuickJsRuntimeHost(
        appContext = appContext,
        ports = hostPorts,
        runtimeDispatcher = runtimeDispatcher,
        // Music Core may already be paused by an interruption, so a user pause can reach no engine
        // port; the request itself is what cancels a pending focus resume.
        onRequest = { request ->
            if (request.kind == "command" && request.name in USER_STOP_COMMANDS) noteUserPlaybackChange()
        }
    )

    val switchableTransport = SwitchableCoreTransport(
        localTransport = runtimeHost,
        scope = hostScope
    )

    private val activeRemoteTransport = AtomicReference<RemoteNetworkCoreTransport?>(null)
    private class DesktopConnection(val transport: RemoteNetworkCoreTransport, val client: CoreClient,
        val library: DesktopLibraryClient, val source: LibrarySource.Desktop, val capabilities: DesktopCapabilities?) {
        /** The desktop is asked for its streaming sign-in at most once per connection. */
        val sessionQueried = AtomicBoolean(false)
    }
    private val connections = java.util.concurrent.ConcurrentHashMap<String, DesktopConnection>()
    private val pinnedMediaVersions = java.util.concurrent.ConcurrentHashMap<String, String>()
    val libraryTransport = SwitchableCoreTransport(localTransport = runtimeHost, scope = hostScope)
    val libraryCoreClient: CoreClient = DefaultCoreClient(CoreClientIdentity.androidPrimaryClient("android-library"), libraryTransport, hostScope)
    private val mutableLibrarySource = MutableStateFlow<LibrarySource>(LibrarySource.Phone)
    val librarySource = mutableLibrarySource.asStateFlow()
    private val connectionMutex = Mutex()
    private var connectionJob: Job? = null
    private val mutableRemoteConnection = MutableStateFlow(RemoteConnectionState(RemoteConnectionPhase.CLOSED))
    val remoteConnection = mutableRemoteConnection.asStateFlow()

    /**
     * Current Roon-style operating mode ([CoreOperatingMode.StandaloneLocal] vs [CoreOperatingMode.RemoteDesktopCore]).
     */
    val operatingMode: StateFlow<CoreOperatingMode> = switchableTransport.activeMode
    val desktopDiscovery = DesktopCoreDiscovery(appContext)
    private val mutableKnownDesktops = MutableStateFlow<List<DesktopCoreDevice>>(emptyList())
    val knownDesktops = mutableKnownDesktops.asStateFlow()

    // Remembered computer libraries: their songs stay listed (and playable through a fallback) while offline.
    private val trackIndexStore = DesktopTrackIndexStore(File(appContext.filesDir, "twilight_core_state"))
    private val artworkCache = DesktopArtworkCache(File(appContext.filesDir, "twilight_core_state"))
    private val indexMutex = Mutex()
    private val indexLoaded = CompletableDeferred<Unit>()
    private val indexSyncJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val artworkSyncJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    private val desktopWatchers = java.util.concurrent.ConcurrentHashMap<String, Job>()
    @Volatile private var trackArtworkLocations: Map<String, Pair<String, String>> = emptyMap()
    @Volatile private var sourceToRemoteTrackIds: Map<Pair<String, String>, String> = emptyMap()
    private val mutableDesktopLibraries = MutableStateFlow<List<DesktopLibraryIndex>>(emptyList())
    val desktopLibraries: StateFlow<List<DesktopLibraryIndex>> = mutableDesktopLibraries.asStateFlow()
    private val mutableConnectedDesktops = MutableStateFlow<Set<String>>(emptySet())
    /** Server IDs whose connection is currently live; only these can stream to the phone. */
    val connectedDesktops: StateFlow<Set<String>> = mutableConnectedDesktops.asStateFlow()
    private val mutableAdoptedSessions = MutableSharedFlow<String>(extraBufferCapacity = 4)
    /** Emits a computer's name after the phone signed into the streaming account that computer shared. */
    val providerSessionAdopted: SharedFlow<String> = mutableAdoptedSessions.asSharedFlow()
    private val mutablePlaybackNotices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    /** User-facing playback notices emitted by background host policies (e.g. skipping an unmatched offline song). */
    val playbackNotices: SharedFlow<String> = mutablePlaybackNotices.asSharedFlow()

    private class CachedNcmFallback(val match: CoreTrackView?, val recordedAtMs: Long = System.currentTimeMillis())
    private val ncmFallbackLock = Any()
    private val ncmFallbackCache = object : LinkedHashMap<String, CachedNcmFallback>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedNcmFallback>?): Boolean =
            size > MAX_NCM_FALLBACK_CACHE
    }
    private val inFlightNcmFallbacks = HashMap<String, Deferred<CoreTrackView?>>()

    val primaryCoreClient: CoreClient = DefaultCoreClient(
        identity = CoreClientIdentity.androidPrimaryClient(),
        transport = switchableTransport,
        scope = hostScope
    )

    // Keep Android's foreground/lock-screen session attached to audible phone playback even
    // while the UI temporarily controls the computer. An idle phone can still be a remote.
    val systemMediaTransport = SwitchableCoreTransport(localTransport = runtimeHost, scope = hostScope)
    private val mediaRouteMutex = Mutex()
    private var phoneOwnsSystemSession = false

    val mediaSessionCoreClient: CoreClient = DefaultCoreClient(
        identity = CoreClientIdentity.androidSystemMediaClient(),
        transport = systemMediaTransport,
        scope = hostScope
    )

    // Device scanning and platform interruptions always belong to the phone, never the selected desktop.
    private val localCoreClient: CoreClient = DefaultCoreClient(
        identity = CoreClientIdentity.androidPrimaryClient("android-local-host"),
        transport = runtimeHost, scope = hostScope
    )
    private val replayGainScanner = ReplayGainScanner(
        repository = localLibrary,
        analyzeLoudness = nativeAudioEngine::analyzeLoudness,
        scope = hostScope
    ) {
        localLibraryMutex.withLock {
            refreshLocalCoreLibraryLocked()
        }
    }
    val replayGainScanProgress: StateFlow<ReplayGainScanProgress> = replayGainScanner.progress
    private val playStatsTracker = LocalPlayStatsTracker(localLibrary, hostScope)
    val localPlayStats: StateFlow<Map<String, TrackPlayStats>> = playStatsTracker.playStats
    val recentlyPlayedTracks: StateFlow<List<CoreTrackView>> = playStatsTracker.recentlyPlayedTracks
    val mostPlayedTracks: StateFlow<List<CoreTrackView>> = playStatsTracker.mostPlayedTracks
    val topRatedTracks: StateFlow<List<CoreTrackView>> = playStatsTracker.topRatedTracks
    val sleepTimer = SleepTimerCoordinator(appContext, runtimeHost, localCoreClient, hostScope) { mutablePlaybackNotices.tryEmit(it) }

    val desktopLibrary = DesktopLibraryClient(libraryTransport) {
        libraryCoreClient.snapshot.value?.epoch ?: "epoch-boot"
    }
    val desktopLibraryManagement = com.twilightecho.android.coreclient.DesktopLibraryManagementClient(libraryTransport) {
        libraryCoreClient.snapshot.value?.epoch ?: "epoch-boot"
    }
    val desktopPlugins = com.twilightecho.android.coreclient.DesktopPluginsClient(libraryTransport) {
        libraryCoreClient.snapshot.value?.epoch ?: "epoch-boot"
    }
    val desktopAudio = com.twilightecho.android.coreclient.DesktopAudioClient(switchableTransport) {
        primaryCoreClient.snapshot.value?.epoch ?: "epoch-boot"
    }
    val desktopQueues = com.twilightecho.android.coreclient.DesktopSessionQueueClient(switchableTransport) {
        primaryCoreClient.snapshot.value?.epoch ?: "epoch-boot"
    }
    val desktopDspLibrary = com.twilightecho.android.coreclient.DesktopDspLibraryClient(switchableTransport) {
        primaryCoreClient.snapshot.value?.epoch ?: "epoch-boot"
    }
    val desktopLibraryQueues = com.twilightecho.android.coreclient.DesktopSessionQueueClient(libraryTransport) {
        libraryCoreClient.snapshot.value?.epoch ?: "epoch-boot"
    }
    /** The phone's own library, whichever computer the catalog browser currently reads. */
    val phoneLibraryClient: CoreClient get() = localCoreClient

    /** Serializes EQ/DSP read-modify-write between the UI and output presets. */
    val audioConfigMutex = Mutex()
    /** Presets follow the phone's outputs, so they always edit the phone's own Core. */
    val outputPresets = OutputPresetCoordinator(hostScope, userPreferences.state, userPreferences::update, audioConfigMutex,
        readConfig = { localCoreClient.getEqConfig().getOrThrow() },
        writeConfig = { localCoreClient.setEqConfig(it).getOrThrow() })

    val audioFocusCoordinator = AudioFocusCoordinator(
        context = appContext,
        onInterruption = ::handlePlatformInterruption,
        onFocusRegained = ::handleAudioFocusRegained,
        onDuckVolumeChange = ::handleDuckVolumeChange,
        isPlaying = { nativeAudioEngine.isPlaying }
    )

    fun ensureStarted() {
        if (started.compareAndSet(false, true)) {
            publishKnownDesktops()
            hostScope.launch(Dispatchers.IO) {
                runCatching { artworkCache.loadIndexes() }
                val stored = runCatching { trackIndexStore.loadAll() }.getOrDefault(emptyList())
                indexMutex.withLock {
                    mutableDesktopLibraries.update { current ->
                        (stored.filter { saved -> current.none { it.serverId == saved.serverId } } + current).sortedBy { it.hostLabel }
                    }
                    rebuildArtworkLookup(mutableDesktopLibraries.value)
                }
                prewarmInitialDesktopArtwork(mutableDesktopLibraries.value)
                indexLoaded.complete(Unit)
            }
            hostScope.launch {
                try {
                    runtimeHost.start()
                } catch (error: Exception) {
                    // The runtime host now fails every request with this reason; crashing the
                    // process would only hide it behind a restart loop.
                    android.util.Log.e("TwilightPlaybackHost", "Music Core failed to start", error)
                    startup.completeExceptionally(error)
                    return@launch
                }
                localCoreClient.reconcileState()
                runCatching {
                    localLibraryMutex.withLock {
                        refreshLocalCoreLibraryLocked()
                    }
                }.onFailure { err ->
                    if (err is CancellationException) throw err
                    android.util.Log.w("TwilightPlaybackHost", "Local library hydration failed", err)
                }
                primaryCoreClient.reconcileState()
                mediaSessionCoreClient.reconcileState()
                libraryCoreClient.reconcileState()
                sleepTimer.start()
                playStatsTracker.observe(localCoreClient.snapshot, nativeAudioEngine::subscribe)
                hostScope.launch { runCatching { plugins.initialize() } }
                hostScope.launch { PhoneLyricsResolver(this@AndroidPlaybackHost).observe() }
                plugins.updateStreamingCacheLimit(userPreferences.state.value.streamingCacheLimitBytes)
                startup.complete(Unit)
                hostScope.launch {
                    userPreferences.state
                        .map { it.streamingCacheLimitBytes }
                        .distinctUntilChanged()
                        .collect { limit -> plugins.updateStreamingCacheLimit(limit) }
                }
                audioDeviceAdapter.subscribeRouteChanges { route -> outputPresets.outputChanged { audioDeviceAdapter.outputIdentity(route) } }
                audioDeviceAdapter.subscribeRemovedOutputs(outputPresets::outputsRemoved)
                nativeAudioEngine.subscribeUsbDirectRemovals { device ->
                    outputPresets.outputsRemoved(listOf(com.twilightecho.android.coreclient.OutputDeviceIdentity("usb_dac", device.name)))
                }
                val route = audioDeviceAdapter.getActiveRoute()
                outputPresets.outputChanged { audioDeviceAdapter.outputIdentity(route) }
                outputPresets.start()
                hostScope.launch {
                    outputRoute.collect {
                        try { nativeAudioEngine.refreshOutputCapabilities() }
                        catch (error: Exception) {
                            if (error is kotlinx.coroutines.CancellationException) throw error
                            android.util.Log.e("TwilightPlaybackHost", "PCM output capability update failed", error)
                        }
                    }
                }
                if (!userChoseConnection.get()) autoReconnectJob = hostScope.launch { reconnectLastDesktop() }
            }
            hostScope.launch { localCoreClient.snapshot.collect { refreshSystemMediaRoute() } }
            hostScope.launch { operatingMode.collect { refreshSystemMediaRoute() } }
            hostScope.launch { observeOfflineFallbackAutoSkip() }
            hostScope.launch {
                startup.await()
                offlineDownloads.state.map { data -> data.items.filter { it.status == OfflineDownloadStatus.READY }.map { it.id } }
                    .distinctUntilChanged().collect {
                        try { syncOfflineLibrary() }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (error: Exception) { mutablePlaybackNotices.emit("离线曲库更新失败：${error.message}") }
                    }
            }
        }
    }

    /** Waits for session restoration and client reconciliation, including a media-button cold start. */
    suspend fun awaitStarted() {
        ensureStarted()
        startup.await()
    }

    private suspend fun refreshSystemMediaRoute() = mediaRouteMutex.withLock {
        val state = localCoreClient.snapshot.value?.playback?.state
        if (state in setOf("playing", "loading", "buffering")) phoneOwnsSystemSession = true
        else if (state != "paused") phoneOwnsSystemSession = false
        // A lock-screen pause must retain the same session so its Play button resumes the phone.
        val target = if (phoneOwnsSystemSession) runtimeHost else switchableTransport.currentTransport
        if (systemMediaTransport.currentTransport !== target) {
            systemMediaTransport.switchTo(target, if (target === runtimeHost) CoreOperatingMode.StandaloneLocal else operatingMode.value)
            mediaSessionCoreClient.reconcileState()
        }
    }

    fun createClient(identity: CoreClientIdentity): CoreClient {
        ensureStarted()
        return DefaultCoreClient(
            identity = identity,
            transport = switchableTransport,
            scope = hostScope
        )
    }

    /** IRs become app-owned files so native loading and saved scenes survive SAF grants/restarts. */
    suspend fun importImpulseResponse(uri: String): File = withContext(Dispatchers.IO) {
        appContext.contentResolver.openInputStream(android.net.Uri.parse(uri))?.use { input ->
            copyImpulseResponse(input, File(appContext.filesDir, "dsp-impulses"))
        } ?: error("无法读取脉冲响应文件")
    }

    /**
     * Connects to a PC Desktop Core over LAN (Roon-style Remote Controller mode).
     *
     * 1. Pairs via 6-digit [pin] (or reuses saved token for the same [hostOrUrl]).
     * Selects a library only. Playback target and both queues remain unchanged.
     */
    suspend fun connectDesktopLibrary(
        hostOrUrl: String,
        pin: String? = null,
        expectedServerId: String? = null,
        requestApproval: Boolean = false,
        waitingForApproval: (verificationCode: String) -> Unit = {}
    ): Result<CoreSnapshot> {
        stopAutoReconnect()
        return openDesktop(hostOrUrl, pin, expectedServerId, requestApproval, waitingForApproval, selectLibrary = true).onSuccess {
            (librarySource.value as? LibrarySource.Desktop)?.let { source ->
                rememberSession { it.copy(desktopId = source.serverId, libraryOnDesktop = true) }
            }
        }
    }

    /** Connects a computer; [selectLibrary] also shows its library. Never changes the playback target. */
    private suspend fun openDesktop(
        hostOrUrl: String,
        pin: String?,
        expectedServerId: String?,
        requestApproval: Boolean,
        waitingForApproval: (verificationCode: String) -> Unit,
        selectLibrary: Boolean
    ): Result<CoreSnapshot> = connectionMutex.withLock {
        ensureStarted()
        try {
            val normalizedUrl = RemoteNetworkCoreTransport.normalizeBaseUrl(hostOrUrl)
            val remoteTransport = RemoteNetworkCoreTransport(
                rawBaseUrl = normalizedUrl,
                scope = hostScope
            )

            try {
                val status = remoteTransport.checkStatus().getOrElse { throw desktopTransportFailure(it) }
                check(expectedServerId == null || status.serverId == expectedServerId) { "电脑身份已变化，请重新搜索后连接" }
                check(status.coreBridge && status.coreBridgeVersion == 1) { "电脑端尚未提供兼容的曲库接口，请更新电脑端后重试" }
                checkNotNull(remoteTransport.negotiate(status)) { "手机与电脑的远程协议版本不兼容，请将两端更新到最新版本" }
                check(status.tls) { "电脑端尚未支持加密连接，请更新电脑端后重试" }
                // The status request recorded the certificate this address presents. A paired computer must present
                // the certificate pinned at pairing, whatever address it has now.
                val saved = status.serverId?.let { id -> loadRemoteCredentials().lastOrNull { it.serverId == id } }
                if (saved != null && saved.certificateSha256 != remoteTransport.certificatePin.fingerprint)
                    throw DesktopCertificateMismatchException()
                if (!pin.isNullOrBlank()) {
                    remoteTransport.pairWithPin(pin.trim()).getOrThrow()
                } else {
                    remoteTransport.bearerToken = saved?.bearerToken
                    if (saved == null && status.requiresPairing) {
                        check(requestApproval && status.pairingMode == "approval-v2") { "请更新电脑端以支持一键连接，或使用手动配对" }
                        remoteTransport.pairWithDesktopApproval(android.os.Build.MODEL, waitingForApproval).getOrThrow()
                    }
                }

                // Validate the authenticated snapshot before disturbing the current playback source.
                fun handshakeRequest() = CoreRequestEnvelope(
                    requestId = "handshake-${UUID.randomUUID()}", epoch = "epoch-boot",
                    kind = "query", name = "core.getSnapshot"
                )
                var handshake = remoteTransport.sendRequest(handshakeRequest())
                if (!handshake.ok && handshake.error?.code == com.twilightecho.android.coreclient.CoreErrorCode.FORBIDDEN &&
                    requestApproval && status.pairingMode == "approval-v2") {
                    remoteTransport.bearerToken = null
                    remoteTransport.pairWithDesktopApproval(android.os.Build.MODEL, waitingForApproval).getOrThrow()
                    handshake = remoteTransport.sendRequest(handshakeRequest())
                }
                check(handshake.ok && handshake.value != null) { handshake.error?.message ?: "无法读取电脑状态" }
                val initial = DefaultCoreClient.DefaultJson.decodeFromJsonElement<CoreSnapshot>(handshake.value!!)
                check(initial.phase == CorePhase.READY) { "电脑 Core 尚未就绪，请稍后重试" }

                val desktopClient = DefaultCoreClient(CoreClientIdentity.androidPrimaryClient("android-desktop-reader"), remoteTransport, hostScope)
                desktopClient.reconcileState().getOrNull() ?: error("无法同步电脑状态")
                val library = DesktopLibraryClient(remoteTransport) { desktopClient.snapshot.value?.epoch ?: initial.epoch }
                val info = if (status.capabilities?.queries?.contains("library.info") == true) library.info().getOrThrow() else null
                val serverId = status.serverId ?: error("电脑未提供稳定身份，请更新电脑端")
                val source = LibrarySource.Desktop(serverId, info?.libraryId, normalizedUrl,
                    status.serverName ?: normalizedUrl.removePrefix("http://").removePrefix("https://"))
                val previous = connections[serverId]
                val previousLibraryTransport = libraryTransport.currentTransport
                val previousLibraryMode = libraryTransport.activeMode.value
                val previousSource = librarySource.value
                val previousPlaybackTransport = switchableTransport.currentTransport
                val previousPlaybackMode = operatingMode.value
                val reconciled: CoreSnapshot
                try {
                    if (selectLibrary) {
                        libraryTransport.switchTo(
                            targetTransport = remoteTransport,
                            mode = CoreOperatingMode.RemoteDesktopCore(
                                baseUrl = normalizedUrl,
                                hostLabel = source.hostLabel,
                                connected = true
                            )
                        )
                        mutableLibrarySource.value = source
                    } else if (previous != null && libraryTransport.currentTransport === previous.transport) {
                        // Reconnecting the computer whose library is showing replaces its stale connection there too.
                        libraryTransport.switchTo(remoteTransport, CoreOperatingMode.RemoteDesktopCore(normalizedUrl, source.hostLabel))
                    }
                    if (previous != null && switchableTransport.currentTransport === previous.transport) {
                        switchableTransport.switchTo(remoteTransport, CoreOperatingMode.RemoteDesktopCore(source.baseUrl, source.hostLabel))
                        primaryCoreClient.reconcileState().getOrNull() ?: error("无法同步电脑播放状态")
                    }
                    reconciled = if (selectLibrary) libraryCoreClient.reconcileState().getOrNull() ?: error("无法同步电脑曲库状态")
                        else desktopClient.snapshot.value ?: initial
                    refreshSystemMediaRoute()
                } catch (error: Throwable) {
                    withContext(NonCancellable) {
                        libraryTransport.switchTo(previousLibraryTransport, previousLibraryMode)
                        mutableLibrarySource.value = previousSource
                        switchableTransport.switchTo(previousPlaybackTransport, previousPlaybackMode)
                        runCatching { libraryCoreClient.reconcileState() }
                        runCatching { primaryCoreClient.reconcileState() }
                        runCatching { refreshSystemMediaRoute() }
                    }
                    throw error
                }
                val connection = DesktopConnection(remoteTransport, desktopClient, library, source, status.capabilities)
                connections[serverId] = connection
                activeRemoteTransport.set(remoteTransport)
                connectionJob?.cancel()
                remoteTransport.bearerToken?.let {
                    saveRemoteCredentials(RemoteCoreCredentials(normalizedUrl, it, status.serverId, status.serverName,
                        remoteTransport.certificatePin.fingerprint))
                }
                connectionJob = hostScope.launch {
                    remoteTransport.connection.collect { state ->
                        if (activeRemoteTransport.get() === remoteTransport) {
                            mutableRemoteConnection.value = state
                            if ((mutableLibrarySource.value as? LibrarySource.Desktop)?.serverId == serverId)
                                mutableLibrarySource.value = source.copy(connected = state.phase == RemoteConnectionPhase.CONNECTED)
                            libraryTransport.updateRemoteConnection(state.phase == RemoteConnectionPhase.CONNECTED)
                            if (switchableTransport.currentTransport === remoteTransport)
                                switchableTransport.updateRemoteConnection(state.phase == RemoteConnectionPhase.CONNECTED)
                        }
                    }
                }
                remoteTransport.startEventStream()
                previous?.transport?.close()
                watchDesktop(serverId, connection)
                startIndexSync(serverId)
                adoptProviderSession(serverId)
                Result.success(reconciled)
            } catch (err: Throwable) {
                remoteTransport.close()
                throw err
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Result.failure(error)
        }
    }

    /** Compatibility entry point for callers explicitly requesting desktop controller mode. */
    suspend fun connectToDesktopCore(hostOrUrl: String, pin: String? = null, expectedServerId: String? = null,
        requestApproval: Boolean = false, waitingForApproval: (verificationCode: String) -> Unit = {}): Result<CoreSnapshot> {
        val result = connectDesktopLibrary(hostOrUrl, pin, expectedServerId, requestApproval, waitingForApproval)
        return if (result.isSuccess) selectPlaybackTarget(phone = false) else result
    }

    /**
     * Switches back from Desktop Remote Controller mode to the phone's embedded Standalone Music Core.
     */
    suspend fun switchToStandaloneLocalCore(): Result<CoreSnapshot> {
        stopAutoReconnect()
        return connectionMutex.withLock {
            ensureStarted()
            withContext(NonCancellable) { runCatching {
                restoreLocalLibrary()
                switchableTransport.switchToLocal()
                refreshSystemMediaRoute()
                primaryCoreClient.reconcileState().getOrNull() ?: error("本机播放状态未就绪")
            } }
        }.onSuccess { rememberSession { it.copy(libraryOnDesktop = false, outputDesktopId = null) } }
    }

    suspend fun selectPhoneLibrary(): Result<CoreSnapshot> {
        stopAutoReconnect()
        return connectionMutex.withLock {
            ensureStarted()
            runCatching { restoreLocalLibrary() }
        }.onSuccess { rememberSession { it.copy(libraryOnDesktop = false) } }
    }

    private suspend fun restoreLocalLibrary(): CoreSnapshot {
        mutableLibrarySource.value = LibrarySource.Phone
        libraryTransport.switchToLocal()
        val reconciled = libraryCoreClient.reconcileState()
        return reconciled.getOrNull() ?: throw IllegalStateException("本机音乐状态未就绪，请重试")
    }

    /**
     * Only changes which independent session the UI/system controls observe. Does not pause or copy.
     * This is the user's explicit choice, so it is the output restored after a restart.
     */
    suspend fun selectPlaybackTarget(phone: Boolean): Result<CoreSnapshot> {
        stopAutoReconnect()
        return connectionMutex.withLock {
            val desktop = if (phone) null else (librarySource.value as? LibrarySource.Desktop)?.serverId
                ?: return@withLock Result.failure(IllegalStateException("请先选择电脑曲库"))
            routePlayback(desktop).onSuccess { rememberSession { it.copy(outputDesktopId = desktop) } }
        }
    }

    /** Points playback controls at the phone ([serverId] null) or a connected computer. Caller holds the connection lock. */
    private suspend fun routePlayback(serverId: String?): Result<CoreSnapshot> {
        ensureStarted()
        val previousTransport = switchableTransport.currentTransport
        val previousMode = operatingMode.value
        return try {
            if (serverId == null) switchableTransport.switchToLocal()
            else {
                val connection = connections[serverId] ?: error("请重新连接电脑")
                val source = connection.source
                switchableTransport.switchTo(connection.transport, CoreOperatingMode.RemoteDesktopCore(source.baseUrl,
                    source.hostLabel, connection.transport.connection.value.phase == RemoteConnectionPhase.CONNECTED))
            }
            val snapshot = primaryCoreClient.reconcileState().getOrNull()
                ?: error("播放状态未就绪，请重试")
            mediaRouteMutex.withLock {
                if (localCoreClient.snapshot.value?.playback?.state !in setOf("playing", "loading", "buffering"))
                    phoneOwnsSystemSession = false
            }
            refreshSystemMediaRoute()
            Result.success(snapshot)
        } catch (error: Throwable) {
            withContext(NonCancellable) {
                switchableTransport.switchTo(previousTransport, previousMode)
                runCatching { primaryCoreClient.reconcileState() }
                runCatching { refreshSystemMediaRoute() }
            }
            if (error is CancellationException) throw error
            Result.failure(error)
        }
    }

    fun desktopQueueTracks(tracks: List<CoreTrackView>): List<CoreTrackView> {
        val source = librarySource.value as? LibrarySource.Desktop ?: error("请先选择电脑曲库")
        return desktopStreamTracks(source.serverId, tracks)
    }

    /** Turns songs of one computer into phone-playable stream references; needs a live connection to it. */
    fun desktopStreamTracks(serverId: String, tracks: List<CoreTrackView>): List<CoreTrackView> {
        val connection = connections[serverId] ?: error("电脑未连接，请先重新连接")
        val libraryId = connection.source.libraryId ?: error("请更新电脑端以支持手机串流")
        return tracks.map { track ->
            val catalog = track.catalog ?: error("歌曲缺少稳定音源引用，请刷新电脑曲库")
            val reference = DesktopMediaReference(serverId, libraryId, catalog.sourceId)
            pinnedMediaVersions.remove("$serverId/$libraryId/${catalog.sourceId}")
            val id = reference.resourceId()
            track.copy(id = id, source = id, queueEntryId = null)
        }
    }

    fun offlineTrack(serverId: String, track: CoreTrackView): CoreTrackView? {
        val libraryId = desktopLibraries.value.firstOrNull { it.serverId == serverId }?.libraryId
        return track.catalog?.sourceId?.let { offlineDownloads.find(serverId, libraryId, it) }
    }
    fun offlineProviderTrack(providerId: String, trackId: String): CoreTrackView? =
        offlineDownloads.findProvider(providerId, trackId)

    suspend fun downloadDesktopTrack(serverId: String, track: CoreTrackView) = withContext(Dispatchers.IO) {
        val source = connections[serverId]?.source ?: error("电脑尚未连接")
        val reference = DesktopMediaReference(serverId, source.libraryId ?: error("请更新电脑曲库"), track.catalog?.sourceId ?: error("歌曲缺少音源引用"))
        offlineDownloads.enqueue(reference, track.copy(cover = cachedDesktopArtworkMemory(track.id) ?: track.cover), source.hostLabel)
        androidx.core.content.ContextCompat.startForegroundService(appContext, android.content.Intent(appContext, OfflineDownloadService::class.java))
    }

    suspend fun downloadProviderTrack(track: CoreTrackView): OfflineDownload? = withContext(Dispatchers.IO) {
        val rawSource = track.source?.takeIf { it.startsWith("provider://") }
            ?: track.id.takeIf { it.startsWith("provider://") }
            ?: return@withContext null
        val (providerId, trackId) = parseProviderSource(rawSource)?.let { it.providerId to it.trackId }
            ?: NcmFallbackUri.directSongId(rawSource)?.let { NCM_PROVIDER to it }
            ?: NcmFallbackUri.parse(rawSource)?.let { NCM_PROVIDER to NcmFallbackUri.cacheKey(it) }
            ?: return@withContext null
        val hostLabel = when (providerId) {
            SmbMusicProvider.PROVIDER_ID -> "SMB"
            NCM_PROVIDER -> "网易云音乐"
            else -> plugins.state.value.providers.firstOrNull { it.id == providerId }?.name ?: providerId
        }
        val dlSource = DownloadableMediaSource.Provider(
            source = rawSource,
            providerId = providerId,
            trackId = trackId
        )
        offlineDownloads.enqueue(dlSource, track, hostLabel)
        androidx.core.content.ContextCompat.startForegroundService(
            appContext,
            android.content.Intent(appContext, OfflineDownloadService::class.java)
        )
        offlineDownloads.state.value.items.firstOrNull { it.source.identityKey() == dlSource.identityKey() }
    }

    fun resumeOfflineDownload(id: String) {
        offlineDownloads.resume(id)
        androidx.core.content.ContextCompat.startForegroundService(appContext, android.content.Intent(appContext, OfflineDownloadService::class.java))
    }
    fun removeOfflineDownload(id: String) {
        val row = offlineDownloads.state.value.items.firstOrNull { it.id == id } ?: return
        val source = offlineDownloads.track(row)?.source
        check(source == null || localCoreClient.snapshot.value?.track?.source != source || localCoreClient.snapshot.value?.playback?.state == "stopped") { "请先停止这首歌曲，再移除下载" }
        offlineDownloads.remove(id)
    }

    private suspend fun syncOfflineLibrary() = localLibraryMutex.withLock {
        if (offlineDownloads.state.value.error != null) return@withLock
        val existing = mutableListOf<CoreTrackView>()
        var offset = 0
        do {
            val page = localCoreClient.searchTracksPage("", offset, 500).getOrThrow()
            existing += page.items; offset += page.items.size
        } while (page.items.isNotEmpty() && offset < page.total)
        if (existing.none { it.id.startsWith("offline-download:") } && offlineDownloads.tracks().isEmpty()) return@withLock
        val prefs = userPreferences.state.value
        val available = offlineDownloads.tracks().filterNot(prefs::excludesLocalTrack)
        val removed = existing.filter { it.id.startsWith("offline-download:") && available.none { ready -> ready.id == it.id } }.map { it.id }.toSet()
        if (removed.isNotEmpty()) {
            for (playlist in localCoreClient.snapshot.value?.playlists.orEmpty()) {
                for (trackId in playlist.trackIds.filter { it in removed }) localCoreClient.removeTrackFromPlaylist(playlist.id, trackId)
            }
            val queue = localCoreClient.snapshot.value?.queue
            if (queue != null && queue.total > 0) {
                val entryIds = collectLocalQueueEntryIds(queue.total) { it.track?.id in removed }
                if (entryIds.isNotEmpty()) {
                    if (entryIds.size == queue.total) {
                        localCoreClient.executeCommand(CoreTypedCommand.Stop)
                        val current = localCoreClient.snapshot.value?.queue ?: queue
                        localCoreClient.executeCommand(CoreTypedCommand.QueueEdit(current.id, current.revision, CoreQueueEdits.clear()))
                    } else localCoreClient.executeCommand(CoreTypedCommand.QueueEdit(queue.id, queue.revision, CoreQueueEdits.remove(entryIds)))
                }
            }
        }
        val dbTracks = localLibrary.getAllTracks().filterNot(prefs::excludesLocalTrack)
        mutableLocalTracksFlow.value = dbTracks
        val baseTracks = if (dbTracks.isNotEmpty()) dbTracks else existing.filterNot { it.id.startsWith("offline-download:") }
        val tracks = (baseTracks + available).distinctBy { it.id }
        localCoreClient.syncLocalTracks(tracks.map { it.stripEmbeddedLyricsForCore() }, persist = false).getOrThrow()
    }

    /** Synchronous memory-cached desktop cover lookup (supports both `remote-track:` and `desktop-stream:`). */
    fun cachedDesktopArtworkMemory(id: String): String? {
        val (serverId, durableKey) = resolveArtworkTarget(null, id) ?: return null
        return artworkCache.getMemoryOnly(serverId, durableKey)
    }

    /** Resolves a cached or live desktop cover for [id] without requiring the caller to know its serverId. */
    suspend fun cachedOrRemoteTrackArtwork(id: String): String? {
        if (started.get() && !indexLoaded.isCompleted) indexLoaded.await()
        val fallbackServerId = (librarySource.value as? LibrarySource.Desktop)?.serverId ?: playbackDesktopServerId()
        val (serverId, _) = resolveArtworkTarget(fallbackServerId, id) ?: return null
        return desktopArtwork(serverId, listOf(id)).getOrNull()?.items?.firstOrNull { it.id == id }?.cover
    }

    /** Cover previews for songs of a specific computer, backed by persistent disk + memory cache while offline. */
    suspend fun desktopArtwork(serverId: String, ids: List<String>): Result<TrackArtworkPage> {
        if (ids.isEmpty()) return Result.success(TrackArtworkPage(0, emptyList()))
        if (started.get() && !indexLoaded.isCompleted) indexLoaded.await()
        val distinctIds = ids.distinct()
        val durableByRequested = HashMap<String, String>(distinctIds.size)
        val remoteByRequested = HashMap<String, String>(distinctIds.size)
        for (requestedId in distinctIds) {
            val target = resolveArtworkTarget(serverId, requestedId)
            val durableKey = target?.second ?: "id:$requestedId"
            durableByRequested[requestedId] = durableKey
            val remoteQueryId = when {
                requestedId.startsWith("remote-track:") -> requestedId
                else -> DesktopMediaReference.parse(requestedId)?.let { ref ->
                    sourceToRemoteTrackIds[serverId to ref.sourceId]
                }
            }
            if (remoteQueryId != null) remoteByRequested[requestedId] = remoteQueryId
        }

        val connection = connections[serverId]?.takeIf { serverId in mutableConnectedDesktops.value }
        if (connection != null && remoteByRequested.isNotEmpty()) {
            val queryIds = remoteByRequested.values.distinct()
            val remoteItems = HashMap<String, String?>()
            var pageRevision = 0L
            var queryFailure: Throwable? = null
            for (batch in queryIds.chunked(ARTWORK_SYNC_BATCH_SIZE)) {
                connection.library.artwork(batch).fold(
                    onSuccess = { page ->
                        pageRevision = page.revision
                        for (item in page.items) remoteItems[item.id] = item.cover
                    },
                    onFailure = { err -> queryFailure = err }
                )
                if (queryFailure != null) break
            }
            if (remoteItems.isNotEmpty() || queryFailure == null) {
                val revKey = connection.client.snapshot.value?.let { "${it.epoch}:${it.presentationRevision ?: 0L}" }
                val cacheUpdates = HashMap<String, String?>()
                for ((requestedId, remoteId) in remoteByRequested) {
                    if (remoteId in remoteItems) {
                        val durableKey = durableByRequested.getValue(requestedId)
                        cacheUpdates[durableKey] = remoteItems[remoteId]
                    }
                }
                if (cacheUpdates.isNotEmpty()) {
                    withContext(Dispatchers.IO) { artworkCache.putBatch(serverId, cacheUpdates, revKey) }
                }
                val resolved = ArrayList<TrackArtworkPreview>(distinctIds.size)
                withContext(Dispatchers.IO) {
                    for (requestedId in distinctIds) {
                        val remoteId = remoteByRequested[requestedId]
                        if (remoteId != null && remoteId in remoteItems) {
                            resolved += TrackArtworkPreview(requestedId, remoteItems[remoteId])
                        } else {
                            val cached = artworkCache.get(serverId, durableByRequested.getValue(requestedId))
                            if (cached != null) resolved += TrackArtworkPreview(requestedId, cached)
                        }
                    }
                }
                return Result.success(TrackArtworkPage(pageRevision, resolved))
            }
            val fallbackCached = withContext(Dispatchers.IO) {
                distinctIds.mapNotNull { requestedId ->
                    artworkCache.get(serverId, durableByRequested.getValue(requestedId))
                        ?.let { TrackArtworkPreview(requestedId, it) }
                }
            }
            return if (fallbackCached.isNotEmpty()) {
                Result.success(TrackArtworkPage(0, fallbackCached))
            } else {
                Result.failure(queryFailure ?: IllegalStateException("电脑封面读取失败"))
            }
        }

        val cachedItems = withContext(Dispatchers.IO) {
            distinctIds.mapNotNull { requestedId ->
                artworkCache.get(serverId, durableByRequested.getValue(requestedId))
                    ?.let { TrackArtworkPreview(requestedId, it) }
            }
        }
        return Result.success(TrackArtworkPage(0, cachedItems))
    }

    private fun resolveArtworkTarget(defaultServerId: String?, id: String): Pair<String, String>? {
        trackArtworkLocations[id]?.let { return it }
        DesktopMediaReference.parse(id)?.let { ref ->
            if (ref.serverId.isNotBlank() && ref.sourceId.isNotBlank()) {
                return ref.serverId to "source:${ref.sourceId}"
            }
        }
        return defaultServerId?.takeIf { it.isNotBlank() }?.let { it to "id:$id" }
    }

    private fun rebuildArtworkLookup(indexes: List<DesktopLibraryIndex>) {
        val locations = HashMap<String, Pair<String, String>>()
        val bySource = HashMap<Pair<String, String>, String>()
        for (index in indexes) {
            for (track in index.tracks) {
                val durableKey = desktopTrackArtworkKey(track)
                locations[track.id] = index.serverId to durableKey
                val sourceId = track.catalog?.sourceId?.takeIf { it.isNotBlank() }
                if (sourceId != null && track.id.startsWith("remote-track:")) {
                    bySource[index.serverId to sourceId] = track.id
                }
            }
        }
        trackArtworkLocations = locations
        sourceToRemoteTrackIds = bySource
    }

    private fun prewarmInitialDesktopArtwork(indexes: List<DesktopLibraryIndex>) {
        var remaining = INITIAL_ARTWORK_PREWARM_LIMIT
        for (index in indexes) {
            for (track in index.tracks) {
                if (remaining <= 0) return
                artworkCache.get(index.serverId, desktopTrackArtworkKey(track))
                remaining--
            }
        }
    }

    fun rememberNcmFallbackMatch(track: CoreTrackView, match: CoreTrackView) {
        synchronized(ncmFallbackLock) {
            ncmFallbackCache[NcmFallbackUri.cacheKey(track)] = CachedNcmFallback(match)
        }
    }

    fun cachedNcmFallbackMatch(track: CoreTrackView): CoreTrackView? = synchronized(ncmFallbackLock) {
        ncmFallbackCache[NcmFallbackUri.cacheKey(track)]?.match
    }

    /**
     * Resolves the best NetEase Cloud Music match for an offline desktop track, deduplicating concurrent
     * lookups and caching results across queue pre-resolution, stream opening, and lyrics loading.
     */
    suspend fun resolveNcmFallbackMatch(track: CoreTrackView): CoreTrackView? {
        val directId = track.ncmSongId?.takeIf { it.matches(DIGITS_ONLY) }
            ?: NcmFallbackUri.directSongId(track.source)
        if (directId != null) {
            return CoreTrackView(
                id = "provider://ncm/$directId",
                source = "provider://ncm/$directId",
                ncmSongId = directId,
                title = track.title,
                artist = track.artist,
                album = track.album,
                cover = track.cover,
                duration = track.duration
            )
        }
        if (track.title.isBlank()) return null
        val key = NcmFallbackUri.cacheKey(track)
        val deferred: Deferred<CoreTrackView?> = synchronized(ncmFallbackLock) {
            val cached = ncmFallbackCache[key]
            if (cached != null) {
                if (cached.match != null || System.currentTimeMillis() - cached.recordedAtMs < NEGATIVE_NCM_CACHE_TTL_MS) {
                    return cached.match
                }
                ncmFallbackCache.remove(key)
            }
            inFlightNcmFallbacks[key]?.takeIf { it.isActive } ?: hostScope.async(Dispatchers.IO) {
                try {
                    val query = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" ")
                    val raw = plugins.call(
                        NCM_PROVIDER_PLUGIN,
                        "searchSongs",
                        buildJsonArray {
                            add(JsonPrimitive(query))
                            add(JsonPrimitive(NCM_MATCH_CANDIDATES))
                            add(JsonPrimitive(0))
                        }
                    )
                    val matched = bestNcmStreamingMatch(track, parseNcmSearchCandidates(raw))
                    synchronized(ncmFallbackLock) {
                        ncmFallbackCache[key] = CachedNcmFallback(matched)
                    }
                    matched
                } finally {
                    synchronized(ncmFallbackLock) {
                        inFlightNcmFallbacks.remove(key)
                    }
                }
            }.also { inFlightNcmFallbacks[key] = it }
        }
        return try {
            deferred.await()
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun observeOfflineFallbackAutoSkip() {
        var consecutiveSkips = 0
        var lastSkippedOccurrence: String? = null
        localCoreClient.snapshot.collect { snap ->
            if (snap == null) return@collect
            val state = snap.playback?.state
            if (state == "playing") {
                consecutiveSkips = 0
                lastSkippedOccurrence = null
                return@collect
            }
            val track = snap.track ?: return@collect
            if (state != "error" || !NcmFallbackUri.isFallbackMatchSource(track.source)) return@collect
            val queue = snap.queue ?: return@collect
            if (queue.total <= 1) return@collect
            val mode = PlayMode.fromWireValue(snap.playback?.playMode)
            if (mode == PlayMode.SINGLE) return@collect
            if (mode == PlayMode.SEQUENCE && queue.index >= queue.total - 1) return@collect

            val occurrenceKey = "${snap.epoch}:${queue.revision}:${queue.index}:${queue.occurrenceId ?: track.id}"
            if (occurrenceKey == lastSkippedOccurrence) return@collect
            lastSkippedOccurrence = occurrenceKey

            val maxSkips = minOf(queue.total - 1, MAX_CONSECUTIVE_FALLBACK_SKIPS)
            if (consecutiveSkips >= maxSkips) return@collect
            consecutiveSkips++

            val errText = snap.error.orEmpty()
            val message = if ("没有找到" in errText) {
                "网易云上没有找到「${track.title}」，已自动跳到下一首"
            } else {
                "「${track.title}」在网易云暂不可播，已自动跳到下一首"
            }
            mutablePlaybackNotices.tryEmit(message)
            localCoreClient.executeCommand(CoreTypedCommand.Next)
        }
    }

    /** Resolves lyrics from the paired computer for a phone-streamed [DesktopMediaReference] song. */
    suspend fun resolveDesktopLyrics(resourceId: String): Result<com.twilightecho.android.coreclient.CoreLyricsView> {
        val reference = DesktopMediaReference.parse(resourceId)
            ?: return Result.failure(IllegalArgumentException("音源引用无效"))
        val connection = connections[reference.serverId]
            ?: return Result.failure(IllegalStateException("电脑未连接"))
        return connection.library.resolveLyrics(reference)
    }

    /** Exact source membership joins a merged phone collection to the computer's curated artist. */
    suspend fun desktopArtistMetadata(serverId: String, sourceIds: Set<String>, name: String): Result<EntityMetadataDetail?> {
        val connection = connections[serverId] ?: return Result.failure(IllegalStateException("电脑未连接"))
        val tracks = desktopLibraries.value.firstOrNull { it.serverId == serverId }?.tracks.orEmpty()
        val entities = withContext(Dispatchers.Default) { desktopArtistEntities(tracks, sourceIds, name) }
        return connection.library.artistMetadata(entities)
    }

    /** The computer the playback controls currently drive, or null while the phone plays. */
    fun playbackDesktopServerId(): String? =
        connections.entries.firstOrNull { it.value.transport === switchableTransport.currentTransport }?.key

    /** Last address this phone used for a paired computer, for reconnecting without searching. */
    fun savedDesktopAddress(serverId: String): String? =
        loadRemoteCredentials().lastOrNull { it.serverId == serverId }?.baseUrl

    /**
     * Re-reads a computer's song list now. [force] copies it again even when it looks unchanged, e.g.
     * after its session references went stale; otherwise an unchanged library costs one request.
     */
    fun refreshDesktopIndex(serverId: String, force: Boolean = true) = startIndexSync(serverId, restart = force, force = force)

    private fun watchDesktop(serverId: String, connection: DesktopConnection) {
        desktopWatchers.remove(serverId)?.cancel()
        desktopWatchers[serverId] = hostScope.launch {
            launch {
                connection.transport.connection.collect { state ->
                    if (connections[serverId] !== connection) return@collect
                    val online = state.phase == RemoteConnectionPhase.CONNECTED
                    mutableConnectedDesktops.update { if (online) it + serverId else it - serverId }
                    if (online) startIndexSync(serverId) else artworkSyncJobs.remove(serverId)?.cancel()
                }
            }
            // A restarted desktop issues new session references; a changed library needs a new list.
            launch {
                connection.client.snapshot.map { Triple(it?.epoch, it?.libraryRevision, it?.catalogRevision) }.distinctUntilChanged().drop(1)
                    .collectLatest { delay(INDEX_RESYNC_DELAY_MS); startIndexSync(serverId, restart = true) }
            }
            // Updated desktop covers refresh missing cached previews gently in the background.
            launch {
                connection.client.snapshot.map { it?.epoch to it?.presentationRevision }.distinctUntilChanged().drop(1)
                    .collectLatest { delay(ARTWORK_SYNC_SPACING_MS); startArtworkSync(serverId, restart = true) }
            }
        }
    }

    private fun startIndexSync(serverId: String, restart: Boolean = false, force: Boolean = false) {
        synchronized(indexSyncJobs) {
            val running = indexSyncJobs[serverId]
            if (running?.isActive == true && !restart) return
            running?.cancel()
            indexSyncJobs[serverId] = hostScope.launch { running?.join(); syncDesktopIndex(serverId, force) }
        }
    }

    /**
     * Copies a computer's song list page by page. The desktop allows about 60 requests a minute across
     * all clients, so pages are spaced out and failures back off; an unchanged library costs one request.
     */
    private suspend fun syncDesktopIndex(serverId: String, force: Boolean) {
        indexLoaded.await()
        val connection = connections[serverId] ?: return
        val epoch = connection.client.snapshot.value?.epoch
        val catalogRevision = connection.client.snapshot.value?.catalogRevision
        val existing = desktopLibraries.value.find { it.serverId == serverId }
        val tracks = ArrayList<CoreTrackView>()
        var offset = 0
        var revision: Long? = null
        var failures = 0
        var pagesSinceSave = 0
        while (currentCoroutineContext().isActive && connections[serverId] === connection) {
            val page = connection.client.searchTracksPage("", offset, INDEX_PAGE_SIZE).getOrNull()
            if (page == null) {
                if (++failures > INDEX_MAX_FAILURES) return
                delay(INDEX_REQUEST_SPACING_MS shl failures); continue
            }
            failures = 0
            if (revision != null && page.revision != revision) {
                // The library changed mid-copy; start over so the list is one consistent version.
                tracks.clear(); offset = 0; revision = null; delay(INDEX_REQUEST_SPACING_MS); continue
            }
            revision = page.revision
            val pageRevision = page.revision
            if (offset == 0 && !force && pageRevision != null && existing?.isCurrent(epoch, pageRevision, catalogRevision, page.total) == true) {
                val labelled = existing.labelled(connection.source)
                publishIndex(labelled, persist = labelled != existing)
                startArtworkSync(serverId)
                return
            }
            page.items.mapTo(tracks, ::indexedDesktopTrack)
            offset += page.items.size
            val done = page.items.isEmpty() || offset >= page.total
            // A first copy lists songs as they arrive; a refresh swaps the old list only once the new one is whole.
            if (done || existing == null || !existing.complete) {
                val persist = done || ++pagesSinceSave >= INDEX_PAGES_PER_SAVE
                if (persist) pagesSinceSave = 0
                publishIndex(DesktopLibraryIndex(serverId, connection.source.libraryId, connection.source.hostLabel,
                    connection.source.baseUrl, epoch, revision, System.currentTimeMillis(), done, tracks.toList(),
                    artistReferencesIncluded = true, catalogRevision = catalogRevision), persist)
            }
            if (done) {
                startArtworkSync(serverId)
                return
            }
            delay(INDEX_REQUEST_SPACING_MS)
        }
    }

    private fun DesktopLibraryIndex.labelled(source: LibrarySource.Desktop) =
        copy(hostLabel = source.hostLabel, baseUrl = source.baseUrl, libraryId = source.libraryId ?: libraryId)

    private suspend fun publishIndex(index: DesktopLibraryIndex, persist: Boolean) = indexMutex.withLock {
        mutableDesktopLibraries.update { list -> (list.filterNot { it.serverId == index.serverId } + index).sortedBy { it.hostLabel } }
        rebuildArtworkLookup(mutableDesktopLibraries.value)
        if (persist) {
            withContext(Dispatchers.IO) {
                runCatching { trackIndexStore.save(index) }
                if (index.complete) {
                    runCatching {
                        artworkCache.retainServerKeys(
                            index.serverId,
                            index.tracks.mapTo(HashSet(index.tracks.size), ::desktopTrackArtworkKey)
                        )
                    }
                }
            }
        }
    }

    private fun startArtworkSync(serverId: String, restart: Boolean = false) {
        synchronized(artworkSyncJobs) {
            val running = artworkSyncJobs[serverId]
            if (running?.isActive == true && !restart) return
            running?.cancel()
            artworkSyncJobs[serverId] = hostScope.launch(Dispatchers.IO) {
                running?.join()
                syncDesktopArtwork(serverId)
            }
        }
    }

    /**
     * Gently pre-fetches uncached song covers in batches of 8 while connected, spaced so interactive
     * desktop browsing and library index sync always retain burst RPC budget.
     */
    private suspend fun syncDesktopArtwork(serverId: String) {
        indexLoaded.await()
        val connection = connections[serverId]?.takeIf { serverId in mutableConnectedDesktops.value } ?: return
        val index = desktopLibraries.value.find { it.serverId == serverId } ?: return
        val snapshot = connection.client.snapshot.value
        if (index.epoch != null && snapshot?.epoch != null && index.epoch != snapshot.epoch) return
        val revKey = snapshot?.let { "${it.epoch}:${it.presentationRevision ?: 0L}" }
        val pendingTracks = index.tracks.filter { track ->
            track.id.startsWith("remote-track:") && !artworkCache.isKnown(serverId, desktopTrackArtworkKey(track), revKey)
        }
        if (pendingTracks.isEmpty()) return

        var failures = 0
        for (batch in pendingTracks.chunked(ARTWORK_SYNC_BATCH_SIZE)) {
            if (!currentCoroutineContext().isActive || connections[serverId] !== connection || serverId !in mutableConnectedDesktops.value) return
            if (indexSyncJobs[serverId]?.isActive == true) return
            val ids = batch.map { it.id }
            val page = connection.library.artwork(ids).getOrNull()
            if (page == null) {
                if (++failures > ARTWORK_SYNC_MAX_FAILURES) return
                delay(ARTWORK_SYNC_SPACING_MS shl failures)
                continue
            }
            failures = 0
            val returned = page.items.associate { it.id to it.cover }
            val updates = HashMap<String, String?>()
            for (track in batch) {
                if (track.id in returned) {
                    updates[desktopTrackArtworkKey(track)] = returned[track.id]
                }
            }
            if (updates.isNotEmpty()) {
                val latestRev = connection.client.snapshot.value?.let { "${it.epoch}:${it.presentationRevision ?: 0L}" } ?: revKey
                artworkCache.putBatch(serverId, updates, latestRev)
            }
            delay(ARTWORK_SYNC_SPACING_MS)
        }
    }

    /** Asks every connected computer for its streaming sign-in, e.g. right after the provider was enabled. */
    fun adoptDesktopProviderSessions() = connections.keys.forEach(::adoptProviderSession)

    /**
     * Signs a signed-out phone into the account the user's own desktop already uses. Only a successful
     * `providers.session` reply is imported; any error means sharing is unavailable and is not retried.
     * The cookie goes straight into the plugin's encrypted settings and is never logged.
     */
    private fun adoptProviderSession(serverId: String) {
        val connection = connections[serverId] ?: return
        if (connection.capabilities?.queries?.contains("providers.session") != true) return
        if (plugins.state.value.installed.none { it.id == NCM_PROVIDER_PLUGIN && it.enabled }) return
        if (!connection.sessionQueried.compareAndSet(false, true)) return
        hostScope.launch {
            try {
                // A signed-in phone keeps its own account, so the desktop is not even asked.
                val login = plugins.call(NCM_PROVIDER_PLUGIN, "checkLogin") as? JsonObject
                if (login?.get("loggedIn")?.jsonPrimitive?.content == "true") return@launch
                val session = connection.library.providerSession(NCM_PROVIDER).getOrNull() ?: return@launch
                val cookie = session.cookie?.takeIf { session.providerId == NCM_PROVIDER && session.loggedIn && it.isNotBlank() }
                    ?: return@launch
                if (plugins.adoptAccountCookie(NCM_PROVIDER_PLUGIN, cookie)) mutableAdoptedSessions.tryEmit(connection.source.hostLabel)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Best effort: the user can still sign in on the phone.
            }
        }
    }

    private suspend fun resolveDesktopMedia(reference: DesktopMediaReference): AuthorizedDesktopMedia {
        val connection = connections[reference.serverId] ?: error("电脑尚未连接，请先重新连接该曲库")
        val key = "${reference.serverId}/${reference.libraryId}/${reference.sourceId}"
        val plan = connection.library.resolveMedia(reference.copy(sourceVersion = reference.sourceVersion ?: pinnedMediaVersions[key]))
            .getOrThrow()
        pinnedMediaVersions[key] = plan.sourceVersion
        val bearer = connection.transport.bearerToken ?: error("电脑授权已失效，请重新连接")
        val certificate = connection.transport.certificatePin.fingerprint ?: error("电脑未建立加密连接，请重新连接")
        return AuthorizedDesktopMedia(connection.transport.baseUrl, bearer, plan, certificate)
    }

    fun getSavedRemoteDesktopUrl(): String? = loadRemoteCredentials().lastOrNull()?.baseUrl

    private val trustedDesktops by lazy { TrustedDesktopStore(File(appContext.filesDir, "twilight_core_state")) }
    private val desktopSession by lazy { DesktopSessionStore(File(appContext.filesDir, "twilight_core_state")) }
    @Volatile private var autoReconnectJob: Job? = null
    private val userChoseConnection = AtomicBoolean(false)
    private val mutableReconnectNotice = MutableStateFlow<String?>(null)
    /** Why the computer from last time could not be reconnected automatically, or null. */
    val desktopReconnectNotice: StateFlow<String?> = mutableReconnectNotice.asStateFlow()

    private fun rememberSession(transform: (DesktopSession) -> DesktopSession) {
        runCatching { desktopSession.update(transform) }
    }

    /** Any explicit connection choice by the user supersedes restoring the previous session. */
    private fun stopAutoReconnect() {
        userChoseConnection.set(true)
        autoReconnectJob?.cancel()
    }

    /**
     * Reconnects the computer the user last connected to, without asking it for a new approval. Its library is
     * shown and playback is pointed at it only if those were the user's last explicit choices; otherwise the
     * phone stays as it is. Only an unreachable computer is retried: a refused token or a changed certificate
     * needs the user, and is reported through [desktopReconnectNotice].
     */
    private suspend fun reconnectLastDesktop() {
        val session = desktopSession.load()
        val serverId = session.desktopId ?: return
        val saved = loadRemoteCredentials().lastOrNull { it.serverId == serverId } ?: return
        for (wait in RECONNECT_DELAYS_MS) {
            delay(wait)
            if (userChoseConnection.get() || connections.containsKey(serverId)) return
            val addresses = listOfNotNull(desktopDiscovery.state.value.devices.firstOrNull { it.id == serverId }?.baseUrl,
                saved.baseUrl, userPreferences.state.value.desktopExternalUrls[serverId]).distinct()
            for (address in addresses) {
                val result = openDesktop(address, null, serverId, requestApproval = false, waitingForApproval = {},
                    selectLibrary = session.libraryOnDesktop)
                if (result.isSuccess) { restoreOutput(serverId); return }
                val error = result.exceptionOrNull()
                val causes = generateSequence(error) { it.cause }.take(8).toList()
                val unreachable = causes.any { it is java.io.IOException } && causes.none { it is javax.net.ssl.SSLException }
                if (!unreachable) {
                    mutableReconnectNotice.value = "无法自动连接 ${saved.serverName ?: saved.baseUrl}：${error?.message ?: "请重新连接"}"
                    return
                }
            }
        }
    }

    private suspend fun restoreOutput(serverId: String) {
        if (desktopSession.load().outputDesktopId != serverId || userChoseConnection.get()) return
        // A phone already playing was chosen after the saved output, so it keeps the controls.
        if (localCoreClient.snapshot.value?.playback?.state in setOf("playing", "loading", "buffering")) return
        connectionMutex.withLock { routePlayback(serverId) }
    }

    /**
     * Forgets a paired computer: its token, pinned certificate and remembered songs are deleted from the
     * phone, and the computer is asked to revoke the token. Whatever was shown or playing from it returns to
     * the phone. Connecting again needs a new approval on the computer.
     */
    suspend fun forgetDesktop(serverId: String): Result<Unit> {
        stopAutoReconnect()
        return connectionMutex.withLock { withContext(NonCancellable) { runCatching {
            val connection = connections.remove(serverId)
            desktopWatchers.remove(serverId)?.cancel()
            indexSyncJobs.remove(serverId)?.cancel()
            artworkSyncJobs.remove(serverId)?.cancel()
            mutableConnectedDesktops.update { it - serverId }
            if ((librarySource.value as? LibrarySource.Desktop)?.serverId == serverId) runCatching { restoreLocalLibrary() }
            if (connection != null && switchableTransport.currentTransport === connection.transport) {
                switchableTransport.switchToLocal()
                runCatching { primaryCoreClient.reconcileState() }
            }
            runCatching { refreshSystemMediaRoute() }
            if (connection != null && activeRemoteTransport.compareAndSet(connection.transport, null)) {
                connectionJob?.cancel()
                mutableRemoteConnection.value = RemoteConnectionState(RemoteConnectionPhase.CLOSED)
            }
            val saved = loadRemoteCredentials().lastOrNull { it.serverId == serverId }
            trustedDesktops.forget(serverId)
            userPreferences.update { it.copy(desktopExternalUrls = it.desktopExternalUrls - serverId) }
            rememberSession { it.forgetting(serverId) }
            indexMutex.withLock {
                mutableDesktopLibraries.update { list -> list.filterNot { it.serverId == serverId } }
                rebuildArtworkLookup(mutableDesktopLibraries.value)
                withContext(Dispatchers.IO) {
                    runCatching { trackIndexStore.delete(serverId) }
                    runCatching { artworkCache.deleteServer(serverId) }
                }
            }
            publishKnownDesktops()
            // Revoking on the computer is best effort and must not hold the phone up while it is offline.
            val revoking = connection?.transport ?: saved?.certificateSha256?.let { pin ->
                RemoteNetworkCoreTransport(saved.baseUrl, saved.bearerToken, hostScope,
                    certificatePin = DesktopCertificatePin(pin))
            }
            if (revoking != null) hostScope.launch { try { revoking.forgetOnDesktop() } finally { revoking.close() } }
            Unit
        } } }
    }

    private fun loadRemoteCredentials(): List<RemoteCoreCredentials> = runCatching { trustedDesktops.load() }.getOrDefault(emptyList())

    private fun saveRemoteCredentials(credentials: RemoteCoreCredentials) {
        runCatching { trustedDesktops.save(credentials) }
        publishKnownDesktops()
    }

    /** TLS failures name what the user can do; a changed certificate is never retried silently. */
    private fun desktopTransportFailure(error: Throwable): Throwable {
        val causes = generateSequence(error) { it.cause }.take(8).toList()
        causes.firstOrNull { it is DesktopCertificateMismatchException }?.let { return it }
        return if (causes.any { it is javax.net.ssl.SSLException }) IllegalStateException("无法与电脑建立加密连接，请确认电脑端已更新", error)
        else error
    }

    private fun publishKnownDesktops() {
        mutableKnownDesktops.value = loadRemoteCredentials().map {
            DesktopCoreDevice(it.serverId ?: it.baseUrl, it.serverName ?: it.baseUrl, it.baseUrl, discovered = false, trusted = true)
        }
    }

    /**
     * Scans the user-selected SAF music folders and replaces the phone's Music Core library with the
     * result: CUE sheets in the folders split their audio files into songs, and all supported audio files
     * inside the chosen folders are imported without querying MediaStore or requiring storage permissions.
     */
    suspend fun scanAndSyncDeviceMusic(): Result<LibraryScanSummary> {
        ensureStarted()
        return localLibraryMutex.withLock {
            scanAndSyncDeviceMusicLocked()
        }
    }

    private suspend fun refreshLocalCoreLibraryLocked() {
        val preferences = userPreferences.state.value
        val dbTracks = localLibrary.getAllTracks().filterNot(preferences::excludesLocalTrack)
        mutableLocalTracksFlow.value = dbTracks
        val merged = (dbTracks + offlineDownloads.tracks().filterNot(preferences::excludesLocalTrack)).distinctBy { it.id }
        localCoreClient.syncLocalTracks(
            tracks = merged.map { it.stripEmbeddedLyricsForCore() },
            persist = false
        ).getOrThrow()
    }

    private suspend fun scanAndSyncDeviceMusicLocked(): Result<LibraryScanSummary> = runCatching {
        userPreferences.update { it.migrateLocalTrackExclusions() }
        val preferences = userPreferences.state.value
        val scanResult = HybridLibraryScanner.scanAndSync(
            safScanner = musicFolderScanner,
            mediaStoreScanner = mediaStoreScanner,
            repository = localLibrary,
            useMediaStoreFastIndex = preferences.useMediaStoreFastIndex
        )
        val activeFolders = musicFolderScanner.folders()
        mutableMusicFolders.value = activeFolders
        val dbTracks = localLibrary.getAllTracks()
        val scanned = (dbTracks + offlineDownloads.tracks()).distinctBy { it.id }
        val library = scanned.filterNot(preferences::excludesLocalTrack)
        mutableLocalTracksFlow.value = dbTracks.filterNot(preferences::excludesLocalTrack)
        localCoreClient.reconcileState()
        localCoreClient.syncLocalTracks(
            tracks = library.map { it.stripEmbeddedLyricsForCore() },
            persist = false
        ).getOrThrow()
        LibraryScanSummary(
            songs = library.size,
            cueSongs = library.count { it.id.startsWith("local:cue:") },
            skipped = scanResult.skipped,
            unreadableFolders = scanResult.unreadableFolders,
            withDeviceMusic = scanResult.usedMediaStore,
            folderCount = activeFolders.size,
            sacdSongs = library.count { it.id.startsWith("local:sacd:") },
            skippedFiles = scanResult.skippedFiles,
            ambiguousExclusions = preferences.ambiguousLocalExclusions(scanned)
        )
    }

    /**
     * Removes a single song from the phone's local music library (and any local playlists / active queue
     * occurrences referencing it) and records its ID so future scans keep it hidden until restored or reset.
     */
    suspend fun deleteLocalTrack(trackId: String): Result<Unit> {
        ensureStarted()
        return localLibraryMutex.withLock {
            runCatching {
                localCoreClient.reconcileState()
                val dbTrack = localLibrary.getTrackById(trackId)
                val coreTracks = localCoreClient.searchTracks("").getOrThrow().items
                val source = dbTrack?.source ?: coreTracks.find { it.id == trackId }?.source
                userPreferences.update { it.copy(excludedLocalTrackIds = it.excludedLocalTrackIds + trackId,
                    excludedLocalTrackSources = if (source == null) it.excludedLocalTrackSources
                        else it.excludedLocalTrackSources + (trackId to source)) }
                refreshLocalCoreLibraryLocked()

                val playlistsContaining = localCoreClient.snapshot.value?.playlists
                    ?.filter { trackId in it.trackIds }
                    .orEmpty()
                for (playlist in playlistsContaining) {
                    localCoreClient.removeTrackFromPlaylist(playlist.id, trackId)
                }

                val queue = localCoreClient.snapshot.value?.queue
                if (queue != null && queue.total > 0) {
                    val matchingEntries = collectLocalQueueEntryIds(queue.total) { it.track?.id == trackId }
                    if (matchingEntries.isNotEmpty()) {
                        if (matchingEntries.size >= queue.total) {
                            localCoreClient.executeCommand(CoreTypedCommand.Stop)
                            val latest = localCoreClient.snapshot.value?.queue ?: queue
                            localCoreClient.executeCommand(
                                CoreTypedCommand.QueueEdit(latest.id, latest.revision, CoreQueueEdits.clear())
                            )
                        } else {
                            localCoreClient.executeCommand(
                                CoreTypedCommand.QueueEdit(queue.id, queue.revision, CoreQueueEdits.remove(matchingEntries))
                            )
                        }
                        if (!switchableTransport.isRemote) {
                            primaryCoreClient.reconcileState()
                        }
                    }
                }
            }
        }
    }

    /**
     * Clears the user's deleted-song exclusion set and immediately rescans device music.
     */
    suspend fun restoreExcludedLocalTracks(): Result<LibraryScanSummary> {
        ensureStarted()
        return localLibraryMutex.withLock {
            userPreferences.update { it.copy(excludedLocalTrackIds = emptySet(), excludedLocalTrackSources = emptyMap()) }
            scanAndSyncDeviceMusicLocked()
        }
    }

    /**
     * Resets the phone's local music library: clears all synced local songs and deleted-song exclusions,
     * optionally releases all added SAF music folders, and clears local library songs from the phone queue.
     */
    suspend fun resetLocalMusicLibrary(clearMusicFolders: Boolean = false): Result<Unit> {
        ensureStarted()
        return localLibraryMutex.withLock {
            runCatching {
                userPreferences.update { it.copy(excludedLocalTrackIds = emptySet(), excludedLocalTrackSources = emptyMap()) }
                if (clearMusicFolders) {
                    musicFolderScanner.folders().forEach { folder -> musicFolderScanner.remove(folder.uri) }
                    mutableMusicFolders.value = musicFolderScanner.folders()
                }
                localCoreClient.reconcileState()
                val snap = localCoreClient.snapshot.value
                val queue = snap?.queue
                if (queue != null && queue.total > 0) {
                    val localEntries = collectLocalQueueEntryIds(queue.total) { entry ->
                        val t = entry.track
                        t != null && !t.source.orEmpty().startsWith("provider://") &&
                            !t.id.startsWith(DesktopMediaReference.PREFIX)
                    }
                    if (localEntries.isNotEmpty()) {
                        if (localEntries.size >= queue.total) {
                            localCoreClient.executeCommand(CoreTypedCommand.Stop)
                            val latest = localCoreClient.snapshot.value?.queue ?: queue
                            localCoreClient.executeCommand(
                                CoreTypedCommand.QueueEdit(latest.id, latest.revision, CoreQueueEdits.clear())
                            )
                        } else {
                            localCoreClient.executeCommand(
                                CoreTypedCommand.QueueEdit(queue.id, queue.revision, CoreQueueEdits.remove(localEntries))
                            )
                        }
                    }
                }
                localLibrary.clearAll(includePlayStats = false)
                mutableLocalTracksFlow.value = emptyList()
                localCoreClient.syncLocalTracks(emptyList(), persist = false).getOrThrow()
                if (!switchableTransport.isRemote) {
                    primaryCoreClient.reconcileState()
                }
            }
        }
    }

    /**
     * Resolves local lyrics for [track]:
     * 1. Sibling `.lrc` at `localLyricsUri` (UTF-8 BOM / UTF-8 / GBK / GB18030 fallback)
     * 2. Embedded lyrics (`track.embeddedLyricsText` or Room `localLibrary.getEmbeddedLyrics`)
     * 3. `LrcParser.resolveLyricsForTrack` fallback, preserving `words` and `romanization`.
     */
    suspend fun resolveLocalLyrics(track: CoreTrackView): CoreLyricsView? = withContext(Dispatchers.IO) {
        val lrcUri = track.localLyricsUri?.takeIf { it.isNotBlank() }
            ?: localLibrary.getLocalLyricsUri(track.id)
        if (!lrcUri.isNullOrBlank()) {
            val lrcBytes = readLocalBytes(lrcUri)
            if (lrcBytes != null && lrcBytes.isNotEmpty()) {
                val (decoded, _) = LocalPlaylistMatcher.decodeText(lrcBytes)
                val parsed = LrcParser.parseLyricsDocument(decoded, trackId = track.id, source = "lrc")
                if (parsed.lines.isNotEmpty()) return@withContext parsed
            }
        }

        val embedded = track.embeddedLyricsText?.takeIf { it.isNotBlank() }
            ?: localLibrary.getEmbeddedLyrics(track.id)?.takeIf { it.isNotBlank() }
        if (embedded != null) {
            val parsed = LrcParser.parseLyricsDocument(embedded, trackId = track.id, source = "embedded")
            if (parsed.lines.isNotEmpty()) return@withContext parsed
        }

        val fallback = LrcParser.resolveLyricsForTrack(track)
        fallback.takeIf { it.lines.isNotEmpty() }
    }

    private fun readLocalBytes(uriOrPath: String): ByteArray? = runCatching {
        val parsed = Uri.parse(uriOrPath)
        when (parsed.scheme?.lowercase(Locale.ROOT)) {
            "content" -> appContext.contentResolver.openInputStream(parsed)?.use { it.readBytes() }
            "file" -> parsed.path?.let { File(it) }?.takeIf { it.isFile }?.readBytes()
            else -> File(uriOrPath).takeIf { it.isFile }?.readBytes()
        }
    }.getOrNull()

    // --- F8: ReplayGain Track/Album Background Scanner ---

    fun startReplayGainScan(trackIds: List<String>? = null, albumMode: Boolean = true) {
        ensureStarted()
        replayGainScanner.startScan(trackIds, albumMode)
    }

    fun cancelReplayGainScan() {
        replayGainScanner.cancelScan()
    }

    suspend fun analyzeTrackLoudness(track: CoreTrackView): Result<ReplayGainScanItem> {
        awaitStarted()
        return replayGainScanner.analyzeTrack(track)
    }

    // --- F9: Tag/Cover RW Editor & Legacy Encoding Repair ---

    suspend fun readTrackEditableTags(track: CoreTrackView): Result<EditableTrackTags> {
        val uri = editableTrackUri(track)
            ?: return Result.failure(IllegalArgumentException("此曲目不支持标签读取"))
        return tagEditor.readEditableTags(uri, fileNameHint = track.relativePath?.substringAfterLast('/'))
    }

    suspend fun editTrackTagsAndCover(
        track: CoreTrackView,
        patch: TrackTagPatch,
        coverBytes: ByteArray? = null,
        coverMimeType: String? = null
    ): Result<TagEditResult.Success> {
        val uri = editableTrackUri(track)
            ?: return Result.failure(IllegalArgumentException("不支持编辑 CUE/SACD 或网络曲目标签"))
        val fileNameHint = track.relativePath?.substringAfterLast('/')
        return when (val result = tagEditor.writeTagsAndCover(uri, patch, coverBytes, coverMimeType, fileNameHint)) {
            is TagEditResult.Failure -> Result.failure(TagEditException(result.error))
            is TagEditResult.Success -> {
                val artworkChanged = coverBytes != null || patch.removeCoverArt
                refreshTrackAfterTagEdit(track, uri, result.tags, artworkChanged)
                Result.success(result)
            }
        }
    }

    suspend fun batchUpdateAlbumCover(
        tracks: List<CoreTrackView>,
        coverBytes: ByteArray,
        coverMimeType: String? = null,
        onProgress: ((completed: Int, total: Int) -> Unit)? = null
    ): BatchCoverUpdateResult {
        val byUri = LinkedHashMap<String, MutableList<CoreTrackView>>()
        val preFailures = mutableListOf<TagEditResult.Failure>()
        for (track in tracks) {
            val uri = editableTrackUri(track)
            if (uri == null) {
                preFailures += TagEditResult.Failure(
                    track.source ?: track.id,
                    com.twilightecho.android.adapters.tags.TagEditError.UnsupportedFormat(
                        "UNEDITABLE",
                        "不支持批量修改 CUE/SACD 或非本地曲目封面"
                    )
                )
            } else {
                byUri.getOrPut(uri) { mutableListOf() } += track
            }
        }
        val uris = byUri.keys.toList()
        if (uris.isEmpty()) {
            return BatchCoverUpdateResult(tracks.size, emptyList(), preFailures)
        }
        val batch = tagEditor.batchUpdateAlbumCoverStrings(uris, coverBytes, coverMimeType, onProgress)
        val editedIds = LinkedHashSet<String>()
        for (uri in batch.succeeded) {
            val matchingTracks = byUri[uri].orEmpty()
            for (track in matchingTracks) {
                editedIds += track.id
                val native = musicFolderScanner.readFileExtraMetadata(uri)
                val updated = track.copy(
                    hasEmbeddedLyrics = track.hasEmbeddedLyrics || !native?.embeddedLyrics.isNullOrBlank(),
                    embeddedLyricsText = native?.embeddedLyrics?.takeIf { it.isNotBlank() } ?: track.embeddedLyricsText
                )
                val sourceKey = findExistingSourceKey(track)
                localLibrary.upsertTrack(updated, sourceKey = sourceKey, lastModifiedMs = System.currentTimeMillis())
            }
        }
        if (editedIds.isNotEmpty()) {
            localLibrary.notifyTracksEdited(editedIds, artworkChanged = true)
            localLibraryMutex.withLock { refreshLocalCoreLibraryLocked() }
        }
        return BatchCoverUpdateResult(
            total = tracks.size,
            succeeded = batch.succeeded,
            failed = preFailures + batch.failed
        )
    }

    suspend fun previewTrackEncodingRepair(track: CoreTrackView): Result<EncodingRepairPreview> {
        val uri = editableTrackUri(track)
            ?: return Result.failure(IllegalArgumentException("此曲目不支持编码修复预览"))
        return tagEditor.previewEncodingRepair(uri)
    }

    suspend fun repairTrackTagEncoding(track: CoreTrackView, charsetName: String): Result<TagEditResult.Success> {
        val uri = editableTrackUri(track)
            ?: return Result.failure(IllegalArgumentException("不支持修复 CUE/SACD 或网络曲目编码"))
        return when (val result = tagEditor.repairTagEncoding(uri, charsetName)) {
            is TagEditResult.Failure -> Result.failure(TagEditException(result.error))
            is TagEditResult.Success -> {
                refreshTrackAfterTagEdit(track, uri, result.tags, artworkChanged = false)
                Result.success(result)
            }
        }
    }

    private fun editableTrackUri(track: CoreTrackView): String? {
        if (track.cueRange != null || track.id.startsWith("local:cue:") || track.id.startsWith("local:sacd:")) {
            return null
        }
        val raw = track.source?.takeIf { it.isNotBlank() } ?: return null
        if (raw.startsWith("provider://") || raw.startsWith("desktop-stream:") ||
            raw.startsWith("http://") || raw.startsWith("https://")
        ) {
            return null
        }
        return CueSource.audio(SacdTrackSource.decode(raw)?.source ?: raw)
    }

    private suspend fun findExistingSourceKey(track: CoreTrackView): String {
        val fingerprints = localLibrary.getTrackFingerprints()
        for ((sk, fp) in fingerprints) {
            if (fp.tracks.any { it.id == track.id }) return sk
        }
        return LocalLibraryRepository.defaultSourceKeyForTrack(track)
    }

    private suspend fun refreshTrackAfterTagEdit(
        original: CoreTrackView,
        uri: String,
        tags: EditableTrackTags,
        artworkChanged: Boolean
    ) {
        val native = musicFolderScanner.readFileExtraMetadata(uri)
        val details = runCatching { trackMetadataProbe.inspect(original.copy(source = uri)) }.getOrNull()
        val updatedArtist = tags.artist?.takeIf { it.isNotBlank() } ?: original.artist
        val updatedLyrics = tags.lyrics?.takeIf { it.isNotBlank() }
            ?: native?.embeddedLyrics?.takeIf { it.isNotBlank() }
        val updated = original.copy(
            title = tags.title?.takeIf { it.isNotBlank() } ?: original.title,
            artist = updatedArtist,
            artists = if (updatedArtist.isNotBlank()) listOf(updatedArtist) else original.artists,
            album = tags.album?.takeIf { it.isNotBlank() } ?: original.album,
            albumArtist = tags.albumArtist?.takeIf { it.isNotBlank() } ?: original.albumArtist,
            trackNumber = tags.trackNumber ?: original.trackNumber,
            discNumber = tags.discNumber ?: original.discNumber,
            releaseDate = tags.year?.takeIf { it.isNotBlank() } ?: original.releaseDate,
            genre = tags.genre?.takeIf { it.isNotBlank() } ?: original.genre,
            size = details?.fileSize ?: original.size,
            duration = details?.durationSeconds ?: original.duration,
            sampleRate = details?.sampleRate ?: original.sampleRate,
            bitDepth = details?.bitDepth ?: original.bitDepth,
            embeddedLyricsText = updatedLyrics,
            hasEmbeddedLyrics = !updatedLyrics.isNullOrBlank()
        )
        val sourceKey = findExistingSourceKey(original)
        localLibrary.upsertTrack(updated, sourceKey = sourceKey, lastModifiedMs = System.currentTimeMillis())
        localLibrary.notifyTracksEdited(setOf(updated.id), artworkChanged = artworkChanged)
        localLibraryMutex.withLock {
            refreshLocalCoreLibraryLocked()
        }
    }

    // --- F10: M3U/M3U8/PLS Playlist Matching & Local Play Stats ---

    suspend fun exportLocalPlaylist(playlistId: String, format: String): Result<String> {
        awaitStarted()
        return localCoreClient.exportPlaylist(playlistId, format)
    }

    suspend fun importLocalPlaylistDocument(
        playlistId: String?,
        fileName: String,
        contents: String
    ): Result<CorePlaylistImportResult> {
        awaitStarted()
        val prefs = userPreferences.state.value
        val localTracks = (localLibrary.getAllTracks() + offlineDownloads.tracks())
            .distinctBy { it.id }
            .filterNot(prefs::excludesLocalTrack)
        return importLocalPlaylistViaHost(
            coreClient = localCoreClient,
            localTracks = localTracks,
            playlistId = playlistId,
            fileName = fileName,
            contents = contents
        )
    }

    suspend fun importLocalPlaylistBytes(
        playlistId: String?,
        fileName: String,
        bytes: ByteArray
    ): Result<CorePlaylistImportResult> {
        awaitStarted()
        val (decoded, encoding) = LocalPlaylistMatcher.decodeText(bytes)
        val prefs = userPreferences.state.value
        val localTracks = (localLibrary.getAllTracks() + offlineDownloads.tracks())
            .distinctBy { it.id }
            .filterNot(prefs::excludesLocalTrack)
        return importLocalPlaylistViaHost(
            coreClient = localCoreClient,
            localTracks = localTracks,
            playlistId = playlistId,
            fileName = fileName,
            contents = decoded,
            detectedEncoding = encoding
        )
    }

    suspend fun toggleLocalFavorite(track: CoreTrackView): Result<CoreResponseEnvelope> {
        awaitStarted()
        return localCoreClient.toggleFavorite(track.stripEmbeddedLyricsForCore())
    }

    suspend fun createLocalPlaylistWithTracks(
        name: String,
        tracks: List<CoreTrackView>
    ): Result<CoreResponseEnvelope> {
        awaitStarted()
        return localCoreClient.createPlaylistWithTracks(name, tracks.map { it.stripEmbeddedLyricsForCore() })
    }

    suspend fun addTracksToLocalPlaylist(
        playlistId: String,
        tracks: List<CoreTrackView>
    ): Result<CoreResponseEnvelope> {
        awaitStarted()
        return localCoreClient.addTracksToPlaylistWithSnapshots(playlistId, tracks.map { it.stripEmbeddedLyricsForCore() })
    }

    suspend fun setLocalTrackRating(trackId: String, ratingStars: Double): TrackPlayStats =
        playStatsTracker.setRating(trackId, ratingStars)

    suspend fun recordLocalTrackPlay(trackId: String): TrackPlayStats =
        playStatsTracker.recordPlay(trackId)

    suspend fun recordLocalTrackSkip(trackId: String): TrackPlayStats =
        playStatsTracker.recordSkip(trackId)

    // --- F11: Unified Server Login & Streaming Cache Controls ---

    suspend fun loginWithServer(
        pluginId: String,
        address: String,
        username: String,
        password: String
    ): JsonElement = if (pluginId == SmbMusicProvider.PLUGIN_ID) {
        smbProvider.loginWithServer(address, username, password)
    } else {
        plugins.loginWithServer(pluginId, address, username, password)
    }

    suspend fun logoutServer(pluginId: String): Result<Unit> = runCatching {
        if (pluginId == SmbMusicProvider.PLUGIN_ID) {
            smbProvider.logout()
        } else {
            plugins.call(pluginId, "logout")
        }
        Unit
    }

    fun streamingCacheUsageBytes(): Long = plugins.streamingCacheUsageBytes()

    fun clearStreamingCache() = plugins.clearStreamingCache()

    fun updateStreamingCacheLimit(limitBytes: Long) {
        userPreferences.update { it.copy(streamingCacheLimitBytes = limitBytes) }
        plugins.updateStreamingCacheLimit(userPreferences.state.value.streamingCacheLimitBytes)
    }

    // --- F12: ACTION_VIEW External Audio Audition / Import / Enqueue ---

    suspend fun inspectExternalAudio(uriString: String): Result<ExternalAudioInspection> =
        runCatching { externalAudioHelper.inspect(uriString) }

    suspend fun auditionExternalAudio(uriString: String): Result<ExternalAudioResult> = runCatching {
        awaitStarted()
        val inspection = externalAudioHelper.inspect(uriString)
        if (switchableTransport.isRemote) {
            selectPlaybackTarget(phone = true).getOrThrow()
        }
        val queueTrack = inspection.track.stripEmbeddedLyricsForCore()
        val replaceResult = localCoreClient.executeCommand(
            CoreTypedCommand.ReplaceQueue(
                tracks = listOf(queueTrack),
                startIndex = 0,
                play = false
            )
        )
        if (replaceResult is CoreResult.Failure) {
            throw IllegalStateException(replaceResult.error.message)
        }
        val playResult = requestFocusAndPlay(0.0)
        if (playResult is CoreResult.Failure) {
            throw IllegalStateException(playResult.error.message)
        }
        ExternalAudioResult(
            track = inspection.track,
            importedToLibrary = false,
            addedToQueue = true
        )
    }

    suspend fun importOrEnqueueExternalAudio(
        uriString: String,
        importToLibrary: Boolean,
        addToQueue: Boolean,
        playNow: Boolean = false
    ): Result<ExternalAudioResult> = runCatching {
        awaitStarted()
        val inspected = externalAudioHelper.inspect(uriString)
        var finalTrack = inspected.track

        if (importToLibrary) {
            val persisted = externalAudioHelper.persistForImport(inspected)
            finalTrack = persisted.track
            val sourceKey = finalTrack.source ?: finalTrack.id
            localLibraryMutex.withLock {
                localLibrary.upsertTrack(
                    track = finalTrack,
                    sourceKey = sourceKey,
                    lastModifiedMs = finalTrack.addedAt ?: System.currentTimeMillis()
                )
                refreshLocalCoreLibraryLocked()
            }
        }

        if (addToQueue) {
            if (playNow && switchableTransport.isRemote) {
                selectPlaybackTarget(phone = true).getOrThrow()
            }
            val queueTrack = finalTrack.stripEmbeddedLyricsForCore()
            localCoreClient.reconcileState()
            val currentQueue = localCoreClient.snapshot.value?.queue
            if (currentQueue == null || currentQueue.total == 0) {
                val replaceRes = localCoreClient.executeCommand(
                    CoreTypedCommand.ReplaceQueue(
                        tracks = listOf(queueTrack),
                        startIndex = 0,
                        play = false
                    )
                )
                if (replaceRes is CoreResult.Failure) {
                    throw IllegalStateException(replaceRes.error.message)
                }
                if (playNow) {
                    val playRes = requestFocusAndPlay(0.0)
                    if (playRes is CoreResult.Failure) {
                        throw IllegalStateException(playRes.error.message)
                    }
                }
            } else {
                val editRes = localCoreClient.executeCommand(
                    CoreTypedCommand.QueueEdit(
                        id = currentQueue.id,
                        revision = currentQueue.revision,
                        edit = CoreQueueEdits.insertTracks(
                            tracks = listOf(queueTrack),
                            afterEntryId = currentQueue.occurrenceId
                        )
                    )
                )
                if (editRes is CoreResult.Failure) {
                    throw IllegalStateException(editRes.error.message)
                }
                if (playNow) {
                    val updatedQueue = localCoreClient.snapshot.value?.queue ?: currentQueue
                    val targetOffset = if (currentQueue.occurrenceId != null) {
                        (currentQueue.index + 1).coerceAtLeast(0)
                    } else {
                        (updatedQueue.total - 1).coerceAtLeast(0)
                    }
                    val window = localCoreClient.queryQueueWindow(offset = targetOffset, limit = 10).getOrNull()
                    val inserted = window?.items?.firstOrNull { it.track?.id == queueTrack.id }
                        ?: window?.items?.firstOrNull()
                    if (inserted != null) {
                        localCoreClient.executeCommand(
                            CoreTypedCommand.SelectQueueIndex(
                                id = updatedQueue.id,
                                revision = updatedQueue.revision,
                                index = inserted.index,
                                occurrenceId = inserted.occurrenceId
                            )
                        )
                    }
                    val playRes = requestFocusAndPlay(0.0)
                    if (playRes is CoreResult.Failure) {
                        throw IllegalStateException(playRes.error.message)
                    }
                }
            }
        }

        ExternalAudioResult(
            track = finalTrack,
            importedToLibrary = importToLibrary,
            addedToQueue = addToQueue
        )
    }

    private suspend fun collectLocalQueueEntryIds(
        total: Int,
        predicate: (com.twilightecho.android.coreclient.CoreQueueEntryView) -> Boolean
    ): List<String> {
        val entryIds = ArrayList<String>()
        var offset = 0
        while (offset < total) {
            val window = localCoreClient.queryQueueWindow(offset = offset, limit = 200).getOrNull() ?: break
            if (window.items.isEmpty()) break
            window.items.forEach { entry ->
                if (predicate(entry)) entryIds += entry.occurrenceId
            }
            offset += window.items.size
        }
        return entryIds.distinct()
    }

    /** Probes local audio file headers and tags on demand for the track info / tags sheet. */
    suspend fun inspectTrackMetadata(track: CoreTrackView): TrackInspectionDetails =
        trackMetadataProbe.inspect(track)

    /** Keeps read access to a folder from the system folder picker; the next scan reads it. */
    fun addMusicFolder(uri: String): Result<Unit> =
        runCatching { musicFolderScanner.add(uri) }.also { mutableMusicFolders.value = musicFolderScanner.folders() }

    /** Gives up a folder's access; its songs leave the library at the next scan. */
    fun removeMusicFolder(uri: String) {
        musicFolderScanner.remove(uri)
        mutableMusicFolders.value = musicFolderScanner.folders()
    }

    /**
     * Requests Android AudioFocus prior to user-initiated playback when in [CoreOperatingMode.StandaloneLocal]
     * mode, or directly forwards `Play` to the PC Desktop Core when in [CoreOperatingMode.RemoteDesktopCore] mode.
     */
    suspend fun requestFocusAndPlay(positionSeconds: Double? = null): CoreResult<JsonObject> {
        return playOnClient(primaryCoreClient, !switchableTransport.isRemote, positionSeconds)
    }

    suspend fun requestSystemFocusAndPlay(): CoreResult<JsonObject> =
        playOnClient(mediaSessionCoreClient, !systemMediaTransport.isRemote, null)

    private suspend fun playOnClient(client: CoreClient, phone: Boolean, positionSeconds: Double?): CoreResult<JsonObject> {
        ensureStarted()
        if (!phone) {
            return client.executeCommand(CoreTypedCommand.Play(positionSeconds))
        }
        if (audioFocusCoordinator.requestPlaybackFocus()) {
            return client.executeCommand(CoreTypedCommand.Play(positionSeconds))
        }
        return CoreResult.Failure(com.twilightecho.android.coreclient.CoreErrorView(
            com.twilightecho.android.coreclient.CoreErrorCode.FAILED, "未获得手机音频焦点，请重试"), "epoch-boot")
    }

    /**
     * Platform Safety Brake (Section 5.4):
     * 1. Immediately brakes native audio output (`emergencyBrakePause()`) when required in local standalone mode.
     * 2. Reports the interruption reason and transient flag back to the local Music Core.
     */
    private fun handlePlatformInterruption(reason: PlatformInterruptionReason) {
        // Taking the USB audio driver away from AudioManager can emit NOISY.
        // Direct-output loss is reported by libusb, independently of system routes.
        if (reason == PlatformInterruptionReason.AUDIO_BECOMING_NOISY && nativeAudioEngine.isUsbDirectOutputSelected) return
        if (!reason.isTransient) noteUserPlaybackChange()
        if (reason.shouldImmediateBrakePause) {
            nativeAudioEngine.emergencyBrakePause()
        }
        focusActions.trySend {
            platformPauses.incrementAndGet()
            try {
                localCoreClient.executeCommand(
                    CoreTypedCommand.PlatformInterruption(
                        reason = reason.wireReason,
                        shouldPause = reason.shouldImmediateBrakePause,
                        transientCanResume = reason.isTransient
                    )
                )
            } finally {
                platformPauses.decrementAndGet()
            }
        }
    }

    private fun noteUserPlaybackChange() {
        userPlaybackRevision.incrementAndGet()
        audioFocusCoordinator.cancelPendingResume()
    }

    private fun handleAudioFocusRegained(shouldResumeTransient: Boolean) {
        if (!shouldResumeTransient) return
        val revision = userPlaybackRevision.get()
        focusActions.trySend {
            // Check whether Music Core is still in a resumable paused state before resuming
            val currentState = nativeAudioEngine.getSnapshot().state
            if (revision == userPlaybackRevision.get() && currentState == "paused") {
                localCoreClient.executeCommand(CoreTypedCommand.Play(null))
            }
        }
    }

    private fun handleDuckVolumeChange(ducked: Boolean) {
        focusActions.trySend {
            nativeAudioEngine.setDucked(ducked)
        }
    }

    override fun close() {
        if (closed.compareAndSet(false, true)) {
            startup.cancel()
            desktopDiscovery.stop()
            desktopWatchers.values.forEach { it.cancel() }
            desktopWatchers.clear()
            indexSyncJobs.values.forEach { it.cancel() }
            indexSyncJobs.clear()
            artworkSyncJobs.values.forEach { it.cancel() }
            artworkSyncJobs.clear()
            connections.values.forEach { it.transport.close() }
            connections.clear()
            replayGainScanner.cancelScan()
            sleepTimer.close()
            audioFocusCoordinator.close()
            focusActions.close()
            outputRouteSubscription.cancel()
            outputRouteUpdates.cancel()
            audioDeviceAdapter.close()
            runtimeHost.close()
            nativeAudioEngine.close()
            nativeMetadataReader.close()
            plugins.close()
            resourceAccessAdapter.close()
            runCatching { localDatabase.close() }
            hostScope.cancel()
        }
    }

    companion object {
        private val USER_STOP_COMMANDS = setOf(CoreTypedCommand.Pause.name, CoreTypedCommand.Stop.name)
        private val DIGITS_ONLY = Regex("^[0-9]+$")
        private const val NCM_PROVIDER = "ncm"
        private const val NCM_PROVIDER_PLUGIN = "com.twilightecho.provider.ncm"
        private const val NCM_MATCH_CANDIDATES = 5
        private const val MAX_NCM_FALLBACK_CACHE = 512
        private const val NEGATIVE_NCM_CACHE_TTL_MS = 120_000L
        private const val MAX_CONSECUTIVE_FALLBACK_SKIPS = 8
        private const val INITIAL_ARTWORK_PREWARM_LIMIT = 48
        private const val ARTWORK_SYNC_BATCH_SIZE = 8
        private const val ARTWORK_SYNC_SPACING_MS = 2_000L
        private const val ARTWORK_SYNC_MAX_FAILURES = 3
        private const val INDEX_PAGE_SIZE = 200
        private const val INDEX_REQUEST_SPACING_MS = 3_000L
        private const val INDEX_MAX_FAILURES = 4
        private const val INDEX_PAGES_PER_SAVE = 10
        private const val INDEX_RESYNC_DELAY_MS = 15_000L
        /** Waits before each attempt to reconnect last session's computer, e.g. while Wi-Fi comes up. */
        private val RECONNECT_DELAYS_MS = longArrayOf(0L, 5_000L, 30_000L)

        @Volatile
        private var instance: AndroidPlaybackHost? = null

        fun getInstance(context: Context): AndroidPlaybackHost {
            return instance ?: synchronized(this) {
                instance ?: AndroidPlaybackHost(context.applicationContext).also { created ->
                    created.ensureStarted()
                    instance = created
                }
            }
        }
    }
}
