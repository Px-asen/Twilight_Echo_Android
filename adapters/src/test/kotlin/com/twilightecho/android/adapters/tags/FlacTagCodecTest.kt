package com.twilightecho.android.adapters.tags

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

class FlacTagCodecTest {

    private fun synthFlac(paddingSize: Int, audioSize: Int = 512): Pair<ByteArray, ByteArray> {
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray())
        // STREAMINFO (34B), not last
        out.write(0x00)
        BinaryCodecSupport.writeU24BE(out, 34)
        out.write(ByteArray(34) { 0x11 })
        // SEEKTABLE (18B), not last
        out.write(0x03)
        BinaryCodecSupport.writeU24BE(out, 18)
        out.write(ByteArray(18) { 0x22 })
        // VORBIS_COMMENT
        val vc = FlacTagCodec.encodeVorbisComment(
            FlacTagCodec.VorbisCommentData(
                "libFLAC",
                listOf("TITLE" to "Orig", "REPLAYGAIN_TRACK_GAIN" to "-5.12 dB")
            )
        )
        out.write(if (paddingSize >= 0) 0x04 else 0x84)
        BinaryCodecSupport.writeU24BE(out, vc.size)
        out.write(vc)
        if (paddingSize >= 0) {
            out.write(0x81)
            BinaryCodecSupport.writeU24BE(out, paddingSize)
            out.write(ByteArray(paddingSize))
        }
        val audio = ByteArray(audioSize) { ((it * 17) and 0xFF).toByte() }
        out.write(audio)
        return out.toByteArray() to audio
    }

    private fun applyPlan(orig: ByteArray, plan: TagWritePlan): ByteArray = when (plan) {
        is TagWritePlan.InPlacePrefix -> orig.copyOf().also { System.arraycopy(plan.prefixBytes, 0, it, 0, plan.prefixBytes.size) }
        is TagWritePlan.FullRewrite -> ByteArrayOutputStream().also { plan.writeTo(it) }.toByteArray()
    }

    private fun verifySingleLastFlagAndAudio(flac: ByteArray, expectedAudio: ByteArray) {
        var pos = 4
        var lastCount = 0
        var isLast = false
        while (!isLast) {
            val b0 = flac[pos].toInt() and 0xFF
            isLast = (b0 and 0x80) != 0
            if (isLast) lastCount++
            val len = BinaryCodecSupport.u24BE(flac, pos + 1)
            pos += 4 + len
        }
        assertEquals(1, lastCount)
        assertArrayEquals(expectedAudio, flac.copyOfRange(pos, flac.size))
    }

    @Test
    fun `FLAC handles slack zero, slack at least 4, and slack in 1 to 3 rewrite cleanly`() {
        val (origFlac, audio) = synthFlac(paddingSize = 100)

        // 1. slack >= 4 -> InPlacePrefix with shrunk PADDING
        val (_, planInPlace) = FlacTagCodec.planWrite(
            ByteArrayRandomAccessSource(origFlac),
            TrackTagPatch(title = "Edited")
        )
        assertTrue(planInPlace is TagWritePlan.InPlacePrefix)
        val after1 = applyPlan(origFlac, planInPlace)
        verifySingleLastFlagAndAudio(after1, audio)
        assertEquals("Edited", FlacTagCodec.read(ByteArrayRandomAccessSource(after1)).tags.title)

        // 2. Construct exact slack == 2 (which is in 1..3!) -> MUST choose FullRewrite, NOT corrupt header!
        val titleLenGrow = 100 + 4 - 2 // grow comment by 102 bytes so slack = (100+4) - 102 = 2
        val exactTitle = "Orig" + "x".repeat(titleLenGrow)
        val (_, planSlack2) = FlacTagCodec.planWrite(
            ByteArrayRandomAccessSource(origFlac),
            TrackTagPatch(title = exactTitle)
        )
        assertTrue("slack in 1..3 must trigger FullRewrite", planSlack2 is TagWritePlan.FullRewrite)
        val afterSlack2 = applyPlan(origFlac, planSlack2)
        verifySingleLastFlagAndAudio(afterSlack2, audio)
        assertEquals(exactTitle, FlacTagCodec.read(ByteArrayRandomAccessSource(afterSlack2)).tags.title)

        // 3. Construct exact slack == 0 (grow by 104 bytes) -> InPlacePrefix with NO PADDING block
        val exactTitleZero = "Orig" + "y".repeat(104)
        val (_, planSlack0) = FlacTagCodec.planWrite(
            ByteArrayRandomAccessSource(origFlac),
            TrackTagPatch(title = exactTitleZero)
        )
        assertTrue("slack == 0 should use InPlacePrefix", planSlack0 is TagWritePlan.InPlacePrefix)
        val afterSlack0 = applyPlan(origFlac, planSlack0)
        verifySingleLastFlagAndAudio(afterSlack0, audio)
        assertEquals(exactTitleZero, FlacTagCodec.read(ByteArrayRandomAccessSource(afterSlack0)).tags.title)
    }

    @Test
    fun `FLAC rejects cover exceeding 16 MiB limit cleanly`() {
        val (origFlac, _) = synthFlac(paddingSize = 64)
        val hugeCover = EmbeddedCoverArt(ByteArray(16 * 1024 * 1024), "image/jpeg")
        var caught: TagEditException? = null
        try {
            FlacTagCodec.planWrite(ByteArrayRandomAccessSource(origFlac), TrackTagPatch(), hugeCover)
        } catch (ex: TagEditException) {
            caught = ex
        }
        assertNotNull(caught)
        assertTrue(caught!!.error is TagEditError.UnsupportedFormat)
    }

    @Test
    fun `removeCoverArt strips non-front PICTURE blocks consistently with read`() {
        val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0xFF.toByte(), 0xD9.toByte())
        val nonFrontPic = FlacTagCodec.encodeFlacPictureBlock(EmbeddedCoverArt(jpeg, "image/jpeg"), pictureType = 0)
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray())
        out.write(0x00); BinaryCodecSupport.writeU24BE(out, 34); out.write(ByteArray(34) { 0x11 })
        out.write(0x86); BinaryCodecSupport.writeU24BE(out, nonFrontPic.size); out.write(nonFrontPic)
        val audio = ByteArray(128) { 0x22 }
        out.write(audio)
        val orig = out.toByteArray()

        assertNotNull(FlacTagCodec.read(ByteArrayRandomAccessSource(orig)).tags.coverArt)

        val (_, plan) = FlacTagCodec.planWrite(
            ByteArrayRandomAccessSource(orig),
            TrackTagPatch(removeCoverArt = true)
        )
        val edited = applyPlan(orig, plan)
        verifySingleLastFlagAndAudio(edited, audio)
        assertEquals(null, FlacTagCodec.read(ByteArrayRandomAccessSource(edited)).tags.coverArt)
    }
}
