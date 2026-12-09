package dev.lattice.edge.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import dev.lattice.edge.data.ThemeMode

@Composable
fun LatticeEdgeTheme(
    themeMode: ThemeMode = ThemeMode.SYSTEM,
    content: @Composable () -> Unit,
) {
    val dark = when (themeMode.canonical()) {
        ThemeMode.INSTRUMENT_DARK -> true
        ThemeMode.INSTRUMENT_LIGHT -> false
        else -> isSystemInDarkTheme()
    }
    val colors = if (dark) InstrumentDarkColors else InstrumentLightColors
    val extended = if (dark) InstrumentDarkExtended else InstrumentLightExtended
    @Suppress("DEPRECATION")
    CompositionLocalProvider(
        LocalInstrumentColors provides extended,
        LocalExtendedColors provides extended.toLegacyExtended(),
        LocalControlStyle provides RoundControls,
    ) {
        MaterialTheme(
            colorScheme = colors,
            typography = InstrumentTypography,
            shapes = InstrumentShapes,
            content = content,
        )
    }
}

@Deprecated(
    message = "Use LatticeEdgeTheme",
    replaceWith = ReplaceWith("LatticeEdgeTheme(themeMode = mode, content = content)"),
)
@Composable
fun LatticeTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    LatticeEdgeTheme(themeMode = mode, content = content)
}
