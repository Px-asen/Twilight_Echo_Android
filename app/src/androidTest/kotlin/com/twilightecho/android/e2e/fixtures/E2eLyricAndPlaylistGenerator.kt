package com.twilightecho.android.e2e.fixtures

import androidx.test.platform.app.InstrumentationRegistry
import java.nio.charset.Charset

/**
 * Generates and loads LRC, word-by-word LRC, romanized LRC, CUE sheets (UTF-8 / GBK),
 * and M3U/M3U8/PLS playlists for opaque-box E2E tests.
 */
object E2eLyricAndPlaylistGenerator {

    fun loadE2eAssetText(relativeAssetPath: String): String =
        InstrumentationRegistry.getInstrumentation().context.assets
            .open("e2e/${relativeAssetPath.trimStart('/')}")
            .bufferedReader(Charsets.UTF_8)
            .use { it.readText() }

    fun buildPlainLrc(lines: List<Pair<Long, String>>): String = buildString {
        for ((ms, text) in lines) {
            append(formatLrcTimestamp(ms)).append(text).append('\n')
        }
    }

    fun buildWordByWordLrc(lines: List<Pair<Long, List<Pair<Long, String>>>>): String = buildString {
        for ((lineStartMs, syllables) in lines) {
            append(formatLrcTimestamp(lineStartMs))
            for ((wordMs, token) in syllables) {
                append(formatWordTimestamp(wordMs)).append(token)
            }
            append('\n')
        }
    }

    fun buildCueSheetBytes(
        albumTitle: String,
        performer: String,
        audioFileName: String,
        tracks: List<Triple<String, String, String>>, // title, performer, mm:ss:ff
        charset: Charset = Charsets.UTF_8
    ): ByteArray {
        val text = buildString {
            appendLine("""REM DATE 2025""")
            appendLine("""PERFORMER "$performer"""")
            appendLine("""TITLE "$albumTitle"""")
            appendLine("""FILE "$audioFileName" WAVE""")
            tracks.forEachIndexed { idx, (title, artist, index01) ->
                val num = "%02d".format(idx + 1)
                appendLine("""  TRACK $num AUDIO""")
                appendLine("""    TITLE "$title"""")
                appendLine("""    PERFORMER "$artist"""")
                appendLine("""    INDEX 01 $index01""")
            }
        }
        return text.toByteArray(charset)
    }

    fun buildM3u8Bytes(
        entries: List<Triple<String, Int, String>>, // relativePath, durationSec, displayTitle
        includeUtf8Bom: Boolean = false,
        useWindowsBackslashes: Boolean = false
    ): ByteArray {
        val content = buildString {
            appendLine("#EXTM3U")
            for ((path, durationSec, title) in entries) {
                val normalizedPath = if (useWindowsBackslashes) path.replace('/', '\\') else path
                appendLine("#EXTINF:$durationSec,$title")
                appendLine(normalizedPath)
            }
        }
        val body = content.toByteArray(Charsets.UTF_8)
        return if (includeUtf8Bom) {
            byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + body
        } else {
            body
        }
    }

    fun buildPlsText(entries: List<Triple<String, Int, String>>): String = buildString {
        appendLine("[playlist]")
        entries.forEachIndexed { idx, (path, durationSec, title) ->
            val n = idx + 1
            appendLine("File$n=$path")
            appendLine("Title$n=$title")
            appendLine("Length$n=$durationSec")
        }
        appendLine("NumberOfEntries=${entries.size}")
        appendLine("Version=2")
    }

    fun buildOversizedMalformedLrc(targetBytes: Int = 600 * 1024): ByteArray {
        val sb = StringBuilder()
        sb.appendLine("[99:xx.zz]Malformed timestamp header")
        val line = "[00:01.00]Oversized lyric payload segment for boundary check\n"
        while (sb.length < targetBytes) {
            sb.append(line)
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }

    private fun formatLrcTimestamp(ms: Long): String {
        val minutes = (ms / 60_000).coerceAtLeast(0)
        val seconds = ((ms % 60_000) / 1000).coerceAtLeast(0)
        val centis = ((ms % 1000) / 10).coerceAtLeast(0)
        return "[%02d:%02d.%02d]".format(minutes, seconds, centis)
    }

    private fun formatWordTimestamp(ms: Long): String {
        val minutes = (ms / 60_000).coerceAtLeast(0)
        val seconds = ((ms % 60_000) / 1000).coerceAtLeast(0)
        val centis = ((ms % 1000) / 10).coerceAtLeast(0)
        return "<%02d:%02d.%02d>".format(minutes, seconds, centis)
    }
}
