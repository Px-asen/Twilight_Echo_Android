package com.twilightecho.android.adapters.db

import com.github.promeg.pinyinhelper.Pinyin
import com.twilightecho.android.coreclient.CoreTrackView
import java.util.Locale

data class PinyinTokens(
    val spaced: String,
    val joined: String,
    val initials: String
) {
    val combinedFts: String
        get() = listOf(spaced, joined).filter { it.isNotBlank() }.distinct().joinToString(" ")
}

/**
 * Generates Chinese Pinyin full-spelling (spaced + joined) and initial-letter tokens using TinyPinyin,
 * plus pure-Kotlin query matching and A-Z / Pinyin initial fast-scroll classification.
 */
object PinyinSearchHelper {

    fun toPinyinTokens(text: String?): PinyinTokens {
        val raw = text?.trim().orEmpty()
        if (raw.isEmpty()) return PinyinTokens("", "", "")

        val spacedParts = mutableListOf<String>()
        val joinedBuilder = StringBuilder()
        val cjkRunJoined = mutableListOf<String>()
        val cjkRunBuilder = StringBuilder()
        val initialBuilder = StringBuilder()
        val asciiWordBuilder = StringBuilder()

        fun flushAsciiWord() {
            if (asciiWordBuilder.isEmpty()) return
            val word = asciiWordBuilder.toString().lowercase(Locale.ROOT)
            spacedParts += word
            joinedBuilder.append(word)
            cjkRunJoined += word
            initialBuilder.append(word[0])
            asciiWordBuilder.clear()
        }

        fun flushCjkRun() {
            if (cjkRunBuilder.isNotEmpty()) {
                cjkRunJoined += cjkRunBuilder.toString()
                cjkRunBuilder.clear()
            }
        }

        for (ch in raw) {
            when {
                Pinyin.isChinese(ch) -> {
                    flushAsciiWord()
                    val py = Pinyin.toPinyin(ch).lowercase(Locale.ROOT).trim()
                    if (py.isNotEmpty()) {
                        spacedParts += py
                        joinedBuilder.append(py)
                        cjkRunBuilder.append(py)
                        initialBuilder.append(py[0])
                    }
                }
                ch.isLetterOrDigit() -> {
                    flushCjkRun()
                    asciiWordBuilder.append(ch)
                }
                else -> {
                    flushAsciiWord()
                    flushCjkRun()
                }
            }
        }
        flushAsciiWord()
        flushCjkRun()

        val spaced = spacedParts.joinToString(" ")
        val joinedCandidates = linkedSetOf<String>()
        if (joinedBuilder.isNotEmpty()) joinedCandidates += joinedBuilder.toString()
        if (cjkRunJoined.isNotEmpty()) joinedCandidates += cjkRunJoined.joinToString(" ")
        val initials = initialBuilder.toString()
        return PinyinTokens(
            spaced = spaced,
            joined = joinedCandidates.joinToString(" "),
            initials = initials
        )
    }

    /**
     * Single uppercase A-Z initial for fast-scroll index bars (using Pinyin initial for leading Hanzi),
     * or '#' for digits/symbols/blank.
     */
    fun initialLetterOf(text: String?): Char {
        val trimmed = text?.trim().orEmpty()
        for (ch in trimmed) {
            if (Pinyin.isChinese(ch)) {
                val py = Pinyin.toPinyin(ch).trim()
                val first = py.firstOrNull()?.uppercaseChar()
                if (first != null && first in 'A'..'Z') return first
            }
            if (ch in 'a'..'z' || ch in 'A'..'Z') {
                return ch.uppercaseChar()
            }
            if (ch.isDigit()) return '#'
        }
        return '#'
    }

    /**
     * Matches [query] against [track] via direct substring, Pinyin full spelling (spaced or joined),
     * or Pinyin initial letters across title, artist, album, albumArtist, genre, and relativePath.
     */
    fun matchesQuery(track: CoreTrackView, query: String): Boolean {
        val normalized = query.trim().lowercase(Locale.ROOT)
        if (normalized.isEmpty()) return true
        val compactQuery = normalized.filter { it.isLetterOrDigit() }

        val candidates = buildList {
            add(track.title)
            add(track.artist)
            addAll(track.artists)
            add(track.album)
            track.albumArtist?.let(::add)
            track.genre?.let(::add)
            track.relativePath?.let(::add)
        }

        for (field in candidates) {
            if (field.isBlank()) continue
            val lower = field.lowercase(Locale.ROOT)
            if (normalized in lower) return true
            if (compactQuery.isEmpty()) continue

            val tokens = toPinyinTokens(field)
            if (normalized in tokens.spaced || normalized in tokens.joined) return true
            val denseJoined = tokens.spaced.replace(" ", "")
            if (compactQuery in denseJoined) return true
            if (compactQuery in tokens.initials) return true
        }
        return false
    }

    /**
     * Converts user search input into a safe FTS4 MATCH expression with prefix '*' on each token.
     * Returns null if there are no indexable tokens.
     */
    fun buildFtsMatchQuery(query: String): String? {
        val rawTokens = mutableListOf<String>()
        val current = StringBuilder()
        for (ch in query.trim().lowercase(Locale.ROOT)) {
            if (ch.isLetterOrDigit() || Pinyin.isChinese(ch)) {
                current.append(ch)
            } else if (current.isNotEmpty()) {
                rawTokens += current.toString()
                current.clear()
            }
        }
        if (current.isNotEmpty()) rawTokens += current.toString()
        val safeTokens = rawTokens
            .map { it.replace("\"", "") }
            .filter { it.isNotEmpty() && it !in FTS_RESERVED_WORDS }
        if (safeTokens.isEmpty()) return null
        return safeTokens.joinToString(" ") { "$it*" }
    }

    private val FTS_RESERVED_WORDS = setOf("and", "or", "not", "near")
}
