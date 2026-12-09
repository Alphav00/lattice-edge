package dev.lattice.edge.ui.theme

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Tactile Instrument (lattice-instrument v1.0.0) — docs/design-tokens.json

/** Tactile Instrument Dark — precision slate surfaces, cobalt primary, WCAG 2.2 AA verified. */
val InstrumentDarkColors = darkColorScheme(
    surface = Color(0xFF0F1115),
    surfaceDim = Color(0xFF090B0E),
    surfaceBright = Color(0xFF232833),
    surfaceContainerLowest = Color(0xFF090B0E),
    surfaceContainerLow = Color(0xFF15181E),
    surfaceContainer = Color(0xFF1B1F27),
    surfaceContainerHigh = Color(0xFF232833),
    surfaceContainerHighest = Color(0xFF2C3240),
    onSurface = Color(0xFFEEF1F6),
    onSurfaceVariant = Color(0xFFA7B0C0),
    outline = Color(0xFF626F86),
    outlineVariant = Color(0xFF2B313D),
    primary = Color(0xFF5EA2FF),
    onPrimary = Color(0xFF07162E),
    primaryContainer = Color(0xFF17325C),
    onPrimaryContainer = Color(0xFFD6E4FF),
    secondary = Color(0xFF34D399),
    onSecondary = Color(0xFF07162E),
    tertiary = Color(0xFF38BDF8),
    onTertiary = Color(0xFF07162E),
    error = Color(0xFFFB7185),
    onError = Color(0xFF07162E),
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFEEF1F6),
    surfaceVariant = Color(0xFF232833),
)

/** Tactile Instrument Light — cool paper surfaces, deep cobalt primary, WCAG 2.2 AA verified. */
val InstrumentLightColors = lightColorScheme(
    surface = Color(0xFFF7F8FA),
    surfaceDim = Color(0xFFE8ECF2),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF0F2F6),
    surfaceContainer = Color(0xFFE8ECF2),
    surfaceContainerHigh = Color(0xFFDFE4EC),
    surfaceContainerHighest = Color(0xFFD3DAE5),
    onSurface = Color(0xFF11141A),
    onSurfaceVariant = Color(0xFF4A5363),
    outline = Color(0xFF737D8F),
    outlineVariant = Color(0xFFC5CCD8),
    primary = Color(0xFF0B57D0),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFD6E4FF),
    onPrimaryContainer = Color(0xFF07162E),
    secondary = Color(0xFF065F46),
    onSecondary = Color(0xFFFFFFFF),
    tertiary = Color(0xFF0369A1),
    onTertiary = Color(0xFFFFFFFF),
    error = Color(0xFFBE123C),
    onError = Color(0xFFFFFFFF),
    background = Color(0xFFF7F8FA),
    onBackground = Color(0xFF11141A),
    surfaceVariant = Color(0xFFDFE4EC),
)

/** Semantic signal and well slots outside Material 3 [ColorScheme]. */
@Immutable
data class InstrumentExtendedColors(
    val dark: Boolean,
    val signalLocal: Color,
    val signalRemote: Color,
    val signalCaution: Color,
    val signalFault: Color,
    val codeBackground: Color,
    /** Aero 2000 is on: panels take the gunmetal gradient, bevelled corners and the holographic strip. */
    val aero: Boolean = false,
)

val InstrumentDarkExtended = InstrumentExtendedColors(
    dark = true,
    signalLocal = Color(0xFF34D399),
    signalRemote = Color(0xFF38BDF8),
    signalCaution = Color(0xFFFBBF24),
    signalFault = Color(0xFFFB7185),
    codeBackground = Color(0xFF090B0E),
)

val InstrumentLightExtended = InstrumentExtendedColors(
    dark = false,
    signalLocal = Color(0xFF065F46),
    signalRemote = Color(0xFF0369A1),
    signalCaution = Color(0xFF92400E),
    signalFault = Color(0xFFBE123C),
    codeBackground = Color(0xFFFFFFFF),
)

val LocalInstrumentColors = staticCompositionLocalOf { InstrumentDarkExtended }

/** Legacy extended colors wrapper retained for Wave 2-3 incremental migration. */
@Deprecated("Use InstrumentExtendedColors and LocalInstrumentColors")
@Immutable
data class ExtendedColors(
    val warning: Color,
    val onWarning: Color,
    val haloEmerald: Color,
    val haloCyan: Color,
    val haloAmber: Color,
    val haloCoral: Color,
    val primaryTint: Color,
    val tileOn: Color,
    val onTileOn: Color,
    val tileBadge: Color,
    val onTileBadge: Color,
    val tileCode: Color,
    val dark: Boolean,
)

@Suppress("DEPRECATION")
internal fun InstrumentExtendedColors.toLegacyExtended(): ExtendedColors = if (dark) {
    ExtendedColors(
        warning = signalCaution,
        onWarning = Color(0xFF07162E),
        haloEmerald = signalLocal,
        haloCyan = signalRemote,
        haloAmber = signalCaution,
        haloCoral = signalFault,
        primaryTint = Color(0xFF2C3240),
        tileOn = Color(0xFF17325C),
        onTileOn = Color(0xFFD6E4FF),
        tileBadge = Color(0xFF5EA2FF),
        onTileBadge = Color(0xFF07162E),
        tileCode = Color(0xFFA7B0C0),
        dark = true,
    )
} else {
    ExtendedColors(
        warning = signalCaution,
        onWarning = Color(0xFFFFFFFF),
        haloEmerald = signalLocal,
        haloCyan = signalRemote,
        haloAmber = signalCaution,
        haloCoral = signalFault,
        primaryTint = Color(0xFFD3DAE5),
        tileOn = Color(0xFFD6E4FF),
        onTileOn = Color(0xFF07162E),
        tileBadge = Color(0xFF0B57D0),
        onTileBadge = Color(0xFFFFFFFF),
        tileCode = Color(0xFF4A5363),
        dark = false,
    )
}

@Suppress("DEPRECATION")
@Deprecated("Use LocalInstrumentColors")
val LocalExtendedColors = staticCompositionLocalOf { InstrumentDarkExtended.toLegacyExtended() }

// Aero 2000 (Y2K scene culture, dark): from the Stitch "Dark Aero" mock-ups, 2026-12-09. Gunmetal surfaces,
// aqua primary, emerald local signal, violet reserved for the prismatic edge. Dark only.

/** Aero 2000 colour scheme. Surfaces are the gunmetal ladder; `primaryContainer` is the deep-aqua fill of the mock-up's buttons and active tabs. */
val AeroColors = darkColorScheme(
    surface = Color(0xFF0B111A),
    surfaceDim = Color(0xFF070B12),
    surfaceBright = Color(0xFF25344D),
    surfaceContainerLowest = Color(0xFF0B111A),
    surfaceContainerLow = Color(0xFF111927),
    surfaceContainer = Color(0xFF162032),
    surfaceContainerHigh = Color(0xFF1E2B40),
    surfaceContainerHighest = Color(0xFF25344D),
    onSurface = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF5C7090),
    outlineVariant = Color(0xFF2D3F59),
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF07162E),
    primaryContainer = Color(0xFF0369A1),
    onPrimaryContainer = Color(0xFFFFFFFF),
    secondary = Color(0xFF34D399),
    onSecondary = Color(0xFF07162E),
    tertiary = Color(0xFF38BDF8),
    onTertiary = Color(0xFF07162E),
    error = Color(0xFFFB7185),
    onError = Color(0xFF07162E),
    background = Color(0xFF0B111A),
    onBackground = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1E2B40),
)

val AeroExtended = InstrumentExtendedColors(
    dark = true,
    signalLocal = Color(0xFF34D399),
    signalRemote = Color(0xFF38BDF8),
    signalCaution = Color(0xFFFBBF24),
    signalFault = Color(0xFFFB7185),
    codeBackground = Color(0xFF090F17),
    aero = true,
)
