package com.twilightecho.android.playbackhost

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.twilightecho.android.adapters.AndroidTrackMetadataProbe
import com.twilightecho.android.coreclient.AudioFileMetadata
import com.twilightecho.android.coreclient.CoreTrackView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.Locale

data class ExternalAudioInspection(
    val uri: String,
    val track: CoreTrackView,
    val isPersistable: Boolean,
    val displayName: String
)

data class ExternalAudioResult(
    val track: CoreTrackView,
    val importedToLibrary: Boolean,
    val addedToQueue: Boolean
)

internal class ExternalAudioHelper(
    private val appContext: Context,
    private val trackMetadataProbe: AndroidTrackMetadataProbe,
    private val readNativeMetadata: ((String) -> AudioFileMetadata)? = null
) {
    private val resolver get() = appContext.contentResolver
    private val importDirectory get() = File(appContext.filesDir, "imported-music")

    suspend fun inspect(uriString: String): ExternalAudioInspection = withContext(Dispatchers.IO) {
        val trimmed = uriString.trim()
        require(trimmed.isNotEmpty()) { "音频地址不能为空" }
        val isAbsoluteFsPath = trimmed.startsWith("/") ||
            (trimmed.length >= 3 && trimmed[0].isLetter() && trimmed[1] == ':' && (trimmed[2] == '\\' || trimmed[2] == '/'))
        val parsed = if (isAbsoluteFsPath) Uri.fromFile(File(trimmed)) else Uri.parse(trimmed)
        val scheme = parsed.scheme?.lowercase(Locale.ROOT).orEmpty()
        require(scheme in setOf("content", "file", "")) { "不支持的外部音频协议：$scheme" }

        val normalizedSource: String
        val displayName: String
        val isPersistable: Boolean

        if (scheme == "content") {
            normalizedSource = trimmed
            // Verify readability immediately so corrupt/revoked URIs fail fast
            val readable = runCatching {
                resolver.openAssetFileDescriptor(parsed, "r")?.use { true }
                    ?: resolver.openInputStream(parsed)?.use { true }
                    ?: false
            }.getOrDefault(false)
            if (!readable) throw IOException("无法读取外部音频文件：$trimmed")

            displayName = queryDisplayName(parsed) ?: parsed.lastPathSegment?.substringAfterLast('/') ?: "audio"
            isPersistable = runCatching {
                resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == parsed }
            }.getOrDefault(false)
        } else {
            val filePath = if (scheme == "file") parsed.path.orEmpty() else trimmed
            val file = File(filePath)
            if (!file.isFile || !file.canRead()) {
                throw IOException("无法读取音频文件：$filePath")
            }
            normalizedSource = file.toURI().toString()
            displayName = file.name.ifBlank { "audio" }
            isPersistable = true
        }

        val deterministicId = "external:${sha256Prefix(normalizedSource)}"
        val fallbackTitle = displayName.substringBeforeLast('.').ifBlank { "外部音频" }
        val stub = CoreTrackView(id = deterministicId, title = "", source = normalizedSource)
        val inspected = trackMetadataProbe.inspect(stub)
        val nativeMeta = runCatching { readNativeMetadata?.invoke(normalizedSource) }.getOrNull()

        val title = inspected.title?.takeIf { it.isNotBlank() }
            ?: nativeMeta?.title?.takeIf { it.isNotBlank() }
            ?: fallbackTitle
        val artist = inspected.artist?.takeIf { it.isNotBlank() }
            ?: nativeMeta?.artist?.takeIf { it.isNotBlank() }
            ?: ""
        val album = inspected.album?.takeIf { it.isNotBlank() }
            ?: nativeMeta?.album?.takeIf { it.isNotBlank() }
            ?: ""
        val embeddedLyrics = nativeMeta?.embeddedLyrics?.takeIf { it.isNotBlank() }

        val track = CoreTrackView(
            id = deterministicId,
            title = title,
            artist = artist,
            artists = if (artist.isNotBlank()) listOf(artist) else emptyList(),
            album = album,
            albumArtist = inspected.albumArtist ?: nativeMeta?.albumArtist?.takeIf { it.isNotBlank() },
            source = normalizedSource,
            duration = inspected.durationSeconds ?: nativeMeta?.duration?.takeIf { it > 0.0 } ?: 0.0,
            size = inspected.fileSize,
            format = inspected.format ?: displayName.substringAfterLast('.', "").uppercase(Locale.ROOT).takeIf { it.isNotBlank() },
            sampleRate = inspected.sampleRate ?: nativeMeta?.sampleRate?.takeIf { it > 0 },
            bitrate = inspected.bitrateKbps ?: nativeMeta?.bitrate?.takeIf { it > 0 }?.let { it / 1000.0 },
            bitDepth = inspected.bitDepth ?: nativeMeta?.bitDepth?.takeIf { it > 0 },
            trackNumber = inspected.trackNumber,
            discNumber = inspected.discNumber,
            releaseDate = inspected.releaseDate,
            genre = inspected.genre,
            hasEmbeddedLyrics = embeddedLyrics != null,
            embeddedLyricsText = embeddedLyrics,
            replayGainTrackGainDb = nativeMeta?.replayGainTrackGainDb,
            replayGainAlbumGainDb = nativeMeta?.replayGainAlbumGainDb,
            r128TrackGainDb = nativeMeta?.r128TrackGainDb,
            r128AlbumGainDb = nativeMeta?.r128AlbumGainDb
        )

        ExternalAudioInspection(
            uri = normalizedSource,
            track = track,
            isPersistable = isPersistable,
            displayName = displayName
        )
    }

    suspend fun persistForImport(inspection: ExternalAudioInspection): ExternalAudioInspection =
        withContext(Dispatchers.IO) {
            val uri = Uri.parse(inspection.uri)
            val scheme = uri.scheme?.lowercase(Locale.ROOT).orEmpty()
            if (scheme != "content") {
                val file = File(uri.path ?: inspection.uri)
                val stableId = "local:imported:${sha256Prefix(file.absolutePath)}"
                return@withContext inspection.copy(
                    isPersistable = true,
                    track = inspection.track.copy(
                        id = stableId,
                        source = file.absolutePath,
                        addedAt = System.currentTimeMillis()
                    )
                )
            }

            val persistedGrant = if (android.provider.DocumentsContract.isDocumentUri(appContext, uri)) {
                runCatching {
                    resolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    resolver.persistedUriPermissions.any { it.isReadPermission && it.uri == uri }
                }.getOrDefault(false)
            } else {
                false
            }

            if (persistedGrant) {
                val stableId = "local:imported:${sha256Prefix(inspection.uri)}"
                return@withContext inspection.copy(
                    isPersistable = true,
                    track = inspection.track.copy(
                        id = stableId,
                        addedAt = System.currentTimeMillis()
                    )
                )
            }

            // Standard transient ACTION_VIEW content:// grant -> copy atomically into app-owned imported-music/
            importDirectory.mkdirs()
            val safeName = sanitizeFileName(inspection.displayName)
            val target = File(importDirectory, "${sha256Prefix(inspection.uri)}-$safeName")
            val temp = File(importDirectory, "${target.name}.tmp")
            try {
                val input = resolver.openInputStream(uri)
                    ?: throw IOException("无法打开待导入的音频流：${inspection.uri}")
                input.use { stream ->
                    FileOutputStream(temp).use { out ->
                        stream.copyTo(out, 64 * 1024)
                        out.flush()
                        runCatching { out.fd.sync() }
                    }
                }
                try {
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                } catch (_: IOException) {
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            } catch (error: Throwable) {
                temp.delete()
                throw error
            }

            val reInspected = inspect(target.absolutePath)
            val stableId = "local:imported:${sha256Prefix(target.absolutePath)}"
            reInspected.copy(
                isPersistable = true,
                track = reInspected.track.copy(
                    id = stableId,
                    relativePath = "imported-music/${target.name}",
                    addedAt = System.currentTimeMillis()
                )
            )
        }

    private fun queryDisplayName(uri: Uri): String? = runCatching {
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst() && !cursor.isNull(0)) {
                cursor.getString(0)?.trim()?.takeIf { it.isNotEmpty() }
            } else null
        }
    }.getOrNull()

    companion object {
        internal fun sha256Prefix(value: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
            return digest.take(8).joinToString("") { "%02x".format(it) }
        }

        internal fun sanitizeFileName(name: String): String {
            val clean = name.replace(Regex("[^A-Za-z0-9._\\-\\u4E00-\\u9FFF]"), "_").trim('_')
            return clean.ifBlank { "imported_audio.bin" }.take(120)
        }
    }
}
