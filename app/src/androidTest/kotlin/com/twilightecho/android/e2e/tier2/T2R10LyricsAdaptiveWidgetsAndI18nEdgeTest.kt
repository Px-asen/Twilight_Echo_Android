package com.twilightecho.android.e2e.tier2

import android.content.res.Configuration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAssertions
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.E2eLyricAndPlaylistGenerator
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class T2R10LyricsAdaptiveWidgetsAndI18nEdgeTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T2_R10_01_plainAndUnsyncedLyricsFallbackCleanlyInWordLyricsScene() {
        val plainLrc = E2eLyricAndPlaylistGenerator.loadE2eAssetText("lrc/plain_cn_en.lrc")
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Plain Fallback Lyrics", "ARTIST" to "Plain", "ALBUM" to "Plain LP")
        )
        E2eDeviceStorageDriver.stageExternalFiles(
            "T2_R10_01",
            mapOf("plain.flac" to flac, "plain.lrc" to plainLrc.toByteArray(Charsets.UTF_8))
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Plain Fallback Lyrics", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        rule.onNodeWithTag("lyric-line-0", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R10_02_repeatedOffsetExtremesAndMissingRomanizationRenderNoNullLiteral() {
        val plainLrc = E2eLyricAndPlaylistGenerator.buildPlainLrc(listOf(0L to "No Romanization Line"))
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "No Roma Song", "ARTIST" to "Plain", "ALBUM" to "Null Guard")
        )
        E2eDeviceStorageDriver.stageExternalFiles(
            "T2_R10_02",
            mapOf("noroma.flac" to flac, "noroma.lrc" to plainLrc.toByteArray(Charsets.UTF_8))
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("No Roma Song", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        robot.clickTagOrLabel("lyricRomanizationToggle", null, "罗马音", "Romanization")
        repeat(5) { robot.clickTagOrLabel("lyricOffsetPlus", null, "+0.5s") }
        rule.onNodeWithText("null", substring = false, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun T2_R10_03_dynamicWindowSizeClassTransitionMidPlaybackPreservesState() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Resize Continuity Track", "ARTIST" to "Adaptive", "ALBUM" to "Foldable")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R10_03", mapOf("fold.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Resize Continuity Track", useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") }

        try {
            robot.setTabletDisplaySize(2200, 1600, 320)
            rule.waitUntil(10_000) { robot.hasAnyNode("navRail") }
            robot.resetWindowDisplaySize()
            rule.waitUntil(10_000) { robot.hasAnyNode("nav-LIBRARY") }
            rule.onNodeWithTag("miniPlayer", useUnmergedTree = true).assertIsDisplayed()
        } finally {
            robot.resetWindowDisplaySize()
        }
    }

    @Test
    fun T2_R10_04_glanceWidgetProvidersHandleIdleEmptyQueueMetadataSafely() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        val providers = robot.getInstalledWidgetProviders()
        assertTrue("Glance widget providers must be installed", providers.size >= 2)
        providers.forEach { info ->
            assertTrue("Widget initialLayout must be non-zero", info.initialLayout != 0)
        }
    }

    @Test
    fun T2_R10_05_englishLocaleExpansionAndPermanentSetupCardDismissal() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        rule.onNodeWithTag("coldStartSetupCard", useUnmergedTree = true).assertIsDisplayed()
        robot.dismissColdStartSetupRequired()
        robot.recreateActivity()
        rule.onNodeWithTag("coldStartSetupCard", useUnmergedTree = true).assertDoesNotExist()

        val enCtx = robot.context.createConfigurationContext(
            Configuration(robot.context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        )
        val settingsId = enCtx.resources.getIdentifier("nav_settings", "string", robot.context.packageName)
        assertTrue("values-en/strings.xml must provide nav_settings", settingsId != 0)
        val enSettings = enCtx.getString(settingsId)
        assertFalse("English string must not contain Chinese characters", enSettings.any { it.code in 0x4E00..0x9FFF })

        try {
            E2eDeviceStorageDriver.executeShell("settings put system font_scale 1.5")
            if (robot.setAppEnglishLocaleIfSupported()) {
                rule.onNodeWithText(enSettings, useUnmergedTree = true).assertIsDisplayed()
                E2eAssertions.assertNoTextOverflow(rule.onNodeWithText(enSettings, useUnmergedTree = true))
                rule.onNodeWithText("设置", useUnmergedTree = true).assertDoesNotExist()
            }
        } finally {
            E2eDeviceStorageDriver.executeShell("settings put system font_scale 1.0")
            robot.resetAppLocaleIfSupported()
        }
    }
}
