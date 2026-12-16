package dev.lattice.edge.ui.theme

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import dev.lattice.edge.data.ThemeMode

@Composable
fun LatticeEdgeTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val mode = themeMode.canonical()
    val aero = mode == ThemeMode.AERO_2000
    val hellscape = mode == ThemeMode.HELLSCAPE
    val coldOccult = mode == ThemeMode.COLD_OCCULT
    val dark = when (mode) {
        ThemeMode.INSTRUMENT_DARK, ThemeMode.AERO_2000, ThemeMode.HELLSCAPE, ThemeMode.COLD_OCCULT -> true
        ThemeMode.INSTRUMENT_LIGHT -> false
        else -> isSystemInDarkTheme()
    }
    val context = LocalContext.current
    val colors = when {
        coldOccult -> ColdOccultColors
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        hellscape -> HellscapeColors
        aero -> AeroColors
        dark -> InstrumentDarkColors
        else -> InstrumentLightColors
    }
    val extended = when {
        coldOccult -> ColdOccultExtended
        hellscape -> HellscapeExtended
        aero -> AeroExtended
        dark -> InstrumentDarkExtended
        else -> InstrumentLightExtended
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = view.context.findActivity()?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }

    // App text runs 10% smaller than the system size (on top of the user's own font scale).
    val density = androidx.compose.ui.platform.LocalDensity.current
    @Suppress("DEPRECATION")
    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(density.density, density.fontScale * APP_TEXT_SCALE),
        LocalInstrumentColors provides extended,
        LocalExtendedColors provides extended.toLegacyExtended(),
    ) {
        MaterialTheme(
            colorScheme = colors,
            typography = InstrumentTypography,
            shapes = when {
                coldOccult -> ColdOccultShapes
                hellscape -> HellscapeShapes
                else -> InstrumentShapes
            },
            content = content,
        )
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** App-wide text size factor (user report 2026-12-15: text too large). */
const val APP_TEXT_SCALE = 0.9f
