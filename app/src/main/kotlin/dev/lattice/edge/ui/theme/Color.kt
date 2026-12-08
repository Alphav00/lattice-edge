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

/** Mode "Light (Horus Lighthouse)" — white, ink outlines, signal blue (#0052ff). */
val HorusColors = lightColorScheme(
    surface = Color(0xFFFFFFFF),
    surfaceDim = Color(0xFFF4F4F5),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFAFAFA),
    surfaceContainer = Color(0xFFF4F4F5),
    surfaceContainerHigh = Color(0xFFE4E4E7),
    surfaceContainerHighest = Color(0xFFE4E4E7),
    onSurface = Color(0xFF09090B),
    onSurfaceVariant = Color(0xFF52525B),
    outline = Color(0xFF18181B),
    outlineVariant = Color(0xFFD4D4D8),
    primary = Color(0xFF0052FF),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF0052FF),
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFF0F766E),
    onSecondary = Color(0xFFFFFFFF),
    tertiary = Color(0xFF0F766E),
    onTertiary = Color(0xFFFFFFFF),
    error = Color(0xFFB91C1C),
    onError = Color(0xFFFFFFFF),
    background = Color(0xFFFFFFFF),
    onBackground = Color(0xFF09090B),
    surfaceVariant = Color(0xFFE4E4E7),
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
    /** primary-tint: pressed fill of an inactive macro tile. */
    val primaryTint: Color,
    /** Fill, text, badge fill and badge text of an active macro tile. */
    val tileOn: Color,
    val onTileOn: Color,
    val tileBadge: Color,
    val onTileBadge: Color,
    /** Code line of an inactive macro tile (contrast-checked against surfaceContainerHigh). */
    val tileCode: Color,
    val dark: Boolean,
)

val ObsidianExtended = ExtendedColors(
    warning = Color(0xFFDE7628), onWarning = Color(0xFF0D0B0C),
    haloEmerald = Color(0xFF98A5B8), haloCyan = Color(0xFF9C7D49),
    haloAmber = Color(0xFFF6B73C), haloCoral = Color(0xFFFF8F82),
    primaryTint = Color(0xFF382D2A),
    tileOn = Color(0xFFF6B73C), onTileOn = Color(0xFF0D0B0C), tileBadge = Color(0xFF0D0B0C), onTileBadge = Color(0xFFF6B73C),
    tileCode = Color(0xFFB3A9A2), dark = true,
)

val PlazaExtended = ExtendedColors(
    warning = Color(0xFF9C4810), onWarning = Color(0xFFFDFBF5),
    haloEmerald = Color(0xFF496185), haloCyan = Color(0xFF9C7D49),
    haloAmber = Color(0xFF805900), haloCoral = Color(0xFFA52E1C),
    primaryTint = Color(0xFFF3EADF),
    tileOn = Color(0xFFFAD058), onTileOn = Color(0xFF0D0B0C), tileBadge = Color(0xFF0D0B0C), onTileBadge = Color(0xFFFAD058),
    tileCode = Color(0xFF6B5F57), dark = false,
)

val HorusExtended = ExtendedColors(
    warning = Color(0xFFB45309), onWarning = Color(0xFFFFFFFF),
    haloEmerald = Color(0xFF0F766E), haloCyan = Color(0xFF0052FF),
    haloAmber = Color(0xFFB45309), haloCoral = Color(0xFFB91C1C),
    primaryTint = Color(0xFFEFF6FF),
    tileOn = Color(0xFF0052FF), onTileOn = Color(0xFFFFFFFF), tileBadge = Color(0xFFFFFFFF), onTileBadge = Color(0xFF0052FF),
    tileCode = Color(0xFF52525B), dark = false,
)

/** Mode "Dark (Horus Lighthouse)": on-primary is dark ink, because white on #7aa7ff is only 2.4:1. */
val HorusDarkColors = darkColorScheme(
    surface = Color(0xFF111827),
    surfaceDim = Color(0xFF0B101B),
    surfaceBright = Color(0xFF1C222B),
    surfaceContainerLowest = Color(0xFF111827),
    surfaceContainerLow = Color(0xFF1C222B),
    surfaceContainer = Color(0xFF1C222B),
    surfaceContainerHigh = Color(0xFF0F2A4D),
    surfaceContainerHighest = Color(0xFF0F2A4D),
    onSurface = Color(0xFFFFFFFF),
    onSurfaceVariant = Color(0xFFE5E7EB),
    outline = Color(0xFF374151),
    outlineVariant = Color(0xFF1F2937),
    primary = Color(0xFF7AA7FF),
    onPrimary = Color(0xFF0B101B),
    primaryContainer = Color(0xFF0047BB),
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFF00D8D8),
    onSecondary = Color(0xFF0B101B),
    tertiary = Color(0xFF00D8D8),
    onTertiary = Color(0xFF0B101B),
    error = Color(0xFFF87171),
    onError = Color(0xFF0B101B),
    background = Color(0xFF111827),
    onBackground = Color(0xFFFFFFFF),
    surfaceVariant = Color(0xFF1C222B),
)

/** The reference's gold (#ffc72c) fills the amber halo and warning slots. */
val HorusDarkExtended = ExtendedColors(
    warning = Color(0xFFFFC72C), onWarning = Color(0xFF0B101B),
    haloEmerald = Color(0xFF00D8D8), haloCyan = Color(0xFF7AA7FF),
    haloAmber = Color(0xFFFFC72C), haloCoral = Color(0xFFF87171),
    primaryTint = Color(0xFF0F2A4D),
    tileOn = Color(0xFF0047BB), onTileOn = Color(0xFFFFFFFF), tileBadge = Color(0xFFFFFFFF), onTileBadge = Color(0xFF0047BB),
    tileCode = Color(0xFF7AA7FF), dark = true,
)

val LocalExtendedColors = staticCompositionLocalOf { ObsidianExtended }
