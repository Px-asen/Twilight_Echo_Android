package com.twilightecho.android.adapters.tags

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.Inflater

/**
 * Pure-Kotlin ID3v2.3 / ID3v2.4 (+ ID3v2.2 read-upgrade) and ID3v1.1 MP3 tag codec.
 * Preserves MPEG audio frames (including Xing/LAME/VBRI), untouched frames (TXXX, SYLT, PRIV, etc.),
 * and trailing APEv2 footers verbatim.
 */
object Mp3Id3TagCodec {

    private val MANAGED_FRAME_IDS = setOf(
        "TIT2", "TPE1", "TALB", "TPE2", "TCOM", "TRCK", "TPOS", "TYER", "TDRC", "TCON", "COMM", "USLT"
    )

    private val V22_TO_V23_MAP = mapOf(
        "TT2" to "TIT2", "TP1" to "TPE1", "TAL" to "TALB", "TP2" to "TPE2",
        "TCM" to "TCOM", "TRK" to "TRCK", "TPA" to "TPOS", "TYE" to "TYER",
        "TCO" to "TCON", "COM" to "COMM", "ULT" to "USLT"
    )

    private data class RawFrame(
        val id: String,
        val flags0: Int = 0,
        val flags1: Int = 0,
        val payload: ByteArray
    )

    private data class Mp3Layout(
        val id3v2Start: Long,
        val id3v2TotalBytes: Long,
        val versionMajor: Int,
        val frames: List<RawFrame>,
        val audioStartOffset: Long,
        val tailTagStartOffset: Long,
        val apev2Bytes: ByteArray?,
        val id3v1Bytes: ByteArray?,
        val parsed: ParsedTagContainer
    )

    fun read(source: RandomAccessSource): ParsedTagContainer = parseLayout(source).parsed

    fun planWrite(
        source: RandomAccessSource,
        patch: TrackTagPatch,
        newCover: EmbeddedCoverArt? = null,
        sanitizeId3v1OnRepair: Boolean = false
    ): Pair<EditableTrackTags, TagWritePlan> {
        val layout = parseLayout(source)
        val current = layout.parsed.tags
        val targetTags = BinaryCodecSupport.buildPatchedTags(current, patch, newCover)
        val writeV24 = layout.versionMajor == 4

        val rebuiltFrames = mutableListOf<RawFrame>()
        var replacedFrontCover = false

        // Keep untouched opaque frames (TXXX, SYLT, PRIV, POPM, non-front APICs, etc.)
        for (frame in layout.frames) {
            if (frame.id in MANAGED_FRAME_IDS) continue
            if (frame.id == "APIC") {
                if (patch.removeCoverArt) continue
                val picType = extractApicPictureType(frame.payload)
                if (picType == 0x03 && newCover != null) {
                    if (!replacedFrontCover) {
                        replacedFrontCover = true
                    }
                    continue
                }
            }
            rebuiltFrames += frame
        }

        // Write managed text frames
        targetTags.title?.let { rebuiltFrames += buildTextFrame("TIT2", it, writeV24) }
        targetTags.artist?.let { rebuiltFrames += buildTextFrame("TPE1", it, writeV24) }
        targetTags.album?.let { rebuiltFrames += buildTextFrame("TALB", it, writeV24) }
        targetTags.albumArtist?.let { rebuiltFrames += buildTextFrame("TPE2", it, writeV24) }
        targetTags.composer?.let { rebuiltFrames += buildTextFrame("TCOM", it, writeV24) }

        formatSlashPair(targetTags.trackNumber, targetTags.totalTracks)?.let {
            rebuiltFrames += buildTextFrame("TRCK", it, writeV24)
        }
        formatSlashPair(targetTags.discNumber, targetTags.totalDiscs)?.let {
            rebuiltFrames += buildTextFrame("TPOS", it, writeV24)
        }
        targetTags.year?.let {
            val yearId = if (writeV24) "TDRC" else "TYER"
            val yearValue = if (writeV24) it else it.take(4)
            if (yearValue.isNotBlank()) rebuiltFrames += buildTextFrame(yearId, yearValue, writeV24)
        }
        targetTags.genre?.let { rebuiltFrames += buildTextFrame("TCON", it, writeV24) }
        targetTags.comment?.let { rebuiltFrames += buildLangTextFrame("COMM", "eng", it, writeV24) }
        targetTags.lyrics?.let { rebuiltFrames += buildLangTextFrame("USLT", "eng", it, writeV24) }

        if (!patch.removeCoverArt) {
            val coverToWrite = newCover
            if (coverToWrite != null) {
                rebuiltFrames += buildApicFrame(coverToWrite)
            }
        }

        val framesBytes = encodeFrames(rebuiltFrames, writeV24)
        val minTagBytes = 10 + framesBytes.size

        // Check in-place padding reuse fast path (only if ID3v2 is at offset 0 and we don't need to rewrite ID3v1)
        val canReuseInPlace = layout.id3v2Start == 0L &&
            layout.id3v2TotalBytes >= minTagBytes &&
            layout.id3v2TotalBytes <= 64 * 1024 * 1024L &&
            !sanitizeId3v1OnRepair &&
            layout.id3v1Bytes == null

        if (canReuseInPlace) {
            val totalSpan = layout.id3v2TotalBytes.toInt()
            val prefix = ByteArray(totalSpan)
            writeId3v2Header(prefix, writeV24, totalSpan - 10)
            System.arraycopy(framesBytes, 0, prefix, 10, framesBytes.size)
            return targetTags to TagWritePlan.InPlacePrefix(prefix, source.length)
        }

        val paddingBytes = 2048
        val newTagBodySize = framesBytes.size + paddingBytes
        val newId3v2Header = ByteArray(10)
        writeId3v2Header(newId3v2Header, writeV24, newTagBodySize)

        val updatedId3v1 = layout.id3v1Bytes?.let { existingV1 ->
            buildUpdatedId3v1(existingV1, targetTags, sanitizeId3v1OnRepair)
        }

        val plan = TagWritePlan.FullRewrite { out ->
            out.write(newId3v2Header)
            out.write(framesBytes)
            out.write(ByteArray(paddingBytes))
            val audioLen = (layout.tailTagStartOffset - layout.audioStartOffset).coerceAtLeast(0L)
            source.copyRangeTo(layout.audioStartOffset, audioLen, out)
            layout.apev2Bytes?.let { out.write(it) }
            updatedId3v1?.let { out.write(it) }
        }
        return targetTags to plan
    }

    private fun parseLayout(source: RandomAccessSource): Mp3Layout {
        val rawFields = mutableListOf<RawTagField>()
        var id3v2Start = 0L
        var id3v2TotalBytes = 0L
        var versionMajor = 3
        val frames = mutableListOf<RawFrame>()
        var audioStartOffset = 0L

        val head = source.readAt(0L, 10)
        if (head.size >= 10 && BinaryCodecSupport.ascii(head, 0, 3) == "ID3") {
            val ver = BinaryCodecSupport.u8(head, 3)
            val flags = BinaryCodecSupport.u8(head, 5)
            if (ver in 2..4 && BinaryCodecSupport.isSyncsafeBytes(head, 6)) {
                val tagSize = BinaryCodecSupport.syncsafe32(head, 6)
                val footer = if (ver == 4 && (flags and 0x10) != 0) 10 else 0
                if (10L + tagSize + footer > source.length) {
                    throw TagEditException(TagEditError.CorruptContainer("ID3v2 tag size exceeds file length"))
                }
                versionMajor = ver
                id3v2TotalBytes = 10L + tagSize + footer
                audioStartOffset = id3v2TotalBytes
                // Handle rare stacked ID3v2 tags right after the first one
                val postFirst = BinaryCodecSupport.skipLeadingId3v2Headers(source)
                if (postFirst > audioStartOffset) {
                    audioStartOffset = postFirst
                }

                val rawBody = source.readAt(10L, tagSize)
                val body = if (ver == 3 && (flags and 0x80) != 0) {
                    deunsynchronize(rawBody)
                } else {
                    rawBody
                }
                if (ver == 2) {
                    parseV22Frames(body, frames)
                } else {
                    parseV23V24Frames(body, ver, flags, frames)
                }
            } else {
                throw TagEditException(TagEditError.CorruptContainer("Unsupported or corrupt ID3v2 header"))
            }
        }

        // Check tail tags: ID3v1 (last 128 bytes) & APEv2 right before ID3v1 (or EOF)
        var id3v1Bytes: ByteArray? = null
        var tailStart = source.length
        if (source.length >= 128L) {
            val tail128 = source.readAt(source.length - 128L, 128)
            if (tail128.size == 128 && BinaryCodecSupport.ascii(tail128, 0, 3) == "TAG") {
                id3v1Bytes = tail128
                tailStart = source.length - 128L
            }
        }

        var apev2Bytes: ByteArray? = null
        if (tailStart - audioStartOffset >= 32L) {
            val apeFooter = source.readAt(tailStart - 32L, 32)
            if (apeFooter.size == 32 && BinaryCodecSupport.ascii(apeFooter, 0, 8) == "APETAGEX") {
                val apeSize = BinaryCodecSupport.u32LE(apeFooter, 12)
                val apeFlags = BinaryCodecSupport.u32LE(apeFooter, 20)
                val hasHeader = (apeFlags and 0x80000000L) != 0L
                val totalApeSize = apeSize + if (hasHeader) 32L else 0L
                if (totalApeSize in 32L..(tailStart - audioStartOffset)) {
                    apev2Bytes = source.readAt(tailStart - totalApeSize, totalApeSize.toInt())
                    tailStart -= totalApeSize
                }
            }
        }

        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var composer: String? = null
        var trackNumber: Int? = null
        var totalTracks: Int? = null
        var discNumber: Int? = null
        var totalDiscs: Int? = null
        var year: String? = null
        var genre: String? = null
        var comment: String? = null
        var lyrics: String? = null
        var coverArt: EmbeddedCoverArt? = null
        var hasLegacyRisk = false

        fun checkMojibake(key: TagFieldKey, decoded: String, rawTextBytes: ByteArray?, encoding: Int) {
            if (encoding == 0 && rawTextBytes != null && rawTextBytes.any { (it.toInt() and 0xFF) >= 0x80 }) {
                hasLegacyRisk = true
                rawFields += RawTagField(key, decoded, rawTextBytes)
            } else if ((encoding == 3 || encoding == 0) && BinaryCodecSupport.hasSuspiciousLatin1Mojibake(decoded)) {
                hasLegacyRisk = true
                rawFields += RawTagField(key, decoded, BinaryCodecSupport.recoverLatin1Bytes(decoded))
            }
        }

        for (frame in frames) {
            when (frame.id) {
                "TIT2" -> decodeTextFrame(frame.payload)?.let { (text, raw, enc) ->
                    if (title == null) title = text
                    checkMojibake(TagFieldKey.TITLE, text, raw, enc)
                }
                "TPE1" -> decodeTextFrame(frame.payload)?.let { (text, raw, enc) ->
                    if (artist == null) artist = text
                    checkMojibake(TagFieldKey.ARTIST, text, raw, enc)
                }
                "TALB" -> decodeTextFrame(frame.payload)?.let { (text, raw, enc) ->
                    if (album == null) album = text
                    checkMojibake(TagFieldKey.ALBUM, text, raw, enc)
                }
                "TPE2" -> decodeTextFrame(frame.payload)?.let { (text, raw, enc) ->
                    if (albumArtist == null) albumArtist = text
                    checkMojibake(TagFieldKey.ALBUM_ARTIST, text, raw, enc)
                }
                "TCOM" -> decodeTextFrame(frame.payload)?.let { (text, raw, enc) ->
                    if (composer == null) composer = text
                    checkMojibake(TagFieldKey.COMPOSER, text, raw, enc)
                }
                "TRCK" -> decodeTextFrame(frame.payload)?.let { (text, _, _) ->
                    val (num, total) = parseSlashPair(text)
                    if (trackNumber == null) trackNumber = num
                    if (totalTracks == null) totalTracks = total
                }
                "TPOS" -> decodeTextFrame(frame.payload)?.let { (text, _, _) ->
                    val (num, total) = parseSlashPair(text)
                    if (discNumber == null) discNumber = num
                    if (totalDiscs == null) totalDiscs = total
                }
                "TYER", "TDRC" -> decodeTextFrame(frame.payload)?.let { (text, _, _) ->
                    if (year == null || frame.id == "TDRC") year = text
                }
                "TCON" -> decodeTextFrame(frame.payload)?.let { (text, raw, enc) ->
                    val resolvedGenre = resolveId3v1GenreReference(text)
                    if (genre == null) genre = resolvedGenre
                    checkMojibake(TagFieldKey.GENRE, resolvedGenre, raw, enc)
                }
                "COMM" -> decodeLangTextFrame(frame.payload)?.let { (text, raw, enc) ->
                    if (comment == null) comment = text
                    checkMojibake(TagFieldKey.COMMENT, text, raw, enc)
                }
                "USLT" -> decodeLangTextFrame(frame.payload)?.let { (text, raw, enc) ->
                    if (lyrics == null) lyrics = text
                    checkMojibake(TagFieldKey.LYRICS, text, raw, enc)
                }
                "APIC" -> decodeApicFrame(frame.payload)?.let { (picType, art) ->
                    if (picType == 0x03 || coverArt == null) {
                        coverArt = art
                    }
                }
            }
        }

        // Fill missing fields from ID3v1 & capture raw ID3v1 bytes if non-ASCII
        if (id3v1Bytes != null) {
            val v1TitleRaw = trimTrailingZeros(id3v1Bytes, 3, 30)
            val v1ArtistRaw = trimTrailingZeros(id3v1Bytes, 33, 30)
            val v1AlbumRaw = trimTrailingZeros(id3v1Bytes, 63, 30)
            val v1Year = String(trimTrailingZeros(id3v1Bytes, 93, 4), Charsets.ISO_8859_1).trim().takeIf { it.isNotEmpty() }
            val hasTrackByte = id3v1Bytes[125] == 0.toByte() && id3v1Bytes[126] != 0.toByte()
            val v1CommentLen = if (hasTrackByte) 28 else 30
            val v1CommentRaw = trimTrailingZeros(id3v1Bytes, 97, v1CommentLen)
            val v1Track = if (hasTrackByte) (id3v1Bytes[126].toInt() and 0xFF) else null
            val v1GenreIdx = id3v1Bytes[127].toInt() and 0xFF
            val v1Genre = ID3V1_GENRES.getOrNull(v1GenreIdx)

            fun applyV1(key: TagFieldKey, raw: ByteArray, current: String?): String? {
                if (raw.isEmpty()) return current
                val latin = String(raw, Charsets.ISO_8859_1).trim()
                val hasHigh = raw.any { (it.toInt() and 0xFF) >= 0x80 }
                if (hasHigh && rawFields.none { it.key == key }) {
                    hasLegacyRisk = true
                    rawFields += RawTagField(key, current ?: latin, raw)
                }
                return current ?: latin.takeIf { it.isNotEmpty() }
            }

            title = applyV1(TagFieldKey.TITLE, v1TitleRaw, title)
            artist = applyV1(TagFieldKey.ARTIST, v1ArtistRaw, artist)
            album = applyV1(TagFieldKey.ALBUM, v1AlbumRaw, album)
            comment = applyV1(TagFieldKey.COMMENT, v1CommentRaw, comment)
            if (year == null) year = v1Year
            if (trackNumber == null) trackNumber = v1Track
            if (genre == null) genre = v1Genre
        }

        val tags = EditableTrackTags(
            format = AudioTagFormat.MP3,
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            composer = composer,
            trackNumber = trackNumber,
            totalTracks = totalTracks,
            discNumber = discNumber,
            totalDiscs = totalDiscs,
            year = year,
            genre = genre,
            comment = comment,
            lyrics = lyrics,
            coverArt = coverArt,
            hasLegacyEncodingRisk = hasLegacyRisk
        )

        return Mp3Layout(
            id3v2Start = id3v2Start,
            id3v2TotalBytes = id3v2TotalBytes,
            versionMajor = versionMajor,
            frames = frames,
            audioStartOffset = audioStartOffset,
            tailTagStartOffset = tailStart,
            apev2Bytes = apev2Bytes,
            id3v1Bytes = id3v1Bytes,
            parsed = ParsedTagContainer(tags, rawFields)
        )
    }

    private fun parseV22Frames(body: ByteArray, out: MutableList<RawFrame>) {
        var pos = 0
        while (pos + 6 <= body.size) {
            if (body[pos] == 0.toByte()) break
            val id3 = BinaryCodecSupport.ascii(body, pos, 3)
            if (!isValidFrameId(id3)) break
            val size = BinaryCodecSupport.u24BE(body, pos + 3)
            if (size < 0 || pos + 6 + size > body.size) break
            val payload = body.copyOfRange(pos + 6, pos + 6 + size)
            val mappedId = V22_TO_V23_MAP[id3]
            if (mappedId != null) {
                out += RawFrame(mappedId, 0, 0, payload)
            } else if (id3 == "PIC" && payload.size >= 6) {
                // Convert v2.2 PIC: [enc(1B)][fmt(3B)][picType(1B)][desc+NUL][img] -> v2.3 APIC
                val enc = payload[0]
                val fmt = BinaryCodecSupport.ascii(payload, 1, 3).uppercase(Locale.ROOT)
                val mime = if (fmt == "PNG") "image/png" else "image/jpeg"
                val converted = ByteArrayOutputStream()
                converted.write(enc.toInt() and 0xFF)
                converted.write(mime.toByteArray(Charsets.ISO_8859_1))
                converted.write(0)
                converted.write(payload, 4, payload.size - 4)
                out += RawFrame("APIC", 0, 0, converted.toByteArray())
            }
            pos += 6 + size
        }
    }

    private fun parseV23V24Frames(body: ByteArray, ver: Int, headerFlags: Int, out: MutableList<RawFrame>) {
        var pos = 0
        if ((headerFlags and 0x40) != 0) {
            if (pos + 4 > body.size) {
                throw TagEditException(TagEditError.CorruptContainer("Truncated ID3v2 extended header"))
            }
            if (ver == 3) {
                val extSize = BinaryCodecSupport.u32BE(body, pos)
                if (extSize < 0 || pos + 4L + extSize > body.size) {
                    throw TagEditException(TagEditError.CorruptContainer("Invalid ID3v2.3 extended header size"))
                }
                pos += 4 + extSize.toInt()
            } else {
                val extSize = BinaryCodecSupport.syncsafe32(body, pos)
                if (extSize < 6 || pos + extSize > body.size) {
                    throw TagEditException(TagEditError.CorruptContainer("Invalid ID3v2.4 extended header size"))
                }
                pos += extSize
            }
        }

        while (pos + 10 <= body.size) {
            if (body[pos] == 0.toByte()) break
            val frameId = BinaryCodecSupport.ascii(body, pos, 4)
            if (!isValidFrameId(frameId)) break

            val frameSize = if (ver == 3) {
                BinaryCodecSupport.u32BE(body, pos + 4)
            } else {
                resolveV24FrameSize(body, pos)
            }
            if (frameSize < 0 || pos + 10L + frameSize > body.size) break

            val f0 = BinaryCodecSupport.u8(body, pos + 8)
            val f1 = BinaryCodecSupport.u8(body, pos + 9)
            var payload = body.copyOfRange(pos + 10, pos + 10 + frameSize.toInt())

            if (ver == 4) {
                val hasDataLen = (f1 and 0x01) != 0
                val isUnsync = (f1 and 0x02) != 0 || (headerFlags and 0x80) != 0
                val isCompressed = (f1 and 0x08) != 0
                val isEncrypted = (f1 and 0x04) != 0
                if (isEncrypted) {
                    out += RawFrame(frameId, f0, f1, payload)
                    pos += 10 + frameSize.toInt()
                    continue
                }
                if (isUnsync) {
                    payload = deunsynchronize(payload)
                }
                if (hasDataLen && payload.size >= 4) {
                    payload = payload.copyOfRange(4, payload.size)
                }
                if (isCompressed) {
                    payload = try {
                        inflateBytes(payload)
                    } catch (_: Exception) {
                        out += RawFrame(frameId, f0, f1, payload)
                        pos += 10 + frameSize.toInt()
                        continue
                    }
                }
            } else {
                val isCompressed = (f1 and 0x80) != 0
                val isEncrypted = (f1 and 0x40) != 0
                if (isEncrypted) {
                    out += RawFrame(frameId, f0, f1, payload)
                    pos += 10 + frameSize.toInt()
                    continue
                }
                if (isCompressed && payload.size >= 4) {
                    payload = try {
                        inflateBytes(payload.copyOfRange(4, payload.size))
                    } catch (_: Exception) {
                        out += RawFrame(frameId, f0, f1, payload)
                        pos += 10 + frameSize.toInt()
                        continue
                    }
                }
            }

            out += RawFrame(frameId, 0, 0, payload)
            pos += 10 + frameSize.toInt()
        }
    }

    private fun resolveV24FrameSize(body: ByteArray, pos: Int): Long {
        val be32 = BinaryCodecSupport.u32BE(body, pos + 4)
        if (!BinaryCodecSupport.isSyncsafeBytes(body, pos + 4)) {
            return be32
        }
        val syncsafe = BinaryCodecSupport.syncsafe32(body, pos + 4).toLong()
        if (syncsafe == be32) return syncsafe

        fun landsCleanly(candidateSize: Long): Boolean {
            if (candidateSize < 0L || pos + 10L + candidateSize > body.size) return false
            val next = (pos + 10L + candidateSize).toInt()
            if (next == body.size) return true
            if (body[next] == 0.toByte()) return true
            return next + 4 <= body.size && isValidFrameId(BinaryCodecSupport.ascii(body, next, 4))
        }

        val syncOk = landsCleanly(syncsafe)
        val beOk = landsCleanly(be32)
        return if (!syncOk && beOk) be32 else syncsafe
    }

    private fun isValidFrameId(id: String): Boolean =
        id.isNotEmpty() && id.all { it in 'A'..'Z' || it in '0'..'9' }

    private fun deunsynchronize(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(bytes.size)
        var i = 0
        while (i < bytes.size) {
            val b = bytes[i]
            out.write(b.toInt() and 0xFF)
            if ((b.toInt() and 0xFF) == 0xFF && i + 1 < bytes.size && bytes[i + 1] == 0.toByte()) {
                i += 2
            } else {
                i++
            }
        }
        return out.toByteArray()
    }

    private fun inflateBytes(compressed: ByteArray): ByteArray {
        val inflater = Inflater()
        return try {
            inflater.setInput(compressed)
            val out = ByteArrayOutputStream()
            val buf = ByteArray(4096)
            while (!inflater.finished()) {
                val count = inflater.inflate(buf)
                if (count == 0) {
                    if (inflater.needsInput()) break
                    if (inflater.needsDictionary()) break
                }
                out.write(buf, 0, count)
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
    }

    private data class DecodedText(val text: String, val rawBytes: ByteArray?, val encoding: Int)

    private fun decodeTextFrame(payload: ByteArray): DecodedText? {
        if (payload.isEmpty()) return null
        val enc = BinaryCodecSupport.u8(payload, 0)
        val raw = payload.copyOfRange(1, payload.size)
        val trimmedRaw = trimEncodedTerminators(raw, enc)
        val text = decodeEncodedString(trimmedRaw, enc).trimEnd('\u0000').trim()
        return if (text.isEmpty() && trimmedRaw.isEmpty()) null else DecodedText(text, trimmedRaw, enc)
    }

    private fun decodeLangTextFrame(payload: ByteArray): DecodedText? {
        if (payload.size < 4) return null
        val enc = BinaryCodecSupport.u8(payload, 0)
        val afterLang = payload.copyOfRange(4, payload.size)
        val descEnd = findTerminatorEnd(afterLang, 0, enc)
        val textStart = minOf(descEnd, afterLang.size)
        val rawText = trimEncodedTerminators(afterLang.copyOfRange(textStart, afterLang.size), enc)
        val text = decodeEncodedString(rawText, enc).trimEnd('\u0000').trim()
        return if (text.isEmpty() && rawText.isEmpty()) null else DecodedText(text, rawText, enc)
    }

    private fun extractApicPictureType(payload: ByteArray): Int {
        if (payload.size < 3) return -1
        val mimeEnd = findTerminatorEnd(payload, 1, 0)
        return if (mimeEnd < payload.size) BinaryCodecSupport.u8(payload, mimeEnd) else -1
    }

    private fun decodeApicFrame(payload: ByteArray): Pair<Int, EmbeddedCoverArt>? {
        if (payload.size < 4) return null
        val enc = BinaryCodecSupport.u8(payload, 0)
        val mimeEnd = findTerminatorEnd(payload, 1, 0) // MIME is always ISO-8859-1 NUL-terminated
        if (mimeEnd >= payload.size) return null
        val mimeRaw = String(payload, 1, (mimeEnd - 1).coerceAtLeast(0), Charsets.ISO_8859_1).trim()
        val picType = BinaryCodecSupport.u8(payload, mimeEnd)
        val descEnd = findTerminatorEnd(payload, mimeEnd + 1, enc)
        if (descEnd >= payload.size) return null
        val imageBytes = payload.copyOfRange(descEnd, payload.size)
        if (imageBytes.isEmpty()) return null
        val mime = BinaryCodecSupport.detectImageMimeType(imageBytes, mimeRaw.takeIf { it.contains('/') })
        return picType to EmbeddedCoverArt(imageBytes, mime)
    }

    /**
     * Scans for NUL terminator respecting 2-byte alignment for UTF-16 (`enc == 1 || enc == 2`),
     * so a `0x00` high/low byte inside a UTF-16 code unit (e.g. `0x00 0x41` or `0x41 0x00`) is NEVER
     * mistaken for a terminator. Returns index immediately AFTER the terminator.
     */
    private fun findTerminatorEnd(bytes: ByteArray, start: Int, encoding: Int): Int {
        if (start >= bytes.size) return bytes.size
        return if (encoding == 1 || encoding == 2) {
            var pos = start
            while (pos + 1 < bytes.size) {
                if (bytes[pos] == 0.toByte() && bytes[pos + 1] == 0.toByte()) {
                    return pos + 2
                }
                pos += 2
            }
            bytes.size
        } else {
            var pos = start
            while (pos < bytes.size) {
                if (bytes[pos] == 0.toByte()) return pos + 1
                pos++
            }
            bytes.size
        }
    }

    private fun trimEncodedTerminators(bytes: ByteArray, encoding: Int): ByteArray {
        var end = bytes.size
        if (encoding == 1 || encoding == 2) {
            while (end >= 2 && bytes[end - 2] == 0.toByte() && bytes[end - 1] == 0.toByte()) {
                end -= 2
            }
        } else {
            while (end >= 1 && bytes[end - 1] == 0.toByte()) {
                end -= 1
            }
        }
        return if (end == bytes.size) bytes else bytes.copyOfRange(0, end)
    }

    private fun decodeEncodedString(bytes: ByteArray, encoding: Int): String {
        if (bytes.isEmpty()) return ""
        return when (encoding) {
            0 -> String(bytes, Charsets.ISO_8859_1)
            1 -> decodeUtf16WithBom(bytes)
            2 -> String(bytes, Charsets.UTF_16BE)
            3 -> String(bytes, Charsets.UTF_8)
            else -> String(bytes, Charsets.UTF_8)
        }
    }

    private fun decodeUtf16WithBom(bytes: ByteArray): String {
        if (bytes.size >= 2) {
            val b0 = BinaryCodecSupport.u8(bytes, 0)
            val b1 = BinaryCodecSupport.u8(bytes, 1)
            if (b0 == 0xFF && b1 == 0xFE) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            }
            if (b0 == 0xFE && b1 == 0xFF) {
                return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
            }
            // Missing BOM fallback: check whether even bytes are mostly zero (BE) vs odd bytes (LE)
            if (b0 == 0 && b1 != 0) {
                return String(bytes, Charsets.UTF_16BE)
            }
        }
        return String(bytes, Charsets.UTF_16LE)
    }

    private fun encodeTextPayload(text: String, writeV24: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        if (writeV24) {
            out.write(0x03)
            out.write(text.toByteArray(Charsets.UTF_8))
        } else if (BinaryCodecSupport.isPureAscii(text)) {
            out.write(0x00)
            out.write(text.toByteArray(Charsets.ISO_8859_1))
        } else {
            out.write(0x01)
            out.write(0xFF)
            out.write(0xFE)
            out.write(text.toByteArray(Charsets.UTF_16LE))
        }
        return out.toByteArray()
    }

    private fun buildTextFrame(id: String, text: String, writeV24: Boolean): RawFrame =
        RawFrame(id, 0, 0, encodeTextPayload(text, writeV24))

    private fun buildLangTextFrame(id: String, lang: String, text: String, writeV24: Boolean): RawFrame {
        val out = ByteArrayOutputStream()
        val langBytes = lang.padEnd(3, ' ').take(3).toByteArray(Charsets.ISO_8859_1)
        if (writeV24) {
            out.write(0x03)
            out.write(langBytes)
            out.write(0x00) // empty description NUL
            out.write(text.toByteArray(Charsets.UTF_8))
        } else if (BinaryCodecSupport.isPureAscii(text)) {
            out.write(0x00)
            out.write(langBytes)
            out.write(0x00)
            out.write(text.toByteArray(Charsets.ISO_8859_1))
        } else {
            out.write(0x01)
            out.write(langBytes)
            out.write(0xFF)
            out.write(0xFE)
            out.write(0x00)
            out.write(0x00) // UTF-16 NUL desc
            out.write(text.toByteArray(Charsets.UTF_16LE))
        }
        return RawFrame(id, 0, 0, out.toByteArray())
    }

    private fun buildApicFrame(cover: EmbeddedCoverArt): RawFrame {
        val mime = BinaryCodecSupport.detectImageMimeType(cover.bytes, cover.mimeType)
        val out = ByteArrayOutputStream(32 + cover.bytes.size)
        out.write(0x00) // ISO-8859-1
        out.write(mime.toByteArray(Charsets.ISO_8859_1))
        out.write(0x00)
        out.write(0x03) // Front Cover
        out.write(0x00) // empty description
        out.write(cover.bytes)
        return RawFrame("APIC", 0, 0, out.toByteArray())
    }

    private fun encodeFrames(frames: List<RawFrame>, writeV24: Boolean): ByteArray {
        val out = ByteArrayOutputStream()
        for (frame in frames) {
            val idBytes = frame.id.take(4).padEnd(4, ' ').toByteArray(Charsets.ISO_8859_1)
            out.write(idBytes)
            if (writeV24) {
                BinaryCodecSupport.writeSyncsafe32(out, frame.payload.size)
            } else {
                BinaryCodecSupport.writeU32BE(out, frame.payload.size.toLong())
            }
            out.write(frame.flags0)
            out.write(frame.flags1)
            out.write(frame.payload)
        }
        return out.toByteArray()
    }

    private fun writeId3v2Header(buf: ByteArray, writeV24: Boolean, bodySize: Int) {
        buf[0] = 'I'.code.toByte()
        buf[1] = 'D'.code.toByte()
        buf[2] = '3'.code.toByte()
        buf[3] = if (writeV24) 4 else 3
        buf[4] = 0
        buf[5] = 0
        buf[6] = ((bodySize ushr 21) and 0x7F).toByte()
        buf[7] = ((bodySize ushr 14) and 0x7F).toByte()
        buf[8] = ((bodySize ushr 7) and 0x7F).toByte()
        buf[9] = (bodySize and 0x7F).toByte()
    }

    private fun buildUpdatedId3v1(
        existing: ByteArray,
        tags: EditableTrackTags,
        sanitizeAscii: Boolean
    ): ByteArray {
        val out = existing.copyOf()
        fun writeFixed(offset: Int, maxLen: Int, value: String?) {
            val clean = if (value == null) "" else if (sanitizeAscii && !BinaryCodecSupport.isPureAscii(value)) {
                value.filter { it.code in 0x20..0x7E }
            } else value
            val bytes = clean.toByteArray(Charsets.ISO_8859_1)
            for (i in 0 until maxLen) {
                out[offset + i] = if (i < bytes.size) bytes[i] else 0
            }
        }
        writeFixed(3, 30, tags.title)
        writeFixed(33, 30, tags.artist)
        writeFixed(63, 30, tags.album)
        writeFixed(93, 4, tags.year?.take(4))
        val track = tags.trackNumber?.takeIf { it in 1..255 }
        if (track != null) {
            writeFixed(97, 28, tags.comment)
            out[125] = 0
            out[126] = track.toByte()
        } else {
            writeFixed(97, 30, tags.comment)
        }
        val genreIdx = tags.genre?.let { g ->
            ID3V1_GENRES.indexOfFirst { it.equals(g, ignoreCase = true) }.takeIf { it >= 0 }
        }
        if (genreIdx != null) {
            out[127] = genreIdx.toByte()
        }
        return out
    }

    private fun trimTrailingZeros(bytes: ByteArray, offset: Int, length: Int): ByteArray {
        var end = minOf(bytes.size, offset + length)
        while (end > offset && (bytes[end - 1] == 0.toByte() || bytes[end - 1] == ' '.code.toByte())) {
            end--
        }
        return if (end <= offset) ByteArray(0) else bytes.copyOfRange(offset, end)
    }

    private fun parseSlashPair(text: String): Pair<Int?, Int?> {
        val parts = text.split('/')
        val first = parts.getOrNull(0)?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        val second = parts.getOrNull(1)?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        return first to second
    }

    private fun formatSlashPair(num: Int?, total: Int?): String? {
        if (num == null) return null
        return if (total != null && total > 0) "$num/$total" else num.toString()
    }

    private fun resolveId3v1GenreReference(raw: String): String {
        val trimmed = raw.trim()
        val match = Regex("""^\((\d{1,3})\)(.*)$""").matchEntire(trimmed)
        if (match != null) {
            val idx = match.groupValues[1].toIntOrNull()
            val rest = match.groupValues[2].trim()
            if (rest.isNotEmpty()) return rest
            if (idx != null && idx in ID3V1_GENRES.indices) return ID3V1_GENRES[idx]
        }
        val bareIdx = trimmed.toIntOrNull()
        if (bareIdx != null && bareIdx in ID3V1_GENRES.indices) {
            return ID3V1_GENRES[bareIdx]
        }
        return trimmed
    }

    private val ID3V1_GENRES = listOf(
        "Blues", "Classic Rock", "Country", "Dance", "Disco", "Funk", "Grunge", "Hip-Hop", "Jazz", "Metal",
        "New Age", "Oldies", "Other", "Pop", "R&B", "Rap", "Reggae", "Rock", "Techno", "Industrial",
        "Alternative", "Ska", "Death Metal", "Pranks", "Soundtrack", "Euro-Techno", "Ambient", "Trip-Hop",
        "Vocal", "Jazz+Funk", "Fusion", "Trance", "Classical", "Instrumental", "Acid", "House", "Game",
        "Sound Clip", "Gospel", "Noise", "AlternRock", "Bass", "Soul", "Punk", "Space", "Meditative",
        "Instrumental Pop", "Instrumental Rock", "Ethnic", "Gothic", "Darkwave", "Techno-Industrial",
        "Electronic", "Pop-Folk", "Eurodance", "Dream", "Southern Rock", "Comedy", "Cult", "Gangsta",
        "Top 40", "Christian Rap", "Pop/Funk", "Jungle", "Native American", "Cabaret", "New Wave",
        "Psychadelic", "Rave", "Showtunes", "Trailer", "Lo-Fi", "Tribal", "Acid Punk", "Acid Jazz",
        "Polka", "Retro", "Musical", "Rock & Roll", "Hard Rock"
    )
}
