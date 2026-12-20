package com.twilightecho.android.mediasession

import android.app.KeyguardManager
import android.content.*
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.*
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.twilightecho.android.coreclient.*
import com.twilightecho.android.playbackhost.AndroidPlaybackHost
import com.twilightecho.android.ui.components.DesktopLyricsView
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.*
import kotlin.math.abs
import kotlin.math.roundToInt

internal fun overlayLine(snapshot: CoreSnapshot?, elapsedMs: Long, prefs: LyricsPreferences): Pair<String, String?>? {
    val playback = snapshot?.playback?.takeIf { it.state == "playing" } ?: return null
    val lyrics = snapshot.currentLyrics?.takeIf { it.synced && it.trackId == snapshot.track?.id } ?: return null
    val time = (playback.position * 1000 + elapsedMs * playback.playbackRate).toLong()
    val line = lyrics.lines.getOrNull(lyrics.lines.lyricIndexAt(time, prefs.lyricOffsetMs)) ?: return null
    if (line.text.isBlank()) return null
    return line.text to line.translation?.takeIf { prefs.showTranslation && it.isNotBlank() }
}

/** Broadcasts can precede the keyguard state change. Use them to wake a check, never as cached visibility. */
internal class OverlayScreen(private val interactive: () -> Boolean, private val locked: () -> Boolean) {
    private val changes = Channel<Unit>(Channel.CONFLATED)

    fun changed() { changes.trySend(Unit) }

    suspend fun awaitUnlocked(hide: () -> Unit) {
        while (true) {
            val awake = interactive()
            if (awake && !locked()) return
            hide()
            // A missed broadcast must not stall lyrics. Keep the normal 100 ms ticker asleep under lock.
            withTimeoutOrNull(if (awake) 500L else 5000L) { changes.receive() }
        }
    }
}

/** Lives exactly as long as the media service. No activity or Compose tree is retained. */
internal class DesktopLyrics(private val context: Context, private val host: AndroidPlaybackHost, scope: CoroutineScope) {
    private val window = context.getSystemService(WindowManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    private val prefs = host.userPreferences
    private val screen = OverlayScreen({ power.isInteractive }, { keyguard.isKeyguardLocked })
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) hide()
            screen.changed()
        }
    }
    private var overlay: LyricsWindow? = null
    private val job: Job

    init {
        ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }, ContextCompat.RECEIVER_NOT_EXPORTED)
        val playback = host.phoneLibraryClient.snapshot.map { it to SystemClock.elapsedRealtime() }
        job = scope.launch {
            combine(ProcessLifecycleOwner.get().lifecycle.currentStateFlow, prefs.state, playback) {
                lifecycle, settings, clock ->
                if (!lifecycle.isAtLeast(Lifecycle.State.STARTED) && settings.desktopLyrics.enabled &&
                    clock.first?.playback?.state == "playing" && clock.first?.currentLyrics?.synced == true) clock to settings else null
            }.distinctUntilChanged().collectLatest { input ->
                if (input == null) { hide(); return@collectLatest }
                val (clock, settings) = input
                while (isActive) {
                    screen.awaitUnlocked(::hide)
                    val line = overlayLine(clock.first, SystemClock.elapsedRealtime() - clock.second, settings.lyrics)
                    if (line == null) hide()
                    else try {
                        if (!Settings.canDrawOverlays(context)) { disable(); return@collectLatest }
                        val view = overlay ?: LyricsWindow(context, window, ::update).also { overlay = it }
                        view.show(line, settings.desktopLyrics)
                    } catch (e: RuntimeException) {
                        if (e !is SecurityException && e !is WindowManager.BadTokenException && e !is WindowManager.InvalidDisplayException) throw e
                        // The display or window token can be temporarily unavailable during wake-up.
                        hide()
                        if (!Settings.canDrawOverlays(context)) { disable(); return@collectLatest }
                        delay(1000)
                        continue
                    }
                    delay(100)
                }
            }
        }
    }

    private fun update(edit: (DesktopLyricsPreferences) -> DesktopLyricsPreferences) =
        prefs.update { it.copy(desktopLyrics = edit(it.desktopLyrics)) }
    private fun disable() { hide(); update { it.copy(enabled = false) } }
    private fun hide() { overlay?.remove(); overlay = null }
    fun configurationChanged() { overlay?.reposition() }
    fun close() {
        job.cancel()
        context.unregisterReceiver(receiver)
        hide()
    }
}

private class LyricsWindow(
    val context: Context, val window: WindowManager,
    val update: ((DesktopLyricsPreferences) -> DesktopLyricsPreferences) -> Unit
) {
    private val metrics get() = context.resources.displayMetrics
    private val wide get() = context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
    private fun dp(value: Int) = (value * metrics.density).roundToInt()
    private val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.LEFT; title = "桌面歌词" }
    private fun tool(label: String, action: () -> Unit) = TextView(context).apply {
        text = label
        textSize = 15f
        minHeight = dp(48)
        gravity = Gravity.CENTER
        setTextColor(Color.WHITE)
        setShadowLayer(dp(4).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
        setPadding(dp(10), dp(2), dp(10), dp(2))
        setOnClickListener { action() }
    }
    private val tools = LinearLayout(context).apply {
        visibility = View.GONE
        gravity = Gravity.CENTER
        background = GradientDrawable().apply { setColor(0xcc212124.toInt()); cornerRadius = dp(24).toFloat() }
        addView(tool("锁定") { update { it.copy(locked = true) } })
        addView(tool("关闭") { update { it.copy(enabled = false) } })
    }
    private val root = DesktopLyricsView(context).apply { addView(tools) }
    private var currentLine: Pair<String, String?>? = null
    private var settings = DesktopLyricsPreferences()
    private var added = false
    private var dragging = false
    private val dismissTools = Runnable { tools.visibility = View.GONE; reposition() }
    private var rangeX = 0
    private var rangeY = 0

    init {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        root.setOnClickListener {
            root.removeCallbacks(dismissTools)
            if (tools.visibility == View.VISIBLE) tools.visibility = View.GONE else {
                tools.visibility = View.VISIBLE
                root.postDelayed(dismissTools, 3000)
            }
            reposition()
        }
        root.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = event.rawX; downY = event.rawY; startX = params.x; startY = params.y; dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.rawX - downX
                    val dy = event.rawY - downY
                    if (abs(dx) > slop || abs(dy) > slop) dragging = true
                    if (dragging) {
                        params.x = (startX + dx.roundToInt()).coerceIn(0, rangeX)
                        params.y = (startY + dy.roundToInt()).coerceIn(0, rangeY)
                        window.updateViewLayout(root, params)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (!dragging) root.performClick() else {
                        dragging = false
                        val position = OverlayPosition(params.x.toFloat() / rangeX.coerceAtLeast(1), params.y.toFloat() / rangeY.coerceAtLeast(1))
                        update { if (wide) it.copy(landscape = position) else it.copy(portrait = position) }
                    }
                }
                MotionEvent.ACTION_CANCEL -> { dragging = false; reposition() }
            }
            true
        }
    }

    fun show(line: Pair<String, String?>, prefs: DesktopLyricsPreferences) {
        if (added && prefs == settings && line == currentLine) return
        settings = prefs
        currentLine = line
        root.bind(line.first, line.second, prefs.style)
        if (prefs.locked) tools.visibility = View.GONE
        params.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            (if (prefs.locked) WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE else 0)
        params.alpha = if (prefs.locked && Build.VERSION.SDK_INT >= 31)
            context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch else 1f
        reposition()
        if (!added) { window.addView(root, params); added = true }
    }

    fun reposition() {
        if (dragging) return
        val width = metrics.widthPixels
        val height = metrics.heightPixels
        // A compact centered plate stays draggable. Side-aligned lines need a stable edge across verses.
        val widthMode = if (settings.style.alignment == DesktopLyricsAlignment.CENTER) View.MeasureSpec.AT_MOST
            else View.MeasureSpec.EXACTLY
        val maxWidth = minOf(width - dp(16), dp(620)) * settings.style.maxWidthPercent / 100
        root.measure(View.MeasureSpec.makeMeasureSpec(maxWidth.coerceAtLeast(1), widthMode),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.AT_MOST))
        params.width = root.measuredWidth
        rangeX = (width - params.width).coerceAtLeast(0)
        rangeY = (height - root.measuredHeight - dp(48)).coerceAtLeast(0)
        val pos = if (wide) settings.landscape else settings.portrait
        params.x = (rangeX * pos.x.coerceIn(0f, 1f)).roundToInt()
        params.y = (rangeY * pos.y.coerceIn(0f, 1f)).roundToInt()
        if (added) window.updateViewLayout(root, params)
    }

    fun remove() {
        root.removeCallbacks(dismissTools)
        if (added) { window.removeViewImmediate(root); added = false }
    }
}
