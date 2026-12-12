package com.twilightecho.android.adapters

import java.io.File
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SafeSessionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun recoveryClearsOnlyPlaybackAndKeepsPreviousCopy() = runBlocking {
        val dir = folder.root
        val input = """{"schema":"portable-core/1","session":{"track":1},"queues":[1],"tracks":[2],"playlists":[3],"bookmarks":{"v":4},"lyricsManagement":{"v":5},"sleepTimer":{"id":"t"}}"""
        AndroidSessionStoreAdapter(dir).save(input, null)
        val backup = File(dir, "backup")
        val safe = AndroidSessionStoreAdapter(dir, recoveryBackup = backup)
        val recovered = safe.load()!!
        val data = Json.parseToJsonElement(recovered.payloadJson).jsonObject
        assertEquals(JsonNull, data["session"])
        assertTrue(data.getValue("queues").jsonArray.isEmpty())
        assertFalse("sleepTimer" in data)
        for (key in listOf("tracks", "playlists", "bookmarks", "lyricsManagement")) {
            assertEquals(Json.parseToJsonElement(input).jsonObject[key], data[key])
        }
        assertEquals(input, AndroidSessionStoreAdapter(dir, "backup").load()!!.payloadJson)
        assertEquals(recovered, AndroidSessionStoreAdapter(dir).load())
        safe.save(input, recovered.revision)
        assertEquals(input, safe.load()!!.payloadJson)
    }
}
