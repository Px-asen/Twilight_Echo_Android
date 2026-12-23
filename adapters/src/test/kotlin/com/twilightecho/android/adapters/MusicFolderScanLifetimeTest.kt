package com.twilightecho.android.adapters

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.test.core.app.ApplicationProvider
import com.twilightecho.android.adapters.db.LocalLibraryRepository
import com.twilightecho.android.adapters.db.TwilightLocalDatabase
import com.twilightecho.android.coreclient.AudioFileMetadata
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.supervisorScope
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowContentResolver

/** The folder readers outlive the listing that made them: a scan uses them after the listing has returned. */
@RunWith(RobolectricTestRunner::class)
class MusicFolderScanLifetimeTest {
    private lateinit var context: Context
    private lateinit var db: TwilightLocalDatabase
    private lateinit var repo: LocalLibraryRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = TwilightLocalDatabase.createInMemory(context)
        repo = LocalLibraryRepository(db)
        ShadowContentResolver.registerProviderInternal(AUTHORITY, TwoSongs())
        context.contentResolver.takePersistableUriPermission(
            DocumentsContract.buildTreeDocumentUri(AUTHORITY, ROOT),
            Intent.FLAG_GRANT_READ_URI_PERMISSION
        )
    }

    @After
    fun tearDown() = db.close()

    private suspend fun sync(read: (String) -> AudioFileMetadata) = HybridLibraryScanner.scanAndSync(
        safScanner = AndroidMusicFolderScanner(context, read),
        mediaStoreScanner = MediaStoreAudioScanner(context),
        repository = repo,
        useMediaStoreFastIndex = false
    )

    @Test
    fun `scanAndSync reads song metadata after listing, away from the calling thread`() = runBlocking {
        val caller = Thread.currentThread()
        val threads = mutableListOf<Thread>()
        val result = sync {
            threads += Thread.currentThread()
            AudioFileMetadata(title = "Song", duration = 60.0)
        }
        assertEquals(2, result.tracks.size)
        assertEquals(2, repo.getAllTracks().size)
        assertEquals(2, threads.size)
        threads.forEach { assertNotSame(caller, it) }
    }

    @Test
    fun `scan reads song metadata after listing`() = runBlocking {
        val scan = AndroidMusicFolderScanner(context) { AudioFileMetadata(duration = 60.0) }.scan()
        assertEquals(2, scan.songs.tracks.size)
    }

    @Test
    fun `cancelling a scan stops it at the current file and keeps the library untouched`() = runBlocking {
        var reads = 0
        var outcome: Throwable? = null
        supervisorScope {
            lateinit var scan: Job
            val deferred = async(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                sync {
                    reads++
                    scan.cancel()
                    AudioFileMetadata(duration = 60.0)
                }
            }
            scan = deferred
            outcome = runCatching { deferred.await() }.exceptionOrNull()
        }
        assertTrue("$outcome", outcome is CancellationException)
        assertEquals(1, reads)
        assertTrue(repo.getAllTracks().isEmpty())
    }

    private class TwoSongs : ContentProvider() {
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?): Cursor {
            val rows = if (uri.lastPathSegment == "children") listOf("a.mp3", "b.mp3") else listOf("Songs")
            val columns = projection!!
            return MatrixCursor(columns).apply {
                rows.forEach { name ->
                    addRow(columns.map { column ->
                        when (column) {
                            Document.COLUMN_DOCUMENT_ID -> "$ROOT/$name"
                            Document.COLUMN_DISPLAY_NAME -> name
                            Document.COLUMN_MIME_TYPE -> "audio/mpeg"
                            Document.COLUMN_SIZE -> 1_000L
                            else -> 1_700_000_000_000L
                        }
                    })
                }
            }
        }
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }

    private companion object {
        const val AUTHORITY = "com.twilightecho.test.documents"
        const val ROOT = "primary:Songs"
    }
}