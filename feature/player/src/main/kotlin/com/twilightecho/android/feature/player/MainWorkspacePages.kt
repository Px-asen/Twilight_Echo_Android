@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.twilightecho.android.feature.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.twilightecho.android.coreclient.*
import com.twilightecho.android.ui.components.*
import com.twilightecho.android.ui.theme.LocalEchoTone
import com.twilightecho.android.ui.theme.LocalTwilightAccents
import com.twilightecho.android.ui.theme.TwilightEchoTheme
import com.twilightecho.android.ui.theme.TwilightTokens
import java.time.LocalDate
import java.time.LocalTime

@Composable
internal fun TrackArt(track: CoreTrackView?, modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit) {
    val art = rememberPlayerArtwork(track, size = 256, extractColors = false)
    // Without a cover, a flat composition in the page colours stands in, as on the desktop.
    if (!art.isRealEmbeddedArt && track != null) ArtworkComposition(track.title, modifier)
    else ArtworkImage(art, modifier.background(MaterialTheme.colorScheme.surfaceContainerHigh)
        .then(if (art.isRealEmbeddedArt) Modifier.testTag("loadedTrackArtwork") else Modifier), contentScale)
}

private fun greeting(): String = when (LocalTime.now().hour) {
    in 5..10 -> "早上好"
    in 11..13 -> "中午好"
    in 14..17 -> "下午好"
    in 18..22 -> "晚上好"
    else -> "夜深了"
}

private val Weekdays = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

@Composable
private fun HomeGreeting(state: PlayerUiState, actions: PlayerActions) {
    val today = remember { LocalDate.now() }
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 22.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(greeting(), Modifier.echoRise(0, 14.dp), style = EchoType.PageTitle)
            Text("${today.monthValue}月${today.dayOfMonth}日 ${Weekdays[today.dayOfWeek.value - 1]}",
                Modifier.padding(top = 2.dp).echoRise(1, 14.dp),
                style = EchoType.Support.copy(fontWeight = FontWeight.Medium), color = LocalEchoTone.current.mute)
        }
        if (state.homeProviders.size > 1) {
            HomeSourcePicker(state.homeProviders, state.activeHomePluginId, actions.selectHomeProvider)
        }
    }
}

/**
 * Home is the streaming page: today's picks, liked and recent songs, then the account's own,
 * collected and recommended playlists. Songs on the phone and computers live in the library.
 */
@Composable
internal fun HomeTabScreen(state: PlayerUiState, actions: PlayerActions) {
    val streaming = state.streaming
    val open = actions.streaming
    val pinnedIds = state.preferences.homePlaylistPinsFor(NCM_PLUGIN_ID, streaming.accountId)
    val (own, collected) = remember(streaming.playlists) { streaming.playlists.partition { it.owned == true } }
    var creating by rememberSaveable { mutableStateOf(false) }
    LazyColumn(contentPadding = PaddingValues(bottom = LocalDockInset.current + 24.dp),
        modifier = Modifier.fillMaxSize().testTag("home")) {
        item(key = "greeting", contentType = "heading") {
            HomeGreeting(state, actions)
        }
        if (!state.isNcmHomeActive) {
            providerHomeItems(
                state = state.providerHome,
                currentTrackId = state.currentTrack?.id,
                isPlaying = state.playbackButtonPlaying,
                actions = actions.providerHome,
                pinnedIds = state.preferences.homePlaylistPinsFor(state.providerHome.pluginId, state.providerHome.profile?.userId)
            )
            return@LazyColumn
        }
        item(key = "recommendations", contentType = "recommendations") { StreamingHome(streaming, open) }
        if (streaming.access != StreamingAccess.READY) {
            item(key = "access", contentType = "status") { HomeAccessPrompt(streaming, open) }
            return@LazyColumn
        }
        item(key = "shortcuts", contentType = "shortcuts") { HomeShortcuts(streaming, open) }
        val libraryError = streaming.libraryError
        when {
            streaming.playlists.isEmpty() && streaming.libraryLoading -> item(key = "library-loading", contentType = "status") { LoadingContent("正在载入歌单") }
            streaming.playlists.isEmpty() && libraryError != null -> item(key = "library-error", contentType = "status") {
                EmptyState("歌单未载入", libraryError, actionLabel = "重试", onAction = open.refresh)
            }
            else -> {
                item(key = "own-playlists", contentType = "shelf") { HomePlaylistShelf("我的歌单", own, pinnedIds,
                    open.collection, open.togglePlaylistPin, "home-own",
                    more = { open.group(StreamingLibraryGroup.CREATED) }, create = { creating = true }) }
                if (collected.isNotEmpty()) item(key = "collected-playlists", contentType = "shelf") {
                    HomePlaylistShelf("收藏的歌单", collected, pinnedIds, open.collection, open.togglePlaylistPin, "home-collected",
                        more = { open.group(StreamingLibraryGroup.PLAYLISTS) })
                }
            }
        }
        if (streaming.recommendedPlaylists.isNotEmpty()) item(key = "recommended-playlists", contentType = "shelf") {
            HomePlaylistShelf("推荐歌单", streaming.recommendedPlaylists, pinnedIds, open.collection, open.togglePlaylistPin, "home-recommended")
        }
    }
    if (creating) StreamingPlaylistNameDialog({ creating = false }) { name ->
        creating = false
        open.createPlaylist(name, emptyList())
    }
}

/** Until the account is ready, Home says what is happening and offers the one step that helps. */
@Composable
private fun HomeAccessPrompt(state: StreamingUiState, actions: StreamingActions) = when (state.access) {
    StreamingAccess.LOADING -> LoadingContent("正在连接网易云音乐")
    StreamingAccess.ERROR -> EmptyState("网易云暂时无法连接", state.accountError ?: "请检查网络后重试。",
        TwilightIcons.SignalWave, actionLabel = "重新连接", onAction = actions.refresh)
    else -> EmptyState("登录后查看你的歌单", "我喜欢的音乐、创建和收藏的歌单、最近播放，都会出现在这里。",
        TwilightIcons.SignalWave, actionLabel = "登录网易云音乐", onAction = actions.account)
}

/** Liked and recently played songs, the two lists opened most, side by side under today's picks. */
@Composable
private fun HomeShortcuts(state: StreamingUiState, actions: StreamingActions) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        EchoFieldTile("我喜欢的音乐", state.likedPlaylist?.count?.takeIf { it > 0 }?.let { "$it 首" }, TwilightIcons.HeartFilled, 0,
            { actions.group(StreamingLibraryGroup.LIKED) }, Modifier.weight(1f).testTag("home-liked"), riseIndex = 2)
        EchoFieldTile("最近播放", null, TwilightIcons.RepeatSequence, 1,
            { actions.group(StreamingLibraryGroup.RECENT) }, Modifier.weight(1f).testTag("home-recent"), riseIndex = 3)
    }
}
/** A row of playlist covers. The title opens the whole list when there is one; [create] ends the row with a new playlist. */
@Composable
internal fun HomePlaylistShelf(title: String, playlists: List<StreamingCollection>, pinnedIds: List<String>,
    onOpen: (StreamingCollection) -> Unit, onTogglePin: (StreamingCollection) -> Unit, tag: String,
    more: (() -> Unit)? = null, create: (() -> Unit)? = null,
    itemTagPrefix: String = "home-playlist",
    subtitle: (StreamingCollection) -> String? = { it.count.takeIf { count -> count > 0 }?.let { count -> "$count 首" } }) {
    val uniquePlaylists = remember(playlists, pinnedIds) { orderHomePlaylists(playlists, pinnedIds) }
    val listState = rememberLazyListState()
    var revealPin by remember { mutableStateOf(false) }
    val motionEnabled = rememberMotionEnabled()
    LaunchedEffect(pinnedIds) {
        if (revealPin) {
            if (motionEnabled) listState.animateScrollToItem(0) else listState.scrollToItem(0)
            revealPin = false
        }
    }
    val heading = Modifier.padding(horizontal = 20.dp).padding(top = 24.dp)
    if (more != null) SectionLink(title, more, heading)
    else SectionHeading(title, modifier = heading.padding(vertical = 6.dp))
    LazyRow(Modifier.padding(top = 8.dp).testTag(tag), contentPadding = PaddingValues(horizontal = 20.dp),
        state = listState, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        items(uniquePlaylists, key = { it.id }, contentType = { "playlist" }) { item ->
            val pinned = item.id in pinnedIds
            ArtworkTile(rememberStreamingArtwork(item, size = 512, extractColors = false), item.title, subtitle(item),
                { onOpen(item) }, Modifier.width(148.dp).testTag("$itemTagPrefix-${item.id}")
                    .semantics { stateDescription = if (pinned) "已置顶" else "未置顶" },
                onLongClick = {
                    revealPin = !pinned
                    onTogglePin(item)
                },
                onLongClickLabel = if (pinned) "取消置顶" else "置顶歌单",
                badge = if (pinned) "置顶" else null)
        }
        if (create != null) item(key = "create", contentType = "create") {
            val createInteraction = remember { MutableInteractionSource() }
            Column(Modifier.width(148.dp).tactilePress(createInteraction, pressedScale = 0.96f)
                .clip(EchoShapes.Cover)
                .clickable(interactionSource = createInteraction, indication = null, role = Role.Button, onClick = create)
                .padding(bottom = 6.dp).testTag("home-create-playlist")) {
                // An empty sleeve waiting for a cover: rings round the accent's plus.
                val tone = com.twilightecho.android.ui.theme.LocalEchoTone.current
                Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(EchoShapes.Cover).background(tone.ink.copy(alpha = if (tone.dark) 0.06f else 0.045f)),
                    contentAlignment = Alignment.Center) {
                    EchoRings(tone.accent.copy(alpha = 0.4f), Modifier.fillMaxSize(), count = 3, running = false, innerFraction = 0.42f)
                    Box(Modifier.size(46.dp).clip(CircleShape).background(tone.accent), contentAlignment = Alignment.Center) {
                        Icon(TwilightIcons.Plus, null, Modifier.size(24.dp), tint = tone.onAccent)
                    }
                }
                Text("新建歌单", style = MaterialTheme.typography.titleSmall.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold),
                    modifier = Modifier.padding(top = 10.dp))
            }
        }
    }
}

/** Keep the provider's order for all unpinned playlists, including after a pin is removed. */
internal fun orderHomePlaylists(playlists: List<StreamingCollection>, pinnedIds: List<String>): List<StreamingCollection> {
    val ranks = pinnedIds.withIndex().associate { it.value to it.index }
    return playlists.distinctBy { it.id }.sortedBy { ranks[it.id] ?: Int.MAX_VALUE }
}

/** Three bars that bounce while playing and rest flat when paused. */
@Composable
internal fun PlayingBars(playing: Boolean, color: Color, modifier: Modifier = Modifier) {
    val phases = if (playing) {
        val transition = rememberInfiniteTransition(label = "bars")
        listOf(0, 180, 360).map { delay ->
            transition.animateFloat(0.3f, 1f, infiniteRepeatable(tween(520, delay, FastOutSlowInEasing), RepeatMode.Reverse),
                label = "bar$delay")
        }
    } else emptyList()
    Canvas(modifier.size(14.dp)) {
        val gap = 2.dp.toPx()
        val width = (size.width - gap * 2) / 3
        repeat(3) { index ->
            val height = size.height * (phases.getOrNull(index)?.value ?: 0.3f)
            drawRoundRect(color, Offset(index * (width + gap), size.height - height), Size(width, height), CornerRadius(1.dp.toPx()))
        }
    }
}

/** Scrolls a list back to the top when [key] changes, but keeps its place when the page is only shown again. */
@Composable
internal fun ScrollToTopOn(key: String, listState: LazyListState) {
    var shown by rememberSaveable { mutableStateOf(key) }
    LaunchedEffect(key) { if (shown != key) { shown = key; listState.scrollToItem(0) } }
}

@Composable
private fun ScrollToTopOn(key: String, gridState: LazyGridState) {
    var shown by rememberSaveable { mutableStateOf(key) }
    LaunchedEffect(key) { if (shown != key) { shown = key; gridState.scrollToItem(0) } }
}

@Composable
internal fun LibraryTabScreen(state: PlayerUiState, actions: PlayerActions,
    onOpenCollection: (String, String) -> Unit, onConnectComputer: () -> Unit) {
    var createDialog by rememberSaveable { mutableStateOf(false) }
    var streamingCreate by rememberSaveable { mutableStateOf(false) }
    val dock = LocalDockInset.current
    val tab = state.activeLibraryTab
    val streamingTab = tab == LibrarySectionTab.STREAMING
    // Catalog artist rows are per-source identities, not a deduplicated list of people.
    // All device filters use the same credited-member grid; explicit source detail stays accessible.
    val catalog = state.desktopCatalogMode && tab in DesktopCatalogTabs &&
        (tab != LibrarySectionTab.ARTISTS || state.desktopLibrary.selected != null)
    val computer = state.libraryDevices.find { it.id == state.libraryDevice && it.id != LIBRARY_ALL && it.id != LIBRARY_PHONE }
    val navigation = TopAppBarDefaults.enterAlwaysScrollBehavior(rememberScrollHeaderState(libraryHeaderResetKey(state)))
    val detailOpen = catalog && state.desktopLibrary.selected != null
    Column(Modifier.fillMaxSize().testTag("library")
        .then(if (!detailOpen) Modifier.nestedScroll(navigation.nestedScrollConnection) else Modifier)) {
        if (catalog && state.desktopLibrary.selected != null) {
            RemoteCatalogScreen(state, actions, Modifier.fillMaxSize())
            return@Column
        }
        ScrollAwayHeader(navigation.state, Modifier.testTag("libraryNavigation")) {
            Column {
                PageHeading("音乐库", when {
                    streamingTab -> "网易云音乐"
                    state.libraryError != null && state.libraryTracks.isEmpty() -> null
                    else -> "${state.libraryTrackCount} 首歌曲 · ${state.albums.size} 张专辑"
                }, Modifier.padding(start = 20.dp, end = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                        GlassIconButton(TwilightIcons.Download, "离线音乐", { actions.offlineDownloadsOpen(true) },
                            Modifier.testTag("offlineDownloadsOpen"))
                        if (!streamingTab && state.libraryDevices.isNotEmpty())
                            LibraryDeviceMenu(state, actions.selectLibraryDevice, onConnectComputer)
                        when {
                            !streamingTab && computer != null -> EchoTextButton(actions.openDesktopWorkspace,
                                enabled = (state.librarySource as? LibrarySource.Desktop)?.connected == true,
                                modifier = Modifier.testTag("desktopLibraryManage")) { Text("管理") }
                            streamingTab && state.streaming.access == StreamingAccess.READY ->
                                GlassIconButton(TwilightIcons.Plus, "新建歌单", { streamingCreate = true })
                            streamingTab -> GlassIconButton(TwilightIcons.Settings, "管理音源", actions.openPlugins)
                            tab == LibrarySectionTab.PLAYLISTS -> GlassIconButton(TwilightIcons.Plus, "新建歌单", { createDialog = true })
                            // Local music comes exclusively from folders the user chooses.
                            computer == null && !state.isScanningLocalMusic -> {
                                if (state.musicFolders.isNotEmpty()) {
                                    GlassIconButton(TwilightIcons.Reset, "刷新音乐文件夹", actions.scan)
                                }
                                GlassIconButton(TwilightIcons.Plus, "选择音乐文件夹", actions.addMusicFolder)
                            }
                        }
                    }
                }
                if (!streamingTab) {
                    val headerMotion = rememberMotionEnabled()
                    AnimatedVisibility(
                        visible = state.isScanningLocalMusic,
                        enter = TwilightMotion.sectionExpand(headerMotion),
                        exit = TwilightMotion.sectionCollapse(headerMotion)
                    ) {
                        EchoProgressLine(Modifier.fillMaxWidth().padding(horizontal = 20.dp),
                            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
                    }
                    state.scanStatusMessage?.let { SupportingText(it, Modifier.padding(horizontal = 20.dp, vertical = 8.dp)) }
                }
                PillTabs(LibrarySectionTab.entries, tab, { it.label }, actions.selectLibraryTab,
                    Modifier.testTag("libraryTabs"), tag = { "libraryTab-${it.name}" })
                // Songs start with the two ways to hear all of them; they scroll away with the heading.
                val motion = rememberMotionEnabled()
                val tracks = state.libraryTracks
                AnimatedVisibility(
                    visible = tab == LibrarySectionTab.SONGS && tracks.isNotEmpty() && !catalog,
                    enter = TwilightMotion.sectionExpand(motion),
                    exit = TwilightMotion.sectionCollapse(motion)
                ) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        StageAction("播放", TwilightIcons.Play, solid = true, enabled = true,
                            onClick = { tracks.firstOrNull()?.let { actions.playTracks(tracks, it.id) } },
                            modifier = Modifier.weight(1f).testTag("libraryPlayAll"), minHeight = 46.dp)
                        StageAction("随机播放", TwilightIcons.Shuffle, solid = false, enabled = tracks.size > 1,
                            onClick = { tracks.shuffled().let { actions.playTracks(it, it.first().id) } },
                            modifier = Modifier.weight(1f).testTag("libraryShuffle"), minHeight = 46.dp)
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
        if (streamingTab) {
            StreamingLibraryScreen(state.streaming, actions.streaming, Modifier.weight(1f))
            return@Column
        }
        if (catalog) {
            RemoteCatalogScreen(state, actions, Modifier.weight(1f))
            return@Column
        }
        if (state.isLoadingLibrary && state.libraryTracks.isEmpty()) {
            LoadingContent("正在载入音乐库"); return@Column
        }
        state.libraryError?.takeIf { state.libraryTracks.isEmpty() }?.let { error ->
            Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("音乐库未载入", style = MaterialTheme.typography.titleLarge)
                SupportingText(error)
                PillButton("重试", actions.refreshLibrary, Modifier.padding(top = 6.dp))
            }
            return@Column
        }
        if (state.libraryError != null) {
            EchoTextButton(onClick = actions.refreshLibrary, modifier = Modifier.padding(horizontal = 20.dp)) {
                Text("加载失败，点击重试", color = MaterialTheme.colorScheme.error)
            }
        }
        if (state.libraryTracks.isEmpty() && tab != LibrarySectionTab.PLAYLISTS) {
            if (computer != null) EmptyState("${computer.label} 还没有歌曲",
                if (computer.connected) "电脑整理好曲库后，歌曲会出现在这里。" else "这台电脑现在没有连接。",
                TwilightIcons.Computer, actionLabel = if (computer.connected) "刷新" else "连接电脑",
                onAction = if (computer.connected) actions.refreshLibrary else onConnectComputer)
            else if (state.musicFolders.isEmpty()) EmptyState("还没有添加音乐文件夹",
                "选择音乐文件夹，导入歌曲、CUE 分轨和 SACD 音轨。",
                TwilightIcons.Library,
                actionLabel = if (state.isScanningLocalMusic) null else "选择音乐文件夹",
                onAction = actions.addMusicFolder)
            else EmptyState("所选文件夹中还没有音乐",
                "你可以选择其他存放音乐的文件夹，或刷新已添加的文件夹。",
                TwilightIcons.Library,
                actionLabel = if (state.isScanningLocalMusic) null else "选择音乐文件夹",
                onAction = actions.addMusicFolder)
            return@Column
        }
        // Songs and artist portraits need no full-library lookup when the page opens or scrolls.
        val byId = if (tab == LibrarySectionTab.ALBUMS || tab == LibrarySectionTab.PLAYLISTS) {
            remember(state.libraryTracks, state.allTracks) {
                state.allTracks.associateByTo(HashMap()) { it.id }.apply { state.libraryTracks.forEach { put(it.id, it) } }
            }
        } else emptyMap()
        fun cover(ids: List<String>) = ids.firstNotNullOfOrNull { byId[it] }
        when (tab) {
            LibrarySectionTab.STREAMING -> Unit // Rendered above, independently of the songs on devices.
            LibrarySectionTab.SONGS -> {
                val tracks = state.libraryTracks
                val playTracks = actions.playTracks
                val favorites = remember(state.favoriteTrackIds) { state.favoriteTrackIds.toHashSet() }
                val listState = rememberLazyListState()
                ScrollToTopOn(state.libraryDevice, listState)
                LazyColumn(Modifier.weight(1f).testTag("librarySongs"), state = listState,
                    contentPadding = PaddingValues(bottom = dock + 8.dp)) {
                    items(tracks, key = { it.id }, contentType = { "track" }) { track ->
                        TrackRow(track, state.currentTrack?.id == track.id, state.isPlaying, track.id in favorites,
                            { playTracks(tracks, track.id) })
                    }
                }
            }
            LibrarySectionTab.ALBUMS -> {
                val gridState = rememberLazyGridState()
                ScrollToTopOn(state.libraryDevice, gridState)
                LazyVerticalGrid(GridCells.Adaptive(150.dp), Modifier.weight(1f).testTag("albumGrid"), state = gridState,
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = dock + 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                    items(state.albums, key = { it.id }, contentType = { "album" }) { album ->
                        ArtworkTile(rememberPlayerArtwork(cover(album.trackIds), size = 512, extractColors = false), album.title,
                            album.artist.ifBlank { "未知艺术家" }, { onOpenCollection("album", album.id) })
                    }
                }
            }
            LibrarySectionTab.ARTISTS -> {
                val gridState = rememberLazyGridState()
                ScrollToTopOn(state.libraryDevice, gridState)
                LazyVerticalGrid(GridCells.Adaptive(104.dp), Modifier.weight(1f).testTag("artistGrid"), state = gridState,
                    contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = dock + 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp), verticalArrangement = Arrangement.spacedBy(22.dp)) {
                    items(state.artists, key = { it.id }, contentType = { "artist" }) { artist ->
                        val profile = state.libraryArtistProfiles[artist.id]
                        LaunchedEffect(artist, profile) { actions.requestLibraryArtist(artist.id) }
                        val portrait = rememberArtistPortrait(artist.id, artist.name, profile?.metadata, size = 512, extractColors = false)
                        ArtworkTile(portrait, artist.name, "${artist.trackCount} 首",
                            { onOpenCollection("artist", artist.id) },
                            Modifier.testTag(if (portrait.isRealEmbeddedArt) "libraryArtistPortrait-${artist.id}" else "libraryArtistPlaceholder-${artist.id}"),
                            round = true, centered = true)
                    }
                }
            }
            LibrarySectionTab.PLAYLISTS -> {
                if (state.playlists.isEmpty()) EmptyState("留住喜欢的旋律", "为自己的音乐创建一张歌单。",
                    TwilightIcons.Library, actionLabel = "新建歌单", onAction = { createDialog = true })
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = dock + 8.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    itemsIndexed(state.playlists, key = { _, it -> it.id }, contentType = { _, _ -> "playlist" }) { index, playlist ->
                        CollectionRow(playlist.name, "${playlist.trackCount} 首歌曲", cover(playlist.trackIds),
                            Modifier.echoRise(index.coerceAtMost(8), 16.dp)) {
                            onOpenCollection("playlist", playlist.id)
                        }
                    }
                }
            }
        }
    }
    if (createDialog) EchoDialog(onDismissRequest = { createDialog = false },
        title = { Text("新建歌单") },
        text = { EchoTextField(state.newPlaylistNameDraft, actions.playlistName,
            label = { Text("歌单名称") }, singleLine = true, shape = EchoShapes.Field,
            modifier = Modifier.testTag("playlistName")) },
        confirmButton = { EchoTextButton(onClick = { actions.createPlaylist(); createDialog = false }) { Text("创建") } },
        dismissButton = { EchoTextButton(onClick = { createDialog = false }) { Text("取消") } })
    if (streamingCreate) StreamingPlaylistNameDialog({ streamingCreate = false }) { name ->
        streamingCreate = false
        actions.streaming.createPlaylist(name, emptyList())
    }
}

/** Whose songs the library lists: every device, this phone, or one computer, whether or not it is reachable. */
@Composable
private fun LibraryDeviceMenu(state: PlayerUiState, select: (String) -> Unit, onConnectComputer: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val tone = LocalEchoTone.current
    val interaction = remember { MutableInteractionSource() }
    val current = state.libraryDevices.find { it.id == state.libraryDevice } ?: state.libraryDevices.first()
    // The chevron turns over while the menu is open.
    val turn by animateFloatAsState(if (open) 180f else 0f, spring(dampingRatio = 0.7f, stiffness = 500f), label = "deviceChevron")
    Box {
        Row(Modifier.tactilePress(interaction, pressedScale = 0.94f)
            .heightIn(min = 40.dp).clip(EchoShapes.Pill).background(tone.ink.copy(alpha = if (tone.dark) 0.09f else 0.06f))
            .clickable(interactionSource = interaction, indication = null, onClickLabel = "选择显示哪台设备的音乐", role = Role.DropdownList) { open = true }
            .padding(start = 14.dp, end = 10.dp).testTag("libraryDevice"), verticalAlignment = Alignment.CenterVertically) {
            Text(current.label, Modifier.widthIn(max = 112.dp), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Icon(TwilightIcons.ChevronDown, null, Modifier.padding(start = 4.dp).size(16.dp).graphicsLayer { rotationZ = turn },
                tint = tone.mute)
        }
        EchoMenu(open, { open = false }) {
            state.libraryDevices.forEach { option ->
                val selected = option.id == current.id
                DropdownMenuItem(text = {
                    Column {
                        Text(option.label, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            color = if (selected) colors.primary else colors.onSurface)
                        if (!option.connected) Text("未连接", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                    }
                }, onClick = { open = false; select(option.id) }, modifier = Modifier.testTag("libraryDevice-${option.id}"),
                    leadingIcon = { Icon(when (option.id) {
                        LIBRARY_ALL -> TwilightIcons.Library
                        LIBRARY_PHONE -> TwilightIcons.Phone
                        else -> TwilightIcons.Computer
                    }, null, Modifier.size(20.dp), tint = if (selected) colors.primary else colors.onSurfaceVariant) })
            }
            EchoDivider(Modifier.padding(vertical = 4.dp))
            DropdownMenuItem(text = { Text("连接电脑…", style = MaterialTheme.typography.bodyLarge) },
                onClick = { open = false; onConnectComputer() },
                leadingIcon = { Icon(TwilightIcons.Plus, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant) })
        }
    }
}

internal data class UiCollection(val kind: String, val id: String, val title: String,
    val subtitle: String, val ids: List<String>)

internal val LocalCollectionBackLabel = staticCompositionLocalOf { "返回音乐库" }

internal fun findCollection(state: PlayerUiState, kind: String?, id: String?): UiCollection? = when (kind) {
    "album" -> state.albums.find { it.id == id }?.let { UiCollection(kind, it.id, it.title, it.artist, it.trackIds) }
    "artist" -> state.artists.find { it.id == id }?.let { UiCollection(kind, it.id, it.name, "艺术家", it.trackIds) }
    "playlist" -> state.playlists.find { it.id == id }?.let { UiCollection(kind, it.id, it.name, "你的歌单", it.trackIds) }
    else -> null
}

@Composable
internal fun CollectionDetailScreen(collection: UiCollection?, state: PlayerUiState,
    actions: PlayerActions, onBack: () -> Unit) {
    var openAlbum by rememberSaveable(collection?.id) { mutableStateOf<String?>(null) }
    val subPages = rememberSaveableStateHolder()
    val motionEnabled = rememberMotionEnabled()
    androidx.activity.compose.BackHandler(enabled = openAlbum != null) { openAlbum = null }
    AnimatedContent(
        targetState = openAlbum,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            TwilightMotion.hierarchicalTransition(
                forward = targetState != null,
                motionEnabled = motionEnabled,
                targetZIndex = if (targetState != null) 1f else 0f
            )
        },
        label = "collectionAlbumDrill"
    ) { targetAlbumId ->
        subPages.SaveableStateProvider(targetAlbumId ?: "__root__") {
            if (targetAlbumId != null) {
                CollectionDetailBody(
                    collection = findCollection(state, "album", targetAlbumId),
                    state = state,
                    actions = actions,
                    onBack = { openAlbum = null },
                    onOpenSubAlbum = {}
                )
            } else {
                CollectionDetailBody(
                    collection = collection,
                    state = state,
                    actions = actions,
                    onBack = onBack,
                    onOpenSubAlbum = { openAlbum = it }
                )
            }
        }
    }
}

@Composable
private fun CollectionDetailBody(
    collection: UiCollection?,
    state: PlayerUiState,
    actions: PlayerActions,
    onBack: () -> Unit,
    onOpenSubAlbum: (String) -> Unit
) {
    var confirmDelete by rememberSaveable(collection?.id) { mutableStateOf(false) }
    var query by rememberSaveable(collection?.id) { mutableStateOf("") }
    var artistAlbums by rememberSaveable(collection?.id) { mutableStateOf(false) }
    // A playlist can hold songs from any device, whichever one the library is showing.
    val tracks = remember(collection, state.libraryTracks, state.allTracks) {
        collectionTracks(collection?.ids.orEmpty(), state.allTracks + state.libraryTracks)
    }
    val artwork = rememberPlayerArtwork(tracks.firstOrNull())
    val sort = collection?.let { state.preferences.collectionSorts[localSortKey(it)] } ?: CollectionSort()
    val visible = remember(tracks, query, sort, collection?.kind) {
        if (collection?.kind == "playlist") browseCollection(tracks, query, sort) else tracks
    }
    val favorites = remember(state.favoriteTrackIds) { state.favoriteTrackIds.toHashSet() }
    val playTracks = actions.playTracks
    val albums = remember(collection, state.albums) {
        val ids = collection?.ids.orEmpty().toHashSet()
        state.albums.filter { album -> album.trackIds.any { it in ids } }
    }
    val profile = state.libraryArtist.takeIf { it.collectionId == collection?.id }
    LaunchedEffect(collection?.id, state.libraryArtist.collectionId, state.libraryDevice) {
        if (collection?.kind == "artist") actions.loadLibraryArtist(collection.id, false)
    }
    val dock = LocalDockInset.current
    // Each album, artist or playlist page takes its own palette from its cover.
    CoverTheme(artwork) {
      AmbientBackground(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().testTag("collection"), contentPadding = PaddingValues(bottom = dock + 8.dp)) {
            if (collection == null) {
                item {
                    Row(Modifier.padding(horizontal = 8.dp)) { GlassIconButton(TwilightIcons.ArrowBack, LocalCollectionBackLabel.current, onBack) }
                    EmptyState("合集已不可用", "返回音乐库查看当前内容。", actionLabel = "返回音乐库", onAction = onBack)
                }
                return@LazyColumn
            }
            if (collection.kind == "artist") {
                item {
                    LibraryArtistOverview(collection.title, "${tracks.size} 首歌曲 · ${albums.size} 张专辑", profile,
                        onBack, { actions.loadLibraryArtist(collection.id, true) })
                    val sourceArtists = remember(collection, state.libraryTracks, state.desktopCatalogMode) {
                        if (!state.desktopCatalogMode) emptyList() else desktopArtistEditTargets(collection.ids, collection.title, state.libraryTracks)
                    }
                    if (sourceArtists.isNotEmpty()) {
                        var chooseArtist by remember(collection.id) { mutableStateOf(false) }
                        Box(Modifier.padding(horizontal = 12.dp)) {
                            EchoTextButton(onClick = {
                                if (sourceArtists.size == 1) actions.openEntity(sourceArtists.single().first) else chooseArtist = true
                            }, modifier = Modifier.testTag("desktopArtistManage")) { Text("整理电脑上的艺人资料") }
                            EchoMenu(chooseArtist, { chooseArtist = false }) {
                                sourceArtists.forEach { (entity, source) ->
                                    DropdownMenuItem(text = { Text("${entity.title} · 来自「$source」") }, onClick = {
                                        chooseArtist = false; actions.openEntity(entity)
                                    })
                                }
                            }
                        }
                    }
                    ArtistContentTabs(artistAlbums, { artistAlbums = it })
                    if (!artistAlbums) PillButton("播放全部", { tracks.firstOrNull()?.let { actions.playTracks(tracks, it.id) } },
                        Modifier.padding(start = 20.dp, top = 4.dp, bottom = 14.dp), icon = TwilightIcons.Play,
                        enabled = tracks.isNotEmpty() && tracks.size == collection.ids.size)
                }
                if (artistAlbums) {
                    items(albums, key = { it.id }) { album ->
                        CollectionRow(album.title, "${album.trackCount} 首歌曲", tracks.firstOrNull { it.id in album.trackIds },
                            Modifier.padding(horizontal = 12.dp, vertical = 1.dp)) { onOpenSubAlbum(album.id) }
                    }
                    if (albums.isEmpty()) item { EmptyState("暂无专辑", "音乐库中还没有这位歌手的专辑。") }
                    return@LazyColumn
                }
            } else item { CollectionHero(collection, visible, artwork, state, actions, onBack,
                tracks.size == collection.ids.size) { confirmDelete = true } }
            if (collection.kind == "playlist") item {
                PlaylistBrowseControls(query, { query = it }, sort, { selected ->
                    actions.editPreferences { it.copy(collectionSorts = it.collectionSorts + (localSortKey(collection) to selected)) }
                }, visible.size, tracks.size)
            }
            if (tracks.size != collection.ids.size) item {
                EmptyState("部分歌曲尚未载入", "刷新音乐库后再播放这个合集。", actionLabel = "刷新", onAction = actions.refreshLibrary)
            }
            if (collection.ids.isEmpty()) item {
                EmptyState("歌单还是空的", "播放一首喜欢的歌曲，再将它加入这里。", TwilightIcons.Library)
            }
            if (tracks.isNotEmpty() && visible.isEmpty()) item {
                EmptyState("没有找到歌曲", "试试其他歌名、歌手或专辑。", TwilightIcons.Search,
                    actionLabel = "清除搜索", onAction = { query = "" })
            }
            itemsIndexed(visible, key = { index, track -> "$index-${track.id}" }, contentType = { _, _ -> "track" }) { index, track ->
                val openSongMenu = LocalSongMenuOpener.current
                TrackRow(
                    track = track,
                    current = state.currentTrack?.id == track.id,
                    playing = state.isPlaying,
                    favorite = track.id in favorites,
                    onClick = { playTracks(visible, track.id) },
                    index = index + 1,
                    onLongClick = if (collection.kind == "playlist") {
                        {
                            openSongMenu(
                                SongMenuRequest(
                                    track = track,
                                    localPlaylistId = collection.id,
                                    localPlaylistName = collection.title
                                )
                            )
                        }
                    } else null
                )
            }
            if (tracks.isNotEmpty()) item {
                SupportingText("${tracks.size} 首歌曲 · ${formatDurationSeconds(tracks.sumOf { it.duration })}",
                    Modifier.padding(horizontal = 20.dp, vertical = 16.dp))
            }
        }
      }
    }
    if (confirmDelete && collection != null) EchoDialog(onDismissRequest = { confirmDelete = false },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh, shape = RoundedCornerShape(28.dp),
        title = { Text("删除“${collection.title}”？") }, text = { Text("只删除歌单，不会删除本地音乐文件。") },
        confirmButton = { EchoTextButton(onClick = { actions.deletePlaylist(collection.id); confirmDelete = false; onBack() }) {
            Text("删除", color = MaterialTheme.colorScheme.error)
        } }, dismissButton = { EchoTextButton(onClick = { confirmDelete = false }) { Text("取消") } })
}

/** The cover, title and play buttons on the page's own plain background. */
@Composable
private fun CollectionHero(collection: UiCollection, tracks: List<CoreTrackView>, artwork: TrackArtworkVisual,
    state: PlayerUiState, actions: PlayerActions, onBack: () -> Unit, complete: Boolean, onDelete: () -> Unit) {
    val playingHere = state.isPlaying && state.currentTrack?.id?.let { id -> tracks.any { it.id == id } } == true
    Column(Modifier.fillMaxWidth().padding(bottom = 14.dp)) {
        EchoTopBar(onBack, LocalCollectionBackLabel.current) {
            if (collection.kind == "playlist" && state.currentTrack != null)
                GlassIconButton(TwilightIcons.PlaylistAdd, "加入当前歌曲", { actions.addToPlaylist(collection.id) })
            if (collection.kind == "playlist") GlassIconButton(TwilightIcons.Trash, "删除歌单", onDelete)
        }
        EchoCollectionStage(
            kind = if (collection.kind == "album") "专辑" else "歌单",
            title = collection.title,
            meta = listOf(collection.subtitle.takeIf { collection.kind == "album" }.orEmpty(), "${collection.ids.size} 首歌曲",
                tracks.takeIf { it.isNotEmpty() }?.let { formatDurationSeconds(it.sumOf { t -> t.duration }) }.orEmpty())
                .filter { it.isNotBlank() }.joinToString(" · "),
            artwork = artwork,
            modifier = Modifier.padding(horizontal = 16.dp).padding(top = 4.dp),
            placeholderIcon = if (collection.kind == "album") TwilightIcons.AlbumDisc else TwilightIcons.Queue,
            playing = playingHere,
            onPlay = { tracks.firstOrNull()?.let { actions.playTracks(tracks, it.id) } },
            playEnabled = tracks.isNotEmpty() && complete,
            onShuffle = if (tracks.size > 1) ({ tracks.shuffled().let { actions.playTracks(it, it.first().id) } }) else null,
            shuffleEnabled = complete
        )
    }
}

@Composable
internal fun SearchTabScreen(state: PlayerUiState, actions: PlayerActions) {
    var collectionKind by rememberSaveable(state.searchQuery, state.librarySearchCategory) { mutableStateOf<String?>(null) }
    var collectionId by rememberSaveable(state.searchQuery, state.librarySearchCategory) { mutableStateOf<String?>(null) }
    val savedSearchPages = rememberSaveableStateHolder()
    if (state.searchSource == SearchSource.LIBRARY && collectionId != null) {
        val allAlbums = remember(state.allTracks) { libraryAlbums(state.allTracks) }
        val allArtists = remember(state.allTracks) { libraryArtists(state.allTracks) }
        val detailState = state.copy(libraryTracks = state.allTracks, albums = allAlbums, artists = allArtists,
            libraryDevice = LIBRARY_ALL, libraryArtist = state.libraryArtistProfiles[collectionId] ?: LibraryArtistProfile())
        androidx.activity.compose.BackHandler { collectionId = null }
        CompositionLocalProvider(LocalCollectionBackLabel provides "返回搜索结果") {
            CollectionDetailScreen(findCollection(detailState, collectionKind, collectionId), detailState, actions, { collectionId = null })
        }
        return
    }
    if (state.searchSource == SearchSource.PROVIDER && state.providerSearch.detail != null) {
        androidx.activity.compose.BackHandler { actions.providerSearchActions.back() }
        StreamingDetailScreen(state.providerSearch.detail, state, actions.providerSearchActions)
        return
    }
    savedSearchPages.SaveableStateProvider("search-results") {
        val focusRequester = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        val motionEnabled = rememberMotionEnabled()
        var firstVisit by rememberSaveable { mutableStateOf(true) }
        LaunchedEffect(Unit) { if (firstVisit) { focusRequester.requestFocus(); firstVisit = false } }
        val sourceOptions = listOf(SearchSource.LIBRARY.name to SearchSource.LIBRARY.label,
            SearchSource.NETEASE.name to SearchSource.NETEASE.label) + state.searchProviders.map { it.pluginId to it.name }
        val selectedSource = if (state.searchSource == SearchSource.PROVIDER) state.providerSearch.provider?.pluginId.orEmpty() else state.searchSource.name
        val searchCompleted = when (state.searchSource) {
            SearchSource.LIBRARY -> !state.isSearching && !(state.isLoadingLibrary && state.allTracks.isEmpty())
            SearchSource.NETEASE -> state.ncmSearch.query == state.searchQuery.trim() &&
                (state.ncmSearch.searched || state.ncmSearch.error != null)
            SearchSource.PROVIDER -> state.providerSearch.query == state.searchQuery.trim() &&
                (state.providerSearch.searched || state.providerSearch.error != null)
        }
        val showCategories = rememberSearchCategoriesVisible(state.searchQuery, searchCompleted)
        Column(Modifier.fillMaxSize().testTag("search")) {
            PageHeading("搜索", modifier = Modifier.padding(horizontal = 20.dp))
            SearchTabs(sourceOptions.map { it.first }, selectedSource, { id -> sourceOptions.first { it.first == id }.second }, { id ->
                when (id) {
                    SearchSource.LIBRARY.name -> actions.searchSource(SearchSource.LIBRARY)
                    SearchSource.NETEASE.name -> actions.searchSource(SearchSource.NETEASE)
                    else -> actions.searchProvider(id)
                }
            }, Modifier.padding(bottom = 12.dp).testTag("searchSources"), tag = { "search-source-$it" })
            // A flat pill; focus draws the accent round it and tints the glass.
            val tone = LocalEchoTone.current
            val fieldInteraction = remember { MutableInteractionSource() }
            val focused by fieldInteraction.collectIsFocusedAsState()
            val ring by animateFloatAsState(if (focused) 1f else 0f, tween(if (motionEnabled) 220 else 0), label = "searchRing")
            val fieldFill = tone.ink.copy(alpha = if (tone.dark) 0.08f else 0.055f)
            TextField(value = state.searchQuery, onValueChange = actions.query, singleLine = true,
                interactionSource = fieldInteraction,
                placeholder = { Text(when (state.searchSource) {
                    SearchSource.NETEASE -> "搜索网易云音乐"
                    SearchSource.PROVIDER -> "搜索${state.providerSearch.provider?.name.orEmpty()}"
                    SearchSource.LIBRARY -> "歌曲、歌手、专辑"
                }, color = tone.mute) },
                leadingIcon = { Icon(TwilightIcons.Search, null, Modifier.size(22.dp)) },
                trailingIcon = {
                    AnimatedVisibility(
                        visible = state.searchQuery.isNotEmpty(),
                        enter = TwilightMotion.pillPopEnter(motionEnabled),
                        exit = TwilightMotion.pillPopExit(motionEnabled)
                    ) {
                        QuietIconButton(TwilightIcons.Close, "清除搜索", { actions.query("") })
                    }
                },
                shape = EchoShapes.Pill, keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); actions.submitSearch() }),
                colors = TextFieldDefaults.colors(focusedContainerColor = fieldFill,
                    unfocusedContainerColor = fieldFill,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    focusedLeadingIconColor = tone.accent, unfocusedLeadingIconColor = tone.mute,
                    cursorColor = tone.accent),
                textStyle = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp).heightIn(min = 54.dp)
                    .drawWithContent {
                        drawContent()
                        if (ring > 0.01f) {
                            val w = 1.6.dp.toPx()
                            drawRoundRect(tone.accent.copy(alpha = 0.9f * ring), Offset(w / 2, w / 2),
                                Size(size.width - w, size.height - w), CornerRadius(size.height / 2), style = Stroke(w))
                        }
                    }
                    .focusRequester(focusRequester).testTag("searchInput"))
            AnimatedContent(
                targetState = state.searchSource,
                modifier = Modifier.weight(1f).fillMaxWidth(),
                transitionSpec = {
                    val dir = targetState.ordinal.compareTo(initialState.ordinal)
                    TwilightMotion.directionalTabTransition(dir, motionEnabled)
                },
                label = "searchSourceBody"
            ) { targetSource ->
                Column(Modifier.fillMaxSize()) {
                    if (targetSource == SearchSource.NETEASE) {
                        if (showCategories) SearchTabs(NcmSearchCategory.entries, state.ncmSearch.category, { it.label }, actions.searchCategory,
                            Modifier.padding(vertical = 14.dp), tag = { "search-category-$it" })
                        NcmSearchResults(state, actions.copy(streaming = actions.streaming.copy(
                            play = { tracks, track -> keyboard?.hide(); actions.streaming.play(tracks, track) },
                            collection = { keyboard?.hide(); actions.streaming.collection(it) })), Modifier.weight(1f))
                    } else if (targetSource == SearchSource.PROVIDER) {
                        if (showCategories) SearchTabs(SearchCategory.entries, state.providerSearch.category, { it.label }, actions.providerSearchCategory,
                            Modifier.padding(vertical = 14.dp), tag = { "provider-search-category-$it" })
                        ProviderSearchResults(state, actions.copy(providerSearchActions = actions.providerSearchActions.copy(
                            play = { tracks, track -> keyboard?.hide(); actions.providerSearchActions.play(tracks, track) },
                            collection = { keyboard?.hide(); actions.providerSearchActions.collection(it) })), Modifier.weight(1f))
                    } else {
                        if (showCategories) SearchTabs(SearchCategory.entries, state.librarySearchCategory, { it.label }, actions.librarySearchCategory,
                            Modifier.padding(top = 14.dp, bottom = 8.dp), tag = { "local-search-category-$it" })
                        if (state.librarySearchCategory == SearchCategory.SONGS) PillTabs(SearchFilterCategory.entries,
                            state.activeSearchFilter, { it.label }, actions.selectFilter,
                            Modifier.padding(top = if (showCategories) 0.dp else 14.dp, bottom = 10.dp))
                        LocalSearchResults(state, actions.copy(playTracks = { tracks, id -> keyboard?.hide(); actions.playTracks(tracks, id) }),
                            { collection -> keyboard?.hide(); collectionKind = collection.kind; collectionId = collection.id }, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
internal fun TrackRow(
    track: CoreTrackView,
    current: Boolean,
    playing: Boolean,
    favorite: Boolean,
    onClick: () -> Unit,
    index: Int? = null,
    onLongClick: (() -> Unit)? = null
) {
    EchoTrackRow(track, current, playing, onClick, Modifier.testTag("track-${track.id}"), index = index,
        favorite = favorite, subtitle = songByline(track, withAlbum = index == null), onLongClick = onLongClick)
}

/**
 * A playlist or album as one flat row: its cover, its name, a quiet count and the chevron, which leans
 * forward while the finger is down. No card; a soft wash marks the press.
 */
@Composable
private fun CollectionRow(title: String, subtitle: String, track: CoreTrackView?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val tone = LocalEchoTone.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val wash by animateColorAsState(tone.ink.copy(alpha = if (pressed) 0.06f else 0f), tween(140), label = "collectionWash")
    val lean by animateFloatAsState(if (pressed) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 600f), label = "collectionLean")
    val art = rememberPlayerArtwork(track, size = 256, extractColors = false)
    Row(modifier.fillMaxWidth().tactilePress(interaction, 0.985f).clip(EchoShapes.Card)
        .drawBehind { if (wash.alpha > 0.001f) drawRect(wash) }
        .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
        .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        val cover = Modifier.size(62.dp).clip(EchoShapes.Cover)
        if (art.isRealEmbeddedArt) ArtworkImage(art, cover, ContentScale.Crop) else ArtworkComposition(title, cover)
        Column(Modifier.weight(1f)) {
            Text(title, style = EchoType.RowTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(subtitle, Modifier.padding(top = 3.dp), style = EchoType.Support, color = tone.mute, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        ForwardChevron(if (pressed) tone.accent else tone.mute,
            Modifier.padding(end = 6.dp).graphicsLayer { translationX = lean * 4.dp.toPx() })
    }
}

@Composable
internal fun LoadingContent(label: String) {
    Column(Modifier.fillMaxWidth().padding(40.dp), horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)) {
        EchoSpinner(Modifier.size(30.dp), strokeWidth = 2.5.dp, color = MaterialTheme.colorScheme.primary,
            trackColor = MaterialTheme.colorScheme.surfaceContainerHighest)
        SupportingText(label)
    }
}
