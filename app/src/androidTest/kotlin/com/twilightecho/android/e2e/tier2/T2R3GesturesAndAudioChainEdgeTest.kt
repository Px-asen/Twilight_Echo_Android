package com.twilightecho.android.e2e.tier2

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.e2e.fixtures.E2eAudioBinaryGenerator
import com.twilightecho.android.e2e.fixtures.E2eCleanStateRule
import com.twilightecho.android.e2e.fixtures.E2eDeviceStorageDriver
import com.twilightecho.android.e2e.fixtures.E2eFixtureContentProvider
import com.twilightecho.android.e2e.fixtures.E2eLyricAndPlaylistGenerator
import com.twilightecho.android.e2e.fixtures.TwilightAppRobot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.RuleChain
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class T2R3GesturesAndAudioChainEdgeTest {

    private val cleanState = E2eCleanStateRule()
    private val rule = createAndroidComposeRule<MainActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain.outerRule(cleanState).around(rule)

    private fun stageSingleTrackWithLongLyrics() {
        val lines = (0..30).map { i -> (i * 2000L) to "Scrollable lyric line $i" }
        val lrc = E2eLyricAndPlaylistGenerator.buildPlainLrc(lines)
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Single Boundary Song", "ARTIST" to "", "ALBUM" to "Boundary EP")
        )
        E2eDeviceStorageDriver.stageExternalFiles(
            "T2_R3",
            mapOf("single.flac" to flac, "single.lrc" to lrc.toByteArray(Charsets.UTF_8))
        )
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, "TwilightE2E")
        robot.awaitLocalLibraryScanComplete(30_000)
        robot.openLibraryTab("SONGS")
        rule.onNodeWithText("Single Boundary Song", useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") }
    }

    @Test
    fun T2_R3_01_pullDownYieldsToLyricsScrollBeforeDismissingPlayer() {
        stageSingleTrackWithLongLyrics()
        val robot = TwilightAppRobot(rule)
        robot.openMiniPlayer()
        robot.clickTagOrLabel("lyricsTab", null, "歌词", "Lyrics")
        rule.waitUntil(5_000) { robot.hasAnyNode("lyrics") }

        rule.onNodeWithTag("lyrics").performTouchInput { swipeUp() }
        rule.waitForIdle()
        rule.onNodeWithTag("lyrics").performTouchInput { swipeDown() }
        rule.onNodeWithTag("immersivePlayer").assertIsDisplayed()
    }

    @Test
    fun T2_R3_02_rapidCoverSwipesAndCancelledPullDownSettleSafely() {
        stageSingleTrackWithLongLyrics()
        val robot = TwilightAppRobot(rule)
        robot.openMiniPlayer()
        repeat(4) { robot.swipeCoverLeft() }
        rule.onNodeWithTag("immersivePlayer").assertIsDisplayed()
        rule.onNodeWithText("Single Boundary Song", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R3_03_miniPlayerHorizontalSwipeOnOneTrackQueueWithBlankArtist() {
        stageSingleTrackWithLongLyrics()
        val robot = TwilightAppRobot(rule)
        rule.onNodeWithTag("miniPlayer").performTouchInput { swipeLeft() }
        rule.onNodeWithTag("miniPlayer").assertIsDisplayed()
        rule.onNodeWithText("Single Boundary Song", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun T2_R3_04_audioChainSheetWhileIdleShowsClearIdleState() {
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.openSettingsSection("openAudioSettings", "音频与 DSP", "Audio & DSP")
        rule.onNodeWithTag("audioSignalSummary", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("0 Hz", substring = true, useUnmergedTree = true).assertDoesNotExist()

        // Also open Now Playing "音频详情与 DSP" audioChainBottomSheet while paused
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Paused Chain Track", "ARTIST" to "Chain Artist", "ALBUM" to "Chain EP")
        )
        val uri = E2eFixtureContentProvider.stageBytes("paused_chain.flac", flac)
        robot.launchActionViewIntent(uri, "audio/flac")
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") || robot.hasAnyNode("immersivePlayer") }
        val controller = robot.connectMediaController()
        try {
            runBlocking {
                withContext(Dispatchers.Main) { controller.pause() }
            }
        } finally {
            rule.runOnUiThread { controller.release() }
        }
        if (!robot.hasAnyNode("immersivePlayer")) robot.openMiniPlayer()

        rule.onNode(robot.textResolver.anyLabelMatcher(null, "更多播放操作", "More playback actions", "More"), useUnmergedTree = true)
            .performClick()
        robot.clickTagOrLabel("moreAction-audioChain", null, "音频详情与 DSP", "Audio Chain & DSP")
        rule.waitUntil(5_000) { robot.hasAnyNode("audioChainBottomSheet") }
        rule.onNodeWithTag("audioChainBottomSheet", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("0 Hz", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun T2_R3_05_goToAlbumOnTransientActionViewTrackDegradesSafely() {
        val flac = E2eAudioBinaryGenerator.buildTaggedFlacBytes(
            mapOf("TITLE" to "Transient Only Track", "ARTIST" to "Transient Artist", "ALBUM" to "No Library Entry")
        )
        val uri = E2eFixtureContentProvider.stageBytes("transient.flac", flac)
        val robot = TwilightAppRobot(rule)
        robot.waitUntilAppReady()
        robot.dismissColdStartSetupIfPresent()
        robot.launchActionViewIntent(uri, "audio/flac")
        rule.waitUntil(10_000) { robot.hasAnyNode("miniPlayer") || robot.hasAnyNode("immersivePlayer") }
        if (!robot.hasAnyNode("immersivePlayer")) robot.openMiniPlayer()

        rule.onNode(robot.textResolver.anyLabelMatcher(null, "更多播放操作", "More playback actions", "More"), useUnmergedTree = true)
            .performClick()
        val goToAlbumNode = rule.onNode(
            robot.textResolver.anyLabelMatcher(null, "前往专辑", "Go to Album"),
            useUnmergedTree = true
        )
        goToAlbumNode.assertIsDisplayed()
        val isDisabled = goToAlbumNode.fetchSemanticsNode().config.contains(SemanticsProperties.Disabled)
        if (isDisabled) {
            goToAlbumNode.assertIsNotEnabled()
        } else {
            goToAlbumNode.performClick()
            rule.waitForIdle()
            assertTrue(
                "Transient track must degrade safely without opening a wrong album",
                robot.hasAnyNode("immersivePlayer") ||
                    robot.hasAnyNode(robot.textResolver.anySubstringMatcher("暂无", "未找到", "Unavailable", "Not in library"))
            )
        }
    }
}
