package com.twilightecho.android.feature.player

import com.twilightecho.android.ui.components.*

import android.os.Build
import android.view.WindowManager.LayoutParams
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.twilightecho.android.feature.player.zones.SheetSystemBars
import com.twilightecho.android.playbackhost.ImageCrop
import com.twilightecho.android.playbackhost.loadCropPreview
import com.twilightecho.android.ui.components.QuietIconButton
import com.twilightecho.android.ui.components.TwilightIcons
import com.twilightecho.android.ui.theme.TwilightTokens
import com.twilightecho.android.ui.theme.tnum
import kotlinx.coroutines.CancellationException
import kotlin.math.roundToInt

enum class ImageCropTarget(val title: String) {
    PORTRAIT("裁剪竖屏背景"), LANDSCAPE("裁剪横屏背景"), ARTWORK("裁剪图片")
}

private val positionSaver = listSaver<CropPosition, Float>(
    save = { listOf(it.zoom, it.centerX, it.centerY) },
    restore = { CropPosition(it[0], it[1], it[2]) }
)

/** A null crop explicitly selects the whole original. Dismiss does not import anything. */
@Composable
fun ImageCropDialog(uri: String, target: ImageCropTarget, dismiss: () -> Unit, apply: (ImageCrop?) -> Unit) {
    val resolver = LocalContext.current.contentResolver
    var image by remember(uri) { mutableStateOf<ImageBitmap?>(null) }
    var failed by remember(uri) { mutableStateOf(false) }
    LaunchedEffect(uri) {
        try { image = resolver.loadCropPreview(uri).asImageBitmap() }
        catch (error: CancellationException) { throw error }
        catch (_: Exception) { failed = true }
    }
    val cropState = rememberSaveable(uri, target, stateSaver = positionSaver) { mutableStateOf(CropPosition()) }
    var position by cropState
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        // Floating windows otherwise trim the full-size Compose layout a second time on three-button navigation.
        val view = LocalView.current
        DisposableEffect(view) {
            val window = (view.parent as DialogWindowProvider).window
            if (Build.VERSION.SDK_INT >= 28) window.attributes = window.attributes.apply {
                if (Build.VERSION.SDK_INT >= 30) {
                    setFitInsetsTypes(0)
                    layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                } else layoutInDisplayCutoutMode = LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
            onDispose { }
        }
        SheetSystemBars()
        BoxWithConstraints(Modifier.fillMaxSize().background(TwilightTokens.InkDeep).testTag("imageCropDialog")) {
            val aspect = rememberSaveable(uri, target) {
                val ratio = maxOf(constraints.maxWidth, constraints.maxHeight).toFloat() / minOf(constraints.maxWidth, constraints.maxHeight)
                when (target) {
                    ImageCropTarget.PORTRAIT -> 1f / ratio
                    ImageCropTarget.LANDSCAPE -> ratio
                    ImageCropTarget.ARTWORK -> 1f
                }
            }
            val bitmap = image
            val relativeAspect = bitmap?.let { aspect * it.height / it.width } ?: 1f
            Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    QuietIconButton(TwilightIcons.Close, "取消裁剪", dismiss, Modifier.testTag("cropCancel"))
                    Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                        Text(target.title, style = MaterialTheme.typography.titleMedium, color = TwilightTokens.OnStage)
                    }
                    QuietIconButton(TwilightIcons.Check, "完成裁剪", { apply(position.region(relativeAspect)) },
                        Modifier.testTag("cropApply"), tint = MaterialTheme.colorScheme.primary, enabled = bitmap != null)
                }
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    when {
                        failed -> Text("无法读取图片，请返回重新选择", color = TwilightTokens.OnStage)
                        bitmap == null -> EchoSpinner()
                        else -> CropCanvas(bitmap, aspect, relativeAspect, cropState)
                    }
                }
                Row(Modifier.widthIn(max = 540.dp).fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("${(position.zoom * 100).roundToInt()}%", Modifier.widthIn(min = 56.dp),
                        style = MaterialTheme.typography.bodyLarge.tnum, color = TwilightTokens.OnStage)
                    EchoSlider(position.zoom, { position = position.transform(relativeAspect, it) },
                        Modifier.weight(1f).testTag("cropZoom").semantics { contentDescription = "缩放图片" },
                        enabled = bitmap != null, valueRange = 1f..CropPosition.MAX_ZOOM, colors = twilightSliderColors())
                    QuietIconButton(TwilightIcons.Reset, "重置裁剪", { position = CropPosition() },
                        Modifier.testTag("cropReset"), enabled = position != CropPosition())
                }
                EchoTextButton({ apply(null) }, Modifier.testTag("cropOriginal"), enabled = bitmap != null) { Text("使用原图") }
            }
        }
    }
}

private fun cropFrame(width: Float, height: Float, aspect: Float, margin: Float): Rect {
    val w = minOf((width - 2 * margin).coerceAtLeast(1f), (height - 2 * margin).coerceAtLeast(1f) * aspect)
    val h = w / aspect
    return Rect(Offset((width - w) / 2, (height - h) / 2), Size(w, h))
}

@Composable
private fun CropCanvas(bitmap: ImageBitmap, aspect: Float, relativeAspect: Float, cropState: MutableState<CropPosition>) {
    val margin = 16.dp
    Canvas(Modifier.fillMaxSize().testTag("cropCanvas").pointerInput(bitmap, aspect, cropState) {
        detectTransformGestures { pivot, pan, zoom, _ ->
            val frame = cropFrame(size.width.toFloat(), size.height.toFloat(), aspect, margin.toPx())
            // Several motion events can arrive before Compose draws the next frame.
            val current = cropState.value
            cropState.value = current.transform(relativeAspect, current.zoom * zoom, pan.x / frame.width, pan.y / frame.height,
                (pivot.x - frame.left) / frame.width, (pivot.y - frame.top) / frame.height)
        }
    }) {
        val frame = cropFrame(size.width, size.height, aspect, margin.toPx())
        val crop = cropState.value.region(relativeAspect)
        val scale = frame.width / (bitmap.width * crop.width)
        clipRect {
            scale(scale, Offset.Zero) {
                drawImage(bitmap, topLeft = frame.topLeft / scale - Offset(crop.left * bitmap.width, crop.top * bitmap.height))
            }
            clipRect(frame.left, frame.top, frame.right, frame.bottom, ClipOp.Difference) {
                drawRect(Color.Black.copy(alpha = 0.68f))
            }
        }
        val grid = Color.White.copy(alpha = 0.38f)
        for (i in 1..2) {
            val x = frame.left + i * frame.width / 3
            val y = frame.top + i * frame.height / 3
            drawLine(grid, Offset(x, frame.top), Offset(x, frame.bottom), 0.5.dp.toPx())
            drawLine(grid, Offset(frame.left, y), Offset(frame.right, y), 0.5.dp.toPx())
        }
        drawRect(Color.White.copy(alpha = 0.85f), frame.topLeft, frame.size, style = Stroke(1.dp.toPx()))
        val corner = minOf(18.dp.toPx(), frame.width / 4, frame.height / 4)
        for (point in listOf(frame.topLeft, frame.topRight, frame.bottomLeft, frame.bottomRight)) {
            val dx = if (point.x == frame.left) corner else -corner
            val dy = if (point.y == frame.top) corner else -corner
            drawLine(Color.White, point, point + Offset(dx, 0f), 3.dp.toPx(), StrokeCap.Square)
            drawLine(Color.White, point, point + Offset(0f, dy), 3.dp.toPx(), StrokeCap.Square)
        }
    }
}
