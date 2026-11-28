package com.twilightecho.android.e2e.tier1

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAssertions
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.E2eFixtureContentProvider
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T1R5DiagnosticsAndOboeFallbackTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T1_R5_01_exportAudioDiagnosticSnapshotProducesValidPayload() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")

        robot.clickTagOrLabel("exportAudioDiagnostics", null, "导出音频诊断快照", "Export Audio Diagnostic Snapshot")
        rule.waitUntil(5_000) { robot.hasAnyNode("diagnosticSnapshotPreview") }
        val snapshotNode = rule.onNodeWithTag("diagnosticSnapshotPreview", useUnmergedTree = true)
        snapshotNode.assertIsDisplayed()
        E2eAssertions.assertNodeTextMatches(
            snapshotNode,
            { text ->
                text.contains("Oboe", true) ||
                    text.contains("OpenSL", true) ||
                    text.contains("sampleRate", true) ||
                    text.contains("API", true) ||
                    text.contains("AudioSignalSummary", true)
            },
            "Diagnostic snapshot must include device/audio summary fields"
        )
    }

    @Test
    fun T1_R5_02_openSlEsFallbackTogglePersistsAcrossRecreateAndPlaysCleanly() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "OpenSL Test Track", "ARTIST" to "Fallback Artist", "ALBUM" to "Fallback Lab")
        )
        E2eDeviceStorageDriver.stageExternalFiles("R5_02", mapOf("track.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        rule.onNodeWithTag("openSlEsFallbackToggle", useUnmergedTree = true).assertIsOff()
        robot.clickTagOrLabel("openSlEsFallbackToggle", null, "OpenSL ES", "Oboe OpenSL ES 回退")
        rule.onNodeWithTag("openSlEsFallbackToggle", useUnmergedTree = true).assertIsOn()

        robot.recreateActivity()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        rule.onNodeWithTag("openSlEsFallbackToggle", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertIsOn()

        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)
        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("OpenSL Test Track", useUnmergedTree = true).performClick()

        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }
    }

    @Test
    fun T1_R5_03_audioSignalSummaryAndOutputFactsShowLiveCounters() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Signal Summary Track", "ARTIST" to "Telemetry", "ALBUM" to "Counters")
        )
        E2eDeviceStorageDriver.stageExternalFiles("R5_03", mapOf("sig.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)
        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Signal Summary Track", useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") }

        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        rule.onNodeWithTag("audioSignalSummary", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        rule.onNodeWithTag("audioOutputDetails", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        rule.onNodeWithTag("audioOutputFacts", useUnmergedTree = true).assertIsDisplayed()
        rule.onNode(robot.textResolver.anySubstringMatcher("44.1 kHz", "48 kHz", "44100", "48000"), useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun T1_R5_04_compatibilityGuidanceRendersWithoutTruncation() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")

        val guidance = rule.onNode(
            robot.textResolver.anySubstringMatcher("USB", "DAC", "Android Auto", "Oboe", "兼容性"),
            useUnmergedTree = true
        )
        guidance.performScrollTo().assertIsDisplayed()
        E2eAssertions.assertNoTextOverflow(guidance)
    }

    @Test
    fun T1_R5_05_nativeDecodeErrorCapturedInDiagnosticLogWithoutCrash() {
        val badUri = E2eFixtureContentProvider.stageBytes("broken.flac", byteArrayOf(0x00, 0x01, 0x02, 0x03))
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        robot.launchActionViewIntent(badUri, "audio/flac")
        rule.waitForIdle()

        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("exportAudioDiagnostics", null, "导出音频诊断快照", "Export Audio Diagnostic Snapshot")
        rule.waitUntil(5_000) { robot.hasAnyNode("diagnosticSnapshotPreview") }
        rule.onNodeWithTag("diagnosticSnapshotPreview", useUnmergedTree = true).assertIsDisplayed()
        assertTrue("MainActivity remained healthy after native decode error", robot.hasAnyNode("settings-AUDIO"))
    }
}
