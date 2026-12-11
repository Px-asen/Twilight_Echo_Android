package com.twilightecho.android.feature.player

import android.os.Build
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.twilightecho.android.coreclient.CoreLyricLine
import com.twilightecho.android.coreclient.CoreLyricWord
import com.twilightecho.android.coreclient.CoreLyricsView
import com.twilightecho.android.coreclient.CoreOperatingMode
import com.twilightecho.android.coreclient.LyricsPreferences
import com.twilightecho.android.ui.components.EmptyState
import com.twilightecho.android.ui.components.TwilightIcons
import com.twilightecho.android.ui.components.TwilightMotion
import com.twilightecho.android.ui.components.rememberMotionEnabled
import com.twilightecho.android.ui.components.tactilePress
import com.twilightecho.android.ui.theme.tnum
import kotlinx.coroutines.flow.first
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/** App-tuned values, not recovered Apple defaults. m=1, so the spring's natural frequency is √k. */
internal object LyricsMotionSpec {
    const val Stiffness = 110f
    /** Slightly under-damped: lines arrive with a ~2% settle, the soft landing of Apple Music's scroll. */
    const val WaveDamping = 0.8f
    /** Each row below the new line starts this much later, so the list unrolls like a wave. */
    const val StaggerMillis = 42L
    const val MaxStaggerRows = 7
    const val SettleSeconds = 1.1f
    const val FocusMillis = 320
    const val NeighborAlpha = 0.42f
    const val NearAlpha = 0.30f
    const val FarAlpha = 0.22f
    const val InactiveScale = 0.95f
    const val BlurPerLineDp = 0.9f
    const val MaxBlurDp = 4f
    /** Seconds of stillness on the lyrics page, while playing, before only the lyrics remain. */
    const val IdleImmersiveMillis = 5_000L
}

/** Unit step response of the wave spring, from 0 at rest to 1 when the row reaches its new place. */
internal fun lyricSpringStep(seconds: Float, stiffness: Float = LyricsMotionSpec.Stiffness,
    damping: Float = LyricsMotionSpec.WaveDamping): Float {
    if (seconds <= 0f) return 0f
    val omega = sqrt(stiffness)
    val damped = omega * sqrt(1f - damping * damping)
    val decay = exp(-damping * omega * seconds)
    return 1f - decay * (cos(damped * seconds) + damping * omega / damped * sin(damped * seconds))
}

/**
 * Apple Music-style cascade. The list moves to its new offset at once; every row is then drawn
 * back where it was and released on the spring with a per-row delay, so the lines above leave first,
 * the new line follows and the rows beneath trail behind it. Offsets are read only in graphicsLayer.
 */
@Stable
internal class LyricsWave {
    private class Shift(val distance: Float, val pivot: Int) { var startNanos = -1L }
    private val shifts = mutableStateListOf<Shift>()
    private var frameNanos by mutableLongStateOf(0L)

    fun push(distance: Float, pivot: Int) { if (abs(distance) >= 0.5f) shifts += Shift(distance, pivot) }

    fun delayNanos(index: Int, pivot: Int): Long =
        ((index - pivot).coerceIn(-1, LyricsMotionSpec.MaxStaggerRows) + 1) * LyricsMotionSpec.StaggerMillis * 1_000_000L

    /** Visual offset in px still to travel for [index]; zero when every wave has settled. */
    fun offset(index: Int): Float {
        if (shifts.isEmpty()) return 0f
        // Read the frame clock unconditionally: startNanos is not state, so a reader that skipped it on the
        // wave's first (unstarted) frame would never be told to move, and its row would wait at the old place.
        val now = frameNanos
        var sum = 0f
        for (shift in shifts) {
            val elapsed = if (shift.startNanos < 0) 0L else now - shift.startNanos - delayNanos(index, shift.pivot)
            sum += shift.distance * (1f - lyricSpringStep(elapsed / 1e9f))
        }
        return sum
    }

    /** A finite frame loop per burst; suspended without requesting frames while nothing moves. */
    suspend fun run() {
        val lifetime = (LyricsMotionSpec.SettleSeconds * 1e9).toLong() +
            (LyricsMotionSpec.MaxStaggerRows + 1) * LyricsMotionSpec.StaggerMillis * 1_000_000L
        while (true) {
            snapshotFlow { shifts.size }.first { it > 0 }
            while (shifts.isNotEmpty()) withFrameNanos { frame ->
                frameNanos = frame
                shifts.forEach { if (it.startNanos < 0) it.startNanos = frame }
                shifts.removeAll { frame - it.startNanos > lifetime }
            }
        }
    }

    fun clear() = shifts.clear()
}

internal data class LyricsSceneIdentity(
    val source: String,
    val trackId: String?,
    val lyrics: CoreLyricsView?
)

internal fun lyricsSceneIdentity(state: PlayerUiState): LyricsSceneIdentity = LyricsSceneIdentity(
    source = when (val mode = state.operatingMode) {
        CoreOperatingMode.StandaloneLocal -> "local"
        is CoreOperatingMode.RemoteDesktopCore -> mode.baseUrl
    },
    trackId = state.currentTrack?.id,
    lyrics = state.currentLyrics?.takeIf { it.trackId == state.currentTrack?.id }
)

internal data class LyricFocus(
    val alpha: Float,
    val scale: Float,
    val offsetDp: Float,
    val blurDp: Float
)

internal fun lyricFocus(index: Int, activeIndex: Int, synced: Boolean, following: Boolean,
    motionEnabled: Boolean, apiLevel: Int, blurStrengthDp: Float = LyricsMotionSpec.MaxBlurDp): LyricFocus {
    if (!synced) return LyricFocus(0.86f, 1f, 0f, 0f)
    val focused = activeIndex >= 0 && index == activeIndex
    val distance = if (activeIndex < 0) 1 else abs(index - activeIndex)
    return LyricFocus(
        alpha = when { focused -> 1f; distance <= 1 -> LyricsMotionSpec.NeighborAlpha
            distance <= 3 -> LyricsMotionSpec.NearAlpha; else -> LyricsMotionSpec.FarAlpha },
        scale = if (focused || !motionEnabled) 1f else LyricsMotionSpec.InactiveScale,
        offsetDp = 0f,
        // Depth of field: the further a line is from the one being sung, the softer it gets.
        blurDp = if (motionEnabled && following && apiLevel >= 31 && activeIndex >= 0 && !focused)
            minOf(distance * LyricsMotionSpec.BlurPerLineDp, LyricsMotionSpec.MaxBlurDp) *
                (blurStrengthDp / LyricsMotionSpec.MaxBlurDp) else 0f
    )
}

/** One owner for browse/follow transitions. No timers can take scroll ownership from a listener. */
@Stable
internal class LyricsFollowController(initialFollowing: Boolean = true) {
    var following by mutableStateOf(initialFollowing)
        private set
    var alignmentRequest by mutableIntStateOf(0)
        private set
    var lastAlignedIndex: Int = -1
        private set

    fun browse() { following = false }
    fun resume() { following = true; alignmentRequest++ }
    fun aligned(index: Int) { lastAlignedIndex = index }
    fun shouldSnap(target: Int, motionEnabled: Boolean, viewportIndex: Int? = null): Boolean =
        !motionEnabled || lastAlignedIndex < 0 || abs(target - lastAlignedIndex) > 3 ||
            (viewportIndex != null && abs(target - viewportIndex) > 3)

    companion object {
        val StateSaver = Saver<LyricsFollowController, Boolean>(
            save = { it.following }, restore = { LyricsFollowController(it) })
    }
}

@Stable
internal class LyricsViewportState(val list: LazyListState, val follow: LyricsFollowController) {
    val wave = LyricsWave()
}

/** Called above AnimatedVisibility/Crossfade, so closing the player does not discard browsing. */
@Composable
internal fun rememberLyricsViewportState(identity: LyricsSceneIdentity): LyricsViewportState = key(identity) {
    val list = rememberLazyListState()
    val follow = rememberSaveable(saver = LyricsFollowController.StateSaver) { LyricsFollowController() }
    remember(list, follow) { LyricsViewportState(list, follow) }
}

@Composable
internal fun rememberLyricsMotionEnabled(): Boolean = rememberMotionEnabled()

internal data class LyricWordRange(
    val startChar: Int,
    val endChar: Int,
    val startMs: Long,
    val endMs: Long
)

internal fun mapWordsToTextRanges(displayText: String, words: List<CoreLyricWord>): List<LyricWordRange> {
    if (displayText.isEmpty() || words.isEmpty()) return emptyList()
    val ranges = ArrayList<LyricWordRange>(words.size)
    var cursor = 0
    for (word in words) {
        val token = word.text
        val endMs = maxOf(word.endMs, word.startMs)
        if (token.isEmpty()) {
            ranges += LyricWordRange(cursor, cursor, word.startMs, endMs)
            continue
        }
        val exact = displayText.indexOf(token, startIndex = cursor)
        val (idx, matchLen) = when {
            exact >= 0 -> exact to token.length
            else -> {
                val ignoreCaseIdx = displayText.indexOf(token, startIndex = cursor, ignoreCase = true)
                if (ignoreCaseIdx >= 0) {
                    ignoreCaseIdx to token.length
                } else {
                    val trimmed = token.trim()
                    if (trimmed.isNotEmpty() && trimmed.length != token.length) {
                        val trimmedExact = displayText.indexOf(trimmed, startIndex = cursor)
                        if (trimmedExact >= 0) {
                            trimmedExact to trimmed.length
                        } else {
                            val trimmedIgnore = displayText.indexOf(trimmed, startIndex = cursor, ignoreCase = true)
                            if (trimmedIgnore >= 0) trimmedIgnore to trimmed.length else -1 to 0
                        }
                    } else {
                        -1 to 0
                    }
                }
            }
        }
        if (idx >= 0) {
            val endChar = (idx + matchLen).coerceAtMost(displayText.length)
            ranges += LyricWordRange(idx, endChar, word.startMs, endMs)
            cursor = endChar
        } else {
            ranges += LyricWordRange(cursor, cursor, word.startMs, endMs)
        }
    }
    return ranges
}

internal fun computeEffectiveLyricIndex(
    lines: List<CoreLyricLine>,
    positionMs: Long,
    offsetMs: Long
): Int {
    if (lines.isEmpty()) return -1
    val effectiveMs = positionMs + offsetMs
    var active = -1
    for (i in lines.indices) {
        if (lines[i].timeMs <= effectiveMs) {
            active = i
        } else {
            break
        }
    }
    return active
}

internal fun adjustLyricOffsetMs(currentMs: Long, deltaMs: Long): Long =
    (currentMs + deltaMs).coerceIn(-30_000L, 30_000L)

internal fun formatLyricOffsetLabel(offsetMs: Long): String =
    if (offsetMs == 0L) "0.0s" else String.format(Locale.US, "%+.1fs", offsetMs / 1000.0)

internal fun sanitizeRomanization(romanization: String?, showRomanization: Boolean): String? =
    romanization?.trim()?.takeIf { showRomanization && it.isNotEmpty() && !it.equals("null", ignoreCase = true) }

internal data class LyricDirectionalRun(
    val startChar: Int,
    val endChar: Int,
    val isRtl: Boolean
)

internal enum class LyricRunStatus {
    COMPLETED,
    ACTIVE,
    UPCOMING
}

internal data class WipeMaskStops(
    val stopStart: Float,
    val stopEnd: Float
)

internal fun splitDirectionalRuns(
    startChar: Int,
    endChar: Int,
    isCharRtl: (Int) -> Boolean
): List<LyricDirectionalRun> {
    if (endChar <= startChar) return emptyList()
    val runs = ArrayList<LyricDirectionalRun>(2)
    var runStart = startChar
    var currentRtl = isCharRtl(startChar)
    for (c in (startChar + 1) until endChar) {
        val rtl = isCharRtl(c)
        if (rtl != currentRtl) {
            runs += LyricDirectionalRun(runStart, c, currentRtl)
            runStart = c
            currentRtl = rtl
        }
    }
    runs += LyricDirectionalRun(runStart, endChar, currentRtl)
    return runs
}

internal fun classifyDirectionalRun(
    runStart: Int,
    runEnd: Int,
    charProgress: Float
): LyricRunStatus = when {
    charProgress >= runEnd.toFloat() -> LyricRunStatus.COMPLETED
    charProgress <= runStart.toFloat() -> LyricRunStatus.UPCOMING
    else -> LyricRunStatus.ACTIVE
}

internal fun computeWipeMaskStops(
    wipeX: Float,
    maskLeft: Float,
    maskRight: Float,
    featherPx: Float,
    isRtl: Boolean
): WipeMaskStops {
    if (!maskLeft.isFinite() || !maskRight.isFinite() || maskRight <= maskLeft) {
        return WipeMaskStops(0f, 0f)
    }
    val maskWidth = maskRight - maskLeft
    val safeFeather = featherPx.takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
    val safeWipeX = wipeX.takeIf { it.isFinite() } ?: if (isRtl) maskRight else maskLeft
    val fadeStart: Float
    val fadeEnd: Float
    if (isRtl) {
        fadeStart = (safeWipeX - 2f).coerceIn(maskLeft, maskRight)
        fadeEnd = (safeWipeX + safeFeather).coerceIn(fadeStart, maskRight)
    } else {
        fadeStart = (safeWipeX - safeFeather).coerceIn(maskLeft, maskRight)
        fadeEnd = (safeWipeX + 2f).coerceIn(fadeStart, maskRight)
    }
    val stopStart = ((fadeStart - maskLeft) / maskWidth).coerceIn(0f, 1f)
    val stopEnd = ((fadeEnd - maskLeft) / maskWidth).coerceIn(stopStart, 1f)
    return WipeMaskStops(stopStart, stopEnd)
}

internal fun computeWordHighlightCharProgress(
    ranges: List<LyricWordRange>,
    effectivePosMs: Long
): Float {
    if (ranges.isEmpty()) return 0f
    if (effectivePosMs < ranges.first().startMs) return 0f
    for (range in ranges) {
        if (effectivePosMs < range.startMs) {
            return range.startChar.toFloat()
        }
        if (effectivePosMs <= range.endMs) {
            val duration = (range.endMs - range.startMs).coerceAtLeast(1L)
            val fraction = if (range.endMs <= range.startMs) 1f
            else ((effectivePosMs - range.startMs).toFloat() / duration.toFloat()).coerceIn(0f, 1f)
            return range.startChar + (range.endChar - range.startChar) * fraction
        }
    }
    return ranges.last().endChar.toFloat()
}

/** Engine-free rendering; playback time and active line remain supplied by the existing presenter. */
@Composable
internal fun LyricsStage(
    lyrics: CoreLyricsView?,
    activeIndex: Int,
    viewport: LyricsViewportState,
    visible: Boolean,
    motionEnabled: Boolean,
    onSeek: (Double) -> Unit,
    onImport: (() -> Unit)?,
    onToggleTranslation: () -> Unit,
    modifier: Modifier = Modifier,
    preferences: LyricsPreferences = LyricsPreferences(),
    onPreferencesChange: (((LyricsPreferences) -> LyricsPreferences) -> Unit)? = null,
    positionSeconds: (() -> Double)? = null,
    activeIndexIncludesOffset: Boolean = false,
    showRomanizationControl: Boolean = true,
    viewportModifier: Modifier = Modifier
) {
    val lines = lyrics?.lines.orEmpty()
    if (lines.isEmpty()) {
        BoxWithConstraints(modifier.fillMaxSize()) {
            val viewportHeight = maxHeight
            Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                Box(Modifier.fillMaxWidth().heightIn(min = viewportHeight), contentAlignment = Alignment.Center) {
                    EmptyState("暂无歌词", if (onImport != null) "导入这首歌的 LRC 文件，逐行跟随音乐。" else "这首歌暂无可用歌词。",
                        actionLabel = if (onImport != null) "导入歌词" else null, onAction = { onImport?.invoke() })
                }
            }
        }
        return
    }
    var localRomanization by remember(preferences.showRomanization) { mutableStateOf(preferences.showRomanization) }
    var localOffsetMs by remember(preferences.lyricOffsetMs) { mutableLongStateOf(preferences.lyricOffsetMs) }
    val effectivePrefs = if (onPreferencesChange != null) preferences else preferences.copy(
        showRomanization = localRomanization,
        lyricOffsetMs = localOffsetMs
    )
    fun updatePrefs(edit: (LyricsPreferences) -> LyricsPreferences) {
        if (onPreferencesChange != null) onPreferencesChange(edit)
        else {
            val next = edit(effectivePrefs).normalized()
            localRomanization = next.showRomanization
            localOffsetMs = next.lyricOffsetMs
        }
    }
    val playerProgress = if (positionSeconds == null) LocalPlayerProgress.current else null
    val positionProvider: () -> Double = positionSeconds ?: { playerProgress!!.positionSeconds.value }
    val synced = lyrics?.synced == true
    val resolvedActiveIndex by remember(
        lines,
        synced,
        activeIndex,
        effectivePrefs.lyricOffsetMs,
        activeIndexIncludesOffset,
        positionProvider
    ) {
        derivedStateOf {
            if (!synced) {
                -1
            } else if (effectivePrefs.lyricOffsetMs == 0L || activeIndexIncludesOffset) {
                activeIndex
            } else {
                computeEffectiveLyricIndex(lines, (positionProvider() * 1000.0).toLong(), effectivePrefs.lyricOffsetMs)
            }
        }
    }
    val current = resolvedActiveIndex.takeIf { synced && it in lines.indices } ?: -1
    val list = viewport.list
    val follow = viewport.follow
    val density = LocalDensity.current
    val input = remember(follow) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y != 0f) follow.browse()
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(list, follow) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) follow.browse() }
    }
    Column(modifier.fillMaxSize()) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds().then(viewportModifier)) {
            // LazyList item offsets are relative to its content padding: offset=0 places the row here.
            val anchor = maxHeight / 3
            // Content padding follows viewport resizing by itself. Restarting this effect on each chrome/inset
            // animation frame would enqueue dozens of overlapping waves for a single line.
            LaunchedEffect(visible, current, synced, follow.following, follow.alignmentRequest,
                density.density, density.fontScale, motionEnabled, effectivePrefs) {
                if (!visible || !synced || !follow.following) return@LaunchedEffect
                snapshotFlow { list.layoutInfo.visibleItemsInfo.isNotEmpty() }.first { it }
                val target = current.coerceAtLeast(0)
                val item = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target }
                // A wrapped row can fill the stage, leaving its next row just outside measurement.
                // Its predecessor still supplies an exact next-row offset; keep that change springy.
                val predecessor = list.layoutInfo.visibleItemsInfo.firstOrNull { it.index == target - 1 }
                val distance = item?.offset?.toFloat() ?: predecessor?.let {
                    it.offset + it.size + with(density) { effectivePrefs.lineSpacingDp.dp.toPx() }
                }
                val nearestToAnchor = list.layoutInfo.visibleItemsInfo.minByOrNull { abs(it.offset) }?.index
                if (follow.shouldSnap(target, motionEnabled, nearestToAnchor)) {
                    viewport.wave.clear()
                    list.scrollToItem(target)
                } else if (distance != null) {
                    // Layout lands at once; the rows are drawn back and ride the staggered spring home.
                    viewport.wave.push(list.scrollBy(distance), target)
                } else {
                    list.animateScrollToItem(target)
                }
                follow.aligned(target)
            }
            LaunchedEffect(viewport.wave) { viewport.wave.run() }
            LazyColumn(modifier = Modifier.fillMaxSize().testTag("lyrics")
                .semantics { stateDescription = if (!synced) "非同步歌词" else if (follow.following) "自动跟随" else "手动浏览" }
                .nestedScroll(input)
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithCache {
                    val fade = Brush.verticalGradient(0f to Color.Transparent, 0.12f to Color.Black,
                        0.78f to Color.Black, 1f to Color.Transparent)
                    onDrawWithContent {
                        drawContent()
                        drawRect(fade, blendMode = BlendMode.DstIn)
                    }
                }, state = list,
                contentPadding = PaddingValues(top = anchor, bottom = maxHeight * 2 / 3),
                verticalArrangement = Arrangement.spacedBy(effectivePrefs.lineSpacingDp.dp)) {
                itemsIndexed(lines, key = { index, line -> "$index:${line.timeMs}" }) { index, line ->
                    LyricsLine(
                        line = line,
                        index = index,
                        activeIndex = current,
                        synced = synced,
                        following = follow.following,
                        motionEnabled = motionEnabled,
                        wave = viewport.wave,
                        preferences = effectivePrefs,
                        positionProvider = positionProvider
                    ) {
                        onSeek(((line.timeMs - effectivePrefs.lyricOffsetMs).coerceAtLeast(0L)) / 1000.0)
                    }
                }
            }
            androidx.compose.animation.AnimatedVisibility(
                visible = synced && !follow.following,
                modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 8.dp),
                enter = (if (motionEnabled) slideInVertically(tween(200, easing = TwilightMotion.EmphasizedDecelerate)) { it / 2 } else androidx.compose.animation.EnterTransition.None) +
                    TwilightMotion.pillPopEnter(motionEnabled),
                exit = (if (motionEnabled) slideOutVertically(tween(140, easing = TwilightMotion.EmphasizedAccelerate)) { it / 2 } else androidx.compose.animation.ExitTransition.None) +
                    TwilightMotion.pillPopExit(motionEnabled)
            ) {
                ResumeLyricsPill(follow::resume)
            }
        }
        LyricsControlsBar(
            preferences = effectivePrefs,
            onToggleTranslation = onToggleTranslation,
            showRomanizationControl = showRomanizationControl,
            onToggleRomanization = {
                updatePrefs { it.copy(showRomanization = !it.showRomanization) }
            },
            onAdjustOffset = { deltaMs ->
                updatePrefs { it.copy(lyricOffsetMs = adjustLyricOffsetMs(it.lyricOffsetMs, deltaMs)) }
            }
        )
    }
}

@Composable
private fun LyricsControlsBar(
    preferences: LyricsPreferences,
    onToggleTranslation: () -> Unit,
    showRomanizationControl: Boolean,
    onToggleRomanization: () -> Unit,
    onAdjustOffset: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val pillBg = colors.surfaceContainerHigh.copy(alpha = 0.72f)
    val borderColor = colors.onSurface.copy(alpha = 0.12f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(top = 6.dp, bottom = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        LyricsTogglePill(
            label = if (preferences.showTranslation) "译文 开" else "译文 关",
            checked = preferences.showTranslation,
            onToggle = onToggleTranslation,
            modifier = Modifier.testTag("lyricTranslationToggle").semantics { contentDescription = "译文" }
        )
        if (showRomanizationControl) {
            LyricsTogglePill(
                label = "罗马音",
                checked = preferences.showRomanization,
                onToggle = onToggleRomanization,
                modifier = Modifier.testTag("lyricRomanizationToggle")
            )
        }
        Row(
            modifier = Modifier
                .heightIn(min = 36.dp)
                .clip(CircleShape)
                .background(pillBg)
                .border(1.dp, borderColor, CircleShape)
                .padding(horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 36.dp, minHeight = 36.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onAdjustOffset(-500L) }
                    .semantics { contentDescription = "-0.5s" }
                    .testTag("lyricOffsetMinus")
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("-", style = MaterialTheme.typography.labelLarge, color = colors.onSurface, maxLines = 1)
            }
            Text(
                formatLyricOffsetLabel(preferences.lyricOffsetMs),
                style = MaterialTheme.typography.labelMedium.tnum,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier
                    .padding(horizontal = 6.dp)
                    .testTag("lyricOffsetValue")
            )
            Box(
                modifier = Modifier
                    .sizeIn(minWidth = 36.dp, minHeight = 36.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onAdjustOffset(500L) }
                    .semantics { contentDescription = "+0.5s" }
                    .testTag("lyricOffsetPlus")
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text("+", style = MaterialTheme.typography.labelLarge, color = colors.onSurface, maxLines = 1)
            }
        }
    }
}

@Composable
private fun LyricsTogglePill(
    label: String,
    checked: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(colors.surfaceContainerHigh.copy(alpha = 0.72f))
            .border(1.dp, if (checked) colors.primary.copy(alpha = 0.55f) else colors.onSurface.copy(alpha = 0.12f), CircleShape)
            .toggleable(value = checked, role = Role.Switch) { onToggle() }
            .padding(horizontal = 14.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium,
            color = if (checked) colors.onSurface else colors.onSurfaceVariant, maxLines = 1)
    }
}

/** Glass pill over the lyrics: raised neutral fill, hairline edge, accent icon. */
@Composable
private fun ResumeLyricsPill(onClick: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    Row(modifier.tactilePress(interaction, pressedScale = 0.94f)
        .heightIn(min = 48.dp).clip(CircleShape).background(colors.surfaceContainerHighest.copy(alpha = 0.9f))
        .border(1.dp, colors.onSurface.copy(alpha = 0.10f), CircleShape)
        .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
        .padding(start = 16.dp, end = 20.dp)
        .testTag("resumeLyrics"), verticalAlignment = Alignment.CenterVertically) {
        Icon(TwilightIcons.SignalWave, null, Modifier.size(18.dp), tint = colors.primary)
        Text("回到当前歌词", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
    }
}

@Composable
private fun LyricsLine(
    line: CoreLyricLine,
    index: Int,
    activeIndex: Int,
    synced: Boolean,
    following: Boolean,
    motionEnabled: Boolean,
    wave: LyricsWave,
    preferences: LyricsPreferences,
    positionProvider: () -> Double,
    onClick: () -> Unit
) {
    val focus = lyricFocus(index, activeIndex, synced, following, motionEnabled, Build.VERSION.SDK_INT, preferences.blurDp)
    // The new line grows in on a soft, slightly lively spring; the old one settles back.
    val scale = animateFloatAsState(focus.scale,
        if (motionEnabled) spring(dampingRatio = 0.72f, stiffness = 220f) else snap(), label = "lyricScale")
    val opacity = animateFloatAsState(focus.alpha,
        if (motionEnabled) tween(LyricsMotionSpec.FocusMillis) else snap(), label = "lyricAlpha")
    val blur = animateFloatAsState(focus.blurDp,
        if (motionEnabled) tween(LyricsMotionSpec.FocusMillis) else snap(), label = "lyricBlur")
    val density = LocalDensity.current
    val ink = MaterialTheme.colorScheme.onSurface
    val displayText = remember(line.text, line.words) {
        line.text.ifEmpty { line.words.joinToString("") { it.text } }
    }
    val hasWordTiming = synced && index == activeIndex && line.words.isNotEmpty() && displayText.isNotEmpty()
    val primaryStyle = TextStyle(
        fontSize = preferences.fontSizeSp.sp,
        lineHeight = (preferences.fontSizeSp * 4 / 3).sp,
        fontWeight = FontWeight(preferences.fontWeight),
        letterSpacing = (-0.6).sp
    )
    // Only the words take the tap, so the open stage beside them is free to toggle immersion.
    Column(Modifier.heightIn(min = 48.dp)
        .graphicsLayer {
            translationY = wave.offset(index)
            alpha = opacity.value
            scaleX = scale.value; scaleY = scale.value
            transformOrigin = TransformOrigin(0f, 0.5f)
        }
        .semantics(mergeDescendants = true) { selected = synced && index == activeIndex }
        .testTag("lyric-line-$index")
        .clip(RoundedCornerShape(14.dp))
        .then(if (synced) Modifier.clickable(onClick = onClick) else Modifier)
        .padding(start = 4.dp, end = 16.dp, top = 6.dp, bottom = 6.dp)
        .graphicsLayer {
            // Layer-only invalidation: animating depth must not recompose or remeasure the words.
            val radius = blur.value * density.density
            renderEffect = if (Build.VERSION.SDK_INT >= 31 && radius > 0f) BlurEffect(radius, radius, TileMode.Decal) else null
        }) {
        if (hasWordTiming) {
            val wordRanges = remember(displayText, line.words) { mapWordsToTextRanges(displayText, line.words) }
            val effectivePosMs = (positionProvider() * 1000.0).toLong() + preferences.lyricOffsetMs
            val targetRelMs = (effectivePosMs - line.timeMs).coerceAtLeast(0L).toFloat()
            val animatedRelMs by animateFloatAsState(
                targetValue = targetRelMs,
                animationSpec = if (motionEnabled) tween(durationMillis = 100, easing = LinearEasing) else snap(),
                label = "lyricWordWipe"
            )
            var layoutResult by remember(displayText, preferences.fontSizeSp, preferences.fontWeight) {
                mutableStateOf<TextLayoutResult?>(null)
            }
            Text(
                text = displayText,
                color = ink.copy(alpha = 0.42f),
                style = primaryStyle,
                onTextLayout = { layoutResult = it },
                modifier = Modifier.drawWithContent {
                    drawContent()
                    val layout = layoutResult ?: return@drawWithContent
                    val charProgress = computeWordHighlightCharProgress(wordRanges, line.timeMs + animatedRelMs.toLong())
                    if (charProgress <= 0f) return@drawWithContent
                    val featherPx = 18f * this.density
                    for (lineIdx in 0 until layout.lineCount) {
                        val lineStart = layout.getLineStart(lineIdx)
                        val lineEnd = layout.getLineEnd(lineIdx, visibleEnd = true).coerceAtMost(displayText.length)
                        if (charProgress <= lineStart.toFloat() || lineEnd <= lineStart) continue
                        val lineTop = layout.getLineTop(lineIdx)
                        val lineBottom = layout.getLineBottom(lineIdx)
                        if (charProgress >= lineEnd.toFloat()) {
                            clipRect(0f, lineTop, size.width, lineBottom) {
                                layout.multiParagraph.paint(drawContext.canvas, color = ink)
                            }
                            continue
                        }
                        val runs = splitDirectionalRuns(lineStart, lineEnd) { charIdx ->
                            layout.getBidiRunDirection(charIdx) == ResolvedTextDirection.Rtl
                        }
                        val singleRun = runs.size == 1
                        for (run in runs) {
                            val status = classifyDirectionalRun(run.startChar, run.endChar, charProgress)
                            if (status == LyricRunStatus.UPCOMING) continue
                            val (rawLeft, rawRight) = if (singleRun) {
                                layout.getLineLeft(lineIdx) to layout.getLineRight(lineIdx)
                            } else {
                                var left = Float.POSITIVE_INFINITY
                                var right = Float.NEGATIVE_INFINITY
                                for (c in run.startChar until run.endChar) {
                                    val box = layout.getBoundingBox(c)
                                    if (box.left < left) left = box.left
                                    if (box.right > right) right = box.right
                                }
                                if (!left.isFinite() || !right.isFinite()) 0f to 0f else left to right
                            }
                            val runLeft = rawLeft.coerceIn(0f, size.width)
                            val runRight = rawRight.coerceIn(runLeft, size.width)
                            if (runRight <= runLeft) continue
                            if (status == LyricRunStatus.COMPLETED) {
                                clipRect(runLeft, lineTop, runRight, lineBottom) {
                                    layout.multiParagraph.paint(drawContext.canvas, color = ink)
                                }
                            } else {
                                val floorChar = charProgress.toInt().coerceIn(run.startChar, (run.endChar - 1).coerceAtLeast(run.startChar))
                                val frac = (charProgress - floorChar).coerceIn(0f, 1f)
                                val box = layout.getBoundingBox(floorChar)
                                val wipeX = if (run.isRtl) {
                                    box.right - (box.right - box.left) * frac
                                } else {
                                    box.left + (box.right - box.left) * frac
                                }
                                if (run.isRtl && wipeX >= runRight) continue
                                if (!run.isRtl && wipeX <= runLeft) continue
                                val stops = computeWipeMaskStops(
                                    wipeX = wipeX,
                                    maskLeft = runLeft,
                                    maskRight = runRight,
                                    featherPx = featherPx,
                                    isRtl = run.isRtl
                                )
                                drawContext.canvas.saveLayer(Rect(runLeft, lineTop, runRight, lineBottom), Paint())
                                try {
                                    clipRect(runLeft, lineTop, runRight, lineBottom) {
                                        layout.multiParagraph.paint(drawContext.canvas, color = ink)
                                    }
                                    val brush = if (run.isRtl) {
                                        Brush.horizontalGradient(
                                            colorStops = arrayOf(
                                                0f to Color.Transparent,
                                                stops.stopStart to Color.Transparent,
                                                stops.stopEnd to Color.Black,
                                                1f to Color.Black
                                            ),
                                            startX = runLeft,
                                            endX = runRight
                                        )
                                    } else {
                                        Brush.horizontalGradient(
                                            colorStops = arrayOf(
                                                0f to Color.Black,
                                                stops.stopStart to Color.Black,
                                                stops.stopEnd to Color.Transparent,
                                                1f to Color.Transparent
                                            ),
                                            startX = runLeft,
                                            endX = runRight
                                        )
                                    }
                                    drawRect(
                                        brush = brush,
                                        topLeft = Offset(runLeft, lineTop),
                                        size = Size(runRight - runLeft, (lineBottom - lineTop).coerceAtLeast(0f)),
                                        blendMode = BlendMode.DstIn
                                    )
                                } finally {
                                    drawContext.canvas.restore()
                                }
                            }
                        }
                    }
                }
            )
        } else {
            // Neutral ink on every line; focus comes from opacity, size and depth of field.
            Text(displayText, color = ink, style = primaryStyle)
        }
        line.translation?.takeIf { preferences.showTranslation && it.isNotBlank() }?.let {
            Text(it, color = ink.copy(alpha = 0.62f), fontSize = preferences.translationSizeSp.sp, lineHeight = (preferences.translationSizeSp * 24 / 17).sp,
                fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 6.dp))
        }
        sanitizeRomanization(line.romanization, preferences.showRomanization)?.let { roma ->
            Text(
                text = roma,
                color = ink.copy(alpha = 0.56f),
                fontSize = (preferences.translationSizeSp * 0.92f).coerceAtLeast(13f).sp,
                lineHeight = ((preferences.translationSizeSp * 0.92f).coerceAtLeast(13f) * 24 / 17).sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}
