package com.twilightecho.android.adapters

import com.twilightecho.android.coreclient.DefaultCoreClient
import com.twilightecho.android.runtimehost.SaveSessionResult
import com.twilightecho.android.runtimehost.SessionStorePort
import com.twilightecho.android.runtimehost.StoredSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.encodeToStream
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/**
 * Android implementation of `SessionStorePort` (Sections 8.1 & 14.2).
 *
 * Guarantees:
 * 1. Compare-And-Swap (`expectedRevision`) conflict detection under a coroutine `Mutex`.
 * 2. Atomic file replacement via temp file + `FileDescriptor.sync()` + rename so crashes
 *    never leave a partially written session recovery file.
 */
@OptIn(ExperimentalSerializationApi::class)
class AndroidSessionStoreAdapter(
    private val storageDirectory: File,
    private val fileName: String = "twilight_core_session.json",
    private val json: Json = DefaultCoreClient.DefaultJson,
    private val recoveryBackup: File? = null
) : SessionStorePort {

    private val mutex = Mutex()
    private val targetFile = File(storageDirectory, fileName)
    private val tempFile = File(storageDirectory, "$fileName.tmp")
    private var recoveryPending = recoveryBackup != null

    override suspend fun load(): StoredSession? = withContext(Dispatchers.IO) {
        mutex.withLock {
            val stored = readLocked()
            if (!recoveryPending) return@withLock stored
            if (!targetFile.exists()) {
                recoveryPending = false
                return@withLock null
            }
            // The same envelope contains playlists, bookmarks, EQ and lyrics. Never erase it wholesale.
            val backup = checkNotNull(recoveryBackup)
            val tmp = File(backup.parentFile, backup.name + ".tmp")
            targetFile.copyTo(tmp, overwrite = true)
            Files.move(tmp.toPath(), backup.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            val recovered = stored?.let { record ->
                val payload = runCatching { json.parseToJsonElement(record.payloadJson).jsonObject }.getOrNull()
                payload?.let { record.copy(payloadJson = withoutPlayback(it).toString()) }
            }
            if (recovered != null) writeLocked(recovered)
            recoveryPending = false
            recovered
        }
    }

    override suspend fun save(
        payloadJson: String,
        expectedRevision: String?
    ): SaveSessionResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val existing = if (targetFile.exists()) readSessionRevision(targetFile, json) else null
            if (expectedRevision != null && existing != null && existing != expectedRevision) {
                return@withLock SaveSessionResult.Conflict(
                    actualRevision = existing,
                    reason = "conflict"
                )
            }

            val nextRevisionNumber = (existing?.removePrefix("rev-")?.toLongOrNull() ?: 0L) + 1L
            val nextRevision = "rev-$nextRevisionNumber"
            val nextStored = StoredSession(
                revision = nextRevision,
                payloadJson = payloadJson
            )

            writeLocked(nextStored)
            SaveSessionResult.Ok(revision = nextRevision)
        }
    }

    private fun writeLocked(record: StoredSession) {
        storageDirectory.mkdirs()
        FileOutputStream(tempFile).use { fos ->
            json.encodeToStream(record, fos)
            fos.fd.sync()
        }
        Files.move(tempFile.toPath(), targetFile.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
    }

    private fun withoutPlayback(payload: JsonObject): JsonObject {
        val result = payload.toMutableMap()
        result.remove("sleepTimer")
        if ("queueTracks" in payload) result["queueTracks"] = JsonArray(emptyList())
        result["session"] = JsonNull
        result["queues"] = JsonArray(emptyList())
        return JsonObject(result)
    }

    private fun readLocked(): StoredSession? {
        if (!targetFile.exists()) return null
        return try {
            if (targetFile.length() > 1024 * 1024) readLargeSession(targetFile, json)
            else targetFile.inputStream().use { json.decodeFromStream<StoredSession>(it) }
        } catch (_: kotlinx.serialization.SerializationException) {
            null
        }
    }
}
