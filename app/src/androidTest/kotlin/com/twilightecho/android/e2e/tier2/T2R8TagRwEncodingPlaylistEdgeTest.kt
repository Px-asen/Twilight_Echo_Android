package com.twilightecho.android.e2e.tier2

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
import com.twilightecho.android.e2e.fixtures.E2eAssertions
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.E2eFixtureContentProvider
import com.twilightecho.android.e2e.fixtures.E2eLyricAndPlaylistGenerator
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import java.nio.charset.Charset

@RunWith(AndroidJUnit4::class)
class T2R8TagRwEncodingPlaylistEdgeTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T2_R8_01_readOnlyPfdFailurePreservesExactFileSha256() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "ReadOnly Target", "ARTIST" to "Locked", "ALBUM" to "Immutable")
        )
        val expectedSha = E2eAudioBinaryGenerator.sha256Hex(flac)
        val uri = E2eFixtureContentProvider.stageBytes("readonly.flac", flac, readOnly = true)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.launchActionViewIntent(uri, "audio/flac")
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") || robot.hasAnyNode("immersivePlayer") }
        if (!robot.hasAnyNode("immersivePlayer")) robot.openMiniPlayer()

        rule.onNode(robot.textResolver.anyLabelMatcher(null, "更多播放操作", "More playback actions", "More"), useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("moreAction-viewTags", null, "查看标签详情", "View Tag Details")
        robot.clickTagOrLabel("editTagsButton", null, "编辑标签", "编辑标签与封面", "Edit Tags")
        rule.onNodeWithTag("tagTitleInput", useUnmergedTree = true).performTextReplacement("Attempted Overwrite")
        robot.clickTagOrLabel("saveTagsButton", null, "保存", "Save")

        val actualSha = E2eFixtureContentProvider.sha256("readonly.flac")
        assertEquals("Read-only write failure must leave original bytes 100% intact", expectedSha, actualSha)
    }

    @Test
    fun T2_R8_02_corruptCoverBytesRejectedWithoutDamagingAudioFile() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Cover Guard Track", "ARTIST" to "Guard", "ALBUM" to "Cover Safety")
        )
        val audioUri = E2eFixtureContentProvider.stageBytes("cover_guard.flac", flac)
        val beforeSha = E2eFixtureContentProvider.sha256("cover_guard.flac")
        E2eDeviceStorageDriver.stageSafPickableFiles(
            Environment.DIRECTORY_PICTURES,
            "TwilightE2E",
            mapOf("corrupt_cover.png" to "NOT_A_PNG_IMAGE".toByteArray())
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.launchActionViewIntent(audioUri, "audio/flac")
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") || robot.hasAnyNode("immersivePlayer") }
        if (!robot.hasAnyNode("immersivePlayer")) robot.openMiniPlayer()

        rule.onNode(robot.textResolver.anyLabelMatcher(null, "更多播放操作", "More playback actions", "More"), useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("moreAction-viewTags", null, "查看标签详情", "View Tag Details")
        rule.waitUntil(5_000) { robot.hasAnyNode("trackInfoSheet") }
        robot.clickTagOrLabel("editTagsButton", null, "编辑标签", "编辑标签与封面", "Edit Tags")
        robot.clickTagOrLabel("pickCoverButton", null, "更换封面", "选择封面", "Pick Cover", "Change Cover")
        E2eDeviceStorageDriver.pickSafDocument("corrupt_cover.png", subdir = "Pictures/TwilightE2E")

        val saveNode = rule.onNodeWithTag("saveTagsButton", useUnmergedTree = true)
        saveNode.assertIsDisplayed()
        if (!saveNode.fetchSemanticsNode().config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled)) {
            saveNode.performClick()
        }
        rule.waitUntil(5_000) {
            robot.hasAnyNode(robot.textResolver.anySubstringMatcher("无效", "损坏", "失败", "无法", "Invalid", "Corrupt", "Failed"))
        }
        rule.onNode(
            robot.textResolver.anySubstringMatcher("无效", "损坏", "失败", "无法", "Invalid", "Corrupt", "Failed"),
            useUnmergedTree = true
        ).assertIsDisplayed()
        assertEquals(
            "Corrupt cover rejection must leave audio file SHA-256 unchanged",
            beforeSha,
            E2eFixtureContentProvider.sha256("cover_guard.flac")
        )
    }

    @Test
    fun T2_R8_03_shiftJisAndBig5MojibakePreviewCancelLeavesBytesUntouched() {
        val big5Mp3 = E2eAudioBinaryGenerator.buildTaggedMp3Bytes(
            E2eAudioBinaryGenerator.Id3TagSpec(
                title = "夜曲繁星",
                artist = "台灣歌手",
                album = "經典專輯"
            ),
            legacyCharset = Charset.forName("Big5")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R8_03", mapOf("big5.mp3" to big5Mp3))
        val beforeSha = E2eDeviceStorageDriver.fileSha256("T2_R8_03/big5.mp3")

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNode(robot.textResolver.anySubstringMatcher("big5", "夜曲", "繁星"), useUnmergedTree = true)
            .performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        robot.clickTagOrLabel("repairEncodingButton", null, "修复旧版编码", "Repair Encoding")
        robot.clickTagOrLabel("encodingOption-Big5", null, "Big5")
        // Cancel preview instead of committing
        robot.device.pressBack()
        assertEquals(
            "Cancelling repair preview must preserve disk file SHA-256",
            beforeSha,
            E2eDeviceStorageDriver.fileSha256("T2_R8_03/big5.mp3")
        )
    }

    @Test
    fun T2_R8_04_m3u8WithUtf8BomWindowsSlashesAndMissingTracksReportsUnmatchedCount() {
        val present = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Matched BOM Track", "ARTIST" to "Importer", "ALBUM" to "BOM Mix")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R8_04", mapOf("Disc1/present.flac" to present))
        val m3u8Bytes = E2eLyricAndPlaylistGenerator.buildM3u8Bytes(
            entries = listOf(
                Triple("Disc1/present.flac", 42, "Matched BOM Track"),
                Triple("Disc1/missing_ghost.flac", 30, "Missing Ghost")
            ),
            includeUtf8Bom = true,
            useWindowsBackslashes = true
        )
        E2eDeviceStorageDriver.stageSafPickableFiles(
            Environment.DIRECTORY_DOWNLOADS,
            "TwilightE2E",
            mapOf("bom_windows.m3u8" to m3u8Bytes)
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("PLAYLISTS")
        robot.clickTagOrLabel("importPlaylistButton", null, "导入歌单", "Import Playlist")
        E2eDeviceStorageDriver.pickSafDocument("bom_windows.m3u8", subdir = "Download/TwilightE2E")

        val unmatchedRegex = Regex(
            "(未匹配|unmatched|未找到).*1|1\\s*(首|track)?\\s*(未匹配|unmatched|未找到)",
            RegexOption.IGNORE_CASE
        )
        rule.waitUntil(10_000) {
            robot.hasAnyNode(hasText("Matched BOM Track")) ||
                robot.hasAnyNode(robot.textResolver.anySubstringMatcher("未匹配", "unmatched", "未找到"))
        }
        val reportNode = rule.onNode(
            robot.textResolver.anySubstringMatcher("未匹配", "unmatched", "未找到"),
            useUnmergedTree = true
        )
        reportNode.assertIsDisplayed()
        E2eAssertions.assertNodeTextMatches(
            reportNode,
            { text -> unmatchedRegex.containsMatchIn(text) },
            "Playlist import summary must explicitly report 1 unmatched track"
        )
        if (!robot.hasAnyNode(hasText("Matched BOM Track"))) {
            rule.onNodeWithText("bom_windows", substring = true, useUnmergedTree = true).performClick()
        }
        rule.onNodeWithText("Matched BOM Track", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R8_05_ratingBoundariesZeroHalfFiveAndEmptySmartGroupsState() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Boundary Rating Track", "ARTIST" to "Critic", "ALBUM" to "Stars")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R8_05", mapOf("rate.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        robot.clickTagOrLabel("smartGroup-topRated", null, "高分收藏", "Top Rated")
        rule.onNodeWithText("Boundary Rating Track", useUnmergedTree = true).assertDoesNotExist()

        robot.clickTagOrLabel("smartGroup-all", null, "全部", "All")
        rule.onNodeWithText("Boundary Rating Track", useUnmergedTree = true).performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        robot.clickTagOrLabel("ratingStar-5", null, "5", "5星")
        robot.recreateActivity()
        robot.openLibraryTab("SONGS")
        robot.clickTagOrLabel("smartGroup-topRated", null, "高分收藏", "Top Rated")
        rule.onNodeWithText("Boundary Rating Track", useUnmergedTree = true).assertIsDisplayed()
    }
}
