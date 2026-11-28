package com.twilightecho.android.adapters.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.FtsOptions
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["source_key"]),
        Index(value = ["relative_path"]),
        Index(value = ["folder_path"]),
        Index(value = ["added_at"])
    ]
)
data class TrackEntity(
    @PrimaryKey val id: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    val source: String? = null,
    val title: String,
    val artist: String = "",
    @ColumnInfo(name = "artists_json") val artistsJson: String = "[]",
    val album: String = "",
    @ColumnInfo(name = "album_id") val albumId: String? = null,
    @ColumnInfo(name = "album_artist") val albumArtist: String? = null,
    val cover: String? = null,
    @ColumnInfo(name = "unavailable_reason") val unavailableReason: String? = null,
    val duration: Double = 0.0,
    val size: Long? = null,
    val format: String? = null,
    @ColumnInfo(name = "sample_rate") val sampleRate: Int? = null,
    val bitrate: Double? = null,
    @ColumnInfo(name = "bit_depth") val bitDepth: Int? = null,
    @ColumnInfo(name = "disc_number") val discNumber: Int? = null,
    @ColumnInfo(name = "track_number") val trackNumber: Int? = null,
    @ColumnInfo(name = "release_date") val releaseDate: String? = null,
    val genre: String? = null,
    @ColumnInfo(name = "added_at") val addedAt: Long? = null,
    @ColumnInfo(name = "last_modified_ms") val lastModifiedMs: Long? = null,
    val bpm: Double? = null,
    val isrc: String? = null,
    @ColumnInfo(name = "cue_start_sec") val cueStartSec: Double? = null,
    @ColumnInfo(name = "cue_end_sec") val cueEndSec: Double? = null,
    @ColumnInfo(name = "cue_virtual_pregap_sec") val cueVirtualPregapSec: Double? = null,
    @ColumnInfo(name = "cue_source_pregap_sec") val cueSourcePregapSec: Double? = null,
    @ColumnInfo(name = "relative_path") val relativePath: String? = null,
    @ColumnInfo(name = "folder_path") val folderPath: String? = null,
    @ColumnInfo(name = "has_embedded_lyrics") val hasEmbeddedLyrics: Boolean = false,
    @ColumnInfo(name = "local_lyrics_uri") val localLyricsUri: String? = null,
    @ColumnInfo(name = "embedded_lyrics_text") val embeddedLyricsText: String? = null,
    @ColumnInfo(name = "replay_gain_track_gain_db") val replayGainTrackGainDb: Double? = null,
    @ColumnInfo(name = "replay_gain_album_gain_db") val replayGainAlbumGainDb: Double? = null,
    @ColumnInfo(name = "r128_track_gain_db") val r128TrackGainDb: Double? = null,
    @ColumnInfo(name = "r128_album_gain_db") val r128AlbumGainDb: Double? = null,
    @ColumnInfo(name = "measured_integrated_lufs") val measuredIntegratedLufs: Double? = null,
    @ColumnInfo(name = "measured_true_peak_db") val measuredTruePeakDb: Double? = null,
    @ColumnInfo(name = "title_pinyin") val titlePinyin: String = "",
    @ColumnInfo(name = "title_pinyin_initials") val titlePinyinInitials: String = "",
    @ColumnInfo(name = "artist_pinyin") val artistPinyin: String = "",
    @ColumnInfo(name = "artist_pinyin_initials") val artistPinyinInitials: String = "",
    @ColumnInfo(name = "album_pinyin") val albumPinyin: String = "",
    @ColumnInfo(name = "album_pinyin_initials") val albumPinyinInitials: String = "",
    @ColumnInfo(name = "is_cue_track") val isCueTrack: Boolean = false,
    @ColumnInfo(name = "is_sacd_track") val isSacdTrack: Boolean = false,
    val authority: String? = null,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long = 0L
)

@Fts4(
    contentEntity = TrackEntity::class,
    tokenizer = FtsOptions.TOKENIZER_UNICODE61
)
@Entity(tableName = "track_fts")
data class TrackFtsEntity(
    @PrimaryKey @ColumnInfo(name = "rowid") val rowId: Int = 0,
    val title: String,
    val artist: String,
    val album: String,
    @ColumnInfo(name = "album_artist") val albumArtist: String?,
    val genre: String?,
    @ColumnInfo(name = "relative_path") val relativePath: String?,
    @ColumnInfo(name = "title_pinyin") val titlePinyin: String,
    @ColumnInfo(name = "title_pinyin_initials") val titlePinyinInitials: String,
    @ColumnInfo(name = "artist_pinyin") val artistPinyin: String,
    @ColumnInfo(name = "artist_pinyin_initials") val artistPinyinInitials: String,
    @ColumnInfo(name = "album_pinyin") val albumPinyin: String,
    @ColumnInfo(name = "album_pinyin_initials") val albumPinyinInitials: String
)

@Entity(tableName = "folders")
data class FolderEntity(
    @PrimaryKey @ColumnInfo(name = "folder_path") val folderPath: String,
    @ColumnInfo(name = "display_name") val displayName: String,
    @ColumnInfo(name = "tree_uri") val treeUri: String? = null,
    val authority: String? = null,
    @ColumnInfo(name = "track_count") val trackCount: Int = 0,
    @ColumnInfo(name = "last_scanned_at_ms") val lastScannedAtMs: Long = 0L
)

@Entity(tableName = "play_stats")
data class PlayStatsEntity(
    @PrimaryKey @ColumnInfo(name = "track_id") val trackId: String,
    @ColumnInfo(name = "play_count") val playCount: Int = 0,
    @ColumnInfo(name = "last_played_at_ms") val lastPlayedAtMs: Long? = null,
    @ColumnInfo(name = "skip_count") val skipCount: Int = 0,
    @ColumnInfo(name = "rating_half_stars") val ratingHalfStars: Int = 0,
    @ColumnInfo(name = "updated_at_ms") val updatedAtMs: Long = 0L
)

@Entity(
    tableName = "replay_gain_cache",
    indices = [Index(value = ["source_key"])]
)
data class ReplayGainCacheEntity(
    @PrimaryKey @ColumnInfo(name = "cache_key") val cacheKey: String,
    @ColumnInfo(name = "source_key") val sourceKey: String,
    @ColumnInfo(name = "file_size") val fileSize: Long? = null,
    @ColumnInfo(name = "last_modified_ms") val lastModifiedMs: Long? = null,
    @ColumnInfo(name = "replay_gain_track_gain_db") val replayGainTrackGainDb: Double? = null,
    @ColumnInfo(name = "replay_gain_album_gain_db") val replayGainAlbumGainDb: Double? = null,
    @ColumnInfo(name = "r128_track_gain_db") val r128TrackGainDb: Double? = null,
    @ColumnInfo(name = "r128_album_gain_db") val r128AlbumGainDb: Double? = null,
    @ColumnInfo(name = "measured_integrated_lufs") val measuredIntegratedLufs: Double? = null,
    @ColumnInfo(name = "measured_true_peak_db") val measuredTruePeakDb: Double? = null,
    @ColumnInfo(name = "measured_at_ms") val measuredAtMs: Long = 0L
)
