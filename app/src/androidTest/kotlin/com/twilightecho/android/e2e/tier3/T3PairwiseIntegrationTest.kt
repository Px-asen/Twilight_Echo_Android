package com.twilightecho.android.e2e.tier3

import android.content.res.Configuration
import android.os.Environment
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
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
class T3PairwiseIntegrationTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    private fun pickAndAwaitScan(robot: TwilightAppRobot, timeoutMs: Long = 35_000L) {
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(timeoutMs)
    }

    private fun loginSubsonicLoopback(robot: TwilightAppRobot, baseUrl: String) {
        robot.openSettingsSection("openPluginRepository", "插件与音源", "Plugins & Sources")
        robot.clickTagOrLabel("plugin-open-subsonic", null, "Subsonic")
        rule.waitUntil(5_000) { robot.hasAnyNode("serverUrlInput") }
        rule.onNodeWithTag("serverUrlInput", useUnmergedTree = true).performTextReplacement(baseUrl)
        rule.onNodeWithTag("serverUsernameInput", useUnmergedTree = true).performTextReplacement("e2e")
        rule.onNodeWithTag("serverPasswordInput", useUnmergedTree = true).performTextReplacement("e2e")
        robot.clickTagOrLabel("serverLoginSubmit", null, "登录", "连接", "Connect", "Sign In")
    }

    @Test
    fun T3_01_multiDiscSiblingLrcAndPinyinFtsSearch() {
        val lrc = E2eLyricAndPlaylistGenerator.loadE2eAssetText("lrc/plain_cn_en.lrc")
        E2eDeviceStorageDriver.stageExternalFiles(
            "T3_01",
            mapOf(
                "d1.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                    mapOf("TITLE" to "暮色", "ARTIST" to "周杰伦", "ALBUM" to "Dual Anthology", "ALBUMARTIST" to "周杰伦", "DISCNUMBER" to "1", "TRACKNUMBER" to "1")
                ),
                "d2.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                    mapOf("TITLE" to "夜曲", "ARTIST" to "周杰伦", "ALBUM" to "Dual Anthology", "ALBUMARTIST" to "周杰伦", "DISCNUMBER" to "2", "TRACKNUMBER" to "1")
                ),
                "d2.lrc" to lrc.toByteArray(Charsets.UTF_8)
            )
        )
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        pickAndAwaitScan(robot)

        robot.typeSearchQuery("yequ")
        rule.waitUntil(5_000) { robot.hasAnyNode(hasText("夜曲")) }
        rule.onNodeWithText("夜曲", useUnmergedTree = true).assertIsDisplayed()

        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Dual Anthology", useUnmergedTree = true).performClick()
        E2eAssertions.assertVerticalOrder(
            rule.onNodeWithText("Disc 1", substring = true, useUnmergedTree = true),
            rule.onNodeWithText("暮色", useUnmergedTree = true),
            rule.onNodeWithText("Disc 2", substring = true, useUnmergedTree = true),
            rule.onNodeWithText("夜曲", useUnmergedTree = true)
        )
        rule.onNodeWithText("夜曲", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        rule.onNodeWithText("风把暮色带进窗沿", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T3_02_nowPlayingAudioChainSimpleToneAndLoudnormDeepLink() {
        E2eDeviceStorageDriver.stageExternalFiles(
            "T3_02",
            mapOf("chain.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(mapOf("TITLE" to "Chain Tone Track", "ARTIST" to "DSP", "ALBUM" to "Chain")))
        )
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        pickAndAwaitScan(robot)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Chain Tone Track", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        rule.onNodeWithTag("playbackNote", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("simpleToneVocal", null, "人声增强", "Vocal Boost")
        robot.clickTagOrLabel("replayGainMode-loudnorm", null, "loudnorm", "响度标准化")
        robot.clickTagOrLabel("openFullDspRackLink", null, "32 段", "32-band", "完整 DSP")
        rule.waitUntil(5_000) { robot.hasAnyNode("eq-response") }
        rule.onNodeWithTag("eq-response", useUnmergedTree = true).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun T3_03_actionViewQueuedIntoLargeQueueCrossPageReorderWithLyrics() {
        val files = (1..55).associate { i ->
            "%02d.flac".format(i) to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "BaseTrack_%02d".format(i), "ARTIST" to "Pool", "ALBUM" to "Pool LP", "TRACKNUMBER" to "$i")
            )
        }
        E2eDeviceStorageDriver.stageExternalFiles("T3_03", files)
        val extUri = E2eFixtureContentProvider.stageBytes(
            "ext_lyric.mp3",
            E2eAudioBinaryGenerator.buildTaggedMp3Bytes(
                E2eAudioBinaryGenerator.Id3TagSpec(
                    title = "External Reorder Track",
                    artist = "External",
                    album = "External",
                    usltLyrics = "[00:00.00]External embedded lyric"
                )
            )
        )
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        pickAndAwaitScan(robot)

        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Pool LP", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("playAllButton", null, "播放全部", "Play All")
        rule.waitUntil(15_000) { robot.hasAnyNode("miniPlayer") }

        robot.launchActionViewIntent(extUri, "audio/mpeg")
        robot.clickTagOrLabel("externalEnqueueButton", null, "加入当前队列", "Add to Queue")

        if (!robot.hasAnyNode("immersivePlayer")) robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueList") }
        robot.clickTagOrLabel("loadMoreQueue", null, "加载更多", "Load More")

        rule.onNodeWithTag("queueList").performScrollToNode(hasText("External Reorder Track"))
        val extBounds = rule.onNodeWithText("External Reorder Track", useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val handleNodes = rule.onAllNodes(E2eAssertions.hasTestTagPrefix("queueDragHandle-"), useUnmergedTree = true)
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
        val matchedHandle = checkNotNull(
            handleNodes.firstOrNull { node ->
                val cy = node.boundsInRoot.center.y
                cy in (extBounds.top - 24f)..(extBounds.bottom + 24f)
            }
        ) { "Expected queueDragHandle-* aligned with External Reorder Track" }
        val handleTag = checkNotNull(matchedHandle.config.getOrNull(SemanticsProperties.TestTag))

        rule.onNodeWithTag(handleTag, useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(0f, -1500f))
            up()
        }
        rule.waitForIdle()

        // Close and reopen QueueSheet to confirm cross-page order persisted
        robot.device.pressBack()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueList") }
        if (robot.hasAnyNode("loadMoreQueue")) {
            robot.clickTagOrLabel("loadMoreQueue", null, "加载更多", "Load More")
        }
        rule.onNodeWithTag("queueList").performScrollToNode(hasText("External Reorder Track"))
        E2eAssertions.assertVerticalOrder(
            rule.onNodeWithText("External Reorder Track", useUnmergedTree = true),
            rule.onNodeWithText("BaseTrack_50", useUnmergedTree = true)
        )

        // Play External Reorder Track and verify embedded USLT lyrics
        rule.onNodeWithText("External Reorder Track", useUnmergedTree = true).performClick()
        robot.device.pressBack()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        rule.waitUntil(5_000) { robot.hasAnyNode("lyrics") }
        rule.onNodeWithText("External embedded lyric", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T3_04_lightThemeMaterialYouTabletAdaptiveEnglishAndTnum() {
        E2eDeviceStorageDriver.stageExternalFiles(
            "T3_04",
            mapOf(
                "tnum.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                    mapOf("TITLE" to "Tablet Tnum Track", "ARTIST" to "Tablet", "ALBUM" to "Tnum")
                )
            )
        )
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        pickAndAwaitScan(robot)

        robot.openSettingsSection("openAppearance", "外观", "Appearance")
        robot.clickTagOrLabel("themeMode-LIGHT", null, "浅色", "Light")
        robot.clickTagOrLabel("materialYouToggle", null, "跟随系统 Material You 动态取色", "Material You")
        rule.onNodeWithTag("materialYouToggle", useUnmergedTree = true).assertIsOn()

        val enCtx = robot.context.createConfigurationContext(
            Configuration(robot.context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
        )
        val settingsResId = enCtx.resources.getIdentifier("nav_settings", "string", robot.context.packageName)
        assertTrue("values-en/strings.xml must define nav_settings", settingsResId != 0)
        val enSettings = enCtx.getString(settingsResId)

        try {
            robot.setTabletDisplaySize(2200, 1600, 320)
            if (robot.setAppEnglishLocaleIfSupported()) {
                rule.onNodeWithText(enSettings, useUnmergedTree = true).assertIsDisplayed()
                rule.onNodeWithText("设置", useUnmergedTree = true).assertDoesNotExist()
            }
            rule.waitUntil(10_000) { robot.hasAnyNode("navRail") }
            rule.onNodeWithTag("navRail", useUnmergedTree = true).assertIsDisplayed()
            val luma = E2eAssertions.averageLuminance(rule.onRoot().captureToImage())
            assertTrue("Tablet light theme luminance ($luma) must be bright", luma > 0.45f)

            robot.openLibraryTab("SONGS")
            rule.onNodeWithText("Tablet Tnum Track", useUnmergedTree = true).performClick()
            robot.openMiniPlayer()
            val quality = rule.onNodeWithTag("playbackQuality", useUnmergedTree = true)
            quality.assertIsDisplayed()
            E2eAssertions.assertTnumAndNoOverflow(quality)
        } finally {
            robot.resetAppLocaleIfSupported()
            robot.resetWindowDisplaySize()
        }
    }

    @Test
    fun T3_05_m3u8ImportTagEditAllSourcesSearchAndOfflineCache() {
        val server = E2eLoopbackMediaServer().also { cleanState.registerCloseable(it) }
        val remoteFlac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Hybrid Cloud Track", "ARTIST" to "Cloud", "ALBUM" to "Cloud")
        )
        server.registerMedia(
            E2eLoopbackMediaServer.MediaItem("hc-1", "hc.flac", "Hybrid Cloud Track", "Cloud", "Cloud", 42, remoteFlac, "audio/flac")
        )
        val localFlac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Hybrid Local Track", "ARTIST" to "Local", "ALBUM" to "Hybrid")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T3_05", mapOf("local.flac" to localFlac))
        val m3u8 = E2eLyricAndPlaylistGenerator.buildM3u8Bytes(listOf(Triple("local.flac", 42, "Hybrid Local Track")))
        E2eDeviceStorageDriver.stageSafPickableFiles(
            Environment.DIRECTORY_DOWNLOADS,
            "TwilightE2E",
            mapOf("hybrid.m3u8" to m3u8)
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        pickAndAwaitScan(robot)

        // Import M3U8 playlist
        robot.openLibraryTab("PLAYLISTS")
        robot.clickTagOrLabel("importPlaylistButton", null, "导入歌单", "Import Playlist")
        E2eDeviceStorageDriver.pickSafDocument("hybrid.m3u8", subdir = "Download/TwilightE2E")
        rule.waitUntil(10_000) {
            robot.hasAnyNode(hasText("Hybrid Local Track")) || robot.hasAnyNode(hasText("hybrid", substring = true))
        }
        if (!robot.hasAnyNode(hasText("Hybrid Local Track"))) {
            rule.onNodeWithText("hybrid", substring = true, useUnmergedTree = true).performClick()
        }
        rule.onNodeWithText("Hybrid Local Track", useUnmergedTree = true).assertIsDisplayed()

        // Edit tag title on local track
        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Hybrid Local Track", useUnmergedTree = true).performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        robot.clickTagOrLabel("editTagsButton", null, "编辑标签", "编辑标签与封面", "Edit Tags")
        rule.onNodeWithTag("tagTitleInput", useUnmergedTree = true).performTextReplacement("Hybrid Local Edited")
        robot.clickTagOrLabel("saveTagsButton", null, "保存", "Save")
        rule.onNodeWithText("Hybrid Local Edited", useUnmergedTree = true).assertIsDisplayed()
        robot.device.pressBack()

        // Connect loopback Subsonic & verify aggregated search
        loginSubsonicLoopback(robot, server.baseUrl)
        rule.waitUntil(15_000) { server.recordedRequests.any { it.path.contains("/rest/ping.view") } }

        robot.goToMainTab("SEARCH")
        robot.clickTagOrLabel("search-source-ALL", null, "全部来源", "All Sources")
        robot.typeSearchQuery("Hybrid")
        rule.waitUntil(15_000) {
            robot.hasAnyNode(hasText("Hybrid Local Edited")) &&
                robot.hasAnyNode(hasText("Hybrid Cloud Track"))
        }
        rule.onNodeWithText("Hybrid Local Edited", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Hybrid Cloud Track", useUnmergedTree = true).assertIsDisplayed()

        // Play cloud track and verify streaming cache serves replay with 0 new stream requests
        rule.onNodeWithText("Hybrid Cloud Track", useUnmergedTree = true).performClick()
        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }
        assertTrue("First cloud playback must hit stream endpoint", server.streamRequestCount() >= 1)
        server.clearRequests()
        rule.onNodeWithText("Hybrid Cloud Track", useUnmergedTree = true).performClick()
        rule.waitForIdle()
        assertEquals("Cached cloud replay must issue 0 new stream requests", 0, server.streamRequestCount())
    }

    @Test
    fun T3_06_foldersTreeSortAzFastScrollAndQueueClearUndo() {
        val files = mapOf(
            "AlphaDir/A.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(mapOf("TITLE" to "Alpha Folder Song", "ARTIST" to "A", "ALBUM" to "F", "DATE" to "2020")),
            "ZetaDir/Z.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(mapOf("TITLE" to "Zeta Folder Song", "ARTIST" to "Z", "ALBUM" to "F", "DATE" to "2025"))
        )
        E2eDeviceStorageDriver.stageExternalFiles("T3_06", files)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        pickAndAwaitScan(robot)

        robot.openLibraryTab("FOLDERS")
        rule.onNodeWithTag("folderTreeToggle", useUnmergedTree = true).assertIsDisplayed().performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode(hasText("ZetaDir", substring = true)) }
        rule.onNodeWithText("ZetaDir", substring = true, useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("playlistSort-YEAR", null, "年份", "Year")
        robot.clickTagOrLabel("fastScrollLetter-Z", null, "Z")
        rule.onNodeWithText("Zeta Folder Song", substring = true, useUnmergedTree = true).performClick()

        robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueList") }
        rule.onNodeWithText("Zeta Folder Song", useUnmergedTree = true).assertIsDisplayed()
        robot.clickTagOrLabel("queueClear", null, "清空队列", "Clear Queue")
        robot.clickTagOrLabel("undoClearQueue", null, "撤销", "Undo")
        rule.onNodeWithText("Zeta Folder Song", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T3_07_hybridScanGbkRepairCoverRwEditAndDeduplicatedRescan() {
        val gbkMp3 = E2eAudioBinaryGenerator.buildTaggedMp3Bytes(
            E2eAudioBinaryGenerator.Id3TagSpec(title = "暮色回响", artist = "周杰伦", album = "旧编码专辑"),
            legacyCharset = Charset.forName("GBK")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T3_07", mapOf("gbk.mp3" to gbkMp3))
        val beforeDiskHash = E2eDeviceStorageDriver.fileSha256("T3_07/gbk.mp3")
        val coverPng = E2eAudioBinaryGenerator.buildTestCoverPng(0x2563EB, 0xBFDBFE)
        E2eDeviceStorageDriver.stageSafPickableFiles(
            Environment.DIRECTORY_PICTURES,
            "TwilightE2E",
            mapOf("t307_cover.png" to coverPng)
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        pickAndAwaitScan(robot)

        robot.openLibraryTab("SONGS")
        rule.onNode(robot.textResolver.anySubstringMatcher("gbk", "Äº", "暮色"), useUnmergedTree = true)
            .performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        robot.clickTagOrLabel("repairEncodingButton", null, "修复旧版编码", "Repair Encoding")
        robot.clickTagOrLabel("encodingOption-GBK", null, "GBK")
        robot.clickTagOrLabel("confirmRepairEncoding", null, "应用", "确认", "Apply")
        rule.waitUntil(10_000) { robot.hasAnyNode(hasText("暮色回响")) }

        // Cover RW edit on the same track
        robot.clickTagOrLabel("editTagsButton", null, "编辑标签", "编辑标签与封面", "Edit Tags")
        robot.clickTagOrLabel("pickCoverButton", null, "更换封面", "选择封面", "Pick Cover", "Change Cover")
        E2eDeviceStorageDriver.pickSafDocument("t307_cover.png", subdir = "Pictures/TwilightE2E")
        robot.clickTagOrLabel("saveTagsButton", null, "保存", "Save")
        rule.waitForIdle()
        assertNotEquals(
            "Repaired + cover-edited file bytes must persist on disk",
            beforeDiskHash,
            E2eDeviceStorageDriver.fileSha256("T3_07/gbk.mp3")
        )
        robot.device.pressBack()

        // Incremental rescan must deduplicate (exactly 1 row for 暮色回响)
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        robot.triggerRescanAndAwaitComplete(30_000)
        robot.openLibraryTab("SONGS")
        rule.onAllNodesWithText("暮色回响", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun T3_08_miniPlayerGesturesAudioChainOpenSlEsToggleAndDiagnostics() {
        val files = mapOf(
            "1.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(mapOf("TITLE" to "Swipe First", "ARTIST" to "S", "ALBUM" to "Gestures", "TRACKNUMBER" to "1")),
            "2.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(mapOf("TITLE" to "Swipe Second", "ARTIST" to "S", "ALBUM" to "Gestures", "TRACKNUMBER" to "2"))
        )
        E2eDeviceStorageDriver.stageExternalFiles("T3_08", files)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        pickAndAwaitScan(robot)

        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Gestures", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("playAllButton", null, "播放全部", "Play All")
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") }

        rule.onNodeWithTag("miniPlayer").performTouchInput { swipeLeft() }
        rule.waitUntil(5_000) { robot.hasAnyNode(hasText("Swipe Second")) }
        robot.swipeUpMiniPlayer()
        rule.onNodeWithTag("playbackNote", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("openSlEsFallbackToggle", null, "OpenSL ES")
        robot.clickTagOrLabel("exportAudioDiagnostics", null, "导出音频诊断快照", "Export Audio Diagnostic Snapshot")
        rule.waitUntil(5_000) { robot.hasAnyNode("diagnosticSnapshotPreview") }
        rule.onNodeWithTag("diagnosticSnapshotPreview", useUnmergedTree = true).assertIsDisplayed()
        robot.device.pressBack()
        rule.onNodeWithText("Swipe Second", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T3_09_replayGainScanLoudnormFiveStarRatingAndSmartGroups() {
        val loudWav = E2eAudioBinaryGenerator.buildPcmWavBytes(
            durationSec = 3.0, dbfsAmplitude = -6.0,
            infoTags = mapOf("INAM" to "Loud Five Star", "IART" to "Star", "IPRD" to "RG Stats")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T3_09", mapOf("loud.wav" to loudWav))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        pickAndAwaitScan(robot)

        robot.clickTagOrLabel("scanReplayGainButton", null, "扫描响度", "Scan ReplayGain")
        rule.waitUntil(30_000) {
            robot.hasAnyNode(robot.textResolver.anySubstringMatcher("dB", "LUFS", "完成", "Complete"))
        }
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("replayGainMode-loudnorm", null, "loudnorm", "响度标准化")

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Loud Five Star", useUnmergedTree = true).performClick()
        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }

        rule.onNodeWithText("Loud Five Star", useUnmergedTree = true).performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        robot.clickTagOrLabel("ratingStar-5", null, "5", "5星")
        robot.device.pressBack()

        robot.clickTagOrLabel("smartGroup-topRated", null, "高分收藏", "Top Rated")
        rule.onNodeWithText("Loud Five Star", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T3_10_subsonicStreamWordLyricsOffsetAndGlanceWidgetMetadata() {
        val wordRomaLrc = E2eLyricAndPlaylistGenerator.loadE2eAssetText("lrc/jp_kr_romanized.lrc") + "\n" +
            E2eLyricAndPlaylistGenerator.loadE2eAssetText("lrc/word_by_word_cn.lrc")
        val server = E2eLoopbackMediaServer().also { cleanState.registerCloseable(it) }
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Cloud Word Lyric", "ARTIST" to "Cloud", "ALBUM" to "Stream Sync", "LYRICS" to wordRomaLrc)
        )
        server.registerMedia(
            E2eLoopbackMediaServer.MediaItem(
                id = "sw-1",
                fileName = "sw.flac",
                title = "Cloud Word Lyric",
                artist = "Cloud",
                album = "Stream Sync",
                durationSec = 42,
                bytes = flac,
                mimeType = "audio/flac",
                lyrics = wordRomaLrc
            )
        )
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        assertTrue("Glance widget providers registered", robot.getInstalledWidgetProviders().size >= 2)

        loginSubsonicLoopback(robot, server.baseUrl)
        rule.waitUntil(15_000) { server.recordedRequests.any { it.path.contains("/rest/ping.view") } }
        rule.waitUntil(15_000) { robot.hasAnyNode(hasText("Cloud Word Lyric")) }
        rule.onNodeWithText("Cloud Word Lyric", useUnmergedTree = true).performClick()
        rule.waitUntil(15_000) { server.streamRequestCount() >= 1 }

        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
            val metaTitle = runBlocking {
                withContext(Dispatchers.Main) { controller.mediaMetadata.title?.toString() }
            }
            assertEquals("MediaSession metadata title must match streamed track", "Cloud Word Lyric", metaTitle)
        } finally {
            rule.runOnUiThread { controller.release() }
        }

        if (!robot.hasAnyNode("immersivePlayer")) robot.openMiniPlayer()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        rule.waitUntil(5_000) { robot.hasAnyNode("lyrics") }
        rule.onNodeWithTag("lyric-line-0", useUnmergedTree = true).assertIsDisplayed()
        robot.clickTagOrLabel("lyricRomanizationToggle", null, "罗马音", "Romanization")
        rule.onNodeWithText("Yozora ni hibiku uta", substring = true, useUnmergedTree = true).assertIsDisplayed()
        robot.clickTagOrLabel("lyricOffsetPlus", null, "+0.5s")
        rule.onNodeWithText("+0.5s", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T3_11_multiPageQueueSheetGlassmorphismAndTnumDurations() {
        val brightCover = E2eAudioBinaryGenerator.buildTestCoverPng(0xFFFFFF, 0xFFE4E6)
        val files = (1..100).associate { i ->
            "%03d.flac".format(i) to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "TnumQueue_%03d".format(i), "ARTIST" to "Q", "ALBUM" to "Q100"),
                coverPngBytes = if (i == 1) brightCover else null
            )
        }
        E2eDeviceStorageDriver.stageExternalFiles("T3_11", files)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        pickAndAwaitScan(robot, timeoutMs = 60_000L)

        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Q100", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("playAllButton", null, "播放全部", "Play All")
        robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueList") }

        robot.clickTagOrLabel("loadMoreQueue", null, "加载更多", "Load More")
        rule.onNodeWithTag("queueList").performScrollToNode(hasText("TnumQueue_060"))
        rule.onNodeWithText("TnumQueue_060", useUnmergedTree = true).assertIsDisplayed()

        val durationNode = rule.onNode(robot.textResolver.anySubstringMatcher("0:42", "0:0"), useUnmergedTree = true)
        E2eAssertions.assertTnumAndNoOverflow(durationNode)

        val queueStats = E2eAssertions.luminanceStats(rule.onNodeWithTag("queueSheet").captureToImage())
        assertTrue(
            "Glassmorphism QueueSheet must preserve foreground/background contrast >= 0.20 (got ${queueStats[1] - queueStats[0]})",
            queueStats[1] - queueStats[0] >= 0.20f
        )
    }

    @Test
    fun T3_12_bluetoothGuidanceLoudnormDspAndPiiSafeDiagnostics() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        robot.clickTagOrLabel("replayGainMode-loudnorm", null, "loudnorm", "响度标准化")
        rule.onNode(robot.textResolver.anySubstringMatcher("LDAC", "aptX", "SBC", "蓝牙", "Bluetooth"), useUnmergedTree = true)
            .performScrollTo()
            .assertIsDisplayed()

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
            "Exported diagnostics must remain PII-free"
        )
    }
}
