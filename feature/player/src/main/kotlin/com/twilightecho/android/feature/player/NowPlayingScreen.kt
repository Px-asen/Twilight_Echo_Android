package com.twilightecho.android.feature.player

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LifecycleStartEffect
import com.twilightecho.android.ui.components.*
import com.twilightecho.android.ui.theme.Monet
import com.twilightecho.android.ui.theme.TwilightEchoTheme
import androidx.compose.foundation.border
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.Density
import com.twilightecho.android.adapters.AndroidMusicFolderScanner
import com.twilightecho.android.coreclient.AccentSource
import com.twilightecho.android.coreclient.BackgroundStyle
import com.twilightecho.android.ui.theme.LocalContentSurfaceOpacity
import com.twilightecho.android.feature.player.zones.ZonesTabScreen

@Composable
fun NowPlayingScreen(viewModel: PlayerViewModel, modifier: Modifier = Modifier) {
    val modelState by viewModel.uiState.collectAsStateWithLifecycle()
    var sleepTimerOpen by rememberSaveable { mutableStateOf(false) }
    val state = modelState.withSleepTimerSheet(sleepTimerOpen)
    val latestState = rememberUpdatedState(state)
    LifecycleStartEffect(viewModel) {
        viewModel.onPresentationActive(true)
        onStopOrDispose { viewModel.onPresentationActive(false) }
    }
    var pluginsOpen by rememberSaveable { mutableStateOf(false) }
    var pluginsAccountOnly by rememberSaveable { mutableStateOf(false) }
    var lyricsTrackId by rememberSaveable { mutableStateOf<String?>(null) }
    var lyricsSource by rememberSaveable { mutableStateOf("") }
    val importLyrics = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) lyricsTrackId?.let { viewModel.onImportLyricsDocument(it, lyricsSource, uri.toString()) }
    }
    var imageTarget by rememberSaveable { mutableStateOf(ImageCropTarget.PORTRAIT) }
    var cropUri by rememberSaveable { mutableStateOf<String?>(null) }
    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        cropUri = uri?.toString()
        if (uri == null) viewModel.pendingArtworkTicket = null
    }
    // A picked folder is read at once, so its songs and CUE splits appear without another tap.
    val pickMusicFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && viewModel.onAddMusicFolder(uri.toString())) viewModel.onScanDeviceMusic()
    }
    var impulseNodeId by rememberSaveable { mutableStateOf<String?>(null) }
    val importImpulse = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) impulseNodeId?.let { viewModel.onImportImpulseResponse(it, uri.toString()) }
        impulseNodeId = null
    }
    val actions = remember(viewModel) {
        PlayerActions(
            sleepTimerOpen = { sleepTimerOpen = it; viewModel.onSleepTimerOpen(it) }, startSleepCountdown = viewModel::onStartSleepCountdown,
            startSleepAtTime = viewModel::onStartSleepAtTime, cancelSleepTimer = viewModel::onCancelSleepTimer,
            desktopDspLibrary = viewModel.desktopDspLibraryActions, openDesktopDspLibrary = viewModel::onOpenDesktopDspLibrary,
            desktopPlugins = viewModel.desktopPluginsActions, openDesktopPlugins = viewModel::onOpenDesktopPlugins,
            offlineDownloadsOpen = viewModel::onOfflineDownloadsOpen, downloadTrack = viewModel::onDownloadTrack,
            playCached = viewModel::onPlayCached, removeCached = viewModel::onRemoveCached,
            offlineDownloadAction = viewModel::onOfflineDownloadAction, mobileNetworkPreferences = viewModel::onMobileNetworkPreferences,
            desktopExternalUrl = viewModel::onDesktopExternalUrl, connectExternalDesktop = viewModel::onConnectExternalDesktop,
            desktopQueue = viewModel.desktopQueueActions, desktopLibraryQueue = viewModel.desktopLibraryQueueActions,
            openDesktopQueue = viewModel::onOpenDesktopQueue, playSourceTo = viewModel::onPlaySourceTo,
            desktopWorkspace = viewModel.desktopWorkspaceActions, openDesktopWorkspace = viewModel::onOpenDesktopWorkspace,
            entityEditor = viewModel.entityEditorActions.copy(pickArtwork = {
                viewModel.pendingArtworkTicket = it
                imageTarget = ImageCropTarget.ARTWORK
                pickImage.launch(arrayOf("image/*"))
            }),
            editPreferences = viewModel::onEditPreferences,
            pickBackground = {
                imageTarget = if (it) ImageCropTarget.LANDSCAPE else ImageCropTarget.PORTRAIT
                pickImage.launch(arrayOf("image/*"))
            },
            shareBackground = viewModel::onShareBackground,
            playbackTarget = viewModel::onSelectPlaybackTarget,
            desktopAudioOpen = viewModel::onDesktopAudioOpen,
            desktopOutput = viewModel::onDesktopOutput,
            desktopDsp = viewModel::onDesktopDsp,
            desktopScene = viewModel::onDesktopScene,
            desktopZone = viewModel::onDesktopZone,
            desktopZoneTransport = viewModel::onDesktopZoneTransport,
            desktopZoneValue = viewModel::onDesktopZoneValue,
            desktopHandoff = viewModel::onDesktopHandoff,
            desktopCreateGroup = viewModel::onDesktopCreateGroup,
            desktopRemoveGroup = viewModel::onDesktopRemoveGroup,
            desktopGroupAutoMix = viewModel::onDesktopGroupAutoMix,
            desktopZonesActive = viewModel::onDesktopZonesActive,
            desktopZoneTransportFor = viewModel::onDesktopZoneTransportFor,
            startDiscovery = viewModel::onStartDesktopDiscovery, stopDiscovery = viewModel::onStopDesktopDiscovery,
            refreshDiscovery = viewModel::onRefreshDesktopDiscovery, selectDesktop = viewModel::onSelectDesktop,
            forgetDesktop = viewModel::onForgetDesktop,
            cancelConnection = viewModel::onCancelDesktopConnection,
            selectTab = viewModel::onSelectMainTab, selectLibraryTab = viewModel::onSelectLibraryTab,
            setPlayerOpen = viewModel::onSetImmersivePlayerOpen,
            setLyricsMode = { viewModel.onToggleLyricsMode(it) },
            setQueueOpen = { viewModel.onToggleQueueDrawer(it) }, loadMoreQueue = viewModel::onLoadMoreQueue,
            scan = viewModel::onScanDeviceMusic,
            addMusicFolder = { pickMusicFolder.launch(AndroidMusicFolderScanner.pickerStart()) },
            removeMusicFolder = viewModel::onRemoveMusicFolder,
            refreshLibrary = viewModel::onRefreshLibrary, query = viewModel::onSearchQueryChanged,
            retrySearch = viewModel::onRetrySearch, selectFilter = viewModel::onSelectSearchFilter,
            searchSource = viewModel::onSelectSearchSource, searchCategory = viewModel::onSelectNcmSearchCategory,
            librarySearchCategory = viewModel::onSelectLibrarySearchCategory,
            searchProvider = viewModel::onSelectSearchProvider, providerSearchCategory = viewModel::onSelectProviderSearchCategory,
            providerSearchPage = viewModel::onProviderSearchPage,
            searchPage = viewModel::onNcmSearchPage, submitSearch = viewModel::onSubmitSearch,
            playTracks = viewModel::onPlayTracks, togglePlayback = viewModel::onTogglePlayPause,
            previous = viewModel::onPreviousTrack, next = viewModel::onNextTrack,
            cyclePlayMode = viewModel::onCyclePlayMode, seek = viewModel::onSeekTo,
            toggleFavorite = viewModel::onToggleFavoriteCurrentTrack,
            selectQueueEntry = { viewModel.onSelectQueueItem(it.index, it.occurrenceId); viewModel.onToggleQueueDrawer(false) },
            addBookmark = { viewModel.onAddBookmarkAtCurrentPosition() }, removeBookmark = viewModel::onRemoveBookmark,
            playlistName = viewModel::onNewPlaylistNameDraftChanged,
            createPlaylist = { viewModel.onCreatePlaylist(seedWithCurrentTrack = false) },
            addToPlaylist = viewModel::onAddCurrentTrackToPlaylist, deletePlaylist = viewModel::onDeletePlaylist,
            playNext = viewModel::onPlayNext,
            addTrackToLocalPlaylist = viewModel::onAddTrackToLocalPlaylist,
            createLocalPlaylistWithTracks = viewModel::onCreateLocalPlaylistWithTracks,
            removeTrackFromLocalPlaylist = viewModel::onRemoveTrackFromLocalPlaylist,
            deleteLocalTrack = viewModel::onDeleteLocalTrack,
            resetLocalMusicLibrary = viewModel::onResetLocalMusicLibrary,
            restoreExcludedLocalTracks = viewModel::onRestoreExcludedLocalTracks,
            inspectTrack = viewModel::onInspectTrack,
            dismissTrackInspection = viewModel::onDismissTrackInspection,
            removeQueueEntry = viewModel::onRemoveQueueEntry,
            toggleEq = { viewModel.onToggleEqEnabled() }, preset = viewModel::onSelectEqPreset,
            band = viewModel::onSetEqBandGain, preamp = viewModel::onSetEqPreamp,
            toggleBitPerfect = viewModel::onToggleBitPerfect, toggleGapless = viewModel::onToggleGapless,
            autoMixMode = viewModel::onSetAutoMixMode,
            selectOutputDevice = viewModel::onSelectOutputDevice,
            usbHardwareVolume = UsbHardwareVolumeActions(viewModel::readUsbHardwareVolume,
                viewModel::setUsbHardwareVolume, viewModel::setUsbHardwareMute),
            editDsp = viewModel::onEditDspConfig, editAudio = viewModel::onEditAudio, monitorAudio = viewModel::onMonitorAudio,
            commitAudioEdit = viewModel::onCommitAudioEdit,
            importImpulse = { impulseNodeId = it; importImpulse.launch(arrayOf("audio/wav", "audio/x-wav", "audio/wave",
                "audio/flac", "audio/x-flac", "audio/aiff", "audio/x-aiff", "application/octet-stream")) },
            saveDspScene = viewModel::onSaveDspScene, applyDspScene = viewModel::onApplyDspScene,
            reapplyOutputPreset = viewModel::onReapplyOutputPreset,
            deleteDspScene = viewModel::onDeleteDspScene,
            remoteHost = viewModel::onRemoteHostInputChanged, remotePin = viewModel::onRemotePinInputChanged,
            connectRemote = viewModel::onConnectDesktopCore, useLocal = viewModel::onSwitchToStandaloneLocalCore,
            dismissError = viewModel::onDismissError,
            selectLibraryDevice = viewModel::onSelectLibraryDevice,
            disconnectStreaming = viewModel::onDisconnectPlayStreaming,
            disconnectReconnect = viewModel::onDisconnectReconnect,
            dismissDisconnect = viewModel::onDismissDisconnectPrompt,
            catalogPage = viewModel::onCatalogPage, openEntity = viewModel::onOpenEntity,
            closeEntity = viewModel::onCloseEntity, sourcePage = viewModel::onSourcePage,
            artistAlbums = viewModel::onArtistAlbums, retryArtistAlbums = viewModel::onRetryArtistAlbums,
            loadLibraryArtist = viewModel::onLoadLibraryArtist,
            requestLibraryArtist = viewModel::onRequestLibraryArtist,
            playSource = viewModel::onPlaySource, requestArtwork = viewModel::onRequestArtwork,
            lookupArtwork = viewModel::cachedDesktopArtwork
        )
    }
    val streaming = viewModel.streamingPresenter
    val providerHome = viewModel.providerHomePresenter
    val openPluginModal: (String, Boolean) -> Unit = remember(viewModel) { { pluginId, accountOnly ->
        val plugin = viewModel.pluginPresenter.repository.state.value.entries.find { it.id == pluginId }
        val ready = plugin?.installedVersion != null && plugin.enabled
        pluginsAccountOnly = accountOnly && ready
        if (ready) viewModel.pluginPresenter.open(plugin!!) else viewModel.pluginPresenter.close()
        pluginsOpen = true
    } }
    val openStreamingAccount: () -> Unit = remember(openPluginModal) { { openPluginModal(NCM_PLUGIN_ID, true) } }
    val streamingActions = remember(viewModel, openStreamingAccount) { StreamingActions(account = openStreamingAccount, library = {
        streaming.libraryRoot()
        viewModel.onSelectLibraryTab(LibrarySectionTab.STREAMING)
        viewModel.onSelectMainTab(MainDestinationTab.LIBRARY)
    }, refresh = streaming::refresh, recommendation = { kind ->
        if (latestState.value.streaming.access == StreamingAccess.READY) streaming.openRecommendation(kind) else openStreamingAccount()
    }, group = streaming::openGroup, collection = {
        if (latestState.value.streaming.access == StreamingAccess.READY) streaming.openCollection(it) else openStreamingAccount()
    }, back = streaming::closeDetail,
        retry = streaming::retryDetail, page = streaming::page, artistTab = streaming::artistTab, root = streaming::libraryRoot,
        playlistQuery = streaming::playlistQuery, playlistSort = viewModel::onStreamingPlaylistSort, retryArtist = streaming::retryArtist,
        play = { tracks, track ->
            if (latestState.value.streaming.access == StreamingAccess.READY) viewModel.onPlayProviderTracks(tracks, track) else openStreamingAccount()
        }, createPlaylist = viewModel::onCreateStreamingPlaylist, deletePlaylist = viewModel::onDeleteStreamingPlaylist,
        addToPlaylist = viewModel::onAddToStreamingPlaylist, removeFromPlaylist = viewModel::onRemoveFromStreamingPlaylist,
        togglePlaylistPin = viewModel::onToggleStreamingPlaylistPin) }
    val providerHomeActions = remember(viewModel, openPluginModal) {
        ProviderHomeActions(
            account = { openPluginModal(latestState.value.activeHomePluginId, true) },
            openProviderPage = { openPluginModal(latestState.value.activeHomePluginId, false) },
            refresh = { providerHome.refreshActive(force = true) },
            openSection = providerHome::openSection,
            openCollection = providerHome::openCollection,
            openLiked = providerHome::openLiked,
            openAllPlaylists = providerHome::openAllPlaylists,
            play = viewModel::onPlayProviderTracks,
            back = providerHome::closeDetail,
            retryDetail = providerHome::retryDetail,
            page = providerHome::page,
            playlistQuery = providerHome::playlistQuery,
            playlistSort = viewModel::onProviderHomePlaylistSort,
            root = providerHome::root,
            togglePlaylistPin = viewModel::onToggleProviderHomePlaylistPin
        )
    }
    val providerSearchActions = remember(viewModel, openPluginModal) {
        val search = viewModel.providerSearchPresenter
        StreamingActions(account = { latestState.value.providerSearch.provider?.pluginId?.let { openPluginModal(it, true) } },
            collection = search::openCollection, back = search::back, retry = search::retryDetail,
            artistTab = search::artistTab, play = viewModel::onPlayProviderTracks)
    }
    val appActions = remember(actions, streamingActions, providerHomeActions, providerSearchActions, viewModel) {
        actions.copy(
            streaming = streamingActions,
            providerHome = providerHomeActions,
            providerSearchActions = providerSearchActions,
            selectHomeProvider = viewModel::onSelectHomeProvider,
            toggleFavorite = {
                val current = latestState.value
                if (current.currentTrack?.source?.startsWith("provider://ncm/") == true && current.streaming.access != StreamingAccess.READY)
                    openStreamingAccount() else viewModel.onToggleFavoriteCurrentTrack()
            },
            openPlugins = {
                pluginsAccountOnly = false; viewModel.pluginPresenter.close(); pluginsOpen = true
            },
            importLyrics = {
                lyricsTrackId = latestState.value.currentTrack?.id
                lyricsSource = viewModel.currentLyricsSourceKey()
                importLyrics.launch(arrayOf("text/*", "application/octet-stream", "application/x-lrc"))
            }
        )
    }
    val pluginsVisibility = remember { MutableTransitionState(false) }
    pluginsVisibility.targetState = pluginsOpen
    val motionEnabled = rememberMotionEnabled()
    cropUri?.let { uri ->
        val ticket = viewModel.pendingArtworkTicket
        fun closeCrop() {
            cropUri = null
            viewModel.pendingArtworkTicket = null
        }
        if (imageTarget == ImageCropTarget.ARTWORK && (ticket == null || ticket != state.desktopEntityEditor.ticket)) {
            LaunchedEffect(uri) { closeCrop() }
        } else ImageCropDialog(uri, imageTarget, ::closeCrop) { crop ->
            if (imageTarget == ImageCropTarget.ARTWORK) viewModel.onImportDesktopArtwork(checkNotNull(ticket), uri, crop)
            else viewModel.onImportBackground(uri, imageTarget == ImageCropTarget.LANDSCAPE, crop)
            closeCrop()
        }
    }
    Box(modifier) {
        PlayerAppContent(
            state = state,
            actions = appActions,
            modifier = Modifier
                .drawWithContent { if (!pluginsVisibility.currentState || !pluginsVisibility.targetState) drawContent() }
                .then(if (pluginsOpen) Modifier.clearAndSetSemantics { } else Modifier)
        )
        AnimatedVisibility(
            visibleState = pluginsVisibility,
            enter = if (!motionEnabled) EnterTransition.None
            else slideInHorizontally(tween(TwilightMotion.PagePushMs, easing = TwilightMotion.EmphasizedDecelerate)) { (it * 0.28f).toInt() } +
                fadeIn(tween(210)),
            exit = if (!motionEnabled) ExitTransition.None
            else slideOutHorizontally(tween(TwilightMotion.PagePopMs, easing = TwilightMotion.EmphasizedDecelerate)) { (it * 0.28f).toInt() } +
                fadeOut(tween(170))
        ) {
            val appearanceState = state.withoutProgressTicks().let { projection -> remember(projection) { projection } }
            PlayerAppearance(appearanceState, actions.requestArtwork, actions.lookupArtwork) {
                PluginsScreen(
                    viewModel.pluginPresenter,
                    onBack = { pluginsOpen = false; viewModel.onPluginsClosed() },
                    onPlay = { tracks, selected ->
                        viewModel.onPlayProviderTracks(tracks, selected); pluginsOpen = false
                    },
                    modifier = Modifier.fillMaxSize(),
                    accountOnly = pluginsAccountOnly,
                    backEnabled = pluginsOpen,
                    immersiveMode = state.preferences.appearance.immersiveMode
                )
            }
        }
    }
}


/** The actual application UI: no host, native engine, or service required by its callers. */
private fun PlayerUiState.withSleepTimerSheet(open: Boolean): PlayerUiState =
    if (sleepTimerOpen == open) this else copy(sleepTimerOpen = open)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerAppContent(state: PlayerUiState, actions: PlayerActions, modifier: Modifier = Modifier) {
    val position = rememberUpdatedState(state.interpolatedPositionSec)
    val lyricIndex = rememberUpdatedState(state.activeLyricIndex)
    val progress = remember { PlayerProgress(position, lyricIndex) }
    // Retain the same object across clock-only snapshots so strong skipping also skips unstable list inputs.
    val contentState = state.withoutProgressTicks().let { projection -> remember(projection) { projection } }
    CompositionLocalProvider(LocalPlayerProgress provides progress) {
        PlayerAppearance(contentState, actions.requestArtwork, actions.lookupArtwork) { PlayerAppSurface(contentState, actions, modifier) }
    }
}

@Composable
private fun PlayerAppearance(
    state: PlayerUiState,
    requestArtwork: (String) -> Unit,
    lookupArtwork: (String) -> String? = { null },
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalRemoteArtwork provides RemoteArtworkEnvironment(
        remote = state.isDesktopLibrary,
        previews = state.desktopLibrary.artwork, revision = state.desktopLibrary.artworkRevision,
        lookup = lookupArtwork,
        request = requestArtwork)) {
        // Monet: the whole app takes its palette from the cover of what is playing.
        val artwork = rememberPlayerArtwork(state.currentTrack)
        // The cover's print: three OkLab hues for the page palette; its strongest one seeds the accent.
        val print = rememberEchoPrint(artwork.takeIf { state.currentTrack != null })
        val printHues = print?.hues?.takeIf { it.isNotEmpty() }
        val target = if (state.currentTrack == null) Monet.FallbackSeed
            else printHues?.first()?.let { com.twilightecho.android.ui.theme.Echo.lab(it[0], it[1], it[2]) }
                ?: artwork.seedColor ?: Monet.FallbackSeed
        var seed by remember { mutableStateOf(if (artwork.isRealEmbeddedArt) target else Monet.FallbackSeed) }
        LaunchedEffect(target, artwork.isRealEmbeddedArt) {
            // A generated placeholder shows while the real cover decodes or downloads; hold the current palette
            // briefly so the app does not flash the placeholder's hue first.
            if (!artwork.isRealEmbeddedArt && state.currentTrack != null) kotlinx.coroutines.delay(800)
            seed = target
        }
        val appearance = state.preferences.appearance
        val transparency = remember(appearance.backgroundTransparencyPercent) { mutableIntStateOf(appearance.backgroundTransparencyPercent) }
        val brightnessPreview = remember { mutableStateOf<Int?>(null) }
        val density = LocalDensity.current
        CompositionLocalProvider(
            LocalDensity provides Density(density.density * appearance.densityScale, density.fontScale),
            LocalAmbientArtwork provides artwork.takeIf { state.currentTrack != null },
            LocalPlayerBrightnessPreview provides brightnessPreview,
            LocalBackgroundVisuals provides BackgroundVisuals(useCover = appearance.backgroundStyle == BackgroundStyle.COVER,
                transparency = transparency,
                imagePath = appearance.imageFor(LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE)
                    .takeIf { appearance.backgroundStyle == BackgroundStyle.IMAGE })) {
            TwilightEchoTheme(seed = seed, hues = printHues.takeIf { seed == target },
                themeMode = appearance.themeMode, useSystemDynamicColor = appearance.useSystemDynamicColor,
                customAccent = appearance.accentArgb.takeIf { appearance.accentSource == AccentSource.CUSTOM }?.let(::Color),
                backgroundColor = appearance.backgroundArgb.takeIf { appearance.backgroundStyle == BackgroundStyle.SOLID }?.let(::Color),
                imageBackground = appearance.backgroundStyle == BackgroundStyle.IMAGE,
                contentOpacity = appearance.contentOpacity) {
                SystemBarAppearance()
                content()
            }
        }
    }
}

/** Height reserved at the bottom of scrolling pages so content can pass under the floating dock. */
internal val LocalDockInset = compositionLocalOf { 0.dp }

/** Library tabs that list a connected computer's own albums and artists while the library shows only that computer. */
internal val DesktopCatalogTabs = setOf(LibrarySectionTab.ALBUMS, LibrarySectionTab.ARTISTS)

/** Immutable routing key for workspace transitions; data updates within the same page do not re-trigger transitions. */
private data class WorkspaceRoute(
    val activeTab: MainDestinationTab,
    val libraryTab: LibrarySectionTab,
    val collectionKind: String?,
    val collectionId: String?,
    val settingsDestination: SettingsDestination,
    val streamingDetailKey: String?,
    val streamingDepth: Int,
    val desktopEntityKind: String?,
    val desktopEntityId: String?,
    /** `zone:<id>` or `group:<id>` while a 声区 detail is open. */
    val zoneDetail: String? = null
) {
    val pageKey: String
        get() = when {
            streamingDetailKey != null -> "streaming:$streamingDetailKey"
            desktopEntityKind != null && desktopEntityId != null -> "desktop:$desktopEntityKind:$desktopEntityId"
            activeTab == MainDestinationTab.LIBRARY ->
                if (collectionId != null) "collection:$collectionKind:$collectionId" else "library:$libraryTab"
            activeTab == MainDestinationTab.SETTINGS -> "settings:$settingsDestination"
            activeTab == MainDestinationTab.ZONES && zoneDetail != null -> "zones:$zoneDetail"
            else -> activeTab.name
        }

    val depth: Int
        get() = when {
            streamingDetailKey != null -> streamingDepth
            desktopEntityKind != null && desktopEntityId != null -> if (desktopEntityKind == "artist") 1 else 2
            activeTab == MainDestinationTab.LIBRARY && collectionId != null -> if (collectionKind == "artist") 1 else 2
            activeTab == MainDestinationTab.SETTINGS && settingsDestination != SettingsDestination.OVERVIEW -> 1
            activeTab == MainDestinationTab.ZONES && zoneDetail != null -> 1
            else -> 0
        }
}

private fun streamingDetailDepth(detail: StreamingDetail): Int = when {
    detail.group != null || detail.recommendation != null -> 1
    detail.collection?.kind == "artist" -> 2
    detail.collection != null -> 3
    else -> 1
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PlayerAppSurface(state: PlayerUiState, actions: PlayerActions, modifier: Modifier = Modifier) {
    var collectionKind by rememberSaveable { mutableStateOf<String?>(null) }
    var collectionId by rememberSaveable { mutableStateOf<String?>(null) }
    var settingsDestination by rememberSaveable { mutableStateOf(SettingsDestination.OVERVIEW) }
    var zoneDetail by rememberSaveable { mutableStateOf<String?>(null) }
    // A streaming page shows in the tab it was opened from, and nowhere else.
    var streamingOrigin by rememberSaveable { mutableStateOf<MainDestinationTab?>(null) }
    val savedPages = rememberSaveableStateHolder()
    val imeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val playerOpen = state.isImmersivePlayerOpen && state.currentTrack != null
    PlayerBrightnessEffect(playerOpen, state.preferences.appearance)
    val playerVisibility = remember { MutableTransitionState(false) }
    playerVisibility.targetState = playerOpen
    // Home is the streaming page: without a streaming provider the app starts in, and returns to, the library.
    val homeTab = if (state.homeAvailable == true) MainDestinationTab.HOME else MainDestinationTab.LIBRARY
    val activeTab = when {
        state.activeMainTab == MainDestinationTab.HOME -> homeTab
        state.activeMainTab == MainDestinationTab.ZONES && !zonesTabAvailable(state.operatingMode) -> homeTab
        else -> state.activeMainTab
    }
    val zoneDetailOpen = activeTab == MainDestinationTab.ZONES && zoneDetail != null
    val desktopDetailOpen = state.desktopCatalogMode && activeTab == MainDestinationTab.LIBRARY &&
        state.activeLibraryTab in DesktopCatalogTabs && state.desktopLibrary.selected != null
    val streamingTab = streamingOrigin
        ?: if (state.streaming.detail?.recommendation != null) MainDestinationTab.HOME else MainDestinationTab.LIBRARY
    val ncmDetailOpen = state.streaming.detail != null && state.streaming.access == StreamingAccess.READY &&
        streamingTab == activeTab && (activeTab == MainDestinationTab.HOME && state.isNcmHomeActive ||
            activeTab == MainDestinationTab.SEARCH ||
            activeTab == MainDestinationTab.LIBRARY && state.activeLibraryTab == LibrarySectionTab.STREAMING)
    val providerHomeDetailOpen = activeTab == MainDestinationTab.HOME && !state.isNcmHomeActive && state.providerHome.detail != null
    val streamingDetailOpen = ncmDetailOpen || providerHomeDetailOpen
    val activeStreamingDetail = when {
        providerHomeDetailOpen -> state.providerHome.detail
        ncmDetailOpen -> state.streaming.detail
        else -> null
    }
    val lyricsIdentity = lyricsSceneIdentity(state)
    val lyricsViewport = rememberLyricsViewportState(lyricsIdentity)
    val snackbar = remember { SnackbarHostState() }
    if (state.homeAvailable == null) {
        // Which tabs exist is known once the installed plugins are read, a moment after launch.
        AmbientBackground(modifier.fillMaxSize()) { }
        return
    }

    LaunchedEffect(state.errorBanner) {
        state.errorBanner?.let {
            snackbar.showSnackbar(playbackErrorMessage(it), actionLabel = "知道了", duration = SnackbarDuration.Long)
            actions.dismissError()
        }
    }
    LaunchedEffect(state.libraryDevice) {
        collectionId = null
    }
    BackHandler(enabled = !imeVisible && (playerOpen || desktopDetailOpen || streamingDetailOpen ||
        (activeTab == MainDestinationTab.LIBRARY && collectionId != null) ||
        (activeTab == MainDestinationTab.SETTINGS && settingsDestination != SettingsDestination.OVERVIEW) ||
        zoneDetailOpen || activeTab != homeTab)) {
        when {
            playerOpen -> actions.setPlayerOpen(false)
            providerHomeDetailOpen -> actions.providerHome.back()
            ncmDetailOpen -> actions.streaming.back()
            desktopDetailOpen -> actions.closeEntity()
            activeTab == MainDestinationTab.LIBRARY && collectionId != null -> collectionId = null
            activeTab == MainDestinationTab.SETTINGS && settingsDestination != SettingsDestination.OVERVIEW ->
                settingsDestination = SettingsDestination.OVERVIEW
            zoneDetailOpen -> zoneDetail = null
            else -> actions.selectTab(homeTab)
        }
    }
    val openCollection: (String, String) -> Unit = { kind, id ->
        collectionKind = kind; collectionId = id; actions.selectTab(MainDestinationTab.LIBRARY)
    }
    val openSettings: (SettingsDestination) -> Unit = {
        settingsDestination = it; actions.setPlayerOpen(false); actions.selectTab(MainDestinationTab.SETTINGS)
    }
    // Opening a streaming page from a tab's own page starts a new trail that belongs to that tab.
    @Composable
    fun pageActions(tab: MainDestinationTab): PlayerActions = remember(actions, tab) {
        actions.copy(streaming = actions.streaming.copy(
            recommendation = { streamingOrigin = tab; actions.streaming.recommendation(it) },
            group = { streamingOrigin = tab; actions.streaming.group(it) },
            collection = { streamingOrigin = tab; actions.streaming.root(); actions.streaming.collection(it) },
            library = { collectionId = null; actions.streaming.library() }))
    }
    val providerDetailActions = remember(actions.providerHome) {
        StreamingActions(
            account = actions.providerHome.account,
            refresh = actions.providerHome.refresh,
            collection = actions.providerHome.openCollection,
            back = actions.providerHome.back,
            retry = actions.providerHome.retryDetail,
            page = actions.providerHome.page,
            root = actions.providerHome.root,
            playlistQuery = actions.providerHome.playlistQuery,
            playlistSort = actions.providerHome.playlistSort,
            play = actions.providerHome.play
        )
    }
    // The floating dock: the mini player card (66 + 8) over the tab pill (64), with their margins.
    val dockInset = if (imeVisible) 0.dp else if (state.currentTrack != null) 138.dp else 70.dp
    val ambientArtwork = state.currentTrack?.let { rememberPlayerArtwork(it) }
    val motionEnabled = rememberMotionEnabled()
    var activeSongMenu by remember { mutableStateOf<SongMenuRequest?>(null) }
    val openSongMenu = remember { { request: SongMenuRequest -> activeSongMenu = request } }
    // Retain snapshots of active detail models so outgoing detail pages stay intact throughout their pop animation.
    val streamingCache = remember { mutableMapOf<String, StreamingDetail>() }
    state.streaming.detail?.let { detail ->
        streamingCache[detail.key] = detail
        if (streamingCache.size > 6) streamingCache.keys.firstOrNull { it != detail.key }?.let(streamingCache::remove)
    }
    state.providerHome.detail?.let { detail ->
        streamingCache[detail.key] = detail
        if (streamingCache.size > 6) streamingCache.keys.firstOrNull { it != detail.key }?.let(streamingCache::remove)
    }
    val desktopCache = remember { mutableMapOf<String, DesktopBrowseState>() }
    state.desktopLibrary.selected?.let { selected ->
        val key = "${selected.kind}:${selected.id}"
        desktopCache[key] = state.desktopLibrary
        if (desktopCache.size > 6) desktopCache.keys.firstOrNull { it != key }?.let(desktopCache::remove)
    }
    val collectionCache = remember { mutableMapOf<String, UiCollection>() }
    if (collectionId != null) {
        findCollection(state, collectionKind, collectionId)?.let { found ->
            val key = "$collectionKind:$collectionId"
            collectionCache[key] = found
            if (collectionCache.size > 6) collectionCache.keys.firstOrNull { it != key }?.let(collectionCache::remove)
        }
    }
    val currentRoute = WorkspaceRoute(
        activeTab = activeTab,
        libraryTab = if (activeTab == MainDestinationTab.LIBRARY) state.activeLibraryTab else LibrarySectionTab.SONGS,
        collectionKind = collectionKind.takeIf { activeTab == MainDestinationTab.LIBRARY && collectionId != null },
        collectionId = collectionId.takeIf { activeTab == MainDestinationTab.LIBRARY },
        settingsDestination = if (activeTab == MainDestinationTab.SETTINGS) settingsDestination else SettingsDestination.OVERVIEW,
        streamingDetailKey = activeStreamingDetail?.key,
        streamingDepth = activeStreamingDetail?.let(::streamingDetailDepth) ?: 0,
        desktopEntityKind = state.desktopLibrary.selected?.kind?.takeIf { desktopDetailOpen },
        desktopEntityId = state.desktopLibrary.selected?.id?.takeIf { desktopDetailOpen },
        zoneDetail = zoneDetail.takeIf { zoneDetailOpen }
    )
    CompositionLocalProvider(LocalSongMenuOpener provides openSongMenu, LocalPlayingState provides state.isPlaying) {
        AmbientBackground(modifier.fillMaxSize(), ambientArtwork,
            showBackdrop = !playerVisibility.currentState || !playerVisibility.targetState) {
            Column(Modifier.fillMaxSize().appStatusBarPadding(state.preferences.appearance.immersiveMode).imePadding()
                // Keep the page's saved scroll/composition, but do not paint it under the opaque player.
                // Enter/exit transitions still draw the page until the player fully covers it.
                .drawWithContent { if (!playerVisibility.currentState || !playerVisibility.targetState) drawContent() }
                .then(if (playerOpen) Modifier.clearAndSetSemantics { } else Modifier)) {
                Box(Modifier.weight(1f).fillMaxWidth().fadeBottomEdge(18.dp, enabled = !imeVisible)) {
                    // The tab bar sits below the pages in the layout, so pages only keep a small breathing space.
                    CompositionLocalProvider(LocalDockInset provides 0.dp) {
                        AnimatedContent(
                            targetState = currentRoute,
                            modifier = Modifier.fillMaxSize(),
                            contentKey = { it.pageKey },
                            transitionSpec = {
                                when {
                                    initialState.activeTab != targetState.activeTab -> {
                                        val dir = targetState.activeTab.ordinal.compareTo(initialState.activeTab.ordinal)
                                        TwilightMotion.directionalTabTransition(dir, motionEnabled, driftFraction = 0.05f)
                                    }
                                    initialState.depth != targetState.depth -> {
                                        TwilightMotion.hierarchicalTransition(
                                            forward = targetState.depth > initialState.depth,
                                            motionEnabled = motionEnabled,
                                            targetZIndex = targetState.depth.toFloat()
                                        )
                                    }
                                    targetState.activeTab == MainDestinationTab.LIBRARY && targetState.depth == 0 -> {
                                        val dir = targetState.libraryTab.ordinal.compareTo(initialState.libraryTab.ordinal)
                                        TwilightMotion.directionalTabTransition(dir, motionEnabled, driftFraction = 0.055f)
                                    }
                                    else -> {
                                        TwilightMotion.hierarchicalTransition(
                                            forward = true,
                                            motionEnabled = motionEnabled,
                                            targetZIndex = targetState.depth.toFloat()
                                        )
                                    }
                                }
                            },
                            label = "workspacePage"
                        ) { route ->
                            val routeStreamingDetail = route.streamingDetailKey?.let { key ->
                                state.providerHome.detail?.takeIf { it.key == key }
                                    ?: state.streaming.detail?.takeIf { it.key == key }
                                    ?: streamingCache[key]
                            }
                            val routeDesktopLibrary = if (route.desktopEntityKind != null && route.desktopEntityId != null) {
                                val key = "${route.desktopEntityKind}:${route.desktopEntityId}"
                                state.desktopLibrary.takeIf {
                                    it.selected?.kind == route.desktopEntityKind && it.selected.id == route.desktopEntityId
                                } ?: desktopCache[key] ?: state.desktopLibrary
                            } else if (state.desktopLibrary.selected != null) {
                                state.desktopLibrary.copy(selected = null)
                            } else {
                                state.desktopLibrary
                            }
                            val routeState = state.copy(
                                activeMainTab = route.activeTab,
                                activeLibraryTab = if (route.activeTab == MainDestinationTab.LIBRARY) route.libraryTab else state.activeLibraryTab,
                                desktopLibrary = routeDesktopLibrary
                            )
                            val headerResetKey = when {
                                routeStreamingDetail != null -> "${routeStreamingDetail.offset}"
                                route.desktopEntityId != null -> "${routeDesktopLibrary.sources?.offset ?: 0}"
                                route.activeTab == MainDestinationTab.LIBRARY && route.collectionId == null ->
                                    libraryHeaderResetKey(routeState)
                                route.activeTab == MainDestinationTab.SEARCH -> "${routeState.searchSource}:${routeState.searchQuery}"
                                else -> ""
                            }
                            savedPages.SaveableStateProvider(route.pageKey) {
                                // Detail pages opened from Home are still details, not the Home root.
                                val showHomePlaybackHeader = route.activeTab == MainDestinationTab.HOME && route.depth == 0
                                val pageContent: @Composable () -> Unit = {
                                    if (routeStreamingDetail != null) {
                                        val detailActions = if (routeStreamingDetail.key.startsWith("v2-")) providerDetailActions else actions.streaming
                                        StreamingDetailScreen(routeStreamingDetail, routeState, detailActions)
                                    } else when (route.activeTab) {
                                        MainDestinationTab.HOME ->
                                            HomeTabScreen(routeState, pageActions(MainDestinationTab.HOME))
                                        MainDestinationTab.LIBRARY -> if (route.collectionId != null) {
                                            val collection = findCollection(routeState, route.collectionKind, route.collectionId)
                                                ?: collectionCache["${route.collectionKind}:${route.collectionId}"]
                                            CollectionDetailScreen(collection, routeState, actions, { collectionId = null })
                                        } else {
                                            LibraryTabScreen(routeState, pageActions(MainDestinationTab.LIBRARY),
                                                openCollection) { openSettings(SettingsDestination.REMOTE) }
                                        }
                                        MainDestinationTab.SEARCH ->
                                            SearchTabScreen(routeState, pageActions(MainDestinationTab.SEARCH))
                                        MainDestinationTab.SETTINGS ->
                                            SettingsTabScreen(routeState, actions, route.settingsDestination, { settingsDestination = it })
                                        MainDestinationTab.ZONES ->
                                            ZonesTabScreen(routeState, actions, route.zoneDetail, { zoneDetail = it })
                                    }
                                }
                                if (showHomePlaybackHeader) PlaybackHeaderPage(routeState, actions, headerResetKey, pageContent)
                                else pageContent()
                            }
                        }
                    }
                }
                AnimatedVisibility(
                    visible = !imeVisible,
                    enter = if (!motionEnabled) EnterTransition.None
                    else expandVertically(tween(220, easing = TwilightMotion.EmphasizedDecelerate), expandFrom = Alignment.Top) +
                        fadeIn(tween(180)),
                    exit = if (!motionEnabled) ExitTransition.None
                    else shrinkVertically(tween(170, easing = TwilightMotion.EmphasizedAccelerate), shrinkTowards = Alignment.Top) +
                        fadeOut(tween(120))
                ) {
                    FloatingDock(state, activeTab, actions, Modifier) { tab ->
                        if (tab == activeTab) when (tab) {
                            // Tapping the current tab again returns to its first page.
                            MainDestinationTab.HOME -> {
                                if (providerHomeDetailOpen) actions.providerHome.root()
                                else if (ncmDetailOpen) actions.streaming.root()
                            }
                            MainDestinationTab.LIBRARY -> {
                                collectionId = null
                                if (ncmDetailOpen) actions.streaming.root()
                                if (desktopDetailOpen) actions.closeEntity()
                            }
                            MainDestinationTab.SETTINGS -> settingsDestination = SettingsDestination.OVERVIEW
                            MainDestinationTab.SEARCH -> if (ncmDetailOpen) actions.streaming.root()
                            MainDestinationTab.ZONES -> zoneDetail = null
                        }
                        actions.selectTab(tab)
                    }
                }
            }
            AnimatedVisibility(
                visibleState = playerVisibility,
                enter = TwilightMotion.playerSheetEnter(motionEnabled),
                exit = TwilightMotion.playerSheetExit(motionEnabled)
            ) {
                ImmersiveNowPlayingScreen(state, actions, lyricsViewport, { openSettings(SettingsDestination.AUDIO) })
            }
            SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).navigationBarsPadding()
                .padding(bottom = if (playerOpen || imeVisible) 12.dp else dockInset))
        }
        SongActionOverlays(
            activeRequest = activeSongMenu,
            onDismissRequest = { activeSongMenu = null },
            state = state,
            actions = actions
        )
        state.disconnectPrompt?.let { DisconnectDialog(it, actions) }
        if (state.desktopEntityEditor.entity != null) DesktopEntityEditorSheet(state.desktopEntityEditor, actions.entityEditor)
        DesktopQueueSheet(state.desktopQueue, actions.desktopQueue)
        DesktopDspLibrarySheet(state.desktopDspLibrary, actions.desktopDspLibrary)
        DesktopPluginsSheet(state.desktopPlugins, actions.desktopPlugins)
        if (state.sleepTimerOpen) SleepTimerSheet(state, actions)
        if (state.offlineDownloadsOpen) OfflineDownloadsSheet(state, actions)
        DesktopQueueSheet(state.desktopLibraryQueue, actions.desktopLibraryQueue)
        if (!state.desktopLibraryQueue.open && !state.desktopPlugins.open)
            DesktopLibraryWorkspaceSheet(state.desktopWorkspace, actions.desktopWorkspace, actions.openDesktopPlugins)
    }
}

/** A song whose computer cannot be reached: hear it from NetEase Cloud Music, reconnect, or leave it. */
@Composable
private fun DisconnectDialog(prompt: DisconnectPrompt, actions: PlayerActions) {
    val streamingReady = prompt.match != null && !prompt.searching
    EchoDialog(onDismissRequest = actions.dismissDisconnect,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(28.dp),
        modifier = Modifier.testTag("disconnectPrompt"),
        title = { Text("电脑未连接") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("「${prompt.track.title}」在 ${prompt.hostLabel} 上，电脑现在连不上。",
                    style = MaterialTheme.typography.bodyLarge)
                if (prompt.streamingFallback && !prompt.searching && prompt.match == null)
                    SupportingText("网易云上没有找到这首歌")
                else if (prompt.listCount > 1 && prompt.streamingFallback && (prompt.searching || streamingReady))
                    SupportingText("确认后当前列表中的其他离线歌曲也会自动在网易云查找播放")
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (prompt.streamingFallback && (prompt.searching || streamingReady))
                    PillButton(if (prompt.searching) "正在网易云查找…" else "用网易云播放", actions.disconnectStreaming,
                        Modifier.fillMaxWidth().testTag("disconnectStreaming"), enabled = streamingReady)
                PillButton(if (prompt.reconnecting) "正在连接…" else "重新连接", actions.disconnectReconnect,
                    Modifier.fillMaxWidth().testTag("disconnectReconnect"), enabled = !prompt.reconnecting,
                    tonal = prompt.streamingFallback)
                EchoTextButton(onClick = actions.dismissDisconnect, modifier = Modifier.fillMaxWidth()) { Text("取消") }
            }
        })
}

/** A light solid canvas also uses dark system icons. Image backgrounds carry their own dark scrim. */
@Composable
private fun SystemBarAppearance() {
    val view = LocalView.current
    val context = LocalContext.current
    val light = MaterialTheme.colorScheme.background.luminance() > 0.18f
    DisposableEffect(view, light) {
        val window = context.activity()?.window
        if (window != null) {
            if (android.os.Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = light
                isAppearanceLightNavigationBars = light
            }
        }
        onDispose { }
    }
}

internal fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}
