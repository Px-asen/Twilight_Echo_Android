package com.twilightecho.android.playbackhost

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.twilightecho.android.adapters.AndroidMusicFolderScanner
import com.twilightecho.android.adapters.AndroidTrackMetadataProbe
import com.twilightecho.android.adapters.HybridLibraryScanner
import com.twilightecho.android.adapters.MediaStoreAudioScanner
import com.twilightecho.android.adapters.db.LocalLibraryRepository
import com.twilightecho.android.adapters.db.TwilightLocalDatabase
import com.twilightecho.android.coreclient.AudioFileMetadata
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(AndroidJUnit4::class)
class ExternalAudioLaunchTest {

    private fun minimalWavBytes(durationSec: Int = 2): ByteArray {
        val sampleRate = 44100
        val channels = 2
        val dataBytes = sampleRate * channels * 2 * durationSec
        val total = 44 + dataBytes
        return ByteBuffer.allocate(total).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(total - 8)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(sampleRate * channels * 2)
            putShort((channels * 2).toShort())
            putShort(16)
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataBytes)
        }.array()
    }

    @Test
    fun inspectRejectsUnsupportedSchemesAndReadsValidFile() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val helper = ExternalAudioHelper(context, AndroidTrackMetadataProbe(context)) {
            AudioFileMetadata(title = "Probed Wav", artist = "Tester", album = "Unit", duration = 2.0)
        }

        assertTrue(runCatching { helper.inspect("https://example.com/song.mp3") }.isFailure)
        assertTrue(runCatching { helper.inspect("/nonexistent/missing.flac") }.isFailure)

        val wavFile = File(context.cacheDir, "audition-test.wav")
        wavFile.writeBytes(minimalWavBytes())
        try {
            val inspected = helper.inspect(wavFile.toURI().toString())
            assertEquals("Probed Wav", inspected.track.title)
            assertEquals("Tester", inspected.track.artist)
            assertTrue(inspected.isPersistable)
            assertEquals(44100, inspected.track.sampleRate)
            assertEquals(16, inspected.track.bitDepth)
            assertTrue(inspected.track.id.startsWith("external:"))
        } finally {
            wavFile.delete()
        }
    }

    @Test
    fun transientContentUriCopiesAtomicallyIntoImportedMusicOnImport() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val wavBytes = minimalWavBytes()
        val providerFile = File(context.cacheDir, "shared-external.wav").apply { writeBytes(wavBytes) }
        TestExternalProvider.targetFile = providerFile
        Robolectric.buildContentProvider(TestExternalProvider::class.java)
            .create("com.twilightecho.test.external")

        try {
            val helper = ExternalAudioHelper(context, AndroidTrackMetadataProbe(context))
            val uri = "content://com.twilightecho.test.external/shared-external.wav"
            val inspected = helper.inspect(uri)
            assertFalse(inspected.isPersistable)
            assertEquals("shared-external.wav", inspected.displayName)

            val persisted = helper.persistForImport(inspected)
            assertTrue(persisted.isPersistable)
            assertTrue(persisted.track.id.startsWith("local:imported:"))
            val importedFile = File(java.net.URI(persisted.track.source!!))
            assertTrue(importedFile.isFile)
            assertEquals("imported-music", importedFile.parentFile?.name)
            assertArrayEquals(wavBytes, importedFile.readBytes())
            assertTrue(importedFile.parentFile!!.listFiles()!!.none { it.name.endsWith(".tmp") })
            importedFile.delete()
        } finally {
            providerFile.delete()
        }
        Unit
    }

    @Test
    fun importedTrackFromTransientContentUriSurvivesHybridLibraryRescan() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = TwilightLocalDatabase.createInMemory(context)
        val repo = LocalLibraryRepository(db)
        val wavBytes = minimalWavBytes()
        val providerFile = File(context.cacheDir, "shared-rescan.wav").apply { writeBytes(wavBytes) }
        TestExternalProvider.targetFile = providerFile
        Robolectric.buildContentProvider(TestExternalProvider::class.java)
            .create("com.twilightecho.test.external")

        var importedFile: File? = null
        try {
            val helper = ExternalAudioHelper(context, AndroidTrackMetadataProbe(context))
            val uri = "content://com.twilightecho.test.external/shared-rescan.wav"
            val inspected = helper.inspect(uri)
            val persisted = helper.persistForImport(inspected)
            assertTrue(persisted.track.id.startsWith("local:imported:"))
            importedFile = File(java.net.URI(persisted.track.source!!))
            assertTrue(importedFile.isFile)

            // Mirror AndroidPlaybackHost.importOrEnqueueExternalAudio persistence
            repo.upsertTrack(
                track = persisted.track,
                sourceKey = persisted.track.source ?: persisted.track.id,
                lastModifiedMs = persisted.track.addedAt ?: System.currentTimeMillis()
            )

            // Rescanning SAF/MediaStore must preserve live local:imported:... track
            val rescan1 = HybridLibraryScanner.scanAndSync(
                safScanner = AndroidMusicFolderScanner(context),
                mediaStoreScanner = MediaStoreAudioScanner(context),
                repository = repo,
                useMediaStoreFastIndex = false
            )
            assertEquals(0, rescan1.prunedTrackCount)
            assertTrue(repo.getAllTracks().any { it.id == persisted.track.id })
            assertNotNull(repo.getTrackById(persisted.track.id))

            // Deleting the backing imported file allows subsequent rescan to prune it cleanly
            assertTrue(importedFile.delete())
            val rescan2 = HybridLibraryScanner.scanAndSync(
                safScanner = AndroidMusicFolderScanner(context),
                mediaStoreScanner = MediaStoreAudioScanner(context),
                repository = repo,
                useMediaStoreFastIndex = false
            )
            assertEquals(1, rescan2.prunedTrackCount)
            assertNull(repo.getTrackById(persisted.track.id))
        } finally {
            importedFile?.delete()
            providerFile.delete()
            db.close()
        }
    }

    class TestExternalProvider : ContentProvider() {
        override fun onCreate(): Boolean = true
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?
        ): Cursor {
            val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
            val cursor = MatrixCursor(cols)
            val file = targetFile ?: return cursor
            val row = cols.map { col ->
                when (col) {
                    OpenableColumns.DISPLAY_NAME -> file.name
                    OpenableColumns.SIZE -> file.length()
                    else -> null
                }
            }.toTypedArray()
            cursor.addRow(row)
            return cursor
        }

        override fun getType(uri: Uri): String = "audio/wav"
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
            val file = targetFile ?: throw java.io.FileNotFoundException()
            return ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0

        companion object {
            var targetFile: File? = null
        }
    }
}
