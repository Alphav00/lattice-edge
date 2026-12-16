package dev.lattice.edge.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.lattice.edge.R

// Bundled variable fonts from github.com/google/fonts (OFL; licenses in assets/licenses/).
// Both files' wght axis tops out at 800, so token weight "black" (900) renders at 800.

private fun family(res: Int) = FontFamily(
    listOf(400, 500, 600, 700, 900).map { w ->
        Font(
            res,
            weight = FontWeight(w),
            variationSettings = FontVariation.Settings(FontVariation.weight(minOf(w, 800))),
        )
    },
)

val InstrumentSans = family(R.font.plus_jakarta_sans)
val InstrumentMono = family(R.font.jetbrains_mono)

private val CenteredLineHeight = LineHeightStyle(
    alignment = LineHeightStyle.Alignment.Center,
    trim = LineHeightStyle.Trim.None,
)

private fun style(
    size: TextUnit,
    lineHeight: TextUnit,
    weight: FontWeight,
    family: FontFamily = InstrumentSans,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    tabular: Boolean = false,
) = TextStyle(
    fontFamily = family,
    fontSize = size,
    lineHeight = lineHeight,
    fontWeight = weight,
    letterSpacing = letterSpacing,
    lineHeightStyle = CenteredLineHeight,
    fontFeatureSettings = if (tabular) "tnum" else null,
)

/**
 * Full 15-slot Material 3 type scale bound to [InstrumentSans] and [InstrumentMono]
 * so no Material 3 component falls back to system SansSerif.
 */
val InstrumentTypography = Typography(
    displayLarge = style(44.sp, 52.sp, FontWeight.Black, letterSpacing = (-1.2).sp),
    displayMedium = style(36.sp, 44.sp, FontWeight.Black, letterSpacing = (-0.9).sp),
    displaySmall = style(28.sp, 36.sp, FontWeight.Black, letterSpacing = (-0.6).sp),
    headlineLarge = style(28.sp, 36.sp, FontWeight.Bold, letterSpacing = (-0.4).sp),
    headlineMedium = style(24.sp, 32.sp, FontWeight.Bold, letterSpacing = (-0.2).sp),
    headlineSmall = style(20.sp, 28.sp, FontWeight.Bold),
    titleLarge = style(20.sp, 28.sp, FontWeight.SemiBold),
    titleMedium = style(16.sp, 24.sp, FontWeight.SemiBold),
    titleSmall = style(14.sp, 20.sp, FontWeight.SemiBold),
    // AUD-013: Plus Jakarta Sans has a narrow space (0.17 em), so at body sizes words ran together
    // ("fromRouter and Status"). These are Material 3's default body tracking values.
    bodyLarge = style(16.sp, 24.sp, FontWeight.Normal, letterSpacing = 0.5.sp),
    bodyMedium = style(14.sp, 20.sp, FontWeight.Normal, letterSpacing = 0.25.sp),
    bodySmall = style(12.sp, 16.sp, FontWeight.Normal, letterSpacing = 0.4.sp),
    labelLarge = style(14.sp, 20.sp, FontWeight.SemiBold),
    labelMedium = style(12.sp, 16.sp, FontWeight.Medium, tabular = true),
    labelSmall = style(11.sp, 16.sp, FontWeight.Medium, InstrumentMono, tabular = true),
)

/** Monospace code and telemetry readout style with tabular numerals. */
val CodeStyle = style(12.sp, 16.sp, FontWeight.Medium, InstrumentMono, tabular = true)

/**
 * High-impact cel-shaded comic display base style inspired by Viewtiful Joe:
 * heavy weight, tight negative tracking, and uppercase kinetic cadence.
 */
val CelImpactStyle = style(
    size = 30.sp,
    lineHeight = 34.sp,
    weight = FontWeight.Black,
    family = InstrumentSans,
    letterSpacing = (-1.2).sp,
)
/** Cold Occult uppercase mono label: 11sp JetBrains Mono, +0.11em tracking, tabular digits. */
val ColdOccultLabelStyle = style(11.sp, 16.sp, FontWeight.SemiBold, InstrumentMono, tabular = true).copy(letterSpacing = 1.2.sp)

/** Cold Occult live value: 12sp JetBrains Mono tabular digits, right-aligned beside labels. */
val ColdOccultValueStyle = style(12.sp, 16.sp, FontWeight.SemiBold, InstrumentMono, tabular = true).copy(letterSpacing = 0.3.sp)
