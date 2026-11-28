package com.twilightecho.android.adapters.tags

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class Mp4TagCodecTest {

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(8 + payload.size)
        BinaryCodecSupport.writeU32BE(out, (8 + payload.size).toLong())
        out.write(type.toByteArray(Charsets.ISO_8859_1))
        out.write(payload)
        return out.toByteArray()
    }

    private fun synthMp4(
        moovBeforeMdat: Boolean = true,
        useCo64: Boolean = false,
        includeMvex: Boolean = false
    ): Pair<ByteArray, List<ByteArray>> {
        val ftyp = box("ftyp", "M4A \u0000\u0000\u0000\u0000M4A mp42".toByteArray(Charsets.ISO_8859_1))
        val chunk1 = "CHUNK_ONE_SENTINEL_1111".toByteArray()
        val chunk2 = "CHUNK_TWO_SENTINEL_2222".toByteArray()
        val mdatPayload = chunk1 + ByteArray(64) { 0x33 } + chunk2
        val mdat = box("mdat", mdatPayload)

        val stcoPlaceholder = if (!useCo64) {
            val p = ByteArray(16)
            BinaryCodecSupport.putU32BE(p, 4, 2L)
            box("stco", p)
        } else {
            val p = ByteArray(24)
            BinaryCodecSupport.putU32BE(p, 4, 2L)
            box("co64", p)
        }
        val stbl = box("stbl", stcoPlaceholder)
        val minf = box("minf", stbl)
        val mdia = box("mdia", minf)
        val trak = box("trak", mdia)
        val mvex = if (includeMvex) box("mvex", ByteArray(8)) else ByteArray(0)
        val moovTemplate = box("moov", trak + mvex)

        // Compute true mdat chunk offsets
        val mdatStart = if (moovBeforeMdat) (ftyp.size + moovTemplate.size).toLong() else ftyp.size.toLong()
        val chunk1Offset = mdatStart + 8L
        val chunk2Offset = mdatStart + 8L + chunk1.size + 64L

        val stcoReal = if (!useCo64) {
            val p = ByteArray(16)
            BinaryCodecSupport.putU32BE(p, 4, 2L)
            BinaryCodecSupport.putU32BE(p, 8, chunk1Offset)
            BinaryCodecSupport.putU32BE(p, 12, chunk2Offset)
            box("stco", p)
        } else {
            val p = ByteArray(24)
            BinaryCodecSupport.putU32BE(p, 4, 2L)
            BinaryCodecSupport.putU64BE(p, 8, chunk1Offset)
            BinaryCodecSupport.putU64BE(p, 16, chunk2Offset)
            box("co64", p)
        }
        val moovReal = box("moov", box("trak", box("mdia", box("minf", box("stbl", stcoReal)))) + mvex)

        val file = if (moovBeforeMdat) ftyp + moovReal + mdat else ftyp + mdat + moovReal
        return file to listOf(chunk1, chunk2)
    }

    private fun extractStcoOrCo64Offsets(mp4: ByteArray): List<Long> {
        // Walk top-level moov -> trak -> mdia -> minf -> stbl -> stco/co64
        fun findChild(bytes: ByteArray, start: Int, end: Int, target: String): Pair<Int, Int>? {
            var pos = start
            while (pos + 8 <= end) {
                val sz = BinaryCodecSupport.u32BE(bytes, pos).toInt()
                val t = BinaryCodecSupport.ascii(bytes, pos + 4, 4)
                if (t == target) return (pos + 8) to (pos + sz)
                pos += sz
            }
            return null
        }
        val moov = findChild(mp4, 0, mp4.size, "moov")!!
        val trak = findChild(mp4, moov.first, moov.second, "trak")!!
        val mdia = findChild(mp4, trak.first, trak.second, "mdia")!!
        val minf = findChild(mp4, mdia.first, mdia.second, "minf")!!
        val stbl = findChild(mp4, minf.first, minf.second, "stbl")!!
        val stco = findChild(mp4, stbl.first, stbl.second, "stco")
        if (stco != null) {
            val count = BinaryCodecSupport.u32BE(mp4, stco.first + 4).toInt()
            return (0 until count).map { i -> BinaryCodecSupport.u32BE(mp4, stco.first + 8 + i * 4) }
        }
        val co64 = findChild(mp4, stbl.first, stbl.second, "co64")!!
        val count = BinaryCodecSupport.u32BE(mp4, co64.first + 4).toInt()
        return (0 until count).map { i -> BinaryCodecSupport.u64BE(mp4, co64.first + 8 + i * 8) }
    }

    private fun applyPlan(orig: ByteArray, plan: TagWritePlan): ByteArray = when (plan) {
        is TagWritePlan.InPlacePrefix -> orig.copyOf().also { System.arraycopy(plan.prefixBytes, 0, it, 0, plan.prefixBytes.size) }
        is TagWritePlan.FullRewrite -> ByteArrayOutputStream().also { plan.writeTo(it) }.toByteArray()
    }

    @Test
    fun `creates udta meta FullBox and updates stco and co64 chunk offsets when moov grows before mdat`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte())
        for (useCo64 in listOf(false, true)) {
            val (orig, sentinels) = synthMp4(moovBeforeMdat = true, useCo64 = useCo64)
            val (_, plan) = Mp4TagCodec.planWrite(
                ByteArrayRandomAccessSource(orig),
                TrackTagPatch(title = "M4A Title", artist = "M4A Artist", trackNumber = 2, totalTracks = 10),
                EmbeddedCoverArt(jpeg, "image/jpeg")
            )
            val edited = applyPlan(orig, plan)
            val tags = Mp4TagCodec.read(ByteArrayRandomAccessSource(edited)).tags
            assertEquals("M4A Title", tags.title)
            assertEquals("M4A Artist", tags.artist)
            assertEquals(2, tags.trackNumber)
            assertEquals(10, tags.totalTracks)
            assertArrayEquals(jpeg, tags.coverArt!!.bytes)

            val offsets = extractStcoOrCo64Offsets(edited)
            assertEquals(2, offsets.size)
            assertArrayEquals(sentinels[0], edited.copyOfRange(offsets[0].toInt(), offsets[0].toInt() + sentinels[0].size))
            assertArrayEquals(sentinels[1], edited.copyOfRange(offsets[1].toInt(), offsets[1].toInt() + sentinels[1].size))

            // Second smaller edit fits inside 2048B free padding -> InPlacePrefix, zero offset shift!
            val (_, plan2) = Mp4TagCodec.planWrite(
                ByteArrayRandomAccessSource(edited),
                TrackTagPatch(title = "Short")
            )
            assertTrue(plan2 is TagWritePlan.InPlacePrefix)
            val edited2 = applyPlan(edited, plan2)
            assertEquals(offsets, extractStcoOrCo64Offsets(edited2))
            assertEquals("Short", Mp4TagCodec.read(ByteArrayRandomAccessSource(edited2)).tags.title)
        }
    }

    @Test
    fun `rejects fragmented MP4 containing mvex`() {
        val (orig, _) = synthMp4(includeMvex = true)
        var caught: TagEditException? = null
        try {
            Mp4TagCodec.read(ByteArrayRandomAccessSource(orig))
        } catch (ex: TagEditException) {
            caught = ex
        }
        assertNotNull(caught)
        assertTrue(caught!!.error is TagEditError.UnsupportedFormat)
    }

    @Test
    fun `stco near 4GiB promotes to co64 with exact single shift across multi-trak stco and co64`() {
        val ftyp = box("ftyp", "M4A \u0000\u0000\u0000\u0000M4A mp42".toByteArray(Charsets.ISO_8859_1))

        val origNear4Gb = 0xFFFFFF80L // 4294967168
        val stcoNear4GbPayload = ByteArray(16).apply {
            BinaryCodecSupport.putU32BE(this, 4, 2L)
            BinaryCodecSupport.putU32BE(this, 8, origNear4Gb)
            BinaryCodecSupport.putU32BE(this, 12, 0xFFFFFF90L)
        }
        val trak1 = box("trak", box("mdia", box("minf", box("stbl", box("stco", stcoNear4GbPayload)))))

        val origTrak2Offset = 50_000L
        val stcoTrak2Payload = ByteArray(12).apply {
            BinaryCodecSupport.putU32BE(this, 4, 1L)
            BinaryCodecSupport.putU32BE(this, 8, origTrak2Offset)
        }
        val trak2 = box("trak", box("mdia", box("minf", box("stbl", box("stco", stcoTrak2Payload)))))

        val origTrak3Co64Offset = 5_000_000_000L
        val co64Trak3Payload = ByteArray(16).apply {
            BinaryCodecSupport.putU32BE(this, 4, 1L)
            BinaryCodecSupport.putU64BE(this, 8, origTrak3Co64Offset)
        }
        val trak3 = box("trak", box("mdia", box("minf", box("stbl", box("co64", co64Trak3Payload)))))

        val moovOrig = box("moov", trak1 + trak2 + trak3)
        val mdat = box("mdat", ByteArray(128) { 0x55 })
        val orig = ftyp + moovOrig + mdat

        val (_, plan) = Mp4TagCodec.planWrite(
            ByteArrayRandomAccessSource(orig),
            TrackTagPatch(title = "4GB Promotion Test", artist = "Tester")
        )
        assertTrue(plan is TagWritePlan.FullRewrite)
        val edited = applyPlan(orig, plan)

        // Compute actual moov growth directly from ftyp..mdat boundary
        fun findTopBoxes(bytes: ByteArray): List<Triple<String, Int, Int>> {
            val res = mutableListOf<Triple<String, Int, Int>>()
            var pos = 0
            while (pos + 8 <= bytes.size) {
                val sz = BinaryCodecSupport.u32BE(bytes, pos).toInt()
                val t = BinaryCodecSupport.ascii(bytes, pos + 4, 4)
                res += Triple(t, pos, sz)
                pos += sz
            }
            return res
        }
        val editedTop = findTopBoxes(edited)
        val newMoov = editedTop.first { it.first == "moov" }
        val actualMoovGrowth = newMoov.third.toLong() - moovOrig.size.toLong()
        assertTrue(actualMoovGrowth > 0L)

        // Inspect all 3 traks inside new moov
        val moovStart = newMoov.second + 8
        val moovEnd = newMoov.second + newMoov.third
        val trakOffsets = mutableListOf<Pair<String, List<Long>>>()
        var pos = moovStart
        while (pos + 8 <= moovEnd) {
            val sz = BinaryCodecSupport.u32BE(edited, pos).toInt()
            val t = BinaryCodecSupport.ascii(edited, pos + 4, 4)
            if (t == "trak") {
                var p = pos + 8
                val trakEnd = pos + sz
                while (p + 8 <= trakEnd) {
                    val csz = BinaryCodecSupport.u32BE(edited, p).toInt()
                    val ct = BinaryCodecSupport.ascii(edited, p + 4, 4)
                    if (ct == "mdia") {
                        // walk mdia -> minf -> stbl -> stco/co64
                        var mp = p + 8
                        while (mp + 8 <= p + csz) {
                            val msz = BinaryCodecSupport.u32BE(edited, mp).toInt()
                            if (BinaryCodecSupport.ascii(edited, mp + 4, 4) == "minf") {
                                var sp = mp + 8
                                while (sp + 8 <= mp + msz) {
                                    val ssz = BinaryCodecSupport.u32BE(edited, sp).toInt()
                                    if (BinaryCodecSupport.ascii(edited, sp + 4, 4) == "stbl") {
                                        var xp = sp + 8
                                        while (xp + 8 <= sp + ssz) {
                                            val xsz = BinaryCodecSupport.u32BE(edited, xp).toInt()
                                            val xt = BinaryCodecSupport.ascii(edited, xp + 4, 4)
                                            if (xt == "stco") {
                                                val cnt = BinaryCodecSupport.u32BE(edited, xp + 12).toInt()
                                                trakOffsets += "stco" to (0 until cnt).map { i ->
                                                    BinaryCodecSupport.u32BE(edited, xp + 16 + i * 4)
                                                }
                                            } else if (xt == "co64") {
                                                val cnt = BinaryCodecSupport.u32BE(edited, xp + 12).toInt()
                                                trakOffsets += "co64" to (0 until cnt).map { i ->
                                                    BinaryCodecSupport.u64BE(edited, xp + 16 + i * 8)
                                                }
                                            }
                                            xp += xsz
                                        }
                                    }
                                    sp += ssz
                                }
                            }
                            mp += msz
                        }
                    }
                    p += csz
                }
            }
            pos += sz
        }

        assertEquals(3, trakOffsets.size)
        assertEquals("co64", trakOffsets[0].first)
        assertEquals(origNear4Gb + actualMoovGrowth, trakOffsets[0].second[0])
        assertEquals(0xFFFFFF90L + actualMoovGrowth, trakOffsets[0].second[1])
        assertEquals("stco", trakOffsets[1].first)
        assertEquals(origTrak2Offset + actualMoovGrowth, trakOffsets[1].second[0])
        assertEquals("co64", trakOffsets[2].first)
        assertEquals(origTrak3Co64Offset + actualMoovGrowth, trakOffsets[2].second[0])
    }

    @Test
    fun `migrates direct moov meta without udta and removes stale moov meta`() {
        val ftyp = box("ftyp", "M4A \u0000\u0000\u0000\u0000M4A mp42".toByteArray(Charsets.ISO_8859_1))
        val mdat = box("mdat", ByteArray(64) { 0x11 })

        val artistBytes = "Direct Meta Artist".toByteArray(Charsets.UTF_8)
        val artistData = box("data", ByteArray(8).apply { BinaryCodecSupport.putU32BE(this, 0, 1L) } + artistBytes)
        val artistAtom = box("\u00A9ART", artistData)
        val ilst = box("ilst", artistAtom)
        val hdlr = box("hdlr", ByteArray(25))
        val directMeta = box("meta", byteArrayOf(0, 0, 0, 0) + hdlr + ilst)

        val stcoPayload = ByteArray(12).apply {
            BinaryCodecSupport.putU32BE(this, 4, 1L)
            BinaryCodecSupport.putU32BE(this, 8, (ftyp.size + 8).toLong())
        }
        val trak = box("trak", box("mdia", box("minf", box("stbl", box("stco", stcoPayload)))))
        val moov = box("moov", trak + directMeta)
        val orig = ftyp + mdat + moov

        assertEquals("Direct Meta Artist", Mp4TagCodec.read(ByteArrayRandomAccessSource(orig)).tags.artist)

        val (_, plan) = Mp4TagCodec.planWrite(
            ByteArrayRandomAccessSource(orig),
            TrackTagPatch(title = "New Title")
        )
        val edited = applyPlan(orig, plan)
        val parsed = Mp4TagCodec.read(ByteArrayRandomAccessSource(edited)).tags
        assertEquals("New Title", parsed.title)
        assertEquals("Direct Meta Artist", parsed.artist)

        // Verify no direct moov/meta remains alongside moov/udta
        val moovStart = ftyp.size + mdat.size + 8
        var pos = moovStart
        val childTypes = mutableListOf<String>()
        while (pos + 8 <= edited.size) {
            val sz = BinaryCodecSupport.u32BE(edited, pos).toInt()
            childTypes += BinaryCodecSupport.ascii(edited, pos + 4, 4)
            pos += sz
        }
        assertTrue("udta" in childTypes)
        assertTrue("meta" !in childTypes)
    }
}
