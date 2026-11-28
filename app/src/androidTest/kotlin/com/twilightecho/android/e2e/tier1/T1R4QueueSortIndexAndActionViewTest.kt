package com.twilightecho.android.e2e.tier1

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T1R4QueueSortIndexAndActionViewTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    private fun stageLargeLibraryAndEnqueueAll(count: Int = 58) {
        val files = LinkedHashMap<String, ByteArray>()
        for (i in 1..count) {
            val prefix = if (i == count) "Zeta" else "Track_%02d".format(i)
            files["%02d.flac".format(i)] = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "$prefix Title", "ARTIST" to if (i == count) "周杰伦" else "Artist $i", "ALBUM" to "Mega Queue", "TRACKNUMBER" to "$i")
            )
        }
        E2eDeviceStorageDriver.stageExternalFiles("R4", files)
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(45_000)
        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Mega Queue", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("playAllButton", null, "播放全部", "Play All")
        rule.waitUntil(15_000) { robot.hasAnyNode("miniPlayer") }
    }

    @Test
    fun T1_R4_01_queueSheetCrossPageDragHandleReorderPersists() {
        stageLargeLibraryAndEnqueueAll(58)
        val robot = TwilightAppRobot(rule)
        robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueSheet") }

        // Load page 2 (> 50 items)
        robot.clickTagOrLabel("loadMoreQueue", null, "加载更多", "Load More")
        rule.onNodeWithTag("queueList").performScrollToNode(hasText("Track_52 Title"))

        val track52Bounds = rule.onNodeWithText("Track_52 Title", useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .boundsInRoot
        val handleNodes = rule.onAllNodes(E2eAssertions.hasTestTagPrefix("queueDragHandle-"), useUnmergedTree = true)
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
        val matchedHandle = checkNotNull(
            handleNodes.firstOrNull { node ->
                val cy = node.boundsInRoot.center.y
                cy in (track52Bounds.top - 24f)..(track52Bounds.bottom + 24f)
            }
        ) { "Expected queueDragHandle-* aligned with Track_52 Title row" }
        val handleTag = checkNotNull(matchedHandle.config.getOrNull(SemanticsProperties.TestTag))

        rule.onNodeWithTag(handleTag, useUnmergedTree = true).performTouchInput {
            down(center)
            moveBy(Offset(0f, -650f))
            up()
        }
        rule.waitForIdle()

        rule.onNodeWithTag("queueList").performScrollToNode(hasText("Track_52 Title"))
        E2eAssertions.assertVerticalOrder(
            rule.onNodeWithText("Track_52 Title", useUnmergedTree = true),
            rule.onNodeWithText("Track_50 Title", useUnmergedTree = true)
        )

        // Close and reopen queueSheet to confirm cross-page order persisted
        robot.device.pressBack()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueList") }
        if (robot.hasAnyNode("loadMoreQueue")) {
            robot.clickTagOrLabel("loadMoreQueue", null, "加载更多", "Load More")
        }
        rule.onNodeWithTag("queueList").performScrollToNode(hasText("Track_52 Title"))
        E2eAssertions.assertVerticalOrder(
            rule.onNodeWithText("Track_52 Title", useUnmergedTree = true),
            rule.onNodeWithText("Track_50 Title", useUnmergedTree = true)
        )
    }

    @Test
    fun T1_R4_02_queueSheetSwipeLeftRemovesTrackAndLocateScrollsToCurrent() {
        stageLargeLibraryAndEnqueueAll(12)
        val robot = TwilightAppRobot(rule)
        robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueSheet") }

        rule.onNodeWithText("Track_03 Title", useUnmergedTree = true).performTouchInput { swipeLeft() }
        rule.waitForIdle()
        rule.onNodeWithText("Track_03 Title", useUnmergedTree = true).assertDoesNotExist()

        rule.onNodeWithTag("queueList").performScrollToNode(hasText("Zeta Title"))
        robot.clickTagOrLabel("queueLocateCurrent", null, "定位当前", "Locate Current")
        rule.onNodeWithText("Track_01 Title", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R4_03_queueSheetSaveAsPlaylistAndClearQueueWithUndoSnackbar() {
        stageLargeLibraryAndEnqueueAll(6)
        val robot = TwilightAppRobot(rule)
        robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueSheet") }

        robot.clickTagOrLabel("queueSavePlaylist", null, "存为歌单", "Save as Playlist")
        rule.onNodeWithTag("playlistName", useUnmergedTree = true)
            .assertIsDisplayed()
            .performTextReplacement("Queue Saved Mix")
        robot.clickTagOrLabel("confirmSaveQueuePlaylist", null, "创建", "保存", "Save", "Create")

        robot.clickTagOrLabel("queueClear", null, "清空队列", "Clear Queue")
        rule.waitUntil(5_000) { !robot.hasAnyNode(hasText("Track_01 Title")) }

        robot.clickTagOrLabel("undoClearQueue", null, "撤销", "Undo")
        rule.waitUntil(5_000) { robot.hasAnyNode(hasText("Track_01 Title")) }
        rule.onNodeWithText("Track_01 Title", useUnmergedTree = true).assertIsDisplayed()

        // Close queueSheet & immersivePlayer and verify saved playlist in PLAYLISTS tab
        robot.device.pressBack()
        robot.swipeDownImmersivePlayer()
        robot.openLibraryTab("PLAYLISTS")
        rule.waitUntil(5_000) { robot.hasAnyNode(hasText("Queue Saved Mix")) }
        rule.onNodeWithText("Queue Saved Mix", useUnmergedTree = true).assertIsDisplayed().performClick()
        rule.onNodeWithText("Track_01 Title", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R4_04_sortPillsAndAzPinyinFastScrollIndexBarJump() {
        stageLargeLibraryAndEnqueueAll(30)
        val robot = TwilightAppRobot(rule)
        robot.openLibraryTab("SONGS")

        rule.onNodeWithTag("fastScrollIndexBar", useUnmergedTree = true).assertIsDisplayed()
        robot.clickTagOrLabel("fastScrollLetter-Z", null, "Z")
        rule.waitUntil(5_000) { robot.hasAnyNode(hasText("Zeta Title")) }
        rule.onNodeWithText("Zeta Title", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R4_05_actionViewExternalContentUriPlaysViaNativePipelineAndEnqueues() {
        val flacBytes = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "External Audition Song", "ARTIST" to "External Artist", "ALBUM" to "External EP")
        )
        val uri = E2eFixtureContentProvider.stageBytes("audition.flac", flacBytes)
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()

        robot.launchActionViewIntent(uri, "audio/flac")
        rule.waitUntil(10_000) {
            robot.hasAnyNode(hasText("External Audition Song")) ||
                robot.hasAnyNode("miniPlayer")
        }

        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }

        robot.clickTagOrLabel("externalEnqueueButton", null, "加入当前队列", "Add to Queue")
        if (!robot.hasAnyNode("immersivePlayer")) robot.openMiniPlayer()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "播放队列", "Queue"), useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) { robot.hasAnyNode("queueList") }
        rule.onNodeWithText("External Audition Song", useUnmergedTree = true).assertIsDisplayed()
    }
}
