package com.twilightecho.android.plugins

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class QqFavoritesTest {
    private val track = buildJsonObject {
        put("id", "qq:demo"); put("providerSongId", "77"); put("providerSongType", 5)
    }
    private val queued = providerTrackView("qq", JsonObject(track + ("title" to JsonPrimitive("晴天"))))
    private val methods = listOf("isTrackLiked", "likeTrack")
    private val login = buildJsonObject { put("loggedIn", true) }

    @Test fun queueAndCacheRecoverQqIdentityWithoutTreatingOtherSourcesAsQq() {
        assertEquals("provider://qq/qq%3Ademo", queued.id)
        assertEquals(track, queued.qqFavoriteTrack())
        val cached = queued.copy(source = CachedSong.CACHE_SOURCE_PREFIX + "item")
        assertEquals(buildJsonObject { put("id", "qq:demo") }, cached.qqFavoriteTrack())
        assertFalse(queued.copy(source = "provider://ncm/77").isQqTrack())
        assertFalse(queued.copy(source = "file:///demo.mp3").isQqTrack())
        assertFalse(cached.copy(id = "provider://subsonic/qq%3Ademo").isQqTrack())
    }

    @Test fun readsAndWritesUseTheSameQqTrack() = runBlocking {
        val calls = mutableListOf<String>()
        for (value in listOf(null, false, true)) {
            val result = qqFavoriteRequest(track, value, methods) { method, args ->
                calls += method
                when (method) {
                    "checkLogin" -> { assertTrue(args.isEmpty()); login }
                    "isTrackLiked" -> { assertEquals(listOf(track), args.toList()); JsonPrimitive(true) }
                    "likeTrack" -> { assertEquals(listOf(track, JsonPrimitive(value)), args.toList()); JsonPrimitive(true) }
                    else -> error(method)
                }
            }
            assertEquals(value ?: true, result)
        }
        assertEquals(listOf("checkLogin", "isTrackLiked", "checkLogin", "likeTrack", "checkLogin", "likeTrack"), calls)
    }

    @Test fun olderPluginReadsLikedPlaylistButDoesNotPretendToWrite() = runBlocking {
        val old = listOf("fetchPlaylistTracks")
        assertTrue(qqFavoriteRequest(track, null, old) { method, args ->
            if (method == "checkLogin") login else {
                assertEquals("fetchPlaylistTracks", method)
                assertEquals(buildJsonArray { add("liked"); add(false) }, args)
                buildJsonArray { addJsonObject { put("id", "qq:alternate"); put("providerSongId", 77) } }
            }
        })
        val failure = runCatching {
            qqFavoriteRequest(track, false, old) { method, _ -> assertEquals("checkLogin", method); login }
        }.exceptionOrNull()
        assertTrue(failure?.message.orEmpty().contains("更新 QQ 音乐音源"))
    }

    @Test fun missingLoginOrUnconfirmedWriteCannotSucceed() = runBlocking {
        val signedOut = runCatching {
            qqFavoriteRequest(track, true, methods) { method, _ ->
                assertEquals("checkLogin", method)
                buildJsonObject { put("loggedIn", false) }
            }
        }.exceptionOrNull()
        assertTrue(signedOut?.message.orEmpty().contains("登录 QQ 音乐"))
        val rejected = runCatching {
            qqFavoriteRequest(track, true, methods) { method, _ -> if (method == "checkLogin") login else JsonPrimitive(false) }
        }.exceptionOrNull()
        assertTrue(rejected?.message.orEmpty().contains("未确认"))
    }
}
