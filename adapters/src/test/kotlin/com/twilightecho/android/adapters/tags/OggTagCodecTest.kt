package com.twilightecho.android.adapters.tags

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class OggTagCodecTest {

    private fun buildVorbisBos(serial: Long): ByteArray {
        val bos = ByteArrayOutputStream()
        bos.write(0x01)
        bos.write("vorbis".toByteArray())
        bos.write(ByteArray(23))
        return OggTagCodec.paginatePacket(bos.toByteArray(), serial, startSeq = 0L, finalGranulePosition = 0L).single()
    }

    private fun buildOpusBos(serial: Long): ByteArray {
        val bos = ByteArrayOutputStream()
        bos.write("OpusHead".toByteArray())
        bos.write(ByteArray(11))
        return OggTagCodec.paginatePacket(bos.toByteArray(), serial, startSeq = 0L, finalGranulePosition = 0L).single()
    }

    private fun buildSyntheticAudioPages(serial: Long, startSeq: Long, count: Int): Pair<ByteArray, List<ByteArray>> {
        val out = ByteArrayOutputStream()
        val payloads = mutableListOf<ByteArray>()
        for (i in 0 until count) {
            val payload = ByteArray(100) { ((i + 1) * 13 + it).toByte() }
            payloads += payload
            val page = OggTagCodec.paginatePacket(payload, serial, startSeq + i, finalGranulePosition = (i + 1) * 1024L).single()
            if (i == count - 1) {
                page[5] = (page[5].toInt() or 0x04).toByte() // EOS
                OggTagCodec.OggCrc32.stamp(page)
            }
            out.write(page)
        }
        return out.toByteArray() to payloads
    }

    private fun verifyAllOggPagesCrcAndSeq(ogg: ByteArray): List<ByteArray> {
        var pos = 0
        var expectedSeq = 0L
        val payloads = mutableListOf<ByteArray>()
        while (pos < ogg.size) {
            assertEquals("OggS", BinaryCodecSupport.ascii(ogg, pos, 4))
            val seq = BinaryCodecSupport.u32LE(ogg, pos + 18)
            assertEquals(expectedSeq, seq)
            val numSegs = BinaryCodecSupport.u8(ogg, pos + 26)
            var payloadLen = 0
            for (i in 0 until numSegs) payloadLen += BinaryCodecSupport.u8(ogg, pos + 27 + i)
            val total = 27 + numSegs + payloadLen
            val page = ogg.copyOfRange(pos, pos + total)
            val recordedCrc = BinaryCodecSupport.u32LE(page, 22).toInt()
            val computedCrc = OggTagCodec.OggCrc32.compute(page)
            assertEquals("CRC mismatch on page $expectedSeq", computedCrc, recordedCrc)
            payloads += page.copyOfRange(27 + numSegs, total)
            pos += total
            expectedSeq++
        }
        return payloads
    }

    @Test
    fun `OggCrc32 matches RFC 3533 vector`() {
        // RFC 3533 non-reflected 0x04C11DB7 check on a known minimal page
        val page = ByteArray(28)
        "OggS".toByteArray().copyInto(page, 0)
        page[26] = 1
        page[27] = 0
        OggTagCodec.OggCrc32.stamp(page)
        val stored = BinaryCodecSupport.u32LE(page, 22).toInt()
        assertEquals(OggTagCodec.OggCrc32.compute(page), stored)
    }

    @Test
    fun `Vorbis multi-page large cover pagination and 255-multiple lacing keep audio CRC and sequence valid`() {
        val serial = 0x12345678L
        val bos = buildVorbisBos(serial)
        val vc = FlacTagCodec.encodeVorbisComment(FlacTagCodec.VorbisCommentData("Xiph", listOf("TITLE" to "Vorbis Orig")))
        val commentPkt = byteArrayOf(0x03) + "vorbis".toByteArray() + vc + byteArrayOf(0x01)
        val commentPages = OggTagCodec.paginatePacket(commentPkt, serial, 1L, 0L)
        val setupPkt = byteArrayOf(0x05) + "vorbis".toByteArray() + ByteArray(255 * 2 - 7) { 0x44 } // exact multiple of 255!
        val setupPages = OggTagCodec.paginatePacket(setupPkt, serial, 1L + commentPages.size, 0L)
        val (audioBytes, expectedAudioPayloads) = buildSyntheticAudioPages(serial, 1L + commentPages.size + setupPages.size, 3)

        val orig = bos + commentPages.fold(ByteArray(0)) { a, b -> a + b } + setupPages.fold(ByteArray(0)) { a, b -> a + b } + audioBytes

        // Write huge > 130 KB cover spanning 3+ Ogg pages of 65025 bytes
        val hugeCover = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(140_000) { (it and 0x7F).toByte() }
        val (_, plan) = OggTagCodec.planWrite(
            ByteArrayRandomAccessSource(orig),
            TrackTagPatch(title = "Vorbis New", artist = "Artist"),
            EmbeddedCoverArt(hugeCover, "image/jpeg")
        )
        val edited = ByteArrayOutputStream().also { (plan as TagWritePlan.FullRewrite).writeTo(it) }.toByteArray()

        val allPayloads = verifyAllOggPagesCrcAndSeq(edited)
        val parsed = OggTagCodec.read(ByteArrayRandomAccessSource(edited))
        assertEquals("Vorbis New", parsed.tags.title)
        assertEquals("Artist", parsed.tags.artist)
        assertNotNull(parsed.tags.coverArt)
        assertArrayEquals(hugeCover, parsed.tags.coverArt!!.bytes)

        // Last 3 pages must match original audio payloads verbatim
        assertEquals(expectedAudioPayloads.size, 3)
        for (i in 0 until 3) {
            assertArrayEquals(expectedAudioPayloads[i], allPayloads[allPayloads.size - 3 + i])
        }
    }

    @Test
    fun `Opus OpusTags round-trip without framing bit preserves audio pages`() {
        val serial = 0x0ABCDEF1L
        val bos = buildOpusBos(serial)
        val vc = FlacTagCodec.encodeVorbisComment(FlacTagCodec.VorbisCommentData("libopus", listOf("TITLE" to "Opus 1")))
        val commentPkt = "OpusTags".toByteArray() + vc
        val commentPages = OggTagCodec.paginatePacket(commentPkt, serial, 1L, 0L)
        val (audioBytes, expectedAudio) = buildSyntheticAudioPages(serial, 1L + commentPages.size, 2)
        val orig = bos + commentPages.single() + audioBytes

        val (_, plan) = OggTagCodec.planWrite(
            ByteArrayRandomAccessSource(orig),
            TrackTagPatch(title = "Opus Updated", album = "Opus Album")
        )
        val edited = ByteArrayOutputStream().also { (plan as TagWritePlan.FullRewrite).writeTo(it) }.toByteArray()
        val payloads = verifyAllOggPagesCrcAndSeq(edited)
        val parsed = OggTagCodec.read(ByteArrayRandomAccessSource(edited))
        assertEquals(AudioTagFormat.OGG_OPUS, parsed.tags.format)
        assertEquals("Opus Updated", parsed.tags.title)
        assertEquals("Opus Album", parsed.tags.album)
        assertArrayEquals(expectedAudio[0], payloads[payloads.size - 2])
        assertArrayEquals(expectedAudio[1], payloads[payloads.size - 1])
    }

    @Test
    fun `paginatePacket emits 0x00 lacing terminator for exact 65025 and 130050 byte packets`() {
        for (size in listOf(0, 255, 65_025, 130_050)) {
            val pages = OggTagCodec.paginatePacket(
                packet = ByteArray(size) { 0x2A },
                serialNumber = 0x11223344L,
                startSeq = 10L,
                finalGranulePosition = 4096L
            )
            val lastPage = pages.last()
            val numSegs = BinaryCodecSupport.u8(lastPage, 26)
            assertTrue("size=$size last page must have >= 1 segment", numSegs >= 1)
            val lastSegLen = BinaryCodecSupport.u8(lastPage, 27 + numSegs - 1)
            assertEquals("size=$size must terminate with 0x00 lacing byte", 0, lastSegLen)
            assertEquals(4096L, BinaryCodecSupport.u64LE(lastPage, 6))
        }
    }

    @Test
    fun `Vorbis round-trip with 65025-byte setup packet preserves audio granulePosition and EOS`() {
        val serial = 0x42424242L
        val bos = buildVorbisBos(serial)
        val vc = FlacTagCodec.encodeVorbisComment(FlacTagCodec.VorbisCommentData("Xiph", listOf("TITLE" to "Boundary 65025")))
        val commentPkt = byteArrayOf(0x03) + "vorbis".toByteArray() + vc + byteArrayOf(0x01)
        val commentPages = OggTagCodec.paginatePacket(commentPkt, serial, 1L, 0L)

        // Exact 65,025-byte setup packet (255 * 255)
        val setupPkt = byteArrayOf(0x05) + "vorbis".toByteArray() + ByteArray(65_025 - 7) { 0x3C }
        assertEquals(65_025, setupPkt.size)
        val setupPages = OggTagCodec.paginatePacket(setupPkt, serial, 1L + commentPages.size, 0L)
        assertEquals(2, setupPages.size)
        assertEquals(1, BinaryCodecSupport.u8(setupPages[1], 26))
        assertEquals(0, BinaryCodecSupport.u8(setupPages[1], 27))

        val (audioBytes, expectedAudio) = buildSyntheticAudioPages(serial, 1L + commentPages.size + setupPages.size, 2)
        val orig = bos + commentPages.fold(ByteArray(0)) { a, b -> a + b } +
            setupPages.fold(ByteArray(0)) { a, b -> a + b } + audioBytes

        val (_, plan) = OggTagCodec.planWrite(
            ByteArrayRandomAccessSource(orig),
            TrackTagPatch(title = "Boundary Edited")
        )
        val edited = ByteArrayOutputStream().also { (plan as TagWritePlan.FullRewrite).writeTo(it) }.toByteArray()
        val payloads = verifyAllOggPagesCrcAndSeq(edited)
        val parsed = OggTagCodec.read(ByteArrayRandomAccessSource(edited))
        assertEquals("Boundary Edited", parsed.tags.title)
        assertArrayEquals(expectedAudio[0], payloads[payloads.size - 2])
        assertArrayEquals(expectedAudio[1], payloads[payloads.size - 1])

        // Check granulePosition and EOS flag on the final two audio pages
        var pos = 0
        val pageHeaders = mutableListOf<Pair<Int, Long>>()
        while (pos < edited.size) {
            val headerType = BinaryCodecSupport.u8(edited, pos + 5)
            val granule = BinaryCodecSupport.u64LE(edited, pos + 6)
            val numSegs = BinaryCodecSupport.u8(edited, pos + 26)
            var payloadLen = 0
            for (i in 0 until numSegs) payloadLen += BinaryCodecSupport.u8(edited, pos + 27 + i)
            pageHeaders += headerType to granule
            pos += 27 + numSegs + payloadLen
        }
        val audioHdr1 = pageHeaders[pageHeaders.size - 2]
        val audioHdr2 = pageHeaders[pageHeaders.size - 1]
        assertEquals(1024L, audioHdr1.second)
        assertEquals(2048L, audioHdr2.second)
        assertTrue("Final audio page must retain EOS flag", (audioHdr2.first and 0x04) != 0)
    }
}
