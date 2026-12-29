package com.mythos.library.core.ui.theme

import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/**
 * 4dp / 8dp rhythm spacing scale shared across all Mythos Library screens.
 */
object MythosSpacing {
    val xxs = 4.dp
    val xs = 8.dp
    val sm = 12.dp
    val md = 16.dp
    val lg = 24.dp
    val xl = 32.dp
    val xxl = 48.dp
    val touchTarget = 48.dp
}

/**
 * Consistent corner radius tokens aligned with [MythosShapes].
 */
object MythosRadius {
    val xs = 6.dp
    val sm = 10.dp
    val md = 16.dp
    val lg = 22.dp
    val xl = 28.dp
    val pill = 999.dp
}

/**
 * Standardized vector icon sizes to preserve visual weight hierarchy.
 */
object MythosIconSize {
    val xs = 16.dp
    val sm = 18.dp
    val md = 20.dp
    val lg = 24.dp
    val xl = 28.dp
}

/**
 * Responsive layout width constraints for phones, foldables, and tablets.
 */
object MythosLayout {
    val railBreakpoint = 600.dp
    val authCardMaxWidth = 440.dp
    val readableProseMaxWidth = 680.dp
    val contentMaxWidth = 960.dp
}

/**
 * Shared motion durations (in ms). Exit durations are intentionally shorter (~65-70% of enter)
 * so dismissals feel snappy while entrances feel calm and editorial.
 */
object MythosMotion {
    const val FAST_MS = 120
    const val STANDARD_MS = 220
    const val EMPHASIZED_MS = 320
    const val EXIT_MS = 150
}

/**
 * Whether the user has disabled system animations (reduced motion).
 */
val LocalMythosReducedMotion = staticCompositionLocalOf { false }

@Composable
fun rememberReducedMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

/**
 * Applies tabular (monospaced) lining numerals so counters, percentages, durations,
 * and file sizes never jitter horizontally when values update.
 */
fun TextStyle.tabularFigures(): TextStyle = copy(fontFeatureSettings = "tnum")
