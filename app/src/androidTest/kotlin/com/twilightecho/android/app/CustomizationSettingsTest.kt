package com.twilightecho.android.app

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.twilightecho.android.coreclient.*
import com.twilightecho.android.feature.player.*
import com.twilightecho.android.playbackhost.ImageCrop
import com.twilightecho.android.playbackhost.UserPreferencesStore
import com.twilightecho.android.ui.theme.TwilightEchoTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class CustomizationSettingsTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private lateinit var ui: MutableState<PlayerUiState>
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private var fontScale by mutableFloatStateOf(1f)
    private var imagePath: String? = null

    private fun start(preferences: UserPreferences = UserPreferences()) {
        val source = File(instrumentation.targetContext.cacheDir, "customization-qa.flac")
        instrumentation.context.assets.open("music/01-Golden-Hour.flac").use { input -> source.outputStream().use { input.copyTo(it) } }
        val track = CoreTrackView("customization-qa", title = "暮色留声", artist = "回响乐队", source = source.toURI().toString(), duration = 42.0)
        ui = mutableStateOf(PlayerUiState(activeMainTab = MainDestinationTab.SETTINGS, homeAvailable = false,
            currentTrack = track, durationSeconds = 42.0, preferences = preferences, isLoadingLibrary = false,
            currentLyrics = CoreLyricsView(track.id, lines = listOf("暮色落在窗边", "风吹过唱片", "把回声留给明天", "等月光走过山间").mapIndexed { index, text ->
                CoreLyricLine(index * 6000L, text, "译文第${index + 1}句")
            }), activeLyricIndex = 1))
        val actions = PlayerActions(editPreferences = { change -> ui.value = ui.value.copy(preferences = change(ui.value.preferences).normalized()) },
            pickBackground = { ui.value = ui.value.copy(preferences = ui.value.preferences.copy(appearance = ui.value.preferences.appearance.copy(
                backgroundStyle = BackgroundStyle.IMAGE, backgroundImagePath = imagePath))) },
            setPlayerOpen = { ui.value = ui.value.copy(isImmersivePlayerOpen = it) },
            setLyricsMode = { ui.value = ui.value.copy(isLyricsMode = it) },
            selectTab = { ui.value = ui.value.copy(activeMainTab = it) })
        rule.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) { PlayerAppContent(ui.value, actions) }
        }
    }

    private fun slider(page: String, tag: String, value: Float) {
        rule.onNodeWithTag("settings-$page").performScrollToNode(hasTestTag(tag))
        rule.onNodeWithTag(tag).performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
        rule.waitForIdle()
    }

    private fun color(tag: String, value: String) {
        rule.onNodeWithTag(tag).performClick()
        rule.onNodeWithTag("colorHex").performTextReplacement(value)
        if (tag == "accentColor") shot("00-color-picker")
        rule.onNodeWithTag("applyColor").performClick()
    }

    private fun shot(name: String) {
        rule.waitForIdle()
        Thread.sleep(1000) // finite palette transition and off-thread image decode
        val directory = File(instrumentation.targetContext.getExternalFilesDir(null), "customization-screenshots").apply { mkdirs() }
        val canvas = when {
            name == "00-color-picker" -> rule.onNodeWithTag("colorPicker")
            name.startsWith("crop-") -> rule.onNodeWithTag("imageCropDialog")
            name.startsWith("desktop-") -> rule.onNodeWithTag("desktopStyleSheet")
            else -> rule.onRoot()
        }
        File(directory, "$name.png").outputStream().use {
            assertTrue(canvas.captureToImage().asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }

    @Test fun appearanceControlsApplyCustomColorsDensityOpacityAndReset() {
        start()
        rule.onNodeWithTag("openAppearance").performClick()
        rule.onNodeWithTag("accent-CUSTOM").performClick()
        color("accentColor", "#3178C6")
        rule.onNodeWithTag("background-SOLID").performClick()
        color("backgroundColor", "#F4F0E8")
        assertEquals(0xFF3178C6.toInt(), ui.value.preferences.appearance.accentArgb)
        assertEquals(0xFFF4F0E8.toInt(), ui.value.preferences.appearance.backgroundArgb)
        shot("01-appearance-light")
        rule.runOnIdle { ui.value = ui.value.copy(preferences = ui.value.preferences.copy(appearance =
            ui.value.preferences.appearance.copy(backgroundArgb = 0xFF888888.toInt()))) }
        val heading = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText("外观").performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(heading) }
        assertTrue("中灰背景使用深色文字", heading.single().layoutInput.style.color.luminance() < 0.01f)
        shot("10-mid-grey-contrast")
        rule.runOnIdle { ui.value = ui.value.copy(preferences = ui.value.preferences.copy(appearance =
            ui.value.preferences.appearance.copy(backgroundArgb = 0xFFF4F0E8.toInt()))) }
        slider("APPEARANCE", "densityScale", 125f)
        slider("APPEARANCE", "contentOpacity", 35f)
        assertEquals(1.25f, ui.value.preferences.appearance.densityScale)
        assertEquals(0.35f, ui.value.preferences.appearance.contentOpacity)
        shot("02-appearance-scaled")
        rule.onNodeWithTag("settings-APPEARANCE").performScrollToNode(hasTestTag("resetAppearance"))
        rule.onNodeWithTag("resetAppearance").performClick()
        assertEquals(AppearancePreferences(), ui.value.preferences.appearance)
    }

    @Test fun overlayPermissionDeniedKeepsDesktopLyricsOff() {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("isolatedLyricsTest") == "true")
        org.junit.Assume.assumeFalse(android.provider.Settings.canDrawOverlays(instrumentation.targetContext))
        start(UserPreferences(desktopLyrics = DesktopLyricsPreferences(enabled = true)))
        rule.onNodeWithTag("openLyricsSettings").performClick()
        rule.onNodeWithTag("settings-LYRICS").performScrollToNode(hasTestTag("desktopLyricsEnabled"))
        rule.waitUntil(5000) { !ui.value.preferences.desktopLyrics.enabled }
        rule.onNodeWithTag("desktopLyricsEnabled").assertIsOff().performClick()
        val device = UiDevice.getInstance(instrumentation)
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings").depth(0)), 10_000))
        device.pressBack()
        assertTrue(device.wait(Until.hasObject(By.pkg(instrumentation.targetContext.packageName).depth(0)), 10_000))
        rule.onNodeWithTag("desktopLyricsEnabled").assertIsOff()
        rule.onNodeWithText("未获得悬浮窗权限，桌面歌词未开启").assertExists()
        assertFalse(ui.value.preferences.desktopLyrics.enabled)
    }

    @Test fun desktopStylePreviewsAndSavesWithoutTurningOnTheWindow() {
        val before = DesktopLyricsPreferences(locked = true, portrait = OverlayPosition(0.2f, 0.7f))
        start(UserPreferences(desktopLyrics = before))
        rule.onNodeWithTag("openLyricsSettings").performClick()
        rule.onNodeWithTag("settings-LYRICS").performScrollToNode(hasTestTag("desktopLyricsStyle"))
        rule.onNodeWithTag("desktopLyricsStyle").performClick()
        rule.onNodeWithTag("desktopLyricsPreview").assertIsDisplayed()
        fun adjust(tag: String, value: Float) {
            rule.onNodeWithTag(tag).performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(value) }
            rule.waitForIdle()
        }
        rule.onNodeWithTag("desktopAlignment-CENTER").assertIsSelected()
        rule.onNodeWithTag("desktopAlignment-RIGHT").performClick().assertIsSelected()
        assertEquals(DesktopLyricsAlignment.RIGHT, ui.value.preferences.desktopLyrics.style.alignment)
        rule.onNodeWithTag("desktopAlignment-LEFT").performClick().assertIsSelected()
        rule.onNodeWithTag("desktopFont-SERIF").performClick().assertIsSelected()
        adjust("desktopFontSize", 26f)
        adjust("desktopTranslationSize", 17f)
        rule.onNodeWithTag("desktopBold").performScrollTo().performClick().assertIsOff()
        shot("desktop-font")
        rule.onNodeWithTag("desktopTab-COLOR").performClick()
        color("desktopTextColor", "#FFDC82")
        color("desktopTranslationColor", "#E3F8FF")
        adjust("desktopTextOpacity", 90f)
        rule.onNodeWithTag("desktopShadow").performClick().assertIsOff()
        shot("desktop-color")
        rule.onNodeWithTag("desktopTab-BACKGROUND").performClick()
        color("desktopBackgroundColor", "#142042")
        adjust("desktopBackgroundOpacity", 0f)
        adjust("desktopMaxWidth", 75f)
        shot("desktop-background")
        rule.onNodeWithTag("desktopStyleDone").performClick()
        val customized = DesktopLyricsStyle(DesktopLyricsFont.SERIF, 26, 17, bold = false, shadow = false,
            textArgb = 0xFFFFDC82.toInt(), translationArgb = 0xFFE3F8FF.toInt(), backgroundArgb = 0xFF142042.toInt(),
            textOpacityPercent = 90, backgroundOpacityPercent = 0, maxWidthPercent = 75, alignment = DesktopLyricsAlignment.LEFT)
        assertEquals(before.copy(style = customized), ui.value.preferences.desktopLyrics)
        assertEquals(LyricsPreferences(), ui.value.preferences.lyrics)
        rule.onNodeWithTag("desktopLyricsStyle").performClick()
        rule.onNodeWithTag("desktopFont-SERIF").assertIsSelected()
        rule.onNodeWithTag("resetDesktopLyricsStyle").performClick()
        rule.onNodeWithTag("desktopFont-SYSTEM").assertIsSelected()
        rule.onNodeWithTag("desktopAlignment-CENTER").assertIsSelected()
        assertEquals(before, ui.value.preferences.desktopLyrics)
    }

    @Test fun lyricsChoicesReachActualTextAndRemainUsableAtLargeScale() {
        start()
        rule.onNodeWithTag("openLyricsSettings").performClick()
        slider("LYRICS", "lyricFontSize", 42f)
        rule.onNodeWithTag("lyricWeight-500").performClick()
        slider("LYRICS", "lyricSpacing", 34f)
        slider("LYRICS", "lyricBlur", 0f)
        rule.onNodeWithTag("settings-LYRICS").performScrollToNode(hasText("显示译文"))
        rule.onNodeWithTag("showTranslation").performClick()
        assertFalse(ui.value.preferences.lyrics.showTranslation)
        rule.onNodeWithTag("settings-LYRICS").performScrollToIndex(0)
        shot("03-lyrics-settings")
        rule.runOnIdle { ui.value = ui.value.copy(isImmersivePlayerOpen = true, isLyricsMode = true) }
        val layouts = mutableListOf<TextLayoutResult>()
        rule.onNode(hasText("风吹过唱片") and hasAnyAncestor(hasTestTag("lyric-line-1")), useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertEquals(42.sp, layouts.single().layoutInput.style.fontSize)
        assertEquals(FontWeight.Medium, layouts.single().layoutInput.style.fontWeight)
        rule.onNodeWithText("译文第2句", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithTag("lyric-line-1").assertIsDisplayed().assertIsSelected()
        shot("04-lyrics-custom")
        rule.runOnIdle {
            fontScale = 1.35f
            ui.value = ui.value.copy(preferences = ui.value.preferences.copy(appearance = AppearancePreferences(densityScale = 1.25f)))
        }
        rule.onNodeWithTag("lyric-line-1").assertIsDisplayed()
        rule.onNodeWithTag("playerPlayPause").assertIsDisplayed()
        shot("05-lyrics-large-scale")
    }

    @Test fun backgroundTransparencyChangesOnlyTheImageBehindThePageAndPlayer() {
        val source = File(instrumentation.targetContext.cacheDir, "brightness.png")
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        start(UserPreferences(appearance = AppearancePreferences(backgroundStyle = BackgroundStyle.IMAGE,
            backgroundImagePath = source.absolutePath)))
        rule.onNodeWithTag("openAppearance").performClick()
        fun red(): Int {
            val canvas = rule.onNodeWithTag("customImageBackground").captureToImage().asAndroidBitmap()
            return Color.red(canvas.getPixel(3, canvas.height / 2))
        }
        rule.waitUntil(5000) { red() in 89..95 }
        slider("APPEARANCE", "backgroundTransparency", 0f)
        rule.onNodeWithText("背景透明度").assertIsDisplayed()
        assertEquals(0, red())
        slider("APPEARANCE", "backgroundTransparency", 100f)
        assertTrue(red() > 120)
        assertEquals(100, ui.value.preferences.appearance.backgroundTransparencyPercent)
        assertEquals(AppearancePreferences().contentOpacity, ui.value.preferences.appearance.contentOpacity)
        rule.runOnIdle { ui.value = ui.value.copy(isImmersivePlayerOpen = true) }
        rule.waitForIdle()
        assertTrue(red() > 120)
        assertEquals(-1f, rule.activity.window.attributes.screenBrightness, 0.001f)
    }

    @Test fun playerBrightnessFollowsForegroundAndRestoresSystemOnCollapse() {
        start(UserPreferences(appearance = AppearancePreferences(backgroundStyle = BackgroundStyle.SOLID)))
        val window = rule.activity.window
        fun assertLevel(level: Float) {
            rule.waitForIdle()
            rule.runOnIdle { assertEquals(level, window.attributes.screenBrightness, 0.001f) }
        }
        rule.onNodeWithTag("openAppearance").performClick()
        rule.onNodeWithTag("settings-APPEARANCE").performScrollToNode(hasTestTag("playerBrightnessEnabled"))
        rule.onNodeWithTag("playerBrightnessEnabled").assertIsOff().performClick()
        slider("APPEARANCE", "playerBrightness", 28f)
        assertEquals(28, ui.value.preferences.appearance.playerBrightnessPercent)
        assertLevel(-1f)
        shot("player-brightness-settings")
        rule.runOnIdle { ui.value = ui.value.copy(isImmersivePlayerOpen = true, isLyricsMode = true) }
        assertLevel(0.28f)
        rule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        instrumentation.runOnMainSync { assertEquals(-1f, window.attributes.screenBrightness, 0.001f) }
        rule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        assertLevel(0.28f)
        rule.onNodeWithContentDescription("收起播放器").performClick()
        assertLevel(-1f)
        rule.onNodeWithTag("settings-APPEARANCE").performScrollToNode(hasTestTag("resetAppearance"))
        rule.onNodeWithTag("resetAppearance").performClick()
        assertFalse(ui.value.preferences.appearance.usePlayerBrightness)
    }

    @Test fun cropGesturesAndSavedImageUseTheSameRegion() {
        val source = File(instrumentation.targetContext.cacheDir, "crop-quadrants.png")
        val pixels = IntArray(1600 * 800) { if (it % 1600 < 800) Color.RED else Color.BLUE }
        val bitmap = Bitmap.createBitmap(pixels, 1600, 800, Bitmap.Config.ARGB_8888)
        source.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        var selected: ImageCrop? = null
        var applied = false
        var cancelled = false
        var target by mutableStateOf(ImageCropTarget.ARTWORK)
        val uri = source.toURI().toString()
        rule.setContent { TwilightEchoTheme {
            ImageCropDialog(uri, target, { cancelled = true }) { applied = true; selected = it }
        } }
        rule.waitUntil(5000) { rule.onAllNodes(hasTestTag("cropCanvas")).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("cropZoom").performSemanticsAction(SemanticsActions.SetProgress) { it(2f) }
        rule.onNodeWithTag("cropReset").performClick()
        rule.onNodeWithText("100%").assertExists()
        rule.onNodeWithTag("cropCanvas").performTouchInput { swipeLeft() }
        rule.onNodeWithTag("cropApply").performClick()
        rule.runOnIdle {
            assertTrue(applied)
            assertEquals(ImageCrop(0.5f, 0f, 0.5f, 1f), selected)
            applied = false
            target = ImageCropTarget.LANDSCAPE
        }
        val store = UserPreferencesStore(isolatedContext())
        runBlocking { store.importBackground(uri, crop = selected) }
        val result = BitmapFactory.decodeFile(store.state.value.appearance.backgroundImagePath)
        assertEquals(800, result.width)
        assertEquals(800, result.height)
        assertEquals(Color.BLUE, result.getPixel(0, 0))
        result.recycle()
        rule.onNodeWithTag("cropCancel").performClick()
        rule.runOnIdle { assertTrue(cancelled); assertFalse(applied) }
        val device = UiDevice.getInstance(instrumentation)
        val original = device.wait(Until.findObject(By.text("使用原图")), 3000)
        assertFalse(original.visibleBounds.isEmpty)
        original.click()
        rule.waitUntil(3000) { applied }
        rule.runOnIdle { assertNull(selected) }
    }

    @Test fun cropPortraitAndLandscapeHaveOppositeFrames() {
        val source = File(instrumentation.targetContext.cacheDir, "crop-cover.jpg")
        instrumentation.context.assets.open("music/03.jpg").use { input -> source.outputStream().use { input.copyTo(it) } }
        var target by mutableStateOf(ImageCropTarget.PORTRAIT)
        var selected: ImageCrop? = null
        rule.setContent { TwilightEchoTheme {
            ImageCropDialog(source.toURI().toString(), target, {}) { selected = it }
        } }
        rule.waitUntil(5000) { rule.onAllNodes(hasTestTag("cropCanvas")).fetchSemanticsNodes().isNotEmpty() }
        shot("crop-portrait")
        rule.onNodeWithTag("cropApply").performClick()
        val portrait = rule.runOnIdle { checkNotNull(selected) }
        assertTrue(portrait.height > portrait.width)
        rule.runOnIdle { target = ImageCropTarget.LANDSCAPE }
        rule.onNodeWithTag("cropApply").performClick()
        val landscape = rule.runOnIdle { checkNotNull(selected) }
        assertEquals(portrait.width, landscape.height, 0.01f)
        assertEquals(1f, landscape.width, 0.01f)
    }

    @Test fun imageAndSolidBackgroundsAlsoApplyInsideThePlayer() {
        imagePath = File(instrumentation.targetContext.cacheDir, "customization-background.jpg").also { file ->
            instrumentation.context.assets.open("music/03.jpg").use { input -> file.outputStream().use { input.copyTo(it) } }
        }.absolutePath
        start()
        rule.onNodeWithTag("openAppearance").performClick()
        rule.onNodeWithTag("background-IMAGE").performClick()
        rule.onNodeWithTag("customImageBackground").assertIsDisplayed()
        shot("06-image-settings")
        rule.runOnIdle { ui.value = ui.value.copy(isImmersivePlayerOpen = true) }
        // Only the visible player renders a backdrop; the covered settings retain their state, not a second image.
        rule.onAllNodesWithTag("customImageBackground").assertCountEquals(1)
        rule.onNode(hasTestTag("customImageBackground") and hasAnyAncestor(hasTestTag("immersivePlayer")))
            .assertIsDisplayed()
        rule.onNodeWithTag("immersiveCoverBackdrop").assertDoesNotExist()
        shot("07-image-player")
        rule.onNodeWithContentDescription("收起播放器").performClick()
        rule.onNodeWithTag("immersivePlayer").assertDoesNotExist()
        rule.onNodeWithTag("settings-APPEARANCE").assertIsDisplayed()
        rule.onNodeWithTag("customImageBackground").assertIsDisplayed()
        rule.onNodeWithTag("miniPlayer").performClick()
        rule.runOnIdle { ui.value = ui.value.copy(preferences = ui.value.preferences.copy(appearance = ui.value.preferences.appearance.copy(
            backgroundStyle = BackgroundStyle.SOLID, backgroundArgb = 0xFF17302A.toInt()))) }
        rule.onAllNodesWithTag("solidBackground").assertCountEquals(1)
        rule.onNode(hasTestTag("solidBackground") and hasAnyAncestor(hasTestTag("immersivePlayer")))
            .assertIsDisplayed()
        rule.onNodeWithTag("customImageBackground").assertDoesNotExist()
        shot("08-solid-player")
        rule.onNodeWithContentDescription("收起播放器").performClick()
        rule.onNodeWithTag("immersivePlayer").assertDoesNotExist()
        rule.onNodeWithTag("settings-APPEARANCE").assertIsDisplayed()
        rule.onNodeWithTag("solidBackground").assertIsDisplayed()
        rule.onNodeWithTag("customImageBackground").assertDoesNotExist()
    }

    @Test fun qualitySelectionUsesAllProviderValues() {
        start()
        rule.onNodeWithTag("openStreamingSettings").performClick()
        NcmPlaybackQuality.entries.forEach { quality ->
            rule.onNodeWithTag("quality-${quality.name}").performClick().assertIsSelected()
            assertEquals(quality, ui.value.preferences.ncmQuality)
        }
        shot("09-streaming-quality")
    }

    private fun isolatedContext(): Context {
        val id = UUID.randomUUID().toString()
        val base = instrumentation.targetContext
        val directory = File(base.cacheDir, "customization-store-$id").apply { mkdirs() }
        return object : ContextWrapper(base) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = directory
            override fun getSharedPreferences(name: String, mode: Int) = super.getSharedPreferences("$name-$id", mode)
        }
    }

    @Test fun preferencesAndImportedImageSurviveStoreRecreationAndInvalidSelection() = runBlocking {
        val context = isolatedContext()
        val directory = context.filesDir
        val store = UserPreferencesStore(context)
        store.update { it.copy(appearance = AppearancePreferences(AccentSource.CUSTOM, densityScale = 1.2f, contentOpacity = 0.5f,
            immersiveMode = true, usePlayerBrightness = true, playerBrightnessPercent = 18, backgroundTransparencyPercent = 75),
            lyrics = LyricsPreferences(38f, 500, 0f, 34f, false, 22f), ncmQuality = NcmPlaybackQuality.LOSSLESS) }
        val image = File(directory, "source.jpg")
        instrumentation.context.assets.open("music/01.jpg").use { input -> image.outputStream().use { input.copyTo(it) } }
        store.importBackground(image.toURI().toString())
        image.delete()
        val saved = store.state.value
        assertTrue(File(saved.appearance.backgroundImagePath!!).isFile)
        assertEquals(saved, UserPreferencesStore(context).state.value)
        val invalid = File(directory, "text.txt").apply { writeText("a lyric, not an image") }
        assertTrue(runCatching { store.importBackground(invalid.toURI().toString()) }.isFailure)
        assertEquals(saved, store.state.value)
        assertTrue(File(saved.appearance.backgroundImagePath!!).isFile)
        val replacement = File(directory, "replacement.png")
        val bitmap = android.graphics.Bitmap.createBitmap(64, 96, android.graphics.Bitmap.Config.ARGB_8888).apply { eraseColor(0xFF17302A.toInt()) }
        replacement.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        assertEquals(saved.appearance.backgroundImagePath, saved.appearance.imageFor(true))
        store.importBackground(replacement.toURI().toString(), landscape = true)
        val both = UserPreferencesStore(context).state.value.appearance
        assertNotEquals(both.imageFor(false), both.imageFor(true))
        assertEquals(saved.appearance.backgroundImagePath, both.imageFor(false))
        assertTrue(File(both.imageFor(true)!!).isFile)
        store.importBackground(replacement.toURI().toString())
        assertTrue(File(both.imageFor(true)!!).isFile)
        store.shareBackground(landscape = true)
        assertFalse(File(both.imageFor(true)!!).exists())
        assertEquals(store.state.value.appearance.imageFor(false), store.state.value.appearance.imageFor(true))
        assertFalse(File(saved.appearance.backgroundImagePath!!).exists())
        assertTrue(File(store.state.value.appearance.backgroundImagePath!!).isFile)
        assertEquals(saved.lyrics, store.state.value.lyrics)
        assertEquals(saved.ncmQuality, store.state.value.ncmQuality)
    }
}
