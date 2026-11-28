package com.twilightecho.android.adapters.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks ORDER BY title COLLATE NOCASE ASC")
    suspend fun getAll(): List<TrackEntity>

    @Query("SELECT id FROM tracks")
    suspend fun getAllIds(): List<String>

    @Query("SELECT COUNT(*) FROM tracks")
    suspend fun count(): Int

    @Query("SELECT * FROM tracks WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<String>): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE source_key = :sourceKey")
    suspend fun getBySourceKey(sourceKey: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE source = :source")
    suspend fun getBySource(source: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE added_at IS NOT NULL ORDER BY added_at DESC, updated_at_ms DESC LIMIT :limit")
    suspend fun getRecentlyAdded(limit: Int): List<TrackEntity>

    @Query("SELECT * FROM tracks ORDER BY COALESCE(added_at, updated_at_ms) DESC LIMIT :limit")
    suspend fun getRecentlyAddedFallback(limit: Int): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE folder_path = :folderPath ORDER BY disc_number ASC, track_number ASC, title COLLATE NOCASE ASC")
    suspend fun getByExactFolder(folderPath: String): List<TrackEntity>

    @Query(
        "SELECT * FROM tracks WHERE folder_path = :folderPath OR folder_path LIKE :folderPrefix || '%' " +
            "ORDER BY folder_path COLLATE NOCASE ASC, disc_number ASC, track_number ASC, title COLLATE NOCASE ASC"
    )
    suspend fun getByFolderTree(folderPath: String, folderPrefix: String): List<TrackEntity>

    @Query(
        """
        SELECT tracks.* FROM tracks
        JOIN track_fts ON tracks.rowid = track_fts.rowid
        WHERE track_fts MATCH :ftsQuery
        ORDER BY tracks.title COLLATE NOCASE ASC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun searchFts(ftsQuery: String, limit: Int, offset: Int): List<TrackEntity>

    @Query(
        """
        SELECT * FROM tracks
        WHERE title LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR artist LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR album LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR COALESCE(album_artist, '') LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR COALESCE(genre, '') LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR COALESCE(relative_path, '') LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR title_pinyin LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR title_pinyin_initials LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR artist_pinyin LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR artist_pinyin_initials LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR album_pinyin LIKE '%' || :likeQuery || '%' ESCAPE '\'
           OR album_pinyin_initials LIKE '%' || :likeQuery || '%' ESCAPE '\'
        ORDER BY title COLLATE NOCASE ASC
        LIMIT :limit OFFSET :offset
        """
    )
    suspend fun searchLike(likeQuery: String, limit: Int, offset: Int): List<TrackEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(track: TrackEntity)

    @Query("DELETE FROM tracks WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<String>)

    @Query("DELETE FROM tracks")
    suspend fun deleteAll()

    @Query("SELECT embedded_lyrics_text FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getEmbeddedLyrics(trackId: String): String?

    @Query("SELECT local_lyrics_uri FROM tracks WHERE id = :trackId LIMIT 1")
    suspend fun getLocalLyricsUri(trackId: String): String?

    @Transaction
    suspend fun replaceAndPrune(tracks: List<TrackEntity>, activeIds: Set<String>) {
        if (tracks.isNotEmpty()) {
            tracks.chunked(200).forEach { upsertAll(it) }
        }
        val existingIds = getAllIds()
        val stale = existingIds.filter { it !in activeIds }
        stale.chunked(500).forEach { deleteByIds(it) }
    }
}

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders ORDER BY folder_path COLLATE NOCASE ASC")
    suspend fun getAll(): List<FolderEntity>

    @Query("SELECT folder_path FROM folders")
    suspend fun getAllPaths(): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(folders: List<FolderEntity>)

    @Query("DELETE FROM folders WHERE folder_path NOT IN (:activePaths)")
    suspend fun deleteNotIn(activePaths: List<String>)

    @Query("DELETE FROM folders WHERE folder_path IN (:paths)")
    suspend fun deleteByPaths(paths: List<String>)

    @Query("DELETE FROM folders")
    suspend fun deleteAll()
}

@Dao
interface PlayStatsDao {
    @Query("SELECT * FROM play_stats WHERE track_id = :trackId LIMIT 1")
    suspend fun get(trackId: String): PlayStatsEntity?

    @Query("SELECT * FROM play_stats")
    suspend fun getAll(): List<PlayStatsEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(stats: PlayStatsEntity)

    @Query("SELECT * FROM play_stats WHERE last_played_at_ms IS NOT NULL ORDER BY last_played_at_ms DESC LIMIT :limit")
    suspend fun getRecentlyPlayed(limit: Int): List<PlayStatsEntity>

    @Query("SELECT * FROM play_stats WHERE play_count > 0 ORDER BY play_count DESC, last_played_at_ms DESC LIMIT :limit")
    suspend fun getMostPlayed(limit: Int): List<PlayStatsEntity>

    @Query("SELECT * FROM play_stats WHERE rating_half_stars >= :minHalfStars ORDER BY rating_half_stars DESC, play_count DESC LIMIT :limit")
    suspend fun getTopRated(minHalfStars: Int, limit: Int): List<PlayStatsEntity>

    @Query("DELETE FROM play_stats")
    suspend fun deleteAll()
}

@Dao
interface ReplayGainCacheDao {
    @Query("SELECT * FROM replay_gain_cache WHERE cache_key = :cacheKey LIMIT 1")
    suspend fun getByKey(cacheKey: String): ReplayGainCacheEntity?

    @Query("SELECT * FROM replay_gain_cache WHERE source_key = :sourceKey LIMIT 1")
    suspend fun getBySourceKey(sourceKey: String): ReplayGainCacheEntity?

    @Query("SELECT * FROM replay_gain_cache")
    suspend fun getAll(): List<ReplayGainCacheEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: ReplayGainCacheEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entries: List<ReplayGainCacheEntity>)

    @Query("DELETE FROM replay_gain_cache WHERE cache_key = :cacheKey")
    suspend fun deleteByKey(cacheKey: String)

    @Query("DELETE FROM replay_gain_cache")
    suspend fun deleteAll()
}
