package com.twilightecho.android.e2e.tier2

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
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
class T2R1LocalLibraryEdgeTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    private fun stageAndScan(subdir: String, files: Map<String, ByteArray>) {
        E2eDeviceStorageDriver.stageExternalFiles(subdir, files)
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)
    }

    @Test
    fun T2_R1_01_blankAlbumMissingArtistAndNullDiscTrackFallbacks() {
        val wavBytes = E2eAudioBinaryGenerator.buildPcmWavBytes(durationSec = 2.0)
        stageAndScan("T2_R1_01", mapOf("Untagged.wav" to wavBytes))

        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("ALBUMS")
        rule.onNode(robot.textResolver.anySubstringMatcher("未知专辑", "Unknown Album"), useUnmergedTree = true)
            .assertIsDisplayed()
        rule.onNodeWithText("Disc null", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun T2_R1_02_deeplyNestedFoldersAndEmptyFolderDoNotCrash() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Deep Leaf Song", "ARTIST" to "Leaf", "ALBUM" to "Deep Tree")
        )
        E2eDeviceStorageDriver.stageExternalFiles(
            "T2_R1_02",
            mapOf("L1/L2/L3/L4/L5/L6/Leaf.flac" to flac)
        )
        E2eDeviceStorageDriver.executeShell("mkdir -p \"${E2eDeviceStorageDriver.EXTERNAL_ROOT}/T2_R1_02/EmptyDir\"")

        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)

        robot.openLibraryTab("FOLDERS")
        rule.onNodeWithText("EmptyDir", useUnmergedTree = true).assertDoesNotExist()
        rule.onNode(robot.textResolver.anySubstringMatcher("L6", "Leaf"), useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R1_03_singleDiscAlbumSuppressesRedundantDisc1Header() {
        val files = mapOf(
            "01.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Solo Disc One", "ARTIST" to "Mono", "ALBUM" to "Single Disc LP", "DISCNUMBER" to "1", "TRACKNUMBER" to "1")
            ),
            "02.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Solo Disc Two", "ARTIST" to "Mono", "ALBUM" to "Single Disc LP", "TRACKNUMBER" to "2")
            )
        )
        stageAndScan("T2_R1_03", files)

        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Single Disc LP", useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("collection") }
        rule.onNodeWithText("Disc 1", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("Solo Disc One", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R1_04_blankAndMixedCjkEmojiGenresGroupSafely() {
        val files = mapOf(
            "mixed.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Mixed Genre Track", "ARTIST" to "Tokyo", "ALBUM" to "Mix", "GENRE" to "J-Pop / 电子")
            ),
            "blank.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "No Genre Track", "ARTIST" to "Unknown", "ALBUM" to "Blank")
            )
        )
        stageAndScan("T2_R1_04", files)

        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("GENRES")
        rule.onNodeWithText("J-Pop / 电子", substring = true, useUnmergedTree = true).assertIsDisplayed()
        rule.onNode(robot.textResolver.anySubstringMatcher("未知流派", "Unknown Genre"), useUnmergedTree = true)
            .assertIsDisplayed()
    }

    @Test
    fun T2_R1_05_identicalTitleAlbumsWithDistinctAlbumArtistsRemainDistinctDuringSortChanges() {
        val files = mapOf(
            "DirX/1.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Echoes 1", "ARTIST" to "X", "ALBUM" to "Echoes", "ALBUMARTIST" to "Band X", "DATE" to "2020")
            ),
            "DirY/2.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Echoes 2", "ARTIST" to "Y", "ALBUM" to "Echoes", "ALBUMARTIST" to "Band Y", "DATE" to "2024")
            ),
            "DirCompA/3.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Echoes Comp", "ARTIST" to "VA1", "ALBUM" to "Echoes", "COMPILATION" to "1", "DATE" to "2022")
            ),
            "DirCompB/4.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Echoes FolderB", "ARTIST" to "Solo B", "ALBUM" to "Echoes", "DATE" to "2023")
            )
        )
        stageAndScan("T2_R1_05", files)

        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("ALBUMS")
        robot.clickTagOrLabel("playlistSort-YEAR", null, "年份", "Year")
        val matchesYear = rule.onAllNodesWithText("Echoes", useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("Identical album names with distinct albumArtists/folders must stay separated (>= 3, got ${matchesYear.size})", matchesYear.size >= 3)

        robot.clickTagOrLabel("playlistSort-TITLE", null, "标题", "名称", "Title", "Name")
        val matchesTitle = rule.onAllNodesWithText("Echoes", useUnmergedTree = true).fetchSemanticsNodes()
        assertTrue("Album separation must persist after switching sort to TITLE", matchesTitle.size >= 3)

        // Open first Echoes album card and verify tracks from distinct albums are not merged together
        rule.onAllNodesWithText("Echoes", useUnmergedTree = true)[0].performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("collection") }
        val hasBandX = robot.hasAnyNode(androidx.compose.ui.test.hasText("Echoes 1"))
        val hasBandY = robot.hasAnyNode(androidx.compose.ui.test.hasText("Echoes 2"))
        assertTrue("Opened Echoes album must isolate Band X vs Band Y tracks", !(hasBandX && hasBandY))
    }
}
