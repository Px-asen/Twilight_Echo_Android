package com.twilightecho.android.adapters.tags

import android.app.RecoverableSecurityException
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

interface TagStorageBackend {
    fun stagingDirectory(): File
    fun statSize(uri: String): Long
    fun openRandomAccess(uri: String): CloseableRandomAccess
    fun ensureWritable(uri: String)
    fun writeInPlacePrefix(uri: String, prefixBytes: ByteArray)
    fun commitStagedFile(uri: String, stagedFile: File)
    fun verifyTarget(uri: String, expectedLength: Long, expectedHead: ByteArray): Boolean
    fun restoreFromBackup(uri: String, backupFile: File): Boolean
}

interface CloseableRandomAccess : Closeable {
    val source: RandomAccessSource
}

class FileTagStorageBackend(
    private val stagingDir: File
) : TagStorageBackend {
    override fun stagingDirectory(): File = stagingDir

    private fun fileOf(uri: String): File {
        if (uri.startsWith("file:", ignoreCase = true)) {
            return runCatching { File(java.net.URI(uri)) }.getOrElse { File(uri.removePrefix("file://")) }
        }
        return File(uri)
    }

    override fun statSize(uri: String): Long = fileOf(uri).length()

    override fun openRandomAccess(uri: String): CloseableRandomAccess {
        val f = fileOf(uri)
        if (!f.isFile) {
            throw TagEditException(TagEditError.IoFailure("File does not exist: ${f.path}", rolledBack = false))
        }
        val channel = FileInputStream(f).channel
        val src = FileChannelRandomAccessSource(channel, channel.size())
        return object : CloseableRandomAccess {
            override val source: RandomAccessSource = src
            override fun close() = channel.close()
        }
    }

    override fun ensureWritable(uri: String) {
        val f = fileOf(uri)
        if (!f.exists()) {
            throw TagEditException(TagEditError.IoFailure("File not found: ${f.path}", rolledBack = false))
        }
        if (!f.canWrite()) {
            throw TagEditException(TagEditError.ReadOnlyProvider("File is read-only: ${f.path}"))
        }
    }

    override fun writeInPlacePrefix(uri: String, prefixBytes: ByteArray) {
        val f = fileOf(uri)
        java.io.RandomAccessFile(f, "rw").use { raf ->
            raf.seek(0L)
            raf.write(prefixBytes)
            raf.fd.sync()
        }
    }

    override fun commitStagedFile(uri: String, stagedFile: File) {
        val target = fileOf(uri)
        java.io.RandomAccessFile(target, "rw").channel.use { outChannel ->
            FileInputStream(stagedFile).channel.use { inChannel ->
                outChannel.position(0L)
                var pos = 0L
                val size = inChannel.size()
                while (pos < size) {
                    pos += inChannel.transferTo(pos, size - pos, outChannel)
                }
                outChannel.truncate(size)
                outChannel.force(true)
            }
        }
    }

    override fun verifyTarget(uri: String, expectedLength: Long, expectedHead: ByteArray): Boolean =
        runCatching {
            val f = fileOf(uri)
            if (f.length() != expectedLength) return@runCatching false
            if (expectedHead.isEmpty()) return@runCatching true
            val actualHead = ByteArray(expectedHead.size)
            FileInputStream(f).use { inp ->
                val read = inp.read(actualHead)
                read == expectedHead.size && actualHead.contentEquals(expectedHead)
            }
        }.getOrDefault(false)

    override fun restoreFromBackup(uri: String, backupFile: File): Boolean =
        runCatching {
            commitStagedFile(uri, backupFile)
            true
        }.getOrDefault(false)
}

class AndroidContentTagStorageBackend(
    private val context: Context,
    private val cacheRoot: File = context.cacheDir
) : TagStorageBackend {

    private val resolver: ContentResolver get() = context.contentResolver
    private val fileFallback = FileTagStorageBackend(File(cacheRoot, "tag_edit_tmp"))

    override fun stagingDirectory(): File = File(cacheRoot, "tag_edit_tmp")

    private fun isFileUri(uri: Uri): Boolean =
        uri.scheme.isNullOrBlank() || uri.scheme.equals("file", ignoreCase = true)

    override fun statSize(uri: String): Long {
        val parsed = Uri.parse(uri)
        if (isFileUri(parsed)) return fileFallback.statSize(uri)
        return runCatching {
            resolver.openFileDescriptor(parsed, "r")?.use { it.statSize.takeIf { s -> s >= 0L } }
        }.getOrNull() ?: 0L
    }

    override fun openRandomAccess(uri: String): CloseableRandomAccess {
        val parsed = Uri.parse(uri)
        if (isFileUri(parsed)) return fileFallback.openRandomAccess(uri)
        val pfd = try {
            resolver.openFileDescriptor(parsed, "r")
        } catch (sec: SecurityException) {
            throw mapSecurityException(sec, "No read permission for $uri")
        } ?: throw TagEditException(TagEditError.IoFailure("Cannot open $uri for reading", rolledBack = false))
        val channel = ParcelFileDescriptor.AutoCloseInputStream(pfd).channel
        val src = FileChannelRandomAccessSource(channel, channel.size())
        return object : CloseableRandomAccess {
            override val source: RandomAccessSource = src
            override fun close() {
                runCatching { channel.close() }
                runCatching { pfd.close() }
            }
        }
    }

    override fun ensureWritable(uri: String) {
        val parsed = Uri.parse(uri)
        if (isFileUri(parsed)) {
            fileFallback.ensureWritable(uri)
            return
        }
        if (DocumentsContract.isDocumentUri(context, parsed)) {
            val flags = runCatching {
                resolver.query(parsed, arrayOf(DocumentsContract.Document.COLUMN_FLAGS), null, null, null)?.use { c ->
                    if (c.moveToFirst() && !c.isNull(0)) c.getInt(0) else null
                }
            }.getOrNull()
            if (flags != null && (flags and DocumentsContract.Document.FLAG_SUPPORTS_WRITE) == 0) {
                throw TagEditException(TagEditError.ReadOnlyProvider("Document provider reports read-only for $uri"))
            }
        }
    }

    override fun writeInPlacePrefix(uri: String, prefixBytes: ByteArray) {
        val parsed = Uri.parse(uri)
        if (isFileUri(parsed)) {
            fileFallback.writeInPlacePrefix(uri, prefixBytes)
            return
        }
        val pfd = openWritePfd(parsed, "rw")
        pfd.use { descriptor ->
            FileOutputStream(descriptor.fileDescriptor).channel.use { ch ->
                ch.position(0L)
                val buf = ByteBuffer.wrap(prefixBytes)
                while (buf.hasRemaining()) {
                    ch.write(buf)
                }
                ch.force(true)
            }
        }
    }

    override fun commitStagedFile(uri: String, stagedFile: File) {
        val parsed = Uri.parse(uri)
        if (isFileUri(parsed)) {
            fileFallback.commitStagedFile(uri, stagedFile)
            return
        }
        val pfd = try {
            openWritePfd(parsed, "rw")
        } catch (ex: TagEditException) {
            throw ex
        } catch (_: UnsupportedOperationException) {
            openWritePfd(parsed, "rwt")
        } catch (_: IllegalArgumentException) {
            openWritePfd(parsed, "wt")
        }

        pfd.use { descriptor ->
            FileOutputStream(descriptor.fileDescriptor).channel.use { outChannel ->
                FileInputStream(stagedFile).channel.use { inChannel ->
                    outChannel.position(0L)
                    val size = inChannel.size()
                    var pos = 0L
                    while (pos < size) {
                        pos += inChannel.transferTo(pos, size - pos, outChannel)
                    }
                    runCatching { outChannel.truncate(size) }
                    outChannel.force(true)
                }
            }
        }
    }

    override fun verifyTarget(uri: String, expectedLength: Long, expectedHead: ByteArray): Boolean {
        val parsed = Uri.parse(uri)
        if (isFileUri(parsed)) return fileFallback.verifyTarget(uri, expectedLength, expectedHead)
        return runCatching {
            openRandomAccess(uri).use { access ->
                if (access.source.length != expectedLength) return@runCatching false
                if (expectedHead.isEmpty()) return@runCatching true
                access.source.readAt(0L, expectedHead.size).contentEquals(expectedHead)
            }
        }.getOrDefault(false)
    }

    override fun restoreFromBackup(uri: String, backupFile: File): Boolean =
        runCatching {
            commitStagedFile(uri, backupFile)
            true
        }.getOrDefault(false)

    private fun openWritePfd(uri: Uri, mode: String): ParcelFileDescriptor {
        return try {
            resolver.openFileDescriptor(uri, mode)
                ?: throw TagEditException(TagEditError.IoFailure("Null ParcelFileDescriptor for mode '$mode'", rolledBack = false))
        } catch (sec: SecurityException) {
            throw mapSecurityException(sec, sec.message ?: "Write permission denied for $uri")
        }
    }

    private fun mapSecurityException(sec: SecurityException, message: String): TagEditException {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && sec is RecoverableSecurityException) {
            return TagEditException(
                TagEditError.WritePermissionMissing(
                    message = message,
                    recoverableIntentSender = sec.userAction.actionIntent.intentSender
                ),
                sec
            )
        }
        return TagEditException(TagEditError.ReadOnlyProvider(message), sec)
    }
}

/**
 * Staged, verified, per-URI-serialized SAF file writer with automatic backup & rollback.
 * Never opens `"rwt"` as its primary write mode without a completed backup in `cacheDir`.
 */
class SafSafeFileWriter(
    private val backend: TagStorageBackend,
    private val verifyStagedContainer: (RandomAccessSource, AudioTagFormat) -> Unit
) {
    private val mutexByUri = ConcurrentHashMap<String, Mutex>()

    private fun mutexFor(uri: String): Mutex = mutexByUri.getOrPut(uri) { Mutex() }

    suspend fun execute(
        uri: String,
        fileNameHint: String? = null,
        mimeTypeHint: String? = null,
        planBuilder: (RandomAccessSource, AudioTagFormat) -> Pair<EditableTrackTags, TagWritePlan>
    ): TagEditResult = withContext(Dispatchers.IO) {
        mutexFor(uri).withLock {
            val tmpDir = backend.stagingDirectory()
            if (!tmpDir.exists()) tmpDir.mkdirs()
            val token = UUID.randomUUID().toString()
            val backupFile = File(tmpDir, "backup_$token.tmp")
            val stagedFile = File(tmpDir, "staged_$token.tmp")

            try {
                // Step 1: Open read source, plan write, and stage/backup BEFORE closing read handle and opening write FD
                val prepared = backend.openRandomAccess(uri).use { access ->
                    val format = BinaryCodecSupport.detectAudioTagFormat(access.source, fileNameHint, mimeTypeHint)
                        ?: throw TagEditException(
                            TagEditError.UnsupportedFormat(
                                "UNSUPPORTED_CONTAINER",
                                "Tag editing supports MP3, FLAC, M4A/MP4, Ogg Vorbis, and Ogg Opus only"
                            )
                        )
                    val originalLength = access.source.length
                    val (targetTags, writePlan) = planBuilder(access.source, format)

                    // Check write permission pre-flight before staging/backup
                    backend.ensureWritable(uri)

                    when (writePlan) {
                        is TagWritePlan.InPlacePrefix -> {
                            val prefixLen = writePlan.prefixBytes.size.toLong()
                            val available = tmpDir.usableSpace
                            val required = prefixLen + 4096L
                            if (available in 1 until required) {
                                throw TagEditException(
                                    TagEditError.InsufficientStorage(
                                        requiredBytes = required,
                                        availableBytes = available,
                                        message = "Insufficient storage for backup ($available < $required bytes)"
                                    )
                                )
                            }
                            val origPrefix = access.source.readAt(0L, writePlan.prefixBytes.size)
                            backupFile.writeBytes(origPrefix)
                            Triple(format, targetTags, writePlan to origPrefix)
                        }
                        is TagWritePlan.FullRewrite -> {
                            val available = tmpDir.usableSpace
                            val required = originalLength * 2L + 1024L * 1024L
                            if (available in 1 until required) {
                                throw TagEditException(
                                    TagEditError.InsufficientStorage(
                                        requiredBytes = required,
                                        availableBytes = available,
                                        message = "Insufficient cache space for safe staging ($available < $required bytes)"
                                    )
                                )
                            }
                            // Backup original file completely while access is open
                            FileOutputStream(backupFile).use { bos ->
                                access.source.copyRangeTo(0L, originalLength, bos)
                                bos.fd.sync()
                            }
                            // Build staged file while access is still open
                            FileOutputStream(stagedFile).use { fos ->
                                writePlan.writeTo(fos)
                                fos.fd.sync()
                            }
                            Triple(format, targetTags, writePlan to null)
                        }
                    }
                }

                val (format, targetTags, planAndPrefixBackup) = prepared
                val (writePlan, origPrefixBackup) = planAndPrefixBackup

                when (writePlan) {
                    is TagWritePlan.InPlacePrefix -> {
                        val origPrefix = origPrefixBackup!!
                        // Pre-verify staged prefix logically before touching target
                        val inMemVerify = object : RandomAccessSource {
                            override val length: Long = writePlan.expectedFileLength
                            override fun readAt(offset: Long, length: Int): ByteArray {
                                val start = offset.toInt().coerceAtLeast(0)
                                val end = minOf(writePlan.prefixBytes.size, start + length)
                                return if (start < end) writePlan.prefixBytes.copyOfRange(start, end) else ByteArray(0)
                            }
                        }
                        if (format != AudioTagFormat.OGG_VORBIS && format != AudioTagFormat.OGG_OPUS) {
                            runCatching { verifyStagedContainer(inMemVerify, format) }.onFailure { err ->
                                if (err is TagEditException) throw err
                            }
                        }

                        try {
                            backend.writeInPlacePrefix(uri, writePlan.prefixBytes)
                            val headCheck = writePlan.prefixBytes.copyOfRange(0, minOf(16, writePlan.prefixBytes.size))
                            if (!backend.verifyTarget(uri, writePlan.expectedFileLength, headCheck)) {
                                throw IOException("Post-commit verification failed after in-place prefix write")
                            }
                            TagEditResult.Success(uri, targetTags, usedInPlace = true)
                        } catch (te: TagEditException) {
                            throw te
                        } catch (t: Throwable) {
                            val rolledBack = runCatching {
                                backend.writeInPlacePrefix(uri, origPrefix)
                                true
                            }.getOrDefault(false)
                            TagEditResult.Failure(
                                uri,
                                TagEditError.IoFailure(
                                    message = "In-place tag write failed: ${t.message}",
                                    rolledBack = rolledBack,
                                    cause = t
                                )
                            )
                        }
                    }

                    is TagWritePlan.FullRewrite -> {
                        if (!stagedFile.isFile || stagedFile.length() == 0L) {
                            throw TagEditException(
                                TagEditError.IoFailure("Staged tag rewrite produced empty output", rolledBack = false)
                            )
                        }

                        // Pre-commit round-trip verification on staged file
                        stagedFile.withRandomAccessSource { stagedSrc ->
                            verifyStagedContainer(stagedSrc, format)
                        }

                        val stagedLen = stagedFile.length()
                        val stagedHead = FileInputStream(stagedFile).use { inp ->
                            val buf = ByteArray(16)
                            val n = inp.read(buf)
                            if (n > 0) buf.copyOf(n) else ByteArray(0)
                        }

                        try {
                            backend.commitStagedFile(uri, stagedFile)
                            if (!backend.verifyTarget(uri, stagedLen, stagedHead)) {
                                throw IOException("Post-commit length/magic verification failed")
                            }
                            TagEditResult.Success(uri, targetTags, usedInPlace = false)
                        } catch (te: TagEditException) {
                            if (te.error is TagEditError.ReadOnlyProvider || te.error is TagEditError.WritePermissionMissing) {
                                TagEditResult.Failure(uri, te.error)
                            } else {
                                val rolledBack = backend.restoreFromBackup(uri, backupFile)
                                TagEditResult.Failure(
                                    uri,
                                    TagEditError.IoFailure(
                                        message = te.error.message,
                                        rolledBack = rolledBack,
                                        cause = te
                                    )
                                )
                            }
                        } catch (t: Throwable) {
                            val rolledBack = backend.restoreFromBackup(uri, backupFile)
                            TagEditResult.Failure(
                                uri,
                                TagEditError.IoFailure(
                                    message = "Tag rewrite commit failed: ${t.message}",
                                    rolledBack = rolledBack,
                                    cause = t
                                )
                            )
                        }
                    }
                }
            } catch (te: TagEditException) {
                TagEditResult.Failure(uri, te.error)
            } catch (sec: SecurityException) {
                TagEditResult.Failure(uri, TagEditError.ReadOnlyProvider(sec.message ?: "Read-only provider"))
            } catch (t: Throwable) {
                TagEditResult.Failure(
                    uri,
                    TagEditError.IoFailure(t.message ?: "Unexpected tag edit failure", rolledBack = false, cause = t)
                )
            } finally {
                runCatching { backupFile.delete() }
                runCatching { stagedFile.delete() }
            }
        }
    }
}
