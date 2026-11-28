package com.twilightecho.android.e2e.fixtures

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset
import java.security.MessageDigest
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Pure-Kotlin binary audio & cover fixture generator for opaque-box E2E tests.
 * Produces genuine FFmpeg-decodable WAV, FLAC (with patched VORBIS_COMMENT + PICTURE),
 * CBR MP3 (with strict ID3v2.3 UTF-16LE+BOM or ID3v2.4 UTF-8, plus optional GBK/Big5/Shift-JIS
 * mojibake + ID3v1), and deterministic PNG cover artwork.
 */
object E2eAudioBinaryGenerator {

    data class Id3TagSpec(
        val title: String,
        val artist: String,
        val album: String,
        val albumArtist: String = artist,
        val trackNumber: String = "1",
        val discNumber: String = "1",
        val year: String = "2024",
        val genre: String = "Pop",
        val usltLyrics: String? = null,
        val txxxTags: Map<String, String> = emptyMap(),
        val coverPngBytes: ByteArray? = null
    )

    /**
     * Generates a valid 16-bit stereo PCM RIFF/WAVE file with calibrated dBFS amplitude
     * (useful for EBU R128 / libebur128 ReplayGain loud vs. quiet assertions) and optional LIST/INFO tags.
     */
    fun buildPcmWavBytes(
        durationSec: Double = 3.0,
        freqHz: Double = 440.0,
        sampleRate: Int = 44100,
        dbfsAmplitude: Double = -14.0,
        infoTags: Map<String, String> = emptyMap()
    ): ByteArray {
        val totalFrames = (durationSec * sampleRate).roundToInt().coerceAtLeast(1)
        val dataBytes = totalFrames * 4
        val amplitude = (10.0.pow(dbfsAmplitude / 20.0) * 32767.0).coerceIn(1.0, 32767.0)

        val infoBytes = if (infoTags.isEmpty()) {
            ByteArray(0)
        } else {
            val subChunks = ByteArrayOutputStream()
            for ((key, value) in infoTags) {
                val fourCc = key.padEnd(4, ' ').take(4).toByteArray(Charsets.US_ASCII)
                val raw = (value + "\u0000").toByteArray(Charsets.UTF_8)
                val pad = if (raw.size % 2 == 1) 1 else 0
                subChunks.write(fourCc)
                subChunks.write(intLe(raw.size))
                subChunks.write(raw)
                if (pad == 1) subChunks.write(0)
            }
            val body = subChunks.toByteArray()
            ByteArrayOutputStream().apply {
                write("LIST".toByteArray(Charsets.US_ASCII))
                write(intLe(4 + body.size))
                write("INFO".toByteArray(Charsets.US_ASCII))
                write(body)
            }.toByteArray()
        }

        val riffSize = 4 + 24 + 8 + dataBytes + infoBytes.size
        val out = ByteBuffer.allocate(8 + riffSize).order(ByteOrder.LITTLE_ENDIAN)
        out.put("RIFF".toByteArray(Charsets.US_ASCII))
        out.putInt(riffSize)
        out.put("WAVE".toByteArray(Charsets.US_ASCII))
        out.put("fmt ".toByteArray(Charsets.US_ASCII))
        out.putInt(16)
        out.putShort(1) // PCM
        out.putShort(2) // stereo
        out.putInt(sampleRate)
        out.putInt(sampleRate * 4)
        out.putShort(4)
        out.putShort(16)
        out.put("data".toByteArray(Charsets.US_ASCII))
        out.putInt(dataBytes)
        repeat(totalFrames) { frame ->
            val sample = (sin(2.0 * PI * freqHz * frame / sampleRate) * amplitude).roundToInt().toShort()
            out.putShort(sample)
            out.putShort(sample)
        }
        if (infoBytes.isNotEmpty()) {
            out.put(infoBytes)
        }
        return out.array()
    }

    /**
     * Synthesizes a valid FLAC file by taking genuine FLAC STREAMINFO + audio frames from
     * `assets/music/01-Golden-Hour.flac` (or another asset) and replacing all metadata blocks
     * with custom VORBIS_COMMENT (type 4) and optional PICTURE (type 6).
     */
    fun buildTaggedFlacBytes(
        vorbisComments: Map<String, String>,
        coverPngBytes: ByteArray? = null,
        assetName: String = "music/01-Golden-Hour.flac",
        coverWidth: Int? = null,
        coverHeight: Int? = null
    ): ByteArray {
        val raw = InstrumentationRegistry.getInstrumentation().context.assets.open(assetName).use {
            it.readBytes()
        }
        require(raw.size > 42 && raw[0] == 'f'.code.toByte() && raw[1] == 'L'.code.toByte() &&
            raw[2] == 'a'.code.toByte() && raw[3] == 'C'.code.toByte()) {
            "Invalid FLAC asset header: $assetName"
        }
        val streamInfoPayload = raw.copyOfRange(8, 42)
        var cursor = 4
        while (cursor + 4 <= raw.size) {
            val header0 = raw[cursor].toInt() and 0xFF
            val isLast = (header0 and 0x80) != 0
            val blockLen = ((raw[cursor + 1].toInt() and 0xFF) shl 16) or
                ((raw[cursor + 2].toInt() and 0xFF) shl 8) or
                (raw[cursor + 3].toInt() and 0xFF)
            cursor += 4 + blockLen
            if (isLast) break
        }
        val audioFrames = raw.copyOfRange(cursor, raw.size)

        val vorbisBlock = buildVorbisCommentBlock(vorbisComments)
        val pictureBlock = coverPngBytes?.let { png ->
            val (detectedW, detectedH) = extractImageDimensions(png)
            val w = coverWidth ?: detectedW
            val h = coverHeight ?: detectedH
            buildFlacPictureBlock(png, w, h)
        }

        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(metadataHeader(isLast = false, type = 0, length = streamInfoPayload.size))
        out.write(streamInfoPayload)
        out.write(metadataHeader(isLast = pictureBlock == null, type = 4, length = vorbisBlock.size))
        out.write(vorbisBlock)
        if (pictureBlock != null) {
            out.write(metadataHeader(isLast = true, type = 6, length = pictureBlock.size))
            out.write(pictureBlock)
        }
        out.write(audioFrames)
        return out.toByteArray()
    }

    /**
     * Builds a valid CBR MPEG-1 Layer III MP3 with a compliant ID3v2.3 (`0x01` UTF-16LE+BOM) or
     * ID3v2.4 (`0x03` UTF-8) tag, plus optional legacy GBK/Big5/Shift-JIS mojibake + ID3v1 footer.
     */
    fun buildTaggedMp3Bytes(
        spec: Id3TagSpec,
        framesCount: Int = 120,
        legacyCharset: Charset? = null,
        useId3v24: Boolean = false
    ): ByteArray {
        val isV24 = legacyCharset == null && useId3v24
        val framesOut = ByteArrayOutputStream()

        fun writeTextFrame(frameId: String, text: String) {
            val payload = when {
                legacyCharset != null -> byteArrayOf(0x00) + text.toByteArray(legacyCharset)
                isV24 -> byteArrayOf(0x03) + text.toByteArray(Charsets.UTF_8)
                else -> byteArrayOf(0x01) + encodeUtf16LeWithBom(text)
            }
            framesOut.write(id3v2Frame(frameId, payload, useSyncSafeSize = isV24))
        }

        writeTextFrame("TIT2", spec.title)
        writeTextFrame("TPE1", spec.artist)
        writeTextFrame("TALB", spec.album)
        writeTextFrame("TPE2", spec.albumArtist)
        writeTextFrame("TRCK", spec.trackNumber)
        writeTextFrame("TPOS", spec.discNumber)
        writeTextFrame(if (isV24) "TDRC" else "TYER", spec.year)
        writeTextFrame("TCON", spec.genre)

        spec.usltLyrics?.let { lyrics ->
            val payload = ByteArrayOutputStream().apply {
                if (isV24) {
                    write(0x03) // UTF-8
                    write("eng".toByteArray(Charsets.US_ASCII))
                    write(0x00) // empty content descriptor
                    write(lyrics.toByteArray(Charsets.UTF_8))
                } else {
                    write(0x01) // UTF-16 with BOM
                    write("eng".toByteArray(Charsets.US_ASCII))
                    write(byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x00)) // empty descriptor
                    write(encodeUtf16LeWithBom(lyrics))
                }
            }.toByteArray()
            framesOut.write(id3v2Frame("USLT", payload, useSyncSafeSize = isV24))
        }

        for ((key, value) in spec.txxxTags) {
            val payload = ByteArrayOutputStream().apply {
                if (isV24) {
                    write(0x03)
                    write(key.toByteArray(Charsets.UTF_8))
                    write(0x00)
                    write(value.toByteArray(Charsets.UTF_8))
                } else {
                    write(0x01)
                    write(encodeUtf16LeWithBom(key))
                    write(byteArrayOf(0x00, 0x00))
                    write(encodeUtf16LeWithBom(value))
                }
            }.toByteArray()
            framesOut.write(id3v2Frame("TXXX", payload, useSyncSafeSize = isV24))
        }

        spec.coverPngBytes?.let { png ->
            val payload = ByteArrayOutputStream().apply {
                write(0x00) // ISO-8859-1 MIME
                write("image/png".toByteArray(Charsets.US_ASCII))
                write(0x00)
                write(0x03) // Front cover
                write(0x00) // Empty description
                write(png)
            }.toByteArray()
            framesOut.write(id3v2Frame("APIC", payload, useSyncSafeSize = isV24))
        }

        val tagBody = framesOut.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(Charsets.US_ASCII))
        out.write(if (isV24) 0x04 else 0x03)
        out.write(0x00)
        out.write(0x00)
        out.write(synchsafeInt(tagBody.size))
        out.write(tagBody)

        // MPEG-1 Layer III 128 kbps, 44.1 kHz, Joint Stereo, no CRC => 417 bytes/frame
        val mp3Frame = ByteArray(417)
        mp3Frame[0] = 0xFF.toByte()
        mp3Frame[1] = 0xFB.toByte()
        mp3Frame[2] = 0x90.toByte()
        mp3Frame[3] = 0x00.toByte()
        repeat(framesCount) { out.write(mp3Frame) }

        if (legacyCharset != null) {
            val v1 = ByteArray(128)
            "TAG".toByteArray(Charsets.US_ASCII).copyInto(v1, 0)
            fun putFixed(offset: Int, maxLen: Int, value: String) {
                val bytes = value.toByteArray(legacyCharset)
                val count = minOf(bytes.size, maxLen)
                bytes.copyInto(v1, offset, 0, count)
            }
            putFixed(3, 30, spec.title)
            putFixed(33, 30, spec.artist)
            putFixed(63, 30, spec.album)
            putFixed(93, 4, spec.year)
            v1[127] = 0xFF.toByte()
            out.write(v1)
        }
        return out.toByteArray()
    }

    fun buildTestCoverPng(
        primaryRgb: Int,
        accentRgb: Int,
        width: Int = 256,
        height: Int = 256
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(primaryRgb or 0xFF000000.toInt())
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentRgb or 0xFF000000.toInt()
        }
        canvas.drawCircle(width / 2f, height / 2f, minOf(width, height) * 0.32f, paint)
        return ByteArrayOutputStream().use { baos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, baos)
            bitmap.recycle()
            baos.toByteArray()
        }
    }

    fun writeBytes(file: File, bytes: ByteArray): File {
        file.parentFile?.mkdirs()
        file.writeBytes(bytes)
        return file
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun encodeUtf16LeWithBom(text: String): ByteArray =
        byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)

    private fun extractImageDimensions(imageBytes: ByteArray): Pair<Int, Int> {
        if (imageBytes.size >= 24 &&
            imageBytes[0] == 0x89.toByte() &&
            imageBytes[1] == 0x50.toByte() &&
            imageBytes[2] == 0x4E.toByte() &&
            imageBytes[3] == 0x47.toByte() &&
            imageBytes[12] == 'I'.code.toByte() &&
            imageBytes[13] == 'H'.code.toByte() &&
            imageBytes[14] == 'D'.code.toByte() &&
            imageBytes[15] == 'R'.code.toByte()
        ) {
            val w = ((imageBytes[16].toInt() and 0xFF) shl 24) or
                ((imageBytes[17].toInt() and 0xFF) shl 16) or
                ((imageBytes[18].toInt() and 0xFF) shl 8) or
                (imageBytes[19].toInt() and 0xFF)
            val h = ((imageBytes[20].toInt() and 0xFF) shl 24) or
                ((imageBytes[21].toInt() and 0xFF) shl 16) or
                ((imageBytes[22].toInt() and 0xFF) shl 8) or
                (imageBytes[23].toInt() and 0xFF)
            if (w > 0 && h > 0) return w to h
        }
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        runCatching { BitmapFactory.decodeByteArray(imageBytes, 0, imageBytes.size, opts) }
        return if (opts.outWidth > 0 && opts.outHeight > 0) opts.outWidth to opts.outHeight else 256 to 256
    }

    private fun metadataHeader(isLast: Boolean, type: Int, length: Int): ByteArray = byteArrayOf(
        ((if (isLast) 0x80 else 0x00) or (type and 0x7F)).toByte(),
        ((length ushr 16) and 0xFF).toByte(),
        ((length ushr 8) and 0xFF).toByte(),
        (length and 0xFF).toByte()
    )

    private fun buildVorbisCommentBlock(comments: Map<String, String>): ByteArray {
        val vendor = "TwilightE2E".toByteArray(Charsets.UTF_8)
        val out = ByteArrayOutputStream()
        out.write(intLe(vendor.size))
        out.write(vendor)
        out.write(intLe(comments.size))
        for ((k, v) in comments) {
            val entry = "${k.uppercase()}=$v".toByteArray(Charsets.UTF_8)
            out.write(intLe(entry.size))
            out.write(entry)
        }
        return out.toByteArray()
    }

    private fun buildFlacPictureBlock(pngBytes: ByteArray, width: Int, height: Int): ByteArray {
        val mime = "image/png".toByteArray(Charsets.US_ASCII)
        val out = ByteArrayOutputStream()
        out.write(intBe(3)) // Front cover
        out.write(intBe(mime.size))
        out.write(mime)
        out.write(intBe(0)) // Empty description
        out.write(intBe(width))
        out.write(intBe(height))
        out.write(intBe(32))
        out.write(intBe(0))
        out.write(intBe(pngBytes.size))
        out.write(pngBytes)
        return out.toByteArray()
    }

    private fun id3v2Frame(id: String, payload: ByteArray, useSyncSafeSize: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id.toByteArray(Charsets.US_ASCII))
        out.write(if (useSyncSafeSize) synchsafeInt(payload.size) else intBe(payload.size))
        out.write(0x00)
        out.write(0x00)
        out.write(payload)
        return out.toByteArray()
    }

    private fun synchsafeInt(value: Int): ByteArray = byteArrayOf(
        ((value ushr 21) and 0x7F).toByte(),
        ((value ushr 14) and 0x7F).toByte(),
        ((value ushr 7) and 0x7F).toByte(),
        (value and 0x7F).toByte()
    )

    private fun intLe(v: Int): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 24) and 0xFF).toByte()
    )

    private fun intBe(v: Int): ByteArray = byteArrayOf(
        ((v ushr 24) and 0xFF).toByte(),
        ((v ushr 16) and 0xFF).toByte(),
        ((v ushr 8) and 0xFF).toByte(),
        (v and 0xFF).toByte()
    )
}
