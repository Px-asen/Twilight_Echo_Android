package com.twilightecho.android.playbackhost

import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.coreclient.DefaultCoreClient
import com.twilightecho.android.coreclient.DesktopMediaReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.UUID

class OfflineDownloadsProviderTest {
    private val payload = ByteArray(600_000) { (it * 7 % 251).toByte() }

    private fun rangeReader(version: String = "etag-1", indeterminateSize: Boolean = false, onRead: (Long) -> Unit = {}): OfflineDownloadReader =
        object : OfflineDownloadReader {
            override fun size() = if (indeterminateSize) -1L else payload.size.toLong()
            override fun version() = version
            override fun readAt(position: Long, data: ByteArray): Int {
                onRead(position)
                if (position >= payload.size) return 0
                val count = minOf(data.size, payload.size - position.toInt())
                payload.copyInto(data, 0, position.toInt(), position.toInt() + count)
                return count
            }
            override fun close() = Unit
        }

    @Test
    fun providerSourceDownloadsResumesEnforcesMeteredGuardAndFindsByProviderId() = runBlocking {
        val dir = Files.createTempDirectory("offline-provider-").toFile()
        try {
            val source = DownloadableMediaSource.Provider(
                source = "provider://smb/Music%2FTest.flac?t=e30",
                providerId = "smb",
                trackId = "Music/Test.flac"
            )
            val track = CoreTrackView(
                id = "provider://smb/Music%2FTest.flac",
                title = "SMB Track",
                artist = "Artist",
                source = source.source,
                duration = 120.0
            )

            var allowed = true
            var chunkCount = 0
            val first = OfflineDownloads(
                root = dir,
                opener = OfflineDownloadOpener { s ->
                    assertTrue(s is DownloadableMediaSource.Provider)
                    rangeReader("v-smb-1") {
                        chunkCount++
                        if (chunkCount == 2) allowed = false
                    }
                },
                quota = { 5_000_000L },
                authorize = { check(allowed) { "metered blocked" } }
            )

            first.enqueue(source, track, "SMB")
            first.runPending()

            val failed = first.state.value.items.single()
            assertEquals(OfflineDownloadStatus.FAILED, failed.status)
            assertEquals("v-smb-1", failed.source.sourceVersion)
            assertTrue(failed.bytes in 1L until payload.size.toLong())
            assertNull(first.findProvider("smb", "Music/Test.flac"))

            val offsets = mutableListOf<Long>()
            val second = OfflineDownloads(
                root = dir,
                opener = OfflineDownloadOpener { rangeReader("v-smb-1") { offsets += it } },
                quota = { 5_000_000L },
                authorize = {}
            )
            second.resume(failed.id)
            second.runPending()

            assertEquals(failed.bytes, offsets.first())
            val ready = second.state.value.items.single()
            assertEquals(OfflineDownloadStatus.READY, ready.status)
            assertEquals(payload.size.toLong(), ready.size)

            val found = second.findProvider("smb", "Music/Test.flac")
            assertNotNull(found)
            assertEquals("SMB Track", found!!.title)
            assertArrayEquals(payload, File(found.source!!).readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun legacyDownloadsJsonDecodesIntoDownloadableMediaSourceDesktop() {
        val dir = Files.createTempDirectory("offline-legacy-").toFile()
        try {
            val id = UUID.randomUUID().toString()
            val legacyJson = """
                [
                  {
                    "id": "$id",
                    "reference": {
                      "serverId": "srv-1",
                      "libraryId": "lib-1",
                      "sourceId": "src-1",
                      "sourceVersion": "ver-9"
                    },
                    "track": {
                      "id": "remote-track:src-1",
                      "title": "Legacy Song",
                      "artist": "Old Artist",
                      "duration": 180.0
                    },
                    "host": "Study PC",
                    "status": "READY",
                    "bytes": ${payload.size},
                    "size": ${payload.size}
                  }
                ]
            """.trimIndent()
            File(dir, "downloads.json").writeText(legacyJson)
            File(dir, "$id.media").writeBytes(payload)

            val restored = OfflineDownloads(dir, { error("should not open") }, { 5_000_000L }, {})
            assertNull(restored.state.value.error)
            val item = restored.state.value.items.single()
            assertEquals(OfflineDownloadStatus.READY, item.status)
            assertTrue(item.source is DownloadableMediaSource.Desktop)
            assertEquals("srv-1", item.reference.serverId)
            assertEquals("ver-9", item.reference.sourceVersion)
            assertEquals("Legacy Song", restored.find("srv-1", "lib-1", "src-1")?.title)

            // Also verify re-saving persists canonical DownloadableMediaSource format
            val extraSource = DownloadableMediaSource.Provider("provider://webdav/a", "webdav", "a")
            restored.enqueue(extraSource, CoreTrackView(id = "provider://webdav/a", title = "WebDAV"), "WebDAV")
            val reRead = DefaultCoreClient.DefaultJson.decodeFromString<List<OfflineDownload>>(
                File(dir, "downloads.json").readText()
            )
            assertEquals(2, reRead.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun indeterminateLengthProviderStreamCompletesAndRespectsQuota() = runBlocking {
        val dir = Files.createTempDirectory("offline-indeterminate-").toFile()
        try {
            val source = DownloadableMediaSource.Provider("provider://subsonic/s1", "subsonic", "s1")
            val track = CoreTrackView(id = "provider://subsonic/s1", title = "Stream 200")

            val ok = OfflineDownloads(
                root = dir,
                opener = OfflineDownloadOpener { rangeReader("v1", indeterminateSize = true) },
                quota = { 5_000_000L },
                authorize = {}
            )
            ok.enqueue(source, track, "Navidrome")
            ok.runPending()
            val item = ok.state.value.items.single()
            assertEquals(OfflineDownloadStatus.READY, item.status)
            assertEquals(payload.size.toLong(), item.size)
            assertArrayEquals(payload, File(ok.findProvider("subsonic", "s1")!!.source!!).readBytes())

            val dirTight = Files.createTempDirectory("offline-indeterminate-quota-").toFile()
            try {
                val tight = OfflineDownloads(
                    root = dirTight,
                    opener = OfflineDownloadOpener { rangeReader("v1", indeterminateSize = true) },
                    quota = { 100_000L },
                    authorize = {}
                )
                tight.enqueue(source, track, "Navidrome")
                tight.runPending()
                assertEquals(OfflineDownloadStatus.FAILED, tight.state.value.items.single().status)
                assertTrue(tight.tracks().isEmpty())
            } finally {
                dirTight.deleteRecursively()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
