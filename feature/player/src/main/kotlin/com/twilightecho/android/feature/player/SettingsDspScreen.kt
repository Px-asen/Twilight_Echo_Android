package com.twilightecho.android.feature.player

import android.content.Intent
import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import com.twilightecho.android.coreclient.CoreOperatingMode
import com.twilightecho.android.coreclient.LibrarySource
import com.twilightecho.android.ui.components.*
import com.twilightecho.android.ui.theme.LocalEchoTone
import com.twilightecho.android.ui.theme.LocalTwilightAccents
import com.twilightecho.android.ui.theme.TwilightTokens
import java.util.Locale

internal enum class SettingsDestination { OVERVIEW, APPEARANCE, LYRICS, STREAMING, AUDIO, LIBRARY, REMOTE }

@Composable
internal fun SettingsTabScreen(state: PlayerUiState, actions: PlayerActions,
    destination: SettingsDestination, navigate: (SettingsDestination) -> Unit) {
    val context = LocalContext.current
    var showReport by remember { mutableStateOf(false) }
    if (showReport) CrashReportDialog { showReport = false }
    DisposableEffect(destination) {
        if (destination == SettingsDestination.REMOTE) actions.startDiscovery()
        onDispose { if (destination == SettingsDestination.REMOTE) actions.stopDiscovery() }
    }
    var manualConnection by remember { mutableStateOf(false) }
    if (destination == SettingsDestination.AUDIO && state.operatingMode is CoreOperatingMode.StandaloneLocal) {
        LifecycleStartEffect(Unit) {
            actions.monitorAudio(true)
            onStopOrDispose { actions.monitorAudio(false) }
        }
    }
    val pageTitle = when (destination) {
        SettingsDestination.OVERVIEW -> "设置"
        SettingsDestination.AUDIO -> "音频与 DSP"
        SettingsDestination.LIBRARY -> "本地音乐"
        SettingsDestination.REMOTE -> "连接电脑"
        SettingsDestination.APPEARANCE -> "外观"
        SettingsDestination.LYRICS -> "歌词"
        SettingsDestination.STREAMING -> "网易云音质"
    }
    val listState = remember(destination) { androidx.compose.foundation.lazy.LazyListState() }
    val headingGone by remember(listState) {
        derivedStateOf { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 48 }
    }
    Column(Modifier.fillMaxSize()) {
    // Sub-pages keep their way back pinned: the bar stays put and the big heading, once it scrolls away,
    // hands its title to the bar.
    if (destination != SettingsDestination.OVERVIEW) EchoTopBar({ navigate(SettingsDestination.OVERVIEW) }, "返回设置",
        title = pageTitle, titleShown = headingGone)
    val edgeFade = if (destination == SettingsDestination.OVERVIEW) Modifier else Modifier
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            // Rows slip softly under the pinned bar instead of being sheared off at its edge.
            drawRect(Brush.verticalGradient(0f to Color.Transparent, 1f to Color.Black, endY = 18.dp.toPx()),
                size = androidx.compose.ui.geometry.Size(size.width, 18.dp.toPx()), blendMode = BlendMode.DstIn)
        }
    LazyColumn(Modifier.fillMaxSize().then(edgeFade).testTag("settings-${destination.name}"), state = listState,
        contentPadding = PaddingValues(bottom = 32.dp + LocalDockInset.current)) {
        item {
            val title = pageTitle
            val subtitle: String? = null
            PageHeading(title, subtitle, Modifier.padding(horizontal = 20.dp)
                .padding(top = if (destination == SettingsDestination.OVERVIEW) 12.dp else 0.dp))
        }
        when (destination) {
            SettingsDestination.OVERVIEW -> item {
                Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(24.dp)) {
                    // The two pages that change how the app looks, as the cover's own colour fields.
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        EchoFieldTile("外观", "配色与背景\n界面缩放", TwilightIcons.Sparkles, 0,
                            { navigate(SettingsDestination.APPEARANCE) }, Modifier.weight(1f).testTag("openAppearance"), minHeight = 112.dp)
                        EchoFieldTile("歌词", "字号与模糊\n桌面歌词", TwilightIcons.Lyrics, 1,
                            { navigate(SettingsDestination.LYRICS) }, Modifier.weight(1f).testTag("openLyricsSettings"), minHeight = 112.dp)
                    }
                    // Each row carries its own swatch, so a long list is read by colour before words.
                    SettingsGroup(title = "在线音乐") {
                        SettingsItem(TwilightIcons.SignalWave, "网易云音质", onClick = { navigate(SettingsDestination.STREAMING) },
                            modifier = Modifier.testTag("openStreamingSettings"), iconColor = swatch(EchoSwatch.Rose),
                            trailing = { SettingsValue(state.preferences.ncmQuality.label) })
                    }
                    SettingsGroup(title = "聆听方式") {
                        SettingsItem(TwilightIcons.MusicNote, "播放通知", "通知与锁屏显示", onClick = {
                            context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))
                        }, modifier = Modifier.testTag("openNotificationSettings"), iconColor = swatch(EchoSwatch.Coral))
                        GroupDivider()
                        SettingsItem(TwilightIcons.SignalWave, "插件与音源", "插件仓库、网易云音乐与账号", onClick = actions.openPlugins,
                            iconColor = swatch(EchoSwatch.Violet))
                        GroupDivider()
                        SettingsItem(TwilightIcons.Sleep, "睡眠与定时", sleepTimerLabel(state.sleepTimer.timer),
                            onClick = { actions.sleepTimerOpen(true) }, modifier = Modifier.testTag("openSleepTimerSettings"),
                            iconColor = swatch(EchoSwatch.Indigo))
                        GroupDivider()
                        SettingsItem(TwilightIcons.Equalizer, "音频与 DSP", "输出、参数均衡器、DSP 处理链与场景",
                            onClick = { navigate(SettingsDestination.AUDIO) }, iconColor = swatch(EchoSwatch.Teal))
                        GroupDivider()
                        val librarySubtitle = if (state.musicFolders.isEmpty()) {
                            "未选择音乐文件夹"
                        } else {
                            "${state.phoneTrackCount} 首歌曲 · ${state.musicFolders.size} 个文件夹"
                        }
                        SettingsItem(TwilightIcons.Library, "本地音乐", librarySubtitle,
                            onClick = { navigate(SettingsDestination.LIBRARY) },
                            modifier = Modifier.testTag("openLibrarySettings"), iconColor = swatch(EchoSwatch.Amber))
                    }
                    SettingsGroup(title = "电脑") {
                        SettingsItem(TwilightIcons.Computer, "连接电脑",
                            if (state.librarySource is LibrarySource.Desktop)
                                "${state.librarySource.hostLabel} · ${if (state.librarySource.connected) "已连接" else "未连接"}"
                            else "未连接", onClick = { navigate(SettingsDestination.REMOTE) }, iconColor = swatch(EchoSwatch.Sky))
                    }
                    SettingsGroup(title = "关于") {
                        val version = remember(context) { context.packageManager.getPackageInfo(context.packageName, 0).versionName }
                        SettingsItem(TwilightIcons.Sparkles, "Twilight Echo", "版本 $version", iconColor = swatch(EchoSwatch.Slate))
                        GroupDivider()
                        SettingsItem(TwilightIcons.Info, "崩溃记录", onClick = { showReport = true }, iconColor = swatch(EchoSwatch.Slate))
                    }
                }
            }
            SettingsDestination.APPEARANCE -> appearanceSettings(state, actions)
            SettingsDestination.LYRICS -> lyricsSettings(state, actions)
            SettingsDestination.STREAMING -> streamingQualitySettings(state, actions)
            SettingsDestination.AUDIO -> item {
                AudioSignalSummary(state.diagnostics, Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
                if (state.operatingMode is CoreOperatingMode.RemoteDesktopCore) {
                    GlassCard(Modifier.padding(20.dp).fillMaxWidth()) {
                        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconTile(TwilightIcons.Computer, Modifier.padding(end = 14.dp))
                            SupportingText("当前显示电脑的音频链路。DSP 与输出设置请在电脑端调整。")
                        }
                    }
                    return@item
                }
                AudioSettingsPanel(state, actions)
            }
            SettingsDestination.LIBRARY -> item {
                val motionEnabled = rememberMotionEnabled()
                Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    LibraryStatsHero(state)
                    GlassCard(Modifier.fillMaxWidth().testTag("musicFoldersCard")) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconTile(TwilightIcons.Library, Modifier.padding(end = 14.dp))
                                Column(Modifier.weight(1f)) {
                                    Text("音乐文件夹", style = MaterialTheme.typography.titleMedium)
                                    SupportingText("选择音乐文件夹，导入歌曲、CUE 分轨和 SACD 音轨。")
                                }
                            }
                            AnimatedVisibility(
                                visible = state.isScanningLocalMusic,
                                enter = TwilightMotion.sectionExpand(motionEnabled),
                                exit = TwilightMotion.sectionCollapse(motionEnabled)
                            ) {
                                EchoProgressLine(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)),
                                    color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                            }
                            if (state.musicFolders.isEmpty()) {
                                SupportingText("尚未选择音乐文件夹，点击下方按钮添加目录。")
                            } else {
                                state.musicFolders.forEach { folder ->
                                    Row(Modifier.fillMaxWidth().testTag("musicFolder"), verticalAlignment = Alignment.CenterVertically) {
                                        Text(folder.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, maxLines = 2,
                                            overflow = TextOverflow.Ellipsis)
                                        QuietIconButton(TwilightIcons.Close, "移除 ${folder.label}", { actions.removeMusicFolder(folder.uri) },
                                            enabled = !state.isScanningLocalMusic)
                                    }
                                }
                            }
                            PillButton(
                                if (state.musicFolders.isEmpty()) "选择音乐文件夹" else "添加音乐文件夹",
                                actions.addMusicFolder,
                                Modifier.fillMaxWidth().testTag("addMusicFolder"),
                                TwilightIcons.Plus,
                                enabled = !state.isScanningLocalMusic
                            )
                            if (state.musicFolders.isNotEmpty()) {
                                PillButton(
                                    if (state.isScanningLocalMusic) "正在读取…" else "刷新已选文件夹",
                                    actions.scan,
                                    Modifier.fillMaxWidth().testTag("refreshMusicFolders"),
                                    TwilightIcons.Reset,
                                    enabled = !state.isScanningLocalMusic,
                                    tonal = true
                                )
                            }
                            state.scanStatusMessage?.let { SupportingText(it, Modifier.testTag("scanStatus")) }
                            if (state.scanDetails.isNotEmpty()) {
                                var detailsOpen by remember(state.scanDetails) { mutableStateOf(false) }
                                EchoTextButton(onClick = { detailsOpen = !detailsOpen }, Modifier.testTag("scanDetailsToggle")) {
                                    Text(if (detailsOpen) "收起详情" else "详情（${state.scanDetails.size}）")
                                }
                                AnimatedVisibility(
                                    visible = detailsOpen,
                                    enter = TwilightMotion.sectionExpand(motionEnabled),
                                    exit = TwilightMotion.sectionCollapse(motionEnabled)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        state.scanDetails.forEach { SupportingText(it, Modifier.testTag("scanDetail")) }
                                    }
                                }
                            }
                        }
                    }
                    val excludedCount = state.preferences.excludedLocalTrackIds.size
                    var shownExcludedCount by remember { mutableIntStateOf(excludedCount) }
                    if (excludedCount > 0) shownExcludedCount = excludedCount
                    AnimatedVisibility(
                        visible = excludedCount > 0,
                        enter = TwilightMotion.sectionExpand(motionEnabled),
                        exit = TwilightMotion.sectionCollapse(motionEnabled)
                    ) {
                        GlassCard(Modifier.fillMaxWidth().testTag("excludedTracksCard")) {
                            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconTile(TwilightIcons.Trash, Modifier.padding(end = 14.dp))
                                    Column(Modifier.weight(1f)) {
                                        Text("已移除的歌曲", style = MaterialTheme.typography.titleMedium)
                                        SupportingText("已保存 $shownExcludedCount 条移除记录，读取文件夹时会跳过匹配的歌曲。")
                                    }
                                }
                                PillButton(
                                    label = "恢复并重新读取",
                                    onClick = actions.restoreExcludedLocalTracks,
                                    modifier = Modifier.fillMaxWidth().testTag("restoreExcludedTracksButton"),
                                    icon = TwilightIcons.Reset,
                                    enabled = !state.isScanningLocalMusic,
                                    tonal = true
                                )
                            }
                        }
                    }
                    var confirmResetLibrary by remember { mutableStateOf(false) }
                    var clearMusicFoldersOnReset by remember { mutableStateOf(false) }
                    GlassCard(Modifier.fillMaxWidth().testTag("resetLibraryCard")) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconTile(
                                    TwilightIcons.Reset,
                                    Modifier.padding(end = 14.dp),
                                    container = MaterialTheme.colorScheme.error.copy(alpha = 0.12f),
                                    content = MaterialTheme.colorScheme.error
                                )
                                Column(Modifier.weight(1f)) {
                                    Text("重置音乐库", style = MaterialTheme.typography.titleMedium)
                                    SupportingText("清空本机音乐库中已同步的歌曲与移除记录，不会删除手机存储中的音频文件。")
                                }
                            }
                            PillButton(
                                label = "重置音乐库",
                                onClick = {
                                    clearMusicFoldersOnReset = false
                                    confirmResetLibrary = true
                                },
                                modifier = Modifier.fillMaxWidth().testTag("resetLibraryButton"),
                                icon = TwilightIcons.Reset,
                                enabled = !state.isScanningLocalMusic,
                                tonal = true
                            )
                        }
                    }
                    if (confirmResetLibrary) {
                        EchoDialog(
                            onDismissRequest = { confirmResetLibrary = false },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = RoundedCornerShape(28.dp),
                            modifier = Modifier.testTag("resetLibraryDialog"),
                            title = { Text("重置本地音乐库？") },
                            text = {
                                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    Text(
                                        "将清空此手机已同步的本地歌曲与移除记录，并停止正在播放的本地曲目。手机存储中的音频文件不会受到影响，之后可随时重新选择或刷新音乐文件夹。"
                                    )
                                    if (state.musicFolders.isNotEmpty()) {
                                        Row(
                                            Modifier
                                                .fillMaxWidth()
                                                .clip(EchoShapes.Field)
                                                .clickable { clearMusicFoldersOnReset = !clearMusicFoldersOnReset }
                                                .padding(vertical = 4.dp)
                                                .testTag("resetClearFoldersToggle"),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            EchoCheckbox(
                                                checked = clearMusicFoldersOnReset,
                                                onCheckedChange = { clearMusicFoldersOnReset = it }
                                            )
                                            Text(
                                                "同时移除已添加的音乐文件夹（${state.musicFolders.size} 个）",
                                                style = MaterialTheme.typography.bodyMedium,
                                                modifier = Modifier.padding(start = 6.dp)
                                            )
                                        }
                                    }
                                }
                            },
                            confirmButton = {
                                EchoTextButton(
                                    onClick = {
                                        val clearFolders = clearMusicFoldersOnReset && state.musicFolders.isNotEmpty()
                                        confirmResetLibrary = false
                                        actions.resetLocalMusicLibrary(clearFolders)
                                    },
                                    modifier = Modifier.testTag("confirmResetLibrary")
                                ) {
                                    Text("重置", color = MaterialTheme.colorScheme.error)
                                }
                            },
                            dismissButton = {
                                EchoTextButton(onClick = { confirmResetLibrary = false }) {
                                    Text("取消")
                                }
                            }
                        )
                    }
                    if (state.libraryError != null) GlassCard(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(state.libraryError, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium)
                            PillButton("重新载入音乐库", actions.refreshLibrary, tonal = true)
                        }
                    }
                }
            }
            SettingsDestination.REMOTE -> item {
                val remote = state.librarySource as? LibrarySource.Desktop
                val motionEnabled = rememberMotionEnabled()
                Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    CoreTopologyCard(state, actions, Modifier.padding(top = 4.dp, bottom = 14.dp))
                    SectionHeading("局域网中的电脑", "重新搜索", actions.refreshDiscovery)
                    state.desktopDiscovery.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                    AnimatedVisibility(
                        visible = state.desktopDiscovery.scanning,
                        enter = TwilightMotion.sectionExpand(motionEnabled),
                        exit = TwilightMotion.sectionCollapse(motionEnabled)
                    ) {
                        EchoProgressLine(Modifier.fillMaxWidth().clip(RoundedCornerShape(50)),
                            color = MaterialTheme.colorScheme.primary, trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                    }
                    if (state.desktopDiscovery.devices.isEmpty()) GlassCard(Modifier.fillMaxWidth()) {
                        Row(Modifier.padding(18.dp), verticalAlignment = Alignment.CenterVertically) {
                            IconTile(TwilightIcons.RadarScan, Modifier.padding(end = 14.dp), size = 48.dp,
                                container = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f), content = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f)) {
                                Text(if (state.desktopDiscovery.error == null) "正在寻找你的电脑" else "暂时无法发现电脑",
                                    style = MaterialTheme.typography.titleMedium)
                                SupportingText("请连接同一 Wi-Fi，并在电脑端开启「局域网远程控制」。发现后会显示在这里。", Modifier.padding(top = 2.dp))
                            }
                        }
                    }
                    state.desktopDiscovery.devices.forEach { device ->
                        DesktopDeviceCard(device, remote?.baseUrl == device.baseUrl && remote.connected,
                            state.isConnectingRemoteCore, onForget = { actions.forgetDesktop(device) }.takeIf { device.trusted }) {
                            actions.selectDesktop(device)
                        }
                        if (device.trusted) {
                            val external = state.preferences.desktopExternalUrls[device.id].orEmpty()
                            var editing by remember(device.id) { mutableStateOf(false) }
                            var address by remember(device.id, external) { mutableStateOf(external) }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                EchoTextButton({ editing = true }, enabled = !state.isConnectingRemoteCore) { Text("外网地址") }
                                if (external.isNotBlank()) EchoTextButton({ actions.connectExternalDesktop(device) }, enabled = !state.isConnectingRemoteCore,
                                    modifier = Modifier.testTag("externalConnect-${device.id}")) { Text("通过外网连接") }
                            }
                            if (editing) EchoDialog(onDismissRequest = { editing = false }, title = { Text("${device.name}的外网地址") },
                                text = { Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Text("填写可访问此 Server 的 VPN 地址或 HTTPS 主机和端口。连接会继续核对原配对证书。")
                                    EchoTextField(address, { address = it }, label = { Text("外网地址") }, singleLine = true,
                                        placeholder = { Text("https://music.example.com:18492") }, modifier = Modifier.testTag("externalAddress"))
                                    Text("留空可移除。", style = MaterialTheme.typography.bodySmall)
                                } }, confirmButton = { EchoTextButton({ actions.desktopExternalUrl(device.id, address); editing = false }) { Text("保存") } },
                                dismissButton = { EchoTextButton({ editing = false }) { Text("取消") } })
                        }
                    }
                    state.remoteStatusMessage?.let {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            StatusDot(if (state.isConnectingRemoteCore) TwilightTokens.SignalWarm else MaterialTheme.colorScheme.primary,
                                pulse = state.isConnectingRemoteCore, size = 6.dp)
                            Text(it, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(start = 4.dp).testTag("remoteStatus"))
                        }
                    }
                    AnimatedVisibility(
                        visible = state.isConnectingRemoteCore,
                        enter = TwilightMotion.sectionExpand(motionEnabled),
                        exit = TwilightMotion.sectionCollapse(motionEnabled)
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            state.desktopApprovalCode?.let { code ->
                                Text("验证码 ${code.take(3)} ${code.drop(3)}", style = MaterialTheme.typography.headlineMedium,
                                    modifier = Modifier.testTag("desktopApprovalCode"))
                                SupportingText("电脑会弹出连接请求并显示验证码。两边一致时再允许；不一致请拒绝，可能有人在冒充这台电脑。")
                            }
                            if (state.waitingForDesktopApproval && state.desktopApprovalCode == null)
                                SupportingText("电脑会弹出连接请求。确认后，这部手机下次无需再次授权。")
                            PillButton("取消连接", actions.cancelConnection, Modifier.fillMaxWidth(), TwilightIcons.Close, tonal = true)
                        }
                    }
                    if (remote != null) PillButton("切回本机音乐", actions.useLocal, Modifier.fillMaxWidth(), TwilightIcons.Phone,
                        enabled = !state.isConnectingRemoteCore, tonal = true)
                    EchoTextButton(onClick = { manualConnection = !manualConnection }, modifier = Modifier.testTag("manualDesktopConnection")) {
                        Text(if (manualConnection) "收起手动连接" else "找不到电脑？手动连接", color = MaterialTheme.colorScheme.primary)
                    }
                    AnimatedVisibility(
                        visible = manualConnection,
                        enter = TwilightMotion.sectionExpand(motionEnabled),
                        exit = TwilightMotion.sectionCollapse(motionEnabled)
                    ) {
                        GlassCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                Text("手动连接", style = MaterialTheme.typography.titleMedium)
                                SupportingText("适用于旧版电脑或网络屏蔽了自动发现的情况。")
                                EchoTextField(state.remoteHostInput, actions.remoteHost, label = { Text("电脑地址") },
                                    placeholder = { Text("192.168.1.100:18492") }, singleLine = true,
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), shape = EchoShapes.Field,
                                    colors = twilightFieldColors(), enabled = !state.isConnectingRemoteCore,
                                    modifier = Modifier.fillMaxWidth().testTag("remoteHost"))
                                EchoTextField(state.remotePinInput, actions.remotePin, label = { Text("六位配对码") },
                                    supportingText = { Text("已配对的电脑可留空") }, singleLine = true,
                                    visualTransformation = PasswordVisualTransformation(),
                                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword), shape = EchoShapes.Field,
                                    colors = twilightFieldColors(), enabled = !state.isConnectingRemoteCore,
                                    modifier = Modifier.fillMaxWidth().testTag("remotePin"))
                                PillButton(if (state.isConnectingRemoteCore) "正在连接…" else "连接电脑 Core", actions.connectRemote,
                                    Modifier.fillMaxWidth(), TwilightIcons.ArrowRight,
                                    enabled = !state.isConnectingRemoteCore && state.remoteHostInput.isNotBlank())
                            }
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun GroupDivider() = EchoDivider(Modifier.padding(start = 66.dp, end = 16.dp), thickness = 0.5.dp)

/** A row's current value, quiet, with the chevron that says it opens. */
@Composable
private fun SettingsValue(value: String) {
    val tone = LocalEchoTone.current
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(value, style = MaterialTheme.typography.bodyLarge, color = tone.mute, maxLines = 1)
        ForwardChevron(tone.mute, Modifier.padding(start = 6.dp))
    }
}

@Composable
internal fun twilightFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = MaterialTheme.colorScheme.primary,
    unfocusedBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
    disabledBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f),
    focusedContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f),
    unfocusedContainerColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f),
    disabledContainerColor = Color.Transparent,
    cursorColor = MaterialTheme.colorScheme.primary,
    focusedLabelColor = MaterialTheme.colorScheme.primary)

@Composable
private fun LibraryStatsHero(state: PlayerUiState) {
    val tone = LocalEchoTone.current
    val field = tone.field
    // The count, set large on the cover's own colour, with the echo leaving the far corner.
    Box(Modifier.fillMaxWidth().clip(EchoShapes.Card).background(field.bg)
        .drawBehind {
            drawEchoRings(Offset(size.width, size.height), size.height * 0.28f,
                size.height * 0.2f, 4, field.text.copy(alpha = 0.16f), 1.2.dp.toPx())
        }.padding(20.dp)) {
        Column {
            Text("${state.phoneTrackCount} 首歌曲", style = EchoType.PageTitle.copy(fontSize = 26.sp), color = field.text)
            Text("保存在这部手机上", Modifier.padding(top = 4.dp), style = EchoType.Support, color = field.soft)
        }
    }
}

/** Decoder, processing and negotiated output are separate, readable groups. */
@Composable
internal fun AudioSignalSummary(diagnostics: AudioDiagnosticsUiModel, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    var expanded by remember { mutableStateOf(false) }
    val hasOutput = diagnostics.actualSampleRateHz > 0
    val hasSource = diagnostics.codec.isNotBlank() || diagnostics.sourceSampleRateHz > 0
    GlassCard(modifier.fillMaxWidth().testTag("audioSignalSummary"), EchoShapes.Card) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(20.dp)) {
            Text("音频链路", style = MaterialTheme.typography.headlineSmall)
            if (!hasSource && !hasOutput) {
                Text("选择歌曲查看音频链路", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
            } else {
                SignalStage("音源", listOfNotNull(diagnostics.codec.takeIf { it.isNotBlank() }?.uppercase(),
                    (if (diagnostics.isDsd) dsdResolution(diagnostics.sourceSampleRateHz, diagnostics.dsdRate)
                    else audioResolution(diagnostics.sourceSampleRateHz, diagnostics.sourceBitDepth)).takeIf { it.isNotBlank() })
                    .joinToString(" · "))
                if (hasOutput) {
                    SignalStage("声音处理", if (diagnostics.dspActive) "均衡与音效" else "标准播放")
                    SignalStage("播放输出 · ${if (diagnostics.exclusive) "独占" else "共享"}",
                        listOfNotNull(diagnostics.deviceName?.takeIf { it.isNotBlank() },
                            outputResolution(diagnostics))
                            .joinToString("\n"))
                    if (diagnostics.isDsd) SignalStage("DSD 路径", dsdOutputStatus(diagnostics))
                    if (diagnostics.outputPerfect) Text("逐位输出", style = MaterialTheme.typography.bodyLarge)
                    val motionEnabled = rememberMotionEnabled()
                    EchoTextButton(onClick = { expanded = !expanded }, modifier = Modifier
                        .heightIn(min = 48.dp).testTag("audioOutputDetails"), contentPadding = PaddingValues(0.dp)) {
                        Text(if (expanded) "收起输出详情" else "输出详情", style = MaterialTheme.typography.titleMedium)
                    }
                    AnimatedVisibility(
                        visible = expanded,
                        enter = TwilightMotion.sectionExpand(motionEnabled),
                        exit = TwilightMotion.sectionCollapse(motionEnabled)
                    ) {
                        Column(Modifier.testTag("audioOutputFacts"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                            if (diagnostics.requestedSampleRateHz > 0) SignalStage("引擎请求",
                                requestedOutputResolution(diagnostics))
                            SignalStage("播放流", listOfNotNull(outputResolution(diagnostics),
                                when (val channels = diagnostics.actualChannels) {
                                    0 -> null; 1 -> "单声道"; 2 -> "双声道"; else -> "$channels 声道"
                                }).joinToString(" · "))
                            if (diagnostics.transportSampleRateHz > 0 && diagnostics.dsdMode in setOf("native", "dop"))
                                SignalStage(if (diagnostics.dsdMode == "native") "USB 传输字时钟" else "USB 载波时钟",
                                    audioResolution(diagnostics.transportSampleRateHz, 0))
                            if (diagnostics.hardwareSampleRateHz > 0) SignalStage("系统硬件格式",
                                formatWithChannels(diagnostics.hardwareSampleRateHz, diagnostics.hardwareBitDepth,
                                    diagnostics.hardwareSampleFormat, diagnostics.hardwareChannels))
                            bluetoothProfileLabel(diagnostics.bluetoothProfile)?.let { profile ->
                                SignalStage("蓝牙", profile)
                                // Android gives the codec list and the negotiated codec only to system apps.
                                SignalStage("蓝牙编码", "仅系统应用可读取")
                            }
                        }
                    }
                } else {
                    Text("播放歌曲查看输出", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                }
            }
        }
    }
}

@Composable
private fun SignalStage(label: String, value: String) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (value.isNotBlank()) Text(value, style = MaterialTheme.typography.bodyLarge)
    }
}

internal fun bluetoothProfileLabel(profile: String): String? = when (profile) {
    "a2dp" -> "A2DP"
    "le_audio" -> "LE Audio"
    "call" -> "通话线路"
    else -> null
}

private fun formatWithChannels(rate: Int, bits: Int, format: String?, channels: Int): String =
    listOfNotNull(audioResolution(rate, bits, format).takeIf { it.isNotBlank() },
        when (channels) { 0 -> null; 1 -> "单声道"; 2 -> "双声道"; else -> "$channels 声道" }).joinToString(" · ")

internal fun audioResolution(sampleRate: Int, bits: Int, format: String? = null): String {
    val depth = when {
        format?.startsWith("float", true) == true -> "${bits.takeIf { it > 0 } ?: 32} 位浮点"
        bits > 0 -> "$bits 位"
        format?.startsWith("int") == true -> "${format.removePrefix("int")} 位"
        else -> null
    }
    return listOfNotNull(sampleRate.takeIf { it > 0 }?.let {
        "${java.math.BigDecimal.valueOf(it.toLong(), 3).stripTrailingZeros().toPlainString()} kHz"
    }, depth).joinToString(" / ")
}

@Composable
internal fun SettingsSwitch(title: String, subtitle: String, checked: Boolean, toggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            if (subtitle.isNotBlank()) SupportingText(subtitle, Modifier.padding(top = 2.dp))
        }
        EchoSwitch(checked, { toggle() }, modifier = Modifier.heightIn(min = 48.dp)
            .semantics { contentDescription = title }, colors = twilightSwitchColors())
    }
}

@Composable
internal fun twilightSwitchColors() = SwitchDefaults.colors(
    checkedThumbColor = MaterialTheme.colorScheme.onPrimary, checkedTrackColor = MaterialTheme.colorScheme.primary,
    uncheckedThumbColor = MaterialTheme.colorScheme.onSurfaceVariant,
    uncheckedTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f),
    uncheckedBorderColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f))

@Composable
internal fun twilightSliderColors() = SliderDefaults.colors(
    thumbColor = MaterialTheme.colorScheme.primary, activeTrackColor = MaterialTheme.colorScheme.primary,
    inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f),
    activeTickColor = Color.Transparent, inactiveTickColor = Color.Transparent)

@Composable
internal fun EqSlider(label: String, value: Double, onCommit: (Double) -> Unit, tag: String) {
    var draft by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.padding(horizontal = 18.dp, vertical = 2.dp)) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleSmall)
            Text(String.format(Locale.US, "%+.1f dB", draft), style = MaterialTheme.typography.labelLarge,
                color = if (draft == 0f) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary)
        }
        EchoSlider(draft, { draft = it }, valueRange = -12f..12f, onValueChangeFinished = { onCommit(draft.toDouble()) },
            colors = twilightSliderColors(), modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).testTag(tag))
    }
}

internal fun presetLabel(value: String): String = when (value) {
    "Flat" -> "平直"; "Bass Boost" -> "低音"; "Vocal" -> "人声"
    "Rock" -> "摇滚"; "Electronic" -> "电子"; "Classical" -> "古典"
    else -> value
}
