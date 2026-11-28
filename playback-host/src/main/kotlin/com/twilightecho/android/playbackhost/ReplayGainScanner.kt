package com.twilightecho.android.playbackhost

import com.twilightecho.android.adapters.db.LocalLibraryRepository
import com.twilightecho.android.adapters.db.ReplayGainCacheEntity
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.coreclient.CueSource
import com.twilightecho.android.coreclient.SacdTrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.util.Locale
import kotlin.coroutines.coroutineContext

@Serializable
data class ReplayGainScanItem(
    val trackId: String,
    val sourceKey: String,
    val integratedLufs: Double,
    val truePeakDb: Double,
    val replayGainTrackGainDb: Double,
    val replayGainAlbumGainDb: Double? = null
)

data class ReplayGainScanProgress(
    val running: Boolean = false,
    val albumMode: Boolean = true,
    val completed: Int = 0,
    val total: Int = 0,
    val currentTitle: String? = null,
    val succeeded: Int = 0,
    val failed: Int = 0,
    val lastError: String? = null
)

/**
 * Background & on-demand ReplayGain / EBU R128 loudness scanner powered by `libebur128`
 * (`NativeAudioEngineAdapter.analyzeLoudness`).
 *
 * Computes ReplayGain 2.0 gain offsets relative to `-18.0 LUFS`, groups album tracks by normalized
 * `(album, albumArtist/artist)` up to 256 segments per `TAE_AnalyzeLoudness` batch, persists results
 * in Room `replay_gain_cache`, and notifies the playback host so `nativeQueueJson` forwards gains.
 */
class ReplayGainScanner(
    private val repository: LocalLibraryRepository,
    private val analyzeLoudness: suspend (source: String, optionsJson: String) -> String,
    private val scope: CoroutineScope,
    private val onUpdated: suspend () -> Unit = {}
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val scanMutex = Mutex()
    private var scanJob: Job? = null

    private val mutableProgress = MutableStateFlow(ReplayGainScanProgress())
    val progress: StateFlow<ReplayGainScanProgress> = mutableProgress.asStateFlow()

    fun startScan(trackIds: List<String>? = null, albumMode: Boolean = true) {
        scanJob?.cancel()
        scanJob = scope.launch(Dispatchers.IO) {
            scanMutex.withLock {
                runScan(trackIds, albumMode)
            }
        }
    }

    fun cancelScan() {
        scanJob?.cancel()
        scanJob = null
        mutableProgress.value = mutableProgress.value.copy(
            running = false,
            currentTitle = null
        )
    }

    suspend fun analyzeTrack(track: CoreTrackView): Result<ReplayGainScanItem> = runCatching {
        val sourceKeyMap = buildSourceKeyMap()
        val sourceKey = sourceKeyMap[track.id] ?: LocalLibraryRepository.defaultSourceKeyForTrack(track)
        val rawSource = rawAudioSource(track)
        require(rawSource.isNotBlank()) { "曲目缺少有效音频路径" }
        val optionsJson = if (track.cueRange != null) {
            buildJsonObject {
                put("startSeconds", JsonPrimitive(track.cueRange!!.startSeconds))
                put("endSeconds", JsonPrimitive(track.cueRange!!.endSeconds))
            }.toString()
        } else {
            "{}"
        }
        val responseJson = analyzeLoudness(rawSource, optionsJson)
        val parsed = parseSingleMeasurement(responseJson)
            ?: throw IllegalStateException(extractError(responseJson) ?: "响度分析失败")

        val trackGainDb = REFERENCE_LUFS - parsed.integratedLufs
        val cacheSourceKey = cacheSourceKeyFor(track, sourceKey)
        val existingAlbumGain = repository.getCachedReplayGain(cacheSourceKey)?.replayGainAlbumGainDb
        val entry = ReplayGainCacheEntity(
            cacheKey = cacheKeyFor(track, sourceKey),
            sourceKey = cacheSourceKey,
            fileSize = track.size,
            lastModifiedMs = track.addedAt,
            replayGainTrackGainDb = trackGainDb,
            replayGainAlbumGainDb = existingAlbumGain,
            measuredIntegratedLufs = parsed.integratedLufs,
            measuredTruePeakDb = parsed.truePeakDb,
            measuredAtMs = System.currentTimeMillis()
        )
        repository.saveReplayGain(entry)
        if (track.cueRange != null) {
            repository.upsertTrack(
                track.copy(
                    replayGainTrackGainDb = trackGainDb,
                    replayGainAlbumGainDb = existingAlbumGain ?: track.replayGainAlbumGainDb,
                    measuredIntegratedLufs = parsed.integratedLufs,
                    measuredTruePeakDb = parsed.truePeakDb
                ),
                sourceKey = sourceKey,
                lastModifiedMs = track.addedAt
            )
        }
        onUpdated()
        ReplayGainScanItem(
            trackId = track.id,
            sourceKey = sourceKey,
            integratedLufs = parsed.integratedLufs,
            truePeakDb = parsed.truePeakDb,
            replayGainTrackGainDb = trackGainDb,
            replayGainAlbumGainDb = existingAlbumGain
        )
    }

    internal suspend fun runScan(trackIds: List<String>? = null, albumMode: Boolean = true) {
        val allTracks = if (trackIds != null) {
            repository.getTracksByIds(trackIds)
        } else {
            repository.getAllTracks()
        }
        if (allTracks.isEmpty()) {
            mutableProgress.value = ReplayGainScanProgress(
                running = false,
                albumMode = albumMode,
                completed = 0,
                total = 0
            )
            return
        }

        val sourceKeyMap = buildSourceKeyMap()
        val total = allTracks.size
        var completed = 0
        var succeeded = 0
        var failed = 0
        var lastError: String? = null
        var anyUpdated = false

        mutableProgress.value = ReplayGainScanProgress(
            running = true,
            albumMode = albumMode,
            completed = 0,
            total = total
        )

        try {
            if (!albumMode) {
                for (track in allTracks) {
                    coroutineContext.ensureActive()
                    mutableProgress.value = mutableProgress.value.copy(
                        currentTitle = track.title
                    )
                    val sourceKey = sourceKeyMap[track.id] ?: LocalLibraryRepository.defaultSourceKeyForTrack(track)
                    val cached = if (trackIds == null) {
                        repository.getCachedReplayGain(cacheSourceKeyFor(track, sourceKey), track.size, track.addedAt)
                    } else null
                    if (cached != null && cached.replayGainTrackGainDb != null && cached.measuredIntegratedLufs != null) {
                        succeeded++
                    } else {
                        val res = analyzeTrackInternal(track, sourceKey, existingAlbumGain = cached?.replayGainAlbumGainDb)
                        if (res.isSuccess) {
                            succeeded++
                            anyUpdated = true
                        } else {
                            failed++
                            lastError = res.exceptionOrNull()?.message
                        }
                    }
                    completed++
                    mutableProgress.value = ReplayGainScanProgress(
                        running = true,
                        albumMode = false,
                        completed = completed,
                        total = total,
                        currentTitle = track.title,
                        succeeded = succeeded,
                        failed = failed,
                        lastError = lastError
                    )
                }
            } else {
                val (albumTracks, standaloneTracks) = allTracks.partition { it.album.isNotBlank() }
                val albumGroups = albumTracks.groupBy { albumGroupKey(it) }

                for ((_, group) in albumGroups) {
                    coroutineContext.ensureActive()
                    for (chunk in group.chunked(MAX_BATCH_SEGMENTS)) {
                        coroutineContext.ensureActive()
                        val firstTrack = chunk.first()
                        mutableProgress.value = mutableProgress.value.copy(
                            currentTitle = firstTrack.album.ifBlank { firstTrack.title }
                        )

                        // Check if every track in this chunk already has valid cached Track + Album ReplayGain
                        val allCached = trackIds == null && chunk.all { t ->
                            val sk = sourceKeyMap[t.id] ?: LocalLibraryRepository.defaultSourceKeyForTrack(t)
                            val cached = repository.getCachedReplayGain(cacheSourceKeyFor(t, sk), t.size, t.addedAt)
                            cached?.replayGainTrackGainDb != null && cached.replayGainAlbumGainDb != null &&
                                cached.measuredIntegratedLufs != null
                        }
                        if (allCached) {
                            succeeded += chunk.size
                            completed += chunk.size
                            mutableProgress.value = mutableProgress.value.copy(
                                completed = completed,
                                succeeded = succeeded
                            )
                            continue
                        }

                        if (chunk.size == 1) {
                            val single = chunk.single()
                            val sk = sourceKeyMap[single.id] ?: LocalLibraryRepository.defaultSourceKeyForTrack(single)
                            val res = analyzeTrackInternal(single, sk, setAlbumGainSameAsTrack = true)
                            if (res.isSuccess) {
                                succeeded++
                                anyUpdated = true
                            } else {
                                failed++
                                lastError = res.exceptionOrNull()?.message
                            }
                            completed++
                        } else {
                            val batchOk = analyzeAlbumChunk(chunk, sourceKeyMap)
                            if (batchOk.isSuccess) {
                                succeeded += chunk.size
                                anyUpdated = true
                                completed += chunk.size
                            } else {
                                // Fall back to per-track measurement if one file in the album fails
                                lastError = batchOk.exceptionOrNull()?.message
                                for (t in chunk) {
                                    coroutineContext.ensureActive()
                                    val sk = sourceKeyMap[t.id] ?: LocalLibraryRepository.defaultSourceKeyForTrack(t)
                                    val res = analyzeTrackInternal(t, sk)
                                    if (res.isSuccess) {
                                        succeeded++
                                        anyUpdated = true
                                    } else {
                                        failed++
                                        lastError = res.exceptionOrNull()?.message
                                    }
                                    completed++
                                    mutableProgress.value = ReplayGainScanProgress(
                                        running = true,
                                        albumMode = true,
                                        completed = completed,
                                        total = total,
                                        currentTitle = t.title,
                                        succeeded = succeeded,
                                        failed = failed,
                                        lastError = lastError
                                    )
                                }
                            }
                        }

                        mutableProgress.value = ReplayGainScanProgress(
                            running = true,
                            albumMode = true,
                            completed = completed,
                            total = total,
                            currentTitle = firstTrack.album.ifBlank { firstTrack.title },
                            succeeded = succeeded,
                            failed = failed,
                            lastError = lastError
                        )
                    }
                }

                for (track in standaloneTracks) {
                    coroutineContext.ensureActive()
                    mutableProgress.value = mutableProgress.value.copy(currentTitle = track.title)
                    val sk = sourceKeyMap[track.id] ?: LocalLibraryRepository.defaultSourceKeyForTrack(track)
                    val cached = if (trackIds == null) {
                        repository.getCachedReplayGain(cacheSourceKeyFor(track, sk), track.size, track.addedAt)
                    } else null
                    if (cached != null && cached.replayGainTrackGainDb != null && cached.measuredIntegratedLufs != null) {
                        succeeded++
                    } else {
                        val res = analyzeTrackInternal(track, sk)
                        if (res.isSuccess) {
                            succeeded++
                            anyUpdated = true
                        } else {
                            failed++
                            lastError = res.exceptionOrNull()?.message
                        }
                    }
                    completed++
                    mutableProgress.value = ReplayGainScanProgress(
                        running = true,
                        albumMode = true,
                        completed = completed,
                        total = total,
                        currentTitle = track.title,
                        succeeded = succeeded,
                        failed = failed,
                        lastError = lastError
                    )
                }
            }

            if (anyUpdated) {
                onUpdated()
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } finally {
            mutableProgress.value = ReplayGainScanProgress(
                running = false,
                albumMode = albumMode,
                completed = completed,
                total = total,
                currentTitle = null,
                succeeded = succeeded,
                failed = failed,
                lastError = lastError
            )
        }
    }

    private suspend fun analyzeTrackInternal(
        track: CoreTrackView,
        sourceKey: String,
        existingAlbumGain: Double? = null,
        setAlbumGainSameAsTrack: Boolean = false
    ): Result<ReplayGainScanItem> = runCatching {
        val rawSource = rawAudioSource(track)
        require(rawSource.isNotBlank()) { "曲目缺少有效音频路径" }
        val optionsJson = if (track.cueRange != null) {
            buildJsonObject {
                put("startSeconds", JsonPrimitive(track.cueRange!!.startSeconds))
                put("endSeconds", JsonPrimitive(track.cueRange!!.endSeconds))
            }.toString()
        } else {
            "{}"
        }
        val responseJson = analyzeLoudness(rawSource, optionsJson)
        val parsed = parseSingleMeasurement(responseJson)
            ?: throw IllegalStateException(extractError(responseJson) ?: "响度分析失败")

        val trackGainDb = REFERENCE_LUFS - parsed.integratedLufs
        val cacheSourceKey = cacheSourceKeyFor(track, sourceKey)
        val albumGainDb = if (setAlbumGainSameAsTrack) {
            trackGainDb
        } else {
            existingAlbumGain ?: repository.getCachedReplayGain(cacheSourceKey)?.replayGainAlbumGainDb
        }
        val now = System.currentTimeMillis()
        val entry = ReplayGainCacheEntity(
            cacheKey = cacheKeyFor(track, sourceKey),
            sourceKey = cacheSourceKey,
            fileSize = track.size,
            lastModifiedMs = track.addedAt,
            replayGainTrackGainDb = trackGainDb,
            replayGainAlbumGainDb = albumGainDb,
            measuredIntegratedLufs = parsed.integratedLufs,
            measuredTruePeakDb = parsed.truePeakDb,
            measuredAtMs = now
        )
        repository.saveReplayGain(entry)
        if (track.cueRange != null) {
            repository.upsertTrack(
                track.copy(
                    replayGainTrackGainDb = trackGainDb,
                    replayGainAlbumGainDb = albumGainDb ?: track.replayGainAlbumGainDb,
                    measuredIntegratedLufs = parsed.integratedLufs,
                    measuredTruePeakDb = parsed.truePeakDb
                ),
                sourceKey = sourceKey,
                lastModifiedMs = track.addedAt
            )
        }
        ReplayGainScanItem(
            trackId = track.id,
            sourceKey = sourceKey,
            integratedLufs = parsed.integratedLufs,
            truePeakDb = parsed.truePeakDb,
            replayGainTrackGainDb = trackGainDb,
            replayGainAlbumGainDb = albumGainDb
        )
    }

    private suspend fun analyzeAlbumChunk(
        chunk: List<CoreTrackView>,
        sourceKeyMap: Map<String, String>
    ): Result<Unit> = runCatching {
        val segments = buildJsonArray {
            for (track in chunk) {
                val rawSource = rawAudioSource(track)
                require(rawSource.isNotBlank()) { "曲目缺少有效音频路径" }
                add(buildJsonObject {
                    put("source", JsonPrimitive(rawSource))
                    track.cueRange?.let { cue ->
                        put("startSeconds", JsonPrimitive(cue.startSeconds))
                        put("endSeconds", JsonPrimitive(cue.endSeconds))
                    }
                })
            }
        }
        val optionsJson = buildJsonObject {
            put("album", JsonPrimitive(true))
            put("segments", segments)
        }.toString()
        val responseJson = analyzeLoudness(rawAudioSource(chunk.first()), optionsJson)
        val root = json.parseToJsonElement(responseJson) as? JsonObject
            ?: throw IllegalStateException("无效的响度分析返回")
        if (root["available"]?.jsonPrimitive?.booleanOrNull == false) {
            throw IllegalStateException(root["error"]?.jsonPrimitive?.contentOrNull ?: "专辑响度分析失败")
        }
        val trackArray = root["tracks"] as? JsonArray
            ?: throw IllegalStateException("缺少专辑单曲响度列表")
        val albumObj = root["album"] as? JsonObject
            ?: throw IllegalStateException("缺少专辑总体响度")
        if (trackArray.size != chunk.size) {
            throw IllegalStateException("专辑响度曲目数量不匹配 (${trackArray.size}/${chunk.size})")
        }
        val albumLufs = albumObj["integratedLufs"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() }
            ?: throw IllegalStateException("专辑 LUFS 无效")
        val albumGainDb = REFERENCE_LUFS - albumLufs
        val now = System.currentTimeMillis()
        val cacheEntries = ArrayList<ReplayGainCacheEntity>(chunk.size)
        val cueUpdates = ArrayList<Pair<CoreTrackView, String>>()

        for (i in chunk.indices) {
            val track = chunk[i]
            val itemObj = trackArray[i] as? JsonObject
                ?: throw IllegalStateException("曲目响度项格式无效")
            val lufs = itemObj["integratedLufs"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() }
                ?: throw IllegalStateException("曲目 LUFS 无效")
            val peak = itemObj["truePeakDb"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: 0.0
            val trackGainDb = REFERENCE_LUFS - lufs
            val sk = sourceKeyMap[track.id] ?: LocalLibraryRepository.defaultSourceKeyForTrack(track)
            val cacheSourceKey = cacheSourceKeyFor(track, sk)
            cacheEntries += ReplayGainCacheEntity(
                cacheKey = cacheKeyFor(track, sk),
                sourceKey = cacheSourceKey,
                fileSize = track.size,
                lastModifiedMs = track.addedAt,
                replayGainTrackGainDb = trackGainDb,
                replayGainAlbumGainDb = albumGainDb,
                measuredIntegratedLufs = lufs,
                measuredTruePeakDb = peak,
                measuredAtMs = now
            )
            if (track.cueRange != null) {
                cueUpdates += track.copy(
                    replayGainTrackGainDb = trackGainDb,
                    replayGainAlbumGainDb = albumGainDb,
                    measuredIntegratedLufs = lufs,
                    measuredTruePeakDb = peak
                ) to sk
            }
        }
        repository.saveReplayGainBatch(cacheEntries)
        for ((cueTrack, sk) in cueUpdates) {
            repository.upsertTrack(cueTrack, sourceKey = sk, lastModifiedMs = cueTrack.addedAt)
        }
    }

    private suspend fun buildSourceKeyMap(): Map<String, String> {
        val fingerprints = repository.getTrackFingerprints()
        val map = HashMap<String, String>()
        for ((sourceKey, fp) in fingerprints) {
            for (t in fp.tracks) {
                map[t.id] = sourceKey
            }
        }
        return map
    }

    private data class LoudnessMeasurement(
        val integratedLufs: Double,
        val truePeakDb: Double
    )

    private fun parseSingleMeasurement(responseJson: String): LoudnessMeasurement? {
        val obj = runCatching { json.parseToJsonElement(responseJson) as? JsonObject }.getOrNull() ?: return null
        if (obj["available"]?.jsonPrimitive?.booleanOrNull == false) return null
        val lufs = obj["integratedLufs"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: return null
        val peak = obj["truePeakDb"]?.jsonPrimitive?.doubleOrNull?.takeIf { it.isFinite() } ?: 0.0
        return LoudnessMeasurement(lufs, peak)
    }

    private fun extractError(responseJson: String): String? =
        runCatching {
            (json.parseToJsonElement(responseJson) as? JsonObject)
                ?.get("error")?.jsonPrimitive?.contentOrNull
        }.getOrNull()

    companion object {
        const val REFERENCE_LUFS = -18.0
        const val MAX_BATCH_SEGMENTS = 256

        fun albumGroupKey(track: CoreTrackView): Pair<String, String> {
            val album = track.album.trim().lowercase(Locale.ROOT)
            val artist = (track.albumArtist?.takeIf { it.isNotBlank() } ?: track.artist).trim().lowercase(Locale.ROOT)
            return album to artist
        }

        internal fun rawAudioSource(track: CoreTrackView): String {
            val raw = track.source ?: track.id
            val sacd = SacdTrackSource.decode(raw)?.source ?: raw
            return CueSource.audio(sacd)
        }

        private fun cacheKeyFor(track: CoreTrackView, sourceKey: String): String =
            if (track.cueRange != null) track.id else sourceKey

        private fun cacheSourceKeyFor(track: CoreTrackView, sourceKey: String): String =
            if (track.cueRange != null) track.id else sourceKey
    }
}
