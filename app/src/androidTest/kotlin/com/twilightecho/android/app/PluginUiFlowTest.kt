package com.twilightecho.android.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.twilightecho.android.playbackhost.AndroidPlaybackHost
import com.twilightecho.android.plugins.QQ_PLUGIN_ID
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class PluginUiFlowTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @Test fun liveQqSongsFromHomeAndMainSearch() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val repository = AndroidPlaybackHost.getInstance(context).plugins
        runBlocking { repository.initialize() }
        // The disposable fixture must never change an existing account's settings.
        assumeTrue(repository.state.value.installed.none { it.id == QQ_PLUGIN_ID })
        runBlocking { repository.install(QQ_PLUGIN_ID) }
        try {
            runBlocking {
                repository.command(QQ_PLUGIN_ID, "qqmusic.settings", buildJsonArray {
                    addJsonObject { put("disclaimer", "qqmusic-v1") }
                })
            }
            fun waitFor(tag: String) = rule.waitUntil(30_000) {
                rule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
            }
            waitFor("nav-HOME")
            rule.onNodeWithTag("nav-HOME").performClick()
            if (repository.state.value.installed.count { it.enabled } > 1) {
                waitFor("home-source")
                rule.onNodeWithTag("home-source").performClick()
                rule.onNodeWithTag("home-provider-$QQ_PLUGIN_ID").performClick()
            }
            waitFor("provider-home-search")
            rule.onNodeWithTag("provider-home-search").performClick()
            waitFor("providerSearch")
            rule.onNodeWithTag("providerSearch").performTextReplacement("mope")
            rule.onNodeWithTag("providerSearch").performImeAction()
            val song = hasAnyAncestor(hasTestTag("providerResults")) and hasContentDescription("播放 ", substring = true)
            rule.waitUntil(40_000) {
                rule.onAllNodesWithTag("plugin-search-category-SONGS").fetchSemanticsNodes().isNotEmpty()
            }
            screenshot("qq-home-search.png")
            rule.onAllNodes(song).onFirst().assertIsDisplayed()
            rule.onNodeWithContentDescription("返回").performClick()
            rule.onNodeWithContentDescription("返回").performClick()
            rule.onNodeWithTag("nav-SEARCH").performClick()
            waitFor("search-source-$QQ_PLUGIN_ID")
            rule.onNodeWithTag("search-source-$QQ_PLUGIN_ID").performScrollTo().performClick()
            rule.onNodeWithTag("searchInput").performTextReplacement("晴天")
            rule.onNodeWithTag("searchInput").performImeAction()
            waitFor("provider-search-track-0")
            rule.onNodeWithTag("provider-search-track-0").assertIsDisplayed().assertTextContains("晴天", substring = true)
            screenshot("qq-main-search.png")
        } finally {
            runBlocking { repository.uninstall(QQ_PLUGIN_ID) }
        }
    }

    @Test fun homeAndStreamingLibraryOpenTheSharedAccountDirectly() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val repository = AndroidPlaybackHost.getInstance(instrumentation.targetContext).plugins
        runBlocking {
            repository.initialize()
            if (repository.state.value.entries.single { it.id == "com.twilightecho.provider.ncm" }.let { it.installedVersion != it.version })
                repository.install("com.twilightecho.provider.ncm")
            repository.setEnabled("com.twilightecho.provider.ncm", true)
        }
        rule.waitUntil(20_000) {
            rule.onAllNodes(hasTestTag("streaming-account") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithTag("streaming-account").performClick()
        rule.onNodeWithTag("providerLogin").assertIsDisplayed()
        rule.onNodeWithText("完成").performClick()
        rule.onNodeWithTag("streamingHome").assertIsDisplayed()
        rule.onNodeWithTag("streaming-open-library").performClick()
        rule.waitUntil(20_000) { rule.onAllNodesWithTag("streamingAccess").fetchSemanticsNodes().isNotEmpty() ||
            rule.onAllNodesWithTag("streamingLibrary").fetchSemanticsNodes().isNotEmpty() }
        screenshot("streaming-library-live-account.png")
        rule.onNodeWithText("歌曲", useUnmergedTree = true).performScrollTo().performClick()
        rule.onNodeWithTag("library").assertIsDisplayed()
    }
    @Test fun repositorySearchAndQrScreens() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val repository = AndroidPlaybackHost.getInstance(instrumentation.targetContext).plugins
        runBlocking {
            repository.initialize()
            if (repository.state.value.entries.single { it.id == "com.twilightecho.provider.ncm" }.let { it.installedVersion != it.version }) repository.install("com.twilightecho.provider.ncm")
            repository.setEnabled("com.twilightecho.provider.ncm", true)
            repository.refresh()
        }
        assertTrue(repository.state.value.entries.any { it.unsupportedReason != null })
        rule.onNodeWithTag("nav-SETTINGS").performClick()
        rule.onNodeWithText("插件与音源").performClick()
        rule.onNodeWithTag("pluginRepository").assertIsDisplayed()
        screenshot("plugin-repository.png")
        rule.onNodeWithTag("plugin-open-com.twilightecho.provider.ncm").performClick()
        rule.waitUntil(10_000) { rule.onAllNodesWithTag("providerSearch").fetchSemanticsNodes().size == 1 }
        rule.onNodeWithTag("plugin-search-category-SONGS").assertDoesNotExist()
        rule.onNodeWithTag("providerSearch").performTextInput("Twilight")
        rule.onNodeWithTag("plugin-search-category-SONGS").assertDoesNotExist()
        rule.onNodeWithTag("providerSearch").performImeAction()
        rule.waitUntil(30_000) { rule.onAllNodesWithText("搜索结果").fetchSemanticsNodes().isNotEmpty() }
        rule.waitUntil(30_000) { rule.onAllNodesWithTag("loadedTrackArtwork", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithTag("plugin-search-category-SONGS").assertIsDisplayed()
        screenshot("plugin-ncm-search.png")
        rule.onNodeWithTag("providerSearch").performTextReplacement("周杰伦")
        rule.onNodeWithTag("plugin-search-category-ARTISTS").performClick()
        val artistResult = hasAnyAncestor(hasTestTag("providerResults")) and hasText("周杰伦", substring = false)
        rule.waitUntil(30_000) { rule.onAllNodes(artistResult).fetchSemanticsNodes().isNotEmpty() }
        screenshot("plugin-ncm-artists.png")
        rule.onAllNodes(artistResult)[0].performClick()
        rule.onNodeWithTag("providerLogin").assertIsDisplayed()
        rule.onNodeWithText("完成").performClick()
        rule.onNodeWithTag("plugin-search-category-ARTISTS").assertIsSelected()
        rule.onNodeWithTag("providerSearch").performTextReplacement("范特西")
        rule.onNodeWithTag("plugin-search-category-ALBUMS").performClick()
        val albumResult = hasAnyAncestor(hasTestTag("providerResults")) and hasText("范特西", substring = false)
        rule.waitUntil(30_000) { rule.onAllNodes(albumResult).fetchSemanticsNodes().isNotEmpty() }
        screenshot("plugin-ncm-albums.png")
        rule.onAllNodes(albumResult)[0].performClick()
        rule.waitUntil(30_000) { rule.onAllNodesWithContentDescription("播放 ", substring = true).fetchSemanticsNodes().isNotEmpty() }
        rule.onNodeWithText("返回搜索结果").performClick()
        rule.onNodeWithTag("plugin-search-category-ALBUMS").assertIsSelected()
        rule.onNodeWithTag("providerSearch").performTextReplacement("")
        rule.onNodeWithTag("plugin-search-category-ALBUMS").assertDoesNotExist()
        rule.onNodeWithText("登录", substring = false).performClick()
        rule.onNodeWithText("获取二维码").performClick()
        rule.waitUntil(30_000) { rule.onAllNodesWithContentDescription("网易云登录二维码").fetchSemanticsNodes().isNotEmpty() }
        screenshot("plugin-ncm-login.png")
    }
    private fun screenshot(name: String) {
        rule.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val bitmap = rule.onRoot().captureToImage().asAndroidBitmap()
        File(instrumentation.targetContext.getExternalFilesDir(null), name).outputStream().use {
            check(bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it))
        }
    }
}
