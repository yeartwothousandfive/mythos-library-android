package com.mythos.library.core.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.platform.LocalContext

object MythosThemeDefaults {
    val brandColors: MythosBrandColors
        @Composable
        @ReadOnlyComposable
        get() = LocalMythosBrandColors.current

    val reducedMotion: Boolean
        @Composable
        @ReadOnlyComposable
        get() = LocalMythosReducedMotion.current
}

/**
 * Native Material 3 theme for Mythos Library.
 *
 * Defaults to the Mythos Brand Kit palette (Void Night, Golden Ember, Ancient Copper,
 * Mystic Teal, Stone Gray, Parchment) across both dark and light system modes, while
 * remaining 100% compatible with Android 12+ Material You dynamic wallpaper color when
 * [dynamicColor] is enabled.
 */
@Composable
fun MythosTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val useDynamicColor = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colorScheme =
        when {
            useDynamicColor -> {
                val context = LocalContext.current
                if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
            }
            darkTheme -> MythosDarkColorScheme
            else -> MythosLightColorScheme
        }

    val brandColors = MythosBrandColors(isDynamicColorActive = useDynamicColor)
    val reducedMotion = rememberReducedMotionEnabled()

    CompositionLocalProvider(
        LocalMythosBrandColors provides brandColors,
        LocalMythosReducedMotion provides reducedMotion,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = MythosTypography,
            shapes = MythosShapes,
            content = content,
        )
    }
}
