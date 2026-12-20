package com.twilightecho.android.feature.player

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.ui.components.EchoBurst
import com.twilightecho.android.ui.components.EchoEase
import com.twilightecho.android.ui.components.EchoShapes
import com.twilightecho.android.ui.components.EchoSpring
import com.twilightecho.android.ui.components.PlayPauseMark
import com.twilightecho.android.ui.components.QuietIconButton
import com.twilightecho.android.ui.components.TwilightIcons
import com.twilightecho.android.ui.components.TwilightMotion
import com.twilightecho.android.ui.components.rememberMotionEnabled
import com.twilightecho.android.ui.components.tactilePress
import com.twilightecho.android.ui.theme.Echo
import com.twilightecho.android.ui.theme.LocalContentSurfaceOpacity
import com.twilightecho.android.ui.theme.LocalEchoTone
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The foot of the app, floating over the paper: the mini player as a card in the record's own deep
 * colour, and beneath it a pill of tabs where the current one opens into a labelled accent pill and
 * the others close to their icons.
 */
@Composable
internal fun FloatingDock(state: PlayerUiState, active: MainDestinationTab, actions: PlayerActions, modifier: Modifier,
    select: (MainDestinationTab) -> Unit) {
    val motion = rememberMotionEnabled()
    var lastTrack by remember { mutableStateOf(state.currentTrack) }
    if (state.currentTrack != null) lastTrack = state.currentTrack
    Column(modifier.fillMaxWidth().navigationBarsPadding().padding(start = 12.dp, end = 12.dp, top = 2.dp, bottom = 4.dp)) {
        AnimatedVisibility(
            visible = state.currentTrack != null,
            enter = if (!motion) EnterTransition.None else
                expandVertically(spring(dampingRatio = 0.86f, stiffness = 420f), expandFrom = Alignment.Bottom) +
                    slideInVertically(spring(dampingRatio = 0.8f, stiffness = 380f)) { it / 2 } + fadeIn(tween(220)),
            exit = if (!motion) ExitTransition.None else
                shrinkVertically(tween(220, easing = TwilightMotion.EmphasizedAccelerate), shrinkTowards = Alignment.Bottom) +
                    fadeOut(tween(160))
        ) {
            val displayTrack = state.currentTrack ?: lastTrack
            if (displayTrack != null) MiniPlayer(displayTrack, state, actions, Modifier.padding(bottom = 6.dp))
        }
        val tabs = MainDestinationTab.entries.filter {
            (it != MainDestinationTab.HOME || state.homeAvailable == true) &&
                (it != MainDestinationTab.ZONES || zonesTabAvailable(state.operatingMode))
        }
        DockTabs(tabs, active, select)
    }
}

/** The tab pill. The current tab's share of the width and its accent pill grow on one spring. */
@Composable
private fun DockTabs(tabs: List<MainDestinationTab>, active: MainDestinationTab, select: (MainDestinationTab) -> Unit) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val opacity = LocalContentSurfaceOpacity.current
    val colors = MaterialTheme.colorScheme
    val bar = (if (tone.dark) colors.surfaceContainerHigh else colors.surfaceContainerLowest)
        .copy(alpha = opacity.coerceIn(0.55f, 1f))
    Row(Modifier.fillMaxWidth().height(56.dp).clip(EchoShapes.Pill).background(bar).padding(4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        tabs.forEach { tab ->
            val selected = active == tab
            val k by animateFloatAsState(if (selected) 1f else 0f,
                if (motion) spring(dampingRatio = 0.78f, stiffness = 420f) else snap(), label = "dockTab")
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val press by animateFloatAsState(if (pressed) 0.86f else 1f,
                if (motion) spring(dampingRatio = 0.5f, stiffness = 700f) else snap(), label = "dockPress")
            val icon = when (tab) {
                MainDestinationTab.HOME -> if (selected) TwilightIcons.HomeFilled else TwilightIcons.Home
                MainDestinationTab.LIBRARY -> if (selected) TwilightIcons.LibraryFilled else TwilightIcons.Library
                MainDestinationTab.SEARCH -> if (selected) TwilightIcons.SearchFilled else TwilightIcons.Search
                MainDestinationTab.ZONES -> if (selected) TwilightIcons.SpeakerFilled else TwilightIcons.Speaker
                MainDestinationTab.SETTINGS -> if (selected) TwilightIcons.SettingsFilled else TwilightIcons.Settings
            }
            val shown = k.coerceIn(0f, 1f)
            val ink = lerp(tone.mute, tone.onAccent, shown)
            Box(Modifier.weight(1f + 1.35f * k.coerceAtLeast(0f)).fillMaxHeight()
                .selectable(selected = selected, interactionSource = interaction, indication = null, role = Role.Tab) { select(tab) }
                .testTag("nav-${tab.name}").semantics { contentDescription = tab.label }
                .clipToBounds(),
                contentAlignment = Alignment.Center) {
                Box(Modifier.fillMaxSize().graphicsLayer {
                    alpha = shown
                    scaleX = 0.6f + 0.4f * k; scaleY = 0.8f + 0.2f * k
                }.clip(EchoShapes.Pill).background(tone.accent))
                Row(Modifier.graphicsLayer { scaleX = press; scaleY = press }, verticalAlignment = Alignment.CenterVertically) {
                    Icon(icon, null, Modifier.size(22.dp), tint = ink)
                    // The label unrolls from the icon as the tab opens, and rolls back into it as it closes.
                    if (shown > 0.01f) Text(tab.label,
                        Modifier.clearAndSetSemantics { }
                            .layout { measurable, constraints ->
                                val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = Constraints.Infinity))
                                val gap = 7.dp.roundToPx()
                                val width = ((placeable.width + gap) * shown).roundToInt()
                                    .coerceAtMost(if (constraints.hasBoundedWidth) constraints.maxWidth else Int.MAX_VALUE)
                                layout(width, placeable.height) { placeable.placeRelative(gap, 0) }
                            }
                            .graphicsLayer { alpha = shown * shown },
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = ink,
                        maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

/**
 * The mini player: a card in the cover's deep colour. A ring round the play mark runs with the song;
 * swipe the card sideways to change song, or up to open the player.
 */
@Composable
internal fun MiniPlayer(track: CoreTrackView, state: PlayerUiState, actions: PlayerActions, modifier: Modifier = Modifier) {
    val tone = LocalEchoTone.current
    val field = tone.field
    val motion = rememberMotionEnabled()
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val playing = state.playbackButtonPlaying
    val opacity = LocalContentSurfaceOpacity.current
    var dragX by remember { mutableFloatStateOf(0f) }
    var settle by remember { mutableStateOf<Job?>(null) }
    val currentActions by rememberUpdatedState(actions)
    val swipe = with(density) { 56.dp.toPx() }
    val lift = with(density) { 22.dp.toPx() }
    fun release() {
        settle = scope.launch {
            animate(dragX, 0f, animationSpec = spring(dampingRatio = 0.7f, stiffness = 420f)) { v, _ -> dragX = v }
        }
    }
    Box(modifier.fillMaxWidth().height(62.dp)
        .tactilePress(interaction, pressedScale = 0.975f)
        .clip(EchoShapes.Card)
        .background(field.bg.copy(alpha = opacity))
        .clickable(interactionSource = interaction, indication = null, role = Role.Button) { actions.setPlayerOpen(true) }
        .pointerInput(Unit) {
            var total = Offset.Zero
            detectDragGestures(
                onDragStart = { total = Offset.Zero; settle?.cancel() },
                onDragCancel = { release() },
                onDragEnd = {
                    val sideways = abs(total.x) > abs(total.y)
                    when {
                        sideways && total.x <= -swipe -> { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); currentActions.next() }
                        sideways && total.x >= swipe -> { haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove); currentActions.previous() }
                        !sideways && total.y <= -lift -> currentActions.setPlayerOpen(true)
                    }
                    release()
                },
                onDrag = { change, amount ->
                    change.consume()
                    total += amount
                    // The words follow the finger with some reluctance, so the card feels held rather than loose.
                    if (abs(total.x) > abs(total.y)) dragX = total.x * 0.42f
                }
            )
        }
        .testTag("miniPlayer")) {
        Row(Modifier.fillMaxSize().padding(start = 9.dp, end = 4.dp)
            .graphicsLayer {
                translationX = dragX
                alpha = 1f - (abs(dragX) / (size.width * 0.5f)).coerceIn(0f, 0.6f)
            },
            verticalAlignment = Alignment.CenterVertically) {
            androidx.compose.animation.Crossfade(targetState = track, animationSpec = tween(if (motion) 320 else 0), label = "miniArt") { t ->
                TrackArt(t, Modifier.size(48.dp).clip(EchoShapes.CoverSmall), ContentScale.Crop)
            }
            AnimatedContent(
                targetState = track,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp),
                contentKey = { it.id },
                transitionSpec = {
                    if (!motion) EnterTransition.None togetherWith ExitTransition.None
                    else ((slideInVertically(tween(460, easing = EchoEase.Expo)) { it / 2 } + fadeIn(tween(240))) togetherWith
                        (slideOutVertically(tween(200, easing = TwilightMotion.EmphasizedAccelerate)) { -it / 2 } + fadeOut(tween(150)))) using
                        SizeTransform(clip = false)
                },
                label = "miniMeta"
            ) { t ->
                Column(Modifier.fillMaxWidth()) {
                    Text(t.title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold), maxLines = 1,
                        overflow = TextOverflow.Ellipsis, color = field.text)
                    Text(t.artist.ifBlank { "未知艺术家" }, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = field.soft)
                }
            }
            MiniPlayButton(playing, state.durationSeconds, field.text, field.faint, actions.togglePlayback)
            QuietIconButton(TwilightIcons.SkipNext, "下一首", actions.next, tint = field.text)
        }
    }
}

/** The mini player's play mark inside a ring that fills with the song. */
@Composable
private fun MiniPlayButton(playing: Boolean, duration: Double, ink: Color, track: Color, onClick: () -> Unit) {
    val motion = rememberMotionEnabled()
    val progress = LocalPlayerProgress.current
    val interaction = remember { MutableInteractionSource() }
    val pause by animateFloatAsState(if (playing) 1f else 0f, tween(if (motion) 420 else 0, easing = LinearEasing), label = "miniMorph")
    EchoBurst(playing, ink, Modifier.size(48.dp), reach = 0.4f) {
        Box(Modifier.fillMaxSize().tactilePress(interaction, 0.86f).clip(CircleShape)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (playing) "暂停" else "播放" },
            contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(38.dp).testTag("miniPlayerProgress")) {
                val w = 2.4.dp.toPx(); val inset = w / 2
                val arc = Size(size.width - w, size.height - w)
                drawArc(track, 0f, 360f, false, Offset(inset, inset), arc, style = Stroke(w))
                val fraction = if (duration > 0) (progress.positionSeconds.value / duration).toFloat().coerceIn(0f, 1f) else 0f
                if (fraction > 0f) drawArc(ink, -90f, 360f * fraction, false, Offset(inset, inset), arc,
                    style = Stroke(w, cap = StrokeCap.Round))
            }
            PlayPauseMark(ink, pause, Modifier.size(15.dp).offset(x = 1.dp * (1f - pause)))
        }
    }
}

/**
 * A disc with the folding play mark. Under the finger the disc gives; on each change an echo leaves
 * its edge. [container] defaults to the accent.
 */
@Composable
internal fun EchoPlayButton(playing: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    markSize: Dp = 22.dp, testTag: String? = null, container: Color? = null, content: Color? = null,
    playLabel: String = "播放", pauseLabel: String = "暂停") {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fill = container ?: tone.accent
    val mark = content ?: Echo.on(fill)
    val pause by animateFloatAsState(if (playing) 1f else 0f, tween(if (motion) 420 else 0, easing = LinearEasing), label = "playMorph")
    val scale by animateFloatAsState(if (pressed) 0.88f else 1f,
        if (motion) spring(dampingRatio = 0.5f, stiffness = 650f) else snap(), label = "playPress")
    EchoBurst(playing, fill, modifier) {
        Box(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale }.clip(CircleShape).background(fill)
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            .semantics { contentDescription = if (playing) pauseLabel else playLabel }
            .then(if (testTag != null) Modifier.testTag(testTag) else Modifier),
            contentAlignment = Alignment.Center) {
            PlayPauseMark(mark, pause, Modifier.size(markSize).offset(x = markSize * 0.04f * (1f - pause)))
        }
    }
}

/** The page fades out over its last few dips above the dock, so lists end softly instead of at a hard edge. */
internal fun Modifier.fadeBottomEdge(height: Dp, enabled: Boolean = true): Modifier = if (!enabled) this else
    this.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithContent {
            drawContent()
            val h = height.toPx().coerceAtMost(size.height)
            if (h > 0f) drawRect(Brush.verticalGradient(0f to Color.Black, 1f to Color.Transparent,
                startY = size.height - h, endY = size.height), topLeft = Offset(0f, size.height - h),
                size = Size(size.width, h), blendMode = BlendMode.DstIn)
        }
