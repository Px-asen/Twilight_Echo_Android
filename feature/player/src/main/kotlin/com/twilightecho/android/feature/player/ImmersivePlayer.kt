@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class, androidx.compose.foundation.ExperimentalFoundationApi::class)

package com.twilightecho.android.feature.player

import android.content.res.Configuration
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.composed
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import kotlinx.coroutines.delay
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.luminance
import com.twilightecho.android.ui.theme.TwilightNumericStyles
import com.twilightecho.android.ui.theme.tnum
import kotlinx.coroutines.launch
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.twilightecho.android.coreclient.CoreOperatingMode
import com.twilightecho.android.coreclient.PlayMode
import com.twilightecho.android.coreclient.LyricsPreferences
import com.twilightecho.android.plugins.isQqTrack
import com.twilightecho.android.ui.components.*
import com.twilightecho.android.ui.theme.LocalTwilightAccents
import com.twilightecho.android.ui.theme.Monet
import com.twilightecho.android.ui.theme.TwilightTokens
import kotlin.math.abs

/** Cover backgrounds use near-white ink; user images and solid canvases inherit their configured contrast. */
@Composable
private fun PlayerStageTheme(content: @Composable () -> Unit) {
    if (!LocalBackgroundVisuals.current.useCover) {
        content()
        return
    }
    val seed = LocalTwilightAccents.current.seed
    val stage = remember(seed) { Monet.tone(Monet.hueChroma(seed).first, 6.0, 97.0) }
    MaterialTheme(colorScheme = MaterialTheme.colorScheme.copy(onSurface = stage,
        onSurfaceVariant = stage.copy(alpha = 0.72f), onBackground = stage), content = content)
}

@Composable
internal fun ImmersiveNowPlayingScreen(state: PlayerUiState, actions: PlayerActions,
    lyricsViewport: LyricsViewportState, openAudio: () -> Unit) = PlayerStageTheme {
    val track = state.currentTrack ?: return@PlayerStageTheme
    val artwork = rememberPlayerArtwork(track)
    var moreOpen by rememberSaveable { mutableStateOf(false) }
    val motionEnabled = rememberLyricsMotionEnabled()
    val playerActions = actions.copy(seek = {
        lyricsViewport.follow.resume()
        actions.seek(it)
    })
    // Full immersion: only the lyrics remain. A tap on the stage or a few idle seconds while playing enter it; any tap leaves.
    val hasLyrics = lyricsSceneIdentity(state).lyrics?.lines?.isNotEmpty() == true
    var immersiveRequested by rememberSaveable { mutableStateOf(false) }
    val immersive = immersiveRequested && state.isLyricsMode && hasLyrics
    if (immersive && state.isImmersivePlayerOpen) {
        val view = LocalView.current
        DisposableEffect(view) {
            val wasKeepingScreenOn = view.keepScreenOn
            view.keepScreenOn = true
            onDispose { view.keepScreenOn = wasKeepingScreenOn }
        }
    }
    var touches by remember { mutableIntStateOf(0) }
    val accessibility = LocalContext.current.getSystemService(AccessibilityManager::class.java)
    LaunchedEffect(state.isLyricsMode, immersive, touches, state.isPlaying, hasLyrics, moreOpen, state.isQueueDrawerOpen, state.sleepTimerOpen) {
        if (!state.isLyricsMode) { immersiveRequested = false; return@LaunchedEffect }
        // Controls never vanish under a screen reader, where they cannot be found by sight again.
        if (immersive || !state.isPlaying || !hasLyrics || moreOpen || state.isQueueDrawerOpen || state.sleepTimerOpen ||
            accessibility?.isTouchExplorationEnabled == true) return@LaunchedEffect
        delay(LyricsMotionSpec.IdleImmersiveMillis)
        immersiveRequested = true
    }
    BackHandler(enabled = immersive) { immersiveRequested = false }
    val stageTap: (Boolean) -> Unit = { onLine -> if (immersive) immersiveRequested = false else if (!onLine) immersiveRequested = true }
    val chromeEnter = fadeIn(tween(if (motionEnabled) 320 else 0)) + expandVertically(tween(if (motionEnabled) 420 else 0))
    val chromeExit = fadeOut(tween(if (motionEnabled) 220 else 0)) + shrinkVertically(tween(if (motionEnabled) 420 else 0))
    // The lyrics page shows the colour field bare; the cover page keeps a light scrim for its text.
    val dim by animateFloatAsState(if (state.isLyricsMode) 0f else 0.26f,
        tween(if (motionEnabled) 420 else 0), label = "stageDim")
    CompositionLocalProvider(LocalTrackTitle provides track.title) {
    Surface(Modifier.fillMaxSize().testTag("immersivePlayer"), color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface) {
        Box(Modifier.pointerInput(Unit) {
            awaitEachGesture { awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial); touches++ }
        }) {
            // One continuous living background across cover and lyrics, so switching never cuts the colour.
            if (!LocalBackgroundVisuals.current.useCover) CustomBackgroundBackdrop(Modifier.fillMaxSize())
            else if (!artwork.isRealEmbeddedArt) PrintFieldBackdrop(Modifier.fillMaxSize()
                .testTag(if (state.isLyricsMode) "lyricsBlurredBackdrop" else "immersiveCoverBackdrop"))
            else FlowingCoverBackdrop(artwork, Modifier.fillMaxSize()
                .testTag(if (state.isLyricsMode) "lyricsBlurredBackdrop" else "immersiveCoverBackdrop"),
                motionEnabled && state.isPlaying && !lyricsViewport.list.isScrollInProgress, dim)
            Column(Modifier.fillMaxSize().appStatusBarPadding(state.preferences.appearance.immersiveMode).navigationBarsPadding()) {
                AnimatedVisibility(!immersive, enter = chromeEnter, exit = chromeExit) {
                    Column {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            PressableIcon(TwilightIcons.ChevronDown, "收起播放器", { actions.setPlayerOpen(false) }, iconSize = 26.dp)
                            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                                CoverLyricsSwitch(state.isLyricsMode, actions.setLyricsMode, motionEnabled)
                            }
                            PressableIcon(TwilightIcons.More, "更多播放操作", { moreOpen = true }, iconSize = 22.dp)
                        }
                    }
                }
                if (!immersive && state.sleepTimer.timer != null) {
                    // The running timer as a small frosted capsule under the switch.
                    val ink = MaterialTheme.colorScheme.onSurface
                    Row(Modifier.align(Alignment.CenterHorizontally).padding(top = 2.dp).heightIn(min = 36.dp)
                        .clip(EchoShapes.Pill).background(ink.copy(alpha = 0.13f))
                        .clickable(role = Role.Button) { actions.sleepTimerOpen(true) }
                        .padding(horizontal = 14.dp).testTag("playerSleepTimer"), verticalAlignment = Alignment.CenterVertically) {
                        Icon(TwilightIcons.Sleep, null, Modifier.size(15.dp), tint = ink.copy(alpha = 0.86f))
                        Spacer(Modifier.width(6.dp))
                        Text((if (state.operatingMode is CoreOperatingMode.RemoteDesktopCore) "此手机 · " else "") + sleepTimerLabel(state.sleepTimer.timer),
                            style = TwilightNumericStyles.Timer.copy(fontWeight = FontWeight.SemiBold), color = ink.copy(alpha = 0.9f))
                    }
                }
                AnimatedContent(
                    targetState = state.isLyricsMode,
                    modifier = Modifier.weight(1f).fillMaxWidth()
                        .coverLyricsSwipes(state.isLyricsMode, actions.setLyricsMode),
                    transitionSpec = {
                        if (!motionEnabled) {
                            EnterTransition.None togetherWith ExitTransition.None
                        } else if (targetState) {
                            (fadeIn(tween(240)) +
                                slideInVertically(tween(300, easing = TwilightMotion.EmphasizedDecelerate)) { (it * 0.045f).toInt() } +
                                scaleIn(tween(300, easing = TwilightMotion.EmphasizedDecelerate), initialScale = 0.96f)) togetherWith
                                (fadeOut(tween(170)) +
                                    scaleOut(tween(260, easing = TwilightMotion.EmphasizedAccelerate), targetScale = 0.94f)) using
                                SizeTransform(clip = false)
                        } else {
                            (fadeIn(tween(240)) +
                                scaleIn(tween(300, easing = TwilightMotion.EmphasizedDecelerate), initialScale = 0.94f)) togetherWith
                                (fadeOut(tween(170)) +
                                    slideOutVertically(tween(250, easing = TwilightMotion.EmphasizedAccelerate)) { (it * 0.045f).toInt() } +
                                    scaleOut(tween(250, easing = TwilightMotion.EmphasizedAccelerate), targetScale = 0.96f)) using
                                SizeTransform(clip = false)
                        }
                    },
                    label = "coverLyrics"
                ) { lyrics ->
                    if (lyrics) LyricsPlayerLayout(state, playerActions, lyricsViewport, artwork, motionEnabled,
                        immersive, stageTap, chromeEnter, chromeExit)
                    else CoverPlayerLayout(state, playerActions, artwork, motionEnabled)
                }
            }
        }
    }
    }
    if (state.isQueueDrawerOpen) QueueSheet(state, actions)
    var picking by remember { mutableStateOf(false) }
    if (picking) StreamingPlaylistPicker(state.streaming, listOf(track), actions.streaming) { picking = false }
    if (moreOpen) EchoSheet(onDismissRequest = { moreOpen = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        val sheetTone = com.twilightecho.android.ui.theme.LocalEchoTone.current
        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(bottom = 24.dp)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(60.dp).clip(EchoShapes.Cover)) {
                    if (artwork.isRealEmbeddedArt) ArtworkImage(artwork, Modifier.fillMaxSize(), androidx.compose.ui.layout.ContentScale.Crop)
                    else ArtworkComposition(track.title, Modifier.fillMaxSize())
                }
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(track.title, style = EchoType.CardTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(trackByline(track), Modifier.padding(top = 3.dp), style = EchoType.Support, color = sheetTone.mute,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            EchoDivider(Modifier.padding(horizontal = 24.dp, vertical = 10.dp))
            PlayerBrightnessControl(state.preferences.appearance, actions)
            if (track.ncmSongId != null && state.streaming.access == StreamingAccess.READY)
                SheetAction(TwilightIcons.Plus, "加入歌单", swatchIndex = EchoSwatch.Rose) { moreOpen = false; picking = true }
            SheetAction(TwilightIcons.Sleep, "睡眠与定时", sleepTimerLabel(state.sleepTimer.timer), EchoSwatch.Indigo) {
                moreOpen = false; actions.sleepTimerOpen(true)
            }
            SheetAction(TwilightIcons.Equalizer, "音频详情与 DSP", swatchIndex = EchoSwatch.Teal) { moreOpen = false; openAudio() }
            if (state.operatingMode is CoreOperatingMode.StandaloneLocal) {
                SheetAction(TwilightIcons.Bookmark, "添加当前位置书签", formatDurationSeconds(LocalPlayerProgress.current.positionSeconds.value),
                    EchoSwatch.Amber) {
                    actions.addBookmark(); moreOpen = false
                }
                SheetAction(TwilightIcons.Library, "导入 LRC 歌词", swatchIndex = EchoSwatch.Violet) { moreOpen = false; actions.importLyrics() }
            }
            if (state.currentTrackBookmarks.isNotEmpty()) {
                Text("书签", Modifier.padding(start = 24.dp, top = 20.dp, bottom = 4.dp),
                    style = EchoType.Section.copy(fontSize = 17.sp), color = sheetTone.ink)
                state.currentTrackBookmarks.forEach { bookmark ->
                    Row(Modifier.fillMaxWidth().clickable {
                        playerActions.seek(bookmark.positionSec); moreOpen = false
                    }.padding(start = 24.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(formatDurationSeconds(bookmark.positionSec), Modifier.width(56.dp),
                            style = TwilightNumericStyles.Metric, color = sheetTone.accent)
                        Text(bookmark.label, Modifier.weight(1f).padding(vertical = 14.dp),
                            style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        QuietIconButton(TwilightIcons.Close, "删除书签 ${bookmark.label}", { actions.removeBookmark(bookmark.id) },
                            tint = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}

/** Horizontal page swipes yield to child controls (notably seeking) and vertical lyric browsing. */
private fun Modifier.coverLyricsSwipes(lyricsMode: Boolean, select: (Boolean) -> Unit): Modifier = composed {
    val currentMode by rememberUpdatedState(lyricsMode)
    val onSelect by rememberUpdatedState(select)
    val minimumDistance = with(LocalDensity.current) { 56.dp.toPx() }
    pointerInput(minimumDistance) {
        var travel = Offset.Zero
        detectHorizontalDragGestures(
            onDragStart = { travel = Offset.Zero },
            onDragCancel = { travel = Offset.Zero },
            onDragEnd = {
                if (abs(travel.x) >= maxOf(minimumDistance, size.width * 0.18f) && abs(travel.x) > abs(travel.y)) {
                    val lyrics = travel.x < 0f
                    if (lyrics != currentMode) onSelect(lyrics)
                }
            }
        ) { change, distance ->
            travel += Offset(distance, change.position.y - change.previousPosition.y)
        }
    }
}

/**
 * The colour that reads on a disc of [disc]: the cover's own deep colour on a light disc, so the
 * marks look cut from the backdrop, and white on a dark one.
 */
@Composable
private fun playerMarkColor(disc: Color): Color {
    if (disc.luminance() < 0.5f) return Color.White
    val deep = com.twilightecho.android.ui.theme.LocalEchoTone.current.field.bg
    return if (deep.luminance() < 0.22f) deep else Color(0xFF15161A)
}

/**
 * Cover and lyrics as one frosted capsule. A white thumb sits behind the current word and runs to the
 * other on two springs, its leading edge first, so it stretches on the way and settles round; the words
 * change colour as it passes under them.
 */
@Composable
private fun CoverLyricsSwitch(lyricsMode: Boolean, select: (Boolean) -> Unit, motionEnabled: Boolean) {
    val ink = MaterialTheme.colorScheme.onSurface
    val mark = playerMarkColor(ink)
    val target = if (lyricsMode) 1f else 0f
    val lead by animateFloatAsState(target, if (motionEnabled) spring(dampingRatio = 0.72f, stiffness = 760f) else snap(), label = "switchLead")
    val trail by animateFloatAsState(target, if (motionEnabled) spring(dampingRatio = 0.86f, stiffness = 280f) else snap(), label = "switchTrail")
    val segment = 68.dp
    Row(Modifier.padding(vertical = 4.dp).height(40.dp).clip(EchoShapes.Pill).background(ink.copy(alpha = 0.16f))
        .drawBehind {
            val seg = segment.toPx(); val inset = 3.dp.toPx()
            val left = seg * minOf(lead, trail) + inset
            val right = seg * (maxOf(lead, trail) + 1f) - inset
            val h = size.height - inset * 2
            drawRoundRect(ink, Offset(left, inset), Size(right - left, h), CornerRadius(h / 2))
        }) {
        listOf(false, true).forEach { lyrics ->
            // How far the thumb sits under this word, 0 to 1.
            val under = (if (lyrics) lead else 1f - lead).coerceIn(0f, 1f)
            Box(Modifier.width(segment).fillMaxHeight().clip(EchoShapes.Pill)
                .selectable(selected = lyricsMode == lyrics, role = Role.Tab) { select(lyrics) },
                contentAlignment = Alignment.Center) {
                Text(if (lyrics) "歌词" else "封面", style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                    color = androidx.compose.ui.graphics.lerp(ink.copy(alpha = 0.78f), mark, under), maxLines = 1)
            }
        }
    }
}

/** Source specifications between the times, with a separate routing line when a desktop is involved. */
@Composable
private fun PlaybackNote(state: PlayerUiState, modifier: Modifier = Modifier) {
    val remote = state.operatingMode as? CoreOperatingMode.RemoteDesktopCore
    val streamed = state.currentTrack?.id?.startsWith(com.twilightecho.android.coreclient.DesktopMediaReference.PREFIX) == true
    val note = when {
        remote != null && !remote.connected -> "电脑未连接"
        remote != null -> "在 ${remote.hostLabel} 上播放"
        streamed -> "来自电脑"
        else -> null
    }
    val warn = remote != null && !remote.connected
    val ink = MaterialTheme.colorScheme.onSurface
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(3.dp)) {
        // The source's resolution as a small frosted badge, set in tabular figures.
        sourceQualityLabel(state)?.let { quality ->
            Text(quality, Modifier.clip(EchoShapes.Pill).background(ink.copy(alpha = 0.13f))
                .padding(horizontal = 9.dp, vertical = 2.dp).testTag("playbackQuality"),
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold, letterSpacing = 0.3.sp).tnum,
                color = ink.copy(alpha = 0.86f),
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        }
        if (note != null) Text(note, Modifier.testTag("playbackNote"), style = MaterialTheme.typography.labelSmall,
            color = if (warn) TwilightTokens.SignalWarm else ink.copy(alpha = 0.62f),
            maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}



/** One row of the more sheet: the action's own swatch, its name, and a quiet value beneath. */
@Composable
private fun SheetAction(icon: ImageVector, title: String, subtitle: String? = null, swatchIndex: Int = EchoSwatch.Slate,
    onClick: () -> Unit) {
    val tone = com.twilightecho.android.ui.theme.LocalEchoTone.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val wash by animateColorAsState(tone.ink.copy(alpha = if (pressed) 0.06f else 0f), tween(120), label = "sheetWash")
    Row(Modifier.fillMaxWidth().drawBehind { if (wash.alpha > 0.001f) drawRect(wash) }
        .clickable(interaction, indication = null, onClick = onClick).heightIn(min = 60.dp)
        .padding(horizontal = 24.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconTile(icon, size = 36.dp, container = swatch(swatchIndex), content = Color.White)
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(title, style = EchoType.RowTitle)
            if (subtitle != null) Text(subtitle, Modifier.padding(top = 2.dp), style = EchoType.Support.tnum, color = tone.mute)
        }
    }
}

private val LocalTrackTitle = compositionLocalOf { "" }

/**
 * Without a cover there is no picture to flow behind the player; the stage becomes a deep colour field
 * in the page's second hue, lit from above by the page's afterglow.
 */
@Composable
private fun PrintFieldBackdrop(modifier: Modifier) {
    val tone = com.twilightecho.android.ui.theme.LocalEchoTone.current
    val field by animateColorAsState(com.twilightecho.android.ui.theme.Echo.mix(tone.b, Color.Black, 0.45f), tween(900), label = "printField")
    Box(modifier.background(field)) { EchoPaperBackdrop(Modifier.fillMaxSize()) }
}

@Composable
private fun CoverPlayerLayout(state: PlayerUiState, actions: PlayerActions, artwork: TrackArtworkVisual,
    motionEnabled: Boolean) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize().clipToBounds().padding(horizontal = 28.dp).testTag("coverPlayer")) {
        val condensed = maxHeight < 640.dp || fontScale > 1.2f
        if (landscape) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(32.dp),
                verticalAlignment = Alignment.CenterVertically) {
                FullPlayerCover(artwork, state.isPlaying, motionEnabled, Alignment.Center,
                    Modifier.weight(1f).fillMaxHeight().padding(vertical = 16.dp))
                Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.Center) {
                    CoverPlaybackControls(state, actions, condensed = true)
                }
            }
        } else Column(Modifier.fillMaxSize()) {
            // Measure controls first, then fit the complete artwork into the remaining stage.
            // A short screen makes the image smaller, never crops it or puts text over it.
            // Sits in the upper part of the stage, nearer the tabs, as Apple Music places it.
            FullPlayerCover(artwork, state.isPlaying, motionEnabled, BiasAlignment(0f, -0.2f), Modifier.weight(1f).fillMaxWidth()
                .padding(top = 4.dp, bottom = if (condensed) 16.dp else 28.dp))
            CoverPlaybackControls(state, actions, condensed)
        }
    }
}

/**
 * The whole cover, uncropped and untinted, on continuous corners. It breathes with playback: full
 * size while playing, settling back a step on a soft spring when paused. While the song plays, faint
 * echoes leave the cover's edge and travel out across the stage.
 */
@Composable
private fun FullPlayerCover(artwork: TrackArtworkVisual, playing: Boolean, motionEnabled: Boolean, alignment: Alignment,
    modifier: Modifier = Modifier) {
    val scale by animateFloatAsState(if (playing) 1f else 0.86f,
        if (motionEnabled) spring(dampingRatio = 0.62f, stiffness = 240f) else snap(), label = "coverBreath")
    val lift by animateDpAsState(if (playing) 34.dp else 14.dp,
        if (motionEnabled) spring(dampingRatio = 0.9f, stiffness = 240f) else snap(), label = "coverLift")
    // The echoes fade in with playback and out with a pause, rather than stopping dead.
    val echo by animateFloatAsState(if (playing && motionEnabled) 1f else 0f, tween(if (motionEnabled) 900 else 0), label = "coverEcho")
    val phase = if (motionEnabled && playing) rememberInfiniteTransition(label = "coverEchoes").animateFloat(0f, 1f,
        infiniteRepeatable(tween(4200, easing = androidx.compose.animation.core.LinearEasing), RepeatMode.Restart),
        label = "coverEchoPhase") else null
    val ink = MaterialTheme.colorScheme.onSurface
    BoxWithConstraints(modifier, contentAlignment = alignment) {
        val ratio = artwork.imageBitmap.width.toFloat() / artwork.imageBitmap.height
        val width = minOf(maxWidth, maxHeight * ratio, 440.dp)
        val shape = EchoShapes.CoverLarge
        Box(
            Modifier.width(width).aspectRatio(ratio)
                .drawBehind {
                    if (echo > 0.01f) {
                        val half = maxOf(size.width, size.height) / 2f * scale
                        drawEchoRings(Offset(size.width / 2f, size.height / 2f + (lift - 34.dp).toPx() * -0.3f),
                            half * 1.02f, 26.dp.toPx(), 4, ink.copy(alpha = 0.12f * echo), 1.3.dp.toPx(),
                            phase?.value ?: 0f, travelling = phase != null)
                    }
                }
                .graphicsLayer { scaleX = scale; scaleY = scale; translationY = (lift - 34.dp).toPx() * -0.3f }
                .clip(shape)
                .semantics { contentDescription = "当前歌曲完整封面" }
                .testTag("fullCover")
        ) {
            Crossfade(
                targetState = artwork,
                animationSpec = tween(if (motionEnabled) 240 else 0),
                label = "fullCoverArt"
            ) { currentArtwork ->
                if (currentArtwork.isRealEmbeddedArt) ArtworkImage(currentArtwork, Modifier.fillMaxSize())
                else ArtworkComposition(LocalTrackTitle.current, Modifier.fillMaxSize())
            }
        }
    }
}

@Composable
private fun CoverPlaybackControls(state: PlayerUiState, actions: PlayerActions, condensed: Boolean) {
    val track = state.currentTrack ?: return
    val colors = MaterialTheme.colorScheme
    val motionEnabled = rememberLyricsMotionEnabled()
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth().testTag("coverMetadata"), verticalAlignment = Alignment.CenterVertically) {
            AnimatedContent(
                targetState = track,
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                contentKey = { it.id },
                transitionSpec = {
                    if (!motionEnabled) EnterTransition.None togetherWith ExitTransition.None
                    else (slideInVertically(tween(240, easing = TwilightMotion.EmphasizedDecelerate)) { it / 3 } +
                        fadeIn(tween(200))) togetherWith
                        (slideOutVertically(tween(150, easing = TwilightMotion.EmphasizedAccelerate)) { -it / 3 } +
                            fadeOut(tween(120))) using SizeTransform(clip = false)
                },
                label = "coverTrackMeta"
            ) { currentTrack ->
                Column(Modifier.fillMaxWidth()) {
                    Text(currentTrack.title, color = colors.onSurface,
                        style = (if (condensed) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall)
                            .copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp,
                                fontSize = if (condensed) 20.sp else 24.sp, lineHeight = if (condensed) 26.sp else 30.sp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.basicMarquee(
                            iterations = if (motionEnabled) Int.MAX_VALUE else 0, initialDelayMillis = 2400, repeatDelayMillis = 3200))
                    Text(trackByline(currentTrack), color = colors.onSurface.copy(alpha = 0.66f),
                        style = (if (condensed) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge)
                            .copy(fontWeight = FontWeight.Medium),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                }
            }
            PlayerFavoriteButton(state, actions)
        }
        Spacer(Modifier.height(if (condensed) 4.dp else 16.dp))
        SeekControl(state, actions)
        Spacer(Modifier.height(if (condensed) 2.dp else 10.dp))
        TransportRow(state, actions, Modifier.testTag("coverTransport"), if (condensed) 64.dp else 72.dp)
        Spacer(Modifier.height(if (condensed) 10.dp else 24.dp))
    }
}

private fun trackByline(track: com.twilightecho.android.coreclient.CoreTrackView): String =
    listOf(track.artist.ifBlank { "未知艺术家" }, track.album).filter { it.isNotBlank() }.joinToString(" · ")

/**
 * Mode, previous, play, next, queue: white glyphs on the colour field around one solid disc. The skip
 * glyphs nudge the way they send the song.
 */
@Composable
private fun TransportRow(state: PlayerUiState, actions: PlayerActions, modifier: Modifier = Modifier, playSize: Dp = 72.dp) {
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        PlayerModeButton(state, actions)
        PressableIcon(TwilightIcons.SkipPrevious, "上一首", actions.previous, size = 60.dp, iconSize = 30.dp, nudge = (-7).dp)
        PlayPauseButton(state, actions, playSize)
        PressableIcon(TwilightIcons.SkipNext, "下一首", actions.next, size = 60.dp, iconSize = 30.dp, nudge = 7.dp)
        PressableIcon(TwilightIcons.Queue, "播放队列", { actions.setQueueOpen(true) }, iconSize = 21.dp,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f))
    }
}

/**
 * A bare glyph with soft touch feedback: it shrinks under the finger while a faint disc blooms behind
 * it, then springs back; with [nudge] it also kicks that far sideways on each tap. The touch target
 * never drops below 48dp.
 */
@Composable
private fun PressableIcon(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    size: Dp = 48.dp, iconSize: Dp = 24.dp, tint: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true, lit: Boolean = false, nudge: Dp = 0.dp) {
    val motionEnabled = rememberLyricsMotionEnabled()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val kick = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val tap: () -> Unit = {
        onClick()
        if (motionEnabled && nudge != 0.dp) scope.launch {
            kick.animateTo(1f, tween(90, easing = TwilightMotion.EmphasizedDecelerate))
            kick.animateTo(0f, spring(dampingRatio = 0.42f, stiffness = 420f))
        }
    }
    val scale by animateFloatAsState(
        if (pressed) 0.82f else 1f,
        if (motionEnabled) spring(dampingRatio = 0.5f, stiffness = 700f) else snap(),
        label = "press"
    )
    val disc by animateFloatAsState(
        if (pressed) 0.16f else if (lit) 0.14f else 0f,
        tween(if (motionEnabled) 140 else 0),
        label = "pressDisc"
    )
    val animatedTint by animateColorAsState(
        if (enabled) tint else tint.copy(alpha = 0.38f),
        tween(if (motionEnabled) 180 else 0),
        label = "pressTint"
    )
    val ink = MaterialTheme.colorScheme.onSurface
    Box(modifier.size(size).clip(CircleShape)
        .semantics { contentDescription = label }
        .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = tap)
        .drawBehind { drawCircle(ink.copy(alpha = disc), radius = this.size.minDimension / 2 * (0.72f + 0.28f * scale)) }
        .graphicsLayer { translationX = nudge.toPx() * kick.value },
        contentAlignment = Alignment.Center) {
        AnimatedContent(
            targetState = icon,
            transitionSpec = {
                if (!motionEnabled) EnterTransition.None togetherWith ExitTransition.None
                else (scaleIn(spring(dampingRatio = 0.65f, stiffness = 560f), initialScale = 0.72f) + fadeIn(tween(130))) togetherWith
                    (scaleOut(tween(110, easing = TwilightMotion.EmphasizedAccelerate), targetScale = 0.72f) + fadeOut(tween(100))) using
                    SizeTransform(clip = false)
            },
            label = "pressGlyph"
        ) { targetIcon ->
            Icon(targetIcon, null, Modifier.size(iconSize).graphicsLayer { scaleX = scale; scaleY = scale },
                tint = animatedTint)
        }
    }
}

/**
 * The one solid shape on the stage: a white disc whose mark is cut in the cover's deep colour. While
 * the song loads, the disc keeps its place and a thin arc runs round it.
 */
@Composable
private fun PlayPauseButton(state: PlayerUiState, actions: PlayerActions, size: Dp) {
    val colors = MaterialTheme.colorScheme
    val motionEnabled = rememberLyricsMotionEnabled()
    val loading = state.requestedPlaying == null && state.playbackState in listOf("loading", "buffering")
    val disc = colors.onSurface
    val mark = playerMarkColor(disc)
    Box(Modifier.size(size).testTag("playerPlayPause"), contentAlignment = Alignment.Center) {
        AnimatedContent(
            targetState = loading,
            transitionSpec = {
                if (!motionEnabled) EnterTransition.None togetherWith ExitTransition.None
                else (scaleIn(spring(dampingRatio = 0.7f, stiffness = 500f), initialScale = 0.82f) + fadeIn(tween(150))) togetherWith
                    (scaleOut(tween(120), targetScale = 0.82f) + fadeOut(tween(110))) using SizeTransform(clip = false)
            },
            label = "playPauseState"
        ) { isLoading ->
            if (isLoading) {
                val buffering = state.playbackState == "buffering"
                Box(Modifier.size(size).semantics { stateDescription = if (buffering) "正在缓冲" else "正在加载" },
                    contentAlignment = Alignment.Center) {
                    Box(Modifier.size(size * 0.86f).clip(CircleShape).background(disc.copy(alpha = 0.92f)))
                    EchoSpinner(Modifier.size(size), strokeWidth = 2.dp, color = disc)
                    if (buffering) PressableIcon(TwilightIcons.Pause, "暂停播放", actions.togglePlayback,
                        size = size, iconSize = size * 0.4f, tint = mark)
                    else EchoSpinner(Modifier.size(size * 0.3f), strokeWidth = 2.5.dp, color = mark)
                }
            } else {
                MorphPlayButton(state.playbackButtonPlaying, actions.togglePlayback, size, disc, mark)
            }
        }
    }
}

/**
 * The disc and its mark, which folds into two bars as playback starts: the triangle is cut down the
 * middle and each half eases onto one bar. The disc gives under the finger, and every change sends an
 * echo off its edge.
 */
@Composable
private fun MorphPlayButton(playing: Boolean, onClick: () -> Unit, size: Dp, disc: Color, mark: Color) {
    val motionEnabled = rememberLyricsMotionEnabled()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pause by animateFloatAsState(if (playing) 1f else 0f,
        tween(if (motionEnabled) 440 else 0, easing = androidx.compose.animation.core.LinearEasing), label = "playerMorph")
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f,
        if (motionEnabled) spring(dampingRatio = 0.5f, stiffness = 700f) else snap(), label = "playerPress")
    EchoBurst(playing, disc, Modifier.size(size), enabled = motionEnabled, reach = 0.55f) {
        Box(Modifier.fillMaxSize().graphicsLayer { scaleX = scale; scaleY = scale }.clip(CircleShape).background(disc)
            .semantics { contentDescription = if (playing) "暂停播放" else "开始播放" }
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick),
            contentAlignment = Alignment.Center) {
            PlayPauseMark(mark, pause, Modifier.size(size * 0.36f).offset(x = size * 0.025f * (1f - pause)))
        }
    }
}

@Composable
private fun LyricsPlayerLayout(state: PlayerUiState, actions: PlayerActions,
    viewport: LyricsViewportState, artwork: TrackArtworkVisual, motionEnabled: Boolean,
    immersive: Boolean, onStageTap: (onLine: Boolean) -> Unit,
    chromeEnter: EnterTransition, chromeExit: ExitTransition) {
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val density = LocalDensity.current
    val targetInset = if (immersive) 12.dp else 0.dp
    val inset = animateDpAsState(targetInset, tween(if (motionEnabled) 420 else 0), label = "lyricsInset")
    BoxWithConstraints(Modifier.fillMaxSize().padding(horizontal = 24.dp)
        .then(if (immersive) Modifier.testTag("lyricsImmersive") else Modifier)) {
        val lyrics = lyricsSceneIdentity(state).lyrics
        val condensed = maxHeight < 600.dp || density.fontScale > 1.2f
        val import = actions.importLyrics.takeIf { state.operatingMode is CoreOperatingMode.StandaloneLocal }
        val toggleTranslation = {
            actions.editPreferences { it.copy(lyrics = it.lyrics.copy(showTranslation = !it.lyrics.showTranslation)) }
        }
        val editLyrics: ((LyricsPreferences) -> LyricsPreferences) -> Unit = { edit ->
            actions.editPreferences { it.copy(lyrics = edit(it.lyrics)) }
        }
        // Reserve the final width once; animate placement without re-wrapping every line on every frame.
        val stage = Modifier.padding(start = targetInset)
            .graphicsLayer { translationX = (inset.value - targetInset).toPx() }
        val viewportModifier = Modifier.stageTaps(immersive, onStageTap)
        if (landscape) {
            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(28.dp)) {
                Column(Modifier.weight(1.2f).fillMaxHeight()) {
                    LyricsStage(lyrics, LocalPlayerProgress.current.lyricIndex.value, viewport, state.isLyricsMode, motionEnabled,
                        actions.seek, import, toggleTranslation, stage.weight(1f), state.preferences.lyrics,
                        onPreferencesChange = editLyrics, showControls = !immersive, viewportModifier = viewportModifier)
                }
                if (!immersive) Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.Center) {
                    LyricsTrackHeader(state, actions, artwork, condensed = true)
                    Spacer(Modifier.height(8.dp))
                    SeekControl(state, actions)
                    TransportRow(state, actions, playSize = 64.dp)
                }
            }
        } else Column(Modifier.fillMaxSize()) {
            // Apple Music's lyrics page: who is singing at the top, the lines filling the stage, transport at the foot.
            AnimatedVisibility(!immersive, enter = chromeEnter, exit = chromeExit) {
                LyricsTrackHeader(state, actions, artwork, condensed)
            }
            LyricsStage(lyrics, LocalPlayerProgress.current.lyricIndex.value, viewport, state.isLyricsMode, motionEnabled,
                actions.seek, import, toggleTranslation, stage.weight(1f).fillMaxWidth(), state.preferences.lyrics,
                onPreferencesChange = editLyrics, showControls = !immersive, viewportModifier = viewportModifier)
            AnimatedVisibility(!immersive, enter = chromeEnter, exit = chromeExit) {
                Column {
                    SeekControl(state, actions)
                    TransportRow(state, actions, playSize = if (condensed) 60.dp else 68.dp)
                    Spacer(Modifier.height(if (condensed) 6.dp else 14.dp))
                }
            }
        }
    }
}

/**
 * Taps on the lyrics stage, seen after the lines have had their turn. A tap on empty stage enters
 * full immersion; while immersed, tapping the lyrics brings the playback controls back.
 * Drags and long presses are ignored, so browsing the lyrics never toggles anything.
 */
private fun Modifier.stageTaps(immersive: Boolean, onTap: (onLine: Boolean) -> Unit): Modifier = composed {
    val tap by rememberUpdatedState(onTap)
    pointerInput(Unit) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            var moved = false
            var up: PointerInputChange? = null
            while (up == null) {
                val change = awaitPointerEvent(PointerEventPass.Final).changes.firstOrNull { it.id == down.id } ?: break
                if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                if (change.changedToUpIgnoreConsumed()) up = change
            }
            if (up != null && !moved && up.uptimeMillis - down.uptimeMillis < viewConfiguration.longPressTimeoutMillis)
                tap(up.isConsumed)
        }
    }.semantics {
        customActions = listOf(CustomAccessibilityAction(if (immersive) "显示播放控制" else "只看歌词") { tap(false); true })
    }
}

@Composable
private fun LyricsTrackHeader(state: PlayerUiState, actions: PlayerActions, artwork: TrackArtworkVisual,
    condensed: Boolean) {
    val track = state.currentTrack ?: return
    val colors = MaterialTheme.colorScheme
    val motionEnabled = rememberLyricsMotionEnabled()
    val cover = if (condensed) 60.dp else 72.dp
    val coverShape = EchoShapes.Cover
    Row(Modifier.fillMaxWidth().padding(vertical = if (condensed) 6.dp else 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(cover)
                .clip(coverShape)
        ) {
            Crossfade(
                targetState = artwork,
                animationSpec = tween(if (motionEnabled) 240 else 0),
                label = "lyricsHeaderCover"
            ) { currentArtwork ->
                ArtworkImage(currentArtwork, Modifier.fillMaxSize(), androidx.compose.ui.layout.ContentScale.Crop)
            }
        }
        AnimatedContent(
            targetState = track,
            modifier = Modifier.weight(1f).padding(start = 16.dp, end = 8.dp),
            contentKey = { it.id },
            transitionSpec = {
                if (!motionEnabled) EnterTransition.None togetherWith ExitTransition.None
                else (slideInVertically(tween(240, easing = TwilightMotion.EmphasizedDecelerate)) { it / 3 } +
                    fadeIn(tween(200))) togetherWith
                    (slideOutVertically(tween(150, easing = TwilightMotion.EmphasizedAccelerate)) { -it / 3 } +
                        fadeOut(tween(120))) using SizeTransform(clip = false)
            },
            label = "lyricsTrackMeta"
        ) { currentTrack ->
            Column(Modifier.fillMaxWidth()) {
                Text(currentTrack.title, style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.ExtraBold,
                    letterSpacing = (-0.3).sp), color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(trackByline(currentTrack), style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = colors.onSurface.copy(alpha = 0.66f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
            }
        }
        PlayerFavoriteButton(state, actions)
    }
}

@Composable
private fun PlayerFavoriteButton(state: PlayerUiState, actions: PlayerActions) {
    if (state.operatingMode is CoreOperatingMode.RemoteDesktopCore) return
    val qq = state.currentTrack.isQqTrack()
    val motionEnabled = rememberLyricsMotionEnabled()
    val popScale = remember { Animatable(1f) }
    var previousFavorite by remember(state.currentTrack?.id) { mutableStateOf(state.isCurrentTrackFavorite) }
    // Counts the moments a song becomes a favourite; each one sends a rose echo off the heart.
    var hearts by remember { mutableIntStateOf(0) }
    LaunchedEffect(state.isCurrentTrackFavorite, motionEnabled) {
        if (state.isCurrentTrackFavorite && !previousFavorite && motionEnabled) {
            hearts++
            popScale.animateTo(1.28f, tween(110, easing = TwilightMotion.EmphasizedDecelerate))
            popScale.animateTo(1f, spring(dampingRatio = 0.48f, stiffness = 520f))
        } else {
            popScale.snapTo(1f)
        }
        previousFavorite = state.isCurrentTrackFavorite
    }
    val label = when {
        qq && state.isFavoriteBusy -> "正在同步 QQ 音乐喜欢状态"
        qq && state.isCurrentTrackFavorite -> "从 QQ 音乐我喜欢中移除"
        qq -> "添加到 QQ 音乐我喜欢"
        state.isCurrentTrackFavorite -> "取消收藏"
        else -> "收藏歌曲"
    }
    EchoBurst(hearts, TwilightTokens.FavoriteRose, enabled = motionEnabled, reach = 0.5f) {
        Box(contentAlignment = Alignment.Center) {
            PressableIcon(
                if (state.isCurrentTrackFavorite) TwilightIcons.HeartFilled else TwilightIcons.HeartOutline,
                label, actions.toggleFavorite,
                Modifier.graphicsLayer {
                    scaleX = popScale.value
                    scaleY = popScale.value
                },
                iconSize = 26.dp,
                tint = if (state.isCurrentTrackFavorite) TwilightTokens.FavoriteRose else MaterialTheme.colorScheme.onSurface,
                enabled = !state.isFavoriteBusy
            )
            if (qq && state.isFavoriteBusy) {
                EchoSpinner(Modifier.size(36.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onSurface)
            }
        }
    }
}

@Composable
private fun PlayerModeButton(state: PlayerUiState, actions: PlayerActions) {
    val (icon, label) = when (state.playMode) {
        PlayMode.SEQUENCE -> TwilightIcons.RepeatSequence to "顺序播放"
        PlayMode.LOOP -> TwilightIcons.RepeatAll to "列表循环"
        PlayMode.SINGLE -> TwilightIcons.RepeatOne to "单曲循环"
        PlayMode.SHUFFLE -> TwilightIcons.Shuffle to "随机播放"
        PlayMode.HEART -> TwilightIcons.HeartFilled to "心动模式"
    }
    // Any mode other than plain sequence is "on": full white on a faint disc, like a lit Apple toggle.
    val on = state.playMode != PlayMode.SEQUENCE
    PressableIcon(icon, "播放模式：$label", actions.cyclePlayMode, iconSize = 20.dp, lit = on,
        tint = if (on) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f))
}

/** A hairline that thickens while dragged; white fill and thumb, times and the source quality beneath. */
@Composable
private fun SeekControl(state: PlayerUiState, actions: PlayerActions) {
    val colors = MaterialTheme.colorScheme
    val duration = state.durationSeconds.coerceAtLeast(0.0)
    val external = LocalPlayerProgress.current.positionSeconds.value.coerceIn(0.0, duration).toFloat()
    var dragging by remember(state.currentTrack?.id) { mutableStateOf(false) }
    var draft by remember(state.currentTrack?.id) { mutableFloatStateOf(external) }
    var pendingTarget by remember(state.currentTrack?.id) { mutableStateOf<Float?>(null) }
    LaunchedEffect(external, pendingTarget) {
        val target = pendingTarget ?: return@LaunchedEffect
        if (kotlin.math.abs(external - target) <= 0.5f) {
            pendingTarget = null
        }
    }
    LaunchedEffect(pendingTarget) {
        val target = pendingTarget ?: return@LaunchedEffect
        kotlinx.coroutines.delay(1500L)
        if (pendingTarget == target) pendingTarget = null
    }
    val position = when {
        dragging -> draft
        pendingTarget != null -> pendingTarget!!
        else -> external
    }
    val motionEnabled = rememberLyricsMotionEnabled()
    // Under the finger the line swells into a bar and the times light up; nothing else is drawn.
    val grip by animateFloatAsState(if (dragging) 1f else 0f,
        if (motionEnabled) spring(dampingRatio = 0.66f, stiffness = 520f) else snap(), label = "seekGrip")
    Slider(value = position, onValueChange = { draft = it; pendingTarget = null; dragging = true },
        valueRange = 0f..duration.coerceAtLeast(1.0).toFloat(),
        enabled = duration > 0, onValueChangeFinished = {
            val target = draft
            pendingTarget = target
            dragging = false
            actions.seek(target.toDouble())
        },
        // No thumb: the whole line is the handle, so the bar stays a single clean stroke.
        thumb = { Spacer(Modifier.width(2.dp).height(28.dp)) },
        track = { slider ->
            val fraction = (slider.value / duration.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f)
            val ink = colors.onSurface
            Canvas(Modifier.fillMaxWidth().height(20.dp)) {
                val h = (5.dp + 7.dp * grip).toPx(); val y = size.height / 2
                val top = y - h / 2
                val radius = CornerRadius(h / 2)
                drawRoundRect(ink.copy(alpha = 0.22f + 0.06f * grip), Offset(0f, top), Size(size.width, h), radius)
                val end = size.width * fraction
                if (end > 0.5f) {
                    clipRect(right = end) {
                        drawRoundRect(ink.copy(alpha = 0.9f + 0.1f * grip), Offset(0f, top), Size(size.width, h), radius)
                    }
                }
            }
        }, modifier = Modifier.fillMaxWidth().height(40.dp).semantics { contentDescription = "播放进度" }.testTag("seek"))
    Row(Modifier.fillMaxWidth().offset(y = (-4).dp), verticalAlignment = Alignment.CenterVertically) {
        // Equal-width time columns keep the note optically centred under the bar.
        Text(formatDurationSeconds(position.toDouble()), Modifier.widthIn(min = 48.dp)
            .graphicsLayer { val s = 1f + 0.08f * grip; scaleX = s; scaleY = s; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f) },
            style = TwilightNumericStyles.Timer.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface.copy(alpha = 0.64f + 0.36f * grip))
        Box(Modifier.weight(1f).padding(horizontal = 8.dp), contentAlignment = Alignment.Center) {
            PlaybackNote(state)
        }
        Text("-" + formatDurationSeconds((duration - position).coerceAtLeast(0.0)), Modifier.widthIn(min = 48.dp)
            .graphicsLayer { val s = 1f + 0.08f * grip; scaleX = s; scaleY = s; transformOrigin = androidx.compose.ui.graphics.TransformOrigin(1f, 0.5f) },
            style = TwilightNumericStyles.Timer.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface.copy(alpha = 0.64f + 0.36f * grip),
            textAlign = androidx.compose.ui.text.style.TextAlign.End)
    }
}



@Composable
private fun QueueSheet(state: PlayerUiState, actions: PlayerActions) {
    val list = rememberLazyListState()
    val colors = MaterialTheme.colorScheme
    var positioned by remember { mutableStateOf(false) }
    LaunchedEffect(state.queueItems) {
        if (!positioned) {
            val index = state.queueItems.indexOfFirst { it.index == state.currentQueueIndex }
            if (index >= 0) { list.scrollToItem(index); positioned = true }
        }
    }
    val tone = com.twilightecho.android.ui.theme.LocalEchoTone.current
    EchoSheet(onDismissRequest = { actions.setQueueOpen(false) },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().fillMaxHeight(0.8f).testTag("queueSheet")) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text("接下来", style = EchoType.PageTitle.copy(fontSize = 26.sp, lineHeight = 32.sp))
                // The count sits in the accent's wash beside the title.
                Text("${state.queueTotal} 首", Modifier.padding(start = 10.dp).clip(EchoShapes.Pill)
                    .background(tone.accent.copy(alpha = if (tone.dark) 0.18f else 0.12f)).padding(horizontal = 10.dp, vertical = 3.dp),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold).tnum, color = tone.accent)
                Spacer(Modifier.weight(1f))
                QuietIconButton(TwilightIcons.Close, "关闭队列", { actions.setQueueOpen(false) },
                    tint = colors.onSurfaceVariant)
            }
            EchoDotRule(Modifier.padding(top = 12.dp, start = 24.dp, end = 24.dp))
            if (state.queueTotal == 0) EmptyState("队列为空", "从音乐库选择一首歌曲开始播放。")
            val openSongMenu = LocalSongMenuOpener.current
            LazyColumn(Modifier.weight(1f).testTag("queueList"), state = list,
                contentPadding = PaddingValues(vertical = 8.dp)) {
                items(state.queueItems, key = { it.occurrenceId }) { entry ->
                    val current = entry.index == state.currentQueueIndex
                    val entryTrack = entry.track
                    if (entryTrack != null) {
                        EchoTrackRow(entryTrack, current, state.isPlaying, { actions.selectQueueEntry(entry) },
                            Modifier.testTag("queue-${entry.occurrenceId}"), index = entry.index + 1, showArt = true,
                            subtitle = songByline(entryTrack, withAlbum = false),
                            onLongClick = { openSongMenu(SongMenuRequest(track = entryTrack, queueEntry = entry)) })
                        return@items
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).clip(EchoShapes.Card)
                        .background(if (current) tone.accent.copy(alpha = if (tone.dark) 0.13f else 0.1f) else Color.Transparent)
                        .then(
                            if (entryTrack != null) {
                                Modifier.songRowClickable(
                                    track = entryTrack,
                                    onClick = { actions.selectQueueEntry(entry) },
                                    onLongClick = {
                                        openSongMenu(SongMenuRequest(track = entryTrack, queueEntry = entry))
                                    }
                                )
                            } else {
                                Modifier.clickable(enabled = false) {}
                            }
                        )
                        .padding(horizontal = 12.dp, vertical = 12.dp).testTag("queue-${entry.occurrenceId}"),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (current) Icon(TwilightIcons.SignalWave, "当前曲目", Modifier.size(24.dp), tint = colors.primary)
                        else Text((entry.index + 1).toString(), Modifier.width(24.dp), style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant)
                        Column(Modifier.weight(1f)) {
                            Text(entry.track?.title ?: "曲目信息暂不可用", style = MaterialTheme.typography.titleMedium,
                                color = if (current) colors.primary else colors.onSurface,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            SupportingText(entry.track?.artist.orEmpty(), maxLines = 1)
                        }
                        Text(formatDurationSeconds(entry.track?.duration ?: 0.0), style = MaterialTheme.typography.labelMedium,
                            color = colors.onSurfaceVariant)
                    }
                }
                item {
                    when {
                        state.isLoadingQueue -> LoadingContent("正在载入队列")
                        state.queueError != null -> EmptyState("队列载入失败", state.queueError,
                            actionLabel = "重试", onAction = actions.loadMoreQueue)
                        nextQueueOffset(state.queueItems, state.queueTotal) != null ->
                            EchoTextButton(onClick = actions.loadMoreQueue, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                                Text("加载更多", color = colors.primary)
                            }
                    }
                }
            }
        }
    }
}
