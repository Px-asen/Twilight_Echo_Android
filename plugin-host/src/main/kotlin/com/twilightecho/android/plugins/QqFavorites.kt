package com.twilightecho.android.plugins

import com.twilightecho.android.coreclient.CoreTrackView
import kotlinx.serialization.json.*
import java.net.URLDecoder

const val QQ_PLUGIN_ID = "com.twilightecho.provider.qqmusic"

fun CoreTrackView?.isQqTrack(): Boolean = this != null && (source?.startsWith("provider://qq/") == true ||
    (source?.startsWith(CachedSong.CACHE_SOURCE_PREFIX) == true && id.startsWith("provider://qq/")))

internal fun CoreTrackView.qqFavoriteTrack(): JsonObject {
    require(isQqTrack())
    val ref = source?.let(::parseProviderSource)
    val key = ref?.trackId ?: URLDecoder.decode((source?.takeIf { it.startsWith("provider://qq/") } ?: id)
        .substringBefore('?').removePrefix("provider://qq/"), "UTF-8")
    require(key.startsWith("qq:") && key.length > 3) { "QQ 音乐歌曲 ID 无效" }
    return buildJsonObject {
        put("id", key)
        ref?.track?.get("providerSongId")?.let { put("providerSongId", it) }
        ref?.track?.get("providerSongType")?.let { put("providerSongType", it) }
    }
}

internal suspend fun qqFavoriteRequest(track: JsonObject, liked: Boolean?, methods: List<String>,
    call: suspend (String, JsonArray) -> JsonElement): Boolean {
    val login = call("checkLogin", JsonArray(emptyList())).jsonObject
    check(login["loggedIn"] == JsonPrimitive(true)) { "请先在“插件与音源”中登录 QQ 音乐" }
    if (liked != null) {
        check("likeTrack" in methods) { "请在“插件与音源”中更新 QQ 音乐音源后再操作" }
        check(call("likeTrack", buildJsonArray { add(track); add(liked) }) == JsonPrimitive(true)) {
            "QQ 音乐未确认更新“我喜欢”"
        }
        return liked
    }
    if ("isTrackLiked" in methods) return call("isTrackLiked", buildJsonArray { add(track) }).jsonPrimitive.boolean
    // Already installed 0.4.6 can still read the account's liked playlist until the user updates it.
    val songs = call("fetchPlaylistTracks", buildJsonArray { add("liked"); add(false) }).jsonArray
    val number = track["providerSongId"]?.jsonPrimitive?.contentOrNull
    return songs.any { song -> song.jsonObject["id"] == track["id"] ||
        (!number.isNullOrBlank() && song.jsonObject["providerSongId"]?.jsonPrimitive?.contentOrNull == number) }
}
