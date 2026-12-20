package com.twilightecho.android.app

import android.app.KeyguardManager
import android.provider.Settings
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import com.twilightecho.android.coreclient.*
import com.twilightecho.android.feature.player.PlayerViewModel
import com.twilightecho.android.playbackhost.AndroidPlaybackHost
import com.twilightecho.android.plugins.CachedSong
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** Run only on an isolated test device with the overlay permission already granted. */
@RunWith(AndroidJUnit4::class)
class CachedLyricsPlaybackTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun leavingAfterForegroundPlaybackRepeatsShowsTheCurrentLine() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("isolatedLyricsTest") == "true")
        assumeTrue(Settings.canDrawOverlays(ctx))
        val device = UiDevice.getInstance(instrumentation)
        val host = AndroidPlaybackHost.getInstance(ctx)
        host.awaitStarted()
        host.selectPlaybackTarget(true).getOrThrow()
        val client = host.phoneLibraryClient
        val saved = host.userPreferences.state.value
        val mode = PlayMode.fromWireValue(client.snapshot.value?.playback?.playMode)
        val file = File.createTempFile("foreground-lyrics-", ".flac", ctx.cacheDir)
        val track = CoreTrackView("foreground-lyrics", title = "Golden Hour", source = file.absolutePath, duration = 42.0)
        try {
            instrumentation.context.assets.open("music/01-Golden-Hour.flac").use { input ->
                file.outputStream().use { input.copyTo(it) }
            }
            host.userPreferences.update { it.copy(desktopLyrics = DesktopLyricsPreferences(enabled = true), lyrics = LyricsPreferences()) }
            check(client.executeCommand(CoreTypedCommand.ReplaceQueue(tracks = listOf(track), play = false)).isSuccess)
            check(client.executeCommand(CoreTypedCommand.SetPlayMode(PlayMode.SINGLE)).isSuccess)
            client.importLrcLyrics(track.id, "[00:00.00]第一行\n[00:10.00]第二行\n[00:32.00]第三行", null).getOrThrow()
            check(host.requestFocusAndPlay(0.0).isSuccess)
            rule.waitUntil(10000) { client.snapshot.value?.playback?.state == "playing" }
            delay(60_000) // Stay in the foreground past the 42-second track boundary.
            val audio = host.nativeAudioEngine.getSnapshot()
            assertEquals("playing", audio.state)
            assertTrue("Unexpected position after repeat: ${audio.positionMs}", audio.positionMs in 10000L..31000L)
            assertFalse(device.hasObject(By.text("第二行")))
            device.pressHome()
            assertTrue("Current line missing after foreground dwell", device.wait(Until.hasObject(By.text("第二行")), 5000))
        } finally {
            host.userPreferences.update { saved }
            clearTestPlaybackQueue(client)
            client.executeCommand(CoreTypedCommand.SetPlayMode(mode))
            file.delete()
        }
    }

    @Test fun offlineQueuePlaysThroughNativeEngineAndShowsLyricsOnlyInBackground() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val ctx = instrumentation.targetContext
        assumeTrue(InstrumentationRegistry.getArguments().getString("isolatedLyricsTest") == "true")
        assumeTrue(Settings.canDrawOverlays(ctx))
        val device = UiDevice.getInstance(instrumentation)
        val host = AndroidPlaybackHost.getInstance(ctx)
        host.awaitStarted()
        host.selectPlaybackTarget(true).getOrThrow()
        val repo = host.plugins
        repo.initialize()
        val plugin = "com.twilightecho.provider.ncm"
        val initial = repo.state.value.installed.find { it.id == plugin }
        val saved = host.userPreferences.state.value
        val id = "provider://ncm/90123456789"
        val track = CoreTrackView(id, title = "Golden Hour", artist = "Paper Lantern", duration = 42.0)
        val fixture = File(ctx.cacheDir, "cached-lyrics-test.flac")
        val client = host.phoneLibraryClient
        try {
            if (initial == null) repo.install(plugin)
            repo.setEnabled(plugin, true)
            val playback = checkNotNull(repo.onlinePlayback(id, id, "lossless"))
            instrumentation.context.assets.open("music/01-Golden-Hour.flac").use { input ->
                fixture.outputStream().use { input.copyTo(it) }
            }
            val cache = repo.streamingCache
            assertNotNull(cache.commitFile(playback.key, id, null, fixture.length(), fixture))
            playback.describe(track)
            repo.setEnabled(plugin, false)
            assertThrows(java.io.IOException::class.java) { repo.openCachedSong(playback.key) }
            assertThrows(java.io.IOException::class.java) { repo.onlinePlayback(id, id, "lossless") }
            repo.setEnabled(plugin, true)
            assertNotEquals(playback.key, repo.onlinePlayback(id, id, "standard")?.key)
            host.userPreferences.update { it.copy(desktopLyrics = DesktopLyricsPreferences(enabled = true), lyrics = LyricsPreferences()) }
            rule.runOnUiThread {
                ViewModelProvider(rule.activity, PlayerViewModel.Factory(host))[PlayerViewModel::class.java].onOfflineDownloadsOpen(true)
            }
            rule.onNodeWithTag("cachedMusic").performClick()
            rule.onNodeWithTag("cachedItems").performScrollToNode(hasText(track.title))
            rule.waitForIdle()
            assertTrue(device.takeScreenshot(File(ctx.cacheDir, "cached-list.png")))
            rule.onNode(hasText(track.title) and hasAnyAncestor(hasTestTag("cachedItems"))).performClick()
            rule.waitUntil(20000) { client.snapshot.value?.track?.source == CachedSong.CACHE_SOURCE_PREFIX + playback.key &&
                client.snapshot.value?.playback?.state == "playing" }
            assertEquals("playing", host.nativeAudioEngine.getSnapshot().state)
            client.importLrcLyrics(id, "[00:00.00]把暮色留在窗边", "[00:00.00]Let the evening stay a little longer").getOrThrow()
            rule.waitUntil(10000) { client.snapshot.value?.currentLyrics?.lines?.firstOrNull()?.translation != null }
            assertFalse(device.hasObject(By.text("把暮色留在窗边")))
            device.pressHome()
            val line = device.wait(Until.findObject(By.text("把暮色留在窗边")), 10000)
            assertNotNull("Desktop overlay missing", line)
            assertTrue(device.hasObject(By.text("Let the evening stay a little longer")))
            assertTrue(device.takeScreenshot(File(ctx.cacheDir, "floating-lyrics.png")))
            val defaultHeight = line.visibleBounds.height()
            val style = DesktopLyricsStyle(font = DesktopLyricsFont.SERIF, fontSizeSp = 28, translationSizeSp = 17,
                textArgb = 0xFFFFDC82.toInt(), backgroundOpacityPercent = 0, maxWidthPercent = 90)
            host.userPreferences.update { it.copy(desktopLyrics = it.desktopLyrics.copy(style = style)) }
            rule.waitUntil(5000) { (device.findObject(By.text("把暮色留在窗边"))?.visibleBounds?.height() ?: 0) > defaultHeight }
            assertTrue(device.takeScreenshot(File(ctx.cacheDir, "floating-custom.png")))
            val point = device.findObject(By.text("把暮色留在窗边")).visibleCenter
            device.swipe(point.x, point.y, point.x, point.y - 240, 20)
            rule.waitUntil(5000) { host.userPreferences.state.value.desktopLyrics.portrait.y < OverlayPosition().y }
            val moved = device.findObject(By.text("把暮色留在窗边")).visibleCenter
            device.click(moved.x, moved.y)
            device.wait(Until.findObject(By.text("锁定")), 3000).click()
            rule.waitUntil(5000) { host.userPreferences.state.value.desktopLyrics.locked }
            assertEquals(style, host.userPreferences.state.value.desktopLyrics.style)
            // Non-touchable windows disappear from the accessibility tree. Swipe through to the launcher.
            device.waitForIdle()
            assertTrue(device.takeScreenshot(File(ctx.cacheDir, "floating-locked.png")))
            device.swipe(moved.x, moved.y, moved.x, 40, 12)
            assertTrue("Locked overlay blocked the app drawer", device.wait(Until.hasObject(By.res("com.android.launcher3", "apps_view")), 3000))
            device.pressHome()
            host.userPreferences.update { it.copy(desktopLyrics = it.desktopLyrics.copy(locked = false)) }
            assertTrue(device.wait(Until.hasObject(By.text("把暮色留在窗边")), 5000))
            ctx.startActivity(ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)!!
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            assertTrue(device.wait(Until.hasObject(By.pkg(ctx.packageName).depth(0)), 5000))
            assertTrue(device.wait(Until.gone(By.text("把暮色留在窗边")), 5000))
            device.pressHome()
            assertTrue(device.wait(Until.hasObject(By.text("把暮色留在窗边")), 5000))
            val beforeLock = host.userPreferences.state.value.desktopLyrics
            val keyguard = ctx.getSystemService(KeyguardManager::class.java)
            try {
                device.sleep()
                rule.waitUntil(5000) { !device.isScreenOn }
                delay(1200)
                device.wakeUp()
                if (keyguard.isKeyguardLocked) {
                    assertFalse(device.hasObject(By.text("把暮色留在窗边")))
                    device.executeShellCommand("wm dismiss-keyguard")
                }
                rule.waitUntil(5000) { !keyguard.isKeyguardLocked }
                assertEquals("playing", host.nativeAudioEngine.getSnapshot().state)
                assertTrue("Lyrics missing after unlock", device.wait(Until.hasObject(By.text("把暮色留在窗边")), 5000))
                assertEquals(beforeLock, host.userPreferences.state.value.desktopLyrics)
                assertTrue(device.takeScreenshot(File(ctx.cacheDir, "floating-restored.png")))
            } finally {
                device.wakeUp()
                device.executeShellCommand("wm dismiss-keyguard")
            }
            client.executeCommand(CoreTypedCommand.Pause)
            assertTrue(device.wait(Until.gone(By.text("把暮色留在窗边")), 5000))
        } finally {
            host.userPreferences.update { saved }
            clearTestPlaybackQueue(client)
            repo.streamingCache.removeSongs { it.trackKey == id }
            if (initial == null) repo.uninstall(plugin) else repo.setEnabled(plugin, initial.enabled)
            fixture.delete()
        }
    }
}
