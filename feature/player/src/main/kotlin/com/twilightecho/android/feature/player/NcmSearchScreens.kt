package com.twilightecho.android.feature.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.text.font.FontWeight
import com.twilightecho.android.ui.theme.LocalEchoTone
import kotlinx.coroutines.launch
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.twilightecho.android.ui.components.*

/** Result filters appear after the first response, and stay put while changing category or page. */
@Composable
internal fun rememberSearchCategoriesVisible(query: String, completed: Boolean, session: String = "main-search"): Boolean {
    var visible by rememberSaveable(session, query.isBlank()) { mutableStateOf(false) }
    LaunchedEffect(completed, query.isBlank()) {
        if (query.isNotBlank() && completed) visible = true
    }
    return query.isNotBlank() && (visible || completed)
}

/**
 * Typographic tabs: the chosen word in ink, the rest quiet, and a short accent bar beneath that runs to
 * the new word on a spring, stretching as it goes, so the choice reads as one motion rather than two states.
 */
@Composable
internal fun <T> SearchTabs(options: List<T>, selected: T, label: (T) -> String,
    onSelect: (T) -> Unit, modifier: Modifier = Modifier, tag: (T) -> String) {
    val motionEnabled = rememberMotionEnabled()
    val tone = LocalEchoTone.current
    // Each tab's centre in the row, measured as it is placed.
    val centres = remember { mutableStateMapOf<Int, Float>() }
    val index = options.indexOf(selected).coerceAtLeast(0)
    val lead = remember { Animatable(Float.NaN) }
    val trail = remember { Animatable(Float.NaN) }
    val target = centres[index]
    LaunchedEffect(target, motionEnabled) {
        if (target == null) return@LaunchedEffect
        if (lead.value.isNaN() || !motionEnabled) { lead.snapTo(target); trail.snapTo(target); return@LaunchedEffect }
        launch { lead.animateTo(target, spring(dampingRatio = 0.74f, stiffness = 760f)) }
        launch { trail.animateTo(target, spring(dampingRatio = 0.86f, stiffness = 240f)) }
    }
    Row(modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 10.dp)
        .drawBehind {
            if (lead.value.isNaN()) return@drawBehind
            val h = 4.dp.toPx(); val half = 9.dp.toPx()
            val left = minOf(lead.value, trail.value) - half
            val right = maxOf(lead.value, trail.value) + half
            drawRoundRect(tone.accent, Offset(left, size.height - h - 4.dp.toPx()), Size(right - left, h), CornerRadius(h / 2))
        }) {
        options.forEachIndexed { i, option ->
            val isSelected = option == selected
            val interaction = remember { MutableInteractionSource() }
            val textColor by animateColorAsState(if (isSelected) tone.ink else tone.mute,
                tween(if (motionEnabled) 200 else 0), label = "searchTabInk")
            Text(label(option), style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), maxLines = 1,
                color = textColor,
                modifier = Modifier
                    .onPlaced { centres[i] = it.positionInParent().x + it.size.width / 2f }
                    .tactilePress(interaction, pressedScale = 0.94f)
                    .clip(EchoShapes.Pill)
                    .selectable(
                        selected = isSelected,
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Tab
                    ) { onSelect(option) }
                    .testTag(tag(option)).heightIn(min = 48.dp).padding(horizontal = 12.dp, vertical = 12.dp))
        }
    }
}

@Composable
internal fun NcmSearchResults(state: PlayerUiState, actions: PlayerActions, modifier: Modifier = Modifier) {
    val search = state.ncmSearch
    val motionEnabled = rememberMotionEnabled()
    val phase = when {
        state.streaming.access in setOf(StreamingAccess.NOT_INSTALLED, StreamingAccess.DISABLED) -> "access"
        search.category == NcmSearchCategory.PLAYLISTS && state.streaming.access != StreamingAccess.READY -> "login"
        search.query.isBlank() -> "blank"
        search.loading -> "loading"
        search.error != null -> "error"
        search.searched && search.count == 0 -> "empty"
        else -> "results"
    }
    AnimatedContent(
        targetState = search.category to phase,
        modifier = modifier.fillMaxSize(),
        transitionSpec = {
            if (initialState.first != targetState.first) {
                val dir = targetState.first.ordinal.compareTo(initialState.first.ordinal)
                TwilightMotion.directionalTabTransition(dir, motionEnabled)
            } else {
                TwilightMotion.stateFadeTransition(motionEnabled)
            }
        },
        label = "ncmSearchResultsBody"
    ) { (targetCategory, targetPhase) ->
        val listState = rememberLazyListState()
        LaunchedEffect(search.query, targetCategory, search.offset) { listState.scrollToItem(0) }
        LazyColumn(Modifier.fillMaxSize().testTag("ncmSearchResults"), state = listState,
            contentPadding = PaddingValues(bottom = LocalDockInset.current + 16.dp)) {
            when (targetPhase) {
                "access" -> item {
                    EmptyState("在网易云发现音乐", "接入音源，搜索歌曲、专辑、歌手和歌单。", TwilightIcons.Search,
                        actionLabel = if (state.streaming.access == StreamingAccess.DISABLED) "启用网易云" else "接入网易云",
                        onAction = actions.streaming.account)
                }
                "login" -> item {
                    EmptyState("搜索网易云歌单", "登录账号，找到你想听的歌单。", TwilightIcons.Queue,
                        actionLabel = "登录网易云", onAction = actions.streaming.account)
                }
                "blank" -> item {
                    EmptyState("想听什么？", "输入歌名、歌手、专辑或歌单名称。", TwilightIcons.Search)
                }
                "loading" -> item { LoadingContent("正在搜索网易云") }
                "error" -> item {
                    EmptyState("搜索遇到问题", search.error.orEmpty(), TwilightIcons.Search,
                        actionLabel = "重试", onAction = actions.retrySearch)
                }
                "empty" -> item {
                    EmptyState("换个关键词试试", "试试歌名、歌手全名，或切换搜索分类。", TwilightIcons.Search)
                }
                else -> {
                    itemsIndexed(search.tracks, key = { index, track -> "$index-${track.id}" }) { index, track ->
                        val current = state.currentTrack?.id == track.id
                        val tone = LocalEchoTone.current
                        Row(Modifier.fillMaxWidth()
                            .songRowClickable(
                                track = track,
                                enabled = track.unavailableReason == null,
                                onClick = { actions.streaming.play(search.tracks, track) }
                            )
                            .testTag("ncm-search-track-$index").padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            TrackArt(track, Modifier.size(52.dp).clip(EchoShapes.CoverSmall), ContentScale.Crop)
                            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                Text(track.title, style = EchoType.RowTitle, maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = if (current) tone.accent else tone.ink)
                                Text(track.unavailableReason ?: listOf(track.artist, track.album).filter { it.isNotBlank() }.joinToString(" · "),
                                    Modifier.padding(top = 2.dp), style = EchoType.Support, color = tone.mute,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (current) PlayingBars(state.isPlaying, tone.accent,
                                Modifier.size(16.dp).semantics { contentDescription = "正在播放" })
                        }
                    }
                    itemsIndexed(search.collections, key = { index, item -> "$index-${item.kind}-${item.id}" }) { _, item ->
                        val tone = LocalEchoTone.current
                        Row(Modifier.fillMaxWidth()
                            .clickable(role = Role.Button) { actions.streaming.collection(item) }
                            .testTag("ncm-search-${item.kind}-${item.id}").padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            StreamingArtwork(item, Modifier.size(60.dp).clip(if (item.kind == "artist") CircleShape else EchoShapes.Cover))
                            Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                                Text(item.title, style = EchoType.RowTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                val subtitle = listOf(item.subtitle.takeIf { it.isNotBlank() },
                                    item.count.takeIf { it > 0 }?.let { "$it 首歌曲" }).filterNotNull().joinToString(" · ")
                                if (subtitle.isNotBlank()) Text(subtitle, Modifier.padding(top = 2.dp), style = EchoType.Support,
                                    color = tone.mute, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                            ForwardChevron(tone.mute)
                        }
                    }
                }
            }
            if (targetPhase == "results" && search.searched && (search.offset > 0 || search.hasNext)) item {
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 16.dp).testTag("ncmSearchPagination"),
                    verticalAlignment = Alignment.CenterVertically) {
                    EchoTextButton(onClick = { actions.searchPage((search.offset - NCM_SEARCH_PAGE_SIZE).coerceAtLeast(0)) },
                        enabled = search.offset > 0) { Text("上一页", style = MaterialTheme.typography.bodyLarge) }
                    Text("第 ${search.offset / NCM_SEARCH_PAGE_SIZE + 1} 页", Modifier.weight(1f),
                        textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyLarge)
                    EchoTextButton(onClick = { actions.searchPage(search.offset + NCM_SEARCH_PAGE_SIZE) },
                        enabled = search.hasNext) { Text("下一页", style = MaterialTheme.typography.bodyLarge) }
                }
            }
        }
    }
}
