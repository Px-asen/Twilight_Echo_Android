package com.twilightecho.android.adapters.tags

import java.io.ByteArrayOutputStream

/**
 * Pure-Kotlin ISO BMFF (M4A / MP4) tag & cover codec (`moov/udta/meta/ilst` + `covr` + `free` slack + `stco`/`co64`).
 */
object Mp4TagCodec {

    private const val DEFAULT_FREE_PADDING = 2048

    private val MANAGED_ILST_TYPES = setOf(
        "\u00A9nam", "\u00A9ART", "\u00A9alb", "aART", "\u00A9wrt",
        "\u00A9day", "\u00A9gen", "gnre", "\u00A9cmt", "\u00A9lyr",
        "trkn", "disk", "covr"
    )

    private data class TopBox(
        val type: String,
        val offset: Long,
        val size: Long,
        val headerSize: Int
    )

    private data class MemBox(
        val type: String,
        val payload: ByteArray
    ) {
        fun encode(): ByteArray {
            val total = 8L + payload.size
            val out = ByteArrayOutputStream(total.toInt())
            BinaryCodecSupport.writeU32BE(out, total)
            out.write(type.toByteArray(Charsets.ISO_8859_1))
            out.write(payload)
            return out.toByteArray()
        }
    }

    fun read(source: RandomAccessSource): ParsedTagContainer {
        val topBoxes = parseTopLevelBoxes(source)
        val moovBox = topBoxes.firstOrNull { it.type == "moov" }
            ?: throw TagEditException(TagEditError.CorruptContainer("MP4 container missing moov box"))
        val moovPayload = readBoxPayload(source, moovBox)
        val moovChildren = parseMemBoxes(moovPayload, 0, moovPayload.size)
        if (moovChildren.any { it.type == "mvex" }) {
            throw TagEditException(TagEditError.UnsupportedFormat("MP4_FRAGMENTED", "Fragmented MP4 (mvex) is not supported"))
        }

        val udta = moovChildren.firstOrNull { it.type == "udta" }
        val meta = udta?.let { parseMemBoxes(it.payload, 0, it.payload.size).firstOrNull { b -> b.type == "meta" } }
            ?: moovChildren.firstOrNull { it.type == "meta" }
        val ilst = meta?.let { parseMetaChildren(it.payload).firstOrNull { b -> b.type == "ilst" } }

        return parseIlstToTags(ilst)
    }

    fun planWrite(
        source: RandomAccessSource,
        patch: TrackTagPatch,
        newCover: EmbeddedCoverArt? = null,
        imageTranscoder: ImageTranscoder? = null
    ): Pair<EditableTrackTags, TagWritePlan> {
        val topBoxes = parseTopLevelBoxes(source)
        val moovIdx = topBoxes.indexOfFirst { it.type == "moov" }
        if (moovIdx < 0) {
            throw TagEditException(TagEditError.CorruptContainer("MP4 container missing moov box"))
        }
        val moovBox = topBoxes[moovIdx]
        val moovPayload = readBoxPayload(source, moovBox)
        val moovChildren = parseMemBoxes(moovPayload, 0, moovPayload.size)
        if (moovChildren.any { it.type == "mvex" }) {
            throw TagEditException(TagEditError.UnsupportedFormat("MP4_FRAGMENTED", "Fragmented MP4 (mvex) is not supported"))
        }

        val udtaIdx = moovChildren.indexOfFirst { it.type == "udta" }
        val udtaBox = moovChildren.getOrNull(udtaIdx)
        val udtaChildren = udtaBox?.let { parseMemBoxes(it.payload, 0, it.payload.size) } ?: emptyList()

        val metaInUdtaIdx = udtaChildren.indexOfFirst { it.type == "meta" }
        val metaBox = udtaChildren.getOrNull(metaInUdtaIdx)
            ?: moovChildren.firstOrNull { it.type == "meta" }
        val metaChildren = metaBox?.let { parseMetaChildren(it.payload) } ?: emptyList()

        val ilstIdx = metaChildren.indexOfFirst { it.type == "ilst" }
        val existingIlst = metaChildren.getOrNull(ilstIdx)
        val parsed = parseIlstToTags(existingIlst)
        val currentTags = parsed.tags
        val targetTags = BinaryCodecSupport.buildPatchedTags(currentTags, patch, newCover)

        // Ensure MP4 covr only writes JPEG (13), PNG (14), or BMP (27)
        val coverToWrite = if (!patch.removeCoverArt) {
            val rawCover = newCover ?: currentTags.coverArt
            rawCover?.let { ensureMp4CompatibleCover(it, imageTranscoder) }
        } else {
            null
        }
        val finalTargetTags = targetTags.copy(coverArt = coverToWrite)

        val newIlst = buildUpdatedIlst(existingIlst, finalTargetTags, patch, coverToWrite)

        fun buildMoovBytes(freePaddingInMeta: Int): ByteArray {
            val hdlrBox = metaChildren.firstOrNull { it.type == "hdlr" } ?: buildDefaultMdirHdlr()
            val otherMetaChildren = metaChildren.filter { it.type != "hdlr" && it.type != "ilst" && it.type != "free" && it.type != "skip" }
            val newMetaPayload = ByteArrayOutputStream()
            newMetaPayload.write(byteArrayOf(0, 0, 0, 0)) // FullBox version + flags
            newMetaPayload.write(hdlrBox.encode())
            otherMetaChildren.forEach { newMetaPayload.write(it.encode()) }
            newMetaPayload.write(newIlst.encode())
            if (freePaddingInMeta >= 8) {
                newMetaPayload.write(MemBox("free", ByteArray(freePaddingInMeta - 8)).encode())
            }
            val newMetaBox = MemBox("meta", newMetaPayload.toByteArray())

            val otherUdtaChildren = udtaChildren.filter { it.type != "meta" && it.type != "free" && it.type != "skip" }
            val newUdtaPayload = ByteArrayOutputStream()
            otherUdtaChildren.forEach { newUdtaPayload.write(it.encode()) }
            newUdtaPayload.write(newMetaBox.encode())
            val newUdtaBox = MemBox("udta", newUdtaPayload.toByteArray())

            val newMoovChildren = moovChildren
                .filter { it.type != "udta" && it.type != "meta" && it.type != "free" && it.type != "skip" } + newUdtaBox
            val moovBody = ByteArrayOutputStream()
            newMoovChildren.forEach { moovBody.write(it.encode()) }
            return MemBox("moov", moovBody.toByteArray()).encode()
        }

        val mdatBoxes = topBoxes.filter { it.type == "mdat" }
        val hasMdatAfterMoov = mdatBoxes.any { it.offset > moovBox.offset }

        // Check if an adjacent top-level free/skip box immediately follows moov
        val adjacentFreeBox = topBoxes.getOrNull(moovIdx + 1)?.takeIf { it.type == "free" || it.type == "skip" }
        val oldMoovSpan = moovBox.size + (adjacentFreeBox?.size ?: 0L)

        if (hasMdatAfterMoov) {
            val compactMoov = buildMoovBytes(freePaddingInMeta = 0)
            val slack = oldMoovSpan - compactMoov.size.toLong()
            if (slack == 0L || slack >= 8L) {
                // Absorb slack inside meta (or adjacent free) so mdat never moves -> zero stco/co64 shift!
                val exactMoov = if (adjacentFreeBox == null && slack >= 8L) {
                    buildMoovBytes(freePaddingInMeta = slack.toInt())
                } else {
                    compactMoov
                }
                val trailingFree = if (adjacentFreeBox != null && slack >= 8L) {
                    MemBox("free", ByteArray((slack - 8L).toInt())).encode()
                } else {
                    ByteArray(0)
                }
                val spanEnd = moovBox.offset + oldMoovSpan
                // If everything before spanEnd fits reasonably in memory, use InPlacePrefix!
                if (spanEnd <= 64L * 1024 * 1024) {
                    val prefixOut = ByteArrayOutputStream(spanEnd.toInt())
                    for (i in 0 until moovIdx) {
                        val b = topBoxes[i]
                        source.copyRangeTo(b.offset, b.size, prefixOut)
                    }
                    prefixOut.write(exactMoov)
                    prefixOut.write(trailingFree)
                    return finalTargetTags to TagWritePlan.InPlacePrefix(prefixOut.toByteArray(), source.length)
                }
                val plan = TagWritePlan.FullRewrite { out ->
                    for (i in 0 until moovIdx) {
                        val b = topBoxes[i]
                        source.copyRangeTo(b.offset, b.size, out)
                    }
                    out.write(exactMoov)
                    out.write(trailingFree)
                    val startAfter = moovIdx + if (adjacentFreeBox != null) 2 else 1
                    for (i in startAfter until topBoxes.size) {
                        val b = topBoxes[i]
                        source.copyRangeTo(b.offset, b.size, out)
                    }
                }
                return finalTargetTags to plan
            }

            // Otherwise mdat shifts: rebuild with DEFAULT_FREE_PADDING and adjust stco / co64!
            val paddedMoov = buildMoovBytes(freePaddingInMeta = DEFAULT_FREE_PADDING)
            val moovEndThreshold = moovBox.offset + oldMoovSpan
            val initialShift = paddedMoov.size.toLong() - oldMoovSpan
            val adjustedMoov = adjustMoovChunkOffsets(paddedMoov, moovEndThreshold, initialShift, oldMoovSpan)
            val plan = TagWritePlan.FullRewrite { out ->
                for (i in 0 until moovIdx) {
                    val b = topBoxes[i]
                    source.copyRangeTo(b.offset, b.size, out)
                }
                out.write(adjustedMoov)
                val startAfter = moovIdx + if (adjacentFreeBox != null) 2 else 1
                for (i in startAfter until topBoxes.size) {
                    val b = topBoxes[i]
                    source.copyRangeTo(b.offset, b.size, out)
                }
            }
            return finalTargetTags to plan
        }

        // moov is after all mdat boxes -> no chunk offset changes needed
        val paddedMoov = buildMoovBytes(freePaddingInMeta = DEFAULT_FREE_PADDING)
        val plan = TagWritePlan.FullRewrite { out ->
            for (i in 0 until moovIdx) {
                val b = topBoxes[i]
                source.copyRangeTo(b.offset, b.size, out)
            }
            out.write(paddedMoov)
            val startAfter = moovIdx + if (adjacentFreeBox != null) 2 else 1
            for (i in startAfter until topBoxes.size) {
                val b = topBoxes[i]
                source.copyRangeTo(b.offset, b.size, out)
            }
        }
        return finalTargetTags to plan
    }

    private fun ensureMp4CompatibleCover(
        cover: EmbeddedCoverArt,
        transcoder: ImageTranscoder?
    ): EmbeddedCoverArt {
        val mime = BinaryCodecSupport.detectImageMimeType(cover.bytes, cover.mimeType)
        if (mime == "image/jpeg" || mime == "image/png" || mime == "image/bmp") {
            return cover.copy(mimeType = mime)
        }
        val transcoded = transcoder?.transcodeToJpegOrPng(cover.bytes, mime)
            ?: throw TagEditException(
                TagEditError.UnsupportedFormat(
                    "MP4_UNSUPPORTED_COVER_MIME",
                    "MP4 covr atom only supports JPEG/PNG/BMP (got $mime)"
                )
            )
        return transcoded
    }

    private fun parseTopLevelBoxes(source: RandomAccessSource): List<TopBox> {
        val boxes = mutableListOf<TopBox>()
        var pos = 0L
        var guard = 0
        while (pos + 8L <= source.length && guard < 4096) {
            guard++
            val head = source.readAt(pos, 16)
            if (head.size < 8) break
            val size32 = BinaryCodecSupport.u32BE(head, 0)
            val type = BinaryCodecSupport.ascii(head, 4, 4)
            val (boxSize, hdrSize) = when (size32) {
                0L -> (source.length - pos) to 8
                1L -> {
                    if (head.size < 16) throw TagEditException(TagEditError.CorruptContainer("Truncated 64-bit MP4 box"))
                    BinaryCodecSupport.u64BE(head, 8) to 16
                }
                else -> size32 to 8
            }
            if (boxSize < hdrSize || pos + boxSize > source.length) {
                throw TagEditException(TagEditError.CorruptContainer("Invalid MP4 box size for $type at $pos"))
            }
            boxes += TopBox(type, pos, boxSize, hdrSize)
            pos += boxSize
        }
        return boxes
    }

    private fun readBoxPayload(source: RandomAccessSource, box: TopBox): ByteArray {
        val payloadSize = box.size - box.headerSize
        if (payloadSize < 0 || payloadSize > 64L * 1024 * 1024) {
            throw TagEditException(TagEditError.CorruptContainer("MP4 box ${box.type} too large ($payloadSize bytes)"))
        }
        return source.readAt(box.offset + box.headerSize, payloadSize.toInt())
    }

    private fun parseMemBoxes(data: ByteArray, start: Int, end: Int): List<MemBox> {
        val boxes = mutableListOf<MemBox>()
        var pos = start
        while (pos + 8 <= end) {
            val size32 = BinaryCodecSupport.u32BE(data, pos)
            val type = BinaryCodecSupport.ascii(data, pos + 4, 4)
            val (boxSize, hdrSize) = when (size32) {
                0L -> (end - pos).toLong() to 8
                1L -> {
                    if (pos + 16 > end) break
                    BinaryCodecSupport.u64BE(data, pos + 8) to 16
                }
                else -> size32 to 8
            }
            if (boxSize < hdrSize || pos + boxSize > end) break
            val payload = data.copyOfRange(pos + hdrSize, pos + boxSize.toInt())
            boxes += MemBox(type, payload)
            pos += boxSize.toInt()
        }
        return boxes
    }

    private fun parseMetaChildren(metaPayload: ByteArray): List<MemBox> {
        if (metaPayload.size < 4) return emptyList()
        // ISO BMFF meta is a FullBox: 4-byte version+flags followed by child boxes.
        // Fallback if a legacy writer omitted the 4-byte FullBox header (rare).
        val firstAsFullBox = if (metaPayload.size >= 12) BinaryCodecSupport.u32BE(metaPayload, 4) else -1L
        val startOffset = if (firstAsFullBox in 8L..(metaPayload.size - 4).toLong()) 4 else 0
        return parseMemBoxes(metaPayload, startOffset, metaPayload.size)
    }

    private fun parseIlstToTags(ilst: MemBox?): ParsedTagContainer {
        if (ilst == null) {
            return ParsedTagContainer(EditableTrackTags(format = AudioTagFormat.MP4_M4A))
        }
        val atoms = parseMemBoxes(ilst.payload, 0, ilst.payload.size)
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
        val rawFields = mutableListOf<RawTagField>()

        fun extractDataPayloads(atom: MemBox): List<Pair<Int, ByteArray>> {
            return parseMemBoxes(atom.payload, 0, atom.payload.size)
                .filter { it.type == "data" && it.payload.size >= 8 }
                .map { dataBox ->
                    val typeInd = BinaryCodecSupport.u32BE(dataBox.payload, 0).toInt() and 0xFFFFFF
                    typeInd to dataBox.payload.copyOfRange(8, dataBox.payload.size)
                }
        }

        fun textVal(atom: MemBox): String? {
            val data = extractDataPayloads(atom).firstOrNull() ?: return null
            val charset = if (data.first == 2) Charsets.UTF_16BE else Charsets.UTF_8
            return String(data.second, charset).trimEnd('\u0000').trim().takeIf { it.isNotEmpty() }
        }

        fun checkRisk(key: TagFieldKey, value: String?) {
            if (value != null && BinaryCodecSupport.hasSuspiciousLatin1Mojibake(value)) {
                hasLegacyRisk = true
                rawFields += RawTagField(key, value, BinaryCodecSupport.recoverLatin1Bytes(value))
            }
        }

        for (atom in atoms) {
            when (atom.type) {
                "\u00A9nam" -> textVal(atom)?.let { title = it; checkRisk(TagFieldKey.TITLE, it) }
                "\u00A9ART" -> textVal(atom)?.let { artist = it; checkRisk(TagFieldKey.ARTIST, it) }
                "\u00A9alb" -> textVal(atom)?.let { album = it; checkRisk(TagFieldKey.ALBUM, it) }
                "aART" -> textVal(atom)?.let { albumArtist = it; checkRisk(TagFieldKey.ALBUM_ARTIST, it) }
                "\u00A9wrt" -> textVal(atom)?.let { composer = it; checkRisk(TagFieldKey.COMPOSER, it) }
                "\u00A9day" -> textVal(atom)?.let { year = it }
                "\u00A9gen" -> textVal(atom)?.let { genre = it; checkRisk(TagFieldKey.GENRE, it) }
                "gnre" -> if (genre == null) {
                    val data = extractDataPayloads(atom).firstOrNull()?.second
                    if (data != null && data.size >= 2) {
                        val idx = BinaryCodecSupport.u16BE(data, 0) - 1
                        genre = ID3V1_GENRES.getOrNull(idx)
                    }
                }
                "\u00A9cmt" -> textVal(atom)?.let { comment = it; checkRisk(TagFieldKey.COMMENT, it) }
                "\u00A9lyr" -> textVal(atom)?.let { lyrics = it; checkRisk(TagFieldKey.LYRICS, it) }
                "trkn" -> {
                    val data = extractDataPayloads(atom).firstOrNull()?.second
                    if (data != null && data.size >= 6) {
                        trackNumber = BinaryCodecSupport.u16BE(data, 2).takeIf { it > 0 }
                        totalTracks = BinaryCodecSupport.u16BE(data, 4).takeIf { it > 0 }
                    }
                }
                "disk" -> {
                    val data = extractDataPayloads(atom).firstOrNull()?.second
                    if (data != null && data.size >= 6) {
                        discNumber = BinaryCodecSupport.u16BE(data, 2).takeIf { it > 0 }
                        totalDiscs = BinaryCodecSupport.u16BE(data, 4).takeIf { it > 0 }
                    }
                }
                "covr" -> {
                    val data = extractDataPayloads(atom).firstOrNull()
                    if (data != null && data.second.isNotEmpty()) {
                        val fallbackMime = when (data.first) {
                            13 -> "image/jpeg"
                            14 -> "image/png"
                            27 -> "image/bmp"
                            else -> null
                        }
                        val mime = BinaryCodecSupport.detectImageMimeType(data.second, fallbackMime)
                        coverArt = EmbeddedCoverArt(data.second, mime)
                    }
                }
            }
        }

        return ParsedTagContainer(
            tags = EditableTrackTags(
                format = AudioTagFormat.MP4_M4A,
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
            ),
            rawFields = rawFields
        )
    }

    private fun buildUpdatedIlst(
        existingIlst: MemBox?,
        target: EditableTrackTags,
        patch: TrackTagPatch,
        coverToWrite: EmbeddedCoverArt?
    ): MemBox {
        val existingAtoms = existingIlst?.let { parseMemBoxes(it.payload, 0, it.payload.size) } ?: emptyList()
        val preserved = existingAtoms.filter { it.type !in MANAGED_ILST_TYPES }.toMutableList()

        fun textAtom(type: String, value: String?) {
            if (value.isNullOrBlank()) return
            val bytes = value.toByteArray(Charsets.UTF_8)
            val dataPayload = ByteArrayOutputStream(8 + bytes.size)
            BinaryCodecSupport.writeU32BE(dataPayload, 1L) // UTF-8
            BinaryCodecSupport.writeU32BE(dataPayload, 0L)
            dataPayload.write(bytes)
            preserved += MemBox(type, MemBox("data", dataPayload.toByteArray()).encode())
        }

        textAtom("\u00A9nam", target.title)
        textAtom("\u00A9ART", target.artist)
        textAtom("\u00A9alb", target.album)
        textAtom("aART", target.albumArtist)
        textAtom("\u00A9wrt", target.composer)
        textAtom("\u00A9day", target.year)
        textAtom("\u00A9gen", target.genre)
        textAtom("\u00A9cmt", target.comment)
        textAtom("\u00A9lyr", target.lyrics)

        if (target.trackNumber != null) {
            val payload = ByteArray(16)
            // 8B data header: type=0, locale=0; then [0,0, track, total, 0, 0]
            payload[10] = ((target.trackNumber ushr 8) and 0xFF).toByte()
            payload[11] = (target.trackNumber and 0xFF).toByte()
            val tot = if (TagFieldKey.TRACK_NUMBER in patch.clearFields) 0 else (target.totalTracks ?: 0)
            payload[12] = ((tot ushr 8) and 0xFF).toByte()
            payload[13] = (tot and 0xFF).toByte()
            preserved += MemBox("trkn", MemBox("data", payload).encode())
        }

        if (target.discNumber != null) {
            val payload = ByteArray(14)
            payload[10] = ((target.discNumber ushr 8) and 0xFF).toByte()
            payload[11] = (target.discNumber and 0xFF).toByte()
            val tot = if (TagFieldKey.DISC_NUMBER in patch.clearFields) 0 else (target.totalDiscs ?: 0)
            payload[12] = ((tot ushr 8) and 0xFF).toByte()
            payload[13] = (tot and 0xFF).toByte()
            preserved += MemBox("disk", MemBox("data", payload).encode())
        }

        if (coverToWrite != null) {
            val mime = BinaryCodecSupport.detectImageMimeType(coverToWrite.bytes, coverToWrite.mimeType)
            val dataType = when (mime) {
                "image/png" -> 14L
                "image/bmp" -> 27L
                else -> 13L
            }
            val dataPayload = ByteArrayOutputStream(8 + coverToWrite.bytes.size)
            BinaryCodecSupport.writeU32BE(dataPayload, dataType)
            BinaryCodecSupport.writeU32BE(dataPayload, 0L)
            dataPayload.write(coverToWrite.bytes)
            preserved += MemBox("covr", MemBox("data", dataPayload.toByteArray()).encode())
        }

        val ilstBody = ByteArrayOutputStream()
        preserved.forEach { ilstBody.write(it.encode()) }
        return MemBox("ilst", ilstBody.toByteArray())
    }

    private fun buildDefaultMdirHdlr(): MemBox {
        val out = ByteArrayOutputStream(25)
        BinaryCodecSupport.writeU32BE(out, 0L) // version + flags
        BinaryCodecSupport.writeU32BE(out, 0L) // pre_defined
        out.write("mdir".toByteArray(Charsets.ISO_8859_1))
        out.write("appl".toByteArray(Charsets.ISO_8859_1))
        BinaryCodecSupport.writeU32BE(out, 0L)
        BinaryCodecSupport.writeU32BE(out, 0L)
        out.write(0) // empty name NUL
        return MemBox("hdlr", out.toByteArray())
    }

    /**
     * Walks `moov -> trak -> mdia -> minf -> stbl -> (stco | co64)` and shifts every chunk offset
     * `>= moovEndThreshold` by `shift`. Promotes `stco` to `co64` and recalculates if an offset
     * would exceed 32-bit unsigned max (`0xFFFFFFFFL`).
     */
    private fun adjustMoovChunkOffsets(
        moovBytes: ByteArray,
        moovEndThreshold: Long,
        initialShift: Long,
        oldMoovSpan: Long
    ): ByteArray {
        val originalRoot = parseSingleBox(moovBytes)
        var candidateRoot = originalRoot
        var candidateShift = initialShift
        var guard = 0
        while (guard < 4) {
            guard++
            val (promotedRoot, anyPromoted) = promoteOverflowingStco(candidateRoot, moovEndThreshold, candidateShift)
            if (!anyPromoted) break
            candidateRoot = promotedRoot
            candidateShift = promotedRoot.size.toLong() - oldMoovSpan
        }
        val finalShift = candidateRoot.size.toLong() - oldMoovSpan
        val (shiftedRoot, _) = rewriteBoxOffsets(candidateRoot, moovEndThreshold, finalShift)
        return shiftedRoot.encode()
    }

    private fun promoteOverflowingStco(
        box: MutableBox,
        threshold: Long,
        shift: Long
    ): Pair<MutableBox, Boolean> {
        if (box.type == "stco") {
            if (box.payload.size < 8) return box to false
            val count = BinaryCodecSupport.u32BE(box.payload, 4).toInt()
            if (count < 0 || 8 + count * 4 > box.payload.size) return box to false
            var needsCo64 = false
            for (i in 0 until count) {
                val orig = BinaryCodecSupport.u32BE(box.payload, 8 + i * 4) and 0xFFFFFFFFL
                val next = if (orig >= threshold) orig + shift else orig
                if (next < 0 || next > 0xFFFFFFFFL) {
                    needsCo64 = true
                    break
                }
            }
            if (!needsCo64) return box to false
            // Promote stco -> co64 preserving UNSHIFTED original offsets; finalShift is applied once afterward.
            val co64Payload = ByteArray(8 + count * 8)
            System.arraycopy(box.payload, 0, co64Payload, 0, 8)
            for (i in 0 until count) {
                val orig = BinaryCodecSupport.u32BE(box.payload, 8 + i * 4) and 0xFFFFFFFFL
                BinaryCodecSupport.putU64BE(co64Payload, 8 + i * 8, orig)
            }
            return MutableBox("co64", co64Payload) to true
        }
        if (box.type !in CONTAINER_TYPES) {
            return box to false
        }
        val children = parseMemBoxes(box.payload, 0, box.payload.size)
        var anyPromoted = false
        val out = ByteArrayOutputStream(box.payload.size)
        for (child in children) {
            val (updated, promoted) = promoteOverflowingStco(MutableBox(child.type, child.payload), threshold, shift)
            if (promoted) anyPromoted = true
            out.write(updated.encode())
        }
        return MutableBox(box.type, out.toByteArray()) to anyPromoted
    }

    private val CONTAINER_TYPES = setOf("moov", "trak", "mdia", "minf", "stbl")

    private data class MutableBox(
        var type: String,
        var payload: ByteArray
    ) {
        val size: Int get() = 8 + payload.size
        fun encode(): ByteArray {
            val out = ByteArrayOutputStream(size)
            BinaryCodecSupport.writeU32BE(out, size.toLong())
            out.write(type.toByteArray(Charsets.ISO_8859_1))
            out.write(payload)
            return out.toByteArray()
        }
    }

    private fun parseSingleBox(bytes: ByteArray): MutableBox {
        val type = BinaryCodecSupport.ascii(bytes, 4, 4)
        return MutableBox(type, bytes.copyOfRange(8, bytes.size))
    }

    private fun rewriteBoxOffsets(
        box: MutableBox,
        threshold: Long,
        shift: Long
    ): Pair<MutableBox, Boolean> {
        if (box.type == "stco") {
            if (box.payload.size < 8) return box to false
            val count = BinaryCodecSupport.u32BE(box.payload, 4).toInt()
            if (count < 0 || 8 + count * 4 > box.payload.size) return box to false
            var needsCo64 = false
            for (i in 0 until count) {
                val orig = BinaryCodecSupport.u32BE(box.payload, 8 + i * 4) and 0xFFFFFFFFL
                val next = if (orig >= threshold) orig + shift else orig
                if (next < 0 || next > 0xFFFFFFFFL) {
                    needsCo64 = true
                    break
                }
            }
            if (!needsCo64) {
                val copy = box.payload.copyOf()
                for (i in 0 until count) {
                    val orig = BinaryCodecSupport.u32BE(copy, 8 + i * 4) and 0xFFFFFFFFL
                    val next = if (orig >= threshold) orig + shift else orig
                    BinaryCodecSupport.putU32BE(copy, 8 + i * 4, next)
                }
                return MutableBox("stco", copy) to false
            } else {
                // Promote stco -> co64 (pass 1 adjusts size; caller re-runs shift on pass 2)
                val co64Payload = ByteArray(8 + count * 8)
                System.arraycopy(box.payload, 0, co64Payload, 0, 8)
                for (i in 0 until count) {
                    val orig = BinaryCodecSupport.u32BE(box.payload, 8 + i * 4) and 0xFFFFFFFFL
                    val next = if (orig >= threshold) orig + shift else orig
                    BinaryCodecSupport.putU64BE(co64Payload, 8 + i * 8, next)
                }
                return MutableBox("co64", co64Payload) to true
            }
        }
        if (box.type == "co64") {
            if (box.payload.size < 8) return box to false
            val count = BinaryCodecSupport.u32BE(box.payload, 4).toInt()
            if (count < 0 || 8 + count * 8 > box.payload.size) return box to false
            val copy = box.payload.copyOf()
            for (i in 0 until count) {
                val orig = BinaryCodecSupport.u64BE(copy, 8 + i * 8)
                val next = if (orig >= threshold) orig + shift else orig
                BinaryCodecSupport.putU64BE(copy, 8 + i * 8, next)
            }
            return MutableBox("co64", copy) to false
        }
        if (box.type !in CONTAINER_TYPES) {
            return box to false
        }
        val children = parseMemBoxes(box.payload, 0, box.payload.size)
        var anyPromoted = false
        val out = ByteArrayOutputStream(box.payload.size)
        for (child in children) {
            val (updated, promoted) = rewriteBoxOffsets(MutableBox(child.type, child.payload), threshold, shift)
            if (promoted) anyPromoted = true
            out.write(updated.encode())
        }
        return MutableBox(box.type, out.toByteArray()) to anyPromoted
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
