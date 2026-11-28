package com.twilightecho.android.e2e.tier2

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
class T2R7ReplayGainAndToneBoundsEdgeTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T2_R7_01_replayGainBatchScanIsolatesZeroByteCorruptFile() {
        val validWav = E2eAudioBinaryGenerator.buildPcmWavBytes(
            durationSec = 2.0, dbfsAmplitude = -10.0,
            infoTags = mapOf("INAM" to "Valid RG WAV", "IART" to "RG", "IPRD" to "Mixed Batch")
        )
        E2eDeviceStorageDriver.stageExternalFiles(
            "T2_R7_01",
            mapOf("corrupt.wav" to ByteArray(0), "valid.wav" to validWav)
        )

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
        rule.onNodeWithText("Valid RG WAV", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R7_02_untaggedTrackWithTrackModeAndUnityOffModePlaysSafely() {
        val untaggedWav = E2eAudioBinaryGenerator.buildPcmWavBytes(
            durationSec = 3.0, dbfsAmplitude = -16.0,
            infoTags = mapOf("INAM" to "Untagged RG Fallback", "IART" to "Unity")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R7_02", mapOf("untagged.wav" to untaggedWav))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("replayGainMode-track", null, "单曲", "track", "Track")

        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Untagged RG Fallback", useUnmergedTree = true).performClick()
        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }
    }

    @Test
    fun T2_R7_03_extremeSimpleToneSliderBoundsAnd32BandSwitchStayBounded() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("audio-page-eq", null, "均衡器", "EQ")

        rule.onNodeWithTag("simpleToneBass", useUnmergedTree = true).performScrollTo().performTouchInput { swipeRight() }
        rule.onNodeWithTag("simpleToneTreble", useUnmergedTree = true).performScrollTo().performTouchInput { swipeLeft() }
        robot.clickTagOrLabel("open32BandRack", null, "32 段", "32-band", "专业均衡器")
        rule.waitUntil(5_000) { robot.hasAnyNode("eq-response") }
        rule.onNodeWithTag("eq-response", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R7_04_albumReplayGainModeOnPartiallyScannedAlbumDoesNotCrash() {
        val files = mapOf(
            "01.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Tagged Half", "ARTIST" to "Partial", "ALBUM" to "Partial RG", "REPLAYGAIN_TRACK_GAIN" to "-4.0 dB")
            ),
            "02.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Untagged Half", "ARTIST" to "Partial", "ALBUM" to "Partial RG")
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R7_04", files)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("replayGainMode-album", null, "专辑", "album", "Album")

        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Untagged Half", useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") }
        assertTrue("Playback started cleanly on partial ReplayGain album", robot.hasAnyNode("miniPlayer"))
    }

    @Test
    fun T2_R7_05_bluetoothGuidanceRendersContextualInfoOnSpeakerRoute() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        val node = rule.onNode(
            robot.textResolver.anySubstringMatcher("Bluetooth", "蓝牙", "SBC", "LDAC"),
            useUnmergedTree = true
        )
        node.performScrollTo().assertIsDisplayed()
    }
}
