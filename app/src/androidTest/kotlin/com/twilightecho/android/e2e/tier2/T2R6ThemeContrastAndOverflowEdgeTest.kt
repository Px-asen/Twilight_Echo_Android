package com.twilightecho.android.e2e.tier2

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAssertions
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T2R6ThemeContrastAndOverflowEdgeTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T2_R6_01_lightVsAmoledContrastWithBrightCoverAndLowOpacity() {
        val brightCover = E2eAudioBinaryGenerator.buildTestCoverPng(0xF5EBDD, 0xFFF9F0)
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Bright Cover Contrast", "ARTIST" to "Sunburst", "ALBUM" to "Cream"),
            coverPngBytes = brightCover
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R6_01", mapOf("bright.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAppearance", "外观", "Appearance")
        robot.clickTagOrLabel("themeMode-LIGHT", null, "浅色", "Light")
        val lightLuma = E2eAssertions.averageLuminance(rule.onRoot().captureToImage())

        robot.clickTagOrLabel("themeMode-AMOLED_BLACK", null, "纯黑", "AMOLED")
        val amoledLuma = E2eAssertions.averageLuminance(rule.onRoot().captureToImage())
        E2eAssertions.assertLuminanceDelta(lightLuma, amoledLuma, 0.40f)
    }

    @Test
    fun T2_R6_02_maxDensityAndFontScaleAcrossThemesHaveZeroTextOverflow() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAppearance", "外观", "Appearance")

        rule.onNodeWithTag("densityScale", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .performTouchInput { swipeRight() }
        rule.onNodeWithText("125%", substring = true, useUnmergedTree = true).assertIsDisplayed()

        try {
            E2eDeviceStorageDriver.executeShell("settings put system font_scale 1.5")
            for (mode in listOf("DARK", "AMOLED_BLACK", "LIGHT", "SYSTEM")) {
                robot.clickTagOrLabel("themeMode-$mode", null, mode)
                val header = rule.onNode(
                    robot.textResolver.anyLabelMatcher(null, "外观", "Appearance"),
                    useUnmergedTree = true
                )
                header.assertIsDisplayed()
                E2eAssertions.assertNoTextOverflow(header)
            }
        } finally {
            E2eDeviceStorageDriver.executeShell("settings put system font_scale 1.0")
        }
    }

    @Test
    fun T2_R6_03_tnumStabilityOnAudioSignalReadoutsAndSeekBounds() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Hour Boundary Timer", "ARTIST" to "Clock", "ALBUM" to "Tnum")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R6_03", mapOf("clock.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Hour Boundary Timer", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        val quality = rule.onNodeWithTag("playbackQuality", useUnmergedTree = true)
        E2eAssertions.assertTnumAndNoOverflow(quality)
    }

    @Test
    fun T2_R6_04_minimumContentOpacityTranslucencyRemainsLegible() {
        val brightCover = E2eAudioBinaryGenerator.buildTestCoverPng(0xFFFFFF, 0xFFF0D0)
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Low Opacity Contrast", "ARTIST" to "Contrast Artist", "ALBUM" to "Contrast LP"),
            coverPngBytes = brightCover
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R6_04", mapOf("contrast.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Low Opacity Contrast", useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") }

        robot.openSettingsSection("openAppearance", "外观", "Appearance")
        robot.clickTagOrLabel("themeMode-AMOLED_BLACK", null, "纯黑", "AMOLED")
        rule.onNodeWithTag("contentOpacity", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .performTouchInput { swipeLeft() }
        rule.onNodeWithText("20%", substring = true, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("nav-SETTINGS", useUnmergedTree = true).assertIsDisplayed()

        val settingsStats = E2eAssertions.luminanceStats(
            rule.onNodeWithTag("settings-APPEARANCE").captureToImage()
        )
        assertTrue(
            "AMOLED dark backdrop minLuma (${settingsStats[0]}) must stay < 0.12f",
            settingsStats[0] < 0.12f
        )
        assertTrue(
            "Foreground text/ink maxLuma (${settingsStats[1]}) must stay > 0.35f",
            settingsStats[1] > 0.35f
        )
        assertTrue(
            "Foreground/background contrast range must be >= 0.25f (got ${settingsStats[1] - settingsStats[0]})",
            settingsStats[1] - settingsStats[0] >= 0.25f
        )

        robot.goToMainTab("LIBRARY")
        val miniStats = E2eAssertions.luminanceStats(rule.onNodeWithTag("miniPlayer").captureToImage())
        assertTrue(
            "MiniPlayer at 20% opacity must keep foreground/background contrast >= 0.20f (got ${miniStats[1] - miniStats[0]})",
            miniStats[1] - miniStats[0] >= 0.20f
        )
    }

    @Test
    fun T2_R6_05_resetAppearanceDefaultsRestoresDarkThemeAcrossRecreate() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAppearance", "外观", "Appearance")
        robot.clickTagOrLabel("themeMode-LIGHT", null, "浅色", "Light")
        val lightLuma = E2eAssertions.averageLuminance(rule.onRoot().captureToImage())
        assertTrue("Light theme should be bright ($lightLuma)", lightLuma > 0.45f)

        robot.clickTagOrLabel("resetAppearance", null, "恢复默认", "重置外观", "Reset")
        robot.recreateActivity()
        val resetLuma = E2eAssertions.averageLuminance(rule.onRoot().captureToImage())
        assertTrue("Reset appearance must restore dark theme ($resetLuma)", resetLuma < 0.15f)
    }
}
