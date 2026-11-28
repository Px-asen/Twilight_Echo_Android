package com.twilightecho.android.adapters

import com.twilightecho.android.coreclient.CoreLyricLine
import com.twilightecho.android.coreclient.CoreLyricWord
import com.twilightecho.android.coreclient.CoreLyricsView
import com.twilightecho.android.coreclient.CoreTrackView

/**
 * Pure Kotlin LRC / Enhanced LRC / Plain-Text lyrics parser.
 *
 * Supports:
 * - Standard `[mm:ss.xx]` and `[mm:ss.xxx]` timestamps
 * - Multiple timestamps per line (e.g. `[00:10.00][01:20.00]Chorus`)
 * - Enhanced LRC word-by-word `<mm:ss.xx>` / `<mm:ss.xxx>` timestamps into [CoreLyricWord]
 * - Bilingual `" / "` inline translations and same-timestamp translation lines
 * - `[romaji]`, `[romanization]`, and `[pinyin]` annotations into [CoreLyricLine.romanization]
 * - `[offset:±ms]` global timing shift
 * - Plain untimed lyrics fallback (`synced = false`)
 */
object LrcParser {

    private val TIME_TAG_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val WORD_TAG_REGEX = Regex("""<(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?>""")
    private val OFFSET_TAG_REGEX = Regex("""^\[offset\s*:\s*([+-]?\d+)\s*]$""", RegexOption.IGNORE_CASE)
    private val ROMA_MARKER_REGEX = Regex("""^\[(romaji|romanization|pinyin)\]\s*(.*)$""", RegexOption.IGNORE_CASE)
    private val METADATA_TAG_REGEX = Regex("""^\[[a-zA-Z]{1,16}\s*:.*]$""")

    private enum class LineKind { PRIMARY, ROMANIZATION }

    private data class ParsedTimedEntry(
        val timeMs: Long,
        val kind: LineKind,
        val text: String,
        val translation: String? = null,
        val words: List<CoreLyricWord> = emptyList()
    )

    fun parseLrc(rawLrc: String): List<CoreLyricLine> =
        parseLyricsDocument(rawLrc, trackId = "", source = "lrc").let { doc ->
            if (doc.synced) doc.lines else emptyList()
        }

    fun parseLyricsDocument(
        rawText: String,
        trackId: String,
        source: String = "lrc"
    ): CoreLyricsView {
        if (rawText.isBlank()) {
            return CoreLyricsView(trackId = trackId, source = source, synced = false, lines = emptyList())
        }

        val normalized = rawText.removePrefix("\uFEFF")
        var offsetMs = 0L
        val rawEntries = mutableListOf<ParsedTimedEntry>()
        val untimedLines = mutableListOf<String>()

        for (rawLine in normalized.lineSequence()) {
            val trimmed = rawLine.trim()
            if (trimmed.isEmpty()) continue

            OFFSET_TAG_REGEX.matchEntire(trimmed)?.let { offsetMatch ->
                offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
                return@let
            }
            if (OFFSET_TAG_REGEX.matches(trimmed)) continue

            val matches = TIME_TAG_REGEX.findAll(trimmed).toList()
            if (matches.isEmpty()) {
                if (!METADATA_TAG_REGEX.matches(trimmed)) {
                    untimedLines += trimmed
                }
                continue
            }

            // Strip any leading [romaji] / [romanization] / [pinyin] tag right after timestamps
            var lyricBody = trimmed.substring(matches.last().range.last + 1).trim()
            if (lyricBody.isEmpty()) continue

            val romaMatch = ROMA_MARKER_REGEX.matchEntire(lyricBody)
            if (romaMatch != null) {
                val romaText = romaMatch.groupValues[2].trim()
                if (romaText.isNotEmpty()) {
                    for (match in matches) {
                        val timeMs = parseTimestampMs(match)
                        rawEntries += ParsedTimedEntry(
                            timeMs = timeMs,
                            kind = LineKind.ROMANIZATION,
                            text = romaText
                        )
                    }
                }
                continue
            }

            // Check for inline " / " translation before/outside word tags
            val slashParts = lyricBody.split(" / ", limit = 2)
            val primaryBody = slashParts[0].trim()
            val inlineTranslation = slashParts.getOrNull(1)?.trim()?.takeIf { it.isNotEmpty() }

            for (match in matches) {
                val baseTimeMs = parseTimestampMs(match)
                val (cleanPrimary, words) = parseWordTimings(primaryBody, baseTimeMs)
                if (cleanPrimary.isEmpty()) continue
                rawEntries += ParsedTimedEntry(
                    timeMs = baseTimeMs,
                    kind = LineKind.PRIMARY,
                    text = cleanPrimary,
                    translation = inlineTranslation,
                    words = words
                )
            }
        }

        if (rawEntries.isEmpty()) {
            val plainLines = untimedLines.map { CoreLyricLine(timeMs = 0L, text = it) }
            return CoreLyricsView(
                trackId = trackId,
                source = if (source == "lrc") "plain" else source,
                synced = false,
                lines = plainLines
            )
        }

        // Apply [offset:±ms] to all timestamps and words
        val shifted = rawEntries.map { entry ->
            val shiftedTime = (entry.timeMs - offsetMs).coerceAtLeast(0L)
            val shiftedWords = entry.words.map { w ->
                val start = (w.startMs - offsetMs).coerceAtLeast(0L)
                val end = (w.endMs - offsetMs).coerceAtLeast(start)
                w.copy(startMs = start, endMs = end)
            }
            entry.copy(timeMs = shiftedTime, words = shiftedWords)
        }.sortedWith(compareBy<ParsedTimedEntry>({ it.timeMs }, { it.kind.ordinal }))

        // Merge same-timestamp entries (primary + translation + romanization)
        val merged = mutableListOf<CoreLyricLine>()
        for (entry in shifted) {
            val lastIdx = merged.lastIndex
            if (lastIdx >= 0 && merged[lastIdx].timeMs == entry.timeMs) {
                val existing = merged[lastIdx]
                when (entry.kind) {
                    LineKind.ROMANIZATION -> {
                        if (existing.romanization.isNullOrBlank()) {
                            merged[lastIdx] = existing.copy(romanization = entry.text)
                        }
                    }
                    LineKind.PRIMARY -> {
                        if (existing.translation.isNullOrBlank() && entry.text != existing.text) {
                            merged[lastIdx] = existing.copy(translation = entry.text)
                        } else if (existing.words.isEmpty() && entry.words.isNotEmpty()) {
                            merged[lastIdx] = existing.copy(words = entry.words)
                        }
                    }
                }
            } else {
                when (entry.kind) {
                    LineKind.PRIMARY -> merged += CoreLyricLine(
                        timeMs = entry.timeMs,
                        text = entry.text,
                        translation = entry.translation,
                        words = entry.words,
                        romanization = null
                    )
                    LineKind.ROMANIZATION -> merged += CoreLyricLine(
                        timeMs = entry.timeMs,
                        text = "",
                        romanization = entry.text
                    )
                }
            }
        }

        // Refine trailing word endMs using the next line's start time when needed
        val filtered = merged
            .filter { it.text.isNotEmpty() || !it.romanization.isNullOrBlank() }
        val finalized = filtered
            .mapIndexed { index, line ->
                if (line.words.isEmpty()) return@mapIndexed line
                val nextLineTime = filtered.getOrNull(index + 1)?.timeMs
                val lastWord = line.words.last()
                if (nextLineTime != null && lastWord.endMs <= lastWord.startMs) {
                    val updatedLast = lastWord.copy(endMs = maxOf(lastWord.startMs + 250L, nextLineTime))
                    line.copy(words = line.words.dropLast(1) + updatedLast)
                } else {
                    line
                }
            }

        return CoreLyricsView(
            trackId = trackId,
            source = source,
            synced = true,
            lines = finalized
        )
    }

    fun resolveLyricsForTrack(track: CoreTrackView): CoreLyricsView {
        val embedded = track.embeddedLyricsText?.takeIf { it.isNotBlank() }
        if (embedded != null) {
            return parseLyricsDocument(embedded, trackId = track.id, source = "embedded")
        }

        val presetLrc = DEMO_LRC_MAP[track.id]
        if (presetLrc != null) {
            return parseLyricsDocument(presetLrc, trackId = track.id, source = "embedded-lrc")
        }

        return CoreLyricsView(
            trackId = track.id,
            source = "none",
            synced = false,
            lines = emptyList()
        )
    }

    private fun parseTimestampMs(match: MatchResult): Long {
        val minutes = match.groupValues[1].toLongOrNull() ?: 0L
        val seconds = match.groupValues[2].toLongOrNull() ?: 0L
        val fractionRaw = match.groupValues.getOrNull(3).orEmpty()
        val millis = when (fractionRaw.length) {
            0 -> 0L
            1 -> (fractionRaw.toLongOrNull() ?: 0L) * 100L
            2 -> (fractionRaw.toLongOrNull() ?: 0L) * 10L
            else -> fractionRaw.take(3).toLongOrNull() ?: 0L
        }
        return (minutes * 60_000L) + (seconds * 1_000L) + millis
    }

    private fun parseWordTimings(body: String, fallbackStartMs: Long): Pair<String, List<CoreLyricWord>> {
        val wordTags = WORD_TAG_REGEX.findAll(body).toList()
        if (wordTags.isEmpty()) {
            return body.trim() to emptyList()
        }

        val words = mutableListOf<CoreLyricWord>()
        val cleanText = StringBuilder()

        // Any text before the first <mm:ss.xx> tag gets fallbackStartMs
        if (wordTags.first().range.first > 0) {
            val prefix = body.substring(0, wordTags.first().range.first)
            if (prefix.isNotEmpty()) {
                val firstTagTime = parseTimestampMs(wordTags.first())
                words += CoreLyricWord(
                    startMs = fallbackStartMs,
                    endMs = maxOf(fallbackStartMs, firstTagTime),
                    text = prefix
                )
                cleanText.append(prefix)
            }
        }

        for (i in wordTags.indices) {
            val currentTag = wordTags[i]
            val startMs = parseTimestampMs(currentTag)
            val textStart = currentTag.range.last + 1
            val textEnd = if (i + 1 < wordTags.size) wordTags[i + 1].range.first else body.length
            val segment = if (textStart < textEnd) body.substring(textStart, textEnd) else ""
            if (segment.isEmpty()) {
                // Trailing end tag like <00:13.20> at end of line: no new word, already closed previous word
                continue
            }
            val endMs = if (i + 1 < wordTags.size) {
                maxOf(startMs, parseTimestampMs(wordTags[i + 1]))
            } else {
                startMs + 500L
            }
            words += CoreLyricWord(
                startMs = startMs,
                endMs = endMs,
                text = segment
            )
            cleanText.append(segment)
        }

        return cleanText.toString().trim() to words
    }

    private val DEMO_LRC_MAP: Map<String, String> = mapOf(
        "track-twilight-overture" to """
            [00:00.00]Twilight Overture — Aether Ensemble / 暮光序曲 — 以太合奏团
            [00:06.50]When the amber sun sinks beneath the glass horizon / 当琥珀色的夕阳沉入琉璃地平线
            [00:14.00]Strings awaken in the hush of the concert hall / 弦音在音乐厅的静谧中苏醒
            [00:22.40]A distant echo answers from the northern ridge / 远方的回声自北岭应和
            [00:31.00]Twenty-four bits of dynamic breath and shadow / 二十四比特的动态呼吸与光影
            [00:40.20]Every bow stroke shimmers in the twilight air / 每一次运弓都在暮色中闪烁
            [00:50.00]Rising through the velvet nocturnal tide / 穿过天鹅绒般的夜潮缓缓升起
            [01:02.50]Until only starlight and resonance remain / 直至唯有星光与共鸣长存
        """.trimIndent(),
        "track-nocturne-in-cobalt" to """
            [00:00.00]Nocturne in Cobalt — Lumina Quartet / 钴蓝夜曲 — 流光四重奏
            [00:08.00]Cobalt rain traces silver lines on the windowpane / 钴蓝色的雨在窗棂勾勒银线
            [00:17.20]Piano notes fall like ripples across still water / 琴音如涟漪落入静水
            [00:27.50]In the stillness between two heartbeats / 在两次心跳之间的寂静里
            [00:38.00]Memory unfolds its quiet lantern / 记忆悄然点亮幽微的灯火
            [00:49.50]Cello whispers beneath the midnight arch / 大提琴在午夜拱廊下低语
            [01:01.00]Carrying our unspoken song into the dawn / 将未竟之歌带向黎明
        """.trimIndent(),
        "track-solstice-drift" to """
            [00:00.00]Solstice Drift — Kairo & Sorel / 至日漂流 — Kairo & Sorel
            [00:05.80]Warm analog waves meet the winter solstice wind / 温暖的模拟声浪邂逅冬至的微风
            [00:13.60]Drifting weightless above the sleeping city lights / 失重般漂浮于沉睡的城市灯火之上
            [00:22.00]Time slows down to forty-eight thousand pulses / 时间放缓为每秒四万八千次脉动
            [00:31.50]Hold this fleeting moment in a golden bookmark / 将这转瞬即逝的时刻珍藏进金色书签
            [00:42.00]Where the horizon line meets the endless sea / 在地平线与无垠大海交汇之处
        """.trimIndent()
    )
}
