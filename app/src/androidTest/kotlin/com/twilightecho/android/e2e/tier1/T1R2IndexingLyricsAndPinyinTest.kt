package com.twilightecho.android.e2e.tier1

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.E2eLyricAndPlaylistGenerator
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T1R2IndexingLyricsAndPinyinTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T1_R2_01_pureSafPermissionlessScanPersistsIntoRoomAcrossRecreate() {
        check(E2eDeviceStorageDriver.revokePermission(E2eDeviceStorageDriver.audioReadPermission())) {
            "Audio read permission must be denied before pure-SAF permissionless scan test"
        }
        val files = mapOf(
            "RoomPersist.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Room Persisted Song", "ARTIST" to "Room Artist", "ALBUM" to "Room Vault")
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles("R2_01", files)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Room Persisted Song", useUnmergedTree = true).assertIsDisplayed()

        robot.recreateActivity()
        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Room Persisted Song", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R2_02_incrementalScanSkipsUnchangedAndUpdatesModifiedFile() {
        val trackA = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Unchanged Track", "ARTIST" to "Static Band", "ALBUM" to "Incremental")
        )
        val trackB = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Before Modification", "ARTIST" to "Dynamic Band", "ALBUM" to "Incremental")
        )
        E2eDeviceStorageDriver.stageExternalFiles("R2_02", mapOf("A.flac" to trackA, "B.flac" to trackB))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        // Modify B.flac size & mtime on disk and refresh
        val modifiedB = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "After Modification", "ARTIST" to "Dynamic Band", "ALBUM" to "Incremental", "COMMENT" to "Updated payload padding")
        )
        E2eDeviceStorageDriver.stageExternalFiles("R2_02", mapOf("B.flac" to modifiedB))
        robot.triggerRescanAndAwaitComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Unchanged Track", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("After Modification", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R2_03_optionalMediaStoreFastIndexDiscoversNewTrackWithoutSaf() {
        E2eDeviceStorageDriver.grantPermission(E2eDeviceStorageDriver.audioReadPermission())
        val wavBytes = E2eAudioBinaryGenerator.buildPcmWavBytes(
            durationSec = 3.0,
            infoTags = mapOf("INAM" to "MediaStore Fast Track", "IART" to "Fast Indexer")
        )
        E2eDeviceStorageDriver.insertMediaStoreTrack("FastTrack_${System.nanoTime()}.wav", wavBytes)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        robot.clickTagOrLabel("mediaStoreFastIndexToggle", null, "MediaStore", "媒体库快速索引", "Fast Index")
        robot.clickTagOrLabel("refreshMusicFolders", null, "刷新", "Refresh", "立即扫描", "Scan Now")

        robot.openLibraryTab("SONGS")
        rule.waitUntil(15_000) {
            robot.hasAnyNode(robot.textResolver.anySubstringMatcher("MediaStore Fast Track", "FastTrack_"))
        }
        assertTrue(robot.hasAnyNode(robot.textResolver.anySubstringMatcher("MediaStore Fast Track", "FastTrack_")))
    }

    @Test
    fun T1_R2_04_siblingLrcEmbeddedUsltAndReplayGainExtracted() {
        val lrcText = E2eLyricAndPlaylistGenerator.loadE2eAssetText("lrc/plain_cn_en.lrc")
        val flacWithSiblingLrc = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Sibling Lyric Song", "ARTIST" to "Lyricist", "ALBUM" to "Lyric Lab")
        )
        val mp3WithUsltAndRg = E2eAudioBinaryGenerator.buildTaggedMp3Bytes(
            E2eAudioBinaryGenerator.Id3TagSpec(
                title = "Embedded USLT Song",
                artist = "Tag Artist",
                album = "Tag Lab",
                usltLyrics = "[00:00.00]Embedded USLT line one\n[00:02.00]Embedded USLT line two",
                txxxTags = mapOf("REPLAYGAIN_TRACK_GAIN" to "-5.50 dB")
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles(
            "R2_04",
            mapOf(
                "Sibling.flac" to flacWithSiblingLrc,
                "Sibling.lrc" to lrcText.toByteArray(Charsets.UTF_8),
                "Embedded.mp3" to mp3WithUsltAndRg
            )
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Sibling Lyric Song", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        rule.onNodeWithText("风把暮色带进窗沿", substring = true, useUnmergedTree = true).assertIsDisplayed()

        robot.swipeDownImmersivePlayer()
        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Embedded USLT Song", useUnmergedTree = true).performTouchInput { longClick() }
        robot.clickTagOrLabel("songAction-viewInfo", null, "查看标签详情", "View Tag Details")
        rule.waitUntil(5_000) { robot.hasAnyNode("trackInfoSheet") }
        rule.onNodeWithText("-5.5", substring = true, useUnmergedTree = true).assertIsDisplayed()

        robot.device.pressBack()
        rule.onNodeWithText("Embedded USLT Song", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        rule.waitUntil(5_000) { robot.hasAnyNode("lyrics") }
        rule.onNodeWithText("Embedded USLT line one", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R2_05_chinesePinyinFullSpellingAndInitialsFtsSearch() {
        val files = mapOf(
            "01_MuSe.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "暮色回响", "ARTIST" to "周杰伦", "ALBUM" to "Twilight Anthology")
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles("R2_05", files)

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        for (query in listOf("musehuixiang", "mshx", "zjl")) {
            robot.typeSearchQuery(query)
            rule.waitUntil(5_000) { robot.hasAnyNode(hasText("暮色回响")) }
            rule.onNodeWithText("暮色回响", useUnmergedTree = true).assertIsDisplayed()
        }

        robot.typeSearchQuery("beijingnonexistent")
        rule.onNodeWithText("暮色回响", useUnmergedTree = true).assertDoesNotExist()
    }
}
