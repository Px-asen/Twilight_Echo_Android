package com.twilightecho.android.playbackhost

import com.twilightecho.android.coreclient.*
import com.twilightecho.android.plugins.ProviderLyrics
import com.twilightecho.android.plugins.parseProviderSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

private const val NCM_PLUGIN_ID = "com.twilightecho.provider.ncm"
private val NCM_DIGITS_REGEX = Regex("^[0-9]+$")

/** One resolver for phone playback, including tracks started from the media notification. */
internal class PhoneLyricsResolver(private val playbackHost: AndroidPlaybackHost) {
    private val coreClient = playbackHost.phoneLibraryClient
    private fun ncmEnabled() = playbackHost.plugins.state.value.installed.any { it.id == NCM_PLUGIN_ID && it.enabled }

    suspend fun observe() {
        var epoch: String? = null
        combine(
            coreClient.snapshot.map { Triple(it?.track, it?.epoch, it?.lyricsRevision to it?.lyricsContentRevision) }.distinctUntilChanged(),
            playbackHost.plugins.state.map { state ->
                state.installed.filter { it.enabled }.associate { it.id to it.version }
            }.distinctUntilChanged()
        ) { snapshot, plugins -> snapshot to plugins }.collectLatest { (snapshot, plugins) ->
            if (epoch != snapshot.second) {
                attemptedAutoLyrics.clear()
                epoch = snapshot.second
            }
            snapshot.first?.let { resolveLyricsForTrack(it, plugins) }
        }
    }

    private val attemptedAutoLyrics: MutableSet<AutoLyricsAttempt> =
        java.util.Collections.synchronizedSet(LinkedHashSet())
    private data class AutoLyricsAttempt(
        val trackId: String,
        val ncmEnabled: Boolean,
        val providerVersions: Map<String, String>?
    )

    private suspend fun resolveLyricsForTrack(
        track: CoreTrackView,
        enabledPlugins: Map<String, String>
    ) {
        val existing = currentLyricsFor(track.id)
        val providerSource = track.source?.takeIf { parseProviderSource(it) != null }
        val ncmEnabled = NCM_PLUGIN_ID in enabledPlugins
        val ncmSongId = NcmFallbackUri.directSongId(track.source)
            ?: track.ncmSongId?.takeIf { it.matches(NCM_DIGITS_REGEX) }
        val ncmFallback = NcmFallbackUri.parse(track.source)
        if (existing != null) {
            if (!existing.canBackfillTranslation()) return
            if (providerSource == null && (!ncmEnabled || (ncmSongId == null && ncmFallback == null))) return
        }
        val attempt = AutoLyricsAttempt(track.id, ncmEnabled, enabledPlugins.takeIf { providerSource != null })
        if (!attemptedAutoLyrics.add(attempt)) return
        while (attemptedAutoLyrics.size > 256) {
            val first = synchronized(attemptedAutoLyrics) {
                attemptedAutoLyrics.firstOrNull()
            } ?: break
            attemptedAutoLyrics.remove(first)
        }

        try {
            if (providerSource != null) {
                if (!importProviderLyrics(track.id, providerSource) && existing == null) {
                    fetchBestEffortOnlineLyrics(track)
                }
            } else if (existing != null || track.source?.startsWith("provider://ncm/") == true) {
                if (ncmEnabled) {
                    val id = ncmSongId ?: ncmFallback?.let { playbackHost.resolveNcmFallbackMatch(it)?.ncmSongId }
                        ?.takeIf { it.matches(NCM_DIGITS_REGEX) }
                    if (id != null && importNcmLyricsById(track.id, id)) return
                }
                if (existing == null) fetchOnlineLyricsSilently(track.id)
            } else {
                loadMissingLyrics(track)
            }
        } catch (cancel: CancellationException) {
            attemptedAutoLyrics.remove(attempt)
            throw cancel
        }
    }

    private fun currentLyricsFor(trackId: String): CoreLyricsView? =
        coreClient.snapshot.value?.currentLyrics?.takeIf { it.trackId == trackId && it.lines.isNotEmpty() }

    private suspend fun importProviderLyrics(trackId: String, source: String): Boolean {
        return try {
            if (!isStillActiveLocalTrack(trackId)) return false
            val lyrics = playbackHost.plugins.providerLyrics(source) ?: return false
            if (!isStillActiveLocalTrack(trackId)) return false
            if (!lyrics.canImportOver(currentLyricsFor(trackId))) return false
            coreClient.importLrcLyrics(trackId, lyrics.original, lyrics.translation).isSuccess
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun loadMissingLyrics(track: CoreTrackView) {
        if (track.id.startsWith(DesktopMediaReference.PREFIX)) {
            val desktopView = try {
                playbackHost.resolveDesktopLyrics(track.id).getOrNull()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            val serialized = desktopView?.let(::serializeLyricsViewToLrc)
            if (serialized != null && isStillActiveLocalTrack(track.id)) {
                val (original, translation) = serialized
                if (coreClient.importLrcLyrics(track.id, original, translation).isSuccess) return
            }
        }
        fetchBestEffortOnlineLyrics(track)
    }

    private fun isStillActiveLocalTrack(trackId: String): Boolean =
        coreClient.snapshot.value?.track?.id == trackId

    private suspend fun importNcmLyricsById(trackId: String, ncmSongId: String): Boolean {
        return try {
            if (!isStillActiveLocalTrack(trackId)) return false
            val result = playbackHost.plugins.call(
                NCM_PLUGIN_ID,
                "getLyrics",
                buildJsonArray { add(buildJsonObject { put("ncmSongId", ncmSongId) }) }
            )
            if (!isStillActiveLocalTrack(trackId)) return false
            val (original, translation) = ncmLyricsForImport(result, currentLyricsFor(trackId)) ?: return false
            coreClient.importLrcLyrics(trackId, original, translation).isSuccess
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun fetchBestEffortOnlineLyrics(track: CoreTrackView) {
        if (!isStillActiveLocalTrack(track.id)) return
        if (ncmEnabled() && track.title.isNotBlank()) {
            val directNcmId = NcmFallbackUri.directSongId(track.source)
                ?: track.ncmSongId?.takeIf { it.matches(NCM_DIGITS_REGEX) }
            if (directNcmId != null && importNcmLyricsById(track.id, directNcmId)) return
            val matchedId = try {
                val matched = playbackHost.resolveNcmFallbackMatch(track)
                matched?.ncmSongId?.takeIf { it.matches(NCM_DIGITS_REGEX) }
                    ?: NcmFallbackUri.directSongId(matched?.source)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                null
            }
            if (!matchedId.isNullOrBlank() && importNcmLyricsById(track.id, matchedId)) return
        }
        fetchOnlineLyricsSilently(track.id)
    }

    private suspend fun fetchOnlineLyricsSilently(trackId: String) {
        if (!isStillActiveLocalTrack(trackId) || currentLyricsFor(trackId) != null) return
        try {
            coreClient.fetchOnlineLyrics(trackId)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) {
            // Silent when no online lyrics exist for this track.
        }
    }
}

private fun CoreLyricsView.canBackfillTranslation(): Boolean =
    source == "imported" && synced && lines.all {
        it.translation.isNullOrBlank() && it.words.isEmpty() && it.romanization.isNullOrBlank()
    }

fun ProviderLyrics.canImportOver(existing: CoreLyricsView?): Boolean =
    existing == null || (translation != null && existing.canBackfillTranslation() &&
        serializeLyricsViewToLrc(existing)?.first == original)

fun ncmLyricsForImport(result: JsonElement, existing: CoreLyricsView?): Pair<String, String?>? {
    val value = result as? JsonObject ?: return null
    fun lyrics(key: String) = (value[key] as? JsonPrimitive)
        ?.takeIf { it.isString }?.content?.trim()?.takeIf { it.isNotEmpty() }
    val original = lyrics("mobileLrc") ?: return null
    val translation = lyrics("translatedLyrics")
    // Cached provider lyrics and user imports share the same source marker.
    if (!ProviderLyrics(original, translation).canImportOver(existing)) return null
    return original to translation
}

fun serializeLyricsViewToLrc(view: CoreLyricsView): Pair<String, String?>? {
    if (view.lines.isEmpty()) return null
    if (!view.synced) {
        val original = view.lines.joinToString("\n") { it.text }.trim()
        if (original.isBlank()) return null
        val translation = if (view.lines.any { !it.translation.isNullOrBlank() }) {
            view.lines.joinToString("\n") { it.translation.orEmpty() }
        } else {
            null
        }
        return original to translation
    }
    var lastMs = -1L
    val origLines = ArrayList<String>(view.lines.size)
    val transLines = ArrayList<String>()
    for (line in view.lines) {
        val rawMs = line.timeMs.coerceAtLeast(0L)
        val safeMs = if (rawMs <= lastMs) lastMs + 1L else rawMs
        lastMs = safeMs
        val tag = formatLrcTimestamp(safeMs)
        val text = line.text.trim().ifEmpty { "…" }
        origLines.add("$tag$text")
        val trans = line.translation?.trim()
        if (!trans.isNullOrEmpty()) {
            transLines.add("$tag$trans")
        }
    }
    val original = origLines.joinToString("\n")
    val translation = transLines.takeIf { it.isNotEmpty() }?.joinToString("\n")
    return original to translation
}

private fun formatLrcTimestamp(ms: Long): String {
    val minutes = ms / 60_000L
    val seconds = (ms / 1_000L) % 60L
    val millis = ms % 1_000L
    return String.format(java.util.Locale.US, "[%02d:%02d.%03d]", minutes, seconds, millis)
}
