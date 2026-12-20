@file:OptIn(ExperimentalMaterial3Api::class)

package com.twilightecho.android.ui.components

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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.RadioButtonColors
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.SheetState
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldColors
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.*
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
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.twilightecho.android.ui.theme.Echo
import com.twilightecho.android.ui.theme.LocalEchoTone
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin

/*
 * The Echo controls: every everyday control drawn flat in the page's own colours. Opaque sheets
 * with continuous corners, the cover's accent for whatever is on, and springs that land without
 * fuss. Each one keeps its Material counterpart's parameters so a page can switch over without
 * changing what it does.
 */

/** A sheet lifted one step off the page, opaque, for dialogs, menus and bottom sheets. */
@Composable
fun echoSheetColor(): Color {
    val tone = LocalEchoTone.current
    val base = Echo.mix(tone.page, tone.a, if (tone.dark) 0.06f else 0.03f)
    return Echo.mix(base, if (tone.dark) tone.ink else Color.White, if (tone.dark) 0.06f else 0.7f).copy(alpha = 1f)
}

// ---------------------------------------------------------------------------------------------
// Buttons
// ---------------------------------------------------------------------------------------------

/**
 * A text action in the accent. Under the finger a wash pill grows from the middle and the word
 * gives a little; nothing else marks it, so a row of actions stays quiet.
 */
@Composable
fun EchoTextButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    shape: Shape? = null,
    colors: ButtonColors? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val wash by animateFloatAsState(if (pressed && enabled) 1f else 0f,
        if (motion) spring(dampingRatio = 0.7f, stiffness = 700f) else snap(), label = "textActionWash")
    val ink = colors?.contentColor?.takeIf { it.isSpecified && it != Color.Unspecified } ?: tone.accent
    val fg by animateColorAsState(if (enabled) ink else tone.mute.copy(alpha = 0.6f), tween(180), label = "textActionInk")
    val washColor = tone.wash.copy(alpha = (tone.wash.alpha * 1.9f).coerceAtMost(0.34f))
    Row(modifier.minimumInteractiveComponentSize().heightIn(min = 40.dp)
        .tactilePress(interaction, 0.95f, enabled)
        .drawBehind {
            if (wash <= 0.01f) return@drawBehind
            val w = size.width * (0.72f + 0.28f * wash); val h = size.height * (0.7f + 0.3f * wash)
            drawRoundRect(washColor.copy(alpha = washColor.alpha * wash), Offset((size.width - w) / 2, (size.height - h) / 2),
                Size(w, h), CornerRadius(h / 2))
        }
        .clip(shape ?: EchoShapes.Pill)
        .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, color = fg)) { content() }
        }
    }
}

enum class EchoButtonKind { Solid, Tonal, Quiet }

/** A pill button: solid accent, the accent's wash, or a quiet ink sheet. */
@Composable
fun EchoPillButton(
    onClick: () -> Unit,
    kind: EchoButtonKind,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    colors: ButtonColors? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
    interactionSource: MutableInteractionSource? = null,
    content: @Composable RowScope.() -> Unit
) {
    val tone = LocalEchoTone.current
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val (bgTarget, fgTarget) = when (kind) {
        EchoButtonKind.Solid -> tone.accent to tone.onAccent
        EchoButtonKind.Tonal -> (if (pressed) tone.accent else tone.wash.copy(alpha = tone.wash.alpha * 1.6f)) to
            (if (pressed) tone.onAccent else tone.accent)
        EchoButtonKind.Quiet -> (if (pressed) tone.ink.copy(alpha = 0.14f) else tone.ink.copy(alpha = 0.07f)) to tone.ink
    }
    val customBg = colors?.containerColor?.takeIf { it.isSpecified && it.alpha > 0f && kind == EchoButtonKind.Solid }
    val customFg = colors?.contentColor?.takeIf { it.isSpecified }
    val bg by animateColorAsState((customBg ?: bgTarget).let { if (enabled) it else it.copy(alpha = it.alpha * 0.35f) },
        tween(200), label = "pillBg")
    val fg by animateColorAsState((customFg ?: fgTarget).let { if (enabled) it else it.copy(alpha = 0.5f) },
        tween(200), label = "pillFg")
    Row(modifier.minimumInteractiveComponentSize().heightIn(min = 44.dp)
        .tactilePress(interaction, 0.95f, enabled)
        .clip(EchoShapes.Pill).background(bg)
        .clickable(interaction, indication = null, enabled = enabled, role = Role.Button, onClick = onClick)
        .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold, color = fg)) { content() }
        }
    }
}

@Composable
fun EchoButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape? = null,
    colors: ButtonColors? = null, border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
    interactionSource: MutableInteractionSource? = null, content: @Composable RowScope.() -> Unit) =
    EchoPillButton(onClick, EchoButtonKind.Solid, modifier, enabled, colors, contentPadding, interactionSource, content)

@Composable
fun EchoTonalButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape? = null,
    colors: ButtonColors? = null, border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
    interactionSource: MutableInteractionSource? = null, content: @Composable RowScope.() -> Unit) =
    EchoPillButton(onClick, EchoButtonKind.Tonal, modifier, enabled, colors, contentPadding, interactionSource, content)

@Composable
fun EchoQuietButton(onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, shape: Shape? = null,
    colors: ButtonColors? = null, border: BorderStroke? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
    interactionSource: MutableInteractionSource? = null, content: @Composable RowScope.() -> Unit) =
    EchoPillButton(onClick, EchoButtonKind.Quiet, modifier, enabled, colors, contentPadding, interactionSource, content)

// ---------------------------------------------------------------------------------------------
// Dialog and sheets
// ---------------------------------------------------------------------------------------------

/**
 * A dialog as one lifted sheet with continuous corners. It rises and settles on a spring, a soft
 * pool of the cover's colour lighting its top; the actions sit at the foot.
 */
@Composable
fun EchoDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: @Composable (() -> Unit)? = null,
    icon: @Composable (() -> Unit)? = null,
    title: @Composable (() -> Unit)? = null,
    text: @Composable (() -> Unit)? = null,
    shape: Shape? = null,
    containerColor: Color? = null,
    iconContentColor: Color? = null,
    titleContentColor: Color? = null,
    textContentColor: Color? = null,
    tonalElevation: Dp = 0.dp,
    properties: DialogProperties = DialogProperties()
) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val sheet = echoSheetColor()
    val maxHeight = (LocalConfiguration.current.screenHeightDp * 0.86f).dp
    Dialog(onDismissRequest, DialogProperties(dismissOnBackPress = properties.dismissOnBackPress,
        dismissOnClickOutside = properties.dismissOnClickOutside, securePolicy = properties.securePolicy,
        usePlatformDefaultWidth = false)) {
        val rise = remember { Animatable(if (motion) 0f else 1f) }
        val fade = remember { Animatable(if (motion) 0f else 1f) }
        LaunchedEffect(Unit) { rise.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 420f)) }
        LaunchedEffect(Unit) { fade.animateTo(1f, tween(220)) }
        Box(Modifier.fillMaxWidth().padding(horizontal = 22.dp), contentAlignment = Alignment.Center) {
            Box(modifier.widthIn(max = 460.dp).fillMaxWidth().heightIn(max = maxHeight)
                .graphicsLayer {
                    val k = rise.value
                    alpha = fade.value
                    val s = 0.9f + 0.1f * k; scaleX = s; scaleY = s
                    translationY = 36.dp.toPx() * (1f - k)
                }
                // Shapes and colours passed by older call sites are Material leftovers: every dialog is the same sheet.
                .clip(EchoShapes.Dialog).background(sheet)) {
                Canvas(Modifier.matchParentSize()) {
                    val glow = tone.a.copy(alpha = if (tone.dark) 0.2f else 0.12f)
                    drawRect(Brush.radialGradient(0f to glow, 1f to Color.Transparent,
                        center = Offset(size.width * 0.85f, 0f), radius = size.width * 0.8f))
                }
                Column(Modifier.padding(start = 24.dp, end = 16.dp, top = 26.dp, bottom = 14.dp)) {
                    if (icon != null) Box(Modifier.padding(bottom = 14.dp)) {
                        CompositionLocalProvider(LocalContentColor provides (iconContentColor ?: tone.accent)) { icon() }
                    }
                    if (title != null) Box(Modifier.padding(end = 8.dp)) {
                        CompositionLocalProvider(LocalContentColor provides (titleContentColor ?: tone.ink)) {
                            ProvideTextStyle(MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold,
                                letterSpacing = (-0.4).sp, color = titleContentColor ?: tone.ink)) { title() }
                        }
                    }
                    if (text != null) Box(Modifier.weight(1f, fill = false).padding(top = 10.dp, end = 8.dp)) {
                        CompositionLocalProvider(LocalContentColor provides (textContentColor ?: tone.ink.copy(alpha = 0.78f))) {
                            ProvideTextStyle(MaterialTheme.typography.bodyLarge.copy(color = textContentColor ?: tone.ink.copy(alpha = 0.78f))) { text() }
                        }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically) {
                        dismissButton?.invoke()
                        Spacer(Modifier.width(4.dp))
                        confirmButton()
                    }
                }
            }
        }
    }
}

/** The grip of a sheet: one short rounded bar. */
@Composable
fun EchoSheetHandle(modifier: Modifier = Modifier) {
    val tone = LocalEchoTone.current
    Box(modifier.padding(top = 12.dp, bottom = 8.dp).size(width = 38.dp, height = 5.dp)
        .clip(EchoShapes.Pill).background(tone.ink.copy(alpha = if (tone.dark) 0.24f else 0.18f)))
}

/** A bottom sheet of lifted paper with continuous top corners. */
@Composable
fun EchoSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    shape: Shape? = null,
    containerColor: Color? = null,
    contentColor: Color? = null,
    tonalElevation: Dp = 0.dp,
    dragHandle: @Composable (() -> Unit)? = { EchoSheetHandle() },
    content: @Composable ColumnScope.() -> Unit
) {
    val tone = LocalEchoTone.current
    ModalBottomSheet(onDismissRequest = onDismissRequest, modifier = modifier, sheetState = sheetState,
        shape = EchoShapes.Sheet, containerColor = echoSheetColor(),
        contentColor = contentColor ?: tone.ink, tonalElevation = 0.dp,
        scrimColor = Color.Black.copy(alpha = if (tone.dark) 0.56f else 0.32f), dragHandle = dragHandle, content = content)
}

/** A dropdown on lifted paper, edged by a hairline instead of a shadow. */
@Composable
fun EchoMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    offset: DpOffset = DpOffset(0.dp, 0.dp),
    shape: Shape? = null,
    containerColor: Color? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val tone = LocalEchoTone.current
    DropdownMenu(expanded, onDismissRequest, modifier, offset, shape = SmoothCornerShape(20.dp),
        containerColor = echoSheetColor(), tonalElevation = 0.dp, shadowElevation = 0.dp,
        border = BorderStroke(0.5.dp, tone.hair), content = content)
}

/** A hairline in the page's ink. */
@Composable
fun EchoDivider(modifier: Modifier = Modifier, thickness: Dp = 0.5.dp, color: Color = Color.Unspecified) {
    val tone = LocalEchoTone.current
    Box(modifier.fillMaxWidth().height(thickness).background(tone.hair))
}

// ---------------------------------------------------------------------------------------------
// Toggles
// ---------------------------------------------------------------------------------------------

/**
 * A flat switch. The disc runs across on a spring and stretches into a pill while it travels; once
 * on, a tick draws itself inside it in the accent.
 */
@Composable
fun EchoSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    modifier: Modifier = Modifier,
    thumbContent: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    colors: SwitchColors? = null,
    interactionSource: MutableInteractionSource? = null
) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pos by animateFloatAsState(if (checked) 1f else 0f,
        if (motion) spring(dampingRatio = 0.62f, stiffness = 520f) else snap(), label = "switchPos")
    val travel by animateFloatAsState(if (checked) 1f else 0f, tween(if (motion) 300 else 0, easing = LinearEasing), label = "switchTravel")
    val tick by animateFloatAsState(if (checked) 1f else 0f, tween(if (motion) 360 else 0, delayMillis = if (checked && motion) 120 else 0,
        easing = EchoEase.Quart), label = "switchTick")
    val squeeze by animateFloatAsState(if (pressed) 1f else 0f, if (motion) spring(0.6f, 700f) else snap(), label = "switchSqueeze")
    val track by animateColorAsState(if (checked) tone.accent else tone.ink.copy(alpha = if (tone.dark) 0.16f else 0.12f),
        tween(if (motion) 240 else 0), label = "switchTrack")
    val knob by animateColorAsState(if (checked) tone.onAccent else tone.ink.copy(alpha = 0.72f), tween(if (motion) 240 else 0), label = "switchKnob")
    val accent = tone.accent
    val toggle = if (onCheckedChange != null) Modifier.toggleable(checked, interaction, null, enabled, Role.Switch, onCheckedChange) else Modifier
    Box(modifier.minimumInteractiveComponentSize().then(toggle)
        .graphicsLayer { alpha = if (enabled) 1f else 0.4f }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(width = 50.dp, height = 30.dp)) {
            drawRoundRect(track, cornerRadius = CornerRadius(size.height / 2))
            val pad = 4.dp.toPx()
            val d = size.height - pad * 2
            val stretch = (sin(PI.toFloat() * travel) * 7.dp.toPx()) + squeeze * 5.dp.toPx()
            val w = d + stretch
            val left = pad + (size.width - pad * 2 - w) * pos
            drawRoundRect(knob, Offset(left, pad), Size(w, d), CornerRadius(d / 2))
            if (tick > 0.01f) {
                val c = Offset(left + w / 2, size.height / 2); val s = d * 0.5f
                val p = arrayOf(Offset(c.x - s * 0.42f, c.y + s * 0.02f), Offset(c.x - s * 0.1f, c.y + s * 0.34f), Offset(c.x + s * 0.46f, c.y - s * 0.3f))
                val l1 = (p[1] - p[0]).getDistance(); val l2 = (p[2] - p[1]).getDistance()
                val dist = tick * (l1 + l2)
                val path = Path().apply {
                    moveTo(p[0].x, p[0].y)
                    if (dist <= l1) lineTo(p[0].x + (p[1].x - p[0].x) * dist / l1, p[0].y + (p[1].y - p[0].y) * dist / l1)
                    else { lineTo(p[1].x, p[1].y); val f = (dist - l1) / l2; lineTo(p[1].x + (p[2].x - p[1].x) * f, p[1].y + (p[2].y - p[1].y) * f) }
                }
                drawPath(path, accent, style = Stroke(2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
            }
        }
    }
}

/** A rounded square that fills with the accent on a small overshoot while its tick draws itself. */
@Composable
fun EchoCheckbox(checked: Boolean, onCheckedChange: ((Boolean) -> Unit)?, modifier: Modifier = Modifier,
    enabled: Boolean = true, colors: CheckboxColors? = null, interactionSource: MutableInteractionSource? = null) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val fill by animateFloatAsState(if (checked) 1f else 0f, tween(if (motion) 420 else 0, easing = EchoEase.Back), label = "checkFill")
    val tick by animateFloatAsState(if (checked) 1f else 0f, tween(if (motion) 320 else 0, delayMillis = if (checked && motion) 90 else 0,
        easing = EchoEase.Quart), label = "checkTick")
    val toggle = if (onCheckedChange != null) Modifier.toggleable(checked, interaction, null, enabled, Role.Checkbox, onCheckedChange) else Modifier
    Box(modifier.minimumInteractiveComponentSize().then(toggle).tactilePress(interaction, 0.88f, enabled)
        .graphicsLayer { alpha = if (enabled) 1f else 0.4f }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(22.dp)) {
            Canvas(Modifier.matchParentSize()) {
                val r = CornerRadius(7.dp.toPx())
                drawRoundRect(tone.ink.copy(alpha = 0.4f * (1f - fill.coerceIn(0f, 1f))), cornerRadius = r, style = Stroke(1.8.dp.toPx()))
                if (fill > 0.01f) {
                    val k = fill.coerceAtLeast(0f); val w = size.width * k; val h = size.height * k
                    drawRoundRect(tone.accent, Offset((size.width - w) / 2, (size.height - h) / 2), Size(w, h), r)
                }
            }
            TickMark(tone.onAccent, tick, Modifier.matchParentSize(), 2.2.dp)
        }
    }
}

/** A ring whose centre pops in as a disc when chosen. */
@Composable
fun EchoRadio(selected: Boolean, onClick: (() -> Unit)?, modifier: Modifier = Modifier, enabled: Boolean = true,
    colors: RadioButtonColors? = null, interactionSource: MutableInteractionSource? = null) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val dot by animateFloatAsState(if (selected) 1f else 0f, tween(if (motion) 460 else 0, easing = EchoEase.Back), label = "radioDot")
    val ring by animateColorAsState(if (selected) tone.accent else tone.ink.copy(alpha = 0.4f), tween(200), label = "radioRing")
    val pick = if (onClick != null) Modifier.selectable(selected, interaction, null, enabled, Role.RadioButton, onClick) else Modifier
    Box(modifier.minimumInteractiveComponentSize().then(pick).tactilePress(interaction, 0.88f, enabled)
        .graphicsLayer { alpha = if (enabled) 1f else 0.4f }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(22.dp)) {
            val r = size.minDimension / 2
            drawCircle(ring, r - 1.dp.toPx(), style = Stroke(1.8.dp.toPx()))
            if (dot > 0.01f) drawCircle(tone.accent, (r - 5.dp.toPx()) * dot.coerceAtLeast(0f))
        }
    }
}

/** A pill chip: the accent when chosen, a quiet ink sheet otherwise. */
@Composable
fun EchoFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    label: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    shape: Shape? = null,
    colors: SelectableChipColors? = null,
    border: BorderStroke? = null,
    interactionSource: MutableInteractionSource? = null
) {
    val tone = LocalEchoTone.current
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val bg by animateColorAsState(if (selected) tone.accent else tone.ink.copy(alpha = 0.07f), tween(220), label = "chipBg")
    val fg by animateColorAsState(if (selected) tone.onAccent else tone.ink.copy(alpha = 0.86f), tween(220), label = "chipFg")
    Row(modifier.minimumInteractiveComponentSize().tactilePress(interaction, 0.94f, enabled)
        .clip(RoundedCornerShape(50)).background(if (enabled) bg else bg.copy(alpha = bg.alpha * 0.4f))
        .selectable(selected, interaction, null, enabled, Role.Checkbox, onClick)
        .heightIn(min = 36.dp).padding(horizontal = 14.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        CompositionLocalProvider(LocalContentColor provides fg) {
            ProvideTextStyle(MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold, color = fg)) {
                leadingIcon?.invoke(); label(); trailingIcon?.invoke()
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Slider
// ---------------------------------------------------------------------------------------------

/**
 * A flat slider: a rounded line filled with the accent up to a disc. Under the finger the disc
 * grows inside a soft halo; steps show as small marks along the line.
 */
@Composable
fun EchoSlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    colors: SliderColors? = null,
    interactionSource: MutableInteractionSource? = null
) {
    val tone = LocalEchoTone.current
    val motion = rememberMotionEnabled()
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val dragged by interaction.collectIsDraggedAsState()
    val active = pressed || dragged
    val grow by animateFloatAsState(if (active) 1f else 0f, if (motion) spring(0.58f, 600f) else snap(), label = "sliderGrow")
    val span = (valueRange.endInclusive - valueRange.start).takeIf { it > 0f } ?: 1f
    Slider(value = value, onValueChange = onValueChange, modifier = modifier, enabled = enabled,
        onValueChangeFinished = onValueChangeFinished, interactionSource = interaction, steps = steps, valueRange = valueRange,
        thumb = {
            Canvas(Modifier.size(28.dp)) {
                val fill = if (enabled) tone.accent else tone.mute
                if (grow > 0.01f) drawCircle(fill.copy(alpha = 0.22f * grow), (10f + 6f * grow).dp.toPx())
                drawCircle(fill, (8.5f + 2.5f * grow).dp.toPx())
            }
        },
        track = {
            Canvas(Modifier.fillMaxWidth().height(14.dp)) {
                val f = ((value - valueRange.start) / span).coerceIn(0f, 1f)
                val h = (4.5f + 1.5f * grow).dp.toPx(); val y = size.height / 2
                drawLine(tone.ink.copy(alpha = if (tone.dark) 0.16f else 0.12f), Offset(h / 2, y), Offset(size.width - h / 2, y), h, StrokeCap.Round)
                if (f > 0f) drawLine(if (enabled) tone.accent else tone.mute, Offset(h / 2, y),
                    Offset(h / 2 + (size.width - h) * f, y), h, StrokeCap.Round)
                if (steps in 1..40) for (i in 1..steps) {
                    val x = h / 2 + (size.width - h) * i / (steps + 1f)
                    drawCircle(if (i / (steps + 1f) <= f) tone.onAccent.copy(alpha = 0.7f) else tone.ink.copy(alpha = 0.32f), 1.4.dp.toPx(), Offset(x, y))
                }
            }
        })
}

// ---------------------------------------------------------------------------------------------
// Progress
// ---------------------------------------------------------------------------------------------

/**
 * Waiting, in a line: a segment whose head runs ahead of its tail, so it stretches across the track
 * and gathers itself at the far end before starting again.
 */
@Composable
fun EchoProgressLine(modifier: Modifier = Modifier, color: Color = Color.Unspecified, trackColor: Color = Color.Unspecified,
    strokeCap: StrokeCap = StrokeCap.Round) {
    val tone = LocalEchoTone.current
    val ink = if (color.isSpecified) color else tone.accent
    val track = if (trackColor.isSpecified) trackColor else ink.copy(alpha = 0.16f)
    val motion = rememberMotionEnabled()
    val phase = if (motion) rememberInfiniteTransition(label = "echoLine").animateFloat(0f, 1f,
        infiniteRepeatable(tween(1600, easing = LinearEasing)), label = "echoLinePhase") else null
    Canvas(modifier.fillMaxWidth().height(6.dp)) {
        val h = 4.dp.toPx(); val y = size.height / 2
        drawLine(track, Offset(h / 2, y), Offset(size.width - h / 2, y), h, StrokeCap.Round)
        val p = phase?.value ?: 0.5f
        val head = EchoEase.cubicInOut(p * 1.3f)
        val tail = EchoEase.cubicInOut((p - 0.3f) * 1.3f)
        val x0 = h / 2 + (size.width - h) * tail
        val x1 = h / 2 + (size.width - h) * head
        if (x1 - x0 > 0.5f) drawLine(ink, Offset(x0, y), Offset(x1, y), h, StrokeCap.Round)
    }
}

/** A determinate line: a rounded track filled with the accent. */
@Composable
fun EchoProgressLine(progress: () -> Float, modifier: Modifier = Modifier, color: Color = Color.Unspecified,
    trackColor: Color = Color.Unspecified, strokeCap: StrokeCap = StrokeCap.Round, gapSize: Dp = 0.dp,
    drawStopIndicator: (androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit)? = null) {
    val tone = LocalEchoTone.current
    val ink = if (color.isSpecified) color else tone.accent
    val track = if (trackColor.isSpecified) trackColor else tone.ink.copy(alpha = if (tone.dark) 0.14f else 0.1f)
    val shown by animateFloatAsState(progress().coerceIn(0f, 1f), spring(0.9f, 220f), label = "echoLineProgress")
    Canvas(modifier.fillMaxWidth().height(6.dp)) {
        val h = 4.dp.toPx(); val y = size.height / 2
        drawLine(track, Offset(h / 2, y), Offset(size.width - h / 2, y), h, StrokeCap.Round)
        if (shown > 0f) drawLine(ink, Offset(h / 2, y), Offset(h / 2 + (size.width - h) * shown, y), h, StrokeCap.Round)
    }
}

/** Waiting, in a ring: one arc turning steadily while it lengthens and shortens. */
@Composable
fun EchoSpinner(modifier: Modifier = Modifier, color: Color = Color.Unspecified, strokeWidth: Dp = 3.dp,
    trackColor: Color = Color.Unspecified, strokeCap: StrokeCap = StrokeCap.Round) {
    val tone = LocalEchoTone.current
    val ink = if (color.isSpecified) color else tone.accent
    val motion = rememberMotionEnabled()
    val transition = if (motion) rememberInfiniteTransition(label = "echoSpin") else null
    val turn = transition?.animateFloat(0f, 360f, infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "echoSpinTurn")
    val reach = transition?.animateFloat(0f, 1f, infiniteRepeatable(tween(760, easing = EchoEase.CubicInOut), RepeatMode.Reverse),
        label = "echoSpinReach")
    Canvas(modifier.size(32.dp)) {
        val w = strokeWidth.toPx(); val inset = w / 2
        val arcSize = Size(size.width - w, size.height - w)
        if (trackColor.isSpecified) drawArc(trackColor, 0f, 360f, false, Offset(inset, inset), arcSize, style = Stroke(w))
        val k = reach?.value ?: 0.5f
        val sweep = 36f + 230f * k
        val start = (turn?.value ?: 0f) - 90f + 140f * k
        drawArc(ink, start, sweep, false, Offset(inset, inset), arcSize, style = Stroke(w, cap = StrokeCap.Round))
    }
}

@Composable
fun EchoSpinner(progress: () -> Float, modifier: Modifier = Modifier, color: Color = Color.Unspecified, strokeWidth: Dp = 3.dp,
    trackColor: Color = Color.Unspecified, strokeCap: StrokeCap = StrokeCap.Round) {
    val tone = LocalEchoTone.current
    val ink = if (color.isSpecified) color else tone.accent
    Canvas(modifier.size(32.dp)) {
        val w = strokeWidth.toPx(); val inset = w / 2
        drawArc(tone.ink.copy(alpha = 0.12f), 0f, 360f, false, Offset(inset, inset), Size(size.width - w, size.height - w), style = Stroke(w))
        drawArc(ink, -90f, 360f * progress().coerceIn(0f, 1f), false, Offset(inset, inset), Size(size.width - w, size.height - w),
            style = Stroke(w, cap = StrokeCap.Round))
    }
}

// ---------------------------------------------------------------------------------------------
// Text input
// ---------------------------------------------------------------------------------------------

/** A filled, borderless field on a quiet ink sheet that takes the accent's wash while focused. */
@Composable
fun EchoTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    textStyle: TextStyle = LocalTextStyle.current,
    label: @Composable (() -> Unit)? = null,
    placeholder: @Composable (() -> Unit)? = null,
    leadingIcon: @Composable (() -> Unit)? = null,
    trailingIcon: @Composable (() -> Unit)? = null,
    prefix: @Composable (() -> Unit)? = null,
    suffix: @Composable (() -> Unit)? = null,
    supportingText: @Composable (() -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1,
    interactionSource: MutableInteractionSource? = null,
    shape: Shape? = null,
    colors: TextFieldColors? = null
) {
    val tone = LocalEchoTone.current
    val interaction = interactionSource ?: remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val ring by animateFloatAsState(if (focused) 1f else 0f, tween(220), label = "fieldRing")
    val error = MaterialTheme.colorScheme.error
    val fieldShape = EchoShapes.Field
    TextField(value = value, onValueChange = onValueChange,
        modifier = modifier.border(1.2.dp, (if (isError) error else tone.accent).copy(alpha = 0.7f * ring), fieldShape),
        enabled = enabled, readOnly = readOnly, textStyle = textStyle, label = label, placeholder = placeholder,
        leadingIcon = leadingIcon, trailingIcon = trailingIcon, prefix = prefix, suffix = suffix, supportingText = supportingText,
        isError = isError, visualTransformation = visualTransformation, keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions, singleLine = singleLine, maxLines = maxLines, minLines = minLines,
        interactionSource = interaction, shape = fieldShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Echo.mix(tone.page, tone.accent, if (tone.dark) 0.12f else 0.07f),
            unfocusedContainerColor = tone.ink.copy(alpha = if (tone.dark) 0.07f else 0.05f),
            disabledContainerColor = tone.ink.copy(alpha = 0.04f),
            errorContainerColor = error.copy(alpha = 0.08f),
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent, errorIndicatorColor = Color.Transparent,
            cursorColor = tone.accent, focusedLabelColor = tone.accent, unfocusedLabelColor = tone.mute,
            focusedLeadingIconColor = tone.accent, unfocusedLeadingIconColor = tone.mute,
            focusedTrailingIconColor = tone.ink, unfocusedTrailingIconColor = tone.mute,
            focusedPlaceholderColor = tone.mute, unfocusedPlaceholderColor = tone.mute,
            focusedTextColor = tone.ink, unfocusedTextColor = tone.ink,
            focusedSupportingTextColor = tone.mute, unfocusedSupportingTextColor = tone.mute,
            selectionColors = androidx.compose.foundation.text.selection.TextSelectionColors(tone.accent, tone.accent.copy(alpha = 0.3f))
        ))
}

// ---------------------------------------------------------------------------------------------
// Page furniture
// ---------------------------------------------------------------------------------------------

/**
 * The top of a page opened from another: a quiet back disc on the left, actions on the right, and
 * the page's title fading in at the middle only once the page's own big title has scrolled away.
 */
@Composable
fun EchoTopBar(onBack: (() -> Unit)?, backLabel: String, modifier: Modifier = Modifier, title: String? = null,
    titleShown: Boolean = false, actions: @Composable RowScope.() -> Unit = {}) {
    val shown by animateFloatAsState(if (titleShown) 1f else 0f, tween(260, easing = EchoEase.Quart), label = "barTitle")
    Box(modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp)) {
        Row(Modifier.align(Alignment.CenterStart).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (onBack != null) GlassIconButton(TwilightIcons.ArrowBack, backLabel, onBack)
            Spacer(Modifier.weight(1f))
            actions()
        }
        if (title != null && shown > 0.01f) androidx.compose.material3.Text(title,
            Modifier.align(Alignment.Center).padding(horizontal = 64.dp)
                .graphicsLayer { alpha = shown; translationY = 8.dp.toPx() * (1f - shown) },
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold), maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
}

/** A hairline that fades into the page towards its end: the section rule. */
@Composable
fun EchoDotRule(modifier: Modifier = Modifier) {
    val tone = LocalEchoTone.current
    Canvas(modifier.fillMaxWidth().height(6.dp)) {
        val y = size.height / 2
        drawLine(Brush.horizontalGradient(listOf(tone.hair, tone.hair.copy(alpha = 0f))), Offset(0f, y),
            Offset(size.width, y), 1.dp.toPx())
    }
}

/** Small helper so pages can tell how far a list has scrolled from its top, in pixels. */
fun androidx.compose.foundation.lazy.LazyListState.scrolledPast(index: Int, offsetPx: Int): Boolean =
    firstVisibleItemIndex > index || (firstVisibleItemIndex == index && firstVisibleItemScrollOffset > offsetPx)
