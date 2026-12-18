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
import dev.lattice.edge.data.HexStyle
import dev.lattice.edge.data.ThemeMode

@Composable
fun LatticeEdgeTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    dynamicColor: Boolean = false,
    /** Hex Lab's saved style for this theme: edge shape, glow and the tesseract's look. */
    hexStyle: HexStyle = HexStyle.DEFAULT,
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
            // UI-87 / PH-03: no system scrim under the gesture bar; the app's own background shows to the bottom edge.
            window.isNavigationBarContrastEnforced = false
        }
    }

    // One corner style per theme (wireframes v3): Hellscape A cut with ember glow, Cold Occult E hollow
    // prism with an ice glow, Prism dark keeps the round pill but draws its primary action hollow with the beam.
    val corners = when {
        hellscape -> cornerKit(CornerStyle.CUT).copy(glow = HellscapePalette.ember)
        coldOccult -> cornerKit(CornerStyle.PRISM).copy(hollowPrimary = true, glow = AeroPalette.aqua)
        dark && !aero -> cornerKit(CornerStyle.ROUND).copy(hollowPrimary = true, glow = AeroPalette.aqua)
        else -> cornerKit(CornerStyle.ROUND)
    }.withHexStyle(hexStyle, colors.primary)

    // Text follows the phone's own font size setting; the app applies no extra scale (accessibility).
    CompositionLocalProvider(
        LocalCornerKit provides corners,
        LocalHexStyle provides hexStyle,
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
