package com.twilightecho.android.e2e.tier1

import androidx.compose.ui.test.assertIsDisplayed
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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T1R9StreamingPluginsCacheAndSearchTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    private fun startServerWithTrack(title: String = "Twilight Cloud Track"): E2eLoopbackMediaServer {
        val server = E2eLoopbackMediaServer().also { cleanState.registerCloseable(it) }
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to title, "ARTIST" to "Cloud Artist", "ALBUM" to "Cloud Album")
        )
        server.registerMedia(
            E2eLoopbackMediaServer.MediaItem(
                id = "sub-1",
                fileName = "twilight_cloud.flac",
                title = title,
                artist = "Cloud Artist",
                album = "Cloud Album",
                durationSec = 42,
                bytes = flac,
                mimeType = "audio/flac"
            )
        )
        return server
    }

    private fun loginLoopbackProvider(
        robot: TwilightAppRobot,
        pluginTag: String,
        pluginLabel: String,
        baseUrl: String,
        user: String = "e2e",
        pass: String = "e2e"
    ) {
        robot.openSettingsSection("openPluginRepository", "插件与音源", "Plugins & Sources")
        robot.clickTagOrLabel(pluginTag, null, pluginLabel)
        rule.waitUntil(5_000) { robot.hasAnyNode("serverUrlInput") }
        rule.onNodeWithTag("serverUrlInput", useUnmergedTree = true).performTextReplacement(baseUrl)
        rule.onNodeWithTag("serverUsernameInput", useUnmergedTree = true).performTextReplacement(user)
        rule.onNodeWithTag("serverPasswordInput", useUnmergedTree = true).performTextReplacement(pass)
        robot.clickTagOrLabel("serverLoginSubmit", null, "登录", "连接", "Connect", "Sign In")
    }

    @Test
    fun T1_R9_01_bundledAbiV2PluginsInstallAndActivateCleanly() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openPluginRepository", "插件与音源", "Plugins & Sources")

        rule.onNodeWithTag("pluginRepository", useUnmergedTree = true).assertIsDisplayed()
        for (pluginName in listOf("WebDAV", "Subsonic", "Jellyfin")) {
            rule.onNodeWithText(pluginName, substring = true, useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    fun T1_R9_02_subsonicAndWebdavLoopbackLoginBrowseAndPlay() {
        val server = startServerWithTrack("Loopback Subsonic Song")
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        loginLoopbackProvider(robot, "plugin-open-subsonic", "Subsonic", server.baseUrl)
        rule.waitUntil(15_000) {
            server.recordedRequests.any { it.path.contains("/rest/ping.view") }
        }
        rule.waitUntil(15_000) { robot.hasAnyNode(hasText("Loopback Subsonic Song")) }
        rule.onNodeWithText("Loopback Subsonic Song", useUnmergedTree = true).performClick()
        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }
        assertTrue("Subsonic stream endpoint must be hit", server.streamRequestCount() >= 1)

        // WebDAV login & PROPFIND verification
        server.clearRequests()
        loginLoopbackProvider(robot, "plugin-open-webdav", "WebDAV", server.baseUrl)
        rule.waitUntil(15_000) {
            server.recordedRequests.any { it.method == "PROPFIND" }
        }
        assertTrue(
            "WebDAV loopback server must receive PROPFIND",
            server.recordedRequests.any { it.method == "PROPFIND" }
        )
    }

    @Test
    fun T1_R9_03_unifiedDownloadableMediaSourceCachesProviderTrackWithZeroRedundantStream() {
        val server = startServerWithTrack("Cached Cloud Song")
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        loginLoopbackProvider(robot, "plugin-open-subsonic", "Subsonic", server.baseUrl)
        rule.waitUntil(15_000) { robot.hasAnyNode(hasText("Cached Cloud Song")) }
        rule.onNodeWithText("Cached Cloud Song", useUnmergedTree = true).performClick()
        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }

        val streamCallsAfterFirst = server.streamRequestCount()
        assertTrue("First playback must hit stream endpoint", streamCallsAfterFirst >= 1)
        server.clearRequests()

        // Second play should read from bounded streaming/offline cache
        rule.onNodeWithText("Cached Cloud Song", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals("Cached replay must issue 0 new stream requests", 0, server.streamRequestCount())
    }

    @Test
    fun T1_R9_04_offlineMusicEntryPointsInHomeAndSettingsAndCacheCapPersistence() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        robot.goToMainTab("LIBRARY")
        robot.clickTagOrLabel("offlineDownloadsOpen", null, "离线音乐", "Offline Music")
        rule.waitUntil(5_000) { robot.hasAnyNode("offlineDownloads") }
        robot.clickTagOrLabel("streamingCacheCap-2GB", null, "2 GB")

        robot.recreateActivity()
        robot.goToMainTab("SETTINGS")
        robot.clickTagOrLabel("openOfflineSettings", null, "离线音乐", "Offline Music")
        rule.waitUntil(5_000) { robot.hasAnyNode("offlineDownloads") }
        rule.onNodeWithText("2 GB", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R9_05_allSourcesAggregatedSearchQueriesLocalFtsAndPluginsInParallel() {
        val server = startServerWithTrack("Twilight Remote Anthem")
        val localFlac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Twilight Local Ballad", "ARTIST" to "Local Band", "ALBUM" to "Local LP")
        )
        E2eDeviceStorageDriver.stageExternalFiles("R9_05", mapOf("local.flac" to localFlac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        loginLoopbackProvider(robot, "plugin-open-subsonic", "Subsonic", server.baseUrl)

        robot.goToMainTab("SEARCH")
        robot.clickTagOrLabel("search-source-ALL", null, "全部来源", "All Sources")
        robot.typeSearchQuery("Twilight")
        rule.waitUntil(15_000) {
            robot.hasAnyNode(hasText("Twilight Local Ballad")) &&
                robot.hasAnyNode(hasText("Twilight Remote Anthem"))
        }
        rule.onNodeWithText("Twilight Local Ballad", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Twilight Remote Anthem", useUnmergedTree = true).assertIsDisplayed()
    }
}
