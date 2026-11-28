package com.twilightecho.android.adapters.tags

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.charset.Charset

class LegacyEncodingRepairAndWriterTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun buildLegacyGbkMp3(title: String, artist: String, charsetName: String): ByteArray {
        val charset = Charset.forName(charsetName)
        val tit2 = byteArrayOf(0x00) + title.toByteArray(charset)
        val tpe1 = byteArrayOf(0x00) + artist.toByteArray(charset)
        val body = ByteArrayOutputStream()
        for ((id, payload) in listOf("TIT2" to tit2, "TPE1" to tpe1)) {
            body.write(id.toByteArray())
            BinaryCodecSupport.writeU32BE(body, payload.size.toLong())
            body.write(0); body.write(0)
            body.write(payload)
        }
        val bodyBytes = body.toByteArray()
        val hdr = ByteArray(10)
        hdr[0] = 'I'.code.toByte(); hdr[1] = 'D'.code.toByte(); hdr[2] = '3'.code.toByte()
        hdr[3] = 3
        hdr[6] = ((bodyBytes.size ushr 21) and 0x7F).toByte()
        hdr[7] = ((bodyBytes.size ushr 14) and 0x7F).toByte()
        hdr[8] = ((bodyBytes.size ushr 7) and 0x7F).toByte()
        hdr[9] = (bodyBytes.size and 0x7F).toByte()
        return hdr + bodyBytes + byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x00) + ByteArray(128)
    }

    @Test
    fun `LegacyEncodingRepair detects and repairs GBK, Big5, and Shift_JIS tags`() = runTest {
        val staging = tempFolder.newFolder("staging")
        val editor = LocalTagEditor.forFileStaging(staging)

        val gbkFile = File(tempFolder.root, "gbk.mp3").apply {
            writeBytes(buildLegacyGbkMp3("夜曲", "周杰伦", "GBK"))
        }
        val gbkPreview = editor.previewEncodingRepair(gbkFile.absolutePath).getOrThrow()
        assertEquals("GBK", gbkPreview.recommendedCharset)
        assertEquals("夜曲", gbkPreview.fields.first { it.field == TagFieldKey.TITLE }.decodedByCharset["GBK"])
        val gbkRes = editor.repairTagEncoding(gbkFile.absolutePath, "GBK")
        assertTrue("Expected Success but got $gbkRes", gbkRes is TagEditResult.Success)
        assertEquals("夜曲", editor.readEditableTags(gbkFile.absolutePath).getOrThrow().title)
        assertEquals("周杰伦", editor.readEditableTags(gbkFile.absolutePath).getOrThrow().artist)

        val big5File = File(tempFolder.root, "big5.mp3").apply {
            writeBytes(buildLegacyGbkMp3("聽見下雨的聲音", "周杰倫", "Big5"))
        }
        val big5Preview = editor.previewEncodingRepair(big5File.absolutePath).getOrThrow()
        assertTrue("Big5" in big5Preview.supportedCharsets)
        assertEquals("聽見下雨的聲音", big5Preview.fields.first { it.field == TagFieldKey.TITLE }.decodedByCharset["Big5"])

        val sjisFile = File(tempFolder.root, "sjis.mp3").apply {
            writeBytes(buildLegacyGbkMp3("夜に駆ける", "ヨアソビ", "Shift_JIS"))
        }
        val sjisPreview = editor.previewEncodingRepair(sjisFile.absolutePath).getOrThrow()
        assertEquals("Shift_JIS", sjisPreview.recommendedCharset)
        val sjisRes = editor.repairTagEncoding(sjisFile.absolutePath, "Shift_JIS")
        assertTrue(sjisRes is TagEditResult.Success)
        assertEquals("夜に駆ける", editor.readEditableTags(sjisFile.absolutePath).getOrThrow().title)
    }

    @Test
    fun `SafSafeFileWriter rolls back on IO failure and batchUpdateAlbumCover isolates read-only failures`() = runTest {
        val staging = tempFolder.newFolder("staging2")
        val file1 = File(tempFolder.root, "f1.mp3").apply { writeBytes(buildLegacyGbkMp3("Song1", "Art1", "GBK")) }
        val file2 = File(tempFolder.root, "f2.mp3").apply { writeBytes(buildLegacyGbkMp3("Song2", "Art2", "GBK")) }
        val readOnlyFile = File(tempFolder.root, "ro.mp3").apply { writeBytes(buildLegacyGbkMp3("SongRO", "ArtRO", "GBK")) }
        val origRoBytes = readOnlyFile.readBytes()
        val origF1Bytes = file1.readBytes()

        val realBackend = FileTagStorageBackend(staging)
        var failCommitUri: String? = null
        val readOnlyUri = readOnlyFile.absolutePath

        val faultInjectingBackend = object : TagStorageBackend {
            override fun stagingDirectory(): File = realBackend.stagingDirectory()
            override fun statSize(uri: String): Long = realBackend.statSize(uri)
            override fun openRandomAccess(uri: String): CloseableRandomAccess = realBackend.openRandomAccess(uri)
            override fun ensureWritable(uri: String) {
                if (uri == readOnlyUri) throw TagEditException(TagEditError.ReadOnlyProvider("Locked read-only"))
                realBackend.ensureWritable(uri)
            }
            override fun writeInPlacePrefix(uri: String, prefixBytes: ByteArray) = realBackend.writeInPlacePrefix(uri, prefixBytes)
            override fun commitStagedFile(uri: String, stagedFile: File) {
                if (uri == failCommitUri) {
                    // Corrupt partial write then throw IOException -> writer must roll back!
                    File(uri).writeBytes(byteArrayOf(0x00, 0x01, 0x02))
                    throw IOException("Simulated disk write interruption")
                }
                realBackend.commitStagedFile(uri, stagedFile)
            }
            override fun verifyTarget(uri: String, expectedLength: Long, expectedHead: ByteArray): Boolean =
                realBackend.verifyTarget(uri, expectedLength, expectedHead)
            override fun restoreFromBackup(uri: String, backupFile: File): Boolean =
                realBackend.restoreFromBackup(uri, backupFile)
        }

        val editor = LocalTagEditor(faultInjectingBackend)
        failCommitUri = file1.absolutePath
        val failRes = editor.writeTagsAndCover(
            file1.absolutePath,
            TrackTagPatch(comment = "X".repeat(300)) // forces FullRewrite
        )
        assertTrue(failRes is TagEditResult.Failure)
        val ioErr = (failRes as TagEditResult.Failure).error as TagEditError.IoFailure
        assertTrue("Expected rolledBack=true but got $ioErr (cause=${ioErr.cause})", ioErr.rolledBack)
        assertArrayEquals("Rollback must restore exact original bytes", origF1Bytes, file1.readBytes())

        // Now clear fault injection and test batchUpdateAlbumCover across 2 writable + 1 read-only
        failCommitUri = null
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val batch = editor.batchUpdateAlbumCoverStrings(
            listOf(file1.absolutePath, readOnlyUri, file2.absolutePath),
            jpeg
        )
        assertEquals(3, batch.total)
        assertEquals(listOf(file1.absolutePath, file2.absolutePath), batch.succeeded)
        assertEquals(1, batch.failed.size)
        assertTrue(batch.failed.single().error is TagEditError.ReadOnlyProvider)
        assertArrayEquals(origRoBytes, readOnlyFile.readBytes())
        assertArrayEquals(jpeg, editor.readEditableTags(file1.absolutePath).getOrThrow().coverArt!!.bytes)
        assertArrayEquals(jpeg, editor.readEditableTags(file2.absolutePath).getOrThrow().coverArt!!.bytes)
    }

    @Test
    fun `LegacyEncodingRepair recommends UTF-8 for double-encoded UTF-8 mojibake`() = runTest {
        val staging = tempFolder.newFolder("staging_utf8")
        val editor = LocalTagEditor.forFileStaging(staging)

        // Double-encoded UTF-8: UTF-8 bytes stored inside ISO-8859-1 ID3v2.3 frame (or Latin-1 string)
        val doubleEncodedMp3 = File(tempFolder.root, "double_utf8.mp3").apply {
            writeBytes(buildLegacyGbkMp3("夜曲", "周杰伦", "UTF-8"))
        }
        val preview = editor.previewEncodingRepair(doubleEncodedMp3.absolutePath).getOrThrow()
        assertTrue("Expected UTF-8 in ${preview.supportedCharsets}", "UTF-8" in preview.supportedCharsets)
        assertEquals("UTF-8", preview.recommendedCharset)
        assertEquals("夜曲", preview.fields.first { it.field == TagFieldKey.TITLE }.decodedByCharset["UTF-8"])

        val res = editor.repairTagEncoding(doubleEncodedMp3.absolutePath, "UTF-8")
        assertTrue(res is TagEditResult.Success)
        val repaired = editor.readEditableTags(doubleEncodedMp3.absolutePath).getOrThrow()
        assertEquals("夜曲", repaired.title)
        assertEquals("周杰伦", repaired.artist)
    }
}
