package com.twilightecho.android.playbackhost

import com.twilightecho.android.coreclient.CoreSnapshot
import com.twilightecho.android.coreclient.CoreTrackView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PhoneLyricsResolverTest {
    @Test fun lookupRetriesOnReentrySourceOrPluginChangeButNotOnItsOwnImport() {
        val track = CoreTrackView("provider://qq/qq%3Amid", title = "Song", source = "provider://qq/qq%3Amid?t=a")
        val current = CoreSnapshot(epoch = "local", sequence = 1, track = track)
        val imported = current.copy(sequence = 2, lyricsRevision = 1, lyricsContentRevision = 1)
        val plugins = mapOf("com.twilightecho.provider.qqmusic" to "0.4.6")
        val key = lyricsLookupKey(current, plugins)
        assertEquals(key, lyricsLookupKey(imported, plugins))
        assertNotEquals(key, lyricsLookupKey(current.copy(track = track.copy(id = "next")), plugins))
        assertNotEquals(key, lyricsLookupKey(current.copy(track = track.copy(source = null)), plugins))
        assertNotEquals(key, lyricsLookupKey(current, plugins.mapValues { "0.4.5" }))
    }
}
