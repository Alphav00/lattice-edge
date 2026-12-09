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
    tabular: Boolean = false,
) = TextStyle(
    fontFamily = family,
    fontSize = size,
    lineHeight = lineHeight,
    fontWeight = weight,
    lineHeightStyle = CenteredLineHeight,
    fontFeatureSettings = if (tabular) "tnum" else null,
)

// displaySmall, headlineSmall and titleLarge have no size token yet; they keep main's sizes (screen
// titles, empty-chat title, panel and markdown H1 headings) so those do not fall back to Material defaults.
val InstrumentTypography = Typography(
    displaySmall = style(28.sp, 36.sp, FontWeight.Black),
    headlineSmall = style(28.sp, 36.sp, FontWeight.Bold),
    titleLarge = style(22.sp, 28.sp, FontWeight.Bold),
    headlineMedium = style(24.sp, 32.sp, FontWeight.Bold),
    titleMedium = style(16.sp, 24.sp, FontWeight.SemiBold),
    titleSmall = style(14.sp, 20.sp, FontWeight.SemiBold),
    bodyLarge = style(16.sp, 24.sp, FontWeight.Normal),
    bodyMedium = style(14.sp, 20.sp, FontWeight.Normal),
    bodySmall = style(12.sp, 16.sp, FontWeight.Normal),
    labelLarge = style(14.sp, 20.sp, FontWeight.SemiBold),
    labelMedium = style(12.sp, 16.sp, FontWeight.Medium, tabular = true),
    labelSmall = style(11.sp, 16.sp, FontWeight.Medium, InstrumentMono, tabular = true),
)

/** Monospace code and telemetry readout style with tabular numerals. */
val CodeStyle = style(12.sp, 16.sp, FontWeight.Medium, InstrumentMono, tabular = true)
