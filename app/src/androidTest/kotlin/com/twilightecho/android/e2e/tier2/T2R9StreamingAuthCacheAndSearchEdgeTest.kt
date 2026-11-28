package com.twilightecho.android.e2e.tier2

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
class T2R9StreamingAuthCacheAndSearchEdgeTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    private fun enterSubsonicCredentialsAndSubmit(
        robot: TwilightAppRobot,
        url: String,
        user: String = "e2e",
        pass: String = "e2e"
    ) {
        robot.openSettingsSection("openPluginRepository", "插件与音源", "Plugins & Sources")
        robot.clickTagOrLabel("plugin-open-subsonic", null, "Subsonic")
        rule.waitUntil(5_000) { robot.hasAnyNode("serverUrlInput") }
        rule.onNodeWithTag("serverUrlInput", useUnmergedTree = true).performTextReplacement(url)
        rule.onNodeWithTag("serverUsernameInput", useUnmergedTree = true).performTextReplacement(user)
        rule.onNodeWithTag("serverPasswordInput", useUnmergedTree = true).performTextReplacement(pass)
        robot.clickTagOrLabel("serverLoginSubmit", null, "登录", "连接", "Connect", "Sign In")
    }

    @Test
    fun T2_R9_01_malformedUrlOr401AuthFailureShowsCleanErrorWithoutCrash() {
        val server = E2eLoopbackMediaServer().also {
            it.forcedAuthFailure.set(true)
            cleanState.registerCloseable(it)
        }
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        enterSubsonicCredentialsAndSubmit(robot, "http://user:pass@invalid-embedded", "alice", "secret")
        rule.onNode(
            robot.textResolver.anySubstringMatcher("无效", "失败", "不允许", "Invalid", "Error", "嵌入式"),
            useUnmergedTree = true
        ).assertIsDisplayed()
        assertTrue("Embedded-credential URL must be rejected before network call", server.recordedRequests.isEmpty())

        rule.onNodeWithTag("serverUrlInput", useUnmergedTree = true).performTextReplacement(server.baseUrl)
        rule.onNodeWithTag("serverUsernameInput", useUnmergedTree = true).performTextReplacement("alice")
        rule.onNodeWithTag("serverPasswordInput", useUnmergedTree = true).performTextReplacement("secret")
        robot.clickTagOrLabel("serverLoginSubmit", null, "登录", "连接", "Connect", "Sign In")
        rule.waitUntil(10_000) { server.recordedRequests.isNotEmpty() }
        rule.onNode(
            robot.textResolver.anySubstringMatcher("401", "失败", "认证", "Unauthorized", "Authentication"),
            useUnmergedTree = true
        ).assertIsDisplayed()
    }

    @Test
    fun T2_R9_02_etagMismatchAndMidStreamSocketDropRejectCorruptedCache() {
        val server = E2eLoopbackMediaServer().also {
            it.stallAfterBytes.set(4096)
            cleanState.registerCloseable(it)
        }
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Stalled Stream Track", "ARTIST" to "Flaky", "ALBUM" to "Drops")
        )
        server.registerMedia(
            E2eLoopbackMediaServer.MediaItem("drop-1", "drop.flac", "Stalled Stream Track", "Flaky", "Drops", 42, flac, "audio/flac")
        )
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        enterSubsonicCredentialsAndSubmit(robot, server.baseUrl)
        rule.waitUntil(15_000) { robot.hasAnyNode(hasText("Stalled Stream Track")) }
        rule.onNodeWithText("Stalled Stream Track", useUnmergedTree = true).performClick()
        rule.waitUntil(15_000) { server.streamRequestCount() >= 1 }
        rule.waitForIdle()

        // Lift stall, rotate ETag, clear logs, and replay: partial/stale-ETag response must NOT be served from cache
        server.stallAfterBytes.set(-1)
        server.etagVersion.incrementAndGet()
        server.clearRequests()

        rule.onNodeWithText("Stalled Stream Track", useUnmergedTree = true).performClick()
        rule.waitUntil(15_000) { server.streamRequestCount() >= 1 }
        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }
    }

    @Test
    fun T2_R9_03_meteredNetworkPolicyGuardRespectsDisallowedMeteredDownloads() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.goToMainTab("LIBRARY")
        robot.clickTagOrLabel("offlineDownloadsOpen", null, "离线音乐", "Offline Music")
        rule.waitUntil(5_000) { robot.hasAnyNode("offlineDownloads") }

        robot.clickTagOrLabel("offlineNetworkSettings", null, "网络", "下载设置", "Network")
        val meteredDl = rule.onNodeWithTag("meteredDownloads", useUnmergedTree = true)
        val meteredStream = rule.onNodeWithTag("meteredStreaming", useUnmergedTree = true)
        meteredDl.assertIsDisplayed()
        meteredStream.assertIsDisplayed()

        if (meteredDl.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)?.name == "On") {
            meteredDl.performClick()
        }
        if (meteredStream.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)?.name == "On") {
            meteredStream.performClick()
        }
        meteredDl.assertIsOff()
        meteredStream.assertIsOff()
        robot.clickTagOrLabel("streamingCacheCap-512MB", null, "512 MB")

        robot.recreateActivity()
        robot.goToMainTab("LIBRARY")
        robot.clickTagOrLabel("offlineDownloadsOpen", null, "离线音乐", "Offline Music")
        rule.waitUntil(5_000) { robot.hasAnyNode("offlineDownloads") }
        robot.clickTagOrLabel("offlineNetworkSettings", null, "网络", "下载设置", "Network")
        rule.onNodeWithTag("meteredDownloads", useUnmergedTree = true).assertIsOff()
        rule.onNodeWithTag("meteredStreaming", useUnmergedTree = true).assertIsOff()
        rule.onNodeWithText("512", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R9_04_aggregatedSearchPartialFailureStillShowsHealthyLocalResults() {
        val server = E2eLoopbackMediaServer().also {
            it.forcedSearchErrorCode.set(503)
            cleanState.registerCloseable(it)
        }
        val localFlac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Resilient Local Hit", "ARTIST" to "Local", "ALBUM" to "Fallback")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R9_04", mapOf("local.flac" to localFlac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        enterSubsonicCredentialsAndSubmit(robot, server.baseUrl)

        robot.goToMainTab("SEARCH")
        robot.clickTagOrLabel("search-source-ALL", null, "全部来源", "All Sources")
        robot.typeSearchQuery("Resilient Local Hit")
        rule.waitUntil(10_000) {
            server.recordedRequests.any { it.path.contains("search") } &&
                robot.hasAnyNode(hasText("Resilient Local Hit"))
        }
        rule.onNodeWithText("Resilient Local Hit", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R9_05_disablingActiveStreamingPluginCleansSearchTabsSafely() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openPluginRepository", "插件与音源", "Plugins & Sources")

        val toggleNode = rule.onNodeWithTag("plugin-toggle-subsonic", useUnmergedTree = true)
        toggleNode.assertIsDisplayed().performClick()
        rule.waitForIdle()

        robot.goToMainTab("SEARCH")
        rule.onNodeWithTag("searchSources", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("search-source-subsonic", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("Subsonic", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }
}
