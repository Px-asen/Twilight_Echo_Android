package com.twilightecho.android.feature.player

import com.twilightecho.android.coreclient.CoreErrorCode
import com.twilightecho.android.coreclient.CoreErrorView
import com.twilightecho.android.coreclient.CoreLyricLine
import com.twilightecho.android.coreclient.CoreOperatingMode
import com.twilightecho.android.coreclient.CoreSnapshot
import com.twilightecho.android.coreclient.CoreLyricsView
import com.twilightecho.android.coreclient.CoreResult
import com.twilightecho.android.coreclient.CoreTrackView
import com.twilightecho.android.plugins.ProviderLyrics
import com.twilightecho.android.plugins.providerLyricsResult
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test

class PlayerProgressTest {
    @Test fun bufferingKeepsPauseAvailableWithoutAdvancingThePlayingClock() {
        val buffering = PlayerUiState(isPlaying = false, playbackState = "buffering", displayedPositionSeconds = 12.5)
        assertTrue(buffering.playbackButtonPlaying)
        assertFalse(buffering.isPlaying)
        assertFalse(buffering.copy(requestedPlaying = false).playbackButtonPlaying)
        assertFalse(buffering.copy(playbackState = "paused").playbackButtonPlaying)
    }

    @Test fun bufferingNeverRollsBackTheDisplayedFractionButSeeksAndNewOccurrencesStillCan() {
        val before = PlayerUiState(anchorPositionSeconds = 12.0, displayedPositionSeconds = 12.25, isPlaying = true)
        val floor = bufferingProgressFloor(before, 12.05, "buffering", null, sameTimeline = true, seeking = false)
        assertEquals(12.25, floor!!, 0.0)
        val waiting = before.copy(anchorPositionSeconds = 12.05, displayedPositionSeconds = floor, isPlaying = false)
        assertEquals(floor, bufferingProgressFloor(waiting, 12.05, "buffering", floor, true, false))
        assertEquals(floor, bufferingProgressFloor(waiting, 12.15, "playing", floor, true, false))
        assertNull(bufferingProgressFloor(waiting, 12.3, "playing", floor, true, false))
        assertNull(bufferingProgressFloor(waiting, 2.0, "buffering", floor, true, false))
        assertNull(bufferingProgressFloor(waiting, 12.05, "buffering", floor, false, false))
        assertNull(bufferingProgressFloor(waiting, 12.05, "buffering", floor, true, true))
        assertNull(bufferingProgressFloor(waiting, 12.05, "paused", floor, true, false))
    }

    private val track = CoreTrackView("song", title = "暮色里的旋律", duration = 180.0)
    private val state = PlayerUiState(currentTrack = track, libraryTracks = listOf(track),
        currentLyrics = CoreLyricsView(track.id, lines = listOf(CoreLyricLine(0L, "第一句"), CoreLyricLine(1000L, "第二句"))))

    @Test fun clockAndLineTicksDoNotInvalidatePageContent() {
        val tick = state.copy(sequence = 20L, anchorMonotonicMs = 1000L, anchorPositionSeconds = 1.0,
            displayedPositionSeconds = 1.25, activeLyricIndex = 1)
        assertEquals(state.withoutProgressTicks(), tick.withoutProgressTicks())
        assertSame(state.libraryTracks, tick.withoutProgressTicks().libraryTracks)
        assertSame(state.currentLyrics, tick.withoutProgressTicks().currentLyrics)
        assertEquals("The presenter still retains its real clock", 1.25, tick.displayedPositionSeconds, 0.0)
        assertEquals(1, tick.activeLyricIndex)
    }

    @Test fun playbackContentChangesStillInvalidateThePage() {
        val content = state.withoutProgressTicks()
        listOf(state.copy(currentTrack = track.copy(title = "新曲目")), state.copy(isPlaying = true),
            state.copy(queueRevision = 2L), state.copy(currentLyrics = state.currentLyrics!!.copy(synced = false)),
            state.copy(isLyricsMode = true), state.copy(isImmersivePlayerOpen = true),
            state.copy(preferences = state.preferences.copy(lyrics = state.preferences.lyrics.copy(blurDp = 0f))))
            .forEach { assertNotEquals(content, it.withoutProgressTicks()) }
    }

    @Test fun pendingSeekHoldBlocksPreSeekSnapBackAndReleasesOnceEngineCatchesUp() {
        val hold = PendingSeekHold(
            request = 1L,
            source = "0:epoch-1",
            trackId = "song",
            targetSeconds = 120.0,
            anchorMonotonicMs = 1_000L
        )
        // Stale pre-seek snapshot arrives 100ms later at 15.2s -> must NOT snap back to 15.2s!
        val duringFlight = evaluatePendingSeekHold(
            hold = hold,
            source = "0:epoch-1",
            trackId = "song",
            incomingPositionSeconds = 15.2,
            durationSeconds = 180.0,
            isPlaying = true,
            playbackRate = 1.0,
            monoNowMs = 1_100L
        )
        assertNotNull(duringFlight.hold)
        assertEquals(120.1, duringFlight.displayedPositionSeconds, 0.001)

        // Even right after Seek RPC returns (settled = true), one late engine tick at 15.3s is still ignored.
        val settledHold = hold.copy(settled = true, settledAtMonotonicMs = 1_200L)
        val lateTick = evaluatePendingSeekHold(
            hold = settledHold,
            source = "0:epoch-1",
            trackId = "song",
            incomingPositionSeconds = 15.3,
            durationSeconds = 180.0,
            isPlaying = true,
            playbackRate = 1.0,
            monoNowMs = 1_250L
        )
        assertNotNull(lateTick.hold)
        assertEquals(120.25, lateTick.displayedPositionSeconds, 0.001)

        // Engine catches up at 120.4s -> hold releases cleanly to authoritative engine position.
        val caughtUp = evaluatePendingSeekHold(
            hold = settledHold,
            source = "0:epoch-1",
            trackId = "song",
            incomingPositionSeconds = 120.4,
            durationSeconds = 180.0,
            isPlaying = true,
            playbackRate = 1.0,
            monoNowMs = 1_450L
        )
        assertNull(caughtUp.hold)
        assertEquals(120.4, caughtUp.displayedPositionSeconds, 0.001)
    }

    @Test fun supersededCancelledPlaybackResultDoesNotSurfaceAsErrorBanner() {
        val superseded = CoreResult.Failure(
            CoreErrorView(CoreErrorCode.CANCELLED, "Playback request superseded"),
            epoch = "epoch-1"
        )
        val realFailure = CoreResult.Failure(
            CoreErrorView(CoreErrorCode.UNSUPPORTED_CAPABILITY, "此远程连接暂不支持该音源或操作"),
            epoch = "epoch-1"
        )
        assertFalse(shouldSurfaceCoreError(superseded))
        assertTrue(shouldSurfaceCoreError(realFailure))
    }

    @Test fun serializeLyricsViewToLrcPreservesBilingualTimestamps() {
        val view = CoreLyricsView(
            trackId = "desktop-stream:1",
            source = "sidecar",
            synced = true,
            lines = listOf(
                CoreLyricLine(1250L, "First line", "第一句"),
                CoreLyricLine(65000L, "Second line", "第二句")
            )
        )
        val (original, translation) = serializeLyricsViewToLrc(view)!!
        assertEquals("[00:01.250]First line\n[01:05.000]Second line", original)
        assertEquals("[00:01.250]第一句\n[01:05.000]第二句", translation)
    }

    @Test fun ncmImportKeepsOriginalAndOptionalTimedTranslationSeparate() {
        val original = "[00:01.250]First line\n[00:05.000]Second line"
        val translation = "[00:05.00]第二句"
        val result = Json.parseToJsonElement(
            """{"mobileLrc":"[00:01.250]First line\n[00:05.000]Second line","translatedLyrics":"[00:05.00]第二句"}"""
        )
        assertEquals(original to translation, ncmLyricsForImport(result, existing = null))
        for (missing in listOf("null", "\"\"", "\"   \"", "{}")) {
            val originalOnly = Json.parseToJsonElement(
                """{"mobileLrc":"[00:01.250]First line\n[00:05.000]Second line","translatedLyrics":$missing}"""
            )
            assertEquals(original to null, ncmLyricsForImport(originalOnly, existing = null))
        }
        assertNull(ncmLyricsForImport(Json.parseToJsonElement("""{"translatedLyrics":"[00:05.00]第二句"}"""), null))
    }

    @Test fun ncmTranslationBackfillRequiresTheSameOriginalAndTimeline() {
        val original = "[00:01.250]First line"
        val translation = "[00:01.25]第一句"
        val result = Json.parseToJsonElement("""{"mobileLrc":"$original","translatedLyrics":"$translation"}""")
        val line = CoreLyricLine(1250L, "First line")
        val cached = CoreLyricsView("provider://ncm/123", source = "imported", lines = listOf(line))
        assertEquals(original to translation, ncmLyricsForImport(result, cached))
        for (existing in listOf(
            cached.copy(source = "embedded"),
            cached.copy(synced = false),
            cached.copy(lines = listOf(line.copy(text = "Edited line"))),
            cached.copy(lines = listOf(line.copy(timeMs = 1270L))),
            cached.copy(lines = listOf(line.copy(translation = "已有译文"))),
            cached.copy(lines = listOf(line.copy(romanization = "Existing pronunciation")))
        )) {
            assertNull(ncmLyricsForImport(result, existing))
        }
        val originalOnly = Json.parseToJsonElement("""{"mobileLrc":"$original","translatedLyrics":null}""")
        assertNull(ncmLyricsForImport(originalOnly, cached))
    }

    @Test fun lookupRetriesOnReentrySourceOrPluginChangeButNotOnItsOwnImport() {
        val mode = CoreOperatingMode.StandaloneLocal
        val track = CoreTrackView("provider://qq/qq%3Amid", title = "Song", source = "provider://qq/qq%3Amid?t=a")
        val current = CoreSnapshot(epoch = "local", sequence = 1, track = track)
        val imported = current.copy(sequence = 2, lyricsRevision = 1, lyricsContentRevision = 1)
        val other = current.copy(track = track.copy(id = "next"))
        val plugins = mapOf("com.twilightecho.provider.qqmusic" to "0.4.6")
        val key = lyricsLookupKey(current, mode, plugins)
        assertEquals(key, lyricsLookupKey(imported, mode, plugins))
        assertNotEquals(key, lyricsLookupKey(other, mode, plugins))
        assertNotEquals(key, lyricsLookupKey(current.copy(track = track.copy(source = null)), mode, plugins))
        assertNotEquals(key, lyricsLookupKey(current, mode, plugins.mapValues { "0.4.5" }))
        val remote = CoreOperatingMode.RemoteDesktopCore("http://desktop")
        assertNotEquals(lyricsLookupKey(current, remote, plugins), lyricsLookupKey(imported, remote, plugins))
    }

    @Test fun emptyTimedRowsDoNotPreventTranslationOfCachedQqLyrics() {
        val cached = CoreLyricsView("provider://qq/qq%3Amid", source = "imported",
            lines = listOf(CoreLyricLine(53300L, "夕空")))
        val result = Json.parseToJsonElement(
            """{"lyrics":"[00:50.00]\n[00:53.30]夕空\n[01:00.00] ","translatedLyrics":"[00:53.30]晚霞"}"""
        )
        val lyrics = requireNotNull(providerLyricsResult(result))
        assertTrue(lyrics.canImportOver(cached))
        assertEquals("[00:53.300]晚霞", lyrics.translation)
    }

    @Test fun providerTranslationsBackfillOnlyMatchingOriginalOnlyLyrics() {
        val line = CoreLyricLine(1250L, "First line")
        val cached = CoreLyricsView("provider://qq/qq%3Amid", source = "imported", lines = listOf(line))
        val lyrics = ProviderLyrics("[00:01.250]First line", "[00:01.250]第一句")
        assertTrue(lyrics.canImportOver(null))
        assertTrue(lyrics.canImportOver(cached))
        assertFalse(lyrics.canImportOver(cached.copy(lines = listOf(line.copy(text = "Custom lyrics")))))
        assertFalse(lyrics.canImportOver(cached.copy(lines = listOf(line.copy(timeMs = 1300L)))))
        assertFalse(lyrics.canImportOver(cached.copy(lines = listOf(line.copy(translation = "User translation")))))
        assertFalse(lyrics.copy(translation = null).canImportOver(cached))
    }
}
