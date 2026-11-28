package com.twilightecho.android.playbackhost

import com.twilightecho.android.adapters.LocalPlaylistMatcher
import com.twilightecho.android.adapters.PlaylistEntrySpec
import com.twilightecho.android.adapters.PlaylistMatchResult
import com.twilightecho.android.coreclient.CoreClient
import com.twilightecho.android.coreclient.CorePlaylistImportResult
import com.twilightecho.android.coreclient.CoreTrackView
import java.net.URI
import java.util.Locale

internal fun CoreTrackView.stripEmbeddedLyricsForCore(): CoreTrackView =
    if (embeddedLyricsText == null) {
        this
    } else {
        copy(
            hasEmbeddedLyrics = hasEmbeddedLyrics || embeddedLyricsText!!.isNotBlank(),
            embeddedLyricsText = null
        )
    }

private fun normalizePlaylistPath(path: String): String {
    var s = path.replace('\\', '/').trim()
    while (s.startsWith("./")) s = s.substring(2)
    s = s.trim('/')
    while ("//" in s) s = s.replace("//", "/")
    return s.lowercase(Locale.ROOT)
}

private fun normalizePlaylistEntryPath(raw: String): String {
    val trimmed = raw.trim().trim('"', '\'')
    if (trimmed.isEmpty()) return ""
    val decoded = if (trimmed.startsWith("file://", ignoreCase = true)) {
        runCatching { URI(trimmed).path ?: trimmed.removePrefix("file://") }.getOrDefault(trimmed)
    } else {
        trimmed
    }
    return normalizePlaylistPath(decoded)
}

/**
 * Detects cases where QuickJS `importPlaylistDocumentWire` (`music-core.js:49368`) would diverge from
 * [LocalPlaylistMatcher] because its `rel.endsWith("/" + normLoc)` check fires on bare filenames
 * before duration disambiguation or collision rejection.
 */
internal fun hasBareFilenamePlaylistConflict(
    entries: List<PlaylistEntrySpec>,
    localTracks: List<CoreTrackView>,
    matchResult: PlaylistMatchResult
): Boolean {
    if (entries.isEmpty() || localTracks.isEmpty()) return false
    val normalizedPaths = localTracks.mapNotNull { track ->
        val raw = track.relativePath ?: track.source.orEmpty()
        normalizePlaylistPath(raw).takeIf { it.isNotEmpty() }
    }
    val unresolvedRaw = matchResult.unresolvedEntries.mapTo(HashSet()) { it.rawLocation }

    for (entry in entries) {
        val normEntry = normalizePlaylistEntryPath(entry.rawLocation)
        if (normEntry.isEmpty()) continue
        val bareName = normEntry.substringAfterLast('/')
        val bareHits = normalizedPaths.count { it == bareName || it.endsWith("/$bareName") }
        if ('/' !in normEntry) {
            if (bareHits > 1) return true
            if (bareHits == 1 && entry.rawLocation in unresolvedRaw) return true
        } else if (bareHits == 1 && entry.rawLocation in unresolvedRaw) {
            return true
        }
    }
    return false
}

internal suspend fun importLocalPlaylistViaHost(
    coreClient: CoreClient,
    localTracks: List<CoreTrackView>,
    playlistId: String?,
    fileName: String,
    contents: String,
    detectedEncoding: String = "utf-8"
): Result<CorePlaylistImportResult> {
    val format = LocalPlaylistMatcher.detectFormat(fileName, contents)
    val entries = LocalPlaylistMatcher.parseEntries(contents, format)
    val matchResult = LocalPlaylistMatcher.matchEntries(entries, localTracks, detectedEncoding)

    if (!hasBareFilenamePlaylistConflict(entries, localTracks, matchResult)) {
        val strippedResolved = matchResult.matchedTracks.map { it.stripEmbeddedLyricsForCore() }
        return coreClient.importPlaylistDocument(
            playlistId = playlistId,
            fileName = fileName,
            contents = contents,
            resolvedTracks = strippedResolved
        ).map { result ->
            result.copy(warnings = (matchResult.warnings + result.warnings).distinct())
        }
    }

    val strippedMatched = matchResult.matchedTracks.map { it.stripEmbeddedLyricsForCore() }
    return if (playlistId.isNullOrBlank()) {
        if (entries.isEmpty()) {
            return Result.failure(IllegalArgumentException("歌单文件不包含任何有效曲目条目"))
        }
        val derivedName = fileName.substringAfterLast('/').substringAfterLast('\\')
            .substringBeforeLast('.').trim().ifEmpty { "导入歌单" }
        val beforeIds = coreClient.snapshot.value?.playlists?.mapTo(HashSet()) { it.id }.orEmpty()
        coreClient.createPlaylistWithTracks(derivedName, strippedMatched)
            .getOrElse { return Result.failure(it) }
        val createdId = coreClient.snapshot.value?.playlists?.firstOrNull { it.id !in beforeIds }?.id
            ?: coreClient.listPlaylists().getOrNull()?.lastOrNull { it.name == derivedName }?.id
            ?: return Result.failure(IllegalStateException("无法获取新建歌单 ID"))
        Result.success(
            CorePlaylistImportResult(
                playlistId = createdId,
                importedCount = strippedMatched.size,
                unresolvedEntries = matchResult.unresolvedEntries.size,
                warnings = matchResult.warnings
            )
        )
    } else {
        val existingPlaylists = coreClient.snapshot.value?.playlists
            ?: coreClient.listPlaylists().getOrNull().orEmpty()
        if (existingPlaylists.none { it.id == playlistId }) {
            return Result.failure(IllegalArgumentException("目标歌单不存在"))
        }
        if (strippedMatched.isNotEmpty()) {
            coreClient.addTracksToPlaylistWithSnapshots(playlistId, strippedMatched)
                .getOrElse { return Result.failure(it) }
        }
        Result.success(
            CorePlaylistImportResult(
                playlistId = playlistId,
                importedCount = strippedMatched.size,
                unresolvedEntries = matchResult.unresolvedEntries.size,
                warnings = matchResult.warnings
            )
        )
    }
}
