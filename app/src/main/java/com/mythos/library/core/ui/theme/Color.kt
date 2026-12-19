package com.mythos.library.core.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Canonical Mythos Library Brand Kit colors.
 *
 * Mood & Feel: Timeless · Elegant · Mysterious | Knowledge · Discovery · Fantasy
 */
object MythosPalette {
    /** Primary Accent — Highlights, key elements */
    val GoldenEmber = Color(0xFFD8A164)

    /** Secondary Accent — Buttons, active states */
    val AncientCopper = Color(0xFF9F5437)

    /** Primary — Icons, links, accents */
    val MysticTeal = Color(0xFF25424B)

    /** Background — Base, surfaces */
    val VoidNight = Color(0xFF141E25)

    /** Neutral — Text, borders */
    val StoneGray = Color(0xFF6B7280)

    /** Text Highlight — Readable text, contrast */
    val Parchment = Color(0xFFE5D5B8)
}

/**
 * Extended brand tokens exposed via [MythosTheme.brandColors] alongside standard Material 3
 * [androidx.compose.material3.ColorScheme] roles. Components should prefer [androidx.compose.material3.MaterialTheme.colorScheme]
 * for general UI so Material You dynamic color works everywhere, and use [MythosBrandColors]
 * only for brand-specific accents or artwork.
 */
@Immutable
data class MythosBrandColors(
    val goldenEmber: Color = MythosPalette.GoldenEmber,
    val ancientCopper: Color = MythosPalette.AncientCopper,
    val mysticTeal: Color = MythosPalette.MysticTeal,
    val voidNight: Color = MythosPalette.VoidNight,
    val stoneGray: Color = MythosPalette.StoneGray,
    val parchment: Color = MythosPalette.Parchment,
    val isDynamicColorActive: Boolean = false,
)

val LocalMythosBrandColors = staticCompositionLocalOf { MythosBrandColors() }

/**
 * Mythos Library Dark Material 3 ColorScheme (Void Night & Golden Ember).
 * Every foreground/background pair meets or exceeds WCAG 2.1 AA contrast (>= 4.5:1).
 */
val MythosDarkColorScheme = darkColorScheme(
    primary = MythosPalette.GoldenEmber,
    onPrimary = Color(0xFF241605),
    primaryContainer = Color(0xFF4F3112),
    onPrimaryContainer = Color(0xFFF6E2C6),
    inversePrimary = Color(0xFF8B5A1F),

    secondary = Color(0xFFD98B6C),
    onSecondary = Color(0xFF2D1207),
    secondaryContainer = MythosPalette.AncientCopper,
    onSecondaryContainer = Color(0xFFFFF4EE),

    tertiary = Color(0xFF7FAAB8),
    onTertiary = Color(0xFF0A242C),
    tertiaryContainer = MythosPalette.MysticTeal,
    onTertiaryContainer = Color(0xFFCDE5EE),

    background = MythosPalette.VoidNight,
    onBackground = MythosPalette.Parchment,
    surface = MythosPalette.VoidNight,
    onSurface = MythosPalette.Parchment,
    surfaceVariant = Color(0xFF22333E),
    onSurfaceVariant = Color(0xFFA6B0B8),
    surfaceTint = MythosPalette.GoldenEmber,

    surfaceDim = Color(0xFF0E161B),
    surfaceBright = Color(0xFF2D3F4B),
    surfaceContainerLowest = Color(0xFF0E161B),
    surfaceContainerLow = Color(0xFF18242C),
    surfaceContainer = Color(0xFF1D2B35),
    surfaceContainerHigh = Color(0xFF23333E),
    surfaceContainerHighest = Color(0xFF2A3D49),

    inverseSurface = MythosPalette.Parchment,
    inverseOnSurface = MythosPalette.VoidNight,

    outline = MythosPalette.StoneGray,
    outlineVariant = Color(0xFF2D3F4B),
    scrim = Color(0xFF000000),

    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
)

/**
 * Mythos Library Light Material 3 ColorScheme (Warm Paper, Void Night Ink, Ancient Copper & Mystic Teal).
 * Every foreground/background pair meets or exceeds WCAG 2.1 AA contrast (>= 4.5:1).
 */
val MythosLightColorScheme = lightColorScheme(
    primary = Color(0xFF8B5A1F),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFF6DFC0),
    onPrimaryContainer = Color(0xFF2C1802),
    inversePrimary = MythosPalette.GoldenEmber,

    secondary = MythosPalette.AncientCopper,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF9DDD1),
    onSecondaryContainer = Color(0xFF391507),

    tertiary = MythosPalette.MysticTeal,
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFCDE4EC),
    onTertiaryContainer = Color(0xFF0D232A),

    background = Color(0xFFF9F4EC),
    onBackground = MythosPalette.VoidNight,
    surface = Color(0xFFF9F4EC),
    onSurface = MythosPalette.VoidNight,
    surfaceVariant = Color(0xFFEBE3D5),
    onSurfaceVariant = Color(0xFF4D5661),
    surfaceTint = Color(0xFF8B5A1F),

    surfaceDim = Color(0xFFDFD7C8),
    surfaceBright = Color(0xFFFCF8F2),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF4EFE4),
    surfaceContainer = Color(0xFFEEE7DA),
    surfaceContainerHigh = Color(0xFFE7DFD0),
    surfaceContainerHighest = Color(0xFFE0D7C5),

    inverseSurface = MythosPalette.VoidNight,
    inverseOnSurface = MythosPalette.Parchment,

    outline = MythosPalette.StoneGray,
    outlineVariant = Color(0xFFC9C1B3),
    scrim = Color(0xFF000000),

    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
)
