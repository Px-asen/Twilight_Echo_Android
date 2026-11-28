package com.twilightecho.android.feature.player

import com.twilightecho.android.coreclient.CoreLyricLine
import com.twilightecho.android.coreclient.CoreLyricWord
import com.twilightecho.android.coreclient.ThemeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsWipeAndOffsetTest {
    @Test
    fun mapWordsToTextRangesAlignsCjkAndSpacedEnglishWords() {
        val cjkWords = listOf(
            CoreLyricWord(1000L, 1400L, "暮"),
            CoreLyricWord(1400L, 1800L, "色"),
            CoreLyricWord(1800L, 2500L, "回响")
        )
        val cjkRanges = mapWordsToTextRanges("暮色回响", cjkWords)
        assertEquals(3, cjkRanges.size)
        assertEquals(LyricWordRange(0, 1, 1000L, 1400L), cjkRanges[0])
        assertEquals(LyricWordRange(1, 2, 1400L, 1800L), cjkRanges[1])
        assertEquals(LyricWordRange(2, 4, 1800L, 2500L), cjkRanges[2])

        val spacedWords = listOf(
            CoreLyricWord(0L, 500L, "Hello"),
            CoreLyricWord(500L, 1000L, "world")
        )
        val spacedRanges = mapWordsToTextRanges("Hello world", spacedWords)
        assertEquals(LyricWordRange(0, 5, 0L, 500L), spacedRanges[0])
        assertEquals(LyricWordRange(6, 11, 500L, 1000L), spacedRanges[1])
    }

    @Test
    fun computeWordHighlightCharProgressInterpolatesSmoothly() {
        val ranges = mapWordsToTextRanges(
            "ABCD",
            listOf(
                CoreLyricWord(1000L, 2000L, "AB"),
                CoreLyricWord(2000L, 3000L, "CD")
            )
        )
        assertEquals(0f, computeWordHighlightCharProgress(ranges, 500L), 0.001f)
        assertEquals(1f, computeWordHighlightCharProgress(ranges, 1500L), 0.001f)
        assertEquals(2f, computeWordHighlightCharProgress(ranges, 2000L), 0.001f)
        assertEquals(3f, computeWordHighlightCharProgress(ranges, 2500L), 0.001f)
        assertEquals(4f, computeWordHighlightCharProgress(ranges, 3500L), 0.001f)
    }

    @Test
    fun computeEffectiveLyricIndexAppliesPositiveAndNegativeOffsets() {
        val lines = listOf(
            CoreLyricLine(1000L, "Line 1"),
            CoreLyricLine(5000L, "Line 2"),
            CoreLyricLine(10_000L, "Line 3")
        )
        assertEquals(-1, computeEffectiveLyricIndex(emptyList(), 5000L, 0L))
        assertEquals(-1, computeEffectiveLyricIndex(lines, 500L, 0L))
        assertEquals(0, computeEffectiveLyricIndex(lines, 500L, 500L))
        assertEquals(1, computeEffectiveLyricIndex(lines, 4600L, 500L))
        assertEquals(0, computeEffectiveLyricIndex(lines, 5200L, -500L))
    }

    @Test
    fun adjustAndFormatLyricOffsetClampsToThirtySeconds() {
        assertEquals(500L, adjustLyricOffsetMs(0L, 500L))
        assertEquals(-500L, adjustLyricOffsetMs(0L, -500L))
        assertEquals(30_000L, adjustLyricOffsetMs(29_800L, 500L))
        assertEquals(-30_000L, adjustLyricOffsetMs(-29_800L, -500L))

        assertEquals("0.0s", formatLyricOffsetLabel(0L))
        assertEquals("+0.5s", formatLyricOffsetLabel(500L))
        assertEquals("-0.5s", formatLyricOffsetLabel(-500L))
        assertEquals("+2.5s", formatLyricOffsetLabel(2500L))
    }

    @Test
    fun sanitizeRomanizationRejectsHiddenBlankAndLiteralNull() {
        assertNull(sanitizeRomanization("Yozora ni", showRomanization = false))
        assertNull(sanitizeRomanization("   ", showRomanization = true))
        assertNull(sanitizeRomanization("null", showRomanization = true))
        assertNull(sanitizeRomanization("NULL", showRomanization = true))
        assertEquals("Yozora ni", sanitizeRomanization("  Yozora ni  ", showRomanization = true))
    }

    @Test
    fun themeModeLabelsCoverAllFourModes() {
        val labels = ThemeMode.entries.map(::themeModeLabel).toSet()
        assertEquals(4, labels.size)
    }

    @Test
    fun zeroDurationAndInvertedWordTimestampsDoNotDivideByZeroOrRegress() {
        val ranges = mapWordsToTextRanges(
            "ABCDEF",
            listOf(
                CoreLyricWord(1000L, 1000L, "AB"),
                CoreLyricWord(2000L, 1500L, "CD"),
                CoreLyricWord(2000L, 3000L, "EF")
            )
        )
        assertEquals(LyricWordRange(0, 2, 1000L, 1000L), ranges[0])
        assertEquals(LyricWordRange(2, 4, 2000L, 2000L), ranges[1])
        assertEquals(LyricWordRange(4, 6, 2000L, 3000L), ranges[2])

        assertEquals(0f, computeWordHighlightCharProgress(ranges, 999L), 0.001f)
        assertEquals(2f, computeWordHighlightCharProgress(ranges, 1000L), 0.001f)
        assertEquals(2f, computeWordHighlightCharProgress(ranges, 1500L), 0.001f)
        assertEquals(5f, computeWordHighlightCharProgress(ranges, 2500L), 0.001f)

        val directInverted = listOf(LyricWordRange(0, 3, 2000L, 1200L))
        assertEquals(3f, computeWordHighlightCharProgress(directInverted, 2000L), 0.001f)
    }

    @Test
    fun mapWordsToTextRangesHandlesMissingCaseMismatchedAndRepeatedTokens() {
        val missingMiddle = mapWordsToTextRanges(
            "Hello world",
            listOf(
                CoreLyricWord(0L, 500L, "Hello"),
                CoreLyricWord(500L, 1000L, "MISSING_VERY_LONG_TOKEN"),
                CoreLyricWord(1000L, 1500L, "world")
            )
        )
        assertEquals(LyricWordRange(0, 5, 0L, 500L), missingMiddle[0])
        assertEquals(LyricWordRange(5, 5, 500L, 1000L), missingMiddle[1])
        assertEquals(LyricWordRange(6, 11, 1000L, 1500L), missingMiddle[2])

        val caseMismatched = mapWordsToTextRanges(
            "Hello World",
            listOf(
                CoreLyricWord(0L, 500L, "hello"),
                CoreLyricWord(500L, 1000L, "WORLD")
            )
        )
        assertEquals(LyricWordRange(0, 5, 0L, 500L), caseMismatched[0])
        assertEquals(LyricWordRange(6, 11, 500L, 1000L), caseMismatched[1])

        val repeated = mapWordsToTextRanges(
            "la la la",
            listOf(
                CoreLyricWord(0L, 200L, "la"),
                CoreLyricWord(200L, 400L, "la"),
                CoreLyricWord(400L, 600L, "la")
            )
        )
        assertEquals(LyricWordRange(0, 2, 0L, 200L), repeated[0])
        assertEquals(LyricWordRange(3, 5, 200L, 400L), repeated[1])
        assertEquals(LyricWordRange(6, 8, 400L, 600L), repeated[2])
    }

    @Test
    fun computeEffectiveLyricIndexHandlesThirtySecondOffsetBoundaries() {
        val lines = listOf(
            CoreLyricLine(10_000L, "Early"),
            CoreLyricLine(40_000L, "Middle"),
            CoreLyricLine(70_000L, "Late")
        )
        val maxPositive = adjustLyricOffsetMs(29_500L, 5_000L)
        val maxNegative = adjustLyricOffsetMs(-29_500L, -5_000L)
        assertEquals(30_000L, maxPositive)
        assertEquals(-30_000L, maxNegative)

        assertEquals(0, computeEffectiveLyricIndex(lines, 9_999L, maxPositive))
        assertEquals(1, computeEffectiveLyricIndex(lines, 10_000L, maxPositive))
        assertEquals(2, computeEffectiveLyricIndex(lines, 40_000L, maxPositive))

        assertEquals(-1, computeEffectiveLyricIndex(lines, 39_999L, maxNegative))
        assertEquals(0, computeEffectiveLyricIndex(lines, 40_000L, maxNegative))
        assertEquals(1, computeEffectiveLyricIndex(lines, 70_000L, maxNegative))
    }

    @Test
    fun mapWordsToTextRangesTrimsLeadingAndTrailingWhitespaceTokens() {
        val trimmedRanges = mapWordsToTextRanges(
            "Hello World!",
            listOf(
                CoreLyricWord(0L, 500L, "  Hello "),
                CoreLyricWord(500L, 1000L, "\tworld\t")
            )
        )
        assertEquals(LyricWordRange(0, 5, 0L, 500L), trimmedRanges[0])
        assertEquals(LyricWordRange(6, 11, 500L, 1000L), trimmedRanges[1])

        val whitespaceUnmatched = mapWordsToTextRanges(
            "Helloworld",
            listOf(
                CoreLyricWord(0L, 300L, "Hello"),
                CoreLyricWord(300L, 500L, "   "),
                CoreLyricWord(500L, 900L, "world")
            )
        )
        assertEquals(LyricWordRange(0, 5, 0L, 300L), whitespaceUnmatched[0])
        assertEquals(LyricWordRange(5, 5, 300L, 500L), whitespaceUnmatched[1])
        assertEquals(LyricWordRange(5, 10, 500L, 900L), whitespaceUnmatched[2])
    }

    @Test
    fun mixedBidiLtrBaseLineKeepsCompletedAndUpcomingRunsIsolated() {
        val text = "Hello مرحبا world"
        val runs = splitDirectionalRuns(0, text.length) { idx -> idx in 6 until 11 }
        assertEquals(
            listOf(
                LyricDirectionalRun(0, 6, isRtl = false),
                LyricDirectionalRun(6, 11, isRtl = true),
                LyricDirectionalRun(11, 17, isRtl = false)
            ),
            runs
        )

        val midRtlProgress = 8.5f
        assertEquals(
            LyricRunStatus.COMPLETED,
            classifyDirectionalRun(runs[0].startChar, runs[0].endChar, midRtlProgress)
        )
        assertEquals(
            LyricRunStatus.ACTIVE,
            classifyDirectionalRun(runs[1].startChar, runs[1].endChar, midRtlProgress)
        )
        assertEquals(
            LyricRunStatus.UPCOMING,
            classifyDirectionalRun(runs[2].startChar, runs[2].endChar, midRtlProgress)
        )

        val rtlStops = computeWipeMaskStops(
            wipeX = 170f,
            maskLeft = 120f,
            maskRight = 220f,
            featherPx = 18f,
            isRtl = true
        )
        assertEquals(0.48f, rtlStops.stopStart, 0.001f)
        assertEquals(0.68f, rtlStops.stopEnd, 0.001f)

        val boundaryProgress = 6.0f
        assertEquals(LyricRunStatus.COMPLETED, classifyDirectionalRun(runs[0].startChar, runs[0].endChar, boundaryProgress))
        assertEquals(LyricRunStatus.UPCOMING, classifyDirectionalRun(runs[1].startChar, runs[1].endChar, boundaryProgress))
        assertEquals(LyricRunStatus.UPCOMING, classifyDirectionalRun(runs[2].startChar, runs[2].endChar, boundaryProgress))

        val lateLtrProgress = 13.5f
        assertEquals(LyricRunStatus.COMPLETED, classifyDirectionalRun(runs[0].startChar, runs[0].endChar, lateLtrProgress))
        assertEquals(LyricRunStatus.COMPLETED, classifyDirectionalRun(runs[1].startChar, runs[1].endChar, lateLtrProgress))
        assertEquals(LyricRunStatus.ACTIVE, classifyDirectionalRun(runs[2].startChar, runs[2].endChar, lateLtrProgress))
    }

    @Test
    fun mixedBidiRtlBaseLineKeepsCompletedAndUpcomingRunsIsolated() {
        val text = "مرحبا Hello بكم"
        val runs = splitDirectionalRuns(0, text.length) { idx -> idx !in 6 until 11 }
        assertEquals(
            listOf(
                LyricDirectionalRun(0, 6, isRtl = true),
                LyricDirectionalRun(6, 11, isRtl = false),
                LyricDirectionalRun(11, 15, isRtl = true)
            ),
            runs
        )

        val midLtrProgress = 8.5f
        assertEquals(
            LyricRunStatus.COMPLETED,
            classifyDirectionalRun(runs[0].startChar, runs[0].endChar, midLtrProgress)
        )
        assertEquals(
            LyricRunStatus.ACTIVE,
            classifyDirectionalRun(runs[1].startChar, runs[1].endChar, midLtrProgress)
        )
        assertEquals(
            LyricRunStatus.UPCOMING,
            classifyDirectionalRun(runs[2].startChar, runs[2].endChar, midLtrProgress)
        )

        val ltrStops = computeWipeMaskStops(
            wipeX = 150f,
            maskLeft = 100f,
            maskRight = 200f,
            featherPx = 18f,
            isRtl = false
        )
        assertEquals(0.32f, ltrStops.stopStart, 0.001f)
        assertEquals(0.52f, ltrStops.stopEnd, 0.001f)
    }

    @Test
    fun directionalRunHelpersHandleEmptyAndNonFiniteInputs() {
        assertEquals(emptyList<LyricDirectionalRun>(), splitDirectionalRuns(5, 5) { false })
        assertEquals(emptyList<LyricDirectionalRun>(), splitDirectionalRuns(5, 3) { true })

        assertEquals(WipeMaskStops(0f, 0f), computeWipeMaskStops(50f, 100f, 100f, 18f, isRtl = true))

        val nanStops = computeWipeMaskStops(Float.NaN, 0f, 100f, 18f, isRtl = false)
        assertTrue(nanStops.stopStart.isFinite() && nanStops.stopEnd.isFinite())
        assertTrue(nanStops.stopStart in 0f..1f && nanStops.stopEnd in nanStops.stopStart..1f)

        val edgeLtr = computeWipeMaskStops(-20f, 0f, 100f, 18f, isRtl = false)
        assertTrue(edgeLtr.stopStart in 0f..1f && edgeLtr.stopEnd in edgeLtr.stopStart..1f)

        val edgeRtl = computeWipeMaskStops(120f, 0f, 100f, 18f, isRtl = true)
        assertTrue(edgeRtl.stopStart in 0f..1f && edgeRtl.stopEnd in edgeRtl.stopStart..1f)
    }
}
