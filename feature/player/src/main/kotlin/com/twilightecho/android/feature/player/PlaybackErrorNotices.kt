package com.twilightecho.android.feature.player

import com.twilightecho.android.coreclient.CoreSnapshot

private const val UNMAPPED_TRACK = "afterglow_requires_mappable_current_track"

internal fun playbackErrorMessage(message: String): String = when (message) {
    UNMAPPED_TRACK -> "当前歌曲与播放队列不同步，请重新选择歌曲"
    "afterglow_library_queue_changed" -> "播放队列已变化，请重新选择歌曲"
    "Session store revision conflict", "Session store CAS conflict" ->
        "播放进度未能保存，重新打开应用后可能从上次保存的位置继续播放"
    else -> message
}

/** A Core error is state. Dismissing the snackbar must not start another error episode. */
internal class PlaybackErrorNotices(private val onUnmappedTrack: (CoreSnapshot) -> Unit) {
    private var source: String? = null
    private var error: String? = null
    private var notified = false

    fun next(source: String, snapshot: CoreSnapshot): String? {
        val message = snapshot.error?.takeIf { it.isNotBlank() }
        if (source != this.source || message != error) {
            this.source = source
            error = message
            notified = false
            if (message == UNMAPPED_TRACK) onUnmappedTrack(snapshot)
        }
        if (message == null || notified) return null
        if (message == UNMAPPED_TRACK) {
            when (snapshot.playback?.state) {
                "playing", "buffering", "loading", "paused" -> return null
            }
        }
        notified = true
        return message
    }
}
