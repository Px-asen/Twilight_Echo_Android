package com.twilightecho.android.adapters.tags

import android.content.IntentSender

enum class AudioTagFormat {
    MP3,
    FLAC,
    MP4_M4A,
    OGG_VORBIS,
    OGG_OPUS
}

enum class TagFieldKey {
    TITLE,
    ARTIST,
    ALBUM,
    ALBUM_ARTIST,
    COMPOSER,
    TRACK_NUMBER,
    DISC_NUMBER,
    YEAR,
    GENRE,
    COMMENT,
    LYRICS
}

data class EmbeddedCoverArt(
    val bytes: ByteArray,
    val mimeType: String
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is EmbeddedCoverArt) return false
        return mimeType == other.mimeType && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int = 31 * bytes.contentHashCode() + mimeType.hashCode()
}

data class EditableTrackTags(
    val format: AudioTagFormat,
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val composer: String? = null,
    val trackNumber: Int? = null,
    val totalTracks: Int? = null,
    val discNumber: Int? = null,
    val totalDiscs: Int? = null,
    val year: String? = null,
    val genre: String? = null,
    val comment: String? = null,
    val lyrics: String? = null,
    val coverArt: EmbeddedCoverArt? = null,
    val hasLegacyEncodingRisk: Boolean = false
)

data class TrackTagPatch(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val composer: String? = null,
    val trackNumber: Int? = null,
    val totalTracks: Int? = null,
    val discNumber: Int? = null,
    val totalDiscs: Int? = null,
    val year: String? = null,
    val genre: String? = null,
    val comment: String? = null,
    val lyrics: String? = null,
    val clearFields: Set<TagFieldKey> = emptySet(),
    val removeCoverArt: Boolean = false
)

data class RawTagField(
    val key: TagFieldKey,
    val currentText: String,
    val rawBytes: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is RawTagField) return false
        return key == other.key && currentText == other.currentText && rawBytes.contentEquals(other.rawBytes)
    }

    override fun hashCode(): Int {
        var result = key.hashCode()
        result = 31 * result + currentText.hashCode()
        result = 31 * result + rawBytes.contentHashCode()
        return result
    }
}

data class ParsedTagContainer(
    val tags: EditableTrackTags,
    val rawFields: List<RawTagField> = emptyList()
)

data class EncodingRepairFieldPreview(
    val field: TagFieldKey,
    val currentText: String,
    val decodedByCharset: Map<String, String>
)

data class EncodingRepairPreview(
    val uri: String,
    val format: AudioTagFormat,
    val recommendedCharset: String?,
    val supportedCharsets: List<String>,
    val fields: List<EncodingRepairFieldPreview>
)

sealed interface TagEditError {
    val message: String

    data class ReadOnlyProvider(override val message: String) : TagEditError

    data class WritePermissionMissing(
        override val message: String,
        val recoverableIntentSender: IntentSender? = null
    ) : TagEditError

    data class UnsupportedFormat(
        val formatOrReason: String,
        override val message: String
    ) : TagEditError

    data class CorruptContainer(override val message: String) : TagEditError

    data class InsufficientStorage(
        val requiredBytes: Long,
        val availableBytes: Long,
        override val message: String
    ) : TagEditError

    data class IoFailure(
        override val message: String,
        val rolledBack: Boolean,
        val cause: Throwable? = null
    ) : TagEditError
}

class TagEditException(val error: TagEditError, cause: Throwable? = null) : Exception(error.message, cause)

sealed interface TagEditResult {
    data class Success(
        val uri: String,
        val tags: EditableTrackTags,
        val usedInPlace: Boolean
    ) : TagEditResult

    data class Failure(
        val uri: String,
        val error: TagEditError
    ) : TagEditResult
}

data class BatchCoverUpdateResult(
    val total: Int,
    val succeeded: List<String>,
    val failed: List<TagEditResult.Failure>
)
