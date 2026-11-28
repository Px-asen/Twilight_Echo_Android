package com.twilightecho.android.adapters.db

import com.twilightecho.android.coreclient.CollectionSort
import com.twilightecho.android.coreclient.CollectionSortField
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.coreclient.CueRange
import com.twilightecho.android.coreclient.SacdTrackSource
import com.twilightecho.android.coreclient.CueSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
import kotlin.math.roundToInt

data class LocalAlbumSummary(
    val key: String,
    val title: String,
    val albumArtist: String,
    val year: String? = null,
    val cover: String? = null,
    val trackCount: Int,
    val totalDurationSec: Double,
    val trackIds: List<String>
)

data class LocalArtistSummary(
    val name: String,
    val albumCount: Int,
    val trackCount: Int,
    val cover: String? = null,
    val trackIds: List<String>
)

data class LocalGenreSummary(
    val genre: String,
    val trackCount: Int,
    val cover: String? = null,
    val trackIds: List<String>
)

data class LocalFolderSummary(
    val folderPath: String,
    val displayName: String,
    val trackCount: Int,
    val cover: String? = null,
    val trackIds: List<String>
)

data class LocalFolderTreeNode(
    val path: String,
    val name: String,
    val directTracks: List<CoreTrackView>,
    val children: List<LocalFolderTreeNode>,
    val totalTrackCount: Int
)

data class TrackPlayStats(
    val trackId: String,
    val playCount: Int,
    val lastPlayedAtMs: Long?,
    val skipCount: Int,
    val ratingHalfStars: Int
) {
    val ratingStars: Double get() = ratingHalfStars / 2.0
}

data class LocalSmartGroups(
    val recentlyPlayed: List<CoreTrackView> = emptyList(),
    val mostPlayed: List<CoreTrackView> = emptyList(),
    val topRated: List<CoreTrackView> = emptyList()
)

data class TrackFingerprint(
    val sourceKey: String,
    val fileSize: Long?,
    val lastModifiedMs: Long?,
    val tracks: List<CoreTrackView>
)

/**
 * Room + FTS4 + TinyPinyin repository for Android's local music library index, play statistics,
 * ReplayGain loudness cache, and tag/cover edit notifications.
 */
class LocalLibraryRepository(
    private val database: TwilightLocalDatabase
) {
    private val trackDao = database.trackDao()
    private val folderDao = database.folderDao()
    private val playStatsDao = database.playStatsDao()
    private val replayGainDao = database.replayGainCacheDao()

    private val mutableEditedTrackIds = MutableSharedFlow<Set<String>>(extraBufferCapacity = 32)
    val editedTrackIds: SharedFlow<Set<String>> = mutableEditedTrackIds.asSharedFlow()

    private val mutableArtworkVersion = MutableStateFlow(0L)
    val artworkVersion: StateFlow<Long> = mutableArtworkVersion.asStateFlow()

    suspend fun notifyTracksEdited(trackIds: Set<String>, artworkChanged: Boolean = false) {
        if (artworkChanged) {
            mutableArtworkVersion.value = mutableArtworkVersion.value + 1L
        }
        if (trackIds.isNotEmpty()) {
            mutableEditedTrackIds.emit(trackIds)
        }
    }

    suspend fun getTrackCount(): Int = withContext(Dispatchers.IO) {
        trackDao.count()
    }

    private suspend fun loadReplayGainMaps(): Pair<Map<String, ReplayGainCacheEntity>, Map<String, ReplayGainCacheEntity>> {
        val allRg = replayGainDao.getAll()
        return allRg.associateBy { it.cacheKey } to allRg.associateBy { it.sourceKey }
    }

    suspend fun getTrackFingerprints(): Map<String, TrackFingerprint> = withContext(Dispatchers.IO) {
        val (rgByCacheKey, rgBySourceKey) = loadReplayGainMaps()
        val entities = trackDao.getAll()
        entities.groupBy { it.sourceKey }.mapValues { (sourceKey, group) ->
            val first = group.first()
            TrackFingerprint(
                sourceKey = sourceKey,
                fileSize = first.size,
                lastModifiedMs = first.lastModifiedMs,
                tracks = group.map { it.toCoreTrackView(rgByCacheKey[it.id] ?: rgBySourceKey[it.sourceKey]) }
            )
        }
    }

    suspend fun syncScanResults(
        tracks: List<CoreTrackView>,
        activeIds: Set<String> = tracks.mapTo(HashSet()) { it.id },
        folders: List<FolderEntity> = emptyList(),
        sourceKeyForTrack: (CoreTrackView) -> String = ::defaultSourceKeyForTrack,
        lastModifiedForTrack: (CoreTrackView) -> Long? = { it.addedAt }
    ) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        val entities = tracks.map { track ->
            val sourceKey = sourceKeyForTrack(track)
            track.toEntity(
                sourceKey = sourceKey,
                lastModifiedMs = lastModifiedForTrack(track),
                updatedAtMs = now
            )
        }
        trackDao.replaceAndPrune(entities, activeIds)

        val folderEntities = if (folders.isNotEmpty()) {
            folders
        } else {
            entities
                .filter { !it.folderPath.isNullOrBlank() }
                .groupBy { it.folderPath!! }
                .map { (path, group) ->
                    FolderEntity(
                        folderPath = path,
                        displayName = path.substringAfterLast('/'),
                        authority = group.firstOrNull()?.authority,
                        trackCount = group.size,
                        lastScannedAtMs = now
                    )
                }
        }
        if (folderEntities.isEmpty()) {
            folderDao.deleteAll()
        } else {
            folderEntities.chunked(200).forEach { folderDao.upsertAll(it) }
            val activePathSet = folderEntities.mapTo(HashSet()) { it.folderPath }
            val existingPaths = folderDao.getAllPaths()
            val stalePaths = existingPaths.filter { it !in activePathSet }
            stalePaths.chunked(500).forEach { folderDao.deleteByPaths(it) }
        }
    }

    suspend fun upsertTracks(
        tracks: List<CoreTrackView>,
        sourceKeyForTrack: (CoreTrackView) -> String = ::defaultSourceKeyForTrack,
        lastModifiedForTrack: (CoreTrackView) -> Long? = { it.addedAt }
    ) = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext
        val now = System.currentTimeMillis()
        val entities = tracks.map { track ->
            track.toEntity(
                sourceKey = sourceKeyForTrack(track),
                lastModifiedMs = lastModifiedForTrack(track),
                updatedAtMs = now
            )
        }
        entities.chunked(200).forEach { trackDao.upsertAll(it) }
    }

    suspend fun upsertTrack(
        track: CoreTrackView,
        sourceKey: String = defaultSourceKeyForTrack(track),
        lastModifiedMs: Long? = track.addedAt
    ) = withContext(Dispatchers.IO) {
        trackDao.upsert(
            track.toEntity(
                sourceKey = sourceKey,
                lastModifiedMs = lastModifiedMs,
                updatedAtMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun pruneMissingIds(activeIds: Set<String>) = withContext(Dispatchers.IO) {
        val existingIds = trackDao.getAllIds()
        val stale = existingIds.filter { it !in activeIds }
        stale.chunked(500).forEach { trackDao.deleteByIds(it) }
    }

    suspend fun getAllTracks(sort: CollectionSort = CollectionSort()): List<CoreTrackView> = withContext(Dispatchers.IO) {
        val (rgByCacheKey, rgBySourceKey) = loadReplayGainMaps()
        val raw = trackDao.getAll().map { it.toCoreTrackView(rgByCacheKey[it.id] ?: rgBySourceKey[it.sourceKey]) }
        sortTracks(raw, sort)
    }

    suspend fun getTrackById(trackId: String): CoreTrackView? = withContext(Dispatchers.IO) {
        val entity = trackDao.getById(trackId) ?: return@withContext null
        val rg = replayGainDao.getByKey(entity.id) ?: replayGainDao.getBySourceKey(entity.sourceKey)
        entity.toCoreTrackView(rg)
    }

    suspend fun getTracksByIds(ids: List<String>): List<CoreTrackView> = withContext(Dispatchers.IO) {
        if (ids.isEmpty()) return@withContext emptyList()
        val (rgByCacheKey, rgBySourceKey) = loadReplayGainMaps()
        val loaded = ids.distinct().chunked(500).flatMap { chunk -> trackDao.getByIds(chunk) }
        val byId = loaded.associate { it.id to it.toCoreTrackView(rgByCacheKey[it.id] ?: rgBySourceKey[it.sourceKey]) }
        ids.mapNotNull { byId[it] }
    }

    suspend fun getTracksBySource(source: String): List<CoreTrackView> = withContext(Dispatchers.IO) {
        val (rgByCacheKey, rgBySourceKey) = loadReplayGainMaps()
        trackDao.getBySource(source).map { it.toCoreTrackView(rgByCacheKey[it.id] ?: rgBySourceKey[it.sourceKey]) }
    }

    suspend fun getTracksBySourceKey(sourceKey: String): List<CoreTrackView> = withContext(Dispatchers.IO) {
        val (rgByCacheKey, rgBySourceKey) = loadReplayGainMaps()
        trackDao.getBySourceKey(sourceKey).map { it.toCoreTrackView(rgByCacheKey[it.id] ?: rgBySourceKey[it.sourceKey]) }
    }

    suspend fun getRecentlyAdded(limit: Int = 100): List<CoreTrackView> = withContext(Dispatchers.IO) {
        val (rgByCacheKey, rgBySourceKey) = loadReplayGainMaps()
        val rows = trackDao.getRecentlyAdded(limit).ifEmpty { trackDao.getRecentlyAddedFallback(limit) }
        rows.map { it.toCoreTrackView(rgByCacheKey[it.id] ?: rgBySourceKey[it.sourceKey]) }
    }

    suspend fun getAlbums(): List<LocalAlbumSummary> = withContext(Dispatchers.IO) {
        val tracks = getAllTracks()
        tracks.groupBy { localAlbumKey(it) }
            .map { (key, group) ->
                val sorted = group.sortedWith(
                    compareBy<CoreTrackView>({ it.discNumber ?: 1 }, { it.trackNumber ?: Int.MAX_VALUE }, { it.title.lowercase(Locale.ROOT) })
                )
                val rep = sorted.first()
                LocalAlbumSummary(
                    key = key,
                    title = rep.album.ifBlank { "未知专辑" },
                    albumArtist = effectiveAlbumArtist(sorted),
                    year = sorted.firstNotNullOfOrNull { it.releaseDate?.takeIf(String::isNotBlank) },
                    cover = sorted.firstNotNullOfOrNull { it.cover },
                    trackCount = sorted.size,
                    totalDurationSec = sorted.sumOf { it.duration.coerceAtLeast(0.0) },
                    trackIds = sorted.map { it.id }
                )
            }
            .sortedBy { it.title.lowercase(Locale.ROOT) }
    }

    suspend fun getArtists(): List<LocalArtistSummary> = withContext(Dispatchers.IO) {
        val tracks = getAllTracks()
        val byArtist = linkedMapOf<String, MutableList<CoreTrackView>>()
        for (track in tracks) {
            val names = track.artists.filter { it.isNotBlank() }.ifEmpty {
                listOf(track.artist.ifBlank { "Unknown Artist" })
            }
            for (name in names.distinct()) {
                byArtist.getOrPut(name) { mutableListOf() } += track
            }
        }
        byArtist.map { (name, group) ->
            val albums = group.map { localAlbumKey(it) }.distinct().size
            LocalArtistSummary(
                name = name,
                albumCount = albums,
                trackCount = group.size,
                cover = group.firstNotNullOfOrNull { it.cover },
                trackIds = group.map { it.id }
            )
        }.sortedBy { it.name.lowercase(Locale.ROOT) }
    }

    suspend fun getGenres(): List<LocalGenreSummary> = withContext(Dispatchers.IO) {
        val tracks = getAllTracks()
        tracks.groupBy { it.genre?.trim()?.takeIf(String::isNotEmpty) ?: "未知流派" }
            .map { (genre, group) ->
                LocalGenreSummary(
                    genre = genre,
                    trackCount = group.size,
                    cover = group.firstNotNullOfOrNull { it.cover },
                    trackIds = group.map { it.id }
                )
            }
            .sortedBy { it.genre.lowercase(Locale.ROOT) }
    }

    suspend fun getFoldersFlat(): List<LocalFolderSummary> = withContext(Dispatchers.IO) {
        val tracks = getAllTracks()
        tracks.groupBy { folderPathOf(it) }
            .filterKeys { it.isNotBlank() }
            .map { (folderPath, group) ->
                val sorted = group.sortedWith(
                    compareBy<CoreTrackView>({ it.discNumber ?: 1 }, { it.trackNumber ?: Int.MAX_VALUE }, { it.title.lowercase(Locale.ROOT) })
                )
                LocalFolderSummary(
                    folderPath = folderPath,
                    displayName = folderPath.substringAfterLast('/'),
                    trackCount = sorted.size,
                    cover = sorted.firstNotNullOfOrNull { it.cover },
                    trackIds = sorted.map { it.id }
                )
            }
            .sortedBy { it.folderPath.lowercase(Locale.ROOT) }
    }

    suspend fun getFolderTree(): List<LocalFolderTreeNode> = withContext(Dispatchers.IO) {
        val tracks = getAllTracks()
        buildFolderTree(tracks)
    }

    suspend fun getTracksInFolder(folderPath: String, includeSubfolders: Boolean = false): List<CoreTrackView> =
        withContext(Dispatchers.IO) {
            val normalized = folderPath.trim('/')
            val (rgByCacheKey, rgBySourceKey) = loadReplayGainMaps()
            val rows = if (includeSubfolders) {
                trackDao.getByFolderTree(normalized, "$normalized/")
            } else {
                trackDao.getByExactFolder(normalized)
            }
            rows.map { it.toCoreTrackView(rgByCacheKey[it.id] ?: rgBySourceKey[it.sourceKey]) }
        }

    suspend fun searchTracks(query: String, limit: Int = 200, offset: Int = 0): List<CoreTrackView> =
        withContext(Dispatchers.IO) {
            val trimmed = query.trim()
            if (trimmed.isEmpty() || limit <= 0) return@withContext emptyList()
            val safeOffset = offset.coerceAtLeast(0)
            val windowNeeded = safeOffset + limit
            val (rgByCacheKey, rgBySourceKey) = loadReplayGainMaps()
            val resultById = linkedMapOf<String, CoreTrackView>()

            val ftsMatch = PinyinSearchHelper.buildFtsMatchQuery(trimmed)
            if (ftsMatch != null) {
                runCatching {
                    trackDao.searchFts(ftsMatch, windowNeeded, 0)
                }.getOrDefault(emptyList()).forEach { entity ->
                    resultById.putIfAbsent(
                        entity.id,
                        entity.toCoreTrackView(rgByCacheKey[entity.id] ?: rgBySourceKey[entity.sourceKey])
                    )
                }
            }

            if (resultById.size < windowNeeded) {
                val escapedLike = escapeLike(trimmed.lowercase(Locale.ROOT))
                trackDao.searchLike(escapedLike, windowNeeded, 0).forEach { entity ->
                    resultById.putIfAbsent(
                        entity.id,
                        entity.toCoreTrackView(rgByCacheKey[entity.id] ?: rgBySourceKey[entity.sourceKey])
                    )
                }
            }

            // Fallback in-memory Pinyin verification for edge cases (e.g., compact initials across punctuation)
            if (resultById.size < windowNeeded) {
                val all = trackDao.getAll()
                for (entity in all) {
                    if (entity.id in resultById) continue
                    val view = entity.toCoreTrackView(rgByCacheKey[entity.id] ?: rgBySourceKey[entity.sourceKey])
                    if (PinyinSearchHelper.matchesQuery(view, trimmed)) {
                        resultById[entity.id] = view
                        if (resultById.size >= windowNeeded) break
                    }
                }
            }

            resultById.values.drop(safeOffset).take(limit)
        }

    suspend fun recordPlay(trackId: String, playedAtMs: Long = System.currentTimeMillis()): TrackPlayStats =
        withContext(Dispatchers.IO) {
            val current = playStatsDao.get(trackId)
            val updated = PlayStatsEntity(
                trackId = trackId,
                playCount = (current?.playCount ?: 0) + 1,
                lastPlayedAtMs = playedAtMs,
                skipCount = current?.skipCount ?: 0,
                ratingHalfStars = current?.ratingHalfStars ?: 0,
                updatedAtMs = playedAtMs
            )
            playStatsDao.upsert(updated)
            updated.toDomain()
        }

    suspend fun recordSkip(trackId: String, nowMs: Long = System.currentTimeMillis()): TrackPlayStats =
        withContext(Dispatchers.IO) {
            val current = playStatsDao.get(trackId)
            val updated = PlayStatsEntity(
                trackId = trackId,
                playCount = current?.playCount ?: 0,
                lastPlayedAtMs = current?.lastPlayedAtMs,
                skipCount = (current?.skipCount ?: 0) + 1,
                ratingHalfStars = current?.ratingHalfStars ?: 0,
                updatedAtMs = nowMs
            )
            playStatsDao.upsert(updated)
            updated.toDomain()
        }

    suspend fun setTrackRating(trackId: String, ratingStars: Double): TrackPlayStats {
        val halfStars = if (ratingStars <= 0.0) 0 else (ratingStars * 2.0).roundToInt().coerceIn(1, 10)
        return setTrackRatingHalfStars(trackId, halfStars)
    }

    suspend fun setTrackRatingHalfStars(
        trackId: String,
        halfStars: Int,
        nowMs: Long = System.currentTimeMillis()
    ): TrackPlayStats = withContext(Dispatchers.IO) {
        val clamped = halfStars.coerceIn(0, 10)
        val current = playStatsDao.get(trackId)
        val updated = PlayStatsEntity(
            trackId = trackId,
            playCount = current?.playCount ?: 0,
            lastPlayedAtMs = current?.lastPlayedAtMs,
            skipCount = current?.skipCount ?: 0,
            ratingHalfStars = clamped,
            updatedAtMs = nowMs
        )
        playStatsDao.upsert(updated)
        updated.toDomain()
    }

    suspend fun getPlayStats(trackId: String): TrackPlayStats? = withContext(Dispatchers.IO) {
        playStatsDao.get(trackId)?.toDomain()
    }

    suspend fun getAllPlayStats(): Map<String, TrackPlayStats> = withContext(Dispatchers.IO) {
        playStatsDao.getAll().associate { it.trackId to it.toDomain() }
    }

    suspend fun getRecentlyPlayed(limit: Int = 50): List<CoreTrackView> = withContext(Dispatchers.IO) {
        val stats = playStatsDao.getRecentlyPlayed(limit)
        getTracksByIds(stats.map { it.trackId })
    }

    suspend fun getMostPlayed(limit: Int = 50): List<CoreTrackView> = withContext(Dispatchers.IO) {
        val stats = playStatsDao.getMostPlayed(limit)
        getTracksByIds(stats.map { it.trackId })
    }

    suspend fun getTopRated(minRatingStars: Double = 4.0, limit: Int = 50): List<CoreTrackView> =
        withContext(Dispatchers.IO) {
            val minHalfStars = (minRatingStars * 2.0).roundToInt().coerceIn(1, 10)
            val stats = playStatsDao.getTopRated(minHalfStars, limit)
            getTracksByIds(stats.map { it.trackId })
        }

    suspend fun getSmartGroups(limit: Int = 50): LocalSmartGroups = LocalSmartGroups(
        recentlyPlayed = getRecentlyPlayed(limit),
        mostPlayed = getMostPlayed(limit),
        topRated = getTopRated(minRatingStars = 4.0, limit = limit)
    )

    suspend fun getCachedReplayGain(
        sourceKey: String,
        fileSize: Long? = null,
        lastModifiedMs: Long? = null
    ): ReplayGainCacheEntity? = withContext(Dispatchers.IO) {
        val entry = replayGainDao.getByKey(sourceKey) ?: replayGainDao.getBySourceKey(sourceKey) ?: return@withContext null
        if (fileSize != null && entry.fileSize != null && entry.fileSize != fileSize) return@withContext null
        if (lastModifiedMs != null && entry.lastModifiedMs != null && entry.lastModifiedMs != lastModifiedMs) return@withContext null
        entry
    }

    suspend fun saveReplayGain(entry: ReplayGainCacheEntity) = withContext(Dispatchers.IO) {
        replayGainDao.upsert(entry)
        val bySource = trackDao.getBySourceKey(entry.sourceKey)
        val byId = trackDao.getById(entry.cacheKey)?.let(::listOf).orEmpty()
        val matching = (bySource + byId).distinctBy { it.id }
        if (matching.isNotEmpty()) {
            val updated = matching.map { entity ->
                entity.copy(
                    replayGainTrackGainDb = entry.replayGainTrackGainDb ?: entity.replayGainTrackGainDb,
                    replayGainAlbumGainDb = entry.replayGainAlbumGainDb ?: entity.replayGainAlbumGainDb,
                    r128TrackGainDb = entry.r128TrackGainDb ?: entity.r128TrackGainDb,
                    r128AlbumGainDb = entry.r128AlbumGainDb ?: entity.r128AlbumGainDb,
                    measuredIntegratedLufs = entry.measuredIntegratedLufs ?: entity.measuredIntegratedLufs,
                    measuredTruePeakDb = entry.measuredTruePeakDb ?: entity.measuredTruePeakDb,
                    updatedAtMs = System.currentTimeMillis()
                )
            }
            trackDao.upsertAll(updated)
        }
    }

    suspend fun saveReplayGainBatch(entries: List<ReplayGainCacheEntity>) = withContext(Dispatchers.IO) {
        if (entries.isEmpty()) return@withContext
        replayGainDao.upsertAll(entries)
        for (entry in entries) {
            val bySource = trackDao.getBySourceKey(entry.sourceKey)
            val byId = trackDao.getById(entry.cacheKey)?.let(::listOf).orEmpty()
            val matching = (bySource + byId).distinctBy { it.id }
            if (matching.isNotEmpty()) {
                val updated = matching.map { entity ->
                    entity.copy(
                        replayGainTrackGainDb = entry.replayGainTrackGainDb ?: entity.replayGainTrackGainDb,
                        replayGainAlbumGainDb = entry.replayGainAlbumGainDb ?: entity.replayGainAlbumGainDb,
                        r128TrackGainDb = entry.r128TrackGainDb ?: entity.r128TrackGainDb,
                        r128AlbumGainDb = entry.r128AlbumGainDb ?: entity.r128AlbumGainDb,
                        measuredIntegratedLufs = entry.measuredIntegratedLufs ?: entity.measuredIntegratedLufs,
                        measuredTruePeakDb = entry.measuredTruePeakDb ?: entity.measuredTruePeakDb,
                        updatedAtMs = System.currentTimeMillis()
                    )
                }
                trackDao.upsertAll(updated)
            }
        }
    }

    suspend fun applyReplayGainToTrack(track: CoreTrackView): CoreTrackView = withContext(Dispatchers.IO) {
        val sourceKey = defaultSourceKeyForTrack(track)
        val cached = replayGainDao.getByKey(track.id)
            ?: replayGainDao.getBySourceKey(sourceKey)
            ?: return@withContext track
        mergeReplayGain(track, cached)
    }

    suspend fun getEmbeddedLyrics(trackId: String): String? = withContext(Dispatchers.IO) {
        trackDao.getEmbeddedLyrics(trackId)?.takeIf { it.isNotBlank() }
    }

    suspend fun getLocalLyricsUri(trackId: String): String? = withContext(Dispatchers.IO) {
        trackDao.getLocalLyricsUri(trackId)?.takeIf { it.isNotBlank() }
    }

    suspend fun clearAll(includePlayStats: Boolean = false) = withContext(Dispatchers.IO) {
        trackDao.deleteAll()
        folderDao.deleteAll()
        replayGainDao.deleteAll()
        if (includePlayStats) {
            playStatsDao.deleteAll()
        }
    }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        fun defaultSourceKeyForTrack(track: CoreTrackView): String {
            val raw = track.source ?: track.id
            val sacd = SacdTrackSource.decode(raw)?.source ?: raw
            val baseSource = CueSource.audio(sacd)
            return baseSource
        }

        fun mergeReplayGain(track: CoreTrackView, cached: ReplayGainCacheEntity?): CoreTrackView {
            if (cached == null) return track
            return track.copy(
                replayGainTrackGainDb = track.replayGainTrackGainDb ?: cached.replayGainTrackGainDb,
                replayGainAlbumGainDb = track.replayGainAlbumGainDb ?: cached.replayGainAlbumGainDb,
                r128TrackGainDb = track.r128TrackGainDb ?: cached.r128TrackGainDb,
                r128AlbumGainDb = track.r128AlbumGainDb ?: cached.r128AlbumGainDb,
                measuredIntegratedLufs = track.measuredIntegratedLufs ?: cached.measuredIntegratedLufs,
                measuredTruePeakDb = track.measuredTruePeakDb ?: cached.measuredTruePeakDb
            )
        }

        fun buildFolderTree(tracks: List<CoreTrackView>): List<LocalFolderTreeNode> {
            class MutableNode(val path: String, val name: String) {
                val directTracks = mutableListOf<CoreTrackView>()
                val children = linkedMapOf<String, MutableNode>()
                fun freeze(): LocalFolderTreeNode {
                    val frozenChildren = children.values
                        .sortedBy { it.name.lowercase(Locale.ROOT) }
                        .map { it.freeze() }
                    val sortedDirect = directTracks.sortedWith(
                        compareBy<CoreTrackView>({ it.discNumber ?: 1 }, { it.trackNumber ?: Int.MAX_VALUE }, { it.title.lowercase(Locale.ROOT) })
                    )
                    val total = sortedDirect.size + frozenChildren.sumOf { it.totalTrackCount }
                    return LocalFolderTreeNode(
                        path = path,
                        name = name,
                        directTracks = sortedDirect,
                        children = frozenChildren,
                        totalTrackCount = total
                    )
                }
            }

            val rootChildren = linkedMapOf<String, MutableNode>()
            for (track in tracks) {
                val folderPath = folderPathOf(track).trim('/')
                if (folderPath.isEmpty()) continue
                val segments = folderPath.split('/').filter { it.isNotEmpty() }
                if (segments.isEmpty()) continue
                var currentMap = rootChildren
                var currentNode: MutableNode? = null
                val pathBuilder = StringBuilder()
                for (segment in segments) {
                    if (pathBuilder.isNotEmpty()) pathBuilder.append('/')
                    pathBuilder.append(segment)
                    val path = pathBuilder.toString()
                    currentNode = currentMap.getOrPut(segment) { MutableNode(path, segment) }
                    currentMap = currentNode.children
                }
                currentNode?.directTracks?.add(track)
            }
            return rootChildren.values
                .sortedBy { it.name.lowercase(Locale.ROOT) }
                .map { it.freeze() }
        }

        fun folderPathOf(track: CoreTrackView): String {
            val rel = track.relativePath?.replace('\\', '/')?.trim('/')
            if (!rel.isNullOrEmpty()) {
                return if ('/' in rel) rel.substringBeforeLast('/') else ""
            }
            return track.album.takeIf { it.isNotBlank() }.orEmpty()
        }

        private fun localAlbumKey(track: CoreTrackView): String {
            val album = track.album.trim().lowercase(Locale.ROOT)
            val artist = (track.albumArtist?.takeIf { it.isNotBlank() } ?: track.artist).trim().lowercase(Locale.ROOT)
            return "$album|$artist"
        }

        private fun effectiveAlbumArtist(tracks: List<CoreTrackView>): String {
            val explicit = tracks.firstNotNullOfOrNull { it.albumArtist?.takeIf(String::isNotBlank) }
            if (explicit != null) return explicit
            val artists = tracks.map { it.artist.trim() }.filter { it.isNotEmpty() }.distinct()
            return if (artists.size == 1) artists.single() else "Various Artists"
        }

        private fun sortTracks(tracks: List<CoreTrackView>, sort: CollectionSort): List<CoreTrackView> {
            val comparator = when (sort.field) {
                CollectionSortField.ORIGINAL -> null
                CollectionSortField.TITLE -> compareBy<CoreTrackView> { it.title.lowercase(Locale.ROOT) }
                CollectionSortField.ARTIST -> compareBy<CoreTrackView>(
                    { it.artist.lowercase(Locale.ROOT) },
                    { it.album.lowercase(Locale.ROOT) },
                    { it.discNumber ?: 1 },
                    { it.trackNumber ?: Int.MAX_VALUE }
                )
                CollectionSortField.ALBUM -> compareBy<CoreTrackView>(
                    { it.album.lowercase(Locale.ROOT) },
                    { it.discNumber ?: 1 },
                    { it.trackNumber ?: Int.MAX_VALUE },
                    { it.title.lowercase(Locale.ROOT) }
                )
                CollectionSortField.YEAR -> compareBy<CoreTrackView>(
                    { it.releaseDate ?: "" },
                    { it.album.lowercase(Locale.ROOT) },
                    { it.trackNumber ?: Int.MAX_VALUE }
                )
                CollectionSortField.ADDED_AT -> compareBy<CoreTrackView> { it.addedAt ?: 0L }
                CollectionSortField.TRACK_NUMBER -> compareBy<CoreTrackView>(
                    { it.discNumber ?: 1 },
                    { it.trackNumber ?: Int.MAX_VALUE },
                    { it.title.lowercase(Locale.ROOT) }
                )
            } ?: return if (sort.descending) tracks.reversed() else tracks
            val effective = if (sort.descending) comparator.reversed() else comparator
            return tracks.sortedWith(effective)
        }

        private fun escapeLike(value: String): String =
            value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_")

        fun CoreTrackView.toEntity(
            sourceKey: String = defaultSourceKeyForTrack(this),
            lastModifiedMs: Long? = addedAt,
            updatedAtMs: Long = System.currentTimeMillis()
        ): TrackEntity {
            val titleTokens = PinyinSearchHelper.toPinyinTokens(title)
            val artistJoined = (artists.filter { it.isNotBlank() }.ifEmpty { listOf(artist) }).joinToString(" ")
            val artistTokens = PinyinSearchHelper.toPinyinTokens(listOfNotNull(artistJoined, albumArtist).joinToString(" "))
            val albumTokens = PinyinSearchHelper.toPinyinTokens(album)
            val normalizedRelPath = relativePath?.replace('\\', '/')?.trim('/')
            val folderPath = normalizedRelPath?.let { if ('/' in it) it.substringBeforeLast('/') else "" }
            return TrackEntity(
                id = id,
                sourceKey = sourceKey,
                source = source,
                title = title,
                artist = artist,
                artistsJson = json.encodeToString(artists),
                album = album,
                albumId = albumId,
                albumArtist = albumArtist,
                cover = cover,
                unavailableReason = unavailableReason,
                duration = duration,
                size = size,
                format = format,
                sampleRate = sampleRate,
                bitrate = bitrate,
                bitDepth = bitDepth,
                discNumber = discNumber,
                trackNumber = trackNumber,
                releaseDate = releaseDate,
                genre = genre,
                addedAt = addedAt,
                lastModifiedMs = lastModifiedMs,
                bpm = bpm,
                isrc = isrc,
                cueStartSec = cueRange?.startSeconds,
                cueEndSec = cueRange?.endSeconds,
                cueVirtualPregapSec = cueRange?.virtualPregapSeconds,
                cueSourcePregapSec = cueRange?.sourcePregapSeconds,
                relativePath = normalizedRelPath,
                folderPath = folderPath,
                hasEmbeddedLyrics = hasEmbeddedLyrics || !embeddedLyricsText.isNullOrBlank(),
                localLyricsUri = localLyricsUri,
                embeddedLyricsText = embeddedLyricsText,
                replayGainTrackGainDb = replayGainTrackGainDb,
                replayGainAlbumGainDb = replayGainAlbumGainDb,
                r128TrackGainDb = r128TrackGainDb,
                r128AlbumGainDb = r128AlbumGainDb,
                measuredIntegratedLufs = measuredIntegratedLufs,
                measuredTruePeakDb = measuredTruePeakDb,
                titlePinyin = titleTokens.combinedFts,
                titlePinyinInitials = titleTokens.initials,
                artistPinyin = artistTokens.combinedFts,
                artistPinyinInitials = artistTokens.initials,
                albumPinyin = albumTokens.combinedFts,
                albumPinyinInitials = albumTokens.initials,
                isCueTrack = cueRange != null || id.startsWith("local:cue:"),
                isSacdTrack = id.startsWith("local:sacd:") || (source?.contains("#twilight-sacd=") == true),
                authority = id.substringAfter('@', "").takeIf { it.isNotEmpty() },
                updatedAtMs = updatedAtMs
            )
        }

        fun TrackEntity.toCoreTrackView(cachedRg: ReplayGainCacheEntity? = null): CoreTrackView {
            val parsedArtists = runCatching { json.decodeFromString<List<String>>(artistsJson) }.getOrDefault(emptyList())
            val cueRange = if (cueStartSec != null && cueEndSec != null) {
                CueRange(
                    startSeconds = cueStartSec,
                    endSeconds = cueEndSec,
                    virtualPregapSeconds = cueVirtualPregapSec ?: 0.0,
                    sourcePregapSeconds = cueSourcePregapSec ?: 0.0
                )
            } else null
            val base = CoreTrackView(
                id = id,
                title = title,
                artist = artist,
                artists = parsedArtists.ifEmpty { if (artist.isNotBlank()) listOf(artist) else emptyList() },
                album = album,
                albumId = albumId,
                source = source,
                cover = cover,
                unavailableReason = unavailableReason,
                duration = duration,
                size = size,
                format = format,
                sampleRate = sampleRate,
                bitrate = bitrate,
                bitDepth = bitDepth,
                discNumber = discNumber,
                trackNumber = trackNumber,
                releaseDate = releaseDate,
                genre = genre,
                albumArtist = albumArtist,
                addedAt = addedAt,
                bpm = bpm,
                isrc = isrc,
                cueRange = cueRange,
                relativePath = relativePath,
                hasEmbeddedLyrics = hasEmbeddedLyrics,
                localLyricsUri = localLyricsUri,
                embeddedLyricsText = embeddedLyricsText,
                replayGainTrackGainDb = replayGainTrackGainDb,
                replayGainAlbumGainDb = replayGainAlbumGainDb,
                r128TrackGainDb = r128TrackGainDb,
                r128AlbumGainDb = r128AlbumGainDb,
                measuredIntegratedLufs = measuredIntegratedLufs,
                measuredTruePeakDb = measuredTruePeakDb
            )
            return mergeReplayGain(base, cachedRg)
        }

        private fun PlayStatsEntity.toDomain() = TrackPlayStats(
            trackId = trackId,
            playCount = playCount,
            lastPlayedAtMs = lastPlayedAtMs,
            skipCount = skipCount,
            ratingHalfStars = ratingHalfStars
        )
    }
}
