package dev.lattice.edge.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// "Olympus Foundry & Peak" (design-tokens.json v2.0.0)

/** Mode "Dark (Obsidian)" — Olympus Foundry basalt & molten gold. */
val ObsidianColors = darkColorScheme(
    surface = Color(0xFF0D0B0C),
    surfaceDim = Color(0xFF0D0B0C),
    surfaceBright = Color(0xFF382D2A),
    surfaceContainerLowest = Color(0xFF0D0B0C),
    surfaceContainerLow = Color(0xFF1C181A),
    surfaceContainer = Color(0xFF1C181A),
    surfaceContainerHigh = Color(0xFF382D2A),
    surfaceContainerHighest = Color(0xFF382D2A),
    onSurface = Color(0xFFFDFBF5),
    onSurfaceVariant = Color(0xFFB3A9A2),
    outline = Color(0xFF9C7D49),
    outlineVariant = Color(0xFF382D2A),
    primary = Color(0xFFF6B73C),
    onPrimary = Color(0xFF0D0B0C),
    primaryContainer = Color(0xFF382D2A),
    onPrimaryContainer = Color(0xFFFAD058),
    secondary = Color(0xFF98A5B8),
    onSecondary = Color(0xFF0D0B0C),
    tertiary = Color(0xFFFAD058),
    onTertiary = Color(0xFF0D0B0C),
    error = Color(0xFFFF8F82),
    onError = Color(0xFF0D0B0C),
    background = Color(0xFF0D0B0C),
    onBackground = Color(0xFFFDFBF5),
    surfaceVariant = Color(0xFF382D2A),
)

/** Mode "Light (Plaza Hub)" — Olympus Peak sunlit marble & gilt. */
val PlazaColors = lightColorScheme(
    surface = Color(0xFFFDFBF5),
    surfaceDim = Color(0xFFE3DCD6),
    surfaceBright = Color(0xFFFDFBF5),
    surfaceContainerLowest = Color(0xFFFDFBF5),
    surfaceContainerLow = Color(0xFFF3EADF),
    surfaceContainer = Color(0xFFF3EADF),
    surfaceContainerHigh = Color(0xFFE3DCD6),
    surfaceContainerHighest = Color(0xFFE3DCD6),
    onSurface = Color(0xFF1C181A),
    onSurfaceVariant = Color(0xFF6B5F57),
    outline = Color(0xFF9C7D49),
    outlineVariant = Color(0xFFE3DCD6),
    primary = Color(0xFFFAD058),
    onPrimary = Color(0xFF0D0B0C),
    primaryContainer = Color(0xFFF3EADF),
    onPrimaryContainer = Color(0xFF805900),
    secondary = Color(0xFF496185),
    onSecondary = Color(0xFFFDFBF5),
    tertiary = Color(0xFF805900),
    onTertiary = Color(0xFFFDFBF5),
    error = Color(0xFFA52E1C),
    onError = Color(0xFFFDFBF5),
    background = Color(0xFFFDFBF5),
    onBackground = Color(0xFF1C181A),
    surfaceVariant = Color(0xFFE3DCD6),
)

/** Token colors Material 3 has no slot for, plus the per-engine border/accent colors. */
@Immutable
data class ExtendedColors(
    val warning: Color,
    val onWarning: Color,
    /** halo-emerald: on-device engines (Nano, Gemma). */
    val haloEmerald: Color,
    /** halo-cyan: Open WebUI / tarnished gilt border. */
    val haloCyan: Color,
    /** halo-amber: fallback / molten gold border. */
    val haloAmber: Color,
    /** Coral: critical hard-stop fault. */
    val haloCoral: Color,
    val dark: Boolean,
)

val ObsidianExtended = ExtendedColors(
    warning = Color(0xFFDE7628), onWarning = Color(0xFF0D0B0C),
    haloEmerald = Color(0xFF98A5B8), haloCyan = Color(0xFF9C7D49),
    haloAmber = Color(0xFFF6B73C), haloCoral = Color(0xFFFF8F82), dark = true,
)

val PlazaExtended = ExtendedColors(
    warning = Color(0xFF9C4810), onWarning = Color(0xFFFDFBF5),
    haloEmerald = Color(0xFF496185), haloCyan = Color(0xFF9C7D49),
    haloAmber = Color(0xFF805900), haloCoral = Color(0xFFA52E1C), dark = false,
)

val LocalExtendedColors = staticCompositionLocalOf { ObsidianExtended }
