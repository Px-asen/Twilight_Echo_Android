package com.twilightecho.android.adapters.db

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.twilightecho.android.coreclient.CollectionSort
import com.twilightecho.android.coreclient.CollectionSortField
import com.twilightecho.android.coreclient.CoreTrackView
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class LocalLibraryRepositoryTest {

    private lateinit var db: TwilightLocalDatabase
    private lateinit var repo: LocalLibraryRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = TwilightLocalDatabase.createInMemory(context)
        repo = LocalLibraryRepository(db)
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun track(
        id: String,
        title: String,
        artist: String = "Artist",
        album: String = "Album",
        albumArtist: String? = null,
        genre: String? = null,
        relPath: String? = null,
        disc: Int? = null,
        trackNum: Int? = null,
        addedAt: Long? = null,
        embeddedLyrics: String? = null
    ) = CoreTrackView(
        id = id,
        title = title,
        artist = artist,
        artists = listOf(artist),
        album = album,
        albumArtist = albumArtist,
        source = "content://tree/doc/$id",
        duration = 210.0,
        size = 5_000_000L,
        format = "FLAC",
        discNumber = disc,
        trackNumber = trackNum,
        genre = genre,
        addedAt = addedAt,
        relativePath = relPath,
        hasEmbeddedLyrics = !embeddedLyrics.isNullOrBlank(),
        embeddedLyricsText = embeddedLyrics
    )

    @Test
    fun `searchTracks supports Chinese, full Pinyin spaced and joined, initials, and LIKE substring fallback`() = runTest {
        val tracks = listOf(
            track("t1", "夜曲", artist = "周杰伦", album = "十一月的萧邦", genre = "Pop", relPath = "Music/Jay/夜曲.flac"),
            track("t2", "江南", artist = "林俊杰", album = "第二天堂", genre = "Pop", relPath = "Music/JJ/江南.flac"),
            track("t3", "Nocturne in E-Flat", artist = "Chopin", album = "Classical", genre = "Classical", relPath = "Music/Classical/Nocturne.flac")
        )
        repo.syncScanResults(tracks)

        assertEquals(listOf("t1"), repo.searchTracks("夜曲").map { it.id })
        assertEquals(listOf("t1"), repo.searchTracks("ye qu").map { it.id })
        assertEquals(listOf("t1"), repo.searchTracks("yequ").map { it.id })
        assertEquals(listOf("t1"), repo.searchTracks("zjl").map { it.id })
        assertEquals(listOf("t1"), repo.searchTracks("zhoujielun").map { it.id })
        // Mid-word Chinese character LIKE fallback (unicode61 treats "夜曲" as single token)
        assertEquals(listOf("t1"), repo.searchTracks("曲").map { it.id })
        assertEquals(listOf("t2"), repo.searchTracks("ljj").map { it.id })
        assertEquals(listOf("t3"), repo.searchTracks("chopin").map { it.id })
    }

    @Test
    fun `updating track title updates FTS4 index cleanly`() = runTest {
        val t1 = track("t1", "旧歌名", artist = "歌手甲", relPath = "Music/a.flac")
        repo.syncScanResults(listOf(t1))
        assertEquals(listOf("t1"), repo.searchTracks("jgm").map { it.id })

        repo.upsertTrack(t1.copy(title = "新标题"))
        assertTrue(repo.searchTracks("jgm").isEmpty())
        assertEquals(listOf("t1"), repo.searchTracks("xbt").map { it.id })
        assertEquals(listOf("t1"), repo.searchTracks("新标题").map { it.id })
    }

    @Test
    fun `smart groups recordPlay, recordSkip, ratingHalfStars and queries work`() = runTest {
        val t1 = track("t1", "Track 1", addedAt = 1000L)
        val t2 = track("t2", "Track 2", addedAt = 2000L)
        val t3 = track("t3", "Track 3", addedAt = 3000L)
        repo.syncScanResults(listOf(t1, t2, t3))

        repo.recordPlay("t1", playedAtMs = 10_000L)
        repo.recordPlay("t1", playedAtMs = 20_000L)
        repo.recordPlay("t2", playedAtMs = 30_000L)
        repo.recordSkip("t3")
        repo.setTrackRating("t2", 4.5)
        repo.setTrackRating("t1", 3.0)

        val stats1 = repo.getPlayStats("t1")!!
        assertEquals(2, stats1.playCount)
        assertEquals(20_000L, stats1.lastPlayedAtMs)
        assertEquals(6, stats1.ratingHalfStars)

        val stats3 = repo.getPlayStats("t3")!!
        assertEquals(1, stats3.skipCount)
        assertEquals(0, stats3.playCount)

        val groups = repo.getSmartGroups()
        assertEquals(listOf("t2", "t1"), groups.recentlyPlayed.map { it.id })
        assertEquals(listOf("t1", "t2"), groups.mostPlayed.map { it.id })
        assertEquals(listOf("t2"), groups.topRated.map { it.id })
    }

    @Test
    fun `folders flat, hierarchical tree, albums, artists, genres and ReplayGain cache merge`() = runTest {
        val t1 = track("t1", "Song A", artist = "A", album = "Alb1", genre = "Rock", relPath = "Music/Rock/Alb1/01.flac", disc = 1, trackNum = 1, addedAt = 100L, embeddedLyrics = "[00:01.00]Hello")
        val t2 = track("t2", "Song B", artist = "A", album = "Alb1", genre = "Rock", relPath = "Music/Rock/Alb1/02.flac", disc = 2, trackNum = 1, addedAt = 200L)
        val t3 = track("t3", "Song C", artist = "B", album = "Alb2", genre = "Jazz", relPath = "Music/Jazz/01.flac", addedAt = 300L)
        repo.syncScanResults(listOf(t1, t2, t3))

        // ReplayGain cache save & merge
        val sourceKey = LocalLibraryRepository.defaultSourceKeyForTrack(t1)
        repo.saveReplayGain(
            ReplayGainCacheEntity(
                cacheKey = sourceKey,
                sourceKey = sourceKey,
                fileSize = t1.size,
                lastModifiedMs = t1.addedAt,
                replayGainTrackGainDb = -6.4,
                replayGainAlbumGainDb = -5.8,
                measuredIntegratedLufs = -11.6,
                measuredTruePeakDb = -0.3,
                measuredAtMs = 5000L
            )
        )
        val loadedT1 = repo.getTrackById("t1")!!
        assertEquals(-6.4, loadedT1.replayGainTrackGainDb!!, 0.001)
        assertEquals(-11.6, loadedT1.measuredIntegratedLufs!!, 0.001)
        assertEquals("[00:01.00]Hello", repo.getEmbeddedLyrics("t1"))

        assertEquals(2, repo.getAlbums().size)
        assertEquals(2, repo.getArtists().size)
        assertEquals(2, repo.getGenres().size)
        assertEquals(listOf("t3", "t2", "t1"), repo.getRecentlyAdded(3).map { it.id })

        val flatFolders = repo.getFoldersFlat()
        assertEquals(listOf("Music/Jazz", "Music/Rock/Alb1"), flatFolders.map { it.folderPath })

        val tree = repo.getFolderTree()
        assertEquals(1, tree.size)
        assertEquals("Music", tree[0].name)
        assertEquals(3, tree[0].totalTrackCount)
        assertEquals(listOf("Jazz", "Rock"), tree[0].children.map { it.name })

        assertEquals(listOf("t1", "t2"), repo.getTracksInFolder("Music/Rock/Alb1", includeSubfolders = false).map { it.id })
        assertEquals(listOf("t1", "t2"), repo.getTracksInFolder("Music/Rock", includeSubfolders = true).map { it.id })

        val sortedByTitleDesc = repo.getAllTracks(CollectionSort(CollectionSortField.TITLE, descending = true))
        assertEquals(listOf("t3", "t2", "t1"), sortedByTitleDesc.map { it.id })
    }

    @Test
    fun `PinyinSearchHelper initialLetterOf and matchesQuery work accurately`() {
        assertEquals('Z', PinyinSearchHelper.initialLetterOf("周杰伦"))
        assertEquals('N', PinyinSearchHelper.initialLetterOf("Nocturne"))
        assertEquals('#', PinyinSearchHelper.initialLetterOf("1989"))
        assertEquals('#', PinyinSearchHelper.initialLetterOf("   "))

        val t = track("id", "晴天", artist = "周杰伦", album = "叶惠美")
        assertTrue(PinyinSearchHelper.matchesQuery(t, "qingtian"))
        assertTrue(PinyinSearchHelper.matchesQuery(t, "qt"))
        assertTrue(PinyinSearchHelper.matchesQuery(t, "yhm"))
        assertFalse(PinyinSearchHelper.matchesQuery(t, "xyz"))
    }

    @Test
    fun `notifyTracksEdited emits editedTrackIds and increments artworkVersion`() = runTest {
        assertEquals(0L, repo.artworkVersion.value)
        var emitted: Set<String>? = null
        val job = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            emitted = repo.editedTrackIds.first()
        }
        repo.notifyTracksEdited(setOf("t1", "t2"), artworkChanged = true)
        job.join()
        assertEquals(1L, repo.artworkVersion.value)
        assertEquals(setOf("t1", "t2"), emitted)
    }

    @Test
    fun `CUE sub-tracks retain per-track ReplayGain after syncScanResults rescans`() = runTest {
        val sharedFileUri = "content://tree/doc/live.flac"
        val range1 = com.twilightecho.android.coreclient.CueRange(0.0, 180.0)
        val range2 = com.twilightecho.android.coreclient.CueRange(180.0, 400.0)
        val cue1 = CoreTrackView(
            id = "local:cue:live:1",
            title = "Track 01",
            artist = "Live Artist",
            album = "Live Album",
            source = com.twilightecho.android.coreclient.CueSource.encode(sharedFileUri, range1),
            duration = 180.0,
            size = 50_000_000L,
            addedAt = 1_000L,
            cueRange = range1
        )
        val cue2 = CoreTrackView(
            id = "local:cue:live:2",
            title = "Track 02",
            artist = "Live Artist",
            album = "Live Album",
            source = com.twilightecho.android.coreclient.CueSource.encode(sharedFileUri, range2),
            duration = 220.0,
            size = 50_000_000L,
            addedAt = 1_000L,
            cueRange = range2
        )
        repo.syncScanResults(listOf(cue1, cue2))

        // ReplayGainScanner isolates CUE entries with cacheKey = track.id and sourceKey = track.id
        repo.saveReplayGainBatch(
            listOf(
                ReplayGainCacheEntity(
                    cacheKey = cue1.id,
                    sourceKey = cue1.id,
                    fileSize = cue1.size,
                    lastModifiedMs = cue1.addedAt,
                    replayGainTrackGainDb = -8.0,
                    replayGainAlbumGainDb = -7.5,
                    measuredIntegratedLufs = -10.0,
                    measuredAtMs = 2_000L
                ),
                ReplayGainCacheEntity(
                    cacheKey = cue2.id,
                    sourceKey = cue2.id,
                    fileSize = cue2.size,
                    lastModifiedMs = cue2.addedAt,
                    replayGainTrackGainDb = -4.5,
                    replayGainAlbumGainDb = -7.5,
                    measuredIntegratedLufs = -13.5,
                    measuredAtMs = 2_000L
                )
            )
        )

        // Simulate folder rescan producing fresh CoreTrackViews with null ReplayGain fields
        repo.syncScanResults(listOf(cue1, cue2))

        val loadedAll = repo.getAllTracks().associateBy { it.id }
        assertEquals(-8.0, loadedAll.getValue(cue1.id).replayGainTrackGainDb!!, 0.001)
        assertEquals(-4.5, loadedAll.getValue(cue2.id).replayGainTrackGainDb!!, 0.001)
        assertEquals(-8.0, repo.getTrackById(cue1.id)!!.replayGainTrackGainDb!!, 0.001)
        assertEquals(-4.5, repo.getTrackById(cue2.id)!!.replayGainTrackGainDb!!, 0.001)
        assertEquals(-8.0, repo.applyReplayGainToTrack(cue1).replayGainTrackGainDb!!, 0.001)
        assertEquals(-4.5, repo.applyReplayGainToTrack(cue2).replayGainTrackGainDb!!, 0.001)
        assertNotNull(repo.getCachedReplayGain(cue1.id, cue1.size, cue1.addedAt))
        val fps = repo.getTrackFingerprints().getValue(sharedFileUri).tracks.associateBy { it.id }
        assertEquals(-8.0, fps.getValue(cue1.id).replayGainTrackGainDb!!, 0.001)
        assertEquals(-4.5, fps.getValue(cue2.id).replayGainTrackGainDb!!, 0.001)
    }

    @Test
    fun `root relativePath without slash does not create filename folder`() = runTest {
        val rootSong = track("root-1", "Root Song", album = "Root Album", relPath = "RootSong.flac")
        val nestedSong = track("nested-1", "Nested Song", album = "Nested Album", relPath = "Music/Nested.flac")
        repo.syncScanResults(listOf(rootSong, nestedSong))

        val flatFolders = repo.getFoldersFlat()
        assertEquals(listOf("Music"), flatFolders.map { it.folderPath })
        val tree = repo.getFolderTree()
        assertEquals(listOf("Music"), tree.map { it.name })
        assertEquals(listOf("root-1"), repo.getTracksInFolder("").map { it.id })
    }

    @Test
    fun `syncScanResults prunes stale folders even when active folder count exceeds 500`() = runTest {
        val initialTracks = (1..520).map { idx ->
            track("t-$idx", "Song $idx", relPath = "Folder$idx/song.flac")
        }
        repo.syncScanResults(initialTracks)
        assertEquals(520, db.folderDao().getAll().size)

        val reducedTracks = (1..510).map { idx ->
            track("t-$idx", "Song $idx", relPath = "Folder$idx/song.flac")
        }
        repo.syncScanResults(reducedTracks)
        val remainingPaths = db.folderDao().getAllPaths().toSet()
        assertEquals(510, remainingPaths.size)
        assertFalse("Folder520" in remainingPaths)
        assertTrue("Folder510" in remainingPaths)
    }

    @Test
    fun `searchTracks paginates deduplicated FTS, LIKE, and Pinyin matches consistently`() = runTest {
        val tracks = (1..5).map { idx ->
            track("p-$idx", "晴天$idx", artist = "歌手$idx", relPath = "Music/$idx.flac")
        }
        repo.syncScanResults(tracks)

        val all = repo.searchTracks("晴天", limit = 10, offset = 0)
        assertEquals(5, all.size)

        val page1 = repo.searchTracks("晴天", limit = 2, offset = 0)
        val page2 = repo.searchTracks("晴天", limit = 2, offset = 2)
        val page3 = repo.searchTracks("晴天", limit = 2, offset = 4)
        val page4 = repo.searchTracks("晴天", limit = 2, offset = 5)

        assertEquals(2, page1.size)
        assertEquals(2, page2.size)
        assertEquals(1, page3.size)
        assertTrue(page4.isEmpty())
        assertEquals(all.map { it.id }, (page1 + page2 + page3).map { it.id })
    }
}
