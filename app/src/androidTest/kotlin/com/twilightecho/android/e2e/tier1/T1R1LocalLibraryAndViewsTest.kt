package com.twilightecho.android.e2e.tier1

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAssertions
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T1R1LocalLibraryAndViewsTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    private fun stageAndScanFolder(
        subdir: String,
        files: Map<String, ByteArray>,
        beforeScan: () -> Unit = {}
    ) {
        E2eDeviceStorageDriver.stageExternalFiles(subdir = subdir, files = files)
        beforeScan()
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, folderName = "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)
        robot.goToMainTab("LIBRARY")
    }

    @Test
    fun T1_R1_01_albumKeyGroupsByAlbumAndAlbumArtistSeparately() {
        val coverA = E2eAudioBinaryGenerator.buildTestCoverPng(0x1E3A8A, 0x93C5FD)
        val coverB = E2eAudioBinaryGenerator.buildTestCoverPng(0x7C2D12, 0xFDBA74)
        val files = mapOf(
            "A1.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Alpha One", "ARTIST" to "Artist A", "ALBUM" to "Greatest Hits", "ALBUMARTIST" to "Artist A", "TRACKNUMBER" to "1"),
                coverA
            ),
            "A2.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Alpha Two", "ARTIST" to "Artist A", "ALBUM" to "Greatest Hits", "ALBUMARTIST" to "Artist A", "TRACKNUMBER" to "2"),
                coverA
            ),
            "B1.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Beta One", "ARTIST" to "Artist B", "ALBUM" to "Greatest Hits", "ALBUMARTIST" to "Artist B", "TRACKNUMBER" to "1"),
                coverB
            ),
            "B2.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Beta Two", "ARTIST" to "Artist B", "ALBUM" to "Greatest Hits", "ALBUMARTIST" to "Artist B", "TRACKNUMBER" to "2"),
                coverB
            )
        )
        stageAndScanFolder("R1_01", files)

        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("ALBUMS")
        rule.waitUntil(10_000) {
            rule.onAllNodesWithText("Greatest Hits", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).size >= 2
        }
        rule.onAllNodesWithText("Greatest Hits", useUnmergedTree = true).assertCountEquals(2)
        rule.onNodeWithText("Artist A", substring = true, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Artist B", substring = true, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R1_02_multiDiscAlbumSortsByDiscAndTrackWithHeaders() {
        val files = mapOf(
            "D2T2.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Disc Two Track Two", "ARTIST" to "MultiArtist", "ALBUM" to "Double LP", "ALBUMARTIST" to "MultiArtist", "DISCNUMBER" to "2", "TRACKNUMBER" to "2")
            ),
            "D1T2.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Disc One Track Two", "ARTIST" to "MultiArtist", "ALBUM" to "Double LP", "ALBUMARTIST" to "MultiArtist", "DISCNUMBER" to "1", "TRACKNUMBER" to "2")
            ),
            "D2T1.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Disc Two Track One", "ARTIST" to "MultiArtist", "ALBUM" to "Double LP", "ALBUMARTIST" to "MultiArtist", "DISCNUMBER" to "2", "TRACKNUMBER" to "1")
            ),
            "D1T1.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Disc One Track One", "ARTIST" to "MultiArtist", "ALBUM" to "Double LP", "ALBUMARTIST" to "MultiArtist", "DISCNUMBER" to "1", "TRACKNUMBER" to "1")
            )
        )
        stageAndScanFolder("R1_02", files)

        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithTag("albumGrid").performScrollToNode(hasText("Double LP"))
        rule.onNodeWithText("Double LP").performClick()
        rule.waitUntil(10_000) { robot.hasAnyNode("collection") }

        E2eAssertions.assertVerticalOrder(
            rule.onNodeWithText("Disc 1", substring = true, useUnmergedTree = true),
            rule.onNodeWithText("Disc One Track One", useUnmergedTree = true),
            rule.onNodeWithText("Disc One Track Two", useUnmergedTree = true),
            rule.onNodeWithText("Disc 2", substring = true, useUnmergedTree = true),
            rule.onNodeWithText("Disc Two Track One", useUnmergedTree = true),
            rule.onNodeWithText("Disc Two Track Two", useUnmergedTree = true)
        )
    }

    @Test
    fun T1_R1_03_foldersTabFlatVsTreeToggleAndWholeFolderEnqueue() {
        val files = mapOf(
            "Rock/Live/LiveTrack.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Live Encore", "ARTIST" to "Stage Band", "ALBUM" to "Live Tape")
            ),
            "Jazz/Midnight.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Midnight Sax", "ARTIST" to "Blue Quartet", "ALBUM" to "Club Blue")
            )
        )
        stageAndScanFolder("R1_03", files)

        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("FOLDERS")
        rule.waitUntil(10_000) {
            robot.hasAnyNode(hasText("Live", substring = true)) && robot.hasAnyNode(hasText("Jazz", substring = true))
        }
        rule.onNodeWithText("Live", substring = true, useUnmergedTree = true).assertIsDisplayed()

        rule.onNodeWithTag("folderTreeToggle", useUnmergedTree = true).assertIsDisplayed().performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode(hasText("Rock", substring = true)) }
        rule.onNodeWithText("Rock", substring = true, useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode(hasText("Live", substring = true)) }
        rule.onNodeWithText("Live", substring = true, useUnmergedTree = true).performClick()

        robot.clickTagOrLabel("enqueueFolderButton", null, "播放文件夹", "Play Folder", "播放全部", "Play All")

        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") }
        robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) { robot.hasAnyNode("queueList") }
        rule.onNodeWithText("Live Encore", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R1_04_genresAndRecentlyAddedTabsGroupAndOrderCorrectly() {
        val files = mapOf(
            "OldPostRock.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Early Echo", "ARTIST" to "Mono Band", "ALBUM" to "Hymn", "GENRE" to "Post-Rock", "DATE" to "2018")
            ),
            "NewJazz.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Fresh Brass", "ARTIST" to "Miles Trio", "ALBUM" to "Neon Club", "GENRE" to "Jazz", "DATE" to "2025")
            )
        )
        stageAndScanFolder("R1_04", files) {
            E2eDeviceStorageDriver.executeShell(
                "touch -t 202401011200 \"${E2eDeviceStorageDriver.EXTERNAL_ROOT}/R1_04/OldPostRock.flac\""
            )
        }

        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("GENRES")
        rule.onNodeWithText("Post-Rock", substring = true, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("Jazz", substring = true, useUnmergedTree = true).assertIsDisplayed()

        robot.openLibraryTab("RECENTLY_ADDED")
        rule.waitUntil(10_000) {
            robot.hasAnyNode(hasText("Early Echo")) && robot.hasAnyNode(hasText("Fresh Brass"))
        }
        E2eAssertions.assertVerticalOrder(
            rule.onNodeWithText("Fresh Brass", useUnmergedTree = true),
            rule.onNodeWithText("Early Echo", useUnmergedTree = true)
        )
    }

    @Test
    fun T1_R1_05_unifiedSortModelByYearAndAscendingDescendingReversesOrder() {
        val files = mapOf(
            "Track2018.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Alpha 2018", "ARTIST" to "Zeta", "ALBUM" to "Archive", "DATE" to "2018", "TRACKNUMBER" to "2")
            ),
            "Track2025.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Beta 2025", "ARTIST" to "Alpha", "ALBUM" to "Modern", "DATE" to "2025", "TRACKNUMBER" to "1")
            )
        )
        stageAndScanFolder("R1_05", files)

        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("SONGS")
        robot.clickTagOrLabel("playlistSort-YEAR", null, "年份", "Year")
        val y2025 = rule.onNodeWithText("Beta 2025", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        val y2018 = rule.onNodeWithText("Alpha 2018", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top

        val sortDirTag = if (robot.hasAnyNode("playlistAscending")) "playlistAscending" else "playlistDescending"
        robot.clickTagOrLabel(sortDirTag, null, "升序", "降序", "Ascending", "Descending")

        val y2025After = rule.onNodeWithText("Beta 2025", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        val y2018After = rule.onNodeWithText("Alpha 2018", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot.top
        assertEquals("Toggling sort direction must invert relative vertical order", (y2025 < y2018), (y2025After > y2018After))
    }
}
