package com.twilightecho.android.feature.player

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.ui.components.ArtworkComposition
import com.twilightecho.android.ui.components.ArtworkImage
import com.twilightecho.android.ui.components.EchoEase
import com.twilightecho.android.ui.components.EchoShapes
import com.twilightecho.android.ui.components.EchoType
import com.twilightecho.android.ui.components.PlayPauseMark
import com.twilightecho.android.ui.components.TrackArtworkVisual
import com.twilightecho.android.ui.components.TwilightIcons
import com.twilightecho.android.ui.components.TwilightMotion
import com.twilightecho.android.ui.components.drawEchoRings
import com.twilightecho.android.ui.components.echoRise
import com.twilightecho.android.ui.components.formatDurationSeconds
import com.twilightecho.android.ui.components.rememberMotionEnabled
import com.twilightecho.android.ui.components.tactilePress
import com.twilightecho.android.ui.components.rememberEchoPrint
import com.twilightecho.android.ui.theme.Echo
import com.twilightecho.android.ui.theme.LocalEchoTone
import com.twilightecho.android.ui.theme.LocalTwilightAccents
import com.twilightecho.android.ui.theme.TwilightEchoTheme
import com.twilightecho.android.ui.theme.TwilightTokens
import com.twilightecho.android.ui.theme.tnum

/**
 * A detail page dressed in its own cover: the cover's seed sets the accent, and the hues read from the
 * cover itself set the page's colour field, so an amber album gets an amber stage rather than a hue
 * guessed from the seed alone.
 */
@Composable
internal fun CoverTheme(artwork: TrackArtworkVisual?, content: @Composable () -> Unit) {
    val print = rememberEchoPrint(artwork)
    TwilightEchoTheme(seed = artwork?.seedColor ?: LocalTwilightAccents.current.seed,
        hues = print?.hues?.takeIf { it.isNotEmpty() }, content = content)
}

/*
 * The pages' shared furniture. Songs are quiet rows that light up in the accent when they play;
 * a collection opens on a block of its own deep colour with the cover set half over its edge and
 * rings travelling out from behind it; the few places that deserve a shout are bold colour tiles.
 */

/** Whether music is playing, for rows deep in a list that only know which song is current. */
internal val LocalPlayingState = compositionLocalOf { false }

internal fun songByline(track: CoreTrackView, withAlbum: Boolean = true): String =
    track.unavailableReason ?: listOf(track.artist.ifBlank { "未知艺术家" }, track.album.takeIf { withAlbum } ?: "")
        .filter { it.isNotBlank() }.joinToString(" · ")

/**
 * One song. Quiet until touched or playing: under the finger the row takes the ink's faint wash; the
 * song playing sits on a soft accent band, sets its title in the accent and swaps its number (or
 * dims its cover) for dancing bars.
 */
@Composable
internal fun EchoTrackRow(
    track: CoreTrackView,
    current: Boolean,
    playing: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    index: Int? = null,
    showArt: Boolean = index == null,
    favorite: Boolean = false,
    subtitle: String = songByline(track),
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press by animateFloatAsState(if (pressed) 1f else 0f, tween(if (pressed) 90 else 260), label = "rowPress")
    val lit by animateFloatAsState(if (current) 1f else 0f, tween(if (motion) 520 else 0, easing = EchoEase.Expo), label = "rowLit")
    val dim = if (track.unavailableReason == null) 1f else 0.45f
    val titleInk by animateColorAsState(if (current) tone.accent else tone.ink.copy(alpha = dim), tween(260), label = "rowTitle")
    val wash = tone.ink.copy(alpha = if (tone.dark) 0.07f else 0.05f)
    val band = tone.accent.copy(alpha = if (tone.dark) 0.13f else 0.1f)
    Row(modifier.fillMaxWidth()
        .songRowClickable(track = track, enabled = enabled, onClick = onClick, onLongClick = onLongClick, interactionSource = interaction)
        .drawBehind {
            // The band is inset from the page edges and grows from the middle as the song becomes current.
            val inset = 10.dp.toPx()
            val w = (size.width - inset * 2) * (0.92f + 0.08f * lit)
            val left = (size.width - w) / 2
            val radius = CornerRadius(16.dp.toPx())
            if (lit > 0.01f) drawRoundRect(band.copy(alpha = band.alpha * lit), Offset(left, 2.dp.toPx()),
                Size(w, size.height - 4.dp.toPx()), radius)
            if (press > 0.01f) drawRoundRect(wash.copy(alpha = wash.alpha * press), Offset(inset, 2.dp.toPx()),
                Size(size.width - inset * 2, size.height - 4.dp.toPx()), radius)
        }
        .heightIn(min = 66.dp).padding(start = 20.dp, end = if (trailing != null) 6.dp else 20.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (index != null) Box(Modifier.width(32.dp), contentAlignment = Alignment.CenterStart) {
            if (current) PlayingBars(playing, tone.accent, Modifier.semantics { contentDescription = "正在播放" })
            else Text(index.toString(), style = MaterialTheme.typography.labelLarge.tnum.copy(fontWeight = FontWeight.SemiBold),
                color = tone.mute.copy(alpha = 0.85f * dim))
        }
        if (showArt) Box {
            TrackArt(track, Modifier.size(52.dp).clip(EchoShapes.CoverSmall).graphicsLayer { alpha = dim }, ContentScale.Crop)
            if (current && index == null) Box(Modifier.size(52.dp).clip(EchoShapes.CoverSmall).background(Color.Black.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center) { PlayingBars(playing, Color.White, Modifier.semantics { contentDescription = "正在播放" }) }
        }
        Column(Modifier.weight(1f).padding(start = if (showArt) 14.dp else 2.dp)) {
            Text(track.title, style = EchoType.RowTitle, maxLines = 1, overflow = TextOverflow.Ellipsis, color = titleInk)
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                if (favorite) Icon(TwilightIcons.HeartFilled, "已收藏", Modifier.padding(end = 5.dp).size(13.dp), tint = TwilightTokens.FavoriteRose)
                Text(subtitle, style = EchoType.Support, color = tone.mute.copy(alpha = dim),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (track.duration > 0) Text(formatDurationSeconds(track.duration), Modifier.padding(start = 10.dp),
            style = MaterialTheme.typography.labelMedium.tnum, color = tone.mute.copy(alpha = 0.8f * dim))
        trailing?.invoke(this)
    }
}

/**
 * A collection opens on a block of its own deep colour. The cover is set large in the middle, half
 * over the block's lower edge, and rings travel out from behind it while the collection plays. Under
 * it the title is centred in a heavy setting, then one line of facts and two equal actions.
 */
@Composable
internal fun EchoCollectionStage(
    kind: String,
    title: String,
    meta: String,
    artwork: TrackArtworkVisual?,
    modifier: Modifier = Modifier,
    placeholderIcon: ImageVector = TwilightIcons.MusicNote,
    playing: Boolean = false,
    onPlay: (() -> Unit)? = null,
    playEnabled: Boolean = true,
    playLabel: String = "播放全部",
    onShuffle: (() -> Unit)? = null,
    shuffleEnabled: Boolean = true,
    artworkTag: String? = null,
    extra: @Composable RowScope.() -> Unit = {}
) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val real = artwork?.takeIf { it.isRealEmbeddedArt }
    val field = tone.field
    val block by animateColorAsState(field.bg, tween(900), label = "stageBlock")
    val ringInk = field.text.copy(alpha = if (field.light) 0.2f else 0.16f)
    val phase = if (motion && playing) rememberInfiniteTransition(label = "stageRings").animateFloat(0f, 1f,
        infiniteRepeatable(tween(3400, easing = LinearEasing), RepeatMode.Restart), label = "stageRingsPhase") else null
    val coverIn = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { coverIn.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 220f)) }
    val ringsIn = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { ringsIn.animateTo(1f, tween(1400, delayMillis = 120, easing = EchoEase.Expo)) }
    Column(modifier.fillMaxWidth().testTag("collectionStage"), horizontalAlignment = Alignment.CenterHorizontally) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val side = (maxWidth * 0.62f).coerceIn(150.dp, 280.dp)
            val top = 30.dp
            val blockHeight = top + side * 0.64f
            Box(Modifier.fillMaxWidth().height(blockHeight).clip(EchoShapes.CardLarge)
                .drawBehind {
                    drawRect(block)
                    // A light from the top corner keeps the block from reading as a flat swatch.
                    drawRect(Brush.radialGradient(0f to tone.a.copy(alpha = 0.34f), 1f to Color.Transparent,
                        center = Offset(size.width * 0.1f, 0f), radius = size.width * 0.9f))
                    val center = Offset(size.width / 2f, top.toPx() + side.toPx() / 2f)
                    val k = ringsIn.value
                    drawEchoRings(center, side.toPx() * (0.52f + 0.08f * (1f - k)), 26.dp.toPx() * (0.6f + 0.4f * k), 6,
                        ringInk.copy(alpha = ringInk.alpha * k), 1.4.dp.toPx(), phase?.value ?: 0f, travelling = phase != null)
                })
            Box(Modifier.align(Alignment.TopCenter).padding(top = top).size(side)
                .graphicsLayer {
                    val k = coverIn.value
                    alpha = k.coerceIn(0f, 1f); val s = 0.9f + 0.1f * k; scaleX = s; scaleY = s
                    translationY = 18.dp.toPx() * (1f - k)
                }
                .clip(EchoShapes.CoverLarge).background(tone.b)
                .then(if (artworkTag != null && artwork != null) Modifier.testTag(artworkTag) else Modifier),
                contentAlignment = Alignment.Center) {
                if (real != null) androidx.compose.animation.Crossfade(real, label = "collectionCover") {
                    ArtworkImage(it, Modifier.fillMaxSize(), ContentScale.Crop)
                } else if (artwork != null) ArtworkComposition(title, Modifier.fillMaxSize())
                else {
                    Box(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(tone.a, tone.b))))
                    Canvas(Modifier.fillMaxSize()) {
                        drawEchoRings(Offset(size.width / 2, size.height / 2), size.minDimension * 0.2f,
                            size.minDimension * 0.09f, 4, tone.onA.copy(alpha = 0.3f), 1.4.dp.toPx())
                    }
                    Box(Modifier.size(side * 0.3f).clip(CircleShape).background(tone.onA.copy(alpha = 0.92f)), contentAlignment = Alignment.Center) {
                        Icon(placeholderIcon, null, Modifier.size(side * 0.14f), tint = tone.a)
                    }
                }
            }
        }
        Text(title, Modifier.padding(horizontal = 24.dp).padding(top = 20.dp).echoRise(1, 14.dp),
            style = EchoType.Display.copy(fontSize = 28.sp, lineHeight = 34.sp), textAlign = TextAlign.Center,
            maxLines = 3, overflow = TextOverflow.Ellipsis)
        val facts = listOf(kind, meta).filter { it.isNotBlank() }.joinToString(" · ")
        if (facts.isNotBlank()) Text(facts, Modifier.padding(horizontal = 24.dp).padding(top = 6.dp).echoRise(2, 14.dp),
            style = EchoType.Support.copy(fontWeight = FontWeight.Medium), color = tone.mute, textAlign = TextAlign.Center,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (onPlay == null && onShuffle == null) Spacer(Modifier.height(20.dp))
        else Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 18.dp, bottom = 16.dp).echoRise(3, 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (onPlay != null) StageAction(playLabel, TwilightIcons.Play, solid = true, enabled = playEnabled, onClick = onPlay,
                modifier = Modifier.weight(1f).testTag("collectionPlay"))
            if (onShuffle != null) StageAction("随机播放", TwilightIcons.Shuffle, solid = false, enabled = shuffleEnabled,
                onClick = onShuffle, modifier = Modifier.weight(1f))
            extra()
        }
    }
}

/** One of the stage's two actions: a solid accent pill, or the accent's wash with accent type. */
@Composable
internal fun StageAction(label: String, icon: ImageVector, solid: Boolean, enabled: Boolean, onClick: () -> Unit,
    modifier: Modifier = Modifier, minHeight: Dp = 50.dp) {
    val tone = LocalEchoTone.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val fill by animateColorAsState(when {
        solid -> tone.accent
        pressed -> tone.accent.copy(alpha = 0.28f)
        else -> tone.accent.copy(alpha = if (tone.dark) 0.16f else 0.12f)
    }, tween(160), label = "stageActionFill")
    val ink = if (solid) tone.onAccent else tone.accent
    Row(modifier.heightIn(min = minHeight).tactilePress(interaction, 0.95f, enabled)
        .clip(EchoShapes.Pill).background(fill)
        .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .graphicsLayer { alpha = if (enabled) 1f else 0.4f }
        .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        Icon(icon, null, Modifier.size(18.dp), tint = ink)
        Text(label, Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
            color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/**
 * A bold colour tile in one of the cover's colours: an icon on a soft disc, a title in the colour
 * that reads on it, and rings leaving the far corner, which open a little under the finger.
 */
@Composable
internal fun EchoFieldTile(
    title: String,
    subtitle: String?,
    icon: ImageVector,
    colorIndex: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    minHeight: Dp = 96.dp,
    riseIndex: Int = colorIndex
) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val (fill, ink) = tone.set(colorIndex)
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val open by animateFloatAsState(if (pressed) 1f else 0f, if (motion) spring(0.55f, 420f) else snap(), label = "fieldOpen")
    val bg by animateColorAsState(fill, tween(900), label = "fieldBg")
    val deep by animateColorAsState(Echo.mix(fill, tone.set(colorIndex + 1).first, 0.45f), tween(900), label = "fieldDeep")
    Box(modifier.echoRise(riseIndex, 16.dp).tactilePress(interaction, 0.96f)
        .clip(EchoShapes.Card)
        .drawBehind {
            drawRect(Brush.linearGradient(listOf(bg, deep), start = Offset.Zero, end = Offset(size.width, size.height)))
            drawEchoRings(Offset(size.width, size.height), 18.dp.toPx() + 6.dp.toPx() * open, 15.dp.toPx() + 3.dp.toPx() * open, 5,
                ink.copy(alpha = 0.22f), 1.4.dp.toPx())
        }
        .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
        .heightIn(min = minHeight)) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Box(Modifier.size(36.dp).clip(CircleShape).background(ink.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
                Icon(icon, null, Modifier.size(19.dp), tint = ink)
            }
            Text(title, Modifier.padding(top = 12.dp, end = 24.dp), style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (subtitle != null) Text(subtitle, Modifier.padding(end = 40.dp), style = MaterialTheme.typography.bodySmall,
                color = ink.copy(alpha = 0.74f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * A recommendation as a bold colour card: one of the cover's colours running into the next, today's
 * covers fanned like a hand of cards that opens under the finger, rings leaving the corner, and a
 * play disc in the card's own ink.
 */
@Composable
internal fun EchoFieldCard(
    index: Int,
    icon: ImageVector,
    title: String,
    caption: String,
    covers: List<CoreTrackView>,
    onOpen: () -> Unit,
    onPlay: (() -> Unit)?,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") eyebrow: String? = null
) {
    val motionEnabled = rememberMotionEnabled()
    val tone = LocalEchoTone.current
    val (fieldTarget, inkTarget) = tone.set(index)
    val field by animateColorAsState(fieldTarget, tween(900), label = "fieldCardBg")
    val ink by animateColorAsState(inkTarget, tween(900), label = "fieldCardInk")
    val deep by animateColorAsState(Echo.mix(fieldTarget, tone.set(index + 1).first, 0.5f), tween(900), label = "fieldCardDeep")
    val cardInteraction = remember { MutableInteractionSource() }
    val pressed by cardInteraction.collectIsPressedAsState()
    val spread by animateFloatAsState(if (pressed) 1f else 0f, if (motionEnabled) spring(0.55f, 380f) else snap(), label = "fieldCardSpread")
    Box(modifier.echoRise(index + 1, 18.dp).tactilePress(cardInteraction, pressedScale = 0.97f)
        .width(284.dp).height(184.dp).clip(EchoShapes.CardLarge)
        .drawBehind {
            drawRect(Brush.linearGradient(listOf(field, deep), start = Offset(0f, 0f), end = Offset(size.width, size.height)))
            drawEchoRings(Offset(size.width * 0.02f, size.height * 1.02f), 30.dp.toPx() + 8.dp.toPx() * spread,
                22.dp.toPx(), 6, ink.copy(alpha = 0.16f), 1.4.dp.toPx())
        }
        .clickable(interactionSource = cardInteraction, indication = null, role = Role.Button, onClick = onOpen)) {
        CoverFan(covers.take(3), spread, ink, Modifier.align(Alignment.TopEnd).padding(top = 18.dp, end = 18.dp), side = 66.dp)
        Box(Modifier.align(Alignment.TopStart).padding(start = 18.dp, top = 18.dp).size(38.dp).clip(CircleShape)
            .background(ink.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(icon, null, Modifier.size(20.dp), tint = ink)
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, bottom = 18.dp, end = 76.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
                color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(caption, style = MaterialTheme.typography.bodyMedium, color = ink.copy(alpha = 0.76f), maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        androidx.compose.animation.AnimatedVisibility(
            visible = onPlay != null,
            modifier = Modifier.align(Alignment.BottomEnd).padding(14.dp),
            enter = TwilightMotion.pillPopEnter(motionEnabled),
            exit = TwilightMotion.pillPopExit(motionEnabled)
        ) {
            val playInteraction = remember { MutableInteractionSource() }
            Box(Modifier.tactilePress(playInteraction, pressedScale = 0.86f)
                .size(48.dp).clip(CircleShape).background(ink)
                .clickable(interactionSource = playInteraction, indication = null, role = Role.Button, onClick = { onPlay?.invoke() })
                .semantics { contentDescription = "播放$title" },
                contentAlignment = Alignment.Center) {
                PlayPauseMark(field, 0f, Modifier.size(18.dp).offset(x = 1.dp))
            }
        }
    }
}

/**
 * Covers fanned like a hand of cards. They deal in one after another; under the finger the fan opens
 * a little wider. With no covers yet the fan is a quiet set of rings.
 */
@Composable
internal fun CoverFan(tracks: List<CoreTrackView>, spread: Float, ink: Color, modifier: Modifier = Modifier, side: Dp = 62.dp) {
    val motion = rememberMotionEnabled()
    val deal = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(tracks.isNotEmpty()) { if (tracks.isNotEmpty()) deal.animateTo(1f, tween(900, easing = EchoEase.Expo)) }
    Box(modifier.size(width = side * 2.1f, height = side * 1.25f)) {
        if (tracks.isEmpty()) Canvas(Modifier.matchParentSize()) {
            val r = size.height / 2f
            drawEchoRings(Offset(size.width - r, r), r * 0.3f, r * 0.24f, 4, ink.copy(alpha = 0.3f), 1.4.dp.toPx())
        }
        else tracks.take(3).reversed().forEachIndexed { i, track ->
            val n = minOf(tracks.size, 3)
            val slot = n - 1 - i // 0 is the front card
            val k = EchoEase.expo((deal.value * 1.4f - slot * 0.2f).coerceIn(0f, 1f))
            val angle = (slot - (n - 1) / 2f) * (9f + 5f * spread)
            Box(Modifier.align(Alignment.CenterEnd).offset(x = -(side * 0.42f) * slot - 6.dp * spread * slot)
                .size(side)
                .graphicsLayer {
                    rotationZ = -angle * k; alpha = k
                    translationY = (1f - k) * 30.dp.toPx(); transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
                }
                .clip(EchoShapes.CoverSmall)) {
                TrackArt(track, Modifier.fillMaxSize(), ContentScale.Crop)
            }
        }
    }
}
