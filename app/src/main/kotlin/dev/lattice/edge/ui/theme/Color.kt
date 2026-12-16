package dev.lattice.edge.ui.theme
import androidx.compose.ui.graphics.toArgb

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Tactile Instrument, HellScape and Cold Occult (lattice-instrument v1.2.0) — docs/design-tokens.json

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
    /** HellScape is on: panels take the charred gradient, jagged cuts and burning ember strip. */
    val hellscape: Boolean = false,
    /** Cold Occult is on: cold blue-black console shell with ember only on active signals. */
    val coldOccult: Boolean = false,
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
internal fun InstrumentExtendedColors.toLegacyExtended(): ExtendedColors = if (hellscape) {
    ExtendedColors(
        warning = signalCaution,
        onWarning = Color(0xFF1A0806),
        haloEmerald = signalLocal,
        haloCyan = signalRemote,
        haloAmber = signalCaution,
        haloCoral = signalFault,
        primaryTint = Color(0xFF3A1E1F),
        tileOn = Color(0xFF3D1208),
        onTileOn = Color(0xFFFFD9C9),
        tileBadge = Color(0xFFFF6B3D),
        onTileBadge = Color(0xFF1A0806),
        tileCode = Color(0xFFD2BDB6),
        dark = true,
    )
} else if (coldOccult) {
    ExtendedColors(
        warning = signalCaution,
        onWarning = ColdOccultPalette.page,
        haloEmerald = signalLocal,
        haloCyan = signalRemote,
        haloAmber = signalCaution,
        haloCoral = signalFault,
        primaryTint = ColdOccultPalette.raised,
        tileOn = ColdOccultPalette.wine,
        onTileOn = ColdOccultPalette.goldPale,
        tileBadge = ColdOccultPalette.ember,
        onTileBadge = ColdOccultPalette.page,
        tileCode = ColdOccultPalette.mist,
        dark = true,
    )
} else if (dark) {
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

// HellScape (infernal dark): charred cinder surfaces, molten ember primary, sulfur caution, bile local
// signal, wraith remote signal and blood fault. Dark only. Tokens: semantic.hellscape in docs/design-tokens.json.

/** HellScape colour scheme: cinder surface ladder, ember primary, sulfur, bile, wraith and blood signals. */
val HellscapeColors = darkColorScheme(
    surface = Color(0xFF120A0B),
    surfaceDim = Color(0xFF0B0506),
    surfaceBright = Color(0xFF2E1819),
    surfaceContainerLowest = Color(0xFF0B0506),
    surfaceContainerLow = Color(0xFF1A0E0F),
    surfaceContainer = Color(0xFF241314),
    surfaceContainerHigh = Color(0xFF2E1819),
    surfaceContainerHighest = Color(0xFF3A1E1F),
    onSurface = Color(0xFFF7EDE8),
    onSurfaceVariant = Color(0xFFD2BDB6),
    outline = Color(0xFF8C6A63),
    outlineVariant = Color(0xFF4A2627),
    primary = Color(0xFFFF6B3D),
    onPrimary = Color(0xFF1A0806),
    primaryContainer = Color(0xFF3D1208),
    onPrimaryContainer = Color(0xFFFFD9C9),
    inversePrimary = Color(0xFFFFB59E),
    secondary = Color(0xFFA3E635),
    onSecondary = Color(0xFF1A0806),
    secondaryContainer = Color(0xFF26330B),
    onSecondaryContainer = Color(0xFFD9F99D),
    tertiary = Color(0xFF93C5FD),
    onTertiary = Color(0xFF1A0806),
    tertiaryContainer = Color(0xFF1C2A44),
    onTertiaryContainer = Color(0xFFDBEAFE),
    error = Color(0xFFFF5C5C),
    onError = Color(0xFF1A0806),
    errorContainer = Color(0xFF5A1414),
    onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF120A0B),
    onBackground = Color(0xFFF7EDE8),
    surfaceVariant = Color(0xFF2E1819),
    surfaceTint = Color(0xFFFF6B3D),
    inverseSurface = Color(0xFFF7EDE8),
    inverseOnSurface = Color(0xFF2A1617),
    scrim = Color(0xFF000000),
)

val HellscapeExtended = InstrumentExtendedColors(
    dark = true,
    signalLocal = Color(0xFFA3E635),
    signalRemote = Color(0xFF93C5FD),
    signalCaution = Color(0xFFFFC857),
    signalFault = Color(0xFFFF5C5C),
    codeBackground = Color(0xFF0B0506),
    hellscape = true,
)
// Cold Occult (dark only, 2026-12-15): cold blue-black console shell with ember only on active
// signals. Every value comes from docs/design-tokens.json (semantic mode `cold-occult`).

/** Single Kotlin home for the Cold Occult token values (mirrors docs/design-tokens.json primitives). */
object ColdOccultPalette {
    /** --ds-cold-void: recessed code well and deepest ink. */
    val void = Color(0xFF07090E)
    /** --ds-cold-page: base console canvas and ink on bright primaries. */
    val page = Color(0xFF0A0C10)
    /** --ds-cold-panel-bottom: panel gradient base and sunken well. */
    val panelBottom = Color(0xFF0B1019)
    /** --ds-cold-panel: panel gradient top and card fill. */
    val panel = Color(0xFF0E1523)
    /** --ds-cold-raised: raised field and chip fill. */
    val raised = Color(0xFF151C2A)
    /** --ds-cold-hairline: decorative 1dp hairline. */
    val hairline = Color(0xFF1E293B)
    /** --ds-cold-outline: tappable control outline (>= 3:1). */
    val outline = Color(0xFF64748B)
    /** --ds-cold-frost: primary body text (>= 4.5:1). */
    val frost = Color(0xFFE2E8F0)
    /** --ds-cold-mist: secondary body text (>= 4.5:1). */
    val mist = Color(0xFF94A3B8)
    /** --ds-cold-ember: active signal and primary action. */
    val ember = Color(0xFFF97316)
    /** --ds-cold-ember-hot: primary action gradient edge. */
    val emberHot = Color(0xFFDB371F)
    /** --ds-cold-gold: secondary active highlight. */
    val gold = Color(0xFFFBBF24)
    /** --ds-cold-gold-pale: selected chip and live readout text. */
    val goldPale = Color(0xFFFDE68A)
    /** --ds-cold-wine: selected chip deep wine fill. */
    val wine = Color(0xFF451628)
    /** --ds-cold-neon: secondary neon accent. */
    val neon = Color(0xFFEC4899)
    /** --ds-cold-local: local on-device engine signal. */
    val local = Color(0xFF10B981)
    /** --ds-cold-remote: remote cloud engine signal. */
    val remote = Color(0xFF38BDF8)
    /** --ds-cold-caution: caution signal. */
    val caution = Color(0xFFF59E0B)
    /** --ds-cold-fault: fault and error signal. */
    val fault = Color(0xFFFB7185)
    /** Android window background for the Cold Occult page canvas. */
    val pageArgb: Int get() = page.toArgb()
}

val ColdOccultColors = darkColorScheme(
    surface = ColdOccultPalette.page,
    surfaceDim = ColdOccultPalette.void,
    surfaceBright = ColdOccultPalette.raised,
    surfaceContainerLowest = ColdOccultPalette.void,
    surfaceContainerLow = ColdOccultPalette.panelBottom,
    surfaceContainer = ColdOccultPalette.panel,
    surfaceContainerHigh = ColdOccultPalette.raised,
    surfaceContainerHighest = ColdOccultPalette.raised,
    onSurface = ColdOccultPalette.frost,
    onSurfaceVariant = ColdOccultPalette.mist,
    outline = ColdOccultPalette.outline,
    outlineVariant = ColdOccultPalette.hairline,
    primary = ColdOccultPalette.ember,
    onPrimary = ColdOccultPalette.page,
    primaryContainer = ColdOccultPalette.wine,
    onPrimaryContainer = ColdOccultPalette.goldPale,
    inversePrimary = ColdOccultPalette.gold,
    secondary = ColdOccultPalette.neon,
    onSecondary = ColdOccultPalette.page,
    secondaryContainer = ColdOccultPalette.wine,
    onSecondaryContainer = ColdOccultPalette.goldPale,
    tertiary = ColdOccultPalette.gold,
    onTertiary = ColdOccultPalette.page,
    tertiaryContainer = ColdOccultPalette.panel,
    onTertiaryContainer = ColdOccultPalette.goldPale,
    error = ColdOccultPalette.fault,
    onError = ColdOccultPalette.page,
    errorContainer = ColdOccultPalette.wine,
    onErrorContainer = ColdOccultPalette.frost,
    background = ColdOccultPalette.page,
    onBackground = ColdOccultPalette.frost,
    surfaceVariant = ColdOccultPalette.panel,
    surfaceTint = ColdOccultPalette.ember,
    inverseSurface = ColdOccultPalette.frost,
    inverseOnSurface = ColdOccultPalette.panel,
    scrim = ColdOccultPalette.void,
)

val ColdOccultExtended = InstrumentExtendedColors(
    dark = true,
    signalLocal = ColdOccultPalette.local,
    signalRemote = ColdOccultPalette.remote,
    signalCaution = ColdOccultPalette.caution,
    signalFault = ColdOccultPalette.fault,
    codeBackground = ColdOccultPalette.void,
    coldOccult = true,
)
