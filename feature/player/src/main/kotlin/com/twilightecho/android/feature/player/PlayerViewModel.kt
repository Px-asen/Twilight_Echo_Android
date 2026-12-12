package com.twilightecho.android.feature.player

import android.os.SystemClock
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.twilightecho.android.adapters.MusicFolder
import com.twilightecho.android.coreclient.CoreAlbumCollectionView
import com.twilightecho.android.coreclient.CoreArtistCollectionView
import com.twilightecho.android.coreclient.CoreBookmarkView
import com.twilightecho.android.coreclient.CoreClient
import com.twilightecho.android.coreclient.CoreErrorCode
import com.twilightecho.android.coreclient.CoreEqConfigView
import com.twilightecho.android.coreclient.CoreAudioEditReceipt
import com.twilightecho.android.coreclient.commitAudioEdit
import com.twilightecho.android.coreclient.withSavedDspScene
import com.twilightecho.android.coreclient.toggleHomePlaylistPin
import com.twilightecho.android.coreclient.CoreDspConfig
import com.twilightecho.android.coreclient.CoreDspStatus
import com.twilightecho.android.coreclient.CoreDspScene
import com.twilightecho.android.coreclient.DefaultCoreClient
import com.twilightecho.android.coreclient.CoreLyricsView
import com.twilightecho.android.coreclient.CoreOperatingMode
import com.twilightecho.android.coreclient.LibrarySource
import com.twilightecho.android.coreclient.CatalogTrackReferences
import com.twilightecho.android.coreclient.CorePlaylistView
import com.twilightecho.android.coreclient.CoreQueueEdits
import com.twilightecho.android.coreclient.CoreQueueEntryView
import com.twilightecho.android.coreclient.CoreQueueWindowView
import com.twilightecho.android.coreclient.CoreSnapshot
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.coreclient.SacdTrackSource
import com.twilightecho.android.coreclient.CoreTypedCommand
import com.twilightecho.android.coreclient.CoreResult
import com.twilightecho.android.coreclient.TrackInspectionDetails
import com.twilightecho.android.coreclient.CatalogEntity
import com.twilightecho.android.coreclient.CatalogSource
import com.twilightecho.android.coreclient.RemoteConnectionPhase
import com.twilightecho.android.coreclient.PlayMode
import com.twilightecho.android.coreclient.DesktopCoreDevice
import com.twilightecho.android.coreclient.DesktopAudioSnapshot
import com.twilightecho.android.coreclient.DesktopDiscoveryState
import com.twilightecho.android.coreclient.DesktopMediaReference
import com.twilightecho.android.coreclient.mergeDesktopDevices
import com.twilightecho.android.coreclient.withScene
import com.twilightecho.android.coreclient.TrackArtworkPage
import com.twilightecho.android.coreclient.TrackArtworkPreview
import com.twilightecho.android.playbackhost.AndroidPlaybackHost
import com.twilightecho.android.playbackhost.NcmFallbackUri
import com.twilightecho.android.playbackhost.offlineNcmFallbackTrack
import com.twilightecho.android.plugins.ProviderLyrics
import com.twilightecho.android.plugins.parseProviderSource
import com.twilightecho.android.nativeintegration.usb.AndroidUsbDirectHost
import com.twilightecho.android.nativeintegration.usb.UsbHardwareControlId
import com.twilightecho.android.ui.components.formatDurationSeconds
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.NonCancellable
import kotlinx.serialization.json.*

data class AudioDiagnosticsUiModel(
    val codec: String = "",
    val sourceSampleRateHz: Int = 0,
    val sourceBitDepth: Int = 0,
    val outputBackend: String = "",
    val actualSampleRateHz: Int = 0,
    val actualBitDepth: Int = 0,
    val outputPerfect: Boolean = false,
    val perfectReason: String? = null,
    val perfectReasonCode: String? = null,
    val exclusive: Boolean = false,
    val deviceName: String? = null,
    val latencyMs: Double = 0.0,
    val bufferFrames: Int = 0,
    val dspActive: Boolean = false,
    val gaplessActive: Boolean = false,
    val preloadReady: Boolean = false,
    val crossfadeMixActive: Boolean = false,
    val crossfadeBlockedReason: String? = null,
    val autoMixMode: String = "off",
    val autoMixState: String = "off",
    val autoMixReason: String = "",
    val autoMixStrategy: String = "",
    val autoMixDurationSeconds: Double = 0.0,
    val actualSampleFormat: String? = null,
    val requestedSampleRateHz: Int = 0,
    val usbPcmPreferenceAccepted: Boolean = false,
    val usbPcmFormatMatched: Boolean = false,
    val requestedSampleFormat: String? = null,
    val hardwareSampleRateHz: Int = 0,
    val hardwareBitDepth: Int = 0,
    val hardwareSampleFormat: String? = null,
    val sourceChannels: Int = 0,
    val actualChannels: Int = 0,
    val hardwareChannels: Int = 0,
    /** The phone's Bluetooth link while it plays to a Bluetooth output: "a2dp", "le_audio" or "call". */
    val bluetoothProfile: String = "",
    val isDsd: Boolean = false,
    val dsdMode: String? = null,
    val dsdRate: Int = 0,
    val actualDsdRate: Int = 0,
    val dsdConversion: String? = null,
    val dsdConversionReason: String? = null,
    val transportSampleRateHz: Int = 0,
    val semanticSampleRateHz: Int = 0
)

data class AudioOutputDeviceUi(val id: String, val name: String, val sampleRates: List<Int> = emptyList(),
    val dopConfirmationKey: String = "")

enum class LibrarySectionTab(val label: String) {
    SONGS("歌曲"),
    ALBUMS("专辑"),
    ARTISTS("艺术家"),
    PLAYLISTS("歌单"),
    STREAMING("流媒体")
}

enum class MainDestinationTab(val label: String) {
    HOME("首页"),
    LIBRARY("音乐库"),
    SEARCH("搜索"),
    /** Shown only while a computer's Core is the playback target; see [zonesTabAvailable]. */
    ZONES("声区"),
    SETTINGS("设置")
}

/** The 声区 tab exists only while the phone controls a computer's Core (the desktop audio sheet's condition). */
fun zonesTabAvailable(mode: CoreOperatingMode): Boolean = mode is CoreOperatingMode.RemoteDesktopCore

enum class SearchFilterCategory(val label: String) {
    ALL("全部"),
    LOSSLESS("无损"),
    FAVORITES("收藏")
}

data class PlayerUiState(
    val sleepTimer: com.twilightecho.android.coreclient.CoreSleepTimerState = com.twilightecho.android.coreclient.CoreSleepTimerState(),
    val sleepTimerOpen: Boolean = false,
    val sleepTimerBusy: Boolean = false,
    val sleepTimerError: String? = null,
    val epoch: String = "epoch-boot",
    val sequence: Long = 0L,
    val queueRevision: Long = 0L,
    val isPlaying: Boolean = false,
    /** Immediate button feedback while the Core acknowledges a play/pause request. */
    val requestedPlaying: Boolean? = null,
    val playbackState: String = "stopped",
    val currentTrack: CoreTrackView? = null,
    val anchorPositionSeconds: Double = 0.0,
    val anchorMonotonicMs: Long = 0L,
    val displayedPositionSeconds: Double = 0.0,
    val durationSeconds: Double = 0.0,
    val playbackRate: Double = 1.0,
    val volume: Double = 1.0,
    val playMode: PlayMode = PlayMode.SEQUENCE,
    val diagnostics: AudioDiagnosticsUiModel = AudioDiagnosticsUiModel(),
    val queueItems: List<CoreQueueEntryView> = emptyList(),
    val queueId: String = "default",
    val queueTotal: Int = 0,
    val isLoadingQueue: Boolean = false,
    val queueError: String? = null,
    val currentQueueIndex: Int = 0,
    val activeMainTab: MainDestinationTab = MainDestinationTab.HOME,
    val isImmersivePlayerOpen: Boolean = false,
    val activeSearchFilter: SearchFilterCategory = SearchFilterCategory.ALL,
    val isQueueDrawerOpen: Boolean = false,
    val isLyricsMode: Boolean = false,
    val isLibrarySheetOpen: Boolean = false,
    val isEqSheetOpen: Boolean = false,
    val activeLibraryTab: LibrarySectionTab = LibrarySectionTab.SONGS,
    val favoriteTrackIds: List<String> = emptyList(),
    val isCurrentTrackFavorite: Boolean = false,
    val isFavoriteBusy: Boolean = false,
    val currentTrackBookmarks: List<CoreBookmarkView> = emptyList(),
    val playlists: List<CorePlaylistView> = emptyList(),
    val albums: List<CoreAlbumCollectionView> = emptyList(),
    val artists: List<CoreArtistCollectionView> = emptyList(),
    val eqConfig: CoreEqConfigView = CoreEqConfigView(),
    val dspStatus: CoreDspStatus = CoreDspStatus(),
    val audioLevels: List<Float> = emptyList(),
    val audioDevices: List<AudioOutputDeviceUi> = emptyList(),
    val activeOutputSampleRates: List<Int> = emptyList(),
    val audioMonitorError: String? = null,
    val newPlaylistNameDraft: String = "",
    val currentLyrics: CoreLyricsView? = null,
    val activeLyricIndex: Int = -1,
    val libraryTrackCount: Int = 0,
    val libraryTracks: List<CoreTrackView> = emptyList(),
    val isLoadingLibrary: Boolean = true,
    val libraryError: String? = null,
    val searchQuery: String = "",
    val searchResults: List<CoreTrackView> = emptyList(),
    val isSearching: Boolean = false,
    val searchError: String? = null,
    val searchSource: SearchSource = SearchSource.LIBRARY,
    val librarySearchCategory: SearchCategory = SearchCategory.SONGS,
    val searchProviders: List<SearchProviderOption> = emptyList(),
    val providerSearch: ProviderSearchState = ProviderSearchState(),
    val ncmSearch: NcmSearchState = NcmSearchState(),
    val isScanningLocalMusic: Boolean = false,
    val scanStatusMessage: String? = null,
    /** Folders that could not be read and CUE sheets that split nothing, each with why. */
    val scanDetails: List<String> = emptyList(),
    val musicFolders: List<MusicFolder> = emptyList(),
    val operatingMode: CoreOperatingMode = CoreOperatingMode.StandaloneLocal,
    val librarySource: LibrarySource = LibrarySource.Phone,
    val isRemoteCoreSheetOpen: Boolean = false,
    val remoteHostInput: String = "",
    val remotePinInput: String = "",
    val isConnectingRemoteCore: Boolean = false,
    val desktopDiscovery: DesktopDiscoveryState = DesktopDiscoveryState(),
    val connectingDesktopId: String? = null,
    val waitingForDesktopApproval: Boolean = false,
    /** Six digits the desktop's approval prompt shows too; they differ if someone sits in between. */
    val desktopApprovalCode: String? = null,
    val remoteStatusMessage: String? = null,
    val errorBanner: String? = null,
    val desktopLibrary: DesktopBrowseState = DesktopBrowseState(),
    val desktopEntityEditor: DesktopEntityEditorState = DesktopEntityEditorState(),
    val desktopQueue: DesktopQueueState = DesktopQueueState(),
    val desktopDspLibrary: DesktopDspLibraryState = DesktopDspLibraryState(),
    val desktopPlugins: DesktopPluginsState = DesktopPluginsState(),
    val offlineDownloads: com.twilightecho.android.playbackhost.OfflineDownloadState = com.twilightecho.android.playbackhost.OfflineDownloadState(),
    val offlineDownloadsOpen: Boolean = false,
    val desktopLibraryQueue: DesktopQueueState = DesktopQueueState(),
    val desktopWorkspace: DesktopLibraryWorkspaceState = DesktopLibraryWorkspaceState(),
    val desktopAudio: DesktopAudioSnapshot? = null,
    val desktopZoneSessions: List<com.twilightecho.android.coreclient.DesktopZoneSession> = emptyList(),
    val desktopZonesError: String? = null,
    val desktopSyncGroups: com.twilightecho.android.coreclient.DesktopSyncGroups? = null,
    val desktopGroupsError: String? = null,
    val desktopAudioOpen: Boolean = false,
    val desktopAudioBusy: Boolean = false,
    val desktopAudioError: String? = null,
    val desktopAudioNotice: String? = null,
    val libraryArtist: LibraryArtistProfile = LibraryArtistProfile(),
    val libraryArtistProfiles: Map<String, LibraryArtistProfile> = emptyMap(),
    val streaming: StreamingUiState = StreamingUiState(),
    val homeProviders: List<HomeProviderOption> = emptyList(),
    val activeHomePluginId: String = NCM_PLUGIN_ID,
    val providerHome: ProviderHomeUiState = ProviderHomeUiState(),
    val remoteConnectionPhase: RemoteConnectionPhase = RemoteConnectionPhase.CLOSED,
    /** Whose songs the library lists: [LIBRARY_ALL], [LIBRARY_PHONE] or a computer's server ID. */
    val libraryDevice: String = LIBRARY_ALL,
    /** Empty until the phone knows a computer, so a phone-only library needs no device menu. */
    val libraryDevices: List<LibraryDeviceOption> = emptyList(),
    /** Every song once across all devices; search and playlists read from here. */
    val allTracks: List<CoreTrackView> = emptyList(),
    /** Songs stored on this phone, whichever device the library shows. */
    val phoneTrackCount: Int = 0,
    /** IDs of songs in this phone's local music library. */
    val phoneTrackIds: Set<String> = emptySet(),
    /** Active track metadata / tags inspection state for the info bottom sheet. */
    val inspectedTrack: TrackInspectionUiState? = null,
    val disconnectPrompt: DisconnectPrompt? = null,
    /** Home is the streaming page, so it only exists while a streaming provider is enabled; null until known. */
    val homeAvailable: Boolean? = true,
    val preferences: com.twilightecho.android.coreclient.UserPreferences = com.twilightecho.android.coreclient.UserPreferences(),
    val isImportingBackground: Boolean = false,
    val outputPreset: com.twilightecho.android.coreclient.OutputPresetStatus = com.twilightecho.android.coreclient.OutputPresetStatus()
) {
    val isDesktopLibrary: Boolean get() = librarySource is LibrarySource.Desktop
    val isNcmHomeActive: Boolean
        get() = activeHomePluginId == NCM_PLUGIN_ID || homeProviders.none { it.pluginId == activeHomePluginId }
    /** The library shows exactly one connected computer, whose own albums and artists can be browsed. */
    val desktopCatalogMode: Boolean get() =
        (librarySource as? LibrarySource.Desktop)?.let { it.connected && it.serverId == libraryDevice } == true
    val interpolatedPositionSec: Double
        get() = displayedPositionSeconds
    val playbackButtonPlaying: Boolean get() = requestedPlaying ?: (isPlaying || playbackState == "buffering")
}

/** A song on a computer that cannot be reached right now, and the ways to still hear it. */
data class DisconnectPrompt(
    val track: CoreTrackView, val serverId: String, val hostLabel: String,
    val streamingFallback: Boolean = false, val searching: Boolean = false,
    val match: CoreTrackView? = null, val reconnecting: Boolean = false,
    val listCount: Int = 1
)

/** State of the on-demand track metadata & audio header inspector sheet. */
data class TrackInspectionUiState(
    val track: CoreTrackView,
    val sourceLabel: String,
    val details: TrackInspectionDetails? = null,
    val loading: Boolean = false
)

private data class LibraryInputs(val phone: LibraryContent, val desktops: List<DesktopShelf>, val device: String)

/** What the user tried to play when the song's computer was offline, replayed after reconnecting or confirming NCM fallback. */
private class PendingPlay(
    val tracks: List<CoreTrackView>,
    val startId: String,
    val owners: Map<String, String>,
    val playNextOnly: Boolean = false
)

/** The desktop accepts at most this many songs in one queue replacement. */
private const val DESKTOP_QUEUE_LIMIT = 200
private const val RECONNECT_WAIT_MS = 5_000L
private const val FALLBACK_PREWARM_LIMIT = 24
private const val FALLBACK_PREWARM_SPACING_MS = 350L
private val NCM_DIGITS_REGEX = Regex("^[0-9]+$")

/**
 * Unidirectional Data Flow (UDF) ViewModel for the Player screen (Section 11.1, 13.5 + Phase 2).
 *
 * Projects `CoreSnapshot` + `CoreQueueWindowView` into `StateFlow<PlayerUiState>`, performs
 * monotonic display interpolation + real-time active lyric line tracking when `isPlaying == true`,
 * and dispatches Phase 2 Local MediaStore scanning, song search, favorites, and bookmarks.
 */
class PlayerViewModel(
    private val playbackHost: AndroidPlaybackHost,
    private val coreClient: CoreClient = playbackHost.primaryCoreClient
) : ViewModel() {

    private val _uiState = MutableStateFlow(PlayerUiState(homeAvailable = null, preferences = playbackHost.userPreferences.state.value))
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()
    internal val pluginPresenter = PluginPresenter(viewModelScope, playbackHost.plugins)
    internal val streamingPresenter = StreamingPresenter(viewModelScope) { method, args ->
        if (method == "fetchPlaylistTracksPage") playbackHost.plugins.browseNcmPlaylistPage(args)
        else playbackHost.plugins.call(NCM_PLUGIN_ID, method, args)
    }
    internal val providerHomePresenter = ProviderHomePresenter(
        scope = viewModelScope,
        describeProvider = playbackHost.plugins::provider,
        callProvider = playbackHost.plugins::call,
        runCommand = playbackHost.plugins::command
    )
    private val ncmSearch = NcmSearchPresenter(viewModelScope) { method, args ->
        playbackHost.plugins.call(NCM_PLUGIN_ID, method, args)
    }
    internal val providerSearchPresenter = ProviderSearchPresenter(viewModelScope, playbackHost.plugins::call)
    // The phone's own songs; computer songs come from the lists the playback host remembers per computer.
    private val libraryLoader = LibraryContentLoader(viewModelScope, awaitReady = playbackHost::awaitStarted,
        search = { playbackHost.phoneLibraryClient.searchTracks(it) })
    private val desktopLibrary = DesktopLibraryPresenter(viewModelScope, playbackHost.desktopLibrary, ::desktopArtwork)
    private val libraryArtist = LibraryArtistPresenter(viewModelScope) { artist ->
        val online = playbackHost.connectedDesktops.value
        val visible = _uiState.value.libraryTracks
        val device = _uiState.value.libraryDevice
        val desktops = playbackHost.desktopLibraries.value
        val target = withContext(Dispatchers.Default) {
            desktops.asSequence().filter { it.serverId in online && (device == LIBRARY_ALL || device == it.serverId) }
                .map { it.serverId to desktopArtistSources(artist, visible, it.tracks) }
                .firstOrNull { it.second.isNotEmpty() }
        }
        if (target == null) Result.success(null)
        else playbackHost.desktopArtistMetadata(target.first, target.second, artist.name)
    }
    private val libraryDevice = MutableStateFlow(LIBRARY_ALL)
    private val desktopQueue = DesktopQueuePresenter(viewModelScope, playbackHost.desktopQueues)
    private val desktopDspLibrary = DesktopDspLibraryPresenter(viewModelScope, playbackHost.desktopDspLibrary)
    private val desktopPlugins = DesktopPluginsPresenter(viewModelScope, playbackHost.desktopPlugins)
    fun onOfflineDownloadsOpen(open: Boolean) { _uiState.update { it.copy(offlineDownloadsOpen = open) } }
    fun onDownloadTrack(track: CoreTrackView) {
        val server = ownerOf(track) ?: return
        viewModelScope.launch {
            try { playbackHost.downloadDesktopTrack(server, track); onOfflineDownloadsOpen(true) }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { banner(error.message ?: "无法开始下载") }
        }
    }
    fun onOfflineDownloadAction(id: String, action: String) {
        viewModelScope.launch {
            try {
                if (action == "play") {
                    val track = playbackHost.offlineDownloads.state.value.items.firstOrNull { it.id == id }?.let(playbackHost.offlineDownloads::track) ?: error("下载文件不可用")
                    playbackHost.selectPlaybackTarget(true).getOrThrow()
                    onPlayTracks(listOf(track), track.id)
                } else withContext(Dispatchers.IO) { when (action) {
                    "resume" -> playbackHost.resumeOfflineDownload(id)
                    "pause" -> playbackHost.offlineDownloads.pause(id)
                    "remove" -> playbackHost.removeOfflineDownload(id)
                    else -> error("未知下载操作")
                } }
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { banner(error.message ?: "下载操作失败") }
        }
    }
    fun onMobileNetworkPreferences(value: com.twilightecho.android.coreclient.MobileNetworkPreferences) {
        viewModelScope.launch(Dispatchers.IO) { playbackHost.userPreferences.update { it.copy(mobileNetwork = value.normalized()) } }
    }
    fun onDesktopExternalUrl(serverId: String, input: String) {
        viewModelScope.launch {
            try {
                val address = input.trim().takeIf { it.isNotEmpty() }?.let { com.twilightecho.android.coreclient.RemoteNetworkCoreTransport.normalizeBaseUrl(it) }
                withContext(Dispatchers.IO) { playbackHost.userPreferences.update { preferences -> preferences.copy(
                    desktopExternalUrls = if (address == null) preferences.desktopExternalUrls - serverId else preferences.desktopExternalUrls + (serverId to address)) } }
            } catch (error: Exception) { banner(error.message ?: "地址无效") }
        }
    }
    fun onConnectExternalDesktop(device: DesktopCoreDevice) {
        val address = playbackHost.userPreferences.state.value.desktopExternalUrls[device.id] ?: return
        onSelectDesktop(device.copy(baseUrl = address))
    }
    val desktopPluginsActions get() = desktopPlugins.actions
    fun onOpenDesktopPlugins() {
        val source = playbackHost.librarySource.value as? LibrarySource.Desktop ?: return
        desktopPlugins.open(source.hostLabel)
    }
    val desktopDspLibraryActions get() = desktopDspLibrary.actions
    fun onOpenDesktopDspLibrary(zone: String, name: String) = desktopDspLibrary.open(zone, name)
    private val desktopLibraryQueue: DesktopQueuePresenter = DesktopQueuePresenter(viewModelScope, playbackHost.desktopLibraryQueues,
        playbackHost.desktopLibraryManagement) { desktopWorkspace.refresh() }
    private val desktopWorkspace: DesktopLibraryWorkspacePresenter = DesktopLibraryWorkspacePresenter(viewModelScope, playbackHost.desktopLibraryManagement,
        playbackHost.desktopLibraryQueues,
        playSelection = { captured, selection ->
            if (!desktopQueue.state.value.writing) {
                desktopQueue.close(); desktopLibraryQueue.open(selection = selection, expected = captured)
            }
        }, addSelection = { playlist, revision, captured -> desktopLibraryQueue.openPlaylist(playlist, revision, captured) })
    val desktopWorkspaceActions get() = desktopWorkspace.actions
    fun onOpenDesktopWorkspace() {
        val source = playbackHost.librarySource.value as? LibrarySource.Desktop ?: return
        desktopWorkspace.open(source.hostLabel)
    }
    val desktopQueueActions get() = desktopQueue.actions
    val desktopLibraryQueueActions get() = desktopLibraryQueue.actions
    fun onOpenDesktopQueue(kind: String, id: String) {
        if (desktopLibraryQueue.state.value.writing) return
        desktopLibraryQueue.close()
        desktopQueue.open(kind, id)
    }
    fun onPlaySourceTo(source: CatalogSource, revision: Long, captured: com.twilightecho.android.coreclient.DesktopLibraryScope) {
        if (desktopQueue.state.value.writing) return
        desktopQueue.close()
        desktopLibraryQueue.open(selection = com.twilightecho.android.coreclient.catalogQueueSelection(revision, listOf(source.id)), expected = captured)
    }
    private val desktopEntityEditor = DesktopEntityEditorPresenter(viewModelScope, playbackHost.desktopLibraryManagement) {
        desktopLibrary.refreshCurrent()
        libraryArtist.reset()
    }
    val entityEditorActions = DesktopEntityEditorActions(
        open = { entity ->
            val source = playbackHost.librarySource.value as? LibrarySource.Desktop
            if (source != null) desktopEntityEditor.open(entity, source.hostLabel)
        },
        close = desktopEntityEditor::close, refresh = desktopEntityEditor::refresh,
        target = desktopEntityEditor::selectTarget, rate = desktopEntityEditor::rate,
        prefer = desktopEntityEditor::prefer, tag = desktopEntityEditor::tag,
        tagName = desktopEntityEditor::tagNameDraft, createTag = desktopEntityEditor::createTag,
        introductionDraft = desktopEntityEditor::introductionDraft, introduction = desktopEntityEditor::introduction,
        source = desktopEntityEditor::source, artwork = desktopEntityEditor::artwork
    )
    private val searchText = MutableStateFlow("")
    private val sharedTracks = MutableStateFlow<List<CoreTrackView>>(emptyList())
    /** Remembered computer songs by ID → the computer they live on. */
    @Volatile private var trackOwners: Map<String, String> = emptyMap()
    private var phoneLibraryRevision: String? = null
    private var pendingPlay: PendingPlay? = null
    private var promptJob: Job? = null
    private var queueJob: Job? = null
    private var playTracksJob: Job? = null
    private var offlineFallbackJob: Job? = null
    private var fallbackPrewarmJob: Job? = null
    private var playTracksRequest = 0L
    private var desktopConnectJob: Job? = null
    private val confirmedOfflineFallbackDesktops: MutableSet<String> =
        java.util.Collections.synchronizedSet(HashSet())
    private var sourceGeneration = 0L
    private var loadedSource: String? = null
    private var lastPresentationRevision: Long? = null
    private var libraryArtistRevisions: Pair<Long?, Long?>? = null
    private var loadedLibrary: String? = null
    // Output presets edit the same config from the playback host.
    private val audioSettingsMutex: Mutex get() = playbackHost.audioConfigMutex
    private var audioMonitorJob: Job? = null
    private var presentationActive = false
    private var playPauseRequest = 0L
    private val playPauseMutex = Mutex()
    private var seekRequest = 0L
    private val seekMutex = Mutex()
    @Volatile private var pendingSeek: PendingSeekHold? = null
    private var progressTimeline: String? = null
    private var bufferingFloor: Double? = null

    fun onSleepTimerOpen(open: Boolean) { _uiState.update { it.copy(sleepTimerOpen = open, sleepTimerError = null) } }
    fun onStartSleepCountdown(minutes: Int, finish: Boolean) = sleepEdit { playbackHost.sleepTimer.countdown(minutes, finish) }
    fun onStartSleepAtTime(hour: Int, minute: Int, finish: Boolean) = sleepEdit { playbackHost.sleepTimer.atTime(hour, minute, finish) }
    fun onCancelSleepTimer() = sleepEdit { playbackHost.sleepTimer.cancel() }
    private fun sleepEdit(action: suspend () -> Unit) {
        if (_uiState.value.sleepTimerBusy) return
        _uiState.update { it.copy(sleepTimerBusy = true, sleepTimerError = null) }
        viewModelScope.launch {
            try { playbackHost.awaitStarted(); action() }
            catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) { _uiState.update { it.copy(sleepTimerError = error.message ?: "定时设置失败，请重试") } }
            finally { _uiState.update { it.copy(sleepTimerBusy = false) } }
        }
    }

    init {
        viewModelScope.launch { playbackHost.sleepTimer.state.collect { timer -> _uiState.update { it.copy(sleepTimer = timer) } } }
        pluginPresenter.onChanged = {
            streamingPresenter.refreshAccount()
            providerHomePresenter.refreshActive(force = true)
            providerSearchPresenter.refresh()
        }
        viewModelScope.launch {
            playbackHost.userPreferences.state.collect { preferences ->
                streamingPresenter.restoreSorts(preferences.collectionSorts)
                providerHomePresenter.restoreSorts(preferences.collectionSorts)
                _uiState.update { it.copy(preferences = preferences) }
            }
        }
        viewModelScope.launch { playbackHost.outputPresets.status.collect { status -> _uiState.update { it.copy(outputPreset = status) } } }
        viewModelScope.launch { playbackHost.musicFolders.collect { folders -> _uiState.update { it.copy(musicFolders = folders) } } }
        viewModelScope.launch {
            playbackHost.outputRoute.collect { route ->
                _uiState.update { it.copy(diagnostics = it.diagnostics.copy(bluetoothProfile = route.bluetoothProfile),
                    activeOutputSampleRates = route.supportedSampleRates) }
            }
        }
        pluginPresenter.initialize()
        viewModelScope.launch {
            playbackHost.plugins.state.map { repository ->
                repository.installed.find { it.id == NCM_PLUGIN_ID }?.let { true to it.enabled } ?: (false to false)
            }.distinctUntilChanged().collect { (installed, enabled) ->
                streamingPresenter.availability(installed, enabled)
                ncmSearch.availability(enabled)
                if (enabled) {
                    playbackHost.adoptDesktopProviderSessions()
                } else {
                    confirmedOfflineFallbackDesktops.clear()
                    fallbackPrewarmJob?.cancel()
                }
            }
        }
        viewModelScope.launch {
            playbackHost.playbackNotices.collect { notice ->
                _uiState.update { it.copy(errorBanner = notice) }
            }
        }
        // Home shows streaming music across all enabled audio-source plugins, hidden only when none is enabled.
        val describingPlugins = java.util.Collections.synchronizedSet(HashSet<String>())
        viewModelScope.launch {
            combine(
                playbackHost.plugins.state,
                playbackHost.userPreferences.state.map { it.homeProviderId }.distinctUntilChanged()
            ) { repository, preferredId -> repository to preferredId }
                .collect { (repository, preferredId) ->
                    if (!repository.ready) return@collect
                    val ncmEnabled = repository.installed.any { it.id == NCM_PLUGIN_ID && it.enabled }
                    val entriesById = repository.entries.associateBy { it.id }
                    val enabledV2Ids = repository.installed
                        .filter { it.enabled && it.id != NCM_PLUGIN_ID }
                        .map { it.id }
                    val enabledV2Entries = enabledV2Ids.map { id ->
                        entriesById[id] ?: com.twilightecho.android.plugins.PluginEntry(
                            id = id,
                            name = id.substringAfterLast('.'),
                            version = "",
                            description = "",
                            type = listOf("provider")
                        )
                    }
                    val described = repository.providers.associateBy { it.pluginId }
                    for (id in enabledV2Ids) {
                        if (id !in described && describingPlugins.add(id)) {
                            viewModelScope.launch {
                                try {
                                    playbackHost.plugins.provider(id)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                } finally {
                                    describingPlugins.remove(id)
                                }
                            }
                        }
                    }
                    providerHomePresenter.evict(enabledV2Ids.toHashSet())
                    val options = buildHomeProviderOptions(ncmEnabled, enabledV2Entries, described)
                    val searchOptions = searchProviderOptions(repository)
                    providerSearchPresenter.retain(searchOptions)
                    val available = options.isNotEmpty()
                    val activeId = options.find { it.pluginId == preferredId }?.pluginId
                        ?: options.firstOrNull()?.pluginId
                        ?: NCM_PLUGIN_ID
                    if (available && activeId != NCM_PLUGIN_ID) {
                        val activeName = options.find { it.pluginId == activeId }?.name.orEmpty()
                        providerHomePresenter.selectProvider(activeId, fallbackName = activeName)
                    } else {
                        providerHomePresenter.clearActive()
                    }
                    _uiState.update { state ->
                        state.copy(
                            homeAvailable = available,
                            homeProviders = options,
                            searchProviders = searchOptions,
                            activeHomePluginId = activeId,
                            activeMainTab = if (!available && state.activeMainTab == MainDestinationTab.HOME) {
                                MainDestinationTab.LIBRARY
                            } else state.activeMainTab
                        )
                    }
                }
        }
        viewModelScope.launch {
            providerHomePresenter.state.collect { providerHome ->
                _uiState.update { it.copy(providerHome = providerHome) }
            }
        }
        viewModelScope.launch {
            playbackHost.providerSessionAdopted.collect { host ->
                streamingPresenter.refreshAccount()
                _uiState.update { it.copy(errorBanner = "已同步「$host」上的网易云账号") }
            }
        }
        viewModelScope.launch { streamingPresenter.state.collect { streaming -> _uiState.update { current ->
            val cloud = current.currentTrack?.source?.startsWith("provider://ncm/") == true
            val currentNcmId = resolvedNcmSongId(current.currentTrack)
            current.copy(streaming = streaming, isCurrentTrackFavorite = if (cloud)
                currentNcmId != null && streaming.favoriteTrackId == currentNcmId && streaming.favoriteLiked == true
                else current.isCurrentTrackFavorite,
                isFavoriteBusy = cloud && streaming.favoriteBusy)
        } } }
        viewModelScope.launch { streamingPresenter.state.map { it.accountId }.distinctUntilChanged().collect(ncmSearch::account) }
        viewModelScope.launch { ncmSearch.state.collect { search -> _uiState.update { it.copy(ncmSearch = search) } } }
        viewModelScope.launch { providerSearchPresenter.state.collect { search -> _uiState.update { it.copy(providerSearch = search) } } }
        viewModelScope.launch { libraryArtist.state.collect { artist -> _uiState.update { it.copy(libraryArtist = artist) } } }
        viewModelScope.launch { libraryArtist.profiles.collect { profiles -> _uiState.update { it.copy(libraryArtistProfiles = profiles) } } }
        viewModelScope.launch { streamingPresenter.state.map { it.favoriteError }.distinctUntilChanged().collect { error ->
            if (error != null) { _uiState.update { it.copy(errorBanner = error) }; streamingPresenter.clearFavoriteError() }
        } }
        viewModelScope.launch {
            uiState.map { it.currentTrack }
                .distinctUntilChangedBy { "${it?.id}\u0000${it?.source}" }
                .collectLatest { track ->
                    val directId = resolvedNcmSongId(track)
                    if (track != null && directId == null && NcmFallbackUri.isFallbackMatchSource(track.source)) {
                        streamingPresenter.observeTrack(null)
                        val matched = playbackHost.resolveNcmFallbackMatch(track)
                        val matchedId = matched?.ncmSongId?.takeIf { it.matches(NCM_DIGITS_REGEX) }
                        if (uiState.value.currentTrack?.id == track.id) {
                            streamingPresenter.observeTrack(matchedId?.let { track.copy(ncmSongId = it) })
                        }
                    } else {
                        streamingPresenter.observeTrack(directId?.let { track?.copy(ncmSongId = it) } ?: track)
                    }
                }
        }
        viewModelScope.launch {
            val enabledPlugins = playbackHost.plugins.state.map { state ->
                state.installed.filter { it.enabled }.associate { it.id to it.version }
            }.distinctUntilChanged()
            // Use the same snapshot for identity and revisions. A local import must not cancel
            // itself; switching away and back should retry a failed lookup, even in the same epoch.
            combine(coreClient.snapshot, playbackHost.operatingMode, enabledPlugins) { snapshot, mode, plugins ->
                Triple(snapshot, mode, plugins)
            }.distinctUntilChangedBy { (snapshot, mode, plugins) ->
                lyricsLookupKey(snapshot, mode, plugins)
            }.collectLatest { (snapshot, mode, plugins) ->
                snapshot?.track?.let { resolveLyricsForTrack(it, mode, NCM_PLUGIN_ID in plugins) }
            }
        }
        val savedHost = playbackHost.getSavedRemoteDesktopUrl()
            ?: ""
        _uiState.update { it.copy(remoteHostInput = savedHost) }
        viewModelScope.launch {
            playbackHost.desktopReconnectNotice.filterNotNull().collect { notice ->
                _uiState.update { it.copy(remoteStatusMessage = notice) }
            }
        }
        viewModelScope.launch {
            combine(playbackHost.desktopDiscovery.state, playbackHost.knownDesktops) { discovery, known ->
                discovery.copy(devices = mergeDesktopDevices(discovery.devices, known))
            }.collect { discovery -> _uiState.update { it.copy(desktopDiscovery = discovery) } }
        }

        viewModelScope.launch {
            playbackHost.operatingMode.collect { mode ->
                fun key(value: CoreOperatingMode) = (value as? CoreOperatingMode.RemoteDesktopCore)?.baseUrl ?: "local"
                val changed = key(mode) != key(_uiState.value.operatingMode)
                // The 声区 tab leaves with the computer; do not reopen it when one connects again later.
                _uiState.update { it.copy(operatingMode = mode, activeMainTab =
                    if (it.activeMainTab == MainDestinationTab.ZONES && !zonesTabAvailable(mode)) MainDestinationTab.HOME
                    else it.activeMainTab) }
                if (changed) {
                    sourceGeneration++
                    pendingSeek = null
                    queueJob?.cancel()
                    playTracksJob?.cancel()
                    _uiState.update { it.copy(queueItems = emptyList(), isLoadingQueue = false,
                        currentTrack = null, isPlaying = false) }
                }
            }
        }

        viewModelScope.launch {
            playbackHost.librarySource.collect { source ->
                val browsing = desktopCatalogMode()
                if ((_uiState.value.librarySource as? LibrarySource.Desktop)?.serverId !=
                    (source as? LibrarySource.Desktop)?.serverId) desktopEntityEditor.reset()
                _uiState.update { it.copy(librarySource = source) }
                if (browsing && _uiState.value.desktopLibrary.page == null) browseDesktopCatalog(_uiState.value.activeLibraryTab)
            }
        }
        viewModelScope.launch {
            playbackHost.libraryCoreClient.snapshot.collect { snapshot ->
                if (snapshot == null) return@collect
                // Songs come from the remembered lists; this source only feeds the computer's album and artist pages.
                val key = "${playbackHost.libraryTransport.generation}:${snapshot.epoch}"
                if (loadedLibrary != key) {
                    loadedLibrary = key
                    desktopLibrary.reset()
                    desktopEntityEditor.reset()
                    libraryArtist.reset()
                    if (desktopCatalogMode()) browseDesktopCatalog(_uiState.value.activeLibraryTab)
                }
                if (playbackHost.librarySource.value is LibrarySource.Desktop) desktopLibrary.observe(snapshot.catalogRevision, snapshot.entityMetadataRevision)
                val artistRevisions = snapshot.catalogRevision to snapshot.entityMetadataRevision
                if (libraryArtistRevisions != null && libraryArtistRevisions != artistRevisions) libraryArtist.reset()
                libraryArtistRevisions = artistRevisions
                if (lastPresentationRevision != snapshot.presentationRevision) {
                    lastPresentationRevision = snapshot.presentationRevision; desktopLibrary.refreshArtwork(); libraryArtist.reset()
                }
            }
        }
        viewModelScope.launch {
            playbackHost.phoneLibraryClient.snapshot.collect { snapshot ->
                if (snapshot == null) {
                    // Observe startup failure even if Core never publishes its first snapshot.
                    libraryLoader.refresh()
                    return@collect
                }
                val revision = "${snapshot.epoch}:${snapshot.libraryRevision}"
                if (phoneLibraryRevision != revision) {
                    phoneLibraryRevision = revision
                    libraryLoader.refresh()
                }
                if (_uiState.value.playlists != snapshot.playlists) _uiState.update { it.copy(playlists = snapshot.playlists) }
            }
        }
        // One library: the phone's songs plus every remembered computer's, narrowed to the chosen device.
        viewModelScope.launch {
            var artistDesktops: List<DesktopShelf>? = null
            var artistDevice: String? = null
            val projector = SharedLibraryProjector()
            combine(libraryLoader.state, playbackHost.desktopLibraries, playbackHost.connectedDesktops, libraryDevice) { phone, indexes, online, device ->
                LibraryInputs(phone, indexes.map { DesktopShelf(it.serverId, it.hostLabel, it.serverId in online, it.tracks) }, device)
            }.collectLatest { input ->
                val device = input.device.takeIf { it == LIBRARY_ALL || it == LIBRARY_PHONE || input.desktops.any { d -> d.serverId == it } }
                    ?: LIBRARY_ALL
                val projected = withContext(Dispatchers.Default) {
                    projector.project(input.phone.tracks, input.desktops, device)
                }
                val all = projected.all
                val view = projected.visible
                trackOwners = projected.owners
                sharedTracks.value = all.tracks
                val devices = if (input.desktops.isEmpty()) emptyList() else
                    listOf(LibraryDeviceOption(LIBRARY_ALL, "全部设备"), LibraryDeviceOption(LIBRARY_PHONE, "此手机")) +
                        input.desktops.map { LibraryDeviceOption(it.serverId, it.hostLabel, it.connected) }
                if (_uiState.value.artists != view.artists || _uiState.value.libraryDevices != devices ||
                    artistDesktops != input.desktops || artistDevice != device) libraryArtist.reset()
                artistDesktops = input.desktops
                artistDevice = device
                _uiState.update { it.copy(libraryDevice = device, libraryDevices = devices, allTracks = all.tracks,
                    phoneTrackCount = input.phone.tracks.size,
                    phoneTrackIds = projected.phoneTrackIds,
                    libraryTracks = view.tracks, libraryTrackCount = view.tracks.size, albums = view.albums, artists = view.artists,
                    isLoadingLibrary = input.phone.loading && view.tracks.isEmpty(),
                    libraryError = input.phone.error?.takeIf { view.tracks.isEmpty() }) }
            }
        }
        viewModelScope.launch {
            combine(sharedTracks, searchText) { tracks, query -> tracks to query }.collectLatest { (tracks, query) ->
                if (query.isNotBlank()) delay(150)
                val results = withContext(Dispatchers.Default) { searchSharedLibrary(tracks, query) }
                _uiState.update { if (it.searchQuery != query) it else it.copy(searchResults = results, isSearching = false, searchError = null) }
            }
        }
        // A computer that comes back can serve the covers that failed while it was away, and resumes direct desktop streaming.
        viewModelScope.launch {
            var previousOnline = playbackHost.connectedDesktops.value
            playbackHost.connectedDesktops.drop(1).collect { online ->
                val newlyConnected = online - previousOnline
                previousOnline = online
                if (newlyConnected.isNotEmpty()) {
                    confirmedOfflineFallbackDesktops.removeAll(newlyConnected)
                    desktopLibrary.refreshArtwork()
                }
            }
        }

        viewModelScope.launch {
            coreClient.reconcileState()
        }

        viewModelScope.launch { desktopLibrary.state.collect { data ->
            _uiState.update { it.copy(desktopLibrary = data) }
        } }
        viewModelScope.launch { desktopEntityEditor.state.collect { data ->
            _uiState.update { it.copy(desktopEntityEditor = data) }
        } }
        viewModelScope.launch { desktopQueue.state.collect { data -> _uiState.update { it.copy(desktopQueue = data) } } }
        viewModelScope.launch { desktopDspLibrary.state.collect { data -> _uiState.update { it.copy(desktopDspLibrary = data) } } }
        viewModelScope.launch { desktopPlugins.state.collect { data -> _uiState.update { it.copy(desktopPlugins = data) } } }
        viewModelScope.launch { playbackHost.offlineDownloads.state.collect { data -> _uiState.update { it.copy(offlineDownloads = data) } } }
        viewModelScope.launch { desktopLibraryQueue.state.collect { data -> _uiState.update { it.copy(desktopLibraryQueue = data) } } }
        viewModelScope.launch { desktopWorkspace.state.collect { data -> _uiState.update { it.copy(desktopWorkspace = data) } } }
        viewModelScope.launch { playbackHost.remoteConnection.collect { connection ->
            if (connection.phase == RemoteConnectionPhase.CONNECTED &&
                _uiState.value.remoteConnectionPhase == RemoteConnectionPhase.RECONNECTING) desktopLibrary.refreshArtwork()
            _uiState.update { it.copy(remoteConnectionPhase = connection.phase,
                remoteStatusMessage = connection.message ?: it.remoteStatusMessage) }
        } }

        viewModelScope.launch {
            combine(coreClient.snapshot, coreClient.queueWindow) { snap, queueWin ->
                snap to queueWin
            }.collect { (snap, queueWin) ->
                if (snap != null) {
                    applyCoreSnapshot(snap, queueWin)
                }
            }
        }

        // Engine-clock display interpolation & active lyric highlight loop (10Hz UI tick)
        viewModelScope.launch {
            while (isActive) {
                delay(100L)
                _uiState.update { state ->
                    if (!presentationActive || !state.isImmersivePlayerOpen || !state.isPlaying || state.durationSeconds <= 0.0) {
                        state
                    } else {
                        val elapsedSeconds =
                            ((nowMonotonicMs() - state.anchorMonotonicMs).coerceAtLeast(0L) / 1000.0) *
                                state.playbackRate
                        val interpolated = maxOf(state.displayedPositionSeconds, state.anchorPositionSeconds + elapsedSeconds)
                            .coerceIn(0.0, state.durationSeconds)
                        val activeLyricIdx = computeActiveLyricIndex(
                            lyrics = state.currentLyrics,
                            positionSec = interpolated
                        )
                        state.copy(
                            displayedPositionSeconds = interpolated,
                            activeLyricIndex = activeLyricIdx
                        )
                    }
                }
            }
        }
    }

    fun onTogglePlayPause() {
        val play = !_uiState.value.playbackButtonPlaying
        val request = ++playPauseRequest
        val origin = playbackHost.switchableTransport.generation
        _uiState.update { it.copy(requestedPlaying = play) }
        viewModelScope.launch {
            try {
                // A native Pause may still be fading out. Finish it before submitting Play,
                // and skip intermediate taps that have not started. The latest tap wins.
                playPauseMutex.withLock {
                    if (request == playPauseRequest && origin == playbackHost.switchableTransport.generation) {
                        val result = if (play) playbackHost.requestFocusAndPlay()
                            else coreClient.executeCommand(CoreTypedCommand.Pause)
                        if (request == playPauseRequest) report(result)
                    }
                }
            } finally {
                if (request == playPauseRequest) _uiState.update { it.copy(requestedPlaying = null) }
            }
        }
    }

    /** Only the visible full-screen player needs the 10 Hz interpolated position. */
    fun onPresentationActive(active: Boolean) { presentationActive = active }

    fun onSeekTo(positionSeconds: Double) {
        bufferingFloor = null
        val clamped = positionSeconds.coerceIn(0.0, _uiState.value.durationSeconds.coerceAtLeast(0.0))
        val monoNow = nowMonotonicMs()
        val request = ++seekRequest
        val origin = playbackHost.switchableTransport.generation
        val currentState = _uiState.value
        val source = loadedSource ?: "$origin:${currentState.epoch}"
        pendingSeek = PendingSeekHold(
            request = request,
            source = source,
            trackId = currentState.currentTrack?.id,
            targetSeconds = clamped,
            anchorMonotonicMs = monoNow
        )
        _uiState.update {
            it.copy(
                anchorPositionSeconds = clamped,
                anchorMonotonicMs = monoNow,
                displayedPositionSeconds = clamped,
                activeLyricIndex = computeActiveLyricIndex(it.currentLyrics, clamped)
            )
        }
        viewModelScope.launch {
            seekMutex.withLock {
                if (request != seekRequest || origin != playbackHost.switchableTransport.generation) return@withLock
                val result = coreClient.executeCommand(CoreTypedCommand.Seek(clamped))
                if (request != seekRequest || origin != playbackHost.switchableTransport.generation) return@withLock
                when (result) {
                    is CoreResult.Success -> {
                        val settledAt = nowMonotonicMs()
                        val hold = pendingSeek
                        if (hold != null && hold.request == request) {
                            pendingSeek = hold.copy(settled = true, settledAtMonotonicMs = settledAt)
                        }
                    }
                    is CoreResult.Failure -> {
                        if (result.error.code != CoreErrorCode.CANCELLED) {
                            val hold = pendingSeek
                            if (hold != null && hold.request == request) pendingSeek = null
                            report(result)
                            coreClient.reconcileState()
                        }
                    }
                }
            }
        }
    }

    fun onNextTrack() {
        launchForCurrentSource {
            report(coreClient.executeCommand(CoreTypedCommand.Next))
        }
    }

    fun onPreviousTrack() {
        launchForCurrentSource {
            report(coreClient.executeCommand(CoreTypedCommand.Previous))
        }
    }

    fun onCyclePlayMode() {
        val nextMode = when (_uiState.value.playMode) {
            PlayMode.SEQUENCE -> PlayMode.LOOP
            PlayMode.LOOP -> PlayMode.SINGLE
            PlayMode.SINGLE -> PlayMode.SHUFFLE
            PlayMode.SHUFFLE, PlayMode.HEART -> PlayMode.SEQUENCE
        }
        launchForCurrentSource {
            report(coreClient.executeCommand(CoreTypedCommand.SetPlayMode(nextMode)))
        }
    }

    fun onSelectQueueItem(index: Int, occurrenceId: String) {
        val revision = _uiState.value.queueRevision
        val queueId = _uiState.value.queueId
        val origin = playbackHost.switchableTransport.generation
        launchForCurrentSource {
            val result = coreClient.executeCommand(
                CoreTypedCommand.SelectQueueIndex(
                    id = queueId,
                    revision = revision,
                    index = index,
                    occurrenceId = occurrenceId
                )
            )
            if (report(result) && origin == playbackHost.switchableTransport.generation &&
                _uiState.value.operatingMode is CoreOperatingMode.StandaloneLocal)
                report(playbackHost.requestFocusAndPlay(0.0))
        }
    }

    fun onSelectMainTab(tab: MainDestinationTab) {
        _uiState.update { state ->
            state.copy(
                activeMainTab = tab,
                isImmersivePlayerOpen = false,
                isQueueDrawerOpen = false
            )
        }
    }

    fun onSetImmersivePlayerOpen(open: Boolean) {
        _uiState.update { state ->
            state.copy(
                isImmersivePlayerOpen = open,
                isQueueDrawerOpen = if (!open) false else state.isQueueDrawerOpen
            )
        }
    }

    fun onSelectSearchFilter(filter: SearchFilterCategory) {
        _uiState.update { it.copy(activeSearchFilter = filter) }
    }

    fun onShufflePlayAll() {
        val library = _uiState.value.libraryTracks
        val pool = if (library.isEmpty()) {
            _uiState.value.queueItems.mapNotNull { it.track }.shuffled()
        } else {
            val reachablePool = library.filter(::reachableOrConfirmedFallback).shuffled()
            if (reachablePool.isNotEmpty() || !ncmEnabled()) reachablePool else library.shuffled()
        }
        if (pool.isEmpty()) {
            if (library.isNotEmpty()) _uiState.update { it.copy(errorBanner = "电脑未连接，暂时没有能播放的歌曲") }
            return
        }
        viewModelScope.launch {
            val origin = playbackHost.switchableTransport.generation
            if (!report(coreClient.executeCommand(CoreTypedCommand.SetPlayMode(PlayMode.SHUFFLE))) ||
                origin != playbackHost.switchableTransport.generation) return@launch
            onPlayTracks(pool, pool.first().id)
        }
    }

    fun onToggleQueueDrawer(open: Boolean? = null) {
        _uiState.update { state ->
            val nextOpen = open ?: !state.isQueueDrawerOpen
            state.copy(
                isQueueDrawerOpen = nextOpen,
                isLibrarySheetOpen = if (nextOpen) false else state.isLibrarySheetOpen,
                isEqSheetOpen = if (nextOpen) false else state.isEqSheetOpen
            )
        }
        if (_uiState.value.isQueueDrawerOpen) onLoadMoreQueue()
    }

    fun onLoadMoreQueue() {
        val state = _uiState.value
        if (state.isLoadingQueue) return
        val offset = nextQueueOffset(state.queueItems, state.queueTotal) ?: return
        val generation = sourceGeneration
        val revision = state.queueRevision
        val queueId = state.queueId
        _uiState.update { it.copy(isLoadingQueue = true, queueError = null) }
        queueJob = viewModelScope.launch {
            val result = coreClient.queryQueueWindow(offset, 50)
            if (generation != sourceGeneration) return@launch
            _uiState.update { current ->
                if (current.queueRevision != revision || current.queueId != queueId) current.copy(isLoadingQueue = false)
                else when (result) {
                    is CoreResult.Success -> {
                        val window = result.value
                        if (window.revision != revision || window.queueId != queueId) {
                            current.copy(isLoadingQueue = false)
                        } else current.copy(
                            queueItems = mergeQueueEntries(current.queueItems, window.items),
                            queueTotal = window.total, isLoadingQueue = false,
                            queueError = if (window.items.isEmpty() && offset < window.total) "队列暂未载入，请重试" else null
                        )
                    }
                    is CoreResult.Failure -> current.copy(isLoadingQueue = false, queueError = result.error.message)
                }
            }
        }
    }

    fun onToggleLyricsMode(enabled: Boolean? = null) {
        _uiState.update { state ->
            state.copy(isLyricsMode = enabled ?: !state.isLyricsMode)
        }
    }

    fun onToggleLibrarySheet(open: Boolean? = null) {
        val targetOpen = open ?: !_uiState.value.isLibrarySheetOpen
        _uiState.update { state ->
            state.copy(
                isLibrarySheetOpen = targetOpen,
                isQueueDrawerOpen = if (targetOpen) false else state.isQueueDrawerOpen,
                isEqSheetOpen = if (targetOpen) false else state.isEqSheetOpen
            )
        }
        if (targetOpen) {
            libraryLoader.refresh()
        }
    }

    fun onToggleEqSheet(open: Boolean? = null) {
        val targetOpen = open ?: !_uiState.value.isEqSheetOpen
        _uiState.update { state ->
            state.copy(
                isEqSheetOpen = targetOpen,
                isLibrarySheetOpen = if (targetOpen) false else state.isLibrarySheetOpen,
                isQueueDrawerOpen = if (targetOpen) false else state.isQueueDrawerOpen,
                isRemoteCoreSheetOpen = if (targetOpen) false else state.isRemoteCoreSheetOpen
            )
        }
    }

    fun onToggleRemoteCoreSheet(open: Boolean? = null) {
        val targetOpen = open ?: !_uiState.value.isRemoteCoreSheetOpen
        _uiState.update { state ->
            state.copy(
                isRemoteCoreSheetOpen = targetOpen,
                isLibrarySheetOpen = if (targetOpen) false else state.isLibrarySheetOpen,
                isQueueDrawerOpen = if (targetOpen) false else state.isQueueDrawerOpen,
                isEqSheetOpen = if (targetOpen) false else state.isEqSheetOpen
            )
        }
    }

    fun onRemoteHostInputChanged(value: String) {
        _uiState.update { it.copy(remoteHostInput = value) }
    }

    fun onRemotePinInputChanged(value: String) {
        _uiState.update { it.copy(remotePinInput = value.filter { ch -> ch.isDigit() }.take(6)) }
    }

    fun onConnectDesktopCore() {
        val host = _uiState.value.remoteHostInput.trim()
        val pin = _uiState.value.remotePinInput.trim().takeIf { it.isNotEmpty() }
        connectDesktop(host, pin)
    }

    fun onStartDesktopDiscovery() = playbackHost.desktopDiscovery.start()
    fun onStopDesktopDiscovery() = playbackHost.desktopDiscovery.stop()
    fun onRefreshDesktopDiscovery() { playbackHost.desktopDiscovery.stop(); playbackHost.desktopDiscovery.start() }
    fun onCancelDesktopConnection() { desktopConnectJob?.cancel() }
    fun onSelectDesktop(device: DesktopCoreDevice) {
        connectDesktop(device.baseUrl, expectedServerId = device.id.takeIf { !it.contains(":") }, requestApproval = true, label = device.name)
    }

    private fun connectDesktop(host: String, pin: String? = null, expectedServerId: String? = null,
        requestApproval: Boolean = false, label: String = host, onResult: (Boolean) -> Unit = {}) {
        if (host.isEmpty() || _uiState.value.isConnectingRemoteCore) { onResult(false); return }
        _uiState.update {
            it.copy(
                isConnectingRemoteCore = true,
                connectingDesktopId = expectedServerId ?: host,
                waitingForDesktopApproval = false,
                remoteStatusMessage = "正在连接 $label…"
            )
        }
        desktopConnectJob = viewModelScope.launch {
            var connected = false
            try {
            val result = playbackHost.connectDesktopLibrary(hostOrUrl = host, pin = pin, expectedServerId = expectedServerId,
                requestApproval = requestApproval, waitingForApproval = { code ->
                    _uiState.update { it.copy(waitingForDesktopApproval = true, desktopApprovalCode = code,
                        remoteStatusMessage = "请在 $label 上核对验证码并允许连接") }
                })
            connected = result.isSuccess
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            isConnectingRemoteCore = false,
                            remotePinInput = "",
                            remoteStatusMessage = "已连接 $label"
                        )
                    }
                    // The new Core snapshot triggers source-scoped library loading.
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isConnectingRemoteCore = false,
                            remoteStatusMessage = "连接失败: ${err.message}"
                        )
                    }
                }
            )
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                _uiState.update { it.copy(remoteStatusMessage = "已取消连接") }
                throw cancel
            } finally {
                _uiState.update { it.copy(isConnectingRemoteCore = false, waitingForDesktopApproval = false,
                    desktopApprovalCode = null, connectingDesktopId = null) }
                onResult(connected)
            }
        }
    }

    fun onSwitchToStandaloneLocalCore() {
        if (_uiState.value.isConnectingRemoteCore) return
        _uiState.update {
            it.copy(
                isConnectingRemoteCore = true,
                remoteStatusMessage = "正在切回本机音乐…"
            )
        }
        viewModelScope.launch {
            val result = playbackHost.selectPhoneLibrary()
            result.fold(
                onSuccess = {
                    _uiState.update {
                        it.copy(
                            isConnectingRemoteCore = false,
                            remoteStatusMessage = "已切回本机音乐"
                        )
                    }
                    // The new Core snapshot restores the local browse state.
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isConnectingRemoteCore = false,
                            remoteStatusMessage = "切换失败: ${err.message}"
                        )
                    }
                }
            )
        }
    }

    fun onSelectLibraryTab(tab: LibrarySectionTab) {
        _uiState.update { it.copy(activeLibraryTab = tab) }
        if (tab == LibrarySectionTab.STREAMING) streamingPresenter.loadLibrary()
        if (desktopCatalogMode()) browseDesktopCatalog(tab)
    }

    /** Shows every device's songs, only the phone's, or only one computer's (also while it is offline). */
    fun onSelectLibraryDevice(device: String) {
        if (libraryDevice.value == device) return
        libraryDevice.value = device
        _uiState.update { it.copy(libraryDevice = device) }
        if (desktopCatalogMode(device)) browseDesktopCatalog(_uiState.value.activeLibraryTab)
    }

    private fun desktopCatalogMode(device: String = libraryDevice.value) =
        (playbackHost.librarySource.value as? LibrarySource.Desktop)?.let { it.connected && it.serverId == device } == true

    private fun browseDesktopCatalog(tab: LibrarySectionTab) = when (tab) {
        LibrarySectionTab.ALBUMS -> desktopLibrary.browse("release")
        LibrarySectionTab.ARTISTS -> desktopLibrary.closeDetail(clearHistory = true)
        else -> Unit
    }

    /** Covers come from the local desktop artwork cache first, then from the computer when online. */
    private suspend fun desktopArtwork(ids: List<String>): Result<TrackArtworkPage> {
        val owners = trackOwners
        fun serverOf(id: String): String? = owners[id] ?: DesktopMediaReference.parse(id)?.serverId
        val (remembered, browsed) = ids.partition { serverOf(it) != null }
        val items = ArrayList<TrackArtworkPreview>()
        var failure: Throwable? = null
        remembered.groupBy { serverOf(it)!! }.forEach { (serverId, group) ->
            playbackHost.desktopArtwork(serverId, group).fold({ items += it.items }, { failure = it })
        }
        if (browsed.isNotEmpty()) {
            val activeDesktop = (playbackHost.librarySource.value as? LibrarySource.Desktop)?.serverId
            val result = if (activeDesktop != null) {
                playbackHost.desktopArtwork(activeDesktop, browsed)
            } else {
                playbackHost.desktopLibrary.artwork(browsed)
            }
            result.fold({ items += it.items }, { failure = it })
        }
        return if (items.isEmpty() && failure != null) Result.failure(failure!!) else Result.success(TrackArtworkPage(0, items))
    }

    fun cachedDesktopArtwork(id: String): String? = playbackHost.cachedDesktopArtworkMemory(id)

    fun onImportDesktopArtwork(ticket: DesktopEntityEditTicket, uri: String) =
        desktopEntityEditor.importArtwork(ticket, uri, playbackHost.personalArtworkImporter::dataUrl)

    fun onCatalogPage(offset: Int) = desktopLibrary.browse(offset = offset)
    fun onOpenEntity(entity: CatalogEntity) = desktopLibrary.open(entity)
    fun onCloseEntity() = desktopLibrary.closeDetail()
    fun onSourcePage(offset: Int) = desktopLibrary.sourcePage(offset)
    fun onArtistAlbums(albums: Boolean) = desktopLibrary.artistTab(albums)
    fun onRetryArtistAlbums() = desktopLibrary.loadArtistAlbums()
    fun onLoadLibraryArtist(id: String, force: Boolean = false) {
        _uiState.value.artists.firstOrNull { it.id == id }?.let { libraryArtist.load(it, force) }
    }
    fun onRequestLibraryArtist(id: String) {
        _uiState.value.artists.firstOrNull { it.id == id }?.let { libraryArtist.request(it) }
    }
    fun onRequestArtwork(id: String) = desktopLibrary.requestArtwork(id)
    fun onPlaySource(source: CatalogSource, revision: Long) {
        val desktop = playbackHost.librarySource.value as? LibrarySource.Desktop ?: return
        if (_uiState.value.operatingMode is CoreOperatingMode.RemoteDesktopCore && playbackHost.playbackDesktopServerId() == desktop.serverId) {
            launchForCurrentSource { report(coreClient.executeCommand(CoreTypedCommand.PlayCatalogSource(source.id, revision))) }
        } else {
            val track = source.track
            val view = CoreTrackView(id = source.id, title = track.title, artist = track.artist,
                album = track.album, duration = track.duration, format = track.format,
                sampleRate = track.sampleRate, bitDepth = track.bitDepth,
                catalog = CatalogTrackReferences(revision, source.id))
            playTracks(listOf(view), view.id) { desktop.serverId }
        }
    }

    /** Deletes the computer's token and pin on this phone; connecting again needs a new approval there. */
    fun onForgetDesktop(device: DesktopCoreDevice) {
        confirmedOfflineFallbackDesktops.remove(device.id)
        viewModelScope.launch {
            playbackHost.forgetDesktop(device.id).fold(
                { _uiState.update { it.copy(remoteStatusMessage = "已忘记 ${device.name}") } },
                { banner(it.message ?: "无法忘记这台电脑，请重试") })
        }
    }

    private var desktopAudioJob: kotlinx.coroutines.Job? = null
    private var desktopZoneId = "local"
    /**
     * Visible 声区 pages; they poll through the same loop as the sheet without opening it. Counted, because
     * the outgoing and incoming pages of a route transition are both composed for a moment.
     */
    private var desktopZonesViewers = 0
    fun onDesktopAudioOpen(open: Boolean) {
        desktopAudioJob?.cancel()
        desktopZoneId = "local"
        _uiState.update { it.copy(desktopAudioOpen = open, desktopAudio = null, desktopAudioError = null,
            desktopZoneSessions = emptyList(), desktopZonesError = null, desktopAudioNotice = null,
            desktopSyncGroups = null, desktopGroupsError = null) }
        if (open || desktopZonesViewers > 0) desktopAudioJob = viewModelScope.launch { pollDesktopAudio() }
    }
    fun onDesktopZonesActive(active: Boolean) {
        desktopZonesViewers = (desktopZonesViewers + if (active) 1 else -1).coerceAtLeast(0)
        if (desktopZonesViewers == 0 || desktopAudioJob?.isActive == true) return
        // Never show the zones of a computer the phone has since left.
        if (_uiState.value.desktopAudio?.targetGeneration != playbackHost.switchableTransport.generation) {
            desktopZoneId = "local"
            _uiState.update { it.copy(desktopAudio = null, desktopAudioError = null, desktopZoneSessions = emptyList(),
                desktopZonesError = null, desktopAudioNotice = null, desktopSyncGroups = null, desktopGroupsError = null) }
        }
        desktopAudioJob = viewModelScope.launch { pollDesktopAudio() }
    }
    private suspend fun pollDesktopAudio() {
        while (_uiState.value.desktopAudioOpen || desktopZonesViewers > 0) {
            if (!_uiState.value.desktopAudioBusy && !_uiState.value.desktopDspLibrary.open) refreshDesktopAudio()
            kotlinx.coroutines.delay(1000)
        }
    }
    private suspend fun refreshDesktopAudio() {
        val selected = desktopZoneId
        playbackHost.desktopAudio.snapshot(selected).fold(
            { snapshot -> if (desktopZoneId == selected) _uiState.update { it.copy(desktopAudio = snapshot, desktopAudioError = null) } },
            { error -> if (desktopZoneId == selected) _uiState.update { it.copy(desktopAudio = null, desktopAudioError = error.message ?: "读取电脑音频失败") } })
        playbackHost.desktopAudio.sessions().fold(
            { sessions ->
                // A followed zone the computer removed falls back to its main session instead of failing every poll.
                if (desktopZoneId != "local" && sessions.zones.isNotEmpty() && sessions.zones.none { it.id == desktopZoneId }) desktopZoneId = "local"
                _uiState.update { it.copy(desktopZoneSessions = sessions.zones, desktopZonesError = sessions.error) }
            },
            { error -> _uiState.update { it.copy(desktopZonesError = "多 Zone 列表不可用：${error.message}") } })
        playbackHost.desktopAudio.groups().fold(
            { groups -> _uiState.update { it.copy(desktopSyncGroups = groups, desktopGroupsError = groups.error) } },
            { error -> _uiState.update { it.copy(desktopSyncGroups = null, desktopGroupsError = "同步组不可用：${error.message}") } })
    }
    fun onDesktopZone(id: String) {
        if (_uiState.value.desktopAudioBusy || _uiState.value.desktopZoneSessions.none { it.id == id }) return
        desktopZoneId = id
        _uiState.update { it.copy(desktopAudio = null, desktopAudioError = null, desktopAudioNotice = null) }
        viewModelScope.launch { refreshDesktopAudio() }
    }
    private var desktopAudioEdits = 0
    private var desktopAudioEditSerial = 0
    private fun editDesktopAudio(allowInterrupt: Boolean = false, successMessage: String? = null, action: suspend (DesktopAudioSnapshot) -> Result<Unit>) {
        val snapshot = _uiState.value.desktopAudio ?: return
        if (_uiState.value.desktopAudioBusy && !allowInterrupt) return
        val serial = ++desktopAudioEditSerial
        desktopAudioEdits++
        _uiState.update { it.copy(desktopAudioBusy = true, desktopAudioError = null, desktopAudioNotice = null) }
        viewModelScope.launch {
            try {
                val result = action(snapshot)
                // Reconcile even when a mutation's outcome is unknown; never replay it.
                if (serial == desktopAudioEditSerial) {
                    refreshDesktopAudio()
                    if (result.isSuccess) _uiState.update { it.copy(desktopAudioNotice = successMessage) }
                    result.onFailure { error -> _uiState.update { it.copy(desktopAudioError = error.message ?: "电脑音频操作失败") } }
                }
            } finally { desktopAudioEdits--; _uiState.update { it.copy(desktopAudioBusy = desktopAudioEdits > 0) } }
        }
    }
    fun onDesktopOutput(outputId: String) = editDesktopAudio { playbackHost.desktopAudio.selectOutput(it.zone.revision, outputId, it.targetGeneration) }
    fun onDesktopDsp(settings: kotlinx.serialization.json.JsonObject) = editDesktopAudio { playbackHost.desktopAudio.processing(it.dsp.revision, settings, it.targetGeneration, it.zone.zoneId) }
    fun onDesktopScene(id: String?) = editDesktopAudio { playbackHost.desktopAudio.scene(it.dsp.revision, id, it.targetGeneration, it.zone.zoneId) }
    fun onDesktopZoneTransport(kind: String) = editDesktopAudio(allowInterrupt = kind == "pause" || kind == "stop") {
        if (kind == "pause" || kind == "stop") playbackHost.desktopAudio.interrupt(it, kind)
        else playbackHost.desktopAudio.control(transportSnapshot(it), kind)
    }
    fun onDesktopZoneValue(kind: String, value: Double) = editDesktopAudio { playbackHost.desktopAudio.control(transportSnapshot(it), kind, value) }
    /**
     * zones.state carries the output revision, while the local zone's transport is fenced by its session
     * revision from zones.list. Bridge zones and groups already carry their transport revision.
     */
    private fun transportSnapshot(snapshot: DesktopAudioSnapshot): DesktopAudioSnapshot {
        if (snapshot.group != null || snapshot.zone.zoneId != "local") return snapshot
        val local = _uiState.value.desktopZoneSessions.singleOrNull { it.id == "local" } ?: return snapshot
        return snapshot.copy(zone = snapshot.zone.copy(revision = local.revision))
    }
    /** A window's own play/pause on the 声区 page: follow [zoneId] first when the snapshot shows another place. */
    fun onDesktopZoneTransportFor(zoneId: String, kind: String) {
        val state = _uiState.value
        if (state.desktopAudio?.zone?.zoneId == zoneId) return onDesktopZoneTransport(kind)
        if (state.desktopAudioBusy || state.desktopZoneSessions.none { it.id == zoneId }) return
        desktopZoneId = zoneId
        _uiState.update { it.copy(desktopAudio = null, desktopAudioError = null, desktopAudioNotice = null) }
        viewModelScope.launch {
            refreshDesktopAudio()
            if (desktopZoneId == zoneId && _uiState.value.desktopAudio?.zone?.zoneId == zoneId) onDesktopZoneTransport(kind)
        }
    }
    fun onDesktopHandoff(command: com.twilightecho.android.coreclient.DesktopSessionHandoff) = editDesktopAudio(
        successMessage = "已接力到「${command.target.name}」${if (command.resume) "继续播放" else "并暂停"}；源会话已暂停。") {
        playbackHost.desktopAudio.handoff(command)
    }
    fun onDesktopCreateGroup(command: com.twilightecho.android.coreclient.DesktopSyncGroupCreate) = editDesktopAudio(
        successMessage = "同步组已建立，队列暂停待播；成员原独立队列保留。") { playbackHost.desktopAudio.createGroup(command) }
    fun onDesktopRemoveGroup(group: com.twilightecho.android.coreclient.DesktopSyncGroup) = editDesktopAudio(
        successMessage = "已解除编组，各输出回到原独立队列并保持暂停。") { playbackHost.desktopAudio.removeGroup(group, it.targetGeneration) }
    fun onDesktopGroupAutoMix(group: com.twilightecho.android.coreclient.DesktopSyncGroup, mode: String) = editDesktopAudio(
        successMessage = "组 AutoMix 已保存，全组暂停待播。") { playbackHost.desktopAudio.groupAutoMix(group, mode, it.targetGeneration) }

    fun onSelectPlaybackTarget(phone: Boolean) {
        onDesktopAudioOpen(false)
        viewModelScope.launch { playbackHost.selectPlaybackTarget(phone).onFailure { error ->
            _uiState.update { it.copy(errorBanner = error.message ?: "无法切换播放目标") }
        } }
    }

    private fun requireLocal(): Boolean {
        val local = _uiState.value.operatingMode is CoreOperatingMode.StandaloneLocal
        if (!local) _uiState.update { it.copy(errorBanner = "此操作请在电脑端完成，或先切回本机音乐") }
        return local
    }

    fun onNewPlaylistNameDraftChanged(draft: String) {
        _uiState.update { it.copy(newPlaylistNameDraft = draft) }
    }

    internal fun onStreamingPlaylistSort(sort: com.twilightecho.android.coreclient.CollectionSort) {
        val detail = streamingPresenter.state.value.detail?.takeIf { it.isPlaylist } ?: return
        val key = streamingSortKey(streamingPresenter.state.value.accountId, detail)
        playbackHost.userPreferences.update { it.copy(collectionSorts = it.collectionSorts + (key to sort)) }
        streamingPresenter.playlistSort(sort)
    }

    internal fun onProviderHomePlaylistSort(sort: com.twilightecho.android.coreclient.CollectionSort) {
        val home = providerHomePresenter.state.value
        val detail = home.detail?.takeIf { it.isPlaylist } ?: return
        val key = providerSortKey(home.pluginId, home.profile?.userId, detail.key)
        playbackHost.userPreferences.update { it.copy(collectionSorts = it.collectionSorts + (key to sort)) }
        providerHomePresenter.playlistSort(sort)
    }

    internal fun onToggleStreamingPlaylistPin(playlist: StreamingCollection) {
        val accountId = streamingPresenter.state.value.accountId
        playbackHost.userPreferences.update { it.toggleHomePlaylistPin(NCM_PLUGIN_ID, accountId, playlist.id) }
    }

    internal fun onToggleProviderHomePlaylistPin(playlist: StreamingCollection) {
        val home = providerHomePresenter.state.value
        playbackHost.userPreferences.update { it.toggleHomePlaylistPin(home.pluginId, home.profile?.userId, playlist.id) }
    }

    internal fun onSelectHomeProvider(pluginId: String) {
        streamingPresenter.closeDetail()
        providerHomePresenter.root()
        playbackHost.userPreferences.update { it.copy(homeProviderId = pluginId) }
    }

    internal fun onPluginsClosed() {
        streamingPresenter.refreshAccount()
        providerHomePresenter.refreshActive(force = true)
    }

    fun onCreatePlaylist(seedWithCurrentTrack: Boolean = true) {
        if (!requireLocal()) return
        val name = _uiState.value.newPlaylistNameDraft.trim().ifEmpty { "未命名歌单 ${_uiState.value.playlists.size + 1}" }
        val seedIds = if (seedWithCurrentTrack) {
            listOfNotNull(_uiState.value.currentTrack?.id)
        } else {
            emptyList()
        }
        _uiState.update { it.copy(newPlaylistNameDraft = "") }
        launchForCurrentSource {
            reportResult(coreClient.createPlaylist(name = name, trackIds = seedIds))
        }
    }

    fun onDeletePlaylist(playlistId: String) {
        if (!requireLocal()) return
        launchForCurrentSource {
            reportResult(coreClient.deletePlaylist(playlistId))
        }
    }

    fun onAddCurrentTrackToPlaylist(playlistId: String) {
        if (!requireLocal()) return
        val currentId = _uiState.value.currentTrack?.id ?: return
        launchForCurrentSource {
            reportResult(coreClient.addTracksToPlaylist(playlistId, listOf(currentId)))
        }
    }

    fun onAddTrackToLocalPlaylist(playlistId: String, playlistName: String, track: CoreTrackView) {
        viewModelScope.launch {
            playbackHost.phoneLibraryClient.addTracksToPlaylist(playlistId, listOf(track.id)).fold(
                onSuccess = { banner("已加入「$playlistName」") },
                onFailure = { err -> banner(err.message ?: "加入歌单失败") }
            )
        }
    }

    fun onCreateLocalPlaylistWithTracks(name: String, tracks: List<CoreTrackView>) {
        val trimmed = name.trim().ifEmpty { "未命名歌单 ${_uiState.value.playlists.size + 1}" }
        viewModelScope.launch {
            playbackHost.phoneLibraryClient.createPlaylist(trimmed, tracks.map { it.id }).fold(
                onSuccess = {
                    banner(if (tracks.isEmpty()) "已创建歌单「$trimmed」" else "已创建歌单「$trimmed」并加入歌曲")
                },
                onFailure = { err -> banner(err.message ?: "创建歌单失败") }
            )
        }
    }

    fun onRemoveTrackFromLocalPlaylist(playlistId: String, track: CoreTrackView) {
        viewModelScope.launch {
            playbackHost.phoneLibraryClient.removeTrackFromPlaylist(playlistId, track.id).fold(
                onSuccess = { banner("已从歌单移除「${track.title}」") },
                onFailure = { err -> banner(err.message ?: "移除失败，请重试") }
            )
        }
    }

    fun onRemoveQueueEntry(entry: CoreQueueEntryView) {
        val state = _uiState.value
        if (state.queueTotal <= 0) return
        launchForCurrentSource {
            if (state.queueTotal <= 1) {
                coreClient.executeCommand(CoreTypedCommand.Stop)
                val latest = coreClient.snapshot.value?.queue
                if (latest != null) {
                    report(coreClient.executeCommand(
                        CoreTypedCommand.QueueEdit(latest.id, latest.revision, CoreQueueEdits.clear())
                    ))
                }
            } else {
                report(coreClient.executeCommand(
                    CoreTypedCommand.QueueEdit(state.queueId, state.queueRevision, CoreQueueEdits.remove(listOf(entry.occurrenceId)))
                ))
            }
        }
    }

    fun onPlayTrackIdsCollection(trackIds: List<String>) {
        if (trackIds.isEmpty()) return
        val tracks = collectionTracks(trackIds, _uiState.value.libraryTracks + _uiState.value.allTracks)
        if (tracks.size != trackIds.size) {
            _uiState.update { it.copy(errorBanner = "部分曲目尚未载入，请刷新音乐库") }
            return
        }
        onPlayTracks(tracks, tracks.first().id)
    }

    fun onToggleEqEnabled(enabled: Boolean? = null) {
        editAudio { it.copy(enabled = enabled ?: !it.enabled) }
    }

    fun onSelectEqPreset(presetName: String) {
        editAudio { it.copy(enabled = true, preset = presetName,
            bandsDb = CoreEqConfigView.PRESETS[presetName] ?: it.bandsDb, dsp = it.dsp.copy(eqMode = "graphic")) }
    }

    fun onSetEqPreamp(preampDb: Double) {
        editAudio { it.copy(preampDb = preampDb.coerceIn(-12.0, 12.0)) }
    }

    fun onSetEqBandGain(bandIndex: Int, gainDb: Double) {
        editAudio { config -> if (bandIndex !in config.bandsDb.indices) config else config.copy(
            enabled = true, preset = "Custom", bandsDb = config.bandsDb.toMutableList().apply {
                this[bandIndex] = gainDb.coerceIn(-12.0, 12.0) }) }
    }

    fun onToggleBitPerfect() {
        editAudio { it.copy(bitPerfect = !it.bitPerfect) }
    }

    fun onToggleGapless() {
        editAudio { it.copy(gapless = !it.gapless, dsp = it.dsp.copy(crossfadeSeconds = if (it.gapless) 0.0 else it.dsp.crossfadeSeconds)) }
    }

    fun onSetAutoMixMode(mode: String) {
        if (!requireLocal() || mode !in setOf("off", "natural", "dj")) return
        viewModelScope.launch {
            audioSettingsMutex.withLock {
                report(coreClient.executeCommand(CoreTypedCommand.SettingsEdit(key = "autoMixMode", valueJson = JsonPrimitive(mode).toString())))
            }
        }
    }

    private suspend fun applyAudioEdit(beforeApply: suspend (CoreEqConfigView) -> Boolean = { true },
        edit: (CoreEqConfigView) -> CoreEqConfigView): Boolean = audioSettingsMutex.withLock {
        if (!requireLocal()) return@withLock false
        // Read from Core: an output preset may have just changed the config this client's snapshot lags behind.
        val current = coreClient.getEqConfig().getOrNull() ?: coreClient.snapshot.value?.eqConfig ?: _uiState.value.eqConfig
        val updated = edit(current)
        if (!beforeApply(updated)) return@withLock false
        val result = coreClient.setEqConfig(updated)
        reportResult(result)
        if (result.isSuccess) _uiState.update { it.copy(eqConfig = coreClient.snapshot.value?.eqConfig ?: updated) }
        result.isSuccess
    }

    private fun editAudio(edit: (CoreEqConfigView) -> CoreEqConfigView) {
        if (!requireLocal()) return
        viewModelScope.launch { applyAudioEdit(edit = edit) }
    }

    /** One revision for edits spanning EQ and DSP fields, such as an AutoEQ import or its undo. */
    fun onEditAudio(edit: (CoreEqConfigView) -> CoreEqConfigView) = editAudio(edit)

    /** The ViewModel owns the commit even if the import panel closes while awaiting its response. */
    suspend fun onCommitAudioEdit(edit: (CoreEqConfigView) -> CoreEqConfigView): Result<CoreAudioEditReceipt> =
        viewModelScope.async {
            audioSettingsMutex.withLock {
                if (_uiState.value.operatingMode !is CoreOperatingMode.StandaloneLocal) {
                    Result.failure(IllegalStateException("此操作请在电脑端完成，或先切回本机音乐"))
                } else coreClient.commitAudioEdit(edit).onSuccess { receipt ->
                    _uiState.update { it.copy(eqConfig = receipt.committed) }
                }
            }
        }.await()

    fun onEditDspConfig(edit: (CoreDspConfig) -> CoreDspConfig) = editAudio {
        val config = edit(it.dsp)
        it.copy(dsp = config, gapless = if (config.crossfadeSeconds > 0) true else it.gapless)
    }

    fun onSelectOutputDevice(deviceId: String) {
        if (!requireLocal()) return
        viewModelScope.launch {
            try {
                applyAudioEdit(beforeApply = { config ->
                    require(!AndroidUsbDirectHost.isDirect(deviceId) || !config.dsp.usbPcmPassthrough) {
                        "请先关闭系统原样 PCM，再选择 USB 独占输出"
                    }
                    playbackHost.nativeAudioEngine.authorizeUsbDirectOutput(deviceId).also { granted ->
                        if (!granted) banner("未授权 USB 设备，输出选择未改变")
                    }
                }) { it.copy(dsp = it.dsp.copy(outputDeviceId = deviceId)) }
            } catch (error: CancellationException) { throw error }
            catch (error: Exception) { banner(error.message ?: "输出设备选择失败") }
        }
    }

    suspend fun readUsbHardwareVolume(deviceId: String) = withLocalUsbControls {
        playbackHost.nativeAudioEngine.readUsbHardwareVolume(deviceId)
    }

    suspend fun setUsbHardwareVolume(id: UsbHardwareControlId, db256: Int) = withLocalUsbControls {
        playbackHost.nativeAudioEngine.setUsbHardwareVolume(id, db256)
    }

    suspend fun setUsbHardwareMute(id: UsbHardwareControlId, muted: Boolean) = withLocalUsbControls {
        playbackHost.nativeAudioEngine.setUsbHardwareMute(id, muted)
    }

    private suspend fun <T> withLocalUsbControls(action: suspend () -> T): T {
        check(_uiState.value.operatingMode is CoreOperatingMode.StandaloneLocal) { "DAC 音量请切回本机播放后调节" }
        return action()
    }

    fun onSaveDspScene(name: String) = editAudio { config ->
        if (name.isBlank() || config.scenes.size >= 32) config else config.withSavedDspScene(name)
    }

    fun onApplyDspScene(id: String) = editAudio { config -> config.scenes.find { it.id == id }?.let(config::withScene) ?: config }

    fun onReapplyOutputPreset() = playbackHost.outputPresets.reapply()

    fun onDeleteDspScene(id: String) = editAudio { it.copy(scenes = it.scenes.filterNot { scene -> scene.id == id }) }

    fun onImportImpulseResponse(nodeId: String, uri: String) {
        if (!requireLocal()) return
        viewModelScope.launch {
            var imported: java.io.File? = null
            try {
                val file = playbackHost.importImpulseResponse(uri).also { imported = it }
                var appliedToNode = false
                val accepted = applyAudioEdit { config -> config.copy(dsp = config.dsp.copy(nodes = config.dsp.nodes.map { node ->
                    if (node.id != nodeId || node.type != "convolver") node else {
                        appliedToNode = true
                        node.copy(enabled = true, params = JsonObject(node.params + ("impulseResponsePath" to JsonPrimitive(file.absolutePath))))
                    }
                })) }
                if (!accepted || !appliedToNode) file.delete()
            } catch (error: Exception) {
                imported?.delete()
                _uiState.update { it.copy(errorBanner = error.message ?: "脉冲响应导入失败") }
            }
        }
    }

    fun onMonitorAudio(enabled: Boolean) {
        val previous = audioMonitorJob
        previous?.cancel()
        audioMonitorJob = null
        if (!enabled) return
        audioMonitorJob = viewModelScope.launch {
            previous?.join()
            try {
                if (_uiState.value.operatingMode !is CoreOperatingMode.StandaloneLocal) return@launch
                playbackHost.nativeAudioEngine.setVisualizationDemand(true)
                while (isActive && _uiState.value.operatingMode is CoreOperatingMode.StandaloneLocal) {
                    val status = playbackHost.nativeAudioEngine.getDspStatus()
                    val visualization = playbackHost.nativeAudioEngine.getVisualization()
                    val levels = audioMonitorLevels(visualization)
                    val devices = playbackHost.audioDeviceAdapter.listOutputDevices().map {
                        AudioOutputDeviceUi(it.deviceId.toString(), it.deviceName, it.supportedSampleRates)
                    } + playbackHost.nativeAudioEngine.usbDirectOutputs().map {
                        AudioOutputDeviceUi(it.id, "${it.name} · USB 独占", dopConfirmationKey = it.dopConfirmationKey)
                    }
                    val rates = playbackHost.audioDeviceAdapter.sampleRatesForOutput("auto")
                    _uiState.update { it.copy(dspStatus = status, audioLevels = levels, audioDevices = devices,
                        activeOutputSampleRates = rates, audioMonitorError = null) }
                    delay(100L)
                }
            } catch (error: kotlinx.coroutines.CancellationException) { throw error }
            catch (error: Exception) { _uiState.update { it.copy(audioMonitorError = error.message ?: "音频状态读取失败") } }
            finally { withContext(NonCancellable) { playbackHost.nativeAudioEngine.setVisualizationDemand(false) } }
        }
    }

    private fun resolvedNcmSongId(track: CoreTrackView?): String? {
        if (track?.source?.startsWith("provider://ncm/") != true) return null
        return NcmFallbackUri.directSongId(track.source)
            ?: track.ncmSongId?.takeIf { it.matches(NCM_DIGITS_REGEX) }
            ?: NcmFallbackUri.parse(track.source)?.let { playbackHost.cachedNcmFallbackMatch(it)?.ncmSongId }
                ?.takeIf { it.matches(NCM_DIGITS_REGEX) }
    }

    fun onToggleFavoriteCurrentTrack() {
        if (!requireLocal()) return
        val track = _uiState.value.currentTrack ?: return
        if (track.source?.startsWith("provider://ncm/") == true) {
            if (streamingPresenter.state.value.favoriteTrackId != null) {
                streamingPresenter.toggleFavorite()
            } else if (NcmFallbackUri.isFallbackMatchSource(track.source)) {
                viewModelScope.launch {
                    val matched = playbackHost.resolveNcmFallbackMatch(track)
                    val ncmId = matched?.ncmSongId?.takeIf { it.matches(NCM_DIGITS_REGEX) }
                    if (ncmId == null) {
                        banner("网易云上没有找到「${track.title}」")
                    } else if (_uiState.value.currentTrack?.id == track.id) {
                        streamingPresenter.observeTrack(track.copy(ncmSongId = ncmId))
                        streamingPresenter.toggleFavorite()
                    }
                }
            }
            return
        }
        launchForCurrentSource {
            reportResult(coreClient.toggleFavorite(track.id))
        }
    }

    fun onAddBookmarkAtCurrentPosition(customLabel: String? = null) {
        if (!requireLocal()) return
        val track = _uiState.value.currentTrack ?: return
        val posSec = _uiState.value.displayedPositionSeconds
        val label = customLabel?.takeIf { it.isNotBlank() }
            ?: formatDurationSeconds(posSec)
        launchForCurrentSource {
            reportResult(coreClient.addBookmark(
                trackId = track.id,
                positionSec = posSec,
                label = label
            ))
        }
    }

    fun onRemoveBookmark(bookmarkId: String) {
        if (!requireLocal()) return
        launchForCurrentSource {
            reportResult(coreClient.removeBookmark(bookmarkId))
        }
    }

    fun currentLyricsSourceKey(): String = when (val mode = _uiState.value.operatingMode) {
        is CoreOperatingMode.RemoteDesktopCore -> mode.baseUrl
        CoreOperatingMode.StandaloneLocal -> "local"
    }

    fun onImportLyricsDocument(trackId: String, sourceKey: String, uri: String) {
        if (!requireLocal()) return
        viewModelScope.launch {
            runCatching {
                check(sourceKey == currentLyricsSourceKey()) { "播放来源已切换，请重新选择歌词文件" }
                val text = withContext(Dispatchers.IO) {
                    when (val resource = playbackHost.resourceAccessAdapter.openReadStream(uri)) {
                        is com.twilightecho.android.runtimehost.ResourceAccessResult.Ok ->
                            resource.value.bufferedReader().use { it.readText().removePrefix("\uFEFF") }
                        is com.twilightecho.android.runtimehost.ResourceAccessResult.Error -> error(resource.message)
                    }
                }
                require(text.isNotBlank()) { "歌词文件为空，请选择 LRC 文件" }
                check(sourceKey == currentLyricsSourceKey()) { "播放来源已切换，请重新选择歌词文件" }
                coreClient.importLrcLyrics(trackId, text).getOrThrow()
            }.onFailure { error -> _uiState.update { it.copy(errorBanner = error.message ?: "歌词导入失败") } }
        }
    }

    fun onSearchQueryChanged(query: String) {
        _uiState.update { it.copy(searchQuery = query, isSearching = query.isNotBlank(), searchError = null,
            librarySearchCategory = if (query.isBlank()) SearchCategory.SONGS else it.librarySearchCategory,
            searchResults = if (query.isBlank()) it.allTracks else it.searchResults) }
        searchText.value = query
        ncmSearch.query(query)
        providerSearchPresenter.query(query)
    }

    fun onSelectSearchSource(source: SearchSource) {
        _uiState.update { it.copy(searchSource = source) }
        ncmSearch.active(source == SearchSource.NETEASE)
        providerSearchPresenter.active(source == SearchSource.PROVIDER)
    }
    fun onSelectLibrarySearchCategory(category: SearchCategory) { _uiState.update { it.copy(librarySearchCategory = category) } }
    fun onSelectSearchProvider(pluginId: String) {
        val option = _uiState.value.searchProviders.find { it.pluginId == pluginId } ?: return
        onSelectSearchSource(SearchSource.PROVIDER)
        providerSearchPresenter.select(option)
    }
    fun onSelectProviderSearchCategory(category: SearchCategory) = providerSearchPresenter.category(category)
    fun onProviderSearchPage(offset: Int) = providerSearchPresenter.search(offset)
    fun onSelectNcmSearchCategory(category: NcmSearchCategory) = ncmSearch.category(category)
    fun onNcmSearchPage(offset: Int) = ncmSearch.search(offset)
    fun onSubmitSearch() { when (_uiState.value.searchSource) {
        SearchSource.NETEASE -> ncmSearch.search()
        SearchSource.PROVIDER -> providerSearchPresenter.search()
        SearchSource.LIBRARY -> Unit
    } }

    fun onRefreshLibrary() {
        if (desktopCatalogMode()) desktopLibrary.refreshCurrent()
        libraryLoader.refresh()
        playbackHost.connectedDesktops.value.forEach { playbackHost.refreshDesktopIndex(it, force = false) }
    }
    fun onRetrySearch() {
        if (_uiState.value.searchSource == SearchSource.NETEASE) ncmSearch.search(ncmSearch.state.value.offset)
        else if (_uiState.value.searchSource == SearchSource.PROVIDER) providerSearchPresenter.search(providerSearchPresenter.state.value.offset)
        else libraryLoader.refresh()
    }
    fun onDismissError() { _uiState.update { it.copy(errorBanner = null) } }

    fun onScanDeviceMusic() {
        if (_uiState.value.isScanningLocalMusic) return
        _uiState.update {
            it.copy(
                isScanningLocalMusic = true,
                scanStatusMessage = "正在读取音乐文件夹…"
            )
        }
        viewModelScope.launch {
            val result = playbackHost.scanAndSyncDeviceMusic()
            result.fold(
                onSuccess = { summary ->
                    val message = if (summary.folderCount == 0 && summary.unreadableFolders.isEmpty()) {
                        "尚未选择音乐文件夹"
                    } else {
                        buildList {
                            add("已从音乐文件夹同步 ${summary.songs} 首歌曲")
                            if (summary.cueSongs > 0) add("其中 ${summary.cueSongs} 首来自 CUE 分轨")
                            if (summary.sacdSongs > 0) add("${summary.sacdSongs} 首来自 SACD ISO")
                            if (summary.unreadableFolders.isNotEmpty()) add("${summary.unreadableFolders.size} 个文件夹无法读取")
                            if (summary.skipped.isNotEmpty()) add("${summary.skipped.size} 个 CUE 未分轨")
                            if (summary.skippedFiles.isNotEmpty()) add("${summary.skippedFiles.size} 个音频文件无法读取")
                            if (summary.ambiguousExclusions > 0) add("${summary.ambiguousExclusions} 条旧移除记录涉及多个来源")
                        }.joinToString("，")
                    }
                    _uiState.update {
                        it.copy(
                            isScanningLocalMusic = false,
                            scanStatusMessage = message,
                            scanDetails = summary.unreadableFolders.map { folder -> "${folder.label}：无法读取，请移除后重新添加" } +
                                summary.skipped.map { skip -> "${skip.sheetName}：${skip.reason}" } +
                                summary.skippedFiles.map { skip -> "${skip.fileName}：${skip.reason}" } +
                                if (summary.ambiguousExclusions > 0) listOf("旧移除记录未保存文件来源，仍按原范围隐藏；如需按来源重新选择，请先恢复已移除歌曲。")
                                else emptyList()
                        )
                    }
                    libraryLoader.refresh()
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isScanningLocalMusic = false,
                            scanStatusMessage = "读取文件夹失败: ${err.message}",
                            scanDetails = emptyList()
                        )
                    }
                }
            )
        }
    }

    /** Keeps the folder from the system picker; false, with the reason shown, when Android refuses. */
    fun onAddMusicFolder(uri: String): Boolean = playbackHost.addMusicFolder(uri).fold(
        onSuccess = { true },
        onFailure = { _uiState.update { it.copy(scanStatusMessage = "无法保存这个文件夹的访问权限，请重新选择") }; false }
    )

    /** Drops the folder's songs at once by re-reading the remaining selected folders. */
    fun onRemoveMusicFolder(uri: String) {
        playbackHost.removeMusicFolder(uri)
        onScanDeviceMusic()
    }

    fun onDeleteLocalTrack(track: CoreTrackView) {
        viewModelScope.launch {
            playbackHost.deleteLocalTrack(track.id).fold(
                onSuccess = {
                    libraryLoader.refresh()
                    banner("已从音乐库移除「${track.title}」")
                },
                onFailure = { err -> banner(err.message ?: "移除失败，请重试") }
            )
        }
    }

    fun onRestoreExcludedLocalTracks() {
        if (_uiState.value.isScanningLocalMusic) return
        _uiState.update {
            it.copy(
                isScanningLocalMusic = true,
                scanStatusMessage = "正在恢复已移除的歌曲并重新读取文件夹…"
            )
        }
        viewModelScope.launch {
            playbackHost.restoreExcludedLocalTracks().fold(
                onSuccess = { summary ->
                    val message = buildList {
                        add("已恢复并同步 ${summary.songs} 首歌曲")
                        if (summary.cueSongs > 0) add("其中 ${summary.cueSongs} 首来自 CUE 分轨")
                        if (summary.sacdSongs > 0) add("${summary.sacdSongs} 首来自 SACD ISO")
                    }.joinToString("，")
                    _uiState.update {
                        it.copy(
                            isScanningLocalMusic = false,
                            scanStatusMessage = message,
                            scanDetails = summary.unreadableFolders.map { folder -> "${folder.label}：无法读取，请移除后重新添加" } +
                                summary.skipped.map { skip -> "${skip.sheetName}：${skip.reason}" } +
                                summary.skippedFiles.map { skip -> "${skip.fileName}：${skip.reason}" }
                        )
                    }
                    libraryLoader.refresh()
                    banner("已恢复移除记录并更新音乐库")
                },
                onFailure = { err ->
                    _uiState.update {
                        it.copy(
                            isScanningLocalMusic = false,
                            scanStatusMessage = "恢复失败: ${err.message}",
                            scanDetails = emptyList()
                        )
                    }
                    banner(err.message ?: "恢复失败，请重试")
                }
            )
        }
    }

    fun onResetLocalMusicLibrary(clearMusicFolders: Boolean = false) {
        if (_uiState.value.isScanningLocalMusic) return
        viewModelScope.launch {
            playbackHost.resetLocalMusicLibrary(clearMusicFolders).fold(
                onSuccess = {
                    val statusMsg = if (clearMusicFolders) {
                        "已重置本机音乐库并移除所有音乐文件夹"
                    } else {
                        "已重置本机音乐库"
                    }
                    _uiState.update {
                        it.copy(
                            scanStatusMessage = statusMsg,
                            scanDetails = emptyList()
                        )
                    }
                    libraryLoader.refresh()
                    banner("音乐库已重置")
                },
                onFailure = { err -> banner(err.message ?: "重置音乐库失败，请重试") }
            )
        }
    }

    fun onInspectTrack(track: CoreTrackView) {
        val owner = ownerOf(track)
        val desktopLabel = owner?.let { id ->
            playbackHost.desktopLibraries.value.find { it.serverId == id }?.hostLabel ?: "已配对电脑"
        }
        val sourceLabel = describeTrackOrigin(track, desktopLabel)
        _uiState.update {
            it.copy(
                inspectedTrack = TrackInspectionUiState(
                    track = track,
                    sourceLabel = sourceLabel,
                    details = null,
                    loading = true
                )
            )
        }
        viewModelScope.launch {
            val probed = runCatching { playbackHost.inspectTrackMetadata(track) }.getOrNull()
            _uiState.update { current ->
                val active = current.inspectedTrack
                if (active == null || active.track.id != track.id) current
                else current.copy(inspectedTrack = active.copy(details = probed, loading = false))
            }
        }
    }

    fun onDismissTrackInspection() {
        _uiState.update { it.copy(inspectedTrack = null) }
    }

    fun onPlayNext(track: CoreTrackView) {
        if (track.unavailableReason != null) {
            banner("无法播放：${track.unavailableReason}")
            return
        }
        val owner = ownerOf(track)
        val isPhoneTrack = track.id in _uiState.value.phoneTrackIds
        val isStreamingProvider = track.source?.startsWith("provider://") == true ||
            (track.ncmSongId != null && !isPhoneTrack && owner == null)

        if (isStreamingProvider) {
            val isNcm = track.source?.startsWith("provider://ncm/") == true || track.ncmSongId != null
            if (isNcm && _uiState.value.streaming.access != StreamingAccess.READY) {
                banner("请先登录网易云音乐账号")
                return
            }
            val playable = if (!track.source.isNullOrBlank()) track
            else track.ncmSongId?.takeIf { it.isNotBlank() }?.let { track.copy(source = "provider://ncm/$it") } ?: track
            viewModelScope.launch {
                val snapshot = playbackHost.selectPlaybackTarget(phone = true).getOrElse { err ->
                    banner(err.message ?: "无法切换播放目标")
                    return@launch
                }
                insertNextOrStartOnClient(coreClient, snapshot, playable, localAudioFocus = true)
            }
            return
        }

        val online = playbackHost.connectedDesktops.value
        if (_uiState.value.operatingMode is CoreOperatingMode.RemoteDesktopCore) {
            val target = playbackHost.playbackDesktopServerId()
            when {
                owner == null -> banner("手机里的歌曲不能在电脑上播放，请把播放设备切换到此手机")
                target == null -> banner("电脑未连接，请把播放设备切换到此手机")
                owner != target -> banner("这首歌在另一台电脑上，请把播放设备切换到此手机")
                owner !in online -> {
                    if (owner in confirmedOfflineFallbackDesktops && ncmEnabled()) {
                        playNextOfflineFallback(track)
                    } else {
                        openDisconnectPrompt(listOf(track), track, owner, ::ownerOf, playNextOnly = true)
                    }
                }
                else -> {
                    val snap = coreClient.snapshot.value
                    val queue = snap?.queue
                    if (queue != null && queue.total > 0) {
                        val afterId = resolveInsertAfterOccurrenceId(snap, coreClient.queueWindow.value.items)
                        val beforeId = if (afterId == null && queue.index < 0) {
                            coreClient.queueWindow.value.items.minByOrNull { it.index }?.occurrenceId
                        } else null
                        val edit = CoreQueueEdits.insertTrackIds(
                            trackIds = listOf(track.id),
                            afterEntryId = afterId,
                            beforeEntryId = beforeId
                        )
                        launchForCurrentSource {
                            val result = coreClient.executeCommand(CoreTypedCommand.QueueEdit(queue.id, queue.revision, edit))
                            if (report(result)) {
                                banner("已设为下一首播放「${track.title}」")
                            }
                        }
                    } else {
                        playOnDesktop(target, listOf(track), track, ::ownerOf)
                    }
                }
            }
            return
        }

        if (owner != null && owner !in online) {
            if (owner in confirmedOfflineFallbackDesktops && ncmEnabled()) {
                playNextOfflineFallback(track)
            } else {
                openDisconnectPrompt(listOf(track), track, owner, ::ownerOf, playNextOnly = true)
            }
            return
        }
        if (owner != null && track.catalog == null) {
            banner("这首歌缺少电脑端的音源信息，请刷新音乐库")
            return
        }

        viewModelScope.launch {
            val playable = try {
                if (owner == null) track
                else playbackHost.desktopStreamTracks(owner, listOf(track)).single().also {
                    desktopLibrary.aliasArtwork(it.id, track.id)
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                banner(error.message ?: "无法载入歌曲，请重试")
                return@launch
            }
            insertNextOrStartOnClient(coreClient, coreClient.snapshot.value, playable, localAudioFocus = true)
        }
    }

    private fun playNextOfflineFallback(track: CoreTrackView, knownMatch: CoreTrackView? = null) {
        viewModelScope.launch {
            val match = knownMatch
                ?: playbackHost.cachedNcmFallbackMatch(track)
                ?: playbackHost.resolveNcmFallbackMatch(track)
            if (match == null && NcmFallbackUri.directSongId(track.source) == null &&
                track.ncmSongId?.matches(NCM_DIGITS_REGEX) != true
            ) {
                banner("网易云上没有找到「${track.title}」")
                return@launch
            }
            val snapshot = playbackHost.selectPlaybackTarget(phone = true).getOrElse { err ->
                banner(err.message ?: "无法切换播放目标")
                return@launch
            }
            insertNextOrStartOnClient(
                coreClient,
                snapshot,
                offlineNcmFallbackTrack(track, match),
                localAudioFocus = true
            )
        }
    }

    private suspend fun insertNextOrStartOnClient(
        client: CoreClient,
        snapshot: CoreSnapshot?,
        playable: CoreTrackView,
        localAudioFocus: Boolean
    ) {
        val queue = snapshot?.queue
        if (queue != null && queue.total > 0) {
            val afterId = resolveInsertAfterOccurrenceId(snapshot, client.queueWindow.value.items)
            val beforeId = if (afterId == null && queue.index < 0) {
                client.queueWindow.value.items.minByOrNull { it.index }?.occurrenceId
            } else null
            val edit = CoreQueueEdits.insertTracks(
                tracks = listOf(playable),
                afterEntryId = afterId,
                beforeEntryId = beforeId
            )
            val result = client.executeCommand(CoreTypedCommand.QueueEdit(queue.id, queue.revision, edit))
            if (report(result)) {
                banner("已设为下一首播放「${playable.title}」")
            }
        } else {
            val origin = playbackHost.switchableTransport.generation
            val result = client.executeCommand(
                CoreTypedCommand.ReplaceQueue(
                    revision = queue?.revision,
                    tracks = listOf(playable),
                    startIndex = 0,
                    play = !localAudioFocus
                )
            )
            if (report(result) && localAudioFocus && origin == playbackHost.switchableTransport.generation) {
                if (report(playbackHost.requestFocusAndPlay(0.0))) {
                    banner("正在播放「${playable.title}」")
                }
            }
        }
    }

    fun onPlayTrackFromLibrary(track: CoreTrackView) {
        val currentList = _uiState.value.searchResults.ifEmpty { listOf(track) }
        onPlayTracks(if (currentList.any { it.id == track.id }) currentList else listOf(track), track.id)
    }

    fun onPlayTracks(tracks: List<CoreTrackView>, startTrackId: String) = playTracks(tracks, startTrackId, ::ownerOf)

    /** The computer a listed song lives on, or null for the phone's own songs. */
    private fun ownerOf(track: CoreTrackView): String? = if (track.id.startsWith("offline-download:")) null else trackOwners[track.id]
        ?: (playbackHost.librarySource.value as? LibrarySource.Desktop)?.serverId?.takeIf {
            track.id.startsWith("remote-track:") || (track.catalog != null && track.id !in _uiState.value.phoneTrackIds)
        }

    /** Whether the device that plays right now can reach this song. */
    private fun reachable(track: CoreTrackView): Boolean {
        val owner = ownerOf(track)
        val online = playbackHost.connectedDesktops.value
        return if (_uiState.value.operatingMode is CoreOperatingMode.RemoteDesktopCore)
            owner != null && owner == playbackHost.playbackDesktopServerId() && owner in online
        else owner == null || playbackHost.offlineTrack(owner, track) != null || owner in online && track.catalog != null
    }

    private fun reachableOrConfirmedFallback(track: CoreTrackView): Boolean {
        if (reachable(track)) return true
        if (_uiState.value.operatingMode !is CoreOperatingMode.StandaloneLocal || !ncmEnabled()) return false
        val owner = ownerOf(track)
        return owner != null && owner in confirmedOfflineFallbackDesktops
    }

    private fun playTracks(tracks: List<CoreTrackView>, startTrackId: String, ownerOf: (CoreTrackView) -> String?) {
        val start = tracks.firstOrNull { it.id == startTrackId } ?: return
        val startOwner = ownerOf(start)
        val online = playbackHost.connectedDesktops.value
        if (_uiState.value.operatingMode is CoreOperatingMode.RemoteDesktopCore) {
            val target = playbackHost.playbackDesktopServerId()
            when {
                startOwner == null -> banner("手机里的歌曲不能在电脑上播放，请把播放设备切换到此手机")
                target == null -> banner("电脑未连接，请把播放设备切换到此手机")
                startOwner != target -> banner("这首歌在另一台电脑上，请把播放设备切换到此手机")
                startOwner !in online -> {
                    if (startOwner in confirmedOfflineFallbackDesktops && ncmEnabled()) {
                        playTracksWithOfflineFallback(tracks, startTrackId, ownerOf, initialMatch = null)
                    } else {
                        openDisconnectPrompt(tracks, start, startOwner, ownerOf)
                    }
                }
                else -> playOnDesktop(target, tracks, start, ownerOf)
            }
            return
        }
        if (startOwner != null && startOwner !in online && playbackHost.offlineTrack(startOwner, start) == null) {
            if (startOwner in confirmedOfflineFallbackDesktops && ncmEnabled()) {
                playTracksWithOfflineFallback(tracks, startTrackId, ownerOf, initialMatch = null)
            } else {
                openDisconnectPrompt(tracks, start, startOwner, ownerOf)
            }
            return
        }
        if (startOwner != null && start.catalog == null) { banner("这首歌缺少电脑端的音源信息，请刷新音乐库"); return }
        val allowConfirmedFallback = ncmEnabled()
        // The phone streams online computer songs directly, and plays confirmed offline computers via NetEase Cloud Music.
        val playable = tracks.filter { track ->
            val owner = ownerOf(track)
            owner == null || playbackHost.offlineTrack(owner, track) != null || (owner in online && track.catalog != null) ||
                (allowConfirmedFallback && owner in confirmedOfflineFallbackDesktops)
        }
        val skipped = tracks.size - playable.size
        val startIndex = playable.indexOfFirst { it.id == startTrackId }
        if (startIndex < 0) return
        val expectedRev = _uiState.value.queueRevision
        val origin = playbackHost.switchableTransport.generation
        val request = ++playTracksRequest
        playTracksJob?.cancel()
        offlineFallbackJob?.cancel()
        fallbackPrewarmJob?.cancel()
        playTracksJob = viewModelScope.launch {
            if (request != playTracksRequest || origin != playbackHost.switchableTransport.generation) return@launch
            var hasOfflineFallback = false
            val queue = try {
                playable.map { track ->
                    val serverId = ownerOf(track) ?: return@map track
                    playbackHost.offlineTrack(serverId, track)?.let { return@map it }
                    if (serverId in playbackHost.connectedDesktops.value && track.catalog != null) {
                        playbackHost.desktopStreamTracks(serverId, listOf(track)).single().also { desktopLibrary.aliasArtwork(it.id, track.id) }
                    } else {
                        hasOfflineFallback = true
                        offlineNcmFallbackTrack(track, playbackHost.cachedNcmFallbackMatch(track))
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) { banner(error.message ?: "播放失败，请重试"); return@launch }
            if (request != playTracksRequest || origin != playbackHost.switchableTransport.generation) return@launch
            val result = coreClient.executeCommand(CoreTypedCommand.ReplaceQueue(revision = expectedRev, tracks = queue,
                startIndex = startIndex, play = false))
            if (!report(result) || request != playTracksRequest || origin != playbackHost.switchableTransport.generation) return@launch
            report(playbackHost.requestFocusAndPlay(0.0))
            _uiState.update { it.copy(isLibrarySheetOpen = false,
                errorBanner = if (skipped > 0) "已跳过 $skipped 首电脑上的歌曲：电脑未连接" else it.errorBanner) }
            if (hasOfflineFallback) {
                startFallbackPrewarm(playable, startIndex, ownerOf, origin)
            }
        }
    }

    private fun playTracksWithOfflineFallback(
        tracks: List<CoreTrackView>,
        startTrackId: String,
        ownerOf: (CoreTrackView) -> String?,
        initialMatch: CoreTrackView?
    ) {
        val onlineSnapshot = playbackHost.connectedDesktops.value
        val playable = tracks.filter { track ->
            val owner = ownerOf(track)
            owner == null || (owner in onlineSnapshot && track.catalog != null) || (owner !in onlineSnapshot && ncmEnabled())
        }
        val initialStartIndex = playable.indexOfFirst { it.id == startTrackId }
        if (initialStartIndex < 0) return
        val start = playable[initialStartIndex]
        val request = ++playTracksRequest
        playTracksJob?.cancel()
        offlineFallbackJob?.cancel()
        fallbackPrewarmJob?.cancel()
        offlineFallbackJob = viewModelScope.launch {
            val snapshot = playbackHost.selectPlaybackTarget(phone = true).getOrElse { err ->
                banner(err.message ?: "无法切换播放目标")
                return@launch
            }
            val origin = playbackHost.switchableTransport.generation
            if (request != playTracksRequest) return@launch

            var activeIndex = initialStartIndex
            var activeMatch = initialMatch
            var skippedTitle: String? = null
            if (activeMatch == null) {
                val probeLimit = minOf(playable.size, 6)
                var foundPlayable = false
                for (step in 0 until probeLimit) {
                    val idx = (initialStartIndex + step) % playable.size
                    val candidate = playable[idx]
                    val owner = ownerOf(candidate)
                    val isOnlineOrLocal = owner == null ||
                        (owner in playbackHost.connectedDesktops.value && candidate.catalog != null)
                    val hasDirectNcm = NcmFallbackUri.directSongId(candidate.source) != null ||
                        candidate.ncmSongId?.matches(NCM_DIGITS_REGEX) == true
                    if (isOnlineOrLocal || hasDirectNcm) {
                        activeIndex = idx
                        foundPlayable = true
                        break
                    }
                    val matched = playbackHost.cachedNcmFallbackMatch(candidate)
                        ?: playbackHost.resolveNcmFallbackMatch(candidate)
                    if (request != playTracksRequest || origin != playbackHost.switchableTransport.generation) return@launch
                    if (matched != null) {
                        activeIndex = idx
                        activeMatch = matched
                        foundPlayable = true
                        break
                    } else if (skippedTitle == null) {
                        skippedTitle = candidate.title
                    }
                }
                if (!foundPlayable) {
                    if (playable.size <= probeLimit) {
                        banner(if (playable.size == 1) "网易云上没有找到「${start.title}」" else "网易云上没有找到可播放的歌曲")
                        return@launch
                    }
                    activeIndex = (initialStartIndex + probeLimit) % playable.size
                }
            }

            val currentOnline = playbackHost.connectedDesktops.value
            val queue = try {
                playable.mapIndexed { idx, track ->
                    val serverId = ownerOf(track) ?: return@mapIndexed track
                    if (serverId in currentOnline && track.catalog != null) {
                        playbackHost.desktopStreamTracks(serverId, listOf(track)).single().also {
                            desktopLibrary.aliasArtwork(it.id, track.id)
                        }
                    } else {
                        val known = if (idx == activeIndex) {
                            activeMatch ?: playbackHost.cachedNcmFallbackMatch(track)
                        } else {
                            playbackHost.cachedNcmFallbackMatch(track)
                        }
                        offlineNcmFallbackTrack(track, known)
                    }
                }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Exception) {
                banner(error.message ?: "播放失败，请重试")
                return@launch
            }
            if (request != playTracksRequest || origin != playbackHost.switchableTransport.generation) return@launch
            val revision = coreClient.snapshot.value?.queue?.revision ?: snapshot.queue?.revision
            val result = coreClient.executeCommand(
                CoreTypedCommand.ReplaceQueue(
                    revision = revision,
                    tracks = queue,
                    startIndex = activeIndex,
                    play = false
                )
            )
            if (!report(result) || request != playTracksRequest || origin != playbackHost.switchableTransport.generation) return@launch
            report(playbackHost.requestFocusAndPlay(0.0))
            _uiState.update {
                it.copy(
                    isLibrarySheetOpen = false,
                    errorBanner = if (skippedTitle != null) "网易云未找到「$skippedTitle」，已自动跳到下一首" else it.errorBanner
                )
            }
            startFallbackPrewarm(playable, activeIndex, ownerOf, origin)
        }
    }

    /** Gently pre-resolves upcoming offline tracks in the background for instant transitions & gapless preloading. */
    private fun startFallbackPrewarm(
        tracks: List<CoreTrackView>,
        startIndex: Int,
        ownerOf: (CoreTrackView) -> String?,
        expectedGeneration: Long
    ) {
        fallbackPrewarmJob?.cancel()
        if (tracks.size <= 1) return
        fallbackPrewarmJob = viewModelScope.launch {
            var prewarmed = 0
            for (step in 1 until tracks.size) {
                if (prewarmed >= FALLBACK_PREWARM_LIMIT) break
                if (expectedGeneration != playbackHost.switchableTransport.generation || !ncmEnabled()) break
                val candidate = tracks[(startIndex + step) % tracks.size]
                val owner = ownerOf(candidate) ?: continue
                if (owner in playbackHost.connectedDesktops.value) continue
                if (NcmFallbackUri.directSongId(candidate.source) != null ||
                    candidate.ncmSongId?.matches(NCM_DIGITS_REGEX) == true
                ) continue
                if (playbackHost.cachedNcmFallbackMatch(candidate) != null) continue
                playbackHost.resolveNcmFallbackMatch(candidate)
                prewarmed++
                delay(FALLBACK_PREWARM_SPACING_MS)
            }
        }
    }

    /** A computer plays its own songs; at most [DESKTOP_QUEUE_LIMIT] around the chosen one. */
    private fun playOnDesktop(serverId: String, tracks: List<CoreTrackView>, start: CoreTrackView, ownerOf: (CoreTrackView) -> String?) {
        val own = tracks.filter { ownerOf(it) == serverId }
        val index = own.indexOfFirst { it.id == start.id }
        val from = (index - DESKTOP_QUEUE_LIMIT / 2).coerceIn(0, (own.size - DESKTOP_QUEUE_LIMIT).coerceAtLeast(0))
        val window = own.subList(from, minOf(own.size, from + DESKTOP_QUEUE_LIMIT)).map { it.copy(queueEntryId = null) }
        val expectedRev = _uiState.value.queueRevision
        launchForCurrentSource {
            val result = coreClient.executeCommand(CoreTypedCommand.ReplaceQueue(revision = expectedRev, tracks = window,
                startIndex = index - from, play = true))
            val catalog = start.catalog
            if (result.errorOrNull()?.code == CoreErrorCode.NOT_FOUND && catalog != null) {
                // The computer restarted since its list was copied: play the song by its lasting reference and copy the list again.
                playbackHost.refreshDesktopIndex(serverId)
                report(coreClient.executeCommand(CoreTypedCommand.PlayCatalogSource(catalog.sourceId, catalog.revision)))
            } else if (report(result)) _uiState.update { it.copy(isLibrarySheetOpen = false) }
        }
    }

    private fun openDisconnectPrompt(
        tracks: List<CoreTrackView>,
        track: CoreTrackView,
        serverId: String,
        ownerOf: (CoreTrackView) -> String?,
        playNextOnly: Boolean = false
    ) {
        val label = playbackHost.desktopLibraries.value.find { it.serverId == serverId }?.hostLabel ?: "电脑"
        val ownersMap = buildMap { tracks.forEach { t -> ownerOf(t)?.let { put(t.id, it) } } }
        val online = playbackHost.connectedDesktops.value
        val offlineCount = if (playNextOnly) 1 else tracks.count { t -> ownersMap[t.id]?.let { it !in online } == true }.coerceAtLeast(1)
        pendingPlay = PendingPlay(tracks, track.id, ownersMap, playNextOnly = playNextOnly)
        val fallback = ncmEnabled()
        promptJob?.cancel()
        _uiState.update {
            it.copy(
                disconnectPrompt = DisconnectPrompt(
                    track = track,
                    serverId = serverId,
                    hostLabel = label,
                    streamingFallback = fallback,
                    searching = fallback,
                    listCount = offlineCount
                )
            )
        }
        if (!fallback) return
        promptJob = viewModelScope.launch {
            val match = try {
                playbackHost.cachedNcmFallbackMatch(track)
                    ?: streamingPresenter.findMatch(track)?.also { playbackHost.rememberNcmFallbackMatch(track, it) }
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (error: Exception) {
                null
            }
            _uiState.update { state -> state.copy(disconnectPrompt = state.disconnectPrompt?.let { prompt ->
                if (prompt.track.id == track.id) prompt.copy(searching = false, match = match) else prompt }) }
        }
    }

    /** Plays the chosen song and its entire list from NetEase Cloud Music on the phone. */
    fun onDisconnectPlayStreaming() {
        val prompt = _uiState.value.disconnectPrompt ?: return
        val match = prompt.match ?: return
        val pending = pendingPlay
        playbackHost.rememberNcmFallbackMatch(prompt.track, match)
        val online = playbackHost.connectedDesktops.value
        confirmedOfflineFallbackDesktops.add(prompt.serverId)
        pending?.owners?.values?.forEach { serverId ->
            if (serverId !in online) confirmedOfflineFallbackDesktops.add(serverId)
        }
        onDismissDisconnectPrompt()
        when {
            pending == null -> onPlayProviderTracks(listOf(match), match)
            pending.playNextOnly -> playNextOfflineFallback(prompt.track, knownMatch = match)
            else -> playTracksWithOfflineFallback(
                tracks = pending.tracks,
                startTrackId = pending.startId,
                ownerOf = { pending.owners[it.id] },
                initialMatch = match
            )
        }
    }

    /** Reconnects the song's computer, then plays what the user picked. */
    fun onDisconnectReconnect() {
        val prompt = _uiState.value.disconnectPrompt ?: return
        if (prompt.reconnecting) return
        val address = _uiState.value.desktopDiscovery.devices.find { it.id == prompt.serverId }?.baseUrl
            ?: playbackHost.savedDesktopAddress(prompt.serverId)
            ?: playbackHost.desktopLibraries.value.find { it.serverId == prompt.serverId }?.baseUrl
        if (address == null) { banner("找不到这台电脑，请在设置里重新连接"); return }
        _uiState.update { it.copy(disconnectPrompt = prompt.copy(reconnecting = true)) }
        connectDesktop(address, expectedServerId = prompt.serverId, requestApproval = true, label = prompt.hostLabel) { connected ->
            if (_uiState.value.disconnectPrompt?.track?.id != prompt.track.id) return@connectDesktop
            if (!connected) {
                _uiState.update { it.copy(disconnectPrompt = it.disconnectPrompt?.copy(reconnecting = false)) }
                return@connectDesktop
            }
            viewModelScope.launch {
                withTimeoutOrNull(RECONNECT_WAIT_MS) { playbackHost.connectedDesktops.first { prompt.serverId in it } }
                if (_uiState.value.disconnectPrompt?.track?.id != prompt.track.id) return@launch
                val pending = pendingPlay
                onDismissDisconnectPrompt()
                if (pending != null) {
                    if (pending.playNextOnly) {
                        pending.tracks.firstOrNull { it.id == pending.startId }?.let(::onPlayNext)
                    } else {
                        playTracks(pending.tracks, pending.startId) { pending.owners[it.id] }
                    }
                }
            }
        }
    }

    fun onDismissDisconnectPrompt() {
        promptJob?.cancel(); promptJob = null; pendingPlay = null
        _uiState.update { it.copy(disconnectPrompt = null) }
    }

    private fun ncmEnabled() = playbackHost.plugins.state.value.installed.any { it.id == NCM_PLUGIN_ID && it.enabled }

    fun onCreateStreamingPlaylist(name: String, tracks: List<CoreTrackView> = emptyList()) {
        if (name.isBlank()) return
        viewModelScope.launch {
            streamingPresenter.createPlaylist(name).fold({ playlist ->
                if (tracks.isEmpty()) banner("已创建歌单「${playlist.title}」")
                else streamingPresenter.addToPlaylist(playlist, tracks).fold(
                    { banner("已创建歌单「${playlist.title}」并加入歌曲") }, { banner(it.message ?: "加入歌单失败") })
            }, { banner(it.message ?: "创建歌单失败") })
        }
    }

    /** Deletes an own playlist, or stops collecting someone else's. */
    fun onDeleteStreamingPlaylist(playlist: StreamingCollection) {
        viewModelScope.launch {
            streamingPresenter.deletePlaylist(playlist).fold({ banner(if (playlist.owned == true) "已删除歌单" else "已取消收藏") },
                { banner(it.message ?: "操作失败，请重试") })
        }
    }

    fun onAddToStreamingPlaylist(playlist: StreamingCollection, tracks: List<CoreTrackView>) {
        viewModelScope.launch {
            streamingPresenter.addToPlaylist(playlist, tracks).fold({ banner("已加入「${playlist.title}」") },
                { banner(it.message ?: "加入歌单失败") })
        }
    }

    fun onRemoveFromStreamingPlaylist(playlist: StreamingCollection, track: CoreTrackView) {
        viewModelScope.launch {
            streamingPresenter.removeFromPlaylist(playlist, track).fold({ banner("已从歌单移除") },
                { banner(it.message ?: "移除失败，请重试") })
        }
    }

    private fun banner(message: String) = _uiState.update { it.copy(errorBanner = message) }

    internal fun onPlayProviderTracks(tracks: List<CoreTrackView>, selected: CoreTrackView) {
        val playable = tracks.filter { it.unavailableReason == null }
        val index = playable.indexOfFirst { if (selected.queueEntryId != null) it.queueEntryId == selected.queueEntryId else it.id == selected.id }
        if (index < 0) return
        viewModelScope.launch {
            val snapshot = playbackHost.selectPlaybackTarget(phone = true).getOrElse {
                _uiState.update { state -> state.copy(errorBanner = it.message) }; return@launch
            }
            val result = coreClient.executeCommand(CoreTypedCommand.ReplaceQueue(
                revision = snapshot.queue?.revision ?: 0L, tracks = playable, startIndex = index, play = false))
            if (report(result)) report(playbackHost.requestFocusAndPlay(0.0))
        }
    }

    private suspend fun resolveLyricsForTrack(
        track: CoreTrackView,
        mode: CoreOperatingMode,
        ncmEnabled: Boolean
    ) {
        if (mode is CoreOperatingMode.RemoteDesktopCore) {
            runCatching { coreClient.getCurrentLyrics(track.id) }
                .onFailure { if (it is CancellationException) throw it }
            return
        }

        val existing = currentLyricsFor(track.id)
        val providerSource = track.source?.takeIf { parseProviderSource(it) != null }
        val ncmSongId = NcmFallbackUri.directSongId(track.source)
            ?: track.ncmSongId?.takeIf { it.matches(NCM_DIGITS_REGEX) }
        val ncmFallback = NcmFallbackUri.parse(track.source)
        if (existing != null) {
            if (!existing.canBackfillTranslation()) return
            if (providerSource == null && (!ncmEnabled || (ncmSongId == null && ncmFallback == null))) return
        }
        if (providerSource != null) {
            if (!importProviderLyrics(track.id, providerSource) && currentLyricsFor(track.id) == null) {
                fetchBestEffortOnlineLyrics(track)
            }
        } else if (existing != null || track.source?.startsWith("provider://ncm/") == true) {
            if (ncmEnabled) {
                val id = ncmSongId ?: ncmFallback?.let { playbackHost.resolveNcmFallbackMatch(it)?.ncmSongId }
                    ?.takeIf { it.matches(NCM_DIGITS_REGEX) }
                if (id != null && importNcmLyricsById(track.id, id)) return
            }
            if (existing == null) fetchOnlineLyricsSilently(track.id)
        } else {
            loadMissingLyrics(track)
        }
    }

    private fun currentLyricsFor(trackId: String): CoreLyricsView? =
        coreClient.snapshot.value?.currentLyrics?.takeIf { it.trackId == trackId && it.lines.isNotEmpty() }

    private suspend fun importProviderLyrics(trackId: String, source: String): Boolean {
        return try {
            if (!isStillActiveLocalTrack(trackId)) return false
            val lyrics = playbackHost.plugins.providerLyrics(source) ?: return false
            if (!isStillActiveLocalTrack(trackId)) return false
            if (!lyrics.canImportOver(currentLyricsFor(trackId))) return false
            coreClient.importLrcLyrics(trackId, lyrics.original, lyrics.translation).isSuccess
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun loadMissingLyrics(track: CoreTrackView) {
        if (track.id.startsWith(DesktopMediaReference.PREFIX)) {
            val desktopView = try {
                playbackHost.resolveDesktopLyrics(track.id).getOrNull()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            val serialized = desktopView?.let(::serializeLyricsViewToLrc)
            if (serialized != null && isStillActiveLocalTrack(track.id)) {
                val (original, translation) = serialized
                if (coreClient.importLrcLyrics(track.id, original, translation).isSuccess) return
            }
        }
        fetchBestEffortOnlineLyrics(track)
    }

    private fun isStillActiveLocalTrack(trackId: String): Boolean =
        playbackHost.operatingMode.value is CoreOperatingMode.StandaloneLocal &&
            coreClient.snapshot.value?.track?.id == trackId

    private suspend fun importNcmLyricsById(trackId: String, ncmSongId: String): Boolean {
        return try {
            if (!isStillActiveLocalTrack(trackId)) return false
            val result = playbackHost.plugins.call(
                NCM_PLUGIN_ID,
                "getLyrics",
                buildJsonArray { add(buildJsonObject { put("ncmSongId", ncmSongId) }) }
            )
            if (!isStillActiveLocalTrack(trackId)) return false
            val (original, translation) = ncmLyricsForImport(result, currentLyricsFor(trackId)) ?: return false
            coreClient.importLrcLyrics(trackId, original, translation).isSuccess
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun fetchBestEffortOnlineLyrics(track: CoreTrackView) {
        if (!isStillActiveLocalTrack(track.id)) return
        if (ncmEnabled() && track.title.isNotBlank()) {
            val directNcmId = NcmFallbackUri.directSongId(track.source)
                ?: track.ncmSongId?.takeIf { it.matches(NCM_DIGITS_REGEX) }
            if (directNcmId != null && importNcmLyricsById(track.id, directNcmId)) return
            val matchedId = try {
                val matched = playbackHost.resolveNcmFallbackMatch(track)
                matched?.ncmSongId?.takeIf { it.matches(NCM_DIGITS_REGEX) }
                    ?: NcmFallbackUri.directSongId(matched?.source)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            if (!matchedId.isNullOrBlank() && importNcmLyricsById(track.id, matchedId)) return
        }
        fetchOnlineLyricsSilently(track.id)
    }

    private suspend fun fetchOnlineLyricsSilently(trackId: String) {
        if (!isStillActiveLocalTrack(trackId) || currentLyricsFor(trackId) != null) return
        try {
            coreClient.fetchOnlineLyrics(trackId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Silent when no online lyrics exist for this track.
        }
    }

    private fun applyCoreSnapshot(snapshot: CoreSnapshot, queueWindow: CoreQueueWindowView) {
        val source = "${playbackHost.switchableTransport.generation}:${snapshot.epoch}"
        if (source != loadedSource) {
            loadedSource = source
            sourceGeneration++
            playPauseRequest++
            pendingSeek = null
            queueJob?.cancel()
            _uiState.update { it.copy(queueItems = emptyList(), isLoadingQueue = false, queueError = null, requestedPlaying = null) }
        }
        val playback = snapshot.playback
        val isPlaying = playback?.state == "playing"
        val positionSeconds = playback?.position ?: 0.0
        val durationSeconds = playback?.duration?.takeIf { it > 0.0 }
            ?: snapshot.track?.duration
            ?: 0.0
        val playbackRate = playback?.playbackRate ?: 1.0
        val monoNow = nowMonotonicMs()
        val currentTrackId = snapshot.track?.id

        val seekEval = evaluatePendingSeekHold(
            hold = pendingSeek,
            source = source,
            trackId = currentTrackId,
            incomingPositionSeconds = positionSeconds,
            durationSeconds = durationSeconds,
            isPlaying = isPlaying,
            playbackRate = playbackRate,
            monoNowMs = monoNow
        )
        pendingSeek = seekEval.hold

        val diagnostics = diagnosticsFor(snapshot)
        val queueId = snapshot.queue?.id ?: queueWindow.queueId
        val queueRevision = snapshot.queue?.revision ?: queueWindow.revision
        val validWindow = queueWindow.queueId == queueId && queueWindow.revision == queueRevision

        val trackBookmarks = if (currentTrackId != null) {
            snapshot.bookmarks.filter { it.trackId == currentTrackId }.sortedBy { it.positionSec }
        } else {
            emptyList()
        }

        val timeline = "$source:${snapshot.queue?.occurrenceId ?: currentTrackId}"
        bufferingFloor = bufferingProgressFloor(_uiState.value, positionSeconds, playback?.state ?: "stopped",
            bufferingFloor, progressTimeline == timeline, pendingSeek != null)
        progressTimeline = timeline
        val displayedPosition = maxOf(seekEval.displayedPositionSeconds, bufferingFloor ?: 0.0)
        val activeLyricIdx = computeActiveLyricIndex(snapshot.currentLyrics, displayedPosition)

        _uiState.update { current ->
            current.copy(
                epoch = snapshot.epoch,
                sequence = snapshot.sequence,
                queueRevision = queueRevision,
                queueId = queueId,
                isPlaying = isPlaying,
                playbackState = playback?.state ?: "stopped",
                currentTrack = snapshot.track,
                anchorPositionSeconds = seekEval.anchorPositionSeconds,
                anchorMonotonicMs = seekEval.anchorMonotonicMs,
                displayedPositionSeconds = displayedPosition,
                durationSeconds = durationSeconds,
                playbackRate = playbackRate,
                volume = playback?.volume ?: 1.0,
                playMode = PlayMode.fromWireValue(playback?.playMode),
                diagnostics = diagnostics.copy(bluetoothProfile = current.diagnostics.bluetoothProfile),
                queueItems = mergeQueueEntries(
                    if (current.queueId == queueId && current.queueRevision == queueRevision) current.queueItems else emptyList(),
                    if (validWindow) queueWindow.items else emptyList()
                ),
                queueTotal = snapshot.queue?.total ?: if (validWindow) queueWindow.total else 0,
                queueError = if (current.queueRevision != queueRevision) null else current.queueError,
                currentQueueIndex = snapshot.queue?.index ?: playback?.queueIndex ?: 0,
                favoriteTrackIds = snapshot.favoriteTrackIds,
                isCurrentTrackFavorite = if (snapshot.track?.source?.startsWith("provider://ncm/") == true) {
                    val currentNcmId = resolvedNcmSongId(snapshot.track)
                    currentNcmId != null && current.streaming.favoriteTrackId == currentNcmId && current.streaming.favoriteLiked == true
                } else currentTrackId != null && currentTrackId in snapshot.favoriteTrackIds,
                isFavoriteBusy = snapshot.track?.source?.startsWith("provider://ncm/") == true && current.streaming.favoriteBusy,
                currentTrackBookmarks = trackBookmarks,
                eqConfig = snapshot.eqConfig,
                currentLyrics = snapshot.currentLyrics,
                activeLyricIndex = activeLyricIdx,
                errorBanner = snapshot.error ?: current.errorBanner
            )
        }
    }

    private fun computeActiveLyricIndex(lyrics: CoreLyricsView?, positionSec: Double): Int {
        val lines = lyrics?.lines ?: return -1
        if (lines.isEmpty()) return -1
        val posMs = (positionSec * 1000.0).toLong()
        var activeIdx = -1
        for (i in lines.indices) {
            if (lines[i].timeMs <= posMs) {
                activeIdx = i
            } else {
                break
            }
        }
        return activeIdx
    }

    private fun nowMonotonicMs(): Long = runCatching {
        SystemClock.elapsedRealtime()
    }.getOrElse {
        System.nanoTime() / 1_000_000L
    }

    private fun report(result: CoreResult<*>): Boolean {
        if (shouldSurfaceCoreError(result) && result is CoreResult.Failure) {
            _uiState.update { it.copy(errorBanner = result.error.message) }
        }
        return result.isSuccess
    }

    private fun launchForCurrentSource(action: suspend () -> Unit) {
        val origin = playbackHost.switchableTransport.generation
        viewModelScope.launch {
            if (origin == playbackHost.switchableTransport.generation) action()
        }
    }

    private fun reportResult(result: Result<*>) {
        result.onFailure { error -> _uiState.update { it.copy(errorBanner = error.message ?: "操作失败，请重试") } }
    }

    fun onEditPreferences(edit: (com.twilightecho.android.coreclient.UserPreferences) -> com.twilightecho.android.coreclient.UserPreferences) {
        playbackHost.userPreferences.update(edit)
    }

    fun onImportBackground(uri: String) {
        if (_uiState.value.isImportingBackground) return
        _uiState.update { it.copy(isImportingBackground = true) }
        viewModelScope.launch {
            try { playbackHost.userPreferences.importBackground(uri) }
            catch (error: CancellationException) { throw error }
            catch (error: Exception) { _uiState.update { it.copy(errorBanner = "图片导入失败，请换一张图片") } }
            finally { _uiState.update { it.copy(isImportingBackground = false) } }
        }
    }

    override fun onCleared() { playbackHost.desktopDiscovery.stop(); super.onCleared() }

    class Factory(
        private val playbackHost: AndroidPlaybackHost
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return PlayerViewModel(playbackHost = playbackHost) as T
        }
    }
}

internal data class PendingSeekHold(
    val request: Long,
    val source: String,
    val trackId: String?,
    val targetSeconds: Double,
    val anchorMonotonicMs: Long,
    val settled: Boolean = false,
    val settledAtMonotonicMs: Long = 0L
)

internal data class SeekHoldEvaluation(
    val hold: PendingSeekHold?,
    val anchorPositionSeconds: Double,
    val anchorMonotonicMs: Long,
    val displayedPositionSeconds: Double
)

internal fun evaluatePendingSeekHold(
    hold: PendingSeekHold?,
    source: String,
    trackId: String?,
    incomingPositionSeconds: Double,
    durationSeconds: Double,
    isPlaying: Boolean,
    playbackRate: Double,
    monoNowMs: Long
): SeekHoldEvaluation {
    if (hold == null || hold.source != source || hold.trackId != trackId) {
        return SeekHoldEvaluation(
            hold = null,
            anchorPositionSeconds = incomingPositionSeconds,
            anchorMonotonicMs = monoNowMs,
            displayedPositionSeconds = incomingPositionSeconds
        )
    }
    val elapsed = if (isPlaying) {
        ((monoNowMs - hold.anchorMonotonicMs).coerceAtLeast(0L) / 1000.0) * playbackRate
    } else {
        0.0
    }
    val upperBound = if (durationSeconds > 0.0) maxOf(durationSeconds, hold.targetSeconds) else Double.MAX_VALUE
    val expected = (hold.targetSeconds + elapsed).coerceIn(0.0, upperBound)
    val tolerance = if (hold.settled) 1.5 else 0.25
    val caughtUp = kotlin.math.abs(incomingPositionSeconds - expected) <= tolerance
    val settledExpired = hold.settled && (monoNowMs - hold.settledAtMonotonicMs) >= 1500L
    val hardExpired = (monoNowMs - hold.anchorMonotonicMs) >= 5000L
    return if (caughtUp || settledExpired || hardExpired) {
        SeekHoldEvaluation(
            hold = null,
            anchorPositionSeconds = incomingPositionSeconds,
            anchorMonotonicMs = monoNowMs,
            displayedPositionSeconds = incomingPositionSeconds
        )
    } else {
        SeekHoldEvaluation(
            hold = hold,
            anchorPositionSeconds = hold.targetSeconds,
            anchorMonotonicMs = hold.anchorMonotonicMs,
            displayedPositionSeconds = expected
        )
    }
}

internal fun shouldSurfaceCoreError(result: CoreResult<*>): Boolean =
    result is CoreResult.Failure && result.error.code != CoreErrorCode.CANCELLED

internal data class LyricsLookupKey(
    val epoch: String?, val trackId: String?, val source: String?, val mode: CoreOperatingMode,
    val plugins: Map<String, String>, val remoteRevision: Long?, val remoteContentRevision: Long?
)

internal fun lyricsLookupKey(snapshot: CoreSnapshot?, mode: CoreOperatingMode, plugins: Map<String, String>): LyricsLookupKey {
    val remote = snapshot.takeIf { mode is CoreOperatingMode.RemoteDesktopCore }
    return LyricsLookupKey(snapshot?.epoch, snapshot?.track?.id, snapshot?.track?.source, mode,
        plugins, remote?.lyricsRevision, remote?.lyricsContentRevision)
}

private fun CoreLyricsView.canBackfillTranslation(): Boolean =
    source == "imported" && synced && lines.all {
        it.translation.isNullOrBlank() && it.words.isEmpty() && it.romanization.isNullOrBlank()
    }

internal fun ProviderLyrics.canImportOver(existing: CoreLyricsView?): Boolean =
    existing == null || (translation != null && existing.canBackfillTranslation() &&
        serializeLyricsViewToLrc(existing)?.first == original)

internal fun ncmLyricsForImport(result: JsonElement, existing: CoreLyricsView?): Pair<String, String?>? {
    val value = result as? JsonObject ?: return null
    fun lyrics(key: String) = (value[key] as? JsonPrimitive)
        ?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
    val original = lyrics("mobileLrc") ?: return null
    val translation = lyrics("translatedLyrics")
    // Cached provider lyrics and user imports share the same source marker.
    if (!ProviderLyrics(original, translation).canImportOver(existing)) return null
    return original to translation
}

internal fun serializeLyricsViewToLrc(view: CoreLyricsView): Pair<String, String?>? {
    if (view.lines.isEmpty()) return null
    if (!view.synced) {
        val original = view.lines.joinToString("\n") { it.text }.trim()
        if (original.isBlank()) return null
        val translation = if (view.lines.any { !it.translation.isNullOrBlank() }) {
            view.lines.joinToString("\n") { it.translation.orEmpty() }
        } else {
            null
        }
        return original to translation
    }
    var lastMs = -1L
    val origLines = ArrayList<String>(view.lines.size)
    val transLines = ArrayList<String>()
    for (line in view.lines) {
        val rawMs = line.timeMs.coerceAtLeast(0L)
        val safeMs = if (rawMs <= lastMs) lastMs + 1L else rawMs
        lastMs = safeMs
        val tag = formatLrcTimestamp(safeMs)
        val text = line.text.trim().ifEmpty { "…" }
        origLines.add("$tag$text")
        val trans = line.translation?.trim()
        if (!trans.isNullOrEmpty()) {
            transLines.add("$tag$trans")
        }
    }
    val original = origLines.joinToString("\n")
    val translation = transLines.takeIf { it.isNotEmpty() }?.joinToString("\n")
    return original to translation
}

private fun formatLrcTimestamp(ms: Long): String {
    val minutes = ms / 60_000L
    val seconds = (ms / 1_000L) % 60L
    val millis = ms % 1_000L
    return String.format(java.util.Locale.US, "[%02d:%02d.%03d]", minutes, seconds, millis)
}

internal fun resolveInsertAfterOccurrenceId(
    snapshot: CoreSnapshot?,
    queueItems: List<CoreQueueEntryView>
): String? {
    val queue = snapshot?.queue ?: return null
    if (queue.total <= 0) return null
    queue.occurrenceId?.takeIf { it.isNotBlank() }?.let { return it }
    val activeIndex = queue.index.takeIf { it >= 0 }
        ?: snapshot.playback?.queueIndex?.takeIf { it >= 0 }
    if (activeIndex != null) {
        queueItems.firstOrNull { it.index == activeIndex }
            ?.occurrenceId
            ?.takeIf { it.isNotBlank() }
            ?.let { return it }
    }
    return snapshot.track?.queueEntryId?.takeIf { it.isNotBlank() }
}

internal fun describeTrackOrigin(track: CoreTrackView, desktopLabel: String?): String {
    val src = track.source.orEmpty()
    val ncmFallback = src.startsWith("provider://ncm/")
    if (!desktopLabel.isNullOrBlank()) {
        return if (ncmFallback) "电脑曲库 · $desktopLabel（网易云播放）" else "电脑曲库 · $desktopLabel"
    }
    if (track.id.startsWith(DesktopMediaReference.PREFIX) || track.id.startsWith("remote-track:")) {
        return if (ncmFallback) "电脑曲库（网易云播放）" else "电脑曲库"
    }
    if (src.startsWith("provider://ncm/") ||
        (!track.ncmSongId.isNullOrBlank() && !src.startsWith("content://") && !src.startsWith("file://") && !src.startsWith("/"))
    ) {
        return "网易云音乐"
    }
    if (src.startsWith("provider://")) {
        val provider = src.removePrefix("provider://").substringBefore('/').ifBlank { "插件" }
        return "流媒体音源 ($provider)"
    }
    val fromPickedFolder = track.id.startsWith("folder:") || track.id.startsWith("local:saf:") ||
        track.id.startsWith("local:sacd:") || (src.startsWith("content://") && "/tree/" in src)
    SacdTrackSource.decode(src)?.let { selected ->
        return "SACD · ${if (selected.area == "stereo") "立体声" else "多声道"} · 第 ${selected.track} 轨"
    }
    if (track.cueRange != null) {
        return if (fromPickedFolder) "CUE 分轨 · 本机音乐文件夹" else "CUE 分轨 · 本机存储"
    }
    if (fromPickedFolder) return "本机音乐文件夹"
    if (src.startsWith("content://media/") || track.id.startsWith("media:")) return "本机媒体库"
    if (src.startsWith("content://") || src.startsWith("file://") || src.startsWith("/")) return "本机存储"
    return "本机音乐库"
}
