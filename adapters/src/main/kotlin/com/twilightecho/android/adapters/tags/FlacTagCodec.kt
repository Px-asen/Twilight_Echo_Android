package com.twilightecho.android.adapters.tags

import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Pure-Kotlin FLAC metadata codec (`STREAMINFO`, `VORBIS_COMMENT`, `PICTURE`, `PADDING`).
 * Preserves `STREAMINFO`, `SEEKTABLE`, `APPLICATION`, `CUESHEET`, non-front `PICTURE` blocks,
 * unedited Vorbis comment fields (`REPLAYGAIN_*`, `ENCODER`), and all audio frames verbatim.
 */
object FlacTagCodec {

    private const val MAX_FLAC_BLOCK_SIZE = 16_777_215 // 2^24 - 1
    private const val DEFAULT_PADDING_BYTES = 4096

    internal data class VorbisCommentData(
        val vendor: String,
        val entries: List<Pair<String, String>>
    )

    private data class MetadataBlock(
        val type: Int,
        val payload: ByteArray
    )

    private data class FlacLayout(
        val leadingId3v2Bytes: ByteArray?,
        val flacStartOffset: Long,
        val audioFramesStartOffset: Long,
        val streamInfoBlock: MetadataBlock,
        val preservedBlocks: List<MetadataBlock>,
        val vorbisComment: VorbisCommentData,
        val parsed: ParsedTagContainer
    )

    fun read(source: RandomAccessSource): ParsedTagContainer = parseLayout(source).parsed

    fun planWrite(
        source: RandomAccessSource,
        patch: TrackTagPatch,
        newCover: EmbeddedCoverArt? = null
    ): Pair<EditableTrackTags, TagWritePlan> {
        val layout = parseLayout(source)
        val current = layout.parsed.tags
        val targetTags = BinaryCodecSupport.buildPatchedTags(current, patch, newCover)

        val updatedComments = applyPatchToVorbisComments(layout.vorbisComment, targetTags, patch)
        val commentBlock = MetadataBlock(4, encodeVorbisComment(updatedComments))

        val frontPictureBlock = if (!patch.removeCoverArt && newCover != null) {
            val picPayload = encodeFlacPictureBlock(newCover)
            if (picPayload.size > MAX_FLAC_BLOCK_SIZE) {
                throw TagEditException(
                    TagEditError.UnsupportedFormat(
                        "FLAC_PICTURE_TOO_LARGE",
                        "FLAC PICTURE block exceeds 16 MiB limit (${picPayload.size} bytes)"
                    )
                )
            }
            MetadataBlock(6, picPayload)
        } else {
            null
        }

        val contentBlocks = buildList {
            add(layout.streamInfoBlock)
            for (block in layout.preservedBlocks) {
                if (block.type == 6) {
                    if (patch.removeCoverArt) continue
                    if (newCover != null) {
                        val picType = if (block.payload.size >= 4) BinaryCodecSupport.u32BE(block.payload, 0).toInt() else -1
                        if (picType == 3) continue // replaced front cover
                    }
                }
                add(block)
            }
            add(commentBlock)
            if (frontPictureBlock != null) add(frontPictureBlock)
        }

        val contentByteSize = contentBlocks.sumOf { 4L + it.payload.size }
        val leadingLen = layout.leadingId3v2Bytes?.size?.toLong() ?: 0L
        val newContentEnd = leadingLen + 4L + contentByteSize
        val slack = layout.audioFramesStartOffset - newContentEnd

        // Critical edge case: a PADDING block requires a 4-byte header -> slack == 0 OR slack >= 4
        if (slack == 0L || slack >= 4L) {
            val finalBlocks = if (slack >= 4L) {
                contentBlocks + MetadataBlock(1, ByteArray((slack - 4L).toInt()))
            } else {
                contentBlocks
            }
            val prefixOut = ByteArrayOutputStream(layout.audioFramesStartOffset.toInt())
            layout.leadingId3v2Bytes?.let { prefixOut.write(it) }
            prefixOut.write("fLaC".toByteArray(Charsets.ISO_8859_1))
            writeMetadataBlocks(prefixOut, finalBlocks)
            return targetTags to TagWritePlan.InPlacePrefix(prefixOut.toByteArray(), source.length)
        }

        // slack in 1..3 or slack < 0 -> rewrite file with clean 4096-byte PADDING block
        val fullBlocks = contentBlocks + MetadataBlock(1, ByteArray(DEFAULT_PADDING_BYTES))
        val plan = TagWritePlan.FullRewrite { out ->
            layout.leadingId3v2Bytes?.let { out.write(it) }
            out.write("fLaC".toByteArray(Charsets.ISO_8859_1))
            writeMetadataBlocks(out, fullBlocks)
            val audioLen = (source.length - layout.audioFramesStartOffset).coerceAtLeast(0L)
            source.copyRangeTo(layout.audioFramesStartOffset, audioLen, out)
        }
        return targetTags to plan
    }

    private fun parseLayout(source: RandomAccessSource): FlacLayout {
        val flacStart = BinaryCodecSupport.skipLeadingId3v2Headers(source)
        val leadingId3 = if (flacStart > 0L) source.readAt(0L, flacStart.toInt()) else null
        val magic = source.readAt(flacStart, 4)
        if (magic.size < 4 || BinaryCodecSupport.ascii(magic, 0, 4) != "fLaC") {
            throw TagEditException(TagEditError.CorruptContainer("Missing fLaC stream marker"))
        }

        var pos = flacStart + 4L
        var streamInfo: MetadataBlock? = null
        val preserved = mutableListOf<MetadataBlock>()
        var vorbisComment: VorbisCommentData? = null
        var isLast = false

        var guard = 0
        while (!isLast && pos + 4L <= source.length && guard < 1024) {
            guard++
            val header = source.readAt(pos, 4)
            if (header.size < 4) {
                throw TagEditException(TagEditError.CorruptContainer("Truncated FLAC metadata block header"))
            }
            val b0 = BinaryCodecSupport.u8(header, 0)
            isLast = (b0 and 0x80) != 0
            val blockType = b0 and 0x7F
            val length = BinaryCodecSupport.u24BE(header, 1)
            pos += 4L
            if (length < 0 || pos + length > source.length) {
                throw TagEditException(TagEditError.CorruptContainer("FLAC metadata block length exceeds file bounds"))
            }
            val payload = source.readAt(pos, length)
            pos += length

            when (blockType) {
                0 -> {
                    if (streamInfo == null) {
                        if (payload.size < 34) {
                            throw TagEditException(TagEditError.CorruptContainer("Invalid FLAC STREAMINFO block"))
                        }
                        streamInfo = MetadataBlock(0, payload)
                    }
                }
                1 -> {
                    // PADDING: regenerated cleanly during write
                }
                4 -> {
                    if (vorbisComment == null) {
                        vorbisComment = decodeVorbisComment(payload)
                    }
                }
                else -> {
                    preserved += MetadataBlock(blockType, payload)
                }
            }
        }

        val validStreamInfo = streamInfo
            ?: throw TagEditException(TagEditError.CorruptContainer("FLAC stream missing STREAMINFO block"))
        if (!isLast) {
            throw TagEditException(TagEditError.CorruptContainer("FLAC metadata chain missing last-block flag"))
        }

        val comments = vorbisComment ?: VorbisCommentData("TwilightEcho", emptyList())
        val rawFields = mutableListOf<RawTagField>()
        var coverArt: EmbeddedCoverArt? = null
        for (block in preserved) {
            if (block.type == 6) {
                decodeFlacPictureBlock(block.payload)?.let { (picType, art) ->
                    if (picType == 3 || coverArt == null) {
                        coverArt = art
                    }
                }
            }
        }

        val parsedTags = vorbisCommentsToEditableTags(
            format = AudioTagFormat.FLAC,
            comments = comments,
            coverArt = coverArt,
            rawFieldsOut = rawFields
        )

        return FlacLayout(
            leadingId3v2Bytes = leadingId3,
            flacStartOffset = flacStart,
            audioFramesStartOffset = pos,
            streamInfoBlock = validStreamInfo,
            preservedBlocks = preserved,
            vorbisComment = comments,
            parsed = ParsedTagContainer(parsedTags, rawFields)
        )
    }

    private fun writeMetadataBlocks(out: java.io.OutputStream, blocks: List<MetadataBlock>) {
        for (i in blocks.indices) {
            val block = blocks[i]
            val isLast = i == blocks.lastIndex
            val typeByte = (if (isLast) 0x80 else 0x00) or (block.type and 0x7F)
            out.write(typeByte)
            BinaryCodecSupport.writeU24BE(out, block.payload.size)
            out.write(block.payload)
        }
    }

    internal fun decodeVorbisComment(payload: ByteArray): VorbisCommentData {
        if (payload.size < 8) return VorbisCommentData("TwilightEcho", emptyList())
        var pos = 0
        val vendorLen = BinaryCodecSupport.u32LE(payload, pos).toInt()
        pos += 4
        if (vendorLen < 0 || pos + vendorLen > payload.size) {
            return VorbisCommentData("TwilightEcho", emptyList())
        }
        val vendor = String(payload, pos, vendorLen, Charsets.UTF_8)
        pos += vendorLen
        if (pos + 4 > payload.size) return VorbisCommentData(vendor, emptyList())
        val count = BinaryCodecSupport.u32LE(payload, pos).toInt().coerceAtLeast(0)
        pos += 4

        val entries = mutableListOf<Pair<String, String>>()
        for (i in 0 until count) {
            if (pos + 4 > payload.size) break
            val itemLen = BinaryCodecSupport.u32LE(payload, pos).toInt()
            pos += 4
            if (itemLen < 0 || pos + itemLen > payload.size) break
            val item = String(payload, pos, itemLen, Charsets.UTF_8)
            pos += itemLen
            val eqIdx = item.indexOf('=')
            if (eqIdx > 0) {
                val k = item.substring(0, eqIdx).trim()
                val v = item.substring(eqIdx + 1)
                entries += k to v
            }
        }
        return VorbisCommentData(vendor, entries)
    }

    internal fun encodeVorbisComment(data: VorbisCommentData): ByteArray {
        val out = ByteArrayOutputStream()
        val vendorBytes = data.vendor.toByteArray(Charsets.UTF_8)
        BinaryCodecSupport.writeU32LE(out, vendorBytes.size.toLong())
        out.write(vendorBytes)
        BinaryCodecSupport.writeU32LE(out, data.entries.size.toLong())
        for ((k, v) in data.entries) {
            val itemBytes = "$k=$v".toByteArray(Charsets.UTF_8)
            BinaryCodecSupport.writeU32LE(out, itemBytes.size.toLong())
            out.write(itemBytes)
        }
        return out.toByteArray()
    }

    internal fun encodeFlacPictureBlock(cover: EmbeddedCoverArt, pictureType: Int = 3): ByteArray {
        val mime = BinaryCodecSupport.detectImageMimeType(cover.bytes, cover.mimeType)
        val mimeBytes = mime.toByteArray(Charsets.ISO_8859_1)
        val (w, h) = BinaryCodecSupport.parseImageDimensions(cover.bytes)
        val out = ByteArrayOutputStream(32 + mimeBytes.size + cover.bytes.size)
        BinaryCodecSupport.writeU32BE(out, pictureType.toLong())
        BinaryCodecSupport.writeU32BE(out, mimeBytes.size.toLong())
        out.write(mimeBytes)
        BinaryCodecSupport.writeU32BE(out, 0L) // description length = 0
        BinaryCodecSupport.writeU32BE(out, w.toLong())
        BinaryCodecSupport.writeU32BE(out, h.toLong())
        BinaryCodecSupport.writeU32BE(out, if (w > 0) 24L else 0L)
        BinaryCodecSupport.writeU32BE(out, 0L)
        BinaryCodecSupport.writeU32BE(out, cover.bytes.size.toLong())
        out.write(cover.bytes)
        return out.toByteArray()
    }

    internal fun decodeFlacPictureBlock(payload: ByteArray): Pair<Int, EmbeddedCoverArt>? {
        if (payload.size < 32) return null
        var pos = 0
        val picType = BinaryCodecSupport.u32BE(payload, pos).toInt()
        pos += 4
        val mimeLen = BinaryCodecSupport.u32BE(payload, pos).toInt()
        pos += 4
        if (mimeLen < 0 || pos + mimeLen + 4 > payload.size) return null
        val mimeRaw = String(payload, pos, mimeLen, Charsets.ISO_8859_1).trim()
        pos += mimeLen
        val descLen = BinaryCodecSupport.u32BE(payload, pos).toInt()
        pos += 4
        if (descLen < 0 || pos + descLen + 20 > payload.size) return null
        pos += descLen + 16 // skip desc + width + height + depth + colors
        val dataLen = BinaryCodecSupport.u32BE(payload, pos).toInt()
        pos += 4
        if (dataLen <= 0 || pos + dataLen > payload.size) return null
        val imgBytes = payload.copyOfRange(pos, pos + dataLen)
        val mime = BinaryCodecSupport.detectImageMimeType(imgBytes, mimeRaw.takeIf { it.contains('/') })
        return picType to EmbeddedCoverArt(imgBytes, mime)
    }

    internal fun vorbisCommentsToEditableTags(
        format: AudioTagFormat,
        comments: VorbisCommentData,
        coverArt: EmbeddedCoverArt?,
        rawFieldsOut: MutableList<RawTagField>
    ): EditableTrackTags {
        fun firstOf(vararg keys: String): String? {
            for (k in keys) {
                val found = comments.entries.firstOrNull { it.first.equals(k, ignoreCase = true) }?.second?.trim()
                if (!found.isNullOrEmpty()) return found
            }
            return null
        }

        val title = firstOf("TITLE")
        val artist = firstOf("ARTIST")
        val album = firstOf("ALBUM")
        val albumArtist = firstOf("ALBUMARTIST", "ALBUM ARTIST")
        val composer = firstOf("COMPOSER")
        val trackStr = firstOf("TRACKNUMBER")
        val totalTracksStr = firstOf("TRACKTOTAL", "TOTALTRACKS")
        val discStr = firstOf("DISCNUMBER")
        val totalDiscsStr = firstOf("DISCTOTAL", "TOTALDISCS")
        val year = firstOf("DATE", "YEAR")
        val genre = firstOf("GENRE")
        val comment = firstOf("COMMENT", "DESCRIPTION")
        val lyrics = firstOf("LYRICS", "UNSYNCEDLYRICS")

        var hasLegacyRisk = false
        fun recordIfMojibake(key: TagFieldKey, value: String?) {
            if (value != null && BinaryCodecSupport.hasSuspiciousLatin1Mojibake(value)) {
                hasLegacyRisk = true
                rawFieldsOut += RawTagField(key, value, BinaryCodecSupport.recoverLatin1Bytes(value))
            }
        }
        recordIfMojibake(TagFieldKey.TITLE, title)
        recordIfMojibake(TagFieldKey.ARTIST, artist)
        recordIfMojibake(TagFieldKey.ALBUM, album)
        recordIfMojibake(TagFieldKey.ALBUM_ARTIST, albumArtist)
        recordIfMojibake(TagFieldKey.COMPOSER, composer)
        recordIfMojibake(TagFieldKey.GENRE, genre)
        recordIfMojibake(TagFieldKey.COMMENT, comment)
        recordIfMojibake(TagFieldKey.LYRICS, lyrics)

        val (trackNum, inlineTotalTracks) = parseSlashInt(trackStr)
        val (discNum, inlineTotalDiscs) = parseSlashInt(discStr)

        return EditableTrackTags(
            format = format,
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            composer = composer,
            trackNumber = trackNum,
            totalTracks = inlineTotalTracks ?: totalTracksStr?.toIntOrNull()?.takeIf { it > 0 },
            discNumber = discNum,
            totalDiscs = inlineTotalDiscs ?: totalDiscsStr?.toIntOrNull()?.takeIf { it > 0 },
            year = year,
            genre = genre,
            comment = comment,
            lyrics = lyrics,
            coverArt = coverArt,
            hasLegacyEncodingRisk = hasLegacyRisk
        )
    }

    internal fun applyPatchToVorbisComments(
        existing: VorbisCommentData,
        target: EditableTrackTags,
        patch: TrackTagPatch,
        extraManagedKeysToStrip: Set<String> = emptySet()
    ): VorbisCommentData {
        val managedKeys = setOf(
            "TITLE", "ARTIST", "ALBUM", "ALBUMARTIST", "ALBUM ARTIST", "COMPOSER",
            "TRACKNUMBER", "TRACKTOTAL", "TOTALTRACKS",
            "DISCNUMBER", "DISCTOTAL", "TOTALDISCS",
            "DATE", "YEAR", "GENRE", "COMMENT", "DESCRIPTION", "LYRICS", "UNSYNCEDLYRICS"
        ) + extraManagedKeysToStrip.map { it.uppercase(Locale.ROOT) }

        val preserved = existing.entries.filter { (k, _) -> k.uppercase(Locale.ROOT) !in managedKeys }.toMutableList()
        fun addIfPresent(k: String, v: String?) {
            if (!v.isNullOrBlank()) preserved += k to v
        }
        addIfPresent("TITLE", target.title)
        addIfPresent("ARTIST", target.artist)
        addIfPresent("ALBUM", target.album)
        addIfPresent("ALBUMARTIST", target.albumArtist)
        addIfPresent("COMPOSER", target.composer)
        target.trackNumber?.let { preserved += "TRACKNUMBER" to it.toString() }
        if (TagFieldKey.TRACK_NUMBER !in patch.clearFields) {
            target.totalTracks?.let { preserved += "TRACKTOTAL" to it.toString() }
        }
        target.discNumber?.let { preserved += "DISCNUMBER" to it.toString() }
        if (TagFieldKey.DISC_NUMBER !in patch.clearFields) {
            target.totalDiscs?.let { preserved += "DISCTOTAL" to it.toString() }
        }
        addIfPresent("DATE", target.year)
        addIfPresent("GENRE", target.genre)
        addIfPresent("COMMENT", target.comment)
        addIfPresent("LYRICS", target.lyrics)

        return VorbisCommentData(
            vendor = existing.vendor.ifBlank { "TwilightEcho" },
            entries = preserved
        )
    }

    private fun parseSlashInt(raw: String?): Pair<Int?, Int?> {
        if (raw.isNullOrBlank()) return null to null
        val parts = raw.split('/')
        val first = parts.getOrNull(0)?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        val second = parts.getOrNull(1)?.trim()?.toIntOrNull()?.takeIf { it > 0 }
        return first to second
    }
}
