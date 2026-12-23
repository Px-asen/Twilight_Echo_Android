package com.twilightecho.android.adapters

import com.twilightecho.android.adapters.db.LocalLibraryRepository
import com.twilightecho.android.adapters.db.TrackFingerprint
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.coreclient.CueSheets
import com.twilightecho.android.coreclient.CueSkip
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class HybridScanResult(
    val tracks: List<CoreTrackView>,
    val skipped: List<CueSkip> = emptyList(),
    val skippedFiles: List<MusicFileSkip> = emptyList(),
    val unreadableFolders: List<MusicFolder> = emptyList(),
    val probedFileCount: Int = 0,
    val cachedFileCount: Int = 0,
    val prunedTrackCount: Int = 0,
    val usedMediaStore: Boolean = false
)

/**
 * Incremental hybrid scanner joining optional MediaStore fast-index entries with SAF folders via [StorageLocation].
 *
 * Files whose `(sourceKey, fileSize, lastModifiedMs)` fingerprint matches [previousFingerprints] skip
 * `AudioHeaderProbe` / `MediaMetadataRetriever` / `NativeAudioMetadataReader` probing while still updating
 * sibling `.lrc` / folder cover associations and pruning deleted files.
 */
object HybridLibraryScanner {

    private val COVER_NAMES = listOf("cover", "folder", "front", "albumart")
    private val IMAGE_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp")

    fun scanIncremental(
        folderEntries: List<ListedFolderEntry>,
        mediaStoreEntries: Map<String, MediaStoreAudioEntry> = emptyMap(),
        previousFingerprints: Map<String, TrackFingerprint> = emptyMap(),
        unreadableFolders: List<MusicFolder> = emptyList(),
        usedMediaStore: Boolean = false
    ): HybridScanResult {
        val mediaStoreTracksByLoc = mediaStoreEntries.mapValues { it.value.track }
        val parts = mutableListOf<FolderSongs>()
        var probedCount = 0
        var cachedCount = 0

        for (entry in folderEntries) {
            val folder = entry.folder
            val reader = entry.reader
            val visibleFiles = folder.files.filter { !it.name.startsWith(".") }
            val hasCueOrIso = visibleFiles.any {
                val ext = MusicFolders.extension(it.name)
                ext == "cue" || ext == "iso"
            }

            if (hasCueOrIso) {
                // Folders with CUE or SACD ISO need MusicFolders.songs to resolve sheet claims & area splits;
                // still track probe/cache telemetry for regular files where possible.
                val countingReader = CountingFolderReader(reader)
                val folderSongs = MusicFolders.songs(folder, mediaStoreTracksByLoc, countingReader)
                parts += folderSongs
                probedCount += countingReader.probedFiles.size
                continue
            }

            val images = visibleFiles.filter { MusicFolders.extension(it.name) in IMAGE_EXTENSIONS }
            val folderCover = COVER_NAMES.firstNotNullOfOrNull { name ->
                images.firstOrNull { MusicFolders.baseName(it.name) == name }
            }
            val lrcByBase = visibleFiles
                .filter { MusicFolders.extension(it.name) == "lrc" }
                .associate { MusicFolders.baseName(it.name) to reader.uri(it) }

            val reusedTracks = mutableListOf<CoreTrackView>()
            val uncachedFiles = mutableListOf<ListedFile>()
            val covers = mutableMapOf<String, String>()
            val lyricsUris = mutableMapOf<String, String>()

            for (file in visibleFiles) {
                val ext = MusicFolders.extension(file.name)
                if (ext !in CueSheets.AUDIO_EXTENSIONS && ext !in setOf("dsf", "dff")) continue
                val sourceKey = StorageLocation.ofDocument(file.documentId)
                val cover = (images.firstOrNull { MusicFolders.baseName(it.name) == MusicFolders.baseName(file.name) } ?: folderCover)?.let(reader::uri)
                val lrcUri = lrcByBase[MusicFolders.baseName(file.name)]
                val relPath = "${folder.path}/${file.name}"

                val msEntry = mediaStoreEntries[sourceKey]
                if (msEntry != null) {
                    if (cover != null) covers[msEntry.track.id] = cover
                    if (lrcUri != null) lyricsUris[msEntry.track.id] = lrcUri
                    cachedCount++
                    continue
                }

                val prev = previousFingerprints[sourceKey]
                val isUnchanged = prev != null &&
                    file.size >= 0 &&
                    file.lastModified != null &&
                    prev.fileSize == file.size &&
                    prev.lastModifiedMs == file.lastModified &&
                    prev.tracks.isNotEmpty() &&
                    prev.tracks.none { it.cueRange != null }

                if (isUnchanged) {
                    cachedCount++
                    reusedTracks += prev!!.tracks.map { cachedTrack ->
                        cachedTrack.copy(
                            cover = cover ?: cachedTrack.cover?.takeIf {
                                it.startsWith("content://media/", ignoreCase = true) ||
                                    it.startsWith("data:", ignoreCase = true)
                            },
                            localLyricsUri = lrcUri,
                            relativePath = relPath
                        )
                    }
                } else {
                    uncachedFiles += file
                }
            }

            val probedPart = if (uncachedFiles.isNotEmpty()) {
                val countingReader = CountingFolderReader(reader)
                // Include images & lrc files alongside uncached audio files so MusicFolders finds covers & .lrc
                val subsetFiles = uncachedFiles + visibleFiles.filter {
                    val ext = MusicFolders.extension(it.name)
                    ext in IMAGE_EXTENSIONS || ext == "lrc"
                }
                val part = MusicFolders.songs(folder.copy(files = subsetFiles), mediaStoreTracksByLoc, countingReader)
                probedCount += countingReader.probedFiles.size
                part
            } else {
                FolderSongs()
            }

            parts += FolderSongs(
                tracks = reusedTracks + probedPart.tracks,
                replaced = probedPart.replaced,
                covers = covers + probedPart.covers,
                skipped = probedPart.skipped,
                skippedFiles = probedPart.skippedFiles,
                lyricsUris = lyricsUris + probedPart.lyricsUris
            )
        }

        val combined = FolderSongs.of(parts)
        val mergedTracks = combined.over(mediaStoreEntries.values.map { it.track })
        val activeIds = mergedTracks.mapTo(HashSet()) { it.id }
        val prevIds = previousFingerprints.values.flatMap { it.tracks }.mapTo(HashSet()) { it.id }
        val prunedCount = prevIds.count { it !in activeIds }

        return HybridScanResult(
            tracks = mergedTracks,
            skipped = combined.skipped,
            skippedFiles = combined.skippedFiles,
            unreadableFolders = unreadableFolders,
            probedFileCount = probedCount,
            cachedFileCount = cachedCount,
            prunedTrackCount = prunedCount,
            usedMediaStore = usedMediaStore
        )
    }

    /** Reads every new or changed file, so it leaves the caller's thread, which is the main thread for a user's scan. */
    suspend fun scanAndSync(
        safScanner: AndroidMusicFolderScanner,
        mediaStoreScanner: MediaStoreAudioScanner,
        repository: LocalLibraryRepository,
        useMediaStoreFastIndex: Boolean
    ): HybridScanResult = withContext(Dispatchers.IO) {
        val previousFingerprints = repository.getTrackFingerprints()
        val msResult = mediaStoreScanner.scan(useMediaStoreFastIndex)
        val collected = safScanner.collectFolders()

        val result = scanIncremental(
            folderEntries = collected.entries,
            mediaStoreEntries = msResult.entriesByLocation,
            previousFingerprints = previousFingerprints,
            unreadableFolders = collected.unreadable,
            usedMediaStore = msResult.usedMediaStore
        )

        val msById = msResult.entriesByLocation.values.associateBy { it.track.id }
        val safDocModifiedByTrackId = mutableMapOf<String, Long?>()
        val safDocKeyByTrackId = mutableMapOf<String, String>()
        for (entry in collected.entries) {
            val authority = entry.folder.authority
            for (file in entry.folder.files) {
                val trackId = com.twilightecho.android.coreclient.SafTrackIds.qualify(
                    MusicFolders.folderTrackId(file.documentId),
                    authority
                )
                safDocModifiedByTrackId[trackId] = file.lastModified
                safDocKeyByTrackId[trackId] = StorageLocation.ofDocument(file.documentId)
            }
        }

        val scannedIds = result.tracks.mapTo(HashSet()) { it.id }
        val preservedImportedTracks = previousFingerprints.values
            .flatMap { it.tracks }
            .filter { track ->
                track.id !in scannedIds && isImportedTrackAccessible(track, safScanner::isContentUriReadable)
            }
        val activeIds = scannedIds + preservedImportedTracks.mapTo(HashSet()) { it.id }
        repository.syncScanResults(
            tracks = result.tracks,
            activeIds = activeIds,
            sourceKeyForTrack = { track ->
                msById[track.id]?.sourceKey
                    ?: safDocKeyByTrackId[track.id]
                    ?: LocalLibraryRepository.defaultSourceKeyForTrack(track)
            },
            lastModifiedForTrack = { track ->
                msById[track.id]?.lastModifiedMs
                    ?: safDocModifiedByTrackId[track.id]
                    ?: track.addedAt
            }
        )
        val prevIds = previousFingerprints.values.flatMap { it.tracks }.mapTo(HashSet()) { it.id }
        result.copy(prunedTrackCount = prevIds.count { it !in activeIds })
    }

    internal fun isImportedTrackAccessible(
        track: CoreTrackView,
        isContentUriReadable: (String) -> Boolean = { true }
    ): Boolean {
        if (!track.id.startsWith("local:imported:")) return false
        val src = track.source?.trim().orEmpty()
        if (src.isEmpty()) return false
        return when {
            src.startsWith("file:", ignoreCase = true) -> {
                val file = runCatching { java.io.File(java.net.URI(src)) }.getOrNull()
                    ?: android.net.Uri.parse(src).path?.let { java.io.File(it) }
                file != null && file.isFile
            }
            src.startsWith("content:", ignoreCase = true) -> isContentUriReadable(src)
            else -> java.io.File(src).isFile
        }
    }

    private class CountingFolderReader(private val delegate: FolderReader) : FolderReader {
        val probedFiles = LinkedHashSet<String>()
        override fun uri(file: ListedFile): String = delegate.uri(file)
        override fun bytes(file: ListedFile): ByteArray = delegate.bytes(file)
        override fun header(file: ListedFile): AudioHeader? {
            probedFiles += file.documentId
            return delegate.header(file)
        }
        override fun tags(file: ListedFile): FileTags? {
            probedFiles += file.documentId
            return delegate.tags(file)
        }
        override fun nativeMetadata(file: ListedFile) = delegate.nativeMetadata(file)?.also {
            probedFiles += file.documentId
        }
    }
}
