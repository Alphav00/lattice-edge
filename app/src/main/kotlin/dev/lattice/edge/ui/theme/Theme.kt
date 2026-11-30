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
        ThemeMode.OBSIDIAN -> true
        ThemeMode.PLAZA -> false
    }
    CompositionLocalProvider(LocalExtendedColors provides if (dark) ObsidianExtended else PlazaExtended) {
        MaterialTheme(
            colorScheme = if (dark) ObsidianColors else PlazaColors,
            typography = LatticeTypography,
            shapes = LatticeShapes,
            content = content,
        )
    }
}
