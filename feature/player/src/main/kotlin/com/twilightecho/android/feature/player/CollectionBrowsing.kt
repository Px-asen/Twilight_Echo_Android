package com.twilightecho.android.feature.player

import com.twilightecho.android.coreclient.CollectionSort
import com.twilightecho.android.coreclient.CollectionSortField
import com.twilightecho.android.coreclient.CoreTrackView
import java.text.Collator
import java.util.Locale

/** Stable sorting retains duplicate occurrences and searches title, artist and album together. */
internal fun browseCollection(tracks: List<CoreTrackView>, query: String, sort: CollectionSort): List<CoreTrackView> {
    val words = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
    val matches = if (words.isEmpty()) tracks else tracks.filter { track ->
        val text = "${track.title}\n${track.artist}\n${track.album}"
        words.all { text.contains(it, ignoreCase = true) }
    }
    if (sort.field == CollectionSortField.ORIGINAL) return if (sort.descending) matches.asReversed() else matches
    val collator = Collator.getInstance(Locale.CHINA).apply { strength = Collator.PRIMARY }
    val comparator = when (sort.field) {
        CollectionSortField.ADDED_AT -> Comparator<CoreTrackView> { a, b ->
            compareValues(a.addedAt ?: 0L, b.addedAt ?: 0L)
        }
        CollectionSortField.TRACK_NUMBER -> Comparator<CoreTrackView> { a, b ->
            val discCmp = compareValues(a.discNumber ?: 1, b.discNumber ?: 1)
            if (discCmp != 0) discCmp
            else {
                val trackCmp = compareValues(a.trackNumber ?: Int.MAX_VALUE, b.trackNumber ?: Int.MAX_VALUE)
                if (trackCmp != 0) trackCmp else collator.compare(a.title, b.title)
            }
        }
        CollectionSortField.YEAR -> Comparator<CoreTrackView> { a, b ->
            collator.compare(a.releaseDate.orEmpty(), b.releaseDate.orEmpty())
        }
        CollectionSortField.TITLE -> Comparator<CoreTrackView> { a, b -> collator.compare(a.title, b.title) }
        CollectionSortField.ARTIST -> Comparator<CoreTrackView> { a, b -> collator.compare(a.artist, b.artist) }
        CollectionSortField.ALBUM -> Comparator<CoreTrackView> { a, b -> collator.compare(a.album, b.album) }
        CollectionSortField.ORIGINAL -> Comparator<CoreTrackView> { _, _ -> 0 }
    }
    return matches.sortedWith(if (sort.descending) comparator.reversed() else comparator)
}

internal val StreamingDetail.isPlaylist: Boolean
    get() = collection?.kind == "playlist" || group == StreamingLibraryGroup.LIKED

internal fun streamingSortKey(account: String?, detail: StreamingDetail): String =
    "ncm:${account.orEmpty()}:${detail.key}"

internal fun localSortKey(collection: UiCollection) = "library:${collection.kind}:${collection.id}"
