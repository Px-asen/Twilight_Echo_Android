package com.twilightecho.android.adapters

import com.twilightecho.android.coreclient.CoreTrackView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LrcParserTest {

    @Test
    fun `parses enhanced LRC word timings, romanization, translations, and offset`() {
        val raw = """
            [ti:夜に駆ける]
            [offset:500]
            [00:10.00]<00:10.00>Shizumu <00:10.50>you <00:10.90>ni<00:11.30>
            [00:10.00][romaji]Shi zu mu you ni
            [00:10.00]沉入夜色之中
            [00:15.00]Second line / 第二行翻译
            [00:15.00][pinyin]Di er hang
        """.trimIndent()

        val doc = LrcParser.parseLyricsDocument(raw, trackId = "t1", source = "file-lrc")
        assertTrue(doc.synced)
        assertEquals("file-lrc", doc.source)
        assertEquals(2, doc.lines.size)

        val first = doc.lines[0]
        // 10_000ms - 500ms offset = 9_500ms
        assertEquals(9_500L, first.timeMs)
        assertEquals("Shizumu you ni", first.text)
        assertEquals("沉入夜色之中", first.translation)
        assertEquals("Shi zu mu you ni", first.romanization)
        assertEquals(3, first.words.size)
        assertEquals(9_500L, first.words[0].startMs)
        assertEquals(10_000L, first.words[0].endMs)
        assertEquals("Shizumu ", first.words[0].text)
        assertEquals(10_400L, first.words[2].startMs)
        assertEquals(10_800L, first.words[2].endMs)

        val second = doc.lines[1]
        assertEquals(14_500L, second.timeMs)
        assertEquals("Second line", second.text)
        assertEquals("第二行翻译", second.translation)
        assertEquals("Di er hang", second.romanization)
    }

    @Test
    fun `falls back cleanly to plain untimed lyrics when no timestamps exist`() {
        val plain = """
            First verse line
            Second verse line

            Third verse line
        """.trimIndent()

        val doc = LrcParser.parseLyricsDocument(plain, trackId = "t2", source = "embedded")
        assertFalse(doc.synced)
        assertEquals(3, doc.lines.size)
        assertEquals(listOf("First verse line", "Second verse line", "Third verse line"), doc.lines.map { it.text })
    }

    @Test
    fun `resolveLyricsForTrack uses embedded lyrics and never returns placeholder generated-sync`() {
        val withEmbedded = CoreTrackView(
            id = "local-1",
            title = "Song",
            embeddedLyricsText = "[00:02.00]Real embedded lyric"
        )
        val embeddedDoc = LrcParser.resolveLyricsForTrack(withEmbedded)
        assertTrue(embeddedDoc.synced)
        assertEquals("embedded", embeddedDoc.source)
        assertEquals("Real embedded lyric", embeddedDoc.lines.single().text)

        val noLyrics = CoreTrackView(id = "local-2", title = "Instrumental", duration = 200.0)
        val emptyDoc = LrcParser.resolveLyricsForTrack(noLyrics)
        assertFalse(emptyDoc.synced)
        assertEquals("none", emptyDoc.source)
        assertTrue(emptyDoc.lines.isEmpty())
        assertNull(emptyDoc.lines.firstOrNull())
    }

    @Test
    fun `trailing word endMs lookup uses filtered line index`() {
        val raw = """
            [00:01.00]<00:01.00>Hello <00:01.40>world<00:01.40>
            [00:05.00]Next line
        """.trimIndent()
        val doc = LrcParser.parseLyricsDocument(raw, trackId = "t3", source = "lrc")
        assertEquals(2, doc.lines.size)
        assertEquals(5000L, doc.lines[0].words.last().endMs)
    }
}
