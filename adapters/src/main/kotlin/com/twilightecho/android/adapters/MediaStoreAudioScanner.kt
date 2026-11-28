package com.twilightecho.android.adapters

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.twilightecho.android.coreclient.CoreTrackView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class MediaStoreAudioEntry(
    val track: CoreTrackView,
    val sourceKey: String,
    val fileSize: Long?,
    val lastModifiedMs: Long?
)

data class MediaStoreScanResult(
    val entriesByLocation: Map<String, MediaStoreAudioEntry>,
    val tracksByLocation: Map<String, CoreTrackView>,
    val tracks: List<CoreTrackView>,
    val usedMediaStore: Boolean,
    val permissionGranted: Boolean
)

/**
 * Optional MediaStore fast index reader. Strictly gated by both [useMediaStoreFastIndex]
 * and runtime `READ_MEDIA_AUDIO` / `READ_EXTERNAL_STORAGE` permission, falling back gracefully
 * to pure-SAF scanning when disabled or ungranted.
 */
class MediaStoreAudioScanner(private val context: Context) {

    fun hasAudioReadPermission(): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    suspend fun scan(useMediaStoreFastIndex: Boolean): MediaStoreScanResult = withContext(Dispatchers.IO) {
        val granted = hasAudioReadPermission()
        if (!useMediaStoreFastIndex || !granted) {
            return@withContext MediaStoreScanResult(
                entriesByLocation = emptyMap(),
                tracksByLocation = emptyMap(),
                tracks = emptyList(),
                usedMediaStore = false,
                permissionGranted = granted
            )
        }

        val entries = linkedMapOf<String, MediaStoreAudioEntry>()
        val tracksByLocation = linkedMapOf<String, CoreTrackView>()
        val tracks = mutableListOf<CoreTrackView>()

        val projection = buildList {
            add(MediaStore.Audio.Media._ID)
            add(MediaStore.Audio.Media.TITLE)
            add(MediaStore.Audio.Media.ARTIST)
            add(MediaStore.Audio.Media.ALBUM)
            add(MediaStore.Audio.Media.ALBUM_ID)
            add(MediaStore.Audio.Media.DURATION)
            add(MediaStore.Audio.Media.SIZE)
            add(MediaStore.Audio.Media.DATE_MODIFIED)
            add(MediaStore.Audio.Media.DATE_ADDED)
            add(MediaStore.Audio.Media.TRACK)
            add(MediaStore.Audio.Media.YEAR)
            add(MediaStore.Audio.Media.MIME_TYPE)
            add(MediaStore.Audio.Media.DISPLAY_NAME)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                add(MediaStore.Audio.Media.RELATIVE_PATH)
                add(MediaStore.Audio.Media.VOLUME_NAME)
            } else {
                @Suppress("DEPRECATION")
                add(MediaStore.Audio.Media.DATA)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                add(MediaStore.Audio.Media.ALBUM_ARTIST)
                add(MediaStore.Audio.Media.DISC_NUMBER)
                add(MediaStore.Audio.Media.GENRE)
            }
        }.toTypedArray()

        val selection = "${MediaStore.Audio.Media.IS_MUSIC} != 0 OR ${MediaStore.Audio.Media.DURATION} > 0"
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                projection,
                selection,
                null,
                "${MediaStore.Audio.Media.DATE_ADDED} DESC"
            )?.use { cursor ->
                val idCol = cursor.getColumnIndex(MediaStore.Audio.Media._ID)
                val titleCol = cursor.getColumnIndex(MediaStore.Audio.Media.TITLE)
                val artistCol = cursor.getColumnIndex(MediaStore.Audio.Media.ARTIST)
                val albumCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM)
                val albumIdCol = cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
                val durCol = cursor.getColumnIndex(MediaStore.Audio.Media.DURATION)
                val sizeCol = cursor.getColumnIndex(MediaStore.Audio.Media.SIZE)
                val modCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
                val addCol = cursor.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
                val trackCol = cursor.getColumnIndex(MediaStore.Audio.Media.TRACK)
                val yearCol = cursor.getColumnIndex(MediaStore.Audio.Media.YEAR)
                val mimeCol = cursor.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
                val nameCol = cursor.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
                val relCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
                } else -1
                val volCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.VOLUME_NAME)
                } else -1
                @Suppress("DEPRECATION")
                val dataCol = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.DATA)
                } else -1
                val albumArtistCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.ALBUM_ARTIST)
                } else -1
                val discCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.DISC_NUMBER)
                } else -1
                val genreCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    cursor.getColumnIndex(MediaStore.Audio.Media.GENRE)
                } else -1

                while (cursor.moveToNext()) {
                    if (idCol < 0) continue
                    val mediaId = cursor.getLong(idCol)
                    val contentUri = ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, mediaId).toString()
                    val displayName = if (nameCol >= 0) cursor.getString(nameCol) else null
                    val rawTitle = if (titleCol >= 0) cursor.getString(titleCol)?.trim() else null
                    val title = rawTitle?.takeIf { it.isNotEmpty() }
                        ?: displayName?.substringBeforeLast('.')?.takeIf { it.isNotEmpty() }
                        ?: "Track $mediaId"
                    val artist = (if (artistCol >= 0) cursor.getString(artistCol)?.trim() else null)
                        ?.takeIf { it.isNotEmpty() && it != "<unknown>" } ?: "Unknown Artist"
                    val album = (if (albumCol >= 0) cursor.getString(albumCol)?.trim() else null)
                        ?.takeIf { it.isNotEmpty() } ?: "Unknown Album"
                    val albumId = if (albumIdCol >= 0 && !cursor.isNull(albumIdCol)) cursor.getLong(albumIdCol) else null
                    val coverUri = albumId?.takeIf { it > 0L }?.let {
                        ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), it).toString()
                    }
                    val durationMs = if (durCol >= 0 && !cursor.isNull(durCol)) cursor.getLong(durCol) else 0L
                    val durationSec = (durationMs / 1000.0).takeIf { it > 0.0 } ?: 0.0
                    if (durationSec <= 0.0) continue
                    val fileSize = if (sizeCol >= 0 && !cursor.isNull(sizeCol)) cursor.getLong(sizeCol).takeIf { it >= 0L } else null
                    val lastModifiedMs = if (modCol >= 0 && !cursor.isNull(modCol)) cursor.getLong(modCol).takeIf { it > 0L }?.let { it * 1000L } else null
                    val addedAtMs = if (addCol >= 0 && !cursor.isNull(addCol)) cursor.getLong(addCol).takeIf { it > 0L }?.let { it * 1000L } ?: lastModifiedMs else lastModifiedMs
                    val rawTrack = if (trackCol >= 0 && !cursor.isNull(trackCol)) cursor.getInt(trackCol) else 0
                    val rawDisc = if (discCol >= 0 && !cursor.isNull(discCol)) cursor.getInt(discCol) else 0
                    val trackNum = when {
                        rawTrack >= 1000 -> (rawTrack % 1000).takeIf { it > 0 }
                        rawTrack > 0 -> rawTrack
                        else -> null
                    }
                    val discNum = when {
                        rawDisc > 0 -> rawDisc
                        rawTrack >= 1000 -> (rawTrack / 1000).takeIf { it > 0 }
                        else -> null
                    }
                    val year = if (yearCol >= 0 && !cursor.isNull(yearCol)) cursor.getInt(yearCol).takeIf { it > 0 }?.toString() else null
                    val mime = if (mimeCol >= 0) cursor.getString(mimeCol) else null
                    val albumArtist = if (albumArtistCol >= 0) cursor.getString(albumArtistCol)?.trim()?.takeIf { it.isNotEmpty() } else null
                    val genre = if (genreCol >= 0) cursor.getString(genreCol)?.trim()?.takeIf { it.isNotEmpty() } else null

                    val relDir = if (relCol >= 0) cursor.getString(relCol)?.replace('\\', '/')?.trim('/') else null
                    val vol = if (volCol >= 0) cursor.getString(volCol) else null
                    val dataPath = if (dataCol >= 0) cursor.getString(dataCol) else null
                    val location = StorageLocation.ofMediaStore(vol, relDir, displayName)
                        ?: StorageLocation.ofPath(dataPath)
                        ?: "mediastore:$mediaId"
                    val relativePath = when {
                        !relDir.isNullOrEmpty() && !displayName.isNullOrEmpty() -> "$relDir/$displayName"
                        !displayName.isNullOrEmpty() -> displayName
                        !dataPath.isNullOrEmpty() -> dataPath.trimStart('/')
                        else -> null
                    }

                    val track = CoreTrackView(
                        id = "local:mediastore:$mediaId",
                        title = title,
                        artist = artist,
                        artists = listOf(artist),
                        album = album,
                        albumId = albumId?.toString(),
                        albumArtist = albumArtist,
                        source = contentUri,
                        cover = coverUri,
                        duration = durationSec,
                        size = fileSize,
                        format = audioFormat(mime, displayName),
                        discNumber = discNum,
                        trackNumber = trackNum,
                        releaseDate = year,
                        genre = genre,
                        addedAt = addedAtMs,
                        relativePath = relativePath
                    )
                    tracks += track
                    tracksByLocation[location] = track
                    entries[location] = MediaStoreAudioEntry(
                        track = track,
                        sourceKey = location,
                        fileSize = fileSize,
                        lastModifiedMs = lastModifiedMs ?: addedAtMs
                    )
                }
            }
        }

        MediaStoreScanResult(
            entriesByLocation = entries,
            tracksByLocation = tracksByLocation,
            tracks = tracks,
            usedMediaStore = true,
            permissionGranted = true
        )
    }
}
