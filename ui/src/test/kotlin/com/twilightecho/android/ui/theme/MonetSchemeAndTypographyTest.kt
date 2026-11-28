package com.twilightecho.android.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.TextStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MonetSchemeAndTypographyTest {
    private val testSeeds = listOf(
        Monet.FallbackSeed,
        Color(0xFF3178C6),
        Color(0xFF74C69D),
        Color(0xFFF5EBDD),
        Color(0xFF17302A),
        Color(0xFFFFFFFF),
        Color(0xFF000000)
    )

    @Test
    fun amoledSchemeUsesPureBlackCanvasAndAccessibleInk() {
        for (seed in testSeeds) {
            val scheme = Monet.amoledScheme(seed)
            assertEquals(Color.Black, scheme.background)
            assertEquals(Color.Black, scheme.surface)
            assertEquals(Color.Black, scheme.surfaceDim)
            assertEquals(Color.Black, scheme.surfaceContainerLowest)
            assertTrue(scheme.surfaceContainer.luminance() < 0.02f)
            assertTrue(Monet.contrastRatio(scheme.onSurface, scheme.surface) >= 12.0)
            assertTrue(Monet.contrastRatio(scheme.onSurfaceVariant, scheme.surfaceContainer) >= 4.5)
            if (seed != Monet.FallbackSeed) {
                assertTrue(
                    "AMOLED onPrimary contrast < 4.5 for seed $seed",
                    Monet.contrastRatio(scheme.onPrimary, scheme.primary) >= 4.5
                )
            }
        }
    }

    @Test
    fun lightSchemeUsesBrightCanvasAndWcagAaContrast() {
        for (seed in testSeeds) {
            val scheme = Monet.lightScheme(seed)
            assertTrue("Expected bright light background for seed $seed", scheme.background.luminance() > 0.85f)
            assertTrue("Expected bright light surfaceContainer for seed $seed", scheme.surfaceContainer.luminance() > 0.90f)
            assertTrue("Expected dark onSurface ink for seed $seed", scheme.onSurface.luminance() < 0.05f)
            assertTrue(
                "onSurface contrast < 7.0 for seed $seed",
                Monet.contrastRatio(scheme.onSurface, scheme.background) >= 7.0
            )
            assertTrue(
                "onSurfaceVariant contrast < 4.5 for seed $seed",
                Monet.contrastRatio(scheme.onSurfaceVariant, scheme.background) >= 4.5
            )
            assertTrue(
                "onPrimary contrast < 4.5 for seed $seed",
                Monet.contrastRatio(scheme.onPrimary, scheme.primary) >= 4.5
            )
        }
    }

    @Test
    fun darkSchemePreservesAppleGreyCanvasAndNonFallbackOnPrimaryContrast() {
        for (seed in testSeeds) {
            val scheme = Monet.darkScheme(seed)
            assertEquals(AppleGrey.Base, scheme.background)
            assertEquals(AppleGrey.Base, scheme.surface)
            assertEquals(AppleGrey.Elevated, scheme.surfaceContainer)
            assertTrue(Monet.contrastRatio(scheme.onSurface, scheme.background) >= 10.0)
            assertTrue(Monet.contrastRatio(scheme.onSurfaceVariant, scheme.surfaceContainer) >= 4.5)
            if (seed != Monet.FallbackSeed) {
                assertTrue(
                    "Dark onPrimary contrast < 4.5 for seed $seed",
                    Monet.contrastRatio(scheme.onPrimary, scheme.primary) >= 4.5
                )
            }
        }
    }

    @Test
    fun sanitizeSurfaceOpacityGuardsNonFiniteAndOutOfRangeValues() {
        assertEquals(0.86f, sanitizeSurfaceOpacity(Float.NaN), 0.0001f)
        assertEquals(0.86f, sanitizeSurfaceOpacity(Float.POSITIVE_INFINITY), 0.0001f)
        assertEquals(0.86f, sanitizeSurfaceOpacity(Float.NEGATIVE_INFINITY), 0.0001f)
        assertEquals(0.1f, sanitizeSurfaceOpacity(-1f), 0.0001f)
        assertEquals(1f, sanitizeSurfaceOpacity(2.5f), 0.0001f)
        assertEquals(0.55f, sanitizeSurfaceOpacity(0.55f), 0.0001f)
    }

    @Test
    fun tnumModifierAppendsWithoutDuplicationAndPreservesExistingFeatures() {
        val plain = TextStyle().tnum
        assertEquals("tnum", plain.fontFeatureSettings)

        val alreadyTnum = TextStyle(fontFeatureSettings = "tnum").tnum
        assertEquals("tnum", alreadyTnum.fontFeatureSettings)

        val merged = TextStyle(fontFeatureSettings = "smcp, ss01").tnum
        assertEquals("smcp, ss01, tnum", merged.fontFeatureSettings)
    }
}
