package com.twilightecho.android.playbackhost

import com.twilightecho.android.adapters.db.LocalLibraryRepository
import com.twilightecho.android.adapters.db.TrackPlayStats
import com.twilightecho.android.coreclient.CoreSnapshot
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.runtimehost.AudioEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Observes local playback snapshots and engine track-end events to maintain Room play stats
 * (`playCount`, `lastPlayedAtMs`, `skipCount`, `ratingHalfStars`) and smart-group StateFlows.
 */
class LocalPlayStatsTracker(
    private val repository: LocalLibraryRepository,
    private val scope: CoroutineScope,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val smartGroupLimit: Int = 50
) {
    private val mutex = Mutex()

    private val mutablePlayStats = MutableStateFlow<Map<String, TrackPlayStats>>(emptyMap())
    val playStats: StateFlow<Map<String, TrackPlayStats>> = mutablePlayStats.asStateFlow()

    private val mutableRecentlyPlayed = MutableStateFlow<List<CoreTrackView>>(emptyList())
    val recentlyPlayedTracks: StateFlow<List<CoreTrackView>> = mutableRecentlyPlayed.asStateFlow()

    private val mutableMostPlayed = MutableStateFlow<List<CoreTrackView>>(emptyList())
    val mostPlayedTracks: StateFlow<List<CoreTrackView>> = mutableMostPlayed.asStateFlow()

    private val mutableTopRated = MutableStateFlow<List<CoreTrackView>>(emptyList())
    val topRatedTracks: StateFlow<List<CoreTrackView>> = mutableTopRated.asStateFlow()

    private data class ActiveTrackSession(
        val occurrenceKey: String,
        val trackId: String,
        val durationSec: Double,
        var queueIndex: Int? = null,
        var accumulatedPlayMs: Long = 0L,
        var maxPositionSec: Double = 0.0,
        var lastTickMs: Long? = null,
        var isPlaying: Boolean = false,
        var playRecorded: Boolean = false,
        var endedNormally: Boolean = false
    )

    private var activeSession: ActiveTrackSession? = null
    private var previousSession: ActiveTrackSession? = null
    @Volatile
    private var latestOccurrenceKey: String? = null

    fun observe(
        snapshots: Flow<CoreSnapshot?>,
        subscribeAudioEvents: ((AudioEvent) -> Unit) -> Any
    ) {
        scope.launch {
            refresh()
        }
        scope.launch {
            snapshots.collect { snapshot ->
                onSnapshot(snapshot)
            }
        }
        subscribeAudioEvents { event ->
            if (event is AudioEvent.TrackEnded && event.reason == "eof") {
                val capturedOccKey = latestOccurrenceKey
                val eventQueueIndex = event.queueIndex
                scope.launch {
                    onTrackEnded(
                        reason = event.reason,
                        expectedOccurrenceKey = capturedOccKey,
                        queueIndex = eventQueueIndex
                    )
                }
            }
        }
    }

    suspend fun refresh() {
        mutex.withLock {
            refreshLocked()
        }
    }

    private suspend fun refreshLocked() {
        val stats = repository.getAllPlayStats()
        val groups = repository.getSmartGroups(limit = smartGroupLimit)
        mutablePlayStats.value = stats
        mutableRecentlyPlayed.value = groups.recentlyPlayed
        mutableMostPlayed.value = groups.mostPlayed
        mutableTopRated.value = groups.topRated
    }

    suspend fun recordPlay(trackId: String): TrackPlayStats = mutex.withLock {
        val updated = repository.recordPlay(trackId, clockMs())
        refreshLocked()
        updated
    }

    suspend fun recordSkip(trackId: String): TrackPlayStats = mutex.withLock {
        val updated = repository.recordSkip(trackId, clockMs())
        refreshLocked()
        updated
    }

    suspend fun setRating(trackId: String, ratingStars: Double): TrackPlayStats = mutex.withLock {
        val updated = repository.setTrackRating(trackId, ratingStars)
        refreshLocked()
        updated
    }

    internal suspend fun onSnapshot(snapshot: CoreSnapshot?) {
        mutex.withLock {
            val now = clockMs()
            val track = snapshot?.track
            val playback = snapshot?.playback
            if (track == null || playback == null) {
                activeSession?.let { session ->
                    accumulateTick(session, now)
                    session.isPlaying = false
                    session.lastTickMs = null
                }
                return
            }

            val occKey = "${snapshot.queue?.occurrenceId ?: track.id}:${track.id}"
            val current = activeSession
            var statsDirty = false

            if (current == null || current.occurrenceKey != occKey) {
                if (current != null) {
                    accumulateTick(current, now)
                    if (!current.playRecorded &&
                        !current.endedNormally &&
                        current.accumulatedPlayMs in MIN_ATTEMPT_FOR_SKIP_MS until SKIP_MAX_ACCUMULATED_MS
                    ) {
                        repository.recordSkip(current.trackId, now)
                        statsDirty = true
                    }
                    previousSession = current
                }
                val duration = playback.duration.takeIf { it > 0.0 } ?: track.duration
                activeSession = ActiveTrackSession(
                    occurrenceKey = occKey,
                    trackId = track.id,
                    durationSec = duration,
                    queueIndex = snapshot.queue?.index
                )
                latestOccurrenceKey = occKey
            } else if (current.queueIndex == null && snapshot.queue?.index != null) {
                current.queueIndex = snapshot.queue?.index
            }

            val session = activeSession!!
            if (playback.state == "playing") {
                if (session.isPlaying) {
                    accumulateTick(session, now)
                } else {
                    session.isPlaying = true
                    session.lastTickMs = now
                }
                session.maxPositionSec = maxOf(session.maxPositionSec, playback.position.coerceAtLeast(0.0))
                val effectiveDuration = playback.duration.takeIf { it > 0.0 } ?: session.durationSec
                val playThresholdMs = if (effectiveDuration > 0.0) {
                    (effectiveDuration * 500.0).toLong().coerceIn(MIN_PLAY_THRESHOLD_MS, DEFAULT_PLAY_THRESHOLD_MS)
                } else {
                    DEFAULT_PLAY_THRESHOLD_MS
                }
                if (!session.playRecorded && session.accumulatedPlayMs >= playThresholdMs) {
                    session.playRecorded = true
                    repository.recordPlay(session.trackId, now)
                    statsDirty = true
                }
            } else {
                if (session.isPlaying) {
                    accumulateTick(session, now)
                }
                session.isPlaying = false
                session.lastTickMs = null
            }

            if (statsDirty) {
                refreshLocked()
            }
        }
    }

    internal suspend fun onTrackEnded(
        reason: String = "eof",
        expectedOccurrenceKey: String? = null,
        queueIndex: Int? = null
    ) {
        if (reason != "eof") return
        mutex.withLock {
            val active = activeSession
            val prev = previousSession
            val session = when {
                active != null && matchesSession(active, expectedOccurrenceKey, queueIndex) -> active
                prev != null && expectedOccurrenceKey != null && matchesSession(prev, expectedOccurrenceKey, queueIndex) -> prev
                else -> return
            }
            val now = clockMs()
            accumulateTick(session, now)
            session.endedNormally = true
            session.isPlaying = false
            session.lastTickMs = null
            if (!session.playRecorded) {
                session.playRecorded = true
                repository.recordPlay(session.trackId, now)
                refreshLocked()
            }
        }
    }

    private fun matchesSession(
        session: ActiveTrackSession,
        expectedOccurrenceKey: String?,
        queueIndex: Int?
    ): Boolean {
        if (expectedOccurrenceKey != null && session.occurrenceKey != expectedOccurrenceKey) {
            return false
        }
        if (queueIndex != null && queueIndex >= 0 && session.queueIndex != null && session.queueIndex != queueIndex) {
            return false
        }
        return true
    }

    private fun accumulateTick(session: ActiveTrackSession, nowMs: Long) {
        val last = session.lastTickMs
        if (last != null && nowMs > last) {
            val delta = (nowMs - last).coerceAtMost(MAX_TICK_DELTA_MS)
            session.accumulatedPlayMs += delta
        }
        session.lastTickMs = nowMs
    }

    companion object {
        internal const val MIN_PLAY_THRESHOLD_MS = 5_000L
        internal const val DEFAULT_PLAY_THRESHOLD_MS = 30_000L
        internal const val MIN_ATTEMPT_FOR_SKIP_MS = 500L
        internal const val SKIP_MAX_ACCUMULATED_MS = 15_000L
        internal const val MAX_TICK_DELTA_MS = 5_000L
    }
}
