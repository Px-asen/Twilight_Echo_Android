package com.twilightecho.android.adapters

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.twilightecho.android.adapters.db.LocalLibraryRepository
import com.twilightecho.android.adapters.db.TwilightLocalDatabase
import com.twilightecho.android.coreclient.AudioFileMetadata
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class HybridLibraryScannerTest {

    private lateinit var context: Context
    private lateinit var db: TwilightLocalDatabase
    private lateinit var repo: LocalLibraryRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = TwilightLocalDatabase.createInMemory(context)
        repo = LocalLibraryRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private class CountingReader(
        private val headers: Map<String, AudioHeader>,
        private val tags: Map<String, FileTags>,
        private val nativeMeta: Map<String, AudioFileMetadata> = emptyMap()
    ) : FolderReader {
        var headerProbeCount = 0
        var tagProbeCount = 0
        var nativeProbeCount = 0

        override fun uri(file: ListedFile): String = "content://tree/doc/${file.documentId}"
        override fun bytes(file: ListedFile): ByteArray = ByteArray(0)
        override fun header(file: ListedFile): AudioHeader? {
            headerProbeCount++
            return headers[file.name]
        }
        override fun tags(file: ListedFile): FileTags? {
            tagProbeCount++
            return tags[file.name]
        }
        override fun nativeMetadata(file: ListedFile): AudioFileMetadata? {
            nativeProbeCount++
            return nativeMeta[file.name]
        }
    }

    @Test
    fun `incremental scan skips probing unchanged files, updates lrc URI, and prunes deleted files`() = runTest {
        val songA = ListedFile("primary:Music/Album/A.flac", "A.flac", size = 10_000L, lastModified = 1_000_000L)
        val songB = ListedFile("primary:Music/Album/B.mp3", "B.mp3", size = 5_000L, lastModified = 2_000_000L)

        val reader1 = CountingReader(
            headers = mapOf("A.flac" to AudioHeader(200.0, 96000, 24), "B.mp3" to AudioHeader(180.0, 44100, null)),
            tags = mapOf(
                "A.flac" to FileTags(title = "Track A", artist = "Artist 1", album = "Album 1"),
                "B.mp3" to FileTags(title = "Track B", artist = "Artist 1", album = "Album 1")
            ),
            nativeMeta = mapOf("A.flac" to AudioFileMetadata(embeddedLyrics = "[00:05.00]Line 1", replayGainTrackGainDb = -4.2))
        )

        val folder1 = ListedFolder("Music/Album", listOf(songA, songB))
        val scan1 = HybridLibraryScanner.scanIncremental(listOf(ListedFolderEntry(folder1, reader1)))
        assertEquals(2, scan1.tracks.size)
        assertEquals(2, scan1.probedFileCount)
        assertEquals(0, scan1.cachedFileCount)
        assertEquals(2, reader1.headerProbeCount)
        assertEquals(-4.2, scan1.tracks.first { it.title == "Track A" }.replayGainTrackGainDb!!, 0.001)
        assertTrue(scan1.tracks.first { it.title == "Track A" }.hasEmbeddedLyrics)

        repo.syncScanResults(
            tracks = scan1.tracks,
            sourceKeyForTrack = { track ->
                if (track.title == "Track A") StorageLocation.ofDocument(songA.documentId)
                else StorageLocation.ofDocument(songB.documentId)
            },
            lastModifiedForTrack = { it.addedAt }
        )

        // Scan 2: unchanged audio files + newly added sibling A.lrc -> 0 probes, lrc attached!
        val lrcA = ListedFile("primary:Music/Album/A.lrc", "A.lrc", size = 128L, lastModified = 3_000_000L)
        val reader2 = CountingReader(emptyMap(), emptyMap())
        val folder2 = ListedFolder("Music/Album", listOf(songA, songB, lrcA))
        val fingerprints2 = repo.getTrackFingerprints()
        val scan2 = HybridLibraryScanner.scanIncremental(
            folderEntries = listOf(ListedFolderEntry(folder2, reader2)),
            previousFingerprints = fingerprints2
        )
        assertEquals(2, scan2.tracks.size)
        assertEquals(0, scan2.probedFileCount)
        assertEquals(2, scan2.cachedFileCount)
        assertEquals(0, reader2.headerProbeCount)
        assertEquals(0, reader2.tagProbeCount)
        assertEquals(0, reader2.nativeProbeCount)
        assertEquals("content://tree/doc/primary:Music/Album/A.lrc", scan2.tracks.first { it.title == "Track A" }.localLyricsUri)

        // Scan 3: songB deleted, songA modified -> probes only songA (1 file), prunes songB (1 pruned)
        val songAModified = songA.copy(lastModified = 9_999_999L)
        val reader3 = CountingReader(
            headers = mapOf("A.flac" to AudioHeader(201.0, 96000, 24)),
            tags = mapOf("A.flac" to FileTags(title = "Track A Edited", artist = "Artist 1", album = "Album 1"))
        )
        val folder3 = ListedFolder("Music/Album", listOf(songAModified, lrcA))
        val scan3 = HybridLibraryScanner.scanIncremental(
            folderEntries = listOf(ListedFolderEntry(folder3, reader3)),
            previousFingerprints = fingerprints2
        )
        assertEquals(1, scan3.tracks.size)
        assertEquals("Track A Edited", scan3.tracks.single().title)
        assertEquals(1, scan3.probedFileCount)
        assertEquals(1, scan3.prunedTrackCount)
    }

    @Test
    fun `MediaStoreAudioScanner falls back gracefully to pure-SAF when disabled or permission ungranted`() = runTest {
        val scanner = MediaStoreAudioScanner(context)
        val disabled = scanner.scan(useMediaStoreFastIndex = false)
        assertFalse(disabled.usedMediaStore)
        assertTrue(disabled.tracks.isEmpty())

        // Without READ_MEDIA_AUDIO / READ_EXTERNAL_STORAGE granted in Robolectric default environment
        val ungranted = scanner.scan(useMediaStoreFastIndex = true)
        assertFalse(ungranted.usedMediaStore)
        assertFalse(ungranted.permissionGranted)
        assertTrue(ungranted.tracks.isEmpty())
    }

    @Test
    fun `MusicFolders songs attaches sibling lrc URI to FolderSongs and MediaStore tracks`() {
        val msTrack = com.twilightecho.android.coreclient.CoreTrackView(
            id = "ms-1",
            title = "MediaStore Song",
            source = "content://media/external/audio/media/1",
            duration = 180.0
        )
        val reader = CountingReader(
            headers = mapOf("Local.flac" to AudioHeader(120.0, 44100, 16)),
            tags = mapOf("Local.flac" to FileTags(title = "Local"))
        )
        val files = listOf(
            ListedFile("primary:Music/Ms.flac", "Ms.flac", 1000L, 100L),
            ListedFile("primary:Music/Ms.lrc", "Ms.lrc", 100L, 100L),
            ListedFile("primary:Music/Local.flac", "Local.flac", 1000L, 100L),
            ListedFile("primary:Music/Local.lrc", "Local.lrc", 100L, 100L)
        )
        val result = MusicFolders.songs(
            folder = ListedFolder("Music", files),
            mediaStore = mapOf("primary:music/ms.flac" to msTrack),
            reader = reader
        )
        assertEquals("content://tree/doc/primary:Music/Ms.lrc", result.lyricsUris["ms-1"])
        val localTrack = result.tracks.single()
        assertEquals("content://tree/doc/primary:Music/Local.lrc", localTrack.localLyricsUri)
        assertEquals("Music/Local.flac", localTrack.relativePath)

        val merged = result.over(listOf(msTrack))
        assertNotNull(merged.first { it.id == "ms-1" }.localLyricsUri)
    }

    @Test
    fun `scanIncremental clears deleted folder cover on unchanged tracks while keeping embedded or MediaStore covers`() {
        val songA = ListedFile("primary:Music/Album/A.flac", "A.flac", size = 10_000L, lastModified = 1_000_000L)
        val coverFile = ListedFile("primary:Music/Album/cover.jpg", "cover.jpg", size = 500L, lastModified = 1_000_000L)
        val folderWithCover = ListedFolder("Music/Album", listOf(songA, coverFile))
        val reader = CountingReader(
            headers = mapOf("A.flac" to AudioHeader(200.0, 44100, 16)),
            tags = mapOf("A.flac" to FileTags(title = "Song A"))
        )

        val scan1 = HybridLibraryScanner.scanIncremental(listOf(ListedFolderEntry(folderWithCover, reader)))
        val track1 = scan1.tracks.single()
        assertEquals("content://tree/doc/primary:Music/Album/cover.jpg", track1.cover)

        // Delete cover.jpg while keeping A.flac unmodified
        val fp = mapOf(
            StorageLocation.ofDocument(songA.documentId) to com.twilightecho.android.adapters.db.TrackFingerprint(
                sourceKey = StorageLocation.ofDocument(songA.documentId),
                fileSize = songA.size,
                lastModifiedMs = songA.lastModified,
                tracks = listOf(track1)
            )
        )
        val scan2 = HybridLibraryScanner.scanIncremental(
            folderEntries = listOf(ListedFolderEntry(ListedFolder("Music/Album", listOf(songA)), reader)),
            previousFingerprints = fp
        )
        assertEquals(null, scan2.tracks.single().cover)

        // Embedded/data or MediaStore covers still survive
        val fpEmbedded = mapOf(
            StorageLocation.ofDocument(songA.documentId) to com.twilightecho.android.adapters.db.TrackFingerprint(
                sourceKey = StorageLocation.ofDocument(songA.documentId),
                fileSize = songA.size,
                lastModifiedMs = songA.lastModified,
                tracks = listOf(track1.copy(cover = "content://media/external/audio/albumart/99"))
            )
        )
        val scan3 = HybridLibraryScanner.scanIncremental(
            folderEntries = listOf(ListedFolderEntry(ListedFolder("Music/Album", listOf(songA)), reader)),
            previousFingerprints = fpEmbedded
        )
        assertEquals("content://media/external/audio/albumart/99", scan3.tracks.single().cover)
    }

    @Test
    fun `scanAndSync preserves imported tracks with existing files and prunes imported tracks whose files were deleted`() = runTest {
        val importDir = java.io.File(context.filesDir, "imported-music").apply { mkdirs() }
        val aliveFile = java.io.File(importDir, "alive.flac").apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
        val deletedFile = java.io.File(importDir, "deleted.flac").apply { writeBytes(byteArrayOf(5, 6, 7, 8)) }

        val aliveTrack = com.twilightecho.android.coreclient.CoreTrackView(
            id = "local:imported:alive123",
            title = "Imported Alive",
            source = aliveFile.toURI().toString(),
            duration = 120.0,
            relativePath = "imported-music/alive.flac"
        )
        val deletedTrack = com.twilightecho.android.coreclient.CoreTrackView(
            id = "local:imported:gone456",
            title = "Imported Gone",
            source = deletedFile.absolutePath,
            duration = 90.0,
            relativePath = "imported-music/deleted.flac"
        )
        repo.upsertTracks(listOf(aliveTrack, deletedTrack))
        assertTrue(deletedFile.delete())

        val result = HybridLibraryScanner.scanAndSync(
            safScanner = AndroidMusicFolderScanner(context),
            mediaStoreScanner = MediaStoreAudioScanner(context),
            repository = repo,
            useMediaStoreFastIndex = false
        )
        assertEquals(1, result.prunedTrackCount)
        val remaining = repo.getAllTracks()
        assertEquals(listOf("local:imported:alive123"), remaining.map { it.id })
        aliveFile.delete()
    }
}
