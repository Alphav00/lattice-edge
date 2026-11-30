package dev.lattice.edge.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// "Obsidian GamePad & Plaza Hub" v1.1.0 — values copied from docs/design-tokens.json.

/** Mode "Dark (Obsidian)". */
val ObsidianColors = darkColorScheme(
    surface = Color(0xFF10131A),
    surfaceDim = Color(0xFF10131A),
    surfaceBright = Color(0xFF363941),
    surfaceContainerLowest = Color(0xFF0B0E15),
    surfaceContainerLow = Color(0xFF191C22),
    surfaceContainer = Color(0xFF1D2027),
    surfaceContainerHigh = Color(0xFF282A31),
    surfaceContainerHighest = Color(0xFF32353C),
    onSurface = Color(0xFFE0E2EB),
    onSurfaceVariant = Color(0xFFC0C7D4),
    outline = Color(0xFF8A919E),
    outlineVariant = Color(0xFF404753),
    primary = Color(0xFF00A0E9),
    onPrimary = Color(0xFF00344F),
    primaryContainer = Color(0xFF004C72),
    onPrimaryContainer = Color(0xFFC7E7FF),
    secondary = Color(0xFF00E676),
    onSecondary = Color(0xFF003919),
    tertiary = Color(0xFFB388FF),
    onTertiary = Color(0xFF381E72),
    error = Color(0xFFFF4757),
    onError = Color(0xFF690010),
    // Not in the token set: derived so default M3 components stay legible.
    background = Color(0xFF10131A),
    onBackground = Color(0xFFE0E2EB),
    surfaceVariant = Color(0xFF282A31),
)

/** Mode "Light (Plaza Hub)". */
val PlazaColors = lightColorScheme(
    surface = Color(0xFFF7F9FF),
    surfaceDim = Color(0xFFCEDBEC),
    surfaceBright = Color(0xFFF7F9FF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFEDF4FF),
    surfaceContainer = Color(0xFFE3EEFF),
    surfaceContainerHigh = Color(0xFFD8E7FA),
    surfaceContainerHighest = Color(0xFFCEDBEC),
    onSurface = Color(0xFF121C2B),
    onSurfaceVariant = Color(0xFF414754),
    outline = Color(0xFF717885),
    outlineVariant = Color(0xFFC1C7D6),
    primary = Color(0xFF006495),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCCE5FF),
    onPrimaryContainer = Color(0xFF001E30),
    secondary = Color(0xFF008744),
    onSecondary = Color(0xFFFFFFFF),
    tertiary = Color(0xFF6B4FA2),
    onTertiary = Color(0xFFFFFFFF),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    background = Color(0xFFF7F9FF),
    onBackground = Color(0xFF121C2B),
    surfaceVariant = Color(0xFFD8E7FA),
)

/** Token colors Material 3 has no slot for, plus the per-engine halo colors. */
@Immutable
data class ExtendedColors(
    val warning: Color,
    val onWarning: Color,
    /** halo-emerald: on-device engines (Nano, Gemma). */
    val haloEmerald: Color,
    /** halo-cyan: Open WebUI. */
    val haloCyan: Color,
    /** halo-amber: fallback / standby. */
    val haloAmber: Color,
    /** Coral: failure (the token `error`). */
    val haloCoral: Color,
    val dark: Boolean,
)

val ObsidianExtended = ExtendedColors(
    warning = Color(0xFFFFC107), onWarning = Color(0xFF422B00),
    haloEmerald = Color(0xFF00E676), haloCyan = Color(0xFF00A0E9),
    haloAmber = Color(0xFFFFC107), haloCoral = Color(0xFFFF4757), dark = true,
)

val PlazaExtended = ExtendedColors(
    warning = Color(0xFF825500), onWarning = Color(0xFFFFFFFF),
    haloEmerald = Color(0xFF008744), haloCyan = Color(0xFF00A0E9),
    haloAmber = Color(0xFFD97706), haloCoral = Color(0xFFBA1A1A), dark = false,
)

val LocalExtendedColors = staticCompositionLocalOf { ObsidianExtended }
