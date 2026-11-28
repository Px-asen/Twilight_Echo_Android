package com.twilightecho.android.plugins

import okhttp3.Dns
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Ranged windows, the progressive spool and cancellation, against a loopback CDN opened under the plugin's grants. */
class ProviderMediaReaderTest {
    private val loopback = object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress()) }
    private val audio = ByteArray(600_000) { (it * 31 + 7).toByte() }
    private val requests = CopyOnWriteArrayList<String>()
    @Volatile private var etag = "\"v1\""
    @Volatile private var reportedLength = audio.size
    private val gate = CountDownLatch(1)
    private val server = TestHttpServer { route(it) }
    private val port = server.port
    private val api = PluginHostApi(testRuntime, MemorySettings(), PluginNetwork(publicDns = loopback))
    private val spool: File = Files.createTempDirectory("provider-media").toFile()

    @After fun stop() { gate.countDown(); api.close(); server.close(); spool.deleteRecursively() }

    private fun route(request: TestRequest): TestReply {
        requests += "${request.path} ${request.header("Range")}"
        val range = Regex("""bytes=(\d+)-(\d+)""").matchEntire(request.header("Range").orEmpty())
        fun window(): TestReply {
            val first = range!!.groupValues[1].toInt(); val last = minOf(range.groupValues[2].toInt(), audio.size - 1)
            return TestReply(206, audio.copyOfRange(first, last + 1), listOf("Content-Range" to "bytes $first-$last/$reportedLength", "ETag" to etag))
        }
        return when (request.path) {
            "/audio" -> window()
            "/expired" -> TestReply(403)
            "/whole" -> TestReply(200, audio)
            "/live" -> TestReply(200, audio, length = false, pause = gate)
            "/slow" -> TestReply(206, audio.copyOfRange(0, 262_144), listOf("Content-Range" to "bytes 0-262143/600000"), pause = gate)
            "/forgetful" -> if (range!!.groupValues[1] == "0") window() else TestReply(200, audio)
            else -> TestReply(404)
        }
    }

    private fun url(path: String) = ProviderPlayback("http://img.cdn.test:$port$path", emptyList())
    private fun reader(path: String = "/audio", resolve: (Boolean) -> ProviderPlayback = { url(path) }) =
        ProviderMediaReader(resolve, { playback, range, onCall -> api.openMedia(playback.url, playback.headers, range, 5_000, onCall) }, spool)
    private fun ProviderMediaReader.readFully(position: Long, size: Int): ByteArray {
        val out = ByteArray(size); var done = 0
        while (done < size) { val n = readAt(position + done, out, done, size - done); check(n > 0) { "EOF at ${position + done}" }; done += n }
        return out
    }
    private fun eventually(condition: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(30)
        while (!condition()) { if (System.nanoTime() >= until) throw IllegalStateException("timed out: ${spool.listFiles()?.joinToString { it.name }}"); Thread.sleep(100) }
    }

    @Test fun rangedServersAreReadInWindows() {
        reader().use { reader ->
            assertEquals(600_000L, reader.size())
            assertArrayEquals(audio, reader.readFully(0, audio.size))
            assertArrayEquals(audio.copyOfRange(1_000, 1_100), reader.readFully(1_000, 100)) // seeking back fetches again
            assertEquals(-1, reader.readAt(600_000, ByteArray(1), 0, 1))
            assertEquals(0, reader.readAt(5, ByteArray(1), 0, 0))
        }
        assertEquals(listOf("bytes=0-262143", "bytes=262144-524287", "bytes=524288-599999", "bytes=1000-263143"),
            requests.map { it.substringAfter(' ') })
    }

    @Test fun anExpiredUrlIsResolvedAgainOnce() {
        val forced = CopyOnWriteArrayList<Boolean>()
        reader(resolve = { force -> forced += force; url(if (force) "/audio" else "/expired") }).use { reader ->
            assertEquals(600_000L, reader.size())
            assertArrayEquals(audio.copyOfRange(300_000, 300_010), reader.readFully(300_000, 10))
        }
        assertEquals(listOf(false, true), forced)
        reader("/expired").use { reader ->
            assertEquals("音源返回 HTTP 403", assertThrows(IOException::class.java) { reader.size() }.message)
        }
    }

    @Test fun aChangedFileStopsPlayback() {
        reader().use { reader ->
            reader.size(); reportedLength = 700_000
            assertEquals("音频文件已变化，请重新播放", assertThrows(IOException::class.java) { reader.readFully(300_000, 10) }.message)
        }
        reportedLength = audio.size
        reader().use { reader ->
            reader.size(); etag = "W/\"weak\""
            reader.readFully(300_000, 10) // weak validators differ between CDN edges
            etag = "\"v2\""
            assertEquals("音频文件版本已变化，请重新播放", assertThrows(IOException::class.java) { reader.readFully(0, 10) }.message)
        }
    }

    @Test fun serversIgnoringRangeAreSpooledOnce() {
        reader("/whole").use { reader ->
            assertEquals(600_000L, reader.size())
            assertArrayEquals(audio, reader.readFully(0, audio.size))
            assertArrayEquals(audio.copyOfRange(10, 20), reader.readFully(10, 10))
            assertEquals(-1, reader.readAt(600_000, ByteArray(1), 0, 1))
            assertEquals(1, spool.listFiles()!!.size)
        }
        assertEquals(1, requests.size)
        eventually { spool.listFiles().isNullOrEmpty() }
    }

    @Test fun aStreamWithoutLengthIsReadWhileItDownloads() {
        reader("/live").use { reader ->
            assertEquals(-1L, reader.size())
            assertArrayEquals(audio.copyOfRange(0, 1_000), reader.readFully(0, 1_000))
            gate.countDown()
            assertArrayEquals(audio.copyOfRange(599_000, 600_000), reader.readFully(599_000, 1_000))
            eventually { reader.size() == 600_000L }
            assertEquals(-1, reader.readAt(600_000, ByteArray(1), 0, 1))
        }
    }

    @Test fun aServerThatStopsHonouringRangeIsAnError() {
        reader("/forgetful").use { reader ->
            assertEquals(600_000L, reader.size())
            assertEquals("音源服务器不再支持断点续传，请重新播放", assertThrows(IOException::class.java) { reader.readFully(300_000, 10) }.message)
        }
    }

    @Test fun closeAbandonsAPendingResolve() {
        val entered = CountDownLatch(1)
        val reader = ProviderMediaReader({ entered.countDown(); Thread.sleep(30_000); url("/audio") }, { _, _, _ -> error("never opened") }, spool)
        var failure: Throwable? = null
        val reading = thread { failure = runCatching { reader.size() }.exceptionOrNull() }
        assertTrue(entered.await(5, TimeUnit.SECONDS))
        reader.close()
        reading.join(2_000)
        assertFalse(reading.isAlive)
        assertEquals("音频读取已取消", failure?.message)
    }

    @Test fun closeCancelsABodyInFlight() {
        val reader = reader("/slow")
        var failure: Throwable? = null
        val reading = thread { failure = runCatching { reader.size() }.exceptionOrNull() }
        eventually { requests.isNotEmpty() }
        Thread.sleep(100)
        reader.close()
        reading.join(2_000) // well inside the 5 s call timeout, so only the cancel can have ended it
        assertFalse(reading.isAlive)
        assertTrue(failure.toString(), failure is IOException)
    }

    @Test fun validationProbe5xxAnd429PreserveCachedFileAndPlayOffline() {
        val tempRoot = Files.createTempDirectory("provider-503-test").toFile()
        try {
            val cache = StreamingMediaCache(File(tempRoot, "cache"), File(tempRoot, "tmp"), initialLimitBytes = 2 * 1024 * 1024)
            cache.initialize()
            val trackKey = "provider://subsonic/503-test"
            val cacheKey = StreamingMediaCache.keyFor(trackKey, "lossless")

            val returnStatus = java.util.concurrent.atomic.AtomicReference<Int?>(null)
            val localServer = TestHttpServer { req ->
                val forced = returnStatus.get()
                if (forced != null) {
                    TestReply(forced)
                } else {
                    val range = Regex("""bytes=(\d+)-(\d+)""").matchEntire(req.header("Range").orEmpty())!!
                    val first = range.groupValues[1].toInt()
                    val last = minOf(range.groupValues[2].toInt(), audio.size - 1)
                    TestReply(206, audio.copyOfRange(first, last + 1), listOf("Content-Range" to "bytes $first-$last/${audio.size}", "ETag" to "\"v1\""))
                }
            }
            try {
                fun newCachedReader() = ProviderMediaReader(
                    resolve = { ProviderPlayback("http://img.cdn.test:${localServer.port}/audio", emptyList()) },
                    open = { playback, range, onCall -> api.openMedia(playback.url, playback.headers, range, 5_000, onCall) },
                    spoolDirectory = spool,
                    streamingCache = cache,
                    cacheKey = cacheKey,
                    trackKey = trackKey
                )
                // Populate cache
                newCachedReader().use { r ->
                    assertArrayEquals(audio, r.readFully(0, audio.size))
                }
                assertNotNull(cache.lookupComplete(cacheKey))

                // Simulate HTTP 503 and HTTP 429 on bytes=0-0 validation probe -> must play from cache without deleting it!
                for (code in listOf(503, 500, 429)) {
                    returnStatus.set(code)
                    newCachedReader().use { r ->
                        assertEquals(audio.size.toLong(), r.size())
                        assertArrayEquals(audio, r.readFully(0, audio.size))
                    }
                    assertNotNull("HTTP $code must preserve cached entry", cache.lookupComplete(cacheKey))
                }
            } finally {
                localServer.close()
            }
        } finally {
            tempRoot.deleteRecursively()
        }
    }

    @Test fun quotaLimitedPromotionKeepsSpoolReadableUntilClose() {
        val tempRoot = Files.createTempDirectory("quota-test").toFile()
        try {
            // A pinned entry fills the quota, so promotion is attempted but cannot evict it.
            val cache = StreamingMediaCache(File(tempRoot, "cache"), File(tempRoot, "tmp"), initialLimitBytes = audio.size.toLong())
            cache.initialize()
            val pinnedKey = StreamingMediaCache.keyFor("provider://test/pinned")
            val pinnedSource = File(tempRoot, "pinned.audio").apply { writeBytes(audio) }
            assertNotNull(cache.commitFile(pinnedKey, "provider://test/pinned", null, audio.size.toLong(), pinnedSource))
            cache.pin(pinnedKey)
            val trackKey = "provider://test/quota"
            val cacheKey = StreamingMediaCache.keyFor(trackKey, "default")

            // Start the reader and read data
            val reader = ProviderMediaReader(
                resolve = { ProviderPlayback("http://img.cdn.test:$port/live", emptyList()) },
                open = { playback, range, onCall -> api.openMedia(playback.url, playback.headers, range, 5_000, onCall) },
                spoolDirectory = spool,
                streamingCache = cache,
                cacheKey = cacheKey,
                trackKey = trackKey
            )

            reader.use { r ->
                gate.countDown()
                assertArrayEquals(audio, r.readFully(0, audio.size))
                eventually { r.size() == audio.size.toLong() }
                assertNull(cache.lookupComplete(cacheKey))

                val files = spool.listFiles()
                assertNotNull("Spool directory should exist", files)
                val spoolFile = files!!.firstOrNull { it.name.endsWith(".spool") }
                assertNotNull("Spool file should exist while playback is open", spoolFile)
                RandomAccessFile(spoolFile!!, "r").use { raf ->
                    val bytes = ByteArray(10)
                    raf.readFully(bytes)
                    assertArrayEquals(audio.copyOfRange(0, 10), bytes)
                }
                assertArrayEquals(audio.copyOfRange(0, 10), r.readFully(0, 10))
            }
            eventually { spool.listFiles().isNullOrEmpty() }
            cache.unpin(pinnedKey)
        } finally {
            tempRoot.deleteRecursively()
        }
    }
}
