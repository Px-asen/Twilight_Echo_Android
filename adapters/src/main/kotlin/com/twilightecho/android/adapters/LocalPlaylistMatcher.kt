package com.twilightecho.android.adapters

import com.twilightecho.android.coreclient.CoreTrackView
import java.net.URI
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale
import kotlin.math.abs

enum class PlaylistDocumentFormat { M3U, M3U8, PLS }

data class PlaylistEntrySpec(
    val rawLocation: String,
    val title: String? = null,
    val durationSeconds: Double? = null
)

data class PlaylistMatchResult(
    val matchedTracks: List<CoreTrackView>,
    val unresolvedEntries: List<PlaylistEntrySpec>,
    val warnings: List<String> = emptyList(),
    val detectedEncoding: String = "utf-8"
)

/**
 * Parses M3U / M3U8 / PLS playlist documents (with UTF-8 BOM / UTF-8 / GBK / GB18030 decoding)
 * and matches entries to local library tracks:
 * 1. Exact normalized `relativePath` match
 * 2. Slash-gated suffix match (`endsWith("/$entryRelPath")`)
 * 3. Bare `filename + durationSeconds` (`<= 2.0s` tolerance) disambiguation to prevent filename collisions
 */
object LocalPlaylistMatcher {

    const val DURATION_TOLERANCE_SECONDS = 2.0

    fun decodeText(bytes: ByteArray): Pair<String, String> {
        if (bytes.isEmpty()) return "" to "utf-8"
        if (bytes.size >= 3 &&
            bytes[0] == 0xEF.toByte() &&
            bytes[1] == 0xBB.toByte() &&
            bytes[2] == 0xBF.toByte()
        ) {
            strictDecode(bytes, 3, Charsets.UTF_8)?.let { return it to "utf-8-bom" }
        }
        strictDecode(bytes, 0, Charsets.UTF_8)?.let { return it to "utf-8" }
        for (name in listOf("GBK", "GB18030")) {
            val charset = runCatching { Charset.forName(name) }.getOrNull() ?: continue
            strictDecode(bytes, 0, charset)?.let { return it to name.lowercase(Locale.ROOT) }
        }
        return String(bytes, Charsets.UTF_8) to "utf-8-lossy"
    }

    fun detectFormat(fileName: String?, contents: String): PlaylistDocumentFormat {
        val ext = fileName?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
        return when (ext) {
            "pls" -> PlaylistDocumentFormat.PLS
            "m3u8" -> PlaylistDocumentFormat.M3U8
            "m3u" -> PlaylistDocumentFormat.M3U
            else -> if (contents.lineSequence().any { it.trim().equals("[playlist]", ignoreCase = true) }) {
                PlaylistDocumentFormat.PLS
            } else {
                PlaylistDocumentFormat.M3U8
            }
        }
    }

    fun parseEntries(contents: String, format: PlaylistDocumentFormat): List<PlaylistEntrySpec> {
        val clean = contents.removePrefix("\uFEFF")
        return when (format) {
            PlaylistDocumentFormat.PLS -> parsePls(clean)
            PlaylistDocumentFormat.M3U, PlaylistDocumentFormat.M3U8 -> parseM3u(clean)
        }
    }

    fun matchBytes(
        bytes: ByteArray,
        fileName: String?,
        localTracks: List<CoreTrackView>
    ): PlaylistMatchResult {
        val (text, encoding) = decodeText(bytes)
        val format = detectFormat(fileName, text)
        val entries = parseEntries(text, format)
        return matchEntries(entries, localTracks, encoding)
    }

    fun matchDocument(
        contents: String,
        fileName: String? = null,
        localTracks: List<CoreTrackView>
    ): PlaylistMatchResult {
        val format = detectFormat(fileName, contents)
        val entries = parseEntries(contents, format)
        return matchEntries(entries, localTracks, "utf-8")
    }

    fun matchEntries(
        entries: List<PlaylistEntrySpec>,
        localTracks: List<CoreTrackView>,
        detectedEncoding: String = "utf-8"
    ): PlaylistMatchResult {
        if (entries.isEmpty()) {
            return PlaylistMatchResult(emptyList(), emptyList(), emptyList(), detectedEncoding)
        }

        val byRelativePath = linkedMapOf<String, MutableList<CoreTrackView>>()
        val byBareFileName = linkedMapOf<String, MutableList<CoreTrackView>>()
        val indexedPaths = mutableListOf<Pair<String, CoreTrackView>>()

        for (track in localTracks) {
            val relPath = normalizePath(track.relativePath ?: track.source.orEmpty())
            if (relPath.isNotEmpty()) {
                byRelativePath.getOrPut(relPath) { mutableListOf() } += track
                indexedPaths += relPath to track
                val fileName = relPath.substringAfterLast('/')
                if (fileName.isNotEmpty()) {
                    byBareFileName.getOrPut(fileName) { mutableListOf() } += track
                }
            }
        }

        val matched = mutableListOf<CoreTrackView>()
        val unresolved = mutableListOf<PlaylistEntrySpec>()
        val warnings = mutableListOf<String>()

        for (entry in entries) {
            val normalizedEntry = normalizeEntryPath(entry.rawLocation)
            if (normalizedEntry.isEmpty()) {
                unresolved += entry
                warnings += "空路径条目已跳过"
                continue
            }

            // 1. Exact normalized relativePath match
            val exact = byRelativePath[normalizedEntry]
            if (!exact.isNullOrEmpty()) {
                val pick = pickCandidate(exact, entry, warnings)
                if (pick != null) {
                    matched += pick
                } else {
                    unresolved += entry
                }
                continue
            }

            // 2. Slash-gated suffix match (only when entry specifies at least one directory segment)
            if ('/' in normalizedEntry) {
                val suffix = "/$normalizedEntry"
                val suffixMatches = indexedPaths
                    .filter { (trackRel, _) -> trackRel == normalizedEntry || trackRel.endsWith(suffix) }
                    .map { it.second }
                if (suffixMatches.isNotEmpty()) {
                    val pick = pickCandidate(suffixMatches, entry, warnings)
                    if (pick != null) {
                        matched += pick
                    } else {
                        unresolved += entry
                    }
                    continue
                }
            }

            // 3. Bare filename + durationSeconds (<= 2.0s) disambiguation
            val bareName = normalizedEntry.substringAfterLast('/')
            val nameCandidates = byBareFileName[bareName].orEmpty()
            if (nameCandidates.isEmpty()) {
                unresolved += entry
                warnings += "未找到本地曲目: ${entry.rawLocation}"
                continue
            }

            if (nameCandidates.size == 1) {
                val candidate = nameCandidates.single()
                val entryDur = entry.durationSeconds
                if (entryDur != null && entryDur > 0.0 && candidate.duration > 0.0 &&
                    abs(candidate.duration - entryDur) > DURATION_TOLERANCE_SECONDS
                ) {
                    unresolved += entry
                    warnings += "曲目时长差异过大 (${entry.rawLocation}: ${entryDur}s vs ${candidate.duration}s)"
                } else {
                    matched += candidate
                }
                continue
            }

            // Multiple local files share the same bare filename -> require duration disambiguation
            val entryDur = entry.durationSeconds
            if (entryDur == null || entryDur <= 0.0) {
                unresolved += entry
                warnings += "存在 ${nameCandidates.size} 个同名文件且缺少时长信息，无法唯一定位: $bareName"
                continue
            }
            val durationMatches = nameCandidates.filter {
                it.duration > 0.0 && abs(it.duration - entryDur) <= DURATION_TOLERANCE_SECONDS
            }
            if (durationMatches.size == 1) {
                matched += durationMatches.single()
            } else {
                unresolved += entry
                warnings += if (durationMatches.isEmpty()) {
                    "同名文件时长不匹配 (${entryDur}s): $bareName"
                } else {
                    "存在 ${durationMatches.size} 个同名且时长相近的候选曲目，已跳过以避免误匹配: $bareName"
                }
            }
        }

        return PlaylistMatchResult(
            matchedTracks = matched,
            unresolvedEntries = unresolved,
            warnings = warnings,
            detectedEncoding = detectedEncoding
        )
    }

    private fun pickCandidate(
        candidates: List<CoreTrackView>,
        entry: PlaylistEntrySpec,
        warnings: MutableList<String>
    ): CoreTrackView? {
        if (candidates.size == 1) return candidates.single()
        val entryDur = entry.durationSeconds
        if (entryDur != null && entryDur > 0.0) {
            val filtered = candidates.filter {
                it.duration > 0.0 && abs(it.duration - entryDur) <= DURATION_TOLERANCE_SECONDS
            }
            if (filtered.size == 1) return filtered.single()
        }
        warnings += "存在多个匹配同一相对路径的候选曲目: ${entry.rawLocation}"
        return candidates.firstOrNull()
    }

    private fun parseM3u(contents: String): List<PlaylistEntrySpec> {
        val entries = mutableListOf<PlaylistEntrySpec>()
        var pendingDuration: Double? = null
        var pendingTitle: String? = null

        for (rawLine in contents.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#")) {
                if (line.startsWith("#EXTINF:", ignoreCase = true)) {
                    val payload = line.substringAfter(':', "")
                    val commaIdx = payload.indexOf(',')
                    val durStr = (if (commaIdx >= 0) payload.substring(0, commaIdx) else payload).trim()
                    val parsedDur = durStr.toDoubleOrNull()?.takeIf { it > 0.0 }
                    pendingDuration = parsedDur
                    pendingTitle = if (commaIdx >= 0) payload.substring(commaIdx + 1).trim().takeIf { it.isNotEmpty() } else null
                }
                continue
            }
            entries += PlaylistEntrySpec(
                rawLocation = line,
                title = pendingTitle,
                durationSeconds = pendingDuration
            )
            pendingDuration = null
            pendingTitle = null
        }
        return entries
    }

    private fun parsePls(contents: String): List<PlaylistEntrySpec> {
        val files = linkedMapOf<Int, String>()
        val titles = linkedMapOf<Int, String>()
        val lengths = linkedMapOf<Int, Double>()

        for (rawLine in contents.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("[") || line.startsWith("#") || line.startsWith(";")) continue
            val eqIdx = line.indexOf('=')
            if (eqIdx <= 0) continue
            val key = line.substring(0, eqIdx).trim()
            val value = line.substring(eqIdx + 1).trim()
            when {
                key.startsWith("File", ignoreCase = true) -> {
                    val idx = key.substring(4).toIntOrNull() ?: continue
                    if (value.isNotEmpty()) files[idx] = value
                }
                key.startsWith("Title", ignoreCase = true) -> {
                    val idx = key.substring(5).toIntOrNull() ?: continue
                    if (value.isNotEmpty()) titles[idx] = value
                }
                key.startsWith("Length", ignoreCase = true) -> {
                    val idx = key.substring(6).toIntOrNull() ?: continue
                    val dur = value.toDoubleOrNull()?.takeIf { it > 0.0 }
                    if (dur != null) lengths[idx] = dur
                }
            }
        }

        return files.keys.sorted().map { idx ->
            PlaylistEntrySpec(
                rawLocation = files.getValue(idx),
                title = titles[idx],
                durationSeconds = lengths[idx]
            )
        }
    }

    internal fun normalizeEntryPath(raw: String): String {
        val trimmed = raw.trim().trim('"', '\'')
        if (trimmed.isEmpty()) return ""
        val decoded = if (trimmed.startsWith("file://", ignoreCase = true)) {
            runCatching { URI(trimmed).path ?: trimmed.removePrefix("file://") }.getOrDefault(trimmed)
        } else {
            trimmed
        }
        return normalizePath(decoded)
    }

    internal fun normalizePath(path: String): String {
        var s = path.replace('\\', '/').trim()
        while (s.startsWith("./")) s = s.substring(2)
        s = s.trim('/')
        // Collapse repeated slashes
        while ("//" in s) s = s.replace("//", "/")
        return s.lowercase(Locale.ROOT)
    }

    private fun strictDecode(bytes: ByteArray, offset: Int, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, offset, bytes.size - offset))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }
}
