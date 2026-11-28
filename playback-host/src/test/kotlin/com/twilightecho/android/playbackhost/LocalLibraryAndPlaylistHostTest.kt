package com.twilightecho.android.playbackhost

import com.twilightecho.android.adapters.LocalPlaylistMatcher
import com.twilightecho.android.adapters.LrcParser
import com.twilightecho.android.coreclient.CoreBookmarkView
import com.twilightecho.android.coreclient.CoreClient
import com.twilightecho.android.coreclient.CoreClientIdentity
import com.twilightecho.android.coreclient.CoreCollectionsView
import com.twilightecho.android.coreclient.CoreEqConfigView
import com.twilightecho.android.coreclient.CoreLibrarySearchPage
import com.twilightecho.android.coreclient.CorePhase
import com.twilightecho.android.coreclient.CorePlaylistImportResult
import com.twilightecho.android.coreclient.CorePlaylistView
import com.twilightecho.android.coreclient.CoreQueueWindowView
import com.twilightecho.android.coreclient.CoreResponseEnvelope
import com.twilightecho.android.coreclient.CoreResult
import com.twilightecho.android.coreclient.CoreSnapshot
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.coreclient.CoreTypedCommand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class LocalLibraryAndPlaylistHostTest {

    @Test
    fun stripEmbeddedLyricsForCoreRemovesBodyWhilePreservingFlagsAndReplayGain() {
        val raw = CoreTrackView(
            id = "track-1",
            title = "Song",
            source = "content://doc/1",
            relativePath = "Music/Album/Song.flac",
            hasEmbeddedLyrics = false,
            localLyricsUri = "content://doc/1.lrc",
            embeddedLyricsText = "[00:01.00]Secret lyrics",
            replayGainTrackGainDb = -4.2,
            replayGainAlbumGainDb = -5.1,
            measuredIntegratedLufs = -13.8,
            measuredTruePeakDb = -0.3
        )
        val stripped = raw.stripEmbeddedLyricsForCore()
        assertNull(stripped.embeddedLyricsText)
        assertTrue(stripped.hasEmbeddedLyrics)
        assertEquals("content://doc/1.lrc", stripped.localLyricsUri)
        assertEquals("Music/Album/Song.flac", stripped.relativePath)
        assertEquals(-4.2, stripped.replayGainTrackGainDb!!, 0.001)
        assertEquals(-5.1, stripped.replayGainAlbumGainDb!!, 0.001)
        assertEquals(-13.8, stripped.measuredIntegratedLufs!!, 0.001)
    }

    @Test
    fun playlistImportResolvesBareFilenameCollisionDirectlyAndDelegatesCleanImports() = runBlocking {
        val trackA = CoreTrackView(
            id = "t-a",
            title = "Track",
            relativePath = "Music/AlbumA/Track.flac",
            source = "content://a",
            duration = 200.0
        )
        val trackB = CoreTrackView(
            id = "t-b",
            title = "Track",
            relativePath = "Music/AlbumB/Track.flac",
            source = "content://b",
            duration = 310.0,
            embeddedLyricsText = "[00:01.00]Lyrics"
        )
        val trackUnique = CoreTrackView(
            id = "t-u",
            title = "Unique",
            relativePath = "Music/Unique/Unique.flac",
            source = "content://u",
            duration = 180.0
        )
        val library = listOf(trackA, trackB, trackUnique)

        // 1. Bare filename collision with duration disambiguation (310s -> trackB, NOT trackA!)
        val fake1 = RecordingCoreClient()
        val m3uCollision = """
            #EXTM3U
            #EXTINF:310,Track
            Track.flac
        """.trimIndent()
        val res1 = importLocalPlaylistViaHost(fake1, library, null, "Colliding.m3u", m3uCollision)
        assertTrue(res1.isSuccess)
        assertEquals(0, fake1.importDocumentCalls)
        assertEquals(1, fake1.createWithTracksCalls.size)
        assertEquals("Colliding", fake1.createWithTracksCalls.single().first)
        assertEquals(listOf("t-b"), fake1.createWithTracksCalls.single().second.map { it.id })
        assertNull(fake1.createWithTracksCalls.single().second.single().embeddedLyricsText)
        assertEquals(1, res1.getOrThrow().importedCount)

        // 2. Ambiguous bare filename without duration -> rejected cleanly without letting JS endsWith("/track.flac") mis-match
        val fake2 = RecordingCoreClient()
        val m3uAmbiguous = "Track.flac\n"
        val res2 = importLocalPlaylistViaHost(fake2, library, null, "Ambiguous.m3u8", m3uAmbiguous)
        assertTrue(res2.isSuccess)
        assertEquals(0, fake2.importDocumentCalls)
        assertEquals(1, fake2.createWithTracksCalls.size)
        assertTrue(fake2.createWithTracksCalls.single().second.isEmpty())
        assertEquals(0, res2.getOrThrow().importedCount)
        assertEquals(1, res2.getOrThrow().unresolvedEntries)

        // 3. Clean path with no bare-filename conflict -> delegates to importPlaylistDocument with stripped snapshots
        val fake3 = RecordingCoreClient()
        val plsClean = """
            [playlist]
            File1=Music/Unique/Unique.flac
            Title1=Unique
            Length1=180
        """.trimIndent()
        val res3 = importLocalPlaylistViaHost(fake3, library, null, "Clean.pls", plsClean)
        assertTrue(res3.isSuccess)
        assertEquals(1, fake3.importDocumentCalls)
        assertEquals(0, fake3.createWithTracksCalls.size)
        assertEquals(listOf("t-u"), fake3.lastResolvedTracks.map { it.id })

        // 4. Foreign path with single local filename candidate whose duration differs > 2.0s ->
        //    must bypass importPlaylistDocument so music-core.js fnHits.length===1 cannot falsely match it
        val fake4 = RecordingCoreClient()
        val m3uForeignDurationMismatch = """
            #EXTM3U
            #EXTINF:300,Completely Different Song
            C:\Other\Unique.flac
        """.trimIndent()
        val res4 = importLocalPlaylistViaHost(fake4, library, null, "ForeignMismatch.m3u", m3uForeignDurationMismatch)
        assertTrue(res4.isSuccess)
        assertEquals(0, fake4.importDocumentCalls)
        assertEquals(1, fake4.createWithTracksCalls.size)
        assertTrue(fake4.createWithTracksCalls.single().second.isEmpty())
        assertEquals(0, res4.getOrThrow().importedCount)
        assertEquals(1, res4.getOrThrow().unresolvedEntries)
    }

    @Test
    fun gbkAndUtf8BomLyricsPreserveWordsAndRomanization() {
        val enhancedLrc = "\uFEFF[00:10.00]<00:10.00>さ<00:10.50>く<00:11.00>ら\n[00:10.00][romaji]sa ku ra\n"
        val gbkBytes = enhancedLrc.removePrefix("\uFEFF").toByteArray(Charset.forName("GBK"))
        val (decoded, enc) = LocalPlaylistMatcher.decodeText(gbkBytes)
        assertEquals("gbk", enc)
        val view = LrcParser.parseLyricsDocument(decoded, trackId = "t1", source = "lrc")
        assertTrue(view.synced)
        assertEquals(1, view.lines.size)
        assertEquals("sa ku ra", view.lines.single().romanization)
        assertEquals(3, view.lines.single().words.size)

        val (decodedBom, encBom) = LocalPlaylistMatcher.decodeText(enhancedLrc.toByteArray(Charsets.UTF_8))
        assertEquals("utf-8-bom", encBom)
        assertFalse(decodedBom.startsWith("\uFEFF"))
    }

    private class RecordingCoreClient : CoreClient {
        override val identity = CoreClientIdentity.androidPrimaryClient("test")
        private val mutableSnapshot = MutableStateFlow<CoreSnapshot?>(
            CoreSnapshot(epoch = "e1", sequence = 1L, phase = CorePhase.READY)
        )
        override val snapshot: StateFlow<CoreSnapshot?> = mutableSnapshot
        override val queueWindow: StateFlow<CoreQueueWindowView> = MutableStateFlow(CoreQueueWindowView())

        var importDocumentCalls = 0
        var lastResolvedTracks: List<CoreTrackView> = emptyList()
        val createWithTracksCalls = mutableListOf<Pair<String, List<CoreTrackView>>>()
        val addWithSnapshotsCalls = mutableListOf<Pair<String, List<CoreTrackView>>>()

        private fun okEnvelope() = CoreResponseEnvelope(requestId = "r", epoch = "e1", ok = true)
        override suspend fun reconcileState() = CoreResult.Success(mutableSnapshot.value!!, "e1")
        override suspend fun executeCommand(command: CoreTypedCommand) = CoreResult.Success(JsonObject(emptyMap()), "e1")
        override suspend fun querySnapshot() = CoreResult.Success(mutableSnapshot.value!!, "e1")
        override suspend fun queryQueueWindow(offset: Int, limit: Int) = CoreResult.Success(CoreQueueWindowView(), "e1")
        override suspend fun syncLocalTracks(tracks: List<CoreTrackView>, merge: Boolean) = Result.success(okEnvelope())
        override suspend fun searchTracks(query: String) = Result.success(CoreLibrarySearchPage(query, 0, emptyList()))
        override suspend fun toggleFavorite(trackId: String) = Result.success(okEnvelope())
        override suspend fun addBookmark(trackId: String, positionSec: Double, label: String) = Result.success(okEnvelope())
        override suspend fun removeBookmark(bookmarkId: String) = Result.success(okEnvelope())
        override suspend fun queryCollections() = Result.success(CoreCollectionsView())
        override suspend fun listPlaylists() = Result.success(mutableSnapshot.value!!.playlists)
        override suspend fun createPlaylist(name: String, trackIds: List<String>) = Result.success(okEnvelope())
        override suspend fun createPlaylistWithTracks(name: String, tracks: List<CoreTrackView>): Result<CoreResponseEnvelope> {
            createWithTracksCalls += name to tracks
            val newId = "pl-${createWithTracksCalls.size}"
            val updated = mutableSnapshot.value!!.playlists + CorePlaylistView(newId, name, tracks.map { it.id })
            mutableSnapshot.value = mutableSnapshot.value!!.copy(playlists = updated)
            return Result.success(okEnvelope())
        }
        override suspend fun deletePlaylist(playlistId: String) = Result.success(okEnvelope())
        override suspend fun renamePlaylist(playlistId: String, name: String) = Result.success(okEnvelope())
        override suspend fun addTracksToPlaylist(playlistId: String, trackIds: List<String>) = Result.success(okEnvelope())
        override suspend fun addTracksToPlaylistWithSnapshots(playlistId: String, tracks: List<CoreTrackView>): Result<CoreResponseEnvelope> {
            addWithSnapshotsCalls += playlistId to tracks
            return Result.success(okEnvelope())
        }
        override suspend fun removeTrackFromPlaylist(playlistId: String, trackId: String) = Result.success(okEnvelope())
        override suspend fun importPlaylistDocument(
            playlistId: String?,
            fileName: String,
            contents: String,
            resolvedTracks: List<CoreTrackView>
        ): Result<CorePlaylistImportResult> {
            importDocumentCalls++
            lastResolvedTracks = resolvedTracks
            return Result.success(CorePlaylistImportResult(playlistId ?: "pl-js", resolvedTracks.size, 0))
        }
        override suspend fun setEqConfig(config: CoreEqConfigView) = Result.success(okEnvelope())
        override suspend fun getEqConfig() = Result.success(CoreEqConfigView())
        override suspend fun fetchOnlineLyrics(trackId: String?, customUrl: String?) = Result.failure<com.twilightecho.android.coreclient.CoreLyricsView>(UnsupportedOperationException())
        override suspend fun importLrcLyrics(trackId: String, lrcText: String) = Result.success(okEnvelope())
    }
}
