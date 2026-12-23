package com.twilightecho.android.plugins

import okhttp3.Dns
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class StreamingMediaCacheTest {
    private val root: File = Files.createTempDirectory("streaming-cache-test").toFile()
    private val cacheDir = File(root, "streaming-cache")
    private val tempDir = File(root, "streaming-tmp")
    private val spoolDir = File(root, "provider-media")
    private val loopback = object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress()) }
    private val api = PluginHostApi(testRuntime, MemorySettings(), PluginNetwork(publicDns = loopback))

    private var currentAudio = ByteArray(600_000) { (it * 19 + 3).toByte() }
    private var currentEtag = "\"etag-1\""
    private val requests = CopyOnWriteArrayList<String>()
    private val meteredBlocked = AtomicBoolean(false)

    private val server = TestHttpServer { req ->
        requests += "${req.method} ${req.path} ${req.header("Range").orEmpty()}"
        val range = Regex("""bytes=(\d+)-(\d+)""").matchEntire(req.header("Range").orEmpty())
        when (req.path) {
            "/ranged" -> {
                val first = range!!.groupValues[1].toInt()
                val last = minOf(range.groupValues[2].toInt(), currentAudio.size - 1)
                TestReply(
                    206,
                    currentAudio.copyOfRange(first, last + 1),
                    listOf("Content-Range" to "bytes $first-$last/${currentAudio.size}", "ETag" to currentEtag)
                )
            }
            "/whole" -> TestReply(200, currentAudio, listOf("ETag" to currentEtag))
            else -> TestReply(404)
        }
    }

    @After fun tearDown() {
        api.close()
        server.close()
        root.deleteRecursively()
    }

    private fun newReader(
        cache: StreamingMediaCache,
        path: String = "/ranged",
        trackKey: String = "provider://subsonic/song-1",
        online: OnlinePlayback? = null,
        noNetwork: Boolean = false
    ): ProviderMediaReader {
        val key = StreamingMediaCache.keyFor(trackKey, "lossless")
        return ProviderMediaReader(
            resolve = { check(!noNetwork) { "cache hit resolved a URL" }; ProviderPlayback("http://img.cdn.test:${server.port}$path", emptyList()) },
            open = { playback, range, onCall -> api.openMedia(playback.url, playback.headers, range, 5_000, onCall) },
            spoolDirectory = spoolDir,
            streamingCache = cache,
            cacheKey = online?.key ?: key,
            online = online,
            trackKey = trackKey,
            authorize = {
                if (meteredBlocked.get()) throw IllegalStateException("计费网络串流已关闭，可在离线音乐中调整")
            }
        )
    }

    private val song = CachedSong("music", "account", "平台", "lossless", "provider://music/1", "星空", "乐队")
    private fun session(cache: StreamingMediaCache) = OnlinePlayback("online-1", song, cache) { true }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 10_000_000_000L
        while (!condition()) {
            assertTrue("timed out: $what", System.nanoTime() < deadline)
            Thread.sleep(2)
        }
    }

    @Test fun closingAsAWholeStreamFinishesStillCachesItAndReleasesTheEntry() {
        val cache = StreamingMediaCache(cacheDir, tempDir)
        val file = File(cacheDir, "online-1.media")
        // Closing races with the last bytes, so repeat it until both orders have been seen.
        repeat(200) { round ->
            newReader(cache, "/whole", song.trackId, session(cache)).use { it.readAll(currentAudio.size) }
            waitUntil("cached, round $round") { cache.entriesSnapshot().isNotEmpty() }
            cache.removeSongs { true }
            waitUntil("released, round $round") { !file.exists() }
        }
    }

    @Test fun onlinePlaybackReopensAfterRestartWithoutResolvingOrProbingAndClearsWhilePlaying() {
        for (path in listOf("/ranged", "/whole")) {
            val cache = StreamingMediaCache(cacheDir, tempDir)
            newReader(cache, path, song.trackId, session(cache)).use { assertArrayEquals(currentAudio, it.readAll(currentAudio.size)) }
            waitUntil("cached $path") { cache.entriesSnapshot().isNotEmpty() }
            val restarted = StreamingMediaCache(cacheDir, tempDir)
            restarted.initialize()
            assertEquals(song, restarted.completeEntries.value.single().song)
            requests.clear()
            newReader(restarted, path, song.trackId, session(restarted), noNetwork = true).use {
                assertEquals(currentAudio.size.toLong(), it.size())
                restarted.removeSongs { true }
                assertArrayEquals(currentAudio, it.readAll(currentAudio.size))
                assertTrue(restarted.completeEntries.value.isEmpty())
            }
            assertTrue(requests.isEmpty())
            assertFalse(File(cacheDir, "online-1.media").exists())
        }
    }

    @Test fun legacyFilesRequireMatchingAuthorizedBytesBeforeJoiningTheScopedCache() {
        val cache = StreamingMediaCache(cacheDir, tempDir)
        val oldKey = StreamingMediaCache.keyFor(song.trackId, song.quality)
        fun seed(tag: String) {
            val file = File(root, "old").apply { writeBytes(currentAudio) }
            assertNotNull(cache.commitFile(oldKey, song.trackId, tag, file.length(), file))
        }
        seed("\"other\"")
        newReader(cache, trackKey = song.trackId, online = session(cache)).use { it.size() }
        assertNull(cache.lookupComplete("online-1"))
        seed(currentEtag)
        requests.clear()
        newReader(cache, trackKey = song.trackId, online = session(cache)).use {
            assertArrayEquals(currentAudio, it.readAll(currentAudio.size))
        }
        assertEquals(listOf("GET /ranged bytes=0-262143"), requests.toList())
        assertNull(cache.lookupComplete(oldKey))
        assertEquals(song, cache.entriesSnapshot().single().song)
    }

    @Test fun eofOnlyFillsGapsOnUnmeteredNetworkAndNeverCombinesDifferentVersions() {
        val cache = StreamingMediaCache(cacheDir, tempDir)
        fun partial(): OnlinePlayback {
            val session = session(cache)
            session.observeClose { }
            newReader(cache, trackKey = song.trackId, online = session).use {
                it.size()
                it.readAt(500000L, ByteArray(1), 0, 1)
            }
            requests.clear()
            return session
        }
        partial().discard()
        assertTrue(requests.isEmpty())
        partial().complete { false }
        assertTrue(requests.isEmpty())
        assertTrue(cache.entriesSnapshot().isEmpty())
        val switching = partial()
        switching.complete { requests.isEmpty() }
        assertTrue(requests.isNotEmpty())
        assertTrue(cache.entriesSnapshot().isEmpty())
        val stale = partial()
        currentEtag = "\"etag-2\""
        stale.complete { true }
        assertTrue(cache.entriesSnapshot().isEmpty())
        partial().complete { true }
        assertEquals(listOf("GET /ranged bytes=262144-499999"), requests.toList())
        assertArrayEquals(currentAudio, cache.lookupComplete("online-1")!!.file.readBytes())
        assertTrue(tempDir.listFiles().isNullOrEmpty())
    }

    private fun ProviderMediaReader.readAll(expectedSize: Int): ByteArray {
        val out = ByteArray(expectedSize)
        var pos = 0
        while (pos < expectedSize) {
            val n = readAt(pos.toLong(), out, pos, expectedSize - pos)
            if (n <= 0) break
            pos += n
        }
        assertEquals(expectedSize, pos)
        return out
    }

    @Test fun lruEvictsOldestUnpinnedAndPreservesCacheAcrossRestarts() {
        val cache = StreamingMediaCache(cacheDir, tempDir, initialLimitBytes = 250)
        cache.initialize()

        val f1 = File(tempDir, "a.part").apply { writeBytes(ByteArray(100) { 1 }) }
        val f2 = File(tempDir, "b.part").apply { writeBytes(ByteArray(100) { 2 }) }
        val f3 = File(tempDir, "c.part").apply { writeBytes(ByteArray(100) { 3 }) }
        val orphan = File(tempDir, "orphan.part").apply { writeBytes(ByteArray(50) { 9 }) }

        assertNotNull(cache.commitFile("k1", "t1", "\"e1\"", 100, f1))
        Thread.sleep(15)
        assertNotNull(cache.commitFile("k2", "t2", "\"e2\"", 100, f2))
        assertEquals(200L, cache.usageBytes())

        // Touch k1 so k2 becomes the LRU entry.
        Thread.sleep(15)
        assertNotNull(cache.lookupComplete("k1"))

        // Pin k2 so k2 cannot be evicted; committing k3 (100B, total 300 > 250) must evict k1 instead!
        cache.pin("k2")
        assertNotNull(cache.commitFile("k3", "t3", "\"e3\"", 100, f3))
        assertEquals(200L, cache.usageBytes())
        assertNull(cache.lookupComplete("k1"))
        assertNotNull(cache.lookupComplete("k2"))
        assertNotNull(cache.lookupComplete("k3"))
        cache.unpin("k2")

        // Simulate process restart: new StreamingMediaCache cleans streaming-tmp ONLY and preserves streaming-cache.
        val restarted = StreamingMediaCache(cacheDir, tempDir, initialLimitBytes = 250)
        restarted.initialize()
        assertFalse(orphan.exists())
        assertEquals(200L, restarted.usageBytes())
        assertNotNull(restarted.lookupComplete("k2"))
        assertNotNull(restarted.lookupComplete("k3"))

        // Shrinking limitBytes evicts LRU immediately.
        restarted.setLimitBytes(100)
        assertEquals(100L, restarted.usageBytes())
        assertNull(restarted.lookupComplete("k2"))
        assertNotNull(restarted.lookupComplete("k3"))
    }

    @Test fun rangedStreamPromotesValidatesEtagInvalidatesAndServesOfflineWhenMeteredBlocked() {
        val cache = StreamingMediaCache(cacheDir, tempDir, initialLimitBytes = 2 * 1024 * 1024)
        cache.initialize()

        // 1. Cold miss: downloads all 3 windows and promotes to cache.
        newReader(cache, "/ranged").use { reader ->
            assertEquals(currentAudio.size.toLong(), reader.size())
            assertArrayEquals(currentAudio, reader.readAll(currentAudio.size))
            assertEquals("\"etag-1\"", reader.sourceVersion())
        }
        assertEquals(3, requests.size)
        assertEquals(currentAudio.size.toLong(), cache.usageBytes())

        // 2. Warm hit with matching ETag: only 1 lightweight bytes=0-0 probe, zero data chunks downloaded!
        requests.clear()
        newReader(cache, "/ranged").use { reader ->
            assertEquals(currentAudio.size.toLong(), reader.size())
            assertArrayEquals(currentAudio, reader.readAll(currentAudio.size))
        }
        assertEquals(listOf("GET /ranged bytes=0-0"), requests.toList())

        // 3. Metered network blocked: complete cached file still plays without network!
        requests.clear()
        meteredBlocked.set(true)
        newReader(cache, "/ranged").use { reader ->
            assertEquals(currentAudio.size.toLong(), reader.size())
            assertArrayEquals(currentAudio, reader.readAll(currentAudio.size))
        }
        assertTrue(requests.isEmpty())

        // 4. Metered network blocked on cache MISS fails before hitting network!
        val missErr = assertThrows(IllegalStateException::class.java) {
            newReader(cache, "/ranged", trackKey = "provider://subsonic/uncached").use { it.size() }
        }
        assertTrue(missErr.message!!.contains("计费网络"))
        assertTrue(requests.isEmpty())

        // 5. ETag change on server invalidates old entry and re-fetches updated bytes!
        meteredBlocked.set(false)
        currentAudio = ByteArray(600_000) { (it * 7 + 5).toByte() }
        currentEtag = "\"etag-2\""
        newReader(cache, "/ranged").use { reader ->
            assertArrayEquals(currentAudio, reader.readAll(currentAudio.size))
            assertEquals("\"etag-2\"", reader.sourceVersion())
        }
        // Probe saw etag-2 != etag-1, invalidated, and fetched the 3 new windows.
        assertEquals(4, requests.size)
    }

    @Test fun http200SpoolPromotesToCacheAndSurvivesClose() {
        val cache = StreamingMediaCache(cacheDir, tempDir, initialLimitBytes = 2 * 1024 * 1024)
        cache.initialize()

        newReader(cache, "/whole", trackKey = "provider://webdav/track.flac").use { reader ->
            assertEquals(currentAudio.size.toLong(), reader.size())
            assertArrayEquals(currentAudio, reader.readAll(currentAudio.size))
        }
        waitUntil("cached") { cache.usageBytes() == currentAudio.size.toLong() }

        // Second play serves directly from cache.
        requests.clear()
        meteredBlocked.set(true)
        newReader(cache, "/whole", trackKey = "provider://webdav/track.flac").use { reader ->
            assertArrayEquals(currentAudio, reader.readAll(currentAudio.size))
        }
        assertTrue(requests.isEmpty())
    }

    @Test fun failedOverwriteUnderPinnedQuotaPreservesMemoryAndDiskIndexParity() {
        val cache = StreamingMediaCache(cacheDir, tempDir, initialLimitBytes = 250)
        cache.initialize()

        val f2 = File(tempDir, "k2.part").apply { writeBytes(ByteArray(100) { 2 }) }
        val f3 = File(tempDir, "k3.part").apply { writeBytes(ByteArray(100) { 3 }) }
        assertNotNull(cache.commitFile("k2", "t2", "\"e2\"", 100, f2))
        assertNotNull(cache.commitFile("k3", "t3", "\"e3\"", 100, f3))
        cache.pin("k2")

        // Overwriting k3 with 180B exceeds limit (100B pinned + 180B = 280B > 250B).
        val f3Bigger = File(tempDir, "k3_big.part").apply { writeBytes(ByteArray(180) { 9 }) }
        assertNull(cache.commitFile("k3", "t3", "\"e3-new\"", 180, f3Bigger))
        assertFalse(f3Bigger.exists())

        // Original k3 must remain intact both in memory and on disk!
        assertEquals(200L, cache.usageBytes())
        val hit = cache.lookupComplete("k3")
        assertNotNull(hit)
        assertEquals("\"e3\"", hit!!.entry.etag)
        assertEquals(100L, hit.entry.totalLength)

        val restarted = StreamingMediaCache(cacheDir, tempDir, initialLimitBytes = 250)
        restarted.initialize()
        assertEquals(200L, restarted.usageBytes())
        assertNotNull(restarted.lookupComplete("k3"))
        cache.unpin("k2")
    }

    @Test fun corruptIndexJsonFallsBackToBackupFile() {
        val cache = StreamingMediaCache(cacheDir, tempDir, initialLimitBytes = 500)
        cache.initialize()

        val f1 = File(tempDir, "k1.part").apply { writeBytes(ByteArray(100) { 1 }) }
        val f2 = File(tempDir, "k2.part").apply { writeBytes(ByteArray(100) { 2 }) }
        assertNotNull(cache.commitFile("k1", "t1", "\"e1\"", 100, f1))
        // Second persist creates index.json.bak containing k1
        assertNotNull(cache.commitFile("k2", "t2", "\"e2\"", 100, f2))
        assertTrue(File(cacheDir, "index.json.bak").isFile)

        // Corrupt primary index.json
        File(cacheDir, "index.json").writeText("{corrupt json!!!")

        val recovered = StreamingMediaCache(cacheDir, tempDir, initialLimitBytes = 500)
        recovered.initialize()
        assertNotNull(recovered.lookupComplete("k1"))
    }
}
