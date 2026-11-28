package com.twilightecho.android.e2e.fixtures

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * Instrumentation-only ContentProvider serving opaque-box E2E test fixtures under
 * `content://com.twilightecho.android.e2e.fixtures/files/<relativePath>`.
 *
 * Supports `"r"`, `"w"`, `"rw"`, and `"rwt"` ParcelFileDescriptor modes for genuine
 * `ACTION_VIEW` audition and SAF-style Tag/Cover RW edit tests, plus simulated
 * read-only rejection for negative tests.
 */
class E2eFixtureContentProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val file = resolveFile(uri)
        val cols = projection ?: arrayOf(
            OpenableColumns.DISPLAY_NAME,
            OpenableColumns.SIZE,
            "mime_type"
        )
        val cursor = MatrixCursor(cols)
        if (!file.exists()) return cursor
        val row = cols.map { col ->
            when (col) {
                OpenableColumns.DISPLAY_NAME -> file.name
                OpenableColumns.SIZE -> file.length()
                "mime_type" -> mimeTypeFor(file.name)
                else -> null
            }
        }.toTypedArray()
        cursor.addRow(row)
        return cursor
    }

    override fun getType(uri: Uri): String {
        val name = uri.lastPathSegment ?: return "application/octet-stream"
        return mimeTypeFor(name)
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        val file = resolveFile(uri)
        return if (file.exists() && file.delete()) 1 else 0
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int = 0

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val rel = relativePathFrom(uri)
        val file = resolveFile(uri)
        val wantsWrite = mode.contains('w') || mode.contains('t') || mode.contains('a')
        if (wantsWrite && readOnlyPaths.contains(rel)) {
            throw SecurityException("Fixture is locked read-only: $rel")
        }
        if (wantsWrite) {
            file.parentFile?.mkdirs()
        } else if (!file.exists()) {
            throw FileNotFoundException("Fixture not found: $uri")
        }
        val pfdMode = ParcelFileDescriptor.parseMode(mode)
        return ParcelFileDescriptor.open(file, pfdMode)
    }

    private fun resolveFile(uri: Uri): File {
        val ctx = context ?: throw IllegalStateException("Provider context unavailable")
        val root = providerRoot(ctx)
        val rel = relativePathFrom(uri)
        val candidate = File(root, rel).canonicalFile
        val rootCanonical = root.canonicalFile
        if (candidate.path != rootCanonical.path &&
            !candidate.path.startsWith(rootCanonical.path + File.separator)
        ) {
            throw SecurityException("Path traversal blocked for $uri")
        }
        return candidate
    }

    companion object {
        const val AUTHORITY = "com.twilightecho.android.e2e.fixtures"
        private const val PREFIX_FILES = "files"
        private val readOnlyPaths = ConcurrentHashMap.newKeySet<String>()

        private fun testContext(): Context =
            InstrumentationRegistry.getInstrumentation().context

        private fun providerRoot(ctx: Context): File =
            File(ctx.cacheDir, "e2e_provider").apply { mkdirs() }

        private fun relativePathFrom(uri: Uri): String {
            val segments = uri.pathSegments
            require(segments.size >= 2 && segments[0] == PREFIX_FILES) {
                "Unsupported provider URI: $uri"
            }
            return segments.drop(1).joinToString("/")
        }

        fun uriFor(relativePath: String): Uri {
            val clean = relativePath.trimStart('/')
            return Uri.Builder()
                .scheme("content")
                .authority(AUTHORITY)
                .appendPath(PREFIX_FILES)
                .apply {
                    clean.split('/').filter { it.isNotEmpty() }.forEach { appendPath(it) }
                }
                .build()
        }

        fun stageBytes(relativePath: String, bytes: ByteArray, readOnly: Boolean = false): Uri {
            val clean = relativePath.trimStart('/')
            val file = File(providerRoot(testContext()), clean)
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
            if (readOnly) readOnlyPaths.add(clean) else readOnlyPaths.remove(clean)
            return uriFor(clean)
        }

        fun setReadOnly(relativePath: String, readOnly: Boolean) {
            val clean = relativePath.trimStart('/')
            if (readOnly) readOnlyPaths.add(clean) else readOnlyPaths.remove(clean)
        }

        fun readBytes(relativePath: String): ByteArray {
            val clean = relativePath.trimStart('/')
            return File(providerRoot(testContext()), clean).readBytes()
        }

        fun fileFor(relativePath: String): File {
            val clean = relativePath.trimStart('/')
            return File(providerRoot(testContext()), clean)
        }

        fun sha256(relativePath: String): String {
            val digest = MessageDigest.getInstance("SHA-256").digest(readBytes(relativePath))
            return digest.joinToString("") { "%02x".format(it) }
        }

        fun clearAll() {
            readOnlyPaths.clear()
            providerRoot(testContext()).deleteRecursively()
        }

        fun mimeTypeFor(fileName: String): String = when (fileName.substringAfterLast('.', "").lowercase()) {
            "flac" -> "audio/flac"
            "wav" -> "audio/wav"
            "mp3" -> "audio/mpeg"
            "ogg", "opus" -> "audio/ogg"
            "m4a", "aac" -> "audio/mp4"
            "m3u", "m3u8" -> "audio/x-mpegurl"
            "pls" -> "audio/x-scpls"
            "lrc", "cue", "txt", "json" -> "text/plain"
            "png" -> "image/png"
            "jpg", "jpeg" -> "image/jpeg"
            else -> "application/octet-stream"
        }
    }
}
