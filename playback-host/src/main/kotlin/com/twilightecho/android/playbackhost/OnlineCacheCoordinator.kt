package com.twilightecho.android.playbackhost

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.plugins.AndroidPluginRepository
import com.twilightecho.android.plugins.OnlinePlayback
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** A stream can open during preload and close before the Core advances its queue. */
internal class OnlineCacheCoordinator(context: Context, private val plugins: AndroidPluginRepository,
    private val scope: CoroutineScope) {
    private val network = context.getSystemService(ConnectivityManager::class.java)
    private class Stream(val track: CoreTrackView, val handle: OnlinePlayback)
    private val streams = mutableListOf<Stream>()
    private val fill = Mutex()

    fun naturalEnd(track: CoreTrackView) {
        // Only claim one decoder: repeat-one can already have opened its successor.
        val ended = synchronized(streams) {
            streams.firstOrNull { it.track.queueEntryId == track.queueEntryId && it.track.id == track.id &&
                it.track.source == track.source }?.also { streams.remove(it) }
        } ?: return
        scope.launch(Dispatchers.IO) { finish(ended.handle) }
    }

    fun open(source: String, key: String, quality: String, track: CoreTrackView?): OnlinePlayback? {
        val handle = plugins.onlinePlayback(source, key, quality) ?: return null
        if (track == null) return handle
        handle.describe(track)
        val stream = Stream(track, handle)
        synchronized(streams) { streams.add(stream) }
        handle.observeClose {
            scope.launch(Dispatchers.IO) {
                // Allow the audio clock to report a natural boundary after the decoder drains.
                delay(2000)
                if (synchronized(streams) { streams.remove(stream) }) handle.discard()
            }
        }
        return handle
    }

    private suspend fun finish(handle: OnlinePlayback) {
        try {
            if (network.activeNetwork == null || network.isActiveNetworkMetered) return
            fill.withLock {
                val callback = object : ConnectivityManager.NetworkCallback() {
                    override fun onCapabilitiesChanged(n: Network, caps: NetworkCapabilities) {
                        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)) handle.cancel()
                    }
                    override fun onLost(n: Network) { handle.cancel() }
                }
                network.registerDefaultNetworkCallback(callback)
                try {
                    handle.complete { network.activeNetwork != null && !network.isActiveNetworkMetered }
                } finally { network.unregisterNetworkCallback(callback) }
            }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { /* A partial file is disposable; never interrupt the next song. */ }
        finally { handle.discard() }
    }
}
