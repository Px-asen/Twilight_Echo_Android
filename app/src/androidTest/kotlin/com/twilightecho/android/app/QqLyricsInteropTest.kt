package com.twilightecho.android.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.twilightecho.android.coreclient.CorePhase
import com.twilightecho.android.coreclient.CoreTypedCommand
import com.twilightecho.android.feature.player.PlayerViewModel
import com.twilightecho.android.playbackhost.AndroidPlaybackHost
import com.twilightecho.android.plugins.providerTrackView
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Opt-in live test on a disposable emulator. No audio playback or user login. */
@RunWith(AndroidJUnit4::class)
class QqLyricsInteropTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun queuedQqSongShowsTimedTranslation() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("qqLyricsFixture") == "true")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val host = AndroidPlaybackHost.getInstance(instrumentation.targetContext)
        val client = host.primaryCoreClient
        rule.waitUntil(15_000) { client.snapshot.value?.phase == CorePhase.READY }
        val track = providerTrackView("qq", buildJsonObject {
            put("id", "qq:003iQOlN1uiKVI"); put("providerSongId", "2635602")
            put("title", "Mr.'Broken Heart'"); put("artist", "松下優也")
            put("album", "U ~BEST of BEST~"); put("duration", 218)
        })
        lateinit var vm: PlayerViewModel
        rule.runOnUiThread { vm = ViewModelProvider(rule.activity, PlayerViewModel.Factory(host))[PlayerViewModel::class.java] }
        runBlocking {
            val qq = "com.twilightecho.provider.qqmusic"
            host.plugins.initialize()
            val entry = host.plugins.state.value.entries.single { it.id == qq }
            if (entry.installedVersion != entry.version) host.plugins.install(qq)
            host.plugins.setEnabled(qq, true)
            host.plugins.command(qq, "qqmusic.settings", buildJsonArray {
                addJsonObject { put("disclaimer", "qqmusic-v1") }
            })
            assertTrue(client.executeCommand(CoreTypedCommand.ReplaceQueue(
                revision = client.snapshot.value?.queue?.revision ?: 0L, tracks = listOf(track), play = false
            )).isSuccess)
        }
        rule.waitUntil(45_000) {
            val lyrics = vm.uiState.value.currentLyrics
            lyrics?.trackId == track.id && lyrics.lines.any { it.timeMs == 53300L && !it.translation.isNullOrBlank() }
        }
        val lyrics = requireNotNull(vm.uiState.value.currentLyrics)
        val index = lyrics.lines.indexOfLast { it.timeMs <= 58000L }
        val translated = requireNotNull(lyrics.lines[index].translation)
        assertTrue(translated.any { it in '\u4e00'..'\u9fff' })
        assertFalse(lyrics.lines.any { it.translation == "//" })
        rule.runOnUiThread {
            vm.onSeekTo(58.0)
            vm.onSetImmersivePlayerOpen(true)
            vm.onToggleLyricsMode(true)
        }
        rule.waitUntil(10_000) {
            vm.uiState.value.activeLyricIndex == index &&
                rule.onAllNodesWithTag("lyric-line-$index").fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("lyric-line-$index").assertIsSelected()
        val line = rule.onNode(hasText(translated) and hasAnyAncestor(hasTestTag("lyric-line-$index")), useUnmergedTree = true)
        line.assertIsDisplayed()
        val toggle = rule.onNodeWithTag("lyricTranslationToggle")
        toggle.assertIsOn().performClick().assertIsOff()
        line.assertDoesNotExist()
        toggle.performClick().assertIsOn()
        rule.onNodeWithTag("lyric-line-$index").assertIsSelected()
        line.assertIsDisplayed()
        assertTrue(UiDevice.getInstance(instrumentation).takeScreenshot(File(instrumentation.targetContext.cacheDir, "qq-lyrics.png")))
    }
}
