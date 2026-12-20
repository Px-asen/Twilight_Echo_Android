package com.twilightecho.android.plugins

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.twilightecho.android.coreclient.CoreTrackView
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
data class StreamingCacheEntry(
    val key: String,
    val trackKey: String,
    val etag: String? = null,
    val totalLength: Long,
    val byteSize: Long,
    val lastAccessedMs: Long,
    val song: CachedSong? = null
)

/** No CDN addresses, request headers, plugin payloads or account credentials in the cache index. */
@Serializable
data class CachedSong(
    val pluginId: String, val accountScope: String, val provider: String, val quality: String,
    val trackId: String, val title: String = "", val artist: String = "", val album: String = "",
    val duration: Double = 0.0, val format: String? = null
) {
    fun describedBy(track: CoreTrackView) = copy(trackId = track.id, title = track.title, artist = track.artist,
        album = track.album, duration = track.duration, format = track.format)

    fun track(key: String) = CoreTrackView(id = trackId, title = title, artist = artist, album = album,
        duration = duration, format = format, source = CACHE_SOURCE_PREFIX + key)

    companion object { const val CACHE_SOURCE_PREFIX = "provider://~cache/" }
}

data class StreamingCacheHit(
    val entry: StreamingCacheEntry,
    val file: File
)

/**
 * Bounded LRU disk cache for provider and SMB audio streams, keyed by track identity + quality and
 * validated by strong ETag + total length.
 *
 * Complete tracks reside in [cacheDirectory] (`<key>.media` + atomic `index.json`) and survive restarts.
 * In-flight downloads stage in [tempDirectory] (`*.part`) and only promote once complete.
 */
class StreamingMediaCache(
    private val cacheDirectory: File,
    private val tempDirectory: File = File(cacheDirectory.parentFile ?: cacheDirectory, "streaming-tmp"),
    initialLimitBytes: Long = DEFAULT_LIMIT_BYTES
) {
    private val lock = Any()
    private val indexFile = File(cacheDirectory, "index.json")
    private val entries = LinkedHashMap<String, StreamingCacheEntry>()
    private val mutableEntries = MutableStateFlow<List<StreamingCacheEntry>>(emptyList())
    val completeEntries = mutableEntries.asStateFlow()
    private val pins = HashMap<String, Int>()
    private val pendingDeletes = HashSet<String>()
    @Volatile private var initialized = false
    @Volatile private var limit = initialLimitBytes.coerceAtLeast(0L)

    val limitBytes: Long get() = limit

    fun initialize() {
        synchronized(lock) { ensureInitializedLocked() }
    }

    private fun ensureInitializedLocked() {
        if (initialized) return
        cacheDirectory.mkdirs()
        tempDirectory.mkdirs()
        // Only transient .part/.spool files live in tempDirectory; cacheDirectory persists across restarts.
        tempDirectory.listFiles()?.forEach { it.delete() }
        entries.clear()
        val (stored, recoveredFromBackup) = readIndexEntries()
        var dirty = recoveredFromBackup
        for (entry in stored) {
            val file = mediaFile(entry.key)
            if (entry.totalLength > 0 && file.isFile && file.length() == entry.totalLength) {
                entries[entry.key] = entry.copy(byteSize = file.length())
            } else {
                file.delete()
                dirty = true
            }
        }
        initialized = true
        if (evictLocked(reserveBytes = 0L) || dirty) persistLocked() else publishLocked()
    }

    fun setLimitBytes(newLimitBytes: Long) {
        synchronized(lock) {
            ensureInitializedLocked()
            limit = newLimitBytes.coerceAtLeast(0L)
            if (evictLocked(reserveBytes = 0L)) persistLocked()
        }
    }

    fun usageBytes(): Long = synchronized(lock) {
        ensureInitializedLocked()
        entries.values.sumOf { it.byteSize }
    }

    fun entriesSnapshot(): List<StreamingCacheEntry> = synchronized(lock) {
        ensureInitializedLocked()
        entries.values.toList()
    }

    fun describe(key: String, song: CachedSong) = synchronized(lock) {
        val entry = entries[key] ?: return@synchronized
        if (entry.song != song && song.title.isNotBlank()) {
            entries[key] = entry.copy(song = song)
            persistLocked()
        }
    }

    /** Old keys carry no owner. Reuse bytes only after a fresh, authorized response proves identity. */
    internal fun adoptValidated(key: String, trackKey: String, song: CachedSong, etag: String, length: Long): File? = synchronized(lock) {
        ensureInitializedLocked()
        val oldKey = keyFor(trackKey, song.quality)
        val old = entries[oldKey] ?: return null
        if (old.song != null || old.trackKey != trackKey || old.etag != etag || old.totalLength != length ||
            oldKey in pins || key in pins || key in entries || key in pendingDeletes || length > limit) return null
        val file = mediaFile(oldKey)
        val dest = mediaFile(key)
        if (file.length() != length || !file.renameTo(dest)) return null
        entries.remove(oldKey)
        entries[key] = old.copy(key = key, song = song, lastAccessedMs = System.currentTimeMillis())
        pin(key)
        persistLocked()
        dest
    }

    fun pruneMissing() = synchronized(lock) {
        ensureInitializedLocked()
        if (entries.values.removeAll { mediaFile(it.key).length() != it.totalLength }) persistLocked()
    }

    fun removeSongs(predicate: (StreamingCacheEntry) -> Boolean) = synchronized(lock) {
        ensureInitializedLocked()
        val removed = entries.values.filter { it.song != null && predicate(it) }
        for (entry in removed) {
            entries.remove(entry.key)
            val file = mediaFile(entry.key)
            if ((pins[entry.key] ?: 0) > 0 || (file.exists() && !file.delete())) pendingDeletes += entry.key
        }
        if (removed.isNotEmpty()) persistLocked()
    }

    fun pin(key: String) {
        synchronized(lock) {
            ensureInitializedLocked()
            pins[key] = (pins[key] ?: 0) + 1
        }
    }

    fun unpin(key: String) {
        synchronized(lock) {
            val count = pins[key] ?: return
            if (count <= 1) {
                pins.remove(key)
                if (pendingDeletes.remove(key)) {
                    mediaFile(key).delete()
                }
                if (evictLocked(0)) persistLocked()
            } else {
                pins[key] = count - 1
            }
        }
    }

    /** Looks up a complete cached track and updates its LRU access timestamp. */
    fun acquireComplete(key: String): StreamingCacheHit? = synchronized(lock) {
        lookupComplete(key)?.also { pin(key) }
    }

    fun lookupComplete(key: String): StreamingCacheHit? = synchronized(lock) {
        ensureInitializedLocked()
        if (key in pendingDeletes) return null
        val entry = entries[key] ?: return null
        val file = mediaFile(key)
        if (!file.isFile || file.length() != entry.totalLength) {
            entries.remove(key)
            file.delete()
            persistLocked()
            return null
        }
        val touched = entry.copy(lastAccessedMs = System.currentTimeMillis())
        entries[key] = touched
        persistLocked()
        StreamingCacheHit(touched, file)
    }

    fun invalidate(key: String) {
        synchronized(lock) {
            ensureInitializedLocked()
            val removed = entries.remove(key)
            val file = mediaFile(key)
            if ((pins[key] ?: 0) > 0) {
                pendingDeletes += key
            } else if (file.exists() && !file.delete()) {
                pendingDeletes += key
            }
            if (removed != null) persistLocked()
        }
    }

    fun clear() {
        synchronized(lock) {
            ensureInitializedLocked()
            val keys = entries.keys.toList()
            entries.clear()
            for (key in keys) {
                val file = mediaFile(key)
                if ((pins[key] ?: 0) > 0 || (file.exists() && !file.delete())) {
                    pendingDeletes += key
                }
            }
            cacheDirectory.listFiles()?.forEach { file ->
                if (file.name.endsWith(".media")) {
                    val key = file.name.removeSuffix(".media")
                    if ((pins[key] ?: 0) == 0) file.delete()
                }
            }
            persistLocked()
        }
    }

    /**
     * Commits [sourceFile] (either moved when [deleteSourceOnPromote] is true or copied) as the complete
     * cache entry for [key]. Returns the committed file when cached, or null if [totalLength] exceeds [limitBytes].
     */
    fun commitFile(
        key: String,
        trackKey: String,
        etag: String?,
        totalLength: Long,
        sourceFile: File,
        deleteSourceOnPromote: Boolean = true,
        song: CachedSong? = null
    ): File? = synchronized(lock) {
        ensureInitializedLocked()
        if (totalLength <= 0L || limit <= 0L || totalLength > limit || (pins[key] ?: 0) > 0) {
            if (deleteSourceOnPromote) sourceFile.delete()
            return null
        }
        if (!sourceFile.isFile || sourceFile.length() != totalLength) {
            if (deleteSourceOnPromote) sourceFile.delete()
            return null
        }
        // Verify quota feasibility BEFORE removing existing entry so a failed overwrite keeps memory & disk in sync.
        val otherPinnedUsage = entries.values
            .filter { it.key != key && (pins[it.key] ?: 0) > 0 }
            .sumOf { it.byteSize }
        if (otherPinnedUsage + totalLength > limit) {
            if (deleteSourceOnPromote) sourceFile.delete()
            return null
        }

        val evictedOther = evictLocked(reserveBytes = totalLength, excludeKey = key)
        val otherUsage = entries.values.filter { it.key != key }.sumOf { it.byteSize }
        if (otherUsage + totalLength > limit) {
            if (evictedOther) persistLocked()
            if (deleteSourceOnPromote) sourceFile.delete()
            return null
        }

        val dest = mediaFile(key)
        if (dest.exists() && !dest.delete()) {
            if (evictedOther) persistLocked()
            if (deleteSourceOnPromote) sourceFile.delete()
            return null
        }
        val placed = if (deleteSourceOnPromote && sourceFile.renameTo(dest)) {
            true
        } else {
            runCatching {
                sourceFile.inputStream().use { input ->
                    dest.outputStream().use { output -> input.copyTo(output, 64 * 1024) }
                }
                if (deleteSourceOnPromote) sourceFile.delete()
                true
            }.getOrElse {
                dest.delete()
                if (deleteSourceOnPromote) sourceFile.delete()
                false
            }
        }
        if (!placed || !dest.isFile || dest.length() != totalLength) {
            dest.delete()
            entries.remove(key)
            pendingDeletes.remove(key)
            persistLocked()
            return null
        }
        pendingDeletes.remove(key)
        entries[key] = StreamingCacheEntry(
            key = key,
            trackKey = trackKey,
            etag = etag,
            totalLength = totalLength,
            byteSize = totalLength,
            lastAccessedMs = System.currentTimeMillis(), song = song
        )
        persistLocked()
        dest
    }

    /** Creates a transient staging file in [tempDirectory] for sparse or sequential downloads. */
    fun openStaging(key: String, trackKey: String, totalLength: Long): Staging? = synchronized(lock) {
        ensureInitializedLocked()
        if (totalLength <= 0L || limit <= 0L || totalLength > limit) return null
        tempDirectory.mkdirs()
        val partFile = File(tempDirectory, "$key-${UUID.randomUUID()}.part")
        Staging(key, trackKey, totalLength, partFile)
    }

    inner class Staging internal constructor(
        val key: String,
        private val trackKey: String,
        val totalLength: Long,
        private val partFile: File
    ) : Closeable {
        private val stagingLock = Any()
        private var raf: RandomAccessFile? = RandomAccessFile(partFile, "rw")
        private val ranges = mutableListOf<LongRange>()
        private var closed = false
        private var promoted = false

        fun writeRange(position: Long, bytes: ByteArray, offset: Int = 0, length: Int = bytes.size) {
            if (length <= 0) return
            synchronized(stagingLock) {
                val file = raf ?: return
                if (closed || promoted) return
                file.seek(position)
                file.write(bytes, offset, length)
                addRangeLocked(position, position + length - 1)
            }
        }

        fun containsRange(position: Long, length: Int): Boolean = synchronized(stagingLock) {
            if (closed || promoted || length <= 0) return false
            val end = position + length - 1
            ranges.any { position >= it.first && end <= it.last }
        }

        fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
            synchronized(stagingLock) {
                val file = raf ?: throw IOException("缓存暂存文件已关闭")
                file.seek(position)
                file.readFully(buffer, offset, length)
                return length
            }
        }

        fun isComplete(): Boolean = synchronized(stagingLock) {
            ranges.size == 1 && ranges[0].first == 0L && ranges[0].last == totalLength - 1
        }

        fun missingRanges(): List<LongRange> = synchronized(stagingLock) {
            buildList {
                var next = 0L
                for (range in ranges) {
                    if (next < range.first) add(next until range.first)
                    next = range.last + 1
                }
                if (next < totalLength) add(next until totalLength)
            }
        }

        /** Promotes the completed staging file into the LRU cache and pins [key] until caller unpins. */
        fun promote(etag: String?, song: CachedSong? = null): File? {
            synchronized(stagingLock) {
                if (closed || promoted || !isComplete()) return null
                runCatching { raf?.fd?.sync() }
                runCatching { raf?.close() }
                raf = null
                promoted = true
            }
            return synchronized(lock) {
                commitFile(key, trackKey, etag, totalLength, partFile, song = song)?.also { pin(key) }
            }
        }

        private fun addRangeLocked(start: Long, end: Long) {
            var mergedStart = start
            var mergedEnd = end
            val next = mutableListOf<LongRange>()
            var inserted = false
            for (existing in ranges) {
                when {
                    existing.last + 1 < mergedStart -> next += existing
                    mergedEnd + 1 < existing.first -> {
                        if (!inserted) {
                            next += mergedStart..mergedEnd
                            inserted = true
                        }
                        next += existing
                    }
                    else -> {
                        mergedStart = minOf(mergedStart, existing.first)
                        mergedEnd = maxOf(mergedEnd, existing.last)
                    }
                }
            }
            if (!inserted) next += mergedStart..mergedEnd
            ranges.clear()
            ranges.addAll(next)
        }

        override fun close() {
            synchronized(stagingLock) {
                if (closed) return
                closed = true
                runCatching { raf?.close() }
                raf = null
                if (!promoted) partFile.delete()
            }
        }
    }

    private fun mediaFile(key: String) = File(cacheDirectory, "$key.media")

    private fun evictLocked(reserveBytes: Long, excludeKey: String? = null): Boolean {
        var changed = false
        var currentUsage = entries.values.filter { it.key != excludeKey }.sumOf { it.byteSize }
        val target = (limit - reserveBytes).coerceAtLeast(0L)
        if (currentUsage <= target) return false
        val candidates = entries.values
            .filter { it.key != excludeKey && (pins[it.key] ?: 0) == 0 }
            .sortedBy { it.lastAccessedMs }
        for (candidate in candidates) {
            if (currentUsage <= target) break
            val file = mediaFile(candidate.key)
            if (!file.exists() || file.delete()) {
                entries.remove(candidate.key)
                pendingDeletes.remove(candidate.key)
                currentUsage -= candidate.byteSize
                changed = true
            }
        }
        return changed
    }

    private fun decodeIndexFile(file: File): List<StreamingCacheEntry>? {
        if (!file.isFile) return null
        return runCatching {
            val text = file.readBytes().toString(Charsets.UTF_8)
            pluginJson.decodeFromString<List<StreamingCacheEntry>>(text)
        }.getOrNull()
    }

    private fun readIndexEntries(): Pair<List<StreamingCacheEntry>, Boolean> {
        decodeIndexFile(indexFile)?.let { return it to false }
        decodeIndexFile(File(indexFile.path + ".bak"))?.let { return it to true }
        return emptyList<StreamingCacheEntry>() to false
    }

    private fun publishLocked() { mutableEntries.value = entries.values.sortedByDescending { it.lastAccessedMs } }

    private fun persistLocked() {
        publishLocked()
        // Index writes are best-effort: a full disk must not prevent reads or stop playback observers.
        try { writeIndexLocked() } catch (_: IOException) { /* Retry on the next index update. */ }
    }

    private fun writeIndexLocked() {
        cacheDirectory.mkdirs()
        val tmp = File(cacheDirectory, "index.json.tmp")
        val bak = File(cacheDirectory, "index.json.bak")
        val bytes = pluginJson.encodeToString(entries.values.toList()).utf8()
        FileOutputStream(tmp).use { out ->
            out.write(bytes)
            out.flush()
            runCatching { out.fd.sync() }
        }
        if (indexFile.exists()) {
            runCatching { Files.copy(indexFile.toPath(), bak.toPath(), StandardCopyOption.REPLACE_EXISTING) }
        }
        try {
            Files.move(tmp.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: IOException) {
            Files.move(tmp.toPath(), indexFile.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    companion object {
        const val DEFAULT_LIMIT_BYTES = 512L * 1024 * 1024

        fun keyFor(trackKey: String, qualityKey: String = "default"): String =
            digest("SHA-256", "$trackKey|$qualityKey".utf8()).hex()
    }
}
