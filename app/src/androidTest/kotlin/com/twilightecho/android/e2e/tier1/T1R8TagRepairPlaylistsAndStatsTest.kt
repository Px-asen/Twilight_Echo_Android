package com.twilightecho.android.e2e.tier1

import android.os.Environment
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.E2eFixtureContentProvider
import com.twilightecho.android.e2e.fixtures.E2eLyricAndPlaylistGenerator
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.nio.charset.Charset

@RunWith(AndroidJUnit4::class)
class T1R8TagRepairPlaylistsAndStatsTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T1_R8_01_tagAndCoverRwEditPersistsToProviderFileBytes() {
        val originalFlac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Before Tag Edit", "ARTIST" to "Old Artist", "ALBUM" to "Tag Edit Album")
        )
        val initialHash = E2eAudioBinaryGenerator.sha256Hex(originalFlac)
        val uri = E2eFixtureContentProvider.stageBytes("editable.flac", originalFlac)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.launchActionViewIntent(uri, "audio/flac")
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") || robot.hasAnyNode("immersivePlayer") }
        if (!robot.hasAnyNode("immersivePlayer")) robot.openMiniPlayer()

        rule.onNode(robot.textResolver.anyLabelMatcher(null, "更多播放操作", "More playback actions", "More"), useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("moreAction-viewTags", null, "查看标签详情", "View Tag Details")
        rule.waitUntil(5_000) { robot.hasAnyNode("trackInfoSheet") }

        robot.clickTagOrLabel("editTagsButton", null, "编辑标签", "编辑标签与封面", "Edit Tags")
        rule.onNodeWithTag("tagTitleInput", useUnmergedTree = true).performTextReplacement("After Tag Edit")
        robot.clickTagOrLabel("saveTagsButton", null, "保存", "Save")

        val updatedHash = E2eFixtureContentProvider.sha256("editable.flac")
        assertNotEquals("File bytes must change after RW tag save", initialHash, updatedHash)
        rule.onNodeWithText("After Tag Edit", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R8_02_batchAlbumCoverUpdateAppliesAcrossAlbumTracks() {
        val files = mapOf(
            "01.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Batch Cover One", "ARTIST" to "Cover Band", "ALBUM" to "Batch Cover LP", "TRACKNUMBER" to "1")
            ),
            "02.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Batch Cover Two", "ARTIST" to "Cover Band", "ALBUM" to "Batch Cover LP", "TRACKNUMBER" to "2")
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles("R8_02", files)
        val coverPng = E2eAudioBinaryGenerator.buildTestCoverPng(0x16A34A, 0xBBF7D0)
        E2eDeviceStorageDriver.stageSafPickableFiles(
            Environment.DIRECTORY_PICTURES,
            "TwilightE2E",
            mapOf("batch_cover.png" to coverPng)
        )
        val sha1Before = E2eDeviceStorageDriver.fileSha256("R8_02/01.flac")
        val sha2Before = E2eDeviceStorageDriver.fileSha256("R8_02/02.flac")

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Batch Cover LP", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("batchEditAlbumCover", null, "批量更换封面", "Update Album Cover", "编辑封面")
        E2eDeviceStorageDriver.pickSafDocument("batch_cover.png", subdir = "Pictures/TwilightE2E")

        rule.waitUntil(15_000) { !robot.hasAnyNode("batchCoverProgress") }
        rule.waitForIdle()
        assertNotEquals(
            "Track 01 bytes must update after batch album cover write",
            sha1Before,
            E2eDeviceStorageDriver.fileSha256("R8_02/01.flac")
        )
        assertNotEquals(
            "Track 02 bytes must update after batch album cover write",
            sha2Before,
            E2eDeviceStorageDriver.fileSha256("R8_02/02.flac")
        )
        rule.onNodeWithTag("loadedTrackArtwork", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R8_03_legacyGbkMojibakeEncodingRepairRestoresUtf8Title() {
        val gbkMp3 = E2eAudioBinaryGenerator.buildTaggedMp3Bytes(
            E2eAudioBinaryGenerator.Id3TagSpec(
                title = "暮色回响",
                artist = "周杰伦",
                album = "范特西"
            ),
            legacyCharset = Charset.forName("GBK")
        )
        E2eDeviceStorageDriver.stageExternalFiles("R8_03", mapOf("mojibake.mp3" to gbkMp3))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNode(robot.textResolver.anySubstringMatcher("mojibake", "Äº", "暮色"), useUnmergedTree = true)
            .performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        robot.clickTagOrLabel("repairEncodingButton", null, "修复旧版编码", "Repair Encoding")
        robot.clickTagOrLabel("encodingOption-GBK", null, "GBK")
        robot.clickTagOrLabel("confirmRepairEncoding", null, "应用", "确认", "Apply")

        rule.waitUntil(10_000) { robot.hasAnyNode(hasText("暮色回响")) }
        rule.onNodeWithText("暮色回响", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R8_04_m3u8AndPlsImportRenameAndExportRoundTrip() {
        val m3u8 = E2eLyricAndPlaylistGenerator.loadE2eAssetText("playlists/sample_relative.m3u8")
        val pls = E2eLyricAndPlaylistGenerator.loadE2eAssetText("playlists/sample_winamp.pls")
        val files = mapOf(
            "Disc1/01_MuSeHuiXiang.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "暮色回响", "ARTIST" to "周杰伦", "ALBUM" to "Anthology")
            ),
            "Disc2/02_YeQu.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "夜曲", "ARTIST" to "周杰伦", "ALBUM" to "Anthology")
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles("R8_04", files)
        E2eDeviceStorageDriver.stageSafPickableFiles(
            Environment.DIRECTORY_DOWNLOADS,
            "TwilightE2E",
            mapOf(
                "import.m3u8" to m3u8.toByteArray(Charsets.UTF_8),
                "import.pls" to pls.toByteArray(Charsets.UTF_8)
            )
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("PLAYLISTS")
        robot.clickTagOrLabel("importPlaylistButton", null, "导入歌单", "Import Playlist")
        E2eDeviceStorageDriver.pickSafDocument("import.m3u8", subdir = "Download/TwilightE2E")
        rule.waitUntil(10_000) {
            robot.hasAnyNode(hasText("暮色回响")) || robot.hasAnyNode(hasText("import", substring = true))
        }
        if (!robot.hasAnyNode(hasText("暮色回响"))) {
            rule.onNodeWithText("import", substring = true, useUnmergedTree = true).performClick()
        }
        rule.onNodeWithText("暮色回响", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("夜曲", useUnmergedTree = true).assertIsDisplayed()

        // Also import .pls playlist
        robot.openLibraryTab("PLAYLISTS")
        robot.clickTagOrLabel("importPlaylistButton", null, "导入歌单", "Import Playlist")
        E2eDeviceStorageDriver.pickSafDocument("import.pls", subdir = "Download/TwilightE2E")
        rule.waitUntil(10_000) {
            robot.hasAnyNode(hasText("暮色回响")) || robot.hasAnyNode(hasText("import.pls", substring = true))
        }

        // Rename and export
        robot.clickTagOrLabel("renamePlaylistButton", null, "重命名歌单", "Rename Playlist")
        rule.onNodeWithTag("playlistName", useUnmergedTree = true)
            .assertIsDisplayed()
            .performTextReplacement("Renamed E2E Mix")
        robot.clickTagOrLabel("confirmRenamePlaylist", null, "保存", "确定", "Save")
        rule.onNodeWithText("Renamed E2E Mix", useUnmergedTree = true).assertIsDisplayed()

        robot.clickTagOrLabel("exportPlaylistButton", null, "导出歌单", "Export Playlist")
        rule.waitUntil(5_000) {
            robot.hasAnyNode(robot.textResolver.anySubstringMatcher("#EXTM3U", "01_MuSeHuiXiang.flac"))
        }
        rule.onNode(robot.textResolver.anySubstringMatcher("#EXTM3U", "01_MuSeHuiXiang.flac"), useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun T1_R8_05_localPlayStatsAndStarRatingUnlockSmartGroups() {
        val files = mapOf(
            "rated.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Five Star Track", "ARTIST" to "Star Artist", "ALBUM" to "Smart Group Album")
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles("R8_05", files)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Five Star Track", useUnmergedTree = true).performClick()
        Thread.sleep(1500)
        rule.onNodeWithText("Five Star Track", useUnmergedTree = true).performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        robot.clickTagOrLabel("ratingStar-5", null, "5", "5星")
        robot.device.pressBack()

        robot.openLibraryTab("SONGS")
        robot.clickTagOrLabel("smartGroup-topRated", null, "高分收藏", "Top Rated")
        rule.onNodeWithText("Five Star Track", useUnmergedTree = true).assertIsDisplayed()
    }
}
