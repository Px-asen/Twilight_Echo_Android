package com.twilightecho.android.feature.player

import com.twilightecho.android.ui.components.*

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextOverflow
import com.twilightecho.android.coreclient.NcmPlaybackQuality
import com.twilightecho.android.ui.components.TwilightIcons
import com.twilightecho.android.ui.components.PillTabs
import com.twilightecho.android.playbackhost.OfflineDownload
import com.twilightecho.android.playbackhost.OfflineDownloadStatus

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun OfflineDownloadsSheet(state: PlayerUiState, actions: PlayerActions) {
    val data = state.offlineDownloads
    val policy = state.preferences.mobileNetwork
    var removing by remember { mutableStateOf<OfflineDownload?>(null) }
    var settings by rememberSaveable { mutableStateOf(false) }
    var cached by rememberSaveable { mutableStateOf(false) }
    var clearCache by remember { mutableStateOf(false) }
    var removeKey by remember { mutableStateOf<String?>(null) }
    EchoSheet(onDismissRequest = { actions.offlineDownloadsOpen(false) }, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 1f), contentColor = MaterialTheme.colorScheme.onSurface) {
        com.twilightecho.android.feature.player.zones.SheetSystemBars()
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.92f).padding(horizontal = 20.dp).testTag("offlineDownloads")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("离线音乐", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                EchoTextButton({ actions.offlineDownloadsOpen(false) }) { Text("关闭") }
            }
            PillTabs(listOf(false, true), cached, { if (it) "已缓存" else "已下载" }, { cached = it },
                Modifier.fillMaxWidth(), tag = { if (it) "cachedMusic" else "downloadedMusic" })
            val used = if (cached) state.cacheUsage else data.items.sumOf { it.bytes }
            val limit = if (cached) state.preferences.streamingCacheLimitBytes else policy.offlineQuotaBytes
            LazyColumn(Modifier.weight(1f).testTag(if (cached) "cachedItems" else "offlineDownloadItems"),
                contentPadding = PaddingValues(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${offlineBytes(used)} / ${offlineBytes(limit)}", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                        EchoTextButton({ settings = !settings }, modifier = Modifier.testTag("offlineNetworkSettings")) { Text("网络与存储") }
                    }
                    EchoProgressLine(progress = { (used.toFloat() / limit).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                }
                if (settings) item {
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("允许计费网络下载", Modifier.weight(1f))
                            EchoSwitch(policy.allowMeteredDownloads, { actions.mobileNetworkPreferences(policy.copy(allowMeteredDownloads = it)) }, Modifier.testTag("meteredDownloads"))
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("允许计费网络串流", Modifier.weight(1f))
                            EchoSwitch(policy.allowMeteredStreaming, { actions.mobileNetworkPreferences(policy.copy(allowMeteredStreaming = it)) }, Modifier.testTag("meteredStreaming"))
                        }
                        Text("关闭后仅在非计费网络传输；已下载音乐随时可播。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("离线下载上限", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(1L, 5L, 10L, 20L).forEach { size ->
                                EchoFilterChip(policy.offlineQuotaBytes == size * 1024 * 1024 * 1024,
                                    { actions.mobileNetworkPreferences(policy.copy(offlineQuotaBytes = size * 1024 * 1024 * 1024)) }, label = { Text("$size GiB") })
                            }
                        }
                        Text("播放缓存上限", Modifier.padding(top = 12.dp), style = MaterialTheme.typography.titleSmall)
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(512L, 1024L, 2048L, 5120L, 10240L).forEach { mb ->
                                val bytes = mb * 1024 * 1024
                                val label = if (mb == 512L) "512 MB" else "${mb / 1024} GB"
                                EchoFilterChip(state.preferences.streamingCacheLimitBytes == bytes,
                                    { actions.editPreferences { it.copy(streamingCacheLimitBytes = bytes) } },
                                    label = { Text(label) }, modifier = Modifier.testTag("streamingCacheCap-${label.replace(" ", "")}"))
                            }
                        }
                        Text("空间不足时自动清理最久未播放的缓存。仅在非计费网络下补齐缺失片段。",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                state.errorBanner?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                if (cached) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text("${state.cachedSongs.size} 首 · 最近播放", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                            EchoTextButton({ clearCache = true }, enabled = state.cachedSongs.isNotEmpty()) { Text("清空缓存") }
                        }
                        if (state.cachedSongs.isEmpty()) Text("暂无完整缓存", Modifier.padding(vertical = 20.dp),
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    items(state.cachedSongs, key = { it.key }) { entry ->
                        val song = entry.song ?: return@items
                        val quality = NcmPlaybackQuality.entries.find { it.wireValue == song.quality }?.label ?: song.format ?: "默认音质"
                        Row(Modifier.fillMaxWidth().clickable(onClickLabel = "播放") { actions.playCached(entry.key) }
                            .padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(TwilightIcons.Play, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
                            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                Text(song.title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(listOf(song.artist, song.provider).filter { it.isNotBlank() }.joinToString(" · "),
                                    style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text("$quality · ${offlineBytes(entry.byteSize)}", style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            IconButton({ removeKey = entry.key }) { Icon(TwilightIcons.Trash, "移除${song.title}的缓存") }
                        }
                    }
                    return@LazyColumn
                }
                data.error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
                if (data.items.isEmpty()) item {
                    Text("长按电脑曲库中的歌曲，选择“下载到手机”。", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                items(data.items, key = { it.id }) { entry ->
                    Column {
                        Text(entry.track.title, style = MaterialTheme.typography.titleMedium)
                        Text("${entry.track.artist} · ${entry.host}", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        val status = when (entry.status) {
                            OfflineDownloadStatus.QUEUED -> "等待下载"
                            OfflineDownloadStatus.DOWNLOADING -> "正在下载"
                            OfflineDownloadStatus.PAUSED -> "已暂停"
                            OfflineDownloadStatus.READY -> "可离线播放"
                            OfflineDownloadStatus.FAILED -> "下载未完成"
                        }
                        Text("$status · ${offlineBytes(entry.bytes)}${if (entry.size > 0) " / ${offlineBytes(entry.size)}" else ""}", Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall)
                        if (entry.status == OfflineDownloadStatus.DOWNLOADING && entry.size > 0)
                            EchoProgressLine(progress = { entry.bytes.toFloat() / entry.size }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                        entry.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
                        Row {
                            when (entry.status) {
                                OfflineDownloadStatus.READY -> EchoTextButton({ actions.offlineDownloadAction(entry.id, "play") }) { Text("播放") }
                                OfflineDownloadStatus.QUEUED, OfflineDownloadStatus.DOWNLOADING -> EchoTextButton({ actions.offlineDownloadAction(entry.id, "pause") }) { Text("暂停") }
                                else -> EchoTextButton({ actions.offlineDownloadAction(entry.id, "resume") }) { Text("继续") }
                            }
                            EchoTextButton({ removing = entry }) { Text("移除") }
                        }
                        EchoDivider()
                    }
                }
            }
        }
    }
    if (clearCache || removeKey != null) {
        fun dismiss() { clearCache = false; removeKey = null }
        val title = state.cachedSongs.firstOrNull { it.key == removeKey }?.song?.title
        EchoDialog(onDismissRequest = ::dismiss, title = { Text(if (clearCache) "清空播放缓存？" else "移除缓存？") },
            text = { Text(if (clearCache) "将清除此列表中的全部歌曲缓存，保留手动下载的音乐。" else "移除「${title.orEmpty()}」后，再次播放需要联网。") },
            confirmButton = { EchoTextButton({ actions.removeCached(removeKey); dismiss() }) { Text(if (clearCache) "清空" else "移除") } },
            dismissButton = { EchoTextButton(::dismiss) { Text("取消") } })
    }
    removing?.let { entry -> EchoDialog(onDismissRequest = { removing = null }, title = { Text("移除下载？") },
        text = { Text("删除手机上的「${entry.track.title}」下载文件及任务。电脑原文件保留。") },
        confirmButton = { EchoTextButton({ actions.offlineDownloadAction(entry.id, "remove"); removing = null }) { Text("移除") } },
        dismissButton = { EchoTextButton({ removing = null }) { Text("取消") } }) }
}
private fun offlineBytes(bytes: Long): String = if (bytes >= 1024L * 1024 * 1024) "%.1f GiB".format(bytes / (1024.0 * 1024 * 1024))
    else "%.1f MiB".format(bytes / (1024.0 * 1024))
