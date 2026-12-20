package com.twilightecho.android.feature.player

import android.os.Build
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import com.twilightecho.android.ui.theme.LocalEchoTone
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.twilightecho.android.coreclient.*
import com.twilightecho.android.ui.components.*
import com.twilightecho.android.ui.theme.tnum
import kotlin.math.roundToInt

internal fun themeModeLabel(mode: ThemeMode): String = when (mode) {
    ThemeMode.DARK -> "深色"
    ThemeMode.AMOLED_BLACK -> "纯黑"
    ThemeMode.LIGHT -> "浅色"
    ThemeMode.SYSTEM -> "跟随系统"
}

internal fun LazyListScope.appearanceSettings(state: PlayerUiState, actions: PlayerActions) {
    val settings = state.preferences.appearance
    fun edit(change: (AppearancePreferences) -> AppearancePreferences) =
        actions.editPreferences { it.copy(appearance = change(it.appearance)) }
    item {
        PreferenceGroup("主题") {
            PreferenceChoices(
                options = ThemeMode.entries,
                selected = settings.themeMode,
                label = ::themeModeLabel,
                onSelect = { choice -> edit { it.copy(themeMode = choice) } },
                tag = "themeMode"
            )
        }
    }
    interfaceGroup(settings, actions, ::edit)
    item {
        val motionEnabled = rememberMotionEnabled()
        PreferenceGroup("配色") {
            PreferenceChoices(AccentSource.entries, settings.accentSource,
                { if (it == AccentSource.COVER) "封面取色" else "自选颜色" }, { choice -> edit { it.copy(accentSource = choice) } }, "accent")
            AnimatedVisibility(
                visible = settings.accentSource == AccentSource.CUSTOM,
                enter = TwilightMotion.sectionExpand(motionEnabled),
                exit = TwilightMotion.sectionCollapse(motionEnabled)
            ) {
                ColorSetting("强调色", settings.accentArgb, "accentColor") { color -> edit { it.copy(accentArgb = color) } }
            }
            CustomizationSwitch(
                title = "跟随系统 Material You 动态取色",
                subtitle = if (Build.VERSION.SDK_INT >= 31) "Android 12 起优先使用系统壁纸动态配色" else "Android 12 起支持系统动态取色",
                checked = settings.useSystemDynamicColor,
                tag = "materialYouToggle"
            ) {
                edit { it.copy(useSystemDynamicColor = !it.useSystemDynamicColor) }
            }
        }
    }
    item {
        val motionEnabled = rememberMotionEnabled()
        PreferenceGroup("背景") {
            val landscape = LocalConfiguration.current.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE
            PreferenceChoices(BackgroundStyle.entries, settings.backgroundStyle,
                { when (it) { BackgroundStyle.COVER -> "封面"; BackgroundStyle.IMAGE -> "图片"; BackgroundStyle.SOLID -> "纯色" } },
                { choice ->
                    if (choice == BackgroundStyle.IMAGE && settings.imageFor(landscape) == null) actions.pickBackground(landscape)
                    else edit { it.copy(backgroundStyle = choice) }
                }, "background", enabled = !state.isImportingBackground)
            AnimatedContent(
                targetState = settings.backgroundStyle,
                modifier = if (motionEnabled) Modifier.animateContentSize(spring(dampingRatio = 0.86f, stiffness = 400f)) else Modifier,
                transitionSpec = { TwilightMotion.stateFadeTransition(motionEnabled) },
                label = "backgroundStyleControls"
            ) { targetStyle ->
                when (targetStyle) {
                    BackgroundStyle.COVER -> Spacer(Modifier.fillMaxWidth())
                    BackgroundStyle.SOLID -> ColorSetting("背景颜色", settings.backgroundArgb, "backgroundColor") { color ->
                        edit { it.copy(backgroundArgb = color) }
                    }
                    BackgroundStyle.IMAGE -> Column {
                        val separate = settings.backgroundImagePath != null && settings.landscapeBackgroundImagePath != null
                        for (wide in listOf(false, true)) {
                            val image = rememberBackgroundImage(settings.imageFor(wide))
                            val label = if (wide) "横屏背景" else "竖屏背景"
                            Row(Modifier.fillMaxWidth().clickable(enabled = !state.isImportingBackground,
                                onClickLabel = "更换图片") { actions.pickBackground(wide) }
                                .testTag(if (wide) "replaceLandscapeBackground" else "replaceBackground")
                                .padding(horizontal = 18.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(72.dp), contentAlignment = Alignment.Center) {
                                    image?.let { Image(it, null, (if (wide) Modifier.size(72.dp, 42.dp) else Modifier.size(42.dp, 72.dp))
                                        .clip(RoundedCornerShape(8.dp)), contentScale = ContentScale.Crop) }
                                }
                                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                                    Text(label, style = MaterialTheme.typography.titleMedium)
                                    Text(if (separate) "更换图片" else "共用图片 · 点击更换", style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                if (separate) EchoTextButton({ actions.shareBackground(wide) }, enabled = !state.isImportingBackground) {
                                    Text("恢复共用")
                                }
                            }
                        }
                    }
                }
            }
            if (settings.backgroundStyle != BackgroundStyle.SOLID) {
                val transparency = LocalBackgroundVisuals.current.transparency
                DisposableEffect(transparency) { onDispose { transparency.intValue = settings.backgroundTransparencyPercent } }
                PreferenceSlider("背景透明度", settings.backgroundTransparencyPercent.toFloat(), 0f..100f,
                    "${settings.backgroundTransparencyPercent}%", "backgroundTransparency", suffix = "%",
                    onPreview = { transparency.intValue = it.roundToInt() }) { value ->
                    edit { it.copy(backgroundTransparencyPercent = value.roundToInt()) }
                }
            }
            AnimatedVisibility(
                visible = state.isImportingBackground,
                enter = TwilightMotion.sectionExpand(motionEnabled),
                exit = TwilightMotion.sectionCollapse(motionEnabled)
            ) {
                EchoProgressLine(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp))
            }
        }
    }
    item { ResetPreferences("重置外观", "resetAppearance") { edit { AppearancePreferences(backgroundImagePath = it.backgroundImagePath,
        landscapeBackgroundImagePath = it.landscapeBackgroundImagePath) } } }
}

/** How the app sits on the screen: reached often, so it follows the theme rather than trailing the colour pages. */
private fun LazyListScope.interfaceGroup(settings: AppearancePreferences, actions: PlayerActions,
    edit: ((AppearancePreferences) -> AppearancePreferences) -> Unit) {
    item {
        PreferenceGroup("界面") {
            SettingsSwitch("沉浸模式", "隐藏顶部状态栏，下滑可临时显示", settings.immersiveMode) {
                edit { it.copy(immersiveMode = !it.immersiveMode) }
            }
            PlayerBrightnessControl(settings, actions)
            CustomizationSwitch(
                title = "滑动封面切歌",
                subtitle = "开启时左右滑动封面切换曲目，关闭时滑动切换歌词页",
                checked = settings.coverSwipeSwitchesTrack,
                tag = "coverSwipeSwitchesTrackToggle"
            ) {
                edit { it.copy(coverSwipeSwitchesTrack = !it.coverSwipeSwitchesTrack) }
            }
            val scale = settings.densityScale
            val systemDensity = LocalDensity.current.density / scale
            PreferenceSlider("界面缩放", scale * 100, 80f..125f, "${(scale * 100).roundToInt()}% · ${(systemDensity * scale * 160).roundToInt()} DPI",
                "densityScale", steps = 8) { value -> edit { it.copy(densityScale = value / 100) } }
            PreferenceSlider("内容不透明度", settings.contentOpacity * 100, 20f..100f, "${(settings.contentOpacity * 100).roundToInt()}%",
                "contentOpacity") { value -> edit { it.copy(contentOpacity = value.roundToInt() / 100f) } }
        }
    }
}

internal fun LazyListScope.lyricsSettings(state: PlayerUiState, actions: PlayerActions) {
    val settings = state.preferences.lyrics
    fun edit(change: (LyricsPreferences) -> LyricsPreferences) = actions.editPreferences { it.copy(lyrics = change(it.lyrics)) }
    item {
        val motionEnabled = rememberMotionEnabled()
        val line = state.currentLyrics?.lines?.getOrNull(LocalPlayerProgress.current.lyricIndex.value)
        GlassCard(Modifier.padding(horizontal = 20.dp, vertical = 8.dp).fillMaxWidth()) {
            Column(
                Modifier.padding(22.dp)
                    .then(if (motionEnabled) Modifier.animateContentSize(spring(dampingRatio = 0.85f, stiffness = 380f)) else Modifier)
                    .testTag("lyricsStylePreview")
            ) {
                Text(line?.text ?: "让一首歌慢慢走远", fontSize = settings.fontSizeSp.sp,
                    lineHeight = (settings.fontSizeSp * 4 / 3).sp, fontWeight = FontWeight(settings.fontWeight))
                AnimatedVisibility(
                    visible = settings.showTranslation,
                    enter = TwilightMotion.sectionExpand(motionEnabled),
                    exit = TwilightMotion.sectionCollapse(motionEnabled)
                ) {
                    Text(line?.translation ?: "在这里，听见每一句", fontSize = settings.translationSizeSp.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp))
                }
                val previewRoma = sanitizeRomanization(
                    line?.romanization ?: if (settings.showRomanization) "yo zo ra ni hi bi ku u ta" else null,
                    settings.showRomanization
                )
                AnimatedVisibility(
                    visible = previewRoma != null,
                    enter = TwilightMotion.sectionExpand(motionEnabled),
                    exit = TwilightMotion.sectionCollapse(motionEnabled)
                ) {
                    Text(
                        previewRoma.orEmpty(),
                        fontSize = (settings.translationSizeSp * 0.92f).coerceAtLeast(13f).sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
                Text("下一句歌词", fontSize = settings.fontSizeSp.sp, fontWeight = FontWeight(settings.fontWeight),
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f),
                    modifier = Modifier.padding(top = settings.lineSpacingDp.dp).blur((settings.blurDp * 0.225f).dp))
            }
        }
    }
    item {
        PreferenceGroup("文字") {
            PreferenceSlider("歌词字号", settings.fontSizeSp, 22f..46f, "${settings.fontSizeSp.roundToInt()}", "lyricFontSize", steps = 23) {
                value -> edit { it.copy(fontSizeSp = value.roundToInt().toFloat()) }
            }
            Text("歌词粗细", Modifier.padding(start = 18.dp, top = 12.dp), style = MaterialTheme.typography.titleMedium)
            PreferenceChoices(listOf(400, 500, 700, 800), settings.fontWeight,
                { when (it) { 400 -> "标准"; 500 -> "适中"; 700 -> "加粗"; else -> "特粗" } },
                { value -> edit { it.copy(fontWeight = value) } }, "lyricWeight")
            PreferenceSlider("行间距", settings.lineSpacingDp, 12f..44f, "${settings.lineSpacingDp.roundToInt()}", "lyricSpacing", steps = 31) {
                value -> edit { it.copy(lineSpacingDp = value.roundToInt().toFloat()) }
            }
        }
    }
    item {
        PreferenceGroup("景深") {
            PreferenceSlider("歌词模糊", settings.blurDp, 0f..8f, if (settings.blurDp == 0f) "关闭" else "${settings.blurDp.roundToInt()}",
                "lyricBlur", steps = 7) { value -> edit { it.copy(blurDp = value.roundToInt().toFloat()) } }
            if (Build.VERSION.SDK_INT < 31) Text("Android 12 起支持歌词景深", style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = 18.dp).padding(bottom = 18.dp))
        }
    }
    item {
        val motionEnabled = rememberMotionEnabled()
        PreferenceGroup("译文") {
            CustomizationSwitch("显示译文", "", settings.showTranslation, "showTranslation") {
                edit { it.copy(showTranslation = !it.showTranslation) }
            }
            AnimatedVisibility(
                visible = settings.showTranslation,
                enter = TwilightMotion.sectionExpand(motionEnabled),
                exit = TwilightMotion.sectionCollapse(motionEnabled)
            ) {
                PreferenceSlider("译文字号", settings.translationSizeSp, 14f..26f,
                    "${settings.translationSizeSp.roundToInt()}", "translationFontSize", steps = 11) { value ->
                    edit { it.copy(translationSizeSp = value.roundToInt().toFloat()) }
                }
            }
        }
    }
    item {
        PreferenceGroup("桌面歌词") { DesktopLyricsSettings(state.preferences.desktopLyrics, actions) }
    }
    item {
        PreferenceGroup("罗马音与同步") {
            PreferenceChoices(
                options = listOf(false, true),
                selected = settings.showRomanization,
                label = { if (it) "显示罗马音" else "隐藏罗马音" },
                onSelect = { show -> edit { it.copy(showRomanization = show) } },
                tag = "lyricRomanizationSetting"
            )
            Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("时间偏移", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Text(
                        formatLyricOffsetLabel(settings.lyricOffsetMs),
                        style = MaterialTheme.typography.bodyLarge.tnum,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.testTag("settingsLyricOffsetValue")
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EchoQuietButton(
                        onClick = { edit { it.copy(lyricOffsetMs = adjustLyricOffsetMs(it.lyricOffsetMs, -500L)) } },
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("settingsLyricOffsetMinus")
                    ) {
                        Text("-0.5s", maxLines = 1)
                    }
                    EchoTextButton(
                        onClick = { edit { it.copy(lyricOffsetMs = 0L) } },
                        modifier = Modifier.heightIn(min = 44.dp).testTag("settingsLyricOffsetReset")
                    ) {
                        Text("归零", maxLines = 1)
                    }
                    EchoQuietButton(
                        onClick = { edit { it.copy(lyricOffsetMs = adjustLyricOffsetMs(it.lyricOffsetMs, 500L)) } },
                        modifier = Modifier.weight(1f).heightIn(min = 44.dp).testTag("settingsLyricOffsetPlus")
                    ) {
                        Text("+0.5s", maxLines = 1)
                    }
                }
            }
        }
    }
    item { ResetPreferences("重置歌词样式", "resetLyrics") { edit { LyricsPreferences() } } }
}

@Composable
private fun DesktopLyricsSettings(settings: DesktopLyricsPreferences, actions: PlayerActions) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(Settings.canDrawOverlays(context)) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    fun enable(value: Boolean) = actions.editPreferences { it.copy(desktopLyrics = it.desktopLyrics.copy(enabled = value)) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        granted = Settings.canDrawOverlays(context)
        enable(granted)
        message = if (granted) null else "未获得悬浮窗权限，桌面歌词未开启"
    }
    LifecycleResumeEffect(context) {
        granted = Settings.canDrawOverlays(context)
        if (granted) message = null
        if (!granted && settings.enabled) enable(false)
        onPauseOrDispose { }
    }
    CustomizationSwitch("后台显示歌词", message ?: if (granted) "悬浮窗权限已授予" else "需要允许在其他应用上层显示", settings.enabled && granted,
        "desktopLyricsEnabled") {
        if (settings.enabled || granted) enable(!settings.enabled)
        else {
            val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))
            runCatching { permission.launch(intent) }.onFailure {
                runCatching { permission.launch(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)) }
                    .onFailure { message = "请在系统设置中手动开启悬浮窗权限" }
            }
        }
    }
    if (granted && settings.enabled) CustomizationSwitch("锁定位置并穿透触摸", "锁定后可在这里解锁", settings.locked,
        "desktopLyricsLocked") {
        actions.editPreferences { it.copy(desktopLyrics = it.desktopLyrics.copy(locked = !it.desktopLyrics.locked)) }
    }
    var editing by rememberSaveable { mutableStateOf(false) }
    EchoDivider(Modifier.padding(horizontal = 18.dp), thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    SettingsItem(null, "桌面歌词样式", "${settings.style.alignment.label} · ${settings.style.font.label} · ${settings.style.fontSizeSp} sp · 背景不透明度 ${settings.style.backgroundOpacityPercent}%",
        modifier = Modifier.testTag("desktopLyricsStyle"), onClick = { editing = true })
    if (editing) DesktopLyricsStyleSheet(settings.style, dismiss = { editing = false }) { style ->
        actions.editPreferences { it.copy(desktopLyrics = it.desktopLyrics.copy(style = style)) }
    }
}

internal fun LazyListScope.streamingQualitySettings(state: PlayerUiState, actions: PlayerActions) {
    item {
        Column(Modifier.padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            GlassCard(Modifier.fillMaxWidth()) {
                Column(Modifier.selectableGroup()) {
                    NcmPlaybackQuality.entries.forEach { quality ->
                        val selected = quality == state.preferences.ncmQuality
                        Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton,
                            onClick = { actions.editPreferences { it.copy(ncmQuality = quality) } })
                            .testTag("quality-${quality.name}").padding(horizontal = 18.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Text(quality.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            EchoRadio(selected, onClick = null, modifier = Modifier.size(44.dp))
                        }
                    }
                }
            }
            Text("按账号权益与歌曲资源获取音质，新加载的歌曲使用此设置。", style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            SettingsGroup {
                SettingsItem(TwilightIcons.SignalWave, "网易云账号", onClick = actions.streaming.account)
            }
        }
    }
}

@Composable
private fun PreferenceGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp).padding(top = 10.dp, bottom = 8.dp)) {
        SectionHeading(title, modifier = Modifier.padding(bottom = 8.dp))
        GlassCard(Modifier.fillMaxWidth(), content = content)
    }
}

@Composable
internal fun <T> PreferenceChoices(options: List<T>, selected: T, label: (T) -> String, onSelect: (T) -> Unit,
    tag: String, enabled: Boolean = true) {
    val motionEnabled = rememberMotionEnabled()
    val tone = LocalEchoTone.current
    // One accent capsule slides between equal segments, stretching a little on the way like a drop of ink.
    val index = options.indexOf(selected).coerceAtLeast(0).toFloat()
    val lead by animateFloatAsState(index, if (motionEnabled) EchoSpring.travel() else snap(), label = "prefChoiceLead")
    val trail by animateFloatAsState(index, if (motionEnabled) spring(dampingRatio = 0.9f, stiffness = 220f) else snap(),
        label = "prefChoiceTrail")
    val capsule = tone.accent
    val track = tone.ink.copy(alpha = if (tone.dark) 0.07f else 0.05f)
    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp).clip(EchoShapes.Pill).background(track)
        .drawBehind {
            if (options.isEmpty()) return@drawBehind
            val inset = 4.dp.toPx()
            val segment = (size.width - inset * 2) / options.size
            val from = minOf(lead, trail); val to = maxOf(lead, trail)
            val left = inset + from * segment
            val width = (to - from + 1f) * segment
            drawRoundRect(capsule, Offset(left, inset), androidx.compose.ui.geometry.Size(width, size.height - inset * 2),
                androidx.compose.ui.geometry.CornerRadius((size.height - inset * 2) / 2))
        }
        .alpha(if (enabled) 1f else 0.5f)
        .padding(4.dp).selectableGroup()) {
        options.forEach { option ->
            val active = option == selected
            val interaction = remember { MutableInteractionSource() }
            val fg by animateColorAsState(
                if (active) tone.onAccent else tone.mute,
                tween(if (motionEnabled) 220 else 0),
                label = "prefChoiceFg"
            )
            Box(Modifier.weight(1f).tactilePress(interaction, pressedScale = 0.95f, enabled = enabled)
                .heightIn(min = 44.dp).clip(EchoShapes.Pill)
                .selectable(
                    selected = active,
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.RadioButton
                ) { onSelect(option) }.testTag("$tag-$option")
                .padding(horizontal = 4.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
                Text(
                    label(option),
                    style = if (options.size >= 4) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                    color = fg,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
internal fun CustomizationSwitch(
    title: String,
    subtitle: String,
    checked: Boolean,
    tag: String,
    toggle: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = EchoType.RowTitle)
            if (subtitle.isNotBlank()) Text(subtitle, Modifier.padding(top = 2.dp), style = EchoType.Support,
                color = LocalEchoTone.current.mute)
        }
        EchoSwitch(
            checked = checked,
            onCheckedChange = { toggle() },
            modifier = Modifier
                .heightIn(min = 48.dp)
                .testTag(tag)
                .semantics { contentDescription = title },
            colors = twilightSwitchColors()
        )
    }
}

@Composable
internal fun PreferenceSlider(title: String, value: Float, range: ClosedFloatingPointRange<Float>, display: String,
    tag: String, steps: Int = 0, suffix: String = "", onPreview: ((Float) -> Unit)? = null, onCommit: (Float) -> Unit) {
    var draft by remember(value) { mutableFloatStateOf(value) }
    val tone = LocalEchoTone.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), style = EchoType.RowTitle)
            // The reading sits in a small accent capsule, so the number is what the eye finds first.
            Text(if (draft == value) display else "${draft.roundToInt()}$suffix",
                Modifier.clip(EchoShapes.Pill).background(tone.wash).padding(horizontal = 10.dp, vertical = 3.dp),
                style = MaterialTheme.typography.labelLarge.tnum, fontWeight = FontWeight.Bold, color = tone.accent)
        }
        EchoSlider(draft, { draft = it; onPreview?.invoke(it) }, onValueChangeFinished = { onCommit(draft) }, valueRange = range, steps = steps,
            colors = twilightSliderColors(), modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(tag)
                .semantics { contentDescription = title })
    }
}

@Composable
private fun ResetPreferences(label: String, tag: String, reset: () -> Unit) {
    Box(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 16.dp), contentAlignment = Alignment.Center) {
        EchoTextButton(reset, Modifier.testTag(tag)) {
            Text(label, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
internal fun ColorSetting(title: String, argb: Int, tag: String, onSelect: (Int) -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    val motionEnabled = rememberMotionEnabled()
    val swatchColor by animateColorAsState(Color(argb), tween(if (motionEnabled) 180 else 0), label = "swatchColor")
    val tone = LocalEchoTone.current
    Row(Modifier.fillMaxWidth().clickable { open = true }.testTag(tag).padding(horizontal = 18.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), style = EchoType.RowTitle)
        Text(colorHex(argb), Modifier.padding(end = 12.dp), style = MaterialTheme.typography.labelLarge.tnum, color = tone.mute)
        // A ringed chip: the colour itself, set off from the card by a hairline gap.
        Box(Modifier.size(34.dp).border(1.5.dp, swatchColor.copy(alpha = 0.55f), CircleShape).padding(4.dp)
            .clip(CircleShape).background(swatchColor))
    }
    if (open) ColorPickerDialog(title, argb, { open = false }) { onSelect(it); open = false }
}

@Composable
private fun ColorPickerDialog(title: String, initial: Int, dismiss: () -> Unit, apply: (Int) -> Unit) {
    var argb by rememberSaveable { mutableIntStateOf(initial) }
    var hex by rememberSaveable { mutableStateOf(colorHex(initial)) }
    val motionEnabled = rememberMotionEnabled()
    val previewColor by animateColorAsState(Color(argb), tween(if (motionEnabled) 140 else 0), label = "pickerPreviewColor")
    val hsv = remember(argb) { FloatArray(3).also { android.graphics.Color.colorToHSV(argb, it) } }
    fun choose(color: Int) { argb = color; hex = colorHex(color) }
    val presets = listOf("珊瑚红" to 0xFFFA2D48, "琥珀" to 0xFFF0AB4F, "竹绿" to 0xFF74C69D,
        "海蓝" to 0xFF60A5FA, "暖白" to 0xFFF4F0E8, "石墨" to 0xFF1C1C1E)
    EchoDialog(onDismissRequest = dismiss, title = { Text(title) }, modifier = Modifier.testTag("colorPicker"),
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(Modifier.fillMaxWidth().height(48.dp).clip(RoundedCornerShape(12.dp)).background(previewColor))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    presets.forEach { (name, color) ->
                        val interaction = remember { MutableInteractionSource() }
                        val selected = (argb and 0xFFFFFF) == (color.toInt() and 0xFFFFFF)
                        val borderColor by animateColorAsState(
                            if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f),
                            tween(if (motionEnabled) 160 else 0),
                            label = "presetBorder"
                        )
                        Box(Modifier.tactilePress(interaction, pressedScale = 0.88f)
                            .size(38.dp).clip(CircleShape).background(Color(color))
                            .border(if (selected) 2.dp else 1.dp, borderColor, CircleShape)
                            .clickable(interactionSource = interaction, indication = LocalIndication.current) { choose(color.toInt()) }
                            .semantics { contentDescription = name })
                    }
                }
                EchoTextField(hex, { input ->
                    hex = input.take(7).uppercase()
                    parseColorHex(hex)?.let { argb = it }
                }, label = { Text("色值") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                    textStyle = MaterialTheme.typography.bodyLarge, modifier = Modifier.fillMaxWidth().testTag("colorHex"),
                    colors = twilightFieldColors())
                listOf("色相", "饱和度", "亮度").forEachIndexed { index, label ->
                    Column {
                        Text(label, style = MaterialTheme.typography.bodyLarge)
                        EchoSlider(hsv[index], { value ->
                            val next = hsv.copyOf(); next[index] = value
                            choose(android.graphics.Color.HSVToColor(next))
                        }, valueRange = if (index == 0) 0f..359f else 0f..1f, colors = twilightSliderColors(),
                            modifier = Modifier.fillMaxWidth().semantics { contentDescription = label })
                    }
                }
            }
        }, confirmButton = { EchoTextButton({ apply(argb) }, enabled = parseColorHex(hex) != null, modifier = Modifier.testTag("applyColor")) {
            Text("应用", style = MaterialTheme.typography.bodyLarge)
        } }, dismissButton = { EchoTextButton(dismiss) { Text("取消", style = MaterialTheme.typography.bodyLarge) } })
}

internal fun colorHex(argb: Int) = "#%06X".format(argb and 0xFFFFFF)
internal fun parseColorHex(text: String): Int? = text.removePrefix("#").takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }
    ?.toLongOrNull(16)?.toInt()?.or(0xFF shl 24)
