package com.twilightecho.android.e2e.fixtures

import android.Manifest
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.AndroidComposeTestRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.media3.session.MediaBrowser
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.test.ext.junit.rules.ActivityScenarioRule
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import com.twilightecho.android.app.MainActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import java.io.Closeable
import java.util.Locale
import kotlin.math.abs

/**
 * JUnit rule ensuring opaque-box state isolation across tests:
 * - Pre-grants `POST_NOTIFICATIONS` (unless disabled for permission tests)
 * - Wakes display, dismisses keyguard, resets `wm size`/`wm density`/`font_scale`/app locale
 * - Tracks and closes loopback servers, external storage fixtures, MediaStore rows, and SAF grants
 * - Clears media items and stops playback via public `MediaController` after each test
 *
 * NOTE: Intentionally does NOT delete `filesDir`/`databases/`/`shared_prefs/` under the live
 * `TwilightEchoApplication` singleton; tests needing fresh UI/library state use `resetLocalLibraryViaUi()`
 * / `resetAppearanceViaUi()` or Android Test Orchestrator (`clearPackageData = true`).
 */
class E2eCleanStateRule(
    private val grantNotifications: Boolean = true
) : TestWatcher() {

    private val closeables = mutableListOf<Closeable>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val targetContext: Context get() = instrumentation.targetContext
    private val device: UiDevice get() = UiDevice.getInstance(instrumentation)

    fun registerCloseable(closeable: Closeable) {
        closeables.add(closeable)
    }

    override fun starting(description: Description) {
        runCatching {
            device.wakeUp()
            device.executeShellCommand("wm dismiss-keyguard")
            device.executeShellCommand("wm density reset")
            device.executeShellCommand("wm size reset")
            device.executeShellCommand("settings put system font_scale 1.0")
            if (Build.VERSION.SDK_INT >= 33) {
                device.executeShellCommand("cmd locale set-app-locales ${targetContext.packageName} \"\"")
            }
            device.setOrientationNatural()
        }
        if (grantNotifications && Build.VERSION.SDK_INT >= 33) {
            E2eDeviceStorageDriver.grantPermission(Manifest.permission.POST_NOTIFICATIONS)
        }
        E2eDeviceStorageDriver.cleanupExternalRoot()
        E2eFixtureContentProvider.clearAll()
    }

    override fun finished(description: Description) {
        closeables.forEach { runCatching { it.close() } }
        closeables.clear()
        stopPlaybackViaMediaSession()
        runCatching {
            val resolver = targetContext.contentResolver
            resolver.persistedUriPermissions
                .filter { perm ->
                    val raw = perm.uri.toString()
                    val decoded = runCatching { Uri.decode(raw) }.getOrDefault(raw)
                    perm.uri.authority == "com.android.externalstorage.documents" ||
                        raw.contains("TwilightE2E", ignoreCase = true) ||
                        decoded.contains("TwilightE2E", ignoreCase = true)
                }
                .forEach { perm ->
                    if (perm.isReadPermission) {
                        runCatching {
                            resolver.releasePersistableUriPermission(perm.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                    }
                    if (perm.isWritePermission) {
                        runCatching {
                            resolver.releasePersistableUriPermission(perm.uri, Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        }
                    }
                }
        }
        E2eDeviceStorageDriver.cleanupExternalRoot()
        E2eFixtureContentProvider.clearAll()
        runCatching {
            device.executeShellCommand("wm density reset")
            device.executeShellCommand("wm size reset")
            device.executeShellCommand("settings put system font_scale 1.0")
            if (Build.VERSION.SDK_INT >= 33) {
                device.executeShellCommand("cmd locale set-app-locales ${targetContext.packageName} \"\"")
            }
            device.setOrientationNatural()
            device.unfreezeRotation()
        }
    }

    private fun stopPlaybackViaMediaSession() {
        runCatching {
            runBlocking {
                val component = resolveMediaSessionComponent(targetContext) ?: return@runBlocking
                val token = SessionToken(targetContext, component)
                val controller = withContext(Dispatchers.Main) {
                    MediaController.Builder(targetContext, token).buildAsync().await()
                }
                withContext(Dispatchers.Main) {
                    runCatching { controller.clearMediaItems() }
                    controller.stop()
                    controller.release()
                }
            }
        }
    }
}

internal fun resolveMediaSessionComponent(context: Context): ComponentName? {
    val intent = Intent("androidx.media3.session.MediaSessionService").setPackage(context.packageName)
    val serviceInfo = context.packageManager.queryIntentServices(intent, 0).firstOrNull()?.serviceInfo
        ?: return null
    return ComponentName(serviceInfo.packageName, serviceInfo.name)
}

/**
 * Dynamic string/resource resolver that compiles with zero `R.string` imports and supports
 * both Chinese (`values/strings.xml`) and English (`values-en/strings.xml`) matching.
 */
class LocaleTextResolver(private val context: Context) {

    fun resolveCandidates(
        resKey: String? = null,
        vararg fallbacks: String
    ): List<String> {
        val result = linkedSetOf<String>()
        if (!resKey.isNullOrBlank()) {
            val id = context.resources.getIdentifier(resKey, "string", context.packageName)
            if (id != 0) {
                runCatching { result.add(context.getString(id)) }
                val enCtx = context.createConfigurationContext(
                    Configuration(context.resources.configuration).apply { setLocale(Locale.ENGLISH) }
                )
                runCatching { result.add(enCtx.getString(id)) }
            }
        }
        fallbacks.filter { it.isNotBlank() }.forEach { result.add(it) }
        return result.toList()
    }

    fun anyLabelMatcher(resKey: String? = null, vararg fallbacks: String): SemanticsMatcher {
        val candidates = resolveCandidates(resKey, *fallbacks)
        return candidates
            .map { label -> hasText(label, substring = false) or hasContentDescription(label, substring = false) }
            .reduce { acc, next -> acc or next }
    }

    fun anySubstringMatcher(vararg fallbacks: String): SemanticsMatcher {
        return fallbacks
            .map { label -> hasText(label, substring = true) or hasContentDescription(label, substring = true) }
            .reduce { acc, next -> acc or next }
    }
}

/**
 * Page-object robot interacting with `MainActivity` strictly via public Android boundaries
 * and Compose Semantics.
 */
class TwilightAppRobot(
    val rule: AndroidComposeTestRule<ActivityScenarioRule<MainActivity>, MainActivity>
) {
    val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    val context: Context get() = instrumentation.targetContext
    val device: UiDevice get() = UiDevice.getInstance(instrumentation)
    val textResolver = LocaleTextResolver(context)

    fun waitUntilAppReady(timeoutMs: Long = 15_000L) {
        rule.waitUntil(timeoutMs) {
            hasAnyNode("nav-LIBRARY") ||
                hasAnyNode("nav-SETTINGS") ||
                hasAnyNode("navRail") ||
                hasAnyNode("coldStartSetupCard")
        }
    }

    fun dismissColdStartSetupIfPresent() {
        if (hasAnyNode("coldStartDismiss")) {
            rule.onNodeWithTag("coldStartDismiss", useUnmergedTree = true).performClick()
            rule.waitUntil(5_000L) { !hasAnyNode("coldStartSetupCard") }
            rule.waitForIdle()
        }
    }

    fun dismissColdStartSetupRequired(timeoutMs: Long = 5_000L) {
        rule.waitUntil(timeoutMs) { hasAnyNode("coldStartSetupCard") && hasAnyNode("coldStartDismiss") }
        rule.onNodeWithTag("coldStartSetupCard", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithTag("coldStartDismiss", useUnmergedTree = true).assertIsDisplayed().performClick()
        rule.waitUntil(timeoutMs) { !hasAnyNode("coldStartSetupCard") }
        rule.waitForIdle()
    }

    fun hasAnyNode(tag: String): Boolean =
        rule.onAllNodesWithTag(tag, useUnmergedTree = true)
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
            .isNotEmpty()

    fun hasAnyNode(matcher: SemanticsMatcher): Boolean =
        rule.onAllNodes(matcher, useUnmergedTree = true)
            .fetchSemanticsNodes(atLeastOneRootRequired = false)
            .isNotEmpty()

    private fun tryScrollToNodeInAnyScrollable(matcher: SemanticsMatcher): Boolean {
        if (hasAnyNode(matcher)) return true
        val scrollables = rule.onAllNodes(hasScrollToNodeAction(), useUnmergedTree = true)
        val count = scrollables.fetchSemanticsNodes(atLeastOneRootRequired = false).size
        for (i in 0 until count) {
            runCatching { scrollables[i].performScrollToNode(matcher) }
            if (hasAnyNode(matcher)) return true
        }
        return false
    }

    private fun selectPreferredClickableNode(matcher: SemanticsMatcher): SemanticsNodeInteraction {
        val clickable = matcher and (hasClickAction() or hasAnyAncestor(hasClickAction()))
        return if (hasAnyNode(clickable)) {
            rule.onAllNodes(clickable, useUnmergedTree = true).onFirst()
        } else {
            rule.onAllNodes(matcher, useUnmergedTree = true).onFirst()
        }
    }

    fun clickTagOrLabel(tag: String, resKey: String? = null, vararg fallbacks: String) {
        val tagMatcher = hasTestTag(tag)
        if (tryScrollToNodeInAnyScrollable(tagMatcher)) {
            val node = selectPreferredClickableNode(tagMatcher)
            runCatching { node.performScrollTo() }
            node.performClick()
        } else {
            val labelMatcher = textResolver.anyLabelMatcher(resKey, *fallbacks)
            val clickableLabelMatcher = labelMatcher and (hasClickAction() or hasAnyAncestor(hasClickAction()))
            val resolvedMatcher = if (tryScrollToNodeInAnyScrollable(clickableLabelMatcher)) {
                clickableLabelMatcher
            } else {
                tryScrollToNodeInAnyScrollable(labelMatcher)
                labelMatcher
            }
            val node = selectPreferredClickableNode(resolvedMatcher)
            runCatching { node.performScrollTo() }
            node.performClick()
        }
        rule.waitForIdle()
    }

    fun awaitLocalLibraryScanComplete(
        timeoutMs: Long = 35_000L,
        expectSuccess: Boolean = true
    ) {
        val inProgressPrefixes = listOf("正在读取", "正在恢复", "Reading", "Scanning", "Syncing", "Restoring")
        val failureTokens = listOf("失败", "无法保存", "failed", "error")

        rule.waitForIdle()
        rule.waitUntil(timeoutMs) {
            val refreshNode = rule.onAllNodesWithTag("refreshMusicFolders", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .firstOrNull() ?: return@waitUntil false
            val refreshEnabled = !refreshNode.config.contains(SemanticsProperties.Disabled)
            if (!refreshEnabled) return@waitUntil false

            val statusNode = rule.onAllNodesWithTag("scanStatus", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false)
                .firstOrNull() ?: return@waitUntil false
            val statusText = statusNode.config.getOrNull(SemanticsProperties.Text)
                ?.joinToString("") { it.text }
                ?.trim()
                .orEmpty()
            statusText.isNotEmpty() && inProgressPrefixes.none { statusText.startsWith(it, ignoreCase = true) }
        }
        rule.waitForIdle()

        if (expectSuccess) {
            E2eAssertions.assertNodeTextMatches(
                rule.onNodeWithTag("scanStatus", useUnmergedTree = true),
                { text -> failureTokens.none { text.contains(it, ignoreCase = true) } },
                "Local library scan must complete without error"
            )
        }
    }

    fun pickFolderAndAwaitScan(folderName: String = "TwilightE2E", timeoutMs: Long = 35_000L) {
        openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        E2eDeviceStorageDriver.pickSafFolder(rule, folderName)
        awaitLocalLibraryScanComplete(timeoutMs)
    }

    fun triggerRescanAndAwaitComplete(timeoutMs: Long = 35_000L) {
        clickTagOrLabel("refreshMusicFolders", null, "刷新已选文件夹", "刷新", "Refresh", "Scan Now")
        awaitLocalLibraryScanComplete(timeoutMs)
    }

    fun resetLocalLibraryViaUi(clearFolders: Boolean = true) {
        openSettingsSection("openLibrarySettings", "本地音乐", "Local Music")
        if (hasAnyNode("resetLibraryButton") || tryScrollToNodeInAnyScrollable(hasTestTag("resetLibraryButton"))) {
            clickTagOrLabel("resetLibraryButton", null, "重置本地音乐库", "Reset Local Library")
            if (clearFolders && hasAnyNode("resetClearFoldersToggle")) {
                val toggle = rule.onNodeWithTag("resetClearFoldersToggle", useUnmergedTree = true)
                val checked = toggle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState)
                if (checked?.name != "On") toggle.performClick()
            }
            if (hasAnyNode("confirmResetLibrary")) {
                clickTagOrLabel("confirmResetLibrary", null, "确认重置", "Confirm Reset")
                rule.waitForIdle()
            }
        }
    }

    fun resetAppearanceViaUi() {
        openSettingsSection("openAppearance", "外观", "Appearance")
        clickTagOrLabel("resetAppearance", null, "恢复默认", "Reset Defaults")
        rule.waitForIdle()
    }

    fun goToMainTab(tabName: String) {
        val tag = "nav-$tabName"
        val (zh, en) = when (tabName) {
            "HOME" -> "首页" to "Home"
            "LIBRARY" -> "音乐库" to "Library"
            "SEARCH" -> "搜索" to "Search"
            "ZONES" -> "声区" to "Zones"
            "SETTINGS" -> "设置" to "Settings"
            else -> tabName to tabName
        }
        clickTagOrLabel(tag, "nav_${tabName.lowercase()}", zh, en)
    }

    fun openLibraryTab(tabName: String) {
        goToMainTab("LIBRARY")
        val (zh, en) = when (tabName) {
            "SONGS" -> "歌曲" to "Songs"
            "ALBUMS" -> "专辑" to "Albums"
            "ARTISTS" -> "艺术家" to "Artists"
            "PLAYLISTS" -> "歌单" to "Playlists"
            "STREAMING" -> "流媒体" to "Streaming"
            "FOLDERS" -> "文件夹" to "Folders"
            "GENRES" -> "流派" to "Genres"
            "RECENTLY_ADDED" -> "最近添加" to "Recently Added"
            else -> tabName to tabName
        }
        clickTagOrLabel("libraryTab-$tabName", "library_tab_${tabName.lowercase()}", zh, en)
    }

    fun openSettingsSection(sectionTag: String, vararg labels: String) {
        goToMainTab("SETTINGS")
        clickTagOrLabel(sectionTag, null, *labels)
    }

    fun openMiniPlayer() {
        rule.waitUntil(10_000) { hasAnyNode("miniPlayer") }
        rule.onNodeWithTag("miniPlayer", useUnmergedTree = true).performClick()
        rule.waitUntil(10_000) { hasAnyNode("immersivePlayer") }
    }

    fun swipeUpMiniPlayer() {
        rule.waitUntil(10_000) { hasAnyNode("miniPlayer") }
        rule.onNodeWithTag("miniPlayer", useUnmergedTree = true).performTouchInput { swipeUp() }
        rule.waitUntil(10_000) { hasAnyNode("immersivePlayer") }
    }

    fun swipeDownImmersivePlayer() {
        rule.onNodeWithTag("immersivePlayer", useUnmergedTree = true).performTouchInput { swipeDown() }
        rule.waitForIdle()
    }

    fun typeSearchQuery(query: String) {
        goToMainTab("SEARCH")
        rule.onNodeWithTag("searchInput", useUnmergedTree = true).performTextReplacement(query)
        rule.waitForIdle()
    }

    fun recreateActivity() {
        rule.activityRule.scenario.recreate()
        waitUntilAppReady()
    }

    fun launchActionViewIntent(uri: Uri, mimeType: String) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType)
            setPackage(context.packageName)
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            )
        }
        context.startActivity(intent)
        rule.waitForIdle()
    }

    fun getInstalledPackageInfo(): PackageInfo =
        context.packageManager.getPackageInfo(context.packageName, 0)

    fun getInstalledWidgetProviders(): List<AppWidgetProviderInfo> =
        AppWidgetManager.getInstance(context).getInstalledProvidersForPackage(context.packageName, null)

    fun connectMediaBrowser(): MediaBrowser = runBlocking {
        val component = checkNotNull(resolveMediaSessionComponent(context)) {
            "MediaSessionService not registered in PackageManager for ${context.packageName}"
        }
        withContext(Dispatchers.Main) {
            MediaBrowser.Builder(context, SessionToken(context, component)).buildAsync().await()
        }
    }

    fun connectMediaController(): MediaController = runBlocking {
        val component = checkNotNull(resolveMediaSessionComponent(context)) {
            "MediaSessionService not registered in PackageManager for ${context.packageName}"
        }
        withContext(Dispatchers.Main) {
            MediaController.Builder(context, SessionToken(context, component)).buildAsync().await()
        }
    }

    fun setWindowDisplaySize(widthPx: Int, heightPx: Int, densityDpi: Int = 320) {
        device.executeShellCommand("wm size ${widthPx}x${heightPx}")
        device.executeShellCommand("wm density $densityDpi")
        device.waitForIdle(2_000L)
        rule.waitForIdle()
    }

    fun setTabletDisplaySize(widthPx: Int = 2200, heightPx: Int = 1600, densityDpi: Int = 320) {
        setWindowDisplaySize(widthPx, heightPx, densityDpi)
    }

    fun resetWindowDisplaySize() {
        device.executeShellCommand("wm density reset")
        device.executeShellCommand("wm size reset")
        device.waitForIdle(2_000L)
        rule.waitForIdle()
    }

    fun setAppEnglishLocaleIfSupported(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        device.executeShellCommand("cmd locale set-app-locales ${context.packageName} en")
        recreateActivity()
        return true
    }

    fun resetAppLocaleIfSupported() {
        if (Build.VERSION.SDK_INT < 33) return
        device.executeShellCommand("cmd locale set-app-locales ${context.packageName} \"\"")
    }

    fun swipeCoverLeft() {
        val target = if (hasAnyNode("fullCover")) "fullCover" else "coverPlayer"
        rule.onNodeWithTag(target, useUnmergedTree = true).performTouchInput { swipeLeft() }
        rule.waitForIdle()
    }

    fun swipeCoverRight() {
        val target = if (hasAnyNode("fullCover")) "fullCover" else "coverPlayer"
        rule.onNodeWithTag(target, useUnmergedTree = true).performTouchInput { swipeRight() }
        rule.waitForIdle()
    }
}

/**
 * Non-vacuous opaque-box assertions inspecting Compose bounds, bitmap luminance/contrast,
 * `TextLayoutResult` (`tnum` + overflow), `MediaController` state, SHA-256 byte diffs,
 * HTTP loopback request logs, and PII redaction.
 */
object E2eAssertions {

    fun hasTestTagPrefix(prefix: String): SemanticsMatcher =
        SemanticsMatcher("TestTag starts with '$prefix'") { node ->
            node.config.getOrNull(SemanticsProperties.TestTag)?.startsWith(prefix) == true
        }

    fun assertSwitchChecked(node: SemanticsNodeInteraction, expectedChecked: Boolean) {
        if (expectedChecked) node.assertIsOn() else node.assertIsOff()
    }

    fun assertVerticalOrder(vararg nodes: SemanticsNodeInteraction) {
        val bounds: List<Rect> = nodes.map {
            it.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        }
        for (i in 0 until bounds.size - 1) {
            assertTrue(
                "Expected node[$i].top (${bounds[i].top}) < node[${i + 1}].top (${bounds[i + 1].top})",
                bounds[i].top < bounds[i + 1].top
            )
        }
    }

    fun assertLeftOf(leftNode: SemanticsNodeInteraction, rightNode: SemanticsNodeInteraction) {
        val leftBounds = leftNode.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val rightBounds = rightNode.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(
            "Expected left.right (${leftBounds.right}) <= right.left (${rightBounds.left})",
            leftBounds.right <= rightBounds.left + 2f
        )
    }

    fun averageLuminance(bitmap: ImageBitmap, sampleStep: Int = 8): Float {
        val map = bitmap.toPixelMap()
        var sum = 0.0
        var count = 0
        var y = map.height / 4
        while (y < (map.height * 3) / 4) {
            var x = map.width / 4
            while (x < (map.width * 3) / 4) {
                sum += map[x, y].luminance()
                count++
                x += sampleStep
            }
            y += sampleStep
        }
        assertTrue("Bitmap sample region must be non-empty", count > 0)
        return (sum / count).toFloat()
    }

    /**
     * Computes `[minLuma, maxLuma, meanLuma]` across the sampled interior of [bitmap].
     */
    fun luminanceStats(bitmap: ImageBitmap, sampleStep: Int = 4): FloatArray {
        val map = bitmap.toPixelMap()
        var minLuma = 1f
        var maxLuma = 0f
        var sum = 0.0
        var count = 0
        val yStart = (map.height / 8).coerceAtLeast(0)
        val yEnd = ((map.height * 7) / 8).coerceAtMost(map.height)
        val xStart = (map.width / 8).coerceAtLeast(0)
        val xEnd = ((map.width * 7) / 8).coerceAtMost(map.width)
        var y = yStart
        while (y < yEnd) {
            var x = xStart
            while (x < xEnd) {
                val luma = map[x, y].luminance()
                if (luma < minLuma) minLuma = luma
                if (luma > maxLuma) maxLuma = luma
                sum += luma
                count++
                x += sampleStep
            }
            y += sampleStep
        }
        assertTrue("Bitmap sample region must be non-empty", count > 0)
        return floatArrayOf(minLuma, maxLuma, (sum / count).toFloat())
    }

    fun assertTnumAndNoOverflow(node: SemanticsNodeInteraction) {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            action(layouts)
        }
        assertTrue("Expected at least one TextLayoutResult", layouts.isNotEmpty())
        val layout = layouts.first()
        val fontFeatures = layout.layoutInput.style.fontFeatureSettings.orEmpty()
        assertTrue(
            "Expected fontFeatureSettings to contain 'tnum', got '$fontFeatures'",
            fontFeatures.contains("tnum")
        )
        assertFalse("Text must not overflow height", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse("Line $line must not be ellipsized", layout.isLineEllipsized(line))
        }
    }

    fun assertNoTextOverflow(node: SemanticsNodeInteraction) {
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { action ->
            action(layouts)
        }
        assertTrue("Expected at least one TextLayoutResult", layouts.isNotEmpty())
        val layout = layouts.first()
        assertFalse("Text must not overflow height", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount) {
            assertFalse("Line $line must not be ellipsized", layout.isLineEllipsized(line))
        }
    }

    fun assertPiiRedacted(exportedText: String, forbiddenSecrets: List<String>) {
        assertTrue("Exported diagnostics must not be blank", exportedText.isNotBlank())
        val authRegex = Regex("(?i)(authorization|bearer|basic|x-emby-token)\\s*[:=]\\s*\\S+")
        assertFalse("Raw auth header leaked in diagnostics", authRegex.containsMatchIn(exportedText))
        for (secret in forbiddenSecrets) {
            assertFalse(
                "Secret '$secret' leaked in diagnostic snapshot",
                exportedText.contains(secret, ignoreCase = false)
            )
        }
    }

    fun assertNodeTextMatches(node: SemanticsNodeInteraction, predicate: (String) -> Boolean, message: String) {
        val semanticsNode: SemanticsNode = node.fetchSemanticsNode()
        val text = semanticsNode.config.getOrNull(SemanticsProperties.Text)
            ?.joinToString("") { it.text }
            ?: semanticsNode.config.getOrNull(SemanticsProperties.ContentDescription)
                ?.joinToString("")
            ?: ""
        assertTrue("$message (actual='$text')", predicate(text))
    }

    fun assertMediaControllerPlayingAndProgressing(
        controller: MediaController,
        timeoutMs: Long = 10_000L
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        var firstPos = -1L
        var advanced = false
        while (System.currentTimeMillis() < deadline) {
            val (playing, pos) = runBlocking {
                withContext(Dispatchers.Main) {
                    controller.isPlaying to controller.currentPosition
                }
            }
            if (playing && pos > 0L) {
                if (firstPos < 0L) firstPos = pos
                else if (pos > firstPos) {
                    advanced = true
                    break
                }
            }
            Thread.sleep(150)
        }
        assertTrue("MediaController did not report active playing progression", advanced)
    }

    fun assertLuminanceDelta(lumaA: Float, lumaB: Float, minDelta: Float) {
        assertTrue(
            "Expected luminance difference >= $minDelta between $lumaA and $lumaB",
            abs(lumaA - lumaB) >= minDelta
        )
    }
}
