package com.twilightecho.android.adapters.tags

import java.io.ByteArrayOutputStream
import java.util.Base64

/**
 * Pure-Kotlin Ogg Vorbis (`\x03vorbis` + framing `0x01` + `\x05vorbis`) and Ogg Opus (`OpusTags`) codec.
 * Implements RFC 3533 MSB-first non-reflected CRC32 (`0x04C11DB7`), multi-page header pagination
 * (`65,025` bytes max per page, `0x00` lacing on 255-multiple packets), `METADATA_BLOCK_PICTURE`,
 * and audio page sequence + CRC re-calculation.
 */
object OggTagCodec {

    private const val MAX_OGG_PAGE_PAYLOAD = 255 * 255 // 65,025 bytes

    private data class OggPage(
        val offset: Long,
        val totalSize: Int,
        val headerType: Int,
        val granulePosition: Long,
        val serialNumber: Long,
        val sequenceNumber: Long,
        val lacingTable: ByteArray,
        val payload: ByteArray
    )

    private data class OggHeaderLayout(
        val format: AudioTagFormat,
        val bosPageBytes: ByteArray,
        val serialNumber: Long,
        val commentData: FlacTagCodec.VorbisCommentData,
        val vorbisSetupPacket: ByteArray?,
        val firstAudioPageOffset: Long,
        val trailingAudioPacketFromSharedHeaderPage: ByteArray?,
        val parsed: ParsedTagContainer
    )

    /** RFC 3533 / Ogg MSB-first non-reflected CRC-32 (`0x04C11DB7`, init 0, no final XOR). */
    internal object OggCrc32 {
        private val TABLE = IntArray(256).apply {
            for (i in 0 until 256) {
                var r = i shl 24
                for (bit in 0 until 8) {
                    r = if ((r and 0x80000000.toInt()) != 0) {
                        (r shl 1) xor 0x04C11DB7
                    } else {
                        r shl 1
                    }
                }
                this[i] = r
            }
        }

        fun compute(pageBytes: ByteArray): Int {
            var crc = 0
            for (i in pageBytes.indices) {
                val b = if (i in 22..25) 0 else (pageBytes[i].toInt() and 0xFF)
                crc = (crc shl 8) xor TABLE[((crc ushr 24) xor b) and 0xFF]
            }
            return crc
        }

        fun stamp(pageBytes: ByteArray) {
            pageBytes[22] = 0
            pageBytes[23] = 0
            pageBytes[24] = 0
            pageBytes[25] = 0
            val crc = compute(pageBytes)
            BinaryCodecSupport.putU32LE(pageBytes, 22, crc.toLong() and 0xFFFFFFFFL)
        }
    }

    fun read(source: RandomAccessSource): ParsedTagContainer = parseHeaderLayout(source).parsed

    fun planWrite(
        source: RandomAccessSource,
        patch: TrackTagPatch,
        newCover: EmbeddedCoverArt? = null
    ): Pair<EditableTrackTags, TagWritePlan> {
        val layout = parseHeaderLayout(source)
        val current = layout.parsed.tags
        val targetTags = BinaryCodecSupport.buildPatchedTags(current, patch, newCover)

        val updatedComments = FlacTagCodec.applyPatchToVorbisComments(
            existing = layout.commentData,
            target = targetTags,
            patch = patch,
            extraManagedKeysToStrip = setOf("METADATA_BLOCK_PICTURE", "COVERART", "COVERARTMIME")
        )

        val entries = updatedComments.entries.toMutableList()
        if (!patch.removeCoverArt) {
            val coverToWrite = newCover ?: current.coverArt
            if (coverToWrite != null) {
                val picBytes = FlacTagCodec.encodeFlacPictureBlock(coverToWrite)
                val b64 = Base64.getEncoder().encodeToString(picBytes)
                entries += "METADATA_BLOCK_PICTURE" to b64
            }
        }
        val finalComments = updatedComments.copy(entries = entries)
        val encodedComment = FlacTagCodec.encodeVorbisComment(finalComments)

        val commentPacket = ByteArrayOutputStream(16 + encodedComment.size).apply {
            if (layout.format == AudioTagFormat.OGG_VORBIS) {
                write(0x03)
                write("vorbis".toByteArray(Charsets.ISO_8859_1))
                write(encodedComment)
                write(0x01) // Mandatory Vorbis comment framing bit!
            } else {
                write("OpusTags".toByteArray(Charsets.ISO_8859_1))
                write(encodedComment) // OpusTags has NO framing byte
            }
        }.toByteArray()

        val headerPages = mutableListOf<ByteArray>()
        var nextSeq = 1L

        val commentPages = paginatePacket(
            packet = commentPacket,
            serialNumber = layout.serialNumber,
            startSeq = nextSeq,
            finalGranulePosition = 0L
        )
        headerPages += commentPages
        nextSeq += commentPages.size

        if (layout.format == AudioTagFormat.OGG_VORBIS) {
            val setup = layout.vorbisSetupPacket
                ?: throw TagEditException(TagEditError.CorruptContainer("Vorbis stream missing setup codebook packet"))
            val setupPages = paginatePacket(
                packet = setup,
                serialNumber = layout.serialNumber,
                startSeq = nextSeq,
                finalGranulePosition = 0L
            )
            headerPages += setupPages
            nextSeq += setupPages.size
        }

        val plan = TagWritePlan.FullRewrite { out ->
            out.write(layout.bosPageBytes)
            headerPages.forEach { out.write(it) }
            if (layout.trailingAudioPacketFromSharedHeaderPage != null) {
                val extraPages = paginatePacket(
                    packet = layout.trailingAudioPacketFromSharedHeaderPage,
                    serialNumber = layout.serialNumber,
                    startSeq = nextSeq,
                    finalGranulePosition = 0L
                )
                extraPages.forEach { out.write(it) }
                nextSeq += extraPages.size
            }
            streamResequencedAudioPages(source, layout.firstAudioPageOffset, nextSeq, out)
        }
        return targetTags to plan
    }

    private fun parseHeaderLayout(source: RandomAccessSource): OggHeaderLayout {
        val bosPage = readPage(source, 0L)
            ?: throw TagEditException(TagEditError.CorruptContainer("Missing Ogg BOS page"))
        val bosPayload = bosPage.payload
        val format = when {
            bosPayload.size >= 7 && bosPayload[0] == 0x01.toByte() &&
                BinaryCodecSupport.ascii(bosPayload, 1, 6) == "vorbis" -> AudioTagFormat.OGG_VORBIS
            bosPayload.size >= 8 && BinaryCodecSupport.ascii(bosPayload, 0, 8) == "OpusHead" -> AudioTagFormat.OGG_OPUS
            else -> throw TagEditException(TagEditError.UnsupportedFormat("OGG_CODEC", "Only Ogg Vorbis and Ogg Opus are supported"))
        }
        val bosPageBytes = source.readAt(0L, bosPage.totalSize)
        val serial = bosPage.serialNumber

        // Reassemble packets starting from page 1
        var offset = bosPage.totalSize.toLong()
        val neededPackets = if (format == AudioTagFormat.OGG_VORBIS) 2 else 1
        val completedPackets = mutableListOf<ByteArray>()
        val packetBuffer = ByteArrayOutputStream()
        var trailingAudioPacket: ByteArray? = null

        var guard = 0
        while (completedPackets.size < neededPackets && offset < source.length && guard < 2048) {
            guard++
            val page = readPage(source, offset)
                ?: throw TagEditException(TagEditError.CorruptContainer("Truncated Ogg header page at $offset"))
            offset += page.totalSize

            var payloadPos = 0
            for (segIdx in page.lacingTable.indices) {
                val segLen = page.lacingTable[segIdx].toInt() and 0xFF
                if (payloadPos + segLen > page.payload.size) {
                    throw TagEditException(TagEditError.CorruptContainer("Ogg segment exceeds page payload"))
                }
                packetBuffer.write(page.payload, payloadPos, segLen)
                payloadPos += segLen
                if (segLen < 255) {
                    val pkt = packetBuffer.toByteArray()
                    packetBuffer.reset()
                    if (completedPackets.size < neededPackets) {
                        completedPackets += pkt
                    } else {
                        // Rare edge case: an audio packet shared the same page as the last header packet
                        trailingAudioPacket = pkt
                    }
                }
            }
        }

        if (completedPackets.size < neededPackets) {
            throw TagEditException(TagEditError.CorruptContainer("Incomplete Ogg header packets"))
        }

        val commentPacket = completedPackets[0]
        val commentData = when (format) {
            AudioTagFormat.OGG_VORBIS -> {
                if (commentPacket.size < 8 || commentPacket[0] != 0x03.toByte() ||
                    BinaryCodecSupport.ascii(commentPacket, 1, 6) != "vorbis"
                ) {
                    throw TagEditException(TagEditError.CorruptContainer("Invalid Vorbis comment packet header"))
                }
                FlacTagCodec.decodeVorbisComment(commentPacket.copyOfRange(7, commentPacket.size))
            }
            AudioTagFormat.OGG_OPUS -> {
                if (commentPacket.size < 8 || BinaryCodecSupport.ascii(commentPacket, 0, 8) != "OpusTags") {
                    throw TagEditException(TagEditError.CorruptContainer("Invalid OpusTags packet header"))
                }
                FlacTagCodec.decodeVorbisComment(commentPacket.copyOfRange(8, commentPacket.size))
            }
            else -> error("unreachable")
        }

        val setupPacket = if (format == AudioTagFormat.OGG_VORBIS) completedPackets[1] else null
        var coverArt: EmbeddedCoverArt? = null
        val picEntry = commentData.entries.firstOrNull { it.first.equals("METADATA_BLOCK_PICTURE", ignoreCase = true) }
        if (picEntry != null) {
            val decoded = runCatching { Base64.getDecoder().decode(picEntry.second.trim()) }.getOrNull()
            if (decoded != null) {
                coverArt = FlacTagCodec.decodeFlacPictureBlock(decoded)?.second
            }
        } else {
            val legacyArt = commentData.entries.firstOrNull { it.first.equals("COVERART", ignoreCase = true) }?.second
            val legacyMime = commentData.entries.firstOrNull { it.first.equals("COVERARTMIME", ignoreCase = true) }?.second
            if (!legacyArt.isNullOrBlank()) {
                val bytes = runCatching { Base64.getDecoder().decode(legacyArt.trim()) }.getOrNull()
                if (bytes != null && bytes.isNotEmpty()) {
                    coverArt = EmbeddedCoverArt(bytes, BinaryCodecSupport.detectImageMimeType(bytes, legacyMime))
                }
            }
        }

        val rawFields = mutableListOf<RawTagField>()
        val tags = FlacTagCodec.vorbisCommentsToEditableTags(
            format = format,
            comments = commentData,
            coverArt = coverArt,
            rawFieldsOut = rawFields
        )

        return OggHeaderLayout(
            format = format,
            bosPageBytes = bosPageBytes,
            serialNumber = serial,
            commentData = commentData,
            vorbisSetupPacket = setupPacket,
            firstAudioPageOffset = offset,
            trailingAudioPacketFromSharedHeaderPage = trailingAudioPacket,
            parsed = ParsedTagContainer(tags, rawFields)
        )
    }

    private fun readPage(source: RandomAccessSource, offset: Long): OggPage? {
        val hdr = source.readAt(offset, 27)
        if (hdr.size < 27 || BinaryCodecSupport.ascii(hdr, 0, 4) != "OggS") return null
        val headerType = BinaryCodecSupport.u8(hdr, 5)
        val granule = BinaryCodecSupport.u64LE(hdr, 6)
        val serial = BinaryCodecSupport.u32LE(hdr, 14)
        val seq = BinaryCodecSupport.u32LE(hdr, 18)
        val numSegments = BinaryCodecSupport.u8(hdr, 26)
        val lacing = source.readAt(offset + 27, numSegments)
        if (lacing.size < numSegments) return null
        var payloadSize = 0
        for (b in lacing) payloadSize += (b.toInt() and 0xFF)
        val payload = source.readAt(offset + 27 + numSegments, payloadSize)
        if (payload.size < payloadSize) return null
        return OggPage(
            offset = offset,
            totalSize = 27 + numSegments + payloadSize,
            headerType = headerType,
            granulePosition = granule,
            serialNumber = serial,
            sequenceNumber = seq,
            lacingTable = lacing,
            payload = payload
        )
    }

    internal fun paginatePacket(
        packet: ByteArray,
        serialNumber: Long,
        startSeq: Long,
        finalGranulePosition: Long
    ): List<ByteArray> {
        val pages = mutableListOf<ByteArray>()
        var offset = 0
        var seq = startSeq
        var first = true

        while (true) {
            val remaining = packet.size - offset
            val isLastPageForPacket = remaining < MAX_OGG_PAGE_PAYLOAD
            val chunkLen = minOf(remaining, MAX_OGG_PAGE_PAYLOAD)

            val fullSegs = chunkLen / 255
            val remSeg = chunkLen % 255
            // Append 0x00 terminating lacing byte if packet finishes on exact multiple of 255
            val needsZeroTerminator = isLastPageForPacket && (remSeg == 0)
            val segCount = fullSegs + (if (remSeg > 0) 1 else 0) + (if (needsZeroTerminator) 1 else 0)

            val pageBytes = ByteArray(27 + segCount + chunkLen)
            pageBytes[0] = 'O'.code.toByte()
            pageBytes[1] = 'g'.code.toByte()
            pageBytes[2] = 'g'.code.toByte()
            pageBytes[3] = 'S'.code.toByte()
            pageBytes[4] = 0x00 // version
            pageBytes[5] = if (first) 0x00 else 0x01 // continued packet flag
            val granule = if (isLastPageForPacket) finalGranulePosition else -1L
            BinaryCodecSupport.putU32LE(pageBytes, 6, granule and 0xFFFFFFFFL)
            BinaryCodecSupport.putU32LE(pageBytes, 10, granule ushr 32)
            BinaryCodecSupport.putU32LE(pageBytes, 14, serialNumber)
            BinaryCodecSupport.putU32LE(pageBytes, 18, seq)
            pageBytes[26] = segCount.toByte()

            var lIdx = 27
            repeat(fullSegs) { pageBytes[lIdx++] = 0xFF.toByte() }
            if (remSeg > 0) pageBytes[lIdx++] = remSeg.toByte()
            if (needsZeroTerminator) pageBytes[lIdx++] = 0x00

            if (chunkLen > 0) {
                System.arraycopy(packet, offset, pageBytes, 27 + segCount, chunkLen)
            }
            OggCrc32.stamp(pageBytes)
            pages += pageBytes

            offset += chunkLen
            seq++
            first = false
            if (isLastPageForPacket) break
        }
        return pages
    }

    private fun streamResequencedAudioPages(
        source: RandomAccessSource,
        startOffset: Long,
        startSeq: Long,
        out: java.io.OutputStream
    ) {
        var pos = startOffset
        var seq = startSeq
        while (pos + 27L <= source.length) {
            val hdr = source.readAt(pos, 27)
            if (hdr.size < 27 || BinaryCodecSupport.ascii(hdr, 0, 4) != "OggS") {
                throw TagEditException(TagEditError.CorruptContainer("Corrupt Ogg audio page marker at $pos"))
            }
            val numSegments = BinaryCodecSupport.u8(hdr, 26)
            val lacing = source.readAt(pos + 27L, numSegments)
            if (lacing.size < numSegments) {
                throw TagEditException(TagEditError.CorruptContainer("Truncated Ogg audio lacing table at $pos"))
            }
            var payloadSize = 0
            for (b in lacing) payloadSize += (b.toInt() and 0xFF)
            val totalSize = 27 + numSegments + payloadSize
            if (pos + totalSize > source.length) {
                throw TagEditException(TagEditError.CorruptContainer("Truncated Ogg audio page at $pos"))
            }
            val pageBytes = source.readAt(pos, totalSize)
            BinaryCodecSupport.putU32LE(pageBytes, 18, seq)
            OggCrc32.stamp(pageBytes)
            out.write(pageBytes)

            pos += totalSize
            seq++
        }
    }
}
