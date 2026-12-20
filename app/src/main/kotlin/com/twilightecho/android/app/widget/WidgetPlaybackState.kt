package com.twilightecho.android.app.widget

import com.twilightecho.android.coreclient.CoreSnapshot
import com.twilightecho.android.plugins.isQqTrack
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.updateAndGet

internal object WidgetFavoriteRefresh {
    private val _revision = MutableStateFlow(0L)
    val revision: StateFlow<Long> = _revision.asStateFlow()

    fun bump(): Long = _revision.updateAndGet { it + 1L }
}

/**
 * Pure presentation model for Twilight Echo home screen widgets (4x1 and 4x2),
 * derived from [CoreSnapshot] without holding Android Context or Bitmaps.
 */
data class WidgetPlaybackState(
    val trackId: String?,
    val title: String,
    val artist: String,
    val isPlaying: Boolean,
    val isFavorite: Boolean,
    val hasTrack: Boolean,
    val isNcmTrack: Boolean
) {
    companion object {
        fun fromSnapshot(
            snapshot: CoreSnapshot?,
            cloudLikedOverride: Boolean? = null,
            defaultTitle: String = "未在播放",
            defaultSubtitle: String = "点按打开 Twilight Echo"
        ): WidgetPlaybackState {
            val track = snapshot?.track
            val playbackState = snapshot?.playback?.state
            val isPlaying = playbackState == "playing" || playbackState == "buffering"
            if (track == null) {
                return WidgetPlaybackState(
                    trackId = null,
                    title = defaultTitle,
                    artist = defaultSubtitle,
                    isPlaying = false,
                    isFavorite = false,
                    hasTrack = false,
                    isNcmTrack = false
                )
            }
            val isNcm = track.source?.startsWith("provider://ncm/") == true
            val isFav = if (track.isQqTrack()) {
                cloudLikedOverride == true
            } else if (isNcm && cloudLikedOverride != null) {
                cloudLikedOverride
            } else {
                track.id in snapshot.favoriteTrackIds
            }
            return WidgetPlaybackState(
                trackId = track.id,
                title = track.title.ifBlank { defaultTitle },
                artist = listOf(track.artist, track.album)
                    .filter { it.isNotBlank() }
                    .joinToString(" · ")
                    .ifBlank { defaultSubtitle },
                isPlaying = isPlaying,
                isFavorite = isFav,
                hasTrack = true,
                isNcmTrack = isNcm
            )
        }
    }
}
