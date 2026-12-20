package com.twilightecho.android.playbackhost

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/** Fractions of the upright image, independent of the preview's sampling factor. */
data class ImageCrop(val left: Float, val top: Float, val width: Float, val height: Float) {
    internal fun extract(source: Bitmap): Bitmap {
        val w = (width * source.width).roundToInt().coerceIn(1, source.width)
        val h = (height * source.height).roundToInt().coerceIn(1, source.height)
        val x = (left * source.width).roundToInt().coerceIn(0, source.width - w)
        val y = (top * source.height).roundToInt().coerceIn(0, source.height - h)
        return Bitmap.createBitmap(source, x, y, w, h)
    }
}

suspend fun ContentResolver.loadCropPreview(uri: String): Bitmap = withContext(Dispatchers.IO) {
    readOrientedImage(Uri.parse(uri), 1280)
}

/** Backgrounds and personal library artwork share decoding, EXIF orientation and bitmap ownership. */
internal fun ContentResolver.readOrientedImage(uri: Uri, decodeEdge: Int, crop: ImageCrop? = null): Bitmap {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "请选择可读取的图片" }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > decodeEdge) sample *= 2
    val bitmap = openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: error("图片读取失败，请重新选择")
    try {
        val orientation = try {
            openInputStream(uri)?.use {
                ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: IOException) { ExifInterface.ORIENTATION_NORMAL }
        val matrix = Matrix().apply {
            when (orientation) {
                ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> setScale(-1f, 1f)
                ExifInterface.ORIENTATION_ROTATE_180 -> setRotate(180f)
                ExifInterface.ORIENTATION_FLIP_VERTICAL -> setScale(1f, -1f)
                ExifInterface.ORIENTATION_TRANSPOSE -> { setRotate(90f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_90 -> setRotate(90f)
                ExifInterface.ORIENTATION_TRANSVERSE -> { setRotate(270f); postScale(-1f, 1f) }
                ExifInterface.ORIENTATION_ROTATE_270 -> setRotate(270f)
            }
        }
        val upright = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (upright !== bitmap) bitmap.recycle()
        if (crop == null) return upright
        val result = crop.extract(upright)
        if (result !== upright) upright.recycle()
        return result
    } catch (error: Exception) { bitmap.recycle(); throw error }
}

/** User-selected artwork only; no provider images or local source files leave the phone. */
class PersonalArtworkImporter(private val resolver: ContentResolver) {
    suspend fun dataUrl(uri: String, crop: ImageCrop? = null): String = withContext(Dispatchers.IO) {
        var bitmap = resolver.readOrientedImage(Uri.parse(uri), 3072, crop)
        try {
            var edge = minOf(1536, maxOf(bitmap.width, bitmap.height))
            var bytes: ByteArray
            do {
                if (maxOf(bitmap.width, bitmap.height) > edge) {
                    val scale = edge.toDouble() / maxOf(bitmap.width, bitmap.height)
                    val resized = Bitmap.createScaledBitmap(bitmap, maxOf(1, (bitmap.width * scale).toInt()),
                        maxOf(1, (bitmap.height * scale).toInt()), true)
                    if (resized !== bitmap) bitmap.recycle()
                    bitmap = resized
                }
                bytes = ByteArrayOutputStream().use { output ->
                    @Suppress("DEPRECATION")
                    check(bitmap.compress(Bitmap.CompressFormat.WEBP, 90, output)) { "图片压缩失败，请重新选择" }
                    output.toByteArray()
                }
                edge = maxOf(1, edge * 3 / 4)
            } while (bytes.size > 2 * 1024 * 1024)
            "data:image/webp;base64," + Base64.encodeToString(bytes, Base64.NO_WRAP)
        } finally { bitmap.recycle() }
    }
}
