package com.twilightecho.android.plugins

import com.twilightecho.android.coreclient.CoreTrackView
import okhttp3.Call
import okhttp3.Response
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference

/** Bound to one playback reader, not the download handle or another occurrence of the same song. */
class OnlinePlayback internal constructor(
    val key: String,
    initial: CachedSong,
    private val cache: StreamingMediaCache,
    internal val allowed: () -> Boolean
) {
    @Volatile internal var song = initial
        private set
    internal var onClose: ((OnlinePlayback) -> Unit)? = null
    internal var takePartial: (() -> PartialAudio?)? = null
    private val request = AtomicReference<Call?>()
    @Volatile private var cancelled = false

    fun observeClose(callback: (OnlinePlayback) -> Unit) { onClose = callback }

    fun describe(track: CoreTrackView) {
        song = song.describedBy(track)
        cache.describe(key, song)
    }

    fun cancel() {
        cancelled = true
        request.getAndSet(null)?.cancel()
    }

    /** Release skipped/failed streams even if the decoder closed before the Core announced EOF. */
    fun discard() {
        cancel()
        takePartial?.invoke()?.close()
        takePartial = null
    }

    fun complete(unmetered: () -> Boolean) {
        val partial = takePartial?.invoke() ?: return
        takePartial = null
        partial.use {
            fun permitted() = !cancelled && allowed() && unmetered() && partial.staging.totalLength <= cache.limitBytes
            if (!permitted() || cache.entriesSnapshot().any { it.key == key }) return
            for (gap in partial.staging.missingRanges()) {
                var start = gap.first
                while (start <= gap.last) {
                    if (!permitted()) return
                    val last = minOf(start + 256 * 1024 - 1, gap.last)
                    partial.open("bytes=$start-$last") { call ->
                        request.set(call)
                        if (!permitted()) call.cancel()
                    }.use { response ->
                        if (response.code != 206 || response.header("ETag") != partial.etag ||
                            response.header("Content-Range") != "bytes $start-$last/${partial.staging.totalLength}") return
                        val bytes = ByteArray((last - start + 1).toInt())
                        response.body!!.source().readFully(bytes)
                        if (!permitted()) return
                        partial.staging.writeRange(start, bytes)
                    }
                    request.set(null)
                    start = last + 1
                }
            }
            if (permitted() && partial.staging.promote(partial.etag, song) != null) cache.unpin(key)
        }
    }
}

internal class PartialAudio(
    val staging: StreamingMediaCache.Staging,
    val etag: String,
    val open: (String, (Call) -> Unit) -> Response
) : Closeable {
    override fun close() = staging.close()
}
