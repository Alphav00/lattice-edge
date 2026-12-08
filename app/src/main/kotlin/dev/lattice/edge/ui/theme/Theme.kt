package dev.lattice.edge.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import dev.lattice.edge.data.ThemeMode

@Composable
fun LatticeTheme(mode: ThemeMode = ThemeMode.SYSTEM, content: @Composable () -> Unit) {
    val dark = when (mode) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.OBSIDIAN, ThemeMode.HORUS_DARK -> true
        ThemeMode.PLAZA, ThemeMode.HORUS -> false
    }
    val colors = when {
        mode == ThemeMode.HORUS_DARK -> HorusDarkColors
        mode == ThemeMode.HORUS -> HorusColors
        dark -> ObsidianColors
        else -> PlazaColors
    }
    val extended = when {
        mode == ThemeMode.HORUS_DARK -> HorusDarkExtended
        mode == ThemeMode.HORUS -> HorusExtended
        dark -> ObsidianExtended
        else -> PlazaExtended
    }
    val controls = if (mode == ThemeMode.HORUS || mode == ThemeMode.HORUS_DARK) SquareOutlinedControls else RoundControls
    CompositionLocalProvider(LocalExtendedColors provides extended, LocalControlStyle provides controls) {
        MaterialTheme(
            colorScheme = colors,
            typography = LatticeTypography,
            shapes = LatticeShapes,
            content = content,
        )
    }
}
