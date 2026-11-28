package com.twilightecho.android.nativeintegration

import android.media.MediaDataSource
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class ProviderStreamDataSourceTest {
    private class Fixture(private val baseUrl: String = "https://cdn.example.net/fixture.flac") {
        val data = ByteArray(2 * 1024 * 1024 + 37) { (it % 251).toByte() }
        val ranges = CopyOnWriteArrayList<String>()
        val prefetched = CountDownLatch(1)
        var tag = "v1"
        var status = 206
        var resolutions = 0
        fun reader(
            isHostAllowed: (URI) -> Boolean = { uri -> uri.scheme == "https" && uri.userInfo == null },
            authorize: () -> Unit = {}
        ) = ProviderStreamDataSource(
            resolveUrl = { resolutions++; baseUrl },
            openConnection = { uri ->
                object : HttpURLConnection(uri.toURL()) {
                    private val first get() = getRequestProperty("Range").removePrefix("bytes=").substringBefore('-').toInt()
                    private val last get() = getRequestProperty("Range").substringAfter('-').toInt()
                    override fun connect() {}
                    override fun disconnect() {}
                    override fun usingProxy() = false
                    override fun getResponseCode(): Int { ranges += getRequestProperty("Range"); return status }
                    override fun getHeaderField(name: String) = when (name) {
                        "Content-Range" -> "bytes $first-$last/${data.size}"
                        "ETag" -> tag
                        else -> null
                    }
                    override fun getInputStream(): ByteArrayInputStream {
                        if (first == 256 * 1024) prefetched.countDown()
                        return ByteArrayInputStream(data, first, last - first + 1)
                    }
                }
            },
            isHostAllowed = isHostAllowed,
            authorize = authorize
        )
    }

    @Test fun cdnRangesArePrefetchedAndSeeksStillReadTheirOwnExactBytes() {
        val f = Fixture()
        f.reader().use { reader ->
            assertEquals(f.data.size.toLong(), reader.size)
            assertEquals(listOf("bytes=0-0"), f.ranges.toList())
            val bytes = ByteArray(32768)
            assertEquals(bytes.size, reader.readAt(0, bytes, 0, bytes.size))
            assertArrayEquals(f.data.copyOfRange(0, bytes.size), bytes)
            assertTrue(f.prefetched.await(2, TimeUnit.SECONDS))
            assertEquals(bytes.size, reader.readAt(256 * 1024L, bytes, 0, bytes.size))
            assertArrayEquals(f.data.copyOfRange(256 * 1024, 256 * 1024 + bytes.size), bytes)
            assertEquals(37, reader.readAt(2 * 1024 * 1024L, bytes, 0, bytes.size))
            assertArrayEquals(f.data.takeLast(37).toByteArray(), bytes.copyOfRange(0, 37))
            assertEquals(-1, reader.readAt(f.data.size.toLong(), bytes, 0, bytes.size))
            assertEquals(1, f.resolutions)
        }
    }

    @Test fun prefetchNeverBypassesVersionOrHostAuthorization() {
        val f = Fixture()
        f.reader().use { reader ->
            reader.size
            f.tag = "replaced"
            assertThrows(IOException::class.java) { reader.readAt(0, ByteArray(8), 0, 8) }
        }
        ProviderStreamDataSource(
            resolveUrl = { "https://example.com/stolen.flac" },
            openConnection = { _: URI -> error("untrusted hosts must never be contacted") },
            isHostAllowed = { it.host == "cdn.example.net" }
        ).use { reader ->
            assertThrows(IllegalArgumentException::class.java) { reader.size }
        }
        ProviderStreamDataSource(
            resolveUrl = { "http://cdn.example.net/insecure.flac" },
            openConnection = { _: URI -> error("cleartext hosts must never be contacted") }
        ).use { reader ->
            assertThrows(IllegalArgumentException::class.java) { reader.size }
        }
        ProviderStreamDataSource(
            resolveUrl = { "https://user:pass@cdn.example.net/creds.flac" },
            openConnection = { _: URI -> error("userinfo URLs must never be contacted") }
        ).use { reader ->
            assertThrows(IllegalArgumentException::class.java) { reader.size }
        }
    }

    @Test fun genericDelegateRoutesSizeReadAndClose() {
        val payload = ByteArray(4096) { (it * 13).toByte() }
        var closed = false
        val delegate = object : MediaDataSource() {
            override fun getSize(): Long = payload.size.toLong()
            override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                if (position >= payload.size) return -1
                val count = minOf(size, payload.size - position.toInt())
                payload.copyInto(buffer, offset, position.toInt(), position.toInt() + count)
                return count
            }
            override fun close() { closed = true }
        }
        val ds = ProviderStreamDataSource(delegate)
        assertEquals(payload.size.toLong(), ds.size)
        val out = ByteArray(1024)
        assertEquals(1024, ds.readAt(512, out, 0, out.size))
        assertArrayEquals(payload.copyOfRange(512, 1536), out)
        ds.close()
        assertTrue(closed)
    }

    @Test fun authorizeCallbackBlocksBeforeResolvingOrConnecting() {
        var resolved = false
        ProviderStreamDataSource(
            resolveUrl = { resolved = true; "https://cdn.example.net/track.flac" },
            openConnection = { _: URI -> error("must not connect when authorize fails") },
            authorize = { throw IllegalStateException("计费网络串流已关闭") }
        ).use { reader ->
            val err = assertThrows(IllegalStateException::class.java) { reader.size }
            assertEquals("计费网络串流已关闭", err.message)
            assertFalse(resolved)
        }
    }

    @Test fun sourceFileContainsNoHardcodedVendorDomains() {
        val candidates = listOf(
            File("src/main/kotlin/com/twilightecho/android/nativeintegration/ProviderStreamDataSource.kt"),
            File("native-integration/src/main/kotlin/com/twilightecho/android/nativeintegration/ProviderStreamDataSource.kt")
        )
        val source = candidates.firstOrNull { it.isFile }?.readText()
            ?: error("Cannot locate ProviderStreamDataSource.kt from ${File(".").absolutePath}")
        assertFalse(source.contains("music.126.net", ignoreCase = true))
        assertFalse(source.contains("music.163.com", ignoreCase = true))
        assertFalse(source.contains("网易云"))
    }
}
