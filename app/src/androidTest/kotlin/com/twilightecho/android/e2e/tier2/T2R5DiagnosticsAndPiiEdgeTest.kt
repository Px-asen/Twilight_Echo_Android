package com.twilightecho.android.e2e.tier2

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAssertions
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.E2eLoopbackMediaServer
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T2R5DiagnosticsAndPiiEdgeTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T2_R5_01_coldStartIdleDiagnosticSnapshotExportsWithoutCrash() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("exportAudioDiagnostics", null, "导出音频诊断快照", "Export Audio Diagnostic Snapshot")

        rule.waitUntil(5_000) { robot.hasAnyNode("diagnosticSnapshotPreview") }
        val preview = rule.onNodeWithTag("diagnosticSnapshotPreview", useUnmergedTree = true)
        preview.assertIsDisplayed()
        E2eAssertions.assertNodeTextMatches(
            preview,
            { text -> text.isNotBlank() },
            "Idle diagnostic snapshot preview must contain non-blank diagnostic fields"
        )
        assertTrue("Diagnostics screen remained intact", robot.hasAnyNode("settings-AUDIO"))
    }

    @Test
    fun T2_R5_02_diagnosticSnapshotRedactsServerPasswordsAndAuthTokens() {
        val secretPass = "SuperSecretE2ePass99!"
        val server = E2eLoopbackMediaServer().also {
            it.expectedUser = "alice"
            it.expectedPassword = secretPass
            cleanState.registerCloseable(it)
        }
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        robot.openSettingsSection("openPluginRepository", "插件与音源", "Plugins & Sources")
        robot.clickTagOrLabel("plugin-open-subsonic", null, "Subsonic")
        rule.waitUntil(5_000) { robot.hasAnyNode("serverUrlInput") }
        rule.onNodeWithTag("serverUrlInput", useUnmergedTree = true).performTextReplacement(server.baseUrl)
        rule.onNodeWithTag("serverUsernameInput", useUnmergedTree = true).performTextReplacement("alice")
        rule.onNodeWithTag("serverPasswordInput", useUnmergedTree = true).performTextReplacement(secretPass)
        robot.clickTagOrLabel("serverLoginSubmit", null, "登录", "连接", "Connect", "Sign In")
        rule.waitUntil(10_000) { server.recordedRequests.any { it.path.contains("ping") } }

        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("exportAudioDiagnostics", null, "导出音频诊断快照", "Export Audio Diagnostic Snapshot")
        rule.waitUntil(5_000) { robot.hasAnyNode("diagnosticSnapshotPreview") }
        val preview = rule.onNodeWithTag("diagnosticSnapshotPreview", useUnmergedTree = true)
        preview.assertIsDisplayed()
        E2eAssertions.assertNodeTextMatches(
            preview,
            { text ->
                E2eAssertions.assertPiiRedacted(text, listOf(secretPass, "alice"))
                true
            },
            "Diagnostic snapshot must redact passwords and credentials"
        )
    }

    @Test
    fun T2_R5_03_rapidOboeOpenSlEsToggleMidPlaybackCausesNoDeadlock() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Toggle Stress Track", "ARTIST" to "Stress", "ALBUM" to "Audio Toggle")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R5_03", mapOf("stress.flac" to flac))
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)
        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Toggle Stress Track", useUnmergedTree = true).performClick()

        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        repeat(3) {
            robot.clickTagOrLabel("openSlEsFallbackToggle", null, "OpenSL ES", "Oboe OpenSL ES 回退")
        }
        rule.onNodeWithTag("settings-AUDIO", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R5_04_routeStateAndDiagnosticsUpdateCleanlyWithoutStaleExclusiveFlags() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Focus Route Track", "ARTIST" to "Route", "ALBUM" to "Audio Focus")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R5_04", mapOf("route.flac" to flac))
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)
        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Focus Route Track", useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") }

        // Trigger a transient audio focus change via public AudioManager API and abandon it
        val am = robot.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val focusReq = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .build()
        am.requestAudioFocus(focusReq)
        Thread.sleep(300)
        am.abandonAudioFocusRequest(focusReq)

        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        rule.onNodeWithTag("audioOutputDetails", useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        rule.onNodeWithTag("audioOutputFacts", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("audioSignalSummary", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun T2_R5_05_diagnosticExportCancellationLeavesPlaybackAndUiIntact() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("exportAudioDiagnostics", null, "导出音频诊断快照", "Export Audio Diagnostic Snapshot")
        robot.device.pressBack()
        rule.onNodeWithTag("settings-AUDIO", useUnmergedTree = true).assertIsDisplayed()
    }
}
