package com.twilightecho.android.app.widget

import android.content.ComponentName
import android.content.Context
import androidx.annotation.OptIn
import androidx.glance.GlanceId
import androidx.glance.action.Action
import androidx.glance.action.ActionParameters
import androidx.glance.action.actionStartActivity
import androidx.glance.appwidget.action.ActionCallback
import androidx.glance.appwidget.updateAll
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.twilightecho.android.app.MainActivity
import com.twilightecho.android.mediasession.TwilightMediaSessionService
import com.twilightecho.android.playbackhost.AndroidPlaybackHost
import com.twilightecho.android.playbackhost.StartupRecovery
import com.twilightecho.android.playbackhost.NcmFallbackUri
import com.twilightecho.android.plugins.isQqTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.guava.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

private val NCM_DIGITS_REGEX = Regex("^\\d+$")
private const val NCM_ACTION_TIMEOUT_MS = 3_000L

private inline fun <T> runCatchingNonCancellation(block: () -> T): Result<T> =
    try {
        Result.success(block())
    } catch (c: CancellationException) {
        throw c
    } catch (t: Throwable) {
        Result.failure(t)
    }

internal fun openMainActivityAction(): Action = actionStartActivity<MainActivity>()

internal suspend fun updateAllWidgets(context: Context) {
    val appContext = context.applicationContext
    runCatchingNonCancellation { TwilightWidget4x1().updateAll(appContext) }
    runCatchingNonCancellation { TwilightWidget4x2().updateAll(appContext) }
}

@OptIn(UnstableApi::class)
private suspend fun withSessionController(
    context: Context,
    action: suspend (MediaController) -> Unit
) {
    if (StartupRecovery.pending) return
    val appContext = context.applicationContext
    val host = AndroidPlaybackHost.getInstance(appContext)
    host.awaitStarted()
    val token = SessionToken(appContext, ComponentName(appContext, TwilightMediaSessionService::class.java))
    val future = withContext(Dispatchers.Main.immediate) {
        MediaController.Builder(appContext, token).buildAsync()
    }
    val controller = try {
        future.await()
    } catch (t: Throwable) {
        withContext(Dispatchers.Main.immediate + NonCancellable) {
            MediaController.releaseFuture(future)
        }
        throw t
    }
    try {
        withContext(Dispatchers.Main.immediate) {
            action(controller)
        }
    } finally {
        withContext(Dispatchers.Main.immediate + NonCancellable) {
            controller.release()
        }
    }
}

class TogglePlayPauseAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        runCatchingNonCancellation {
            withSessionController(context) { controller ->
                if (controller.isPlaying || controller.playWhenReady) {
                    controller.pause()
                } else {
                    controller.prepare()
                    controller.play()
                }
            }
        }
        updateAllWidgets(context)
    }
}

class SkipNextAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        runCatchingNonCancellation {
            withSessionController(context) { controller ->
                controller.seekToNext()
            }
        }
        updateAllWidgets(context)
    }
}

class SkipPreviousAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        runCatchingNonCancellation {
            withSessionController(context) { controller ->
                controller.seekToPrevious()
            }
        }
        updateAllWidgets(context)
    }
}

class ToggleFavoriteAction : ActionCallback {
    override suspend fun onAction(context: Context, glanceId: GlanceId, parameters: ActionParameters) {
        if (StartupRecovery.pending) return
        val appContext = context.applicationContext
        runCatchingNonCancellation {
            val host = AndroidPlaybackHost.getInstance(appContext)
            host.awaitStarted()
            val snapshot = host.mediaSessionCoreClient.snapshot.value
                ?: host.mediaSessionCoreClient.reconcileState().getOrNull()
            val track = snapshot?.track ?: return@runCatchingNonCancellation
            if (track.isQqTrack()) {
                val liked = host.plugins.qqFavorite(track)
                host.plugins.qqFavorite(track, !liked)
            } else if (track.source?.startsWith("provider://ncm/") == true) {
                val ncmId = NcmFallbackUri.directSongId(track.source)
                    ?: track.ncmSongId?.takeIf { it.matches(NCM_DIGITS_REGEX) }
                    ?: NcmFallbackUri.parse(track.source)?.let { parsed ->
                        host.cachedNcmFallbackMatch(parsed)?.ncmSongId
                            ?: withTimeoutOrNull(NCM_ACTION_TIMEOUT_MS) {
                                host.resolveNcmFallbackMatch(parsed)?.ncmSongId
                            }
                    }?.takeIf { it.matches(NCM_DIGITS_REGEX) }
                    ?: return@runCatchingNonCancellation
                val liked = withTimeoutOrNull(NCM_ACTION_TIMEOUT_MS) {
                    host.plugins.call(
                        "com.twilightecho.provider.ncm",
                        "isTrackLiked",
                        JsonArray(listOf(JsonPrimitive(ncmId)))
                    ).jsonPrimitive.booleanOrNull
                } ?: false
                val likeResult = withTimeoutOrNull(NCM_ACTION_TIMEOUT_MS) {
                    host.plugins.call(
                        "com.twilightecho.provider.ncm",
                        "likeTrack",
                        JsonArray(listOf(JsonPrimitive(ncmId), JsonPrimitive(!liked)))
                    )
                }
                if (likeResult != null) {
                    WidgetFavoriteRefresh.bump()
                }
            } else {
                val client = if (host.systemMediaTransport.isRemote) host.primaryCoreClient else host.phoneLibraryClient
                client.toggleFavorite(track)
                WidgetFavoriteRefresh.bump()
            }
        }
        updateAllWidgets(appContext)
    }
}
