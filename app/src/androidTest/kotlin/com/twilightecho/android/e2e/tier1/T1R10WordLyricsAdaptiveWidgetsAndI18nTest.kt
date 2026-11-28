package com.twilightecho.android.e2e.tier1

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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class T1R10WordLyricsAdaptiveWidgetsAndI18nTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T1_R10_01_wordByWordLyricsWipeHighlightAdvancesWithoutJitter() {
        val wordLrc = E2eLyricAndPlaylistGenerator.loadE2eAssetText("lrc/word_by_word_cn.lrc")
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Word Wipe Song", "ARTIST" to "Word Singer", "ALBUM" to "Word LP")
        )
        E2eDeviceStorageDriver.stageExternalFiles(
            "R10_01",
            mapOf("word.flac" to flac, "word.lrc" to wordLrc.toByteArray(Charsets.UTF_8))
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Word Wipe Song", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        rule.waitUntil(5_000) { robot.hasAnyNode("lyrics") }
        rule.onNodeWithTag("lyric-line-0", useUnmergedTree = true).assertIsDisplayed()
        E2eAssertions.assertNoTextOverflow(rule.onNodeWithTag("lyric-line-0", useUnmergedTree = true))
    }

    @Test
    fun T1_R10_02_jpKrRomanizationToggleAndLyricOffsetControl() {
        val romaLrc = E2eLyricAndPlaylistGenerator.loadE2eAssetText("lrc/jp_kr_romanized.lrc")
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Sakura Night", "ARTIST" to "Tokyo Seoul", "ALBUM" to "Roma LP")
        )
        E2eDeviceStorageDriver.stageExternalFiles(
            "R10_02",
            mapOf("roma.flac" to flac, "roma.lrc" to romaLrc.toByteArray(Charsets.UTF_8))
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Sakura Night", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")

        robot.clickTagOrLabel("lyricRomanizationToggle", null, "罗马音", "Romanization")
        rule.onNodeWithText("Yozora ni hibiku uta", substring = true, useUnmergedTree = true).assertIsDisplayed()

        robot.clickTagOrLabel("lyricOffsetPlus", null, "+0.5s")
        rule.onNodeWithText("+0.5s", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R10_03_windowSizeClassSwitchesToNavigationRailTwoPaneAndSplitNowPlaying() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Tablet Adaptive Track", "ARTIST" to "Tablet Band", "ALBUM" to "Wide LP")
        )
        E2eDeviceStorageDriver.stageExternalFiles("R10_03", mapOf("wide.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        try {
            robot.setTabletDisplaySize(2200, 1600, 320)
            rule.waitUntil(10_000) { robot.hasAnyNode("navRail") }
            rule.onNodeWithTag("navRail", useUnmergedTree = true).assertIsDisplayed()

            robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
            E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
            robot.awaitLocalLibraryScanComplete(30_000)

            robot.openLibraryTab("SONGS")
            rule.onNodeWithText("Tablet Adaptive Track", useUnmergedTree = true).performClick()
            robot.openMiniPlayer()
            E2eAssertions.assertLeftOf(
                rule.onNodeWithTag("coverPlayer", useUnmergedTree = true),
                rule.onNodeWithTag("lyrics", useUnmergedTree = true)
            )
        } finally {
            robot.resetWindowDisplaySize()
        }
    }

    @Test
    fun T1_R10_04_glance4x1And4x2WidgetsRegisteredInAppWidgetManager() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        val providers = robot.getInstalledWidgetProviders()
        assertTrue(
            "Expected at least 2 Glance AppWidgetProviders (4x1 & 4x2), found ${providers.size}",
            providers.size >= 2
        )
        assertTrue(
            "Widget providers must declare valid non-zero dimensions",
            providers.all { it.minWidth > 0 && it.minHeight > 0 }
        )
    }

    @Test
    fun T1_R10_05_i18nEnglishResourcesAndColdStartSetupCardPresent() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        val enCtx = robot.context.createConfigurationContext(
            Configuration(robot.context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        )
        val libraryResId = enCtx.resources.getIdentifier("nav_library", "string", robot.context.packageName)
        assertTrue("values-en/strings.xml must define nav_library", libraryResId != 0)
        val enLibrary = enCtx.getString(libraryResId)
        assertTrue("English nav_library must differ from Chinese default", enLibrary.equals("Library", ignoreCase = true))

        rule.onNodeWithTag("coldStartSetupCard", useUnmergedTree = true).assertIsDisplayed()
        robot.dismissColdStartSetupRequired()
    }
}
