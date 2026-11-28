package com.twilightecho.android.e2e.tier4

import android.content.res.Configuration
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAssertions
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.E2eFixtureContentProvider
import com.twilightecho.android.e2e.fixtures.E2eLoopbackMediaServer
import com.twilightecho.android.e2e.fixtures.E2eLyricAndPlaylistGenerator
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.nio.charset.Charset
import java.util.Locale

@RunWith(AndroidJUnit4::class)
class T4RealWorldWorkloadsTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T4_01_ColdStartAudiophileOnboarding() {
        val lrc = E2eLyricAndPlaylistGenerator.loadE2eAssetText("lrc/plain_cn_en.lrc")
        val files = mapOf(
            "Disc1/01_MuSe.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "暮色回响", "ARTIST" to "周杰伦", "ALBUM" to "Audiophile Anthology", "ALBUMARTIST" to "周杰伦", "DISCNUMBER" to "1", "TRACKNUMBER" to "1", "REPLAYGAIN_TRACK_GAIN" to "-4.5 dB")
            ),
            "Disc1/01_MuSe.lrc" to lrc.toByteArray(Charsets.UTF_8),
            "Disc2/02_YeQu.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "夜曲", "ARTIST" to "周杰伦", "ALBUM" to "Audiophile Anthology", "ALBUMARTIST" to "周杰伦", "DISCNUMBER" to "2", "TRACKNUMBER" to "1")
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles("Library", files)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        rule.onNodeWithTag("coldStartSetupCard", useUnmergedTree = true).assertIsDisplayed()
        robot.dismissColdStartSetupRequired()

        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(35_000)

        // Pinyin FTS lookup
        robot.typeSearchQuery("mshx")
        rule.waitUntil(5_000) { robot.hasAnyNode(hasText("暮色回响")) }
        rule.onNodeWithText("暮色回响", useUnmergedTree = true).assertIsDisplayed()

        // Multi-disc album detail ordering & play all
        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Audiophile Anthology", useUnmergedTree = true).performClick()
        E2eAssertions.assertVerticalOrder(
            rule.onNodeWithText("Disc 1", substring = true, useUnmergedTree = true),
            rule.onNodeWithText("暮色回响", useUnmergedTree = true),
            rule.onNodeWithText("Disc 2", substring = true, useUnmergedTree = true),
            rule.onNodeWithText("夜曲", useUnmergedTree = true)
        )
        robot.clickTagOrLabel("playAllButton", null, "播放全部", "Play All")
        rule.waitUntil(15_000) { robot.hasAnyNode("miniPlayer") }

        // MiniPlayer swipe up -> Audio Chain Simple Tone -> Queue save & export
        robot.swipeUpMiniPlayer()
        rule.onNodeWithTag("playbackNote", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("simpleToneVocal", null, "人声增强", "Vocal Boost")
        robot.device.pressBack()

        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("queueSavePlaylist", null, "存为歌单", "Save as Playlist")
        rule.onNodeWithTag("playlistName", useUnmergedTree = true).performTextReplacement("Onboarding Mix")
        robot.clickTagOrLabel("confirmSaveQueuePlaylist", null, "创建", "保存", "Save")
        robot.device.pressBack()
        robot.swipeDownImmersivePlayer()

        robot.openLibraryTab("PLAYLISTS")
        robot.clickTagOrLabel("exportPlaylistButton", null, "导出歌单", "Export Playlist")
        rule.onNode(robot.textResolver.anySubstringMatcher("#EXTM3U", "导出"), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T4_02_PrivateCloudCommuteAndOfflineCache() {
        val server = E2eLoopbackMediaServer().also { cleanState.registerCloseable(it) }
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Commute Cloud Track", "ARTIST" to "Metro", "ALBUM" to "Subway")
        )
        server.registerMedia(
            E2eLoopbackMediaServer.MediaItem("commute-1", "commute.flac", "Commute Cloud Track", "Metro", "Subway", 42, flac, "audio/flac")
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        assertTrue("4x1 & 4x2 Glance widgets must be registered", robot.getInstalledWidgetProviders().size >= 2)

        robot.openSettingsSection("openPluginRepository", "插件与音源", "Plugins & Sources")
        robot.clickTagOrLabel("plugin-open-subsonic", null, "Subsonic")
        rule.waitUntil(5_000) { robot.hasAnyNode("serverUrlInput") }
        rule.onNodeWithTag("serverUrlInput", useUnmergedTree = true).performTextReplacement(server.baseUrl)
        rule.onNodeWithTag("serverUsernameInput", useUnmergedTree = true).performTextReplacement("e2e")
        rule.onNodeWithTag("serverPasswordInput", useUnmergedTree = true).performTextReplacement("e2e")
        robot.clickTagOrLabel("serverLoginSubmit", null, "登录", "连接", "Connect", "Sign In")
        rule.waitUntil(15_000) { robot.hasAnyNode(hasText("Commute Cloud Track")) }

        robot.goToMainTab("SEARCH")
        robot.clickTagOrLabel("search-source-ALL", null, "全部来源", "All Sources")
        robot.typeSearchQuery("Commute")
        rule.waitUntil(10_000) { robot.hasAnyNode(hasText("Commute Cloud Track")) }
        rule.onNodeWithText("Commute Cloud Track", useUnmergedTree = true).performClick()

        val onlineController = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(onlineController)
        } finally {
            rule.runOnUiThread { onlineController.release() }
        }
        assertTrue("Online commute stream must hit server", server.streamRequestCount() >= 1)

        // Download track for offline commute playback, set 512 MB cap, shut down server, and play offline
        rule.onNodeWithText("Commute Cloud Track", useUnmergedTree = true).performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-download", null, "离线下载", "下载", "Download")

        robot.goToMainTab("LIBRARY")
        robot.clickTagOrLabel("offlineDownloadsOpen", null, "离线音乐", "Offline Music")
        rule.waitUntil(5_000) { robot.hasAnyNode("offlineDownloads") }
        robot.clickTagOrLabel("streamingCacheCap-512MB", null, "512 MB")
        rule.waitUntil(15_000) {
            robot.hasAnyNode("offlineDownloadItems") && robot.hasAnyNode(hasText("Commute Cloud Track"))
        }

        val stopCtrl = robot.connectMediaController()
        try {
            runBlocking {
                withContext(Dispatchers.Main) {
                    stopCtrl.stop()
                    stopCtrl.clearMediaItems()
                }
            }
        } finally {
            rule.runOnUiThread { stopCtrl.release() }
        }
        server.clearRequests()
        server.close()

        rule.onNodeWithText("Commute Cloud Track", useUnmergedTree = true).performClick()
        val offlineController = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(offlineController)
        } finally {
            rule.runOnUiThread { offlineController.release() }
        }
        assertEquals("Offline playback after server shutdown must issue 0 stream requests", 0, server.streamRequestCount())
    }

    @Test
    fun T4_03_LegacyTagRescueAndLibraryCuration() {
        val gbkMp3 = E2eAudioBinaryGenerator.buildTaggedMp3Bytes(
            E2eAudioBinaryGenerator.Id3TagSpec(title = "暮色回响", artist = "周杰伦", album = "Rescue LP"),
            legacyCharset = Charset.forName("GBK")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T4_03", mapOf("rescue.mp3" to gbkMp3))
        val originalHash = E2eDeviceStorageDriver.fileSha256("T4_03/rescue.mp3")

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNode(robot.textResolver.anySubstringMatcher("rescue", "Äº", "暮色"), useUnmergedTree = true)
            .performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        robot.clickTagOrLabel("repairEncodingButton", null, "修复旧版编码", "Repair Encoding")
        robot.clickTagOrLabel("encodingOption-GBK", null, "GBK")
        robot.clickTagOrLabel("confirmRepairEncoding", null, "应用", "确认", "Apply")
        rule.waitUntil(10_000) { robot.hasAnyNode(hasText("暮色回响")) }

        assertNotEquals(
            "Repaired tag bytes must persist on disk",
            originalHash,
            E2eDeviceStorageDriver.fileSha256("T4_03/rescue.mp3")
        )
        robot.clickTagOrLabel("ratingStar-5", null, "5", "5星")
        robot.device.pressBack()
        robot.recreateActivity()
        robot.openLibraryTab("SONGS")
        robot.clickTagOrLabel("smartGroup-topRated", null, "高分收藏", "Top Rated")
        rule.onNodeWithText("暮色回响", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T4_04_ExternalFileAuditionAndDspDiagnostics() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Audition Reference", "ARTIST" to "Mastering", "ALBUM" to "Reference")
        )
        val uri = E2eFixtureContentProvider.stageBytes("audition_ref.flac", flac)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.launchActionViewIntent(uri, "audio/flac")
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") || robot.hasAnyNode("immersivePlayer") }

        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }

        if (!robot.hasAnyNode("immersivePlayer")) robot.openMiniPlayer()
        rule.onNodeWithTag("playbackNote", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("replayGainMode-loudnorm", null, "loudnorm", "响度标准化")
        robot.clickTagOrLabel("openSlEsFallbackToggle", null, "OpenSL ES")
        robot.clickTagOrLabel("exportAudioDiagnostics", null, "导出音频诊断快照", "Export Audio Diagnostic Snapshot")

        rule.waitUntil(5_000) { robot.hasAnyNode("diagnosticSnapshotPreview") }
        val preview = rule.onNodeWithTag("diagnosticSnapshotPreview", useUnmergedTree = true)
        preview.assertIsDisplayed()
        E2eAssertions.assertNodeTextMatches(
            preview,
            { text ->
                E2eAssertions.assertPiiRedacted(text, listOf("Bearer", "password"))
                true
            },
            "Diagnostic snapshot must be PII-redacted"
        )
    }

    @Test
    fun T4_05_TabletAdaptiveWorkspaceAndMultilingual() {
        val romaLrc = E2eLyricAndPlaylistGenerator.loadE2eAssetText("lrc/jp_kr_romanized.lrc")
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Adaptive Multilingual Song", "ARTIST" to "Global", "ALBUM" to "Tablet")
        )
        E2eDeviceStorageDriver.stageExternalFiles(
            "T4_05",
            mapOf("tablet.flac" to flac, "tablet.lrc" to romaLrc.toByteArray(Charsets.UTF_8))
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        val enCtx = robot.context.createConfigurationContext(
            Configuration(robot.context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        )
        val libraryId = enCtx.resources.getIdentifier("nav_library", "string", robot.context.packageName)
        assertTrue(libraryId != 0)
        val enLibrary = enCtx.getString(libraryId)

        try {
            robot.setTabletDisplaySize(2200, 1600, 320)
            if (robot.setAppEnglishLocaleIfSupported()) {
                rule.onNodeWithText(enLibrary, useUnmergedTree = true).assertIsDisplayed()
                rule.onNodeWithText("音乐库", useUnmergedTree = true).assertDoesNotExist()
            }
            rule.waitUntil(10_000) { robot.hasAnyNode("navRail") }
            robot.openSettingsSection("openAppearance", "外观", "Appearance")
            robot.clickTagOrLabel("themeMode-LIGHT", null, "浅色", "Light")
            val luma = E2eAssertions.averageLuminance(rule.onRoot().captureToImage())
            assertTrue("Tablet LIGHT theme luminance ($luma) must be > 0.45", luma > 0.45f)

            robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
            E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
            robot.awaitLocalLibraryScanComplete(30_000)

            robot.openLibraryTab("SONGS")
            rule.onNodeWithText("Adaptive Multilingual Song", useUnmergedTree = true).performClick()
            robot.openMiniPlayer()
            E2eAssertions.assertLeftOf(
                rule.onNodeWithTag("coverPlayer", useUnmergedTree = true),
                rule.onNodeWithTag("lyrics", useUnmergedTree = true)
            )
            E2eAssertions.assertTnumAndNoOverflow(rule.onNodeWithTag("playbackQuality", useUnmergedTree = true))
            robot.clickTagOrLabel("lyricRomanizationToggle", null, "罗马音", "Romanization")
            rule.onNodeWithText("Yozora ni hibiku uta", substring = true, useUnmergedTree = true).assertIsDisplayed()
        } finally {
            robot.resetAppLocaleIfSupported()
            robot.resetWindowDisplaySize()
        }
    }

    @Test
    fun T4_06_LargeQueueAndLifecycleResilience() {
        val files = (1..120).associate { i ->
            "%03d.flac".format(i) to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "MegaTrack_%03d".format(i), "ARTIST" to "Orchestra", "ALBUM" to "Symphony 120", "TRACKNUMBER" to "$i")
            )
        }
        E2eDeviceStorageDriver.stageExternalFiles("T4_06", files)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(60_000)

        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Symphony 120", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("playAllButton", null, "播放全部", "Play All")
        rule.waitUntil(15_000) { robot.hasAnyNode("miniPlayer") }

        robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueList") }

        robot.clickTagOrLabel("loadMoreQueue", null, "加载更多", "Load More")
        robot.clickTagOrLabel("queueClear", null, "清空队列", "Clear Queue")
        robot.clickTagOrLabel("undoClearQueue", null, "撤销", "Undo")
        rule.onNodeWithText("MegaTrack_001", useUnmergedTree = true).assertIsDisplayed()

        try {
            robot.device.setOrientationLeft()
            robot.recreateActivity()
            rule.onNodeWithTag("miniPlayer", useUnmergedTree = true).assertIsDisplayed()
            rule.onNodeWithText("MegaTrack_001", substring = true, useUnmergedTree = true).assertIsDisplayed()
        } finally {
            robot.device.setOrientationNatural()
        }
    }
}
