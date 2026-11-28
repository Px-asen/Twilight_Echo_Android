package com.twilightecho.android.nativeintegration

import android.content.Context
import com.twilightecho.android.coreclient.AudioFileMetadata
import com.twilightecho.android.coreclient.DefaultCoreClient
import kotlinx.serialization.Serializable
import java.io.IOException

/** A lazy metadata-only engine: its SAF grants and cancellation are independent of playback. */
class NativeAudioMetadataReader(context: Context) : AutoCloseable {
    private val appContext = context.applicationContext
    private val jni = TwilightAudioEngineJni()
    private val inputs = NativeAudioInputProvider { source ->
        if (source.startsWith("content://")) ContentAudioDataSource(appContext, source) else null
    }
    private var engine = 0L

    @Serializable
    private data class ExtraMetadataPayload(
        val embeddedLyrics: String? = null,
        val replayGainTrackGain: Double? = null,
        val replayGainAlbumGain: Double? = null,
        val replayGainTrackPeak: Double? = null,
        val replayGainAlbumPeak: Double? = null,
        val r128TrackGain: Double? = null,
        val r128AlbumGain: Double? = null
    )

    @Synchronized
    fun read(source: String): AudioFileMetadata {
        if (!jni.isNativeLibraryLoaded) throw IOException("当前版本未启用共享音频元数据读取")
        if (engine == 0L) {
            engine = jni.nativeCreateEngine()
            check(engine != 0L) { "无法创建音频元数据读取器" }
            check(jni.nativeSetInputProvider(engine, inputs) == 0)
        }
        val metadata = DefaultCoreClient.DefaultJson.decodeFromString<AudioFileMetadata>(jni.nativeGetMetadataJson(engine, source))
        if (metadata.error.isNotEmpty()) throw IOException(metadata.error)
        if (!jni.isExtNativeLibraryLoaded) return metadata
        val extra = readExtraMetadata(source) ?: return metadata
        return metadata.copy(
            replayGainTrackGainDb = metadata.replayGainTrackGainDb ?: extra.replayGainTrackGain?.takeIf { it.isFinite() },
            replayGainAlbumGainDb = metadata.replayGainAlbumGainDb ?: extra.replayGainAlbumGain?.takeIf { it.isFinite() },
            r128TrackGainDb = metadata.r128TrackGainDb ?: extra.r128TrackGain?.takeIf { it.isFinite() },
            r128AlbumGainDb = metadata.r128AlbumGainDb ?: extra.r128AlbumGain?.takeIf { it.isFinite() },
            replayGainTrackPeak = metadata.replayGainTrackPeak ?: extra.replayGainTrackPeak?.takeIf { it.isFinite() },
            replayGainAlbumPeak = metadata.replayGainAlbumPeak ?: extra.replayGainAlbumPeak?.takeIf { it.isFinite() },
            embeddedLyrics = metadata.embeddedLyrics?.takeIf { it.isNotBlank() }
                ?: extra.embeddedLyrics?.takeIf { it.isNotBlank() }
        )
    }

    private fun readExtraMetadata(source: String): ExtraMetadataPayload? {
        val customInput = if (source.startsWith("content://", ignoreCase = true)) {
            runCatching { inputs.open(source) }.getOrNull()
        } else {
            null
        }
        return try {
            val raw = jni.nativeExtractExtraMetadataJson(source, customInput)
            if (raw.isBlank() || raw == "{}") null
            else runCatching { DefaultCoreClient.DefaultJson.decodeFromString<ExtraMetadataPayload>(raw) }.getOrNull()
        } finally {
            runCatching { customInput?.close() }
        }
    }

    override fun close() {
        inputs.cancelAll()
        synchronized(this) {
            if (engine != 0L) jni.nativeDestroyEngine(engine)
            engine = 0L
        }
    }
}
