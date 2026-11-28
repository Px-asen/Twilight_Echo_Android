package com.twilightecho.android.adapters.tags

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Raw-byte mojibake detector & strict decoder for legacy `GBK` / `GB18030` / `Big5` / `Shift_JIS` tags.
 */
object LegacyEncodingRepair {

    private val CANDIDATE_CHARSETS = listOf("UTF-8", "GBK", "GB18030", "Big5", "Shift_JIS")
    private val GB2312_CHARSET: Charset? = runCatching { Charset.forName("GB2312") }.getOrNull()

    fun buildPreview(uri: String, container: ParsedTagContainer): EncodingRepairPreview {
        val rawFields = container.rawFields
        if (rawFields.isEmpty()) {
            return EncodingRepairPreview(
                uri = uri,
                format = container.tags.format,
                recommendedCharset = null,
                supportedCharsets = emptyList(),
                fields = emptyList()
            )
        }

        val hasFourByteGb18030 = rawFields.any { hasGb18030FourByteSequence(it.rawBytes) }
        val charsetsToTest = CANDIDATE_CHARSETS.filter { name ->
            if (name == "GBK" && hasFourByteGb18030) return@filter false
            runCatching { Charset.isSupported(name) }.getOrDefault(false)
        }

        val scoredCharsets = mutableListOf<Pair<String, Int>>()
        val fieldDecodedMap = rawFields.associate { it.key to linkedMapOf<String, String>() }

        for (charsetName in charsetsToTest) {
            val charset = Charset.forName(charsetName)
            var allDecodedCleanly = true
            var totalScore = 0
            val perField = mutableListOf<Pair<TagFieldKey, String>>()

            for (field in rawFields) {
                val decoded = strictDecode(field.rawBytes, charset)
                if (decoded == null) {
                    allDecodedCleanly = false
                    break
                }
                val clean = decoded.trimEnd('\u0000').trim()
                if (hasDisqualifyingChars(clean)) {
                    allDecodedCleanly = false
                    break
                }
                totalScore += scoreDecodedText(clean, charsetName)
                perField += field.key to clean
            }

            if (allDecodedCleanly && perField.isNotEmpty()) {
                // Slight preference for GBK over GB18030 when both yield identical text without 4-byte sequences
                val tieBreak = if (charsetName == "GBK") 1 else 0
                scoredCharsets += charsetName to (totalScore * 10 + tieBreak)
                for ((k, v) in perField) {
                    fieldDecodedMap.getValue(k)[charsetName] = v
                }
            }
        }

        val orderedCharsets = scoredCharsets
            .sortedByDescending { it.second }
            .map { it.first }
            .distinct()

        // Deduplicate GBK/GB18030 display if identical, while keeping orderedCharsets intact
        val previews = rawFields.map { field ->
            EncodingRepairFieldPreview(
                field = field.key,
                currentText = field.currentText,
                decodedByCharset = fieldDecodedMap.getValue(field.key)
            )
        }

        return EncodingRepairPreview(
            uri = uri,
            format = container.tags.format,
            recommendedCharset = orderedCharsets.firstOrNull(),
            supportedCharsets = orderedCharsets,
            fields = previews
        )
    }

    fun buildRepairPatch(container: ParsedTagContainer, charsetName: String): TrackTagPatch? {
        val charset = runCatching { Charset.forName(charsetName) }.getOrNull()
            ?: throw TagEditException(TagEditError.UnsupportedFormat("CHARSET", "Unsupported charset: $charsetName"))

        if (container.rawFields.isEmpty()) return null

        var title: String? = null
        var artist: String? = null
        var album: String? = null
        var albumArtist: String? = null
        var composer: String? = null
        var genre: String? = null
        var comment: String? = null
        var lyrics: String? = null
        var anyRepaired = false

        for (field in container.rawFields) {
            val decoded = strictDecode(field.rawBytes, charset)?.trimEnd('\u0000')?.trim()
                ?: throw TagEditException(
                    TagEditError.UnsupportedFormat(
                        "CHARSET_DECODE_FAILED",
                        "Bytes in ${field.key} are not valid $charsetName"
                    )
                )
            anyRepaired = true
            when (field.key) {
                TagFieldKey.TITLE -> title = decoded
                TagFieldKey.ARTIST -> artist = decoded
                TagFieldKey.ALBUM -> album = decoded
                TagFieldKey.ALBUM_ARTIST -> albumArtist = decoded
                TagFieldKey.COMPOSER -> composer = decoded
                TagFieldKey.GENRE -> genre = decoded
                TagFieldKey.COMMENT -> comment = decoded
                TagFieldKey.LYRICS -> lyrics = decoded
                TagFieldKey.TRACK_NUMBER, TagFieldKey.DISC_NUMBER, TagFieldKey.YEAR -> Unit
            }
        }

        if (!anyRepaired) return null
        return TrackTagPatch(
            title = title,
            artist = artist,
            album = album,
            albumArtist = albumArtist,
            composer = composer,
            genre = genre,
            comment = comment,
            lyrics = lyrics
        )
    }

    internal fun strictDecode(bytes: ByteArray, charset: Charset): String? = try {
        charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

    private fun hasGb18030FourByteSequence(bytes: ByteArray): Boolean {
        fun at(i: Int) = bytes[i].toInt() and 0xFF
        for (i in 0 until bytes.size - 3) {
            if (at(i) in 0x81..0xFE && at(i + 1) in 0x30..0x39 &&
                at(i + 2) in 0x81..0xFE && at(i + 3) in 0x30..0x39
            ) return true
        }
        return false
    }

    private fun hasDisqualifyingChars(text: String): Boolean {
        for (ch in text) {
            val code = ch.code
            if (code == 0xFFFD) return true
            if (code in 0x00..0x1F && ch != '\n' && ch != '\r' && ch != '\t') return true
            if (code in 0x7F..0x9F) return true
            if (code in 0xE000..0xF8FF) return true // PUA
        }
        return false
    }

    private fun scoreDecodedText(text: String, charsetName: String): Int {
        var score = 0
        val gb2312Encoder = GB2312_CHARSET?.newEncoder()
            ?.onMalformedInput(CodingErrorAction.REPORT)
            ?.onUnmappableCharacter(CodingErrorAction.REPORT)

        for (ch in text) {
            val code = ch.code
            if (charsetName == "UTF-8" && code >= 0x80) {
                if (code in 0x00C0..0x024F || code in 0x3040..0x30FF ||
                    code in 0x4E00..0x9FFF || code in 0xAC00..0xD7AF
                ) {
                    // Valid multi-byte UTF-8 script sequences are astronomically unlikely in random legacy bytes.
                    score += 6
                }
            }
            when {
                // Hiragana / Katakana strongly favor Shift_JIS (or genuine UTF-8)
                code in 0x3040..0x30FF -> score += if (charsetName == "Shift_JIS") 5 else 3
                // Half-width Katakana is often noise when Chinese bytes are decoded as Shift_JIS
                code in 0xFF61..0xFF9F -> score -= 2
                // Common CJK Unified Ideographs
                code in 0x4E00..0x9FFF -> {
                    score += 2
                    if ((charsetName == "GBK" || charsetName == "GB18030" || charsetName == "UTF-8") && gb2312Encoder != null) {
                        val isCommonSimplified = gb2312Encoder.canEncode(ch)
                        if (isCommonSimplified) score += 2
                    }
                }
                // CJK Compatibility / Rare Extension A
                code in 0x3400..0x4DBF || code in 0xF900..0xFAFF -> score -= 2
                // Cyrillic / Box drawing often appear when Big5/Shift_JIS bytes are misread as GBK
                code in 0x0400..0x04FF || code in 0x2500..0x257F -> score -= 3
                // Common CJK punctuation
                ch in "《》「」『』【】、。，！？：；（）" -> score += 2
            }
        }
        return score
    }
}
