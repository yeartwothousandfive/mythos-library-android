package com.mythos.library.core.ui.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mythos.library.R
import com.mythos.library.core.ui.theme.MythosThemeDefaults

/**
 * Renders the Mythos Library arch, four-pointed star, and open-book emblem.
 *
 * When [tint] is null, renders the full-color brand vector artwork (Mystic Teal, Golden Ember,
 * Ancient Copper). When [tint] is supplied, renders the single-tone silhouette tinted cleanly
 * for Material You surfaces or understated placeholders.
 */
@Composable
fun MythosEmblem(
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    tint: Color? = null,
    contentDescription: String? = null,
) {
    val drawableRes =
        if (tint == null) {
            R.drawable.ic_mythos_emblem
        } else {
            R.drawable.ic_mythos_emblem_monochrome
        }
    Image(
        painter = painterResource(id = drawableRes),
        contentDescription = contentDescription,
        colorFilter = tint?.let(ColorFilter::tint),
        modifier = modifier.size(size),
    )
}

/**
 * Full vertical Mythos Library brand lockup (emblem + tracked serif "MYTHOS" + flanked "LIBRARY").
 * Adapts cleanly across Dark/Light Brand Palette and Android 12+ Material You Dynamic Color.
 */
@Composable
fun MythosBrandLockup(
    modifier: Modifier = Modifier,
    emblemSize: Dp = 88.dp,
) {
    val brandColors = MythosThemeDefaults.brandColors
    val colorScheme = MaterialTheme.colorScheme
    val headlineLarge = MaterialTheme.typography.headlineLarge
    val labelMedium = MaterialTheme.typography.labelMedium
    val isDarkSurface = colorScheme.background.luminance() < 0.5f

    val wordmarkStyle =
        remember(brandColors, colorScheme.primary, isDarkSurface, headlineLarge) {
            if (brandColors.isDynamicColorActive) {
                headlineLarge.copy(
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 5.sp,
                    color = colorScheme.primary,
                )
            } else {
                val gradientColors =
                    if (isDarkSurface) {
                        listOf(Color(0xFFE8BE86), brandColors.goldenEmber)
                    } else {
                        listOf(colorScheme.primary, brandColors.ancientCopper)
                    }
                headlineLarge.copy(
                    fontFamily = FontFamily.Serif,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 5.sp,
                    brush = Brush.verticalGradient(gradientColors),
                )
            }
        }
    val submarkStyle =
        remember(labelMedium) {
            labelMedium.copy(
                fontFamily = FontFamily.SansSerif,
                fontWeight = FontWeight.Medium,
                letterSpacing = 5.sp,
            )
        }

    val accentColor = colorScheme.primary

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        MythosEmblem(
            size = emblemSize,
            tint = if (brandColors.isDynamicColorActive) colorScheme.primary else null,
            contentDescription = "Mythos Library emblem",
        )
        Spacer(modifier = Modifier.height(10.dp))
        Text(
            text = "MYTHOS",
            style = wordmarkStyle,
        )
        Spacer(modifier = Modifier.height(4.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier =
                    Modifier
                        .width(28.dp)
                        .height(1.dp)
                        .background(accentColor.copy(alpha = 0.55f)),
            )
            Text(
                text = "LIBRARY",
                style = submarkStyle,
                color = accentColor.copy(alpha = 0.92f),
            )
            Box(
                modifier =
                    Modifier
                        .width(28.dp)
                        .height(1.dp)
                        .background(accentColor.copy(alpha = 0.55f)),
            )
        }
    }
}

/**
 * Compact horizontal brand mark for the Home TopAppBar.
 */
@Composable
fun MythosTopBarBrandTitle(modifier: Modifier = Modifier) {
    val brandColors = MythosThemeDefaults.brandColors
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        MythosEmblem(
            size = 28.dp,
            tint = if (brandColors.isDynamicColorActive) colorScheme.primary else null,
            contentDescription = null,
        )
        Text(
            text = "Mythos Library",
            style = MaterialTheme.typography.titleLarge,
            color = colorScheme.onSurface,
        )
    }
}
