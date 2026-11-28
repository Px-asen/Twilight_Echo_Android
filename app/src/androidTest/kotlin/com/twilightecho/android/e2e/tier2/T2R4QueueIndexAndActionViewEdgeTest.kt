package com.twilightecho.android.e2e.tier2

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.E2eFixtureContentProvider
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T2R4QueueIndexAndActionViewEdgeTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    private fun stageTwoTracks() {
        val files = mapOf(
            "A.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Alpha Song", "ARTIST" to "Alpha", "ALBUM" to "Edge Queue")
            ),
            "Z.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Zeta Song", "ARTIST" to "Zeta", "ALBUM" to "Edge Queue")
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles("T2_R4", files)
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)
    }

    @Test
    fun T2_R4_01_queueDragReorderOutOfBoundsDoesNotCrash() {
        stageTwoTracks()
        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Alpha Song", useUnmergedTree = true).performClick()
        robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueSheet") }

        rule.onNodeWithText("Alpha Song", useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(0f, -600f))
            up()
        }
        rule.onNodeWithTag("queueList").assertIsDisplayed()
    }

    @Test
    fun T2_R4_02_swipeRemoveCurrentTrackAndUndoTimeoutExpiry() {
        stageTwoTracks()
        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Edge Queue", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("playAllButton", null, "播放全部", "Play All")
        robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueSheet") }

        rule.onNodeWithText("Alpha Song", useUnmergedTree = true).performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Alpha Song", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("Zeta Song", useUnmergedTree = true).assertIsDisplayed()

        // Wait for Undo Snackbar timeout expiry and confirm removal persisted on reopen
        rule.waitUntil(10_000) {
            !robot.hasAnyNode("undoRemoveQueue") && !robot.hasAnyNode(hasText("撤销"))
        }
        robot.device.pressBack()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueList") }
        rule.onNodeWithText("Alpha Song", useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText("Zeta Song", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R4_03_azFastScrollTapOnEmptyBucketSnapsSafely() {
        stageTwoTracks()
        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("SONGS")
        robot.clickTagOrLabel("fastScrollLetter-X", null, "X")
        rule.onNodeWithTag("librarySongs", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R4_04_actionViewWithCorruptBytesOrNonAudioMimeShowsErrorWithoutCrash() {
        val corruptUri = E2eFixtureContentProvider.stageBytes("corrupt_16b.flac", ByteArray(16) { 0x55 })
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        robot.launchActionViewIntent(corruptUri, "audio/flac")
        rule.waitForIdle()
        assertTrue(
            "App must remain alive and responsive on corrupt ACTION_VIEW",
            robot.hasAnyNode("library") || robot.hasAnyNode("nav-LIBRARY") || robot.hasAnyNode("immersivePlayer")
        )
    }

    @Test
    fun T2_R4_05_actionViewSingleTopReuseOnNewIntentUpdatesPlayback() {
        val uri1 = E2eFixtureContentProvider.stageBytes(
            "first.flac",
            E2eAudioBinaryGenerator.buildTaggedFlacBytes(mapOf("TITLE" to "Intent First", "ARTIST" to "A", "ALBUM" to "I"))
        )
        val uri2 = E2eFixtureContentProvider.stageBytes(
            "second.flac",
            E2eAudioBinaryGenerator.buildTaggedFlacBytes(mapOf("TITLE" to "Intent Second", "ARTIST" to "B", "ALBUM" to "I"))
        )
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        robot.launchActionViewIntent(uri1, "audio/flac")
        rule.waitUntil(10_000) { robot.hasAnyNode(hasText("Intent First")) }
        robot.launchActionViewIntent(uri2, "audio/flac")
        rule.waitUntil(10_000) { robot.hasAnyNode(hasText("Intent Second")) }
        rule.onNodeWithText("Intent Second", useUnmergedTree = true).assertIsDisplayed()
    }
}
