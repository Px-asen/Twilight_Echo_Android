package com.twilightecho.android.feature.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.ui.components.ArtworkImage
import com.twilightecho.android.ui.components.EchoEase
import com.twilightecho.android.ui.components.EchoShapes
import com.twilightecho.android.ui.components.EchoType
import com.twilightecho.android.ui.components.QuietIconButton
import com.twilightecho.android.ui.components.TwilightIcons
import com.twilightecho.android.ui.components.echoRise
import com.twilightecho.android.ui.components.rememberMotionEnabled
import com.twilightecho.android.ui.components.tactilePress
import com.twilightecho.android.ui.theme.LocalEchoTone
import java.time.LocalDate

private val Weekdays = listOf("周一", "周二", "周三", "周四", "周五", "周六", "周日")

/** The greeting, set as the page's title, with today's date in a quiet line beneath. */
@Composable
internal fun EchoGreeting(greeting: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    val tone = LocalEchoTone.current
    val today = remember { LocalDate.now() }
    Row(modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(greeting, Modifier.echoRise(0, 14.dp), style = EchoType.PageTitle)
            Text("${today.monthValue}月${today.dayOfMonth}日 ${Weekdays[today.dayOfWeek.value - 1]}",
                Modifier.padding(top = 2.dp).echoRise(1, 14.dp),
                style = EchoType.Support.copy(fontWeight = FontWeight.Medium), color = tone.mute)
        }
        trailing()
    }
}

/**
 * The home stage: the cover itself, filling the card edge to edge. The words and controls rest on the
 * cover's own deep colour, which rises out of the lower edge. While the song plays the picture leans in
 * a little; pausing lets it settle back. With nothing playing yet the card invites a first song.
 */
@Composable
internal fun EchoHomeStage(state: PlayerUiState, actions: PlayerActions, modifier: Modifier = Modifier) {
    val track = state.currentTrack
    val field = LocalEchoTone.current.field
    val motion = rememberMotionEnabled()
    val playing = track != null && state.playbackButtonPlaying
    val interaction = remember { MutableInteractionSource() }
    val bg by animateColorAsState(field.bg, tween(900), label = "stageBg")
    BoxWithConstraints(modifier.fillMaxWidth().echoRise(1, 22.dp).tactilePress(interaction, 0.98f)
        .clip(EchoShapes.CardLarge).background(bg)
        .clickable(interaction, indication = null, role = Role.Button) {
            if (track != null) actions.setPlayerOpen(true) else actions.selectTab(MainDestinationTab.LIBRARY)
        }
        .testTag("echoStage")) {
        if (track == null) {
            StageInvite(actions)
            return@BoxWithConstraints
        }
        // Nearly square, so a cover keeps almost all of its picture; capped where the window is wide.
        val height = (maxWidth / 1.16f).coerceAtMost(320.dp)
        val lean = animateFloatAsState(if (playing) 1.05f else 1f,
            if (motion) tween(1400, easing = EchoEase.Expo) else snap(), label = "stageLean")
        StageCover(track, Modifier.matchParentSize().graphicsLayer { scaleX = lean.value; scaleY = lean.value })
        Box(Modifier.matchParentSize().drawBehind {
            drawRect(Brush.verticalGradient(0.28f to bg.copy(alpha = 0f), 0.52f to bg.copy(alpha = 0.5f),
                0.74f to bg.copy(alpha = 0.9f), 1f to bg))
        })
        Box(Modifier.fillMaxWidth().heightIn(min = height), contentAlignment = Alignment.BottomStart) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 14.dp, top = 20.dp, bottom = 16.dp),
                verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f).padding(end = 10.dp)) {
                    StageState(playing, field.text, field.text)
                    StageWords(track, field.text, field.text.copy(alpha = 0.8f), Modifier.padding(top = 6.dp))
                }
                // Labelled apart from the mini player's own controls, which stay "播放"/"暂停"/"下一首".
                EchoPlayButton(state.playbackButtonPlaying, actions.togglePlayback, Modifier.size(52.dp), markSize = 19.dp,
                    testTag = "stagePlayPause", container = field.text, content = field.bg,
                    playLabel = "继续播放这首歌", pauseLabel = "暂停这首歌")
                QuietIconButton(TwilightIcons.SkipNext, "跳到下一首", actions.next, Modifier.padding(start = 2.dp), tint = field.text)
            }
        }
    }
}

/** The cover, crossfading when the song changes. A song without one gets a plain wash of the page's colours. */
@Composable
private fun StageCover(track: CoreTrackView, modifier: Modifier) {
    val tone = LocalEchoTone.current
    val artwork = rememberPlayerArtwork(track)
    Crossfade(artwork.takeIf { it.isRealEmbeddedArt }, modifier, tween(600), label = "stageCover") { art ->
        if (art != null) ArtworkImage(art, Modifier.fillMaxSize(), ContentScale.Crop)
        else Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(tone.a, tone.b))), contentAlignment = Alignment.TopEnd) {
            Icon(TwilightIcons.MusicNote, null, Modifier.padding(20.dp).size(88.dp), tint = tone.field.text.copy(alpha = 0.28f))
        }
    }
}
/** Playing or paused, in words beside the dancing bars. */
@Composable
private fun StageState(playing: Boolean, soft: Color, ink: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        PlayingBars(playing, ink, Modifier.size(12.dp))
        AnimatedContent(if (playing) "正在播放" else "已暂停", transitionSpec = {
            (fadeIn(tween(240)) + slideInVertically(tween(360, easing = EchoEase.Expo)) { it / 2 }) togetherWith fadeOut(tween(120))
        }, label = "stageState") {
            Text(it, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = soft)
        }
    }
}

/** Title and artist, rising in when the record changes. */
@Composable
private fun StageWords(track: CoreTrackView, ink: Color, soft: Color, modifier: Modifier) {
    val motion = rememberMotionEnabled()
    AnimatedContent(track, modifier.fillMaxWidth(), contentKey = { it.id }, transitionSpec = {
        if (!motion) EnterTransition.None togetherWith ExitTransition.None
        else (slideInVertically(tween(560, easing = EchoEase.Expo)) { it / 3 } + fadeIn(tween(300))) togetherWith
            (slideOutVertically(tween(200)) { -it / 4 } + fadeOut(tween(160))) using SizeTransform(clip = false)
    }, label = "stageWords") { t ->
        Column(Modifier.fillMaxWidth()) {
            Text(t.title, style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 27.sp,
                fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp), color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(listOf(t.artist.ifBlank { "未知艺术家" }, t.album).filter { it.isNotBlank() }.joinToString(" · "),
                Modifier.padding(top = 3.dp), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Stage copy when there is nothing to feature yet. */
@Composable
private fun StageInvite(actions: PlayerActions) {
    val field = LocalEchoTone.current.field
    Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text("从一首歌开始", style = MaterialTheme.typography.headlineSmall.copy(fontSize = 22.sp, lineHeight = 27.sp,
            fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp), color = field.text)
        Text("播放任意一首，它的颜色会铺满整个应用。", style = MaterialTheme.typography.bodyMedium, color = field.soft)
        val interaction = remember { MutableInteractionSource() }
        Text("去音乐库", Modifier.padding(top = 8.dp).tactilePress(interaction, 0.95f).clip(EchoShapes.Pill)
            .background(field.text).clickable(interaction, indication = null, role = Role.Button) { actions.selectTab(MainDestinationTab.LIBRARY) }
            .padding(horizontal = 18.dp, vertical = 10.dp),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = field.bg)
    }
}
