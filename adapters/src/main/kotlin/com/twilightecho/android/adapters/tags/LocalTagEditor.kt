package com.twilightecho.android.adapters.tags

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Unified pure-Kotlin tag/cover RW editor & legacy encoding repair facade for MP3, FLAC, M4A/MP4, and OGG.
 */
class LocalTagEditor internal constructor(
    private val backend: TagStorageBackend,
    private val imageTranscoder: ImageTranscoder? = null
) {
    constructor(context: Context) : this(
        backend = AndroidContentTagStorageBackend(context.applicationContext),
        imageTranscoder = AndroidBitmapImageTranscoder()
    )

    private val writer = SafSafeFileWriter(backend) { source, format ->
        readContainer(source, format)
    }

    suspend fun readEditableTags(uri: Uri, fileNameHint: String? = null, mimeTypeHint: String? = null): Result<EditableTrackTags> =
        readEditableTags(uri.toString(), fileNameHint, mimeTypeHint)

    suspend fun readEditableTags(uri: String, fileNameHint: String? = null, mimeTypeHint: String? = null): Result<EditableTrackTags> =
        withContext(Dispatchers.IO) {
            runCatching {
                backend.openRandomAccess(uri).use { access ->
                    val format = BinaryCodecSupport.detectAudioTagFormat(access.source, fileNameHint, mimeTypeHint)
                        ?: throw TagEditException(
                            TagEditError.UnsupportedFormat("UNSUPPORTED_CONTAINER", "Unsupported audio container for tag editing")
                        )
                    readContainer(access.source, format).tags
                }
            }
        }

    suspend fun writeTagsAndCover(
        uri: Uri,
        patch: TrackTagPatch,
        coverBytes: ByteArray? = null,
        coverMimeType: String? = null,
        fileNameHint: String? = null,
        mimeTypeHint: String? = null
    ): TagEditResult = writeTagsAndCover(uri.toString(), patch, coverBytes, coverMimeType, fileNameHint, mimeTypeHint)

    suspend fun writeTagsAndCover(
        uri: String,
        patch: TrackTagPatch,
        coverBytes: ByteArray? = null,
        coverMimeType: String? = null,
        fileNameHint: String? = null,
        mimeTypeHint: String? = null
    ): TagEditResult {
        val cover = coverBytes?.takeIf { it.isNotEmpty() }?.let {
            EmbeddedCoverArt(it, BinaryCodecSupport.detectImageMimeType(it, coverMimeType))
        }
        return writer.execute(uri, fileNameHint, mimeTypeHint) { source, format ->
            when (format) {
                AudioTagFormat.MP3 -> Mp3Id3TagCodec.planWrite(source, patch, cover)
                AudioTagFormat.FLAC -> FlacTagCodec.planWrite(source, patch, cover)
                AudioTagFormat.MP4_M4A -> Mp4TagCodec.planWrite(source, patch, cover, imageTranscoder)
                AudioTagFormat.OGG_VORBIS, AudioTagFormat.OGG_OPUS -> OggTagCodec.planWrite(source, patch, cover)
            }
        }
    }

    suspend fun batchUpdateAlbumCover(
        uris: List<Uri>,
        coverBytes: ByteArray,
        coverMimeType: String? = null,
        onProgress: ((completed: Int, total: Int) -> Unit)? = null
    ): BatchCoverUpdateResult = batchUpdateAlbumCoverStrings(
        uris = uris.map { it.toString() },
        coverBytes = coverBytes,
        coverMimeType = coverMimeType,
        onProgress = onProgress
    )

    suspend fun batchUpdateAlbumCoverStrings(
        uris: List<String>,
        coverBytes: ByteArray,
        coverMimeType: String? = null,
        onProgress: ((completed: Int, total: Int) -> Unit)? = null
    ): BatchCoverUpdateResult {
        if (coverBytes.isEmpty()) {
            val failures = uris.map { u ->
                TagEditResult.Failure(u, TagEditError.UnsupportedFormat("EMPTY_COVER", "Cover image bytes cannot be empty"))
            }
            return BatchCoverUpdateResult(uris.size, emptyList(), failures)
        }
        val detectedMime = BinaryCodecSupport.detectImageMimeType(coverBytes, coverMimeType)
        val jpegOrPngFallback by lazy {
            if (detectedMime == "image/jpeg" || detectedMime == "image/png" || detectedMime == "image/bmp") {
                EmbeddedCoverArt(coverBytes, detectedMime)
            } else {
                imageTranscoder?.transcodeToJpegOrPng(coverBytes, detectedMime)
            }
        }

        val succeeded = mutableListOf<String>()
        val failed = mutableListOf<TagEditResult.Failure>()
        val total = uris.size
        onProgress?.invoke(0, total)

        for ((idx, uri) in uris.withIndex()) {
            val res = writer.execute(uri) { source, format ->
                val art = if (format == AudioTagFormat.MP4_M4A && detectedMime == "image/webp") {
                    jpegOrPngFallback ?: EmbeddedCoverArt(coverBytes, detectedMime)
                } else {
                    EmbeddedCoverArt(coverBytes, detectedMime)
                }
                when (format) {
                    AudioTagFormat.MP3 -> Mp3Id3TagCodec.planWrite(source, TrackTagPatch(), art)
                    AudioTagFormat.FLAC -> FlacTagCodec.planWrite(source, TrackTagPatch(), art)
                    AudioTagFormat.MP4_M4A -> Mp4TagCodec.planWrite(source, TrackTagPatch(), art, imageTranscoder)
                    AudioTagFormat.OGG_VORBIS, AudioTagFormat.OGG_OPUS -> OggTagCodec.planWrite(source, TrackTagPatch(), art)
                }
            }
            when (res) {
                is TagEditResult.Success -> succeeded += uri
                is TagEditResult.Failure -> failed += res
            }
            onProgress?.invoke(idx + 1, total)
        }
        return BatchCoverUpdateResult(total, succeeded, failed)
    }

    suspend fun previewEncodingRepair(uri: Uri): Result<EncodingRepairPreview> =
        previewEncodingRepair(uri.toString())

    suspend fun previewEncodingRepair(uri: String): Result<EncodingRepairPreview> =
        withContext(Dispatchers.IO) {
            runCatching {
                backend.openRandomAccess(uri).use { access ->
                    val format = BinaryCodecSupport.detectAudioTagFormat(access.source)
                        ?: throw TagEditException(
                            TagEditError.UnsupportedFormat("UNSUPPORTED_CONTAINER", "Unsupported audio container")
                        )
                    val container = readContainer(access.source, format)
                    LegacyEncodingRepair.buildPreview(uri, container)
                }
            }
        }

    suspend fun repairTagEncoding(uri: Uri, charsetName: String): TagEditResult =
        repairTagEncoding(uri.toString(), charsetName)

    suspend fun repairTagEncoding(uri: String, charsetName: String): TagEditResult {
        return writer.execute(uri) { source, format ->
            val container = readContainer(source, format)
            val patch = LegacyEncodingRepair.buildRepairPatch(container, charsetName)
                ?: return@execute container.tags to TagWritePlan.InPlacePrefix(
                    source.readAt(0L, minOf(16L, source.length).toInt()),
                    source.length
                )
            when (format) {
                AudioTagFormat.MP3 -> Mp3Id3TagCodec.planWrite(source, patch, null, sanitizeId3v1OnRepair = true)
                AudioTagFormat.FLAC -> FlacTagCodec.planWrite(source, patch, null)
                AudioTagFormat.MP4_M4A -> Mp4TagCodec.planWrite(source, patch, null, imageTranscoder)
                AudioTagFormat.OGG_VORBIS, AudioTagFormat.OGG_OPUS -> OggTagCodec.planWrite(source, patch, null)
            }
        }
    }

    private fun readContainer(source: RandomAccessSource, format: AudioTagFormat): ParsedTagContainer =
        when (format) {
            AudioTagFormat.MP3 -> Mp3Id3TagCodec.read(source)
            AudioTagFormat.FLAC -> FlacTagCodec.read(source)
            AudioTagFormat.MP4_M4A -> Mp4TagCodec.read(source)
            AudioTagFormat.OGG_VORBIS, AudioTagFormat.OGG_OPUS -> OggTagCodec.read(source)
        }

    companion object {
        fun forFileStaging(stagingDir: File, imageTranscoder: ImageTranscoder? = null): LocalTagEditor =
            LocalTagEditor(FileTagStorageBackend(stagingDir), imageTranscoder)
    }
}

internal class AndroidBitmapImageTranscoder : ImageTranscoder {
    override fun transcodeToJpegOrPng(bytes: ByteArray, sourceMimeType: String): EmbeddedCoverArt? {
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        return try {
            val out = ByteArrayOutputStream()
            if (bitmap.hasAlpha()) {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                EmbeddedCoverArt(out.toByteArray(), "image/png")
            } else {
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, out)
                EmbeddedCoverArt(out.toByteArray(), "image/jpeg")
            }
        } finally {
            bitmap.recycle()
        }
    }
}
