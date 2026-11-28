package com.twilightecho.android.adapters

import com.twilightecho.android.coreclient.CoreTrackView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class LocalPlaylistMatcherTest {

    private fun track(id: String, relPath: String, duration: Double) = CoreTrackView(
        id = id,
        title = relPath.substringAfterLast('/'),
        relativePath = relPath,
        duration = duration
    )

    @Test
    fun `matches by relativePath first, slash-gated suffix second, and filename plus duration third`() {
        val tracks = listOf(
            track("t1", "Music/ArtistA/Album1/01. Intro.flac", 120.0),
            track("t2_not", "Music/NotOther/Song.flac", 210.0),
            track("t2_yes", "Music/Other/Song.flac", 210.0),
            track("t3", "Music/FolderA/Track.flac", 180.0),
            track("t4", "Music/FolderB/Track.flac", 260.0)
        )

        val m3u = """
            #EXTM3U
            #EXTINF:120,Intro
            Music\ArtistA\Album1\01. Intro.flac
            #EXTINF:210,Slash Gated Suffix
            Other/Song.flac
            #EXTINF:181,Track A
            C:\Temp\Track.flac
            #EXTINF:259,Track B
            Track.flac
        """.trimIndent()

        val res = LocalPlaylistMatcher.matchDocument(m3u, "test.m3u8", tracks)
        // t1 matched by exact normalized relativePath
        // "Other/Song.flac" MUST match "Music/Other/Song.flac" and NOT "Music/NotOther/Song.flac" (slash-gated!)
        // C:\Temp\Track.flac (181s) -> disambiguated to t3 (180s, <=2.0s diff)
        // Track.flac (259s) -> disambiguated to t4 (260s, <=2.0s diff)
        assertEquals(listOf("t1", "t2_yes", "t3", "t4"), res.matchedTracks.map { it.id })
        assertTrue(res.unresolvedEntries.isEmpty())
    }

    @Test
    fun `rejects ambiguous bare filename collision when duration is missing or matches multiple`() {
        val tracks = listOf(
            track("t1", "Disc1/Bonus.mp3", 180.0),
            track("t2", "Disc2/Bonus.mp3", 181.0)
        )
        val pls = """
            [playlist]
            File1=Bonus.mp3
            Title1=Bonus
            Length1=-1
            File2=Bonus.mp3
            Length2=180
            NumberOfEntries=2
        """.trimIndent()

        val res = LocalPlaylistMatcher.matchDocument(pls, "mix.pls", tracks)
        assertTrue(res.matchedTracks.isEmpty())
        assertEquals(2, res.unresolvedEntries.size)
        assertTrue(res.warnings.size >= 2)
    }

    @Test
    fun `decodes GBK encoded m3u playlist bytes accurately`() {
        val tracks = listOf(
            track("t1", "Music/周杰伦/夜曲.flac", 226.0)
        )
        val gbkText = "#EXTM3U\n#EXTINF:226,夜曲\n周杰伦/夜曲.flac\n"
        val gbkBytes = gbkText.toByteArray(Charset.forName("GBK"))

        val res = LocalPlaylistMatcher.matchBytes(gbkBytes, "legacy.m3u", tracks)
        assertEquals("gbk", res.detectedEncoding)
        assertEquals(listOf("t1"), res.matchedTracks.map { it.id })
    }
}
