package com.twilightecho.android.e2e.tier1

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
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
class T1R7ReplayGainToneAndBluetoothTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T1_R7_01_dspModuleCatalogExposesLoudnormModeAndPersists() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")

        robot.clickTagOrLabel("audio-page-rack", null, "DSP 机架", "DSP Rack")
        robot.clickTagOrLabel("replayGainMode-loudnorm", null, "loudnorm", "响度标准化")

        robot.recreateActivity()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        rule.onNode(robot.textResolver.anySubstringMatcher("loudnorm", "响度标准化"), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R7_02_manualLibebur128ReplayGainScanMeasuresLoudVsQuietWavs() {
        val loudWav = E2eAudioBinaryGenerator.buildPcmWavBytes(
            durationSec = 3.0, dbfsAmplitude = -6.0,
            infoTags = mapOf("INAM" to "Loud Sine -6dBFS", "IART" to "Loudness Lab", "IPRD" to "EBU R128")
        )
        val quietWav = E2eAudioBinaryGenerator.buildPcmWavBytes(
            durationSec = 3.0, dbfsAmplitude = -26.0,
            infoTags = mapOf("INAM" to "Quiet Sine -26dBFS", "IART" to "Loudness Lab", "IPRD" to "EBU R128")
        )
        E2eDeviceStorageDriver.stageExternalFiles("R7_02", mapOf("loud.wav" to loudWav, "quiet.wav" to quietWav))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.clickTagOrLabel("scanReplayGainButton", null, "扫描响度", "扫描 ReplayGain", "Scan ReplayGain")
        rule.waitUntil(30_000) {
            robot.hasAnyNode(robot.textResolver.anySubstringMatcher("dB", "完成", "Complete"))
        }

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Loud Sine -6dBFS", useUnmergedTree = true).performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        rule.waitUntil(5_000) { robot.hasAnyNode("trackInfoSheet") }
        E2eAssertions.assertNodeTextMatches(
            rule.onNodeWithTag("trackInfoSheet", useUnmergedTree = true),
            { text -> Regex("-[0-9]+(\\.[0-9]+)?\\s*dB").containsMatchIn(text) },
            "Loud -6 dBFS WAV must measure a negative ReplayGain dB adjustment"
        )

        robot.device.pressBack()
        rule.onNodeWithText("Quiet Sine -26dBFS", useUnmergedTree = true).performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        rule.waitUntil(5_000) { robot.hasAnyNode("trackInfoSheet") }
        E2eAssertions.assertNodeTextMatches(
            rule.onNodeWithTag("trackInfoSheet", useUnmergedTree = true),
            { text -> Regex("\\+[0-9]+(\\.[0-9]+)?\\s*dB").containsMatchIn(text) },
            "Quiet -26 dBFS WAV must measure a positive ReplayGain dB adjustment"
        )
    }

    @Test
    fun T1_R7_03_simpleToneViewControlsAndOneTapSwitchTo32BandRack() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("audio-page-eq", null, "均衡器", "EQ")

        rule.onNodeWithTag("simpleToneBass", useUnmergedTree = true).performScrollTo().performTouchInput { swipeRight() }
        robot.clickTagOrLabel("simpleToneVocal", null, "人声增强", "Vocal Boost")
        robot.clickTagOrLabel("open32BandRack", null, "32 段", "32-band", "专业均衡器")
        rule.waitUntil(5_000) { robot.hasAnyNode("eq-response") }
        rule.onNodeWithTag("eq-response", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R7_04_bluetoothSystemMixingAndCodecGuidanceVisibleInDiagnostics() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")

        val btGuidance = rule.onNode(
            robot.textResolver.anySubstringMatcher("LDAC", "aptX", "SBC", "蓝牙", "Bluetooth"),
            useUnmergedTree = true
        )
        btGuidance.performScrollTo().assertIsDisplayed()
        E2eAssertions.assertNoTextOverflow(btGuidance)
    }

    @Test
    fun T1_R7_05_loudnormPlaybackKeepsHeadroomStableWithoutDropouts() {
        val loudWav = E2eAudioBinaryGenerator.buildPcmWavBytes(
            durationSec = 4.0, dbfsAmplitude = -6.0,
            infoTags = mapOf("INAM" to "Loudnorm Headroom Track", "IART" to "Limiter Lab", "IPRD" to "Headroom")
        )
        E2eDeviceStorageDriver.stageExternalFiles("R7_05", mapOf("loud_play.wav" to loudWav))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("replayGainMode-loudnorm", null, "loudnorm", "响度标准化")

        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Loudnorm Headroom Track", useUnmergedTree = true).performClick()

        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }
        assertTrue("Playback remained active with loudnorm", robot.hasAnyNode("miniPlayer"))
    }
}
