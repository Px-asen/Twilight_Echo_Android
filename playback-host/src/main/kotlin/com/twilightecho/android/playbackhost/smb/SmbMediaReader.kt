package com.twilightecho.android.playbackhost.smb

import com.twilightecho.android.plugins.ProviderMediaHandle
import com.twilightecho.android.plugins.StreamingCacheHit
import com.twilightecho.android.plugins.StreamingMediaCache
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Random-access SMB2/3 media reader implementing [ProviderMediaHandle] with 256 KiB windowing,
 * bounded LRU [StreamingMediaCache] integration (ETag/version validated), and `mobileNetwork` guard.
 */
class SmbMediaReader(
    private val trackKey: String,
    private val share: String,
    private val relativePath: String,
    private val clientFactory: () -> Smb2Client,
    private val streamingCache: StreamingMediaCache? = null,
    private val authorize: () -> Unit = {}
) : ProviderMediaHandle {

    private val closed = AtomicBoolean(false)
    private val cacheKey = StreamingMediaCache.keyFor(trackKey)

    private var client: Smb2Client? = null
    private var openFile: Smb2Client.OpenSmbFile? = null
    private var length = -1L
    private var version: String? = null
    private var cacheStart = 0L
    private var cache = ByteArray(0)
    private var staging: StreamingMediaCache.Staging? = null
    private var cachedFile: java.io.File? = null
    private var cachedRaf: RandomAccessFile? = null
    private var pinnedKey: String? = null

    @Synchronized
    override fun size(): Long {
        checkOpen()
        started()
        return length
    }

    @Synchronized
    override fun sourceVersion(): String? {
        checkOpen()
        started()
        return version
    }

    @Synchronized
    override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
        checkOpen()
        require(position >= 0 && offset >= 0 && size >= 0 && offset <= buffer.size - size) {
            "读取范围参数无效"
        }
        started()
        if (size == 0) return 0
        if (position >= length) return -1

        cachedRaf?.let { raf ->
            val count = minOf(size.toLong(), length - position).toInt()
            raf.seek(position)
            raf.readFully(buffer, offset, count)
            return count
        }

        if (position < cacheStart || position >= cacheStart + cache.size) {
            val activeStaging = staging
            val end = minOf(position + WINDOW, length)
            val needed = minOf(size.toLong(), end - position).toInt()
            if (activeStaging != null && activeStaging.containsRange(position, needed)) {
                return activeStaging.readAt(position, buffer, offset, needed)
            }
            fetchWindow(position)
            cachedRaf?.let { raf ->
                val count = minOf(size.toLong(), length - position).toInt()
                raf.seek(position)
                raf.readFully(buffer, offset, count)
                return count
            }
        }

        val start = (position - cacheStart).toInt()
        val count = minOf(size, cache.size - start)
        if (count <= 0) return -1
        cache.copyInto(buffer, offset, start, start + count)
        return count
    }

    private fun started() {
        if (length >= 0 || cachedFile != null) return
        val diskCache = streamingCache
        if (diskCache != null) {
            val hit = diskCache.lookupComplete(cacheKey)
            if (hit != null) {
                diskCache.pin(cacheKey)
                pinnedKey = cacheKey
                if (validateCachedHit(hit)) {
                    cachedFile = hit.file
                    cachedRaf = RandomAccessFile(hit.file, "r")
                    length = hit.entry.totalLength
                    version = hit.entry.etag
                    return
                }
                unpinCache()
                diskCache.invalidate(cacheKey)
            }
        }

        authorize()
        ensureOpenedRemote()
    }

    private fun validateCachedHit(hit: StreamingCacheHit): Boolean {
        if (runCatching { authorize() }.isFailure) return true
        val expectedVersion = hit.entry.etag ?: return true
        return try {
            val c = clientFactory()
            try {
                val f = c.openFile(share, relativePath)
                try {
                    val actualVersion = "${f.size}:${f.lastWriteTime}"
                    f.size == hit.entry.totalLength && actualVersion == expectedVersion
                } finally {
                    c.closeFile(f)
                }
            } finally {
                c.close()
            }
        } catch (_: IOException) {
            // Offline or unreachable: keep serving complete cached file
            true
        }
    }

    private fun ensureOpenedRemote() {
        if (openFile != null) return
        val c = clientFactory()
        try {
            val f = c.openFile(share, relativePath)
            client = c
            openFile = f
            length = f.size
            version = "${f.size}:${f.lastWriteTime}"
            if (length > 0L && staging == null) {
                staging = streamingCache?.openStaging(cacheKey, trackKey, length)
            }
        } catch (error: Throwable) {
            runCatching { c.close() }
            throw error
        }
    }

    private fun fetchWindow(position: Long) {
        authorize()
        ensureOpenedRemote()
        val c = client ?: throw IOException("SMB 客户端未连接")
        val f = openFile ?: throw IOException("SMB 文件未打开")
        val targetLen = minOf(WINDOW, length - position).toInt()
        if (targetLen <= 0) {
            cacheStart = position
            cache = ByteArray(0)
            return
        }
        val bytes = c.readAt(f, position, targetLen)
        if (bytes.isEmpty()) throw IOException("SMB 文件读取意外到达末尾")
        cacheStart = position
        cache = bytes

        val activeStaging = staging
        if (activeStaging != null) {
            activeStaging.writeRange(position, bytes, 0, bytes.size)
            if (activeStaging.isComplete()) {
                val promoted = activeStaging.promote(version)
                if (promoted != null) {
                    pinnedKey = cacheKey
                    cachedFile = promoted
                    cachedRaf = RandomAccessFile(promoted, "r")
                    activeStaging.close()
                    staging = null
                }
            }
        }
    }

    private fun unpinCache() {
        pinnedKey?.let { key ->
            pinnedKey = null
            streamingCache?.unpin(key)
        }
    }

    private fun checkOpen() {
        if (closed.get()) throw IOException("SMB 读取已关闭")
    }

    @Synchronized
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        runCatching { cachedRaf?.close() }
        cachedRaf = null
        cachedFile = null
        runCatching { staging?.close() }
        staging = null
        val f = openFile
        val c = client
        openFile = null
        client = null
        if (f != null && c != null) {
            runCatching { c.closeFile(f) }
        }
        if (c != null) {
            runCatching { c.close() }
        }
        unpinCache()
    }

    companion object {
        private const val WINDOW = 256L * 1024
    }
}
