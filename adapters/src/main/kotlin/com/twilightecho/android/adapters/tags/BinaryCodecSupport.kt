package com.twilightecho.android.adapters.tags

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.util.Locale

interface RandomAccessSource {
    val length: Long
    fun readAt(offset: Long, length: Int): ByteArray

    fun copyRangeTo(offset: Long, byteCount: Long, out: OutputStream) {
        if (byteCount <= 0L) return
        var remaining = byteCount
        var pos = offset
        val chunkSize = 64 * 1024
        while (remaining > 0L) {
            val toRead = minOf(chunkSize.toLong(), remaining).toInt()
            val bytes = readAt(pos, toRead)
            if (bytes.isEmpty()) break
            out.write(bytes)
            pos += bytes.size
            remaining -= bytes.size
        }
    }
}

class ByteArrayRandomAccessSource(private val data: ByteArray) : RandomAccessSource {
    override val length: Long get() = data.size.toLong()

    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0L || offset >= data.size || length <= 0) return ByteArray(0)
        val start = offset.toInt()
        val end = minOf(data.size, start + length)
        return data.copyOfRange(start, end)
    }

    override fun copyRangeTo(offset: Long, byteCount: Long, out: OutputStream) {
        if (byteCount <= 0L || offset >= data.size) return
        val start = offset.coerceAtLeast(0L).toInt()
        val end = minOf(data.size.toLong(), start + byteCount).toInt()
        if (end > start) {
            out.write(data, start, end - start)
        }
    }
}

class FileChannelRandomAccessSource(
    private val channel: FileChannel,
    override val length: Long = channel.size()
) : RandomAccessSource {
    override fun readAt(offset: Long, length: Int): ByteArray {
        if (offset < 0L || offset >= this.length || length <= 0) return ByteArray(0)
        val toRead = minOf(length.toLong(), this.length - offset).toInt()
        val buffer = ByteBuffer.allocate(toRead)
        var pos = offset
        while (buffer.hasRemaining()) {
            val n = channel.read(buffer, pos)
            if (n <= 0) break
            pos += n
        }
        return buffer.array().copyOf(buffer.position())
    }
}

fun <T> File.withRandomAccessSource(block: (RandomAccessSource) -> T): T =
    FileInputStream(this).channel.use { channel ->
        block(FileChannelRandomAccessSource(channel, channel.size()))
    }

sealed interface TagWritePlan {
    /**
     * Exact same total file length: only prefix bytes [0 .. prefixBytes.size) changed.
     * Safe for zero-copy in-place prefix overwrite after backing up only the prefix.
     */
    data class InPlacePrefix(
        val prefixBytes: ByteArray,
        val expectedFileLength: Long
    ) : TagWritePlan

    /**
     * File size changed or structural rewrite needed: stream complete output to staged temp file.
     */
    data class FullRewrite(
        val writeTo: (OutputStream) -> Unit
    ) : TagWritePlan
}

interface ImageTranscoder {
    fun transcodeToJpegOrPng(bytes: ByteArray, sourceMimeType: String): EmbeddedCoverArt?
}

internal object BinaryCodecSupport {

    fun u8(bytes: ByteArray, offset: Int): Int = bytes[offset].toInt() and 0xFF

    fun u16BE(bytes: ByteArray, offset: Int): Int =
        (u8(bytes, offset) shl 8) or u8(bytes, offset + 1)

    fun u24BE(bytes: ByteArray, offset: Int): Int =
        (u8(bytes, offset) shl 16) or (u8(bytes, offset + 1) shl 8) or u8(bytes, offset + 2)

    fun u32BE(bytes: ByteArray, offset: Int): Long =
        ((u8(bytes, offset).toLong() shl 24) or
            (u8(bytes, offset + 1).toLong() shl 16) or
            (u8(bytes, offset + 2).toLong() shl 8) or
            u8(bytes, offset + 3).toLong())

    fun u64BE(bytes: ByteArray, offset: Int): Long =
        (u32BE(bytes, offset) shl 32) or (u32BE(bytes, offset + 4) and 0xFFFFFFFFL)

    fun u16LE(bytes: ByteArray, offset: Int): Int =
        u8(bytes, offset) or (u8(bytes, offset + 1) shl 8)

    fun u32LE(bytes: ByteArray, offset: Int): Long =
        (u8(bytes, offset).toLong() or
            (u8(bytes, offset + 1).toLong() shl 8) or
            (u8(bytes, offset + 2).toLong() shl 16) or
            (u8(bytes, offset + 3).toLong() shl 24))

    fun u64LE(bytes: ByteArray, offset: Int): Long =
        (u32LE(bytes, offset) and 0xFFFFFFFFL) or (u32LE(bytes, offset + 4) shl 32)

    fun syncsafe32(bytes: ByteArray, offset: Int): Int =
        ((u8(bytes, offset) and 0x7F) shl 21) or
            ((u8(bytes, offset + 1) and 0x7F) shl 14) or
            ((u8(bytes, offset + 2) and 0x7F) shl 7) or
            (u8(bytes, offset + 3) and 0x7F)

    fun isSyncsafeBytes(bytes: ByteArray, offset: Int): Boolean =
        (u8(bytes, offset) and 0x80) == 0 &&
            (u8(bytes, offset + 1) and 0x80) == 0 &&
            (u8(bytes, offset + 2) and 0x80) == 0 &&
            (u8(bytes, offset + 3) and 0x80) == 0

    fun writeU16BE(out: OutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    fun writeU24BE(out: OutputStream, value: Int) {
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    fun writeU32BE(out: OutputStream, value: Long) {
        out.write(((value ushr 24) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write((value and 0xFF).toInt())
    }

    fun writeU64BE(out: OutputStream, value: Long) {
        writeU32BE(out, value ushr 32)
        writeU32BE(out, value and 0xFFFFFFFFL)
    }

    fun writeU32LE(out: OutputStream, value: Long) {
        out.write((value and 0xFF).toInt())
        out.write(((value ushr 8) and 0xFF).toInt())
        out.write(((value ushr 16) and 0xFF).toInt())
        out.write(((value ushr 24) and 0xFF).toInt())
    }

    fun writeU64LE(out: OutputStream, value: Long) {
        writeU32LE(out, value and 0xFFFFFFFFL)
        writeU32LE(out, value ushr 32)
    }

    fun writeSyncsafe32(out: OutputStream, value: Int) {
        out.write((value ushr 21) and 0x7F)
        out.write((value ushr 14) and 0x7F)
        out.write((value ushr 7) and 0x7F)
        out.write(value and 0x7F)
    }

    fun putU32BE(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = ((value ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (value and 0xFF).toByte()
    }

    fun putU64BE(buf: ByteArray, offset: Int, value: Long) {
        putU32BE(buf, offset, value ushr 32)
        putU32BE(buf, offset + 4, value and 0xFFFFFFFFL)
    }

    fun putU32LE(buf: ByteArray, offset: Int, value: Long) {
        buf[offset] = (value and 0xFF).toByte()
        buf[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    fun ascii(bytes: ByteArray, offset: Int, length: Int): String =
        if (offset < 0 || bytes.size < offset + length) "" else String(bytes, offset, length, Charsets.ISO_8859_1)

    fun detectImageMimeType(bytes: ByteArray, fallbackMime: String? = null): String {
        if (bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()) {
            return "image/jpeg"
        }
        if (bytes.size >= 8 &&
            bytes[0] == 0x89.toByte() && bytes[1] == 0x50.toByte() &&
            bytes[2] == 0x4E.toByte() && bytes[3] == 0x47.toByte()
        ) {
            return "image/png"
        }
        if (bytes.size >= 12 && ascii(bytes, 0, 4) == "RIFF" && ascii(bytes, 8, 4) == "WEBP") {
            return "image/webp"
        }
        if (bytes.size >= 2 && bytes[0] == 0x42.toByte() && bytes[1] == 0x4D.toByte()) {
            return "image/bmp"
        }
        return fallbackMime?.takeIf { it.isNotBlank() } ?: "image/jpeg"
    }

    fun parseImageDimensions(bytes: ByteArray): Pair<Int, Int> {
        // PNG IHDR
        if (bytes.size >= 24 && bytes[0] == 0x89.toByte() && ascii(bytes, 1, 3) == "PNG" && ascii(bytes, 12, 4) == "IHDR") {
            val w = u32BE(bytes, 16).toInt().coerceAtLeast(0)
            val h = u32BE(bytes, 20).toInt().coerceAtLeast(0)
            return w to h
        }
        // JPEG SOF
        if (bytes.size >= 4 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte()) {
            var pos = 2
            while (pos + 4 <= bytes.size) {
                if (bytes[pos] != 0xFF.toByte()) {
                    pos++
                    continue
                }
                while (pos < bytes.size && bytes[pos] == 0xFF.toByte()) pos++
                if (pos >= bytes.size) break
                val marker = u8(bytes, pos)
                pos++
                if (marker == 0xD8 || marker == 0xD9 || marker == 0x00 || marker in 0xD0..0xD7) continue
                if (pos + 2 > bytes.size) break
                val segLen = u16BE(bytes, pos)
                if (segLen < 2 || pos + segLen > bytes.size) break
                if (marker in listOf(0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF) &&
                    pos + 7 <= bytes.size
                ) {
                    val h = u16BE(bytes, pos + 3)
                    val w = u16BE(bytes, pos + 5)
                    return w to h
                }
                pos += segLen
            }
        }
        // BMP
        if (bytes.size >= 26 && bytes[0] == 0x42.toByte() && bytes[1] == 0x4D.toByte()) {
            val w = u32LE(bytes, 18).toInt().coerceAtLeast(0)
            val h = kotlin.math.abs(u32LE(bytes, 22).toInt())
            return w to h
        }
        return 0 to 0
    }

    fun skipLeadingId3v2Headers(source: RandomAccessSource): Long {
        var offset = 0L
        for (attempt in 0 until 4) {
            val head = source.readAt(offset, 10)
            if (head.size < 10 || ascii(head, 0, 3) != "ID3") break
            if (!isSyncsafeBytes(head, 6)) break
            val size = syncsafe32(head, 6).toLong()
            val footer = if ((u8(head, 5) and 0x10) != 0) 10L else 0L
            offset += 10L + size + footer
        }
        return offset
    }

    fun detectAudioTagFormat(
        source: RandomAccessSource,
        fileNameHint: String? = null,
        mimeTypeHint: String? = null
    ): AudioTagFormat? {
        if (source.length < 4L) return null
        val head0 = source.readAt(0L, 16)
        if (head0.size >= 8 && ascii(head0, 4, 4) == "ftyp") {
            return AudioTagFormat.MP4_M4A
        }
        if (head0.size >= 4 && ascii(head0, 0, 4) == "OggS") {
            if (head0.size >= 16) {
                val pageHead = source.readAt(0L, 128)
                if (pageHead.size >= 27) {
                    val numSegs = u8(pageHead, 26)
                    val payloadStart = 27 + numSegs
                    if (pageHead.size >= payloadStart + 7) {
                        if (pageHead[payloadStart] == 0x01.toByte() && ascii(pageHead, payloadStart + 1, 6) == "vorbis") {
                            return AudioTagFormat.OGG_VORBIS
                        }
                        if (ascii(pageHead, payloadStart, 8) == "OpusHead") {
                            return AudioTagFormat.OGG_OPUS
                        }
                    }
                }
            }
            return null
        }

        val postId3 = skipLeadingId3v2Headers(source)
        val afterHead = source.readAt(postId3, 16)
        if (afterHead.size >= 4 && ascii(afterHead, 0, 4) == "fLaC") {
            return AudioTagFormat.FLAC
        }
        if (afterHead.size >= 4) {
            val magic4 = ascii(afterHead, 0, 4)
            if (magic4 == "RIFF" || magic4 == "MAC " || magic4 == "wvpk" || magic4 == "DSD " || magic4 == "FRM8") {
                return null
            }
        }

        val hasId3v2 = postId3 > 0L
        val hasId3v1 = source.length >= 128L && ascii(source.readAt(source.length - 128L, 3), 0, 3) == "TAG"
        val hasMpegSync = afterHead.size >= 2 &&
            u8(afterHead, 0) == 0xFF &&
            (u8(afterHead, 1) and 0xE0) == 0xE0 &&
            (u8(afterHead, 1) and 0x18) != 0x08 &&
            (u8(afterHead, 1) and 0x06) != 0x00

        if (hasMpegSync || hasId3v2 || hasId3v1) {
            return AudioTagFormat.MP3
        }
        val ext = fileNameHint?.substringAfterLast('.', "")?.lowercase(Locale.ROOT)
        val mime = mimeTypeHint?.lowercase(Locale.ROOT).orEmpty()
        if (ext == "mp3" || "mpeg" in mime) {
            return AudioTagFormat.MP3
        }
        return null
    }

    fun isPureAscii(text: String): Boolean = text.all { it.code in 0x00..0x7F }

    fun hasSuspiciousLatin1Mojibake(text: String): Boolean {
        if (text.isEmpty()) return false
        var hasHighLatin = false
        for (ch in text) {
            if (ch.code > 0xFF) return false
            if (ch.code in 0x80..0xFF) hasHighLatin = true
        }
        return hasHighLatin
    }

    fun recoverLatin1Bytes(text: String): ByteArray =
        ByteArray(text.length) { i -> (text[i].code and 0xFF).toByte() }

    fun buildPatchedTags(current: EditableTrackTags, patch: TrackTagPatch, newCover: EmbeddedCoverArt?): EditableTrackTags {
        fun resolveStr(patchVal: String?, currentVal: String?, key: TagFieldKey): String? = when {
            key in patch.clearFields -> null
            patchVal != null -> patchVal.trim().takeIf { it.isNotEmpty() }
            else -> currentVal
        }

        fun resolveInt(patchVal: Int?, currentVal: Int?, key: TagFieldKey): Int? = when {
            key in patch.clearFields -> null
            patchVal != null -> patchVal.takeIf { it > 0 }
            else -> currentVal
        }

        val resolvedCover = when {
            patch.removeCoverArt -> null
            newCover != null -> newCover
            else -> current.coverArt
        }

        return current.copy(
            title = resolveStr(patch.title, current.title, TagFieldKey.TITLE),
            artist = resolveStr(patch.artist, current.artist, TagFieldKey.ARTIST),
            album = resolveStr(patch.album, current.album, TagFieldKey.ALBUM),
            albumArtist = resolveStr(patch.albumArtist, current.albumArtist, TagFieldKey.ALBUM_ARTIST),
            composer = resolveStr(patch.composer, current.composer, TagFieldKey.COMPOSER),
            trackNumber = resolveInt(patch.trackNumber, current.trackNumber, TagFieldKey.TRACK_NUMBER),
            totalTracks = if (TagFieldKey.TRACK_NUMBER in patch.clearFields) null else (patch.totalTracks ?: current.totalTracks),
            discNumber = resolveInt(patch.discNumber, current.discNumber, TagFieldKey.DISC_NUMBER),
            totalDiscs = if (TagFieldKey.DISC_NUMBER in patch.clearFields) null else (patch.totalDiscs ?: current.totalDiscs),
            year = resolveStr(patch.year, current.year, TagFieldKey.YEAR),
            genre = resolveStr(patch.genre, current.genre, TagFieldKey.GENRE),
            comment = resolveStr(patch.comment, current.comment, TagFieldKey.COMMENT),
            lyrics = resolveStr(patch.lyrics, current.lyrics, TagFieldKey.LYRICS),
            coverArt = resolvedCover,
            hasLegacyEncodingRisk = false
        )
    }

    fun ByteArrayOutputStream.writeBytesAndFlush(bytes: ByteArray) {
        write(bytes)
    }
}
