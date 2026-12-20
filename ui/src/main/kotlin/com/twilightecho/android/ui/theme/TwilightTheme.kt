package com.twilightecho.android.ui.theme

import android.os.Build
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.animation.core.Animatable
import com.twilightecho.android.ui.R
import com.twilightecho.android.ui.components.EchoEase
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.twilightecho.android.coreclient.ThemeMode
import com.twilightecho.android.ui.components.LocalMotionEnabled
import com.twilightecho.android.ui.components.rememberMotionEnabled

/** Fixed colors that do not follow the cover: status signals and the deep stage behind artwork. */
object TwilightTokens {
    val SignalLive = Color(0xFF8BE0A4)
    val SignalIdle = Color(0xFF6E7380)
    val SignalWarm = Color(0xFFF2C27B)
    val InkDeep = Color(0xFF0B0C10)
    val InkRaised = Color(0xFF1A1C22)
    val FavoriteRose = Color(0xFFFF8FA3)
    val OnStage = Color(0xFFF5F5F7)
}

val LocalTwilightAccents = staticCompositionLocalOf { Monet.accents(Monet.FallbackSeed) }
val LocalContentSurfaceOpacity = staticCompositionLocalOf { 0.86f }
internal val LocalTwilightThemeMode = staticCompositionLocalOf<ThemeMode?> { null }
internal val LocalUseSystemDynamicColor = staticCompositionLocalOf<Boolean?> { null }
internal val LocalTwilightBackgroundColor = staticCompositionLocalOf<Color?> { null }
internal val LocalTwilightCustomAccent = staticCompositionLocalOf<Color?> { null }
internal val LocalTwilightImageBackground = staticCompositionLocalOf { false }

/**
 * Inter, as on the desktop. Latin, figures and punctuation set in Inter; Chinese falls through to the
 * system's CJK face (MiSans on Xiaomi, Noto elsewhere), the same pairing the desktop ships.
 */
val EchoInter = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold),
    Font(R.font.inter_extrabold, FontWeight.ExtraBold),
    Font(R.font.inter_extrabold, FontWeight.Black)
)

private val TwilightSans = EchoInter

/** The cover palette of the page being drawn; see [Echo.tone]. */
val LocalEchoTone = staticCompositionLocalOf {
    Echo.tone(Echo.hueSetFromSeed(null), AppleGrey.Base, AppleGrey.Label, dark = true)
}
internal val LocalEchoHues = staticCompositionLocalOf<List<FloatArray>?> { null }

val TwilightTypography = Typography(
    displayLarge = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.Black,
        fontSize = 48.sp, lineHeight = 52.sp, letterSpacing = (-1.6).sp),
    displayMedium = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.ExtraBold,
        fontSize = 40.sp, lineHeight = 46.sp, letterSpacing = (-1.2).sp),
    displaySmall = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.Bold,
        fontSize = 34.sp, lineHeight = 40.sp, letterSpacing = (-1).sp),
    headlineLarge = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.Bold,
        fontSize = 30.sp, lineHeight = 36.sp, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.Bold,
        fontSize = 25.sp, lineHeight = 32.sp, letterSpacing = (-0.5).sp),
    headlineSmall = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.SemiBold,
        fontSize = 21.sp, lineHeight = 28.sp, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.SemiBold,
        fontSize = 19.sp, lineHeight = 26.sp, letterSpacing = (-0.2).sp),
    titleMedium = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.SemiBold,
        fontSize = 17.sp, lineHeight = 23.sp),
    titleSmall = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.Medium,
        fontSize = 15.sp, lineHeight = 21.sp),
    bodyLarge = TextStyle(fontFamily = TwilightSans, fontSize = 17.sp, lineHeight = 26.sp),
    bodyMedium = TextStyle(fontFamily = TwilightSans, fontSize = 15.sp, lineHeight = 22.sp),
    // Nothing in the app is set smaller than 13sp: tiny captions read as clutter, not refinement.
    bodySmall = TextStyle(fontFamily = TwilightSans, fontSize = 14.sp, lineHeight = 20.sp),
    labelLarge = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.SemiBold,
        fontSize = 15.sp, lineHeight = 21.sp),
    labelMedium = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.Medium,
        fontSize = 14.sp, lineHeight = 19.sp),
    labelSmall = TextStyle(fontFamily = TwilightSans, fontWeight = FontWeight.Medium,
        fontSize = 13.sp, lineHeight = 18.sp)
)

/** Appends OpenType tabular numerals (`tnum`) so timers and audio readouts never jitter. */
val TextStyle.tnum: TextStyle
    get() {
        val existing = fontFeatureSettings?.split(',')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            .orEmpty()
        val merged = if ("tnum" in existing) existing else existing + "tnum"
        return copy(fontFeatureSettings = merged.joinToString(", "))
    }

internal fun sanitizeSurfaceOpacity(opacity: Float, fallback: Float = 0.86f): Float =
    (opacity.takeIf { it.isFinite() } ?: fallback).coerceIn(0.1f, 1f)

/** Shared tabular-numeral styles for timers, durations, indices, and audio parameter readouts. */
object TwilightNumericStyles {
    val Timer: TextStyle
        @Composable get() = MaterialTheme.typography.labelMedium.tnum
    val Readout: TextStyle
        @Composable get() = MaterialTheme.typography.bodyMedium.tnum
    val Duration: TextStyle
        @Composable get() = MaterialTheme.typography.bodySmall.tnum
    val Metric: TextStyle
        @Composable get() = MaterialTheme.typography.labelLarge.tnum
    val Index: TextStyle
        @Composable get() = MaterialTheme.typography.labelMedium.tnum
}

private val TwilightShapes = Shapes(extraSmall = RoundedCornerShape(8.dp), small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp), large = RoundedCornerShape(24.dp), extraLarge = RoundedCornerShape(32.dp))

/**
 * Multi-mode theme supporting Dark (Apple grey), AMOLED Black, Light, and Follow System,
 * with optional Android 12+ Material You dynamic accents alongside cover Monet extraction.
 * Nested calls (`TwilightEchoTheme(seed = ...)`) inherit outer mode/dynamic/opacity via CompositionLocals.
 */
@Composable
fun TwilightEchoTheme(
    darkTheme: Boolean = true,
    seed: Color = Monet.FallbackSeed,
    /** Cover hues in OkLab (strongest first); null derives them from [seed] or the enclosing theme. */
    hues: List<FloatArray>? = null,
    customAccent: Color? = null,
    backgroundColor: Color? = null,
    contentOpacity: Float? = null,
    imageBackground: Boolean = false,
    themeMode: ThemeMode? = null,
    useSystemDynamicColor: Boolean? = null,
    content: @Composable () -> Unit
) {
    val motionEnabled = rememberMotionEnabled()
    val context = LocalContext.current
    val systemDark = isSystemInDarkTheme()
    val resolvedThemeMode = themeMode ?: LocalTwilightThemeMode.current ?: if (darkTheme) ThemeMode.DARK else ThemeMode.LIGHT
    val resolvedDynamicColor = useSystemDynamicColor ?: LocalUseSystemDynamicColor.current ?: false
    val resolvedOpacity = sanitizeSurfaceOpacity(contentOpacity ?: LocalContentSurfaceOpacity.current)
    val resolvedCustomAccent = customAccent ?: LocalTwilightCustomAccent.current
    val resolvedBackground = backgroundColor ?: LocalTwilightBackgroundColor.current
    val resolvedImageBg = imageBackground || LocalTwilightImageBackground.current

    val isDarkMode = when (resolvedThemeMode) {
        ThemeMode.DARK, ThemeMode.AMOLED_BLACK -> true
        ThemeMode.LIGHT -> false
        ThemeMode.SYSTEM -> systemDark
    }

    val target = remember(
        seed,
        resolvedThemeMode,
        resolvedDynamicColor,
        isDarkMode,
        resolvedCustomAccent,
        resolvedBackground,
        resolvedOpacity,
        resolvedImageBg,
        context
    ) {
        var palette = if (resolvedDynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val dynamic = if (isDarkMode) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            if (resolvedThemeMode == ThemeMode.AMOLED_BLACK) {
                dynamic.copy(
                    background = AmoledGrey.Base,
                    surface = AmoledGrey.Base,
                    surfaceDim = AmoledGrey.Base,
                    surfaceContainerLowest = AmoledGrey.Base,
                    surfaceContainerLow = Color(0xFF0A0A0C),
                    surfaceContainer = AmoledGrey.Elevated,
                    surfaceContainerHigh = Color(0xFF1A1A1D),
                    surfaceContainerHighest = Color(0xFF222226),
                    surfaceVariant = AmoledGrey.Elevated,
                    outlineVariant = AmoledGrey.Separator,
                    surfaceTint = Color.Transparent
                )
            } else {
                dynamic.copy(surfaceTint = Color.Transparent)
            }
        } else {
            when (resolvedThemeMode) {
                ThemeMode.AMOLED_BLACK -> Monet.amoledScheme(seed)
                ThemeMode.LIGHT -> Monet.lightScheme(seed)
                ThemeMode.SYSTEM -> if (isDarkMode) Monet.darkScheme(seed) else Monet.lightScheme(seed)
                ThemeMode.DARK -> Monet.darkScheme(seed)
            }
        }

        if (resolvedImageBg) {
            palette = palette.copy(onSurfaceVariant = palette.onSurface.copy(alpha = 0.80f))
        }

        if (resolvedBackground != null) {
            val light = resolvedBackground.luminance() > 0.18f
            val ink = if (light) Color.Black else Color.White
            var lift = if (light) Color.Black else Color.White
            val highest = lerp(resolvedBackground, lift, 0.14f)
            val contrast = if (light) (highest.luminance() + 0.05f) / 0.05f else 1.05f / (highest.luminance() + 0.05f)
            // Near mid-grey, raise contrast rather than pushing a card toward the ink's luminance.
            if (contrast < 4.5f) lift = if (light) Color.White else Color.Black
            val raised = lerp(resolvedBackground, lift, if (light) 0.06f else 0.08f)
            palette = palette.copy(
                background = resolvedBackground, onBackground = ink,
                surface = resolvedBackground, onSurface = ink, onSurfaceVariant = ink,
                surfaceVariant = raised, primaryContainer = raised, secondaryContainer = raised, tertiaryContainer = raised,
                onSecondaryContainer = ink, surfaceContainerLowest = resolvedBackground,
                surfaceContainerLow = lerp(resolvedBackground, lift, 0.04f), surfaceContainer = raised,
                surfaceContainerHigh = lerp(resolvedBackground, lift, 0.10f),
                surfaceContainerHighest = lerp(resolvedBackground, lift, 0.14f),
                outline = ink.copy(alpha = 0.4f), outlineVariant = ink.copy(alpha = 0.16f)
            )
            // Cover-derived accents also need enough contrast on a light custom canvas.
            if (light && resolvedCustomAccent == null && !resolvedDynamicColor) {
                val (hue, chroma) = Monet.hueChroma(seed)
                val accent = Monet.tone(hue, chroma.coerceAtLeast(44.0), 40.0)
                palette = palette.copy(
                    primary = accent, secondary = accent, tertiary = accent,
                    onPrimary = Color.White, onPrimaryContainer = accent, onTertiaryContainer = accent
                )
            }
        }

        resolvedCustomAccent?.let { accent ->
            val onAccent = if (accent.luminance() > 0.18f) Color.Black else Color.White
            palette = palette.copy(
                primary = accent, secondary = accent, tertiary = accent,
                onPrimary = onAccent, onSecondary = onAccent, onTertiary = onAccent,
                onPrimaryContainer = accent, onTertiaryContainer = accent, inversePrimary = accent
            )
        }

        palette.copy(
            surfaceContainerLow = palette.surfaceContainerLow.copy(alpha = resolvedOpacity),
            surfaceContainer = palette.surfaceContainer.copy(alpha = resolvedOpacity),
            // Dialogs and menus use High; they stay opaque over the customized page.
            surfaceContainerHigh = palette.surfaceContainerHigh,
            surfaceContainerHighest = palette.surfaceContainerHighest.copy(alpha = resolvedOpacity)
        )
    }

    val effectiveSeed = resolvedCustomAccent ?: seed
    val accentsTarget = remember(effectiveSeed) { Monet.accents(effectiveSeed) }
    // Do not interpolate white ink into black ink over a simultaneously changing light/dark canvas.
    val isLightTarget = target.background.luminance() > 0.18f
    val scheme = key(isLightTarget) { animateScheme(target) }
    val accents = TwilightAccents(
        glow = animated(accentsTarget.glow), glowSoft = animated(accentsTarget.glowSoft),
        companion = animated(accentsTarget.companion), deep = animated(accentsTarget.deep), seed = effectiveSeed
    )
    val inherited = LocalEchoHues.current
    val outerSeed = LocalTwilightAccents.current.seed
    val hueTarget = hues?.takeIf { it.isNotEmpty() }?.let { Echo.hueSet(it) }
        ?: if (inherited != null && customAccent == null && (seed == Monet.FallbackSeed || seed == outerSeed)) inherited
        else Echo.hueSetFromSeed(effectiveSeed)
    val liveHues = animatedHues(hueTarget, motionEnabled)
    val tone = Echo.tone(liveHues, scheme.background.copy(alpha = 1f), scheme.onSurface, dark = !isLightTarget)
        // Material controls and Echo marks share one accent.
        .copy(accent = scheme.primary, onAccent = scheme.onPrimary)
    // Sheets are paper from the same mill as the page: lifted a step and faintly tinted by the cover, so
    // cards, groups and fields never read as grey stickers on a coloured page.
    val paperScheme = if (resolvedDynamicColor || resolvedBackground != null || resolvedImageBg) scheme else {
        val k = if (tone.dark) 0.07f else 0.05f
        fun sheet(c: Color) = Echo.mix(c, tone.a, k).copy(alpha = c.alpha)
        scheme.copy(
            surfaceVariant = sheet(scheme.surfaceVariant),
            surfaceContainerLow = sheet(scheme.surfaceContainerLow),
            surfaceContainer = sheet(scheme.surfaceContainer),
            surfaceContainerHigh = sheet(scheme.surfaceContainerHigh),
            surfaceContainerHighest = sheet(scheme.surfaceContainerHighest),
            outlineVariant = tone.hair
        )
    }
    CompositionLocalProvider(
        LocalEchoHues provides hueTarget,
        LocalEchoTone provides tone,
        LocalTwilightAccents provides accents,
        LocalContentSurfaceOpacity provides resolvedOpacity,
        LocalMotionEnabled provides motionEnabled,
        LocalTwilightThemeMode provides resolvedThemeMode,
        LocalUseSystemDynamicColor provides resolvedDynamicColor,
        LocalTwilightBackgroundColor provides resolvedBackground,
        LocalTwilightCustomAccent provides resolvedCustomAccent,
        LocalTwilightImageBackground provides resolvedImageBg
    ) {
        MaterialTheme(colorScheme = paperScheme, typography = TwilightTypography, shapes = TwilightShapes) {
            // Pages draw on AmbientBackground rather than a Surface, so set the default text color here.
            CompositionLocalProvider(LocalContentColor provides scheme.onSurface, content = content)
        }
    }
}

@Composable
private fun animated(color: Color): Color =
    animateColorAsState(color, tween(900), label = "monet").value

@Composable
private fun animateScheme(target: ColorScheme): ColorScheme = target.copy(
    primary = animated(target.primary), onPrimary = animated(target.onPrimary),
    primaryContainer = animated(target.primaryContainer), onPrimaryContainer = animated(target.onPrimaryContainer),
    secondary = animated(target.secondary), onSecondary = animated(target.onSecondary),
    secondaryContainer = animated(target.secondaryContainer), onSecondaryContainer = animated(target.onSecondaryContainer),
    tertiary = animated(target.tertiary), tertiaryContainer = animated(target.tertiaryContainer),
    onTertiaryContainer = animated(target.onTertiaryContainer),
    background = animated(target.background), onBackground = animated(target.onBackground),
    surface = animated(target.surface), onSurface = animated(target.onSurface),
    surfaceVariant = animated(target.surfaceVariant), onSurfaceVariant = animated(target.onSurfaceVariant),
    outline = animated(target.outline), outlineVariant = animated(target.outlineVariant),
    surfaceContainerLowest = animated(target.surfaceContainerLowest),
    surfaceContainerLow = animated(target.surfaceContainerLow),
    surfaceContainer = animated(target.surfaceContainer),
    surfaceContainerHigh = animated(target.surfaceContainerHigh),
    surfaceContainerHighest = animated(target.surfaceContainerHighest)
)

/** Crossfades a hue set around the hue circle, like the desktop's tone fade (1.1 s, cubic in-out). */
@Composable
private fun animatedHues(target: List<FloatArray>, motionEnabled: Boolean): List<FloatArray> {
    val key = target.joinToString("|") { v -> v.joinToString(",") { "%.3f".format(it) } }
    var from by remember { mutableStateOf(target) }
    var to by remember { mutableStateOf(target) }
    val k = remember { Animatable(1f) }
    LaunchedEffect(key, motionEnabled) {
        if (to.zip(target).all { (a, b) -> Echo.near(a, b) }) return@LaunchedEffect
        from = Echo.blendHues(from, to, EchoEase.cubicInOut(k.value))
        to = target
        if (!motionEnabled) { k.snapTo(1f); return@LaunchedEffect }
        k.snapTo(0f)
        k.animateTo(1f, tween(1100, easing = androidx.compose.animation.core.LinearEasing))
    }
    return if (k.value >= 1f) to else Echo.blendHues(from, to, EchoEase.cubicInOut(k.value))
}
