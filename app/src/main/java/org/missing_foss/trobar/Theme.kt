// SPDX-FileCopyrightText: 2026 missing-foss
// SPDX-License-Identifier: GPL-3.0-or-later
package org.missing_foss.trobar

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.TopAppBarColors
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

// Reads primary→tertiary from the current scheme: the brand theme's disc and
// dot when dynamic color is off, the wallpaper's when it is on.
internal val BrandGradientBrush: Brush
    @Composable get() = Brush.linearGradient(
        colors = listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.tertiary)
    )

/** The app's colours: [brand]'s derived scheme (BrandTokens.kt, generated
 * from brand/trobar-themes.json), light or dark. Nuèch and Contraste are dark
 * whatever [darkTheme] says. With [dynamicColor] (Android 12+), the wallpaper
 * colours the UI instead; the brand theme still colours the mark and
 * wordmark, through [LocalBrand]. */
@Composable
fun TrobarTheme(
    brand: BrandTheme = BrandTheme.DEFAULT,
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val dark = brand.darkOnly || darkTheme
    val wallpaper = dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    val colorScheme = when {
        wallpaper -> {
            val context = LocalContext.current
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        else -> brandColorScheme(brand, dark)
    }
    // A light brand theme's surface is white, for its cards; its bars take
    // the page's own ground instead, the bottom one a step deeper, so they
    // read as part of the page. Dark themes and the wallpaper's colours keep
    // Material's defaults: their surfaces already follow the page.
    val bars = if (dark || wallpaper) null
        else BarColors(top = colorScheme.background, bottom = colorScheme.surfaceVariant)
    CompositionLocalProvider(LocalBrand provides brand, LocalBarColors provides bars) {
        MaterialTheme(colorScheme = colorScheme, typography = BrandTypography, content = content)
    }
}

/** The top bar's and the bottom navigation bar's containers, when the theme
 * sets its own; null keeps Material's defaults. */
@Immutable
internal data class BarColors(val top: Color, val bottom: Color)

internal val LocalBarColors = staticCompositionLocalOf<BarColors?> { null }

/** Every top bar's colours: pass to each `TopAppBar(colors = …)`. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun trobarTopAppBarColors(): TopAppBarColors {
    val bars = LocalBarColors.current ?: return TopAppBarDefaults.topAppBarColors()
    return TopAppBarDefaults.topAppBarColors(containerColor = bars.top, scrolledContainerColor = bars.top)
}

/** The bottom navigation bar's container colour. */
@Composable
internal fun trobarNavigationBarColor(): Color =
    LocalBarColors.current?.bottom ?: NavigationBarDefaults.containerColor
