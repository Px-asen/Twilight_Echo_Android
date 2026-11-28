package com.twilightecho.android.playbackhost

import com.twilightecho.android.coreclient.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

@Serializable
sealed interface DownloadableMediaSource {
    val sourceVersion: String?
    fun identityKey(): String
    fun withSourceVersion(version: String): DownloadableMediaSource

    @Serializable
    @SerialName("desktop")
    data class Desktop(val reference: DesktopMediaReference) : DownloadableMediaSource {
        override val sourceVersion: String? get() = reference.sourceVersion
        override fun identityKey(): String = "desktop:${reference.serverId}:${reference.libraryId}:${reference.sourceId}"
        override fun withSourceVersion(version: String): Desktop = Desktop(reference.copy(sourceVersion = version))
    }

    @Serializable
    @SerialName("provider")
    data class Provider(
        val source: String,
        val providerId: String,
        val trackId: String,
        override val sourceVersion: String? = null
    ) : DownloadableMediaSource {
        override fun identityKey(): String = "provider:$providerId:$trackId"
        override fun withSourceVersion(version: String): Provider = copy(sourceVersion = version)
    }
}

@Serializable enum class OfflineDownloadStatus { QUEUED, DOWNLOADING, PAUSED, READY, FAILED }

@Serializable
data class OfflineDownload(
    val id: String,
    val source: DownloadableMediaSource,
    val track: CoreTrackView,
    val host: String,
    val status: OfflineDownloadStatus = OfflineDownloadStatus.QUEUED,
    val bytes: Long = 0,
    val size: Long = 0,
    val error: String? = null
) {
    constructor(
        id: String,
        reference: DesktopMediaReference,
        track: CoreTrackView,
        host: String,
        status: OfflineDownloadStatus = OfflineDownloadStatus.QUEUED,
        bytes: Long = 0,
        size: Long = 0,
        error: String? = null
    ) : this(
        id = id,
        source = DownloadableMediaSource.Desktop(reference),
        track = track,
        host = host,
        status = status,
        bytes = bytes,
        size = size,
        error = error
    )

    val reference: DesktopMediaReference
        get() = (source as? DownloadableMediaSource.Desktop)?.reference
            ?: DesktopMediaReference("", "", "")
}

@Serializable
private data class LegacyOfflineDownloadRow(
    val id: String,
    val reference: DesktopMediaReference,
    val track: CoreTrackView,
    val host: String,
    val status: OfflineDownloadStatus = OfflineDownloadStatus.QUEUED,
    val bytes: Long = 0,
    val size: Long = 0,
    val error: String? = null
)

data class OfflineDownloadState(val items: List<OfflineDownload> = emptyList(), val error: String? = null)

interface OfflineDownloadReader : Closeable {
    fun size(): Long
    fun version(): String
    fun readAt(position: Long, data: ByteArray): Int
}

fun interface OfflineDownloadOpener {
    fun open(source: DownloadableMediaSource): OfflineDownloadReader
}

/** Each completed file belongs to a durable source version. Partial files never enter playback. */
class OfflineDownloads private constructor(
    private val root: File,
    private val opener: OfflineDownloadOpener,
    private val quota: () -> Long,
    private val authorize: () -> Unit,
    @Suppress("UNUSED_PARAMETER") internalMarker: Boolean
) {
    constructor(
        root: File,
        opener: OfflineDownloadOpener,
        quota: () -> Long,
        authorize: () -> Unit
    ) : this(root, opener, quota, authorize, true)

    constructor(
        root: File,
        open: (DesktopMediaReference) -> OfflineDownloadReader,
        quota: () -> Long,
        authorize: () -> Unit
    ) : this(
        root = root,
        opener = OfflineDownloadOpener { source ->
            when (source) {
                is DownloadableMediaSource.Desktop -> open(source.reference)
                is DownloadableMediaSource.Provider -> error("不支持下载音源：${source.providerId}")
            }
        },
        quota = quota,
        authorize = authorize,
        internalMarker = true
    )

    private val json = DefaultCoreClient.DefaultJson
    private val manifest = File(root, "downloads.json")
    private val mutable = MutableStateFlow(OfflineDownloadState())
    val state = mutable.asStateFlow()
    @Volatile private var active: Pair<String, OfflineDownloadReader>? = null
    private val processing = java.util.concurrent.atomic.AtomicBoolean()

    init {
        root.mkdirs()
        try {
            val rows = if (manifest.exists()) decodeManifest(manifest.readText()) else emptyList()
            require(rows.map { it.id }.distinct().size == rows.size && rows.all { UUID.fromString(it.id).toString() == it.id })
            mutable.value = OfflineDownloadState(rows.map { row ->
                when {
                    row.size > 0 && row.source.sourceVersion != null && file(row.id).isFile && file(row.id).length() == row.size ->
                        row.copy(status = OfflineDownloadStatus.READY, bytes = row.size)
                    row.status == OfflineDownloadStatus.DOWNLOADING || row.status == OfflineDownloadStatus.QUEUED ->
                        row.copy(status = OfflineDownloadStatus.PAUSED)
                    row.status == OfflineDownloadStatus.READY && (!file(row.id).isFile || file(row.id).length() != row.size) ->
                        row.copy(status = OfflineDownloadStatus.FAILED, error = "下载文件缺失，请重新下载")
                    else -> row
                }
            })
        } catch (error: Exception) {
            mutable.value = OfflineDownloadState(error = "下载记录无法读取：${error.message}")
        }
    }

    private fun decodeManifest(raw: String): List<OfflineDownload> {
        val array = json.parseToJsonElement(raw) as? JsonArray
            ?: throw IllegalArgumentException("downloads.json 必须为数组")
        return array.map { elem ->
            val obj = elem as? JsonObject ?: throw IllegalArgumentException("downloads.json 条目无效")
            if ("source" in obj) {
                json.decodeFromJsonElement<OfflineDownload>(obj)
            } else {
                val legacy = json.decodeFromJsonElement<LegacyOfflineDownloadRow>(obj)
                OfflineDownload(
                    id = legacy.id,
                    reference = legacy.reference,
                    track = legacy.track,
                    host = legacy.host,
                    status = legacy.status,
                    bytes = legacy.bytes,
                    size = legacy.size,
                    error = legacy.error
                )
            }
        }
    }

    private fun file(id: String) = File(root, "$id.media")
    private fun partial(id: String) = File(root, "$id.part")

    @Synchronized
    private fun save(items: List<OfflineDownload>) {
        check(mutable.value.error == null) { mutable.value.error!! }
        val temporary = File(root, "downloads.json.new")
        FileOutputStream(temporary).use { output ->
            output.write(json.encodeToString(items).toByteArray())
            output.fd.sync()
        }
        Files.move(temporary.toPath(), manifest.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        mutable.value = OfflineDownloadState(items)
    }

    @Synchronized
    fun enqueue(reference: DesktopMediaReference, track: CoreTrackView, host: String) {
        enqueue(DownloadableMediaSource.Desktop(reference), track, host)
    }

    @Synchronized
    fun enqueue(source: DownloadableMediaSource, track: CoreTrackView, host: String) {
        val targetKey = source.identityKey()
        val existing = mutable.value.items.firstOrNull { it.source.identityKey() == targetKey }
        if (existing?.status == OfflineDownloadStatus.READY) return
        if (existing != null) {
            resume(existing.id)
            return
        }
        require(mutable.value.items.size < 500) { "下载列表已满，请移除不需要的下载" }
        save(
            mutable.value.items + OfflineDownload(
                id = UUID.randomUUID().toString(),
                source = source,
                track = track.copy(source = null, queueEntryId = null),
                host = host
            )
        )
    }

    @Synchronized
    fun resume(id: String) {
        save(mutable.value.items.map {
            if (it.id == id && it.status != OfflineDownloadStatus.READY && it.status != OfflineDownloadStatus.DOWNLOADING) {
                it.copy(status = OfflineDownloadStatus.QUEUED, error = null)
            } else it
        })
    }

    @Synchronized
    fun pause(id: String) {
        save(mutable.value.items.map {
            if (it.id == id && it.status in setOf(OfflineDownloadStatus.QUEUED, OfflineDownloadStatus.DOWNLOADING)) {
                it.copy(status = OfflineDownloadStatus.PAUSED)
            } else it
        })
        active?.takeIf { it.first == id }?.second?.close()
    }

    @Synchronized
    fun pauseAll() {
        if (mutable.value.error != null) return
        save(mutable.value.items.map {
            if (it.status in setOf(OfflineDownloadStatus.QUEUED, OfflineDownloadStatus.DOWNLOADING)) {
                it.copy(status = OfflineDownloadStatus.PAUSED)
            } else it
        })
        active?.second?.close()
    }

    @Synchronized
    fun remove(id: String) {
        if (mutable.value.items.none { it.id == id }) return
        pause(id)
        save(mutable.value.items.filterNot { it.id == id })
        file(id).delete()
        partial(id).delete()
    }

    @Synchronized
    fun track(row: OfflineDownload): CoreTrackView? = row.takeIf {
        it.status == OfflineDownloadStatus.READY && file(it.id).isFile && file(it.id).length() == it.size
    }?.track?.copy(id = "offline-download:${row.id}", source = file(row.id).absolutePath, queueEntryId = null)

    @Synchronized
    fun find(serverId: String, libraryId: String?, sourceId: String): CoreTrackView? =
        mutable.value.items.firstOrNull {
            val desktop = it.source as? DownloadableMediaSource.Desktop ?: return@firstOrNull false
            desktop.reference.serverId == serverId &&
                desktop.reference.libraryId == libraryId &&
                desktop.reference.sourceId == sourceId
        }?.let(::track)

    @Synchronized
    fun findProvider(providerId: String, trackId: String): CoreTrackView? =
        mutable.value.items.firstOrNull {
            val provider = it.source as? DownloadableMediaSource.Provider ?: return@firstOrNull false
            provider.providerId == providerId && provider.trackId == trackId
        }?.let(::track)

    @Synchronized
    fun tracks(): List<CoreTrackView> = mutable.value.items.mapNotNull(::track)

    @Synchronized
    private fun update(id: String, transform: (OfflineDownload) -> OfflineDownload) {
        save(mutable.value.items.map { if (it.id == id) transform(it) else it })
    }

    @Synchronized
    private fun progress(id: String, bytes: Long, checkpoint: Boolean) {
        val items = mutable.value.items.map { if (it.id == id) it.copy(bytes = bytes) else it }
        if (checkpoint) save(items) else mutable.value = mutable.value.copy(items = items)
    }

    suspend fun runPending() = withContext(Dispatchers.IO) {
        if (!processing.compareAndSet(false, true)) return@withContext
        try {
            while (currentCoroutineContext().isActive) {
                val entry = mutable.value.items.firstOrNull { it.status == OfflineDownloadStatus.QUEUED } ?: break
                try {
                    authorize()
                    update(entry.id) { it.copy(status = OfflineDownloadStatus.DOWNLOADING, error = null) }
                    val reader = opener.open(entry.source)
                    active = entry.id to reader
                    reader.use {
                        val size = reader.size()
                        val version = reader.version()
                        val otherBytes = mutable.value.items.filter { it.id != entry.id }.sumOf {
                            if (it.status == OfflineDownloadStatus.READY) it.size else partial(it.id).length()
                        }
                        val remainingQuota = quota() - otherBytes
                        require(entry.source.sourceVersion == null || entry.source.sourceVersion == version) {
                            "音源文件已改变，请移除此任务后重新下载"
                        }
                        val part = partial(entry.id)

                        val finalSize: Long
                        if (size > 0L) {
                            require(size <= quota()) { "歌曲超过下载空间额度" }
                            require(size <= remainingQuota) { "下载空间额度不足，请删除下载或提高额度" }
                            require(part.length() <= size) { "下载片段无效，请移除此任务后重新下载" }
                            require(root.usableSpace >= size - part.length() + 64L * 1024 * 1024) { "手机存储空间不足" }
                            update(entry.id) {
                                it.copy(
                                    source = it.source.withSourceVersion(version),
                                    size = size,
                                    bytes = part.length()
                                )
                            }
                            RandomAccessFile(part, "rw").use { output ->
                                var offset = output.length()
                                var savedAt = offset
                                output.seek(offset)
                                val buffer = ByteArray(256 * 1024)
                                while (offset < size) {
                                    currentCoroutineContext().ensureActive()
                                    authorize()
                                    check(mutable.value.items.any { it.id == entry.id && it.status == OfflineDownloadStatus.DOWNLOADING }) {
                                        "下载已暂停"
                                    }
                                    val count = reader.readAt(offset, buffer)
                                    check(count in 1..minOf(buffer.size.toLong(), size - offset).toInt()) {
                                        "音源未返回完整音频"
                                    }
                                    output.write(buffer, 0, count)
                                    offset += count
                                    val checkpoint = offset - savedAt >= 4L * 1024 * 1024 || offset == size
                                    progress(entry.id, offset, checkpoint)
                                    if (checkpoint) savedAt = offset
                                }
                                output.fd.sync()
                            }
                            finalSize = size
                        } else {
                            // Indeterminate-length HTTP 200 stream: read until EOF while enforcing quota & storage
                            if (part.exists()) part.delete()
                            update(entry.id) {
                                it.copy(
                                    source = it.source.withSourceVersion(version),
                                    size = 0L,
                                    bytes = 0L
                                )
                            }
                            var offset = 0L
                            RandomAccessFile(part, "rw").use { output ->
                                var savedAt = 0L
                                val buffer = ByteArray(256 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    authorize()
                                    check(mutable.value.items.any { it.id == entry.id && it.status == OfflineDownloadStatus.DOWNLOADING }) {
                                        "下载已暂停"
                                    }
                                    val count = reader.readAt(offset, buffer)
                                    if (count <= 0) break
                                    require(offset + count <= remainingQuota) { "下载空间额度不足，请删除下载或提高额度" }
                                    require(root.usableSpace >= count + 64L * 1024 * 1024) { "手机存储空间不足" }
                                    output.write(buffer, 0, count)
                                    offset += count
                                    val checkpoint = offset - savedAt >= 4L * 1024 * 1024
                                    progress(entry.id, offset, checkpoint)
                                    if (checkpoint) savedAt = offset
                                }
                                output.fd.sync()
                            }
                            require(offset > 0L) { "音源未返回有效音频数据" }
                            finalSize = offset
                        }

                        synchronized(this@OfflineDownloads) {
                            if (mutable.value.items.any { it.id == entry.id && it.status == OfflineDownloadStatus.DOWNLOADING }) {
                                Files.move(part.toPath(), file(entry.id).toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                                update(entry.id) { it.copy(status = OfflineDownloadStatus.READY, size = finalSize, bytes = finalSize) }
                            }
                        }
                    }
                } catch (cancel: CancellationException) {
                    update(entry.id) { if (it.status == OfflineDownloadStatus.DOWNLOADING) it.copy(status = OfflineDownloadStatus.PAUSED) else it }
                    throw cancel
                } catch (error: Exception) {
                    update(entry.id) {
                        if (it.status in setOf(OfflineDownloadStatus.DOWNLOADING, OfflineDownloadStatus.QUEUED)) {
                            it.copy(status = OfflineDownloadStatus.FAILED, error = error.message ?: "下载失败，请重试")
                        } else it
                    }
                } finally {
                    active = null
                    if (mutable.value.items.none { it.id == entry.id }) {
                        partial(entry.id).delete()
                        file(entry.id).delete()
                    }
                }
            }
        } finally {
            processing.set(false)
        }
    }
}
