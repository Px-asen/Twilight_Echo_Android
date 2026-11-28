package com.twilightecho.android.e2e.tier1

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAssertions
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
class T1R3NowPlayingGesturesAndAudioChainTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    private fun stageTwoTracksAndStartFirst() {
        val lrc = E2eLyricAndPlaylistGenerator.loadE2eAssetText("lrc/plain_cn_en.lrc")
        val files = mapOf(
            "01.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Gesture Track One", "ARTIST" to "Gesture Artist", "ALBUM" to "Gesture Album", "TRACKNUMBER" to "1")
            ),
            "01.lrc" to lrc.toByteArray(Charsets.UTF_8),
            "02.flac" to E2eAudioBinaryGenerator.buildTaggedFlacBytes(
                mapOf("TITLE" to "Gesture Track Two", "ARTIST" to "Gesture Artist", "ALBUM" to "Gesture Album", "TRACKNUMBER" to "2")
            )
        )
        E2eDeviceStorageDriver.stageExternalFiles("R3", files)
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)
        robot.openLibraryTab("ALBUMS")
        rule.onNodeWithText("Gesture Album", useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("playAllButton", null, "播放全部", "Play All")
        rule.waitUntil(15_000) { robot.hasAnyNode("miniPlayer") }
    }

    @Test
    fun T1_R3_01_immersiveNowPlayingDampedPullDownDismissesToMiniPlayer() {
        stageTwoTracksAndStartFirst()
        val robot = TwilightAppRobot(rule)
        robot.openMiniPlayer()
        rule.onNodeWithTag("immersivePlayer").assertIsDisplayed()

        // Short pull-down snaps back open
        rule.onNodeWithTag("immersivePlayer").performTouchInput {
            down(center)
            moveBy(Offset(0f, 35f))
            up()
        }
        rule.onNodeWithTag("immersivePlayer").assertIsDisplayed()

        // Full pull-down dismisses to MiniPlayer
        rule.onNodeWithTag("immersivePlayer").performTouchInput { swipeDown() }
        rule.waitUntil(5_000) { !robot.hasAnyNode("immersivePlayer") && robot.hasAnyNode("miniPlayer") }
        rule.onNodeWithTag("miniPlayer").assertIsDisplayed()
    }

    @Test
    fun T1_R3_02_miniPlayerProgressBarSwipeUpExpandAndHorizontalTrackSwitch() {
        stageTwoTracksAndStartFirst()
        val robot = TwilightAppRobot(rule)
        val controller = robot.connectMediaController()
        try {
            E2eAssertions.assertMediaControllerPlayingAndProgressing(controller)
        } finally {
            rule.runOnUiThread { controller.release() }
        }

        val progressBar = rule.onNodeWithTag("miniPlayerProgress", useUnmergedTree = true)
        progressBar.assertIsDisplayed()
        assertTrue(
            "MiniPlayer 2.dp progress bar must have positive rendered height",
            progressBar.fetchSemanticsNode().boundsInRoot.height > 0f
        )

        rule.onNodeWithTag("miniPlayer").performTouchInput { swipeLeft() }
        rule.waitUntil(5_000) {
            robot.hasAnyNode(hasText("Gesture Track Two"))
        }

        rule.onNodeWithTag("miniPlayer").performTouchInput { swipeUp() }
        rule.waitUntil(5_000) { robot.hasAnyNode("immersivePlayer") }
        rule.onNodeWithTag("immersivePlayer").assertIsDisplayed()
    }

    @Test
    fun T1_R3_03_coverSwipeSwitchesTracksWhileTabAndEdgeSwitchLyrics() {
        stageTwoTracksAndStartFirst()
        val robot = TwilightAppRobot(rule)
        robot.openMiniPlayer()

        robot.swipeCoverLeft()
        rule.waitUntil(5_000) {
            robot.hasAnyNode(hasText("Gesture Track Two"))
        }
        assertTrue("Cover swipe should keep cover mode active", !robot.hasAnyNode("lyrics"))

        robot.swipeCoverRight()
        rule.waitUntil(5_000) {
            robot.hasAnyNode(hasText("Gesture Track One"))
        }

        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        rule.waitUntil(5_000) { robot.hasAnyNode("lyrics") }
        rule.onNodeWithTag("lyrics").performTouchInput { swipeRight() }
        rule.waitUntil(5_000) { robot.hasAnyNode("coverPlayer") }

        // Toggle coverSwipeSwitchesTrack OFF in Appearance settings and verify cover swipe no longer switches tracks
        robot.swipeDownImmersivePlayer()
        robot.openSettingsSection("openAppearance", "外观", "Appearance")
        robot.clickTagOrLabel("coverSwipeSwitchesTrackToggle", null, "滑动封面切歌", "Cover Swipe")
        robot.openMiniPlayer()
        robot.swipeCoverLeft()
        rule.waitForIdle()
        rule.onNodeWithText("Gesture Track One", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T1_R3_04_playbackNoteAndMoreOpenInPlaceAudioChainBottomSheet() {
        stageTwoTracksAndStartFirst()
        val robot = TwilightAppRobot(rule)
        robot.openMiniPlayer()

        rule.onNodeWithTag("playbackNote", useUnmergedTree = true).performClick()
        rule.waitUntil(5_000) {
            robot.hasAnyNode("audioChainBottomSheet") ||
                robot.hasAnyNode(robot.textResolver.anySubstringMatcher("音频详情与 DSP", "Audio Chain"))
        }
        rule.onNode(robot.textResolver.anySubstringMatcher("FLAC", "44.1"), useUnmergedTree = true).assertIsDisplayed()
        robot.clickTagOrLabel("speedOption-1.25x", null, "1.25x", "1.25×")
        robot.clickTagOrLabel("openFullDspRackLink", null, "32 段", "32-band", "完整 DSP", "Full DSP")
        rule.waitUntil(5_000) { robot.hasAnyNode("eq-response") || robot.hasAnyNode("settings-AUDIO") }
    }

    @Test
    fun T1_R3_05_moreMenuViewTagDetailsAndGoToAlbum() {
        stageTwoTracksAndStartFirst()
        val robot = TwilightAppRobot(rule)
        robot.openMiniPlayer()

        rule.onNode(robot.textResolver.anyLabelMatcher(null, "更多播放操作", "More playback actions", "More"), useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("moreAction-viewTags", null, "查看标签详情", "View Tag Details")
        rule.waitUntil(5_000) { robot.hasAnyNode("trackInfoSheet") }
        rule.onNodeWithText("Gesture Track One", useUnmergedTree = true).assertIsDisplayed()

        robot.device.pressBack()
        rule.onNode(robot.textResolver.anyLabelMatcher(null, "更多播放操作", "More playback actions", "More"), useUnmergedTree = true).performClick()
        robot.clickTagOrLabel("moreAction-goToAlbum", null, "前往专辑", "Go to Album")
        rule.waitUntil(5_000) { robot.hasAnyNode("collection") }
        rule.onNodeWithText("Gesture Album", useUnmergedTree = true).assertIsDisplayed()
    }
}
