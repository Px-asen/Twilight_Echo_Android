@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package com.twilightecho.android.adapters

import android.util.JsonReader
import android.util.JsonToken
import android.util.JsonWriter
import com.twilightecho.android.runtimehost.StoredSession
import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.encoding.ChunkedDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import java.io.File
import java.io.StringWriter
import java.io.Writer

@Serializable private data class SessionEnvelope<T>(val revision: String, val payloadJson: T)

// The file wraps the entire Core document in a single escaped JSON string. Even
// decoding that string normally can exhaust the heap before the Core can prune it.
private class PayloadChunks(private val output: Writer?) : KSerializer<String> by String.serializer() {
    override fun deserialize(decoder: Decoder): String {
        (decoder as ChunkedDecoder).decodeStringChunked { output?.write(it) }
        return ""
    }
}

private fun File.readEnvelope(json: Json, output: Writer?): String = inputStream().use {
    json.decodeFromStream(SessionEnvelope.serializer(PayloadChunks(output)), it).revision
}

internal fun readSessionRevision(file: File, json: Json): String? = try {
    file.readEnvelope(json, null)
} catch (_: SerializationException) {
    null
}

@Serializable private data class QueueId(val id: String)
@Serializable private data class Heart(val baseQueue: QueueId? = null)
@Serializable private data class Selection(val libraryQueue: QueueId? = null, val heart: Heart? = null)
@Serializable private data class QueueIndex(val schema: String, val session: Selection?, val queues: List<QueueId>)
private val indexJson = Json { ignoreUnknownKeys = true }

/** Keep only queues referenced by portable-core/1. Never rewrite the original during load. */
internal fun readLargeSession(file: File, json: Json): StoredSession {
    val payload = File.createTempFile("session-", ".tmp", file.parentFile)
    try {
        val revision = payload.bufferedWriter().use { file.readEnvelope(json, it) }
        val index = try {
            payload.inputStream().use { indexJson.decodeFromStream<QueueIndex>(it) }
        } catch (_: SerializationException) {
            null // Legacy sessions are migrated by the Core, not by this adapter.
        }
        if (index?.schema != "portable-core/1") return StoredSession(revision, payload.readText())
        val keep = setOfNotNull(index.session?.libraryQueue?.id, index.session?.heart?.baseQueue?.id)
        if (index.queues.all { it.id in keep }) return StoredSession(revision, payload.readText())

        // Index first so neither object key order nor the location of the active queue matters.
        val result = StringWriter()
        JsonReader(payload.bufferedReader()).use { reader ->
            JsonWriter(result).use { writer ->
                reader.beginObject()
                writer.beginObject()
                while (reader.hasNext()) {
                    val name = reader.nextName()
                    writer.name(name)
                    if (name == "queues") {
                        reader.beginArray()
                        writer.beginArray()
                        for (queue in index.queues) {
                            if (queue.id in keep) reader.copyValue(writer) else reader.skipValue()
                        }
                        reader.endArray()
                        writer.endArray()
                    } else reader.copyValue(writer)
                }
                reader.endObject()
                writer.endObject()
            }
        }
        return StoredSession(revision, result.toString())
    } finally {
        payload.delete()
    }
}

private fun JsonReader.copyValue(writer: JsonWriter) {
    when (peek()) {
        JsonToken.BEGIN_OBJECT -> {
            beginObject(); writer.beginObject()
            while (hasNext()) { writer.name(nextName()); copyValue(writer) }
            endObject(); writer.endObject()
        }
        JsonToken.BEGIN_ARRAY -> {
            beginArray(); writer.beginArray()
            while (hasNext()) copyValue(writer)
            endArray(); writer.endArray()
        }
        JsonToken.STRING -> writer.value(nextString())
        JsonToken.NUMBER -> writer.value(nextString().toBigDecimal())
        JsonToken.BOOLEAN -> writer.value(nextBoolean())
        JsonToken.NULL -> { nextNull(); writer.nullValue() }
        else -> error("Expected a session value")
    }
}
