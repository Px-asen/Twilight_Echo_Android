package com.twilightecho.android.playbackhost

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import android.os.Process
import android.util.AtomicFile
import java.io.File
import java.time.Instant

private const val START_WINDOW_MS = 45_000L

internal data class LaunchAttempt(val started: Long, val pid: Int, val failures: Int) {
    fun nextFailures(exitTime: Long?, now: Long, legacy: Boolean): Int {
        if (failures >= 2) return 2 // Recovery was shown, but no launch was requested yet.
        if (exitTime != null) return if (exitTime - started in 0..START_WINDOW_MS) failures + 1 else 0
        // Older Android has no exit history for a native crash. Offer a choice, never reset automatically.
        return if (legacy && now - started in 0..START_WINDOW_MS) failures + 1 else 0
    }
}

// Never serialize exception messages, thread names, paths, account data or network responses.
internal fun crashFrames(error: Throwable): String = buildString {
    generateSequence(error) { it.cause }.take(5).forEach { cause ->
        appendLine(cause.javaClass.name)
        cause.stackTrace.take(32).forEach { frame ->
            appendLine("  at ${frame.className}.${frame.methodName}(${frame.fileName?.substringAfterLast('/')}:${frame.lineNumber})")
        }
    }
}.take(16000)

/** Initialized only in the main process, before constructing any playback components. */
object StartupRecovery {
    @Volatile var pending = false
        private set
    @Volatile var safeStart = false
        private set
    private lateinit var state: AtomicFile
    private lateinit var report: AtomicFile
    private lateinit var version: String
    @Volatile private var attempt = LaunchAttempt(0, 0, 0)

    fun install(context: Context, versionName: String) {
        version = versionName
        state = AtomicFile(File(context.noBackupFilesDir, "launch-attempt"))
        report = AtomicFile(File(context.noBackupFilesDir, "last-crash.txt"))
        val previous = runCatching {
            val (start, pid, failures) = state.readFully().decodeToString().split(' ')
            LaunchAttempt(start.toLong(), pid.toInt(), failures.toInt())
        }.getOrNull()
        val now = System.currentTimeMillis()
        val failures = if (previous == null) 0 else {
            val javaCrash = readReport()?.lineSequence()?.firstOrNull()?.split(' ')
                ?.takeIf { it.firstOrNull() == previous.started.toString() }?.getOrNull(1)?.toLongOrNull()
            val exitTime = javaCrash ?: previousExit(context, previous)
            previous.nextFailures(exitTime, now, Build.VERSION.SDK_INT < 30)
        }
        val delegate = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                runCatching { record(attempt.started, System.currentTimeMillis(), crashFrames(error)) }
            } finally {
                delegate?.uncaughtException(thread, error)
            }
        }
        begin(failures)
    }

    private fun previousExit(context: Context, previous: LaunchAttempt): Long? {
        if (Build.VERSION.SDK_INT < 30) return null
        val exit = runCatching {
            context.getSystemService(ActivityManager::class.java)
                .getHistoricalProcessExitReasons(context.packageName, previous.pid, 1).firstOrNull()
        }.getOrNull() ?: return null
        if (exit.processName != context.packageName || exit.timestamp < previous.started) return null
        val kind = when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
            ApplicationExitInfo.REASON_CRASH -> "JVM crash"
            ApplicationExitInfo.REASON_ANR -> "ANR"
            else -> return null
        }
        record(previous.started, exit.timestamp, "$kind (status=${exit.status})")
        return exit.timestamp
    }

    fun resume(safe: Boolean) {
        if (!pending) return
        safeStart = safe
        begin(1) // A failing retry must return to recovery on the next launch.
    }

    private fun begin(failures: Int) {
        attempt = LaunchAttempt(System.currentTimeMillis(), Process.myPid(), failures)
        state.store("${attempt.started} ${attempt.pid} $failures")
        pending = failures >= 2
    }

    private fun record(start: Long, time: Long, frames: String) {
        report.store("$start $time\nTwilight Echo $version · Android ${Build.VERSION.SDK_INT} · ${Build.SUPPORTED_ABIS.firstOrNull()}\n" +
            "${Instant.ofEpochMilli(time)} · ${time - start} ms after launch\n$frames")
    }

    private fun AtomicFile.store(text: String) {
        runCatching {
            val out = startWrite()
            try { out.write(text.encodeToByteArray()); finishWrite(out) }
            catch (error: Throwable) { failWrite(out); throw error }
        }
    }

    private fun readReport() = runCatching { report.readFully().decodeToString() }.getOrNull()
    fun lastReport() = readReport()?.substringAfter('\n')
}
