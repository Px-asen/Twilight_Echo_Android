package com.twilightecho.android.playbackhost

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.twilightecho.android.coreclient.BackgroundStyle
import com.twilightecho.android.coreclient.NcmPlaybackQuality
import com.twilightecho.android.coreclient.UserPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.io.File
import java.util.UUID

/** Phone preferences are separate from the Core session and any connected computer's settings. */
class UserPreferencesStore(context: Context) {
    private val app = context.applicationContext
    private val disk = app.getSharedPreferences("user-customization", Context.MODE_PRIVATE)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val mutableState = MutableStateFlow(read())
    val state = mutableState.asStateFlow()

    private fun read(): UserPreferences = disk.getString("preferences", null)?.let {
        try { json.decodeFromString<UserPreferences>(it).normalized() }
        catch (_: IllegalArgumentException) { UserPreferences() }
    } ?: UserPreferences()

    @Synchronized
    fun update(edit: (UserPreferences) -> UserPreferences) {
        val value = edit(mutableState.value).normalized()
        disk.edit().putString("preferences", json.encodeToString(value)).apply()
        mutableState.value = value
    }

    suspend fun importBackground(uri: String, landscape: Boolean = false, crop: ImageCrop? = null) = withContext(Dispatchers.IO) {
        val source = Uri.parse(uri)
        val bitmap = app.contentResolver.readOrientedImage(source, 2560, crop)
        try {
            val directory = File(app.filesDir, "backgrounds").apply { mkdirs() }
            val target = File(directory, "${UUID.randomUUID()}.png")
            try {
                target.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) { "图片保存失败，请重试" } }
                replaceImage(landscape, target.absolutePath)
            } catch (error: Exception) { target.delete(); throw error }
        }
        finally { bitmap.recycle() }
    }

    fun shareBackground(landscape: Boolean) = replaceImage(landscape, null)

    @Synchronized
    private fun replaceImage(landscape: Boolean, path: String?) {
        val current = state.value.appearance
        if (path == null && (current.backgroundImagePath == null || current.landscapeBackgroundImagePath == null)) return
        val previous = if (landscape) current.landscapeBackgroundImagePath else current.backgroundImagePath
        val next = current.copy(
            backgroundStyle = if (path == null) current.backgroundStyle else BackgroundStyle.IMAGE,
            backgroundImagePath = if (landscape) current.backgroundImagePath else path,
            landscapeBackgroundImagePath = if (landscape) path else current.landscapeBackgroundImagePath
        )
        update { it.copy(appearance = next) }
        if (previous != null && previous != next.backgroundImagePath && previous != next.landscapeBackgroundImagePath) {
            File(previous).takeIf { it.parentFile == File(app.filesDir, "backgrounds") }?.delete()
        }
    }
}

/** Shared by initial stream loads and URL renewal. The quality is pinned for that reader's lifetime. */
fun ncmPlaybackArguments(songId: String, quality: NcmPlaybackQuality, force: Boolean) = buildJsonArray {
    add(buildJsonObject { put("ncmSongId", songId) })
    add(buildJsonObject { put("force", force); put("quality", quality.wireValue) })
}
