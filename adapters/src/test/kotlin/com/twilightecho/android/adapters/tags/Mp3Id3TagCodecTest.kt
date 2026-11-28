package com.twilightecho.android.adapters.tags

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class Mp3Id3TagCodecTest {

    private val dummyJpeg = byteArrayOf(
        0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
        0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
        0xFF.toByte(), 0xC0.toByte(), 0x00, 0x0B, 0x08, 0x00, 0x64, 0x00, 0x64,
        0xFF.toByte(), 0xD9.toByte()
    )

    private fun synthMpegPayload(size: Int = 512): ByteArray {
        val out = ByteArray(size)
        // MPEG1 Layer3 frame sync + "Xing" marker
        out[0] = 0xFF.toByte()
        out[1] = 0xFB.toByte()
        out[2] = 0x90.toByte()
        out[3] = 0x00
        "Xing".toByteArray().copyInto(out, 36)
        for (i in 40 until size) out[i] = ((i * 31) and 0xFF).toByte()
        return out
    }

    private fun buildId3v23(
        frames: List<Pair<String, ByteArray>>,
        padding: Int = 128
    ): ByteArray {
        val body = ByteArrayOutputStream()
        for ((id, payload) in frames) {
            body.write(id.toByteArray(Charsets.ISO_8859_1))
            BinaryCodecSupport.writeU32BE(body, payload.size.toLong())
            body.write(0)
            body.write(0)
            body.write(payload)
        }
        body.write(ByteArray(padding))
        val bodyBytes = body.toByteArray()
        val hdr = ByteArray(10)
        hdr[0] = 'I'.code.toByte(); hdr[1] = 'D'.code.toByte(); hdr[2] = '3'.code.toByte()
        hdr[3] = 3; hdr[4] = 0; hdr[5] = 0
        hdr[6] = ((bodyBytes.size ushr 21) and 0x7F).toByte()
        hdr[7] = ((bodyBytes.size ushr 14) and 0x7F).toByte()
        hdr[8] = ((bodyBytes.size ushr 7) and 0x7F).toByte()
        hdr[9] = (bodyBytes.size and 0x7F).toByte()
        return hdr + bodyBytes
    }

    private fun applyPlanToBytes(original: ByteArray, plan: TagWritePlan): ByteArray = when (plan) {
        is TagWritePlan.InPlacePrefix -> {
            val copy = original.copyOf()
            System.arraycopy(plan.prefixBytes, 0, copy, 0, plan.prefixBytes.size)
            copy
        }
        is TagWritePlan.FullRewrite -> {
            val out = ByteArrayOutputStream()
            plan.writeTo(out)
            out.toByteArray()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    @Test
    fun `ID3v23 UTF-16 NUL alignment, padding reuse, TXXX and APEv2 preservation`() {
        val mpegAudio = synthMpegPayload(600)
        // UTF-16LE BOM title with 0x00 high bytes in ASCII chars ('A' = 0x41 0x00)
        val utf16Title = byteArrayOf(0x01, 0xFF.toByte(), 0xFE.toByte()) + "夜曲 A".toByteArray(Charsets.UTF_16LE)
        val txxx = byteArrayOf(0x00) + "REPLAYGAIN_TRACK_GAIN".toByteArray() + byteArrayOf(0x00) + "-6.50 dB".toByteArray()
        val id3 = buildId3v23(listOf("TIT2" to utf16Title, "TXXX" to txxx), padding = 512)

        // Synthetic APEv2 footer (32B header + 32B footer = 64B)
        val ape = ByteArray(64)
        "APETAGEX".toByteArray().copyInto(ape, 0)
        BinaryCodecSupport.putU32LE(ape, 12, 32L)
        BinaryCodecSupport.putU32LE(ape, 20, 0x80000000L)
        "APETAGEX".toByteArray().copyInto(ape, 32)
        BinaryCodecSupport.putU32LE(ape, 44, 32L)
        BinaryCodecSupport.putU32LE(ape, 52, 0x80000000L)

        val original = id3 + mpegAudio + ape
        val parsed = Mp3Id3TagCodec.read(ByteArrayRandomAccessSource(original))
        assertEquals("夜曲 A", parsed.tags.title)

        // Small edit fits inside existing 512B padding -> InPlacePrefix!
        val (_, plan1) = Mp3Id3TagCodec.planWrite(
            ByteArrayRandomAccessSource(original),
            TrackTagPatch(title = "新夜曲", artist = "周杰伦", trackNumber = 1, totalTracks = 12)
        )
        assertTrue(plan1 is TagWritePlan.InPlacePrefix)
        val afterSmall = applyPlanToBytes(original, plan1)
        assertEquals(original.size, afterSmall.size)
        val parsedSmall = Mp3Id3TagCodec.read(ByteArrayRandomAccessSource(afterSmall))
        assertEquals("新夜曲", parsedSmall.tags.title)
        assertEquals("周杰伦", parsedSmall.tags.artist)
        assertEquals(1, parsedSmall.tags.trackNumber)
        assertEquals(12, parsedSmall.tags.totalTracks)

        // Verify audio + APEv2 untouched byte-for-byte
        val audioOffsetAfter = BinaryCodecSupport.skipLeadingId3v2Headers(ByteArrayRandomAccessSource(afterSmall)).toInt()
        assertEquals(sha256(mpegAudio), sha256(afterSmall.copyOfRange(audioOffsetAfter, audioOffsetAfter + mpegAudio.size)))
        assertArrayEquals(ape, afterSmall.copyOfRange(afterSmall.size - ape.size, afterSmall.size))

        // Large edit with cover triggers FullRewrite and still preserves MPEG audio + APEv2
        val bigComment = "Long comment ".repeat(80)
        val (_, plan2) = Mp3Id3TagCodec.planWrite(
            ByteArrayRandomAccessSource(afterSmall),
            TrackTagPatch(comment = bigComment),
            EmbeddedCoverArt(dummyJpeg, "image/jpeg")
        )
        assertTrue(plan2 is TagWritePlan.FullRewrite)
        val afterBig = applyPlanToBytes(afterSmall, plan2)
        val parsedBig = Mp3Id3TagCodec.read(ByteArrayRandomAccessSource(afterBig))
        assertEquals(bigComment.trim(), parsedBig.tags.comment)
        assertNotNull(parsedBig.tags.coverArt)
        assertArrayEquals(dummyJpeg, parsedBig.tags.coverArt!!.bytes)

        val audioOffsetBig = BinaryCodecSupport.skipLeadingId3v2Headers(ByteArrayRandomAccessSource(afterBig)).toInt()
        assertEquals(sha256(mpegAudio), sha256(afterBig.copyOfRange(audioOffsetBig, audioOffsetBig + mpegAudio.size)))
        assertArrayEquals(ape, afterBig.copyOfRange(afterBig.size - ape.size, afterBig.size))
    }

    @Test
    fun `ID3v24 reads buggy non-syncsafe be32 frame sizes and unsync frames`() {
        // Build v2.4 tag with an APIC > 127 bytes written with non-syncsafe be32 size (0x90 = 144 bytes)
        val bigApicPayload = byteArrayOf(0x00) + "image/jpeg".toByteArray() + byteArrayOf(0x00, 0x03, 0x00) + ByteArray(140) { 0x55 }
        val tit2Payload = byteArrayOf(0x03) + "V24 Song".toByteArray(Charsets.UTF_8)

        val body = ByteArrayOutputStream()
        body.write("APIC".toByteArray())
        BinaryCodecSupport.writeU32BE(body, bigApicPayload.size.toLong()) // non-syncsafe!
        body.write(0); body.write(0)
        body.write(bigApicPayload)
        body.write("TIT2".toByteArray())
        BinaryCodecSupport.writeSyncsafe32(body, tit2Payload.size)
        body.write(0); body.write(0)
        body.write(tit2Payload)
        val bodyBytes = body.toByteArray()

        val hdr = ByteArray(10)
        hdr[0] = 'I'.code.toByte(); hdr[1] = 'D'.code.toByte(); hdr[2] = '3'.code.toByte()
        hdr[3] = 4; hdr[4] = 0; hdr[5] = 0
        hdr[6] = ((bodyBytes.size ushr 21) and 0x7F).toByte()
        hdr[7] = ((bodyBytes.size ushr 14) and 0x7F).toByte()
        hdr[8] = ((bodyBytes.size ushr 7) and 0x7F).toByte()
        hdr[9] = (bodyBytes.size and 0x7F).toByte()

        val mp3 = hdr + bodyBytes + synthMpegPayload(256)
        val parsed = Mp3Id3TagCodec.read(ByteArrayRandomAccessSource(mp3))
        assertEquals("V24 Song", parsed.tags.title)
        assertNotNull(parsed.tags.coverArt)
        assertEquals(140, parsed.tags.coverArt!!.bytes.size)
    }

    @Test
    fun `removeCoverArt strips non-front APIC frames consistently with read`() {
        val nonFrontApic = byteArrayOf(0x00) + "image/jpeg".toByteArray() + byteArrayOf(0x00, 0x00, 0x00) + dummyJpeg
        val id3 = buildId3v23(listOf("TIT2" to (byteArrayOf(0x03) + "Song".toByteArray()), "APIC" to nonFrontApic), padding = 64)
        val orig = id3 + synthMpegPayload(256)
        assertNotNull(Mp3Id3TagCodec.read(ByteArrayRandomAccessSource(orig)).tags.coverArt)

        val (_, plan) = Mp3Id3TagCodec.planWrite(
            ByteArrayRandomAccessSource(orig),
            TrackTagPatch(removeCoverArt = true)
        )
        val edited = applyPlanToBytes(orig, plan)
        val after = Mp3Id3TagCodec.read(ByteArrayRandomAccessSource(edited)).tags
        assertEquals(null, after.coverArt)
    }
}
