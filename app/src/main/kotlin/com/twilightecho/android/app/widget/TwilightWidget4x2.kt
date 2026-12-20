package com.twilightecho.android.app.widget

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.glance.ColorFilter
import androidx.glance.GlanceId
import androidx.glance.GlanceModifier
import androidx.glance.GlanceTheme
import androidx.glance.Image
import androidx.glance.ImageProvider
import androidx.glance.action.clickable
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.SizeMode
import androidx.glance.appwidget.action.actionRunCallback
import androidx.glance.appwidget.cornerRadius
import androidx.glance.appwidget.provideContent
import androidx.glance.background
import androidx.glance.layout.Alignment
import androidx.glance.layout.Box
import androidx.glance.layout.Column
import androidx.glance.layout.ContentScale
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.fillMaxWidth
import androidx.glance.layout.height
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.twilightecho.android.app.R
import com.twilightecho.android.mediasession.MediaSessionArtwork
import com.twilightecho.android.playbackhost.AndroidPlaybackHost
import com.twilightecho.android.playbackhost.NcmFallbackUri
import com.twilightecho.android.plugins.isQqTrack
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonPrimitive

private val NCM_ID_REGEX = Regex("^\\d+$")

class TwilightWidget4x2 : GlanceAppWidget() {
    override val sizeMode: SizeMode = SizeMode.Single

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        if (com.twilightecho.android.playbackhost.StartupRecovery.pending) return
        val appContext = context.applicationContext
        val host = AndroidPlaybackHost.getInstance(appContext)
        val started = try {
            host.awaitStarted()
            true
        } catch (c: CancellationException) {
            throw c
        } catch (_: Throwable) {
            false
        }
        if (started && host.mediaSessionCoreClient.snapshot.value == null) {
            try {
                host.mediaSessionCoreClient.reconcileState()
            } catch (c: CancellationException) {
                throw c
            } catch (_: Throwable) {
            }
        }
        val artworkLoader = MediaSessionArtwork(appContext, host)
        provideContent {
            val snapshot by host.mediaSessionCoreClient.snapshot.collectAsState()
            val favoriteRevision by WidgetFavoriteRefresh.revision.collectAsState()
            val track = snapshot?.track
            var coverBitmap by remember(track?.id, track?.cover, track?.source) {
                mutableStateOf<Bitmap?>(null)
            }
            var cloudLiked by remember(track?.id, track?.source) {
                mutableStateOf<Boolean?>(null)
            }
            LaunchedEffect(track?.id, track?.cover, track?.source) {
                coverBitmap = if (track != null) {
                    try {
                        artworkLoader.loadBitmap(track, maxDimensionPx = 256)
                    } catch (c: CancellationException) {
                        throw c
                    } catch (_: Throwable) {
                        null
                    }
                } else {
                    null
                }
            }
            LaunchedEffect(track?.id, track?.source, favoriteRevision) {
                if (track != null && track.isQqTrack()) {
                    val read = launch {
                        cloudLiked = try { host.plugins.qqFavorite(track) }
                        catch (cancel: CancellationException) { throw cancel }
                        catch (_: Exception) { null }
                    }
                    host.plugins.qqFavoriteChanges.collect { (id, liked) ->
                        if (id == track.id) {
                            read.cancel()
                            cloudLiked = liked
                        }
                    }
                }
                cloudLiked = if (track?.source?.startsWith("provider://ncm/") == true) {
                    val ncmId = NcmFallbackUri.directSongId(track.source)
                        ?: track.ncmSongId?.takeIf { it.matches(NCM_ID_REGEX) }
                        ?: NcmFallbackUri.parse(track.source)?.let { host.cachedNcmFallbackMatch(it)?.ncmSongId }
                            ?.takeIf { it.matches(NCM_ID_REGEX) }
                    if (ncmId != null) {
                        withTimeoutOrNull(1_500L) {
                            try {
                                host.plugins.call(
                                    "com.twilightecho.provider.ncm",
                                    "isTrackLiked",
                                    JsonArray(listOf(JsonPrimitive(ncmId)))
                                ).jsonPrimitive.booleanOrNull
                            } catch (c: CancellationException) {
                                throw c
                            } catch (_: Throwable) {
                                null
                            }
                        }
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
            val state = WidgetPlaybackState.fromSnapshot(
                snapshot = snapshot,
                cloudLikedOverride = cloudLiked,
                defaultTitle = appContext.getString(R.string.widget_no_track_title),
                defaultSubtitle = appContext.getString(R.string.widget_no_track_subtitle)
            )
            GlanceTheme {
                LargeWidgetContent(appContext, state, coverBitmap)
            }
        }
    }
}

@Composable
private fun LargeWidgetContent(
    context: Context,
    state: WidgetPlaybackState,
    coverBitmap: Bitmap?
) {
    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(22.dp)
            .background(GlanceTheme.colors.surface)
            .clickable(openMainActivityAction())
            .padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = GlanceModifier
                .size(92.dp)
                .cornerRadius(16.dp)
                .background(GlanceTheme.colors.surfaceVariant)
                .clickable(openMainActivityAction()),
            contentAlignment = Alignment.Center
        ) {
            if (coverBitmap != null) {
                Image(
                    provider = ImageProvider(coverBitmap),
                    contentDescription = context.getString(R.string.widget_cd_artwork),
                    contentScale = ContentScale.Crop,
                    modifier = GlanceModifier.fillMaxSize().cornerRadius(16.dp)
                )
            } else {
                Image(
                    provider = ImageProvider(R.drawable.ic_widget_music_note),
                    contentDescription = context.getString(R.string.widget_cd_artwork),
                    modifier = GlanceModifier.size(34.dp),
                    colorFilter = ColorFilter.tint(GlanceTheme.colors.primary)
                )
            }
        }
        Spacer(GlanceModifier.width(14.dp))
        Column(
            modifier = GlanceModifier.defaultWeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = GlanceModifier.defaultWeight()) {
                    Text(
                        text = state.title,
                        maxLines = 1,
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurface,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Bold
                        )
                    )
                    Spacer(GlanceModifier.height(2.dp))
                    Text(
                        text = state.artist,
                        maxLines = 1,
                        style = TextStyle(
                            color = GlanceTheme.colors.onSurfaceVariant,
                            fontSize = 13.sp
                        )
                    )
                }
                Box(
                    modifier = GlanceModifier
                        .size(36.dp)
                        .cornerRadius(18.dp)
                        .then(
                            if (state.hasTrack) {
                                GlanceModifier.clickable(actionRunCallback<ToggleFavoriteAction>())
                            } else {
                                GlanceModifier
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(
                            if (state.isFavorite) R.drawable.ic_widget_favorite_filled
                            else R.drawable.ic_widget_favorite_border
                        ),
                        contentDescription = context.getString(
                            if (state.isFavorite) R.string.widget_cd_unfavorite
                            else R.string.widget_cd_favorite
                        ),
                        modifier = GlanceModifier.size(20.dp),
                        colorFilter = ColorFilter.tint(
                            if (state.isFavorite) GlanceTheme.colors.primary
                            else GlanceTheme.colors.onSurfaceVariant
                        )
                    )
                }
            }
            Spacer(GlanceModifier.height(10.dp))
            Row(
                modifier = GlanceModifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WidgetControlButton(
                    iconRes = R.drawable.ic_widget_skip_previous,
                    contentDescription = context.getString(R.string.widget_cd_previous),
                    onClick = actionRunCallback<SkipPreviousAction>()
                )
                Spacer(GlanceModifier.width(8.dp))
                Box(
                    modifier = GlanceModifier
                        .size(42.dp)
                        .cornerRadius(21.dp)
                        .background(GlanceTheme.colors.primary)
                        .clickable(actionRunCallback<TogglePlayPauseAction>()),
                    contentAlignment = Alignment.Center
                ) {
                    Image(
                        provider = ImageProvider(
                            if (state.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play
                        ),
                        contentDescription = context.getString(
                            if (state.isPlaying) R.string.widget_cd_pause else R.string.widget_cd_play
                        ),
                        modifier = GlanceModifier.size(24.dp),
                        colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary)
                    )
                }
                Spacer(GlanceModifier.width(8.dp))
                WidgetControlButton(
                    iconRes = R.drawable.ic_widget_skip_next,
                    contentDescription = context.getString(R.string.widget_cd_next),
                    onClick = actionRunCallback<SkipNextAction>()
                )
            }
        }
    }
}
