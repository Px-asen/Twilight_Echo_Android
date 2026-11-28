package com.twilightecho.android.e2e.tier2

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
class T2R2IndexingLyricsPinyinEdgeTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    @Test
    fun T2_R2_01_revokedReadMediaAudioNeverTriggersBlockingModalDuringSafScan() {
        check(E2eDeviceStorageDriver.revokePermission(E2eDeviceStorageDriver.audioReadPermission())) {
            "Audio read permission must be denied before pure-SAF permissionless scan edge test"
        }
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Permissionless Track", "ARTIST" to "SAF Only", "ALBUM" to "Pure SAF")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R2_01", mapOf("saf.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Permissionless Track", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R2_02_corruptZeroByteFlacAndOversizedMalformedLrcHandledSafely() {
        val validFlac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Valid Sibling Track", "ARTIST" to "Resilient", "ALBUM" to "Malformed Test")
        )
        val oversizedLrc = E2eLyricAndPlaylistGenerator.buildOversizedMalformedLrc(600 * 1024)
        E2eDeviceStorageDriver.stageExternalFiles(
            "T2_R2_02",
            mapOf(
                "ZeroByte.flac" to ByteArray(0),
                "Valid.flac" to validFlac,
                "Valid.lrc" to oversizedLrc
            )
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Valid Sibling Track", useUnmergedTree = true).assertIsDisplayed()
        assertTrue("MainActivity remained responsive", robot.hasAnyNode("library"))
    }

    @Test
    fun T2_R2_03_deletedFileRemovedFromRoomAndFtsOnIncrementalRescan() {
        val flacA = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Keep Me Track", "ARTIST" to "Survivor", "ALBUM" to "Pruning")
        )
        val flacB = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Delete Me Track", "ARTIST" to "Removed", "ALBUM" to "Pruning")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R2_03", mapOf("keep.flac" to flacA, "gone.flac" to flacB))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        E2eDeviceStorageDriver.deleteExternalFile("T2_R2_03/gone.flac")
        robot.triggerRescanAndAwaitComplete(30_000)

        robot.typeSearchQuery("Delete Me Track")
        rule.onNodeWithText("Delete Me Track", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun T2_R2_04_polyphonicCjkAndPunctuationFtsQueriesDoNotCrash() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "重庆音乐", "ARTIST" to "林海", "ALBUM" to "Acoustic Cities")
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R2_04", mapOf("poly.flac" to flac))

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.typeSearchQuery("chongqingyinyue")
        rule.waitUntil(5_000) { robot.hasAnyNode(androidx.compose.ui.test.hasText("重庆音乐")) }
        rule.onNodeWithText("重庆音乐", useUnmergedTree = true).assertIsDisplayed()

        // Malformed FTS punctuation queries must not throw SQLiteException
        for (edgeQuery in listOf("...", "   ", "\"*():", "OR AND NOT")) {
            robot.typeSearchQuery(edgeQuery)
            rule.onNodeWithTag("searchInput", useUnmergedTree = true).assertIsDisplayed()
        }
    }

    @Test
    fun T2_R2_05_bothSiblingLrcAndEmbeddedUsltResolveWithoutDuplication() {
        val siblingLrc = E2eLyricAndPlaylistGenerator.buildPlainLrc(
            listOf(0L to "Sibling LRC Wins Line", 3000L to "Sibling Second Line")
        )
        val mp3 = E2eAudioBinaryGenerator.buildTaggedMp3Bytes(
            E2eAudioBinaryGenerator.Id3TagSpec(
                title = "Dual Lyrics Track",
                artist = "Dual",
                album = "Precedence",
                usltLyrics = "[00:00.00]Embedded USLT Line"
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles(
            "T2_R2_05",
            mapOf("dual.mp3" to mp3, "dual.lrc" to siblingLrc.toByteArray(Charsets.UTF_8))
        )

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Dual Lyrics Track", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        rule.onNodeWithText("Sibling LRC Wins Line", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Embedded USLT Line", useUnmergedTree = true).assertDoesNotExist()
    }
}
