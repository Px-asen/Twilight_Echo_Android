package com.twilightecho.android.coreclient

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Display identity projection for a track (aligned with `src/shared/coreViews.ts`).
 * Display identity is not an authorization to open a source directly.
 */
@Serializable
data class CoreTrackView(
    val id: String,
    val queueEntryId: String? = null,
    val title: String,
    val artist: String = "",
    val artists: List<String> = emptyList(),
    val album: String = "",
    val albumId: String? = null,
    val source: String? = null,
    val ncmSongId: String? = null,
    val cover: String? = null,
    val unavailableReason: String? = null,
    val duration: Double = 0.0,
    val size: Long? = null,
    val format: String? = null,
    val sampleRate: Int? = null,
    val bitrate: Double? = null,
    val bitDepth: Int? = null,
    val discNumber: Int? = null,
    val trackNumber: Int? = null,
    val releaseDate: String? = null,
    val genre: String? = null,
    val albumArtist: String? = null,
    val addedAt: Long? = null,
    val bpm: Double? = null,
    val isrc: String? = null,
    val catalog: CatalogTrackReferences? = null,
    val cueRange: CueRange? = null,
    val relativePath: String? = null,
    val hasEmbeddedLyrics: Boolean = false,
    val localLyricsUri: String? = null,
    val embeddedLyricsText: String? = null,
    val replayGainTrackGainDb: Double? = null,
    val replayGainAlbumGainDb: Double? = null,
    val r128TrackGainDb: Double? = null,
    val r128AlbumGainDb: Double? = null,
    val measuredIntegratedLufs: Double? = null,
    val measuredTruePeakDb: Double? = null
)

/**
 * Enriched metadata and audio header details probed on demand when inspecting a track's tags/info.
 */
@Serializable
data class TrackInspectionDetails(
    val title: String? = null,
    val artist: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val composer: String? = null,
    val trackNumber: Int? = null,
    val discNumber: Int? = null,
    val releaseDate: String? = null,
    val genre: String? = null,
    val format: String? = null,
    val mimeType: String? = null,
    val durationSeconds: Double? = null,
    val sampleRate: Int? = null,
    val bitDepth: Int? = null,
    val channels: Int? = null,
    val bitrateKbps: Double? = null,
    val fileSize: Long? = null,
    val fileName: String? = null,
    val displayPath: String? = null
)

@Serializable
data class CoreUpcomingTrack(
    val id: String,
    val queueEntryId: String? = null,
    val title: String,
    val artist: String = "",
    val album: String = "",
    val duration: Double = 0.0,
    val cueRange: CueRange? = null
)

@Serializable
enum class PlayMode {
    @SerialName("sequence") SEQUENCE,
    @SerialName("loop") LOOP,
    @SerialName("single") SINGLE,
    @SerialName("shuffle") SHUFFLE,
    @SerialName("heart") HEART;

    fun toWireValue(): String = name.lowercase()

    companion object {
        fun fromWireValue(value: String?): PlayMode =
            entries.firstOrNull { it.name.equals(value, ignoreCase = true) } ?: SEQUENCE
    }
}

/**
 * Bounded playback projection aligned with `CORE_PLAYBACK_FIELDS` in `src/shared/coreViews.ts`.
 */
@Serializable
data class CorePlaybackView(
    val streamTitle: String? = null,
    val dspActive: Boolean = false,
    val eqActive: Boolean = false,
    val perfectReason: String? = null,
    val perfectReasonCode: String? = null,
    val exclusive: Boolean = false,
    val actualDeviceId: String? = null,
    val actualDeviceName: String? = null,
    val latencyMs: Double = 0.0,
    val bufferSizeFrames: Int = 0,
    val gaplessBlockedReason: String? = null,
    val state: String = "stopped", // "stopped" | "loading" | "playing" | "paused" | "buffering" | "error"
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val volume: Double = 1.0,
    val playbackRate: Double = 1.0,
    val playMode: String = "sequence",
    val queueIndex: Int = -1,
    val queueToken: String? = null,
    val queueRevision: Long = 0L,
    val upcomingQueueIndex: Int? = null,
    val requestedConfigRevision: Long = 0L,
    val appliedConfigRevision: Long = 0L,
    val nativePlaybackActive: Boolean = false,
    val codec: String? = null,
    val bitrate: Double? = null,
    val sourceSampleRate: Int? = null,
    val sourceChannels: Int? = null,
    val sourceBitDepth: Int? = null,
    val decodedSampleRate: Int? = null,
    val decodedBitDepth: Int? = null,
    val decodedChannels: Int? = null,
    val decodedSampleFormat: String? = null,
    val outputBackend: String? = null,
    val actualSampleRate: Int? = null,
    val actualBitDepth: Int? = null,
    val actualChannels: Int? = null,
    val actualSampleFormat: String? = null,
    val requestedSampleRate: Int? = null,
    val usbPcmPreferenceAccepted: Boolean = false,
    val usbPcmFormatMatched: Boolean = false,
    val requestedSampleFormat: String? = null,
    val hardwareSampleRate: Int? = null,
    val hardwareBitDepth: Int? = null,
    val hardwareChannels: Int? = null,
    val hardwareSampleFormat: String? = null,
    val outputPerfect: Boolean = false,
    val sourceExact: Boolean = false,
    val pcmPassthrough: Boolean = false,
    val isDsd: Boolean = false,
    val dsdMode: String? = null,
    val dsdRate: Int? = null,
    val actualDsdRate: Int? = null,
    val dsdRatePolicy: String? = null,
    val dsdConversion: String? = null,
    val dsdConversionReason: String? = null,
    val transportSampleRate: Int? = null,
    val semanticSampleRate: Int? = null,
    val gaplessActive: Boolean = false,
    val preloadReady: Boolean = false,
    val crossfadeActive: Boolean = false,
    val crossfadeSeconds: Double = 0.0,
    val crossfadeMixActive: Boolean = false,
    val crossfadeEffectiveSeconds: Double = 0.0,
    val crossfadeCurve: String? = null,
    val crossfadeBlockedReason: String? = null,
    val autoMixMode: String = "off",
    val autoMixState: String = "idle",
    val autoMixReason: String = "",
    val autoMixStrategy: String = "",
    val autoMixPlanId: Long = 0,
    val autoMixDurationSeconds: Double = 0.0,
    val autoMixDecodeMs: Long = 0,
    val autoMixPrepareMs: Long = 0,
    val clipCount: Long = 0L,
    val upcomingTrack: CoreUpcomingTrack? = null
)

@Serializable
data class CoreErrorView(
    val code: CoreErrorCode,
    val message: String,
    val retryable: Boolean = false,
    val details: String? = null
)

@Serializable
data class CoreQueueEntryView(
    val occurrenceId: String,
    val index: Int,
    val track: CoreTrackView? = null
)

/**
 * Windowed queue projection returned by `playback.getQueueWindow` / `queue.page`.
 */
@Serializable
data class CoreQueueWindowView(
    val queueId: String = "default",
    val revision: Long = 0L,
    val total: Int = 0,
    val offset: Int = 0,
    val limit: Int = 50,
    val currentIndex: Int = -1,
    val currentOccurrenceId: String? = null,
    val items: List<CoreQueueEntryView> = emptyList()
)

/**
 * Phase 2 DTOs: Synchronized Lyrics, Bookmarks, and Local Library Search Page.
 */
@Serializable
data class CoreLyricWord(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

@Serializable
data class CoreLyricLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
    val words: List<CoreLyricWord> = emptyList(),
    val romanization: String? = null
)

@Serializable
data class CoreLyricsView(
    val trackId: String,
    val source: String = "embedded",
    val synced: Boolean = true,
    val lines: List<CoreLyricLine> = emptyList()
)

/** Upper bound also handles several original/translated lines sharing a timestamp. */
fun List<CoreLyricLine>.lyricIndexAt(positionMs: Long, offsetMs: Long = 0L): Int {
    val time = positionMs + offsetMs
    var low = 0
    var high = size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (this[mid].timeMs <= time) low = mid + 1 else high = mid
    }
    return low - 1
}

@Serializable
data class CoreBookmarkView(
    val id: String,
    val trackId: String,
    val positionSec: Double,
    val label: String,
    val createdAtMs: Long
)

@Serializable
data class CoreLibrarySearchPage(
    val query: String,
    val total: Int,
    val items: List<CoreTrackView>,
    val offset: Int = 0,
    val revision: Long? = null
)

/**
 * Phase 3 DTOs: Custom Playlists, Album/Artist Collections, and Equalizer / DSP Configuration.
 */
@Serializable
data class CorePlaylistView(
    val id: String,
    val name: String,
    val trackIds: List<String> = emptyList(),
    val trackCount: Int = trackIds.size,
    val updatedAtMs: Long = 0L
)

@Serializable
data class CorePlaylistImportResult(
    val playlistId: String,
    val importedCount: Int,
    val unresolvedEntries: Int,
    val warnings: List<String> = emptyList()
)

@Serializable
data class CoreAlbumCollectionView(
    val id: String,
    val title: String,
    val artist: String = "",
    val trackCount: Int = 0,
    val totalDurationSec: Double = 0.0,
    val trackIds: List<String> = emptyList()
)

@Serializable
data class CoreArtistCollectionView(
    val id: String,
    val name: String,
    val albumCount: Int = 0,
    val trackCount: Int = 0,
    val trackIds: List<String> = emptyList()
)

@Serializable
data class CoreCollectionsView(
    val albums: List<CoreAlbumCollectionView> = emptyList(),
    val artists: List<CoreArtistCollectionView> = emptyList()
)

@Serializable
data class CoreEqConfigView(
    val enabled: Boolean = false,
    val preset: String = "Flat",
    val preampDb: Double = 0.0,
    val bandsDb: List<Double> = listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
    val bitPerfect: Boolean = true,
    val gapless: Boolean = true,
    val dsp: CoreDspConfig = CoreDspConfig(),
    val scenes: List<CoreDspScene> = emptyList()
) {
    companion object {
        val PRESETS: Map<String, List<Double>> = linkedMapOf(
            "Flat" to listOf(0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            "Bass Boost" to listOf(5.5, 4.5, 3.0, 1.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
            "Vocal" to listOf(-1.5, -1.0, 0.0, 2.0, 4.0, 4.0, 2.5, 1.0, 0.0, -0.5),
            "Rock" to listOf(4.0, 3.0, 1.5, -1.0, -1.5, 0.0, 2.0, 3.5, 4.0, 4.0),
            "Electronic" to listOf(4.5, 4.0, 1.5, 0.0, -1.5, 1.0, 0.5, 2.0, 4.0, 4.5),
            "Classical" to listOf(3.5, 2.5, 1.5, 1.0, -0.5, -0.5, 0.0, 1.5, 2.5, 3.0)
        )

        val BAND_FREQUENCIES_HZ: List<String> = listOf(
            "31Hz", "62Hz", "125Hz", "250Hz", "500Hz", "1kHz", "2kHz", "4kHz", "8kHz", "16kHz"
        )
    }
}
