package com.twilightecho.android.feature.player

import com.twilightecho.android.ui.components.*

import android.view.Window
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.twilightecho.android.coreclient.AppearancePreferences
import com.twilightecho.android.ui.theme.tnum
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

internal val LocalPlayerBrightnessPreview = staticCompositionLocalOf<MutableState<Int?>> { mutableStateOf(null) }

private fun Window.setBrightness(level: Float) {
    val params = attributes
    if (params.screenBrightness != level) {
        params.screenBrightness = level
        attributes = params
    }
}

/** Keep the original window value across slider events; release it even when playback continues in the background. */
@Composable
private fun WindowBrightness(window: Window, percent: Int) {
    val latest by rememberUpdatedState(percent)
    val scope = rememberCoroutineScope()
    LifecycleResumeEffect(window) {
        val previous = window.attributes.screenBrightness
        val job = scope.launch {
            snapshotFlow { latest }.collect { window.setBrightness(it / 100f) }
        }
        onPauseOrDispose {
            job.cancel()
            window.setBrightness(previous)
        }
    }
}

@Composable
internal fun PlayerBrightnessEffect(playerOpen: Boolean, settings: AppearancePreferences) {
    if (!settings.usePlayerBrightness) return
    val preview by LocalPlayerBrightnessPreview.current
    // Outside the player the settings slider previews the level only while it is being dragged.
    val level = preview ?: settings.playerBrightnessPercent.takeIf { playerOpen } ?: return
    val window = LocalContext.current.activity()?.window ?: return
    WindowBrightness(window, level)
}

@Composable
internal fun PlayerBrightnessControl(settings: AppearancePreferences, actions: PlayerActions) {
    val enabled = settings.usePlayerBrightness
    val preview = LocalPlayerBrightnessPreview.current
    val percent = preview.value ?: settings.playerBrightnessPercent
    val colors = MaterialTheme.colorScheme
    val dialog = (LocalView.current.parent as? DialogWindowProvider)?.window
    if (enabled && dialog != null) WindowBrightness(dialog, percent)
    Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("playerBrightnessEnabled")
            .toggleable(enabled, role = Role.Switch) { checked ->
                actions.editPreferences { it.copy(appearance = it.appearance.copy(usePlayerBrightness = checked)) }
            }, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("播放器独立亮度", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            Text(if (enabled) "$percent%" else "跟随系统", style = MaterialTheme.typography.bodyMedium.tnum,
                color = if (enabled) colors.primary else colors.onSurfaceVariant)
            EchoSwitch(checked = enabled, onCheckedChange = null, colors = twilightSwitchColors())
        }
        if (enabled) {
            DisposableEffect(preview) { onDispose { preview.value = null } }
            EchoSlider(value = percent.toFloat(), valueRange = 1f..100f,
                onValueChange = { preview.value = it.roundToInt() },
                onValueChangeFinished = {
                    preview.value?.let { value ->
                        actions.editPreferences { it.copy(appearance = it.appearance.copy(playerBrightnessPercent = value)) }
                        preview.value = null
                    }
                }, colors = twilightSliderColors(),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("playerBrightness")
                    .semantics { contentDescription = "播放器屏幕亮度"; stateDescription = "$percent%" })
        }
    }
}
