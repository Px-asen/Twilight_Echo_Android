package com.twilightecho.android.app.widget

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
import androidx.glance.layout.Row
import androidx.glance.layout.Spacer
import androidx.glance.layout.fillMaxSize
import androidx.glance.layout.padding
import androidx.glance.layout.size
import androidx.glance.layout.width
import androidx.glance.text.FontWeight
import androidx.glance.text.Text
import androidx.glance.text.TextStyle
import com.twilightecho.android.app.R
import com.twilightecho.android.playbackhost.AndroidPlaybackHost
import kotlinx.coroutines.CancellationException

class TwilightWidget4x1 : GlanceAppWidget() {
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
        provideContent {
            val snapshot by host.mediaSessionCoreClient.snapshot.collectAsState()
            val state = WidgetPlaybackState.fromSnapshot(
                snapshot = snapshot,
                defaultTitle = appContext.getString(R.string.widget_no_track_title),
                defaultSubtitle = appContext.getString(R.string.widget_no_track_subtitle)
            )
            GlanceTheme {
                CompactWidgetContent(appContext, state)
            }
        }
    }
}

@Composable
private fun CompactWidgetContent(context: Context, state: WidgetPlaybackState) {
    Row(
        modifier = GlanceModifier
            .fillMaxSize()
            .cornerRadius(20.dp)
            .background(GlanceTheme.colors.surface)
            .clickable(openMainActivityAction())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = GlanceModifier
                .size(40.dp)
                .cornerRadius(10.dp)
                .background(GlanceTheme.colors.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Image(
                provider = ImageProvider(R.drawable.ic_widget_music_note),
                contentDescription = context.getString(R.string.widget_cd_artwork),
                modifier = GlanceModifier.size(22.dp),
                colorFilter = ColorFilter.tint(GlanceTheme.colors.primary)
            )
        }
        Spacer(GlanceModifier.width(12.dp))
        Column(
            modifier = GlanceModifier.defaultWeight(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = state.title,
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurface,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            )
            Text(
                text = state.artist,
                maxLines = 1,
                style = TextStyle(
                    color = GlanceTheme.colors.onSurfaceVariant,
                    fontSize = 12.sp
                )
            )
        }
        Spacer(GlanceModifier.width(8.dp))
        WidgetControlButton(
            iconRes = R.drawable.ic_widget_skip_previous,
            contentDescription = context.getString(R.string.widget_cd_previous),
            onClick = actionRunCallback<SkipPreviousAction>()
        )
        Box(
            modifier = GlanceModifier
                .size(40.dp)
                .cornerRadius(20.dp)
                .background(GlanceTheme.colors.primary)
                .clickable(actionRunCallback<TogglePlayPauseAction>()),
            contentAlignment = Alignment.Center
        ) {
            Image(
                provider = ImageProvider(if (state.isPlaying) R.drawable.ic_widget_pause else R.drawable.ic_widget_play),
                contentDescription = context.getString(if (state.isPlaying) R.string.widget_cd_pause else R.string.widget_cd_play),
                modifier = GlanceModifier.size(22.dp),
                colorFilter = ColorFilter.tint(GlanceTheme.colors.onPrimary)
            )
        }
        WidgetControlButton(
            iconRes = R.drawable.ic_widget_skip_next,
            contentDescription = context.getString(R.string.widget_cd_next),
            onClick = actionRunCallback<SkipNextAction>()
        )
    }
}

@Composable
internal fun WidgetControlButton(
    iconRes: Int,
    contentDescription: String,
    onClick: androidx.glance.action.Action
) {
    Box(
        modifier = GlanceModifier
            .size(38.dp)
            .cornerRadius(19.dp)
            .clickable(onClick),
        contentAlignment = Alignment.Center
    ) {
        Image(
            provider = ImageProvider(iconRes),
            contentDescription = contentDescription,
            modifier = GlanceModifier.size(22.dp),
            colorFilter = ColorFilter.tint(GlanceTheme.colors.onSurface)
        )
    }
}
