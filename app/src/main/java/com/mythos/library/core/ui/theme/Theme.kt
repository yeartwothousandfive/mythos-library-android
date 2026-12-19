package com.mythos.library.core.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val MythosDarkFallback = darkColorScheme(
    primary = Color(0xFFE8B872),
    onPrimary = Color(0xFF3E2900),
    primaryContainer = Color(0xFF5A3D06),
    onPrimaryContainer = Color(0xFFFFDFB0),
    secondary = Color(0xFFD5C4A1),
    onSecondary = Color(0xFF3A2F18),
    secondaryContainer = Color(0xFF51452C),
    onSecondaryContainer = Color(0xFFF2E0BC),
    tertiary = Color(0xFFB4CFA6),
    onTertiary = Color(0xFF213619),
    background = Color(0xFF151311),
    onBackground = Color(0xFFE9E2D9),
    surface = Color(0xFF151311),
    onSurface = Color(0xFFE9E2D9),
    surfaceVariant = Color(0xFF27231E),
    onSurfaceVariant = Color(0xFFCCC2B6),
    outline = Color(0xFF968C80),
)

private val MythosLightFallback = lightColorScheme(
    primary = Color(0xFF7B5416),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFFDFB0),
    onPrimaryContainer = Color(0xFF281800),
    secondary = Color(0xFF6A5D42),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF3E0BF),
    onSecondaryContainer = Color(0xFF231A06),
    tertiary = Color(0xFF4C6543),
    onTertiary = Color(0xFFFFFFFF),
    background = Color(0xFFFAF6F0),
    onBackground = Color(0xFF1E1B18),
    surface = Color(0xFFFAF6F0),
    onSurface = Color(0xFF1E1B18),
    surfaceVariant = Color(0xFFECE4D8),
    onSurfaceVariant = Color(0xFF4D463D),
    outline = Color(0xFF7E756A),
)

@Composable
fun MythosTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> MythosDarkFallback
        else -> MythosLightFallback
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography(),
        content = content,
    )
}
