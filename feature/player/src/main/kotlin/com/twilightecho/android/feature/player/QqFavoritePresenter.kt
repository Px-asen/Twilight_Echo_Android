package com.twilightecho.android.feature.player

import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.plugins.isQqTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class QqFavoriteState(val id: String? = null, val liked: Boolean? = null, val busy: Boolean = false)

internal class QqFavoritePresenter(
    private val scope: CoroutineScope,
    private val request: suspend (CoreTrackView, Boolean?) -> Boolean,
    private val report: (String) -> Unit
) {
    private val mutable = MutableStateFlow(QqFavoriteState())
    val state = mutable.asStateFlow()
    private var read: Job? = null
    private var generation = 0L

    fun observe(track: CoreTrackView?) {
        val token = ++generation
        read?.cancel()
        if (track == null || !track.isQqTrack()) {
            mutable.value = QqFavoriteState()
            return
        }
        mutable.value = QqFavoriteState(track.id, busy = true)
        read = scope.launch {
            val liked = try { request(track, null) }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { null } // A tap retries and reports the actionable login/network error.
            if (token == generation) mutable.value = QqFavoriteState(track.id, liked)
        }
    }

    fun changed(id: String, liked: Boolean) {
        if (mutable.value.id != id) return
        generation++
        read?.cancel()
        mutable.value = QqFavoriteState(id, liked)
    }

    fun toggle(track: CoreTrackView) {
        val before = mutable.value.takeIf { it.id == track.id } ?: QqFavoriteState(track.id)
        if (before.busy) return
        read?.cancel()
        val token = ++generation
        mutable.value = before.copy(busy = true)
        scope.launch {
            var liked = before.liked
            try {
                val current = liked ?: request(track, null)
                if (token != generation) return@launch
                liked = current
                liked = request(track, !current)
            } catch (cancel: CancellationException) { throw cancel }
            catch (error: Exception) {
                if (token == generation) report(error.message ?: "QQ 音乐更新“我喜欢”失败")
            } finally {
                if (token == generation) mutable.value = QqFavoriteState(track.id, liked)
            }
        }
    }
}
