package com.twilightecho.android.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.twilightecho.android.ui.theme.Echo
import com.twilightecho.android.ui.theme.EchoInter
import com.twilightecho.android.ui.theme.LocalEchoTone
import kotlin.math.abs

/** The cover of what is playing. Pages light their paper from it; null keeps the plain stock tone. */
val LocalAmbientArtwork = compositionLocalOf<TrackArtworkVisual?> { null }

/**
 * The type scale beyond Material's: one family of heavy, tightly set titles and quiet supporting
 * lines. Chinese titles carry the hierarchy on their own, so nothing needs a label above it.
 */
object EchoType {
    /** Hero titles: an album on its stage, the greeting. */
    val Display: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.displayMedium.copy(
        fontSize = 34.sp, lineHeight = 40.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.9).sp)
    /** The one title at the top of a page. */
    val PageTitle: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.displaySmall.copy(
        fontSize = 32.sp, lineHeight = 40.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.8).sp)
    /** A section within a page. */
    val Section: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.titleLarge.copy(
        fontSize = 21.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.4).sp)
    /** A card's own title. */
    val CardTitle: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.titleMedium.copy(
        fontWeight = FontWeight.Bold, letterSpacing = (-0.2).sp)
    /** A row's title. */
    val RowTitle: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.titleMedium.copy(
        fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.SemiBold)
    /** Quiet supporting line under a title. */
    val Support: TextStyle @Composable @ReadOnlyComposable get() = MaterialTheme.typography.bodyMedium.copy(
        fontSize = 14.sp, lineHeight = 20.sp)
}

/**
 * Default canvas: flat paper with an afterglow. The cover of what is playing lights the top of the
 * page in two of its colours, as a room keeps the colour of a sunset for a while, and the light
 * follows the record across every page. Custom images and solid colours replace it.
 */
@Composable
fun AmbientBackground(modifier: Modifier = Modifier, artwork: TrackArtworkVisual? = LocalAmbientArtwork.current,
    showBackdrop: Boolean = true, content: @Composable BoxScope.() -> Unit) {
    val base = MaterialTheme.colorScheme.background
    Box(modifier.background(base)) {
        if (showBackdrop && !LocalBackgroundVisuals.current.useCover) CustomBackgroundBackdrop(Modifier.matchParentSize())
        else if (showBackdrop) EchoPaperBackdrop(Modifier.matchParentSize().testTag("echoPaper"))
        CompositionLocalProvider(LocalAmbientArtwork provides artwork) { content() }
    }
}

/** The afterglow: two soft pools of the cover's colours at the top of the page, fading long before the type. */
@Composable
fun EchoPaperBackdrop(modifier: Modifier = Modifier) {
    val tone = LocalEchoTone.current
    val strength = (1.5f - LocalBackgroundVisuals.current.transparency.intValue / 100f).coerceIn(0.2f, 1.5f)
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val first = tone.a.copy(alpha = (if (tone.dark) 0.24f else 0.15f) * strength)
        val second = (if (tone.dark) tone.b else tone.c).copy(alpha = (if (tone.dark) 0.3f else 0.34f) * strength)
        fun pool(color: Color, center: Offset, radius: Float) = drawRect(Brush.radialGradient(
            0f to color, 0.42f to color.copy(alpha = color.alpha * 0.5f), 1f to Color.Transparent,
            center = center, radius = radius))
        pool(second, Offset(w * 0.96f, h * 0.02f), w * 0.85f)
        pool(first, Offset(w * 0.08f, -h * 0.03f), w * 1.05f)
    }
}

/** A grouped container: one flat sheet with continuous corners. */
@Composable
fun GlassCard(modifier: Modifier = Modifier, shape: Shape = EchoShapes.Card,
    onClick: (() -> Unit)? = null, content: @Composable ColumnScope.() -> Unit) {
    val fill = MaterialTheme.colorScheme.surfaceContainer
    if (onClick != null) {
        val interaction = remember { MutableInteractionSource() }
        Column(modifier.tactilePress(interaction, pressedScale = 0.975f)
            .twilightGlass(shape = shape, containerColor = fill, applyAlpha = false)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
            content = content)
    } else {
        Column(modifier.twilightGlass(shape = shape, containerColor = fill, applyAlpha = false), content = content)
    }
}

/** A quiet group label in the page's muted ink. */
@Composable
fun Eyebrow(text: String, modifier: Modifier = Modifier, color: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Text(text, modifier, style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        color = color, maxLines = 1)
}

@Composable
fun QuietIconButton(icon: ImageVector, label: String, onClick: () -> Unit,
    modifier: Modifier = Modifier, tint: Color = MaterialTheme.colorScheme.onSurface,
    enabled: Boolean = true) {
    val interaction = remember { MutableInteractionSource() }
    IconButton(onClick = onClick, modifier = modifier.size(48.dp).tactilePress(interaction, 0.86f, enabled),
        enabled = enabled, interactionSource = interaction) {
        Icon(icon, label, tint = if (enabled) tint else tint.copy(alpha = 0.38f), modifier = Modifier.size(24.dp))
    }
}

/** A flat disc holding an icon, for page headers and over artwork. */
@Composable
fun GlassIconButton(icon: ImageVector, label: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    size: Dp = 40.dp) {
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val tone = LocalEchoTone.current
    val fill by animateColorAsState(if (pressed) tone.ink.copy(alpha = 0.16f) else tone.ink.copy(alpha = 0.07f),
        tween(140), label = "discFill")
    Box(modifier.size(48.dp).tactilePress(interaction, pressedScale = 0.88f)
        .clip(CircleShape)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(size).clip(CircleShape).background(fill), contentAlignment = Alignment.Center) {
            Icon(icon, label, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurface)
        }
    }
}

/** An open chevron pointing forwards: the one mark that says "this opens". */
@Composable
fun ForwardChevron(color: Color, modifier: Modifier = Modifier, stroke: Dp = 2.dp) {
    Canvas(modifier.size(14.dp)) {
        val s = size.minDimension
        val ox = (size.width - s) / 2f; val oy = (size.height - s) / 2f
        val path = Path().apply {
            moveTo(ox + s * 0.36f, oy + s * 0.18f)
            lineTo(ox + s * 0.68f, oy + s * 0.5f)
            lineTo(ox + s * 0.36f, oy + s * 0.82f)
        }
        drawPath(path, color, style = Stroke(stroke.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
}

/**
 * A section title, set large and bold, with an optional quiet action on the right ("全部"), which
 * leans forward under the finger.
 */
@Composable
fun SectionHeading(title: String, actionLabel: String? = null, onAction: () -> Unit = {},
    modifier: Modifier = Modifier) {
    val tone = LocalEchoTone.current
    Row(modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = EchoType.Section, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (actionLabel != null) {
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val ink by animateColorAsState(if (pressed) tone.accent else tone.mute, tween(140), label = "headingAction")
            val lean by animateFloatAsState(if (pressed) 1f else 0f, EchoSpring.press(), label = "headingLean")
            Row(Modifier.clip(EchoShapes.Pill)
                .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onAction)
                .padding(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(actionLabel, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold), color = ink)
                ForwardChevron(ink, Modifier.padding(start = 2.dp).graphicsLayer { translationX = lean * 3.dp.toPx() })
            }
        }
    }
}

/** A section title that opens its full list: the title and a chevron that leans forward under the finger. */
@Composable
fun SectionLink(title: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    trailing: @Composable RowScope.() -> Unit = {}) {
    val tone = LocalEchoTone.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val lean by animateFloatAsState(if (pressed) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 600f), label = "sectionChevron")
    val ink by animateColorAsState(if (pressed) tone.accent else tone.mute, tween(140), label = "sectionChevronInk")
    Row(modifier.fillMaxWidth().heightIn(min = 40.dp), verticalAlignment = Alignment.CenterVertically) {
        // Everything up to the trailing action opens the section, not just the words.
        Row(Modifier.weight(1f).heightIn(min = 48.dp).clip(EchoShapes.Field)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = EchoType.Section, maxLines = 1)
            ForwardChevron(ink, Modifier.padding(start = 4.dp, top = 2.dp).size(16.dp)
                .graphicsLayer { translationX = lean * 5.dp.toPx() }, stroke = 2.4.dp)
        }
        trailing()
    }
}

/** Page title: one heavy line that rises into place, a quiet line beneath. */
@Composable
fun PageHeading(title: String, subtitle: String? = null, modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {}) {
    Row(modifier.fillMaxWidth().padding(top = 14.dp, bottom = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).echoRise(0, 14.dp)) {
            Text(title, style = EchoType.PageTitle)
            if (subtitle != null) Text(subtitle, Modifier.padding(top = 2.dp), style = EchoType.Support
                .copy(fontWeight = FontWeight.Medium), color = LocalEchoTone.current.mute, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        trailing()
    }
}

/**
 * Nothing to show yet: the subject's icon on an accent disc, echoing slowly outwards, and one plain
 * sentence.
 */
@Composable
fun EmptyState(title: String, message: String, icon: ImageVector = TwilightIcons.MusicNote,
    modifier: Modifier = Modifier, actionLabel: String? = null, onAction: () -> Unit = {}) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val pop = remember { Animatable(if (motion) 0f else 1f) }
    LaunchedEffect(Unit) { pop.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = 380f)) }
    Column(modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(148.dp), contentAlignment = Alignment.Center) {
            EchoRings(tone.accent.copy(alpha = 0.55f), Modifier.fillMaxSize(), count = 4, strokeWidth = 1.4.dp,
                periodMillis = 3600, innerFraction = 0.4f)
            Box(Modifier.size(60.dp).graphicsLayer { scaleX = pop.value; scaleY = pop.value }
                .clip(CircleShape).background(tone.accent), contentAlignment = Alignment.Center) {
                Icon(icon, null, tint = tone.onAccent, modifier = Modifier.size(26.dp))
            }
        }
        Text(title, style = EchoType.CardTitle.copy(fontSize = 19.sp), textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp))
        Text(message, style = EchoType.Support, color = tone.mute, textAlign = TextAlign.Center)
        if (actionLabel != null) PillButton(actionLabel, onAction, Modifier.padding(top = 10.dp))
    }
}

/**
 * The call to action: a solid accent pill. The tonal pill is the accent's wash with accent type,
 * deepening into the full accent under the finger.
 */
@Composable
fun PillButton(label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null,
    enabled: Boolean = true, tonal: Boolean = false) {
    val tone = LocalEchoTone.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val solid = !tonal || pressed
    val targetContainer = if (solid) MaterialTheme.colorScheme.primary else tone.wash.copy(alpha = tone.wash.alpha * 1.6f)
    val targetContent = if (solid) MaterialTheme.colorScheme.onPrimary else tone.accent
    val container by animateColorAsState(if (enabled) targetContainer else targetContainer.copy(alpha = 0.3f), tween(180), label = "pillBtnBg")
    val content by animateColorAsState(if (enabled) targetContent else targetContent.copy(alpha = 0.5f), tween(180), label = "pillBtnFg")
    Row(modifier.heightIn(min = 48.dp).tactilePress(interaction, pressedScale = 0.95f, enabled = enabled)
        .clip(EchoShapes.Pill)
        .background(container)
        .clickable(interactionSource = interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(horizontal = 22.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        if (icon != null) Icon(icon, null, Modifier.padding(end = 8.dp).size(18.dp), tint = content)
        Text(label, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold), color = content, maxLines = 1)
    }
}

/**
 * Scrollable tabs over one sliding pill. The pill's leading edge runs ahead of its trailing edge, so
 * it stretches towards the new tab and gathers itself there.
 */
@Composable
fun <T> PillTabs(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit,
    modifier: Modifier = Modifier, tag: (T) -> String = { "" }) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val bounds = remember(options) { mutableStateListOf<Rect?>().apply { repeat(options.size) { add(null) } } }
    val index = options.indexOf(selected)
    val target = bounds.getOrNull(index)
    val lead = spring<Float>(dampingRatio = 0.74f, stiffness = 820f)
    val trail = spring<Float>(dampingRatio = 0.86f, stiffness = 260f)
    var placed by remember { mutableStateOf(false) }
    var shownIndex by remember { mutableIntStateOf(index) }
    var goingRight by remember { mutableStateOf(true) }
    if (index != shownIndex) { goingRight = index > shownIndex; shownIndex = index }
    val snapNow = !motion || !placed
    val left by animateFloatAsState(target?.left ?: 0f, if (snapNow) snap() else if (goingRight) trail else lead, label = "pillLeft")
    val right by animateFloatAsState(target?.right ?: 0f, if (snapNow) snap() else if (goingRight) lead else trail, label = "pillRight")
    LaunchedEffect(target != null) { if (target != null) { kotlinx.coroutines.delay(32); placed = true } }
    Row(modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp)
        .drawBehind {
            if (target == null || right - left < 1f) return@drawBehind
            drawRoundRect(tone.accent, Offset(left, target.top), Size(right - left, target.height), CornerRadius(target.height / 2))
        },
        horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        options.forEachIndexed { i, option ->
            val active = option == selected
            val interaction = remember { MutableInteractionSource() }
            val fg by animateColorAsState(if (active) tone.onAccent else tone.mute, tween(200), label = "pillFg")
            Text(label(option), style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                color = fg, maxLines = 1,
                modifier = Modifier.tactilePress(interaction, pressedScale = 0.94f)
                    .onGloballyPositioned { c ->
                        val p = c.positionInParent()
                        bounds[i] = Rect(p, Size(c.size.width.toFloat(), c.size.height.toFloat()))
                    }
                    .clip(EchoShapes.Pill)
                    .clickable(interactionSource = interaction, indication = null, role = Role.Tab) { onSelect(option) }
                    .then(if (tag(option).isNotEmpty()) Modifier.testTag(tag(option)) else Modifier)
                    .heightIn(min = 40.dp).padding(horizontal = 18.dp, vertical = 10.dp))
        }
    }
}

/** A swatch from [EchoSwatch], lifted for night paper when the page is dark. */
@Composable
@ReadOnlyComposable
fun swatch(index: Int): Color = EchoSwatch.color(index, LocalEchoTone.current.dark)

/** A continuous-cornered square holding an icon, used at the start of settings rows and cards. */
@Composable
fun IconTile(icon: ImageVector, modifier: Modifier = Modifier, size: Dp = 40.dp,
    container: Color = MaterialTheme.colorScheme.primaryContainer, content: Color = MaterialTheme.colorScheme.onPrimaryContainer) {
    val shape = remember(size) { SmoothCornerShape(size * 0.3f) }
    Box(modifier.size(size).clip(shape).background(container), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(size * 0.52f), tint = content)
    }
}

/** A grouped list of rows on one flat sheet, its title a quiet line above. */
@Composable
fun SettingsGroup(modifier: Modifier = Modifier, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    val tone = LocalEchoTone.current
    Column(modifier.fillMaxWidth()) {
        if (title != null) Text(title, Modifier.padding(start = 6.dp, bottom = 9.dp),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = tone.mute)
        GlassCard(Modifier.fillMaxWidth(), EchoShapes.Card, content = content)
    }
}

/**
 * One settings row. With [iconColor] the icon sits white on a solid swatch, so a long list can be
 * told apart at a glance; without it the icon takes the accent's wash.
 */
@Composable
fun SettingsItem(icon: ImageVector?, title: String, subtitle: String? = null, modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null, trailing: @Composable (() -> Unit)? = null, iconColor: Color? = null) {
    val tone = LocalEchoTone.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val lean by animateFloatAsState(if (pressed) 1f else 0f, spring(dampingRatio = 0.6f, stiffness = 600f), label = "itemChevron")
    val wash by animateColorAsState(if (pressed) tone.ink.copy(alpha = 0.06f) else tone.ink.copy(alpha = 0f), tween(120), label = "itemWash")
    Row(modifier.fillMaxWidth()
        .then(if (onClick != null) Modifier.clickable(interactionSource = interaction, indication = null, onClick = onClick) else Modifier)
        .drawBehind { if (wash.alpha > 0.001f) drawRect(wash) }
        .heightIn(min = 62.dp).padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            if (iconColor != null) IconTile(icon, Modifier.padding(end = 14.dp), size = 36.dp, container = iconColor, content = Color.White)
            else IconTile(icon, Modifier.padding(end = 14.dp), size = 36.dp)
        }
        Column(Modifier.weight(1f)) {
            Text(title, style = EchoType.RowTitle)
            if (subtitle != null) SupportingText(subtitle, Modifier.padding(top = 2.dp), maxLines = 2)
        }
        if (trailing != null) trailing()
        else if (onClick != null) ForwardChevron(if (pressed) tone.accent else tone.mute,
            Modifier.padding(start = 8.dp).graphicsLayer { translationX = lean * 4.dp.toPx() })
    }
}

/** A small flat label, e.g. "FLAC 24/96" or a status; the highlighted one sits on the accent's wash. */
@Composable
fun TagChip(text: String, modifier: Modifier = Modifier, highlighted: Boolean = false) {
    val tone = LocalEchoTone.current
    val bg by animateColorAsState(if (highlighted) tone.wash.copy(alpha = tone.wash.alpha * 1.5f) else tone.ink.copy(alpha = 0.07f),
        tween(200), label = "tagBg")
    val fg by animateColorAsState(if (highlighted) tone.accent else tone.mute, tween(200), label = "tagFg")
    Text(text, modifier.clip(EchoShapes.Pill).background(bg).padding(horizontal = 10.dp, vertical = 3.dp),
        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold), color = fg, maxLines = 1)
}

/**
 * Square or round artwork with title and subtitle beneath. Flat: no border, no shadow. Until a real
 * cover arrives the tile is a small composition in the page colours: a gradient, the title's
 * initial and an echo leaving the corner.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun ArtworkTile(artwork: TrackArtworkVisual, title: String, subtitle: String?, onClick: () -> Unit,
    modifier: Modifier = Modifier, round: Boolean = false, centered: Boolean = false,
    onLongClick: (() -> Unit)? = null, onLongClickLabel: String? = null, badge: String? = null) {
    val shape = if (round) CircleShape else EchoShapes.Cover
    val interaction = remember { MutableInteractionSource() }
    val haptics = LocalHapticFeedback.current
    val click = if (onLongClick == null) {
        Modifier.clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
    } else {
        Modifier.combinedClickable(interactionSource = interaction, indication = null,
            role = Role.Button, onClick = onClick, onLongClickLabel = onLongClickLabel,
            onLongClick = {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                onLongClick()
            })
    }
    val pressed by interaction.collectIsPressedAsState()
    val tone = LocalEchoTone.current
    val dim by animateFloatAsState(if (pressed) 0.16f else 0f, tween(120), label = "tileDim")
    Column(modifier.tactilePress(interaction, pressedScale = 0.95f)
        .then(click)
        .padding(bottom = 6.dp),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(shape)) {
            if (artwork.isRealEmbeddedArt) ArtworkImage(artwork, Modifier.matchParentSize(), ContentScale.Crop)
            else ArtworkComposition(title, Modifier.matchParentSize())
            if (dim > 0f) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = dim)))
            if (badge != null) Text(badge,
                Modifier.align(Alignment.TopStart).padding(8.dp).clip(EchoShapes.Pill)
                    .background(tone.accent).padding(horizontal = 9.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold), color = tone.onAccent, maxLines = 1)
        }
        Text(title, style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold), maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 10.dp),
            textAlign = if (centered) TextAlign.Center else TextAlign.Start)
        if (subtitle != null) SupportingText(subtitle, Modifier.padding(top = 1.dp), maxLines = 1)
    }
}

/**
 * A flat composition standing in for a missing cover: two of the page's colours run corner to corner,
 * the title's initial sits large at the top, and rings leave the opposite corner.
 */
@Composable
fun ArtworkComposition(title: String, modifier: Modifier = Modifier) {
    val tone = LocalEchoTone.current
    val i = abs(title.hashCode())
    val (fill, on) = tone.set(i)
    val second = Echo.mix(fill, tone.set(i + 1).first, 0.6f)
    BoxWithConstraints(modifier.drawBehind {
        drawRect(Brush.linearGradient(listOf(fill, second), start = Offset.Zero, end = Offset(size.width, size.height)))
        val side = size.minDimension
        drawEchoRings(Offset(size.width * 0.96f, size.height * 0.96f), side * 0.14f, side * 0.15f, 5,
            on.copy(alpha = 0.3f), (side * 0.012f).coerceAtLeast(1f))
    }) {
        val side = minOf(maxWidth, maxHeight)
        Text(initialOf(title), Modifier.padding(start = side * 0.1f, top = side * 0.06f),
            style = TextStyle(fontFamily = EchoInter, fontWeight = FontWeight.Black,
                fontSize = with(LocalDensity.current) { (side * 0.34f).toSp() }, letterSpacing = 0.sp), color = on.copy(alpha = 0.94f))
    }
}

/** The first letter or character of a title, or a note for titles without one. */
fun initialOf(title: String): String =
    title.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "♪"

@Composable
fun ArtworkImage(artwork: TrackArtworkVisual, modifier: Modifier = Modifier,
    contentScale: ContentScale = ContentScale.Fit, description: String? = null) {
    androidx.compose.foundation.Image(bitmap = artwork.imageBitmap, contentDescription = description,
        contentScale = contentScale, modifier = modifier)
}

@Composable
fun SupportingText(text: String, modifier: Modifier = Modifier, maxLines: Int = Int.MAX_VALUE) {
    Text(text, modifier, style = EchoType.Support,
        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = maxLines, overflow = TextOverflow.Ellipsis)
}

/** Hairline used around inputs and secondary cards. */
val HairlineBorder: BorderStroke @Composable get() = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))

fun formatDurationSeconds(seconds: Double): String {
    val total = if (seconds.isFinite()) seconds.coerceAtLeast(0.0).toLong() else 0L
    return String.format(java.util.Locale.US, "%d:%02d", total / 60, total % 60)
}
