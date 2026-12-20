package com.twilightecho.android.feature.player

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.twilightecho.android.coreclient.DesktopLyricsAlignment
import com.twilightecho.android.coreclient.DesktopLyricsFont
import com.twilightecho.android.coreclient.DesktopLyricsStyle
import com.twilightecho.android.feature.player.zones.SheetSystemBars
import com.twilightecho.android.ui.components.*
import kotlin.math.roundToInt

internal val DesktopLyricsFont.label get() = when (this) {
    DesktopLyricsFont.SYSTEM -> "系统"
    DesktopLyricsFont.SERIF -> "衬线"
    DesktopLyricsFont.MONOSPACE -> "等宽"
}

internal val DesktopLyricsAlignment.label get() = when (this) {
    DesktopLyricsAlignment.LEFT -> "左对齐"
    DesktopLyricsAlignment.CENTER -> "居中"
    DesktopLyricsAlignment.RIGHT -> "右对齐"
}

private enum class StyleTab(val title: String) { FONT("排版"), COLOR("颜色"), BACKGROUND("背景") }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DesktopLyricsStyleSheet(style: DesktopLyricsStyle, dismiss: () -> Unit, save: (DesktopLyricsStyle) -> Unit) {
    var tab by rememberSaveable { mutableStateOf(StyleTab.FONT) }
    var preview by remember(style) { mutableStateOf(style) }

    @Composable
    fun slider(title: String, tag: String, value: Int, range: IntRange, unit: String, change: (Int) -> DesktopLyricsStyle) {
        PreferenceSlider(title, value.toFloat(), range.first.toFloat()..range.last.toFloat(), "$value$unit", tag,
            steps = if (unit == "%") 0 else range.last - range.first - 1, suffix = unit,
            onPreview = { preview = change(it.roundToInt()) }) { save(change(it.roundToInt())) }
    }

    val sheetColor = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = 1f)
    EchoSheet(onDismissRequest = dismiss, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = sheetColor, contentColor = MaterialTheme.colorScheme.onSurface) {
        SheetSystemBars()
        Column(Modifier.fillMaxWidth().testTag("desktopStyleSheet")) {
            Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("桌面歌词样式", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                QuietIconButton(TwilightIcons.Reset, "恢复默认样式", { save(DesktopLyricsStyle()) },
                    Modifier.testTag("resetDesktopLyricsStyle"), enabled = style != DesktopLyricsStyle())
                EchoTextButton(dismiss, Modifier.testTag("desktopStyleDone")) { Text("完成") }
            }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                DesktopLyricsPreview(preview)
                PrimaryTabRow(selectedTabIndex = tab.ordinal, containerColor = sheetColor) {
                    StyleTab.entries.forEach { item ->
                        Tab(tab == item, onClick = { tab = item }, modifier = Modifier.testTag("desktopTab-$item"),
                            text = { Text(item.title) })
                    }
                }
                Column(Modifier.fillMaxWidth().heightIn(min = 340.dp).padding(horizontal = 4.dp, vertical = 8.dp)) {
                    when (tab) {
                        StyleTab.FONT -> {
                            PreferenceChoices(DesktopLyricsAlignment.entries, style.alignment, { it.label },
                                { save(style.copy(alignment = it)) }, "desktopAlignment")
                            PreferenceChoices(DesktopLyricsFont.entries, style.font, { it.label },
                                { save(style.copy(font = it)) }, "desktopFont")
                            slider("原文字号", "desktopFontSize", style.fontSizeSp, 12..40, " sp") { style.copy(fontSizeSp = it) }
                            slider("译文字号", "desktopTranslationSize", style.translationSizeSp, 10..32, " sp") {
                                style.copy(translationSizeSp = it)
                            }
                            CustomizationSwitch("原文加粗", "", style.bold, "desktopBold") { save(style.copy(bold = !style.bold)) }
                        }
                        StyleTab.COLOR -> {
                            ColorSetting("原文颜色", style.textArgb, "desktopTextColor") { save(style.copy(textArgb = it)) }
                            ColorSetting("译文颜色", style.translationArgb, "desktopTranslationColor") { save(style.copy(translationArgb = it)) }
                            slider("文字不透明度", "desktopTextOpacity", style.textOpacityPercent, 20..100, "%") {
                                style.copy(textOpacityPercent = it)
                            }
                            CustomizationSwitch("文字阴影", "", style.shadow, "desktopShadow") { save(style.copy(shadow = !style.shadow)) }
                        }
                        StyleTab.BACKGROUND -> {
                            ColorSetting("背景颜色", style.backgroundArgb, "desktopBackgroundColor") { save(style.copy(backgroundArgb = it)) }
                            slider("背景不透明度", "desktopBackgroundOpacity", style.backgroundOpacityPercent, 0..100, "%") {
                                style.copy(backgroundOpacityPercent = it)
                            }
                            slider("最大宽度", "desktopMaxWidth", style.maxWidthPercent, 50..100, "%") { style.copy(maxWidthPercent = it) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DesktopLyricsPreview(style: DesktopLyricsStyle) {
    val cover = LocalAmbientArtwork.current?.takeIf { it.isRealEmbeddedArt }
    Box(Modifier.padding(horizontal = 20.dp, vertical = 12.dp).fillMaxWidth().height(164.dp)
        .clip(RoundedCornerShape(16.dp)).testTag("desktopLyricsPreview"), contentAlignment = Alignment.Center) {
        if (cover != null) ArtworkImage(cover, Modifier.matchParentSize(), ContentScale.Crop)
        else Box(Modifier.matchParentSize().background(Brush.linearGradient(listOf(Color(0xFF386685), Color(0xFFE9B797)))))
        Box(Modifier.fillMaxWidth(style.maxWidthPercent / 100f).verticalScroll(rememberScrollState()),
            contentAlignment = Alignment.Center) {
            AndroidView(factory = { DesktopLyricsView(it) },
                modifier = if (style.alignment == DesktopLyricsAlignment.CENTER) Modifier else Modifier.fillMaxWidth(),
                update = { it.bind("暮色落在窗边", "The last light of day", style) })
        }
    }
}
