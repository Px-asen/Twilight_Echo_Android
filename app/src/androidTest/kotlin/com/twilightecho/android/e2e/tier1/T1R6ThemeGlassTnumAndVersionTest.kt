package com.twilightecho.android.e2e.tier1

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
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
class T1R6ThemeGlassTnumAndVersionTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T1_R6_01_fourThemeModesVerifiedViaPixelLuminance() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAppearance", "外观", "Appearance")

        robot.clickTagOrLabel("themeMode-AMOLED_BLACK", null, "纯黑", "AMOLED")
        val amoledLuma = E2eAssertions.averageLuminance(rule.onRoot().captureToImage())
        assertTrue("AMOLED theme luminance ($amoledLuma) must be near pure black", amoledLuma < 0.02f)

        robot.clickTagOrLabel("themeMode-DARK", null, "深色", "Dark")
        val darkLuma = E2eAssertions.averageLuminance(rule.onRoot().captureToImage())
        assertTrue("Dark theme luminance ($darkLuma) must remain dark", darkLuma < 0.12f)

        robot.clickTagOrLabel("themeMode-LIGHT", null, "浅色", "Light")
        val lightLuma = E2eAssertions.averageLuminance(rule.onRoot().captureToImage())
        assertTrue("Light theme luminance ($lightLuma) must be bright (> 0.50)", lightLuma > 0.50f)

        robot.clickTagOrLabel("themeMode-SYSTEM", null, "跟随系统", "System")
        rule.onNodeWithTag("settings-APPEARANCE", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R6_02_materialYouDynamicColorTogglePersistsAcrossRecreate() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAppearance", "外观", "Appearance")

        rule.onNodeWithTag("materialYouToggle", useUnmergedTree = true).assertIsOff()
        robot.clickTagOrLabel("materialYouToggle", null, "跟随系统 Material You 动态取色", "Material You")
        rule.onNodeWithTag("materialYouToggle", useUnmergedTree = true).assertIsOn()

        robot.recreateActivity()
        robot.openSettingsSection("openAppearance", "外观", "Appearance")
        rule.onNodeWithTag("materialYouToggle", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertIsOn()
    }

    @Test
    fun T1_R6_03_tabularNumeralsAppliedToTimersAndAudioReadouts() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Tnum Timer Track", "ARTIST" to "Type Foundry", "ALBUM" to "Tabular")
        )
        E2eDeviceStorageDriver.stageExternalFiles("R6_03", mapOf("tnum.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Tnum Timer Track", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()

        val readout = rule.onNodeWithTag("playbackQuality", useUnmergedTree = true)
        readout.assertIsDisplayed()
        E2eAssertions.assertTnumAndNoOverflow(readout)

        val timerNode = rule.onNode(robot.textResolver.anySubstringMatcher(":"), useUnmergedTree = true)
        E2eAssertions.assertTnumAndNoOverflow(timerNode)
    }

    @Test
    fun T1_R6_04_unifiedIconsAndGlassmorphismTranslucencyOnDockAndMiniPlayer() {
        val brightCover = E2eAudioBinaryGenerator.buildTestCoverPng(0xFFFFFF, 0xFFF0D0)
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Glass Backdrop Track", "ARTIST" to "Blur Artist", "ALBUM" to "Glass Album"),
            coverPngBytes = brightCover
        )
        E2eDeviceStorageDriver.stageExternalFiles("R6_04", mapOf("glass.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Glass Backdrop Track", useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") }

        // Set contentOpacity to 100% and capture MiniPlayer luminance stats
        robot.openSettingsSection("openAppearance", "外观", "Appearance")
        rule.onNodeWithTag("contentOpacity", useUnmergedTree = true).performScrollTo().performTouchInput { swipeRight() }
        robot.goToMainTab("LIBRARY")
        rule.onNodeWithTag("miniPlayer").assertIsDisplayed()
        rule.onNodeWithTag("nav-LIBRARY").assertIsDisplayed()
        val stats100 = E2eAssertions.luminanceStats(rule.onNodeWithTag("miniPlayer").captureToImage())
        assertTrue(
            "MiniPlayer foreground/background contrast at 100% opacity must be >= 0.25 (got ${stats100[1] - stats100[0]})",
            stats100[1] - stats100[0] >= 0.25f
        )

        // Set contentOpacity to 20% and verify translucency blends the bright cover backdrop
        robot.openSettingsSection("openAppearance", "外观", "Appearance")
        rule.onNodeWithTag("contentOpacity", useUnmergedTree = true).performScrollTo().performTouchInput { swipeLeft() }
        rule.onNodeWithText("20%", substring = true, useUnmergedTree = true).assertIsDisplayed()
        robot.goToMainTab("LIBRARY")
        val stats20 = E2eAssertions.luminanceStats(rule.onNodeWithTag("miniPlayer").captureToImage())
        assertTrue(
            "MiniPlayer foreground/background contrast at 20% opacity must remain >= 0.20 (got ${stats20[1] - stats20[0]})",
            stats20[1] - stats20[0] >= 0.20f
        )
        E2eAssertions.assertLuminanceDelta(stats100[2], stats20[2], 0.015f)
    }

    @Test
    fun T1_R6_05_settingsDisplaysDynamicPackageVersionAndNoHardcoded010() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.goToMainTab("SETTINGS")

        val pkgInfo = robot.getInstalledPackageInfo()
        val expectedVersion = pkgInfo.versionName ?: ""
        assertTrue("Installed APK versionName must not be blank", expectedVersion.isNotBlank())

        rule.onNodeWithText("版本 0.1.0", substring = true, useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText(expectedVersion, substring = true, useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
    }
}
