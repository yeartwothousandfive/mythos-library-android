package com.mythos.library

import androidx.compose.ui.graphics.Color
import com.mythos.library.core.crypto.AuthSession
import com.mythos.library.core.ui.theme.MythosDarkColorScheme
import com.mythos.library.core.ui.theme.MythosLightColorScheme
import com.mythos.library.core.ui.theme.MythosPalette
import com.mythos.library.feature.reader.ReaderTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

class BrandThemeTest {
    @Test
    fun brandPaletteMatchesCanonicalHexValues() {
        assertEquals(Color(0xFFD8A164), MythosPalette.GoldenEmber)
        assertEquals(Color(0xFF9F5437), MythosPalette.AncientCopper)
        assertEquals(Color(0xFF25424B), MythosPalette.MysticTeal)
        assertEquals(Color(0xFF141E25), MythosPalette.VoidNight)
        assertEquals(Color(0xFF6B7280), MythosPalette.StoneGray)
        assertEquals(Color(0xFFE5D5B8), MythosPalette.Parchment)
    }

    @Test
    fun authSessionDefaultsToMythosBrandPalette() {
        assertFalse(AuthSession().dynamicColorEnabled)
    }

    @Test
    fun darkColorSchemeMeetsWcagAaContrast() {
        assertEquals(MythosPalette.VoidNight, MythosDarkColorScheme.background)
        assertEquals(MythosPalette.Parchment, MythosDarkColorScheme.onBackground)
        assertEquals(MythosPalette.GoldenEmber, MythosDarkColorScheme.primary)
        assertEquals(MythosPalette.AncientCopper, MythosDarkColorScheme.secondaryContainer)
        assertEquals(MythosPalette.MysticTeal, MythosDarkColorScheme.tertiaryContainer)
        assertEquals(MythosPalette.StoneGray, MythosDarkColorScheme.outline)

        val pairs =
            listOf(
                "onPrimary/primary" to (MythosDarkColorScheme.onPrimary to MythosDarkColorScheme.primary),
                "onPrimaryContainer/primaryContainer" to
                    (MythosDarkColorScheme.onPrimaryContainer to MythosDarkColorScheme.primaryContainer),
                "onSecondary/secondary" to (MythosDarkColorScheme.onSecondary to MythosDarkColorScheme.secondary),
                "onSecondaryContainer/secondaryContainer" to
                    (MythosDarkColorScheme.onSecondaryContainer to MythosDarkColorScheme.secondaryContainer),
                "onTertiary/tertiary" to (MythosDarkColorScheme.onTertiary to MythosDarkColorScheme.tertiary),
                "onTertiaryContainer/tertiaryContainer" to
                    (MythosDarkColorScheme.onTertiaryContainer to MythosDarkColorScheme.tertiaryContainer),
                "onBackground/background" to (MythosDarkColorScheme.onBackground to MythosDarkColorScheme.background),
                "onSurface/surface" to (MythosDarkColorScheme.onSurface to MythosDarkColorScheme.surface),
                "onSurfaceVariant/surface" to (MythosDarkColorScheme.onSurfaceVariant to MythosDarkColorScheme.surface),
                "onSurfaceVariant/surfaceContainerHigh" to
                    (MythosDarkColorScheme.onSurfaceVariant to MythosDarkColorScheme.surfaceContainerHigh),
                "primary/surface" to (MythosDarkColorScheme.primary to MythosDarkColorScheme.surface),
                "secondary/surface" to (MythosDarkColorScheme.secondary to MythosDarkColorScheme.surface),
                "tertiary/surface" to (MythosDarkColorScheme.tertiary to MythosDarkColorScheme.surface),
                "onError/error" to (MythosDarkColorScheme.onError to MythosDarkColorScheme.error),
                "onErrorContainer/errorContainer" to
                    (MythosDarkColorScheme.onErrorContainer to MythosDarkColorScheme.errorContainer),
            )

        pairs.forEach { (label, pair) ->
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue("Dark $label contrast too low: $ratio", ratio >= 4.5)
        }
    }

    @Test
    fun lightColorSchemeMeetsWcagAaContrast() {
        assertEquals(MythosPalette.VoidNight, MythosLightColorScheme.onBackground)
        assertEquals(MythosPalette.AncientCopper, MythosLightColorScheme.secondary)
        assertEquals(MythosPalette.MysticTeal, MythosLightColorScheme.tertiary)
        assertEquals(MythosPalette.StoneGray, MythosLightColorScheme.outline)

        val pairs =
            listOf(
                "onPrimary/primary" to (MythosLightColorScheme.onPrimary to MythosLightColorScheme.primary),
                "onPrimaryContainer/primaryContainer" to
                    (MythosLightColorScheme.onPrimaryContainer to MythosLightColorScheme.primaryContainer),
                "onSecondary/secondary" to (MythosLightColorScheme.onSecondary to MythosLightColorScheme.secondary),
                "onSecondaryContainer/secondaryContainer" to
                    (MythosLightColorScheme.onSecondaryContainer to MythosLightColorScheme.secondaryContainer),
                "onTertiary/tertiary" to (MythosLightColorScheme.onTertiary to MythosLightColorScheme.tertiary),
                "onTertiaryContainer/tertiaryContainer" to
                    (MythosLightColorScheme.onTertiaryContainer to MythosLightColorScheme.tertiaryContainer),
                "onBackground/background" to (MythosLightColorScheme.onBackground to MythosLightColorScheme.background),
                "onSurface/surface" to (MythosLightColorScheme.onSurface to MythosLightColorScheme.surface),
                "onSurfaceVariant/surface" to
                    (MythosLightColorScheme.onSurfaceVariant to MythosLightColorScheme.surface),
                "primary/surface" to (MythosLightColorScheme.primary to MythosLightColorScheme.surface),
                "secondary/surface" to (MythosLightColorScheme.secondary to MythosLightColorScheme.surface),
                "tertiary/surface" to (MythosLightColorScheme.tertiary to MythosLightColorScheme.surface),
                "onError/error" to (MythosLightColorScheme.onError to MythosLightColorScheme.error),
                "onErrorContainer/errorContainer" to
                    (MythosLightColorScheme.onErrorContainer to MythosLightColorScheme.errorContainer),
            )

        pairs.forEach { (label, pair) ->
            val ratio = contrastRatio(pair.first, pair.second)
            assertTrue("Light $label contrast too low: $ratio", ratio >= 4.5)
        }
    }

    @Test
    fun readerThemesAlignWithBrandPaletteAndMeetWcagAaa() {
        assertEquals(0xFF141E25L, ReaderTheme.DARK.bgArgb)
        assertEquals(0xFFE5D5B8L, ReaderTheme.DARK.fgArgb)
        assertEquals(0xFFE5D5B8L, ReaderTheme.SEPIA.bgArgb)
        assertEquals(0xFF141E25L, ReaderTheme.SEPIA.fgArgb)

        ReaderTheme.entries.forEach { theme ->
            val ratio = contrastRatio(Color(theme.fgArgb), Color(theme.bgArgb))
            assertTrue("ReaderTheme.${theme.name} contrast below AAA: $ratio", ratio >= 7.0)
        }
    }

    @Test
    fun designTokensMeetAccessibilityAndMotionInvariants() {
        assertTrue(
            "Touch target token must be >= 48dp",
            com.mythos.library.core.ui.theme.MythosSpacing.touchTarget.value >= 48f,
        )
        assertTrue(
            "Exit motion should be faster than standard enter motion",
            com.mythos.library.core.ui.theme.MythosMotion.EXIT_MS <
                com.mythos.library.core.ui.theme.MythosMotion.STANDARD_MS,
        )
        // Audiobook Listen accent foreground/background pairs (dark: VoidNight on GoldenEmber,
        // light: White on AncientCopper)
        val darkAccentContrast = contrastRatio(MythosPalette.VoidNight, MythosPalette.GoldenEmber)
        val lightAccentContrast = contrastRatio(Color.White, MythosPalette.AncientCopper)
        assertTrue("Dark audiobook accent contrast below AA: $darkAccentContrast", darkAccentContrast >= 4.5)
        assertTrue("Light audiobook accent contrast below AA: $lightAccentContrast", lightAccentContrast >= 4.5)
    }

    private fun relativeLuminance(color: Color): Double {
        fun linearize(channel: Float): Double {
            val c = channel.toDouble()
            return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linearize(color.red) +
            0.7152 * linearize(color.green) +
            0.0722 * linearize(color.blue)
    }

    private fun contrastRatio(
        fg: Color,
        bg: Color,
    ): Double {
        val l1 = relativeLuminance(fg)
        val l2 = relativeLuminance(bg)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}
